package com.dsh.unzip.ui.her

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.google.gson.JsonParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.format.DateTimeFormatter

internal class PrologueHerController(context: Context) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val coordinator = PrologueHerRuntime.coordinator(appContext)
    private val scopeResolver = PrologueHerScopeResolver(coordinator)
    private val quarantineManager = PrologueHerQuarantineManager(coordinator)
    private val migrationAuditStore = PrologueHerStore.migrationAuditStore(appContext)
    private val backgroundMutex = Mutex()
    @Volatile private var vectorEpoch: Long = 0L
    private val memoryManager by lazy { PrologueHerRuntime.memoryManager(appContext) }
    private var streamJob: Job? = null

    var state by mutableStateOf(HerState())
        private set
    var loaded by mutableStateOf(false)
        private set
    var streaming by mutableStateOf(false)
        private set
    var busyLabel by mutableStateOf<String?>(null)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var pendingSelf by mutableStateOf<HerPendingSelf?>(null)
        private set
    val pendingSelfContent: String?
        get() = pendingSelf?.content
    var migrationReport by mutableStateOf(HerMigrationJournalFile())
        private set
    /** L0 reflex process-local snapshot for the current local Scope; never persisted. */
    var reflexEntries by mutableStateOf<List<HerReflexEntry>>(emptyList())
        private set

    private var apiKey: String = ""
    private var qqAppSecret: String = ""

    init {
        load()
    }

    private suspend fun refreshVectorCache(current: HerState) {
        val cache = PrologueHerStore.loadVectors(appContext)
        val model = current.settings.cloud.embeddingModel.ifBlank { "BAAI/bge-m3" }
        PrologueHerStores.vectorCache = PrologueHerVector.validate(cache, model)
    }

    private fun scheduleVectorBackfill() {
        val snapshot = state
        if (!snapshot.settings.cloud.embeddingEnabled ||
            !PrologueHerAi.isConfigured(snapshot)
        ) return
        scope.launch {
            backgroundMutex.withLock {
                val latest = (coordinator.snapshot() as? HerStateReadResult.Success)?.state ?: snapshot
                val epoch = vectorEpoch
                runCatching { backfillVectors(latest, epoch = epoch) }
            }
        }
    }

    /**
     * Remove vectors for revoked/expired/superseded/deleted/out-of-scope records
     * immediately in memory and persist the cleaned cache under the background lock.
     */
    private fun invalidateVectorIndex(newState: HerState) {
        val current = PrologueHerStores.vectorCache
        val cleaned = PrologueHerVectorBackfill.retainOnly(newState, current)
        if (cleaned == current) return
        vectorEpoch++
        PrologueHerStores.vectorCache = cleaned
        val epoch = vectorEpoch
        scope.launch {
            backgroundMutex.withLock {
                if (epoch == vectorEpoch) {
                    runCatching { PrologueHerStore.saveVectors(appContext, cleaned) }
                }
            }
        }
        scheduleVectorBackfill()
    }

    private fun load(force: Boolean = false) {
        scope.launch {
            val result = if (force) coordinator.reload() else coordinator.load()
            val readable = result is HerStateReadResult.Success || result is HerStateReadResult.NotFound
            state = when (result) {
                is HerStateReadResult.Success -> result.state
                // A missing store is represented by the coordinator's bootstrapped local
                // state. Mirror that same snapshot instead of discarding its identity.
                HerStateReadResult.NotFound ->
                    (coordinator.snapshot() as? HerStateReadResult.Success)?.state ?: HerState()
                else -> HerState()
            }
            if (!readable) {
                error = "读取她的数据失败，已停止写入以保护原文件：" + readFailureMessage(result)
            }
            migrationReport = withContext(Dispatchers.IO) {
                migrationAuditStore.read().getOrElse { HerMigrationJournalFile() }
            }
            val secrets = PrologueHerStore.loadSecrets(appContext)
            apiKey = secrets.apiKey
            qqAppSecret = secrets.qqAppSecret
            refreshVectorCache(state)
            loaded = true
            if (readable) {
                withContext(Dispatchers.IO) {
                    runCatching { coordinator.reconcileErasures() }
                    runCatching {
                        PrologueHerMemoryGraphRuntime.restore(
                            state, PrologueHerRuntime.memoryGraphStore(appContext)
                        )
                    }
                }
                PrologueHerMemoryWorkScheduler.applyBackgroundSetting(
                    appContext, state.settings.backgroundEnabled
                )
                if (state.settings.backgroundEnabled) {
                    PrologueHerService.start(appContext)
                } else {
                    PrologueHerService.stop(appContext)
                }
            }
            runCatching { refreshReflexEntries() }
            // 文档向量在后台补算，不进普通聊天的固定调用计数。
            if (readable) scheduleVectorBackfill()
        }
    }

    fun dispose() {
        streamJob?.cancel()
        scope.cancel()
    }

    private fun update(transform: (HerState) -> HerState) {
        scope.launch {
            commitState("ui", transform = transform)
        }
    }

    private suspend fun localAccess(): HerAccessContext? {
        val snapshot = coordinator.snapshot() as? HerStateReadResult.Success ?: return null
        return (scopeResolver.resolve(
            snapshot.state.characterInstanceId,
            HER_CHANNEL_LOCAL,
            HER_LOCAL_EXTERNAL_ID
        ) as? HerScopeResolution.Granted)?.access
    }

    private suspend fun refreshReflexEntries() {
        val access = localAccess()
        if (access == null) {
            reflexEntries = emptyList()
            return
        }
        val scopeId = access.scopeId.orEmpty()
        val snapshotState = state
        val valid = PrologueHerMemoryReflex.snapshot(scopeId).filter { entry ->
            when (entry.sourceType) {
                HER_REFLEX_SOURCE_RECALL -> snapshotState.memories.any {
                    it.id == entry.sourceId && it.scopeId == scopeId &&
                        it.isRetrievableMemory() &&
                        PrologueHerMemoryReflex.sanitizeForRuntime(it.content) == entry.content
                }
                HER_REFLEX_SOURCE_EVENT_RECALL -> snapshotState.events.any {
                    it.id == entry.sourceId && it.scopeId == scopeId &&
                        it.isRetrievableEvent() &&
                        PrologueHerMemoryReflex.sanitizeForRuntime(it.summary) == entry.content
                }
                else -> true
            }
        }
        val validIds = valid.mapTo(HashSet()) { it.id }
        PrologueHerMemoryReflex.retain(scopeId) { it.id in validIds }
        reflexEntries = valid
    }

    /** Access-controlled reads used by the memory structure UI. */
    suspend fun memoryReflexSnapshot(): List<HerReflexEntry> {
        val access = localAccess() ?: return emptyList()
        val scopeId = access.scopeId.orEmpty()
        val snapshotState = state
        return PrologueHerMemoryReflex.snapshot(scopeId).filter { entry ->
            when (entry.sourceType) {
                HER_REFLEX_SOURCE_RECALL -> snapshotState.memories.any {
                    it.id == entry.sourceId && it.scopeId == scopeId &&
                        it.isRetrievableMemory() &&
                        PrologueHerMemoryReflex.sanitizeForRuntime(it.content) == entry.content
                }
                HER_REFLEX_SOURCE_EVENT_RECALL -> snapshotState.events.any {
                    it.id == entry.sourceId && it.scopeId == scopeId &&
                        it.isRetrievableEvent() &&
                        PrologueHerMemoryReflex.sanitizeForRuntime(it.summary) == entry.content
                }
                else -> true
            }
        }
    }

    suspend fun memoryDiagnosticsTraces(): List<HerDebugTraceMeta> {
        val access = localAccess() ?: return emptyList()
        return PrologueHerDebugStore.listForAccess(appContext, access)
    }

    suspend fun memoryDiagnosticsTrace(traceId: String): HerDebugTrace? {
        if (traceId.isBlank()) return null
        val identity = coordinator.snapshot() as? HerStateReadResult.Success ?: return null
        val access = localAccess() ?: return null
        if (validateAccessInState(identity.state, access) !is HerAccessValidation.Valid) return null
        return PrologueHerDebugStore.loadForAccess(appContext, traceId, access)
    }

    suspend fun debugTracesForCurrentAccess(): List<HerDebugTraceMeta> = memoryDiagnosticsTraces()

    suspend fun debugTraceForCurrentAccess(traceId: String): HerDebugTrace? =
        memoryDiagnosticsTrace(traceId)

    suspend fun clearDebugForCurrentAccess(): Result<Unit> {
        val access = localAccess()
            ?: return Result.failure(IllegalStateException("本地业主读取权限不可用"))
        return PrologueHerDebugStore.clearForAccess(appContext, access)
    }

    suspend fun memoryDiagnosticsSleepTasks(): List<HerMemoryTask> {
        val access = localAccess() ?: return emptyList()
        val scopeId = access.scopeId ?: return emptyList()
        return PrologueHerRuntime.memoryTaskStore(appContext).load().getOrNull()
            ?.tasks?.filter { it.scopeId == scopeId && isHerSleepBatchTask(it) } ?: emptyList()
    }

    suspend fun memoryRelatedTraceIds(memoryId: String): List<String> {
        if (memoryId.isBlank()) return emptyList()
        val access = localAccess() ?: return emptyList()
        return PrologueHerDebugStore.relatedTraces(appContext, access, memoryId).map { it.traceId }
    }

    private suspend fun commitState(
        reason: String,
        expectedRevision: Long? = null,
        transform: (HerState) -> HerState
    ): HerStateCommitResult {
        val access = localAccess()
        if (access == null) {
            val denied = HerStateCommitResult.PermissionDenied("本地业主权限不可用")
            handleCommitResult(denied)
            return denied
        }
        val result = coordinator.updateWithAccess(
            access = access,
            expectedRevision = expectedRevision,
            reason = reason
        ) { current, _ -> transform(current) }
        handleCommitResult(result)
        return result
    }

    private suspend fun commitCharacterSamples(
        reason: String,
        transform: (List<HerDialogueSample>) -> List<HerDialogueSample>
    ): HerStateCommitResult {
        val access = localAccess()
        if (access == null) {
            val denied = HerStateCommitResult.PermissionDenied("本地业主权限不可用")
            handleCommitResult(denied)
            return denied
        }
        val result = coordinator.updateCharacterSamples(
            access = access,
            characterInstanceId = access.characterInstanceId,
            reason = reason,
            transform = transform
        )
        handleCommitResult(result)
        return result
    }

    private suspend fun createCharacterSample(sample: HerDialogueSample): HerStateCommitResult {
        val access = localAccess()
        if (access == null) {
            val denied = HerStateCommitResult.PermissionDenied("本地业主权限不可用")
            handleCommitResult(denied)
            return denied
        }
        val snapshot = (coordinator.snapshot() as? HerStateReadResult.Success)?.state
            ?: return HerStateCommitResult.Unavailable(HerStateReadResult.NotFound).also {
                handleCommitResult(it)
            }
        val normalized = when (sample.sampleClass) {
            HER_SAMPLE_CLASS_UNKNOWN -> sample.copy(
                scopeId = "",
                privacyStatus = HER_PRIVACY_UNKNOWN
            )
            HER_SAMPLE_CLASS_CHARACTER -> sample.copy(
                scopeId = snapshot.identity.scopes.firstOrNull {
                    it.type == HER_SCOPE_TYPE_CHARACTER &&
                        it.characterInstanceId == snapshot.characterInstanceId
                }?.id.orEmpty(),
                privacyStatus = HER_PRIVACY_NO_PRIVATE_FACTS
            )
            HER_SAMPLE_CLASS_PRIVATE -> sample.copy(
                scopeId = snapshot.identity.scopes.firstOrNull {
                    it.type == HER_SCOPE_TYPE_PRIVATE &&
                        it.characterInstanceId == snapshot.characterInstanceId &&
                        it.ownerUserId == snapshot.identity.ownerUserId
                }?.id.orEmpty()
            )
            else -> sample
        }
        val result = coordinator.createManualCharacterSample(access, "addSample", normalized)
        handleCommitResult(result)
        return result
    }

    private suspend fun reviewCharacterSample(id: String, status: String, basis: String = "owner review"): HerStateCommitResult {
        val access = localAccess()
        if (access == null) {
            val denied = HerStateCommitResult.PermissionDenied("本地业主权限不可用")
            handleCommitResult(denied)
            return denied
        }
        val result = coordinator.reviewCharacterSample(
            access = access,
            characterInstanceId = access.characterInstanceId,
            sampleId = id,
            decision = status,
            basis = basis
        )
        handleCommitResult(result)
        return result
    }

    private fun handleCommitResult(result: HerStateCommitResult) {
        when (result) {
            is HerStateCommitResult.Committed -> {
                val previousBackground = state.settings.backgroundEnabled
                state = result.state
                error = null
                invalidateVectorIndex(result.state)
                PrologueHerMemoryGraphRuntime.invalidateChanged(result.state)
                reflexEntries = emptyList()
                scope.launch { runCatching { refreshReflexEntries() } }
                if (previousBackground != result.state.settings.backgroundEnabled) {
                    PrologueHerMemoryWorkScheduler.applyBackgroundSetting(
                        appContext, result.state.settings.backgroundEnabled
                    )
                }
            }
            is HerStateCommitResult.Conflict -> {
                error = "状态已被其他操作更新，请重试"
            }
            is HerStateCommitResult.BackupFailed -> {
                error = "提交前备份失败，已取消：" + (result.cause.message ?: "未知错误")
            }
            is HerStateCommitResult.PersistFailed -> {
                error = "保存失败，原数据未修改：" + (result.cause.message ?: "未知错误")
            }
            is HerStateCommitResult.Unavailable -> {
                error = "读取状态失败，已停止写入：" + readFailureMessage(result.readResult)
            }
            is HerStateCommitResult.TransformFailed -> {
                error = "状态更新失败：" + (result.cause.message ?: "未知错误")
            }
            is HerStateCommitResult.PermissionDenied -> {
                error = "权限拒绝：" + result.reason
            }
            is HerStateCommitResult.AccessStale -> {
                error = "权限已失效：" + result.reason
            }
        }
    }

    private fun HerState.localPrivateScopeId(): String? =
        identity.scopes.firstOrNull {
            it.type == HER_SCOPE_TYPE_PRIVATE &&
                it.ownerUserId == identity.ownerUserId &&
                it.characterInstanceId == characterInstanceId
        }?.id

    private fun updateDisplayOnly(transform: (HerState) -> HerState) {
        state = transform(state)
    }

    private fun importFailureMessage(result: HerStateCommitResult): String = when (result) {
        is HerStateCommitResult.Committed -> "导入成功"
        is HerStateCommitResult.Conflict ->
            "导入期间状态已变化，已取消且未覆盖当前数据，请重新导入"
        is HerStateCommitResult.BackupFailed ->
            "导入前备份失败，已取消：" + (result.cause.message ?: "未知错误")
        is HerStateCommitResult.PersistFailed ->
            "导入保存失败，原数据未修改：" + (result.cause.message ?: "未知错误")
        is HerStateCommitResult.Unavailable ->
            "读取状态失败，无法导入：" + readFailureMessage(result.readResult)
        is HerStateCommitResult.TransformFailed ->
            "导入失败：" + (result.cause.message ?: "未知错误")
        is HerStateCommitResult.PermissionDenied -> "权限拒绝：" + result.reason
        is HerStateCommitResult.AccessStale -> "权限已失效：" + result.reason
    }

    private fun readFailureMessage(result: HerStateReadResult): String = result.describeFailure()

    fun clearError() {
        error = null
    }

    fun reload() {
        if (streaming || busyLabel != null) return
        error = null
        load(force = true)
    }

    fun restoreQuarantine(quarantineId: String, targetScopeId: String, reason: String) {
        scope.launch {
            val access = localAccess()
            if (access == null) {
                handleCommitResult(HerStateCommitResult.PermissionDenied("本地业主权限不可用"))
                return@launch
            }
            val result = quarantineManager.restore(
                access = access,
                quarantineId = quarantineId,
                targetScopeId = targetScopeId,
                reason = reason
            )
            handleCommitResult(result)
            if (result is HerStateCommitResult.Committed) {
                migrationReport = withContext(Dispatchers.IO) {
                    migrationAuditStore.read().getOrElse { HerMigrationJournalFile() }
                }
                scheduleVectorBackfill()
            }
        }
    }

    fun softDeleteQuarantine(quarantineId: String, reason: String) {
        scope.launch {
            val access = localAccess()
            if (access == null) {
                handleCommitResult(HerStateCommitResult.PermissionDenied("本地业主权限不可用"))
                return@launch
            }
            handleCommitResult(
                quarantineManager.softDelete(access, quarantineId, reason)
            )
        }
    }

    fun purgeQuarantine(quarantineId: String, reason: String) {
        scope.launch {
            val access = localAccess()
            if (access == null) {
                handleCommitResult(HerStateCommitResult.PermissionDenied("本地业主权限不可用"))
                return@launch
            }
            handleCommitResult(
                quarantineManager.purge(access, quarantineId, reason)
            )
        }
    }

    /** 后台服务写入了 QQ 消息时，让已经打开的「她」页面跟上；不打断正在进行的回复。 */
    fun refreshFromDisk() {
        if (!loaded || streaming || busyLabel != null) return
        scope.launch {
            val latest = coordinator.snapshot()
            if (!streaming && busyLabel == null) {
                when (latest) {
                    is HerStateReadResult.Success -> {
                        if (latest.state != state) state = latest.state
                        runCatching { refreshReflexEntries() }
                    }
                    is HerStateReadResult.DecryptionFailed,
                    is HerStateReadResult.JsonParseFailed,
                    is HerStateReadResult.Corrupted,
                    is HerStateReadResult.UnsupportedVersion,
                    is HerStateReadResult.MigrationFailed -> {
                        error = "读取状态失败，已停止写入：" + readFailureMessage(latest)
                    }
                    HerStateReadResult.NotFound -> Unit
                }
            }
        }
    }

    fun apiKeySaved(): Boolean = apiKey.isNotBlank()

    fun currentApiKey(): String = apiKey

    fun qqSecretSaved(): Boolean = qqAppSecret.isNotBlank()

    fun saveCloud(cloud: HerCloudConfig, newApiKey: String) {
        if (newApiKey.isNotBlank()) apiKey = newApiKey.trim()
        val previousModel = state.settings.cloud.embeddingModel
        scope.launch {
            val access = localAccess()
            if (access == null) {
                handleCommitResult(HerStateCommitResult.PermissionDenied("本地业主管理权限不可用"))
                return@launch
            }
            val result = coordinator.updateSettings(access, "saveCloud") {
                it.copy(cloud = cloud)
            }
            handleCommitResult(result)
            if (result is HerStateCommitResult.Committed) {
                persistSecrets()
                if (previousModel != cloud.embeddingModel) {
                    vectorEpoch++
                    PrologueHerStores.vectorCache = HerVectorCache(embeddingModel = cloud.embeddingModel)
                    PrologueHerStore.clearVectors(appContext)
                }
                scheduleVectorBackfill()
            }
        }
    }

    fun saveApiKey(key: String) {
        apiKey = key.trim()
        persistSecrets()
    }

    fun saveQQConfig(config: HerQQConfig, newSecret: String) {
        if (newSecret.isNotBlank()) qqAppSecret = newSecret.trim()
        scope.launch {
            val access = localAccess()
            if (access == null) {
                handleCommitResult(HerStateCommitResult.PermissionDenied("本地业主管理权限不可用"))
                return@launch
            }
            val result = coordinator.updateSettings(access, "saveQQConfig") {
                val background = it.backgroundEnabled || config.enabled
                it.copy(
                    qq = config,
                    backgroundEnabled = background
                )
            }
            handleCommitResult(result)
            if (result is HerStateCommitResult.Committed) {
                persistSecrets()
                syncService(reloadQq = true)
            }
        }
    }

    /**
     * Local owner starts a QQ private pairing session. The returned command is
     * shown once in UI and never persisted or logged in plaintext.
     */
    fun createQqPairingSession(onResult: (HerPairingCreateOutcome) -> Unit) {
        scope.launch {
            val access = localAccess()
            if (access == null) {
                val rejected = HerPairingCreateOutcome.Rejected("local_owner_unavailable")
                error = "生成 QQ 配对码失败：" + herPairingFailureMessage("local_owner_unavailable")
                onResult(rejected)
                return@launch
            }
            val outcome = coordinator.createQqPairingSession(access)
            if (outcome is HerPairingCreateOutcome.Created) {
                val snapshot = coordinator.snapshot()
                if (snapshot is HerStateReadResult.Success) state = snapshot.state
                error = null
            } else if (outcome is HerPairingCreateOutcome.Rejected) {
                error = "生成 QQ 配对码失败：" +
                    herPairingFailureMessage(outcome.reason, outcome.retryAfterMs)
            }
            onResult(outcome)
        }
    }

    /** Local owner confirms the actual QQ channel identity after sending the PAIR command. */
    fun confirmQqPendingBinding(bindingId: String) {
        scope.launch {
            val access = localAccess()
            if (access == null) {
                handleCommitResult(HerStateCommitResult.PermissionDenied("local_owner_unavailable"))
                return@launch
            }
            handleCommitResult(coordinator.confirmQqPendingBinding(access, bindingId))
        }
    }

    /** Local owner rejects a pending QQ binding; it is revoked without touching private data. */
    fun rejectQqPendingBinding(bindingId: String) {
        scope.launch {
            val access = localAccess()
            if (access == null) {
                handleCommitResult(HerStateCommitResult.PermissionDenied("local_owner_unavailable"))
                return@launch
            }
            handleCommitResult(coordinator.revokeBinding(access, bindingId, "local_owner_rejected"))
        }
    }

    fun setBehaviorEnabled(enabled: Boolean) {
        scope.launch {
            val access = localAccess()
            if (access == null) {
                handleCommitResult(HerStateCommitResult.PermissionDenied("本地业主管理权限不可用"))
                return@launch
            }
            val result = coordinator.setBehaviorEnabled(access, enabled, System.currentTimeMillis())
            handleCommitResult(result)
            if (result is HerStateCommitResult.Committed) syncService(reloadQq = true)
        }
    }

    fun setOutreachOptOut(scopeId: String, optOut: Boolean, reason: String = "user_refusal") {
        scope.launch {
            val access = localAccess()
            if (access == null) {
                handleCommitResult(HerStateCommitResult.PermissionDenied("本地业主管理权限不可用"))
                return@launch
            }
            val result = coordinator.setOutreachOptOut(
                access = access,
                scopeId = scopeId,
                optOut = optOut,
                source = "ui",
                reason = reason,
                now = System.currentTimeMillis()
            )
            handleCommitResult(result)
            if (result is HerStateCommitResult.Committed) syncService(reloadQq = true)
        }
    }

    fun checkUnknownDispatches() {
        scope.launch {
            val access = localAccess()
            if (access == null) {
                handleCommitResult(HerStateCommitResult.PermissionDenied("本地业主管理权限不可用"))
                return@launch
            }
            handleCommitResult(coordinator.checkUnknownDispatches(access, System.currentTimeMillis()))
        }
    }

    fun isolateUnknown(actionId: String) {
        scope.launch {
            val access = localAccess()
            if (access == null) {
                handleCommitResult(HerStateCommitResult.PermissionDenied("本地业主管理权限不可用"))
                return@launch
            }
            val result = coordinator.isolateUnknown(access, actionId, "manual_review", System.currentTimeMillis())
            handleCommitResult(result)
            if (result is HerStateCommitResult.Committed) syncService(reloadQq = true)
        }
    }

    fun markUnknownUnresolved(actionId: String) {
        scope.launch {
            val access = localAccess()
            if (access == null) {
                handleCommitResult(HerStateCommitResult.PermissionDenied("本地业主管理权限不可用"))
                return@launch
            }
            val now = System.currentTimeMillis()
            val revision = coordinator.currentRevision()
            if (revision == null) {
                handleCommitResult(HerStateCommitResult.PermissionDenied("state_unavailable"))
                return@launch
            }
            when (val issued = coordinator.issueOwnerUnknownAuthorization(
                access, actionId, HER_UNKNOWN_REVIEW_OUTCOME_UNRESOLVED,
                "manual_review", revision, now
            )) {
                is HerOwnerUnknownIssueResult.Rejected -> handleCommitResult(issued.result)
                is HerOwnerUnknownIssueResult.Issued -> handleCommitResult(
                    coordinator.reviewUnknownByOwner(access, issued.authorization, revision, now)
                )
            }
        }
    }

    fun endUnknownIntention(intentionId: String) {
        scope.launch {
            val access = localAccess()
            if (access == null) {
                handleCommitResult(HerStateCommitResult.PermissionDenied("本地业主管理权限不可用"))
                return@launch
            }
            val result = coordinator.endUnknownIntention(access, intentionId, "manual_review", System.currentTimeMillis())
            handleCommitResult(result)
            if (result is HerStateCommitResult.Committed) syncService(reloadQq = true)
        }
    }

    fun saveSettings(settings: HerSettings) {
        scope.launch {
            val access = localAccess()
            if (access == null) {
                handleCommitResult(HerStateCommitResult.PermissionDenied("本地业主管理权限不可用"))
                return@launch
            }
            val result = coordinator.updateSettings(access, "saveSettings") { settings }
            handleCommitResult(result)
            if (result is HerStateCommitResult.Committed) syncService(reloadQq = true)
        }
    }

    /** 只保存调试开关/测试模式，不重启常驻服务。 */
    fun saveDebug(config: HerDebugConfig) {
        scope.launch {
            val access = localAccess()
            if (access == null) {
                handleCommitResult(HerStateCommitResult.PermissionDenied("本地业主管理权限不可用"))
                return@launch
            }
            val result = coordinator.updateSettings(access, "saveDebug") {
                it.copy(
                    debug = config.copy(
                        mode = config.mode.trim().uppercase()
                            .takeIf { mode -> mode in HER_DEBUG_MODES }
                            ?: HER_DEBUG_MODE_NORMAL
                    )
                )
            }
            handleCommitResult(result)
        }
    }

    private fun syncService(reloadQq: Boolean = false) {
        PrologueHerMemoryWorkScheduler.applyBackgroundSetting(
            appContext, state.settings.backgroundEnabled
        )
        if (state.settings.backgroundEnabled) {
            if (reloadQq) PrologueHerService.reload(appContext)
            else PrologueHerService.start(appContext)
        } else {
            PrologueHerService.stop(appContext)
        }
    }

    private fun persistSecrets() {
        scope.launch(Dispatchers.IO) {
            PrologueHerStore.saveSecrets(
                appContext,
                HerSecrets(apiKey = apiKey, qqAppSecret = qqAppSecret)
            )
        }
    }

    fun savePersona(
        persona: HerPersona,
        onResult: (HerStateCommitResult) -> Unit = {}
    ) {
        scope.launch {
            val access = localAccess()
            if (access == null) {
                val denied = HerStateCommitResult.PermissionDenied("本地业主管理权限不可用")
                handleCommitResult(denied)
                onResult(denied)
                return@launch
            }
            val result = coordinator.updatePersona(access, "savePersona") { persona }
            handleCommitResult(result)
            onResult(result)
        }
    }

    // ---------- 风格样本 / 审核 ----------

    fun addSample(sample: HerDialogueSample) {
        scope.launch {
            val result = createCharacterSample(sample)
            if (result is HerStateCommitResult.Committed && sample.sampleClass != HER_SAMPLE_CLASS_UNKNOWN) {
                scheduleVectorBackfill()
            }
        }
    }

    fun updateSample(sample: HerDialogueSample) {
        scope.launch {
            val currentSample = state.dialogueSamples.firstOrNull { it.id == sample.id }
            val safeSample = if (currentSample == null) sample else sample.copy(
                characterInstanceId = currentSample.characterInstanceId,
                sampleClass = currentSample.sampleClass,
                privacyStatus = currentSample.privacyStatus,
                scopeId = currentSample.scopeId,
                reviewStatus = currentSample.reviewStatus,
                reviewedAt = currentSample.reviewedAt,
                reviewedBy = currentSample.reviewedBy,
                reviewBasis = currentSample.reviewBasis,
                provenanceStatus = currentSample.provenanceStatus,
                provenanceEvidenceId = currentSample.provenanceEvidenceId,
                source = currentSample.source
            )
            val result = commitCharacterSamples("updateSample") { samples ->
                samples.map { if (it.id == safeSample.id) safeSample else it }
            }
            if (result is HerStateCommitResult.Committed) scheduleVectorBackfill()
        }
    }

    fun deleteSample(id: String) {
        scope.launch {
            val access = localAccess()
            if (access == null) {
                handleCommitResult(HerStateCommitResult.PermissionDenied("本地业主权限不可用"))
                return@launch
            }
            val result = coordinator.deleteCharacterSample(
                access = access,
                characterInstanceId = access.characterInstanceId,
                sampleId = id,
                reason = "deleteSample"
            )
            handleCommitResult(result)
            if (result is HerStateCommitResult.Committed) scheduleVectorBackfill()
        }
    }

    fun setSampleReview(id: String, status: String, basis: String = "owner review") {
        if (status !in setOf("candidate", "approved", "rejected")) return
        scope.launch {
            val result = reviewCharacterSample(id, status, basis)
            if (result is HerStateCommitResult.Committed) scheduleVectorBackfill()
        }
    }

    fun classifySample(id: String, sampleClass: String, privacyStatus: String) {
        scope.launch {
            val access = localAccess()
            if (access == null) {
                handleCommitResult(HerStateCommitResult.PermissionDenied("本地业主权限不可用"))
                return@launch
            }
            val result = coordinator.classifyCharacterSample(
                access = access,
                characterInstanceId = access.characterInstanceId,
                sampleId = id,
                sampleClass = sampleClass,
                privacyStatus = privacyStatus
            )
            handleCommitResult(result)
            if (result is HerStateCommitResult.Committed) scheduleVectorBackfill()
        }
    }

    /** 先完整解析校验，再一次性写入；失败不改旧样本。 */
    fun importSamplesText(
        text: String,
        evaluation: Boolean = false,
        onDone: (Boolean, String?) -> Unit
    ) {
        val parsed = runCatching { PrologueHerSampleImport.parseJsonl(text) }
        val samples = parsed.getOrNull()
        if (samples == null) {
            onDone(false, parsed.exceptionOrNull()?.message ?: "导入失败")
            return
        }
        scope.launch {
            var added = 0
            val result = if (evaluation) {
                commitState("importSamples") { current ->
                    val merge = PrologueHerSampleImport.merge(current.evaluationSamples, samples)
                    added = merge.added
                    current.copy(evaluationSamples = merge.samples)
                }
            } else {
                commitCharacterSamples("importSamples") { currentSamples ->
                    val merge = PrologueHerSampleImport.merge(currentSamples, samples)
                    added = merge.added
                    merge.samples
                }
            }
            if (result is HerStateCommitResult.Committed) {
                if (!evaluation) scheduleVectorBackfill()
                onDone(true, "已导入 $added 条" + if (evaluation) "负例（不进入检索）" else "样本")
            } else {
                onDone(false, error ?: "导入失败")
            }
        }
    }

    fun importSamplesFromUri(
        uri: Uri,
        evaluation: Boolean = false,
        onDone: (Boolean, String?) -> Unit
    ) {
        scope.launch {
            val text = withContext(Dispatchers.IO) {
                runCatching {
                    appContext.contentResolver.openInputStream(uri)?.use { input ->
                        input.readBytes().toString(Charsets.UTF_8)
                    }
                }.getOrNull()
            }
            if (text == null) {
                onDone(false, "读取文件失败")
                return@launch
            }
            importSamplesText(text, evaluation, onDone)
        }
    }

    fun addMemory(
        content: String,
        kind: String = "fact",
        importance: Int = 3,
        confirmed: Boolean = true
    ) {
        if (content.isBlank()) return
        scope.launch {
            val access = localAccess()
            if (access == null) {
                handleCommitResult(HerStateCommitResult.PermissionDenied("本地业主读取权限不可用"))
                return@launch
            }
            handleCommitResult(memoryManager.addMemory(access, content, kind, importance, confirmed))
        }
    }

    fun decideMemoryProposal(id: String, accept: Boolean) {
        scope.launch {
            val access = localAccess()
            if (access == null) {
                handleCommitResult(HerStateCommitResult.PermissionDenied("本地业主读取权限不可用"))
                return@launch
            }
            handleCommitResult(
                coordinator.decideMemoryProposal(
                    access = access,
                    proposalId = id,
                    accept = accept,
                    reason = if (accept) "reviewed" else "user rejected"
                )
            )
        }
    }

    /** Soft revoke: keeps history/revisions so the memory is not recalled. */
    fun deleteMemory(id: String) {
        scope.launch {
            val access = localAccess()
            if (access == null) {
                handleCommitResult(HerStateCommitResult.PermissionDenied("本地业主读取权限不可用"))
                return@launch
            }
            handleCommitResult(memoryManager.revokeMemory(access, id, "user revoked"))
        }
    }

    /** Hard erasure: removes the memory and all direct/derived references and backups. */
    fun eraseMemoryPermanently(
        id: String,
        onResult: (HerStateCommitResult) -> Unit = {}
    ) {
        scope.launch {
            val access = localAccess()
            if (access == null) {
                val denied = HerStateCommitResult.PermissionDenied("本地业主读取权限不可用")
                handleCommitResult(denied)
                onResult(denied)
                return@launch
            }
            val result = coordinator.eraseMemory(access, id, "user_erasure")
            handleCommitResult(result)
            onResult(result)
        }
    }

    fun confirmMemory(
        id: String,
        confirmed: Boolean,
        onResult: (HerStateCommitResult) -> Unit = {}
    ) {
        scope.launch {
            val access = localAccess()
            if (access == null) {
                val denied = HerStateCommitResult.PermissionDenied("本地业主读取权限不可用")
                handleCommitResult(denied)
                onResult(denied)
                return@launch
            }
            val result = memoryManager.confirmMemory(access, id, confirmed)
            handleCommitResult(result)
            onResult(result)
        }
    }

    fun updateMemory(
        id: String,
        content: String,
        kind: String,
        importance: Int,
        confirmed: Boolean = true,
        onResult: (HerStateCommitResult) -> Unit = {}
    ) {
        scope.launch {
            val access = localAccess()
            if (access == null) {
                val denied = HerStateCommitResult.PermissionDenied("本地业主读取权限不可用")
                handleCommitResult(denied)
                onResult(denied)
                return@launch
            }
            val result = memoryManager.updateMemory(access, id, content, kind, importance, confirmed)
            handleCommitResult(result)
            onResult(result)
        }
    }

    fun applyPendingSelf(note: String = "") {
        val pending = pendingSelf ?: return
        if (pending.content.isBlank()) return
        scope.launch {
            val access = localAccess()
            if (access == null) {
                handleCommitResult(HerStateCommitResult.PermissionDenied("本地业主读取权限不可用"))
                return@launch
            }
            val result = memoryManager.recordSelfVersion(access, pending, note)
            handleCommitResult(result)
            if (result is HerStateCommitResult.Committed) pendingSelf = null
        }
    }

    fun discardPendingSelf() {
        pendingSelf = null
    }

    // ---------- 正常聊天：1 次 Query Embedding + 2 次 LLM ----------

    /** 发送一条对话。UI 负责把输入框清空；这里保证不重复提交并保存。 */
    fun sendMessage(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty() || streaming) return
        error = null
        if (!PrologueHerAi.isConfigured(state)) {
            error = "请先在设定 → AI 连接里开启并填写 Base URL / 模型"
            return
        }
        var baseState = state
        val now = System.currentTimeMillis()
        val userMessage = HerChatMessage(role = "user", content = trimmed, createdAt = now)
        val assistantMessage = HerChatMessage(role = "assistant", content = "", createdAt = now + 1)
        streaming = true
        val debugConfig = baseState.settings.debug
        val trace = if (debugConfig.enabled) {
            HerDebugTrace(
                traceId = PrologueHerDebugStore.newTraceId(),
                startedAt = now,
                channel = "local",
                mode = debugConfig.mode,
                promptVersion = HER_PROMPT_VERSION,
                chatModel = baseState.settings.cloud.model,
                decisionModel = baseState.settings.cloud.decisionModel.trim()
                    .ifBlank { baseState.settings.cloud.model },
                embeddingModel = baseState.settings.cloud.embeddingModel.ifBlank { "BAAI/bge-m3" },
                userInput = trimmed,
                // Never seed DebugTrace with unfiltered messages; it is filled only
                // after localAccess() succeeds, using channel/conversation + Scope filters.
                contextBefore = emptyList(),
                dynamicStateBefore = baseState.dynamicState
            ).also { it.writeGuardSequence = PrologueHerDebugStore.nextWriteSequence() }
        } else null
        trace?.contextMessageIds = (trace?.contextMessageIds.orEmpty() + assistantMessage.id).distinct()
        streamJob = scope.launch {
            val builder = StringBuilder()
            var committed = false
            var terminalCommit = false
            var currentStage = "init"
            var samples: List<HerDialogueSample> = emptyList()
            var recall = HerRecall()
            fun addPhase(phase: HerDebugPhase) {
                val current = trace ?: return
                current.phases = current.phases + phase
            }
            try {
                val access = localAccess()
                if (access == null) {
                    trace?.let {
                        it.accessChannelType = HER_CHANNEL_LOCAL
                        it.accessGranted = false
                        it.accessFailureReason = "本地业主读取权限不可用"
                    }
                    throw IllegalStateException("本地业主读取权限不可用")
                }
                PrologueHerPrivateTurnGate.withTurn(access.scopeId.orEmpty()) {
                baseState = (coordinator.snapshot() as? HerStateReadResult.Success)?.state ?: baseState
                trace?.let {
                    it.dynamicStateBefore = baseState.dynamicState
                    it.scopeId = access.scopeId.orEmpty()
                    it.characterInstanceId = access.characterInstanceId
                    it.accessChannelType = HER_CHANNEL_LOCAL
                    it.accessBindingStatus = access.bindingStatus
                    it.accessGranted = true
                    it.accessFailureReason = ""
                }
                trace?.contextBefore = debugContextBefore(baseState, access)
                currentStage = "persist_user"
                val initial = commitState("sendMessage.start") {
                    it.withMessage(userMessage).withMessage(assistantMessage)
                }
                if (initial !is HerStateCommitResult.Committed) {
                    terminalCommit = true
                    throw IllegalStateException(error ?: "无法保存用户消息")
                }

                // 1 次 Query Embedding；失败自动降级关键词。
                currentStage = "embedding"
                val embeddingStarted = System.currentTimeMillis()
                val embedding = if (PrologueHerAi.requiresEmbedding(baseState)) {
                    PrologueHerVector.embedDetailed(baseState, apiKey, trimmed)
                } else {
                    HerEmbeddingCall(
                        requested = false,
                        success = false,
                        durationMs = 0L,
                        model = baseState.settings.cloud.embeddingModel
                    )
                }
                val queryVector = embedding.vector
                addPhase(
                    HerDebugPhase(
                        name = "embedding",
                        startedAt = embeddingStarted,
                        durationMs = embedding.durationMs,
                        success = embedding.success,
                        error = embedding.error,
                        degraded = embedding.requested && !embedding.success,
                        detail = if (!embedding.requested) {
                            "未请求（向量检索关闭或文本为空）"
                        } else {
                            embedding.model
                        }
                    )
                )
                currentStage = "retrieval"
                val recallStarted = System.currentTimeMillis()
                val history = baseState.contextMessages(access)
                    .takeLast(HER_CHAT_CONTEXT_TURNS)
                trace?.contextMessageIds = (history.map { it.id } + userMessage.id).distinct()
                val recallResult = PrologueHerRetrieval.recallWithAudit(
                    baseState, access, trimmed, queryVector
                )
                recall = recallResult.recall
                trace?.recallAudit = recallResult.audit
                addPhase(
                    HerDebugPhase(
                        name = "retrieval",
                        startedAt = recallStarted,
                        durationMs = System.currentTimeMillis() - recallStarted,
                        success = true,
                        detail = "memories=${recall.memories.size}, events=${recall.events.size}"
                    )
                )
                // 第 1 次 LLM：结构化决策。
                currentStage = "decision"
                val decisionCall = PrologueHerAi.decideDetailed(
                    state = baseState,
                    apiKey = apiKey,
                    query = trimmed,
                    history = history,
                    dynamic = baseState.dynamicState,
                    recall = recall,
                    access = access
                )
                val decision = decisionCall.decision
                addPhase(
                    HerDebugPhase(
                        name = "decision_llm",
                        startedAt = System.currentTimeMillis() - decisionCall.durationMs,
                        durationMs = decisionCall.durationMs,
                        success = decisionCall.llmSuccess && decisionCall.parseValid,
                        error = decisionCall.error,
                        degraded = !decisionCall.llmSuccess || !decisionCall.parseValid ||
                            decisionCall.warnings.isNotEmpty(),
                        detail = when {
                            !decisionCall.llmSuccess || !decisionCall.parseValid -> "使用默认决策"
                            decisionCall.warnings.isNotEmpty() ->
                                "JSON 有效，warnings=${decisionCall.warnings.size}"
                            else -> "JSON 有效"
                        }
                    )
                )
                val projected = PrologueHerStateEngine.project(baseState.dynamicState, decision, now)
                // decision.recall 现在真正控制记忆/事件是否注入正式回复。
                val effectiveRecall = if (!decision.recallExplicit || decision.recall) recall else recall.preservingExplicitUserFacts()
                // 1.7.0: apply the user input event once, before generation, from the latest
                // authoritative State. Reply failure/cancel cannot erase this emotion state.
                val cognitionResult = coordinator.applyCognitionInput(
                    access = access,
                    eventId = "local:${userMessage.id}",
                    text = trimmed,
                    appraisal = decision.cognitive,
                    recalledMemoryIds = effectiveRecall.memories.map { it.id },
                    recalledEventIds = effectiveRecall.events.map { it.id },
                    sourceMessageId = userMessage.id,
                    now = now
                )
                if (cognitionResult is HerStateCommitResult.Committed) {
                    handleCommitResult(cognitionResult)
                }
                val latestCognitionState = (cognitionResult as? HerStateCommitResult.Committed)?.state ?: baseState
                trace?.let {
                    it.decision = decision.toDebugDecision()
                    it.decisionRequest = decisionCall.request.map { message -> message.toDebugMessage() }
                    it.decisionRaw = decisionCall.raw
                    it.decisionFallback = !decisionCall.llmSuccess || !decisionCall.parseValid
                    it.decisionWarnings = decisionCall.warnings
                    it.stateProjected = projected
                    it.cognition = PrologueHerCognition.trace(
                        latestCognitionState, access, now, decision.cognitive,
                        effectiveRecall.memories.map { memory -> memory.id }
                    )
                    it.recall = HerDebugRecall(
                        memories = effectiveRecall.memories,
                        events = effectiveRecall.events
                    )
                }
                // 根据决策和调试模式选择真正注入的样本。
                currentStage = "sample_selection"
                val selectionStarted = System.currentTimeMillis()
                val selection = PrologueHerRetrieval.chooseSamples(
                    state = baseState,
                    access = access,
                    query = trimmed,
                    decision = decision,
                    queryVector = queryVector,
                    debug = debugConfig
                )
                samples = selection.injected
                addPhase(
                    HerDebugPhase(
                        name = "sample_selection",
                        startedAt = selectionStarted,
                        durationMs = System.currentTimeMillis() - selectionStarted,
                        success = true,
                        degraded = selection.fixedMissing.isNotEmpty(),
                        detail = buildString {
                            append("mode=").append(debugConfig.mode)
                            append(", injected=").append(selection.injected.size)
                            append(", candidates=").append(selection.candidates.size)
                            if (selection.fixedMissing.isNotEmpty()) {
                                append(", fixedMissing=")
                                    .append(selection.fixedMissing.joinToString(","))
                            }
                        }
                    )
                )
                trace?.let {
                    it.sampleCandidates = selection.candidates
                    it.injectedSamples = selection.injected.map { sample -> sample.toDebugSample() }
                    it.fixedSampleRequested = selection.fixedRequested
                    it.fixedSampleMissing = selection.fixedMissing
                }
                currentStage = "build_request"
                // 第 2 次 LLM：正式回复，使用投影后的即时状态。
                val builtPrompt = PrologueHerAi.buildFormalMessagesBudgeted(
                    state = latestCognitionState,
                    query = trimmed,
                    userImages = emptyList(),
                    history = history,
                    dynamic = projected,
                    recall = effectiveRecall,
                    samples = samples,
                    decision = decision,
                    access = access
                )
                val messages = builtPrompt.messages
                trace?.let {
                    it.promptBudget = builtPrompt.budget
                    it.decisionPromptBudget = decisionCall.promptBudget
                    it.promptVersion = HER_PROMPT_VERSION
                    it.chatModel = baseState.settings.cloud.model
                    it.embeddingModel = baseState.settings.cloud.embeddingModel.ifBlank { "BAAI/bge-m3" }
                    it.generationRequest = HerDebugGenerationRequest(
                        promptVersion = HER_PROMPT_VERSION,
                        persona = baseState.persona.toDebugPersona(),
                        dynamicState = projected,
                        memories = effectiveRecall.memories,
                        events = effectiveRecall.events,
                        samples = samples.map { sample -> sample.toDebugSample() },
                        context = history.map { message -> message.toDebugMessage() },
                        decision = decision.toDebugDecision(),
                        messages = messages.map { message -> message.toDebugMessage() },
                        imageCount = 0
                    )
                }
                currentStage = "generation"
                val generationStarted = System.currentTimeMillis()
                var firstTokenMs: Long? = null
                try {
                    PrologueHerAi.streamFormalReply(latestCognitionState, apiKey, messages).collect { delta ->
                        if (firstTokenMs == null) {
                            firstTokenMs = System.currentTimeMillis() - generationStarted
                        }
                        builder.append(delta)
                        updateDisplayOnly { current ->
                            current.copy(
                                messages = current.messages.map {
                                    if (it.id == assistantMessage.id) it.copy(content = builder.toString()) else it
                                }
                            )
                        }
                    }
                } catch (e: Throwable) {
                    addPhase(
                        HerDebugPhase(
                            name = "generation_llm",
                            startedAt = generationStarted,
                            durationMs = System.currentTimeMillis() - generationStarted,
                            success = false,
                            error = e.message ?: "生成请求失败",
                            firstTokenMs = firstTokenMs
                        )
                    )
                    throw e
                }
                val content = builder.toString().trim()
                addPhase(
                    HerDebugPhase(
                        name = "generation_llm",
                        startedAt = generationStarted,
                        durationMs = System.currentTimeMillis() - generationStarted,
                        success = content.isNotEmpty(),
                        error = if (content.isEmpty()) "模型没有返回内容" else null,
                        firstTokenMs = firstTokenMs
                    )
                )
                if (content.isEmpty()) {
                    terminalCommit = true
                    withContext(NonCancellable) {
                        commitState("sendMessage.empty") { current ->
                            current.copy(messages = current.messages.filterNot { it.id == assistantMessage.id })
                        }
                    }
                    error = "模型没有返回内容"
                    trace?.let {
                        it.status = "failed"
                        it.failureStage = "generation"
                        it.error = "模型没有返回内容"
                        it.stateCommitted = false
                    }
                } else {
                    val successAt = System.currentTimeMillis()
                    val recalledMemoryIds = effectiveRecall.memories.map { it.id }.toSet()
                    val recalledEventIds = effectiveRecall.events.map { it.id }.toSet()
                    val usedSampleIds = samples.map { it.id }.toSet()
                    val result = commitState("sendMessage.reply") { current ->
                        val latestProjected = PrologueHerStateEngine.project(
                            current.dynamicState,
                            decision,
                            successAt
                        )
                        val committedState = PrologueHerStateEngine.commit(latestProjected, successAt)
                        val localScope = current.localPrivateScopeId()
                        val next = current.copy(
                            messages = current.messages.map {
                                if (it.id == assistantMessage.id) it.copy(content = content) else it
                            },
                            dynamicState = committedState,
                            memories = current.memories.map {
                                if (it.id in recalledMemoryIds && it.scopeId == localScope) {
                                    it.copy(lastUsedAt = successAt, updatedAt = successAt)
                                } else it
                            },
                            events = current.events.map {
                                if (it.id in recalledEventIds && it.scopeId == localScope) {
                                    it.copy(updatedAt = successAt)
                                } else it
                            }
                        )
                        val scopeIdForCognition = localScope.orEmpty()
                        PrologueHerCognition.noteAgency(
                            PrologueHerCognition.markUnderstood(next, scopeIdForCognition, successAt),
                            scopeIdForCognition, "reply", "完成一次回应", true, successAt,
                            sourceMessageId = userMessage.id
                        )
                    }
                    terminalCommit = true
                    if (result is HerStateCommitResult.Committed) {
                        committed = true
                        trace?.let {
                            it.reply = content
                            it.stateCommitted = true
                            it.stateAfterCommit = result.state.dynamicState
                            it.usedMemoryIds = recalledMemoryIds.toList()
                            it.usedEventIds = recalledEventIds.toList()
                            it.usedSampleIds = usedSampleIds.toList()
                            it.status = "completed"
                        }
                        usedSampleIds.forEach { sampleId ->
                            coordinator.recordSampleUsage(access, sampleId)
                        }
                    } else {
                        val message = "回复保存失败，状态未提交：" + (error ?: "未知错误")
                        withContext(NonCancellable) {
                            commitState("sendMessage.reply_failed") { current ->
                                current.copy(
                                    messages = current.messages.filterNot { it.id == assistantMessage.id }
                                )
                            }
                        }
                        error = message
                        trace?.let {
                            it.reply = content
                            it.status = "failed"
                            it.failureStage = "persist"
                            it.error = message
                            it.stateCommitted = false
                        }
                    }
                }
                }
            } catch (e: CancellationException) {
                terminalCommit = true
                val partial = builder.toString().trim()
                withContext(NonCancellable) {
                    if (partial.isNotEmpty()) {
                        commitState("sendMessage.partial") { current ->
                            current.copy(
                                messages = current.messages.map {
                                    if (it.id == assistantMessage.id) it.copy(content = partial) else it
                                }
                            )
                        }
                    } else {
                        commitState("sendMessage.cancelled") { current ->
                            current.copy(messages = current.messages.filterNot { it.id == assistantMessage.id })
                        }
                    }
                }
                trace?.let {
                    it.status = "cancelled"
                    it.failureStage = currentStage
                    it.reply = partial
                    it.replyPartial = partial.isNotBlank()
                    it.stateCommitted = partial.isNotEmpty()
                }
                throw e
            } catch (e: Throwable) {
                terminalCommit = true
                val message = e.message ?: "请求失败"
                withContext(NonCancellable) {
                    commitState("sendMessage.fail") { current ->
                        current.copy(messages = current.messages.filterNot { it.id == assistantMessage.id })
                    }
                }
                error = message
                trace?.let {
                    it.status = "failed"
                    it.failureStage = currentStage
                    it.error = message
                    it.reply = builder.toString().trim()
                    it.replyPartial = it.reply.isNotBlank()
                    it.stateCommitted = false
                }
            } finally {
                if (!terminalCommit) {
                    val partial = builder.toString().trim()
                    withContext(NonCancellable) {
                        if (partial.isNotEmpty()) {
                            commitState("sendMessage.partial") { current ->
                                current.copy(
                                    messages = current.messages.map {
                                        if (it.id == assistantMessage.id) it.copy(content = partial) else it
                                    }
                                )
                            }
                        } else {
                            commitState("sendMessage.cancelled") { current ->
                                current.copy(messages = current.messages.filterNot { it.id == assistantMessage.id })
                            }
                        }
                    }
                }
                streaming = false
                streamJob = null
                trace?.let {
                    it.finishedAt = System.currentTimeMillis()
                    if (it.status == "running") {
                        it.status = if (committed) "completed" else "failed"
                        if (!committed && it.failureStage == null) it.failureStage = currentStage
                    }
                    PrologueHerDebugStore.recordAsync(appContext, it)
                }
                if (committed) {
                    launchBackgroundAfterReply(trimmed)
                }
            }
        }
    }

    private fun launchBackgroundAfterReply(query: String) {
        scope.launch {
            val access = localAccess() ?: return@launch
            backgroundMutex.withLock {
                runCatching { memoryManager.extract(access, apiKey) }
                runCatching { memoryManager.maybeGenerateReflection(access, apiKey) }
            }
            refreshFromDisk()
        }
    }

    /** 后台补算文档向量；不会为任何未通过 SamplePolicy 的样本建立缓存。 */
    private suspend fun backfillVectors(
        snapshot: HerState,
        allowEmptySave: Boolean = true,
        epoch: Long = vectorEpoch
    ) {
        val cloud = snapshot.settings.cloud
        if (!cloud.embeddingEnabled || cloud.embeddingModel.isBlank()) return
        val model = cloud.embeddingModel.ifBlank { "BAAI/bge-m3" }
        val cache = PrologueHerStores.vectorCache
        val updated = PrologueHerVectorBackfill.build(
            state = snapshot,
            current = cache,
            model = model
        ) { texts ->
            PrologueHerVector.embedBatch(snapshot, apiKey, texts)
        }.getOrNull() ?: return
        // A model switch/invalidation may happen while the network call is in flight.
        if (epoch != vectorEpoch) return
        if (updated.entries.isEmpty() && !allowEmptySave) return
        val persisted = PrologueHerStore.saveVectors(appContext, updated)
        if (persisted && epoch == vectorEpoch) {
            PrologueHerStores.vectorCache = updated
        }
    }

    /** 手动重建向量缓存。 */
    fun rebuildVectors() {
        if (busyLabel != null || streaming) return
        if (!PrologueHerAi.isConfigured(state)) {
            error = "请先在设定 → AI 连接里开启并填写模型"
            return
        }
        val snapshot = state
        busyLabel = "正在重建向量…"
        error = null
        scope.launch {
            try {
                backgroundMutex.withLock {
                    val model = snapshot.settings.cloud.embeddingModel.ifBlank { "BAAI/bge-m3" }
                    PrologueHerVectorSwitcher.rebuild(
                        state = snapshot,
                        model = model,
                        embedBatch = { texts -> PrologueHerVector.embedBatch(snapshot, apiKey, texts) },
                        persist = { candidate -> PrologueHerStore.saveVectors(appContext, candidate) },
                        commit = { candidate -> PrologueHerStores.vectorCache = candidate }
                    ).getOrThrow()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                error = e.message ?: "重建向量失败"
            } finally {
                busyLabel = null
            }
        }
    }

    fun stopStreaming() {
        streamJob?.cancel()
        streamJob = null
        streaming = false
    }

    /** 只清对话消息；人格、记忆、日记、设定和密钥全部保留。 */
    fun clearMessages() {
        streamJob?.cancel()
        streamJob = null
        streaming = false
        scope.launch {
            val access = localAccess()
            if (access == null) {
                handleCommitResult(HerStateCommitResult.PermissionDenied("本地业主读取权限不可用"))
                return@launch
            }
            val result = PrologueHerPrivateTurnGate.withTurn(access.scopeId.orEmpty()) {
                coordinator.updateWithAccess(
                    access = access,
                    reason = "clearMessages"
                ) { current, currentAccess ->
                    current.clearContextMessages(currentAccess)
                }
            }
            handleCommitResult(result)
        }
    }

    fun generateDiary() {
        if (busyLabel != null || streaming) return
        if (!PrologueHerAi.isConfigured(state)) {
            error = "请先在设定 → AI 连接里开启并填写模型"
            return
        }
        busyLabel = "正在写日记…"
        scope.launch {
            try {
                val access = localAccess()
                    ?: throw IllegalStateException("本地业主读取权限不可用")
                val current = (coordinator.snapshot() as? HerStateReadResult.Success)?.state
                    ?: throw IllegalStateException("读取状态失败")
                val day = LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE)
                val promptInput = PrologueHerScopePrompt.diaryInput(current, access, day)
                val transcript = promptInput.transcript
                if (transcript.isBlank()) {
                    error = "今天还没有可写日记的聊天"
                    return@launch
                }
                val system = "你是${current.persona.name.ifBlank { "她" }}。请以她的第一人称写一篇简短、自然、带一点私心的日记。只写日记正文，不要标题、不要 Markdown、不要解释。"
                val prompt = "日期：$day\n今天的聊天：\n$transcript\n\n请写今天的日记，约 150-300 字。"
                val content = PrologueHerAi.complete(current, apiKey, system, prompt)
                if (content.isNotBlank()) {
                    val result = memoryManager.upsertDiary(
                        access = access,
                        day = day,
                        content = content,
                        sourceMessageIds = promptInput.messages.map { it.id }
                    )
                    handleCommitResult(result)
                } else error = "日记没有生成出内容"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                error = e.message ?: "写日记失败"
            } finally {
                busyLabel = null
            }
        }
    }

    fun generateSelf() {
        if (busyLabel != null || streaming) return
        if (!PrologueHerAi.isConfigured(state)) {
            error = "请先在设定 → AI 连接里开启并填写模型"
            return
        }
        busyLabel = "正在整理自述…"
        scope.launch {
            try {
                val access = localAccess()
                    ?: throw IllegalStateException("本地业主读取权限不可用")
                val current = (coordinator.snapshot() as? HerStateReadResult.Success)?.state
                    ?: throw IllegalStateException("读取状态失败")
                val promptInput = PrologueHerScopePrompt.selfInput(current, access)
                val existing = promptInput.existing
                val diary = promptInput.diary
                val memoryLines = promptInput.memoryLines
                val eventLines = promptInput.eventLines
                val transcript = promptInput.transcript
                val system = "你在帮${current.persona.name.ifBlank { "她" }}整理一段“她眼中的自己”。第一人称，简短，像人会有的自我认识，避免空泛的 AI 自夸；只输出正文。"
                val prompt = buildString {
                    append("旧的自述：\n").append(existing.ifBlank { "（暂无）" }).append("\n\n")
                    if (diary.isNotBlank()) append("最近的日记：\n").append(diary).append("\n\n")
                    if (memoryLines.isNotBlank()) append("她记得的事：\n").append(memoryLines).append("\n\n")
                    if (eventLines.isNotBlank()) append("她经历的事：\n").append(eventLines).append("\n\n")
                    if (transcript.isNotBlank()) append("最近聊天：\n").append(transcript).append("\n\n")
                    append("请写一段新的自述，120-260 字。")
                }
                val content = PrologueHerAi.complete(current, apiKey, system, prompt)
                if (content.isNotBlank()) {
                    pendingSelf = HerPendingSelf(
                        content = content,
                        sourceMemoryIds = promptInput.sourceMemoryIds,
                        sourceEventIds = promptInput.sourceEventIds,
                        sourceDiaryId = promptInput.sourceDiaryId,
                        sourceMessageIds = promptInput.sourceMessageIds
                    )
                } else error = "自述没有生成出内容"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                error = e.message ?: "生成自述失败"
            } finally {
                busyLabel = null
            }
        }
    }

    /** 把最近对话整理成长期记忆和事件；只追加不重复的条目。 */
    fun extractMemories() {
        if (busyLabel != null || streaming) return
        if (!PrologueHerAi.isConfigured(state)) {
            error = "请先在设定 → AI 连接里开启并填写模型"
            return
        }
        busyLabel = "正在整理记忆…"
        error = null
        scope.launch {
            try {
                val access = localAccess() ?: throw IllegalStateException("本地业主读取权限不可用")
                val outcome = memoryManager.extract(access, apiKey, force = true)
                (coordinator.snapshot() as? HerStateReadResult.Success)?.let { state = it.state }
                if (outcome.message != null) error = outcome.message
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                error = e.message ?: "整理记忆失败"
            } finally {
                busyLabel = null
            }
        }
    }

    fun exportToUri(uri: Uri, onDone: (Boolean) -> Unit) {
        scope.launch {
            val snapshot = when (val result = coordinator.snapshot()) {
                is HerStateReadResult.Success -> result.state
                else -> {
                    error = "读取状态失败，无法导出：" + readFailureMessage(result)
                    onDone(false)
                    return@launch
                }
            }
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    appContext.contentResolver.openOutputStream(uri)?.use { output ->
                        PrologueHerStore.exportZip(appContext, snapshot, output)
                    } ?: false
                }.getOrDefault(false)
            }
            onDone(ok)
        }
    }

    fun importFromUri(uri: Uri, onDone: (Boolean, String?) -> Unit) {
        scope.launch {
            val start = when (val snapshot = coordinator.snapshot()) {
                is HerStateReadResult.Success -> snapshot.state.stateRevision
                else -> {
                    val message = "读取状态失败，无法导入：" + readFailureMessage(snapshot)
                    error = message
                    onDone(false, message)
                    return@launch
                }
            }
            val imported = withContext(Dispatchers.IO) {
                runCatching {
                    appContext.contentResolver.openInputStream(uri)?.use { input ->
                        val target = (coordinator.snapshot() as? HerStateReadResult.Success)?.state
                        PrologueHerStore.importZip(appContext, input, target)
                    }
                }.getOrNull()
            }
            if (imported == null) {
                onDone(false, "导入失败：不是有效的她资料包")
                return@launch
            }
            val access = localAccess()
            if (access == null) {
                val message = "本地业主管理权限不可用"
                error = message
                onDone(false, message)
                return@launch
            }
            val result = coordinator.restoreWithFence(
                access = access,
                reason = "importFromUri",
                newState = imported,
                expectedRevision = start,
                backupPrefix = "import"
            )
            if (result !is HerStateCommitResult.Committed) {
                val message = importFailureMessage(result)
                error = message
                onDone(false, message)
                return@launch
            }
            state = result.state
            loaded = true
            error = null
            withContext(Dispatchers.IO) {
                vectorEpoch++
                PrologueHerStore.clearVectors(appContext)
                PrologueHerStores.vectorCache = HerVectorCache(
                    embeddingModel = result.state.settings.cloud.embeddingModel
                )
                scheduleVectorBackfill()
            }
            onDone(true, null)
        }
    }

    fun exportZip(output: java.io.OutputStream) {
        scope.launch {
            val snapshot = when (val result = coordinator.snapshot()) {
                is HerStateReadResult.Success -> result.state
                else -> {
                    error = "读取状态失败，无法导出：" + readFailureMessage(result)
                    return@launch
                }
            }
            val ok = withContext(Dispatchers.IO) {
                PrologueHerStore.exportZip(appContext, snapshot, output)
            }
            if (!ok) error = "导出失败"
        }
    }

    fun importZip(input: java.io.InputStream, onDone: (Boolean, String?) -> Unit) {
        scope.launch {
            val start = when (val snapshot = coordinator.snapshot()) {
                is HerStateReadResult.Success -> snapshot.state.stateRevision
                else -> {
                    val message = "读取状态失败，无法导入：" + readFailureMessage(snapshot)
                    error = message
                    onDone(false, message)
                    return@launch
                }
            }
            val imported = PrologueHerStore.importZip(
                appContext, input,
                (coordinator.snapshot() as? HerStateReadResult.Success)?.state
            )
            if (imported == null) {
                onDone(false, "导入失败：不是有效的她资料包")
                return@launch
            }
            val access = localAccess()
            if (access == null) {
                val message = "本地业主管理权限不可用"
                error = message
                onDone(false, message)
                return@launch
            }
            val result = coordinator.restoreWithFence(
                access = access,
                reason = "importZip",
                newState = imported,
                expectedRevision = start,
                backupPrefix = "import"
            )
            if (result !is HerStateCommitResult.Committed) {
                val message = importFailureMessage(result)
                error = message
                onDone(false, message)
                return@launch
            }
            state = result.state
            loaded = true
            error = null
            withContext(Dispatchers.IO) {
                vectorEpoch++
                PrologueHerStore.clearVectors(appContext)
                PrologueHerStores.vectorCache = HerVectorCache(
                    embeddingModel = result.state.settings.cloud.embeddingModel
                )
                scheduleVectorBackfill()
            }
            onDone(true, null)
        }
    }
}
