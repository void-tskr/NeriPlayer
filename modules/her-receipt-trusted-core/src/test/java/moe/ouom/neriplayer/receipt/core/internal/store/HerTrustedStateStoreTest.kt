package moe.ouom.neriplayer.receipt.core.internal.store

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HerTrustedStateStoreTest {
    private class FakeFs(initial: ByteArray? = null) : HerStateFileSystem {
        var state: ByteArray? = initial?.copyOf()
        val temps = mutableMapOf<String, ByteArray>()
        val journal = StringBuilder()
        var failOn: String? = null
        var failRenameAfterVisible: Boolean = false
        val calls = mutableListOf<String>()

        private fun step(name: String): Boolean {
            calls += name
            if (failOn == name) { failOn = null; return false }
            return true
        }

        override suspend fun readState(): ByteArray? = state?.copyOf()
        override suspend fun writeTemp(txId: String, bytes: ByteArray): Boolean {
            if (!step("writeTemp")) return false
            temps[txId] = bytes
            return true
        }
        override suspend fun fsyncTemp(txId: String): Boolean = step("fsyncTemp")
        override suspend fun appendJournal(line: String): Boolean {
            if (!step("appendJournal")) return false
            journal.append(line)
            return true
        }
        override suspend fun fsyncJournal(): Boolean = step("fsyncJournal")
        override suspend fun renameTemp(txId: String): Boolean {
            if (!step("renameTemp")) return false
            state = temps.remove(txId)
            if (failRenameAfterVisible) {
                failRenameAfterVisible = false
                return false
            }
            return true
        }
        override suspend fun fsyncDirectory(): Boolean = step("fsyncDir")
        override suspend fun deleteTemp(txId: String) { temps.remove(txId) }
        override suspend fun readJournal(): String = journal.toString()
    }

    private val initial = "state-v1".toByteArray()
    private val next = "state-v2".toByteArray()
    private val next2 = "state-v3".toByteArray()

    @Test
    fun `commit succeeds with fixed order and idempotent duplicate`() = runTest {
        val fs = FakeFs(initial)
        val store = HerTrustedStateStore(fs)
        val ack = store.commit("tx-1", 0L, next)
        assertEquals(HerCommitState.COMMITTED, ack.state)
        assertEquals(1L, ack.revision)
        assertTrue(fs.calls.take(6) == listOf("writeTemp", "fsyncTemp", "appendJournal", "fsyncJournal", "renameTemp", "fsyncDir"))
        val duplicate = store.commit("tx-1", 0L, next)
        assertEquals(HerCommitState.COMMITTED, duplicate.state)
        assertTrue(duplicate.reason == "duplicate_committed")
    }

    @Test
    fun `temp and journal failures before rename are provably not committed`() = runTest {
        val fs = FakeFs(initial)
        val store = HerTrustedStateStore(fs)
        fs.failOn = "writeTemp"
        val writeAck = store.commit("tx-write", 0L, next)
        assertEquals(HerCommitState.NOT_COMMITTED, writeAck.state)
        assertEquals("state-v1", String(fs.state!!))
        fs.failOn = "fsyncTemp"
        val ack = store.commit("tx-1", 0L, next)
        assertEquals(HerCommitState.NOT_COMMITTED, ack.state)
        assertEquals("state-v1", String(fs.state!!))
        fs.failOn = "fsyncJournal"
        val ack2 = store.commit("tx-2", 0L, next)
        assertEquals(HerCommitState.NOT_COMMITTED, ack2.state)
        assertEquals("state-v1", String(fs.state!!))
    }

    @Test
    fun `rename applied then dir fsync failure is readback committed and visible rename failure uses readback`() = runTest {
        val fs = FakeFs(initial)
        val store = HerTrustedStateStore(fs)
        fs.failOn = "fsyncDir"
        val ack = store.commit("tx-1", 0L, next)
        assertEquals(HerCommitState.COMMITTED, ack.state)
        val fs2 = FakeFs(initial)
        val store2 = HerTrustedStateStore(fs2)
        fs2.failRenameAfterVisible = true
        val ack2 = store2.commit("tx-2", 0L, next)
        assertEquals(HerCommitState.COMMITTED, ack2.state)
        assertEquals("state-v2", String(fs2.state!!))
    }

    @Test
    fun `recovery distinguishes committed not committed and mismatch`() = runTest {
        val fs = FakeFs(initial)
        val store = HerTrustedStateStore(fs)
        // Simulate crash after journal intent before rename: journal contains intent, state is still base.
        val baseHex = sha("state-v1").joinToString("") { "%02x".format(it) }
        val nextHex = sha("state-v2").joinToString("") { "%02x".format(it) }
        fs.appendJournal("COMMIT_INTENT|tx-1|baseHash=${b64(baseHex.toByteArray())},nextHash=${b64(nextHex.toByteArray())},revision=${b64("1".toByteArray())}\n")
        assertEquals(HerCommitState.NOT_COMMITTED, store.recover().state)
        fs.state = next
        assertEquals(HerCommitState.COMMITTED, store.recover().state)
        fs.state = "unknown".toByteArray()
        assertEquals(HerCommitState.INDETERMINATE, store.recover().state)
    }

    @Test
    fun `restore stages require epoch and committed state`() = runTest {
        val fs = FakeFs(initial)
        val store = HerTrustedStateStore(fs)
        assertTrue(store.appendRestoreStage("r1", HerRestoreStage.INTENT, mapOf("epoch" to "1")))
        assertTrue(store.appendRestoreStage("r1", HerRestoreStage.DISPOSITION, mapOf("attempt" to "unknown")))
        assertTrue(store.appendRestoreStage("r1", HerRestoreStage.EPOCH_MARKER, mapOf("epoch" to "1")))
        val early = store.reconcileRestore("r1")
        assertTrue(early.requiresRecovery)
        assertFalse(early.stateCommitted)
        val nextHash = sha("state-v2").joinToString("") { "%02x".format(it) }
        assertTrue(store.appendRestoreStage("r1", HerRestoreStage.STATE_COMMIT, mapOf("nextHash" to nextHash)))
        fs.state = next
        val committed = store.reconcileRestore("r1")
        assertFalse(committed.requiresRecovery)
        assertTrue(committed.stateCommitted)
        assertEquals(HerRestoreStage.STATE_COMMIT, committed.lastDurableStage)
        assertTrue(store.appendRestoreStage("r1", HerRestoreStage.COMPLETION))
        assertEquals(HerRestoreStage.COMPLETION, store.reconcileRestore("r1").lastDurableStage)
    }

    private fun sha(v: String) = java.security.MessageDigest.getInstance("SHA-256").digest(v.toByteArray())
    private fun b64(bytes: ByteArray) = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
}
