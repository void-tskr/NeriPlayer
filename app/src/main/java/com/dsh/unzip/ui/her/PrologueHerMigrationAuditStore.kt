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
    private val historyBackupDir: File = File(journalFile.absoluteFile.parentFile, "migration-history-backup"),
    private val recoveryDir: File = File(journalFile.absoluteFile.parentFile, "migration-recovery"),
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

    fun markAuditPending(audit: HerMigrationAudit): Result<Unit> = runCatching {
        val journal = read().getOrThrow()
        if (journal.current?.id != audit.id) error("migration journal current mismatch")
        write(
            journal.copy(
                current = audit.copy(status = HER_MIGRATION_STATUS_AUDIT_PENDING)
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
            val backup = historyBackupFile(audit.id)
            if (!backup.isFile) {
                PrologueHerAtomicFile.writeBlocking(backup, historyFile.readBytes())
                check(readEnvelope(backup).getOrThrow().id == completed.id) { "history backup readback mismatch" }
            }
        }
        val history = journal.history.filterNot { it.id == completed.id } + completed
        write(journal.copy(current = completed, history = history))
        completed
    }

    fun upsertExclusion(audit: HerMigrationExclusionAudit): Result<Unit> = runCatching {
        val journal = read().getOrThrow()
        val entries = journal.exclusions.filterNot { it.exclusionId == audit.exclusionId } + audit
        write(journal.copy(exclusions = entries))
    }

    fun reconcile(state: HerState): Result<HerMigrationAudit?> = runCatching {
        val journal = read().getOrThrow()
        val current = journal.current
        val stateMigrationId = state.lastMigrationId
        if (current == null) {
            if (stateMigrationId != null) {
                error("migration current missing for committed state $stateMigrationId")
            }
            return@runCatching null
        }
        if (stateMigrationId == null) {
            if (current.status == HER_MIGRATION_STATUS_STARTED) return@runCatching current
            error("state has no committed migration for journal ${current.id}")
        }
        if (stateMigrationId != current.id) error("migration journal/state id mismatch")
        if (current.status == HER_MIGRATION_STATUS_STARTED) {
            val committed = current.copy(status = HER_MIGRATION_STATUS_STATE_COMMITTED)
            write(journal.copy(current = committed))
            return@runCatching committed
        }
        if (current.status == HER_MIGRATION_STATUS_STATE_COMMITTED ||
            current.status == HER_MIGRATION_STATUS_AUDIT_PENDING
        ) {
            val history = readHistory(current.id).getOrThrow()
            if (history.status == HER_MIGRATION_STATUS_COMPLETED) {
                val completed = current.copy(status = HER_MIGRATION_STATUS_COMPLETED)
                write(
                    journal.copy(
                        current = completed,
                        history = journal.history.filterNot { it.id == completed.id } + completed
                    )
                )
                return@runCatching completed
            }
            return@runCatching current
        }
        if (current.status == HER_MIGRATION_STATUS_COMPLETED) {
            val history = readHistory(current.id).getOrThrow()
            if (history.status != HER_MIGRATION_STATUS_COMPLETED) {
                error("completed migration lacks sealed history")
            }
        }
        current
    }

    fun replaceExclusionIndex(audits: List<HerMigrationExclusionAudit>): Result<Unit> = runCatching {
        val journal = runCatching { read().getOrThrow() }.getOrNull() ?: HerMigrationJournalFile()
        write(journal.copy(exclusions = audits))
    }

    fun rebuildHistoryIndex(): Result<List<HerMigrationAudit>> = runCatching {
        val journal = runCatching { read().getOrThrow() }.getOrNull() ?: HerMigrationJournalFile()
        val files = historyDir.listFiles().orEmpty().filter {
            it.isFile && it.name.endsWith(".enc") && !it.name.endsWith(".bak")
        }
        val sealed = files.map { file -> readEnvelope(file).getOrThrow() }
            .sortedBy { it.startedAt }
        write(journal.copy(history = sealed))
        sealed
    }

    fun historyBackupFile(migrationId: String): File = File(historyBackupDir, "$migrationId.enc")

    fun recoverHistory(migrationId: String): Result<HerMigrationAudit> = runCatching {
        val primary = historyFile(migrationId)
        if (primary.isFile) {
            runCatching { readEnvelope(primary).getOrThrow() }.getOrNull()?.let { return@runCatching it }
        }
        val backup = historyBackupFile(migrationId)
        check(backup.isFile) { "trusted history backup missing" }
        val backupBytes = backup.readBytes()
        val audit = readEnvelope(backup).getOrThrow()
        PrologueHerAtomicFile.writeBlocking(primary, backupBytes)
        val verified = readEnvelope(primary).getOrThrow()
        check(verified.id == audit.id) { "history recovery readback mismatch" }
        val recovery = HerAuditRecoveryRecord(
            targetId = migrationId,
            originalFileSha256 = sha256Hex(backupBytes),
            recoveredFrom = backup.name,
            recoveredAt = System.currentTimeMillis(),
            verificationResult = "verified backup full bytes"
        )
        val recoveryFile = File(recoveryDir, "$migrationId.recovery.enc")
        val recoveryPlain = gson.toJson(recovery).toByteArray(Charsets.UTF_8)
        PrologueHerAtomicFile.writeBlocking(recoveryFile, cipher.encrypt(recoveryPlain))
        verified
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

internal class PrologueHerExclusionAuditStore(
    private val exclusionDir: File,
    private val journalStore: PrologueHerMigrationAuditStore,
    private val cipher: PrologueHerCipher,
    private val gson: Gson = GsonBuilder().disableHtmlEscaping().create(),
    private val exportDir: File = File(exclusionDir.absoluteFile.parentFile, "migration-exports")
) {
    fun read(exclusionId: String): Result<HerMigrationExclusionLog> = runCatching {
        val file = file(exclusionId)
        if (!file.isFile) error("exclusion audit not found")
        val plain = cipher.decrypt(file.readBytes()).toString(Charsets.UTF_8)
        gson.fromJson(plain, HerMigrationExclusionLog::class.java)
            ?: error("exclusion audit did not map")
    }

    fun prepare(
        audit: HerMigrationExclusionAudit,
        exportBytes: ByteArray? = null
    ): Result<HerMigrationExclusionLog> = runCatching {
        require(audit.targetRecordKeys.isNotEmpty()) { "exclusion target set is empty" }
        require(audit.targetSetSha256 == exclusionTargetSetSha256(audit.targetRecordKeys)) {
            "exclusion target set digest mismatch"
        }
        if (exportBytes != null) {
            require(sha256Hex(exportBytes) == audit.exportFileSha256) {
                "exclusion export digest mismatch"
            }
            val exportFile = exportFile(audit.exclusionId)
            PrologueHerAtomicFile.writeBlocking(exportFile, cipher.encrypt(exportBytes))
            require(cipher.decrypt(exportFile.readBytes()).contentEquals(exportBytes)) {
                "exclusion export readback mismatch"
            }
        }
        if (file(audit.exclusionId).isFile) {
            val existing = read(audit.exclusionId).getOrThrow()
            require(existing.audit.targetRecordKeys == audit.targetRecordKeys &&
                existing.audit.targetSetSha256 == audit.targetSetSha256 &&
                existing.audit.migrationId == audit.migrationId &&
                existing.audit.originalType == audit.originalType &&
                existing.audit.originalId == audit.originalId &&
                existing.audit.exportFileSha256 == audit.exportFileSha256 &&
                existing.audit.exportVerification == audit.exportVerification &&
                existing.audit.ownerConfirmedAt == audit.ownerConfirmedAt &&
                existing.audit.reason == audit.reason
            ) { "exclusion already exists with different audit facts" }
            return@runCatching existing
        }
        val log = HerMigrationExclusionLog(
            audit = audit.copy(
                status = HER_MIGRATION_EXCLUSION_PREPARED,
                updatedAt = System.currentTimeMillis()
            ),
            events = listOf(
                HerMigrationExclusionEvent(
                    sequence = 1,
                    state = HER_MIGRATION_EXCLUSION_PREPARED,
                    at = System.currentTimeMillis(),
                    evidence = "audit sealed"
                )
            )
        )
        writeAndIndex(log)
        log
    }

    fun begin(exclusionId: String): Result<HerMigrationExclusionLog> = transition(
        exclusionId = exclusionId,
        allowedFrom = setOf(
            HER_MIGRATION_EXCLUSION_PREPARED,
            HER_MIGRATION_EXCLUSION_FAILED
        ),
        to = HER_MIGRATION_EXCLUSION_EXECUTING,
        targetCheck = null,
        evidence = "execution started"
    )

    fun complete(
        exclusionId: String,
        targetCheck: String,
        evidence: String
    ): Result<HerMigrationExclusionLog> = transition(
        exclusionId = exclusionId,
        allowedFrom = setOf(
            HER_MIGRATION_EXCLUSION_EXECUTING,
            HER_MIGRATION_EXCLUSION_UNKNOWN
        ),
        to = HER_MIGRATION_EXCLUSION_COMPLETED,
        targetCheck = targetCheck,
        evidence = evidence
    )

    fun fail(
        exclusionId: String,
        targetCheck: String,
        evidence: String
    ): Result<HerMigrationExclusionLog> = transition(
        exclusionId = exclusionId,
        allowedFrom = setOf(
            HER_MIGRATION_EXCLUSION_PREPARED,
            HER_MIGRATION_EXCLUSION_EXECUTING,
            HER_MIGRATION_EXCLUSION_UNKNOWN
        ),
        to = HER_MIGRATION_EXCLUSION_FAILED,
        targetCheck = targetCheck,
        evidence = evidence
    )

    fun markUnknown(exclusionId: String, evidence: String): Result<HerMigrationExclusionLog> = transition(
        exclusionId = exclusionId,
        allowedFrom = setOf(HER_MIGRATION_EXCLUSION_EXECUTING),
        to = HER_MIGRATION_EXCLUSION_UNKNOWN,
        targetCheck = HER_EXCLUSION_TARGET_UNVERIFIABLE,
        evidence = evidence
    )

    private fun transition(
        exclusionId: String,
        allowedFrom: Set<String>,
        to: String,
        targetCheck: String?,
        evidence: String
    ): Result<HerMigrationExclusionLog> = runCatching {
        val current = read(exclusionId).getOrThrow()
        check(current.audit.status in allowedFrom) {
            "illegal exclusion transition ${current.audit.status} -> $to"
        }
        if (to == HER_MIGRATION_EXCLUSION_COMPLETED) {
            check(targetCheck == HER_EXCLUSION_TARGET_FULLY_APPLIED) {
                "COMPLETED requires FULLY_APPLIED target check"
            }
        }
        if (to == HER_MIGRATION_EXCLUSION_FAILED) {
            check(targetCheck == HER_EXCLUSION_TARGET_NOT_APPLIED) {
                "FAILED requires NOT_APPLIED target check"
            }
        }
        val now = System.currentTimeMillis()
        val nextAudit = current.audit.copy(status = to, updatedAt = now)
        val next = current.copy(
            audit = nextAudit,
            events = current.events + HerMigrationExclusionEvent(
                sequence = (current.events.maxOfOrNull { it.sequence } ?: 0) + 1,
                state = to,
                at = now,
                targetCheck = targetCheck,
                evidence = evidence.take(1_000)
            )
        )
        writeAndIndex(next)
        next
    }

    fun readExport(exclusionId: String): Result<ByteArray> = runCatching {
        val file = exportFile(exclusionId)
        if (!file.isFile) error("exclusion export not found")
        cipher.decrypt(file.readBytes())
    }

    fun exportFile(exclusionId: String): File = File(exportDir, "$exclusionId.enc")

    fun rebuildExclusionIndex(): Result<List<HerMigrationExclusionAudit>> = runCatching {
        val files = exclusionDir.listFiles().orEmpty().filter {
            it.isFile && it.name.endsWith(".enc") && !it.name.endsWith(".bak")
        }
        val audits = files.map { file ->
            val plain = cipher.decrypt(file.readBytes()).toString(Charsets.UTF_8)
            gson.fromJson(plain, HerMigrationExclusionLog::class.java)?.audit
                ?: error("exclusion log did not map: ${file.name}")
        }.sortedBy { it.ownerConfirmedAt }
        journalStore.replaceExclusionIndex(audits).getOrThrow()
        audits
    }

    private fun writeAndIndex(log: HerMigrationExclusionLog) {
        val file = file(log.audit.exclusionId)
        val plain = gson.toJson(log).toByteArray(Charsets.UTF_8)
        PrologueHerAtomicFile.writeBlocking(file, cipher.encrypt(plain))
        val readback = read(log.audit.exclusionId).getOrThrow()
        check(readback.audit.exclusionId == log.audit.exclusionId) { "exclusion readback mismatch" }
        journalStore.upsertExclusion(readback.audit).getOrThrow()
    }

    private fun file(id: String): File = File(exclusionDir, "$id.enc")
}
