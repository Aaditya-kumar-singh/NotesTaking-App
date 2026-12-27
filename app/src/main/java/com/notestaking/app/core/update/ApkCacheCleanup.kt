package com.notestaking.app.core.update

import java.io.File
import java.io.IOException

/** Prunes only this updater's flat, private release cache. Never recurses or follows symlinks. */
object ApkCacheCleanup {
    const val MAX_AGE_MS: Long = 7L * 24L * 60L * 60L * 1000L

    private const val TAG_PATTERN = "(?:(?:test|production)-build-[1-9][0-9]{0,9}|v[0-9]+(?:\\.[0-9]+){2}(?:[-._][A-Za-z0-9.-]+)?)"
    private val TAG_REGEX = Regex(TAG_PATTERN)
    private val FILE_REGEX = Regex("$TAG_PATTERN\\.(?:apk|part\\.apk|resume)")

    /** Caller must serialize with transfer/staging and skip while an installer session exists. */
    @Throws(IOException::class)
    fun prune(directory: File, keepTag: String?, nowMs: Long, pendingSession: Boolean) {
        if (pendingSession || !directory.exists()) return
        val parent = directory.absoluteFile.parentFile
        if (parent == null || !directory.isDirectory ||
            directory.canonicalFile != File(parent.canonicalFile, directory.name)
        ) {
            throw IOException("update-directory-unavailable")
        }
        if (keepTag != null && !TAG_REGEX.matches(keepTag)) {
            throw IllegalArgumentException("invalid-cache-release")
        }
        val root = directory.canonicalFile
        val entries = root.listFiles() ?: throw IOException("update-file-cleanup-failed")
        for (entry in entries) {
            val name = entry.name
            if (!FILE_REGEX.matches(name)) continue
            if (!entry.isFile || entry.canonicalFile != entry.absoluteFile) continue
            val current = keepTag != null && (
                name == "$keepTag.apk" ||
                    name == "$keepTag.part.apk" ||
                    name == "$keepTag.resume"
                )
            val modified = entry.lastModified()
            val expired = modified <= 0L || (nowMs >= modified && nowMs - modified >= MAX_AGE_MS)
            if ((!current || expired) && !entry.delete() && entry.exists()) {
                throw IOException("update-file-cleanup-failed")
            }
        }
        // A checkpoint and a partial must survive together; otherwise restart safely.
        if (keepTag != null) {
            val part = File(root, "$keepTag.part.apk")
            val resume = File(root, "$keepTag.resume")
            if (part.isFile != resume.isFile) {
                val orphan = if (part.isFile) part else resume
                if (orphan.canonicalFile == orphan.absoluteFile && !orphan.delete() && orphan.exists()) {
                    throw IOException("update-file-cleanup-failed")
                }
            }
        }
    }
}
