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
    /** Production uses AES-GCM via Android Keystore; tests may inject a cipher. */
    internal var cipher: PrologueHerCipher = PrologueHerCrypto

    private fun encryptText(text: String): ByteArray = cipher.encrypt(text.toByteArray(Charsets.UTF_8))
    private fun decryptText(blob: ByteArray): String = String(cipher.decrypt(blob), Charsets.UTF_8)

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

    /** Synchronous write through the same encrypted store (explicit save/tests). */
    internal suspend fun record(context: Context, trace: HerDebugTrace): Result<Unit> =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                runCatching { writeTrace(context.applicationContext ?: context, trace) }
            }
        }

    private fun writeTrace(context: Context, trace: HerDebugTrace) {
        limitTrace(trace)
        val file = File(root(context), traceFileName(trace))
        val plain = prettyGson.toJson(trace)
        val bytes = encryptText(plain)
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

    private fun scopeToken(scopeId: String): String =
        if (scopeId.isBlank()) "_" else scopeId.toByteArray(Charsets.UTF_8)
            .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xFF) }

    private fun decodeScopeToken(token: String): String {
        if (token.isBlank() || token == "_") return ""
        return runCatching {
            val bytes = ByteArray(token.length / 2) { index ->
                token.substring(index * 2, index * 2 + 2).toInt(16).toByte()
            }
            String(bytes, Charsets.UTF_8)
        }.getOrDefault("")
    }

    private fun traceFileName(trace: HerDebugTrace): String =
        "${trace.startedAt}--${trace.traceId}--${trace.mode}--${trace.status}--${scopeToken(trace.scopeId)}.enc"

    private fun metaFrom(file: File): HerDebugTraceMeta? {
        val parts = file.name.removeSuffix(".enc").split("--")
        if (parts.size < 4) return null
        return HerDebugTraceMeta(
            traceId = parts[1],
            startedAt = parts[0].toLongOrNull() ?: file.lastModified(),
            mode = parts[2],
            status = parts[3],
            sizeBytes = file.length(),
            scopeId = if (parts.size >= 5) decodeScopeToken(parts[4]) else ""
        )
    }

    internal suspend fun list(context: Context): List<HerDebugTraceMeta> = withContext(Dispatchers.IO) {
        mutex.withLock { listLocked(context) }
    }

    private fun listLocked(context: Context): List<HerDebugTraceMeta> =
        root(context).listFiles()
            ?.filter { it.isFile && it.name.endsWith(".enc") }
            ?.mapNotNull(::metaFrom)
            ?.sortedByDescending { it.startedAt }
            ?: emptyList()

    /** Strict Scope-filtered list; legacy traces without a recorded Scope are excluded. */
    internal suspend fun listForAccess(
        context: Context,
        access: HerAccessContext
    ): List<HerDebugTraceMeta> = withContext(Dispatchers.IO) {
        mutex.withLock {
            val scopeId = access.scopeId ?: return@withLock emptyList()
            if (scopeId.isBlank() || !access.canReadScope(scopeId)) return@withLock emptyList()
            listLocked(context).filter { it.scopeId == scopeId }
        }
    }

    internal suspend fun load(context: Context, traceId: String): HerDebugTrace? =
        withContext(Dispatchers.IO) {
            mutex.withLock { loadLocked(context, traceId) }
        }

    private fun loadLocked(context: Context, traceId: String): HerDebugTrace? {
        val file = root(context).listFiles()
            ?.firstOrNull { it.isFile && it.name.endsWith(".enc") && it.name.contains("--$traceId--") }
            ?: return null
        return runCatching {
            val plain = decryptText(file.readBytes())
            gson.fromJson(plain, HerDebugTrace::class.java)
        }.getOrNull()
    }

    /** Loads a trace only when it belongs to the authorized Scope. */
    internal suspend fun loadForAccess(
        context: Context,
        traceId: String,
        access: HerAccessContext
    ): HerDebugTrace? = withContext(Dispatchers.IO) {
        mutex.withLock {
            val scopeId = access.scopeId ?: return@withLock null
            if (scopeId.isBlank() || !access.canReadScope(scopeId)) return@withLock null
            val meta = listLocked(context).firstOrNull { it.traceId == traceId } ?: return@withLock null
            if (meta.scopeId != scopeId) return@withLock null
            loadLocked(context, traceId)?.takeIf { it.scopeId == scopeId }
        }
    }

    /** Memory-detail correlation: traces in authorized Scope that reference this real ID. */
    internal suspend fun relatedTraces(
        context: Context,
        access: HerAccessContext,
        memoryId: String
    ): List<HerDebugTraceMeta> = withContext(Dispatchers.IO) {
        mutex.withLock {
            val scopeId = access.scopeId ?: return@withLock emptyList()
            if (scopeId.isBlank() || memoryId.isBlank() || !access.canReadScope(scopeId)) {
                return@withLock emptyList()
            }
            listLocked(context).filter { meta ->
                meta.scopeId == scopeId && runCatching {
                    loadLocked(context, meta.traceId)?.let { trace ->
                        trace.scopeId == scopeId && traceReferencesMemory(trace, memoryId)
                    } == true
                }.getOrDefault(false)
            }
        }
    }

    internal fun traceReferencesMemory(trace: HerDebugTrace, memoryId: String): Boolean =
        trace.usedMemoryIds.contains(memoryId) ||
            trace.recall.memories.any { it.id == memoryId } ||
            trace.generationRequest?.memories?.any { it.id == memoryId } == true ||
            trace.recallAudit?.memoryHits?.any { it.memoryId == memoryId } == true

    /**
     * Erasure append: remove encrypted diagnostic traces that reference erased
     * memory/event/proposal IDs or source messages. Idempotent; keeps other Scopes.
     */
    internal suspend fun eraseReferences(
        context: Context,
        tombstone: HerMemoryErasureTombstone
    ): Result<Unit> = withContext(Dispatchers.IO) {
        mutex.withLock {
            runCatching {
                val memoryIds = (tombstone.removedMemoryIds + tombstone.memoryId).toSet()
                val eventIds = tombstone.removedEventIds.toSet()
                val proposalIds = tombstone.removedProposalIds.toSet()
                val messageIds = tombstone.sourceMessageIds.toSet()
                root(context).listFiles()
                    ?.filter { it.isFile && it.name.endsWith(".enc") }
                    ?.forEach { file ->
                        val trace = runCatching {
                            val plain = decryptText(file.readBytes())
                            gson.fromJson(plain, HerDebugTrace::class.java)
                        }.getOrNull() ?: return@forEach
                        val hit = trace.usedMemoryIds.any { it in memoryIds } ||
                            trace.usedEventIds.any { it in eventIds } ||
                            trace.recall.memories.any { it.id in memoryIds } ||
                            trace.recall.events.any { it.id in eventIds } ||
                            trace.recallAudit?.memoryHits?.any { it.memoryId in memoryIds } == true ||
                            trace.recallAudit?.eventHits?.any { it.eventId in eventIds } == true ||
                            trace.generationRequest?.memories?.any { it.id in memoryIds } == true ||
                            trace.generationRequest?.events?.any { it.id in eventIds } == true ||
                            trace.contextMessageIds.any { it in messageIds } ||
                            (trace.scopeId == tombstone.scopeId &&
                                (trace.gatewayEventId?.let { it in proposalIds } == true ||
                                    trace.traceId in proposalIds))
                        if (hit) runCatching { file.delete() }
                    }
                Unit
            }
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

    /** Clears only traces belonging to the authorized Scope. */
    internal suspend fun clearForAccess(context: Context, access: HerAccessContext) {
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val scopeId = access.scopeId ?: return@withLock
                if (scopeId.isBlank() || !access.canReadScope(scopeId)) return@withLock
                listLocked(context).filter { it.scopeId == scopeId }.forEach { meta ->
                    root(context).listFiles()
                        ?.firstOrNull {
                            it.isFile && it.name.endsWith(".enc") &&
                                it.name.contains("--${meta.traceId}--")
                        }
                        ?.let { file -> runCatching { file.delete() } }
                }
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
