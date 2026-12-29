package moe.ouom.neriplayer.receipt.core.internal.state

import com.dsh.unzip.ui.her.HerState
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.receipt.HerAccessRequest
import moe.ouom.neriplayer.receipt.HerAccessRole
import moe.ouom.neriplayer.receipt.core.TrustedAccessRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class TrustedStatePersistenceTest {
    @get:Rule
    val temp = TemporaryFolder()

    private class XorCipher : TrustedStateCipher {
        override fun encrypt(plain: ByteArray): ByteArray = plain.map { (it.toInt() xor 0x5a).toByte() }.toByteArray()
        override fun decrypt(blob: ByteArray): ByteArray = blob.map { (it.toInt() xor 0x5a).toByte() }.toByteArray()
    }

    @Test
    fun `persisted authority reloads after restart on same files`() = runTest {
        val dir = temp.newFolder("her")
        val stateFile = File(dir, "state.enc")
        val journal = File(dir, "state_commit.journal")
        val access = TrustedAccessRegistry(clock = { 1_000L })
        val writer = access.acquire(HerAccessRequest(HerAccessRole.OWNER, "scope-1", setOf("state.write", "state.admin")))!!
        val first = TrustedStatePersistence(stateFile, journal, XorCipher()).createAuthority(access)
        assertTrue(first.loadAndReconcile() is HerStateRecoveryResult.Loaded)
        val before = first.snapshot()
        val result = first.updateSettings(
            writer,
            before.settings.copy(cloud = before.settings.cloud.copy(model = "mode-persisted")),
            0L
        )
        assertTrue(result is HerStateAuthorityResult.Committed)
        assertTrue(stateFile.isFile)

        val second = TrustedStatePersistence(stateFile, journal, XorCipher()).createAuthority(access)
        val loaded = second.loadAndReconcile()
        assertTrue(loaded is HerStateRecoveryResult.Loaded)
        assertEquals("mode-persisted", (loaded as HerStateRecoveryResult.Loaded).state.settings.cloud.model)
        assertEquals(1L, loaded.state.stateRevision)
    }

    @Test
    fun `undecodable persisted state fails closed on reload`() = runTest {
        val dir = temp.newFolder("her-bad")
        val stateFile = File(dir, "state.enc")
        val journal = File(dir, "state_commit.journal")
        val access = TrustedAccessRegistry(clock = { 1_000L })
        val authority = TrustedStatePersistence(stateFile, journal, XorCipher()).createAuthority(access)
        assertTrue(authority.loadAndReconcile() is HerStateRecoveryResult.Loaded)
        // Encrypt valid format but invalid State JSON (XorCipher boundary).
        val bad = XorCipher().encrypt("not-json".toByteArray())
        stateFile.writeBytes(bad)
        val reloaded = TrustedStatePersistence(stateFile, journal, XorCipher()).createAuthority(access)
        assertTrue(reloaded.loadAndReconcile() is HerStateRecoveryResult.DecodeFailed)
        assertEquals(HerState(), reloaded.snapshot())
    }
}
