package com.dsh.unzip.ui.her

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrologueHerScopeReadTest {
    init {
        PrologueHerSampleEvidenceRuntime.signer = object : HerSampleEvidenceSigner {
            override fun sign(payload: ByteArray): ByteArray =
                java.security.MessageDigest.getInstance("SHA-256").digest(payload)
            override fun verify(payload: ByteArray, signature: ByteArray): Boolean =
                sign(payload).contentEquals(signature)
        }
    }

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

        val recall = PrologueHerRetrieval.recall(state, access, "private alpha event", queryVector = null)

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

        val recall = PrologueHerRetrieval.recall(state, access, "group alpha event", queryVector = null)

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
    fun `private short-term context is shared across local qq and conversations but excludes groups`() = runTest {
        val state = contextState()
        val coordinator = PrologueHerStateCoordinator(FakeStorage(state))
        val local = localAccess(coordinator, state)
        val qq = qqAccess(coordinator, state, "openid-owner")

        val expected = listOf("local-message", "qq-message", "local-other-conversation")
        assertEquals(expected, state.contextMessages(local).map { it.id })
        assertEquals(expected, state.contextMessages(qq).map { it.id })
        assertEquals(listOf("group-message"), state.contextMessages(groupAccess(coordinator, state, "group-openid")).map { it.id })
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
    fun `private prompt inputs exclude group material and keep real source message`() = runTest {
        val base = addGroup(bootstrap(), "group-openid")
        val privateScope = base.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        val groupScope = base.identity.scopes.first { it.type == HER_SCOPE_TYPE_GROUP }
        val state = base.copy(
            messages = listOf(
                HerChatMessage(id = "private-message", content = "private-diary-text", scopeId = privateScope.id),
                HerChatMessage(id = "group-message", content = "group-diary-text", scopeId = groupScope.id)
            ),
            memories = listOf(
                HerMemory(id = "private-memory", content = "private-memory-text", scopeId = privateScope.id),
                HerMemory(id = "group-memory", content = "group-memory-text", scopeId = groupScope.id)
            ),
            events = listOf(
                HerEvent(id = "private-event", summary = "private-event-text", scopeId = privateScope.id),
                HerEvent(id = "group-event", summary = "group-event-text", scopeId = groupScope.id)
            ),
            diaries = listOf(
                HerDiary(id = "private-diary", content = "private-old-diary", scopeId = privateScope.id),
                HerDiary(id = "group-diary", content = "group-old-diary", scopeId = groupScope.id)
            ),
            selfVersions = listOf(
                HerSelfVersion(id = "private-self", content = "private-self-text", scopeId = privateScope.id),
                HerSelfVersion(id = "group-self", content = "group-self-text", scopeId = groupScope.id)
            )
        )
        val access = localAccess(PrologueHerStateCoordinator(FakeStorage(state)), state)

        val diary = PrologueHerScopePrompt.diaryInput(state, access)
        val self = PrologueHerScopePrompt.selfInput(state, access)
        val extraction = PrologueHerScopePrompt.extractionInput(state, access, auto = false, query = "")
        val reflection = PrologueHerScopePrompt.reflectionInput(state, access)

        assertTrue("private-diary-text" in diary.transcript)
        assertFalse("group-diary-text" in diary.transcript)
        assertFalse("group-memory-text" in self.memoryLines)
        assertFalse("group-diary-text" in self.transcript)
        assertFalse("group-memory-text" in extraction.existing)
        assertFalse("group-event-text" in extraction.events)
        assertFalse("group-diary-text" in extraction.transcript)
        assertEquals(listOf("private-memory"), reflection.memories.map { it.id })
        assertEquals(listOf("private-event"), reflection.events.map { it.id })
    }

    @Test
    fun `new generation records persist in authorized private scope`() = runTest {
        val state = bootstrap()
        val storage = FakeStorage(state)
        val coordinator = PrologueHerStateCoordinator(storage)
        val access = localAccess(coordinator, state)
        val localChannel = state.identity.channels.first { it.channelType == HER_CHANNEL_LOCAL }
        val message = HerChatMessage(content = "new message")
        val memory = HerMemory(content = "new memory")
        val event = HerEvent(summary = "new event")
        val diary = HerDiary(content = "new diary")
        val reflection = HerReflection(content = "new reflection")
        val selfVersion = HerSelfVersion(content = "new self")

        val result = coordinator.updateWithAccess(access, reason = "generation") { current, _ ->
            current.copy(
                messages = current.messages + message,
                memories = current.memories + memory,
                events = current.events + event,
                diaries = current.diaries + diary,
                reflections = current.reflections + reflection,
                selfVersions = current.selfVersions + selfVersion
            )
        }

        assertTrue(result is HerStateCommitResult.Committed)
        val persisted = storage.persistedState
        assertEquals(access.scopeId, persisted.messages.first { it.id == message.id }.scopeId)
        assertEquals(localChannel.id, persisted.messages.first { it.id == message.id }.channelId)
        assertEquals(localChannel.id, persisted.messages.first { it.id == message.id }.conversationId)
        assertEquals(access.scopeId, persisted.memories.first { it.id == memory.id }.scopeId)
        assertEquals(access.scopeId, persisted.events.first { it.id == event.id }.scopeId)
        assertEquals(access.scopeId, persisted.diaries.first { it.id == diary.id }.scopeId)
        assertEquals(access.scopeId, persisted.reflections.first { it.id == reflection.id }.scopeId)
        assertEquals(access.scopeId, persisted.selfVersions.first { it.id == selfVersion.id }.scopeId)
    }

    @Test
    fun `private debug context is empty until authorized and excludes group`() = runTest {
        val state = contextState()
        val coordinator = PrologueHerStateCoordinator(FakeStorage(state))
        val local = localAccess(coordinator, state)

        val authorized = debugContextBefore(state, local)
        val unauthorized = debugContextBefore(state, null)

        assertEquals(listOf("local", "qq", "other"), authorized.map { it.content })
        assertTrue(unauthorized.isEmpty())
        assertTrue(state.messages.any { it.id == "group-message" })
    }

    @Test
    fun `revoked local access yields empty debug context`() = runTest {
        val state = contextState()
        val coordinator = PrologueHerStateCoordinator(FakeStorage(state))
        val local = localAccess(coordinator, state)
        val localBinding = state.identity.bindings.first {
            it.channelId == state.identity.channels.first { channel ->
                channel.channelType == HER_CHANNEL_LOCAL
            }.id
        }

        assertTrue(coordinator.revokeBinding(local, localBinding.id, "test") is HerStateCommitResult.Committed)
        val revoked = (coordinator.snapshot() as HerStateReadResult.Success).state
        assertTrue(debugContextBefore(revoked, local).isEmpty())
        assertTrue(debugContextBefore(revoked, null).isEmpty())
    }

    @Test
    fun `clear private conversation removes local and qq private messages but keeps group`() = runTest {
        val state = contextState()
        val storage = FakeStorage(state)
        val coordinator = PrologueHerStateCoordinator(storage)
        val local = localAccess(coordinator, state)

        val result = coordinator.updateWithAccess(local, reason = "clearMessages") { current, access ->
            current.clearContextMessages(access)
        }

        assertTrue(result is HerStateCommitResult.Committed)
        val ids = storage.persistedState.messages.map { it.id }.toSet()
        assertFalse("local-message" in ids)
        assertFalse("qq-message" in ids)
        assertFalse("local-other-conversation" in ids)
        assertTrue("group-message" in ids)
    }

    @Test
    fun `extraction source mapping never defaults to the last message`() = runTest {
        val state = contextState()
        val local = localAccess(PrologueHerStateCoordinator(FakeStorage(state)), state)
        val extraction = PrologueHerScopePrompt.extractionInput(state, local, auto = false, query = "")
        val candidates = extraction.transcriptMessages
        val lastId = candidates.last().id

        val absent = PrologueHerExtractionSources.resolve(emptyList(), candidates)
        val unknown = PrologueHerExtractionSources.resolve(listOf("missing-id"), candidates)
        val verified = PrologueHerExtractionSources.resolve(
            listOf("local-message", "missing-id"),
            candidates
        )

        assertTrue(absent.messageIds.isEmpty())
        assertEquals(null, absent.primaryMessageId)
        assertEquals("", absent.channelId)
        assertEquals("", absent.conversationId)
        assertTrue(unknown.messageIds.isEmpty())
        assertEquals(listOf("local-message"), verified.messageIds)
        assertEquals("local-message", verified.primaryMessageId)
        assertTrue("[local-message]" in extraction.transcript)
        assertFalse(lastId in absent.messageIds)
    }

    @Test
    fun `source IDs outside the 24-message transcript window are rejected`() = runTest {
        val state = extractionState(count = 25, contentLength = 8)
        val local = localAccess(PrologueHerStateCoordinator(FakeStorage(state)), state)
        val extraction = PrologueHerScopePrompt.extractionInput(state, local, auto = false, query = "")
        val ids = extraction.transcriptMessages.map { it.id }

        assertEquals(24, ids.size)
        assertFalse("m0" in ids)
        assertTrue("m1" in ids)
        assertTrue("m24" in ids)
        assertTrue(PrologueHerExtractionSources.resolve(listOf("m0"), extraction.transcriptMessages)
            .messageIds.isEmpty())
        val accepted = PrologueHerExtractionSources.resolve(
            listOf("m1", "m24", "m1", "missing-id"),
            extraction.transcriptMessages
        )
        assertEquals(listOf("m1", "m24"), accepted.messageIds)
        assertTrue(accepted.messageIds.size > 1)
    }

    @Test
    fun `truncated transcript only accepts messages fully present in prompt`() = runTest {
        val state = extractionState(count = 20, contentLength = 900)
        val local = localAccess(PrologueHerStateCoordinator(FakeStorage(state)), state)
        val extraction = PrologueHerScopePrompt.extractionInput(state, local, auto = false, query = "")

        assertTrue(extraction.transcript.length <= 8_000)
        assertTrue(extraction.transcriptMessages.isNotEmpty())
        assertTrue(extraction.transcriptMessages.size < 20)
        extraction.transcriptMessages.forEach { message ->
            assertEquals(900, message.content.length)
            assertTrue("[${message.id}]" in extraction.transcript)
        }
        val older = state.scopedMessages(local).first().id
        assertTrue(PrologueHerExtractionSources.resolve(
            listOf(older),
            extraction.transcriptMessages
        ).messageIds.isEmpty())
        val recent = extraction.transcriptMessages.last().id
        assertEquals(
            listOf(recent),
            PrologueHerExtractionSources.resolve(
                listOf(recent),
                extraction.transcriptMessages
            ).messageIds
        )
    }

    private fun extractionState(count: Int, contentLength: Int): HerState {
        val state = bootstrap()
        val privateScope = state.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        val localChannel = state.identity.channels.first { it.channelType == HER_CHANNEL_LOCAL }
        return state.copy(
            messages = (0 until count).map { index ->
                HerChatMessage(
                    id = "m$index",
                    content = "x".repeat(contentLength),
                    scopeId = privateScope.id,
                    channelId = localChannel.id,
                    conversationId = localChannel.id
                )
            }
        )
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
    fun `qq private scope cannot call management APIs`() = runTest {
        val state = addVerifiedQq(bootstrap(), "openid-owner")
        val storage = FakeStorage(state)
        val coordinator = PrologueHerStateCoordinator(storage)
        val access = qqAccess(coordinator, state, "openid-owner")
        val qqBinding = state.identity.bindings.first {
            it.characterInstanceId == state.characterInstanceId &&
                state.identity.channels.first { channel -> channel.id == it.channelId }
                    .channelType == HER_CHANNEL_QQ_PRIVATE
        }

        val settings = coordinator.updateSettings(access, "test") { it }
        val persona = coordinator.updatePersona(access, "test") { it }
        val revoke = coordinator.revokeBinding(access, qqBinding.id, "test")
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
        fun sample(
            id: String,
            review: String,
            scopeId: String,
            sampleClass: String = HER_SAMPLE_CLASS_UNKNOWN,
            privacy: String = HER_PRIVACY_UNKNOWN,
            withEvidence: Boolean = false
        ) = HerDialogueSample(
            id = id,
            userText = "sample question",
            herText = "sample answer",
            reviewStatus = review,
            reviewedAt = if (review == "candidate") null else 1L,
            reviewedBy = if (review == "candidate") null else "local_owner",
            reviewBasis = if (review == "candidate") null else "test review",
            sampleClass = sampleClass,
            privacyStatus = privacy,
            scopeId = scopeId,
            characterInstanceId = state.characterInstanceId
        )
        val approved = sample(
            id = "private-approved",
            review = "approved",
            scopeId = privateScope.id,
            sampleClass = HER_SAMPLE_CLASS_PRIVATE,
            privacy = HER_PRIVACY_CONTAINS_PRIVATE_FACTS,
            withEvidence = true
        )
        val evidenceBase = HerSampleProvenanceEvidence(
            sampleId = approved.id,
            characterInstanceId = state.characterInstanceId,
            scopeId = privateScope.id,
            sourceType = HER_EVIDENCE_SOURCE_OWNER_MANUAL_CREATION,
            sourceRef = "test-create",
            contentSha256 = sampleContentSha256(approved),
            createdAt = 1L,
            createdBy = "local_owner"
        )
        val evidence = evidenceBase.copySigned(PrologueHerSampleEvidenceRuntime.signer)
        val approvedWithEvidence = approved.copy(provenanceEvidenceId = evidence.evidenceId)
        return state.copy(
            dialogueSamples = listOf(
                approvedWithEvidence,
                sample("private-candidate", "candidate", privateScope.id),
                sample("private-rejected", "rejected", privateScope.id),
                sample("group-approved", "approved", groupScope.id, HER_SAMPLE_CLASS_GROUP, HER_PRIVACY_NO_PRIVATE_FACTS),
                sample("blank-approved", "approved", "")
            ),
            sampleEvidence = listOf(evidence)
        )
    }

    private fun contextState(): HerState {
        val withQq = addGroup(addVerifiedQq(bootstrap(), "openid-owner"), "group-openid")
        val localChannel = withQq.identity.channels.first { it.channelType == HER_CHANNEL_LOCAL }
        val qqChannel = withQq.identity.channels.first { it.channelType == HER_CHANNEL_QQ_PRIVATE }
        val groupChannel = withQq.identity.channels.first { it.channelType == HER_CHANNEL_QQ_GROUP }
        val privateScope = withQq.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        val groupScope = withQq.identity.scopes.first { it.type == HER_SCOPE_TYPE_GROUP }
        return withQq.copy(
            messages = listOf(
                HerChatMessage(
                    id = "local-message",
                    content = "local",
                    createdAt = 1L,
                    scopeId = privateScope.id,
                    channelId = localChannel.id,
                    conversationId = localChannel.id
                ),
                HerChatMessage(
                    id = "qq-message",
                    content = "qq",
                    createdAt = 2L,
                    scopeId = privateScope.id,
                    channelId = qqChannel.id,
                    conversationId = qqChannel.id
                ),
                HerChatMessage(
                    id = "group-message",
                    content = "group",
                    createdAt = 3L,
                    scopeId = groupScope.id,
                    channelId = groupChannel.id,
                    conversationId = groupChannel.id
                ),
                HerChatMessage(
                    id = "local-other-conversation",
                    content = "other",
                    createdAt = 4L,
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

    @Test
    fun `context and scoped messages hide non-visible proactive statuses`() = runTest {
        val state = bootstrap()
        val scope = state.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        val channel = state.identity.channels.first { it.channelType == HER_CHANNEL_LOCAL }
        val coordinator = PrologueHerStateCoordinator(FakeStorage(state))
        val access = localAccess(coordinator, state)
        fun message(id: String, status: HerChatMessageDeliveryStatus = HerChatMessageDeliveryStatus.NORMAL) = HerChatMessage(
            id = id,
            role = "assistant",
            content = id,
            scopeId = scope.id,
            channelId = channel.id,
            conversationId = channel.id,
            deliveryStatus = status
        )
        val full = state.copy(messages = listOf(
            message("m-normal"),
            message("m-sent", HerChatMessageDeliveryStatus.SENT),
            message("m-pending", HerChatMessageDeliveryStatus.PENDING_SEND),
            message("m-unknown", HerChatMessageDeliveryStatus.UNKNOWN),
            message("m-failed", HerChatMessageDeliveryStatus.FAILED),
            message("m-cancelled", HerChatMessageDeliveryStatus.CANCELLED),
            message("m-erased", HerChatMessageDeliveryStatus.ERASED)
        ))
        assertEquals(listOf("m-normal", "m-sent"), full.contextMessages(access).map { it.id })
        assertEquals(listOf("m-normal", "m-sent"), full.scopedMessages(access).map { it.id })
    }

}
