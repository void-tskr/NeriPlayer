package com.dsh.unzip.ui.her

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

internal enum class HerSleepPhase(val label: String) {
    PLAN("PLAN"),
    ELIGIBILITY("ELIGIBILITY"),
    DEDUPE_CONSOLIDATE("DEDUPE_CONSOLIDATE"),
    RELATE_GRAPH("RELATE_GRAPH"),
    LIFECYCLE("LIFECYCLE"),
    INNER_WORLD("INNER_WORLD"),
    REINDEX("REINDEX"),
    FINALIZE("FINALIZE")
}

internal enum class HerVectorReindexStatus { COMPLETED, SKIPPED, FAILED }

internal data class HerVectorReindexResult(
    val status: HerVectorReindexStatus,
    val reason: String = ""
) {
    companion object {
        fun completed(): HerVectorReindexResult =
            HerVectorReindexResult(HerVectorReindexStatus.COMPLETED)
        fun skipped(reason: String = "embedding_disabled"): HerVectorReindexResult =
            HerVectorReindexResult(HerVectorReindexStatus.SKIPPED, reason)
        fun failed(reason: String): HerVectorReindexResult =
            HerVectorReindexResult(HerVectorReindexStatus.FAILED, reason)
    }
}

/**
 * Executes actual vector rebuild/save and returns a checkable outcome. Build and
 * save failures are reported as FAILED with their cause; embedding disabled is an
 * explicit SKIPPED, never a fake COMPLETED.
 */
internal class PrologueHerVectorReindexRunner(
    private val loadSecrets: suspend () -> HerSecrets,
    private val currentCache: () -> HerVectorCache,
    private val build: suspend (
        state: HerState,
        cache: HerVectorCache,
        model: String,
        apiKey: String
    ) -> Result<HerVectorCache>,
    private val save: suspend (HerVectorCache) -> Boolean,
    private val updateCache: (HerVectorCache) -> Unit
) {
    suspend fun run(state: HerState): HerVectorReindexResult {
        val cloud = state.settings.cloud
        if (!cloud.embeddingEnabled) {
            return HerVectorReindexResult.skipped("embedding_disabled")
        }
        return try {
            val secrets = loadSecrets()
            val model = cloud.embeddingModel.ifBlank { "BAAI/bge-m3" }
            val cache = PrologueHerVector.validate(currentCache(), model)
            val built = build(state, cache, model, secrets.apiKey)
            if (built.isFailure) {
                val detail = built.exceptionOrNull()?.message
                    ?: built.exceptionOrNull()?.javaClass?.simpleName
                    ?: "unknown"
                return HerVectorReindexResult.failed("vector_build_failed: $detail")
            }
            val updated = built.getOrThrow()
            if (!save(updated)) {
                return HerVectorReindexResult.failed("vector_save_failed")
            }
            updateCache(updated)
            HerVectorReindexResult.completed()
        } catch (e: CancellationException) {
            throw e
        } catch (error: Throwable) {
            HerVectorReindexResult.failed(
                "vector_reindex_failed: ${error.message ?: error.javaClass.simpleName}"
            )
        }
    }
}

internal data class HerSleepOutcome(
    val sleepId: String,
    val scopeId: String,
    val completedPhases: List<String>,
    val skippedPhases: List<String>,
    val proposalsSubmitted: Int,
    val proposalsAutoAccepted: Int,
    val graphRebuilt: Boolean,
    val graphScopeId: String?,
    val errors: List<String>,
    val needsVectorReindex: Boolean,
    val vectorReindex: HerVectorReindexResult? = null
)

/**
 * Scope-local, resumable, idempotent memory sleep stages. It deliberately has no
 * dependency on emotion/self/desire and never modifies authoritative State directly:
 * all data changes are Proposals committed through Coordinator.
 */
internal class PrologueHerSleepOrchestrator(
    private val coordinator: PrologueHerStateCoordinator,
    private val taskStore: PrologueHerMemoryTaskStore,
    private val graphStore: PrologueHerMemoryGraphStore? = null,
    private val now: () -> Long = { System.currentTimeMillis() },
    private val onVectorReindex: (suspend (HerState) -> HerVectorReindexResult)? = null
) {
    suspend fun run(
        access: HerAccessContext,
        dayKey: String? = null,
        episodeId: String? = null
    ): HerSleepOutcome {
        val at = now()
        val scopeId = access.scopeId ?: error("sleep requires an authorized Scope")
        val state = (coordinator.snapshot() as? HerStateReadResult.Success)?.state
            ?: error("state unavailable")
        if (scopeId.isBlank() || !access.canReadScope(scopeId) ||
            validateAccessInState(state, access) !is HerAccessValidation.Valid
        ) error("sleep access is not valid for scope")
        if (!state.isPrivateAccess(access)) error("sleep requires a private Scope")
        // Episode-bound maintenance gets a unique sleepId; legacy periodic tasks keep day key.
        val sleepId = if (!episodeId.isNullOrBlank()) {
            "sleep-$scopeId-$episodeId"
        } else {
            "sleep-$scopeId-${dayKey ?: (at / 86_400_000L)}"
        }
        suspend fun recordPhase(
            phase: HerSleepPhase,
            phaseStarted: Long,
            reasonCode: String,
            processed: Int,
            errorClass: String = "",
            inputRevision: Long = state.stateRevision
        ) {
            val ended = now()
            PrologueHerMemoryTrace.record(HerMemoryTraceEvent(
                event = "sleep_phase",
                scopeId = scopeId,
                phase = phase.label,
                taskId = "$sleepId:${phase.label}",
                traceId = sleepId,
                inputRevision = inputRevision,
                reasonCode = reasonCode,
                sourceCount = processed,
                resultCount = if (reasonCode == "completed") processed else 0,
                durationMs = (ended - phaseStarted).coerceAtLeast(0L),
                errorClass = errorClass,
                createdAt = ended
            ))
        }
        val completed = ArrayList<String>()
        val skipped = ArrayList<String>()
        val errors = ArrayList<String>()
        var proposalsSubmitted = 0
        var autoAccepted = 0
        var graphRebuilt = false
        var graphScope: String? = null
        var needsVector = false
        var vectorReindex: HerVectorReindexResult? = null
        for (phase in HerSleepPhase.entries) {
            val taskId = "$sleepId:${phase.label}"
            val existing = taskStore.load().getOrNull()?.tasks?.firstOrNull { it.taskId == taskId }
            if (existing?.status == HER_MEMORY_TASK_STATUS_COMPLETED ||
                existing?.status == HER_MEMORY_TASK_STATUS_SKIPPED
            ) {
                skipped += phase.label
                recordPhase(
                    phase = phase,
                    phaseStarted = now(),
                    reasonCode = "skipped_already_completed",
                    processed = existing.processedCount,
                    inputRevision = existing.inputRevision
                )
                continue
            }
            if (existing?.cancelRequested == true) {
                errors += "${phase.label}: cancelled"
                recordPhase(
                    phase = phase,
                    phaseStarted = now(),
                    reasonCode = "failed",
                    processed = 0,
                    errorClass = "cancelled"
                )
                break
            }
            val task = (existing ?: HerMemoryTask(
                taskId = taskId,
                idempotencyKey = taskId,
                taskType = HER_MEMORY_TASK_TYPE_SLEEP_STAGE,
                scopeId = scopeId,
                inputRevision = state.stateRevision,
                phase = phase.label,
                createdAt = at,
                timeoutMs = 30_000L
            )).copy(
                taskType = HER_MEMORY_TASK_TYPE_SLEEP_STAGE,
                status = HER_MEMORY_TASK_STATUS_RUNNING,
                phase = phase.label,
                attemptCount = ((existing?.attemptCount ?: 0) + 1).coerceAtMost(10),
                startedAt = at,
                leaseOwner = "sleep-orchestrator",
                leaseUntil = at + 30_000L,
                lastError = "",
                sleepId = sleepId,
                traceId = sleepId,
                processedCount = 0
            )
            val upsertResult = taskStore.upsert(task)
            if (upsertResult.isFailure) {
                val error = upsertResult.exceptionOrNull()
                errors += "${phase.label}: task store ${error?.message}"
                recordPhase(
                    phase = phase,
                    phaseStarted = now(),
                    reasonCode = "failed",
                    processed = 0,
                    errorClass = error?.javaClass?.simpleName ?: "Throwable"
                )
                break
            }
            val phaseStarted = now()
            var phaseProcessed = 0
            val phaseResult = runCatching {
                withTimeoutOrNull(task.timeoutMs) {
                    executePhase(
                        phase = phase,
                        access = access,
                        scopeId = scopeId,
                        sleepId = sleepId,
                        at = at,
                        onProposal = { proposalsSubmitted++ },
                        onAutoAccepted = { autoAccepted++ },
                        onProcessed = { phaseProcessed = it }
                    )
                } ?: error("phase timeout")
            }
            if (phaseResult.isFailure) {
                val error = phaseResult.exceptionOrNull()
                if (error is CancellationException) throw error
                errors += "${phase.label}: ${error?.message ?: "failed"}"
                taskStore.update(task.taskId) {
                    it.copy(
                        status = HER_MEMORY_TASK_STATUS_FAILED,
                        lastError = error?.message ?: "failed",
                        completedAt = now(),
                        sleepId = sleepId,
                        traceId = sleepId,
                        processedCount = phaseProcessed
                    )
                }
                recordPhase(
                    phase = phase,
                    phaseStarted = phaseStarted,
                    reasonCode = "failed",
                    processed = phaseProcessed,
                    errorClass = error?.javaClass?.simpleName ?: "Throwable"
                )
                break
            }
            val outcome = phaseResult.getOrThrow()
            if (phase == HerSleepPhase.RELATE_GRAPH) {
                graphRebuilt = outcome >= 1.0
                graphScope = scopeId
            }
            var phaseFinalStatus = HER_MEMORY_TASK_STATUS_COMPLETED
            var phaseReasonCode = "completed"
            var phaseErrorClass = ""
            var phaseCheckpoint = "${sleepId}:${phase.label}:done@${state.stateRevision}"
            if (phase == HerSleepPhase.REINDEX) {
                needsVector = true
                // The vector step is independent of graph-store availability and must
                // always produce an explicit outcome. Missing callback is only a legal
                // skip when the latest authoritative State says embedding is disabled;
                // otherwise enabled embedding without an executor is a real failure.
                val latest = (coordinator.snapshot() as? HerStateReadResult.Success)?.state
                val result = when {
                    latest == null -> HerVectorReindexResult.failed("state_unavailable")
                    onVectorReindex == null -> if (!latest.settings.cloud.embeddingEnabled) {
                        HerVectorReindexResult.skipped("embedding_disabled")
                    } else {
                        HerVectorReindexResult.failed("vector_reindex_unavailable")
                    }
                    else -> try {
                        onVectorReindex.invoke(latest)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (error: Throwable) {
                        HerVectorReindexResult.failed(
                            "vector_reindex_failed: ${error.message ?: error.javaClass.simpleName}"
                        )
                    }
                }
                vectorReindex = result
                if (result.status == HerVectorReindexStatus.FAILED) {
                    val reason = result.reason.ifBlank { "vector_reindex_failed" }
                    errors += "REINDEX vector sync: $reason"
                    val failedUpdate = taskStore.update(task.taskId) {
                        it.copy(
                            status = HER_MEMORY_TASK_STATUS_FAILED,
                            lastError = reason,
                            completedAt = now(),
                            sleepId = sleepId,
                            traceId = sleepId,
                            processedCount = phaseProcessed
                        )
                    }
                    if (failedUpdate.isFailure) {
                        errors += "REINDEX task update: ${failedUpdate.exceptionOrNull()?.message}"
                    }
                    recordPhase(
                        phase = phase,
                        phaseStarted = phaseStarted,
                        reasonCode = "failed",
                        processed = phaseProcessed,
                        errorClass = reason
                    )
                    break
                }
                if (result.status == HerVectorReindexStatus.SKIPPED) {
                    val reason = result.reason.ifBlank { "vector_reindex_not_required" }
                    phaseFinalStatus = HER_MEMORY_TASK_STATUS_SKIPPED
                    phaseReasonCode = "skipped_$reason"
                    phaseCheckpoint = "${sleepId}:REINDEX:skipped:$reason@${state.stateRevision}"
                }
            }
            val taskUpdate = taskStore.update(task.taskId) {
                it.copy(
                    status = phaseFinalStatus,
                    completedAt = now(),
                    checkpoint = phaseCheckpoint,
                    lastError = "",
                    sleepId = sleepId,
                    traceId = sleepId,
                    processedCount = phaseProcessed
                )
            }
            if (taskUpdate.isFailure) {
                val message = taskUpdate.exceptionOrNull()?.message ?: "task update failed"
                errors += "${phase.label}: checkpoint $message"
                recordPhase(
                    phase = phase,
                    phaseStarted = phaseStarted,
                    reasonCode = "failed",
                    processed = phaseProcessed,
                    errorClass = "task_store_update_failed"
                )
                break
            }
            recordPhase(
                phase = phase,
                phaseStarted = phaseStarted,
                reasonCode = phaseReasonCode,
                processed = phaseProcessed,
                errorClass = phaseErrorClass
            )
            if (phaseFinalStatus == HER_MEMORY_TASK_STATUS_COMPLETED) {
                completed += phase.label
            }
        }
        return HerSleepOutcome(
            sleepId = sleepId,
            scopeId = scopeId,
            completedPhases = completed,
            skippedPhases = skipped,
            proposalsSubmitted = proposalsSubmitted,
            proposalsAutoAccepted = autoAccepted,
            graphRebuilt = graphRebuilt,
            graphScopeId = graphScope,
            errors = errors,
            needsVectorReindex = needsVector,
            vectorReindex = vectorReindex
        )
    }

    /** Returns 1.0 for successful state/graph work, 0.0 for best-effort skipped work. */
    private suspend fun executePhase(
        phase: HerSleepPhase,
        access: HerAccessContext,
        scopeId: String,
        sleepId: String,
        at: Long,
        onProposal: () -> Unit,
        onAutoAccepted: () -> Unit,
        onProcessed: (Int) -> Unit
    ): Double {
        val state = (coordinator.snapshot() as? HerStateReadResult.Success)?.state ?: error("state unavailable")
        when (phase) {
            HerSleepPhase.PLAN -> {
                check(state.identity.scopes.any { it.id == scopeId }) { "scope missing" }
                onProcessed(1)
                return 1.0
            }
            HerSleepPhase.ELIGIBILITY -> {
                // Only current-scope, active, source-bearing records are consolidation input.
                val activeCount = state.memories.count {
                    it.scopeId == scopeId && it.lifecycle == HER_MEMORY_LIFECYCLE_ACTIVE
                }
                onProcessed(activeCount)
                if (activeCount == 0) return 0.0
                return 1.0
            }
            HerSleepPhase.DEDUPE_CONSOLIDATE -> {
                val generated = PrologueHerMemoryConsolidator.generate(state, scopeId, at)
                var submittedCount = 0
                for (proposal in generated.proposals.filter {
                    it.operation != HER_MEMORY_PROPOSAL_OP_EXPIRE
                }) {
                    val submitted = coordinator.submitMemoryProposal(access, proposal, at)
                    if (submitted is HerStateCommitResult.Committed) {
                        onProposal()
                        submittedCount++
                    } else throw IllegalStateException("submit proposal failed: ${submitted}")
                }
                onProcessed(submittedCount)
                return 1.0
            }
            HerSleepPhase.RELATE_GRAPH -> {
                val store = graphStore ?: run { onProcessed(0); return 0.0 }
                val graph = PrologueHerMemoryGraph.build(state, scopeId, at)
                store.saveGraph(graph).getOrThrow()
                PrologueHerStores.memoryGraphs = PrologueHerStores.memoryGraphs + (scopeId to graph)
                onProcessed(graph.nodes.size)
                return 1.0
            }
            HerSleepPhase.LIFECYCLE -> {
                val generated = PrologueHerMemoryConsolidator.generate(state, scopeId, at)
                var handledCount = 0
                for (proposal in generated.proposals.filter {
                    it.operation == HER_MEMORY_PROPOSAL_OP_EXPIRE
                }) {
                    val submitted = coordinator.submitMemoryProposal(access, proposal, at)
                    if (submitted !is HerStateCommitResult.Committed) {
                        throw IllegalStateException("submit expiry failed: $submitted")
                    }
                    onProposal()
                    handledCount++
                    val pending = submitted.state.memoryProposals.firstOrNull {
                        it.idempotencyKey == proposal.idempotencyKey && it.scopeId == scopeId
                    }
                    if (pending != null && pending.governanceStatus == HER_MEMORY_PROPOSAL_STATUS_PENDING) {
                        val decided = coordinator.decideMemoryProposal(
                            access, pending.id, accept = true,
                            reason = "sleep deterministic expiry", now = at
                        )
                        if (decided !is HerStateCommitResult.Committed) {
                            throw IllegalStateException("expiry decision failed: $decided")
                        }
                        onAutoAccepted()
                    }
                }
                // 1.7.0 extension on the existing Sleep phase: replay bounded emotional
                // memories, reappraise negative affect, release rumination, check due
                // self predictions/calibration. No second Sleep system or store.
                val cognition = coordinator.applyCognitionSleep(access, scopeId, at)
                if (cognition !is HerStateCommitResult.Committed) {
                    throw IllegalStateException("sleep cognition maintenance failed: $cognition")
                }
                onProcessed(handledCount)
                return 1.0
            }
            HerSleepPhase.INNER_WORLD -> {
                val result = coordinator.advanceInnerWorld(
                    access = access,
                    now = now(),
                    asleep = true,
                    reason = "sleep.inner_world"
                )
                val committed = result as? HerStateCommitResult.Committed
                    ?: error("sleep inner world maintenance failed: $result")
                val scopeId = access.scopeId
                val world = committed.state.cognition.scopes[scopeId]?.innerWorld
                onProcessed(1 + (world?.interests?.size ?: 0) + (world?.beliefs?.size ?: 0) +
                    (world?.goals?.size ?: 0) + (world?.openThreads?.size ?: 0) + (world?.worldLinks?.size ?: 0))
                return 1.0
            }
            HerSleepPhase.REINDEX -> {
                val store = graphStore
                if (store != null) {
                    val latest = (coordinator.snapshot() as? HerStateReadResult.Success)?.state ?: state
                    val graph = PrologueHerMemoryGraph.build(latest, scopeId, now()).let {
                        PrologueHerMemoryGraph.decay(it, now())
                    }
                    store.saveGraph(graph).getOrThrow()
                    PrologueHerStores.memoryGraphs = PrologueHerStores.memoryGraphs + (scopeId to graph)
                    onProcessed(graph.nodes.size)
                } else {
                    onProcessed(0)
                }
                return 1.0
            }
            HerSleepPhase.FINALIZE -> {
                onProcessed(1)
                return 1.0
            }
        }
    }
}
