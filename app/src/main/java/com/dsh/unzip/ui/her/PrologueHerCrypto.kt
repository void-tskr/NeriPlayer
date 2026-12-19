package com.dsh.unzip.ui.her

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal interface PrologueHerCipher {
    fun encrypt(plain: ByteArray): ByteArray
    fun decrypt(blob: ByteArray): ByteArray
}

/**
 * “她”模块的本地静态加密。和笔记模块分开一把 Keystore 密钥，
 * 避免一个模块的密钥/格式迁移影响另一个模块。
 */
internal object PrologueHerCrypto : PrologueHerCipher {
    private const val KEYSTORE = "AndroidKeyStore"
    private const val ALIAS = "prologue_her_master_v1"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val TAG_BITS = 128
    private val MAGIC = byteArrayOf('P'.code.toByte(), 'H'.code.toByte(), '1'.code.toByte())

    @Synchronized
    private fun secretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (keyStore.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    @Synchronized
    override fun encrypt(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val iv = cipher.iv
        check(iv.size in 1..32) { "unexpected GCM IV length" }
        val cipherText = cipher.doFinal(plain)
        val out = ByteArray(MAGIC.size + 1 + iv.size + cipherText.size)
        MAGIC.copyInto(out, 0)
        out[MAGIC.size] = iv.size.toByte()
        iv.copyInto(out, MAGIC.size + 1)
        cipherText.copyInto(out, MAGIC.size + 1 + iv.size)
        return out
    }

    @Synchronized
    override fun decrypt(blob: ByteArray): ByteArray {
        require(blob.size > MAGIC.size + 1) { "ciphertext too short" }
        require(blob[0] == MAGIC[0] && blob[1] == MAGIC[1] && blob[2] == MAGIC[2]) {
            "unknown her ciphertext format"
        }
        val ivLength = blob[MAGIC.size].toInt() and 0xFF
        require(ivLength in 1..32) { "invalid IV length" }
        val ivStart = MAGIC.size + 1
        val ivEnd = ivStart + ivLength
        require(blob.size > ivEnd) { "ciphertext too short" }
        val iv = blob.copyOfRange(ivStart, ivEnd)
        val cipherText = blob.copyOfRange(ivEnd, blob.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(TAG_BITS, iv))
        return cipher.doFinal(cipherText)
    }

    internal fun encryptText(text: String): ByteArray = encrypt(text.toByteArray(Charsets.UTF_8))
    internal fun decryptText(blob: ByteArray): String = String(decrypt(blob), Charsets.UTF_8)
}
