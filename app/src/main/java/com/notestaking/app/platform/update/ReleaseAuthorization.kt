package com.notestaking.app.platform.update

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Base64
import com.notestaking.app.core.update.ManifestSignature
import com.notestaking.app.core.update.ReleaseManifest
import com.notestaking.app.core.update.UpdateDecision
import com.notestaking.app.core.update.UpdatePolicy
import com.notestaking.app.core.update.UpdateTrustConfig
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import javax.net.ssl.HttpsURLConnection

/** Verified release authorization result from the signed channel manifest. */
data class AuthorizedRelease(
    val manifest: ReleaseManifest,
    val payloadJson: String,
    val digest: String,
    val decision: UpdateDecision,
) {
    fun requireEligible(expectedDigest: String) {
        if (decision != UpdateDecision.OPTIONAL && decision != UpdateDecision.REQUIRED) {
            throw SecurityException("release-not-eligible")
        }
        if (digest != expectedDigest) {
            throw SecurityException("release-changed")
        }
    }
}

/** Snapshot of the currently installed NotesTaking App binary. */
data class InstalledApkInfo(
    val packageName: String,
    val versionCode: Long,
    val versionName: String,
    val androidSdk: Int,
    val supportedAbis: List<String>,
    val signingCertificateSha256: List<String>,
    val trustConfigured: Boolean,
)

/**
 * Native release trust boundary. Fetches and cryptographically verifies the signed channel
 * manifest, enforces monotonic anti-rollback, and computes the rollout/compatibility decision.
 */
object ReleaseAuthorization {
    private const val PREFS_NAME = "notestaking_update_authorization_v1"
    private const val MAX_ENVELOPE_BYTES = 100_000
    private val BASE64_REGEX = Regex("[A-Za-z0-9+/]+={0,2}")
    private val HEX_64 = Regex("[a-f0-9]{64}")

    fun isConfigured(trust: UpdateTrustConfig = UpdateTrustPins.config): Boolean = trust.isConfigured

    @Suppress("DEPRECATION")
    fun installedInfo(context: Context, trust: UpdateTrustConfig = UpdateTrustPins.config): InstalledApkInfo {
        val flags = if (Build.VERSION.SDK_INT >= 28) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            PackageManager.GET_SIGNATURES
        }
        val info = context.packageManager.getPackageInfo(context.packageName, flags)
        val signers = if (Build.VERSION.SDK_INT >= 28) {
            info.signingInfo?.apkContentsSigners ?: emptyArray()
        } else {
            info.signatures ?: emptyArray()
        }
        val versionCode = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
        val certs = signers.map { ManifestSignature.sha256Hex(it.toByteArray()) }
        val expectedCert = trust.certificateSha256.lowercase(java.util.Locale.ROOT)
        val certMatchesInstalled = certs.size == 1 && certs[0] == expectedCert
        return InstalledApkInfo(
            packageName = context.packageName,
            versionCode = versionCode,
            versionName = info.versionName ?: "",
            androidSdk = Build.VERSION.SDK_INT,
            supportedAbis = Build.SUPPORTED_ABIS.toList(),
            signingCertificateSha256 = certs,
            trustConfigured = trust.isConfigured &&
                context.packageName == trust.packageName &&
                certMatchesInstalled,
        )
    }

    fun verifyEnvelope(
        envelopeJson: String,
        trust: UpdateTrustConfig = UpdateTrustPins.config,
    ): Pair<String, String> {
        if (!trust.isConfigured) throw SecurityException("update-trust-not-configured")
        if (envelopeJson.length > MAX_ENVELOPE_BYTES) throw SecurityException("manifest-too-large")
        val envelope = JSONObject(envelopeJson)
        if (envelope.length() != 4 || envelope.opt("algorithm") != "ES256-DER") {
            throw SecurityException("invalid-envelope")
        }
        val keyId = envelope.opt("keyId") as? String ?: throw SecurityException("invalid-envelope")
        if (!HEX_64.matches(keyId)) throw SecurityException("invalid-envelope")
        val spkiBase64 = trust.keys[keyId] ?: throw SecurityException("unknown-manifest-key")
        val payloadB64 = envelope.opt("payload") as? String ?: throw SecurityException("invalid-envelope")
        val sigB64 = envelope.opt("signature") as? String ?: throw SecurityException("invalid-envelope")

        val payloadBytes = decodeStrictBase64(payloadB64, ManifestSignature.MAX_PAYLOAD_BYTES)
        val sigBytes = decodeStrictBase64(sigB64, ManifestSignature.MAX_SIGNATURE_BYTES)
        val spkiBytes = decodeStrictBase64(spkiBase64, ManifestSignature.MAX_SPKI_BYTES)
        val digest = ManifestSignature.verify(payloadBytes, sigBytes, keyId, spkiBytes)
        val payloadText = decodeStrictUtf8(payloadBytes)
        JSONObject(payloadText)
        return payloadText to digest
    }

    private fun fetchManifestEnvelope(trust: UpdateTrustConfig): String {
        if (!trust.isConfigured) throw SecurityException("update-trust-not-configured")
        val url = UpdatePolicy.manifestUri(trust.repo, trust.channel).toURL()
        val conn = url.openConnection() as HttpsURLConnection
        try {
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 15_000
            conn.readTimeout = 15_000
            conn.useCaches = false
            conn.setRequestProperty("Cache-Control", "no-cache, no-store")
            conn.setRequestProperty("Accept-Encoding", "identity")
            val status = conn.responseCode
            if (status != 200) throw IOException("manifest-http-$status")
            conn.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(8192)
                while (true) {
                    val n = input.read(buf)
                    if (n == -1) break
                    if (out.size() + n > MAX_ENVELOPE_BYTES) throw SecurityException("manifest-too-large")
                    out.write(buf, 0, n)
                }
                return decodeStrictUtf8(out.toByteArray())
            }
        } finally {
            conn.disconnect()
        }
    }

    @Synchronized
    @Suppress("DEPRECATION")
    fun fresh(
        context: Context,
        trust: UpdateTrustConfig = UpdateTrustPins.config,
    ): AuthorizedRelease {
        if (context.packageName != trust.packageName) {
            throw SecurityException("wrong-application")
        }
        val (payloadJson, digest) = verifyEnvelope(fetchManifestEnvelope(trust), trust)
        val nowMs = System.currentTimeMillis()
        val manifest = UpdatePolicy.parseAndValidateManifest(payloadJson, trust, nowMs)

        val flags = if (Build.VERSION.SDK_INT >= 28) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            PackageManager.GET_SIGNATURES
        }
        val pkgInfo = context.packageManager.getPackageInfo(trust.packageName, flags)
        val installedCode = if (Build.VERSION.SDK_INT >= 28) pkgInfo.longVersionCode else pkgInfo.versionCode.toLong()
        val signers = if (Build.VERSION.SDK_INT >= 28) {
            pkgInfo.signingInfo?.apkContentsSigners
        } else {
            pkgInfo.signatures
        }
        if (signers == null || signers.size != 1 ||
            ManifestSignature.sha256Hex(signers[0].toByteArray()) != manifest.signingCertificateSha256
        ) {
            throw SecurityException("release-certificate-mismatch")
        }

        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val priorRev = prefs.getLong("revision", 0L)
        val priorDigest = prefs.getString("digest", "") ?: ""
        if (!UpdatePolicy.acceptsRevision(manifest.manifestRevision, digest, priorRev, priorDigest)) {
            throw SecurityException("manifest-replay")
        }
        var cohort = prefs.getInt("cohort", -1)
        if (cohort !in 0..99) {
            cohort = SecureRandom().nextInt(100)
        }
        val saved = prefs.edit()
            .putLong("revision", manifest.manifestRevision)
            .putString("digest", digest)
            .putInt("cohort", cohort)
            .commit()
        if (!saved) throw IllegalStateException("manifest-checkpoint-failed")

        val abiCompatible = manifest.supportedAbis.any { it in Build.SUPPORTED_ABIS }
        val installedRevoked = installedCode in manifest.revokedVersionCodes
        val decision = UpdatePolicy.decide(
            enabled = manifest.enabled,
            installedVersionCode = installedCode,
            targetVersionCode = manifest.versionCode,
            minSupportedVersionCode = manifest.minSupportedVersionCode,
            installedRevoked = installedRevoked,
            abiCompatible = abiCompatible,
            deviceSdk = Build.VERSION.SDK_INT,
            minAndroidSdk = manifest.minAndroidSdk,
            cohort = cohort,
            rolloutPercentage = manifest.rolloutPercentage,
        )
        return AuthorizedRelease(
            manifest = manifest,
            payloadJson = payloadJson,
            digest = digest,
            decision = decision,
        )
    }

    fun freshEligible(
        context: Context,
        expectedDigest: String,
        trust: UpdateTrustConfig = UpdateTrustPins.config,
    ): AuthorizedRelease {
        require(HEX_64.matches(expectedDigest)) { "invalid-release-digest" }
        return fresh(context, trust).also { it.requireEligible(expectedDigest) }
    }

    private fun decodeStrictBase64(value: String, limit: Int): ByteArray {
        val maxLen = 4 * ((limit + 2) / 3)
        if (value.isEmpty() || value.length > maxLen || !BASE64_REGEX.matches(value)) {
            throw SecurityException("invalid-base64")
        }
        val bytes = Base64.decode(value, Base64.NO_WRAP)
        if (bytes.isEmpty() || bytes.size > limit || Base64.encodeToString(bytes, Base64.NO_WRAP) != value) {
            throw SecurityException("invalid-base64")
        }
        return bytes
    }

    private fun decodeStrictUtf8(bytes: ByteArray): String = StandardCharsets.UTF_8
        .newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)
        .decode(ByteBuffer.wrap(bytes))
        .toString()
}
