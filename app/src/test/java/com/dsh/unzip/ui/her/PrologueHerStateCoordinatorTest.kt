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
    fun `successful update advances revision and persists`() = runTest {
        val storage = FakeStorage(HerState(stateRevision = 3))
        val coordinator = PrologueHerStateCoordinator(storage)

        val result = coordinator.update { it.copy(persona = HerPersona(name = "新")) }

        assertTrue(result is HerStateCommitResult.Committed)
        assertEquals(4L, (result as HerStateCommitResult.Committed).revision)
        assertEquals(4L, storage.savedState?.stateRevision)
        assertEquals("新", storage.savedState?.persona?.name)
    }

    @Test
    fun `stale expected revision conflicts without writing`() = runTest {
        val storage = FakeStorage(HerState(stateRevision = 5))
        val coordinator = PrologueHerStateCoordinator(storage)

        val result = coordinator.update(expectedRevision = 4L) { it.copy(persona = HerPersona(name = "不应写入")) }

        assertTrue(result is HerStateCommitResult.Conflict)
        assertEquals(5L, (result as HerStateCommitResult.Conflict).currentRevision)
        assertEquals(null, storage.savedState)
        assertEquals(5L, coordinator.currentRevision())
    }

    @Test
    fun `old snapshot cannot overwrite newer state`() = runTest {
        val storage = FakeStorage(HerState(stateRevision = 0))
        val coordinator = PrologueHerStateCoordinator(storage)
        val snapshot = coordinator.snapshot() as HerStateReadResult.Success

        coordinator.update { it.copy(persona = HerPersona(name = "先提交")) }
        val stale = coordinator.update(expectedRevision = snapshot.state.stateRevision) {
            it.copy(persona = HerPersona(name = "旧快照"))
        }

        assertTrue(stale is HerStateCommitResult.Conflict)
        assertEquals("先提交", storage.savedState?.persona?.name)
    }

    @Test
    fun `failed persistence does not advance revision`() = runTest {
        val storage = FakeStorage(HerState(stateRevision = 2), failSave = true)
        val coordinator = PrologueHerStateCoordinator(storage)

        val result = coordinator.update { it.copy(persona = HerPersona(name = "不会成功")) }

        assertTrue(result is HerStateCommitResult.PersistFailed)
        assertEquals(2L, coordinator.currentRevision())
        assertEquals(null, storage.savedState)
        assertEquals(2L, (coordinator.snapshot() as HerStateReadResult.Success).state.stateRevision)
    }

    @Test
    fun `failed transform does not advance revision`() = runTest {
        val storage = FakeStorage(HerState(stateRevision = 2))
        val coordinator = PrologueHerStateCoordinator(storage)

        val result = coordinator.update { throw IllegalStateException("bad transform") }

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
        val write = coordinator.update { it.copy(persona = HerPersona(name = "不应写入")) }

        assertTrue(read is HerStateReadResult.Corrupted)
        assertTrue(write is HerStateCommitResult.Unavailable)
        assertEquals(null, storage.savedState)
    }

    @Test
    fun `concurrent updates serialize and preserve all messages`() = runTest {
        val storage = FakeStorage(HerState())
        val coordinator = PrologueHerStateCoordinator(storage)

        (0 until 30).map { index ->
            async {
                coordinator.update { state ->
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
        val storage = FakeStorage(HerState(stateRevision = 4))
        val coordinator = PrologueHerStateCoordinator(storage)

        val result = coordinator.replace("import", HerState(persona = HerPersona(name = "导入")))

        assertTrue(result is HerStateCommitResult.Committed)
        assertEquals(5L, (result as HerStateCommitResult.Committed).revision)
        assertEquals("导入", storage.savedState?.persona?.name)
        assertEquals(1L, storage.savedState?.identity?.globalEpoch)
    }

    @Test
    fun `missing store is writable with empty state`() = runTest {
        val storage = FakeStorage(loadResult = HerStateReadResult.NotFound)
        val coordinator = PrologueHerStateCoordinator(storage)

        val result = coordinator.update { it.copy(persona = HerPersona(name = "第一版")) }

        assertTrue(result is HerStateCommitResult.Committed)
        assertEquals(1L, (result as HerStateCommitResult.Committed).revision)
        assertEquals("第一版", storage.savedState?.persona?.name)
    }

    @Test
    fun `import rejects revision changed during import and does not backup or overwrite`() = runTest {
        val storage = FakeStorage(HerState(stateRevision = 10))
        val coordinator = PrologueHerStateCoordinator(storage)
        val startRevision = (coordinator.snapshot() as HerStateReadResult.Success).state.stateRevision

        val concurrent = coordinator.update("concurrent") {
            it.copy(persona = HerPersona(name = "导入期间的新状态"))
        }
        assertTrue(concurrent is HerStateCommitResult.Committed)
        val result = coordinator.replace(
            reason = "import",
            newState = HerState(persona = HerPersona(name = "导入数据")),
            expectedRevision = startRevision,
            backupPrefix = "import"
        )

        assertTrue(result is HerStateCommitResult.Conflict)
        assertEquals(0, storage.backupCalls)
        assertEquals("导入期间的新状态", storage.savedState?.persona?.name)
        assertEquals(11L, coordinator.currentRevision())
    }

    @Test
    fun `import backs up before replacing`() = runTest {
        val storage = FakeStorage(HerState(stateRevision = 10))
        val coordinator = PrologueHerStateCoordinator(storage)
        val startRevision = (coordinator.snapshot() as HerStateReadResult.Success).state.stateRevision

        val result = coordinator.replace(
            reason = "import",
            newState = HerState(persona = HerPersona(name = "导入数据")),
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
        val storage = FakeStorage(HerState(stateRevision = 10), failBackup = true)
        val coordinator = PrologueHerStateCoordinator(storage)
        val startRevision = (coordinator.snapshot() as HerStateReadResult.Success).state.stateRevision

        val result = coordinator.replace(
            reason = "import",
            newState = HerState(persona = HerPersona(name = "导入数据")),
            expectedRevision = startRevision,
            backupPrefix = "import"
        )

        assertTrue(result is HerStateCommitResult.BackupFailed)
        assertEquals(1, storage.backupCalls)
        assertEquals(null, storage.savedState)
        assertEquals(10L, coordinator.currentRevision())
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
