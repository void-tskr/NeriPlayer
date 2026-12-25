package com.dsh.unzip.ui.her

/** Receipt emitted by the production QQ Gateway adapter (never by business callers). */
internal data class HerQqGatewayReceipt(
    val outboxId: String,
    val actionIntentId: String?,
    val localMessageId: String?,
    val targetId: String,
    val gatewayReceiptId: String,
    val externalMessageId: String?,
    /** SENT / FAILED for late UNKNOWN receipts; normal SENDING may also be RETRYABLE/UNKNOWN. */
    val outcome: String,
    val observedAt: Long,
    val sessionRef: String,
    val requestRef: String = "",
    val error: String? = null
)

/**
 * Real QQ Gateway Adapter entry point used by PrologueHerService. Normal SENDING
 * results and late UNKNOWN receipts share this adapter, which validates the original
 * outbox/action/message/target binding before touching Coordinator state. Late
 * receipts are signed internally by the trusted receipt authority; callers only
 * provide the gateway receipt, never a trustedSource flag.
 */
internal object PrologueHerQqReceiptAdapter {
    suspend fun handleReceipt(
        coordinator: PrologueHerStateCoordinator,
        access: HerAccessContext,
        receipt: HerQqGatewayReceipt,
        now: Long
    ): HerStateCommitResult {
        val state = (coordinator.snapshot() as? HerStateReadResult.Success)?.state
            ?: return HerStateCommitResult.PermissionDenied("qq_receipt_state_unavailable")
        val record = state.qqOutbox.firstOrNull { it.id == receipt.outboxId }
            ?: return HerStateCommitResult.PermissionDenied("qq_receipt_outbox_missing")
        if (receipt.targetId != record.targetId) {
            return HerStateCommitResult.PermissionDenied("qq_receipt_target_mismatch")
        }
        if (receipt.localMessageId != record.localMessageId) {
            return HerStateCommitResult.PermissionDenied("qq_receipt_local_message_mismatch")
        }
        if (receipt.gatewayReceiptId.isBlank()) {
            return HerStateCommitResult.PermissionDenied("qq_receipt_ref_missing")
        }
        val expectedAction = record.sourceActionIntentId
        if (expectedAction != null && receipt.actionIntentId != expectedAction) {
            return HerStateCommitResult.PermissionDenied("qq_receipt_action_mismatch")
        }
        if (expectedAction != null) {
            val action = state.behavior.intents[expectedAction]
            if (action == null) {
                // Archived Action: route through Coordinator for explicit rejection audit.
                return coordinator.completeUnknownReview(
                    access = access,
                    intentId = expectedAction,
                    outcome = when (receipt.outcome) {
                        HER_QQ_OUTBOX_STATUS_SENT -> HER_UNKNOWN_REVIEW_OUTCOME_ACCEPTED
                        else -> HER_UNKNOWN_REVIEW_OUTCOME_FAILED
                    },
                    evidence = null,
                    now = now
                )
            }
            if (record.status == HER_QQ_OUTBOX_STATUS_UNKNOWN) {
                if (receipt.outcome !in setOf(HER_QQ_OUTBOX_STATUS_SENT, HER_QQ_OUTBOX_STATUS_FAILED)) {
                    return HerStateCommitResult.PermissionDenied("qq_late_receipt_status_unsupported")
                }
                val evidence = PrologueHerTrustedReceiptAuthority.issueQqReceipt(
                    externalMessageId = receipt.externalMessageId,
                    evidenceRef = receipt.gatewayReceiptId,
                    observedAt = receipt.observedAt,
                    actionIntentId = expectedAction,
                    outboxId = record.id,
                    localMessageId = record.localMessageId,
                    targetId = record.targetId,
                    sessionRef = receipt.sessionRef.ifBlank { "session:${record.id}" },
                    now = now
                ) ?: return HerStateCommitResult.PermissionDenied("qq_receipt_issue_denied")
                return coordinator.completeUnknownReview(
                    access = access,
                    intentId = expectedAction,
                    outcome = if (receipt.outcome == HER_QQ_OUTBOX_STATUS_SENT) {
                        HER_UNKNOWN_REVIEW_OUTCOME_ACCEPTED
                    } else {
                        HER_UNKNOWN_REVIEW_OUTCOME_FAILED
                    },
                    evidence = evidence,
                    now = now
                )
            }
            if (record.status != HER_QQ_OUTBOX_STATUS_SENDING) {
                return HerStateCommitResult.PermissionDenied("qq_receipt_outbox_terminal")
            }
            if (action.delivery.outboxId != record.id ||
                (record.localMessageId != null && action.delivery.localMessageId != record.localMessageId)
            ) {
                return HerStateCommitResult.PermissionDenied("qq_receipt_action_binding_mismatch")
            }
        } else if (record.status != HER_QQ_OUTBOX_STATUS_SENDING) {
            return HerStateCommitResult.PermissionDenied("qq_receipt_legacy_late_unsupported")
        }
        val targetStatus = when (receipt.outcome) {
            HER_QQ_OUTBOX_STATUS_SENT -> HER_QQ_OUTBOX_STATUS_SENT
            HER_QQ_OUTBOX_STATUS_FAILED -> HER_QQ_OUTBOX_STATUS_FAILED
            HER_QQ_OUTBOX_STATUS_RETRYABLE -> HER_QQ_OUTBOX_STATUS_RETRYABLE
            HER_QQ_OUTBOX_STATUS_UNKNOWN -> HER_QQ_OUTBOX_STATUS_UNKNOWN
            else -> return HerStateCommitResult.PermissionDenied("qq_receipt_status_invalid")
        }
        return coordinator.completeQqOutbox(
            access = access,
            id = record.id,
            status = targetStatus,
            externalMessageId = receipt.externalMessageId,
            error = receipt.error
        )
    }
}
