package moe.ouom.neriplayer.receipt.core.internal.state

import com.dsh.unzip.ui.her.HerState
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.receipt.HerAccessRequest
import moe.ouom.neriplayer.receipt.HerAccessRole
import moe.ouom.neriplayer.receipt.core.TrustedAccessRegistry
import moe.ouom.neriplayer.receipt.core.internal.store.HerStateFileSystem
import moe.ouom.neriplayer.receipt.core.internal.store.HerTrustedStateStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TrustedStateAuthorityTest {
    private class FakeFs(initial: ByteArray? = null) : HerStateFileSystem {
        var state: ByteArray? = initial
        private var temp: ByteArray? = null
        private val journal = StringBuilder()
        var failWriteTemp = false
        var failRename = false

        override suspend fun readState(): ByteArray? = state
        override suspend fun writeTemp(txId: String, bytes: ByteArray): Boolean {
            if (failWriteTemp) return false
            temp = bytes
            return true
        }
        override suspend fun fsyncTemp(txId: String): Boolean = temp != null
        override suspend fun appendJournal(line: String): Boolean {
            journal.append(line)
            return true
        }
        override suspend fun fsyncJournal(): Boolean = true
        override suspend fun renameTemp(txId: String): Boolean {
            if (failRename) return false
            state = temp
            temp = null
            return true
        }
        override suspend fun fsyncDirectory(): Boolean = true
        override suspend fun deleteTemp(txId: String) { temp = null }
        override suspend fun readJournal(): String = journal.toString()
    }

    private fun setup(fs: FakeFs = FakeFs()): Triple<TrustedAccessRegistry, HerTrustedStateStore, TrustedStateAuthority> {
        val access = TrustedAccessRegistry(clock = { 1_000L })
        val store = HerTrustedStateStore(fs)
        val authority = TrustedStateAuthority(
            initialState = HerState(),
            store = store,
            access = access,
            encode = { state -> "revision:${state.stateRevision}".toByteArray() },
            txIdGenerator = sequenceOf("tx-1", "tx-2", "tx-3", "tx-4", "tx-5").iterator().let { seq -> { seq.next() } }
        )
        return Triple(access, store, authority)
    }

    @Test
    fun `settings and persona commit through core authority with access and revision`() = runTest {
        val (access, _, authority) = setup()
        val writer = access.acquire(HerAccessRequest(HerAccessRole.BUSINESS, "scope-1", setOf("state.write")))!!
        val before = authority.snapshot()
        val settings = before.settings.copy(cloud = before.settings.cloud.copy(model = "model-a"))
        val result = authority.updateSettings(writer, settings, before.stateRevision)
        assertTrue(result is HerStateAuthorityResult.Committed)
        assertEquals(settings, authority.snapshot().settings)
        assertEquals(1L, authority.snapshot().stateRevision)

        val persona = authority.snapshot().persona.copy(name = "persona-a")
        val second = authority.updatePersona(writer, persona, 1L)
        assertTrue(second is HerStateAuthorityResult.Committed)
        assertEquals(persona, authority.snapshot().persona)
        assertEquals(2L, authority.snapshot().stateRevision)
        assertEquals(2L, (second as HerStateAuthorityResult.Committed).revision)
    }

    @Test
    fun `missing permission invalid handle and stale revision are denied without state change`() = runTest {
        val (access, _, authority) = setup()
        val reader = access.acquire(HerAccessRequest(HerAccessRole.BUSINESS, "scope-1", setOf("state.read")))!!
        val before = authority.snapshot()
        val denied = authority.updateSettings(reader, before.settings, null)
        assertTrue(denied is HerStateAuthorityResult.Denied)
        val stale = authority.updateSettings(
            access.acquire(HerAccessRequest(HerAccessRole.BUSINESS, "scope-1", setOf("state.write")))!!,
            before.settings,
            99L
        )
        assertTrue(stale is HerStateAuthorityResult.Conflict)
        val invalidated = access.acquire(HerAccessRequest(HerAccessRole.BUSINESS, "scope-1", setOf("state.write")))!!
        access.invalidateAll()
        assertTrue(authority.updatePersona(invalidated, before.persona, null) is HerStateAuthorityResult.Denied)
        assertEquals(before, authority.snapshot())
    }

    @Test
    fun `not committed store failure leaves authority snapshot unchanged`() = runTest {
        val fs = FakeFs()
        val (access, _, authority) = setup(fs)
        val writer = access.acquire(HerAccessRequest(HerAccessRole.BUSINESS, "scope-1", setOf("state.write")))!!
        val before = authority.snapshot()
        fs.failWriteTemp = true
        val result = authority.updateSettings(
            writer,
            before.settings.copy(cloud = before.settings.cloud.copy(model = "should-not-commit")),
            before.stateRevision
        )
        assertTrue(result is HerStateAuthorityResult.NotCommitted)
        assertEquals(before, authority.snapshot())
        assertFalse(fs.state != null)
    }
}
