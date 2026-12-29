package moe.ouom.neriplayer.receipt.core.internal.state

import com.dsh.unzip.ui.her.HerState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class TrustedStateCodecTest {
    private class XorCipher : TrustedStateCipher {
        override fun encrypt(plain: ByteArray): ByteArray = plain.map { (it.toInt() xor 0x5a).toByte() }.toByteArray()
        override fun decrypt(blob: ByteArray): ByteArray = blob.map { (it.toInt() xor 0x5a).toByte() }.toByteArray()
    }

    @Test
    fun `codec roundtrips authoritative state and fails closed on bad ciphertext`() {
        val codec = TrustedStateCodec(XorCipher())
        val state = HerState(stateRevision = 7L, characterInstanceId = "char-codec")
        val encoded = codec.encode(state)
        val decoded = codec.decode(encoded)
        assertNotNull(decoded)
        assertEquals(state.stateRevision, decoded!!.stateRevision)
        assertEquals("char-codec", decoded.characterInstanceId)
        assertNull(codec.decode(byteArrayOf(1, 2, 3)))
    }
}
