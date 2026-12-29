package com.dsh.unzip.ui.her

import com.google.gson.JsonObject
import com.google.gson.JsonParser

/**
 * 决策 JSON 的确定性解析、状态投影、范围/幅度校验与本地衰减。
 * 长期关系值不在这里由模型直接修改。
 */
internal object PrologueHerStateEngine {
    private val replyLengths = setOf("short", "medium", "long")

    internal fun defaultDecision(current: HerDynamicState): HerDecision = HerDecision(
        scenario = "日常聊天",
        behavior = "陪伴回应",
        posture = normalizeHerPosture(current.interaction.posture).orEmpty().ifBlank { "平静" },
        suggestedMood = current.mood.name.takeIf { it in HerMoodLabels } ?: "calm",
        replyLength = "short",
        recall = false,
        comfort = false,
        continueTopic = true,
        jokeIntensity = 0,
        reason = "默认决策",
        stateDelta = HerStateDelta(suggestedMood = current.mood.name)
    )

    internal data class HerDecisionParse(
        val decision: HerDecision,
        val valid: Boolean,
        val error: String?,
        val warnings: List<String> = emptyList()
    )

    internal fun parseDecision(raw: String, current: HerDynamicState): HerDecision =
        parseDecisionDetailed(raw, current).decision

    /** 带合法性标记的解析；生产逻辑仍使用同一个解析结果，行为不变。 */
    internal fun parseDecisionDetailed(raw: String, current: HerDynamicState): HerDecisionParse {
        val default = defaultDecision(current)
        val json = extractJsonObject(raw)
            ?: return HerDecisionParse(default, false, "决策输出不是 JSON 对象")
        val warnings = mutableListOf<String>()
        return runCatching {
            fun string(key: String): String? =
                json.get(key)?.takeIf { !it.isJsonNull }?.let { runCatching { it.asString }.getOrNull() }
            fun bool(key: String): Boolean? =
                json.get(key)?.takeIf { !it.isJsonNull }?.let { runCatching { it.asBoolean }.getOrNull() }
            fun int(key: String): Int? =
                json.get(key)?.takeIf { !it.isJsonNull }?.let { runCatching { it.asInt }.getOrNull() }

            val deltaJson = json.get("stateDelta")?.takeIf {
                it.isJsonObject
            }?.asJsonObject ?: JsonObject()
            fun deltaString(key: String): String? =
                deltaJson.get(key)?.takeIf { !it.isJsonNull }?.let { runCatching { it.asString }.getOrNull() }
            fun deltaInt(key: String): Int? =
                deltaJson.get(key)?.takeIf { !it.isJsonNull }?.let { runCatching { it.asInt }.getOrNull() }
            fun deltaFloat(key: String): Float? =
                deltaJson.get(key)?.takeIf { !it.isJsonNull }?.let { runCatching { it.asFloat }.getOrNull() }

            fun mood(value: String?, field: String): String? {
                if (value.isNullOrBlank()) return null
                val normalized = normalizeHerMood(value)
                if (normalized == null) {
                    warnings += "$field=$value 无法识别，使用默认情绪"
                    return null
                }
                if (normalized != value) warnings += "$field=$value 已映射为 $normalized"
                return normalized
            }
            fun posture(value: String?, field: String): String? {
                if (value.isNullOrBlank()) return null
                val normalized = normalizeHerPosture(value)
                if (normalized != value) warnings += "$field=$value 已统一为 $normalized"
                return normalized
            }
            val topMood = mood(string("suggestedMood"), "suggestedMood")
            val deltaSuggested = mood(deltaString("suggestedMood"), "stateDelta.suggestedMood")
            val deltaMood = mood(deltaString("mood"), "stateDelta.mood")
            val suggested = topMood ?: deltaSuggested ?: deltaMood ?: default.suggestedMood
            val topPosture = posture(string("posture"), "posture")
            val deltaPosture = posture(deltaString("posture"), "stateDelta.posture")
            val rawReplyLength = string("replyLength")
            val replyLength = if (rawReplyLength.isNullOrBlank()) {
                default.replyLength
            } else if (rawReplyLength in replyLengths) {
                rawReplyLength
            } else {
                warnings += "replyLength=$rawReplyLength 无法识别，使用默认长度"
                default.replyLength
            }
            val rawRecall = bool("recall")
            HerDecision(
                scenario = string("scenario")?.trim()?.take(40).orEmpty().ifBlank { default.scenario },
                behavior = string("behavior")?.trim()?.take(40).orEmpty().ifBlank { default.behavior },
                posture = topPosture ?: default.posture,
                suggestedMood = suggested,
                replyLength = replyLength,
                recall = rawRecall ?: false,
                recallExplicit = rawRecall != null,
                comfort = bool("comfort") ?: false,
                continueTopic = bool("continueTopic") ?: false,
                jokeIntensity = (int("jokeIntensity") ?: 0).coerceIn(0, 3),
                reason = string("reason")?.trim()?.take(24).orEmpty(),
                stateDelta = HerStateDelta(
                    mood = deltaMood,
                    suggestedMood = deltaSuggested ?: deltaMood,
                    moodIntensity = deltaInt("moodIntensity"),
                    patience = deltaInt("patience"),
                    posture = deltaPosture,
                    topicInterest = deltaFloat("topicInterest"),
                    temporaryGrudge = deltaFloat("temporaryGrudge"),
                    jokeCooldownMinutes = deltaInt("jokeCooldownMinutes")
                ),
                cognitive = PrologueHerCognition.parseAppraisalFromJson(json)
            )
        }.fold(
            onSuccess = { HerDecisionParse(it, true, null, warnings.toList()) },
            onFailure = {
                HerDecisionParse(default, false, it.message ?: "决策 JSON 解析失败", warnings.toList())
            }
        )
    }

    private fun extractJsonObject(raw: String): JsonObject? {
        var text = raw.trim()
        if (text.startsWith("```")) {
            text = text.removePrefix("```json").removePrefix("```").trim()
            if (text.endsWith("```")) text = text.removeSuffix("```").trim()
        }
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return runCatching { JsonParser.parseString(text.substring(start, end + 1)).asJsonObject }.getOrNull()
    }

    internal fun project(
        current: HerDynamicState,
        decision: HerDecision,
        now: Long = System.currentTimeMillis()
    ): HerDynamicState {
        val delta = decision.stateDelta
        val moodName = (delta.suggestedMood ?: delta.mood ?: decision.suggestedMood)
            .takeIf { it in HerMoodLabels } ?: current.mood.name.takeIf { it in HerMoodLabels } ?: "calm"
        val nextIntensity = clampChange(
            current.mood.intensity,
            delta.moodIntensity ?: current.mood.intensity,
            maxStep = 25,
            min = 0,
            max = 100
        )
        val nextPatience = clampChange(
            current.mood.patience,
            delta.patience ?: current.mood.patience,
            maxStep = 20,
            min = 0,
            max = 100
        )
        val nextTopic = clampChangeFloat(
            current.interaction.topicInterest,
            delta.topicInterest ?: current.interaction.topicInterest,
            maxStep = 0.30f,
            min = 0f,
            max = 1f
        )
        val nextGrudge = clampChangeFloat(
            current.interaction.temporaryGrudge,
            delta.temporaryGrudge ?: current.interaction.temporaryGrudge,
            maxStep = 0.25f,
            min = 0f,
            max = 1f
        )
        val posture = (delta.posture ?: decision.posture).trim().take(12)
            .ifBlank { current.interaction.posture.ifBlank { "平静" } }
        val cooldown = when {
            delta.jokeCooldownMinutes != null -> {
                val minutes = delta.jokeCooldownMinutes!!.coerceIn(0, 24 * 60)
                if (minutes <= 0) null else now + minutes * 60_000L
            }
            else -> current.interaction.jokeCooldownUntil
        }
        return current.copy(
            mood = current.mood.copy(
                name = moodName,
                intensity = nextIntensity,
                patience = nextPatience
            ),
            interaction = current.interaction.copy(
                posture = posture,
                topicInterest = nextTopic,
                temporaryGrudge = nextGrudge,
                jokeCooldownUntil = cooldown
            ),
            // relationship 不由本轮决策修改，长期变化留给反思/重要事件/用户确认。
            updatedAt = now
        )
    }

    /** 回复成功后提交，并只用本地规则做冷却/衰减/交互时间更新。 */
    internal fun commit(projected: HerDynamicState, now: Long = System.currentTimeMillis()): HerDynamicState =
        projected.copy(
            mood = projected.mood.copy(
                intensity = (projected.mood.intensity * 0.95f).toInt().coerceIn(0, 100),
                patience = (projected.mood.patience + 2).coerceIn(0, 100)
            ),
            interaction = projected.interaction.copy(
                topicInterest = (projected.interaction.topicInterest * 0.90f).coerceIn(0f, 1f),
                temporaryGrudge = (projected.interaction.temporaryGrudge * 0.80f).coerceIn(0f, 1f),
                lastInteractionAt = now,
                lastActiveMessageAt = now
            ),
            updatedAt = now
        )

    private fun clampChange(current: Int, target: Int, maxStep: Int, min: Int, max: Int): Int {
        val clampedTarget = target.coerceIn(min, max)
        return clampedTarget.coerceIn(current - maxStep, current + maxStep).coerceIn(min, max)
    }

    private fun clampChangeFloat(current: Float, target: Float, maxStep: Float, min: Float, max: Float): Float {
        val clampedTarget = target.coerceIn(min, max)
        return clampedTarget.coerceIn(current - maxStep, current + maxStep).coerceIn(min, max)
    }
}
