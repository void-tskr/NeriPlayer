package com.dsh.unzip.ui.her

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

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
        senderName = message.memberName,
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

/**
 * Computes when the next durability scan is actually useful. A single scheduler
 * task consumes this delay, so nextAttemptAt and SENDING timeouts do not depend
 * on the five-minute periodic task and do not create one job per record.
 */
internal fun nextQqReliabilityScanDelayMs(
    state: HerState,
    queuedInbox: Set<String>,
    queuedOutbox: Set<String>,
    now: Long,
    maxDelayMs: Long = 300_000L
): Long? {
    var earliest: Long? = null
    fun consider(at: Long) {
        val current = earliest
        if (current == null || at < current) earliest = at
    }
    state.qqInbox.forEach { receipt ->
        if ((receipt.status == HER_QQ_INBOX_STATUS_RECEIVED ||
                receipt.status == HER_QQ_INBOX_STATUS_RETRYABLE) &&
            receipt.eventId !in queuedInbox
        ) {
            consider(now + 5_000L)
        }
    }
    state.qqOutbox.forEach { record ->
        when (record.status) {
            HER_QQ_OUTBOX_STATUS_PENDING,
            HER_QQ_OUTBOX_STATUS_RETRYABLE -> {
                if (record.id !in queuedOutbox) {
                    consider(maxOf(now + 5_000L, record.nextAttemptAt ?: now))
                }
            }
            HER_QQ_OUTBOX_STATUS_SENDING -> {
                val staleAt = (record.lastAttemptAt ?: record.updatedAt) +
                    HER_QQ_OUTBOX_SENDING_STALE_MS
                consider(staleAt)
            }
        }
    }
    val due = earliest ?: return null
    return (due - now).coerceIn(1_000L, maxDelayMs)
}

/**
 * SharedPreferences has no expiry. Drop previous-day count buckets and old
 * group_last_ markers so a long-running service cannot accumulate keys forever.
 */
internal fun groupRateKeysToRemove(
    keys: Set<String>,
    values: Map<String, Long>,
    now: Long,
    today: String
): Set<String> = keys.filterTo(LinkedHashSet()) { key ->
    when {
        key.startsWith("group_count_") -> !key.endsWith(today)
        key.startsWith("group_last_") ->
            now - (values[key] ?: 0L) > HER_QQ_GROUP_LAST_TTL_MS
        else -> false
    }
}

/**
 * Single-task scheduler for durability scans. schedule()/cancel() are
 * linearizable under one lock and a monotonic token prevents a cancelled or
 * replaced job from clearing or running work for the next task. Every
 * reschedule replaces (or keeps) the one pending job, so Retry-After and
 * SENDING deadlines never create an unbounded number of scan tasks.
 */
internal class PrologueHerReliabilityScheduler(
    private val scope: CoroutineScope,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
    private val action: suspend () -> Unit
) {
    private val lock = Any()
    private var job: Job? = null
    private var dueAt: Long = Long.MAX_VALUE
    private var token: Long = 0L

    fun schedule(delayMs: Long) {
        synchronized(lock) {
            if (!scope.isActive) return
            val wait = delayMs.coerceAtLeast(500L)
            val target = nowMs() + wait
            val existing = job
            if (existing?.isActive == true && dueAt <= target) return
            existing?.cancel()
            val myToken = ++token
            dueAt = target
            job = scope.launch {
                delay(wait)
                val proceed = synchronized(lock) {
                    if (myToken == token) {
                        job = null
                        dueAt = Long.MAX_VALUE
                        true
                    } else {
                        false
                    }
                }
                if (proceed && isActive) action()
            }
        }
    }

    fun cancel() {
        synchronized(lock) {
            token++
            job?.cancel()
            job = null
            dueAt = Long.MAX_VALUE
        }
    }

    internal fun hasPendingForTest(): Boolean = synchronized(lock) {
        job?.isActive == true
    }
}
