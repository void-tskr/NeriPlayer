package moe.ouom.neriplayer.receipt.core.internal.state

import com.dsh.unzip.ui.her.HER_PROVENANCE_APPROXIMATE
import com.dsh.unzip.ui.her.HER_PROVENANCE_UNKNOWN
import com.dsh.unzip.ui.her.HER_SCOPE_TYPE_PRIVATE
import com.dsh.unzip.ui.her.HerChatMessage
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

class TrustedDiaryCommandTest {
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
        messages = listOf(
            HerChatMessage(id = "m1", content = "hello", scopeId = "scope-1", channelId = "chan-1", conversationId = "conv-1"),
            HerChatMessage(id = "m2", content = "other", scopeId = "scope-2", channelId = "chan-2", conversationId = "conv-2")
        )
    )

    @Test
    fun `diary merges valid local sources and ignores cross scope ids`() = runTest {
        val access = TrustedAccessRegistry(clock = { 1_000L })
        val authority = TrustedStateAuthority(
            initialState = state(),
            store = HerTrustedStateStore(FakeFs()),
            access = access,
            encode = { Gson().toJson(it).toByteArray() },
            decode = { runCatching { Gson().fromJson(String(it), HerState::class.java) }.getOrNull() },
            clock = { 7_000L }
        )
        val writer = access.acquire(HerAccessRequest(HerAccessRole.BUSINESS, "scope-1", setOf("state.write")))!!
        assertTrue(authority.upsertDiary(writer, "2026-12-29", "first", listOf("m1", "m2", "unknown"), 0L) is HerStateAuthorityResult.Committed)
        val first = authority.snapshot().diaries.single()
        assertEquals(listOf("m1"), first.sourceMessageIds)
        assertEquals("chan-1", first.sourceChannelId)
        assertEquals(HER_PROVENANCE_APPROXIMATE, first.provenanceStatus)
        assertTrue(authority.upsertDiary(writer, "2026-12-29", "updated", emptyList(), 1L) is HerStateAuthorityResult.Committed)
        val second = authority.snapshot().diaries.single()
        assertEquals("updated", second.content)
        assertEquals(first.id, second.id)
        assertEquals(listOf("m1"), second.sourceMessageIds)
        assertTrue(authority.upsertDiary(writer, "2026-12-30", "no source", emptyList(), 2L) is HerStateAuthorityResult.Committed)
        assertEquals(HER_PROVENANCE_UNKNOWN, authority.snapshot().diaries.first { it.date == "2026-12-30" }.provenanceStatus)
    }
}
