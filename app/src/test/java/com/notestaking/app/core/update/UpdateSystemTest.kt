package com.notestaking.app.core.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.URI
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec

class UpdateSystemTest {
    private val sampleCert = "a".repeat(64)
    private val sampleApkHash = "b".repeat(64)
    private val sampleTrust = UpdateTrustConfig(
        repo = "Aaditya-kumar-singh/NotesTaking-App",
        channel = "production",
        packageName = "com.notestaking.app",
        certificateSha256 = sampleCert,
        keys = mapOf("c".repeat(64) to "AAAA"),
    )

    @Test
    fun manifestSignatureVerifiesValidP256AndRejectsTampering() {
        val gen = KeyPairGenerator.getInstance("EC")
        gen.initialize(ECGenParameterSpec("secp256r1"))
        val pair = gen.generateKeyPair()
        val spki = pair.public.encoded
        val keyId = ManifestSignature.sha256Hex(spki)
        val payload = "{\"versionCode\":2}".toByteArray(StandardCharsets.UTF_8)

        val signer = Signature.getInstance("SHA256withECDSA")
        signer.initSign(pair.private)
        signer.update(payload)
        val sig = signer.sign()

        val digest = ManifestSignature.verify(payload, sig, keyId, spki)
        assertEquals(ManifestSignature.sha256Hex(payload), digest)

        val tampered = "{\"versionCode\":3}".toByteArray(StandardCharsets.UTF_8)
        var rejected = false
        try {
            ManifestSignature.verify(tampered, sig, keyId, spki)
        } catch (_: SecurityException) {
            rejected = true
        }
        assertTrue("Tampered payload must be rejected", rejected)
    }

    @Test
    fun policyDecidesOptionalRequiredBlockedAndNone() {
        assertEquals(
            UpdateDecision.OPTIONAL,
            UpdatePolicy.decide(
                enabled = true,
                installedVersionCode = 1,
                targetVersionCode = 2,
                minSupportedVersionCode = 1,
                installedRevoked = false,
                abiCompatible = true,
                deviceSdk = 34,
                minAndroidSdk = 26,
                cohort = 10,
                rolloutPercentage = 100,
            ),
        )
        assertEquals(
            UpdateDecision.REQUIRED,
            UpdatePolicy.decide(
                enabled = true,
                installedVersionCode = 1,
                targetVersionCode = 3,
                minSupportedVersionCode = 2,
                installedRevoked = false,
                abiCompatible = true,
                deviceSdk = 34,
                minAndroidSdk = 26,
                cohort = 10,
                rolloutPercentage = 100,
            ),
        )
        assertEquals(
            UpdateDecision.BLOCKED,
            UpdatePolicy.decide(
                enabled = true,
                installedVersionCode = 1,
                targetVersionCode = 3,
                minSupportedVersionCode = 2,
                installedRevoked = false,
                abiCompatible = false,
                deviceSdk = 34,
                minAndroidSdk = 26,
                cohort = 10,
                rolloutPercentage = 100,
            ),
        )
        assertEquals(
            UpdateDecision.NONE,
            UpdatePolicy.decide(
                enabled = true,
                installedVersionCode = 2,
                targetVersionCode = 2,
                minSupportedVersionCode = 1,
                installedRevoked = false,
                abiCompatible = true,
                deviceSdk = 34,
                minAndroidSdk = 26,
                cohort = 10,
                rolloutPercentage = 100,
            ),
        )
    }

    @Test
    fun antiRollbackAndRedirectAllowlistEnforced() {
        assertTrue(UpdatePolicy.acceptsRevision(2, "d1", 1, "d0"))
        assertTrue(UpdatePolicy.acceptsRevision(2, "d1", 2, "d1"))
        assertFalse(UpdatePolicy.acceptsRevision(2, "d2", 2, "d1"))
        assertFalse(UpdatePolicy.acceptsRevision(1, "d0", 2, "d1"))

        assertTrue(UpdatePolicy.allowedAssetRedirect(URI("https", "objects.githubusercontent.com", "/asset", null)))
        assertFalse(UpdatePolicy.allowedAssetRedirect(URI("http", "objects.githubusercontent.com", "/asset", null)))
        assertFalse(UpdatePolicy.allowedAssetRedirect(URI("https", "example.com", "/app.apk", null)))
    }

    @Test
    fun parseAndValidateManifestAcceptsCanonicalPayload() {
        val releaseUri = UpdatePolicy.canonicalReleaseUri(sampleTrust.repo, "production-build-2").toString()
        val json = """
            {
              "schemaVersion": 1,
              "updaterProtocolVersion": 1,
              "manifestRevision": 1,
              "enabled": true,
              "channel": "production",
              "packageName": "com.notestaking.app",
              "versionName": "0.2.0",
              "versionCode": 2,
              "minSupportedVersionCode": 1,
              "releaseId": "production-build-2",
              "publishedAt": "2026-12-20T00:00:00Z",
              "expiresAt": "2027-01-10T00:00:00Z",
              "sizeBytes": 12582912,
              "minAndroidSdk": 26,
              "supportedAbis": ["arm64-v8a", "armeabi-v7a"],
              "apkUrl": "$releaseUri",
              "sha256": "$sampleApkHash",
              "signingCertificateSha256": "$sampleCert",
              "releaseNotes": ["Redmi Tab compatibility fix"],
              "revokedVersionCodes": [],
              "rolloutPercentage": 100
            }
        """.trimIndent()
        val nowMs = UpdatePolicy.parseTimestampUtc("2026-12-26T00:00:00Z")
        val manifest = UpdatePolicy.parseAndValidateManifest(json, sampleTrust, nowMs)
        assertEquals(2L, manifest.versionCode)
        assertEquals("0.2.0", manifest.versionName)
        assertEquals(listOf("Redmi Tab compatibility fix"), manifest.releaseNotes)
    }

    @Test
    fun parseAndValidateManifestRejectsMandatoryPartialRollout() {
        val releaseUri = UpdatePolicy.canonicalReleaseUri(sampleTrust.repo, "v0.3.0").toString()
        val json = """
            {
              "schemaVersion": 1,
              "updaterProtocolVersion": 1,
              "manifestRevision": 2,
              "enabled": true,
              "channel": "production",
              "packageName": "com.notestaking.app",
              "versionName": "0.3.0",
              "versionCode": 3,
              "minSupportedVersionCode": 2,
              "releaseId": "v0.3.0",
              "publishedAt": "2026-12-20T00:00:00Z",
              "expiresAt": "2027-01-10T00:00:00Z",
              "sizeBytes": 12582912,
              "minAndroidSdk": 26,
              "supportedAbis": ["arm64-v8a"],
              "apkUrl": "$releaseUri",
              "sha256": "$sampleApkHash",
              "signingCertificateSha256": "$sampleCert",
              "releaseNotes": ["Security fix"],
              "revokedVersionCodes": [],
              "rolloutPercentage": 50
            }
        """.trimIndent()
        val nowMs = UpdatePolicy.parseTimestampUtc("2026-12-26T00:00:00Z")
        var rejected = false
        try {
            UpdatePolicy.parseAndValidateManifest(json, sampleTrust, nowMs)
        } catch (_: SecurityException) {
            rejected = true
        }
        assertTrue("Mandatory partial rollout must be rejected", rejected)
    }

    @Test
    fun installOutcomeReconcilesTimeoutAndLostConfirmation() {
        assertEquals("installed", InstallOutcome.reconcile(2, 2, "installing", true, false, 1000, 2000))
        assertEquals("confirmation-lost", InstallOutcome.reconcile(1, 2, "confirmation-required", true, false, 1000, 2000))
        assertEquals(
            "installation-timeout",
            InstallOutcome.reconcile(1, 2, "installing", true, false, 1000, 1000 + InstallOutcome.INSTALL_TIMEOUT_MS),
        )
        assertEquals("installation-incomplete", InstallOutcome.reconcile(1, 2, "staging", true, false, 1000, 2000))
    }

    @Test
    fun cacheCleanupPrunesStaleAndOrphanFiles() {
        val dir = Files.createTempDirectory("nt-update-cache-test").toFile()
        try {
            val now = System.currentTimeMillis()
            val keepApk = File(dir, "v0.2.0.apk").apply { writeText("ok"); setLastModified(now) }
            val oldApk = File(dir, "production-build-1.apk").apply { writeText("old"); setLastModified(now) }
            val orphanPart = File(dir, "v0.2.0.part.apk").apply { writeText("part"); setLastModified(now) }

            ApkCacheCleanup.prune(dir, "v0.2.0", now, pendingSession = false)

            assertTrue(keepApk.exists())
            assertFalse(oldApk.exists())
            assertFalse(orphanPart.exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun parseAndValidateManifestSelectsSlimAbiArtifactAndFallsBackToUniversal() {
        val universalUri = UpdatePolicy.canonicalReleaseUri(sampleTrust.repo, "v0.4.0").toString()
        val arm64Uri = UpdatePolicy.canonicalReleaseUri(sampleTrust.repo, "v0.4.0", "arm64-v8a").toString()
        val arm64Hash = "d".repeat(64)
        val json = """
            {
              "schemaVersion": 1,
              "updaterProtocolVersion": 1,
              "manifestRevision": 3,
              "enabled": true,
              "channel": "production",
              "packageName": "com.notestaking.app",
              "versionName": "0.4.0",
              "versionCode": 4,
              "minSupportedVersionCode": 1,
              "releaseId": "v0.4.0",
              "publishedAt": "2026-12-20T00:00:00Z",
              "expiresAt": "2027-01-10T00:00:00Z",
              "sizeBytes": 16777216,
              "minAndroidSdk": 26,
              "supportedAbis": ["arm64-v8a", "armeabi-v7a", "x86_64"],
              "apkUrl": "$universalUri",
              "sha256": "$sampleApkHash",
              "signingCertificateSha256": "$sampleCert",
              "releaseNotes": ["Slim per-ABI APKs"],
              "revokedVersionCodes": [],
              "rolloutPercentage": 100,
              "abiArtifacts": {
                "arm64-v8a": {
                  "apkUrl": "$arm64Uri",
                  "sha256": "$arm64Hash",
                  "sizeBytes": 7340032
                }
              }
            }
        """.trimIndent()
        val nowMs = UpdatePolicy.parseTimestampUtc("2026-12-26T00:00:00Z")
        val manifest = UpdatePolicy.parseAndValidateManifest(json, sampleTrust, nowMs)

        val arm64Choice = manifest.selectArtifact(listOf("arm64-v8a", "armeabi-v7a"))
        assertEquals("arm64-v8a", arm64Choice.abi)
        assertEquals(arm64Uri, arm64Choice.apkUrl)
        assertEquals(arm64Hash, arm64Choice.sha256)
        assertEquals(7340032L, arm64Choice.sizeBytes)

        val fallbackChoice = manifest.selectArtifact(listOf("armeabi-v7a"))
        assertEquals(null, fallbackChoice.abi)
        assertEquals(universalUri, fallbackChoice.apkUrl)
        assertEquals(16777216L, fallbackChoice.sizeBytes)
    }
}
