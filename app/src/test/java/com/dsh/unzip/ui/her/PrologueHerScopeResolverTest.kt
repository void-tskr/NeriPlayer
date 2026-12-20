package com.dsh.unzip.ui.her

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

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
            setOf(
                HER_ADMIN_QUARANTINE_REVIEW,
                HER_ADMIN_QUARANTINE_RESTORE,
                HER_ADMIN_MANAGE,
                HER_ADMIN_SAMPLE_REVIEW,
                HER_ADMIN_SAMPLE_CREATE
            ),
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
        val storage = FakeStorage(state)
        val coordinator = PrologueHerStateCoordinator(storage)
        val resolver = PrologueHerScopeResolver(coordinator)
        val localChannel = state.identity.channels.first { it.channelType == HER_CHANNEL_LOCAL }
        val localBinding = state.identity.bindings.first { it.channelId == localChannel.id }
        val oldAccess = (resolver.resolve(
            state.characterInstanceId,
            HER_CHANNEL_LOCAL,
            HER_LOCAL_EXTERNAL_ID
        ) as HerScopeResolution.Granted).access

        val revoke = coordinator.revokeBinding(oldAccess, localBinding.id, "test")
        assertTrue(revoke is HerStateCommitResult.Committed)

        assertTrue(resolver.validateAccess(oldAccess) is HerAccessValidation.Invalid)
        assertTrue(resolver.resolve(
            state.characterInstanceId,
            HER_CHANNEL_LOCAL,
            HER_LOCAL_EXTERNAL_ID
        ) is HerScopeResolution.Revoked)
        val update = coordinator.updateWithAccess(oldAccess, reason = "test") { s, _ -> s }
        assertTrue(update is HerStateCommitResult.AccessStale)
        assertTrue(storage.persistedState.identity.bindings.first {
            it.channelId == localChannel.id
        }.bindingStatus == HER_BINDING_REVOKED)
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
        val forgedTarget = access.copy(scopeId = "scope-forged")

        assertTrue(resolver.validateAccess(forgedGrants) is HerAccessValidation.Invalid)
        assertTrue(resolver.validateAccess(forgedVersion) is HerAccessValidation.Invalid)
        assertTrue(resolver.validateAccess(forgedEpoch) is HerAccessValidation.Invalid)
        assertTrue(resolver.validateAccess(forgedTarget) is HerAccessValidation.Invalid)
        assertTrue(
            coordinator.updateWithAccess(forgedGrants, reason = "test") { s, _ -> s }
                is HerStateCommitResult.PermissionDenied
        )
        assertTrue(
            coordinator.updateWithAccess(forgedTarget, reason = "test") { s, _ -> s }
                is HerStateCommitResult.PermissionDenied
        )
    }

    @Test
    fun `normal group scope write succeeds and persists group scope`() = runTest {
        val state = addGroup(bootstrap(), "group-openid")
        val storage = FakeStorage(state)
        val coordinator = PrologueHerStateCoordinator(storage)
        val resolver = PrologueHerScopeResolver(coordinator)
        val groupScope = state.identity.scopes.first { it.type == HER_SCOPE_TYPE_GROUP }
        val access = (resolver.resolve(
            state.characterInstanceId,
            HER_CHANNEL_QQ_GROUP,
            "group-openid"
        ) as HerScopeResolution.Granted).access
        val memory = HerMemory(content = "群记忆")

        val result = coordinator.updateWithAccess(access, reason = "test") { current, _ ->
            current.copy(memories = current.memories + memory)
        }

        assertTrue(result is HerStateCommitResult.Committed)
        val persisted = storage.persistedState.memories.first { it.id == memory.id }
        assertEquals(groupScope.id, persisted.scopeId)
    }

    @Test
    fun `private scope cannot add or delete group memory`() = runTest {
        val base = addGroup(bootstrap(), "group-openid")
        val groupScope = base.identity.scopes.first { it.type == HER_SCOPE_TYPE_GROUP }
        val groupMemory = HerMemory(content = "group memory", scopeId = groupScope.id)
        val state = base.copy(memories = base.memories + groupMemory)
        val storage = FakeStorage(state)
        val coordinator = PrologueHerStateCoordinator(storage)
        val resolver = PrologueHerScopeResolver(coordinator)
        val access = (resolver.resolve(
            state.characterInstanceId,
            HER_CHANNEL_LOCAL,
            HER_LOCAL_EXTERNAL_ID
        ) as HerScopeResolution.Granted).access

        val add = coordinator.updateWithAccess(access, reason = "test") { current, _ ->
            current.copy(memories = current.memories + HerMemory(content = "forged", scopeId = groupScope.id))
        }
        val delete = coordinator.updateWithAccess(access, reason = "test") { current, _ ->
            current.copy(memories = current.memories.filterNot { it.id == groupMemory.id })
        }

        assertTrue(add is HerStateCommitResult.PermissionDenied)
        assertTrue(delete is HerStateCommitResult.PermissionDenied)
        assertTrue(storage.persistedState.memories.any { it.id == groupMemory.id })
    }

    @Test
    fun `group scope cannot add or delete private memory`() = runTest {
        val base = addGroup(bootstrap(), "group-openid")
        val privateScope = base.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        val privateMemory = HerMemory(content = "private memory", scopeId = privateScope.id)
        val state = base.copy(memories = base.memories + privateMemory)
        val storage = FakeStorage(state)
        val coordinator = PrologueHerStateCoordinator(storage)
        val resolver = PrologueHerScopeResolver(coordinator)
        val access = (resolver.resolve(
            state.characterInstanceId,
            HER_CHANNEL_QQ_GROUP,
            "group-openid"
        ) as HerScopeResolution.Granted).access

        val add = coordinator.updateWithAccess(access, reason = "test") { current, _ ->
            current.copy(memories = current.memories + HerMemory(content = "forged", scopeId = privateScope.id))
        }
        val delete = coordinator.updateWithAccess(access, reason = "test") { current, _ ->
            current.copy(memories = current.memories.filterNot { it.id == privateMemory.id })
        }

        assertTrue(add is HerStateCommitResult.PermissionDenied)
        assertTrue(delete is HerStateCommitResult.PermissionDenied)
        assertTrue(storage.persistedState.memories.any { it.id == privateMemory.id })
    }

    @Test
    fun `cannot transfer record scope between private and group`() = runTest {
        val base = addGroup(bootstrap(), "group-openid")
        val privateScope = base.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        val groupScope = base.identity.scopes.first { it.type == HER_SCOPE_TYPE_GROUP }
        val privateMemory = HerMemory(content = "private memory", scopeId = privateScope.id)
        val groupMemory = HerMemory(content = "group memory", scopeId = groupScope.id)
        val state = base.copy(memories = base.memories + privateMemory + groupMemory)
        val storage = FakeStorage(state)
        val coordinator = PrologueHerStateCoordinator(storage)
        val resolver = PrologueHerScopeResolver(coordinator)
        val privateAccess = (resolver.resolve(
            state.characterInstanceId,
            HER_CHANNEL_LOCAL,
            HER_LOCAL_EXTERNAL_ID
        ) as HerScopeResolution.Granted).access
        val groupAccess = (resolver.resolve(
            state.characterInstanceId,
            HER_CHANNEL_QQ_GROUP,
            "group-openid"
        ) as HerScopeResolution.Granted).access

        val privateToGroup = coordinator.updateWithAccess(privateAccess, reason = "test") { current, _ ->
            current.copy(memories = current.memories.map {
                if (it.id == privateMemory.id) it.copy(scopeId = groupScope.id) else it
            })
        }
        val groupToPrivate = coordinator.updateWithAccess(groupAccess, reason = "test") { current, _ ->
            current.copy(memories = current.memories.map {
                if (it.id == groupMemory.id) it.copy(scopeId = privateScope.id) else it
            })
        }

        assertTrue(privateToGroup is HerStateCommitResult.PermissionDenied)
        assertTrue(groupToPrivate is HerStateCommitResult.PermissionDenied)
        assertEquals(privateScope.id, storage.persistedState.memories.first {
            it.id == privateMemory.id
        }.scopeId)
        assertEquals(groupScope.id, storage.persistedState.memories.first {
            it.id == groupMemory.id
        }.scopeId)
    }

    @Test
    fun `private scope cannot modify group memory`() = runTest {
        val base = addGroup(bootstrap(), "group-openid")
        val groupScope = base.identity.scopes.first { it.type == HER_SCOPE_TYPE_GROUP }
        val groupMemory = HerMemory(content = "group memory", scopeId = groupScope.id)
        val state = base.copy(memories = base.memories + groupMemory)
        val storage = FakeStorage(state)
        val coordinator = PrologueHerStateCoordinator(storage)
        val resolver = PrologueHerScopeResolver(coordinator)
        val access = (resolver.resolve(
            state.characterInstanceId,
            HER_CHANNEL_LOCAL,
            HER_LOCAL_EXTERNAL_ID
        ) as HerScopeResolution.Granted).access

        val result = coordinator.updateWithAccess(access, reason = "test") { current, _ ->
            current.copy(
                memories = current.memories.map {
                    if (it.id == groupMemory.id) it.copy(content = "changed") else it
                }
            )
        }

        assertTrue(result is HerStateCommitResult.PermissionDenied)
        assertEquals("group memory", storage.persistedState.memories.first {
            it.id == groupMemory.id
        }.content)
    }

    @Test
    fun `group scope cannot modify private memory`() = runTest {
        val base = addGroup(bootstrap(), "group-openid")
        val privateScope = base.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        val privateMemory = HerMemory(content = "private memory", scopeId = privateScope.id)
        val state = base.copy(memories = base.memories + privateMemory)
        val storage = FakeStorage(state)
        val coordinator = PrologueHerStateCoordinator(storage)
        val resolver = PrologueHerScopeResolver(coordinator)
        val access = (resolver.resolve(
            state.characterInstanceId,
            HER_CHANNEL_QQ_GROUP,
            "group-openid"
        ) as HerScopeResolution.Granted).access

        val result = coordinator.updateWithAccess(access, reason = "test") { current, _ ->
            current.copy(
                memories = current.memories.map {
                    if (it.id == privateMemory.id) it.copy(content = "changed") else it
                }
            )
        }

        assertTrue(result is HerStateCommitResult.PermissionDenied)
        assertEquals("private memory", storage.persistedState.memories.first {
            it.id == privateMemory.id
        }.content)
    }

    @Test
    fun `private scope cannot modify another channel binding`() = runTest {
        val state = addGroup(bootstrap(), "group-openid")
        val groupBinding = state.identity.bindings.first {
            it.characterInstanceId == state.characterInstanceId &&
                state.identity.channels.first { channel -> channel.id == it.channelId }
                    .channelType == HER_CHANNEL_QQ_GROUP
        }
        val storage = FakeStorage(state)
        val coordinator = PrologueHerStateCoordinator(storage)
        val resolver = PrologueHerScopeResolver(coordinator)
        val access = (resolver.resolve(
            state.characterInstanceId,
            HER_CHANNEL_LOCAL,
            HER_LOCAL_EXTERNAL_ID
        ) as HerScopeResolution.Granted).access

        val result = coordinator.updateWithAccess(access, reason = "test") { current, _ ->
            current.copy(
                identity = current.identity.copy(
                    bindings = current.identity.bindings.map {
                        if (it.id == groupBinding.id) {
                            it.copy(permissionVersion = it.permissionVersion + 1)
                        } else it
                    }
                )
            )
        }

        assertTrue(result is HerStateCommitResult.PermissionDenied)
        assertEquals(state.identity, storage.persistedState.identity)
    }

    @Test
    fun `ordinary scope write cannot change management fields`() = runTest {
        val state = bootstrap()
        val storage = FakeStorage(state)
        val coordinator = PrologueHerStateCoordinator(storage)
        val resolver = PrologueHerScopeResolver(coordinator)
        val access = (resolver.resolve(
            state.characterInstanceId,
            HER_CHANNEL_LOCAL,
            HER_LOCAL_EXTERNAL_ID
        ) as HerScopeResolution.Granted).access
        val localBinding = state.identity.bindings.first { it.channelId == access.channelId }
        val attempts: List<(HerState) -> HerState> = listOf(
            { current -> current.copy(identity = current.identity.copy(ownerUserId = "attacker")) },
            { current -> current.copy(identity = current.identity.copy(globalEpoch = current.identity.globalEpoch + 1)) },
            { current ->
                current.copy(
                    identity = current.identity.copy(
                        bindings = current.identity.bindings.map {
                            if (it.id == localBinding.id) {
                                it.copy(permissionVersion = it.permissionVersion + 1)
                            } else it
                        }
                    )
                )
            }
        )

        attempts.forEach { transform ->
            val result = coordinator.updateWithAccess(access, reason = "test") { current, _ ->
                transform(current)
            }
            assertTrue(result is HerStateCommitResult.PermissionDenied)
        }
        assertEquals(state.identity, storage.persistedState.identity)
    }

    @Test
    fun `concurrent revoke and write cannot commit stale write`() = runTest {
        val state = bootstrap()
        val storage = BlockingStorage(state)
        val coordinator = PrologueHerStateCoordinator(storage)
        val resolver = PrologueHerScopeResolver(coordinator)
        val localChannel = state.identity.channels.first { it.channelType == HER_CHANNEL_LOCAL }
        val localBinding = state.identity.bindings.first { it.channelId == localChannel.id }
        val access = (resolver.resolve(
            state.characterInstanceId,
            HER_CHANNEL_LOCAL,
            HER_LOCAL_EXTERNAL_ID
        ) as HerScopeResolution.Granted).access
        val raceMemory = HerMemory(content = "must not commit", scopeId = access.scopeId ?: "")

        val revoke = async {
            coordinator.revokeBinding(access, localBinding.id, "race test")
        }
        storage.firstSaveStarted.await()
        val write = async {
            coordinator.updateWithAccess(access, reason = "race test") { current, _ ->
                current.copy(memories = current.memories + raceMemory)
            }
        }
        yield()
        storage.releaseFirstSave.complete(Unit)

        assertTrue(revoke.await() is HerStateCommitResult.Committed)
        assertTrue(write.await() is HerStateCommitResult.AccessStale)
        assertTrue(storage.persistedState.memories.none { it.id == raceMemory.id })
        assertEquals(
            HER_BINDING_REVOKED,
            storage.persistedState.identity.bindings.first {
                it.channelId == localChannel.id
            }.bindingStatus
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
    fun `updateWithAccess commits legal scoped data and persists it`() = runTest {
        val state = bootstrap()
        val storage = FakeStorage(state)
        val coordinator = PrologueHerStateCoordinator(storage)
        val resolver = PrologueHerScopeResolver(coordinator)
        val access = (resolver.resolve(
            state.characterInstanceId,
            HER_CHANNEL_LOCAL,
            HER_LOCAL_EXTERNAL_ID
        ) as HerScopeResolution.Granted).access

        val memory = HerMemory(content = "合法私人记忆", scopeId = access.scopeId ?: "")
        val result = coordinator.updateWithAccess(access, reason = "test") { current, _ ->
            current.copy(memories = current.memories + memory)
        }

        assertTrue(result is HerStateCommitResult.Committed)
        assertTrue(storage.persistedState.memories.any { it.id == memory.id })
        assertEquals(memory.scopeId, storage.persistedState.memories.first { it.id == memory.id }.scopeId)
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
        var persistedState: HerState = initial
        override suspend fun load(): HerStateReadResult = HerStateReadResult.Success(state)
        override suspend fun save(state: HerState): Result<Unit> {
            this.persistedState = state
            this.state = state
            return Result.success(Unit)
        }
        override suspend fun backup(prefix: String): Result<Unit> = Result.success(Unit)
    }

    private class BlockingStorage(initial: HerState) : HerStateStorage {
        private var state = initial
        var persistedState: HerState = initial
        val firstSaveStarted = CompletableDeferred<Unit>()
        val releaseFirstSave = CompletableDeferred<Unit>()
        private var saveCount = 0

        override suspend fun load(): HerStateReadResult = HerStateReadResult.Success(state)

        override suspend fun save(state: HerState): Result<Unit> {
            saveCount++
            if (saveCount == 1) {
                firstSaveStarted.complete(Unit)
                releaseFirstSave.await()
            }
            this.persistedState = state
            this.state = state
            return Result.success(Unit)
        }

        override suspend fun backup(prefix: String): Result<Unit> = Result.success(Unit)
    }
}
