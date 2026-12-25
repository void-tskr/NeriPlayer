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

/** Opaque one-time Coordinator-authorized dispatch capability. Fabricating a value cannot redeem it. */
@JvmInline
value class HerDispatchTicket(val value: String)

enum class HerReceiptOutcome { SENT, FAILED, ACCEPTED, REJECTED, UNKNOWN }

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
    val accessToken: String? = null,
    val notificationTitle: String = "",
    val notificationText: String = "",
    /** Supplied by the Coordinator ticket port at redemption time, never part of ticket storage. */
    val hostContext: Context? = null
)

/** Only the Coordinator/settlement implementation may redeem tickets and accept completed evidence. */
interface HerTicketRedeemPort {
    /** Atomically consumes ticket once and returns the bound real dispatch context, or null if invalid/used. */
    suspend fun redeemDispatch(ticket: HerDispatchTicket): HerDispatchBinding?
    /** Receives a Trust-module-produced Evidence/result; must re-validate binding and one-time attempt state. */
    suspend fun completeDispatch(
        ticket: HerDispatchTicket,
        outcome: HerReceiptOutcome,
        evidence: HerReceiptEvidence?,
        externalMessageId: String?,
        error: String?
    ): Boolean
}

interface HerReceiptVerifier {
    fun verify(evidence: HerReceiptEvidence?, now: Long): Boolean
}

interface HerTrustedReceiptRuntime : HerReceiptVerifier {
    /** Trust module performs the real QQ transport internally after redeeming the ticket. */
    suspend fun dispatchQq(ticket: HerDispatchTicket, port: HerTicketRedeemPort): Boolean
    /** Trust module performs the real LocalHost notification call internally after redeeming the ticket. */
    suspend fun dispatchLocal(ticket: HerDispatchTicket, port: HerTicketRedeemPort): Boolean
}

/** Loaded only at runtime so the app compiles against contracts, never trust internals. */
interface HerTrustedReceiptRuntimeFactory {
    fun create(notificationSink: (HerDispatchBinding) -> Boolean): HerTrustedReceiptRuntime
}
