package moe.ouom.neriplayer.receipt.core.internal.state

import com.dsh.unzip.ui.her.HER_PROVENANCE_APPROXIMATE
import com.dsh.unzip.ui.her.HER_PROVENANCE_UNKNOWN
import com.dsh.unzip.ui.her.HER_SCOPE_TYPE_PRIVATE
import com.dsh.unzip.ui.her.HerChatMessage
import com.dsh.unzip.ui.her.HerDiary
import com.dsh.unzip.ui.her.HerEvent
import com.dsh.unzip.ui.her.HerIdentityState
import com.dsh.unzip.ui.her.HerMemory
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

class TrustedSelfVersionCommandTest {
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

    private fun state(): HerState = HerState(
        characterInstanceId = "char-1",
        identity = HerIdentityState(
            ownerUserId = "owner-1",
            scopes = listOf(HerScope("scope-1", HER_SCOPE_TYPE_PRIVATE, "char-1", "owner-1"))
        ),
        memories = listOf(
            HerMemory(id = "mem-1", content = "a", scopeId = "scope-1"),
            HerMemory(id = "mem-2", content = "b", scopeId = "scope-1", revokedAt = 5L),
            HerMemory(id = "mem-3", content = "c", scopeId = "other")
        ),
        events = listOf(
            HerEvent(id = "ev-1", summary = "event", scopeId = "scope-1"),
            HerEvent(id = "ev-2", summary = "other", scopeId = "other")
        ),
        diaries = listOf(HerDiary(id = "diary-1", date = "2026-12-29", content = "x", scopeId = "scope-1")),
        messages = listOf(HerChatMessage(id = "msg-1", content = "hi", scopeId = "scope-1"))
    )

    @Test
    fun `self version filters invalid sources and sets provenance`() = runTest {
        val access = TrustedAccessRegistry(clock = { 1_000L })
        val authority = TrustedStateAuthority(
            initialState = state(),
            store = HerTrustedStateStore(FakeFs()),
            access = access,
            encode = { Gson().toJson(it).toByteArray() },
            decode = { runCatching { Gson().fromJson(String(it), HerState::class.java) }.getOrNull() },
            clock = { 8_000L }
        )
        val writer = access.acquire(HerAccessRequest(HerAccessRole.BUSINESS, "scope-1", setOf("state.write")))!!
        assertTrue(
            authority.recordSelfVersion(
                writer, "  who I am  ", "note",
                listOf("mem-1", "mem-2", "mem-3"), listOf("ev-1", "ev-2"),
                "diary-1", listOf("msg-1", "msg-other"), 0L
            ) is HerStateAuthorityResult.Committed
        )
        val self = authority.snapshot().selfVersions.single()
        assertEquals("who I am", self.content)
        assertEquals("note", self.note)
        assertEquals(listOf("mem-1"), self.sourceMemoryIds)
        assertEquals(listOf("ev-1"), self.sourceEventIds)
        assertEquals("diary-1", self.sourceDiaryId)
        assertEquals(listOf("msg-1"), self.sourceMessageIds)
        assertEquals(HER_PROVENANCE_APPROXIMATE, self.provenanceStatus)
        assertTrue(
            authority.recordSelfVersion(writer, "empty evidence", "", emptyList(), emptyList(), null, emptyList(), 1L)
                is HerStateAuthorityResult.Committed
        )
        assertEquals(HER_PROVENANCE_UNKNOWN, authority.snapshot().selfVersions.last().provenanceStatus)
    }
    @Test
    fun `reflection stores valid sources and runs inner world reflect`() = runTest {
        val access = TrustedAccessRegistry(clock = { 1_000L })
        val authority = TrustedStateAuthority(
            initialState = state(),
            store = HerTrustedStateStore(FakeFs()),
            access = access,
            encode = { Gson().toJson(it).toByteArray() },
            decode = { runCatching { Gson().fromJson(String(it), HerState::class.java) }.getOrNull() },
            clock = { 9_000L }
        )
        val writer = access.acquire(HerAccessRequest(HerAccessRole.BUSINESS, "scope-1", setOf("state.write")))!!
        val result = authority.recordReflection(writer, 1_000L, 2_000L, "  reflect  ", listOf("mem-1", "mem-2"), listOf("ev-1", "ev-2"), 0L)
        assertTrue(result is HerStateAuthorityResult.Committed)
        val reflection = authority.snapshot().reflections.single()
        assertEquals("reflect", reflection.content)
        assertEquals(listOf("mem-1"), reflection.sourceMemoryIds)
        assertEquals(listOf("ev-1"), reflection.sourceEventIds)
        assertEquals(com.dsh.unzip.ui.her.HER_PROVENANCE_APPROXIMATE, reflection.provenanceStatus)
    }

}
