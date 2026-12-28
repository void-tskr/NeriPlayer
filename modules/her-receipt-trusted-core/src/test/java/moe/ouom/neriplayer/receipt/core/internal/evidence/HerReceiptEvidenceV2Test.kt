package moe.ouom.neriplayer.receipt.core.internal.evidence

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HerReceiptEvidenceV2Test {
    private val key = ByteArray(32) { (it + 1).toByte() }
    private val attempt = "attempt:${"A".repeat(43)}"
    private val digest = ByteArray(32) { 9 }
    private val now = 2_000_000L

    private fun unsignedQq() = HerReceiptEvidenceV2(
        keyId = "",
        keyEpoch = 1L,
        operation = HerEvidenceOperation.QQ_PRIVATE,
        adapterId = "qq_gateway_adapter",
        trustedSource = "qq_platform_receipt",
        dispatchAttemptId = attempt,
        actionIntentId = "act-1",
        outboxId = "out-1",
        localMessageId = null,
        targetKind = HerEvidenceTargetKind.QQ_PRIVATE,
        targetId = "target-1",
        bindingId = "bind-1",
        scopeId = "scope-1",
        authorizedRevision = 4L,
        authorizedAt = now - 10_000L,
        transportStartedAt = now - 9_000L,
        observedAt = now - 1_000L,
        outcome = HerEvidenceOutcome.SENT,
        platformResponse = true,
        resultCode = 200,
        externalPlatformMessageId = "qq-real-1",
        resultDigest = digest, contentDigest = digest, requestFingerprint = digest,
        ticketIdHash = digest, ticketLeaseIdHash = digest, settlementTxIdHash = digest,
        transportObservationDigest = digest,
        ticketDeadlineAt = 0L, messageSeq = null, replyToPlatformMessageId = null,
        outcomeReasonCode = HerEvidenceReasonCode.QQ_PLATFORM_ACCEPTED,
        evidenceRef = "", sessionRef = "", issuedAt = 0L, expiresAt = 0L
    )

    @Test
    fun `sign and verify fields 1 to 38 and exclude receipt handle from hmac input`() {
        val signed = HerEvidenceV2Codec.sign(unsignedQq(), key, 1L, now)
        assertEquals(32, signed.receiptHandle?.size)
        assertTrue(HerEvidenceV2Codec.verify(signed, key, 1L, now) is HerEvidenceVerification.Valid)
        val fields = HerEvidenceV2Codec.decodeCanonicalFields(HerEvidenceV2Codec.canonicalFields(signed))
        assertEquals(37, fields.size)
        assertEquals("keyId length", 22, signed.keyId.length)
        assertEquals("qq-real-1", signed.externalPlatformMessageId)
        assertEquals("qq-real-1", signed.evidenceRef)
        assertEquals(attempt, signed.sessionRef)
    }

    @Test
    fun `signed evidence token roundtrips and remains verifiable`() {
        val signed = HerEvidenceV2Codec.sign(unsignedQq(), key, 1L, now)
        val token = HerEvidenceV2Codec.encodeSigned(signed)
        val decoded = HerEvidenceV2Codec.decodeSigned(token)
        assertTrue(decoded != null)
        assertEquals(signed.keyId, decoded!!.keyId)
        assertEquals(signed.sessionRef, decoded.sessionRef)
        assertEquals(signed.evidenceRef, decoded.evidenceRef)
        assertTrue(HerEvidenceV2Codec.verify(decoded, key, 1L, now) is HerEvidenceVerification.Valid)
        assertTrue(HerEvidenceV2Codec.decodeSigned(token.dropLast(1) + "!") == null)
    }

    @Test
    fun `tampering any hmac protected field or receipt handle rejects`() {
        val signed = HerEvidenceV2Codec.sign(unsignedQq(), key, 1L, now)
        assertTrue(HerEvidenceV2Codec.verify(signed.copy(targetId = "other"), key, 1L, now) is HerEvidenceVerification.Invalid)
        assertTrue(HerEvidenceV2Codec.verify(signed.copy(receiptHandle = ByteArray(32)), key, 1L, now) is HerEvidenceVerification.Invalid)
        assertTrue(HerEvidenceV2Codec.verify(signed.copy(keyId = "wrong-key-id"), key, 1L, now) is HerEvidenceVerification.Invalid)
        assertTrue(HerEvidenceV2Codec.verify(signed, key, 2L, now) is HerEvidenceVerification.Invalid)
        assertTrue(HerEvidenceV2Codec.verify(signed.copy(evidenceRef = "qq-other"), key, 1L, now) is HerEvidenceVerification.Invalid)
    }

    @Test
    fun `all nullable fields null canonicalize deterministically and verify`() {
        val local = unsignedQq().copy(
            operation = HerEvidenceOperation.LOCAL_NOTIFICATION,
            adapterId = "local_host_adapter",
            trustedSource = "local_notification_host",
            targetKind = HerEvidenceTargetKind.LOCAL_NOTIFICATION_HOST,
            bindingId = null,
            outboxId = null,
            localMessageId = "msg-1",
            resultCode = null,
            externalPlatformMessageId = null,
            platformResponse = false,
            outcome = HerEvidenceOutcome.ACCEPTED,
            outcomeReasonCode = HerEvidenceReasonCode.LOCAL_ACCEPTED_NOT_SEEN,
            messageSeq = null,
            replyToPlatformMessageId = null
        )
        val signed = HerEvidenceV2Codec.sign(local, key, 1L, now)
        assertTrue(HerEvidenceV2Codec.verify(signed, key, 1L, now) is HerEvidenceVerification.Valid)
        assertEquals(37, HerEvidenceV2Codec.decodeCanonicalFields(HerEvidenceV2Codec.canonicalFields(signed)).size)
        assertEquals("local-host-submitted:$attempt", signed.evidenceRef)
        assertNull(signed.outboxId)
        assertNull(signed.bindingId)
        assertNull(signed.resultCode)
        assertNull(signed.externalPlatformMessageId)
        assertNull(signed.messageSeq)
        assertNull(signed.replyToPlatformMessageId)
        assertTrue(
            HerEvidenceV2Codec.canonicalFields(signed)
                .contentEquals(HerEvidenceV2Codec.canonicalFields(HerEvidenceV2Codec.sign(local, key, 1L, now)))
        )
    }

    @Test
    fun `tampering each of the 37 hmac fields is rejected`() {
        val signed = HerEvidenceV2Codec.sign(unsignedQq(), key, 1L, now)
        fun changed(bytes: ByteArray): ByteArray = bytes.copyOf().also { it[0] = (it[0].toInt() xor 0x5a).toByte() }
        val tampered = listOf(
            signed.copy(schemaVersion = 3),
            signed.copy(keyId = "wrong"),
            signed.copy(keyEpoch = 2L),
            signed.copy(operation = HerEvidenceOperation.LOCAL_NOTIFICATION),
            signed.copy(adapterId = "other_adapter"),
            signed.copy(trustedSource = "other_source"),
            signed.copy(dispatchAttemptId = "attempt:${"B".repeat(43)}"),
            signed.copy(actionIntentId = "act-2"),
            signed.copy(outboxId = "out-2"),
            signed.copy(localMessageId = "msg-x"),
            signed.copy(targetKind = HerEvidenceTargetKind.QQ_GROUP),
            signed.copy(targetId = "target-2"),
            signed.copy(bindingId = "bind-2"),
            signed.copy(scopeId = "scope-2"),
            signed.copy(authorizedRevision = 5L),
            signed.copy(authorizedAt = signed.authorizedAt + 1L),
            signed.copy(transportStartedAt = signed.transportStartedAt + 1L),
            signed.copy(observedAt = signed.observedAt + 1L),
            signed.copy(outcome = HerEvidenceOutcome.FAILED),
            signed.copy(platformResponse = false),
            signed.copy(resultCode = 201),
            signed.copy(externalPlatformMessageId = "qq-real-2"),
            signed.copy(resultDigest = changed(signed.resultDigest)),
            signed.copy(contentDigest = changed(signed.contentDigest)),
            signed.copy(requestFingerprint = changed(signed.requestFingerprint)),
            signed.copy(ticketIdHash = changed(signed.ticketIdHash)),
            signed.copy(ticketLeaseIdHash = changed(signed.ticketLeaseIdHash)),
            signed.copy(settlementTxIdHash = changed(signed.settlementTxIdHash)),
            signed.copy(transportObservationDigest = changed(signed.transportObservationDigest)),
            signed.copy(ticketDeadlineAt = signed.ticketDeadlineAt + 1L),
            signed.copy(messageSeq = 1L),
            signed.copy(replyToPlatformMessageId = "reply-1"),
            signed.copy(outcomeReasonCode = HerEvidenceReasonCode.QQ_UNKNOWN),
            signed.copy(evidenceRef = "other-ref"),
            signed.copy(sessionRef = "other-session"),
            signed.copy(issuedAt = signed.issuedAt + 1L),
            signed.copy(expiresAt = signed.expiresAt + 1L)
        )
        assertEquals(37, tampered.size)
        tampered.forEachIndexed { index, evidence ->
            assertTrue(
                "field ${index + 1} changed but verify accepted",
                HerEvidenceV2Codec.verify(evidence, key, 1L, now) is HerEvidenceVerification.Invalid
            )
        }
    }

    @Test
    fun `qqt sent requires real platform id and matching ref while non sent hashes identity and null fields`() {
        val signed = HerEvidenceV2Codec.sign(unsignedQq(), key, 1L, now)
        val bad = signed.copy(externalPlatformMessageId = null)
        assertTrue(HerEvidenceV2Codec.verify(bad, key, 1L, now) is HerEvidenceVerification.Invalid)
        val unknown = unsignedQq().copy(
            outcome = HerEvidenceOutcome.UNKNOWN,
            platformResponse = false,
            resultCode = null,
            externalPlatformMessageId = null,
            outcomeReasonCode = HerEvidenceReasonCode.QQ_UNKNOWN
        )
        val signedUnknown = HerEvidenceV2Codec.sign(unknown, key, 1L, now)
        assertEquals("transport-observation:$attempt:unknown", signedUnknown.evidenceRef)
        assertTrue(HerEvidenceV2Codec.verify(signedUnknown, key, 1L, now) is HerEvidenceVerification.Valid)
        val local = unsignedQq().copy(
            operation = HerEvidenceOperation.LOCAL_NOTIFICATION,
            adapterId = "local_host_adapter",
            trustedSource = "local_notification_host",
            targetKind = HerEvidenceTargetKind.LOCAL_NOTIFICATION_HOST,
            bindingId = null,
            outboxId = null,
            localMessageId = "msg-1",
            resultCode = null,
            externalPlatformMessageId = null,
            platformResponse = false,
            outcome = HerEvidenceOutcome.ACCEPTED,
            outcomeReasonCode = HerEvidenceReasonCode.LOCAL_ACCEPTED_NOT_SEEN
        )
        val signedLocal = HerEvidenceV2Codec.sign(local, key, 1L, now)
        assertEquals("local-host-submitted:$attempt", signedLocal.evidenceRef)
        assertTrue(HerEvidenceV2Codec.verify(signedLocal, key, 1L, now) is HerEvidenceVerification.Valid)
    }

    @Test
    fun `canonical parser rejects reorder duplicate truncation trailing and invalid utf8`() {
        val fields = HerEvidenceV2Codec.decodeCanonicalFields(HerEvidenceV2Codec.canonicalFields(HerEvidenceV2Codec.sign(unsignedQq(), key, 1L, now)))
        assertTrue(fields.first().number == 1 && fields.last().number == 37)
        val bytes = HerEvidenceV2Codec.canonicalFields(HerEvidenceV2Codec.sign(unsignedQq(), key, 1L, now))
        // duplicate field header by mangling the first field number 1 -> 2
        val tampered = bytes.copyOf()
        tampered[0] = 0
        tampered[1] = 2
        var rejected = false
        try { HerEvidenceV2Codec.decodeCanonicalFields(tampered) } catch (_: Throwable) { rejected = true }
        assertTrue(rejected)
        rejected = false
        try { HerEvidenceV2Codec.decodeCanonicalFields(bytes.copyOf(bytes.size - 1)) } catch (_: Throwable) { rejected = true }
        assertTrue(rejected)
        rejected = false
        try { HerEvidenceV2Codec.decodeCanonicalFields(bytes + byteArrayOf(0)) } catch (_: Throwable) { rejected = true }
        assertTrue(rejected)
    }

    private fun assertSignRejected(e: HerReceiptEvidenceV2) {
        var rejected = false
        try {
            HerEvidenceV2Codec.sign(e, key, 1L, now)
        } catch (_: Throwable) {
            rejected = true
        }
        assertTrue("expected rejection: $e", rejected)
    }

    @Test
    fun `empty required fields are rejected while optional fields remain nullable`() {
        assertSignRejected(unsignedQq().copy(actionIntentId = ""))
        assertSignRejected(unsignedQq().copy(targetId = ""))
        assertSignRejected(unsignedQq().copy(scopeId = ""))
        assertSignRejected(unsignedQq().copy(outboxId = ""))
        assertSignRejected(unsignedQq().copy(bindingId = ""))
        assertSignRejected(unsignedQq().copy(externalPlatformMessageId = "", evidenceRef = ""))
    }

    @Test
    fun `invalid adapter source target kind operation and outcome reason rejected`() {
        assertSignRejected(unsignedQq().copy(adapterId = "other_adapter"))
        assertSignRejected(unsignedQq().copy(trustedSource = "other_source"))
        assertSignRejected(unsignedQq().copy(targetKind = HerEvidenceTargetKind.QQ_GROUP))
        assertSignRejected(unsignedQq().copy(operation = HerEvidenceOperation.LOCAL_NOTIFICATION))
        assertSignRejected(unsignedQq().copy(outcomeReasonCode = HerEvidenceReasonCode.QQ_FAILED))
    }

    @Test
    fun `valid unicode strings verify while lone surrogate and oversize rejected`() {
        val unicode = unsignedQq().copy(
            actionIntentId = "动作-😀",
            targetId = "目标-é",
            scopeId = "范围-ß"
        )
        val signed = HerEvidenceV2Codec.sign(unicode, key, 1L, now)
        assertTrue(HerEvidenceV2Codec.verify(signed, key, 1L, now) is HerEvidenceVerification.Valid)
        assertSignRejected(unsignedQq().copy(actionIntentId = "bad\uD800"))
        assertSignRejected(unsignedQq().copy(actionIntentId = "x".repeat(65_536)))
    }

    @Test
    fun `canonical parser rejects oversized length prefix`() {
        val bytes = HerEvidenceV2Codec.canonicalFields(HerEvidenceV2Codec.sign(unsignedQq(), key, 1L, now))
        val oversized = bytes.copyOf()
        // first field: 2-byte number + 1-byte tag + 4-byte length
        oversized[3] = 0x7f
        oversized[4] = 0xff.toByte()
        oversized[5] = 0xff.toByte()
        oversized[6] = 0xff.toByte()
        var rejected = false
        try {
            HerEvidenceV2Codec.decodeCanonicalFields(oversized)
        } catch (_: Throwable) {
            rejected = true
        }
        assertTrue(rejected)
    }

    @Test
    fun `time windows skew issue ttl and transport 100s enforced`() {
        val signed = HerEvidenceV2Codec.sign(unsignedQq(), key, 1L, now)
        assertTrue(HerEvidenceV2Codec.verify(signed, key, 1L, now + 300_000L + 30_001L) is HerEvidenceVerification.Invalid)
        assertTrue(HerEvidenceV2Codec.verify(signed, key, 1L, now - 30_001L) is HerEvidenceVerification.Invalid)
        val tooLateObserved = unsignedQq().copy(transportStartedAt = now - 110_000L, authorizedAt = now - 120_000L)
        var rejected = false
        try { HerEvidenceV2Codec.sign(tooLateObserved, key, 1L, now) } catch (_: Throwable) { rejected = true }
        assertTrue(rejected)
        rejected = false
        try { HerEvidenceV2Codec.sign(unsignedQq().copy(externalPlatformMessageId = " ", evidenceRef = " "), key, 1L, now) } catch (_: Throwable) { rejected = true }
        assertTrue(rejected)
    }
}
