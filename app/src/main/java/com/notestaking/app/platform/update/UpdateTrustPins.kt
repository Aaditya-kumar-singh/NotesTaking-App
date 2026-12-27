package com.notestaking.app.platform.update

import com.notestaking.app.core.update.UpdateTrustConfig

/**
 * Compiled release trust boundary for NotesTaking App.
 *
 * Provision [CERTIFICATE_SHA256] (release APK signing certificate SHA-256 hex) and
 * [MANIFEST_PUBLIC_KEYS] (map of sha256(spki) -> base64 ECDSA P-256 SPKI) only in a
 * reviewed release commit before publishing `channels/production.json`.
 *
 * While unprovisioned, the in-app updater stays safely disabled and never trusts
 * unverified or caller-supplied update URLs.
 */
object UpdateTrustPins {
    const val REPO = "Aaditya-kumar-singh/NotesTaking-App"
    const val CHANNEL = "production"
    const val PACKAGE = "com.notestaking.app"

    // 64-char lowercase hex SHA-256 of the release APK signing certificate.
    const val CERTIFICATE_SHA256 = ""

    // Map of keyId (64-char lowercase hex SHA-256 of SPKI DER bytes) -> Base64 SPKI public key.
    val MANIFEST_PUBLIC_KEYS: Map<String, String> = emptyMap()

    val config: UpdateTrustConfig = UpdateTrustConfig(
        repo = REPO,
        channel = CHANNEL,
        packageName = PACKAGE,
        certificateSha256 = CERTIFICATE_SHA256,
        keys = MANIFEST_PUBLIC_KEYS,
    )
}
