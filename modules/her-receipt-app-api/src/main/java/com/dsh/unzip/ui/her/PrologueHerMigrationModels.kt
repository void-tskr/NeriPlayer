package com.dsh.unzip.ui.her

public const val HER_LEGACY_MIGRATION_VERSION = 1
public const val HER_MIGRATION_KIND_LEGACY = "LEGACY_RECORD_MIGRATION"
public const val HER_MIGRATION_KIND_SAMPLE_SECURITY = "SAMPLE_SECURITY_MIGRATION"
public const val HER_MIGRATION_KIND_QQ_RELIABILITY = "QQ_RELIABILITY_MIGRATION"
public const val HER_MIGRATION_KIND_MEMORY_COGNITION = "MEMORY_COGNITION_MIGRATION"
public const val HER_MIGRATION_KIND_MEMORY_GOVERNANCE = "MEMORY_GOVERNANCE_MIGRATION"
public const val HER_MIGRATION_KIND_COGNITION = "COGNITION_MIGRATION"
public const val HER_MIGRATION_KIND_COGNITION_PROVENANCE = "COGNITION_PROVENANCE_MIGRATION"
public const val HER_MIGRATION_KIND_INNER_WORLD = "INNER_WORLD_MIGRATION"
public const val HER_MIGRATION_KIND_INNER_MOTIVATION = "INNER_MOTIVATION_MIGRATION"
public const val HER_MIGRATION_STATUS_STARTED = "STARTED"
public const val HER_MIGRATION_STATUS_STATE_COMMITTED = "STATE_COMMITTED"
public const val HER_MIGRATION_STATUS_AUDIT_PENDING = "AUDIT_PENDING"
public const val HER_MIGRATION_STATUS_COMPLETED = "COMPLETED"
public const val HER_MIGRATION_STATUS_FAILED = "FAILED"
public const val HER_MIGRATION_STATUS_DEGRADED = "DEGRADED"

public const val HER_QUARANTINE_KIND_LEGACY = "LEGACY_QUARANTINE"
public const val HER_QUARANTINE_KIND_LEGACY_QQ = "LEGACY_QQ_UNVERIFIED"

public const val HER_QUARANTINE_STATUS_QUARANTINED = "quarantined"
public const val HER_QUARANTINE_STATUS_REVIEWED = "reviewed"
public const val HER_QUARANTINE_STATUS_RESTORED = "restored"
public const val HER_QUARANTINE_STATUS_DELETED = "deleted"
public const val HER_QUARANTINE_STATUS_PURGED = "purged"

public const val HER_QUARANTINE_RECORD_MAX_BYTES = 256L * 1024L
public const val HER_QUARANTINE_BATCH_MAX_RECORDS = 10_000
public const val HER_QUARANTINE_BATCH_MAX_BYTES = 16L * 1024L * 1024L
public const val HER_QUARANTINE_TOTAL_MAX_RECORDS = 20_000
public const val HER_QUARANTINE_TOTAL_MAX_BYTES = 32L * 1024L * 1024L
public const val HER_QUARANTINE_ORIGINAL_JSON_FORMAT_VERSION = 1

public data class HerQuarantineRecord(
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

public data class HerMigrationAudit(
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
    val exclusionIds: List<String> = emptyList(),
    val excludedTargetSetSha256: String? = null,
    val error: String? = null
)

public data class HerMigrationExclusionAudit(
    val exclusionId: String,
    val migrationId: String,
    val originalType: String,
    val originalId: String,
    val exportFileSha256: String,
    val exportVerification: String,
    val ownerConfirmedAt: Long,
    val reason: String,
    val targetRecordKeys: List<String> = listOf("$originalType:$originalId"),
    val targetSetSha256: String = exclusionTargetSetSha256(targetRecordKeys),
    val status: String = HER_MIGRATION_EXCLUSION_PREPARED,
    val updatedAt: Long = ownerConfirmedAt,
    val ownerRetryConfirmedAt: Long? = null
)

public data class HerMigrationExclusionEvent(
    val sequence: Int,
    val prevEventSha256: String,
    val state: String,
    val at: Long,
    val targetCheck: String? = null,
    val evidence: String = "",
    val confirmationType: String? = null,
    val eventSha256: String = exclusionEventSha256(
        sequence, prevEventSha256, state, at, targetCheck, evidence, confirmationType
    )
)

public data class HerMigrationExclusionEventPayload(
    val sequence: Int,
    val prevEventSha256: String,
    val state: String,
    val at: Long,
    val targetCheck: String?,
    val evidence: String,
    val confirmationType: String?
)

public data class HerMigrationExclusionLog(
    val formatVersion: Int = 1,
    val audit: HerMigrationExclusionAudit,
    val initialAudit: HerMigrationExclusionAudit? = null,
    val events: List<HerMigrationExclusionEvent> = emptyList()
)

public const val HER_EXCLUSION_EVENT_GENESIS = "GENESIS"
public const val HER_EXCLUSION_CONFIRMATION_OWNER_RETRY = "OWNER_RETRY"

public fun exclusionEventSha256(
    sequence: Int,
    prevEventSha256: String,
    state: String,
    at: Long,
    targetCheck: String?,
    evidence: String,
    confirmationType: String? = null
): String {
    val json = com.google.gson.GsonBuilder().disableHtmlEscaping().create().toJson(
        HerMigrationExclusionEventPayload(
            sequence = sequence,
            prevEventSha256 = prevEventSha256,
            state = state,
            at = at,
            targetCheck = targetCheck,
            evidence = evidence,
            confirmationType = confirmationType
        )
    )
    return sha256Hex(json.toByteArray(Charsets.UTF_8))
}

public const val HER_EXCLUSION_TARGET_NOT_APPLIED = "NOT_APPLIED"
public const val HER_EXCLUSION_TARGET_FULLY_APPLIED = "FULLY_APPLIED"
public const val HER_EXCLUSION_TARGET_PARTIALLY_APPLIED = "PARTIALLY_APPLIED"
public const val HER_EXCLUSION_TARGET_UNVERIFIABLE = "UNVERIFIABLE"

public fun exclusionTargetSetSha256(keys: List<String>): String =
    sha256Hex(keys.map { it.trim() }.filter { it.isNotEmpty() }.distinct().sorted().joinToString("\n").toByteArray(Charsets.UTF_8))

public const val HER_MIGRATION_EXCLUSION_PREPARED = "PREPARED"
public const val HER_MIGRATION_EXCLUSION_EXECUTING = "EXECUTING"
public const val HER_MIGRATION_EXCLUSION_COMPLETED = "COMPLETED"
public const val HER_MIGRATION_EXCLUSION_FAILED = "FAILED"
public const val HER_MIGRATION_EXCLUSION_UNKNOWN = "UNKNOWN"

public fun sha256Hex(bytes: ByteArray): String =
    java.security.MessageDigest.getInstance("SHA-256")
        .digest(bytes)
        .joinToString("") { "%02x".format(it) }

public object PrologueHerStateFactory {
    fun newLocalState(now: Long = System.currentTimeMillis()): HerState =
        PrologueHerIdentityBootstrap.ensureLocalIdentity(
            HerState(
                schemaVersion = HER_SCHEMA_VERSION,
                legacyMigrationVersion = HER_LEGACY_MIGRATION_VERSION
            ),
            now
        )
}

public data class HerPreparedStateWrite(
    val stateRevision: Long,
    val migrationId: String?,
    val plainSha256: String,
    val encryptedBytes: ByteArray
)

public const val HER_RECOVERY_EXPORT_FORMAT = "prologue-her-recovery-target"
public const val HER_RECOVERY_EXPORT_VERSION = 1

public data class HerRecoveryTargetExport(
    val format: String = HER_RECOVERY_EXPORT_FORMAT,
    val exportVersion: Int = HER_RECOVERY_EXPORT_VERSION,
    val exportedAt: Long = System.currentTimeMillis(),
    val originalType: String,
    val originalId: String,
    val originalJson: String,
    val originalJsonSha256: String,
    val originalJsonBytes: Long,
    val migrationId: String? = null,
    val exclusionId: String? = null
)

public data class HerAuditRecoveryRecord(
    val targetId: String,
    val originalFileSha256: String,
    val recoveredFrom: String,
    val recoveredAt: Long,
    val verificationResult: String
)
