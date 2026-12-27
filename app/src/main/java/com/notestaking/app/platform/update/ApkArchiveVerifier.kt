package com.notestaking.app.platform.update

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import com.notestaking.app.core.update.ManifestSignature
import java.io.File
import java.util.Locale
import java.util.zip.ZipFile

/** Strict same-certificate APK archive verifier. */
internal object ApkArchiveVerifier {
    @Suppress("DEPRECATION")
    private fun versionCodeOf(info: PackageInfo): Long =
        if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()

    @Suppress("DEPRECATION")
    private fun certificatesOf(info: PackageInfo): Set<String> {
        val signers = if (Build.VERSION.SDK_INT >= 28) {
            info.signingInfo?.apkContentsSigners ?: emptyArray()
        } else {
            info.signatures ?: emptyArray()
        }
        return signers.map { ManifestSignature.sha256Hex(it.toByteArray()) }.toSet()
    }

    @Suppress("DEPRECATION")
    fun verify(context: Context, file: File, expectedVersionCode: Long, expectedCertificate: String) {
        val pm = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= 28) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            PackageManager.GET_SIGNATURES
        }
        val installed = pm.getPackageInfo(context.packageName, flags)
        val archive = pm.getPackageArchiveInfo(file.absolutePath, flags)
            ?: throw SecurityException("invalid-apk-archive")

        if (archive.packageName != context.packageName) {
            throw SecurityException("apk-package-mismatch")
        }
        if (versionCodeOf(archive) != expectedVersionCode || expectedVersionCode <= versionCodeOf(installed)) {
            throw SecurityException("apk-version-mismatch")
        }

        val expected = expectedCertificate.lowercase(Locale.ROOT)
        val installedCerts = certificatesOf(installed)
        if (installedCerts != setOf(expected) || certificatesOf(archive) != installedCerts) {
            throw SecurityException("apk-signing-certificate-mismatch")
        }

        val appInfo = archive.applicationInfo ?: throw SecurityException("missing-apk-application-info")
        if (appInfo.minSdkVersion > Build.VERSION.SDK_INT) {
            throw SecurityException("apk-android-version-incompatible")
        }

        ZipFile(file).use { zip ->
            if (zip.getEntry("AndroidManifest.xml") == null) {
                throw SecurityException("missing-apk-manifest")
            }
            val nativeAbis = mutableSetOf<String>()
            val entries = zip.entries()
            while (entries.hasMoreElements()) {
                val name = entries.nextElement().name
                if (name.startsWith("lib/") && name.endsWith(".so")) {
                    val abi = name.split('/').getOrNull(1)
                    if (!abi.isNullOrEmpty()) nativeAbis.add(abi)
                }
            }
            if (nativeAbis.isNotEmpty() && Build.SUPPORTED_ABIS.none { it in nativeAbis }) {
                throw SecurityException("apk-architecture-incompatible")
            }
        }
    }
}
