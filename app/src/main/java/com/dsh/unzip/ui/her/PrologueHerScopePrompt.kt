package com.dsh.unzip.ui.her

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal const val HER_COGNITION_CONTEXT_MAX_CHARS = 1_200
internal const val HER_EXTRACTION_TRANSCRIPT_MAX_CHARS = 8_000
internal const val HER_COGNITION_ITEM_MAX_CHARS = 400

internal data class HerDiaryPromptInput(
    val day: String,
    val transcript: String,
    /** Exactly the messages whose complete lines are present in [transcript]. */
    val messages: List<HerChatMessage> = emptyList()
)

internal data class HerSelfPromptInput(
    val existing: String,
    val diary: String,
    val memoryLines: String,
    val transcript: String,
    val eventLines: String = "",
    val sourceMemoryIds: List<String> = emptyList(),
    val sourceEventIds: List<String> = emptyList(),
    val sourceDiaryId: String? = null,
    val sourceMessageIds: List<String> = emptyList()
)

internal data class HerExtractionPromptInput(
    /**
     * Exactly the messages whose complete lines are present in [transcript].
     * This is the only candidate set accepted for sourceMessageIds verification.
     */
    val transcriptMessages: List<HerChatMessage>,
    val scopedMemories: List<HerMemory>,
    val scopedEvents: List<HerEvent>,
    val transcript: String,
    val existing: String,
    val events: String,
    val isGroupScope: Boolean = false
)

internal data class HerReflectionPromptInput(
    val periodStart: Long,
    val periodEnd: Long = 0L,
    val memories: List<HerMemory> = emptyList(),
    val events: List<HerEvent> = emptyList()
)

/** Bounded, private-only long-term cognition used by the formal reply prompt. */
internal data class HerLongTermCognitionInput(
    val diary: String? = null,
    val self: String? = null,
    val reflection: String? = null,
    val totalChars: Int = 0
) {
    val isEmpty: Boolean get() = diary.isNullOrBlank() && self.isNullOrBlank() && reflection.isNullOrBlank()
}

/**
 * Builds the exact human-readable input material used by private generation.
 * It always uses the authorized Scope (not the readable union), so group/character
 * records can never be promoted into a private memory, diary, self version or reflection.
 */
internal object PrologueHerScopePrompt {
    private fun activeMemories(state: HerState, access: HerAccessContext): List<HerMemory> =
        state.scopedMemories(access).filter { it.isRetrievableMemory() }

    private fun activeEvents(state: HerState, access: HerAccessContext): List<HerEvent> =
        state.scopedEvents(access).filter { it.summary.isNotBlank() && it.isRetrievableEvent() }

    private fun messageLine(message: HerChatMessage, herName: String): String =
        (if (message.role == "user") "用户" else herName.ifBlank { "她" }) +
            "：" + message.content

    private fun selectMessagesWithinBudget(
        messages: List<HerChatMessage>,
        herName: String,
        maxChars: Int
    ): List<HerChatMessage> {
        val selectedReversed = ArrayList<HerChatMessage>()
        var length = 0
        for (message in messages.asReversed()) {
            if (message.content.isBlank()) continue
            val lineLength = messageLine(message, herName).length
            val separator = if (selectedReversed.isEmpty()) 0 else 1
            if (length + separator + lineLength > maxChars) break
            selectedReversed += message
            length += separator + lineLength
        }
        return selectedReversed.asReversed()
    }

    fun diaryInput(
        state: HerState,
        access: HerAccessContext,
        day: String = LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE)
    ): HerDiaryPromptInput {
        if (!state.isPrivateAccess(access)) return HerDiaryPromptInput(day, "", emptyList())
        val herName = state.persona.name.ifBlank { "她" }
        val dayMessages = state.scopedMessages(access).filter {
            it.content.isNotBlank() && Instant.ofEpochMilli(it.createdAt)
                .atZone(ZoneId.systemDefault())
                .toLocalDate()
                .format(DateTimeFormatter.ISO_LOCAL_DATE) == day
        }
        // Never fall back to older messages: a diary for a day without messages is skipped.
        val selected = selectMessagesWithinBudget(dayMessages, herName, 10_000)
        val transcript = selected.joinToString("\n") { messageLine(it, herName) }
        return HerDiaryPromptInput(day, transcript, selected)
    }

    fun selfInput(
        state: HerState,
        access: HerAccessContext
    ): HerSelfPromptInput {
        if (!state.isPrivateAccess(access)) return HerSelfPromptInput("", "", "", "")
        val herName = state.persona.name.ifBlank { "她" }
        val existing = state.scopedSelfVersions(access)
            .filter { it.content.isNotBlank() }
            .maxByOrNull { it.createdAt }?.content.orEmpty()
        val diaryRecord = state.scopedDiaries(access)
            .filter { it.content.isNotBlank() }
            .maxWithOrNull(compareBy<HerDiary> { it.date }.thenBy { it.updatedAt })
        val diary = diaryRecord?.content.orEmpty()
        val memories = activeMemories(state, access).takeLast(12)
        val events = activeEvents(state, access).takeLast(10)
        val memoryLines = memories.joinToString("\n") { "- ${it.content}" }
        val eventLines = events.joinToString("\n") { "- ${it.summary}" }
        val transcriptMessages = selectMessagesWithinBudget(
            state.scopedMessages(access).takeLast(12),
            herName,
            6_000
        )
        val transcript = transcriptMessages.joinToString("\n") { messageLine(it, herName) }
        return HerSelfPromptInput(
            existing = existing,
            diary = diary,
            memoryLines = memoryLines,
            transcript = transcript,
            eventLines = eventLines,
            sourceMemoryIds = memories.map { it.id },
            sourceEventIds = events.map { it.id },
            sourceDiaryId = diaryRecord?.id,
            sourceMessageIds = transcriptMessages.map { it.id }
        )
    }

    fun extractionInput(
        state: HerState,
        access: HerAccessContext,
        auto: Boolean,
        query: String,
        since: Long? = null,
        sinceMessageId: String? = null,
        batchMessages: List<HerChatMessage>? = null
    ): HerExtractionPromptInput {
        val privateScope = state.isPrivateAccess(access)
        val groupScope = state.isGroupAccess(access)
        if (!privateScope && !groupScope) {
            return HerExtractionPromptInput(
                transcriptMessages = emptyList(), scopedMemories = emptyList(),
                scopedEvents = emptyList(), transcript = "", existing = "", events = ""
            )
        }
        val scopedMessages = state.scopedMessages(access)
        val scopedMemories = activeMemories(state, access)
        val scopedEvents = activeEvents(state, access)
        fun lineFor(message: HerChatMessage): String =
            "[${message.id}] " + message.herSpeakerLabel() + "：" + message.content

        val transcriptMessages: List<HerChatMessage>
        val transcript: String
        if (batchMessages != null) {
            // A caller-supplied batch is only an order/content carrier; every entry
            // must resolve to an authorized message in this exact Scope and channel.
            val authorizedById = scopedMessages.associateBy { it.id }
            val verifiedBatch = batchMessages.filter { candidate ->
                val persisted = authorizedById[candidate.id] ?: return@filter false
                candidate.scopeId == access.scopeId &&
                    access.canReadScope(candidate.scopeId) &&
                    candidate.channelId.isNotBlank() &&
                    persisted.scopeId == candidate.scopeId &&
                    persisted.channelId == candidate.channelId &&
                    persisted.conversationId == candidate.conversationId
            }
            // Batch order is already stable (createdAt, id). Keep the earliest complete
            // messages that fit the prompt budget so a later cursor never skips them.
            val selected = ArrayList<HerChatMessage>()
            var length = 0
            for (message in verifiedBatch) {
                val line = lineFor(message)
                val separator = if (selected.isEmpty()) 0 else 1
                if (length + separator + line.length > HER_EXTRACTION_TRANSCRIPT_MAX_CHARS) break
                selected += message
                length += separator + line.length
            }
            transcriptMessages = selected
            transcript = selected.joinToString("\n") { lineFor(it) }
        } else {
            val filtered = if (since == null) {
                scopedMessages
            } else {
                scopedMessages.orderedForExtraction().filter {
                    it.isAfterExtractionCursor(
                        HerMemoryExtractionCursor(
                            scopeId = access.scopeId.orEmpty(),
                            lastExtractedMessageAt = since,
                            lastExtractedMessageId = sinceMessageId
                        )
                    )
                }
            }
            val candidates = if (since != null) {
                filtered.take(if (auto) 16 else 24)
            } else {
                filtered.takeLast(if (auto) 16 else 24)
            }
            val selected = ArrayList<HerChatMessage>()
            if (since == null) {
                // Legacy callers without a cursor historically keep the most recent lines.
                val reversed = ArrayList<HerChatMessage>()
                var length = 0
                for (message in candidates.asReversed()) {
                    val line = lineFor(message)
                    val separator = if (reversed.isEmpty()) 0 else 1
                    if (length + separator + line.length > HER_EXTRACTION_TRANSCRIPT_MAX_CHARS) break
                    reversed += message
                    length += separator + line.length
                }
                selected += reversed.asReversed()
            } else {
                var length = 0
                for (message in candidates) {
                    val line = lineFor(message)
                    val separator = if (selected.isEmpty()) 0 else 1
                    if (length + separator + line.length > HER_EXTRACTION_TRANSCRIPT_MAX_CHARS) break
                    selected += message
                    length += separator + line.length
                }
            }
            transcriptMessages = selected
            transcript = selected.joinToString("\n") { lineFor(it) }
        }
        val existing = scopedMemories.takeLast(20).joinToString("\n") { "- ${it.content}" }
        val events = scopedEvents.takeLast(10).joinToString("\n") { "- ${it.summary}" }
        return HerExtractionPromptInput(
            transcriptMessages = transcriptMessages,
            scopedMemories = scopedMemories,
            scopedEvents = scopedEvents,
            transcript = transcript,
            existing = existing,
            events = events,
            isGroupScope = groupScope
        )
    }

    fun reflectionInput(
        state: HerState,
        access: HerAccessContext,
        now: Long = System.currentTimeMillis()
    ): HerReflectionPromptInput {
        if (!state.isPrivateAccess(access)) {
            return HerReflectionPromptInput(periodStart = now, periodEnd = now)
        }
        val previousEnd = state.scopedReflections(access)
            .filter { it.periodEnd > 0L }
            .maxOfOrNull { it.periodEnd }
        val periodStart = previousEnd?.takeIf { it > 0L } ?: (now - 7 * 86_400_000L)
        val memories = activeMemories(state, access).filter {
            val at = it.occurredAt ?: it.extractedAt ?: it.updatedAt
            at in periodStart..now
        }.takeLast(20)
        val events = activeEvents(state, access).filter {
            val at = it.occurredAt ?: it.extractedAt ?: it.updatedAt
            at in periodStart..now
        }.takeLast(20)
        return HerReflectionPromptInput(
            periodStart = periodStart,
            periodEnd = now,
            memories = memories,
            events = events
        )
    }

    /**
     * Deterministic, bounded context for the formal reply prompt. Only PRIVATE Access
     * gets any content; group/other/no access gets an empty value. Each category is
     * capped by one latest record and 400 chars, total <= 1200 chars.
     */
    fun longTermCognition(
        state: HerState,
        access: HerAccessContext?
    ): HerLongTermCognitionInput {
        if (!state.isPrivateAccess(access)) return HerLongTermCognitionInput()
        val privateAccess = access ?: return HerLongTermCognitionInput()
        val latestDiary = state.scopedDiaries(privateAccess)
            .filter { it.content.isNotBlank() }
            .maxWithOrNull(compareBy<HerDiary> { it.date }.thenBy { it.updatedAt })
            ?.content?.trim()
        val latestSelf = state.scopedSelfVersions(privateAccess)
            .filter { it.content.isNotBlank() }
            .maxByOrNull { it.createdAt }
            ?.content?.trim()
        val latestReflection = state.scopedReflections(privateAccess)
            .filter { it.content.isNotBlank() }
            .maxByOrNull { it.periodEnd }
            ?.content?.trim()
        var remaining = HER_COGNITION_CONTEXT_MAX_CHARS
        fun bounded(value: String?): String? {
            if (value.isNullOrBlank() || remaining <= 0) return null
            val limited = value.take(minOf(HER_COGNITION_ITEM_MAX_CHARS, remaining))
            remaining -= limited.length
            return limited
        }
        val diary = bounded(latestDiary)
        val self = bounded(latestSelf)
        val reflection = bounded(latestReflection)
        val total = listOfNotNull(diary, self, reflection).sumOf { it.length }
        return HerLongTermCognitionInput(diary, self, reflection, total)
    }
}
