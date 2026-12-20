package com.dsh.unzip.ui.her

internal const val HER_EXPORT_FORMAT = "prologue-her-export"
internal const val HER_EXPORT_VERSION = 4

internal data class HerExportFile(
    val format: String = HER_EXPORT_FORMAT,
    val exportVersion: Int = HER_EXPORT_VERSION,
    val sourceSchemaVersion: Int = HER_SCHEMA_VERSION,
    val sourceLegacyMigrationVersion: Int = HER_LEGACY_MIGRATION_VERSION,
    val exportedAt: Long = System.currentTimeMillis(),
    val data: HerExportData
)

internal data class HerExportData(
    val persona: HerPersona = HerPersona(),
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
    val role: String,
    val content: String,
    val createdAt: Long,
    val proactive: Boolean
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
    val sourceMessageIds: List<String>? = null,
    val extractedAt: Long? = null,
    val revokedAt: Long? = null,
    val supersededBy: String? = null
)

internal data class HerExportMemoryRevision(
    val id: String? = null,
    val memoryId: String,
    val action: String = HER_MEMORY_REVISION_ACTION_CREATE,
    val content: String = "",
    val kind: String = "fact",
    val importance: Int = 3,
    val sourceMessageIds: List<String>? = null,
    val occurredAt: Long? = null,
    val extractedAt: Long? = null,
    val provenanceStatus: String = HER_PROVENANCE_UNKNOWN,
    val confidence: Float = 1f,
    val userConfirmed: Boolean = false,
    val revokedAt: Long? = null,
    val supersededBy: String? = null,
    val reason: String = "",
    val createdAt: Long = System.currentTimeMillis()
)

internal data class HerExportEvent(
    val occurredAt: Long? = null,
    val summary: String,
    val importance: Int,
    val createdAt: Long,
    val updatedAt: Long
)

internal data class HerExportDiary(
    val date: String,
    val content: String,
    val createdAt: Long,
    val updatedAt: Long
)

internal data class HerExportReflection(
    val periodStart: Long,
    val periodEnd: Long,
    val content: String,
    val createdAt: Long
)

internal data class HerExportSelfVersion(
    val content: String,
    val note: String,
    val createdAt: Long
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
        return HerExportFile(
            exportedAt = System.currentTimeMillis(),
            data = HerExportData(
                persona = state.persona,
                messages = state.messages.map {
                    HerExportMessage(
                        role = it.role,
                        content = it.content,
                        createdAt = it.createdAt,
                        proactive = it.proactive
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
                        sourceMessageIds = it.sourceMessageIds,
                        extractedAt = it.extractedAt,
                        revokedAt = it.revokedAt,
                        supersededBy = it.supersededBy
                    )
                },
                memoryRevisions = state.memoryRevisions
                    .filter { revision -> state.memories.any { it.id == revision.memoryId } }
                    .map { revision ->
                        HerExportMemoryRevision(
                            id = revision.id,
                            memoryId = revision.memoryId,
                            action = revision.action,
                            content = revision.content,
                            kind = revision.kind,
                            importance = revision.importance,
                            sourceMessageIds = revision.sourceMessageIds,
                            occurredAt = revision.occurredAt,
                            extractedAt = revision.extractedAt,
                            provenanceStatus = revision.provenanceStatus,
                            confidence = revision.confidence,
                            userConfirmed = revision.userConfirmed,
                            revokedAt = revision.revokedAt,
                            supersededBy = revision.supersededBy,
                            reason = revision.reason,
                            createdAt = revision.createdAt
                        )
                    },
                events = state.events.map {
                    HerExportEvent(
                        occurredAt = it.occurredAt,
                        summary = it.summary,
                        importance = it.importance,
                        createdAt = it.createdAt,
                        updatedAt = it.updatedAt
                    )
                },
                diaries = state.diaries.map {
                    HerExportDiary(
                        date = it.date,
                        content = it.content,
                        createdAt = it.createdAt,
                        updatedAt = it.updatedAt
                    )
                },
                reflections = state.reflections.map {
                    HerExportReflection(
                        periodStart = it.periodStart,
                        periodEnd = it.periodEnd,
                        content = it.content,
                        createdAt = it.createdAt
                    )
                },
                selfVersions = state.selfVersions.map {
                    HerExportSelfVersion(
                        content = it.content,
                        note = it.note,
                        createdAt = it.createdAt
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

    fun fromExport(file: HerExportFile): HerState {
        check(file.exportVersion <= HER_EXPORT_VERSION) { "unsupported export version" }
        val seed = PrologueHerIdentityBootstrap.ensureLocalIdentity(
            HerState(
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
        )
        val localChannel = seed.identity.channels.first { it.channelType == HER_CHANNEL_LOCAL }
        val privateScope = seed.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        fun sample(value: HerExportSample): HerDialogueSample = HerDialogueSample(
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
            characterInstanceId = seed.characterInstanceId,
            scopeId = ""
        )
        val importedMemoryIds = LinkedHashMap<String, String>()
        val usedMemoryIds = HashSet<String>()
        val importedMemories = file.data.memories.map { value ->
            val requestedId = value.id?.trim().orEmpty()
            val memoryId = if (requestedId.isNotBlank() && requestedId !in usedMemoryIds) {
                requestedId
            } else newHerId("mem")
            if (requestedId.isNotBlank() && requestedId !in importedMemoryIds) {
                importedMemoryIds[requestedId] = memoryId
            }
            usedMemoryIds += memoryId
            val sourceIds = value.sourceMessageIds.orEmpty()
            HerMemory(
                id = memoryId,
                kind = normalizeMemoryKind(value.kind),
                content = value.content,
                importance = value.importance.coerceIn(1, 5),
                occurredAt = value.occurredAt,
                scopeId = privateScope.id,
                sourceMessageIds = sourceIds,
                extractedAt = value.extractedAt,
                confidence = value.confidence.coerceIn(0f, 1f),
                userConfirmed = value.userConfirmed,
                supersededBy = value.supersededBy?.let { importedMemoryIds[it] ?: it },
                revokedAt = value.revokedAt,
                createdAt = value.createdAt,
                updatedAt = value.updatedAt,
                provenanceStatus = if (sourceIds.isNotEmpty()) {
                    HER_PROVENANCE_UNAVAILABLE
                } else HER_PROVENANCE_UNKNOWN
            )
        }
        val usedRevisionIds = HashSet<String>()
        val importedRevisions = file.data.memoryRevisions.orEmpty().mapNotNull { value ->
            val memoryId = importedMemoryIds[value.memoryId] ?: return@mapNotNull null
            val revisionId = value.id?.trim()?.takeIf { it.isNotBlank() && it !in usedRevisionIds }
                ?: newHerId("memrev")
            usedRevisionIds += revisionId
            val sourceIds = value.sourceMessageIds.orEmpty()
            HerMemoryRevision(
                id = revisionId,
                memoryId = memoryId,
                scopeId = privateScope.id,
                action = value.action.ifBlank { HER_MEMORY_REVISION_ACTION_UPDATE },
                content = value.content,
                kind = normalizeMemoryKind(value.kind),
                importance = value.importance.coerceIn(1, 5),
                sourceMessageIds = sourceIds,
                occurredAt = value.occurredAt,
                extractedAt = value.extractedAt,
                provenanceStatus = if (sourceIds.isNotEmpty()) {
                    HER_PROVENANCE_UNAVAILABLE
                } else HER_PROVENANCE_UNKNOWN,
                confidence = value.confidence.coerceIn(0f, 1f),
                userConfirmed = value.userConfirmed,
                supersededBy = value.supersededBy?.let { importedMemoryIds[it] ?: it },
                revokedAt = value.revokedAt,
                reason = value.reason,
                createdAt = value.createdAt
            )
        }.toMutableList()
        val memoriesWithRevisions = importedRevisions.mapTo(HashSet()) { it.memoryId }
        importedMemories.filter { it.id !in memoriesWithRevisions }.forEach { memory ->
            importedRevisions += memory.toMemoryRevision(
                HER_MEMORY_REVISION_ACTION_IMPORT_BASELINE,
                System.currentTimeMillis(),
                "import baseline"
            )
        }
        val imported = seed.copy(
            messages = file.data.messages.map { message ->
                HerChatMessage(
                    role = message.role,
                    content = message.content,
                    createdAt = message.createdAt,
                    proactive = message.proactive,
                    source = "import",
                    scopeId = privateScope.id,
                    channelId = localChannel.id,
                    conversationId = localChannel.id,
                    provenanceStatus = HER_PROVENANCE_UNKNOWN
                )
            },
            memories = importedMemories,
            memoryRevisions = importedRevisions,
            events = file.data.events.map { value ->
                HerEvent(
                    occurredAt = value.occurredAt,
                    summary = value.summary,
                    importance = value.importance,
                    createdAt = value.createdAt,
                    updatedAt = value.updatedAt,
                    scopeId = privateScope.id,
                    provenanceStatus = HER_PROVENANCE_UNKNOWN
                )
            },
            diaries = file.data.diaries.map { value ->
                HerDiary(
                    date = value.date,
                    content = value.content,
                    createdAt = value.createdAt,
                    updatedAt = value.updatedAt,
                    scopeId = privateScope.id,
                    provenanceStatus = HER_PROVENANCE_UNKNOWN
                )
            },
            reflections = file.data.reflections.map { value ->
                HerReflection(
                    periodStart = value.periodStart,
                    periodEnd = value.periodEnd,
                    content = value.content,
                    createdAt = value.createdAt,
                    scopeId = privateScope.id,
                    provenanceStatus = HER_PROVENANCE_UNKNOWN
                )
            },
            selfVersions = file.data.selfVersions.map { value ->
                HerSelfVersion(
                    content = value.content,
                    note = value.note,
                    createdAt = value.createdAt,
                    scopeId = privateScope.id,
                    provenanceStatus = HER_PROVENANCE_UNKNOWN
                )
            },
            dialogueSamples = file.data.dialogueSamples.map(::sample),
            evaluationSamples = file.data.evaluationSamples.map(::sample)
        )
        return normalizeImportedState(imported)
    }

    private fun sample(sample: HerDialogueSample): HerExportSample = HerExportSample(
        userText = sample.userText,
        herText = sample.herText,
        tags = sample.tags,
        starred = sample.starred,
        createdAt = sample.createdAt,
        scenario = sample.scenario,
        mood = sample.mood,
        relationStage = sample.relationStage,
        intensity = sample.intensity,
        targetLength = sample.targetLength,
        behavior = sample.behavior,
        rarity = sample.rarity
    )
}
