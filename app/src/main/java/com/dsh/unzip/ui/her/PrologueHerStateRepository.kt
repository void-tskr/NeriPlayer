package com.dsh.unzip.ui.her

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

internal sealed interface HerStateReadResult {
    data class Success(
        val state: HerState,
        val migrated: Boolean = false
    ) : HerStateReadResult

    data object NotFound : HerStateReadResult
    data class DecryptionFailed(val cause: Throwable) : HerStateReadResult
    data class JsonParseFailed(val cause: Throwable) : HerStateReadResult
    data class Corrupted(val cause: Throwable) : HerStateReadResult
    data class UnsupportedVersion(val version: Int) : HerStateReadResult
    data class MigrationFailed(
        val from: Int,
        val to: Int,
        val cause: Throwable
    ) : HerStateReadResult
}

internal fun HerStateReadResult.describeFailure(): String = when (this) {
    is HerStateReadResult.Success -> "成功"
    HerStateReadResult.NotFound -> "文件不存在"
    is HerStateReadResult.DecryptionFailed ->
        "解密失败（Keystore 密钥或密文不可用）：" + (cause.message ?: "未知原因")
    is HerStateReadResult.JsonParseFailed ->
        "JSON 解析失败：" + (cause.message ?: "未知原因")
    is HerStateReadResult.Corrupted ->
        if (cause is PrologueHerRollbackRecoveryPendingException) {
            "回滚恢复待处理：" + (cause.message ?: "需要人工检查")
        } else {
            "数据损坏：" + (cause.message ?: "未知原因")
        }
    is HerStateReadResult.UnsupportedVersion -> "数据版本 $version 不受支持"
    is HerStateReadResult.MigrationFailed -> "迁移失败：" + (cause.message ?: "未知原因")
}

private val defaultStateWriter: (File, ByteArray) -> Unit = { file, bytes ->
    PrologueHerAtomicFile.writeBlocking(file, bytes)
}

/**
 * State-only persistence: strict read, atomic save, verified backups and safe restore.
 * Kept independent of Android so the failure paths can be JVM-tested with a fake cipher.
 */
internal class PrologueHerStateRepository(
    private val stateFile: File,
    private val backupDir: File,
    private val cipher: PrologueHerCipher = PrologueHerCrypto,
    private val gson: Gson = GsonBuilder().disableHtmlEscaping().create(),
    private val maxBackups: Int = 10,
    private val maxBackupBytes: Long = 64L * 1024L * 1024L,
    private val writer: (File, ByteArray) -> Unit = defaultStateWriter,
    private val migrationAuditStore: PrologueHerMigrationAuditStore =
        PrologueHerMigrationAuditStore(
            journalFile = File(stateFile.absoluteFile.parentFile, "migration.enc"),
            cipher = cipher
        ),
    private val exclusionAuditStore: PrologueHerExclusionAuditStore =
        PrologueHerExclusionAuditStore(
            exclusionDir = File(stateFile.absoluteFile.parentFile, "migration-exclusions"),
            journalStore = migrationAuditStore,
            cipher = cipher
        )
) {
    private val unifiedStateStore: Boolean get() = writer === defaultStateWriter

    private data class UnifiedAck(
        val state: String,
        val txId: String,
        val revision: Long,
        val stateHash: String,
        val reason: String
    )

    private fun unifiedCommit(txId: String, baseRevision: Long, bytes: ByteArray): UnifiedAck {
        val clazz = Class.forName("moe.ouom.neriplayer.receipt.core.internal.store.HerStateStoreBridge")
        val method = clazz.getMethod(
            "commitState", String::class.java, String::class.java, String::class.java,
            java.lang.Long.TYPE, ByteArray::class.java
        )
        val raw = method.invoke(
            null, stateFile.absolutePath, commitJournalFile().absolutePath, txId, baseRevision, bytes
        ) as String
        return parseUnifiedAck(raw)
    }

    private fun unifiedRecover(): UnifiedAck {
        val clazz = Class.forName("moe.ouom.neriplayer.receipt.core.internal.store.HerStateStoreBridge")
        val method = clazz.getMethod(
            "recoverState", String::class.java, String::class.java
        )
        val raw = method.invoke(
            null, stateFile.absolutePath, commitJournalFile().absolutePath
        ) as String
        return parseUnifiedAck(raw)
    }

    private fun parseUnifiedAck(raw: String): UnifiedAck {
        val parts = raw.split('|', limit = 5)
        require(parts.size == 5) { "invalid unified state store ack" }
        return UnifiedAck(parts[0], parts[1], parts[2].toLongOrNull() ?: 0L, parts[3], parts[4])
    }

    suspend fun load(): HerStateReadResult =
        withContext(Dispatchers.IO) { loadBlocking() }

    suspend fun save(state: HerState): Result<Unit> =
        withContext(Dispatchers.IO) { runCatching { saveBlocking(state) } }

    /** False means the state file did not exist; no backup was written. */
    suspend fun backup(prefix: String): Result<File?> =
        withContext(Dispatchers.IO) { backupBlocking(prefix) }

    suspend fun restore(backupFile: File): Result<Unit> =
        withContext(Dispatchers.IO) { runCatching { restoreBlocking(backupFile) } }

    internal fun loadBlocking(): HerStateReadResult {
        try {
            PrologueHerAtomicFile.recoverPendingRollbacks(stateFile)
        } catch (error: Throwable) {
            return HerStateReadResult.Corrupted(error)
        }
        // Reconcile an interrupted save journal against the actual durable state file.
        runCatching {
            if (unifiedStateStore) unifiedRecover() else reconcileCommitJournal()
        }
        if (!stateFile.isFile) return HerStateReadResult.NotFound
        val bytes = runCatching { stateFile.readBytes() }.getOrElse {
            return HerStateReadResult.Corrupted(it)
        }
        val plain = try {
            String(cipher.decrypt(bytes), Charsets.UTF_8)
        } catch (error: Throwable) {
            return HerStateReadResult.DecryptionFailed(error)
        }
        val decoded = try {
            decodeState(plain)
        } catch (error: JsonParseException) {
            return HerStateReadResult.JsonParseFailed(error)
        } catch (error: Throwable) {
            return HerStateReadResult.Corrupted(error)
        }
        if (decoded.schemaVersion > HER_SCHEMA_VERSION) {
            return HerStateReadResult.UnsupportedVersion(decoded.schemaVersion)
        }

        val state = try {
            PrologueHerMigration.parseStateRaw(decoded.plainJson)
        } catch (error: Throwable) {
            return HerStateReadResult.JsonParseFailed(error)
        }
        // Stage 3B is a separate Schema 4 -> 5 migration with its own backup,
        // migrationId and audit record. Stage 3A completion is not redone.
        if (state.schemaVersion == HER_STAGE3A_SCHEMA_VERSION &&
            state.legacyMigrationVersion >= HER_LEGACY_MIGRATION_VERSION &&
            state.examples.isEmpty()
        ) {
            return migrateStage3B(state)
        }
        if (state.schemaVersion == HER_STAGE3B_SCHEMA_VERSION &&
            state.legacyMigrationVersion >= HER_LEGACY_MIGRATION_VERSION &&
            state.examples.isEmpty()
        ) {
            return migratePhase4(state)
        }
        if (state.schemaVersion == HER_PHASE4_SCHEMA_VERSION &&
            state.legacyMigrationVersion >= HER_LEGACY_MIGRATION_VERSION &&
            state.examples.isEmpty()
        ) {
            return migratePhase5(state)
        }
        if (state.schemaVersion == HER_PHASE5_SCHEMA_VERSION &&
            state.legacyMigrationVersion >= HER_LEGACY_MIGRATION_VERSION &&
            state.examples.isEmpty()
        ) {
            return migratePhase6(state)
        }
        if (state.schemaVersion == HER_PHASE6_SCHEMA_VERSION &&
            state.legacyMigrationVersion >= HER_LEGACY_MIGRATION_VERSION &&
            state.examples.isEmpty()
        ) {
            return migrateCognition(state)
        }
        if (state.schemaVersion == HER_COGNITION_MIGRATION_SCHEMA_VERSION &&
            state.legacyMigrationVersion >= HER_LEGACY_MIGRATION_VERSION &&
            state.examples.isEmpty()
        ) {
            return migratePrecisionErasure(state)
        }
        if (state.schemaVersion == HER_COGNITION_PROVENANCE_SCHEMA_VERSION &&
            state.legacyMigrationVersion >= HER_LEGACY_MIGRATION_VERSION &&
            state.examples.isEmpty()
        ) {
            return migrateInnerWorld(state)
        }
        if (state.schemaVersion == HER_INNER_WORLD_MIGRATION_SCHEMA_VERSION &&
            state.legacyMigrationVersion >= HER_LEGACY_MIGRATION_VERSION &&
            state.examples.isEmpty()
        ) {
            return migrateInnerMotivation(state)
        }

        val needsMigration = decoded.schemaVersion < HER_SCHEMA_VERSION ||
            state.examples.isNotEmpty() ||
            state.legacyMigrationVersion < HER_LEGACY_MIGRATION_VERSION

        if (!needsMigration) {
            val normalized = runCatching {
                PrologueHerMotivationNormalize.normalize(
                    PrologueHerMemoryV16Migration.normalize(PrologueHerMigration.migrate(state))
                ).markUnavailableCognitionSources()
            }.getOrElse {
                return HerStateReadResult.MigrationFailed(
                    from = decoded.schemaVersion,
                    to = HER_STAGE3A_SCHEMA_VERSION,
                    cause = it
                )
            }
            runCatching { migrationAuditStore.reconcile(normalized).getOrThrow() }.getOrElse {
                return HerStateReadResult.MigrationFailed(
                    from = decoded.schemaVersion,
                    to = HER_STAGE3A_SCHEMA_VERSION,
                    cause = it
                )
            }
            return HerStateReadResult.Success(normalized)
        }

        // Stage 3A: backup must succeed before any full migration is built or written.
        val prepared = backupBlocking("state-migrate")
        if (prepared.isFailure) {
            return HerStateReadResult.MigrationFailed(
                from = decoded.schemaVersion,
                to = HER_STAGE3A_SCHEMA_VERSION,
                cause = prepared.exceptionOrNull() ?: IllegalStateException("backup failed")
            )
        }
        val backupFile = prepared.getOrNull()
        val journal = migrationAuditStore.read().getOrElse {
            return HerStateReadResult.MigrationFailed(
                from = decoded.schemaVersion,
                to = HER_STAGE3A_SCHEMA_VERSION,
                cause = it
            )
        }
        val currentMigration = journal.current
        val migrationId = when (currentMigration?.status) {
            HER_MIGRATION_STATUS_STARTED -> {
                val started = currentMigration ?: error("STARTED migration missing")
                if (state.lastMigrationId == started.id) {
                    return HerStateReadResult.MigrationFailed(
                        from = decoded.schemaVersion,
                        to = HER_STAGE3A_SCHEMA_VERSION,
                        cause = IllegalStateException(
                            "STARTED migration ${started.id} conflicts with committed State marker"
                        )
                    )
                }
                started.id
            }
            HER_MIGRATION_STATUS_FAILED -> (currentMigration ?: error("FAILED migration missing")).id
            HER_MIGRATION_STATUS_STATE_COMMITTED,
            HER_MIGRATION_STATUS_AUDIT_PENDING,
            HER_MIGRATION_STATUS_COMPLETED -> {
                val current = currentMigration ?: error("current migration missing")
                return HerStateReadResult.MigrationFailed(
                    from = decoded.schemaVersion,
                    to = HER_STAGE3A_SCHEMA_VERSION,
                    cause = IllegalStateException(
                        "current migration ${current.id} is ${current.status}; refusing overwrite"
                    )
                )
            }
            else -> newHerId("mig")
        }
        val excluded = journal.exclusions.filter { it.migrationId == migrationId }
        val startedExclusions = ArrayList<String>()
        for (exclusion in excluded) {
            val currentExclusion = exclusionAuditStore.read(exclusion.exclusionId).getOrElse {
                return HerStateReadResult.MigrationFailed(
                    from = decoded.schemaVersion,
                    to = HER_STAGE3A_SCHEMA_VERSION,
                    cause = it
                )
            }
            when (currentExclusion.audit.status) {
                HER_MIGRATION_EXCLUSION_PREPARED -> {
                    exclusionAuditStore.begin(exclusion.exclusionId).getOrElse {
                        return HerStateReadResult.MigrationFailed(
                            from = decoded.schemaVersion,
                            to = HER_STAGE3A_SCHEMA_VERSION,
                            cause = it
                        )
                    }
                }
                HER_MIGRATION_EXCLUSION_FAILED -> {
                    return HerStateReadResult.MigrationFailed(
                        from = decoded.schemaVersion,
                        to = HER_STAGE3A_SCHEMA_VERSION,
                        cause = IllegalStateException(
                            "exclusion ${exclusion.exclusionId} is FAILED and requires explicit owner retry"
                        )
                    )
                }
                HER_MIGRATION_EXCLUSION_EXECUTING -> Unit
                else -> {
                    return HerStateReadResult.MigrationFailed(
                        from = decoded.schemaVersion,
                        to = HER_STAGE3A_SCHEMA_VERSION,
                        cause = IllegalStateException(
                            "exclusion ${exclusion.exclusionId} is not executable in status ${currentExclusion.audit.status}"
                        )
                    )
                }
            }
            startedExclusions += exclusion.exclusionId
        }
        fun failExclusions(message: String) {
            startedExclusions.forEach { id ->
                runCatching { exclusionAuditStore.fail(id, HER_EXCLUSION_TARGET_NOT_APPLIED, message) }
            }
        }
        fun markExclusionsUnknown(message: String) {
            startedExclusions.forEach { id ->
                runCatching { exclusionAuditStore.markUnknown(id, message) }
            }
        }
        val startedAt = System.currentTimeMillis()
        val startedAudit = if (currentMigration != null &&
            currentMigration.status == HER_MIGRATION_STATUS_STARTED
        ) {
            currentMigration
        } else {
            runCatching {
                migrationAuditStore.begin(
                    migrationId = migrationId,
                    fromSchema = decoded.schemaVersion,
                    toSchema = HER_STAGE3A_SCHEMA_VERSION,
                    backupRef = backupFile?.name,
                    startedAt = startedAt
                ).getOrThrow()
            }.getOrElse {
                return HerStateReadResult.MigrationFailed(
                    from = decoded.schemaVersion,
                    to = HER_STAGE3A_SCHEMA_VERSION,
                    cause = it
                )
            }
        }
        val migrated = runCatching {
            PrologueHerMigration.migrate(
                state = state,
                migrationId = migrationId,
                backupRef = backupFile?.name,
                startedAt = startedAt,
                exclusions = excluded
            )
        }.getOrElse {
            failExclusions(it.message ?: "migration build failed")
            migrationAuditStore.fail(startedAudit, it.message ?: "migration build failed")
            return HerStateReadResult.MigrationFailed(
                from = decoded.schemaVersion,
                to = HER_STAGE3A_SCHEMA_VERSION,
                cause = it
            )
        }
        val preparedState = runCatching { prepareStateWrite(migrated) }
        if (preparedState.isFailure) {
            failExclusions(preparedState.exceptionOrNull()?.message ?: "prepared write failed")
            migrationAuditStore.fail(startedAudit, preparedState.exceptionOrNull()?.message ?: "prepared write failed")
            return HerStateReadResult.MigrationFailed(
                from = decoded.schemaVersion,
                to = HER_STAGE3A_SCHEMA_VERSION,
                cause = preparedState.exceptionOrNull() ?: IllegalStateException("prepared write failed")
            )
        }
        val preflight = runCatching { preflightCapacity(preparedState.getOrThrow(), backupFile) }
        if (preflight.isFailure) {
            failExclusions(preflight.exceptionOrNull()?.message ?: "capacity preflight failed")
            migrationAuditStore.fail(startedAudit, preflight.exceptionOrNull()?.message ?: "capacity preflight failed")
            return HerStateReadResult.MigrationFailed(
                from = decoded.schemaVersion,
                to = HER_STAGE3A_SCHEMA_VERSION,
                cause = preflight.exceptionOrNull() ?: IllegalStateException("capacity preflight failed")
            )
        }
        val saved = runCatching { savePreparedBlocking(preparedState.getOrThrow()) }
        if (saved.isFailure) {
            markExclusionsUnknown(saved.exceptionOrNull()?.message ?: "migration write failed")
            migrationAuditStore.fail(startedAudit, saved.exceptionOrNull()?.message ?: "migration write failed")
            return HerStateReadResult.MigrationFailed(
                from = decoded.schemaVersion,
                to = HER_STAGE3A_SCHEMA_VERSION,
                cause = saved.exceptionOrNull() ?: IllegalStateException("migration write failed")
            )
        }
        // Readback is part of the migration outcome; never report success only because write returned.
        val readback = runCatching {
            loadBlockingForVerification()
        }.getOrElse { error ->
            val restored = if (backupFile != null) {
                runCatching { restoreBlocking(backupFile) }.isSuccess
            } else false
            markExclusionsUnknown("migration readback failed restored=$restored")
            return HerStateReadResult.MigrationFailed(
                from = decoded.schemaVersion,
                to = HER_STAGE3A_SCHEMA_VERSION,
                cause = IllegalStateException("migration readback failed restored=$restored", error)
            )
        }
        if (readback.schemaVersion != HER_STAGE3A_SCHEMA_VERSION ||
            readback.legacyMigrationVersion < HER_LEGACY_MIGRATION_VERSION ||
            readback.lastMigrationId != migrationId
        ) {
            val restored = if (backupFile != null) runCatching { restoreBlocking(backupFile) }.isSuccess else false
            markExclusionsUnknown("migration readback mismatch restored=$restored")
            migrationAuditStore.fail(startedAudit, "migration readback mismatch restored=$restored")
            return HerStateReadResult.MigrationFailed(
                from = decoded.schemaVersion,
                to = HER_STAGE3A_SCHEMA_VERSION,
                cause = IllegalStateException("migration readback mismatch restored=$restored")
            )
        }
        val targetFailures = excluded.map { exclusion ->
            val exportBytes = exclusionAuditStore.readExport(exclusion.exclusionId).getOrNull()
            exclusion to verifyExclusionTargetSet(readback, exclusion, state, exportBytes)
        }.filterNot { it.second == HER_EXCLUSION_TARGET_FULLY_APPLIED }
        if (targetFailures.isNotEmpty()) {
            markExclusionsUnknown("exclusion target verification failed")
            migrationAuditStore.fail(startedAudit, "exclusion target verification failed")
            return HerStateReadResult.MigrationFailed(
                from = decoded.schemaVersion,
                to = HER_STAGE3A_SCHEMA_VERSION,
                cause = IllegalStateException("exclusion target verification failed: ${targetFailures.size}")
            )
        }
        for (exclusion in excluded) {
            exclusionAuditStore.complete(
                exclusion.exclusionId,
                HER_EXCLUSION_TARGET_FULLY_APPLIED,
                "State readback and complete target set verified"
            ).getOrElse {
                return HerStateReadResult.MigrationFailed(
                    from = decoded.schemaVersion,
                    to = HER_STAGE3A_SCHEMA_VERSION,
                    cause = it
                )
            }
        }
        val audit = migrated.migrationAudits.lastOrNull { it.id == migrationId }
        if (audit == null) {
            migrationAuditStore.fail(startedAudit, "migration audit missing")
            return HerStateReadResult.MigrationFailed(
                from = decoded.schemaVersion,
                to = HER_STAGE3A_SCHEMA_VERSION,
                cause = IllegalStateException("migration audit missing")
            )
        }
        val auditCommitted = runCatching { migrationAuditStore.markStateCommitted(audit) }
        if (auditCommitted.isFailure) {
            return HerStateReadResult.MigrationFailed(
                from = decoded.schemaVersion,
                to = HER_STAGE3A_SCHEMA_VERSION,
                cause = auditCommitted.exceptionOrNull() ?: IllegalStateException("migration journal failed")
            )
        }
        val auditPending = runCatching { migrationAuditStore.markAuditPending(audit) }
        if (auditPending.isFailure) {
            return HerStateReadResult.MigrationFailed(
                from = decoded.schemaVersion,
                to = HER_STAGE3A_SCHEMA_VERSION,
                cause = auditPending.exceptionOrNull() ?: IllegalStateException("migration audit pending failed")
            )
        }
        val auditCompleted = runCatching { migrationAuditStore.complete(audit) }
        if (auditCompleted.isFailure) {
            return HerStateReadResult.MigrationFailed(
                from = decoded.schemaVersion,
                to = HER_STAGE3A_SCHEMA_VERSION,
                cause = auditCompleted.exceptionOrNull() ?: IllegalStateException("migration completion failed")
            )
        }
        if (readback.schemaVersion == HER_STAGE3A_SCHEMA_VERSION) {
            return migrateStage3B(readback)
        }
        return HerStateReadResult.Success(readback, migrated = true)
    }

    private fun migrateStage3B(state: HerState): HerStateReadResult {
        val prepared = backupBlocking("sample-security-migrate")
        if (prepared.isFailure) {
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_STAGE3B_SCHEMA_VERSION,
                cause = prepared.exceptionOrNull() ?: IllegalStateException("backup failed")
            )
        }
        val backupFile = prepared.getOrNull()
        val journal = migrationAuditStore.read().getOrElse {
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_STAGE3B_SCHEMA_VERSION,
                cause = it
            )
        }
        val current = journal.current
        val resumable = current != null &&
            current.kind == HER_MIGRATION_KIND_SAMPLE_SECURITY &&
            current.status in setOf(HER_MIGRATION_STATUS_STARTED, HER_MIGRATION_STATUS_FAILED)
        if (current != null && current.kind != HER_MIGRATION_KIND_SAMPLE_SECURITY &&
            current.status in setOf(HER_MIGRATION_STATUS_STARTED, HER_MIGRATION_STATUS_FAILED)
        ) {
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_STAGE3B_SCHEMA_VERSION,
                cause = IllegalStateException("Stage 3A current migration is still unfinished")
            )
        }
        if (current?.kind == HER_MIGRATION_KIND_SAMPLE_SECURITY &&
            current.status in setOf(
                HER_MIGRATION_STATUS_STATE_COMMITTED,
                HER_MIGRATION_STATUS_AUDIT_PENDING,
                HER_MIGRATION_STATUS_COMPLETED
            )
        ) {
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_STAGE3B_SCHEMA_VERSION,
                cause = IllegalStateException("Stage 3B current migration is already advanced")
            )
        }
        val migrationId = if (resumable) current!!.id else newHerId("mig")
        if (resumable && current?.status == HER_MIGRATION_STATUS_STARTED &&
            state.lastMigrationId == current.id
        ) {
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_STAGE3B_SCHEMA_VERSION,
                cause = IllegalStateException("STARTED sample-security migration conflicts with State marker")
            )
        }
        val startedAt = System.currentTimeMillis()
        val startedAudit = if (resumable && current?.status == HER_MIGRATION_STATUS_STARTED) {
            current!!
        } else {
            runCatching {
                migrationAuditStore.begin(
                    migrationId = migrationId,
                    fromSchema = state.schemaVersion,
                    toSchema = HER_STAGE3B_SCHEMA_VERSION,
                    backupRef = backupFile?.name,
                    startedAt = startedAt,
                    kind = HER_MIGRATION_KIND_SAMPLE_SECURITY,
                    fromLegacyVersion = state.legacyMigrationVersion,
                    toLegacyVersion = state.legacyMigrationVersion
                ).getOrThrow()
            }.getOrElse {
                return HerStateReadResult.MigrationFailed(
                    from = state.schemaVersion,
                    to = HER_STAGE3B_SCHEMA_VERSION,
                    cause = it
                )
            }
        }
        val migrated = runCatching {
            PrologueHerSampleSecurityMigration.migrate(
                state = state,
                migrationId = migrationId,
                backupRef = backupFile?.name,
                startedAt = startedAt
            )
        }.getOrElse {
            migrationAuditStore.fail(startedAudit, it.message ?: "sample security migration failed")
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_STAGE3B_SCHEMA_VERSION,
                cause = it
            )
        }
        val preparedState = runCatching { prepareStateWrite(migrated) }
        if (preparedState.isFailure) {
            migrationAuditStore.fail(startedAudit, preparedState.exceptionOrNull()?.message ?: "prepare failed")
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_STAGE3B_SCHEMA_VERSION,
                cause = preparedState.exceptionOrNull() ?: IllegalStateException("prepare failed")
            )
        }
        val preflight = runCatching { preflightCapacity(preparedState.getOrThrow(), backupFile) }
        if (preflight.isFailure) {
            migrationAuditStore.fail(startedAudit, preflight.exceptionOrNull()?.message ?: "capacity preflight failed")
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_STAGE3B_SCHEMA_VERSION,
                cause = preflight.exceptionOrNull() ?: IllegalStateException("capacity preflight failed")
            )
        }
        val saved = runCatching { savePreparedBlocking(preparedState.getOrThrow()) }
        if (saved.isFailure) {
            migrationAuditStore.fail(startedAudit, saved.exceptionOrNull()?.message ?: "write failed")
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_STAGE3B_SCHEMA_VERSION,
                cause = saved.exceptionOrNull() ?: IllegalStateException("write failed")
            )
        }
        val readback = runCatching { loadBlockingForVerification() }.getOrElse { error ->
            val restored = if (backupFile != null) {
                runCatching { restoreBlocking(backupFile) }.isSuccess
            } else false
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_STAGE3B_SCHEMA_VERSION,
                cause = IllegalStateException("Stage 3B readback failed restored=$restored", error)
            )
        }
        if (readback.schemaVersion != HER_STAGE3B_SCHEMA_VERSION ||
            readback.lastMigrationId != migrationId
        ) {
            val restored = if (backupFile != null) runCatching { restoreBlocking(backupFile) }.isSuccess else false
            migrationAuditStore.fail(startedAudit, "Stage 3B readback mismatch restored=$restored")
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_STAGE3B_SCHEMA_VERSION,
                cause = IllegalStateException("Stage 3B readback mismatch restored=$restored")
            )
        }
        val audit = migrated.migrationAudits.lastOrNull { it.id == migrationId }
            ?: return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_STAGE3B_SCHEMA_VERSION,
                cause = IllegalStateException("Stage 3B audit missing")
            )
        migrationAuditStore.markStateCommitted(audit).getOrElse {
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_STAGE3B_SCHEMA_VERSION,
                cause = it
            )
        }
        migrationAuditStore.markAuditPending(audit).getOrElse {
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_STAGE3B_SCHEMA_VERSION,
                cause = it
            )
        }
        migrationAuditStore.complete(audit).getOrElse {
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_STAGE3B_SCHEMA_VERSION,
                cause = it
            )
        }
        if (readback.schemaVersion == HER_STAGE3B_SCHEMA_VERSION) {
            return migratePhase4(readback)
        }
        return HerStateReadResult.Success(readback, migrated = true)
    }

    private fun migratePhase4(state: HerState): HerStateReadResult {
        val prepared = backupBlocking("qq-reliability-migrate")
        if (prepared.isFailure) {
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_PHASE4_SCHEMA_VERSION,
                cause = prepared.exceptionOrNull() ?: IllegalStateException("backup failed")
            )
        }
        val backupFile = prepared.getOrNull()
        val journal = migrationAuditStore.read().getOrElse {
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_PHASE4_SCHEMA_VERSION,
                cause = it
            )
        }
        val current = journal.current
        val resumable = current != null &&
            current.kind == HER_MIGRATION_KIND_QQ_RELIABILITY &&
            current.status in setOf(HER_MIGRATION_STATUS_STARTED, HER_MIGRATION_STATUS_FAILED)
        if (current != null && current.kind != HER_MIGRATION_KIND_QQ_RELIABILITY &&
            current.status in setOf(HER_MIGRATION_STATUS_STARTED, HER_MIGRATION_STATUS_FAILED)
        ) {
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_PHASE4_SCHEMA_VERSION,
                cause = IllegalStateException("earlier migration is still unfinished")
            )
        }
        if (current?.kind == HER_MIGRATION_KIND_QQ_RELIABILITY &&
            current.status in setOf(
                HER_MIGRATION_STATUS_STATE_COMMITTED,
                HER_MIGRATION_STATUS_AUDIT_PENDING,
                HER_MIGRATION_STATUS_COMPLETED
            )
        ) {
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_PHASE4_SCHEMA_VERSION,
                cause = IllegalStateException("Phase 4 migration is already advanced")
            )
        }
        val migrationId = if (resumable) current!!.id else newHerId("mig")
        if (resumable && current?.status == HER_MIGRATION_STATUS_STARTED &&
            state.lastMigrationId == current.id
        ) {
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_PHASE4_SCHEMA_VERSION,
                cause = IllegalStateException("STARTED Phase 4 migration conflicts with State marker")
            )
        }
        val startedAt = System.currentTimeMillis()
        val startedAudit = if (resumable && current?.status == HER_MIGRATION_STATUS_STARTED) {
            current!!
        } else {
            runCatching {
                migrationAuditStore.begin(
                    migrationId = migrationId,
                    fromSchema = state.schemaVersion,
                    toSchema = HER_PHASE4_SCHEMA_VERSION,
                    backupRef = backupFile?.name,
                    startedAt = startedAt,
                    kind = HER_MIGRATION_KIND_QQ_RELIABILITY,
                    fromLegacyVersion = state.legacyMigrationVersion,
                    toLegacyVersion = state.legacyMigrationVersion
                ).getOrThrow()
            }.getOrElse {
                return HerStateReadResult.MigrationFailed(
                    from = state.schemaVersion,
                    to = HER_PHASE4_SCHEMA_VERSION,
                    cause = it
                )
            }
        }
        val migrated = runCatching {
            PrologueHerQqReliabilityMigration.migrate(
                state = state,
                migrationId = migrationId,
                backupRef = backupFile?.name,
                startedAt = startedAt
            )
        }.getOrElse {
            migrationAuditStore.fail(startedAudit, it.message ?: "QQ reliability migration failed")
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_PHASE4_SCHEMA_VERSION,
                cause = it
            )
        }
        val preparedState = runCatching { prepareStateWrite(migrated) }
        if (preparedState.isFailure) {
            migrationAuditStore.fail(startedAudit, preparedState.exceptionOrNull()?.message ?: "prepare failed")
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_PHASE4_SCHEMA_VERSION,
                cause = preparedState.exceptionOrNull() ?: IllegalStateException("prepare failed")
            )
        }
        val preflight = runCatching { preflightCapacity(preparedState.getOrThrow(), backupFile) }
        if (preflight.isFailure) {
            migrationAuditStore.fail(startedAudit, preflight.exceptionOrNull()?.message ?: "capacity preflight failed")
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_PHASE4_SCHEMA_VERSION,
                cause = preflight.exceptionOrNull() ?: IllegalStateException("capacity preflight failed")
            )
        }
        val saved = runCatching { savePreparedBlocking(preparedState.getOrThrow()) }
        if (saved.isFailure) {
            migrationAuditStore.fail(startedAudit, saved.exceptionOrNull()?.message ?: "write failed")
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_PHASE4_SCHEMA_VERSION,
                cause = saved.exceptionOrNull() ?: IllegalStateException("write failed")
            )
        }
        val readback = runCatching { loadBlockingForVerification() }.getOrElse { error ->
            val restored = if (backupFile != null) runCatching { restoreBlocking(backupFile) }.isSuccess else false
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_PHASE4_SCHEMA_VERSION,
                cause = IllegalStateException("Phase 4 readback failed restored=$restored", error)
            )
        }
        if (readback.schemaVersion != HER_PHASE4_SCHEMA_VERSION ||
            readback.lastMigrationId != migrationId
        ) {
            val restored = if (backupFile != null) runCatching { restoreBlocking(backupFile) }.isSuccess else false
            migrationAuditStore.fail(startedAudit, "Phase 4 readback mismatch restored=$restored")
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_PHASE4_SCHEMA_VERSION,
                cause = IllegalStateException("Phase 4 readback mismatch restored=$restored")
            )
        }
        val audit = migrated.migrationAudits.lastOrNull { it.id == migrationId }
            ?: return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_PHASE4_SCHEMA_VERSION,
                cause = IllegalStateException("Phase 4 audit missing")
            )
        migrationAuditStore.markStateCommitted(audit).getOrElse {
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_PHASE4_SCHEMA_VERSION,
                cause = it
            )
        }
        migrationAuditStore.markAuditPending(audit).getOrElse {
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_PHASE4_SCHEMA_VERSION,
                cause = it
            )
        }
        migrationAuditStore.complete(audit).getOrElse {
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_PHASE4_SCHEMA_VERSION,
                cause = it
            )
        }
        if (readback.schemaVersion == HER_PHASE4_SCHEMA_VERSION) {
            return migratePhase5(readback)
        }
        return HerStateReadResult.Success(readback, migrated = true)
    }

    private fun migratePhase5(state: HerState): HerStateReadResult {
        val prepared = backupBlocking("memory-cognition-migrate")
        if (prepared.isFailure) {
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_PHASE5_SCHEMA_VERSION,
                cause = prepared.exceptionOrNull() ?: IllegalStateException("backup failed")
            )
        }
        val backupFile = prepared.getOrNull()
        val journal = migrationAuditStore.read().getOrElse {
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_PHASE5_SCHEMA_VERSION,
                cause = it
            )
        }
        val current = journal.current
        val resumable = current != null &&
            current.kind == HER_MIGRATION_KIND_MEMORY_COGNITION &&
            current.status in setOf(HER_MIGRATION_STATUS_STARTED, HER_MIGRATION_STATUS_FAILED)
        if (current != null && current.kind != HER_MIGRATION_KIND_MEMORY_COGNITION &&
            current.status in setOf(HER_MIGRATION_STATUS_STARTED, HER_MIGRATION_STATUS_FAILED)
        ) {
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_PHASE5_SCHEMA_VERSION,
                cause = IllegalStateException("earlier migration is still unfinished")
            )
        }
        if (current?.kind == HER_MIGRATION_KIND_MEMORY_COGNITION &&
            current.status in setOf(
                HER_MIGRATION_STATUS_STATE_COMMITTED,
                HER_MIGRATION_STATUS_AUDIT_PENDING,
                HER_MIGRATION_STATUS_COMPLETED
            )
        ) {
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_PHASE5_SCHEMA_VERSION,
                cause = IllegalStateException("Phase 5 migration is already advanced")
            )
        }
        val migrationId = if (resumable) current!!.id else newHerId("mig")
        if (resumable && current?.status == HER_MIGRATION_STATUS_STARTED &&
            state.lastMigrationId == current.id
        ) {
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_PHASE5_SCHEMA_VERSION,
                cause = IllegalStateException("STARTED Phase 5 migration conflicts with State marker")
            )
        }
        val startedAt = System.currentTimeMillis()
        val startedAudit = if (resumable && current?.status == HER_MIGRATION_STATUS_STARTED) {
            current!!
        } else {
            runCatching {
                migrationAuditStore.begin(
                    migrationId = migrationId,
                    fromSchema = state.schemaVersion,
                    toSchema = HER_PHASE5_SCHEMA_VERSION,
                    backupRef = backupFile?.name,
                    startedAt = startedAt,
                    kind = HER_MIGRATION_KIND_MEMORY_COGNITION,
                    fromLegacyVersion = state.legacyMigrationVersion,
                    toLegacyVersion = state.legacyMigrationVersion
                ).getOrThrow()
            }.getOrElse {
                return HerStateReadResult.MigrationFailed(
                    from = state.schemaVersion,
                    to = HER_PHASE5_SCHEMA_VERSION,
                    cause = it
                )
            }
        }
        val migrated = runCatching {
            PrologueHerMemoryCognitionMigration.migrate(
                state = state,
                migrationId = migrationId,
                backupRef = backupFile?.name,
                startedAt = startedAt
            )
        }.getOrElse {
            migrationAuditStore.fail(startedAudit, it.message ?: "memory cognition migration failed")
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_PHASE5_SCHEMA_VERSION,
                cause = it
            )
        }
        val preparedState = runCatching { prepareStateWrite(migrated) }
        if (preparedState.isFailure) {
            migrationAuditStore.fail(startedAudit, preparedState.exceptionOrNull()?.message ?: "prepare failed")
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_PHASE5_SCHEMA_VERSION,
                cause = preparedState.exceptionOrNull() ?: IllegalStateException("prepare failed")
            )
        }
        val preflight = runCatching { preflightCapacity(preparedState.getOrThrow(), backupFile) }
        if (preflight.isFailure) {
            migrationAuditStore.fail(startedAudit, preflight.exceptionOrNull()?.message ?: "capacity preflight failed")
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_PHASE5_SCHEMA_VERSION,
                cause = preflight.exceptionOrNull() ?: IllegalStateException("capacity preflight failed")
            )
        }
        val saved = runCatching { savePreparedBlocking(preparedState.getOrThrow()) }
        if (saved.isFailure) {
            migrationAuditStore.fail(startedAudit, saved.exceptionOrNull()?.message ?: "write failed")
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_PHASE5_SCHEMA_VERSION,
                cause = saved.exceptionOrNull() ?: IllegalStateException("write failed")
            )
        }
        val readback = runCatching { loadBlockingForVerification() }.getOrElse { error ->
            val restored = if (backupFile != null) runCatching { restoreBlocking(backupFile) }.isSuccess else false
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_PHASE5_SCHEMA_VERSION,
                cause = IllegalStateException("Phase 5 readback failed restored=$restored", error)
            )
        }
        if (readback.schemaVersion != HER_PHASE5_SCHEMA_VERSION ||
            readback.lastMigrationId != migrationId
        ) {
            val restored = if (backupFile != null) runCatching { restoreBlocking(backupFile) }.isSuccess else false
            migrationAuditStore.fail(startedAudit, "Phase 5 readback mismatch restored=$restored")
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_PHASE5_SCHEMA_VERSION,
                cause = IllegalStateException("Phase 5 readback mismatch restored=$restored")
            )
        }
        val audit = migrated.migrationAudits.lastOrNull { it.id == migrationId }
            ?: return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_PHASE5_SCHEMA_VERSION,
                cause = IllegalStateException("Phase 5 audit missing")
            )
        migrationAuditStore.markStateCommitted(audit).getOrElse {
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_PHASE5_SCHEMA_VERSION,
                cause = it
            )
        }
        migrationAuditStore.markAuditPending(audit).getOrElse {
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_PHASE5_SCHEMA_VERSION,
                cause = it
            )
        }
        migrationAuditStore.complete(audit).getOrElse {
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_PHASE5_SCHEMA_VERSION,
                cause = it
            )
        }
        return migratePhase6(readback)
    }

    private fun migratePhase6(state: HerState): HerStateReadResult {
        val prepared = backupBlocking("memory-governance-migrate")
        if (prepared.isFailure) {
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_PHASE6_SCHEMA_VERSION,
                cause = prepared.exceptionOrNull() ?: IllegalStateException("backup failed")
            )
        }
        val backupFile = prepared.getOrNull()
        val journal = migrationAuditStore.read().getOrElse {
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_PHASE6_SCHEMA_VERSION,
                cause = it
            )
        }
        val current = journal.current
        val resumable = current != null &&
            current.kind == HER_MIGRATION_KIND_MEMORY_GOVERNANCE &&
            current.status in setOf(HER_MIGRATION_STATUS_STARTED, HER_MIGRATION_STATUS_FAILED)
        if (current != null && current.kind != HER_MIGRATION_KIND_MEMORY_GOVERNANCE &&
            current.status in setOf(HER_MIGRATION_STATUS_STARTED, HER_MIGRATION_STATUS_FAILED)
        ) {
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_PHASE6_SCHEMA_VERSION,
                cause = IllegalStateException("earlier migration is still unfinished")
            )
        }
        if (current?.kind == HER_MIGRATION_KIND_MEMORY_GOVERNANCE &&
            current.status in setOf(
                HER_MIGRATION_STATUS_STATE_COMMITTED,
                HER_MIGRATION_STATUS_AUDIT_PENDING,
                HER_MIGRATION_STATUS_COMPLETED
            )
        ) {
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_PHASE6_SCHEMA_VERSION,
                cause = IllegalStateException("Phase 6 migration is already advanced")
            )
        }
        val migrationId = if (resumable) current!!.id else newHerId("mig")
        if (resumable && current?.status == HER_MIGRATION_STATUS_STARTED &&
            state.lastMigrationId == current.id
        ) {
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_PHASE6_SCHEMA_VERSION,
                cause = IllegalStateException("STARTED Phase 6 migration conflicts with State marker")
            )
        }
        val startedAt = System.currentTimeMillis()
        val startedAudit = if (resumable && current?.status == HER_MIGRATION_STATUS_STARTED) {
            current!!
        } else {
            runCatching {
                migrationAuditStore.begin(
                    migrationId = migrationId,
                    fromSchema = state.schemaVersion,
                    toSchema = HER_PHASE6_SCHEMA_VERSION,
                    backupRef = backupFile?.name,
                    startedAt = startedAt,
                    kind = HER_MIGRATION_KIND_MEMORY_GOVERNANCE,
                    fromLegacyVersion = state.legacyMigrationVersion,
                    toLegacyVersion = state.legacyMigrationVersion
                ).getOrThrow()
            }.getOrElse {
                return HerStateReadResult.MigrationFailed(
                    from = state.schemaVersion,
                    to = HER_PHASE6_SCHEMA_VERSION,
                    cause = it
                )
            }
        }
        val migrated = runCatching {
            PrologueHerMemoryV16Migration.migrate(
                state = state,
                migrationId = migrationId,
                backupRef = backupFile?.name,
                startedAt = startedAt
            )
        }.getOrElse {
            migrationAuditStore.fail(startedAudit, it.message ?: "cognition migration failed")
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_PHASE6_SCHEMA_VERSION,
                cause = it
            )
        }
        val preparedState = runCatching { prepareStateWrite(migrated) }
        if (preparedState.isFailure) {
            migrationAuditStore.fail(startedAudit, preparedState.exceptionOrNull()?.message ?: "prepare failed")
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_PHASE6_SCHEMA_VERSION,
                cause = preparedState.exceptionOrNull() ?: IllegalStateException("prepare failed")
            )
        }
        val preflight = runCatching { preflightCapacity(preparedState.getOrThrow(), backupFile) }
        if (preflight.isFailure) {
            migrationAuditStore.fail(startedAudit, preflight.exceptionOrNull()?.message ?: "capacity preflight failed")
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_PHASE6_SCHEMA_VERSION,
                cause = preflight.exceptionOrNull() ?: IllegalStateException("capacity preflight failed")
            )
        }
        val saved = runCatching { savePreparedBlocking(preparedState.getOrThrow()) }
        if (saved.isFailure) {
            migrationAuditStore.fail(startedAudit, saved.exceptionOrNull()?.message ?: "write failed")
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_PHASE6_SCHEMA_VERSION,
                cause = saved.exceptionOrNull() ?: IllegalStateException("write failed")
            )
        }
        val readback = runCatching { loadBlockingForVerification() }.getOrElse { error ->
            val restored = if (backupFile != null) runCatching { restoreBlocking(backupFile) }.isSuccess else false
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_PHASE6_SCHEMA_VERSION,
                cause = IllegalStateException("Phase 6 readback failed restored=$restored", error)
            )
        }
        if (readback.schemaVersion != HER_PHASE6_SCHEMA_VERSION ||
            readback.lastMigrationId != migrationId
        ) {
            val restored = if (backupFile != null) runCatching { restoreBlocking(backupFile) }.isSuccess else false
            migrationAuditStore.fail(startedAudit, "Phase 6 readback mismatch restored=$restored")
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_PHASE6_SCHEMA_VERSION,
                cause = IllegalStateException("Phase 6 readback mismatch restored=$restored")
            )
        }
        val audit = migrated.migrationAudits.lastOrNull { it.id == migrationId }
            ?: return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_PHASE6_SCHEMA_VERSION,
                cause = IllegalStateException("Phase 6 audit missing")
            )
        migrationAuditStore.markStateCommitted(audit).getOrElse {
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_PHASE6_SCHEMA_VERSION,
                cause = it
            )
        }
        migrationAuditStore.markAuditPending(audit).getOrElse {
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_PHASE6_SCHEMA_VERSION,
                cause = it
            )
        }
        migrationAuditStore.complete(audit).getOrElse {
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_PHASE6_SCHEMA_VERSION,
                cause = it
            )
        }
        return if (readback.schemaVersion == HER_PHASE6_SCHEMA_VERSION &&
            HER_SCHEMA_VERSION >= HER_COGNITION_MIGRATION_SCHEMA_VERSION
        ) {
            migrateCognition(readback)
        } else {
            HerStateReadResult.Success(readback, migrated = true)
        }
    }

    private fun migrateCognition(state: HerState): HerStateReadResult {
        val prepared = backupBlocking("cognition-migrate")
        if (prepared.isFailure) {
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_COGNITION_MIGRATION_SCHEMA_VERSION,
                cause = prepared.exceptionOrNull() ?: IllegalStateException("backup failed")
            )
        }
        val backupFile = prepared.getOrNull()
        val journal = migrationAuditStore.read().getOrElse {
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_COGNITION_MIGRATION_SCHEMA_VERSION,
                cause = it
            )
        }
        val current = journal.current
        val resumable = current != null &&
            current.kind == HER_MIGRATION_KIND_COGNITION &&
            current.status in setOf(HER_MIGRATION_STATUS_STARTED, HER_MIGRATION_STATUS_FAILED)
        if (current != null && current.kind != HER_MIGRATION_KIND_COGNITION &&
            current.status in setOf(HER_MIGRATION_STATUS_STARTED, HER_MIGRATION_STATUS_FAILED)
        ) {
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_COGNITION_MIGRATION_SCHEMA_VERSION,
                cause = IllegalStateException("earlier migration is still unfinished")
            )
        }
        if (current?.kind == HER_MIGRATION_KIND_COGNITION &&
            current.status in setOf(
                HER_MIGRATION_STATUS_STATE_COMMITTED,
                HER_MIGRATION_STATUS_AUDIT_PENDING,
                HER_MIGRATION_STATUS_COMPLETED
            )
        ) {
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_COGNITION_MIGRATION_SCHEMA_VERSION,
                cause = IllegalStateException("Cognition migration is already advanced")
            )
        }
        val migrationId = if (resumable) current!!.id else newHerId("mig")
        if (resumable && current?.status == HER_MIGRATION_STATUS_STARTED &&
            state.lastMigrationId == current.id
        ) {
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_COGNITION_MIGRATION_SCHEMA_VERSION,
                cause = IllegalStateException("STARTED Cognition migration conflicts with State marker")
            )
        }
        val startedAt = System.currentTimeMillis()
        val startedAudit = if (resumable && current?.status == HER_MIGRATION_STATUS_STARTED) {
            current!!
        } else {
            runCatching {
                migrationAuditStore.begin(
                    migrationId = migrationId,
                    fromSchema = state.schemaVersion,
                    toSchema = HER_COGNITION_MIGRATION_SCHEMA_VERSION,
                    backupRef = backupFile?.name,
                    startedAt = startedAt,
                    kind = HER_MIGRATION_KIND_COGNITION,
                    fromLegacyVersion = state.legacyMigrationVersion,
                    toLegacyVersion = state.legacyMigrationVersion
                ).getOrThrow()
            }.getOrElse {
                return HerStateReadResult.MigrationFailed(
                    from = state.schemaVersion,
                    to = HER_COGNITION_MIGRATION_SCHEMA_VERSION,
                    cause = it
                )
            }
        }
        val migrated = runCatching {
            PrologueHerCognitionMigration.migrate(
                state = state,
                migrationId = migrationId,
                backupRef = backupFile?.name,
                startedAt = startedAt
            )
        }.getOrElse {
            migrationAuditStore.fail(startedAudit, it.message ?: "memory governance migration failed")
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_COGNITION_MIGRATION_SCHEMA_VERSION,
                cause = it
            )
        }
        val preparedState = runCatching { prepareStateWrite(migrated) }
        if (preparedState.isFailure) {
            migrationAuditStore.fail(startedAudit, preparedState.exceptionOrNull()?.message ?: "prepare failed")
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_COGNITION_MIGRATION_SCHEMA_VERSION,
                cause = preparedState.exceptionOrNull() ?: IllegalStateException("prepare failed")
            )
        }
        val preflight = runCatching { preflightCapacity(preparedState.getOrThrow(), backupFile) }
        if (preflight.isFailure) {
            migrationAuditStore.fail(startedAudit, preflight.exceptionOrNull()?.message ?: "capacity preflight failed")
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_COGNITION_MIGRATION_SCHEMA_VERSION,
                cause = preflight.exceptionOrNull() ?: IllegalStateException("capacity preflight failed")
            )
        }
        val saved = runCatching { savePreparedBlocking(preparedState.getOrThrow()) }
        if (saved.isFailure) {
            migrationAuditStore.fail(startedAudit, saved.exceptionOrNull()?.message ?: "write failed")
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_COGNITION_MIGRATION_SCHEMA_VERSION,
                cause = saved.exceptionOrNull() ?: IllegalStateException("write failed")
            )
        }
        val readback = runCatching { loadBlockingForVerification() }.getOrElse { error ->
            val restored = if (backupFile != null) runCatching { restoreBlocking(backupFile) }.isSuccess else false
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_COGNITION_MIGRATION_SCHEMA_VERSION,
                cause = IllegalStateException("Cognition readback failed restored=$restored", error)
            )
        }
        if (readback.schemaVersion != HER_COGNITION_MIGRATION_SCHEMA_VERSION ||
            readback.lastMigrationId != migrationId
        ) {
            val restored = if (backupFile != null) runCatching { restoreBlocking(backupFile) }.isSuccess else false
            migrationAuditStore.fail(startedAudit, "Cognition readback mismatch restored=$restored")
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_COGNITION_MIGRATION_SCHEMA_VERSION,
                cause = IllegalStateException("Cognition readback mismatch restored=$restored")
            )
        }
        val audit = migrated.migrationAudits.lastOrNull { it.id == migrationId }
            ?: return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_COGNITION_MIGRATION_SCHEMA_VERSION,
                cause = IllegalStateException("Cognition audit missing")
            )
        migrationAuditStore.markStateCommitted(audit).getOrElse {
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_COGNITION_MIGRATION_SCHEMA_VERSION,
                cause = it
            )
        }
        migrationAuditStore.markAuditPending(audit).getOrElse {
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_COGNITION_MIGRATION_SCHEMA_VERSION,
                cause = it
            )
        }
        migrationAuditStore.complete(audit).getOrElse {
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_COGNITION_MIGRATION_SCHEMA_VERSION,
                cause = it
            )
        }
        return if (readback.schemaVersion == HER_COGNITION_MIGRATION_SCHEMA_VERSION &&
            HER_SCHEMA_VERSION >= HER_COGNITION_PROVENANCE_SCHEMA_VERSION
        ) {
            migratePrecisionErasure(readback)
        } else {
            HerStateReadResult.Success(readback, migrated = true)
        }
    }

    private fun migratePrecisionErasure(state: HerState): HerStateReadResult {
        val prepared = backupBlocking("cognition-provenance-migrate")
        if (prepared.isFailure) {
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_COGNITION_PROVENANCE_SCHEMA_VERSION,
                cause = prepared.exceptionOrNull() ?: IllegalStateException("backup failed")
            )
        }
        val backupFile = prepared.getOrNull()
        val journal = migrationAuditStore.read().getOrElse {
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_COGNITION_PROVENANCE_SCHEMA_VERSION,
                cause = it
            )
        }
        val current = journal.current
        val resumable = current != null &&
            current.kind == HER_MIGRATION_KIND_COGNITION_PROVENANCE &&
            current.status in setOf(HER_MIGRATION_STATUS_STARTED, HER_MIGRATION_STATUS_FAILED)
        if (current != null && current.kind != HER_MIGRATION_KIND_COGNITION_PROVENANCE &&
            current.status in setOf(HER_MIGRATION_STATUS_STARTED, HER_MIGRATION_STATUS_FAILED)
        ) {
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_COGNITION_PROVENANCE_SCHEMA_VERSION,
                cause = IllegalStateException("earlier migration is still unfinished")
            )
        }
        if (current?.kind == HER_MIGRATION_KIND_COGNITION_PROVENANCE &&
            current.status in setOf(
                HER_MIGRATION_STATUS_STATE_COMMITTED,
                HER_MIGRATION_STATUS_AUDIT_PENDING,
                HER_MIGRATION_STATUS_COMPLETED
            )
        ) {
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_COGNITION_PROVENANCE_SCHEMA_VERSION,
                cause = IllegalStateException("Cognition provenance migration is already advanced")
            )
        }
        val migrationId = if (resumable) current!!.id else newHerId("mig")
        if (resumable && current?.status == HER_MIGRATION_STATUS_STARTED &&
            state.lastMigrationId == current.id
        ) {
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_COGNITION_PROVENANCE_SCHEMA_VERSION,
                cause = IllegalStateException("STARTED Cognition provenance migration conflicts with State marker")
            )
        }
        val startedAt = System.currentTimeMillis()
        val startedAudit = if (resumable && current?.status == HER_MIGRATION_STATUS_STARTED) {
            current!!
        } else {
            runCatching {
                migrationAuditStore.begin(
                    migrationId = migrationId,
                    fromSchema = state.schemaVersion,
                    toSchema = HER_COGNITION_PROVENANCE_SCHEMA_VERSION,
                    backupRef = backupFile?.name,
                    startedAt = startedAt,
                    kind = HER_MIGRATION_KIND_COGNITION_PROVENANCE,
                    fromLegacyVersion = state.legacyMigrationVersion,
                    toLegacyVersion = state.legacyMigrationVersion
                ).getOrThrow()
            }.getOrElse {
                return HerStateReadResult.MigrationFailed(
                    from = state.schemaVersion,
                    to = HER_COGNITION_PROVENANCE_SCHEMA_VERSION,
                    cause = it
                )
            }
        }
        val migrated = runCatching {
            PrologueHerPrecisionErasureMigration.migrate(
                state = state,
                migrationId = migrationId,
                backupRef = backupFile?.name,
                startedAt = startedAt
            )
        }.getOrElse {
            migrationAuditStore.fail(startedAudit, it.message ?: "memory governance migration failed")
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_COGNITION_PROVENANCE_SCHEMA_VERSION,
                cause = it
            )
        }
        val preparedState = runCatching { prepareStateWrite(migrated) }
        if (preparedState.isFailure) {
            migrationAuditStore.fail(startedAudit, preparedState.exceptionOrNull()?.message ?: "prepare failed")
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_COGNITION_PROVENANCE_SCHEMA_VERSION,
                cause = preparedState.exceptionOrNull() ?: IllegalStateException("prepare failed")
            )
        }
        val preflight = runCatching { preflightCapacity(preparedState.getOrThrow(), backupFile) }
        if (preflight.isFailure) {
            migrationAuditStore.fail(startedAudit, preflight.exceptionOrNull()?.message ?: "capacity preflight failed")
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_COGNITION_PROVENANCE_SCHEMA_VERSION,
                cause = preflight.exceptionOrNull() ?: IllegalStateException("capacity preflight failed")
            )
        }
        val saved = runCatching { savePreparedBlocking(preparedState.getOrThrow()) }
        if (saved.isFailure) {
            migrationAuditStore.fail(startedAudit, saved.exceptionOrNull()?.message ?: "write failed")
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_COGNITION_PROVENANCE_SCHEMA_VERSION,
                cause = saved.exceptionOrNull() ?: IllegalStateException("write failed")
            )
        }
        val readback = runCatching { loadBlockingForVerification() }.getOrElse { error ->
            val restored = if (backupFile != null) runCatching { restoreBlocking(backupFile) }.isSuccess else false
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_COGNITION_PROVENANCE_SCHEMA_VERSION,
                cause = IllegalStateException("Cognition provenance readback failed restored=$restored", error)
            )
        }
        if (readback.schemaVersion != HER_COGNITION_PROVENANCE_SCHEMA_VERSION ||
            readback.lastMigrationId != migrationId
        ) {
            val restored = if (backupFile != null) runCatching { restoreBlocking(backupFile) }.isSuccess else false
            migrationAuditStore.fail(startedAudit, "Cognition provenance readback mismatch restored=$restored")
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_COGNITION_PROVENANCE_SCHEMA_VERSION,
                cause = IllegalStateException("Cognition provenance readback mismatch restored=$restored")
            )
        }
        val audit = migrated.migrationAudits.lastOrNull { it.id == migrationId }
            ?: return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_COGNITION_PROVENANCE_SCHEMA_VERSION,
                cause = IllegalStateException("Cognition provenance audit missing")
            )
        migrationAuditStore.markStateCommitted(audit).getOrElse {
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_COGNITION_PROVENANCE_SCHEMA_VERSION,
                cause = it
            )
        }
        migrationAuditStore.markAuditPending(audit).getOrElse {
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_COGNITION_PROVENANCE_SCHEMA_VERSION,
                cause = it
            )
        }
        migrationAuditStore.complete(audit).getOrElse {
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_COGNITION_PROVENANCE_SCHEMA_VERSION,
                cause = it
            )
        }
        return if (readback.schemaVersion == HER_COGNITION_PROVENANCE_SCHEMA_VERSION &&
            HER_SCHEMA_VERSION >= HER_INNER_WORLD_MIGRATION_SCHEMA_VERSION
        ) {
            migrateInnerWorld(readback)
        } else {
            HerStateReadResult.Success(readback, migrated = true)
        }
    }

    private fun migrateInnerWorld(state: HerState): HerStateReadResult {
        val prepared = backupBlocking("inner-world-migrate")
        if (prepared.isFailure) {
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_INNER_WORLD_MIGRATION_SCHEMA_VERSION,
                cause = prepared.exceptionOrNull() ?: IllegalStateException("backup failed")
            )
        }
        val backupFile = prepared.getOrNull()
        val journal = migrationAuditStore.read().getOrElse {
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_INNER_WORLD_MIGRATION_SCHEMA_VERSION,
                cause = it
            )
        }
        val current = journal.current
        val resumable = current != null &&
            current.kind == HER_MIGRATION_KIND_INNER_WORLD &&
            current.status in setOf(HER_MIGRATION_STATUS_STARTED, HER_MIGRATION_STATUS_FAILED)
        if (current != null && current.kind != HER_MIGRATION_KIND_INNER_WORLD &&
            current.status in setOf(HER_MIGRATION_STATUS_STARTED, HER_MIGRATION_STATUS_FAILED)
        ) {
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_INNER_WORLD_MIGRATION_SCHEMA_VERSION,
                cause = IllegalStateException("earlier migration is still unfinished")
            )
        }
        if (current?.kind == HER_MIGRATION_KIND_INNER_WORLD &&
            current.status in setOf(
                HER_MIGRATION_STATUS_STATE_COMMITTED,
                HER_MIGRATION_STATUS_AUDIT_PENDING,
                HER_MIGRATION_STATUS_COMPLETED
            )
        ) {
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_INNER_WORLD_MIGRATION_SCHEMA_VERSION,
                cause = IllegalStateException("Inner world migration is already advanced")
            )
        }
        val migrationId = if (resumable) current!!.id else newHerId("mig")
        if (resumable && current?.status == HER_MIGRATION_STATUS_STARTED &&
            state.lastMigrationId == current.id
        ) {
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_INNER_WORLD_MIGRATION_SCHEMA_VERSION,
                cause = IllegalStateException("STARTED Inner world migration conflicts with State marker")
            )
        }
        val startedAt = System.currentTimeMillis()
        val startedAudit = if (resumable && current?.status == HER_MIGRATION_STATUS_STARTED) {
            current!!
        } else {
            runCatching {
                migrationAuditStore.begin(
                    migrationId = migrationId,
                    fromSchema = state.schemaVersion,
                    toSchema = HER_INNER_WORLD_MIGRATION_SCHEMA_VERSION,
                    backupRef = backupFile?.name,
                    startedAt = startedAt,
                    kind = HER_MIGRATION_KIND_INNER_WORLD,
                    fromLegacyVersion = state.legacyMigrationVersion,
                    toLegacyVersion = state.legacyMigrationVersion
                ).getOrThrow()
            }.getOrElse {
                return HerStateReadResult.MigrationFailed(
                    from = state.schemaVersion,
                    to = HER_INNER_WORLD_MIGRATION_SCHEMA_VERSION,
                    cause = it
                )
            }
        }
        val migrated = runCatching {
            PrologueHerInnerWorldMigration.migrate(
                state = state,
                migrationId = migrationId,
                backupRef = backupFile?.name,
                startedAt = startedAt
            )
        }.getOrElse {
            migrationAuditStore.fail(startedAudit, it.message ?: "inner world migration failed")
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_INNER_WORLD_MIGRATION_SCHEMA_VERSION,
                cause = it
            )
        }
        val preparedState = runCatching { prepareStateWrite(migrated) }
        if (preparedState.isFailure) {
            migrationAuditStore.fail(startedAudit, preparedState.exceptionOrNull()?.message ?: "prepare failed")
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_INNER_WORLD_MIGRATION_SCHEMA_VERSION,
                cause = preparedState.exceptionOrNull() ?: IllegalStateException("prepare failed")
            )
        }
        val preflight = runCatching { preflightCapacity(preparedState.getOrThrow(), backupFile) }
        if (preflight.isFailure) {
            migrationAuditStore.fail(startedAudit, preflight.exceptionOrNull()?.message ?: "capacity preflight failed")
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_INNER_WORLD_MIGRATION_SCHEMA_VERSION,
                cause = preflight.exceptionOrNull() ?: IllegalStateException("capacity preflight failed")
            )
        }
        val saved = runCatching { savePreparedBlocking(preparedState.getOrThrow()) }
        if (saved.isFailure) {
            migrationAuditStore.fail(startedAudit, saved.exceptionOrNull()?.message ?: "write failed")
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_INNER_WORLD_MIGRATION_SCHEMA_VERSION,
                cause = saved.exceptionOrNull() ?: IllegalStateException("write failed")
            )
        }
        val readback = runCatching { loadBlockingForVerification() }.getOrElse { error ->
            val restored = if (backupFile != null) runCatching { restoreBlocking(backupFile) }.isSuccess else false
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_INNER_WORLD_MIGRATION_SCHEMA_VERSION,
                cause = IllegalStateException("Inner world readback failed restored=$restored", error)
            )
        }
        if (readback.schemaVersion != HER_INNER_WORLD_MIGRATION_SCHEMA_VERSION ||
            readback.lastMigrationId != migrationId
        ) {
            val restored = if (backupFile != null) runCatching { restoreBlocking(backupFile) }.isSuccess else false
            migrationAuditStore.fail(startedAudit, "Inner world readback mismatch restored=$restored")
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_INNER_WORLD_MIGRATION_SCHEMA_VERSION,
                cause = IllegalStateException("Inner world readback mismatch restored=$restored")
            )
        }
        val audit = migrated.migrationAudits.lastOrNull { it.id == migrationId }
            ?: return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_INNER_WORLD_MIGRATION_SCHEMA_VERSION,
                cause = IllegalStateException("Inner world audit missing")
            )
        migrationAuditStore.markStateCommitted(audit).getOrElse {
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_INNER_WORLD_MIGRATION_SCHEMA_VERSION,
                cause = it
            )
        }
        migrationAuditStore.markAuditPending(audit).getOrElse {
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_INNER_WORLD_MIGRATION_SCHEMA_VERSION,
                cause = it
            )
        }
        migrationAuditStore.complete(audit).getOrElse {
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_INNER_WORLD_MIGRATION_SCHEMA_VERSION,
                cause = it
            )
        }
        return if (readback.schemaVersion == HER_INNER_WORLD_MIGRATION_SCHEMA_VERSION &&
            HER_SCHEMA_VERSION >= HER_INNER_MOTIVATION_MIGRATION_SCHEMA_VERSION
        ) {
            migrateInnerMotivation(readback)
        } else {
            HerStateReadResult.Success(readback, migrated = true)
        }
    }

    private fun migrateInnerMotivation(state: HerState): HerStateReadResult {
        val prepared = backupBlocking("inner-motivation-migrate")
        if (prepared.isFailure) {
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_INNER_MOTIVATION_MIGRATION_SCHEMA_VERSION,
                cause = prepared.exceptionOrNull() ?: IllegalStateException("backup failed")
            )
        }
        val backupFile = prepared.getOrNull()
        val journal = migrationAuditStore.read().getOrElse {
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_INNER_MOTIVATION_MIGRATION_SCHEMA_VERSION,
                cause = it
            )
        }
        val current = journal.current
        val resumable = current != null &&
            current.kind == HER_MIGRATION_KIND_INNER_MOTIVATION &&
            current.status in setOf(HER_MIGRATION_STATUS_STARTED, HER_MIGRATION_STATUS_FAILED)
        if (current != null && current.kind != HER_MIGRATION_KIND_INNER_MOTIVATION &&
            current.status in setOf(HER_MIGRATION_STATUS_STARTED, HER_MIGRATION_STATUS_FAILED)
        ) {
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_INNER_MOTIVATION_MIGRATION_SCHEMA_VERSION,
                cause = IllegalStateException("earlier migration is still unfinished")
            )
        }
        if (current?.kind == HER_MIGRATION_KIND_INNER_MOTIVATION &&
            current.status in setOf(
                HER_MIGRATION_STATUS_STATE_COMMITTED,
                HER_MIGRATION_STATUS_AUDIT_PENDING,
                HER_MIGRATION_STATUS_COMPLETED
            )
        ) {
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_INNER_MOTIVATION_MIGRATION_SCHEMA_VERSION,
                cause = IllegalStateException("Inner motivation migration is already advanced")
            )
        }
        val migrationId = if (resumable) current!!.id else newHerId("mig")
        if (resumable && current?.status == HER_MIGRATION_STATUS_STARTED &&
            state.lastMigrationId == current.id
        ) {
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_INNER_MOTIVATION_MIGRATION_SCHEMA_VERSION,
                cause = IllegalStateException("STARTED Inner motivation migration conflicts with State marker")
            )
        }
        val startedAt = System.currentTimeMillis()
        val startedAudit = if (resumable && current?.status == HER_MIGRATION_STATUS_STARTED) {
            current!!
        } else {
            runCatching {
                migrationAuditStore.begin(
                    migrationId = migrationId,
                    fromSchema = state.schemaVersion,
                    toSchema = HER_INNER_MOTIVATION_MIGRATION_SCHEMA_VERSION,
                    backupRef = backupFile?.name,
                    startedAt = startedAt,
                    kind = HER_MIGRATION_KIND_INNER_MOTIVATION,
                    fromLegacyVersion = state.legacyMigrationVersion,
                    toLegacyVersion = state.legacyMigrationVersion
                ).getOrThrow()
            }.getOrElse {
                return HerStateReadResult.MigrationFailed(
                    from = state.schemaVersion,
                    to = HER_INNER_MOTIVATION_MIGRATION_SCHEMA_VERSION,
                    cause = it
                )
            }
        }
        val migrated = runCatching {
            PrologueHerInnerMotivationMigration.migrate(
                state = state,
                migrationId = migrationId,
                backupRef = backupFile?.name,
                startedAt = startedAt
            )
        }.getOrElse {
            migrationAuditStore.fail(startedAudit, it.message ?: "inner world migration failed")
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_INNER_MOTIVATION_MIGRATION_SCHEMA_VERSION,
                cause = it
            )
        }
        val preparedState = runCatching { prepareStateWrite(migrated) }
        if (preparedState.isFailure) {
            migrationAuditStore.fail(startedAudit, preparedState.exceptionOrNull()?.message ?: "prepare failed")
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_INNER_MOTIVATION_MIGRATION_SCHEMA_VERSION,
                cause = preparedState.exceptionOrNull() ?: IllegalStateException("prepare failed")
            )
        }
        val preflight = runCatching { preflightCapacity(preparedState.getOrThrow(), backupFile) }
        if (preflight.isFailure) {
            migrationAuditStore.fail(startedAudit, preflight.exceptionOrNull()?.message ?: "capacity preflight failed")
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_INNER_MOTIVATION_MIGRATION_SCHEMA_VERSION,
                cause = preflight.exceptionOrNull() ?: IllegalStateException("capacity preflight failed")
            )
        }
        val saved = runCatching { savePreparedBlocking(preparedState.getOrThrow()) }
        if (saved.isFailure) {
            migrationAuditStore.fail(startedAudit, saved.exceptionOrNull()?.message ?: "write failed")
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_INNER_MOTIVATION_MIGRATION_SCHEMA_VERSION,
                cause = saved.exceptionOrNull() ?: IllegalStateException("write failed")
            )
        }
        val readback = runCatching { loadBlockingForVerification() }.getOrElse { error ->
            val restored = if (backupFile != null) runCatching { restoreBlocking(backupFile) }.isSuccess else false
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_INNER_MOTIVATION_MIGRATION_SCHEMA_VERSION,
                cause = IllegalStateException("Inner motivation readback failed restored=$restored", error)
            )
        }
        if (readback.schemaVersion != HER_INNER_MOTIVATION_MIGRATION_SCHEMA_VERSION ||
            readback.lastMigrationId != migrationId
        ) {
            val restored = if (backupFile != null) runCatching { restoreBlocking(backupFile) }.isSuccess else false
            migrationAuditStore.fail(startedAudit, "Inner motivation readback mismatch restored=$restored")
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_INNER_MOTIVATION_MIGRATION_SCHEMA_VERSION,
                cause = IllegalStateException("Inner motivation readback mismatch restored=$restored")
            )
        }
        val audit = migrated.migrationAudits.lastOrNull { it.id == migrationId }
            ?: return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_INNER_MOTIVATION_MIGRATION_SCHEMA_VERSION,
                cause = IllegalStateException("Inner motivation audit missing")
            )
        migrationAuditStore.markStateCommitted(audit).getOrElse {
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_INNER_MOTIVATION_MIGRATION_SCHEMA_VERSION,
                cause = it
            )
        }
        migrationAuditStore.markAuditPending(audit).getOrElse {
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_INNER_MOTIVATION_MIGRATION_SCHEMA_VERSION,
                cause = it
            )
        }
        migrationAuditStore.complete(audit).getOrElse {
            return HerStateReadResult.MigrationFailed(
                from = state.schemaVersion,
                to = HER_INNER_MOTIVATION_MIGRATION_SCHEMA_VERSION,
                cause = it
            )
        }
        return HerStateReadResult.Success(readback, migrated = true)
    }

    private fun loadBlockingForVerification(): HerState {
        val bytes = stateFile.readBytes()
        val plain = String(cipher.decrypt(bytes), Charsets.UTF_8)
        val decoded = decodeState(plain)
        if (decoded.schemaVersion > HER_SCHEMA_VERSION) {
            throw IllegalStateException("migration readback schema is newer")
        }
        return PrologueHerMigration.parseStateRaw(decoded.plainJson)
    }

    private fun preflightCapacity(
        prepared: HerPreparedStateWrite,
        backupFile: File?
    ) {
        val parent = stateFile.absoluteFile.parentFile
            ?: error("state file has no parent")
        if (!parent.exists()) error("state parent does not exist")
        val oldStateBytes = if (stateFile.isFile) stateFile.length() else 0L
        val backupBytes = backupFile?.length() ?: 0L
        // Peak additional bytes: backup + temp candidate + rollback old state.
        val required = oldStateBytes + backupBytes + oldStateBytes + prepared.encryptedBytes.size + 1_048_576L
        val usable = parent.usableSpace
        check(usable >= required) {
            "CAPACITY_PREFLIGHT_FAILED required=$required usable=$usable"
        }
    }

    internal fun prepareStateWrite(state: HerState): HerPreparedStateWrite {
        // Save-path guard: an old/missing innerWorld or a foreign-scope container
        // must never be persisted unbound or re-attributed to another Scope.
        val bound = PrologueHerInnerWorldEngine.bindStateScopes(state)
        val plain = gson.toJson(bound).toByteArray(Charsets.UTF_8)
        val encrypted = cipher.encrypt(plain)
        return HerPreparedStateWrite(
            stateRevision = state.stateRevision,
            migrationId = state.lastMigrationId,
            plainSha256 = sha256Hex(plain),
            encryptedBytes = encrypted
        )
    }

    internal fun savePreparedBlocking(prepared: HerPreparedStateWrite) {
        if (unifiedStateStore) {
            val txId = UUID.randomUUID().toString()
            val nextHash = sha256Hex(prepared.encryptedBytes)
            val ack = unifiedCommit(txId, prepared.stateRevision, prepared.encryptedBytes)
            if (ack.state == "COMMITTED" && ack.stateHash == nextHash) return
            throw IllegalStateException("unified_state_store_${ack.state}:${ack.reason}")
        }
        val txId = UUID.randomUUID().toString()
        val baseHash = if (stateFile.isFile) sha256Hex(stateFile.readBytes()) else "EMPTY"
        val nextHash = sha256Hex(prepared.encryptedBytes)
        appendCommitJournal("INTENT\t$txId\t${prepared.stateRevision}\t$baseHash\t$nextHash")
        try {
            writer(stateFile, prepared.encryptedBytes)
            val readback = sha256Hex(stateFile.readBytes())
            check(readback == nextHash) { "state readback hash mismatch" }
            appendCommitJournal("COMMITTED\t$txId\t$nextHash")
        } catch (error: Throwable) {
            runCatching { appendCommitJournal("ABORTED\t$txId") }
            throw error
        }
    }

    private fun commitJournalFile(): File =
        File(stateFile.absoluteFile.parentFile, "state_commit.journal")

    private fun appendCommitJournal(line: String) {
        val parent = stateFile.absoluteFile.parentFile
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            error("commit journal directory unavailable")
        }
        FileOutputStream(commitJournalFile(), true).use { out ->
            out.write((line + "\n").toByteArray(Charsets.UTF_8))
            out.flush()
            out.fd.sync()
        }
    }

    private fun reconcileCommitJournal() {
        val journal = commitJournalFile()
        if (!journal.isFile) return
        val lines = journal.readLines(Charsets.UTF_8)
        val lastIntent = lines.indexOfLast { it.startsWith("INTENT\t") }
        if (lastIntent < 0) return
        val fields = lines[lastIntent].split("\t")
        if (fields.size < 5) return
        val txId = fields[1]
        val terminal = lines.drop(lastIntent + 1).any {
            it.startsWith("COMMITTED\t$txId") || it.startsWith("ABORTED\t$txId")
        }
        if (terminal) return
        val nextHash = fields[4]
        val actual = if (stateFile.isFile) sha256Hex(stateFile.readBytes()) else "EMPTY"
        if (actual == nextHash) {
            appendCommitJournal("COMMITTED\t$txId\t$nextHash\trecovered")
        } else {
            appendCommitJournal("ABORTED\t$txId\trecovered")
        }
    }

    internal fun saveBlocking(state: HerState) {
        savePreparedBlocking(prepareStateWrite(state))
    }

    internal fun backupBlocking(prefix: String): Result<File?> {
        try {
            PrologueHerAtomicFile.recoverPendingRollbacks(stateFile)
        } catch (error: Throwable) {
            return Result.failure(error)
        }
        if (!stateFile.isFile) return Result.success(null)
        val bytes = runCatching { stateFile.readBytes() }.getOrElse {
            return Result.failure(it)
        }
        if (bytes.size.toLong() > maxBackupBytes) {
            return Result.failure(
                IllegalStateException("backup exceeds maxBackupBytes: ${bytes.size} > $maxBackupBytes")
            )
        }
        if (!backupDir.exists() && !backupDir.mkdirs()) {
            return Result.failure(IllegalStateException("cannot create backup dir: $backupDir"))
        }
        val safePrefix = prefix.replace(Regex("[^A-Za-z0-9_-]"), "_")
        val target = File(
            backupDir,
            "$safePrefix-${System.currentTimeMillis()}-${UUID.randomUUID()}.enc"
        )
        return try {
            writer(target, bytes)
            // A backup is not useful if it cannot be decrypted and parsed.
            verifyDecodable(target.readBytes())
            trimBackups()
            Result.success(target)
        } catch (error: Throwable) {
            runCatching { if (target.exists()) target.delete() }
            Result.failure(error)
        }
    }

    internal fun restoreBlocking(backupFile: File) {
        val bytes = backupFile.readBytes()
        verifyDecodable(bytes)

        val previousBytes = if (stateFile.isFile) stateFile.readBytes() else null
        val safety = if (previousBytes != null) {
            File(backupDir, "restore-safety-${System.currentTimeMillis()}-${UUID.randomUUID()}.enc").also {
                if (!backupDir.exists()) backupDir.mkdirs()
                writer(it, previousBytes)
            }
        } else {
            null
        }

        if (unifiedStateStore) {
            val txId = UUID.randomUUID().toString()
            val ack = unifiedCommit(txId, 0L, bytes)
            val expectedHash = sha256Hex(bytes)
            if (ack.state != "COMMITTED" || ack.stateHash != expectedHash) {
                runCatching {
                    if (previousBytes != null) unifiedCommit(UUID.randomUUID().toString(), 0L, previousBytes)
                    else stateFile.delete()
                }
                throw IllegalStateException("unified restore commit failed: ${ack.state}:${ack.reason}")
            }
            val verified = runCatching { verifyDecodable(stateFile.readBytes()) }
            if (verified.isFailure) {
                runCatching {
                    if (previousBytes != null) unifiedCommit(UUID.randomUUID().toString(), 0L, previousBytes)
                    else stateFile.delete()
                }
                throw IllegalStateException("restored state verification failed", verified.exceptionOrNull())
            }
            if (safety != null) runCatching { safety.delete() }
            return
        }
        val restoreTx = UUID.randomUUID().toString()
        val baseHash = if (previousBytes != null) sha256Hex(previousBytes) else "EMPTY"
        appendCommitJournal(
            "INTENT\t$restoreTx\t${sha256Hex(bytes)}\t$baseHash\t${sha256Hex(bytes)}\trestore"
        )
        try {
            writer(stateFile, bytes)
            verifyDecodable(stateFile.readBytes())
            appendCommitJournal("COMMITTED\t$restoreTx\t${sha256Hex(bytes)}\trestore")
        } catch (error: Throwable) {
            runCatching { appendCommitJournal("ABORTED\t$restoreTx\trestore") }
            if (safety != null) {
                runCatching { writer(stateFile, safety.readBytes()) }
            } else {
                runCatching { stateFile.delete() }
            }
            throw error
        }
        if (safety != null) {
            runCatching { safety.delete() }
        }
    }

    private fun decodeState(plain: String): DecodedState {
        val root = JsonParser.parseString(plain)
        if (!root.isJsonObject) {
            throw IllegalArgumentException("state JSON root is not an object")
        }
        val schema = root.asJsonObject.get("schemaVersion")
            ?.takeIf { !it.isJsonNull }
            ?.let { element ->
                try {
                    element.asInt
                } catch (error: Throwable) {
                    throw IllegalArgumentException("invalid schemaVersion", error)
                }
            }
            ?: 1
        return DecodedState(plain, schema)
    }

    private fun verifyDecodable(bytes: ByteArray) {
        val plain = String(cipher.decrypt(bytes), Charsets.UTF_8)
        val decoded = decodeState(plain)
        if (decoded.schemaVersion > HER_SCHEMA_VERSION) {
            throw IllegalStateException("backup schemaVersion ${decoded.schemaVersion} is newer than $HER_SCHEMA_VERSION")
        }
        // Parse structure, but do not write/migrate during verification.
        PrologueHerMigration.parseStateRaw(decoded.plainJson)
    }

    private fun trimBackups() {
        val files = backupDir.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".enc") }
            ?.sortedByDescending { it.lastModified() }
            ?: return
        var kept = 0
        var keptBytes = 0L
        files.forEach { file ->
            val size = file.length()
            if (size > maxBackupBytes ||
                kept >= maxBackups.coerceAtLeast(1) ||
                (kept > 0 && keptBytes + size > maxBackupBytes)
            ) {
                runCatching { file.delete() }
            } else {
                kept++
                keptBytes += size
            }
        }
    }

    private data class DecodedState(
        val plainJson: String,
        val schemaVersion: Int
    )
}
