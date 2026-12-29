package moe.ouom.neriplayer.receipt.core.internal.motivation

import com.dsh.unzip.ui.her.*

/**
 * Central transition whitelist for 1.8 ActionIntent and DeliveryState values.
 * Callers must not write arbitrary status strings without passing this gate.
 */
internal object PrologueHerStateTransitions {
    val actionTransitions: Map<String, Set<String>> = mapOf(
        HER_ACTION_STATUS_PROPOSED to setOf(
            HER_ACTION_STATUS_VALIDATED, HER_ACTION_STATUS_CANCELLED,
            HER_ACTION_STATUS_EXPIRED, HER_ACTION_STATUS_FAILED
        ),
        HER_ACTION_STATUS_VALIDATED to setOf(
            HER_ACTION_STATUS_SCHEDULED, HER_ACTION_STATUS_CANCELLED,
            HER_ACTION_STATUS_EXPIRED, HER_ACTION_STATUS_FAILED
        ),
        HER_ACTION_STATUS_SCHEDULED to setOf(
            HER_ACTION_STATUS_GENERATING, HER_ACTION_STATUS_READY,
            HER_ACTION_STATUS_CANCELLED, HER_ACTION_STATUS_EXPIRED, HER_ACTION_STATUS_FAILED
        ),
        HER_ACTION_STATUS_GENERATING to setOf(
            HER_ACTION_STATUS_READY, HER_ACTION_STATUS_SCHEDULED,
            HER_ACTION_STATUS_CANCELLED, HER_ACTION_STATUS_EXPIRED, HER_ACTION_STATUS_FAILED
        ),
        HER_ACTION_STATUS_READY to setOf(
            HER_ACTION_STATUS_SUBMITTED, HER_ACTION_STATUS_CANCELLED,
            HER_ACTION_STATUS_EXPIRED, HER_ACTION_STATUS_FAILED
        ),
        HER_ACTION_STATUS_SUBMITTED to setOf(
            HER_ACTION_STATUS_QUEUED, HER_ACTION_STATUS_PROCESSING,
            HER_ACTION_STATUS_UNKNOWN, HER_ACTION_STATUS_CANCELLED,
            HER_ACTION_STATUS_EXPIRED, HER_ACTION_STATUS_FAILED
        ),
        HER_ACTION_STATUS_QUEUED to setOf(
            HER_ACTION_STATUS_PROCESSING, HER_ACTION_STATUS_UNKNOWN,
            HER_ACTION_STATUS_CANCELLED, HER_ACTION_STATUS_EXPIRED,
            HER_ACTION_STATUS_FAILED
        ),
        HER_ACTION_STATUS_PROCESSING to setOf(
            HER_ACTION_STATUS_COMPLETED, HER_ACTION_STATUS_FAILED,
            HER_ACTION_STATUS_UNKNOWN, HER_ACTION_STATUS_QUEUED
        ),
        HER_ACTION_STATUS_COMPLETED to emptySet(),
        HER_ACTION_STATUS_FAILED to emptySet(),
        HER_ACTION_STATUS_CANCELLED to emptySet(),
        HER_ACTION_STATUS_EXPIRED to emptySet(),
        HER_ACTION_STATUS_UNKNOWN to setOf(
            HER_ACTION_STATUS_COMPLETED, HER_ACTION_STATUS_FAILED,
            HER_ACTION_STATUS_UNKNOWN
        )
    )

    val deliveryTransitions: Map<String, Set<String>> = mapOf(
        HER_DELIVERY_NOT_SUBMITTED to setOf(
            HER_DELIVERY_QUEUED, HER_DELIVERY_SENDING, HER_DELIVERY_PROCESSING,
            HER_DELIVERY_FAILED, HER_DELIVERY_UNKNOWN, HER_DELIVERY_CANCELLED
        ),
        HER_DELIVERY_QUEUED to setOf(
            HER_DELIVERY_SENDING, HER_DELIVERY_PROCESSING,
            HER_DELIVERY_PLATFORM_ACCEPTED, HER_DELIVERY_FAILED,
            HER_DELIVERY_UNKNOWN, HER_DELIVERY_CANCELLED
        ),
        HER_DELIVERY_SENDING to setOf(
            HER_DELIVERY_PROCESSING, HER_DELIVERY_PLATFORM_ACCEPTED,
            HER_DELIVERY_FAILED, HER_DELIVERY_UNKNOWN
        ),
        HER_DELIVERY_PROCESSING to setOf(
            HER_DELIVERY_PLATFORM_ACCEPTED, HER_DELIVERY_LOCAL_POSTED,
            HER_DELIVERY_FAILED, HER_DELIVERY_UNKNOWN, HER_DELIVERY_QUEUED
        ),
        HER_DELIVERY_PLATFORM_ACCEPTED to setOf(
            HER_DELIVERY_PLATFORM_DELIVERED, HER_DELIVERY_FAILED, HER_DELIVERY_UNKNOWN
        ),
        HER_DELIVERY_PLATFORM_DELIVERED to emptySet(),
        HER_DELIVERY_LOCAL_POSTED to emptySet(),
        HER_DELIVERY_FAILED to emptySet(),
        HER_DELIVERY_UNKNOWN to setOf(
            HER_DELIVERY_PLATFORM_ACCEPTED, HER_DELIVERY_PLATFORM_DELIVERED,
            HER_DELIVERY_FAILED, HER_DELIVERY_UNKNOWN
        ),
        HER_DELIVERY_CANCELLED to emptySet()
    )

    fun canTransitionAction(from: String, to: String): Boolean =
        from == to || to in actionTransitions[from].orEmpty()

    fun canTransitionDelivery(from: String, to: String): Boolean =
        from == to || to in deliveryTransitions[from].orEmpty()

    fun isTerminalAction(status: String): Boolean = status in setOf(
        HER_ACTION_STATUS_COMPLETED, HER_ACTION_STATUS_FAILED,
        HER_ACTION_STATUS_CANCELLED, HER_ACTION_STATUS_EXPIRED
    )

    fun isTerminalDelivery(state: String): Boolean = state in setOf(
        HER_DELIVERY_PLATFORM_DELIVERED, HER_DELIVERY_LOCAL_POSTED,
        HER_DELIVERY_FAILED, HER_DELIVERY_CANCELLED
    )
}
