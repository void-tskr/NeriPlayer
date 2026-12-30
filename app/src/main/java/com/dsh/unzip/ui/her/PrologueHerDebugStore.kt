package com.dsh.unzip.ui.her

import android.content.Context
import com.google.gson.GsonBuilder
import com.google.gson.JsonElement
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/** Non-content report for an ERASURE cleanup of encrypted diagnostic traces. */
internal data class HerDebugErasureReport(
    val removedRelated: Int = 0,
    val removedUnparseable: Int = 0,
    val removedUnscoped: Int = 0,
    val preservedOtherScope: Int = 0,
    val failures: List<String> = emptyList()
)

internal class HerDebugErasureException(
    val report: HerDebugErasureReport,
    message: String
) : IllegalStateException(message)

/**
 * 调试日志独立存储：加密保存、最多 80 条 / 约 4MB，写入在独立 IO 协程里，
 * 不进入 state.enc、不进入记忆或 JSONL 样本，也不阻塞聊天。
 *
 * ERASURE barrier: the tombstone is the authoritative source of erased IDs and
 * Scope. This store keeps only an in-memory monotonic guard sequence plus the
 * erased IDs from tombstones. Existing files are removed synchronously under the
 * same Mutex as writes; a queued/delayed write that predates the barrier or
 * references an erased ID is dropped before touching disk. Other Scopes are
 * never deleted. The barrier metadata is not an authoritative data store and is
 * not persisted; authoritative tombstones remain in HerState and drive startup
 * reconciliation.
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
    /** Production uses File.delete(); tests can force delete failure deterministically. */
    internal var fileDeleter: (File) -> Boolean = { it.delete() }
    /** Test seam: suspends a queued async write before it acquires the file Mutex. */
    internal var writeGate: (suspend (HerDebugTrace) -> Unit)? = null

    private val barrierLock = Any()
    private var writeSequence = 0L
    private var globalBarrierSequence = 0L
    private var globalBarrierAt = 0L
    private val scopeBarrierSequence = HashMap<String, Long>()
    private val scopeBarrierAt = HashMap<String, Long>()
    private val erasedMemoryIds = HashSet<String>()
    private val erasedEventIds = HashSet<String>()
    private val erasedProposalIds = HashSet<String>()
    private val erasedSourceMessageIds = HashSet<String>()

    private data class ErasedIds(
        val memoryIds: Set<String>,
        val eventIds: Set<String>,
        val proposalIds: Set<String>,
        val sourceMessageIds: Set<String>
    )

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
        "reason",
        "proactiveDecision"
    )

    private fun root(context: Context): File =
        File(File(context.filesDir, "her"), DIR_NAME).apply { mkdirs() }

    internal fun newTraceId(): String = newHerId("trace")

    /** Monotonic sequence used to mark trace start / queue order against ERASURE. */
    internal fun nextWriteSequence(): Long = synchronized(barrierLock) { ++writeSequence }

    internal fun recordAsync(context: Context, trace: HerDebugTrace): Job {
        val app = context.applicationContext ?: context
        val enqueueSequence = nextWriteSequence()
        return scope.launch {
            runCatching { writeGate?.invoke(trace) }
            mutex.withLock {
                runCatching { writeTrace(app, trace, enqueueSequence) }
            }
        }
    }

    /** Synchronous write through the same encrypted store (explicit save/tests). */
    internal suspend fun record(context: Context, trace: HerDebugTrace): Result<Unit> =
        withContext(Dispatchers.IO) {
            val guardSequence = trace.writeGuardSequence.takeIf { it > 0L } ?: nextWriteSequence()
            mutex.withLock {
                runCatching { writeTrace(context.applicationContext ?: context, trace, guardSequence) }
            }
        }

    /**
     * Proactive traces span decision -> generation -> asynchronous QQ dispatch.
     * Keep one traceId and replace its prior file instead of appending a new trace.
     */
    internal suspend fun upsert(context: Context, trace: HerDebugTrace): Result<Unit> =
        withContext(Dispatchers.IO) {
            val app = context.applicationContext ?: context
            val guardSequence = trace.writeGuardSequence.takeIf { it > 0L } ?: nextWriteSequence()
            mutex.withLock {
                runCatching {
                    val dir = root(app)
                    val oldFiles = dir.listFiles()?.filter {
                        it.isFile && it.name.endsWith(".enc") &&
                            it.name.contains("--${trace.traceId}--")
                    }.orEmpty()
                    writeTrace(app, trace, guardSequence)
                    val currentName = traceFileName(trace)
                    oldFiles.forEach { file ->
                        if (file.name != currentName) runCatching { file.delete() }
                    }
                }
            }
        }

    /** Find an in-flight proactive trace by Action ID (debug builds only). */
    internal suspend fun findProactiveByAction(
        context: Context,
        actionId: String
    ): HerDebugTrace? = withContext(Dispatchers.IO) {
        if (actionId.isBlank()) return@withContext null
        mutex.withLock {
            root(context).listFiles()
                ?.filter { it.isFile && it.name.endsWith(".enc") }
                ?.mapNotNull { file -> parseTraceFile(file).getOrNull() }
                ?.filter { it.channel == "proactive" && it.proactiveActionId == actionId }
                ?.sortedByDescending { it.startedAt }
                ?.firstOrNull()
        }
    }

    /** Find a proactive trace by Outbox ID after a process restart (debug builds only). */
    internal suspend fun findProactiveByOutbox(
        context: Context,
        outboxId: String
    ): HerDebugTrace? = withContext(Dispatchers.IO) {
        if (outboxId.isBlank()) return@withContext null
        mutex.withLock {
            root(context).listFiles()
                ?.filter { it.isFile && it.name.endsWith(".enc") }
                ?.mapNotNull { file -> parseTraceFile(file).getOrNull() }
                ?.filter { it.channel == "proactive" && it.proactiveOutboxId == outboxId }
                ?.sortedByDescending { it.startedAt }
                ?.firstOrNull()
        }
    }

    private fun registerBarrierLocked(tombstone: HerMemoryErasureTombstone) {
        val scopeId = tombstone.scopeId
        if (scopeId.isNotBlank()) {
            val sequence = ++writeSequence
            scopeBarrierSequence[scopeId] = sequence
            scopeBarrierAt[scopeId] = System.currentTimeMillis()
        }
        (tombstone.removedMemoryIds + tombstone.memoryId)
            .filter { it.isNotBlank() }.forEach { erasedMemoryIds += it }
        tombstone.removedEventIds.filter { it.isNotBlank() }.forEach { erasedEventIds += it }
        tombstone.removedProposalIds.filter { it.isNotBlank() }.forEach { erasedProposalIds += it }
        tombstone.sourceMessageIds.filter { it.isNotBlank() }.forEach { erasedSourceMessageIds += it }
    }

    private fun currentErasedIdsLocked(): ErasedIds = ErasedIds(
        memoryIds = erasedMemoryIds.toSet(),
        eventIds = erasedEventIds.toSet(),
        proposalIds = erasedProposalIds.toSet(),
        sourceMessageIds = erasedSourceMessageIds.toSet()
    )

    private fun isBarrierBlocked(trace: HerDebugTrace, enqueueSequence: Long): Boolean =
        synchronized(barrierLock) {
            val scopeId = trace.scopeId
            val scopeBarrier = if (scopeId.isBlank()) 0L else scopeBarrierSequence[scopeId] ?: 0L
            val scopeBarrierAtValue = if (scopeId.isBlank()) 0L else scopeBarrierAt[scopeId] ?: 0L
            val barrierSequence = maxOf(scopeBarrier, globalBarrierSequence)
            val barrierAt = maxOf(scopeBarrierAtValue, globalBarrierAt)
            val guard = trace.writeGuardSequence.takeIf { it > 0L } ?: enqueueSequence
            if (barrierSequence > 0L && guard > 0L && guard <= barrierSequence) {
                return@synchronized true
            }
            // Bounded fallback for direct/legacy traces without a captured guard
            // sequence. Synthetic/old timestamps far outside the current clock are
            // ignored so normal post-barrier writes are not accidentally dropped.
            if (trace.writeGuardSequence <= 0L && barrierSequence > 0L && trace.startedAt > 0L &&
                barrierAt > 0L && trace.startedAt < barrierAt &&
                barrierAt - trace.startedAt <= 24L * 60L * 60L * 1000L
            ) {
                return@synchronized true
            }
            traceReferencesErasure(trace, currentErasedIdsLocked())
        }

    private fun writeTrace(context: Context, trace: HerDebugTrace, guardSequence: Long) {
        // Checked under the file Mutex so no erasure can complete between this check
        // and the atomic write; eraseReferences increments the barrier under the same Mutex.
        if (isBarrierBlocked(trace, guardSequence)) return
        limitTrace(trace)
        val file = File(root(context), traceFileName(trace))
        val plain = prettyGson.toJson(trace)
        val bytes = encryptText(plain)
        PrologueHerAtomicFile.writeBlocking(file, bytes)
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

    private fun parseTraceFile(file: File): Result<HerDebugTrace> = runCatching {
        val plain = decryptText(file.readBytes())
        val trace = gson.fromJson(plain, HerDebugTrace::class.java)
            ?: error("empty trace payload")
        if (trace.traceId.isBlank() || trace.startedAt <= 0L) {
            error("trace missing required identity")
        }
        trace
    }

    private fun loadLocked(context: Context, traceId: String): HerDebugTrace? {
        val file = root(context).listFiles()
            ?.firstOrNull { it.isFile && it.name.endsWith(".enc") && it.name.contains("--$traceId--") }
            ?: return null
        return parseTraceFile(file).getOrNull()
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

    private fun traceReferencesErasure(trace: HerDebugTrace, ids: ErasedIds): Boolean {
        val memoryIds = buildList {
            addAll(trace.usedMemoryIds)
            trace.recall.memories.forEach { add(it.id) }
            trace.generationRequest?.memories?.forEach { add(it.id) }
            trace.recallAudit?.memoryHits?.forEach { add(it.memoryId) }
            trace.cognition?.reevokedMemoryIds?.forEach { add(it) }
        }
        val eventIds = buildList {
            addAll(trace.usedEventIds)
            trace.recall.events.forEach { add(it.id) }
            trace.generationRequest?.events?.forEach { add(it.id) }
            trace.recallAudit?.eventHits?.forEach { add(it.eventId) }
        }
        val proposalIds = buildList {
            addAll(trace.relatedProposalIds)
            trace.gatewayEventId?.takeIf { it.isNotBlank() }?.let(::add)
            trace.traceId.takeIf { it.isNotBlank() }?.let(::add)
        }
        val sourceMessageIds = buildList {
            addAll(trace.contextMessageIds)
            addAll(trace.relatedSourceMessageIds)
        }
        return memoryIds.any { it.isNotBlank() && it in ids.memoryIds } ||
            eventIds.any { it.isNotBlank() && it in ids.eventIds } ||
            proposalIds.any { it.isNotBlank() && it in ids.proposalIds } ||
            sourceMessageIds.any { it.isNotBlank() && it in ids.sourceMessageIds }
    }

    private fun deleteChecked(
        file: File,
        failures: MutableList<String>,
        reason: String
    ): Boolean {
        val deletedResult = runCatching { fileDeleter(file) }
        if (deletedResult.isFailure) {
            failures += "$reason:${file.name}:${deletedResult.exceptionOrNull()?.javaClass?.simpleName}"
            return false
        }
        val deleted = deletedResult.getOrDefault(false)
        if (!deleted || file.exists()) {
            failures += "$reason:${file.name}"
            return false
        }
        return true
    }

    /**
     * Erasure append: remove encrypted diagnostic traces that reference erased
     * memory/event/proposal IDs or source messages. Idempotent; keeps other Scopes.
     * Unparseable files that may belong to the target Scope (target filename or
     * unknown/legacy Scope) are conservatively deleted and reported. Any delete
     * failure returns Result.failure and leaves the authoritative retry path intact.
     */
    internal suspend fun eraseReferences(
        context: Context,
        tombstone: HerMemoryErasureTombstone
    ): Result<HerDebugErasureReport> = withContext(Dispatchers.IO) {
        mutex.withLock {
            val ids = synchronized(barrierLock) {
                registerBarrierLocked(tombstone)
                currentErasedIdsLocked()
            }
            val targetScope = tombstone.scopeId
            val failures = ArrayList<String>()
            var removedRelated = 0
            var removedUnparseable = 0
            var removedUnscoped = 0
            var preservedForeign = 0
            val files = root(context).listFiles()
                ?.filter { it.isFile && it.name.endsWith(".enc") }
                .orEmpty()
            for (file in files) {
                val declaredScope = metaFrom(file)?.scopeId.orEmpty()
                val parsed = parseTraceFile(file)
                if (parsed.isSuccess) {
                    val trace = parsed.getOrThrow()
                    val parsedScope = trace.scopeId
                    val matchesErasure = traceReferencesErasure(trace, ids)
                    val targetDeclared = targetScope.isNotBlank() && declaredScope == targetScope
                    val targetParsed = targetScope.isNotBlank() && parsedScope == targetScope
                    val targetScopeConflict = targetDeclared != targetParsed &&
                        (targetDeclared || targetParsed)
                    when {
                        targetScopeConflict -> {
                            if (deleteChecked(file, failures, "erase_unparseable_target")) {
                                removedUnparseable++
                            }
                        }
                        matchesErasure -> {
                            if (deleteChecked(file, failures, "erase_related")) removedRelated++
                        }
                        declaredScope.isNotBlank() && declaredScope != targetScope -> {
                            preservedForeign++
                        }
                        parsedScope.isNotBlank() && parsedScope != targetScope -> {
                            preservedForeign++
                        }
                    }
                } else {
                    when {
                        targetScope.isNotBlank() && declaredScope == targetScope -> {
                            if (deleteChecked(file, failures, "erase_unparseable_target")) {
                                removedUnparseable++
                            }
                        }
                        declaredScope.isBlank() -> {
                            if (deleteChecked(file, failures, "erase_unscoped")) removedUnscoped++
                        }
                        else -> preservedForeign++
                    }
                }
            }
            val report = HerDebugErasureReport(
                removedRelated = removedRelated,
                removedUnparseable = removedUnparseable,
                removedUnscoped = removedUnscoped,
                preservedOtherScope = preservedForeign,
                failures = failures.toList()
            )
            if (failures.isNotEmpty()) {
                Result.failure(
                    HerDebugErasureException(
                        report = report,
                        message = "debug trace erasure failed: ${failures.joinToString("; ")}"
                    )
                )
            } else {
                Result.success(report)
            }
        }
    }

    internal suspend fun clear(context: Context): Result<Unit> {
        return withContext(Dispatchers.IO) {
            mutex.withLock {
                synchronized(barrierLock) {
                    val sequence = ++writeSequence
                    globalBarrierSequence = sequence
                    globalBarrierAt = System.currentTimeMillis()
                }
                val failures = ArrayList<String>()
                root(context).listFiles()
                    ?.filter { it.isFile && it.name.endsWith(".enc") }
                    ?.forEach { file -> deleteChecked(file, failures, "clear_all") }
                if (failures.isEmpty()) Result.success(Unit)
                else Result.failure(IllegalStateException("debug trace clear failed: ${failures.joinToString("; ")}"))
            }
        }
    }

    /** Clears only traces belonging to the authorized Scope; reports deletion failures. */
    internal suspend fun clearForAccess(
        context: Context,
        access: HerAccessContext
    ): Result<Unit> = withContext(Dispatchers.IO) {
        mutex.withLock {
            val scopeId = access.scopeId?.takeIf { it.isNotBlank() }
                ?: return@withLock Result.failure(IllegalStateException("scope access unavailable"))
            if (!access.canReadScope(scopeId)) {
                return@withLock Result.failure(IllegalStateException("scope access denied"))
            }
            synchronized(barrierLock) {
                val sequence = ++writeSequence
                scopeBarrierSequence[scopeId] = sequence
                scopeBarrierAt[scopeId] = System.currentTimeMillis()
            }
            val failures = ArrayList<String>()
            root(context).listFiles()
                ?.filter { it.isFile && it.name.endsWith(".enc") }
                ?.forEach { file ->
                    val meta = metaFrom(file) ?: return@forEach
                    if (meta.scopeId != scopeId) return@forEach
                    deleteChecked(file, failures, "clear_scope")
                }
            if (failures.isEmpty()) Result.success(Unit)
            else Result.failure(IllegalStateException("debug trace clear failed: ${failures.joinToString("; ")}"))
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
        trace.contextMessageIds = trace.contextMessageIds.take(MAX_FIXED_IDS)
        trace.relatedProposalIds = trace.relatedProposalIds.take(MAX_FIXED_IDS)
        trace.relatedSourceMessageIds = trace.relatedSourceMessageIds.take(MAX_FIXED_IDS)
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
