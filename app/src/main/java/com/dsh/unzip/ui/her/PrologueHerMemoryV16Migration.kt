package com.dsh.unzip.ui.her

/**
 * Schema 7 -> 8. Every existing record is preserved. Legacy active memories are
 * classified L1/ACTIVE/LEGACY_UNVERIFIED; no source, confirmation or layer is invented.
 */
internal object PrologueHerMemoryV16Migration {
    fun normalize(rawState: HerState): HerState {
        val state = PrologueHerScopeIntegrity.isolateUnresolvedScopes(rawState)
        val normalizedMemories = state.memories.mapNotNull { memory ->
            if (memory.id.isBlank()) return@mapNotNull null
            val rawLifecycle = nullableString(memory.lifecycle)
            val lifecycle = when {
                memory.revokedAt.isNullOrPositive() -> HER_MEMORY_LIFECYCLE_REVOKED
                !nullableString(memory.supersededBy).isNullOrBlank() -> HER_MEMORY_LIFECYCLE_SUPERSEDED
                rawLifecycle in HER_MEMORY_LIFECYCLES -> rawLifecycle!!
                else -> HER_MEMORY_LIFECYCLE_ACTIVE
            }
            val layer = nullableString(memory.layer)?.takeIf { it in HER_MEMORY_LAYERS } ?: HER_MEMORY_LAYER_L1
            val nature = nullableString(memory.sourceNature)?.takeIf { it in HER_MEMORY_SOURCE_NATURES }
                ?: HER_MEMORY_SOURCE_LEGACY_UNVERIFIED
            val layerOrigin = nullableString(memory.layerOrigin)?.ifBlank { "legacy_migration" } ?: "legacy_migration"
            val mergedFrom = nullableList(memory.mergedFromIds).filter { it.isNotBlank() }.distinct()
            memory.copy(
                content = memory.content.trim(),
                layer = layer,
                lifecycle = lifecycle,
                sourceNature = nature,
                layerOrigin = layerOrigin,
                contentHash = nullableString(memory.contentHash)?.ifBlank { memoryContentHash(memory.content, memory.scopeId, layer) }
                    ?: memoryContentHash(memory.content, memory.scopeId, layer),
                normalizedKey = nullableString(memory.normalizedKey)?.ifBlank {
                    memoryNormalizedKey(memory.content, memory.scopeId, layer, memory.kind)
                } ?: memoryNormalizedKey(memory.content, memory.scopeId, layer, memory.kind),
                memoryVersion = memory.memoryVersion.coerceAtLeast(1),
                mergedFromIds = mergedFrom,
                importance = memory.importance.coerceIn(1, 5),
                confidence = if (memory.confidence.isNaN()) 0f else memory.confidence.coerceIn(0f, 1f)
            )
        }
        val memories = normalizedMemories
        val byId = memories.associateBy { it.id }
        val normalizedRevisions = state.memoryRevisions.map { revision ->
            val memory = byId[revision.memoryId]
            revision.copy(
                scopeId = (nullableString(revision.scopeId)?.ifBlank { memory?.scopeId.orEmpty() }
                    ?: memory?.scopeId.orEmpty()).ifBlank { HER_SCOPE_UNRESOLVED },
                importance = revision.importance.coerceIn(1, 5),
                confidence = if (revision.confidence.isNaN()) 0f else revision.confidence.coerceIn(0f, 1f),
                actor = nullableString(revision.actor)?.ifBlank { "user" } ?: "user"
            )
        }
        val normalizedEvents = state.events.mapNotNull { event ->
            if (event.id.isBlank()) return@mapNotNull null
            event.copy(
                scopeId = nullableString(event.scopeId).orEmpty(),
                summary = event.summary.trim(),
                importance = event.importance.coerceIn(1, 5),
                lifecycle = when {
                    event.revokedAt != null -> HER_MEMORY_LIFECYCLE_REVOKED
                    !nullableString(event.supersededBy).isNullOrBlank() -> HER_MEMORY_LIFECYCLE_SUPERSEDED
                    else -> nullableString(event.lifecycle)?.takeIf { it in HER_MEMORY_LIFECYCLES }
                        ?: HER_MEMORY_LIFECYCLE_ACTIVE
                },
                sourceNature = nullableString(event.sourceNature)?.takeIf { it in HER_MEMORY_SOURCE_NATURES }
                    ?: HER_MEMORY_SOURCE_LEGACY_UNVERIFIED,
                userConfirmed = event.userConfirmed,
                contentHash = nullableString(event.contentHash)?.ifBlank {
                    memoryContentHash(event.summary, event.scopeId, HER_MEMORY_LAYER_L1)
                } ?: memoryContentHash(event.summary, event.scopeId, HER_MEMORY_LAYER_L1)
            )
        }
        val eventIds = normalizedEvents.mapTo(HashSet()) { it.id }
        return state.copy(
            schemaVersion = maxOf(state.schemaVersion, HER_PHASE6_SCHEMA_VERSION),
            memories = memories,
            memoryRevisions = normalizedRevisions,
            events = normalizedEvents,
            eventRevisions = state.eventRevisions.filter { it.eventId in eventIds },
            memoryProposals = state.memoryProposals.mapNotNull { proposal ->
                if (proposal.id.isBlank()) null else proposal.copy(
                    scopeId = proposal.scopeId.ifBlank { HER_SCOPE_UNRESOLVED },
                    governanceStatus = proposal.governanceStatus.takeIf {
                        it in setOf(
                            HER_MEMORY_PROPOSAL_STATUS_PENDING, HER_MEMORY_PROPOSAL_STATUS_ACCEPTED,
                            HER_MEMORY_PROPOSAL_STATUS_REJECTED, HER_MEMORY_PROPOSAL_STATUS_CANCELLED
                        )
                    } ?: HER_MEMORY_PROPOSAL_STATUS_PENDING,
                    layer = proposal.layer.takeIf { it in HER_MEMORY_LAYERS } ?: HER_MEMORY_LAYER_L1,
                    importance = proposal.importance.coerceIn(1, 5),
                    confidence = if (proposal.confidence.isNaN()) 0f else proposal.confidence.coerceIn(0f, 1f)
                )
            },
            memoryEvidences = state.memoryEvidences.filter { it.id.isNotBlank() }.map {
                it.copy(
                    scopeId = it.scopeId.ifBlank { HER_SCOPE_UNRESOLVED },
                    excerpt = it.excerpt.take(HER_MEMORY_EVIDENCE_EXCERPT_MAX)
                )
            },
            memoryErasureTombstones = state.memoryErasureTombstones.filter {
                it.id.isNotBlank() && it.memoryId.isNotBlank()
            }.map {
                if (it.scopeId.isBlank()) it.copy(scopeId = HER_SCOPE_UNRESOLVED) else it
            }.takeLast(200)
        ).let { PrologueHerCognitionMigration.normalize(it) }
    }

    fun needed(state: HerState): Boolean = state.schemaVersion < HER_PHASE6_SCHEMA_VERSION

    fun migrate(
        state: HerState,
        migrationId: String,
        backupRef: String?,
        startedAt: Long,
        now: Long = System.currentTimeMillis()
    ): HerState {
        check(state.schemaVersion >= HER_PHASE5_SCHEMA_VERSION) {
            "Phase 6 migration requires Schema 7, got ${state.schemaVersion}"
        }
        val normalized = normalize(state)
        val existingRevisionMemoryIds = normalized.memoryRevisions.mapTo(HashSet()) { it.memoryId }
        val baseline = normalized.memories
            .filter { it.id !in existingRevisionMemoryIds }
            .map { memory ->
                memory.toMemoryRevision(
                    HER_MEMORY_REVISION_ACTION_MIGRATION_BASELINE,
                    now,
                    "schema 8 memory governance baseline"
                ).copy(actor = "migration", stateRevision = normalized.stateRevision + 1)
            }
        val audit = HerMigrationAudit(
            id = migrationId,
            kind = HER_MIGRATION_KIND_MEMORY_GOVERNANCE,
            fromSchema = HER_PHASE5_SCHEMA_VERSION,
            toSchema = HER_PHASE6_SCHEMA_VERSION,
            fromLegacyVersion = normalized.legacyMigrationVersion,
            toLegacyVersion = normalized.legacyMigrationVersion,
            status = HER_MIGRATION_STATUS_STATE_COMMITTED,
            backupRef = backupRef,
            startedAt = startedAt,
            completedAt = now,
            counts = "memories=${normalized.memories.size},events=${normalized.events.size},baselineRevisions=${baseline.size}",
            quarantineCount = 0
        )
        return normalized.copy(
            schemaVersion = HER_PHASE6_SCHEMA_VERSION,
            lastMigrationId = migrationId,
            migrationAudits = (normalized.migrationAudits + audit).takeLast(100),
            memoryRevisions = normalized.memoryRevisions + baseline,
            stateRevision = normalized.stateRevision + 1,
            identity = normalized.identity.copy(globalEpoch = normalized.identity.globalEpoch + 1)
        ).markUnavailableCognitionSources()
    }
}

private fun Long?.isNullOrPositive(): Boolean = this != null && this > 0L

private fun nullableString(value: String?): String? = value

private fun nullableList(value: List<String>?): List<String> = value ?: emptyList()
