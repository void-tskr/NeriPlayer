package com.dsh.unzip.ui.her

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID

/**
 * Same-directory, write-then-replace primitive. The destination is never deleted first:
 * a failed write/replace leaves the previous file in place.
 */
internal object PrologueHerAtomicFile {
    internal suspend fun write(target: File, bytes: ByteArray): Result<Unit> =
        withContext(Dispatchers.IO) { runCatching { writeBlocking(target, bytes) } }

    /**
     * Exposed for JVM tests. [mover] is a test seam; production always uses the default
     * atomic-or-same-filesystem replace.
     */
    internal fun writeBlocking(
        target: File,
        bytes: ByteArray,
        mover: (File, File) -> Unit = ::replace
    ) {
        val parent = target.parentFile ?: error("target has no parent: $target")
        if (!parent.exists() && !parent.mkdirs()) {
            error("cannot create parent directory: $parent")
        }
        val temp = File(parent, ".${target.name}.${UUID.randomUUID()}.tmp")
        cleanupStaleTemps(parent, target)
        try {
            FileOutputStream(temp).use { output ->
                output.write(bytes)
                output.flush()
                output.fd.sync()
            }
            if (temp.length() != bytes.size.toLong()) {
                error("temporary file length mismatch")
            }
            if (!sameSha256(temp, bytes)) {
                error("temporary file verification failed")
            }
            mover(temp, target)
            if (!target.isFile || target.length() != bytes.size.toLong()) {
                error("replaced file verification failed")
            }
        } catch (error: Throwable) {
            runCatching {
                if (temp.exists()) temp.delete()
            }
            throw error
        }
    }

    private fun replace(temp: File, target: File) {
        try {
            Files.move(
                temp.toPath(),
                target.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING
            )
        } catch (_: AtomicMoveNotSupportedException) {
            // Same-directory rename is the best fallback; it still never deletes target first.
            Files.move(
                temp.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING
            )
        }
    }

    private fun cleanupStaleTemps(parent: File, target: File) {
        val prefix = ".${target.name}."
        val cutoff = System.currentTimeMillis() - 24L * 60L * 60L * 1000L
        runCatching {
            parent.listFiles()
                ?.filter { it.isFile && it.name.startsWith(prefix) && it.name.endsWith(".tmp") }
                ?.filter { it.lastModified() < cutoff }
                ?.forEach { it.delete() }
        }
    }

    private fun sameSha256(file: File, expected: ByteArray): Boolean {
        val expectedDigest = MessageDigest.getInstance("SHA-256").digest(expected)
        val actualDigest = MessageDigest.getInstance("SHA-256").apply {
            file.inputStream().use { input ->
                val buffer = ByteArray(8 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    update(buffer, 0, read)
                }
            }
        }.digest()
        return expectedDigest.contentEquals(actualDigest)
    }
}
