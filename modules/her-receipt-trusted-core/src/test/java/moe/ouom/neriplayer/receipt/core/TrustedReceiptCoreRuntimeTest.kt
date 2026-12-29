package moe.ouom.neriplayer.receipt.core

import com.dsh.unzip.ui.her.HerPersona
import com.dsh.unzip.ui.her.HerSettings
import com.dsh.unzip.ui.her.HerState
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.receipt.AddHerMemory
import moe.ouom.neriplayer.receipt.SetHerBehaviorEnabled
import moe.ouom.neriplayer.receipt.SetHerMessageDraft
import moe.ouom.neriplayer.receipt.SetHerOutreachOptOut
import moe.ouom.neriplayer.receipt.ReviewHerUnknownByOwner
import com.dsh.unzip.ui.her.HerChatMessage
import com.dsh.unzip.ui.her.HerChatMessageDeliveryStatus
import com.dsh.unzip.ui.her.HerBehaviorMigrationState
import moe.ouom.neriplayer.receipt.HerAccessRequest
import moe.ouom.neriplayer.receipt.HerAccessRole
import moe.ouom.neriplayer.receipt.UpdateHerPersona
import moe.ouom.neriplayer.receipt.UpdateHerSettings
import moe.ouom.neriplayer.receipt.core.internal.state.TrustedStateAuthority
import moe.ouom.neriplayer.receipt.core.internal.store.HerStateFileSystem
import moe.ouom.neriplayer.receipt.core.internal.store.HerTrustedStateStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TrustedReceiptCoreRuntimeTest {
    private class FakeFs : HerStateFileSystem {
        private var state: ByteArray? = null
        private var temp: ByteArray? = null
        private val journal = StringBuilder()
        override suspend fun readState(): ByteArray? = state
        override suspend fun writeTemp(txId: String, bytes: ByteArray): Boolean { temp = bytes; return true }
        override suspend fun fsyncTemp(txId: String): Boolean = temp != null
        override suspend fun appendJournal(line: String): Boolean { journal.append(line); return true }
        override suspend fun fsyncJournal(): Boolean = true
        override suspend fun renameTemp(txId: String): Boolean { state = temp; temp = null; return true }
        override suspend fun fsyncDirectory(): Boolean = true
        override suspend fun deleteTemp(txId: String) { temp = null }
        override suspend fun readJournal(): String = journal.toString()
    }

    private fun runtime(access: TrustedAccessRegistry): TrustedReceiptCoreRuntimeApi {
        val fs = FakeFs()
        val store = HerTrustedStateStore(fs)
        val authority = TrustedStateAuthority(
            initialState = HerState(),
            store = store,
            access = access,
            encode = { "state".toByteArray() },
            decode = { null }
        )
        return TrustedReceiptCoreRuntimeApi(access) { authority }
    }

    @Test
    fun `settings and persona commands execute with permission and stale revision rejection`() = runTest {
        val access = TrustedAccessRegistry(clock = { 1_000L })
        val runtime = runtime(access)
        val writer = access.acquire(HerAccessRequest(HerAccessRole.OWNER, "scope-1", setOf("state.write", "state.admin")))!!
        val first = runtime.execute(writer, UpdateHerSettings(HerSettings(), 0L))
        assertTrue(first.accepted)
        assertEquals(1L, first.revision)
        val stale = runtime.execute(writer, UpdateHerPersona(HerPersona(), 0L))
        assertFalse(stale.accepted)
        assertEquals("revision_conflict", stale.error)
        val second = runtime.execute(writer, UpdateHerPersona(HerPersona(), 1L))
        assertTrue(second.accepted)
        assertEquals(2L, second.revision)
        val behavior = runtime.execute(writer, SetHerBehaviorEnabled(false, 2L))
        assertTrue(behavior.accepted)
        val drafted = runtime.execute(writer, SetHerMessageDraft("missing", "draft", 3L))
        assertTrue(drafted.accepted)
        val outreach = runtime.execute(writer, SetHerOutreachOptOut("scope-1", true, 4L))
        assertTrue(outreach.accepted)
        val unsupported = runtime.execute(writer, ReviewHerUnknownByOwner("action-1", "UNKNOWN_REVIEW", "UNRESOLVED", "test", 5L))
        assertFalse(unsupported.accepted)
        assertEquals("unsupported_command", unsupported.error)
    }

    @Test
    fun `snapshot requires read permission and returns core authority state`() = runTest {
        val access = TrustedAccessRegistry(clock = { 1_000L })
        val runtime = runtime(access)
        val reader = access.acquire(HerAccessRequest(HerAccessRole.BUSINESS, "scope-1", setOf("state.read")))!!
        val initial = runtime.snapshot(reader)
        assertTrue(initial != null)
        assertEquals(0L, initial!!.stateRevision)
        val writer = access.acquire(HerAccessRequest(HerAccessRole.OWNER, "scope-1", setOf("state.read", "state.write", "state.admin")))!!
        runtime.execute(writer, UpdateHerSettings(HerSettings(), 0L))
        assertEquals(1L, runtime.snapshot(reader)!!.stateRevision)
        access.invalidateAll()
        assertTrue(runtime.snapshot(reader) == null)
    }

    @Test
    fun `invalid or insufficient handles are rejected`() = runTest {
        val access = TrustedAccessRegistry(clock = { 1_000L })
        val runtime = runtime(access)
        val reader = access.acquire(HerAccessRequest(HerAccessRole.BUSINESS, "scope-1", setOf("state.read")))!!
        val denied = runtime.execute(reader, UpdateHerSettings(HerSettings(), 0L))
        assertFalse(denied.accepted)
        assertTrue(denied.error!!.startsWith("permission_denied"))
        val writer = access.acquire(HerAccessRequest(HerAccessRole.OWNER, "scope-1", setOf("state.write", "state.admin")))!!
        access.invalidateAll()
        val invalid = runtime.execute(writer, UpdateHerSettings(HerSettings(), 0L))
        assertFalse(invalid.accepted)
        assertEquals("access_invalid", invalid.error)
    }
}
