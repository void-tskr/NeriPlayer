package com.dsh.unzip.ui.her

import com.google.gson.GsonBuilder
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class CogFakeStateStorage(var state: HerState) : HerStateStorage {
    var saves = 0
    var failSaves = false
    override suspend fun load(): HerStateReadResult = HerStateReadResult.Success(state)
    override suspend fun save(state: HerState): Result<Unit> {
        saves++
        if (failSaves) return Result.failure(IllegalStateException("disk full"))
        this.state = state
        return Result.success(Unit)
    }
    override suspend fun backup(prefix: String): Result<Unit> = Result.success(Unit)
    override suspend fun eraseDerived(tombstone: HerMemoryErasureTombstone, committedState: HerState): Result<Unit> = Result.success(Unit)
}

private class CogTaskStorage(var state: HerMemoryWorkState = HerMemoryWorkState()) : HerMemoryTaskStorage {
    override suspend fun load(): Result<HerMemoryWorkState> = Result.success(state)
    override suspend fun save(state: HerMemoryWorkState): Result<Unit> { this.state = state; return Result.success(Unit) }
}

private class CogGraphStorage(var bundle: HerMemoryGraphBundle = HerMemoryGraphBundle()) : HerMemoryGraphStorage {
    override suspend fun load(): Result<HerMemoryGraphBundle> = Result.success(bundle)
    override suspend fun save(bundle: HerMemoryGraphBundle): Result<Unit> { this.bundle = bundle; return Result.success(Unit) }
}

private class CogIdentityCipher : PrologueHerCipher {
    override fun encrypt(plain: ByteArray): ByteArray = plain
    override fun decrypt(blob: ByteArray): ByteArray = blob
}

class PrologueHerCognitionIntegrationTest {
    private fun base(): HerState = PrologueHerIdentityBootstrap.ensureLocalIdentity(HerState())
    private fun privateScope(state: HerState) = state.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
    private fun localAccess(state: HerState) = (resolveScopeInState(
        state, state.characterInstanceId, HER_CHANNEL_LOCAL, HER_LOCAL_EXTERNAL_ID
    ) as HerScopeResolution.Granted).access

    private fun chatState(scope: HerScope): HerState = base().copy(
        identity = base().identity.copy(scopes = base().identity.scopes + scope)
    )

    @Test
    fun `input event applies once from latest state and reply failure restart preserves emotion`() = runTest {
        val base = base()
        val storage = CogFakeStateStorage(base)
        val coordinator = PrologueHerStateCoordinator(storage)
        val access = localAccess(base)
        val scopeId = access.scopeId ?: error("no scope")
        val before = (coordinator.snapshot() as HerStateReadResult.Success).state
        assertTrue(coordinator.applyCognitionInput(
            access, eventId = "msg-1", text = "今天真的很开心，谢谢你",
            sourceMessageId = "msg-1", now = 10_000L
        ) is HerStateCommitResult.Committed)
        val afterFirst = (coordinator.snapshot() as HerStateReadResult.Success).state
        val dimsFirst = afterFirst.cognition.scopes.getValue(scopeId).emotion.dims
        assertTrue((dimsFirst["喜"] ?: 0f) > 0f)
        assertTrue("msg-1" in afterFirst.cognition.scopes.getValue(scopeId).processedEvents)
        assertTrue(afterFirst.cognition.scopes.getValue(scopeId).memoryLinks.isNotEmpty())
        assertTrue(afterFirst.cognition.scopes.getValue(scopeId).selfModel.predictions.isNotEmpty())
        // Same event id is idempotent, even after another independent settings update.
        assertTrue(coordinator.updateWithAccess(access, reason = "settings-change") { state, _ ->
            state.copy(settings = state.settings.copy(backgroundEnabled = state.settings.backgroundEnabled))
        } is HerStateCommitResult.Committed)
        assertTrue(coordinator.applyCognitionInput(
            access, eventId = "msg-1", text = "今天真的很开心，谢谢你",
            sourceMessageId = "msg-1", now = 11_000L
        ) is HerStateCommitResult.Committed)
        val afterDuplicate = (coordinator.snapshot() as HerStateReadResult.Success).state
        assertEquals(dimsFirst, afterDuplicate.cognition.scopes.getValue(scopeId).emotion.dims)
        assertEquals(1, afterDuplicate.cognition.scopes.getValue(scopeId).processedEvents.count { it == "msg-1" })
        assertTrue(afterDuplicate.stateRevision > before.stateRevision)

        // A second event commits independently; no reply message needed for emotion persistence.
        assertTrue(coordinator.applyCognitionInput(
            access, eventId = "msg-2", text = "现在有点难过和委屈",
            sourceMessageId = "msg-2", now = 20_000L
        ) is HerStateCommitResult.Committed)
        val afterSecond = (coordinator.snapshot() as HerStateReadResult.Success).state
        // Simulate reply failure by never writing an assistant message; only user messages exist.
        assertTrue(afterSecond.messages.none { it.role == "assistant" })
        assertTrue((afterSecond.cognition.scopes.getValue(scopeId).emotion.dims["悲"] ?: 0f) > 0f)
        // Restart: new coordinator from persisted storage restores cognition and processed keys.
        val restarted = PrologueHerStateCoordinator(storage)
        assertTrue(restarted.load() is HerStateReadResult.Success)
        val reloaded = (restarted.snapshot() as HerStateReadResult.Success).state
        assertEquals(afterSecond.cognition, reloaded.cognition)
        assertTrue(restarted.applyCognitionInput(
            access, eventId = "msg-2", text = "现在有点难过和委屈",
            sourceMessageId = "msg-2", now = 30_000L
        ) is HerStateCommitResult.Committed)
        val afterReplay = (restarted.snapshot() as HerStateReadResult.Success).state
        assertEquals(reloaded.cognition.scopes.getValue(scopeId).emotion.dims,
            afterReplay.cognition.scopes.getValue(scopeId).emotion.dims)
    }

    @Test
    fun `decision appraisal is locally validated and invalid or missing appraisal falls back to rule`() = runTest {
        val base = base()
        val coordinator = PrologueHerStateCoordinator(CogFakeStateStorage(base))
        val access = localAccess(base)
        val scopeId = access.scopeId ?: error("no scope")
        val parsed = PrologueHerStateEngine.parseDecisionDetailed(
            """{"scenario":"聊天","behavior":"陪伴","posture":"温柔","suggestedMood":"happy","replyLength":"short","recall":false,"comfort":false,"continueTopic":true,"jokeIntensity":0,"reason":"ok","appraisal":{"feelings":{"喜":0.7,"悲":0.6,"不存在":0.9},"userFeels":{"悲":0.5},"about":"分享","hold":true,"cues":["开心","谢谢","a","b","c","d","e","f","g"]}}""",
            base.dynamicState
        )
        assertTrue(parsed.valid)
        val cog = parsed.decision.cognitive
        assertNotNull(cog)
        assertEquals(0.7f, cog!!.feelings.getValue("喜"), 0.0001f)
        assertFalse(cog.feelings.containsKey("不存在"))
        assertEquals(0.5f, cog.userFeels.getValue("悲"), 0.0001f)
        assertTrue(cog.hold)
        assertEquals(8, cog.cues.size)
        assertTrue(coordinator.applyCognitionInput(
            access, eventId = "valid-model", text = "分享开心", appraisal = cog, now = 1000L
        ) is HerStateCommitResult.Committed)
        val modelScope = (coordinator.snapshot() as HerStateReadResult.Success).state.cognition.scopes.getValue(scopeId)
        assertTrue((modelScope.emotion.pent.values.sum()) > 0f) // hold was honored as bounded suppression
        val invalid = PrologueHerStateEngine.parseDecisionDetailed("不是 JSON", base.dynamicState)
        assertFalse(invalid.valid)
        assertNull(invalid.decision.cognitive)
        // Unknown-only appraisal parses to null; applying input falls back to local rules.
        val unknownOnly = PrologueHerStateEngine.parseDecisionDetailed(
            """{"appraisal":{"feelings":{"假情绪":0.9},"userFeels":{"假情绪2":0.8}}}""", base.dynamicState
        )
        assertNull(unknownOnly.decision.cognitive)
        assertTrue(coordinator.applyCognitionInput(
            access, eventId = "fallback-rule", text = "我真的很生气，也很失望",
            appraisal = unknownOnly.decision.cognitive, now = 2000L
        ) is HerStateCommitResult.Committed)
        val fallbackScope = (coordinator.snapshot() as HerStateReadResult.Success).state.cognition.scopes.getValue(scopeId)
        assertTrue((fallbackScope.emotion.dims["怒"] ?: 0f) > 0f)
        assertTrue((fallbackScope.emotion.dims["悲"] ?: 0f) > 0f)
        // Model failure/timeout path in AI wrapper uses default decision with no cognitive object.
        val disabled = base.copy(settings = base.settings.copy(cloud = base.settings.cloud.copy(enabled = false)))
        val call = PrologueHerAi.decideDetailed(
            disabled, "key", "你好", emptyList(), disabled.dynamicState, HerRecall(), access
        )
        assertNull(call.decision.cognitive)
    }

    @Test
    fun `recall reevokes bounded emotion and memory creation plus erasure clean only target scope`() = runTest {
        val base = base()
        val scope = privateScope(base)
        val otherScope = HerScope(
            id = "group-scope-cognition", type = HER_SCOPE_TYPE_GROUP,
            characterInstanceId = base.characterInstanceId, ownerUserId = base.identity.ownerUserId
        )
        val state0 = base.copy(
            identity = base.identity.copy(scopes = base.identity.scopes + otherScope),
            memories = listOf(HerMemory(
                id = "mem-cog", content = "一起看海", scopeId = scope.id,
                sourceMessageIds = listOf("msg-cog"), lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE
            )),
            events = listOf(HerEvent(
                id = "evt-cog", summary = "海边约定", scopeId = scope.id,
                sourceMessageIds = listOf("msg-cog"), lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE
            ))
        )
        var state = PrologueHerCognition.applyInputEvent(
            state0, scope.id, "msg-cog", "想起海边还是有点难过",
            appraisal = HerCognitiveAppraisal(feelings = mapOf("悲" to 0.7f, "忧" to 0.3f), source = "model"),
            now = 100_000L, sourceMessageId = "msg-cog"
        )
        val link = state.cognition.scopes.getValue(scope.id).memoryLinks.single()
        assertEquals(listOf("mem-cog"), link.memoryIds)
        assertEquals(listOf("evt-cog"), link.eventIds)
        assertEquals("msg-cog", link.sourceMessageId)
        val beforeReevoke = state.cognition.scopes.getValue(scope.id).emotion.dims.getValue("悲")
        val afterReevoke = PrologueHerCognition.applyInputEvent(
            state, scope.id, "msg-recall", "刚才想起看海",
            appraisal = HerCognitiveAppraisal(feelings = emptyMap(), source = "model"),
            recalledMemoryIds = listOf("mem-cog"), recalledEventIds = listOf("evt-cog"),
            now = 101_000L, sourceMessageId = "msg-recall"
        )
        val scopeAfter = afterReevoke.cognition.scopes.getValue(scope.id)
        assertTrue(scopeAfter.memoryLinks.first { it.id == link.id }.recallCount >= 1)
        assertTrue((scopeAfter.emotion.dims["悲"] ?: 0f) <= link.intensity + 0.0001f)
        assertTrue((scopeAfter.emotion.dims["悲"] ?: 0f) >= beforeReevoke * 0.8f)
        // Memory/event created after the event is linked by sync on normalization.
        val stateWithLateMemory = state0.copy(
            cognition = afterReevoke.cognition,
            memories = afterReevoke.memories + HerMemory(
                id = "mem-late", content = "后来的记忆", scopeId = scope.id,
                sourceMessageIds = listOf("msg-late"), lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE
            )
        )
        var lateState = PrologueHerCognition.applyInputEvent(
            state0, scope.id, "msg-late", "新的事情",
            appraisal = HerCognitiveAppraisal(feelings = mapOf("喜" to 0.5f)), now = 102_000L, sourceMessageId = "msg-late"
        )
        lateState = PrologueHerCognition.normalize(lateState.copy(
            memories = lateState.memories + HerMemory(
                id = "mem-late", content = "后来的记忆", scopeId = scope.id,
                sourceMessageIds = listOf("msg-late"), lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE
            )
        ))
        assertTrue(lateState.cognition.scopes.getValue(scope.id).memoryLinks
            .any { it.sourceMessageId == "msg-late" && it.memoryIds == listOf("mem-late") })

        // Seed other-Scope cognition and prediction; erasure must not touch it.
        val foreignLink = HerEmotionMemoryLink(
            id = "foreign-link", scopeId = otherScope.id, memoryIds = listOf("foreign-mem"),
            dims = mapOf("喜" to 0.4f), intensity = 0.4f
        )
        val foreignScope = HerCognitionScopeState(
            scopeId = otherScope.id,
            innerWorld = PrologueHerInnerWorldEngine.empty(otherScope.id),
            emotion = HerEmotionState(dims = mapOf("喜" to 0.4f), ruminationId = "foreign-link"),
            memoryLinks = listOf(foreignLink),
            selfModel = HerSelfModelState(predictions = listOf(HerSelfPrediction(id = "fp", kind = "feel", emotion = "喜", due = 1L))),
            processedEvents = listOf("foreign-event")
        )
        val withPrivateState = lateState.copy(
            memories = lateState.memories + HerMemory(
                id = "foreign-mem", content = "其他 Scope 的记忆", scopeId = otherScope.id,
                lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE
            ),
            cognition = lateState.cognition.copy(
                scopes = lateState.cognition.scopes + (otherScope.id to foreignScope)
            )
        )
        // Add a prediction and rumination to target scope before erasure.
        val withPrediction = PrologueHerCognition.foresight(
            withPrivateState, scope.id, "feel", text = "", emotion = "悲", hours = 1f, sure = 0.8f,
            yes = true, now = 103_000L
        ).first
        val beforeErase = (withPrediction.cognition.scopes.getValue(otherScope.id).copy() == foreignScope)
        val erased = eraseMemoryFromState(withPrediction, scope.id, "mem-cog", "erase", 200_000L)
        val privateAfter = erased.cognition.scopes.getValue(scope.id)
        assertTrue(privateAfter.memoryLinks.none { link -> link.memoryIds.contains("mem-cog") || link.sourceMessageId == "msg-cog" })
        assertNull(privateAfter.emotion.ruminationId)
        assertTrue(privateAfter.selfModel.predictions.isEmpty())
        assertTrue(privateAfter.selfModel.conflicts.isEmpty())
        assertTrue(privateAfter.selfModel.agencyLog.isEmpty())
        assertTrue(privateAfter.psyche.cares.isEmpty())
        assertTrue(privateAfter.psyche.habits.isEmpty())
        assertEquals(foreignScope, erased.cognition.scopes.getValue(otherScope.id))
        assertTrue(beforeErase)
        assertEquals(HerCognitionGlobalState(), erased.cognition.global)
    }

    @Test
    fun `merged and revoked memories synchronize emotion links without cross scope reuse`() = runTest {
        val base = base()
        val scope = privateScope(base)
        val otherScope = HerScope(
            id = "other-private-cog", type = HER_SCOPE_TYPE_PRIVATE,
            characterInstanceId = base.characterInstanceId, ownerUserId = base.identity.ownerUserId
        )
        val state = base.copy(
            identity = base.identity.copy(scopes = base.identity.scopes + otherScope),
            memories = listOf(
                HerMemory(id = "old-mem", content = "旧内容", scopeId = scope.id, lifecycle = HER_MEMORY_LIFECYCLE_SUPERSEDED),
                HerMemory(id = "target-mem", content = "合并内容", scopeId = scope.id,
                    lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE, mergedFromIds = listOf("old-mem"))
            ),
            cognition = HerCognitionState(scopes = mapOf(
                scope.id to HerCognitionScopeState(
                    scopeId = scope.id,
                    memoryLinks = listOf(HerEmotionMemoryLink(
                        id = "merge-link", scopeId = scope.id, memoryIds = listOf("old-mem"),
                        dims = mapOf("喜" to 0.5f), intensity = 0.5f
                    ))
                ),
                otherScope.id to HerCognitionScopeState(scopeId = otherScope.id)
            ))
        )
        val synced = PrologueHerCognition.normalize(state)
        assertEquals(listOf("target-mem"), synced.cognition.scopes.getValue(scope.id).memoryLinks.single().memoryIds)
        // Revoking target removes the memory link; other Scope remains untouched.
        val revoked = synced.copy(memories = synced.memories.map {
            if (it.id == "target-mem") it.copy(lifecycle = HER_MEMORY_LIFECYCLE_REVOKED) else it
        })
        val afterRevoke = PrologueHerCognition.normalize(revoked)
        assertTrue(afterRevoke.cognition.scopes.getValue(scope.id).memoryLinks.isEmpty())
        assertTrue(afterRevoke.cognition.scopes.getValue(otherScope.id).memoryLinks.isEmpty())
        // Coordinator rejects writing another Scope's cognition through the wrong access.
        val coordinator = PrologueHerStateCoordinator(CogFakeStateStorage(base))
        val access = localAccess(base)
        val denied = coordinator.updateWithAccess(access, reason = "cross-scope-cognition") { current, _ ->
            PrologueHerCognition.applyInputEvent(current, otherScope.id, "msg-other", "越权", now = 1L)
        }
        assertTrue(denied is HerStateCommitResult.PermissionDenied)
        // Group/private projections never mix.
        val group = HerScope(id = "group-cog", type = HER_SCOPE_TYPE_GROUP,
            characterInstanceId = base.characterInstanceId, ownerUserId = base.identity.ownerUserId)
        var privateApplied = PrologueHerCognition.applyInputEvent(base, scope.id, "msg-p", "开心", now = 10L)
        privateApplied = PrologueHerCognition.applyInputEvent(privateApplied, group.id, "msg-g", "难过", now = 11L)
        val privateProjection = PrologueHerCognition.project(privateApplied, access, 12L)
        assertNotNull(privateProjection)
        assertEquals(scope.id, privateProjection!!.scopeId)
        assertTrue((privateProjection.dominantEmotions["喜"] ?: 0f) > 0f)
        assertFalse(privateProjection.dominantEmotions.containsKey("悲"))
        val groupAccess = access.copy(scopeId = group.id, grants = listOf(HerScopeGrant(group.id, setOf(HER_SCOPE_CAPABILITY_READ))))
        val groupProjection = PrologueHerCognition.project(privateApplied, groupAccess, 12L)
        assertNotNull(groupProjection)
        assertTrue((groupProjection!!.dominantEmotions["悲"] ?: 0f) > 0f)
        assertFalse(groupProjection.dominantEmotions.containsKey("喜"))
        assertTrue(privateApplied.cognition.scopes.keys.containsAll(setOf(scope.id, group.id)))
    }

    @Test
    fun `context builder injects content free cognition trace and prompt summary`() = runTest {
        val base = base()
        val access = localAccess(base)
        val scopeId = access.scopeId ?: error("no scope")
        val appliedAt = System.currentTimeMillis()
        val state = PrologueHerCognition.applyInputEvent(
            base, scopeId, "msg-context", "谢谢你一直陪着我，今天很开心",
            appraisal = HerCognitiveAppraisal(feelings = mapOf("喜" to 0.8f, "感激" to 0.5f), source = "model"),
            now = appliedAt, sourceMessageId = "msg-context"
        )
        val built = PrologueHerAi.buildFormalMessagesBudgeted(
            state = state,
            query = "在吗",
            userImages = emptyList(),
            history = emptyList(),
            dynamic = state.dynamicState,
            recall = HerRecall(),
            samples = emptyList(),
            decision = PrologueHerStateEngine.defaultDecision(state.dynamicState),
            access = access
        )
        val system = built.messages.first { it.role == "system" }.content
        assertTrue(system.contains("角色模拟"))
        assertTrue(system.contains("喜"))
        assertFalse(system.contains("今天很开心")) // cognition line is content-free
        val trace = PrologueHerCognition.trace(state, access, appliedAt,
            HerCognitiveAppraisal(feelings = mapOf("喜" to 0.8f), source = "model"), listOf("mem-1"))
        assertNotNull(trace)
        assertTrue(trace.emotions.isNotEmpty())
        assertTrue(trace.summary.contains("角色模拟"))
        assertTrue(trace.summary.contains("喜"))
        assertTrue(trace.reevokedMemoryIds.contains("mem-1"))
        assertEquals("model", trace.appraisalSource)
        assertFalse(trace.fallback)
        val debug = HerDebugTrace(traceId = "trace-cog", startedAt = 1L)
        debug.cognition = trace
        val json = GsonBuilder().create().toJson(debug)
        assertTrue(json.contains("cognition"))
        assertFalse(json.contains("今天很开心"))
    }

    @Test
    fun `schema 9 migration preserves legacy data seeds low confidence mood and encrypted restart recovers cognition`() = runTest {
        val dir = Files.createTempDirectory("her-cog-repo").toFile()
        val stateFile = File(dir, "state.enc")
        val backupDir = File(dir, "backup").apply { mkdirs() }
        val cipher = CogIdentityCipher()
        val base = base()
        val privateScope = privateScope(base)
        val groupScope = HerScope(
            id = "group-migration", type = HER_SCOPE_TYPE_GROUP,
            characterInstanceId = base.characterInstanceId, ownerUserId = base.identity.ownerUserId
        )
        val legacy = base.copy(
            schemaVersion = HER_PHASE6_SCHEMA_VERSION,
            stateRevision = 5L,
            identity = base.identity.copy(scopes = base.identity.scopes + groupScope),
            memories = listOf(HerMemory(id = "legacy-mem", content = "旧记忆保留", scopeId = privateScope.id,
                lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE)),
            events = listOf(HerEvent(id = "legacy-evt", summary = "旧事件保留", scopeId = privateScope.id)),
            dialogueSamples = listOf(HerDialogueSample(id = "legacy-sample", userText = "u", herText = "h",
                source = HER_SAMPLE_SOURCE_JSONL)),
            dynamicState = HerDynamicState(mood = HerMood(name = "sad", intensity = 50, patience = 60))
        )
        stateFile.writeBytes(cipher.encrypt(GsonBuilder().disableHtmlEscaping().create().toJson(legacy).toByteArray()))
        val repo = PrologueHerStateRepository(stateFile, backupDir, cipher)
        val loaded = repo.load()
        assertTrue(loaded is HerStateReadResult.Success)
        val state = (loaded as HerStateReadResult.Success).state
        assertEquals(HER_SCHEMA_VERSION, state.schemaVersion)
        assertEquals(HER_SCHEMA_VERSION, state.schemaVersion)
        assertEquals(HER_INNER_MOTIVATION_MIGRATION_SCHEMA_VERSION, state.schemaVersion)
        assertTrue(state.migrationAudits.any { it.kind == HER_MIGRATION_KIND_COGNITION && it.toSchema == 9 })
        assertTrue(state.migrationAudits.any { it.kind == HER_MIGRATION_KIND_INNER_WORLD && it.fromSchema == HER_COGNITION_PROVENANCE_SCHEMA_VERSION })
        assertTrue(state.migrationAudits.any {
            it.kind == HER_MIGRATION_KIND_COGNITION_PROVENANCE &&
                it.fromSchema == HER_COGNITION_MIGRATION_SCHEMA_VERSION &&
                it.toSchema == HER_COGNITION_PROVENANCE_SCHEMA_VERSION
        })
        assertEquals("旧记忆保留", state.memories.single().content)
        assertEquals("旧事件保留", state.events.single().summary)
        assertEquals("legacy-sample", state.dialogueSamples.single().id)
        val privateCog = state.cognition.scopes.getValue(privateScope.id)
        assertTrue(privateCog.emotion.legacyInitialized)
        assertTrue(privateCog.emotion.legacyConfidence <= 0.25f)
        assertTrue((privateCog.emotion.dims["悲"] ?: 0f) > 0f)
        assertTrue((privateCog.emotion.dims["忧"] ?: 0f) > 0f)
        assertTrue(privateCog.memoryLinks.isEmpty()) // no fabricated history
        assertTrue(privateCog.processedEvents.isEmpty())
        val groupCog = state.cognition.scopes.getValue(groupScope.id)
        assertTrue(groupCog.emotion.dims.isEmpty())
        assertTrue(state.cognition.global.neutralBaseline)
        assertEquals(HER_COGNITION_DISCLAIMER, state.cognition.global.disclaimer)

        // Save an applied event through the encrypted repository and reload from disk.
        val withEvent = PrologueHerCognition.applyInputEvent(
            state, privateScope.id, "migrated-event", "今天很开心",
            appraisal = HerCognitiveAppraisal(feelings = mapOf("喜" to 0.6f)), now = 9_000_000L,
            sourceMessageId = "migrated-event"
        )
        assertTrue(repo.save(withEvent).isSuccess)
        val reloadedRepo = PrologueHerStateRepository(stateFile, backupDir, cipher)
        val reloaded = reloadedRepo.load()
        assertTrue(reloaded is HerStateReadResult.Success)
        val restored = (reloaded as HerStateReadResult.Success).state
        assertEquals(HER_COGNITION_SCHEMA_VERSION, restored.cognition.schemaVersion)
        assertEquals(withEvent.cognition.scopes.getValue(privateScope.id).emotion.dims,
            restored.cognition.scopes.getValue(privateScope.id).emotion.dims)
        assertTrue("migrated-event" in restored.cognition.scopes.getValue(privateScope.id).processedEvents)
        assertEquals("旧记忆保留", restored.memories.single().content)
        // Migration input check rejects a wrong schema instead of overwriting data.
        val wrong = runCatching { PrologueHerCognitionMigration.migrate(base, "bad", null, 1L) }
        assertTrue(wrong.isFailure)
    }

    @Test
    fun `sleep orchestrator reuses all current phases including inner world for cognition maintenance and resumes idempotently`() = runTest {
        val base = base()
        val scope = privateScope(base)
        val access = localAccess(base)
        val state0 = base.copy(memories = listOf(HerMemory(
            id = "sleep-mem-cog", content = "一起看海", scopeId = scope.id,
            layer = HER_MEMORY_LAYER_L1, lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE,
            sourceMessageIds = listOf("sleep-msg")
        )))
        val applied = PrologueHerCognition.applyInputEvent(
            state0, scope.id, "sleep-msg", "想起海边有点难过",
            appraisal = HerCognitiveAppraisal(feelings = mapOf("悲" to 0.8f, "忧" to 0.6f), source = "model"),
            now = 10_000L, sourceMessageId = "sleep-msg"
        )
        val beforeDims = applied.cognition.scopes.getValue(scope.id).emotion.dims.values.sum()
        val withPrediction = PrologueHerCognition.foresight(
            applied, scope.id, "feel", text = "", emotion = "悲", hours = 0.1f, sure = 0.8f,
            yes = true, now = 10_000L
        ).first
        val stateStorage = CogFakeStateStorage(withPrediction)
        val coordinator = PrologueHerStateCoordinator(stateStorage)
        val taskStore = PrologueHerMemoryTaskStore(CogTaskStorage())
        val orchestrator = PrologueHerSleepOrchestrator(
            coordinator = coordinator,
            taskStore = taskStore,
            graphStore = PrologueHerMemoryGraphStore(CogGraphStorage()),
            now = { 60 * 60_000L + 10_000L },
            onVectorReindex = { HerVectorReindexResult.completed() }
        )
        val outcome = orchestrator.run(access, dayKey = "2026-12-22-cog-sleep")
        assertTrue(outcome.errors.toString(), outcome.errors.isEmpty())
        assertEquals(HerSleepPhase.entries.map { it.label }, outcome.completedPhases)
        val tasks = taskStore.load().getOrThrow().tasks
        assertEquals(HerSleepPhase.entries.size, tasks.size)
        assertTrue(tasks.all { it.taskType == HER_MEMORY_TASK_TYPE_SLEEP_STAGE })
        val afterSleep = (coordinator.snapshot() as HerStateReadResult.Success).state
        val cog = afterSleep.cognition.scopes.getValue(scope.id)
        assertNotNull(cog.lastSleepAt)
        assertNull(cog.emotion.ruminationId)
        assertTrue(cog.emotion.dims.values.sum() < beforeDims)
        assertTrue(cog.psyche.reframeSkill > 0f)
        assertTrue(cog.selfModel.predictions.any { it.done == "wrong" || it.done == "right" } ||
            cog.selfModel.predictions.any { it.done == "dropped" })
        assertTrue(cog.selfModel.calibration.containsKey("feel"))
        // Second run is idempotent: no duplicate phase tasks or duplicate sleep maintenance.
        val revisionBeforeRetry = afterSleep.stateRevision
        val second = orchestrator.run(access, dayKey = "2026-12-22-cog-sleep")
        assertTrue(second.errors.isEmpty())
        assertTrue(second.completedPhases.isEmpty())
        assertEquals(HerSleepPhase.entries.map { it.label }, second.skippedPhases)
        val afterRetry = (coordinator.snapshot() as HerStateReadResult.Success).state
        assertEquals(revisionBeforeRetry, afterRetry.stateRevision)
        assertEquals(afterSleep.cognition, afterRetry.cognition)
        // Resume from a persisted RUNNING phase still completes and keeps cognition.
        val resumeId = "sleep-${scope.id}-resume-cog"
        val existing = HerMemoryTask(
            taskId = "$resumeId:ELIGIBILITY", idempotencyKey = "$resumeId:ELIGIBILITY",
            taskType = HER_MEMORY_TASK_TYPE_SLEEP_STAGE, scopeId = scope.id, phase = "ELIGIBILITY",
            status = HER_MEMORY_TASK_STATUS_RUNNING, sleepId = resumeId, traceId = resumeId,
            attemptCount = 1, createdAt = 20_000L, startedAt = 20_000L
        )
        taskStore.upsert(existing)
        val resumed = orchestrator.run(access, dayKey = "resume-cog")
        assertTrue(resumed.errors.toString(), resumed.errors.isEmpty())
        assertTrue(resumed.completedPhases.contains("ELIGIBILITY"))
        val resumedTask = taskStore.load().getOrThrow().tasks.first { it.taskId == "$resumeId:ELIGIBILITY" }
        assertEquals(HER_MEMORY_TASK_STATUS_COMPLETED, resumedTask.status)
        assertTrue(resumedTask.attemptCount >= 2)
        // Failure of state save must fail Sleep phase instead of reporting completion.
        stateStorage.failSaves = true
        val failing = orchestrator.run(access, dayKey = "2026-12-23-cog-fail")
        assertTrue(failing.errors.isNotEmpty())
        assertFalse(failing.completedPhases.contains("LIFECYCLE"))
    }
}
