package com.dsh.unzip.ui.her

internal class PrologueHerMigrationRecoveryManager(
    private val coordinator: PrologueHerStateCoordinator,
    private val auditStore: PrologueHerMigrationAuditStore,
    private val exclusionStore: PrologueHerExclusionAuditStore,
    private val quarantineManager: PrologueHerQuarantineManager
) {
    private val resolver = PrologueHerScopeResolver(coordinator)

    suspend fun prepareExclusion(
        access: HerAccessContext,
        migrationId: String,
        originalType: String,
        originalId: String,
        reason: String
    ): Result<HerMigrationExclusionAudit> = runCatching {
        require(access.canManageOwner() && HER_ADMIN_QUARANTINE_REVIEW in access.adminCapabilities) {
            "owner quarantine review capability required"
        }
        require(resolver.validateAccess(access) is HerAccessValidation.Valid) { "access is no longer valid" }
        val journal = auditStore.read().getOrThrow()
        val current = journal.current ?: error("no failed migration to recover")
        check(current.id == migrationId) { "migration id mismatch" }
        check(current.status == HER_MIGRATION_STATUS_FAILED) { "migration is not failed" }
        val exported = quarantineManager.exportRecoveryTarget(
            access = access,
            originalType = originalType,
            originalId = originalId,
            migrationId = migrationId
        ) ?: error("recovery target unavailable")
        val targetKey = "$originalType:$originalId"
        val exportBytes = exported.toByteArray(Charsets.UTF_8)
        val audit = HerMigrationExclusionAudit(
            exclusionId = newHerId("excl"),
            migrationId = migrationId,
            originalType = originalType,
            originalId = originalId,
            exportFileSha256 = sha256Hex(exportBytes),
            exportVerification = "owner export sha256 verified",
            ownerConfirmedAt = System.currentTimeMillis(),
            reason = reason,
            targetRecordKeys = listOf(targetKey)
        )
        exclusionStore.prepare(audit, exportBytes).getOrThrow().audit
    }

    suspend fun retryFailedExclusion(
        access: HerAccessContext,
        exclusionId: String
    ): Result<HerMigrationExclusionAudit> = runCatching {
        require(access.canManageOwner() && HER_ADMIN_QUARANTINE_REVIEW in access.adminCapabilities) {
            "owner quarantine review capability required"
        }
        require(resolver.validateAccess(access) is HerAccessValidation.Valid) { "access is no longer valid" }
        exclusionStore.confirmRetry(exclusionId).getOrThrow()
        exclusionStore.begin(exclusionId).getOrThrow().audit
    }

    suspend fun prepareNextBlockedTargetExclusion(
        access: HerAccessContext,
        migrationId: String,
        reason: String
    ): Result<HerMigrationExclusionAudit> = runCatching {
        val current = auditStore.read().getOrThrow().current
            ?: error("no failed migration to recover")
        check(current.status == HER_MIGRATION_STATUS_FAILED) { "migration is not failed" }
        val match = Regex("QUARANTINE_RECORD_TOO_LARGE:([^:]+):([^:]+):(\\d+)")
            .find(current.error.orEmpty())
            ?: error("no identifiable capacity blocker in migration error")
        prepareExclusion(
            access = access,
            migrationId = migrationId,
            originalType = match.groupValues[1],
            originalId = match.groupValues[2],
            reason = reason
        ).getOrThrow()
    }
}
