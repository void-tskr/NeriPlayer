package com.dsh.unzip.ui.her

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.security.MessageDigest

class PrologueHerAtomicFileTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun `write replaces target and leaves no temporary file`() {
        val target = File(temp.root, "state.enc")
        target.writeBytes("old".toByteArray())

        PrologueHerAtomicFile.writeBlocking(target, "new".toByteArray())

        assertArrayEquals("new".toByteArray(), target.readBytes())
        assertFalse(temp.root.listFiles().orEmpty().any { it.name.endsWith(".tmp") })
    }

    @Test
    fun `failed replace keeps old target and cleans temporary file`() {
        val target = File(temp.root, "state.enc")
        target.writeBytes("old".toByteArray())

        val failure = runCatching {
            PrologueHerAtomicFile.writeBlocking(target, "new".toByteArray()) { _, _ ->
                throw IOException("injected replace failure")
            }
        }

        assertTrue(failure.isFailure)
        assertArrayEquals("old".toByteArray(), target.readBytes())
        assertFalse(temp.root.listFiles().orEmpty().any { it.name.endsWith(".tmp") })
    }

    @Test
    fun `write creates parent directories`() {
        val target = File(temp.root, "nested/dir/state.enc")

        PrologueHerAtomicFile.writeBlocking(target, "payload".toByteArray())

        assertTrue(target.isFile)
        assertEquals("payload", String(target.readBytes()))
    }

    @Test
    fun `post replace SHA-256 mismatch restores original`() {
        val target = File(temp.root, "state.enc")
        target.writeBytes("old".toByteArray())

        val failure = runCatching {
            PrologueHerAtomicFile.writeBlocking(target, "new".toByteArray()) { _, destination ->
                destination.writeBytes("bad".toByteArray())
            }
        }

        assertTrue(failure.isFailure)
        assertArrayEquals("old".toByteArray(), target.readBytes())
    }

    @Test
    fun `stale write temp is cleaned but stale rollback files are retained`() {
        val target = File(temp.root, "state.enc")
        target.writeBytes("old".toByteArray())
        val old = System.currentTimeMillis() - 25L * 60L * 60L * 1000L
        val staleWrite = File(temp.root, ".state.enc.write.old.tmp").apply {
            writeBytes("stale".toByteArray())
            setLastModified(old)
        }
        val legacyRollback = File(temp.root, ".state.enc.rollback.legacy.tmp").apply {
            writeBytes("old".toByteArray())
            setLastModified(old)
        }
        val currentRollback = File(temp.root, ".state.enc.rollback.current.bak").apply {
            writeBytes("old".toByteArray())
            setLastModified(old)
        }
        val currentRollbackMeta = File(temp.root, ".state.enc.rollback.current.meta").apply {
            writeText("expectedSha256=${sha256Hex("new".toByteArray())}\n")
            setLastModified(old)
        }

        PrologueHerAtomicFile.cleanupStaleTempFiles(target)

        assertFalse(staleWrite.exists())
        assertTrue(legacyRollback.exists())
        assertTrue(currentRollback.exists())
        assertTrue(currentRollbackMeta.exists())
    }

    @Test
    fun `failed rollback restore keeps unique old-data backup across later cleanup`() {
        val target = File(temp.root, "state.enc")
        target.writeBytes("old".toByteArray())

        val failure = runCatching {
            PrologueHerAtomicFile.writeBlocking(
                target = target,
                bytes = "expected".toByteArray(),
                mover = { _, destination -> destination.writeBytes("new".toByteArray()) },
                rollbackMover = { _, _ -> throw IOException("injected rollback restore failure") }
            )
        }

        assertTrue(failure.isFailure)
        assertArrayEquals("new".toByteArray(), target.readBytes())
        val files = temp.root.listFiles().orEmpty()
        val rollback = files.firstOrNull { it.name.startsWith(".state.enc.rollback.") && it.name.endsWith(".bak") }
            ?: error("rollback file was not retained")
        val meta = files.firstOrNull { it.name.startsWith(".state.enc.rollback.") && it.name.endsWith(".meta") }
            ?: error("rollback metadata was not retained")
        assertArrayEquals("old".toByteArray(), rollback.readBytes())

        PrologueHerAtomicFile.cleanupStaleTempFiles(target)

        assertTrue(rollback.exists())
        assertTrue(meta.exists())
        assertArrayEquals("old".toByteArray(), rollback.readBytes())
    }

    @Test
    fun `crash recovery keeps verified replacement and removes rollback`() {
        val target = File(temp.root, "state.enc")
        target.writeBytes("new".toByteArray())
        val rollback = File(temp.root, ".state.enc.rollback.crash.bak")
        rollback.writeBytes("old".toByteArray())
        val meta = File(temp.root, ".state.enc.rollback.crash.meta")
        meta.writeText("expectedSha256=${sha256Hex("new".toByteArray())}\n")

        PrologueHerAtomicFile.recoverPendingRollbacks(target)

        assertArrayEquals("new".toByteArray(), target.readBytes())
        assertFalse(rollback.exists())
        assertFalse(meta.exists())
    }

    @Test
    fun `crash recovery restores old data when replacement is not verified`() {
        val target = File(temp.root, "state.enc")
        target.writeBytes("corrupt".toByteArray())
        val rollback = File(temp.root, ".state.enc.rollback.crash.bak")
        rollback.writeBytes("old".toByteArray())
        val meta = File(temp.root, ".state.enc.rollback.crash.meta")
        meta.writeText("expectedSha256=${sha256Hex("new".toByteArray())}\n")

        PrologueHerAtomicFile.recoverPendingRollbacks(target)

        assertArrayEquals("old".toByteArray(), target.readBytes())
        assertFalse(rollback.exists())
        assertFalse(meta.exists())
    }

    @Test
    fun `legacy tmp rollback is preserved and never overwrites a valid target`() {
        val target = File(temp.root, "state.enc")
        target.writeBytes("valid".toByteArray())
        val rollback = File(temp.root, ".state.enc.rollback.legacy.tmp")
        rollback.writeBytes("partial".toByteArray())

        val failure = runCatching { PrologueHerAtomicFile.recoverPendingRollbacks(target) }

        assertTrue(failure.exceptionOrNull() is PrologueHerRollbackRecoveryPendingException)
        assertArrayEquals("valid".toByteArray(), target.readBytes())
        assertTrue(rollback.exists())
    }

    @Test
    fun `prepare leftover is ignored and does not overwrite target`() {
        val target = File(temp.root, "state.enc")
        target.writeBytes("valid".toByteArray())
        val prepare = File(temp.root, ".state.enc.rollback.crash.prepare")
        prepare.writeBytes("partial".toByteArray())

        PrologueHerAtomicFile.recoverPendingRollbacks(target)

        assertArrayEquals("valid".toByteArray(), target.readBytes())
        assertTrue(prepare.exists())
    }

    @Test
    fun `interrupted rollback copy leaves target intact`() {
        val target = File(temp.root, "state.enc")
        target.writeBytes("old".toByteArray())
        val prepare = File(temp.root, ".state.enc.rollback.crash.prepare")

        val failure = runCatching {
            PrologueHerAtomicFile.writeBlocking(
                target = target,
                bytes = "new".toByteArray(),
                prepareRollback = {
                    prepare.writeBytes("partial".toByteArray())
                    throw IOException("interrupted during rollback copy")
                }
            )
        }

        assertTrue(failure.isFailure)
        assertArrayEquals("old".toByteArray(), target.readBytes())
        assertFalse(temp.root.listFiles().orEmpty().any { it.name.endsWith(".bak") })
        assertTrue(prepare.exists())
    }

    @Test
    fun `atomic rollback publication publishes prepare as verified bak`() {
        val target = File(temp.root, "state.enc")
        target.writeBytes("old".toByteArray())

        val rollback = PrologueHerAtomicFile.createRollback(target)

        assertTrue(rollback.isFile)
        assertArrayEquals("old".toByteArray(), rollback.readBytes())
        assertFalse(temp.root.listFiles().orEmpty().any { it.name.endsWith(".prepare") })
    }

    @Test
    fun `simulated unsupported atomic move fails closed and leaves target intact`() {
        val target = File(temp.root, "state.enc")
        target.writeBytes("old".toByteArray())

        val failure = runCatching {
            PrologueHerAtomicFile.writeBlocking(
                target = target,
                bytes = "new".toByteArray(),
                prepareRollback = { t ->
                    PrologueHerAtomicFile.createRollback(t) { prepare, rollback ->
                        PrologueHerAtomicFile.publishRollbackAtomically(
                            prepare,
                            rollback
                        ) { _, _ ->
                            throw AtomicMoveNotSupportedException(
                                prepare.name,
                                rollback.name,
                                "simulated unsupported ATOMIC_MOVE"
                            )
                        }
                    }
                }
            )
        }

        assertTrue(failure.isFailure)
        assertArrayEquals("old".toByteArray(), target.readBytes())
        assertFalse(temp.root.listFiles().orEmpty().any { it.name.endsWith(".bak") })
        val prepare = temp.root.listFiles().orEmpty()
            .firstOrNull { it.name.endsWith(".prepare") }
        assertTrue(prepare != null)

        // Simulated unpublished prepare must not be used as a formal rollback.
        PrologueHerAtomicFile.recoverPendingRollbacks(target)
        assertArrayEquals("old".toByteArray(), target.readBytes())
    }

    @Test
    fun `published rollback before target replacement safely preserves original`() {
        val target = File(temp.root, "state.enc")
        target.writeBytes("old".toByteArray())
        val rollback = PrologueHerAtomicFile.createRollback(target)
        val meta = File(temp.root, rollback.name.removeSuffix(".bak") + ".meta").apply {
            writeText("expectedSha256=${sha256Hex("new".toByteArray())}\n")
        }

        PrologueHerAtomicFile.recoverPendingRollbacks(target)

        assertArrayEquals("old".toByteArray(), target.readBytes())
        assertFalse(rollback.exists())
        assertFalse(meta.exists())
    }

    @Test
    fun `write recovers an unresolved rollback before starting a new write`() {
        val target = File(temp.root, "state.enc")
        target.writeBytes("corrupt".toByteArray())
        val rollback = File(temp.root, ".state.enc.rollback.pending.bak")
        rollback.writeBytes("old".toByteArray())
        val meta = File(temp.root, ".state.enc.rollback.pending.meta")
        meta.writeText("expectedSha256=${sha256Hex("new".toByteArray())}\n")

        PrologueHerAtomicFile.writeBlocking(target, "next".toByteArray())

        assertArrayEquals("next".toByteArray(), target.readBytes())
        assertFalse(rollback.exists())
        assertFalse(meta.exists())
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { byte -> (byte.toInt() and 0xFF).toString(16).padStart(2, '0') }
}
