package moe.ouom.neriplayer.receipt.core.internal.innerworld

import com.dsh.unzip.ui.her.*

/**
 * Schema 8 -> 9 migration for 1.7.0 cognition. It creates neutral ScopeLocal
 * cognition and, when a legacy mood exists, seeds only a low-confidence emotion
 * estimate in existing private Scopes. It never invents historical emotion
 * episodes, memories, predictions, evidence or group/private cross-links.
 */
internal object PrologueHerCognitionMigration {
    fun normalize(state: HerState): HerState = PrologueHerCognition.normalize(state)

    fun migrate(
        state: HerState,
        migrationId: String,
        backupRef: String?,
        startedAt: Long,
        now: Long = System.currentTimeMillis()
    ): HerState {
        check(state.schemaVersion == HER_PHASE6_SCHEMA_VERSION) {
            "Cognition migration requires Schema 8, got ${state.schemaVersion}"
        }
        val legacyMood = state.dynamicState.mood
        val moodName = normalizeHerMood(legacyMood.name)
        val intensity = (legacyMood.intensity.coerceIn(0, 100) / 100f).coerceIn(0f, 1f)
        val confidence = if (moodName == null || moodName == "calm" || intensity <= 0f) 0f else 0.25f
        val seedDims: Map<String, Float> = when (moodName) {
            "happy" -> mapOf("喜" to 0.18f * intensity)
            "excited" -> mapOf("喜" to 0.14f * intensity, "惊" to 0.06f * intensity)
            "annoyed" -> mapOf("怒" to 0.16f * intensity)
            "sad" -> mapOf("悲" to 0.12f * intensity, "忧" to 0.10f * intensity)
            "shy" -> mapOf("羞愧" to 0.12f * intensity)
            "serious" -> mapOf("思" to 0.12f * intensity)
            else -> emptyMap()
        }
        val scopes = LinkedHashMap<String, HerCognitionScopeState>()
        for (scope in state.identity.scopes.filter { it.type == HER_SCOPE_TYPE_PRIVATE }) {
            if (scope.id.isBlank()) continue
            val seeded = seedDims.mapValues { (name, value) ->
                (value * (if (confidence > 0f) 1f else 0f)).coerceIn(0f, 0.25f)
            }.filterValues { it > 0.0001f }
            val fast = seeded.mapValues { (name, value) -> value * (PrologueHerCognitionEngine.NATURE[name]?.quick ?: 0.4f) }
            val emotion = if (seeded.isEmpty()) HerEmotionState(lastTickAt = now) else HerEmotionState(
                dims = seeded,
                fastDims = fast,
                mood = 0f,
                drift = 0f,
                stake = seeded.mapValues { it.value * 0.5f },
                legacyInitialized = confidence > 0f,
                legacyConfidence = confidence,
                lastTickAt = now
            )
            scopes[scope.id] = HerCognitionScopeState(
                scopeId = scope.id,
                emotion = emotion,
                neurochem = HerNeurochemState(lastTickAt = now),
                psyche = HerPsycheState(lastTickAt = now),
                selfModel = HerSelfModelState(lastTickAt = now),
                updatedAt = now
            )
        }
        // Group Scopes stay neutral until they receive an authorized event; no private
        // mood is copied into a group Scope.
        for (scope in state.identity.scopes.filter { it.type == HER_SCOPE_TYPE_GROUP }) {
            if (scope.id.isBlank() || scopes.containsKey(scope.id)) continue
            scopes[scope.id] = HerCognitionScopeState(
                scopeId = scope.id,
                emotion = HerEmotionState(lastTickAt = now),
                neurochem = HerNeurochemState(lastTickAt = now),
                psyche = HerPsycheState(lastTickAt = now),
                selfModel = HerSelfModelState(lastTickAt = now),
                updatedAt = now
            )
        }
        val audit = HerMigrationAudit(
            id = migrationId,
            kind = HER_MIGRATION_KIND_COGNITION,
            fromSchema = HER_PHASE6_SCHEMA_VERSION,
            toSchema = HER_COGNITION_MIGRATION_SCHEMA_VERSION,
            fromLegacyVersion = state.legacyMigrationVersion,
            toLegacyVersion = state.legacyMigrationVersion,
            status = HER_MIGRATION_STATUS_STATE_COMMITTED,
            backupRef = backupRef,
            startedAt = startedAt,
            completedAt = now,
            counts = "scopes=${scopes.size},legacyMoodSeeded=${if (confidence > 0f) 1 else 0}",
            quarantineCount = 0
        )
        val migrated = state.copy(
            schemaVersion = HER_COGNITION_MIGRATION_SCHEMA_VERSION,
            cognition = HerCognitionState(
                schemaVersion = HER_COGNITION_SCHEMA_VERSION,
                global = HerCognitionGlobalState(),
                scopes = scopes
            ),
            lastMigrationId = migrationId,
            migrationAudits = (state.migrationAudits + audit).takeLast(100),
            stateRevision = state.stateRevision + 1,
            identity = state.identity.copy(globalEpoch = state.identity.globalEpoch + 1)
        )
        return normalize(migrated).markUnavailableCognitionSources()
    }
}
