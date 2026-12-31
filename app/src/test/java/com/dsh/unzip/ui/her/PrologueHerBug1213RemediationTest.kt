package com.dsh.unzip.ui.her

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class Bug1213Storage(var state: HerState) : HerStateStorage {
    override suspend fun load(): HerStateReadResult = HerStateReadResult.Success(state)
    override suspend fun save(state: HerState): Result<Unit> {
        this.state = state
        return Result.success(Unit)
    }
    override suspend fun backup(prefix: String): Result<Unit> = Result.success(Unit)
    override suspend fun purgeBackups(): Result<Unit> = Result.success(Unit)
    override suspend fun eraseDerived(
        tombstone: HerMemoryErasureTombstone,
        committedState: HerState
    ): Result<Unit> = Result.success(Unit)
}

class PrologueHerBug1213RemediationTest {
    private fun bootstrap(): HerState =
        PrologueHerIdentityBootstrap.ensureLocalIdentity(HerState())

    private suspend fun latest(coordinator: PrologueHerStateCoordinator): HerState =
        (coordinator.snapshot() as HerStateReadResult.Success).state

    private suspend fun localAccess(state: HerState, coordinator: PrologueHerStateCoordinator): HerAccessContext =
        (PrologueHerScopeResolver(coordinator).resolve(
            state.characterInstanceId, HER_CHANNEL_LOCAL, HER_LOCAL_EXTERNAL_ID
        ) as HerScopeResolution.Granted).access

    private fun groupAccess(state: HerState, coordinator: PrologueHerStateCoordinator, groupId: String): HerAccessContext =
        (resolveScopeInState(state, state.characterInstanceId, HER_CHANNEL_QQ_GROUP, groupId)
            as HerScopeResolution.Granted).access

    @Test
    fun `private turn gate serializes concurrent generations without timing delays`() = runTest {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val secondStarted = CompletableDeferred<Unit>()
        val first = async {
            PrologueHerPrivateTurnGate.withTurn("private-scope") {
                entered.complete(Unit)
                release.await()
            }
        }
        entered.await()
        val second = launch {
            PrologueHerPrivateTurnGate.withTurn("private-scope") { secondStarted.complete(Unit) }
        }
        assertFalse(secondStarted.isCompleted)
        release.complete(Unit)
        first.await()
        second.join()
        assertTrue(secondStarted.isCompleted)
    }

    @Test
    fun `explicit private statement auto activates and UI reports effective confirmation without forging manual flag`() = runTest {
        val storage = Bug1213Storage(bootstrap())
        val coordinator = PrologueHerStateCoordinator(storage)
        val state = latest(coordinator)
        val access = localAccess(state, coordinator)
        val scopeId = access.scopeId.orEmpty()
        val channelId = access.channelId
        assertTrue(coordinator.updateWithAccess(access, reason = "test-seed") { current, _ ->
            current.copy(messages = current.messages + HerChatMessage(
                id = "user-explicit",
                role = "user",
                content = "我喜欢喝无糖乌龙茶",
                scopeId = scopeId,
                channelId = channelId,
                conversationId = channelId,
                createdAt = 100L
            ))
        } is HerStateCommitResult.Committed)
        val manager = PrologueHerMemoryManager(coordinator) { _, _, _, _, _ ->
            """{"memories":[{"kind":"preference","content":"用户喜欢喝无糖乌龙茶","importance":3,"nature":"user_statement","sourceMessageIds":["user-explicit"]}],"events":[]}"""
        }
        val outcome = manager.extract(access, "key", force = true)
        assertTrue(outcome.committed)
        val saved = latest(coordinator)
        val memory = saved.memories.single()
        assertEquals(HER_SCOPE_TYPE_PRIVATE, saved.identity.scopes.first { it.id == memory.scopeId }.type)
        assertEquals(HER_MEMORY_LIFECYCLE_ACTIVE, memory.lifecycle)
        assertEquals(HER_MEMORY_SOURCE_USER_STATEMENT, memory.sourceNature)
        assertFalse("manual user confirmation must not be forged", memory.userConfirmed)
        assertTrue(memory.isAutoConfirmedReliable(1_000L))
        assertTrue(memory.isEffectivelyConfirmed(1_000L))
        assertEquals("已确认（自动）", herMemoryStatusLabel(memory))
        assertEquals(listOf(memory.id), filterHerMemories(saved.memories, "", HER_MEMORY_FILTER_ALL, HER_MEMORY_FILTER_CONFIRMED).map { it.id })
        assertTrue(filterHerMemories(saved.memories, "", HER_MEMORY_FILTER_ALL, HER_MEMORY_FILTER_PENDING).isEmpty())
        assertEquals(1, herMemoryStats(saved.memories).confirmed)
        val recall = PrologueHerRetrieval.recall(saved, access, "无糖乌龙茶", null)
        assertTrue(recall.memories.any { it.id == memory.id })

        // Clearing chat invalidates the source, but the still-active/recalled fact
        // must not flip back to "pending" in the UI/filter.
        assertTrue(coordinator.updateWithAccess(access, reason = "test-clear") { current, currentAccess ->
            current.clearContextMessages(currentAccess)
        } is HerStateCommitResult.Committed)
        val afterClear = latest(coordinator).memories.single()
        assertTrue(afterClear.isEffectivelyConfirmed(1500L))
        assertTrue(filterHerMemories(listOf(afterClear), "", HER_MEMORY_FILTER_ALL, HER_MEMORY_FILTER_CONFIRMED)
            .any { it.id == afterClear.id })
        val degradedSource = afterClear.copy(provenanceStatus = HER_PROVENANCE_UNAVAILABLE)
        assertTrue(degradedSource.isEffectivelyConfirmed(1500L))
        assertEquals("已确认（自动）", herMemoryStatusLabel(degradedSource))

        // Manual confirmation remains an explicit, distinct action.
        val confirmed = coordinator.confirmMemory(access, memory.id, true, 2000L)
        assertTrue(confirmed is HerStateCommitResult.Committed)
        val manual = (confirmed as HerStateCommitResult.Committed).state.memories.single()
        assertTrue(manual.userConfirmed)
        assertEquals("用户确认", manual.confirmationSourceLabel())
    }

    @Test
    fun `model inference stays pending and is not treated as an auto confirmed fact`() = runTest {
        val storage = Bug1213Storage(bootstrap())
        val coordinator = PrologueHerStateCoordinator(storage)
        val state = latest(coordinator)
        val access = localAccess(state, coordinator)
        val scopeId = access.scopeId.orEmpty()
        assertTrue(coordinator.updateWithAccess(access, reason = "test-seed") { current, _ ->
            current.copy(messages = current.messages + HerChatMessage(
                id = "inferred-source", role = "user", content = "今天有点累", scopeId = scopeId,
                channelId = access.channelId, conversationId = access.channelId, createdAt = 10L
            ))
        } is HerStateCommitResult.Committed)
        val manager = PrologueHerMemoryManager(coordinator) { _, _, _, _, _ ->
            """{"memories":[{"kind":"fact","content":"用户可能压力很大","importance":3,"uncertain":false,"sourceMessageIds":["inferred-source"]}],"events":[]}"""
        }
        assertTrue(manager.extract(access, "key", force = true).committed)
        val memory = latest(coordinator).memories.single()
        assertEquals(HER_MEMORY_LIFECYCLE_CANDIDATE, memory.lifecycle)
        assertEquals(HER_MEMORY_SOURCE_MODEL_INFERENCE, memory.sourceNature)
        assertFalse(memory.isEffectivelyConfirmed(1000L))
        assertEquals("候选", herMemoryStatusLabel(memory))
        assertTrue(filterHerMemories(listOf(memory), "", HER_MEMORY_FILTER_ALL, HER_MEMORY_FILTER_CONFIRMED).isEmpty())
    }

    @Test
    fun `group gets isolated persistent scope messages memory member attribution and dynamic state`() = runTest {
        val storage = Bug1213Storage(bootstrap())
        val coordinator = PrologueHerStateCoordinator(storage)
        var state = latest(coordinator)
        val local = localAccess(state, coordinator)
        val privateScope = state.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        val localChannel = state.identity.channels.first { it.channelType == HER_CHANNEL_LOCAL }
        assertTrue(coordinator.updateWithAccess(local, reason = "test-private-seed") { current, _ ->
            current.copy(messages = current.messages + HerChatMessage(
                id = "private-secret",
                role = "user",
                content = "private-only-secret",
                scopeId = privateScope.id,
                channelId = localChannel.id,
                conversationId = localChannel.id,
                createdAt = 50L
            ))
        } is HerStateCommitResult.Committed)
        assertTrue(coordinator.ensureQqGroupIdentity(local, "group-alpha", 100L) is HerStateCommitResult.Committed)
        assertTrue(coordinator.ensureQqGroupIdentity(local, "group-alpha", 101L) is HerStateCommitResult.Committed)
        state = latest(coordinator)
        val groupScopes = state.identity.scopes.filter { it.type == HER_SCOPE_TYPE_GROUP && it.externalGroupId == "group-alpha" }
        assertEquals(1, groupScopes.size)
        val groupScope = groupScopes.single()
        assertTrue(groupScope.ownerUserId == null)
        val groupChannels = state.identity.channels.filter { it.channelType == HER_CHANNEL_QQ_GROUP && it.externalAccountId == "group-alpha" }
        assertEquals(1, groupChannels.size)
        val groupChannel = groupChannels.single()
        assertTrue(state.identity.bindings.any {
            it.channelId == groupChannel.id && it.scopeId == groupScope.id && it.bindingStatus == HER_BINDING_ACTIVE && it.userId == null
        })
        val group = groupAccess(state, coordinator, "group-alpha")
        assertEquals(groupScope.id, group.scopeId)
        assertTrue(state.isGroupAccess(group))
        assertTrue(coordinator.updateWithAccess(group, reason = "test-group-seed") { current, _ ->
            current.copy(messages = current.messages + listOf(
                HerChatMessage(
                    id = "group-member-1", role = "user", content = "群成员都说喜欢猫",
                    source = "group", scopeId = groupScope.id, channelId = groupChannel.id,
                    conversationId = groupChannel.id, senderId = "member-1", senderName = "Alice", createdAt = 200L
                ),
                HerChatMessage(
                    id = "group-assistant-1", role = "assistant", content = "我也喜欢猫",
                    source = "group", scopeId = groupScope.id, channelId = groupChannel.id,
                    conversationId = groupChannel.id, createdAt = 201L
                )
            ))
        } is HerStateCommitResult.Committed)
        state = latest(coordinator)
        val privateExtraction = PrologueHerScopePrompt.extractionInput(state, local, true, "")
        assertFalse(privateExtraction.transcript.contains("群成员都说喜欢猫"))
        assertTrue(privateExtraction.transcript.contains("private-only-secret"))
        val groupExtraction = PrologueHerScopePrompt.extractionInput(state, group, true, "")
        assertTrue(groupExtraction.isGroupScope)
        assertTrue(groupExtraction.transcript.contains("群成员(Alice)"))
        assertFalse(groupExtraction.transcript.contains("private-only-secret"))

        val manager = PrologueHerMemoryManager(coordinator) { _, _, _, _, _ ->
            """{"memories":[{"kind":"fact","content":"群成员喜欢猫","importance":3,"nature":"user_statement","sourceMessageIds":["group-member-1"]}],"events":[{"summary":"群聊讨论猫","importance":2,"nature":"supported","sourceMessageIds":["group-member-1"]}]}"""
        }
        assertTrue(manager.extract(group, "key", force = true).committed)
        state = latest(coordinator)
        val groupMemory = state.memories.single { it.scopeId == groupScope.id }
        assertEquals(HER_MEMORY_LIFECYCLE_ACTIVE, groupMemory.lifecycle)
        assertEquals(HER_MEMORY_SOURCE_SOURCE_SUPPORTED, groupMemory.sourceNature)
        assertFalse(groupMemory.userConfirmed)
        assertEquals("member-1", groupMemory.sources.single().senderId)
        assertEquals("Alice", groupMemory.sources.single().senderName)
        assertEquals(groupChannel.id, groupMemory.sourceConversationId)
        val groupEvent = state.events.single { it.scopeId == groupScope.id }
        assertEquals(HER_MEMORY_LIFECYCLE_ACTIVE, groupEvent.lifecycle)
        val privateRecall = PrologueHerRetrieval.recall(state, local, "群成员喜欢猫", null)
        assertTrue(privateRecall.memories.none { it.id == groupMemory.id })
        val groupRecall = PrologueHerRetrieval.recall(state, group, "群成员喜欢猫", null)
        assertTrue(groupRecall.memories.any { it.id == groupMemory.id })

        // Group turn persistence: assistant message, outbox target and group dynamic state.
        val assistant = HerChatMessage(
            id = "group-assistant-2", role = "assistant", content = "记得，猫很可爱",
            source = "group", scopeId = groupScope.id, channelId = groupChannel.id,
            conversationId = groupChannel.id, createdAt = 300L
        )
        val outbox = HerQqOutboxRecord(
            idempotencyKey = "qq-group-reply:event-1", targetKind = HER_QQ_KIND_GROUP,
            targetId = "group-alpha", content = assistant.content, sourceEventId = "event-1"
        )
        val dynamic = HerDynamicState()
        val turn = coordinator.appendQqGroupTurnAndOutbox(group, "event-1", assistant, outbox) { current, _ ->
            current.copy(groupDynamicStates = current.groupDynamicStates.orEmpty() + (groupScope.id to dynamic))
        }
        assertTrue(turn is HerStateCommitResult.Committed)
        state = latest(coordinator)
        assertTrue(state.messages.any { it.id == assistant.id && it.scopeId == groupScope.id && it.channelId == groupChannel.id })
        val persistedOutbox = state.qqOutbox.single { it.idempotencyKey == "qq-group-reply:event-1" }
        assertEquals("group-alpha", persistedOutbox.targetId)
        assertEquals(assistant.id, persistedOutbox.localMessageId)
        assertNotNull(state.groupDynamicStates?.get(groupScope.id))
        assertFalse(state.privateVisibleMessages().any { it.scopeId == groupScope.id })
        assertTrue(state.privateVisibleMessages().any { it.id == "private-secret" })
        // Clear private history removes all private channels but never group history.
        val clearedPrivate = state.clearContextMessages(local)
        assertTrue(clearedPrivate.messages.none { it.scopeId == privateScope.id })
        assertTrue(clearedPrivate.messages.any { it.scopeId == groupScope.id })

        // Simulate a service/app restart with the same persisted encrypted-state storage.
        val restartedStorage = Bug1213Storage(storage.state)
        val restarted = PrologueHerStateCoordinator(restartedStorage)
        val restartedState = latest(restarted)
        val restartedGroup = groupAccess(restartedState, restarted, "group-alpha")
        assertEquals(groupScope.id, restartedGroup.scopeId)
        assertTrue(restartedState.contextMessages(restartedGroup).any { it.id == "group-member-1" && it.senderName == "Alice" })
        assertTrue(restartedState.memories.any { it.id == groupMemory.id && it.scopeId == groupScope.id })
        assertNotNull(restartedState.groupDynamicStates?.get(groupScope.id))
        assertFalse(restartedState.contextMessages(localAccess(restartedState, restarted)).any { it.scopeId == groupScope.id })
    }

    @Test
    fun `revoked group binding is never resurrected and group dynamic cannot cross scopes`() = runTest {
        val storage = Bug1213Storage(bootstrap())
        val coordinator = PrologueHerStateCoordinator(storage)
        var state = latest(coordinator)
        val local = localAccess(state, coordinator)
        assertTrue(coordinator.ensureQqGroupIdentity(local, "group-revoked", 10L) is HerStateCommitResult.Committed)
        assertTrue(coordinator.ensureQqGroupIdentity(local, "group-other", 11L) is HerStateCommitResult.Committed)
        state = latest(coordinator)
        val revokedScope = state.identity.scopes.first { it.type == HER_SCOPE_TYPE_GROUP && it.externalGroupId == "group-revoked" }
        val revokedChannel = state.identity.channels.first { it.channelType == HER_CHANNEL_QQ_GROUP && it.externalAccountId == "group-revoked" }
        val revokedBinding = state.identity.bindings.single { it.channelId == revokedChannel.id && it.scopeId == revokedScope.id }
        assertTrue(coordinator.revokeBinding(local, revokedBinding.id, "owner revoked group") is HerStateCommitResult.Committed)
        // A new inbound event must not auto-provision around an explicit owner revocation.
        coordinator.ensureQqGroupIdentity(local, "group-revoked", 20L)
        state = latest(coordinator)
        assertTrue(state.identity.bindings.none {
            it.channelId == revokedChannel.id && it.bindingStatus == HER_BINDING_ACTIVE
        })
        assertTrue(resolveScopeInState(state, state.characterInstanceId, HER_CHANNEL_QQ_GROUP, "group-revoked") !is HerScopeResolution.Granted)

        val other = groupAccess(state, coordinator, "group-other")
        val denied = coordinator.updateWithAccess(other, reason = "test-cross-group-dynamic") { current, _ ->
            current.copy(groupDynamicStates = current.groupDynamicStates.orEmpty() + (revokedScope.id to HerDynamicState()))
        }
        assertTrue(denied is HerStateCommitResult.PermissionDenied)
        assertFalse(latest(coordinator).groupDynamicStates.orEmpty().containsKey(revokedScope.id))
    }

    @Test
    fun `same timestamp user assistant pair keeps append order in shared private context`() = runTest {
        val storage = Bug1213Storage(bootstrap())
        val coordinator = PrologueHerStateCoordinator(storage)
        val state = latest(coordinator)
        val local = localAccess(state, coordinator)
        val scope = state.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        val channel = state.identity.channels.first { it.channelType == HER_CHANNEL_LOCAL }
        assertTrue(coordinator.updateWithAccess(local, reason = "test-pair") { current, _ ->
            current.copy(messages = current.messages + listOf(
                HerChatMessage(
                    id = "zz-user", role = "user", content = "你好", createdAt = 500L,
                    scopeId = scope.id, channelId = channel.id, conversationId = channel.id
                ),
                HerChatMessage(
                    id = "aa-assistant", role = "assistant", content = "你好呀", createdAt = 500L,
                    scopeId = scope.id, channelId = channel.id, conversationId = channel.id
                )
            ))
        } is HerStateCommitResult.Committed)
        val after = latest(coordinator)
        assertEquals(listOf("zz-user", "aa-assistant"), after.contextMessages(local).map { it.id })
        assertEquals(listOf("zz-user", "aa-assistant"), after.privateVisibleMessages().map { it.id })
    }
}
