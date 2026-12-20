package com.dsh.unzip.ui.her

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import java.io.File

internal data class HerMigrationJournalFile(
    val formatVersion: Int = 1,
    val current: HerMigrationAudit? = null,
    val history: List<HerMigrationAudit> = emptyList(),
    val exclusions: List<HerMigrationExclusionAudit> = emptyList()
)

/**
 * Stage 3A encrypted migration journal. The independent history file is written
 * before the journal index records COMPLETED.
 */
internal class PrologueHerMigrationAuditStore(
    private val journalFile: File,
    private val historyDir: File = File(journalFile.absoluteFile.parentFile, "migration-history"),
    private val cipher: PrologueHerCipher,
    private val gson: Gson = GsonBuilder().disableHtmlEscaping().create()
) {
    fun read(): Result<HerMigrationJournalFile> = runCatching {
        if (!journalFile.isFile) return@runCatching HerMigrationJournalFile()
        val plain = cipher.decrypt(journalFile.readBytes()).toString(Charsets.UTF_8)
        gson.fromJson(plain, HerMigrationJournalFile::class.java)
            ?: throw IllegalStateException("migration.enc did not map to journal")
    }

    fun begin(
        migrationId: String,
        fromSchema: Int,
        toSchema: Int,
        backupRef: String?,
        startedAt: Long
    ): Result<HerMigrationAudit> = runCatching {
        val journal = read().getOrThrow()
        val entry = HerMigrationAudit(
            id = migrationId,
            fromSchema = fromSchema,
            toSchema = toSchema,
            fromLegacyVersion = 0,
            toLegacyVersion = HER_LEGACY_MIGRATION_VERSION,
            status = HER_MIGRATION_STATUS_STARTED,
            backupRef = backupRef,
            startedAt = startedAt
        )
        write(journal.copy(current = entry))
        entry
    }

    fun markStateCommitted(audit: HerMigrationAudit): Result<Unit> = runCatching {
        val journal = read().getOrThrow()
        if (journal.current?.id != audit.id) error("migration journal current mismatch")
        write(
            journal.copy(
                current = audit.copy(status = HER_MIGRATION_STATUS_STATE_COMMITTED)
            )
        )
    }

    fun fail(audit: HerMigrationAudit, error: String): Result<Unit> = runCatching {
        val journal = read().getOrThrow()
        if (journal.current?.id != audit.id) error("migration journal current mismatch")
        write(
            journal.copy(
                current = audit.copy(
                    status = HER_MIGRATION_STATUS_FAILED,
                    completedAt = System.currentTimeMillis(),
                    error = error.take(1_000)
                )
            )
        )
    }

    fun complete(audit: HerMigrationAudit): Result<HerMigrationAudit> = runCatching {
        val journal = read().getOrThrow()
        if (journal.current?.id != audit.id) error("migration journal current mismatch")
        val completed = audit.copy(
            status = HER_MIGRATION_STATUS_COMPLETED,
            completedAt = audit.completedAt ?: System.currentTimeMillis()
        )
        // Independent history is authoritative for sealed audit facts. It is
        // written and verified before the journal index is advanced.
        val historyFile = historyFile(audit.id)
        if (historyFile.isFile) {
            val existing = readEnvelope(historyFile).getOrThrow()
            check(existing.id == audit.id) { "history id mismatch" }
        } else {
            writeEnvelope(historyFile, completed)
            val readback = readEnvelope(historyFile).getOrThrow()
            check(readback.id == completed.id) { "history readback mismatch" }
        }
        val history = journal.history.filterNot { it.id == completed.id } + completed
        write(journal.copy(current = completed, history = history))
        completed
    }

    fun historyFile(migrationId: String): File = File(historyDir, "$migrationId.enc")

    fun readHistory(migrationId: String): Result<HerMigrationAudit> = runCatching {
        readEnvelope(historyFile(migrationId)).getOrThrow()
    }

    private fun readEnvelope(file: File): Result<HerMigrationAudit> = runCatching {
        val plain = cipher.decrypt(file.readBytes()).toString(Charsets.UTF_8)
        gson.fromJson(plain, HerMigrationAudit::class.java)
            ?: throw IllegalStateException("history did not map")
    }

    private fun writeEnvelope(file: File, audit: HerMigrationAudit) {
        val plain = gson.toJson(audit).toByteArray(Charsets.UTF_8)
        PrologueHerAtomicFile.writeBlocking(file, cipher.encrypt(plain))
    }

    private fun write(journal: HerMigrationJournalFile) {
        val plain = gson.toJson(journal).toByteArray(Charsets.UTF_8)
        PrologueHerAtomicFile.writeBlocking(journalFile, cipher.encrypt(plain))
    }
}
