package com.dsh.unzip.ui.her

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class V2Storage(
    var state: HerState,
    var failCleanupTimes: Int = 0
) : HerStateStorage {
    var eraseCalls = 0
    var lastTombstone: HerMemoryErasureTombstone? = null
    override suspend fun load(): HerStateReadResult = HerStateReadResult.Success(state)
    override suspend fun save(state: HerState): Result<Unit> {
        this.state = state
        return Result.success(Unit)
    }
    override suspend fun backup(prefix: String): Result<Unit> = Result.success(Unit)
    override suspend fun eraseDerived(
        tombstone: HerMemoryErasureTombstone,
        committedState: HerState
    ): Result<Unit> {
        eraseCalls++
        lastTombstone = tombstone
        if (failCleanupTimes > 0) {
            failCleanupTimes--
            return Result.failure(IllegalStateException("simulated cleanup failure"))
        }
        return Result.success(Unit)
    }
}

private class V2GraphStorage(
    var bundle: HerMemoryGraphBundle = HerMemoryGraphBundle()
) : HerMemoryGraphStorage {
    var saves = 0
    override suspend fun load(): Result<HerMemoryGraphBundle> = Result.success(bundle)
    override suspend fun save(bundle: HerMemoryGraphBundle): Result<Unit> {
        this.bundle = bundle
        saves++
        return Result.success(Unit)
    }
}

private class V2SchedulerBackend : HerMemorySchedulerBackend {
    var periodicActive = false
    var nowActive = false
    var periodicUpserts = 0
    var periodicCancels = 0
    var nowCancels = 0
    override fun upsertPeriodicWork() {
        periodicUpserts++
        periodicActive = true
    }
    override fun cancelPeriodicWork() {
        periodicCancels++
        periodicActive = false
    }
    override fun enqueueNowWork() { nowActive = true }
    override fun cancelNowWork() {
        nowCancels++
        nowActive = false
    }
}

class PrologueHerV2FixTest {
    private fun baseState(): HerState = PrologueHerIdentityBootstrap.ensureLocalIdentity(HerState())
    private fun privateScope(state: HerState): HerScope =
        state.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
    private fun localAccess(state: HerState): HerAccessContext =
        (resolveScopeInState(
            state, state.characterInstanceId, HER_CHANNEL_LOCAL, HER_LOCAL_EXTERNAL_ID
        ) as HerScopeResolution.Granted).access
    private fun message(state: HerState, id: String, content: String, scopeId: String, at: Long = 100L): HerChatMessage =
        HerChatMessage(
            id = id, content = content, createdAt = at, scopeId = scopeId,
            channelId = if (scopeId == privateScope(state).id) {
                state.identity.channels.first { it.channelType == HER_CHANNEL_LOCAL }.id
            } else "", conversationId = ""
        )

    private suspend fun seedMessage(
        coordinator: PrologueHerStateCoordinator,
        access: HerAccessContext,
        id: String,
        content: String,
        at: Long
    ) {
        val scope = access.scopeId ?: error("no scope")
        val result = coordinator.updateWithAccess(access, reason = "seed") { state, _ ->
            state.copy(messages = state.messages + HerChatMessage(
                id = id, content = content, createdAt = at, scopeId = scope,
                channelId = access.channelId, conversationId = access.channelId
            ))
        }
        assertTrue(result is HerStateCommitResult.Committed)
    }

    // ---------------- P1-1: independent memory version and restore ----------------

    @Test
    fun `graph memory version ignores chat updates and invalidates on memory changes`() = runTest {
        val base = baseState()
        val scope = privateScope(base)
        val state = base.copy(memories = listOf(
            HerMemory(id = "m1", content = "用户喜欢咖啡", scopeId = scope.id, lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE),
            HerMemory(id = "m2", content = "用户喜欢咖啡和猫", scopeId = scope.id, lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE)
        ))
        val graph = PrologueHerMemoryGraph.build(state, scope.id, 100L)
        assertTrue(PrologueHerMemoryGraph.isUsable(graph, state, scope.id, 100L))
        val chatOnly = state.copy(
            stateRevision = state.stateRevision + 99,
            messages = state.messages + HerChatMessage(
                id = "chat", content = "普通聊天", scopeId = scope.id,
                channelId = state.identity.channels.first().id
            ),
            dynamicState = state.dynamicState.copy(mood = HerMood(name = "happy", intensity = 80))
        )
        assertEquals(
            PrologueHerMemoryGraph.scopeDataVersion(state, scope.id),
            PrologueHerMemoryGraph.scopeDataVersion(chatOnly, scope.id)
        )
        assertTrue(PrologueHerMemoryGraph.isUsable(graph, chatOnly, scope.id, 100L))
        PrologueHerStores.memoryGraphs = mapOf(scope.id to graph)
        assertEquals(setOf<String>(), PrologueHerMemoryGraphRuntime.invalidateChanged(chatOnly, 100L))
        assertNotNull(PrologueHerStores.memoryGraphs[scope.id])

        val eventChanged = chatOnly.copy(events = listOf(HerEvent(
            id = "ev", summary = "用户事件", scopeId = scope.id, lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE
        )))
        assertFalse(PrologueHerMemoryGraph.isUsable(graph, eventChanged, scope.id, 100L))
        val evidenceChanged = chatOnly.copy(memoryEvidences = listOf(HerMemoryEvidence(
            id = "evd", sourceId = "m1", scopeId = scope.id, contentHash = "h", excerpt = "e",
            memoryIds = listOf("m1")
        )))
        assertFalse(PrologueHerMemoryGraph.isUsable(graph, evidenceChanged, scope.id, 100L))
        val memoryChanged = chatOnly.copy(memories = chatOnly.memories.map {
            if (it.id == "m1") it.copy(content = "用户改喜欢茶") else it
        })
        assertFalse(PrologueHerMemoryGraph.scopeDataVersion(memoryChanged, scope.id) ==
            PrologueHerMemoryGraph.scopeDataVersion(chatOnly, scope.id))
        assertFalse(PrologueHerMemoryGraph.isUsable(graph, memoryChanged, scope.id, 100L))
        assertEquals(setOf(scope.id), PrologueHerMemoryGraphRuntime.invalidateChanged(memoryChanged, 100L))
        assertTrue(PrologueHerStores.memoryGraphs.isEmpty())
        PrologueHerStores.memoryGraphs = emptyMap()
    }

    @Test
    fun `graph restores from persisted file after restart rejects corruption and isolates scopes`() = runTest {
        val base = baseState()
        val scopeA = privateScope(base)
        val scopeB = HerScope(
            id = "scope-b", type = HER_SCOPE_TYPE_PRIVATE,
            characterInstanceId = base.characterInstanceId,
            ownerUserId = base.identity.ownerUserId
        )
        val state = base.copy(
            identity = base.identity.copy(scopes = base.identity.scopes + scopeB),
            memories = listOf(
                HerMemory(id = "a1", content = "用户喜欢咖啡", scopeId = scopeA.id, lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE),
                HerMemory(id = "a2", content = "用户喜欢咖啡和猫", scopeId = scopeA.id, lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE),
                HerMemory(id = "b1", content = "用户喜欢咖啡", scopeId = scopeB.id, lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE)
            )
        )
        val storage = V2GraphStorage()
        val firstStore = PrologueHerMemoryGraphStore(storage)
        val graphA = PrologueHerMemoryGraph.build(state, scopeA.id, 10L)
        val graphB = PrologueHerMemoryGraph.build(state, scopeB.id, 10L)
        assertTrue(firstStore.saveGraph(graphA).isSuccess)
        assertTrue(firstStore.saveGraph(graphB).isSuccess)
        assertFalse(PrologueHerMemoryGraph.isUsable(graphA, state, scopeB.id, 10L))
        assertFalse(PrologueHerMemoryGraph.isUsable(graphB, state, scopeA.id, 10L))
        val savesBeforeRestart = storage.saves
        PrologueHerStores.memoryGraphs = emptyMap()
        // Simulate a fresh process object over the same encrypted sidecar.
        val restartedStore = PrologueHerMemoryGraphStore(storage)
        val restored = PrologueHerMemoryGraphRuntime.restore(state, restartedStore, 20L)
        assertEquals(setOf(scopeA.id, scopeB.id), restored.keys)
        assertTrue(PrologueHerMemoryGraph.isUsable(restored.getValue(scopeA.id), state, scopeA.id, 20L))
        assertTrue(PrologueHerMemoryGraph.isUsable(restored.getValue(scopeB.id), state, scopeB.id, 20L))
        assertEquals(savesBeforeRestart, storage.saves) // recovered, not rebuilt, when valid

        // Process restart recovery participates in recall through the restored cache.
        val access = localAccess(state)
        val recalled = PrologueHerRetrieval.recall(state, access, "猫", null, now = 20L)
        assertEquals(listOf("a2"), recalled.memories.map { it.id })
        assertTrue(PrologueHerStores.memoryGraphs.containsKey(scopeA.id))

        // Corrupt checksum: safe discard + rebuild only the affected Scope.
        storage.bundle = storage.bundle.copy(graphs = storage.bundle.graphs.map {
            if (it.scopeId == scopeA.id) it.copy(checksum = "tampered") else it
        })
        val savesBeforeRepair = storage.saves
        PrologueHerStores.memoryGraphs = emptyMap()
        val repaired = PrologueHerMemoryGraphRuntime.restore(state, restartedStore, 30L)
        val repairedA = repaired.getValue(scopeA.id)
        assertTrue(PrologueHerMemoryGraph.validate(repairedA) == null)
        assertEquals(setOf("a1", "a2"), repairedA.nodes.map { it.memoryId }.toSet())
        assertTrue(repairedA.nodes.none { it.scopeId == scopeB.id })
        assertEquals(setOf("b1"), repaired.getValue(scopeB.id).nodes.map { it.memoryId }.toSet())
        assertTrue(storage.saves > savesBeforeRepair)
        PrologueHerStores.memoryGraphs = emptyMap()
    }

    // ---------------- P1-2: proposal review and decision closed loop ----------------

    @Test
    fun `proposal decisions validate evidence scope expiry and stay idempotent`() = runTest {
        val base = baseState()
        val scope = privateScope(base)
        val otherScope = HerScope(
            id = "other-scope", type = HER_SCOPE_TYPE_PRIVATE,
            characterInstanceId = base.characterInstanceId,
            ownerUserId = base.identity.ownerUserId
        )
        val initial = base.copy(
            identity = base.identity.copy(scopes = base.identity.scopes + otherScope),
            messages = listOf(HerChatMessage(
                id = "m-other", content = "其他 Scope 的秘密", scopeId = otherScope.id,
                channelId = "", conversationId = ""
            ))
        )
        val coordinator = PrologueHerStateCoordinator(V2Storage(initial))
        val access = localAccess(initial)
        seedMessage(coordinator, access, "m1", "用户喜欢咖啡", 100L)
        seedMessage(coordinator, access, "m2", "用户喜欢茶", 200L)

        val ok = HerMemoryProposal(
            scopeId = scope.id, idempotencyKey = "ok", layer = HER_MEMORY_LAYER_L1,
            operation = HER_MEMORY_PROPOSAL_OP_CREATE, content = "用户喜欢咖啡",
            sourceNature = HER_MEMORY_SOURCE_SOURCE_SUPPORTED, sourceMessageIds = listOf("m1"),
            importance = 4, confidence = 0.8f
        )
        assertTrue(coordinator.submitMemoryProposal(access, ok, 100L) is HerStateCommitResult.Committed)
        val pending = (coordinator.snapshot() as HerStateReadResult.Success).state.memoryProposals
            .first { it.idempotencyKey == "ok" }
        assertEquals(HER_MEMORY_PROPOSAL_STATUS_PENDING, pending.governanceStatus)
        assertEquals(100L + HER_MEMORY_PROPOSAL_TTL_MS, pending.expiresAt)
        assertTrue(coordinator.decideMemoryProposal(access, pending.id, true, now = 101L) is HerStateCommitResult.Committed)
        val accepted = (coordinator.snapshot() as HerStateReadResult.Success).state
        assertEquals(HER_MEMORY_PROPOSAL_STATUS_ACCEPTED,
            accepted.memoryProposals.first { it.id == pending.id }.governanceStatus)
        val created = accepted.memories.single()
        assertEquals(HER_MEMORY_LIFECYCLE_CANDIDATE, created.lifecycle)
        assertEquals(pending.id, created.proposalId)
        // Duplicate decision is idempotent: no second memory.
        val repeated = coordinator.decideMemoryProposal(access, pending.id, true, now = 102L)
        assertTrue(repeated is HerStateCommitResult.Committed)
        assertEquals(1, (coordinator.snapshot() as HerStateReadResult.Success).state.memories.size)

        val rejectedProposal = HerMemoryProposal(
            scopeId = scope.id, idempotencyKey = "reject", content = "用户喜欢茶",
            sourceMessageIds = listOf("m2"), importance = 2
        )
        coordinator.submitMemoryProposal(access, rejectedProposal, 110L)
        val rejectedId = (coordinator.snapshot() as HerStateReadResult.Success).state.memoryProposals
            .first { it.idempotencyKey == "reject" }.id
        assertTrue(coordinator.decideMemoryProposal(access, rejectedId, false, "no", 111L) is HerStateCommitResult.Committed)
        assertEquals(HER_MEMORY_PROPOSAL_STATUS_REJECTED,
            (coordinator.snapshot() as HerStateReadResult.Success).state.memoryProposals
                .first { it.id == rejectedId }.governanceStatus)
        assertEquals(1, (coordinator.snapshot() as HerStateReadResult.Success).state.memories.size)

        val missing = HerMemoryProposal(
            scopeId = scope.id, idempotencyKey = "missing", content = "无来源主张",
            sourceMessageIds = listOf("missing-msg")
        )
        coordinator.submitMemoryProposal(access, missing, 120L)
        val missingId = (coordinator.snapshot() as HerStateReadResult.Success).state.memoryProposals
            .first { it.idempotencyKey == "missing" }.id
        assertTrue(coordinator.decideMemoryProposal(access, missingId, true, now = 121L) is HerStateCommitResult.Committed)
        val missingAfter = (coordinator.snapshot() as HerStateReadResult.Success).state
        assertEquals("proposal_source_evidence_unavailable",
            missingAfter.memoryProposals.first { it.id == missingId }.rejectionReason)
        assertEquals(1, missingAfter.memories.size)

        val expired = HerMemoryProposal(
            scopeId = scope.id, idempotencyKey = "expired", content = "过期提案",
            sourceMessageIds = listOf("m1"), expiresAt = 200L
        )
        coordinator.submitMemoryProposal(access, expired, 130L)
        val expiredId = (coordinator.snapshot() as HerStateReadResult.Success).state.memoryProposals
            .first { it.idempotencyKey == "expired" }.id
        assertTrue(coordinator.decideMemoryProposal(access, expiredId, true, now = 300L) is HerStateCommitResult.Committed)
        val expiredAfter = (coordinator.snapshot() as HerStateReadResult.Success).state
        assertEquals(HER_MEMORY_PROPOSAL_STATUS_REJECTED,
            expiredAfter.memoryProposals.first { it.id == expiredId }.governanceStatus)
        assertEquals("proposal_expired", expiredAfter.memoryProposals.first { it.id == expiredId }.rejectionReason)
        assertEquals(1, expiredAfter.memories.size)

        val crossScope = HerMemoryProposal(
            scopeId = scope.id, idempotencyKey = "cross", content = "跨 Scope 来源",
            sourceMessageIds = listOf("m-other")
        )
        coordinator.submitMemoryProposal(access, crossScope, 140L)
        val crossId = (coordinator.snapshot() as HerStateReadResult.Success).state.memoryProposals
            .first { it.idempotencyKey == "cross" }.id
        assertTrue(coordinator.decideMemoryProposal(access, crossId, true, now = 141L) is HerStateCommitResult.Committed)
        val crossAfter = (coordinator.snapshot() as HerStateReadResult.Success).state
        assertEquals(HER_MEMORY_PROPOSAL_STATUS_REJECTED,
            crossAfter.memoryProposals.first { it.id == crossId }.governanceStatus)
        assertEquals("proposal_source_evidence_unavailable",
            crossAfter.memoryProposals.first { it.id == crossId }.rejectionReason)
        assertEquals(1, crossAfter.memories.size)
        assertEquals("合并记忆", herMemoryProposalOperationLabel(HER_MEMORY_PROPOSAL_OP_MERGE))
        assertEquals("待审核", herMemoryProposalStatusLabel(HER_MEMORY_PROPOSAL_STATUS_PENDING))
        assertEquals("已拒绝", herMemoryProposalStatusLabel(HER_MEMORY_PROPOSAL_STATUS_REJECTED))
    }

    @Test
    fun `L2 and L3 promotion require governed evidence and model extraction stays L1`() = runTest {
        val base = baseState()
        val scope = privateScope(base)
        val messages = listOf(
            message(base, "m1", "用户喝咖啡经历一", scope.id, 10L),
            message(base, "m2", "用户喝咖啡经历二", scope.id, 20L),
            message(base, "m3", "用户喝咖啡经历三", scope.id, 30L)
        )
        val state = base.copy(
            messages = messages,
            memories = listOf(
                HerMemory(id = "l1a", content = "用户喝咖啡A", scopeId = scope.id, layer = HER_MEMORY_LAYER_L1,
                    lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE, proposalId = "pa", sourceMessageIds = listOf("m1"),
                    sourceNature = HER_MEMORY_SOURCE_SYSTEM_OBSERVATION),
                HerMemory(id = "l1b", content = "用户喝咖啡B", scopeId = scope.id, layer = HER_MEMORY_LAYER_L1,
                    lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE, proposalId = "pb", sourceMessageIds = listOf("m2"),
                    sourceNature = HER_MEMORY_SOURCE_SYSTEM_OBSERVATION),
                HerMemory(id = "l2", content = "用户常喝咖啡", scopeId = scope.id, layer = HER_MEMORY_LAYER_L2,
                    lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE, proposalId = "pc", userConfirmed = true,
                    confidence = 0.8f, sourceNature = HER_MEMORY_SOURCE_SYSTEM_OBSERVATION,
                    sourceMessageIds = listOf("m1", "m2", "m3"), memoryVersion = 2),
                HerMemory(id = "l2weak", content = "用户常喝茶", scopeId = scope.id, layer = HER_MEMORY_LAYER_L2,
                    lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE, proposalId = "pd", userConfirmed = true,
                    confidence = 0.8f, sourceNature = HER_MEMORY_SOURCE_SYSTEM_OBSERVATION,
                    sourceMessageIds = listOf("m1", "m2"), memoryVersion = 1)
            )
        )
        val coordinator = PrologueHerStateCoordinator(V2Storage(state))
        val access = localAccess(state)

        // Valid L2 observation: two independent L1 memories with valid messages.
        val l2ok = HerMemoryProposal(
            scopeId = scope.id, idempotencyKey = "l2-ok", layer = HER_MEMORY_LAYER_L2,
            operation = HER_MEMORY_PROPOSAL_OP_CREATE, content = "用户每天喝咖啡",
            sourceNature = HER_MEMORY_SOURCE_SYSTEM_OBSERVATION,
            sourceMessageIds = listOf("m1", "m2"), evidenceMemoryIds = listOf("l1a", "l1b"),
            confidence = 0.8f
        )
        coordinator.submitMemoryProposal(access, l2ok, 100L)
        val l2okId = (coordinator.snapshot() as HerStateReadResult.Success).state.memoryProposals
            .first { it.idempotencyKey == "l2-ok" }.id
        assertTrue(coordinator.decideMemoryProposal(access, l2okId, true, now = 101L) is HerStateCommitResult.Committed)
        val l2after = (coordinator.snapshot() as HerStateReadResult.Success).state
        assertEquals(HER_MEMORY_PROPOSAL_STATUS_ACCEPTED,
            l2after.memoryProposals.first { it.id == l2okId }.governanceStatus)
        assertTrue(l2after.memories.any { it.proposalId == l2okId && it.layer == HER_MEMORY_LAYER_L2 })

        // Insufficient/invalid evidence memories rejected.
        val l2bad = HerMemoryProposal(
            scopeId = scope.id, idempotencyKey = "l2-bad", layer = HER_MEMORY_LAYER_L2,
            operation = HER_MEMORY_PROPOSAL_OP_CREATE, content = "证据不足的规律",
            sourceNature = HER_MEMORY_SOURCE_SYSTEM_OBSERVATION,
            sourceMessageIds = listOf("m1"), evidenceMemoryIds = listOf("l1a"), confidence = 0.8f
        )
        coordinator.submitMemoryProposal(access, l2bad, 110L)
        val l2badId = (coordinator.snapshot() as HerStateReadResult.Success).state.memoryProposals
            .first { it.idempotencyKey == "l2-bad" }.id
        coordinator.decideMemoryProposal(access, l2badId, true, now = 111L)
        val l2badAfter = (coordinator.snapshot() as HerStateReadResult.Success).state
        assertEquals(HER_MEMORY_PROPOSAL_STATUS_REJECTED,
            l2badAfter.memoryProposals.first { it.id == l2badId }.governanceStatus)
        assertFalse(l2badAfter.memories.any { it.proposalId == l2badId })

        // Model cannot create L3 directly.
        val l3direct = HerMemoryProposal(
            scopeId = scope.id, idempotencyKey = "l3-direct", layer = HER_MEMORY_LAYER_L3,
            operation = HER_MEMORY_PROPOSAL_OP_CREATE, content = "直接核心记忆",
            sourceNature = HER_MEMORY_SOURCE_SYSTEM_OBSERVATION,
            sourceMessageIds = listOf("m1", "m2", "m3"), confidence = 0.9f
        )
        coordinator.submitMemoryProposal(access, l3direct, 120L)
        val l3directId = (coordinator.snapshot() as HerStateReadResult.Success).state.memoryProposals
            .first { it.idempotencyKey == "l3-direct" }.id
        coordinator.decideMemoryProposal(access, l3directId, true, now = 121L)
        val l3directAfter = (coordinator.snapshot() as HerStateReadResult.Success).state
        assertEquals("proposal_l3_requires_governed_tier",
            l3directAfter.memoryProposals.first { it.id == l3directId }.rejectionReason)
        assertFalse(l3directAfter.memories.any { it.proposalId == l3directId })

        // Valid L3 tier promotion from confirmed L2 with 3 validated sources.
        val l3ok = HerMemoryProposal(
            scopeId = scope.id, idempotencyKey = "l3-ok", layer = HER_MEMORY_LAYER_L3,
            operation = HER_MEMORY_PROPOSAL_OP_TIER, targetMemoryId = "l2",
            baseMemoryVersion = 2, content = "用户常喝咖啡",
            sourceNature = HER_MEMORY_SOURCE_SYSTEM_OBSERVATION,
            sourceMessageIds = listOf("m1", "m2", "m3"), evidenceMemoryIds = listOf("l2"),
            confidence = 0.8f
        )
        coordinator.submitMemoryProposal(access, l3ok, 200L)
        val l3okId = (coordinator.snapshot() as HerStateReadResult.Success).state.memoryProposals
            .first { it.idempotencyKey == "l3-ok" }.id
        assertTrue(coordinator.decideMemoryProposal(access, l3okId, true, now = 201L) is HerStateCommitResult.Committed)
        val l3after = (coordinator.snapshot() as HerStateReadResult.Success).state
        assertEquals(HER_MEMORY_PROPOSAL_STATUS_ACCEPTED,
            l3after.memoryProposals.first { it.id == l3okId }.governanceStatus)
        assertEquals(HER_MEMORY_LAYER_L3, l3after.memories.first { it.id == "l2" }.layer)

        // L3 tier with only 2 source messages rejected and target remains L2.
        val l3weak = HerMemoryProposal(
            scopeId = scope.id, idempotencyKey = "l3-weak", layer = HER_MEMORY_LAYER_L3,
            operation = HER_MEMORY_PROPOSAL_OP_TIER, targetMemoryId = "l2weak",
            baseMemoryVersion = 1, content = "用户常喝茶",
            sourceNature = HER_MEMORY_SOURCE_SYSTEM_OBSERVATION,
            sourceMessageIds = listOf("m1", "m2"), evidenceMemoryIds = listOf("l2weak"),
            confidence = 0.8f
        )
        coordinator.submitMemoryProposal(access, l3weak, 220L)
        val l3weakId = (coordinator.snapshot() as HerStateReadResult.Success).state.memoryProposals
            .first { it.idempotencyKey == "l3-weak" }.id
        coordinator.decideMemoryProposal(access, l3weakId, true, now = 221L)
        val l3weakAfter = (coordinator.snapshot() as HerStateReadResult.Success).state
        assertEquals("proposal_l3_insufficient_source_messages",
            l3weakAfter.memoryProposals.first { it.id == l3weakId }.rejectionReason)
        assertEquals(HER_MEMORY_LAYER_L2, l3weakAfter.memories.first { it.id == "l2weak" }.layer)

        // Extraction/model drafts cannot create L2 directly.
        val extractionState = base.copy(messages = listOf(message(base, "ex1", "模型抽取来源", scope.id)))
        val extractionCoordinator = PrologueHerStateCoordinator(V2Storage(extractionState))
        val extractionAccess = localAccess(extractionState)
        val extracted = extractionCoordinator.recordMemoryExtraction(
            access = extractionAccess,
            memories = listOf(HerMemory(
                content = "模型尝试直接生成观察层", layer = HER_MEMORY_LAYER_L2,
                sourceMessageIds = listOf("ex1")
            )),
            events = emptyList(), cursorAt = null, now = 500L
        )
        assertTrue(extracted is HerStateCommitResult.Committed)
        val extractedMemory = (extracted as HerStateCommitResult.Committed).state.memories.single()
        assertEquals(HER_MEMORY_LAYER_L1, extractedMemory.layer)
        assertEquals(HER_MEMORY_LIFECYCLE_CANDIDATE, extractedMemory.lifecycle)
    }

    @Test
    fun `governed erase proposal requires user and cleans derived data`() = runTest {
        val base = baseState()
        val scope = privateScope(base)
        val memory = HerMemory(id = "m1", content = "用户秘密", scopeId = scope.id,
            sourceMessageIds = listOf("m1"), lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE, memoryVersion = 1)
        val state = base.copy(
            memories = listOf(memory),
            messages = listOf(message(base, "m1", "用户秘密", scope.id)),
            memoryEvidences = listOf(HerMemoryEvidence(
                id = "ev1", sourceId = "m1", scopeId = scope.id, contentHash = "h",
                excerpt = "用户秘密", memoryIds = listOf("m1")
            )),
            memoryProposals = emptyList()
        )
        val storage = V2Storage(state)
        val coordinator = PrologueHerStateCoordinator(storage)
        val access = localAccess(state)
        val modelErase = HerMemoryProposal(
            scopeId = scope.id, idempotencyKey = "model-erase",
            operation = HER_MEMORY_PROPOSAL_OP_ERASE, targetMemoryId = "m1",
            baseMemoryVersion = 1, content = "用户秘密", createdBy = "model"
        )
        coordinator.submitMemoryProposal(access, modelErase, 100L)
        val modelId = (coordinator.snapshot() as HerStateReadResult.Success).state.memoryProposals
            .first { it.idempotencyKey == "model-erase" }.id
        coordinator.decideMemoryProposal(access, modelId, true, now = 101L)
        val afterModel = (coordinator.snapshot() as HerStateReadResult.Success).state
        assertEquals("proposal_erase_requires_user",
            afterModel.memoryProposals.first { it.id == modelId }.rejectionReason)
        assertEquals(1, afterModel.memories.size)
        assertTrue(afterModel.memoryEvidences.isNotEmpty())
        val userErase = HerMemoryProposal(
            scopeId = scope.id, idempotencyKey = "user-erase",
            operation = HER_MEMORY_PROPOSAL_OP_ERASE, targetMemoryId = "m1",
            baseMemoryVersion = 1, content = "用户秘密", createdBy = "user"
        )
        coordinator.submitMemoryProposal(access, userErase, 110L)
        val userId = (coordinator.snapshot() as HerStateReadResult.Success).state.memoryProposals
            .first { it.idempotencyKey == "user-erase" }.id
        assertTrue(coordinator.decideMemoryProposal(access, userId, true, now = 111L) is HerStateCommitResult.Committed)
        val afterUser = (coordinator.snapshot() as HerStateReadResult.Success).state
        assertTrue(afterUser.memories.none { it.id == "m1" })
        assertEquals(1, afterUser.memoryErasureTombstones.size)
        assertEquals("[已删除]", afterUser.messages.single().content)
        assertTrue(afterUser.memoryEvidences.none { it.id.contains("m1") || it.excerpt.contains("用户秘密") })
        assertTrue(afterUser.memoryProposals.none { it.id == userId })
        assertTrue(storage.eraseCalls >= 1)
    }

    // ---------------- P1-3: WorkManager background reconciliation ----------------

    @Test
    fun `background setting reconciles unique scheduling cancel and worker gate`() = runTest {
        val backend = V2SchedulerBackend()
        val controller = PrologueHerMemorySchedulerController(backend)
        assertTrue(controller.applyBackgroundEnabled(true))
        assertTrue(backend.periodicActive)
        assertEquals(1, backend.periodicUpserts)
        assertFalse(controller.applyBackgroundEnabled(true))
        assertEquals(1, backend.periodicUpserts)
        // Simulate a new process controller reconciling against persisted WorkManager.
        val restarted = PrologueHerMemorySchedulerController(backend)
        assertTrue(restarted.applyBackgroundEnabled(true))
        // The new process re-applies KEEP to the same unique work name; backend still has one.
        assertEquals(2, backend.periodicUpserts)
        assertTrue(backend.periodicActive)
        assertTrue(restarted.applyBackgroundEnabled(false))
        assertFalse(backend.periodicActive)
        assertFalse(backend.nowActive)
        assertEquals(1, backend.periodicCancels)
        assertFalse(restarted.applyBackgroundEnabled(false))
        assertEquals(1, backend.periodicCancels)

        val base = baseState()
        val scope = privateScope(base)
        val access = localAccess(base)
        val disabled = base.copy(settings = base.settings.copy(backgroundEnabled = false))
        assertTrue("disabled setting must block queued work",
            !PrologueHerMemorySleepGate.canRun(disabled, access))
        val enabled = base.copy(
            settings = base.settings.copy(backgroundEnabled = true),
            memories = listOf(HerMemory(id = "m", content = "x", scopeId = scope.id))
        )
        assertTrue(PrologueHerMemorySleepGate.canRun(enabled, localAccess(enabled)))
        assertFalse(PrologueHerMemorySleepGate.canRun(enabled, null))
        assertFalse(PrologueHerMemorySleepGate.canRun(enabled, localAccess(enabled).copy(channelId = "missing")))
        assertFalse(PrologueHerMemorySleepGate.canRun(
            enabled, localAccess(enabled).copy(scopeId = "foreign-scope")
        ))
        assertFalse(PrologueHerMemorySleepGate.canRun(
            enabled, localAccess(enabled).copy(characterInstanceId = "other-character")
        ))
    }

    // ---------------- P1-4: full erasure closure ----------------

    private data class ErasureFixture(
        val state: HerState,
        val scopeA: String,
        val scopeB: String,
        val tombstone: HerMemoryErasureTombstone,
        val erased: HerState
    )

    private fun erasureFixture(): ErasureFixture {
        val base = baseState()
        val scopeA = privateScope(base)
        val scopeB = HerScope(
            id = "scope-b", type = HER_SCOPE_TYPE_PRIVATE,
            characterInstanceId = base.characterInstanceId,
            ownerUserId = base.identity.ownerUserId
        )
        val messages = listOf(
            HerChatMessage(id = "m1", content = "SECRET-ALPHA 原始消息", scopeId = scopeA.id,
                channelId = base.identity.channels.first().id, conversationId = "conv"),
            HerChatMessage(id = "m-other", content = "OTHER-BETA 消息", scopeId = scopeA.id,
                channelId = base.identity.channels.first().id, conversationId = "conv2"),
            HerChatMessage(id = "m2", content = "OTHER-BETA 另一个消息", scopeId = scopeB.id)
        )
        val target = HerMemory(
            id = "target", content = "SECRET-ALPHA 事实", scopeId = scopeA.id,
            sourceMessageId = "m1", sourceMessageIds = listOf("m1"), proposalId = "p1",
            lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE, layer = HER_MEMORY_LAYER_L1
        )
        val sibling = HerMemory(
            id = "sibling", content = "普通事实", scopeId = scopeA.id,
            sourceMessageIds = listOf("m-other"), lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE
        )
        val other = HerMemory(
            id = "other", content = "OTHER-BETA 事实", scopeId = scopeB.id,
            sourceMessageIds = listOf("m2"), lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE
        )
        val state = base.copy(
            identity = base.identity.copy(scopes = base.identity.scopes + scopeB),
            messages = messages,
            memories = listOf(target, sibling, other),
            memoryRevisions = listOf(
                target.toMemoryRevision(HER_MEMORY_REVISION_ACTION_CREATE, 1L, "create"),
                sibling.toMemoryRevision(HER_MEMORY_REVISION_ACTION_CREATE, 1L, "create")
            ),
            memoryProposals = listOf(
                HerMemoryProposal(id = "p1", scopeId = scopeA.id, targetMemoryId = "target",
                    operation = HER_MEMORY_PROPOSAL_OP_CREATE, content = "SECRET-ALPHA 事实",
                    sourceMessageIds = listOf("m1"), evidenceMemoryIds = listOf("target"),
                    governanceStatus = HER_MEMORY_PROPOSAL_STATUS_ACCEPTED),
                HerMemoryProposal(id = "pe", scopeId = scopeA.id, targetType = HER_MEMORY_TARGET_EVENT,
                    targetMemoryId = "e1", operation = HER_MEMORY_PROPOSAL_OP_UPDATE,
                    content = "SECRET-ALPHA 事件", sourceMessageIds = listOf("m1"),
                    governanceStatus = HER_MEMORY_PROPOSAL_STATUS_ACCEPTED),
                HerMemoryProposal(id = "p-sibling", scopeId = scopeA.id, targetMemoryId = "sibling",
                    operation = HER_MEMORY_PROPOSAL_OP_CREATE, content = "普通事实",
                    sourceMessageIds = listOf("m-other"), governanceStatus = HER_MEMORY_PROPOSAL_STATUS_PENDING),
                HerMemoryProposal(id = "p-other", scopeId = scopeB.id, targetMemoryId = "other",
                    operation = HER_MEMORY_PROPOSAL_OP_CREATE, content = "OTHER-BETA 事实",
                    sourceMessageIds = listOf("m2"), governanceStatus = HER_MEMORY_PROPOSAL_STATUS_ACCEPTED)
            ),
            memoryEvidences = listOf(
                HerMemoryEvidence(id = "ev1", sourceId = "m1", scopeId = scopeA.id, role = "user",
                    contentHash = "hash1", excerpt = "SECRET-ALPHA 摘要", memoryIds = listOf("target"),
                    eventIds = listOf("e1")),
                HerMemoryEvidence(id = "ev-sibling", sourceId = "m-other", scopeId = scopeA.id, role = "user",
                    contentHash = "hash2", excerpt = "普通摘要", memoryIds = listOf("sibling")),
                HerMemoryEvidence(id = "ev-other", sourceId = "m2", scopeId = scopeB.id, role = "user",
                    contentHash = "hash3", excerpt = "OTHER-BETA 摘要", memoryIds = listOf("other"))
            ),
            events = listOf(
                HerEvent(id = "e1", summary = "SECRET-ALPHA 事件", scopeId = scopeA.id,
                    sourceMessageIds = listOf("m1"), proposalId = "pe",
                    lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE),
                HerEvent(id = "e-sibling", summary = "普通事件", scopeId = scopeA.id,
                    sourceMessageIds = listOf("m-other"), lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE),
                HerEvent(id = "e-other", summary = "OTHER-BETA 事件", scopeId = scopeB.id,
                    sourceMessageIds = listOf("m2"), lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE)
            ),
            eventRevisions = listOf(
                HerEventRevision(id = "er1", eventId = "e1", scopeId = scopeA.id,
                    action = HER_MEMORY_REVISION_ACTION_EVENT_CREATE,
                    summary = "SECRET-ALPHA 事件", sourceMessageIds = listOf("m1")),
                HerEventRevision(id = "er-other", eventId = "e-other", scopeId = scopeB.id,
                    action = HER_MEMORY_REVISION_ACTION_EVENT_CREATE,
                    summary = "OTHER-BETA 事件", sourceMessageIds = listOf("m2"))
            ),
            diaries = listOf(
                HerDiary(id = "d1", date = "2026-01-01", content = "SECRET-ALPHA 日记", scopeId = scopeA.id,
                    sourceMessageIds = listOf("m1")),
                HerDiary(id = "d-other", date = "2026-01-01", content = "OTHER-BETA 日记", scopeId = scopeB.id,
                    sourceMessageIds = listOf("m2"))
            ),
            reflections = listOf(
                HerReflection(id = "r1", content = "SECRET-ALPHA 反思", scopeId = scopeA.id,
                    sourceMemoryIds = listOf("target"), sourceEventIds = listOf("e1")),
                HerReflection(id = "r-other", content = "OTHER-BETA 反思", scopeId = scopeB.id,
                    sourceMemoryIds = listOf("other"), sourceEventIds = listOf("e-other"))
            ),
            selfVersions = listOf(
                HerSelfVersion(id = "s1", content = "SECRET-ALPHA 自述", scopeId = scopeA.id,
                    sourceMemoryIds = listOf("target"), sourceEventIds = listOf("e1"),
                    sourceMessageIds = listOf("m1"), sourceDiaryId = "d1"),
                HerSelfVersion(id = "s-other", content = "OTHER-BETA 自述", scopeId = scopeB.id,
                    sourceMemoryIds = listOf("other"), sourceDiaryId = "d-other")
            )
        )
        val erased = eraseMemoryFromState(state, scopeA.id, "target", "彻底清除", 500L)
        val tombstone = erased.memoryErasureTombstones.single()
        return ErasureFixture(state, scopeA.id, scopeB.id, tombstone, erased)
    }

    @Test
    fun `erasure removes derived state vectors graphs trace backups while preserving other scopes`() = runTest {
        val f = erasureFixture()
        val after = f.erased
        assertEquals(listOf("sibling"), after.memories.filter { it.scopeId == f.scopeA }.map { it.id })
        assertEquals(listOf("other"), after.memories.filter { it.scopeId == f.scopeB }.map { it.id })
        assertEquals(setOf("sibling", "other"), after.memories.map { it.id }.toSet())
        assertTrue(after.memoryRevisions.none { it.memoryId == "target" })
        assertTrue(after.memoryProposals.none { it.id == "p1" || it.id == "pe" })
        assertTrue(after.memoryProposals.any { it.id == "p-sibling" })
        assertTrue(after.memoryProposals.any { it.id == "p-other" })
        assertTrue(after.memoryEvidences.none { it.id == "ev1" })
        assertTrue(after.memoryEvidences.any { it.id == "ev-sibling" })
        assertTrue(after.memoryEvidences.any { it.id == "ev-other" })
        assertTrue(after.events.none { it.id == "e1" })
        assertTrue(after.events.any { it.id == "e-sibling" })
        assertTrue(after.events.any { it.id == "e-other" })
        assertTrue(after.eventRevisions.none { it.id == "er1" })
        assertTrue(after.eventRevisions.any { it.id == "er-other" })
        assertTrue(after.diaries.none { it.id == "d1" })
        assertTrue(after.diaries.any { it.id == "d-other" })
        assertTrue(after.reflections.none { it.id == "r1" })
        assertTrue(after.reflections.any { it.id == "r-other" })
        assertTrue(after.selfVersions.none { it.id == "s1" })
        assertTrue(after.selfVersions.any { it.id == "s-other" })
        assertEquals("[已删除]", after.messages.first { it.id == "m1" }.content)
        assertEquals("OTHER-BETA 消息", after.messages.first { it.id == "m-other" }.content)
        assertEquals("OTHER-BETA 另一个消息", after.messages.first { it.id == "m2" }.content)
        assertTrue(after.messages.none { it.content.contains("SECRET-ALPHA") })
        assertFalse(f.tombstone.toString().contains("SECRET-ALPHA"))
        assertTrue("target" in f.tombstone.removedMemoryIds)
        assertTrue("e1" in f.tombstone.removedEventIds)
        assertTrue("p1" in f.tombstone.removedProposalIds)
        // Other Scope records are untouched (their own content remains).
        assertTrue(after.diaries.first { it.id == "d-other" }.content.contains("OTHER-BETA"))

        val vectorCache = HerVectorCache(entries = listOf(
            HerVectorEntry(id = "target", targetType = "memory", vector = listOf(1f), scopeId = f.scopeA),
            HerVectorEntry(id = "e1", targetType = "event", vector = listOf(1f), scopeId = f.scopeA),
            HerVectorEntry(id = "sibling", targetType = "memory", vector = listOf(1f), scopeId = f.scopeA),
            HerVectorEntry(id = "other", targetType = "memory", vector = listOf(1f), scopeId = f.scopeB),
            HerVectorEntry(id = "e-other", targetType = "event", vector = listOf(1f), scopeId = f.scopeB)
        ))
        val cleanedVectors = PrologueHerMemoryErasure.cleanVectorCache(vectorCache, f.tombstone)
        assertEquals(setOf("sibling", "other", "e-other"), cleanedVectors.entries.map { it.id }.toSet())

        val bundle = HerMemoryGraphBundle(graphs = listOf(
            PrologueHerMemoryGraph.build(f.state, f.scopeA, 10L),
            PrologueHerMemoryGraph.build(f.state, f.scopeB, 10L)
        ))
        val cleanedGraphs = PrologueHerMemoryErasure.cleanGraphBundle(bundle, after, f.tombstone, 20L)
        assertEquals(f.scopeA, cleanedGraphs.graphs.first { it.scopeId == f.scopeA }.scopeId)
        assertEquals(setOf("sibling"), cleanedGraphs.graphs.first { it.scopeId == f.scopeA }.nodes.map { it.memoryId }.toSet())
        assertEquals(setOf("other"), cleanedGraphs.graphs.first { it.scopeId == f.scopeB }.nodes.map { it.memoryId }.toSet())
        assertTrue(cleanedGraphs.graphs.first { it.scopeId == f.scopeA }.edges.none {
            it.fromMemoryId == "target" || it.toMemoryId == "target"
        })

        PrologueHerMemoryTrace.clear()
        PrologueHerMemoryTrace.record(HerMemoryTraceEvent(event = "retrieval", scopeId = f.scopeA, memoryId = "target"))
        PrologueHerMemoryTrace.record(HerMemoryTraceEvent(event = "decision", scopeId = f.scopeA, proposalId = "p1"))
        PrologueHerMemoryTrace.record(HerMemoryTraceEvent(event = "retrieval", scopeId = f.scopeB, memoryId = "other"))
        PrologueHerMemoryTrace.eraseReferences(f.tombstone)
        val traces = PrologueHerMemoryTrace.snapshot(null)
        assertTrue(traces.none { it.memoryId == "target" || it.proposalId == "p1" })
        assertTrue(traces.any { it.memoryId == "other" })

        val cleanedBackup = PrologueHerMemoryErasure.cleanBackupState(f.state, f.tombstone, 30L)
        assertTrue(cleanedBackup.memories.none { it.id == "target" })
        assertTrue(cleanedBackup.events.none { it.id == "e1" })
        assertTrue(cleanedBackup.diaries.none { it.id == "d1" })
        assertTrue(cleanedBackup.reflections.none { it.id == "r1" })
        assertTrue(cleanedBackup.selfVersions.none { it.id == "s1" })
        assertTrue(cleanedBackup.memoryProposals.none { it.id == "p1" || it.id == "pe" })
        assertTrue(cleanedBackup.memoryEvidences.none { it.id == "ev1" })
        assertTrue(cleanedBackup.materialsContainNoSecret())
        assertTrue(cleanedBackup.memories.any { it.id == "other" })
        assertTrue(cleanedBackup.diaries.any { it.id == "d-other" })
        PrologueHerMemoryTrace.clear()
    }

    private fun HerState.materialsContainNoSecret(): Boolean =
        memories.none { it.content.contains("SECRET-ALPHA") } &&
            events.none { it.summary.contains("SECRET-ALPHA") } &&
            memoryProposals.none { it.content.contains("SECRET-ALPHA") } &&
            memoryEvidences.none { it.excerpt.contains("SECRET-ALPHA") } &&
            sequencesNoSecret()

    private fun HerState.sequencesNoSecret(): Boolean =
        diaries.none { it.content.contains("SECRET-ALPHA") } &&
            reflections.none { it.content.contains("SECRET-ALPHA") } &&
            selfVersions.none { it.content.contains("SECRET-ALPHA") } &&
            messages.none { it.content.contains("SECRET-ALPHA") }

    @Test
    fun `hard erasure is idempotent retries failed cleanup and differs from soft revoke`() = runTest {
        val base = baseState()
        val scope = privateScope(base)
        val memory = HerMemory(id = "m1", content = "敏感秘密", scopeId = scope.id,
            sourceMessageIds = listOf("m1"), lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE)
        val state = base.copy(
            memories = listOf(memory),
            messages = listOf(HerChatMessage(id = "m1", content = "敏感秘密", scopeId = scope.id,
                channelId = base.identity.channels.first().id)),
            memoryRevisions = listOf(memory.toMemoryRevision(HER_MEMORY_REVISION_ACTION_CREATE, 1L, "create"))
        )
        val storage = V2Storage(state, failCleanupTimes = 1)
        val coordinator = PrologueHerStateCoordinator(storage)
        val access = localAccess(state)
        val revoked = coordinator.revokeMemory(access, "m1", "撤销", now = 100L)
        assertTrue(revoked is HerStateCommitResult.Committed)
        val revokedState = (coordinator.snapshot() as HerStateReadResult.Success).state
        assertEquals(HER_MEMORY_LIFECYCLE_REVOKED, revokedState.memories.single().lifecycle)
        assertTrue(revokedState.memoryRevisions.any { it.memoryId == "m1" }) // soft revoke keeps history

        val erased = coordinator.eraseMemory(access, "m1", now = 200L)
        assertTrue(erased is HerStateCommitResult.Committed)
        val afterFirst = (coordinator.snapshot() as HerStateReadResult.Success).state
        assertTrue(afterFirst.memories.none { it.id == "m1" })
        assertEquals(1, afterFirst.memoryErasureTombstones.size)
        assertEquals(1, storage.eraseCalls)
        assertEquals("[已删除]", afterFirst.messages.single().content)
        // Cleanup failed on first attempt: reconciliation from tombstone must retry.
        assertTrue(coordinator.reconcileErasures().isSuccess)
        assertEquals(2, storage.eraseCalls)
        // Repeated hard erasure is an idempotent no-op on content; tombstone not duplicated.
        val repeated = coordinator.eraseMemory(access, "m1", now = 300L)
        assertTrue(repeated is HerStateCommitResult.Committed)
        val afterRepeat = (coordinator.snapshot() as HerStateReadResult.Success).state
        assertEquals(1, afterRepeat.memoryErasureTombstones.size)
        assertTrue(afterRepeat.memories.none { it.id == "m1" })
        assertTrue(storage.eraseCalls >= 3)
    }

    @Test
    fun `A short common memory content never clears an unrelated message`() = runTest {
        val base = baseState()
        val scope = privateScope(base)
        val channel = base.identity.channels.first { it.channelType == HER_CHANNEL_LOCAL }.id
        val state = base.copy(
            messages = listOf(
                HerChatMessage(id = "linked-msg", content = "喜欢", scopeId = scope.id,
                    channelId = channel, conversationId = channel),
                HerChatMessage(id = "unrelated-msg", content = "我喜欢周末出去玩", scopeId = scope.id,
                    channelId = channel, conversationId = channel)
            ),
            memories = listOf(
                HerMemory(id = "target", content = "喜欢", scopeId = scope.id,
                    sourceMessageId = "linked-msg", sourceMessageIds = listOf("linked-msg"),
                    lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE),
                HerMemory(id = "unrelated-memory", content = "喜欢周末", scopeId = scope.id,
                    lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE)
            )
        )
        val after = eraseMemoryFromState(state, scope.id, "target", "erasure", 100L)
        assertTrue(after.memories.none { it.id == "target" })
        assertTrue(after.memories.any { it.id == "unrelated-memory" && it.content == "喜欢周末" })
        assertEquals("[已删除]", after.messages.first { it.id == "linked-msg" }.content)
        assertEquals("我喜欢周末出去玩", after.messages.first { it.id == "unrelated-msg" }.content)
    }

    @Test
    fun `B source-less target never deletes similar records by text guessing`() = runTest {
        val base = baseState()
        val scope = privateScope(base)
        val channel = base.identity.channels.first { it.channelType == HER_CHANNEL_LOCAL }.id
        val target = HerMemory(id = "target", content = "用户喜欢咖啡", scopeId = scope.id,
            lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE)
        val similar = HerMemory(id = "similar", content = "用户喜欢咖啡和茶", scopeId = scope.id,
            lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE, proposalId = "p-decoy")
        val state = base.copy(
            messages = listOf(
                HerChatMessage(id = "decoy-msg", content = "用户喜欢咖啡和茶", scopeId = scope.id,
                    channelId = channel, conversationId = channel)
            ),
            memories = listOf(target, similar),
            memoryRevisions = listOf(
                target.toMemoryRevision(HER_MEMORY_REVISION_ACTION_CREATE, 1L, "create"),
                similar.toMemoryRevision(HER_MEMORY_REVISION_ACTION_CREATE, 1L, "create")
            ),
            memoryProposals = listOf(
                HerMemoryProposal(id = "p-decoy", scopeId = scope.id, targetMemoryId = "similar",
                    operation = HER_MEMORY_PROPOSAL_OP_UPDATE, content = "用户喜欢咖啡和茶",
                    sourceMessageIds = listOf("decoy-msg"), evidenceMemoryIds = listOf("similar"),
                    governanceStatus = HER_MEMORY_PROPOSAL_STATUS_PENDING)
            ),
            memoryEvidences = listOf(
                HerMemoryEvidence(id = "ev-decoy", sourceId = "decoy-msg", scopeId = scope.id,
                    contentHash = "h", excerpt = "用户喜欢咖啡", memoryIds = listOf("similar"))
            ),
            events = listOf(
                HerEvent(id = "e-decoy", summary = "用户喜欢咖啡", scopeId = scope.id,
                    sourceMessageIds = listOf("decoy-msg"), proposalId = "p-decoy",
                    lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE)
            ),
            eventRevisions = listOf(
                HerEventRevision(id = "er-decoy", eventId = "e-decoy", scopeId = scope.id,
                    summary = "用户喜欢咖啡", sourceMessageIds = listOf("decoy-msg"))
            ),
            diaries = listOf(
                HerDiary(id = "d-decoy", date = "2026-01-01", content = "用户喜欢咖啡",
                    scopeId = scope.id, sourceMessageIds = listOf("decoy-msg"))
            ),
            reflections = listOf(
                HerReflection(id = "r-decoy", content = "用户喜欢咖啡", scopeId = scope.id,
                    sourceMemoryIds = listOf("similar"), sourceEventIds = listOf("e-decoy"))
            ),
            selfVersions = listOf(
                HerSelfVersion(id = "s-decoy", content = "用户喜欢咖啡", note = "用户喜欢咖啡",
                    scopeId = scope.id, sourceMemoryIds = listOf("similar"),
                    sourceEventIds = listOf("e-decoy"), sourceMessageIds = listOf("decoy-msg"),
                    sourceDiaryId = "d-decoy")
            )
        )
        val after = eraseMemoryFromState(state, scope.id, "target", "erasure", 100L)
        assertTrue(after.memories.none { it.id == "target" })
        assertTrue(after.memoryRevisions.none { it.memoryId == "target" })
        assertEquals(listOf("similar"), after.memories.map { it.id })
        assertEquals(listOf("similar"), after.memoryRevisions.map { it.memoryId })
        assertEquals(listOf("p-decoy"), after.memoryProposals.map { it.id })
        assertEquals(listOf("ev-decoy"), after.memoryEvidences.map { it.id })
        assertEquals(listOf("e-decoy"), after.events.map { it.id })
        assertEquals(listOf("er-decoy"), after.eventRevisions.map { it.id })
        assertEquals(listOf("d-decoy"), after.diaries.map { it.id })
        assertEquals(listOf("r-decoy"), after.reflections.map { it.id })
        assertEquals(listOf("s-decoy"), after.selfVersions.map { it.id })
        assertEquals("用户喜欢咖啡和茶", after.messages.single().content)
        val tombstone = after.memoryErasureTombstones.single()
        assertEquals(listOf("target"), tombstone.removedMemoryIds)
        assertTrue(tombstone.removedEventIds.isEmpty())
        assertTrue(tombstone.removedProposalIds.isEmpty())
        assertTrue(tombstone.sourceMessageIds.isEmpty())
    }

    @Test
    fun `C stable id derived records are erased while same-text unrelated records remain`() = runTest {
        val base = baseState()
        val scope = privateScope(base)
        val channel = base.identity.channels.first { it.channelType == HER_CHANNEL_LOCAL }.id
        val sharedText = "完全相同的文本"
        val target = HerMemory(id = "target", content = sharedText, scopeId = scope.id,
            sourceMessageId = "m1", sourceMessageIds = listOf("m1"), proposalId = "p-rel",
            lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE)
        val sibling = HerMemory(id = "sibling", content = sharedText, scopeId = scope.id,
            lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE, proposalId = "p-decoy")
        val state = base.copy(
            messages = listOf(
                HerChatMessage(id = "m1", content = sharedText, scopeId = scope.id,
                    channelId = channel, conversationId = channel),
                HerChatMessage(id = "m-decoy", content = sharedText, scopeId = scope.id,
                    channelId = channel, conversationId = channel)
            ),
            memories = listOf(target, sibling),
            memoryRevisions = listOf(
                target.toMemoryRevision(HER_MEMORY_REVISION_ACTION_CREATE, 1L, "create"),
                sibling.toMemoryRevision(HER_MEMORY_REVISION_ACTION_CREATE, 1L, "create")
            ),
            memoryProposals = listOf(
                HerMemoryProposal(id = "p-rel", scopeId = scope.id, targetMemoryId = "target",
                    operation = HER_MEMORY_PROPOSAL_OP_CREATE, content = sharedText,
                    sourceMessageIds = listOf("m1"), evidenceMemoryIds = listOf("target"),
                    governanceStatus = HER_MEMORY_PROPOSAL_STATUS_ACCEPTED),
                HerMemoryProposal(id = "p-decoy", scopeId = scope.id, targetMemoryId = "sibling",
                    operation = HER_MEMORY_PROPOSAL_OP_UPDATE, content = sharedText,
                    sourceMessageIds = listOf("m-decoy"), evidenceMemoryIds = listOf("sibling"),
                    governanceStatus = HER_MEMORY_PROPOSAL_STATUS_PENDING)
            ),
            memoryEvidences = listOf(
                HerMemoryEvidence(id = "ev-rel", sourceId = "m1", scopeId = scope.id,
                    contentHash = "h1", excerpt = sharedText, memoryIds = listOf("target"),
                    eventIds = listOf("e-rel")),
                HerMemoryEvidence(id = "ev-decoy", sourceId = "m-decoy", scopeId = scope.id,
                    contentHash = "h2", excerpt = sharedText, memoryIds = listOf("sibling"))
            ),
            events = listOf(
                HerEvent(id = "e-rel", summary = sharedText, scopeId = scope.id,
                    sourceMessageIds = listOf("m1"), proposalId = "p-rel",
                    lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE),
                HerEvent(id = "e-decoy", summary = sharedText, scopeId = scope.id,
                    sourceMessageIds = listOf("m-decoy"), proposalId = "p-decoy",
                    lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE)
            ),
            eventRevisions = listOf(
                HerEventRevision(id = "er-rel", eventId = "e-rel", scopeId = scope.id,
                    summary = sharedText, sourceMessageIds = listOf("m1")),
                HerEventRevision(id = "er-decoy", eventId = "e-decoy", scopeId = scope.id,
                    summary = sharedText, sourceMessageIds = listOf("m-decoy"))
            ),
            diaries = listOf(
                HerDiary(id = "d-rel", date = "2026-01-01", content = sharedText,
                    scopeId = scope.id, sourceMessageIds = listOf("m1")),
                HerDiary(id = "d-decoy", date = "2026-01-01", content = sharedText,
                    scopeId = scope.id, sourceMessageIds = listOf("m-decoy"))
            ),
            reflections = listOf(
                HerReflection(id = "r-rel", content = sharedText, scopeId = scope.id,
                    sourceMemoryIds = listOf("target"), sourceEventIds = listOf("e-rel")),
                HerReflection(id = "r-decoy", content = sharedText, scopeId = scope.id,
                    sourceMemoryIds = listOf("sibling"), sourceEventIds = listOf("e-decoy"))
            ),
            selfVersions = listOf(
                HerSelfVersion(id = "s-rel", content = sharedText, note = sharedText,
                    scopeId = scope.id, sourceMemoryIds = listOf("target"),
                    sourceEventIds = listOf("e-rel"), sourceMessageIds = listOf("m1"),
                    sourceDiaryId = "d-rel"),
                HerSelfVersion(id = "s-decoy", content = sharedText, note = sharedText,
                    scopeId = scope.id, sourceMemoryIds = listOf("sibling"),
                    sourceEventIds = listOf("e-decoy"), sourceMessageIds = listOf("m-decoy"),
                    sourceDiaryId = "d-decoy")
            )
        )
        val after = eraseMemoryFromState(state, scope.id, "target", "erasure", 100L)
        assertTrue(after.memories.none { it.id == "target" })
        assertTrue(after.memoryRevisions.none { it.memoryId == "target" })
        assertTrue(after.memoryProposals.none { it.id == "p-rel" })
        assertTrue(after.memoryEvidences.none { it.id == "ev-rel" })
        assertTrue(after.events.none { it.id == "e-rel" })
        assertTrue(after.eventRevisions.none { it.id == "er-rel" })
        assertTrue(after.diaries.none { it.id == "d-rel" })
        assertTrue(after.reflections.none { it.id == "r-rel" })
        assertTrue(after.selfVersions.none { it.id == "s-rel" })
        assertEquals("[已删除]", after.messages.first { it.id == "m1" }.content)

        assertTrue(after.memories.any { it.id == "sibling" })
        assertTrue(after.memoryRevisions.any { it.memoryId == "sibling" })
        assertTrue(after.memoryProposals.any { it.id == "p-decoy" })
        assertTrue(after.memoryEvidences.any { it.id == "ev-decoy" })
        assertTrue(after.events.any { it.id == "e-decoy" })
        assertTrue(after.eventRevisions.any { it.id == "er-decoy" })
        assertTrue(after.diaries.any { it.id == "d-decoy" })
        assertTrue(after.reflections.any { it.id == "r-decoy" })
        assertTrue(after.selfVersions.any { it.id == "s-decoy" })
        assertEquals(sharedText, after.messages.first { it.id == "m-decoy" }.content)
        val tombstone = after.memoryErasureTombstones.single()
        assertEquals(setOf("target", "e-rel"), tombstone.removedEventIds.toSet() + tombstone.removedMemoryIds.toSet())
        assertTrue("p-rel" in tombstone.removedProposalIds)
        assertTrue("d-rel" in tombstone.removedDiaryIds)
        assertTrue("r-rel" in tombstone.removedReflectionIds)
        assertTrue("s-rel" in tombstone.removedSelfVersionIds)
    }

    @Test
    fun `D erasure keeps every record in another scope even with identical text`() = runTest {
        val base = baseState()
        val scopeA = privateScope(base)
        val scopeB = HerScope(
            id = "scope-b", type = HER_SCOPE_TYPE_PRIVATE,
            characterInstanceId = base.characterInstanceId,
            ownerUserId = base.identity.ownerUserId
        )
        val sharedText = "跨空间相同文本"
        fun records(scope: String, prefix: String, memoryId: String, msgId: String): HerState {
            val memory = HerMemory(id = memoryId, content = sharedText, scopeId = scope,
                sourceMessageIds = listOf(msgId), proposalId = "p-$prefix",
                lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE)
            return base.copy(
                messages = listOf(HerChatMessage(id = msgId, content = sharedText, scopeId = scope)),
                memories = listOf(memory),
                memoryRevisions = listOf(memory.toMemoryRevision(HER_MEMORY_REVISION_ACTION_CREATE, 1L, "create")),
                memoryProposals = listOf(HerMemoryProposal(id = "p-$prefix", scopeId = scope,
                    targetMemoryId = memoryId, operation = HER_MEMORY_PROPOSAL_OP_CREATE,
                    content = sharedText, sourceMessageIds = listOf(msgId),
                    evidenceMemoryIds = listOf(memoryId), governanceStatus = HER_MEMORY_PROPOSAL_STATUS_ACCEPTED)),
                memoryEvidences = listOf(HerMemoryEvidence(id = "ev-$prefix", sourceId = msgId,
                    scopeId = scope, contentHash = "h", excerpt = sharedText, memoryIds = listOf(memoryId),
                    eventIds = listOf("e-$prefix"))),
                events = listOf(HerEvent(id = "e-$prefix", summary = sharedText, scopeId = scope,
                    sourceMessageIds = listOf(msgId), proposalId = "p-$prefix",
                    lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE)),
                eventRevisions = listOf(HerEventRevision(id = "er-$prefix", eventId = "e-$prefix",
                    scopeId = scope, summary = sharedText, sourceMessageIds = listOf(msgId))),
                diaries = listOf(HerDiary(id = "d-$prefix", date = "2026-01-01", content = sharedText,
                    scopeId = scope, sourceMessageIds = listOf(msgId))),
                reflections = listOf(HerReflection(id = "r-$prefix", content = sharedText,
                    scopeId = scope, sourceMemoryIds = listOf(memoryId), sourceEventIds = listOf("e-$prefix"))),
                selfVersions = listOf(HerSelfVersion(id = "s-$prefix", content = sharedText,
                    note = sharedText, scopeId = scope, sourceMemoryIds = listOf(memoryId),
                    sourceEventIds = listOf("e-$prefix"), sourceMessageIds = listOf(msgId),
                    sourceDiaryId = "d-$prefix"))
            )
        }
        val a = records(scopeA.id, "a", "mem-a", "msg-a")
        val b = records(scopeB.id, "b", "mem-b", "msg-b")
        val combined = b.copy(
            identity = base.identity.copy(scopes = base.identity.scopes + scopeB),
            messages = a.messages + b.messages,
            memories = a.memories + b.memories,
            memoryRevisions = a.memoryRevisions + b.memoryRevisions,
            memoryProposals = a.memoryProposals + b.memoryProposals,
            memoryEvidences = a.memoryEvidences + b.memoryEvidences,
            events = a.events + b.events,
            eventRevisions = a.eventRevisions + b.eventRevisions,
            diaries = a.diaries + b.diaries,
            reflections = a.reflections + b.reflections,
            selfVersions = a.selfVersions + b.selfVersions
        )
        val after = eraseMemoryFromState(combined, scopeA.id, "mem-a", "erasure", 100L)
        assertEquals(b.messages, after.messages.filter { it.scopeId == scopeB.id })
        assertEquals(b.memories, after.memories.filter { it.scopeId == scopeB.id })
        assertEquals(b.memoryRevisions, after.memoryRevisions.filter { it.scopeId == scopeB.id })
        assertEquals(b.memoryProposals, after.memoryProposals.filter { it.scopeId == scopeB.id })
        assertEquals(b.memoryEvidences, after.memoryEvidences.filter { it.scopeId == scopeB.id })
        assertEquals(b.events, after.events.filter { it.scopeId == scopeB.id })
        assertEquals(b.eventRevisions, after.eventRevisions.filter { it.scopeId == scopeB.id })
        assertEquals(b.diaries, after.diaries.filter { it.scopeId == scopeB.id })
        assertEquals(b.reflections, after.reflections.filter { it.scopeId == scopeB.id })
        assertEquals(b.selfVersions, after.selfVersions.filter { it.scopeId == scopeB.id })
        assertTrue(after.memories.none { it.id == "mem-a" })
        assertEquals("[已删除]", after.messages.first { it.id == "msg-a" }.content)
        assertEquals(sharedText, after.messages.first { it.id == "msg-b" }.content)
        assertTrue(after.memoryErasureTombstones.none { it.scopeId == scopeB.id })
    }

    @Test
    fun `E failed cleanup retries idempotently without deleting unrelated lookalikes`() = runTest {
        val base = baseState()
        val scope = privateScope(base)
        val target = HerMemory(id = "target", content = "喜欢", scopeId = scope.id,
            sourceMessageIds = listOf("m1"), lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE)
        val decoy = HerMemory(id = "decoy", content = "喜欢周末", scopeId = scope.id,
            lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE, proposalId = "p-other")
        val state = base.copy(
            messages = listOf(
                HerChatMessage(id = "m1", content = "喜欢", scopeId = scope.id,
                    channelId = base.identity.channels.first().id),
                HerChatMessage(id = "m-decoy", content = "我喜欢周末出去玩", scopeId = scope.id,
                    channelId = base.identity.channels.first().id)
            ),
            memories = listOf(target, decoy),
            memoryRevisions = listOf(
                target.toMemoryRevision(HER_MEMORY_REVISION_ACTION_CREATE, 1L, "create"),
                decoy.toMemoryRevision(HER_MEMORY_REVISION_ACTION_CREATE, 1L, "create")
            ),
            memoryProposals = listOf(
                HerMemoryProposal(id = "p-other", scopeId = scope.id, targetMemoryId = "decoy",
                    operation = HER_MEMORY_PROPOSAL_OP_UPDATE, content = "喜欢周末",
                    sourceMessageIds = listOf("m-decoy"), governanceStatus = HER_MEMORY_PROPOSAL_STATUS_PENDING)
            ),
            events = listOf(
                HerEvent(id = "e-decoy", summary = "喜欢周末", scopeId = scope.id,
                    sourceMessageIds = listOf("m-decoy"), proposalId = "p-other",
                    lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE)
            )
        )
        val storage = V2Storage(state, failCleanupTimes = 1)
        val coordinator = PrologueHerStateCoordinator(storage)
        val access = localAccess(state)
        assertTrue(coordinator.eraseMemory(access, "target", now = 100L) is HerStateCommitResult.Committed)
        val after = (coordinator.snapshot() as HerStateReadResult.Success).state
        assertTrue(after.memories.none { it.id == "target" })
        assertTrue(after.memories.any { it.id == "decoy" && it.content == "喜欢周末" })
        assertTrue(after.memoryRevisions.any { it.memoryId == "decoy" })
        assertTrue(after.memoryProposals.any { it.id == "p-other" })
        assertTrue(after.events.any { it.id == "e-decoy" })
        assertEquals("我喜欢周末出去玩", after.messages.first { it.id == "m-decoy" }.content)
        assertEquals("[已删除]", after.messages.first { it.id == "m1" }.content)
        assertEquals(1, after.memoryErasureTombstones.size)
        assertEquals(1, storage.eraseCalls)
        // Cleanup failed once; tombstone-driven retry completes, then repeat erasure is a no-op.
        assertTrue(coordinator.reconcileErasures().isSuccess)
        assertEquals(2, storage.eraseCalls)
        assertTrue(coordinator.eraseMemory(access, "target", now = 200L) is HerStateCommitResult.Committed)
        val afterRepeat = (coordinator.snapshot() as HerStateReadResult.Success).state
        assertEquals(1, afterRepeat.memoryErasureTombstones.size)
        assertTrue(afterRepeat.memories.any { it.id == "decoy" && it.content == "喜欢周末" })
        assertTrue(afterRepeat.memoryProposals.any { it.id == "p-other" })
        assertTrue(afterRepeat.events.any { it.id == "e-decoy" })
        assertEquals("我喜欢周末出去玩", afterRepeat.messages.first { it.id == "m-decoy" }.content)
        assertTrue(storage.eraseCalls >= 3)
    }

    // ---------------- P1-5: full export/import governance evidence ----------------

    @Test
    fun `v6 export import roundtrips proposals evidence revisions and validates forged references`() = runTest {
        val base = baseState()
        val private = privateScope(base)
        val group = HerScope(
            id = "source-group", type = HER_SCOPE_TYPE_GROUP,
            characterInstanceId = base.characterInstanceId
        )
        val m1Hash = memoryContentHash("m1 text", private.id, "user")
        val g1Hash = memoryContentHash("g1 text", group.id, "user")
        val sourceState = base.copy(
            identity = base.identity.copy(scopes = base.identity.scopes + group),
            messages = listOf(
                HerChatMessage(id = "m1", content = "m1 text", role = "user", scopeId = private.id,
                    channelId = "source-ch", conversationId = "source-conv"),
                HerChatMessage(id = "g1", content = "g1 text", role = "user", scopeId = group.id)
            ),
            memories = listOf(
                HerMemory(id = "mem1", content = "用户喜欢咖啡", scopeId = private.id,
                    layer = HER_MEMORY_LAYER_L2, lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE,
                    sourceMessageId = "m1", sourceMessageIds = listOf("m1"),
                    sources = listOf(HerSourceMessageRef("m1", "source-ch", "source-conv")),
                    proposalId = "prop-create", userConfirmed = true, sourceNature = HER_MEMORY_SOURCE_SYSTEM_OBSERVATION,
                    memoryVersion = 2),
                HerMemory(id = "mem2", content = "旧偏好", scopeId = private.id,
                    sourceMessageId = "trimmed-source", sourceMessageIds = listOf("trimmed-source"),
                    sources = listOf(HerSourceMessageRef("trimmed-source", "old-ch", "old-conv")),
                    proposalId = "prop-pending", lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE),
                HerMemory(id = "memG", content = "群记忆", scopeId = group.id,
                    sourceMessageIds = listOf("g1"), proposalId = "prop-group",
                    lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE)
            ),
            memoryProposals = listOf(
                HerMemoryProposal(id = "prop-create", scopeId = private.id,
                    targetMemoryId = "mem1", operation = HER_MEMORY_PROPOSAL_OP_CREATE,
                    layer = HER_MEMORY_LAYER_L2, content = "用户喜欢咖啡",
                    sourceNature = HER_MEMORY_SOURCE_SYSTEM_OBSERVATION, sourceMessageIds = listOf("m1"),
                    evidenceMemoryIds = listOf("mem1"), governanceStatus = HER_MEMORY_PROPOSAL_STATUS_ACCEPTED,
                    createdBy = "consolidator", expiresAt = 5000L),
                HerMemoryProposal(id = "prop-pending", scopeId = private.id,
                    targetMemoryId = "mem2", operation = HER_MEMORY_PROPOSAL_OP_UPDATE,
                    baseMemoryVersion = 1, content = "旧偏好",
                    sourceMessageIds = listOf("trimmed-source"),
                    governanceStatus = HER_MEMORY_PROPOSAL_STATUS_PENDING, expiresAt = 9000L),
                HerMemoryProposal(id = "prop-event", scopeId = private.id,
                    targetType = HER_MEMORY_TARGET_EVENT, operation = HER_MEMORY_PROPOSAL_OP_CREATE,
                    content = "咖啡事件", sourceMessageIds = listOf("m1"),
                    governanceStatus = HER_MEMORY_PROPOSAL_STATUS_ACCEPTED),
                HerMemoryProposal(id = "prop-group", scopeId = group.id,
                    targetMemoryId = "memG", operation = HER_MEMORY_PROPOSAL_OP_CREATE,
                    content = "群记忆", sourceMessageIds = listOf("g1"),
                    governanceStatus = HER_MEMORY_PROPOSAL_STATUS_PENDING)
            ),
            memoryEvidences = listOf(
                HerMemoryEvidence(id = "evd1", sourceId = "m1", scopeId = private.id,
                    channelId = "source-ch", conversationId = "source-conv", role = "user",
                    contentHash = m1Hash, excerpt = "m1 text", memoryIds = listOf("mem1"),
                    eventIds = listOf("evt1")),
                HerMemoryEvidence(id = "evd-trim", sourceId = "trimmed-source", scopeId = private.id,
                    role = "user", contentHash = "legacy-hash", excerpt = "旧摘要",
                    memoryIds = listOf("mem2")),
                HerMemoryEvidence(id = "evd-group", sourceId = "g1", scopeId = group.id,
                    role = "user", contentHash = g1Hash, excerpt = "g1 text", memoryIds = listOf("memG"))
            ),
            events = listOf(
                HerEvent(id = "evt1", summary = "咖啡事件", scopeId = private.id,
                    sourceMessageIds = listOf("m1"), proposalId = "prop-event",
                    sources = listOf(HerSourceMessageRef("m1", "source-ch", "source-conv")),
                    lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE, updatedByRevision = 2),
                HerEvent(id = "evtG", summary = "群事件", scopeId = group.id,
                    sourceMessageIds = listOf("g1"), lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE)
            ),
            eventRevisions = listOf(
                HerEventRevision(id = "er1", eventId = "evt1", scopeId = private.id,
                    action = HER_MEMORY_REVISION_ACTION_EVENT_UPDATE, summary = "咖啡事件",
                    sourceMessageIds = listOf("m1"),
                    sources = listOf(HerSourceMessageRef("m1", "source-ch", "source-conv"))),
                HerEventRevision(id = "erG", eventId = "evtG", scopeId = group.id,
                    action = HER_MEMORY_REVISION_ACTION_EVENT_CREATE, summary = "群事件",
                    sourceMessageIds = listOf("g1"))
            )
        )
        val file = PrologueHerExportMapper.toExport(sourceState)
        assertEquals(HER_EXPORT_VERSION, file.exportVersion)
        assertNotNull(file.data.memoryProposals)
        assertNotNull(file.data.memoryEvidences)
        assertNotNull(file.data.eventRevisions)

        val target = baseState().let { t ->
            t.copy(messages = listOf(HerChatMessage(
                id = "m1", content = "目标已有消息", scopeId = privateScope(t).id,
                channelId = t.identity.channels.first().id
            )))
        }
        val imported = PrologueHerExportMapper.fromExport(file, target)
        assertEquals(target.characterInstanceId, imported.characterInstanceId)
        assertEquals(target.identity.bindings, imported.identity.bindings)
        val importedM1 = imported.messages.first { it.content == "m1 text" }
        assertTrue(importedM1.id != "m1") // collision remapped to a new target ID
        val importedG1 = imported.messages.first { it.content == "g1 text" }
        val mappedPrivate = privateScope(target).id
        assertEquals(mappedPrivate, importedM1.scopeId)
        assertTrue(importedG1.scopeId != mappedPrivate)
        val impMem1 = imported.memories.first { it.id == "mem1" }
        assertEquals(listOf(importedM1.id), impMem1.sourceMessageIds)
        assertEquals(importedM1.id, impMem1.sourceMessageId)
        assertEquals(importedM1.id, impMem1.sources.single().messageId)
        assertEquals("prop-create", impMem1.proposalId)
        assertEquals(HER_MEMORY_LAYER_L2, impMem1.layer)
        assertTrue(impMem1.userConfirmed)
        val impMem2 = imported.memories.first { it.id == "mem2" }
        assertEquals(listOf("trimmed-source"), impMem2.sourceMessageIds)
        assertEquals("old-ch", impMem2.sources.single().channelId)
        val impMemG = imported.memories.first { it.id == "memG" }
        assertEquals(importedG1.scopeId, impMemG.scopeId)
        assertEquals(listOf(importedG1.id), impMemG.sourceMessageIds)

        assertEquals(4, imported.memoryProposals.size)
        val importedAccepted = imported.memoryProposals.first { it.id == "prop-create" }
        assertEquals(HER_MEMORY_PROPOSAL_STATUS_ACCEPTED, importedAccepted.governanceStatus)
        assertEquals(HER_MEMORY_LAYER_L2, importedAccepted.layer)
        assertEquals(listOf("mem1"), importedAccepted.evidenceMemoryIds)
        assertEquals(listOf(importedM1.id), importedAccepted.sourceMessageIds)
        assertEquals(5000L, importedAccepted.expiresAt)
        assertEquals(HER_MEMORY_PROPOSAL_STATUS_PENDING,
            imported.memoryProposals.first { it.id == "prop-pending" }.governanceStatus)
        assertEquals(9000L, imported.memoryProposals.first { it.id == "prop-pending" }.expiresAt)
        assertEquals(listOf("mem1"), imported.memoryProposals.first { it.id == "prop-create" }.evidenceMemoryIds)
        assertTrue(imported.memoryEvidences.any {
            it.id == "evd1" && it.sourceId == importedM1.id && it.contentHash == m1Hash &&
                it.memoryIds == listOf("mem1") && it.eventIds == listOf("evt1") &&
                it.excerpt == "m1 text"
        })
        assertTrue(imported.memoryEvidences.any {
            it.id == "evd-trim" && it.sourceId == "trimmed-source" &&
                it.contentHash == "legacy-hash" && it.excerpt == "旧摘要"
        })
        assertTrue(imported.memoryEvidences.any {
            it.id == "evd-group" && it.sourceId == importedG1.id && it.contentHash == g1Hash &&
                it.scopeId == importedG1.scopeId
        })
        assertEquals(2, imported.eventRevisions.size)
        assertTrue(imported.eventRevisions.any {
            it.id == "er1" && it.eventId == "evt1" &&
                it.sourceMessageIds == listOf(importedM1.id) &&
                it.sources.single().messageId == importedM1.id &&
                it.action == HER_MEMORY_REVISION_ACTION_EVENT_UPDATE
        })
        val importedEvent = imported.events.first { it.id == "evt1" }
        assertEquals("prop-event", importedEvent.proposalId)
        assertEquals(listOf(importedM1.id), importedEvent.sourceMessageIds)
        assertEquals(2, importedEvent.updatedByRevision)
        assertEquals(listOf(importedM1.id), imported.eventRevisions.first { it.eventId == "evt1" }.sourceMessageIds)

        // Forged evidence hash, cross-Scope evidence, and missing/cross target refs are dropped.
        val baseData = file.data
        val forgedEvidence = baseData.memoryEvidences.orEmpty().first { it.id == "evd1" }.copy(
            id = "evd-forged", contentHash = "wrong-hash"
        )
        val crossEvidence = baseData.memoryEvidences.orEmpty().first { it.id == "evd1" }.copy(
            id = "evd-cross", sourceId = "g1"
        )
        val missingEvidence = baseData.memoryEvidences.orEmpty().first { it.id == "evd1" }.copy(
            id = "evd-missing-memory", memoryIds = listOf("ghost")
        )
        val badProposal = baseData.memoryProposals.orEmpty().first { it.id == "prop-create" }.copy(
            id = "prop-cross", scopeId = private.id, targetMemoryId = "memG"
        )
        val ghostSourceProposal = baseData.memoryProposals.orEmpty().first { it.id == "prop-create" }.copy(
            id = "prop-ghost-source", sourceMessageIds = listOf("ghost-message"), sourceMessageId = null
        )
        val badData = baseData.copy(
            memoryEvidences = listOf(forgedEvidence, crossEvidence, missingEvidence) +
                baseData.memoryEvidences.orEmpty().filter { it.id == "evd-trim" },
            memoryProposals = listOf(badProposal, ghostSourceProposal) +
                baseData.memoryProposals.orEmpty().filter { it.id == "prop-pending" }
        )
        val badImported = PrologueHerExportMapper.fromExport(file.copy(data = badData), baseState())
        assertTrue(badImported.memoryEvidences.none { it.id in setOf("evd-forged", "evd-cross", "evd-missing-memory") })
        assertTrue(badImported.memoryEvidences.any { it.id == "evd-trim" })
        assertTrue(badImported.memoryProposals.none { it.id in setOf("prop-cross", "prop-ghost-source") })
        assertTrue(badImported.memoryProposals.any { it.id == "prop-pending" })

        // v5 legacy files remain importable and produce core mapped data without new tables.
        val legacy = PrologueHerExportMapper.fromExport(file.copy(
            exportVersion = 5,
            data = baseData.copy(memoryProposals = null, memoryEvidences = null, eventRevisions = null)
        ), target)
        assertEquals(3, legacy.memories.size)
        assertEquals(2, legacy.messages.size) // mapped m1/g1 only; target seed messages are replaced
        assertTrue(legacy.memoryProposals.isEmpty())
        assertTrue(legacy.memoryEvidences.isEmpty())
        assertTrue(legacy.eventRevisions.isEmpty())

        // No external bindings/credentials fields are exported.
        val json = com.google.gson.Gson().toJson(file)
        assertFalse(json.contains("ownerUserId"))
        assertFalse(json.contains("externalAccountId"))
        assertFalse(json.contains("qqGatewaySession"))
        assertFalse(json.contains("sampleEvidence"))
    }
}
