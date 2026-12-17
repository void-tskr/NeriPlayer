package com.dsh.unzip.ui.notes

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 笔记数据的静态加密。
 *
 * 使用 Android Keystore 里的一把 AES-256 密钥做 AES/GCM/NoPadding 加解密，
 * 密钥永远不离开 Keystore；每次加密由 Cipher 生成新的 12 字节 IV。
 * 密文布局为：`"PN1" + ivLen(1 字节) + iv + ciphertext(含 16 字节 GCM tag)`。
 *
 * minSdk 28，所有参数都是 API 23+ 的 Keystore 接口。加解密都标记为 synchronized，
 * 避免多线程同时初始化 Keystore 时出现竞争（实际调用方还会在外层再加一把互斥锁）。
 */
internal object PrologueNotesCrypto {
    private const val KEYSTORE = "AndroidKeyStore"
    private const val ALIAS = "prologue_notes_master_v1"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val TAG_BITS = 128
    private val MAGIC = byteArrayOf('P'.code.toByte(), 'N'.code.toByte(), '1'.code.toByte())

    /** 取出（必要时生成）笔记主密钥。调用方负责 synchronized。 */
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

    /** 加密任意字节（文本、图片、索引 JSON 共用）。 */
    @Synchronized
    fun encrypt(plain: ByteArray): ByteArray {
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

    /** 解密 [encrypt] 产出的字节；格式不对或认证失败会抛异常，由调用方决定如何处理。 */
    @Synchronized
    fun decrypt(blob: ByteArray): ByteArray {
        require(blob.size > MAGIC.size + 1) { "ciphertext too short" }
        require(
            blob[0] == MAGIC[0] && blob[1] == MAGIC[1] && blob[2] == MAGIC[2]
        ) { "unknown notes ciphertext format" }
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

    /** 加密 UTF-8 文本。 */
    fun encryptText(text: String): ByteArray = encrypt(text.toByteArray(Charsets.UTF_8))

    /** 解密为 UTF-8 文本。 */
    fun decryptText(blob: ByteArray): String = String(decrypt(blob), Charsets.UTF_8)
}
