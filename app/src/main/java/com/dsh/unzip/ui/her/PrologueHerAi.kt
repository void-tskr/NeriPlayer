package com.dsh.unzip.ui.her

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.time.Duration
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.TimeUnit

internal const val HER_PROMPT_VERSION = "p1.5.0"
internal const val HER_DECISION_TIMEOUT_MS = 20_000L

internal data class HerPromptMessage(
    val role: String,
    val content: String,
    val images: List<String> = emptyList()
)

/**
 * OpenAI 兼容 Chat Completions 客户端。正常聊天：1 次 Query Embedding +
 * 2 次 LLM（结构化决策 + 正式回复）。
 */
internal object PrologueHerAi {
    private val gson = Gson()
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    internal fun isConfigured(state: HerState): Boolean {
        val cloud = state.settings.cloud
        return cloud.enabled && cloud.baseUrl.isNotBlank() && cloud.model.isNotBlank()
    }

    internal fun requiresEmbedding(state: HerState): Boolean =
        state.settings.cloud.embeddingEnabled && state.settings.cloud.embeddingModel.isNotBlank()

    private fun personaHeader(
        state: HerState,
        now: java.time.ZonedDateTime,
        includePrivateRelationship: Boolean
    ): String {
        val persona = state.persona
        val name = persona.name.ifBlank { "她" }
        val formatter = DateTimeFormatter.ofPattern("yyyy年M月d日 EEEE HH:mm", Locale.CHINA)
        val sb = StringBuilder()
        sb.append("你是").append(name).append("。\n")
        if (persona.identity.isNotBlank()) sb.append("身份：").append(persona.identity).append("\n")
        if (persona.personality.isNotBlank()) sb.append("性格：").append(persona.personality).append("\n")
        if (persona.style.isNotBlank()) sb.append("说话方式：").append(persona.style).append("\n")
        if (persona.boundaries.isNotBlank()) sb.append("边界：").append(persona.boundaries).append("\n")
        if (persona.relationshipPrinciples.isNotBlank()) {
            sb.append("通用关系原则：").append(persona.relationshipPrinciples).append("\n")
        }
        if (includePrivateRelationship && persona.relationship.isNotBlank()) {
            sb.append("你和用户的关系：").append(persona.relationship).append("\n")
        }
        sb.append("现在是 ").append(now.format(formatter)).append("。\n")
        return sb.toString()
    }

    /** 决策层只看短人格摘要，正式回复仍用完整人格。 */
    private fun decisionPersonaHeader(
        state: HerState,
        now: java.time.ZonedDateTime,
        includePrivateRelationship: Boolean
    ): String {
        val persona = state.persona
        val name = persona.name.ifBlank { "她" }
        val formatter = DateTimeFormatter.ofPattern("yyyy年M月d日 EEEE HH:mm", Locale.CHINA)
        val sb = StringBuilder()
        sb.append("你是").append(name).append("。\n")
        if (persona.identity.isNotBlank()) sb.append("身份：").append(persona.identity.take(120)).append("\n")
        if (persona.personality.isNotBlank()) sb.append("性格：").append(persona.personality.take(180)).append("\n")
        if (persona.style.isNotBlank()) sb.append("说话方式：").append(persona.style.take(160)).append("\n")
        if (persona.boundaries.isNotBlank()) sb.append("边界：").append(persona.boundaries.take(120)).append("\n")
        if (persona.relationshipPrinciples.isNotBlank()) {
            sb.append("通用关系原则：").append(persona.relationshipPrinciples.take(120)).append("\n")
        }
        if (includePrivateRelationship && persona.relationship.isNotBlank()) {
            sb.append("关系：").append(persona.relationship.take(120)).append("\n")
        }
        sb.append("现在是 ").append(now.format(formatter)).append("。\n")
        return sb.toString()
    }

    private fun gapLine(history: List<HerChatMessage>): String {
        val last = history.lastOrNull { it.role == "assistant" || it.role == "user" } ?: return ""
        val gap = Duration.between(Instant.ofEpochMilli(last.createdAt), Instant.now())
        return if (gap.isNegative) "" else "你们上次说话是${formatGap(gap)}前。\n"
    }

    private fun formatGap(gap: Duration): String = when {
        gap.toMinutes() < 1 -> "刚刚"
        gap.toHours() < 1 -> "${gap.toMinutes()} 分钟"
        gap.toDays() < 1 -> "${gap.toHours()} 小时"
        else -> "${gap.toDays()} 天"
    }

    private fun transcript(messages: List<HerChatMessage>, limit: Int): String =
        messages.filter { it.content.isNotBlank() && it.role in setOf("user", "assistant") }
            .takeLast(limit)
            .joinToString("\n") {
                (if (it.role == "user") "用户" else "她") + "：" + it.content
            }.take(8_000)

    private fun dynamicLine(
        dynamic: HerDynamicState,
        includePrivateRelationship: Boolean
    ): String {
        val mood = HerMoodLabels[dynamic.mood.name] ?: dynamic.mood.name
        val interaction = dynamic.interaction
        val relationship = dynamic.relationship
        return buildString {
            append("当前情绪：").append(mood)
            append("（强度 ").append(dynamic.mood.intensity).append("/100，耐心 ")
                .append(dynamic.mood.patience).append("/100）\n")
            append("此刻姿态：").append(
                normalizeHerPosture(interaction.posture).orEmpty().ifBlank { "平静" }
            )
            append("；话题兴趣 ").append(formatPercent(interaction.topicInterest))
            append("；临时不悦 ").append(formatPercent(interaction.temporaryGrudge))
            if ((interaction.jokeCooldownUntil ?: 0L) > System.currentTimeMillis()) {
                append("；玩笑冷却中")
            }
            append("\n")
            if (includePrivateRelationship) {
                if (relationship.familiarity == 0 && relationship.trust == 0 && relationship.closeness == 0) {
                    // 人设里可能已经写明“关系亲近”，但长期关系数值还没开始累计。
                    // 这里明确是初始状态，避免模型把 0 理解成关系疏远。
                    append("长期关系：尚未累计数值（初始状态）；当前关系以人格设定中的描述为准，不要因为数值为 0 就刻意疏远。\n")
                } else {
                    append("长期关系：熟悉度 ").append(relationship.familiarity)
                        .append("，信任 ").append(relationship.trust)
                        .append("，亲近 ").append(relationship.closeness).append("\n")
                }
            }
        }
    }

    private fun formatPercent(value: Float): String =
        "${(value.coerceIn(0f, 1f) * 100).toInt()}%"

    internal fun buildDecisionMessages(
        state: HerState,
        query: String,
        history: List<HerChatMessage>,
        dynamic: HerDynamicState,
        recall: HerRecall,
        access: HerAccessContext? = null
    ): List<HerPromptMessage> {
        val now = java.time.ZonedDateTime.now()
        val includePrivateRelationship = state.isPrivateAccess(access)
        val name = state.persona.name.ifBlank { "她" }
        val system = buildString {
            append("你是").append(name).append("的回应决策器。分析当前情绪、长期关系、记忆和最近对话，")
            append("决定这一轮该怎么回应。只输出一个紧凑 JSON，不要 Markdown、不要解释、不要空格和换行。\n")
            append("字段：scenario（短词）、behavior（短词）、posture（中文短词，如 放松/平静/专注）、")
            append("suggestedMood（只能填 calm/happy/excited/annoyed/sad/shy/serious 这 7 个英文值之一，禁止中文）、")
            append("replyLength（short/medium/long）、recall（是否适合提起记忆）、comfort（是否安慰）、")
            append("continueTopic（是否延续话题）、jokeIntensity（0-3）、reason（可选，最多 12 字）、")
            append("stateDelta（只填真正变化的字段；未变化不要写；没有变化就省略）：")
            append("suggestedMood（同上，只能英文枚举）、moodIntensity(0-100)、patience(0-100)、posture（中文）、")
            append("topicInterest(0-1)、temporaryGrudge(0-1)、jokeCooldownMinutes(0-1440)。\n")
            append("规则：不要编造记忆；没有具体事由就正常聊天；stateDelta 只写变化，不要全量输出；")
            append("posture 用中文短词；长期关系值（familiarity/trust/closeness）不能由你修改。")
        }
        val prompt = buildString {
            append(decisionPersonaHeader(state, now, includePrivateRelationship))
            append(gapLine(history))
            append(dynamicLine(dynamic, includePrivateRelationship))
            if (recall.memories.isNotEmpty()) {
                append("可能用得上的记忆：\n")
                recall.memories.forEach { append("- ").append(it.content).append("\n") }
            }
            if (recall.events.isNotEmpty()) {
                append("可能用得上的经历：\n")
                recall.events.forEach { append("- ").append(it.summary).append("\n") }
            }
            val text = transcript(history, 8)
            if (text.isNotBlank()) append("最近对话：\n").append(text).append("\n")
            append("新消息：").append(query.ifBlank { "[用户发来图片]" }).append("\n")
            append("请输出这一轮的回应决策 JSON。")
        }
        return listOf(
            HerPromptMessage("system", system),
            HerPromptMessage("user", prompt)
        )
    }

    internal data class HerDecisionCall(
        val decision: HerDecision,
        val request: List<HerPromptMessage> = emptyList(),
        val raw: String? = null,
        val llmSuccess: Boolean = false,
        val parseValid: Boolean = false,
        val error: String? = null,
        val durationMs: Long = 0L,
        val warnings: List<String> = emptyList()
    )

    internal suspend fun decide(
        state: HerState,
        apiKey: String,
        query: String,
        history: List<HerChatMessage>,
        dynamic: HerDynamicState,
        recall: HerRecall,
        access: HerAccessContext? = null
    ): HerDecision = decideDetailed(state, apiKey, query, history, dynamic, recall, access).decision

    /** 带请求/原始输出/异常/耗时的决策调用；决策解析逻辑不变。 */
    internal suspend fun decideDetailed(
        state: HerState,
        apiKey: String,
        query: String,
        history: List<HerChatMessage>,
        dynamic: HerDynamicState,
        recall: HerRecall,
        access: HerAccessContext? = null
    ): HerDecisionCall {
        val started = System.nanoTime()
        fun elapsed() = (System.nanoTime() - started) / 1_000_000L
        if (!isConfigured(state)) {
            return HerDecisionCall(
                decision = defaultDecision(dynamic),
                error = "AI 未启用",
                durationMs = elapsed()
            )
        }
        val messages = buildDecisionMessages(state, query, history, dynamic, recall, access)
        val decisionModel = state.settings.cloud.decisionModel.trim()
            .ifBlank { state.settings.cloud.model }
        var raw: String? = null
        var llmSuccess = false
        var error: String? = null
        val result = try {
            withTimeoutOrNull(HER_DECISION_TIMEOUT_MS) {
                val builder = StringBuilder()
                streamMessages(
                    baseUrl = state.settings.cloud.baseUrl,
                    apiKey = apiKey,
                    model = decisionModel,
                    messages = messages,
                    temperature = 0.2,
                    maxTokens = 320
                ).collect { builder.append(it) }
                builder.toString()
            }
        } catch (e: Throwable) {
            error = e.message ?: "决策请求失败"
            null
        }
        if (result == null) {
            if (error == null) error = "决策请求超时"
        } else {
            raw = result
            llmSuccess = result.isNotBlank()
            if (!llmSuccess) error = "决策模型返回为空"
        }
        val parsed = if (raw.isNullOrBlank()) {
            PrologueHerStateEngine.HerDecisionParse(
                decision = defaultDecision(dynamic),
                valid = false,
                error = error ?: "决策为空"
            )
        } else {
            PrologueHerStateEngine.parseDecisionDetailed(raw, dynamic)
        }
        return HerDecisionCall(
            decision = parsed.decision,
            request = messages,
            raw = raw,
            llmSuccess = llmSuccess,
            parseValid = parsed.valid,
            error = error ?: parsed.error,
            durationMs = elapsed(),
            warnings = parsed.warnings
        )
    }

    private fun defaultDecision(dynamic: HerDynamicState): HerDecision =
        PrologueHerStateEngine.defaultDecision(dynamic)

    internal fun buildFormalMessages(
        state: HerState,
        query: String,
        userImages: List<String>,
        history: List<HerChatMessage>,
        dynamic: HerDynamicState,
        recall: HerRecall,
        samples: List<HerDialogueSample>,
        decision: HerDecision,
        access: HerAccessContext? = null
    ): List<HerPromptMessage> {
        val injectedSamples = if (access == null) {
            emptyList()
        } else {
            val policy = PrologueHerSamplePolicy()
            samples.filter { policy.isEligibleForInjection(state, access, it) }
        }
        val now = java.time.ZonedDateTime.now()
        val persona = state.persona
        val name = persona.name.ifBlank { "她" }
        val includePrivateRelationship = state.isPrivateAccess(access)
        val sb = StringBuilder()
        sb.append(personaHeader(state, now, includePrivateRelationship))
        sb.append(gapLine(history))
        sb.append(dynamicLine(dynamic, includePrivateRelationship))
        sb.append("这一轮的决定：场景=").append(decision.scenario)
            .append("，行为=").append(decision.behavior)
            .append("，姿态=").append(decision.posture)
            .append("，回应长度=").append(
                when (decision.replyLength) {
                    "medium" -> "适中"
                    "long" -> "稍长"
                    else -> "简短"
                }
            )
            .append("，回忆=").append(if (decision.recall) "是" else "否")
            .append("，安慰=").append(if (decision.comfort) "是" else "否")
            .append("，延续话题=").append(if (decision.continueTopic) "是" else "否")
            .append("，玩笑强度=").append(decision.jokeIntensity).append("。\n")
        if (recall.memories.isNotEmpty()) {
            sb.append("你记得这些片段（自然时使用，不要逐条复述）：\n")
            recall.memories.forEach { sb.append("- ").append(it.content).append("\n") }
        }
        if (recall.events.isNotEmpty()) {
            sb.append("你们之间发生过这些事（只作参考，别编造细节）：\n")
            recall.events.forEach { sb.append("- ").append(it.summary).append("\n") }
        }
        val cognition = PrologueHerScopePrompt.longTermCognition(state, access)
        if (!cognition.isEmpty) {
            sb.append("以下是她自己的日记、自述和反思，只作为她自己的认知和语气参考，不代表用户已经确认的客观事实，不要当作已核实事实复述：\n")
            cognition.diary?.let { sb.append("她的日记：").append(it).append("\n") }
            cognition.self?.let { sb.append("她的自述：").append(it).append("\n") }
            cognition.reflection?.let { sb.append("她的反思：").append(it).append("\n") }
        }
        if (injectedSamples.isNotEmpty()) {
            sb.append("以下是说话示例，只用来参考口吻，不是真实发生过的历史：\n")
            injectedSamples.forEach {
                sb.append("用户：").append(it.userText).append("\n")
                sb.append("你：").append(it.herText).append("\n")
            }
        }
        sb.append("请用自然、简短的日常对话回应，不要输出 Markdown 语法或长篇分点；")
        sb.append("不要声称记得没有给出的事实，不要编造经历；不要提到自己是 AI。")

        val result = ArrayList<HerPromptMessage>(history.size + 3)
        result += HerPromptMessage("system", sb.toString())
        history.filter { it.content.isNotBlank() && it.role in setOf("user", "assistant") }
            .takeLast(HER_CHAT_CONTEXT_TURNS)
            .forEach {
                result += HerPromptMessage(
                    role = it.role,
                    content = it.content,
                    images = it.images.orEmpty().take(4)
                )
            }
        result += HerPromptMessage(
            role = "user",
            content = query.ifBlank { if (userImages.isNotEmpty()) "[用户发来图片]" else "" },
            images = userImages.take(4)
        )
        return result
    }

    internal fun streamFormalReply(
        state: HerState,
        apiKey: String,
        messages: List<HerPromptMessage>
    ): Flow<String> = streamMessages(
        baseUrl = state.settings.cloud.baseUrl,
        apiKey = apiKey,
        model = state.settings.cloud.model,
        messages = messages,
        temperature = state.settings.cloud.temperature,
        maxTokens = state.settings.cloud.maxTokens
    )

    internal fun streamMessages(
        baseUrl: String,
        apiKey: String,
        model: String,
        messages: List<HerPromptMessage>,
        temperature: Double,
        maxTokens: Int
    ): Flow<String> {
        val url = endpointUrl(baseUrl)
        val requestBody = JsonObject().apply {
            addProperty("model", model)
            addProperty("temperature", temperature)
            addProperty("top_p", 0.9)
            addProperty("max_tokens", maxTokens)
            addProperty("stream", true)
            if (baseUrl.contains("siliconflow", ignoreCase = true)) {
                addProperty("enable_thinking", false)
            }
            add("messages", JsonArray().apply {
                messages.forEach { msg ->
                    add(JsonObject().apply {
                        addProperty("role", msg.role)
                        if (msg.images.isEmpty()) {
                            addProperty("content", msg.content)
                        } else {
                            add("content", JsonArray().apply {
                                if (msg.content.isNotBlank()) {
                                    add(JsonObject().apply {
                                        addProperty("type", "text")
                                        addProperty("text", msg.content)
                                    })
                                }
                                msg.images.forEach { imageUrl ->
                                    add(JsonObject().apply {
                                        addProperty("type", "image_url")
                                        add("image_url", JsonObject().apply {
                                            addProperty("url", imageUrl)
                                        })
                                    })
                                }
                            })
                        }
                    })
                }
            })
        }
        val requestBuilder = Request.Builder()
            .url(url)
            .post(requestBody.toString().toRequestBody(jsonMediaType))
        if (apiKey.isNotBlank()) requestBuilder.header("Authorization", "Bearer $apiKey")

        return callbackFlow {
            val call = client.newCall(requestBuilder.build())
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    close(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    response.use { resp ->
                        if (!resp.isSuccessful) {
                            val body = runCatching { resp.body?.string() }.getOrNull().orEmpty()
                            close(IOException("模型接口返回 ${resp.code}：${extractErrorMessage(body)}"))
                            return
                        }
                        try {
                            val source = resp.body?.source() ?: run {
                                close(IOException("模型响应为空"))
                                return
                            }
                            while (!source.exhausted()) {
                                val line = source.readUtf8Line() ?: break
                                val trimmed = line.trim()
                                if (!trimmed.startsWith("data:")) continue
                                val data = trimmed.removePrefix("data:").trim()
                                if (data == "[DONE]") break
                                if (data.isEmpty()) continue
                                val content = parseContentDelta(data)
                                if (!content.isNullOrEmpty()) {
                                    trySendBlocking(content)
                                }
                            }
                            close()
                        } catch (e: Throwable) {
                            close(e)
                        }
                    }
                }
            })
            awaitClose { call.cancel() }
        }
    }

    private fun extractErrorMessage(body: String): String {
        return runCatching {
            val root = JsonParser.parseString(body).asJsonObject
            root.get("error")?.takeIf { !it.isJsonNull }?.let { err ->
                if (err.isJsonObject) {
                    err.asJsonObject.get("message")?.asString
                } else {
                    err.asString
                }
            } ?: root.get("message")?.asString
        }.getOrNull() ?: body.take(200)
    }

    private fun parseContentDelta(data: String): String? {
        return runCatching {
            val root = JsonParser.parseString(data).asJsonObject
            val choices = root.getAsJsonArray("choices")
            val choice = choices.firstOrNull()?.asJsonObject ?: return null
            val delta = choice.getAsJsonObject("delta")
            delta?.get("content")?.takeIf { !it.isJsonNull }?.asString
                ?: choice.getAsJsonObject("message")?.get("content")?.takeIf { !it.isJsonNull }?.asString
        }.getOrNull()
    }

    private fun endpointUrl(baseUrl: String): String {
        val trimmed = baseUrl.trim().trimEnd('/')
        require(trimmed.isNotEmpty()) { "Base URL 为空" }
        return if (trimmed.endsWith("/chat/completions")) trimmed else "$trimmed/chat/completions"
    }

    /** 不要求流式的后台任务（日记、记忆整理、自述、反思）也复用 SSE 客户端。 */
    internal suspend fun complete(
        state: HerState,
        apiKey: String,
        system: String,
        prompt: String,
        temperature: Double = 0.3,
        maxTokens: Int = 900
    ): String {
        val cloud = state.settings.cloud
        val messages = listOf(
            HerPromptMessage("system", system),
            HerPromptMessage("user", prompt)
        )
        val builder = StringBuilder()
        streamMessages(
            baseUrl = cloud.baseUrl,
            apiKey = apiKey,
            model = cloud.model,
            messages = messages,
            temperature = temperature,
            maxTokens = maxTokens
        ).collect { builder.append(it) }
        return builder.toString().trim()
    }
}
