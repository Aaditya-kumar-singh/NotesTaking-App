package com.notestaking.app.core.update

import org.json.JSONObject
import java.net.URI
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import kotlin.math.floor

/** Compiled trust configuration for a release channel. */
data class UpdateTrustConfig(
    val repo: String,
    val channel: String,
    val packageName: String,
    val certificateSha256: String,
    val keys: Map<String, String>,
) {
    val isConfigured: Boolean
        get() = keys.isNotEmpty() &&
            REPO_REGEX.matches(repo) &&
            (channel == "production" || channel == "test") &&
            HEX_64.matches(certificateSha256.lowercase(Locale.ROOT)) &&
            packageName.isNotBlank()

    companion object {
        val REPO_REGEX = Regex("[A-Za-z0-9_-][A-Za-z0-9_.-]*/[A-Za-z0-9_-][A-Za-z0-9_.-]*")
        val TAG_REGEX = Regex("[A-Za-z0-9_-][A-Za-z0-9_.-]{0,127}")
        val HEX_64 = Regex("[a-f0-9]{64}")
    }
}

/** Downloadable APK artifact (either ABI-specific slim APK or universal fallback). */
data class ApkArtifact(
    val abi: String?,
    val apkUrl: String,
    val sha256: String,
    val sizeBytes: Long,
)

/** Validated v1 release manifest payload. */
data class ReleaseManifest(
    val schemaVersion: Int,
    val updaterProtocolVersion: Int,
    val manifestRevision: Long,
    val enabled: Boolean,
    val channel: String,
    val packageName: String,
    val versionName: String,
    val versionCode: Long,
    val minSupportedVersionCode: Long,
    val releaseId: String,
    val publishedAt: String,
    val expiresAt: String,
    val sizeBytes: Long,
    val minAndroidSdk: Int,
    val supportedAbis: List<String>,
    val apkUrl: String,
    val sha256: String,
    val signingCertificateSha256: String,
    val releaseNotes: List<String>,
    val revokedVersionCodes: List<Long>,
    val rolloutPercentage: Int,
    val abiArtifacts: Map<String, ApkArtifact> = emptyMap(),
) {
    /** Selects the smallest matching per-ABI APK for [deviceAbis], falling back to the universal APK. */
    fun selectArtifact(deviceAbis: List<String>): ApkArtifact {
        for (abi in deviceAbis) {
            abiArtifacts[abi]?.let { return it }
        }
        return ApkArtifact(abi = null, apkUrl = apkUrl, sha256 = sha256, sizeBytes = sizeBytes)
    }
}

enum class UpdateDecision(val wireName: String) {
    NONE("none"),
    OPTIONAL("optional"),
    REQUIRED("required"),
    BLOCKED("blocked"),
}

/** Pure policy, schema validation, URL allowlisting, and anti-rollback rules. */
object UpdatePolicy {
    const val MAX_APK_BYTES: Long = 2_147_483_647L
    const val STORAGE_BUFFER_BYTES: Long = 150L * 1024L * 1024L
    const val MAX_MANIFEST_AGE_MS: Long = 30L * 86_400_000L
    const val MAX_CLOCK_SKEW_MS: Long = 5L * 60_000L

    private const val SCHEME_HTTPS = "https"
    private const val RAW_GITHUB_HOST = "raw.githubusercontent.com"
    private const val GITHUB_HOST = "github.com"

    private val ALLOWED_ABIS = setOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64")
    private val ALLOWED_ASSET_HOSTS = setOf(
        "release-assets.githubusercontent.com",
        "objects.githubusercontent.com",
        "github-releases.githubusercontent.com",
    )
    private val ISO_UTC_REGEX = Regex("\\d{4}-\\d\\d-\\d\\dT\\d\\d:\\d\\d:\\d\\d(?:\\.\\d{3})?Z")

    fun manifestUri(repo: String, channel: String): URI {
        require(UpdateTrustConfig.REPO_REGEX.matches(repo)) { "invalid-repo" }
        require(channel == "production" || channel == "test") { "invalid-channel" }
        return URI(SCHEME_HTTPS, RAW_GITHUB_HOST, "/$repo/main/channels/$channel.json", null)
    }

    fun canonicalReleaseUri(repo: String, tag: String, abi: String? = null): URI {
        if (!UpdateTrustConfig.REPO_REGEX.matches(repo) || !UpdateTrustConfig.TAG_REGEX.matches(tag)) {
            throw IllegalArgumentException("invalid-release-identity")
        }
        val assetName = if (abi == null) {
            "app.apk"
        } else {
            if (abi !in ALLOWED_ABIS) throw IllegalArgumentException("invalid-abi")
            "app-$abi.apk"
        }
        return URI(SCHEME_HTTPS, GITHUB_HOST, "/$repo/releases/download/$tag/$assetName", null)
    }

    fun allowedAssetRedirect(target: URI?): Boolean {
        if (target == null) return false
        val host = target.host?.lowercase(Locale.ROOT) ?: return false
        return SCHEME_HTTPS.equals(target.scheme, ignoreCase = true) &&
            host in ALLOWED_ASSET_HOSTS &&
            target.userInfo == null &&
            target.fragment == null &&
            (target.port == -1 || target.port == 443)
    }

    fun requiredFreeBytes(sizeBytes: Long): Long {
        if (sizeBytes <= 0L || sizeBytes > MAX_APK_BYTES) {
            throw IllegalArgumentException("invalid-apk-size")
        }
        return 2L * sizeBytes + STORAGE_BUFFER_BYTES
    }

    fun acceptsRevision(
        revision: Long,
        digest: String,
        previousRevision: Long,
        previousDigest: String,
    ): Boolean = revision > previousRevision || (revision == previousRevision && digest == previousDigest)

    fun decide(
        enabled: Boolean,
        installedVersionCode: Long,
        targetVersionCode: Long,
        minSupportedVersionCode: Long,
        installedRevoked: Boolean,
        abiCompatible: Boolean,
        deviceSdk: Int,
        minAndroidSdk: Int,
        cohort: Int,
        rolloutPercentage: Int,
    ): UpdateDecision {
        if (!enabled) return UpdateDecision.NONE
        val required = installedRevoked || installedVersionCode < minSupportedVersionCode
        if (targetVersionCode <= installedVersionCode ||
            !abiCompatible ||
            deviceSdk < minAndroidSdk ||
            cohort >= rolloutPercentage
        ) {
            return if (required) UpdateDecision.BLOCKED else UpdateDecision.NONE
        }
        return if (required) UpdateDecision.REQUIRED else UpdateDecision.OPTIONAL
    }

    fun parseTimestampUtc(value: String): Long {
        if (!ISO_UTC_REGEX.matches(value)) throw SecurityException("invalid-timestamp")
        val pattern = if ('.' in value) "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'" else "yyyy-MM-dd'T'HH:mm:ss'Z'"
        val format = SimpleDateFormat(pattern, Locale.US).apply {
            isLenient = false
            timeZone = TimeZone.getTimeZone("UTC")
        }
        val date = format.parse(value) ?: throw SecurityException("invalid-timestamp")
        if (format.format(date) != value) throw SecurityException("invalid-timestamp")
        return date.time
    }

    /** Parses and validates a verified manifest JSON payload against [trust] and [nowMs]. */
    fun parseAndValidateManifest(
        payloadJson: String,
        trust: UpdateTrustConfig,
        nowMs: Long,
    ): ReleaseManifest {
        val obj = JSONObject(payloadJson)
        val schemaVersion = requireInteger(obj.opt("schemaVersion"), 1L, 1L).toInt()
        val protocolVersion = requireInteger(obj.opt("updaterProtocolVersion"), 1L, 1L).toInt()
        val channel = requireString(obj, "channel", 32)
        val packageName = requireString(obj, "packageName", 128)
        if (channel != trust.channel || packageName != trust.packageName) {
            throw SecurityException("wrong-release-identity")
        }

        val manifestRevision = requireInteger(obj.opt("manifestRevision"), 1L, 9_007_199_254_740_991L)
        val publishedAt = requireString(obj, "publishedAt", 32)
        val expiresAt = requireString(obj, "expiresAt", 32)
        val issuedMs = parseTimestampUtc(publishedAt)
        val expiryMs = parseTimestampUtc(expiresAt)
        if (expiryMs <= issuedMs ||
            expiryMs - issuedMs > MAX_MANIFEST_AGE_MS ||
            issuedMs > nowMs + MAX_CLOCK_SKEW_MS ||
            expiryMs <= nowMs
        ) {
            throw SecurityException("manifest-not-fresh")
        }

        val versionCode = requireInteger(obj.opt("versionCode"), 1L, 2_100_000_000L)
        val minSupported = requireInteger(obj.opt("minSupportedVersionCode"), 1L, versionCode)
        val sizeBytes = requireInteger(obj.opt("sizeBytes"), 1L, MAX_APK_BYTES)
        val minAndroidSdk = requireInteger(obj.opt("minAndroidSdk"), 1L, 10_000L).toInt()
        val rolloutPercentage = requireInteger(obj.opt("rolloutPercentage"), 0L, 100L).toInt()
        val versionName = requireString(obj, "versionName", 80)
        val releaseId = requireString(obj, "releaseId", 128)
        val sha256 = requireString(obj, "sha256", 64).lowercase(Locale.ROOT)
        val cert = requireString(obj, "signingCertificateSha256", 64).lowercase(Locale.ROOT)
        val apkUrl = requireString(obj, "apkUrl", 1024)

        val expectedChannelTag = "${trust.channel}-build-$versionCode"
        val expectedVersionTag = "v$versionName"
        val expectedUrl = canonicalReleaseUri(trust.repo, releaseId).toString()
        if ((releaseId != expectedChannelTag && releaseId != expectedVersionTag) ||
            !UpdateTrustConfig.HEX_64.matches(sha256) ||
            cert != trust.certificateSha256.lowercase(Locale.ROOT) ||
            apkUrl != expectedUrl
        ) {
            throw SecurityException("invalid-release-asset")
        }

        val enabledObj = obj.opt("enabled")
        if (enabledObj !is Boolean) throw SecurityException("invalid-enabled")

        val abisJson = obj.optJSONArray("supportedAbis") ?: throw SecurityException("invalid-manifest-arrays")
        val notesJson = obj.optJSONArray("releaseNotes") ?: throw SecurityException("invalid-manifest-arrays")
        val revokedJson = obj.optJSONArray("revokedVersionCodes") ?: throw SecurityException("invalid-manifest-arrays")
        if (abisJson.length() !in 1..4 || notesJson.length() > 20 || revokedJson.length() > 1000) {
            throw SecurityException("invalid-manifest-arrays")
        }

        val abis = buildList(abisJson.length()) {
            for (i in 0 until abisJson.length()) {
                val abi = abisJson.opt(i) as? String ?: throw SecurityException("invalid-abi")
                if (abi !in ALLOWED_ABIS) throw SecurityException("invalid-abi")
                add(abi)
            }
        }
        val notes = buildList(notesJson.length()) {
            for (i in 0 until notesJson.length()) {
                val note = notesJson.opt(i) as? String ?: throw SecurityException("invalid-notes")
                if (note.isEmpty() || note.length > 500) throw SecurityException("invalid-notes")
                add(note)
            }
        }
        val revoked = buildList(revokedJson.length()) {
            for (i in 0 until revokedJson.length()) {
                val code = requireInteger(revokedJson.opt(i), 1L, 2_100_000_000L)
                if (code == versionCode) throw SecurityException("revoked-target")
                add(code)
            }
        }
        if (enabledObj && (minSupported > 1L || revoked.isNotEmpty()) && rolloutPercentage < 100) {
            throw SecurityException("mandatory-partial-rollout-disallowed")
        }

        val abiArtifacts = parseAbiArtifacts(obj.optJSONObject("abiArtifacts"), trust.repo, releaseId)

        return ReleaseManifest(
            schemaVersion = schemaVersion,
            updaterProtocolVersion = protocolVersion,
            manifestRevision = manifestRevision,
            enabled = enabledObj,
            channel = channel,
            packageName = packageName,
            versionName = versionName,
            versionCode = versionCode,
            minSupportedVersionCode = minSupported,
            releaseId = releaseId,
            publishedAt = publishedAt,
            expiresAt = expiresAt,
            sizeBytes = sizeBytes,
            minAndroidSdk = minAndroidSdk,
            supportedAbis = abis,
            apkUrl = apkUrl,
            sha256 = sha256,
            signingCertificateSha256 = cert,
            releaseNotes = notes,
            revokedVersionCodes = revoked,
            rolloutPercentage = rolloutPercentage,
            abiArtifacts = abiArtifacts,
        )
    }

    private fun parseAbiArtifacts(
        artifactsJson: JSONObject?,
        repo: String,
        releaseId: String,
    ): Map<String, ApkArtifact> {
        if (artifactsJson == null || artifactsJson.length() == 0) return emptyMap()
        if (artifactsJson.length() > ALLOWED_ABIS.size) throw SecurityException("invalid-abi-artifacts")
        val out = LinkedHashMap<String, ApkArtifact>(artifactsJson.length())
        val keys = artifactsJson.keys()
        while (keys.hasNext()) {
            val abi = keys.next()
            if (abi !in ALLOWED_ABIS) throw SecurityException("invalid-abi")
            val entry = artifactsJson.optJSONObject(abi) ?: throw SecurityException("invalid-abi-artifacts")
            val abiUrl = requireString(entry, "apkUrl", 1024)
            val abiSha = requireString(entry, "sha256", 64).lowercase(Locale.ROOT)
            val abiSize = requireInteger(entry.opt("sizeBytes"), 1L, MAX_APK_BYTES)
            val expectedAbiUrl = canonicalReleaseUri(repo, releaseId, abi).toString()
            if (abiUrl != expectedAbiUrl || !UpdateTrustConfig.HEX_64.matches(abiSha)) {
                throw SecurityException("invalid-release-asset")
            }
            out[abi] = ApkArtifact(abi = abi, apkUrl = abiUrl, sha256 = abiSha, sizeBytes = abiSize)
        }
        return out
    }

    private fun requireString(obj: JSONObject, key: String, maxLen: Int): String {
        val value = obj.opt(key)
        if (value !is String || value.isEmpty() || value.length > maxLen) {
            throw SecurityException("invalid-manifest-field:$key")
        }
        return value
    }

    private fun requireInteger(value: Any?, min: Long, max: Long): Long {
        if (value !is Number) throw SecurityException("invalid-manifest-number")
        val d = value.toDouble()
        if (d.isNaN() || d.isInfinite() || d != floor(d) || d < min || d > max) {
            throw SecurityException("invalid-manifest-number")
        }
        return d.toLong()
    }
}
