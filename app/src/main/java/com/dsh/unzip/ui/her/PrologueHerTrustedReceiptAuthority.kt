package com.dsh.unzip.ui.her

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Private per-process issuer. It is declared `private` to this file, so only the
 * production adapter objects below can sign Evidence. Coordinator/business code
 * can only submit an already signed [HerUnknownEvidence] and call the verification
 * facade; the signing key and sign() are unreachable from outside this file.
 *
 * This remains an in-process architectural boundary, not hardware attestation:
 * reflection/JVM instrumentation or malicious code in the same process is out of
 * scope and can bypass Kotlin visibility. It is not Android Keystore or remote proof.
 */
private object PrologueHerTrustedReceiptAuthority {
    private const val QQ_ADAPTER = "qq_gateway_adapter"
    private const val LOCAL_ADAPTER = "local_host_adapter"
    private const val MAX_FUTURE_SKEW_MS = 5L * 60L * 1000L
    private const val MAX_AGE_MS = 30L * 24L * 60L * 60L * 1000L
    private val key = ByteArray(32).also { SecureRandom().nextBytes(it) }
    private val adapters = mutableSetOf(QQ_ADAPTER, LOCAL_ADAPTER)
    private val revoked = mutableSetOf<String>()
    private val allowedSources = mapOf(
        QQ_ADAPTER to setOf("qq_platform", "qq_platform_receipt"),
        LOCAL_ADAPTER to setOf("local_notification_host", "controlled_adapter")
    )

    private fun isAdapterActive(adapterId: String): Boolean =
        adapterId in adapters && adapterId !in revoked

    internal fun revokeAdapter(adapterId: String) { revoked += adapterId }
    internal fun restoreAdapter(adapterId: String) { revoked -= adapterId }
    internal fun resetRevocationsForTest() { revoked.clear() }

    internal fun issueQqReceipt(
        externalMessageId: String?,
        evidenceRef: String,
        observedAt: Long,
        actionIntentId: String,
        outboxId: String,
        localMessageId: String?,
        targetId: String,
        sessionRef: String,
        now: Long
    ): HerUnknownEvidence? = issue(
        adapterId = QQ_ADAPTER,
        trustedSource = "qq_platform_receipt",
        externalMessageId = externalMessageId,
        evidenceRef = evidenceRef,
        observedAt = observedAt,
        actionIntentId = actionIntentId,
        outboxId = outboxId,
        localMessageId = localMessageId,
        targetId = targetId,
        sessionRef = sessionRef,
        now = now
    )

    internal fun issueLocalHostReceipt(
        externalMessageId: String?,
        evidenceRef: String,
        observedAt: Long,
        actionIntentId: String,
        localMessageId: String,
        targetId: String,
        sessionRef: String,
        now: Long
    ): HerUnknownEvidence? = issue(
        adapterId = LOCAL_ADAPTER,
        trustedSource = "local_notification_host",
        externalMessageId = externalMessageId,
        evidenceRef = evidenceRef,
        observedAt = observedAt,
        actionIntentId = actionIntentId,
        outboxId = null,
        localMessageId = localMessageId,
        targetId = targetId,
        sessionRef = sessionRef,
        now = now
    )

    private fun issue(
        adapterId: String,
        trustedSource: String,
        externalMessageId: String?,
        evidenceRef: String,
        observedAt: Long,
        actionIntentId: String,
        outboxId: String?,
        localMessageId: String?,
        targetId: String,
        sessionRef: String,
        now: Long
    ): HerUnknownEvidence? {
        if (!isAdapterActive(adapterId)) return null
        if (trustedSource !in allowedSources[adapterId].orEmpty()) return null
        if (evidenceRef.isBlank() || actionIntentId.isBlank() || targetId.isBlank()) return null
        if (!validTime(observedAt, now)) return null
        val unsigned = HerUnknownEvidence(
            trustedSource = trustedSource,
            externalMessageId = externalMessageId,
            evidenceRef = evidenceRef,
            observedAt = observedAt,
            relatedActionIntentId = actionIntentId,
            relatedOutboxId = outboxId,
            relatedLocalMessageId = localMessageId,
            relatedTargetId = targetId,
            sessionRef = sessionRef,
            receiptAdapterId = adapterId,
            receiptHandle = null
        )
        return unsigned.copy(receiptHandle = sign(unsigned))
    }

    internal fun verify(evidence: HerUnknownEvidence?, now: Long): Boolean {
        if (evidence == null) return false
        val adapterId = evidence.receiptAdapterId ?: return false
        if (!isAdapterActive(adapterId)) return false
        if (evidence.trustedSource !in allowedSources[adapterId].orEmpty()) return false
        if (evidence.evidenceRef.isBlank() || evidence.relatedActionIntentId.isNullOrBlank()) return false
        if (evidence.relatedTargetId.isNullOrBlank()) return false
        if (!validTime(evidence.observedAt, now)) return false
        val handle = evidence.receiptHandle ?: return false
        if (handle.isBlank()) return false
        val expected = sign(evidence)
        return MessageDigest.isEqual(
            handle.toByteArray(Charsets.UTF_8),
            expected.toByteArray(Charsets.UTF_8)
        )
    }

    private fun validTime(observedAt: Long, now: Long): Boolean =
        observedAt > 0L && observedAt <= now + MAX_FUTURE_SKEW_MS && now - observedAt <= MAX_AGE_MS

    private fun sign(evidence: HerUnknownEvidence): String {
        val canonical = listOf(
            evidence.trustedSource,
            evidence.externalMessageId.orEmpty(),
            evidence.evidenceRef,
            evidence.observedAt.toString(),
            evidence.relatedActionIntentId.orEmpty(),
            evidence.relatedOutboxId.orEmpty(),
            evidence.relatedLocalMessageId.orEmpty(),
            evidence.relatedTargetId.orEmpty(),
            evidence.sessionRef.orEmpty(),
            evidence.receiptAdapterId.orEmpty()
        ).joinToString("\u001f")
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return Base64.getUrlEncoder().withoutPadding()
            .encodeToString(mac.doFinal(canonical.toByteArray(Charsets.UTF_8)))
    }
}

/** Verification-only facade available to Coordinator/engine; no signing capability. */
internal fun verifyTrustedReceiptEvidence(evidence: HerUnknownEvidence?, now: Long): Boolean =
    PrologueHerTrustedReceiptAuthority.verify(evidence, now)

/** Administrative revoke/restore; cannot mint Evidence. */
internal fun revokeTrustedReceiptAdapter(adapterId: String) =
    PrologueHerTrustedReceiptAuthority.revokeAdapter(adapterId)
internal fun restoreTrustedReceiptAdapter(adapterId: String) =
    PrologueHerTrustedReceiptAuthority.restoreAdapter(adapterId)
internal fun resetTrustedReceiptRevocationsForTest() =
    PrologueHerTrustedReceiptAuthority.resetRevocationsForTest()

/** Receipt emitted by the production QQ Gateway adapter (never by business callers). */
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
    /** Shared by PrologueHerService.deliverQqOutbox so tests exercise the real result path. */
    suspend fun handleSendResult(
        coordinator: PrologueHerStateCoordinator,
        access: HerAccessContext,
        record: HerQqOutboxRecord,
        result: QqSendResult,
        now: Long
    ): HerStateCommitResult {
        val status = when (result.outcome) {
            QqSendOutcome.SENT -> HER_QQ_OUTBOX_STATUS_SENT
            QqSendOutcome.RETRYABLE -> HER_QQ_OUTBOX_STATUS_RETRYABLE
            QqSendOutcome.PERMANENT -> HER_QQ_OUTBOX_STATUS_FAILED
            QqSendOutcome.UNKNOWN -> HER_QQ_OUTBOX_STATUS_UNKNOWN
        }
        return handleReceipt(
            coordinator = coordinator,
            access = access,
            receipt = HerQqGatewayReceipt(
                outboxId = record.id,
                actionIntentId = record.sourceActionIntentId,
                localMessageId = record.localMessageId,
                targetId = record.targetId,
                gatewayReceiptId = result.messageId
                    ?: "qq-result:${record.id}:${result.outcome.name}:${result.code ?: 0}:$now",
                externalMessageId = result.messageId,
                outcome = status,
                observedAt = now,
                sessionRef = "qq-gateway:${record.targetId}",
                requestRef = "outbox:${record.id}:attempt:${record.attempts}",
                error = result.detail
            ),
            now = now
        )
    }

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

/** Receipt emitted by the trusted local notification host adapter. */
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
        val state = (coordinator.snapshot() as? HerStateReadResult.Success)?.state
            ?: return HerStateCommitResult.PermissionDenied("local_receipt_state_unavailable")
        val action = state.behavior.intents[receipt.actionIntentId]
        if (action == null) {
            return coordinator.completeUnknownReview(
                access, receipt.actionIntentId, receipt.outcome, null, now
            )
        }
        val evidence = PrologueHerTrustedReceiptAuthority.issueLocalHostReceipt(
            externalMessageId = receipt.externalMessageId,
            evidenceRef = receipt.evidenceRef,
            observedAt = receipt.observedAt,
            actionIntentId = receipt.actionIntentId,
            localMessageId = receipt.localMessageId,
            targetId = receipt.targetId,
            sessionRef = receipt.sessionRef,
            now = now
        ) ?: return HerStateCommitResult.PermissionDenied("local_receipt_issue_denied")
        return coordinator.completeUnknownReview(
            access, receipt.actionIntentId, receipt.outcome, evidence, now
        )
    }
}
