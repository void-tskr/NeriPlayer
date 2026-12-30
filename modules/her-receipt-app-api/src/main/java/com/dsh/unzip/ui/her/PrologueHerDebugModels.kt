package com.dsh.unzip.ui.her

public const val HER_DEBUG_MODE_NORMAL = "NORMAL"
public const val HER_DEBUG_MODE_DISABLED = "DISABLED"
public const val HER_DEBUG_MODE_FIXED = "FIXED"
public val HER_DEBUG_MODES = listOf(HER_DEBUG_MODE_NORMAL, HER_DEBUG_MODE_DISABLED, HER_DEBUG_MODE_FIXED)

/** 调试测试模式默认关闭；关闭时聊天链路与正式行为完全一致。 */
public data class HerDebugConfig(
    val enabled: Boolean = false,
    val mode: String = HER_DEBUG_MODE_NORMAL,
    /** FIXED 模式下手动指定的样本 ID，逗号/空格分隔。 */
    val fixedSampleIds: String = ""
)

public data class HerDebugMessage(
    val role: String = "",
    val content: String = "",
    val imageCount: Int = 0
)

public data class HerDebugSampleCandidate(
    val rank: Int = 0,
    val sampleId: String = "",
    val vectorSimilarity: Float? = null,
    val keywordScore: Float = 0f,
    val score: Float = 0f,
    val reviewStatus: String = "",
    val starred: Boolean = false
)

public data class HerDebugSample(
    val id: String = "",
    val userText: String = "",
    val herText: String = "",
    val starred: Boolean = false,
    val reviewStatus: String = "",
    val source: String = "",
    val scenario: String = "",
    val mood: String = "",
    val behavior: String = ""
)

/** 需求中的 mood / targetLength / humorIntensity 与内部字段一一对应。 */
public data class HerDebugDecision(
    val scenario: String = "",
    val behavior: String = "",
    val posture: String = "",
    val mood: String = "",
    val targetLength: String = "",
    val humorIntensity: Int = 0,
    val recall: Boolean = false,
    val comfort: Boolean = false,
    val continueTopic: Boolean = false,
    val stateDelta: HerStateDelta = HerStateDelta(),
    val reason: String = ""
)

public data class HerDebugPhase(
    val name: String = "",
    val startedAt: Long = 0L,
    val durationMs: Long = 0L,
    val success: Boolean = false,
    val error: String? = null,
    val degraded: Boolean = false,
    val detail: String? = null,
    val firstTokenMs: Long? = null
)

public data class HerDebugRecall(
    val memories: List<HerMemory> = emptyList(),
    val events: List<HerEvent> = emptyList()
)

public data class HerPromptBudgetReport(
    val totalBudget: Int = 0,
    val totalChars: Int = 0,
    val systemChars: Int = 0,
    val queryChars: Int = 0,
    val historyChars: Int = 0,
    val historyMessages: Int = 0,
    val memoryChars: Int = 0,
    val memoryCount: Int = 0,
    val eventChars: Int = 0,
    val eventCount: Int = 0,
    val cognitionChars: Int = 0,
    val sampleChars: Int = 0,
    val sampleCount: Int = 0,
    val omittedSamples: Int = 0,
    val omittedHistoryMessages: Int = 0
)

public data class HerBuiltPrompt(
    val messages: List<HerPromptMessage>,
    val budget: HerPromptBudgetReport
)

/** 只记录人格提示词用到的字段，不记录头像 Base64。 */
public data class HerDebugPersona(
    val name: String = "",
    val identity: String = "",
    val personality: String = "",
    val style: String = "",
    val boundaries: String = "",
    val relationship: String = ""
)

public data class HerDebugGenerationRequest(
    val promptVersion: String = "",
    val persona: HerDebugPersona = HerDebugPersona(),
    val dynamicState: HerDynamicState? = null,
    val memories: List<HerMemory> = emptyList(),
    val events: List<HerEvent> = emptyList(),
    val samples: List<HerDebugSample> = emptyList(),
    val context: List<HerDebugMessage> = emptyList(),
    val decision: HerDebugDecision? = null,
    /** 真正送给模型的消息列表（system + 历史 + 当前消息）；图片只记数量。 */
    val messages: List<HerDebugMessage> = emptyList(),
    val imageCount: Int = 0
)

public data class HerDebugTrace(
    var version: Int = 1,
    var traceId: String = "",
    var startedAt: Long = 0L,
    var finishedAt: Long? = null,
    var channel: String = "local",
    var mode: String = HER_DEBUG_MODE_NORMAL,
    /** QQ Gateway event id for receive/delivery correlation. */
    var gatewayEventId: String? = null,
    var connectionStatus: String? = null,
    var deliveryId: String? = null,
    var deliveryStatus: String? = null,
    var deliveryError: String? = null,
    /** Optional proactive outreach correlation; existing chat traces leave these null. */
    var proactiveActionId: String? = null,
    var proactiveOutboxId: String? = null,
    var proactiveDecision: String? = null,
    /** running / completed / failed / cancelled */
    var status: String = "running",
    var failureStage: String? = null,
    var error: String? = null,
    var promptVersion: String = "",
    var chatModel: String = "",
    var decisionModel: String? = null,
    var embeddingModel: String = "",
    var userInput: String = "",
    var contextBefore: List<HerDebugMessage> = emptyList(),
    var dynamicStateBefore: HerDynamicState? = null,
    var recall: HerDebugRecall = HerDebugRecall(),
    var sampleCandidates: List<HerDebugSampleCandidate> = emptyList(),
    var injectedSamples: List<HerDebugSample> = emptyList(),
    var fixedSampleRequested: List<String> = emptyList(),
    var fixedSampleMissing: List<String> = emptyList(),
    var decision: HerDebugDecision? = null,
    var decisionRequest: List<HerDebugMessage> = emptyList(),
    var decisionRaw: String? = null,
    var decisionFallback: Boolean = false,
    var promptBudget: HerPromptBudgetReport? = null,
    var decisionPromptBudget: HerPromptBudgetReport? = null,
    /** 字段级归一化/回退（如中文情绪映射成枚举）的 warning。 */
    var decisionWarnings: List<String>? = null,
    var generationRequest: HerDebugGenerationRequest? = null,
    var reply: String = "",
    var replyPartial: Boolean = false,
    var stateProjected: HerDynamicState? = null,
    /** 1.7.0 content-free cognition projection/trace (no raw private content). */
    var cognition: HerCognitionTrace? = null,
    var stateCommitted: Boolean? = null,
    var stateAfterCommit: HerDynamicState? = null,
    var usedMemoryIds: List<String> = emptyList(),
    var usedEventIds: List<String> = emptyList(),
    var usedSampleIds: List<String> = emptyList(),
    var phases: List<HerDebugPhase> = emptyList(),
    var truncated: Boolean = false,
    /** Scope/access snapshot for permission-filtered memory diagnostics. */
    var scopeId: String = "",
    var characterInstanceId: String = "",
    var accessChannelType: String = "",
    var accessBindingStatus: String = "",
    var accessGranted: Boolean? = null,
    var accessFailureReason: String = "",
    /** Structured retrieval/candidate-filter/recall audit (IDs/scores; no raw content). */
    var recallAudit: HerRecallAudit? = null,
    /** Real message IDs that the trace context was built from (for erasure matching). */
    var contextMessageIds: List<String> = emptyList(),
    /**
     * Monotonic DebugStore write sequence captured when the trace started. Used by
     * the in-memory ERASURE barrier to reject traces from chats that were running
     * before an erasure completed. 0 means not recorded (legacy/direct tests).
     */
    var writeGuardSequence: Long = 0L,
    /** Structured proposal/source IDs retained only for erasure barrier matching. */
    var relatedProposalIds: List<String> = emptyList(),
    var relatedSourceMessageIds: List<String> = emptyList()
)

public data class HerDebugTraceMeta(
    val traceId: String,
    val startedAt: Long,
    val mode: String,
    val status: String,
    val sizeBytes: Long,
    val scopeId: String = ""
)

public fun HerPromptMessage.toDebugMessage(): HerDebugMessage =
    HerDebugMessage(role = role, content = content, imageCount = images.size)

public fun HerChatMessage.toDebugMessage(): HerDebugMessage =
    HerDebugMessage(role = role, content = content, imageCount = images.orEmpty().size)

public fun HerDialogueSample.toDebugSample(): HerDebugSample =
    HerDebugSample(
        id = id,
        userText = userText,
        herText = herText,
        starred = starred,
        reviewStatus = reviewStatus,
        source = source,
        scenario = scenario,
        mood = mood,
        behavior = behavior
    )

public fun HerDecision.toDebugDecision(): HerDebugDecision =
    HerDebugDecision(
        scenario = scenario,
        behavior = behavior,
        posture = posture,
        mood = suggestedMood,
        targetLength = replyLength,
        humorIntensity = jokeIntensity,
        recall = recall,
        comfort = comfort,
        continueTopic = continueTopic,
        stateDelta = stateDelta,
        reason = reason
    )

public fun HerPersona.toDebugPersona(): HerDebugPersona =
    HerDebugPersona(
        name = name,
        identity = identity,
        personality = personality,
        style = style,
        boundaries = boundaries,
        relationship = relationship
    )
