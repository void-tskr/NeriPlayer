package com.dsh.unzip.ui.her

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.channels.awaitClose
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
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.TimeUnit

internal data class HerPromptMessage(
    val role: String,
    val content: String,
    val images: List<String> = emptyList()
)

/**
 * OpenAI 兼容 Chat Completions 客户端。只用序自己的设置，不依赖后端。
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

    internal fun buildMessages(
        state: HerState,
        userText: String,
        userImages: List<String> = emptyList()
    ): List<HerPromptMessage> {
        val persona = state.persona
        val name = persona.name.ifBlank { "她" }
        val now = java.time.ZonedDateTime.now()
        val formatter = DateTimeFormatter.ofPattern("yyyy年M月d日 EEEE HH:mm", Locale.CHINA)
        val sb = StringBuilder()
        sb.append("你是").append(name).append("。\n")
        if (persona.identity.isNotBlank()) sb.append("身份：").append(persona.identity).append("\n")
        if (persona.personality.isNotBlank()) sb.append("性格：").append(persona.personality).append("\n")
        if (persona.style.isNotBlank()) sb.append("说话方式：").append(persona.style).append("\n")
        if (persona.boundaries.isNotBlank()) sb.append("边界：").append(persona.boundaries).append("\n")
        if (persona.relationship.isNotBlank()) sb.append("你和用户的关系：").append(persona.relationship).append("\n")
        sb.append("现在是 ").append(now.format(formatter)).append("。\n")
        val last = state.messages.lastOrNull { it.role == "assistant" || it.role == "user" }
        if (last != null) {
            val gap = Duration.between(Instant.ofEpochMilli(last.createdAt), Instant.now())
            if (!gap.isNegative) {
                sb.append("你们上次说话是").append(formatGap(gap)).append("前。\n")
            }
        }
        val memories = pickMemories(state, userText)
        if (memories.isNotEmpty()) {
            sb.append("你记得这些片段（自然时使用，不要逐条复述）：\n")
            memories.forEach { sb.append("- ").append(it.content).append("\n") }
        }
        val examples = pickExamples(state)
        if (examples.isNotEmpty()) {
            sb.append("以下是说话示例，只用来参考口吻，不是真实发生过的历史：\n")
            examples.forEach {
                sb.append("用户：").append(it.userText).append("\n")
                sb.append("你：").append(it.assistantText).append("\n")
            }
        }
        sb.append("请用自然、简短的日常对话回应，不要输出 Markdown 语法或长篇分点。")

        val result = ArrayList<HerPromptMessage>(state.messages.size + 3)
        result += HerPromptMessage("system", sb.toString())
        state.messages
            .filter { it.content.isNotBlank() && it.role in setOf("user", "assistant") }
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
            content = userText.ifBlank { if (userImages.isNotEmpty()) "[用户发来图片]" else "" },
            images = userImages.take(4)
        )
        return result
    }

    private fun formatGap(gap: Duration): String = when {
        gap.toMinutes() < 1 -> "刚刚"
        gap.toHours() < 1 -> "${gap.toMinutes()} 分钟"
        gap.toDays() < 1 -> "${gap.toHours()} 小时"
        else -> "${gap.toDays()} 天"
    }

    private fun pickExamples(state: HerState): List<HerExample> {
        if (state.examples.isEmpty()) return emptyList()
        val starred = state.examples.filter { it.starred && it.userText.isNotBlank() && it.assistantText.isNotBlank() }
        val other = state.examples.filterNot { it.starred && it.userText.isNotBlank() && it.assistantText.isNotBlank() }
            .filter { it.userText.isNotBlank() && it.assistantText.isNotBlank() }
        return (starred + other).take(4)
    }

    private fun pickMemories(state: HerState, query: String): List<HerMemory> {
        if (state.memories.isEmpty()) return emptyList()
        val normalizedQuery = query.filterNot { it.isWhitespace() }
        fun score(memory: HerMemory): Double {
            val text = memory.content
            var overlap = 0
            if (normalizedQuery.length >= 2 && text.isNotBlank()) {
                for (i in 0 until normalizedQuery.length - 1) {
                    val pair = normalizedQuery.substring(i, i + 2)
                    if (text.contains(pair)) overlap++
                }
            }
            val ageDays = ((System.currentTimeMillis() - memory.updatedAt) / 86_400_000.0).coerceAtLeast(0.0)
            return overlap * 1.5 + memory.importance * 0.35 + 1.0 / (1.0 + ageDays / 14.0)
        }
        return state.memories.sortedByDescending(::score).take(6)
    }

    internal fun streamChat(
        state: HerState,
        apiKey: String,
        userText: String,
        images: List<String> = emptyList()
    ): Flow<String> {
        val cloud = state.settings.cloud
        val messages = buildMessages(state, userText, images)
        return streamMessages(
            baseUrl = cloud.baseUrl,
            apiKey = apiKey,
            model = cloud.model,
            messages = messages,
            temperature = cloud.temperature,
            maxTokens = cloud.maxTokens
        )
    }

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

    /** 不要求流式的后台任务（日记、记忆整理、自述）也复用 SSE 客户端，避免两套解析。 */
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
