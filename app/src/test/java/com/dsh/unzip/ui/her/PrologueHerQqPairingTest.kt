package com.dsh.unzip.ui.her

import com.google.gson.GsonBuilder
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    private fun bootstrap(ownerOpenId: String = ""): HerState =
        PrologueHerIdentityBootstrap.ensureLocalIdentity(
            HerState(settings = HerSettings(qq = HerQQConfig(ownerOpenId = ownerOpenId)))
        )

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
    fun `wrong secret locks session expiry rejects and creation is rate limited`() = runTest {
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

        // Separate storage for expiry and creation-rate-limit checks.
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

        val third = PrologueHerStateCoordinator(FakeStorage(bootstrap()))
        val thirdLocal = localAccess(third)
        val base = 30_000L
        repeat(3) { index ->
            assertTrue(third.createQqPairingSession(thirdLocal, now = base + index) is HerPairingCreateOutcome.Created)
        }
        val openLimit = third.createQqPairingSession(thirdLocal, now = base + 10L)
        assertEquals("rate_limited:open_sessions", (openLimit as HerPairingCreateOutcome.Rejected).reason)
        val later = base + HER_PAIRING_TTL_MS + 100L
        // Old open sessions expire; three old creations still count in the hour.
        assertTrue(third.createQqPairingSession(thirdLocal, now = later) is HerPairingCreateOutcome.Created)
        assertTrue(third.createQqPairingSession(thirdLocal, now = later + 1L) is HerPairingCreateOutcome.Created)
        val creationLimit = third.createQqPairingSession(thirdLocal, now = later + 2L)
        assertEquals("rate_limited:creation", (creationLimit as HerPairingCreateOutcome.Rejected).reason)
        // No session token alone can create a binding.
        val tokenOnly = third.redeemQqPairing(
            thirdLocal, "PAIR ${expiring.session.sessionToken}", "qq-expired", now = later + 3L
        )
        assertTrue(tokenOnly is HerPairingRedeemOutcome.Rejected)
        assertTrue(third.snapshot() is HerStateReadResult.Success)
        assertTrue(PrologueHerScopeResolver(third).resolve(
            snapshot(third).characterInstanceId, HER_CHANNEL_QQ_PRIVATE, "qq-expired"
        ) is HerScopeResolution.Unbound)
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
        val seeded = base.copy(identity = base.identity.copy(
            channels = base.identity.channels + channel,
            bindings = base.identity.bindings + binding
        ))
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
