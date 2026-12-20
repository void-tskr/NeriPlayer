package com.dsh.unzip.ui.her

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PrologueHerQqServiceHandlerTest {
    @Test
    fun `service ingress persists receipt and seq before handing off to the queue`() = runTest {
        val coordinator = PrologueHerStateCoordinator(FakeStorage(bootstrap()))
        val access = localAccess(coordinator)
        val receipt = coordinator.recordQqGatewaySession(
            access, HerQqGatewaySession("session", "wss://resume", 20L)
        )
        assertTrue(receipt is HerStateCommitResult.Committed)
        val queued = ArrayList<HerQqInboxReceipt>()
        val message = QqIncomingMessage("event-1", "open-1", "hello", "msg-1", seq = 21L)

        assertTrue(admitQqPrivateIncoming(coordinator, access, message) { queued += it })
        assertTrue(admitQqPrivateIncoming(coordinator, access, message) { queued += it })

        val state = snapshot(coordinator)
        assertEquals(1, state.qqInbox.size)
        assertEquals(1, queued.size)
        assertEquals(21L, state.qqGatewaySession?.lastSeq)
        assertEquals("event-1", queued.single().eventId)
    }

    @Test
    fun `oversized service ingress advances seq but never hands off to a worker`() = runTest {
        val coordinator = PrologueHerStateCoordinator(FakeStorage(bootstrap()))
        val access = localAccess(coordinator)
        assertTrue(coordinator.recordQqGatewaySession(
            access, HerQqGatewaySession("session", "wss://resume", 30L)
        ) is HerStateCommitResult.Committed)
        val queued = ArrayList<HerQqInboxReceipt>()
        val message = QqIncomingMessage(
            eventId = "event-huge",
            openId = "open-1",
            content = "x".repeat(HER_QQ_INBOX_CONTENT_MAX_CHARS + 1),
            msgId = "msg-huge",
            seq = 31L
        )

        assertTrue(admitQqPrivateIncoming(coordinator, access, message) { queued += it })

        assertTrue(queued.isEmpty())
        assertEquals(31L, snapshot(coordinator).qqGatewaySession?.lastSeq)
        assertEquals(HER_QQ_INBOX_STATUS_FAILED, snapshot(coordinator).qqInbox.single().status)
    }

    @Test
    fun `group service ingress uses group conversation key and does not enqueue failed admission`() = runTest {
        val coordinator = PrologueHerStateCoordinator(FakeStorage(bootstrap()))
        val access = localAccess(coordinator)
        val queued = ArrayList<HerQqInboxReceipt>()
        val admitted = QqGroupIncomingMessage("event-g", "g-1", "m-1", "hello", "m-3", atMe = true, seq = 42L)
        assertTrue(admitQqGroupIncoming(coordinator, access, admitted) { queued += it })
        assertTrue(admitQqGroupIncoming(coordinator, access, admitted) { queued += it })

        assertEquals(1, queued.size)
        assertEquals("group:g-1", queued.single().conversationKey)
        assertEquals("event-g", queued.single().eventId)
    }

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
        override suspend fun load(): HerStateReadResult = HerStateReadResult.Success(savedState ?: initial)
        override suspend fun backup(prefix: String): Result<Unit> = Result.success(Unit)
        override suspend fun save(state: HerState): Result<Unit> {
            savedState = state
            return Result.success(Unit)
        }
    }

    @Test
    fun `retry scan targets nextAttemptAt and stale SENDING time`() {
        val now = 1_000_000L
        val retry = HerQqOutboxRecord(
            id = "retry",
            idempotencyKey = "retry",
            targetKind = HER_QQ_KIND_PRIVATE,
            targetId = "open",
            content = "x",
            status = HER_QQ_OUTBOX_STATUS_RETRYABLE,
            nextAttemptAt = now + 30_000L
        )
        val sending = HerQqOutboxRecord(
            id = "sending",
            idempotencyKey = "sending",
            targetKind = HER_QQ_KIND_PRIVATE,
            targetId = "open",
            content = "x",
            status = HER_QQ_OUTBOX_STATUS_SENDING,
            lastAttemptAt = now - 100_000L
        )

        assertEquals(
            30_000L,
            nextQqReliabilityScanDelayMs(
                HerState(qqOutbox = listOf(retry)),
                emptySet(),
                emptySet(),
                now
            )
        )
        assertEquals(
            HER_QQ_OUTBOX_SENDING_STALE_MS - 100_000L,
            nextQqReliabilityScanDelayMs(
                HerState(qqOutbox = listOf(sending)),
                emptySet(),
                emptySet(),
                now
            )
        )
        assertTrue(
            nextQqReliabilityScanDelayMs(
                HerState(qqInbox = listOf(
                    HerQqInboxReceipt(
                        eventId = "queued",
                        msgId = "m",
                        kind = HER_QQ_KIND_PRIVATE,
                        conversationKey = "private:open",
                        senderOpenId = "open",
                        content = "x",
                        status = HER_QQ_INBOX_STATUS_RECEIVED
                    )
                )),
                setOf("queued"),
                emptySet(),
                now
            ) == null
        )
    }

    @Test
    fun `group pref cleanup removes stale last markers and old daily counters`() {
        val today = "2026-12-20"
        val now = 10_000_000_000L
        val keys = setOf(
            "group_count_a_2026-12-19",
            "group_count_b_$today",
            "group_last_old",
            "group_last_new",
            "unrelated"
        )
        val values = mapOf(
            "group_last_old" to (now - HER_QQ_GROUP_LAST_TTL_MS - 1L),
            "group_last_new" to (now - HER_QQ_GROUP_LAST_TTL_MS + 1L)
        )

        val stale = groupRateKeysToRemove(keys, values, now, today)

        assertEquals(setOf("group_count_a_2026-12-19", "group_last_old"), stale)
    }
}
