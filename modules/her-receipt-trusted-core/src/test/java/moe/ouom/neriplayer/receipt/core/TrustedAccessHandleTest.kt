package moe.ouom.neriplayer.receipt.core

import moe.ouom.neriplayer.receipt.HerAccessHandle
import moe.ouom.neriplayer.receipt.HerAccessRequest
import moe.ouom.neriplayer.receipt.HerAccessRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class TrustedAccessHandleTest {
    private class FakeHandle : HerAccessHandle

    @Test
    fun `handle is opaque issued core bound and forge rejected`() {
        val registry = TrustedAccessRegistry(clock = { 1_000L })
        val business = registry.acquire(HerAccessRequest(HerAccessRole.BUSINESS, "scope-1", setOf("state.read")))
        assertNotNull(business)
        val businessHandle = business!!
        assertTrue(registry.isValid(businessHandle))
        assertFalse(registry.isValid(FakeHandle()))
        assertNull(registry.acquire(HerAccessRequest(HerAccessRole.BUSINESS, "scope-1", setOf("access.owner"))))
        assertNull(registry.acquire(HerAccessRequest(HerAccessRole.OWNER, "")))
        val owner = registry.acquire(HerAccessRequest(HerAccessRole.OWNER, "scope-1", setOf("restore.request")))
        assertNotNull(owner)
        assertTrue(registry.isValid(owner!!))
        assertFalse(businessHandle.toString().contains("scope"))
        assertEquals("HerAccessHandle(opaque)", businessHandle.toString())
    }

    @Test
    fun `expiry and invalidation make handles unusable`() {
        var now = 1_000L
        val registry = TrustedAccessRegistry(clock = { now }, ttlMs = 100L)
        val handle = registry.acquire(HerAccessRequest(HerAccessRole.BUSINESS, "scope-1"))
        assertTrue(registry.isValid(handle))
        now = 1_101L
        assertFalse(registry.isValid(handle))
        val fresh = registry.acquire(HerAccessRequest(HerAccessRole.BUSINESS, "scope-1"))
        val epochBefore = registry.currentEpoch()
        registry.invalidateAll()
        assertEquals(epochBefore + 1L, registry.currentEpoch())
        assertFalse(registry.isValid(fresh))
        assertFalse(registry.isValid(handle))
        val after = registry.acquire(HerAccessRequest(HerAccessRole.BUSINESS, "scope-1"))
        assertTrue(registry.isValid(after))
    }

    @Test
    fun `bootstrap create returns one facade and same handle registry`() {
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        val a = TrustedReceiptCoreBootstrap.create(context)
        val b = TrustedReceiptCoreBootstrap.create(context)
        assertTrue(a === b)
        val handle = a.acquireAccess(HerAccessRequest(HerAccessRole.OWNER, "scope-bootstrap", setOf("state.read")))
        assertNotNull(handle)
        val valid = handle!!
        assertTrue(b.isAccessValid(valid))
        b.invalidateAllAccess()
        assertFalse(a.isAccessValid(valid))
    }
}
