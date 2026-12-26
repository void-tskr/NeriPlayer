package com.dsh.unzip.ui.her

import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.receipt.HerDispatchTicket
import moe.ouom.neriplayer.receipt.HerReceiptEvidence
import moe.ouom.neriplayer.receipt.HerTicketRedeemPort
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * App test source compiles only against :her-receipt-contract and never obtains
 * production-signed Evidence through a fake port. Production verification uses
 * the Coordinator's fixed runtime key.
 */
class PrologueHerReceiptBoundaryTest {
    private val denyingPort = object : HerTicketRedeemPort {
        override suspend fun redeemDispatch(ticket: HerDispatchTicket) = null
        override suspend fun completeDispatch(
            ticket: HerDispatchTicket, outcome: moe.ouom.neriplayer.receipt.HerReceiptOutcome,
            evidence: HerReceiptEvidence?, externalMessageId: String?, error: String?,
            retryAfterMs: Long?
        ) = false
    }

    private fun runtime(): moe.ouom.neriplayer.receipt.HerTrustedReceiptRuntime {
        val bootstrap = Class.forName("moe.ouom.neriplayer.receipt.trust.TrustedReceiptRuntimeBootstrap")
        val method = bootstrap.getMethod("create", HerTicketRedeemPort::class.java)
        return method.invoke(null, denyingPort) as moe.ouom.neriplayer.receipt.HerTrustedReceiptRuntime
    }

    @Test
    fun `app obtains isolated runtime only and production verifier rejects forged evidence`() = runTest {
        val isolated = runtime()
        val forgedTicket = object : HerDispatchTicket { override val issuer: Any? = null }
        assertFalse(isolated.dispatchLocal(forgedTicket))
        assertFalse(isolated.dispatchQq(forgedTicket))
        val forged = HerReceiptEvidence(
            trustedSource = "local_notification_host",
            evidenceRef = "local-host-submitted:msg",
            observedAt = System.currentTimeMillis(),
            relatedActionIntentId = "act", relatedLocalMessageId = "msg",
            relatedTargetId = "local-host", receiptAdapterId = "local_host_adapter",
            receiptHandle = "forged-handle"
        )
        assertFalse(isolated.verify(forged, System.currentTimeMillis()))
        val mapped = HerUnknownEvidence(
            trustedSource = forged.trustedSource, evidenceRef = forged.evidenceRef,
            observedAt = forged.observedAt, relatedActionIntentId = forged.relatedActionIntentId,
            relatedLocalMessageId = forged.relatedLocalMessageId,
            relatedTargetId = forged.relatedTargetId,
            receiptAdapterId = forged.receiptAdapterId, receiptHandle = forged.receiptHandle
        )
        assertFalse(PrologueHerReceiptBridge.verifyTrusted(mapped, System.currentTimeMillis()))
        assertNull(PrologueHerStateCoordinator::class.java.declaredMethods
            .firstOrNull { it.name.contains("installReceiptVerifier") })
        assertTrue(PrologueHerReceiptBridge::class.java.declaredMethods.none {
            it.name in setOf("install", "reset", "replaceVerifier")
        })
    }
}
