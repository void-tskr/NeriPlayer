package moe.ouom.neriplayer.receipt.core.internal.innerworld

import com.dsh.unzip.ui.her.*

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import kotlin.math.abs

/**
 * 1.7.0 cognition facade. All authoritative changes go through HerState and the
 * existing StateCoordinator; ScopeLocal data is keyed by Scope and derived
 * projections are computed on demand only for an authorized access.
 */
internal object PrologueHerCognition {
    internal const val SIMULATION_NOTICE =
        "以下情绪/神经调制/自我参数是角色行为模拟，不是真实生理或心理诊断。"

    internal fun normalize(state: HerState): HerState {
        val current = state.cognition
        @Suppress("USELESS_CAST")
        val scopes = current.scopes.mapNotNull { (scopeId, raw) ->
            val id = scopeId.trim()
            if (id.isBlank()) null else {
                val rawWorld = raw.innerWorld as HerInnerWorldState?
                val inner = PrologueHerInnerWorldEngine.normalize(
                    rawWorld ?: PrologueHerInnerWorldEngine.empty(id), id
                )
                id to PrologueHerCognitionEngine.normalizeScope(raw.copy(scopeId = id, innerWorld = inner))
            }
        }.toMap()
        // CharacterGlobal must never carry private Scope-derived data.
        val safeGlobal = HerCognitionGlobalState(
            schemaVersion = HER_COGNITION_SCHEMA_VERSION,
            disclaimer = HER_COGNITION_DISCLAIMER,
            neutralBaseline = true
        )
        val base = state.copy(cognition = current.copy(
            schemaVersion = HER_COGNITION_SCHEMA_VERSION,
            global = safeGlobal,
            scopes = scopes
        ))
        val synced = scopes.mapValues { (_, scope) ->
            val linked = PrologueHerCognitionEngine.syncLinks(scope, base)
            PrologueHerProvenance.reconcile(linked, base)
        }
        return base.copy(cognition = base.cognition.copy(scopes = synced))
    }

    internal fun advance(state: HerState, scopeId: String, now: Long, asleep: Boolean = false, energy: Float = 1f): HerState {
        if (scopeId.isBlank()) return state
        val current = state.cognition.scopes[scopeId] ?: return state
        val ticked = PrologueHerCognitionEngine.tick(current, now, asleep, energy)
        var inner = PrologueHerInnerWorldEngine.advance(ticked.innerWorld, now, scopeId)
        if (asleep) inner = inner.copy(timeState = inner.timeState.copy(lastMaintenanceAt = now))
        val advanced = ticked.copy(innerWorld = inner)
        return normalize(state.copy(
            cognition = state.cognition.copy(scopes = state.cognition.scopes + (scopeId to advanced))
        ))
    }

    internal fun applyInputEvent(
        state: HerState,
        scopeId: String,
        eventId: String,
        text: String,
        appraisal: HerCognitiveAppraisal? = null,
        recalledMemoryIds: List<String> = emptyList(),
        recalledEventIds: List<String> = emptyList(),
        now: Long = System.currentTimeMillis(),
        sourceMessageId: String? = eventId
    ): HerState {
        if (scopeId.isBlank() || eventId.isBlank()) return state
        val existing = state.cognition.scopes[scopeId] ?: HerCognitionScopeState(scopeId = scopeId)
        if (eventId in existing.processedEvents) return state
        val source = PrologueHerProvenance.sourceDraft(state, scopeId, eventId, sourceMessageId)
        var scope = PrologueHerCognitionEngine.tick(existing, now)
        // Check due self-predictions against authoritative context before adding another.
        scope = PrologueHerCognitionEngine.checkForesee(scope, now, state).first
        val safe = PrologueHerCognitionEngine.normalizeAppraisal(appraisal)
            ?: PrologueHerCognitionEngine.ruleAppraisal(text)
        // Recall re-evocation happens before the new event settles.
        val (afterReevoke, reevoked) = PrologueHerCognitionEngine.reevokeLinks(
            scope, recalledMemoryIds, recalledEventIds, now
        )
        scope = afterReevoke
        if (recalledMemoryIds.isNotEmpty() || recalledEventIds.isNotEmpty()) {
            scope = PrologueHerCognitionEngine.noteKnowing(
                scope, safe.about.ifBlank { "记忆检索" }, 0.6f, got = reevoked.isNotEmpty(),
                now = now, source = source
            )
        }
        val before = scope.emotion.dims
        scope = PrologueHerCognitionEngine.applyEvent(scope, safe, now, source = source)
        val gainDims = PrologueHerCognitionEngine.normalizeEmotions(
            scope.emotion.dims.mapValues { (name, after) ->
                ((after - (before[name] ?: 0f)).coerceAtLeast(0f))
            }.filterValues { it > 0.0001f }
        )
        val linkedState = state.copy(cognition = state.cognition.copy(scopes = state.cognition.scopes + (scopeId to scope)))
        scope = PrologueHerCognitionEngine.createLinkForEvent(
            scope, linkedState, sourceMessageId, gainDims, now, source = source
        )
        // Bounded automatic self-prediction (one hour) is checked on the next event/Sleep.
        val dominant = scope.emotion.dims.entries.maxByOrNull { it.value }?.takeIf { it.value > 0.05f }
        if (dominant != null) {
            scope = PrologueHerCognitionEngine.foresee(
                scope, "feel", emotion = dominant.key, hours = 1f,
                sure = (0.5f + 0.25f * (dominant.value / 0.5f)).coerceIn(0.5f, 0.85f),
                yes = true, now = now, calibrate = true, source = source
            ).first
        }
        scope = scope.copy(processedEvents = PrologueHerCognitionEngine.appendProcessed(scope, eventId), updatedAt = now)
        return normalize(state.copy(
            cognition = state.cognition.copy(scopes = state.cognition.scopes + (scopeId to scope))
        ))
    }

    internal fun markUnderstood(state: HerState, scopeId: String, now: Long): HerState {
        val current = state.cognition.scopes[scopeId] ?: return state
        val updated = current.copy(
            selfModel = current.selfModel.copy(
                needs = PrologueHerCognitionEngine.noteUnderstood(current.selfModel.needs)
            ),
            emotion = PrologueHerCognitionEngine.tick(current, now).emotion,
            updatedAt = now
        )
        return normalize(state.copy(cognition = state.cognition.copy(scopes = state.cognition.scopes + (scopeId to updated))))
    }

    internal fun reappraise(state: HerState, scopeId: String, now: Long, strength: Float = 1f): HerState {
        val current = state.cognition.scopes[scopeId] ?: return state
        val ticked = PrologueHerCognitionEngine.tick(current, now)
        val updated = PrologueHerCognitionEngine.reappraise(ticked, now, strength)
        return normalize(state.copy(cognition = state.cognition.copy(scopes = state.cognition.scopes + (scopeId to updated))))
    }

    internal fun noteAgency(
        state: HerState, scopeId: String, name: String, label: String, success: Boolean, now: Long,
        sourceMessageId: String? = null
    ): HerState {
        val current = state.cognition.scopes[scopeId] ?: HerCognitionScopeState(scopeId = scopeId)
        val ticked = PrologueHerCognitionEngine.tick(current, now)
        val source = sourceMessageId?.takeIf { it.isNotBlank() }?.let {
            PrologueHerProvenance.sourceDraft(state, scopeId, it, it)
        }
        val updated = PrologueHerCognitionEngine.noteAgency(ticked, name, label, success, now, source)
        return normalize(state.copy(cognition = state.cognition.copy(scopes = state.cognition.scopes + (scopeId to updated))))
    }

    internal fun foresight(
        state: HerState, scopeId: String, kind: String, text: String, emotion: String?,
        hours: Float, sure: Float, yes: Boolean, now: Long, calibrate: Boolean = false,
        sourceMessageId: String? = null
    ): Pair<HerState, HerSelfPrediction?> {
        val current = state.cognition.scopes[scopeId] ?: HerCognitionScopeState(scopeId = scopeId)
        val ticked = PrologueHerCognitionEngine.tick(current, now)
        val source = sourceMessageId?.takeIf { it.isNotBlank() }?.let {
            PrologueHerProvenance.sourceDraft(state, scopeId, it, it)
        }
        val (scope, prediction) = PrologueHerCognitionEngine.foresee(
            ticked, kind, text, emotion, hours, sure, yes, now, calibrate, source = source
        )
        val next = normalize(state.copy(cognition = state.cognition.copy(scopes = state.cognition.scopes + (scopeId to scope))))
        return next to prediction
    }

    internal fun checkPredictions(state: HerState, scopeId: String, now: Long): Pair<HerState, List<HerSelfPrediction>> {
        val current = state.cognition.scopes[scopeId] ?: return state to emptyList()
        val ticked = PrologueHerCognitionEngine.tick(current, now)
        val (scope, checked) = PrologueHerCognitionEngine.checkForesee(ticked, now, state)
        val next = normalize(state.copy(cognition = state.cognition.copy(scopes = state.cognition.scopes + (scopeId to scope))))
        return next to checked
    }

    internal fun noteKnowing(
        state: HerState, scopeId: String, text: String, fok: Float, got: Boolean, now: Long,
        sourceMessageId: String? = null
    ): HerState {
        val current = state.cognition.scopes[scopeId] ?: HerCognitionScopeState(scopeId = scopeId)
        val ticked = PrologueHerCognitionEngine.tick(current, now)
        val source = sourceMessageId?.takeIf { it.isNotBlank() }?.let {
            PrologueHerProvenance.sourceDraft(state, scopeId, it, it)
        }
        val updated = PrologueHerCognitionEngine.noteKnowing(ticked, text, fok, got, now, source)
        return normalize(state.copy(cognition = state.cognition.copy(scopes = state.cognition.scopes + (scopeId to updated))))
    }

    internal fun confidenceAdjusted(state: HerState, scopeId: String, text: String, seed: Float): Float {
        val scope = state.cognition.scopes[scopeId] ?: return seed.coerceIn(0f, 1f)
        return PrologueHerCognitionEngine.feelingOfKnowing(scope, seed)
    }

    internal fun ruminate(state: HerState, scopeId: String, now: Long): HerState {
        val scope = state.cognition.scopes[scopeId] ?: return state
        val ticked = PrologueHerCognitionEngine.tick(scope, now)
        val nextScope = PrologueHerCognitionEngine.ruminate(ticked, now, PrologueHerCognitionEngine.effects(ticked).ruminationRisk)
        return normalize(state.copy(cognition = state.cognition.copy(scopes = state.cognition.scopes + (scopeId to nextScope))))
    }

    internal fun interruptRumination(state: HerState, scopeId: String): HerState {
        val scope = state.cognition.scopes[scopeId] ?: return state
        val nextScope = PrologueHerCognitionEngine.interruptRumination(scope)
        return normalize(state.copy(cognition = state.cognition.copy(scopes = state.cognition.scopes + (scopeId to nextScope))))
    }

    internal fun sleepMaintenance(state: HerState, scopeId: String, now: Long): HerState {
        val current = state.cognition.scopes[scopeId] ?: return normalize(state)
        val maintained = PrologueHerCognitionEngine.sleepMaintenance(current, state, now)
        return normalize(state.copy(
            cognition = state.cognition.copy(scopes = state.cognition.scopes + (scopeId to maintained))
        ))
    }

    internal fun eraseReferences(state: HerState, tombstone: HerMemoryErasureTombstone): HerState {
        if (tombstone.scopeId.isBlank()) return state
        val erasedIds = buildSet {
            add(tombstone.memoryId)
            addAll(tombstone.removedMemoryIds)
            addAll(tombstone.removedEventIds)
            addAll(tombstone.sourceMessageIds)
        }.filter { it.isNotBlank() }.toSet()
        val scopes = state.cognition.scopes.mapValues { (scopeId, scope) ->
            if (scopeId != tombstone.scopeId) return@mapValues scope
            // Validate corrupted provenance before selection, while treating tombstone
            // IDs as still-resolvable so precise removal is classified correctly.
            val sanitized = PrologueHerProvenance.reconcile(scope, state, allowIds = erasedIds)
            val updated = PrologueHerProvenance.eraseScope(sanitized, state, tombstone, tombstone.createdAt)
            if (updated == scope) scope else updated.copy(updatedAt = tombstone.createdAt)
        }
        return normalize(state.copy(cognition = state.cognition.copy(scopes = scopes)))
    }

    internal fun project(
        state: HerState,
        access: HerAccessContext?,
        now: Long = System.currentTimeMillis()
    ): HerCognitionProjection? {
        val scopeId = access?.scopeId?.takeIf { it.isNotBlank() } ?: return null
        if (scopeId == HER_SCOPE_UNRESOLVED || !access.canReadScope(scopeId)) return null
        val scope = state.cognition.scopes[scopeId] ?: return null
        val advanced = PrologueHerCognitionEngine.tick(scope, now)
        val effects = PrologueHerCognitionEngine.effects(advanced)
        val neutral = advanced.emotion.dims.values.all { it < 0.01f } &&
            advanced.emotion.pent.values.all { it < 0.01f } &&
            abs(advanced.emotion.mood) < 0.01f &&
            abs((advanced.neurochem.transmitters[HER_CHEM_DA] ?: 0.5f) - 0.5f) < 0.01f &&
            abs((advanced.neurochem.transmitters[HER_CHEM_NE] ?: 0.5f) - 0.5f) < 0.01f &&
            abs((advanced.neurochem.transmitters[HER_CHEM_HT] ?: 0.5f) - 0.5f) < 0.01f
        if (neutral) return null
        return PrologueHerCognitionEngine.projectScope(advanced, scopeId, now)
    }

    internal fun trace(
        state: HerState,
        access: HerAccessContext?,
        now: Long = System.currentTimeMillis(),
        appraisal: HerCognitiveAppraisal? = null,
        reevokedMemoryIds: List<String> = emptyList()
    ): HerCognitionTrace {
        val scopeId = access?.scopeId
        if (access == null || scopeId.isNullOrBlank() || scopeId == HER_SCOPE_UNRESOLVED ||
            !access.canReadScope(scopeId)
        ) {
            return HerCognitionTrace(appraisalSource = appraisal?.source.orEmpty())
        }
        val scope = state.cognition.scopes[scopeId]
            ?: return HerCognitionTrace(appraisalSource = appraisal?.source.orEmpty())
        val projection = project(state, access, now)
        val summary = projection?.promptSummary ?: "模拟内在状态：平静"
        return HerCognitionTrace(
            mood = scope.emotion.mood,
            valence = projection?.valence ?: 0f,
            arousal = projection?.arousal ?: 0f,
            emotions = scope.emotion.dims,
            appraisalSource = appraisal?.source.orEmpty(),
            fallback = appraisal == null || appraisal.source == "rule",
            reevokedMemoryIds = reevokedMemoryIds,
            summary = summary
        )
    }

    internal fun promptLine(state: HerState, access: HerAccessContext?, now: Long = System.currentTimeMillis()): String? =
        project(state, access, now)?.promptSummary

    /** Parse optional Decision-LLM structured appraisal; unknown fields/emotions are discarded. */
    internal fun parseAppraisalFromJson(json: JsonObject?): HerCognitiveAppraisal? {
        if (json == null) return null
        val sourceObject = when {
            json.get("appraisal")?.isJsonObject == true -> json.getAsJsonObject("appraisal")
            json.get("cognitiveAppraisal")?.isJsonObject == true -> json.getAsJsonObject("cognitiveAppraisal")
            json.has("feelings") || json.has("userFeels") -> json
            else -> null
        } ?: return null
        fun parseMap(key: String): Map<String, Float> {
            val element = sourceObject.get(key) ?: return emptyMap()
            if (!element.isJsonObject) return emptyMap()
            val out = LinkedHashMap<String, Float>()
            for ((name, value) in element.asJsonObject.entrySet()) {
                if (name !in PrologueHerCognitionEngine.NATURE) continue
                val number = runCatching { value.asFloat }.getOrNull() ?: continue
                if (!number.isFinite()) continue
                val clamped = number.coerceIn(0f, 1f)
                if (clamped > 0.0001f) out[name] = clamped
            }
            return out
        }
        val about = runCatching { sourceObject.get("about")?.takeIf { !it.isJsonNull }?.asString }.getOrNull()
            ?.trim()?.take(80).orEmpty()
        val hold = runCatching {
            sourceObject.get("hold")?.takeIf { !it.isJsonNull }?.asBoolean
        }.getOrNull() ?: false
        val cues = runCatching {
            val arr = sourceObject.get("cues") as? JsonArray ?: return@runCatching emptyList()
            arr.mapNotNull { el ->
                runCatching { el.takeIf { !it.isJsonNull }?.asString }.getOrNull()
                    ?.trim()?.take(40)?.takeIf { it.isNotBlank() }
            }.take(8)
        }.getOrNull().orEmpty()
        return PrologueHerCognitionEngine.normalizeAppraisal(
            HerCognitiveAppraisal(
                feelings = parseMap("feelings"),
                userFeels = parseMap("userFeels"),
                about = about, hold = hold, cues = cues, source = "model"
            )
        )
    }
}
