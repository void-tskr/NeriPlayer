package moe.ouom.neriplayer.receipt.core

import org.junit.Assert.assertFalse
import org.junit.Test
import java.io.File

class HerServiceLoaderAbsenceTest {
    @Test
    fun `production receipt modules declare no service loader provider`() {
        val roots = listOf(
            File("src/main/resources/META-INF/services"),
            File("../her-receipt-app-api/src/main/resources/META-INF/services"),
            File("../her-receipt-legacy-api/src/main/resources/META-INF/services")
        )
        for (root in roots) {
            if (!root.exists()) continue
            root.listFiles().orEmpty().forEach { file ->
                val text = runCatching { file.readText() }.getOrDefault("")
                assertFalse("unexpected receipt provider service ${file.name}", text.contains("receipt"))
            }
        }
        val serviceLoader = java.util.ServiceLoader.load(moe.ouom.neriplayer.receipt.HerReceiptRuntimeApi::class.java)
        assertFalse("receipt runtime must not be injected via ServiceLoader", serviceLoader.iterator().hasNext())
    }
}
