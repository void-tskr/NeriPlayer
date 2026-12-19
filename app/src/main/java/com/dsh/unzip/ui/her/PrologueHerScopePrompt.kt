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
    val inputMessages: List<HerChatMessage>,
    val scopedMemories: List<HerMemory>,
    val scopedEvents: List<HerEvent>,
    val sourceMessage: HerChatMessage?,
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
        val inputMessages = state.scopedMessages(access)
        val scopedMemories = state.scopedMemories(access)
        val scopedEvents = state.scopedEvents(access)
        val sourceMessage = inputMessages.lastOrNull()
        val transcript = inputMessages.takeLast(if (auto) 16 else 24)
            .joinToString("\n") {
                (if (it.role == "user") "用户" else "她") + "：" + it.content
            }.take(8_000)
        val existing = scopedMemories.takeLast(20).joinToString("\n") { "- ${it.content}" }
        val events = scopedEvents.takeLast(10).joinToString("\n") { "- ${it.summary}" }
        return HerExtractionPromptInput(
            inputMessages = inputMessages,
            scopedMemories = scopedMemories,
            scopedEvents = scopedEvents,
            sourceMessage = sourceMessage,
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
