package com.dsh.unzip.ui.her

import java.util.ServiceLoader
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import moe.ouom.neriplayer.receipt.HerDispatchBinding
import moe.ouom.neriplayer.receipt.HerDispatchTicket
import moe.ouom.neriplayer.receipt.HerQqTokenSource
import moe.ouom.neriplayer.receipt.HerReceiptEvidence
import moe.ouom.neriplayer.receipt.HerReceiptOutcome
import moe.ouom.neriplayer.receipt.HerTicketRedeemPort
import moe.ouom.neriplayer.receipt.HerTrustedReceiptRuntimeFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * App test source compiles only against :her-receipt-contract; trust is a
 * runtimeOnly dependency. Tests can create isolated runtimes through the
 * factory, but the Coordinator's fixed production verifier never accepts their keys.
 */
class PrologueHerReceiptBoundaryTest {
    private class Port(private val binding: HerDispatchBinding) : HerTicketRedeemPort {
        var evidence: HerReceiptEvidence? = null
        var calls = 0
        override suspend fun redeemDispatch(ticket: HerDispatchTicket): HerDispatchBinding? {
            if (calls++ != 0) return null
            return binding
        }
        override suspend fun completeDispatch(
            ticket: HerDispatchTicket, outcome: HerReceiptOutcome,
            evidence: HerReceiptEvidence?, externalMessageId: String?, error: String?,
            retryAfterMs: Long?
        ): Boolean { this.evidence = evidence; return evidence != null }
    }

    private fun factory(): HerTrustedReceiptRuntimeFactory =
        ServiceLoader.load(HerTrustedReceiptRuntimeFactory::class.java).single()

    @Test
    fun `isolated runtime evidence is never accepted by fixed production verifier`() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse.Builder().code(200).body("""{"id":"isolated-real-id"}""").build())
            val binding = HerDispatchBinding(
                actionIntentId = "act-contract", outboxId = "out-contract",
                localMessageId = "msg-contract", targetId = "target-contract",
                scopeId = "scope-contract", dispatchRevision = 1L,
                content = "text", targetKind = "private",
                appId = "app", appSecret = "secret",
                apiBaseUrl = server.url("/").toString().trimEnd('/'),
                tokenSource = HerQqTokenSource { "token" }
            )
            val runtime = factory().createProduction(Port(binding))
            val other = factory().createProduction(Port(binding))
            val port = Port(binding)
            val forgedTicket = object : HerDispatchTicket { override val issuer: Any? = null }
            // The isolated runtime receives a fake port in this test, so its key is
            // the only thing that could make evidence valid. It must not be the production key.
            val isolated = factory().createProduction(port)
            assertTrue(isolated.dispatchQq(forgedTicket))
            val evidence = port.evidence
            assertNotNull(evidence)
            assertEquals("isolated-real-id", evidence!!.externalMessageId)
            assertEquals("isolated-real-id", evidence!!.evidenceRef)
            assertTrue(isolated.verify(evidence, System.currentTimeMillis()))
            assertFalse("isolated runtime keys must differ", runtime.verify(evidence, System.currentTimeMillis()))
            assertFalse("fixed production verifier rejects isolated evidence", PrologueHerReceiptBridge.verifyTrusted(
                PrologueHerReceiptBridge.fromContract(evidence), System.currentTimeMillis()
            ))
            assertFalse(isolated.verify(evidence!!.copy(relatedTargetId = "other"), System.currentTimeMillis()))
        } finally {
            server.close()
        }
    }
}
