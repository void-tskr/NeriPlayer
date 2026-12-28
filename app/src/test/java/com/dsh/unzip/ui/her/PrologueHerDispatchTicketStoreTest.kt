package com.dsh.unzip.ui.her

import moe.ouom.neriplayer.receipt.HerDispatchBinding
import moe.ouom.neriplayer.receipt.HerDispatchTicket
import moe.ouom.neriplayer.receipt.HerDispatchTicketStore
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Test

class PrologueHerDispatchTicketStoreTest {
    private fun b(id: String = "act-1", out: String? = "out-1") = HerDispatchBinding(
        actionIntentId = id, outboxId = out, localMessageId = "msg-$id", targetId = "target",
        scopeId = "scope", dispatchRevision = 1L, content = "content", targetKind = "private"
    )

    @Test fun `redeems once and completes once`() {
        val store = HerDispatchTicketStore(); val owner = Any()
        val t = store.issue(b(), "payload", owner)
        assertSame(owner, t.issuer)
        val n = AtomicInteger()
        val r = store.redeem(t) { _, p -> assertEquals("payload", p); n.incrementAndGet() > 0 }
        assertNotNull(r); assertEquals("act-1", r!!.binding.actionIntentId)
        assertNull(store.redeem(t) { _, _ -> true }); assertEquals(1, n.get())
        assertNotNull(store.takeConsumed(t)); assertNull(store.takeConsumed(t)); assertNull(store.redeem(t) { _, _ -> true })
    }

    @Test fun `failed validation revokes and forged implementations reject`() {
        val store = HerDispatchTicketStore(); val t = store.issue(b())
        val forged = object : HerDispatchTicket { override val issuer: Any? = t.issuer }
        assertNull(store.redeem(null) { _, _ -> true }); assertNull(store.redeem(forged) { _, _ -> true })
        assertNull(store.takeConsumed(forged)); assertNull(store.redeem(t) { _, _ -> false }); assertNull(store.redeem(t) { _, _ -> true })
        assertEquals(0, store.pendingCountForTest())
    }

    @Test fun `expiry rejects and cleans pending and consumed`() {
        var now = 1000L; val store = HerDispatchTicketStore(clock = { now }, ttlMs = 100L)
        val pending = store.issue(b("act-p")); val consumed = store.issue(b("act-c"))
        assertNotNull(store.redeem(consumed) { _, _ -> true }); assertEquals(1, store.consumedCountForTest())
        now = 1101L
        assertNull(store.redeem(pending) { _, _ -> true }); assertNull(store.takeConsumed(consumed))
        assertEquals(0, store.pendingCountForTest()); assertEquals(0, store.consumedCountForTest())
    }

    @Test fun `capacity rejects without eviction and revocation frees a pending ticket`() {
        val store = HerDispatchTicketStore(maxPending = 2)
        val a = store.issue(b("a", "o1")); val c = store.issue(b("c", "o2"))
        var rejected = false
        try { store.issue(b("d", "o3")) } catch (_: IllegalStateException) { rejected = true }
        assertTrue("capacity must reject instead of evicting", rejected)
        assertEquals(1, store.revokePending { it.outboxId == "o2" })
        assertNotNull(store.redeem(a) { _, _ -> true })
        assertNull(store.redeem(c) { _, _ -> true })
    }

    @Test fun `issued tickets carry unique attempt ids that bind evidence sessions`() {
        val store = HerDispatchTicketStore()
        val a = store.issue(b("a", "o1"))
        val c = store.issue(b("c", "o2"))
        assertTrue(a.dispatchAttemptId.startsWith("attempt:"))
        assertTrue(c.dispatchAttemptId.startsWith("attempt:"))
        assertTrue(a.dispatchAttemptId != c.dispatchAttemptId)
        val forged = object : HerDispatchTicket { override val issuer: Any? = null }
        assertEquals("", forged.dispatchAttemptId)
    }

    @Test fun `concurrent redeem has one winner`() {
        val store = HerDispatchTicketStore(); val t = store.issue(b())
        val validations = AtomicInteger(); val winners = AtomicInteger()
        val start = CountDownLatch(1); val done = CountDownLatch(16); val pool = Executors.newFixedThreadPool(16)
        repeat(16) { pool.execute {
            try { start.await(); if (store.redeem(t) { _, _ -> validations.incrementAndGet(); true } != null) winners.incrementAndGet() }
            finally { done.countDown() }
        } }
        start.countDown(); assertTrue(done.await(10, TimeUnit.SECONDS)); pool.shutdownNow()
        assertEquals(1, validations.get()); assertEquals(1, winners.get()); assertNotNull(store.takeConsumed(t))
    }

    @Test fun `restart store cannot replay old ticket and outstanding spans consumed`() {
        val first = HerDispatchTicketStore(); val t = first.issue(b())
        assertTrue(first.hasOutstanding { it.actionIntentId == "act-1" })
        assertNull(HerDispatchTicketStore().redeem(t) { _, _ -> true })
        assertNotNull(first.redeem(t) { _, _ -> true }); assertTrue(first.hasOutstanding { it.actionIntentId == "act-1" })
        assertNotNull(first.takeConsumed(t)); assertFalse(first.hasOutstanding { it.actionIntentId == "act-1" })
    }

    @Test fun `settlement occupancy stays outstanding until explicit finish`() {
        val store = HerDispatchTicketStore(); val t = store.issue(b())
        assertNotNull(store.redeem(t) { _, _ -> true })
        val handle = store.beginSettlement(t)
        assertNotNull(handle)
        assertEquals(0, store.consumedCountForTest())
        assertEquals(1, store.settlingCountForTest())
        assertTrue(store.hasOutstanding { it.actionIntentId == "act-1" })
        assertFalse(store.tryBeginRestore())
        assertNull(store.beginSettlement(t))
        assertTrue(store.isSettlementActive(handle!!))
        assertTrue(store.finishSettlement(handle))
        assertEquals(0, store.settlingCountForTest())
        assertTrue(store.tryBeginRestore())
    }
}
