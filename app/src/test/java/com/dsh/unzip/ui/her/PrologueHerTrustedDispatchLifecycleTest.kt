package com.dsh.unzip.ui.her

import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import moe.ouom.neriplayer.receipt.HerDispatchTicketStore
import moe.ouom.neriplayer.receipt.HerQqTokenSource
import org.junit.Assert.*
import org.junit.Test

class PrologueHerTrustedDispatchLifecycleTest {
    private class Storage(private var state: HerState) : HerStateStorage {
        override suspend fun load(): HerStateReadResult = HerStateReadResult.Success(state)
        override suspend fun save(state: HerState): Result<Unit> { this.state = state; return Result.success(Unit) }
        override suspend fun backup(prefix: String): Result<Unit> = Result.success(Unit)
    }

    private fun baseState(): HerState = PrologueHerIdentityBootstrap.ensureLocalIdentity(
        HerState(settings = HerSettings(
            activeEnabled = true, activeIntervalMinutes = 15, activeQuietStart = 0,
            activeQuietEnd = 0, behaviorEnabled = true,
            qq = HerQQConfig(enabled = true, activeEnabled = true, appId = "app")
        ))
    )

    private suspend fun localAccess(c: PrologueHerStateCoordinator): HerAccessContext {
        val s = (c.snapshot() as HerStateReadResult.Success).state
        return (PrologueHerScopeResolver(c).resolve(
            s.characterInstanceId, HER_CHANNEL_LOCAL, HER_LOCAL_EXTERNAL_ID
        ) as HerScopeResolution.Granted).access
    }

    private fun legacyOutbox(id: String = "out-legacy") = HerQqOutboxRecord(
        id = id, idempotencyKey = id, targetKind = HER_QQ_KIND_PRIVATE,
        targetId = "target", content = "hello", localMessageId = null,
        sourceActionIntentId = null, status = HER_QQ_OUTBOX_STATUS_SENDING,
        attempts = 1, createdAt = 1000L, updatedAt = 1000L, messageSeq = 1
    )

    private suspend fun legacyCoordinator(
        store: HerDispatchTicketStore = HerDispatchTicketStore(),
        outbox: HerQqOutboxRecord = legacyOutbox()
    ): Triple<PrologueHerStateCoordinator, HerAccessContext, HerQqOutboxRecord> {
        val initial = baseState()
        val coordinator = PrologueHerStateCoordinator(Storage(initial), store)
        coordinator.load()
        val local = localAccess(coordinator)
        val seeded = initial.copy(qqOutbox = listOf(outbox))
        assertTrue(coordinator.replace(local, "seed-legacy", seeded) is HerStateCommitResult.Committed)
        return Triple(coordinator, localAccess(coordinator), outbox)
    }

    private suspend fun pairedCoordinator(): Triple<PrologueHerStateCoordinator, HerAccessContext, Pair<HerActionIntent, HerQqOutboxRecord>> {
        val initial = baseState()
        val coordinator = PrologueHerStateCoordinator(Storage(initial))
        coordinator.load()
        val resolver = PrologueHerScopeResolver(coordinator)
        val s0 = (coordinator.snapshot() as HerStateReadResult.Success).state
        val local = (resolver.resolve(s0.characterInstanceId, HER_CHANNEL_LOCAL, HER_LOCAL_EXTERNAL_ID) as HerScopeResolution.Granted).access
        val created = coordinator.createQqPairingSession(local, now = 1000L) as HerPairingCreateOutcome.Created
        val pending = coordinator.redeemQqPairing(local, created.command, externalAccountId = "open-life", now = 1001L) as HerPairingRedeemOutcome.PendingActivation
        assertTrue(coordinator.confirmQqPendingBinding(local, pending.bindingId, now = 1002L) is HerStateCommitResult.Committed)
        val paired = (coordinator.snapshot() as HerStateReadResult.Success).state
        val qq = (resolver.resolve(paired.characterInstanceId, HER_CHANNEL_QQ_PRIVATE, "open-life") as HerScopeResolution.Granted).access
        val action = HerActionIntent(
            id = "act-life", scopeId = qq.scopeId!!, actionType = HER_ACTION_TYPE_OUTREACH_PRIVATE,
            sourceIntentionId = "intent-life", targetChannel = HER_CHANNEL_QQ_PRIVATE,
            targetKind = HER_QQ_KIND_PRIVATE, targetBindingId = qq.bindingId.orEmpty(),
            generatedContent = "hello", summary = "life", topicKey = normalizeTopicKey("life"),
            createdAt = 900L, updatedAt = 900L, revision = 2L,
            deliveryState = HER_DELIVERY_SENDING, status = HER_ACTION_STATUS_PROCESSING,
            delivery = HerActionDeliveryRef(
                localMessageId = "msg-life", outboxId = "out-life",
                dispatchStartedAt = 900L, transportEligibleAt = 0L
            )
        )
        val outbox = HerQqOutboxRecord(
            id = "out-life", idempotencyKey = "out-life", targetKind = HER_QQ_KIND_PRIVATE,
            targetId = "open-life", content = "hello", localMessageId = "msg-life",
            sourceActionIntentId = action.id, status = HER_QQ_OUTBOX_STATUS_SENDING,
            attempts = 1, createdAt = 900L, updatedAt = 900L, messageSeq = 1
        )
        val message = HerChatMessage(
            id = "msg-life", role = "assistant", content = "hello", scopeId = qq.scopeId!!,
            deliveryStatus = HerChatMessageDeliveryStatus.SENDING_UNCONFIRMED,
            sourceActionIntentId = action.id, outboxId = outbox.id, createdAt = 900L
        )
        val seed = paired.copy(
            behavior = paired.behavior.copy(intents = mapOf(action.id to action)),
            qqOutbox = listOf(outbox), messages = paired.messages + message
        )
        assertTrue(coordinator.replace(local, "seed-life", seed) is HerStateCommitResult.Committed)
        return Triple(coordinator, localAccess(coordinator), action to outbox)
    }

    @Test fun `unauthorised access cannot obtain ticket or transport`() = runTest {
        val server = MockWebServer(); server.start()
        try {
            val (c, _, outbox) = legacyCoordinator()
            val bogus = HerAccessContext(
                characterInstanceId = "other", channelId = "bogus", scopeId = "bogus",
                adminCapabilities = setOf(HER_ADMIN_MANAGE)
            )
            assertNull(c.authorizeQqReceiptTicket(
                bogus, outbox.id, 1000L, "app", "secret",
                server.url("/").toString().trimEnd('/'), HerQqTokenSource { "token" }
            ))
            assertNull(c.authorizeQqReceiptTicket(
                localAccess(c), "missing", 1000L, "app", "secret",
                server.url("/").toString().trimEnd('/'), HerQqTokenSource { "token" }
            ))
            assertEquals(0, server.requestCount)
        } finally { server.close() }
    }

    @Test fun `expired and revoked tickets fail closed before transport`() = runTest {
        val server = MockWebServer(); server.start()
        try {
            var now = 1000L
            val store = HerDispatchTicketStore(clock = { now }, ttlMs = 100L)
            val (c, access, outbox) = legacyCoordinator(store)
            val baseUrl = server.url("/").toString().trimEnd('/')
            val tokenSource = HerQqTokenSource { "token" }
            val expired = c.authorizeQqReceiptTicket(access, outbox.id, now, "app", "secret", baseUrl, tokenSource)
            assertNotNull(expired)
            now = 1101L
            assertFalse(c.dispatchTrustedQq(expired!!))
            assertEquals(0, server.requestCount)

            val store2 = HerDispatchTicketStore(clock = { now })
            val (c2, access2, outbox2) = legacyCoordinator(store2)
            val revoked = c2.authorizeQqReceiptTicket(access2, outbox2.id, now, "app", "secret", baseUrl, tokenSource)
            assertNotNull(revoked)
            assertEquals(1, store2.revokePending { it.outboxId == outbox2.id })
            assertFalse(c2.dispatchTrustedQq(revoked!!))
            assertEquals(0, server.requestCount)
        } finally { server.close() }
    }

    @Test fun `outbox content target and managed action or message changes invalidate ticket`() = runTest {
        val server = MockWebServer(); server.start()
        try {
            val baseUrl = server.url("/").toString().trimEnd('/')
            val tokenSource = HerQqTokenSource { "token" }
            // Legacy outbox target/content changed after issuance.
            var (c, access, outbox) = legacyCoordinator()
            var ticket = c.authorizeQqReceiptTicket(access, outbox.id, 1000L, "app", "secret", baseUrl, tokenSource)
            assertNotNull(ticket)
            var state = (c.snapshot() as HerStateReadResult.Success).state
            assertTrue(c.replace(access, "change-target", state.copy(
                qqOutbox = state.qqOutbox.map { it.copy(targetId = "changed-target") }
            )) is HerStateCommitResult.Committed)
            assertFalse(c.dispatchTrustedQq(ticket!!))

            val fresh = legacyCoordinator()
            c = fresh.first; access = fresh.second; outbox = fresh.third
            ticket = c.authorizeQqReceiptTicket(access, outbox.id, 1000L, "app", "secret", baseUrl, tokenSource)
            assertNotNull(ticket)
            state = (c.snapshot() as HerStateReadResult.Success).state
            assertTrue(c.replace(access, "change-content", state.copy(
                qqOutbox = state.qqOutbox.map { it.copy(content = "changed-content") }
            )) is HerStateCommitResult.Committed)
            assertFalse(c.dispatchTrustedQq(ticket!!))

            // Managed action revision / message removal invalidate before transport.
            val paired = pairedCoordinator()
            val pc = paired.first; val pAccess = paired.second; val action = paired.third.first
            val pTicket = pc.authorizeQqReceiptTicket(
                pAccess, paired.third.second.id, 1000L, "app", "secret", baseUrl, tokenSource
            )
            assertNotNull(pTicket)
            val pState = (pc.snapshot() as HerStateReadResult.Success).state
            assertTrue(pc.replace(pAccess, "change-revision", pState.copy(
                behavior = pState.behavior.copy(intents = pState.behavior.intents + (
                    action.id to action.copy(revision = action.revision + 1)
                ))
            )) is HerStateCommitResult.Committed)
            assertFalse(pc.dispatchTrustedQq(pTicket!!))

            val paired2 = pairedCoordinator()
            val pc2 = paired2.first; val pAccess2 = paired2.second
            val pTicket2 = pc2.authorizeQqReceiptTicket(
                pAccess2, paired2.third.second.id, 1000L, "app", "secret", baseUrl, tokenSource
            )
            assertNotNull(pTicket2)
            val pState2 = (pc2.snapshot() as HerStateReadResult.Success).state
            assertTrue(pc2.replace(pAccess2, "remove-message", pState2.copy(
                messages = pState2.messages.filterNot { it.id == "msg-life" }
            )) is HerStateCommitResult.Committed)
            assertFalse(pc2.dispatchTrustedQq(pTicket2!!))
            assertEquals(0, server.requestCount)
        } finally { server.close() }
    }
}
