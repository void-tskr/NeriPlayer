package moe.ouom.neriplayer.receipt.core.internal.state

import com.dsh.unzip.ui.her.HER_BINDING_ACTIVE
import com.dsh.unzip.ui.her.HER_CHANNEL_LOCAL
import com.dsh.unzip.ui.her.HER_LOCAL_EXTERNAL_ID
import com.dsh.unzip.ui.her.HER_SCOPE_TYPE_PRIVATE
import com.dsh.unzip.ui.her.HerChannel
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrustedQqPairingCommandTest {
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
            channels = listOf(
                HerChannel(
                    id = "local-1", characterInstanceId = "char-1",
                    channelType = HER_CHANNEL_LOCAL, externalAccountId = HER_LOCAL_EXTERNAL_ID
                )
            ),
            scopes = listOf(HerScope("scope-1", HER_SCOPE_TYPE_PRIVATE, "char-1", "owner-1"))
        )
    )

    @Test
    fun `pairing create redeem confirm completes core command flow`() = runTest {
        val access = TrustedAccessRegistry(clock = { 1_000L })
        val authority = TrustedStateAuthority(
            initialState = state(),
            store = HerTrustedStateStore(FakeFs()),
            access = access,
            encode = { Gson().toJson(it).toByteArray() },
            decode = { runCatching { Gson().fromJson(String(it), HerState::class.java) }.getOrNull() },
            clock = { 50_000L }
        )
        val owner = access.acquire(HerAccessRequest(HerAccessRole.OWNER, "scope-1", setOf("state.admin")))!!
        val created = authority.createQqPairingSession(owner, 50_000L, 0L)
        assertTrue(created is HerStateAuthorityResult.Committed)
        val command = (created as HerStateAuthorityResult.Committed).payload
        assertNotNull(command)
        assertTrue(command!!.startsWith("PAIR "))
        assertEquals(1, authority.snapshot().identity.bindingSessions.size)

        val redeemed = authority.redeemQqPairing(owner, command, "open-1", 1L)
        assertTrue(redeemed is HerStateAuthorityResult.Committed)
        val bindingId = (redeemed as HerStateAuthorityResult.Committed).payload
        assertNotNull(bindingId)

        val confirmed = authority.confirmQqPendingBinding(owner, bindingId!!, 2L)
        assertTrue(confirmed is HerStateAuthorityResult.Committed)
        val binding = authority.snapshot().identity.bindings.single()
        assertEquals(HER_BINDING_ACTIVE, binding.bindingStatus)
    }
}
