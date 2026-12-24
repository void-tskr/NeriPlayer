package com.dsh.unzip.ui.her

/** Prologue 1.7.1 Inner World model. All objects are Scope-local and evidence-bound. */
internal const val HER_INNER_WORLD_SCHEMA_VERSION = 1
internal const val HER_INNER_WORLD_MAX_INTERESTS = 120
internal const val HER_INNER_WORLD_MAX_BELIEFS = 160
internal const val HER_INNER_WORLD_MAX_GOALS = 80
internal const val HER_INNER_WORLD_MAX_THREADS = 120
internal const val HER_INNER_WORLD_MAX_LINKS = 300
internal const val HER_INNER_WORLD_MAX_PROPOSALS = 60
internal const val HER_INNER_WORLD_MAX_REFLECTIONS = 100
internal const val HER_INNER_WORLD_MAX_CHANGE_KEYS = 16
internal const val HER_INNER_WORLD_MAX_TEXT = 600
internal const val HER_INNER_WORLD_MAX_CHANGE_VALUE = 240
internal const val HER_INNER_WORLD_IMPORTANCE_MIN = 0.05f
internal const val HER_INNER_WORLD_DECAY_INTEREST_PER_DAY = 0.985f
internal const val HER_INNER_WORLD_DECAY_LINK_PER_DAY = 0.992f
internal const val HER_INNER_WORLD_OPEN_THREAD_EXPIRE_MS = 30L * 86_400_000L
internal const val HER_INNER_WORLD_MAX_ADVANCE_STEP_MS = 7L * 86_400_000L
internal const val HER_INNER_WORLD_MAX_ADVANCE_TOTAL_MS = 365L * 86_400_000L


/** Shared lifecycle validity check for Event evidence across governance, reflection and ERASURE. */
internal fun isUsableEvidenceEvent(event: HerEvent): Boolean =
    event.lifecycle != HER_MEMORY_LIFECYCLE_REVOKED &&
        event.lifecycle != HER_MEMORY_LIFECYCLE_EXPIRED &&
        event.revokedAt == null && event.supersededBy.isNullOrBlank()

internal const val HER_INNER_TYPE_INTEREST = "interest"
internal const val HER_INNER_TYPE_BELIEF = "belief"
internal const val HER_INNER_TYPE_GOAL = "goal"
internal const val HER_INNER_TYPE_OPEN_THREAD = "open_thread"
internal const val HER_INNER_TYPE_WORLD_LINK = "world_link"

internal const val HER_INNER_CHANGE_TOPIC = "topic"
internal const val HER_INNER_CHANGE_DESCRIPTION = "description"
internal const val HER_INNER_CHANGE_PROPOSITION = "proposition"
internal const val HER_INNER_CHANGE_TITLE = "title"
internal const val HER_INNER_CHANGE_CATEGORY = "category"
internal const val HER_INNER_CHANGE_ORIGIN = "origin"
internal const val HER_INNER_CHANGE_MOTIVATION = "motivation"
internal const val HER_INNER_CHANGE_STRENGTH = "strength"
internal const val HER_INNER_CHANGE_CURIOSITY = "curiosity"
internal const val HER_INNER_CHANGE_VALENCE = "emotionalValence"
internal const val HER_INNER_CHANGE_CONFIDENCE = "confidence"
internal const val HER_INNER_CHANGE_PRIORITY = "priority"
internal const val HER_INNER_CHANGE_PROGRESS = "progress"
internal const val HER_INNER_CHANGE_IMPORTANCE = "importance"
internal const val HER_INNER_CHANGE_DEADLINE = "deadline"
internal const val HER_INNER_CHANGE_RELATED_INTEREST_IDS = "relatedInterestIds"
internal const val HER_INNER_CHANGE_RELATED_BELIEF_IDS = "relatedBeliefIds"
internal const val HER_INNER_CHANGE_RELATED_THREAD_IDS = "relatedThreadIds"
internal const val HER_INNER_CHANGE_RELATED_GOAL_IDS = "relatedGoalIds"
internal const val HER_INNER_CHANGE_RELATION = "relationType"
internal const val HER_INNER_CHANGE_SOURCE_TYPE = "sourceType"
internal const val HER_INNER_CHANGE_SOURCE_ID = "sourceId"
internal const val HER_INNER_CHANGE_TARGET_TYPE = "targetType"
internal const val HER_INNER_CHANGE_TARGET_ID = "targetId"

internal enum class HerInterestStatus { CANDIDATE, ACTIVE, DORMANT, ARCHIVED }
internal enum class HerBeliefStatus { CANDIDATE, ADOPTED, QUESTIONED, CONFLICTED, REVISED, SUPERSEDED, INVALID }
internal enum class HerGoalStatus { PROPOSED, ACTIVE, PAUSED, COMPLETED, ABANDONED, EXPIRED, FAILED, ARCHIVED }
internal enum class HerOpenThreadStatus { OPEN, WAITING, RESOLVED, ABANDONED, EXPIRED }
internal enum class HerWorldLinkStatus { CANDIDATE, CONFIRMED, WEAKENED, INVALID }
internal enum class HerInnerWorldProposalStatus { PENDING, APPLIED, REJECTED, SUPERSEDED }

internal enum class HerInnerWorldRelationType(val value: String) {
    RELATED_TO("related_to"), SUPPORTS("supports"), CONTRADICTS("contradicts"),
    DERIVED_FROM("derived_from"), MOTIVATES("motivates"), BELONGS_TO("belongs_to"),
    CONTINUES("continues"), RESOLVES("resolves"), REINFORCES("reinforces");

    companion object {
        fun from(value: String): HerInnerWorldRelationType? = entries.firstOrNull { it.value == value }
    }
}

internal enum class HerInnerWorldProposalOperation(val value: String) {
    CREATE("create"), REINFORCE("reinforce"), UPDATE("update"), PAUSE("pause"),
    RESUME("resume"), COMPLETE("complete"), ABANDON("abandon"), ARCHIVE("archive"),
    RESOLVE("resolve"), REVOKE("revoke"), WEAKEN("weaken"), CONFIRM("confirm");

    companion object {
        fun from(value: String): HerInnerWorldProposalOperation? = entries.firstOrNull { it.value == value }
    }
}

internal enum class HerInnerWorldCategory(val value: String) {
    SELF("self"), RELATIONSHIP("relationship"), WORLD("world"), EXPERIENCE("experience"), KNOWLEDGE("knowledge");

    companion object {
        fun from(value: String): HerInnerWorldCategory? = entries.firstOrNull { it.value == value }
    }
}

internal data class HerInterest(
    val id: String = newHerId("int"),
    val scopeId: String = "",
    val topic: String = "",
    val description: String = "",
    val strength: Float = 0.3f,
    val curiosity: Float = 0.3f,
    val emotionalValence: Float = 0f,
    val sourceIds: List<HerCognitionSourceRef> = emptyList(),
    val relatedInterestIds: List<String> = emptyList(),
    val firstInterestedAt: Long = 0L,
    val lastEngagedAt: Long = 0L,
    val updatedAt: Long = 0L,
    val reinforcementCount: Int = 0,
    val status: HerInterestStatus = HerInterestStatus.CANDIDATE,
    val confidence: Float = 0.3f
)

internal data class HerBelief(
    val id: String = newHerId("bel"),
    val scopeId: String = "",
    val subject: String = "",
    val proposition: String = "",
    val category: HerInnerWorldCategory = HerInnerWorldCategory.EXPERIENCE,
    val confidence: Float = 0.25f,
    val evidenceIds: List<HerCognitionSourceRef> = emptyList(),
    val contradictionIds: List<String> = emptyList(),
    val formedAt: Long = 0L,
    val updatedAt: Long = 0L,
    val reinforcementCount: Int = 0,
    val status: HerBeliefStatus = HerBeliefStatus.CANDIDATE,
    val supersededBy: String? = null
)

internal data class HerGoal(
    val id: String = newHerId("goal"),
    val scopeId: String = "",
    val title: String = "",
    val description: String = "",
    val origin: String = "",
    val motivation: String = "",
    val priority: Float = 0.5f,
    val progress: Float = 0f,
    val relatedInterestIds: List<String> = emptyList(),
    val relatedBeliefIds: List<String> = emptyList(),
    val relatedThreadIds: List<String> = emptyList(),
    val evidenceIds: List<HerCognitionSourceRef> = emptyList(),
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
    val lastProgressAt: Long = 0L,
    val deadline: Long? = null,
    val status: HerGoalStatus = HerGoalStatus.PROPOSED
)

internal data class HerOpenThread(
    val id: String = newHerId("thr"),
    val scopeId: String = "",
    val title: String = "",
    val description: String = "",
    val originMessageIds: List<String> = emptyList(),
    val relatedMemoryIds: List<String> = emptyList(),
    val relatedEventIds: List<String> = emptyList(),
    val relatedGoalIds: List<String> = emptyList(),
    val evidenceIds: List<HerCognitionSourceRef> = emptyList(),
    val importance: Float = 0.5f,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
    val lastRelevantAt: Long = 0L,
    val status: HerOpenThreadStatus = HerOpenThreadStatus.OPEN,
    val resolutionEvidenceIds: List<HerCognitionSourceRef> = emptyList()
)

internal data class HerWorldLink(
    val id: String = newHerId("lnk"),
    val scopeId: String = "",
    val sourceType: String = "",
    val sourceId: String = "",
    val targetType: String = "",
    val targetId: String = "",
    val relationType: HerInnerWorldRelationType = HerInnerWorldRelationType.RELATED_TO,
    val strength: Float = 0.3f,
    val confidence: Float = 0.25f,
    val evidenceIds: List<HerCognitionSourceRef> = emptyList(),
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
    val status: HerWorldLinkStatus = HerWorldLinkStatus.CANDIDATE
)

internal data class HerInnerWorldTimeState(
    val schemaVersion: Int = HER_INNER_WORLD_SCHEMA_VERSION,
    val lastAdvancedAt: Long = 0L,
    val lastReflectionAt: Long? = null,
    val lastMaintenanceAt: Long? = null,
    val revision: Long = 0L
)

internal data class HerInnerWorldReflectionState(
    val lastReflectedAt: Long? = null,
    val lastReflectionId: String? = null,
    val reflectionCount: Int = 0,
    /** Bounded idempotency keys for (content + evidence) reflection passes. */
    val processedKeys: List<String> = emptyList(),
    val lastAppliedProposalIds: List<String> = emptyList()
)

internal data class HerInnerWorldProposal(
    val id: String = newHerId("iwp"),
    val scopeId: String = "",
    val targetType: String = "",
    val targetId: String? = null,
    val operation: HerInnerWorldProposalOperation = HerInnerWorldProposalOperation.CREATE,
    val proposedChanges: Map<String, String> = emptyMap(),
    val evidenceIds: List<HerCognitionSourceRef> = emptyList(),
    val confidence: Float = 0.3f,
    val reason: String = "",
    val createdAt: Long = 0L,
    val status: HerInnerWorldProposalStatus = HerInnerWorldProposalStatus.PENDING,
    val appliedAt: Long? = null
)

internal data class HerInnerWorldState(
    val schemaVersion: Int = HER_INNER_WORLD_SCHEMA_VERSION,
    val scopeId: String = "",
    val interests: List<HerInterest> = emptyList(),
    val beliefs: List<HerBelief> = emptyList(),
    val goals: List<HerGoal> = emptyList(),
    val openThreads: List<HerOpenThread> = emptyList(),
    val worldLinks: List<HerWorldLink> = emptyList(),
    val proposals: List<HerInnerWorldProposal> = emptyList(),
    val reflectionState: HerInnerWorldReflectionState = HerInnerWorldReflectionState(),
    val timeState: HerInnerWorldTimeState = HerInnerWorldTimeState()
)

internal data class HerInnerWorldReflectionResult(
    val applied: Boolean = false,
    val skippedReason: String = "",
    val proposalIds: List<String> = emptyList(),
    val linkedTargetIds: List<String> = emptyList()
)

internal data class HerInnerWorldProjection(
    val scopeId: String = "",
    val accessDenied: Boolean = false,
    val available: Boolean = false,
    val interests: List<HerInterest> = emptyList(),
    val beliefs: List<HerBelief> = emptyList(),
    val goals: List<HerGoal> = emptyList(),
    val openThreads: List<HerOpenThread> = emptyList(),
    val worldLinks: List<HerWorldLink> = emptyList(),
    val activeInterestCount: Int = 0,
    val effectiveBeliefCount: Int = 0,
    val activeGoalCount: Int = 0,
    val unresolvedThreadCount: Int = 0,
    val lastAdvancedAt: Long = 0L,
    val lastReflectionAt: Long? = null
)
