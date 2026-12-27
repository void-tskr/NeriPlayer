package com.dsh.unzip.ui.her

import kotlin.math.exp

internal const val HER_INNER_MOTIVATION_SCHEMA_VERSION = 1
internal const val HER_MOTIVATION_SCHEMA_VERSION = 1
internal const val HER_BEHAVIOR_SCHEMA_VERSION = 1
internal const val HER_BODY_SCHEMA_VERSION = 1

internal const val HER_SLEEP_PRESSURE_MAX = 1.0
internal const val HER_SLEEP_MAX_STEP_MS = 7L * 24L * 60L * 60L * 1000L
internal const val HER_SLEEP_MAX_EPISODES = 32
internal const val HER_SLEEP_TERMINAL_RETENTION_MS = 90L * 24L * 60L * 60L * 1000L
internal const val HER_SLEEP_TAU_WAKE_MS = 16L * 60L * 60L * 1000L
internal const val HER_SLEEP_TAU_SLEEP_MS = 6L * 60L * 60L * 1000L
internal const val HER_SLEEP_WAKE_THRESHOLD = 0.20
internal const val HER_SLEEP_ONSET_THRESHOLD = 0.85
internal const val HER_SLEEP_MIN_AWAKE_MS = 2L * 60L * 60L * 1000L
internal const val HER_SLEEP_ONSET_SUSTAIN_MS = 30L * 60L * 1000L
internal const val HER_SLEEP_MIN_SLEEP_MS = 60L * 60L * 1000L
internal const val HER_SLEEP_MAX_SLEEP_MS = 12L * 60L * 60L * 1000L

internal const val HER_DESIRE_MAX_ACTIVE_PER_SCOPE = 16
internal const val HER_DESIRE_MAX_TOTAL_PER_SCOPE = 48
internal const val HER_DESIRE_MAX_EVIDENCE = 16
internal const val HER_DESIRE_REINFORCE_CAP = 1.0
internal const val HER_DESIRE_REPEAT_ADAPTATION = 0.78
internal const val HER_DESIRE_DECAY_PER_DAY = 0.985
internal const val HER_DESIRE_SATISFY_DECAY = 0.55
internal const val HER_DESIRE_COOLING_START_MS = 5L * 60L * 1000L
internal const val HER_DESIRE_COOLING_MS = 6L * 60L * 60L * 1000L
internal const val HER_DESIRE_ACTIVE_MIN = 0.08

internal const val HER_BOREDOM_MAX = 1.0
internal const val HER_BOREDOM_BASELINE = 0.18
internal const val HER_BOREDOM_ACCUM_PER_HOUR = 0.035
internal const val HER_BOREDOM_RELIEF_PER_HOUR = 0.14
internal const val HER_BOREDOM_EXPLORE_THRESHOLD = 0.62
internal const val HER_NOVELTY_MAX = 1.0
internal const val HER_NOVELTY_DECAY_PER_HOUR = 0.02
internal const val HER_NOVELTY_MAX_STIMULI = 64

internal const val HER_MAX_ACTIVE_INTENTIONS = 16
internal const val HER_MAX_TOTAL_INTENTIONS = 32
internal const val HER_MAX_ACTION_INTENTS = 64
internal const val HER_MAX_ACTION_HISTORY = 300
internal const val HER_UNKNOWN_RETENTION_MS = 72L * 60L * 60L * 1000L
internal const val HER_UNKNOWN_QUARANTINE_RETENTION_MS = 30L * 24L * 60L * 60L * 1000L
internal const val HER_MAX_ISOLATED_UNKNOWN_PER_ROLE = 64
internal const val HER_MAX_ISOLATED_UNKNOWN_PER_SCOPE = 16
internal const val HER_MAX_UNKNOWN_AUDIT = 16

internal const val HER_BEHAVIOR_DEFAULT_GENERATION_LIMIT = 8
internal const val HER_BEHAVIOR_DEFAULT_GLOBAL_LIMIT = 5
internal const val HER_BEHAVIOR_DEFAULT_LOCAL_LIMIT = 5
internal const val HER_BEHAVIOR_DEFAULT_QQ_LIMIT = 2
internal const val HER_BEHAVIOR_MAX_DAILY_LIMIT = 50
internal const val HER_BEHAVIOR_MAX_ATTEMPTS = 3

internal const val HER_ACTION_TYPE_REST = "REST"
internal const val HER_ACTION_TYPE_INTERNAL_REFLECT = "INTERNAL_REFLECT"
internal const val HER_ACTION_TYPE_GOAL_ADVANCE = "GOAL_ADVANCE"
internal const val HER_ACTION_TYPE_SLEEP = "SLEEP"
internal const val HER_ACTION_TYPE_EXPLORE = "EXPLORE"
internal const val HER_ACTION_TYPE_INTEREST_ACTIVITY = "INTEREST_ACTIVITY"
internal const val HER_ACTION_TYPE_FOLLOW_UP = "FOLLOW_UP"
internal const val HER_ACTION_TYPE_COMMITMENT = "COMMITMENT"
internal const val HER_ACTION_TYPE_OUTREACH_PRIVATE = "OUTREACH_PRIVATE"
internal const val HER_ACTION_TYPE_THREAD_FOLLOWUP = "THREAD_FOLLOWUP"

internal const val HER_ACTION_STATUS_PROPOSED = "PROPOSED"
internal const val HER_ACTION_STATUS_VALIDATED = "VALIDATED"
internal const val HER_ACTION_STATUS_SCHEDULED = "SCHEDULED"
internal const val HER_ACTION_STATUS_GENERATING = "GENERATING"
internal const val HER_ACTION_STATUS_READY = "READY"
internal const val HER_ACTION_STATUS_SUBMITTED = "SUBMITTED"
internal const val HER_ACTION_STATUS_QUEUED = "QUEUED"
internal const val HER_ACTION_STATUS_PROCESSING = "PROCESSING"
internal const val HER_ACTION_STATUS_COMPLETED = "COMPLETED"
internal const val HER_ACTION_STATUS_FAILED = "FAILED"
internal const val HER_ACTION_STATUS_UNKNOWN = "UNKNOWN"
internal const val HER_ACTION_STATUS_CANCELLED = "CANCELLED"
internal const val HER_ACTION_STATUS_EXPIRED = "EXPIRED"

internal const val HER_DELIVERY_NOT_SUBMITTED = "NOT_SUBMITTED"
internal const val HER_DELIVERY_QUEUED = "QUEUED"
internal const val HER_DELIVERY_SENDING = "SENDING"
internal const val HER_DELIVERY_PROCESSING = "PROCESSING"
internal const val HER_DELIVERY_PLATFORM_ACCEPTED = "PLATFORM_ACCEPTED"
internal const val HER_DELIVERY_PLATFORM_DELIVERED = "PLATFORM_DELIVERED"
internal const val HER_DELIVERY_LOCAL_POSTED = "LOCAL_NOTIFICATION_POSTED"
internal const val HER_DELIVERY_FAILED = "FAILED"
internal const val HER_DELIVERY_UNKNOWN = "UNKNOWN"
internal const val HER_DELIVERY_CANCELLED = "CANCELLED"

internal const val HER_OUTCOME_NONE = "NONE"
internal const val HER_OUTCOME_PENDING = "PENDING_USER_RESPONSE"
internal const val HER_OUTCOME_RESPONDED = "RESPONDED"
internal const val HER_OUTCOME_NO_REPLY = "NO_REPLY_OBSERVED"
internal const val HER_OUTCOME_NOT_APPLICABLE = "NOT_APPLICABLE"

internal const val HER_OUTREACH_CHANNEL_LOCAL_NOTIFICATION = "LOCAL_NOTIFICATION"
internal const val HER_OUTREACH_CHANNEL_QQ_PRIVATE = "QQ_PRIVATE"

internal const val HER_BUDGET_RESERVED = "RESERVED"
internal const val HER_BUDGET_CONFIRMED = "CONFIRMED"
internal const val HER_BUDGET_RELEASED = "RELEASED"

internal const val HER_INTENTION_STATUS_OPEN = "OPEN"
internal const val HER_INTENTION_STATUS_DEFERRED = "DEFERRED"
internal const val HER_INTENTION_STATUS_ACTION_PENDING = "ACTION_PENDING"
internal const val HER_INTENTION_STATUS_COMPLETED = "COMPLETED"
internal const val HER_INTENTION_STATUS_ABANDONED = "ABANDONED"
internal const val HER_INTENTION_STATUS_EXPIRED = "EXPIRED"
internal const val HER_INTENTION_STATUS_CANCELLED = "CANCELLED"

internal const val HER_UNKNOWN_CAPACITY_NONE = "NONE"
internal const val HER_UNKNOWN_CAPACITY_ACTIVE = "ACTIVE_UNKNOWN"
internal const val HER_UNKNOWN_CAPACITY_ISOLATED = "ISOLATED"

internal const val HER_UNKNOWN_REVIEW_NONE = "NONE"
internal const val HER_UNKNOWN_REVIEW_PENDING = "PENDING_MANUAL_REVIEW"
internal const val HER_UNKNOWN_REVIEW_IN_REVIEW = "IN_REVIEW"
internal const val HER_UNKNOWN_REVIEW_UNRESOLVED = "REVIEWED_UNRESOLVED"
internal const val HER_UNKNOWN_REVIEW_TRUSTED = "REVIEWED_TRUSTED"
internal const val HER_UNKNOWN_REVIEW_RECEIPT_IMPOSSIBLE = "RECEIPT_IMPOSSIBLE"

internal const val HER_UNKNOWN_REVIEW_OUTCOME_UNRESOLVED = "UNRESOLVED"
internal const val HER_UNKNOWN_REVIEW_OUTCOME_ACCEPTED = "TRUSTED_ACCEPTED"
internal const val HER_UNKNOWN_REVIEW_OUTCOME_FAILED = "TRUSTED_FAILED"
internal const val HER_UNKNOWN_REVIEW_OUTCOME_RECEIPT_IMPOSSIBLE = "TRUSTED_RECEIPT_IMPOSSIBLE"

internal enum class HerSleepMode { AWAKE, ASLEEP }

internal data class HerSleepPressureState(
    val pressure: Double = 0.0,
    val mode: HerSleepMode = HerSleepMode.AWAKE,
    val lastAdvancedAt: Long = 0L,
    /** Same-process monotonic anchor; cross-process/restart falls back to lastAdvancedAt. */
    val lastMonotonicAt: Long? = null,
    val sleepStartedAt: Long? = null,
    val lastWakeAt: Long? = null,
    val lastEpisodeId: String? = null,
    val revision: Long = 0L,
    val highPressureSince: Long? = null,
    /** Persisted boot/session id; optimistic monotonic anchors are only reused in this boot. */
    val bootSessionId: String? = null,
    val highPressureSinceMonotonicAt: Long? = null,
    val sleepStartedMonotonicAt: Long? = null,
    val lastWakeMonotonicAt: Long? = null,
    val lastClockAnomalyAt: Long? = null,
    val lastAdvanceWasClamped: Boolean = false
)

internal data class HerSleepEpisode(
    val id: String = newHerId("sleep"),
    val startedAt: Long = 0L,
    val endedAt: Long? = null,
    val interrupted: Boolean = false,
    val startPressure: Double = 0.0,
    val endPressure: Double = 0.0,
    val reason: String = "",
    val createdAt: Long = 0L
)

internal const val HER_SLEEP_MAINT_STATUS_PENDING = "PENDING"
internal const val HER_SLEEP_MAINT_STATUS_REQUESTED = "REQUESTED"
internal const val HER_SLEEP_MAINT_STATUS_RUNNING = "RUNNING"
internal const val HER_SLEEP_MAINT_STATUS_COMPLETED = "COMPLETED"
internal const val HER_SLEEP_MAINT_STATUS_SKIPPED = "SKIPPED"
internal const val HER_SLEEP_MAINT_STATUS_FAILED = "FAILED"
internal const val HER_SLEEP_MAINT_MAX_ATTEMPTS = 3
internal const val HER_SLEEP_MAINT_LEASE_MS = 2L * 60L * 1000L
internal const val HER_SLEEP_MAINT_MAX_RECORDS = 64

internal data class HerSleepMaintenanceAuditEvent(
    val event: String = "",
    val at: Long = 0L,
    val actor: String = "",
    val reasonCode: String = "",
    val claimRevision: Long = 0L
)

internal data class HerSleepMaintenanceRequest(
    val id: String = "",
    val episodeId: String = "",
    val scopeId: String = "",
    val status: String = HER_SLEEP_MAINT_STATUS_PENDING,
    val requestedAt: Long = 0L,
    val enqueuedAt: Long? = null,
    val runningAt: Long? = null,
    val completedAt: Long? = null,
    val leaseOwner: String = "",
    val leaseUntil: Long = 0L,
    /** Unique per claim; old workers cannot complete after a re-claim. */
    val leaseToken: String = "",
    val claimRevision: Long = 0L,
    val attemptCount: Int = 0,
    val enqueueAttempts: Int = 0,
    val maxAttempts: Int = HER_SLEEP_MAINT_MAX_ATTEMPTS,
    val lastError: String = "",
    val auditEvents: List<HerSleepMaintenanceAuditEvent> = emptyList(),
    val revision: Long = 0L
)

internal data class HerCharacterBodyState(
    val schemaVersion: Int = HER_BODY_SCHEMA_VERSION,
    val sleep: HerSleepPressureState = HerSleepPressureState(),
    val episodes: List<HerSleepEpisode> = emptyList(),
    val sleepMaintenance: List<HerSleepMaintenanceRequest> = emptyList(),
    val lastUpdatedAt: Long = 0L
)

internal enum class HerDesireDirection { APPROACH, AVOID }
internal enum class HerDesireStatus { ACTIVE, SATISFIED, COOLING, LET_GO, EXPIRED }

internal data class HerDesireEvidence(
    val id: String = newHerId("dev"),
    val sourceType: String = "",
    val sourceId: String = "",
    val scopeId: String = "",
    val observedAt: Long = 0L,
    val weight: Float = 1f,
    val fingerprint: String = ""
)

internal data class HerDesire(
    val id: String = newHerId("des"),
    val scopeId: String = "",
    val proposition: String = "",
    val normalizedKey: String = "",
    val direction: HerDesireDirection = HerDesireDirection.APPROACH,
    val intensity: Float = 0.3f,
    val status: HerDesireStatus = HerDesireStatus.ACTIVE,
    val evidence: List<HerDesireEvidence> = emptyList(),
    val activationCount: Int = 0,
    val reinforcementCount: Int = 0,
    val createdAt: Long = 0L,
    val lastActivatedAt: Long = 0L,
    val lastSatisfiedAt: Long? = null,
    val coolingUntil: Long? = null,
    val lastDecayAt: Long = 0L,
    val revision: Long = 0L
)

internal data class HerBoredomState(
    val scopeId: String = "",
    val level: Double = HER_BOREDOM_BASELINE,
    val engagement: Double = 0.5,
    val lastAdvancedAt: Long = 0L,
    val lastRelievedAt: Long = 0L,
    val revision: Long = 0L
)

internal data class HerNoveltyStimulus(
    val id: String = newHerId("nov"),
    val fingerprint: String = "",
    val sourceId: String = "",
    val sourceType: String = "",
    val at: Long = 0L,
    val novelty: Double = 0.0
)

internal data class HerNoveltyState(
    val scopeId: String = "",
    val level: Double = 0.2,
    val stimuli: List<HerNoveltyStimulus> = emptyList(),
    val lastAdvancedAt: Long = 0L,
    val revision: Long = 0L
)

internal data class HerIntention(
    val id: String = newHerId("intent"),
    val scopeId: String = "",
    val summary: String = "",
    val normalizedTopicKey: String = "",
    val sourceDesireId: String? = null,
    val sourceGoalId: String? = null,
    val sourceThreadId: String? = null,
    val evidenceIds: List<String> = emptyList(),
    val priority: Float = 0.5f,
    val motivationStrength: Float = 0.5f,
    val status: String = HER_INTENTION_STATUS_OPEN,
    val eligibleAfter: Long = 0L,
    val expiresAt: Long = 0L,
    val nextEvaluationAt: Long? = null,
    val deferralReason: String = "",
    val expirationReason: String = "",
    val linkedActionIntentId: String? = null,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
    val revision: Long = 0L
)

internal data class HerOutreachBudgetReservation(
    val reservationId: String = newHerId("resv"),
    val channel: String = HER_OUTREACH_CHANNEL_QQ_PRIVATE,
    val globalDayKey: String = "",
    val channelDayKey: String = "",
    val reservedAt: Long = 0L,
    val state: String = HER_BUDGET_RESERVED,
    val confirmedAt: Long? = null,
    val confirmedGlobalDayKey: String = "",
    val confirmedChannelDayKey: String = "",
    val releasedAt: Long? = null,
    val releaseReasonCode: String = ""
)

internal data class HerGlobalOutreachBudgetState(
    val globalOutreachDayKey: String = "",
    val globalDailyLimit: Int = 0,
    val globalOutreachCountToday: Int = 0,
    val globalReservedCountToday: Int = 0,
    val lastGlobalOutreachAt: Long? = null,
    val lastGlobalOutreachIntentId: String? = null,
    val globalCooldownUntil: Long? = null,
    val revision: Long = 0L
)

internal data class HerChannelBudgetState(
    val channel: String = HER_OUTREACH_CHANNEL_LOCAL_NOTIFICATION,
    val lastOutreachAt: Long? = null,
    val outreachDayKey: String = "",
    val outreachCountToday: Int = 0,
    val reservedCountToday: Int = 0,
    val dailyLimit: Int = 0,
    val lastOutreachIntentId: String? = null,
    val cooldownUntil: Long? = null,
    val attemptDayKey: String = "",
    val attemptCountToday: Int = 0,
    val retryDayKey: String = "",
    val retryCountToday: Int = 0,
    val revision: Long = 0L
)

internal data class HerActionDeliveryRef(
    val dispatchStartedAt: Long? = null,
    val transportEligibleAt: Long? = null,
    val externalMessageId: String? = null,
    val outboxId: String? = null,
    val localMessageId: String? = null
)

internal data class HerActionOutcome(
    val state: String = HER_OUTCOME_NONE,
    val openedAt: Long? = null,
    val replyDueAt: Long? = null,
    val respondedAt: Long? = null,
    val settledAt: Long? = null,
    val observedReplyMessageId: String? = null,
    val reasonCode: String = ""
)

internal data class HerUnknownAuditEvent(
    val event: String = "",
    val at: Long = 0L,
    val actor: String = "",
    val reasonCode: String = "",
    val revision: Long = 0L
)

internal data class HerUnknownGovernance(
    val since: Long = 0L,
    val retentionDeadlineAt: Long = 0L,
    val capacityState: String = HER_UNKNOWN_CAPACITY_NONE,
    val isolatedAt: Long? = null,
    val isolationReasonCode: String = "",
    val reviewState: String = HER_UNKNOWN_REVIEW_NONE,
    val reviewRequestedAt: Long? = null,
    val reviewStartedAt: Long? = null,
    val reviewFinishedAt: Long? = null,
    val reviewer: String? = null,
    val reviewReasonCode: String = "",
    val nextCheckAt: Long? = null,
    val checkCount: Int = 0,
    val audit: List<HerUnknownAuditEvent> = emptyList()
)

internal data class HerUnknownEvidence(
    val trustedSource: String = "",
    val externalMessageId: String? = null,
    val evidenceRef: String = "",
    val observedAt: Long = 0L,
    /** Identity binding: evidence must name the original Action/transport identity. */
    val relatedActionIntentId: String? = null,
    val relatedOutboxId: String? = null,
    val relatedLocalMessageId: String? = null,
    /** Original target/binding identity and adapter/session binding. */
    val relatedTargetId: String? = null,
    val sessionRef: String? = null,
    /** Authority-issued adapter identity and MAC; plain trustedSource strings are insufficient. */
    val receiptAdapterId: String? = null,
    val receiptHandle: String? = null
)

internal data class HerActionIntent(
    val id: String = newHerId("act"),
    val scopeId: String = "",
    val actionType: String = HER_ACTION_TYPE_OUTREACH_PRIVATE,
    val status: String = HER_ACTION_STATUS_PROPOSED,
    val deliveryState: String = HER_DELIVERY_NOT_SUBMITTED,
    val outcomeState: String = HER_OUTCOME_NONE,
    val sourceIntentionId: String? = null,
    val sourceDesireId: String? = null,
    val sourceGoalId: String? = null,
    val sourceThreadId: String? = null,
    val evidenceIds: List<String> = emptyList(),
    val targetKind: String = "",
    val targetBindingId: String = "",
    val targetChannel: String = "",
    val summary: String = "",
    val topicKey: String = "",
    val generatedContent: String = "",
    val generatedAt: Long? = null,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
    val dueAt: Long = 0L,
    val expiresAt: Long = 0L,
    val attemptCount: Int = 0,
    val retryCount: Int = 0,
    val idempotencyKey: String = "",
    val budgetReservation: HerOutreachBudgetReservation? = null,
    val delivery: HerActionDeliveryRef = HerActionDeliveryRef(),
    val outcome: HerActionOutcome = HerActionOutcome(),
    val unknownGovernance: HerUnknownGovernance? = null,
    val erasureAt: Long? = null,
    val cancelRequestedByErasure: Boolean = false,
    val errorCode: String = "",
    val revision: Long = 0L
)

internal data class HerActionHistoryEntry(
    val actionIntentId: String = "",
    val scopeId: String = "",
    val actionType: String = "",
    val finalStatus: String = "",
    val deliveryState: String = "",
    val outcomeState: String = "",
    val channel: String = "",
    val createdAt: Long = 0L,
    val finishedAt: Long = 0L,
    val reasonCode: String = "",
    val erasureAt: Long? = null,
    val unknownCapacityState: String = HER_UNKNOWN_CAPACITY_NONE,
    val unknownReviewState: String = HER_UNKNOWN_REVIEW_NONE,
    val unknownSince: Long? = null,
    val unknownIsolatedAt: Long? = null,
    val unknownArchivedAt: Long? = null,
    val budgetConfirmed: Boolean = false,
    val outboxId: String = "",
    val receiptRef: String = ""
)

internal enum class HerBehaviorMigrationState { FRESH, LEGACY_OFF, LEGACY_ON_PENDING_CONFIRMATION, CONFIRMED, DECLINED }

internal data class HerBehaviorScopeSchedulerState(
    val scopeId: String = "",
    val activeIntentId: String? = null,
    val lastGenerationAt: Long = 0L,
    val generationDayKey: String = "",
    val generationCountToday: Int = 0,
    val localNotificationBudget: HerChannelBudgetState = HerChannelBudgetState(HER_OUTREACH_CHANNEL_LOCAL_NOTIFICATION),
    val qqPrivateBudget: HerChannelBudgetState = HerChannelBudgetState(HER_OUTREACH_CHANNEL_QQ_PRIVATE),
    val restUntil: Long? = null,
    val revision: Long = 0L
)

internal data class HerBehaviorRefusalEvent(
    val id: String = newHerId("refuse"),
    val scopeId: String = "",
    val event: String = "refusal",
    val at: Long = 0L,
    val actor: String = "",
    val source: String = "",
    val reason: String = "",
    val policyRevision: Long = 0L,
    val affectedActionIds: List<String> = emptyList()
)

internal data class HerBehaviorScopeState(
    val scopeId: String = "",
    val policyOutreachOptOut: Boolean = false,
    val policyRevision: Long = 0L,
    val lastRefusalAt: Long? = null,
    val lastRefusalSource: String = "",
    val lastRefusalReason: String = "",
    val lastRefusedBy: String = "",
    val lastRestoredAt: Long? = null,
    val lastRestoredBy: String = "",
    val refusalEvents: List<HerBehaviorRefusalEvent> = emptyList(),
    val scheduler: HerBehaviorScopeSchedulerState = HerBehaviorScopeSchedulerState(),
    val inputRevision: Long = 0L,
    val revision: Long = 0L
)

internal data class HerBehaviorSchedulerState(
    val lastTickAt: Long = 0L,
    val nextWakeAt: Long? = null,
    val revision: Long = 0L
)

internal data class HerBehaviorState(
    val schemaVersion: Int = HER_BEHAVIOR_SCHEMA_VERSION,
    val migrationState: HerBehaviorMigrationState = HerBehaviorMigrationState.FRESH,
    val roleGlobalOutreachBudget: HerGlobalOutreachBudgetState = HerGlobalOutreachBudgetState(),
    val scopes: Map<String, HerBehaviorScopeState> = emptyMap(),
    val intents: Map<String, HerActionIntent> = emptyMap(),
    val history: List<HerActionHistoryEntry> = emptyList(),
    val scheduler: HerBehaviorSchedulerState = HerBehaviorSchedulerState()
)

internal data class HerMotivationCursor(
    val scopeId: String = "",
    val lastMessageAt: Long = 0L,
    val lastMessageId: String? = null,
    val processedEventKeys: List<String> = emptyList()
)

internal data class HerMotivationState(
    val schemaVersion: Int = HER_MOTIVATION_SCHEMA_VERSION,
    val desires: List<HerDesire> = emptyList(),
    val boredom: Map<String, HerBoredomState> = emptyMap(),
    val novelty: Map<String, HerNoveltyState> = emptyMap(),
    val intentions: List<HerIntention> = emptyList(),
    val cursors: Map<String, HerMotivationCursor> = emptyMap(),
    val lastDriveFrame: HerDriveFrame? = null,
    val lastAdvancedAt: Long = 0L
)

internal data class HerDriveCandidate(
    val actionType: String = "",
    val score: Float = 0f,
    val reasonCode: String = "",
    val sourceIds: List<String> = emptyList(),
    val allowed: Boolean = true,
    val blockedReason: String = "",
    val requiresModel: Boolean = false
)

internal data class HerDriveFrame(
    val scopeId: String = "",
    val primary: String = "",
    val desirePull: Float = 0f,
    val boredomPull: Float = 0f,
    val noveltyPull: Float = 0f,
    val sleepPressure: Float = 0f,
    val energyModulation: Float = 1f,
    val stressModulation: Float = 1f,
    val candidates: List<HerDriveCandidate> = emptyList(),
    val constraints: List<String> = emptyList(),
    val sourceIds: List<String> = emptyList(),
    val computedAt: Long = 0L,
    val revision: Long = 0L
)

internal data class HerMotivationAdvanceResult(
    val state: HerState,
    val desireCreated: Int = 0,
    val desireReinforced: Int = 0,
    val intentionCreated: Int = 0,
    val actionCreated: Int = 0,
    val internalActionCreated: Int = 0,
    val actionId: String? = null,
    val driveFrame: HerDriveFrame? = null
)

internal enum class HerChatMessageDeliveryStatus {
    NORMAL, PENDING_SEND, SENDING_UNCONFIRMED, UNKNOWN, SENT, FAILED, CANCELLED, ERASED
}

internal fun herSleepPressureAt(
    pressure: Double,
    mode: HerSleepMode,
    deltaMs: Long,
    tauWakeMs: Long = HER_SLEEP_TAU_WAKE_MS,
    tauSleepMs: Long = HER_SLEEP_TAU_SLEEP_MS
): Double {
    val p0 = pressure.coerceIn(0.0, 1.0)
    if (deltaMs <= 0L) return p0
    val delta = deltaMs.coerceAtMost(HER_SLEEP_MAX_STEP_MS)
    val result = if (mode == HerSleepMode.AWAKE) {
        1.0 - (1.0 - p0) * exp(-delta.toDouble() / tauWakeMs.toDouble())
    } else {
        p0 * exp(-delta.toDouble() / tauSleepMs.toDouble())
    }
    return result.coerceIn(0.0, 1.0)
}

internal sealed interface HerBehaviorDispatchGate {
    data object NotManaged : HerBehaviorDispatchGate
    data object Started : HerBehaviorDispatchGate
    data class Deferred(val result: HerStateCommitResult, val nextAt: Long) : HerBehaviorDispatchGate
    data class Denied(val result: HerStateCommitResult, val reason: String) : HerBehaviorDispatchGate
}
