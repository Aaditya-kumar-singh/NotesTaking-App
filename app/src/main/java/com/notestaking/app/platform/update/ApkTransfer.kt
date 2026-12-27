package com.notestaking.app.platform.update

import com.notestaking.app.core.update.UpdatePolicy
import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStreamReader
import java.io.InterruptedIOException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.UnknownHostException
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLException

/**
 * Resumable HTTPS APK transfer with strict GitHub asset redirect allowlisting, strong ETag
 * checkpointing, free-space verification, SHA-256 verification, and mandatory archive check.
 */
class ApkTransfer {
    private val active = AtomicBoolean(false)

    @Volatile
    private var cancelled = false

    @Volatile
    private var connection: HttpsURLConnection? = null

    fun interface ProgressListener {
        fun report(receivedBytes: Long, totalBytes: Long)
    }

    fun interface ArchiveCheck {
        fun verify(file: File)
    }

    private class Retryable(message: String, val delayMs: Long) : IOException(message)

    @Synchronized
    fun cancel(): Boolean {
        if (!active.get()) return false
        cancelled = true
        connection?.disconnect()
        return true
    }

    private fun checkCancelled() {
        if (cancelled || Thread.currentThread().isInterrupted) {
            throw InterruptedIOException("download-cancelled")
        }
    }

    private fun waitRetry(delayMs: Long) {
        if (delayMs < 0L || delayMs > 30_000L) throw IOException("download-retry-later")
        val deadline = System.nanoTime() + delayMs * 1_000_000L
        while (System.nanoTime() < deadline) {
            checkCancelled()
            try {
                Thread.sleep(minOf(200L, maxOf(1L, (deadline - System.nanoTime()) / 1_000_000L)))
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                checkCancelled()
            }
        }
    }

    private fun open(initial: URI, offset: Long, etag: String?): HttpsURLConnection {
        var uri = initial
        for (hops in 0..5) {
            checkCancelled()
            val conn = uri.toURL().openConnection() as HttpsURLConnection
            connection = conn
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 15_000
            conn.readTimeout = 60_000
            conn.setRequestProperty("Accept-Encoding", "identity")
            conn.setRequestProperty("Accept", "application/octet-stream")
            conn.useCaches = false
            if (offset > 0L && etag != null) {
                conn.setRequestProperty("Range", "bytes=$offset-")
                conn.setRequestProperty("If-Range", etag)
            }
            val status = conn.responseCode
            if (status in listOf(301, 302, 303, 307, 308)) {
                val location = conn.getHeaderField("Location") ?: ""
                conn.disconnect()
                connection = null
                val next = try {
                    uri.resolve(location)
                } catch (_: IllegalArgumentException) {
                    throw SecurityException("invalid-redirect")
                }
                if (!UpdatePolicy.allowedAssetRedirect(next)) {
                    throw SecurityException("untrusted-redirect")
                }
                uri = next
                continue
            }
            if (status in listOf(408, 429, 500, 502, 503, 504)) {
                val delay = parseRetryAfterMs(conn.getHeaderField("Retry-After"))
                conn.disconnect()
                connection = null
                throw Retryable("download-http-$status", delay)
            }
            if (status != 200 && !(offset > 0L && (status == 206 || status == 416))) {
                conn.disconnect()
                connection = null
                throw IOException("download-http-$status")
            }
            return conn
        }
        throw IOException("download-redirect-limit")
    }

    fun download(
        directory: File,
        repo: String,
        tag: String,
        sizeBytes: Long,
        expectedSha256: String,
        progress: ProgressListener,
        archiveCheck: ArchiveCheck,
        abi: String? = null,
    ): File {
        val url = UpdatePolicy.canonicalReleaseUri(repo, tag, abi)
        UpdatePolicy.requiredFreeBytes(sizeBytes)
        require(HEX_64.matches(expectedSha256)) { "invalid-transfer" }

        synchronized(this) {
            check(active.compareAndSet(false, true)) { "download-already-active" }
            cancelled = false
        }

        val part = File(directory, "$tag.part.apk")
        val complete = File(directory, "$tag.apk")
        val checkpoint = File(directory, "$tag.resume")
        val identity = "$repo/$tag/${abi ?: "universal"}:$sizeBytes:${expectedSha256.lowercase(Locale.ROOT)}"
        var promoted = false
        var preserve = false
        try {
            if (!directory.isDirectory && !directory.mkdirs()) {
                throw IOException("update-directory-unavailable")
            }
            checkCancelled()
            if (complete.isFile) {
                try {
                    verifyBytes(complete, sizeBytes, expectedSha256)
                    archiveCheck.verify(complete)
                    checkCancelled()
                    clearPartial(part, checkpoint)
                    progress.report(sizeBytes, sizeBytes)
                    promoted = true
                    return complete
                } catch (e: InterruptedIOException) {
                    throw e
                } catch (_: Exception) {
                    remove(complete)
                }
            }

            for (attempt in 0 until 3) {
                checkCancelled()
                val etag = readCheckpoint(part, checkpoint, identity, sizeBytes)
                if (etag == null) clearPartial(part, checkpoint)
                var offset = if (etag == null) 0L else part.length()
                if (directory.usableSpace < UpdatePolicy.requiredFreeBytes(sizeBytes) - offset) {
                    throw IOException("insufficient-storage")
                }
                try {
                    val conn = try {
                        open(url, offset, etag)
                    } catch (_: SocketTimeoutException) {
                        throw Retryable("download-network-interrupted", 0L)
                    } catch (_: UnknownHostException) {
                        throw Retryable("download-network-interrupted", 0L)
                    } catch (_: SocketException) {
                        throw Retryable("download-network-interrupted", 0L)
                    }

                    val status = conn.responseCode
                    val encoding = conn.getHeaderField("Content-Encoding")
                    if (encoding != null && !encoding.equals("identity", ignoreCase = true)) {
                        throw SecurityException("unexpected-content-encoding")
                    }
                    val contentType = conn.contentType
                    if (contentType != null && contentType.lowercase(Locale.ROOT).startsWith("text/")) {
                        throw SecurityException("unexpected-content-type")
                    }
                    val responseEtag = conn.getHeaderField("ETag")
                    val expectedRange = "bytes $offset-${sizeBytes - 1}/$sizeBytes"
                    if (status == 416 || (status == 206 &&
                            (etag == null || etag != responseEtag || conn.getHeaderField("Content-Range") != expectedRange))
                    ) {
                        clearPartial(part, checkpoint)
                        progress.report(0L, sizeBytes)
                        throw Retryable("download-range-reset", 0L)
                    }
                    if (status == 200) {
                        clearPartial(part, checkpoint)
                        offset = 0L
                        if (isStrongEtag(responseEtag)) {
                            writeCheckpoint(checkpoint, identity, responseEtag!!)
                        }
                    }
                    val contentLength = conn.contentLengthLong
                    if (contentLength >= 0L && contentLength != sizeBytes - offset) {
                        throw SecurityException("unexpected-content-length")
                    }

                    var total = offset
                    var lastReport = offset
                    progress.report(offset, sizeBytes)

                    val stream = try {
                        conn.inputStream
                    } catch (_: SocketTimeoutException) {
                        throw Retryable("download-network-interrupted", 0L)
                    } catch (_: SocketException) {
                        throw Retryable("download-network-interrupted", 0L)
                    }

                    BufferedInputStream(stream).use { input ->
                        FileOutputStream(part, offset > 0L).use { out ->
                            val buf = ByteArray(64 * 1024)
                            try {
                                while (true) {
                                    checkCancelled()
                                    val n = try {
                                        input.read(buf)
                                    } catch (e: SSLException) {
                                        throw e
                                    } catch (_: IOException) {
                                        throw Retryable("download-network-interrupted", 0L)
                                    }
                                    if (n == -1) break
                                    if (n == 0) continue
                                    total += n
                                    if (total > sizeBytes) throw SecurityException("download-size-exceeded")
                                    out.write(buf, 0, n)
                                    if (total - lastReport >= 256 * 1024 || total == sizeBytes) {
                                        progress.report(total, sizeBytes)
                                        lastReport = total
                                    }
                                }
                            } finally {
                                out.fd.sync()
                            }
                        }
                    }
                    if (total != sizeBytes) throw Retryable("download-incomplete", 0L)
                    break
                } catch (e: Retryable) {
                    checkCancelled()
                    if (attempt == 2) {
                        preserve = readCheckpoint(part, checkpoint, identity, sizeBytes) != null
                        throw e
                    }
                    waitRetry(maxOf(e.delayMs, 500L shl attempt))
                } finally {
                    val current = connection
                    connection = null
                    current?.disconnect()
                }
            }

            checkCancelled()
            verifyBytes(part, sizeBytes, expectedSha256)
            archiveCheck.verify(part)
            checkCancelled()
            remove(checkpoint)
            if (!part.renameTo(complete)) throw IOException("update-file-promotion-failed")
            promoted = true
            return complete
        } finally {
            val current = connection
            connection = null
            current?.disconnect()
            try {
                if (!promoted && (!preserve || cancelled)) {
                    clearPartial(part, checkpoint)
                }
            } finally {
                synchronized(this) { active.set(false) }
            }
        }
    }

    companion object {
        private val HEX_64 = Regex("[a-fA-F0-9]{64}")
        private val STRONG_ETAG = Regex("\"[\\x21\\x23-\\x7e]*\"")

        fun verifyBytes(file: File, expectedSize: Long, expectedSha256: String) {
            if (expectedSize <= 0L || expectedSize > UpdatePolicy.MAX_APK_BYTES ||
                !HEX_64.matches(expectedSha256) || !file.isFile || file.length() != expectedSize
            ) {
                throw SecurityException("apk-size-or-hash-invalid")
            }
            val md = MessageDigest.getInstance("SHA-256")
            var total = 0L
            BufferedInputStream(FileInputStream(file)).use { input ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n == -1) break
                    total += n
                    if (total > expectedSize) throw SecurityException("apk-size-mismatch")
                    md.update(buf, 0, n)
                }
            }
            val hex = md.digest().joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 0xff) }
            if (total != expectedSize || !hex.equals(expectedSha256, ignoreCase = true)) {
                throw SecurityException("apk-checksum-mismatch")
            }
        }

        private fun isStrongEtag(value: String?): Boolean =
            value != null && value.length <= 256 && STRONG_ETAG.matches(value)

        private fun parseRetryAfterMs(value: String?): Long {
            if (value == null) return 0L
            val seconds = value.toLongOrNull() ?: return Long.MAX_VALUE
            return if (seconds > 30L) Long.MAX_VALUE else maxOf(0L, seconds) * 1000L
        }

        private fun remove(file: File) {
            if (file.exists() && !file.delete()) throw IOException("update-file-cleanup-failed")
        }

        private fun clearPartial(part: File, checkpoint: File) {
            remove(checkpoint)
            remove(part)
        }

        private fun readCheckpoint(part: File, checkpoint: File, identity: String, sizeBytes: Long): String? {
            if (!part.isFile || !checkpoint.isFile || checkpoint.length() > 1024L ||
                part.length() <= 0L || part.length() >= sizeBytes
            ) {
                return null
            }
            BufferedReader(InputStreamReader(FileInputStream(checkpoint), StandardCharsets.UTF_8)).use { reader ->
                val saved = reader.readLine()
                val etag = reader.readLine()
                return if (identity == saved && isStrongEtag(etag) && reader.readLine() == null) etag else null
            }
        }

        private fun writeCheckpoint(checkpoint: File, identity: String, etag: String) {
            FileOutputStream(checkpoint, false).use { out ->
                out.write("$identity\n$etag\n".toByteArray(StandardCharsets.UTF_8))
                out.fd.sync()
            }
        }
    }
}
