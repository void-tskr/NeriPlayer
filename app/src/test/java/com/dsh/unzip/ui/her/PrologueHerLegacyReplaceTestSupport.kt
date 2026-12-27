package com.dsh.unzip.ui.her

import java.lang.reflect.InvocationTargetException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.coroutines.suspendCoroutine

/**
 * Test-source-only bridge for legacy seed/import tests. The production Coordinator
 * keeps replace() private so business code cannot call it; existing tests keep
 * their named-argument call shape through this extension without adding a public
 * production bypass.
 */
@Suppress("UNCHECKED_CAST")
internal suspend fun PrologueHerStateCoordinator.replace(
    access: HerAccessContext,
    reason: String,
    newState: HerState,
    expectedRevision: Long? = null,
    backupPrefix: String? = null
): HerStateCommitResult {
    val method = PrologueHerStateCoordinator::class.java.declaredMethods.firstOrNull {
        it.name == "replace" && it.parameterCount == 6
    } ?: error("legacy test replace method not found")
    method.isAccessible = true
    return suspendCoroutine { continuation ->
        try {
            val result = method.invoke(this, access, reason, newState, expectedRevision, backupPrefix, continuation)
            if (result is HerStateCommitResult) continuation.resume(result)
        } catch (error: InvocationTargetException) {
            val cause = error.cause ?: error
            continuation.resumeWithException(cause)
        } catch (error: Throwable) {
            continuation.resumeWithException(error)
        }
    }
}
