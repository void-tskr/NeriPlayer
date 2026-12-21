package com.dsh.unzip.ui.her

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/** Android scheduling adapter. Foreground in-process queues call SleepOrchestrator directly. */
internal object PrologueHerMemoryWorkScheduler {
    private const val SLEEP_WORK_NAME = "prologue-memory-sleep"

    fun schedulePeriodic(context: Context) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.NOT_REQUIRED)
            .setRequiresBatteryNotLow(true)
            .build()
        val request = PeriodicWorkRequestBuilder<PrologueHerMemorySleepWorker>(15, TimeUnit.MINUTES)
            .setConstraints(constraints)
            .build()
        WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
            SLEEP_WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, request
        )
    }

    fun requestRunNow(context: Context) {
        val request = OneTimeWorkRequestBuilder<PrologueHerMemorySleepWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.NOT_REQUIRED).build())
            .build()
        WorkManager.getInstance(context.applicationContext).enqueue(request)
    }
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
        val access = (resolveScopeInState(
            snapshot, snapshot.characterInstanceId, HER_CHANNEL_LOCAL, HER_LOCAL_EXTERNAL_ID
        ) as? HerScopeResolution.Granted)?.access ?: return Result.success()
        val orchestrator = PrologueHerSleepOrchestrator(
            coordinator = coordinator,
            taskStore = PrologueHerRuntime.memoryTaskStore(appContext),
            graphStore = PrologueHerRuntime.memoryGraphStore(appContext),
            onVectorReindex = { latest ->
                val cloud = latest.settings.cloud
                if (cloud.embeddingEnabled && cloud.embeddingModel.isNotBlank()) {
                    runCatching {
                        val secrets = PrologueHerStore.loadSecrets(appContext)
                        val model = cloud.embeddingModel.ifBlank { "BAAI/bge-m3" }
                        val cache = PrologueHerVector.validate(PrologueHerStores.vectorCache, model)
                        val updated = PrologueHerVectorBackfill.build(
                            latest, cache, model
                        ) { texts -> PrologueHerVector.embedBatch(latest, secrets.apiKey, texts) }.getOrNull()
                        if (updated != null && PrologueHerStore.saveVectors(appContext, updated)) {
                            PrologueHerStores.vectorCache = updated
                        }
                    }
                }
            }
        )
        val outcome = runCatching { orchestrator.run(access) }.getOrNull()
        return if (outcome != null && outcome.errors.isEmpty()) Result.success() else Result.retry()
    }
}
