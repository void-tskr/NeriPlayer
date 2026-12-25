package com.dsh.unzip.ui.her

import moe.ouom.neriplayer.receipt.HerReceiptEvidence
import moe.ouom.neriplayer.receipt.HerReceiptVerifier

/** A single Service-installed verifier; app business code cannot install or sign in production. */
internal object PrologueHerReceiptBridge {
    @Volatile private var verifier: HerReceiptVerifier? = null

    fun install(value: HerReceiptVerifier) {
        verifier = value
    }

    fun verifyTrusted(evidence: HerUnknownEvidence?, now: Long): Boolean {
        val current = verifier ?: return false
        if (evidence == null) return false
        return current.verify(toContract(evidence), now)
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
