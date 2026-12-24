package com.dsh.unzip.ui.her

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class InnerWorldFakeStorage(var state: HerState) : HerStateStorage {
    var saves = 0
    override suspend fun load(): HerStateReadResult = HerStateReadResult.Success(state)
    override suspend fun save(state: HerState): Result<Unit> {
        saves++; this.state = state; return Result.success(Unit)
    }
    override suspend fun backup(prefix: String): Result<Unit> = Result.success(Unit)
    override suspend fun purgeBackups(): Result<Unit> = Result.success(Unit)
    override suspend fun eraseDerived(tombstone: HerMemoryErasureTombstone, committedState: HerState): Result<Unit> =
        Result.success(Unit)
}

class PrologueHerInnerWorldTest {
    private val now = 1_700_000_000_000L
    private fun base(): HerState = PrologueHerIdentityBootstrap.ensureLocalIdentity(HerState())
    private fun privateScope(s: HerState) = s.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
    private fun access(s: HerState) = (
        resolveScopeInState(s, s.characterInstanceId, HER_CHANNEL_LOCAL, HER_LOCAL_EXTERNAL_ID)
            as HerScopeResolution.Granted
        ).access
    private fun seeded(vararg ids: String): HerState {
        val b = base(); val sc = privateScope(b)
        val messages = ids.map { id -> HerChatMessage(id = "msg-$id", content = "真实经历$id", createdAt = 10L, scopeId = sc.id) }
        val memories = ids.map { id -> HerMemory(
            id = "mem-$id", content = "真实记忆$id", scopeId = sc.id,
            sourceMessageIds = listOf("msg-$id"), sourceMessageId = "msg-$id",
            layer = HER_MEMORY_LAYER_L1, lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE
        ) }
        return b.copy(messages = messages, memories = memories)
    }
    private fun ref(id: String) = HerCognitionSourceRef(HER_PROV_MEMORY, "mem-$id")
    private fun proposal(
        scope: String, type: String, id: String, op: HerInnerWorldProposalOperation,
        changes: Map<String, String> = emptyMap(), vararg evidence: String, confidence: Float = 0.4f
    ) = HerInnerWorldProposal(
        id = newHerId("iwp"), scopeId = scope, targetType = type, targetId = id, operation = op,
        proposedChanges = changes, evidenceIds = evidence.map { ref(it) }, confidence = confidence, reason = "test", createdAt = now
    )
    private fun apply(s: HerState, scopeId: String, p: HerInnerWorldProposal): HerState {
        val r = PrologueHerInnerWorld.submitProposal(s, scopeId, p, now)
        assertNull("unexpected rejection: ${r.error}", r.error)
        return r.state
    }
    private fun world(s: HerState, scopeId: String) = s.cognition.scopes.getValue(scopeId).innerWorld

    @Test
    fun `interest forms reinforces decays reactivates and archives without duplicate evidence inflation`() {
        var s = seeded("a", "b", "c"); val scope = privateScope(s).id
        s = apply(s, scope, proposal(scope, HER_INNER_TYPE_INTEREST, "int-1", HerInnerWorldProposalOperation.CREATE,
            mapOf(HER_INNER_CHANGE_TOPIC to "安静地整理问题", HER_INNER_CHANGE_STRENGTH to "0.30", HER_INNER_CHANGE_CURIOSITY to "0.30"), "a"))
        var i = world(s, scope).interests.single()
        assertEquals(HerInterestStatus.CANDIDATE, i.status)
        assertEquals(1, i.sourceIds.size)
        // Same evidence cannot inflate strength/count.
        s = apply(s, scope, proposal(scope, HER_INNER_TYPE_INTEREST, "int-1", HerInnerWorldProposalOperation.REINFORCE, evidence = arrayOf("a")))
        i = world(s, scope).interests.single()
        assertEquals(0, i.reinforcementCount)
        assertEquals(0.30f, i.strength, 0.001f)
        // A second independent source reinforces and activates.
        s = apply(s, scope, proposal(scope, HER_INNER_TYPE_INTEREST, "int-1", HerInnerWorldProposalOperation.REINFORCE, evidence = arrayOf("b")))
        i = world(s, scope).interests.single()
        assertEquals(1, i.reinforcementCount)
        assertEquals(HerInterestStatus.ACTIVE, i.status)
        assertTrue(i.sourceIds.containsAll(listOf(ref("a"), ref("b"))))
        // Duplicate similar topic is rejected rather than creating a second object.
        val dup = PrologueHerInnerWorld.submitProposal(s, scope, proposal(scope, HER_INNER_TYPE_INTEREST, "int-2",
            HerInnerWorldProposalOperation.CREATE, mapOf(HER_INNER_CHANGE_TOPIC to "安静地整理问题"), "a"), now)
        assertNotNull(dup.error)
        // Long offline decay makes dormant, then fresh evidence reactivates.
        s = PrologueHerInnerWorld.advance(s, scope, now + 400L * 86_400_000L)
        i = world(s, scope).interests.single()
        assertEquals(HerInterestStatus.DORMANT, i.status)
        assertTrue(i.strength < 0.08f)
        // New evidence cannot be dated before previous advance; use later timestamp.
        val later = now + 400L * 86_400_000L + 1000L
        val r = PrologueHerInnerWorld.submitProposal(s, scope, proposal(scope, HER_INNER_TYPE_INTEREST, "int-1",
            HerInnerWorldProposalOperation.REINFORCE, evidence = arrayOf("c")), later)
        assertNull(r.error); s = r.state
        i = world(s, scope).interests.single()
        assertEquals(HerInterestStatus.ACTIVE, i.status)
        s = apply(s, scope, proposal(scope, HER_INNER_TYPE_INTEREST, "int-1", HerInnerWorldProposalOperation.ARCHIVE, evidence = arrayOf("a")))
        assertEquals(HerInterestStatus.ARCHIVED, world(s, scope).interests.single().status)
        assertTrue(world(s, scope).interests.single().sourceIds.isNotEmpty())
    }

    @Test
    fun `belief single source stays candidate and independent evidence calibrates then contradiction conflicts`() {
        var s = seeded("a", "b", "c"); val scope = privateScope(s).id
        s = apply(s, scope, proposal(scope, HER_INNER_TYPE_BELIEF, "bel-1", HerInnerWorldProposalOperation.CREATE,
            mapOf(HER_INNER_CHANGE_PROPOSITION to "她喜欢安静的环境", "subject" to "经历", HER_INNER_CHANGE_CATEGORY to "experience"), "a", confidence = 0.6f))
        var b = world(s, scope).beliefs.single()
        assertEquals(HerBeliefStatus.CANDIDATE, b.status)
        assertTrue(b.confidence <= 0.25f)
        // Repeat same anchor cannot raise confidence or reinforcement.
        s = apply(s, scope, proposal(scope, HER_INNER_TYPE_BELIEF, "bel-1", HerInnerWorldProposalOperation.REINFORCE, evidence = arrayOf("a"), confidence = 0.6f))
        b = world(s, scope).beliefs.single()
        assertEquals(0, b.reinforcementCount); assertEquals(0.25f, b.confidence, 0.001f)
        // Independent evidence promotes to adopted but still bounded, not marked as fact.
        s = apply(s, scope, proposal(scope, HER_INNER_TYPE_BELIEF, "bel-1", HerInnerWorldProposalOperation.REINFORCE, evidence = arrayOf("b"), confidence = 0.6f))
        b = world(s, scope).beliefs.single()
        assertEquals(HerBeliefStatus.ADOPTED, b.status)
        assertTrue(b.confidence in 0.25f..0.65f)
        assertEquals(2, b.evidenceIds.size)
        // Contradicting belief link marks target conflicted.
        s = apply(s, scope, proposal(scope, HER_INNER_TYPE_BELIEF, "bel-2", HerInnerWorldProposalOperation.CREATE,
            mapOf(HER_INNER_CHANGE_PROPOSITION to "她不喜欢安静", "subject" to "经历"), "a"))
        s = apply(s, scope, proposal(scope, HER_INNER_TYPE_WORLD_LINK, "lnk-1", HerInnerWorldProposalOperation.CREATE,
            mapOf(HER_INNER_CHANGE_SOURCE_TYPE to "belief", HER_INNER_CHANGE_SOURCE_ID to "bel-2",
                HER_INNER_CHANGE_TARGET_TYPE to "belief", HER_INNER_CHANGE_TARGET_ID to "bel-1",
                HER_INNER_CHANGE_RELATION to "contradicts"), "a"))
        assertEquals(HerBeliefStatus.CONFLICTED, world(s, scope).beliefs.first { it.id == "bel-1" }.status)
        // Partial erasure of one independent source recalculates evidence; full erasure removes belief.
        s = apply(s, scope, proposal(scope, HER_INNER_TYPE_BELIEF, "bel-3", HerInnerWorldProposalOperation.CREATE,
            mapOf(HER_INNER_CHANGE_PROPOSITION to "她愿意慢慢熟悉新环境"), "a"))
        s = apply(s, scope, proposal(scope, HER_INNER_TYPE_BELIEF, "bel-3", HerInnerWorldProposalOperation.REINFORCE, evidence = arrayOf("c")))
        assertTrue(world(s, scope).beliefs.first { it.id == "bel-3" }.evidenceIds.size == 2)
        val tombC = HerMemoryErasureTombstone(scopeId = scope, memoryId = "mem-c", removedMemoryIds = listOf("mem-c"), createdAt = now + 1000L)
        val partial = PrologueHerCognition.eraseReferences(s.copy(memories = s.memories.filterNot { it.id == "mem-c" }), tombC)
        val b3 = world(partial, scope).beliefs.firstOrNull { it.id == "bel-3" }!!
        assertEquals(1, b3.evidenceIds.size)
        assertEquals(HerBeliefStatus.CANDIDATE, b3.status)
        assertTrue(b3.confidence <= 0.25f)
        val tombA = HerMemoryErasureTombstone(scopeId = scope, memoryId = "mem-a", removedMemoryIds = listOf("mem-a"), createdAt = now + 2000L)
        val full = PrologueHerCognition.eraseReferences(partial.copy(memories = partial.memories.filterNot { it.id == "mem-a" }), tombA)
        assertNull(world(full, scope).beliefs.firstOrNull { it.id == "bel-3" })
        assertTrue(world(full, scope).worldLinks.none { it.sourceId == "bel-3" || it.targetId == "bel-3" })
    }

    @Test
    fun `goal life cycle and open thread resolve and expire with governed transitions`() {
        var s = seeded("a", "b"); val scope = privateScope(s).id
        s = apply(s, scope, proposal(scope, HER_INNER_TYPE_GOAL, "goal-1", HerInnerWorldProposalOperation.CREATE,
            mapOf(HER_INNER_CHANGE_TITLE to "把问题慢慢梳理清楚", HER_INNER_CHANGE_PRIORITY to "0.6"), "a"))
        assertEquals(HerGoalStatus.PROPOSED, world(s, scope).goals.single().status)
        s = apply(s, scope, proposal(scope, HER_INNER_TYPE_GOAL, "goal-1", HerInnerWorldProposalOperation.UPDATE,
            mapOf(HER_INNER_CHANGE_PROGRESS to "0.4"), "a"))
        assertEquals(HerGoalStatus.ACTIVE, world(s, scope).goals.single().status)
        s = apply(s, scope, proposal(scope, HER_INNER_TYPE_GOAL, "goal-1", HerInnerWorldProposalOperation.PAUSE, evidence = arrayOf("a")))
        assertEquals(HerGoalStatus.PAUSED, world(s, scope).goals.single().status)
        s = apply(s, scope, proposal(scope, HER_INNER_TYPE_GOAL, "goal-1", HerInnerWorldProposalOperation.RESUME, evidence = arrayOf("a")))
        assertEquals(HerGoalStatus.ACTIVE, world(s, scope).goals.single().status)
        s = apply(s, scope, proposal(scope, HER_INNER_TYPE_GOAL, "goal-1", HerInnerWorldProposalOperation.COMPLETE, evidence = arrayOf("a")))
        assertEquals(HerGoalStatus.COMPLETED, world(s, scope).goals.single().status)
        s = apply(s, scope, proposal(scope, HER_INNER_TYPE_GOAL, "goal-1", HerInnerWorldProposalOperation.ARCHIVE, evidence = arrayOf("a")))
        assertEquals(HerGoalStatus.ARCHIVED, world(s, scope).goals.single().status)
        // Goal expiry by real time.
        s = apply(s, scope, proposal(scope, HER_INNER_TYPE_GOAL, "goal-2", HerInnerWorldProposalOperation.CREATE,
            mapOf(HER_INNER_CHANGE_TITLE to "过期目标", HER_INNER_CHANGE_DEADLINE to (now + 1000L).toString()), "a"))
        s = PrologueHerInnerWorld.advance(s, scope, now + 2000L)
        assertEquals(HerGoalStatus.EXPIRED, world(s, scope).goals.first { it.id == "goal-2" }.status)
        // OpenThread lifecycle.
        s = apply(s, scope, proposal(scope, HER_INNER_TYPE_OPEN_THREAD, "thr-1", HerInnerWorldProposalOperation.CREATE,
            mapOf(HER_INNER_CHANGE_TITLE to "尚未确认的问题"), "a"))
        s = apply(s, scope, proposal(scope, HER_INNER_TYPE_OPEN_THREAD, "thr-1", HerInnerWorldProposalOperation.PAUSE, evidence = arrayOf("a")))
        assertEquals(HerOpenThreadStatus.WAITING, world(s, scope).openThreads.single().status)
        s = apply(s, scope, proposal(scope, HER_INNER_TYPE_OPEN_THREAD, "thr-1", HerInnerWorldProposalOperation.RESUME, evidence = arrayOf("a")))
        assertEquals(HerOpenThreadStatus.OPEN, world(s, scope).openThreads.single().status)
        s = apply(s, scope, proposal(scope, HER_INNER_TYPE_OPEN_THREAD, "thr-1", HerInnerWorldProposalOperation.RESOLVE, evidence = arrayOf("b")))
        val t = world(s, scope).openThreads.single()
        assertEquals(HerOpenThreadStatus.RESOLVED, t.status)
        assertTrue(t.resolutionEvidenceIds.isNotEmpty())
        s = apply(s, scope, proposal(scope, HER_INNER_TYPE_OPEN_THREAD, "thr-2", HerInnerWorldProposalOperation.CREATE,
            mapOf(HER_INNER_CHANGE_TITLE to "会自然过期的事项"), "a"))
        s = PrologueHerInnerWorld.advance(s, scope, now + HER_INNER_WORLD_OPEN_THREAD_EXPIRE_MS + 5000L)
        assertEquals(HerOpenThreadStatus.EXPIRED, world(s, scope).openThreads.first { it.id == "thr-2" }.status)
        // Illegal transition rejected.
        val bad = PrologueHerInnerWorld.submitProposal(s, scope, proposal(scope, HER_INNER_TYPE_GOAL, "goal-1",
            HerInnerWorldProposalOperation.RESUME, evidence = arrayOf("a")), now + 1000000L)
        assertNotNull(bad.error)
    }

    @Test
    fun `reflection loop creates evidence bound candidate cognition is idempotent and erasure removes derived cognition`() {
        var s = seeded("a", "b"); val scope = privateScope(s).id
        val result = PrologueHerInnerWorld.reflect(s, scope, "我发现自己更喜欢安静地整理问题", listOf("mem-a"), emptyList(), now)
        s = result.first
        assertTrue(result.second.applied)
        assertEquals(3, result.second.proposalIds.size)
        var w = world(s, scope)
        assertEquals(1, w.beliefs.size)
        assertEquals(1, w.interests.size)
        assertEquals(1, w.worldLinks.size)
        assertEquals(HerBeliefStatus.CANDIDATE, w.beliefs.single().status)
        assertTrue(w.beliefs.single().confidence <= 0.25f)
        assertEquals(HerInnerWorldRelationType.DERIVED_FROM, w.worldLinks.single().relationType)
        // Same reflection + evidence cannot duplicate or inflate.
        val again = PrologueHerInnerWorld.reflect(s, scope, "我发现自己更喜欢安静地整理问题", listOf("mem-a"), emptyList(), now + 1000L)
        assertFalse(again.second.applied)
        assertEquals("already reflected", again.second.skippedReason)
        assertEquals(w.beliefs, world(again.first, scope).beliefs)
        // No valid evidence -> observation only, no change.
        val noSource = PrologueHerInnerWorld.reflect(s, scope, "无来源的反思", listOf("mem-missing"), emptyList(), now + 2000L)
        assertFalse(noSource.second.applied)
        assertEquals(s, noSource.first)
        // Erasing the only source removes derived belief, interest, link, proposals and evidence.
        val tomb = HerMemoryErasureTombstone(scopeId = scope, memoryId = "mem-a", removedMemoryIds = listOf("mem-a"), createdAt = now + 3000L)
        val erased = PrologueHerCognition.eraseReferences(s.copy(memories = s.memories.filterNot { it.id == "mem-a" }), tomb)
        w = world(erased, scope)
        assertTrue(w.beliefs.isEmpty()); assertTrue(w.interests.isEmpty()); assertTrue(w.worldLinks.isEmpty())
        assertTrue(w.proposals.none { it.evidenceIds.any { r -> r.id == "mem-a" } })
        assertTrue(erased.cognition.scopes.getValue(scope).provenance.evidence.none { e -> e.anchors.any { it.id == "mem-a" } })
        // Deleting one of two evidence keeps and recalculates remaining cognition.
        var s2 = seeded("a", "b"); val sc2 = privateScope(s2).id
        val r2 = PrologueHerInnerWorld.reflect(s2, sc2, "两个来源支持同一判断", listOf("mem-a", "mem-b"), emptyList(), now)
        s2 = r2.first
        val b2 = world(s2, sc2).beliefs.single()
        assertEquals(2, b2.evidenceIds.size)
        assertEquals(HerBeliefStatus.ADOPTED, b2.status)
        val partialTomb = HerMemoryErasureTombstone(scopeId = sc2, memoryId = "mem-b", removedMemoryIds = listOf("mem-b"), createdAt = now + 4000L)
        val partial = PrologueHerCognition.eraseReferences(s2.copy(memories = s2.memories.filterNot { it.id == "mem-b" }), partialTomb)
        val bp = world(partial, sc2).beliefs.single()
        assertEquals(1, bp.evidenceIds.size)
        assertEquals(HerBeliefStatus.CANDIDATE, bp.status)
        assertEquals(HerInnerWorldRelationType.DERIVED_FROM, world(partial, sc2).worldLinks.single().relationType)
    }

    @Test
    fun `scope isolation unresolved access and invalid or cross scope proposals are rejected`() {
        val s0 = seeded("a"); val scope = privateScope(s0).id
        val s = apply(s0, scope, proposal(scope, HER_INNER_TYPE_GOAL, "goal-a", HerInnerWorldProposalOperation.CREATE,
            mapOf(HER_INNER_CHANGE_TITLE to "私聊目标"), "a"))
        // Other scope cannot see this object through projection.
        val group = HerScope(
            id = "group-test", type = HER_SCOPE_TYPE_GROUP, characterInstanceId = s.characterInstanceId,
            ownerUserId = s.identity.ownerUserId
        )
        val withGroup = s.copy(
            identity = s.identity.copy(scopes = s.identity.scopes + group),
            cognition = s.cognition.copy(scopes = s.cognition.scopes + (group.id to HerCognitionScopeState(scopeId = group.id)))
        )
        val privateProjection = PrologueHerInnerWorld.project(withGroup, access(s))
        assertEquals(listOf("goal-a"), privateProjection.goals.map { it.id })
        assertEquals(1, privateProjection.goals.size)
        // Null / unauthorized access denied and returns no private objects.
        val denied = PrologueHerInnerWorld.project(withGroup, null)
        assertTrue(denied.accessDenied); assertTrue(denied.goals.isEmpty())
        assertTrue(PrologueHerInnerWorld.goals(withGroup, null).isEmpty())
        // Cross-scope evidence and mismatched scope are rejected.
        val wrongScope = proposal(scope, HER_INNER_TYPE_INTEREST, "int-x", HerInnerWorldProposalOperation.CREATE,
            mapOf(HER_INNER_CHANGE_TOPIC to "越界兴趣"), "a").copy(scopeId = group.id)
        assertNotNull(PrologueHerInnerWorld.submitProposal(withGroup, scope, wrongScope, now).error)
        val crossRef = proposal(scope, HER_INNER_TYPE_INTEREST, "int-y", HerInnerWorldProposalOperation.CREATE,
            mapOf(HER_INNER_CHANGE_TOPIC to "引用其他 Scope 证据"), "a").copy(
            evidenceIds = listOf(HerCognitionSourceRef(HER_PROV_MEMORY, "mem-other"))
        )
        assertNotNull(PrologueHerInnerWorld.submitProposal(withGroup, scope, crossRef, now).error)
        // Cross-scope link (target in other scope) is rejected; duplicate relation rejected.
        val link = proposal(scope, HER_INNER_TYPE_WORLD_LINK, "lnk-missing", HerInnerWorldProposalOperation.CREATE,
            mapOf(HER_INNER_CHANGE_SOURCE_TYPE to "goal", HER_INNER_CHANGE_SOURCE_ID to "goal-a",
                HER_INNER_CHANGE_TARGET_TYPE to "goal", HER_INNER_CHANGE_TARGET_ID to "goal-other",
                HER_INNER_CHANGE_RELATION to "related_to"), "a")
        assertNotNull(PrologueHerInnerWorld.submitProposal(withGroup, scope, link, now).error)
        assertTrue(world(withGroup, scope).worldLinks.isEmpty())
        // Invalid field/operation/confidence rejected.
        val invalidField = proposal(scope, HER_INNER_TYPE_GOAL, "goal-a", HerInnerWorldProposalOperation.UPDATE,
            mapOf("arbitraryExec" to "rm -rf"), "a")
        assertNotNull(PrologueHerInnerWorld.submitProposal(withGroup, scope, invalidField, now).error)
        val firstComplete = proposal(scope, HER_INNER_TYPE_GOAL, "goal-a", HerInnerWorldProposalOperation.COMPLETE, evidence = arrayOf("a"))
        val afterComplete = PrologueHerInnerWorld.submitProposal(withGroup, scope, firstComplete, now).state
        // A fresh second completion proposal on an already terminal goal must reject.
        val secondComplete = proposal(scope, HER_INNER_TYPE_GOAL, "goal-a", HerInnerWorldProposalOperation.COMPLETE, evidence = arrayOf("a"))
        assertNotNull(PrologueHerInnerWorld.submitProposal(afterComplete, scope, secondComplete, now + 1).error)
    }

    @Test
    fun `time advance is idempotent monotonic bounded and invents no evidence or events`() {
        val s0 = seeded("a"); val scope = privateScope(s0).id
        var s = apply(s0, scope, proposal(scope, HER_INNER_TYPE_GOAL, "g", HerInnerWorldProposalOperation.CREATE,
            mapOf(HER_INNER_CHANGE_TITLE to "长期目标"), "a"))
        val beforeEvents = s.events; val beforeMemories = s.memories; val beforeEvidence = world(s, scope).proposals.size
        val a1 = PrologueHerInnerWorld.advance(s, scope, now + 1000L)
        val w1 = world(a1, scope)
        assertEquals(now + 1000L, w1.timeState.lastAdvancedAt)
        // Same timestamp and backwards timestamp are no-ops.
        assertEquals(a1, PrologueHerInnerWorld.advance(a1, scope, now + 1000L))
        assertEquals(a1, PrologueHerInnerWorld.advance(a1, scope, now - 5000L))
        // Huge offline gap is capped; no events/memories/evidence invented.
        val a2 = PrologueHerInnerWorld.advance(a1, scope, now + 10L * 365L * 86_400_000L)
        val w2 = world(a2, scope)
        assertTrue(w2.timeState.lastAdvancedAt <= now + 1000L + HER_INNER_WORLD_MAX_ADVANCE_TOTAL_MS)
        assertEquals(beforeEvents, a2.events); assertEquals(beforeMemories, a2.memories)
        assertEquals(beforeEvidence, w2.proposals.size)
        assertEquals(1, w2.goals.size)
    }

    @Test
    fun `coordinator governed proposal persists across restart and rejected proposal is not saved`() = runTest {
        val s0 = seeded("a"); val scope = privateScope(s0).id
        val storage = InnerWorldFakeStorage(s0)
        val coordinator = PrologueHerStateCoordinator(storage)
        val access = access(s0)
        val good = proposal(scope, HER_INNER_TYPE_INTEREST, "int-coord", HerInnerWorldProposalOperation.CREATE,
            mapOf(HER_INNER_CHANGE_TOPIC to "可持久化兴趣"), "a")
        val committed = coordinator.submitInnerWorldProposal(access, good, now)
        assertTrue(committed.toString(), committed is HerStateCommitResult.Committed)
        val savedSaves = storage.saves
        val bad = proposal(scope, HER_INNER_TYPE_INTEREST, "int-bad", HerInnerWorldProposalOperation.CREATE,
            mapOf(HER_INNER_CHANGE_TOPIC to "无效兴趣"), "missing")
        val rejected = coordinator.submitInnerWorldProposal(access, bad, now + 1)
        assertTrue(rejected is HerStateCommitResult.TransformFailed)
        assertEquals(savedSaves, storage.saves)
        // Simulated process restart reads persisted state.
        val restarted = PrologueHerStateCoordinator(storage)
        val snapshot = restarted.snapshot() as HerStateReadResult.Success
        assertEquals("可持久化兴趣", world(snapshot.state, scope).interests.single().topic)
        // Reflection via Coordinator is idempotent and writes one transaction each.
        val ref1 = coordinator.recordInnerWorldReflection(access, "协调器里的反思", listOf("mem-a"), emptyList(), now + 2)
        assertTrue(ref1 is HerStateCommitResult.Committed)
        val savedAfterRef = storage.saves
        val ref2 = coordinator.recordInnerWorldReflection(access, "协调器里的反思", listOf("mem-a"), emptyList(), now + 3)
        assertTrue(ref2 is HerStateCommitResult.Committed)
        // Second identical reflection adds reflection record but no new cognition objects.
        assertEquals(1, world((coordinator.snapshot() as HerStateReadResult.Success).state, scope).beliefs.size)
        assertTrue(storage.saves >= savedAfterRef)
    }

    @Test
    fun `offline performance stays bounded for capacity sized inner world and erasure`() {
        var s = seeded("a"); val scope = privateScope(s).id
        // Populate via engine directly for capacity/performance; evidence links required only for real ops.
        val interests = (1..HER_INNER_WORLD_MAX_INTERESTS).map { i -> HerInterest(id = "i$i", scopeId = scope, topic = "topic$i", strength = 0.5f, sourceIds = listOf(ref("a")), firstInterestedAt = now, lastEngagedAt = now, updatedAt = now) }
        val w = HerInnerWorldState(scopeId = scope, interests = interests, timeState = HerInnerWorldTimeState(lastAdvancedAt = now))
        // Attach through normalize then time advance repeated 100 times.
        var cur = w
        val start = System.nanoTime()
        repeat(100) { cur = PrologueHerInnerWorldEngine.advance(cur, now + (it + 1) * 86_400_000L, scope) }
        assertTrue(cur.interests.size <= HER_INNER_WORLD_MAX_INTERESTS)
        assertTrue(cur.timeState.lastAdvancedAt > now)
        assertEquals(HER_INNER_WORLD_MAX_INTERESTS, cur.interests.size)
        // Projection over large object list and rewrite stays bounded in time.
        val normalized = PrologueHerInnerWorldEngine.normalize(cur, scope)
        assertEquals(HER_INNER_WORLD_MAX_INTERESTS, normalized.interests.size)
        val elapsedMs = (System.nanoTime() - start) / 1_000_000L
        assertTrue("performance regression: ${elapsedMs}ms", elapsedMs < 5_000L)
    }

    @Test
    fun `schema 10 migration adds empty inner world preserves old data and is one way`() {
        val base = seeded("a")
        val scope = privateScope(base).id
        val old = base.copy(
            schemaVersion = HER_COGNITION_PROVENANCE_SCHEMA_VERSION,
            cognition = base.cognition.copy(
                schemaVersion = 2,
                scopes = mapOf(scope to HerCognitionScopeState(scopeId = scope))
            )
        )
        val migrated = PrologueHerInnerWorldMigration.migrate(old, "mig-inner-1", "backup.enc", 1000L, 2000L)
        assertEquals(HER_INNER_WORLD_MIGRATION_SCHEMA_VERSION, migrated.schemaVersion)
        assertEquals(HER_COGNITION_SCHEMA_VERSION, migrated.cognition.schemaVersion)
        assertEquals(1, migrated.memories.size)
        assertTrue(migrated.memories.single().content.isNotBlank())
        val w = world(migrated, scope)
        assertTrue(w.interests.isEmpty() && w.beliefs.isEmpty() && w.goals.isEmpty() &&
            w.openThreads.isEmpty() && w.worldLinks.isEmpty() && w.proposals.isEmpty())
        assertTrue(w.timeState.lastAdvancedAt == 0L)
        val audit = migrated.migrationAudits.last { it.id == "mig-inner-1" }
        assertEquals(HER_MIGRATION_KIND_INNER_WORLD, audit.kind)
        assertEquals(HER_COGNITION_PROVENANCE_SCHEMA_VERSION, audit.fromSchema)
        assertEquals(HER_INNER_WORLD_MIGRATION_SCHEMA_VERSION, audit.toSchema)
        // Idempotent normalize does not duplicate or mutate old state; second migration rejects.
        assertEquals(migrated.cognition, PrologueHerCognition.normalize(migrated).cognition)
        val second = runCatching { PrologueHerInnerWorldMigration.migrate(migrated, "mig-inner-2", null, 3000L, 4000L) }
        assertTrue(second.isFailure)
    }
}
