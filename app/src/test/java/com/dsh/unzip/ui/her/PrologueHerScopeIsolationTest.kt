package com.dsh.unzip.ui.her

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PrologueHerScopeIsolationTest {
    private class FakeStorage(var state: HerState) : HerStateStorage {
        var saves = 0
        override suspend fun load(): HerStateReadResult = HerStateReadResult.Success(state)
        override suspend fun save(state: HerState): Result<Unit> {
            saves++
            this.state = state
            return Result.success(Unit)
        }
        override suspend fun backup(prefix: String): Result<Unit> = Result.success(Unit)
    }

    private fun bootstrap(): HerState = PrologueHerIdentityBootstrap.ensureLocalIdentity(HerState())

    private fun privateScope(state: HerState): HerScope =
        state.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }

    private fun localAccess(state: HerState): HerAccessContext =
        accessOrNull(state, HER_CHANNEL_LOCAL, HER_LOCAL_EXTERNAL_ID)
            ?: error("local access unavailable")

    private fun accessOrNull(
        state: HerState,
        channelType: String,
        externalAccountId: String
    ): HerAccessContext? {
        val resolution = resolveScopeInState(
            state, state.characterInstanceId, channelType, externalAccountId
        )
        return (resolution as? HerScopeResolution.Granted)?.access
    }

    private fun addPrivateChannel(
        state: HerState,
        account: String,
        scopeId: String
    ): Pair<HerState, HerChannel> {
        val channel = HerChannel(
            characterInstanceId = state.characterInstanceId,
            channelType = HER_CHANNEL_QQ_PRIVATE,
            externalAccountId = account
        )
        val binding = HerChannelBinding(
            channelId = channel.id,
            characterInstanceId = state.characterInstanceId,
            scopeId = scopeId,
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
        ) to channel
    }

    private fun addGroup(
        state: HerState,
        groupId: String,
        scope: HerScope? = null,
        channelId: String = newHerId("chan")
    ): Triple<HerState, HerScope, HerChannel> {
        val groupScope = scope ?: HerScope(
            type = HER_SCOPE_TYPE_GROUP,
            characterInstanceId = state.characterInstanceId,
            externalGroupId = groupId
        )
        val channel = HerChannel(
            id = channelId,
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
        return Triple(
            state.copy(
                identity = state.identity.copy(
                    scopes = state.identity.scopes + groupScope,
                    channels = state.identity.channels + channel,
                    bindings = state.identity.bindings + binding
                )
            ),
            groupScope,
            channel
        )
    }

    private fun message(
        id: String, scope: HerScope, channel: HerChannel, content: String, createdAt: Long = 1L,
        conversationId: String = channel.id
    ): HerChatMessage = HerChatMessage(
        id = id, content = content, createdAt = createdAt, scopeId = scope.id,
        channelId = channel.id, conversationId = conversationId
    )

    @Test
    fun `private A cannot read private B across queries, recall and prompt`() = runTest {
        var state = bootstrap()
        val privateA = privateScope(state)
        val privateB = HerScope(
            id = "private-scope-b", type = HER_SCOPE_TYPE_PRIVATE,
            characterInstanceId = state.characterInstanceId,
            ownerUserId = state.identity.ownerUserId
        )
        state = state.copy(identity = state.identity.copy(scopes = state.identity.scopes + privateB))
        val (withA, channelA) = addPrivateChannel(state, "openid-a", privateA.id)
        state = withA
        val (withB, channelB) = addPrivateChannel(state, "openid-b", privateB.id)
        state = withB.copy(
            messages = listOf(
                message("msg-a", privateA, channelA, "私聊 A 秘密", 1L),
                message("msg-b", privateB, channelB, "私聊 B 秘密", 2L)
            ),
            memories = listOf(
                HerMemory(id = "mem-a", content = "shared-token 私聊 A", scopeId = privateA.id,
                    lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE),
                HerMemory(id = "mem-b", content = "shared-token 私聊 B", scopeId = privateB.id,
                    lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE)
            ),
            events = listOf(
                HerEvent(id = "ev-a", summary = "shared-event A", scopeId = privateA.id),
                HerEvent(id = "ev-b", summary = "shared-event B", scopeId = privateB.id)
            ),
            diaries = listOf(
                HerDiary(id = "diary-a", date = "2026-12-22", content = "diary-A-secret", scopeId = privateA.id),
                HerDiary(id = "diary-b", date = "2026-12-22", content = "diary-B-secret", scopeId = privateB.id)
            ),
            reflections = listOf(
                HerReflection(id = "ref-a", content = "ref-A", scopeId = privateA.id),
                HerReflection(id = "ref-b", content = "ref-B", scopeId = privateB.id)
            ),
            selfVersions = listOf(
                HerSelfVersion(id = "self-a", content = "self-A", scopeId = privateA.id),
                HerSelfVersion(id = "self-b", content = "self-B", scopeId = privateB.id)
            )
        )
        val accessA = accessOrNull(state, HER_CHANNEL_QQ_PRIVATE, "openid-a")!!
        val accessB = accessOrNull(state, HER_CHANNEL_QQ_PRIVATE, "openid-b")!!
        assertEquals(privateA.id, accessA.scopeId)
        assertEquals(privateB.id, accessB.scopeId)

        assertEquals(listOf("msg-a"), state.contextMessages(accessA).map { it.id })
        assertEquals(listOf("msg-b"), state.contextMessages(accessB).map { it.id })
        assertEquals(listOf("mem-a"), state.scopedMemories(accessA).map { it.id })
        assertEquals(listOf("mem-b"), state.scopedMemories(accessB).map { it.id })
        assertEquals(listOf("diary-a"), state.scopedDiaries(accessA).map { it.id })
        assertEquals(listOf("self-a"), state.scopedSelfVersions(accessA).map { it.id })
        assertEquals(listOf("ref-a"), state.scopedReflections(accessA).map { it.id })
        assertEquals(listOf("msg-a"), state.scopedMessages(accessA).map { it.id })

        val recallA = PrologueHerRetrieval.recallWithAudit(state, accessA, "shared-token shared-event", null)
        assertEquals(listOf("mem-a"), recallA.recall.memories.map { it.id })
        assertEquals(listOf("ev-a"), recallA.recall.events.map { it.id })
        val recallB = PrologueHerRetrieval.recallWithAudit(state, accessB, "shared-token shared-event", null)
        assertEquals(listOf("mem-b"), recallB.recall.memories.map { it.id })
        assertEquals(listOf("ev-b"), recallB.recall.events.map { it.id })

        val promptA = PrologueHerScopePrompt.longTermCognition(state, accessA)
        assertEquals("diary-A-secret", promptA.diary)
        assertFalse(promptA.toString().contains("diary-B-secret"))
        val extractionA = PrologueHerScopePrompt.extractionInput(state, accessA, false, "")
        assertEquals(listOf("msg-a"), extractionA.transcriptMessages.map { it.id })
        val extractionB = PrologueHerScopePrompt.extractionInput(state, accessB, false, "")
        assertEquals(listOf("msg-b"), extractionB.transcriptMessages.map { it.id })

        // Forged grants/target Scope can never read another private Scope.
        val forged = accessA.copy(scopeId = privateB.id)
        assertTrue(state.contextMessages(forged).isEmpty())
        assertTrue(state.scopedMemories(forged).isEmpty())
        assertTrue(state.scopedMessages(forged).isEmpty())
        assertTrue(state.scopedDiaries(forged).isEmpty())
        val forgedRecall = PrologueHerRetrieval.recallWithAudit(state, forged, "shared-token", null)
        assertFalse(forgedRecall.audit.accessValid)
        assertTrue(forgedRecall.recall.memories.isEmpty())
        assertTrue(PrologueHerScopePrompt.extractionInput(state, forged, false, "").transcriptMessages.isEmpty())
        assertTrue(PrologueHerScopePrompt.extractionInput(state, forged, false, "").scopedMemories.isEmpty())
        assertTrue(PrologueHerScopePrompt.extractionInput(state, forged, false, "").scopedEvents.isEmpty())
        assertTrue(PrologueHerRetrieval.sampleCandidates(state, forged, "q", HerDecision(), null).isEmpty())
    }

    @Test
    fun `private cannot read group data and group cannot read private data`() = runTest {
        var state = bootstrap()
        val privateA = privateScope(state)
        val localChannel = state.identity.channels.first { it.channelType == HER_CHANNEL_LOCAL }
        val (withGroup, groupScope, groupChannel) = addGroup(state, "group-isolation")
        state = withGroup.copy(
            messages = listOf(
                message("pm", privateA, localChannel, "private-body"),
                message("gm", groupScope, groupChannel, "group-body")
            ),
            memories = listOf(
                HerMemory(id = "pmem", content = "private-token", scopeId = privateA.id),
                HerMemory(id = "gmem", content = "private-token", scopeId = groupScope.id)
            ),
            events = listOf(
                HerEvent(id = "pev", summary = "private-event", scopeId = privateA.id),
                HerEvent(id = "gev", summary = "private-event", scopeId = groupScope.id)
            ),
            diaries = listOf(
                HerDiary(id = "pdiary", content = "private-diary", scopeId = privateA.id),
                HerDiary(id = "gdiary", content = "group-illegal-diary", scopeId = groupScope.id)
            )
        )
        val privateAccess = accessOrNull(state, HER_CHANNEL_LOCAL, HER_LOCAL_EXTERNAL_ID)!!
        val groupAccess = accessOrNull(state, HER_CHANNEL_QQ_GROUP, "group-isolation")!!

        assertEquals(listOf("pm"), state.contextMessages(privateAccess).map { it.id })
        assertEquals(listOf("pmem"), state.scopedMemories(privateAccess).map { it.id })
        assertEquals(listOf("pdiary"), state.scopedDiaries(privateAccess).map { it.id })
        val privateRecall = PrologueHerRetrieval.recallWithAudit(state, privateAccess, "private-token private-event", null)
        assertEquals(listOf("pmem"), privateRecall.recall.memories.map { it.id })
        assertEquals(listOf("pev"), privateRecall.recall.events.map { it.id })

        assertEquals(listOf("gm"), state.contextMessages(groupAccess).map { it.id })
        assertEquals(listOf("gmem"), state.scopedMemories(groupAccess).map { it.id })
        assertTrue(state.scopedDiaries(groupAccess).isEmpty()) // group diary cannot pass private-only read
        assertTrue(state.scopedSelfVersions(groupAccess).isEmpty())
        assertTrue(state.scopedReflections(groupAccess).isEmpty())
        val groupRecall = PrologueHerRetrieval.recallWithAudit(state, groupAccess, "private-token private-event", null)
        assertEquals(listOf("gmem"), groupRecall.recall.memories.map { it.id })
        assertEquals(listOf("gev"), groupRecall.recall.events.map { it.id })
        assertTrue(PrologueHerScopePrompt.longTermCognition(state, groupAccess).isEmpty)
        val groupExtraction = PrologueHerScopePrompt.extractionInput(state, groupAccess, true, "")
        assertTrue(groupExtraction.isGroupScope)
        assertTrue(groupExtraction.transcript.contains("group-body"))
        assertFalse(groupExtraction.transcript.contains("private-body"))
        assertTrue(PrologueHerScopePrompt.diaryInput(state, groupAccess, "2026-12-22").messages.isEmpty())
    }

    @Test
    fun `group A and group B remain isolated for context recall and prompt guards`() = runTest {
        var state = bootstrap()
        val (withA, groupA, channelA) = addGroup(state, "group-a")
        val (withB, groupB, channelB) = addGroup(withA, "group-b")
        state = withB.copy(
            messages = listOf(
                message("ma", groupA, channelA, "群 A 内容"),
                message("mb", groupB, channelB, "群 B 内容")
            ),
            memories = listOf(
                HerMemory(id = "mema", content = "same-group-secret A", scopeId = groupA.id),
                HerMemory(id = "memb", content = "same-group-secret B", scopeId = groupB.id)
            ),
            events = listOf(
                HerEvent(id = "eva", summary = "same-group-event A", scopeId = groupA.id),
                HerEvent(id = "evb", summary = "same-group-event B", scopeId = groupB.id)
            )
        )
        val accessA = accessOrNull(state, HER_CHANNEL_QQ_GROUP, "group-a")!!
        val accessB = accessOrNull(state, HER_CHANNEL_QQ_GROUP, "group-b")!!
        assertEquals(listOf("ma"), state.contextMessages(accessA).map { it.id })
        assertEquals(listOf("mb"), state.contextMessages(accessB).map { it.id })
        assertEquals(listOf("mema"), state.scopedMemories(accessA).map { it.id })
        assertEquals(listOf("memb"), state.scopedMemories(accessB).map { it.id })
        val recallA = PrologueHerRetrieval.recallWithAudit(state, accessA, "same-group-secret same-group-event", null)
        val recallB = PrologueHerRetrieval.recallWithAudit(state, accessB, "same-group-secret same-group-event", null)
        assertEquals(listOf("mema"), recallA.recall.memories.map { it.id })
        assertEquals(listOf("memb"), recallB.recall.memories.map { it.id })
        assertEquals(listOf("eva"), recallA.recall.events.map { it.id })
        assertEquals(listOf("evb"), recallB.recall.events.map { it.id })
        assertTrue(state.scopedMessages(accessA.copy(scopeId = groupB.id)).isEmpty())
    }

    @Test
    fun `same raw conversation id across platform and chat type never collides`() = runTest {
        var state = bootstrap()
        val private = privateScope(state)
        val raw = "same-raw-id"
        val (withPrivateChannel, privateChannel) = addPrivateChannel(state, raw, private.id)
        state = withPrivateChannel
        val (withGroup, groupScope, groupChannel) = addGroup(state, raw)
        state = withGroup.copy(
            messages = listOf(
                message("p-msg", private, privateChannel, "private-platform-body", 1L, raw),
                message("g-msg", groupScope, groupChannel, "group-platform-body", 1L, raw)
            ),
            memories = listOf(
                HerMemory(id = "p-mem", content = "cross-platform-token", scopeId = private.id),
                HerMemory(id = "g-mem", content = "cross-platform-token", scopeId = groupScope.id)
            )
        )
        val privateAccess = accessOrNull(state, HER_CHANNEL_QQ_PRIVATE, raw)!!.copy(conversationId = raw)
        val groupAccess = accessOrNull(state, HER_CHANNEL_QQ_GROUP, raw)!!.copy(conversationId = raw)
        assertTrue(privateAccess.scopeId != groupAccess.scopeId)
        assertEquals(listOf("p-msg"), state.contextMessages(privateAccess).map { it.id })
        assertEquals(listOf("g-msg"), state.contextMessages(groupAccess).map { it.id })
        val recallPrivate = PrologueHerRetrieval.recallWithAudit(state, privateAccess, "cross-platform-token", null)
        val recallGroup = PrologueHerRetrieval.recallWithAudit(state, groupAccess, "cross-platform-token", null)
        assertEquals(listOf("p-mem"), recallPrivate.recall.memories.map { it.id })
        assertEquals(listOf("g-mem"), recallGroup.recall.memories.map { it.id })

        // Local resolution never falls back to an arbitrary single channel.
        assertTrue(
            PrologueHerScopeResolver(PrologueHerStateCoordinator(FakeStorage(state)))
                .resolve(state.characterInstanceId, HER_CHANNEL_LOCAL, "wrong-local-id")
                is HerScopeResolution.Denied
        )
    }

    @Test
    fun `missing or ambiguous scope never defaults to allow`() = runTest {
        var state = bootstrap()
        val private = privateScope(state)
        val (withGroup, group, groupChannel) = addGroup(state, "g-valid")
        state = withGroup.copy(
            messages = listOf(
                HerChatMessage(id = "blank-msg", content = "blank-scope-secret", scopeId = ""),
                HerChatMessage(id = "unknown-msg", content = "unknown-scope-secret", scopeId = "unknown-scope")
            ),
            memories = listOf(
                HerMemory(id = "blank-mem", content = "blank-scope-secret", scopeId = ""),
                HerMemory(id = "unknown-mem", content = "unknown-scope-secret", scopeId = "unknown-scope")
            ),
            events = listOf(HerEvent(id = "blank-ev", summary = "blank", scopeId = "")),
            diaries = listOf(HerDiary(id = "blank-diary", content = "d", scopeId = "")),
            reflections = listOf(HerReflection(id = "blank-ref", content = "r", scopeId = "")),
            selfVersions = listOf(HerSelfVersion(id = "blank-self", content = "s", scopeId = "")),
            memoryRevisions = listOf(HerMemoryRevision(id = "blank-rev", memoryId = "blank-mem", scopeId = "")),
            memoryProposals = listOf(HerMemoryProposal(id = "blank-prop", scopeId = "")),
            memoryEvidences = listOf(HerMemoryEvidence(id = "blank-evidence", scopeId = "")),
            eventRevisions = listOf(HerEventRevision(id = "blank-erev", eventId = "blank-ev", scopeId = "")),
            memoryExtractionCursors = listOf(HerMemoryExtractionCursor(scopeId = ""))
        )
        val normalized = PrologueHerMemoryV16Migration.normalize(state)
        assertEquals(HER_SCOPE_UNRESOLVED, normalized.messages.first { it.id == "blank-msg" }.scopeId)
        assertEquals(HER_SCOPE_UNRESOLVED, normalized.memories.first { it.id == "blank-mem" }.scopeId)
        assertEquals(HER_SCOPE_UNRESOLVED, normalized.events.single().scopeId)
        assertEquals(HER_SCOPE_UNRESOLVED, normalized.diaries.single().scopeId)
        assertEquals(HER_SCOPE_UNRESOLVED, normalized.reflections.single().scopeId)
        assertEquals(HER_SCOPE_UNRESOLVED, normalized.selfVersions.single().scopeId)
        assertEquals(HER_SCOPE_UNRESOLVED, normalized.memoryRevisions.single().scopeId)
        assertEquals(HER_SCOPE_UNRESOLVED, normalized.memoryProposals.single().scopeId)
        assertEquals(HER_SCOPE_UNRESOLVED, normalized.memoryEvidences.single().scopeId)
        assertEquals(HER_SCOPE_UNRESOLVED, normalized.eventRevisions.single().scopeId)
        assertEquals(HER_SCOPE_UNRESOLVED, normalized.memoryExtractionCursors.single().scopeId)
        // Original unknown ownership is preserved verbatim, never remapped.
        assertEquals("unknown-scope", normalized.messages.first { it.id == "unknown-msg" }.scopeId)
        assertEquals("unknown-scope", normalized.memories.first { it.id == "unknown-mem" }.scopeId)

        val local = localAccess(normalized)
        assertTrue(normalized.contextMessages(local).isEmpty())
        assertTrue(normalized.scopedMessages(local).isEmpty())
        assertTrue(normalized.scopedMemories(local).isEmpty())
        assertTrue(normalized.scopedEvents(local).isEmpty())
        assertTrue(normalized.scopedDiaries(local).isEmpty())
        val recall = PrologueHerRetrieval.recallWithAudit(normalized, local, "blank-scope-secret", null)
        assertTrue(recall.recall.memories.isEmpty())
        assertTrue(recall.recall.events.isEmpty())
        assertTrue(PrologueHerScopePrompt.extractionInput(normalized, local, false, "").transcript.isBlank())

        // Forged Access with missing/blank Scope is rejected by validation and queries.
        val forgedBlank = local.copy(scopeId = "")
        val forgedNull = local.copy(scopeId = null)
        assertTrue(forgedBlank.scopeId.isNullOrBlank())
        assertTrue(validateAccessInState(normalized, forgedBlank) is HerAccessValidation.Invalid)
        assertTrue(validateAccessInState(normalized, forgedNull) is HerAccessValidation.Invalid)
        assertTrue(normalized.contextMessages(forgedBlank).isEmpty())
        assertTrue(normalized.scopedMemories(forgedNull).isEmpty())

        // Group Scope without an explicit external group identity cannot resolve.
        val noIdentityScope = HerScope(
            type = HER_SCOPE_TYPE_GROUP,
            characterInstanceId = state.characterInstanceId,
            externalGroupId = null
        )
        val channel = HerChannel(
            characterInstanceId = state.characterInstanceId,
            channelType = HER_CHANNEL_QQ_GROUP,
            externalAccountId = "g-no-identity"
        )
        val binding = HerChannelBinding(
            channelId = channel.id, characterInstanceId = state.characterInstanceId,
            scopeId = noIdentityScope.id, userId = null,
            bindingStatus = HER_BINDING_ACTIVE, verificationMethod = "group_whitelist",
            verifiedAt = 1L, verifiedBy = "local_owner", permissionVersion = 1L
        )
        val noIdentityState = state.copy(
            identity = state.identity.copy(
                scopes = state.identity.scopes + noIdentityScope,
                channels = state.identity.channels + channel,
                bindings = state.identity.bindings + binding
            )
        )
        assertTrue(
            PrologueHerScopeResolver(PrologueHerStateCoordinator(FakeStorage(noIdentityState)))
                .resolve(state.characterInstanceId, HER_CHANNEL_QQ_GROUP, "g-no-identity")
                is HerScopeResolution.Denied
        )

        // Duplicate channel identities and duplicate group Scope identities are denied.
        val groupChannelValid = state.identity.channels.first {
            it.channelType == HER_CHANNEL_QQ_GROUP && it.externalAccountId == "g-valid"
        }
        val duplicateChannel = groupChannelValid.copy(id = newHerId("chan"))
        val parent = state
        val groupAccess = accessOrNull(parent, HER_CHANNEL_QQ_GROUP, "g-valid")!!
        val groupBinding = parent.identity.bindings.first { it.scopeId == groupAccess.scopeId }
        val dupChannelBinding = groupBinding.copy(id = newHerId("bind"), channelId = duplicateChannel.id)
        val dupChannelState = parent.copy(
            identity = parent.identity.copy(
                channels = parent.identity.channels + duplicateChannel,
                bindings = parent.identity.bindings + dupChannelBinding
            )
        )
        assertTrue(
            PrologueHerScopeResolver(PrologueHerStateCoordinator(FakeStorage(dupChannelState)))
                .resolve(parent.characterInstanceId, HER_CHANNEL_QQ_GROUP, "g-valid")
                is HerScopeResolution.Denied
        )
        val duplicateGroupScope = group.copy(id = "group-duplicate", externalGroupId = group.externalGroupId)
        val dupScopeState = parent.copy(
            identity = parent.identity.copy(scopes = parent.identity.scopes + duplicateGroupScope)
        )
        assertTrue(
            PrologueHerScopeResolver(PrologueHerStateCoordinator(FakeStorage(dupScopeState)))
                .resolve(parent.characterInstanceId, HER_CHANNEL_QQ_GROUP, "g-valid")
                is HerScopeResolution.Denied
        )
    }

    @Test
    fun `coordinator writes enforce scope type and channel ownership and never accept forged access`() = runTest {
        var base = bootstrap()
        val private = privateScope(base)
        val (withGroup, group, groupChannel) = addGroup(base, "g-write")
        base = withGroup
        val storage = FakeStorage(base)
        val coordinator = PrologueHerStateCoordinator(storage)
        val local = localAccess(base)
        val groupAccess = accessOrNull(base, HER_CHANNEL_QQ_GROUP, "g-write")!!

        // Group cannot create private-only diary/reflection/selfVersion/cursor.
        val groupDiary = coordinator.updateWithAccess(groupAccess, reason = "group-diary") { state, _ ->
            state.copy(diaries = state.diaries + HerDiary(id = "group-diary", content = "private leak", scopeId = group.id))
        }
        assertTrue(groupDiary is HerStateCommitResult.PermissionDenied)
        val groupReflection = coordinator.updateWithAccess(groupAccess, reason = "group-ref") { state, _ ->
            state.copy(reflections = state.reflections + HerReflection(id = "group-ref", content = "x"))
        }
        assertTrue(groupReflection is HerStateCommitResult.PermissionDenied)
        val groupSelf = coordinator.updateWithAccess(groupAccess, reason = "group-self") { state, _ ->
            state.copy(selfVersions = state.selfVersions + HerSelfVersion(id = "group-self", content = "x"))
        }
        assertTrue(groupSelf is HerStateCommitResult.PermissionDenied)

        // Unrelated scoped write is denied; explicit cross-scope records are denied.
        val foreignMemory = coordinator.updateWithAccess(local, reason = "foreign") { state, _ ->
            state.copy(memories = state.memories + HerMemory(id = "gmem", content = "x", scopeId = group.id))
        }
        assertTrue(foreignMemory is HerStateCommitResult.PermissionDenied)

        // Message claims private Scope but belongs to a different channel -> rejected.
        val mismatchedMessage = coordinator.updateWithAccess(local, reason = "bad-message") { state, _ ->
            state.copy(messages = state.messages + HerChatMessage(
                id = "bad-message", content = "leak", scopeId = private.id,
                channelId = groupChannel.id, conversationId = groupChannel.id
            ))
        }
        assertTrue(mismatchedMessage is HerStateCommitResult.PermissionDenied)
        assertEquals(0, storage.saves)

        // New records with missing Scope are filled only at the authorized write boundary.
        val added = coordinator.updateWithAccess(local, reason = "new-without-scope") { state, _ ->
            state.copy(
                messages = state.messages + HerChatMessage(id = "new-local-msg", content = "hello"),
                memories = state.memories + HerMemory(id = "new-local-mem", content = "hello")
            )
        }
        assertTrue(added is HerStateCommitResult.Committed)
        val saved = (added as HerStateCommitResult.Committed).state
        val msg = saved.messages.first { it.id == "new-local-msg" }
        val mem = saved.memories.first { it.id == "new-local-mem" }
        assertEquals(private.id, msg.scopeId)
        assertEquals(local.channelId, msg.channelId)
        assertEquals(local.channelId, msg.conversationId)
        assertEquals(private.id, mem.scopeId)

        // Forged/blank Scope Access cannot write.
        val forged = local.copy(scopeId = "")
        val denied = coordinator.updateWithAccess(forged, reason = "forged") { state, _ ->
            state.copy(memories = state.memories + HerMemory(id = "forged-mem", content = "x"))
        }
        assertTrue(denied is HerStateCommitResult.PermissionDenied)
    }

    @Test
    fun `prompt extraction filters forged foreign batch and sample candidates never leak`() = runTest {
        var state = bootstrap()
        val private = privateScope(state)
        val localChannel = state.identity.channels.first { it.channelType == HER_CHANNEL_LOCAL }
        val (withGroup, group, groupChannel) = addGroup(state, "g-prompt")
        state = withGroup.copy(
            messages = listOf(
                message("own-msg", private, localChannel, "own private"),
                message("group-msg", group, groupChannel, "foreign group")
            )
        )
        val local = localAccess(state)
        val extraction = PrologueHerScopePrompt.extractionInput(
            state = state, access = local, auto = true, query = "",
            batchMessages = listOf(
                state.messages.first { it.id == "group-msg" },
                state.messages.first { it.id == "own-msg" }
            )
        )
        assertEquals(listOf("own-msg"), extraction.transcriptMessages.map { it.id })
        assertFalse(extraction.transcript.contains("foreign group"))

        val groupAccess = accessOrNull(state, HER_CHANNEL_QQ_GROUP, "g-prompt")!!
        val groupBatch = PrologueHerScopePrompt.extractionInput(
            state = state, access = groupAccess, auto = true, query = "", batchMessages = state.messages
        )
        assertEquals(listOf("group-msg"), groupBatch.transcriptMessages.map { it.id })
        assertFalse(groupBatch.transcript.contains("own private"))
        assertTrue(PrologueHerScopePrompt.selfInput(state, groupAccess).transcript.isBlank())
        assertTrue(PrologueHerScopePrompt.reflectionInput(state, groupAccess).memories.isEmpty())

        val forged = local.copy(scopeId = group.id)
        assertTrue(PrologueHerRetrieval.sampleCandidates(state, forged, "q", HerDecision(), null).isEmpty())
        assertTrue(PrologueHerRetrieval.selectSamples(state, forged, "q", HerDecision(), null).isEmpty())
    }

    @Test
    fun `aggregation projection and trace remain per resolved scope and reject forged access`() {
        var state = bootstrap()
        val private = privateScope(state)
        val (withGroup, group, _) = addGroup(state, "g-cognition")
        state = withGroup.copy(
            cognition = HerCognitionState(
                scopes = mapOf(
                    private.id to HerCognitionScopeState(
                        scopeId = private.id,
                        emotion = HerEmotionState(dims = mapOf("喜" to 0.7f), lastTickAt = 1_000L),
                        updatedAt = 1_000L
                    ),
                    group.id to HerCognitionScopeState(
                        scopeId = group.id,
                        emotion = HerEmotionState(dims = mapOf("悲" to 0.6f), lastTickAt = 1_000L),
                        updatedAt = 1_000L
                    )
                )
            )
        )
        val normalized = PrologueHerCognition.normalize(state)
        val privateAccess = localAccess(normalized)
        val groupAccess = accessOrNull(normalized, HER_CHANNEL_QQ_GROUP, "g-cognition")!!
        val privateProjection = PrologueHerCognition.project(normalized, privateAccess, 1_000L)
        val groupProjection = PrologueHerCognition.project(normalized, groupAccess, 1_000L)
        assertEquals(private.id, privateProjection?.scopeId)
        assertEquals(group.id, groupProjection?.scopeId)
        assertTrue((privateProjection?.magnitudeOrZero() ?: 0f) >= 0f)
        // Forged/blank Scope Access can never read another Scope's cognition.
        val forged = privateAccess.copy(scopeId = group.id)
        assertNull(PrologueHerCognition.project(normalized, forged, 1_000L))
        assertTrue(PrologueHerCognition.trace(normalized, forged, 1_000L).emotions.isEmpty())
        val forgedBlank = privateAccess.copy(scopeId = "")
        assertNull(PrologueHerCognition.project(normalized, forgedBlank, 1_000L))
        val privateTrace = PrologueHerCognition.trace(normalized, privateAccess, 1_000L)
        assertTrue(privateTrace.emotions.containsKey("喜") || privateTrace.emotions.isEmpty())
        assertFalse(privateTrace.emotions.containsKey("悲"))
        val groupTrace = PrologueHerCognition.trace(normalized, groupAccess, 1_000L)
        assertFalse(groupTrace.emotions.containsKey("喜"))
    }

    @Test
    fun `migration and export import isolate unscoped data without changing valid ownership`() {
        var base = bootstrap()
        val private = privateScope(base)
        val localChannel = base.identity.channels.first { it.channelType == HER_CHANNEL_LOCAL }
        val state = base.copy(
            messages = listOf(
                HerChatMessage(id = "valid-msg", content = "valid private", scopeId = private.id,
                    channelId = localChannel.id, conversationId = localChannel.id),
                HerChatMessage(id = "pending-msg", content = "unscoped private", scopeId = "")
            ),
            memories = listOf(
                HerMemory(id = "valid-mem", content = "valid memory", scopeId = private.id,
                    lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE),
                HerMemory(id = "pending-mem", content = "unscoped memory", scopeId = "")
            )
        )
        // Migration is repeatable and preserves unscoped records explicitly isolated.
        val once = PrologueHerMemoryV16Migration.normalize(state)
        val twice = PrologueHerMemoryV16Migration.normalize(once)
        assertEquals(once, twice)
        assertEquals(HER_SCOPE_UNRESOLVED, once.messages.first { it.id == "pending-msg" }.scopeId)
        assertEquals(HER_SCOPE_UNRESOLVED, once.memories.first { it.id == "pending-mem" }.scopeId)
        assertEquals(private.id, once.messages.first { it.id == "valid-msg" }.scopeId)
        assertEquals(private.id, once.memories.first { it.id == "valid-mem" }.scopeId)

        // Export/import never maps missing ownership onto the importer private Scope.
        val exported = PrologueHerExportMapper.toExport(once)
        val target = bootstrap()
        val imported = PrologueHerExportMapper.fromExport(exported, target)
        val importedPendingMessage = imported.messages.firstOrNull { it.content == "unscoped private" }
        assertNotNull(importedPendingMessage)
        assertTrue(importedPendingMessage!!.scopeId !in setOf(private.id, target.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }.id))
        val importedPendingMemory = imported.memories.firstOrNull { it.content == "unscoped memory" }
        assertNotNull(importedPendingMemory)
        assertTrue(importedPendingMemory!!.scopeId != target.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }.id)
        val targetAccess = localAccess(imported)
        assertTrue(imported.scopedMessages(targetAccess).none { it.id == importedPendingMessage.id })
        assertTrue(imported.scopedMemories(targetAccess).none { it.id == importedPendingMemory.id })
        // Valid private source maps to target private Scope (one-to-one old format).
        assertTrue(imported.memories.any {
            it.content == "valid memory" &&
                it.scopeId == target.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }.id
        })
    }
}

private fun HerCognitionProjection.magnitudeOrZero(): Float =
    kotlin.math.abs(valence) + kotlin.math.abs(arousal) + kotlin.math.abs(mood)
