package com.notestaking.app.platform.update

import android.app.Activity
import android.content.Context
import android.os.Build
import android.util.Log
import com.notestaking.app.core.update.ApkCacheCleanup
import com.notestaking.app.core.update.ReleaseManifest
import com.notestaking.app.core.update.UpdateDecision
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

enum class UpdatePhase {
    DISABLED,
    IDLE,
    CHECKING,
    CURRENT,
    AVAILABLE,
    REQUIRED,
    BLOCKED,
    DOWNLOADING,
    READY,
    PERMISSION,
    STAGING,
    INSTALLING,
    CONFIRMATION,
    RECOVERY,
    SUCCESS,
    ERROR,
}

data class UpdateHistoryEntry(
    val versionCode: Long,
    val versionName: String,
    val observedAt: String,
)

data class UpdateSnapshot(
    val phase: UpdatePhase = UpdatePhase.IDLE,
    val installed: InstalledApkInfo? = null,
    val manifest: ReleaseManifest? = null,
    val releaseDigest: String? = null,
    val receivedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val detailCode: String? = null,
    val dialogVisible: Boolean = false,
    val canInstall: Boolean = false,
    val unsavedNotesBlocking: Boolean = false,
    val history: List<UpdateHistoryEntry> = emptyList(),
) {
    val isMandatory: Boolean
        get() = phase == UpdatePhase.REQUIRED || phase == UpdatePhase.BLOCKED

    val isDismissible: Boolean
        get() = !isMandatory &&
            phase != UpdatePhase.DOWNLOADING &&
            phase != UpdatePhase.STAGING &&
            phase != UpdatePhase.INSTALLING &&
            phase != UpdatePhase.CONFIRMATION &&
            phase != UpdatePhase.RECOVERY
}

/**
 * Native Kotlin Coroutines + StateFlow controller for in-app APK updates.
 * Mirrors Picker + Packer's UpdateController state machine while respecting
 * NotesTaking App's offline-first design and unsaved-note safety.
 */
class AppUpdateController(
    context: Context,
    private val isSafeToInstall: () -> Boolean = { true },
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mutex = Mutex()
    private val transfer = ApkTransfer()

    private val _state = MutableStateFlow(UpdateSnapshot())
    val state: StateFlow<UpdateSnapshot> = _state.asStateFlow()

    @Volatile
    private var lastAutoCheckMs: Long = 0L

    @Volatile
    private var initialized: Boolean = false

    private fun updateDirectory(): File = File(appContext.noBackupFilesDir, "notestaking-apk-updates")

    private fun pruneQuietly(release: AuthorizedRelease) {
        val keep = if (release.decision == UpdateDecision.OPTIONAL || release.decision == UpdateDecision.REQUIRED) {
            release.manifest.releaseId
        } else {
            null
        }
        try {
            ApkCacheCleanup.prune(
                directory = updateDirectory(),
                keepTag = keep,
                nowMs = System.currentTimeMillis(),
                pendingSession = ApkInstallSession.hasPendingSession(appContext),
            )
        } catch (_: IOException) {
            Log.w(TAG, "Update cache cleanup deferred")
        }
    }

    fun initialize() {
        if (initialized) return
        initialized = true
        ApkInstallSession.onSessionStatusChanged = { reconcile() }
        scope.launch {
            val info = withContext(Dispatchers.IO) {
                runCatching { ReleaseAuthorization.installedInfo(appContext) }.getOrNull()
            }
            val history = withContext(Dispatchers.IO) { recordAndLoadHistory(info) }
            val installState = withContext(Dispatchers.IO) {
                runCatching { ApkInstallSession.state(appContext) }.getOrNull()
            }
            if (info == null || !info.trustConfigured) {
                _state.update {
                    it.copy(
                        phase = UpdatePhase.DISABLED,
                        installed = info,
                        canInstall = installState?.canInstall ?: false,
                        history = history,
                    )
                }
                return@launch
            }
            _state.update {
                it.copy(
                    phase = UpdatePhase.IDLE,
                    installed = info,
                    canInstall = installState?.canInstall ?: false,
                    history = history,
                )
            }
            reconcileInternal()
            checkInternal(manual = false)
        }
    }

    fun openDialog() {
        _state.update { it.copy(dialogVisible = true, unsavedNotesBlocking = !isSafeToInstall()) }
    }

    fun dismissDialog() {
        _state.update { snap ->
            if (snap.isDismissible) snap.copy(dialogVisible = false) else snap
        }
    }

    fun checkForUpdates(manual: Boolean) {
        scope.launch { checkInternal(manual) }
    }

    fun reconcile() {
        scope.launch { reconcileInternal() }
    }

    fun downloadUpdate() {
        scope.launch {
            val digest = _state.value.releaseDigest ?: return@launch
            val manifest = _state.value.manifest ?: return@launch
            val selected = manifest.selectArtifact(Build.SUPPORTED_ABIS.toList())
            if (!mutex.tryLock()) return@launch
            try {
                _state.update {
                    it.copy(
                        phase = UpdatePhase.DOWNLOADING,
                        receivedBytes = 0L,
                        totalBytes = selected.sizeBytes,
                        detailCode = null,
                        dialogVisible = true,
                    )
                }
                withContext(Dispatchers.IO) {
                    val release = ReleaseAuthorization.freshEligible(appContext, digest)
                    val artifact = release.manifest.selectArtifact(Build.SUPPORTED_ABIS.toList())
                    check(!ApkInstallSession.hasPendingSession(appContext)) { "installation-already-active" }
                    pruneQuietly(release)
                    transfer.download(
                        directory = updateDirectory(),
                        repo = UpdateTrustPins.REPO,
                        tag = release.manifest.releaseId,
                        sizeBytes = artifact.sizeBytes,
                        expectedSha256 = artifact.sha256,
                        abi = artifact.abi,
                        progress = { received, total ->
                            _state.update { current ->
                                if (current.phase == UpdatePhase.DOWNLOADING) {
                                    current.copy(receivedBytes = received, totalBytes = total)
                                } else {
                                    current
                                }
                            }
                        },
                        archiveCheck = { file ->
                            ApkArchiveVerifier.verify(
                                context = appContext,
                                file = file,
                                expectedVersionCode = release.manifest.versionCode,
                                expectedCertificate = release.manifest.signingCertificateSha256,
                            )
                        },
                    )
                }
                val canInstall = withContext(Dispatchers.IO) { ApkInstallSession.canInstall(appContext) }
                _state.update {
                    it.copy(
                        phase = if (canInstall) UpdatePhase.READY else UpdatePhase.PERMISSION,
                        receivedBytes = selected.sizeBytes,
                        totalBytes = selected.sizeBytes,
                        canInstall = canInstall,
                        unsavedNotesBlocking = !isSafeToInstall(),
                        detailCode = null,
                    )
                }
            } catch (_: InterruptedIOException) {
                val fallbackPhase = if (_state.value.manifest != null) {
                    if (_state.value.isMandatory) UpdatePhase.REQUIRED else UpdatePhase.AVAILABLE
                } else {
                    UpdatePhase.IDLE
                }
                _state.update {
                    it.copy(
                        phase = fallbackPhase,
                        receivedBytes = 0L,
                        detailCode = "download-cancelled",
                    )
                }
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        phase = UpdatePhase.ERROR,
                        detailCode = e.message ?: "download-failed",
                    )
                }
            } finally {
                mutex.unlock()
            }
        }
    }

    fun cancelDownload() {
        scope.launch(Dispatchers.IO) { transfer.cancel() }
    }

    fun openInstallPermission(activity: Activity) {
        scope.launch {
            val digest = _state.value.releaseDigest ?: return@launch
            if (!mutex.tryLock()) return@launch
            try {
                withContext(Dispatchers.IO) { ReleaseAuthorization.freshEligible(appContext, digest) }
                ApkInstallSession.openPermissionSettings(activity)
            } catch (e: Exception) {
                _state.update { it.copy(phase = UpdatePhase.ERROR, detailCode = e.message) }
            } finally {
                mutex.unlock()
            }
        }
    }

    fun stageAndInstall(activity: Activity) {
        scope.launch {
            val digest = _state.value.releaseDigest ?: return@launch
            if (!isSafeToInstall()) {
                _state.update { it.copy(unsavedNotesBlocking = true, dialogVisible = true) }
                return@launch
            }
            val canInstall = withContext(Dispatchers.IO) { ApkInstallSession.canInstall(appContext) }
            if (!canInstall) {
                _state.update { it.copy(phase = UpdatePhase.PERMISSION, canInstall = false, dialogVisible = true) }
                return@launch
            }
            if (!mutex.tryLock()) return@launch
            try {
                _state.update {
                    it.copy(
                        phase = UpdatePhase.STAGING,
                        unsavedNotesBlocking = false,
                        detailCode = null,
                        dialogVisible = true,
                    )
                }
                withContext(Dispatchers.IO) {
                    val release = ReleaseAuthorization.freshEligible(appContext, digest)
                    val artifact = release.manifest.selectArtifact(Build.SUPPORTED_ABIS.toList())
                    val file = File(updateDirectory(), "${release.manifest.releaseId}.apk")
                    ApkTransfer.verifyBytes(file, artifact.sizeBytes, artifact.sha256)
                    ApkArchiveVerifier.verify(
                        context = appContext,
                        file = file,
                        expectedVersionCode = release.manifest.versionCode,
                        expectedCertificate = release.manifest.signingCertificateSha256,
                    )
                    ApkInstallSession.stage(
                        context = appContext,
                        apk = file,
                        targetVersionCode = release.manifest.versionCode,
                        sizeBytes = artifact.sizeBytes,
                        sha256 = artifact.sha256,
                        releaseDigest = release.digest,
                    )
                }
                _state.update { it.copy(phase = UpdatePhase.INSTALLING, detailCode = null) }
                // Poll briefly in case PackageInstaller delivers STATUS_PENDING_USER_ACTION slowly on tablets.
                for (attempt in 0 until 20) {
                    kotlinx.coroutines.delay(500L)
                    reconcileInternal(activity)
                    if (_state.value.phase != UpdatePhase.INSTALLING) break
                }
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        phase = UpdatePhase.ERROR,
                        detailCode = e.message ?: "installation-failed",
                    )
                }
            } finally {
                mutex.unlock()
            }
        }
    }

    fun confirmInstallation(activity: Activity) {
        scope.launch {
            val digest = _state.value.releaseDigest ?: return@launch
            if (!isSafeToInstall()) {
                _state.update { it.copy(unsavedNotesBlocking = true, dialogVisible = true) }
                return@launch
            }
            if (!mutex.tryLock()) return@launch
            try {
                withContext(Dispatchers.IO) { ReleaseAuthorization.freshEligible(appContext, digest) }
                val shown = ApkInstallSession.showConfirmation(activity, digest)
                if (shown) {
                    _state.update { it.copy(phase = UpdatePhase.INSTALLING, unsavedNotesBlocking = false, detailCode = null) }
                } else {
                    _state.update { it.copy(phase = UpdatePhase.RECOVERY, detailCode = "confirmation-lost") }
                }
            } catch (e: Exception) {
                _state.update { it.copy(phase = UpdatePhase.ERROR, detailCode = e.message) }
            } finally {
                mutex.unlock()
            }
        }
    }

    fun cancelInstallation() {
        scope.launch {
            if (!mutex.tryLock()) return@launch
            try {
                withContext(Dispatchers.IO) { ApkInstallSession.abandon(appContext) }
                reconcileInternal()
                val snap = _state.value
                if (snap.phase == UpdatePhase.RECOVERY || snap.phase == UpdatePhase.INSTALLING ||
                    snap.phase == UpdatePhase.CONFIRMATION
                ) {
                    val nextPhase = when {
                        snap.manifest == null -> UpdatePhase.IDLE
                        snap.isMandatory -> UpdatePhase.REQUIRED
                        else -> UpdatePhase.AVAILABLE
                    }
                    _state.update { it.copy(phase = nextPhase, detailCode = "installation-cancelled") }
                }
            } catch (e: Exception) {
                _state.update { it.copy(phase = UpdatePhase.ERROR, detailCode = e.message) }
            } finally {
                mutex.unlock()
            }
        }
    }

    private suspend fun checkInternal(manual: Boolean) {
        val current = _state.value
        if (current.phase == UpdatePhase.DISABLED) {
            if (manual) _state.update { it.copy(dialogVisible = true) }
            return
        }
        val now = System.currentTimeMillis()
        if (!manual && now - lastAutoCheckMs < AUTO_CHECK_THROTTLE_MS) return
        if (!mutex.tryLock()) return
        try {
            if (!manual) lastAutoCheckMs = now
            if (manual) {
                _state.update { it.copy(phase = UpdatePhase.CHECKING, detailCode = null, dialogVisible = true) }
            }
            val release = withContext(Dispatchers.IO) {
                val r = ReleaseAuthorization.fresh(appContext)
                pruneQuietly(r)
                r
            }
            val artifact = release.manifest.selectArtifact(Build.SUPPORTED_ABIS.toList())
            val canInstall = withContext(Dispatchers.IO) { ApkInstallSession.canInstall(appContext) }
            val cachedApkReady = withContext(Dispatchers.IO) {
                val file = File(updateDirectory(), "${release.manifest.releaseId}.apk")
                file.isFile && file.length() == artifact.sizeBytes
            }
            val nextPhase = when (release.decision) {
                UpdateDecision.NONE -> UpdatePhase.CURRENT
                UpdateDecision.BLOCKED -> UpdatePhase.BLOCKED
                UpdateDecision.REQUIRED -> if (cachedApkReady) {
                    if (canInstall) UpdatePhase.READY else UpdatePhase.PERMISSION
                } else {
                    UpdatePhase.REQUIRED
                }
                UpdateDecision.OPTIONAL -> if (cachedApkReady) {
                    if (canInstall) UpdatePhase.READY else UpdatePhase.PERMISSION
                } else {
                    UpdatePhase.AVAILABLE
                }
            }
            val shouldPopDialog = manual ||
                nextPhase == UpdatePhase.AVAILABLE ||
                nextPhase == UpdatePhase.REQUIRED ||
                nextPhase == UpdatePhase.BLOCKED ||
                nextPhase == UpdatePhase.READY ||
                nextPhase == UpdatePhase.PERMISSION
            _state.update {
                it.copy(
                    phase = nextPhase,
                    manifest = release.manifest,
                    releaseDigest = release.digest,
                    receivedBytes = if (cachedApkReady) artifact.sizeBytes else 0L,
                    totalBytes = artifact.sizeBytes,
                    detailCode = null,
                    canInstall = canInstall,
                    unsavedNotesBlocking = !isSafeToInstall(),
                    dialogVisible = shouldPopDialog || it.dialogVisible,
                )
            }
        } catch (e: Exception) {
            // Preserve offline-first experience: silent on background checks, clear message on manual checks.
            if (manual) {
                _state.update {
                    it.copy(
                        phase = UpdatePhase.ERROR,
                        detailCode = e.message ?: "check-failed",
                        dialogVisible = true,
                    )
                }
            }
        } finally {
            mutex.unlock()
        }
    }

    private suspend fun reconcileInternal(activity: Activity? = null) {
        val snap = _state.value
        if (snap.phase == UpdatePhase.DISABLED) return
        val installState = withContext(Dispatchers.IO) {
            runCatching { ApkInstallSession.state(appContext) }.getOrNull()
        } ?: return

        val unsaved = !isSafeToInstall()
        when (installState.status) {
            "installed", "superseded" -> {
                _state.update {
                    it.copy(
                        phase = UpdatePhase.SUCCESS,
                        canInstall = installState.canInstall,
                        unsavedNotesBlocking = unsaved,
                        detailCode = installState.status,
                    )
                }
            }
            "confirmation-required" -> {
                _state.update {
                    it.copy(
                        phase = UpdatePhase.CONFIRMATION,
                        canInstall = installState.canInstall,
                        unsavedNotesBlocking = unsaved,
                        dialogVisible = true,
                    )
                }
                val digest = _state.value.releaseDigest
                if (activity != null && digest != null) {
                    runCatching { ApkInstallSession.showConfirmation(activity, digest) }
                }
            }
            "installing", "awaiting-version-check" -> {
                _state.update {
                    it.copy(
                        phase = UpdatePhase.INSTALLING,
                        canInstall = installState.canInstall,
                        unsavedNotesBlocking = unsaved,
                    )
                }
            }
            "confirmation-lost", "installation-incomplete", "installation-timeout" -> {
                _state.update {
                    it.copy(
                        phase = UpdatePhase.RECOVERY,
                        canInstall = installState.canInstall,
                        unsavedNotesBlocking = unsaved,
                        detailCode = installState.status,
                        dialogVisible = true,
                    )
                }
            }
            else -> {
                _state.update { current ->
                    val promoted = if (current.phase == UpdatePhase.PERMISSION && installState.canInstall) {
                        UpdatePhase.READY
                    } else {
                        current.phase
                    }
                    current.copy(
                        phase = promoted,
                        canInstall = installState.canInstall,
                        unsavedNotesBlocking = unsaved,
                    )
                }
            }
        }
    }

    private fun recordAndLoadHistory(installed: InstalledApkInfo?): List<UpdateHistoryEntry> {
        val prefs = appContext.getSharedPreferences(HISTORY_PREFS, Context.MODE_PRIVATE)
        val existing = parseHistory(prefs.getString(HISTORY_KEY, null))
        if (installed == null) return existing
        val updated = if (existing.any { it.versionCode == installed.versionCode }) {
            existing
        } else {
            val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }
            val entry = UpdateHistoryEntry(
                versionCode = installed.versionCode,
                versionName = installed.versionName,
                observedAt = fmt.format(Date()),
            )
            (listOf(entry) + existing).take(MAX_HISTORY)
        }
        val array = JSONArray()
        for (item in updated) {
            array.put(
                JSONObject()
                    .put("versionCode", item.versionCode)
                    .put("versionName", item.versionName)
                    .put("observedAt", item.observedAt),
            )
        }
        prefs.edit().putString(HISTORY_KEY, array.toString()).apply()
        return updated
    }

    private fun parseHistory(raw: String?): List<UpdateHistoryEntry> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val code = obj.optLong("versionCode", 0L)
                    val name = obj.optString("versionName", "")
                    val observed = obj.optString("observedAt", "")
                    if (code > 0L && name.isNotBlank()) {
                        add(UpdateHistoryEntry(code, name, observed))
                    }
                }
            }
        }.getOrDefault(emptyList())
    }

    companion object {
        private const val TAG = "NotesTakingUpdater"
        private const val AUTO_CHECK_THROTTLE_MS = 30L * 60L * 1000L
        private const val HISTORY_PREFS = "notestaking_update_history_v1"
        private const val HISTORY_KEY = "entries"
        private const val MAX_HISTORY = 10
    }
}
