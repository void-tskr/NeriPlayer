package moe.ouom.neriplayer.receipt.core.internal.state

import com.dsh.unzip.ui.her.HerActionIntent
import com.dsh.unzip.ui.her.HerBehaviorState
import com.dsh.unzip.ui.her.HerChatMessage
import com.dsh.unzip.ui.her.HerChatMessageDeliveryStatus
import com.dsh.unzip.ui.her.HerQqOutboxRecord
import com.dsh.unzip.ui.her.HerState
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HerProtectedStateGuardTest {
    private fun base(): HerState {
        val outbox = HerQqOutboxRecord(id = "out-1", idempotencyKey = "idem-1", targetKind = "private", targetId = "target", content = "hi")
        val action = HerActionIntent(id = "act-1", scopeId = "scope-1", summary = "hello")
        val message = HerChatMessage(id = "msg-1", content = "hi", deliveryStatus = HerChatMessageDeliveryStatus.PENDING_SEND)
        return HerState(
            qqOutbox = listOf(outbox),
            messages = listOf(message),
            behavior = HerBehaviorState(intents = mapOf(action.id to action))
        )
    }

    private fun ordinary(before: HerState, after: HerState) =
        HerProtectedStateGuard.check(before, after, HerStateMutationAuthority.ORDINARY)

    @Test
    fun `ordinary settings changes allowed while protected delivery fields denied`() {
        val before = base()
        val safe = before.copy(settings = before.settings.copy(cloud = before.settings.cloud.copy(model = "safe-model")))
        assertTrue(ordinary(before, safe) is HerProtectedStateCheck.Allowed)
        assertTrue(ordinary(before, before.copy(stateRevision = before.stateRevision + 1)) is HerProtectedStateCheck.Denied)
        assertTrue(ordinary(before, before.copy(identity = before.identity.copy(globalEpoch = before.identity.globalEpoch + 1))) is HerProtectedStateCheck.Denied)
    }

    @Test
    fun `ordinary cannot move outbox transport state or remove active outbox`() {
        val before = base()
        val outbox = before.qqOutbox.single()
        assertFalse(ordinary(before, before.copy(qqOutbox = listOf(outbox.copy(status = "SENT")))) is HerProtectedStateCheck.Allowed)
        assertFalse(ordinary(before, before.copy(qqOutbox = listOf(outbox.copy(externalMessageId = "qq-1")))) is HerProtectedStateCheck.Allowed)
        assertFalse(ordinary(before, before.copy(qqOutbox = listOf(outbox.copy(attempts = 1)))) is HerProtectedStateCheck.Allowed)
        assertFalse(ordinary(before, before.copy(qqOutbox = emptyList())) is HerProtectedStateCheck.Allowed)
        val newClean = outbox.copy(id = "out-2", idempotencyKey = "idem-2", status = "PENDING", attempts = 0)
        assertTrue(ordinary(before, before.copy(qqOutbox = before.qqOutbox + newClean)) is HerProtectedStateCheck.Allowed)
        val newSent = newClean.copy(status = "SENT")
        assertFalse(ordinary(before, before.copy(qqOutbox = before.qqOutbox + newSent)) is HerProtectedStateCheck.Allowed)
    }

    @Test
    fun `ordinary cannot move action or message terminal delivery fields`() {
        val before = base()
        val action = before.behavior.intents.getValue("act-1")
        assertFalse(ordinary(before, before.copy(behavior = before.behavior.copy(intents = mapOf("act-1" to action.copy(status = "COMPLETED"))))) is HerProtectedStateCheck.Allowed)
        assertFalse(ordinary(before, before.copy(behavior = before.behavior.copy(intents = mapOf("act-1" to action.copy(evidenceIds = listOf("ev-1")))))) is HerProtectedStateCheck.Allowed)
        assertFalse(ordinary(before, before.copy(behavior = before.behavior.copy(intents = mapOf("act-1" to action.copy(attemptCount = 1))))) is HerProtectedStateCheck.Allowed)
        val message = before.messages.single()
        assertFalse(ordinary(before, before.copy(messages = listOf(message.copy(deliveryStatus = HerChatMessageDeliveryStatus.SENT)))) is HerProtectedStateCheck.Allowed)
        assertFalse(ordinary(before, before.copy(messages = listOf(message.copy(outboxId = "out-1")))) is HerProtectedStateCheck.Allowed)
        assertTrue(ordinary(before, before.copy(messages = before.messages + HerChatMessage(id = "msg-2", content = "new", deliveryStatus = HerChatMessageDeliveryStatus.NORMAL))) is HerProtectedStateCheck.Allowed)
    }

    @Test
    fun `trusted authority may move protected fields`() {
        val before = base()
        val outbox = before.qqOutbox.single()
        val after = before.copy(qqOutbox = listOf(outbox.copy(status = "SENT", externalMessageId = "qq-1")))
        assertTrue(HerProtectedStateGuard.check(before, after, HerStateMutationAuthority.TRUSTED) is HerProtectedStateCheck.Allowed)
    }
}
