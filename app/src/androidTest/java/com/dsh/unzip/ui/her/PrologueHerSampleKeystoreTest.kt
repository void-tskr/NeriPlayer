package com.dsh.unzip.ui.her

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PrologueHerSampleKeystoreTest {
    @Test
    fun deviceKeystoreSignsAndVerifiesEvidencePayload() {
        val signer = PrologueHerSampleEvidenceKeystoreSigner
        val payload = "prologue-stage3c-keystore-smoke".toByteArray(Charsets.UTF_8)
        val signature = signer.sign(payload) ?: error("Android Keystore HMAC unavailable")

        assertTrue(signer.verify(payload, signature))
        assertFalse(signer.verify("tampered".toByteArray(Charsets.UTF_8), signature))
        val tamperedSignature = signature.copyOf()
        tamperedSignature[0] = (tamperedSignature[0].toInt() xor 1).toByte()
        assertFalse(signer.verify(payload, tamperedSignature))
    }

    @Test
    fun deviceKeystoreEvidenceSignatureCoversClassificationDigest() {
        val signer = PrologueHerSampleEvidenceKeystoreSigner
        val sample = HerDialogueSample(
            id = "device-keystore",
            userText = "u",
            herText = "h",
            characterInstanceId = "character",
            sampleClass = HER_SAMPLE_CLASS_PRIVATE,
            privacyStatus = HER_PRIVACY_CONTAINS_PRIVATE_FACTS,
            scopeId = "scope"
        )
        val evidence = HerSampleProvenanceEvidence(
            sampleId = sample.id,
            characterInstanceId = "character",
            scopeId = "scope",
            sourceType = HER_EVIDENCE_SOURCE_OWNER_MANUAL_CREATION,
            sourceRef = "device-test",
            contentSha256 = sampleContentSha256(sample),
            createdAt = 1L,
            createdBy = "local_owner"
        ).copySigned(signer)

        assertTrue(evidence.verifySignature(signer))
        assertFalse(evidence.copy(contentSha256 = "tampered").verifySignature(signer))
    }
}
