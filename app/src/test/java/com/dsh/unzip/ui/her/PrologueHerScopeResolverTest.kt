package com.dsh.unzip.ui.her

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class PrologueHerScopeResolverTest {
    @Test
    fun `local owner resolves active private scope and local admin capabilities`() = runTest {
        val state = bootstrap()
        val coordinator = coordinator(state)
        val resolver = PrologueHerScopeResolver(coordinator)
        val localChannel = state.identity.channels.first { it.channelType == HER_CHANNEL_LOCAL }
        val privateScope = state.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }

        val resolution = resolver.resolve(
            state.characterInstanceId,
            HER_CHANNEL_LOCAL,
            HER_LOCAL_EXTERNAL_ID
        ) as HerScopeResolution.Granted
        val access = resolution.access

        assertEquals(localChannel.id, access.channelId)
        assertEquals(privateScope.id, access.scopeId)
        assertEquals(state.identity.ownerUserId, access.userId)
        assertTrue(resolver.canRead(access, privateScope.id))
        assertTrue(resolver.canWrite(access, privateScope.id))
        assertTrue(resolver.canRead(access, state.identity.scopes.first {
            it.type == HER_SCOPE_TYPE_CHARACTER
        }.id))
        assertEquals(
            setOf(HER_ADMIN_QUARANTINE_REVIEW, HER_ADMIN_QUARANTINE_RESTORE),
            access.adminCapabilities
        )
        assertTrue(resolver.validateAccess(access) is HerAccessValidation.Valid)
    }

    @Test
    fun `verified qq private binding shares owner private scope`() = runTest {
        val state = addVerifiedQq(bootstrap(), "openid-owner")
        val coordinator = coordinator(state)
        val resolver = PrologueHerScopeResolver(coordinator)
        val privateScope = state.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }

        val access = (resolver.resolve(
            state.characterInstanceId,
            HER_CHANNEL_QQ_PRIVATE,
            "openid-owner"
        ) as HerScopeResolution.Granted).access

        assertEquals(privateScope.id, access.scopeId)
        assertTrue(resolver.canRead(access, privateScope.id))
        assertTrue(resolver.canWrite(access, privateScope.id))
        assertFalse(HER_ADMIN_QUARANTINE_REVIEW in access.adminCapabilities)
    }

    @Test
    fun `legacy owner openid is pending and cannot access private scope`() = runTest {
        val state = PrologueHerIdentityBootstrap.ensureLocalIdentity(
            HerState(settings = HerSettings(qq = HerQQConfig(ownerOpenId = "legacy-openid")))
        )
        val coordinator = coordinator(state)
        val resolver = PrologueHerScopeResolver(coordinator)

        val resolution = resolver.resolve(
            state.characterInstanceId,
            HER_CHANNEL_QQ_PRIVATE,
            "legacy-openid"
        )

        assertTrue(resolution is HerScopeResolution.PendingVerification)
        assertTrue(state.identity.bindings.any {
            it.bindingStatus == HER_BINDING_LEGACY_PENDING
        })
        assertTrue(state.identity.bindings.none {
            it.bindingStatus == HER_BINDING_ACTIVE &&
                state.identity.channels.first { channel -> channel.id == it.channelId }
                    .channelType == HER_CHANNEL_QQ_PRIVATE
        })
    }

    @Test
    fun `unbound qq user is denied private access`() = runTest {
        val state = bootstrap()
        val coordinator = coordinator(state)
        val resolver = PrologueHerScopeResolver(coordinator)

        val resolution = resolver.resolve(
            state.characterInstanceId,
            HER_CHANNEL_QQ_PRIVATE,
            "unknown-openid"
        )

        assertTrue(resolution is HerScopeResolution.Unbound)
    }

    @Test
    fun `group scope never gets private grants`() = runTest {
        val state = addGroup(bootstrap(), "group-openid")
        val coordinator = coordinator(state)
        val resolver = PrologueHerScopeResolver(coordinator)
        val privateScope = state.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        val groupScope = state.identity.scopes.first { it.type == HER_SCOPE_TYPE_GROUP }

        val access = (resolver.resolve(
            state.characterInstanceId,
            HER_CHANNEL_QQ_GROUP,
            "group-openid"
        ) as HerScopeResolution.Granted).access

        assertEquals(groupScope.id, access.scopeId)
        assertTrue(resolver.canRead(access, groupScope.id))
        assertTrue(resolver.canWrite(access, groupScope.id))
        assertFalse(resolver.canRead(access, privateScope.id))
        assertFalse(resolver.canWrite(access, privateScope.id))
        assertTrue(access.adminCapabilities.isEmpty())
    }

    @Test
    fun `revoked binding invalidates old access and update is rejected`() = runTest {
        val state = bootstrap()
        val coordinator = coordinator(state)
        val resolver = PrologueHerScopeResolver(coordinator)
        val localChannel = state.identity.channels.first { it.channelType == HER_CHANNEL_LOCAL }
        val oldAccess = (resolver.resolve(
            state.characterInstanceId,
            HER_CHANNEL_LOCAL,
            HER_LOCAL_EXTERNAL_ID
        ) as HerScopeResolution.Granted).access

        val revoke = coordinator.update("revoke") { latest ->
            latest.copy(
                identity = latest.identity.copy(
                    bindings = latest.identity.bindings.map { binding ->
                        if (binding.channelId == localChannel.id) {
                            binding.copy(
                                bindingStatus = HER_BINDING_REVOKED,
                                permissionVersion = binding.permissionVersion + 1,
                                revokedAt = System.currentTimeMillis(),
                                revokeReason = "test"
                            )
                        } else binding
                    }
                )
            )
        }
        assertTrue(revoke is HerStateCommitResult.Committed)

        assertTrue(resolver.validateAccess(oldAccess) is HerAccessValidation.Invalid)
        assertTrue(resolver.resolve(
            state.characterInstanceId,
            HER_CHANNEL_LOCAL,
            HER_LOCAL_EXTERNAL_ID
        ) is HerScopeResolution.Revoked)
        val update = coordinator.updateWithAccess(oldAccess, reason = "test") { s, _ -> s }
        assertTrue(update is HerStateCommitResult.AccessStale)
    }

    @Test
    fun `forged grants and versions cannot pass validation`() = runTest {
        val state = bootstrap()
        val coordinator = coordinator(state)
        val resolver = PrologueHerScopeResolver(coordinator)
        val access = (resolver.resolve(
            state.characterInstanceId,
            HER_CHANNEL_LOCAL,
            HER_LOCAL_EXTERNAL_ID
        ) as HerScopeResolution.Granted).access

        val forgedGrants = access.copy(
            grants = access.grants + HerScopeGrant("fake", setOf(HER_SCOPE_CAPABILITY_READ))
        )
        val forgedVersion = access.copy(bindingPermissionVersion = access.bindingPermissionVersion + 1)
        val forgedEpoch = access.copy(globalEpoch = access.globalEpoch + 1)

        assertTrue(resolver.validateAccess(forgedGrants) is HerAccessValidation.Invalid)
        assertTrue(resolver.validateAccess(forgedVersion) is HerAccessValidation.Invalid)
        assertTrue(resolver.validateAccess(forgedEpoch) is HerAccessValidation.Invalid)
        assertTrue(
            coordinator.updateWithAccess(forgedGrants, reason = "test") { s, _ -> s }
                is HerStateCommitResult.PermissionDenied
        )
    }

    @Test
    fun `conversation must belong to the access channel`() = runTest {
        val base = bootstrap()
        val localChannel = base.identity.channels.first { it.channelType == HER_CHANNEL_LOCAL }
        val privateScope = base.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        val state = base.copy(
            messages = listOf(
                HerChatMessage(
                    scopeId = privateScope.id,
                    channelId = localChannel.id,
                    conversationId = "conv-1"
                )
            )
        )
        val coordinator = coordinator(state)
        val resolver = PrologueHerScopeResolver(coordinator)
        val access = (resolver.resolve(
            state.characterInstanceId,
            HER_CHANNEL_LOCAL,
            HER_LOCAL_EXTERNAL_ID
        ) as HerScopeResolution.Granted).access

        assertTrue(resolver.validateAccess(access.copy(conversationId = "conv-1")) is HerAccessValidation.Valid)
        assertTrue(resolver.validateAccess(access.copy(conversationId = "conv-other")) is HerAccessValidation.Invalid)
    }

    @Test
    fun `updateWithAccess commits only valid access`() = runTest {
        val state = bootstrap()
        val coordinator = coordinator(state)
        val resolver = PrologueHerScopeResolver(coordinator)
        val access = (resolver.resolve(
            state.characterInstanceId,
            HER_CHANNEL_LOCAL,
            HER_LOCAL_EXTERNAL_ID
        ) as HerScopeResolution.Granted).access

        val result = coordinator.updateWithAccess(access, reason = "test") { current, _ ->
            current.copy(persona = current.persona.copy(name = "新名字"))
        }

        assertTrue(result is HerStateCommitResult.Committed)
        assertEquals("新名字", (result as HerStateCommitResult.Committed).state.persona.name)
        assertTrue(result.revision > state.stateRevision)
    }

    private fun bootstrap(): HerState = PrologueHerIdentityBootstrap.ensureLocalIdentity(HerState())

    private fun addVerifiedQq(state: HerState, openId: String): HerState {
        val privateScope = state.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        val channel = HerChannel(
            characterInstanceId = state.characterInstanceId,
            channelType = HER_CHANNEL_QQ_PRIVATE,
            externalAccountId = openId
        )
        val binding = HerChannelBinding(
            channelId = channel.id,
            characterInstanceId = state.characterInstanceId,
            scopeId = privateScope.id,
            userId = state.identity.ownerUserId,
            bindingStatus = HER_BINDING_ACTIVE,
            verificationMethod = "pairing_code+local_owner_confirmation",
            codeVerifiedAt = 1L,
            verifiedAt = 1L,
            verifiedBy = "local_owner",
            permissionVersion = 1L
        )
        return state.copy(
            identity = state.identity.copy(
                channels = state.identity.channels + channel,
                bindings = state.identity.bindings + binding
            )
        )
    }

    private fun addGroup(state: HerState, groupId: String): HerState {
        val groupScope = HerScope(
            type = HER_SCOPE_TYPE_GROUP,
            characterInstanceId = state.characterInstanceId,
            externalGroupId = groupId
        )
        val channel = HerChannel(
            characterInstanceId = state.characterInstanceId,
            channelType = HER_CHANNEL_QQ_GROUP,
            externalAccountId = groupId
        )
        val binding = HerChannelBinding(
            channelId = channel.id,
            characterInstanceId = state.characterInstanceId,
            scopeId = groupScope.id,
            userId = null,
            bindingStatus = HER_BINDING_ACTIVE,
            verificationMethod = "group_whitelist",
            verifiedAt = 1L,
            verifiedBy = "local_owner",
            permissionVersion = 1L
        )
        return state.copy(
            identity = state.identity.copy(
                scopes = state.identity.scopes + groupScope,
                channels = state.identity.channels + channel,
                bindings = state.identity.bindings + binding
            )
        )
    }

    private fun coordinator(state: HerState): PrologueHerStateCoordinator =
        PrologueHerStateCoordinator(FakeStorage(state))

    private class FakeStorage(initial: HerState) : HerStateStorage {
        private var state = initial
        override suspend fun load(): HerStateReadResult = HerStateReadResult.Success(state)
        override suspend fun save(state: HerState): Result<Unit> {
            this.state = state
            return Result.success(Unit)
        }
        override suspend fun backup(prefix: String): Result<Unit> = Result.success(Unit)
    }
}
