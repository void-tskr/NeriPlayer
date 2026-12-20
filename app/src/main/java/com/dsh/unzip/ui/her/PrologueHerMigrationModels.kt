package com.dsh.unzip.ui.her

internal const val HER_LEGACY_MIGRATION_VERSION = 1
internal const val HER_MIGRATION_KIND_LEGACY = "LEGACY_RECORD_MIGRATION"
internal const val HER_MIGRATION_STATUS_STARTED = "STARTED"
internal const val HER_MIGRATION_STATUS_STATE_COMMITTED = "STATE_COMMITTED"
internal const val HER_MIGRATION_STATUS_AUDIT_PENDING = "AUDIT_PENDING"
internal const val HER_MIGRATION_STATUS_COMPLETED = "COMPLETED"
internal const val HER_MIGRATION_STATUS_FAILED = "FAILED"
internal const val HER_MIGRATION_STATUS_DEGRADED = "DEGRADED"

internal const val HER_QUARANTINE_KIND_LEGACY = "LEGACY_QUARANTINE"
internal const val HER_QUARANTINE_KIND_LEGACY_QQ = "LEGACY_QQ_UNVERIFIED"

internal const val HER_QUARANTINE_STATUS_QUARANTINED = "quarantined"
internal const val HER_QUARANTINE_STATUS_REVIEWED = "reviewed"
internal const val HER_QUARANTINE_STATUS_RESTORED = "restored"
internal const val HER_QUARANTINE_STATUS_DELETED = "deleted"
internal const val HER_QUARANTINE_STATUS_PURGED = "purged"

internal const val HER_QUARANTINE_RECORD_MAX_BYTES = 256L * 1024L
internal const val HER_QUARANTINE_BATCH_MAX_RECORDS = 10_000
internal const val HER_QUARANTINE_BATCH_MAX_BYTES = 16L * 1024L * 1024L
internal const val HER_QUARANTINE_TOTAL_MAX_RECORDS = 20_000
internal const val HER_QUARANTINE_TOTAL_MAX_BYTES = 32L * 1024L * 1024L
internal const val HER_QUARANTINE_ORIGINAL_JSON_FORMAT_VERSION = 1

internal data class HerQuarantineRecord(
    val id: String = newHerId("quar"),
    val kind: String = HER_QUARANTINE_KIND_LEGACY,
    val originalType: String,
    val originalId: String,
    val originalJson: String,
    val preview: String = "",
    val originalScopeId: String? = null,
    val originalSourceChannelId: String? = null,
    val originalSourceConversationId: String? = null,
    val originalSourceMessageIds: List<String> = emptyList(),
    val reason: String,
    val provenanceStatus: String = HER_PROVENANCE_UNKNOWN,
    val status: String = HER_QUARANTINE_STATUS_QUARANTINED,
    val migrationBatchId: String? = null,
    val migrationAuditId: String? = null,
    val characterInstanceId: String? = null,
    val originalJsonFormatVersion: Int = HER_QUARANTINE_ORIGINAL_JSON_FORMAT_VERSION,
    val originalJsonBytes: Long = originalJson.toByteArray(Charsets.UTF_8).size.toLong(),
    val originalJsonSha256: String = sha256Hex(originalJson.toByteArray(Charsets.UTF_8)),
    val createdAt: Long = System.currentTimeMillis(),
    val reviewedAt: Long? = null,
    val reviewedBy: String? = null,
    val restoredAt: Long? = null,
    val restoredToScopeId: String? = null,
    val deletedAt: Long? = null,
    val purgedAt: Long? = null
)

internal data class HerMigrationAudit(
    val id: String = newHerId("mig"),
    val kind: String = HER_MIGRATION_KIND_LEGACY,
    val fromSchema: Int,
    val toSchema: Int,
    val fromLegacyVersion: Int,
    val toLegacyVersion: Int,
    val status: String,
    val backupRef: String? = null,
    val startedAt: Long,
    val completedAt: Long? = null,
    val counts: String = "",
    val quarantineCount: Int = 0,
    val error: String? = null
)

internal data class HerMigrationExclusionAudit(
    val exclusionId: String,
    val migrationId: String,
    val originalType: String,
    val originalId: String,
    val exportFileSha256: String,
    val exportVerification: String,
    val ownerConfirmedAt: Long,
    val reason: String,
    val status: String = HER_MIGRATION_EXCLUSION_PREPARED
)

internal const val HER_MIGRATION_EXCLUSION_PREPARED = "PREPARED"
internal const val HER_MIGRATION_EXCLUSION_EXECUTING = "EXECUTING"
internal const val HER_MIGRATION_EXCLUSION_COMPLETED = "COMPLETED"
internal const val HER_MIGRATION_EXCLUSION_FAILED = "FAILED"
internal const val HER_MIGRATION_EXCLUSION_UNKNOWN = "UNKNOWN"

internal fun sha256Hex(bytes: ByteArray): String =
    java.security.MessageDigest.getInstance("SHA-256")
        .digest(bytes)
        .joinToString("") { "%02x".format(it) }

internal object PrologueHerStateFactory {
    fun newLocalState(now: Long = System.currentTimeMillis()): HerState =
        PrologueHerIdentityBootstrap.ensureLocalIdentity(
            HerState(
                schemaVersion = HER_SCHEMA_VERSION,
                legacyMigrationVersion = HER_LEGACY_MIGRATION_VERSION
            ),
            now
        )
}

internal data class HerPreparedStateWrite(
    val stateRevision: Long,
    val migrationId: String?,
    val plainSha256: String,
    val encryptedBytes: ByteArray
)
