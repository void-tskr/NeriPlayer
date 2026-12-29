package moe.ouom.neriplayer.receipt.core.internal.state

import com.dsh.unzip.ui.her.HerChatMessage
import com.dsh.unzip.ui.her.HerSourceMessageRef

internal data class TrustedExtractionSource(
    val messageIds: List<String> = emptyList(),
    val primaryMessageId: String? = null,
    val channelId: String = "",
    val conversationId: String = "",
    val sources: List<HerSourceMessageRef> = emptyList()
)

internal object TrustedExtractionSources {
    fun resolve(rawIds: List<String>, inputMessages: List<HerChatMessage>): TrustedExtractionSource {
        val byId = inputMessages.associateBy { it.id }
        val valid = rawIds.map { it.trim() }
            .filter { it.isNotBlank() && it in byId }
            .distinct()
        val sources = valid.mapNotNull { byId[it] }
        val channelIds = sources.map { it.channelId }.filter { it.isNotBlank() }.distinct()
        val conversationIds = sources.map { it.conversationId }.filter { it.isNotBlank() }.distinct()
        return TrustedExtractionSource(
            messageIds = valid,
            primaryMessageId = valid.singleOrNull(),
            channelId = channelIds.singleOrNull().orEmpty(),
            conversationId = conversationIds.singleOrNull().orEmpty(),
            sources = sources.map {
                HerSourceMessageRef(
                    messageId = it.id,
                    channelId = it.channelId,
                    conversationId = it.conversationId
                )
            }
        )
    }
}
