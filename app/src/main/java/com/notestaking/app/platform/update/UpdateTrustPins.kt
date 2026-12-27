package com.notestaking.app.platform.update

import com.notestaking.app.BuildConfig
import com.notestaking.app.core.update.UpdateTrustConfig
import java.util.Locale

/**
 * Compiled release trust boundary for NotesTaking App.
 *
 * Values are injected deterministically from `app/updater-trust.properties` (or optional
 * gitignored `updater-trust.local.properties` / CI variables) via Gradle `BuildConfig`, so
 * local APK builds and GitHub Actions APK builds share the exact same trust configuration.
 */
object UpdateTrustPins {
    val REPO: String = BuildConfig.UPDATER_REPO.trim()
    val CHANNEL: String = BuildConfig.UPDATER_CHANNEL.trim()
    val PACKAGE: String = BuildConfig.APPLICATION_ID

    // 64-char lowercase hex SHA-256 of the expected APK signing certificate.
    val CERTIFICATE_SHA256: String = BuildConfig.UPDATER_CERT_SHA256
        .replace(":", "")
        .trim()
        .lowercase(Locale.ROOT)

    // Map of keyId (64-char lowercase hex SHA-256 of SPKI DER bytes) -> Base64 SPKI public key.
    val MANIFEST_PUBLIC_KEYS: Map<String, String> = run {
        val id = BuildConfig.UPDATER_KEY_ID.trim().lowercase(Locale.ROOT)
        val spki = BuildConfig.UPDATER_SPKI_BASE64.trim()
        if (id.isNotEmpty() && spki.isNotEmpty()) mapOf(id to spki) else emptyMap()
    }

    val config: UpdateTrustConfig = UpdateTrustConfig(
        repo = REPO,
        channel = CHANNEL,
        packageName = PACKAGE,
        certificateSha256 = CERTIFICATE_SHA256,
        keys = MANIFEST_PUBLIC_KEYS,
    )
}
