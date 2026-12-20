package com.dsh.unzip.ui.her

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.format.DateTimeFormatter

class PrologueHerPhase5PromptTest {
    @Test
    fun `private formal prompt gets cognition while group and no access never see private relationship`() = runTest {
        val base = addGroup(bootstrap(), "group-openid")
        val privateScope = base.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        val groupScope = base.identity.scopes.first { it.type == HER_SCOPE_TYPE_GROUP }
        val state = base.copy(
            persona = HerPersona(
                name = "她",
                relationship = "private relationship text",
                relationshipPrinciples = "generic principle text"
            ),
            diaries = listOf(
                HerDiary(date = "2026-12-21", content = "private diary text", scopeId = privateScope.id),
                HerDiary(date = "2026-12-21", content = "group diary text", scopeId = groupScope.id)
            ),
            selfVersions = listOf(
                HerSelfVersion(content = "private self text", scopeId = privateScope.id),
                HerSelfVersion(content = "group self text", scopeId = groupScope.id)
            ),
            reflections = listOf(
                HerReflection(
                    periodStart = 1L,
                    periodEnd = 2L,
                    content = "private reflection text",
                    scopeId = privateScope.id
                ),
                HerReflection(
                    periodStart = 1L,
                    periodEnd = 2L,
                    content = "group reflection text",
                    scopeId = groupScope.id
                )
            )
        )
        val coordinator = PrologueHerStateCoordinator(FakeStorage(state))
        val privateAccess = localAccess(coordinator, state)
        val groupAccess = groupAccess(coordinator, state, "group-openid")

        val privateFormal = PrologueHerAi.buildFormalMessages(
            state = state,
            query = "hello",
            userImages = emptyList(),
            history = emptyList(),
            dynamic = state.dynamicState,
            recall = HerRecall(),
            samples = emptyList(),
            decision = HerDecision(),
            access = privateAccess
        ).first().content
        assertTrue(privateFormal.contains("private relationship text"))
        assertTrue(privateFormal.contains("generic principle text"))
        assertTrue(privateFormal.contains("private diary text"))
        assertTrue(privateFormal.contains("private self text"))
        assertTrue(privateFormal.contains("private reflection text"))
        assertTrue(privateFormal.contains("不代表用户已经确认的客观事实"))

        val groupFormal = PrologueHerAi.buildFormalMessages(
            state = state,
            query = "hello",
            userImages = emptyList(),
            history = emptyList(),
            dynamic = state.dynamicState,
            recall = HerRecall(),
            samples = emptyList(),
            decision = HerDecision(),
            access = groupAccess
        ).first().content
        assertFalse(groupFormal.contains("private relationship text"))
        assertFalse(groupFormal.contains("private diary text"))
        assertFalse(groupFormal.contains("private self text"))
        assertFalse(groupFormal.contains("private reflection text"))
        assertTrue(groupFormal.contains("generic principle text"))

        val groupDecision = PrologueHerAi.buildDecisionMessages(
            state = state,
            query = "hello",
            history = emptyList(),
            dynamic = state.dynamicState,
            recall = HerRecall(),
            access = groupAccess
        ).joinToString("\n") { it.content }
        assertFalse(groupDecision.contains("private relationship text"))
        assertFalse(groupDecision.contains("private diary text"))
        assertTrue(groupDecision.contains("generic principle text"))

        val privateDecision = PrologueHerAi.buildDecisionMessages(
            state = state,
            query = "hello",
            history = emptyList(),
            dynamic = state.dynamicState,
            recall = HerRecall(),
            access = privateAccess
        ).joinToString("\n") { it.content }
        assertTrue(privateDecision.contains("private relationship text"))
        assertFalse(privateDecision.contains("private diary text"))

        val noAccess = PrologueHerAi.buildFormalMessages(
            state = state,
            query = "hello",
            userImages = emptyList(),
            history = emptyList(),
            dynamic = state.dynamicState,
            recall = HerRecall(),
            samples = emptyList(),
            decision = HerDecision(),
            access = null
        ).first().content
        assertFalse(noAccess.contains("private relationship text"))
        assertFalse(noAccess.contains("private diary text"))
    }

    @Test
    fun `long term cognition is capped per item and total`() = runTest {
        val base = bootstrap()
        val privateScope = base.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        val state = base.copy(
            diaries = listOf(
                HerDiary(date = "2026-12-21", content = "d".repeat(1_000), scopeId = privateScope.id)
            ),
            selfVersions = listOf(
                HerSelfVersion(content = "s".repeat(1_000), scopeId = privateScope.id)
            ),
            reflections = listOf(
                HerReflection(
                    periodStart = 1L,
                    periodEnd = 2L,
                    content = "r".repeat(1_000),
                    scopeId = privateScope.id
                )
            )
        )
        val access = localAccess(PrologueHerStateCoordinator(FakeStorage(state)), state)
        val cognition = PrologueHerScopePrompt.longTermCognition(state, access)

        assertEquals(HER_COGNITION_ITEM_MAX_CHARS, cognition.diary!!.length)
        assertEquals(HER_COGNITION_ITEM_MAX_CHARS, cognition.self!!.length)
        assertEquals(HER_COGNITION_ITEM_MAX_CHARS, cognition.reflection!!.length)
        assertTrue(cognition.totalChars <= HER_COGNITION_CONTEXT_MAX_CHARS)
        assertTrue(PrologueHerScopePrompt.longTermCognition(state, null).isEmpty)
    }

    @Test
    fun `diary input does not fall back to old messages and returns exact source ids`() = runTest {
        val base = bootstrap()
        val privateScope = base.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        val localChannel = base.identity.channels.first { it.channelType == HER_CHANNEL_LOCAL }
        val today = LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE)
        val now = System.currentTimeMillis()
        val state = base.copy(
            messages = listOf(
                HerChatMessage(
                    id = "old",
                    content = "old message",
                    createdAt = now - 2 * 86_400_000L,
                    scopeId = privateScope.id,
                    channelId = localChannel.id,
                    conversationId = localChannel.id
                ),
                HerChatMessage(
                    id = "today",
                    content = "today message",
                    createdAt = now,
                    scopeId = privateScope.id,
                    channelId = localChannel.id,
                    conversationId = localChannel.id
                )
            )
        )
        val access = localAccess(PrologueHerStateCoordinator(FakeStorage(state)), state)

        val todayInput = PrologueHerScopePrompt.diaryInput(state, access, today)
        assertTrue(todayInput.transcript.contains("today message"))
        assertFalse(todayInput.transcript.contains("old message"))
        assertEquals(listOf("today"), todayInput.messages.map { it.id })

        val emptyDay = PrologueHerScopePrompt.diaryInput(state, access, "2000-01-01")
        assertTrue(emptyDay.transcript.isBlank())
        assertTrue(emptyDay.messages.isEmpty())
    }

    @Test
    fun `reflection input only includes the authorized period and scope`() = runTest {
        val base = bootstrap()
        val privateScope = base.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        val now = System.currentTimeMillis()
        val state = base.copy(
            memories = listOf(
                HerMemory(
                    id = "old-memory",
                    content = "old",
                    occurredAt = now - 30 * 86_400_000L,
                    scopeId = privateScope.id
                ),
                HerMemory(
                    id = "new-memory",
                    content = "new",
                    occurredAt = now - 86_400_000L,
                    scopeId = privateScope.id
                )
            ),
            events = listOf(
                HerEvent(
                    id = "old-event",
                    summary = "old",
                    occurredAt = now - 30 * 86_400_000L,
                    scopeId = privateScope.id
                ),
                HerEvent(
                    id = "new-event",
                    summary = "new",
                    occurredAt = now - 86_400_000L,
                    scopeId = privateScope.id
                )
            )
        )
        val access = localAccess(PrologueHerStateCoordinator(FakeStorage(state)), state)
        val input = PrologueHerScopePrompt.reflectionInput(state, access, now)

        assertEquals(listOf("new-memory"), input.memories.map { it.id })
        assertEquals(listOf("new-event"), input.events.map { it.id })
        assertTrue(input.periodStart <= now)
        assertEquals(now, input.periodEnd)
    }

    @Test
    fun `self input returns evidence ids and extraction input honors since cursor`() = runTest {
        val base = bootstrap()
        val privateScope = base.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        val localChannel = base.identity.channels.first { it.channelType == HER_CHANNEL_LOCAL }
        val state = base.copy(
            messages = listOf(
                HerChatMessage(
                    id = "old",
                    content = "old",
                    createdAt = 1_000L,
                    scopeId = privateScope.id,
                    channelId = localChannel.id,
                    conversationId = localChannel.id
                ),
                HerChatMessage(
                    id = "new",
                    content = "new",
                    createdAt = 5_000L,
                    scopeId = privateScope.id,
                    channelId = localChannel.id,
                    conversationId = localChannel.id
                )
            ),
            memories = listOf(HerMemory(id = "mem", content = "m", scopeId = privateScope.id)),
            events = listOf(HerEvent(id = "evt", summary = "e", scopeId = privateScope.id)),
            diaries = listOf(HerDiary(id = "diary", date = "2026-12-21", content = "d", scopeId = privateScope.id))
        )
        val access = localAccess(PrologueHerStateCoordinator(FakeStorage(state)), state)
        val self = PrologueHerScopePrompt.selfInput(state, access)
        assertEquals(listOf("mem"), self.sourceMemoryIds)
        assertEquals(listOf("evt"), self.sourceEventIds)
        assertEquals("diary", self.sourceDiaryId)
        assertTrue("new" in self.sourceMessageIds)

        val extraction = PrologueHerScopePrompt.extractionInput(
            state = state,
            access = access,
            auto = false,
            query = "",
            since = 3_000L
        )
        assertEquals(listOf("new"), extraction.transcriptMessages.map { it.id })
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

    private class FakeStorage(initial: HerState) : HerStateStorage {
        private var state = initial
        override suspend fun load(): HerStateReadResult = HerStateReadResult.Success(state)
        override suspend fun save(state: HerState): Result<Unit> {
            this.state = state
            return Result.success(Unit)
        }
        override suspend fun backup(prefix: String): Result<Unit> = Result.success(Unit)
    }
}
