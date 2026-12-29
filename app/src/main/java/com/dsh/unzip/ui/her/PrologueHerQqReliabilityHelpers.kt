package com.dsh.unzip.ui.her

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
