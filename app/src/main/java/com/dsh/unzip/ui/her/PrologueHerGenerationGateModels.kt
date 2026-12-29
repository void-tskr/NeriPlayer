package com.dsh.unzip.ui.her

/** Explicit business permission to call the LLM; Committed alone is never permission. */
internal sealed interface HerMotivationGenerationStart {
    data class Started(val actionId: String, val actionRevision: Long) : HerMotivationGenerationStart
    data class Denied(val actionId: String, val reason: String) : HerMotivationGenerationStart
    data class Deferred(val actionId: String, val reason: String, val nextAt: Long? = null) : HerMotivationGenerationStart
    data class Stale(val actionId: String, val reason: String) : HerMotivationGenerationStart
    data class Failed(val actionId: String, val reason: String) : HerMotivationGenerationStart
}

/** Explicit outcome of the mandatory post-generation policy/persistence transaction. */
internal sealed interface HerMotivationGenerationCompletion {
    data class Completed(val actionId: String, val actionRevision: Long) : HerMotivationGenerationCompletion
    data class Rejected(val actionId: String, val reason: String) : HerMotivationGenerationCompletion
    data class Stale(val actionId: String, val reason: String) : HerMotivationGenerationCompletion
    data class Failed(val actionId: String, val reason: String) : HerMotivationGenerationCompletion
}
