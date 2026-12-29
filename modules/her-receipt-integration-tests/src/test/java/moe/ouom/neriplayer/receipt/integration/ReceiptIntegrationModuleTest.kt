package moe.ouom.neriplayer.receipt.integration

import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Marks the independent receipt integration test module; production app never depends on it. */
@RunWith(RobolectricTestRunner::class)
class ReceiptIntegrationModuleTest {
    @Test
    fun `integration module test classpath loads app api and trusted core`() {
        assertTrue(Class.forName("moe.ouom.neriplayer.receipt.HerReceiptOutcome").javaClass != null)
        assertTrue(Class.forName("moe.ouom.neriplayer.receipt.trust.TrustedReceiptRuntime").javaClass != null)
    }

    @Test
    fun `runtime access resolves trusted-core singleton and opaque handle`() {
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        val a = moe.ouom.neriplayer.receipt.HerReceiptRuntimeAccess.get(context)
        val b = moe.ouom.neriplayer.receipt.HerReceiptRuntimeAccess.get(context)
        org.junit.Assert.assertSame(a, b)
        val handle = a.acquireAccess(
            moe.ouom.neriplayer.receipt.HerAccessRequest(
                moe.ouom.neriplayer.receipt.HerAccessRole.BUSINESS,
                "scope-integration",
                setOf("state.read")
            )
        )
        org.junit.Assert.assertNotNull(handle)
        org.junit.Assert.assertTrue(b.isAccessValid(handle!!))
        b.invalidateAllAccess()
        org.junit.Assert.assertFalse(a.isAccessValid(handle))
    }

    @Test
    fun `concurrent runtime access creation preserves a single facade and registry`() {
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        val first = moe.ouom.neriplayer.receipt.HerReceiptRuntimeAccess.get(context)
        val pool = java.util.concurrent.Executors.newFixedThreadPool(8)
        try {
            val tasks = (1..32).map {
                java.util.concurrent.FutureTask<moe.ouom.neriplayer.receipt.HerReceiptRuntimeApi> {
                    moe.ouom.neriplayer.receipt.HerReceiptRuntimeAccess.get(context)
                }.also { pool.execute(it) }
            }
            for (task in tasks) {
                org.junit.Assert.assertSame(first, task.get())
            }
        } finally {
            pool.shutdownNow()
        }
        val handle = first.acquireAccess(
            moe.ouom.neriplayer.receipt.HerAccessRequest(
                moe.ouom.neriplayer.receipt.HerAccessRole.OWNER,
                "scope-integration-concurrent",
                setOf("state.read")
            )
        )
        org.junit.Assert.assertNotNull(handle)
        org.junit.Assert.assertTrue(first.isAccessValid(handle!!))
        first.invalidateAllAccess()
    }

    @Test
    fun `fake service loader provider on test classpath is ignored by fixed bootstrap`() {
        val loaded = java.util.ServiceLoader.load(moe.ouom.neriplayer.receipt.HerReceiptRuntimeApi::class.java).toList()
        org.junit.Assert.assertTrue(loaded.any { it is FakeReceiptRuntimeProvider })
        val runtime = moe.ouom.neriplayer.receipt.HerReceiptRuntimeAccess.get(
            org.robolectric.RuntimeEnvironment.getApplication()
        )
        org.junit.Assert.assertFalse(runtime is FakeReceiptRuntimeProvider)
        org.junit.Assert.assertTrue(runtime.javaClass.name.contains("TrustedReceiptCoreRuntimeApi"))
    }

}
