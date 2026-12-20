package com.dsh.unzip.ui.her

import com.google.gson.Gson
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
        val prepared = store.prepare(audit, "export-sha".toByteArray()).getOrThrow()
        assertEquals(HER_MIGRATION_EXCLUSION_PREPARED, prepared.audit.status)
        assertEquals(HER_MIGRATION_EXCLUSION_PREPARED, journalStore.read().getOrThrow().exclusions.single().status)

        val executing = store.begin("ex-1").getOrThrow()
        assertEquals(HER_MIGRATION_EXCLUSION_EXECUTING, executing.audit.status)
        assertTrue(store.complete("ex-1", HER_EXCLUSION_TARGET_FULLY_APPLIED, "checked").isSuccess)
        assertEquals(HER_MIGRATION_EXCLUSION_COMPLETED, store.read("ex-1").getOrThrow().audit.status)
    }

    @Test
    fun `failed exclusion requires explicit owner confirmation and revalidated export`() {
        val id = "ex-failed"
        store.prepare(audit(id), "export-sha".toByteArray()).getOrThrow()
        store.begin(id).getOrThrow()
        store.fail(id, HER_EXCLUSION_TARGET_NOT_APPLIED, "not applied").getOrThrow()

        assertTrue(store.begin(id).isFailure)
        store.confirmRetry(id).getOrThrow()
        assertEquals(HER_MIGRATION_EXCLUSION_EXECUTING, store.begin(id).getOrThrow().audit.status)
    }

    @Test
    fun `failed exclusion retry rejects replaced export bytes`() {
        val id = "ex-replaced-export"
        store.prepare(audit(id), "export-sha".toByteArray()).getOrThrow()
        store.begin(id).getOrThrow()
        store.fail(id, HER_EXCLUSION_TARGET_NOT_APPLIED, "not applied").getOrThrow()
        store.exportFile(id).writeBytes(cipher.encrypt("tampered".toByteArray()))

        assertTrue(store.confirmRetry(id).isFailure)
        assertTrue(store.begin(id).isFailure)
    }

    @Test
    fun `event tamper deletion reorder and duplicate sequence all fail closed`() {
        val id = "ex-chain"
        store.prepare(audit(id), "export-sha".toByteArray()).getOrThrow()
        store.begin(id).getOrThrow()
        store.complete(id, HER_EXCLUSION_TARGET_FULLY_APPLIED, "done").getOrThrow()
        val original = rawLog(id)

        val tampered = original.copy(
            events = original.events.mapIndexed { index, event ->
                if (index == 1) event.copy(evidence = "tampered") else event
            }
        )
        writeRaw(id, tampered)
        assertTrue(store.read(id).isFailure)

        val deleted = original.copy(events = listOf(original.events.first(), original.events.last()))
        writeRaw(id, deleted)
        assertTrue(store.read(id).isFailure)

        val reordered = original.copy(events = original.events.reversed())
        writeRaw(id, reordered)
        assertTrue(store.read(id).isFailure)

        val duplicated = original.copy(
            events = original.events.mapIndexed { index, event ->
                if (index == 2) event.copy(sequence = 2) else event
            }
        )
        writeRaw(id, duplicated)
        assertTrue(store.read(id).isFailure)
    }

    @Test
    fun `forged illegal transition and modified initial audit fail closed`() {
        val id = "ex-forged"
        val prepared = store.prepare(audit(id), "export-sha".toByteArray()).getOrThrow()
        val now = System.currentTimeMillis()
        val previous = prepared.events.last().eventSha256
        val forgedEvent = HerMigrationExclusionEvent(
            sequence = 2,
            prevEventSha256 = previous,
            state = HER_MIGRATION_EXCLUSION_COMPLETED,
            at = now,
            targetCheck = HER_EXCLUSION_TARGET_FULLY_APPLIED,
            evidence = "forged"
        )
        val forged = prepared.copy(
            audit = prepared.audit.copy(
                status = HER_MIGRATION_EXCLUSION_COMPLETED,
                updatedAt = now
            ),
            events = prepared.events + forgedEvent
        )
        writeRaw(id, forged)
        assertTrue(store.read(id).isFailure)

        writeRaw(id, prepared.copy(initialAudit = prepared.initialAudit?.copy(reason = "changed")))
        assertTrue(store.read(id).isFailure)
    }

    @Test
    fun `complete rejects partial or unverified target check`() {
        store.prepare(audit("ex-2"), "export-sha".toByteArray()).getOrThrow()
        store.begin("ex-2").getOrThrow()
        assertTrue(store.complete("ex-2", HER_EXCLUSION_TARGET_PARTIALLY_APPLIED, "partial").isFailure)
        assertEquals(HER_MIGRATION_EXCLUSION_EXECUTING, store.read("ex-2").getOrThrow().audit.status)
    }

    @Test
    fun `unknown cannot auto retry or complete without verified target`() {
        store.prepare(audit("ex-3"), "export-sha".toByteArray()).getOrThrow()
        store.begin("ex-3").getOrThrow()
        store.markUnknown("ex-3", "crash").getOrThrow()
        assertTrue(store.begin("ex-3").isFailure)
        assertTrue(store.fail("ex-3", HER_EXCLUSION_TARGET_UNVERIFIABLE, "unknown").isFailure)
        assertTrue(store.complete("ex-3", HER_EXCLUSION_TARGET_FULLY_APPLIED, "owner verified").isSuccess)
    }

    @Test
    fun `preparing same exclusion is idempotent but different facts are rejected`() {
        val audit = audit("ex-4")
        store.prepare(audit, "export-sha".toByteArray()).getOrThrow()
        store.prepare(audit, "export-sha".toByteArray()).getOrThrow()
        assertEquals(1, store.read("ex-4").getOrThrow().events.size)
        assertTrue(store.prepare(audit.copy(exportFileSha256 = "changed")).isFailure)
    }

    @Test
    fun `confirmation event tamper deletion and time change fail closed`() {
        val id = "ex-confirmation-tamper"
        store.prepare(audit(id), "export-sha".toByteArray()).getOrThrow()
        store.begin(id).getOrThrow()
        store.fail(id, HER_EXCLUSION_TARGET_NOT_APPLIED, "not applied").getOrThrow()
        store.confirmRetry(id).getOrThrow()
        val log = rawLog(id)
        val confirmation = log.events.last()
        assertEquals(HER_EXCLUSION_CONFIRMATION_OWNER_RETRY, confirmation.confirmationType)

        writeRaw(id, log.copy(events = log.events.dropLast(1) + confirmation.copy(evidence = "tampered")))
        assertTrue(store.read(id).isFailure)

        writeRaw(id, log.copy(events = log.events.dropLast(1)))
        assertTrue(store.read(id).isFailure)

        writeRaw(id, log.copy(events = log.events.dropLast(1) + confirmation.copy(at = confirmation.at + 1)))
        assertTrue(store.read(id).isFailure)
    }

    @Test
    fun `unconfirmed failed execution and forged confirmation predecessor are rejected`() {
        val id = "ex-unconfirmed"
        store.prepare(audit(id), "export-sha".toByteArray()).getOrThrow()
        store.begin(id).getOrThrow()
        store.fail(id, HER_EXCLUSION_TARGET_NOT_APPLIED, "not applied").getOrThrow()
        val log = rawLog(id)
        val previous = log.events.last().eventSha256
        val now = System.currentTimeMillis()
        val forgedExecution = HerMigrationExclusionEvent(
            sequence = log.events.size + 1,
            prevEventSha256 = previous,
            state = HER_MIGRATION_EXCLUSION_EXECUTING,
            at = now,
            evidence = "unconfirmed"
        )
        writeRaw(
            id,
            log.copy(
                audit = log.audit.copy(status = HER_MIGRATION_EXCLUSION_EXECUTING, updatedAt = now),
                events = log.events + forgedExecution
            )
        )
        assertTrue(store.read(id).isFailure)

        writeRaw(id, log)
        store.confirmRetry(id).getOrThrow()
        val confirmed = rawLog(id)
        val forgedConfirmation = HerMigrationExclusionEvent(
            sequence = confirmed.events.size + 1,
            prevEventSha256 = confirmed.events.last().eventSha256,
            state = HER_MIGRATION_EXCLUSION_EXECUTING,
            at = now,
            evidence = "bad confirmation",
            confirmationType = HER_EXCLUSION_CONFIRMATION_OWNER_RETRY
        )
        writeRaw(
            id,
            confirmed.copy(
                audit = confirmed.audit.copy(status = HER_MIGRATION_EXCLUSION_EXECUTING, updatedAt = now),
                events = confirmed.events + forgedConfirmation
            )
        )
        assertTrue(store.read(id).isFailure)
    }

    @Test
    fun `corrupt journal blocks exclusion index rebuild and keeps original bytes`() {
        store.prepare(audit("ex-corrupt-journal"), "export-sha".toByteArray()).getOrThrow()
        journal.writeBytes(byteArrayOf(9, 8, 7))
        val before = journal.readBytes()

        assertTrue(store.rebuildExclusionIndex().isFailure)

        assertEquals(before.toList(), journal.readBytes().toList())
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
        store.prepare(audit("ex-index-1"), "export-sha".toByteArray()).getOrThrow()
        store.prepare(audit("ex-index-2"), "export-sha".toByteArray()).getOrThrow()
        journal.delete()
        val rebuilt = store.rebuildExclusionIndex().getOrThrow()
        assertEquals(listOf("ex-1", "ex-2").size, rebuilt.size)
        assertEquals(2, journalStore.read().getOrThrow().exclusions.size)
    }

    private fun rawLog(id: String): HerMigrationExclusionLog {
        val file = File(exclusionDir, "$id.enc")
        return Gson().fromJson(
            cipher.decrypt(file.readBytes()).toString(Charsets.UTF_8),
            HerMigrationExclusionLog::class.java
        ) ?: error("log decode failed")
    }

    private fun writeRaw(id: String, log: HerMigrationExclusionLog) {
        File(exclusionDir, "$id.enc").writeBytes(
            cipher.encrypt(Gson().toJson(log).toByteArray(Charsets.UTF_8))
        )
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
