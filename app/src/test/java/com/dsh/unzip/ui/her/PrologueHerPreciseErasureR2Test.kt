package com.dsh.unzip.ui.her

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PrologueHerPreciseErasureR2Test {
    private fun base(): HerState = PrologueHerIdentityBootstrap.ensureLocalIdentity(HerState())

    private fun privateScope(state: HerState): HerScope =
        state.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }

    private fun withOtherScope(state: HerState, id: String): Pair<HerState, HerScope> {
        val scope = HerScope(
            id = id, type = HER_SCOPE_TYPE_PRIVATE,
            characterInstanceId = state.characterInstanceId,
            ownerUserId = state.identity.ownerUserId
        )
        return state.copy(identity = state.identity.copy(scopes = state.identity.scopes + scope)) to scope
    }

    private fun scopeOf(state: HerState, scopeId: String): HerCognitionScopeState =
        state.cognition.scopes.getValue(scopeId)

    @Test
    fun `backup without target memory cleans complete tombstone scope and preserves other scope`() {
        val (base, other) = withOtherScope(base(), "other-r2-backup-scope")
        val target = privateScope(base)
        val tombstone = HerMemoryErasureTombstone(
            id = "erase-r2-backup", scopeId = target.id, memoryId = "target-memory",
            sourceMessageIds = listOf("m-secret", "m-second"),
            removedMemoryIds = listOf("target-memory", "mem-derived"),
            removedEventIds = listOf("e1"),
            removedProposalIds = listOf("p1"),
            removedDiaryIds = listOf("d1"),
            removedReflectionIds = listOf("r1"),
            removedSelfVersionIds = listOf("s1"),
            reason = "backup_erasure", createdAt = 9L
        )
        val state = base.copy(
            messages = listOf(
                HerChatMessage(id = "m-secret", content = "SECRET-R2 source", scopeId = target.id,
                    channelId = "c", conversationId = "conv", createdAt = 1L),
                HerChatMessage(id = "m-second", content = "SECOND-R2 source", scopeId = target.id, createdAt = 2L),
                HerChatMessage(id = "m-lookalike", content = "SECRET-R2 source", scopeId = target.id, createdAt = 3L),
                HerChatMessage(id = "m-other", content = "SECRET-R2 source", scopeId = other.id, createdAt = 4L)
            ),
            // Deliberately no row with id "target-memory" in the backup.
            memories = listOf(
                HerMemory(id = "sibling-memory", content = "keep sibling", scopeId = target.id,
                    lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE),
                HerMemory(id = "other-memory", content = "keep other", scopeId = other.id,
                    lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE)
            ),
            memoryRevisions = listOf(
                HerMemoryRevision(id = "rev-target", memoryId = "target-memory", scopeId = target.id,
                    content = "SECRET-R2 revision"),
                HerMemoryRevision(id = "rev-derived", memoryId = "mem-derived", scopeId = target.id,
                    content = "derived revision"),
                HerMemoryRevision(id = "rev-source", memoryId = "sibling-memory", scopeId = target.id,
                    content = "SECRET-R2 source revision", sourceMessageIds = listOf("m-secret")),
                HerMemoryRevision(id = "rev-lookalike", memoryId = "sibling-memory", scopeId = target.id,
                    content = "SECRET-R2 source"),
                HerMemoryRevision(id = "rev-other", memoryId = "other-memory", scopeId = other.id,
                    content = "SECRET-R2 source")
            ),
            memoryProposals = listOf(
                HerMemoryProposal(id = "p1", scopeId = target.id, content = "SECRET-R2 proposal"),
                HerMemoryProposal(id = "p-keep", scopeId = target.id, content = "keep proposal"),
                HerMemoryProposal(id = "p-other", scopeId = other.id, content = "keep other proposal")
            ),
            memoryEvidences = listOf(
                HerMemoryEvidence(id = "ev1", sourceId = "m-secret", scopeId = target.id,
                    memoryIds = listOf("target-memory")),
                HerMemoryEvidence(id = "ev-source", sourceId = "m-second", scopeId = target.id),
                HerMemoryEvidence(id = "ev-keep", sourceId = "m-keep", scopeId = target.id,
                    memoryIds = listOf("sibling-memory")),
                // Same source ID text/content in another Scope must stay untouched.
                HerMemoryEvidence(id = "ev-other", sourceId = "m-secret", scopeId = other.id,
                    memoryIds = listOf("other-memory"))
            ),
            events = listOf(
                HerEvent(id = "e1", scopeId = target.id, summary = "SECRET-R2 event"),
                HerEvent(id = "e-keep", scopeId = target.id, summary = "keep event"),
                HerEvent(id = "e-other", scopeId = other.id, summary = "keep other event")
            ),
            eventRevisions = listOf(
                HerEventRevision(id = "er1", eventId = "e1", scopeId = target.id, summary = "SECRET-R2 er"),
                HerEventRevision(id = "er-source", eventId = "e-keep", scopeId = target.id,
                    summary = "SECRET-R2 source er", sourceMessageIds = listOf("m-second")),
                HerEventRevision(id = "er-other", eventId = "e-other", scopeId = other.id, summary = "keep other er")
            ),
            diaries = listOf(
                HerDiary(id = "d1", scopeId = target.id, content = "SECRET-R2 diary"),
                HerDiary(id = "d-source", scopeId = target.id, content = "SECRET-R2 source diary",
                    sourceMessageIds = listOf("m-secret")),
                HerDiary(id = "d-other", scopeId = other.id, content = "SECRET-R2 diary")
            ),
            reflections = listOf(
                HerReflection(id = "r1", scopeId = target.id, content = "SECRET-R2 reflection",
                    sourceMemoryIds = listOf("target-memory")),
                HerReflection(id = "r-other", scopeId = other.id, content = "keep other reflection",
                    sourceMemoryIds = listOf("other-memory"))
            ),
            selfVersions = listOf(
                HerSelfVersion(id = "s1", scopeId = target.id, content = "SECRET-R2 self",
                    sourceMemoryIds = listOf("target-memory")),
                HerSelfVersion(id = "s-other", scopeId = other.id, content = "keep other self",
                    sourceMemoryIds = listOf("other-memory"))
            ),
            cognition = HerCognitionState(
                scopes = mapOf(
                    target.id to HerCognitionScopeState(
                        scopeId = target.id,
                        psyche = HerPsycheState(cares = listOf(HerCareItem("备份目标猫", 0.7f, 0.5f, 1, 5L)))
                    ),
                    other.id to HerCognitionScopeState(
                        scopeId = other.id,
                        psyche = HerPsycheState(cares = listOf(HerCareItem("其他范围猫", 0.7f, 0.5f, 1, 5L)))
                    )
                )
            )
        )
        assertTrue(state.memories.none { it.id == "target-memory" })

        val cleaned = PrologueHerMemoryErasure.cleanBackupState(state, tombstone, 20L)
        // Target Scope source messages are cleared, lookalike content is not touched.
        assertEquals("[已删除]", cleaned.messages.first { it.id == "m-secret" }.content)
        assertEquals("[已删除]", cleaned.messages.first { it.id == "m-second" }.content)
        assertEquals(HER_PROVENANCE_QUARANTINED, cleaned.messages.first { it.id == "m-secret" }.provenanceStatus)
        assertEquals("SECRET-R2 source", cleaned.messages.first { it.id == "m-lookalike" }.content)
        assertEquals("SECRET-R2 source", cleaned.messages.first { it.id == "m-other" }.content)

        assertTrue(cleaned.memories.none { it.id in setOf("target-memory", "mem-derived") })
        assertTrue(cleaned.memories.any { it.id == "sibling-memory" })
        assertTrue(cleaned.memories.any { it.id == "other-memory" })

        assertTrue(cleaned.memoryRevisions.none { it.id in setOf("rev-target", "rev-derived", "rev-source") })
        assertTrue(cleaned.memoryRevisions.any { it.id == "rev-lookalike" })
        assertTrue(cleaned.memoryRevisions.any { it.id == "rev-other" })
        assertTrue(cleaned.memoryProposals.none { it.id == "p1" })
        assertTrue(cleaned.memoryProposals.any { it.id == "p-keep" })
        assertTrue(cleaned.memoryProposals.any { it.id == "p-other" })
        assertTrue(cleaned.memoryEvidences.none { it.id in setOf("ev1", "ev-source") })
        assertTrue(cleaned.memoryEvidences.any { it.id == "ev-keep" })
        assertTrue(cleaned.memoryEvidences.any { it.id == "ev-other" })
        assertTrue(cleaned.events.none { it.id == "e1" })
        assertTrue(cleaned.events.any { it.id == "e-keep" })
        assertTrue(cleaned.events.any { it.id == "e-other" })
        assertTrue(cleaned.eventRevisions.none { it.id in setOf("er1", "er-source") })
        assertTrue(cleaned.eventRevisions.any { it.id == "er-other" })
        assertTrue(cleaned.diaries.none { it.id in setOf("d1", "d-source") })
        assertTrue(cleaned.diaries.any { it.id == "d-other" })
        assertTrue(cleaned.reflections.none { it.id == "r1" })
        assertTrue(cleaned.reflections.any { it.id == "r-other" })
        assertTrue(cleaned.selfVersions.none { it.id == "s1" })
        assertTrue(cleaned.selfVersions.any { it.id == "s-other" })
        assertEquals(1, cleaned.memoryErasureTombstones.count { it.id == tombstone.id })

        // Target Scope old cognition is conservatively downgraded; other Scope cognition survives.
        assertTrue(scopeOf(cleaned, target.id).psyche.cares.isEmpty())
        assertEquals(scopeOf(state, other.id).psyche.cares, scopeOf(cleaned, other.id).psyche.cares)

        // Other Scope's complete effective data remains byte-for-byte equal by value.
        assertEquals(state.messages.filter { it.scopeId == other.id }, cleaned.messages.filter { it.scopeId == other.id })
        assertEquals(state.memories.filter { it.scopeId == other.id }, cleaned.memories.filter { it.scopeId == other.id })
        assertEquals(state.memoryRevisions.filter { it.scopeId == other.id }, cleaned.memoryRevisions.filter { it.scopeId == other.id })
        assertEquals(state.memoryProposals.filter { it.scopeId == other.id }, cleaned.memoryProposals.filter { it.scopeId == other.id })
        assertEquals(state.memoryEvidences.filter { it.scopeId == other.id }, cleaned.memoryEvidences.filter { it.scopeId == other.id })
        assertEquals(state.events.filter { it.scopeId == other.id }, cleaned.events.filter { it.scopeId == other.id })
        assertEquals(state.eventRevisions.filter { it.scopeId == other.id }, cleaned.eventRevisions.filter { it.scopeId == other.id })
        assertEquals(state.diaries.filter { it.scopeId == other.id }, cleaned.diaries.filter { it.scopeId == other.id })
        assertEquals(state.reflections.filter { it.scopeId == other.id }, cleaned.reflections.filter { it.scopeId == other.id })
        assertEquals(state.selfVersions.filter { it.scopeId == other.id }, cleaned.selfVersions.filter { it.scopeId == other.id })

        // Repeated cleanup with the same original tombstone is idempotent.
        val again = PrologueHerMemoryErasure.cleanBackupState(cleaned, tombstone, 20L)
        assertEquals(cleaned.memories, again.memories)
        assertEquals(cleaned.messages, again.messages)
        assertEquals(cleaned.memoryRevisions, again.memoryRevisions)
        assertEquals(cleaned.memoryEvidences, again.memoryEvidences)
        assertEquals(cleaned.events, again.events)
        assertEquals(cleaned.memoryErasureTombstones.map { it.id }, again.memoryErasureTombstones.map { it.id })
        assertEquals(cleaned.cognition, again.cognition)
        assertTrue(cleaned.memoryErasureTombstones.any { it.id == tombstone.id })
    }

    @Test
    fun `capacity eviction marks target incomplete and later erasure is conservative downgrade`() {
        val (base, other) = withOtherScope(base(), "other-r2-capacity-scope")
        val target = privateScope(base)
        val careText = "容量猫"
        val careKey = PrologueHerProvenance.targetKey(HER_PROV_CARE, careText)
        val otherCare = "其他容量猫"
        val otherKey = PrologueHerProvenance.targetKey(HER_PROV_CARE, otherCare)
        val sourceCount = 1201
        val messages = (0 until sourceCount).map { i ->
            HerChatMessage(id = "m-$i", content = "source $i", scopeId = target.id, createdAt = i.toLong())
        } + HerChatMessage(id = "m-other", content = "other source", scopeId = other.id, createdAt = 1L)
        val oldMemory = HerMemory(
            id = "mem-old", content = "old source memory", scopeId = target.id,
            sourceMessageId = "m-0", sourceMessageIds = listOf("m-0"),
            lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE
        )
        var prov = HerCognitionProvenance()
        for (i in 0 until sourceCount) {
            prov = PrologueHerProvenance.recordEvidence(
                prov, HER_PROV_CARE, careText,
                HerCognitionSourceDraft("m-$i", listOf(HerCognitionSourceRef(HER_PROV_MESSAGE, "m-$i"))),
                mapOf("intensity" to 0.4f, "valence" to 1f), "", i.toLong()
            )
        }
        assertTrue(prov.evidence.size <= 1200)
        assertEquals(1200, prov.evidence.size)
        assertTrue(prov.incompleteTargets.contains(careKey))
        assertTrue(prov.pendingIncompleteTargets.contains(careKey))
        assertTrue(prov.evidence.none { it.sourceKey == "m-0" || it.anchors.any { a -> a.id == "m-0" } })

        val otherProv = PrologueHerProvenance.recordEvidence(
            HerCognitionProvenance(), HER_PROV_CARE, otherCare,
            HerCognitionSourceDraft("m-other", listOf(HerCognitionSourceRef(HER_PROV_MESSAGE, "m-other"))),
            mapOf("intensity" to 0.4f, "valence" to 1f), "", 1L
        )
        var state = base.copy(
            messages = messages,
            memories = listOf(oldMemory),
            cognition = HerCognitionState(
                scopes = mapOf(
                    target.id to HerCognitionScopeState(
                        scopeId = target.id,
                        innerWorld = PrologueHerInnerWorldEngine.empty(target.id),
                        psyche = HerPsycheState(
                            cares = listOf(HerCareItem(careText, 0.9f, 0.6f, sourceCount, 5000L))
                        ),
                        provenance = prov, updatedAt = 6000L
                    ),
                    other.id to HerCognitionScopeState(
                        scopeId = other.id,
                        innerWorld = PrologueHerInnerWorldEngine.empty(other.id),
                        psyche = HerPsycheState(
                            cares = listOf(HerCareItem(otherCare, 0.7f, 0.5f, 1, 5L))
                        ),
                        provenance = otherProv, updatedAt = 6000L
                    )
                )
            )
        )
        val otherBefore = scopeOf(state, other.id)
        state = PrologueHerCognition.normalize(state)
        val afterEvict = scopeOf(state, target.id)
        // Eviction was not silent: aggregate recomputed from exactly the retained 1200
        // sources, old source anchor removed, and target explicitly incomplete.
        assertEquals(1200, afterEvict.psyche.cares.single().count)
        assertEquals(1200, afterEvict.provenance.evidence.size)
        assertTrue(afterEvict.provenance.incompleteTargets.contains(careKey))
        assertTrue(afterEvict.provenance.pendingIncompleteTargets.isEmpty())
        assertTrue(afterEvict.provenance.erasureAudits.any {
            it.mode == "SOURCE_INCOMPLETE" && it.recomputed >= 1
        })
        assertTrue(afterEvict.provenance.evidence.none {
            it.targetType == HER_PROV_CARE && it.targetId == careText &&
                (it.sourceKey == "m-0" || it.anchors.any { a -> a.id == "m-0" })
        })
        assertFalse(afterEvict.provenance.incompleteTargets.contains(otherKey))
        assertEquals(otherBefore, scopeOf(state, other.id))

        // Deleting the evicted old source must clear the incomplete target conservatively,
        // never report PRECISE, and must not affect the other Scope.
        val erased = eraseMemoryFromState(state, target.id, "mem-old", "test", 10_000L)
        val afterErase = scopeOf(erased, target.id)
        assertTrue(afterErase.psyche.cares.isEmpty())
        assertTrue(afterErase.provenance.evidence.isEmpty())
        assertTrue(afterErase.provenance.incompleteTargets.isEmpty())
        assertTrue(afterErase.provenance.pendingIncompleteTargets.isEmpty())
        val audit = afterErase.provenance.erasureAudits.last()
        assertEquals("PRECISE_WITH_DOWNGRADE", audit.mode)
        assertTrue(audit.downgradedCleared >= 1)
        assertEquals(0, audit.preciseRemoved)
        val otherAfter = scopeOf(erased, other.id)
        assertEquals(otherBefore.provenance.evidence, otherAfter.provenance.evidence)
        assertEquals(otherBefore.provenance.incompleteTargets, otherAfter.provenance.incompleteTargets)
        assertEquals(otherBefore.psyche.cares, otherAfter.psyche.cares)
        // Repeated deletion is idempotent.
        assertEquals(erased, eraseMemoryFromState(erased, target.id, "mem-old", "test", 11_000L))
        assertNotNull(erased.memoryErasureTombstones.lastOrNull { it.memoryId == "mem-old" })
    }
}
