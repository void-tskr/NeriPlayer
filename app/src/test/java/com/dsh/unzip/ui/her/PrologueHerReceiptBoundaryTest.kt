package com.dsh.unzip.ui.her

import java.util.ServiceLoader
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.receipt.HerDispatchBinding
import moe.ouom.neriplayer.receipt.HerDispatchTicket
import moe.ouom.neriplayer.receipt.HerReceiptEvidence
import moe.ouom.neriplayer.receipt.HerReceiptOutcome
import moe.ouom.neriplayer.receipt.HerTicketRedeemPort
import moe.ouom.neriplayer.receipt.HerTrustedReceiptRuntimeFactory
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * App test source compiles only against :her-receipt-contract; trust is a
 * runtime-only dependency loaded through ServiceLoader. It cannot call a public
 * "handle this receipt" signing entry.
 */
class PrologueHerReceiptBoundaryTest {
    private class Port(private val binding: HerDispatchBinding) : HerTicketRedeemPort {
        var evidence: HerReceiptEvidence? = null
        var calls = 0
        override suspend fun redeemDispatch(ticket: HerDispatchTicket): HerDispatchBinding? =
            if (ticket.value == "coordinator-ticket" && calls++ == 0) binding else null
        override suspend fun completeDispatch(
            ticket: HerDispatchTicket, outcome: HerReceiptOutcome,
            evidence: HerReceiptEvidence?, externalMessageId: String?, error: String?
        ): Boolean { this.evidence = evidence; return evidence != null }
    }

    private fun factory(): HerTrustedReceiptRuntimeFactory =
        ServiceLoader.load(HerTrustedReceiptRuntimeFactory::class.java).single()

    @Test
    fun `app can only obtain runtime via contract factory and separate runtimes isolate keys`() = runTest {
        val binding = HerDispatchBinding(
            actionIntentId = "act-contract", localMessageId = "msg-contract",
            targetId = "local", scopeId = "scope-contract", dispatchRevision = 1L,
            content = "text", targetKind = "local"
        )
        val runtime = factory().create { true }
        val other = factory().create { true }
        val port = Port(binding)
        assertTrue(runtime.dispatchLocal(HerDispatchTicket("coordinator-ticket"), port))
        val evidence = port.evidence
        assertNotNull(evidence)
        assertTrue(runtime.verify(evidence, System.currentTimeMillis()))
        assertFalse("evidence must not verify under a different runtime key", other.verify(evidence, System.currentTimeMillis()))
        assertFalse(runtime.dispatchLocal(HerDispatchTicket("forged-ticket"), port))
        assertFalse(runtime.verify(evidence!!.copy(relatedTargetId = "other"), System.currentTimeMillis()))
    }
}
