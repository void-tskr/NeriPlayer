package com.dsh.unzip.ui.her

import android.content.Context
import com.google.gson.GsonBuilder
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 调试日志独立存储：加密保存、最多 80 条 / 约 4MB，写入在独立 IO 协程里，
 * 不进入 state.enc、不进入记忆或 JSONL 样本，也不阻塞聊天。
 */
internal object PrologueHerDebugStore {
    private const val DIR_NAME = "debug"
    private const val MAX_TRACES = 80
    private const val MAX_TOTAL_BYTES = 4L * 1024 * 1024
    private const val MAX_TRACE_JSON_CHARS = 700_000
    private const val MAX_FIXED_IDS = 200

    private val gson = GsonBuilder().disableHtmlEscaping().create()
    private val prettyGson = GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create()
    private val mutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val sensitiveKeys = setOf(
        "userInput",
        "content",
        "decisionRaw",
        "userText",
        "herText",
        "summary",
        "reply",
        "identity",
        "personality",
        "style",
        "boundaries",
        "relationship",
        "reason"
    )

    private fun root(context: Context): File =
        File(File(context.filesDir, "her"), DIR_NAME).apply { mkdirs() }

    internal fun newTraceId(): String = newHerId("trace")

    internal fun recordAsync(context: Context, trace: HerDebugTrace) {
        val app = context.applicationContext ?: context
        scope.launch {
            mutex.withLock {
                runCatching { writeTrace(app, trace) }
            }
        }
    }

    private fun writeTrace(context: Context, trace: HerDebugTrace) {
        limitTrace(trace)
        val file = File(
            root(context),
            "${trace.startedAt}--${trace.traceId}--${trace.mode}--${trace.status}.enc"
        )
        val plain = prettyGson.toJson(trace)
        val bytes = PrologueHerCrypto.encryptText(plain)
        val temp = File(file.parentFile, file.name + ".tmp")
        temp.writeBytes(bytes)
        if (file.exists()) file.delete()
        if (!temp.renameTo(file)) {
            temp.copyTo(file, overwrite = true)
            temp.delete()
        }
        cleanup(context)
    }

    private fun cleanup(context: Context) {
        val dir = root(context)
        val files = dir.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".enc") }
            ?.sortedByDescending { it.name }
            ?: return
        var kept = 0
        var keptBytes = 0L
        files.forEach { file ->
            val size = file.length()
            // 保留最新的日志，超限时从最旧的开始删；至少保留最新一条。
            if (kept >= MAX_TRACES || (kept > 0 && keptBytes + size > MAX_TOTAL_BYTES)) {
                runCatching { file.delete() }
            } else {
                kept++
                keptBytes += size
            }
        }
    }

    internal suspend fun list(context: Context): List<HerDebugTraceMeta> = withContext(Dispatchers.IO) {
        mutex.withLock {
            val dir = root(context)
            dir.listFiles()
                ?.filter { it.isFile && it.name.endsWith(".enc") }
                ?.mapNotNull { file ->
                    val parts = file.name.removeSuffix(".enc").split("--")
                    if (parts.size < 4) return@mapNotNull null
                    HerDebugTraceMeta(
                        traceId = parts[1],
                        startedAt = parts[0].toLongOrNull() ?: file.lastModified(),
                        mode = parts[2],
                        status = parts[3],
                        sizeBytes = file.length()
                    )
                }
                ?.sortedByDescending { it.startedAt }
                ?: emptyList()
        }
    }

    internal suspend fun load(context: Context, traceId: String): HerDebugTrace? =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val file = root(context).listFiles()
                    ?.firstOrNull { it.isFile && it.name.endsWith(".enc") && it.name.contains("--$traceId--") }
                    ?: return@withLock null
                runCatching {
                    val plain = PrologueHerCrypto.decryptText(file.readBytes())
                    gson.fromJson(plain, HerDebugTrace::class.java)
                }.getOrNull()
            }
        }

    internal suspend fun clear(context: Context) {
        withContext(Dispatchers.IO) {
            mutex.withLock {
                root(context).listFiles()
                    ?.filter { it.isFile && it.name.endsWith(".enc") }
                    ?.forEach { runCatching { it.delete() } }
            }
        }
    }

    internal fun toJson(trace: HerDebugTrace, redact: Boolean): String {
        val tree = gson.toJsonTree(trace)
        if (redact) redactSensitive(tree)
        return prettyGson.toJson(tree)
    }

    private fun redactSensitive(element: JsonElement) {
        when {
            element.isJsonObject -> {
                val obj = element.asJsonObject
                val keys = obj.keySet().toList()
                for (key in keys) {
                    val value = obj.get(key)
                    if (key in sensitiveKeys) {
                        obj.addProperty(key, "[已脱敏]")
                    } else {
                        redactSensitive(value)
                    }
                }
            }
            element.isJsonArray -> element.asJsonArray.forEach { redactSensitive(it) }
        }
    }

    private fun limitTrace(trace: HerDebugTrace) {
        fun cut(text: String, max: Int): String {
            if (text.length <= max) return text
            trace.truncated = true
            return text.take(max) + "…[truncated]"
        }

        fun cutMessages(messages: List<HerDebugMessage>, systemMax: Int, otherMax: Int) =
            messages.map { message ->
                message.copy(
                    content = cut(
                        message.content,
                        if (message.role == "system") systemMax else otherMax
                    )
                )
            }

        trace.userInput = cut(trace.userInput, 8_000)
        trace.reply = cut(trace.reply, 8_000)
        trace.decisionRaw = trace.decisionRaw?.let { cut(it, 4_000) }
        trace.contextBefore = cutMessages(trace.contextBefore, 12_000, 2_000)
        trace.decisionRequest = cutMessages(trace.decisionRequest, 12_000, 3_000)
        trace.fixedSampleRequested = trace.fixedSampleRequested.take(MAX_FIXED_IDS)
        trace.fixedSampleMissing = trace.fixedSampleMissing.take(MAX_FIXED_IDS)
        trace.recall = trace.recall.copy(
            memories = trace.recall.memories.map { it.copy(content = cut(it.content, 1_000)) },
            events = trace.recall.events.map { it.copy(summary = cut(it.summary, 1_000)) }
        )
        trace.injectedSamples = trace.injectedSamples.map {
            it.copy(
                userText = cut(it.userText, 2_000),
                herText = cut(it.herText, 2_000)
            )
        }
        trace.generationRequest = trace.generationRequest?.let { request ->
            request.copy(
                persona = request.persona.copy(
                    identity = cut(request.persona.identity, 2_000),
                    personality = cut(request.persona.personality, 2_000),
                    style = cut(request.persona.style, 2_000),
                    boundaries = cut(request.persona.boundaries, 2_000),
                    relationship = cut(request.persona.relationship, 2_000)
                ),
                memories = request.memories.map { it.copy(content = cut(it.content, 1_000)) },
                events = request.events.map { it.copy(summary = cut(it.summary, 1_000)) },
                samples = request.samples.map {
                    it.copy(
                        userText = cut(it.userText, 2_000),
                        herText = cut(it.herText, 2_000)
                    )
                },
                context = cutMessages(request.context, 12_000, 2_000),
                messages = cutMessages(request.messages, 12_000, 4_000)
            )
        }

        val size = prettyGson.toJson(trace).length
        if (size > MAX_TRACE_JSON_CHARS) {
            // 最后一层兜底：去掉重复的上下文副本，保留原始生成消息与结构化字段。
            trace.truncated = true
            trace.contextBefore = emptyList()
            trace.decisionRequest = emptyList()
            trace.generationRequest = trace.generationRequest?.copy(context = emptyList())
        }
    }

    internal fun formatBytes(bytes: Long): String = when {
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> "${bytes / 1024} KB"
        else -> "%.1f MB".format(bytes / 1024.0 / 1024.0)
    }
}
