package com.dsh.unzip.ui.her

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class PrologueHerQqClientManagerTest {
    @Test
    fun `concurrent reloads serialize and at most one client is ever active`() = runTest {
        val active = AtomicInteger(0)
        val maxActive = AtomicInteger(0)
        val started = AtomicInteger(0)
        val stopped = AtomicInteger(0)
        val gate = CompletableDeferred<Unit>()
        val manager = PrologueHerQqClientManager<FakeHandle>()

        val jobs = (1..3).map {
            async {
                manager.replace {
                    gate.await()
                    FakeHandle(active, maxActive, started, stopped)
                }
            }
        }
        runCurrent()
        gate.complete(Unit)
        jobs.awaitAll()

        assertNotNull(manager.current)
        assertEquals(3, started.get())
        assertEquals(2, stopped.get())
        assertEquals(1, active.get())
        assertEquals(1, maxActive.get())
        manager.stop()
        assertEquals(0, active.get())
        assertTrue(maxActive.get() <= 1)
    }

    private class FakeHandle(
        private val active: AtomicInteger,
        private val maxActive: AtomicInteger,
        private val started: AtomicInteger,
        private val stopped: AtomicInteger
    ) : PrologueHerQqClientHandle {
        override fun start() {
            started.incrementAndGet()
            val now = active.incrementAndGet()
            while (true) {
                val current = maxActive.get()
                if (now <= current) break
                if (maxActive.compareAndSet(current, now)) break
            }
        }

        override fun stop() {
            stopped.incrementAndGet()
            active.decrementAndGet()
        }
    }
}
