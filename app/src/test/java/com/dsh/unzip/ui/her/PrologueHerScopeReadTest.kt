package com.dsh.unzip.ui.her

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrologueHerScopeReadTest {
    @Test
    fun `private recall excludes group memories and events`() = runTest {
        val base = addGroup(bootstrap(), "group-openid")
        val privateScope = base.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        val groupScope = base.identity.scopes.first { it.type == HER_SCOPE_TYPE_GROUP }
        val state = base.copy(
            memories = listOf(
                HerMemory(id = "private-memory", content = "private alpha", scopeId = privateScope.id),
                HerMemory(id = "group-memory", content = "private alpha", scopeId = groupScope.id)
            ),
            events = listOf(
                HerEvent(id = "private-event", summary = "private event", scopeId = privateScope.id),
                HerEvent(id = "group-event", summary = "private event", scopeId = groupScope.id)
            )
        )
        val coordinator = PrologueHerStateCoordinator(FakeStorage(state))
        val access = localAccess(coordinator, state)

        val recall = PrologueHerRetrieval.recall(state, access, "private alpha event")

        assertEquals(listOf("private-memory"), recall.memories.map { it.id })
        assertEquals(listOf("private-event"), recall.events.map { it.id })
    }

    @Test
    fun `group recall excludes private memories and events`() = runTest {
        val base = addGroup(bootstrap(), "group-openid")
        val privateScope = base.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        val groupScope = base.identity.scopes.first { it.type == HER_SCOPE_TYPE_GROUP }
        val state = base.copy(
            memories = listOf(
                HerMemory(id = "private-memory", content = "group alpha", scopeId = privateScope.id),
                HerMemory(id = "group-memory", content = "group alpha", scopeId = groupScope.id)
            ),
            events = listOf(
                HerEvent(id = "private-event", summary = "group event", scopeId = privateScope.id),
                HerEvent(id = "group-event", summary = "group event", scopeId = groupScope.id)
            )
        )
        val coordinator = PrologueHerStateCoordinator(FakeStorage(state))
        val access = groupAccess(coordinator, state, "group-openid")

        val recall = PrologueHerRetrieval.recall(state, access, "group alpha event")

        assertEquals(listOf("group-memory"), recall.memories.map { it.id })
        assertEquals(listOf("group-event"), recall.events.map { it.id })
    }

    @Test
    fun `normal sample selection only injects approved samples of authorized scope`() = runTest {
        val state = sampleState()
        val access = localAccess(
            PrologueHerStateCoordinator(FakeStorage(state)),
            state
        )

        val selected = PrologueHerRetrieval.selectSamples(
            state = state,
            access = access,
            query = "sample",
            decision = HerDecision(),
            queryVector = null
        )

        assertEquals(listOf("private-approved"), selected.map { it.id })
    }

    @Test
    fun `fixed sample mode still enforces review status and scope`() = runTest {
        val state = sampleState()
        val coordinator = PrologueHerStateCoordinator(FakeStorage(state))
        val access = localAccess(coordinator, state)
        val debug = HerDebugConfig(
            enabled = true,
            mode = HER_DEBUG_MODE_FIXED,
            fixedSampleIds = "private-approved,private-candidate,private-rejected,group-approved"
        )

        val selection = PrologueHerRetrieval.chooseSamples(
            state = state,
            access = access,
            query = "sample",
            decision = HerDecision(),
            queryVector = null,
            debug = debug
        )

        assertEquals(listOf("private-approved"), selection.injected.map { it.id })
        assertTrue("private-candidate" in selection.fixedMissing)
        assertTrue("private-rejected" in selection.fixedMissing)
        assertTrue("group-approved" in selection.fixedMissing)
        assertFalse(selection.candidates.any { it.sampleId == "group-approved" })
        assertTrue(selection.candidates.any { it.sampleId == "private-candidate" })
        assertTrue(selection.candidates.any { it.sampleId == "private-rejected" })
    }

    @Test
    fun `local short-term context excludes qq and other conversations`() = runTest {
        val state = contextState()
        val coordinator = PrologueHerStateCoordinator(FakeStorage(state))
        val local = localAccess(coordinator, state)
        val qq = qqAccess(coordinator, state, "openid-owner")

        assertEquals(listOf("local-message"), state.contextMessages(local).map { it.id })
        assertEquals(listOf("qq-message"), state.contextMessages(qq).map { it.id })
    }

    @Test
    fun `private generation inputs use only private scope records`() = runTest {
        val base = addGroup(bootstrap(), "group-openid")
        val privateScope = base.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        val groupScope = base.identity.scopes.first { it.type == HER_SCOPE_TYPE_GROUP }
        val state = base.copy(
            messages = listOf(
                HerChatMessage(id = "private-message", content = "private", scopeId = privateScope.id),
                HerChatMessage(id = "group-message", content = "group", scopeId = groupScope.id)
            ),
            memories = listOf(
                HerMemory(id = "private-memory", content = "private", scopeId = privateScope.id),
                HerMemory(id = "group-memory", content = "group", scopeId = groupScope.id)
            ),
            events = listOf(
                HerEvent(id = "private-event", summary = "private", scopeId = privateScope.id),
                HerEvent(id = "group-event", summary = "group", scopeId = groupScope.id)
            ),
            diaries = listOf(
                HerDiary(id = "private-diary", date = "2026-01-01", content = "private", scopeId = privateScope.id),
                HerDiary(id = "group-diary", date = "2026-01-01", content = "group", scopeId = groupScope.id)
            ),
            selfVersions = listOf(
                HerSelfVersion(id = "private-self", content = "private", scopeId = privateScope.id),
                HerSelfVersion(id = "group-self", content = "group", scopeId = groupScope.id)
            )
        )
        val access = localAccess(PrologueHerStateCoordinator(FakeStorage(state)), state)

        assertEquals(listOf("private-message"), state.scopedMessages(access).map { it.id })
        assertEquals(listOf("private-memory"), state.scopedMemories(access).map { it.id })
        assertEquals(listOf("private-event"), state.scopedEvents(access).map { it.id })
        assertEquals(listOf("private-diary"), state.scopedDiaries(access).map { it.id })
        assertEquals(listOf("private-self"), state.scopedSelfVersions(access).map { it.id })
    }

    @Test
    fun `group scope cannot call management APIs`() = runTest {
        val state = addGroup(bootstrap(), "group-openid")
        val storage = FakeStorage(state)
        val coordinator = PrologueHerStateCoordinator(storage)
        val access = groupAccess(coordinator, state, "group-openid")
        val groupBinding = state.identity.bindings.first {
            it.characterInstanceId == state.characterInstanceId &&
                state.identity.channels.first { channel -> channel.id == it.channelId }
                    .channelType == HER_CHANNEL_QQ_GROUP
        }

        val settings = coordinator.updateSettings(access, "test") { it }
        val persona = coordinator.updatePersona(access, "test") { it }
        val revoke = coordinator.revokeBinding(access, groupBinding.id, "test")
        val replace = coordinator.replace(
            access = access,
            reason = "test",
            newState = state
        )

        assertTrue(settings is HerStateCommitResult.PermissionDenied)
        assertTrue(persona is HerStateCommitResult.PermissionDenied)
        assertTrue(revoke is HerStateCommitResult.PermissionDenied)
        assertTrue(replace is HerStateCommitResult.PermissionDenied)
        assertEquals(state, storage.persistedState)
    }

    @Test
    fun `local owner management write succeeds`() = runTest {
        val state = bootstrap()
        val storage = FakeStorage(state)
        val coordinator = PrologueHerStateCoordinator(storage)
        val access = localAccess(coordinator, state)

        val result = coordinator.updateSettings(access, "test") {
            it.copy(debug = it.debug.copy(enabled = true))
        }

        assertTrue(result is HerStateCommitResult.Committed)
        assertTrue(storage.persistedState.settings.debug.enabled)
    }

    private fun bootstrap(): HerState =
        PrologueHerIdentityBootstrap.ensureLocalIdentity(HerState())

    private fun addGroup(state: HerState, groupId: String): HerState {
        val groupScope = HerScope(
            type = HER_SCOPE_TYPE_GROUP,
            characterInstanceId = state.characterInstanceId,
            externalGroupId = groupId
        )
        val channel = HerChannel(
            characterInstanceId = state.characterInstanceId,
            channelType = HER_CHANNEL_QQ_GROUP,
            externalAccountId = groupId
        )
        val binding = HerChannelBinding(
            channelId = channel.id,
            characterInstanceId = state.characterInstanceId,
            scopeId = groupScope.id,
            userId = null,
            bindingStatus = HER_BINDING_ACTIVE,
            verificationMethod = "group_whitelist",
            verifiedAt = 1L,
            verifiedBy = "local_owner",
            permissionVersion = 1L
        )
        return state.copy(
            identity = state.identity.copy(
                scopes = state.identity.scopes + groupScope,
                channels = state.identity.channels + channel,
                bindings = state.identity.bindings + binding
            )
        )
    }

    private fun addVerifiedQq(state: HerState, openId: String): HerState {
        val privateScope = state.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        val channel = HerChannel(
            characterInstanceId = state.characterInstanceId,
            channelType = HER_CHANNEL_QQ_PRIVATE,
            externalAccountId = openId
        )
        val binding = HerChannelBinding(
            channelId = channel.id,
            characterInstanceId = state.characterInstanceId,
            scopeId = privateScope.id,
            userId = state.identity.ownerUserId,
            bindingStatus = HER_BINDING_ACTIVE,
            verificationMethod = "pairing_code+local_owner_confirmation",
            codeVerifiedAt = 1L,
            verifiedAt = 1L,
            verifiedBy = "local_owner",
            permissionVersion = 1L
        )
        return state.copy(
            identity = state.identity.copy(
                channels = state.identity.channels + channel,
                bindings = state.identity.bindings + binding
            )
        )
    }

    private fun sampleState(): HerState {
        val state = addGroup(bootstrap(), "group-openid")
        val privateScope = state.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        val groupScope = state.identity.scopes.first { it.type == HER_SCOPE_TYPE_GROUP }
        fun sample(id: String, review: String, scopeId: String) = HerDialogueSample(
            id = id,
            userText = "sample question",
            herText = "sample answer",
            reviewStatus = review,
            scopeId = scopeId
        )
        return state.copy(
            dialogueSamples = listOf(
                sample("private-approved", "approved", privateScope.id),
                sample("private-candidate", "candidate", privateScope.id),
                sample("private-rejected", "rejected", privateScope.id),
                sample("group-approved", "approved", groupScope.id),
                sample("blank-approved", "approved", "")
            )
        )
    }

    private fun contextState(): HerState {
        val withQq = addVerifiedQq(bootstrap(), "openid-owner")
        val localChannel = withQq.identity.channels.first { it.channelType == HER_CHANNEL_LOCAL }
        val qqChannel = withQq.identity.channels.first { it.channelType == HER_CHANNEL_QQ_PRIVATE }
        val privateScope = withQq.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        return withQq.copy(
            messages = listOf(
                HerChatMessage(
                    id = "local-message",
                    content = "local",
                    scopeId = privateScope.id,
                    channelId = localChannel.id,
                    conversationId = localChannel.id
                ),
                HerChatMessage(
                    id = "qq-message",
                    content = "qq",
                    scopeId = privateScope.id,
                    channelId = qqChannel.id,
                    conversationId = qqChannel.id
                ),
                HerChatMessage(
                    id = "local-other-conversation",
                    content = "other",
                    scopeId = privateScope.id,
                    channelId = localChannel.id,
                    conversationId = "other-conversation"
                )
            )
        )
    }

    private suspend fun localAccess(
        coordinator: PrologueHerStateCoordinator,
        state: HerState
    ): HerAccessContext = (PrologueHerScopeResolver(coordinator).resolve(
        state.characterInstanceId,
        HER_CHANNEL_LOCAL,
        HER_LOCAL_EXTERNAL_ID
    ) as HerScopeResolution.Granted).access

    private suspend fun groupAccess(
        coordinator: PrologueHerStateCoordinator,
        state: HerState,
        groupId: String
    ): HerAccessContext = (PrologueHerScopeResolver(coordinator).resolve(
        state.characterInstanceId,
        HER_CHANNEL_QQ_GROUP,
        groupId
    ) as HerScopeResolution.Granted).access

    private suspend fun qqAccess(
        coordinator: PrologueHerStateCoordinator,
        state: HerState,
        openId: String
    ): HerAccessContext = (PrologueHerScopeResolver(coordinator).resolve(
        state.characterInstanceId,
        HER_CHANNEL_QQ_PRIVATE,
        openId
    ) as HerScopeResolution.Granted).access

    private class FakeStorage(initial: HerState) : HerStateStorage {
        private var state = initial
        var persistedState: HerState = initial
        override suspend fun load(): HerStateReadResult = HerStateReadResult.Success(state)
        override suspend fun save(state: HerState): Result<Unit> {
            this.persistedState = state
            this.state = state
            return Result.success(Unit)
        }
        override suspend fun backup(prefix: String): Result<Unit> = Result.success(Unit)
    }
}
