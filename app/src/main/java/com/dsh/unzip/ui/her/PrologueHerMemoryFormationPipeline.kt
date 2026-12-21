package com.dsh.unzip.ui.her

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeout

/**
 * Formation boundary: all model output is a Draft/Proposal and all authoritative
 * changes happen through Coordinator governance methods. The pipeline never
 * writes HerState directly.
 */
internal class PrologueHerMemoryFormationPipeline(
    private val coordinator: PrologueHerStateCoordinator,
    private val taskStore: PrologueHerMemoryTaskStore? = null,
    private val gateway: PrologueHerModelGateway? = null
) {
    suspend fun submitProposals(
        access: HerAccessContext,
        proposals: List<HerMemoryProposal>,
        now: Long = System.currentTimeMillis()
    ): Result<Int> {
        val scopeId = access.scopeId ?: return Result.failure(IllegalArgumentException("missing scope"))
        var accepted = 0
        for (proposal in proposals) {
            val normalized = proposal.copy(
                scopeId = scopeId,
                content = proposal.content.trim(),
                sourceNature = proposal.sourceNature.takeIf { it in HER_MEMORY_SOURCE_NATURES }
                    ?: HER_MEMORY_SOURCE_MODEL_INFERENCE,
                layer = proposal.layer.takeIf { it in HER_MEMORY_LAYERS && it != HER_MEMORY_LAYER_L0 }
                    ?: HER_MEMORY_LAYER_L1
            )
            if (normalized.content.isBlank()) continue
            val result = coordinator.submitMemoryProposal(access, normalized, now)
            if (result !is HerStateCommitResult.Committed) {
                return Result.failure(IllegalStateException("proposal submit failed: $result"))
            }
            accepted++
        }
        return Result.success(accepted)
    }

    suspend fun decide(
        access: HerAccessContext,
        proposalId: String,
        accept: Boolean,
        reason: String = "",
        now: Long = System.currentTimeMillis()
    ): HerStateCommitResult = coordinator.decideMemoryProposal(access, proposalId, accept, reason, now)

    /**
     * Runs one bounded, cancellable task. The task record is non-authoritative and
     * durable; task completion failure is reconciled by proposalId/idempotencyKey
     * on the next run rather than creating a second memory.
     */
    suspend fun <T> runTask(
        task: HerMemoryTask,
        block: suspend () -> T
    ): Result<T> {
        taskStore?.upsert(task.copy(
            status = HER_MEMORY_TASK_STATUS_RUNNING,
            attemptCount = (task.attemptCount + 1).coerceAtMost(task.maxAttempts.coerceAtLeast(1)),
            startedAt = task.startedAt ?: System.currentTimeMillis(),
            leaseOwner = "formation-pipeline",
            leaseUntil = System.currentTimeMillis() + task.timeoutMs
        ))
        return try {
            val value = withTimeout(task.timeoutMs.coerceAtLeast(1_000L)) { block() }
            taskStore?.update(task.taskId) {
                it.copy(
                    status = HER_MEMORY_TASK_STATUS_COMPLETED,
                    completedAt = System.currentTimeMillis(),
                    lastError = ""
                )
            }
            Result.success(value)
        } catch (e: CancellationException) {
            taskStore?.update(task.taskId) {
                it.copy(
                    status = HER_MEMORY_TASK_STATUS_CANCELLED,
                    completedAt = System.currentTimeMillis(),
                    cancelRequested = true,
                    lastError = "cancelled"
                )
            }
            throw e
        } catch (e: Throwable) {
            val errorClass = gateway?.classify(e)?.javaClass?.simpleName ?: "Error"
            taskStore?.update(task.taskId) {
                it.copy(
                    status = HER_MEMORY_TASK_STATUS_FAILED,
                    completedAt = System.currentTimeMillis(),
                    lastError = errorClass
                )
            }
            Result.failure(e)
        }
    }

    suspend fun cancel(taskId: String): Boolean {
        val store = taskStore ?: return false
        val result = store.update(taskId) {
            it.copy(
                cancelRequested = true,
                status = HER_MEMORY_TASK_STATUS_CANCELLED,
                completedAt = System.currentTimeMillis()
            )
        }
        return result.isSuccess
    }

    suspend fun isCancelled(taskId: String): Boolean =
        taskStore?.load()?.getOrNull()?.tasks?.firstOrNull { it.taskId == taskId }?.cancelRequested == true

    suspend fun cleanupExpiredLeases(now: Long = System.currentTimeMillis()) {
        val store = taskStore ?: return
        val tasks = store.load().getOrNull()?.tasks ?: return
        for (task in tasks) {
            if (task.status == HER_MEMORY_TASK_STATUS_RUNNING && task.leaseUntil in 1..now) {
                store.update(task.taskId) {
                    it.copy(
                        status = if (it.attemptCount >= it.maxAttempts) HER_MEMORY_TASK_STATUS_FAILED
                        else HER_MEMORY_TASK_STATUS_PENDING,
                        leaseOwner = "", leaseUntil = 0L,
                        lastError = "lease_expired"
                    )
                }
            }
        }
    }
}
