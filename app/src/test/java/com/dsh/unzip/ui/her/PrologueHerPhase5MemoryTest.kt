package com.dsh.unzip.ui.her

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PrologueHerPhase5MemoryTest {
    @Test
    fun `local private extraction writes sources times and revisions`() = runTest {
        val state = bootstrap()
        val storage = FakeStorage(state)
        val coordinator = PrologueHerStateCoordinator(storage)
        val access = localAccess(coordinator, state)
        val privateScope = state.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        val localChannel = state.identity.channels.first { it.channelType == HER_CHANNEL_LOCAL }
        val messages = (1..6).map { index ->
            HerChatMessage(
                id = "m$index",
                role = if (index % 2 == 0) "assistant" else "user",
                content = "message-$index",
                createdAt = index * 1_000L,
                scopeId = privateScope.id,
                channelId = localChannel.id,
                conversationId = localChannel.id
            )
        }
        addMessages(coordinator, access, messages)
        val manager = PrologueHerMemoryManager(coordinator) { _, _, _, _, _ ->
            """{"memories":[{"kind":"fact","content":"用户喜欢猫","importance":4,"sourceMessageIds":["m1","m2"]}],"events":[{"summary":"用户提到搬家","importance":3,"sourceMessageIds":["m3"]}]}"""
        }

        val outcome = manager.extract(access, "key", force = true, now = 50_000L)

        assertTrue(outcome.committed)
        assertEquals(1, outcome.addedMemories)
        assertEquals(1, outcome.addedEvents)
        val stored = snapshot(coordinator)
        val memory = stored.memories.single()
        assertEquals("用户喜欢猫", memory.content)
        assertEquals(listOf("m1", "m2"), memory.sourceMessageIds)
        assertEquals(listOf("m1", "m2"), memory.sources.map { it.messageId })
        assertEquals(localChannel.id, memory.sourceChannelId)
        assertEquals(localChannel.id, memory.sourceConversationId)
        assertEquals(50_000L, memory.extractedAt ?: -1L)
        assertNull(memory.occurredAt)
        assertEquals(HER_PROVENANCE_APPROXIMATE, memory.provenanceStatus)
        assertFalse(memory.userConfirmed)
        val event = stored.events.single()
        assertEquals(50_000L, event.extractedAt ?: -1L)
        assertNull(event.occurredAt)
        assertEquals(listOf("m3"), event.sourceMessageIds)
        assertEquals(1, stored.memoryRevisions.count { it.memoryId == memory.id })
        assertEquals(HER_MEMORY_REVISION_ACTION_CREATE, stored.memoryRevisions.single().action)
        assertEquals(6_000L, stored.memoryExtractionCursors.single().lastExtractedMessageAt)
        assertEquals("m6", stored.memoryExtractionCursors.single().lastExtractedMessageId)
        assertEquals(privateScope.id, stored.memoryExtractionCursors.single().scopeId)
    }

    @Test
    fun `auto extraction waits for two new messages and persists cursor`() = runTest {
        val state = bootstrap()
        val storage = FakeStorage(state)
        val coordinator = PrologueHerStateCoordinator(storage)
        val access = localAccess(coordinator, state)
        val privateScope = state.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        val localChannel = state.identity.channels.first { it.channelType == HER_CHANNEL_LOCAL }
        addMessages(coordinator, access, (1..1).map { index ->
            HerChatMessage(
                id = "m$index",
                content = "message-$index",
                createdAt = index * 1_000L,
                scopeId = privateScope.id,
                channelId = localChannel.id,
                conversationId = localChannel.id
            )
        })
        var calls = 0
        val manager = PrologueHerMemoryManager(coordinator) { _, _, _, _, _ ->
            calls++
            """{"memories":[{"content":"新记忆","importance":3,"sourceMessageIds":["m2"]}],"events":[]}"""
        }

        val skipped = manager.extract(access, "key", force = false)
        assertTrue(skipped.skipped)
        assertEquals(0, calls)
        addMessages(coordinator, access, listOf(
            HerChatMessage(
                id = "m2",
                content = "message-2",
                createdAt = 2_000L,
                scopeId = privateScope.id,
                channelId = localChannel.id,
                conversationId = localChannel.id
            )
        ))

        val committed = manager.extract(access, "key", force = false)
        assertTrue(committed.committed)
        assertEquals(1, calls)
        assertEquals(2_000L, snapshot(coordinator).memoryExtractionCursors.single().lastExtractedMessageAt)
        assertEquals("m2", snapshot(coordinator).memoryExtractionCursors.single().lastExtractedMessageId)
        // A fresh coordinator over the same storage sees the persisted cursor.
        val restarted = PrologueHerStateCoordinator(FakeStorage(storage.persistedState))
        val restartedAccess = localAccess(restarted, storage.persistedState)
        val restartedManager = PrologueHerMemoryManager(restarted) { _, _, _, _, _ ->
            error("must not extract when cursor has no new messages")
        }
        assertTrue(restartedManager.extract(restartedAccess, "key", force = false).skipped)
    }

    @Test
    fun `failed extraction does not advance cursor while empty success does`() = runTest {
        val state = bootstrap()
        val coordinator = PrologueHerStateCoordinator(FakeStorage(state))
        val access = localAccess(coordinator, state)
        val privateScope = state.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        val localChannel = state.identity.channels.first { it.channelType == HER_CHANNEL_LOCAL }
        addMessages(coordinator, access, (1..6).map { index ->
            HerChatMessage(
                id = "m$index",
                content = "message-$index",
                createdAt = index * 1_000L,
                scopeId = privateScope.id,
                channelId = localChannel.id,
                conversationId = localChannel.id
            )
        })
        val failing = PrologueHerMemoryManager(coordinator) { _, _, _, _, _ ->
            error("network failed")
        }

        val failed = failing.extract(access, "key", force = true)
        assertFalse(failed.committed)
        assertTrue(snapshot(coordinator).memoryExtractionCursors.isEmpty())
        assertTrue(snapshot(coordinator).memories.isEmpty())

        val empty = PrologueHerMemoryManager(coordinator) { _, _, _, _, _ ->
            """{"memories":[],"events":[]}"""
        }
        val emptyOutcome = empty.extract(access, "key", force = true)
        assertTrue(emptyOutcome.committed)
        assertEquals(0, emptyOutcome.addedMemories)
        assertEquals(6_000L, snapshot(coordinator).memoryExtractionCursors.single().lastExtractedMessageAt)
        assertEquals("m6", snapshot(coordinator).memoryExtractionCursors.single().lastExtractedMessageId)
        assertTrue(snapshot(coordinator).memories.isEmpty())
    }

    @Test
    fun `concurrent extraction is single flight and latest state dedupes`() = runTest {
        val state = bootstrap()
        val coordinator = PrologueHerStateCoordinator(FakeStorage(state))
        val access = localAccess(coordinator, state)
        val privateScope = state.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        val localChannel = state.identity.channels.first { it.channelType == HER_CHANNEL_LOCAL }
        addMessages(coordinator, access, (1..6).map { index ->
            HerChatMessage(
                id = "m$index",
                content = "message-$index",
                createdAt = index * 1_000L,
                scopeId = privateScope.id,
                channelId = localChannel.id,
                conversationId = localChannel.id
            )
        })
        var calls = 0
        val manager = PrologueHerMemoryManager(coordinator) { _, _, _, _, _ ->
            calls++
            """{"memories":[{"content":"同一条","importance":3,"sourceMessageIds":["m1"]}],"events":[]}"""
        }
        val results = coroutineScope {
            listOf(
                async { manager.extract(access, "key", force = false) },
                async { manager.extract(access, "key", force = false) }
            ).awaitAll()
        }

        assertEquals(1, calls)
        assertEquals(1, results.count { it.committed })
        assertEquals(1, results.count { it.skipped })
        assertEquals(1, snapshot(coordinator).memories.size)
        assertEquals(1, snapshot(coordinator).memoryRevisions.size)

        // Simulate a stale extraction whose duplicate was committed while the model ran.
        var injected = false
        val staleManager = PrologueHerMemoryManager(coordinator) { _, _, _, _, _ ->
            if (!injected) {
                injected = true
                coordinator.addMemory(access, "已经存在", "fact", 3, false)
            }
            """{"memories":[{"content":"已经存在","importance":3,"sourceMessageIds":["m1"]}],"events":[]}"""
        }
        val stale = staleManager.extract(access, "key", force = true)
        assertTrue(stale.committed)
        assertEquals(0, stale.addedMemories)
        assertEquals(1, snapshot(coordinator).memories.count { it.content == "已经存在" })
    }

    @Test
    fun `qq private uses same private scope while group extraction stays in its own scope and other users cannot extract`() = runTest {
        val state = addGroup(addVerifiedQq(bootstrap(), "owner-openid"), "group-openid")
        val coordinator = PrologueHerStateCoordinator(FakeStorage(state))
        val privateScope = state.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        val qqChannel = state.identity.channels.first { it.channelType == HER_CHANNEL_QQ_PRIVATE }
        val qq = qqAccess(coordinator, state, "owner-openid")
        val local = localAccess(coordinator, state)
        addMessages(coordinator, local, listOf(
            HerChatMessage(
                id = "local-message",
                content = "local",
                createdAt = 1_000L,
                scopeId = privateScope.id,
                channelId = qqChannel.id,
                conversationId = qqChannel.id
            )
        ))
        val manager = PrologueHerMemoryManager(coordinator) { _, _, _, _, _ ->
            """{"memories":[{"content":"QQ 私人记忆","importance":3,"sourceMessageIds":["local-message"]}],"events":[]}"""
        }

        val outcome = manager.extract(qq, "key", force = true)
        assertTrue(outcome.committed)
        val stored = snapshot(coordinator)
        val memory = stored.memories.single()
        assertEquals(privateScope.id, memory.scopeId)
        assertEquals(qqChannel.id, memory.sourceChannelId)

        val group = groupAccess(coordinator, state, "group-openid")
        val groupScope = state.identity.scopes.first { it.type == HER_SCOPE_TYPE_GROUP }
        val groupChannel = state.identity.channels.first { it.channelType == HER_CHANNEL_QQ_GROUP }
        assertTrue(coordinator.updateWithAccess(group, reason = "test-group-seed") { current, _ ->
            current.copy(messages = current.messages + HerChatMessage(
                id = "group-message", role = "user", content = "群聊内容", source = "group",
                createdAt = 2_000L, scopeId = groupScope.id, channelId = groupChannel.id,
                conversationId = groupChannel.id, senderId = "member-1", senderName = "Alice"
            ))
        } is HerStateCommitResult.Committed)
        val groupManager = PrologueHerMemoryManager(coordinator) { _, _, _, _, _ ->
            """{"memories":[{"content":"群聊记忆","importance":3,"nature":"user_statement","sourceMessageIds":["group-message"]}],"events":[]}"""
        }
        val groupOutcome = groupManager.extract(group, "key", force = true)
        assertTrue(groupOutcome.committed)
        val afterGroup = snapshot(coordinator)
        val groupMemory = afterGroup.memories.single { it.scopeId == groupScope.id }
        assertEquals(groupScope.id, groupMemory.scopeId)
        assertEquals(HER_MEMORY_LIFECYCLE_ACTIVE, groupMemory.lifecycle)
        assertEquals(1, afterGroup.memories.count { it.scopeId == privateScope.id })
        assertFalse(PrologueHerRetrieval.recall(afterGroup, qq, "群聊记忆", null).memories.any { it.id == groupMemory.id })
        assertEquals(1, afterGroup.memories.count { it.scopeId == privateScope.id })

        val unknown = PrologueHerScopeResolver(coordinator).resolve(
            state.characterInstanceId,
            HER_CHANNEL_QQ_PRIVATE,
            "other-user"
        )
        assertFalse(unknown is HerScopeResolution.Granted)
    }

    @Test
    fun `multi source cross channel keeps source details and invalid ids are dropped`() = runTest {
        val state = addVerifiedQq(bootstrap(), "owner-openid")
        val coordinator = PrologueHerStateCoordinator(FakeStorage(state))
        val local = localAccess(coordinator, state)
        val privateScope = state.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        val localChannel = state.identity.channels.first { it.channelType == HER_CHANNEL_LOCAL }
        val qqChannel = state.identity.channels.first { it.channelType == HER_CHANNEL_QQ_PRIVATE }
        addMessages(coordinator, local, listOf(
            HerChatMessage(
                id = "local-message",
                content = "local",
                createdAt = 1_000L,
                scopeId = privateScope.id,
                channelId = localChannel.id,
                conversationId = localChannel.id
            ),
            HerChatMessage(
                id = "qq-message",
                content = "qq",
                createdAt = 2_000L,
                scopeId = privateScope.id,
                channelId = qqChannel.id,
                conversationId = qqChannel.id
            )
        ))
        val manager = PrologueHerMemoryManager(coordinator) { _, _, _, _, _ ->
            """{"memories":[{"content":"跨渠道","importance":3,"sourceMessageIds":["local-message","qq-message","missing"]}],"events":[]}"""
        }

        val outcome = manager.extract(local, "key", force = true)
        assertTrue(outcome.committed)
        val memory = snapshot(coordinator).memories.single()
        assertEquals(listOf("local-message", "qq-message"), memory.sourceMessageIds)
        assertEquals("", memory.sourceChannelId)
        assertEquals("", memory.sourceConversationId)
        assertEquals(
            listOf(localChannel.id, qqChannel.id),
            memory.sources.map { it.channelId }
        )

        val onlyInvalid = PrologueHerMemoryManager(coordinator) { _, _, _, _, _ ->
            """{"memories":[{"content":"无来源","importance":3,"sourceMessageIds":["missing"]}],"events":[]}"""
        }
        assertTrue(onlyInvalid.extract(local, "key", force = true).committed)
        val noSource = snapshot(coordinator).memories.first { it.content == "无来源" }
        assertTrue(noSource.sourceMessageIds.isEmpty())
        assertEquals(HER_PROVENANCE_UNKNOWN, noSource.provenanceStatus)
    }

    @Test
    fun `memory create confirm update revoke keep revision history and revoke is not recalled`() = runTest {
        val state = bootstrap()
        val coordinator = PrologueHerStateCoordinator(FakeStorage(state))
        val access = localAccess(coordinator, state)
        val manager = PrologueHerMemoryManager(coordinator)

        assertTrue(manager.addMemory(access, "原始记忆", "fact", 3, confirmed = false) is HerStateCommitResult.Committed)
        val created = snapshot(coordinator)
        val memoryId = created.memories.single().id
        assertEquals(HER_MEMORY_REVISION_ACTION_CREATE, created.memoryRevisions.single().action)

        assertTrue(manager.confirmMemory(access, memoryId, true) is HerStateCommitResult.Committed)
        assertEquals(HER_MEMORY_REVISION_ACTION_CONFIRM, snapshot(coordinator).memoryRevisions.last().action)
        assertTrue(snapshot(coordinator).memories.single().userConfirmed)

        assertTrue(manager.updateMemory(access, memoryId, "纠正后的记忆", "fact", 4, true) is HerStateCommitResult.Committed)
        val updated = snapshot(coordinator)
        assertEquals("纠正后的记忆", updated.memories.single().content)
        assertEquals(listOf(
            HER_MEMORY_REVISION_ACTION_CREATE,
            HER_MEMORY_REVISION_ACTION_CONFIRM,
            HER_MEMORY_REVISION_ACTION_UPDATE
        ), updated.memoryRevisions.map { it.action })
        assertEquals("原始记忆", updated.memoryRevisions.first().content)

        assertTrue(manager.revokeMemory(access, memoryId, "user deleted") is HerStateCommitResult.Committed)
        val revoked = snapshot(coordinator)
        assertEquals(1, revoked.memories.size)
        assertNotNull(revoked.memories.single().revokedAt)
        assertEquals(HER_MEMORY_REVISION_ACTION_REVOKE, revoked.memoryRevisions.last().action)
        assertTrue(revoked.memoryRevisions.any { it.content == "纠正后的记忆" })

        val recall = PrologueHerRetrieval.recall(revoked, access, "纠正后的记忆", queryVector = null)
        assertTrue(recall.memories.none { it.id == memoryId })
    }

    @Test
    fun `self version keeps only valid evidence and does not invent confirmed facts`() = runTest {
        val state = bootstrap()
        val coordinator = PrologueHerStateCoordinator(FakeStorage(state))
        val access = localAccess(coordinator, state)
        val privateScope = state.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        val localChannel = state.identity.channels.first { it.channelType == HER_CHANNEL_LOCAL }
        addMessages(coordinator, access, listOf(
            HerChatMessage(
                id = "m1",
                content = "source",
                createdAt = 1_000L,
                scopeId = privateScope.id,
                channelId = localChannel.id,
                conversationId = localChannel.id
            )
        ))
        assertTrue(coordinator.addMemory(access, "memory", "fact", 3, true) is HerStateCommitResult.Committed)
        val memoryId = (coordinator.snapshot() as HerStateReadResult.Success).state.memories.single().id
        val result = coordinator.recordSelfVersion(
            access = access,
            content = "新的自述",
            note = "user confirmed",
            sourceMemoryIds = listOf(memoryId, "missing-memory"),
            sourceEventIds = listOf("missing-event"),
            sourceDiaryId = "missing-diary",
            sourceMessageIds = listOf("m1", "missing-message"),
            now = 50L
        )
        assertTrue(result is HerStateCommitResult.Committed)
        val self = (coordinator.snapshot() as HerStateReadResult.Success).state.selfVersions.single()
        assertEquals(listOf(memoryId), self.sourceMemoryIds)
        assertTrue(self.sourceEventIds.isEmpty())
        assertNull(self.sourceDiaryId)
        assertEquals(listOf("m1"), self.sourceMessageIds)
        assertEquals(HER_PROVENANCE_APPROXIMATE, self.provenanceStatus)
        assertEquals("user confirmed", self.note)
    }

    @Test
    fun `revision cap trims oldest and records an audit`() {
        val revisions = (1..5).map { index ->
            HerMemoryRevision(
                id = "rev$index",
                memoryId = "mem",
                content = "v$index",
                createdAt = index.toLong()
            )
        }
        val (trimmed, audits) = trimMemoryRevisions(
            revisions = revisions,
            audits = emptyList(),
            now = 10L,
            maxRecords = 10,
            maxPerMemory = 2,
            maxAudits = 10
        )
        assertEquals(listOf("rev4", "rev5"), trimmed.map { it.id })
        assertEquals(3, audits.single().removedCount)
        assertEquals(2, audits.single().remainingCount)
    }

    @Test
    fun `missing source messages are marked unavailable without losing ids`() {
        val state = bootstrap()
        val privateScope = state.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        val memory = HerMemory(
            id = "m",
            content = "memory",
            scopeId = privateScope.id,
            sourceMessageIds = listOf("gone"),
            provenanceStatus = HER_PROVENANCE_APPROXIMATE
        )
        val withMemory = state.copy(memories = listOf(memory))
        val marked = withMemory.markUnavailableCognitionSources()
        assertEquals(listOf("gone"), marked.memories.single().sourceMessageIds)
        assertEquals(HER_PROVENANCE_UNAVAILABLE, marked.memories.single().provenanceStatus)
    }

    @Test
    fun `diary upsert merges same day sources and reflection validates sources`() = runTest {
        val state = bootstrap()
        val coordinator = PrologueHerStateCoordinator(FakeStorage(state))
        val access = localAccess(coordinator, state)
        val privateScope = state.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        val localChannel = state.identity.channels.first { it.channelType == HER_CHANNEL_LOCAL }
        addMessages(coordinator, access, listOf(
            HerChatMessage(
                id = "m1",
                content = "first",
                createdAt = 1_000L,
                scopeId = privateScope.id,
                channelId = localChannel.id,
                conversationId = localChannel.id
            ),
            HerChatMessage(
                id = "m2",
                content = "second",
                createdAt = 2_000L,
                scopeId = privateScope.id,
                channelId = localChannel.id,
                conversationId = localChannel.id
            )
        ))
        val manager = PrologueHerMemoryManager(coordinator)
        assertTrue(manager.upsertDiary(access, "2026-12-21", "第一版", listOf("m1"), now = 10L) is HerStateCommitResult.Committed)
        assertTrue(manager.upsertDiary(access, "2026-12-21", "第二版", listOf("m2"), now = 20L) is HerStateCommitResult.Committed)
        val diary = snapshot(coordinator).diaries.single()
        assertEquals("第二版", diary.content)
        assertEquals(listOf("m1", "m2"), diary.sourceMessageIds)
        assertEquals(10L, diary.createdAt)
        assertEquals(20L, diary.updatedAt)
        assertEquals(listOf("m1", "m2"), diary.sources.map { it.messageId })

        assertTrue(manager.addMemory(access, "可用于反思的记忆", "fact", 3, true) is HerStateCommitResult.Committed)
        val memoryId = snapshot(coordinator).memories.single().id
        val reflection = coordinator.recordReflection(
            access = access,
            periodStart = 1L,
            periodEnd = 100L,
            content = "反思内容",
            sourceMemoryIds = listOf(memoryId, "missing-memory"),
            sourceEventIds = listOf("missing-event"),
            now = 100L
        )
        assertTrue(reflection is HerStateCommitResult.Committed)
        val saved = snapshot(coordinator).reflections.single()
        assertEquals(listOf(memoryId), saved.sourceMemoryIds)
        assertTrue(saved.sourceEventIds.isEmpty())
        assertEquals(HER_PROVENANCE_APPROXIMATE, saved.provenanceStatus)

        val invalid = coordinator.recordReflection(
            access = access,
            periodStart = 1L,
            periodEnd = 200L,
            content = "不应保存",
            sourceMemoryIds = listOf("missing-memory"),
            sourceEventIds = listOf("missing-event"),
            now = 200L
        )
        assertTrue(invalid is HerStateCommitResult.Committed)
        assertEquals(1, snapshot(coordinator).reflections.size)
    }

    @Test
    fun `diary retry policy allows only bounded attempts per day`() {
        val today = "2026-12-21"
        assertTrue(PrologueHerDiaryAttemptPolicy.canAttempt(null, 0, today))
        assertTrue(PrologueHerDiaryAttemptPolicy.canAttempt(today, 2, today))
        assertFalse(PrologueHerDiaryAttemptPolicy.canAttempt(today, 3, today))
        assertTrue(PrologueHerDiaryAttemptPolicy.canAttempt("2026-12-20", 3, today))
        assertEquals(1, PrologueHerDiaryAttemptPolicy.nextAttempts("2026-12-20", 3, today))
        assertEquals(3, PrologueHerDiaryAttemptPolicy.nextAttempts(today, 2, today))
    }

    @Test
    fun `more than sixteen pending messages are paginated from the earliest message`() = runTest {
        val state = bootstrap()
        val coordinator = PrologueHerStateCoordinator(FakeStorage(state))
        val access = localAccess(coordinator, state)
        val privateScope = state.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        val localChannel = state.identity.channels.first { it.channelType == HER_CHANNEL_LOCAL }
        addMessages(coordinator, access, (1..20).map { index ->
            HerChatMessage(
                id = "m" + index.toString().padStart(2, '0'),
                content = "message-$index",
                createdAt = index.toLong(),
                scopeId = privateScope.id,
                channelId = localChannel.id,
                conversationId = localChannel.id
            )
        })
        val prompts = ArrayList<String>()
        val manager = PrologueHerMemoryManager(coordinator) { _, _, _, prompt, _ ->
            prompts += prompt
            """{"memories":[],"events":[]}"""
        }

        val first = manager.extract(access, "key", force = false)
        assertTrue(first.committed)
        val afterFirst = snapshot(coordinator)
        assertEquals(16L, afterFirst.memoryExtractionCursors.single().lastExtractedMessageAt)
        assertEquals("m16", afterFirst.memoryExtractionCursors.single().lastExtractedMessageId)
        assertTrue("[m01]" in prompts.first())
        assertTrue("[m16]" in prompts.first())
        assertFalse("[m17]" in prompts.first())

        addMessages(coordinator, access, listOf(
            HerChatMessage(
                id = "m21",
                content = "message-21",
                createdAt = 21L,
                scopeId = privateScope.id,
                channelId = localChannel.id,
                conversationId = localChannel.id
            ),
            HerChatMessage(
                id = "m22",
                content = "message-22",
                createdAt = 22L,
                scopeId = privateScope.id,
                channelId = localChannel.id,
                conversationId = localChannel.id
            )
        ))
        val second = manager.extract(access, "key", force = false)
        assertTrue(second.committed)
        val afterSecond = snapshot(coordinator)
        assertEquals(22L, afterSecond.memoryExtractionCursors.single().lastExtractedMessageAt)
        assertEquals("m22", afterSecond.memoryExtractionCursors.single().lastExtractedMessageId)
        assertEquals(2, prompts.size)
        assertTrue("[m17]" in prompts.last())
        assertTrue("[m22]" in prompts.last())
        assertFalse("[m16]" in prompts.last())
    }

    @Test
    fun `same timestamp messages are paginated by message id without skipping`() = runTest {
        val state = bootstrap()
        val coordinator = PrologueHerStateCoordinator(FakeStorage(state))
        val access = localAccess(coordinator, state)
        val privateScope = state.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        val localChannel = state.identity.channels.first { it.channelType == HER_CHANNEL_LOCAL }
        addMessages(coordinator, access, (1..17).map { index ->
            HerChatMessage(
                id = "m" + index.toString().padStart(2, '0'),
                content = "same-time-$index",
                createdAt = 1_000L,
                scopeId = privateScope.id,
                channelId = localChannel.id,
                conversationId = localChannel.id
            )
        })
        val prompts = ArrayList<String>()
        val manager = PrologueHerMemoryManager(coordinator) { _, _, _, prompt, _ ->
            prompts += prompt
            """{"memories":[],"events":[]}"""
        }

        assertTrue(manager.extract(access, "key", force = false).committed)
        val afterFirst = snapshot(coordinator)
        assertEquals(1_000L, afterFirst.memoryExtractionCursors.single().lastExtractedMessageAt)
        assertEquals("m16", afterFirst.memoryExtractionCursors.single().lastExtractedMessageId)
        assertTrue("[m01]" in prompts.first())
        assertTrue("[m16]" in prompts.first())
        assertFalse("[m17]" in prompts.first())

        assertTrue(manager.extract(access, "key", force = true).committed)
        val afterSecond = snapshot(coordinator)
        assertEquals(1_000L, afterSecond.memoryExtractionCursors.single().lastExtractedMessageAt)
        assertEquals("m17", afterSecond.memoryExtractionCursors.single().lastExtractedMessageId)
        assertEquals(2, prompts.size)
        assertTrue("[m17]" in prompts.last())
        assertFalse("[m01]" in prompts.last())
    }

    @Test
    fun `overlong earliest message is fully chunked before cursor advances`() = runTest {
        val state = bootstrap()
        val coordinator = PrologueHerStateCoordinator(FakeStorage(state))
        val access = localAccess(coordinator, state)
        val privateScope = state.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        val localChannel = state.identity.channels.first { it.channelType == HER_CHANNEL_LOCAL }
        val longContent = "A".repeat(9_000)
        addMessages(coordinator, access, listOf(
            HerChatMessage(
                id = "long",
                content = longContent,
                createdAt = 1L,
                scopeId = privateScope.id,
                channelId = localChannel.id,
                conversationId = localChannel.id
            )
        ))
        val prompts = ArrayList<String>()
        val manager = PrologueHerMemoryManager(coordinator) { _, _, _, prompt, _ ->
            prompts += prompt
            """{"memories":[],"events":[]}"""
        }
        val expectedChunks = HerChatMessage(id = "long", content = longContent).splitForExtraction()
        assertTrue(expectedChunks.size > 1)

        val outcome = manager.extract(access, "key", force = true)

        assertTrue(outcome.committed)
        val cursor = snapshot(coordinator).memoryExtractionCursors.single()
        assertEquals("long", cursor.lastExtractedMessageId)
        assertEquals(1L, cursor.lastExtractedMessageAt)
        assertEquals(expectedChunks.size, prompts.size)
        expectedChunks.forEach { chunk ->
            assertTrue(prompts.any { it.contains(chunk.content) })
        }
        assertTrue(prompts.all { "[long]" in it })
    }

    @Test
    fun `normal messages after overlong message are processed in the same batch`() = runTest {
        val state = bootstrap()
        val coordinator = PrologueHerStateCoordinator(FakeStorage(state))
        val access = localAccess(coordinator, state)
        val privateScope = state.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        val localChannel = state.identity.channels.first { it.channelType == HER_CHANNEL_LOCAL }
        val longContent = "B".repeat(9_000)
        val normalMessages = (1..5).map { index ->
            HerChatMessage(
                id = "n$index",
                content = "normal-$index",
                createdAt = (index + 1).toLong(),
                scopeId = privateScope.id,
                channelId = localChannel.id,
                conversationId = localChannel.id
            )
        }
        addMessages(coordinator, access, listOf(
            HerChatMessage(
                id = "long",
                content = longContent,
                createdAt = 1L,
                scopeId = privateScope.id,
                channelId = localChannel.id,
                conversationId = localChannel.id
            )
        ) + normalMessages)
        val prompts = ArrayList<String>()
        val manager = PrologueHerMemoryManager(coordinator) { _, _, _, prompt, _ ->
            prompts += prompt
            """{"memories":[],"events":[]}"""
        }
        val expectedChunks = HerChatMessage(id = "long", content = longContent).splitForExtraction()

        val outcome = manager.extract(access, "key", force = false)

        assertTrue(outcome.committed)
        val cursor = snapshot(coordinator).memoryExtractionCursors.single()
        assertEquals("n5", cursor.lastExtractedMessageId)
        assertEquals(6L, cursor.lastExtractedMessageAt)
        assertEquals(expectedChunks.size + 1, prompts.size)
        expectedChunks.forEach { chunk ->
            assertTrue(prompts.any { it.contains(chunk.content) })
        }
        val restPrompt = prompts.last()
        normalMessages.forEach { message -> assertTrue("[${message.id}]" in restPrompt) }
    }

    @Test
    fun `cursor does not pass a second overlong message`() = runTest {
        val state = bootstrap()
        val coordinator = PrologueHerStateCoordinator(FakeStorage(state))
        val access = localAccess(coordinator, state)
        val privateScope = state.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        val localChannel = state.identity.channels.first { it.channelType == HER_CHANNEL_LOCAL }
        val longContent = "C".repeat(9_000)
        addMessages(coordinator, access, listOf(
            HerChatMessage(
                id = "long1",
                content = longContent,
                createdAt = 1L,
                scopeId = privateScope.id,
                channelId = localChannel.id,
                conversationId = localChannel.id
            ),
            HerChatMessage(
                id = "long2",
                content = longContent,
                createdAt = 2L,
                scopeId = privateScope.id,
                channelId = localChannel.id,
                conversationId = localChannel.id
            ),
            HerChatMessage(
                id = "n1",
                content = "normal-1",
                createdAt = 3L,
                scopeId = privateScope.id,
                channelId = localChannel.id,
                conversationId = localChannel.id
            )
        ))
        val prompts = ArrayList<String>()
        val manager = PrologueHerMemoryManager(coordinator) { _, _, _, prompt, _ ->
            prompts += prompt
            """{"memories":[],"events":[]}"""
        }

        assertTrue(manager.extract(access, "key", force = true).committed)
        val afterFirst = snapshot(coordinator).memoryExtractionCursors.single()
        assertEquals("long1", afterFirst.lastExtractedMessageId)
        assertTrue(prompts.none { "[long2]" in it })
        assertTrue(prompts.none { "[n1]" in it })

        assertTrue(manager.extract(access, "key", force = true).committed)
        val afterSecond = snapshot(coordinator).memoryExtractionCursors.single()
        assertEquals("n1", afterSecond.lastExtractedMessageId)
        assertTrue(prompts.any { "[long2]" in it })
        assertTrue(prompts.any { "[n1]" in it })
    }

    @Test
    fun `emoji at the chunk boundary is never split into isolated surrogates`() {
        val id = "long"
        val prefix = "[$id] ".length + "用户".length + 1
        val maxContent = HER_EXTRACTION_TRANSCRIPT_MAX_CHARS - prefix
        val original = "a".repeat(maxContent - 1) + "😀" + "b".repeat(10)
        val message = HerChatMessage(id = id, content = original)

        val chunks = message.splitForExtraction()

        assertEquals(2, chunks.size)
        assertTrue(chunks.all { it.id == id })
        assertTrue(chunks.all { it.extractionTranscriptLineLength() <= HER_EXTRACTION_TRANSCRIPT_MAX_CHARS })
        assertTrue(chunks.none { hasUnpairedSurrogate(it.content) })
        assertEquals(original, chunks.joinToString("") { it.content })
        assertEquals("a".repeat(maxContent - 1), chunks.first().content)
        assertEquals("😀" + "b".repeat(10), chunks.last().content)
    }

    @Test
    fun `missing or wrong typed arrays and invalid json do not advance cursor`() = runTest {
        val state = bootstrap()
        val coordinator = PrologueHerStateCoordinator(FakeStorage(state))
        val access = localAccess(coordinator, state)
        val privateScope = state.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        val localChannel = state.identity.channels.first { it.channelType == HER_CHANNEL_LOCAL }
        addMessages(coordinator, access, (1..6).map { index ->
            HerChatMessage(
                id = "m$index",
                content = "message-$index",
                createdAt = index.toLong(),
                scopeId = privateScope.id,
                channelId = localChannel.id,
                conversationId = localChannel.id
            )
        })
        val responses = ArrayDeque(listOf(
            """{"memories":[]}""",
            """{"events":[]}""",
            """{"memories":{},"events":[]}""",
            """{"memories":[],"events":"bad"}""",
            """not json"""
        ))
        val manager = PrologueHerMemoryManager(coordinator) { _, _, _, _, _ ->
            responses.removeFirst()
        }

        repeat(5) {
            val outcome = manager.extract(access, "key", force = true)
            assertFalse(outcome.committed)
            val current = snapshot(coordinator)
            assertTrue(current.memoryExtractionCursors.isEmpty())
            assertTrue(current.memories.isEmpty())
        }
    }

    @Test
    fun `self diary source requires same scope and is unavailable when removed`() {
        val state = bootstrap()
        val privateScope = state.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        val self = HerSelfVersion(
            id = "self",
            content = "self",
            scopeId = privateScope.id,
            sourceDiaryId = "diary",
            provenanceStatus = HER_PROVENANCE_APPROXIMATE
        )
        val validDiary = HerDiary(id = "diary", content = "d", scopeId = privateScope.id)

        val valid = state.copy(
            diaries = listOf(validDiary),
            selfVersions = listOf(self)
        ).markUnavailableCognitionSources()
        assertEquals(HER_PROVENANCE_APPROXIMATE, valid.selfVersions.single().provenanceStatus)

        val deleted = state.copy(
            diaries = emptyList(),
            selfVersions = listOf(self)
        ).markUnavailableCognitionSources()
        assertEquals(HER_PROVENANCE_UNAVAILABLE, deleted.selfVersions.single().provenanceStatus)

        val otherScope = state.copy(
            diaries = listOf(validDiary.copy(scopeId = "other-scope")),
            selfVersions = listOf(self)
        ).markUnavailableCognitionSources()
        assertEquals(HER_PROVENANCE_UNAVAILABLE, otherScope.selfVersions.single().provenanceStatus)
    }

    private fun hasUnpairedSurrogate(text: String): Boolean {
        var index = 0
        while (index < text.length) {
            val value = text[index]
            when {
                Character.isHighSurrogate(value) -> {
                    if (index + 1 >= text.length || !Character.isLowSurrogate(text[index + 1])) return true
                    index += 2
                }
                Character.isLowSurrogate(value) -> return true
                else -> index++
            }
        }
        return false
    }

    private suspend fun addMessages(
        coordinator: PrologueHerStateCoordinator,
        access: HerAccessContext,
        messages: List<HerChatMessage>
    ) {
        val result = coordinator.updateWithAccess(access, reason = "test.seed") { state, _ ->
            state.copy(messages = state.messages + messages)
        }
        assertTrue(result is HerStateCommitResult.Committed)
    }

    private suspend fun snapshot(coordinator: PrologueHerStateCoordinator): HerState =
        (coordinator.snapshot() as HerStateReadResult.Success).state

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

    private suspend fun localAccess(
        coordinator: PrologueHerStateCoordinator,
        state: HerState
    ): HerAccessContext = (PrologueHerScopeResolver(coordinator).resolve(
        state.characterInstanceId,
        HER_CHANNEL_LOCAL,
        HER_LOCAL_EXTERNAL_ID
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

    private suspend fun groupAccess(
        coordinator: PrologueHerStateCoordinator,
        state: HerState,
        groupId: String
    ): HerAccessContext = (PrologueHerScopeResolver(coordinator).resolve(
        state.characterInstanceId,
        HER_CHANNEL_QQ_GROUP,
        groupId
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
