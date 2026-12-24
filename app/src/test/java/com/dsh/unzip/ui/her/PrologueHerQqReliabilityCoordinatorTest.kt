package com.dsh.unzip.ui.her

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class PrologueHerQqReliabilityCoordinatorTest {
    @Test
    fun `inbound receipt and gateway seq are persisted atomically and deduplicated`() = runTest {
        val coordinator = PrologueHerStateCoordinator(FakeStorage(bootstrap()))
        val access = localAccess(coordinator)
        assertTrue(coordinator.recordQqGatewaySession(
            access,
            HerQqGatewaySession("session-1", "wss://resume", 7L)
        ) is HerStateCommitResult.Committed)
        val receipt = receipt("event-1", "msg-1", seq = 8L)

        val first = coordinator.acceptQqInbound(access, receipt, 8L)
        val second = coordinator.acceptQqInbound(access, receipt, 8L)

        assertTrue(first.committed)
        assertTrue(first.accepted)
        assertFalse(first.duplicate)
        assertTrue(second.committed)
        assertFalse(second.accepted)
        assertTrue(second.duplicate)
        val state = snapshot(coordinator)
        assertEquals(1, state.qqInbox.size)
        assertEquals(8L, state.qqGatewaySession?.lastSeq)
        assertEquals("event-1", state.qqInbox.single().eventId)
    }

    @Test
    fun `idempotent user message processing does not duplicate business message`() = runTest {
        val coordinator = PrologueHerStateCoordinator(FakeStorage(bootstrap()))
        val access = localAccess(coordinator)
        val msg = QqIncomingMessage("event-2", "open-1", "u", "msg-2", seq = 9L)
        assertTrue(coordinator.acceptQqInbound(access, receipt(msg.eventId, msg.msgId, seq = 9L), msg.seq).accepted)
        val user = HerChatMessage(
            id = "user-local",
            role = "user",
            content = "u",
            source = "qq",
            externalMessageId = "msg-2"
        )

        assertTrue(coordinator.appendQqInboundUserMessage(access, msg.eventId, user) is HerStateCommitResult.Committed)
        assertTrue(coordinator.appendQqInboundUserMessage(access, msg.eventId, user) is HerStateCommitResult.Committed)

        val state = snapshot(coordinator)
        assertEquals(1, state.messages.count { it.externalMessageId == "msg-2" })
        assertEquals("user-local", state.qqInbox.single().userMessageId)
        assertEquals(2, state.qqInbox.single().attempts)
        assertEquals(HER_QQ_INBOX_STATUS_PROCESSING, state.qqInbox.single().status)
    }

    @Test
    fun `private reply and outbox are idempotent and receipt completes`() = runTest {
        val coordinator = PrologueHerStateCoordinator(FakeStorage(bootstrap()))
        val access = localAccess(coordinator)
        val receipt = receipt("event-3", "msg-3", seq = 10L)
        assertTrue(coordinator.acceptQqInbound(access, receipt, 10L).accepted)
        val outbox = outbox("reply:event-3", "open-1", "reply")
        val reply = HerChatMessage(id = "assistant-local", role = "assistant", content = "reply", source = "qq")

        assertTrue(coordinator.appendQqPrivateReplyAndOutbox(
            access, receipt.eventId, reply, outbox
        ) is HerStateCommitResult.Committed)
        assertTrue(coordinator.appendQqPrivateReplyAndOutbox(
            access, receipt.eventId, reply, outbox
        ) is HerStateCommitResult.Committed)

        val state = snapshot(coordinator)
        assertEquals(1, state.messages.count { it.id == reply.id })
        assertEquals(1, state.qqOutbox.size)
        assertEquals(HER_QQ_OUTBOX_STATUS_PENDING, state.qqOutbox.single().status)
        assertEquals(HER_QQ_INBOX_STATUS_COMPLETED, state.qqInbox.single().status)
        assertEquals(outbox.id, state.qqInbox.single().outboxId)
    }

    @Test
    fun `unknown delivery is terminal and never claimed again`() = runTest {
        val coordinator = PrologueHerStateCoordinator(FakeStorage(bootstrap()))
        val access = localAccess(coordinator)
        assertTrue(coordinator.acceptQqInbound(access, receipt("event-4", "msg-4", seq = 11L), 11L).accepted)
        val outbox = outbox("reply:event-4", "open-1", "reply")
        assertTrue(coordinator.appendQqPrivateReplyAndOutbox(
            access, "event-4", HerChatMessage(id = "assistant-4", content = "reply", role = "assistant", source = "qq"), outbox
        ) is HerStateCommitResult.Committed)

        val claim = coordinator.claimQqOutbox(access, outbox.id)
        assertTrue(claim.committed)
        assertNotNull(claim.record)
        assertTrue(coordinator.completeQqOutbox(
            access, outbox.id, HER_QQ_OUTBOX_STATUS_UNKNOWN, error = "response lost"
        ) is HerStateCommitResult.Committed)

        val state = snapshot(coordinator)
        assertEquals(HER_QQ_OUTBOX_STATUS_UNKNOWN, state.qqOutbox.single().status)
        assertEquals(null, coordinator.claimQqOutbox(access, outbox.id).record)
    }

    @Test
    fun `restart recovery requeues processing receipts and marks sending delivery unknown`() = runTest {
        val coordinator = PrologueHerStateCoordinator(FakeStorage(bootstrap()))
        val access = localAccess(coordinator)
        assertTrue(coordinator.acceptQqInbound(access, receipt("event-5", "msg-5", seq = 12L), 12L).accepted)
        val outbox = outbox("reply:event-5", "open-1", "reply")
        assertTrue(coordinator.appendQqPrivateReplyAndOutbox(
            access, "event-5", HerChatMessage(id = "assistant-5", content = "reply", role = "assistant", source = "qq"), outbox
        ) is HerStateCommitResult.Committed)
        assertTrue(coordinator.claimQqOutbox(access, outbox.id).record != null)
        assertTrue(coordinator.acceptQqInbound(
            access, receipt("event-6", "msg-6", seq = 13L), 13L
        ).accepted)
        assertTrue(coordinator.markQqInboxStatus(
            access, "event-6", HER_QQ_INBOX_STATUS_PROCESSING
        ) is HerStateCommitResult.Committed)

        assertTrue(coordinator.recoverQqReliability(access) is HerStateCommitResult.Committed)

        val state = snapshot(coordinator)
        assertEquals(HER_QQ_OUTBOX_STATUS_UNKNOWN, state.qqOutbox.single().status)
        assertEquals(HER_QQ_INBOX_STATUS_RETRYABLE, state.qqInbox.first { it.eventId == "event-6" }.status)
        assertEquals(null, coordinator.claimQqOutbox(access, outbox.id).record)
    }

    @Test
    fun `oversized inbound is acknowledged but never queued`() = runTest {
        val coordinator = PrologueHerStateCoordinator(FakeStorage(bootstrap()))
        val access = localAccess(coordinator)
        val huge = "x".repeat(HER_QQ_INBOX_CONTENT_MAX_CHARS + 1)
        val receipt = receipt("event-huge", "msg-huge", seq = 15L).copy(content = huge)

        val admission = coordinator.acceptQqInbound(access, receipt, 15L)

        assertTrue(admission.committed)
        assertTrue(admission.accepted)
        val stored = snapshot(coordinator).qqInbox.single()
        assertEquals(HER_QQ_INBOX_STATUS_FAILED, stored.status)
        assertEquals("", stored.content)
        assertTrue(stored.error.orEmpty().contains("exceeds"))
    }

    @Test
    fun `retryable delivery receives backoff and is not immediately reclaimed`() = runTest {
        val coordinator = PrologueHerStateCoordinator(FakeStorage(bootstrap()))
        val access = localAccess(coordinator)
        assertTrue(coordinator.acceptQqInbound(access, receipt("event-7", "msg-7", seq = 14L), 14L).accepted)
        val outbox = outbox("reply:event-7", "open-1", "reply")
        assertTrue(coordinator.appendQqPrivateReplyAndOutbox(
            access, "event-7", HerChatMessage(id = "assistant-7", content = "reply", role = "assistant", source = "qq"), outbox
        ) is HerStateCommitResult.Committed)
        assertNotNull(coordinator.claimQqOutbox(access, outbox.id).record)
        assertTrue(coordinator.completeQqOutbox(
            access, outbox.id, HER_QQ_OUTBOX_STATUS_RETRYABLE, error = "rate limited", retryAfterMs = 60_000L
        ) is HerStateCommitResult.Committed)

        assertEquals(null, coordinator.claimQqOutbox(access, outbox.id).record)
        assertEquals(HER_QQ_OUTBOX_STATUS_RETRYABLE, snapshot(coordinator).qqOutbox.single().status)
    }

    @Test
    fun `retention trim preserves unfinished records`() {
        val now = System.currentTimeMillis()
        val active = receipt("active", "m-active", seq = 1L).copy(updatedAt = now - 10_000_000L)
        val completed = (1..500).map { index ->
            receipt("done-$index", "m-done-$index", seq = index.toLong()).copy(
                status = HER_QQ_INBOX_STATUS_COMPLETED,
                updatedAt = now - index
            )
        }
        val state = HerState(qqInbox = listOf(active) + completed)

        val trimmed = trimQqReliability(state, now)

        assertEquals(HER_QQ_INBOX_MAX_RECORDS, trimmed.qqInbox.size)
        assertTrue(trimmed.qqInbox.any { it.eventId == "active" })
    }

    @Test
    fun `completion persistence failure leaves SENDING until bounded timeout recovery`() = runTest {
        val storage = FakeStorage(bootstrap())
        val coordinator = PrologueHerStateCoordinator(storage)
        val access = localAccess(coordinator)
        assertTrue(coordinator.acceptQqInbound(
            access, receipt("event-fail-complete", "msg-fail", seq = 16L), 16L
        ).accepted)
        val outbox = outbox("reply:event-fail-complete", "open-1", "reply")
        assertTrue(coordinator.appendQqPrivateReplyAndOutbox(
            access,
            "event-fail-complete",
            HerChatMessage(id = "assistant-fail", content = "reply", role = "assistant", source = "qq"),
            outbox
        ) is HerStateCommitResult.Committed)
        assertNotNull(coordinator.claimQqOutbox(access, outbox.id).record)
        storage.failSaves = true

        val completion = coordinator.completeQqOutbox(
            access, outbox.id, HER_QQ_OUTBOX_STATUS_SENT, externalMessageId = "qq-id"
        )

        assertTrue(completion is HerStateCommitResult.PersistFailed)
        assertEquals(HER_QQ_OUTBOX_STATUS_SENDING, snapshot(coordinator).qqOutbox.single().status)
        storage.failSaves = false
        assertTrue(coordinator.recoverStaleQqSending(
            access,
            now = System.currentTimeMillis() + HER_QQ_OUTBOX_SENDING_STALE_MS + 1_000L
        ) is HerStateCommitResult.Committed)
        assertEquals(HER_QQ_OUTBOX_STATUS_UNKNOWN, snapshot(coordinator).qqOutbox.single().status)
        assertEquals(null, coordinator.claimQqOutbox(access, outbox.id).record)
    }

    @Test
    fun `failed completion can be immediately replaced by UNKNOWN without resending`() = runTest {
        val storage = FakeStorage(bootstrap())
        val coordinator = PrologueHerStateCoordinator(storage)
        val access = localAccess(coordinator)
        assertTrue(coordinator.acceptQqInbound(
            access, receipt("event-fallback", "msg-fallback", seq = 17L), 17L
        ).accepted)
        val outbox = outbox("reply:event-fallback", "open-1", "reply")
        assertTrue(coordinator.appendQqPrivateReplyAndOutbox(
            access,
            "event-fallback",
            HerChatMessage(id = "assistant-fallback", content = "reply", role = "assistant", source = "qq"),
            outbox
        ) is HerStateCommitResult.Committed)
        assertNotNull(coordinator.claimQqOutbox(access, outbox.id).record)
        storage.failSaves = true
        assertTrue(coordinator.completeQqOutbox(
            access, outbox.id, HER_QQ_OUTBOX_STATUS_SENT, externalMessageId = "qq-id"
        ) is HerStateCommitResult.PersistFailed)
        storage.failSaves = false

        assertTrue(coordinator.completeQqOutbox(
            access, outbox.id, HER_QQ_OUTBOX_STATUS_UNKNOWN, error = "completion persistence failed"
        ) is HerStateCommitResult.Committed)

        val record = snapshot(coordinator).qqOutbox.single()
        assertEquals(HER_QQ_OUTBOX_STATUS_UNKNOWN, record.status)
        assertEquals(null, coordinator.claimQqOutbox(access, outbox.id).record)
    }

    private fun receipt(eventId: String, msgId: String, seq: Long) = HerQqInboxReceipt(
        eventId = eventId,
        msgId = msgId,
        kind = HER_QQ_KIND_PRIVATE,
        conversationKey = "private:open-1",
        senderOpenId = "open-1",
        content = "u",
        seq = seq
    )

    private fun outbox(key: String, targetId: String, content: String) = HerQqOutboxRecord(
        id = "out-$key",
        idempotencyKey = key,
        targetKind = HER_QQ_KIND_PRIVATE,
        targetId = targetId,
        content = content
    )

    private suspend fun localAccess(coordinator: PrologueHerStateCoordinator): HerAccessContext {
        val state = snapshot(coordinator)
        return (PrologueHerScopeResolver(coordinator).resolve(
            state.characterInstanceId, HER_CHANNEL_LOCAL, HER_LOCAL_EXTERNAL_ID
        ) as HerScopeResolution.Granted).access
    }

    private suspend fun snapshot(coordinator: PrologueHerStateCoordinator): HerState =
        (coordinator.snapshot() as HerStateReadResult.Success).state

    private fun bootstrap(): HerState = PrologueHerIdentityBootstrap.ensureLocalIdentity(HerState())

    private class FakeStorage(private val initial: HerState) : HerStateStorage {
        var savedState: HerState? = null
        var failSaves: Boolean = false
        override suspend fun load(): HerStateReadResult = HerStateReadResult.Success(savedState ?: initial)
        override suspend fun backup(prefix: String): Result<Unit> = Result.success(Unit)
        override suspend fun save(state: HerState): Result<Unit> {
            if (failSaves) return Result.failure(IOException("injected save failure"))
            savedState = state
            return Result.success(Unit)
        }
    }

    @Test
    fun `outbox honors 1_8 transport eligibility deferral`() = runTest {
        val coordinator = PrologueHerStateCoordinator(FakeStorage(bootstrap()))
        val access = localAccess(coordinator)
        assertTrue(coordinator.acceptQqInbound(access, receipt("event-1-8", "msg-1-8", seq = 14L), 14L).accepted)
        val deferred = outbox("reply:event-1-8", "open-1", "reply").copy(
            sourceActionIntentId = "act-deferred",
            transportEligibleAt = System.currentTimeMillis() + 3_600_000L
        )
        assertTrue(coordinator.appendQqPrivateReplyAndOutbox(
            access, "event-1-8",
            HerChatMessage(id = "assistant-1-8", content = "reply", role = "assistant", source = "qq"),
            deferred
        ) is HerStateCommitResult.Committed)
        val state = snapshot(coordinator)
        assertEquals("act-deferred", state.qqOutbox.single().sourceActionIntentId)
        assertNull(coordinator.claimQqOutbox(access, deferred.id).record)
    }


    @Test
    fun `begin dispatch crash recovery distinguishes pre-dispatch and post-dispatch sending`() = runTest {
        val initial = bootstrap()
        val scope = initial.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        val now = System.currentTimeMillis()
        val old = now - HER_QQ_OUTBOX_SENDING_STALE_MS - 10_000L
        val actionA = HerActionIntent(
            id = "act-crash-a",
            scopeId = scope.id,
            actionType = HER_ACTION_TYPE_OUTREACH_PRIVATE,
            status = HER_ACTION_STATUS_SUBMITTED,
            deliveryState = HER_DELIVERY_QUEUED,
            targetKind = "qq_private",
            targetChannel = HER_CHANNEL_QQ_PRIVATE,
            summary = "pre-dispatch",
            createdAt = old,
            updatedAt = old,
            revision = 1L,
            delivery = HerActionDeliveryRef(localMessageId = "msg-crash-a", dispatchStartedAt = null)
        )
        val actionB = actionA.copy(
            id = "act-crash-b",
            status = HER_ACTION_STATUS_PROCESSING,
            deliveryState = HER_DELIVERY_UNKNOWN,
            summary = "post-dispatch",
            delivery = HerActionDeliveryRef(localMessageId = "msg-crash-b", dispatchStartedAt = old),
            revision = 1L
        )
        val msgA = HerChatMessage(
            id = "msg-crash-a",
            role = "assistant",
            content = "pre-dispatch",
            source = "qq",
            scopeId = scope.id,
            deliveryStatus = HerChatMessageDeliveryStatus.PENDING_SEND,
            createdAt = old
        )
        val msgB = HerChatMessage(
            id = "msg-crash-b",
            role = "assistant",
            content = "post-dispatch",
            source = "qq",
            scopeId = scope.id,
            deliveryStatus = HerChatMessageDeliveryStatus.SENDING_UNCONFIRMED,
            createdAt = old
        )
        val outA = HerQqOutboxRecord(
            id = "out-crash-a",
            idempotencyKey = "crash-a",
            targetKind = HER_QQ_KIND_PRIVATE,
            targetId = "open-1",
            content = "pre-dispatch",
            status = HER_QQ_OUTBOX_STATUS_SENDING,
            createdAt = old,
            updatedAt = old,
            lastAttemptAt = old,
            localMessageId = "msg-crash-a",
            sourceActionIntentId = actionA.id
        )
        val outB = outA.copy(
            id = "out-crash-b",
            idempotencyKey = "crash-b",
            content = "post-dispatch",
            localMessageId = "msg-crash-b",
            sourceActionIntentId = actionB.id,
            dispatchStartedAt = old
        )
        val seeded = initial.copy(
            behavior = initial.behavior.copy(
                intents = mapOf(actionA.id to actionA, actionB.id to actionB)
            ),
            qqOutbox = listOf(outA, outB),
            messages = listOf(msgA, msgB)
        )
        val coordinator = PrologueHerStateCoordinator(FakeStorage(initial))
        var access = localAccess(coordinator)
        assertTrue(coordinator.replace(access, "seed-crash", seeded) is HerStateCommitResult.Committed)
        access = localAccess(coordinator)
        assertTrue(coordinator.recoverStaleQqSending(access, now = now) is HerStateCommitResult.Committed)
        val state = snapshot(coordinator)
        assertEquals(HER_QQ_OUTBOX_STATUS_PENDING, state.qqOutbox.first { it.id == outA.id }.status)
        assertEquals(HER_QQ_OUTBOX_STATUS_UNKNOWN, state.qqOutbox.first { it.id == outB.id }.status)
        assertEquals(HER_ACTION_STATUS_SUBMITTED, state.behavior.intents.getValue(actionA.id).status)
        assertEquals(HER_ACTION_STATUS_UNKNOWN, state.behavior.intents.getValue(actionB.id).status)
        assertEquals(HerChatMessageDeliveryStatus.PENDING_SEND, state.messages.first { it.id == msgA.id }.deliveryStatus)
        assertEquals(HerChatMessageDeliveryStatus.UNKNOWN, state.messages.first { it.id == msgB.id }.deliveryStatus)
    }


    @Test
    fun `qq outbox sent completion updates action intention and visible message`() = runTest {
        val initial = bootstrap()
        val scope = initial.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        val now = System.currentTimeMillis()
        val intention = HerIntention(
            id = "intent-qq-complete",
            scopeId = scope.id,
            summary = "QQ 主动消息",
            normalizedTopicKey = "QQ 主动消息",
            status = HER_INTENTION_STATUS_ACTION_PENDING,
            linkedActionIntentId = "act-qq-complete",
            createdAt = now,
            updatedAt = now,
            revision = 1L
        )
        val action = HerActionIntent(
            id = "act-qq-complete",
            scopeId = scope.id,
            actionType = HER_ACTION_TYPE_OUTREACH_PRIVATE,
            status = HER_ACTION_STATUS_PROCESSING,
            deliveryState = HER_DELIVERY_UNKNOWN,
            sourceIntentionId = intention.id,
            targetKind = "qq_private",
            targetChannel = HER_CHANNEL_QQ_PRIVATE,
            summary = "QQ 主动消息",
            generatedContent = "QQ 主动消息",
            createdAt = now,
            updatedAt = now,
            revision = 1L,
            delivery = HerActionDeliveryRef(
                outboxId = "out-qq-complete",
                localMessageId = "msg-qq-complete",
                dispatchStartedAt = now
            )
        )
        val message = HerChatMessage(
            id = "msg-qq-complete",
            role = "assistant",
            content = "QQ 主动消息",
            source = "qq",
            scopeId = scope.id,
            deliveryStatus = HerChatMessageDeliveryStatus.SENDING_UNCONFIRMED,
            sourceActionIntentId = action.id,
            outboxId = "out-qq-complete",
            createdAt = now
        )
        val outbox = HerQqOutboxRecord(
            id = "out-qq-complete",
            idempotencyKey = "qq-complete",
            targetKind = HER_QQ_KIND_PRIVATE,
            targetId = "open-1",
            content = "QQ 主动消息",
            status = HER_QQ_OUTBOX_STATUS_SENDING,
            createdAt = now,
            updatedAt = now,
            lastAttemptAt = now,
            localMessageId = message.id,
            sourceActionIntentId = action.id
        )
        val seeded = initial.copy(
            behavior = initial.behavior.copy(intents = mapOf(action.id to action)),
            motivation = initial.motivation.copy(intentions = listOf(intention)),
            qqOutbox = listOf(outbox),
            messages = listOf(message)
        )
        val coordinator = PrologueHerStateCoordinator(FakeStorage(initial))
        var access = localAccess(coordinator)
        assertTrue(coordinator.replace(access, "seed-qq-complete", seeded) is HerStateCommitResult.Committed)
        access = localAccess(coordinator)
        val done = coordinator.completeQqOutbox(
            access, outbox.id, HER_QQ_OUTBOX_STATUS_SENT, externalMessageId = "qq-platform-id"
        )
        assertTrue("complete failed: $done", done is HerStateCommitResult.Committed)
        val state = snapshot(coordinator)
        assertEquals(HER_QQ_OUTBOX_STATUS_SENT, state.qqOutbox.single().status)
        assertEquals(HER_ACTION_STATUS_COMPLETED, state.behavior.intents.getValue(action.id).status)
        assertEquals(HER_DELIVERY_PLATFORM_ACCEPTED, state.behavior.intents.getValue(action.id).deliveryState)
        assertEquals(HER_INTENTION_STATUS_COMPLETED, state.motivation.intentions.single().status)
        val sent = state.messages.single { it.id == message.id }
        assertEquals(HerChatMessageDeliveryStatus.SENT, sent.deliveryStatus)
        assertTrue(PrologueHerMotivationEngine.isVisibleChatMessage(sent.deliveryStatus))
    }

}
