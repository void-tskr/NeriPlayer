package com.dsh.unzip.ui.her

import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * One generation turn at a time per private Scope across APP local and QQ private
 * channels. The lock is in-process (all channels run in the same app process) and
 * covers history snapshot -> model generation -> state commit; it is released by
 * cancellation automatically. No delay is used to hide races.
 */
internal object PrologueHerPrivateTurnGate {
    private val mutexes = ConcurrentHashMap<String, Mutex>()

    suspend fun <T> withTurn(scopeId: String, block: suspend () -> T): T {
        val key = scopeId.ifBlank { "_default" }
        val mutex = mutexes.computeIfAbsent(key) { Mutex() }
        return mutex.withLock { block() }
    }
}
