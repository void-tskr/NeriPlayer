package moe.ouom.neriplayer.receipt.core.internal.innerworld

import com.dsh.unzip.ui.her.*

import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Prologue 1.7.1 Inner World pure engine.
 * Reference mechanisms (not copied): Lianxi c2e5126... panel/engine/src/loop/desire.js
 * (state merge/reinforce/decay/restore), boredom.js (real-time decay),
 * loop/loop.js (multi-state coordination), self.js (confidence/conflict feedback).
 * This engine never performs actions, reads files or mutates HerState directly.
 */
internal object PrologueHerInnerWorldEngine {
    private fun clamp(v: Float, lo: Float = 0f, hi: Float = 1f): Float =
        if (!v.isFinite()) lo else v.coerceIn(lo, hi)

    private fun text(v: String, max: Int = HER_INNER_WORLD_MAX_TEXT): String =
        v.trim().replace(Regex("\\s+"), " ").take(max)

    internal fun empty(scopeId: String): HerInnerWorldState = HerInnerWorldState(scopeId = scopeId)

    internal fun normalize(world: HerInnerWorldState, scopeId: String, now: Long = 0L): HerInnerWorldState {
        val scope = scopeId.trim()
        if (scope.isBlank()) return empty("")
        if (world == HerInnerWorldState()) return empty(scope)
        val worldScope = world.scopeId.trim()
        // Never adopt an unbound non-default container or a container tagged
        // with another Scope into this Scope. Foreign/unbound data is isolated
        // by returning the canonical empty state for this Scope only.
        if (worldScope != scope) return empty(scope)
        fun own(v: String) = v == scope
        val interests = world.interests.asSequence()
            .filter { own(it.scopeId) && it.id.isNotBlank() && it.topic.isNotBlank() }
            .distinctBy { it.id }
            .map { it.copy(
                scopeId = scope, topic = text(it.topic, 160), description = text(it.description),
                strength = clamp(it.strength), curiosity = clamp(it.curiosity),
                emotionalValence = clamp(it.emotionalValence, -1f, 1f), confidence = clamp(it.confidence),
                sourceIds = it.sourceIds.filter { r -> r.kind.isNotBlank() && r.id.isNotBlank() }.distinct(),
                relatedInterestIds = it.relatedInterestIds.distinct(),
                reinforcementCount = it.reinforcementCount.coerceAtLeast(0)
            ) }.take(HER_INNER_WORLD_MAX_INTERESTS).toList()
        val beliefs = world.beliefs.asSequence()
            .filter { own(it.scopeId) && it.id.isNotBlank() && it.proposition.isNotBlank() }
            .distinctBy { it.id }
            .map { it.copy(
                scopeId = scope, subject = text(it.subject, 120), proposition = text(it.proposition),
                confidence = clamp(it.confidence), evidenceIds = it.evidenceIds.filter { r -> r.kind.isNotBlank() && r.id.isNotBlank() }.distinct(),
                contradictionIds = it.contradictionIds.distinct(), reinforcementCount = it.reinforcementCount.coerceAtLeast(0)
            ) }.take(HER_INNER_WORLD_MAX_BELIEFS).toList()
        val goals = world.goals.asSequence()
            .filter { own(it.scopeId) && it.id.isNotBlank() && it.title.isNotBlank() }
            .distinctBy { it.id }
            .map { it.copy(
                scopeId = scope, title = text(it.title, 160), description = text(it.description),
                origin = text(it.origin, 120), motivation = text(it.motivation),
                priority = clamp(it.priority), progress = clamp(it.progress),
                relatedInterestIds = it.relatedInterestIds.distinct(),
                relatedBeliefIds = it.relatedBeliefIds.distinct(),
                relatedThreadIds = it.relatedThreadIds.distinct(),
                evidenceIds = it.evidenceIds.filter { r -> r.kind.isNotBlank() && r.id.isNotBlank() }.distinct()
            ) }.take(HER_INNER_WORLD_MAX_GOALS).toList()
        val threads = world.openThreads.asSequence()
            .filter { own(it.scopeId) && it.id.isNotBlank() && it.title.isNotBlank() }
            .distinctBy { it.id }
            .map { it.copy(
                scopeId = scope, title = text(it.title, 160), description = text(it.description),
                originMessageIds = it.originMessageIds.distinct(),
                relatedMemoryIds = it.relatedMemoryIds.distinct(),
                relatedEventIds = it.relatedEventIds.distinct(),
                relatedGoalIds = it.relatedGoalIds.distinct(),
                evidenceIds = it.evidenceIds.filter { r -> r.kind.isNotBlank() && r.id.isNotBlank() }.distinct(),
                importance = clamp(it.importance),
                resolutionEvidenceIds = it.resolutionEvidenceIds.distinct()
            ) }.take(HER_INNER_WORLD_MAX_THREADS).toList()
        val idsByType = mapOf(
            "interest" to interests.map { it.id }.toSet(),
            "belief" to beliefs.map { it.id }.toSet(),
            "goal" to goals.map { it.id }.toSet(),
            "open_thread" to threads.map { it.id }.toSet()
        )
        val links = world.worldLinks.asSequence()
            .filter { own(it.scopeId) && it.id.isNotBlank() }
            .filter { l ->
                val s = idsByType[l.sourceType]?.contains(l.sourceId) == true
                val t = idsByType[l.targetType]?.contains(l.targetId) == true
                s && t && !(l.sourceType == l.targetType && l.sourceId == l.targetId)
            }
            .distinctBy { l -> listOf(l.sourceType, l.sourceId, l.targetType, l.targetId, l.relationType.value) }
            .distinctBy { it.id }
            .map { l -> l.copy(
                scopeId = scope, strength = clamp(l.strength), confidence = clamp(l.confidence),
                evidenceIds = l.evidenceIds.filter { r -> r.kind.isNotBlank() && r.id.isNotBlank() }.distinct()
            ) }.take(HER_INNER_WORLD_MAX_LINKS).toList()
        val proposals = world.proposals
            .filter { own(it.scopeId) && it.id.isNotBlank() }
            .distinctBy { it.id }
            .map { p -> p.copy(
                scopeId = scope,
                targetType = p.targetType.trim(),
                targetId = p.targetId?.trim()?.takeIf { it.isNotBlank() },
                proposedChanges = p.proposedChanges.entries.take(HER_INNER_WORLD_MAX_CHANGE_KEYS)
                    .associate { (k, v) -> k.trim() to v.take(HER_INNER_WORLD_MAX_CHANGE_VALUE) },
                evidenceIds = p.evidenceIds.filter { r -> r.kind.isNotBlank() && r.id.isNotBlank() }.distinct(),
                confidence = clamp(p.confidence), reason = p.reason.take(HER_INNER_WORLD_MAX_TEXT)
            ) }.takeLast(HER_INNER_WORLD_MAX_PROPOSALS)
        val time = world.timeState.copy(
            schemaVersion = HER_INNER_WORLD_SCHEMA_VERSION,
            lastAdvancedAt = max(0L, world.timeState.lastAdvancedAt),
            revision = world.timeState.revision.coerceAtLeast(0L)
        )
        val reflection = world.reflectionState.copy(
            reflectionCount = world.reflectionState.reflectionCount.coerceAtLeast(0),
            processedKeys = world.reflectionState.processedKeys.filter { it.isNotBlank() }.distinct().takeLast(HER_INNER_WORLD_MAX_REFLECTIONS),
            lastAppliedProposalIds = world.reflectionState.lastAppliedProposalIds.filter { it.isNotBlank() }.distinct().takeLast(12)
        )
        return world.copy(
            schemaVersion = HER_INNER_WORLD_SCHEMA_VERSION, scopeId = scope,
            interests = interests,
            beliefs = reconcileBeliefContradictions(beliefs, links),
            goals = goals, openThreads = threads,
            worldLinks = links, proposals = proposals, reflectionState = reflection, timeState = time
        )
    }

    /**
     * Contradiction status is derived from currently valid CONTRADICTS links,
     * never from a permanently stamped evidence contribution. When the last
     * contradiction disappears, confidence preserved from support calibration
     * decides ADOPTED vs CANDIDATE (never unconditional ADOPTED).
     */
    private fun reconcileBeliefContradictions(
        beliefs: List<HerBelief>,
        links: List<HerWorldLink>
    ): List<HerBelief> {
        if (beliefs.isEmpty()) return beliefs
        val byTarget = links
            .filter {
                it.relationType == HerInnerWorldRelationType.CONTRADICTS &&
                    it.status != HerWorldLinkStatus.INVALID &&
                    it.targetType == HER_INNER_TYPE_BELIEF
            }
            .groupBy({ it.targetId }, { it.sourceId })
        return beliefs.map { belief ->
            val contradictionIds = byTarget[belief.id].orEmpty().filter { it.isNotBlank() }.distinct()
            val contradicts = contradictionIds.isNotEmpty()
            val wasConflicted = belief.status == HerBeliefStatus.CONFLICTED || belief.contradictionIds.isNotEmpty()
            val status = when {
                belief.status == HerBeliefStatus.INVALID || belief.status == HerBeliefStatus.SUPERSEDED -> belief.status
                contradicts -> HerBeliefStatus.CONFLICTED
                wasConflicted -> if (belief.confidence >= beliefConfidenceForEvidence(2)) {
                    HerBeliefStatus.ADOPTED
                } else HerBeliefStatus.CANDIDATE
                else -> belief.status
            }
            val updated = belief.copy(contradictionIds = contradictionIds, status = status)
            // Only touch updatedAt when derived contradiction state actually changes.
            if (belief.contradictionIds != contradictionIds || belief.status != status) {
                updated.copy(updatedAt = maxOf(belief.updatedAt, links.maxOfOrNull { it.updatedAt } ?: 0L))
            } else belief
        }
    }

    /** Bind/isolate every scope's inner world before persistence (save path defense-in-depth). */
    internal fun bindStateScopes(state: HerState): HerState {
        if (state.cognition.scopes.isEmpty()) return state
        var changed = false
        val scopes = state.cognition.scopes.mapValues { (rawId, scope) ->
            val id = rawId.trim()
            if (id.isBlank()) return@mapValues scope
            @Suppress("USELESS_CAST")
            val rawWorld = (scope.innerWorld as HerInnerWorldState?) ?: empty(id)
            val normalized = normalize(rawWorld, id)
            if (scope.scopeId == id && normalized == rawWorld) scope
            else { changed = true; scope.copy(scopeId = id, innerWorld = normalized) }
        }
        if (!changed) return state
        return state.copy(cognition = state.cognition.copy(scopes = scopes))
    }

    /** Time advance: idempotent, bounded, piecewise over offline gaps; never invents experiences. */
    internal fun advance(world: HerInnerWorldState, now: Long, scopeId: String): HerInnerWorldState {
        val w = normalize(world, scopeId)
        val last = w.timeState.lastAdvancedAt
        if (now <= 0L) return w
        if (last == 0L) {
            // First ever advance anchors the clock at the real current time; it does
            // not simulate an offline gap starting at Unix epoch zero.
            return w.copy(timeState = w.timeState.copy(lastAdvancedAt = now, revision = w.timeState.revision + 1))
        }
        if (now <= last) return w
        val target = min(now, last + HER_INNER_WORLD_MAX_ADVANCE_TOTAL_MS)
        var cursor = last
        var next = w
        while (cursor < target) {
            val stepEnd = min(target, cursor + HER_INNER_WORLD_MAX_ADVANCE_STEP_MS)
            val days = (stepEnd - cursor).toFloat() / 86_400_000f
            val decay = HER_INNER_WORLD_DECAY_INTEREST_PER_DAY.pow(days)
            val linkDecay = HER_INNER_WORLD_DECAY_LINK_PER_DAY.pow(days)
            next = next.copy(
                interests = next.interests.map { i ->
                    if (i.status == HerInterestStatus.ARCHIVED) i else {
                        val s = clamp(i.strength * decay)
                        val c = clamp(i.curiosity * (decay * 0.5f + 0.5f))
                        i.copy(
                            strength = s, curiosity = c,
                            status = if (s < 0.08f && i.status == HerInterestStatus.ACTIVE) HerInterestStatus.DORMANT else i.status,
                            updatedAt = max(i.updatedAt, stepEnd)
                        )
                    }
                },
                goals = next.goals.map { g ->
                    if (g.status in setOf(HerGoalStatus.PROPOSED, HerGoalStatus.ACTIVE, HerGoalStatus.PAUSED) &&
                        g.deadline != null && stepEnd >= g.deadline!!
                    ) g.copy(status = HerGoalStatus.EXPIRED, updatedAt = max(g.updatedAt, stepEnd)) else g
                },
                openThreads = next.openThreads.map { t ->
                    if (t.status in setOf(HerOpenThreadStatus.OPEN, HerOpenThreadStatus.WAITING) &&
                        t.lastRelevantAt > 0L && stepEnd - t.lastRelevantAt >= HER_INNER_WORLD_OPEN_THREAD_EXPIRE_MS
                    ) t.copy(status = HerOpenThreadStatus.EXPIRED, updatedAt = max(t.updatedAt, stepEnd)) else t
                },
                worldLinks = next.worldLinks.map { l ->
                    if (l.status == HerWorldLinkStatus.INVALID) l else {
                        val s = clamp(l.strength * linkDecay)
                        l.copy(
                            strength = s,
                            status = if (s < 0.12f && l.status == HerWorldLinkStatus.CONFIRMED) HerWorldLinkStatus.WEAKENED else l.status,
                            updatedAt = max(l.updatedAt, stepEnd)
                        )
                    }
                }
            )
            cursor = stepEnd
        }
        return next.copy(
            timeState = next.timeState.copy(
                lastAdvancedAt = target,
                revision = next.timeState.revision + 1
            )
        )
    }

    /** Evidence-count confidence; a single source can never produce a confident fact. */
    internal fun beliefConfidenceForEvidence(count: Int): Float = when {
        count <= 0 -> 0f
        else -> (0.25f + 0.12f * (count - 1)).coerceAtMost(0.65f)
    }

    internal fun interestConfidenceForEvidence(count: Int): Float = when {
        count <= 0 -> 0f
        else -> (0.2f + 0.15f * (count - 1)).coerceAtMost(0.8f)
    }

    internal fun applyAppliedProposal(
        world: HerInnerWorldState,
        proposal: HerInnerWorldProposal,
        now: Long,
        sourceKeyOf: (HerCognitionSourceRef) -> String = { "${it.kind}:${it.id}" }
    ): HerInnerWorldState {
        val p = proposal.copy(status = HerInnerWorldProposalStatus.APPLIED, appliedAt = now)
        val existingProposal = world.proposals.any { it.id == p.id && it.status == HerInnerWorldProposalStatus.APPLIED }
        if (existingProposal) return world
        val applied = when (p.operation) {
            HerInnerWorldProposalOperation.CREATE -> create(world, p, now, sourceKeyOf)
            else -> mutate(world, p, now, sourceKeyOf)
        }
        val updated = normalize(applied.copy(
            proposals = (applied.proposals.filterNot { it.id == p.id } + p).takeLast(HER_INNER_WORLD_MAX_PROPOSALS)
        ), world.scopeId, now)
        return updated.copy(timeState = updated.timeState.copy(
            lastAdvancedAt = maxOf(updated.timeState.lastAdvancedAt, now)
        ))
    }

    private fun create(
        world: HerInnerWorldState,
        p: HerInnerWorldProposal,
        now: Long,
        sourceKeyOf: (HerCognitionSourceRef) -> String
    ): HerInnerWorldState {
        val id = p.targetId?.takeIf { it.isNotBlank() } ?: p.id
        val ch = p.proposedChanges
        val ev = p.evidenceIds.distinct().distinctBy(sourceKeyOf)
        val independent = ev.size
        val conf = min(p.confidence, beliefConfidenceForEvidence(independent)).coerceAtLeast(0.05f)
        return when (p.targetType) {
            HER_INNER_TYPE_INTEREST -> world.copy(interests = world.interests + HerInterest(
                id = id, scopeId = world.scopeId, topic = ch[HER_INNER_CHANGE_TOPIC].orEmpty().trim(),
                description = ch[HER_INNER_CHANGE_DESCRIPTION].orEmpty().trim(),
                strength = ch[HER_INNER_CHANGE_STRENGTH]?.toFloatOrNull()?.coerceIn(0f, 1f) ?: 0.25f,
                curiosity = ch[HER_INNER_CHANGE_CURIOSITY]?.toFloatOrNull()?.coerceIn(0f, 1f) ?: 0.25f,
                emotionalValence = ch[HER_INNER_CHANGE_VALENCE]?.toFloatOrNull()?.coerceIn(-1f, 1f) ?: 0f,
                sourceIds = ev, firstInterestedAt = now, lastEngagedAt = now, updatedAt = now,
                status = HerInterestStatus.CANDIDATE, confidence = interestConfidenceForEvidence(independent)
            ))
            HER_INNER_TYPE_BELIEF -> world.copy(beliefs = world.beliefs + HerBelief(
                id = id, scopeId = world.scopeId, subject = ch["subject"].orEmpty().trim(),
                proposition = ch[HER_INNER_CHANGE_PROPOSITION].orEmpty().trim(),
                category = HerInnerWorldCategory.from(ch[HER_INNER_CHANGE_CATEGORY].orEmpty()) ?: HerInnerWorldCategory.EXPERIENCE,
                confidence = conf, evidenceIds = ev, formedAt = now, updatedAt = now,
                status = if (independent >= 2) HerBeliefStatus.ADOPTED else HerBeliefStatus.CANDIDATE
            ))
            HER_INNER_TYPE_GOAL -> world.copy(goals = world.goals + HerGoal(
                id = id, scopeId = world.scopeId, title = ch[HER_INNER_CHANGE_TITLE].orEmpty().trim(),
                description = ch[HER_INNER_CHANGE_DESCRIPTION].orEmpty().trim(),
                origin = ch[HER_INNER_CHANGE_ORIGIN].orEmpty().trim(),
                motivation = ch[HER_INNER_CHANGE_MOTIVATION].orEmpty().trim(),
                priority = ch[HER_INNER_CHANGE_PRIORITY]?.toFloatOrNull()?.coerceIn(0f, 1f) ?: 0.5f,
                progress = 0f, evidenceIds = ev, createdAt = now, updatedAt = now,
                deadline = ch[HER_INNER_CHANGE_DEADLINE]?.toLongOrNull(),
                status = HerGoalStatus.PROPOSED
            ))
            HER_INNER_TYPE_OPEN_THREAD -> world.copy(openThreads = world.openThreads + HerOpenThread(
                id = id, scopeId = world.scopeId, title = ch[HER_INNER_CHANGE_TITLE].orEmpty().trim(),
                description = ch[HER_INNER_CHANGE_DESCRIPTION].orEmpty().trim(),
                originMessageIds = ev.filter { it.kind == HER_PROV_MESSAGE }.map { it.id },
                relatedMemoryIds = ev.filter { it.kind == HER_PROV_MEMORY }.map { it.id },
                relatedEventIds = ev.filter { it.kind == HER_PROV_EVENT }.map { it.id },
                evidenceIds = ev, importance = ch[HER_INNER_CHANGE_IMPORTANCE]?.toFloatOrNull()?.coerceIn(0f, 1f) ?: 0.5f,
                createdAt = now, updatedAt = now, lastRelevantAt = now, status = HerOpenThreadStatus.OPEN
            ))
            HER_INNER_TYPE_WORLD_LINK -> {
                val sourceType = ch[HER_INNER_CHANGE_SOURCE_TYPE].orEmpty()
                val targetType = ch[HER_INNER_CHANGE_TARGET_TYPE].orEmpty()
                val sourceId = ch[HER_INNER_CHANGE_SOURCE_ID].orEmpty()
                val targetId = ch[HER_INNER_CHANGE_TARGET_ID].orEmpty()
                val relation = HerInnerWorldRelationType.from(ch[HER_INNER_CHANGE_RELATION].orEmpty()) ?: HerInnerWorldRelationType.RELATED_TO
                val dup = world.worldLinks.firstOrNull {
                    it.sourceType == sourceType && it.sourceId == sourceId && it.targetType == targetType &&
                        it.targetId == targetId && it.relationType == relation
                }
                if (dup != null) world.copy(worldLinks = world.worldLinks.map {
                    if (it.id == dup.id) it.copy(strength = clamp(it.strength + 0.1f), confidence = clamp(it.confidence + 0.08f), updatedAt = now)
                    else it
                }) else world.copy(worldLinks = world.worldLinks + HerWorldLink(
                    id = id, scopeId = world.scopeId, sourceType = sourceType, sourceId = sourceId,
                    targetType = targetType, targetId = targetId, relationType = relation,
                    strength = ch[HER_INNER_CHANGE_STRENGTH]?.toFloatOrNull()?.coerceIn(0f, 1f) ?: 0.35f,
                    confidence = conf, evidenceIds = ev, createdAt = now, updatedAt = now,
                    status = HerWorldLinkStatus.CANDIDATE
                ))
            }
            else -> world
        }
    }

    private fun mutate(
        world: HerInnerWorldState,
        p: HerInnerWorldProposal,
        now: Long,
        sourceKeyOf: (HerCognitionSourceRef) -> String
    ): HerInnerWorldState {
        val id = p.targetId.orEmpty(); val ch = p.proposedChanges
        val addEvidence = p.evidenceIds.distinct().distinctBy(sourceKeyOf)
        return when (p.targetType) {
            HER_INNER_TYPE_INTEREST -> world.copy(interests = world.interests.map { o ->
                if (o.id != id) o else when (p.operation) {
                    HerInnerWorldProposalOperation.REINFORCE -> {
                        val oldKeys = o.sourceIds.map(sourceKeyOf).toSet()
                        val fresh = addEvidence.filter { sourceKeyOf(it) !in oldKeys }
                        if (fresh.isEmpty()) o else {
                            val strength = clamp(o.strength + 0.08f * fresh.size)
                            o.copy(scopeId = world.scopeId, strength = strength,
                                curiosity = clamp(o.curiosity + 0.05f * fresh.size),
                                sourceIds = (o.sourceIds + fresh).distinct(), lastEngagedAt = now,
                                updatedAt = now, reinforcementCount = o.reinforcementCount + 1,
                                status = if (o.status == HerInterestStatus.DORMANT || o.status == HerInterestStatus.CANDIDATE) HerInterestStatus.ACTIVE else o.status)
                        }
                    }
                    HerInnerWorldProposalOperation.UPDATE -> {
                        val oldKeys = o.sourceIds.map(sourceKeyOf).toSet()
                        val fresh = addEvidence.filter { sourceKeyOf(it) !in oldKeys }
                        o.copy(
                            description = ch[HER_INNER_CHANGE_DESCRIPTION] ?: o.description,
                            strength = ch[HER_INNER_CHANGE_STRENGTH]?.toFloatOrNull()?.coerceIn(0f, 1f) ?: o.strength,
                            curiosity = ch[HER_INNER_CHANGE_CURIOSITY]?.toFloatOrNull()?.coerceIn(0f, 1f) ?: o.curiosity,
                            emotionalValence = ch[HER_INNER_CHANGE_VALENCE]?.toFloatOrNull()?.coerceIn(-1f, 1f) ?: o.emotionalValence,
                            sourceIds = (o.sourceIds + fresh).distinct(), updatedAt = now,
                            status = if (o.status == HerInterestStatus.DORMANT) HerInterestStatus.ACTIVE else o.status
                        )
                    }
                    HerInnerWorldProposalOperation.ARCHIVE -> o.copy(status = HerInterestStatus.ARCHIVED, updatedAt = now)
                    HerInnerWorldProposalOperation.RESUME -> o.copy(status = if (o.status == HerInterestStatus.ARCHIVED) o.status else HerInterestStatus.ACTIVE, updatedAt = now)
                    HerInnerWorldProposalOperation.REVOKE -> o.copy(status = HerInterestStatus.ARCHIVED, updatedAt = now)
                    else -> o
                }
            })
            HER_INNER_TYPE_BELIEF -> world.copy(beliefs = world.beliefs.map { o ->
                if (o.id != id) o else {
                    val oldKeys = o.evidenceIds.map(sourceKeyOf).toSet()
                    val fresh = addEvidence.filter { sourceKeyOf(it) !in oldKeys }
                    val ev = (o.evidenceIds + fresh).distinct()
                    val unique = ev.map(sourceKeyOf).distinct().size
                    val confidence = min(p.confidence.coerceIn(0f, 0.65f), beliefConfidenceForEvidence(unique))
                    when (p.operation) {
                        HerInnerWorldProposalOperation.REINFORCE -> {
                            if (fresh.isEmpty()) o else o.copy(
                                evidenceIds = ev, confidence = max(o.confidence, confidence).coerceAtMost(0.65f),
                                reinforcementCount = o.reinforcementCount + 1,
                                status = if (unique >= 2 && o.status == HerBeliefStatus.CANDIDATE) HerBeliefStatus.ADOPTED else o.status,
                                updatedAt = now
                            )
                        }
                        HerInnerWorldProposalOperation.UPDATE -> o.copy(
                            proposition = ch[HER_INNER_CHANGE_PROPOSITION] ?: o.proposition,
                            category = HerInnerWorldCategory.from(ch[HER_INNER_CHANGE_CATEGORY].orEmpty()) ?: o.category,
                            confidence = min(o.confidence, confidence), evidenceIds = ev,
                            status = if (o.status == HerBeliefStatus.CANDIDATE && unique >= 2) HerBeliefStatus.ADOPTED else o.status,
                            updatedAt = now
                        )
                        HerInnerWorldProposalOperation.REVOKE -> o.copy(status = HerBeliefStatus.INVALID, updatedAt = now)
                        else -> o
                    }
                }
            })
            HER_INNER_TYPE_GOAL -> world.copy(goals = world.goals.map { o ->
                if (o.id != id) o else when (p.operation) {
                    HerInnerWorldProposalOperation.UPDATE -> o.copy(
                        description = ch[HER_INNER_CHANGE_DESCRIPTION] ?: o.description,
                        motivation = ch[HER_INNER_CHANGE_MOTIVATION] ?: o.motivation,
                        priority = ch[HER_INNER_CHANGE_PRIORITY]?.toFloatOrNull()?.coerceIn(0f, 1f) ?: o.priority,
                        progress = ch[HER_INNER_CHANGE_PROGRESS]?.toFloatOrNull()?.coerceIn(0f, 1f) ?: o.progress,
                        deadline = ch[HER_INNER_CHANGE_DEADLINE]?.toLongOrNull() ?: o.deadline,
                        evidenceIds = (o.evidenceIds + addEvidence).distinct(), updatedAt = now,
                        lastProgressAt = if (ch[HER_INNER_CHANGE_PROGRESS] != null) now else o.lastProgressAt,
                        status = if (o.status == HerGoalStatus.PROPOSED) HerGoalStatus.ACTIVE else o.status
                    )
                    HerInnerWorldProposalOperation.RESUME -> o.copy(status = HerGoalStatus.ACTIVE, updatedAt = now)
                    HerInnerWorldProposalOperation.PAUSE -> o.copy(status = HerGoalStatus.PAUSED, updatedAt = now)
                    HerInnerWorldProposalOperation.COMPLETE -> o.copy(status = HerGoalStatus.COMPLETED, progress = max(o.progress, 1f), updatedAt = now, lastProgressAt = now)
                    HerInnerWorldProposalOperation.ABANDON -> o.copy(status = HerGoalStatus.ABANDONED, updatedAt = now)
                    HerInnerWorldProposalOperation.ARCHIVE -> o.copy(status = HerGoalStatus.ARCHIVED, updatedAt = now)
                    else -> o
                }
            })
            HER_INNER_TYPE_OPEN_THREAD -> world.copy(openThreads = world.openThreads.map { o ->
                if (o.id != id) o else when (p.operation) {
                    HerInnerWorldProposalOperation.UPDATE -> o.copy(
                        description = ch[HER_INNER_CHANGE_DESCRIPTION] ?: o.description,
                        importance = ch[HER_INNER_CHANGE_IMPORTANCE]?.toFloatOrNull()?.coerceIn(0f, 1f) ?: o.importance,
                        evidenceIds = (o.evidenceIds + addEvidence).distinct(), updatedAt = now, lastRelevantAt = now
                    )
                    HerInnerWorldProposalOperation.PAUSE -> o.copy(status = HerOpenThreadStatus.WAITING, updatedAt = now)
                    HerInnerWorldProposalOperation.RESUME -> o.copy(status = HerOpenThreadStatus.OPEN, updatedAt = now, lastRelevantAt = now)
                    HerInnerWorldProposalOperation.RESOLVE -> o.copy(
                        status = HerOpenThreadStatus.RESOLVED, resolutionEvidenceIds = addEvidence,
                        evidenceIds = (o.evidenceIds + addEvidence).distinct(), updatedAt = now, lastRelevantAt = now
                    )
                    HerInnerWorldProposalOperation.ABANDON -> o.copy(status = HerOpenThreadStatus.ABANDONED, updatedAt = now)
                    else -> o
                }
            })
            HER_INNER_TYPE_WORLD_LINK -> world.copy(worldLinks = world.worldLinks.map { o ->
                if (o.id != id) o else when (p.operation) {
                    HerInnerWorldProposalOperation.REINFORCE, HerInnerWorldProposalOperation.CONFIRM -> o.copy(
                        strength = clamp(o.strength + (if (p.operation == HerInnerWorldProposalOperation.CONFIRM) 0.15f else 0.08f)),
                        confidence = min(0.8f, max(o.confidence, p.confidence.coerceIn(0f, 0.8f))),
                        evidenceIds = (o.evidenceIds + addEvidence).distinct(),
                        status = if (p.operation == HerInnerWorldProposalOperation.CONFIRM) HerWorldLinkStatus.CONFIRMED else o.status,
                        updatedAt = now
                    )
                    HerInnerWorldProposalOperation.WEAKEN -> o.copy(strength = clamp(o.strength * 0.6f), status = HerWorldLinkStatus.WEAKENED, updatedAt = now)
                    HerInnerWorldProposalOperation.REVOKE -> o.copy(status = HerWorldLinkStatus.INVALID, updatedAt = now)
                    else -> o
                }
            })
            else -> world
        }
    }

    internal fun removeNode(world: HerInnerWorldState, provType: String, id: String): HerInnerWorldState {
        val next = when (provType) {
            HER_PROV_INNER_INTEREST -> world.copy(interests = world.interests.filterNot { it.id == id }, goals = world.goals.map { g -> g.copy(relatedInterestIds = g.relatedInterestIds.filterNot { it == id }) })
            HER_PROV_INNER_BELIEF -> world.copy(beliefs = world.beliefs.filterNot { it.id == id }, goals = world.goals.map { g -> g.copy(relatedBeliefIds = g.relatedBeliefIds.filterNot { it == id }) })
            HER_PROV_INNER_GOAL -> world.copy(goals = world.goals.filterNot { it.id == id }, openThreads = world.openThreads.map { t -> t.copy(relatedGoalIds = t.relatedGoalIds.filterNot { it == id }) })
            HER_PROV_INNER_THREAD -> world.copy(openThreads = world.openThreads.filterNot { it.id == id }, goals = world.goals.map { g -> g.copy(relatedThreadIds = g.relatedThreadIds.filterNot { it == id }) })
            HER_PROV_INNER_LINK -> world.copy(worldLinks = world.worldLinks.filterNot { it.id == id })
            HER_PROV_INNER_PROPOSAL -> world.copy(proposals = world.proposals.filterNot { it.id == id })
            else -> world
        }
        // Drop links whose endpoints no longer exist; never leave dangling graph edges.
        val ids = mapOf(
            "interest" to next.interests.map { it.id }.toSet(), "belief" to next.beliefs.map { it.id }.toSet(),
            "goal" to next.goals.map { it.id }.toSet(), "open_thread" to next.openThreads.map { it.id }.toSet()
        )
        val links = next.worldLinks.filter {
            ids[it.sourceType]?.contains(it.sourceId) == true && ids[it.targetType]?.contains(it.targetId) == true
        }
        return next.copy(
            worldLinks = links,
            beliefs = reconcileBeliefContradictions(next.beliefs, links)
        )
    }

    private fun targetsFor(provType: String): String? = when (provType) {
        HER_PROV_INNER_INTEREST -> HER_INNER_TYPE_INTEREST
        HER_PROV_INNER_BELIEF -> HER_INNER_TYPE_BELIEF
        HER_PROV_INNER_GOAL -> HER_INNER_TYPE_GOAL
        HER_PROV_INNER_THREAD -> HER_INNER_TYPE_OPEN_THREAD
        HER_PROV_INNER_LINK -> HER_INNER_TYPE_WORLD_LINK
        else -> null
    }

    /** Recompute one object from surviving verified evidence (used by Provenance ERASURE). */
    internal fun recomputeFromEvidence(
        world: HerInnerWorldState,
        provType: String,
        targetId: String,
        evidence: List<HerCognitionEvidence>,
        now: Long,
        allowRaise: Boolean = false
    ): HerInnerWorldState {
        if (evidence.isEmpty()) return removeNode(world, provType, targetId)
        val anchors = evidence.flatMap { it.anchors }.distinct()
        val independent = evidence.map { it.sourceKey }.distinct().size
        fun minOld(old: Float, value: Float) = if (allowRaise) value else min(old, value)
        return when (provType) {
            HER_PROV_INNER_INTEREST -> {
                val old = world.interests.firstOrNull { it.id == targetId } ?: return world
                val avg = evidence.map { it.contribution[HER_INNER_CHANGE_STRENGTH] ?: 0f }.average().toFloat()
                val strength = clamp(minOld(old.strength, avg))
                world.copy(interests = world.interests.map {
                    if (it.id != targetId) it else it.copy(
                        strength = strength, sourceIds = anchors,
                        confidence = minOld(old.confidence, interestConfidenceForEvidence(independent)),
                        status = if (old.status == HerInterestStatus.ARCHIVED) it.status else if (strength < 0.08f) HerInterestStatus.DORMANT else if (independent >= 1) HerInterestStatus.ACTIVE else it.status,
                        updatedAt = now
                    )
                })
            }
            HER_PROV_INNER_BELIEF -> {
                val old = world.beliefs.firstOrNull { it.id == targetId } ?: return world
                val contradictionIds = world.worldLinks
                    .filter {
                        it.relationType == HerInnerWorldRelationType.CONTRADICTS &&
                            it.status != HerWorldLinkStatus.INVALID &&
                            it.targetType == HER_INNER_TYPE_BELIEF && it.targetId == targetId
                    }
                    .map { it.sourceId }.filter { it.isNotBlank() }.distinct()
                val contradictory = contradictionIds.isNotEmpty()
                val conf = minOld(old.confidence, beliefConfidenceForEvidence(independent))
                val status = when {
                    old.status == HerBeliefStatus.SUPERSEDED || old.status == HerBeliefStatus.INVALID -> old.status
                    contradictory -> HerBeliefStatus.CONFLICTED
                    independent >= 2 -> HerBeliefStatus.ADOPTED
                    else -> HerBeliefStatus.CANDIDATE
                }
                world.copy(beliefs = world.beliefs.map {
                    if (it.id != targetId) it else it.copy(
                        evidenceIds = anchors, confidence = conf,
                        contradictionIds = contradictionIds, status = status, updatedAt = now
                    )
                })
            }
            HER_PROV_INNER_GOAL -> {
                val old = world.goals.firstOrNull { it.id == targetId } ?: return world
                world.copy(goals = world.goals.map {
                    if (it.id != targetId) it else it.copy(
                        evidenceIds = anchors, priority = clamp(minOld(old.priority, evidence.map { e -> e.contribution[HER_INNER_CHANGE_PRIORITY] ?: old.priority }.average().toFloat())),
                        updatedAt = now
                    )
                })
            }
            HER_PROV_INNER_THREAD -> {
                val old = world.openThreads.firstOrNull { it.id == targetId } ?: return world
                world.copy(openThreads = world.openThreads.map {
                    if (it.id != targetId) it else it.copy(
                        evidenceIds = anchors, importance = clamp(minOld(old.importance, evidence.map { e -> e.contribution[HER_INNER_CHANGE_IMPORTANCE] ?: old.importance }.average().toFloat())),
                        updatedAt = now
                    )
                })
            }
            HER_PROV_INNER_LINK -> {
                val old = world.worldLinks.firstOrNull { it.id == targetId } ?: return world
                val s = clamp(minOld(old.strength, evidence.map { it.contribution[HER_INNER_CHANGE_STRENGTH] ?: 0f }.average().toFloat()))
                world.copy(worldLinks = world.worldLinks.map {
                    if (it.id != targetId) it else it.copy(
                        evidenceIds = anchors, strength = s,
                        confidence = clamp(minOld(old.confidence, beliefConfidenceForEvidence(independent))),
                        status = if (old.status == HerWorldLinkStatus.CONFIRMED && independent >= 2) old.status else if (s < 0.12f) HerWorldLinkStatus.WEAKENED else HerWorldLinkStatus.CANDIDATE,
                        updatedAt = now
                    )
                })
            }
            HER_PROV_INNER_PROPOSAL -> world.copy(proposals = world.proposals.map {
                if (it.id != targetId) it else it.copy(evidenceIds = anchors, confidence = minOld(it.confidence, beliefConfidenceForEvidence(independent)))
            })
            else -> world
        }
    }
}
