package moe.ouom.neriplayer.receipt.trust

import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.receipt.HerDispatchBinding
import moe.ouom.neriplayer.receipt.HerDispatchTicket
import moe.ouom.neriplayer.receipt.HerReceiptEvidence
import moe.ouom.neriplayer.receipt.HerReceiptOutcome
import moe.ouom.neriplayer.receipt.HerTicketRedeemPort
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class TrustedReceiptRuntimeTest {
    private class Port(private val binding: HerDispatchBinding) : HerTicketRedeemPort {
        val redemptions = AtomicInteger(0)
        var completed: HerReceiptEvidence? = null
        var outcome: HerReceiptOutcome? = null
        override suspend fun redeemDispatch(ticket: HerDispatchTicket): HerDispatchBinding? {
            if (ticket.value != "valid-ticket" || redemptions.get() != 0) return null
            redemptions.incrementAndGet()
            return binding
        }
        override suspend fun completeDispatch(
            ticket: HerDispatchTicket, outcome: HerReceiptOutcome,
            evidence: HerReceiptEvidence?, externalMessageId: String?, error: String?
        ): Boolean { this.outcome = outcome; completed = evidence; return true }
    }

    @Test
    fun `local host ticket signs bound evidence once and forged ticket is rejected`() = runTest {
        val binding = HerDispatchBinding(
            actionIntentId = "act-1", localMessageId = "msg-1", targetId = "local-host",
            scopeId = "scope-1", dispatchRevision = 3L, content = "text", targetKind = "local"
        )
        val runtime = TrustedReceiptRuntime(notificationSink = { true })
        val port = Port(binding)
        assertTrue(runtime.dispatchLocal(HerDispatchTicket("valid-ticket"), port))
        val evidence = port.completed
        assertNotNull(evidence)
        assertEquals(HerReceiptOutcome.ACCEPTED, port.outcome)
        assertTrue(runtime.verify(evidence, System.currentTimeMillis()))
        assertFalse(runtime.verify(evidence!!.copy(relatedTargetId = "other"), System.currentTimeMillis()))
        assertFalse(runtime.dispatchLocal(HerDispatchTicket("forged"), port))
        assertFalse(runtime.dispatchLocal(HerDispatchTicket("valid-ticket"), port))
        assertEquals(1, port.redemptions.get())
    }
}
