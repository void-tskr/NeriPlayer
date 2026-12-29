package moe.ouom.neriplayer.receipt.core.internal.innerworld

import com.dsh.unzip.ui.her.*

/**
 * Schema 10 (1.7.0) -> 11 (1.7.1) migration. Adds only empty, neutral
 * Scope-local inner-world containers. It never converts memories, chats or
 * preferences into interests, beliefs, goals or open threads.
 */
internal object PrologueHerInnerWorldMigration {
    fun needed(state: HerState): Boolean = state.schemaVersion < HER_INNER_WORLD_MIGRATION_SCHEMA_VERSION

    fun migrate(
        state: HerState,
        migrationId: String,
        backupRef: String?,
        startedAt: Long,
        now: Long = System.currentTimeMillis()
    ): HerState {
        check(state.schemaVersion == HER_COGNITION_PROVENANCE_SCHEMA_VERSION) {
            "Inner world migration requires Schema 10, got ${state.schemaVersion}"
        }
        val scopes = state.cognition.scopes.mapValues { (scopeId, scope) ->
            val id = scopeId.trim()
            @Suppress("USELESS_CAST")
            val raw = (scope.innerWorld as HerInnerWorldState?) ?: PrologueHerInnerWorldEngine.empty(id)
            scope.copy(scopeId = id, innerWorld = PrologueHerInnerWorldEngine.normalize(raw, id))
        }.filterKeys { it.isNotBlank() }
        val audit = HerMigrationAudit(
            id = migrationId,
            kind = HER_MIGRATION_KIND_INNER_WORLD,
            fromSchema = HER_COGNITION_PROVENANCE_SCHEMA_VERSION,
            toSchema = HER_INNER_WORLD_MIGRATION_SCHEMA_VERSION,
            fromLegacyVersion = state.legacyMigrationVersion,
            toLegacyVersion = state.legacyMigrationVersion,
            status = HER_MIGRATION_STATUS_STATE_COMMITTED,
            backupRef = backupRef,
            startedAt = startedAt,
            completedAt = now,
            counts = "scopes=${scopes.size},memories=${state.memories.size},events=${state.events.size}",
            quarantineCount = 0
        )
        val migrated = state.copy(
            schemaVersion = HER_INNER_WORLD_MIGRATION_SCHEMA_VERSION,
            cognition = state.cognition.copy(
                schemaVersion = HER_COGNITION_SCHEMA_VERSION,
                global = HerCognitionGlobalState(
                    schemaVersion = HER_COGNITION_SCHEMA_VERSION,
                    disclaimer = HER_COGNITION_DISCLAIMER,
                    neutralBaseline = true
                ),
                scopes = scopes
            ),
            lastMigrationId = migrationId,
            migrationAudits = (state.migrationAudits + audit).takeLast(100),
            stateRevision = state.stateRevision + 1,
            identity = state.identity.copy(globalEpoch = state.identity.globalEpoch + 1)
        )
        return PrologueHerCognition.normalize(migrated)
    }
}
