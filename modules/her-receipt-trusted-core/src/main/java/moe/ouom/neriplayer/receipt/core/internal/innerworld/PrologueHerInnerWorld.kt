package moe.ouom.neriplayer.receipt.core.internal.innerworld

import com.dsh.unzip.ui.her.*

import java.security.MessageDigest

/**
 * Prologue 1.7.1 Inner World facade. Queries require an authorized same-Scope
 * access; all mutations are constructed here (or by governance) and committed by
 * PrologueHerStateCoordinator. Evidence is recorded in the existing
 * HerCognitionProvenance store, never in a parallel database.
 */
internal object PrologueHerInnerWorld {
    internal data class ApplyResult(
        val state: HerState,
        val proposal: HerInnerWorldProposal? = null,
        val error: String? = null
    )

    private fun provType(targetType: String): String = when (targetType) {
        HER_INNER_TYPE_INTEREST -> HER_PROV_INNER_INTEREST
        HER_INNER_TYPE_BELIEF -> HER_PROV_INNER_BELIEF
        HER_INNER_TYPE_GOAL -> HER_PROV_INNER_GOAL
        HER_INNER_TYPE_OPEN_THREAD -> HER_PROV_INNER_THREAD
        HER_INNER_TYPE_WORLD_LINK -> HER_PROV_INNER_LINK
        else -> error("unknown inner world target type")
    }

    private fun contribution(world: HerInnerWorldState, targetType: String, targetId: String): Map<String, Float> {
        val out = LinkedHashMap<String, Float>()
        when (targetType) {
            HER_INNER_TYPE_INTEREST -> world.interests.firstOrNull { it.id == targetId }?.let {
                out[HER_INNER_CHANGE_STRENGTH] = it.strength
                out[HER_INNER_CHANGE_CURIOSITY] = it.curiosity
                out[HER_INNER_CHANGE_VALENCE] = it.emotionalValence
                out[HER_INNER_CHANGE_CONFIDENCE] = it.confidence
            }
            HER_INNER_TYPE_BELIEF -> world.beliefs.firstOrNull { it.id == targetId }?.let {
                // Support evidence stores only support calibration; conflict is derived
                // from currently valid CONTRADICTS WorldLinks at recompute time.
                out[HER_INNER_CHANGE_CONFIDENCE] = it.confidence
            }
            HER_INNER_TYPE_GOAL -> world.goals.firstOrNull { it.id == targetId }?.let {
                out[HER_INNER_CHANGE_PRIORITY] = it.priority
                out[HER_INNER_CHANGE_PROGRESS] = it.progress
            }
            HER_INNER_TYPE_OPEN_THREAD -> world.openThreads.firstOrNull { it.id == targetId }?.let {
                out[HER_INNER_CHANGE_IMPORTANCE] = it.importance
            }
            HER_INNER_TYPE_WORLD_LINK -> world.worldLinks.firstOrNull { it.id == targetId }?.let {
                out[HER_INNER_CHANGE_STRENGTH] = it.strength
                out[HER_INNER_CHANGE_CONFIDENCE] = it.confidence
            }
        }
        return out
    }

    /** Independent evidence identity: memories/events sharing one source message are one origin. */
    internal fun sourceKeyFor(state: HerState, scopeId: String, ref: HerCognitionSourceRef): String = when (ref.kind) {
        HER_PROV_MESSAGE -> "MESSAGE:${ref.id}"
        HER_PROV_MEMORY -> {
            val memory = state.memories.firstOrNull { it.id == ref.id && it.scopeId == scopeId }
            val origin = memory?.sourceMessageId?.takeIf { it.isNotBlank() }
                ?: memory?.sourceMessageIds?.firstOrNull { it.isNotBlank() }
            if (origin != null) "MESSAGE:$origin" else "MEMORY:${ref.id}"
        }
        HER_PROV_EVENT -> {
            val event = state.events.firstOrNull { it.id == ref.id && it.scopeId == scopeId }
            val origin = event?.sourceMessageId?.takeIf { it.isNotBlank() }
                ?: event?.sourceMessageIds?.firstOrNull { it.isNotBlank() }
            if (origin != null) "MESSAGE:$origin" else "EVENT:${ref.id}"
        }
        HER_PROV_REFLECTION -> "REFLECTION:${ref.id}"
        else -> "${ref.kind}:${ref.id}"
    }

    private fun recordEvidence(
        state: HerState,
        scopeId: String,
        scope: HerCognitionScopeState,
        world: HerInnerWorldState,
        targetType: String,
        targetId: String,
        refs: List<HerCognitionSourceRef>,
        confidence: Float,
        now: Long
    ): HerCognitionScopeState {
        var provenance = scope.provenance
        val contribution = contribution(world, targetType, targetId)
        val grouped = refs.distinct()
            .filter { it.kind.isNotBlank() && it.id.isNotBlank() }
            .groupBy { sourceKeyFor(state, scopeId, it) }
        for ((sourceKey, anchors) in grouped) {
            provenance = PrologueHerProvenance.recordEvidence(
                provenance = provenance,
                targetType = provType(targetType),
                targetId = targetId,
                source = HerCognitionSourceDraft(sourceKey = sourceKey, anchors = anchors),
                contribution = contribution,
                text = "",
                now = now
            )
        }
        return scope.copy(provenance = provenance)
    }

    private fun recordProposalEvidence(
        state: HerState,
        scopeId: String,
        scope: HerCognitionScopeState,
        proposal: HerInnerWorldProposal,
        now: Long
    ): HerCognitionScopeState {
        var provenance = scope.provenance
        val contribution = mapOf(HER_INNER_CHANGE_CONFIDENCE to proposal.confidence)
        val grouped = proposal.evidenceIds.distinct()
            .filter { it.kind.isNotBlank() && it.id.isNotBlank() }
            .groupBy { sourceKeyFor(state, scopeId, it) }
        for ((sourceKey, anchors) in grouped) {
            provenance = PrologueHerProvenance.recordEvidence(
                provenance = provenance,
                targetType = HER_PROV_INNER_PROPOSAL,
                targetId = proposal.id,
                source = HerCognitionSourceDraft(sourceKey = sourceKey, anchors = anchors),
                contribution = contribution, text = "", now = now
            )
        }
        return scope.copy(provenance = provenance)
    }

    private fun syncEvidence(
        state: HerState,
        scopeId: String,
        scope: HerCognitionScopeState,
        world: HerInnerWorldState,
        proposal: HerInnerWorldProposal,
        now: Long
    ): HerCognitionScopeState {
        val scopeWithWorld = scope.copy(innerWorld = world)
        val proposalRecorded = recordProposalEvidence(state, scopeId, scopeWithWorld, proposal, now)
        // Evidence is recorded only on the proposal's own target. CONTRADICTS conflict
        // state and contradictionIds are derived in the engine from valid links, so
        // support evidence never carries a permanent conflict stamp.
        return recordEvidence(
            state = state, scopeId = scopeId, scope = proposalRecorded,
            world = world,
            targetType = proposal.targetType,
            targetId = proposal.targetId.orEmpty(),
            refs = proposal.evidenceIds,
            confidence = proposal.confidence, now = now
        )
    }

    private fun ensureScope(state: HerState, scopeId: String): HerCognitionScopeState =
        state.cognition.scopes[scopeId] ?: HerCognitionScopeState(
            scopeId = scopeId, innerWorld = PrologueHerInnerWorldEngine.empty(scopeId), updatedAt = 0L
        )

    internal fun submitProposal(
        state: HerState,
        scopeId: String,
        raw: HerInnerWorldProposal,
        now: Long
    ): ApplyResult {
        if (scopeId.isBlank()) return ApplyResult(state, error = "invalid scope")
        val scope = ensureScope(state, scopeId)
        val world = PrologueHerInnerWorldEngine.normalize(scope.innerWorld, scopeId, now)
        val validation = PrologueHerInnerWorldGovernance.validate(state, scopeId, raw, now)
        if (validation is PrologueHerInnerWorldGovernance.Validation.AlreadyApplied) {
            return ApplyResult(state, validation.proposal)
        }
        if (validation is PrologueHerInnerWorldGovernance.Validation.Rejected) {
            return ApplyResult(state, error = validation.reason)
        }
        val p = (validation as PrologueHerInnerWorldGovernance.Validation.Valid).proposal
        val sourceKeyOf: (HerCognitionSourceRef) -> String = { ref -> sourceKeyFor(state, scopeId, ref) }
        val applied = PrologueHerInnerWorldEngine.applyAppliedProposal(world, p, now, sourceKeyOf)
        if (applied == world) return ApplyResult(state, p)
        var newScope = syncEvidence(state, scopeId, scope, applied, p, now).copy(updatedAt = now)
        newScope = PrologueHerProvenance.reconcile(newScope, state, allowIds = p.evidenceIds.map { it.id }.toSet())
        newScope = PrologueHerProvenance.reconcile(newScope, state)
        val candidate = state.copy(cognition = state.cognition.copy(
            scopes = state.cognition.scopes + (scopeId to newScope)
        ))
        return ApplyResult(candidate, p)
    }

    private fun reflectionKey(content: String, refs: List<HerCognitionSourceRef>): String {
        val raw = content.trim().take(240) + "|" + refs.map { it.kind + ":" + it.id }.distinct().sorted().joinToString(",")
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        return digest.take(12).joinToString("") { "%02x".format(it) }
    }

    /** Closed loop: real reflection evidence can create/reinforce candidate cognition. */
    internal fun reflect(
        state: HerState,
        scopeId: String,
        content: String,
        sourceMemoryIds: List<String>,
        sourceEventIds: List<String>,
        now: Long,
        reflectionId: String? = null
    ): Pair<HerState, HerInnerWorldReflectionResult> {
        val text = content.trim()
        if (text.isBlank() || scopeId.isBlank()) return state to HerInnerWorldReflectionResult(skippedReason = "blank")
        val scope = ensureScope(state, scopeId)
        val refs = buildList {
            sourceMemoryIds.distinct().forEach { id ->
                state.memories.firstOrNull { it.id == id && it.scopeId == scopeId }?.let {
                    if (it.revokedAt == null && it.supersededBy.isNullOrBlank() && it.lifecycle != HER_MEMORY_LIFECYCLE_REVOKED && it.lifecycle != HER_MEMORY_LIFECYCLE_EXPIRED) add(HerCognitionSourceRef(HER_PROV_MEMORY, it.id))
                }
            }
            sourceEventIds.distinct().forEach { id ->
                state.events.firstOrNull { it.id == id && it.scopeId == scopeId }?.let {
                    if (isUsableEvidenceEvent(it)) add(HerCognitionSourceRef(HER_PROV_EVENT, it.id))
                }
            }
        }.distinct()
        if (refs.isEmpty()) return state to HerInnerWorldReflectionResult(skippedReason = "no valid evidence")
        val key = reflectionKey(text, refs)
        val world0 = PrologueHerInnerWorldEngine.normalize(scope.innerWorld, scopeId, now)
        if (key in world0.reflectionState.processedKeys) {
            return state to HerInnerWorldReflectionResult(skippedReason = "already reflected")
        }
        val count = refs.map { sourceKeyFor(state, scopeId, it) }.distinct().size
        val beliefProposition = text.take(160)
        val existingBelief = world0.beliefs.firstOrNull { b ->
            b.status !in setOf(HerBeliefStatus.INVALID, HerBeliefStatus.SUPERSEDED) &&
                b.proposition.trim().equals(beliefProposition, ignoreCase = true)
        }
        val beliefId = existingBelief?.id ?: newHerId("bel")
        val beliefProposal = HerInnerWorldProposal(
            id = newHerId("iwp"), scopeId = scopeId, targetType = HER_INNER_TYPE_BELIEF,
            targetId = beliefId,
            operation = if (existingBelief != null) HerInnerWorldProposalOperation.REINFORCE else HerInnerWorldProposalOperation.CREATE,
            proposedChanges = if (existingBelief == null) mapOf(
                "subject" to "经历反思", HER_INNER_CHANGE_PROPOSITION to beliefProposition,
                HER_INNER_CHANGE_CATEGORY to HerInnerWorldCategory.EXPERIENCE.value
            ) else emptyMap(),
            evidenceIds = refs, confidence = minOf(0.5f, PrologueHerInnerWorldEngine.beliefConfidenceForEvidence(count)),
            reason = "reflection:${key}", createdAt = now
        )
        val topic = text.take(60)
        val existingInterest = world0.interests.firstOrNull {
            it.status != HerInterestStatus.ARCHIVED && it.topic.trim().equals(topic, ignoreCase = true)
        }
        val interestId = existingInterest?.id ?: newHerId("int")
        val interestProposal = HerInnerWorldProposal(
            id = newHerId("iwp"), scopeId = scopeId, targetType = HER_INNER_TYPE_INTEREST,
            targetId = interestId,
            operation = if (existingInterest != null) HerInnerWorldProposalOperation.REINFORCE else HerInnerWorldProposalOperation.CREATE,
            proposedChanges = if (existingInterest == null) mapOf(
                HER_INNER_CHANGE_TOPIC to topic,
                HER_INNER_CHANGE_DESCRIPTION to "候选关注线索；尚不足以单独形成长期兴趣",
                HER_INNER_CHANGE_STRENGTH to "0.20", HER_INNER_CHANGE_CURIOSITY to "0.25"
            ) else emptyMap(),
            evidenceIds = refs, confidence = 0.25f, reason = "reflection:${key}", createdAt = now
        )
        var working = state
        val appliedIds = ArrayList<String>()
        try {
            for (p in listOf(beliefProposal, interestProposal)) {
                val result = submitProposal(working, scopeId, p, now)
                if (result.error != null) return state to HerInnerWorldReflectionResult(skippedReason = result.error)
                working = result.state
                appliedIds += p.id
            }
            val link = HerInnerWorldProposal(
                id = newHerId("iwp"), scopeId = scopeId, targetType = HER_INNER_TYPE_WORLD_LINK,
                operation = HerInnerWorldProposalOperation.CREATE,
                proposedChanges = mapOf(
                    HER_INNER_CHANGE_SOURCE_TYPE to HER_INNER_TYPE_BELIEF, HER_INNER_CHANGE_SOURCE_ID to beliefId,
                    HER_INNER_CHANGE_TARGET_TYPE to HER_INNER_TYPE_INTEREST, HER_INNER_CHANGE_TARGET_ID to interestId,
                    HER_INNER_CHANGE_RELATION to HerInnerWorldRelationType.DERIVED_FROM.value,
                    HER_INNER_CHANGE_STRENGTH to "0.35"
                ),
                evidenceIds = refs, confidence = 0.3f, reason = "reflection:${key}", createdAt = now
            )
            val linkResult = submitProposal(working, scopeId, link, now)
            if (linkResult.error == null) {
                working = linkResult.state
                appliedIds += link.id
            }
            val newScope = ensureScope(working, scopeId)
            val updatedWorld = newScope.innerWorld.copy(
                reflectionState = newScope.innerWorld.reflectionState.copy(
                    lastReflectedAt = now, lastReflectionId = reflectionId ?: key,
                    reflectionCount = newScope.innerWorld.reflectionState.reflectionCount + 1,
                    processedKeys = (newScope.innerWorld.reflectionState.processedKeys + key).takeLast(HER_INNER_WORLD_MAX_REFLECTIONS),
                    lastAppliedProposalIds = appliedIds.takeLast(12)
                ),
                timeState = newScope.innerWorld.timeState.copy(lastReflectionAt = now)
            )
            val finalState = working.copy(cognition = working.cognition.copy(
                scopes = working.cognition.scopes + (scopeId to newScope.copy(innerWorld = updatedWorld))
            ))
            return finalState to HerInnerWorldReflectionResult(
                applied = true, proposalIds = appliedIds, linkedTargetIds = listOf(beliefId, interestId)
            )
        } catch (e: Throwable) {
            return state to HerInnerWorldReflectionResult(skippedReason = e.message ?: "reflection failed")
        }
    }

    /** Real-time advancement through the pure engine; no event/evidence invention. */
    internal fun advance(state: HerState, scopeId: String, now: Long, asleep: Boolean = false): HerState {
        if (scopeId.isBlank()) return state
        val scope = state.cognition.scopes[scopeId] ?: return state
        val advanced = PrologueHerInnerWorldEngine.advance(scope.innerWorld, now, scopeId)
        var newWorld = advanced
        if (asleep) {
            val frozen = advanced.timeState.lastAdvancedAt
            newWorld = newWorld.copy(
                timeState = newWorld.timeState.copy(
                    lastAdvancedAt = frozen,
                    lastMaintenanceAt = maxOf(now, newWorld.timeState.lastMaintenanceAt ?: 0L)
                )
            )
        }
        if (newWorld == scope.innerWorld) return state
        return state.copy(cognition = state.cognition.copy(
            scopes = state.cognition.scopes + (scopeId to scope.copy(innerWorld = newWorld, updatedAt = maxOf(scope.updatedAt, now)))
        ))
    }

    internal fun project(
        state: HerState,
        access: HerAccessContext?,
        now: Long = System.currentTimeMillis()
    ): HerInnerWorldProjection {
        val scopeId = access?.scopeId?.takeIf { it.isNotBlank() }
            ?: return HerInnerWorldProjection(accessDenied = true, available = false)
        if (scopeId == HER_SCOPE_UNRESOLVED || access == null || !access.canReadScope(scopeId) ||
            validateAccessInState(state, access) !is HerAccessValidation.Valid
        ) return HerInnerWorldProjection(scopeId = scopeId, accessDenied = true, available = false)
        val world = PrologueHerInnerWorldEngine.normalize(
            state.cognition.scopes[scopeId]?.innerWorld ?: PrologueHerInnerWorldEngine.empty(scopeId), scopeId
        )
        val links = world.worldLinks // only objects already normalized to this scope
        return HerInnerWorldProjection(
            scopeId = scopeId, accessDenied = false, available = true,
            interests = world.interests, beliefs = world.beliefs, goals = world.goals,
            openThreads = world.openThreads, worldLinks = links,
            activeInterestCount = world.interests.count { it.status == HerInterestStatus.ACTIVE || it.status == HerInterestStatus.CANDIDATE },
            effectiveBeliefCount = world.beliefs.count { it.status in setOf(HerBeliefStatus.CANDIDATE, HerBeliefStatus.ADOPTED, HerBeliefStatus.QUESTIONED, HerBeliefStatus.CONFLICTED) },
            activeGoalCount = world.goals.count { it.status in setOf(HerGoalStatus.PROPOSED, HerGoalStatus.ACTIVE, HerGoalStatus.PAUSED) },
            unresolvedThreadCount = world.openThreads.count { it.status in setOf(HerOpenThreadStatus.OPEN, HerOpenThreadStatus.WAITING) },
            lastAdvancedAt = world.timeState.lastAdvancedAt,
            lastReflectionAt = world.reflectionState.lastReflectedAt ?: world.timeState.lastReflectionAt
        )
    }

    internal fun interests(state: HerState, access: HerAccessContext?): List<HerInterest> =
        project(state, access).takeIf { !it.accessDenied }?.interests.orEmpty()

    internal fun beliefs(state: HerState, access: HerAccessContext?): List<HerBelief> =
        project(state, access).takeIf { !it.accessDenied }?.beliefs.orEmpty()

    internal fun goals(state: HerState, access: HerAccessContext?): List<HerGoal> =
        project(state, access).takeIf { !it.accessDenied }?.goals.orEmpty()

    internal fun openThreads(state: HerState, access: HerAccessContext?): List<HerOpenThread> =
        project(state, access).takeIf { !it.accessDenied }?.openThreads.orEmpty()
}
