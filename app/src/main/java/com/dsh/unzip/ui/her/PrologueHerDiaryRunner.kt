package com.dsh.unzip.ui.her

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Pure diary scheduling gate. Kept separate from Android APIs so multi-day and
 * restart scenarios can be simulated deterministically in JVM tests.
 */
internal object PrologueHerDiaryRunPlanner {
    fun noAttemptReason(
        nowHour: Int,
        today: String,
        diaryDates: Set<String>,
        hasTranscript: Boolean,
        lastAttemptDate: String?,
        attempts: Int
    ): String? {
        if (nowHour < 22) return "before_2200"
        if (today in diaryDates) return "diary_exists"
        if (!hasTranscript) return "no_transcript"
        if (!PrologueHerDiaryAttemptPolicy.canAttempt(lastAttemptDate, attempts, today)) {
            return "attempt_limit"
        }
        return null
    }

    fun shouldAttempt(
        nowHour: Int,
        today: String,
        diaryDates: Set<String>,
        hasTranscript: Boolean,
        lastAttemptDate: String?,
        attempts: Int
    ): Boolean = noAttemptReason(
        nowHour, today, diaryDates, hasTranscript, lastAttemptDate, attempts
    ) == null
}

/**
 * Single shared diary workflow for the foreground Service and the WorkManager
 * fallback. Both paths use the same 22:00 / transcript / daily-attempt / Scope rules.
 */
internal object PrologueHerDiaryRunner {
    private const val PREFS = "prologue_her_service"
    private const val KEY_ATTEMPT_DATE = "diary_attempt_date"
    private const val KEY_ATTEMPT_COUNT = "diary_attempt_count"
    private const val GENERATION_TIMEOUT_MS = 60_000L
    private val mutex = Mutex()

    suspend fun maybeGenerate(
        context: Context,
        coordinator: PrologueHerStateCoordinator,
        state: HerState,
        access: HerAccessContext,
        secrets: HerSecrets,
        memoryManager: PrologueHerMemoryManager,
        now: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): Boolean = mutex.withLock {
        val zoned = Instant.ofEpochMilli(now).atZone(zoneId)
        val today = zoned.toLocalDate().toString()
        if (zoned.hour < 22) return@withLock false
        if (!PrologueHerAi.isConfigured(state)) return@withLock false
        if (!state.settings.qq.enabled && !state.settings.cloud.enabled) return@withLock false
        val latest = (coordinator.snapshot() as? HerStateReadResult.Success)?.state
            ?: return@withLock false
        val existingDates = latest.diaries
            .filter { it.scopeId == access.scopeId }
            .map { it.date }
            .toSet()
        val promptInput = PrologueHerScopePrompt.diaryInput(latest, access, today)
        val appContext = context.applicationContext ?: context
        val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val lastDate = prefs.getString(KEY_ATTEMPT_DATE, null)
        val attempts = if (lastDate == today) prefs.getInt(KEY_ATTEMPT_COUNT, 0) else 0
        val reason = PrologueHerDiaryRunPlanner.noAttemptReason(
            nowHour = zoned.hour,
            today = today,
            diaryDates = existingDates,
            hasTranscript = promptInput.transcript.isNotBlank(),
            lastAttemptDate = lastDate,
            attempts = attempts
        )
        if (reason != null) return@withLock false
        val nextAttempts = PrologueHerDiaryAttemptPolicy.nextAttempts(lastDate, attempts, today)
        prefs.edit()
            .putString(KEY_ATTEMPT_DATE, today)
            .putInt(KEY_ATTEMPT_COUNT, nextAttempts)
            .apply()
        val transcript = promptInput.transcript
        val system = "你是${latest.persona.name.ifBlank { "她" }}。请以她的第一人称写一篇简短自然的日记，只输出正文，不要标题和 Markdown。"
        val prompt = "日期：$today\n今天的聊天：\n$transcript\n\n请写今天的日记，约 150-300 字。"
        try {
            val content = withTimeoutOrNull(GENERATION_TIMEOUT_MS) {
                PrologueHerAi.complete(latest, secrets.apiKey, system, prompt, maxTokens = 900)
            }.orEmpty()
            if (content.isBlank()) return@withLock false
            memoryManager.upsertDiary(
                access = access,
                day = today,
                content = content,
                sourceMessageIds = promptInput.messages.map { it.id }
            ) is HerStateCommitResult.Committed
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            false
        }
    }
}

internal object PrologueHerDiaryWorkScheduler {
    private const val UNIQUE_NAME = "prologue-diary-periodic"
    private const val TAG = "prologue-diary-periodic"

    fun apply(context: Context, enabled: Boolean): Boolean = runCatching {
        val appContext = context.applicationContext ?: context
        val manager = WorkManager.getInstance(appContext)
        if (enabled) {
            val request = PeriodicWorkRequestBuilder<PrologueHerDiaryWorker>(15, TimeUnit.MINUTES)
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build()
                )
                .addTag(TAG)
                .build()
            manager.enqueueUniquePeriodicWork(
                UNIQUE_NAME, ExistingPeriodicWorkPolicy.KEEP, request
            )
        } else {
            manager.cancelUniqueWork(UNIQUE_NAME)
        }
    }.isSuccess
}

/** WorkManager fallback for diary when the foreground Service was interrupted. */
internal class PrologueHerDiaryWorker(
    context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val appContext = applicationContext
        val coordinator = PrologueHerRuntime.coordinator(appContext)
        // WorkManager may start in a fresh process; load State before snapshot.
        val snapshot = when (val result = coordinator.load()) {
            is HerStateReadResult.Success -> result.state
            else -> return Result.success()
        }
        if (!snapshot.settings.backgroundEnabled) return Result.success()
        val access = (resolveScopeInState(
            snapshot,
            snapshot.characterInstanceId,
            HER_CHANNEL_LOCAL,
            HER_LOCAL_EXTERNAL_ID
        ) as? HerScopeResolution.Granted)?.access ?: return Result.success()
        val secrets = PrologueHerStore.loadSecrets(appContext)
        runCatching {
            PrologueHerDiaryRunner.maybeGenerate(
                context = appContext,
                coordinator = coordinator,
                state = snapshot,
                access = access,
                secrets = secrets,
                memoryManager = PrologueHerRuntime.memoryManager(appContext)
            )
        }
        return Result.success()
    }
}
