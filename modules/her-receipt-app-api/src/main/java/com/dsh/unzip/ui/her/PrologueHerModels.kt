package com.dsh.unzip.ui.her

import java.util.UUID

public const val HER_SCHEMA_VERSION = 12
public const val HER_INNER_MOTIVATION_MIGRATION_SCHEMA_VERSION = 12
public const val HER_INNER_WORLD_MIGRATION_SCHEMA_VERSION = 11
public const val HER_MOTIVATION_MIGRATION_SCHEMA_VERSION = 12
public const val HER_COGNITION_PROVENANCE_SCHEMA_VERSION = 10
public const val HER_STAGE3A_SCHEMA_VERSION = 4
public const val HER_STAGE3B_SCHEMA_VERSION = 5
public const val HER_PHASE4_SCHEMA_VERSION = 6
public const val HER_PHASE5_SCHEMA_VERSION = 7
public const val HER_PHASE6_SCHEMA_VERSION = 8
public const val HER_COGNITION_MIGRATION_SCHEMA_VERSION = 9
public const val HER_MEMORY_EXTRACTION_MESSAGE_THRESHOLD = 2
public const val HER_MEMORY_MAX_RECORDS = 500
public const val HER_EVENT_MAX_RECORDS = 500
public const val HER_MEMORY_REVISION_MAX_RECORDS = 2_000
public const val HER_MEMORY_REVISION_MAX_PER_MEMORY = 100
public const val HER_MEMORY_REVISION_TRIM_AUDIT_MAX = 100
public const val HER_MEMORY_REVISION_ACTION_CREATE = "create"
public const val HER_MEMORY_REVISION_ACTION_UPDATE = "update"
public const val HER_MEMORY_REVISION_ACTION_CONFIRM = "confirm"
public const val HER_MEMORY_REVISION_ACTION_REVOKE = "revoke"
public const val HER_MEMORY_REVISION_ACTION_MIGRATION_BASELINE = "migration_baseline"
public const val HER_MEMORY_REVISION_ACTION_IMPORT_BASELINE = "import_baseline"
public const val HER_MEMORY_REVISION_ACTION_ACCEPT = "accept"
public const val HER_MEMORY_REVISION_ACTION_REJECT = "reject"
public const val HER_MEMORY_REVISION_ACTION_MERGE = "merge"
public const val HER_MEMORY_REVISION_ACTION_DISPUTE = "dispute"
public const val HER_MEMORY_REVISION_ACTION_SUPERSEDE = "supersede"
public const val HER_MEMORY_REVISION_ACTION_EXPIRE = "expire"
public const val HER_MEMORY_REVISION_ACTION_ARCHIVE = "archive"
public const val HER_MEMORY_REVISION_ACTION_TIER = "tier_change"
public const val HER_MEMORY_REVISION_ACTION_ERASE = "erase"
public const val HER_CHAT_MAX_HISTORY = 1200
/** Per-Scope retention; private Scope shares this across local and QQ channels. */
public const val HER_CHAT_MAX_HISTORY_PER_SCOPE = 120
public const val HER_CHAT_CONTEXT_TURNS = 40

public data class HerPersona(
    val name: String = "她",
    val identity: String = "",
    val personality: String = "",
    val style: String = "",
    val boundaries: String = "",
    val relationship: String = "",
    /** 角色级通用关系原则；旧 relationship 保留为 legacy。 */
    val relationshipPrinciples: String = "",
    /** 自定义头像：压缩后的 JPEG Base64；空 = 用名字首字。 */
    val avatarBase64: String = "",
    /** 角色主页可替换立绘：压缩后的 JPEG Base64；空 = 回退为头像或名字首字。 */
    val portraitBase64: String = ""
)

/** 1.3.0 的旧样本格式，只作为迁移 DTO 保留。 */
public data class HerExample(
    val id: String = newHerId("ex"),
    val userText: String = "",
    val assistantText: String = "",
    val tags: List<String> = emptyList(),
    val starred: Boolean = false,
    val createdAt: Long = System.currentTimeMillis()
)

public data class HerSourceMessageRef(
    val messageId: String,
    val channelId: String = "",
    val conversationId: String = "",
    val senderId: String? = null,
    val senderName: String? = null
)

public data class HerChatMessage(
    val id: String = newHerId("msg"),
    /** user / assistant */
    val role: String = "user",
    val content: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    /** local / qq / group */
    val source: String = "local",
    /** Group sender identity (QQ group member openid/display name); null for private messages. */
    val senderId: String? = null,
    val senderName: String? = null,
    val proactive: Boolean = false,
    /** 用户发来的图片 URL（QQ 图片/表情附件）；只用于多模态请求。 */
    val images: List<String>? = emptyList(),
    val scopeId: String = "",
    val channelId: String = "",
    val conversationId: String = "",
    val provenanceStatus: String = HER_PROVENANCE_UNKNOWN,
    /** QQ platform message id, used only for idempotent receive processing. */
    val externalMessageId: String? = null,
    /** 1.8 proactive delivery state; ordinary/legacy messages remain NORMAL. */
    val deliveryStatus: HerChatMessageDeliveryStatus = HerChatMessageDeliveryStatus.NORMAL,
    val sourceActionIntentId: String? = null,
    val outboxId: String? = null,
    val deliveryUpdatedAt: Long? = null,
    val deliveryDetailCode: String = ""
)

public data class HerMemory(
    val id: String = newHerId("mem"),
    /** fact / preference / event / relationship / promise / intention，未知类型保留 */
    val kind: String = "fact",
    val content: String = "",
    val importance: Int = 3,
    val sourceMessageId: String? = null,
    val occurredAt: Long? = null,
    val scopeId: String = "",
    val sourceChannelId: String = "",
    val sourceConversationId: String = "",
    val sourceMessageIds: List<String> = emptyList(),
    val sources: List<HerSourceMessageRef> = emptyList(),
    val extractedAt: Long? = null,
    val provenanceStatus: String = HER_PROVENANCE_UNKNOWN,
    val confidence: Float = 1f,
    val userConfirmed: Boolean = false,
    val supersededBy: String? = null,
    val revokedAt: Long? = null,
    val lastUsedAt: Long? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    /** 1.6.0 four-layer contract; legacy rows are normalized in Schema 8 migration. */
    val layer: String = HER_MEMORY_LAYER_L1,
    val lifecycle: String = HER_MEMORY_LIFECYCLE_ACTIVE,
    val sourceNature: String = HER_MEMORY_SOURCE_LEGACY_UNVERIFIED,
    val layerOrigin: String = "",
    val lifecycleChangedAt: Long? = null,
    val validUntil: Long? = null,
    val archivedAt: Long? = null,
    val contentHash: String = "",
    val normalizedKey: String = "",
    val proposalId: String? = null,
    val mergedFromIds: List<String> = emptyList(),
    val conflictGroupId: String? = null,
    val memoryVersion: Int = 1
)

public data class HerMemoryRevision(
    val id: String = newHerId("memrev"),
    val memoryId: String,
    val scopeId: String = "",
    val action: String = HER_MEMORY_REVISION_ACTION_CREATE,
    val content: String = "",
    val kind: String = "fact",
    val importance: Int = 3,
    val sourceMessageId: String? = null,
    val sourceMessageIds: List<String> = emptyList(),
    val sourceChannelId: String = "",
    val sourceConversationId: String = "",
    val sources: List<HerSourceMessageRef> = emptyList(),
    val occurredAt: Long? = null,
    val extractedAt: Long? = null,
    val provenanceStatus: String = HER_PROVENANCE_UNKNOWN,
    val confidence: Float = 1f,
    val userConfirmed: Boolean = false,
    val supersededBy: String? = null,
    val revokedAt: Long? = null,
    val reason: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val actor: String = "user",
    val revisionSeq: Int = 0,
    val stateRevision: Long = 0L,
    val proposalId: String? = null
)

public data class HerMemoryExtractionCursor(
    val scopeId: String,
    val lastExtractedMessageAt: Long = 0L,
    /** Stable tie-breaker for messages sharing the same timestamp. */
    val lastExtractedMessageId: String? = null,
    val updatedAt: Long = System.currentTimeMillis()
)

public data class HerMemoryRevisionTrimAudit(
    val id: String = newHerId("memtrim"),
    val removedCount: Int,
    val remainingCount: Int,
    val reason: String = "revision_cap",
    val createdAt: Long = System.currentTimeMillis()
)

public data class HerEvent(
    val id: String = newHerId("evt"),
    val occurredAt: Long? = null,
    val summary: String = "",
    val importance: Int = 3,
    val sourceMessageId: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val scopeId: String = "",
    val sourceChannelId: String = "",
    val sourceConversationId: String = "",
    val sourceMessageIds: List<String> = emptyList(),
    val sources: List<HerSourceMessageRef> = emptyList(),
    val extractedAt: Long? = null,
    val provenanceStatus: String = HER_PROVENANCE_UNKNOWN,
    val lifecycle: String = HER_MEMORY_LIFECYCLE_ACTIVE,
    val sourceNature: String = HER_MEMORY_SOURCE_LEGACY_UNVERIFIED,
    val userConfirmed: Boolean = false,
    val revokedAt: Long? = null,
    val supersededBy: String? = null,
    val proposalId: String? = null,
    val contentHash: String = "",
    val updatedByRevision: Int = 1
)

public data class HerReflection(
    val id: String = newHerId("ref"),
    val periodStart: Long = 0L,
    val periodEnd: Long = 0L,
    val content: String = "",
    val sourceMemoryIds: List<String> = emptyList(),
    val createdAt: Long = System.currentTimeMillis(),
    val scopeId: String = "",
    val sourceEventIds: List<String> = emptyList(),
    val sourceChannelIds: List<String> = emptyList(),
    val provenanceStatus: String = HER_PROVENANCE_UNKNOWN
)

public data class HerDialogueSample(
    val id: String = newHerId("sample"),
    val userText: String = "",
    val herText: String = "",
    val tags: List<String> = emptyList(),
    val starred: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    val scenario: String = "",
    val mood: String = "",
    val relationStage: String = "",
    val intensity: Int = 3,
    val targetLength: Int = 0,
    val behavior: String = "",
    val containsFact: Boolean = false,
    val rarity: Int = 1,
    /** candidate / approved / rejected；只有 approved 进入检索 */
    val reviewStatus: String = "candidate",
    /** manual/imported_jsonl/jsonl/legacy_unknown/import/legacy_state/generic；仅 manual 代表本地手动创建。 */
    val source: String = "manual",
    val lastUsedAt: Long? = null,
    val scopeId: String = "",
    val sampleClass: String = HER_SAMPLE_CLASS_UNKNOWN,
    /** 数据隐私归属维度，与 sampleClass/reviewStatus/provenanceStatus 独立。 */
    val privacyStatus: String = HER_PRIVACY_UNKNOWN,
    val provenanceStatus: String = HER_PROVENANCE_UNKNOWN,
    val provenanceEvidenceId: String? = null,
    val reviewedAt: Long? = null,
    val reviewedBy: String? = null,
    val reviewBasis: String? = null,
    val characterInstanceId: String? = null
)

public data class HerDiary(
    val id: String = newHerId("diary"),
    /** yyyy-MM-dd */
    val date: String = "",
    val content: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val scopeId: String = "",
    val sourceMessageIds: List<String> = emptyList(),
    val sources: List<HerSourceMessageRef> = emptyList(),
    val sourceChannelId: String = "",
    val sourceConversationId: String = "",
    val provenanceStatus: String = HER_PROVENANCE_UNKNOWN
)

public data class HerSelfVersion(
    val id: String = newHerId("self"),
    val content: String = "",
    val note: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val scopeId: String = "",
    val sourceMemoryIds: List<String> = emptyList(),
    val sourceEventIds: List<String> = emptyList(),
    val sourceDiaryId: String? = null,
    val sourceMessageIds: List<String> = emptyList(),
    val provenanceStatus: String = HER_PROVENANCE_UNKNOWN
)

public data class HerMood(
    /** calm / happy / excited / annoyed / sad / shy / serious */
    val name: String = "calm",
    val intensity: Int = 30,
    val patience: Int = 70
)

public data class HerInteraction(
    val posture: String = "平静",
    val topicInterest: Float = 0.5f,
    val jokeCooldownUntil: Long? = null,
    val temporaryGrudge: Float = 0f,
    val lastInteractionAt: Long? = null,
    val lastActiveMessageAt: Long? = null
)

public data class HerRelationship(
    val familiarity: Int = 0,
    val trust: Int = 0,
    val closeness: Int = 0
)

public data class HerDynamicState(
    val mood: HerMood = HerMood(),
    val interaction: HerInteraction = HerInteraction(),
    val relationship: HerRelationship = HerRelationship(),
    val updatedAt: Long = 0L
)

public data class HerStateDelta(
    val mood: String? = null,
    val suggestedMood: String? = null,
    val moodIntensity: Int? = null,
    val patience: Int? = null,
    val posture: String? = null,
    val topicInterest: Float? = null,
    val temporaryGrudge: Float? = null,
    val jokeCooldownMinutes: Int? = null
)

public data class HerDecision(
    val scenario: String = "日常聊天",
    val behavior: String = "陪伴",
    val posture: String = "平静",
    val suggestedMood: String = "calm",
    val replyLength: String = "short",
    val recall: Boolean = false,
    /** True only when the decision JSON contained a valid explicit recall field. */
    val recallExplicit: Boolean = false,
    val comfort: Boolean = false,
    val continueTopic: Boolean = false,
    val jokeIntensity: Int = 0,
    val reason: String = "",
    val stateDelta: HerStateDelta = HerStateDelta(),
    /** Optional model appraisal, validated locally before it can touch emotion state. */
    val cognitive: HerCognitiveAppraisal? = null
)

public data class HerCloudConfig(
    val enabled: Boolean = false,
    val baseUrl: String = "https://api.siliconflow.cn/v1",
    val model: String = "Qwen/Qwen3-14B",
    /** 决策模型；留空时复用 model。 */
    val decisionModel: String = "",
    val temperature: Double = 0.8,
    val maxTokens: Int = 512,
    val dailyLimit: Int = 0,
    /** 向量检索；默认复用同一 Base URL 和 API Key。 */
    val embeddingEnabled: Boolean = true,
    val embeddingModel: String = "BAAI/bge-m3"
)

public data class HerQQConfig(
    val enabled: Boolean = false,
    val appId: String = "",
    val ownerOpenId: String = "",
    val activeEnabled: Boolean = false,
    /** QQ 群聊：默认只处理被 @ 的消息。 */
    val groupEnabled: Boolean = false,
    /** Deprecated compatibility field; group whitelist no longer gates receiving/replies. */
    val groupWhitelist: String = "",
    /** 接收群全量消息（QQ 平台需设为「获取全部消息」）；仅入群临时上下文。 */
    val groupAllMessages: Boolean = false,
    /** 群内未被 @ 时允许主动接话。 */
    val groupActiveEnabled: Boolean = false,
    /** 同一群两次主动接话的最短间隔（分钟）。 */
    val groupActiveIntervalMinutes: Int = 60,
    /** 每个群每天主动接话上限。 */
    val groupActiveDailyLimit: Int = 10,
    /** 每群保留的临时上下文条数。 */
    val groupContextSize: Int = 20
)

public data class HerSettings(
    val cloud: HerCloudConfig = HerCloudConfig(),
    val qq: HerQQConfig = HerQQConfig(),
    /** 序内主动提醒（本地通知） */
    val activeEnabled: Boolean = false,
    val activeDailyLimit: Int = 2,
    val activeIntervalMinutes: Int = 360,
    val activeQuietStart: Int = 23,
    val activeQuietEnd: Int = 8,
    /** 1.8 autonomous behavior safety master switch; true only after explicit confirmation. */
    val behaviorEnabled: Boolean = false,
    /** Independent model generation quota; never part of outreach daily budget. */
    val behaviorDailyGenerationLimit: Int = HER_BEHAVIOR_DEFAULT_GENERATION_LIMIT,
    /** Role-level daily proactive-contact limit shared by all private Scopes/channels. */
    val globalDailyLimit: Int = HER_BEHAVIOR_DEFAULT_GLOBAL_LIMIT,
    /** Per-Scope channel limits; the role-level global limit remains authoritative. */
    val localNotificationDailyLimit: Int = HER_BEHAVIOR_DEFAULT_LOCAL_LIMIT,
    val qqPrivateDailyLimit: Int = HER_BEHAVIOR_DEFAULT_QQ_LIMIT,
    val localNotificationCooldownMinutes: Int? = null,
    val qqPrivateCooldownMinutes: Int? = null,
    /** 常驻服务开关：QQ / 主动提醒需要 */
    val backgroundEnabled: Boolean = false,
    /** 调试日志与样本注入测试模式；默认关闭，不改变正式聊天行为。 */
    val debug: HerDebugConfig = HerDebugConfig()
)

public data class HerState(
    /** 1 = 1.3.0 之前（无字段），2 = 1.4.0 */
    val schemaVersion: Int = HER_SCHEMA_VERSION,
    /** 每次成功持久化的状态修订号；只由 StateCoordinator 推进。 */
    val stateRevision: Long = 0L,
    /** 历史数据完整迁移的完成版本；与 schemaVersion 分离。 */
    val legacyMigrationVersion: Int = HER_LEGACY_MIGRATION_VERSION,
    /** 当前已提交迁移的 ID；用于跨文件审计对账。 */
    val lastMigrationId: String? = null,
    val migrationAudits: List<HerMigrationAudit> = emptyList(),
    val quarantine: List<HerQuarantineRecord> = emptyList(),
    /** Stage 3B 样本来源证据；不导出，导入时剥离。 */
    val sampleEvidence: List<HerSampleProvenanceEvidence> = emptyList(),
    /** Phase 4 QQ receive/delivery reliability; exclusive to the local service. */
    val qqInbox: List<HerQqInboxReceipt> = emptyList(),
    val qqOutbox: List<HerQqOutboxRecord> = emptyList(),
    val qqGatewaySession: HerQqGatewaySession? = null,
    val characterInstanceId: String = "",
    val identity: HerIdentityState = HerIdentityState(),
    val persona: HerPersona = HerPersona(),
    /** 旧样本；迁移后为空。 */
    val examples: List<HerExample> = emptyList(),
    val messages: List<HerChatMessage> = emptyList(),
    val memories: List<HerMemory> = emptyList(),
    val memoryRevisions: List<HerMemoryRevision> = emptyList(),
    val memoryExtractionCursors: List<HerMemoryExtractionCursor> = emptyList(),
    val memoryRevisionTrimAudits: List<HerMemoryRevisionTrimAudit> = emptyList(),
    /** Authoritative governance data (inside state.enc). */
    val memoryProposals: List<HerMemoryProposal> = emptyList(),
    val memoryEvidences: List<HerMemoryEvidence> = emptyList(),
    val eventRevisions: List<HerEventRevision> = emptyList(),
    /** Content-free tombstones supporting idempotent multi-file erasure reconciliation. */
    val memoryErasureTombstones: List<HerMemoryErasureTombstone> = emptyList(),
    val diaries: List<HerDiary> = emptyList(),
    val selfVersions: List<HerSelfVersion> = emptyList(),
    val settings: HerSettings = HerSettings(),
    val dynamicState: HerDynamicState = HerDynamicState(),
    /** Per-QQ-group dynamic state; nullable for backward-compatible state reads. */
    val groupDynamicStates: Map<String, HerDynamicState>? = null,
    /** 1.7.0 multi-dimensional emotion / neurochem / psyche / self cognition state. */
    val cognition: HerCognitionState = HerCognitionState(),
    /** 1.8 character-level body sleep pressure and bounded sleep episodes. */
    val characterBody: HerCharacterBodyState = HerCharacterBodyState(),
    /** 1.8 Scope-local motivation (desire/boredom/novelty/intention) and drive frames. */
    val motivation: HerMotivationState = HerMotivationState(),
    /** 1.8 behavior governance: role-level outreach budget, per-Scope channels, intents. */
    val behavior: HerBehaviorState = HerBehaviorState(),
    val events: List<HerEvent> = emptyList(),
    val reflections: List<HerReflection> = emptyList(),
    val dialogueSamples: List<HerDialogueSample> = emptyList(),
    /** 负例评估样本：独立保存，不进入正常检索，绝不是记忆。 */
    val evaluationSamples: List<HerDialogueSample> = emptyList()
)

/** API Key 与 QQ AppSecret 这类密钥不进 state、不进导出包。 */
public data class HerSecrets(
    val apiKey: String = "",
    val qqAppSecret: String = ""
)

public val HerMoodLabels = linkedMapOf(
    "calm" to "平静",
    "happy" to "开心",
    "excited" to "兴奋",
    "annoyed" to "有点恼",
    "sad" to "低落",
    "shy" to "害羞",
    "serious" to "认真"
)

/** 模型偶尔会输出中文情绪或同义词；统一映射到内部英文枚举，避免静默回退。 */
public val HerMoodAliases = linkedMapOf(
    "平静" to "calm",
    "轻松" to "calm",
    "放松" to "calm",
    "淡定" to "calm",
    "冷静" to "calm",
    "开心" to "happy",
    "高兴" to "happy",
    "愉快" to "happy",
    "快乐" to "happy",
    "兴奋" to "excited",
    "激动" to "excited",
    "期待" to "excited",
    "有点恼" to "annoyed",
    "生气" to "annoyed",
    "恼火" to "annoyed",
    "不满" to "annoyed",
    "烦躁" to "annoyed",
    "低落" to "sad",
    "难过" to "sad",
    "伤心" to "sad",
    "失落" to "sad",
    "害羞" to "shy",
    "羞涩" to "shy",
    "害臊" to "shy",
    "认真" to "serious",
    "严肃" to "serious",
    "正经" to "serious"
)

public fun normalizeHerMood(raw: String?): String? {
    val value = raw?.trim().orEmpty()
    if (value.isEmpty()) return null
    if (value in HerMoodLabels) return value
    val lower = value.lowercase()
    if (lower in HerMoodLabels) return lower
    return HerMoodAliases[value] ?: HerMoodAliases[lower]
}

/** 姿态统一用中文存储/显示；常见英文姿态映射到中文。 */
public val HerPostureAliases = mapOf(
    "relaxed" to "放松",
    "calm" to "平静",
    "focused" to "专注",
    "serious" to "认真",
    "happy" to "开心",
    "playful" to "调皮",
    "shy" to "害羞",
    "annoyed" to "不悦",
    "sad" to "低落",
    "tired" to "疲惫",
    "bored" to "无聊",
    "neutral" to "平静"
)

public fun normalizeHerPosture(raw: String?): String? {
    val value = raw?.trim().orEmpty()
    if (value.isEmpty()) return null
    return HerPostureAliases[value.lowercase()] ?: value
}

public val HerReviewLabels = linkedMapOf(
    "candidate" to "候选",
    "approved" to "已通过",
    "rejected" to "已拒绝"
)

public val HerSampleClassLabels = linkedMapOf(
    HER_SAMPLE_CLASS_UNKNOWN to "未分类",
    HER_SAMPLE_CLASS_CHARACTER to "角色口吻",
    HER_SAMPLE_CLASS_PRIVATE to "私人经历",
    HER_SAMPLE_CLASS_GROUP to "群聊来源"
)

public val HerPrivacyLabels = linkedMapOf(
    HER_PRIVACY_UNKNOWN to "隐私状态未知",
    HER_PRIVACY_NO_PRIVATE_FACTS to "不含私人事实",
    HER_PRIVACY_CONTAINS_PRIVATE_FACTS to "含私人事实"
)

public val HerSampleSourceLabels = linkedMapOf(
    HER_SAMPLE_SOURCE_LOCAL_MANUAL to "本地手动创建",
    HER_SAMPLE_SOURCE_JSONL to "JSONL 导入",
    HER_SAMPLE_SOURCE_JSONL_LEGACY to "JSONL 导入（旧）",
    HER_SAMPLE_SOURCE_LEGACY_UNKNOWN to "旧 JSONL（来源未知）",
    HER_SAMPLE_SOURCE_IMPORT to "状态导入",
    HER_SAMPLE_SOURCE_LEGACY_STATE to "旧版样本",
    HER_SAMPLE_SOURCE_GENERIC to "来源未验证"
)

public val HerProvenanceLabels = linkedMapOf(
    HER_PROVENANCE_UNKNOWN to "来源未知",
    HER_PROVENANCE_VERIFIED to "本地证据有效",
    HER_PROVENANCE_APPROXIMATE to "来源近似",
    HER_PROVENANCE_LEGACY_QQ_UNVERIFIED to "旧 QQ 未验证",
    HER_PROVENANCE_UNAVAILABLE to "来源不可用",
    HER_PROVENANCE_QUARANTINED to "已隔离"
)

public fun newHerId(prefix: String): String =
    prefix + "_" + UUID.randomUUID().toString().replace("-", "").take(20)

public fun normalizeMemoryKind(kind: String): String {
    val trimmed = kind.trim()
    if (trimmed.isEmpty()) return "fact"
    return when (trimmed.lowercase()) {
        "commitment" -> "promise"
        "fact", "preference", "event", "relationship", "promise", "intention" -> trimmed.lowercase()
        // 未知类型保留原值，不吞旧数据。
        else -> trimmed
    }
}

public fun trimHerChatHistory(messages: List<HerChatMessage>): List<HerChatMessage> {
    if (messages.size <= HER_CHAT_MAX_HISTORY_PER_SCOPE) return messages
    val byScope = messages.groupBy { it.scopeId }
    val keep = HashSet<String>(messages.size)
    for ((_, list) in byScope) {
        list.takeLast(HER_CHAT_MAX_HISTORY_PER_SCOPE).forEach { keep.add(it.id) }
    }
    val scoped = messages.filter { it.id in keep }
    return if (scoped.size > HER_CHAT_MAX_HISTORY) scoped.takeLast(HER_CHAT_MAX_HISTORY) else scoped
}

public fun HerState.withMessage(message: HerChatMessage): HerState =
    copy(messages = trimHerChatHistory(messages + message))

public fun HerState.withMessages(list: List<HerChatMessage>): HerState =
    copy(messages = trimHerChatHistory(list))
