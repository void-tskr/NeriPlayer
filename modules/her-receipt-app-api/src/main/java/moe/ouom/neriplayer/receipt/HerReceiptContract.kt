package moe.ouom.neriplayer.receipt

import android.content.Context

/** Read-only signed evidence contract; business code may hold/verify, never mint it. */
data class HerReceiptEvidence(
    val trustedSource: String = "",
    val externalMessageId: String? = null,
    val evidenceRef: String = "",
    val observedAt: Long = 0L,
    val relatedActionIntentId: String? = null,
    val relatedOutboxId: String? = null,
    val relatedLocalMessageId: String? = null,
    val relatedTargetId: String? = null,
    val sessionRef: String? = null,
    val receiptAdapterId: String? = null,
    val receiptHandle: String? = null
)

/**
 * Opaque one-time Coordinator capability. Only HerDispatchTicketStore can
 * construct a value that the store accepts; external implementations can never
 * redeem against the production store.
 */
interface HerDispatchTicket {
    /** Opaque routing reference supplied by the issuing store; implementations cannot redeem without store possession. */
    val issuer: Any?
    /** Unforgeable per-attempt identity bound into Evidence sessionRef; empty only for legacy/forged tickets. */
    val dispatchAttemptId: String get() = ""
}

enum class HerReceiptOutcome { SENT, FAILED, RETRYABLE, ACCEPTED, REJECTED, UNKNOWN }

/** Supplies a QQ access token; forceRefresh is used after HTTP 401. */
fun interface HerQqTokenSource {
    suspend fun token(forceRefresh: Boolean): String?
}

data class HerDispatchBinding(
    val actionIntentId: String,
    val outboxId: String? = null,
    val localMessageId: String? = null,
    val targetId: String,
    val scopeId: String,
    val dispatchRevision: Long,
    val content: String,
    val targetKind: String,
    val replyToMsgId: String? = null,
    val messageSeq: Int = 1,
    val appId: String = "",
    val appSecret: String = "",
    val apiBaseUrl: String = "https://api.bot.qq.com",
    val tokenSource: HerQqTokenSource? = null,
    val notificationTitle: String = "",
    val notificationText: String = "",
    /** Supplied by Coordinator at ticket issuance for the LocalHost transport. */
    val hostContext: Context? = null
)

/** Only the Coordinator/settlement implementation may redeem tickets and accept completed evidence. */
interface HerTicketRedeemPort {
    /** Atomically consumes ticket once after re-validating current state and returns the bound context. */
    suspend fun redeemDispatch(ticket: HerDispatchTicket): HerDispatchBinding?
    /** Receives a Trust-module result; must re-validate binding and one-time attempt state. */
    suspend fun completeDispatch(
        ticket: HerDispatchTicket,
        outcome: HerReceiptOutcome,
        evidence: HerReceiptEvidence?,
        externalMessageId: String?,
        error: String?,
        retryAfterMs: Long? = null
    ): Boolean
}

interface HerTrustedReceiptRuntime {
    /** Verify a signed production receipt without exposing signer/key material. */
    fun verify(evidence: HerReceiptEvidence?, now: Long): Boolean
    /** Persist the Host journal epoch fence before a Restore State commit. */
    suspend fun recordEpochFence(epoch: Long): Boolean = true
    /** Trust module performs the real QQ transport internally and completes through its fixed port. */
    suspend fun dispatchQq(ticket: HerDispatchTicket): Boolean
    /** Trust module performs the real LocalHost notification internally and completes through its fixed port. */
    suspend fun dispatchLocal(ticket: HerDispatchTicket): Boolean
}
