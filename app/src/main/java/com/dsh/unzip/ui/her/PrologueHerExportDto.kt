package com.dsh.unzip.ui.her

internal const val HER_EXPORT_FORMAT = "prologue-her-export"
/** v5: stable message IDs, one-to-one source Scope mapping, governed memory fields. */
internal const val HER_EXPORT_VERSION = 5
internal const val HER_EXPORT_SCOPE_MAPPING_VERSION = 5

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
    val mergedFromIds: List<String>? = null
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
    val proposalId: String? = null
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
    val contentHash: String? = null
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
                messages = state.messages.map {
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
                        mergedFromIds = it.mergedFromIds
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
                            proposalId = revision.proposalId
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
                        contentHash = it.contentHash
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
        val seed = (targetState ?: PrologueHerIdentityBootstrap.ensureLocalIdentity(HerState())).copy(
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
            return if (source.isBlank()) privateScope.id else scopeMap[source]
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
        fun mapSourceIds(ids: List<String>?): Pair<List<String>, Boolean> {
            val original = ids.orEmpty()
            // Mapped IDs are rewritten to internal target IDs. Unmapped historical IDs
            // are retained only as unavailable references (never silently repointed).
            val mapped = original.map { messageIdMap[it] ?: it }.distinct()
            return mapped to (original.isNotEmpty() && original.any { it !in messageIdMap })
        }
        val importedMessageById = importedMessages.associateBy { it.id }
        fun mappedSourceChannel(ids: List<String>): String =
            ids.mapNotNull { importedMessageById[it]?.channelId?.takeIf { channel -> channel.isNotBlank() } }
                .distinct().singleOrNull().orEmpty()
        fun mappedSourceConversation(ids: List<String>): String =
            ids.mapNotNull { importedMessageById[it]?.conversationId?.takeIf { conversation -> conversation.isNotBlank() } }
                .distinct().singleOrNull().orEmpty()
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
            val (mappedSourceIds, sourceLost) = mapSourceIds(value.sourceMessageIds)
            val hasSource = value.sourceMessageIds.orEmpty().isNotEmpty()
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
                sourceMessageIds = mappedSourceIds,
                sourceChannelId = mappedSourceChannel(mappedSourceIds),
                sourceConversationId = mappedSourceConversation(mappedSourceIds),
                extractedAt = value.extractedAt,
                confidence = value.confidence.coerceIn(0f, 1f),
                userConfirmed = value.userConfirmed,
                supersededBy = value.supersededBy?.let { importedMemoryIds[it] ?: it },
                revokedAt = value.revokedAt,
                createdAt = value.createdAt,
                updatedAt = value.updatedAt,
                provenanceStatus = when {
                    hasSource -> HER_PROVENANCE_UNAVAILABLE
                    value.provenanceStatus in setOf(HER_PROVENANCE_LEGACY_QQ_UNVERIFIED, HER_PROVENANCE_QUARANTINED, HER_PROVENANCE_SOURCE_UNAVAILABLE) -> value.provenanceStatus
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
                memoryVersion = value.memoryVersion.coerceAtLeast(1)
            )
        }
        val importedRevisions = file.data.memoryRevisions.orEmpty().mapNotNull { value ->
            val memoryId = importedMemoryIds[value.memoryId] ?: return@mapNotNull null
            val targetScope = mappedScope(value.scopeId) ?: return@mapNotNull null
            val (mappedSourceIds, _) = mapSourceIds(value.sourceMessageIds)
            HerMemoryRevision(
                id = value.id?.takeIf { it.isNotBlank() } ?: newHerId("memrev"),
                memoryId = memoryId,
                scopeId = targetScope,
                action = value.action.ifBlank { HER_MEMORY_REVISION_ACTION_UPDATE },
                content = value.content,
                kind = normalizeMemoryKind(value.kind),
                importance = value.importance.coerceIn(1, 5),
                sourceMessageId = value.sourceMessageId?.let { messageIdMap[it] },
                sourceMessageIds = mappedSourceIds,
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
                actor = value.actor ?: "import"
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
            val (mappedSourceIds, _) = mapSourceIds(value.sourceMessageIds)
            val oldLifecycle = value.lifecycle?.takeIf { it in HER_MEMORY_LIFECYCLES } ?: when {
                value.revokedAt != null -> HER_MEMORY_LIFECYCLE_REVOKED
                !value.supersededBy.isNullOrBlank() -> HER_MEMORY_LIFECYCLE_SUPERSEDED
                else -> HER_MEMORY_LIFECYCLE_ACTIVE
            }
            HerEvent(
                id = value.id?.takeIf { it.isNotBlank() } ?: newHerId("evt"),
                occurredAt = value.occurredAt,
                summary = value.summary,
                importance = value.importance.coerceIn(1, 5),
                sourceMessageId = value.sourceMessageId?.let { messageIdMap[it] },
                createdAt = value.createdAt,
                updatedAt = value.updatedAt,
                scopeId = targetScope,
                sourceMessageIds = mappedSourceIds,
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
                contentHash = memoryContentHash(value.summary, targetScope, HER_MEMORY_LAYER_L1)
            )
        }
        val imported = seed.copy(
            identity = seed.identity.copy(scopes = scopes),
            messages = importedMessages,
            memories = importedMemories,
            memoryRevisions = importedRevisions,
            events = importedEvents,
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
                    sourceEventIds = value.sourceEventIds.orEmpty(),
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
                    sourceEventIds = value.sourceEventIds.orEmpty(),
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
            memoryProposals = emptyList(),
            memoryEvidences = emptyList(),
            eventRevisions = emptyList(),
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
