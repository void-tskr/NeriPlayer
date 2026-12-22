package com.dsh.unzip.ui.her

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PrologueHerCognitionEngineTest {
    private val engine = PrologueHerCognitionEngine
    private val scopeId = "scope-cognition-test"
    private fun baseScope() = HerCognitionScopeState(scopeId = scopeId)
    private fun appraisal(vararg feelings: Pair<String, Float>, hold: Boolean = false, about: String = "", cues: List<String> = emptyList(), userFeels: Map<String, Float> = emptyMap()) =
        HerCognitiveAppraisal(feelings = feelings.toMap(), userFeels = userFeels, about = about, hold = hold, cues = cues, source = "test")

    @Test
    fun `thirteen emotion dimensions decay with fast slow continuity and bounded time rollback`() = runTest {
        val now = 1_000_000L
        val scope = engine.applyEvent(baseScope(), appraisal(*engine.EMOTION_ORDER.map { it to 0.6f }.toTypedArray()), now)
        assertEquals(13, scope.emotion.dims.size)
        assertTrue(engine.EMOTION_ORDER.all { (scope.emotion.dims[it] ?: 0f) > 0f })
        val joy = scope.emotion.dims.getValue("喜")
        assertTrue(scope.emotion.fastDims.getValue("喜") in 0.0001f..joy)
        assertTrue(scope.emotion.mood.isFinite() && scope.emotion.mood in -1f..1f)
        assertTrue(scope.psyche.turns == 1)

        val ticked = engine.tick(scope, now + 3_600_000L)
        val joyAfter = ticked.emotion.dims.getValue("喜")
        assertTrue(joyAfter < joy && joyAfter > 0.001f)
        assertTrue((ticked.emotion.fastDims["喜"] ?: 0f) < (scope.emotion.fastDims["喜"] ?: 0f))
        // Clock rollback never rewinds stored elapsed time or produces NaN.
        val rolled = engine.tick(ticked, now)
        assertEquals(ticked.emotion.dims, rolled.emotion.dims)
        assertEquals(ticked.updatedAt, rolled.updatedAt)
        // Long virtual time decays toward baseline without overflow.
        val longAfter = engine.tick(ticked, now + 365L * 86_400_000L)
        assertTrue(longAfter.emotion.dims.values.all { it < 0.001f && it.isFinite() })
        assertTrue(longAfter.emotion.mood.isFinite())
        // A later event retains continuity with the existing mood/dims instead of regenerating.
        val next = engine.applyEvent(longAfter, appraisal("喜" to 0.2f), now + 365L * 86_400_000L + 1000L)
        assertTrue(next.emotion.dims.getValue("喜") > (longAfter.emotion.dims["喜"] ?: 0f))
    }

    @Test
    fun `mood baseline drift and stake slow important emotion decay`() = runTest {
        val now = 2_000_000L
        val low = engine.applyEvent(baseScope(), appraisal("悲" to 0.2f), now)
        val strong = engine.applyEvent(baseScope(), appraisal("悲" to 0.95f), now)
        val lowHour = engine.tick(low, now + 3_600_000L)
        val strongHour = engine.tick(strong, now + 3_600_000L)
        // Strong event leaves a larger stake, slowing its tail relative to its own start.
        assertTrue((strong.emotion.stake["悲"] ?: 0f) > (low.emotion.stake["悲"] ?: 0f))
        assertTrue((strongHour.emotion.dims["悲"] ?: 0f) > (lowHour.emotion.dims["悲"] ?: 0f))
        // Repeated negative events move mood and drift; baseline followers settle toward drift.
        var repeated = baseScope()
        var t = now
        repeat(8) {
            t += 1000L
            repeated = engine.applyEvent(repeated, appraisal("悲" to 0.8f), t)
        }
        assertTrue(repeated.emotion.mood < 0f)
        assertTrue(repeated.emotion.drift < 0f)
        val settled = engine.tick(repeated, t + 72L * 3_600_000L)
        assertTrue(settled.emotion.mood <= 0f)
        assertTrue(engine.projectScope(settled, scopeId, t + 72L * 3_600_000L).moodLabel != "很好")
    }

    @Test
    fun `suppressed emotion is held bounded leaks and sleep eases it`() = runTest {
        val now = 3_000_000L
        var held = baseScope()
        repeat(3) { held = engine.applyEvent(held, appraisal("悲" to 0.9f, "忧" to 0.5f, hold = true), now) }
        var open = baseScope()
        repeat(3) { open = engine.applyEvent(open, appraisal("悲" to 0.9f, "忧" to 0.5f, hold = false), now) }
        val heldPent = held.emotion.pent.values.sum()
        assertTrue(heldPent > 0.1f && heldPent <= engine.PENT_MAX_HOLD + 0.0001f)
        assertTrue((held.emotion.dims["悲"] ?: 0f) < (open.emotion.dims["悲"] ?: 0f))
        val beforeDims = held.emotion.dims.values.sum()
        val leaked = engine.tick(held, now + 60_000L)
        val pentAfter = leaked.emotion.pent.values.sum()
        assertTrue(pentAfter < heldPent)
        assertTrue(leaked.emotion.dims.values.sum() > beforeDims)
        // Sleep eases emotions, releases pent-up affect/rumination and trains reappraisal.
        val slept = engine.sleepMaintenance(open, HerState(), now + 60_000L)
        assertTrue(slept.emotion.dims.values.sum() < open.emotion.dims.values.sum())
        assertEquals(null, slept.emotion.ruminationId)
        assertTrue(slept.psyche.reframeSkill > 0f)
    }

    @Test
    fun `habituation sensitization care contagion and reframe skill`() = runTest {
        val now = 4_000_000L
        var psyche = HerPsycheState()
        val (afterFirst, firstScale) = engine.adaptHabit(psyche, "cat|喜", 0.7f, 0.8f, now)
        val (afterSecond, secondScale) = engine.adaptHabit(afterFirst, "cat|喜", 0.7f, 0.8f, now + 60_000L)
        assertTrue(secondScale < firstScale) // repeated same-direction stimulus habituates
        assertTrue(afterSecond.habits.getValue("cat|喜").n > afterFirst.habits.getValue("cat|喜").n)
        assertTrue(afterSecond.habits.getValue("cat|喜").s > 0f) // strong event also sensitizes
        assertTrue(engine.adaptHabit(afterSecond, "cat|喜", 0.2f, 0.8f, now + 10L * 60_000L).second < secondScale)
        // Care starts modest, grows with repeated about events, and decays over time.
        var cared = baseScope()
        repeat(5) { cared = engine.applyEvent(cared, appraisal("喜" to 0.5f, about = "小猫"), now + it * 1000L) }
        val careWeight = engine.careFor(cared.psyche, "小猫")
        assertTrue(careWeight > 0.5f)
        val decayed = engine.tick(cared, now + 120L * 86_400_000L)
        assertTrue(engine.careFor(decayed.psyche, "小猫") < careWeight)
        // Contagion is limited to closeness inside a Scope; a stranger transmits almost nothing.
        val stranger = engine.applyEvent(baseScope(), appraisal(userFeels = mapOf("悲" to 0.8f)), now)
        val closeBase = baseScope().copy(psyche = HerPsycheState(chatDays = (1..20).map { "2026-01-$it" }, turns = 500))
        val close = engine.applyEvent(closeBase, appraisal(userFeels = mapOf("悲" to 0.8f)), now)
        assertTrue((close.emotion.dims["悲"] ?: 0f) > (stranger.emotion.dims["悲"] ?: 0f))
        assertTrue((close.emotion.dims["悲"] ?: 0f) > 0.01f)
    }

    @Test
    fun `neurochem adaptation fatigue and all downstream modulations affect outcomes`() = runTest {
        val now = 5_000_000L
        var neuro = HerNeurochemState()
        val baseDa = engine.neurochemLevel(neuro, HER_CHEM_DA)
        val first = engine.pulseChem(neuro, HER_CHEM_DA, 0.2f)
        val second = engine.pulseChem(first, HER_CHEM_DA, 0.2f)
        val third = engine.pulseChem(second, HER_CHEM_DA, 0.2f)
        val d1 = engine.neurochemLevel(first, HER_CHEM_DA) - baseDa
        val d2 = engine.neurochemLevel(second, HER_CHEM_DA) - engine.neurochemLevel(first, HER_CHEM_DA)
        val d3 = engine.neurochemLevel(third, HER_CHEM_DA) - engine.neurochemLevel(second, HER_CHEM_DA)
        assertTrue(d1 > 0f)
        assertTrue(d2 < d1 || d3 < d2) // repeated dosing attenuates (receptor adaptation/fatigue)
        assertTrue((second.fatigueUp[HER_CHEM_DA] ?: 0f) > 0f)
        val recovered = engine.tickChem(third, 72 * 60f, asleep = false)
        assertTrue(kotlin.math.abs(engine.neurochemLevel(recovered, HER_CHEM_DA) - 0.5f) < 0.05f)

        fun scopeWith(chem: String, value: Float): HerCognitionScopeState {
            val base = HerNeurochemState()
            val transmitters = if (chem in setOf(HER_CHEM_DA, HER_CHEM_NE, HER_CHEM_ACH, HER_CHEM_HT)) {
                base.transmitters + (chem to value)
            } else base.transmitters
            val hormones = if (chem in setOf(HER_CHEM_CORTISOL, HER_CHEM_OXYTOCIN)) {
                base.hormones + (chem to value)
            } else base.hormones
            return baseScope().copy(neurochem = base.copy(transmitters = transmitters, hormones = hormones))
        }
        // HT: low serotonin amplifies negative affect/rumination risk.
        val lowHt = engine.applyEvent(scopeWith(HER_CHEM_HT, 0.1f), appraisal("悲" to 0.2f), now)
        val highHt = engine.applyEvent(scopeWith(HER_CHEM_HT, 0.9f), appraisal("悲" to 0.2f), now)
        assertTrue((lowHt.emotion.dims["悲"] ?: 0f) > (highHt.emotion.dims["悲"] ?: 0f))
        assertTrue(engine.effects(lowHt).ruminationRisk > engine.effects(highHt).ruminationRisk)
        // Cortisol/stress increases negative reactivity.
        val highCort = engine.applyEvent(scopeWith(HER_CHEM_CORTISOL, 0.9f), appraisal("悲" to 0.2f), now)
        val lowCort = engine.applyEvent(scopeWith(HER_CHEM_CORTISOL, 0.05f), appraisal("悲" to 0.2f), now)
        assertTrue((highCort.emotion.dims["悲"] ?: 0f) > (lowCort.emotion.dims["悲"] ?: 0f))
        // DA wanting, oxytocin bonding and NE selection affect positive appraisal.
        val highDa = engine.applyEvent(scopeWith(HER_CHEM_DA, 0.95f), appraisal("喜" to 0.15f), now)
        val lowDa = engine.applyEvent(scopeWith(HER_CHEM_DA, 0.05f), appraisal("喜" to 0.15f), now)
        assertTrue((highDa.emotion.dims["喜"] ?: 0f) > (lowDa.emotion.dims["喜"] ?: 0f))
        val highOxy = engine.applyEvent(scopeWith(HER_CHEM_OXYTOCIN, 0.9f), appraisal("喜" to 0.15f), now)
        val lowOxy = engine.applyEvent(scopeWith(HER_CHEM_OXYTOCIN, 0.05f), appraisal("喜" to 0.15f), now)
        assertTrue((highOxy.emotion.dims["喜"] ?: 0f) > (lowOxy.emotion.dims["喜"] ?: 0f))
        val highNe = engine.applyEvent(scopeWith(HER_CHEM_NE, 0.95f), appraisal("喜" to 0.15f), now)
        val lowNe = engine.applyEvent(scopeWith(HER_CHEM_NE, 0.05f), appraisal("喜" to 0.15f), now)
        assertTrue((highNe.emotion.dims["喜"] ?: 0f) > (lowNe.emotion.dims["喜"] ?: 0f))
        // ACh novelty bias affects cue-bearing encoding.
        val highAch = engine.applyEvent(scopeWith(HER_CHEM_ACH, 0.95f), appraisal("喜" to 0.15f, cues = listOf("新线索")), now)
        val lowAch = engine.applyEvent(scopeWith(HER_CHEM_ACH, 0.05f), appraisal("喜" to 0.15f, cues = listOf("新线索")), now)
        assertTrue((highAch.emotion.dims["喜"] ?: 0f) > (lowAch.emotion.dims["喜"] ?: 0f))
        assertTrue(engine.neurochemEffects(highAch.neurochem).wanting >= 0f)
    }

    @Test
    fun `controlled reappraisal reduces negative affect and improves with practice`() = runTest {
        val now = 5_500_000L
        val link = HerEmotionMemoryLink(
            id = "re-link", scopeId = scopeId, memoryIds = listOf("re-mem"),
            dims = mapOf("悲" to 0.6f, "喜" to 0.2f), intensity = 0.6f,
            createdAt = now, updatedAt = now
        )
        var scope = engine.applyEvent(baseScope().copy(memoryLinks = listOf(link)), appraisal("悲" to 0.8f, "忧" to 0.5f), now)
        val before = scope.emotion.dims.values.sum()
        val targetBefore = scope.emotion.dims.getValue("悲")
        val reappraised = engine.reappraise(scope, now + 60_000L, 1f)
        assertTrue(reappraised.emotion.dims.values.sum() < before)
        assertTrue(reappraised.emotion.dims.getValue("悲") < targetBefore)
        assertTrue(reappraised.psyche.reframeSkill > scope.psyche.reframeSkill)
        assertTrue(reappraised.memoryLinks.single().intensity <= link.intensity + 0.0001f)
        assertTrue(reappraised.memoryLinks.single().dims.getValue("喜") == link.dims.getValue("喜"))
        val noop = engine.reappraise(scope, now, 0f)
        assertEquals(scope, noop)
        repeat(20) { scope = engine.reappraise(scope, now + it * 1000L, 2f) }
        assertTrue(scope.emotion.dims.values.all { it >= 0f && it.isFinite() })
        assertTrue(scope.emotion.dims.values.sum() < before)
        assertTrue(scope.psyche.reframeSkill <= 1f)
    }

    @Test
    fun `self model agency needs fok predictions calibration and conflicts`() = runTest {
        val now = 6_000_000L
        var scope = baseScope()
        scope = engine.noteAgency(scope, "reply", "回复", true, now)
        assertTrue(kotlin.math.abs(scope.selfModel.agency.getValue("reply").expected - 0.625f) < 0.001f)
        assertTrue(scope.selfModel.conflicts.isEmpty())
        scope = engine.noteAgency(scope, "reply", "回复", true, now + 1L)
        val expectedBeforeFail = scope.selfModel.agency.getValue("reply").expected
        assertTrue(expectedBeforeFail > 0.65f)
        scope = engine.noteAgency(scope, "reply", "回复", false, now + 2L)
        assertTrue(scope.selfModel.conflicts.isNotEmpty())
        assertEquals(2, scope.selfModel.agency.getValue("reply").hit)
        assertEquals(3, scope.selfModel.agency.getValue("reply").count)
        assertTrue(scope.selfModel.agency.getValue("reply").expected < expectedBeforeFail)

        // Needs move with contact/novelty and decay; they never create messages/actions.
        var needsScope = scope
        needsScope = engine.applyEvent(needsScope, appraisal("喜" to 0.4f, cues = listOf("a", "b")), now)
        assertTrue(needsScope.selfModel.needs.contactLevel > 0f)
        assertTrue(needsScope.selfModel.needs.novelty > 0f)
        val afterTime = engine.tick(needsScope, now + 24L * 3_600_000L)
        assertTrue(afterTime.selfModel.needs.contactLevel < needsScope.selfModel.needs.contactLevel)
        assertTrue(afterTime.selfModel.needs.setpoints.isNotEmpty())
        assertTrue(engine.needs(afterTime).any { it["offset"] != 0f || it["setpoint"] != 0f })
        val stateWithMessages = HerState(messages = emptyList())
        assertTrue(engine.checkForesee(afterTime, now + 24L * 3_600_000L, stateWithMessages).first.selfModel.predictions.isEmpty())

        // Feeling-of-knowing calibration shifts bias; wrong confident recall creates conflict.
        var know = baseScope()
        assertTrue(kotlin.math.abs(engine.feelingOfKnowing(know, 0.5f) - 0.5f) < 0.001f)
        know = engine.noteKnowing(know, "记忆线索", 0.8f, got = false, now = now)
        assertTrue(know.selfModel.knowledge.bias < 0f)
        assertTrue(know.selfModel.conflicts.isNotEmpty())
        val fokAfter = engine.feelingOfKnowing(know, 0.5f)
        assertTrue(fokAfter < 0.5f)
        assertEquals(1, know.selfModel.knowledge.count)
        assertEquals(0, know.selfModel.knowledge.right)

        // Predictions: before due no check, wrong adds conflict, right updates calibration.
        val (withPred, pred) = engine.foresee(baseScope(), "feel", emotion = "喜", hours = 1f, sure = 0.8f, yes = true, now = now)
        assertNotNull(pred)
        val notDue = engine.checkForesee(withPred, now + 1000L)
        assertTrue(notDue.second.isEmpty())
        val wrong = engine.checkForesee(withPred, now + 3_600_001L)
        assertTrue(wrong.second.single().done == "wrong")
        assertTrue(wrong.first.selfModel.conflicts.isNotEmpty())
        assertEquals(1, wrong.first.selfModel.calibration.getValue("feel").count)
        assertEquals(0, wrong.first.selfModel.calibration.getValue("feel").hit)
        val (withSecond, _) = engine.foresee(wrong.first, "feel", emotion = "悲", hours = -1f, sure = 0.7f, yes = true, now = now + 3_600_002L)
        val right = engine.checkForesee(withSecond, now + 4_000_000L, feelProbe = { if (it == "悲") 0.4f else 0f })
        assertTrue(right.second.single().done == "right")
        assertEquals(1, right.first.selfModel.calibration.getValue("feel").hit)
        // Conflict decays with elapsed time.
        val decayed = engine.tick(right.first, now + 4_000_000L + 3_600_000L)
        assertTrue(decayed.selfModel.conflicts.sumOf { it.pull.toDouble() } <= right.first.selfModel.conflicts.sumOf { it.pull.toDouble() })
    }

    @Test
    fun `recall reevoke is capped by original intensity and bounded rumination drains`() = runTest {
        val now = 7_000_000L
        val link = HerEmotionMemoryLink(
            id = "em-link-1", scopeId = scopeId, memoryIds = listOf("mem-1"),
            dims = mapOf("悲" to 0.5f, "忧" to 0.2f), intensity = 0.5f,
            createdAt = now - 10_000L, updatedAt = now - 10_000L
        )
        var scope = baseScope().copy(memoryLinks = listOf(link))
        val (first, ids) = engine.reevokeLinks(scope, listOf("mem-1"), emptyList(), now)
        assertEquals(listOf("mem-1"), ids)
        val firstGain = first.emotion.dims.getValue("悲")
        assertTrue(firstGain > 0f && firstGain <= 0.5f)
        scope = first
        val (second, _) = engine.reevokeLinks(scope, listOf("mem-1"), emptyList(), now + 1L)
        val secondGain = (second.emotion.dims["悲"] ?: 0f) - firstGain
        assertTrue(secondGain >= 0f)
        assertTrue(secondGain <= firstGain + 0.0001f || (second.memoryLinks.single().recallCount == 2))
        assertTrue((second.emotion.dims["悲"] ?: 0f) <= link.intensity + 0.0001f)
        assertTrue(second.memoryLinks.single().recallCount == 2)

        val emoScope = baseScope().copy(
            emotion = HerEmotionState(dims = mapOf("忧" to 0.35f, "悲" to 0.35f), fastDims = mapOf("忧" to 0.2f, "悲" to 0.2f)),
            memoryLinks = listOf(link.copy(dims = mapOf("悲" to 0.5f, "忧" to 0.3f), id = "rum-link"))
        )
        val rum = engine.ruminate(emoScope, now, risk = 0.2f)
        assertNotNull(rum.emotion.ruminationId)
        assertTrue(rum.emotion.ruminationLoad > 0f && rum.emotion.ruminationLoad <= 1f)
        val twice = engine.ruminate(rum, now + 1000L, risk = 0.2f)
        assertTrue(twice.emotion.ruminationLoad <= 1f)
        val eventually = engine.ruminate(twice, now + 2000L, risk = 0.2f)
        assertEquals(null, eventually.emotion.ruminationId)
        val drained = engine.drainRumination(rum, now + 1000L)
        assertTrue(engine.neurochemLevel(drained.neurochem, HER_CHEM_HT) <= engine.neurochemLevel(rum.neurochem, HER_CHEM_HT))
        val interrupted = engine.interruptRumination(rum)
        assertEquals(null, interrupted.emotion.ruminationId)
        val darker = engine.ruminate(
            emoScope.copy(neurochem = emoScope.neurochem.copy(transmitters = emoScope.neurochem.transmitters + (HER_CHEM_HT to 0.1f))),
            now, risk = 0.2f
        )
        assertTrue(darker.emotion.ruminationLoad > 0f)
        val lighter = engine.ruminate(
            emoScope.copy(neurochem = emoScope.neurochem.copy(transmitters = emoScope.neurochem.transmitters + (HER_CHEM_HT to 0.9f))),
            now, risk = 0.2f
        )
        assertTrue(lighter.emotion.ruminationLoad <= darker.emotion.ruminationLoad)
    }

    @Test
    fun `appraisal rule fallback validates model values and rejects unknown emotions`() = runTest {
        val now = 8_000_000L
        val rule = engine.ruleAppraisal("谢谢你，今天真的很开心")
        assertTrue((rule.feelings["喜"] ?: 0f) > 0f)
        assertTrue(rule.source == "rule")
        val unknown = engine.normalizeAppraisal(
            HerCognitiveAppraisal(feelings = mapOf("不存在" to 5f), userFeels = emptyMap(), about = "", cues = emptyList())
        )
        assertEquals(null, unknown)
        val clamped = engine.normalizeAppraisal(
            HerCognitiveAppraisal(
                feelings = mapOf("喜" to 3f, "不存在" to 1f), userFeels = mapOf("悲" to -2f),
                about = "x".repeat(200), cues = (1..20).map { "c$it" }, source = "model"
            )
        )
        assertNotNull(clamped)
        assertTrue(kotlin.math.abs(clamped!!.feelings.getValue("喜") - 1f) < 0.001f)
        assertFalse(clamped.feelings.containsKey("不存在"))
        assertEquals(80, clamped.about.length)
        assertEquals(8, clamped.cues.size)
        // Extremely large one-event input is bounded and all dimensions stay finite.
        val bounded = engine.applyEvent(baseScope(), appraisal(*engine.EMOTION_ORDER.map { it to 100f }.toTypedArray()), now)
        assertTrue(bounded.emotion.dims.values.all { it in 0f..1f })
        assertTrue(bounded.emotion.dims.values.sum() <= 0.56f)
    }
}
