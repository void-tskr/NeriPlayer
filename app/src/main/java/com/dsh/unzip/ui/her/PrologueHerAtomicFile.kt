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

internal class PrologueHerRollbackRecoveryPendingException(message: String) :
    IllegalStateException(message)

/**
 * Same-directory, write-then-replace primitive.
 *
 * The previous target is copied to a rollback file before replacement and the final
 * target is verified by SHA-256. A detected failure restores the rollback file.
 * The destination is never deleted before the replacement attempt.
 *
 * A rollback is paired with a metadata file containing the expected SHA-256 of the
 * replacement. If the process dies, [recoverPendingRollbacks] can distinguish a
 * completed replacement (target matches the expected hash) from an interrupted one
 * (restore the rollback). Rollback files are never treated as ordinary temp files.
 */
internal object PrologueHerAtomicFile {
    private const val META_EXPECTED_SHA = "expectedSha256="

    internal suspend fun write(target: File, bytes: ByteArray): Result<Unit> =
        withContext(Dispatchers.IO) { runCatching { writeBlocking(target, bytes) } }

    /**
     * Exposed for JVM tests. [mover] is a test seam; production uses [replace].
     * [rollbackMover] is also a test seam; production uses [restoreRollback].
     */
    internal fun writeBlocking(
        target: File,
        bytes: ByteArray,
        prepareRollback: (File) -> File = { target -> createRollback(target) },
        rollbackMover: (File, File) -> Unit = ::restoreRollback,
        mover: (File, File) -> Unit = ::replace
    ) {
        val parent = target.parentFile ?: error("target has no parent: $target")
        if (!parent.exists() && !parent.mkdirs()) {
            error("cannot create parent directory: $parent")
        }
        // Resolve any rollback left by a previous process before starting a new write.
        recoverPendingRollbacks(target)
        cleanupStaleTempFiles(target)

        val temp = File(parent, writeTempPrefix(target) + "${UUID.randomUUID()}.tmp")
        val hadTarget = target.isFile
        var rollback: File? = null
        var rollbackMeta: File? = null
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
                rollback = prepareRollback(target)
                rollbackMeta = createRollbackMeta(rollback, bytes)
            }
            mover(temp, target)
            syncDirectory(parent)
            if (!target.isFile || !sameSha256(target, bytes)) {
                error("replaced file SHA-256 verification failed")
            }
            // The target is verified. Only now is the old-data rollback safe to discard.
            discardRollback(rollback, rollbackMeta)
            syncDirectory(parent)
        } catch (error: Throwable) {
            if (rollback?.exists() == true) {
                if (runCatching { rollbackMover(rollback!!, target) }.isSuccess) {
                    // restoreRollback verifies the target before returning.
                    discardRollback(rollback, rollbackMeta)
                } else {
                    keepRollback = true
                }
            } else if (!hadTarget && target.isFile) {
                runCatching { target.delete() }
            }
            throw error
        } finally {
            runCatching { if (temp.exists()) temp.delete() }
            if (!keepRollback) {
                discardRollback(rollback, rollbackMeta)
            }
        }
    }

    /**
     * Recover a rollback left by a process crash. A leftover target that matches the
     * expected replacement hash is kept and the rollback is discarded; otherwise the
     * rollback is restored and verified. If recovery cannot be verified, both the
     * rollback and its metadata are preserved.
     */
    internal fun recoverPendingRollbacks(target: File) {
        val parent = target.parentFile ?: return
        val rollbackPrefix = rollbackPrefix(target)
        val files = parent.listFiles()
            ?.filter { it.isFile && it.name.startsWith(rollbackPrefix) }
            ?: return
        val formalRollbacks = files.filter { it.name.endsWith(".bak") }
        val legacyRollbacks = files.filter { it.name.endsWith(".tmp") }
        val metas = files.filter { it.name.endsWith(".meta") }

        // Preparation files are never considered published rollbacks. They are ignored
        // here and must not affect the current target. A target is not touched until a
        // verified preparation has been atomically published as .bak.
        if (legacyRollbacks.isNotEmpty()) {
            throw PrologueHerRollbackRecoveryPendingException(
                "legacy .tmp rollback preserved for manual recovery: " +
                    legacyRollbacks.joinToString { it.name }
            )
        }
        if (formalRollbacks.size > 1) {
            throw PrologueHerRollbackRecoveryPendingException(
                "multiple formal rollbacks require manual review: " +
                    formalRollbacks.joinToString { it.name }
            )
        }
        if (formalRollbacks.isEmpty()) {
            validateOrphanMetadata(target, metas)
            return
        }

        val rollback = formalRollbacks.single()
        val meta = metaFileFor(rollback)
        val expected = readExpectedSha(meta)
        if (expected != null) {
            if (target.isFile && sha256Hex(target.readBytes()) == expected) {
                // The replacement completed; the old-data copy is no longer needed.
                discardRollback(rollback, meta)
                return
            }
            // A formal rollback is published only after complete copy+sync+hash
            // verification, so it is safe to use for recovery.
            val oldBytes = rollback.readBytes()
            restoreRollback(rollback, target)
            if (!sameSha256(target, oldBytes)) {
                error("rollback recovery verification failed")
            }
            discardRollback(rollback, meta)
            return
        }

        // No valid expected hash: the formal rollback may be complete, but we cannot
        // prove the relationship safely. If target already equals it, cleanup is safe;
        // otherwise preserve everything for manual recovery.
        if (target.isFile && sameSha256(target, rollback.readBytes())) {
            discardRollback(rollback, meta)
            return
        }
        throw PrologueHerRollbackRecoveryPendingException(
            "rollback ${rollback.name} has no verified replacement hash and target differs"
        )
    }

    private fun validateOrphanMetadata(target: File, metas: List<File>) {
        val unresolved = metas.filter { meta ->
            val expected = readExpectedSha(meta)
            if (expected != null && target.isFile && sha256Hex(target.readBytes()) == expected) {
                runCatching { meta.delete() }
                false
            } else {
                true
            }
        }
        if (unresolved.isNotEmpty()) {
            throw PrologueHerRollbackRecoveryPendingException(
                "orphan rollback metadata requires manual review: " +
                    unresolved.joinToString { it.name }
            )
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

    internal fun createRollback(
        target: File,
        publish: (File, File) -> Unit = { prepare, rollback ->
            publishRollbackAtomically(prepare, rollback)
        }
    ): File {
        val parent = target.parentFile ?: error("target has no parent: $target")
        val uuid = UUID.randomUUID()
        val prepare = File(parent, rollbackPrefix(target) + "$uuid.prepare")
        val rollback = File(parent, rollbackPrefix(target) + "$uuid.bak")
        val bytes = target.readBytes()
        var prepareVerified = false
        try {
            FileOutputStream(prepare).use { output ->
                output.write(bytes)
                output.flush()
                output.fd.sync()
            }
            if (prepare.length() != bytes.size.toLong() || !sameSha256(prepare, bytes)) {
                error("rollback prepare file verification failed")
            }
            prepareVerified = true
            // Rollback publication is stricter than ordinary target replacement:
            // it must be a same-directory ATOMIC_MOVE and never falls back to copy/move.
            publish(prepare, rollback)
            syncDirectory(parent)
            if (!rollback.isFile || rollback.length() != bytes.size.toLong() ||
                !sameSha256(rollback, bytes)
            ) {
                error("published rollback verification failed")
            }
        } catch (error: Throwable) {
            runCatching { if (rollback.exists()) rollback.delete() }
            // A verified prepare may remain for diagnosis; it is never a valid rollback.
            if (!prepareVerified) {
                runCatching { if (prepare.exists()) prepare.delete() }
            }
            throw error
        }
        return rollback
    }

    /**
     * Strict rollback publication: same-directory ATOMIC_MOVE only. There is no
     * REPLACE_EXISTING/copy fallback here; unsupported filesystems fail closed.
     */
    internal fun publishRollbackAtomically(
        prepare: File,
        rollback: File,
        atomicMove: (File, File) -> Unit = { source, destination ->
            Files.move(
                source.toPath(),
                destination.toPath(),
                StandardCopyOption.ATOMIC_MOVE
            )
        }
    ) {
        try {
            atomicMove(prepare, rollback)
        } catch (error: AtomicMoveNotSupportedException) {
            throw IllegalStateException("rollback publication requires ATOMIC_MOVE", error)
        }
    }

    private fun createRollbackMeta(rollback: File, expectedTarget: ByteArray): File {
        val meta = metaFileFor(rollback)
        val text = "$META_EXPECTED_SHA${sha256Hex(expectedTarget)}\n"
        try {
            FileOutputStream(meta).use { output ->
                output.write(text.toByteArray(Charsets.UTF_8))
                output.flush()
                output.fd.sync()
            }
            return meta
        } catch (error: Throwable) {
            runCatching { meta.delete() }
            throw error
        }
    }

    /**
     * Restore the rollback without consuming it. The rollback is deleted only by the
     * caller after [restoreRollback] has verified the restored target.
     */
    private fun restoreRollback(rollback: File, target: File) {
        val bytes = rollback.readBytes()
        writeBytesWithoutRollback(target, bytes)
        if (!sameSha256(target, bytes)) {
            error("rollback restore verification failed")
        }
    }

    private fun writeBytesWithoutRollback(target: File, bytes: ByteArray) {
        val parent = target.parentFile ?: error("target has no parent: $target")
        if (!parent.exists() && !parent.mkdirs()) {
            error("cannot create parent directory: $parent")
        }
        val temp = File(parent, writeTempPrefix(target) + "${UUID.randomUUID()}.tmp")
        try {
            FileOutputStream(temp).use { output ->
                output.write(bytes)
                output.flush()
                output.fd.sync()
            }
            if (temp.length() != bytes.size.toLong() || !sameSha256(temp, bytes)) {
                error("restore temporary file verification failed")
            }
            replace(temp, target)
            syncDirectory(parent)
            if (!target.isFile || !sameSha256(target, bytes)) {
                error("restore target verification failed")
            }
        } finally {
            runCatching { if (temp.exists()) temp.delete() }
        }
    }

    private fun discardRollback(rollback: File?, meta: File?) {
        val rollbackGone = rollback?.let { file ->
            !file.exists() || runCatching { file.delete() }.getOrDefault(false)
        } ?: true
        if (rollbackGone) {
            runCatching { meta?.delete() }
        }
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

    /**
     * Cleanup only ordinary write temporaries. Rollback (.bak/.tmp) and rollback
     * metadata files are deliberately excluded; they require recovery or an explicit
     * safe discard.
     */
    internal fun cleanupStaleTempFiles(target: File) {
        val parent = target.parentFile ?: return
        val prefix = writeTempPrefix(target)
        val cutoff = System.currentTimeMillis() - 24L * 60L * 60L * 1000L
        runCatching {
            parent.listFiles()
                ?.filter { it.isFile && it.name.startsWith(prefix) && it.name.endsWith(".tmp") }
                ?.filter { it.lastModified() < cutoff }
                ?.forEach { it.delete() }
        }
    }

    private fun writeTempPrefix(target: File): String = ".${target.name}.write."

    private fun rollbackPrefix(target: File): String = ".${target.name}.rollback."

    private fun metaFileFor(rollback: File): File {
        val name = rollback.name
        val base = when {
            name.endsWith(".bak") -> name.removeSuffix(".bak")
            name.endsWith(".tmp") -> name.removeSuffix(".tmp")
            else -> name
        }
        return File(rollback.parentFile, "$base.meta")
    }

    private fun readExpectedSha(meta: File): String? {
        if (!meta.isFile) return null
        val text = runCatching { meta.readText(Charsets.UTF_8) }.getOrNull() ?: return null
        return text.lineSequence()
            .firstOrNull { it.startsWith(META_EXPECTED_SHA) }
            ?.substringAfter(META_EXPECTED_SHA)
            ?.trim()
            ?.takeIf { it.length == 64 && it.all { ch -> ch in "0123456789abcdef" } }
    }

    internal fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { byte -> (byte.toInt() and 0xFF).toString(16).padStart(2, '0') }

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
