package com.dsh.unzip.ui.her

import com.google.gson.Gson
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrologueHerQuarantineManagerTest {
    private val gson = Gson()

    @Test
    fun `owner restores a local quarantined message into private scope`() = runTest {
        val state = quarantinedLocalMessage()
        val storage = FakeStorage(state)
        val coordinator = PrologueHerStateCoordinator(storage)
        val manager = PrologueHerQuarantineManager(coordinator)
        val access = localAccess(coordinator)
        val record = state.quarantine.single()
        val privateScope = state.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }

        val result = manager.restore(access, record.id, privateScope.id, "reviewed")

        assertTrue(result is HerStateCommitResult.Committed)
        val saved = storage.savedState as HerState
        assertTrue(saved.messages.any { it.id == "msg-quarantine" })
        assertTrue(saved.quarantine.single().originalJson.isBlank())
        assertEquals(HER_QUARANTINE_STATUS_RESTORED, saved.quarantine.single().status)
    }

    @Test
    fun `legacy qq message cannot be restored to private in stage 3a`() = runTest {
        val local = quarantinedLocalMessage()
        val qqChannel = local.identity.channels.first { it.channelType == HER_CHANNEL_QQ_PRIVATE }
        val privateScope = local.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        val message = HerChatMessage(
            id = "msg-quarantine",
            role = "user",
            content = "QQ",
            channelId = qqChannel.id,
            conversationId = "qq-conv",
            scopeId = privateScope.id,
            source = "qq"
        )
        val record = local.quarantine.single().copy(
            kind = HER_QUARANTINE_KIND_LEGACY_QQ,
            originalJson = gson.toJson(message),
            originalJsonBytes = gson.toJson(message).toByteArray(Charsets.UTF_8).size.toLong(),
            originalJsonSha256 = sha256Hex(gson.toJson(message).toByteArray(Charsets.UTF_8))
        )
        val state = local.copy(quarantine = listOf(record))
        val storage = FakeStorage(state)
        val coordinator = PrologueHerStateCoordinator(storage)
        val manager = PrologueHerQuarantineManager(coordinator)

        val result = manager.restore(localAccess(coordinator), record.id, privateScope.id, "try")

        assertTrue(result is HerStateCommitResult.PermissionDenied)
    }

    @Test
    fun `owner exports a recovery target with byte digest`() = runTest {
        val state = quarantinedLocalMessage()
        val coordinator = PrologueHerStateCoordinator(FakeStorage(state))
        val manager = PrologueHerQuarantineManager(coordinator)
        val record = state.quarantine.single()

        val exported = manager.exportRecoveryTarget(
            localAccess(coordinator),
            record.originalType,
            record.originalId
        )

        assertTrue(exported != null)
        assertTrue(exported!!.contains("待恢复"))
        assertTrue(exported.contains(record.originalJsonSha256))
    }

    @Test
    fun `access without review capability cannot list quarantine`() = runTest {
        val state = quarantinedLocalMessage()
        val coordinator = PrologueHerStateCoordinator(FakeStorage(state))
        val access = localAccess(coordinator).copy(adminCapabilities = emptySet())

        val records = PrologueHerQuarantineManager(coordinator).list(access)

        assertEquals(null, records)
    }

    @Test
    fun `purge removes original bytes and keeps tombstone`() = runTest {
        val state = quarantinedLocalMessage()
        val storage = FakeStorage(state)
        val coordinator = PrologueHerStateCoordinator(storage)
        val manager = PrologueHerQuarantineManager(coordinator)
        val record = state.quarantine.single()

        val result = manager.purge(localAccess(coordinator), record.id, "owner purge")

        assertTrue(result is HerStateCommitResult.Committed)
        val purged = (storage.savedState as HerState).quarantine.single()
        assertEquals(HER_QUARANTINE_STATUS_PURGED, purged.status)
        assertTrue(purged.originalJson.isEmpty())
        assertFalse((storage.savedState as HerState).messages.any { it.id == record.originalId })
    }

    private suspend fun localAccess(coordinator: PrologueHerStateCoordinator): HerAccessContext {
        val state = (coordinator.snapshot() as HerStateReadResult.Success).state
        return (PrologueHerScopeResolver(coordinator).resolve(
            state.characterInstanceId,
            HER_CHANNEL_LOCAL,
            HER_LOCAL_EXTERNAL_ID
        ) as HerScopeResolution.Granted).access
    }

    private fun quarantinedLocalMessage(): HerState {
        val state = PrologueHerIdentityBootstrap.ensureLocalIdentity(
            HerState(settings = HerSettings(qq = HerQQConfig(ownerOpenId = "qq-owner")))
        )
        val channel = state.identity.channels.first { it.channelType == HER_CHANNEL_LOCAL }
        val scope = state.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        val message = HerChatMessage(
            id = "msg-quarantine",
            role = "user",
            content = "待恢复",
            channelId = channel.id,
            conversationId = "local-conv",
            scopeId = scope.id,
            source = "local"
        )
        val json = gson.toJson(message)
        val record = HerQuarantineRecord(
            kind = HER_QUARANTINE_KIND_LEGACY,
            originalType = "message",
            originalId = message.id,
            originalJson = json,
            preview = message.content,
            originalScopeId = scope.id,
            originalSourceChannelId = channel.id,
            originalSourceConversationId = message.conversationId,
            reason = "legacy_message",
            provenanceStatus = HER_PROVENANCE_QUARANTINED,
            characterInstanceId = state.characterInstanceId
        )
        return state.copy(quarantine = listOf(record))
    }

    private class FakeStorage(private val initial: HerState) : HerStateStorage {
        var savedState: HerState? = null

        override suspend fun load(): HerStateReadResult =
            HerStateReadResult.Success(savedState ?: initial)

        override suspend fun backup(prefix: String): Result<Unit> = Result.success(Unit)

        override suspend fun save(state: HerState): Result<Unit> {
            savedState = state
            return Result.success(Unit)
        }
    }
}
