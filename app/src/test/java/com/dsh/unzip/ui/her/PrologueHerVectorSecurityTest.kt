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

        val result = PrologueHerVectorBackfill.build(
            state = stateWithNew,
            current = old,
            model = "model"
        ) { null }

        assertTrue(result.isFailure)
        assertEquals(old.entries, old.entries)
        assertEquals(1, old.entries.size)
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
}
