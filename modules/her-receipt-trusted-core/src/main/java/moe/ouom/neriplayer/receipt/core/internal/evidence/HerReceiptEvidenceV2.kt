package moe.ouom.neriplayer.receipt.core.internal.evidence

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

internal enum class HerEvidenceOperation(val code: Int) {
    QQ_PRIVATE(1), QQ_GROUP(2), LOCAL_NOTIFICATION(3)
}

internal enum class HerEvidenceOutcome(val code: Int) {
    SENT(1), ACCEPTED(2), RETRYABLE(3), UNKNOWN(4), FAILED(5), REJECTED(6)
}

internal enum class HerEvidenceReasonCode(val code: Int) {
    NONE(0), QQ_PLATFORM_ACCEPTED(1), LOCAL_ACCEPTED_NOT_SEEN(2),
    QQ_RETRYABLE(3), QQ_UNKNOWN(4), QQ_FAILED(5), LOCAL_REJECTED(6),
    TOKEN_FAILED(7), LOCAL_UNKNOWN(8), LOCAL_FAILED(9)
}

internal enum class HerEvidenceTargetKind(val code: Int) {
    QQ_PRIVATE(1), QQ_GROUP(2), LOCAL_NOTIFICATION_HOST(3)
}

/** Evidence v2 uses unique fields #1..#37 as HMAC input; #38 is its 32-byte HMAC output. */
internal data class HerReceiptEvidenceV2(
    val schemaVersion: Int = 2,
    val keyId: String,
    val keyEpoch: Long,
    val operation: HerEvidenceOperation,
    val adapterId: String,
    val trustedSource: String,
    val dispatchAttemptId: String,
    val actionIntentId: String,
    val outboxId: String?,
    val localMessageId: String?,
    val targetKind: HerEvidenceTargetKind,
    val targetId: String,
    val bindingId: String?,
    val scopeId: String,
    val authorizedRevision: Long,
    val authorizedAt: Long,
    val transportStartedAt: Long,
    val observedAt: Long,
    val outcome: HerEvidenceOutcome,
    val platformResponse: Boolean,
    val resultCode: Int?,
    val externalPlatformMessageId: String?,
    val resultDigest: ByteArray,
    val contentDigest: ByteArray,
    val requestFingerprint: ByteArray,
    val ticketIdHash: ByteArray,
    val ticketLeaseIdHash: ByteArray,
    val settlementTxIdHash: ByteArray,
    val transportObservationDigest: ByteArray,
    val ticketDeadlineAt: Long,
    val messageSeq: Long?,
    val replyToPlatformMessageId: String?,
    val outcomeReasonCode: HerEvidenceReasonCode,
    val evidenceRef: String,
    val sessionRef: String,
    val issuedAt: Long,
    val expiresAt: Long,
    val receiptHandle: ByteArray? = null
)

internal data class HerEvidenceRawField(
    val number: Int,
    val typeTag: Int,
    val value: ByteArray
)

internal sealed interface HerEvidenceVerification {
    data object Valid : HerEvidenceVerification
    data class Invalid(val reason: String) : HerEvidenceVerification
}

internal object HerEvidenceV2Codec {
    const val SCHEMA_VERSION = 2
    const val RECEIPT_TTL_MS = 300_000L
    const val CLOCK_SKEW_MS = 30_000L
    const val ISSUE_WINDOW_MS = 5_000L
    const val TRANSPORT_MAX_MS = 100_000L
    const val TICKET_DEADLINE_MS = 120_000L
    private val DOMAIN = "her:receipt:evidence:v2\u0000".toByteArray(Charsets.UTF_8)
    private val KEY_ID_DOMAIN = "her:key-id:v2\u0000".toByteArray(Charsets.UTF_8)
    private val EVIDENCE_DOMAIN = "her:receipt:evidence:v2\u0000".toByteArray(Charsets.UTF_8)

    private const val TYPE_NULL = 0x00
    private const val TYPE_STRING = 0x01
    private const val TYPE_BYTES32 = 0x02
    private const val TYPE_U16 = 0x03
    private const val TYPE_U32 = 0x04
    private const val TYPE_I32 = 0x05
    private const val TYPE_U64 = 0x06
    private const val TYPE_I64 = 0x07
    private const val TYPE_BOOL = 0x08

    fun keyId(key: ByteArray, keyEpoch: Long): String {
        require(key.size == 32) { "key must be 32 bytes" }
        require(keyEpoch > 0L) { "keyEpoch must be positive" }
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(KEY_ID_DOMAIN + key)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(digest.copyOf(16))
    }

    /**
     * Caller must create this only after Host persisted Observation and Lease.
     * It fills keyId/keyEpoch/sessionRef/evidenceRef/issuedAt/expiresAt and signs #1..#37.
     */
    fun sign(
        unsigned: HerReceiptEvidenceV2,
        key: ByteArray,
        keyEpoch: Long,
        now: Long,
        redeemAt: Long? = null
    ): HerReceiptEvidenceV2 {
        require(key.size == 32) { "key must be 32 bytes" }
        val attemptId = unsigned.dispatchAttemptId
        require(attemptId.matches(Regex("attempt:[A-Za-z0-9_-]{43}"))) { "invalid dispatchAttemptId" }
        val deadlineBase = maxOf(redeemAt ?: unsigned.transportStartedAt, unsigned.transportStartedAt)
        val generated = unsigned.copy(
            schemaVersion = SCHEMA_VERSION,
            keyId = keyId(key, keyEpoch),
            keyEpoch = keyEpoch,
            sessionRef = attemptId,
            evidenceRef = evidenceRefFor(unsigned),
            ticketDeadlineAt = unsigned.ticketDeadlineAt.takeIf { it > 0L }
                ?: (deadlineBase + TICKET_DEADLINE_MS),
            issuedAt = now,
            expiresAt = now + RECEIPT_TTL_MS,
            receiptHandle = null
        )
        validateSemantics(generated, key, now, checkTimes = true, requireKeyIdMatch = true)
        val input = domainInput(generated)
        val mac = hmac(key, input)
        return generated.copy(receiptHandle = mac)
    }

    fun verify(
        evidence: HerReceiptEvidenceV2?,
        key: ByteArray,
        expectedKeyEpoch: Long,
        now: Long
    ): HerEvidenceVerification {
        if (evidence == null) return HerEvidenceVerification.Invalid("missing_evidence")
        if (key.size != 32) return HerEvidenceVerification.Invalid("invalid_key")
        val handle = evidence.receiptHandle
            ?: return HerEvidenceVerification.Invalid("missing_receipt_handle")
        if (handle.size != 32) return HerEvidenceVerification.Invalid("invalid_receipt_handle")
        if (evidence.keyId != keyId(key, evidence.keyEpoch)) {
            return HerEvidenceVerification.Invalid("key_id_mismatch")
        }
        if (evidence.keyEpoch != expectedKeyEpoch) {
            return HerEvidenceVerification.Invalid("key_epoch_mismatch")
        }
        return try {
            validateSemantics(evidence, key, now, checkTimes = true, requireKeyIdMatch = true)
            val expected = hmac(key, domainInput(evidence))
            if (!MessageDigest.isEqual(expected, handle)) {
                HerEvidenceVerification.Invalid("hmac_mismatch")
            } else HerEvidenceVerification.Valid
        } catch (t: Throwable) {
            HerEvidenceVerification.Invalid("canonical_invalid:${t.message ?: t::class.simpleName}")
        }
    }

    /** Encodes fields 1..37 in strict ascending order; #38 is never included. */
    fun canonicalFields(evidence: HerReceiptEvidenceV2): ByteArray {
        val out = ByteArrayOutputStream()
        fun addString(no: Int, value: String?, nullable: Boolean = false) {
            if (value == null) {
                require(nullable) { "field $no must not be NULL" }
                out.write(tuple(no, TYPE_NULL, ByteArray(0)))
            } else {
                out.write(tuple(no, TYPE_STRING, strictUtf8(value)))
            }
        }
        fun addU16(no: Int, value: Int) = out.write(tuple(no, TYPE_U16, u16(value)))
        fun addU64(no: Int, value: Long) = out.write(tuple(no, TYPE_U64, u64(value)))
        fun addI64(no: Int, value: Long) = out.write(tuple(no, TYPE_I64, u64(value)))
        fun addI32(no: Int, value: Int?) {
            if (value == null) out.write(tuple(no, TYPE_NULL, ByteArray(0)))
            else out.write(tuple(no, TYPE_I32, u32(value.toLong())))
        }
        fun addBool(no: Int, value: Boolean) =
            out.write(tuple(no, TYPE_BOOL, byteArrayOf(if (value) 1 else 0)))
        fun addBytes32(no: Int, value: ByteArray) {
            require(value.size == 32) { "field $no must be 32 bytes" }
            out.write(tuple(no, TYPE_BYTES32, value))
        }
        require(evidence.schemaVersion == SCHEMA_VERSION) { "schemaVersion must be 2" }
        addU16(1, evidence.schemaVersion)
        addString(2, evidence.keyId)
        addU64(3, evidence.keyEpoch)
        addU16(4, evidence.operation.code)
        addString(5, evidence.adapterId)
        addString(6, evidence.trustedSource)
        addString(7, evidence.dispatchAttemptId)
        addString(8, evidence.actionIntentId)
        addString(9, evidence.outboxId, nullable = true)
        addString(10, evidence.localMessageId, nullable = true)
        addU16(11, evidence.targetKind.code)
        addString(12, evidence.targetId)
        addString(13, evidence.bindingId, nullable = true)
        addString(14, evidence.scopeId)
        addU64(15, evidence.authorizedRevision)
        addI64(16, evidence.authorizedAt)
        addI64(17, evidence.transportStartedAt)
        addI64(18, evidence.observedAt)
        addU16(19, evidence.outcome.code)
        addBool(20, evidence.platformResponse)
        addI32(21, evidence.resultCode)
        addString(22, evidence.externalPlatformMessageId, nullable = true)
        addBytes32(23, evidence.resultDigest)
        addBytes32(24, evidence.contentDigest)
        addBytes32(25, evidence.requestFingerprint)
        addBytes32(26, evidence.ticketIdHash)
        addBytes32(27, evidence.ticketLeaseIdHash)
        addBytes32(28, evidence.settlementTxIdHash)
        addBytes32(29, evidence.transportObservationDigest)
        addI64(30, evidence.ticketDeadlineAt)
        if (evidence.messageSeq == null) {
            out.write(tuple(31, TYPE_NULL, ByteArray(0)))
        } else {
            addU64(31, evidence.messageSeq)
        }
        addString(32, evidence.replyToPlatformMessageId, nullable = true)
        addU16(33, evidence.outcomeReasonCode.code)
        addString(34, evidence.evidenceRef)
        addString(35, evidence.sessionRef)
        addI64(36, evidence.issuedAt)
        addI64(37, evidence.expiresAt)
        return out.toByteArray()
    }

    fun domainInput(evidence: HerReceiptEvidenceV2): ByteArray =
        DOMAIN + canonicalFields(evidence)

    /** Self-contained signed evidence token used by the production trust runtime. */
    fun encodeSigned(evidence: HerReceiptEvidenceV2): String {
        val out = ByteArrayOutputStream()
        val data = DataOutputStream(out)
        fun writeString(value: String?) {
            if (value == null) {
                data.writeBoolean(false)
            } else {
                data.writeBoolean(true)
                val bytes = strictUtf8(value)
                data.writeInt(bytes.size)
                data.write(bytes)
            }
        }
        fun writeBytes(value: ByteArray?) {
            if (value == null) {
                data.writeBoolean(false)
            } else {
                data.writeBoolean(true)
                data.writeInt(value.size)
                data.write(value)
            }
        }
        data.writeInt(evidence.schemaVersion)
        writeString(evidence.keyId)
        data.writeLong(evidence.keyEpoch)
        data.writeInt(evidence.operation.code)
        writeString(evidence.adapterId)
        writeString(evidence.trustedSource)
        writeString(evidence.dispatchAttemptId)
        writeString(evidence.actionIntentId)
        writeString(evidence.outboxId)
        writeString(evidence.localMessageId)
        data.writeInt(evidence.targetKind.code)
        writeString(evidence.targetId)
        writeString(evidence.bindingId)
        writeString(evidence.scopeId)
        data.writeLong(evidence.authorizedRevision)
        data.writeLong(evidence.authorizedAt)
        data.writeLong(evidence.transportStartedAt)
        data.writeLong(evidence.observedAt)
        data.writeInt(evidence.outcome.code)
        data.writeBoolean(evidence.platformResponse)
        writeString(evidence.resultCode?.toString())
        writeString(evidence.externalPlatformMessageId)
        writeBytes(evidence.resultDigest)
        writeBytes(evidence.contentDigest)
        writeBytes(evidence.requestFingerprint)
        writeBytes(evidence.ticketIdHash)
        writeBytes(evidence.ticketLeaseIdHash)
        writeBytes(evidence.settlementTxIdHash)
        writeBytes(evidence.transportObservationDigest)
        data.writeLong(evidence.ticketDeadlineAt)
        writeString(evidence.messageSeq?.toString())
        writeString(evidence.replyToPlatformMessageId)
        data.writeInt(evidence.outcomeReasonCode.code)
        writeString(evidence.evidenceRef)
        writeString(evidence.sessionRef)
        data.writeLong(evidence.issuedAt)
        data.writeLong(evidence.expiresAt)
        writeBytes(evidence.receiptHandle)
        data.flush()
        return "v2." + Base64.getUrlEncoder().withoutPadding().encodeToString(out.toByteArray())
    }

    fun decodeSigned(token: String): HerReceiptEvidenceV2? = try {
        require(token.startsWith("v2.")) { "schema token" }
        val bytes = Base64.getUrlDecoder().decode(token.removePrefix("v2."))
        require(bytes.size in 64..16_384) { "token size" }
        val data = DataInputStream(ByteArrayInputStream(bytes))
        fun readString(limit: Int = 4096): String? {
            if (!data.readBoolean()) return null
            val size = data.readInt()
            require(size in 0..limit) { "string size" }
            val buf = ByteArray(size)
            data.readFully(buf)
            return decodeStrictUtf8(buf)
        }
        fun readBytes(limit: Int = 256): ByteArray? {
            if (!data.readBoolean()) return null
            val size = data.readInt()
            require(size in 0..limit) { "bytes size" }
            val buf = ByteArray(size)
            data.readFully(buf)
            return buf
        }
        val schema = data.readInt()
        val keyId = readString(128) ?: error("keyId")
        val keyEpoch = data.readLong()
        val operationCode = data.readInt()
        val adapterId = readString() ?: error("adapterId")
        val trustedSource = readString() ?: error("trustedSource")
        val dispatchAttemptId = readString() ?: error("dispatchAttemptId")
        val actionIntentId = readString() ?: error("actionIntentId")
        val outboxId = readString()
        val localMessageId = readString()
        val targetKindCode = data.readInt()
        val targetId = readString() ?: error("targetId")
        val bindingId = readString()
        val scopeId = readString() ?: error("scopeId")
        val authorizedRevision = data.readLong()
        val authorizedAt = data.readLong()
        val transportStartedAt = data.readLong()
        val observedAt = data.readLong()
        val outcomeCode = data.readInt()
        val platformResponse = data.readBoolean()
        val resultCode = readString(32)?.toIntOrNull()
        val externalId = readString()
        val resultDigest = readBytes(32) ?: error("resultDigest")
        val contentDigest = readBytes(32) ?: error("contentDigest")
        val requestFingerprint = readBytes(32) ?: error("requestFingerprint")
        val ticketIdHash = readBytes(32) ?: error("ticketIdHash")
        val ticketLeaseIdHash = readBytes(32) ?: error("ticketLeaseIdHash")
        val settlementTxIdHash = readBytes(32) ?: error("settlementTxIdHash")
        val transportObservationDigest = readBytes(32) ?: error("transportObservationDigest")
        val ticketDeadlineAt = data.readLong()
        val messageSeq = readString(32)?.toLongOrNull()
        val replyTo = readString()
        val reasonCode = data.readInt()
        val evidenceRef = readString() ?: error("evidenceRef")
        val sessionRef = readString() ?: error("sessionRef")
        val issuedAt = data.readLong()
        val expiresAt = data.readLong()
        val handle = readBytes(32) ?: error("receiptHandle")
        require(data.available() == 0) { "trailing token bytes" }
        fun <T> decodeEnum(values: Array<T>, code: Int, pick: (T) -> Int): T =
            values.firstOrNull { pick(it) == code } ?: error("enum code $code")
        HerReceiptEvidenceV2(
            schemaVersion = schema,
            keyId = keyId,
            keyEpoch = keyEpoch,
            operation = decodeEnum(HerEvidenceOperation.values(), operationCode) { it.code },
            adapterId = adapterId,
            trustedSource = trustedSource,
            dispatchAttemptId = dispatchAttemptId,
            actionIntentId = actionIntentId,
            outboxId = outboxId,
            localMessageId = localMessageId,
            targetKind = decodeEnum(HerEvidenceTargetKind.values(), targetKindCode) { it.code },
            targetId = targetId,
            bindingId = bindingId,
            scopeId = scopeId,
            authorizedRevision = authorizedRevision,
            authorizedAt = authorizedAt,
            transportStartedAt = transportStartedAt,
            observedAt = observedAt,
            outcome = decodeEnum(HerEvidenceOutcome.values(), outcomeCode) { it.code },
            platformResponse = platformResponse,
            resultCode = resultCode,
            externalPlatformMessageId = externalId,
            resultDigest = resultDigest,
            contentDigest = contentDigest,
            requestFingerprint = requestFingerprint,
            ticketIdHash = ticketIdHash,
            ticketLeaseIdHash = ticketLeaseIdHash,
            settlementTxIdHash = settlementTxIdHash,
            transportObservationDigest = transportObservationDigest,
            ticketDeadlineAt = ticketDeadlineAt,
            messageSeq = messageSeq,
            replyToPlatformMessageId = replyTo,
            outcomeReasonCode = decodeEnum(HerEvidenceReasonCode.values(), reasonCode) { it.code },
            evidenceRef = evidenceRef,
            sessionRef = sessionRef,
            issuedAt = issuedAt,
            expiresAt = expiresAt,
            receiptHandle = handle
        )
    } catch (_: Throwable) {
        null
    }

    private fun decodeStrictUtf8(bytes: ByteArray): String =
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes)).toString()

    /** Strict parser useful for shared vectors and tampering checks. */
    fun decodeCanonicalFields(bytes: ByteArray, expectedFirst: Int = 1, expectedLast: Int = 37): List<HerEvidenceRawField> {
        val result = ArrayList<HerEvidenceRawField>()
        val buffer = ByteBuffer.wrap(bytes)
        var expected = expectedFirst
        while (buffer.hasRemaining()) {
            require(buffer.remaining() >= 7) { "truncated field header" }
            val number = buffer.short.toInt() and 0xFFFF
            val tag = buffer.get().toInt() and 0xFF
            val length = buffer.int
            require(number == expected) { "field order/duplicate/missing at $number expected $expected" }
            require(length >= 0 && length <= buffer.remaining()) { "invalid field length at $number" }
            val value = ByteArray(length)
            buffer.get(value)
            validateFieldShape(number, tag, value)
            result += HerEvidenceRawField(number, tag, value)
            expected++
        }
        require(expected - 1 == expectedLast) { "missing trailing field(s): got ${expected - 1}" }
        return result
    }

    private fun validateSum(e: HerReceiptEvidenceV2) {
        val d = e.resultDigest + e.contentDigest + e.requestFingerprint +
            e.ticketIdHash + e.ticketLeaseIdHash + e.settlementTxIdHash +
            e.transportObservationDigest
        require(d.size == 32 * 7) { "digest fields must be 32 bytes" }
    }

    private fun validateSemantics(
        e: HerReceiptEvidenceV2,
        key: ByteArray,
        now: Long,
        checkTimes: Boolean,
        requireKeyIdMatch: Boolean
    ) {
        validateSum(e)
        require(e.schemaVersion == SCHEMA_VERSION) { "schema" }
        require(e.dispatchAttemptId.matches(Regex("attempt:[A-Za-z0-9_-]{43}"))) { "attempt id format" }
        require(e.actionIntentId.isNotBlank() && e.targetId.isNotBlank() && e.scopeId.isNotBlank()) { "required ids" }
        require(e.evidenceRef.isNotBlank() && e.sessionRef == e.dispatchAttemptId) { "session/evidence ref" }
        if (requireKeyIdMatch) require(e.keyId == keyId(key, e.keyEpoch)) { "key id" }
        if (checkTimes) {
            require(e.issuedAt - e.observedAt in 0..ISSUE_WINDOW_MS) { "issuedAt/observedAt window" }
            require(e.expiresAt == e.issuedAt + RECEIPT_TTL_MS) { "expiresAt must equal issuedAt+300000" }
            require(now in (e.issuedAt - CLOCK_SKEW_MS)..(e.expiresAt + CLOCK_SKEW_MS)) { "evidence not in time window" }
            require(e.observedAt in (e.transportStartedAt - CLOCK_SKEW_MS)..(e.transportStartedAt + TRANSPORT_MAX_MS)) {
                "observedAt outside transport window"
            }
            require(e.transportStartedAt in (e.authorizedAt - CLOCK_SKEW_MS)..(e.authorizedAt + TICKET_DEADLINE_MS)) {
                "transportStartedAt outside authorization window"
            }
        }
        validateCombination(e)
    }

    private fun validateCombination(e: HerReceiptEvidenceV2) {
        val qq = e.operation != HerEvidenceOperation.LOCAL_NOTIFICATION
        if (qq) {
            require(e.adapterId == "qq_gateway_adapter" && e.trustedSource == "qq_platform_receipt") { "QQ adapter/source" }
            require(e.targetKind != HerEvidenceTargetKind.LOCAL_NOTIFICATION_HOST) { "QQ target kind" }
            require(e.outboxId.isNullOrBlank().not() && e.bindingId.isNullOrBlank().not()) { "QQ outbox/binding required" }
            require(e.outcome in setOf(HerEvidenceOutcome.SENT, HerEvidenceOutcome.RETRYABLE, HerEvidenceOutcome.UNKNOWN, HerEvidenceOutcome.FAILED)) {
                "QQ outcome unsupported"
            }
            val allowedReasons = when (e.outcome) {
                HerEvidenceOutcome.SENT -> setOf(HerEvidenceReasonCode.QQ_PLATFORM_ACCEPTED)
                HerEvidenceOutcome.RETRYABLE -> setOf(HerEvidenceReasonCode.QQ_RETRYABLE, HerEvidenceReasonCode.TOKEN_FAILED)
                HerEvidenceOutcome.UNKNOWN -> setOf(HerEvidenceReasonCode.QQ_UNKNOWN)
                HerEvidenceOutcome.FAILED -> setOf(HerEvidenceReasonCode.QQ_FAILED)
                else -> emptySet()
            }
            require(e.outcomeReasonCode in allowedReasons) { "QQ outcome/reason mismatch" }
            if (e.outcome == HerEvidenceOutcome.SENT) {
                require(e.platformResponse) { "QQ SENT requires platform response" }
                require(e.resultCode != null && e.resultCode in 200..299) { "QQ SENT requires 2xx" }
                val external = e.externalPlatformMessageId
                require(!external.isNullOrBlank() && external == e.evidenceRef) { "QQ SENT ids must match" }
                require(e.targetKind == HerEvidenceTargetKind.QQ_PRIVATE && e.operation == HerEvidenceOperation.QQ_PRIVATE ||
                    e.targetKind == HerEvidenceTargetKind.QQ_GROUP && e.operation == HerEvidenceOperation.QQ_GROUP) {
                    "QQ operation/target mismatch"
                }
            } else {
                require(e.externalPlatformMessageId == null) { "non-SENT QQ must not carry platform id" }
                require(e.evidenceRef == "transport-observation:${e.dispatchAttemptId}:${e.outcome.name.lowercase()}") {
                    "non-SENT evidenceRef format"
                }
            }
        } else {
            require(e.adapterId == "local_host_adapter" && e.trustedSource == "local_notification_host") { "Local adapter/source" }
            require(e.targetKind == HerEvidenceTargetKind.LOCAL_NOTIFICATION_HOST) { "Local target kind" }
            require(e.operation == HerEvidenceOperation.LOCAL_NOTIFICATION) { "Local operation" }
            require(!e.platformResponse && e.resultCode == null && e.externalPlatformMessageId == null) {
                "Local must not claim platform response"
            }
            require(e.outcome in setOf(HerEvidenceOutcome.ACCEPTED, HerEvidenceOutcome.REJECTED, HerEvidenceOutcome.UNKNOWN, HerEvidenceOutcome.FAILED)) {
                "Local outcome unsupported"
            }
            val allowedReasons = when (e.outcome) {
                HerEvidenceOutcome.ACCEPTED -> setOf(HerEvidenceReasonCode.LOCAL_ACCEPTED_NOT_SEEN)
                HerEvidenceOutcome.REJECTED -> setOf(HerEvidenceReasonCode.LOCAL_REJECTED)
                HerEvidenceOutcome.UNKNOWN -> setOf(HerEvidenceReasonCode.LOCAL_UNKNOWN)
                HerEvidenceOutcome.FAILED -> setOf(HerEvidenceReasonCode.LOCAL_FAILED)
                else -> emptySet()
            }
            require(e.outcomeReasonCode in allowedReasons) { "Local outcome/reason mismatch" }
            require(e.evidenceRef == if (e.outcome == HerEvidenceOutcome.ACCEPTED) {
                "local-host-submitted:${e.dispatchAttemptId}"
            } else {
                "transport-observation:${e.dispatchAttemptId}:${e.outcome.name.lowercase()}"
            }) { "Local evidenceRef format" }
        }
    }

    private fun evidenceRefFor(e: HerReceiptEvidenceV2): String = when {
        e.operation != HerEvidenceOperation.LOCAL_NOTIFICATION && e.outcome == HerEvidenceOutcome.SENT ->
            e.externalPlatformMessageId ?: error("QQ SENT requires real platform id")
        e.operation == HerEvidenceOperation.LOCAL_NOTIFICATION && e.outcome == HerEvidenceOutcome.ACCEPTED ->
            "local-host-submitted:${e.dispatchAttemptId}"
        else -> "transport-observation:${e.dispatchAttemptId}:${e.outcome.name.lowercase()}"
    }

    private fun validateFieldShape(number: Int, tag: Int, value: ByteArray) {
        val nullable = number in setOf(9, 10, 13, 21, 22, 31, 32)
        val expectedTag = when (number) {
            1, 4, 11, 19, 33 -> TYPE_U16
            2, 5, 6, 7, 8, 9, 10, 12, 13, 14, 22, 32, 34, 35 -> TYPE_STRING
            3, 15, 31 -> TYPE_U64
            16, 17, 18, 30, 36, 37 -> TYPE_I64
            20 -> TYPE_BOOL
            21 -> TYPE_I32
            23, 24, 25, 26, 27, 28, 29 -> TYPE_BYTES32
            else -> error("unknown Evidence v2 field $number")
        }
        if (tag == TYPE_NULL) {
            require(nullable && value.isEmpty()) { "field $number cannot be NULL" }
            return
        }
        require(tag == expectedTag) { "field $number has wrong type tag $tag" }
        val lengthOk = when (expectedTag) {
            TYPE_U16 -> value.size == 2
            TYPE_U32, TYPE_I32 -> value.size == 4
            TYPE_U64, TYPE_I64 -> value.size == 8
            TYPE_BOOL -> value.size == 1 && (value[0].toInt() == 0 || value[0].toInt() == 1)
            TYPE_BYTES32 -> value.size == 32
            TYPE_STRING -> value.size <= 65535
            else -> false
        }
        require(lengthOk) { "field $number has invalid length ${value.size}" }
        if (expectedTag == TYPE_STRING) strictUtf8Utf8Bytes(value)
    }

    private fun strictUtf8(value: String): ByteArray {
        val encoder = Charsets.UTF_8.newEncoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        val buffer = encoder.encode(CharBuffer.wrap(value))
        val bytes = ByteArray(buffer.remaining())
        buffer.get(bytes)
        require(bytes.size <= 65535) { "string too long" }
        return bytes
    }

    private fun strictUtf8Utf8Bytes(value: ByteArray) {
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        decoder.decode(ByteBuffer.wrap(value))
    }

    private fun tuple(no: Int, tag: Int, value: ByteArray): ByteArray {
        val buffer = ByteBuffer.allocate(7 + value.size)
        buffer.putShort(no.toShort())
        buffer.put(tag.toByte())
        buffer.putInt(value.size)
        buffer.put(value)
        return buffer.array()
    }

    private fun u16(value: Int): ByteArray {
        require(value in 0..0xFFFF)
        return byteArrayOf((value ushr 8).toByte(), value.toByte())
    }

    private fun u32(value: Long): ByteArray {
        require(value in 0..0xFFFF_FFFFL)
        return ByteBuffer.allocate(4).putInt(value.toInt()).array()
    }

    private fun u64(value: Long): ByteArray = ByteBuffer.allocate(8).putLong(value).array()

    private fun hmac(key: ByteArray, input: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(input)
    }
}
