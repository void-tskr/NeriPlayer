package com.dsh.unzip.ui.her

internal const val HER_EXPORT_FORMAT = "prologue-her-export"
internal const val HER_EXPORT_VERSION = 3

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
    val kind: String,
    val content: String,
    val importance: Int,
    val occurredAt: Long,
    val confidence: Float,
    val userConfirmed: Boolean,
    val createdAt: Long,
    val updatedAt: Long
)

internal data class HerExportEvent(
    val occurredAt: Long,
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
                        kind = it.kind,
                        content = it.content,
                        importance = it.importance,
                        occurredAt = it.occurredAt ?: it.createdAt,
                        confidence = it.confidence,
                        userConfirmed = it.userConfirmed,
                        createdAt = it.createdAt,
                        updatedAt = it.updatedAt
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
