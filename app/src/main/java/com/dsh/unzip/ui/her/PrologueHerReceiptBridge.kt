package com.dsh.unzip.ui.her

import moe.ouom.neriplayer.receipt.HerReceiptEvidence

/**
 * Verification-only facade over the Coordinator's fixed production runtime.
 * There is no install/reset/replace entry; initialization happens once inside
 * PrologueHerStateCoordinator with fail-closed behavior.
 */
internal object PrologueHerReceiptBridge {
    fun verifyTrusted(evidence: HerUnknownEvidence?, now: Long): Boolean {
        if (evidence == null) return false
        return PrologueHerStateCoordinator.verifyProductionReceiptEvidence(toContract(evidence), now)
    }

    fun toContract(evidence: HerUnknownEvidence) = HerReceiptEvidence(
        trustedSource = evidence.trustedSource,
        externalMessageId = evidence.externalMessageId,
        evidenceRef = evidence.evidenceRef,
        observedAt = evidence.observedAt,
        relatedActionIntentId = evidence.relatedActionIntentId,
        relatedOutboxId = evidence.relatedOutboxId,
        relatedLocalMessageId = evidence.relatedLocalMessageId,
        relatedTargetId = evidence.relatedTargetId,
        sessionRef = evidence.sessionRef,
        receiptAdapterId = evidence.receiptAdapterId,
        receiptHandle = evidence.receiptHandle
    )

    fun fromContract(evidence: HerReceiptEvidence) = HerUnknownEvidence(
        trustedSource = evidence.trustedSource,
        externalMessageId = evidence.externalMessageId,
        evidenceRef = evidence.evidenceRef,
        observedAt = evidence.observedAt,
        relatedActionIntentId = evidence.relatedActionIntentId,
        relatedOutboxId = evidence.relatedOutboxId,
        relatedLocalMessageId = evidence.relatedLocalMessageId,
        relatedTargetId = evidence.relatedTargetId,
        sessionRef = evidence.sessionRef,
        receiptAdapterId = evidence.receiptAdapterId,
        receiptHandle = evidence.receiptHandle
    )
}
