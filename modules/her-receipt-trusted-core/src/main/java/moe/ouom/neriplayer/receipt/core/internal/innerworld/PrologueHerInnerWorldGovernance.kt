package moe.ouom.neriplayer.receipt.core.internal.innerworld

import com.dsh.unzip.ui.her.*

/**
 * Local governance for 1.7.1 Inner World proposals. Model/UI output is only a
 * proposal; no caller may write HerInnerWorldState without these checks and the
 * StateCoordinator transaction.
 */
internal object PrologueHerInnerWorldGovernance {
    internal sealed interface Validation {
        data class Valid(val proposal: HerInnerWorldProposal) : Validation
        data class AlreadyApplied(val proposal: HerInnerWorldProposal) : Validation
        data class Rejected(val reason: String) : Validation
    }

    private fun validSource(state: HerState, scopeId: String, ref: HerCognitionSourceRef): Boolean =
        when (ref.kind) {
            HER_PROV_MEMORY -> state.memories.any {
                it.id == ref.id && it.scopeId == scopeId && it.revokedAt == null &&
                    it.supersededBy.isNullOrBlank() && it.lifecycle != HER_MEMORY_LIFECYCLE_REVOKED &&
                    it.lifecycle != HER_MEMORY_LIFECYCLE_EXPIRED
            }
            HER_PROV_EVENT -> state.events.any {
                it.id == ref.id && it.scopeId == scopeId && isUsableEvidenceEvent(it)
            }
            HER_PROV_MESSAGE -> state.messages.any {
                it.id == ref.id && it.scopeId == scopeId && it.content.trim().isNotEmpty() &&
                    it.content != "[已删除]" && it.provenanceStatus != HER_PROVENANCE_QUARANTINED
            }
            HER_PROV_REFLECTION -> state.reflections.any { it.id == ref.id && it.scopeId == scopeId }
            else -> false
        }

    internal fun validEvidence(
        state: HerState, scopeId: String, refs: List<HerCognitionSourceRef>
    ): List<HerCognitionSourceRef> = refs
        .filter { it.kind.isNotBlank() && it.id.isNotBlank() }
        .filter { validSource(state, scopeId, it) }
        .distinct()

    private val allowedChangeKeys: Map<String, Set<String>> = mapOf(
        HER_INNER_TYPE_INTEREST to setOf(
            HER_INNER_CHANGE_TOPIC, HER_INNER_CHANGE_DESCRIPTION, HER_INNER_CHANGE_STRENGTH,
            HER_INNER_CHANGE_CURIOSITY, HER_INNER_CHANGE_VALENCE, HER_INNER_CHANGE_RELATED_INTEREST_IDS
        ),
        HER_INNER_TYPE_BELIEF to setOf(
            "subject", HER_INNER_CHANGE_PROPOSITION, HER_INNER_CHANGE_CATEGORY, HER_INNER_CHANGE_CONFIDENCE,
            HER_INNER_CHANGE_DESCRIPTION
        ),
        HER_INNER_TYPE_GOAL to setOf(
            HER_INNER_CHANGE_TITLE, HER_INNER_CHANGE_DESCRIPTION, HER_INNER_CHANGE_ORIGIN,
            HER_INNER_CHANGE_MOTIVATION, HER_INNER_CHANGE_PRIORITY, HER_INNER_CHANGE_PROGRESS,
            HER_INNER_CHANGE_DEADLINE, HER_INNER_CHANGE_RELATED_INTEREST_IDS,
            HER_INNER_CHANGE_RELATED_BELIEF_IDS, HER_INNER_CHANGE_RELATED_THREAD_IDS
        ),
        HER_INNER_TYPE_OPEN_THREAD to setOf(HER_INNER_CHANGE_TITLE, HER_INNER_CHANGE_DESCRIPTION, HER_INNER_CHANGE_IMPORTANCE),
        HER_INNER_TYPE_WORLD_LINK to setOf(
            HER_INNER_CHANGE_SOURCE_TYPE, HER_INNER_CHANGE_SOURCE_ID, HER_INNER_CHANGE_TARGET_TYPE,
            HER_INNER_CHANGE_TARGET_ID, HER_INNER_CHANGE_RELATION, HER_INNER_CHANGE_STRENGTH,
            HER_INNER_CHANGE_CONFIDENCE
        )
    )

    private fun numeric(v: String?): Float? = v?.toFloatOrNull()?.takeIf { it.isFinite() }

    private fun changeError(targetType: String, op: HerInnerWorldProposalOperation, ch: Map<String, String>): String? {
        if (ch.size > HER_INNER_WORLD_MAX_CHANGE_KEYS) return "too many change fields"
        val allowed = allowedChangeKeys[targetType] ?: return "unknown target type"
        if (ch.keys.any { it !in allowed }) return "change field not allowed"
        if (ch.values.any { it.length > HER_INNER_WORLD_MAX_CHANGE_VALUE }) return "change value too long"
        val allNumeric = listOf(
            HER_INNER_CHANGE_STRENGTH, HER_INNER_CHANGE_CURIOSITY, HER_INNER_CHANGE_VALENCE,
            HER_INNER_CHANGE_CONFIDENCE, HER_INNER_CHANGE_PRIORITY, HER_INNER_CHANGE_PROGRESS,
            HER_INNER_CHANGE_IMPORTANCE
        )
        for (key in allNumeric) if (ch.containsKey(key) && numeric(ch[key]) == null) return "invalid number: $key"
        if (ch.containsKey(HER_INNER_CHANGE_STRENGTH) && numeric(ch[HER_INNER_CHANGE_STRENGTH])!! !in 0f..1f) return "strength out of range"
        if (ch.containsKey(HER_INNER_CHANGE_CURIOSITY) && numeric(ch[HER_INNER_CHANGE_CURIOSITY])!! !in 0f..1f) return "curiosity out of range"
        if (ch.containsKey(HER_INNER_CHANGE_VALENCE) && numeric(ch[HER_INNER_CHANGE_VALENCE])!! !in -1f..1f) return "valence out of range"
        if (ch.containsKey(HER_INNER_CHANGE_CONFIDENCE) && numeric(ch[HER_INNER_CHANGE_CONFIDENCE])!! !in 0f..1f) return "confidence out of range"
        if (ch.containsKey(HER_INNER_CHANGE_PRIORITY) && numeric(ch[HER_INNER_CHANGE_PRIORITY])!! !in 0f..1f) return "priority out of range"
        if (ch.containsKey(HER_INNER_CHANGE_PROGRESS) && numeric(ch[HER_INNER_CHANGE_PROGRESS])!! !in 0f..1f) return "progress out of range"
        if (ch.containsKey(HER_INNER_CHANGE_IMPORTANCE) && numeric(ch[HER_INNER_CHANGE_IMPORTANCE])!! !in 0f..1f) return "importance out of range"
        if (ch.containsKey(HER_INNER_CHANGE_DEADLINE) && ch[HER_INNER_CHANGE_DEADLINE]!!.toLongOrNull() == null) return "invalid deadline"
        if (ch.containsKey(HER_INNER_CHANGE_CATEGORY) && HerInnerWorldCategory.from(ch[HER_INNER_CHANGE_CATEGORY].orEmpty()) == null) return "unknown belief category"
        if (targetType == HER_INNER_TYPE_WORLD_LINK && op == HerInnerWorldProposalOperation.CREATE) {
            if (HerInnerWorldRelationType.from(ch[HER_INNER_CHANGE_RELATION].orEmpty()) == null) return "unknown relation type"
        }
        return null
    }

    private fun endpoints(world: HerInnerWorldState, type: String, id: String): Boolean = when (type) {
        HER_INNER_TYPE_INTEREST -> world.interests.any { it.id == id }
        HER_INNER_TYPE_BELIEF -> world.beliefs.any { it.id == id }
        HER_INNER_TYPE_GOAL -> world.goals.any { it.id == id }
        HER_INNER_TYPE_OPEN_THREAD -> world.openThreads.any { it.id == id }
        else -> false
    }

    private fun allowedOperation(targetType: String, operation: HerInnerWorldProposalOperation): Boolean = when (targetType) {
        HER_INNER_TYPE_INTEREST -> operation in setOf(
            HerInnerWorldProposalOperation.CREATE, HerInnerWorldProposalOperation.REINFORCE,
            HerInnerWorldProposalOperation.UPDATE, HerInnerWorldProposalOperation.ARCHIVE,
            HerInnerWorldProposalOperation.RESUME, HerInnerWorldProposalOperation.REVOKE
        )
        HER_INNER_TYPE_BELIEF -> operation in setOf(
            HerInnerWorldProposalOperation.CREATE, HerInnerWorldProposalOperation.REINFORCE,
            HerInnerWorldProposalOperation.UPDATE, HerInnerWorldProposalOperation.REVOKE
        )
        HER_INNER_TYPE_GOAL -> operation in setOf(
            HerInnerWorldProposalOperation.CREATE, HerInnerWorldProposalOperation.UPDATE,
            HerInnerWorldProposalOperation.PAUSE, HerInnerWorldProposalOperation.RESUME,
            HerInnerWorldProposalOperation.COMPLETE, HerInnerWorldProposalOperation.ABANDON,
            HerInnerWorldProposalOperation.ARCHIVE
        )
        HER_INNER_TYPE_OPEN_THREAD -> operation in setOf(
            HerInnerWorldProposalOperation.CREATE, HerInnerWorldProposalOperation.UPDATE,
            HerInnerWorldProposalOperation.PAUSE, HerInnerWorldProposalOperation.RESUME,
            HerInnerWorldProposalOperation.RESOLVE, HerInnerWorldProposalOperation.ABANDON
        )
        HER_INNER_TYPE_WORLD_LINK -> operation in setOf(
            HerInnerWorldProposalOperation.CREATE, HerInnerWorldProposalOperation.CONFIRM,
            HerInnerWorldProposalOperation.REINFORCE, HerInnerWorldProposalOperation.WEAKEN,
            HerInnerWorldProposalOperation.REVOKE
        )
        else -> false
    }

    internal fun validate(
        state: HerState, scopeId: String, raw: HerInnerWorldProposal, now: Long
    ): Validation {
        if (scopeId.isBlank() || scopeId == HER_SCOPE_UNRESOLVED) return Validation.Rejected("invalid scope")
        if (raw.scopeId.isNotBlank() && raw.scopeId.trim() != scopeId) return Validation.Rejected("proposal scope mismatch")
        val world = state.cognition.scopes[scopeId]?.innerWorld ?: PrologueHerInnerWorldEngine.empty(scopeId)
        val existing = raw.id.takeIf { it.isNotBlank() }?.let { id -> world.proposals.firstOrNull { it.id == id } }
        if (existing?.status == HerInnerWorldProposalStatus.APPLIED) return Validation.AlreadyApplied(existing)
        val type = raw.targetType.trim()
        if (!allowedOperation(type, raw.operation)) return Validation.Rejected("operation not allowed for target")
        val evidence = validEvidence(state, scopeId, raw.evidenceIds)
        if (evidence.isEmpty()) return Validation.Rejected("no valid same-Scope evidence")
        if (!raw.confidence.isFinite() || raw.confidence !in 0f..1f) return Validation.Rejected("confidence out of range")
        val ch = raw.proposedChanges
        changeError(type, raw.operation, ch)?.let { return Validation.Rejected(it) }
        val targetId: String
        if (raw.operation == HerInnerWorldProposalOperation.CREATE) {
            if (type == HER_INNER_TYPE_WORLD_LINK) {
                val st = ch[HER_INNER_CHANGE_SOURCE_TYPE].orEmpty()
                val si = ch[HER_INNER_CHANGE_SOURCE_ID].orEmpty()
                val tt = ch[HER_INNER_CHANGE_TARGET_TYPE].orEmpty()
                val ti = ch[HER_INNER_CHANGE_TARGET_ID].orEmpty()
                if (!endpoints(world, st, si) || !endpoints(world, tt, ti)) return Validation.Rejected("link endpoint missing in scope")
                if (st == tt && si == ti) return Validation.Rejected("self link rejected")
                val relation = HerInnerWorldRelationType.from(ch[HER_INNER_CHANGE_RELATION].orEmpty())
                    ?: return Validation.Rejected("unknown relation type")
                if (world.worldLinks.any { it.sourceType == st && it.sourceId == si && it.targetType == tt && it.targetId == ti && it.relationType == relation && it.status != HerWorldLinkStatus.INVALID }) {
                    return Validation.Rejected("duplicate relation")
                }
            } else {
                val duplicate = when (type) {
                    HER_INNER_TYPE_INTEREST -> world.interests.any {
                        it.status != HerInterestStatus.ARCHIVED &&
                            it.topic.trim().equals(ch[HER_INNER_CHANGE_TOPIC].orEmpty().trim(), ignoreCase = true)
                    }
                    HER_INNER_TYPE_BELIEF -> world.beliefs.any {
                        it.status !in setOf(HerBeliefStatus.INVALID, HerBeliefStatus.SUPERSEDED) &&
                            it.proposition.trim().equals(ch[HER_INNER_CHANGE_PROPOSITION].orEmpty().trim(), ignoreCase = true)
                    }
                    HER_INNER_TYPE_OPEN_THREAD -> world.openThreads.any {
                        it.status in setOf(HerOpenThreadStatus.OPEN, HerOpenThreadStatus.WAITING) &&
                            it.title.trim().equals(ch[HER_INNER_CHANGE_TITLE].orEmpty().trim(), ignoreCase = true)
                    }
                    else -> false
                }
                if (duplicate) return Validation.Rejected("similar object already exists in scope")
                val required = when (type) {
                    HER_INNER_TYPE_INTEREST -> HER_INNER_CHANGE_TOPIC
                    HER_INNER_TYPE_BELIEF -> HER_INNER_CHANGE_PROPOSITION
                    HER_INNER_TYPE_GOAL, HER_INNER_TYPE_OPEN_THREAD -> HER_INNER_CHANGE_TITLE
                    else -> return Validation.Rejected("unknown target type")
                }
                if (ch[required].orEmpty().trim().isBlank()) return Validation.Rejected("missing required field: $required")
            }
            targetId = raw.targetId?.trim()?.takeIf { it.isNotBlank() } ?: newHerId("iw")
            if (type != HER_INNER_TYPE_WORLD_LINK && endpoints(world, type, targetId)) return Validation.Rejected("target already exists")
            if (type == HER_INNER_TYPE_WORLD_LINK && world.worldLinks.any { it.id == targetId }) return Validation.Rejected("link already exists")
        } else {
            targetId = raw.targetId?.trim().orEmpty()
            if (targetId.isBlank()) return Validation.Rejected("missing target id")
            val objExists = when (type) {
                HER_INNER_TYPE_WORLD_LINK -> world.worldLinks.any { it.id == targetId && it.status != HerWorldLinkStatus.INVALID }
                else -> endpoints(world, type, targetId)
            }
            if (!objExists) return Validation.Rejected("target missing in scope")
            when (type) {
                HER_INNER_TYPE_INTEREST -> {
                    val status = world.interests.first { it.id == targetId }.status
                    if (raw.operation == HerInnerWorldProposalOperation.RESUME && status !in setOf(HerInterestStatus.DORMANT, HerInterestStatus.CANDIDATE)) return Validation.Rejected("interest not resumable")
                    if (raw.operation == HerInnerWorldProposalOperation.REINFORCE && status == HerInterestStatus.ARCHIVED) return Validation.Rejected("archived interest cannot be reinforced")
                }
                HER_INNER_TYPE_GOAL -> {
                    val status = world.goals.first { it.id == targetId }.status
                    val ok = when (raw.operation) {
                        HerInnerWorldProposalOperation.UPDATE -> status in setOf(HerGoalStatus.PROPOSED, HerGoalStatus.ACTIVE, HerGoalStatus.PAUSED)
                        HerInnerWorldProposalOperation.PAUSE -> status in setOf(HerGoalStatus.PROPOSED, HerGoalStatus.ACTIVE)
                        HerInnerWorldProposalOperation.RESUME -> status == HerGoalStatus.PAUSED
                        HerInnerWorldProposalOperation.COMPLETE -> status in setOf(HerGoalStatus.PROPOSED, HerGoalStatus.ACTIVE, HerGoalStatus.PAUSED)
                        HerInnerWorldProposalOperation.ABANDON -> status in setOf(HerGoalStatus.PROPOSED, HerGoalStatus.ACTIVE, HerGoalStatus.PAUSED)
                        HerInnerWorldProposalOperation.ARCHIVE -> status in setOf(HerGoalStatus.COMPLETED, HerGoalStatus.ABANDONED, HerGoalStatus.EXPIRED, HerGoalStatus.FAILED)
                        else -> false
                    }
                    if (!ok) return Validation.Rejected("illegal goal transition")
                }
                HER_INNER_TYPE_OPEN_THREAD -> {
                    val status = world.openThreads.first { it.id == targetId }.status
                    val ok = when (raw.operation) {
                        HerInnerWorldProposalOperation.UPDATE -> status in setOf(HerOpenThreadStatus.OPEN, HerOpenThreadStatus.WAITING)
                        HerInnerWorldProposalOperation.PAUSE -> status == HerOpenThreadStatus.OPEN
                        HerInnerWorldProposalOperation.RESUME -> status == HerOpenThreadStatus.WAITING
                        HerInnerWorldProposalOperation.RESOLVE -> status in setOf(HerOpenThreadStatus.OPEN, HerOpenThreadStatus.WAITING)
                        HerInnerWorldProposalOperation.ABANDON -> status in setOf(HerOpenThreadStatus.OPEN, HerOpenThreadStatus.WAITING)
                        else -> false
                    }
                    if (!ok) return Validation.Rejected("illegal thread transition")
                }
                HER_INNER_TYPE_WORLD_LINK -> {
                    val status = world.worldLinks.first { it.id == targetId }.status
                    if (raw.operation == HerInnerWorldProposalOperation.CONFIRM && status !in setOf(HerWorldLinkStatus.CANDIDATE, HerWorldLinkStatus.WEAKENED)) return Validation.Rejected("link cannot be confirmed")
                }
                else -> Unit
            }
        }
        val proposal = raw.copy(
            id = raw.id.trim().takeIf { it.isNotBlank() } ?: newHerId("iwp"),
            scopeId = scopeId, targetType = type, targetId = targetId,
            proposedChanges = ch.entries.take(HER_INNER_WORLD_MAX_CHANGE_KEYS).associate { (k, v) -> k.trim() to v.trim().take(HER_INNER_WORLD_MAX_CHANGE_VALUE) },
            evidenceIds = evidence, confidence = raw.confidence.coerceIn(0f, 1f),
            reason = raw.reason.trim().take(HER_INNER_WORLD_MAX_TEXT),
            createdAt = if (raw.createdAt > 0L) raw.createdAt else now,
            status = HerInnerWorldProposalStatus.PENDING, appliedAt = null
        )
        return Validation.Valid(proposal)
    }
}
