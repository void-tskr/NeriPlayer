package com.dsh.unzip.ui.her

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal interface PrologueHerQqClientHandle {
    fun start()
    fun stop()
}

/**
 * Single-slot QQ client owner. Reloads are strictly serialized and the old
 * client is stopped before a new one is constructed and started, so two
 * Gateway connections never remain valid at the same time.
 */
internal class PrologueHerQqClientManager<T : PrologueHerQqClientHandle>(
    private val mutex: Mutex = Mutex()
) {
    @Volatile
    var current: T? = null
        private set

    suspend fun replace(factory: suspend () -> T?): T? = mutex.withLock {
        val old = current
        current = null
        old?.stop()
        val next = factory()
        next?.start()
        current = next
        next
    }

    suspend fun stop() {
        mutex.withLock {
            val old = current
            current = null
            old?.stop()
        }
    }

    /** Best-effort service teardown; scope cancellation is the final backstop. */
    fun stopNow() {
        val old = current
        current = null
        old?.stop()
    }
}
