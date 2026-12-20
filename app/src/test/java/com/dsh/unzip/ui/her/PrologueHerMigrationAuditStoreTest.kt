package com.dsh.unzip.ui.her

import org.junit.Assert.assertArrayEquals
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
        store.markAuditPending(audit).getOrThrow()
        assertEquals(HER_MIGRATION_STATUS_AUDIT_PENDING, store.read().getOrThrow().current?.status)

        val completed = store.complete(audit).getOrThrow()

        assertEquals(HER_MIGRATION_STATUS_COMPLETED, completed.status)
        assertEquals(HER_MIGRATION_STATUS_COMPLETED, store.read().getOrThrow().current?.status)
        assertEquals(id, store.read().getOrThrow().history.single().id)
        assertTrue(store.historyFile(id).isFile)
        assertEquals(completed.id, store.readHistory(id).getOrThrow().id)
    }

    @Test
    fun `begin records explicit legacy versions and fail retains them`() {
        val entry = store.begin(
            migrationId = "mig-legacy",
            fromSchema = 4,
            toSchema = 5,
            backupRef = null,
            startedAt = 1L,
            kind = HER_MIGRATION_KIND_SAMPLE_SECURITY,
            fromLegacyVersion = 1,
            toLegacyVersion = 1
        ).getOrThrow()
        assertEquals(1, entry.fromLegacyVersion)
        assertEquals(1, entry.toLegacyVersion)
        store.fail(entry, "injected").getOrThrow()
        val current = store.read().getOrThrow().current!!
        assertEquals(HER_MIGRATION_STATUS_FAILED, current.status)
        assertEquals(1, current.fromLegacyVersion)
        assertEquals(1, current.toLegacyVersion)
    }

    @Test
    fun `sealed history is read back before success`() {
        val id = "mig-readback"
        val started = store.begin(id, 3, 4, null, 10L).getOrThrow()
        store.markStateCommitted(started).getOrThrow()
        store.complete(started).getOrThrow()
        assertEquals(1, store.read().getOrThrow().history.count { it.id == id })
    }

    @Test
    fun `corrupt history is recovered from verified full-byte backup with record`() {
        val id = "mig-history-recover"
        val started = store.begin(id, 3, 4, null, 10L).getOrThrow()
        store.markStateCommitted(started).getOrThrow()
        store.complete(started).getOrThrow()
        val history = store.historyFile(id)
        val original = history.readBytes()
        history.writeBytes(byteArrayOf(1, 2, 3))
        assertTrue(store.readHistory(id).isFailure)

        val recovered = store.recoverHistory(id).getOrThrow()

        assertEquals(original.toList(), history.readBytes().toList())
        assertEquals(id, recovered.id)
        assertTrue(File(temp.root, "migration-recovery").listFiles().orEmpty().isNotEmpty())
        assertEquals(id, store.readHistory(id).getOrThrow().id)
    }

    @Test
    fun `reconcile recovers started current from committed State and history`() {
        val id = "mig-reconcile"
        val started = store.begin(id, 3, 4, null, 10L).getOrThrow()
        val state = HerState(
            lastMigrationId = id,
            migrationAudits = listOf(
                started.copy(status = HER_MIGRATION_STATUS_STATE_COMMITTED)
            )
        )
        assertEquals(HER_MIGRATION_STATUS_STATE_COMMITTED, store.reconcile(state).getOrThrow()?.status)
        store.complete(started).getOrThrow()
        assertEquals(HER_MIGRATION_STATUS_COMPLETED, store.reconcile(state).getOrThrow()?.status)
    }

    @Test
    fun `corrupt journal blocks index rebuilds and is not overwritten`() {
        journal.writeBytes(byteArrayOf(1, 2, 3, 4))
        val before = journal.readBytes()

        assertTrue(store.rebuildHistoryIndex().isFailure)
        assertTrue(store.replaceExclusionIndex(emptyList()).isFailure)
        assertArrayEquals(before, journal.readBytes())
    }

    @Test
    fun `history index rebuilds from sealed files while current stays absent`() {
        val first = store.begin("mig-rebuild-1", 3, 4, null, 1L).getOrThrow()
        store.markStateCommitted(first).getOrThrow()
        store.complete(first).getOrThrow()
        journal.delete()

        val rebuilt = store.rebuildHistoryIndex().getOrThrow()

        assertEquals(listOf("mig-rebuild-1"), rebuilt.map { it.id })
        assertEquals(null, store.read().getOrThrow().current)
        assertTrue(store.read().getOrThrow().history.any { it.id == "mig-rebuild-1" })
    }

    @Test
    fun `current missing cannot be inferred from state marker`() {
        val state = HerState(lastMigrationId = "mig-missing")
        assertTrue(store.reconcile(state).isFailure)
    }

    @Test
    fun `state without migration is not completed`() {
        assertEquals(null, store.reconcile(HerState()).getOrThrow())
    }

    private class SimpleCipher : PrologueHerCipher {
        override fun encrypt(plain: ByteArray): ByteArray = plain.reversedArray()
        override fun decrypt(blob: ByteArray): ByteArray = blob.reversedArray()
    }
}
