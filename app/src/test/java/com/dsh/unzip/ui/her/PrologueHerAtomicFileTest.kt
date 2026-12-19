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
}
