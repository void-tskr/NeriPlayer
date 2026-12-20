package com.dsh.unzip.ui.her

/**
 * Service-side ingress adapter. It is deliberately free of Android APIs so the
 * exact receipt/seq admission and queue handoff used by the foreground service
 * can be exercised by JVM tests.
 */
internal suspend fun admitQqPrivateIncoming(
    coordinator: PrologueHerStateCoordinator,
    access: HerAccessContext,
    message: QqIncomingMessage,
    enqueue: suspend (HerQqInboxReceipt) -> Unit
): Boolean {
    val receipt = HerQqInboxReceipt(
        eventId = message.eventId.ifBlank { message.msgId },
        msgId = message.msgId,
        kind = HER_QQ_KIND_PRIVATE,
        conversationKey = "private:${message.openId}",
        senderOpenId = message.openId,
        content = message.content,
        images = message.images,
        seq = message.seq
    )
    val admission = coordinator.acceptQqInbound(access, receipt, message.seq)
    if (!admission.committed) return false
    if (admission.accepted && receipt.content.length <= HER_QQ_INBOX_CONTENT_MAX_CHARS) {
        enqueue(receipt)
    }
    return true
}

internal suspend fun admitQqGroupIncoming(
    coordinator: PrologueHerStateCoordinator,
    access: HerAccessContext,
    message: QqGroupIncomingMessage,
    enqueue: suspend (HerQqInboxReceipt) -> Unit
): Boolean {
    val receipt = HerQqInboxReceipt(
        eventId = message.eventId.ifBlank { message.msgId },
        msgId = message.msgId,
        kind = HER_QQ_KIND_GROUP,
        conversationKey = "group:${message.groupOpenId}",
        senderOpenId = message.memberOpenId,
        groupOpenId = message.groupOpenId,
        content = message.content,
        images = message.images,
        atMe = message.atMe,
        seq = message.seq
    )
    val admission = coordinator.acceptQqInbound(access, receipt, message.seq)
    if (!admission.committed) return false
    if (admission.accepted && receipt.content.length <= HER_QQ_INBOX_CONTENT_MAX_CHARS) {
        enqueue(receipt)
    }
    return true
}
