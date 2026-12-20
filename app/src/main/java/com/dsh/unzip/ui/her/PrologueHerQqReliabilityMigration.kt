package com.dsh.unzip.ui.her

/**
 * Phase 4 Schema 5 -> 6 migration. QQ transport receipts/outboxes are new and
 * never imported from old state; old State is never treated as having sent or
 * received a QQ transport record.
 */
internal object PrologueHerQqReliabilityMigration {
    fun needed(state: HerState): Boolean =
        state.schemaVersion < HER_PHASE4_SCHEMA_VERSION

    fun migrate(
        state: HerState,
        migrationId: String,
        backupRef: String?,
        startedAt: Long,
        now: Long = System.currentTimeMillis()
    ): HerState {
        check(state.schemaVersion == HER_STAGE3B_SCHEMA_VERSION) {
            "Phase 4 migration requires Schema 5, got ${state.schemaVersion}"
        }
        check(state.legacyMigrationVersion >= HER_LEGACY_MIGRATION_VERSION) {
            "Phase 4 migration requires completed legacy migration"
        }
        val audit = HerMigrationAudit(
            id = migrationId,
            kind = HER_MIGRATION_KIND_QQ_RELIABILITY,
            fromSchema = HER_STAGE3B_SCHEMA_VERSION,
            toSchema = HER_PHASE4_SCHEMA_VERSION,
            fromLegacyVersion = state.legacyMigrationVersion,
            toLegacyVersion = state.legacyMigrationVersion,
            status = HER_MIGRATION_STATUS_STATE_COMMITTED,
            backupRef = backupRef,
            startedAt = startedAt,
            completedAt = now,
            counts = "qqReliabilityStateInitialized=true",
            quarantineCount = 0
        )
        return trimQqReliability(
            state.copy(
                schemaVersion = HER_PHASE4_SCHEMA_VERSION,
                lastMigrationId = migrationId,
                migrationAudits = (state.migrationAudits + audit).takeLast(100),
                qqInbox = emptyList(),
                qqOutbox = emptyList(),
                qqGatewaySession = null,
                stateRevision = state.stateRevision + 1,
                identity = state.identity.copy(globalEpoch = state.identity.globalEpoch + 1)
            ),
            now
        )
    }
}
