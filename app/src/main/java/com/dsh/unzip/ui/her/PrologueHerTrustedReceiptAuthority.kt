package com.dsh.unzip.ui.her

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Process-local trusted receipt issuer. Production adapters are the only callers of
 * [issueQqReceipt]/[issueLocalHostReceipt]. Evidence fields alone (including
 * trustedSource) cannot pass verification: the handle is an HMAC over every bound
 * field, verified with a random per-process key and checked against the active
 * adapter registry. Persisted/forged handles from another process are rejected;
 * a live Gateway adapter must issue a fresh receipt after reconnect/restart.
 *
 * Security boundary: this is an in-process architectural boundary, not a hardware
 * keystore or remote attestation. A malicious module in the same process could call
 * the issuer; it requires process/module isolation for stronger guarantees.
 */
internal object PrologueHerTrustedReceiptAuthority {
    private const val MAX_FUTURE_SKEW_MS = 5L * 60L * 1000L
    private const val MAX_AGE_MS = 30L * 24L * 60L * 60L * 1000L
    private const val QQ_ADAPTER = "qq_gateway_adapter"
    private const val LOCAL_ADAPTER = "local_host_adapter"
    private val key = ByteArray(32).also { SecureRandom().nextBytes(it) }
    private val adapters = mutableSetOf(QQ_ADAPTER, LOCAL_ADAPTER)
    private val revoked = mutableSetOf<String>()
    private val allowedSources = mapOf(
        QQ_ADAPTER to setOf("qq_platform", "qq_platform_receipt"),
        LOCAL_ADAPTER to setOf("local_notification_host", "controlled_adapter")
    )

    fun isAdapterActive(adapterId: String): Boolean =
        adapterId in adapters && adapterId !in revoked

    fun issueQqReceipt(
        externalMessageId: String?,
        evidenceRef: String,
        observedAt: Long,
        actionIntentId: String,
        outboxId: String,
        localMessageId: String?,
        targetId: String,
        sessionRef: String,
        now: Long
    ): HerUnknownEvidence? = issue(
        adapterId = QQ_ADAPTER,
        trustedSource = "qq_platform_receipt",
        externalMessageId = externalMessageId,
        evidenceRef = evidenceRef,
        observedAt = observedAt,
        actionIntentId = actionIntentId,
        outboxId = outboxId,
        localMessageId = localMessageId,
        targetId = targetId,
        sessionRef = sessionRef,
        now = now
    )

    fun issueLocalHostReceipt(
        externalMessageId: String?,
        evidenceRef: String,
        observedAt: Long,
        actionIntentId: String,
        localMessageId: String,
        targetId: String,
        sessionRef: String,
        now: Long
    ): HerUnknownEvidence? = issue(
        adapterId = LOCAL_ADAPTER,
        trustedSource = "local_notification_host",
        externalMessageId = externalMessageId,
        evidenceRef = evidenceRef,
        observedAt = observedAt,
        actionIntentId = actionIntentId,
        outboxId = null,
        localMessageId = localMessageId,
        targetId = targetId,
        sessionRef = sessionRef,
        now = now
    )

    private fun issue(
        adapterId: String,
        trustedSource: String,
        externalMessageId: String?,
        evidenceRef: String,
        observedAt: Long,
        actionIntentId: String,
        outboxId: String?,
        localMessageId: String?,
        targetId: String,
        sessionRef: String,
        now: Long
    ): HerUnknownEvidence? {
        if (!isAdapterActive(adapterId)) return null
        if (trustedSource !in allowedSources[adapterId].orEmpty()) return null
        if (evidenceRef.isBlank() || actionIntentId.isBlank() || targetId.isBlank()) return null
        if (!validTime(observedAt, now)) return null
        val unsigned = HerUnknownEvidence(
            trustedSource = trustedSource,
            externalMessageId = externalMessageId,
            evidenceRef = evidenceRef,
            observedAt = observedAt,
            relatedActionIntentId = actionIntentId,
            relatedOutboxId = outboxId,
            relatedLocalMessageId = localMessageId,
            relatedTargetId = targetId,
            sessionRef = sessionRef,
            receiptAdapterId = adapterId,
            receiptHandle = null
        )
        return unsigned.copy(receiptHandle = sign(unsigned))
    }

    fun verify(evidence: HerUnknownEvidence?, now: Long): Boolean {
        if (evidence == null) return false
        val adapterId = evidence.receiptAdapterId ?: return false
        if (!isAdapterActive(adapterId)) return false
        if (evidence.trustedSource !in allowedSources[adapterId].orEmpty()) return false
        if (evidence.evidenceRef.isBlank() || evidence.relatedActionIntentId.isNullOrBlank()) return false
        if (evidence.relatedTargetId.isNullOrBlank()) return false
        if (!validTime(evidence.observedAt, now)) return false
        val handle = evidence.receiptHandle ?: return false
        if (handle.isBlank()) return false
        val expected = sign(evidence)
        return MessageDigest.isEqual(
            handle.toByteArray(Charsets.UTF_8),
            expected.toByteArray(Charsets.UTF_8)
        )
    }

    /** Registry control: production adapters start active; revocation is an audited boundary. */
    fun revokeAdapter(adapterId: String) { revoked += adapterId }
    fun restoreAdapter(adapterId: String) { revoked -= adapterId }
    fun resetRevocationsForTest() { revoked.clear() }

    private fun validTime(observedAt: Long, now: Long): Boolean =
        observedAt > 0L && observedAt <= now + MAX_FUTURE_SKEW_MS && now - observedAt <= MAX_AGE_MS

    private fun sign(evidence: HerUnknownEvidence): String {
        val canonical = listOf(
            evidence.trustedSource,
            evidence.externalMessageId.orEmpty(),
            evidence.evidenceRef,
            evidence.observedAt.toString(),
            evidence.relatedActionIntentId.orEmpty(),
            evidence.relatedOutboxId.orEmpty(),
            evidence.relatedLocalMessageId.orEmpty(),
            evidence.relatedTargetId.orEmpty(),
            evidence.sessionRef.orEmpty(),
            evidence.receiptAdapterId.orEmpty()
        ).joinToString("\u001f")
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return Base64.getUrlEncoder().withoutPadding()
            .encodeToString(mac.doFinal(canonical.toByteArray(Charsets.UTF_8)))
    }
}
