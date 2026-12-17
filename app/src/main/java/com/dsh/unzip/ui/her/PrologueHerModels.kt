package com.dsh.unzip.ui.her

import java.util.UUID

internal const val HER_CHAT_MAX_HISTORY = 60
internal const val HER_CHAT_CONTEXT_TURNS = 20

internal data class HerPersona(
    val name: String = "她",
    val identity: String = "",
    val personality: String = "",
    val style: String = "",
    val boundaries: String = "",
    val relationship: String = ""
)

internal data class HerExample(
    val id: String = newHerId("ex"),
    val userText: String = "",
    val assistantText: String = "",
    val tags: List<String> = emptyList(),
    val starred: Boolean = false,
    val createdAt: Long = System.currentTimeMillis()
)

internal data class HerChatMessage(
    val id: String = newHerId("msg"),
    /** user / assistant */
    val role: String = "user",
    val content: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    /** local / qq / group */
    val source: String = "local",
    val proactive: Boolean = false,
    /** 用户发来的图片 URL（QQ 图片/表情附件）；只用于多模态请求。 */
    val images: List<String>? = emptyList()
)

internal data class HerMemory(
    val id: String = newHerId("mem"),
    /** fact / preference / event / relationship / promise */
    val kind: String = "fact",
    val content: String = "",
    val importance: Int = 3,
    val sourceMessageId: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

internal data class HerDiary(
    val id: String = newHerId("diary"),
    /** yyyy-MM-dd */
    val date: String = "",
    val content: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

internal data class HerSelfVersion(
    val id: String = newHerId("self"),
    val content: String = "",
    val note: String = "",
    val createdAt: Long = System.currentTimeMillis()
)

internal data class HerCloudConfig(
    val enabled: Boolean = false,
    val baseUrl: String = "https://api.siliconflow.cn/v1",
    val model: String = "Qwen/Qwen3-14B",
    val temperature: Double = 0.8,
    val maxTokens: Int = 512,
    val dailyLimit: Int = 0
)

internal data class HerQQConfig(
    val enabled: Boolean = false,
    val appId: String = "",
    val ownerOpenId: String = "",
    val activeEnabled: Boolean = false,
    /** QQ 群聊 B 方案：只在被 @ 时回复，群上下文只存内存。 */
    val groupEnabled: Boolean = false,
    /** 允许的群 group_openid，逗号分隔；留空时首个 @ 她的群会自动记入。 */
    val groupWhitelist: String = ""
)

internal data class HerSettings(
    val cloud: HerCloudConfig = HerCloudConfig(),
    val qq: HerQQConfig = HerQQConfig(),
    /** 序内主动提醒（本地通知） */
    val activeEnabled: Boolean = false,
    val activeDailyLimit: Int = 2,
    val activeIntervalMinutes: Int = 360,
    val activeQuietStart: Int = 23,
    val activeQuietEnd: Int = 8,
    /** 常驻服务开关：QQ / 主动提醒需要 */
    val backgroundEnabled: Boolean = false
)

internal data class HerState(
    val persona: HerPersona = HerPersona(),
    val examples: List<HerExample> = emptyList(),
    val messages: List<HerChatMessage> = emptyList(),
    val memories: List<HerMemory> = emptyList(),
    val diaries: List<HerDiary> = emptyList(),
    val selfVersions: List<HerSelfVersion> = emptyList(),
    val settings: HerSettings = HerSettings()
)

/** API Key 与 QQ AppSecret 这类密钥不进 state、不进导出包。 */
internal data class HerSecrets(
    val apiKey: String = "",
    val qqAppSecret: String = ""
)

internal fun newHerId(prefix: String): String =
    prefix + "_" + UUID.randomUUID().toString().replace("-", "").take(20)

internal fun HerState.withMessage(message: HerChatMessage): HerState =
    copy(messages = (messages + message).takeLast(HER_CHAT_MAX_HISTORY))

internal fun HerState.withMessages(list: List<HerChatMessage>): HerState =
    copy(messages = list.takeLast(HER_CHAT_MAX_HISTORY))
