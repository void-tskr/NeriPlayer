package moe.ouom.neriplayer.receipt.core.internal.innerworld

import com.dsh.unzip.ui.her.*

import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Pure, deterministic, Kotlin-native implementation of the mechanisms described
 * in Prologue 1.7.0 planning and in Lianxi commit
 * c2e5126e4c595a6ed6d939630ee5cdfd7b2bd78c (emotion/neurochem/psyche/self).
 *
 * No Node runtime, timer, host loop, external database or parallel Retriever is
 * used. All output is role-simulation state, not a medical/physiological claim.
 */
internal object PrologueHerCognitionEngine {
    internal const val DISCLAIMER = HER_COGNITION_DISCLAIMER
    internal const val PENT_MAX_HOLD = 0.7f
    internal const val REEVOKE_FRACTION = 0.1f
    internal const val REEVOKE_WEAK_EXTRACTION = 0.5f
    internal const val MAX_LINK_DIMS = 13
    internal const val MAX_LINKS = 120
    internal const val MAX_PROCESSED = 256
    internal const val MAX_PREDICTIONS = 40
    internal const val MAX_CONFLICTS = 30
    internal const val MAX_CARES = 40
    internal const val MAX_HABITS = 160

    internal data class EmotionNature(
        val valence: Float,
        val onset: Float,
        val halfHours: Float,
        val quick: Float,
        val minutes: Float
    )

    internal val EMOTION_ORDER = listOf(
        "喜", "怒", "忧", "思", "悲", "恐", "惊", "羞愧", "内疚", "自豪", "感激", "孤单", "无聊"
    )

    internal val NATURE: Map<String, EmotionNature> = mapOf(
        "喜" to EmotionNature(1f, 0.9f, 3f, 0.44f, 14f),
        "怒" to EmotionNature(-0.7f, 0.9f, 2f, 0.60f, 10f),
        "忧" to EmotionNature(-0.6f, 0.6f, 4f, 0.35f, 22f),
        "思" to EmotionNature(0f, 0.7f, 1.5f, 0.56f, 12f),
        "悲" to EmotionNature(-1f, 0.6f, 4f, 0.34f, 18f),
        "恐" to EmotionNature(-0.8f, 0.9f, 1.5f, 0.65f, 6f),
        "惊" to EmotionNature(0f, 1f, 0.5f, 0.85f, 2f),
        "羞愧" to EmotionNature(-0.6f, 0.9f, 3f, 0.50f, 12f),
        "内疚" to EmotionNature(-0.7f, 0.6f, 5f, 0.30f, 20f),
        "自豪" to EmotionNature(0.8f, 0.8f, 3f, 0.42f, 16f),
        "感激" to EmotionNature(0.8f, 0.7f, 5f, 0.32f, 24f),
        "孤单" to EmotionNature(-0.6f, 0.5f, 6f, 0.25f, 25f),
        "无聊" to EmotionNature(-0.3f, 0.6f, 1f, 0.60f, 10f)
    )

    internal val AROUSAL: Map<String, Float> = mapOf(
        "喜" to 0.6f, "怒" to 0.9f, "忧" to 0.5f, "思" to 0.4f, "悲" to 0.2f,
        "恐" to 0.9f, "惊" to 1f, "羞愧" to 0.6f, "内疚" to 0.4f, "自豪" to 0.6f,
        "感激" to 0.3f, "孤单" to 0.2f, "无聊" to 0.1f
    )

    internal val NEGATIVE_EMOTIONS = listOf("怒", "忧", "悲", "恐", "羞愧", "内疚", "孤单")

    internal val DAMPEN: List<Triple<String, String, Float>> = listOf(
        Triple("喜", "悲", 0.5f), Triple("喜", "忧", 0.5f), Triple("喜", "孤单", 0.6f),
        Triple("悲", "喜", 0.4f), Triple("忧", "喜", 0.3f), Triple("恐", "思", 0.5f),
        Triple("恐", "喜", 0.3f), Triple("怒", "恐", 0.3f), Triple("感激", "怒", 0.5f),
        Triple("惊", "无聊", 0.8f), Triple("思", "无聊", 0.5f),
        Triple("自豪", "羞愧", 0.4f), Triple("羞愧", "自豪", 0.4f)
    )

    internal val CHEM_BASE: Map<String, Float> = mapOf(
        HER_CHEM_DA to 0.5f, HER_CHEM_NE to 0.5f, HER_CHEM_ACH to 0.5f,
        HER_CHEM_HT to 0.5f, HER_CHEM_CORTISOL to 0.2f, HER_CHEM_OXYTOCIN to 0.3f
    )
    internal val CHEM_HALF_HOURS: Map<String, Float> = mapOf(
        HER_CHEM_DA to 2f, HER_CHEM_NE to 1f, HER_CHEM_ACH to 12f, HER_CHEM_HT to 48f,
        HER_CHEM_CORTISOL to 12f, HER_CHEM_OXYTOCIN to 24f
    )
    private val TONE_HALF_HOURS = mapOf(
        HER_CHEM_DA to 3f, HER_CHEM_NE to 1.5f, HER_CHEM_ACH to 6f, HER_CHEM_HT to 24f,
        HER_CHEM_CORTISOL to 18f, HER_CHEM_OXYTOCIN to 36f
    )
    private val CHEM_REST_MINUTES = mapOf(
        HER_CHEM_DA to 10f, HER_CHEM_NE to 15f, HER_CHEM_ACH to 30f, HER_CHEM_HT to 30f,
        HER_CHEM_CORTISOL to 90f, HER_CHEM_OXYTOCIN to 55f
    )
    private val CHEM_DOSE = mapOf(
        HER_CHEM_DA to 0.32f, HER_CHEM_NE to 0.26f, HER_CHEM_ACH to 0.22f, HER_CHEM_HT to 0.12f,
        HER_CHEM_CORTISOL to 0.18f, HER_CHEM_OXYTOCIN to 0.16f
    )

    private fun clamp(value: Float, low: Float = 0f, high: Float = 1f): Float =
        if (value.isFinite()) value.coerceIn(low, high) else 0f

    private fun decay(dt: Double, half: Double): Float =
        if (!dt.isFinite() || dt <= 0 || half <= 0) 1f else 2.0.pow(-dt / half).toFloat()

    internal fun normalizeEmotions(raw: Map<String, Float>): Map<String, Float> =
        raw.entries.filter { it.key in NATURE }
            .associate { it.key to clamp(it.value) }
            .filterValues { it > 0.0001f }

    /** Rule fallback; no model/network required. */
    internal fun ruleAppraisal(text: String): HerCognitiveAppraisal {
        val t = text.trim()
        val feelings = LinkedHashMap<String, Float>()
        val userFeels = LinkedHashMap<String, Float>()
        fun add(map: MutableMap<String, Float>, name: String, v: Float) {
            map[name] = clamp((map[name] ?: 0f) + v)
        }
        val lower = t.lowercase()
        if (Regex("哈哈|嘿嘿|开心|高兴|太好了|喜欢|爱你|谢谢|感谢|棒|成功|顺利|赞").containsMatchIn(t) ||
            Regex("happy|thanks|great|love|success").containsMatchIn(lower)
        ) {
            add(feelings, "喜", 0.35f); add(feelings, "感激", 0.25f)
            add(userFeels, "喜", 0.3f)
        }
        if (Regex("生气|气死|讨厌|烦死|滚|混蛋|骗我|愤怒|恼火").containsMatchIn(t) ||
            Regex("angry|hate|furious").containsMatchIn(lower)
        ) {
            add(feelings, "怒", 0.45f); add(feelings, "悲", 0.15f)
            add(userFeels, "怒", 0.35f)
        }
        if (Regex("难过|伤心|想哭|失落|委屈|心碎|痛").containsMatchIn(t) ||
            Regex("sad|cry|hurt").containsMatchIn(lower)
        ) {
            add(feelings, "悲", 0.4f); add(feelings, "忧", 0.25f)
            add(userFeels, "悲", 0.35f)
        }
        if (Regex("担心|焦虑|害怕|不安|紧张|怎么办|会不会|怕").containsMatchIn(t) ||
            Regex("worried|anxious|afraid|scared").containsMatchIn(lower)
        ) {
            add(feelings, "忧", 0.35f); add(feelings, "恐", 0.25f)
            add(userFeels, "忧", 0.3f)
        }
        if (Regex("对不起|抱歉|我错了|内疚|愧疚").containsMatchIn(t) ||
            Regex("sorry|apolog").containsMatchIn(lower)
        ) {
            add(feelings, "内疚", 0.3f); add(feelings, "羞愧", 0.15f)
            add(userFeels, "内疚", 0.2f)
        }
        if (Regex("孤单|一个人|没人陪|寂寞|无聊").containsMatchIn(t) ||
            Regex("lonely|bored").containsMatchIn(lower)
        ) {
            add(feelings, "孤单", 0.3f); add(feelings, "无聊", 0.15f)
            add(userFeels, "孤单", 0.25f)
        }
        if (Regex("真的假的|竟然|居然|没想到|突然|惊").containsMatchIn(t) ||
            Regex("wow|really").containsMatchIn(lower)
        ) {
            add(feelings, "惊", 0.25f)
        }
        if (Regex("为什么|怎么办|想想|思考|怎么理解").containsMatchIn(t)) {
            add(feelings, "思", 0.2f)
        }
        if (Regex("你真棒|做得不错|厉害|骄傲").containsMatchIn(t)) {
            add(feelings, "自豪", 0.25f)
        }
        val negative = feelings.entries.sumOf { ((NATURE[it.key]?.valence ?: 0f) * it.value).toDouble() }.toFloat()
        val hold = negative < -0.15f && Regex("算了|没事|不想说|憋着|忍住").containsMatchIn(t)
        val cues = Regex("[\\p{IsHan}]{2,}|[A-Za-z0-9]{2,}").findAll(t).map { it.value }.take(8).toList()
        return HerCognitiveAppraisal(
            feelings = feelings, userFeels = userFeels,
            about = cues.firstOrNull().orEmpty().take(24),
            hold = hold, cues = cues, source = "rule"
        )
    }

    internal fun normalizeAppraisal(raw: HerCognitiveAppraisal?): HerCognitiveAppraisal? {
        if (raw == null) return null
        val feelings = normalizeEmotions(raw.feelings)
        val user = normalizeEmotions(raw.userFeels)
        val about = raw.about.trim().take(80)
        val cues = raw.cues.map { it.trim() }.filter { it.isNotBlank() }.distinct().take(8)
        if (feelings.isEmpty() && user.isEmpty() && about.isBlank() && cues.isEmpty()) return null
        return HerCognitiveAppraisal(
            feelings = feelings, userFeels = user, about = about,
            hold = raw.hold, cues = cues, source = raw.source.ifBlank { "model" }
        )
    }

    internal fun normalizeChemMap(raw: Map<String, Float>, defaults: Map<String, Float>): Map<String, Float> =
        defaults.keys.associateWith { key -> clamp(raw[key] ?: defaults.getValue(key)) }

    /** Fatigue/receptor-use counters default to zero, never to the chemical baseline. */
    private fun normalizeFatigueMap(raw: Map<String, Float>): Map<String, Float> =
        raw.entries.filter { it.key in CHEM_BASE }.mapNotNull { (key, value) ->
            val clamped = clamp(value, 0f, 10f)
            if (clamped > 0.0001f) key to clamped else null
        }.toMap()

    internal fun normalizeScope(scope: HerCognitionScopeState): HerCognitionScopeState {
        val em = scope.emotion
        val dims = normalizeEmotions(em.dims)
        val fast = normalizeEmotions(em.fastDims).filterKeys { dims.containsKey(it) }
        val pent = normalizeEmotions(em.pent).filterKeys { it in NEGATIVE_EMOTIONS }
        val stake = normalizeEmotions(em.stake).filterKeys { dims.containsKey(it) }
        val chem = scope.neurochem
        val normalizedScope = scope.copy(
            emotion = em.copy(
                dims = dims, fastDims = fast, mood = clamp(em.mood, -1f, 1f),
                drift = clamp(em.drift, -1f, 1f), pent = pent, stake = stake,
                freshWindowOpenedAt = em.freshWindowOpenedAt,
                ruminationLoad = clamp(em.ruminationLoad),
                legacyConfidence = clamp(em.legacyConfidence)
            ),
            neurochem = chem.copy(
                transmitters = normalizeChemMap(chem.transmitters, CHEM_BASE.filterKeys { it in setOf(HER_CHEM_DA, HER_CHEM_NE, HER_CHEM_ACH, HER_CHEM_HT) }),
                hormones = normalizeChemMap(chem.hormones, CHEM_BASE.filterKeys { it in setOf(HER_CHEM_CORTISOL, HER_CHEM_OXYTOCIN) }),
                tones = normalizeChemMap(chem.tones, CHEM_BASE),
                fatigueUp = normalizeFatigueMap(chem.fatigueUp),
                fatigueDown = normalizeFatigueMap(chem.fatigueDown)
            ),
            psyche = scope.psyche.copy(
                cares = scope.psyche.cares.filter { it.text.isNotBlank() }
                    .map { it.copy(weight = clamp(it.weight, 0f, 1f), valence = clamp(it.valence, -1f, 1f), count = it.count.coerceAtLeast(0)) }
                    .takeLast(MAX_CARES),
                habits = scope.psyche.habits.entries.filter { it.key.isNotBlank() }.toList().takeLast(MAX_HABITS)
                    .associate { it.key to it.value.copy(n = clamp(it.value.n, 0f, 10f), s = clamp(it.value.s, 0f, 10f), burst = clamp(it.value.burst), peak = clamp(it.value.peak)) },
                usedActs = scope.psyche.usedActs.filterValues { it > 0 }.entries.toList().takeLast(40).associate { it.key to it.value },
                chatDays = scope.psyche.chatDays.distinct().takeLast(120),
                turns = scope.psyche.turns.coerceAtLeast(0),
                reframeSkill = clamp(scope.psyche.reframeSkill)
            ),
            selfModel = normalizeSelf(scope.selfModel),
            memoryLinks = scope.memoryLinks
                .filter { it.id.isNotBlank() && it.scopeId == scope.scopeId }
                .map { link ->
                    val normalizedDims = normalizeEmotions(link.dims).entries.take(MAX_LINK_DIMS).associate { it.key to it.value }
                    link.copy(
                        dims = normalizedDims,
                        intensity = clamp(max(link.intensity, normalizedDims.values.maxOrNull() ?: 0f)),
                        confidence = clamp(link.confidence),
                        recallCount = link.recallCount.coerceAtLeast(0)
                    )
                }.takeLast(MAX_LINKS),
            processedEvents = scope.processedEvents.map { it.trim() }.filter { it.isNotBlank() }.distinct().takeLast(MAX_PROCESSED),
            updatedAt = scope.updatedAt
        )
        return normalizedScope
    }

    private fun normalizeSelf(self: HerSelfModelState): HerSelfModelState {
        val needs = self.needs
        val predictions = self.predictions.filter { it.id.isNotBlank() && it.kind in setOf("tired", "feel", "want", "do") }
            .map { it.copy(sure = clamp(it.sure), signal = clamp(it.signal), text = it.text.take(80), say = it.say.take(80)) }
            .takeLast(MAX_PREDICTIONS)
        val conflicts = self.conflicts.filter { it.label.isNotBlank() }
            .map { it.copy(pull = clamp(it.pull)) }.takeLast(MAX_CONFLICTS)
        return self.copy(
            agency = self.agency.entries.filter { it.key.isNotBlank() }.takeLast(40)
                .associate { it.key to it.value.copy(expected = clamp(it.value.expected), count = it.value.count.coerceAtLeast(0), hit = it.value.hit.coerceAtLeast(0)) },
            agencyLog = self.agencyLog.filter { it.text.isNotBlank() }.takeLast(40),
            needs = needs.copy(
                contactLevel = clamp(needs.contactLevel), understoodLevel = clamp(needs.understoodLevel),
                novelty = clamp(needs.novelty), setpoints = needs.setpoints.mapValues { clamp(it.value) },
                lastOffsets = needs.lastOffsets.mapValues { it.value.coerceIn(-1f, 1f) }
            ),
            knowledge = self.knowledge.copy(
                bias = clamp(self.knowledge.bias, -1f, 1f),
                count = self.knowledge.count.coerceAtLeast(0), right = self.knowledge.right.coerceAtLeast(0),
                lastText = self.knowledge.lastText.take(40), lastFok = clamp(self.knowledge.lastFok)
            ),
            predictions = predictions,
            nextPredictionId = self.nextPredictionId.coerceAtLeast(0),
            calibration = self.calibration.mapValues { it.value.copy(count = it.value.count.coerceAtLeast(0), hit = it.value.hit.coerceAtLeast(0)) },
            conflicts = conflicts
        )
    }

    internal fun neurochemLevel(neuro: HerNeurochemState, name: String): Float {
        val raw = (if (name in setOf(HER_CHEM_DA, HER_CHEM_NE, HER_CHEM_ACH, HER_CHEM_HT)) {
            neuro.transmitters[name]
        } else neuro.hormones[name]) ?: CHEM_BASE.getValue(name)
        val base = CHEM_BASE.getValue(name)
        val tone = neuro.tones[name] ?: base
        val adaptation = adaptValue(tone, base)
        return clamp(raw - (tone - base) * adaptation)
    }

    private fun adaptValue(value: Float, base: Float): Float {
        val denom = if (value > base) (1f - base) else base
        return if (denom <= 0f) 0f else clamp(abs(value - base) / denom)
    }

    internal fun neurochemEffects(neuro: HerNeurochemState): HerNeurochemEffects {
        val da = neurochemLevel(neuro, HER_CHEM_DA)
        val ne = neurochemLevel(neuro, HER_CHEM_NE)
        val ach = neurochemLevel(neuro, HER_CHEM_ACH)
        val ht = neurochemLevel(neuro, HER_CHEM_HT)
        val cortisol = neurochemLevel(neuro, HER_CHEM_CORTISOL)
        val oxytocin = neurochemLevel(neuro, HER_CHEM_OXYTOCIN)
        return HerNeurochemEffects(
            wanting = clamp(0.5f + da * 0.8f - cortisol * 0.15f),
            neSelect = clamp((ne - 0.5f) * 1.6f, -0.6f, 0.8f),
            novelBias = clamp(0.6f + ach * 0.8f),
            ruminationRisk = clamp((0.5f - ht) * 1.4f + cortisol * 0.3f + (ne - 0.5f) * 0.2f),
            tolerance = clamp(1.15f - cortisol * 0.35f + (ht - 0.5f) * 0.25f),
            stress = cortisol,
            bonding = clamp(0.45f + oxytocin)
        )
    }

    internal fun effects(scope: HerCognitionScopeState): HerNeurochemEffects = neurochemEffects(scope.neurochem)

    internal fun pulseChem(neuro: HerNeurochemState, name: String, amount: Float): HerNeurochemState {
        if (name !in CHEM_BASE || !amount.isFinite() || amount == 0f) return neuro
        val base = CHEM_BASE.getValue(name)
        val raw = (if (name in setOf(HER_CHEM_DA, HER_CHEM_NE, HER_CHEM_ACH, HER_CHEM_HT)) neuro.transmitters[name] else neuro.hormones[name]) ?: base
        val tone = neuro.tones[name] ?: base
        val side = if (amount > 0f) neuro.fatigueUp else neuro.fatigueDown
        val used = side[name] ?: 0f
        val request = amount.coerceIn(-0.25f, 0.25f)
        val dose = CHEM_DOSE.getValue(name)
        val remaining = 1f - used
        val attenuation = 1f - clamp(used) * 0.75f
        val room = if ((raw - base) * request > 0f) 1f - adaptValue(raw, base) else 1f
        val effective = request * attenuation * room
        val nextRaw = clamp(raw + effective)
        val nextTone = tone
        val nextSide = side + (name to clamp(used + abs(effective) / dose * 0.55f))
        val transmitters = if (name in setOf(HER_CHEM_DA, HER_CHEM_NE, HER_CHEM_ACH, HER_CHEM_HT)) neuro.transmitters + (name to nextRaw) else neuro.transmitters
        val hormones = if (name in setOf(HER_CHEM_CORTISOL, HER_CHEM_OXYTOCIN)) neuro.hormones + (name to nextRaw) else neuro.hormones
        return neuro.copy(
            transmitters = transmitters, hormones = hormones, tones = neuro.tones + (name to nextTone),
            fatigueUp = if (amount > 0f) nextSide else neuro.fatigueUp,
            fatigueDown = if (amount < 0f) nextSide else neuro.fatigueDown
        )
    }

    internal fun tickChem(neuro: HerNeurochemState, dtMin: Float, asleep: Boolean): HerNeurochemState {
        if (dtMin <= 0f) return neuro
        val hours = dtMin / 60f * if (asleep) 0.85f else 1f
        val nextT = LinkedHashMap<String, Float>()
        val nextH = LinkedHashMap<String, Float>()
        val nextTone = LinkedHashMap<String, Float>()
        for (name in CHEM_BASE.keys) {
            val base = CHEM_BASE.getValue(name)
            val raw = (if (name in setOf(HER_CHEM_DA, HER_CHEM_NE, HER_CHEM_ACH, HER_CHEM_HT)) neuro.transmitters[name] else neuro.hormones[name]) ?: base
            val half = CHEM_HALF_HOURS.getValue(name)
            val nextRaw = clamp(base + (raw - base) * decay(hours.toDouble(), half.toDouble()))
            if (name in setOf(HER_CHEM_DA, HER_CHEM_NE, HER_CHEM_ACH, HER_CHEM_HT)) nextT[name] = nextRaw else nextH[name] = nextRaw
            val tone = neuro.tones[name] ?: base
            val toneHalf = TONE_HALF_HOURS.getValue(name)
            val feltTone = base + (tone - base) * decay(hours.toDouble(), toneHalf.toDouble())
            nextTone[name] = clamp(feltTone + (nextRaw - tone) * (1f - decay(hours.toDouble(), toneHalf.toDouble())))
        }
        val up = neuro.fatigueUp.mapValues { (name, v) ->
            val rest = CHEM_REST_MINUTES[name] ?: 30f
            clamp(v * decay(dtMin.toDouble(), rest.toDouble()), 0f, 10f)
        }.filterValues { it > 0.0001f }
        val down = neuro.fatigueDown.mapValues { (name, v) ->
            val rest = CHEM_REST_MINUTES[name] ?: 30f
            clamp(v * decay(dtMin.toDouble(), rest.toDouble()), 0f, 10f)
        }.filterValues { it > 0.0001f }
        return neuro.copy(transmitters = nextT, hormones = nextH, tones = nextTone, fatigueUp = up, fatigueDown = down)
    }

    internal fun applyChemFromEmotion(neuro: HerNeurochemState, applied: Map<String, Float>, userFeels: Map<String, Float>, closeness: Float): HerNeurochemState {
        var pos = 0f
        var neg = 0f
        var threat = 0f
        var highArousal = 0f
        for ((name, value) in applied) {
            val nature = NATURE[name] ?: continue
            if (nature.valence > 0f) pos += nature.valence * value else neg += -nature.valence * value
            if (name == "恐" || name == "怒") threat += value
            highArousal += (AROUSAL[name] ?: 0f) * value
        }
        for ((name, value) in userFeels) {
            val nature = NATURE[name] ?: continue
            if (nature.valence > 0f) pos += value * 0.2f * closeness else neg += -nature.valence * value * 0.2f * closeness
        }
        var next = neuro
        next = pulseChem(next, HER_CHEM_DA, 0.12f * pos - 0.04f * neg)
        next = pulseChem(next, HER_CHEM_NE, 0.16f * highArousal + 0.06f * threat)
        next = pulseChem(next, HER_CHEM_ACH, 0.04f * (applied.values.sum() / 3f))
        next = pulseChem(next, HER_CHEM_HT, 0.05f * pos - 0.06f * neg)
        next = pulseChem(next, HER_CHEM_CORTISOL, 0.12f * neg + 0.08f * threat)
        next = pulseChem(next, HER_CHEM_OXYTOCIN, 0.08f * pos * closeness - 0.03f * neg)
        return next
    }

    internal fun careFor(scope: HerPsycheState, text: String): Float {
        val key = text.trim()
        if (key.isBlank()) return 0.5f
        return scope.cares.firstOrNull { it.text == key }?.weight ?: 0.5f
    }

    internal fun updateCare(scope: HerPsycheState, text: String, intensity: Float, valence: Float, now: Long): HerPsycheState {
        val key = text.trim().take(40)
        if (key.isBlank() || intensity <= 0.02f) return scope
        val existing = scope.cares.firstOrNull { it.text == key }
        val nextItem = if (existing == null) {
            HerCareItem(key, clamp(0.5f + 0.3f * intensity), valence.coerceIn(-1f, 1f), 1, now)
        } else {
            existing.copy(
                weight = clamp(existing.weight + 0.3f * intensity * 0.25f),
                valence = existing.valence * 0.7f + valence * 0.3f,
                count = existing.count + 1,
                at = now
            )
        }
        val others = scope.cares.filterNot { it.text == key }
        return scope.copy(cares = (others + nextItem).takeLast(MAX_CARES))
    }

    private fun habitKey(appraisal: HerCognitiveAppraisal, dominant: String): String {
        val about = appraisal.about.trim().take(32)
        return if (about.isNotBlank()) "$about|$dominant" else (appraisal.cues.firstOrNull()?.take(24) ?: "conversation") + "|$dominant"
    }

    internal fun adaptHabit(
        scope: HerPsycheState, key: String, peak: Float, valence: Float, now: Long
    ): Pair<HerPsycheState, Float> {
        val old = scope.habits[key] ?: HerHabitState(at = now)
        val newHabit = habitStimulus(old, peak, valence, now)
        val habitScale = (1f / (1f + newHabit.n * 0.25f)).coerceAtLeast(0.35f)
        val senseScale = 1f + newHabit.s * 0.12f
        val scale = (habitScale * senseScale).coerceIn(0.35f, 2.5f)
        return scope.copy(habits = (scope.habits - key + (key to newHabit)).entries.toList().takeLast(MAX_HABITS).associate { it.key to it.value }) to scale
    }

    internal fun habitStimulus(old: HerHabitState, peak: Float, valence: Float, now: Long): HerHabitState {
        val direction = if (valence >= 0f) 1 else -1
        val same = old.direction != 0 && old.direction == direction
        val otherSame = old.otherDirection == direction
        val n = (if (same) old.n else old.n * 0.5f).coerceAtMost(10f)
        val s = (if (same) old.s else old.s * 0.5f).coerceAtMost(10f)
        val usedBurst = if (same) old.burst else if (otherSame) old.otherBurst else 0f
        val usedPeak = if (same) old.peak else if (otherSame) old.otherPeak else 0f
        val fresh = if (usedBurst > 0.0001f && now - old.at < 8 * 60_000L) 0.75f else 1f
        val effective = peak * fresh
        val newN = clamp(n + effective * 0.35f, 0f, 10f)
        val newS = if (effective >= 0.6f) clamp(s + effective * 0.15f, 0f, 10f) else s
        return HerHabitState(
            n = newN, s = newS, at = now, direction = direction,
            burst = clamp(usedBurst + effective * 0.55f),
            peak = max(usedPeak, effective),
            otherDirection = if (old.direction == direction) old.otherDirection else direction,
            otherBurst = if (old.direction == direction) old.otherBurst else clamp(usedBurst + effective * 0.55f),
            otherPeak = if (old.direction == direction) old.otherPeak else max(usedPeak, effective),
            otherAt = if (old.direction == direction) old.otherAt else now
        )
    }

    /** Rebuild a habit from surviving evidence in original chronological order. */
    internal fun replayHabit(contributions: List<Triple<Float, Float, Long>>): HerHabitState {
        var state = HerHabitState()
        for ((peak, valence, at) in contributions.sortedBy { it.third }) {
            state = habitStimulus(state, peak, valence, at)
        }
        return state
    }

    internal fun closeness(scope: HerCognitionScopeState): Float {
        val days = scope.psyche.chatDays.size.coerceAtMost(120).toFloat()
        val turns = scope.psyche.turns.toFloat().coerceAtMost(1000f)
        return clamp(0.5f * (1f - exp(-days / 10f)) + 0.5f * (1f - exp(-turns / 200f)))
    }

    /** Apply a validated appraisal to one Scope at a fixed timestamp; no external IO. */
    internal fun applyEvent(
        scope: HerCognitionScopeState,
        appraisal: HerCognitiveAppraisal,
        now: Long,
        energy: Float = 1f,
        source: HerCognitionSourceDraft? = null
    ): HerCognitionScopeState {
        val safe = normalizeAppraisal(appraisal) ?: ruleAppraisal("")
        val effects = effects(scope)
        val closeness = closeness(scope)
        // Contagion: user affect transfers within the same Scope, scaled by closeness.
        val combined = LinkedHashMap<String, Float>(safe.feelings)
        for ((name, value) in safe.userFeels) {
            val add = value * 0.25f * closeness
            combined[name] = clamp((combined[name] ?: 0f) + add)
        }
        if (combined.isEmpty()) return scope.copy(psyche = scope.psyche.copy(turns = scope.psyche.turns + 1), updatedAt = now)
        val dominant = combined.entries.maxByOrNull { (it.value * (NATURE[it.key]?.onset ?: 0f)) }?.key ?: "思"
        val habitKey = habitKey(safe, dominant)
        val (newPsyche, habitScale) = adaptHabit(scope.psyche, habitKey, combined.values.maxOrNull() ?: 0f, NATURE[dominant]?.valence ?: 0f, now)
        val careWeight = careFor(newPsyche, safe.about)
        val careScale = 0.5f + careWeight
        val env = effects.tolerance.coerceIn(0.5f, 1.5f)
        var dims = scope.emotion.dims.toMutableMap()
        var fast = scope.emotion.fastDims.toMutableMap()
        var stake = scope.emotion.stake.toMutableMap()
        var pent = scope.emotion.pent.toMutableMap()
        val gains = LinkedHashMap<String, Float>()
        for ((name, raw) in combined) {
            val nature = NATURE[name] ?: continue
            var gain = raw * nature.onset * habitScale * careScale * env
            if (nature.valence < 0f) {
                // Low serotonin / high cortisol increase negative reactivity; high NE
                // sharpens threat selection; these are role-simulation modulations.
                gain *= (1f + (0.5f - neurochemLevel(scope.neurochem, HER_CHEM_HT)) * 1.1f).coerceIn(0.6f, 1.8f)
                gain *= (1f + effects.stress * 0.25f)
                gain *= (1f + effects.neSelect * 0.15f).coerceIn(0.75f, 1.35f)
            } else {
                // Dopamine wanting, oxytocin bonding and NE selection modulate positive
                // salience instead of being display-only numbers.
                gain *= (0.8f + 0.4f * effects.wanting)
                gain *= (0.85f + 0.3f * effects.bonding)
                gain *= (1f + effects.neSelect * 0.15f).coerceIn(0.75f, 1.35f)
            }
            // Acetylcholine novelty bias strengthens encoding of cue-bearing events.
            if (safe.cues.isNotEmpty()) gain *= (0.9f + 0.1f * effects.novelBias)
            if (name == "惊") gain *= effects.novelBias
            gain = gain.coerceAtMost(0.25f)
            gains[name] = gain
        }
        val total = gains.values.sum()
        if (total > 0.55f) {
            val k = 0.55f / total
            gains.replaceAll { _, v -> v * k }
        }
        // Mutual dampening consumes only existing pre-event feelings.
        for ((target, source, share) in DAMPEN) {
            val incoming = gains[target] ?: 0f
            if (incoming > 0f && (dims[source] ?: 0f) > 0f) {
                val cut = min((dims[source] ?: 0f), incoming * share * 0.5f)
                dims[source] = ((dims[source] ?: 0f) - cut).coerceAtLeast(0f)
                fast[source] = ((fast[source] ?: 0f) - cut).coerceAtLeast(0f)
            }
        }
        val held = LinkedHashMap<String, Float>()
        for ((name, gain) in gains) {
            val nature = NATURE[name] ?: continue
            val holdShare = if (nature.valence < 0f && safe.hold) 0.7f else 0f
            val visible = gain * (1f - holdShare)
            dims[name] = clamp((dims[name] ?: 0f) + visible)
            fast[name] = clamp((fast[name] ?: 0f) + visible * nature.quick)
            if (gain > 0.08f) stake[name] = clamp(max(stake[name] ?: 0f, gain * 0.85f))
            if (holdShare > 0f) held[name] = gain * holdShare
        }
        val pentTotalAfter = held.values.sum() + pent.values.sum()
        if (pentTotalAfter > PENT_MAX_HOLD) {
            val scale = PENT_MAX_HOLD / pentTotalAfter
            held.replaceAll { _, v -> v * scale }
            pent.replaceAll { _, v -> v * scale }
        }
        for ((name, value) in held) pent[name] = clamp((pent[name] ?: 0f) + value)
        var mood = scope.emotion.mood
        var drift = scope.emotion.drift
        val impulse = gains.entries.sumOf { ((NATURE[it.key]?.valence ?: 0f) * it.value).toDouble() }.toFloat()
        mood = clamp(mood + impulse * 0.15f, -1f, 1f)
        drift = clamp(drift + impulse * 0.03f, -1f, 1f)
        if (impulse != 0f) stake[dominant] = clamp(max(stake[dominant] ?: 0f, abs(impulse).coerceAtMost(0.5f)))
        val freshOpen = if (gains.values.any { it >= 0.15f }) now else scope.emotion.freshWindowOpenedAt
        val nextEmotion = scope.emotion.copy(
            dims = dims, fastDims = fast, pent = pent, stake = stake,
            mood = mood, drift = drift, freshWindowOpenedAt = freshOpen, lastTickAt = now
        )
        val nextNeuro = applyChemFromEmotion(scope.neurochem, gains, safe.userFeels, closeness)
        // Need/agency update: input is contact; novelty from cues; needs stay internal only.
        val nextNeeds = noteNeedsInput(scope.selfModel.needs, safe.cues.size, now)
        val nextSelf = scope.selfModel.copy(needs = nextNeeds)
        val careIntensity = combined.values.maxOrNull() ?: 0f
        val careValence = NATURE[dominant]?.valence ?: 0f
        var nextPsyche = updateCare(newPsyche, safe.about, careIntensity, careValence, now)
        nextPsyche = nextPsyche.copy(turns = nextPsyche.turns + 1, chatDays = (nextPsyche.chatDays + LocalDate.now().toString()).distinct().takeLast(120))
        var nextProv = PrologueHerProvenance.recordEvidence(
            scope.provenance, HER_PROV_HABIT, habitKey, source,
            mapOf("peak" to (combined.values.maxOrNull() ?: 0f), "valenceVal" to if ((NATURE[dominant]?.valence ?: 0f) >= 0f) 1f else -1f),
            "", now
        )
        if (safe.about.isNotBlank() && careIntensity > 0.02f) {
            nextProv = PrologueHerProvenance.recordEvidence(
                nextProv, HER_PROV_CARE, PrologueHerProvenance.careTargetId(safe.about), source,
                mapOf("intensity" to careIntensity, "valence" to careValence), "", now
            )
        }
        val result = scope.copy(
            emotion = nextEmotion, neurochem = nextNeuro, psyche = nextPsyche,
            selfModel = nextSelf, provenance = nextProv, updatedAt = now
        )
        return result
    }

    internal fun tick(scope: HerCognitionScopeState, now: Long, asleep: Boolean = false, energy: Float = 1f): HerCognitionScopeState {
        val last = maxOf(scope.emotion.lastTickAt, scope.neurochem.lastTickAt, scope.psyche.lastTickAt, scope.selfModel.lastTickAt, scope.updatedAt)
        val dtMin = if (last <= 0L || now <= last) 0f else ((now - last).coerceAtMost(365L * 86_400_000L) / 60_000.0).toFloat()
        if (dtMin <= 0f) return scope
        val dtHours = dtMin / 60f
        val dtDays = dtHours / 24f
        val em = scope.emotion
        val dims = LinkedHashMap<String, Float>()
        val fast = LinkedHashMap<String, Float>()
        val stake = LinkedHashMap<String, Float>()
        for (name in EMOTION_ORDER) {
            val spec = NATURE.getValue(name)
            val cur = em.dims[name] ?: 0f
            val f = min(cur, em.fastDims[name] ?: 0f)
            val tail = cur - f
            val slowByCare = if (name == "惊") 1f else 1f + 3f * (em.stake[name] ?: 0f)
            val elapsed = dtMin * (if (asleep) 2f else 1f) * (1f + clamp((energy.coerceIn(0f, 1.5f) - 0.5f) / 0.8f))
            val tailNext = tail * decay(elapsed.toDouble(), (60f * spec.halfHours * slowByCare).toDouble())
            val fastNext = f * decay(elapsed.toDouble(), spec.minutes.toDouble())
            val value = clamp(fastNext + tailNext)
            if (value > 0.00001f) {
                dims[name] = value
                fast[name] = clamp(min(value, fastNext))
            }
            val s = em.stake[name] ?: 0f
            if (s > 0.0001f && dims.containsKey(name)) stake[name] = clamp(s * decay(elapsed.toDouble(), 60.0 * 24.0 * 30.0))
        }
        val pent = LinkedHashMap<String, Float>()
        for ((name, value) in em.pent) {
            val next = value * decay(dtHours.toDouble(), 72.0)
            if (next > 0.0001f) pent[name] = clamp(next)
        }
        val pentTotal = pent.values.sum()
        if (!asleep && pentTotal >= 0.4f) {
            val name = NEGATIVE_EMOTIONS.filter { (pent[it] ?: 0f) > 0f && (dims[it] ?: 0f) < 1f }
                .maxByOrNull { pent[it] ?: 0f }
            if (name != null) {
                val amount = min(0.08f, min(1f - (dims[name] ?: 0f), (pent[name] ?: 0f) * 0.15f))
                pent[name] = ((pent[name] ?: 0f) - amount).coerceAtLeast(0f)
                if (pent[name] == 0f) pent.remove(name)
                dims[name] = clamp((dims[name] ?: 0f) + amount)
                fast[name] = clamp((fast[name] ?: 0f) + amount * (NATURE[name]?.quick ?: 0.4f))
            }
        }
        val baseMood = 0.5f * em.drift
        val mood = clamp(baseMood + (em.mood - baseMood) * decay(dtHours.toDouble(), 36.0), -1f, 1f)
        val drift = clamp(em.drift * decay(dtDays.toDouble(), 60.0), -1f, 1f)
        val load = clamp(em.ruminationLoad * decay(dtMin.toDouble() * (if (asleep) 2f else 1f), 12.0))
        val nextEmotion = em.copy(
            dims = dims, fastDims = fast, pent = pent, stake = stake, mood = mood, drift = drift,
            ruminationLoad = load, lastTickAt = now
        )
        val nextChem = tickChem(scope.neurochem, dtMin, asleep).copy(lastTickAt = now)
        // Psyche decay: care and habit fade with real elapsed time.
        val cares = scope.psyche.cares.mapNotNull { item ->
            val w = item.weight * decay(dtDays.toDouble(), 30.0) + 0.05f * (1f - decay(dtDays.toDouble(), 30.0))
            item.copy(weight = clamp(w)).takeIf { it.weight >= 0.05f }
        }.takeLast(MAX_CARES)
        val habits = scope.psyche.habits.entries.mapNotNull { (key, h) ->
            val n = h.n * decay(dtDays.toDouble(), 3.0)
            val s = h.s * decay(dtDays.toDouble(), 3.0)
            if (n <= 0.01f && s <= 0.01f) null else key to h.copy(
                n = n, s = s,
                burst = h.burst * decay(dtMin.toDouble(), 30.0),
                otherBurst = h.otherBurst * decay(dtMin.toDouble(), 30.0)
            )
        }.toMap()
        val nextPsyche = scope.psyche.copy(cares = cares, habits = habits.entries.toList().takeLast(MAX_HABITS).associate { it.key to it.value }, lastTickAt = now)
        val nextNeeds = tickNeeds(scope.selfModel.needs, dtHours, now)
        val moodAfterNeed = clamp(
            mood - (needDeficit(nextNeeds, "contact", dtHours) * 0.05f * dtHours).coerceAtMost(0.1f),
            -1f, 1f
        )
        val conflicts = scope.selfModel.conflicts.mapNotNull { c ->
            val pull = c.pull * decay(dtMin.toDouble(), 360.0)
            if (pull <= 0.015f) null else c.copy(pull = clamp(pull), advancedAt = now)
        }.takeLast(MAX_CONFLICTS)
        val nextSelf = scope.selfModel.copy(
            needs = nextNeeds, conflicts = conflicts, lastTickAt = now
        )
        return scope.copy(
            emotion = nextEmotion.copy(mood = moodAfterNeed),
            neurochem = nextChem, psyche = nextPsyche, selfModel = nextSelf, updatedAt = now
        )
    }

    private fun tickNeeds(needs: HerNeedsState, dtHours: Float, now: Long): HerNeedsState {
        val contact = clamp(needs.contactLevel * decay(dtHours.toDouble(), 12.0))
        val novelty = clamp(needs.novelty * decay(dtHours.toDouble(), 12.0))
        val understood = clamp(needs.understoodLevel * decay(dtHours.toDouble(), 24.0))
        val sp = LinkedHashMap<String, Float>()
        val slow = decay(dtHours.toDouble(), 72.0)
        val old = needs.setpoints
        sp["contact"] = clamp((old["contact"] ?: 0.2f) * slow + contact * (1f - slow))
        sp["novelty"] = clamp((old["novelty"] ?: 0.15f) * slow + novelty * (1f - slow))
        sp["understood"] = clamp((old["understood"] ?: 0.15f) * slow + understood * (1f - slow))
        val offsets = mapOf(
            "contact" to clamp(contact - sp.getValue("contact"), -1f, 1f),
            "novelty" to clamp(novelty - sp.getValue("novelty"), -1f, 1f),
            "understood" to clamp(understood - sp.getValue("understood"), -1f, 1f)
        )
        return needs.copy(
            contactLevel = contact, understoodLevel = understood, novelty = novelty,
            setpoints = sp, lastOffsets = offsets, lastNeedsAt = now
        )
    }

    private fun needDeficit(needs: HerNeedsState, key: String, dtHours: Float): Float {
        val level = when (key) {
            "contact" -> needs.contactLevel
            "novelty" -> needs.novelty
            else -> needs.understoodLevel
        }
        val sp = needs.setpoints[key] ?: 0.2f
        return (sp - level).coerceAtLeast(0f)
    }

    internal fun noteNeedsInput(needs: HerNeedsState, cueCount: Int, now: Long): HerNeedsState {
        val contact = clamp(needs.contactLevel + 0.15f)
        val novelty = clamp(needs.novelty + (cueCount.coerceAtMost(8)) * 0.025f)
        val understood = needs.understoodLevel
        return needs.copy(contactLevel = contact, novelty = novelty, understoodLevel = understood, lastNeedsAt = now)
    }

    internal fun noteUnderstood(needs: HerNeedsState): HerNeedsState =
        needs.copy(understoodLevel = clamp(needs.understoodLevel + 0.2f))

    internal fun needs(scope: HerCognitionScopeState): List<Map<String, Any>> {
        val n = scope.selfModel.needs
        return listOf("contact", "novelty", "understood").map { key ->
            val level = when (key) {
                "contact" -> n.contactLevel
                "novelty" -> n.novelty
                else -> n.understoodLevel
            }
            val sp = n.setpoints[key] ?: 0.2f
            mapOf("key" to key, "level" to level, "setpoint" to sp, "offset" to (level - sp))
        }
    }

    internal fun feelingOfKnowing(scope: HerCognitionScopeState, seed: Float): Float =
        clamp(clamp(seed) + scope.selfModel.knowledge.bias)

    internal fun noteKnowing(
        scope: HerCognitionScopeState, text: String, fok: Float, got: Boolean, now: Long,
        source: HerCognitionSourceDraft? = null
    ): HerCognitionScopeState {
        val k = scope.selfModel.knowledge
        val f = clamp(fok)
        val g = if (got) 1f else 0f
        val bias = (k.bias + 0.15f * (g - f)).coerceIn(-1f, 1f)
        val felt = f >= 0.5f
        val right = (felt == got)
        var next = scope.copy(
            selfModel = scope.selfModel.copy(
                knowledge = k.copy(
                    bias = bias, count = k.count + 1, right = k.right + if (right) 1 else 0,
                    lastText = text.trim().take(40), lastFok = f, lastGot = got, lastAt = now
                )
            ),
            provenance = PrologueHerProvenance.recordEvidence(
                scope.provenance, HER_PROV_KNOWLEDGE, "knowledge", source,
                mapOf("fok" to f, "got" to g, "right" to if (right) 1f else 0f),
                text.trim().take(40), now
            ),
            updatedAt = now
        )
        if (felt && !got) {
            next = addConflict(next, "觉得知道却想不起来", f, source = source, now = now)
        }
        return next
    }

    internal fun noteAgency(
        scope: HerCognitionScopeState, name: String, label: String, success: Boolean, now: Long,
        source: HerCognitionSourceDraft? = null
    ): HerCognitionScopeState {
        val key = name.trim().take(40).ifBlank { "act" }
        val old = scope.selfModel.agency[key] ?: HerAgencyBelief(key, label.ifBlank { key }, 0.5f, 0, 0)
        val actual = if (success) 1f else 0f
        val surprise = abs(actual - old.expected)
        val updated = old.copy(
            label = label.ifBlank { old.label },
            expected = clamp(old.expected + 0.25f * (actual - old.expected)),
            count = old.count + 1, hit = old.hit + if (success) 1 else 0
        )
        val entry = HerAgencyLogEntry("${if (success) "做到了" else "没做成"}：${updated.label}", now, newHerId("alog"))
        val log = (scope.selfModel.agencyLog + entry).takeLast(40)
        var prov = PrologueHerProvenance.recordEvidence(
            scope.provenance, HER_PROV_AGENCY, key, source, mapOf("actual" to actual), updated.label, now
        )
        prov = PrologueHerProvenance.recordEvidence(
            prov, HER_PROV_AGENCY_LOG, PrologueHerProvenance.agencyLogTargetId(entry), source,
            emptyMap(), "", now
        )
        var next = scope.copy(
            selfModel = scope.selfModel.copy(agency = scope.selfModel.agency + (key to updated), agencyLog = log),
            provenance = prov, updatedAt = now
        )
        if (surprise > 0.5f) {
            next = addConflict(
                next, "做法结果和预料不同", surprise,
                dependsOn = listOf(PrologueHerProvenance.targetKey(HER_PROV_AGENCY, key)), now = now
            )
        }
        return next
    }

    internal fun addConflict(
        scope: HerCognitionScopeState, label: String, pull: Float,
        source: HerCognitionSourceDraft? = null,
        dependsOn: List<String> = emptyList(),
        now: Long = scope.updatedAt
    ): HerCognitionScopeState {
        if (!pull.isFinite() || pull <= 0f || label.isBlank()) return scope
        val c = HerCognitiveConflict(
            label = "不对劲：${label.take(60)}", pull = clamp(pull), at = scope.updatedAt,
            advancedAt = scope.updatedAt, id = newHerId("conf")
        )
        val prov = PrologueHerProvenance.recordEvidence(
            scope.provenance, HER_PROV_CONFLICT, PrologueHerProvenance.conflictTargetId(c),
            source, mapOf("pull" to clamp(pull)), "", now, dependsOn = dependsOn
        )
        return scope.copy(
            selfModel = scope.selfModel.copy(conflicts = (scope.selfModel.conflicts + c).takeLast(MAX_CONFLICTS)),
            provenance = prov
        )
    }

    internal fun foresee(
        scope: HerCognitionScopeState,
        kind: String, text: String = "", emotion: String? = null,
        hours: Float = 1f, sure: Float = 0.5f, yes: Boolean = true,
        now: Long, calibrate: Boolean = false,
        source: HerCognitionSourceDraft? = null
    ): Pair<HerCognitionScopeState, HerSelfPrediction?> {
        if (kind !in setOf("tired", "feel", "want", "do")) return scope to null
        if (kind == "feel" && (emotion == null || emotion !in NATURE)) return scope to null
        if ((kind == "want" || kind == "do") && text.trim().isEmpty()) return scope to null
        val h = hours.coerceIn(0.1f, 72f)
        val confidence = clamp(sure, 0f, 1f)
        val signal = confidence.coerceAtMost(0.9f)
        val idNum = scope.selfModel.nextPredictionId + 1
        val due = now + (h * 3_600_000L).toLong()
        val what = when (kind) {
            "tired" -> if (yes) "会困" else "不会困"
            "feel" -> if (yes) "还会感到$emotion" else "不会再感到$emotion"
            "want" -> if (yes) "还会想要${text.trim().take(40)}" else "不会再想要${text.trim().take(40)}"
            else -> if (yes) "会去做${text.trim().take(40)}" else "不会去做${text.trim().take(40)}"
        }
        val pred = HerSelfPrediction(
            id = "f$idNum", kind = kind, text = text.trim().take(80), emotion = emotion,
            yes = yes, sure = if (calibrate) adjustedConfidence(scope, kind, yes, emotion, signal, now) else confidence,
            signal = signal, calibrated = calibrate, at = now, due = due, say = "${h.toInt()} 小时后我$what".take(80)
        )
        val existing = scope.selfModel.predictions + pred
        val open = existing.filter { it.done == null }
        val trimmed = if (open.size > 8) {
            existing.map { if (it.id == open.first().id) it.copy(done = "dropped") else it }
        } else existing
        val next = scope.copy(
            selfModel = scope.selfModel.copy(
                predictions = trimmed.takeLast(MAX_PREDICTIONS),
                nextPredictionId = idNum
            ),
            provenance = PrologueHerProvenance.recordEvidence(
                scope.provenance, HER_PROV_PREDICTION, pred.id, source,
                mapOf("at" to pred.at.toFloat()), "", now
            ),
            updatedAt = now
        )
        return next to pred
    }

    private fun adjustedConfidence(scope: HerCognitionScopeState, kind: String, yes: Boolean, emotion: String?, signal: Float, now: Long): Float {
        val prior = scope.selfModel.predictions.filter {
            it.kind == kind && it.yes == yes && (kind != "feel" || it.emotion == emotion) &&
                it.done in setOf("right", "wrong") && (it.checkedAt ?: 0L) >= it.due &&
                now >= (it.checkedAt ?: 0L) && now - (it.checkedAt ?: 0L) < 90L * 86_400_000L
        }.takeLast(12)
        if (prior.size < 3 || (now - (prior.last().checkedAt ?: 0L)) < 86_400_000L) return signal
        var error = 0f
        var weight = 0f
        for (p in prior) {
            val mass = decay((now - (p.checkedAt ?: now)) / 3_600_000.0, 30.0 * 24.0)
            error += ((if (p.done == "right") 1f else 0f) - p.signal) * mass
            weight += mass
        }
        val adjustment = (error / (4f + weight)).coerceIn(-0.2f, 0.2f)
        return (signal + adjustment).coerceIn(0f, 0.9f)
    }

    internal fun checkForesee(
        scope: HerCognitionScopeState,
        now: Long,
        state: HerState? = null,
        feelProbe: (String) -> Float = { scope.emotion.dims[it] ?: 0f },
        tiredProbe: () -> Boolean = { scope.emotion.ruminationLoad >= 0.3f || (scope.emotion.pent.values.sum() >= 0.3f) },
        didProbe: (String) -> Boolean = { text ->
            state?.messages?.any { it.scopeId == scope.scopeId && it.content.contains(text, ignoreCase = true) } == true
        }
    ): Pair<HerCognitionScopeState, List<HerSelfPrediction>> {
        val checked = ArrayList<HerSelfPrediction>()
        val predictions = scope.selfModel.predictions.map { p ->
            if (p.done != null || now < p.due) return@map p
            val happened: Boolean? = when (p.kind) {
                "tired" -> tiredProbe()
                "feel" -> p.emotion?.let { feelProbe(it) >= 0.2f }
                "want" -> false // 1.7.0 deliberately has no desire/autonomous wanting system.
                else -> didProbe(p.text)
            }
            if (happened == null) return@map p
            val right = happened == p.yes
            val updated = p.copy(done = if (right) "right" else "wrong", checkedAt = now)
            checked += updated
            updated
        }
        if (checked.isEmpty()) return scope to emptyList()
        val calib = scope.selfModel.calibration.toMutableMap()
        var next = scope.copy(selfModel = scope.selfModel.copy(predictions = predictions))
        for (p in checked) {
            val c = calib[p.kind] ?: HerCalibrationCount()
            val hit = if (p.done == "right") 1 else 0
            calib[p.kind] = c.copy(count = c.count + 1, hit = c.hit + hit)
            val predKey = PrologueHerProvenance.targetKey(HER_PROV_PREDICTION, p.id)
            next = next.copy(
                provenance = PrologueHerProvenance.recordEvidence(
                    next.provenance, HER_PROV_CALIBRATION, p.kind, null,
                    mapOf("count" to 1f, "hit" to hit.toFloat()), "", now,
                    dependsOn = listOf(predKey)
                )
            )
            if (p.done == "wrong") {
                next = addConflict(
                    next, "预料落空：${p.say}", 0.5f * p.sure,
                    dependsOn = listOf(predKey), now = now
                )
                next = addEmotionGain(next, "惊", 0.12f * p.sure)
            }
        }
        return next.copy(
            selfModel = next.selfModel.copy(calibration = calib),
            updatedAt = now
        ) to checked
    }

    private fun addEmotionGain(scope: HerCognitionScopeState, name: String, gain: Float): HerCognitionScopeState {
        val nature = NATURE[name] ?: return scope
        val em = scope.emotion
        return scope.copy(
            emotion = em.copy(
                dims = em.dims + (name to clamp((em.dims[name] ?: 0f) + gain)),
                fastDims = em.fastDims + (name to clamp((em.fastDims[name] ?: 0f) + gain * nature.quick))
            )
        )
    }

    /** Recall hits re-evoke stored emotion, capped by the original link intensity and habit. */
    internal fun reevokeLinks(
        scope: HerCognitionScopeState,
        memoryIds: List<String>, eventIds: List<String>, now: Long
    ): Pair<HerCognitionScopeState, List<String>> {
        val mIds = memoryIds.toSet()
        val eIds = eventIds.toSet()
        if (mIds.isEmpty() && eIds.isEmpty()) return scope to emptyList()
        val matches = scope.memoryLinks.filter { link ->
            (link.memoryIds.any { it in mIds } || link.eventIds.any { it in eIds }) &&
                link.intensity > 0.01f
        }.sortedByDescending { it.intensity }.take(8)
        if (matches.isEmpty()) return scope to emptyList()
        val hitIds = matches.map { it.id }.toSet()
        val em = scope.emotion
        val dims = em.dims.toMutableMap()
        val fast = em.fastDims.toMutableMap()
        val reevoked = ArrayList<String>()
        var totalAdded = 0f
        var updatedLinks = scope.memoryLinks
        for (link in matches) {
            val habitDecay = 1f / (1f + link.recallCount * 0.5f)
            val ceiling = clamp(link.intensity, 0f, 1f) // cannot exceed original intensity
            val weakCap = clamp(link.intensity * REEVOKE_WEAK_EXTRACTION, 0f, 1f)
            val current = link.dims.entries.sumOf { ((NATURE[it.key]?.valence ?: 0f) * it.value).toDouble() }.toFloat()
            val desired = abs(current) * REEVOKE_FRACTION * habitDecay
            for ((name, original) in link.dims) {
                val nature = NATURE[name] ?: continue
                val target = clamp(original * REEVOKE_FRACTION * habitDecay, 0f, weakCap)
                val currentDim = dims[name] ?: 0f
                val allowedByCeiling = (ceiling - currentDim).coerceAtLeast(0f)
                val allowedByBudget = (0.2f - totalAdded).coerceAtLeast(0f)
                val gain = min(min(target, allowedByCeiling), allowedByBudget).coerceAtMost(0.2f)
                if (gain > 0.00001f && desired > 0f) {
                    dims[name] = clamp(currentDim + gain)
                    fast[name] = clamp((fast[name] ?: 0f) + gain * nature.quick)
                    totalAdded += gain
                }
            }
            updatedLinks = updatedLinks.map {
                if (it.id == link.id) it.copy(
                    recallCount = it.recallCount + 1,
                    lastRecalledAt = now,
                    updatedAt = now
                ) else it
            }
            if (link.memoryIds.isNotEmpty()) reevoked += link.memoryIds
            if (link.eventIds.isNotEmpty()) reevoked += link.eventIds
        }
        val next = scope.copy(
            emotion = em.copy(dims = dims, fastDims = fast, lastTickAt = now),
            memoryLinks = updatedLinks, updatedAt = now
        )
        return next to reevoked.distinct()
    }

    internal fun ruminate(scope: HerCognitionScopeState, now: Long, risk: Float = 0f): HerCognitionScopeState {
        val em = scope.emotion
        val heavy = (em.dims["忧"] ?: 0f) + (em.dims["悲"] ?: 0f)
        val ht = neurochemLevel(scope.neurochem, HER_CHEM_HT)
        val threshold = 0.3f * max(0.3f, 1f + (ht - 0.5f) / 0.5f)
        if (heavy < threshold) return scope.copy(emotion = em.copy(ruminationId = null, lastTickAt = now))
        if (em.ruminationLoad >= 0.55f) return scope.copy(emotion = em.copy(ruminationId = null, lastTickAt = now))
        val load = clamp(em.ruminationLoad + 0.36f + 0.18f * (1f - risk.coerceAtLeast(0f)))
        val link = scope.memoryLinks.filter { link ->
            link.dims.entries.any { it.key in NEGATIVE_EMOTIONS && it.value > 0.1f }
        }.maxByOrNull { it.intensity }
        val ruminationId = if (load >= 1f) null else link?.id
        val prov = if (ruminationId != null && link != null) {
            PrologueHerProvenance.recordEvidence(
                scope.provenance, HER_PROV_RUMINATION, ruminationId, null, emptyMap(), "", now,
                dependsOn = listOf(PrologueHerProvenance.targetKey(HER_PROV_EMOTION_LINK, link.id))
            )
        } else scope.provenance
        val next = scope.copy(
            emotion = em.copy(
                ruminationId = ruminationId,
                ruminationLoad = load, lastTickAt = now
            ), provenance = prov, updatedAt = now
        )
        return drainRumination(next, now)
    }

    internal fun drainRumination(scope: HerCognitionScopeState, now: Long): HerCognitionScopeState {
        val id = scope.emotion.ruminationId ?: return scope
        val link = scope.memoryLinks.firstOrNull { it.id == id } ?: return scope.copy(
            emotion = scope.emotion.copy(ruminationId = null)
        )
        val linkDims = link.dims
        val factNegative = NEGATIVE_EMOTIONS.any { (linkDims[it] ?: 0f) > 0.1f }
        val heavy = (scope.emotion.dims["忧"] ?: 0f) + (scope.emotion.dims["悲"] ?: 0f)
        if (!factNegative || heavy < 0.3f) {
            return scope.copy(emotion = scope.emotion.copy(ruminationId = null))
        }
        // Bounded rumination drains serotonin slightly and does not create a doom loop.
        val nextChem = pulseChem(scope.neurochem, HER_CHEM_HT, -0.02f)
        val nextPsyche = scope.psyche.copy(reframeSkill = clamp(scope.psyche.reframeSkill + 0.002f))
        return scope.copy(neurochem = nextChem, psyche = nextPsyche, updatedAt = now)
    }

    internal fun interruptRumination(scope: HerCognitionScopeState): HerCognitionScopeState =
        scope.copy(emotion = scope.emotion.copy(ruminationId = null))

    internal fun forgetRumination(scope: HerCognitionScopeState, memoryId: String): HerCognitionScopeState {
        val rum = scope.emotion.ruminationId ?: return scope
        val link = scope.memoryLinks.firstOrNull { it.id == rum }
        if (link == null || link.memoryIds.any { it == memoryId }) {
            return scope.copy(emotion = scope.emotion.copy(ruminationId = null), updatedAt = scope.updatedAt)
        }
        return scope
    }

    internal fun projectScope(scope: HerCognitionScopeState, scopeId: String, now: Long, asleep: Boolean = false): HerCognitionProjection {
        val advanced = tick(scope, now, asleep, 1f)
        val em = advanced.emotion
        val effects = neurochemEffects(advanced.neurochem)
        var valence = 0f
        var magnitude = 0f
        var arousalPeak = 0f
        var quiet = 1f
        for ((name, value) in em.dims) {
            val spec = NATURE[name] ?: continue
            valence += spec.valence * value
            magnitude += value
            val activation = (AROUSAL[name] ?: 0f) * value
            arousalPeak = max(arousalPeak, activation)
            quiet *= (1f - activation).coerceIn(0f, 1f)
        }
        val balance = if (magnitude <= 0.0001f) 0f else clamp(valence / magnitude, -1f, 1f)
        val arousal = clamp(0.7f * arousalPeak + 0.3f * (1f - quiet))
        val pentTotal = em.pent.values.sum()
        val energy = clamp(1f - em.ruminationLoad * 0.3f - pentTotal * 0.2f)
        val dominance = em.dims.entries.sortedByDescending { it.value }.filter { it.value > 0.05f }.take(3)
            .associate { it.key to it.value }
        val moodLabel = when {
            em.mood >= 0.5f -> "很好"; em.mood >= 0.15f -> "不错"; em.mood > -0.15f -> "平和"
            em.mood > -0.5f -> "有点低落"; else -> "很低落"
        }
        val emotionSummary = if (dominance.isEmpty()) "平静" else dominance.entries.joinToString("、") { "${it.key}${"%.2f".format(it.value)}" }
        val promptSummary = "模拟内在状态：心境$moodLabel（${"%.2f".format(em.mood)}），主导情绪$emotionSummary；注意/记忆调制：选择性${"%.2f".format(effects.neSelect)}、反刍风险${"%.2f".format(effects.ruminationRisk)}。这些是角色模拟参数，不是真实生理读数。"
        return HerCognitionProjection(
            scopeId = scopeId, valence = balance, arousal = arousal, energy = energy,
            mood = em.mood, moodLabel = moodLabel, dominantEmotions = dominance,
            neurochemEffects = effects, emotionSummary = emotionSummary,
            promptSummary = promptSummary
        )
    }

    internal fun previousScope(state: HerState, scopeId: String): HerCognitionScopeState =
        state.cognition.scopes[scopeId] ?: HerCognitionScopeState(scopeId = scopeId)

    internal fun createLinkForEvent(
        scope: HerCognitionScopeState, state: HerState, sourceMessageId: String?,
        dims: Map<String, Float>, now: Long,
        source: HerCognitionSourceDraft? = null
    ): HerCognitionScopeState {
        if (dims.values.maxOrNull() ?: 0f <= 0.001f) return scope
        val memoryIds = state.memories.filter {
            it.scopeId == scope.scopeId && sourceMessageId != null &&
                (it.sourceMessageIds.contains(sourceMessageId) || it.sourceMessageId == sourceMessageId) &&
                it.lifecycle != HER_MEMORY_LIFECYCLE_REVOKED
        }.map { it.id }
        val eventIds = state.events.filter {
            it.scopeId == scope.scopeId && sourceMessageId != null &&
                (it.sourceMessageIds.contains(sourceMessageId) || it.sourceMessageId == sourceMessageId) &&
                it.lifecycle != HER_MEMORY_LIFECYCLE_REVOKED
        }.map { it.id }
        val link = HerEmotionMemoryLink(
            id = newHerId("emlink"), scopeId = scope.scopeId,
            sourceMessageId = sourceMessageId,
            memoryIds = memoryIds, eventIds = eventIds,
            dims = dims, intensity = (dims.values.maxOrNull() ?: 0f).coerceIn(0f, 1f),
            confidence = 1f, createdAt = now, updatedAt = now
        )
        val effectiveSource = source ?: sourceMessageId?.takeIf { it.isNotBlank() }?.let {
            PrologueHerProvenance.sourceDraft(state, scope.scopeId, it, it)
        }
        val contribution = LinkedHashMap<String, Float>()
        for ((name, value) in dims) contribution["d:$name"] = value
        contribution["intensity"] = link.intensity
        contribution["confidence"] = link.confidence
        val prov = PrologueHerProvenance.recordEvidence(
            scope.provenance, HER_PROV_EMOTION_LINK, link.id, effectiveSource,
            contribution, "", now
        )
        return scope.copy(
            memoryLinks = (scope.memoryLinks + link).takeLast(MAX_LINKS),
            provenance = prov
        )
    }

    internal fun syncLinks(scope: HerCognitionScopeState, state: HerState): HerCognitionScopeState {
        val mergedTo = LinkedHashMap<String, String>()
        for (m in state.memories) {
            for (from in m.mergedFromIds) if (from.isNotBlank()) mergedTo[from] = m.id
        }
        fun resolveMemory(id: String): String? {
            var cur = id
            var hops = 0
            while (hops++ < 4) {
                val next = mergedTo[cur] ?: break
                if (next == cur) break
                cur = next
            }
            val memory = state.memories.firstOrNull { it.id == cur } ?: return null
            if (memory.scopeId != scope.scopeId) return null
            if (memory.lifecycle == HER_MEMORY_LIFECYCLE_REVOKED) return null
            return cur
        }
        val validEvents = state.events.filter {
            it.scopeId == scope.scopeId && it.lifecycle != HER_MEMORY_LIFECYCLE_REVOKED
        }.map { it.id }.toSet()
        val erasedMemories = state.memoryErasureTombstones.flatMap { it.removedMemoryIds + it.memoryId }.toSet()
        val erasedEvents = state.memoryErasureTombstones.flatMap { it.removedEventIds }.toSet()
        val erasedSources = state.memoryErasureTombstones.flatMap { it.sourceMessageIds }.toSet()
        val links = scope.memoryLinks.mapNotNull { link ->
            if (link.sourceMessageId != null && link.sourceMessageId in erasedSources) return@mapNotNull null
            val oldMemoryRefs = link.memoryIds
            val newMemoryRefs = oldMemoryRefs.mapNotNull { id ->
                if (id in erasedMemories) null else resolveMemory(id)
            }.distinct()
            // A link that pointed at a revoked/deleted memory is removed unless a valid
            // event reference or the original message remains.
            if (oldMemoryRefs.isNotEmpty() && newMemoryRefs.isEmpty() && link.eventIds.none { it in validEvents }) {
                return@mapNotNull null
            }
            val newEventRefs = link.eventIds.filter { it in validEvents && it !in erasedEvents }.distinct()
            if (link.eventIds.isNotEmpty() && newEventRefs.isEmpty() && newMemoryRefs.isEmpty()) {
                return@mapNotNull null
            }
            link.copy(memoryIds = newMemoryRefs, eventIds = newEventRefs)
        }
        val activeSourceIds = state.messages.filter { it.scopeId == scope.scopeId }.map { it.id }.toSet()
        val linked = links.map { link ->
            val src = link.sourceMessageId
            if (src.isNullOrBlank() || link.memoryIds.isNotEmpty() || link.eventIds.isNotEmpty()) return@map link
            val memoryIds = state.memories.filter {
                it.scopeId == scope.scopeId && it.lifecycle != HER_MEMORY_LIFECYCLE_REVOKED &&
                    (it.sourceMessageIds.contains(src) || it.sourceMessageId == src)
            }.map { it.id }
            val eventIds = state.events.filter {
                it.scopeId == scope.scopeId && it.lifecycle != HER_MEMORY_LIFECYCLE_REVOKED &&
                    (it.sourceMessageIds.contains(src) || it.sourceMessageId == src)
            }.map { it.id }
            link.copy(memoryIds = memoryIds, eventIds = eventIds)
        }
        return scope.copy(
            memoryLinks = linked.takeLast(MAX_LINKS),
            emotion = scope.emotion.copy(
                ruminationId = scope.emotion.ruminationId?.takeIf { id -> linked.any { it.id == id } }
            )
        )
    }

    /** Controlled reappraisal: bounded voluntary affect regulation, improved by practice. */
    internal fun reappraise(scope: HerCognitionScopeState, now: Long, strength: Float = 1f): HerCognitionScopeState {
        val s = strength.coerceIn(0f, 2f)
        if (s <= 0f) return scope
        val skill = clamp(scope.psyche.reframeSkill)
        val release = (0.08f * s * (1f + skill)).coerceIn(0f, 0.25f)
        val dims = LinkedHashMap(scope.emotion.dims)
        val fast = LinkedHashMap(scope.emotion.fastDims)
        val pent = LinkedHashMap(scope.emotion.pent)
        for (name in NEGATIVE_EMOTIONS) {
            val value = dims[name] ?: 0f
            if (value > 0.0001f) {
                val cut = value * release
                val next = (value - cut).coerceAtLeast(0f)
                if (next < 0.0001f) dims.remove(name) else dims[name] = next
                fast[name] = ((fast[name] ?: 0f) - cut * (NATURE[name]?.quick ?: 0.4f)).coerceAtLeast(0f)
            }
            val held = pent[name] ?: 0f
            if (held > 0.0001f) {
                val cut = held * release * 0.8f
                val next = (held - cut).coerceAtLeast(0f)
                if (next < 0.0001f) pent.remove(name) else pent[name] = next
            }
        }
        val linkScale = 1f - release * 0.5f
        val links = scope.memoryLinks.map { link ->
            val neg = NEGATIVE_EMOTIONS.any { (link.dims[it] ?: 0f) > 0.0001f }
            if (!neg) link else link.copy(
                dims = link.dims.mapValues { (name, value) ->
                    if ((NATURE[name]?.valence ?: 0f) < 0f) clamp(value * linkScale) else value
                },
                intensity = clamp(link.intensity * (1f - release * 0.3f)),
                updatedAt = now
            )
        }
        return scope.copy(
            emotion = scope.emotion.copy(
                dims = dims, fastDims = fast, pent = pent,
                ruminationId = null, ruminationLoad = clamp(scope.emotion.ruminationLoad * (1f - release * 0.5f)),
                lastTickAt = now
            ),
            psyche = scope.psyche.copy(reframeSkill = clamp(skill + 0.01f * s)),
            memoryLinks = links, updatedAt = now
        )
    }

    internal fun sleepMaintenance(scope: HerCognitionScopeState, state: HerState, now: Long): HerCognitionScopeState {
        var next = tick(scope, now, asleep = true, energy = 0.7f)
        next = checkForesee(next, now, state).first
        val links = next.memoryLinks.sortedByDescending { it.intensity }.take(8)
        var reframed = 0f
        if (links.isNotEmpty()) {
            var dims = next.emotion.dims.toMutableMap()
            var fast = next.emotion.fastDims.toMutableMap()
            var pent = next.emotion.pent.toMutableMap()
            val updatedLinks = next.memoryLinks.map { link ->
                if (link !in links) return@map link
                val negative = link.dims.filterKeys { NATURE[it]?.valence ?: 0f < 0f }
                if (negative.isNotEmpty()) {
                    for ((name, value) in negative) {
                        val gain = min(0.04f, value * 0.08f)
                        dims[name] = clamp((dims[name] ?: 0f) + gain)
                        fast[name] = clamp((fast[name] ?: 0f) + gain * (NATURE[name]?.quick ?: 0.4f))
                        val held = pent[name] ?: 0f
                        if (held > 0f) {
                            val release = min(held, 0.03f)
                            pent[name] = (held - release).coerceAtLeast(0f)
                            if (pent[name] == 0f) pent.remove(name)
                        }
                        reframed += 0.02f
                    }
                }
                link.copy(
                    dims = link.dims.mapValues { (name, value) ->
                        if ((NATURE[name]?.valence ?: 0f) < 0f) clamp(value * 0.92f) else value
                    },
                    intensity = clamp(link.intensity * 0.95f),
                    updatedAt = now
                )
            }
            next = next.copy(
                emotion = next.emotion.copy(dims = dims, fastDims = fast, pent = pent),
                memoryLinks = updatedLinks
            )
        }
        var nextPsyche = next.psyche.copy(
            reframeSkill = clamp(next.psyche.reframeSkill + min(0.05f, reframed * 0.1f) + 0.01f)
        )
        // endSleep: emotion and fast traces ease, mood returns toward baseline, rumination released.
        val base = 0.5f * next.emotion.drift
        val dims = next.emotion.dims.mapValues { (_, v) -> clamp(v * 0.3f) }
        val fast = next.emotion.fastDims.mapValues { (_, v) -> clamp(v * 0.3f) }
        val mood = clamp(base + (next.emotion.mood - base) * 0.7f, -1f, 1f)
        val em = next.emotion.copy(
            dims = dims, fastDims = fast, mood = mood, ruminationId = null,
            ruminationLoad = 0f, lastTickAt = now
        )
        // Wake stabilizes fast transmitters without erasing long-term adaptation.
        var chem = next.neurochem
        chem = pulseChem(chem, HER_CHEM_NE, 0.04f)
        val self = next.selfModel.copy(
            knowledge = next.selfModel.knowledge.copy(bias = next.selfModel.knowledge.bias * 0.98f),
            conflicts = next.selfModel.conflicts.map { it.copy(reflected = true, pull = clamp(it.pull * 0.7f)) }
        )
        return next.copy(
            emotion = em, neurochem = chem, psyche = nextPsyche, selfModel = self,
            lastSleepAt = now, updatedAt = now
        )
    }

    internal fun appendProcessed(scope: HerCognitionScopeState, eventId: String): List<String> =
        (scope.processedEvents.filterNot { it == eventId } + eventId).takeLast(MAX_PROCESSED)
}
