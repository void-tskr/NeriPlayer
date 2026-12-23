package com.dsh.unzip.ui.her

/**
 * Prologue 1.7.0 Lianxi-inspired emotion / neurochem / psyche / self models.
 *
 * Mechanism reference: dafeiyu1342/lianxi commit c2e5126e4c595a6ed6d939630ee5cdfd7b2bd78c
 * (engine/src/emotion, engine/src/self/self.js, engine/src/loop/sleep.js).
 * This is an independent Kotlin implementation adapted to Prologue's
 * StateCoordinator, Scope isolation, erasure and Sleep orchestration. It does not
 * copy JavaScript code or introduce Lianxi's Node runtime / timers / host.
 * Simulation values are role-behaviour parameters, never claims of real physiology.
 */

internal const val HER_COGNITION_SCHEMA_VERSION = 3
internal const val HER_COGNITION_DISCLAIMER = "role_simulation_only"
internal const val HER_PROVENANCE_SCHEMA_VERSION = 1

internal const val HER_PROV_MESSAGE = "MESSAGE"
internal const val HER_PROV_MEMORY = "MEMORY"
internal const val HER_PROV_EVENT = "EVENT"
internal const val HER_PROV_REFLECTION = "REFLECTION"

internal const val HER_PROV_EMOTION_LINK = "EMOTION_LINK"
internal const val HER_PROV_RUMINATION = "RUMINATION"
internal const val HER_PROV_CARE = "CARE"
internal const val HER_PROV_HABIT = "HABIT"
internal const val HER_PROV_PREDICTION = "PREDICTION"
internal const val HER_PROV_CONFLICT = "CONFLICT"
internal const val HER_PROV_AGENCY = "AGENCY"
internal const val HER_PROV_AGENCY_LOG = "AGENCY_LOG"
internal const val HER_PROV_KNOWLEDGE = "KNOWLEDGE"
internal const val HER_PROV_CALIBRATION = "CALIBRATION"
internal const val HER_PROV_USED_ACT = "USED_ACT"
internal const val HER_PROV_INNER_INTEREST = "INNER_INTEREST"
internal const val HER_PROV_INNER_BELIEF = "INNER_BELIEF"
internal const val HER_PROV_INNER_GOAL = "INNER_GOAL"
internal const val HER_PROV_INNER_THREAD = "INNER_THREAD"
internal const val HER_PROV_INNER_LINK = "INNER_LINK"
internal const val HER_PROV_INNER_PROPOSAL = "INNER_PROPOSAL"

internal data class HerCognitionState(
    val schemaVersion: Int = HER_COGNITION_SCHEMA_VERSION,
    /** Character-level state with no private source IDs, private text or Scope data. */
    val global: HerCognitionGlobalState = HerCognitionGlobalState(),
    /** Authoritative per-Scope internal state; never read across Scope authorization. */
    val scopes: Map<String, HerCognitionScopeState> = emptyMap()
)

/**
 * CharacterGlobal intentionally contains no user/Scope-derived history. It is the
 * non-private role baseline shared by projections; everything learned from actual
 * conversations lives in [HerCognitionScopeState].
 */
internal data class HerCognitionGlobalState(
    val schemaVersion: Int = HER_COGNITION_SCHEMA_VERSION,
    val disclaimer: String = HER_COGNITION_DISCLAIMER,
    val neutralBaseline: Boolean = true
)

internal data class HerCognitionScopeState(
    val scopeId: String = "",
    val emotion: HerEmotionState = HerEmotionState(),
    val neurochem: HerNeurochemState = HerNeurochemState(),
    val psyche: HerPsycheState = HerPsycheState(),
    val selfModel: HerSelfModelState = HerSelfModelState(),
    /** Emotion experiences bound to real message / memory / event IDs. */
    val memoryLinks: List<HerEmotionMemoryLink> = emptyList(),
    /** 1.7.0-precise: per-source evidence for recoverable derived state. */
    val provenance: HerCognitionProvenance = HerCognitionProvenance(),
    /** 1.7.1 Scope-local inner world cognition; never shared in global baseline. */
    val innerWorld: HerInnerWorldState = HerInnerWorldState(),
    /** Idempotent input-processed keys, bounded; survives process restart. */
    val processedEvents: List<String> = emptyList(),
    val lastSleepAt: Long? = null,
    val updatedAt: Long = 0L
)

internal data class HerEmotionState(
    val dims: Map<String, Float> = emptyMap(),
    val fastDims: Map<String, Float> = emptyMap(),
    val mood: Float = 0f,
    /** Long-term base mood variable; moodBase = drift * driftGain clamped. */
    val drift: Float = 0f,
    val pent: Map<String, Float> = emptyMap(),
    /** Important-event slow-fade stake by emotion. */
    val stake: Map<String, Float> = emptyMap(),
    val freshWindowOpenedAt: Long? = null,
    val ruminationId: String? = null,
    val ruminationLoad: Float = 0f,
    /** Legacy mood was only a low-confidence initial estimate, never fabricated history. */
    val legacyInitialized: Boolean = false,
    val legacyConfidence: Float = 0f,
    val lastTickAt: Long = 0L
)

internal data class HerNeurochemState(
    val transmitters: Map<String, Float> = mapOf(
        HER_CHEM_DA to 0.5f, HER_CHEM_NE to 0.5f,
        HER_CHEM_ACH to 0.5f, HER_CHEM_HT to 0.5f
    ),
    val hormones: Map<String, Float> = mapOf(
        HER_CHEM_CORTISOL to 0.2f, HER_CHEM_OXYTOCIN to 0.3f
    ),
    val tones: Map<String, Float> = mapOf(
        HER_CHEM_DA to 0.5f, HER_CHEM_NE to 0.5f,
        HER_CHEM_ACH to 0.5f, HER_CHEM_HT to 0.5f,
        HER_CHEM_CORTISOL to 0.2f, HER_CHEM_OXYTOCIN to 0.3f
    ),
    val fatigueUp: Map<String, Float> = emptyMap(),
    val fatigueDown: Map<String, Float> = emptyMap(),
    val lastTickAt: Long = 0L
)

internal data class HerCareItem(
    val text: String = "",
    val weight: Float = 0.5f,
    val valence: Float = 0f,
    val count: Int = 0,
    val at: Long = 0L
)

internal data class HerHabitState(
    val n: Float = 0f,
    val s: Float = 0f,
    val at: Long = 0L,
    val direction: Int = 0,
    val burst: Float = 0f,
    val peak: Float = 0f,
    val otherDirection: Int = 0,
    val otherBurst: Float = 0f,
    val otherPeak: Float = 0f,
    val otherAt: Long = 0L
)

/** One concrete, verifiable source identity (no inference from text). */
internal data class HerCognitionSourceRef(
    val kind: String = "",
    val id: String = ""
)

internal data class HerCognitionSourceDraft(
    val sourceKey: String = "",
    val anchors: List<HerCognitionSourceRef> = emptyList()
)

/**
 * One contribution to one derived target from one independent source key.
 * `anchors` are concrete message/memory/event IDs; deleting any anchor of a
 * direct contribution invalidates that contribution. `dependsOn` supports
 * cascades such as Prediction -> Conflict or Prediction -> Calibration and is
 * re-evaluated after direct source contributions are updated.
 */
internal data class HerCognitionEvidence(
    val id: String = newHerId("cev"),
    val targetType: String = "",
    val targetId: String = "",
    val sourceKey: String = "",
    val anchors: List<HerCognitionSourceRef> = emptyList(),
    /** false = legacy/unattributed downgrade path; never treated as precise. */
    val verified: Boolean = true,
    val contribution: Map<String, Float> = emptyMap(),
    val text: String = "",
    val dependsOn: List<String> = emptyList(),
    val recordedAt: Long = 0L
)

internal data class HerCognitionErasureAudit(
    val id: String = newHerId("cerase"),
    val tombstoneId: String = "",
    /** PRECISE / PRECISE_WITH_DOWNGRADE / LEGACY_FALLBACK */
    val mode: String = "PRECISE",
    val preciseRemoved: Int = 0,
    val recomputed: Int = 0,
    val downgradedCleared: Int = 0,
    val removedByType: Map<String, Int> = emptyMap(),
    val recomputedByType: Map<String, Int> = emptyMap(),
    val at: Long = 0L
)

internal data class HerCognitionProvenance(
    val schemaVersion: Int = HER_PROVENANCE_SCHEMA_VERSION,
    val evidence: List<HerCognitionEvidence> = emptyList(),
    /** Target keys that existed before provenance tracking; kept until audited downgrade. */
    val legacyUnverifiedTargets: List<String> = emptyList(),
    /**
     * Targets whose complete source history no longer fits in the bounded evidence
     * store. They are explicitly incomplete: a later Scope-local ERASURE must
     * conservatively downgrade/clear them instead of claiming precise deletion.
     * "*" is a bounded scope-wide sentinel when even target keys cannot be kept.
     */
    val incompleteTargets: List<String> = emptyList(),
    /**
     * Newly evicted targets awaiting aggregate reconciliation. Reconcile processing
     * removes evicted contributions from their target state exactly once, then
     * clears this pending list while retaining [incompleteTargets] for erasure.
     */
    val pendingIncompleteTargets: List<String> = emptyList(),
    val erasureAudits: List<HerCognitionErasureAudit> = emptyList()
)

internal data class HerPsycheState(
    val cares: List<HerCareItem> = emptyList(),
    val habits: Map<String, HerHabitState> = emptyMap(),
    val usedActs: Map<String, Int> = emptyMap(),
    val chatDays: List<String> = emptyList(),
    val turns: Int = 0,
    val reframeSkill: Float = 0f,
    val lastTickAt: Long = 0L
)

internal data class HerAgencyBelief(
    val name: String = "",
    val label: String = "",
    val expected: Float = 0.5f,
    val count: Int = 0,
    val hit: Int = 0
)

internal data class HerAgencyLogEntry(
    val text: String = "",
    val at: Long = 0L,
    val id: String = ""
)

internal data class HerNeedsState(
    val contactLevel: Float = 0f,
    val contactAt: Long = 0L,
    val understoodLevel: Float = 0f,
    val novelty: Float = 0f,
    val noveltyAt: Long = 0L,
    val setpoints: Map<String, Float> = emptyMap(),
    val lastOffsets: Map<String, Float> = emptyMap(),
    val lastNeedsAt: Long = 0L
)

internal data class HerKnowledgeCalibration(
    val bias: Float = 0f,
    val count: Int = 0,
    val right: Int = 0,
    val lastText: String = "",
    val lastFok: Float = 0f,
    val lastGot: Boolean = false,
    val lastAt: Long = 0L
)

internal data class HerSelfPrediction(
    val id: String = "",
    val kind: String = "",
    val text: String = "",
    val emotion: String? = null,
    val yes: Boolean = true,
    val sure: Float = 0.5f,
    val signal: Float = 0.5f,
    val calibrated: Boolean = false,
    val at: Long = 0L,
    val due: Long = 0L,
    val done: String? = null,
    val checkedAt: Long? = null,
    val say: String = ""
)

internal data class HerCalibrationCount(
    val count: Int = 0,
    val hit: Int = 0
)

internal data class HerCognitiveConflict(
    val label: String = "",
    val pull: Float = 0f,
    val at: Long = 0L,
    val advancedAt: Long = 0L,
    val reflected: Boolean = false,
    val settled: Int = 0,
    val id: String = ""
)

internal data class HerSelfModelState(
    val agency: Map<String, HerAgencyBelief> = emptyMap(),
    val agencyLog: List<HerAgencyLogEntry> = emptyList(),
    val needs: HerNeedsState = HerNeedsState(),
    val knowledge: HerKnowledgeCalibration = HerKnowledgeCalibration(),
    val predictions: List<HerSelfPrediction> = emptyList(),
    val nextPredictionId: Int = 0,
    val calibration: Map<String, HerCalibrationCount> = emptyMap(),
    val conflicts: List<HerCognitiveConflict> = emptyList(),
    val lastTickAt: Long = 0L
)

internal data class HerEmotionMemoryLink(
    val id: String = newHerId("emlink"),
    val scopeId: String = "",
    val sourceMessageId: String? = null,
    val memoryIds: List<String> = emptyList(),
    val eventIds: List<String> = emptyList(),
    /** Original emotion intensity per dimension recorded with the experience. */
    val dims: Map<String, Float> = emptyMap(),
    val intensity: Float = 0f,
    val confidence: Float = 1f,
    val recallCount: Int = 0,
    val lastRecalledAt: Long? = null,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L
)

internal data class HerCognitiveAppraisal(
    val feelings: Map<String, Float> = emptyMap(),
    val userFeels: Map<String, Float> = emptyMap(),
    val about: String = "",
    val hold: Boolean = false,
    val cues: List<String> = emptyList(),
    val source: String = "rule"
)

internal data class HerNeurochemEffects(
    val wanting: Float = 1f,
    val neSelect: Float = 0f,
    val novelBias: Float = 1f,
    val ruminationRisk: Float = 0f,
    val tolerance: Float = 1f,
    val stress: Float = 0f,
    val bonding: Float = 1f
)

/** DerivedProjection: computed temporarily from one authorized Scope; never written to state. */
internal data class HerCognitionProjection(
    val scopeId: String,
    val valence: Float,
    val arousal: Float,
    val energy: Float,
    val mood: Float,
    val moodLabel: String,
    val dominantEmotions: Map<String, Float>,
    val neurochemEffects: HerNeurochemEffects,
    val emotionSummary: String,
    val promptSummary: String,
    val derived: Boolean = true
)

internal data class HerCognitionTrace(
    val mood: Float = 0f,
    val valence: Float = 0f,
    val arousal: Float = 0f,
    val emotions: Map<String, Float> = emptyMap(),
    val appraisalSource: String = "",
    val fallback: Boolean = false,
    val reevokedMemoryIds: List<String> = emptyList(),
    val summary: String = ""
)

// Simulation parameter names (never presented as real physiology measurements).
internal const val HER_CHEM_DA = "da"
internal const val HER_CHEM_NE = "ne"
internal const val HER_CHEM_ACH = "ach"
internal const val HER_CHEM_HT = "ht"
internal const val HER_CHEM_CORTISOL = "cortisol"
internal const val HER_CHEM_OXYTOCIN = "oxytocin"
