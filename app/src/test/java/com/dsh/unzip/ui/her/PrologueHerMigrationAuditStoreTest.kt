package com.dsh.unzip.ui.her

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class PrologueHerMigrationAuditStoreTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val cipher = SimpleCipher()
    private val journal get() = File(temp.root, "migration.enc")
    private val store by lazy { PrologueHerMigrationAuditStore(journal, cipher = cipher) }

    @Test
    fun `journal advances started to state committed to completed with sealed history`() {
        val id = "mig-journal"
        val started = store.begin(id, 3, 4, "backup.enc", 10L).getOrThrow()
        assertEquals(HER_MIGRATION_STATUS_STARTED, store.read().getOrThrow().current?.status)
        val audit = started.copy(counts = "quarantine=2", quarantineCount = 2)
        store.markStateCommitted(audit).getOrThrow()
        assertEquals(HER_MIGRATION_STATUS_STATE_COMMITTED, store.read().getOrThrow().current?.status)

        val completed = store.complete(audit).getOrThrow()

        assertEquals(HER_MIGRATION_STATUS_COMPLETED, completed.status)
        assertEquals(HER_MIGRATION_STATUS_COMPLETED, store.read().getOrThrow().current?.status)
        assertEquals(id, store.read().getOrThrow().history.single().id)
        assertTrue(store.historyFile(id).isFile)
        assertEquals(completed.id, store.readHistory(id).getOrThrow().id)
    }

    @Test
    fun `sealed history is read back before success`() {
        val id = "mig-readback"
        val started = store.begin(id, 3, 4, null, 10L).getOrThrow()
        store.markStateCommitted(started).getOrThrow()
        store.complete(started).getOrThrow()
        assertEquals(1, store.read().getOrThrow().history.count { it.id == id })
    }

    private class SimpleCipher : PrologueHerCipher {
        override fun encrypt(plain: ByteArray): ByteArray = plain.reversedArray()
        override fun decrypt(blob: ByteArray): ByteArray = blob.reversedArray()
    }
}
