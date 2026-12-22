package com.dsh.unzip.ui.her

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrologueHerV16SleepTest {
    private fun baseState(): HerState = PrologueHerIdentityBootstrap.ensureLocalIdentity(HerState())

    @Test
    fun `sleep stages are scope local idempotent and resumable`() = runTest {
        val base = baseState()
        val scope = base.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        val otherScope = HerScope(
            id = "other-scope", type = HER_SCOPE_TYPE_PRIVATE,
            characterInstanceId = base.characterInstanceId,
            ownerUserId = base.identity.ownerUserId
        )
        val state = base.copy(
            identity = base.identity.copy(scopes = base.identity.scopes + otherScope),
            memories = listOf(
                HerMemory(id = "m1", content = "用户喜欢咖啡", scopeId = scope.id, layer = HER_MEMORY_LAYER_L1,
                    lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE, proposalId = "p1", sourceMessageIds = listOf("a")),
                HerMemory(id = "m2", content = "用户喜欢咖啡", scopeId = scope.id, layer = HER_MEMORY_LAYER_L1,
                    lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE, proposalId = "p2", sourceMessageIds = listOf("b")),
                HerMemory(id = "m3", content = "过期偏好", scopeId = scope.id, layer = HER_MEMORY_LAYER_L1,
                    lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE, proposalId = "p3", sourceMessageIds = listOf("c"), validUntil = 1L),
                HerMemory(id = "other", content = "用户喜欢咖啡", scopeId = otherScope.id, layer = HER_MEMORY_LAYER_L1,
                    lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE, proposalId = "p4", sourceMessageIds = listOf("d"))
            )
        )
        val access = (
            resolveScopeInState(state, state.characterInstanceId, HER_CHANNEL_LOCAL, HER_LOCAL_EXTERNAL_ID)
                as HerScopeResolution.Granted
            ).access
        val storage = V16StateStorage(state)
        val coordinator = PrologueHerStateCoordinator(storage)
        val taskStorage = V16TaskSidecar()
        val taskStore = PrologueHerMemoryTaskStore(taskStorage)
        val graphStorage = V16GraphSidecar()
        val graphStore = PrologueHerMemoryGraphStore(graphStorage)
        var vectorCallbacks = 0
        val orchestrator = PrologueHerSleepOrchestrator(
            coordinator = coordinator,
            taskStore = taskStore,
            graphStore = graphStore,
            now = { 1_000L },
            onVectorReindex = { vectorCallbacks++; HerVectorReindexResult.completed() }
        )
        val first = orchestrator.run(access, dayKey = "2026-01-01")
        assertTrue(first.errors.toString(), first.errors.isEmpty())
        assertEquals(HerSleepPhase.entries.map { it.label }, first.completedPhases)
        assertTrue(first.proposalsSubmitted >= 1)
        assertTrue(first.proposalsAutoAccepted >= 1)
        assertTrue(first.graphRebuilt)
        assertEquals(scope.id, first.graphScopeId)
        assertEquals(1, vectorCallbacks)
        val saved = (coordinator.snapshot() as HerStateReadResult.Success).state
        assertTrue(saved.memoryProposals.all { it.scopeId == scope.id })
        assertFalse(saved.memoryProposals.any { it.scopeId == otherScope.id })
        assertEquals(HER_MEMORY_LIFECYCLE_EXPIRED, saved.memories.first { it.id == "m3" }.lifecycle)
        assertTrue(saved.memoryProposals.any {
            it.operation == HER_MEMORY_PROPOSAL_OP_MERGE && it.targetMemoryId == "m1"
        })
        assertTrue(saved.memoryProposals.any {
            it.operation == HER_MEMORY_PROPOSAL_OP_CREATE && it.layer == HER_MEMORY_LAYER_L2
        })
        assertEquals(1, graphStorage.bundle.graphs.size)
        assertEquals(scope.id, graphStorage.bundle.graphs.single().scopeId)
        assertTrue(graphStorage.bundle.graphs.single().nodes.none { it.memoryId == "other" })

        val proposalsAfterFirst = saved.memoryProposals
        val second = orchestrator.run(access, dayKey = "2026-01-01")
        assertTrue(second.errors.isEmpty())
        assertEquals(HerSleepPhase.entries.map { it.label }, second.skippedPhases)
        assertTrue(second.completedPhases.isEmpty())
        assertEquals(proposalsAfterFirst, (coordinator.snapshot() as HerStateReadResult.Success).state.memoryProposals)
        assertEquals(1, vectorCallbacks)
    }

    @Test
    fun `task sidecar updates are bounded and idempotent`() = runTest {
        val storage = V16TaskSidecar()
        val store = PrologueHerMemoryTaskStore(storage)
        val task = HerMemoryTask(
            taskId = "t1", idempotencyKey = "k1", scopeId = "s1", taskType = HER_MEMORY_TASK_TYPE_EXTRACT,
            status = HER_MEMORY_TASK_STATUS_RUNNING, attemptCount = 1
        )
        assertTrue(store.upsert(task).isSuccess)
        val updated = store.update("t1") {
            it.copy(status = HER_MEMORY_TASK_STATUS_COMPLETED, completedAt = 100L)
        }.getOrThrow()
        assertEquals(HER_MEMORY_TASK_STATUS_COMPLETED, updated?.tasks?.single()?.status)
        // Re-upserting the same taskId replaces, never duplicates.
        store.upsert(task)
        assertEquals(1, store.load().getOrThrow().tasks.size)
    }

    @Test
    fun `trace records no raw content and filters by authorized scope`() = runTest {
        PrologueHerMemoryTrace.clear()
        val base = baseState()
        val access = (
            resolveScopeInState(base, base.characterInstanceId, HER_CHANNEL_LOCAL, HER_LOCAL_EXTERNAL_ID)
                as HerScopeResolution.Granted
            ).access
        val privateScope = access.scopeId ?: error("no scope")
        PrologueHerMemoryTrace.record(HerMemoryTraceEvent(
            event = "retrieval_candidates", scopeId = privateScope, reasonCode = "below_threshold",
            sourceCount = 2, resultCount = 0
        ))
        PrologueHerMemoryTrace.record(HerMemoryTraceEvent(
            event = "retrieval_candidates", scopeId = "another-scope", reasonCode = "other"
        ))
        val visible = PrologueHerMemoryTrace.snapshot(access)
        assertEquals(1, visible.size)
        assertEquals(privateScope, visible.single().scopeId)
        assertFalse(visible.single().reasonCode.contains("\n"))
        assertFalse(visible.single().reasonCode.contains("SECRET-TEXT"))
        PrologueHerMemoryTrace.clear()
    }

    @Test
    fun `proactive compose only reads target private scope memories`() = runTest {
        val base = baseState()
        val privateScope = base.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        val groupScope = HerScope(
            id = "group-scope", type = HER_SCOPE_TYPE_GROUP,
            characterInstanceId = base.characterInstanceId
        )
        val state = base.copy(
            identity = base.identity.copy(scopes = base.identity.scopes + groupScope),
            memories = listOf(
                HerMemory(id = "private-ok", content = "私人咖啡偏好", scopeId = privateScope.id,
                    userConfirmed = true, lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE),
                HerMemory(id = "group-secret", content = "群秘密G-99", scopeId = groupScope.id,
                    userConfirmed = true, lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE),
                HerMemory(id = "private-unconfirmed", content = "未确认私人内容", scopeId = privateScope.id,
                    userConfirmed = false, lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE)
            )
        )
        val access = (
            resolveScopeInState(state, state.characterInstanceId, HER_CHANNEL_LOCAL, HER_LOCAL_EXTERNAL_ID)
                as HerScopeResolution.Granted
            ).access
        val draft = PrologueHerProactive.compose(state, access, now = 123_456L)
        assertTrue(draft.text.contains("私人咖啡偏好"))
        assertFalse(draft.text.contains("群秘密G-99"))
        assertFalse(draft.text.contains("未确认私人内容"))
        val noAccess = PrologueHerProactive.compose(state, null, now = 123_456L)
        assertFalse(noAccess.text.contains("私人咖啡偏好"))
        assertFalse(noAccess.text.contains("群秘密G-99"))
        assertEquals(null, noAccess.memoryId)
    }

    @Test
    fun `L0 reflex memory is bounded ttl scope local and never persistent`() = runTest {
        PrologueHerMemoryReflex.clear()
        PrologueHerMemoryReflex.remember("scope-a", "短时上下文A", 0L)
        assertEquals(1, PrologueHerMemoryReflex.snapshot("scope-a", 1L).size)
        assertTrue(PrologueHerMemoryReflex.snapshot("scope-b", 1L).isEmpty())
        assertTrue(PrologueHerMemoryReflex.snapshot("scope-a", PrologueHerMemoryReflex.TTL_MS + 1).isEmpty())
        repeat(30) { PrologueHerMemoryReflex.remember("scope-a", "条目$it", 100L) }
        assertTrue(PrologueHerMemoryReflex.snapshot("scope-a", 100L).size <= PrologueHerMemoryReflex.MAX_ENTRIES_PER_SCOPE)
        PrologueHerMemoryReflex.clear()
    }

    @Test
    fun `scope local competition inhibits duplicate weak memories only inside scope`() = runTest {
        PrologueHerRecallRuntime.clear()
        val base = baseState()
        val scope = base.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        val state = base.copy(memories = listOf(
            HerMemory(id = "strong", content = "用户喜欢咖啡", scopeId = scope.id, importance = 5,
                confidence = 0.9f, userConfirmed = true, lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE, layer = HER_MEMORY_LAYER_L2),
            HerMemory(id = "weak", content = "用户喜欢咖啡", scopeId = scope.id, importance = 1,
                confidence = 0.3f, userConfirmed = false, lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE, layer = HER_MEMORY_LAYER_L1)
        ))
        val access = (
            resolveScopeInState(state, state.characterInstanceId, HER_CHANNEL_LOCAL, HER_LOCAL_EXTERNAL_ID)
                as HerScopeResolution.Granted
            ).access
        val first = PrologueHerRetrieval.recall(state, access, "喜欢咖啡", queryVector = null, now = 100L)
        assertEquals(listOf("strong"), first.memories.map { it.id })
        val second = PrologueHerRetrieval.recall(state, access, "喜欢咖啡", queryVector = null, now = 101L)
        assertEquals(listOf("strong"), second.memories.map { it.id })
        val snap = PrologueHerRecallRuntime.snapshot(scope.id, 101L)
        assertTrue("weak" in snap.inhibitions)
        assertEquals("strong", snap.inhibitions["weak"]?.winnerId)
        PrologueHerRecallRuntime.clear()
    }

    @Test
    fun `graph store rejects corrupted checksum and can rebuild from state`() = runTest {
        val base = baseState()
        val scope = base.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        val state = base.copy(memories = listOf(
            HerMemory(id = "g1", content = "用户喜欢海边", scopeId = scope.id, lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE),
            HerMemory(id = "g2", content = "用户喜欢海边散步", scopeId = scope.id, lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE)
        ))
        val sidecar = V16GraphSidecar()
        val store = PrologueHerMemoryGraphStore(sidecar)
        val graph = PrologueHerMemoryGraph.build(state, scope.id, 10L)
        assertTrue(store.saveGraph(graph).isSuccess)
        assertEquals(1, store.loadValidated().getOrThrow().graphs.size)
        sidecar.bundle = sidecar.bundle.copy(graphs = sidecar.bundle.graphs.map { it.copy(checksum = "tampered") })
        assertTrue(store.loadValidated().getOrThrow().graphs.isEmpty())
        val rebuilt = PrologueHerMemoryGraph.build(state, scope.id, 20L)
        assertTrue(store.saveGraph(rebuilt).isSuccess)
        assertEquals(scope.id, store.loadValidated().getOrThrow().graphs.single().scopeId)
    }
}

private class V16StateStorage(var state: HerState) : HerStateStorage {
    override suspend fun load(): HerStateReadResult = HerStateReadResult.Success(state)
    override suspend fun save(state: HerState): Result<Unit> { this.state = state; return Result.success(Unit) }
    override suspend fun backup(prefix: String): Result<Unit> = Result.success(Unit)
}

private class V16TaskSidecar(var state: HerMemoryWorkState = HerMemoryWorkState()) : HerMemoryTaskStorage {
    override suspend fun load(): Result<HerMemoryWorkState> = Result.success(state)
    override suspend fun save(state: HerMemoryWorkState): Result<Unit> { this.state = state; return Result.success(Unit) }
}

private class V16GraphSidecar(var bundle: HerMemoryGraphBundle = HerMemoryGraphBundle()) : HerMemoryGraphStorage {
    override suspend fun load(): Result<HerMemoryGraphBundle> = Result.success(bundle)
    override suspend fun save(bundle: HerMemoryGraphBundle): Result<Unit> { this.bundle = bundle; return Result.success(Unit) }

}

