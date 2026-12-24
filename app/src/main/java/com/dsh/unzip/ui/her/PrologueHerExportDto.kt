package com.dsh.unzip.ui.her

internal const val HER_EXPORT_FORMAT = "prologue-her-export"
/** v5: stable message IDs, one-to-one source Scope mapping, governed memory fields. */
/** v6: full MemoryEvidence/Proposal/EventRevision round-trip and source reference structure. */
internal const val HER_EXPORT_VERSION = 6
internal const val HER_EXPORT_SCOPE_MAPPING_VERSION = 5
internal const val HER_EXPORT_GOVERNANCE_VERSION = 6

internal data class HerExportFile(
    val format: String = HER_EXPORT_FORMAT,
    val exportVersion: Int = HER_EXPORT_VERSION,
    val sourceSchemaVersion: Int = HER_SCHEMA_VERSION,
    val sourceLegacyMigrationVersion: Int = HER_LEGACY_MIGRATION_VERSION,
    val exportedAt: Long = System.currentTimeMillis(),
    val data: HerExportData
)

internal data class HerExportScope(
    val id: String,
    /** character / private / group; no bindings, channels, credentials or owner identifiers. */
    val type: String
)

internal data class HerExportData(
    val persona: HerPersona = HerPersona(),
    val scopes: List<HerExportScope>? = null,
    val messages: List<HerExportMessage> = emptyList(),
    val memories: List<HerExportMemory> = emptyList(),
    val memoryRevisions: List<HerExportMemoryRevision>? = null,
    val events: List<HerExportEvent> = emptyList(),
    val memoryProposals: List<HerExportMemoryProposal>? = null,
    val memoryEvidences: List<HerExportMemoryEvidence>? = null,
    val eventRevisions: List<HerExportEventRevision>? = null,
    val diaries: List<HerExportDiary> = emptyList(),
    val reflections: List<HerExportReflection> = emptyList(),
    val selfVersions: List<HerExportSelfVersion> = emptyList(),
    val dialogueSamples: List<HerExportSample> = emptyList(),
    val evaluationSamples: List<HerExportSample> = emptyList(),
    val settings: HerExportSettings = HerExportSettings(),
    val dynamicState: HerDynamicState = HerDynamicState()
)

internal data class HerExportMessage(
    val id: String? = null,
    val role: String,
    val content: String,
    val createdAt: Long,
    val proactive: Boolean,
    val scopeId: String? = null
)

internal data class HerExportSourceRef(
    val messageId: String,
    val channelId: String = "",
    val conversationId: String = ""
)

internal data class HerExportMemory(
    val id: String? = null,
    val kind: String,
    val content: String,
    val importance: Int,
    val occurredAt: Long? = null,
    val confidence: Float,
    val userConfirmed: Boolean,
    val createdAt: Long,
    val updatedAt: Long,
    val scopeId: String? = null,
    val sourceMessageIds: List<String>? = null,
    val sourceChannelId: String? = null,
    val sourceConversationId: String? = null,
    val extractedAt: Long? = null,
    val revokedAt: Long? = null,
    val supersededBy: String? = null,
    val provenanceStatus: String = HER_PROVENANCE_UNKNOWN,
    val layer: String? = null,
    val lifecycle: String? = null,
    val sourceNature: String? = null,
    val layerOrigin: String? = null,
    val lifecycleChangedAt: Long? = null,
    val validUntil: Long? = null,
    val archivedAt: Long? = null,
    val contentHash: String? = null,
    val normalizedKey: String? = null,
    val memoryVersion: Int = 1,
    val mergedFromIds: List<String>? = null,
    val sourceMessageId: String? = null,
    val sources: List<HerExportSourceRef>? = null,
    val proposalId: String? = null,
    val conflictGroupId: String? = null
)

internal data class HerExportMemoryRevision(
    val id: String? = null,
    val memoryId: String,
    val scopeId: String? = null,
    val action: String = HER_MEMORY_REVISION_ACTION_CREATE,
    val content: String = "",
    val kind: String = "fact",
    val importance: Int = 3,
    val sourceMessageId: String? = null,
    val sourceMessageIds: List<String>? = null,
    val sourceChannelId: String? = null,
    val sourceConversationId: String? = null,
    val occurredAt: Long? = null,
    val extractedAt: Long? = null,
    val provenanceStatus: String = HER_PROVENANCE_UNKNOWN,
    val confidence: Float = 1f,
    val userConfirmed: Boolean = false,
    val revokedAt: Long? = null,
    val supersededBy: String? = null,
    val reason: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val actor: String? = null,
    val proposalId: String? = null,
    val sources: List<HerExportSourceRef>? = null
)

internal data class HerExportEvent(
    val id: String? = null,
    val scopeId: String? = null,
    val occurredAt: Long? = null,
    val summary: String,
    val importance: Int,
    val createdAt: Long,
    val updatedAt: Long,
    val sourceMessageId: String? = null,
    val sourceMessageIds: List<String>? = null,
    val extractedAt: Long? = null,
    val provenanceStatus: String? = null,
    val lifecycle: String? = null,
    val sourceNature: String? = null,
    val userConfirmed: Boolean = false,
    val revokedAt: Long? = null,
    val supersededBy: String? = null,
    val contentHash: String? = null,
    val sourceChannelId: String? = null,
    val sourceConversationId: String? = null,
    val sources: List<HerExportSourceRef>? = null,
    val proposalId: String? = null,
    val updatedByRevision: Int = 0
)

internal data class HerExportMemoryEvidence(
    val id: String? = null,
    val sourceId: String = "",
    val scopeId: String = "",
    val channelId: String = "",
    val conversationId: String = "",
    val role: String = "",
    val occurredAt: Long = 0L,
    val contentHash: String = "",
    val excerpt: String = "",
    val memoryIds: List<String>? = null,
    val eventIds: List<String>? = null,
    val createdAt: Long = 0L
)

internal data class HerExportMemoryProposal(
    val id: String? = null,
    val scopeId: String = "",
    val taskId: String? = null,
    val idempotencyKey: String = "",
    val targetType: String = HER_MEMORY_TARGET_MEMORY,
    val targetMemoryId: String? = null,
    val operation: String = HER_MEMORY_PROPOSAL_OP_CREATE,
    val layer: String = HER_MEMORY_LAYER_L1,
    val kind: String = "fact",
    val content: String = "",
    val summary: String = "",
    val sourceNature: String = HER_MEMORY_SOURCE_MODEL_INFERENCE,
    val sourceMessageId: String? = null,
    val sourceMessageIds: List<String>? = null,
    val sourceEventIds: List<String>? = null,
    val sourceChannelId: String = "",
    val sourceConversationId: String = "",
    val sources: List<HerExportSourceRef>? = null,
    val occurredAt: Long? = null,
    val extractedAt: Long? = null,
    val validUntil: Long? = null,
    val importance: Int = 3,
    val confidence: Float = 0f,
    val userConfirmedCandidate: Boolean = false,
    val baseMemoryVersion: Int? = null,
    val baseInputRevision: Long = 0L,
    val governanceStatus: String = HER_MEMORY_PROPOSAL_STATUS_PENDING,
    val rejectionReason: String = "",
    val createdBy: String = "model",
    val createdAt: Long = System.currentTimeMillis(),
    val decidedAt: Long? = null,
    val decidedBy: String = "",
    val contentHash: String = "",
    val normalizedKey: String = "",
    val conflictWithIds: List<String>? = null,
    val evidenceMemoryIds: List<String>? = null,
    val evidenceSummary: String = "",
    val expiresAt: Long? = null
)

internal data class HerExportEventRevision(
    val id: String? = null,
    val eventId: String,
    val scopeId: String? = null,
    val action: String = HER_MEMORY_REVISION_ACTION_EVENT_CREATE,
    val summary: String = "",
    val importance: Int = 3,
    val occurredAt: Long? = null,
    val sourceMessageIds: List<String>? = null,
    val sources: List<HerExportSourceRef>? = null,
    val provenanceStatus: String = HER_PROVENANCE_UNKNOWN,
    val userConfirmed: Boolean = false,
    val sourceNature: String = HER_MEMORY_SOURCE_MODEL_INFERENCE,
    val lifecycle: String = HER_MEMORY_LIFECYCLE_ACTIVE,
    val revokedAt: Long? = null,
    val reason: String = "",
    val createdAt: Long = System.currentTimeMillis()
)

internal data class HerExportDiary(
    val id: String? = null,
    val scopeId: String? = null,
    val date: String,
    val content: String,
    val createdAt: Long,
    val updatedAt: Long,
    val sourceMessageIds: List<String>? = null
)

internal data class HerExportReflection(
    val id: String? = null,
    val scopeId: String? = null,
    val periodStart: Long,
    val periodEnd: Long,
    val content: String,
    val createdAt: Long,
    val sourceMemoryIds: List<String>? = null,
    val sourceEventIds: List<String>? = null
)

internal data class HerExportSelfVersion(
    val id: String? = null,
    val scopeId: String? = null,
    val content: String,
    val note: String,
    val createdAt: Long,
    val sourceMemoryIds: List<String>? = null,
    val sourceEventIds: List<String>? = null,
    val sourceMessageIds: List<String>? = null,
    val sourceDiaryId: String? = null
)

internal data class HerExportSample(
    val userText: String,
    val herText: String,
    val tags: List<String>,
    val starred: Boolean,
    val createdAt: Long,
    val scenario: String,
    val mood: String,
    val relationStage: String,
    val intensity: Int,
    val targetLength: Int,
    val behavior: String,
    val rarity: Int
)

internal data class HerExportSettings(
    val cloud: HerCloudConfig = HerCloudConfig(),
    val activeEnabled: Boolean = false,
    val activeIntervalMinutes: Int = 360,
    val activeDailyLimit: Int = 2,
    val activeQuietStart: Int = 23,
    val activeQuietEnd: Int = 7,
    val backgroundEnabled: Boolean = false
)

internal object PrologueHerExportMapper {
    fun toExport(state: HerState): HerExportFile {
        val settings = state.settings
        val knownScopes = state.identity.scopes.map { HerExportScope(it.id, it.type) }
        return HerExportFile(
            exportedAt = System.currentTimeMillis(),
            sourceSchemaVersion = state.schemaVersion,
            data = HerExportData(
                persona = state.persona,
                scopes = knownScopes,
                messages = state.messages.filter {
                    PrologueHerMotivationEngine.isVisibleChatMessage(it.deliveryStatus)
                }.map {
                    HerExportMessage(
                        id = it.id,
                        role = it.role,
                        content = it.content,
                        createdAt = it.createdAt,
                        proactive = it.proactive,
                        scopeId = it.scopeId
                    )
                },
                memories = state.memories.map {
                    HerExportMemory(
                        id = it.id,
                        kind = it.kind,
                        content = it.content,
                        importance = it.importance,
                        occurredAt = it.occurredAt,
                        confidence = it.confidence,
                        userConfirmed = it.userConfirmed,
                        createdAt = it.createdAt,
                        updatedAt = it.updatedAt,
                        scopeId = it.scopeId,
                        sourceMessageIds = it.sourceMessageIds,
                        sourceChannelId = it.sourceChannelId,
                        sourceConversationId = it.sourceConversationId,
                        extractedAt = it.extractedAt,
                        revokedAt = it.revokedAt,
                        supersededBy = it.supersededBy,
                        provenanceStatus = it.provenanceStatus,
                        layer = it.layer,
                        lifecycle = it.lifecycle,
                        sourceNature = it.sourceNature,
                        layerOrigin = it.layerOrigin,
                        lifecycleChangedAt = it.lifecycleChangedAt,
                        validUntil = it.validUntil,
                        archivedAt = it.archivedAt,
                        contentHash = it.contentHash,
                        normalizedKey = it.normalizedKey,
                        memoryVersion = it.memoryVersion,
                        mergedFromIds = it.mergedFromIds,
                        sourceMessageId = it.sourceMessageId,
                        sources = it.sources.map { ref ->
                            HerExportSourceRef(ref.messageId, ref.channelId, ref.conversationId)
                        },
                        proposalId = it.proposalId,
                        conflictGroupId = it.conflictGroupId
                    )
                },
                memoryRevisions = state.memoryRevisions
                    .filter { revision -> state.memories.any { it.id == revision.memoryId } }
                    .map { revision ->
                        HerExportMemoryRevision(
                            id = revision.id,
                            memoryId = revision.memoryId,
                            scopeId = revision.scopeId,
                            action = revision.action,
                            content = revision.content,
                            kind = revision.kind,
                            importance = revision.importance,
                            sourceMessageId = revision.sourceMessageId,
                            sourceMessageIds = revision.sourceMessageIds,
                            sourceChannelId = revision.sourceChannelId,
                            sourceConversationId = revision.sourceConversationId,
                            occurredAt = revision.occurredAt,
                            extractedAt = revision.extractedAt,
                            provenanceStatus = revision.provenanceStatus,
                            confidence = revision.confidence,
                            userConfirmed = revision.userConfirmed,
                            revokedAt = revision.revokedAt,
                            supersededBy = revision.supersededBy,
                            reason = revision.reason,
                            createdAt = revision.createdAt,
                            actor = revision.actor,
                            proposalId = revision.proposalId,
                            sources = revision.sources.map { ref ->
                                HerExportSourceRef(ref.messageId, ref.channelId, ref.conversationId)
                            }
                        )
                    },
                events = state.events.map {
                    HerExportEvent(
                        id = it.id,
                        scopeId = it.scopeId,
                        occurredAt = it.occurredAt,
                        summary = it.summary,
                        importance = it.importance,
                        createdAt = it.createdAt,
                        updatedAt = it.updatedAt,
                        sourceMessageId = it.sourceMessageId,
                        sourceMessageIds = it.sourceMessageIds,
                        extractedAt = it.extractedAt,
                        provenanceStatus = it.provenanceStatus,
                        lifecycle = it.lifecycle,
                        sourceNature = it.sourceNature,
                        userConfirmed = it.userConfirmed,
                        revokedAt = it.revokedAt,
                        supersededBy = it.supersededBy,
                        contentHash = it.contentHash,
                        sourceChannelId = it.sourceChannelId,
                        sourceConversationId = it.sourceConversationId,
                        sources = it.sources.map { ref ->
                            HerExportSourceRef(ref.messageId, ref.channelId, ref.conversationId)
                        },
                        proposalId = it.proposalId,
                        updatedByRevision = it.updatedByRevision
                    )
                },
                memoryProposals = state.memoryProposals.map { proposal ->
                    HerExportMemoryProposal(
                        id = proposal.id,
                        scopeId = proposal.scopeId,
                        taskId = proposal.taskId,
                        idempotencyKey = proposal.idempotencyKey,
                        targetType = proposal.targetType,
                        targetMemoryId = proposal.targetMemoryId,
                        operation = proposal.operation,
                        layer = proposal.layer,
                        kind = proposal.kind,
                        content = proposal.content,
                        summary = proposal.summary,
                        sourceNature = proposal.sourceNature,
                        sourceMessageId = proposal.sourceMessageId,
                        sourceMessageIds = proposal.sourceMessageIds,
                        sourceEventIds = proposal.sourceEventIds,
                        sourceChannelId = proposal.sourceChannelId,
                        sourceConversationId = proposal.sourceConversationId,
                        sources = proposal.sources.map { ref ->
                            HerExportSourceRef(ref.messageId, ref.channelId, ref.conversationId)
                        },
                        occurredAt = proposal.occurredAt,
                        extractedAt = proposal.extractedAt,
                        validUntil = proposal.validUntil,
                        importance = proposal.importance,
                        confidence = proposal.confidence,
                        userConfirmedCandidate = proposal.userConfirmedCandidate,
                        baseMemoryVersion = proposal.baseMemoryVersion,
                        baseInputRevision = proposal.baseInputRevision,
                        governanceStatus = proposal.governanceStatus,
                        rejectionReason = proposal.rejectionReason,
                        createdBy = proposal.createdBy,
                        createdAt = proposal.createdAt,
                        decidedAt = proposal.decidedAt,
                        decidedBy = proposal.decidedBy,
                        contentHash = proposal.contentHash,
                        normalizedKey = proposal.normalizedKey,
                        conflictWithIds = proposal.conflictWithIds,
                        evidenceMemoryIds = proposal.evidenceMemoryIds,
                        evidenceSummary = proposal.evidenceSummary,
                        expiresAt = proposal.expiresAt
                    )
                },
                memoryEvidences = state.memoryEvidences.map { evidence ->
                    HerExportMemoryEvidence(
                        id = evidence.id,
                        sourceId = evidence.sourceId,
                        scopeId = evidence.scopeId,
                        channelId = evidence.channelId,
                        conversationId = evidence.conversationId,
                        role = evidence.role,
                        occurredAt = evidence.occurredAt,
                        contentHash = evidence.contentHash,
                        excerpt = evidence.excerpt,
                        memoryIds = evidence.memoryIds,
                        eventIds = evidence.eventIds,
                        createdAt = evidence.createdAt
                    )
                },
                eventRevisions = state.eventRevisions
                    .filter { revision -> state.events.any { it.id == revision.eventId } }
                    .map { revision ->
                        HerExportEventRevision(
                            id = revision.id,
                            eventId = revision.eventId,
                            scopeId = revision.scopeId,
                            action = revision.action,
                            summary = revision.summary,
                            importance = revision.importance,
                            occurredAt = revision.occurredAt,
                            sourceMessageIds = revision.sourceMessageIds,
                            sources = revision.sources.map { ref ->
                                HerExportSourceRef(ref.messageId, ref.channelId, ref.conversationId)
                            },
                            provenanceStatus = revision.provenanceStatus,
                            userConfirmed = revision.userConfirmed,
                            sourceNature = revision.sourceNature,
                            lifecycle = revision.lifecycle,
                            revokedAt = revision.revokedAt,
                            reason = revision.reason,
                            createdAt = revision.createdAt
                        )
                    },
                diaries = state.diaries.map {
                    HerExportDiary(
                        id = it.id, scopeId = it.scopeId, date = it.date, content = it.content,
                        createdAt = it.createdAt, updatedAt = it.updatedAt,
                        sourceMessageIds = it.sourceMessageIds
                    )
                },
                reflections = state.reflections.map {
                    HerExportReflection(
                        id = it.id, scopeId = it.scopeId, periodStart = it.periodStart,
                        periodEnd = it.periodEnd, content = it.content, createdAt = it.createdAt,
                        sourceMemoryIds = it.sourceMemoryIds, sourceEventIds = it.sourceEventIds
                    )
                },
                selfVersions = state.selfVersions.map {
                    HerExportSelfVersion(
                        id = it.id, scopeId = it.scopeId, content = it.content, note = it.note,
                        createdAt = it.createdAt, sourceMemoryIds = it.sourceMemoryIds,
                        sourceEventIds = it.sourceEventIds, sourceMessageIds = it.sourceMessageIds,
                        sourceDiaryId = it.sourceDiaryId
                    )
                },
                dialogueSamples = state.dialogueSamples.map(::sample),
                evaluationSamples = state.evaluationSamples.map(::sample),
                settings = HerExportSettings(
                    cloud = settings.cloud,
                    activeEnabled = settings.activeEnabled,
                    activeIntervalMinutes = settings.activeIntervalMinutes,
                    activeDailyLimit = settings.activeDailyLimit,
                    activeQuietStart = settings.activeQuietStart,
                    activeQuietEnd = settings.activeQuietEnd,
                    backgroundEnabled = settings.backgroundEnabled
                ),
                dynamicState = state.dynamicState
            )
        )
    }

    /**
     * Import into the current device character identity. Existing channels/bindings on the
     * target are retained; external bindings/credentials are never imported. Source scopes
     * are mapped one-to-one; only a single source private scope may use the current owner
     * private scope, and legacy (v4 and older) payloads are explicitly mapped to it.
     */
    fun fromExport(file: HerExportFile, targetState: HerState? = null): HerState {
        check(file.exportVersion <= HER_EXPORT_VERSION) { "unsupported export version" }
        val legacy = file.exportVersion < HER_EXPORT_SCOPE_MAPPING_VERSION || file.data.scopes.isNullOrEmpty()
        val importedSeed = (targetState ?: PrologueHerIdentityBootstrap.ensureLocalIdentity(HerState())).copy(
            schemaVersion = HER_SCHEMA_VERSION,
            legacyMigrationVersion = HER_LEGACY_MIGRATION_VERSION,
            persona = file.data.persona,
            dynamicState = file.data.dynamicState,
            settings = HerSettings(
                cloud = file.data.settings.cloud,
                activeEnabled = file.data.settings.activeEnabled,
                activeDailyLimit = file.data.settings.activeDailyLimit,
                activeIntervalMinutes = file.data.settings.activeIntervalMinutes,
                activeQuietStart = file.data.settings.activeQuietStart,
                activeQuietEnd = file.data.settings.activeQuietEnd,
                backgroundEnabled = file.data.settings.backgroundEnabled
            )
        )
        val seed = importedSeed.copy(
            characterBody = HerCharacterBodyState(
                sleep = HerSleepPressureState(lastAdvancedAt = System.currentTimeMillis())
            ),
            motivation = HerMotivationState(),
            behavior = HerBehaviorState(migrationState = HerBehaviorMigrationState.FRESH),
            messages = importedSeed.messages.map {
                it.copy(
                    deliveryStatus = HerChatMessageDeliveryStatus.NORMAL,
                    sourceActionIntentId = null,
                    outboxId = null,
                    deliveryUpdatedAt = null,
                    deliveryDetailCode = ""
                )
            }
        )
        val localChannel = seed.identity.channels.firstOrNull { it.channelType == HER_CHANNEL_LOCAL }
            ?: error("target identity has no local channel")
        val privateScope = seed.identity.scopes.firstOrNull { it.type == HER_SCOPE_TYPE_PRIVATE && it.ownerUserId == seed.identity.ownerUserId }
            ?: error("target identity has no owner private scope")
        val characterScope = seed.identity.scopes.firstOrNull { it.type == HER_SCOPE_TYPE_CHARACTER }
            ?: error("target identity has no character scope")
        val scopes = seed.identity.scopes.toMutableList()
        val scopeMap = LinkedHashMap<String, String>()
        val sourceScopes = file.data.scopes.orEmpty()
        val sourcePrivates = sourceScopes.filter { it.type == HER_SCOPE_TYPE_PRIVATE }
        if (!legacy && sourceScopes.isNotEmpty()) {
            for (source in sourceScopes) {
                val mapped = when (source.type) {
                    HER_SCOPE_TYPE_CHARACTER -> characterScope.id
                    HER_SCOPE_TYPE_PRIVATE -> {
                        // Exactly one source private scope maps to the current device's
                        // private scope; additional private scopes stay separate.
                        if (sourcePrivates.size == 1 && sourcePrivates.first().id == source.id) {
                            privateScope.id
                        } else {
                            val newId = newHerId("scope")
                            scopes += HerScope(
                                id = newId,
                                type = HER_SCOPE_TYPE_PRIVATE,
                                characterInstanceId = seed.characterInstanceId,
                                ownerUserId = seed.identity.ownerUserId,
                                createdAt = System.currentTimeMillis(),
                                updatedAt = System.currentTimeMillis()
                            )
                            newId
                        }
                    }
                    HER_SCOPE_TYPE_GROUP -> {
                        // Group scopes are preserved as isolated data; no QQ binding or
                        // external group identifier is imported. The owner may bind later.
                        val newId = newHerId("scope")
                        scopes += HerScope(
                            id = newId,
                            type = HER_SCOPE_TYPE_GROUP,
                            characterInstanceId = seed.characterInstanceId,
                            createdAt = System.currentTimeMillis(),
                            updatedAt = System.currentTimeMillis()
                        )
                        newId
                    }
                    else -> null
                }
                if (source.id.isNotBlank() && mapped != null) scopeMap[source.id] = mapped
            }
        }
        fun mappedScope(sourceScopeId: String?): String? {
            val source = sourceScopeId?.trim().orEmpty()
            // Missing ownership is never silently assigned to the importer's private
            // Scope (including old exports): keep it explicitly unresolved/isolated.
            if (source.isBlank() || source == HER_SCOPE_UNRESOLVED) return HER_SCOPE_UNRESOLVED
            return scopeMap[source]
        }
        // Stable message ID mapping is built before memories/events/revisions.
        val messageIdMap = LinkedHashMap<String, String>()
        val usedMessageIds = seed.messages.mapTo(HashSet()) { it.id }
        val importedMessages = file.data.messages.mapNotNull { value ->
            val targetScope = mappedScope(value.scopeId) ?: return@mapNotNull null
            val requested = value.id?.trim().orEmpty()
            val messageId = if (requested.isNotBlank() && requested !in usedMessageIds) requested else newHerId("msg")
            if (requested.isNotBlank() && requested !in messageIdMap) messageIdMap[requested] = messageId
            usedMessageIds += messageId
            HerChatMessage(
                id = messageId,
                role = value.role,
                content = value.content,
                createdAt = value.createdAt,
                proactive = value.proactive,
                source = "import",
                scopeId = targetScope,
                channelId = if (targetScope == privateScope.id) localChannel.id else "",
                conversationId = if (targetScope == privateScope.id) localChannel.id else "",
                provenanceStatus = HER_PROVENANCE_UNKNOWN
            )
        }
        val importedMessageById = importedMessages.associateBy { it.id }
        fun mapSourceIdsForScope(ids: List<String>?, targetScope: String): Triple<List<String>, Boolean, Boolean> {
            val original = ids.orEmpty()
            val mapped = ArrayList<String>()
            var invalidCrossScope = false
            for (raw in original) {
                val mappedId = messageIdMap[raw]
                if (mappedId == null) {
                    // Trimmed historical message IDs remain unavailable references.
                    mapped += raw
                } else if (importedMessageById[mappedId]?.scopeId == targetScope) {
                    mapped += mappedId
                } else {
                    // A mapped source message in a different Scope is never accepted.
                    invalidCrossScope = true
                }
            }
            return Triple(
                mapped.distinct(),
                original.isNotEmpty() && original.any { it !in messageIdMap },
                invalidCrossScope
            )
        }
        fun mappedSourceChannel(ids: List<String>): String =
            ids.mapNotNull { importedMessageById[it]?.channelId?.takeIf { channel -> channel.isNotBlank() } }
                .distinct().singleOrNull().orEmpty()
        fun mappedSourceConversation(ids: List<String>): String =
            ids.mapNotNull { importedMessageById[it]?.conversationId?.takeIf { conversation -> conversation.isNotBlank() } }
                .distinct().singleOrNull().orEmpty()
        fun mapSourceRefs(
            ids: List<String>,
            rawRefs: List<HerExportSourceRef>?,
            targetScope: String
        ): List<HerSourceMessageRef> {
            val refById = rawRefs.orEmpty().associateBy { it.messageId }
            val result = ArrayList<HerSourceMessageRef>()
            for (id in ids) {
                val imported = importedMessageById[id]
                if (imported != null) {
                    if (imported.scopeId != targetScope) continue
                    result += HerSourceMessageRef(id, imported.channelId, imported.conversationId)
                } else {
                    val ref = refById[id] ?: rawRefs.orEmpty().firstOrNull {
                        messageIdMap[it.messageId] == id
                    }
                    result += HerSourceMessageRef(
                        messageId = id,
                        channelId = ref?.channelId.orEmpty(),
                        conversationId = ref?.conversationId.orEmpty()
                    )
                }
            }
            return result.distinctBy { it.messageId }
        }
        // Source IDs referenced by exported records are the only legal owners of
        // trimmed-message evidence (messages may have been pruned from State).
        val declaredSourceIdsByScope = HashMap<String, MutableSet<String>>()
        fun declareSource(scopeId: String?, vararg ids: String?) {
            val mapped = mappedScope(scopeId) ?: return
            val set = declaredSourceIdsByScope.getOrPut(mapped) { HashSet() }
            ids.filterNotNull().filter { it.isNotBlank() }.forEach { set += it }
        }
        file.data.memories.forEach { value ->
            declareSource(value.scopeId, value.sourceMessageId, *value.sourceMessageIds.orEmpty().toTypedArray())
            value.sources.orEmpty().forEach { declareSource(value.scopeId, it.messageId) }
        }
        file.data.events.forEach { value ->
            declareSource(value.scopeId, value.sourceMessageId, *value.sourceMessageIds.orEmpty().toTypedArray())
            value.sources.orEmpty().forEach { declareSource(value.scopeId, it.messageId) }
        }
        file.data.memoryRevisions.orEmpty().forEach { value ->
            declareSource(value.scopeId, value.sourceMessageId, *value.sourceMessageIds.orEmpty().toTypedArray())
            value.sources.orEmpty().forEach { declareSource(value.scopeId, it.messageId) }
        }
        file.data.eventRevisions.orEmpty().forEach { value ->
            declareSource(value.scopeId, *value.sourceMessageIds.orEmpty().toTypedArray())
            value.sources.orEmpty().forEach { declareSource(value.scopeId, it.messageId) }
        }
        val usedEventIds = HashSet<String>()
        val eventIdMap = LinkedHashMap<String, String>()
        file.data.events.forEach { value ->
            val targetScope = mappedScope(value.scopeId) ?: return@forEach
            val requested = value.id?.trim().orEmpty()
            val eventId = if (requested.isNotBlank() && requested !in usedEventIds) requested else newHerId("evt")
            if (requested.isNotBlank() && requested !in eventIdMap) eventIdMap[requested] = eventId
            usedEventIds += eventId
        }
        val importedEventIds = eventIdMap
        val usedProposalIds = HashSet<String>()
        val proposalIdMap = LinkedHashMap<String, String>()
        file.data.memoryProposals.orEmpty().forEach { value ->
            mappedScope(value.scopeId) ?: return@forEach
            val requested = value.id?.trim().orEmpty()
            val id = if (requested.isNotBlank() && requested !in usedProposalIds) requested else newHerId("prop")
            if (requested.isNotBlank() && requested !in proposalIdMap) proposalIdMap[requested] = id
            usedProposalIds += id
        }
        val usedEvidenceIds = HashSet<String>()
        val evidenceIdMap = LinkedHashMap<String, String>()
        file.data.memoryEvidences.orEmpty().forEach { value ->
            mappedScope(value.scopeId) ?: return@forEach
            val requested = value.id?.trim().orEmpty()
            val id = if (requested.isNotBlank() && requested !in usedEvidenceIds) requested else newHerId("evd")
            if (requested.isNotBlank() && requested !in evidenceIdMap) evidenceIdMap[requested] = id
            usedEvidenceIds += id
        }
        val importedMemoryIds = LinkedHashMap<String, String>()
        val usedMemoryIds = HashSet<String>()
        // First establish stable ID mapping for every exported memory.
        file.data.memories.forEach { value ->
            val requested = value.id?.trim().orEmpty()
            val memoryId = if (requested.isNotBlank() && requested !in usedMemoryIds) requested else newHerId("mem")
            if (requested.isNotBlank() && requested !in importedMemoryIds) importedMemoryIds[requested] = memoryId
            usedMemoryIds += memoryId
        }
        val importedMemories = file.data.memories.mapNotNull { value ->
            val targetScope = mappedScope(value.scopeId) ?: return@mapNotNull null
            val memoryId = importedMemoryIds[value.id?.trim().orEmpty()] ?: newHerId("mem")
            val rawSourceIds = (value.sourceMessageIds.orEmpty() + listOfNotNull(value.sourceMessageId)).distinct()
            val (mappedSourceIds, sourceLost, crossScopeSource) = mapSourceIdsForScope(rawSourceIds, targetScope)
            if (crossScopeSource) return@mapNotNull null
            val mappedSources = mapSourceRefs(mappedSourceIds, value.sources, targetScope)
            val hasSource = rawSourceIds.isNotEmpty()
            val oldLayer = value.layer?.takeIf { it in HER_MEMORY_LAYERS && it != HER_MEMORY_LAYER_L0 } ?: HER_MEMORY_LAYER_L1
            val oldLifecycle = value.lifecycle?.takeIf { it in HER_MEMORY_LIFECYCLES } ?: when {
                value.revokedAt != null -> HER_MEMORY_LIFECYCLE_REVOKED
                !value.supersededBy.isNullOrBlank() -> HER_MEMORY_LIFECYCLE_SUPERSEDED
                else -> HER_MEMORY_LIFECYCLE_ACTIVE
            }
            val newNature = value.sourceNature?.takeIf { it in HER_MEMORY_SOURCE_NATURES }
                ?: HER_MEMORY_SOURCE_LEGACY_UNVERIFIED
            HerMemory(
                id = memoryId,
                kind = normalizeMemoryKind(value.kind),
                content = value.content,
                importance = value.importance.coerceIn(1, 5),
                occurredAt = value.occurredAt,
                scopeId = targetScope,
                sourceMessageId = value.sourceMessageId?.let { raw ->
                    val mapped = messageIdMap[raw] ?: raw
                    mapped.takeIf { id ->
                        importedMessageById[id] == null || importedMessageById[id]?.scopeId == targetScope
                    }
                },
                sourceMessageIds = mappedSourceIds,
                sourceChannelId = mappedSourceChannel(mappedSourceIds).ifBlank { value.sourceChannelId.orEmpty() },
                sourceConversationId = mappedSourceConversation(mappedSourceIds).ifBlank { value.sourceConversationId.orEmpty() },
                sources = mappedSources,
                extractedAt = value.extractedAt,
                confidence = value.confidence.coerceIn(0f, 1f),
                userConfirmed = value.userConfirmed,
                supersededBy = value.supersededBy?.let { importedMemoryIds[it] ?: it },
                revokedAt = value.revokedAt,
                createdAt = value.createdAt,
                updatedAt = value.updatedAt,
                provenanceStatus = when {
                    hasSource -> HER_PROVENANCE_UNAVAILABLE
                    value.provenanceStatus in setOf(HER_PROVENANCE_LEGACY_QQ_UNVERIFIED, HER_PROVENANCE_QUARANTINED, HER_PROVENANCE_UNAVAILABLE) -> value.provenanceStatus
                    else -> HER_PROVENANCE_UNKNOWN
                },
                layer = oldLayer,
                lifecycle = oldLifecycle,
                sourceNature = newNature,
                layerOrigin = value.layerOrigin ?: "import",
                lifecycleChangedAt = value.lifecycleChangedAt,
                validUntil = value.validUntil,
                archivedAt = value.archivedAt,
                contentHash = memoryContentHash(value.content, targetScope, oldLayer),
                normalizedKey = memoryNormalizedKey(value.content, targetScope, oldLayer, normalizeMemoryKind(value.kind)),
                mergedFromIds = value.mergedFromIds.orEmpty().mapNotNull { importedMemoryIds[it] },
                memoryVersion = value.memoryVersion.coerceAtLeast(1),
                proposalId = value.proposalId?.let { proposalIdMap[it] },
                conflictGroupId = value.conflictGroupId?.let { raw ->
                    importedMemoryIds[raw] ?: proposalIdMap[raw] ?: raw
                }
            )
        }
        val importedRevisions = file.data.memoryRevisions.orEmpty().mapNotNull { value ->
            val memoryId = importedMemoryIds[value.memoryId] ?: return@mapNotNull null
            val targetScope = mappedScope(value.scopeId) ?: return@mapNotNull null
            val rawSourceIds = (value.sourceMessageIds.orEmpty() + listOfNotNull(value.sourceMessageId)).distinct()
            val (mappedSourceIds, _, crossScopeSource) = mapSourceIdsForScope(rawSourceIds, targetScope)
            if (crossScopeSource) return@mapNotNull null
            val mappedSources = mapSourceRefs(mappedSourceIds, value.sources, targetScope)
            HerMemoryRevision(
                id = value.id?.takeIf { it.isNotBlank() } ?: newHerId("memrev"),
                memoryId = memoryId,
                scopeId = targetScope,
                action = value.action.ifBlank { HER_MEMORY_REVISION_ACTION_UPDATE },
                content = value.content,
                kind = normalizeMemoryKind(value.kind),
                importance = value.importance.coerceIn(1, 5),
                sourceMessageId = value.sourceMessageId?.let { raw ->
                    val mapped = messageIdMap[raw] ?: raw
                    mapped.takeIf { id ->
                        importedMessageById[id] == null || importedMessageById[id]?.scopeId == targetScope
                    }
                },
                sourceMessageIds = mappedSourceIds,
                sources = mappedSources,
                occurredAt = value.occurredAt,
                extractedAt = value.extractedAt,
                provenanceStatus = if (value.sourceMessageIds.orEmpty().isNotEmpty()) {
                    HER_PROVENANCE_UNAVAILABLE
                } else HER_PROVENANCE_UNKNOWN,
                confidence = value.confidence.coerceIn(0f, 1f),
                userConfirmed = value.userConfirmed,
                supersededBy = value.supersededBy?.let { importedMemoryIds[it] ?: it },
                revokedAt = value.revokedAt,
                reason = value.reason,
                createdAt = value.createdAt,
                actor = value.actor ?: "import",
                proposalId = value.proposalId?.let { proposalIdMap[it] }
            )
        }.toMutableList()
        val memoriesWithRevisions = importedRevisions.mapTo(HashSet()) { it.memoryId }
        importedMemories.filter { it.id !in memoriesWithRevisions }.forEach { memory ->
            importedRevisions += memory.toMemoryRevision(
                HER_MEMORY_REVISION_ACTION_IMPORT_BASELINE,
                System.currentTimeMillis(),
                "import baseline"
            ).copy(actor = "import")
        }
        val importedEvents = file.data.events.mapNotNull { value ->
            val targetScope = mappedScope(value.scopeId) ?: return@mapNotNull null
            val rawSourceIds = (value.sourceMessageIds.orEmpty() + listOfNotNull(value.sourceMessageId)).distinct()
            val (mappedSourceIds, _, crossScopeSource) = mapSourceIdsForScope(rawSourceIds, targetScope)
            if (crossScopeSource) return@mapNotNull null
            val mappedSources = mapSourceRefs(mappedSourceIds, value.sources, targetScope)
            val oldLifecycle = value.lifecycle?.takeIf { it in HER_MEMORY_LIFECYCLES } ?: when {
                value.revokedAt != null -> HER_MEMORY_LIFECYCLE_REVOKED
                !value.supersededBy.isNullOrBlank() -> HER_MEMORY_LIFECYCLE_SUPERSEDED
                else -> HER_MEMORY_LIFECYCLE_ACTIVE
            }
            HerEvent(
                id = value.id?.trim()?.takeIf { it.isNotBlank() }?.let { raw ->
                    eventIdMap[raw] ?: newHerId("evt")
                } ?: newHerId("evt"),
                occurredAt = value.occurredAt,
                summary = value.summary,
                importance = value.importance.coerceIn(1, 5),
                sourceMessageId = value.sourceMessageId?.let { raw ->
                    val mapped = messageIdMap[raw] ?: raw
                    mapped.takeIf { id ->
                        importedMessageById[id] == null || importedMessageById[id]?.scopeId == targetScope
                    }
                },
                createdAt = value.createdAt,
                updatedAt = value.updatedAt,
                scopeId = targetScope,
                sourceMessageIds = mappedSourceIds,
                sources = mappedSources,
                sourceChannelId = mappedSourceChannel(mappedSourceIds).ifBlank { value.sourceChannelId.orEmpty() },
                sourceConversationId = mappedSourceConversation(mappedSourceIds).ifBlank { value.sourceConversationId.orEmpty() },
                extractedAt = value.extractedAt,
                provenanceStatus = if (value.sourceMessageIds.orEmpty().isNotEmpty()) {
                    HER_PROVENANCE_UNAVAILABLE
                } else HER_PROVENANCE_UNKNOWN,
                lifecycle = oldLifecycle,
                sourceNature = value.sourceNature?.takeIf { it in HER_MEMORY_SOURCE_NATURES }
                    ?: HER_MEMORY_SOURCE_LEGACY_UNVERIFIED,
                userConfirmed = value.userConfirmed,
                revokedAt = value.revokedAt,
                supersededBy = value.supersededBy,
                contentHash = memoryContentHash(value.summary, targetScope, HER_MEMORY_LAYER_L1),
                proposalId = value.proposalId?.let { proposalIdMap[it] },
                updatedByRevision = value.updatedByRevision.coerceAtLeast(0)
            )
        }
        val importedMemoryById = importedMemories.associateBy { it.id }
        val importedEventById = importedEvents.associateBy { it.id }
        val importedProposalIds = HashSet<String>()
        val proposalCountByScope = HashMap<String, Int>()
        val importedProposals = ArrayList<HerMemoryProposal>()
        val validTargetTypes = setOf(HER_MEMORY_TARGET_MEMORY, HER_MEMORY_TARGET_EVENT)
        val validOperations = setOf(
            HER_MEMORY_PROPOSAL_OP_CREATE, HER_MEMORY_PROPOSAL_OP_UPDATE,
            HER_MEMORY_PROPOSAL_OP_MERGE, HER_MEMORY_PROPOSAL_OP_SUPERSEDE,
            HER_MEMORY_PROPOSAL_OP_DISPUTE, HER_MEMORY_PROPOSAL_OP_EXPIRE,
            HER_MEMORY_PROPOSAL_OP_ARCHIVE, HER_MEMORY_PROPOSAL_OP_TIER,
            HER_MEMORY_PROPOSAL_OP_ERASE, HER_MEMORY_PROPOSAL_OP_REVOKE_EVENT
        )
        val validGovernanceStatuses = setOf(
            HER_MEMORY_PROPOSAL_STATUS_PENDING, HER_MEMORY_PROPOSAL_STATUS_ACCEPTED,
            HER_MEMORY_PROPOSAL_STATUS_REJECTED, HER_MEMORY_PROPOSAL_STATUS_CANCELLED
        )
        // Conflict/reference mapping: every non-null reference must resolve inside the
        // mapped Scope. Invalid, missing or cross-Scope proposals are dropped.
        val usedImportedProposalIds = HashSet<String>()
        for (value in file.data.memoryProposals.orEmpty()) {
            val targetScope = mappedScope(value.scopeId) ?: continue
            if ((proposalCountByScope[targetScope] ?: 0) >= HER_MEMORY_PROPOSAL_MAX_PER_SCOPE) continue
            val targetType = value.targetType.takeIf { it in validTargetTypes } ?: continue
            val operation = value.operation.takeIf { it in validOperations } ?: continue
            val layer = value.layer.takeIf { it in HER_MEMORY_LAYERS && it != HER_MEMORY_LAYER_L0 } ?: continue
            if (value.governanceStatus.isNotBlank() &&
                value.governanceStatus !in validGovernanceStatuses
            ) continue
            val sourceNature = value.sourceNature.takeIf { it in HER_MEMORY_SOURCE_NATURES } ?: continue
            var invalid = false
            val targetMemoryId = value.targetMemoryId?.trim()?.takeIf { it.isNotBlank() }?.let { raw ->
                val mapped = if (targetType == HER_MEMORY_TARGET_EVENT) {
                    importedEventIds[raw]
                } else {
                    importedMemoryIds[raw]
                }
                if (mapped == null) {
                    invalid = true
                } else if (targetType == HER_MEMORY_TARGET_EVENT) {
                    if (importedEventById[mapped]?.scopeId != targetScope) invalid = true
                } else if (importedMemoryById[mapped]?.scopeId != targetScope) {
                    invalid = true
                }
                mapped
            }
            if (invalid) continue
            val mappedEvents = ArrayList<String>()
            for (raw in value.sourceEventIds.orEmpty()) {
                val mapped = importedEventIds[raw]
                if (mapped == null) {
                    invalid = true
                    continue
                }
                if (importedEventById[mapped]?.scopeId != targetScope) invalid = true
                mappedEvents += mapped
            }
            if (invalid) continue
            val mappedEvidenceMemories = ArrayList<String>()
            for (raw in value.evidenceMemoryIds.orEmpty()) {
                val mapped = importedMemoryIds[raw]
                if (mapped == null) {
                    invalid = true
                    continue
                }
                if (importedMemoryById[mapped]?.scopeId != targetScope) invalid = true
                mappedEvidenceMemories += mapped
            }
            if (invalid) continue
            val mappedConflicts = ArrayList<String>()
            for (raw in value.conflictWithIds.orEmpty()) {
                val mapped = importedMemoryIds[raw]
                if (mapped == null) {
                    invalid = true
                    continue
                }
                if (importedMemoryById[mapped]?.scopeId != targetScope) invalid = true
                mappedConflicts += mapped
            }
            if (invalid) continue
            val rawMessageIds = (value.sourceMessageIds.orEmpty() + listOfNotNull(value.sourceMessageId)).distinct()
            val (mappedMessageIds, _, crossScopeMessage) = mapSourceIdsForScope(rawMessageIds, targetScope)
            if (crossScopeMessage) continue
            if (rawMessageIds.any { raw ->
                    raw !in messageIdMap &&
                        raw !in declaredSourceIdsByScope[targetScope].orEmpty()
                }
            ) continue
            val mappedSourceId = value.sourceMessageId?.trim()?.takeIf { it.isNotBlank() }?.let { raw ->
                val mapped = messageIdMap[raw] ?: raw
                val imported = importedMessageById[mapped]
                if (imported != null && imported.scopeId != targetScope) {
                    invalid = true
                    null
                } else mapped
            }
            if (invalid) continue
            val mappedSourceIds = (mappedMessageIds + listOfNotNull(mappedSourceId)).distinct()
            val requestedId = value.id?.trim().orEmpty()
            val proposalId = (if (requestedId.isNotBlank() && requestedId !in usedImportedProposalIds) {
                requestedId
            } else newHerId("prop"))
            usedImportedProposalIds += proposalId
            val content = value.content.trim().take(HER_MEMORY_CONTENT_MAX)
            val kind = normalizeMemoryKind(value.kind)
            importedProposals += HerMemoryProposal(
                id = proposalId,
                scopeId = targetScope,
                taskId = value.taskId?.takeIf { it.isNotBlank() },
                idempotencyKey = value.idempotencyKey.take(200),
                targetType = targetType,
                targetMemoryId = targetMemoryId,
                operation = operation,
                layer = layer,
                kind = kind,
                content = content,
                summary = value.summary.take(HER_MEMORY_CONTENT_MAX),
                sourceNature = sourceNature,
                sourceMessageId = mappedSourceId,
                sourceMessageIds = mappedSourceIds,
                sourceEventIds = mappedEvents.distinct(),
                sourceChannelId = value.sourceChannelId,
                sourceConversationId = value.sourceConversationId,
                sources = mapSourceRefs(mappedSourceIds, value.sources, targetScope),
                occurredAt = value.occurredAt,
                extractedAt = value.extractedAt,
                validUntil = value.validUntil,
                importance = value.importance.coerceIn(1, 5),
                confidence = if (value.confidence.isNaN()) 0f else value.confidence.coerceIn(0f, 1f),
                userConfirmedCandidate = value.userConfirmedCandidate,
                baseMemoryVersion = value.baseMemoryVersion,
                baseInputRevision = value.baseInputRevision,
                governanceStatus = value.governanceStatus.takeIf { it in validGovernanceStatuses }
                    ?: HER_MEMORY_PROPOSAL_STATUS_PENDING,
                rejectionReason = value.rejectionReason.take(200),
                createdBy = value.createdBy.ifBlank { "import" }.take(80),
                createdAt = value.createdAt.takeIf { it > 0L } ?: System.currentTimeMillis(),
                decidedAt = value.decidedAt,
                decidedBy = value.decidedBy.take(80),
                contentHash = memoryContentHash(content, targetScope, layer),
                normalizedKey = memoryNormalizedKey(content, targetScope, layer, kind),
                conflictWithIds = mappedConflicts.distinct(),
                evidenceMemoryIds = mappedEvidenceMemories.distinct(),
                evidenceSummary = value.evidenceSummary.take(240),
                expiresAt = value.expiresAt
            )
            proposalCountByScope[targetScope] = (proposalCountByScope[targetScope] ?: 0) + 1
        }
        val importedEvidence = ArrayList<HerMemoryEvidence>()
        val evidenceCountByScope = HashMap<String, Int>()
        val usedImportedEvidenceIds = HashSet<String>()
        for (value in file.data.memoryEvidences.orEmpty()) {
            val targetScope = mappedScope(value.scopeId) ?: continue
            if ((evidenceCountByScope[targetScope] ?: 0) >= HER_MEMORY_EVIDENCE_MAX_PER_SCOPE) continue
            val rawSourceId = value.sourceId.trim()
            if (rawSourceId.isBlank()) continue
            val mappedMessageId = messageIdMap[rawSourceId]
            var sourceId = rawSourceId
            var role = value.role
            var channelId = value.channelId
            var conversationId = value.conversationId
            var occurredAt = value.occurredAt
            if (mappedMessageId != null) {
                val message = importedMessageById[mappedMessageId] ?: continue
                if (message.scopeId != targetScope) continue
                // Evidence hashes were computed in the original source Scope. Verify
                // against the exported source Scope ID, then remap references to target.
                val sourceScopeForHash = value.scopeId.trim().ifBlank { targetScope }
                if (value.contentHash.isBlank() ||
                    value.contentHash != memoryContentHash(message.content, sourceScopeForHash, message.role)
                ) continue
                sourceId = mappedMessageId
                role = message.role
                channelId = message.channelId
                conversationId = message.conversationId
                occurredAt = message.createdAt
            } else {
                // Trimmed source: only accept evidence for an ID actually referenced by
                // an imported record in this Scope and with a verifiable hash/excerpt.
                if (rawSourceId !in declaredSourceIdsByScope[targetScope].orEmpty()) continue
                if (value.contentHash.isBlank() || value.excerpt.isBlank()) continue
            }
            var invalid = false
            val mappedMemoryIds = ArrayList<String>()
            for (raw in value.memoryIds.orEmpty()) {
                val mapped = importedMemoryIds[raw]
                if (mapped == null) {
                    invalid = true
                    continue
                }
                if (importedMemoryById[mapped]?.scopeId != targetScope) invalid = true
                mappedMemoryIds += mapped
            }
            if (invalid) continue
            val mappedEventIds = ArrayList<String>()
            for (raw in value.eventIds.orEmpty()) {
                val mapped = importedEventIds[raw]
                if (mapped == null) {
                    invalid = true
                    continue
                }
                if (importedEventById[mapped]?.scopeId != targetScope) invalid = true
                mappedEventIds += mapped
            }
            if (invalid) continue
            if (mappedMemoryIds.isEmpty() && mappedEventIds.isEmpty()) continue
            val requestedId = value.id?.trim().orEmpty()
            val id = if (requestedId.isNotBlank() && requestedId !in usedImportedEvidenceIds) {
                requestedId
            } else newHerId("evd")
            usedImportedEvidenceIds += id
            importedEvidence += HerMemoryEvidence(
                id = id,
                sourceId = sourceId,
                scopeId = targetScope,
                channelId = channelId,
                conversationId = conversationId,
                role = role,
                occurredAt = occurredAt,
                contentHash = value.contentHash,
                excerpt = value.excerpt.take(HER_MEMORY_EVIDENCE_EXCERPT_MAX),
                memoryIds = mappedMemoryIds.distinct(),
                eventIds = mappedEventIds.distinct(),
                createdAt = value.createdAt
            )
            evidenceCountByScope[targetScope] = (evidenceCountByScope[targetScope] ?: 0) + 1
        }
        val importedEventRevisions = ArrayList<HerEventRevision>()
        val usedImportedEventRevisionIds = HashSet<String>()
        for (value in file.data.eventRevisions.orEmpty()) {
            val targetScope = mappedScope(value.scopeId) ?: continue
            val eventId = importedEventIds[value.eventId] ?: continue
            if (importedEventById[eventId]?.scopeId != targetScope) continue
            val (mappedSourceIds, _, crossScopeSource) = mapSourceIdsForScope(
                value.sourceMessageIds.orEmpty(), targetScope
            )
            if (crossScopeSource) continue
            val requestedId = value.id?.trim().orEmpty()
            val id = if (requestedId.isNotBlank() && requestedId !in usedImportedEventRevisionIds) {
                requestedId
            } else newHerId("evtrev")
            usedImportedEventRevisionIds += id
            importedEventRevisions += HerEventRevision(
                id = id,
                eventId = eventId,
                scopeId = targetScope,
                action = value.action.ifBlank { HER_MEMORY_REVISION_ACTION_EVENT_CREATE },
                summary = value.summary.take(HER_MEMORY_CONTENT_MAX),
                importance = value.importance.coerceIn(1, 5),
                occurredAt = value.occurredAt,
                sourceMessageIds = mappedSourceIds,
                sources = mapSourceRefs(mappedSourceIds, value.sources, targetScope),
                provenanceStatus = value.provenanceStatus.takeIf {
                    it in setOf(
                        HER_PROVENANCE_UNKNOWN, HER_PROVENANCE_APPROXIMATE,
                        HER_PROVENANCE_VERIFIED, HER_PROVENANCE_LEGACY_QQ_UNVERIFIED,
                        HER_PROVENANCE_QUARANTINED, HER_PROVENANCE_UNAVAILABLE
                    )
                } ?: HER_PROVENANCE_UNKNOWN,
                userConfirmed = value.userConfirmed,
                sourceNature = value.sourceNature.takeIf { it in HER_MEMORY_SOURCE_NATURES }
                    ?: HER_MEMORY_SOURCE_LEGACY_UNVERIFIED,
                lifecycle = value.lifecycle.takeIf { it in HER_MEMORY_LIFECYCLES }
                    ?: HER_MEMORY_LIFECYCLE_ACTIVE,
                revokedAt = value.revokedAt,
                reason = value.reason.take(200),
                createdAt = value.createdAt
            )
        }
        val validProposalIds = importedProposals.mapTo(HashSet()) { it.id }
        val finalMemories = importedMemories.map { memory ->
            if (memory.proposalId != null && memory.proposalId !in validProposalIds) {
                memory.copy(proposalId = null)
            } else memory
        }
        val finalEvents = importedEvents.map { event ->
            if (event.proposalId != null && event.proposalId !in validProposalIds) {
                event.copy(proposalId = null)
            } else event
        }
        val imported = seed.copy(
            identity = seed.identity.copy(scopes = scopes),
            messages = importedMessages,
            memories = finalMemories,
            memoryRevisions = importedRevisions,
            events = finalEvents,
            diaries = file.data.diaries.mapNotNull { value ->
                val targetScope = mappedScope(value.scopeId) ?: return@mapNotNull null
                HerDiary(
                    id = value.id?.takeIf { it.isNotBlank() } ?: newHerId("diary"),
                    date = value.date, content = value.content, createdAt = value.createdAt,
                    updatedAt = value.updatedAt, scopeId = targetScope,
                    sourceMessageIds = value.sourceMessageIds.orEmpty().mapNotNull { messageIdMap[it] },
                    provenanceStatus = HER_PROVENANCE_UNKNOWN
                )
            },
            reflections = file.data.reflections.mapNotNull { value ->
                val targetScope = mappedScope(value.scopeId) ?: return@mapNotNull null
                HerReflection(
                    id = value.id?.takeIf { it.isNotBlank() } ?: newHerId("ref"),
                    periodStart = value.periodStart, periodEnd = value.periodEnd,
                    content = value.content, createdAt = value.createdAt, scopeId = targetScope,
                    sourceMemoryIds = value.sourceMemoryIds.orEmpty().mapNotNull { importedMemoryIds[it] },
                    sourceEventIds = value.sourceEventIds.orEmpty().mapNotNull { importedEventIds[it] },
                    provenanceStatus = HER_PROVENANCE_UNKNOWN
                )
            },
            selfVersions = file.data.selfVersions.mapNotNull { value ->
                val targetScope = mappedScope(value.scopeId) ?: return@mapNotNull null
                HerSelfVersion(
                    id = value.id?.takeIf { it.isNotBlank() } ?: newHerId("self"),
                    content = value.content, note = value.note, createdAt = value.createdAt,
                    scopeId = targetScope,
                    sourceMemoryIds = value.sourceMemoryIds.orEmpty().mapNotNull { importedMemoryIds[it] },
                    sourceEventIds = value.sourceEventIds.orEmpty().mapNotNull { importedEventIds[it] },
                    sourceMessageIds = value.sourceMessageIds.orEmpty().mapNotNull { messageIdMap[it] },
                    provenanceStatus = HER_PROVENANCE_UNKNOWN
                )
            },
            dialogueSamples = file.data.dialogueSamples.map(::sample),
            evaluationSamples = file.data.evaluationSamples.map(::sample),
            // Never import migration audit or any old credentials/bindings.
            sampleEvidence = emptyList(),
            qqInbox = emptyList(),
            qqOutbox = emptyList(),
            qqGatewaySession = null,
            migrationAudits = emptyList(),
            lastMigrationId = null,
            memoryProposals = importedProposals,
            memoryEvidences = importedEvidence,
            eventRevisions = importedEventRevisions,
            memoryErasureTombstones = emptyList(),
            memoryExtractionCursors = emptyList(),
            memoryRevisionTrimAudits = emptyList()
        )
        return PrologueHerMemoryV16Migration.normalize(normalizeImportedState(imported))
    }

    private fun sample(value: HerDialogueSample): HerExportSample = HerExportSample(
        userText = value.userText,
        herText = value.herText,
        tags = value.tags,
        starred = value.starred,
        createdAt = value.createdAt,
        scenario = value.scenario,
        mood = value.mood,
        relationStage = value.relationStage,
        intensity = value.intensity,
        targetLength = value.targetLength,
        behavior = value.behavior,
        rarity = value.rarity
    )

    private fun sample(value: HerExportSample): HerDialogueSample = HerDialogueSample(
        userText = value.userText,
        herText = value.herText,
        tags = value.tags,
        starred = value.starred,
        createdAt = value.createdAt,
        scenario = value.scenario,
        mood = value.mood,
        relationStage = value.relationStage,
        intensity = value.intensity,
        targetLength = value.targetLength,
        behavior = value.behavior,
        rarity = value.rarity,
        source = HER_SAMPLE_SOURCE_IMPORT,
        sampleClass = HER_SAMPLE_CLASS_UNKNOWN,
        privacyStatus = HER_PRIVACY_UNKNOWN,
        reviewStatus = HER_SAMPLE_REVIEW_CANDIDATE,
        provenanceStatus = HER_PROVENANCE_UNKNOWN,
        provenanceEvidenceId = null,
        scopeId = ""
    )
}
