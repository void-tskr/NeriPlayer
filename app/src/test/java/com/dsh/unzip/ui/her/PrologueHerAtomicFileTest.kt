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

        PrologueHerAtomicFile.writeBlocking(target, "new".toByteArray())

        assertFalse(staleWrite.exists())
        assertTrue(legacyRollback.exists())
        assertTrue(currentRollback.exists())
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
        val rollback = temp.root.listFiles().orEmpty()
            .firstOrNull { it.name.startsWith(".state.enc.rollback.") }
        assertTrue(rollback != null)
        assertArrayEquals("old".toByteArray(), rollback!!.readBytes())

        PrologueHerAtomicFile.writeBlocking(target, "next".toByteArray())

        assertTrue(rollback.exists())
        assertArrayEquals("old".toByteArray(), rollback.readBytes())
    }
}
