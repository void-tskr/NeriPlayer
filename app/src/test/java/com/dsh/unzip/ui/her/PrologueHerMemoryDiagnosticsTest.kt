package com.dsh.unzip.ui.her

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class DiagStateStorage(var state: HerState) : HerStateStorage {
    var eraseDerivedCalls = 0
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
        eraseDerivedCalls++
        return Result.success(Unit)
    }
}

private class DiagTaskStorage(var state: HerMemoryWorkState = HerMemoryWorkState()) : HerMemoryTaskStorage {
    override suspend fun load(): Result<HerMemoryWorkState> = Result.success(state)
    override suspend fun save(state: HerMemoryWorkState): Result<Unit> {
        this.state = state
        return Result.success(Unit)
    }
}

private class DiagGraphStorage(
    var bundle: HerMemoryGraphBundle = HerMemoryGraphBundle(),
    var failSave: Boolean = false
) : HerMemoryGraphStorage {
    var saveCalls = 0
    override suspend fun load(): Result<HerMemoryGraphBundle> = Result.success(bundle)
    override suspend fun save(bundle: HerMemoryGraphBundle): Result<Unit> {
        saveCalls++
        if (failSave) return Result.failure(IllegalStateException("graph disk write failed"))
        this.bundle = bundle
        return Result.success(Unit)
    }
}

class PrologueHerMemoryDiagnosticsTest {
    private fun baseState(): HerState = PrologueHerIdentityBootstrap.ensureLocalIdentity(HerState())

    private fun localAccess(state: HerState): HerAccessContext = (
        resolveScopeInState(state, state.characterInstanceId, HER_CHANNEL_LOCAL, HER_LOCAL_EXTERNAL_ID)
            as HerScopeResolution.Granted
        ).access

    private fun privateScope(state: HerState) = state.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }

    private fun traceFromRealAudit(
        state: HerState,
        access: HerAccessContext,
        audit: HerRecallAudit,
        recall: HerRecall,
        decisionRecall: Boolean,
        promptBudget: HerPromptBudgetReport?,
        promptMessages: List<HerPromptMessage> = emptyList(),
        generatedRequest: Boolean = promptBudget != null,
        status: String = "completed",
        phases: List<HerDebugPhase>,
        generationError: String = "",
        reply: String = "好的，我记得你喜欢咖啡。",
        traceId: String = "trace-diag-test"
    ): HerDebugTrace = HerDebugTrace(
        traceId = traceId,
        startedAt = 1_000L,
        finishedAt = 2_000L,
        channel = "local",
        mode = HER_DEBUG_MODE_NORMAL,
        status = status,
        failureStage = if (status == "failed") "generation" else null,
        error = generationError.ifBlank { null },
        chatModel = "chat-model-x",
        decisionModel = "decision-model-y",
        embeddingModel = "embedding-model-z",
        recall = HerDebugRecall(memories = recall.memories, events = recall.events),
        decision = HerDebugDecision(recall = decisionRecall),
        phases = phases,
        promptBudget = promptBudget,
        generationRequest = if (generatedRequest && promptBudget != null) {
            HerDebugGenerationRequest(
                persona = state.persona.toDebugPersona(),
                dynamicState = state.dynamicState,
                memories = recall.memories,
                events = recall.events,
                messages = promptMessages.map { HerDebugMessage(role = it.role, content = it.content) },
                decision = HerDebugDecision(recall = decisionRecall)
            )
        } else null,
        reply = reply,
        usedMemoryIds = if (decisionRecall && status == "completed") recall.memories.map { it.id } else emptyList(),
        usedEventIds = if (decisionRecall && status == "completed") recall.events.map { it.id } else emptyList(),
        scopeId = access.scopeId.orEmpty(),
        characterInstanceId = access.characterInstanceId,
        accessChannelType = HER_CHANNEL_LOCAL,
        accessBindingStatus = access.bindingStatus,
        accessGranted = true,
        recallAudit = audit
    )

    private fun successPhases(generationError: String = ""): List<HerDebugPhase> = listOf(
        HerDebugPhase(name = "embedding", startedAt = 1_000L, durationMs = 5L, success = true, detail = "未请求"),
        HerDebugPhase(name = "retrieval", startedAt = 1_005L, durationMs = 10L, success = true),
        HerDebugPhase(name = "decision_llm", startedAt = 1_015L, durationMs = 20L, success = true, detail = "JSON 有效"),
        HerDebugPhase(
            name = "generation_llm", startedAt = 1_035L, durationMs = if (generationError.isBlank()) 30L else 30_000L,
            success = generationError.isBlank(), error = generationError.ifBlank { null }, firstTokenMs = 12L
        )
    )

    @Test
    fun `diagnostics normal chain shows real access retrieval filtering recall injection and model calls`() = runTest {
        PrologueHerRecallRuntime.clear()
        PrologueHerMemoryReflex.clear()
        val base = baseState()
        val scope = privateScope(base)
        val otherScope = HerScope(
            id = "other-private", type = HER_SCOPE_TYPE_PRIVATE,
            characterInstanceId = base.characterInstanceId, ownerUserId = base.identity.ownerUserId
        )
        val state = base.copy(
            identity = base.identity.copy(scopes = base.identity.scopes + otherScope),
            memories = listOf(
                HerMemory(
                    id = "coffee-l2", content = "用户喜欢喝咖啡", layer = HER_MEMORY_LAYER_L2,
                    scopeId = scope.id, lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE,
                    importance = 4, confidence = 0.9f, userConfirmed = true
                ),
                HerMemory(
                    id = "beijing-l1", content = "用户住在北京", layer = HER_MEMORY_LAYER_L1,
                    scopeId = scope.id, lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE
                ),
                HerMemory(
                    id = "revoked-l1", content = "用户喜欢喝咖啡（已撤销）", layer = HER_MEMORY_LAYER_L1,
                    scopeId = scope.id, lifecycle = HER_MEMORY_LIFECYCLE_REVOKED, revokedAt = 1L
                ),
                HerMemory(
                    id = "other-coffee", content = "用户喜欢喝咖啡", layer = HER_MEMORY_LAYER_L2,
                    scopeId = otherScope.id, lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE
                )
            ),
            events = listOf(
                HerEvent(
                    id = "coffee-event", summary = "用户昨天喝了手冲咖啡",
                    scopeId = scope.id, lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE, importance = 3
                ),
                HerEvent(id = "blank-event", summary = "", scopeId = scope.id, lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE)
            )
        )
        val access = localAccess(state)
        val result = PrologueHerRetrieval.recallWithAudit(state, access, "咖啡", null, now = 10_000L)
        assertEquals(listOf("coffee-l2"), result.recall.memories.map { it.id })
        assertEquals(listOf("coffee-event"), result.recall.events.map { it.id })
        assertEquals(1, result.audit.scopeMismatchCountForTest())
        assertTrue(result.audit.filterCounts.containsKey(HER_RECALL_FILTER_SCOPE_MISMATCH))
        assertTrue(result.audit.filterCounts.containsKey(HER_RECALL_FILTER_NOT_RETRIEVABLE))
        assertTrue(result.audit.filterCounts.containsKey(HER_RECALL_FILTER_BLANK))
        assertTrue(result.audit.filterCounts.containsKey(HER_RECALL_FILTER_BELOW_RELEVANCE))
        assertTrue(result.audit.keywordUsed)
        assertEquals(2, result.audit.memoryHits.size + result.audit.eventHits.size)

        val decision = HerDecision(recall = true, recallExplicit = true)
        val built = PrologueHerAi.buildFormalMessagesBudgeted(
            state = state,
            query = "咖啡",
            userImages = emptyList(),
            history = emptyList(),
            dynamic = state.dynamicState,
            recall = result.recall,
            samples = emptyList(),
            decision = decision,
            access = access
        )
        assertTrue(built.budget.memoryCount >= 1)
        val trace = traceFromRealAudit(
            state = state, access = access, audit = result.audit, recall = result.recall,
            decisionRecall = true, promptBudget = built.budget, promptMessages = built.messages,
            phases = successPhases()
        )
        val ui = buildHerMemoryRunTraceUi(trace, state, access, now = 20_000L)
        assertNotNull(ui)
        ui!!
        assertEquals("完成", ui.statusLabel)
        assertEquals("通过（读取/写入 Scope 授权有效）", ui.access.accessLabel)
        assertEquals(scope.id, ui.access.scopeId)
        assertEquals(HerDiagnosticState.SUCCESS, ui.retrieval.state)
        assertTrue(ui.retrieval.executed)
        assertEquals(true, ui.retrieval.keywordUsed)
        assertEquals(false, ui.retrieval.vectorUsed)
        assertEquals(3, ui.retrieval.scannedMemories)
        assertEquals(2, ui.retrieval.scannedEvents)
        assertTrue(ui.filtersRecorded)
        assertTrue(ui.filters.any { it.code == HER_RECALL_FILTER_BELOW_RELEVANCE && it.count >= 1 })
        assertTrue(ui.filters.any { it.code == HER_RECALL_FILTER_NOT_RETRIEVABLE && it.count >= 1 })
        assertTrue(ui.filters.any { it.code == HER_RECALL_FILTER_BLANK && it.count >= 1 })
        assertTrue(ui.filters.any { it.code == HER_RECALL_FILTER_SCOPE_MISMATCH && it.count >= 1 })
        assertEquals(1, ui.recall.rawMemories.size)
        assertEquals(1, ui.recall.rawEvents.size)
        assertEquals("coffee-l2", ui.recall.rawMemories.single().memoryId)
        assertTrue(ui.recall.rawMemories.single().temporaryRecall)
        assertEquals(true, ui.recall.decisionRecall)
        assertEquals(1, ui.recall.effectiveMemories.size)
        assertTrue(ui.injection.injectionGenerated)
        assertTrue(ui.injection.injectedIntoRequest)
        assertEquals(built.budget.memoryCount, ui.injection.injectedMemoryCount)
        assertTrue(ui.injection.injectedMemories.all { it.available && it.injected })
        assertEquals("coffee-l2", ui.injection.injectedMemories.first().memoryId)
        assertFalse(ui.modelUseClaimed)
        assertEquals(2, ui.modelCalls.size)
        assertTrue(ui.modelCalls.all { it.attempted && it.state == HerDiagnosticState.SUCCESS })
        assertTrue(ui.linkedMemoryIds.contains("coffee-l2"))
        assertTrue(ui.linkedEventIds.contains("coffee-event"))
        assertFalse(ui.linkedMemoryIds.contains("other-coffee"))

        // Real ID navigation resolves the persisted memory; cross-Scope content never enters the view.
        val linkedDetail = buildHerMemoryDetailUi(state, access, "coffee-l2", now = 20_000L)
        assertNotNull(linkedDetail)
        assertEquals("用户喜欢喝咖啡", linkedDetail!!.memory.content)
        assertTrue(ui.recall.rawMemories.none { it.memoryId == "other-coffee" })
        assertTrue(ui.recall.effectiveMemories.none { it.contentSummary.contains("已撤销") })
        // Deleted/missing linked memory stays explicitly unavailable and exposes no old content.
        val afterDelete = state.copy(memories = state.memories.filterNot { it.id == "coffee-l2" })
        val deletedUi = buildHerMemoryRunTraceUi(trace, afterDelete, access, now = 20_000L)!!
        val deletedLink = deletedUi.recall.rawMemories.single { it.memoryId == "coffee-l2" }
        assertFalse(deletedLink.available)
        assertTrue(deletedLink.contentSummary.isEmpty())
        assertTrue(deletedLink.reason.contains("已删除"))
        assertNull(buildHerMemoryDetailUi(afterDelete, access, "coffee-l2", now = 20_000L))
        // Trace from another Scope is denied even with otherwise valid accessed state.
        val groupScope = HerScope(
            id = "group-diag", type = HER_SCOPE_TYPE_GROUP,
            characterInstanceId = base.characterInstanceId
        )
        val groupState = base.copy(identity = base.identity.copy(scopes = base.identity.scopes + groupScope))
        val groupAccess = HerAccessContext(
            characterInstanceId = base.characterInstanceId,
            channelId = localAccess(base).channelId,
            scopeId = groupScope.id,
            grants = listOf(
                HerScopeGrant(groupScope.id, setOf(HER_SCOPE_CAPABILITY_READ, HER_SCOPE_CAPABILITY_WRITE))
            )
        )
        assertNull(buildHerMemoryRunTraceUi(trace, state, groupAccess, now = 20_000L))
        assertNull(buildHerMemoryRunTraceUi(trace, state, null, now = 20_000L))
        PrologueHerRecallRuntime.clear()
        PrologueHerMemoryReflex.clear()
    }

    @Test
    fun `diagnostics decision recall false separates raw recall from prompt injection`() = runTest {
        PrologueHerRecallRuntime.clear()
        val base = baseState()
        val scope = privateScope(base)
        val state = base.copy(
            memories = listOf(
                HerMemory(
                    id = "m-cafe", content = "用户喜欢喝拿铁咖啡", scopeId = scope.id,
                    layer = HER_MEMORY_LAYER_L1, lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE,
                    importance = 4, confidence = 0.8f
                )
            )
        )
        val access = localAccess(state)
        val auditResult = PrologueHerRetrieval.recallWithAudit(state, access, "拿铁咖啡", null, now = 10_000L)
        assertEquals(1, auditResult.recall.memories.size)
        val decision = HerDecision(recall = false, recallExplicit = true)
        val built = PrologueHerAi.buildFormalMessagesBudgeted(
            state, "拿铁咖啡", emptyList(), emptyList(), state.dynamicState,
            HerRecall(), emptyList(), decision, access
        )
        assertEquals(0, built.budget.memoryCount)
        val trace = traceFromRealAudit(
            state, access, auditResult.audit, HerRecall(), decisionRecall = false,
            promptBudget = built.budget, promptMessages = built.messages, phases = successPhases()
        )
        val ui = buildHerMemoryRunTraceUi(trace, state, access, now = 20_000L)!!
        assertEquals(1, ui.recall.rawMemories.size)
        assertEquals("m-cafe", ui.recall.rawMemories.single().memoryId)
        assertEquals(false, ui.recall.decisionRecall)
        assertTrue(ui.recall.effectiveMemories.isEmpty())
        assertFalse(ui.injection.injectionGenerated)
        assertFalse(ui.injection.injectedIntoRequest)
        assertEquals(0, ui.injection.injectedMemoryCount)
        assertTrue(ui.injection.injectedMemories.isEmpty())
        assertTrue(ui.injection.summary.contains("未生成记忆上下文"))
        assertEquals(1, ui.linkedMemoryIds.count { it == "m-cafe" })
        assertTrue(ui.recall.rawMemories.single().temporaryRecall)
        PrologueHerRecallRuntime.clear()
    }

    @Test
    fun `diagnostics empty query invalid access candidate thresholds and budget trim are truthful`() = runTest {
        PrologueHerRecallRuntime.clear()
        val base = baseState()
        val scope = privateScope(base)
        val state = base.copy(
            memories = listOf(
                HerMemory(
                    id = "long-memory", content = "咖啡" + "长内容".repeat(80), scopeId = scope.id,
                    layer = HER_MEMORY_LAYER_L1, lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE,
                    importance = 5, confidence = 0.95f, userConfirmed = true
                ),
                HerMemory(
                    id = "second-memory", content = "用户还喜欢咖啡豆", scopeId = scope.id,
                    layer = HER_MEMORY_LAYER_L1, lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE,
                    importance = 3, confidence = 0.7f
                ),
                HerMemory(
                    id = "unrelated", content = "用户周末去爬山", scopeId = scope.id,
                    layer = HER_MEMORY_LAYER_L1, lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE
                )
            )
        )
        val access = localAccess(state)

        val emptyAudit = PrologueHerRetrieval.recallWithAudit(state, access, "   ", null, now = 10_000L)
        assertFalse(emptyAudit.audit.retrievalExecuted)
        assertTrue(emptyAudit.audit.queryBlank)
        val emptyTrace = traceFromRealAudit(
            state, access, emptyAudit.audit, emptyAudit.recall, decisionRecall = false,
            promptBudget = null, phases = listOf(
                HerDebugPhase(name = "retrieval", success = true, durationMs = 0L),
                HerDebugPhase(name = "decision_llm", success = true, durationMs = 1L)
            ),
            generatedRequest = false, traceId = "trace-empty-query"
        )
        val emptyUi = buildHerMemoryRunTraceUi(emptyTrace, state, access, now = 20_000L)!!
        assertEquals(HerDiagnosticState.SKIPPED, emptyUi.retrieval.state)
        assertTrue(emptyUi.retrieval.stateLabel.contains("查询为空"))
        assertTrue(emptyUi.filtersRecorded)
        assertTrue(emptyUi.recall.rawMemories.isEmpty())
        assertFalse(emptyUi.injection.injectionGenerated)

        val invalidAccess = access.copy(characterInstanceId = "wrong-character")
        val invalidAudit = PrologueHerRetrieval.recallWithAudit(state, invalidAccess, "咖啡", null, now = 10_000L)
        assertFalse(invalidAudit.audit.accessValid)
        assertFalse(invalidAudit.audit.retrievalExecuted)
        val deniedTrace = traceFromRealAudit(
            state, access, invalidAudit.audit, invalidAudit.recall, decisionRecall = false,
            promptBudget = null, phases = emptyList(), generatedRequest = false, traceId = "trace-invalid-access"
        )
        val deniedUi = buildHerMemoryRunTraceUi(deniedTrace, state, access, now = 20_000L)!!
        assertEquals(HerDiagnosticState.DENIED, deniedUi.retrieval.state)
        assertTrue(deniedUi.retrieval.stateLabel.contains("拒绝"))
        assertTrue(deniedUi.recall.rawMemories.isEmpty())

        val offTopic = PrologueHerRetrieval.recallWithAudit(state, access, "火星探测器", null, now = 10_000L)
        assertTrue(offTopic.recall.memories.isEmpty())
        assertEquals(3, offTopic.audit.filterCounts[HER_RECALL_FILTER_BELOW_RELEVANCE])

        val twoRelevant = PrologueHerRetrieval.recallWithAudit(state, access, "咖啡", null, now = 10_000L)
        assertEquals(2, twoRelevant.recall.memories.size)
        val decision = HerDecision(recall = true, recallExplicit = true)
        val longHistory = (0 until HER_CHAT_CONTEXT_TURNS).map { index ->
            HerChatMessage(
                id = "h-$index",
                role = if (index % 2 == 0) "user" else "assistant",
                content = "历史对话内容".repeat(120) + index,
                createdAt = index.toLong()
            )
        }
        val built = PrologueHerAi.buildFormalMessagesBudgeted(
            state, "咖啡", emptyList(), longHistory, state.dynamicState,
            twoRelevant.recall, emptyList(), decision, access
        )
        assertEquals(2, built.budget.memoryCount)
        assertTrue(built.budget.omittedHistoryMessages > 0)
        val trimTrace = traceFromRealAudit(
            state, access, twoRelevant.audit, twoRelevant.recall, decisionRecall = true,
            promptBudget = built.budget, promptMessages = built.messages, phases = successPhases()
        )
        val trimUi = buildHerMemoryRunTraceUi(trimTrace, state, access, now = 20_000L)!!
        assertEquals(2, trimUi.recall.effectiveMemories.size)
        assertEquals(2, trimUi.injection.injectedMemoryCount)
        assertEquals(0, trimUi.injection.trimmedMemoryCount)
        assertEquals(2, trimUi.injection.injectedMemories.size)
        assertTrue((trimUi.injection.omittedHistoryMessages ?: 0) > 0)
        assertTrue((trimUi.injection.budgetTrimmedCount ?: 0) > 0)
        assertTrue(trimUi.injection.summary.contains("裁剪"))
        PrologueHerRecallRuntime.clear()
    }

    @Test
    fun `diagnostics model timeout and error are failed and never claim memory use`() = runTest {
        PrologueHerRecallRuntime.clear()
        val base = baseState()
        val scope = privateScope(base)
        val state = base.copy(
            memories = listOf(
                HerMemory(
                    id = "model-mem", content = "用户喜欢喝咖啡", scopeId = scope.id,
                    layer = HER_MEMORY_LAYER_L1, lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE
                )
            )
        )
        val access = localAccess(state)
        val audit = PrologueHerRetrieval.recallWithAudit(state, access, "咖啡", null, now = 10_000L)
        val decision = HerDecision(recall = true, recallExplicit = true)
        val built = PrologueHerAi.buildFormalMessagesBudgeted(
            state, "咖啡", emptyList(), emptyList(), state.dynamicState,
            audit.recall, emptyList(), decision, access
        )
        val trace = traceFromRealAudit(
            state, access, audit.audit, audit.recall, decisionRecall = true,
            promptBudget = built.budget, promptMessages = built.messages,
            phases = successPhases(generationError = "request timeout after 30000ms"),
            status = "failed", generationError = "request timeout after 30000ms",
            reply = "", traceId = "trace-model-timeout"
        )
        val ui = buildHerMemoryRunTraceUi(trace, state, access, now = 20_000L)!!
        assertEquals("失败", ui.statusLabel)
        assertEquals("generation", ui.failureStage)
        val decisionCall = ui.modelCalls.first { it.key == "decision_llm" }
        val generationCall = ui.modelCalls.first { it.key == "generation_llm" }
        assertEquals(HerDiagnosticState.SUCCESS, decisionCall.state)
        assertEquals(HerDiagnosticState.FAILED, generationCall.state)
        assertTrue(generationCall.attempted)
        assertEquals(false, generationCall.responseReceived)
        assertEquals(false, generationCall.responseComplete)
        assertEquals("超时", generationCall.errorLabel)
        assertTrue(generationCall.error.contains("timeout"))
        assertTrue(ui.injection.injectionGenerated)
        assertTrue(ui.injection.injectedIntoRequest)
        assertFalse(ui.modelUseClaimed)
        assertEquals(emptyList<String>(), trace.usedMemoryIds) // failed turn did not commit used-memory attribution
        assertTrue(ui.recall.effectiveMemories.single().available)
        PrologueHerRecallRuntime.clear()
    }

    @Test
    fun `sleep diagnostics show real complete and failed phases with processed counts and trace ids`() = runTest {
        PrologueHerMemoryTrace.clear()
        val base = baseState()
        val scope = privateScope(base)
        val state = base.copy(
            memories = listOf(
                HerMemory(
                    id = "sleep-mem", content = "用户喜欢海边", scopeId = scope.id,
                    layer = HER_MEMORY_LAYER_L1, lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE,
                    sourceMessageIds = listOf("sleep-src")
                )
            )
        )
        val access = localAccess(state)
        val coordinator = PrologueHerStateCoordinator(DiagStateStorage(state))
        val taskStorage = DiagTaskStorage()
        val taskStore = PrologueHerMemoryTaskStore(taskStorage)
        val graphStorage = DiagGraphStorage()
        val graphStore = PrologueHerMemoryGraphStore(graphStorage)
        val orchestrator = PrologueHerSleepOrchestrator(
            coordinator = coordinator,
            taskStore = taskStore,
            graphStore = graphStore,
            now = { 5_000L },
            onVectorReindex = { HerVectorReindexResult.completed() }
        )
        val outcome = orchestrator.run(access, dayKey = "2026-12-22")
        assertTrue(outcome.errors.toString(), outcome.errors.isEmpty())
        assertEquals(HerSleepPhase.entries.map { it.label }, outcome.completedPhases)
        val tasks = taskStore.load().getOrThrow().tasks
        assertEquals(HerSleepPhase.entries.size, tasks.size)
        assertTrue(tasks.all { it.sleepId == outcome.sleepId && it.traceId == outcome.sleepId })
        assertTrue(tasks.all { it.processedCount >= 0 })
        assertEquals(1, tasks.first { it.phase == "PLAN" }.processedCount)
        assertEquals(1, tasks.first { it.phase == "ELIGIBILITY" }.processedCount)
        assertTrue(tasks.all { it.status == HER_MEMORY_TASK_STATUS_COMPLETED })
        val traceEvents = PrologueHerMemoryTrace.snapshot(access)
        assertEquals(HerSleepPhase.entries.size, traceEvents.count { it.event == "sleep_phase" })
        assertTrue(traceEvents.filter { it.event == "sleep_phase" }
            .all { it.phase.isNotBlank() && it.traceId == outcome.sleepId && it.reasonCode == "completed" })
        val uiRuns = buildHerMemorySleepRuns(tasks, state, access)
        assertEquals(1, uiRuns.size)
        assertEquals(outcome.sleepId, uiRuns.single().sleepId)
        assertEquals(HerDiagnosticState.SUCCESS, uiRuns.single().overallState)
        assertEquals(HerSleepPhase.entries.map { it.label }, uiRuns.single().phases.map { it.phase })
        assertTrue(uiRuns.single().phases.all { it.recorded && it.state == HerDiagnosticState.SUCCESS })
        assertEquals(1, uiRuns.single().phases.first { it.phase == "PLAN" }.processedCount)
        assertEquals(1, uiRuns.single().phases.first { it.phase == "ELIGIBILITY" }.processedCount)

        // Cross-Scope caller must not see any of this Scope's sleep phases.
        val otherAccess = access.copy(
            scopeId = "other-sleep-scope",
            grants = listOf(HerScopeGrant("other-sleep-scope", setOf(HER_SCOPE_CAPABILITY_READ)))
        )
        assertTrue(buildHerMemorySleepRuns(tasks, state, otherAccess).isEmpty())

        // Failed graph write: phase recorded failed, later phases are not executed/faked.
        val failCoordinator = PrologueHerStateCoordinator(DiagStateStorage(state))
        val failTaskStore = PrologueHerMemoryTaskStore(DiagTaskStorage())
        val failOrchestrator = PrologueHerSleepOrchestrator(
            coordinator = failCoordinator,
            taskStore = failTaskStore,
            graphStore = PrologueHerMemoryGraphStore(DiagGraphStorage(failSave = true)),
            now = { 6_000L }
        )
        val failed = failOrchestrator.run(access, dayKey = "2026-12-22-fail")
        assertTrue(failed.errors.any { it.contains("RELATE_GRAPH") })
        assertTrue(failed.completedPhases.contains("PLAN"))
        assertFalse(failed.completedPhases.contains("RELATE_GRAPH"))
        val failedTasks = failTaskStore.load().getOrThrow().tasks
        val failedPhaseTask = failedTasks.first { it.phase == "RELATE_GRAPH" }
        assertEquals(HER_MEMORY_TASK_STATUS_FAILED, failedPhaseTask.status)
        assertTrue(failedPhaseTask.lastError.contains("graph disk write failed"))
        assertFalse(failedTasks.any { it.phase == "REINDEX" || it.phase == "FINALIZE" })
        val failedUi = buildHerMemorySleepRuns(failedTasks, state, access)
        val failedRun = failedUi.single { it.sleepId == failed.sleepId }
        assertEquals(HerDiagnosticState.FAILED, failedRun.overallState)
        assertEquals(HerDiagnosticState.FAILED, failedRun.phases.first { it.phase == "RELATE_GRAPH" }.state)
        assertEquals(HerDiagnosticState.NOT_EXECUTED, failedRun.phases.first { it.phase == "REINDEX" }.state)
        assertFalse(failedRun.phases.first { it.phase == "FINALIZE" }.recorded)
        assertTrue(PrologueHerMemoryTrace.snapshot(access).any {
            it.event == "sleep_phase" && it.reasonCode == "failed" && it.phase == "RELATE_GRAPH"
        })
        PrologueHerMemoryTrace.clear()
    }

    @Test
    fun `sleep batch identity rejects non sleep types even with valid phase or task suffix`() {
        val base = baseState()
        val scope = privateScope(base)
        val access = localAccess(base)
        val disguised = listOf(
            // Non-Sleep type carrying both a legal phase and a legal taskId suffix.
            HerMemoryTask(
                taskId = "sleep-disguised-one:REINDEX",
                taskType = HER_MEMORY_TASK_TYPE_EXTRACT,
                scopeId = scope.id,
                phase = "REINDEX",
                sleepId = "sleep-disguised-one",
                traceId = "sleep-disguised-one"
            ),
            // Phase-specific legacy/non-Sleep type carrying a legal taskId suffix.
            HerMemoryTask(
                taskId = "sleep-disguised-two:PLAN",
                taskType = HER_MEMORY_TASK_TYPE_CONSOLIDATE,
                scopeId = scope.id,
                phase = "",
                sleepId = "sleep-disguised-two",
                traceId = "sleep-disguised-two"
            ),
            // REINDEX task type with a legal phase but not SLEEP_STAGE.
            HerMemoryTask(
                taskId = "sleep-disguised-three:REINDEX",
                taskType = HER_MEMORY_TASK_TYPE_REINDEX,
                scopeId = scope.id,
                phase = "REINDEX",
                sleepId = "sleep-disguised-three",
                traceId = "sleep-disguised-three"
            ),
            // Complete type but missing sleepId.
            HerMemoryTask(
                taskId = "sleep-no-id:PLAN",
                taskType = HER_MEMORY_TASK_TYPE_SLEEP_STAGE,
                scopeId = scope.id,
                phase = "PLAN",
                sleepId = ""
            ),
            // Complete type but illegal phase.
            HerMemoryTask(
                taskId = "sleep-bad-phase:PLAN",
                taskType = HER_MEMORY_TASK_TYPE_SLEEP_STAGE,
                scopeId = scope.id,
                phase = "UNKNOWN",
                sleepId = "sleep-bad-phase"
            ),
            // SLEEP_STAGE but only taskId suffix is legal, phase field is empty.
            HerMemoryTask(
                taskId = "sleep-suffix-only:PLAN",
                taskType = HER_MEMORY_TASK_TYPE_SLEEP_STAGE,
                scopeId = scope.id,
                phase = "",
                sleepId = "sleep-suffix-only"
            )
        )
        disguised.forEach { task ->
            assertFalse(task.taskId, isHerSleepBatchTask(task))
            assertTrue(task.taskId, buildHerMemorySleepRuns(listOf(task), base, access).isEmpty())
        }
        assertTrue(buildHerMemorySleepRuns(disguised, base, access).isEmpty())
        val valid = HerMemoryTask(
            taskId = "sleep-valid:PLAN",
            taskType = HER_MEMORY_TASK_TYPE_SLEEP_STAGE,
            scopeId = scope.id,
            phase = "PLAN",
            sleepId = "sleep-valid",
            traceId = "sleep-valid"
        )
        assertTrue(isHerSleepBatchTask(valid))
        assertEquals(
            listOf("sleep-valid"),
            buildHerMemorySleepRuns(disguised + valid, base, access).map { it.sleepId }
        )
    }

    @Test
    fun `sleep diagnostics exclude extraction tasks and distinguish waiting failed missing phases`() = runTest {
        PrologueHerMemoryTrace.clear()
        val base = baseState()
        val scope = privateScope(base)
        val access = localAccess(base)
        val coordinator = PrologueHerStateCoordinator(DiagStateStorage(base))
        val taskStore = PrologueHerMemoryTaskStore(DiagTaskStorage())
        val orchestrator = PrologueHerSleepOrchestrator(
            coordinator = coordinator,
            taskStore = taskStore,
            graphStore = PrologueHerMemoryGraphStore(DiagGraphStorage()),
            now = { 1_000L },
            onVectorReindex = { HerVectorReindexResult.completed() }
        )
        val realSleep = orchestrator.run(access, dayKey = "2026-12-22-diag")
        assertTrue(realSleep.errors.toString(), realSleep.errors.isEmpty())

        // Screenshot case: a memory extraction task (mtask_...) lives in the same
        // task sidecar and scope but is not a Sleep batch or Sleep phase.
        val extractionTask = HerMemoryTask(
            taskId = "mtask_c4cf2e5f3da64b5997de",
            idempotencyKey = "extract:${scope.id}:fixture",
            taskType = HER_MEMORY_TASK_TYPE_EXTRACT,
            scopeId = scope.id,
            status = HER_MEMORY_TASK_STATUS_COMPLETED,
            createdAt = 900L,
            completedAt = 1_500L
        )
        assertTrue(taskStore.upsert(extractionTask).isSuccess)
        val storedTasks = taskStore.load().getOrThrow().tasks
        assertFalse(isHerSleepBatchTask(extractionTask))
        assertTrue(storedTasks.filter { it.taskId != extractionTask.taskId }.all(::isHerSleepBatchTask))
        assertTrue(buildHerMemorySleepRuns(listOf(extractionTask), base, access).isEmpty())
        val runs = buildHerMemorySleepRuns(storedTasks, base, access)
        assertEquals(listOf(realSleep.sleepId), runs.map { it.sleepId })
        assertEquals(HerDiagnosticState.SUCCESS, runs.single().overallState)
        assertTrue(runs.single().phases.all { it.recorded && it.state == HerDiagnosticState.SUCCESS })
        assertFalse(runs.single().sleepId.startsWith("mtask_"))

        fun task(
            sleepId: String,
            phase: String,
            status: String,
            createdAt: Long,
            lastError: String = ""
        ) = HerMemoryTask(
            taskId = "$sleepId:$phase",
            idempotencyKey = "$sleepId:$phase",
            taskType = HER_MEMORY_TASK_TYPE_SLEEP_STAGE,
            scopeId = scope.id,
            phase = phase,
            status = status,
            sleepId = sleepId,
            traceId = sleepId,
            createdAt = createdAt,
            completedAt = if (status == HER_MEMORY_TASK_STATUS_COMPLETED ||
                status == HER_MEMORY_TASK_STATUS_FAILED
            ) createdAt + 100L else null,
            lastError = lastError
        )

        // Waiting phase remains recorded as 待执行; later absent phases are truly not executed.
        val waitingId = "sleep-${scope.id}-waiting"
        val waiting = buildHerMemorySleepRuns(
            listOf(
                task(waitingId, "PLAN", HER_MEMORY_TASK_STATUS_COMPLETED, 10L),
                task(waitingId, "ELIGIBILITY", HER_MEMORY_TASK_STATUS_PENDING, 20L)
            ),
            base,
            access
        ).single()
        assertEquals("待执行", waiting.phases.first { it.phase == "ELIGIBILITY" }.statusLabel)
        assertEquals(HerDiagnosticState.NOT_EXECUTED,
            waiting.phases.first { it.phase == "ELIGIBILITY" }.state)
        val waitingLater = waiting.phases.first { it.phase == "DEDUPE_CONSOLIDATE" }
        assertFalse(waitingLater.recorded)
        assertEquals("未执行", waitingLater.statusLabel)
        assertEquals(HerDiagnosticState.NOT_EXECUTED, waitingLater.state)
        assertEquals(HerDiagnosticState.NOT_EXECUTED, waiting.overallState)

        // A gap after successful phases is a missing record, never success or fake execution.
        val gapId = "sleep-${scope.id}-gap"
        val gap = buildHerMemorySleepRuns(
            listOf(task(gapId, "PLAN", HER_MEMORY_TASK_STATUS_COMPLETED, 30L)),
            base,
            access
        ).single()
        val gapEligibility = gap.phases.first { it.phase == "ELIGIBILITY" }
        assertFalse(gapEligibility.recorded)
        assertEquals("记录缺失", gapEligibility.statusLabel)
        assertEquals(HerDiagnosticState.UNKNOWN, gapEligibility.state)
        assertEquals(HerDiagnosticState.UNKNOWN, gap.overallState)

        // Failed phase remains failure; later absent phases were not executed.
        val failedId = "sleep-${scope.id}-failed"
        val failed = buildHerMemorySleepRuns(
            listOf(
                task(failedId, "PLAN", HER_MEMORY_TASK_STATUS_COMPLETED, 40L),
                task(failedId, "ELIGIBILITY", HER_MEMORY_TASK_STATUS_FAILED, 50L, "boom")
            ),
            base,
            access
        ).single()
        assertEquals("失败", failed.phases.first { it.phase == "ELIGIBILITY" }.statusLabel)
        assertEquals(HerDiagnosticState.FAILED, failed.phases.first { it.phase == "ELIGIBILITY" }.state)
        val failedLater = failed.phases.first { it.phase == "DEDUPE_CONSOLIDATE" }
        assertFalse(failedLater.recorded)
        assertEquals("未执行", failedLater.statusLabel)
        assertEquals(HerDiagnosticState.NOT_EXECUTED, failedLater.state)
        assertEquals(HerDiagnosticState.FAILED, failed.overallState)

        // Running phase remains explicit running; later absent phases are not executed yet.
        val runningId = "sleep-${scope.id}-running"
        val running = buildHerMemorySleepRuns(
            listOf(task(runningId, "PLAN", HER_MEMORY_TASK_STATUS_RUNNING, 60L)),
            base,
            access
        ).single()
        assertEquals("执行中", running.phases.first { it.phase == "PLAN" }.statusLabel)
        assertEquals(HerDiagnosticState.RUNNING, running.overallState)
        assertEquals("未执行", running.phases.first { it.phase == "ELIGIBILITY" }.statusLabel)
        assertFalse(running.phases.first { it.phase == "ELIGIBILITY" }.recorded)
        PrologueHerMemoryTrace.clear()
    }

}

/** Test helper: exposes the real scope_mismatch count stored in the audit map. */
private fun HerRecallAudit.scopeMismatchCountForTest(): Int =
    filterCounts[HER_RECALL_FILTER_SCOPE_MISMATCH] ?: 0
