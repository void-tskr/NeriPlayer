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
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.format.DateTimeFormatter

internal class PrologueHerController(context: Context) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val saveChannel = Channel<HerState>(Channel.CONFLATED)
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
    var pendingSelfContent by mutableStateOf<String?>(null)
        private set

    private var apiKey: String = ""
    private var qqAppSecret: String = ""

    init {
        scope.launch {
            for (snapshot in saveChannel) {
                withContext(Dispatchers.IO) {
                    PrologueHerStore.save(appContext, snapshot)
                }
            }
        }
        load()
    }

    private fun load() {
        scope.launch {
            val loadedState = PrologueHerStore.load(appContext)
            val secrets = PrologueHerStore.loadSecrets(appContext)
            state = loadedState
            apiKey = secrets.apiKey
            qqAppSecret = secrets.qqAppSecret
            loaded = true
            if (state.settings.backgroundEnabled) {
                PrologueHerService.start(appContext)
            }
        }
    }

    fun dispose() {
        streamJob?.cancel()
        scope.cancel()
    }

    private fun persist() {
        saveChannel.trySend(state)
    }

    private fun update(persistNow: Boolean = true, transform: (HerState) -> HerState) {
        state = transform(state)
        if (persistNow) persist()
    }

    fun clearError() {
        error = null
    }

    /** 后台服务写入了 QQ 消息时，让已经打开的「她」页面跟上；不打断正在进行的回复。 */
    fun refreshFromDisk() {
        if (!loaded || streaming || busyLabel != null) return
        scope.launch {
            val latest = PrologueHerStore.load(appContext)
            if (!streaming && busyLabel == null && latest != state) {
                state = latest
            }
        }
    }

    fun apiKeySaved(): Boolean = apiKey.isNotBlank()

    fun currentApiKey(): String = apiKey

    fun qqSecretSaved(): Boolean = qqAppSecret.isNotBlank()

    fun saveCloud(cloud: HerCloudConfig, newApiKey: String) {
        if (newApiKey.isNotBlank()) apiKey = newApiKey.trim()
        update { it.copy(settings = it.settings.copy(cloud = cloud)) }
        persistSecrets()
    }

    fun saveApiKey(key: String) {
        apiKey = key.trim()
        persistSecrets()
    }

    fun saveQQConfig(config: HerQQConfig, newSecret: String) {
        if (newSecret.isNotBlank()) qqAppSecret = newSecret.trim()
        update {
            val background = it.settings.backgroundEnabled || config.enabled
            it.copy(
                settings = it.settings.copy(
                    qq = config,
                    backgroundEnabled = background
                )
            )
        }
        persistSecrets()
        syncService()
    }

    fun saveSettings(settings: HerSettings) {
        update { it.copy(settings = settings) }
        syncService()
    }

    private fun syncService() {
        if (state.settings.backgroundEnabled) {
            PrologueHerService.start(appContext)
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

    fun savePersona(persona: HerPersona) {
        update { it.copy(persona = persona) }
    }

    fun addExample(example: HerExample) {
        update { it.copy(examples = it.examples + example) }
    }

    fun replaceExample(example: HerExample) {
        update { current ->
            current.copy(
                examples = current.examples.map { if (it.id == example.id) example else it }
            )
        }
    }

    fun deleteExample(id: String) {
        update { current -> current.copy(examples = current.examples.filterNot { it.id == id }) }
    }

    fun toggleExampleStar(id: String) {
        update { current ->
            current.copy(
                examples = current.examples.map {
                    if (it.id == id) it.copy(starred = !it.starred) else it
                }
            )
        }
    }

    fun addMemory(content: String, kind: String = "fact", importance: Int = 3) {
        if (content.isBlank()) return
        update { current ->
            current.copy(
                memories = current.memories + HerMemory(
                    kind = kind,
                    content = content.trim(),
                    importance = importance.coerceIn(1, 5)
                )
            )
        }
    }

    fun deleteMemory(id: String) {
        update { current -> current.copy(memories = current.memories.filterNot { it.id == id }) }
    }

    fun updateMemory(id: String, content: String, kind: String, importance: Int) {
        update { current ->
            current.copy(
                memories = current.memories.map {
                    if (it.id == id) {
                        it.copy(
                            content = content.trim(),
                            kind = kind,
                            importance = importance.coerceIn(1, 5),
                            updatedAt = System.currentTimeMillis()
                        )
                    } else it
                }
            )
        }
    }

    fun applyPendingSelf(note: String = "") {
        val content = pendingSelfContent?.trim().orEmpty()
        if (content.isBlank()) return
        update { current ->
            current.copy(
                selfVersions = current.selfVersions + HerSelfVersion(
                    content = content,
                    note = note.trim()
                )
            )
        }
        pendingSelfContent = null
    }

    fun discardPendingSelf() {
        pendingSelfContent = null
    }

    /** 发送一条对话。UI 负责把输入框清空；这里保证不重复提交并保存。 */
    fun sendMessage(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty() || streaming) return
        error = null
        if (!PrologueHerAi.isConfigured(state)) {
            error = "请先在设定 → AI 连接里开启并填写 Base URL / 模型"
            return
        }
        val baseState = state // buildMessages 自己追加当前用户消息，不把它当历史发两次
        val userMessage = HerChatMessage(role = "user", content = trimmed)
        val assistantMessage = HerChatMessage(role = "assistant", content = "")
        update { it.withMessage(userMessage).withMessage(assistantMessage) }
        streaming = true
        streamJob = scope.launch {
            val builder = StringBuilder()
            try {
                PrologueHerAi.streamChat(baseState, apiKey, trimmed).collect { delta ->
                    builder.append(delta)
                    update(persistNow = false) { current ->
                        current.copy(
                            messages = current.messages.map {
                                if (it.id == assistantMessage.id) it.copy(content = builder.toString()) else it
                            }
                        )
                    }
                }
                val content = builder.toString().trim()
                if (content.isEmpty()) {
                    removeMessage(assistantMessage.id)
                    error = "模型没有返回内容"
                } else {
                    update { current ->
                        current.copy(
                            messages = current.messages.map {
                                if (it.id == assistantMessage.id) it.copy(content = content) else it
                            }
                        )
                    }
                }
            } catch (e: CancellationException) {
                // 保留已生成的内容，停止按钮用
                throw e
            } catch (e: Throwable) {
                removeMessage(assistantMessage.id)
                error = e.message ?: "请求失败"
            } finally {
                streaming = false
                streamJob = null
                persist()
            }
        }
    }

    private fun removeMessage(id: String) {
        update(persistNow = false) { current ->
            current.copy(messages = current.messages.filterNot { it.id == id })
        }
    }

    fun stopStreaming() {
        streamJob?.cancel()
        streamJob = null
        streaming = false
        persist()
    }

    /** 只清对话消息；人格、记忆、日记、设定和密钥全部保留。 */
    fun clearMessages() {
        streamJob?.cancel()
        streamJob = null
        streaming = false
        update { it.copy(messages = emptyList()) }
    }

    fun generateDiary() {
        if (busyLabel != null || streaming) return
        if (!PrologueHerAi.isConfigured(state)) {
            error = "请先在设定 → AI 连接里开启并填写模型"
            return
        }
        val current = state
        val day = LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE)
        val dayMessages = current.messages.filter {
            it.content.isNotBlank() && LocalDate.ofInstant(java.time.Instant.ofEpochMilli(it.createdAt), java.time.ZoneId.systemDefault())
                .format(DateTimeFormatter.ISO_LOCAL_DATE) == day
        }.ifEmpty { current.messages.takeLast(12) }
        val transcript = dayMessages.joinToString("\n") {
            (if (it.role == "user") "用户" else current.persona.name.ifBlank { "她" }) + "：" + it.content
        }.take(10_000)
        val system = "你是${current.persona.name.ifBlank { "她" }}。请以她的第一人称写一篇简短、自然、带一点私心的日记。只写日记正文，不要标题、不要 Markdown、不要解释。"
        val prompt = "日期：$day\n今天的聊天：\n$transcript\n\n请写今天的日记，约 150-300 字。"
        busyLabel = "正在写日记…"
        scope.launch {
            try {
                val content = PrologueHerAi.complete(current, apiKey, system, prompt)
                if (content.isNotBlank()) {
                    update { s ->
                        val existing = s.diaries.firstOrNull { it.date == day }
                        val diary = HerDiary(
                            id = existing?.id ?: newHerId("diary"),
                            date = day,
                            content = content,
                            createdAt = existing?.createdAt ?: System.currentTimeMillis(),
                            updatedAt = System.currentTimeMillis()
                        )
                        s.copy(diaries = (s.diaries.filterNot { it.date == day } + diary).sortedByDescending { it.date })
                    }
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
        val current = state
        val existing = current.selfVersions.lastOrNull()?.content.orEmpty()
        val diary = current.diaries.firstOrNull()?.content.orEmpty()
        val memoryLines = current.memories.takeLast(12).joinToString("\n") { "- ${it.content}" }
        val transcript = current.messages.takeLast(12).joinToString("\n") {
            (if (it.role == "user") "用户" else "她") + "：" + it.content
        }.take(6_000)
        val system = "你在帮${current.persona.name.ifBlank { "她" }}整理一段“她眼中的自己”。第一人称，简短，像人会有的自我认识，避免空泛的 AI 自夸；只输出正文。"
        val prompt = buildString {
            append("旧的自述：\n").append(existing.ifBlank { "（暂无）" }).append("\n\n")
            if (diary.isNotBlank()) append("最近的日记：\n").append(diary).append("\n\n")
            if (memoryLines.isNotBlank()) append("她记得的事：\n").append(memoryLines).append("\n\n")
            if (transcript.isNotBlank()) append("最近聊天：\n").append(transcript).append("\n\n")
            append("请写一段新的自述，120-260 字。")
        }
        busyLabel = "正在整理自述…"
        scope.launch {
            try {
                val content = PrologueHerAi.complete(current, apiKey, system, prompt)
                if (content.isNotBlank()) pendingSelfContent = content
                else error = "自述没有生成出内容"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                error = e.message ?: "生成自述失败"
            } finally {
                busyLabel = null
            }
        }
    }

    /** 把最近对话整理成长期记忆；只追加不重复的条目。 */
    fun extractMemories() {
        if (busyLabel != null || streaming) return
        if (!PrologueHerAi.isConfigured(state)) {
            error = "请先在设定 → AI 连接里开启并填写模型"
            return
        }
        val current = state
        val transcript = current.messages.takeLast(24).joinToString("\n") {
            (if (it.role == "user") "用户" else "她") + "：" + it.content
        }.take(8_000)
        val existing = current.memories.takeLast(20).joinToString("\n") { "- ${it.content}" }
        val system = "你负责从对话中提取长期记忆。只输出一个 JSON 数组，不要 Markdown，不要解释。每个元素格式：" +
            "{\"kind\":\"fact|preference|event|relationship|promise\",\"content\":\"一句中文事实\",\"importance\":1-5}。" +
            "只提取对以后聊天有用、由用户亲口说或双方明确约定的事；不要编造。"
        val prompt = buildString {
            append("已有记忆（不要重复）：\n").append(existing.ifBlank { "（无）" }).append("\n\n")
            append("最近的对话：\n").append(transcript).append("\n\n")
            append("请输出记忆数组。")
        }
        busyLabel = "正在整理记忆…"
        scope.launch {
            try {
                val raw = PrologueHerAi.complete(current, apiKey, system, prompt, maxTokens = 900)
                val cleaned = raw.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
                val array = JsonParser.parseString(cleaned).asJsonArray
                val existingTexts = current.memories.map { it.content }.toMutableSet()
                val additions = ArrayList<HerMemory>()
                for (element in array) {
                    if (!element.isJsonObject) continue
                    val obj = element.asJsonObject
                    val content = obj.get("content")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
                    if (content.isBlank() || content in existingTexts) continue
                    existingTexts += content
                    additions += HerMemory(
                        kind = obj.get("kind")?.asString?.takeIf { it in setOf("fact", "preference", "event", "relationship", "promise") } ?: "fact",
                        content = content.take(300),
                        importance = obj.get("importance")?.takeIf { !it.isJsonNull }?.asInt?.coerceIn(1, 5) ?: 3
                    )
                    if (additions.size >= 12) break
                }
                if (additions.isNotEmpty()) {
                    update { it.copy(memories = (it.memories + additions).takeLast(500)) }
                } else {
                    error = "没有整理出新的记忆"
                }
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
            val snapshot = state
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
            val imported = withContext(Dispatchers.IO) {
                runCatching {
                    appContext.contentResolver.openInputStream(uri)?.use { input ->
                        PrologueHerStore.importZip(appContext, input)
                    }
                }.getOrNull()
            }
            if (imported == null) {
                onDone(false, "导入失败：不是有效的她资料包")
                return@launch
            }
            withContext(Dispatchers.IO) { PrologueHerStore.backupBeforeImport(appContext) }
            state = imported
            loaded = true
            error = null
            persist()
            onDone(true, null)
        }
    }

    fun exportZip(output: java.io.OutputStream) {
        scope.launch {
            val snapshot = state
            withContext(Dispatchers.IO) {
                PrologueHerStore.exportZip(appContext, snapshot, output)
            }
        }
    }

    fun importZip(input: java.io.InputStream, onDone: (Boolean, String?) -> Unit) {
        scope.launch {
            val imported = PrologueHerStore.importZip(appContext, input)
            if (imported == null) {
                onDone(false, "导入失败：不是有效的她资料包")
                return@launch
            }
            PrologueHerStore.backupBeforeImport(appContext)
            // 保留本机的 API Key / QQ Secret
            state = imported
            persist()
            loaded = true
            onDone(true, null)
        }
    }
}
