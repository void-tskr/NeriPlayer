package moe.ouom.neriplayer.receipt

import java.security.SecureRandom
import java.util.Base64

internal interface HerDispatchTicket {
    val issuer: Any?
    val dispatchAttemptId: String get() = ""
}

internal class HerRedeemedDispatch constructor(
    val binding: HerDispatchBinding,
    val payload: Any?
)

/**
 * One-time, expiring, capacity-bounded, revocable in-memory ticket store.
 * Ticket values are opaque tokens created with 256 bits of SecureRandom entropy.
 */
internal class HerDispatchTicketStore(
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val ttlMs: Long = 5L * 60L * 1000L,
    private val maxPending: Int = 64
) {
    private class TokenTicket(
        val token: String,
        override val issuer: Any?,
        override val dispatchAttemptId: String
    ) : HerDispatchTicket
    private data class Record(
        val binding: HerDispatchBinding,
        val payload: Any?,
        val createdAt: Long,
        val expiresAt: Long,
        val sequence: Long
    )

    private val lock = Any()
    private val pending = LinkedHashMap<String, Record>()
    private val consumed = HashMap<String, Record>()
    private val settling = HashMap<String, Record>()
    private var sequence = 0L
    private val random = SecureRandom()

    fun issue(
        binding: HerDispatchBinding,
        payload: Any? = null,
        issuer: Any? = null
    ): HerDispatchTicket {
        synchronized(lock) {
            check(!restoreBlocked) { "restore_fence_closed" }
            val now = clock()
            cleanupLocked(now)
            check(pending.size < maxPending) { "ticket_capacity_full" }
            val bytes = ByteArray(32).also { random.nextBytes(it) }
            val token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
            val attemptBytes = ByteArray(32).also { random.nextBytes(it) }
            val attemptId = "attempt:" + Base64.getUrlEncoder().withoutPadding().encodeToString(attemptBytes)
            pending[token] = Record(binding, payload, now, now + ttlMs, ++sequence)
            return TokenTicket(token, issuer, attemptId)
        }
    }

    /**
     * Atomically validates and consumes a ticket exactly once. If validate
     * returns false the ticket is revoked and cannot be retried.
     */
    /** Capacity check for callers that must reject rather than throw; no eviction is performed. */
    fun canIssue(): Boolean = synchronized(lock) {
        cleanupLocked(clock())
        !restoreBlocked && pending.size < maxPending
    }

    fun redeem(
        ticket: HerDispatchTicket?,
        validate: (HerDispatchBinding, Any?) -> Boolean
    ): HerRedeemedDispatch? {
        if (ticket !is TokenTicket) return null
        synchronized(lock) {
            if (restoreBlocked) return null
            val now = clock()
            cleanupLocked(now)
            val record = pending[ticket.token] ?: return null
            if (now > record.expiresAt) {
                pending.remove(ticket.token)
                return null
            }
            if (!runCatching { validate(record.binding, record.payload) }.getOrDefault(false)) {
                pending.remove(ticket.token)
                return null
            }
            pending.remove(ticket.token)
            consumed[ticket.token] = record
            return HerRedeemedDispatch(record.binding, record.payload)
        }
    }

    /** Atomically takes an in-flight redeemed attempt so completion can run at most once. */
    fun takeConsumed(ticket: HerDispatchTicket?): HerRedeemedDispatch? {
        if (ticket !is TokenTicket) return null
        synchronized(lock) {
            if (restoreBlocked) return null
            val record = consumed.remove(ticket.token) ?: return null
            return HerRedeemedDispatch(record.binding, record.payload)
        }
    }

    /**
     * Enters the explicit settlement occupancy state. The Ticket remains in the
     * outstanding set until finishSettlement(), so Restore admission cannot linearize
     * between ticket consumption and the final State commit.
     */
    fun beginSettlement(ticket: HerDispatchTicket?): SettlementHandle? {
        if (ticket !is TokenTicket) return null
        synchronized(lock) {
            if (restoreBlocked) return null
            val record = consumed.remove(ticket.token) ?: return null
            settling[ticket.token] = record
            return SettlementHandle(
                token = ticket.token,
                dispatchAttemptId = ticket.dispatchAttemptId,
                redeemed = HerRedeemedDispatch(record.binding, record.payload)
            )
        }
    }

    fun isSettlementActive(handle: SettlementHandle): Boolean = synchronized(lock) {
        settling.containsKey(handle.token)
    }

    /** Explicit terminal release: called only after the final transaction committed or definitively failed. */
    fun finishSettlement(handle: SettlementHandle): Boolean = synchronized(lock) {
        settling.remove(handle.token) != null
    }

    /** Revokes all pending tickets matching the predicate; consumed attempts are untouched. */
    fun revokePending(predicate: (HerDispatchBinding) -> Boolean): Int {
        synchronized(lock) {
            val before = pending.size
            pending.entries.removeIf { predicate(it.value.binding) }
            return before - pending.size
        }
    }

    fun cleanupExpired(): Int = synchronized(lock) {
        val before = pending.size + consumed.size
        cleanupLocked(clock())
        before - pending.size - consumed.size
    }

    /** True while an unconsumed or in-flight (redeemed but not completed) ticket matches. */
    private var restoreBlocked: Boolean = false

    /** Atomically admits Restore only when no Ticket is pending/consumed and blocks new issue/redeem/complete. */
    fun tryBeginRestore(): Boolean = synchronized(lock) {
        if (restoreBlocked) return false
        if (pending.isNotEmpty() || consumed.isNotEmpty() || settling.isNotEmpty()) return false
        restoreBlocked = true
        true
    }

    /** Keep ticket paths blocked while Restore marker/State commit is incomplete or undecided. */
    fun blockForRestore() { synchronized(lock) { restoreBlocked = true } }

    /** Reopen ticket paths only after Restore commit is durable or before marker persisted/aborted. */
    fun openAfterRestore() { synchronized(lock) { restoreBlocked = false } }

    /** Restore fence: invalidate all pending/consumed tickets in one critical section. */
    fun clearForRestore(): Int = synchronized(lock) {
        val removed = pending.size + consumed.size + settling.size
        pending.clear()
        consumed.clear()
        settling.clear()
        removed
    }

    fun hasOutstanding(predicate: (HerDispatchBinding) -> Boolean): Boolean = synchronized(lock) {
        cleanupLocked(clock())
        pending.values.any { predicate(it.binding) } ||
            consumed.values.any { predicate(it.binding) } ||
            settling.values.any { predicate(it.binding) }
    }

    private fun cleanupLocked(now: Long) {
        pending.entries.removeIf { now > it.value.expiresAt }
        consumed.entries.removeIf { now > it.value.expiresAt }
    }

    internal fun pendingCountForTest(): Int = synchronized(lock) { pending.size }
    internal fun consumedCountForTest(): Int = synchronized(lock) { consumed.size }
    internal fun settlingCountForTest(): Int = synchronized(lock) { settling.size }
    internal fun clockForTest(): Long = clock()
    internal fun clearForTest() = synchronized(lock) { pending.clear(); consumed.clear(); settling.clear() }

    internal class SettlementHandle internal constructor(
        internal val token: String,
        val dispatchAttemptId: String,
        internal val redeemed: HerRedeemedDispatch
    )
}
