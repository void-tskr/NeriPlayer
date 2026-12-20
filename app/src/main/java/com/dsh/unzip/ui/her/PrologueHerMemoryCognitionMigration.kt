package com.dsh.unzip.ui.her

/**
 * Phase 5 Schema 6 -> 7 migration. It preserves every existing record and adds a
 * migration-baseline revision for each old memory. It never invents source IDs and
 * never quarantines old memories/diaries/self versions just because they had no source.
 */
internal object PrologueHerMemoryCognitionMigration {
    fun needed(state: HerState): Boolean =
        state.schemaVersion < HER_PHASE5_SCHEMA_VERSION

    fun migrate(
        state: HerState,
        migrationId: String,
        backupRef: String?,
        startedAt: Long,
        now: Long = System.currentTimeMillis()
    ): HerState {
        check(state.schemaVersion == HER_PHASE4_SCHEMA_VERSION) {
            "Phase 5 migration requires Schema 6, got ${state.schemaVersion}"
        }
        check(state.legacyMigrationVersion >= HER_LEGACY_MIGRATION_VERSION) {
            "Phase 5 migration requires completed legacy migration"
        }
        val existingMemoryIds = state.memoryRevisions.mapTo(HashSet()) { it.memoryId }
        val baselineRevisions = state.memories
            .filter { it.id !in existingMemoryIds }
            .map {
                it.toMemoryRevision(
                    HER_MEMORY_REVISION_ACTION_MIGRATION_BASELINE,
                    now,
                    "schema 7 migration baseline"
                )
            }
        val (revisions, trimAudits) = trimMemoryRevisions(
            revisions = state.memoryRevisions + baselineRevisions,
            audits = state.memoryRevisionTrimAudits,
            now = now
        )
        val audit = HerMigrationAudit(
            id = migrationId,
            kind = HER_MIGRATION_KIND_MEMORY_COGNITION,
            fromSchema = HER_PHASE4_SCHEMA_VERSION,
            toSchema = HER_PHASE5_SCHEMA_VERSION,
            fromLegacyVersion = state.legacyMigrationVersion,
            toLegacyVersion = state.legacyMigrationVersion,
            status = HER_MIGRATION_STATUS_STATE_COMMITTED,
            backupRef = backupRef,
            startedAt = startedAt,
            completedAt = now,
            counts = "baselineRevisions=${baselineRevisions.size},existingRevisions=${state.memoryRevisions.size}",
            quarantineCount = 0
        )
        return state.copy(
            schemaVersion = HER_PHASE5_SCHEMA_VERSION,
            lastMigrationId = migrationId,
            migrationAudits = (state.migrationAudits + audit).takeLast(100),
            memoryRevisions = revisions,
            memoryRevisionTrimAudits = trimAudits,
            memoryExtractionCursors = emptyList(),
            stateRevision = state.stateRevision + 1,
            identity = state.identity.copy(globalEpoch = state.identity.globalEpoch + 1)
        ).markUnavailableCognitionSources()
    }
}
