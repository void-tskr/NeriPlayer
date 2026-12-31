package com.dsh.unzip.ui.her

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** Right-side primary tabs of the character status center. */
internal enum class HerStatusModule(val label: String) {
    HEALTH("身心"),
    BRAIN("脑区"),
    SELF("自我"),
    MEMORY("记忆"),
    INNER_WORLD("内部世界")
}

internal const val HER_STATUS_LAYER_ALL = "all"
internal const val HER_STATUS_MEMORY_PAGE_SIZE = 24

/**
 * One real value rendered in a status card. [fraction] is only set when the
 * value has a defined 0..1 domain. [available] = false means the underlying
 * model has no field/record yet; the UI shows an explicit empty/unsupported
 * state instead of fabricating a number.
 */
internal data class HerStatusMetricUi(
    val label: String,
    val value: String,
    val fraction: Float? = null,
    val note: String = "",
    val available: Boolean = true
)

internal data class HerStatusDetailGroupUi(
    val title: String,
    val lines: List<String>,
    val emptyText: String = "暂无记录"
)

internal data class HerStatusEmotionUi(
    val key: String,
    val label: String,
    val current: Float,
    val fast: Float,
    val tail: Float
)

internal data class HerStatusMoodUi(
    val label: String,
    val description: String,
    val baselineLabel: String,
    val shiftLabel: String
)

internal data class HerStatusUnknownActionUi(
    val actionId: String = "",
    val actionType: String = "",
    val summary: String = "",
    val since: Long = 0L,
    val sinceLabel: String = "",
    val capacityState: String = HER_UNKNOWN_CAPACITY_NONE,
    val reviewState: String = HER_UNKNOWN_REVIEW_NONE,
    val intentionId: String? = null
)

internal data class HerStatusHealthUi(
    val available: Boolean,
    val metrics: List<HerStatusMetricUi> = emptyList(),
    val emotions: List<HerStatusEmotionUi> = emptyList(),
    val mood: HerStatusMoodUi = HerStatusMoodUi("未记录", "还没有身心状态记录", "", ""),
    val bodyClock: List<HerStatusMetricUi> = emptyList(),
    val unknownActions: List<HerStatusUnknownActionUi> = emptyList(),
    val details: List<HerStatusDetailGroupUi> = emptyList()
)

internal data class HerRecentFeelingUi(
    val available: Boolean = false,
    val summary: String = "",
    val sourceLabel: String = "",
    val timeLabel: String = "",
    val sourceExcerpt: String = "",
    val intensity: Float = 0f,
    val topEmotion: String = ""
)

internal data class HerStatusBrainUi(
    val available: Boolean,
    val metrics: List<HerStatusMetricUi> = emptyList(),
    val activities: List<HerStatusMetricUi> = emptyList(),
    val recentTitle: String = "",
    val recentType: String = "",
    val recentTime: String = "",
    val recentSource: String = "",
    val recentDescription: String = "",
    val recentAvailable: Boolean = false,
    val details: List<HerStatusDetailGroupUi> = emptyList()
)

internal data class HerStatusReflectionUi(
    val available: Boolean = false,
    val id: String = "",
    val content: String = "",
    val timeLabel: String = "",
    val sourceLabel: String = "",
    val provenanceLabel: String = "",
    val detail: String = ""
)

internal data class HerStatusNeedUi(
    val key: String,
    val label: String,
    val level: Float,
    val setpoint: Float,
    val offset: Float,
    val valueLabel: String,
    val statusLabel: String
)

internal data class HerStatusSelfUi(
    val available: Boolean,
    val metrics: List<HerStatusMetricUi> = emptyList(),
    val tendencies: List<HerStatusMetricUi> = emptyList(),
    val reflection: HerStatusReflectionUi = HerStatusReflectionUi(),
    val needs: List<HerStatusNeedUi> = emptyList(),
    val details: List<HerStatusDetailGroupUi> = emptyList()
)

internal data class HerStatusMemoryOverviewUi(
    val available: Boolean = false,
    val accessibleTotal: Int = 0,
    val activeCount: Int = 0,
    val pendingCount: Int = 0,
    val confirmedCount: Int = 0,
    val kindCounts: List<Pair<String, Int>> = emptyList(),
    val layerCounts: List<Pair<String, Int>> = emptyList(),
    val statusText: String = ""
)

internal data class HerStatusLeftUi(
    val accessDenied: Boolean = false,
    val activityLabel: String = "",
    val headline: String = "",
    val description: String = "",
    val recentFeeling: HerRecentFeelingUi = HerRecentFeelingUi(),
    val memoryCount: Int = 0,
    val graphNodeCount: Int = 0,
    val thoughtCount: Int? = null,
    val statsNote: String = ""
)

internal data class HerStatusCenterUi(
    val scopeId: String = "",
    val accessDenied: Boolean = false,
    val left: HerStatusLeftUi = HerStatusLeftUi(accessDenied = true),
    val health: HerStatusHealthUi = HerStatusHealthUi(available = false),
    val brain: HerStatusBrainUi = HerStatusBrainUi(available = false),
    val self: HerStatusSelfUi = HerStatusSelfUi(available = false),
    val memory: HerStatusMemoryOverviewUi = HerStatusMemoryOverviewUi()
)

internal data class HerStatusMemoryQuery(
    val query: String = "",
    val kind: String = HER_MEMORY_FILTER_ALL,
    val layer: String = HER_STATUS_LAYER_ALL,
    val status: String = HER_MEMORY_FILTER_ALL
)

internal data class HerStatusMemoryPageUi(
    val scopeId: String = "",
    val items: List<HerMemory> = emptyList(),
    val total: Int = 0,
    val runtimeEntries: List<HerMemoryLayerEntryUi> = emptyList(),
    val runtimeTotal: Int = 0,
    val denied: Boolean = false,
    val layer: String = HER_STATUS_LAYER_ALL
)

internal data class HerStatusSourceMessageUi(
    val id: String,
    val roleLabel: String,
    val timeLabel: String,
    val channelLabel: String,
    val content: String,
    val provenanceLabel: String
)

internal data class HerStatusRelatedMemoryUi(
    val memory: HerMemory,
    val relationLabel: String,
    val weight: Float
)

internal data class HerStatusEmotionLinkUi(
    val id: String,
    val dims: List<Pair<String, Float>>,
    val intensity: Float,
    val timeLabel: String,
    val sourceMessageId: String?,
    val sourceExcerpt: String
)

internal data class HerStatusMemoryDetailUi(
    val memory: HerMemory,
    val detail: HerMemoryDetailUi,
    val layerTitle: String,
    val layerSource: String,
    val typeLabel: String,
    val statusLabel: String,
    val createdLabel: String,
    val updatedLabel: String,
    val scopeLabel: String,
    val sourceMessages: List<HerStatusSourceMessageUi>,
    val sourceEvents: List<HerMemoryEvidenceEventUi>,
    val sourceNote: String,
    val relatedMemories: List<HerStatusRelatedMemoryUi>,
    val graphNodeCount: Int,
    val graphEdgeCount: Int,
    val emotionLinks: List<HerStatusEmotionLinkUi>,
    val canModify: Boolean,
    val canConfirm: Boolean,
    val canErase: Boolean
)

private val STATUS_EMOTION_LABELS = mapOf(
    "喜" to "喜悦", "怒" to "愤怒", "忧" to "忧虑", "思" to "思虑",
    "悲" to "悲伤", "恐" to "恐惧", "惊" to "惊讶", "羞愧" to "羞愧",
    "内疚" to "内疚", "自豪" to "自豪", "感激" to "感激", "孤单" to "孤单",
    "无聊" to "无聊"
)

internal fun herStatusEmotionLabel(key: String): String =
    STATUS_EMOTION_LABELS[key] ?: key

private fun statusValidAccess(state: HerState, access: HerAccessContext?): Boolean {
    if (access == null) return false
    if (validateAccessInState(state, access) !is HerAccessValidation.Valid) return false
    val scopeId = access.scopeId?.takeIf { it.isNotBlank() } ?: return false
    if (scopeId == HER_SCOPE_UNRESOLVED || !access.canReadScope(scopeId)) return false
    return state.identity.scopes.any { it.id == scopeId }
}

internal fun buildHerStatusGraph(
    state: HerState,
    access: HerAccessContext?,
    now: Long = System.currentTimeMillis()
): HerScopeMemoryGraph? {
    if (!statusValidAccess(state, access)) return null
    val scopeId = access?.scopeId?.takeIf { it.isNotBlank() } ?: return null
    return PrologueHerMemoryGraph.build(state, scopeId, now)
}

private fun clamp01(value: Float): Float =
    if (!value.isFinite()) 0f else value.coerceIn(0f, 1f)

internal fun statusPercent(value: Float?): String =
    if (value == null) "—" else "${(clamp01(value) * 100f).roundToInt().coerceIn(0, 100)}%"

private fun statusSigned(value: Float): String = String.format(Locale.US, "%+.2f", value)

private fun statusDecimal(value: Float): String = String.format(Locale.US, "%.2f", value)

private fun statusTime(epochMillis: Long?, withDate: Boolean = true): String {
    if (epochMillis == null || epochMillis <= 0L) return "未记录"
    val instant = Instant.ofEpochMilli(epochMillis)
    val date = if (withDate) "M月d日 " else ""
    return DateTimeFormatter.ofPattern("${date}HH:mm", Locale.CHINA)
        .format(instant.atZone(ZoneId.systemDefault()))
}

private fun statusTimeOfDay(now: Long): String {
    val hour = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).hour
    return when (hour) {
        in 5..8 -> "清晨"
        in 9..11 -> "上午"
        in 12..13 -> "中午"
        in 14..17 -> "下午"
        in 18..22 -> "傍晚"
        else -> "夜间"
    }
}

private fun statusMoodHeadline(label: String): String = when (label) {
    "很好" -> "很开心"
    "不错" -> "有点开心"
    "平和" -> "很平静"
    "有点低落" -> "有点低落"
    "很低落" -> "有些难过"
    else -> "此刻安静"
}

private fun statusEmotionDescription(scope: HerCognitionScopeState?, projection: HerCognitionProjection?): String {
    if (scope == null || projection == null) return "她还没有留下此刻的内在状态。"
    val top = scope.emotion.dims.entries
        .filter { it.key in STATUS_EMOTION_LABELS && it.value > 0.02f }
        .sortedByDescending { it.value }
        .take(2)
        .map { herStatusEmotionLabel(it.key) to it.value }
    if (top.isEmpty()) return "此刻心里很安静。"
    val names = top.joinToString("、") { herStatusEmotionLabel(it.first) }
    val negative = top.any { it.first in PrologueHerCognitionEngine.NEGATIVE_EMOTIONS }
    return if (negative) "$names 还在心里停留。" else "带着一点$names，心里轻轻的。"
}

private fun statusRecentFeeling(
    state: HerState,
    access: HerAccessContext,
    scopeId: String,
    now: Long
): HerRecentFeelingUi {
    val scope = state.cognition.scopes[scopeId] ?: return HerRecentFeelingUi()
    val link = scope.memoryLinks
        .filter { it.scopeId == scopeId }
        .sortedByDescending { maxOf(it.updatedAt, it.createdAt) }
        .firstOrNull() ?: return HerRecentFeelingUi()
    val dims = link.dims.entries
        .filter { it.key in STATUS_EMOTION_LABELS && it.value > 0.001f }
        .sortedByDescending { it.value }
    val top = dims.firstOrNull()
    val summary = if (top != null) {
        val names = dims.take(2).joinToString("、") { herStatusEmotionLabel(it.key) }
        "最近一次体验里，${herStatusEmotionLabel(top.key)}较明显（${statusPercent(top.value)}）" +
            if (dims.size > 1) "，也带着 $names。" else "。"
    } else if (link.intensity > 0.001f) {
        "记录到一次强度 ${statusPercent(link.intensity)} 的情绪体验。"
    } else {
        "记录到一次情绪体验，但强度和维度未保存。"
    }
    val sourceMessage = link.sourceMessageId?.let { messageId ->
        state.messages.firstOrNull {
            it.id == messageId && it.scopeId == scopeId && access.canReadScope(it.scopeId)
        }
    }
    val sourceLabel = when {
        sourceMessage != null ->
            "${roleLabel(sourceMessage.role)} · ${herMemoryChannelLabel(sourceMessage.channelId, state)}"
        link.memoryIds.isNotEmpty() || link.eventIds.isNotEmpty() ->
            "情绪体验关联 · 记忆 ${link.memoryIds.size} 条 / 事件 ${link.eventIds.size} 条"
        else -> "情绪体验记录"
    }
    val excerpt = sourceMessage?.content?.take(80).orEmpty().ifBlank {
        (link.memoryIds.asSequence().mapNotNull { id ->
            state.memories.firstOrNull {
                it.id == id && it.scopeId == scopeId && access.canReadScope(it.scopeId)
            }?.content
        }.firstOrNull() ?: link.eventIds.asSequence().mapNotNull { id ->
            state.events.firstOrNull {
                it.id == id && it.scopeId == scopeId && access.canReadScope(it.scopeId)
            }?.summary
        }.firstOrNull()).orEmpty().take(80)
    }
    return HerRecentFeelingUi(
        available = true,
        summary = summary,
        sourceLabel = sourceLabel,
        timeLabel = statusTime(link.updatedAt.takeIf { it > 0L } ?: link.createdAt),
        sourceExcerpt = excerpt,
        intensity = clamp01(link.intensity),
        topEmotion = top?.let { herStatusEmotionLabel(it.key) }.orEmpty()
    )
}

private fun buildHealth(
    state: HerState,
    scope: HerCognitionScopeState?,
    projection: HerCognitionProjection?,
    now: Long
): HerStatusHealthUi {
    if (scope == null || projection == null) {
        return HerStatusHealthUi(available = false)
    }
    val energy = clamp01(projection.energy)
    val fatigue = clamp01(1f - energy)
    val emotion = scope.emotion
    val baseline = 0.5f * emotion.drift
    val shift = (emotion.mood - baseline).coerceIn(-1f, 1f)
    val sleep = state.characterBody.sleep
    val hasSleep = sleep.lastAdvancedAt > 0L
    val pressure = sleep.pressure.toFloat().coerceIn(0f, 1f)
    val sleepiness = if (hasSleep) HerStatusMetricUi(
        label = "困意", value = statusPercent(pressure), fraction = pressure,
        note = "1.8 连续时间 SleepPressure 模型；清醒积累/睡眠恢复"
    ) else HerStatusMetricUi(
        label = "困意", value = "—", fraction = null,
        note = "尚无 1.8 睡眠压力推进记录", available = false
    )
    val scopeId = scope.scopeId
    val activeDesires = state.motivation.desires.filter {
        it.scopeId == scopeId && it.status == HerDesireStatus.ACTIVE
    }
    val topDesire = activeDesires.maxByOrNull { it.intensity }
    val boredom = state.motivation.boredom[scopeId]
    val novelty = state.motivation.novelty[scopeId]
    val frame = state.motivation.lastDriveFrame?.takeIf { it.scopeId == scopeId }
    val unknownCount = state.behavior.intents.values.count {
        it.scopeId == scopeId && it.status == HER_ACTION_STATUS_UNKNOWN
    }
    val roleBudget = state.behavior.roleGlobalOutreachBudget
    val budgetUsed = roleBudget.globalOutreachCountToday + roleBudget.globalReservedCountToday
    val activeGoal = scope.innerWorld.goals.filter { it.status == HerGoalStatus.ACTIVE }
        .maxByOrNull { it.priority }
    val pendingActions = state.behavior.intents.values.filter {
        it.scopeId == scopeId && it.status !in setOf(
            HER_ACTION_STATUS_COMPLETED, HER_ACTION_STATUS_FAILED,
            HER_ACTION_STATUS_CANCELLED, HER_ACTION_STATUS_EXPIRED
        )
    }
    val lastAction = state.behavior.history.lastOrNull { it.scopeId == scopeId }
    val metrics = listOf(
        HerStatusMetricUi("精力", statusPercent(energy), energy, "认知投影能量（模拟）"),
        sleepiness,
        HerStatusMetricUi("疲劳", statusPercent(fatigue), fatigue, "1 - 内在能量（推导）"),
        HerStatusMetricUi("心境变化", statusSigned(shift), null, "当前心境 - 长期基线 0.5×drift"),
        HerStatusMetricUi(
            "主要欲望", topDesire?.proposition?.take(14)?.ifBlank { "—" } ?: "无",
            topDesire?.intensity?.coerceIn(0f, 1f), "当前 Scope 的 ACTIVE Desire 拉力（真实证据形成）"
        ),
        HerStatusMetricUi(
            "无聊", boredom?.let { statusPercent(it.level.toFloat()) } ?: "—",
            boredom?.level?.toFloat()?.coerceIn(0f, 1f), "真实时间/投入积累；睡眠期间不累积"
        ),
        HerStatusMetricUi(
            "新奇", novelty?.let { statusPercent(it.level.toFloat()) } ?: "—",
            novelty?.level?.toFloat()?.coerceIn(0f, 1f), "去重刺激与衰减后的 Novelty"
        ),
        HerStatusMetricUi(
            "当前驱动力", frame?.primary?.ifBlank { "—" } ?: "—", null,
            "确定性 DriveFrame；不调用 LLM"
        ),
        HerStatusMetricUi(
            "当前目标", activeGoal?.title?.take(14)?.ifBlank { "—" } ?: "无",
            activeGoal?.priority?.coerceIn(0f, 1f), "InnerWorld ACTIVE Goal（Scope 私有）",
            available = activeGoal != null
        ),
        HerStatusMetricUi(
            "待执行行为", pendingActions.size.toString(), null,
            pendingActions.firstOrNull()?.let { "${it.actionType} · ${it.status}" } ?: "当前无待执行 ActionIntent"
        ),
        HerStatusMetricUi(
            "最近行为结果", lastAction?.finalStatus?.ifBlank { "—" } ?: "—", null,
            lastAction?.let { "原因：${it.reasonCode.ifBlank { "无" }}" } ?: "暂无行为历史"
        ),
        HerStatusMetricUi(
            "UNKNOWN", unknownCount.toString(), null,
            "结果未确认的 Action；不自动重发/不伪造成功或失败"
        ),
        HerStatusMetricUi(
            "角色全局预算", "$budgetUsed/${roleBudget.globalDailyLimit}", null,
            "跨所有私人 Scope/通道共用；每 Scope 另有通道预算"
        )
    )
    val ordered = emotion.dims.keys + emotion.fastDims.keys
    val emotions = ordered.distinct()
        .filter { it in STATUS_EMOTION_LABELS }
        .map { key ->
            val current = clamp01(emotion.dims[key] ?: 0f)
            val fast = clamp01(emotion.fastDims[key] ?: 0f).coerceAtMost(current)
            HerStatusEmotionUi(
                key = key,
                label = herStatusEmotionLabel(key),
                current = current,
                fast = fast,
                tail = clamp01(current - fast)
            )
        }
        .sortedWith(compareByDescending<HerStatusEmotionUi> { it.current }.thenBy { it.key })
    val mood = HerStatusMoodUi(
        label = projection.moodLabel,
        description = if (emotions.isEmpty()) "当前没有显著情绪维度" else
            "主导情绪：" + emotions.take(3).joinToString("、") {
                "${it.label} ${statusDecimal(it.current)}"
            },
        baselineLabel = "长期基线 ${statusDecimal(baseline)}",
        shiftLabel = "当前偏移 ${statusSigned(shift)}"
    )
    val lastSleep = scope.lastSleepAt
    val bodyClock = listOf(
        HerStatusMetricUi(
            "当前时段", statusTimeOfDay(now), null,
            "设备本地时钟，用于阶段标签，不是模型生理指标"
        ),
        HerStatusMetricUi(
            "睡眠状态", if (hasSleep) (if (sleep.mode == HerSleepMode.ASLEEP) "睡眠中" else "清醒") else "未记录",
            null, "角色级 SleepPressure 状态（不是锁屏/后台）"
        ),
        HerStatusMetricUi(
            "最近醒来", sleep.lastWakeAt?.let { statusTime(it) } ?: "未记录",
            null, "最近一次显式/策略唤醒时间"
        ),
        HerStatusMetricUi(
            "最近休息", if (lastSleep != null && lastSleep > 0L) statusTime(lastSleep) else "未记录",
            null, "认知状态中记录的最近一次 Sleep 维护时间"
        ),
        HerStatusMetricUi(
            "注意力", statusPercent((projection.neurochemEffects.neSelect + 0.6f) / 1.4f),
            clamp01((projection.neurochemEffects.neSelect + 0.6f) / 1.4f),
            "选择性注意调制 (neSelect+0.6)/1.4（推导）"
        ),
        HerStatusMetricUi(
            "脑力疲劳", statusPercent(fatigue), fatigue, "与内部能量同一推导来源"
        ),
        sleepiness
    )
    val detailLines = listOf(
        "内在能量：${statusPercent(energy)}（ruminationLoad=${statusDecimal(emotion.ruminationLoad)}，未消化情绪=${statusDecimal(emotion.pent.values.sum())}）",
        "心境：${statusDecimal(emotion.mood)}，长期漂移 drift=${statusDecimal(emotion.drift)}，基线=${statusDecimal(baseline)}",
        "情绪维度：${emotions.size} 个（当前 / 快速变化 / 持续余波在展开页逐项显示）",
        "1.8 真实状态：SleepPressure=${if (hasSleep) statusPercent(pressure) else "未记录"}，主要驱动力=${frame?.primary ?: "未记录"}，UNKNOWN=$unknownCount，角色级预算=$budgetUsed/${roleBudget.globalDailyLimit}；不伪造真实生理/用户已读数据"
    )
    val unknownActions = state.behavior.intents.values
        .filter { it.scopeId == scopeId && it.status == HER_ACTION_STATUS_UNKNOWN }
        .sortedBy { it.updatedAt }
        .map { action ->
            HerStatusUnknownActionUi(
                actionId = action.id,
                actionType = action.actionType,
                summary = action.summary.take(80),
                since = action.unknownGovernance?.since ?: action.updatedAt,
                sinceLabel = statusTime(action.unknownGovernance?.since ?: action.updatedAt),
                capacityState = action.unknownGovernance?.capacityState ?: HER_UNKNOWN_CAPACITY_NONE,
                reviewState = action.unknownGovernance?.reviewState ?: HER_UNKNOWN_REVIEW_NONE,
                intentionId = action.sourceIntentionId
            )
        }
    return HerStatusHealthUi(
        available = true,
        metrics = metrics,
        emotions = emotions,
        mood = mood,
        bodyClock = bodyClock,
        unknownActions = unknownActions,
        details = listOf(
            HerStatusDetailGroupUi("身心数据说明", detailLines, "暂无身心记录")
        )
    )
}

private fun buildBrain(
    state: HerState,
    access: HerAccessContext,
    scopeId: String,
    scope: HerCognitionScopeState?,
    projection: HerCognitionProjection?,
    now: Long
): HerStatusBrainUi {
    if (scope == null || projection == null) return HerStatusBrainUi(available = false)
    val effects = projection.neurochemEffects
    val selfModel = scope.selfModel
    val knowledge = selfModel.knowledge
    val emotion = scope.emotion
    val attention = clamp01((effects.neSelect + 0.6f) / 1.4f)
    val fok = if (knowledge.count > 0) clamp01(knowledge.lastFok) else null
    val thinkingLoad = clamp01(
        emotion.ruminationLoad + emotion.pent.values.sum() * 0.5f
    )
    val checked = selfModel.predictions.filter {
        val checkedAt = it.checkedAt
        it.done != null && checkedAt != null && checkedAt > 0L
    }
    val predictionError = if (checked.isNotEmpty()) {
        checked.map { p ->
            abs((if (p.done == "right") 1f else 0f) - p.signal)
        }.average().toFloat()
    } else null
    val conflicts = selfModel.conflicts
    val maxConflictPull = conflicts.maxOfOrNull { clamp01(it.pull) }
    val metrics = listOf(
        HerStatusMetricUi(
            "注意力", statusPercent(attention), attention,
            "由 NE 选择性注意调制 (neSelect+0.6)/1.4 推导"
        ),
        HerStatusMetricUi(
            "记忆可得性", statusPercent(fok), fok,
            if (fok == null) "尚无检索把握 FOK 记录" else "FOK 检索把握，不是事实正确率",
            available = fok != null
        ),
        HerStatusMetricUi(
            "思考负荷", statusPercent(thinkingLoad), thinkingLoad,
            "反刍负荷 + 0.5×未消化情绪（推导）"
        ),
        HerStatusMetricUi(
            "预测误差", if (predictionError == null) "—" else statusDecimal(predictionError),
            predictionError, if (checked.isEmpty()) "暂无已核对预测" else "已核对预测的 |命中-信号| 均值",
            available = predictionError != null
        )
    )
    val activities = listOf(
        HerStatusMetricUi("注意力", statusPercent(attention), attention, "选择性注意调制（推导）"),
        HerStatusMetricUi(
            "记忆检索", statusPercent(fok), fok,
            if (fok == null) "暂无 FOK 记录" else "FOK 检索把握",
            available = fok != null
        ),
        HerStatusMetricUi(
            "理解把握", "未建模", null, "当前 1.7 模型没有独立理解把握字段",
            available = false
        ),
        HerStatusMetricUi("思考负荷", statusPercent(thinkingLoad), thinkingLoad, "反刍+未消化情绪"),
        HerStatusMetricUi(
            "认知冲突",
            if (conflicts.isEmpty()) "0 项" else "${conflicts.size} 项 · 最大 ${statusPercent(maxConflictPull)}",
            maxConflictPull ?: 0f,
            "冲突条目数与最大 pull"
        )
    )

    var recentTime = 0L
    var recentType = ""
    var recentSource = ""
    var recentDesc = ""
    fun consider(time: Long, type: String, source: String, desc: String) {
        if (time > recentTime && time > 0L) {
            recentTime = time; recentType = type; recentSource = source; recentDesc = desc
        }
    }
    scope.memoryLinks.filter { it.scopeId == scopeId }.forEach { link ->
        val top = link.dims.entries.filter { it.key in STATUS_EMOTION_LABELS }
            .maxByOrNull { it.value }
        consider(
            maxOf(link.updatedAt, link.createdAt), "情绪体验关联",
            link.sourceMessageId?.let { "消息 ${it.take(12)}" } ?: "内部关联",
            "形成 ${top?.let { herStatusEmotionLabel(it.key) } ?: "情绪"} 关联（记忆 ${link.memoryIds.size} 条 / 事件 ${link.eventIds.size} 条）"
        )
    }
    checked.forEach { p ->
        consider(
            p.checkedAt ?: 0L, "预测核对", "预测 ${p.kind.ifBlank { "未知" }}",
            "核对「${p.say.ifBlank { p.text }.take(24)}」：${if (p.done == "right") "命中" else "落空"}"
        )
    }
    conflicts.forEach { c ->
        consider(
            maxOf(c.advancedAt, c.at), "认知冲突", "冲突 ${c.id.take(8)}",
            "${c.label.ifBlank { "未命名冲突" }}（pull ${statusDecimal(c.pull)}）"
        )
    }
    if (knowledge.lastAt > 0L) {
        consider(
            knowledge.lastAt, "知识检索", "检索把握",
            "FOK ${statusPercent(knowledge.lastFok)} · ${if (knowledge.lastGot) "检索到" else "未检索到"} · ${knowledge.lastText.ifBlank { "无文本记录" }}"
        )
    }
    selfModel.agencyLog.filter { it.at > 0L }.forEach { entry ->
        consider(entry.at, "自主经验", "自主日志", entry.text.ifBlank { "一条自主经验记录" })
    }
    val hasRecent = recentTime > 0L
    val details = listOf(
        HerStatusDetailGroupUi(
            "记忆检索活动", listOf(
                "FOK：${if (knowledge.count > 0) statusPercent(fok) else "未记录"}（样本 ${knowledge.count}，命中右 ${knowledge.right}）",
                "最近检索文本：${knowledge.lastText.ifBlank { "未记录" }}",
                "最近检索结果：${if (knowledge.count > 0) { if (knowledge.lastGot) "检索到" else "未检索到" } else "未记录"}",
                "知识校准偏差 bias=${statusDecimal(knowledge.bias)}"
            ), "暂无检索活动记录"
        ),
        HerStatusDetailGroupUi(
            "预测及预测核对", buildList {
                val pending = selfModel.predictions.filter { it.done == null }
                add("待核对预测 ${pending.size} 条 · 已核对 ${checked.size} 条")
                add("预测误差：${if (predictionError == null) "暂无已核对预测" else statusDecimal(predictionError)}")
                selfModel.predictions.sortedByDescending { maxOf(it.checkedAt ?: 0L, it.at) }.take(4).forEach { p ->
                    add("• ${p.kind.ifBlank { "预测" }} / sure ${statusDecimal(p.sure)} / ${p.done ?: "待核对"} / ${p.say.ifBlank { p.text }.take(36)} / ${statusTime(maxOf(p.checkedAt ?: 0L, p.at))}")
                }
            }, "暂无预测记录"
        ),
        HerStatusDetailGroupUi(
            "认知冲突", conflicts.sortedByDescending { it.advancedAt }.take(5).map { c ->
                "• ${c.label.ifBlank { "未命名冲突" }} / pull ${statusDecimal(c.pull)} / ${if (c.reflected) "已反思" else "未反思"} / ${statusTime(maxOf(c.advancedAt, c.at))}"
            }, "暂无认知冲突"
        ),
        HerStatusDetailGroupUi(
            "知识把握变化", listOf(
                "FOK 最近值：${if (knowledge.count > 0) statusPercent(knowledge.lastFok) else "未记录"}",
                "最近结果：${if (knowledge.count > 0) { if (knowledge.lastGot) "命中" else "未命中" } else "未记录"}",
                "校准样本：${knowledge.count}，命中：${knowledge.right}，偏差：${statusDecimal(knowledge.bias)}",
                "命中率：${if (knowledge.count > 0) statusPercent(knowledge.right.toFloat() / knowledge.count.toFloat()) else "未记录"}"
            ), "暂无知识把握记录"
        ),
        HerStatusDetailGroupUi(
            "相关情绪影响（模拟参数）", listOf(
                "选择性注意 neSelect=${statusDecimal(effects.neSelect)}",
                "反刍风险 ruminationRisk=${statusDecimal(effects.ruminationRisk)}",
                "压力 stress=${statusDecimal(effects.stress)}",
                "联结 bonding=${statusDecimal(effects.bonding)}",
                "耐受 tolerance=${statusDecimal(effects.tolerance)}",
                "新奇偏好 novelBias=${statusDecimal(effects.novelBias)}",
                "说明：来自 1.7 神经化学模拟，不是医学监测"
            )
        )
    )
    return HerStatusBrainUi(
        available = true,
        metrics = metrics,
        activities = activities,
        recentTitle = if (hasRecent) "最近认知活动" else "最近认知活动",
        recentType = recentType,
        recentTime = statusTime(recentTime),
        recentSource = recentSource,
        recentDescription = if (hasRecent) recentDesc else "还没有可追溯的认知活动记录。认知会在对话中实时更新，但不会临时编造历史活动。",
        recentAvailable = hasRecent,
        details = details
    )
}

private fun provenanceLabel(status: String): String =
    HerProvenanceLabels[status] ?: status.ifBlank { "未知" }

private fun buildSelf(
    state: HerState,
    access: HerAccessContext,
    scopeId: String,
    scope: HerCognitionScopeState?,
    now: Long
): HerStatusSelfUi {
    if (scope == null) return HerStatusSelfUi(available = false)
    val selfModel = scope.selfModel
    val needs = selfModel.needs
    val relationship = state.dynamicState.relationship
    val autonomy = if (selfModel.agency.isNotEmpty()) {
        selfModel.agency.values.map { clamp01(it.expected) }.average().toFloat()
    } else null
    val relationStability = clamp01(
        (relationship.trust.coerceIn(0, 100) + relationship.closeness.coerceIn(0, 100)) / 200f
    )
    val regulation = clamp01(scope.psyche.reframeSkill)
    val pendingPredictions = selfModel.predictions.filter { it.done == null }
    val predictionConfidence = if (pendingPredictions.isNotEmpty()) {
        pendingPredictions.map { clamp01(it.sure) }.average().toFloat()
    } else null
    val maxConflict = selfModel.conflicts.maxOfOrNull { clamp01(it.pull) }
    val consistency = if (selfModel.conflicts.isEmpty()) null else clamp01(1f - (maxConflict ?: 0f))
    val metrics = listOf(
        HerStatusMetricUi(
            "自主感", statusPercent(autonomy), autonomy,
            if (autonomy == null) "尚无自主信念记录" else "agency 期望信念均值（推导）"
        ),
        HerStatusMetricUi(
            "关系稳定感", statusPercent(relationStability), relationStability,
            "由关系信任+亲近度推导（动态关系值）"
        ),
        HerStatusMetricUi(
            "情绪调节", statusPercent(regulation), regulation,
            "psyche.reframeSkill 直接字段"
        ),
        HerStatusMetricUi(
            "预测把握", statusPercent(predictionConfidence), predictionConfidence,
            if (predictionConfidence == null) "暂无待核对预测" else "待核对预测 sure 均值"
        )
    )
    val tendencies = listOf(
        HerStatusMetricUi("自主感", statusPercent(autonomy), autonomy, "agency 期望均值"),
        HerStatusMetricUi("关系稳定", statusPercent(relationStability), relationStability, "信任/亲近推导"),
        HerStatusMetricUi("情绪调节", statusPercent(regulation), regulation, "重构技能"),
        HerStatusMetricUi(
            "自我一致性",
            if (consistency == null) "未记录" else statusPercent(consistency),
            consistency,
            if (consistency == null) "暂无认知冲突记录，不推断一致性" else "1 - 最大冲突 pull（推导）"
        )
    )
    val latestReflection = state.reflections
        .filter { it.scopeId == scopeId && access.canReadScope(it.scopeId) }
        .sortedByDescending { maxOf(it.periodEnd, it.createdAt) }
        .firstOrNull()
    val reflectionUi = if (latestReflection == null) {
        HerStatusReflectionUi()
    } else {
        val eventTexts = state.events.filter {
            it.scopeId == scopeId && access.canReadScope(it.scopeId) && it.id in latestReflection.sourceEventIds
        }.map { it.summary.take(40) }
        val memoryTexts = state.memories.filter {
            it.scopeId == scopeId && access.canReadScope(it.scopeId) && it.id in latestReflection.sourceMemoryIds
        }.map { it.content.take(40) }
        val sourceParts = buildList {
            if (eventTexts.isNotEmpty()) add("事件：${eventTexts.joinToString("、")}")
            if (memoryTexts.isNotEmpty()) add("记忆：${memoryTexts.joinToString("、")}")
            add("来源事件 ${latestReflection.sourceEventIds.size} 条 / 来源记忆 ${latestReflection.sourceMemoryIds.size} 条")
        }
        HerStatusReflectionUi(
            available = true,
            id = latestReflection.id,
            content = latestReflection.content,
            timeLabel = statusTime(maxOf(latestReflection.periodEnd, latestReflection.createdAt)),
            sourceLabel = sourceParts.joinToString(" · "),
            provenanceLabel = provenanceLabel(latestReflection.provenanceStatus),
            detail = "周期 ${statusTime(latestReflection.periodStart)} - ${statusTime(maxOf(latestReflection.periodEnd, latestReflection.createdAt))} · 溯源 ${latestReflection.provenanceStatus.ifBlank { "未知" }}"
        )
    }
    val needSpecs = listOf(
        Triple("contact", "联系需求", needs.contactLevel),
        Triple("understood", "被理解需求", needs.understoodLevel),
        Triple("novelty", "新奇需求", needs.novelty)
    )
    val needUi = needSpecs.map { (key, label, rawLevel) ->
        val level = clamp01(rawLevel)
        val setpoint = clamp01(needs.setpoints[key] ?: 0.2f)
        val rawOffset = (level - setpoint).coerceIn(-1f, 1f)
        HerStatusNeedUi(
            key = key,
            label = label,
            level = level,
            setpoint = setpoint,
            offset = rawOffset,
            valueLabel = "${statusPercent(level)}（基线 ${statusPercent(setpoint)}）",
            statusLabel = when {
                rawOffset < -0.12f -> "低于基线"
                rawOffset > 0.12f -> "高于基线"
                else -> "接近基线"
            }
        )
    }
    val allReflections = state.reflections
        .filter { it.scopeId == scopeId && access.canReadScope(it.scopeId) }
        .sortedByDescending { maxOf(it.periodEnd, it.createdAt) }
    val selfVersions = state.selfVersions
        .filter { it.scopeId == scopeId && access.canReadScope(it.scopeId) }
        .sortedByDescending { it.createdAt }
    val agencyLines = selfModel.agency.values.sortedByDescending { it.expected }.map {
        "• ${it.label.ifBlank { it.name }}：期望 ${statusPercent(it.expected)}（${it.hit}/${it.count}）"
    }
    val predictionLines = selfModel.predictions.sortedByDescending { maxOf(it.checkedAt ?: 0L, it.at) }.take(5).map {
        "• ${it.kind.ifBlank { "预测" }} ${it.done ?: "待核对"} · ${it.say.ifBlank { it.text }.take(40)} · ${statusTime(maxOf(it.checkedAt ?: 0L, it.at))}"
    }
    val details = listOf(
        HerStatusDetailGroupUi(
            "自我反思记录（${allReflections.size}）",
            allReflections.take(5).flatMap { r ->
                listOf(
                    "• ${statusTime(maxOf(r.periodEnd, r.createdAt))} · ${provenanceLabel(r.provenanceStatus)}",
                    "  ${r.content.take(120)}"
                )
            },
            "暂无自我反思记录"
        ),
        HerStatusDetailGroupUi(
            "自述版本（${selfVersions.size}）",
            selfVersions.take(3).flatMap { v ->
                listOf(
                    "• ${statusTime(v.createdAt)} · ${provenanceLabel(v.provenanceStatus)}",
                    "  ${v.content.take(140)}"
                )
            },
            "暂无自述版本"
        ),
        HerStatusDetailGroupUi(
            "被动稳态需求",
            needUi.map { "${it.label}：${it.valueLabel} · ${it.statusLabel}（offset ${statusSigned(it.offset)}）" } +
                listOf("休息需求：当前 1.7 模型未建模", "这些是内部稳态观察，不会触发 1.8 式主动欲望或行动"),
            "暂无需求记录"
        ),
        HerStatusDetailGroupUi("自主信念", agencyLines, "暂无自主信念记录"),
        HerStatusDetailGroupUi("自我预测", predictionLines, "暂无自我预测记录"),
        HerStatusDetailGroupUi(
            "自我冲突",
            selfModel.conflicts.sortedByDescending { it.advanceAtOrAt() }.map {
                "• ${it.label.ifBlank { "未命名冲突" }} · pull ${statusDecimal(it.pull)} · ${if (it.reflected) "已反思" else "未反思"}"
            },
            "暂无自我冲突记录"
        )
    )
    return HerStatusSelfUi(
        available = true,
        metrics = metrics,
        tendencies = tendencies,
        reflection = reflectionUi,
        needs = needUi,
        details = details
    )
}

internal fun buildHerStatusCenterUi(
    state: HerState,
    access: HerAccessContext?,
    graph: HerScopeMemoryGraph? = null,
    reflexEntries: List<HerReflexEntry> = emptyList(),
    now: Long = System.currentTimeMillis()
): HerStatusCenterUi {
    if (!statusValidAccess(state, access)) {
        return HerStatusCenterUi(
            scopeId = access?.scopeId.orEmpty(),
            accessDenied = true,
            left = HerStatusLeftUi(
                accessDenied = true,
                activityLabel = "不可访问",
                headline = "当前 Scope 无权查看",
                description = "角色状态中心只展示已授权 Scope 的当前状态与记录。"
            )
        )
    }
    val safeAccess = access!!
    val scopeId = safeAccess.scopeId!!
    val scope = state.cognition.scopes[scopeId]?.takeIf { it.scopeId == scopeId }
    val projection = if (scope != null) PrologueHerCognitionEngine.projectScope(scope, scopeId, now) else null
    val ownGraph = (graph ?: buildHerStatusGraph(state, safeAccess, now))
        ?.takeIf { it.scopeId == scopeId }
    val accessibleMemories = state.memories.filter {
        it.scopeId == scopeId && safeAccess.canReadScope(it.scopeId)
    }
    val activeMemories = activeHerMemories(accessibleMemories, now)
    val activeIds = activeMemories.mapTo(HashSet()) { it.id }
    val graphNodes = ownGraph?.nodes?.count { it.memoryId in activeIds } ?: 0
    val recentFeeling = statusRecentFeeling(state, safeAccess, scopeId, now)
    val sleepModeLabel = if (state.characterBody.sleep.lastAdvancedAt > 0L) {
        if (state.characterBody.sleep.mode == HerSleepMode.ASLEEP) "睡眠中" else "清醒"
    } else "未记录"
    val left = HerStatusLeftUi(
        accessDenied = false,
        activityLabel = sleepModeLabel,
        headline = if (projection != null) statusMoodHeadline(projection.moodLabel) else "此刻安静",
        description = statusEmotionDescription(scope, projection),
        recentFeeling = recentFeeling,
        memoryCount = activeMemories.size,
        graphNodeCount = graphNodes,
        thoughtCount = null,
        statsNote = "当前 Scope 的有效记忆与 MemoryGraph 节点"
    )
    val health = buildHealth(state, scope, projection, now)
    val brain = buildBrain(state, safeAccess, scopeId, scope, projection, now)
    val selfUi = buildSelf(state, safeAccess, scopeId, scope, now)
    val kinds = activeMemories.groupingBy { it.kind }.eachCount().toList()
        .sortedByDescending { it.second }
        .map { (kind, count) -> (HerKindLabels[kind] ?: kind.ifBlank { "未知类型" }) to count }
    val layers = accessibleMemories.groupingBy { it.layer }.eachCount().toList()
        .sortedBy { listOf("L3", "L2", "L1", "L0", "未知").indexOf(it.first).let { i -> if (i < 0) 99 else i } }
        .map { it.first to it.second }
    val confirmed = activeMemories.count { it.isEffectivelyConfirmed(now) }
    val pending = activeMemories.size - confirmed
    val memory = HerStatusMemoryOverviewUi(
        available = true,
        accessibleTotal = accessibleMemories.size,
        activeCount = activeMemories.size,
        pendingCount = pending,
        confirmedCount = confirmed,
        kindCounts = kinds,
        layerCounts = layers,
        statusText = "当前有效 ${activeMemories.size} · 已确认 $confirmed · 待确认 $pending"
    )
    return HerStatusCenterUi(
        scopeId = scopeId,
        accessDenied = false,
        left = left,
        health = health,
        brain = brain,
        self = selfUi,
        memory = memory
    )
}

/**
 * Full-Scope memory query for the status center. Runs on the complete current
 * Scope memory collection (never just currently rendered rows). The returned
 * page contains at most [limit] rows and the total match count.
 */
internal fun buildHerStatusMemoryPage(
    state: HerState,
    access: HerAccessContext?,
    query: HerStatusMemoryQuery,
    limit: Int = HER_STATUS_MEMORY_PAGE_SIZE,
    reflexEntries: List<HerReflexEntry> = emptyList(),
    now: Long = System.currentTimeMillis()
): HerStatusMemoryPageUi {
    if (!statusValidAccess(state, access)) {
        return HerStatusMemoryPageUi(
            scopeId = access?.scopeId.orEmpty(), denied = true, layer = query.layer
        )
    }
    val safeAccess = access!!
    val scopeId = safeAccess.scopeId!!
    val pageSize = limit.coerceAtLeast(1)
    val needle = query.query.trim()
    if (query.layer == HER_MEMORY_LAYER_L0) {
        if (query.kind != HER_MEMORY_FILTER_ALL || query.status != HER_MEMORY_FILTER_ALL) {
            return HerStatusMemoryPageUi(scopeId = scopeId, layer = query.layer)
        }
        val list = buildHerMemoryLayerList(state, safeAccess, HER_MEMORY_LAYER_L0, reflexEntries, now)
        val filtered = list.entries.filter { needle.isEmpty() || it.content.contains(needle, ignoreCase = true) }
        return HerStatusMemoryPageUi(
            scopeId = scopeId,
            items = emptyList(),
            total = filtered.size,
            runtimeEntries = filtered.take(pageSize),
            runtimeTotal = filtered.size,
            layer = query.layer
        )
    }
    val accessible = state.memories.filter {
        it.scopeId == scopeId && safeAccess.canReadScope(it.scopeId)
    }
    val filtered = activeHerMemories(accessible, now)
        .filter { query.kind == HER_MEMORY_FILTER_ALL || it.kind == query.kind }
        .filter {
            query.layer == HER_STATUS_LAYER_ALL || it.layer == query.layer
        }
        .filter {
            when (query.status) {
                HER_MEMORY_FILTER_CONFIRMED -> it.isEffectivelyConfirmed(now)
                HER_MEMORY_FILTER_PENDING -> !it.isEffectivelyConfirmed(now)
                else -> true
            }
        }
        .filter {
            needle.isEmpty() || it.content.contains(needle, ignoreCase = true) ||
                it.kind.contains(needle, ignoreCase = true)
        }
        .let { list ->
            // Revoked/superseded are already excluded by activeHerMemories.
            list.sortedByDescending { it.updatedAt }
        }
    return HerStatusMemoryPageUi(
        scopeId = scopeId,
        items = filtered.take(pageSize),
        total = filtered.size,
        layer = query.layer
    )
}

internal fun buildHerStatusMemoryDetail(
    state: HerState,
    access: HerAccessContext?,
    memoryId: String,
    graph: HerScopeMemoryGraph? = null,
    now: Long = System.currentTimeMillis()
): HerStatusMemoryDetailUi? {
    if (!statusValidAccess(state, access)) return null
    val safeAccess = access!!
    val scopeId = safeAccess.scopeId!!
    val memory = state.memories.firstOrNull {
        it.id == memoryId && it.scopeId == scopeId && safeAccess.canReadScope(it.scopeId)
    } ?: return null
    val detail = buildHerMemoryDetailUi(state, safeAccess, memory.id, now) ?: return null
    val scope = state.cognition.scopes[scopeId]?.takeIf { it.scopeId == scopeId }
    val sourceIds = buildSet {
        memory.sourceMessageId?.takeIf { it.isNotBlank() }?.let(::add)
        addAll(memory.sourceMessageIds.filter { it.isNotBlank() })
        memory.sources.forEach { if (it.messageId.isNotBlank()) add(it.messageId) }
    }
    val sourceMessages = state.messages.filter {
        it.scopeId == scopeId && safeAccess.canReadScope(it.scopeId) && it.id in sourceIds
    }.sortedBy { it.createdAt }.map { message ->
        HerStatusSourceMessageUi(
            id = message.id,
            roleLabel = roleLabel(message.role),
            timeLabel = statusTime(message.createdAt),
            channelLabel = herMemoryChannelLabel(message.channelId, state),
            content = message.content,
            provenanceLabel = provenanceLabel(message.provenanceStatus)
        )
    }
    val sourceEvents = detail.evidence.sourceEvents
    val ownGraph = (graph ?: buildHerStatusGraph(state, safeAccess, now))
        ?.takeIf { it.scopeId == scopeId }
    val accessibleIds = state.memories.filter {
        it.scopeId == scopeId && safeAccess.canReadScope(it.scopeId)
    }.associateBy { it.id }
    val relatedById = LinkedHashMap<String, HerStatusRelatedMemoryUi>()
    ownGraph?.edges?.forEach { edge ->
        val other = when (memory.id) {
            edge.fromMemoryId -> edge.toMemoryId
            edge.toMemoryId -> edge.fromMemoryId
            else -> null
        } ?: return@forEach
        val related = accessibleIds[other] ?: return@forEach
        val relationLabel = when (edge.relationKind) {
            "source_overlap" -> "共同来源"
            "association" -> "内容关联"
            else -> edge.relationKind.ifBlank { "关联" }
        }
        val existing = relatedById[other]
        if (existing == null || edge.weight > existing.weight) {
            relatedById[other] = HerStatusRelatedMemoryUi(related, relationLabel, clamp01(edge.weight))
        }
    }
    memory.mergedFromIds.filter { it.isNotBlank() && it != memory.id }.forEach { id ->
        val merged = accessibleIds[id] ?: return@forEach
        if (id !in relatedById) {
            relatedById[id] = HerStatusRelatedMemoryUi(merged, "合并来源", 1f)
        }
    }
    val relatedMemories = relatedById.values.sortedByDescending { it.weight }.take(12)
    val emotionLinks = scope?.memoryLinks.orEmpty()
        .filter { it.scopeId == scopeId && memory.id in it.memoryIds }
        .sortedByDescending { maxOf(it.updatedAt, it.createdAt) }
        .map { link ->
            val sourceMessage = link.sourceMessageId?.let { id ->
                sourceMessages.firstOrNull { it.id == id }
                    ?: state.messages.firstOrNull {
                        it.id == id && it.scopeId == scopeId && safeAccess.canReadScope(it.scopeId)
                    }?.let { msg ->
                        HerStatusSourceMessageUi(
                            id = msg.id, roleLabel = roleLabel(msg.role),
                            timeLabel = statusTime(msg.createdAt),
                            channelLabel = herMemoryChannelLabel(msg.channelId, state),
                            content = msg.content, provenanceLabel = provenanceLabel(msg.provenanceStatus)
                        )
                    }
            }
            HerStatusEmotionLinkUi(
                id = link.id,
                dims = link.dims.entries.filter { it.key in STATUS_EMOTION_LABELS && it.value > 0.001f }
                    .sortedByDescending { it.value }
                    .map { herStatusEmotionLabel(it.key) to clamp01(it.value) },
                intensity = clamp01(link.intensity),
                timeLabel = statusTime(maxOf(link.updatedAt, link.createdAt)),
                sourceMessageId = link.sourceMessageId,
                sourceExcerpt = sourceMessage?.content?.take(100).orEmpty()
            )
        }
    val sourceNote = listOf(
        "来源消息 ${sourceMessages.size} 条",
        "来源事件 ${sourceEvents.size} 条",
        "来源渠道 ${herMemoryChannelLabel(memory.sourceChannelId, state)}",
        "来源会话 ${herMemoryConversationLabel(memory.sourceConversationId)}",
        "归属 ${herMemoryScopeLabel(memory.scopeId, state)}"
    ).joinToString(" · ")
    val active = memory.isRetrievableMemory(now)
    val canWrite = safeAccess.canWriteScope(memory.scopeId) && safeAccess.scopeId == scopeId
    val canModify = canWrite && active
    return HerStatusMemoryDetailUi(
        memory = memory,
        detail = detail,
        layerTitle = herMemoryLayerById(memory.layer)?.title ?: memory.layer,
        layerSource = herMemoryLayerSourceName(memory.layer),
        typeLabel = herMemoryKindLabel(memory),
        statusLabel = herMemoryStatusLabel(memory),
        createdLabel = formatHerMemoryTime(memory.createdAt) ?: "未知",
        updatedLabel = formatHerMemoryTime(memory.updatedAt) ?: "未知",
        scopeLabel = herMemoryScopeLabel(memory.scopeId, state),
        sourceMessages = sourceMessages,
        sourceEvents = sourceEvents,
        sourceNote = sourceNote,
        relatedMemories = relatedMemories,
        graphNodeCount = ownGraph?.nodes?.size ?: 0,
        graphEdgeCount = ownGraph?.edges?.size ?: 0,
        emotionLinks = emotionLinks,
        canModify = canModify,
        canConfirm = canModify && !memory.userConfirmed,
        canErase = canWrite
    )
}

private fun HerCognitiveConflict.advanceAtOrAt(): Long = maxOf(advancedAt, at)
