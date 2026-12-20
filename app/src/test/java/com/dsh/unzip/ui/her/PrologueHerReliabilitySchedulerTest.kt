package com.dsh.unzip.ui.her

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class PrologueHerReliabilitySchedulerTest {
    @Test
    fun `repeated schedules keep one earliest task instead of stacking jobs`() = runTest {
        var count = 0
        val scheduler = PrologueHerReliabilityScheduler(this) { count++ }

        scheduler.schedule(10_000L)
        scheduler.schedule(30_000L)
        scheduler.schedule(20_000L)
        advanceTimeBy(10_000L)
        runCurrent()
        advanceTimeBy(30_000L)
        runCurrent()

        assertEquals(1, count)
    }

    @Test
    fun `earlier Retry-After replaces a later pending scan`() = runTest {
        var count = 0
        val scheduler = PrologueHerReliabilityScheduler(this) { count++ }

        scheduler.schedule(30_000L)
        scheduler.schedule(5_000L)
        advanceTimeBy(5_000L)
        runCurrent()
        advanceTimeBy(30_000L)
        runCurrent()

        assertEquals(1, count)
    }

    @Test
    fun `scan can schedule its next run and cancel prevents stale work`() = runTest {
        var count = 0
        lateinit var scheduler: PrologueHerReliabilityScheduler
        scheduler = PrologueHerReliabilityScheduler(this) {
            count++
            if (count < 2) scheduler.schedule(1_000L)
        }
        scheduler.schedule(1_000L)
        advanceTimeBy(5_000L)
        runCurrent()
        assertEquals(2, count)

        scheduler.schedule(1_000L)
        scheduler.cancel()
        assertFalse(scheduler.hasPendingForTest())
        advanceTimeBy(5_000L)
        runCurrent()
        assertEquals(2, count)
    }

    @Test
    fun `concurrent earlier and later deadlines keep the earliest task`() = runTest {
        var count = 0
        val scheduler = PrologueHerReliabilityScheduler(this) { count++ }
        val deadlines = listOf(30_000L, 1_000L, 10_000L, 5_000L, 20_000L)
        val jobs = deadlines.map { deadline ->
            launch { scheduler.schedule(deadline) }
        }
        jobs.joinAll()

        assertTrue(scheduler.hasPendingForTest())
        advanceTimeBy(1_000L)
        runCurrent()
        assertEquals(1, count)
        advanceTimeBy(60_000L)
        runCurrent()
        assertEquals(1, count)
    }

    @Test
    fun `concurrent schedule and cancel calls leave no stale pending job`() = runTest {
        var count = 0
        val scheduler = PrologueHerReliabilityScheduler(this) { count++ }
        val jobs = (0 until 64).map { index ->
            launch {
                if (index % 3 == 0) {
                    scheduler.cancel()
                } else {
                    scheduler.schedule(if (index % 2 == 0) 1_000L else 3_000L)
                }
            }
        }
        jobs.joinAll()
        scheduler.cancel()

        assertFalse(scheduler.hasPendingForTest())
        advanceTimeBy(10_000L)
        runCurrent()
        assertEquals(0, count)
    }

    @Test
    fun `schedule after cancel creates a fresh pending task`() = runTest {
        var count = 0
        val scheduler = PrologueHerReliabilityScheduler(this) { count++ }
        scheduler.schedule(1_000L)
        scheduler.cancel()
        assertFalse(scheduler.hasPendingForTest())

        scheduler.schedule(2_000L)
        assertTrue(scheduler.hasPendingForTest())
        advanceTimeBy(2_000L)
        runCurrent()

        assertEquals(1, count)
    }

    @Test
    fun `schedule calls from multiple threads produce one scan`() = runBlocking {
        val count = AtomicInteger(0)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val scheduler = PrologueHerReliabilityScheduler(scope) { count.incrementAndGet() }
        try {
            val threads = (1..32).map { Thread { scheduler.schedule(2_000L) } }
            threads.forEach { it.start() }
            threads.forEach { it.join() }
            assertTrue(scheduler.hasPendingForTest())
            delay(2_300L)
            assertEquals(1, count.get())
            delay(600L)
            assertEquals(1, count.get())
        } finally {
            scheduler.cancel()
            scope.cancel()
        }
    }

    @Test
    fun `cancel after concurrent schedules removes the pending scan`() = runBlocking {
        val count = AtomicInteger(0)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val scheduler = PrologueHerReliabilityScheduler(scope) { count.incrementAndGet() }
        try {
            val threads = (1..32).map { Thread { scheduler.schedule(2_000L) } }
            threads.forEach { it.start() }
            threads.forEach { it.join() }
            scheduler.cancel()
            assertFalse(scheduler.hasPendingForTest())
            delay(2_300L)
            assertEquals(0, count.get())
        } finally {
            scheduler.cancel()
            scope.cancel()
        }
    }
}
