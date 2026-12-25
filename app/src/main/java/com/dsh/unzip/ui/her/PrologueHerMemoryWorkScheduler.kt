package com.dsh.unzip.ui.her

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Pure scheduling backend so background-setting reconciliation is JVM testable. */
internal interface HerMemorySchedulerBackend {
    fun upsertPeriodicWork()
    fun cancelPeriodicWork()
    fun enqueueNowWork()
    fun cancelNowWork()
}

internal class PrologueHerMemorySchedulerController(
    private val backend: HerMemorySchedulerBackend
) {
    @Volatile
    private var appliedEnabled: Boolean? = null

    /**
     * Reconciles WorkManager with the authoritative background setting. Repeated
     * calls are idempotent and never create duplicate unique work.
     */
    fun applyBackgroundEnabled(enabled: Boolean): Boolean {
        if (appliedEnabled == enabled) return false
        if (enabled) {
            backend.upsertPeriodicWork()
            backend.cancelNowWork()
        } else {
            backend.cancelPeriodicWork()
            backend.cancelNowWork()
        }
        appliedEnabled = enabled
        return true
    }

    fun currentEnabled(): Boolean? = appliedEnabled
}

internal object PrologueHerMemorySleepGate {
    /** Worker-side revalidation against the authoritative State before any sleep work. */
    fun canRun(state: HerState, access: HerAccessContext?, now: Long = System.currentTimeMillis()): Boolean {
        if (!state.settings.backgroundEnabled) return false
        if (access == null) return false
        if (validateAccessInState(state, access) !is HerAccessValidation.Valid) return false
        val scopeId = access.scopeId ?: return false
        val scope = state.identity.scopes.firstOrNull {
            it.id == scopeId && it.type == HER_SCOPE_TYPE_PRIVATE &&
                it.ownerUserId == state.identity.ownerUserId &&
                it.characterInstanceId == state.characterInstanceId
        } ?: return false
        if (scope.id != access.scopeId) return false
        if (access.characterInstanceId != state.characterInstanceId) return false
        return true
    }
}

private class AndroidHerMemorySchedulerBackend(context: Context) : HerMemorySchedulerBackend {
    private val appContext = context.applicationContext ?: context
    private val manager: WorkManager get() = WorkManager.getInstance(appContext)

    private fun periodicRequest() = PeriodicWorkRequestBuilder<PrologueHerMemorySleepWorker>(15, TimeUnit.MINUTES)
        .setConstraints(
            Constraints.Builder()
                .setRequiredNetworkType(NetworkType.NOT_REQUIRED)
                .setRequiresBatteryNotLow(true)
                .build()
        )
        .addTag(TAG_SLEEP)
        .build()

    private fun nowRequest() = OneTimeWorkRequestBuilder<PrologueHerMemorySleepWorker>()
        .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.NOT_REQUIRED).build())
        .addTag(TAG_SLEEP_NOW)
        .build()

    override fun upsertPeriodicWork() {
        manager.enqueueUniquePeriodicWork(
            SLEEP_WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, periodicRequest()
        )
    }

    override fun cancelPeriodicWork() {
        manager.cancelUniqueWork(SLEEP_WORK_NAME)
    }

    override fun enqueueNowWork() {
        manager.enqueueUniqueWork(NOW_WORK_NAME, ExistingWorkPolicy.KEEP, nowRequest())
    }

    override fun cancelNowWork() {
        manager.cancelUniqueWork(NOW_WORK_NAME)
        manager.cancelAllWorkByTag(TAG_SLEEP_NOW)
    }

    companion object {
        const val SLEEP_WORK_NAME = "prologue-memory-sleep"
        const val NOW_WORK_NAME = "prologue-memory-sleep-now"
        const val TAG_SLEEP = "prologue-memory-sleep-periodic"
        const val TAG_SLEEP_NOW = "prologue-memory-sleep-now"
    }
}

/** Android scheduling adapter. Scheduling follows the authoritative background switch. */
internal object PrologueHerMemoryWorkScheduler {
    @Volatile
    private var controller: PrologueHerMemorySchedulerController? = null

    private fun controller(context: Context): PrologueHerMemorySchedulerController =
        controller ?: synchronized(this) {
            controller ?: PrologueHerMemorySchedulerController(
                AndroidHerMemorySchedulerBackend(context.applicationContext ?: context)
            ).also { controller = it }
        }

    /** Applies authoritative enabled state; disabled immediately cancels periodic work. */
    fun applyBackgroundSetting(context: Context, enabled: Boolean): Boolean =
        controller(context).applyBackgroundEnabled(enabled)

    fun schedulePeriodic(context: Context) {
        applyBackgroundSetting(context, true)
    }

    fun cancelPeriodic(context: Context) {
        applyBackgroundSetting(context, false)
    }

    /** Returns true only when the one-time work enqueue call was accepted. */
    fun requestRunNow(context: Context): Boolean = runCatching {
        AndroidHerMemorySchedulerBackend(context.applicationContext ?: context).enqueueNowWork()
    }.isSuccess
}

internal class PrologueHerMemorySleepWorker(
    context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val appContext = applicationContext
        val coordinator = PrologueHerRuntime.coordinator(appContext)
        val snapshot = when (val result = coordinator.snapshot()) {
            is HerStateReadResult.Success -> result.state
            else -> return Result.success()
        }
        // If background was switched off after this work was enqueued, exit safely
        // without touching State/tasks/vectors/graphs.
        if (!snapshot.settings.backgroundEnabled) return Result.success()
        val access = (resolveScopeInState(
            snapshot, snapshot.characterInstanceId, HER_CHANNEL_LOCAL, HER_LOCAL_EXTERNAL_ID
        ) as? HerScopeResolution.Granted)?.access ?: return Result.success()
        if (!PrologueHerMemorySleepGate.canRun(snapshot, access)) return Result.success()
        val graphStore = PrologueHerRuntime.memoryGraphStore(appContext)
        withContext(Dispatchers.IO) {
            PrologueHerMemoryGraphRuntime.restore(snapshot, graphStore)
        }
        coordinator.recoverSleepMaintenance(access, System.currentTimeMillis())
        val current = (coordinator.snapshot() as? HerStateReadResult.Success)?.state ?: snapshot
        val orchestrator = PrologueHerSleepOrchestrator(
            coordinator = coordinator,
            taskStore = PrologueHerRuntime.memoryTaskStore(appContext),
            graphStore = graphStore,
            onVectorReindex = { latest ->
                PrologueHerMemoryVectorReindex.reindex(appContext, latest)
            }
        )
        val attempted = mutableSetOf<String>()
        var sawRequest = false
        var retry = false
        while (true) {
            val now = (coordinator.snapshot() as? HerStateReadResult.Success)?.state ?: snapshot
            val request = now.characterBody.sleepMaintenance
                .filter {
                    (it.scopeId.isBlank() || it.scopeId == access.scopeId) &&
                        it.episodeId !in attempted &&
                        it.status in setOf(
                            HER_SLEEP_MAINT_STATUS_PENDING,
                            HER_SLEEP_MAINT_STATUS_REQUESTED,
                            HER_SLEEP_MAINT_STATUS_RUNNING
                        )
                }
                .sortedBy { it.requestedAt }
                .firstOrNull() ?: break
            sawRequest = true
            attempted += request.episodeId
            val owner = "sleep-worker:${newHerId("lease")}"
            val claimed = coordinator.claimSleepMaintenance(access, request.episodeId, owner, System.currentTimeMillis())
            if (claimed !is HerStateCommitResult.Committed) continue
            val claimedState = (coordinator.snapshot() as? HerStateReadResult.Success)?.state ?: continue
            val claimedRequest = claimedState.characterBody.sleepMaintenance.firstOrNull {
                it.episodeId == request.episodeId && it.status == HER_SLEEP_MAINT_STATUS_RUNNING &&
                    it.leaseOwner == owner && it.leaseToken.isNotBlank()
            } ?: continue
            val outcome = runCatching { orchestrator.run(access, episodeId = request.episodeId) }.getOrNull()
            val terminal = when {
                outcome == null || outcome.errors.isNotEmpty() -> HER_SLEEP_MAINT_STATUS_FAILED
                outcome.completedPhases.isEmpty() && outcome.skippedPhases.isNotEmpty() -> HER_SLEEP_MAINT_STATUS_SKIPPED
                else -> HER_SLEEP_MAINT_STATUS_COMPLETED
            }
            coordinator.completeSleepMaintenance(
                access = access,
                requestId = claimedRequest.id,
                episodeId = claimedRequest.episodeId,
                leaseOwner = claimedRequest.leaseOwner,
                leaseToken = claimedRequest.leaseToken,
                claimRevision = claimedRequest.claimRevision,
                expectedRevision = claimedRequest.revision,
                outcome = terminal,
                error = outcome?.errors?.joinToString(";").orEmpty().ifBlank { "maintenance_worker_failed" }.takeIf {
                    terminal == HER_SLEEP_MAINT_STATUS_FAILED
                }.orEmpty(),
                now = System.currentTimeMillis()
            )
            if (herSleepWorkerShouldRetry(outcome)) retry = true
        }
        if (!sawRequest) {
            // Backward-compatible periodic memory maintenance when no episode request exists.
            retry = herSleepWorkerShouldRetry(runCatching { orchestrator.run(access) }.getOrNull())
        }
        return if (retry) Result.retry() else Result.success()
    }
}

/** Worker retry decision shared with unit tests: failed/missing outcomes must retry. */
internal fun herSleepWorkerShouldRetry(outcome: HerSleepOutcome?): Boolean =
    outcome == null || outcome.errors.isNotEmpty() ||
        outcome.vectorReindex?.status == HerVectorReindexStatus.FAILED

/** Production vector reindex adapter; all IO/build/save failures become FAILED results. */
internal object PrologueHerMemoryVectorReindex {
    suspend fun reindex(context: Context, state: HerState): HerVectorReindexResult {
        val appContext = context.applicationContext ?: context
        return PrologueHerVectorReindexRunner(
            loadSecrets = { PrologueHerStore.loadSecrets(appContext) },
            currentCache = { PrologueHerStores.vectorCache },
            build = { latest, cache, model, apiKey ->
                PrologueHerVectorBackfill.build(latest, cache, model) { texts ->
                    PrologueHerVector.embedBatch(latest, apiKey, texts)
                }
            },
            save = { updated -> PrologueHerStore.saveVectors(appContext, updated) },
            updateCache = { updated -> PrologueHerStores.vectorCache = updated }
        ).run(state)
    }
}
