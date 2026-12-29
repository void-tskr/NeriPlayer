package moe.ouom.neriplayer.receipt.core.internal.innerworld

import com.dsh.unzip.ui.her.*

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * 1.7.0-precise: per-source evidence and deterministic targeted erasure.
 * No new database/store is used; provenance lives in the encrypted Scope state.
 */
internal object PrologueHerProvenance {
    private const val MAX_EVIDENCE = 1200
    private const val MAX_AUDITS = 30
    private const val MAX_ANCESTORS_ITER = 6
    /** Bounded explicit-incomplete target markers; overflow degrades to Scope-wide "*". */
    private const val MAX_INCOMPLETE_TARGETS = 1200
    private const val INCOMPLETE_ALL = "*"

    internal data class HerProvenanceCapacity(
        val evidence: List<HerCognitionEvidence>,
        val incompleteTargets: List<String>,
        val pendingIncompleteTargets: List<String>
    )

    private fun addIncompleteMarkers(existing: List<String>, keys: Collection<String>): List<String> {
        val merged = LinkedHashSet<String>()
        existing.filter { it.isNotBlank() }.forEach { merged += it }
        if (INCOMPLETE_ALL in merged) return listOf(INCOMPLETE_ALL)
        for (key in keys) {
            if (key.isBlank()) continue
            if (key == INCOMPLETE_ALL) return listOf(INCOMPLETE_ALL)
            merged += key
        }
        return if (merged.size <= MAX_INCOMPLETE_TARGETS) merged.toList()
        else listOf(INCOMPLETE_ALL)
    }

    /**
     * Bounded evidence retention. Never silently drops evidence: every evicted entry
     * is recorded as an explicitly incomplete target (and pending aggregate
     * reconciliation), so later ERASURE conservatively downgrades it. If even target
     * keys cannot fit, the bounded "*" sentinel marks the whole Scope incomplete.
     */
    internal fun governEvidenceCapacity(
        evidence: List<HerCognitionEvidence>,
        incompleteTargets: List<String>,
        pendingIncompleteTargets: List<String>
    ): HerProvenanceCapacity {
        if (evidence.size <= MAX_EVIDENCE) {
            return HerProvenanceCapacity(evidence, incompleteTargets, pendingIncompleteTargets)
        }
        val overflow = evidence.size - MAX_EVIDENCE
        val evicted = evidence.take(overflow)
        val kept = evidence.drop(overflow)
        val evictedKeys = evicted.map { targetKey(it.targetType, it.targetId) }
        return HerProvenanceCapacity(
            evidence = kept,
            incompleteTargets = addIncompleteMarkers(incompleteTargets, evictedKeys),
            pendingIncompleteTargets = addIncompleteMarkers(pendingIncompleteTargets, evictedKeys)
        )
    }

    internal fun targetKey(type: String, id: String): String = "$type:$id"

    internal fun careTargetId(text: String): String = text.trim().take(40)

    internal fun conflictTargetId(c: HerCognitiveConflict): String =
        c.id.ifBlank { "legacy-${c.label.hashCode()}-${c.at}" }

    internal fun agencyLogTargetId(e: HerAgencyLogEntry): String =
        e.id.ifBlank { "legacy-${e.text.hashCode()}-${e.at}" }

    internal fun sourceDraft(
        state: HerState, scopeId: String, eventId: String, sourceMessageId: String?
    ): HerCognitionSourceDraft {
        val source = sourceMessageId?.trim()?.takeIf { it.isNotBlank() }
            ?: eventId.trim().takeIf { it.isNotBlank() }
            ?: return HerCognitionSourceDraft()
        val anchors = LinkedHashSet<HerCognitionSourceRef>()
        val message = state.messages.firstOrNull { it.id == source && it.scopeId == scopeId }
        val validMessage = message != null && message.content != "[已删除]" &&
            message.provenanceStatus != HER_PROVENANCE_QUARANTINED
        val referenced = state.memories.any {
            it.scopeId == scopeId && it.lifecycle != HER_MEMORY_LIFECYCLE_REVOKED &&
                it.lifecycle != HER_MEMORY_LIFECYCLE_EXPIRED &&
                (it.sourceMessageId == source || it.sourceMessageIds.contains(source))
        } || state.events.any {
            it.scopeId == scopeId && isUsableEvidenceEvent(it) &&
                (it.sourceMessageId == source || it.sourceMessageIds.contains(source))
        }
        if (validMessage || referenced) anchors += HerCognitionSourceRef(HER_PROV_MESSAGE, source)
        for (memory in state.memories) {
            if (memory.scopeId == scopeId &&
                (memory.sourceMessageId == source || memory.sourceMessageIds.contains(source)) &&
                memory.lifecycle != HER_MEMORY_LIFECYCLE_REVOKED
            ) anchors += HerCognitionSourceRef(HER_PROV_MEMORY, memory.id)
        }
        for (event in state.events) {
            if (event.scopeId == scopeId &&
                (event.sourceMessageId == source || event.sourceMessageIds.contains(source)) &&
                isUsableEvidenceEvent(event)
            ) anchors += HerCognitionSourceRef(HER_PROV_EVENT, event.id)
        }
        return HerCognitionSourceDraft(sourceKey = source, anchors = anchors.toList())
    }

    internal fun recordEvidence(
        provenance: HerCognitionProvenance,
        targetType: String,
        targetId: String,
        source: HerCognitionSourceDraft?,
        contribution: Map<String, Float> = emptyMap(),
        text: String = "",
        now: Long,
        dependsOn: List<String> = emptyList(),
        forceUnverified: Boolean = false
    ): HerCognitionProvenance {
        val depKeys = dependsOn.map { it.trim() }.filter { it.isNotBlank() }.distinct()
        val depEvidence = depKeys.flatMap { key ->
            provenance.evidence.filter {
                it.verified && targetKey(it.targetType, it.targetId) == key
            }
        }
        val depCovered = depKeys.all { key ->
            provenance.evidence.any { it.verified && targetKey(it.targetType, it.targetId) == key }
        }
        val usedSource = source?.sourceKey?.trim().orEmpty()
        val usedAnchors = source?.anchors.orEmpty().filter { it.kind.isNotBlank() && it.id.isNotBlank() }.distinct()
        val derived = depKeys.isNotEmpty()
        val verified = when {
            forceUnverified -> false
            derived -> depCovered && depEvidence.flatMap { it.anchors }.distinct().isNotEmpty()
            usedSource.isNotBlank() && usedAnchors.isNotEmpty() -> true
            else -> false
        }
        val sourceKey = when {
            derived -> "dep:" + depKeys.joinToString("+") + ":" + targetType + ":" + targetId
            usedSource.isNotBlank() && usedAnchors.isNotEmpty() -> usedSource
            else -> "unverified:$targetType:$targetId"
        }
        val anchors = when {
            !verified -> emptyList()
            derived -> depEvidence.flatMap { it.anchors }.distinct()
            else -> usedAnchors
        }
        val existing = provenance.evidence.firstOrNull {
            it.targetType == targetType && it.targetId == targetId &&
                it.sourceKey == sourceKey && it.dependsOn == depKeys
        }
        val evidence = HerCognitionEvidence(
            id = existing?.id ?: newHerId("cev"),
            targetType = targetType,
            targetId = targetId,
            sourceKey = sourceKey,
            anchors = anchors,
            verified = verified,
            contribution = contribution.filterValues { it.isFinite() },
            text = text.take(80),
            dependsOn = depKeys,
            recordedAt = now
        )
        // Replace same contribution; never append duplicate source evidence.
        val filtered = provenance.evidence.filterNot {
            it.targetType == targetType && it.targetId == targetId &&
                it.sourceKey == sourceKey && it.dependsOn == depKeys
        }
        val capacity = governEvidenceCapacity(
            filtered + evidence,
            provenance.incompleteTargets,
            provenance.pendingIncompleteTargets
        )
        return provenance.copy(
            schemaVersion = HER_PROVENANCE_SCHEMA_VERSION,
            evidence = capacity.evidence,
            incompleteTargets = capacity.incompleteTargets,
            pendingIncompleteTargets = capacity.pendingIncompleteTargets
        )
    }

    internal fun verifiedEvidence(
        provenance: HerCognitionProvenance, targetType: String, targetId: String
    ): List<HerCognitionEvidence> =
        provenance.evidence.filter {
            it.verified && it.targetType == targetType && it.targetId == targetId
        }

    internal fun anchorsOfTarget(
        provenance: HerCognitionProvenance, targetType: String, targetId: String
    ): List<HerCognitionSourceRef> =
        verifiedEvidence(provenance, targetType, targetId).flatMap { it.anchors }.distinct()

    private fun innerWorldOf(scope: HerCognitionScopeState): HerInnerWorldState {
        @Suppress("USELESS_CAST")
        val raw = (scope.innerWorld as HerInnerWorldState?) ?: PrologueHerInnerWorldEngine.empty(scope.scopeId)
        val id = scope.scopeId.trim()
        return if (id.isNotBlank()) PrologueHerInnerWorldEngine.normalize(raw, id) else raw
    }

    internal fun targetExists(scope: HerCognitionScopeState, targetType: String, targetId: String): Boolean =
        when (targetType) {
            HER_PROV_EMOTION_LINK -> scope.memoryLinks.any { it.id == targetId }
            HER_PROV_RUMINATION -> scope.emotion.ruminationId == targetId
            HER_PROV_CARE -> scope.psyche.cares.any { it.text == targetId }
            HER_PROV_HABIT -> scope.psyche.habits.containsKey(targetId)
            HER_PROV_PREDICTION -> scope.selfModel.predictions.any { it.id == targetId }
            HER_PROV_CONFLICT -> scope.selfModel.conflicts.any { conflictTargetId(it) == targetId }
            HER_PROV_AGENCY -> scope.selfModel.agency.containsKey(targetId)
            HER_PROV_AGENCY_LOG -> scope.selfModel.agencyLog.any { agencyLogTargetId(it) == targetId }
            HER_PROV_KNOWLEDGE -> targetId == "knowledge" &&
                (scope.selfModel.knowledge.count > 0 || scope.selfModel.knowledge.bias != 0f ||
                    scope.selfModel.knowledge.lastText.isNotBlank())
            HER_PROV_CALIBRATION -> scope.selfModel.calibration.containsKey(targetId)
            HER_PROV_USED_ACT -> scope.psyche.usedActs.containsKey(targetId)
            HER_PROV_INNER_INTEREST -> innerWorldOf(scope).interests.any { it.id == targetId }
            HER_PROV_INNER_BELIEF -> innerWorldOf(scope).beliefs.any { it.id == targetId }
            HER_PROV_INNER_GOAL -> innerWorldOf(scope).goals.any { it.id == targetId }
            HER_PROV_INNER_THREAD -> innerWorldOf(scope).openThreads.any { it.id == targetId }
            HER_PROV_INNER_LINK -> innerWorldOf(scope).worldLinks.any { it.id == targetId }
            HER_PROV_INNER_PROPOSAL -> innerWorldOf(scope).proposals.any { it.id == targetId }
            else -> false
        }

    private fun linkRefs(link: HerEmotionMemoryLink): List<HerCognitionSourceRef> {
        val refs = ArrayList<HerCognitionSourceRef>()
        link.sourceMessageId?.takeIf { it.isNotBlank() }?.let {
            refs += HerCognitionSourceRef(HER_PROV_MESSAGE, it)
        }
        link.memoryIds.filter { it.isNotBlank() }.forEach {
            refs += HerCognitionSourceRef(HER_PROV_MEMORY, it)
        }
        link.eventIds.filter { it.isNotBlank() }.forEach {
            refs += HerCognitionSourceRef(HER_PROV_EVENT, it)
        }
        return refs.distinct()
    }

    private fun validateAnchors(
        state: HerState, scopeId: String, anchors: List<HerCognitionSourceRef>, sourceKey: String,
        allowIds: Set<String> = emptySet()
    ): List<HerCognitionSourceRef> {
        val mergedTo = LinkedHashMap<String, String>()
        for (m in state.memories) for (from in m.mergedFromIds) if (from.isNotBlank()) mergedTo[from] = m.id
        fun resolveMemory(id: String): String? {
            var cur = id
            var hops = 0
            while (hops++ < 4) {
                val next = mergedTo[cur] ?: break
                if (next == cur) break
                cur = next
            }
            return cur
        }
        val result = LinkedHashSet<HerCognitionSourceRef>()
        for (ref in anchors) {
            if (ref.id.isBlank()) return emptyList()
            when (ref.kind) {
                HER_PROV_MEMORY -> {
                    val id = resolveMemory(ref.id) ?: ref.id
                    val memory = state.memories.firstOrNull { it.id == id && it.scopeId == scopeId }
                    val valid = ref.id in allowIds || id in allowIds || (memory != null &&
                        memory.lifecycle != HER_MEMORY_LIFECYCLE_REVOKED &&
                        memory.lifecycle != HER_MEMORY_LIFECYCLE_EXPIRED)
                    if (!valid) return emptyList()
                    result += HerCognitionSourceRef(HER_PROV_MEMORY, id)
                }
                HER_PROV_EVENT -> {
                    val event = state.events.firstOrNull { it.id == ref.id && it.scopeId == scopeId }
                    if (!(ref.id in allowIds || (event != null && isUsableEvidenceEvent(event)))) {
                        return emptyList()
                    }
                    result += HerCognitionSourceRef(HER_PROV_EVENT, ref.id)
                }
                HER_PROV_MESSAGE -> {
                    if (ref.id in allowIds) {
                        result += HerCognitionSourceRef(HER_PROV_MESSAGE, ref.id)
                        continue
                    }
                    val message = state.messages.firstOrNull { it.id == ref.id && it.scopeId == scopeId }
                    val validMessage = message != null && message.content != "[已删除]" &&
                        message.provenanceStatus != HER_PROVENANCE_QUARANTINED
                    val referenced = state.memories.any {
                        it.scopeId == scopeId && it.lifecycle != HER_MEMORY_LIFECYCLE_REVOKED &&
                            it.lifecycle != HER_MEMORY_LIFECYCLE_EXPIRED &&
                            (it.sourceMessageId == ref.id || it.sourceMessageIds.contains(ref.id))
                    } || state.events.any {
                        it.scopeId == scopeId && isUsableEvidenceEvent(it) &&
                            (it.sourceMessageId == ref.id || it.sourceMessageIds.contains(ref.id))
                    }
                    if (!(validMessage || referenced)) return emptyList()
                    result += HerCognitionSourceRef(HER_PROV_MESSAGE, ref.id)
                }
                else -> return emptyList()
            }
        }
        // Runtime source expansion: a memory/event created after the input event joins
        // the same verified evidence so later deletion still reaches this contribution.
        if (sourceKey.isNotBlank() && !sourceKey.startsWith("unverified:") &&
            !sourceKey.startsWith("dep:") && !sourceKey.startsWith("legacy-link:")
        ) {
            for (memory in state.memories) {
                if (memory.scopeId == scopeId && memory.lifecycle != HER_MEMORY_LIFECYCLE_REVOKED &&
                    memory.lifecycle != HER_MEMORY_LIFECYCLE_EXPIRED &&
                    (memory.sourceMessageId == sourceKey || memory.sourceMessageIds.contains(sourceKey))
                ) result += HerCognitionSourceRef(HER_PROV_MEMORY, memory.id)
            }
            for (event in state.events) {
                if (event.scopeId == scopeId && isUsableEvidenceEvent(event) &&
                    (event.sourceMessageId == sourceKey || event.sourceMessageIds.contains(sourceKey))
                ) result += HerCognitionSourceRef(HER_PROV_EVENT, event.id)
            }
        }
        return result.toList()
    }

    /** Normal-path reconciliation: refresh anchors, derive anchors, prune corrupt evidence,
     *  process capacity-evicted evidence exactly once, and recompute/drop targets whose
     *  verified evidence changed (revoke/expire/merge/capacity eviction). */
    internal fun reconcile(
        scope: HerCognitionScopeState, state: HerState, allowIds: Set<String> = emptySet()
    ): HerCognitionScopeState {
        val prov = scope.provenance.copy(schemaVersion = HER_PROVENANCE_SCHEMA_VERSION)
        val preByTarget = prov.evidence.filter { it.verified }.groupBy {
            targetKey(it.targetType, it.targetId)
        }
        val direct = ArrayList<HerCognitionEvidence>()
        for (e in prov.evidence) {
            if (!targetExists(scope, e.targetType, e.targetId)) continue
            if (!e.verified) {
                direct += e.copy(anchors = emptyList())
                continue
            }
            if (e.dependsOn.isNotEmpty()) {
                direct += e
                continue
            }
            if (e.targetType == HER_PROV_RUMINATION) {
                direct += e
                continue
            }
            val anchors = validateAnchors(state, scope.scopeId, e.anchors, e.sourceKey, allowIds)
            if (anchors.isEmpty()) continue
            direct += e.copy(anchors = anchors)
        }
        val resolved = LinkedHashMap<String, HerCognitionEvidence>()
        for (e in direct) {
            if (e.dependsOn.isEmpty()) {
                resolved[evidenceKey(e)] = e
                continue
            }
            val deps = e.dependsOn
            val depEvidence = deps.flatMap { dep ->
                direct.filter { it.verified && targetKey(it.targetType, it.targetId) == dep }
            }
            val covered = deps.all { dep ->
                direct.any { it.verified && targetKey(it.targetType, it.targetId) == dep }
            }
            if (!covered) continue
            val anchors = depEvidence.flatMap { it.anchors }.distinct()
            if (anchors.isEmpty()) continue
            val fixed = e.copy(verified = true, anchors = anchors)
            resolved[evidenceKey(fixed)] = fixed
        }
        // Capacity is enforced before any target state is published; evicted targets
        // stay explicitly incomplete and are reconciled below.
        val capacity = governEvidenceCapacity(
            resolved.values.toList(),
            prov.incompleteTargets,
            prov.pendingIncompleteTargets
        )
        val trimmed = capacity.evidence
        val incompleteAfter = capacity.incompleteTargets
        val pendingAfter = capacity.pendingIncompleteTargets
        val postByTarget = trimmed.filter { it.verified }.groupBy {
            targetKey(it.targetType, it.targetId)
        }
        var out = scope.copy(
            provenance = prov.copy(
                schemaVersion = HER_PROVENANCE_SCHEMA_VERSION,
                evidence = trimmed,
                incompleteTargets = incompleteAfter,
                pendingIncompleteTargets = pendingAfter
            )
        )
        val preKeys = preByTarget.keys
        val affected = preKeys.filter { key ->
            val before = preByTarget[key].orEmpty()
            val after = postByTarget[key].orEmpty()
            before.size != after.size ||
                before.map { evidenceKey(it) + "|" + it.anchors.joinToString(",") { a -> a.kind + ":" + a.id } } !=
                after.map { evidenceKey(it) + "|" + it.anchors.joinToString(",") { a -> a.kind + ":" + a.id } }
        }
        if (affected.isNotEmpty()) {
            val removed = ArrayList<Pair<String, String>>()
            val recomputed = ArrayList<Pair<String, String>>()
            for (key in affected) {
                val part = splitTargetKey(key) ?: continue
                val (type, id) = part
                if (!targetExists(out, type, id)) continue
                val after = postByTarget[key].orEmpty()
                if (after.isEmpty()) {
                    out = removeTarget(out, type, id)
                    removed += type to id
                } else {
                    out = recomputeTarget(
                        out, type, id, after,
                        maxOf(scope.updatedAt, after.maxOfOrNull { it.recordedAt } ?: 0L)
                    )
                    recomputed += type to id
                }
            }
            val audit = HerCognitionErasureAudit(
                tombstoneId = "normalize-invalidated-source",
                mode = "SOURCE_INVALIDATED",
                // Invalidated/exhausted verified sources are never reported as precise success.
                preciseRemoved = 0,
                recomputed = recomputed.size,
                downgradedCleared = removed.size,
                removedByType = removed.groupingBy { it.first }.eachCount().toMap(),
                recomputedByType = recomputed.groupingBy { it.first }.eachCount().toMap(),
                at = maxOf(scope.updatedAt, trimmed.maxOfOrNull { it.recordedAt } ?: 0L)
            )
            out = out.copy(
                provenance = out.provenance.copy(
                    evidence = out.provenance.evidence.filter {
                        targetExists(out, it.targetType, it.targetId) &&
                            (it.verified || postByTarget[targetKey(it.targetType, it.targetId)].isNullOrEmpty())
                    },
                    erasureAudits = (out.provenance.erasureAudits + audit).takeLast(MAX_AUDITS)
                )
            )
        }
        // Pending capacity evictions are processed once: recompute exactly from the
        // retained evidence (allowRaise=false would leave evicted influence), or remove
        // a target that no longer has any verified source. Persist incomplete markers
        // so the next ERASURE must downgrade instead of claiming precision.
        if (pendingAfter.isNotEmpty()) {
            val capacityRemoved = ArrayList<Pair<String, String>>()
            val capacityRecomputed = ArrayList<Pair<String, String>>()
            val pendingTargets: List<Pair<String, String>> = if (INCOMPLETE_ALL in pendingAfter) {
                enumerateTargets(out)
            } else {
                pendingAfter.mapNotNull { splitTargetKey(it) }.distinct()
            }
            for ((type, id) in pendingTargets) {
                if (!targetExists(out, type, id)) continue
                val key = targetKey(type, id)
                val retained = postByTarget[key].orEmpty().filter { it.verified }
                out = if (retained.isEmpty()) {
                    capacityRemoved += type to id
                    removeTarget(out, type, id)
                } else {
                    val before = out
                    val candidate = recomputeTarget(
                        out, type, id, retained, stableRecomputeTime(out, type, id),
                        allowRaise = true
                    )
                    if (candidate != before) {
                        capacityRecomputed += type to id
                        candidate
                    } else before
                }
            }
            // Removed targets must not retain stale evidence in the same published state.
            val retainedEvidence = out.provenance.evidence.filter {
                targetExists(out, it.targetType, it.targetId)
            }
            val audit = HerCognitionErasureAudit(
                tombstoneId = "capacity-governance",
                mode = "SOURCE_INCOMPLETE",
                preciseRemoved = 0,
                recomputed = capacityRecomputed.size,
                downgradedCleared = capacityRemoved.size,
                removedByType = capacityRemoved.groupingBy { it.first }.eachCount().toMap(),
                recomputedByType = capacityRecomputed.groupingBy { it.first }.eachCount().toMap(),
                at = maxOf(scope.updatedAt, trimmed.maxOfOrNull { it.recordedAt } ?: 0L)
            )
            out = out.copy(
                provenance = out.provenance.copy(
                    evidence = retainedEvidence,
                    pendingIncompleteTargets = emptyList(),
                    erasureAudits = (out.provenance.erasureAudits + audit).takeLast(MAX_AUDITS)
                )
            )
        }
        return out
    }

    private fun splitTargetKey(key: String): Pair<String, String>? {
        val idx = key.indexOf(':')
        if (idx <= 0 || idx == key.lastIndex) return null
        return key.substring(0, idx) to key.substring(idx + 1)
    }

    private fun stableRecomputeTime(scope: HerCognitionScopeState, type: String, id: String): Long =
        when (type) {
            HER_PROV_EMOTION_LINK ->
                scope.memoryLinks.firstOrNull { it.id == id }?.updatedAt ?: scope.updatedAt
            HER_PROV_CONFLICT ->
                scope.selfModel.conflicts.firstOrNull { conflictTargetId(it) == id }?.advancedAt ?: scope.updatedAt
            HER_PROV_INNER_INTEREST -> innerWorldOf(scope).interests.firstOrNull { it.id == id }?.updatedAt ?: scope.updatedAt
            HER_PROV_INNER_BELIEF -> innerWorldOf(scope).beliefs.firstOrNull { it.id == id }?.updatedAt ?: scope.updatedAt
            HER_PROV_INNER_GOAL -> innerWorldOf(scope).goals.firstOrNull { it.id == id }?.updatedAt ?: scope.updatedAt
            HER_PROV_INNER_THREAD -> innerWorldOf(scope).openThreads.firstOrNull { it.id == id }?.updatedAt ?: scope.updatedAt
            HER_PROV_INNER_LINK -> innerWorldOf(scope).worldLinks.firstOrNull { it.id == id }?.updatedAt ?: scope.updatedAt
            HER_PROV_INNER_PROPOSAL -> innerWorldOf(scope).proposals.firstOrNull { it.id == id }?.appliedAt
                ?: innerWorldOf(scope).proposals.firstOrNull { it.id == id }?.createdAt ?: scope.updatedAt
            else -> scope.updatedAt
        }

    private fun evidenceKey(e: HerCognitionEvidence): String =
        "${e.targetType}|${e.targetId}|${e.sourceKey}|${e.dependsOn.joinToString("+")}"

    private fun enumerateTargets(scope: HerCognitionScopeState): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>()
        scope.memoryLinks.forEach { out += HER_PROV_EMOTION_LINK to it.id }
        scope.emotion.ruminationId?.let { out += HER_PROV_RUMINATION to it }
        scope.psyche.cares.forEach { out += HER_PROV_CARE to careTargetId(it.text) }
        scope.psyche.habits.keys.forEach { out += HER_PROV_HABIT to it }
        scope.selfModel.predictions.forEach { out += HER_PROV_PREDICTION to it.id }
        scope.selfModel.conflicts.forEach { out += HER_PROV_CONFLICT to conflictTargetId(it) }
        scope.selfModel.agency.keys.forEach { out += HER_PROV_AGENCY to it }
        scope.selfModel.agencyLog.forEach { out += HER_PROV_AGENCY_LOG to agencyLogTargetId(it) }
        if (scope.selfModel.knowledge.count > 0 || scope.selfModel.knowledge.bias != 0f ||
            scope.selfModel.knowledge.lastText.isNotBlank()
        ) out += HER_PROV_KNOWLEDGE to "knowledge"
        scope.selfModel.calibration.keys.forEach { out += HER_PROV_CALIBRATION to it }
        scope.psyche.usedActs.keys.forEach { out += HER_PROV_USED_ACT to it }
        val iw = innerWorldOf(scope)
        iw.interests.forEach { out += HER_PROV_INNER_INTEREST to it.id }
        iw.beliefs.forEach { out += HER_PROV_INNER_BELIEF to it.id }
        iw.goals.forEach { out += HER_PROV_INNER_GOAL to it.id }
        iw.openThreads.forEach { out += HER_PROV_INNER_THREAD to it.id }
        iw.worldLinks.forEach { out += HER_PROV_INNER_LINK to it.id }
        iw.proposals.forEach { out += HER_PROV_INNER_PROPOSAL to it.id }
        return out.distinct()
    }

    internal fun legacyFallback(
        scope: HerCognitionScopeState, tombstone: HerMemoryErasureTombstone, now: Long
    ): HerCognitionScopeState {
        val targets = enumerateTargets(scope)
        val byType = targets.groupingBy { it.first }.eachCount().toMap()
        val audit = HerCognitionErasureAudit(
            tombstoneId = tombstone.id, mode = "LEGACY_FALLBACK",
            downgradedCleared = targets.size, removedByType = byType, at = now
        )
        return scope.copy(
            emotion = scope.emotion.copy(ruminationId = null, ruminationLoad = 0f),
            psyche = scope.psyche.copy(cares = emptyList(), habits = emptyMap(), usedActs = emptyMap()),
            selfModel = scope.selfModel.copy(
                agency = emptyMap(), agencyLog = emptyList(), predictions = emptyList(),
                conflicts = emptyList(), knowledge = HerKnowledgeCalibration(), calibration = emptyMap()
            ),
            memoryLinks = emptyList(),
            innerWorld = PrologueHerInnerWorldEngine.empty(scope.scopeId),
            provenance = HerCognitionProvenance(
                schemaVersion = HER_PROVENANCE_SCHEMA_VERSION,
                evidence = emptyList(), legacyUnverifiedTargets = emptyList(),
                erasureAudits = (scope.provenance.erasureAudits + audit).takeLast(MAX_AUDITS)
            )
        )
    }

    /**
     * Precise per-source erasure for one Scope. Returns updated Scope and audit
     * counts; never touches another Scope. Unknown/legacy targets are cleared as
     * an explicit downgrade, never reported as precise success.
     */
    internal fun eraseScope(
        scope: HerCognitionScopeState,
        state: HerState,
        tombstone: HerMemoryErasureTombstone,
        now: Long
    ): HerCognitionScopeState {
        if (state.schemaVersion < HER_COGNITION_PROVENANCE_SCHEMA_VERSION) {
            return legacyFallback(scope, tombstone, now)
        }
        val erasedIds = buildSet {
            add(tombstone.memoryId)
            addAll(tombstone.removedMemoryIds)
            addAll(tombstone.removedEventIds)
            addAll(tombstone.sourceMessageIds)
        }.filter { it.isNotBlank() }.toSet()
        val allTargets = enumerateTargets(scope)
        val allKeys = allTargets.map { targetKey(it.first, it.second) }.toSet()
        val preEvidence = scope.provenance.evidence
        // Legacy corrupted/oversized provenance cannot be locally proven safe.
        if (preEvidence.size > MAX_EVIDENCE) return legacyFallback(scope, tombstone, now)
        val legacyKeys = scope.provenance.legacyUnverifiedTargets.toSet()
        val incompleteKeys = (scope.provenance.incompleteTargets +
            scope.provenance.pendingIncompleteTargets)
            .map { it.trim() }.filter { it.isNotBlank() }.toSet()
        val scopeIncomplete = INCOMPLETE_ALL in incompleteKeys
        val incompleteDowngradeKeys = if (scopeIncomplete) allKeys else allKeys.filter { it in incompleteKeys }
        // Incomplete-source targets can never be claimed as precise, regardless of
        // whether the current tombstone matches their retained anchors.
        val downgradeKeys = legacyKeys + incompleteDowngradeKeys
        val preciseHadVerified = preEvidence.filter { it.verified }
            .map { targetKey(it.targetType, it.targetId) }.toSet()

        // 1) Remove direct contributions whose concrete anchors are affected.
        val direct = ArrayList<HerCognitionEvidence>()
        for (e in preEvidence) {
            val key = targetKey(e.targetType, e.targetId)
            if (!e.verified) continue
            if (key in downgradeKeys) continue
            if (e.dependsOn.isNotEmpty()) {
                direct += e
                continue
            }
            if (e.anchors.any { it.id in erasedIds }) continue
            direct += e
        }
        val removed = LinkedHashSet<String>()
        downgradeKeys.filter { it in allKeys }.forEach { removed += it }
        // Targets that existed before any evidence and are not covered by verified
        // evidence are legacy/unverified (downgrade, never precise).
        val unverifiedExisting = allKeys.filter { key ->
            preEvidence.none { it.verified && targetKey(it.targetType, it.targetId) == key }
        }
        unverifiedExisting.forEach { removed += it }

        var evidence = direct.toMutableList()
        var changed = true
        var iterations = 0
        while (changed && iterations++ < MAX_ANCESTORS_ITER) {
            changed = false
            val nextEvidence = ArrayList<HerCognitionEvidence>()
            for (e in evidence) {
                val key = targetKey(e.targetType, e.targetId)
                if (key in removed) { changed = true; continue }
                if (e.dependsOn.isEmpty()) {
                    nextEvidence += e
                    continue
                }
                val depsOk = e.dependsOn.all { dep ->
                    dep !in removed && evidence.any {
                        it.verified && targetKey(it.targetType, it.targetId) == dep
                    }
                }
                if (!depsOk) { changed = true; continue }
                val depAnchors = e.dependsOn.flatMap { dep ->
                    evidence.filter { it.verified && targetKey(it.targetType, it.targetId) == dep }
                        .flatMap { it.anchors }
                }.distinct()
                if (depAnchors.isEmpty()) { changed = true; continue }
                val fixed = e.copy(verified = true, anchors = depAnchors)
                if (fixed != e) changed = true
                nextEvidence += fixed
            }
            evidence = nextEvidence
            val noVerified = allKeys.filter { key ->
                key !in removed && evidence.none {
                    it.verified && targetKey(it.targetType, it.targetId) == key
                }
            }
            if (noVerified.isNotEmpty()) {
                removed += noVerified
                evidence = evidence.filterNot {
                    targetKey(it.targetType, it.targetId) in removed
                }.toMutableList()
                changed = true
            }
        }
        val surviving = evidence.filter {
            targetKey(it.targetType, it.targetId) !in removed && it.verified
        }
        val preByTarget = preEvidence.groupBy { targetKey(it.targetType, it.targetId) }
        val nowByTarget = surviving.groupBy { targetKey(it.targetType, it.targetId) }
        val changedTargets = (preByTarget.keys + nowByTarget.keys).filter { key ->
            val before = preByTarget[key].orEmpty()
            val after = nowByTarget[key].orEmpty()
            before.size != after.size ||
                before.map { evidenceKey(it) + "|" + it.anchors.joinToString(",") { a -> a.kind + ":" + a.id } } !=
                after.map { evidenceKey(it) + "|" + it.anchors.joinToString(",") { a -> a.kind + ":" + a.id } }
        }.toSet()
        val removedTargets = allTargets.filter { targetKey(it.first, it.second) in removed }
        val recomputedTargets = allTargets.filter {
            val key = targetKey(it.first, it.second)
            key !in removed && key in changedTargets
        }

        var out = scope
        for ((type, id) in removedTargets) out = removeTarget(out, type, id)
        for ((type, id) in recomputedTargets) {
            out = recomputeTarget(out, type, id, nowByTarget[targetKey(type, id)].orEmpty(), now)
        }
        val removedByType = removedTargets.groupingBy { it.first }.eachCount().toMap()
        val recomputedByType = recomputedTargets.groupingBy { it.first }.eachCount().toMap()
        val preciseRemoved = removedTargets.count {
            val key = targetKey(it.first, it.second)
            key in preciseHadVerified && key !in downgradeKeys
        }
        // Explicit incomplete markers without a surviving target still count as a
        // conservative downgrade and must clear, never silently succeed as PRECISE.
        val staleIncompleteMarkers = when {
            incompleteKeys.isEmpty() -> 0
            scopeIncomplete -> if (allTargets.isEmpty()) 1 else 0
            else -> incompleteKeys.count { key -> key != INCOMPLETE_ALL && key !in allKeys }
        }
        val downgraded = removedTargets.size - preciseRemoved + staleIncompleteMarkers
        if (incompleteKeys.isEmpty() && removedTargets.isEmpty() &&
            recomputedTargets.isEmpty() && preEvidence == surviving
        ) {
            return scope
        }
        val mode = if (downgraded > 0) "PRECISE_WITH_DOWNGRADE" else "PRECISE"
        val audit = HerCognitionErasureAudit(
            tombstoneId = tombstone.id, mode = mode,
            preciseRemoved = preciseRemoved, recomputed = recomputedTargets.size,
            downgradedCleared = downgraded,
            removedByType = removedByType, recomputedByType = recomputedByType, at = now
        )
        val remainingEvidence = surviving.filterNot {
            targetKey(it.targetType, it.targetId) in removed
        }
        return out.copy(
            provenance = out.provenance.copy(
                schemaVersion = HER_PROVENANCE_SCHEMA_VERSION,
                evidence = remainingEvidence,
                legacyUnverifiedTargets = emptyList(),
                incompleteTargets = emptyList(),
                pendingIncompleteTargets = emptyList(),
                erasureAudits = (out.provenance.erasureAudits + audit).takeLast(MAX_AUDITS)
            )
        )
    }

    private fun removeTarget(scope: HerCognitionScopeState, type: String, id: String): HerCognitionScopeState =
        when (type) {
            HER_PROV_EMOTION_LINK -> scope.copy(
                memoryLinks = scope.memoryLinks.filterNot { it.id == id },
                emotion = if (scope.emotion.ruminationId == id) scope.emotion.copy(
                    ruminationId = null, ruminationLoad = 0f
                ) else scope.emotion
            )
            HER_PROV_RUMINATION -> if (scope.emotion.ruminationId == id) scope.copy(
                emotion = scope.emotion.copy(ruminationId = null, ruminationLoad = 0f)
            ) else scope
            HER_PROV_CARE -> scope.copy(psyche = scope.psyche.copy(
                cares = scope.psyche.cares.filterNot { careTargetId(it.text) == id }
            ))
            HER_PROV_HABIT -> scope.copy(psyche = scope.psyche.copy(habits = scope.psyche.habits - id))
            HER_PROV_PREDICTION -> scope.copy(selfModel = scope.selfModel.copy(
                predictions = scope.selfModel.predictions.filterNot { it.id == id }
            ))
            HER_PROV_CONFLICT -> scope.copy(selfModel = scope.selfModel.copy(
                conflicts = scope.selfModel.conflicts.filterNot { conflictTargetId(it) == id }
            ))
            HER_PROV_AGENCY -> scope.copy(selfModel = scope.selfModel.copy(
                agency = scope.selfModel.agency - id
            ))
            HER_PROV_AGENCY_LOG -> scope.copy(selfModel = scope.selfModel.copy(
                agencyLog = scope.selfModel.agencyLog.filterNot { agencyLogTargetId(it) == id }
            ))
            HER_PROV_KNOWLEDGE -> if (id == "knowledge") scope.copy(
                selfModel = scope.selfModel.copy(knowledge = HerKnowledgeCalibration())
            ) else scope
            HER_PROV_CALIBRATION -> scope.copy(selfModel = scope.selfModel.copy(
                calibration = scope.selfModel.calibration - id
            ))
            HER_PROV_USED_ACT -> scope.copy(psyche = scope.psyche.copy(usedActs = scope.psyche.usedActs - id))
            HER_PROV_INNER_INTEREST, HER_PROV_INNER_BELIEF, HER_PROV_INNER_GOAL,
            HER_PROV_INNER_THREAD, HER_PROV_INNER_LINK, HER_PROV_INNER_PROPOSAL ->
                scope.copy(innerWorld = PrologueHerInnerWorldEngine.removeNode(innerWorldOf(scope), type, id))
            else -> scope
        }

    private fun recomputeTarget(
        scope: HerCognitionScopeState,
        type: String,
        id: String,
        evidence: List<HerCognitionEvidence>,
        now: Long,
        allowRaise: Boolean = false
    ): HerCognitionScopeState {
        if (evidence.isEmpty()) return removeTarget(scope, type, id)
        return when (type) {
            HER_PROV_EMOTION_LINK -> {
                val old = scope.memoryLinks.firstOrNull { it.id == id } ?: return scope
                val dims = LinkedHashMap<String, Float>()
                for (e in evidence) for ((k, v) in e.contribution) {
                    if (k.startsWith("d:")) {
                        val name = k.removePrefix("d:")
                        dims[name] = clampFloat((dims[name] ?: 0f) + v)
                    }
                }
                val anchors = evidence.flatMap { it.anchors }.distinct()
                val message = anchors.lastOrNull { it.kind == HER_PROV_MESSAGE }?.id
                val memoryIds = anchors.filter { it.kind == HER_PROV_MEMORY }.map { it.id }.distinct()
                val eventIds = anchors.filter { it.kind == HER_PROV_EVENT }.map { it.id }.distinct()
                val intensity = max(
                    dims.values.maxOrNull() ?: 0f,
                    evidence.maxOf { it.contribution["intensity"] ?: 0f }
                ).coerceIn(0f, 1f)
                val newIntensity = if (allowRaise) intensity else {
                    min(old.intensity.coerceAtLeast(0f), max(intensity, dims.values.maxOrNull() ?: 0f))
                        .takeIf { it > 0f } ?: intensity
                }
                val newLink = old.copy(
                    sourceMessageId = message ?: old.sourceMessageId,
                    memoryIds = memoryIds.ifEmpty { old.memoryIds },
                    eventIds = eventIds.ifEmpty { old.eventIds },
                    dims = dims,
                    intensity = newIntensity,
                    updatedAt = now
                )
                scope.copy(memoryLinks = scope.memoryLinks.map { if (it.id == id) newLink else it })
            }
            HER_PROV_CARE -> {
                val old = scope.psyche.cares.firstOrNull { careTargetId(it.text) == id } ?: return scope
                val sorted = evidence.sortedBy { it.recordedAt }
                var weight = 0.5f
                var valSum = 0f
                var count = 0
                var at = old.at
                for (e in sorted) {
                    val intensity = (e.contribution["intensity"] ?: 0f).coerceIn(0f, 1f)
                    val valence = (e.contribution["valence"] ?: 0f).coerceIn(-1f, 1f)
                    if (count == 0) weight = (0.5f + 0.3f * intensity).coerceIn(0f, 1f)
                    else weight = (weight + 0.3f * intensity * 0.25f).coerceIn(0f, 1f)
                    valSum = if (count == 0) valence else valSum * 0.7f + valence * 0.3f
                    count++
                    at = max(at, e.recordedAt)
                }
                val newWeight = if (allowRaise) weight.coerceAtLeast(0.05f)
                else min(old.weight, weight).coerceAtLeast(0.05f)
                val newItem = old.copy(
                    weight = newWeight,
                    valence = valSum, count = count, at = at
                )
                scope.copy(psyche = scope.psyche.copy(cares = scope.psyche.cares.map {
                    if (careTargetId(it.text) == id) newItem else it
                }))
            }
            HER_PROV_HABIT -> {
                val old = scope.psyche.habits[id] ?: return scope
                val sorted = evidence.sortedBy { it.recordedAt }
                val replayed = PrologueHerCognitionEngine.replayHabit(sorted.map {
                    Triple(
                        it.contribution["peak"] ?: 0f,
                        it.contribution["valenceVal"] ?: 1f,
                        it.recordedAt
                    )
                })
                // Normal deletion recompute never increases already-decayed observed
                // habit; capacity eviction recomputes exactly from retained sources.
                val fixed = if (allowRaise) replayed else replayed.copy(
                    n = min(old.n.coerceAtLeast(0f), replayed.n),
                    s = min(old.s.coerceAtLeast(0f), replayed.s),
                    burst = min(old.burst.coerceAtLeast(0f), replayed.burst),
                    otherBurst = min(old.otherBurst.coerceAtLeast(0f), replayed.otherBurst)
                )
                scope.copy(psyche = scope.psyche.copy(habits = scope.psyche.habits + (id to fixed)))
            }
            HER_PROV_PREDICTION -> scope // survival is the recomputation criterion for predictions
            HER_PROV_CONFLICT -> {
                val old = scope.selfModel.conflicts.firstOrNull { conflictTargetId(it) == id } ?: return scope
                val sumPull = evidence.sumOf { (it.contribution["pull"] ?: 0f).toDouble() }.toFloat()
                val pull = if (allowRaise) sumPull.coerceIn(0f, 1f)
                else min(old.pull.coerceAtLeast(0f), sumPull.coerceIn(0f, 1f))
                scope.copy(selfModel = scope.selfModel.copy(conflicts = scope.selfModel.conflicts.map {
                    if (conflictTargetId(it) == id) it.copy(pull = pull, advancedAt = now) else it
                }))
            }
            HER_PROV_AGENCY -> {
                val old = scope.selfModel.agency[id] ?: return scope
                val sorted = evidence.sortedBy { it.recordedAt }
                var expected = 0.5f
                var count = 0
                var hit = 0
                var label = old.label
                for (e in sorted) {
                    val actual = (e.contribution["actual"] ?: 0f).coerceIn(0f, 1f)
                    expected = (expected + 0.25f * (actual - expected)).coerceIn(0f, 1f)
                    count++
                    if (actual >= 0.5f) hit++
                    if (e.text.isNotBlank()) label = e.text
                }
                val updated = old.copy(label = label, expected = expected, count = count, hit = hit)
                scope.copy(selfModel = scope.selfModel.copy(agency = scope.selfModel.agency + (id to updated)))
            }
            HER_PROV_AGENCY_LOG -> scope
            HER_PROV_KNOWLEDGE -> {
                if (id != "knowledge") return scope
                val old = scope.selfModel.knowledge
                val sorted = evidence.sortedBy { it.recordedAt }
                var bias = 0f
                var count = 0
                var right = 0
                var last = old
                for (e in sorted) {
                    val fok = (e.contribution["fok"] ?: 0f).coerceIn(0f, 1f)
                    val gotF = (e.contribution["got"] ?: 0f).coerceIn(0f, 1f)
                    bias = (bias + 0.15f * (gotF - fok)).coerceIn(-1f, 1f)
                    count++
                    if ((e.contribution["right"] ?: 0f) >= 0.5f) right++
                    last = last.copy(
                        lastText = e.text.take(40), lastFok = fok, lastGot = gotF >= 0.5f,
                        lastAt = e.recordedAt
                    )
                }
                val boundedBias = if (allowRaise) bias
                else if (abs(bias) > abs(old.bias)) old.bias else bias
                val updated = last.copy(bias = boundedBias, count = count, right = right)
                scope.copy(selfModel = scope.selfModel.copy(knowledge = updated))
            }
            HER_PROV_CALIBRATION -> {
                val count = evidence.sumOf { (it.contribution["count"] ?: 1f).toInt().coerceAtLeast(1) }
                val hit = evidence.sumOf { (it.contribution["hit"] ?: 0f).toInt().coerceAtLeast(0) }
                scope.copy(selfModel = scope.selfModel.copy(
                    calibration = scope.selfModel.calibration + (id to HerCalibrationCount(count, hit))
                ))
            }
            HER_PROV_USED_ACT -> scope.copy(psyche = scope.psyche.copy(
                usedActs = scope.psyche.usedActs + (id to evidence.sumOf { (it.contribution["count"] ?: 1f).toInt() })
            ))
            HER_PROV_INNER_INTEREST, HER_PROV_INNER_BELIEF, HER_PROV_INNER_GOAL,
            HER_PROV_INNER_THREAD, HER_PROV_INNER_LINK, HER_PROV_INNER_PROPOSAL -> {
                val current = innerWorldOf(scope)
                val next = PrologueHerInnerWorldEngine.recomputeFromEvidence(
                    current, type, id, evidence, now, allowRaise
                )
                if (next == current) scope else scope.copy(innerWorld = next)
            }
            else -> scope
        }
    }

    private fun clampFloat(v: Float): Float =
        if (!v.isFinite()) 0f else v.coerceIn(0f, 1f)
}
