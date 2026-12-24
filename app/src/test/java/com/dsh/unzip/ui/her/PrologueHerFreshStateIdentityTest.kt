package com.dsh.unzip.ui.her

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression coverage for a brand-new installation: the authoritative state file is
 * absent, so the coordinator must bootstrap the local owner identity once, persist it,
 * and expose that exact state to status center reads.
 */
class PrologueHerFreshStateIdentityTest {

    private class DurableStorage(
        initial: HerState? = null,
        private val failSave: Boolean = false
    ) : HerStateStorage {
        var persisted: HerState? = initial
        var saveCount = 0

        override suspend fun load(): HerStateReadResult =
            persisted?.let { HerStateReadResult.Success(it) } ?: HerStateReadResult.NotFound

        override suspend fun save(state: HerState): Result<Unit> {
            saveCount++
            if (failSave) return Result.failure(IllegalStateException("injected persistence failure"))
            persisted = state
            return Result.success(Unit)
        }

        override suspend fun backup(prefix: String): Result<Unit> = Result.success(Unit)
    }

    private fun HerState.localAccess(): HerAccessContext {
        val access = localOwnerMemoryAccess()
        assertNotNull("bootstrapped local owner access must resolve", access)
        return access!!
    }

    @Test
    fun `fresh missing store bootstraps valid local identity and persists it once`() = runTest {
        val storage = DurableStorage()
        val coordinator = PrologueHerStateCoordinator(storage)

        val loaded = coordinator.load()
        assertTrue(loaded is HerStateReadResult.Success)
        val state = (loaded as HerStateReadResult.Success).state
        assertEquals(1, storage.saveCount)
        assertEquals(state, storage.persisted)

        assertTrue(state.characterInstanceId.isNotBlank())
        val owner = state.identity.ownerUserId
        assertNotNull(owner)
        assertTrue(state.identity.users.any { it.id == owner })
        val characterScopes = state.identity.scopes.filter {
            it.type == HER_SCOPE_TYPE_CHARACTER && it.characterInstanceId == state.characterInstanceId
        }
        assertEquals(1, characterScopes.size)
        val privateScopes = state.identity.scopes.filter {
            it.type == HER_SCOPE_TYPE_PRIVATE &&
                it.ownerUserId == owner &&
                it.characterInstanceId == state.characterInstanceId
        }
        assertEquals(1, privateScopes.size)
        val localChannels = state.identity.channels.filter {
            it.characterInstanceId == state.characterInstanceId &&
                it.channelType == HER_CHANNEL_LOCAL &&
                it.externalAccountId == HER_LOCAL_EXTERNAL_ID
        }
        assertEquals(1, localChannels.size)
        val activeBindings = state.identity.bindings.filter {
            it.channelId == localChannels.single().id &&
                it.scopeId == privateScopes.single().id &&
                it.userId == owner &&
                it.bindingStatus == HER_BINDING_ACTIVE
        }
        assertEquals(1, activeBindings.size)

        val access = state.localAccess()
        assertEquals(privateScopes.single().id, access.scopeId)
        assertEquals(localChannels.single().id, access.channelId)
        assertEquals(HER_BINDING_ACTIVE, access.bindingStatus)
        assertTrue(validateAccessInState(state, access) is HerAccessValidation.Valid)

        // Repeated loads and snapshots reuse the cached identity without minting another one.
        val identity = state.identity
        coordinator.load()
        val snapshotted = coordinator.snapshot() as HerStateReadResult.Success
        assertEquals(identity, snapshotted.state.identity)
        assertEquals(1, storage.saveCount)
    }

    @Test
    fun `first bootstrapped state opens role status center without access denied`() = runTest {
        val coordinator = PrologueHerStateCoordinator(DurableStorage())
        val state = (coordinator.load() as HerStateReadResult.Success).state
        val access = state.localAccess()
        val now = 1_700_000_000_000L

        val ui = buildHerStatusCenterUi(
            state = state,
            access = access,
            graph = buildHerStatusGraph(state, access, now),
            reflexEntries = emptyList(),
            now = now
        )

        assertFalse(ui.accessDenied)
        assertFalse(ui.left.accessDenied)
        assertEquals(access.scopeId, ui.scopeId)
        assertTrue(ui.memory.available)
        assertEquals(0, ui.memory.accessibleTotal)
        assertTrue(validateAccessInState(state, access) is HerAccessValidation.Valid)

        val page = buildHerStatusMemoryPage(
            state = state,
            access = access,
            query = HerStatusMemoryQuery(),
            limit = HER_STATUS_MEMORY_PAGE_SIZE,
            reflexEntries = emptyList(),
            now = now
        )
        assertFalse(page.denied)
        assertEquals(access.scopeId, page.scopeId)
        assertEquals(0, page.total)
    }

    @Test
    fun `saved local memory keeps the same identity across process restart`() = runTest {
        val storage = DurableStorage()
        val coordinator = PrologueHerStateCoordinator(storage)
        val initial = (coordinator.load() as HerStateReadResult.Success).state
        val initialAccess = initial.localAccess()
        val identity = initial.identity
        val characterId = initial.characterInstanceId

        val committed = coordinator.updateWithAccess(initialAccess, reason = "first memory") { current, _ ->
            current.copy(
                memories = current.memories + HerMemory(
                    id = "mem-first-launch",
                    content = "第一份本地记忆",
                    scopeId = initialAccess.scopeId!!,
                    sourceChannelId = initialAccess.channelId,
                    sourceConversationId = initialAccess.channelId,
                    layer = HER_MEMORY_LAYER_L2,
                    lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE
                )
            )
        }
        assertTrue(committed is HerStateCommitResult.Committed)
        assertEquals(identity, (committed as HerStateCommitResult.Committed).state.identity)
        assertEquals(2, storage.saveCount)

        // A new coordinator reading the same persisted state simulates an app restart.
        val restartedStorage = DurableStorage(initial = storage.persisted)
        val restarted = PrologueHerStateCoordinator(restartedStorage)
        val loaded = restarted.load() as HerStateReadResult.Success
        assertEquals(identity, loaded.state.identity)
        assertEquals(characterId, loaded.state.characterInstanceId)
        assertEquals(0, restartedStorage.saveCount)
        val access = loaded.state.localAccess()
        assertEquals(initialAccess.scopeId, access.scopeId)
        assertEquals(listOf("mem-first-launch"), loaded.state.memories.map { it.id })
        assertEquals("第一份本地记忆", loaded.state.memories.single().content)

        val ui = buildHerStatusCenterUi(
            loaded.state,
            access,
            buildHerStatusGraph(loaded.state, access, 1_700_000_000_000L),
            emptyList(),
            1_700_000_000_000L
        )
        assertFalse(ui.accessDenied)
        assertEquals(1, ui.memory.accessibleTotal)
        assertEquals(1, ui.left.memoryCount)
    }

    @Test
    fun `existing identified state is loaded unchanged without bootstrap write`() = runTest {
        val bootstrapped = PrologueHerIdentityBootstrap.ensureLocalIdentity(HerState())
        val scopeId = bootstrapped.localAccess().scopeId!!
        val existing = PrologueHerMotivationNormalize.normalize(bootstrapped.copy(
            persona = HerPersona(name = "已有角色"),
            memories = listOf(
                HerMemory(
                    id = "mem-existing",
                    content = "已有记忆",
                    scopeId = scopeId,
                    layer = HER_MEMORY_LAYER_L2,
                    lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE
                )
            )
        ))
        val storage = DurableStorage(initial = existing)
        val coordinator = PrologueHerStateCoordinator(storage)

        val loaded = coordinator.load() as HerStateReadResult.Success
        assertEquals(existing, loaded.state)
        assertEquals(existing.identity, loaded.state.identity)
        assertEquals(0, storage.saveCount)

        val access = loaded.state.localAccess()
        val committed = coordinator.updateWithAccess(access, reason = "append") { current, _ ->
            current.copy(memories = current.memories + HerMemory(content = "新增记忆", scopeId = scopeId))
        }
        val after = (committed as HerStateCommitResult.Committed).state
        assertEquals(existing.identity, after.identity)
        assertEquals("已有角色", after.persona.name)
        assertEquals(listOf("mem-existing"), after.memories.filter { it.id == "mem-existing" }.map { it.id })
        assertEquals(2, after.memories.size)
        assertEquals(1, storage.saveCount)
    }

    @Test
    fun `persistence failure still exposes initialized identity without re-bootstrapping in session`() = runTest {
        val storage = DurableStorage(failSave = true)
        val coordinator = PrologueHerStateCoordinator(storage)

        assertTrue(coordinator.load() is HerStateReadResult.NotFound)
        val first = (coordinator.snapshot() as HerStateReadResult.Success).state
        val second = (coordinator.snapshot() as HerStateReadResult.Success).state
        assertNotNull(first.localAccess())
        assertEquals(first.identity, second.identity)
        assertEquals(first.characterInstanceId, second.characterInstanceId)
        assertEquals(1, storage.saveCount)
        assertNull(storage.persisted)
    }

    @Test
    fun `fresh local access cannot read foreign private or group scopes`() = runTest {
        val coordinator = PrologueHerStateCoordinator(DurableStorage())
        val base = (coordinator.load() as HerStateReadResult.Success).state
        val localAccess = base.localAccess()
        val localScopeId = localAccess.scopeId!!
        assertTrue(localAccess.canReadScope(localScopeId))

        val foreignPrivate = HerScope(
            id = "foreign-private-scope",
            type = HER_SCOPE_TYPE_PRIVATE,
            characterInstanceId = base.characterInstanceId,
            ownerUserId = "foreign-owner"
        )
        val foreignGroup = HerScope(
            id = "foreign-group-scope",
            type = HER_SCOPE_TYPE_GROUP,
            characterInstanceId = base.characterInstanceId,
            externalGroupId = "foreign-group"
        )
        val state = base.copy(
            identity = base.identity.copy(
                scopes = base.identity.scopes + foreignPrivate + foreignGroup
            ),
            memories = listOf(
                HerMemory(id = "local-mem", content = "本地记忆", scopeId = localScopeId, lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE),
                HerMemory(id = "foreign-private-mem", content = "外部私聊秘密", scopeId = foreignPrivate.id, lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE),
                HerMemory(id = "foreign-group-mem", content = "群聊秘密", scopeId = foreignGroup.id, lifecycle = HER_MEMORY_LIFECYCLE_ACTIVE)
            )
        )
        val resolved = state.localAccess()
        assertEquals(localScopeId, resolved.scopeId)
        assertFalse(resolved.canReadScope(foreignPrivate.id))
        assertFalse(resolved.canReadScope(foreignGroup.id))
        assertTrue(validateAccessInState(state, resolved) is HerAccessValidation.Valid)
        assertTrue(validateAccessInState(state, resolved.copy(scopeId = foreignPrivate.id)) is HerAccessValidation.Invalid)

        val page = buildHerStatusMemoryPage(
            state = state,
            access = resolved,
            query = HerStatusMemoryQuery(),
            limit = HER_STATUS_MEMORY_PAGE_SIZE,
            reflexEntries = emptyList(),
            now = 1_700_000_000_000L
        )
        assertFalse(page.denied)
        assertEquals(listOf("local-mem"), page.items.map { it.id })
        assertEquals(1, page.total)
    }
}
