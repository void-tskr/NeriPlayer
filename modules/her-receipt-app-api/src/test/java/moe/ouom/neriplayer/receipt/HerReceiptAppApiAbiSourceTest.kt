package moe.ouom.neriplayer.receipt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class HerReceiptAppApiAbiSourceTest {
    private val sourceRoot = File("src/main/java")

    private fun allSource(): String {
        val root = if (File("src/main/java").exists()) File("src/main/java") else File("modules/her-receipt-app-api/src/main/java")
        return root.walkTopDown().filter { it.isFile && it.extension == "kt" }.joinToString("\n") { it.readText() }
    }

    @Test
    fun `app-api source contains no raw receipt credentials or signing authority types`() {
        val source = allSource()
        val forbidden = listOf(
            "HerReceiptEvidence",
            "HerReceiptOutcome",
            "HerDispatchBinding",
            "HerTicketRedeemPort",
            "HerQqTokenSource",
            "appSecret",
            "access_token",
            "tokenSource"
        )
        for (name in forbidden) {
            val regex = Regex("\\b" + Regex.escape(name) + "\\b")
            assertTrue("app-api must not declare/use $name", regex.find(source) == null)
        }
    }

    @Test
    fun `access handle remains opaque and runtime API exposes only safe commands and read-only snapshot`() {
        val source = allSource()
        assertTrue(source.contains("interface HerAccessHandle"))
        assertEquals(0, HerAccessHandle::class.java.declaredMethods.size)
        val runtimeSource = File("src/main/java/moe/ouom/neriplayer/receipt/HerReceiptRuntimeAccess.kt").readText()
        assertTrue(runtimeSource.contains("suspend fun execute"))
        assertTrue(runtimeSource.contains("suspend fun snapshot"))
        assertFalse(runtimeSource.contains("HerReceiptEvidence"))
        assertFalse(runtimeSource.contains("HerDispatchBinding"))
        assertFalse(runtimeSource.contains("HerQqTokenSource"))
    }
}
