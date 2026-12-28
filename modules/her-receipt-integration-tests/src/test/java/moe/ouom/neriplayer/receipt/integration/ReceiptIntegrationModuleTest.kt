package moe.ouom.neriplayer.receipt.integration

import org.junit.Assert.assertTrue
import org.junit.Test

/** Marks the independent receipt integration test module; production app never depends on it. */
class ReceiptIntegrationModuleTest {
    @Test
    fun `integration module test classpath loads app api and trusted core`() {
        assertTrue(Class.forName("moe.ouom.neriplayer.receipt.HerReceiptOutcome").javaClass != null)
        assertTrue(Class.forName("moe.ouom.neriplayer.receipt.trust.TrustedReceiptRuntime").javaClass != null)
    }
}
