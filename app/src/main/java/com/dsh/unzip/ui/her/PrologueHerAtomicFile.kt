package com.dsh.unzip.ui.her

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.nio.channels.FileChannel
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.util.UUID

/**
 * Same-directory, write-then-replace primitive.
 *
 * The previous target is copied to a rollback file before replacement and the final
 * target is verified by SHA-256. A detected failure restores the rollback file.
 * The destination is never deleted before the replacement attempt.
 */
internal object PrologueHerAtomicFile {
    internal suspend fun write(target: File, bytes: ByteArray): Result<Unit> =
        withContext(Dispatchers.IO) { runCatching { writeBlocking(target, bytes) } }

    /**
     * Exposed for JVM tests. [mover] is a test seam; production uses [replace].
     */
    internal fun writeBlocking(
        target: File,
        bytes: ByteArray,
        mover: (File, File) -> Unit = ::replace,
        rollbackMover: (File, File) -> Unit = ::restoreRollback
    ) {
        val parent = target.parentFile ?: error("target has no parent: $target")
        if (!parent.exists() && !parent.mkdirs()) {
            error("cannot create parent directory: $parent")
        }
        val temp = File(parent, ".${target.name}.write.${UUID.randomUUID()}.tmp")
        cleanupStaleWriteTemps(parent, target)
        val hadTarget = target.isFile
        var rollback: File? = null
        var keepRollback = false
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
            if (hadTarget) {
                rollback = createRollback(target)
            }
            mover(temp, target)
            syncDirectory(parent)
            if (!target.isFile || !sameSha256(target, bytes)) {
                error("replaced file SHA-256 verification failed")
            }
            // Only after the new target is verified do we discard the old-data rollback.
            runCatching { rollback?.delete() }
            syncDirectory(parent)
        } catch (error: Throwable) {
            if (rollback?.exists() == true) {
                if (runCatching { rollbackMover(rollback!!, target) }.isFailure) {
                    keepRollback = true
                }
            } else if (!hadTarget && target.isFile) {
                runCatching { target.delete() }
            }
            throw error
        } finally {
            runCatching { if (temp.exists()) temp.delete() }
            if (!keepRollback) {
                runCatching { if (rollback?.exists() == true) rollback!!.delete() }
            }
        }
    }

    /**
     * Fast path: same-directory ATOMIC_MOVE. Fallback: same-filesystem REPLACE_EXISTING,
     * still guarded by the rollback file and the SHA-256 verification in [writeBlocking].
     * This fallback is not a claim of crash atomicity; it is the safest available
     * degradation on filesystems that reject ATOMIC_MOVE.
     */
    private fun replace(temp: File, target: File) {
        try {
            Files.move(
                temp.toPath(),
                target.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(
                temp.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING
            )
        }
    }

    private fun createRollback(target: File): File {
        val parent = target.parentFile ?: error("target has no parent: $target")
        val rollback = File(parent, ".${target.name}.rollback.${UUID.randomUUID()}.bak")
        val bytes = target.readBytes()
        try {
            FileOutputStream(rollback).use { output ->
                output.write(bytes)
                output.flush()
                output.fd.sync()
            }
            if (rollback.length() != bytes.size.toLong() || !sameSha256(rollback, bytes)) {
                error("rollback file verification failed")
            }
        } catch (error: Throwable) {
            runCatching { rollback.delete() }
            throw error
        }
        return rollback
    }

    private fun restoreRollback(rollback: File, target: File) {
        try {
            Files.move(
                rollback.toPath(),
                target.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(
                rollback.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING
            )
        }
        syncDirectory(target.parentFile!!)
    }

    /**
     * Android runs on a POSIX filesystem. Java NIO directory fsync is supported on
     * supported Android releases, but some providers reject opening a directory.
     * It is therefore best-effort; the file itself is always fsynced before move.
     */
    private fun syncDirectory(directory: File) {
        runCatching {
            FileChannel.open(directory.toPath(), StandardOpenOption.READ).use { channel ->
                channel.force(true)
            }
        }
    }

    private fun cleanupStaleWriteTemps(parent: File, target: File) {
        // Deliberately excludes ".<name>.rollback.<uuid>.tmp" (old layout) and
        // ".<name>.rollback.<uuid>.bak" (current layout). A rollback file may be the only
        // remaining copy of the old data and is never removed by stale-temp cleanup.
        val prefix = ".${target.name}.write."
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
