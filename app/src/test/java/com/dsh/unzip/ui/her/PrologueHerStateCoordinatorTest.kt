package com.dsh.unzip.ui.her

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class PrologueHerStateCoordinatorTest {
    @Test
    fun `successful scoped update advances revision and persists`() = runTest {
        val storage = FakeStorage(bootstrap(3))
        val coordinator = PrologueHerStateCoordinator(storage)

        val result = coordinator.updateWithAccess(localAccess(coordinator), reason = "test", transform = addMemory("新"))

        assertTrue(result is HerStateCommitResult.Committed)
        assertEquals(4L, (result as HerStateCommitResult.Committed).revision)
        assertEquals(4L, storage.savedState?.stateRevision)
        assertEquals("新", storage.savedState?.memories?.last()?.content)
    }

    @Test
    fun `stale expected revision conflicts without writing`() = runTest {
        val storage = FakeStorage(bootstrap(5))
        val coordinator = PrologueHerStateCoordinator(storage)

        val result = coordinator.updateWithAccess(
            localAccess(coordinator),
            expectedRevision = 4L,
            reason = "test",
            transform = addMemory("不应写入")
        )

        assertTrue(result is HerStateCommitResult.Conflict)
        assertEquals(5L, (result as HerStateCommitResult.Conflict).currentRevision)
        assertEquals(null, storage.savedState)
        assertEquals(5L, coordinator.currentRevision())
    }

    @Test
    fun `old snapshot cannot overwrite newer state`() = runTest {
        val storage = FakeStorage(bootstrap(0))
        val coordinator = PrologueHerStateCoordinator(storage)
        val access = localAccess(coordinator)
        val snapshot = coordinator.snapshot() as HerStateReadResult.Success

        coordinator.updateWithAccess(access, reason = "test", transform = addMemory("先提交"))
        val stale = coordinator.updateWithAccess(
            access,
            expectedRevision = snapshot.state.stateRevision,
            reason = "test",
            transform = addMemory("旧快照")
        )

        assertTrue(stale is HerStateCommitResult.Conflict)
        assertEquals("先提交", storage.savedState?.memories?.last()?.content)
    }

    @Test
    fun `failed persistence does not advance revision`() = runTest {
        val storage = FakeStorage(bootstrap(2), failSave = true)
        val coordinator = PrologueHerStateCoordinator(storage)

        val result = coordinator.updateWithAccess(localAccess(coordinator), reason = "test", transform = addMemory("不会成功"))

        assertTrue(result is HerStateCommitResult.PersistFailed)
        assertEquals(2L, coordinator.currentRevision())
        assertEquals(null, storage.savedState)
        assertEquals(2L, (coordinator.snapshot() as HerStateReadResult.Success).state.stateRevision)
    }

    @Test
    fun `failed transform does not advance revision`() = runTest {
        val storage = FakeStorage(bootstrap(2))
        val coordinator = PrologueHerStateCoordinator(storage)

        val result = coordinator.updateWithAccess(localAccess(coordinator), reason = "test") {
                _: HerState, _: HerAccessContext -> throw IllegalStateException("bad transform")
        }

        assertTrue(result is HerStateCommitResult.TransformFailed)
        assertEquals(2L, coordinator.currentRevision())
        assertEquals(null, storage.savedState)
    }

    @Test
    fun `read failure blocks writes`() = runTest {
        val storage = FakeStorage(
            loadResult = HerStateReadResult.Corrupted(IOException("corrupt"))
        )
        val coordinator = PrologueHerStateCoordinator(storage)

        val read = coordinator.snapshot()
        val write = coordinator.updateWithAccess(
            HerAccessContext(characterInstanceId = "chr"),
            reason = "test",
            transform = addMemory("不应写入")
        )

        assertTrue(read is HerStateReadResult.Corrupted)
        assertTrue(write is HerStateCommitResult.Unavailable)
        assertEquals(null, storage.savedState)
    }

    @Test
    fun `concurrent scoped updates serialize and preserve all messages`() = runTest {
        val storage = FakeStorage(bootstrap(0))
        val coordinator = PrologueHerStateCoordinator(storage)
        val access = localAccess(coordinator)

        (0 until 30).map { index ->
            async {
                coordinator.updateWithAccess(access, reason = "test") { state, _ ->
                    state.copy(
                        messages = state.messages + HerChatMessage(
                            id = "m$index",
                            content = "消息 $index"
                        )
                    )
                }
            }
        }.awaitAll()

        val latest = coordinator.snapshot() as HerStateReadResult.Success
        assertEquals(30, latest.state.messages.size)
        assertEquals(30L, latest.state.stateRevision)
        assertEquals(30, storage.savedState?.messages?.size)
    }

    @Test
    fun `replacement increments revision and persists`() = runTest {
        val storage = FakeStorage(bootstrap(4))
        val coordinator = PrologueHerStateCoordinator(storage)

        val result = coordinator.replace(
            access = localAccess(coordinator),
            reason = "import",
            newState = HerState(
                characterInstanceId = (coordinator.snapshot() as HerStateReadResult.Success).state.characterInstanceId,
                persona = HerPersona(name = "导入")
            )
        )

        assertTrue(result is HerStateCommitResult.Committed)
        assertEquals(5L, (result as HerStateCommitResult.Committed).revision)
        assertEquals("导入", storage.savedState?.persona?.name)
        assertEquals(2L, storage.savedState?.identity?.globalEpoch)
    }

    @Test
    fun `character sample API rejects cross-character and invalid field samples`() = runTest {
        val storage = FakeStorage(bootstrap(1))
        val coordinator = PrologueHerStateCoordinator(storage)
        val access = localAccess(coordinator)
        val character = access.characterInstanceId
        val base = HerDialogueSample(userText = "u", herText = "h")

        suspend fun attempt(sample: HerDialogueSample): HerStateCommitResult =
            coordinator.updateCharacterSamples(access, character, "test") { listOf(sample) }

        assertTrue(attempt(base.copy(characterInstanceId = "other")) is HerStateCommitResult.TransformFailed)
        assertTrue(attempt(base.copy(sampleClass = "bogus")) is HerStateCommitResult.TransformFailed)
        assertTrue(attempt(base.copy(reviewStatus = "bogus")) is HerStateCommitResult.TransformFailed)
        assertTrue(attempt(base.copy(provenanceStatus = "bogus")) is HerStateCommitResult.TransformFailed)
        assertTrue(attempt(base.copy(reviewStatus = "approved")) is HerStateCommitResult.TransformFailed)
        assertTrue(attempt(base.copy(provenanceStatus = HER_PROVENANCE_VERIFIED)) is HerStateCommitResult.TransformFailed)
        assertEquals(null, storage.savedState)
    }

    @Test
    fun `character sample API rejects invalid private scope ownership`() = runTest {
        val initial = bootstrap(1)
        val foreignScope = HerScope(
            type = HER_SCOPE_TYPE_PRIVATE,
            characterInstanceId = initial.characterInstanceId,
            ownerUserId = "other-owner"
        )
        val storage = FakeStorage(initial.copy(identity = initial.identity.copy(scopes = initial.identity.scopes + foreignScope)))
        val coordinator = PrologueHerStateCoordinator(storage)
        val access = localAccess(coordinator)
        val sample = HerDialogueSample(
            sampleClass = HER_SAMPLE_CLASS_PRIVATE,
            scopeId = foreignScope.id,
            provenanceStatus = HER_PROVENANCE_VERIFIED,
            reviewStatus = "approved"
        )

        val result = coordinator.updateCharacterSamples(access, access.characterInstanceId, "test") { listOf(sample) }

        assertTrue(result is HerStateCommitResult.TransformFailed)
        assertEquals(null, storage.savedState)
    }

    @Test
    fun `ordinary scoped update cannot change samples`() = runTest {
        val storage = FakeStorage(bootstrap(1))
        val coordinator = PrologueHerStateCoordinator(storage)
        val access = localAccess(coordinator)

        val result = coordinator.updateWithAccess(access, reason = "bypass") { state, _ ->
            state.copy(dialogueSamples = state.dialogueSamples + HerDialogueSample(userText = "u", herText = "h"))
        }

        assertTrue(result is HerStateCommitResult.PermissionDenied)
        assertEquals(null, storage.savedState)
    }

    @Test
    fun `replace rejects a different character instance`() = runTest {
        val storage = FakeStorage(bootstrap(4))
        val coordinator = PrologueHerStateCoordinator(storage)

        val result = coordinator.replace(
            access = localAccess(coordinator),
            reason = "import",
            newState = HerState(characterInstanceId = "other-character", persona = HerPersona(name = "替换"))
        )

        assertTrue(result is HerStateCommitResult.PermissionDenied)
        assertEquals(null, storage.savedState)
        assertEquals(4L, coordinator.currentRevision())
    }

    @Test
    fun `owner character sample management binds samples to the current character`() = runTest {
        val storage = FakeStorage(bootstrap(1))
        val coordinator = PrologueHerStateCoordinator(storage)
        val access = localAccess(coordinator)
        val character = access.characterInstanceId
        val result = coordinator.updateCharacterSamples(
            access = access,
            characterInstanceId = character,
            reason = "character sample",
            transform = { samples ->
                samples + HerDialogueSample(userText = "样本", herText = "回复")
            }
        )

        assertTrue(result is HerStateCommitResult.Committed)
        val saved = storage.savedState as HerState
        assertEquals(character, saved.dialogueSamples.single().characterInstanceId)
        assertTrue(coordinator.updateCharacterSamples(
            access = access,
            characterInstanceId = "other",
            reason = "wrong",
            transform = { it }
        ) is HerStateCommitResult.PermissionDenied)
    }

    @Test
    fun `missing store is writable with bootstrapped local identity`() = runTest {
        val storage = FakeStorage(loadResult = HerStateReadResult.NotFound)
        val coordinator = PrologueHerStateCoordinator(storage)

        val result = coordinator.updateWithAccess(localAccess(coordinator), reason = "test", transform = addMemory("第一版"))

        assertTrue(result is HerStateCommitResult.Committed)
        assertEquals(1L, (result as HerStateCommitResult.Committed).revision)
        assertEquals("第一版", storage.savedState?.memories?.last()?.content)
    }

    @Test
    fun `import rejects revision changed during import and does not backup or overwrite`() = runTest {
        val storage = FakeStorage(bootstrap(10))
        val coordinator = PrologueHerStateCoordinator(storage)
        val access = localAccess(coordinator)
        val startRevision = (coordinator.snapshot() as HerStateReadResult.Success).state.stateRevision

        val concurrent = coordinator.updateWithAccess(access, reason = "test", transform = addMemory("导入期间的新状态"))
        assertTrue(concurrent is HerStateCommitResult.Committed)
        val result = coordinator.replace(
            access = access,
            reason = "import",
            newState = HerState(
                characterInstanceId = (coordinator.snapshot() as HerStateReadResult.Success).state.characterInstanceId,
                persona = HerPersona(name = "导入数据")
            ),
            expectedRevision = startRevision,
            backupPrefix = "import"
        )

        assertTrue(result is HerStateCommitResult.Conflict)
        assertEquals(0, storage.backupCalls)
        assertEquals("导入期间的新状态", storage.savedState?.memories?.last()?.content)
        assertEquals(11L, coordinator.currentRevision())
    }

    @Test
    fun `import backs up before replacing`() = runTest {
        val storage = FakeStorage(bootstrap(10))
        val coordinator = PrologueHerStateCoordinator(storage)
        val access = localAccess(coordinator)
        val startRevision = (coordinator.snapshot() as HerStateReadResult.Success).state.stateRevision

        val result = coordinator.replace(
            access = access,
            reason = "import",
            newState = HerState(
                characterInstanceId = (coordinator.snapshot() as HerStateReadResult.Success).state.characterInstanceId,
                persona = HerPersona(name = "导入数据")
            ),
            expectedRevision = startRevision,
            backupPrefix = "import"
        )

        assertTrue(result is HerStateCommitResult.Committed)
        assertEquals(1, storage.backupCalls)
        assertEquals(listOf("backup", "save"), storage.events)
        assertEquals("导入数据", storage.savedState?.persona?.name)
        assertEquals(11L, storage.savedState?.stateRevision)
    }

    @Test
    fun `import aborts when backup fails`() = runTest {
        val storage = FakeStorage(bootstrap(10), failBackup = true)
        val coordinator = PrologueHerStateCoordinator(storage)
        val access = localAccess(coordinator)
        val startRevision = (coordinator.snapshot() as HerStateReadResult.Success).state.stateRevision

        val result = coordinator.replace(
            access = access,
            reason = "import",
            newState = HerState(
                characterInstanceId = (coordinator.snapshot() as HerStateReadResult.Success).state.characterInstanceId,
                persona = HerPersona(name = "导入数据")
            ),
            expectedRevision = startRevision,
            backupPrefix = "import"
        )

        assertTrue(result is HerStateCommitResult.BackupFailed)
        assertEquals(1, storage.backupCalls)
        assertEquals(null, storage.savedState)
        assertEquals(10L, coordinator.currentRevision())
    }

    private fun bootstrap(revision: Long): HerState =
        PrologueHerIdentityBootstrap.ensureLocalIdentity(HerState(stateRevision = revision))

    private suspend fun localAccess(coordinator: PrologueHerStateCoordinator): HerAccessContext {
        val state = (coordinator.snapshot() as HerStateReadResult.Success).state
        return (PrologueHerScopeResolver(coordinator).resolve(
            state.characterInstanceId,
            HER_CHANNEL_LOCAL,
            HER_LOCAL_EXTERNAL_ID
        ) as HerScopeResolution.Granted).access
    }

    private fun addMemory(content: String): (HerState, HerAccessContext) -> HerState = { state, _ ->
        state.copy(memories = state.memories + HerMemory(content = content))
    }

    private class FakeStorage(
        initial: HerState = HerState(),
        private val loadResult: HerStateReadResult = HerStateReadResult.Success(initial),
        private val failSave: Boolean = false,
        private val failBackup: Boolean = false
    ) : HerStateStorage {
        var savedState: HerState? = null
        var backupCalls = 0
        val events = mutableListOf<String>()

        override suspend fun load(): HerStateReadResult = loadResult

        override suspend fun backup(prefix: String): Result<Unit> {
            backupCalls++
            events += "backup"
            if (failBackup) return Result.failure(IOException("injected backup failure"))
            return Result.success(Unit)
        }

        override suspend fun save(state: HerState): Result<Unit> {
            events += "save"
            if (failSave) return Result.failure(IOException("injected save failure"))
            savedState = state
            return Result.success(Unit)
        }
    }
}
