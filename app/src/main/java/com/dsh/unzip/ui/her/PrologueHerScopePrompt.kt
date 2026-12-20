package com.dsh.unzip.ui.her

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal data class HerDiaryPromptInput(
    val day: String,
    val transcript: String
)

internal data class HerSelfPromptInput(
    val existing: String,
    val diary: String,
    val memoryLines: String,
    val transcript: String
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
    val events: String
)

internal data class HerReflectionPromptInput(
    val periodStart: Long,
    val memories: List<HerMemory>,
    val events: List<HerEvent>
)

/**
 * Builds the exact human-readable input material used by private generation.
 * It always uses the authorized Scope (not the readable union), so group/character
 * records can never be promoted into a private memory, diary, self version or reflection.
 */
internal object PrologueHerScopePrompt {
    fun diaryInput(
        state: HerState,
        access: HerAccessContext,
        day: String = LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE)
    ): HerDiaryPromptInput {
        val scoped = state.scopedMessages(access)
        val dayMessages = scoped.filter {
            it.content.isNotBlank() && LocalDate.ofInstant(
                Instant.ofEpochMilli(it.createdAt),
                ZoneId.systemDefault()
            ).format(DateTimeFormatter.ISO_LOCAL_DATE) == day
        }.ifEmpty { scoped.takeLast(12) }
        val transcript = dayMessages.joinToString("\n") {
            (if (it.role == "user") "用户" else state.persona.name.ifBlank { "她" }) +
                "：" + it.content
        }.take(10_000)
        return HerDiaryPromptInput(day, transcript)
    }

    fun selfInput(
        state: HerState,
        access: HerAccessContext
    ): HerSelfPromptInput {
        val existing = state.scopedSelfVersions(access).lastOrNull()?.content.orEmpty()
        val diary = state.scopedDiaries(access).firstOrNull()?.content.orEmpty()
        val memoryLines = state.scopedMemories(access)
            .takeLast(12)
            .joinToString("\n") { "- ${it.content}" }
        val transcript = state.scopedMessages(access).takeLast(12).joinToString("\n") {
            (if (it.role == "user") "用户" else "她") + "：" + it.content
        }.take(6_000)
        return HerSelfPromptInput(existing, diary, memoryLines, transcript)
    }

    fun extractionInput(
        state: HerState,
        access: HerAccessContext,
        auto: Boolean,
        query: String
    ): HerExtractionPromptInput {
        val scopedMessages = state.scopedMessages(access)
        val scopedMemories = state.scopedMemories(access)
        val scopedEvents = state.scopedEvents(access)
        fun lineFor(message: HerChatMessage): String =
            "[${message.id}] " +
                (if (message.role == "user") "用户" else "她") + "：" + message.content
        val latestCandidates = scopedMessages.takeLast(if (auto) 16 else 24)
        val selectedReversed = ArrayList<Pair<HerChatMessage, String>>()
        var transcriptLength = 0
        for (message in latestCandidates.asReversed()) {
            val line = lineFor(message)
            val separatorLength = if (selectedReversed.isEmpty()) 0 else 1
            if (transcriptLength + separatorLength + line.length > 8_000) break
            selectedReversed += message to line
            transcriptLength += separatorLength + line.length
        }
        val selected = selectedReversed.asReversed()
        val transcriptMessages = selected.map { it.first }
        val transcript = selected.joinToString("\n") { it.second }
        val existing = scopedMemories.takeLast(20).joinToString("\n") { "- ${it.content}" }
        val events = scopedEvents.takeLast(10).joinToString("\n") { "- ${it.summary}" }
        return HerExtractionPromptInput(
            transcriptMessages = transcriptMessages,
            scopedMemories = scopedMemories,
            scopedEvents = scopedEvents,
            transcript = transcript,
            existing = existing,
            events = events
        )
    }

    fun reflectionInput(
        state: HerState,
        access: HerAccessContext,
        now: Long = System.currentTimeMillis()
    ): HerReflectionPromptInput {
        val periodStart = state.scopedReflections(access).lastOrNull()?.periodEnd
            ?: (now - 7 * 86_400_000L)
        return HerReflectionPromptInput(
            periodStart = periodStart,
            memories = state.scopedMemories(access).takeLast(20),
            events = state.scopedEvents(access).takeLast(20)
        )
    }
}
