package moe.ouom.neriplayer.receipt.core.internal.state

import com.dsh.unzip.ui.her.HER_ACTION_STATUS_PROPOSED
import com.dsh.unzip.ui.her.HER_DELIVERY_NOT_SUBMITTED
import com.dsh.unzip.ui.her.HER_OUTCOME_NONE
import com.dsh.unzip.ui.her.HER_QQ_OUTBOX_STATUS_PENDING
import com.dsh.unzip.ui.her.HerActionIntent
import com.dsh.unzip.ui.her.HerChatMessage
import com.dsh.unzip.ui.her.HerChatMessageDeliveryStatus
import com.dsh.unzip.ui.her.HerQqOutboxRecord
import com.dsh.unzip.ui.her.HerState

internal enum class HerStateMutationAuthority { ORDINARY, TRUSTED }

internal sealed interface HerProtectedStateCheck {
    data object Allowed : HerProtectedStateCheck
    data class Denied(val reason: String) : HerProtectedStateCheck
}

/**
 * Core-side diff guard for ordinary business commits. It is intentionally
 * conservative: ordinary code may edit safe content/draft fields and may create
 * new pending outbox/action or normal messages, but cannot move transport,
 * settlement, attempt, evidence or terminal delivery fields.
 */
internal object HerProtectedStateGuard {
    fun check(
        before: HerState,
        after: HerState,
        authority: HerStateMutationAuthority
    ): HerProtectedStateCheck {
        if (authority == HerStateMutationAuthority.TRUSTED) return HerProtectedStateCheck.Allowed
        if (before.stateRevision != after.stateRevision) return Denied("state_revision_changed")
        if (before.identity.globalEpoch != after.identity.globalEpoch) return Denied("global_epoch_changed")
        if (before.schemaVersion != after.schemaVersion ||
            before.legacyMigrationVersion != after.legacyMigrationVersion ||
            before.lastMigrationId != after.lastMigrationId
        ) return Denied("schema_or_migration_changed")

        val beforeOutbox = before.qqOutbox.associateBy { it.id }
        val afterOutbox = after.qqOutbox.associateBy { it.id }
        if (beforeOutbox.size != before.qqOutbox.size || afterOutbox.size != after.qqOutbox.size) {
            return Denied("duplicate_outbox_id")
        }
        for (old in before.qqOutbox) {
            val now = afterOutbox[old.id]
            if (now == null) {
                if (old.status in ACTIVE_OUTBOX) return Denied("active_outbox_removed:${old.id}")
                continue
            }
            protectedOutboxChange(old, now)?.let { return Denied("outbox:$it:${old.id}") }
        }
        for (now in after.qqOutbox) {
            if (beforeOutbox.containsKey(now.id)) continue
            if (now.status != HER_QQ_OUTBOX_STATUS_PENDING || now.attempts != 0 ||
                now.lastAttemptAt != null || now.sentAt != null || now.externalMessageId != null ||
                now.nextAttemptAt != null || now.error != null ||
                now.dispatchStartedAt != null || now.transportEligibleAt != null
            ) return Denied("new_outbox_not_clean:${now.id}")
        }

        val beforeActions = before.behavior.intents
        val afterActions = after.behavior.intents
        for ((id, old) in beforeActions) {
            val now = afterActions[id] ?: return Denied("action_removed:$id")
            protectedActionChange(old, now)?.let { return Denied("action:$it:$id") }
        }
        for ((id, now) in afterActions) {
            if (beforeActions.containsKey(id)) continue
            if (now.status != HER_ACTION_STATUS_PROPOSED ||
                now.deliveryState != HER_DELIVERY_NOT_SUBMITTED ||
                now.outcomeState != HER_OUTCOME_NONE ||
                now.evidenceIds.isNotEmpty() ||
                now.attemptCount != 0 || now.retryCount != 0 ||
                now.delivery.externalMessageId != null || now.delivery.outboxId != null ||
                now.delivery.localMessageId != null || now.delivery.dispatchStartedAt != null ||
                now.delivery.transportEligibleAt != null || now.unknownGovernance != null
            ) return Denied("new_action_not_clean:$id")
        }

        val beforeMsgs = before.messages.associateBy { it.id }
        val afterMsgs = after.messages.associateBy { it.id }
        if (beforeMsgs.size != before.messages.size || afterMsgs.size != after.messages.size) {
            return Denied("duplicate_message_id")
        }
        for (old in before.messages) {
            val now = afterMsgs[old.id]
            if (now == null) {
                if (old.deliveryStatus != HerChatMessageDeliveryStatus.ERASED) return Denied("message_removed:${old.id}")
                continue
            }
            protectedMessageChange(old, now)?.let { return Denied("message:$it:${old.id}") }
        }
        for (now in after.messages) {
            if (beforeMsgs.containsKey(now.id)) continue
            if (now.deliveryStatus !in setOf(
                    HerChatMessageDeliveryStatus.NORMAL,
                    HerChatMessageDeliveryStatus.PENDING_SEND
                )
            ) return Denied("new_message_has_delivery_result:${now.id}")
        }
        return HerProtectedStateCheck.Allowed
    }

    private fun protectedOutboxChange(old: HerQqOutboxRecord, now: HerQqOutboxRecord): String? = when {
        old.status != now.status -> "status"
        old.attempts != now.attempts -> "attempts"
        old.lastAttemptAt != now.lastAttemptAt -> "lastAttemptAt"
        old.sentAt != now.sentAt -> "sentAt"
        old.externalMessageId != now.externalMessageId -> "externalMessageId"
        old.nextAttemptAt != now.nextAttemptAt -> "nextAttemptAt"
        old.error != now.error -> "error"
        old.dispatchStartedAt != now.dispatchStartedAt -> "dispatchStartedAt"
        old.transportEligibleAt != now.transportEligibleAt -> "transportEligibleAt"
        old.sourceActionIntentId != now.sourceActionIntentId -> "sourceActionIntentId"
        else -> null
    }

    private fun protectedActionChange(old: HerActionIntent, now: HerActionIntent): String? = when {
        old.status != now.status -> "status"
        old.deliveryState != now.deliveryState -> "deliveryState"
        old.outcomeState != now.outcomeState -> "outcomeState"
        old.outcome != now.outcome -> "outcome"
        old.evidenceIds != now.evidenceIds -> "evidenceIds"
        old.attemptCount != now.attemptCount -> "attemptCount"
        old.retryCount != now.retryCount -> "retryCount"
        old.delivery != now.delivery -> "delivery"
        old.unknownGovernance != now.unknownGovernance -> "unknownGovernance"
        old.targetKind != now.targetKind || old.targetBindingId != now.targetBindingId ||
            old.targetChannel != now.targetChannel -> "target"
        else -> null
    }

    private fun protectedMessageChange(old: HerChatMessage, now: HerChatMessage): String? = when {
        old.deliveryStatus != now.deliveryStatus -> "deliveryStatus"
        old.deliveryDetailCode != now.deliveryDetailCode -> "deliveryDetailCode"
        old.deliveryUpdatedAt != now.deliveryUpdatedAt -> "deliveryUpdatedAt"
        old.sourceActionIntentId != now.sourceActionIntentId -> "sourceActionIntentId"
        old.outboxId != now.outboxId -> "outboxId"
        old.externalMessageId != now.externalMessageId -> "externalMessageId"
        else -> null
    }

    private fun Denied(reason: String) = HerProtectedStateCheck.Denied(reason)

    private val ACTIVE_OUTBOX = setOf(
        "PENDING", "SENDING", "RETRYABLE", "UNKNOWN"
    )
}
