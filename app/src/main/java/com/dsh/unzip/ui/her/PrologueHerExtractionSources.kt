package com.dsh.unzip.ui.her

internal data class HerExtractionSource(
    val messageIds: List<String> = emptyList(),
    val primaryMessageId: String? = null,
    val channelId: String = "",
    val conversationId: String = "",
    val sources: List<HerSourceMessageRef> = emptyList()
)

/**
 * Maps model-returned source IDs back to the actual extraction input messages.
 * Unknown IDs are discarded. If no reliable ID is supplied, all source fields stay
 * empty; it never falls back to the last message.
 */
internal object PrologueHerExtractionSources {
    fun resolve(
        rawIds: List<String>,
        inputMessages: List<HerChatMessage>
    ): HerExtractionSource {
        val byId = inputMessages.associateBy { it.id }
        val valid = rawIds
            .map { it.trim() }
            .filter { it.isNotBlank() && it in byId }
            .distinct()
        val sources = valid.mapNotNull { byId[it] }
        val channelIds = sources.map { it.channelId }.filter { it.isNotBlank() }.distinct()
        val conversationIds = sources.map { it.conversationId }.filter { it.isNotBlank() }.distinct()
        return HerExtractionSource(
            messageIds = valid,
            primaryMessageId = valid.singleOrNull(),
            channelId = channelIds.singleOrNull().orEmpty(),
            conversationId = conversationIds.singleOrNull().orEmpty(),
            sources = sources.map {
                HerSourceMessageRef(
                    messageId = it.id,
                    channelId = it.channelId,
                    conversationId = it.conversationId,
                    senderId = it.senderId,
                    senderName = it.senderName
                )
            }
        )
    }
}
