package com.dsh.unzip.ui.her

/** Prologue 1.7.1 Inner World model. All objects are Scope-local and evidence-bound. */
public const val HER_INNER_WORLD_SCHEMA_VERSION = 1
public const val HER_INNER_WORLD_MAX_INTERESTS = 120
public const val HER_INNER_WORLD_MAX_BELIEFS = 160
public const val HER_INNER_WORLD_MAX_GOALS = 80
public const val HER_INNER_WORLD_MAX_THREADS = 120
public const val HER_INNER_WORLD_MAX_LINKS = 300
public const val HER_INNER_WORLD_MAX_PROPOSALS = 60
public const val HER_INNER_WORLD_MAX_REFLECTIONS = 100
public const val HER_INNER_WORLD_MAX_CHANGE_KEYS = 16
public const val HER_INNER_WORLD_MAX_TEXT = 600
public const val HER_INNER_WORLD_MAX_CHANGE_VALUE = 240
public const val HER_INNER_WORLD_IMPORTANCE_MIN = 0.05f
public const val HER_INNER_WORLD_DECAY_INTEREST_PER_DAY = 0.985f
public const val HER_INNER_WORLD_DECAY_LINK_PER_DAY = 0.992f
public const val HER_INNER_WORLD_OPEN_THREAD_EXPIRE_MS = 30L * 86_400_000L
public const val HER_INNER_WORLD_MAX_ADVANCE_STEP_MS = 7L * 86_400_000L
public const val HER_INNER_WORLD_MAX_ADVANCE_TOTAL_MS = 365L * 86_400_000L


/** Shared lifecycle validity check for Event evidence across governance, reflection and ERASURE. */
public fun isUsableEvidenceEvent(event: HerEvent): Boolean =
    event.lifecycle != HER_MEMORY_LIFECYCLE_REVOKED &&
        event.lifecycle != HER_MEMORY_LIFECYCLE_EXPIRED &&
        event.revokedAt == null && event.supersededBy.isNullOrBlank()

public const val HER_INNER_TYPE_INTEREST = "interest"
public const val HER_INNER_TYPE_BELIEF = "belief"
public const val HER_INNER_TYPE_GOAL = "goal"
public const val HER_INNER_TYPE_OPEN_THREAD = "open_thread"
public const val HER_INNER_TYPE_WORLD_LINK = "world_link"

public const val HER_INNER_CHANGE_TOPIC = "topic"
public const val HER_INNER_CHANGE_DESCRIPTION = "description"
public const val HER_INNER_CHANGE_PROPOSITION = "proposition"
public const val HER_INNER_CHANGE_TITLE = "title"
public const val HER_INNER_CHANGE_CATEGORY = "category"
public const val HER_INNER_CHANGE_ORIGIN = "origin"
public const val HER_INNER_CHANGE_MOTIVATION = "motivation"
public const val HER_INNER_CHANGE_STRENGTH = "strength"
public const val HER_INNER_CHANGE_CURIOSITY = "curiosity"
public const val HER_INNER_CHANGE_VALENCE = "emotionalValence"
public const val HER_INNER_CHANGE_CONFIDENCE = "confidence"
public const val HER_INNER_CHANGE_PRIORITY = "priority"
public const val HER_INNER_CHANGE_PROGRESS = "progress"
public const val HER_INNER_CHANGE_IMPORTANCE = "importance"
public const val HER_INNER_CHANGE_DEADLINE = "deadline"
public const val HER_INNER_CHANGE_RELATED_INTEREST_IDS = "relatedInterestIds"
public const val HER_INNER_CHANGE_RELATED_BELIEF_IDS = "relatedBeliefIds"
public const val HER_INNER_CHANGE_RELATED_THREAD_IDS = "relatedThreadIds"
public const val HER_INNER_CHANGE_RELATED_GOAL_IDS = "relatedGoalIds"
public const val HER_INNER_CHANGE_RELATION = "relationType"
public const val HER_INNER_CHANGE_SOURCE_TYPE = "sourceType"
public const val HER_INNER_CHANGE_SOURCE_ID = "sourceId"
public const val HER_INNER_CHANGE_TARGET_TYPE = "targetType"
public const val HER_INNER_CHANGE_TARGET_ID = "targetId"

public enum class HerInterestStatus { CANDIDATE, ACTIVE, DORMANT, ARCHIVED }
public enum class HerBeliefStatus { CANDIDATE, ADOPTED, QUESTIONED, CONFLICTED, REVISED, SUPERSEDED, INVALID }
public enum class HerGoalStatus { PROPOSED, ACTIVE, PAUSED, COMPLETED, ABANDONED, EXPIRED, FAILED, ARCHIVED }
public enum class HerOpenThreadStatus { OPEN, WAITING, RESOLVED, ABANDONED, EXPIRED }
public enum class HerWorldLinkStatus { CANDIDATE, CONFIRMED, WEAKENED, INVALID }
public enum class HerInnerWorldProposalStatus { PENDING, APPLIED, REJECTED, SUPERSEDED }

public enum class HerInnerWorldRelationType(val value: String) {
    RELATED_TO("related_to"), SUPPORTS("supports"), CONTRADICTS("contradicts"),
    DERIVED_FROM("derived_from"), MOTIVATES("motivates"), BELONGS_TO("belongs_to"),
    CONTINUES("continues"), RESOLVES("resolves"), REINFORCES("reinforces");

    companion object {
        fun from(value: String): HerInnerWorldRelationType? = entries.firstOrNull { it.value == value }
    }
}

public enum class HerInnerWorldProposalOperation(val value: String) {
    CREATE("create"), REINFORCE("reinforce"), UPDATE("update"), PAUSE("pause"),
    RESUME("resume"), COMPLETE("complete"), ABANDON("abandon"), ARCHIVE("archive"),
    RESOLVE("resolve"), REVOKE("revoke"), WEAKEN("weaken"), CONFIRM("confirm");

    companion object {
        fun from(value: String): HerInnerWorldProposalOperation? = entries.firstOrNull { it.value == value }
    }
}

public enum class HerInnerWorldCategory(val value: String) {
    SELF("self"), RELATIONSHIP("relationship"), WORLD("world"), EXPERIENCE("experience"), KNOWLEDGE("knowledge");

    companion object {
        fun from(value: String): HerInnerWorldCategory? = entries.firstOrNull { it.value == value }
    }
}

public data class HerInterest(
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

public data class HerBelief(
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

public data class HerGoal(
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

public data class HerOpenThread(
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

public data class HerWorldLink(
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

public data class HerInnerWorldTimeState(
    val schemaVersion: Int = HER_INNER_WORLD_SCHEMA_VERSION,
    val lastAdvancedAt: Long = 0L,
    val lastReflectionAt: Long? = null,
    val lastMaintenanceAt: Long? = null,
    val revision: Long = 0L
)

public data class HerInnerWorldReflectionState(
    val lastReflectedAt: Long? = null,
    val lastReflectionId: String? = null,
    val reflectionCount: Int = 0,
    /** Bounded idempotency keys for (content + evidence) reflection passes. */
    val processedKeys: List<String> = emptyList(),
    val lastAppliedProposalIds: List<String> = emptyList()
)

public data class HerInnerWorldProposal(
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

public data class HerInnerWorldState(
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

public data class HerInnerWorldReflectionResult(
    val applied: Boolean = false,
    val skippedReason: String = "",
    val proposalIds: List<String> = emptyList(),
    val linkedTargetIds: List<String> = emptyList()
)

public data class HerInnerWorldProjection(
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
