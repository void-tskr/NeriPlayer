package com.dsh.unzip.ui.her

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PrologueHerV16EvaluationTest {
    @Test
    fun `fixed eval harness compares 1_6 against reproduced 1_5 baseline`() = runTest {
        val base = PrologueHerIdentityBootstrap.ensureLocalIdentity(HerState())
        val scope = base.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        val state = base.copy(
            memories = listOf(
                HerMemory(id = "cat", content = "用户喜欢猫", scopeId = scope.id, importance = 1, confidence = 0.5f,
                    lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE, createdAt = 10L, updatedAt = 10L, occurredAt = 10L),
                HerMemory(id = "birth", content = "用户出生日期是五月一日", scopeId = scope.id, importance = 2, confidence = 0.7f,
                    lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE, createdAt = 20L, updatedAt = 20L, occurredAt = 12345L)
            ),
            events = listOf(HerEvent(id = "trip", summary = "用户去旅行了", scopeId = scope.id, importance = 3,
                lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE))
        )
        val access = (
            resolveScopeInState(state, state.characterInstanceId, HER_CHANNEL_LOCAL, HER_LOCAL_EXTERNAL_ID)
                as HerScopeResolution.Granted
            ).access
        val cases = listOf(
            HerMemoryEvalCase("cat", "喜欢猫", expectedMemoryIds = setOf("cat")),
            HerMemoryEvalCase("trip", "旅行", expectedEventIds = setOf("trip")),
            HerMemoryEvalCase("temporal", "出生日期", expectedMemoryIds = setOf("birth"),
                expectedTemporalMemoryId = "birth", expectedOccurredAt = 12345L),
            HerMemoryEvalCase("unrelated", "量子纠缠实验", expectedMemoryIds = emptySet())
        )
        val legacy = PrologueHerMemoryEvaluation.evaluate(state, access, cases, HerMemoryEvalEngine.LEGACY_1_5, now = 1000L)
        val governed = PrologueHerMemoryEvaluation.evaluate(state, access, cases, HerMemoryEvalEngine.GOVERNED_1_6, now = 1000L)
        assertEquals(4, governed.caseCount)
        assertTrue(legacy.errorRecallRate > governed.errorRecallRate)
        assertTrue(governed.errorRecallRate < 0.2)
        assertTrue(governed.recallAt5 >= 0.9)
        assertEquals(1.0, governed.temporalAccuracy, 0.0)
        assertTrue(governed.averageResultCount < legacy.averageResultCount)
        assertTrue(legacy.averageResultCount >= 1.0)
    }
}
