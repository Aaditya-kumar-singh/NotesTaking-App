package com.notestaking.app.platform.update

import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import com.notestaking.app.core.update.InstallOutcome
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID

data class InstallSessionState(
    val status: String,
    val targetVersionCode: Long,
    val canInstall: Boolean,
    val sessionId: Int,
)

/**
 * PackageInstaller session manager with streaming anti-TOCTOU SHA-256 verification,
 * explicit non-exported callback token validation, and safe session reconciliation.
 */
object ApkInstallSession {
    const val ACTION = "com.notestaking.app.updater.INSTALL_RESULT"
    const val EXTRA_TOKEN = "notestaking_install_token"
    private const val PREFS_NAME = "notestaking_apk_install_v1"
    private val HEX_64 = Regex("[a-f0-9]{64}")

    @Volatile
    private var confirmationIntent: Intent? = null

    @Volatile
    private var confirmationSessionId: Int = -1

    /** Optional in-process listener notified immediately when PackageInstaller reports status. */
    @Volatile
    var onSessionStatusChanged: (() -> Unit)? = null

    private fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    @Suppress("DEPRECATION")
    private fun installedVersionCode(context: Context): Long {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        return if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
    }

    fun canInstall(context: Context): Boolean = context.packageManager.canRequestPackageInstalls()

    fun openPermissionSettings(activity: Activity) {
        if (!canInstall(activity)) {
            activity.startActivity(
                Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${activity.packageName}"),
                ),
            )
        }
    }

    @Synchronized
    fun hasPendingSession(context: Context): Boolean {
        val id = prefs(context).getInt("session", -1)
        return id >= 0 && context.packageManager.packageInstaller.getSessionInfo(id) != null
    }

    @Synchronized
    fun state(context: Context): InstallSessionState {
        val p = prefs(context)
        val id = p.getInt("session", -1)
        val target = p.getLong("target", 0L)
        val exists = id >= 0 && context.packageManager.packageInstaller.getSessionInfo(id) != null
        val status = InstallOutcome.reconcile(
            installedVersionCode = installedVersionCode(context),
            targetVersionCode = target,
            storedStatus = p.getString("status", "idle") ?: "idle",
            sessionExists = exists,
            confirmationExists = confirmationIntent != null && confirmationSessionId == id,
            startedAtMs = p.getLong("startedAt", 0L),
            nowMs = System.currentTimeMillis(),
        )
        return InstallSessionState(
            status = status,
            targetVersionCode = target,
            canInstall = canInstall(context),
            sessionId = if (exists) id else -1,
        )
    }

    @Synchronized
    fun stage(
        context: Context,
        apk: File,
        targetVersionCode: Long,
        sizeBytes: Long,
        sha256: String,
        releaseDigest: String,
    ): Int {
        if (!HEX_64.matches(releaseDigest)) throw SecurityException("invalid-release-authorization")
        if (!canInstall(context)) throw SecurityException("installation-permission-required")
        if (targetVersionCode <= installedVersionCode(context)) throw SecurityException("apk-version-not-newer")

        val p = prefs(context)
        val installer = context.packageManager.packageInstaller
        val previous = p.getInt("session", -1)
        if (previous >= 0 && installer.getSessionInfo(previous) != null) {
            throw IllegalStateException("installation-already-active")
        }

        ApkTransfer.verifyBytes(apk, sizeBytes, sha256)
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setSize(sizeBytes)
            if (Build.VERSION.SDK_INT >= 31) {
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
            }
        }
        val sessionId = installer.createSession(params)
        val token = UUID.randomUUID().toString()
        var callback: PendingIntent? = null
        var committed = false
        try {
            confirmationIntent = null
            confirmationSessionId = -1
            val wroteStaging = p.edit()
                .putInt("session", sessionId)
                .putLong("target", targetVersionCode)
                .putString("token", token)
                .putString("releaseDigest", releaseDigest)
                .putLong("startedAt", System.currentTimeMillis())
                .putString("status", "staging")
                .commit()
            if (!wroteStaging) throw IllegalStateException("installation-state-write-failed")

            val resultIntent = Intent(context, InstallResultReceiver::class.java)
                .setAction(ACTION)
                .setData(Uri.parse("notestaking-install-result:$sessionId"))
                .putExtra(EXTRA_TOKEN, token)
            var piFlags = PendingIntent.FLAG_UPDATE_CURRENT
            if (Build.VERSION.SDK_INT >= 31) piFlags = piFlags or PendingIntent.FLAG_MUTABLE
            callback = PendingIntent.getBroadcast(context, sessionId, resultIntent, piFlags)

            installer.openSession(sessionId).use { session ->
                val digest = MessageDigest.getInstance("SHA-256")
                var total = 0L
                FileInputStream(apk).use { input ->
                    session.openWrite("base.apk", 0L, sizeBytes).use { out ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n == -1) break
                            total += n
                            if (total > sizeBytes) throw SecurityException("apk-changed-before-install")
                            digest.update(buf, 0, n)
                            out.write(buf, 0, n)
                        }
                        session.fsync(out)
                    }
                }
                val hex = digest.digest().joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 0xff) }
                if (total != sizeBytes || !hex.equals(sha256, ignoreCase = true)) {
                    throw SecurityException("apk-changed-before-install")
                }
                session.commit(callback.intentSender)
                committed = true
                if (!p.edit().putString("status", "installing").commit()) {
                    throw IllegalStateException("installation-state-write-failed")
                }
            }
            return sessionId
        } finally {
            if (!committed) {
                callback?.cancel()
                runCatching { installer.abandonSession(sessionId) }
                p.edit().putString("status", "installation-failed").commit()
            }
        }
    }

    @Synchronized
    @Suppress("DEPRECATION")
    fun receive(context: Context, result: Intent) {
        if (result.action != ACTION) return
        val p = prefs(context)
        val id = p.getInt("session", -1)
        val savedToken = p.getString("token", "") ?: ""
        if (id < 0 ||
            result.dataString != "notestaking-install-result:$id" ||
            result.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1) != id ||
            savedToken.isEmpty() ||
            savedToken != result.getStringExtra(EXTRA_TOKEN)
        ) {
            return
        }
        val code = result.getIntExtra(PackageInstaller.EXTRA_STATUS, Int.MIN_VALUE)
        var status = InstallOutcome.fromStatus(code)
        if (code == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            val next = if (Build.VERSION.SDK_INT >= 33) {
                result.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
            } else {
                result.getParcelableExtra(Intent.EXTRA_INTENT)
            }
            confirmationIntent = next
            confirmationSessionId = if (next == null) -1 else id
            if (next == null) status = "confirmation-lost"
        } else {
            confirmationIntent = null
            confirmationSessionId = -1
        }
        val editor = p.edit().putString("status", status)
        if (code == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            editor.putLong("startedAt", System.currentTimeMillis())
        }
        editor.commit()
        onSessionStatusChanged?.invoke()
    }

    @Synchronized
    fun showConfirmation(activity: Activity, releaseDigest: String): Boolean {
        if (releaseDigest != prefs(activity).getString("releaseDigest", "")) {
            throw SecurityException("staged-release-changed")
        }
        val id = prefs(activity).getInt("session", -1)
        val next = confirmationIntent
        if (next == null || confirmationSessionId != id || activity.isFinishing || activity.isDestroyed) {
            return false
        }
        activity.startActivity(next)
        confirmationIntent = null
        confirmationSessionId = -1
        prefs(activity).edit()
            .putString("status", "installing")
            .putLong("startedAt", System.currentTimeMillis())
            .commit()
        return true
    }

    @Synchronized
    fun abandon(context: Context) {
        val p = prefs(context)
        val id = p.getInt("session", -1)
        val installer = context.packageManager.packageInstaller
        if (id >= 0 && installer.getSessionInfo(id) != null) {
            try {
                installer.abandonSession(id)
            } catch (e: RuntimeException) {
                if (installer.getSessionInfo(id) != null) throw e
            }
        }
        confirmationIntent = null
        confirmationSessionId = -1
        val target = p.getLong("target", 0L)
        val installed = installedVersionCode(context)
        val status = if (target > 0L && installed >= target) {
            if (installed == target) "installed" else "superseded"
        } else {
            "installation-cancelled"
        }
        if (!p.edit().putString("status", status).remove("token").commit()) {
            throw IllegalStateException("installation-state-write-failed")
        }
    }
}
