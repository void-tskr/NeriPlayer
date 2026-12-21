package com.dsh.unzip.ui.her

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

internal enum class HerSleepPhase(val label: String) {
    PLAN("PLAN"),
    ELIGIBILITY("ELIGIBILITY"),
    DEDUPE_CONSOLIDATE("DEDUPE_CONSOLIDATE"),
    RELATE_GRAPH("RELATE_GRAPH"),
    LIFECYCLE("LIFECYCLE"),
    REINDEX("REINDEX"),
    FINALIZE("FINALIZE")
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
    val needsVectorReindex: Boolean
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
    private val onVectorReindex: (suspend (HerState) -> Unit)? = null
) {
    suspend fun run(access: HerAccessContext, dayKey: String? = null): HerSleepOutcome {
        val at = now()
        val scopeId = access.scopeId ?: error("sleep requires an authorized Scope")
        val state = (coordinator.snapshot() as? HerStateReadResult.Success)?.state
            ?: error("state unavailable")
        if (scopeId.isBlank() || !access.canReadScope(scopeId) ||
            validateAccessInState(state, access) !is HerAccessValidation.Valid
        ) error("sleep access is not valid for scope")
        if (!state.isPrivateAccess(access)) error("sleep requires a private Scope")
        val sleepId = "sleep-$scopeId-${dayKey ?: (at / 86_400_000L)}"
        val completed = ArrayList<String>()
        val skipped = ArrayList<String>()
        val errors = ArrayList<String>()
        var proposalsSubmitted = 0
        var autoAccepted = 0
        var graphRebuilt = false
        var graphScope: String? = null
        var needsVector = false
        for (phase in HerSleepPhase.entries) {
            val taskId = "$sleepId:${phase.label}"
            val existing = taskStore.load().getOrNull()?.tasks?.firstOrNull { it.taskId == taskId }
            if (existing?.status == HER_MEMORY_TASK_STATUS_COMPLETED) {
                skipped += phase.label
                continue
            }
            if (existing?.cancelRequested == true) {
                errors += "${phase.label}: cancelled"
                break
            }
            val task = (existing ?: HerMemoryTask(
                taskId = taskId,
                idempotencyKey = taskId,
                taskType = when (phase) {
                    HerSleepPhase.DEDUPE_CONSOLIDATE, HerSleepPhase.LIFECYCLE -> HER_MEMORY_TASK_TYPE_CONSOLIDATE
                    HerSleepPhase.RELATE_GRAPH -> HER_MEMORY_TASK_TYPE_GRAPH_MAINTAIN
                    HerSleepPhase.REINDEX -> HER_MEMORY_TASK_TYPE_REINDEX
                    else -> HER_MEMORY_TASK_TYPE_SLEEP_STAGE
                },
                scopeId = scopeId,
                inputRevision = state.stateRevision,
                phase = phase.label,
                createdAt = at,
                timeoutMs = 30_000L
            )).copy(
                status = HER_MEMORY_TASK_STATUS_RUNNING,
                phase = phase.label,
                attemptCount = ((existing?.attemptCount ?: 0) + 1).coerceAtMost(10),
                startedAt = at,
                leaseOwner = "sleep-orchestrator",
                leaseUntil = at + 30_000L,
                lastError = ""
            )
            taskStore.upsert(task).onFailure { errors += "${phase.label}: task store ${it.message}"; break }
            val phaseResult = runCatching {
                withTimeoutOrNull(task.timeoutMs) {
                    executePhase(
                        phase = phase,
                        access = access,
                        scopeId = scopeId,
                        sleepId = sleepId,
                        at = at,
                        onProposal = { proposalsSubmitted++ },
                        onAutoAccepted = { autoAccepted++ }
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
                        completedAt = now()
                    )
                }
                break
            }
            val outcome = phaseResult.getOrThrow()
            if (phase == HerSleepPhase.RELATE_GRAPH) {
                graphRebuilt = outcome >= 1.0
                graphScope = scopeId
            }
            if (phase == HerSleepPhase.REINDEX) {
                needsVector = true
                if (outcome >= 1.0) {
                    runCatching {
                        val latest = (coordinator.snapshot() as? HerStateReadResult.Success)?.state
                        if (latest != null) onVectorReindex?.invoke(latest)
                    }.onFailure { errors += "REINDEX vector sync: ${it.message}" }
                }
            }
            taskStore.update(task.taskId) {
                it.copy(
                    status = HER_MEMORY_TASK_STATUS_COMPLETED,
                    completedAt = now(),
                    checkpoint = "${sleepId}:${phase.label}:done@${state.stateRevision}",
                    lastError = ""
                )
            }.onFailure { errors += "${phase.label}: checkpoint ${it.message}" }
            completed += phase.label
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
            needsVectorReindex = needsVector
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
        onAutoAccepted: () -> Unit
    ): Double {
        val state = (coordinator.snapshot() as? HerStateReadResult.Success)?.state ?: error("state unavailable")
        when (phase) {
            HerSleepPhase.PLAN -> {
                check(state.identity.scopes.any { it.id == scopeId }) { "scope missing" }
                return 1.0
            }
            HerSleepPhase.ELIGIBILITY -> {
                // Only current-scope, active, source-bearing records are consolidation input.
                if (state.memories.none { it.scopeId == scopeId && it.lifecycle == HER_MEMORY_LIFECYCLE_ACTIVE }) {
                    return 0.0
                }
                return 1.0
            }
            HerSleepPhase.DEDUPE_CONSOLIDATE -> {
                val generated = PrologueHerMemoryConsolidator.generate(state, scopeId, at)
                for (proposal in generated.proposals.filter {
                    it.operation != HER_MEMORY_PROPOSAL_OP_EXPIRE
                }) {
                    val submitted = coordinator.submitMemoryProposal(access, proposal, at)
                    if (submitted is HerStateCommitResult.Committed) onProposal()
                    else throw IllegalStateException("submit proposal failed: ${submitted}")
                }
                return 1.0
            }
            HerSleepPhase.RELATE_GRAPH -> {
                val store = graphStore ?: return 0.0
                val graph = PrologueHerMemoryGraph.build(state, scopeId, at)
                store.saveGraph(graph).getOrThrow()
                PrologueHerStores.memoryGraphs = PrologueHerStores.memoryGraphs + (scopeId to graph)
                return 1.0
            }
            HerSleepPhase.LIFECYCLE -> {
                val generated = PrologueHerMemoryConsolidator.generate(state, scopeId, at)
                for (proposal in generated.proposals.filter {
                    it.operation == HER_MEMORY_PROPOSAL_OP_EXPIRE
                }) {
                    val submitted = coordinator.submitMemoryProposal(access, proposal, at)
                    if (submitted !is HerStateCommitResult.Committed) {
                        throw IllegalStateException("submit expiry failed: $submitted")
                    }
                    onProposal()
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
                }
                return 1.0
            }
            HerSleepPhase.FINALIZE -> return 1.0
        }
    }
}
