package com.dsh.unzip.ui.her

import android.content.Context
import com.google.gson.GsonBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/** Non-authoritative task/lease/checkpoint sidecar. State remains the only memory authority. */
internal data class HerMemoryWorkState(
    val schemaVersion: Int = 1,
    val tasks: List<HerMemoryTask> = emptyList(),
    val checkpoints: Map<String, String> = emptyMap()
)

internal interface HerMemoryTaskStorage {
    suspend fun load(): Result<HerMemoryWorkState>
    suspend fun save(state: HerMemoryWorkState): Result<Unit>
}

internal class PrologueHerMemoryTaskStore(
    private val storage: HerMemoryTaskStorage
) {
    private val mutex = Mutex()

    suspend fun load(): Result<HerMemoryWorkState> = mutex.withLock {
        storage.load().map { normalize(it) }
    }

    suspend fun upsert(task: HerMemoryTask): Result<HerMemoryWorkState> = mutex.withLock {
        val current = storage.load().getOrElse { return@withLock Result.failure(it) }
        val normalized = current.tasks.filterNot { it.taskId == task.taskId } + task
        val next = normalize(current.copy(tasks = normalized))
        storage.save(next).map { next }
    }

    suspend fun update(taskId: String, transform: (HerMemoryTask) -> HerMemoryTask): Result<HerMemoryWorkState?> =
        mutex.withLock {
            val current = storage.load().getOrElse { return@withLock Result.failure(it) }
            val task = current.tasks.firstOrNull { it.taskId == taskId }
                ?: return@withLock Result.success(null)
            val next = normalize(current.copy(tasks = current.tasks.map {
                if (it.taskId == taskId) transform(it) else it
            }))
            storage.save(next).map { next }
        }

    suspend fun removeCompleted(olderThan: Long, now: Long = System.currentTimeMillis()): Result<HerMemoryWorkState> =
        mutex.withLock {
            val current = storage.load().getOrElse { return@withLock Result.failure(it) }
            val next = normalize(current.copy(tasks = current.tasks.filterNot {
                it.status in setOf(
                    HER_MEMORY_TASK_STATUS_COMPLETED, HER_MEMORY_TASK_STATUS_CANCELLED,
                    HER_MEMORY_TASK_STATUS_EXPIRED
                ) && (it.completedAt ?: it.createdAt) < now - olderThan
            }))
            storage.save(next).map { next }
        }

    private fun normalize(state: HerMemoryWorkState): HerMemoryWorkState {
        val valid = state.tasks.filter { it.taskId.isNotBlank() && it.scopeId.isNotBlank() }
            .map { task ->
                task.copy(
                    status = task.status.takeIf {
                        it in setOf(
                            HER_MEMORY_TASK_STATUS_PENDING, HER_MEMORY_TASK_STATUS_RUNNING,
                            HER_MEMORY_TASK_STATUS_COMPLETED, HER_MEMORY_TASK_STATUS_FAILED,
                            HER_MEMORY_TASK_STATUS_CANCELLED, HER_MEMORY_TASK_STATUS_EXPIRED,
                            HER_MEMORY_TASK_STATUS_SKIPPED
                        )
                    } ?: HER_MEMORY_TASK_STATUS_PENDING,
                    taskType = task.taskType.takeIf {
                        it in setOf(
                            HER_MEMORY_TASK_TYPE_EXTRACT, HER_MEMORY_TASK_TYPE_CONSOLIDATE,
                            HER_MEMORY_TASK_TYPE_SLEEP_STAGE, HER_MEMORY_TASK_TYPE_REINDEX,
                            HER_MEMORY_TASK_TYPE_GRAPH_MAINTAIN
                        )
                    } ?: HER_MEMORY_TASK_TYPE_EXTRACT,
                    maxAttempts = task.maxAttempts.coerceIn(1, 10),
                    timeoutMs = task.timeoutMs.coerceIn(1_000L, 600_000L)
                )
            }
            .groupBy { it.taskId }.map { (_, list) -> list.last() }
            .takeLast(1_000)
        return state.copy(schemaVersion = 1, tasks = valid, checkpoints = state.checkpoints.entries.toList().takeLast(500).associate { it.key to it.value })
    }
}

internal class PrologueHerFileTaskStorage(
    private val file: File
) : HerMemoryTaskStorage {
    private val gson = GsonBuilder().disableHtmlEscaping().create()

    override suspend fun load(): Result<HerMemoryWorkState> = withContext(Dispatchers.IO) {
        runCatching {
            if (!file.isFile) return@runCatching HerMemoryWorkState()
            val plain = PrologueHerCrypto.decryptText(file.readBytes())
            gson.fromJson(plain, HerMemoryWorkState::class.java) ?: HerMemoryWorkState()
        }
    }

    override suspend fun save(state: HerMemoryWorkState): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            file.parentFile?.mkdirs()
            PrologueHerAtomicFile.writeBlocking(
                file,
                PrologueHerCrypto.encryptText(gson.toJson(state))
            )
        }
    }
}

internal object PrologueHerMemoryWorkFiles {
    fun file(context: Context): File = File(File(context.filesDir, "her").apply { mkdirs() }, "memory_work.enc")
    fun graphFile(context: Context, scopeId: String): File =
        File(File(context.filesDir, "her/graph").apply { mkdirs() }, "${scopeId.hashCode().toUInt()}-graph.enc")
}
