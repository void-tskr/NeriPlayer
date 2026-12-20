package com.dsh.unzip.ui.her

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlinx.coroutines.test.runTest
import java.io.File

class PrologueHerMigrationRecoveryManagerTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val cipher = ReverseCipher()
    private val journal get() = File(temp.root, "migration.enc")
    private val journalStore by lazy { PrologueHerMigrationAuditStore(journal, File(temp.root, "migration-history"), cipher = cipher) }
    private val exclusionStore by lazy {
        PrologueHerExclusionAuditStore(File(temp.root, "migration-exclusions"), journalStore, cipher)
    }

    @Test
    fun `owner prepares exclusion against failed migration target`() = runTest {
        val state = PrologueHerIdentityBootstrap.ensureLocalIdentity(HerState())
        val channel = state.identity.channels.first { it.channelType == HER_CHANNEL_LOCAL }
        val privateScope = state.identity.scopes.first { it.type == HER_SCOPE_TYPE_PRIVATE }
        val message = HerChatMessage(
            id = "recovery-target",
            content = "需排除",
            channelId = channel.id,
            conversationId = "c",
            scopeId = privateScope.id,
            source = "local"
        )
        val withTarget = state.copy(messages = listOf(message))
        val coordinator = PrologueHerStateCoordinator(FakeStorage(withTarget))
        val manager = PrologueHerQuarantineManager(coordinator)
        val recovery = PrologueHerMigrationRecoveryManager(coordinator, journalStore, exclusionStore, manager)
        journalStore.begin("mig-failed", 3, 4, "b.enc", 1L).getOrThrow()
        journalStore.fail(journalStore.read().getOrThrow().current!!, "capacity").getOrThrow()

        val result = recovery.prepareExclusion(
            access = localAccess(coordinator),
            migrationId = "mig-failed",
            originalType = "message",
            originalId = message.id,
            reason = "capacity"
        ).getOrThrow()

        assertEquals(HER_MIGRATION_EXCLUSION_PREPARED, result.status)
        assertEquals("message:${message.id}", result.targetRecordKeys.single())
        assertEquals(1, journalStore.read().getOrThrow().exclusions.size)
        assertTrue(journalStore.read().getOrThrow().exclusions.single().exportFileSha256.isNotBlank())
    }

    private suspend fun localAccess(coordinator: PrologueHerStateCoordinator): HerAccessContext {
        val state = (coordinator.snapshot() as HerStateReadResult.Success).state
        return (PrologueHerScopeResolver(coordinator).resolve(
            state.characterInstanceId,
            HER_CHANNEL_LOCAL,
            HER_LOCAL_EXTERNAL_ID
        ) as HerScopeResolution.Granted).access
    }

    private class ReverseCipher : PrologueHerCipher {
        override fun encrypt(plain: ByteArray): ByteArray = plain.reversedArray()
        override fun decrypt(blob: ByteArray): ByteArray = blob.reversedArray()
    }

    private class FakeStorage(private val initial: HerState) : HerStateStorage {
        override suspend fun load(): HerStateReadResult = HerStateReadResult.Success(initial)
        override suspend fun backup(prefix: String): Result<Unit> = Result.success(Unit)
        override suspend fun save(state: HerState): Result<Unit> = Result.success(Unit)
    }
}
