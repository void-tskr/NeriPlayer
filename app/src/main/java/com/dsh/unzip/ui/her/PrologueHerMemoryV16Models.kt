package com.dsh.unzip.ui.her

import java.security.MessageDigest
import java.util.UUID

/** Schema 8 and 1.6.0 memory governance contracts. */
internal const val HER_MEMORY_LAYER_L0 = "L0"
internal const val HER_MEMORY_LAYER_L1 = "L1"
internal const val HER_MEMORY_LAYER_L2 = "L2"
internal const val HER_MEMORY_LAYER_L3 = "L3"
internal val HER_MEMORY_LAYERS = setOf(
    HER_MEMORY_LAYER_L0, HER_MEMORY_LAYER_L1, HER_MEMORY_LAYER_L2, HER_MEMORY_LAYER_L3
)

internal const val HER_MEMORY_LIFECYCLE_CANDIDATE = "CANDIDATE"
internal const val HER_MEMORY_LIFECYCLE_ACTIVE = "ACTIVE"
internal const val HER_MEMORY_LIFECYCLE_DISPUTED = "DISPUTED"
internal const val HER_MEMORY_LIFECYCLE_SUPERSEDED = "SUPERSEDED"
internal const val HER_MEMORY_LIFECYCLE_REVOKED = "REVOKED"
internal const val HER_MEMORY_LIFECYCLE_EXPIRED = "EXPIRED"
internal const val HER_MEMORY_LIFECYCLE_ARCHIVED = "ARCHIVED"
internal val HER_MEMORY_LIFECYCLES = setOf(
    HER_MEMORY_LIFECYCLE_CANDIDATE, HER_MEMORY_LIFECYCLE_ACTIVE,
    HER_MEMORY_LIFECYCLE_DISPUTED, HER_MEMORY_LIFECYCLE_SUPERSEDED,
    HER_MEMORY_LIFECYCLE_REVOKED, HER_MEMORY_LIFECYCLE_EXPIRED,
    HER_MEMORY_LIFECYCLE_ARCHIVED
)

internal const val HER_MEMORY_SOURCE_USER_STATEMENT = "USER_STATEMENT"
internal const val HER_MEMORY_SOURCE_SOURCE_SUPPORTED = "SOURCE_SUPPORTED"
internal const val HER_MEMORY_SOURCE_SYSTEM_OBSERVATION = "SYSTEM_OBSERVATION"
internal const val HER_MEMORY_SOURCE_MODEL_INFERENCE = "MODEL_INFERENCE"
internal const val HER_MEMORY_SOURCE_LEGACY_UNVERIFIED = "LEGACY_UNVERIFIED"
internal val HER_MEMORY_SOURCE_NATURES = setOf(
    HER_MEMORY_SOURCE_USER_STATEMENT, HER_MEMORY_SOURCE_SOURCE_SUPPORTED,
    HER_MEMORY_SOURCE_SYSTEM_OBSERVATION, HER_MEMORY_SOURCE_MODEL_INFERENCE,
    HER_MEMORY_SOURCE_LEGACY_UNVERIFIED
)

internal const val HER_MEMORY_PROPOSAL_OP_CREATE = "CREATE"
internal const val HER_MEMORY_PROPOSAL_OP_UPDATE = "UPDATE"
internal const val HER_MEMORY_PROPOSAL_OP_MERGE = "MERGE"
internal const val HER_MEMORY_PROPOSAL_OP_SUPERSEDE = "SUPERSEDE"
internal const val HER_MEMORY_PROPOSAL_OP_DISPUTE = "DISPUTE"
internal const val HER_MEMORY_PROPOSAL_OP_EXPIRE = "EXPIRE"
internal const val HER_MEMORY_PROPOSAL_OP_ARCHIVE = "ARCHIVE"
internal const val HER_MEMORY_PROPOSAL_OP_TIER = "TIER"
internal const val HER_MEMORY_PROPOSAL_OP_ERASE = "ERASE"
internal const val HER_MEMORY_PROPOSAL_OP_REVOKE_EVENT = "REVOKE_EVENT"

internal const val HER_MEMORY_PROPOSAL_STATUS_PENDING = "PENDING"
internal const val HER_MEMORY_PROPOSAL_STATUS_ACCEPTED = "ACCEPTED"
internal const val HER_MEMORY_PROPOSAL_STATUS_REJECTED = "REJECTED"
internal const val HER_MEMORY_PROPOSAL_STATUS_CANCELLED = "CANCELLED"

internal const val HER_MEMORY_TARGET_MEMORY = "MEMORY"
internal const val HER_MEMORY_TARGET_EVENT = "EVENT"

internal const val HER_MEMORY_PROPOSAL_MAX_PER_SCOPE = 500
internal const val HER_MEMORY_PROPOSAL_TTL_MS = 7L * 24L * 60L * 60L * 1_000L
internal const val HER_MEMORY_PROPOSAL_MIN_INDEPENDENT_EVIDENCE_L2 = 2
internal const val HER_MEMORY_PROPOSAL_MIN_SOURCE_MESSAGES_L3 = 3
internal const val HER_MEMORY_PROPOSAL_L3_MIN_CONFIDENCE = 0.7f
internal const val HER_MEMORY_EVIDENCE_MAX_PER_SCOPE = 1_000
internal const val HER_MEMORY_EVIDENCE_EXCERPT_MAX = 240
internal const val HER_EVENT_REVISION_MAX_PER_EVENT = 50
internal const val HER_MEMORY_CONTENT_MAX = 300
internal const val HER_MEMORY_NORMALIZED_KEY_MAX = 320

internal const val HER_MEMORY_TASK_STATUS_PENDING = "PENDING"
internal const val HER_MEMORY_TASK_STATUS_RUNNING = "RUNNING"
internal const val HER_MEMORY_TASK_STATUS_COMPLETED = "COMPLETED"
internal const val HER_MEMORY_TASK_STATUS_FAILED = "FAILED"
internal const val HER_MEMORY_TASK_STATUS_CANCELLED = "CANCELLED"
internal const val HER_MEMORY_TASK_STATUS_EXPIRED = "EXPIRED"
internal const val HER_MEMORY_TASK_STATUS_SKIPPED = "SKIPPED"

internal const val HER_MEMORY_TASK_TYPE_EXTRACT = "EXTRACT"
internal const val HER_MEMORY_TASK_TYPE_CONSOLIDATE = "CONSOLIDATE"
internal const val HER_MEMORY_TASK_TYPE_SLEEP_STAGE = "SLEEP_STAGE"
internal const val HER_MEMORY_TASK_TYPE_REINDEX = "REINDEX"
internal const val HER_MEMORY_TASK_TYPE_GRAPH_MAINTAIN = "GRAPH_MAINTAIN"

internal const val HER_MEMORY_REVISION_ACTION_PROPOSE = "propose"
internal const val HER_MEMORY_REVISION_ACTION_EVENT_CREATE = "event_create"
internal const val HER_MEMORY_REVISION_ACTION_EVENT_UPDATE = "event_update"
internal const val HER_MEMORY_REVISION_ACTION_EVENT_REVOKE = "event_revoke"

internal data class HerMemoryEvidence(
    val id: String = newHerId("evd"),
    val sourceId: String = "",
    val scopeId: String = "",
    val channelId: String = "",
    val conversationId: String = "",
    val role: String = "",
    val occurredAt: Long = 0L,
    val contentHash: String = "",
    val excerpt: String = "",
    val memoryIds: List<String> = emptyList(),
    val eventIds: List<String> = emptyList(),
    val createdAt: Long = System.currentTimeMillis()
)

internal data class HerMemoryProposal(
    val id: String = newHerId("prop"),
    val scopeId: String = "",
    val taskId: String? = null,
    val idempotencyKey: String = "",
    val targetType: String = HER_MEMORY_TARGET_MEMORY,
    val targetMemoryId: String? = null,
    val operation: String = HER_MEMORY_PROPOSAL_OP_CREATE,
    val layer: String = HER_MEMORY_LAYER_L1,
    val kind: String = "fact",
    val content: String = "",
    val summary: String = "",
    val sourceNature: String = HER_MEMORY_SOURCE_MODEL_INFERENCE,
    val sourceMessageId: String? = null,
    val sourceMessageIds: List<String> = emptyList(),
    val sourceEventIds: List<String> = emptyList(),
    val sourceChannelId: String = "",
    val sourceConversationId: String = "",
    val sources: List<HerSourceMessageRef> = emptyList(),
    val occurredAt: Long? = null,
    val extractedAt: Long? = null,
    val validUntil: Long? = null,
    val importance: Int = 3,
    val confidence: Float = 0f,
    val userConfirmedCandidate: Boolean = false,
    val baseMemoryVersion: Int? = null,
    val baseInputRevision: Long = 0L,
    val governanceStatus: String = HER_MEMORY_PROPOSAL_STATUS_PENDING,
    val rejectionReason: String = "",
    val createdBy: String = "model",
    val createdAt: Long = System.currentTimeMillis(),
    val decidedAt: Long? = null,
    val decidedBy: String = "",
    val contentHash: String = "",
    val normalizedKey: String = "",
    val conflictWithIds: List<String> = emptyList(),
    /** Memory IDs whose evidence supports this proposal (L2/L3 promotion rules). */
    val evidenceMemoryIds: List<String> = emptyList(),
    val evidenceSummary: String = "",
    /** Hard decision deadline (epoch millis); expired proposals are rejected unexecuted. */
    val expiresAt: Long? = null
)

internal data class HerEventRevision(
    val id: String = newHerId("evtrev"),
    val eventId: String,
    val scopeId: String = "",
    val action: String = HER_MEMORY_REVISION_ACTION_EVENT_CREATE,
    val summary: String = "",
    val importance: Int = 3,
    val occurredAt: Long? = null,
    val sourceMessageIds: List<String> = emptyList(),
    val sources: List<HerSourceMessageRef> = emptyList(),
    val provenanceStatus: String = HER_PROVENANCE_UNKNOWN,
    val userConfirmed: Boolean = false,
    val sourceNature: String = HER_MEMORY_SOURCE_MODEL_INFERENCE,
    val lifecycle: String = HER_MEMORY_LIFECYCLE_ACTIVE,
    val revokedAt: Long? = null,
    val reason: String = "",
    val createdAt: Long = System.currentTimeMillis()
)

/** Content-free erasure ledger. IDs let idempotent multi-file cleanup resume after a crash. */
internal data class HerMemoryErasureTombstone(
    val id: String = newHerId("erase"),
    val scopeId: String = "",
    val memoryId: String = "",
    val sourceMessageIds: List<String> = emptyList(),
    val removedMemoryIds: List<String> = emptyList(),
    val removedEventIds: List<String> = emptyList(),
    val removedProposalIds: List<String> = emptyList(),
    val removedDiaryIds: List<String> = emptyList(),
    val removedReflectionIds: List<String> = emptyList(),
    val removedSelfVersionIds: List<String> = emptyList(),
    val reason: String = "",
    val createdAt: Long = System.currentTimeMillis()
)

internal data class HerMemoryTask(
    val taskId: String = newHerId("mtask"),
    val idempotencyKey: String = "",
    val taskType: String = HER_MEMORY_TASK_TYPE_EXTRACT,
    val scopeId: String = "",
    val priority: Int = 50,
    val status: String = HER_MEMORY_TASK_STATUS_PENDING,
    val inputRevision: Long = 0L,
    val baseStateRevision: Long = 0L,
    val sourceIds: List<String> = emptyList(),
    val phase: String = "",
    val checkpoint: String = "",
    val payloadJson: String = "",
    val attemptCount: Int = 0,
    val maxAttempts: Int = 3,
    val leaseOwner: String = "",
    val leaseUntil: Long = 0L,
    val timeoutMs: Long = 60_000L,
    val createdAt: Long = System.currentTimeMillis(),
    val startedAt: Long? = null,
    val completedAt: Long? = null,
    val lastError: String = "",
    val cancelRequested: Boolean = false,
    /** Sleep run correlation (real sleepId / traceId; empty for non-sleep tasks). */
    val sleepId: String = "",
    val traceId: String = "",
    /** Actual items processed by the phase when recorded by the executor. */
    val processedCount: Int = 0
)

internal fun normalizeMemoryContentForHash(content: String): String =
    content.trim().replace(Regex("\\s+"), " ").lowercase()

internal fun memoryContentHash(content: String, scopeId: String = "", layer: String = ""): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val bytes = digest.digest("$scopeId\n$layer\n${normalizeMemoryContentForHash(content)}".toByteArray(Charsets.UTF_8))
    return bytes.joinToString("") { "%02x".format(it) }
}

internal fun memoryNormalizedKey(content: String, scopeId: String = "", layer: String = "", kind: String = ""): String {
    val normalized = normalizeMemoryContentForHash(content)
    return (memoryContentHash(content, scopeId, layer) + "|" + kind).take(HER_MEMORY_NORMALIZED_KEY_MAX)
}

internal fun newMemoryTaskId(prefix: String = "mtask"): String = "$prefix-${UUID.randomUUID()}"
