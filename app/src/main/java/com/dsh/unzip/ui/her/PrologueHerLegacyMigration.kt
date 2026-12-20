package com.dsh.unzip.ui.her

import com.google.gson.GsonBuilder

/**
 * Stage 3A legacy-record migration. It only reads/ builds a candidate State;
 * the caller owns backup, persistence and migration audit.
 */
internal object PrologueHerLegacyMigration {
    private val gson = GsonBuilder().disableHtmlEscaping().create()

    private data class Placement(
        val id: String,
        val scopeId: String? = null,
        val quarantineKind: String? = null,
        val provenance: String = HER_PROVENANCE_UNKNOWN,
        val reason: String? = null
    ) {
        val quarantined: Boolean get() = quarantineKind != null
    }

    private data class ChainResult(
        val scopeId: String? = null,
        val kind: String? = null,
        val reason: String? = null,
        val sourceChannelId: String? = null,
        val sourceConversationId: String? = null
    )

    fun needed(state: HerState): Boolean =
        state.schemaVersion < HER_STAGE3A_SCHEMA_VERSION ||
            state.legacyMigrationVersion < HER_LEGACY_MIGRATION_VERSION ||
            state.examples.isNotEmpty()

    fun migrate(
        input: HerState,
        migrationId: String = newHerId("mig"),
        backupRef: String? = null,
        startedAt: Long = System.currentTimeMillis(),
        now: Long = System.currentTimeMillis(),
        exclusions: List<HerMigrationExclusionAudit> = emptyList()
    ): HerState {
        val excludedKeys = exclusions.flatMap { it.targetRecordKeys }.toSet()
        val missingTarget = exclusions.flatMap { it.targetRecordKeys }.firstOrNull { key ->
            val type = key.substringBefore(':', "")
            val id = key.substringAfter(':', "")
            type.isBlank() || id.isBlank() || !herRecordExistsInState(input, type, id)
        }
        check(missingTarget == null) { "EXCLUSION_TARGET_MISSING:$missingTarget" }
        check(exclusions.all { it.targetSetSha256 == exclusionTargetSetSha256(it.targetRecordKeys) }) {
            "EXCLUSION_TARGET_SET_DIGEST_MISMATCH"
        }
        val state = input.copy(
            messages = input.messages.filterNot { "message:${it.id}" in excludedKeys },
            memories = input.memories.filterNot { "memory:${it.id}" in excludedKeys },
            events = input.events.filterNot { "event:${it.id}" in excludedKeys },
            diaries = input.diaries.filterNot { "diary:${it.id}" in excludedKeys },
            reflections = input.reflections.filterNot { "reflection:${it.id}" in excludedKeys },
            selfVersions = input.selfVersions.filterNot { "selfVersion:${it.id}" in excludedKeys },
            dialogueSamples = input.dialogueSamples.filterNot { "sample:${it.id}" in excludedKeys },
            quarantine = input.quarantine.filterNot { "quarantine:${it.id}" in excludedKeys }
        )
        val identity = state.identity
        val characterId = state.characterInstanceId
        val scopes = identity.scopes
        val channels = identity.channels.associateBy { it.id }
        val localChannel = channels.values.firstOrNull {
            it.characterInstanceId == characterId && it.channelType == HER_CHANNEL_LOCAL
        }
        val localPrivateScope = scopes.firstOrNull {
            it.type == HER_SCOPE_TYPE_PRIVATE &&
                it.ownerUserId == identity.ownerUserId &&
                it.characterInstanceId == characterId
        }
        val quarantined = ArrayList<HerQuarantineRecord>()
        var privateRecordCount = 0
        var groupRecordCount = 0

        fun addQuarantine(
            kind: String,
            originalType: String,
            originalId: String,
            originalJson: String,
            preview: String,
            reason: String,
            originalScopeId: String?,
            sourceChannelId: String?,
            sourceConversationId: String?,
            sourceMessageIds: List<String>,
            provenance: String
        ) {
            val bytes = originalJson.toByteArray(Charsets.UTF_8)
            check(bytes.size.toLong() <= HER_QUARANTINE_RECORD_MAX_BYTES) {
                "QUARANTINE_RECORD_TOO_LARGE:$originalType:$originalId:${bytes.size}"
            }
            quarantined += HerQuarantineRecord(
                kind = kind,
                originalType = originalType,
                originalId = originalId,
                originalJson = originalJson,
                preview = preview.take(2_000),
                originalScopeId = originalScopeId,
                originalSourceChannelId = sourceChannelId,
                originalSourceConversationId = sourceConversationId,
                originalSourceMessageIds = sourceMessageIds,
                reason = reason,
                provenanceStatus = provenance,
                migrationBatchId = migrationId,
                migrationAuditId = migrationId,
                characterInstanceId = characterId,
                createdAt = now,
                originalJsonBytes = bytes.size.toLong(),
                originalJsonSha256 = sha256Hex(bytes)
            )
        }

        fun messagePlacement(message: HerChatMessage): Placement {
            val channel = channels[message.channelId]
            if (channel == null) {
                val kind = if (message.source == "qq") {
                    HER_QUARANTINE_KIND_LEGACY_QQ
                } else {
                    HER_QUARANTINE_KIND_LEGACY
                }
                return Placement(message.id, quarantineKind = kind, reason = "missing_channel")
            }
            if (channel.characterInstanceId != characterId) {
                return Placement(message.id, quarantineKind = HER_QUARANTINE_KIND_LEGACY, reason = "character_mismatch")
            }
            val expectedSource = when (channel.channelType) {
                HER_CHANNEL_LOCAL -> "local"
                HER_CHANNEL_QQ_PRIVATE -> "qq"
                HER_CHANNEL_QQ_GROUP -> "group"
                else -> ""
            }
            if (expectedSource.isNotEmpty() && message.source.isNotBlank() && message.source != expectedSource) {
                return Placement(message.id, quarantineKind = HER_QUARANTINE_KIND_LEGACY, reason = "conflicting_source")
            }
            if (channel.channelType == HER_CHANNEL_QQ_PRIVATE) {
                return Placement(
                    message.id,
                    quarantineKind = HER_QUARANTINE_KIND_LEGACY_QQ,
                    provenance = HER_PROVENANCE_LEGACY_QQ_UNVERIFIED,
                    reason = "legacy_qq_unverified"
                )
            }
            if (channel.channelType == HER_CHANNEL_QQ_GROUP) {
                val groupIdentity = channel.externalAccountId.trim()
                if (groupIdentity.isEmpty()) {
                    return Placement(
                        message.id,
                        quarantineKind = HER_QUARANTINE_KIND_LEGACY,
                        reason = "group_identity_missing"
                    )
                }
                val groupScopes = scopes.filter {
                    it.type == HER_SCOPE_TYPE_GROUP &&
                        it.characterInstanceId == characterId &&
                        it.externalGroupId == groupIdentity
                }
                if (groupScopes.size != 1) {
                    return Placement(
                        message.id,
                        quarantineKind = HER_QUARANTINE_KIND_LEGACY,
                        reason = if (groupScopes.isEmpty()) "missing_group_scope" else "ambiguous_group_scope"
                    )
                }
                val groupScope = groupScopes.single()
                if (message.scopeId.isNotBlank() && message.scopeId != groupScope.id) {
                    return Placement(message.id, quarantineKind = HER_QUARANTINE_KIND_LEGACY, reason = "scope_conflict")
                }
                return Placement(message.id, scopeId = groupScope.id, provenance = HER_PROVENANCE_VERIFIED)
            }
            if (channel.channelType == HER_CHANNEL_LOCAL) {
                val activeLocalBinding = identity.bindings.any {
                    it.channelId == channel.id && it.bindingStatus == HER_BINDING_ACTIVE
                }
                if (!activeLocalBinding || localPrivateScope == null) {
                    return Placement(message.id, quarantineKind = HER_QUARANTINE_KIND_LEGACY, reason = "local_binding_missing")
                }
                if (message.scopeId.isNotBlank() && message.scopeId != localPrivateScope.id) {
                    return Placement(message.id, quarantineKind = HER_QUARANTINE_KIND_LEGACY, reason = "scope_conflict")
                }
                return Placement(message.id, scopeId = localPrivateScope.id, provenance = HER_PROVENANCE_VERIFIED)
            }
            return Placement(message.id, quarantineKind = HER_QUARANTINE_KIND_LEGACY, reason = "unsupported_channel")
        }

        val messagePlacements = state.messages.associate { it.id to messagePlacement(it) }
        val normalMessages = ArrayList<HerChatMessage>()
        state.messages.forEach { message ->
            val placement = messagePlacements.getValue(message.id)
            if (placement.quarantined) {
                addQuarantine(
                    kind = placement.quarantineKind ?: HER_QUARANTINE_KIND_LEGACY,
                    originalType = "message",
                    originalId = message.id,
                    originalJson = gson.toJson(message),
                    preview = message.content,
                    reason = placement.reason ?: "legacy_message",
                    originalScopeId = message.scopeId.takeIf { it.isNotBlank() },
                    sourceChannelId = message.channelId.takeIf { it.isNotBlank() },
                    sourceConversationId = message.conversationId.takeIf { it.isNotBlank() },
                    sourceMessageIds = listOf(message.id),
                    provenance = placement.provenance
                )
            } else {
                normalMessages += message.copy(
                    scopeId = placement.scopeId.orEmpty(),
                    provenanceStatus = placement.provenance
                )
                if (placement.scopeId == localPrivateScope?.id) privateRecordCount++ else groupRecordCount++
            }
        }

        fun messageIds(ids: List<String>): ChainResult {
            if (ids.isEmpty()) return ChainResult(kind = HER_QUARANTINE_KIND_LEGACY, reason = "missing_source")
            val placements = ids.mapNotNull { messagePlacements[it] }
            if (placements.size != ids.size) return ChainResult(kind = HER_QUARANTINE_KIND_LEGACY, reason = "missing_source")
            if (placements.any { it.quarantineKind == HER_QUARANTINE_KIND_LEGACY_QQ }) {
                return ChainResult(kind = HER_QUARANTINE_KIND_LEGACY_QQ, reason = "legacy_qq_unverified")
            }
            if (placements.any { it.quarantined }) return ChainResult(kind = HER_QUARANTINE_KIND_LEGACY, reason = "source_quarantined")
            val scopes = placements.mapNotNull { it.scopeId }.distinct()
            if (scopes.size != 1) return ChainResult(kind = HER_QUARANTINE_KIND_LEGACY, reason = "cross_scope_source")
            val messages = ids.mapNotNull { id -> state.messages.firstOrNull { it.id == id } }
            val channels = messages.map { it.channelId }.filter { it.isNotBlank() }.distinct()
            val conversations = messages.map { it.conversationId }.filter { it.isNotBlank() }.distinct()
            return ChainResult(
                scopeId = scopes.single(),
                sourceChannelId = channels.singleOrNull(),
                sourceConversationId = conversations.singleOrNull()
            )
        }

        fun sourceIds(legacyId: String?, list: List<String>): List<String> =
            (listOfNotNull(legacyId) + list).map { it.trim() }.filter { it.isNotBlank() }.distinct()

        val memoryPlacements = LinkedHashMap<String, Placement>()
        val normalMemories = ArrayList<HerMemory>()
        state.memories.forEach { memory ->
            val chain = messageIds(sourceIds(memory.sourceMessageId, memory.sourceMessageIds))
            if (chain.kind != null || chain.scopeId == null) {
                addQuarantine(
                    kind = chain.kind ?: HER_QUARANTINE_KIND_LEGACY,
                    originalType = "memory",
                    originalId = memory.id,
                    originalJson = gson.toJson(memory),
                    preview = memory.content,
                    reason = chain.reason ?: "legacy_memory",
                    originalScopeId = memory.scopeId.takeIf { it.isNotBlank() },
                    sourceChannelId = memory.sourceChannelId.takeIf { it.isNotBlank() },
                    sourceConversationId = memory.sourceConversationId.takeIf { it.isNotBlank() },
                    sourceMessageIds = sourceIds(memory.sourceMessageId, memory.sourceMessageIds),
                    provenance = HER_PROVENANCE_QUARANTINED
                )
                memoryPlacements[memory.id] = Placement(memory.id, quarantineKind = chain.kind ?: HER_QUARANTINE_KIND_LEGACY)
            } else {
                val targetScope = chain.scopeId
                normalMemories += memory.copy(
                    scopeId = targetScope,
                    provenanceStatus = HER_PROVENANCE_APPROXIMATE,
                    sourceChannelId = chain.sourceChannelId.orEmpty(),
                    sourceConversationId = chain.sourceConversationId.orEmpty()
                )
                memoryPlacements[memory.id] = Placement(memory.id, scopeId = targetScope, provenance = HER_PROVENANCE_APPROXIMATE)
                if (targetScope == localPrivateScope?.id) privateRecordCount++ else groupRecordCount++
            }
        }

        val eventPlacements = LinkedHashMap<String, Placement>()
        val normalEvents = ArrayList<HerEvent>()
        state.events.forEach { event ->
            val chain = messageIds(sourceIds(event.sourceMessageId, event.sourceMessageIds))
            if (chain.kind != null || chain.scopeId == null) {
                addQuarantine(
                    kind = chain.kind ?: HER_QUARANTINE_KIND_LEGACY,
                    originalType = "event",
                    originalId = event.id,
                    originalJson = gson.toJson(event),
                    preview = event.summary,
                    reason = chain.reason ?: "legacy_event",
                    originalScopeId = event.scopeId.takeIf { it.isNotBlank() },
                    sourceChannelId = event.sourceChannelId.takeIf { it.isNotBlank() },
                    sourceConversationId = event.sourceConversationId.takeIf { it.isNotBlank() },
                    sourceMessageIds = sourceIds(event.sourceMessageId, event.sourceMessageIds),
                    provenance = HER_PROVENANCE_QUARANTINED
                )
                eventPlacements[event.id] = Placement(event.id, quarantineKind = chain.kind ?: HER_QUARANTINE_KIND_LEGACY)
            } else {
                val targetScope = chain.scopeId
                normalEvents += event.copy(
                    scopeId = targetScope,
                    provenanceStatus = HER_PROVENANCE_APPROXIMATE,
                    sourceChannelId = chain.sourceChannelId.orEmpty(),
                    sourceConversationId = chain.sourceConversationId.orEmpty()
                )
                eventPlacements[event.id] = Placement(event.id, scopeId = targetScope, provenance = HER_PROVENANCE_APPROXIMATE)
                if (targetScope == localPrivateScope?.id) privateRecordCount++ else groupRecordCount++
            }
        }

        fun memoryEventChain(memoryIds: List<String>, eventIds: List<String>): ChainResult {
            val ids = memoryIds.map { "memory" to it } + eventIds.map { "event" to it }
            if (ids.isEmpty()) return ChainResult(kind = HER_QUARANTINE_KIND_LEGACY, reason = "missing_source")
            val placements = ids.mapNotNull { (type, id) ->
                if (type == "memory") memoryPlacements[id] else eventPlacements[id]
            }
            if (placements.size != ids.size) return ChainResult(kind = HER_QUARANTINE_KIND_LEGACY, reason = "missing_source")
            if (placements.any { it.quarantineKind == HER_QUARANTINE_KIND_LEGACY_QQ }) {
                return ChainResult(kind = HER_QUARANTINE_KIND_LEGACY_QQ, reason = "legacy_qq_unverified")
            }
            if (placements.any { it.quarantined }) return ChainResult(kind = HER_QUARANTINE_KIND_LEGACY, reason = "source_quarantined")
            val scopes = placements.mapNotNull { it.scopeId }.distinct()
            if (scopes.size != 1 || scopes.single() != localPrivateScope?.id) {
                return ChainResult(kind = HER_QUARANTINE_KIND_LEGACY, reason = "cross_scope_source")
            }
            return ChainResult(scopeId = scopes.single())
        }

        val normalDiaries = ArrayList<HerDiary>()
        val privateScopeId = localPrivateScope?.id
        state.diaries.forEach { diary ->
            val chain = messageIds(diary.sourceMessageIds)
            if (chain.kind != null || privateScopeId == null || chain.scopeId != privateScopeId) {
                addQuarantine(
                    kind = chain.kind ?: HER_QUARANTINE_KIND_LEGACY,
                    originalType = "diary",
                    originalId = diary.id,
                    originalJson = gson.toJson(diary),
                    preview = diary.content,
                    reason = chain.reason ?: "diary_source_not_private",
                    originalScopeId = diary.scopeId.takeIf { it.isNotBlank() },
                    sourceChannelId = diary.sourceChannelId.takeIf { it.isNotBlank() },
                    sourceConversationId = diary.sourceConversationId.takeIf { it.isNotBlank() },
                    sourceMessageIds = diary.sourceMessageIds,
                    provenance = HER_PROVENANCE_QUARANTINED
                )
            } else {
                normalDiaries += diary.copy(
                    scopeId = privateScopeId,
                    provenanceStatus = HER_PROVENANCE_APPROXIMATE,
                    sourceChannelId = chain.sourceChannelId.orEmpty(),
                    sourceConversationId = chain.sourceConversationId.orEmpty()
                )
                privateRecordCount++
            }
        }

        val normalReflections = ArrayList<HerReflection>()
        state.reflections.forEach { reflection ->
            val chain = memoryEventChain(reflection.sourceMemoryIds, reflection.sourceEventIds)
            if (chain.kind != null || chain.scopeId == null) {
                addQuarantine(
                    kind = chain.kind ?: HER_QUARANTINE_KIND_LEGACY,
                    originalType = "reflection",
                    originalId = reflection.id,
                    originalJson = gson.toJson(reflection),
                    preview = reflection.content,
                    reason = chain.reason ?: "reflection_source_not_private",
                    originalScopeId = reflection.scopeId.takeIf { it.isNotBlank() },
                    sourceChannelId = reflection.sourceChannelIds.firstOrNull(),
                    sourceConversationId = null,
                    sourceMessageIds = reflection.sourceMemoryIds + reflection.sourceEventIds,
                    provenance = HER_PROVENANCE_QUARANTINED
                )
            } else {
                normalReflections += reflection.copy(
                    scopeId = localPrivateScope?.id.orEmpty(),
                    provenanceStatus = HER_PROVENANCE_APPROXIMATE
                )
                privateRecordCount++
            }
        }

        val normalSelfVersions = ArrayList<HerSelfVersion>()
        state.selfVersions.forEach { self ->
            val chain = memoryEventChain(self.sourceMemoryIds, self.sourceEventIds)
            if (chain.kind != null || chain.scopeId == null) {
                addQuarantine(
                    kind = chain.kind ?: HER_QUARANTINE_KIND_LEGACY,
                    originalType = "selfVersion",
                    originalId = self.id,
                    originalJson = gson.toJson(self),
                    preview = self.content,
                    reason = chain.reason ?: "self_source_not_private",
                    originalScopeId = self.scopeId.takeIf { it.isNotBlank() },
                    sourceChannelId = null,
                    sourceConversationId = null,
                    sourceMessageIds = self.sourceMemoryIds + self.sourceEventIds,
                    provenance = HER_PROVENANCE_QUARANTINED
                )
            } else {
                normalSelfVersions += self.copy(
                    scopeId = localPrivateScope?.id.orEmpty(),
                    provenanceStatus = HER_PROVENANCE_APPROXIMATE
                )
                privateRecordCount++
            }
        }

        val normalSamples = ArrayList<HerDialogueSample>()
        state.dialogueSamples.forEach { sample ->
            if (sample.sampleClass == HER_SAMPLE_CLASS_QUARANTINE) {
                addQuarantine(
                    kind = HER_QUARANTINE_KIND_LEGACY,
                    originalType = "sample",
                    originalId = sample.id,
                    originalJson = gson.toJson(sample),
                    preview = sample.userText + " / " + sample.herText,
                    reason = "sample_quarantine",
                    originalScopeId = sample.scopeId.takeIf { it.isNotBlank() },
                    sourceChannelId = null,
                    sourceConversationId = null,
                    sourceMessageIds = emptyList(),
                    provenance = HER_PROVENANCE_QUARANTINED
                )
            } else {
                // Existing samples need explicit classification/review before injection.
                normalSamples += sample.copy(
                    scopeId = "",
                    sampleClass = HER_SAMPLE_CLASS_UNKNOWN,
                    reviewStatus = "candidate",
                    provenanceStatus = HER_PROVENANCE_UNKNOWN,
                    characterInstanceId = characterId
                )
            }
        }

        if (quarantined.size > HER_QUARANTINE_BATCH_MAX_RECORDS) {
            error("QUARANTINE_BATCH_TOO_MANY_RECORDS:${quarantined.size}")
        }
        val quarantineBytes = quarantined.sumOf { it.originalJsonBytes }
        if (quarantineBytes > HER_QUARANTINE_BATCH_MAX_BYTES) {
            error("QUARANTINE_BATCH_TOO_LARGE:$quarantineBytes")
        }
        val totalBytes = (state.quarantine + quarantined).sumOf { it.originalJsonBytes }
        if (totalBytes > HER_QUARANTINE_TOTAL_MAX_BYTES ||
            state.quarantine.size + quarantined.size > HER_QUARANTINE_TOTAL_MAX_RECORDS
        ) {
            error("QUARANTINE_TOTAL_CAPACITY_EXCEEDED:$totalBytes")
        }

        val audit = HerMigrationAudit(
            id = migrationId,
            fromSchema = state.schemaVersion,
            toSchema = HER_STAGE3A_SCHEMA_VERSION,
            fromLegacyVersion = state.legacyMigrationVersion,
            toLegacyVersion = HER_LEGACY_MIGRATION_VERSION,
            status = HER_MIGRATION_STATUS_STATE_COMMITTED,
            backupRef = backupRef,
            startedAt = startedAt,
            completedAt = now,
            counts = "private=$privateRecordCount,group=$groupRecordCount,quarantine=${quarantined.size}",
            quarantineCount = quarantined.size,
            exclusionIds = exclusions.map { it.exclusionId },
            excludedTargetSetSha256 = exclusions.takeIf { it.isNotEmpty() }?.let {
                exclusionTargetSetSha256(it.flatMap { audit -> audit.targetRecordKeys })
            }
        )

        return state.copy(
            schemaVersion = HER_STAGE3A_SCHEMA_VERSION,
            legacyMigrationVersion = HER_LEGACY_MIGRATION_VERSION,
            lastMigrationId = migrationId,
            migrationAudits = (state.migrationAudits + audit).takeLast(100),
            quarantine = state.quarantine + quarantined,
            messages = normalMessages,
            memories = normalMemories,
            events = normalEvents,
            diaries = normalDiaries,
            reflections = normalReflections,
            selfVersions = normalSelfVersions,
            dialogueSamples = normalSamples,
            stateRevision = state.stateRevision + 1,
            identity = state.identity.copy(globalEpoch = state.identity.globalEpoch + 1)
        )
    }
}
