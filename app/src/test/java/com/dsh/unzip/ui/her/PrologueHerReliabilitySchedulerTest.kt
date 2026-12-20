package com.dsh.unzip.ui.her

import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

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
        advanceTimeBy(5_000L)
        runCurrent()
        assertEquals(2, count)
    }
}
