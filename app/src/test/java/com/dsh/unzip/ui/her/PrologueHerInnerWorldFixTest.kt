package com.dsh.unzip.ui.her

import com.google.gson.GsonBuilder
import com.google.gson.JsonParser
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PrologueHerInnerWorldFixTest {
    @get:Rule val temp = TemporaryFolder()

    private class FixCipher(private val key: Int = 0x47) : PrologueHerCipher {
        private fun apply(bytes: ByteArray): ByteArray = ByteArray(bytes.size) { i ->
            (bytes[i].toInt() xor key).toByte()
        }
        override fun encrypt(plain: ByteArray): ByteArray = apply(plain)
        override fun decrypt(blob: ByteArray): ByteArray = apply(blob)
    }
    private val cipher = FixCipher()
    private val gson = GsonBuilder().disableHtmlEscaping().create()
    private val now = 1_700_000_000_000L

    private fun base(): HerState = PrologueHerIdentityBootstrap.ensureLocalIdentity(HerState())
    private fun privateScope(s: HerState) = s.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
    private fun access(s: HerState): HerAccessContext = (
        resolveScopeInState(s, s.characterInstanceId, HER_CHANNEL_LOCAL, HER_LOCAL_EXTERNAL_ID)
            as HerScopeResolution.Granted
        ).access

    private fun seeded(vararg ids: String): HerState {
        val b = base(); val sc = privateScope(b)
        return b.copy(
            messages = ids.map { HerChatMessage(id = "msg-$it", content = "真实经历$it", createdAt = 10L, scopeId = sc.id) },
            memories = ids.map { id ->
                HerMemory(
                    id = "mem-$id", content = "真实记忆$id", scopeId = sc.id,
                    sourceMessageIds = listOf("msg-$id"), sourceMessageId = "msg-$id",
                    layer = HER_MEMORY_LAYER_L1, lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE
                )
            }
        )
    }

    private fun memRef(id: String) = HerCognitionSourceRef(HER_PROV_MEMORY, id)
    private fun eventRef(id: String) = HerCognitionSourceRef(HER_PROV_EVENT, id)
    private fun proposal(
        scope: String, type: String, id: String, op: HerInnerWorldProposalOperation,
        changes: Map<String, String> = emptyMap(), vararg evidence: HerCognitionSourceRef,
        confidence: Float = 0.4f
    ) = HerInnerWorldProposal(
        id = newHerId("fix-iwp"), scopeId = scope, targetType = type, targetId = id,
        operation = op, proposedChanges = changes, evidenceIds = evidence.toList(),
        confidence = confidence, reason = "fix-test", createdAt = now
    )

    private fun apply(s: HerState, scope: String, p: HerInnerWorldProposal): HerState {
        val r = PrologueHerInnerWorld.submitProposal(s, scope, p, now)
        assertNull("unexpected proposal rejection: ${r.error}", r.error)
        return r.state
    }
    private fun world(s: HerState, scope: String) = s.cognition.scopes.getValue(scope).innerWorld

    private fun createBelief(s: HerState, scope: String, id: String, proposition: String, vararg refs: HerCognitionSourceRef): HerState =
        apply(s, scope, proposal(
            scope, HER_INNER_TYPE_BELIEF, id, HerInnerWorldProposalOperation.CREATE,
            mapOf(HER_INNER_CHANGE_PROPOSITION to proposition, "subject" to "测试对象"), *refs
        ))

    private fun contradict(
        s: HerState, scope: String, linkId: String, sourceBeliefId: String, targetBeliefId: String,
        vararg refs: HerCognitionSourceRef
    ): HerState = apply(s, scope, proposal(
        scope, HER_INNER_TYPE_WORLD_LINK, linkId, HerInnerWorldProposalOperation.CREATE,
        mapOf(
            HER_INNER_CHANGE_SOURCE_TYPE to HER_INNER_TYPE_BELIEF, HER_INNER_CHANGE_SOURCE_ID to sourceBeliefId,
            HER_INNER_CHANGE_TARGET_TYPE to HER_INNER_TYPE_BELIEF, HER_INNER_CHANGE_TARGET_ID to targetBeliefId,
            HER_INNER_CHANGE_RELATION to HerInnerWorldRelationType.CONTRADICTS.value
        ), *refs
    ))

    private fun eraseMemories(s: HerState, scope: String, vararg removed: String, at: Long = now + 10_000L): HerState {
        val present = s.memories.filter { it.id in removed }.map { it.id }
        val tombstone = HerMemoryErasureTombstone(
            scopeId = scope, memoryId = removed.firstOrNull().orEmpty(),
            removedMemoryIds = present, createdAt = at
        )
        return PrologueHerCognition.eraseReferences(
            s.copy(memories = s.memories.filterNot { it.id in removed }), tombstone
        )
    }

    // ---------- P1 Scope initialization / migration / persistence ----------

    @Test
    fun `normalize binds default empty inner world to scope and isolates foreign containers`() {
        val bound = PrologueHerInnerWorldEngine.normalize(HerInnerWorldState(), "scope-a")
        assertEquals("scope-a", bound.scopeId)
        assertTrue(bound.interests.isEmpty() && bound.beliefs.isEmpty())
        // Idempotent normalize keeps the bound empty container.
        assertEquals(bound, PrologueHerInnerWorldEngine.normalize(bound, "scope-a"))

        val foreign = HerInnerWorldState(
            scopeId = "scope-b",
            interests = listOf(HerInterest(id = "foreign-i", scopeId = "scope-b", topic = "只属于 B")),
            beliefs = listOf(HerBelief(id = "foreign-b", scopeId = "scope-b", proposition = "只属于 B 的判断"))
        )
        val isolatedInA = PrologueHerInnerWorldEngine.normalize(foreign, "scope-a")
        assertEquals("scope-a", isolatedInA.scopeId)
        assertTrue(isolatedInA.interests.isEmpty() && isolatedInA.beliefs.isEmpty())
        // Original foreign data was not rewritten/re-attributed.
        assertEquals("scope-b", foreign.scopeId)
        assertEquals("scope-b", foreign.interests.single().scopeId)
        // Same-scope normalization keeps its own data.
        val sameB = PrologueHerInnerWorldEngine.normalize(foreign, "scope-b")
        assertEquals(listOf("foreign-i"), sameB.interests.map { it.id })
        assertEquals("scope-b", sameB.interests.single().scopeId)
        // A foreign-scoped object inside a same-scoped container is dropped, not adopted.
        val mixed = HerInnerWorldState(
            scopeId = "scope-a",
            interests = listOf(HerInterest(id = "wrong-object", scopeId = "scope-b", topic = "越界对象"))
        )
        assertTrue(PrologueHerInnerWorldEngine.normalize(mixed, "scope-a").interests.isEmpty())
    }

    @Test
    fun `real schema 10 encrypted state migrates with bound inner world preserves data and persists first interest and belief`() = runTest {
        val b = base(); val sc = privateScope(b)
        val old = b.copy(
            schemaVersion = 10,
            stateRevision = 5L,
            legacyMigrationVersion = HER_LEGACY_MIGRATION_VERSION,
            messages = listOf(HerChatMessage(id = "old-msg", content = "旧版本里的真实对话", createdAt = 111L, scopeId = sc.id)),
            memories = listOf(
                HerMemory(id = "old-mem-a", content = "旧版本里的记忆 A", scopeId = sc.id,
                    sourceMessageIds = listOf("old-msg"), sourceMessageId = "old-msg",
                    layer = HER_MEMORY_LAYER_L1, lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE),
                HerMemory(id = "old-mem-d", content = "旧版本里的记忆 D", scopeId = sc.id,
                    sourceMessageIds = listOf("old-msg"), sourceMessageId = "old-msg",
                    layer = HER_MEMORY_LAYER_L1, lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE)
            ),
            events = listOf(HerEvent(id = "old-evt", summary = "旧版本事件", scopeId = sc.id,
                sourceMessageId = "old-msg", sourceMessageIds = listOf("old-msg"),
                lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE)),
            cognition = HerCognitionState(
                schemaVersion = 2,
                scopes = mapOf(sc.id to HerCognitionScopeState(
                    scopeId = sc.id,
                    emotion = HerEmotionState(dims = mapOf("喜" to 0.35f), lastTickAt = 100L),
                    updatedAt = 120L
                ))
            )
        )
        // Real older JSON: innerWorld field absent (as emitted by 1.7.0).
        val root = JsonParser.parseString(gson.toJson(old)).asJsonObject
        val scopes = root.getAsJsonObject("cognition").getAsJsonObject("scopes")
        scopes.entrySet().forEach { (_, value) -> value.asJsonObject.remove("innerWorld") }
        val stateFile = File(temp.root, "state.enc")
        val backupDir = File(temp.root, "backup").apply { mkdirs() }
        stateFile.writeBytes(cipher.encrypt(root.toString().toByteArray(Charsets.UTF_8)))
        val repo = PrologueHerStateRepository(stateFile, backupDir, cipher)
        val loadedResult = repo.load()
        assertTrue("load failed: $loadedResult", loadedResult is HerStateReadResult.Success)
        val loaded = loadedResult as HerStateReadResult.Success
        assertTrue(loaded.migrated)
        val migratedState = loaded.state
        assertEquals(HER_SCHEMA_VERSION, migratedState.schemaVersion)
        assertEquals(HER_COGNITION_SCHEMA_VERSION, migratedState.cognition.schemaVersion)
        assertEquals("旧版本里的记忆 A", migratedState.memories.first { it.id == "old-mem-a" }.content)
        assertEquals("旧版本事件", migratedState.events.single().summary)
        assertEquals(0.35f, migratedState.cognition.scopes.getValue(sc.id).emotion.dims["喜"]!!, 0.001f)
        val migratedWorld = migratedState.cognition.scopes.getValue(sc.id).innerWorld
        assertEquals(sc.id, migratedWorld.scopeId)
        assertEquals(sc.id, migratedState.cognition.scopes.getValue(sc.id).scopeId)
        assertTrue(migratedWorld.interests.isEmpty() && migratedWorld.beliefs.isEmpty())
        assertTrue(migratedState.migrationAudits.any {
            it.kind == HER_MIGRATION_KIND_INNER_WORLD && it.fromSchema == 10 && it.toSchema == 11
        })

        // First Interest and Belief after migration.
        val a = access(migratedState)
        var s = migratedState
        val interest = proposal(sc.id, HER_INNER_TYPE_INTEREST, "old-first-interest", HerInnerWorldProposalOperation.CREATE,
            mapOf(HER_INNER_CHANGE_TOPIC to "迁移后的第一个兴趣", HER_INNER_CHANGE_STRENGTH to "0.3"),
            memRef("old-mem-a"))
        s = apply(s, sc.id, interest)
        val belief = proposal(sc.id, HER_INNER_TYPE_BELIEF, "old-first-belief", HerInnerWorldProposalOperation.CREATE,
            mapOf(HER_INNER_CHANGE_PROPOSITION to "迁移后可以形成候选判断", "subject" to "旧数据"),
            eventRef("old-evt"), confidence = 0.3f)
        s = apply(s, sc.id, belief)
        assertEquals("迁移后的第一个兴趣", world(s, sc.id).interests.single().topic)
        assertEquals(HerBeliefStatus.CANDIDATE, world(s, sc.id).beliefs.single().status)
        assertEquals(sc.id, world(s, sc.id).interests.single().scopeId)
        assertEquals(sc.id, world(s, sc.id).beliefs.single().scopeId)

        // Save/reload preserves both objects and the bound Scope ID.
        repo.saveBlocking(s)
        val rawAfterSave = JsonParser.parseString(
            cipher.decrypt(stateFile.readBytes()).toString(Charsets.UTF_8)
        ).asJsonObject
        val savedWorld = rawAfterSave.getAsJsonObject("cognition").getAsJsonObject("scopes")
            .getAsJsonObject(sc.id).getAsJsonObject("innerWorld")
        assertEquals(sc.id, savedWorld.get("scopeId").asString)
        val reloaded = PrologueHerStateRepository(stateFile, backupDir, cipher).load()
        assertTrue(reloaded is HerStateReadResult.Success)
        val reloadedState = (reloaded as HerStateReadResult.Success).state
        assertFalse(reloaded.migrated)
        val rw = world(reloadedState, sc.id)
        assertEquals(sc.id, rw.scopeId)
        assertEquals(listOf("old-first-interest"), rw.interests.map { it.id })
        assertEquals(listOf("old-first-belief"), rw.beliefs.map { it.id })
        assertTrue(rw.interests.single().sourceIds.contains(memRef("old-mem-a")))
        assertTrue(rw.beliefs.single().evidenceIds.contains(eventRef("old-evt")))
        // Private Scope A projection cannot read a separate group Scope's objects.
        val group = HerScope(id = "fix-group-scope", type = HER_SCOPE_TYPE_GROUP,
            characterInstanceId = reloadedState.characterInstanceId, ownerUserId = reloadedState.identity.ownerUserId)
        val groupWorld = PrologueHerInnerWorldEngine.normalize(
            HerInnerWorldState(scopeId = group.id, interests = listOf(HerInterest(id = "group-only", scopeId = group.id, topic = "群聊内部世界"))),
            group.id
        )
        val withGroup = reloadedState.copy(
            identity = reloadedState.identity.copy(scopes = reloadedState.identity.scopes + group),
            cognition = reloadedState.cognition.copy(scopes = reloadedState.cognition.scopes + (group.id to HerCognitionScopeState(scopeId = group.id, innerWorld = groupWorld)))
        )
        val privateProjection = PrologueHerInnerWorld.project(withGroup, access(withGroup))
        assertTrue(privateProjection.interests.none { it.id == "group-only" })
        assertEquals(listOf("old-first-interest"), privateProjection.interests.map { it.id })
    }

    @Test
    fun `repository save path binds an unbound empty inner world before encryption`() = runTest {
        val b = base(); val sc = privateScope(b)
        val state = b.copy(cognition = HerCognitionState(
            schemaVersion = HER_COGNITION_SCHEMA_VERSION,
            scopes = mapOf(sc.id to HerCognitionScopeState(scopeId = sc.id, innerWorld = HerInnerWorldState()))
        ))
        val stateFile = File(temp.root, "raw-save.enc")
        val backupDir = File(temp.root, "raw-save-backup").apply { mkdirs() }
        val repo = PrologueHerStateRepository(stateFile, backupDir, cipher)
        repo.saveBlocking(state)
        val raw = JsonParser.parseString(cipher.decrypt(stateFile.readBytes()).toString(Charsets.UTF_8)).asJsonObject
        assertEquals(sc.id, raw.getAsJsonObject("cognition").getAsJsonObject("scopes")
            .getAsJsonObject(sc.id).getAsJsonObject("innerWorld").get("scopeId").asString)
    }

    // ---------- P1 CONTRADICTS ERASURE recalculation ----------

    @Test
    fun `erasing the only contradiction source clears conflict without unconditional adoption`() {
        var s = seeded("a", "b"); val sc = privateScope(s).id
        s = createBelief(s, sc, "bel-target", "目标判断", memRef("mem-a"))
        s = createBelief(s, sc, "bel-source", "唯一反证判断", memRef("mem-b"))
        s = contradict(s, sc, "link-1", "bel-source", "bel-target", memRef("mem-b"))
        assertEquals(HerBeliefStatus.CONFLICTED, world(s, sc).beliefs.first { it.id == "bel-target" }.status)
        assertEquals(listOf("bel-source"), world(s, sc).beliefs.first { it.id == "bel-target" }.contradictionIds)

        val erased = eraseMemories(s, sc, "mem-b")
        val target = world(erased, sc).beliefs.single { it.id == "bel-target" }
        assertTrue(world(erased, sc).worldLinks.none { it.id == "link-1" })
        assertTrue(target.contradictionIds.isEmpty())
        assertEquals(HerBeliefStatus.CANDIDATE, target.status)
        assertTrue(target.confidence <= 0.25f)
        // No residual contradiction contribution or evidence on target/link.
        assertTrue(erased.cognition.scopes.getValue(sc).provenance.evidence.none { e ->
            e.targetId == "link-1" || (e.targetId == "bel-target" && e.contribution.containsKey("contradiction"))
        })
    }

    @Test
    fun `two contradiction sources remain conflicted after one erased and fully recompute after both erased`() {
        var s = seeded("a", "d", "b", "c"); val sc = privateScope(s).id
        s = createBelief(s, sc, "bel-target", "需要证据校准的判断", memRef("mem-a"))
        s = apply(s, sc, proposal(sc, HER_INNER_TYPE_BELIEF, "bel-target", HerInnerWorldProposalOperation.REINFORCE, evidence = arrayOf(memRef("mem-d"))))
        assertEquals(HerBeliefStatus.ADOPTED, world(s, sc).beliefs.first { it.id == "bel-target" }.status)
        s = createBelief(s, sc, "bel-s1", "反证一", memRef("mem-b"))
        s = createBelief(s, sc, "bel-s2", "反证二", memRef("mem-c"))
        s = contradict(s, sc, "link-1", "bel-s1", "bel-target", memRef("mem-b"))
        s = contradict(s, sc, "link-2", "bel-s2", "bel-target", memRef("mem-c"))
        var target = world(s, sc).beliefs.first { it.id == "bel-target" }
        assertEquals(HerBeliefStatus.CONFLICTED, target.status)
        assertEquals(setOf("bel-s1", "bel-s2"), target.contradictionIds.toSet())

        val afterFirst = eraseMemories(s, sc, "mem-b", at = now + 20_000L)
        target = world(afterFirst, sc).beliefs.first { it.id == "bel-target" }
        assertEquals(HerBeliefStatus.CONFLICTED, target.status)
        assertEquals(listOf("bel-s2"), target.contradictionIds)
        assertTrue(world(afterFirst, sc).worldLinks.none { it.id == "link-1" })
        assertTrue(world(afterFirst, sc).worldLinks.any { it.id == "link-2" })

        val afterSecond = eraseMemories(afterFirst, sc, "mem-c", at = now + 30_000L)
        target = world(afterSecond, sc).beliefs.first { it.id == "bel-target" }
        assertTrue(world(afterSecond, sc).worldLinks.isEmpty())
        assertTrue(target.contradictionIds.isEmpty())
        assertEquals(HerBeliefStatus.ADOPTED, target.status)
        assertEquals(2, target.evidenceIds.size)
        assertTrue(target.confidence >= 0.37f)
    }

    @Test
    fun `erasing support and contradiction together recalculates remaining belief evidence and is idempotent`() {
        var s = seeded("a", "d", "b", "c"); val sc = privateScope(s).id
        s = createBelief(s, sc, "bel-target", "同时删除支持与反证", memRef("mem-a"))
        s = apply(s, sc, proposal(sc, HER_INNER_TYPE_BELIEF, "bel-target", HerInnerWorldProposalOperation.REINFORCE, evidence = arrayOf(memRef("mem-d"))))
        s = createBelief(s, sc, "bel-s1", "反证一", memRef("mem-b"))
        s = createBelief(s, sc, "bel-s2", "反证二", memRef("mem-c"))
        s = contradict(s, sc, "link-1", "bel-s1", "bel-target", memRef("mem-b"))
        s = contradict(s, sc, "link-2", "bel-s2", "bel-target", memRef("mem-c"))

        // Remove support mem-a and contradiction mem-b together.
        val erased = eraseMemories(s, sc, "mem-a", "mem-b", at = now + 40_000L)
        var target = world(erased, sc).beliefs.first { it.id == "bel-target" }
        assertEquals(HerBeliefStatus.CONFLICTED, target.status)
        assertEquals(listOf("mem-d"), target.evidenceIds.map { it.id })
        assertEquals(listOf("bel-s2"), target.contradictionIds)
        assertTrue(world(erased, sc).worldLinks.none { it.id == "link-1" })

        // Repeated identical ERASURE must not drift state/provenance.
        val requested = listOf("mem-a", "mem-b")
        val tomb = HerMemoryErasureTombstone(
            scopeId = sc, memoryId = "mem-a", removedMemoryIds = requested,
            createdAt = now + 40_000L
        )
        val repeat = PrologueHerCognition.eraseReferences(erased, tomb)
        assertEquals(erased.cognition, repeat.cognition)
        assertEquals(erased.memories, repeat.memories)

        // Remove remaining contradiction and support; belief/links disappear.
        val finalState = eraseMemories(erased, sc, "mem-c", "mem-d", at = now + 50_000L)
        assertNull(world(finalState, sc).beliefs.firstOrNull { it.id == "bel-target" })
        assertTrue(world(finalState, sc).worldLinks.isEmpty())
    }

    @Test
    fun `erasure of a source in one scope never removes another scope contradiction evidence or relation`() {
        var s = seeded("a", "b"); val sc = privateScope(s).id
        val group = HerScope(id = "fix-erase-group", type = HER_SCOPE_TYPE_GROUP,
            characterInstanceId = s.characterInstanceId, ownerUserId = s.identity.ownerUserId)
        s = s.copy(
            identity = s.identity.copy(scopes = s.identity.scopes + group),
            messages = s.messages + HerChatMessage(id = "g-msg", content = "群聊真实经历", createdAt = 5L, scopeId = group.id),
            memories = s.memories + HerMemory(id = "g-mem", content = "群聊真实记忆", scopeId = group.id,
                sourceMessageId = "g-msg", sourceMessageIds = listOf("g-msg"),
                layer = HER_MEMORY_LAYER_L1, lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE)
        )
        s = createBelief(s, sc, "bel-target", "私聊目标", memRef("mem-a"))
        s = createBelief(s, sc, "bel-source", "私聊反证", memRef("mem-b"))
        s = contradict(s, sc, "link-private", "bel-source", "bel-target", memRef("mem-b"))
        s = createBelief(s, group.id, "g-target", "群聊目标", memRef("g-mem"))
        s = createBelief(s, group.id, "g-source", "群聊反证", memRef("g-mem"))
        s = contradict(s, group.id, "link-group", "g-source", "g-target", memRef("g-mem"))
        s = PrologueHerCognition.normalize(s)
        val groupBefore = world(s, group.id)
        assertEquals(HerBeliefStatus.CONFLICTED, groupBefore.beliefs.first { it.id == "g-target" }.status)

        val erased = eraseMemories(s, sc, "mem-b", at = now + 60_000L)
        assertEquals(groupBefore, world(erased, group.id))
        val groupProvenance = erased.cognition.scopes.getValue(group.id).provenance
        assertTrue(groupProvenance.evidence.any { it.targetId == "link-group" && it.anchors.any { a -> a.id == "g-mem" } })
        assertEquals(HerBeliefStatus.CONFLICTED, world(erased, group.id).beliefs.first { it.id == "g-target" }.status)
        assertEquals(HerBeliefStatus.CANDIDATE, world(erased, sc).beliefs.first { it.id == "bel-target" }.status)
    }

    // ---------- P2 reflection/evidence risk tests ----------

    @Test
    fun `same-origin duplicate memories are one independent evidence and long reflection stays candidate`() {
        var s = seeded("a", "b"); val sc = privateScope(s).id
        // Both memories share the same source message/channel origin.
        s = s.copy(memories = s.memories.map { m ->
            if (m.id == "mem-b") m.copy(sourceMessageId = "msg-a", sourceMessageIds = listOf("msg-a")) else m
        })
        val longText = "这是一段远超过一百六十字的反思文本：" + "我注意到自己在安静时更容易理解问题，".repeat(20)
        val result = PrologueHerInnerWorld.reflect(
            s, sc, longText, listOf("mem-a", "mem-b"), emptyList(), now
        )
        assertTrue(result.second.applied)
        s = result.first
        val w = world(s, sc)
        val belief = w.beliefs.single()
        assertEquals(HerBeliefStatus.CANDIDATE, belief.status)
        assertTrue(belief.confidence <= 0.25f)
        assertTrue(belief.proposition.length <= 160)
        val interest = w.interests.single()
        assertEquals(HerInterestStatus.CANDIDATE, interest.status)
        assertTrue(interest.strength <= 0.25f)
        assertTrue(interest.description.contains("候选"))
        assertEquals(1, interest.sourceIds.size)
        // Same-origin second memory cannot reinforce/inflate the candidate belief.
        val reinforced = apply(s, sc, proposal(
            sc, HER_INNER_TYPE_BELIEF, belief.id, HerInnerWorldProposalOperation.REINFORCE,
            evidence = arrayOf(memRef("mem-b"))
        ))
        val after = world(reinforced, sc).beliefs.single { it.id == belief.id }
        assertEquals(HerBeliefStatus.CANDIDATE, after.status)
        assertTrue(after.confidence <= 0.25f)
        assertEquals(0, after.reinforcementCount)
        assertEquals(1, after.evidenceIds.size)
    }

    @Test
    fun `expired or revoked event evidence is rejected and existing inner-world evidence is invalidated`() {
        var s = seeded("a"); val sc = privateScope(s).id
        val event = HerEvent(id = "evt-active", summary = "真实事件", scopeId = sc,
            sourceMessageId = "msg-a", sourceMessageIds = listOf("msg-a"),
            lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE, createdAt = 10L)
        s = s.copy(events = listOf(event))
        s = apply(s, sc, proposal(
            sc, HER_INNER_TYPE_BELIEF, "bel-event", HerInnerWorldProposalOperation.CREATE,
            mapOf(HER_INNER_CHANGE_PROPOSITION to "由真实事件形成的判断", "subject" to "事件"),
            eventRef("evt-active")
        ))
        assertEquals(HerBeliefStatus.CANDIDATE, world(s, sc).beliefs.single().status)
        // A new proposal backed only by an expired event is rejected.
        val expired = s.copy(events = s.events.map { it.copy(lifecycle = HER_MEMORY_LIFECYCLE_EXPIRED) })
        val rejected = PrologueHerInnerWorld.submitProposal(expired, sc, proposal(
            sc, HER_INNER_TYPE_BELIEF, "bel-rejected", HerInnerWorldProposalOperation.CREATE,
            mapOf(HER_INNER_CHANGE_PROPOSITION to "不应写入", "subject" to "事件"),
            eventRef("evt-active")
        ), now)
        assertNotNull(rejected.error)
        assertNull(world(rejected.state, sc).beliefs.firstOrNull { it.id == "bel-rejected" })
        // Existing event evidence is invalidated on normalize/ERASURE reconciliation.
        val normalized = PrologueHerCognition.normalize(expired)
        assertNull(world(normalized, sc).beliefs.firstOrNull { it.id == "bel-event" })
        assertTrue(normalized.cognition.scopes.getValue(sc).provenance.evidence.none { e ->
            e.anchors.any { it.kind == HER_PROV_EVENT && it.id == "evt-active" }
        })
        // Reflect with only an expired event produces no state change.
        val reflectBefore = expired
        val reflected = PrologueHerInnerWorld.reflect(reflectBefore, sc, "过期来源的反思", emptyList(), listOf("evt-active"), now + 1)
        assertFalse(reflected.second.applied)
        assertEquals(reflectBefore, reflected.first)
    }
}
