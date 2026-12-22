package com.dsh.unzip.ui.her

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PrologueHerModelGatewayTest {
    @Test
    fun `background model timeout is retried and classified as timeout`() = runTest {
        val gateway = PrologueHerModelGateway(maxBackgroundConcurrency = 1, maxQueue = 4)
        var attempts = 0
        val retried = gateway.background(
            idempotencyKey = "timeout-retry",
            timeoutMs = 20L,
            maxAttempts = 2
        ) { attempt ->
            attempts++
            if (attempt == 1) delay(200L)
            "ok"
        }
        assertTrue(retried.isSuccess)
        assertEquals("ok", retried.getOrNull())
        assertEquals(2, attempts)

        var failedAttempts = 0
        val failed = gateway.background(
            idempotencyKey = "timeout-fail",
            timeoutMs = 20L,
            maxAttempts = 2
        ) {
            failedAttempts++
            delay(200L)
            "never"
        }
        assertTrue(failed.isFailure)
        assertEquals(2, failedAttempts)
        assertTrue(gateway.classify(failed.exceptionOrNull()!!) is HerModelErrorKind.Timeout)
        assertEquals(0, gateway.pendingBackgroundCount())
        assertEquals(1L, gateway.completedBackgroundCount())
    }

    @Test
    fun `background model queue deduplicates concurrent keys and retries non-timeout failures`() = runTest {
        val gateway = PrologueHerModelGateway(maxBackgroundConcurrency = 1, maxQueue = 2)
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val first = launch {
            gateway.background(
                idempotencyKey = "same-key",
                timeoutMs = 5_000L,
                maxAttempts = 1
            ) {
                started.complete(Unit)
                release.await()
                "first"
            }
        }
        started.await()
        val duplicate = gateway.background(
            idempotencyKey = "same-key",
            timeoutMs = 100L,
            maxAttempts = 1
        ) { "duplicate" }
        assertTrue(duplicate.isFailure)
        assertTrue(duplicate.exceptionOrNull()?.message?.contains("duplicate") == true)
        release.complete(Unit)
        first.join()

        var nonTimeoutAttempts = 0
        val recovered = gateway.background(
            idempotencyKey = "io-retry",
            timeoutMs = 500L,
            maxAttempts = 2
        ) {
            nonTimeoutAttempts++
            if (nonTimeoutAttempts == 1) throw IllegalStateException("network reset")
            "recovered"
        }
        assertTrue(recovered.isSuccess)
        assertEquals(2, nonTimeoutAttempts)
        assertEquals(0, gateway.pendingBackgroundCount())
    }

    @Test
    fun `realtime model call is not queued behind a background permit`() = runTest {
        val gateway = PrologueHerModelGateway(maxBackgroundConcurrency = 1, maxQueue = 2, realtimeConcurrency = 1)
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val background = launch {
            gateway.background("bg-only", timeoutMs = 5_000L, maxAttempts = 1) {
                started.complete(Unit)
                release.await()
                "bg"
            }
        }
        started.await()
        val realtime = withTimeout(500L) { gateway.realtime(timeoutMs = 500L) { "realtime" } }
        assertEquals("realtime", realtime)
        release.complete(Unit)
        background.join()
        assertEquals(0, gateway.pendingBackgroundCount())
    }
}
