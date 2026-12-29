package moe.ouom.neriplayer.receipt

/**
 * Opaque access capability. Valid values are issued and validated only by trusted-core;
 * app code must not construct or serialize a handle as an authority.
 */
interface HerAccessHandle

/** Role requested for a trusted-core access handle. */
enum class HerAccessRole { BUSINESS, OWNER, SYSTEM }

/** Safe access-request DTO; trusted-core decides whether role/scope/permissions are issuable. */
data class HerAccessRequest(
    val role: HerAccessRole,
    val scopeId: String,
    val permissions: Set<String> = emptySet()
)

/** Redacted read-only evidence display DTO; never participates in verification or settlement. */
data class HerReceiptEvidenceView(
    val actionIntentId: String? = null,
    val outcome: String = "",
    val reason: String = "",
    val observedAt: Long = 0L,
    val evidenceRefDisplay: String = ""
)
