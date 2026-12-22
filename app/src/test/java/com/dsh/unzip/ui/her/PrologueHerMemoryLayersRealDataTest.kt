package com.dsh.unzip.ui.her

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class LayersFakeStateStorage(var state: HerState) : HerStateStorage {
    var saves = 0
    var eraseDerivedCalls = 0
    override suspend fun load(): HerStateReadResult = HerStateReadResult.Success(state)
    override suspend fun save(state: HerState): Result<Unit> {
        this.state = state
        saves++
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

class PrologueHerMemoryLayersRealDataTest {
    private fun baseState(): HerState = PrologueHerIdentityBootstrap.ensureLocalIdentity(HerState())

    private fun localAccess(state: HerState): HerAccessContext = (
        resolveScopeInState(state, state.characterInstanceId, HER_CHANNEL_LOCAL, HER_LOCAL_EXTERNAL_ID)
            as HerScopeResolution.Granted
        ).access

    private fun privateScope(state: HerState) = state.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }

    private fun localChannel(state: HerState) = state.identity.channels.first { it.channelType == HER_CHANNEL_LOCAL }

    private suspend fun seedMessage(
        coordinator: PrologueHerStateCoordinator,
        access: HerAccessContext,
        id: String,
        content: String,
        createdAt: Long
    ) {
        coordinator.updateWithAccess(access, reason = "test-seed") { state, _ ->
            val channel = state.identity.channels.first { it.id == access.channelId }
            state.copy(
                messages = state.messages + HerChatMessage(
                    id = id,
                    role = "user",
                    content = content,
                    createdAt = createdAt,
                    scopeId = access.scopeId.orEmpty(),
                    channelId = channel.id,
                    conversationId = channel.id
                )
            )
        }
    }

    @Test
    fun `four layers use real state memories events and runtime context with honest empty states`() = runTest {
        PrologueHerMemoryReflex.clear()
        val base = baseState()
        val scope = privateScope(base)
        val channel = localChannel(base)
        val groupScope = HerScope(
            id = "group-scope-isolated",
            type = HER_SCOPE_TYPE_GROUP,
            characterInstanceId = base.characterInstanceId
        )
        val l1 = HerMemory(
            id = "m-l1", content = "用户上周去海边散步", layer = HER_MEMORY_LAYER_L1,
            scopeId = scope.id, lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE, userConfirmed = true,
            importance = 4, confidence = 0.8f, sourceMessageIds = listOf("msg-1"),
            sourceChannelId = channel.id, sourceConversationId = channel.id,
            createdAt = 100L, updatedAt = 200L
        )
        val l2 = HerMemory(
            id = "m-l2", content = "用户偏好安静的户外活动", layer = HER_MEMORY_LAYER_L2,
            scopeId = scope.id, lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE, userConfirmed = true,
            importance = 4, confidence = 0.82f, proposalId = "prop-l2",
            sourceMessageIds = listOf("msg-1"), createdAt = 110L, updatedAt = 210L
        )
        val l3 = HerMemory(
            id = "m-l3", content = "用户重视稳定的陪伴关系", layer = HER_MEMORY_LAYER_L3,
            scopeId = scope.id, lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE, userConfirmed = true,
            importance = 5, confidence = 0.9f, proposalId = "p-l3",
            sourceMessageIds = listOf("msg-1"), createdAt = 120L, updatedAt = 220L
        )
        val revoked = HerMemory(
            id = "m-revoked", content = "已撤销旧内容", layer = HER_MEMORY_LAYER_L1,
            scopeId = scope.id, lifecycle = HER_MEMORY_LIFECYCLE_REVOKED, revokedAt = 50L,
            createdAt = 90L, updatedAt = 90L
        )
        val otherScopeMemory = HerMemory(
            id = "m-group-secret", content = "群聊隔离秘密内容", layer = HER_MEMORY_LAYER_L2,
            scopeId = groupScope.id, layerOrigin = "group", lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE,
            createdAt = 10L, updatedAt = 10L
        )
        val event = HerEvent(
            id = "e-l1", summary = "用户在海边提到喜欢安静", scopeId = scope.id,
            importance = 3, lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE,
            sourceMessageIds = listOf("msg-1"), sourceChannelId = channel.id,
            sourceConversationId = channel.id, createdAt = 150L, updatedAt = 150L
        )
        val state = base.copy(
            identity = base.identity.copy(scopes = base.identity.scopes + groupScope),
            memories = listOf(l1, l2, l3, revoked, otherScopeMemory),
            events = listOf(event),
            messages = listOf(
                HerChatMessage(
                    id = "ctx-1", role = "user", content = "今天想聊聊海边", createdAt = 300L,
                    scopeId = scope.id, channelId = channel.id,
                    conversationId = channel.id
                )
            )
        )
        val access = localAccess(state)
        val now = 10_000L
        PrologueHerMemoryReflex.remember(
            scopeId = scope.id,
            content = "临时召回：用户喜欢安静海边",
            now = now,
            sourceType = HER_REFLEX_SOURCE_CONTEXT
        )
        val reflex = PrologueHerMemoryReflex.snapshot(scope.id, now)

        val cards = buildHerMemoryLayerCards(state, access, reflex, now)
        val byId = cards.associateBy { it.layer.id }
        assertEquals(listOf(HER_MEMORY_LAYER_L3, HER_MEMORY_LAYER_L2, HER_MEMORY_LAYER_L1, HER_MEMORY_LAYER_L0), cards.map { it.layer.id })
        assertEquals(1, byId.getValue(HER_MEMORY_LAYER_L3).count)
        assertEquals(1, byId.getValue(HER_MEMORY_LAYER_L2).count)
        assertEquals(2, byId.getValue(HER_MEMORY_LAYER_L1).count)
        assertEquals(1, byId.getValue(HER_MEMORY_LAYER_L1).historyCount)
        assertEquals(2, byId.getValue(HER_MEMORY_LAYER_L0).count)
        assertEquals(HER_MEMORY_LAYER_STATUS_CONNECTED, byId.getValue(HER_MEMORY_LAYER_L2).statusLabel)
        assertEquals(HER_MEMORY_LAYER_STATUS_RUNTIME, byId.getValue(HER_MEMORY_LAYER_L0).statusLabel)
        assertTrue(byId.getValue(HER_MEMORY_LAYER_L0).runtimeOnly)
        cards.forEach { card ->
            assertTrue(card.sourceLabel.isNotBlank())
            assertFalse(card.sourceLabel.contains("规划中"))
            assertFalse(card.sourceLabel.contains("尚未接入"))
        }

        val l3List = buildHerMemoryLayerList(state, access, HER_MEMORY_LAYER_L3, reflex, now)
        assertEquals(listOf("用户重视稳定的陪伴关系"), l3List.entries.map { it.content })
        assertTrue(l3List.entries.single().metaLabel.isNotBlank())
        assertTrue(l3List.entries.single().evidenceSummary.contains("证据追溯"))

        val l1List = buildHerMemoryLayerList(state, access, HER_MEMORY_LAYER_L1, reflex, now)
        assertEquals(setOf("m-l1", "m-revoked", event.id), l1List.entries.map { it.id }.toSet())
        assertEquals(1, l1List.entries.count { !it.active })
        assertTrue(l1List.entries.any { it.kind == HerMemoryLayerEntryKind.EVENT && it.content == event.summary })
        assertTrue(l1List.entries.none { it.content == "群聊隔离秘密内容" })

        val l0List = buildHerMemoryLayerList(state, access, HER_MEMORY_LAYER_L0, reflex, now)
        assertEquals(setOf(HerMemoryLayerEntryKind.REFLEX, HerMemoryLayerEntryKind.CONTEXT), l0List.entries.map { it.kind }.toSet())
        assertTrue(l0List.entries.any { it.content == "临时召回：用户喜欢安静海边" })
        assertTrue(l0List.entries.any { it.content == "今天想聊聊海边" })
        assertTrue(l0List.runtimeRule.contains("不写入 State"))
        assertTrue(l0List.entries.none { it.content.contains("群聊隔离") })

        val detail = buildHerMemoryDetailUi(state, access, l2.id, now)
        assertNotNull(detail)
        assertEquals(HER_MEMORY_LAYER_L2, detail!!.memory.layer)
        assertEquals("用户偏好安静的户外活动", detail.memory.content)
        assertEquals("观察记忆", detail.layer?.title)
        assertEquals("已确认", detail.statusLabel)
        assertNotNull(buildHerMemoryDetailUi(state, access, l3.id, now))
        assertNull(buildHerMemoryDetailUi(state, access, "m-group-secret", now))
        assertNull(buildHerMemoryDetailUi(state, access, "missing-memory", now))

        // Honest empty state: a fresh local State has no memories/events/context/reflex.
        val emptyBase = baseState()
        val emptyAccess = localAccess(emptyBase)
        val emptyCards = buildHerMemoryLayerCards(emptyBase, emptyAccess, emptyList(), now)
        assertTrue(emptyCards.all { it.count == 0 && it.empty })
        assertTrue(emptyCards.first { it.layer.id == HER_MEMORY_LAYER_L3 }.statusLabel.contains("当前为空"))
        val emptyLists = HerMemoryLayers.map {
            buildHerMemoryLayerList(emptyBase, emptyAccess, it.id, emptyList(), now)
        }
        assertTrue(emptyLists.all { it.entries.isEmpty() && it.emptyMessage.isNotBlank() })
        assertEquals(4, emptyLists.map { it.emptyMessage }.distinct().size)
        assertTrue(emptyLists.none { it.emptyMessage.contains("尚未接入") || it.emptyMessage.contains("规划中") })
        PrologueHerMemoryReflex.clear()
    }

    @Test
    fun `missing write or read grants and wrong scope are denied without leaking content`() = runTest {
        PrologueHerMemoryReflex.clear()
        val base = baseState()
        val scope = privateScope(base)
        val state = base.copy(
            memories = listOf(
                HerMemory(id = "secret", content = "不可泄露的秘密记忆", scopeId = scope.id, layer = HER_MEMORY_LAYER_L1)
            )
        )
        val valid = localAccess(state)
        val noRead = valid.copy(grants = valid.grants.map {
            it.copy(capabilities = it.capabilities - HER_SCOPE_CAPABILITY_READ)
        })
        val missingScope = valid.copy(scopeId = "missing-scope")
        listOf<HerAccessContext?>(null, noRead, missingScope).forEach { deniedAccess ->
            val cards = buildHerMemoryLayerCards(state, deniedAccess, emptyList(), 10L)
            assertTrue(cards.all { it.denied && it.count == 0 && it.empty })
            assertTrue(cards.all { it.statusLabel == HER_MEMORY_LAYER_STATUS_DENIED })
            HerMemoryLayers.forEach { layer ->
                val list = buildHerMemoryLayerList(state, deniedAccess, layer.id, emptyList(), 10L)
                assertTrue(list.denied)
                assertTrue(list.entries.isEmpty())
                assertTrue(list.emptyMessage.contains("权限"))
                assertTrue(list.entries.none { it.content.contains("秘密") })
            }
            assertNull(buildHerMemoryDetailUi(state, deniedAccess, "secret", 10L))
        }
    }

    @Test
    fun `L2 and L3 evidence trace uses recorded proposals and independent experiences only`() = runTest {
        val base = baseState()
        val scope = privateScope(base)
        val channel = localChannel(base)
        val access = localAccess(base)
        val evidenceA = HerMemory(
            id = "ev-a", content = "第一次：用户说喜欢清晨散步", layer = HER_MEMORY_LAYER_L1,
            scopeId = scope.id, lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE, sourceMessageIds = listOf("m-a"),
            createdAt = 1L, updatedAt = 2L
        )
        val evidenceB = HerMemory(
            id = "ev-b", content = "第二次：用户说清晨散步很放松", layer = HER_MEMORY_LAYER_L1,
            scopeId = scope.id, lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE, sourceMessageIds = listOf("m-b"),
            createdAt = 3L, updatedAt = 4L
        )
        val l2 = HerMemory(
            id = "observe", content = "用户偏好清晨户外散步", layer = HER_MEMORY_LAYER_L2,
            scopeId = scope.id, lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE, userConfirmed = true,
            proposalId = "prop-l2", sourceMessageIds = listOf("m-a", "m-b"),
            confidence = 0.85f, createdAt = 5L, updatedAt = 6L
        )
        val l3 = HerMemory(
            id = "core", content = "用户重视规律而平静的生活方式", layer = HER_MEMORY_LAYER_L3,
            scopeId = scope.id, lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE, userConfirmed = true,
            proposalId = "prop-l3", sourceMessageIds = listOf("m-a", "m-b", "m-c"),
            confidence = 0.9f, createdAt = 7L, updatedAt = 8L
        )
        val acceptedL2 = HerMemoryProposal(
            id = "prop-l2", scopeId = scope.id, targetType = HER_MEMORY_TARGET_MEMORY,
            operation = HER_MEMORY_PROPOSAL_OP_CREATE, layer = HER_MEMORY_LAYER_L2,
            kind = "preference", content = l2.content,
            governanceStatus = HER_MEMORY_PROPOSAL_STATUS_ACCEPTED,
            evidenceMemoryIds = listOf("ev-a", "ev-b", "missing-evidence"),
            sourceMessageIds = listOf("m-a", "m-b"),
            evidenceSummary = "两次独立经历支持", createdAt = 4L, decidedAt = 5L
        )
        val acceptedL3 = HerMemoryProposal(
            id = "prop-l3", scopeId = scope.id, targetMemoryId = "core",
            operation = HER_MEMORY_PROPOSAL_OP_TIER, layer = HER_MEMORY_LAYER_L3,
            content = l3.content, governanceStatus = HER_MEMORY_PROPOSAL_STATUS_ACCEPTED,
            sourceMessageIds = listOf("m-c"), evidenceSummary = "L2 晋升 L3", createdAt = 6L, decidedAt = 7L
        )
        val evidenceMessage = HerMemoryEvidence(
            id = "evidence-1", sourceId = "m-a", scopeId = scope.id, channelId = channel.id,
            conversationId = channel.id, role = "user", occurredAt = 1_000L,
            excerpt = "用户：我喜欢清晨散步", memoryIds = listOf("observe"),
            createdAt = 2_000L
        )
        val state = base.copy(
            memories = listOf(evidenceA, evidenceB, l2, l3),
            memoryProposals = listOf(acceptedL2, acceptedL3),
            memoryEvidences = listOf(evidenceMessage),
            memoryRevisions = listOf(
                HerMemoryRevision(
                    id = "rev-1", memoryId = l2.id, scopeId = scope.id,
                    action = HER_MEMORY_REVISION_ACTION_TIER, content = l2.content,
                    proposalId = acceptedL3.id, reason = "tier promoted", createdAt = 8L,
                    actor = "planner", revisionSeq = 2
                )
            )
        )
        val detail = buildHerMemoryDetailUi(state, access, l2.id, 10L)!!
        val trace = detail.evidence
        assertTrue(trace.available)
        assertEquals(listOf("prop-l2"), trace.proposals.map { it.id })
        assertEquals(listOf("ev-a", "ev-b"), trace.evidenceMemories.map { it.id })
        assertEquals(1, trace.missingEvidenceMemoryCount)
        assertEquals(listOf("evidence-1"), trace.evidenceMessages.map { it.id })
        assertEquals("两次独立经历支持", trace.proposals.single().evidenceSummary)
        assertEquals(1, detail.revisions.size)
        assertEquals(HER_MEMORY_REVISION_ACTION_TIER, detail.revisions.single().action)

        val coreDetail = buildHerMemoryDetailUi(state, access, l3.id, 10L)!!
        assertEquals(listOf("prop-l3"), coreDetail.evidence.proposals.map { it.id })
        assertEquals("L2 晋升 L3", coreDetail.evidence.proposals.single().evidenceSummary)
        // No fabricated evidence when none exists.
        val bare = HerMemory(
            id = "bare-l3", content = "无记录证据的观察", layer = HER_MEMORY_LAYER_L3,
            scopeId = scope.id, lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE, userConfirmed = true
        )
        val bareState = base.copy(memories = listOf(bare))
        val bareTrace = buildHerMemoryEvidenceTrace(bareState, access, bare, 10L)
        assertTrue(bareTrace.available)
        assertTrue(bareTrace.proposals.isEmpty())
        assertTrue(bareTrace.evidenceMemories.isEmpty())
        assertTrue(bareTrace.evidenceMessages.isEmpty())
        assertTrue(bareTrace.reason.contains("未记录"))
    }

    @Test
    fun `real add update revoke erase mutations refresh layer counts lists and details immediately`() = runTest {
        val base = baseState()
        val storage = LayersFakeStateStorage(base)
        val coordinator = PrologueHerStateCoordinator(storage)
        val access = localAccess(base)
        val manager = PrologueHerMemoryManager(coordinator)
        val now = 1_000L

        var state = (coordinator.snapshot() as HerStateReadResult.Success).state
        assertEquals(0, buildHerMemoryLayerList(state, access, HER_MEMORY_LAYER_L1, emptyList(), now).count)

        val added = manager.addMemory(access, "用户喜欢喝乌龙茶", "preference", 4, confirmed = true, now = 200L)
        assertTrue(added is HerStateCommitResult.Committed)
        state = (added as HerStateCommitResult.Committed).state
        val memory = state.memories.single()
        var l1 = buildHerMemoryLayerList(state, access, HER_MEMORY_LAYER_L1, emptyList(), now)
        assertEquals(1, l1.count)
        assertEquals("用户喜欢喝乌龙茶", l1.entries.single().content)
        assertTrue(l1.entries.single().active)
        assertEquals(HER_MEMORY_LIFECYCLE_ACTIVE, memory.lifecycle)
        assertNotNull(buildHerMemoryDetailUi(state, access, memory.id, now))

        val updated = manager.updateMemory(access, memory.id, "用户喜欢喝清香乌龙茶", "preference", 5, confirmed = true, now = 300L)
        assertTrue(updated is HerStateCommitResult.Committed)
        state = (updated as HerStateCommitResult.Committed).state
        l1 = buildHerMemoryLayerList(state, access, HER_MEMORY_LAYER_L1, emptyList(), now)
        assertEquals(1, l1.count)
        assertEquals("用户喜欢喝清香乌龙茶", l1.entries.single().content)
        assertTrue(l1.entries.single().metaLabel.contains("重要度 5/5"))
        val updatedDetail = buildHerMemoryDetailUi(state, access, memory.id, now)!!
        assertEquals("用户喜欢喝清香乌龙茶", updatedDetail.memory.content)
        assertTrue(updatedDetail.revisions.any { it.action == HER_MEMORY_REVISION_ACTION_UPDATE })
        assertFalse(buildHerMemoryLayerList(state, access, HER_MEMORY_LAYER_L1, emptyList(), now)
            .entries.any { it.content.contains("喝乌龙茶") && !it.content.contains("清香") })

        // Real tier promotion via Coordinator proposal governance: L2 -> L3.
        val scope = privateScope(state)
        val channel = localChannel(state)
        val l2Target = HerMemory(
            id = "tier-target", content = "用户长期偏爱有香气但不甜的茶", layer = HER_MEMORY_LAYER_L2,
            kind = "preference", scopeId = scope.id, lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE,
            userConfirmed = true, confidence = 0.86f, sourceNature = HER_MEMORY_SOURCE_SYSTEM_OBSERVATION,
            sourceMessageIds = listOf("src-1", "src-2", "src-3"), sourceMessageId = "src-1",
            sourceChannelId = channel.id, sourceConversationId = channel.id,
            createdAt = 400L, updatedAt = 400L
        )
        val promotedState = state.copy(
            memories = state.memories + l2Target,
            memoryEvidences = state.memoryEvidences + listOf(
                HerMemoryEvidence(
                    id = "ev-src-1", sourceId = "src-1", scopeId = scope.id, channelId = channel.id,
                    conversationId = channel.id, role = "user", occurredAt = 410L,
                    contentHash = "hash-1", excerpt = "来源一", createdAt = 410L
                ),
                HerMemoryEvidence(
                    id = "ev-src-2", sourceId = "src-2", scopeId = scope.id, channelId = channel.id,
                    conversationId = channel.id, role = "user", occurredAt = 420L,
                    contentHash = "hash-2", excerpt = "来源二", createdAt = 420L
                ),
                HerMemoryEvidence(
                    id = "ev-src-3", sourceId = "src-3", scopeId = scope.id, channelId = channel.id,
                    conversationId = channel.id, role = "user", occurredAt = 430L,
                    contentHash = "hash-3", excerpt = "来源三", createdAt = 430L
                )
            )
        )
        val tierStorage = LayersFakeStateStorage(promotedState)
        val tierCoordinator = PrologueHerStateCoordinator(tierStorage)
        val tierAccess = localAccess(promotedState)
        val tierProposal = HerMemoryProposal(
            scopeId = scope.id,
            idempotencyKey = "tier-l2-to-l3",
            operation = HER_MEMORY_PROPOSAL_OP_TIER,
            layer = HER_MEMORY_LAYER_L3,
            targetType = HER_MEMORY_TARGET_MEMORY,
            targetMemoryId = l2Target.id,
            baseMemoryVersion = l2Target.memoryVersion,
            content = l2Target.content,
            sourceNature = HER_MEMORY_SOURCE_SYSTEM_OBSERVATION,
            sourceMessageIds = listOf("src-1", "src-2", "src-3"),
            confidence = 0.86f
        )
        val submitted = tierCoordinator.submitMemoryProposal(tierAccess, tierProposal, 500L)
        assertTrue("submit failed: $submitted", submitted is HerStateCommitResult.Committed)
        val pending = (submitted as HerStateCommitResult.Committed).state.memoryProposals.single()
        assertEquals(HER_MEMORY_PROPOSAL_STATUS_PENDING, pending.governanceStatus)
        val decided = tierCoordinator.decideMemoryProposal(tierAccess, pending.id, accept = true, reason = "reviewed", now = 510L)
        assertTrue("decide failed: $decided", decided is HerStateCommitResult.Committed)
        val afterPromotion = (decided as HerStateCommitResult.Committed).state
        assertEquals(HER_MEMORY_LAYER_L3, afterPromotion.memories.first { it.id == l2Target.id }.layer)
        assertEquals(1, buildHerMemoryLayerList(afterPromotion, tierAccess, HER_MEMORY_LAYER_L3, emptyList(), now).count)
        assertEquals(0, buildHerMemoryLayerList(afterPromotion, tierAccess, HER_MEMORY_LAYER_L2, emptyList(), now).count)
        assertEquals(HER_MEMORY_LAYER_L3, buildHerMemoryDetailUi(afterPromotion, tierAccess, l2Target.id, now)!!.memory.layer)

        // Revoke reflects immediately (active-ish count drops, history remains, detail shows revoked).
        val revoked = tierCoordinator.revokeMemory(tierAccess, l2Target.id, "user revoked", 600L)
        assertTrue(revoked is HerStateCommitResult.Committed)
        val afterRevoke = (revoked as HerStateCommitResult.Committed).state
        val l3AfterRevoke = buildHerMemoryLayerList(afterRevoke, tierAccess, HER_MEMORY_LAYER_L3, emptyList(), now)
        assertEquals(0, l3AfterRevoke.count)
        assertEquals(1, l3AfterRevoke.historyCount)
        assertEquals("已撤销", l3AfterRevoke.entries.single().statusLabel)
        assertEquals("已撤销", buildHerMemoryDetailUi(afterRevoke, tierAccess, l2Target.id, now)!!.statusLabel)

        // Delete (hard erasure) removes memory, list, detail, revisions and evidences.
        val erased = tierCoordinator.eraseMemory(tierAccess, l2Target.id, now = 700L)
        assertTrue(erased is HerStateCommitResult.Committed)
        val afterErase = (erased as HerStateCommitResult.Committed).state
        assertTrue(tierStorage.eraseDerivedCalls >= 1)
        assertTrue(afterErase.memories.none { it.id == l2Target.id })
        assertTrue(buildHerMemoryLayerList(afterErase, tierAccess, HER_MEMORY_LAYER_L3, emptyList(), now).entries
            .none { it.id == l2Target.id })
        assertNull(buildHerMemoryDetailUi(afterErase, tierAccess, l2Target.id, now))
        assertTrue(afterErase.memoryEvidences.none {
            it.sourceId == "src-1" || it.sourceId == "src-2" || it.sourceId == "src-3"
        })
        assertTrue(afterErase.memoryRevisions.none { it.memoryId == l2Target.id })
    }
    @Test
    fun `pending rejected cancelled proposal states and large layer lists stay accurate and bounded`() = runTest {
        val base = baseState()
        val scope = privateScope(base)
        val pending = HerMemoryProposal(
            id = "p-pending", scopeId = scope.id, layer = HER_MEMORY_LAYER_L1,
            targetMemoryId = "m-observe",
            operation = HER_MEMORY_PROPOSAL_OP_CREATE, content = "待审核内容",
            governanceStatus = HER_MEMORY_PROPOSAL_STATUS_PENDING,
            createdAt = 100L
        )
        val rejected = HerMemoryProposal(
            id = "p-rejected", scopeId = scope.id, layer = HER_MEMORY_LAYER_L2,
            targetMemoryId = "m-observe",
            operation = HER_MEMORY_PROPOSAL_OP_CREATE, content = "被拒绝的观察",
            governanceStatus = HER_MEMORY_PROPOSAL_STATUS_REJECTED,
            rejectionReason = "proposal_l2_insufficient_evidence_memories",
            createdAt = 200L, decidedAt = 210L
        )
        val cancelled = HerMemoryProposal(
            id = "p-cancelled", scopeId = scope.id, layer = HER_MEMORY_LAYER_L1,
            operation = HER_MEMORY_PROPOSAL_OP_UPDATE, targetMemoryId = "m-observe",
            content = "取消的更新", governanceStatus = HER_MEMORY_PROPOSAL_STATUS_CANCELLED,
            createdAt = 300L
        )
        val observe = HerMemory(
            id = "m-observe", content = "用户喜欢散步", layer = HER_MEMORY_LAYER_L2,
            scopeId = scope.id, lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE, userConfirmed = true
        )
        val state = base.copy(
            memories = listOf(observe),
            memoryProposals = listOf(pending, rejected, cancelled)
        )
        val access = localAccess(state)
        val detail = buildHerMemoryDetailUi(state, access, observe.id, now = 1_000L)!!
        assertEquals(
            setOf("待审核", "已拒绝", "已取消"),
            detail.relatedProposals.map { herMemoryProposalStatusLabel(it.governanceStatus) }.toSet()
        )
        assertEquals("已拒绝", herMemoryProposalStatusLabel(rejected.governanceStatus))
        assertEquals("待审核", herMemoryProposalStatusLabel(pending.governanceStatus))
        assertTrue(rejected.rejectionReason.contains("insufficient"))
        assertTrue(detail.relatedProposals.any { it.id == "p-rejected" && it.rejectionReason.isNotBlank() })

        val largeMemories = (0 until 600).map { index ->
            HerMemory(
                id = "bulk-$index",
                content = "记忆条目 $index 关于第 ${index % 7} 个主题",
                kind = if (index % 2 == 0) "fact" else "preference",
                layer = when (index % 3) {
                    0 -> HER_MEMORY_LAYER_L1
                    1 -> HER_MEMORY_LAYER_L2
                    else -> HER_MEMORY_LAYER_L3
                },
                scopeId = scope.id,
                lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE,
                userConfirmed = index % 5 != 0,
                importance = (index % 5) + 1,
                confidence = 0.75f,
                updatedAt = index.toLong()
            )
        }
        val largeState = base.copy(memories = largeMemories)
        val largeAccess = localAccess(largeState)
        val startedNs = System.nanoTime()
        val cards = buildHerMemoryLayerCards(largeState, largeAccess, emptyList(), now = 10_000L)
        val l1 = buildHerMemoryLayerList(largeState, largeAccess, HER_MEMORY_LAYER_L1, emptyList(), now = 10_000L)
        val l2 = buildHerMemoryLayerList(largeState, largeAccess, HER_MEMORY_LAYER_L2, emptyList(), now = 10_000L)
        val l3 = buildHerMemoryLayerList(largeState, largeAccess, HER_MEMORY_LAYER_L3, emptyList(), now = 10_000L)
        val elapsedMs = (System.nanoTime() - startedNs) / 1_000_000L
        val totalCount = l1.entries.size + l2.entries.size + l3.entries.size
        assertEquals(600, totalCount)
        assertEquals(600, cards.sumOf { it.count })
        assertTrue("large list adapter took ${elapsedMs}ms", elapsedMs < 5_000L)
        assertTrue(l1.entries.first().content.startsWith("记忆条目"))
    }

}

