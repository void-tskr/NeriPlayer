package com.dsh.unzip.ui.her

import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private class ReviewStateStorage(var state: HerState) : HerStateStorage {
    override suspend fun load(): HerStateReadResult = HerStateReadResult.Success(state)
    override suspend fun save(state: HerState): Result<Unit> {
        this.state = state
        return Result.success(Unit)
    }
    override suspend fun backup(prefix: String): Result<Unit> = Result.success(Unit)
    override suspend fun eraseDerived(
        tombstone: HerMemoryErasureTombstone,
        committedState: HerState
    ): Result<Unit> = Result.success(Unit)
}

private class ReviewTaskStorage(var state: HerMemoryWorkState = HerMemoryWorkState()) : HerMemoryTaskStorage {
    override suspend fun load(): Result<HerMemoryWorkState> = Result.success(state)
    override suspend fun save(state: HerMemoryWorkState): Result<Unit> {
        this.state = state
        return Result.success(Unit)
    }
}

private class ReviewGraphStorage(var bundle: HerMemoryGraphBundle = HerMemoryGraphBundle()) : HerMemoryGraphStorage {
    override suspend fun load(): Result<HerMemoryGraphBundle> = Result.success(bundle)
    override suspend fun save(bundle: HerMemoryGraphBundle): Result<Unit> {
        this.bundle = bundle
        return Result.success(Unit)
    }
}

class PrologueHerMemoryReviewFixesTest {
    private fun baseState(): HerState = PrologueHerIdentityBootstrap.ensureLocalIdentity(HerState())

    private fun localAccess(state: HerState): HerAccessContext = (
        resolveScopeInState(state, state.characterInstanceId, HER_CHANNEL_LOCAL, HER_LOCAL_EXTERNAL_ID)
            as HerScopeResolution.Granted
        ).access

    private fun privateScope(state: HerState) = state.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }

    private fun stateWithOneMemory(): HerState {
        val base = baseState()
        val scope = privateScope(base)
        return base.copy(
            memories = listOf(
                HerMemory(
                    id = "review-mem", content = "用户喜欢海边", scopeId = scope.id,
                    layer = HER_MEMORY_LAYER_L1, lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE,
                    sourceMessageIds = listOf("review-src")
                )
            )
        )
    }

    private fun embeddingState(enabled: Boolean = true): HerState {
        val base = stateWithOneMemory()
        return base.copy(
            settings = base.settings.copy(
                cloud = base.settings.cloud.copy(
                    embeddingEnabled = enabled,
                    embeddingModel = if (enabled) "test-embedding-model" else ""
                )
            )
        )
    }

    private fun runner(
        build: suspend (HerState, HerVectorCache, String, String) -> Result<HerVectorCache>,
        save: suspend (HerVectorCache) -> Boolean,
        onUpdate: (HerVectorCache) -> Unit = {},
        onLoadSecrets: () -> Unit = {}
    ) = PrologueHerVectorReindexRunner(
        loadSecrets = { onLoadSecrets(); HerSecrets(apiKey = "test-key") },
        currentCache = { HerVectorCache() },
        build = build,
        save = save,
        updateCache = onUpdate
    )

    private data class SleepHarness(
        val coordinator: PrologueHerStateCoordinator,
        val taskStore: PrologueHerMemoryTaskStore,
        val orchestrator: PrologueHerSleepOrchestrator,
        val access: HerAccessContext,
        val state: HerState
    )

    private fun sleepHarness(
        state: HerState,
        callback: (suspend (HerState) -> HerVectorReindexResult)?,
        now: Long = 1_000L
    ): SleepHarness {
        val coordinator = PrologueHerStateCoordinator(ReviewStateStorage(state))
        val taskStore = PrologueHerMemoryTaskStore(ReviewTaskStorage())
        val graphStore = PrologueHerMemoryGraphStore(ReviewGraphStorage())
        val orchestrator = PrologueHerSleepOrchestrator(
            coordinator = coordinator,
            taskStore = taskStore,
            graphStore = graphStore,
            now = { now },
            onVectorReindex = callback
        )
        return SleepHarness(coordinator, taskStore, orchestrator, localAccess(state), state)
    }

    @After
    fun tearDown() {
        kotlinx.coroutines.runBlocking { PrologueHerMemoryTrace.clear() }
    }

    @Test
    fun `embedding disabled returns explicit skipped and never runs build or save`() = runTest {
        val state = embeddingState(enabled = false)
        var loaded = 0
        var built = 0
        var saved = 0
        var updated = 0
        val result = runner(
            build = { _, _, _, _ -> built++; error("must not build when embedding disabled") },
            save = { saved++; true },
            onUpdate = { updated++ },
            onLoadSecrets = { loaded++ }
        ).run(state)
        assertEquals(HerVectorReindexStatus.SKIPPED, result.status)
        assertEquals("embedding_disabled", result.reason)
        assertEquals(0, loaded)
        assertEquals(0, built)
        assertEquals(0, saved)
        assertEquals(0, updated)
    }

    @Test
    fun `vector build failure makes REINDEX failed in task store trace and worker retry`() = runTest {
        PrologueHerMemoryTrace.clear()
        val state = embeddingState(enabled = true)
        var saved = 0
        var updated = 0
        val buildResult = runner(
            build = { _, _, _, _ -> Result.failure(IllegalStateException("embedding HTTP 500")) },
            save = { saved++; true },
            onUpdate = { updated++ }
        ).run(state)
        assertEquals(HerVectorReindexStatus.FAILED, buildResult.status)
        assertTrue(buildResult.reason.contains("vector_build_failed"))
        assertTrue(buildResult.reason.contains("embedding HTTP 500"))
        assertEquals(0, saved)
        assertEquals(0, updated)

        val harness = sleepHarness(stateWithOneMemory(), { _ -> buildResult })
        val outcome = harness.orchestrator.run(harness.access, dayKey = "review-build-fail")
        assertTrue(outcome.errors.toString(), outcome.errors.any {
            it.contains("REINDEX vector sync") && it.contains("vector_build_failed")
        })
        assertFalse(outcome.completedPhases.contains("REINDEX"))
        assertFalse(outcome.completedPhases.contains("FINALIZE"))
        assertEquals(HerVectorReindexStatus.FAILED, outcome.vectorReindex?.status)

        val tasks = harness.taskStore.load().getOrThrow().tasks
        val reindexTask = tasks.first { it.phase == "REINDEX" }
        assertEquals(HER_MEMORY_TASK_STATUS_FAILED, reindexTask.status)
        assertNotEquals(HER_MEMORY_TASK_STATUS_COMPLETED, reindexTask.status)
        assertTrue(reindexTask.lastError.contains("vector_build_failed"))
        assertFalse(tasks.any { it.phase == "FINALIZE" })

        val events = PrologueHerMemoryTrace.snapshot(harness.access)
        assertTrue(events.any {
            it.event == "sleep_phase" && it.phase == "REINDEX" && it.reasonCode == "failed" &&
                it.errorClass.contains("vector_build_failed")
        })
        val runs = buildHerMemorySleepRuns(tasks, harness.state, harness.access)
        val run = runs.single { it.sleepId == outcome.sleepId }
        assertEquals(HerDiagnosticState.FAILED, run.overallState)
        assertEquals(HerDiagnosticState.FAILED, run.phases.first { it.phase == "REINDEX" }.state)
        assertEquals("失败", run.phases.first { it.phase == "REINDEX" }.statusLabel)
        assertEquals(HerDiagnosticState.NOT_EXECUTED, run.phases.first { it.phase == "FINALIZE" }.state)
        assertTrue(herSleepWorkerShouldRetry(outcome))
    }

    @Test
    fun `vector save failure makes REINDEX failed in task store trace and worker retry`() = runTest {
        PrologueHerMemoryTrace.clear()
        val state = embeddingState(enabled = true)
        var updated = 0
        val updatedCache = HerVectorCache(embeddingModel = "test-embedding-model")
        val saveResult = runner(
            build = { _, _, _, _ -> Result.success(updatedCache) },
            save = { false },
            onUpdate = { updated++ }
        ).run(state)
        assertEquals(HerVectorReindexStatus.FAILED, saveResult.status)
        assertEquals("vector_save_failed", saveResult.reason)
        assertEquals(0, updated)

        val harness = sleepHarness(stateWithOneMemory(), { _ -> saveResult })
        val outcome = harness.orchestrator.run(harness.access, dayKey = "review-save-fail")
        assertTrue(outcome.errors.any {
            it.contains("REINDEX vector sync") && it.contains("vector_save_failed")
        })
        assertFalse(outcome.completedPhases.contains("REINDEX"))
        assertEquals(HerVectorReindexStatus.FAILED, outcome.vectorReindex?.status)
        val tasks = harness.taskStore.load().getOrThrow().tasks
        val reindexTask = tasks.first { it.phase == "REINDEX" }
        assertEquals(HER_MEMORY_TASK_STATUS_FAILED, reindexTask.status)
        assertNotEquals(HER_MEMORY_TASK_STATUS_COMPLETED, reindexTask.status)
        assertEquals("vector_save_failed", reindexTask.lastError)
        assertTrue(PrologueHerMemoryTrace.snapshot(harness.access).any {
            it.event == "sleep_phase" && it.phase == "REINDEX" && it.reasonCode == "failed" &&
                it.errorClass == "vector_save_failed"
        })
        val run = buildHerMemorySleepRuns(tasks, harness.state, harness.access)
            .single { it.sleepId == outcome.sleepId }
        assertEquals(HerDiagnosticState.FAILED, run.overallState)
        assertEquals(HerDiagnosticState.FAILED, run.phases.first { it.phase == "REINDEX" }.state)
        assertTrue(herSleepWorkerShouldRetry(outcome))
    }

    @Test
    fun `embedding disabled marks REINDEX skipped and remains idempotent on resume`() = runTest {
        PrologueHerMemoryTrace.clear()
        val harness = sleepHarness(stateWithOneMemory(), { _ -> HerVectorReindexResult.skipped("embedding_disabled") })
        val outcome = harness.orchestrator.run(harness.access, dayKey = "review-skip")
        assertTrue(outcome.errors.toString(), outcome.errors.isEmpty())
        assertEquals(HerVectorReindexStatus.SKIPPED, outcome.vectorReindex?.status)
        assertTrue(outcome.completedPhases.contains("FINALIZE"))
        assertFalse(outcome.completedPhases.contains("REINDEX"))
        assertFalse(herSleepWorkerShouldRetry(outcome))
        val tasks = harness.taskStore.load().getOrThrow().tasks
        val reindexTask = tasks.first { it.phase == "REINDEX" }
        assertEquals(HER_MEMORY_TASK_STATUS_SKIPPED, reindexTask.status)
        assertTrue(reindexTask.checkpoint.contains("skipped:embedding_disabled"))
        assertTrue(tasks.filter { it.phase != "REINDEX" }.all { it.status == HER_MEMORY_TASK_STATUS_COMPLETED })
        assertTrue(PrologueHerMemoryTrace.snapshot(harness.access).any {
            it.event == "sleep_phase" && it.phase == "REINDEX" &&
                it.reasonCode == "skipped_embedding_disabled"
        })
        val run = buildHerMemorySleepRuns(tasks, harness.state, harness.access)
            .single { it.sleepId == outcome.sleepId }
        assertEquals(HerDiagnosticState.SKIPPED, run.phases.first { it.phase == "REINDEX" }.state)
        assertEquals("已跳过", run.phases.first { it.phase == "REINDEX" }.statusLabel)
        assertEquals(HerDiagnosticState.SKIPPED, run.overallState)

        val second = harness.orchestrator.run(harness.access, dayKey = "review-skip")
        assertTrue(second.errors.toString(), second.errors.isEmpty())
        assertTrue(second.completedPhases.isEmpty())
        assertEquals(HerSleepPhase.entries.map { it.label }, second.skippedPhases)
        assertEquals(tasks, harness.taskStore.load().getOrThrow().tasks)
        assertFalse(herSleepWorkerShouldRetry(second))
    }

    @Test
    fun `unknown sleep task status is never aggregated as success`() = runTest {
        val state = baseState()
        val scope = privateScope(state)
        val access = localAccess(state)
        val unknownTasks = listOf(
            HerMemoryTask(
                taskId = "sleep-unknown:PLAN", idempotencyKey = "u-plan",
                taskType = HER_MEMORY_TASK_TYPE_SLEEP_STAGE, scopeId = scope.id,
                phase = "PLAN", status = "FUTURE_UNKNOWN_STATE", sleepId = "sleep-unknown",
                createdAt = 10L
            ),
            HerMemoryTask(
                taskId = "sleep-unknown:ELIGIBILITY", idempotencyKey = "u-elig",
                taskType = HER_MEMORY_TASK_TYPE_SLEEP_STAGE, scopeId = scope.id,
                phase = "ELIGIBILITY", status = HER_MEMORY_TASK_STATUS_COMPLETED,
                sleepId = "sleep-unknown", createdAt = 11L
            )
        )
        val run = buildHerMemorySleepRuns(unknownTasks, state, access).single()
        assertEquals(HerDiagnosticState.SUCCESS, run.phases.first { it.phase == "ELIGIBILITY" }.state)
        assertEquals(HerDiagnosticState.UNKNOWN, run.phases.first { it.phase == "PLAN" }.state)
        assertEquals(HerDiagnosticState.UNKNOWN, run.overallState)
        assertNotEquals(HerDiagnosticState.SUCCESS, run.overallState)
        assertEquals("未记录/未知", run.overallLabel)

        // Explicit success path remains SUCCESS when every phase is COMPLETED.
        val completedTasks = HerSleepPhase.entries.map { phase ->
            HerMemoryTask(
                taskId = "sleep-complete:${phase.label}", idempotencyKey = "c-${phase.label}",
                taskType = HER_MEMORY_TASK_TYPE_SLEEP_STAGE, scopeId = scope.id,
                phase = phase.label, status = HER_MEMORY_TASK_STATUS_COMPLETED,
                sleepId = "sleep-complete", createdAt = 20L
            )
        }
        val completeRun = buildHerMemorySleepRuns(completedTasks, state, access).single()
        assertEquals(HerDiagnosticState.SUCCESS, completeRun.overallState)
        assertEquals("成功", completeRun.overallLabel)

        // PENDING and RUNNING remain explicit non-success states.
        val pendingTasks = completedTasks.map {
            if (it.phase == "PLAN") it.copy(status = HER_MEMORY_TASK_STATUS_PENDING) else it
        }
        assertEquals(
            HerDiagnosticState.NOT_EXECUTED,
            buildHerMemorySleepRuns(pendingTasks, state, access).single().overallState
        )
        val runningTasks = completedTasks.map {
            if (it.phase == "PLAN") it.copy(status = HER_MEMORY_TASK_STATUS_RUNNING) else it
        }
        assertEquals(
            HerDiagnosticState.RUNNING,
            buildHerMemorySleepRuns(runningTasks, state, access).single().overallState
        )
    }

    @Test
    fun `cancelled sleep task still stops and requests worker retry`() = runTest {
        PrologueHerMemoryTrace.clear()
        val state = stateWithOneMemory()
        val scope = privateScope(state)
        val access = localAccess(state)
        val sleepId = "sleep-${scope.id}-review-cancel"
        val coordinator = PrologueHerStateCoordinator(ReviewStateStorage(state))
        val taskStore = PrologueHerMemoryTaskStore(ReviewTaskStorage())
        val graphStore = PrologueHerMemoryGraphStore(ReviewGraphStorage())
        val cancelledPlan = HerMemoryTask(
            taskId = "$sleepId:PLAN", idempotencyKey = "cancel-plan",
            taskType = HER_MEMORY_TASK_TYPE_SLEEP_STAGE, scopeId = scope.id,
            phase = "PLAN", status = HER_MEMORY_TASK_STATUS_PENDING,
            sleepId = sleepId, cancelRequested = true, createdAt = 1_000L
        )
        assertTrue(taskStore.upsert(cancelledPlan).isSuccess)
        val outcome = PrologueHerSleepOrchestrator(
            coordinator = coordinator,
            taskStore = taskStore,
            graphStore = graphStore,
            now = { 1_000L },
            onVectorReindex = { HerVectorReindexResult.completed() }
        ).run(access, dayKey = "review-cancel")
        assertTrue(outcome.errors.any { it.contains("PLAN: cancelled") })
        assertTrue(outcome.completedPhases.isEmpty())
        assertTrue(outcome.vectorReindex == null)
        assertTrue(herSleepWorkerShouldRetry(outcome))
        assertEquals(HER_MEMORY_TASK_STATUS_PENDING,
            taskStore.load().getOrThrow().tasks.single { it.taskId == "$sleepId:PLAN" }.status)
        assertTrue(PrologueHerMemoryTrace.snapshot(access).any {
            it.event == "sleep_phase" && it.phase == "PLAN" && it.reasonCode == "failed" &&
                it.errorClass == "cancelled"
        })
    }

    @Test
    fun `embedding enabled with missing callback fails REINDEX blocks finalize and retries`() = runTest {
        PrologueHerMemoryTrace.clear()
        val state = embeddingState(enabled = true)
        val harness = sleepHarness(state, callback = null)
        val outcome = harness.orchestrator.run(harness.access, dayKey = "review-missing-enabled")
        assertTrue(outcome.errors.toString(), outcome.errors.any {
            it.contains("REINDEX vector sync") && it.contains("vector_reindex_unavailable")
        })
        assertEquals(HerVectorReindexStatus.FAILED, outcome.vectorReindex?.status)
        assertEquals("vector_reindex_unavailable", outcome.vectorReindex?.reason)
        assertFalse(outcome.completedPhases.contains("REINDEX"))
        assertFalse(outcome.completedPhases.contains("FINALIZE"))

        val tasks = harness.taskStore.load().getOrThrow().tasks
        val reindexTask = tasks.first { it.phase == "REINDEX" }
        assertEquals(HER_MEMORY_TASK_STATUS_FAILED, reindexTask.status)
        assertEquals("vector_reindex_unavailable", reindexTask.lastError)
        assertFalse(tasks.any { it.phase == "FINALIZE" })

        val traceEvents = PrologueHerMemoryTrace.snapshot(harness.access)
        assertTrue(traceEvents.any {
            it.event == "sleep_phase" && it.phase == "REINDEX" &&
                it.reasonCode == "failed" && it.errorClass == "vector_reindex_unavailable"
        })
        val run = buildHerMemorySleepRuns(tasks, harness.state, harness.access)
            .single { it.sleepId == outcome.sleepId }
        assertEquals(HerDiagnosticState.FAILED, run.overallState)
        assertEquals(HerDiagnosticState.FAILED, run.phases.first { it.phase == "REINDEX" }.state)
        assertEquals(HerDiagnosticState.NOT_EXECUTED, run.phases.first { it.phase == "FINALIZE" }.state)
        assertTrue(herSleepWorkerShouldRetry(outcome))
    }

    @Test
    fun `embedding disabled with missing callback is legal skipped and does not retry`() = runTest {
        PrologueHerMemoryTrace.clear()
        val state = embeddingState(enabled = false)
        val harness = sleepHarness(state, callback = null)
        val outcome = harness.orchestrator.run(harness.access, dayKey = "review-missing-disabled")
        assertTrue(outcome.errors.toString(), outcome.errors.isEmpty())
        assertEquals(HerVectorReindexStatus.SKIPPED, outcome.vectorReindex?.status)
        assertEquals("embedding_disabled", outcome.vectorReindex?.reason)
        assertFalse(outcome.completedPhases.contains("REINDEX"))
        assertTrue(outcome.completedPhases.contains("FINALIZE"))
        assertFalse(herSleepWorkerShouldRetry(outcome))

        val tasks = harness.taskStore.load().getOrThrow().tasks
        val reindexTask = tasks.first { it.phase == "REINDEX" }
        assertEquals(HER_MEMORY_TASK_STATUS_SKIPPED, reindexTask.status)
        assertTrue(reindexTask.checkpoint.contains("skipped:embedding_disabled"))
        assertTrue(PrologueHerMemoryTrace.snapshot(harness.access).any {
            it.event == "sleep_phase" && it.phase == "REINDEX" &&
                it.reasonCode == "skipped_embedding_disabled"
        })
        val run = buildHerMemorySleepRuns(tasks, harness.state, harness.access)
            .single { it.sleepId == outcome.sleepId }
        assertEquals(HerDiagnosticState.SKIPPED, run.overallState)
        assertEquals(HerDiagnosticState.SKIPPED, run.phases.first { it.phase == "REINDEX" }.state)
    }

}
