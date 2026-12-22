package com.dsh.unzip.ui.her

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.ui.theme.NeriTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private class ComposeUiStateStorage(var state: HerState) : HerStateStorage {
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

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w320dp-h640dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PrologueHerMemoryLayersComposeTest {
    @get:Rule val compose = createComposeRule()

    private fun baseState(): HerState = PrologueHerIdentityBootstrap.ensureLocalIdentity(HerState())

    private fun localAccess(state: HerState): HerAccessContext = (
        resolveScopeInState(state, state.characterInstanceId, HER_CHANNEL_LOCAL, HER_LOCAL_EXTERNAL_ID)
            as HerScopeResolution.Granted
        ).access

    @Test
    fun `real layer UI refreshes after add update revoke erase across themes and narrow width`() {
        val base = baseState()
        val storage = ComposeUiStateStorage(base)
        val coordinator = PrologueHerStateCoordinator(storage)
        val manager = PrologueHerMemoryManager(coordinator)
        val access = localAccess(base)
        val stateHolder = mutableStateOf(base)
        val styleHolder = mutableStateOf(UiStyle.Material)
        val now = 1_000L

        compose.setContent {
            NeriTheme(false, false, false, "885522", uiStyle = styleHolder.value, animateColors = false) {
                val state = stateHolder.value
                val ui = buildHerMemoryLayerList(
                    state = state,
                    access = state.localOwnerMemoryAccess(),
                    layerId = HER_MEMORY_LAYER_L1,
                    reflexEntries = emptyList(),
                    now = now
                )
                HerMemoryLayerPageContent(
                    ui = ui,
                    onBack = {},
                    onOpenMemory = {},
                    onOpenEvent = {},
                    onOpenRuntime = {}
                )
            }
        }
        compose.onNodeWithText("0 条").assertExists()
        compose.onNodeWithText("暂无经历记忆或事件记录。").assertExists()

        val addedState = runBlocking {
            val result = manager.addMemory(access, "用户喜欢清香乌龙茶", "preference", 4, confirmed = true, now = 200L)
            assertTrue(result is HerStateCommitResult.Committed)
            (result as HerStateCommitResult.Committed).state
        }
        compose.runOnIdle { stateHolder.value = addedState }
        compose.waitForIdle()
        compose.onNodeWithText("用户喜欢清香乌龙茶").assertExists()
        compose.onNodeWithText("1 条").assertExists()
        compose.onNodeWithText("当前有效（1）").assertExists()
        val memoryId = addedState.memories.single().id

        val updatedState = runBlocking {
            val result = manager.updateMemory(
                access, memoryId, "用户喜欢清香高山乌龙茶", "preference", 5, confirmed = true, now = 300L
            )
            assertTrue(result is HerStateCommitResult.Committed)
            (result as HerStateCommitResult.Committed).state
        }
        compose.runOnIdle { stateHolder.value = updatedState }
        compose.waitForIdle()
        compose.onNodeWithText("用户喜欢清香高山乌龙茶").assertExists()
        compose.onNodeWithText("用户喜欢清香乌龙茶").assertDoesNotExist()

        val revokedState = runBlocking {
            val result = manager.revokeMemory(access, memoryId, "user revoked", 400L)
            assertTrue(result is HerStateCommitResult.Committed)
            (result as HerStateCommitResult.Committed).state
        }
        compose.runOnIdle { stateHolder.value = revokedState }
        compose.waitForIdle()
        compose.onNodeWithText("已撤销").assertExists()
        compose.onNodeWithText("历史 / 非活动（1）").assertExists()
        compose.onNodeWithText("用户喜欢清香高山乌龙茶").assertExists()
        compose.onNodeWithText("当前有效（1）").assertDoesNotExist()

        val erasedState = runBlocking {
            val result = coordinator.eraseMemory(access, memoryId, now = 500L)
            assertTrue(result is HerStateCommitResult.Committed)
            (result as HerStateCommitResult.Committed).state
        }
        compose.runOnIdle { stateHolder.value = erasedState }
        compose.waitForIdle()
        compose.onNodeWithText("用户喜欢清香高山乌龙茶").assertDoesNotExist()
        compose.onNodeWithText("暂无经历记忆或事件记录。").assertExists()
        compose.onNodeWithText("0 条").assertExists()

        compose.runOnIdle { styleHolder.value = UiStyle.Clean }
        compose.waitForIdle()
        compose.onNodeWithText("L1").assertExists()
        compose.onNodeWithText("暂无经历记忆或事件记录。").assertExists()
        // Narrow w320dp root should keep all text inside the root bounds (no horizontal clipping).
        val root = compose.onRoot().fetchSemanticsNode().boundsInRoot
        val bounds = compose.onNodeWithText("L1").fetchSemanticsNode().boundsInRoot
        assertTrue(bounds.left >= -1f && bounds.right <= root.width + 1f)
    }

    @Test
    fun `L2 detail Compose UI shows real evidence proposals revisions and related trace IDs`() {
        val base = baseState()
        val scope = base.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        val access = localAccess(base)
        val channel = base.identity.channels.first { it.channelType == HER_CHANNEL_LOCAL }
        val evidenceMemory = HerMemory(
            id = "exp-1", content = "用户第一次说喜欢清晨散步", layer = HER_MEMORY_LAYER_L1,
            scopeId = scope.id, lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE, sourceMessageIds = listOf("msg-1")
        )
        val observe = HerMemory(
            id = "observe-1", content = "用户偏好清晨散步", layer = HER_MEMORY_LAYER_L2,
            scopeId = scope.id, lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE, userConfirmed = true,
            proposalId = "prop-ui-l2", confidence = 0.86f, sourceMessageIds = listOf("msg-1"),
            createdAt = 1_000L, updatedAt = 2_000L
        )
        val proposal = HerMemoryProposal(
            id = "prop-ui-l2", scopeId = scope.id, operation = HER_MEMORY_PROPOSAL_OP_CREATE,
            layer = HER_MEMORY_LAYER_L2, content = observe.content,
            governanceStatus = HER_MEMORY_PROPOSAL_STATUS_ACCEPTED,
            evidenceMemoryIds = listOf("exp-1"), sourceMessageIds = listOf("msg-1"),
            evidenceSummary = "独立经历支持", createdAt = 1_000L, decidedAt = 2_000L
        )
        val revision = HerMemoryRevision(
            id = "rev-ui-1", memoryId = observe.id, scopeId = scope.id,
            action = HER_MEMORY_REVISION_ACTION_CREATE, content = observe.content,
            kind = "preference", importance = 4, proposalId = proposal.id,
            reason = "治理接受", createdAt = 2_000L, actor = "planner"
        )
        val state = base.copy(
            memories = listOf(evidenceMemory, observe),
            memoryProposals = listOf(proposal),
            memoryRevisions = listOf(revision),
            memoryEvidences = listOf(
                HerMemoryEvidence(
                    id = "ev-ui-1", sourceId = "msg-1", scopeId = scope.id, channelId = channel.id,
                    conversationId = channel.id, role = "user", occurredAt = 1_500L,
                    excerpt = "我每天早上都喜欢散步", memoryIds = listOf(observe.id),
                    createdAt = 1_600L
                )
            )
        )
        val detail = buildHerMemoryDetailUi(state, access, observe.id, now = 5_000L)!!
        compose.setContent {
            NeriTheme(false, false, false, "885522", uiStyle = UiStyle.Material, animateColors = false) {
                HerMemoryDetailContent(
                    detail = detail,
                    state = state,
                    access = access,
                    relatedTraceIds = listOf("trace-related-1"),
                    canModify = true,
                    canErase = true,
                    onEdit = {}, onConfirm = {}, onRevoke = {}, onErase = {}, onBack = {}
                )
            }
        }
        compose.onNodeWithText("证据追溯（L2）").assertExists()
        compose.onNodeWithText("• [L1] 用户第一次说喜欢清晨散步", substring = true).assertExists()
        compose.onNodeWithText("治理依据 / Proposal").assertExists()
        assertTrue(compose.onAllNodesWithText("独立经历支持", substring = true).fetchSemanticsNodes().isNotEmpty())
        compose.onNodeWithText("• 我每天早上都喜欢散步", substring = true).assertExists()
        compose.onNodeWithText("修订历史（1 条）").assertExists()
        compose.onNodeWithText("关联运行诊断").assertExists()
        compose.onNodeWithText("trace-related-1", substring = true).assertExists()
    }

    @Test
    fun `trace diagnostics Compose UI displays real recall and injection and navigates by real memory ID`() = runBlocking {
        val base = baseState()
        val scope = base.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        val state = base.copy(
            memories = listOf(
                HerMemory(
                    id = "coffee-ui", content = "用户喜欢喝咖啡", layer = HER_MEMORY_LAYER_L2,
                    scopeId = scope.id, lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE, importance = 4, confidence = 0.88f
                ),
                HerMemory(
                    id = "beijing-ui", content = "用户住在北京", layer = HER_MEMORY_LAYER_L1,
                    scopeId = scope.id, lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE
                )
            )
        )
        val access = localAccess(state)
        val auditResult = PrologueHerRetrieval.recallWithAudit(state, access, "咖啡", null, now = 10_000L)
        val decision = HerDecision(recall = true, recallExplicit = true)
        val built = PrologueHerAi.buildFormalMessagesBudgeted(
            state, "咖啡", emptyList(), emptyList(), state.dynamicState,
            auditResult.recall, emptyList(), decision, access
        )
        val trace = HerDebugTrace(
            traceId = "trace-ui-real", startedAt = 1_000L, finishedAt = 2_000L,
            channel = "local", status = "completed", chatModel = "chat", decisionModel = "decision",
            scopeId = scope.id, characterInstanceId = access.characterInstanceId,
            accessChannelType = HER_CHANNEL_LOCAL,
            accessBindingStatus = access.bindingStatus,
            accessGranted = true,
            accessFailureReason = "",
            recall = HerDebugRecall(auditResult.recall.memories, auditResult.recall.events),
            recallAudit = auditResult.audit,
            decision = HerDebugDecision(recall = true),
            promptBudget = built.budget,
            generationRequest = HerDebugGenerationRequest(
                memories = auditResult.recall.memories,
                messages = built.messages.map { HerDebugMessage(role = it.role, content = it.content) }
            ),
            phases = listOf(
                HerDebugPhase(name = "retrieval", durationMs = 4L, success = true),
                HerDebugPhase(name = "decision_llm", durationMs = 8L, success = true),
                HerDebugPhase(name = "generation_llm", durationMs = 12L, success = true, firstTokenMs = 6L)
            ),
            usedMemoryIds = listOf("coffee-ui"),
            reply = "记得"
        )
        val ui = buildHerMemoryRunTraceUi(trace, state, access, now = 20_000L)!!
        var openedMemoryId: String? = null
        compose.setContent {
            NeriTheme(false, false, false, "885522", uiStyle = UiStyle.Clean, animateColors = false) {
                HerMemoryRunTraceDetailContent(
                    ui = ui,
                    loading = false,
                    onBack = {},
                    onOpenMemory = { openedMemoryId = it },
                    onOpenMemoryReview = {}
                )
            }
        }
        compose.onNodeWithText("1. AccessContext / Scope").assertExists()
        compose.onNodeWithText("2. 检索（Embedding / Vector / Keyword）").assertExists()
        compose.onNodeWithText("3. 候选过滤（真实计数/原因）").assertExists()
        compose.onNodeWithText("4. Recall（原始召回 vs 决策后有效召回）").assertExists()
        compose.onNodeWithText("5. Prompt 注入与预算裁剪").assertExists()
        compose.onNodeWithText("6. 模型请求 / 响应").assertExists()
        compose.onNodeWithText("7. ID 关联与后续操作").assertExists()
        assertTrue(compose.onAllNodesWithText("coffee-ui", substring = true).fetchSemanticsNodes().isNotEmpty())
        compose.onNodeWithText("查看真实记忆详情").assertExists()
        // The node is below the fold in a vertical scroll; invoke the real button
        // click semantics action so the test verifies callback/ID wiring, not touch Y.
        compose.onNodeWithText("查看已注入记忆详情")
            .performSemanticsAction(SemanticsActions.OnClick)
        compose.runOnIdle { assertEquals("coffee-ui", openedMemoryId) }
    }

    @Test
    fun `diagnostics overview shows real empty state and real trace list clicks`() {
        val base = baseState()
        val access = localAccess(base)
        var opened: String? = null
        compose.setContent {
            NeriTheme(false, false, false, "885522", uiStyle = UiStyle.Material, animateColors = false) {
                HerMemoryDiagnosticsOverviewContent(
                    state = base,
                    access = access,
                    traces = listOf(
                        HerDebugTraceMeta(
                            traceId = "trace-overview-1", startedAt = 1_000L, mode = "normal",
                            status = "completed", sizeBytes = 2048L, scopeId = access.scopeId.orEmpty()
                        )
                    ),
                    sleepRuns = emptyList(),
                    loading = false,
                    onRefresh = {},
                    onBack = {},
                    onOpenTrace = { opened = it },
                    onOpenMemoryReview = {}
                )
            }
        }
        compose.onNodeWithText("Trace trace-overview-1").assertExists()
        compose.onNodeWithText("当前 Scope 暂无睡眠阶段执行记录（未运行，或尚未保存任务记录）。").assertExists()
        compose.onNodeWithText("Trace trace-overview-1").performClick()
        compose.runOnIdle { assertEquals("trace-overview-1", opened) }
    }
}

