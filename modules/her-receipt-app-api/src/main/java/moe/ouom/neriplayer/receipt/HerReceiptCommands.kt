package moe.ouom.neriplayer.receipt

import com.dsh.unzip.ui.her.HerChatMessageDeliveryStatus
import com.dsh.unzip.ui.her.HerPersona
import com.dsh.unzip.ui.her.HerSettings

/**
 * Business typed commands for the trusted State authority. They carry IDs,
 * drafts and CAS revisions only; no raw State, OutboxRecord, Evidence, Ticket,
 * Lease, attempt id, external id or success status is accepted here.
 *
 * This contract is the P2 ABI definition. Core implementation/activation is
 * staged separately; app code must not treat an unexecuted command as accepted.
 */
sealed interface HerReceiptCommand {
    val expectedRevision: Long?
}

data class HerReceiptCommandResult(
    val accepted: Boolean,
    val revision: Long? = null,
    val error: String? = null,
    val payload: String? = null
)

// ---- settings / identity / binding ----

data class UpdateHerSettings(
    val settings: HerSettings,
    override val expectedRevision: Long? = null
) : HerReceiptCommand

data class UpdateHerPersona(
    val persona: HerPersona,
    override val expectedRevision: Long? = null
) : HerReceiptCommand

data class RevokeHerBinding(
    val bindingId: String,
    val reason: String,
    override val expectedRevision: Long? = null
) : HerReceiptCommand

// ---- QQ pairing ----

data class CreateHerQqPairingSession(
    val now: Long? = null,
    override val expectedRevision: Long? = null
) : HerReceiptCommand

data class RedeemHerQqPairing(
    val rawContent: String,
    val externalAccountId: String,
    override val expectedRevision: Long? = null
) : HerReceiptCommand

data class ConfirmHerQqPendingBinding(
    val bindingId: String,
    override val expectedRevision: Long? = null
) : HerReceiptCommand

// ---- dispatch authorization requests (never success receipts) ----

data class RequestHerQqOutboxDispatch(
    val outboxId: String,
    override val expectedRevision: Long? = null
) : HerReceiptCommand

data class RequestHerLocalDispatch(
    val intentId: String,
    override val expectedRevision: Long? = null
) : HerReceiptCommand

data class RecoverHerQqDispatch(
    val now: Long? = null,
    override val expectedRevision: Long? = null
) : HerReceiptCommand

// ---- memory / diary / self ----

data class AddHerMemory(
    val content: String,
    val kind: String,
    val importance: Int,
    override val expectedRevision: Long? = null,
    val confirmed: Boolean = false
) : HerReceiptCommand

data class UpdateHerMemory(
    val id: String,
    val content: String,
    val kind: String,
    val importance: Int,
    override val expectedRevision: Long? = null,
    val confirmed: Boolean = false
) : HerReceiptCommand

data class ConfirmHerMemory(
    val id: String,
    val confirmed: Boolean = true,
    val now: Long? = null,
    override val expectedRevision: Long? = null
) : HerReceiptCommand

data class RevokeHerMemory(
    val id: String,
    val reason: String,
    val now: Long? = null,
    override val expectedRevision: Long? = null
) : HerReceiptCommand

data class EraseHerMemory(
    val memoryId: String,
    val reason: String = "user_erasure",
    val now: Long? = null,
    override val expectedRevision: Long? = null
) : HerReceiptCommand

data class UpsertHerDiary(
    val day: String,
    val content: String,
    val sourceMessageIds: List<String> = emptyList(),
    override val expectedRevision: Long? = null
) : HerReceiptCommand

data class RecordHerSelfVersion(
    val content: String,
    val note: String,
    val sourceMemoryIds: List<String> = emptyList(),
    val sourceEventIds: List<String> = emptyList(),
    val sourceDiaryId: String? = null,
    val sourceMessageIds: List<String> = emptyList(),
    override val expectedRevision: Long? = null
) : HerReceiptCommand

data class RecordHerReflection(
    val periodStart: Long,
    val periodEnd: Long,
    val content: String,
    val sourceMemoryIds: List<String> = emptyList(),
    val sourceEventIds: List<String> = emptyList(),
    override val expectedRevision: Long? = null
) : HerReceiptCommand

// ---- behavior / governance ----

data class SetHerOutreachOptOut(
    val scopeId: String,
    val optOut: Boolean,
    override val expectedRevision: Long? = null
) : HerReceiptCommand

data class SetHerBehaviorEnabled(
    val enabled: Boolean,
    override val expectedRevision: Long? = null
) : HerReceiptCommand

data class ReviewHerUnknownByOwner(
    val actionIntentId: String,
    val operation: String,
    val outcome: String,
    val reason: String,
    override val expectedRevision: Long? = null
) : HerReceiptCommand

data class RestoreHerFromBackup(
    val backupBytes: ByteArray,
    val reason: String,
    override val expectedRevision: Long? = null
) : HerReceiptCommand

data class SetHerMessageDraft(
    val messageId: String,
    val content: String,
    override val expectedRevision: Long? = null
) : HerReceiptCommand

// Explicit compile-time reminder that only benign delivery states can be names
// in drafts; result-state commands are intentionally absent.
@Suppress("unused")
private val allowedNewMessageDraftStatuses = setOf(
    HerChatMessageDeliveryStatus.NORMAL,
    HerChatMessageDeliveryStatus.PENDING_SEND
)
