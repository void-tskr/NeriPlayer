package com.dsh.unzip.ui.her

import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/**
 * 1.3.0 → 1.4.0 数据迁移。所有旧字段缺失都按默认值补齐；无法识别的类型原样保留。
 */
internal object PrologueHerMigration {
    private val gson = GsonBuilder().disableHtmlEscaping().create()

    /** 解析并迁移；解析失败抛出异常，调用方不得把失败当成空 State。 */
    internal fun parseState(json: String): HerState = migrate(parseStateRaw(json))

    /** 只解析旧/当前字段，不执行迁移；用于区分解析失败与迁移失败。 */
    internal fun parseStateRaw(json: String): HerState {
        val parsed = runCatching { JsonParser.parseString(json) }.getOrElse {
            throw IllegalArgumentException("state JSON is invalid", it)
        }
        if (!parsed.isJsonObject) {
            throw IllegalArgumentException("state JSON root is not an object")
        }
        val actual = parsed.asJsonObject
        val hasLegacyMarker = actual.has("legacyMigrationVersion")
        val defaults = gson.toJsonTree(HerState()).asJsonObject
        val merged = mergeDefaults(actual, defaults)
        val state = gson.fromJson(merged, HerState::class.java)
            ?: throw IllegalArgumentException("state JSON could not be mapped to HerState")
        // A raw pre-Stage-3 state did not carry the migration marker. Treat missing
        // marker as 0 so schema 3 states from Stage 2 trigger the complete migration.
        return if (hasLegacyMarker) state else state.copy(legacyMigrationVersion = 0)
    }

    /** 递归补齐缺失字段；数组保持原样。 */
    private fun mergeDefaults(actual: JsonObject, defaults: JsonObject): JsonObject {
        val result = JsonObject()
        for ((key, defaultElement) in defaults.entrySet()) {
            val value = actual.get(key)
            if (value == null || value.isJsonNull) {
                result.add(key, defaultElement)
            } else if (value.isJsonObject && defaultElement.isJsonObject) {
                result.add(key, mergeDefaults(value.asJsonObject, defaultElement.asJsonObject))
            } else {
                result.add(key, value)
            }
        }
        for ((key, value) in actual.entrySet()) {
            if (!defaults.has(key)) result.add(key, value)
        }
        return result
    }

    internal fun migrate(
        state: HerState,
        migrationId: String = newHerId("mig"),
        backupRef: String? = null,
        startedAt: Long = System.currentTimeMillis(),
        exclusions: List<HerMigrationExclusionAudit> = emptyList()
    ): HerState {
        val needsLegacyMigration = state.examples.isNotEmpty() ||
            PrologueHerLegacyMigration.needed(state)
        val memories = state.memories.map(::normalizeMemory)
        val existing = state.dialogueSamples.map(::normalizeSample)
        val seenIds = existing.map { it.id }.toMutableSet()
        val seenKeys = existing.map { sampleKey(it) }.toMutableSet()
        val legacy = ArrayList<HerDialogueSample>()
        state.examples.forEach { example ->
            if (example.userText.isBlank() || example.assistantText.isBlank()) return@forEach
            val sample = normalizeSample(
                HerDialogueSample(
                    id = example.id,
                    userText = example.userText,
                    herText = example.assistantText,
                    tags = example.tags,
                    starred = example.starred,
                    createdAt = example.createdAt,
                    scenario = "legacy",
                    behavior = "legacy",
                    containsFact = true,
                    reviewStatus = "approved",
                    source = "legacy_state"
                )
            )
            val key = sampleKey(sample)
            if (sample.id in seenIds || key in seenKeys) return@forEach
            seenIds += sample.id
            seenKeys += key
            legacy += sample
        }
        val samples = existing + legacy
        val evaluation = state.evaluationSamples.map(::normalizeSample)

        val dynamic = state.dynamicState
        val mood = dynamic.mood
        val interaction = dynamic.interaction
        val relationship = dynamic.relationship
        val normalizedDynamic = dynamic.copy(
            mood = mood.copy(
                name = mood.name.takeIf { it in HerMoodLabels } ?: "calm",
                intensity = mood.intensity.coerceIn(0, 100),
                patience = mood.patience.coerceIn(0, 100)
            ),
            interaction = interaction.copy(
                posture = interaction.posture.takeIf { it.isNotBlank() } ?: "平静",
                topicInterest = interaction.topicInterest.coerceIn(0f, 1f),
                temporaryGrudge = interaction.temporaryGrudge.coerceIn(0f, 1f)
            ),
            relationship = relationship.copy(
                familiarity = relationship.familiarity.coerceIn(0, 100),
                trust = relationship.trust.coerceIn(0, 100),
                closeness = relationship.closeness.coerceIn(0, 100)
            )
        )
        val migrated = state.copy(
            examples = emptyList(),
            memories = memories,
            dynamicState = normalizedDynamic,
            dialogueSamples = samples,
            evaluationSamples = evaluation,
            settings = normalizeSettings(state.settings)
        )
        val normalized = PrologueHerIdentityBootstrap.ensureLocalIdentity(migrated)
        return if (needsLegacyMigration) {
            PrologueHerLegacyMigration.migrate(
                state = normalized,
                migrationId = migrationId,
                backupRef = backupRef,
                startedAt = startedAt,
                exclusions = exclusions
            )
        } else {
            normalized
        }
    }

    private fun normalizeMemory(memory: HerMemory): HerMemory = memory.copy(
        kind = normalizeMemoryKind(memory.kind),
        content = memory.content.trim(),
        importance = memory.importance.coerceIn(1, 5),
        occurredAt = memory.occurredAt ?: memory.createdAt,
        confidence = if (memory.confidence.isNaN() || memory.confidence <= 0f) {
            1f
        } else {
            memory.confidence.coerceIn(0f, 1f)
        },
        supersededBy = memory.supersededBy?.takeIf { it.isNotBlank() },
        sourceMessageId = memory.sourceMessageId?.takeIf { it.isNotBlank() }
    )

    private fun normalizeSample(sample: HerDialogueSample): HerDialogueSample = sample.copy(
        userText = sample.userText.trim(),
        herText = sample.herText.trim(),
        tags = sample.tags.filter { it.isNotBlank() },
        scenario = sample.scenario.trim(),
        mood = sample.mood.trim(),
        relationStage = sample.relationStage.trim(),
        intensity = sample.intensity.coerceIn(1, 5),
        targetLength = sample.targetLength.coerceAtLeast(0),
        behavior = sample.behavior.trim(),
        rarity = sample.rarity.coerceIn(1, 5),
        reviewStatus = when (sample.reviewStatus.trim().lowercase()) {
            "approved" -> "approved"
            "rejected" -> "rejected"
            else -> "candidate"
        },
        source = sample.source.trim().ifBlank { "manual" }
    )

    private fun normalizeSettings(settings: HerSettings): HerSettings {
        val cloud = settings.cloud
        val qq = settings.qq
        return settings.copy(
            cloud = cloud.copy(
                decisionModel = cloud.decisionModel.trim(),
                embeddingModel = cloud.embeddingModel.trim()
                    .ifBlank { "BAAI/bge-m3" }
            ),
            qq = qq.copy(
                groupActiveIntervalMinutes = qq.groupActiveIntervalMinutes
                    .takeIf { it > 0 }?.coerceIn(1, 24 * 60) ?: 60,
                groupActiveDailyLimit = qq.groupActiveDailyLimit
                    .takeIf { it > 0 }?.coerceIn(1, 100) ?: 10,
                groupContextSize = qq.groupContextSize
                    .takeIf { it > 0 }?.coerceIn(4, 60) ?: 20
            ),
            activeIntervalMinutes = settings.activeIntervalMinutes
                .takeIf { it > 0 }?.coerceIn(15, 24 * 60) ?: 360,
            activeDailyLimit = settings.activeDailyLimit
                .takeIf { it > 0 }?.coerceIn(1, 50) ?: 2,
            activeQuietStart = settings.activeQuietStart.coerceIn(0, 23),
            activeQuietEnd = settings.activeQuietEnd.coerceIn(0, 23),
            debug = settings.debug.copy(
                mode = settings.debug.mode.trim().uppercase()
                    .takeIf { it in HER_DEBUG_MODES } ?: HER_DEBUG_MODE_NORMAL,
                fixedSampleIds = settings.debug.fixedSampleIds.trim()
            )
        )
    }

    internal fun sampleKey(sample: HerDialogueSample): String = sampleKey(sample.userText, sample.herText)

    internal fun sampleKey(userText: String, herText: String): String {
        val user = userText.trim().replace(Regex("\\s+"), " ")
        val her = herText.trim().replace(Regex("\\s+"), " ")
        return "$user\u0000$her"
    }
}
