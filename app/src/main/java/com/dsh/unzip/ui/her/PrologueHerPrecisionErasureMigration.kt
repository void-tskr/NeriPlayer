package com.dsh.unzip.ui.her

/**
 * Schema 9 -> 10 (1.7.0-precise). Existing 1.7 cognition data is never given
 * fabricated source IDs: only explicitly present, same-Scope-resolvable
 * message/memory/event anchors become verified evidence. Every other existing
 * derived target is recorded as legacy-unverified and is conservatively
 * cleared (audited downgrade) on the first Scope-local erasure.
 */
internal object PrologueHerPrecisionErasureMigration {
    fun normalize(state: HerState): HerState = PrologueHerCognition.normalize(state)

    fun migrate(
        state: HerState,
        migrationId: String,
        backupRef: String?,
        startedAt: Long,
        now: Long = System.currentTimeMillis()
    ): HerState {
        check(state.schemaVersion == HER_COGNITION_MIGRATION_SCHEMA_VERSION) {
            "Precision erasure migration requires Schema 9, got ${state.schemaVersion}"
        }
        var verifiedLinks = 0
        var droppedLinks = 0
        var legacyCount = 0
        val scopes = LinkedHashMap<String, HerCognitionScopeState>()
        for ((scopeId, raw) in state.cognition.scopes) {
            val id = scopeId.trim()
            if (id.isBlank()) continue
            val scope = PrologueHerCognitionEngine.normalizeScope(raw.copy(scopeId = id))
            val evidence = ArrayList<HerCognitionEvidence>()
            val legacy = ArrayList<String>()
            val keptLinks = ArrayList<HerEmotionMemoryLink>()
            for (link in scope.memoryLinks) {
                val anchors = validateLinkAnchors(state, id, link)
                if (anchors.isEmpty()) {
                    droppedLinks++
                    continue
                }
                val messageAnchor = anchors.filter { it.kind == HER_PROV_MESSAGE }
                val memoryIds = anchors.filter { it.kind == HER_PROV_MEMORY }.map { it.id }.distinct()
                val eventIds = anchors.filter { it.kind == HER_PROV_EVENT }.map { it.id }.distinct()
                val fixedLink = link.copy(
                    sourceMessageId = messageAnchor.firstOrNull()?.id,
                    memoryIds = memoryIds,
                    eventIds = eventIds
                )
                keptLinks += fixedLink
                val contribution = LinkedHashMap<String, Float>()
                for ((name, value) in fixedLink.dims) contribution["d:$name"] = value
                contribution["intensity"] = fixedLink.intensity
                contribution["confidence"] = fixedLink.confidence
                val sourceKey = messageAnchor.firstOrNull()?.id
                    ?: memoryIds.firstOrNull()
                    ?: eventIds.firstOrNull()
                    ?: continue
                evidence += HerCognitionEvidence(
                    id = "legacy-evidence:$id:EMOTION_LINK:${link.id}",
                    targetType = HER_PROV_EMOTION_LINK,
                    targetId = link.id,
                    sourceKey = sourceKey,
                    anchors = anchors,
                    verified = true,
                    contribution = contribution,
                    text = "",
                    dependsOn = emptyList(),
                    recordedAt = link.updatedAt
                )
                verifiedLinks++
            }
            // Existing non-link derived state has no reliable source identity.
            scope.psyche.cares.forEach { legacy += PrologueHerProvenance.targetKey(HER_PROV_CARE, PrologueHerProvenance.careTargetId(it.text)) }
            scope.psyche.habits.keys.forEach { legacy += PrologueHerProvenance.targetKey(HER_PROV_HABIT, it) }
            scope.selfModel.predictions.forEach { legacy += PrologueHerProvenance.targetKey(HER_PROV_PREDICTION, it.id) }
            scope.selfModel.conflicts.forEach {
                legacy += PrologueHerProvenance.targetKey(HER_PROV_CONFLICT, PrologueHerProvenance.conflictTargetId(it))
            }
            scope.selfModel.agency.keys.forEach { legacy += PrologueHerProvenance.targetKey(HER_PROV_AGENCY, it) }
            scope.selfModel.agencyLog.forEach {
                legacy += PrologueHerProvenance.targetKey(HER_PROV_AGENCY_LOG, PrologueHerProvenance.agencyLogTargetId(it))
            }
            scope.psyche.usedActs.keys.forEach { legacy += PrologueHerProvenance.targetKey(HER_PROV_USED_ACT, it) }
            if (scope.selfModel.knowledge.count > 0 || scope.selfModel.knowledge.bias != 0f ||
                scope.selfModel.knowledge.lastText.isNotBlank()
            ) legacy += PrologueHerProvenance.targetKey(HER_PROV_KNOWLEDGE, "knowledge")
            scope.selfModel.calibration.keys.forEach { legacy += PrologueHerProvenance.targetKey(HER_PROV_CALIBRATION, it) }
            val ruminationId = scope.emotion.ruminationId
            if (ruminationId != null) {
                val linkEvidence = evidence.filter {
                    it.targetType == HER_PROV_EMOTION_LINK && it.targetId == ruminationId
                }
                if (linkEvidence.isNotEmpty()) {
                    evidence += HerCognitionEvidence(
                        id = "legacy-evidence:$id:RUMINATION:$ruminationId",
                        targetType = HER_PROV_RUMINATION,
                        targetId = ruminationId,
                        sourceKey = "dep:${PrologueHerProvenance.targetKey(HER_PROV_EMOTION_LINK, ruminationId)}",
                        anchors = linkEvidence.flatMap { it.anchors }.distinct(),
                        verified = true,
                        contribution = emptyMap(),
                        text = "",
                        dependsOn = listOf(PrologueHerProvenance.targetKey(HER_PROV_EMOTION_LINK, ruminationId)),
                        recordedAt = scope.updatedAt
                    )
                } else {
                    legacy += PrologueHerProvenance.targetKey(HER_PROV_RUMINATION, ruminationId)
                }
            }
            legacyCount += legacy.distinct().size
            val capacity = PrologueHerProvenance.governEvidenceCapacity(
                evidence, emptyList(), emptyList()
            )
            scopes[id] = scope.copy(
                memoryLinks = keptLinks.takeLast(PrologueHerCognitionEngine.MAX_LINKS),
                provenance = HerCognitionProvenance(
                    schemaVersion = HER_PROVENANCE_SCHEMA_VERSION,
                    evidence = capacity.evidence,
                    legacyUnverifiedTargets = legacy.distinct().take(400),
                    incompleteTargets = capacity.incompleteTargets,
                    pendingIncompleteTargets = capacity.pendingIncompleteTargets,
                    erasureAudits = scope.provenance.erasureAudits.takeLast(30)
                )
            )
        }
        val audit = HerMigrationAudit(
            id = migrationId,
            kind = HER_MIGRATION_KIND_COGNITION_PROVENANCE,
            fromSchema = HER_COGNITION_MIGRATION_SCHEMA_VERSION,
            toSchema = HER_COGNITION_PROVENANCE_SCHEMA_VERSION,
            fromLegacyVersion = state.legacyMigrationVersion,
            toLegacyVersion = state.legacyMigrationVersion,
            status = HER_MIGRATION_STATUS_STATE_COMMITTED,
            backupRef = backupRef,
            startedAt = startedAt,
            completedAt = now,
            counts = "scopes=${scopes.size},verifiedLinks=$verifiedLinks,droppedLinks=$droppedLinks,legacyUnverified=$legacyCount",
            quarantineCount = 0
        )
        val migrated = state.copy(
            schemaVersion = HER_COGNITION_PROVENANCE_SCHEMA_VERSION,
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
        return normalize(migrated).markUnavailableCognitionSources()
    }

    private fun validateLinkAnchors(
        state: HerState, scopeId: String, link: HerEmotionMemoryLink
    ): List<HerCognitionSourceRef> {
        val refs = ArrayList<HerCognitionSourceRef>()
        val source = link.sourceMessageId?.trim()?.takeIf { it.isNotBlank() }
        if (source != null) {
            val message = state.messages.firstOrNull { it.id == source && it.scopeId == scopeId }
            val validMessage = message != null && message.content != "[已删除]" &&
                message.provenanceStatus != HER_PROVENANCE_QUARANTINED
            val referenced = state.memories.any {
                it.scopeId == scopeId && it.lifecycle != HER_MEMORY_LIFECYCLE_REVOKED &&
                    (it.sourceMessageId == source || it.sourceMessageIds.contains(source))
            } || state.events.any {
                it.scopeId == scopeId && it.lifecycle != HER_MEMORY_LIFECYCLE_REVOKED &&
                    (it.sourceMessageId == source || it.sourceMessageIds.contains(source))
            }
            if (validMessage || referenced) refs += HerCognitionSourceRef(HER_PROV_MESSAGE, source)
        }
        for (memoryId in link.memoryIds.distinct()) {
            val memory = state.memories.firstOrNull { it.id == memoryId && it.scopeId == scopeId } ?: continue
            if (memory.lifecycle == HER_MEMORY_LIFECYCLE_REVOKED ||
                memory.lifecycle == HER_MEMORY_LIFECYCLE_EXPIRED
            ) continue
            refs += HerCognitionSourceRef(HER_PROV_MEMORY, memoryId)
        }
        for (eventId in link.eventIds.distinct()) {
            val event = state.events.firstOrNull { it.id == eventId && it.scopeId == scopeId } ?: continue
            if (event.lifecycle == HER_MEMORY_LIFECYCLE_REVOKED) continue
            refs += HerCognitionSourceRef(HER_PROV_EVENT, eventId)
        }
        return refs.distinct()
    }
}
