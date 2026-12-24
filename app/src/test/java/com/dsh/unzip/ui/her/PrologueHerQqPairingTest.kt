package com.dsh.unzip.ui.her

import com.google.gson.GsonBuilder
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PrologueHerQqPairingTest {
    private val gson = GsonBuilder().disableHtmlEscaping().create()

    private class FakeStorage(initial: HerState) : HerStateStorage {
        private var state = initial
        var persistedState: HerState = initial
        override suspend fun load(): HerStateReadResult = HerStateReadResult.Success(state)
        override suspend fun save(state: HerState): Result<Unit> {
            persistedState = state
            this.state = state
            return Result.success(Unit)
        }
        override suspend fun backup(prefix: String): Result<Unit> = Result.success(Unit)
    }

    private suspend fun snapshot(coordinator: PrologueHerStateCoordinator): HerState =
        (coordinator.snapshot() as HerStateReadResult.Success).state

    private suspend fun localAccess(coordinator: PrologueHerStateCoordinator): HerAccessContext {
        val state = snapshot(coordinator)
        return (PrologueHerScopeResolver(coordinator).resolve(
            state.characterInstanceId,
            HER_CHANNEL_LOCAL,
            HER_LOCAL_EXTERNAL_ID
        ) as HerScopeResolution.Granted).access
    }

    private class FailingStorage(initial: HerState) : HerStateStorage {
        private var state = initial
        var persistedState: HerState = initial
        var failNextSave = false
        override suspend fun load(): HerStateReadResult = HerStateReadResult.Success(state)
        override suspend fun save(state: HerState): Result<Unit> {
            if (failNextSave) {
                failNextSave = false
                return Result.failure(IllegalStateException("disk full"))
            }
            persistedState = state
            this.state = state
            return Result.success(Unit)
        }
        override suspend fun backup(prefix: String): Result<Unit> = Result.success(Unit)
    }

    private fun bootstrap(ownerOpenId: String = ""): HerState =
        PrologueHerIdentityBootstrap.ensureLocalIdentity(
            HerState(settings = HerSettings(qq = HerQQConfig(ownerOpenId = ownerOpenId)))
        )

    private fun makeSession(
        base: HerState,
        id: String,
        status: String = HER_PAIRING_SESSION_OPEN,
        createdAt: Long,
        expiresAt: Long,
        attempts: Int = 0,
        maxAttempts: Int = 5,
        lockedAt: Long? = null
    ): HerBindingSession {
        val ownerId = base.identity.ownerUserId!!
        val privateScope = base.identity.scopes.single { it.type == HER_SCOPE_TYPE_PRIVATE }
        return HerBindingSession(
            id = id,
            sessionToken = "session-token-$id",
            codeHash = PrologueHerQqPairing.hashSecret("seed-secret-$id-1234567890"),
            status = status,
            characterInstanceId = base.characterInstanceId,
            targetScopeId = privateScope.id,
            ownerUserId = ownerId,
            expiresAt = expiresAt,
            attempts = attempts,
            maxAttempts = maxAttempts,
            lockedAt = lockedAt,
            createdAt = createdAt
        )
    }

    @Test
    fun `pairing command from QQ creates pending binding and local confirmation activates private access`() = runTest {
        val storage = FakeStorage(bootstrap())
        val coordinator = PrologueHerStateCoordinator(storage)
        val resolver = PrologueHerScopeResolver(coordinator)
        val local = localAccess(coordinator)

        val created = coordinator.createQqPairingSession(local, now = 1_000L) as HerPairingCreateOutcome.Created
        assertEquals("PAIR ${created.session.sessionToken} ${created.secretCode}", created.command)
        assertEquals(HER_PAIRING_SESSION_OPEN, created.session.status)
        assertTrue(created.session.codeHash.startsWith("hmac-sha256:"))
        assertFalse(created.session.codeHash.contains(created.secretCode))
        val storedJson = gson.toJson(snapshot(coordinator))
        assertFalse("plaintext secret must not be persisted", storedJson.contains(created.secretCode))
        assertTrue(storedJson.contains(created.session.codeHash))

        val wrongCode = "0".repeat(40).takeIf { it != created.secretCode } ?: "1".repeat(40)
        val wrong = coordinator.redeemQqPairing(
            local,
            "PAIR ${created.session.sessionToken} $wrongCode",
            externalAccountId = "qq-owner",
            now = 1_001L
        )
        assertTrue(wrong is HerPairingRedeemOutcome.Rejected)
        assertEquals("invalid_code", (wrong as HerPairingRedeemOutcome.Rejected).reason)
        assertEquals(1, snapshot(coordinator).identity.bindingSessions.single().attempts)
        assertTrue(snapshot(coordinator).identity.bindings.none {
            it.bindingStatus == HER_BINDING_PENDING_ACTIVATION
        })
        assertTrue(resolver.resolve(
            snapshot(coordinator).characterInstanceId,
            HER_CHANNEL_QQ_PRIVATE,
            "qq-owner"
        ) is HerScopeResolution.Unbound)

        val verified = coordinator.redeemQqPairing(
            local,
            created.command,
            externalAccountId = "qq-owner",
            now = 1_002L
        )
        assertTrue(verified is HerPairingRedeemOutcome.PendingActivation)
        val pending = snapshot(coordinator)
        val pendingBinding = pending.identity.bindings.single { it.bindingStatus == HER_BINDING_PENDING_ACTIVATION }
        assertEquals(HER_QQ_PAIRING_PENDING_METHOD, pendingBinding.verificationMethod)
        assertEquals(1_002L, pendingBinding.codeVerifiedAt)
        assertNull(pendingBinding.verifiedAt)
        assertEquals(HER_PAIRING_SESSION_CONSUMED, pending.identity.bindingSessions.single().status)
        assertTrue(resolver.resolve(
            pending.characterInstanceId,
            HER_CHANNEL_QQ_PRIVATE,
            "qq-owner"
        ) is HerScopeResolution.PendingActivation)
        assertTrue(pending.identity.bindingAudit.any {
            it.bindingId == pendingBinding.id && it.event == "PAIRING_VERIFIED"
        })

        val reused = coordinator.redeemQqPairing(local, created.command, "qq-owner", now = 1_003L)
        assertTrue(reused is HerPairingRedeemOutcome.Rejected)
        assertEquals("already_consumed", (reused as HerPairingRedeemOutcome.Rejected).reason)
        assertEquals(1, snapshot(coordinator).identity.bindings.count {
            it.bindingStatus == HER_BINDING_PENDING_ACTIVATION
        })

        val confirmed = coordinator.confirmQqPendingBinding(local, pendingBinding.id, now = 1_004L)
        assertTrue(confirmed is HerStateCommitResult.Committed)
        val active = snapshot(coordinator).identity.bindings.single { it.id == pendingBinding.id }
        assertEquals(HER_BINDING_ACTIVE, active.bindingStatus)
        assertEquals(HER_QQ_PAIRING_VERIFICATION_METHOD, active.verificationMethod)
        assertEquals(1_002L, active.codeVerifiedAt)
        assertEquals(1_004L, active.verifiedAt)
        assertEquals("local_owner", active.verifiedBy)
        assertTrue(active.permissionVersion > pendingBinding.permissionVersion)
        val granted = resolver.resolve(
            snapshot(coordinator).characterInstanceId,
            HER_CHANNEL_QQ_PRIVATE,
            "qq-owner"
        )
        assertTrue(granted is HerScopeResolution.Granted)
        val qqAccess = (granted as HerScopeResolution.Granted).access
        val privateScope = snapshot(coordinator).identity.scopes.single { it.type == HER_SCOPE_TYPE_PRIVATE }
        assertTrue(resolver.canRead(qqAccess, privateScope.id))
        assertTrue(resolver.canWrite(qqAccess, privateScope.id))
        assertFalse(HER_ADMIN_MANAGE in qqAccess.adminCapabilities)
        // Confirming twice cannot re-activate or mutate an active binding.
        assertEquals(pendingBinding.id, pendingBinding.id)
        val repeated = coordinator.confirmQqPendingBinding(local, pendingBinding.id, now = 1_005L)
        assertTrue(repeated is HerStateCommitResult.PermissionDenied)
        assertTrue(snapshot(coordinator).identity.bindingAudit.any {
            it.bindingId == active.id && it.event == "ACTIVATED"
        })
    }

    @Test
    fun `legacy owner binding must be re-paired from the same QQ and is reused`() = runTest {
        val initial = bootstrap(ownerOpenId = "legacy-openid")
        val coordinator = PrologueHerStateCoordinator(FakeStorage(initial))
        val resolver = PrologueHerScopeResolver(coordinator)
        val local = localAccess(coordinator)
        val legacy = initial.identity.bindings.single { it.bindingStatus == HER_BINDING_LEGACY_PENDING }
        val legacyChannel = initial.identity.channels.single { it.id == legacy.channelId }

        val created = coordinator.createQqPairingSession(local, now = 2_000L) as HerPairingCreateOutcome.Created
        assertEquals(legacy.id, created.session.targetBindingId)
        val wrongSender = coordinator.redeemQqPairing(
            local, created.command, externalAccountId = "attacker-openid", now = 2_001L
        )
        assertTrue(wrongSender is HerPairingRedeemOutcome.Rejected)
        assertEquals("target_mismatch", (wrongSender as HerPairingRedeemOutcome.Rejected).reason)
        val afterWrongSender = snapshot(coordinator)
        assertEquals(HER_BINDING_LEGACY_PENDING, afterWrongSender.identity.bindings.single { it.id == legacy.id }.bindingStatus)
        assertEquals(HER_PAIRING_SESSION_OPEN, afterWrongSender.identity.bindingSessions.single().status)
        assertTrue(afterWrongSender.identity.channels.none { it.externalAccountId == "attacker-openid" })

        val pending = coordinator.redeemQqPairing(local, created.command, "legacy-openid", now = 2_002L)
        assertTrue(pending is HerPairingRedeemOutcome.PendingActivation)
        assertEquals(legacy.id, (pending as HerPairingRedeemOutcome.PendingActivation).bindingId)
        val afterPending = snapshot(coordinator)
        assertEquals(legacyChannel.id, pending.channelId)
        assertEquals(1, afterPending.identity.bindings.count { it.channelId == legacyChannel.id })
        val pendingBinding = afterPending.identity.bindings.single { it.id == legacy.id }
        assertEquals(HER_BINDING_PENDING_ACTIVATION, pendingBinding.bindingStatus)
        assertEquals(legacy.id, pendingBinding.id)
        assertTrue(resolver.resolve(
            afterPending.characterInstanceId, HER_CHANNEL_QQ_PRIVATE, "attacker-openid"
        ) is HerScopeResolution.Unbound)
        assertTrue(resolver.resolve(
            afterPending.characterInstanceId, HER_CHANNEL_QQ_PRIVATE, "legacy-openid"
        ) is HerScopeResolution.PendingActivation)

        val confirmed = coordinator.confirmQqPendingBinding(local, legacy.id, now = 2_003L)
        assertTrue(confirmed is HerStateCommitResult.Committed)
        val final = snapshot(coordinator)
        assertEquals(1, final.identity.bindings.count { it.channelId == legacyChannel.id })
        assertEquals(HER_BINDING_ACTIVE, final.identity.bindings.single { it.id == legacy.id }.bindingStatus)
        assertTrue(resolver.resolve(
            final.characterInstanceId, HER_CHANNEL_QQ_PRIVATE, "legacy-openid"
        ) is HerScopeResolution.Granted)
        assertTrue(resolver.resolve(
            final.characterInstanceId, HER_CHANNEL_QQ_PRIVATE, "attacker-openid"
        ) is HerScopeResolution.Unbound)
    }

    @Test
    fun `wrong secret locks session and expired session cannot be redeemed`() = runTest {
        val coordinator = PrologueHerStateCoordinator(FakeStorage(bootstrap()))
        val resolver = PrologueHerScopeResolver(coordinator)
        val local = localAccess(coordinator)
        val created = coordinator.createQqPairingSession(local, now = 10_000L) as HerPairingCreateOutcome.Created
        val wrongCode = "0".repeat(40).takeIf { it != created.secretCode } ?: "1".repeat(40)
        repeat(5) { attempt ->
            val result = coordinator.redeemQqPairing(
                local,
                "PAIR ${created.session.sessionToken} $wrongCode",
                externalAccountId = "qq-locked",
                now = 10_001L + attempt
            )
            assertTrue(result is HerPairingRedeemOutcome.Rejected)
            assertEquals("invalid_code", (result as HerPairingRedeemOutcome.Rejected).reason)
        }
        val lockedSession = snapshot(coordinator).identity.bindingSessions.single()
        assertEquals(HER_PAIRING_SESSION_LOCKED, lockedSession.status)
        assertEquals(5, lockedSession.attempts)
        assertNotNull(lockedSession.lockedAt)
        assertEquals(5, snapshot(coordinator).identity.bindingAudit.count {
            it.event == "FAILED_VERIFICATION" && it.reason == "invalid_code"
        })
        val validAfterLock = coordinator.redeemQqPairing(local, created.command, "qq-locked", now = 10_100L)
        assertTrue(validAfterLock is HerPairingRedeemOutcome.Rejected)
        assertEquals("locked", (validAfterLock as HerPairingRedeemOutcome.Rejected).reason)
        assertTrue(snapshot(coordinator).identity.bindings.none {
            it.bindingStatus == HER_BINDING_ACTIVE && it.channelId in snapshot(coordinator).identity.channels
                .filter { channel -> channel.channelType == HER_CHANNEL_QQ_PRIVATE }
                .map { channel -> channel.id }
        })

        val second = PrologueHerStateCoordinator(FakeStorage(bootstrap()))
        val secondLocal = localAccess(second)
        val expiring = second.createQqPairingSession(secondLocal, now = 20_000L) as HerPairingCreateOutcome.Created
        val expired = second.redeemQqPairing(
            secondLocal, expiring.command, "qq-expired", now = 20_000L + HER_PAIRING_TTL_MS + 1L
        )
        assertTrue(expired is HerPairingRedeemOutcome.Rejected)
        assertEquals("expired", (expired as HerPairingRedeemOutcome.Rejected).reason)
        assertEquals(HER_PAIRING_SESSION_EXPIRED, snapshot(second).identity.bindingSessions.single().status)
        assertTrue(snapshot(second).identity.bindings.none {
            it.bindingStatus == HER_BINDING_ACTIVE && it.channelId in snapshot(second).identity.channels
                .filter { channel -> channel.channelType == HER_CHANNEL_QQ_PRIVATE }
                .map { channel -> channel.id }
        })
        val reopened = PrologueHerStateCoordinator(FakeStorage(snapshot(second)))
        val reopenedLocal = localAccess(reopened)
        val afterExpiry = reopened.createQqPairingSession(reopenedLocal, now = 20_000L + HER_PAIRING_TTL_MS + 2L)
        // EXPIRED session is not reissued; a new session is created unless the hourly creation limit blocks it.
        assertTrue(afterExpiry is HerPairingCreateOutcome.Created)
        assertFalse((afterExpiry as HerPairingCreateOutcome.Created).reissued)
        assertNotEquals(expiring.session.sessionToken, afterExpiry.session.sessionToken)
    }

    @Test
    fun `open session reissue preserves ttl attempts and token and invalidates old command`() = runTest {
        val storage = FakeStorage(bootstrap())
        val coordinator = PrologueHerStateCoordinator(storage)
        val local = localAccess(coordinator)
        val first = coordinator.createQqPairingSession(local, now = 1_000L) as HerPairingCreateOutcome.Created
        assertFalse(first.reissued)
        val token = first.session.sessionToken
        val expiresAt = first.session.expiresAt
        val createdAt = first.session.createdAt
        val wrongCode = "0".repeat(40).takeIf { it != first.secretCode } ?: "1".repeat(40)
        assertTrue(coordinator.redeemQqPairing(
            local, "PAIR $token $wrongCode", externalAccountId = "qq-owner", now = 1_100L
        ) is HerPairingRedeemOutcome.Rejected)
        assertEquals(1, snapshot(coordinator).identity.bindingSessions.single().attempts)

        // Simulate page/process rebuild: fresh coordinator reads the durable state.
        val recovery = PrologueHerStateCoordinator(storage)
        val recoveryLocal = localAccess(recovery)
        val recoveredState = snapshot(recovery)
        val recoveredOpen = validOpenPairingSession(recoveredState, now = 1_200L)
        assertNotNull(recoveredOpen)
        assertEquals(first.session.id, recoveredOpen!!.id)
        val reissued = recovery.createQqPairingSession(recoveryLocal, now = 1_200L) as HerPairingCreateOutcome.Created
        assertTrue(reissued.reissued)
        assertEquals(token, reissued.session.sessionToken)
        assertEquals(expiresAt, reissued.session.expiresAt)
        assertEquals(createdAt, reissued.session.createdAt)
        assertEquals(1, reissued.session.attempts)
        assertEquals(1_200L, reissued.session.lastReissuedAt)
        assertNotEquals(first.secretCode, reissued.secretCode)
        assertEquals("PAIR $token ${reissued.secretCode}", reissued.command)
        assertFalse(gson.toJson(snapshot(recovery)).contains(reissued.secretCode))
        assertFalse(gson.toJson(snapshot(recovery)).contains(first.secretCode))
        assertEquals(1, snapshot(recovery).identity.bindingSessions.size)

        val oldCode = recovery.redeemQqPairing(recoveryLocal, first.command, "qq-owner", now = 1_201L)
        assertTrue(oldCode is HerPairingRedeemOutcome.Rejected)
        assertEquals("invalid_code", (oldCode as HerPairingRedeemOutcome.Rejected).reason)
        assertEquals(2, snapshot(recovery).identity.bindingSessions.single().attempts)
        val newCode = recovery.redeemQqPairing(recoveryLocal, reissued.command, "qq-owner", now = 1_202L)
        assertTrue(newCode is HerPairingRedeemOutcome.PendingActivation)
    }

    @Test
    fun `reissue does not consume creation quota even when hourly new-session limit is reached`() = runTest {
        val base = bootstrap()
        val now = 100_000L
        val open = makeSession(base, "open-quota", createdAt = now - 4_000L, expiresAt = now + 100_000L)
        val historical = (0 until 4).map { index ->
            makeSession(
                base, "hist-$index", status = HER_PAIRING_SESSION_CONSUMED,
                createdAt = now - 10_000L - index * 1_000L, expiresAt = now + 100_000L
            )
        }
        val seeded = base.copy(identity = base.identity.copy(bindingSessions = listOf(open) + historical))
        val coordinator = PrologueHerStateCoordinator(FakeStorage(seeded))
        val local = localAccess(coordinator)

        val reissued = coordinator.createQqPairingSession(local, now = now) as HerPairingCreateOutcome.Created
        assertTrue(reissued.reissued)
        assertEquals(open.id, reissued.session.id)
        assertNotEquals(open.codeHash, reissued.session.codeHash)
        val sessions = snapshot(coordinator).identity.bindingSessions
        assertEquals(5, sessions.size)
        assertEquals(now, sessions.single { it.id == open.id }.lastReissuedAt)
        // No new session was added: the hourly quota remains consumed only by the existing five sessions.
        assertEquals(5, sessions.count { it.createdAt > now - 60L * 60L * 1000L })
    }

    @Test
    fun `expired consumed locked and cancelled sessions cannot be reissued`() = runTest {
        val base = bootstrap()
        val now = 200_000L
        val invalid = listOf(
            makeSession(base, "expired", HER_PAIRING_SESSION_EXPIRED, now - 4_000L, now - 1L),
            makeSession(base, "consumed", HER_PAIRING_SESSION_CONSUMED, now - 3_000L, now + 100_000L),
            makeSession(base, "locked", HER_PAIRING_SESSION_LOCKED, now - 2_000L, now + 100_000L, attempts = 5, lockedAt = now - 1_000L),
            makeSession(base, "cancelled", HER_PAIRING_SESSION_CANCELLED, now - 1_000L, now + 100_000L)
        )
        val seeded = base.copy(identity = base.identity.copy(bindingSessions = invalid))
        val coordinator = PrologueHerStateCoordinator(FakeStorage(seeded))
        val local = localAccess(coordinator)
        val created = coordinator.createQqPairingSession(local, now = now) as HerPairingCreateOutcome.Created
        assertFalse(created.reissued)
        assertTrue(created.session.id !in invalid.map { it.id })
        assertTrue(created.session.sessionToken !in invalid.map { it.sessionToken })
        val after = snapshot(coordinator).identity.bindingSessions
        assertEquals(5, after.size)
        invalid.forEach { old ->
            val stored = after.single { it.id == old.id }
            assertEquals(old.status, stored.status)
            assertEquals(old.codeHash, stored.codeHash)
        }
    }

    @Test
    fun `open limit and hourly creation limit remain enforced with cooldown`() = runTest {
        val base = bootstrap()
        val now = 300_000L
        val openSessions = (0 until 3).map { index ->
            makeSession(
                base, "exhausted-open-$index", createdAt = now - 5_000L,
                expiresAt = now + 1_000L * (index + 1), attempts = 5, lockedAt = now - 1_000L
            )
        }
        val openCoordinator = PrologueHerStateCoordinator(
            FakeStorage(base.copy(identity = base.identity.copy(bindingSessions = openSessions)))
        )
        val openLocal = localAccess(openCoordinator)
        val openLimited = openCoordinator.createQqPairingSession(openLocal, now = now)
        assertTrue(openLimited is HerPairingCreateOutcome.Rejected)
        assertEquals("rate_limited:open_sessions", (openLimited as HerPairingCreateOutcome.Rejected).reason)
        assertEquals(1_000L, openLimited.retryAfterMs)
        assertEquals(3, snapshot(openCoordinator).identity.bindingSessions.size)

        val historical = (0 until 5).map { index ->
            makeSession(
                base, "hourly-$index", status = HER_PAIRING_SESSION_CONSUMED,
                createdAt = if (index == 0) now - 3_500_000L else now - 1_000L * index,
                expiresAt = now + 100_000L
            )
        }
        val limitCoordinator = PrologueHerStateCoordinator(
            FakeStorage(base.copy(identity = base.identity.copy(bindingSessions = historical)))
        )
        val limitLocal = localAccess(limitCoordinator)
        val creationLimited = limitCoordinator.createQqPairingSession(limitLocal, now = now)
        assertTrue(creationLimited is HerPairingCreateOutcome.Rejected)
        assertEquals("rate_limited:creation", (creationLimited as HerPairingCreateOutcome.Rejected).reason)
        assertEquals(100_000L, creationLimited.retryAfterMs)
        assertEquals(5, snapshot(limitCoordinator).identity.bindingSessions.size)
    }

    @Test
    fun `concurrent reissue yields one credential and reissue has independent frequency limit`() = runTest {
        val coordinator = PrologueHerStateCoordinator(FakeStorage(bootstrap()))
        val local = localAccess(coordinator)
        val initial = coordinator.createQqPairingSession(local, now = 500_000L) as HerPairingCreateOutcome.Created
        val results = coroutineScope {
            List(2) { async { coordinator.createQqPairingSession(local, now = 500_100L) } }.awaitAll()
        }
        val created = results.filterIsInstance<HerPairingCreateOutcome.Created>()
        val rejected = results.filterIsInstance<HerPairingCreateOutcome.Rejected>()
        assertEquals(1, created.size)
        assertEquals(1, rejected.size)
        assertTrue(created.single().reissued)
        assertEquals("rate_limited:reissue", rejected.single().reason)
        assertEquals(3_000L, rejected.single().retryAfterMs)
        // There is exactly one current credential for the session; old command invalidated.
        assertEquals(1, snapshot(coordinator).identity.bindingSessions.size)
        assertTrue(coordinator.redeemQqPairing(local, initial.command, "qq-owner", now = 500_200L)
            is HerPairingRedeemOutcome.Rejected)
        assertTrue(coordinator.redeemQqPairing(local, created.single().command, "qq-owner", now = 500_201L)
            is HerPairingRedeemOutcome.PendingActivation)

        val second = PrologueHerStateCoordinator(FakeStorage(bootstrap()))
        val secondLocal = localAccess(second)
        assertTrue(second.createQqPairingSession(secondLocal, now = 600_000L) is HerPairingCreateOutcome.Created)
        repeat(5) { index ->
            val reissued = second.createQqPairingSession(secondLocal, now = 600_000L + index * 3_000L)
            assertTrue("reissue $index should pass", reissued is HerPairingCreateOutcome.Created)
            assertTrue((reissued as HerPairingCreateOutcome.Created).reissued)
        }
        val overLimit = second.createQqPairingSession(secondLocal, now = 615_000L)
        assertTrue(overLimit is HerPairingCreateOutcome.Rejected)
        assertEquals("rate_limited:reissue", (overLimit as HerPairingCreateOutcome.Rejected).reason)
        assertEquals(585_000L, overLimit.retryAfterMs)
    }

    @Test
    fun `persistence failure on reissue does not return a credential or damage the old one`() = runTest {
        val storage = FailingStorage(bootstrap())
        val coordinator = PrologueHerStateCoordinator(storage)
        val local = localAccess(coordinator)
        val initial = coordinator.createQqPairingSession(local, now = 700_000L) as HerPairingCreateOutcome.Created
        storage.failNextSave = true
        val failed = coordinator.createQqPairingSession(local, now = 701_000L)
        assertTrue(failed is HerPairingCreateOutcome.Rejected)
        assertEquals("persist_failed", (failed as HerPairingCreateOutcome.Rejected).reason)
        val unchanged = snapshot(coordinator)
        assertEquals(initial.session.codeHash, unchanged.identity.bindingSessions.single().codeHash)
        assertNull(unchanged.identity.bindingSessions.single().lastReissuedAt)
        val pending = coordinator.redeemQqPairing(local, initial.command, "qq-owner", now = 702_000L)
        assertTrue(pending is HerPairingRedeemOutcome.PendingActivation)
    }

    @Test
    fun `pairing failures are translated to Chinese without raw codes`() {
        val creation = herPairingFailureMessage("rate_limited:creation", 120_000L)
        assertTrue(creation.contains("创建"))
        assertTrue(creation.contains("2 分"))
        assertFalse(creation.contains("rate_limited"))
        val open = herPairingFailureMessage("rate_limited:open_sessions", 60_000L)
        assertTrue(open.contains("同时"))
        assertFalse(open.contains("rate_limited"))
        val reissue = herPairingFailureMessage("rate_limited:reissue", 3_000L)
        assertTrue(reissue.contains("重新签发"))
        assertFalse(reissue.contains("rate_limited"))
        val persist = herPairingFailureMessage("persist_failed")
        assertTrue(persist.contains("旧命令"))
        assertFalse(persist.contains("persist_failed"))
        assertTrue(herPairingFailureMessage("local_owner_required").contains("本地业主"))
    }

    @Test
    fun `channel and global failure throttles remain enforced`() = runTest {
        val badCommand = "PAIR ${"f".repeat(32)} ${"a".repeat(40)}"
        val channelCoordinator = PrologueHerStateCoordinator(FakeStorage(bootstrap()))
        val channelLocal = localAccess(channelCoordinator)
        val created = channelCoordinator.createQqPairingSession(channelLocal, now = 800_000L) as HerPairingCreateOutcome.Created
        repeat(HER_PAIRING_CHANNEL_MAX_FAILS) { index ->
            val result = channelCoordinator.redeemQqPairing(
                channelLocal, badCommand, "throttled-openid", now = 800_001L + index
            )
            assertTrue(result is HerPairingRedeemOutcome.Rejected)
        }
        val channelLocked = channelCoordinator.redeemQqPairing(
            channelLocal, created.command, "throttled-openid", now = 800_100L
        )
        assertTrue(channelLocked is HerPairingRedeemOutcome.Rejected)
        assertEquals("rate_limited", (channelLocked as HerPairingRedeemOutcome.Rejected).reason)
        // Channel lock is isolated to that QQ identity; the session itself was not consumed and another identity can pair.
        val otherIdentity = channelCoordinator.redeemQqPairing(
            channelLocal, created.command, "other-openid", now = 800_101L
        )
        assertTrue(otherIdentity is HerPairingRedeemOutcome.PendingActivation)

        val globalCoordinator = PrologueHerStateCoordinator(FakeStorage(bootstrap()))
        val globalLocal = localAccess(globalCoordinator)
        val globalCreated = globalCoordinator.createQqPairingSession(globalLocal, now = 900_000L) as HerPairingCreateOutcome.Created
        repeat(HER_PAIRING_GLOBAL_MAX_FAILS) { index ->
            val result = globalCoordinator.redeemQqPairing(
                globalLocal, badCommand, "global-openid-$index", now = 900_001L + index
            )
            assertTrue(result is HerPairingRedeemOutcome.Rejected)
        }
        val globalLocked = globalCoordinator.redeemQqPairing(
            globalLocal, globalCreated.command, "fresh-openid", now = 900_200L
        )
        assertTrue(globalLocked is HerPairingRedeemOutcome.Rejected)
        assertEquals("rate_limited", (globalLocked as HerPairingRedeemOutcome.Rejected).reason)
        assertTrue(snapshot(globalCoordinator).identity.bindingSessions.single().status == HER_PAIRING_SESSION_OPEN)
    }

    @Test
    fun `pair command parser and masked identity do not expose full openid`() {
        val token = "0123456789abcdef0123456789abcdef"
        val code = "abcdef0123456789abcdef0123456789abcdef01"
        val parsed = parseHerQqPairCommand("  pair   $token  $code  ")
        assertNotNull(parsed)
        assertEquals(token, parsed!!.sessionToken)
        assertEquals(code, parsed.secretCode)
        assertTrue(isHerQqPairCommand("PAIR $token $code"))
        assertTrue(isHerQqPairCommand("PAIR broken"))
        assertNull(parseHerQqPairCommand("PAIR $token"))
        assertNull(parseHerQqPairCommand("PAIR $token short"))
        assertNull(parseHerQqPairCommand("PAIR $token $code extra"))
        assertFalse(isHerQqPairCommand("PAIRING is not a command"))
        assertFalse(isHerQqPairCommand("hello PAIR token code"))
        val masked = maskHerOpenId("legacy-openid-12345")
        assertFalse(masked.contains("legacy-openid-12345"))
        assertTrue(masked.startsWith("lega"))
        assertTrue(masked.endsWith("2345"))
        assertFalse(maskHerOpenId("short").contains("short"))
    }

    @Test
    fun `qq private access cannot create confirm or revoke pairing or management state`() = runTest {
        // Build one verified QQ binding only as a test fixture, then check pairing APIs reject its non-owner access.
        val base = bootstrap()
        val privateScope = base.identity.scopes.single { it.type == HER_SCOPE_TYPE_PRIVATE }
        val channel = HerChannel(
            characterInstanceId = base.characterInstanceId,
            channelType = HER_CHANNEL_QQ_PRIVATE,
            externalAccountId = "existing-qq"
        )
        val binding = HerChannelBinding(
            channelId = channel.id,
            characterInstanceId = base.characterInstanceId,
            scopeId = privateScope.id,
            userId = base.identity.ownerUserId,
            bindingStatus = HER_BINDING_ACTIVE,
            verificationMethod = HER_QQ_PAIRING_VERIFICATION_METHOD,
            codeVerifiedAt = 1L,
            verifiedAt = 1L,
            verifiedBy = "local_owner",
            permissionVersion = 1L
        )
        val seeded = PrologueHerMotivationNormalize.normalize(base.copy(identity = base.identity.copy(
            channels = base.identity.channels + channel,
            bindings = base.identity.bindings + binding
        )))
        val coordinator = PrologueHerStateCoordinator(FakeStorage(seeded))
        val qqAccess = (PrologueHerScopeResolver(coordinator).resolve(
            seeded.characterInstanceId, HER_CHANNEL_QQ_PRIVATE, "existing-qq"
        ) as HerScopeResolution.Granted).access

        val create = coordinator.createQqPairingSession(qqAccess, now = 1_000L)
        assertTrue(create is HerPairingCreateOutcome.Rejected)
        val redeem = coordinator.redeemQqPairing(qqAccess, "PAIR ${"a".repeat(32)} ${"b".repeat(40)}", "existing-qq", 1_000L)
        assertTrue(redeem is HerPairingRedeemOutcome.Rejected)
        val confirm = coordinator.confirmQqPendingBinding(qqAccess, binding.id, 1_000L)
        assertTrue(confirm is HerStateCommitResult.PermissionDenied)
        val revoke = coordinator.revokeBinding(qqAccess, binding.id, "test")
        assertTrue(revoke is HerStateCommitResult.PermissionDenied)
        assertEquals(seeded, snapshot(coordinator))
    }
}
