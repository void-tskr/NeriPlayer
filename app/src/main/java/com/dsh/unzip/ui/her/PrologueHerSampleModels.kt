package com.dsh.unzip.ui.her

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.util.Base64
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey

internal const val HER_PRIVACY_UNKNOWN = "unknown"
internal const val HER_PRIVACY_NO_PRIVATE_FACTS = "no_private_facts"
internal const val HER_PRIVACY_CONTAINS_PRIVATE_FACTS = "contains_private_facts"

internal const val HER_SAMPLE_REVIEW_CANDIDATE = "candidate"
internal const val HER_SAMPLE_REVIEW_APPROVED = "approved"
internal const val HER_SAMPLE_REVIEW_REJECTED = "rejected"

internal const val HER_EVIDENCE_SOURCE_OWNER_MANUAL_CREATION = "OWNER_MANUAL_CREATION"
internal const val HER_EVIDENCE_SOURCE_OWNER_IMPORT_REVIEW = "OWNER_IMPORT_REVIEW"

internal const val HER_SAMPLE_SOURCE_LOCAL_MANUAL = "manual"
internal const val HER_SAMPLE_SOURCE_GENERIC = "generic"
internal const val HER_SAMPLE_SOURCE_IMPORT = "import"
internal const val HER_SAMPLE_SOURCE_JSONL = "imported_jsonl"
/** Legacy source value persisted by earlier 1.4.x JSONL imports. */
internal const val HER_SAMPLE_SOURCE_JSONL_LEGACY = "jsonl"
internal const val HER_SAMPLE_SOURCE_LEGACY_UNKNOWN = "legacy_unknown"
internal const val HER_SAMPLE_SOURCE_LEGACY_STATE = "legacy_state"

internal val HER_SAMPLE_IMPORTED_SOURCES = setOf(
    HER_SAMPLE_SOURCE_JSONL,
    HER_SAMPLE_SOURCE_JSONL_LEGACY,
    HER_SAMPLE_SOURCE_LEGACY_UNKNOWN,
    HER_SAMPLE_SOURCE_IMPORT,
    HER_SAMPLE_SOURCE_LEGACY_STATE
)

private val HER_SAMPLE_LEGACY_SOURCE_PATTERN = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")
private val HER_SAMPLE_UNPROVEN_SOURCE_MARKERS = setOf(
    "", HER_SAMPLE_SOURCE_GENERIC, "unknown", "unverified", "none", "manual"
)

/**
 * Historical pre-fix JSONL imports could persist the dataset's own source/batch
 * marker (for example curated_v3_batch04_rewrite1) instead of the canonical
 * imported_jsonl marker. Such tokens are accepted only when they have a bounded,
 * clean identifier shape and are not explicit unproven markers. Generic, blank,
 * unknown, unverified and malformed values remain unproven and stay blocked.
 */
internal fun isLegacyImportedSampleSource(source: String): Boolean {
    val normalized = source.trim()
    if (normalized.isEmpty() || normalized in HER_SAMPLE_IMPORTED_SOURCES) return false
    val lower = normalized.lowercase()
    if (lower in HER_SAMPLE_UNPROVEN_SOURCE_MARKERS) return false
    if (lower.startsWith("unknown") || lower.startsWith("unverified") ||
        lower.startsWith("generic") || lower.startsWith("manual")
    ) return false
    return HER_SAMPLE_LEGACY_SOURCE_PATTERN.matches(normalized)
}

internal fun isImportedSampleSource(source: String): Boolean =
    source in HER_SAMPLE_IMPORTED_SOURCES || isLegacyImportedSampleSource(source)
internal const val HER_EVIDENCE_STATUS_ACTIVE = "ACTIVE"
internal const val HER_EVIDENCE_STATUS_REVOKED = "REVOKED"
internal const val HER_EVIDENCE_VERSION = 1
internal const val HER_EVIDENCE_ALGORITHM = "HmacSHA256"
internal const val HER_EVIDENCE_KEY_ALIAS = "prologue_her_sample_evidence_v1"

internal const val HER_ADMIN_SAMPLE_REVIEW = "sample_review"
internal const val HER_ADMIN_SAMPLE_CREATE = "sample_create"

internal data class HerSampleProvenanceEvidence(
    val evidenceId: String = newHerId("ev"),
    val evidenceVersion: Int = HER_EVIDENCE_VERSION,
    val sampleId: String,
    val characterInstanceId: String,
    val scopeId: String,
    val sourceType: String,
    val sourceRef: String,
    val contentSha256: String,
    val createdAt: Long,
    val createdBy: String,
    val status: String = HER_EVIDENCE_STATUS_ACTIVE,
    val revokedAt: Long? = null,
    val revokedBy: String? = null,
    val revokeReason: String? = null,
    val signature: String = ""
)

internal interface HerSampleEvidenceSigner {
    fun sign(payload: ByteArray): ByteArray?
    fun verify(payload: ByteArray, signature: ByteArray): Boolean
}

internal object HerSampleEvidenceKeystoreSigner : HerSampleEvidenceSigner {
    private const val KEYSTORE = "AndroidKeyStore"

    @Synchronized
    private fun key(): SecretKey? = runCatching {
        val keyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (keyStore.getKey(HER_EVIDENCE_KEY_ALIAS, null) as? SecretKey) ?: run {
            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256, KEYSTORE)
            val spec = KeyGenParameterSpec.Builder(
                HER_EVIDENCE_KEY_ALIAS,
                KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY
            ).setDigests(KeyProperties.DIGEST_SHA256).build()
            generator.init(spec)
            generator.generateKey()
        }
    }.getOrNull()

    override fun sign(payload: ByteArray): ByteArray? = runCatching {
        val mac = Mac.getInstance(HER_EVIDENCE_ALGORITHM)
        mac.init(key() ?: return null)
        mac.doFinal(payload)
    }.getOrNull()

    override fun verify(payload: ByteArray, signature: ByteArray): Boolean = runCatching {
        val expected = sign(payload) ?: return false
        java.security.MessageDigest.isEqual(expected, signature)
    }.getOrDefault(false)
}

internal fun HerSampleProvenanceEvidence.signingPayload(
    gson: com.google.gson.Gson = com.google.gson.GsonBuilder().disableHtmlEscaping().create()
): ByteArray {
    val canonical = linkedMapOf(
        "evidenceId" to evidenceId,
        "evidenceVersion" to evidenceVersion,
        "sampleId" to sampleId,
        "characterInstanceId" to characterInstanceId,
        "scopeId" to scopeId,
        "sourceType" to sourceType,
        "sourceRef" to sourceRef,
        "contentSha256" to contentSha256,
        "createdAt" to createdAt,
        "createdBy" to createdBy,
        "status" to status,
        "revokedAt" to revokedAt,
        "revokedBy" to revokedBy,
        "revokeReason" to revokeReason
    )
    return gson.toJson(canonical).toByteArray(Charsets.UTF_8)
}

internal fun HerSampleProvenanceEvidence.copySigned(
    signer: HerSampleEvidenceSigner,
    gson: com.google.gson.Gson = com.google.gson.GsonBuilder().disableHtmlEscaping().create()
): HerSampleProvenanceEvidence {
    val unsigned = copy(signature = "")
    val signed = signer.sign(unsigned.signingPayload(gson)) ?: error("evidence signer unavailable")
    return unsigned.copy(signature = Base64.getEncoder().encodeToString(signed))
}

internal fun HerSampleProvenanceEvidence.verifySignature(
    signer: HerSampleEvidenceSigner,
    gson: com.google.gson.Gson = com.google.gson.GsonBuilder().disableHtmlEscaping().create()
): Boolean {
    val bytes = runCatching { Base64.getDecoder().decode(signature) }.getOrNull() ?: return false
    return signer.verify(signingPayload(gson), bytes)
}

internal fun sampleContentSha256(sample: HerDialogueSample): String =
    sha256Hex(
        listOf(
            sample.userText,
            sample.herText,
            sample.source,
            sample.characterInstanceId.orEmpty(),
            sample.scopeId,
            sample.sampleClass,
            sample.privacyStatus
        ).joinToString("\n").toByteArray(Charsets.UTF_8)
    )
