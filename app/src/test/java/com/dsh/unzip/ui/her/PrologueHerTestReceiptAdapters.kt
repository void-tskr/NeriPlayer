package com.dsh.unzip.ui.her

import java.util.ServiceLoader
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.receipt.HerDispatchBinding
import moe.ouom.neriplayer.receipt.HerDispatchTicket
import moe.ouom.neriplayer.receipt.HerReceiptEvidence
import moe.ouom.neriplayer.receipt.HerReceiptOutcome
import moe.ouom.neriplayer.receipt.HerTicketRedeemPort
import moe.ouom.neriplayer.receipt.HerTrustedReceiptRuntime
import moe.ouom.neriplayer.receipt.HerTrustedReceiptRuntimeFactory

/**
 * Test-only transport doubles. Evidence is only created by the production Trust
 * module's ticket dispatch API; this file contains no signing key or sign function.
 * Production Service uses ServiceLoader with the real runtime; tests install this
 * runtime as verifier and use a capturing ticket port to observe generated evidence.
 */
internal object PrologueHerTestReceiptAdapters {
    private val runtime: HerTrustedReceiptRuntime by lazy {
        ServiceLoader.load(HerTrustedReceiptRuntimeFactory::class.java).first().create { true }
    }
    private val revokedAdapters = mutableSetOf<String>()

    private class CapturePort(private val binding: HerDispatchBinding) : HerTicketRedeemPort {
        var evidence: HerReceiptEvidence? = null
        private var redeemed = false
        override suspend fun redeemDispatch(ticket: HerDispatchTicket): HerDispatchBinding? {
            if (redeemed) return null
            redeemed = true
            return binding
        }
        override suspend fun completeDispatch(
            ticket: HerDispatchTicket, outcome: HerReceiptOutcome,
            evidence: HerReceiptEvidence?, externalMessageId: String?, error: String?
        ): Boolean {
            this.evidence = evidence
            return evidence != null
        }
    }

    private fun ensureVerifier() {
        PrologueHerReceiptBridge.install(object : moe.ouom.neriplayer.receipt.HerReceiptVerifier {
            override fun verify(evidence: HerReceiptEvidence?, now: Long): Boolean {
                if (evidence == null) return false
                val id = evidence.receiptAdapterId ?: return false
                if (id in revokedAdapters) return false
                return runtime.verify(evidence, now)
            }
        })
    }

    fun revoke(adapterId: String) { revokedAdapters += adapterId }
    fun restore(adapterId: String) { revokedAdapters -= adapterId }
    fun reset() { revokedAdapters.clear() }

    fun issue(
        binding: HerDispatchBinding,
        evidenceRef: String,
        observedAt: Long,
        now: Long
    ): HerReceiptEvidence? {
        ensureVerifier()
        if (evidenceRef.isBlank()) return null
        if (observedAt <= 0L || now - observedAt > 30L * 24L * 60L * 60L * 1000L ||
            observedAt > now + 5L * 60L * 1000L
        ) return null
        val port = CapturePort(binding)
        runBlocking {
            runtime.dispatchLocal(HerDispatchTicket("test-" + System.nanoTime()), port)
        }
        return port.evidence
    }
}

internal data class HerLocalHostReceipt(
    val actionIntentId: String,
    val localMessageId: String,
    val targetId: String,
    val evidenceRef: String,
    val externalMessageId: String? = null,
    val observedAt: Long,
    val sessionRef: String = "local-host",
    val outcome: String = HER_UNKNOWN_REVIEW_OUTCOME_ACCEPTED
)

internal object PrologueHerLocalHostReceiptAdapter {
    suspend fun handleReceipt(
        coordinator: PrologueHerStateCoordinator,
        access: HerAccessContext,
        receipt: HerLocalHostReceipt,
        now: Long
    ): HerStateCommitResult {
        val binding = HerDispatchBinding(
            actionIntentId = receipt.actionIntentId,
            localMessageId = receipt.localMessageId,
            targetId = receipt.targetId,
            scopeId = "",
            dispatchRevision = 0L,
            content = "",
            targetKind = "local"
        )
        val evidence = PrologueHerTestReceiptAdapters.issue(binding, receipt.evidenceRef, receipt.observedAt, now)
            ?: return HerStateCommitResult.PermissionDenied("test_local_evidence_issue_denied")
        return coordinator.completeUnknownReview(
            access, receipt.actionIntentId, receipt.outcome,
            PrologueHerReceiptBridge.fromContract(evidence), now
        )
    }
}

internal data class HerQqGatewayReceipt(
    val outboxId: String,
    val actionIntentId: String?,
    val localMessageId: String?,
    val targetId: String,
    val gatewayReceiptId: String,
    val externalMessageId: String?,
    val outcome: String,
    val observedAt: Long,
    val sessionRef: String,
    val requestRef: String = "",
    val error: String? = null
)

internal object PrologueHerQqReceiptAdapter {
    suspend fun handleSendResult(
        coordinator: PrologueHerStateCoordinator,
        access: HerAccessContext,
        record: HerQqOutboxRecord,
        result: QqSendResult,
        now: Long
    ): HerStateCommitResult = handleReceipt(
        coordinator, access,
        HerQqGatewayReceipt(
            outboxId = record.id, actionIntentId = record.sourceActionIntentId,
            localMessageId = record.localMessageId, targetId = record.targetId,
            gatewayReceiptId = result.messageId ?: "test-receipt-${record.id}-${result.outcome}",
            externalMessageId = result.messageId, outcome = when (result.outcome) {
                QqSendOutcome.SENT -> HER_QQ_OUTBOX_STATUS_SENT
                QqSendOutcome.RETRYABLE -> HER_QQ_OUTBOX_STATUS_RETRYABLE
                QqSendOutcome.PERMANENT -> HER_QQ_OUTBOX_STATUS_FAILED
                QqSendOutcome.UNKNOWN -> HER_QQ_OUTBOX_STATUS_UNKNOWN
            }, observedAt = now, sessionRef = "test-session", error = result.detail
        ), now
    )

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
        if (receipt.targetId != record.targetId) return HerStateCommitResult.PermissionDenied("qq_receipt_target_mismatch")
        if (receipt.localMessageId != record.localMessageId) return HerStateCommitResult.PermissionDenied("qq_receipt_local_message_mismatch")
        if (receipt.gatewayReceiptId.isBlank()) return HerStateCommitResult.PermissionDenied("qq_receipt_ref_missing")
        val expectedAction = record.sourceActionIntentId
        if (expectedAction != null && receipt.actionIntentId != expectedAction) {
            return HerStateCommitResult.PermissionDenied("qq_receipt_action_mismatch")
        }
        if (expectedAction != null) {
            val action = state.behavior.intents[expectedAction]
            if (action == null) {
                return coordinator.completeUnknownReview(
                    access, expectedAction,
                    if (receipt.outcome == HER_QQ_OUTBOX_STATUS_SENT) HER_UNKNOWN_REVIEW_OUTCOME_ACCEPTED else HER_UNKNOWN_REVIEW_OUTCOME_FAILED,
                    null, now
                )
            }
            if (record.status == HER_QQ_OUTBOX_STATUS_UNKNOWN) {
                if (receipt.outcome !in setOf(HER_QQ_OUTBOX_STATUS_SENT, HER_QQ_OUTBOX_STATUS_FAILED)) {
                    return HerStateCommitResult.PermissionDenied("qq_late_receipt_status_unsupported")
                }
                val binding = HerDispatchBinding(
                    actionIntentId = expectedAction, outboxId = record.id,
                    localMessageId = record.localMessageId, targetId = record.targetId,
                    scopeId = action.scopeId, dispatchRevision = action.revision,
                    content = "", targetKind = "private"
                )
                val evidence = PrologueHerTestReceiptAdapters.issue(binding, receipt.gatewayReceiptId, receipt.observedAt, now)
                    ?: return HerStateCommitResult.PermissionDenied("qq_receipt_issue_denied")
                return coordinator.completeUnknownReview(
                    access, expectedAction,
                    if (receipt.outcome == HER_QQ_OUTBOX_STATUS_SENT) HER_UNKNOWN_REVIEW_OUTCOME_ACCEPTED else HER_UNKNOWN_REVIEW_OUTCOME_FAILED,
                    PrologueHerReceiptBridge.fromContract(evidence), now
                )
            }
            if (record.status != HER_QQ_OUTBOX_STATUS_SENDING) {
                return HerStateCommitResult.PermissionDenied("qq_receipt_outbox_terminal")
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
        return coordinator.completeQqOutbox(access, record.id, targetStatus, receipt.externalMessageId, receipt.error)
    }
}

internal fun revokeTrustedReceiptAdapter(adapterId: String) {
    PrologueHerTestReceiptAdapters.revoke(adapterId)
}
internal fun restoreTrustedReceiptAdapter(adapterId: String) {
    PrologueHerTestReceiptAdapters.restore(adapterId)
}
internal fun resetTrustedReceiptRevocationsForTest() {
    PrologueHerTestReceiptAdapters.reset()
}
internal fun verifyTrustedReceiptEvidence(evidence: HerUnknownEvidence?, now: Long): Boolean =
    PrologueHerReceiptBridge.verifyTrusted(evidence, now)
