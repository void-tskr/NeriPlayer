package com.dsh.unzip.ui.her

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

internal enum class HerModelTaskPriority { REALTIME, EXTRACT, CONSOLIDATE, SLEEP, REINDEX }

internal sealed interface HerModelErrorKind {
    data class Timeout(val detail: String) : HerModelErrorKind
    data class Cancelled(val detail: String) : HerModelErrorKind
    data class RateLimited(val detail: String) : HerModelErrorKind
    data class Transport(val detail: String) : HerModelErrorKind
    data class Parsing(val detail: String) : HerModelErrorKind
    data class Other(val detail: String) : HerModelErrorKind
}

/**
 * Scheduling facade around the existing network clients. It does not create another
 * client and never logs API keys/secrets. Realtime chat uses a separate permit and is
 * never queued behind background extraction/sleep tasks.
 */
internal class PrologueHerModelGateway(
    private val maxBackgroundConcurrency: Int = 1,
    private val maxQueue: Int = 64,
    private val realtimeConcurrency: Int = 4
) {
    private val realtimePermits = Semaphore(realtimeConcurrency.coerceAtLeast(1))
    private val backgroundPermits = Semaphore(maxBackgroundConcurrency.coerceAtLeast(1))
    private val queueMutex = Mutex()
    private val pendingKeys = LinkedHashSet<String>()
    @Volatile private var rejectedCount: Long = 0
    @Volatile private var completedCount: Long = 0

    suspend fun <T> realtime(
        timeoutMs: Long = 30_000L,
        block: suspend () -> T
    ): T = withTimeout(timeoutMs.coerceAtLeast(1L)) {
        realtimePermits.withPermit { block() }
    }

    suspend fun <T> background(
        idempotencyKey: String,
        timeoutMs: Long = 60_000L,
        maxAttempts: Int = 2,
        block: suspend (attempt: Int) -> T
    ): Result<T> {
        if (idempotencyKey.isNotBlank()) {
            val accepted = queueMutex.withLock {
                if (idempotencyKey in pendingKeys || pendingKeys.size >= maxQueue) {
                    false
                } else {
                    pendingKeys += idempotencyKey
                    true
                }
            }
            if (!accepted) {
                rejectedCount++
                return Result.failure(IllegalStateException("background model queue full or duplicate"))
            }
        }
        return try {
            backgroundPermits.withPermit {
                var last: Throwable? = null
                val attempts = maxAttempts.coerceIn(1, 5)
                for (attempt in 1..attempts) {
                    try {
                        val result = withTimeout(timeoutMs.coerceAtLeast(1L)) { block(attempt) }
                        completedCount++
                        return@withPermit Result.success(result)
                    } catch (e: TimeoutCancellationException) {
                        // A per-attempt timeout is a retryable model failure, not
                        // cancellation of the caller's coroutine.
                        last = e
                        if (attempt < attempts) delay(150L * attempt)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        last = e
                        if (attempt < attempts) delay(150L * attempt)
                    }
                }
                Result.failure(last ?: IllegalStateException("background model task failed"))
            }
        } finally {
            if (idempotencyKey.isNotBlank()) {
                queueMutex.withLock { pendingKeys.remove(idempotencyKey) }
            }
        }
    }

    fun classify(error: Throwable): HerModelErrorKind {
        val message = error.message.orEmpty()
        return when {
            error is kotlinx.coroutines.TimeoutCancellationException || message.contains("timeout", true) ->
                HerModelErrorKind.Timeout(message)
            error is CancellationException -> HerModelErrorKind.Cancelled(message)
            message.contains("429") || message.contains("rate", true) -> HerModelErrorKind.RateLimited(message)
            error is java.io.IOException || message.contains("network", true) -> HerModelErrorKind.Transport(message)
            message.contains("JSON", true) || message.contains("format", true) -> HerModelErrorKind.Parsing(message)
            else -> HerModelErrorKind.Other(message)
        }
    }

    fun pendingBackgroundCount(): Int = pendingKeys.size
    fun rejectedBackgroundCount(): Long = rejectedCount
    fun completedBackgroundCount(): Long = completedCount
}
