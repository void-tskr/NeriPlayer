package com.dsh.unzip.ui.her

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class PreciseFakeStorage(var state: HerState) : HerStateStorage {
    var failSave = false
    var saves = 0
    var derivedCleanups = 0
    override suspend fun load(): HerStateReadResult = HerStateReadResult.Success(state)
    override suspend fun save(state: HerState): Result<Unit> {
        saves++
        if (failSave) return Result.failure(IllegalStateException("disk failure"))
        this.state = state
        return Result.success(Unit)
    }
    override suspend fun backup(prefix: String): Result<Unit> = Result.success(Unit)
    override suspend fun purgeBackups(): Result<Unit> = Result.success(Unit)
    override suspend fun eraseDerived(
        tombstone: HerMemoryErasureTombstone, committedState: HerState
    ): Result<Unit> { derivedCleanups++; return Result.success(Unit) }
}

class PrologueHerPreciseErasureTest {
    private fun base(): HerState = PrologueHerIdentityBootstrap.ensureLocalIdentity(HerState())
    private fun privateScope(state: HerState) = state.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
    private fun localAccess(state: HerState) = (resolveScopeInState(
        state, state.characterInstanceId, HER_CHANNEL_LOCAL, HER_LOCAL_EXTERNAL_ID
    ) as HerScopeResolution.Granted).access

    private fun seeded(vararg sources: Pair<String, String>): HerState {
        val base = base()
        val scope = privateScope(base)
        val messages = sources.map { (messageId, _) ->
            HerChatMessage(id = messageId, content = "来源消息$messageId", createdAt = 1L,
                scopeId = scope.id, channelId = "", conversationId = "")
        }
        val memories = sources.map { (messageId, memoryId) ->
            HerMemory(id = memoryId, content = "来源记忆$memoryId", scopeId = scope.id,
                sourceMessageIds = listOf(messageId), sourceMessageId = messageId,
                layer = HER_MEMORY_LAYER_L1, lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE)
        }
        return base.copy(messages = messages, memories = memories)
    }

    private fun scopeOf(state: HerState, scopeId: String) = state.cognition.scopes.getValue(scopeId)

    private fun applyCognition(
        state: HerState, scopeId: String, tag: String, sourceMessageId: String,
        feelings: Map<String, Float>, about: String, now: Long
    ): HerState = PrologueHerCognition.applyInputEvent(
        state = state, scopeId = scopeId, eventId = "ev-$tag", text = "事件$tag",
        appraisal = HerCognitiveAppraisal(feelings = feelings, about = about, source = "model"),
        sourceMessageId = sourceMessageId, now = now
    )

    @Test
    fun `unique source removal clears all supported cognition precisely`() {
        val s0 = seeded("m-a" to "mem-a")
        val scope = privateScope(s0)
        var state = applyCognition(s0, scope.id, "a", "m-a",
            mapOf("悲" to 0.9f, "忧" to 0.8f), "猫", 1000L)
        // Give the event time to be eligible then start bounded rumination.
        state = PrologueHerCognition.ruminate(state, scope.id, 1001L)
        state = PrologueHerCognition.noteAgency(state, scope.id, "reply", "回复", true, 1010L, "m-a")
        state = PrologueHerCognition.noteKnowing(state, scope.id, "甲线索", 0.8f, false, 1020L, "m-a")
        state = PrologueHerCognition.foresight(
            state, scope.id, "feel", "", "恐", 0.1f, 0.8f, true, 1030L, sourceMessageId = "m-a"
        ).first
        state = PrologueHerCognition.checkPredictions(state, scope.id, 362_000L).first
        val before = scopeOf(state, scope.id)
        assertTrue(before.memoryLinks.isNotEmpty())
        assertNotNull(before.emotion.ruminationId)
        assertTrue(before.psyche.cares.isNotEmpty())
        assertTrue(before.psyche.habits.isNotEmpty())
        assertTrue(before.selfModel.predictions.isNotEmpty())
        assertTrue(before.selfModel.conflicts.isNotEmpty())
        assertTrue(before.selfModel.agency.isNotEmpty())
        assertTrue(before.selfModel.agencyLog.isNotEmpty())
        assertTrue(before.selfModel.knowledge.count > 0)
        assertTrue(before.selfModel.calibration.containsKey("feel"))
        assertTrue(before.provenance.evidence.all { it.verified })

        val erased = eraseMemoryFromState(state, scope.id, "mem-a", "test", 500_000L)
        val after = scopeOf(erased, scope.id)
        assertTrue(after.memoryLinks.isEmpty())
        assertNull(after.emotion.ruminationId)
        assertEquals(0f, after.emotion.ruminationLoad)
        assertTrue(after.psyche.cares.isEmpty())
        assertTrue(after.psyche.habits.isEmpty())
        assertTrue(after.selfModel.predictions.isEmpty())
        assertTrue(after.selfModel.conflicts.isEmpty())
        assertTrue(after.selfModel.agency.isEmpty())
        assertTrue(after.selfModel.agencyLog.isEmpty())
        assertEquals(0, after.selfModel.knowledge.count)
        assertEquals("", after.selfModel.knowledge.lastText)
        assertTrue(after.selfModel.calibration.isEmpty())
        assertTrue(after.provenance.evidence.none { it.targetId == "mem-a" || it.anchors.any { a -> a.id == "mem-a" } })
        val audit = after.provenance.erasureAudits.last()
        assertEquals("PRECISE", audit.mode)
        assertEquals(0, audit.downgradedCleared)
        assertTrue(audit.preciseRemoved >= 8)
    }

    @Test
    fun `two independent sources support care habit knowledge agency and delete one keeps recomputed state`() {
        val s0 = seeded("m-a" to "mem-a", "m-b" to "mem-b")
        val scope = privateScope(s0)
        var state = applyCognition(s0, scope.id, "a", "m-a", mapOf("喜" to 0.5f), "猫", 1000L)
        state = applyCognition(state, scope.id, "b", "m-b", mapOf("喜" to 0.4f), "猫", 2000L)
        state = PrologueHerCognition.noteAgency(state, scope.id, "reply", "回复", true, 2010L, "m-a")
        state = PrologueHerCognition.noteAgency(state, scope.id, "reply", "回复", false, 2020L, "m-b")
        state = PrologueHerCognition.noteKnowing(state, scope.id, "甲线索", 0.8f, false, 2030L, "m-a")
        state = PrologueHerCognition.noteKnowing(state, scope.id, "乙线索", 0.8f, true, 2040L, "m-b")
        val before = scopeOf(state, scope.id)
        assertEquals(2, before.psyche.cares.first { it.text == "猫" }.count)
        assertTrue(before.psyche.habits.containsKey("猫|喜"))
        assertEquals(2, before.selfModel.agency.getValue("reply").count)
        assertEquals(2, before.selfModel.agencyLog.size)
        assertEquals(2, before.selfModel.knowledge.count)
        assertTrue(before.selfModel.conflicts.isNotEmpty())

        val afterA = eraseMemoryFromState(state, scope.id, "mem-a", "test", 300_000L)
        val cogA = scopeOf(afterA, scope.id)
        val careA = cogA.psyche.cares.single { it.text == "猫" }
        assertEquals(1, careA.count)
        assertTrue(careA.weight < before.psyche.cares.first { it.text == "猫" }.weight)
        assertTrue(cogA.psyche.habits.containsKey("猫|喜"))
        assertEquals(1, cogA.selfModel.agency.getValue("reply").count)
        assertEquals(0, cogA.selfModel.agency.getValue("reply").hit)
        assertEquals(1, cogA.selfModel.agencyLog.size)
        assertTrue(cogA.selfModel.agencyLog.single().text.startsWith("没做成"))
        assertEquals(1, cogA.selfModel.knowledge.count)
        assertEquals(1, cogA.selfModel.knowledge.right)
        assertEquals("乙线索", cogA.selfModel.knowledge.lastText)
        assertTrue(cogA.selfModel.conflicts.isNotEmpty()) // B's agency conflict survives
        assertTrue(cogA.memoryLinks.none { it.sourceMessageId == "m-a" })
        assertTrue(cogA.memoryLinks.any { it.sourceMessageId == "m-b" })
        assertTrue(cogA.selfModel.predictions.any { it.id.isNotBlank() })
        assertEquals("PRECISE", cogA.provenance.erasureAudits.last().mode)

        val afterB = eraseMemoryFromState(afterA, scope.id, "mem-b", "test", 400_000L)
        val cogB = scopeOf(afterB, scope.id)
        assertTrue(cogB.psyche.cares.isEmpty())
        assertTrue(cogB.psyche.habits.isEmpty())
        assertTrue(cogB.selfModel.agency.isEmpty())
        assertTrue(cogB.selfModel.agencyLog.isEmpty())
        assertEquals(0, cogB.selfModel.knowledge.count)
        assertEquals("", cogB.selfModel.knowledge.lastText)
        assertTrue(cogB.selfModel.conflicts.isEmpty())
        assertTrue(cogB.memoryLinks.isEmpty())
        assertTrue(cogB.selfModel.predictions.isEmpty())
        assertEquals("PRECISE", cogB.provenance.erasureAudits.last().mode)
    }

    @Test
    fun `deleting one source keeps unrelated source cognition`() {
        val s0 = seeded("m-a" to "mem-a", "m-b" to "mem-b")
        val scope = privateScope(s0)
        var state = applyCognition(s0, scope.id, "a", "m-a", mapOf("喜" to 0.5f), "猫", 1000L)
        state = applyCognition(state, scope.id, "b", "m-b", mapOf("喜" to 0.5f), "狗", 2000L)
        state = PrologueHerCognition.noteAgency(state, scope.id, "reply", "回复", true, 2010L, "m-b")
        val erased = eraseMemoryFromState(state, scope.id, "mem-a", "test", 300_000L)
        val cog = scopeOf(erased, scope.id)
        assertTrue(cog.psyche.cares.none { it.text == "猫" })
        assertTrue(cog.psyche.cares.any { it.text == "狗" })
        assertTrue(cog.psyche.habits.containsKey("狗|喜"))
        assertFalse(cog.psyche.habits.containsKey("猫|喜"))
        assertTrue(cog.memoryLinks.none { it.sourceMessageId == "m-a" })
        assertTrue(cog.memoryLinks.any { it.sourceMessageId == "m-b" })
        assertTrue(cog.selfModel.agency.isNotEmpty())
        assertTrue(cog.selfModel.agencyLog.isNotEmpty())
        assertEquals("PRECISE", cog.provenance.erasureAudits.last().mode)
    }

    @Test
    fun `prediction conflict and calibration cascade through dependency edges`() {
        val s0 = seeded("m-a" to "mem-a")
        val scope = privateScope(s0)
        var state = applyCognition(s0, scope.id, "a", "m-a", mapOf("喜" to 0.5f), "猫", 1000L)
        state = PrologueHerCognition.foresight(
            state, scope.id, "feel", "", "恐", 0.1f, 0.8f, true, 1010L, sourceMessageId = "m-a"
        ).first
        state = PrologueHerCognition.checkPredictions(state, scope.id, 362_000L).first
        val cog = scopeOf(state, scope.id)
        val predIds = cog.selfModel.predictions.map { it.id }
        assertTrue(predIds.isNotEmpty())
        assertTrue(cog.selfModel.conflicts.isNotEmpty())
        assertTrue(cog.selfModel.calibration.containsKey("feel"))
        val erased = eraseMemoryFromState(state, scope.id, "mem-a", "test", 400_000L)
        val after = scopeOf(erased, scope.id)
        assertTrue(after.selfModel.predictions.isEmpty())
        assertTrue(after.selfModel.conflicts.isEmpty())
        assertTrue(after.selfModel.calibration.isEmpty())
        assertTrue(after.provenance.evidence.none { it.dependsOn.isNotEmpty() })
        assertEquals("PRECISE", after.provenance.erasureAudits.last().mode)
    }

    @Test
    fun `revoked or expired source contribution invalidates and recomputes targets`() {
        val s0 = seeded("m-a" to "mem-a", "m-b" to "mem-b")
        val scope = privateScope(s0)
        var state = applyCognition(s0, scope.id, "a", "m-a", mapOf("喜" to 0.5f), "猫", 1000L)
        state = applyCognition(state, scope.id, "b", "m-b", mapOf("喜" to 0.4f), "猫", 2000L)
        assertEquals(2, scopeOf(state, scope.id).psyche.cares.single().count)
        val revoked = PrologueHerCognition.normalize(state.copy(
            memories = state.memories.map {
                if (it.id == "mem-b") it.copy(lifecycle = HER_MEMORY_LIFECYCLE_REVOKED, revokedAt = 3000L) else it
            }
        ))
        val afterRevoke = scopeOf(revoked, scope.id)
        assertEquals(1, afterRevoke.psyche.cares.single().count)
        assertTrue(afterRevoke.memoryLinks.none { it.sourceMessageId == "m-b" })
        assertTrue(afterRevoke.provenance.erasureAudits.any { it.mode == "SOURCE_INVALIDATED" })
        val expired = PrologueHerCognition.normalize(state.copy(
            memories = state.memories.map {
                if (it.id == "mem-b") it.copy(lifecycle = HER_MEMORY_LIFECYCLE_EXPIRED) else it
            }
        ))
        assertEquals(1, scopeOf(expired, scope.id).psyche.cares.single().count)
        val bothInvalid = PrologueHerCognition.normalize(state.copy(
            memories = state.memories.map {
                if (it.id in setOf("mem-a", "mem-b")) it.copy(lifecycle = HER_MEMORY_LIFECYCLE_REVOKED, revokedAt = 3000L) else it
            }
        ))
        assertTrue(scopeOf(bothInvalid, scope.id).psyche.cares.isEmpty())
        assertTrue(scopeOf(bothInvalid, scope.id).memoryLinks.isEmpty())
        assertTrue(scopeOf(bothInvalid, scope.id).provenance.erasureAudits.any { it.mode == "SOURCE_INVALIDATED" && it.downgradedCleared > 0 })
    }

    @Test
    fun `legacy schema 9 migration never fabricates provenance and downgrades unconfirmed targets`() {
        val s0 = seeded("m-a" to "mem-a", "m-b" to "mem-b")
        val scope = privateScope(s0)
        val oldScope = HerCognitionScopeState(
            scopeId = scope.id,
            emotion = HerEmotionState(ruminationId = "old-link", ruminationLoad = 0.3f),
            psyche = HerPsycheState(
                cares = listOf(HerCareItem("旧猫", 0.7f, 0f, 2, 10L)),
                habits = mapOf("旧|喜" to HerHabitState(n = 0.2f, s = 0.1f, at = 10L)),
                usedActs = mapOf("old-act" to 2)
            ),
            selfModel = HerSelfModelState(
                agency = mapOf("old-act" to HerAgencyBelief("old-act", "旧动作", 0.6f, 1, 4)),
                agencyLog = listOf(HerAgencyLogEntry("旧日志", 10L, "old-log")),
                knowledge = HerKnowledgeCalibration(bias = 0.1f, count = 1, right = 1, lastText = "旧线索"),
                predictions = listOf(HerSelfPrediction(id = "old-pred", kind = "feel", emotion = "喜", due = 1L)),
                calibration = mapOf("feel" to HerCalibrationCount(1, 0)),
                conflicts = listOf(HerCognitiveConflict(label = "旧冲突", pull = 0.3f, at = 10L, id = "old-conflict"))
            ),
            memoryLinks = listOf(
                HerEmotionMemoryLink(id = "old-link", scopeId = scope.id, sourceMessageId = "m-a",
                    memoryIds = listOf("mem-a"), dims = mapOf("喜" to 0.5f), intensity = 0.5f),
                HerEmotionMemoryLink(id = "invalid-link", scopeId = scope.id, memoryIds = listOf("missing-memory"),
                    dims = mapOf("悲" to 0.3f), intensity = 0.3f)
            )
        )
        val legacy = s0.copy(
            schemaVersion = 9,
            cognition = HerCognitionState(schemaVersion = 1, scopes = mapOf(scope.id to oldScope))
        )
        val migrated = PrologueHerPrecisionErasureMigration.migrate(legacy, "m10", null, 1L, 2L)
        // Direct precision migration owns Schema 10; Repository chains 10 -> 11 Inner World.
        assertEquals(HER_COGNITION_PROVENANCE_SCHEMA_VERSION, migrated.schemaVersion)
        assertEquals(HER_COGNITION_SCHEMA_VERSION, migrated.cognition.schemaVersion)
        val mscope = scopeOf(migrated, scope.id)
        assertTrue(mscope.memoryLinks.any { it.id == "old-link" })
        assertTrue(mscope.memoryLinks.none { it.id == "invalid-link" })
        val linkEvidence = mscope.provenance.evidence.filter {
            it.targetType == HER_PROV_EMOTION_LINK && it.targetId == "old-link"
        }
        assertTrue(linkEvidence.isNotEmpty() && linkEvidence.all { it.verified })
        assertTrue(mscope.provenance.legacyUnverifiedTargets.any { it.startsWith("$HER_PROV_CARE:") })
        assertTrue(mscope.provenance.legacyUnverifiedTargets.any { it.startsWith("$HER_PROV_KNOWLEDGE:") })
        assertTrue(mscope.provenance.evidence.none { it.targetType == HER_PROV_CARE && it.verified })
        val migCounts = migrated.migrationAudits.last { it.kind == HER_MIGRATION_KIND_COGNITION_PROVENANCE }.counts
        assertTrue(migCounts.contains("verifiedLinks=1"))
        assertTrue(migCounts.contains("droppedLinks=1"))
        // Idempotent normalization and refusal to re-run on schema 10.
        assertEquals(mscope, scopeOf(PrologueHerCognition.normalize(migrated), scope.id))
        assertTrue(runCatching { PrologueHerPrecisionErasureMigration.migrate(migrated, "again", null, 3L) }.isFailure)

        // Erasing an unrelated source safely downgrades all unverified old targets,
        // while the verified unrelated old-link remains (not reported as precise success).
        val erased = eraseMemoryFromState(migrated, scope.id, "mem-b", "test", 5000L)
        val after = scopeOf(erased, scope.id)
        assertTrue(after.psyche.cares.isEmpty())
        assertTrue(after.psyche.habits.isEmpty())
        assertTrue(after.psyche.usedActs.isEmpty())
        assertTrue(after.selfModel.agency.isEmpty())
        assertTrue(after.selfModel.agencyLog.isEmpty())
        assertEquals(0, after.selfModel.knowledge.count)
        assertTrue(after.selfModel.predictions.isEmpty())
        assertTrue(after.selfModel.conflicts.isEmpty())
        assertTrue(after.selfModel.calibration.isEmpty())
        assertTrue(after.memoryLinks.any { it.id == "old-link" })
        val audit = after.provenance.erasureAudits.last()
        assertEquals("PRECISE_WITH_DOWNGRADE", audit.mode)
        assertTrue(audit.downgradedCleared >= 7)
    }

    @Test
    fun `corrupt or missing source anchors downgrade safely instead of pretending precision`() {
        val s0 = seeded("m-a" to "mem-a", "m-x" to "mem-x")
        val scope = privateScope(s0)
        var state = applyCognition(s0, scope.id, "a", "m-a", mapOf("喜" to 0.5f), "猫", 1000L)
        val sc0 = scopeOf(state, scope.id)
        // Add a second care target whose only evidence has a corrupt anchor that
        // does not resolve in this Scope; the real source A care remains proven.
        val corruptScope = sc0.copy(
            psyche = sc0.psyche.copy(cares = sc0.psyche.cares + HerCareItem("鬼", 0.6f, 0f, 1, 1000L)),
            provenance = sc0.provenance.copy(
                evidence = sc0.provenance.evidence + HerCognitionEvidence(
                    id = "corrupt-care", targetType = HER_PROV_CARE, targetId = "鬼", sourceKey = "ghost",
                    anchors = listOf(HerCognitionSourceRef(HER_PROV_MEMORY, "ghost-memory")),
                    verified = true, contribution = mapOf("intensity" to 0.5f), recordedAt = 1000L
                )
            )
        )
        state = state.copy(cognition = state.cognition.copy(scopes = state.cognition.scopes + (scope.id to corruptScope)))
        val erased = eraseMemoryFromState(state, scope.id, "mem-x", "test", 5000L)
        val after = scopeOf(erased, scope.id)
        assertTrue(after.psyche.cares.none { it.text == "鬼" })
        // Real source A care is proven and should remain in this unrelated deletion.
        assertTrue(after.psyche.cares.any { it.text == "猫" })
        val audit = after.provenance.erasureAudits.last { it.mode.contains("DOWNGRADE") || it.mode == "SOURCE_INVALIDATED" }
        assertTrue(audit.mode != "PRECISE")
        assertTrue(audit.downgradedCleared >= 1)
        assertTrue(after.provenance.evidence.none { it.id == "corrupt-care" })
    }

    @Test
    fun `deletion is strictly scope local and ignores other scope sources`() = runTest {
        val base = base()
        val first = privateScope(base)
        val second = HerScope(
            id = "other-precise-scope", type = HER_SCOPE_TYPE_PRIVATE,
            characterInstanceId = base.characterInstanceId, ownerUserId = base.identity.ownerUserId
        )
        val state0 = base.copy(
            identity = base.identity.copy(scopes = base.identity.scopes + second),
            messages = listOf(
                HerChatMessage(id = "m-a", content = "A", scopeId = first.id, createdAt = 1L),
                HerChatMessage(id = "m-o", content = "O", scopeId = second.id, createdAt = 1L)
            ),
            memories = listOf(
                HerMemory(id = "mem-a", content = "A", scopeId = first.id, sourceMessageIds = listOf("m-a"),
                    lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE),
                HerMemory(id = "mem-o", content = "O", scopeId = second.id, sourceMessageIds = listOf("m-o"),
                    lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE)
            )
        )
        var state = applyCognition(state0, first.id, "a", "m-a", mapOf("喜" to 0.5f), "猫", 1000L)
        state = applyCognition(state, second.id, "o", "m-o", mapOf("喜" to 0.5f), "猫", 2000L)
        val secondBefore = scopeOf(state, second.id)
        val erased = eraseMemoryFromState(state, first.id, "mem-a", "test", 3000L)
        val firstAfter = scopeOf(erased, first.id)
        val secondAfter = scopeOf(erased, second.id)
        assertTrue(firstAfter.psyche.cares.isEmpty())
        assertTrue(firstAfter.memoryLinks.isEmpty())
        assertTrue(secondAfter.psyche.cares.any { it.text == "猫" })
        assertTrue(secondAfter.memoryLinks.isNotEmpty())
        assertEquals(secondBefore.provenance.evidence, secondAfter.provenance.evidence)
        assertEquals(secondBefore.psyche.cares, secondAfter.psyche.cares)
        assertTrue(secondAfter.provenance.erasureAudits.none { it.tombstoneId.isNotBlank() })
    }

    @Test
    fun `repeated same deletion is idempotent and does not remove surviving source`() {
        val s0 = seeded("m-a" to "mem-a", "m-b" to "mem-b")
        val scope = privateScope(s0)
        var state = applyCognition(s0, scope.id, "a", "m-a", mapOf("喜" to 0.5f), "猫", 1000L)
        state = applyCognition(state, scope.id, "b", "m-b", mapOf("喜" to 0.5f), "狗", 2000L)
        val first = eraseMemoryFromState(state, scope.id, "mem-a", "test", 3000L)
        val tombstone = first.memoryErasureTombstones.last { it.memoryId == "mem-a" }
        val second = PrologueHerCognition.eraseReferences(first, tombstone)
        assertEquals(scopeOf(first, scope.id).psyche.cares, scopeOf(second, scope.id).psyche.cares)
        assertEquals(scopeOf(first, scope.id).provenance.evidence, scopeOf(second, scope.id).provenance.evidence)
        assertEquals(scopeOf(first, scope.id).provenance.erasureAudits, scopeOf(second, scope.id).provenance.erasureAudits)
        val third = eraseMemoryFromState(first, scope.id, "mem-a", "test", 4000L)
        assertEquals(first, third)
        assertTrue(scopeOf(third, scope.id).psyche.cares.any { it.text == "狗" })
    }

    @Test
    fun `save failure leaves authoritative state unchanged and retry recovers`() = runTest {
        val s0 = seeded("m-a" to "mem-a")
        val scope = privateScope(s0)
        val state = applyCognition(s0, scope.id, "a", "m-a", mapOf("喜" to 0.5f), "猫", 1000L)
        val storage = PreciseFakeStorage(state)
        val coordinator = PrologueHerStateCoordinator(storage)
        val access = localAccess(state)
        storage.failSave = true
        val failed = coordinator.eraseMemory(access, "mem-a", "test", 5000L)
        assertTrue(failed is HerStateCommitResult.PersistFailed)
        assertEquals(state.cognition, storage.state.cognition)
        assertTrue(storage.state.memories.any { it.id == "mem-a" })
        assertEquals(0, storage.derivedCleanups)
        assertEquals(0, storage.saves - 1)

        storage.failSave = false
        val committed = coordinator.eraseMemory(access, "mem-a", "test", 6000L)
        assertTrue(committed is HerStateCommitResult.Committed)
        val saved = (committed as HerStateCommitResult.Committed).state
        assertTrue(saved.memories.none { it.id == "mem-a" })
        assertTrue(scopeOf(saved, scope.id).psyche.cares.isEmpty())
        assertEquals(1, storage.derivedCleanups)
        val reloaded = PrologueHerStateCoordinator(storage)
        assertTrue(reloaded.load() is HerStateReadResult.Success)
        assertEquals(saved.cognition, (reloaded.snapshot() as HerStateReadResult.Success).state.cognition)
        val retry = coordinator.eraseMemory(access, "mem-a", "test", 7000L)
        assertTrue(retry is HerStateCommitResult.Committed)
        assertEquals(saved.cognition, (retry as HerStateCommitResult.Committed).state.cognition)
    }

    @Test
    fun `backup rewrite removes erased source cognition and preserves surviving source`() {
        val s0 = seeded("m-a" to "mem-a", "m-b" to "mem-b")
        val scope = privateScope(s0)
        var state = applyCognition(s0, scope.id, "a", "m-a", mapOf("喜" to 0.5f), "猫", 1000L)
        state = applyCognition(state, scope.id, "b", "m-b", mapOf("喜" to 0.5f), "狗", 2000L)
        val erased = eraseMemoryFromState(state, scope.id, "mem-a", "test", 3000L)
        val tombstone = erased.memoryErasureTombstones.last { it.memoryId == "mem-a" }
        val cleaned = PrologueHerMemoryErasure.cleanBackupState(state, tombstone, 4000L)
        val cog = scopeOf(cleaned, scope.id)
        assertTrue(cog.psyche.cares.none { it.text == "猫" })
        assertTrue(cog.psyche.cares.any { it.text == "狗" })
        assertTrue(cog.memoryLinks.none { it.sourceMessageId == "m-a" })
        assertTrue(cog.memoryLinks.any { it.sourceMessageId == "m-b" })
        assertEquals("PRECISE", cog.provenance.erasureAudits.last().mode)
    }

    @Test
    fun `post erasure sleep recall and future reevocation cannot restore deleted source`() {
        val s0 = seeded("m-a" to "mem-a")
        val scope = privateScope(s0)
        var state = applyCognition(s0, scope.id, "a", "m-a",
            mapOf("悲" to 0.9f, "忧" to 0.8f), "猫", 1000L)
        state = PrologueHerCognition.ruminate(state, scope.id, 1001L)
        val erased = eraseMemoryFromState(state, scope.id, "mem-a", "test", 3000L)
        val slept = PrologueHerCognition.sleepMaintenance(erased, scope.id, 100_000L)
        val sc = scopeOf(slept, scope.id)
        assertTrue(sc.psyche.cares.isEmpty())
        assertTrue(sc.psyche.habits.isEmpty())
        assertTrue(sc.memoryLinks.isEmpty())
        assertNull(sc.emotion.ruminationId)
        assertTrue(sc.selfModel.predictions.isEmpty())
        // Recall of the erased memory ID cannot re-evoke a link or restore care.
        val recalled = PrologueHerCognition.applyInputEvent(
            slept, scope.id, "ev-recall", "想起那件事",
            appraisal = HerCognitiveAppraisal(feelings = emptyMap(), source = "model"),
            recalledMemoryIds = listOf("mem-a"), now = 200_000L, sourceMessageId = null
        )
        val afterRecall = scopeOf(recalled, scope.id)
        assertTrue(afterRecall.memoryLinks.none { it.memoryIds.contains("mem-a") })
        assertTrue(afterRecall.psyche.cares.none { it.text == "猫" })
        assertTrue(afterRecall.provenance.evidence.none { it.targetId == "mem-a" })
    }
}
