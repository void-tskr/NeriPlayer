package moe.ouom.neriplayer.receipt.core.internal.state

import com.dsh.unzip.ui.her.HER_MEMORY_LIFECYCLE_ACTIVE
import com.dsh.unzip.ui.her.HER_MEMORY_LIFECYCLE_CANDIDATE
import com.dsh.unzip.ui.her.HER_MEMORY_LIFECYCLE_REVOKED
import com.dsh.unzip.ui.her.HER_SCOPE_TYPE_GROUP
import com.dsh.unzip.ui.her.HER_SCOPE_TYPE_PRIVATE
import com.dsh.unzip.ui.her.HerIdentityState
import com.dsh.unzip.ui.her.HerScope
import com.dsh.unzip.ui.her.HerState
import com.google.gson.Gson
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.receipt.HerAccessRequest
import moe.ouom.neriplayer.receipt.HerAccessRole
import moe.ouom.neriplayer.receipt.core.TrustedAccessRegistry
import moe.ouom.neriplayer.receipt.core.internal.store.HerStateFileSystem
import moe.ouom.neriplayer.receipt.core.internal.store.HerTrustedStateStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TrustedMemoryCommandsTest {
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

    private fun scopeState(): HerState = HerState(
        characterInstanceId = "char-1",
        identity = HerIdentityState(
            ownerUserId = "owner-1",
            scopes = listOf(
                HerScope(id = "scope-1", type = HER_SCOPE_TYPE_PRIVATE, characterInstanceId = "char-1", ownerUserId = "owner-1"),
                HerScope(id = "group-1", type = HER_SCOPE_TYPE_GROUP, characterInstanceId = "char-1", ownerUserId = "owner-1")
            )
        )
    )

    private fun authority(access: TrustedAccessRegistry, initial: HerState = scopeState()): TrustedStateAuthority =
        TrustedStateAuthority(
            initialState = initial,
            store = HerTrustedStateStore(FakeFs()),
            access = access,
            encode = { s -> Gson().toJson(s).toByteArray() },
            decode = { bytes -> runCatching { Gson().fromJson(String(bytes), HerState::class.java) }.getOrNull() },
            clock = { 5_000L }
        )

    @Test
    fun `memory add confirm update revoke preserve lifecycle revision and audit`() = runTest {
        val access = TrustedAccessRegistry(clock = { 1_000L })
        val authority = authority(access)
        val writer = access.acquire(HerAccessRequest(HerAccessRole.BUSINESS, "scope-1", setOf("state.write")))!!
        val add = authority.addMemory(writer, "  user likes tea  ", "fact", 4, false, 0L)
        assertTrue(add is HerStateAuthorityResult.Committed)
        val added = authority.snapshot().memories.single()
        assertEquals("user likes tea", added.content)
        assertEquals(HER_MEMORY_LIFECYCLE_CANDIDATE, added.lifecycle)
        assertEquals(1, authority.snapshot().memoryRevisions.size)

        val confirmed = authority.confirmMemory(writer, added.id, true, 1L)
        assertTrue(confirmed is HerStateAuthorityResult.Committed)
        assertEquals(HER_MEMORY_LIFECYCLE_ACTIVE, authority.snapshot().memories.single().lifecycle)

        val updated = authority.updateMemory(writer, added.id, "likes green tea", "preference", 5, true, 2L)
        assertTrue(updated is HerStateAuthorityResult.Committed)
        assertEquals("likes green tea", authority.snapshot().memories.single().content)
        assertEquals(3, authority.snapshot().memoryRevisions.size)

        val revoked = authority.revokeMemory(writer, added.id, "wrong", 3L)
        assertTrue(revoked is HerStateAuthorityResult.Committed)
        val memory = authority.snapshot().memories.single()
        assertEquals(HER_MEMORY_LIFECYCLE_REVOKED, memory.lifecycle)
        assertEquals(5_000L, memory.revokedAt)
        assertEquals("wrong", authority.snapshot().memoryRevisions.last().reason)
    }

    @Test
    fun `memory commands reject non private scope and invalid revision`() = runTest {
        val access = TrustedAccessRegistry(clock = { 1_000L })
        val authority = authority(access)
        val groupWriter = access.acquire(HerAccessRequest(HerAccessRole.BUSINESS, "group-1", setOf("state.write")))!!
        val denied = authority.addMemory(groupWriter, "x", "fact", 3, false, 0L)
        assertTrue(denied is HerStateAuthorityResult.Denied)
        assertEquals("private_scope_required", (denied as HerStateAuthorityResult.Denied).reason)
        val writer = access.acquire(HerAccessRequest(HerAccessRole.BUSINESS, "scope-1", setOf("state.write")))!!
        assertTrue(authority.addMemory(writer, "x", "fact", 3, false, 0L) is HerStateAuthorityResult.Committed)
        val stale = authority.confirmMemory(writer, authority.snapshot().memories.single().id, true, 0L)
        assertTrue(stale is HerStateAuthorityResult.Conflict)
    }
    @Test
    fun `erase memory removes target and records content-free tombstone`() = runTest {
        val access = TrustedAccessRegistry(clock = { 1_000L })
        val authority = authority(access)
        val writer = access.acquire(HerAccessRequest(HerAccessRole.BUSINESS, "scope-1", setOf("state.write")))!!
        assertTrue(authority.addMemory(writer, "secret", "fact", 3, true, 0L) is HerStateAuthorityResult.Committed)
        val id = authority.snapshot().memories.single().id
        assertTrue(authority.eraseMemory(writer, id, "user request", 10_000L, 1L) is HerStateAuthorityResult.Committed)
        assertTrue(authority.snapshot().memories.isEmpty())
        val tombstone = authority.snapshot().memoryErasureTombstones.single()
        assertEquals("scope-1", tombstone.scopeId)
        assertEquals(id, tombstone.memoryId)
        assertEquals("user request", tombstone.reason)
    }

}
