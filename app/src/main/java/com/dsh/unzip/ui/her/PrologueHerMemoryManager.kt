package com.dsh.unzip.ui.her

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

internal typealias HerTextCompleter = suspend (HerState, String, String, String, Int) -> String

internal data class HerMemoryExtractionOutcome(
    val committed: Boolean = false,
    val skipped: Boolean = false,
    val addedMemories: Int = 0,
    val addedEvents: Int = 0,
    val message: String? = null
)

internal data class HerPendingSelf(
    val content: String,
    val sourceMemoryIds: List<String> = emptyList(),
    val sourceEventIds: List<String> = emptyList(),
    val sourceDiaryId: String? = null,
    val sourceMessageIds: List<String> = emptyList(),
    val createdAt: Long = System.currentTimeMillis()
)

internal data class HerMemoryExtractionDraft(
    val memories: List<HerMemory> = emptyList(),
    val events: List<HerEvent> = emptyList()
)

internal object PrologueHerDiaryAttemptPolicy {
    internal const val MAX_ATTEMPTS_PER_DAY = 3

    fun canAttempt(lastDate: String?, attempts: Int, today: String): Boolean =
        lastDate != today || attempts < MAX_ATTEMPTS_PER_DAY

    fun nextAttempts(lastDate: String?, attempts: Int, today: String): Int =
        if (lastDate == today) attempts + 1 else 1
}

internal const val HER_MEMORY_EXTRACTION_BATCH_SIZE = 16
internal const val HER_MEMORY_EXTRACTION_FORCE_BATCH_SIZE = 24

/** Stable pagination order for extraction; message id breaks equal timestamps. */
internal fun List<HerChatMessage>.orderedForExtraction(): List<HerChatMessage> =
    sortedWith(compareBy<HerChatMessage> { it.createdAt }.thenBy { it.id })

internal fun HerChatMessage.isAfterExtractionCursor(
    cursor: HerMemoryExtractionCursor?
): Boolean {
    if (cursor == null) return true
    return createdAt > cursor.lastExtractedMessageAt ||
        (createdAt == cursor.lastExtractedMessageAt &&
            id > cursor.lastExtractedMessageId.orEmpty())
}

internal fun HerMemoryExtractionCursor?.isBeforeExtractionPosition(
    createdAt: Long,
    messageId: String
): Boolean {
    if (this == null) return true
    return createdAt > lastExtractedMessageAt ||
        (createdAt == lastExtractedMessageAt &&
            messageId > lastExtractedMessageId.orEmpty())
}

internal fun HerChatMessage.extractionTranscriptLineLength(): Int {
    val prefix = "[$id] ".length + herSpeakerLabel().length + 1
    return prefix + content.length
}

/**
 * Splits an overlong message into complete chunks that each fit the extraction
 * transcript budget. Chunk boundaries are chosen on Unicode code points, so a
 * surrogate pair (for example an emoji) is never split across two model requests.
 * No content is discarded; the same source message id is kept on every chunk so
 * provenance remains attached to the original message.
 */
internal fun HerChatMessage.splitForExtraction(
    maxChars: Int = HER_EXTRACTION_TRANSCRIPT_MAX_CHARS
): List<HerChatMessage> {
    val prefix = "[$id] ".length + herSpeakerLabel().length + 1
    val maxContent = (maxChars - prefix).coerceAtLeast(1)
    if (content.length <= maxContent) return listOf(this)
    val chunks = ArrayList<String>()
    var start = 0
    while (start < content.length) {
        var end = start
        var used = 0
        while (end < content.length) {
            val codePoint = content.codePointAt(end)
            val charCount = Character.charCount(codePoint)
            if (used + charCount > maxContent) break
            used += charCount
            end += charCount
        }
        if (end == start) {
            // The remaining budget cannot fit a supplementary code point. Keep the
            // whole code point so progress is possible; this only happens when the
            // prefix leaves less than two UTF-16 units for content.
            val codePoint = content.codePointAt(start)
            end = start + Character.charCount(codePoint)
        }
        chunks += content.substring(start, end)
        start = end
    }
    return chunks.map { copy(content = it) }
}

/** Appends a revision and applies the bounded revision retention policy. */
internal fun appendMemoryRevision(
    revisions: List<HerMemoryRevision>,
    audits: List<HerMemoryRevisionTrimAudit>,
    revision: HerMemoryRevision,
    now: Long
): Pair<List<HerMemoryRevision>, List<HerMemoryRevisionTrimAudit>> =
    trimMemoryRevisions(revisions + revision, audits, now)

internal fun trimMemoryRevisions(
    revisions: List<HerMemoryRevision>,
    audits: List<HerMemoryRevisionTrimAudit>,
    now: Long,
    maxRecords: Int = HER_MEMORY_REVISION_MAX_RECORDS,
    maxPerMemory: Int = HER_MEMORY_REVISION_MAX_PER_MEMORY,
    maxAudits: Int = HER_MEMORY_REVISION_TRIM_AUDIT_MAX
): Pair<List<HerMemoryRevision>, List<HerMemoryRevisionTrimAudit>> {
    var next = revisions
    var removed = 0
    if (maxPerMemory > 0) {
        val keepIds = next.groupBy { it.memoryId }
            .flatMap { (_, list) -> list.takeLast(maxPerMemory) }
            .mapTo(HashSet()) { it.id }
        if (keepIds.size < next.size) {
            removed += next.size - keepIds.size
            next = next.filter { it.id in keepIds }
        }
    }
    if (maxRecords > 0 && next.size > maxRecords) {
        val keep = next.takeLast(maxRecords)
        removed += next.size - keep.size
        next = keep
    }
    var nextAudits = audits
    if (removed > 0) {
        nextAudits = (nextAudits + HerMemoryRevisionTrimAudit(
            removedCount = removed,
            remainingCount = next.size,
            reason = "revision_cap",
            createdAt = now
        )).takeLast(maxAudits.coerceAtLeast(0))
    }
    return next to nextAudits
}

/** Snapshots the current memory state as a revision without inventing sources. */
internal fun HerMemory.toMemoryRevision(
    action: String,
    now: Long,
    reason: String = ""
): HerMemoryRevision = HerMemoryRevision(
    memoryId = id,
    scopeId = scopeId,
    action = action,
    content = content,
    kind = kind,
    importance = importance,
    sourceMessageId = sourceMessageId,
    sourceMessageIds = sourceMessageIds,
    sourceChannelId = sourceChannelId,
    sourceConversationId = sourceConversationId,
    sources = sources,
    occurredAt = occurredAt,
    extractedAt = extractedAt,
    provenanceStatus = provenanceStatus,
    confidence = confidence,
    userConfirmed = userConfirmed,
    supersededBy = supersededBy,
    revokedAt = revokedAt,
    reason = reason,
    createdAt = now
)

/**
 * Resolves model/import source IDs against the current State and Access. Unknown,
 * cross-scope and unauthorized IDs are discarded; never falls back to another message.
 */
internal fun HerState.resolveCommitSources(
    access: HerAccessContext,
    rawIds: List<String>,
    scopeId: String = access.scopeId.orEmpty()
): HerExtractionSource {
    if (scopeId.isBlank()) return HerExtractionSource()
    val candidates = messages.filter {
        it.scopeId == scopeId && access.canReadScope(it.scopeId)
    }
    return PrologueHerExtractionSources.resolve(rawIds, candidates)
}

/**
 * Marks records whose referenced messages/memories/events are no longer present as
 * source_unavailable while keeping the original IDs. Records without source IDs are
 * left untouched. A null scope updates every scope (migration/import normalization).
 */
internal fun HerState.markUnavailableCognitionSources(scopeId: String? = null): HerState {
    val messageIds = messages.mapTo(HashSet()) { it.id }
    val evidenceIdsByScope = memoryEvidences.groupBy({ it.scopeId }, { it.sourceId })
    val memoryIds = memories.mapTo(HashSet()) { it.id }
    val eventIds = events.mapTo(HashSet()) { it.id }
    fun inScope(recordScopeId: String): Boolean =
        scopeId == null || recordScopeId == scopeId

    fun unavailable(current: String, requiredIds: List<String>, available: Set<String>): String {
        if (requiredIds.isEmpty()) return current
        if (current == HER_PROVENANCE_QUARANTINED) return current
        return if (requiredIds.any { it !in available }) HER_PROVENANCE_UNAVAILABLE else current
    }

    fun availableForScope(recordScope: String): Set<String> =
        if (scopeId == null) messageIds + memoryEvidences.map { it.sourceId }
        else messageIds + evidenceIdsByScope[recordScope].orEmpty()
    val nextMemories = memories.map { memory ->
        if (!inScope(memory.scopeId)) return@map memory
        val required = (memory.sourceMessageIds + listOfNotNull(memory.sourceMessageId)).distinct()
        val next = unavailable(memory.provenanceStatus, required, availableForScope(memory.scopeId))
        if (next == memory.provenanceStatus) memory else memory.copy(provenanceStatus = next)
    }
    val nextEvents = events.map { event ->
        if (!inScope(event.scopeId)) return@map event
        val required = (event.sourceMessageIds + listOfNotNull(event.sourceMessageId)).distinct()
        val next = unavailable(event.provenanceStatus, required, availableForScope(event.scopeId))
        if (next == event.provenanceStatus) event else event.copy(provenanceStatus = next)
    }
    val nextDiaries = diaries.map { diary ->
        if (!inScope(diary.scopeId)) return@map diary
        val next = unavailable(diary.provenanceStatus, diary.sourceMessageIds, messageIds)
        if (next == diary.provenanceStatus) diary else diary.copy(provenanceStatus = next)
    }
    val nextSelfVersions = selfVersions.map { self ->
        if (!inScope(self.scopeId)) return@map self
        val missingDiary = self.sourceDiaryId?.let { diaryId ->
            diaries.none { it.id == diaryId && it.scopeId == self.scopeId }
        } == true
        val missing = self.sourceMemoryIds.any { it !in memoryIds } ||
            self.sourceEventIds.any { it !in eventIds } ||
            self.sourceMessageIds.any { it !in messageIds } ||
            missingDiary
        val next = if (missing && self.provenanceStatus != HER_PROVENANCE_QUARANTINED) {
            HER_PROVENANCE_UNAVAILABLE
        } else self.provenanceStatus
        if (next == self.provenanceStatus) self else self.copy(provenanceStatus = next)
    }
    val nextReflections = reflections.map { reflection ->
        if (!inScope(reflection.scopeId)) return@map reflection
        val missing = reflection.sourceMemoryIds.any { it !in memoryIds } ||
            reflection.sourceEventIds.any { it !in eventIds }
        val next = if (missing && reflection.provenanceStatus != HER_PROVENANCE_QUARANTINED) {
            HER_PROVENANCE_UNAVAILABLE
        } else reflection.provenanceStatus
        if (next == reflection.provenanceStatus) reflection else reflection.copy(provenanceStatus = next)
    }
    val nextRevisions = memoryRevisions.map { revision ->
        if (!inScope(revision.scopeId)) return@map revision
        val required = (revision.sourceMessageIds + listOfNotNull(revision.sourceMessageId)).distinct()
        val next = unavailable(revision.provenanceStatus, required, availableForScope(revision.scopeId))
        if (next == revision.provenanceStatus) revision else revision.copy(provenanceStatus = next)
    }
    if (nextMemories == memories && nextEvents == events && nextDiaries == diaries &&
        nextSelfVersions == selfVersions && nextReflections == reflections &&
        nextRevisions == memoryRevisions
    ) return this
    return copy(
        memories = nextMemories,
        events = nextEvents,
        diaries = nextDiaries,
        selfVersions = nextSelfVersions,
        reflections = nextReflections,
        memoryRevisions = nextRevisions
    )
}

/**
 * Unified private-scope memory formation for local and authorized QQ private chat.
 * The network call never holds the StateCoordinator lock; the final commit revalidates
 * sources, Scope, deduplication and cursor against the latest State.
 */
internal class PrologueHerMemoryManager(
    private val coordinator: PrologueHerStateCoordinator,
    private val taskStore: PrologueHerMemoryTaskStore? = null,
    private val modelGateway: PrologueHerModelGateway? = null,
    private val complete: HerTextCompleter = { state, apiKey, system, prompt, maxTokens ->
        PrologueHerAi.complete(state, apiKey, system, prompt, maxTokens = maxTokens)
    }
) {
    private val extractionAdmissionMutex = Mutex()
    private val inFlightExtractionScopes = HashSet<String>()
    private val reflectionMutex = Mutex()

    suspend fun extract(
        access: HerAccessContext,
        apiKey: String,
        force: Boolean = false,
        now: Long = System.currentTimeMillis()
    ): HerMemoryExtractionOutcome {
        val scopeKey = access.scopeId.orEmpty()
        val admitted = extractionAdmissionMutex.withLock {
            scopeKey.isNotBlank() && inFlightExtractionScopes.add(scopeKey)
        }
        if (!admitted) {
            return HerMemoryExtractionOutcome(skipped = true, message = "该 Scope 已有整理任务")
        }
        var task: HerMemoryTask? = null
        return try {
            if (taskStore != null) {
                val revision = (coordinator.snapshot() as? HerStateReadResult.Success)?.state?.stateRevision ?: 0L
                val key = "extract:$scopeKey:$revision:${if (force) 1 else 0}:${now / 60_000L}"
                val existing = taskStore.load().getOrNull()?.tasks?.firstOrNull { it.idempotencyKey == key }
                if (existing?.status == HER_MEMORY_TASK_STATUS_COMPLETED) {
                    return HerMemoryExtractionOutcome(skipped = true, message = "该批次已整理")
                }
                val nextTask = (existing ?: HerMemoryTask(
                    idempotencyKey = key,
                    taskType = HER_MEMORY_TASK_TYPE_EXTRACT,
                    scopeId = scopeKey,
                    inputRevision = revision,
                    baseStateRevision = revision,
                    createdAt = now
                )).copy(
                    status = HER_MEMORY_TASK_STATUS_RUNNING,
                    attemptCount = ((existing?.attemptCount ?: 0) + 1).coerceAtMost(10),
                    startedAt = now,
                    leaseOwner = "memory-manager",
                    leaseUntil = now + 60_000L
                )
                taskStore.upsert(nextTask)
                task = nextTask
            }
            val outcome = extractAdmitted(access, apiKey, force, now)
            task?.let { current ->
                taskStore?.update(current.taskId) {
                    it.copy(
                        status = if (outcome.committed || outcome.skipped) HER_MEMORY_TASK_STATUS_COMPLETED else HER_MEMORY_TASK_STATUS_FAILED,
                        completedAt = now,
                        lastError = outcome.message.orEmpty()
                    )
                }
            }
            outcome
        } catch (e: CancellationException) {
            task?.let { current ->
                taskStore?.update(current.taskId) {
                    it.copy(
                        status = HER_MEMORY_TASK_STATUS_CANCELLED,
                        completedAt = System.currentTimeMillis(),
                        cancelRequested = true,
                        lastError = "cancelled"
                    )
                }
            }
            throw e
        } catch (e: Throwable) {
            task?.let { current ->
                taskStore?.update(current.taskId) {
                    it.copy(
                        status = HER_MEMORY_TASK_STATUS_FAILED,
                        completedAt = System.currentTimeMillis(),
                        lastError = e.message.orEmpty()
                    )
                }
            }
            HerMemoryExtractionOutcome(message = e.message ?: "整理记忆失败")
        } finally {
            extractionAdmissionMutex.withLock { inFlightExtractionScopes.remove(scopeKey) }
        }
    }

    private suspend fun extractAdmitted(
        access: HerAccessContext,
        apiKey: String,
        force: Boolean = false,
        now: Long = System.currentTimeMillis()
    ): HerMemoryExtractionOutcome {

        val state = (coordinator.snapshot() as? HerStateReadResult.Success)?.state
            ?: return HerMemoryExtractionOutcome(message = "状态不可用")
        if (!state.isPrivateAccess(access) && !state.isGroupAccess(access)) {
            return HerMemoryExtractionOutcome(message = "只有私人或群聊 Scope 可以形成记忆")
        }
        if (validateAccessInState(state, access) !is HerAccessValidation.Valid) {
            return HerMemoryExtractionOutcome(message = "记忆访问权限已失效")
        }
        val cursor = state.memoryExtractionCursors
            .firstOrNull { it.scopeId == access.scopeId }
        val ordered = state.scopedMessages(access).orderedForExtraction()
        val pending = ordered.filter { it.isAfterExtractionCursor(cursor) }
        val batch: List<HerChatMessage>
        val advanceCursor: Boolean
        if (force) {
            if (pending.isNotEmpty()) {
                // Forced extraction still walks forward from the cursor so it cannot skip
                // older unprocessed messages; it only ignores the 6-message threshold.
                batch = pending.take(HER_MEMORY_EXTRACTION_FORCE_BATCH_SIZE)
                advanceCursor = true
            } else {
                // Re-extraction when the cursor is caught up does not move the cursor.
                batch = ordered.takeLast(HER_MEMORY_EXTRACTION_FORCE_BATCH_SIZE)
                advanceCursor = false
            }
        } else {
            if (pending.size < HER_MEMORY_EXTRACTION_MESSAGE_THRESHOLD) {
                return HerMemoryExtractionOutcome(skipped = true)
            }
            batch = pending.take(HER_MEMORY_EXTRACTION_BATCH_SIZE)
            advanceCursor = true
        }
        if (batch.isEmpty()) {
            return HerMemoryExtractionOutcome(
                skipped = true,
                message = if (force) "没有可整理的对话" else null
            )
        }
        val first = batch.first()
        val oversized = first.extractionTranscriptLineLength() >
            HER_EXTRACTION_TRANSCRIPT_MAX_CHARS
        val drafts = ArrayList<HerMemoryExtractionDraft>()
        var lastProcessed: HerChatMessage? = null
        try {
            if (oversized) {
                // Process every chunk of the overlong message before moving the cursor.
                for (chunk in first.splitForExtraction()) {
                    val chunkInput = PrologueHerScopePrompt.extractionInput(
                        state = state,
                        access = access,
                        auto = !force,
                        query = "",
                        batchMessages = listOf(chunk)
                    )
                    if (chunkInput.transcript.isBlank()) {
                        return HerMemoryExtractionOutcome(
                            skipped = true,
                            message = if (force) "没有可整理的对话" else null
                        )
                    }
                    val draft = completeAndParse(state, apiKey, chunkInput, access, now)
                        ?: return HerMemoryExtractionOutcome(
                            message = "整理失败：返回格式不正确"
                        )
                    drafts += draft
                }
                lastProcessed = first
                // Continue with the rest of this batch when possible. The cursor then
                // points to the last message actually included in a successful prompt.
                val rest = batch.drop(1)
                if (rest.isNotEmpty()) {
                    val restInput = PrologueHerScopePrompt.extractionInput(
                        state = state,
                        access = access,
                        auto = !force,
                        query = "",
                        batchMessages = rest
                    )
                    if (restInput.transcript.isNotBlank()) {
                        val draft = completeAndParse(state, apiKey, restInput, access, now)
                            ?: return HerMemoryExtractionOutcome(
                                message = "整理失败：返回格式不正确"
                            )
                        drafts += draft
                        lastProcessed = restInput.transcriptMessages.lastOrNull() ?: first
                    }
                }
            } else {
                val promptInput = PrologueHerScopePrompt.extractionInput(
                    state = state,
                    access = access,
                    auto = !force,
                    query = "",
                    batchMessages = batch
                )
                if (promptInput.transcript.isBlank()) {
                    return HerMemoryExtractionOutcome(
                        skipped = true,
                        message = if (force) "没有可整理的对话" else null
                    )
                }
                val draft = completeAndParse(state, apiKey, promptInput, access, now)
                    ?: return HerMemoryExtractionOutcome(
                        message = "整理失败：返回格式不正确"
                    )
                drafts += draft
                lastProcessed = promptInput.transcriptMessages.lastOrNull()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            return HerMemoryExtractionOutcome(message = e.message ?: "整理记忆失败")
        }
        val memories = drafts.flatMap { it.memories }
        val events = drafts.flatMap { it.events }
        // Only advance to the last message actually included in this successful batch.
        val last = if (advanceCursor) lastProcessed else null
        val result = coordinator.recordMemoryExtraction(
            access = access,
            memories = memories,
            events = events,
            cursorAt = last?.createdAt,
            cursorMessageId = last?.id,
            now = now
        )
        if (result !is HerStateCommitResult.Committed) {
            return HerMemoryExtractionOutcome(message = "记忆保存失败")
        }
        val addedMemories = memories.count { draftMemory ->
            result.state.memories.any { it.id == draftMemory.id }
        }
        val addedEvents = events.count { draftEvent ->
            result.state.events.any { it.id == draftEvent.id }
        }
        return HerMemoryExtractionOutcome(
            committed = true,
            addedMemories = addedMemories,
            addedEvents = addedEvents,
            message = if (force && addedMemories == 0 && addedEvents == 0) "没有整理出新的记忆" else null
        )
    }

    private suspend fun completeAndParse(
        state: HerState,
        apiKey: String,
        promptInput: HerExtractionPromptInput,
        access: HerAccessContext,
        now: Long
    ): HerMemoryExtractionDraft? {
        val system = extractionSystemPrompt(promptInput.isGroupScope)
        val prompt = buildExtractionPrompt(promptInput)
        val raw: String? = if (modelGateway != null) {
            modelGateway.background(
                idempotencyKey = "extract:${access.scopeId}:${prompt.hashCode()}:${now / 60_000L}",
                timeoutMs = 45_000L,
                maxAttempts = 2
            ) { complete(state, apiKey, system, prompt, 1_100) }.getOrNull()
        } else {
            withTimeoutOrNull(45_000L) { complete(state, apiKey, system, prompt, 1_100) }
        }
        if (raw == null) return null
        return parseExtraction(raw, promptInput, access, now)
    }

    suspend fun maybeGenerateReflection(
        access: HerAccessContext,
        apiKey: String,
        now: Long = System.currentTimeMillis()
    ): Boolean = reflectionMutex.withLock {
        val state = (coordinator.snapshot() as? HerStateReadResult.Success)?.state ?: return@withLock false
        if (!state.isPrivateAccess(access)) return@withLock false
        if (validateAccessInState(state, access) !is HerAccessValidation.Valid) return@withLock false
        val input = PrologueHerScopePrompt.reflectionInput(state, access, now)
        if (now - input.periodStart < 7 * 86_400_000L) return@withLock false
        if (input.memories.size + input.events.size < 10) return@withLock false
        val name = state.persona.name.ifBlank { "她" }
        val system = "你在帮$name 整理最近一段时间的自我反思。第一人称，简短，不空泛、不编造；只输出正文。"
        val prompt = buildString {
            append("周期：").append(input.periodStart).append(" → ").append(input.periodEnd).append("\n")
            append("最近的记忆：\n")
            input.memories.forEach { append("- ").append(it.content).append("\n") }
            append("最近的事件：\n")
            input.events.forEach { append("- ").append(it.summary).append("\n") }
            append("请写一段 100-220 字的周期反思。")
        }
        val content = try {
            complete(state, apiKey, system, prompt, 500).trim()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            return@withLock false
        }
        if (content.isBlank()) return@withLock false
        val before = state.reflections.size
        val result = coordinator.recordReflection(
            access = access,
            periodStart = input.periodStart,
            periodEnd = input.periodEnd,
            content = content,
            sourceMemoryIds = input.memories.map { it.id },
            sourceEventIds = input.events.map { it.id },
            now = now
        )
        result is HerStateCommitResult.Committed && result.state.reflections.size > before
    }

    suspend fun addMemory(
        access: HerAccessContext,
        content: String,
        kind: String = "fact",
        importance: Int = 3,
        confirmed: Boolean = true,
        now: Long = System.currentTimeMillis()
    ): HerStateCommitResult = coordinator.addMemory(
        access, content, kind, importance, confirmed, now
    )

    suspend fun updateMemory(
        access: HerAccessContext,
        id: String,
        content: String,
        kind: String,
        importance: Int,
        confirmed: Boolean = true,
        now: Long = System.currentTimeMillis()
    ): HerStateCommitResult = coordinator.updateMemory(
        access, id, content, kind, importance, confirmed, now
    )

    suspend fun confirmMemory(
        access: HerAccessContext,
        id: String,
        confirmed: Boolean = true,
        now: Long = System.currentTimeMillis()
    ): HerStateCommitResult = coordinator.confirmMemory(access, id, confirmed, now)

    suspend fun revokeMemory(
        access: HerAccessContext,
        id: String,
        reason: String = "user revoked",
        now: Long = System.currentTimeMillis()
    ): HerStateCommitResult = coordinator.revokeMemory(access, id, reason, now)

    suspend fun upsertDiary(
        access: HerAccessContext,
        day: String,
        content: String,
        sourceMessageIds: List<String>,
        now: Long = System.currentTimeMillis()
    ): HerStateCommitResult = coordinator.upsertDiary(
        access, day, content, sourceMessageIds, now
    )

    suspend fun recordSelfVersion(
        access: HerAccessContext,
        pending: HerPendingSelf,
        note: String = "",
        now: Long = System.currentTimeMillis()
    ): HerStateCommitResult = coordinator.recordSelfVersion(
        access = access,
        content = pending.content,
        note = note,
        sourceMemoryIds = pending.sourceMemoryIds,
        sourceEventIds = pending.sourceEventIds,
        sourceDiaryId = pending.sourceDiaryId,
        sourceMessageIds = pending.sourceMessageIds,
        now = now
    )

    private fun extractionSystemPrompt(groupScope: Boolean = false): String =
        (if (groupScope) {
            "你负责从群聊中提取该群自己的长期记忆和经历事件，不能把群成员的话当成私人用户的事实。群消息以 [消息ID] 和成员标签开头；提取内容应保留成员身份/归属，无法确认来源就不要提升为可靠事实。"
        } else "") +
        "你负责从对话中提取长期记忆和经历事件。只输出一个 JSON 对象，不要 Markdown，不要解释。格式：" +
            "{\"memories\":[{\"kind\":\"fact|preference|event|relationship|promise|intention\",\"content\":\"一句中文事实\",\"nature\":\"user_statement|supported|inference\",\"uncertain\":false,\"importance\":1-5,\"sourceMessageIds\":[\"消息ID\"]}]," +
            "\"events\":[{\"summary\":\"一件发生过的事\",\"nature\":\"user_statement|supported|inference\",\"uncertain\":false,\"importance\":1-5,\"sourceMessageIds\":[\"消息ID\"]}]}。" +
            "输入消息以 [消息ID] 开头。sourceMessageIds 只能填写本次输入中出现的 ID；无法确定来源就留空数组，不要猜测。" +
            "nature 必须按实际来源填写：用户亲口明确说出的内容写 user_statement；双方上下文可以支持但非用户直接陈述的写 supported；推测写 inference。" +
            "uncertain 表示内容存在歧义、可能与旧记忆冲突或需要用户确认；不要为了通过分类而伪造 user_statement。" +
            "只提取对以后聊天有用、由用户亲口说或双方明确约定的事；不要编造，也不要猜测事件实际发生时间。没有就返回空数组。"

    private fun buildExtractionPrompt(input: HerExtractionPromptInput): String = buildString {
        append("已有记忆（不要重复）：\n").append(input.existing.ifBlank { "（无）" }).append("\n\n")
        append("已有事件（不要重复）：\n").append(input.events.ifBlank { "（无）" }).append("\n\n")
        append("最近的对话：\n").append(input.transcript).append("\n\n")
        append("请输出 JSON。")
    }
}

internal fun parseExtraction(
    raw: String,
    input: HerExtractionPromptInput,
    access: HerAccessContext,
    now: Long
): HerMemoryExtractionDraft? {
    val cleaned = raw.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
    val obj = runCatching { JsonParser.parseString(cleaned).asJsonObject }.getOrNull() ?: return null
    // Both fields are required. Missing or wrong-typed fields are an extraction
    // failure, not a valid empty result, so the cursor must not advance.
    val memoryArray = obj.get("memories")
        ?.takeIf { it.isJsonArray }?.asJsonArray ?: return null
    val eventArray = obj.get("events")
        ?.takeIf { it.isJsonArray }?.asJsonArray ?: return null
    fun sourceIds(item: JsonObject): List<String> =
        item.get("sourceMessageIds")?.takeIf { it.isJsonArray }?.asJsonArray?.mapNotNull { element ->
            if (element.isJsonPrimitive) element.asString else null
        } ?: emptyList()
    fun sourceFor(item: JsonObject): HerExtractionSource =
        PrologueHerExtractionSources.resolve(sourceIds(item), input.transcriptMessages)

    val transcriptMessagesById = input.transcriptMessages.associateBy { it.id }

    // Source nature is never trusted from the model alone: a user_statement claim
    // requires actual user-message (private) or identified member-message (group) evidence.
    fun sourceNatureFor(item: JsonObject, source: HerExtractionSource): String {
        val uncertain = item.get("uncertain")?.takeIf { it.isJsonPrimitive }?.asBoolean ?: false
        if (uncertain || source.messageIds.isEmpty()) return HER_MEMORY_SOURCE_MODEL_INFERENCE
        val messages = source.messageIds.mapNotNull { transcriptMessagesById[it] }
        val roles = messages.map { it.role }
        val hasMember = messages.any { !it.senderId.isNullOrBlank() && it.role == "user" }
        val declared = item.get("nature")?.takeIf { it.isJsonPrimitive }?.asString
            ?.trim()?.lowercase().orEmpty()
        if (input.isGroupScope) {
            return if (declared in setOf("user_statement", "supported") && hasMember) {
                HER_MEMORY_SOURCE_SOURCE_SUPPORTED
            } else HER_MEMORY_SOURCE_MODEL_INFERENCE
        }
        return when (declared) {
            "user_statement" ->
                if (roles.any { it == "user" }) HER_MEMORY_SOURCE_USER_STATEMENT
                else HER_MEMORY_SOURCE_MODEL_INFERENCE
            "supported" ->
                if (roles.any { it == "user" || it == "assistant" }) HER_MEMORY_SOURCE_SOURCE_SUPPORTED
                else HER_MEMORY_SOURCE_MODEL_INFERENCE
            else -> HER_MEMORY_SOURCE_MODEL_INFERENCE
        }
    }

    val existingMemoryTexts = input.scopedMemories.map { it.content.trim() }.toMutableSet()
    val memories = ArrayList<HerMemory>()
    for (element in memoryArray) {
        if (!element.isJsonObject) continue
        val item = element.asJsonObject
        val content = item.get("content")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
        if (content.isBlank() || content in existingMemoryTexts) continue
        existingMemoryTexts += content
        val source = sourceFor(item)
        memories += HerMemory(
            kind = item.get("kind")?.takeIf { !it.isJsonNull }?.asString
                ?.let(::normalizeMemoryKind) ?: "fact",
            content = content.take(300),
            importance = item.get("importance")?.takeIf { !it.isJsonNull }?.asInt?.coerceIn(1, 5) ?: 3,
            sourceMessageId = source.primaryMessageId,
            occurredAt = null,
            scopeId = access.scopeId.orEmpty(),
            sourceChannelId = source.channelId,
            sourceConversationId = source.conversationId,
            sourceMessageIds = source.messageIds,
            sources = source.sources,
            extractedAt = now,
            provenanceStatus = if (source.messageIds.isNotEmpty()) {
                HER_PROVENANCE_APPROXIMATE
            } else HER_PROVENANCE_UNKNOWN,
            confidence = if (sourceNatureFor(item, source) == HER_MEMORY_SOURCE_MODEL_INFERENCE) 0.6f else 0.8f,
            sourceNature = sourceNatureFor(item, source),
            userConfirmed = false,
            createdAt = now,
            updatedAt = now
        )
        if (memories.size >= 12) break
    }
    val existingEventTexts = input.scopedEvents.map { it.summary.trim() }.toMutableSet()
    val events = ArrayList<HerEvent>()
    for (element in eventArray) {
        if (!element.isJsonObject) continue
        val item = element.asJsonObject
        val summary = item.get("summary")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
        if (summary.isBlank() || summary in existingEventTexts) continue
        existingEventTexts += summary
        val source = sourceFor(item)
        events += HerEvent(
            occurredAt = null,
            summary = summary.take(300),
            importance = item.get("importance")?.takeIf { !it.isJsonNull }?.asInt?.coerceIn(1, 5) ?: 3,
            sourceMessageId = source.primaryMessageId,
            scopeId = access.scopeId.orEmpty(),
            sourceChannelId = source.channelId,
            sourceConversationId = source.conversationId,
            sourceMessageIds = source.messageIds,
            sources = source.sources,
            extractedAt = now,
            provenanceStatus = if (source.messageIds.isNotEmpty()) {
                HER_PROVENANCE_APPROXIMATE
            } else HER_PROVENANCE_UNKNOWN,
            sourceNature = sourceNatureFor(item, source),
            createdAt = now,
            updatedAt = now
        )
        if (events.size >= 8) break
    }
    return HerMemoryExtractionDraft(memories, events)
}
