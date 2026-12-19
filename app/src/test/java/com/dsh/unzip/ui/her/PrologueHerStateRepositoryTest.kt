package com.dsh.unzip.ui.her

import com.google.gson.Gson
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PrologueHerStateRepositoryTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val cipher = XorCipher()
    private val stateFile get() = File(temp.root, "state.enc")
    private val backupDir get() = File(temp.root, "backup")
    private val repo by lazy { PrologueHerStateRepository(stateFile, backupDir, cipher) }

    @Test
    fun `missing state is NotFound`() = runTest {
        assertTrue(repo.load() is HerStateReadResult.NotFound)
    }

    @Test
    fun `save and load preserves revision and content`() = runTest {
        val state = HerState(stateRevision = 7, persona = HerPersona(name = "阿序"))
        repo.save(state).getOrThrow()

        val loaded = repo.load() as HerStateReadResult.Success
        assertEquals(7L, loaded.state.stateRevision)
        assertEquals("阿序", loaded.state.persona.name)
    }

    @Test
    fun `corrupt ciphertext does not overwrite original`() = runTest {
        stateFile.writeBytes(byteArrayOf(1, 2, 3, 4))
        val before = stateFile.readBytes()

        assertTrue(repo.load() is HerStateReadResult.Corrupted)
        assertArrayEquals(before, stateFile.readBytes())
    }

    @Test
    fun `decrypt failure is reported and original remains`() = runTest {
        stateFile.writeBytes("not encrypted".toByteArray())
        val before = stateFile.readBytes()
        val throwing = PrologueHerStateRepository(
            stateFile,
            backupDir,
            object : PrologueHerCipher {
                override fun encrypt(plain: ByteArray): ByteArray = plain
                override fun decrypt(blob: ByteArray): ByteArray = error("keystore unavailable")
            }
        )

        assertTrue(throwing.load() is HerStateReadResult.Corrupted)
        assertArrayEquals(before, stateFile.readBytes())
    }

    @Test
    fun `invalid json is reported and original remains`() = runTest {
        writeEncrypted("{not valid json")
        val before = stateFile.readBytes()

        assertTrue(repo.load() is HerStateReadResult.Corrupted)
        assertArrayEquals(before, stateFile.readBytes())
    }

    @Test
    fun `newer schema is rejected without rewriting`() = runTest {
        writeState(HerState(schemaVersion = HER_SCHEMA_VERSION + 1))
        val before = stateFile.readBytes()

        val result = repo.load()
        assertTrue(result is HerStateReadResult.UnsupportedVersion)
        assertEquals(HER_SCHEMA_VERSION + 1, (result as HerStateReadResult.UnsupportedVersion).version)
        assertArrayEquals(before, stateFile.readBytes())
    }

    @Test
    fun `migration backs up before writing`() = runTest {
        writeState(HerState(schemaVersion = 1))

        val result = repo.load() as HerStateReadResult.Success

        assertTrue(result.migrated)
        assertEquals(HER_SCHEMA_VERSION, result.state.schemaVersion)
        assertTrue(backupDir.listFiles().orEmpty().any { it.name.startsWith("state-migrate-") })
    }

    @Test
    fun `backup can restore overwritten state`() = runTest {
        repo.save(HerState(persona = HerPersona(name = "旧版本"))).getOrThrow()
        val backup = repo.backup("test").getOrThrow()!!
        repo.save(HerState(persona = HerPersona(name = "新版本"))).getOrThrow()

        repo.restore(backup).getOrThrow()

        val loaded = repo.load() as HerStateReadResult.Success
        assertEquals("旧版本", loaded.state.persona.name)
    }

    @Test
    fun `invalid restore leaves current state intact`() = runTest {
        repo.save(HerState(persona = HerPersona(name = "当前"))).getOrThrow()
        val bad = File(temp.root, "bad-backup.enc").apply { writeBytes("broken".toByteArray()) }

        assertTrue(repo.restore(bad).isFailure)

        val loaded = repo.load() as HerStateReadResult.Success
        assertEquals("当前", loaded.state.persona.name)
    }

    @Test
    fun `backup returns null when no state exists`() = runTest {
        assertTrue(repo.backup("empty").isSuccess)
        assertEquals(null, repo.backup("empty").getOrThrow())
        assertFalse(stateFile.exists())
    }

    private fun writeState(state: HerState) {
        writeEncrypted(Gson().toJson(state))
    }

    private fun writeEncrypted(plain: String) {
        stateFile.writeBytes(cipher.encrypt(plain.toByteArray(Charsets.UTF_8)))
    }

    private class XorCipher(private val key: Int = 0x5A) : PrologueHerCipher {
        override fun encrypt(plain: ByteArray): ByteArray =
            ByteArray(plain.size) { index -> (plain[index].toInt() xor key).toByte() }

        override fun decrypt(blob: ByteArray): ByteArray =
            ByteArray(blob.size) { index -> (blob[index].toInt() xor key).toByte() }
    }
}
