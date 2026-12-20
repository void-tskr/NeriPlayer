package com.dsh.unzip.ui.her

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PrologueHerExclusionAuditStoreTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val cipher = ReversingCipher()
    private val journal get() = File(temp.root, "migration.enc")
    private val historyDir get() = File(temp.root, "migration-history")
    private val exclusionDir get() = File(temp.root, "migration-exclusions")
    private val journalStore by lazy { PrologueHerMigrationAuditStore(journal, historyDir, cipher = cipher) }
    private val store by lazy { PrologueHerExclusionAuditStore(exclusionDir, journalStore, cipher) }

    @Test
    fun `prepared exclusion is independent from execution and requires full target check`() {
        val audit = audit("ex-1")
        val prepared = store.prepare(audit).getOrThrow()
        assertEquals(HER_MIGRATION_EXCLUSION_PREPARED, prepared.audit.status)
        assertEquals(HER_MIGRATION_EXCLUSION_PREPARED, journalStore.read().getOrThrow().exclusions.single().status)

        val executing = store.begin("ex-1").getOrThrow()
        assertEquals(HER_MIGRATION_EXCLUSION_EXECUTING, executing.audit.status)
        assertTrue(store.complete("ex-1", HER_EXCLUSION_TARGET_FULLY_APPLIED, "checked").isSuccess)
        assertEquals(HER_MIGRATION_EXCLUSION_COMPLETED, store.read("ex-1").getOrThrow().audit.status)
    }

    @Test
    fun `complete rejects partial or unverified target check`() {
        store.prepare(audit("ex-2")).getOrThrow()
        store.begin("ex-2").getOrThrow()
        assertTrue(store.complete("ex-2", HER_EXCLUSION_TARGET_PARTIALLY_APPLIED, "partial").isFailure)
        assertEquals(HER_MIGRATION_EXCLUSION_EXECUTING, store.read("ex-2").getOrThrow().audit.status)
    }

    @Test
    fun `unknown cannot auto retry or complete without verified target`() {
        store.prepare(audit("ex-3")).getOrThrow()
        store.begin("ex-3").getOrThrow()
        store.markUnknown("ex-3", "crash").getOrThrow()
        assertTrue(store.begin("ex-3").isFailure)
        assertTrue(store.fail("ex-3", HER_EXCLUSION_TARGET_UNVERIFIABLE, "unknown").isFailure)
        assertTrue(store.complete("ex-3", HER_EXCLUSION_TARGET_FULLY_APPLIED, "owner verified").isSuccess)
    }

    @Test
    fun `preparing same exclusion is idempotent but different facts are rejected`() {
        val audit = audit("ex-4")
        store.prepare(audit).getOrThrow()
        store.prepare(audit).getOrThrow()
        assertEquals(1, store.read("ex-4").getOrThrow().events.size)
        assertTrue(store.prepare(audit.copy(exportFileSha256 = "changed")).isFailure)
    }

    @Test
    fun `verify requires state summary and checks the complete target set`() {
        val audit = audit("ex-5")
        val privateScope = "scope-private"
        val old = HerState(
            messages = listOf(HerChatMessage(id = "m1"), HerChatMessage(id = "m2")),
            lastMigrationId = "mig-1",
            migrationAudits = listOf(
                HerMigrationAudit(
                    id = "mig-1",
                    fromSchema = 3,
                    toSchema = 4,
                    fromLegacyVersion = 0,
                    toLegacyVersion = 1,
                    status = HER_MIGRATION_STATUS_COMPLETED,
                    startedAt = 1L,
                    exclusionIds = listOf("ex-5"),
                    excludedTargetSetSha256 = audit.targetSetSha256
                )
            )
        )
        val partial = old.copy(messages = listOf(HerChatMessage(id = "m1")))
        val noSummary = old.copy(migrationAudits = emptyList())
        val full = old.copy(messages = emptyList())
        val exportBytes = "export-sha".toByteArray(Charsets.UTF_8)
        assertEquals(
            HER_EXCLUSION_TARGET_UNVERIFIABLE,
            verifyExclusionTargetSet(noSummary, audit, old, exportBytes)
        )
        assertEquals(
            HER_EXCLUSION_TARGET_PARTIALLY_APPLIED,
            verifyExclusionTargetSet(partial, audit, old, exportBytes)
        )
        assertEquals(
            HER_EXCLUSION_TARGET_FULLY_APPLIED,
            verifyExclusionTargetSet(full, audit, old, exportBytes)
        )
        assertEquals(
            HER_EXCLUSION_TARGET_UNVERIFIABLE,
            verifyExclusionTargetSet(full, audit, old, "wrong".toByteArray())
        )
    }

    @Test
    fun `exclusion index can be rebuilt from sealed logs without current inference`() {
        store.prepare(audit("ex-index-1")).getOrThrow()
        store.prepare(audit("ex-index-2")).getOrThrow()
        journal.delete()
        val rebuilt = store.rebuildExclusionIndex().getOrThrow()
        assertEquals(listOf("ex-1", "ex-2").size, rebuilt.size)
        assertEquals(2, journalStore.read().getOrThrow().exclusions.size)
    }

    private fun audit(id: String): HerMigrationExclusionAudit = HerMigrationExclusionAudit(
        exclusionId = id,
        migrationId = "mig-1",
        originalType = "message",
        originalId = "m1",
        exportFileSha256 = sha256Hex("export-sha".toByteArray(Charsets.UTF_8)),
        exportVerification = "verified",
        ownerConfirmedAt = 1L,
        reason = "too large",
        targetRecordKeys = listOf("message:m1", "message:m2")
    )

    private class ReversingCipher : PrologueHerCipher {
        override fun encrypt(plain: ByteArray): ByteArray = plain.reversedArray()
        override fun decrypt(blob: ByteArray): ByteArray = blob.reversedArray()
    }
}
