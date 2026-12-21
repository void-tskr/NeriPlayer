package com.dsh.unzip.ui.her

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PrologueHerVectorSecurityTest {
    private val signer = object : HerSampleEvidenceSigner {
        override fun sign(payload: ByteArray): ByteArray =
            java.security.MessageDigest.getInstance("SHA-256").digest(payload)
        override fun verify(payload: ByteArray, signature: ByteArray): Boolean =
            sign(payload).contentEquals(signature)
    }

    @Before
    fun setUp() {
        PrologueHerSampleEvidenceRuntime.signer = signer
    }

    @Test
    fun `embedding failure leaves previous vector cache unchanged`() = runTest {
        val state = PrologueHerIdentityBootstrap.ensureLocalIdentity(
            HerState(memories = listOf(HerMemory(id = "m1", content = "one")))
        )
        val old = HerVectorCache(
            embeddingModel = "model",
            dimension = 2,
            entries = listOf(
                HerVectorEntry(
                    id = "old",
                    targetType = "memory",
                    contentHash = "old-hash",
                    vector = listOf(1f, 0f)
                )
            )
        )
        val stateWithNew = state.copy(
            memories = state.memories + HerMemory(id = "m2", content = "two")
        )
        val before = old.entries.toList()

        val result = PrologueHerVectorBackfill.build(
            state = stateWithNew,
            current = old,
            model = "model"
        ) { null }

        assertTrue(result.isFailure)
        assertEquals(before, old.entries)
        assertEquals(1, old.entries.size)
    }

    @Test
    fun `all missing vectors are processed in multiple batches`() = runTest {
        val memories = (1..65).map { HerMemory(id = "m$it", content = "content $it") }
        val state = PrologueHerIdentityBootstrap.ensureLocalIdentity(HerState(memories = memories))
        val batches = ArrayList<Int>()
        val result = PrologueHerVectorBackfill.build(
            state = state,
            current = HerVectorCache(embeddingModel = "model"),
            model = "model"
        ) { texts ->
            batches += texts.size
            List(texts.size) { listOf(1f, 0f) }
        }.getOrThrow()

        assertEquals(listOf(32, 32, 1), batches)
        assertEquals(65, result.entries.count { it.targetType == "memory" })
    }

    @Test
    fun `second batch failure aborts whole rebuild and keeps old cache`() = runTest {
        val memories = (1..65).map { HerMemory(id = "m$it", content = "content $it") }
        val state = PrologueHerIdentityBootstrap.ensureLocalIdentity(HerState(memories = memories))
        val old = HerVectorCache(
            embeddingModel = "model",
            entries = listOf(
                HerVectorEntry(
                    id = "old",
                    targetType = "memory",
                    contentHash = "old",
                    vector = listOf(1f, 0f)
                )
            )
        )
        val before = old.entries.toList()
        var calls = 0
        val result = PrologueHerVectorBackfill.build(
            state = state,
            current = old,
            model = "model"
        ) { texts ->
            calls++
            if (calls == 2) null else List(texts.size) { listOf(1f, 0f) }
        }

        assertTrue(result.isFailure)
        assertEquals(before, old.entries)
        assertEquals(1, old.entries.size)
    }

    @Test
    fun `rebuild keeps old memory and disk cache until commit`() = runTest {
        val state = memoriesState()
        val old = HerVectorCache(
            embeddingModel = "model",
            entries = listOf(
                HerVectorEntry(
                    id = "old",
                    targetType = "memory",
                    contentHash = "old",
                    vector = listOf(1f, 0f)
                )
            )
        )
        var memory = old
        var disk = old
        var batches = 0
        val result = PrologueHerVectorSwitcher.rebuild(
            state = state,
            model = "model",
            embedBatch = { texts ->
                batches++
                assertTrue(memory === old)
                assertTrue(disk === old)
                List(texts.size) { listOf(1f, 0f) }
            },
            persist = { candidate ->
                assertEquals(old, memory)
                disk = candidate
                true
            },
            commit = { memory = it }
        )

        assertTrue(result.isSuccess)
        assertEquals(3, batches)
        assertTrue(memory !== old)
        assertEquals(65, memory.entries.size)
        assertEquals(memory, disk)
    }

    @Test
    fun `rebuild second batch failure keeps memory and disk cache`() = runTest {
        val state = memoriesState()
        val old = HerVectorCache(
            embeddingModel = "model",
            entries = listOf(
                HerVectorEntry(
                    id = "old",
                    targetType = "memory",
                    contentHash = "old",
                    vector = listOf(1f, 0f)
                )
            )
        )
        var memory = old
        var disk = old
        var calls = 0
        var persistCalls = 0
        val result = PrologueHerVectorSwitcher.rebuild(
            state = state,
            model = "model",
            embedBatch = { texts ->
                assertTrue(memory === old)
                assertTrue(disk === old)
                calls++
                if (calls == 2) null else List(texts.size) { listOf(1f, 0f) }
            },
            persist = {
                persistCalls++
                disk = it
                true
            },
            commit = { memory = it }
        )

        assertTrue(result.isFailure)
        assertEquals(0, persistCalls)
        assertTrue(memory === old)
        assertTrue(disk === old)
    }

    @Test
    fun `rebuild persistence failure keeps memory and disk cache`() = runTest {
        val state = memoriesState()
        val old = HerVectorCache(
            embeddingModel = "model",
            entries = listOf(
                HerVectorEntry(
                    id = "old",
                    targetType = "memory",
                    contentHash = "old",
                    vector = listOf(1f, 0f)
                )
            )
        )
        var memory = old
        var disk = old
        var batches = 0
        var commitCalls = 0
        val result = PrologueHerVectorSwitcher.rebuild(
            state = state,
            model = "model",
            embedBatch = { texts ->
                batches++
                assertTrue(memory === old)
                assertTrue(disk === old)
                List(texts.size) { listOf(1f, 0f) }
            },
            persist = { false },
            commit = {
                commitCalls++
                memory = it
            }
        )

        assertTrue(result.isFailure)
        assertEquals(3, batches)
        assertEquals(0, commitCalls)
        assertTrue(memory === old)
        assertTrue(disk === old)
    }

    @Test
    fun `sample policy changes invalidate cache and purge old sample entries`() = runTest {
        val base = PrologueHerIdentityBootstrap.ensureLocalIdentity(HerState())
        val private = base.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        val sample = HerDialogueSample(
            id = "s-vector",
            userText = "vector user",
            herText = "vector reply",
            characterInstanceId = base.characterInstanceId,
            sampleClass = HER_SAMPLE_CLASS_PRIVATE,
            privacyStatus = HER_PRIVACY_NO_PRIVATE_FACTS,
            scopeId = private.id,
            reviewStatus = HER_SAMPLE_REVIEW_APPROVED,
            reviewedAt = 1L,
            reviewedBy = "owner",
            reviewBasis = "source reviewed"
        )
        val evidence = HerSampleProvenanceEvidence(
            sampleId = sample.id,
            characterInstanceId = base.characterInstanceId,
            scopeId = private.id,
            sourceType = HER_EVIDENCE_SOURCE_OWNER_MANUAL_CREATION,
            sourceRef = "create",
            contentSha256 = sampleContentSha256(sample),
            createdAt = 1L,
            createdBy = "owner"
        ).copySigned(signer)
        val state = base.copy(
            dialogueSamples = listOf(sample.copy(provenanceEvidenceId = evidence.evidenceId)),
            sampleEvidence = listOf(evidence)
        )
        val validSample = state.dialogueSamples.single()
        val policy = PrologueHerSamplePolicy()
        assertTrue(policy.isEligibleForVectorBuild(state, validSample))
        val oldHash = PrologueHerVector.sampleHash(validSample)
        val old = HerVectorCache(
            embeddingModel = "model",
            dimension = 2,
            entries = listOf(
                HerVectorEntry(
                    id = validSample.id,
                    targetType = "sample",
                    contentHash = oldHash,
                    policyHash = oldHash,
                    vector = listOf(1f, 0f),
                    scopeId = private.id,
                    characterInstanceId = base.characterInstanceId
                )
            )
        )
        assertNotNull(PrologueHerVector.vectorFor(old, "sample", validSample.id, oldHash, oldHash))

        val rejected = state.copy(
            dialogueSamples = listOf(validSample.copy(reviewStatus = HER_SAMPLE_REVIEW_REJECTED))
        )
        val rejectedSample = rejected.dialogueSamples.single()
        assertFalse(policy.isEligibleForVectorBuild(rejected, rejectedSample))
        assertNull(
            PrologueHerVector.vectorFor(
                old, "sample", rejectedSample.id,
                PrologueHerVector.sampleHash(rejectedSample),
                PrologueHerVector.sampleHash(rejectedSample)
            )
        )
        val rebuilt = PrologueHerVectorBackfill.build(
            state = rejected,
            current = old,
            model = "model"
        ) { emptyList() }.getOrThrow()
        assertTrue(rebuilt.entries.none { it.targetType == "sample" })
    }


    private fun memoriesState(): HerState {
        val base = PrologueHerIdentityBootstrap.ensureLocalIdentity(HerState())
        val scope = base.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        return base.copy(memories = (1..65).map {
            HerMemory(id = "m$it", content = "content $it", scopeId = scope.id)
        })
    }
}
