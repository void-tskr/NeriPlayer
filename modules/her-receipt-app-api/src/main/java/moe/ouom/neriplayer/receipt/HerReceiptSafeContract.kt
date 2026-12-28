package moe.ouom.neriplayer.receipt

/**
 * Opaque access capability. Valid values are issued and validated only by trusted-core;
 * app code must not construct or serialize a handle as an authority.
 */
interface HerAccessHandle

/** Redacted read-only evidence display DTO; never participates in verification or settlement. */
data class HerReceiptEvidenceView(
    val actionIntentId: String? = null,
    val outcome: String = "",
    val reason: String = "",
    val observedAt: Long = 0L,
    val evidenceRefDisplay: String = ""
)
