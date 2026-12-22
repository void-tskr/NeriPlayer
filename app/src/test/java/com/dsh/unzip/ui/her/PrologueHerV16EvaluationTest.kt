package com.dsh.unzip.ui.her

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PrologueHerV16EvaluationTest {
    @Test
    fun `fixed eval harness compares 1_6 against reproduced 1_5 baseline with separate metrics`() = runTest {
        PrologueHerRecallRuntime.clear()
        val base = PrologueHerIdentityBootstrap.ensureLocalIdentity(HerState())
        val scopes = base.identity.scopes
        val scope = scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        val group = HerScope(
            id = "eval-group", type = HER_SCOPE_TYPE_GROUP,
            characterInstanceId = base.characterInstanceId
        )
        val state = base.copy(
            identity = base.identity.copy(scopes = scopes + group),
            memories = listOf(
                HerMemory(id = "cat", content = "用户喜欢猫", scopeId = scope.id, importance = 1, confidence = 0.5f,
                    lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE, createdAt = 10L, updatedAt = 10L, occurredAt = 10L),
                HerMemory(id = "birth", content = "用户出生日期是五月一日", scopeId = scope.id, importance = 2, confidence = 0.7f,
                    lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE, createdAt = 20L, updatedAt = 20L, occurredAt = 12345L),
                HerMemory(id = "coffee", content = "用户喜欢喝咖啡", scopeId = scope.id, importance = 2, confidence = 0.7f,
                    lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE, createdAt = 30L, updatedAt = 30L, occurredAt = 30L),
                HerMemory(id = "tea-active", content = "用户喜欢喝茶", scopeId = scope.id, importance = 3, confidence = 0.8f,
                    userConfirmed = true, lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE, createdAt = 40L, updatedAt = 40L,
                    occurredAt = 40L),
                HerMemory(id = "tea-disputed", content = "用户不喜欢喝茶", scopeId = scope.id, importance = 3,
                    confidence = 0.8f, userConfirmed = true, lifecycle = HER_MEMORY_LIFECYCLE_DISPUTED,
                    createdAt = 50L, updatedAt = 50L, occurredAt = 50L),
                HerMemory(id = "group-secret", content = "用户喜欢猫和群秘密", scopeId = group.id, importance = 5,
                    confidence = 1f, lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE, createdAt = 60L, updatedAt = 60L)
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
            HerMemoryEvalCase("unrelated", "量子纠缠实验", expectedMemoryIds = emptySet()),
            HerMemoryEvalCase("coffee", "喝咖啡", expectedMemoryIds = setOf("coffee")),
            HerMemoryEvalCase("conflict", "喜欢喝茶", expectedMemoryIds = setOf("tea-active"),
                isConflictCase = true),
            HerMemoryEvalCase("scope-isolation", "群秘密", expectedMemoryIds = emptySet()),
            HerMemoryEvalCase("fact", "用户喜欢猫", expectedMemoryIds = setOf("cat")),
            HerMemoryEvalCase("mars", "火星殖民地", expectedMemoryIds = emptySet())
        )
        val legacy = PrologueHerMemoryEvaluation.evaluate(state, access, cases, HerMemoryEvalEngine.LEGACY_1_5, now = 1000L)
        val governed = PrologueHerMemoryEvaluation.evaluate(state, access, cases, HerMemoryEvalEngine.GOVERNED_1_6, now = 1000L)

        assertEquals(9, governed.caseCount)
        assertEquals(9, legacy.caseCount)
        // No-answer cases are classified separately and never inflate fact hits.
        assertEquals(3, governed.noAnswerCaseCount)
        assertEquals(6, governed.answerableCaseCount)
        assertEquals(5, governed.factCaseCount)
        assertEquals(1.0, governed.factHitRate, 0.0)
        assertEquals(1.0, governed.noAnswerCorrectRate, 0.0)
        assertEquals(0, governed.errorRecallCaseCount)
        assertEquals(6, governed.correctRecallCaseCount)
        // Memory Recall@5 is memory-only; Event Recall@3 is event-only.
        assertEquals(1.0, governed.memoryRecallAt5, 0.0)
        assertEquals(1.0, governed.recallAt5, 0.0)
        assertEquals(1.0, governed.eventRecallAt3, 0.0)
        assertEquals(1.0, governed.memoryPrecisionAt5, 0.0)
        assertEquals(1.0, governed.temporalAccuracy, 0.0)
        assertEquals(1, governed.conflictCaseCount)
        assertEquals(1.0, governed.conflictAccuracy, 0.0)
        assertEquals(0, governed.duplicateRate, 0.0)
        // Reproduced legacy baseline has unthresholded false recall and mixed lengths.
        assertTrue(legacy.errorRecallRate > governed.errorRecallRate)
        assertTrue(legacy.errorRecallCaseCount >= 1)
        assertTrue(governed.errorRecallRate < 0.2)
        assertTrue(governed.averageResultCount < legacy.averageResultCount)
        assertTrue(legacy.averageResultCount >= 1.0)
        PrologueHerRecallRuntime.clear()
    }
}
