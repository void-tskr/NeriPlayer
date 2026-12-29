package com.dsh.unzip.ui.her

internal const val HER_QQ_KIND_PRIVATE = "private"
internal const val HER_QQ_KIND_GROUP = "group"

internal const val HER_QQ_INBOX_STATUS_RECEIVED = "RECEIVED"
internal const val HER_QQ_INBOX_STATUS_PROCESSING = "PROCESSING"
internal const val HER_QQ_INBOX_STATUS_COMPLETED = "COMPLETED"
internal const val HER_QQ_INBOX_STATUS_RETRYABLE = "RETRYABLE"
internal const val HER_QQ_INBOX_STATUS_FAILED = "FAILED"

internal const val HER_QQ_OUTBOX_STATUS_PENDING = "PENDING"
internal const val HER_QQ_OUTBOX_STATUS_SENDING = "SENDING"
internal const val HER_QQ_OUTBOX_STATUS_SENT = "SENT"
internal const val HER_QQ_OUTBOX_STATUS_RETRYABLE = "RETRYABLE"
internal const val HER_QQ_OUTBOX_STATUS_FAILED = "FAILED"
internal const val HER_QQ_OUTBOX_STATUS_UNKNOWN = "UNKNOWN"

internal const val HER_QQ_INBOX_MAX_RECORDS = 500
internal const val HER_QQ_INBOX_RETENTION_MS = 7L * 24L * 60L * 60L * 1000L
internal const val HER_QQ_INBOX_CONTENT_MAX_CHARS = 16_000
internal const val HER_QQ_INBOX_MAX_ATTEMPTS = 5
internal const val HER_QQ_PROCESSING_TIMEOUT_MS = 180_000L
internal const val HER_QQ_DELIVERY_TIMEOUT_MS = 90_000L
internal const val HER_QQ_OUTBOX_SENDING_STALE_MS = 180_000L
internal const val HER_QQ_GROUP_LAST_TTL_MS = 24L * 60L * 60L * 1000L
internal const val HER_QQ_OUTBOX_MAX_RECORDS = 200
internal const val HER_QQ_OUTBOX_RETENTION_MS = 7L * 24L * 60L * 60L * 1000L
internal const val HER_QQ_OUTBOX_CONTENT_MAX_CHARS = 16_000
internal const val HER_QQ_OUTBOX_MAX_ATTEMPTS = 5

/**
 * Durable receive receipt. The payload fields exist only while the receipt is
 * unfinished (RECEIVED/PROCESSING/RETRYABLE/FAILED); COMPLETED receipts drop
 * the payload and remain as a short-lived deduplication tombstone.
 */
internal data class HerQqInboxReceipt(
    val eventId: String,
    val msgId: String,
    val kind: String,
    val conversationKey: String,
    val senderOpenId: String,
    val groupOpenId: String? = null,
    val content: String,
    val images: List<String> = emptyList(),
    val atMe: Boolean = true,
    val seq: Long? = null,
    val status: String = HER_QQ_INBOX_STATUS_RECEIVED,
    val attempts: Int = 0,
    val receivedAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val userMessageId: String? = null,
    val replyMessageId: String? = null,
    val outboxId: String? = null,
    val error: String? = null
)

internal data class HerQqOutboxRecord(
    val id: String = newHerId("qqout"),
    val idempotencyKey: String,
    val targetKind: String,
    val targetId: String,
    val replyToMsgId: String? = null,
    val content: String,
    val status: String = HER_QQ_OUTBOX_STATUS_PENDING,
    val attempts: Int = 0,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val lastAttemptAt: Long? = null,
    val sentAt: Long? = null,
    val localMessageId: String? = null,
    val externalMessageId: String? = null,
    val sourceEventId: String? = null,
    val messageSeq: Int = 1,
    val nextAttemptAt: Long? = null,
    val error: String? = null,
    /** 1.8 linkage to the authoritative ActionIntent; null for legacy/reactive replies. */
    val sourceActionIntentId: String? = null,
    val dispatchStartedAt: Long? = null,
    val transportEligibleAt: Long? = null
)

internal data class HerQqGatewaySession(
    val sessionId: String,
    val resumeUrl: String = "",
    val lastSeq: Long? = null,
    val updatedAt: Long = System.currentTimeMillis()
)

internal data class HerQqInboxAdmission(
    val committed: Boolean,
    val accepted: Boolean,
    val duplicate: Boolean,
    val result: HerStateCommitResult
)

internal data class HerQqOutboxClaim(
    val committed: Boolean,
    val record: HerQqOutboxRecord?,
    val result: HerStateCommitResult
)

internal fun trimQqReliability(state: HerState, now: Long = System.currentTimeMillis()): HerState {
    val inboxCutoff = now - HER_QQ_INBOX_RETENTION_MS
    val outboxCutoff = now - HER_QQ_OUTBOX_RETENTION_MS
    val activeInbox = state.qqInbox.filter {
        it.status == HER_QQ_INBOX_STATUS_RECEIVED ||
            it.status == HER_QQ_INBOX_STATUS_PROCESSING ||
            it.status == HER_QQ_INBOX_STATUS_RETRYABLE
    }
    val inboxRoom = (HER_QQ_INBOX_MAX_RECORDS - activeInbox.size).coerceAtLeast(0)
    val terminalInbox = state.qqInbox
        .filter {
            it.status != HER_QQ_INBOX_STATUS_RECEIVED &&
                it.status != HER_QQ_INBOX_STATUS_PROCESSING &&
                it.status != HER_QQ_INBOX_STATUS_RETRYABLE &&
                it.updatedAt >= inboxCutoff
        }
        .sortedBy { it.updatedAt }
        .takeLast(inboxRoom)
    val inbox = activeInbox + terminalInbox
    val activeOutbox = state.qqOutbox.filter {
        it.status == HER_QQ_OUTBOX_STATUS_PENDING ||
            it.status == HER_QQ_OUTBOX_STATUS_SENDING ||
            it.status == HER_QQ_OUTBOX_STATUS_RETRYABLE
    }
    val outboxRoom = (HER_QQ_OUTBOX_MAX_RECORDS - activeOutbox.size).coerceAtLeast(0)
    val terminalOutbox = state.qqOutbox
        .filter {
            it.status != HER_QQ_OUTBOX_STATUS_PENDING &&
                it.status != HER_QQ_OUTBOX_STATUS_SENDING &&
                it.status != HER_QQ_OUTBOX_STATUS_RETRYABLE &&
                it.updatedAt >= outboxCutoff
        }
        .sortedBy { it.updatedAt }
        .takeLast(outboxRoom)
    return state.copy(qqInbox = inbox, qqOutbox = activeOutbox + terminalOutbox)
}
