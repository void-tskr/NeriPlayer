package com.dsh.unzip.ui.her

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.math.sqrt

internal const val HER_VECTOR_SCHEMA_VERSION = 2
internal const val HER_VECTOR_CACHE_VERSION = 2

internal data class HerVectorEntry(
    val id: String = "",
    /** memory / event / sample */
    val targetType: String = "memory",
    val contentHash: String = "",
    val generatedAt: Long = System.currentTimeMillis(),
    val cacheVersion: Int = HER_VECTOR_CACHE_VERSION,
    val vector: List<Float> = emptyList(),
    val scopeId: String = "",
    val characterInstanceId: String = "",
    val policyHash: String = ""
)

internal data class HerVectorCache(
    val schemaVersion: Int = HER_VECTOR_SCHEMA_VERSION,
    val embeddingModel: String = "BAAI/bge-m3",
    val dimension: Int = 0,
    val entries: List<HerVectorEntry> = emptyList()
)

internal data class HerEmbeddingCall(
    val vector: List<Float>? = null,
    val requested: Boolean = false,
    val success: Boolean = false,
    val error: String? = null,
    val durationMs: Long = 0L,
    val model: String = "",
    val endpoint: String = ""
)

internal object PrologueHerVector {
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(40, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    /** 目标文本：记忆 content / 事件 summary / 样本 userText+herText。 */
    internal fun contentOf(type: String, text: String): String = when (type) {
        "sample" -> text
        else -> text
    }

    internal fun memoryHash(memory: HerMemory): String = sha256(memory.content)
    internal fun eventHash(event: HerEvent): String = sha256(event.summary)
    internal fun sampleHash(sample: HerDialogueSample): String = sha256(
        listOf(
            sample.userText,
            sample.herText,
            sample.source,
            sample.characterInstanceId.orEmpty(),
            sample.scopeId,
            sample.sampleClass,
            sample.privacyStatus,
            sample.reviewStatus,
            sample.reviewedAt?.toString().orEmpty(),
            sample.reviewedBy.orEmpty(),
            sample.reviewBasis.orEmpty(),
            sample.provenanceStatus,
            sample.provenanceEvidenceId.orEmpty()
        ).joinToString("\n")
    )

    internal fun sha256(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    internal fun isUsable(cache: HerVectorCache, model: String, dimension: Int): Boolean =
        cache.embeddingModel == model &&
            cache.dimension > 0 &&
            cache.dimension == dimension &&
            cache.schemaVersion == HER_VECTOR_SCHEMA_VERSION

    /**
     * 一次 Query Embedding。失败返回 null，由调用方降级关键词检索，不阻塞聊天。
     */
    internal suspend fun embed(
        state: HerState,
        apiKey: String,
        text: String
    ): List<Float>? = embedDetailed(state, apiKey, text).vector

    /**
     * 带异常/耗时信息的 Query Embedding；仅用于调试链路追踪，行为与 [embed] 一致。
     */
    internal suspend fun embedDetailed(
        state: HerState,
        apiKey: String,
        text: String
    ): HerEmbeddingCall = withContext(Dispatchers.IO) {
        val started = System.nanoTime()
        val cloud = state.settings.cloud
        val model = cloud.embeddingModel.ifBlank { "BAAI/bge-m3" }
        val baseUrl = cloud.baseUrl.trim().trimEnd('/')
        val url = if (baseUrl.isEmpty()) "" else if (baseUrl.endsWith("/embeddings")) baseUrl else "$baseUrl/embeddings"
        fun elapsed() = (System.nanoTime() - started) / 1_000_000L
        if (!cloud.embeddingEnabled || text.isBlank() || baseUrl.isEmpty()) {
            return@withContext HerEmbeddingCall(
                requested = false,
                success = false,
                error = null,
                durationMs = elapsed(),
                model = model,
                endpoint = url
            )
        }
        runCatching {
            val body = JsonObject().apply {
                addProperty("model", model)
                addProperty("input", text.take(4000))
            }
            val builder = Request.Builder()
                .url(url)
                .post(body.toString().toRequestBody(jsonMediaType))
            if (apiKey.isNotBlank()) builder.header("Authorization", "Bearer $apiKey")
            client.newCall(builder.build()).execute().use { response ->
                val responseText = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    throw IllegalStateException("Embedding 接口返回 ${response.code}")
                }
                val root = JsonParser.parseString(responseText).asJsonObject
                val data = root.getAsJsonArray("data")?.firstOrNull()?.asJsonObject
                    ?: throw IllegalStateException("Embedding 响应缺少 data")
                val array = data.getAsJsonArray("embedding")
                    ?: throw IllegalStateException("Embedding 响应缺少向量")
                val vector = array.mapNotNull { it.takeIf { e -> !e.isJsonNull }?.asFloat }
                if (vector.isEmpty()) throw IllegalStateException("Embedding 向量为空")
                HerEmbeddingCall(
                    vector = vector,
                    requested = true,
                    success = true,
                    error = null,
                    durationMs = elapsed(),
                    model = model,
                    endpoint = url
                )
            }
        }.getOrElse { error ->
            HerEmbeddingCall(
                vector = null,
                requested = true,
                success = false,
                error = error.message ?: "Embedding 请求失败",
                durationMs = elapsed(),
                model = model,
                endpoint = url
            )
        }
    }

    /** 批量补算文档向量（后台，不阻塞聊天）。 */
    internal suspend fun embedBatch(
        state: HerState,
        apiKey: String,
        texts: List<String>
    ): List<List<Float>>? = withContext(Dispatchers.IO) {
        if (texts.isEmpty()) return@withContext emptyList()
        val cloud = state.settings.cloud
        if (!cloud.embeddingEnabled) return@withContext null
        val model = cloud.embeddingModel.ifBlank { "BAAI/bge-m3" }
        val baseUrl = cloud.baseUrl.trim().trimEnd('/')
        if (baseUrl.isEmpty()) return@withContext null
        val url = if (baseUrl.endsWith("/embeddings")) baseUrl else "$baseUrl/embeddings"
        runCatching {
            val body = JsonObject().apply {
                addProperty("model", model)
                add("input", com.google.gson.JsonArray().apply {
                    texts.forEach { add(it.take(4000)) }
                })
            }
            val builder = Request.Builder()
                .url(url)
                .post(body.toString().toRequestBody(jsonMediaType))
            if (apiKey.isNotBlank()) builder.header("Authorization", "Bearer $apiKey")
            client.newCall(builder.build()).execute().use { response ->
                val responseText = response.body?.string().orEmpty()
                if (!response.isSuccessful) return@runCatching null
                val root = JsonParser.parseString(responseText).asJsonObject
                val data = root.getAsJsonArray("data") ?: return@runCatching null
                val result = ArrayList<List<Float>>()
                for (i in 0 until data.size()) {
                    val item = data[i].asJsonObject
                    val embedding = item.getAsJsonArray("embedding") ?: continue
                    result += embedding.mapNotNull { it.takeIf { e -> !e.isJsonNull }?.asFloat }
                }
                result
            }
        }.getOrNull()
    }

    internal fun cosine(a: List<Float>, b: List<Float>): Float {
        if (a.isEmpty() || a.size != b.size) return 0f
        var dot = 0f
        var na = 0f
        var nb = 0f
        for (i in a.indices) {
            dot += a[i] * b[i]
            na += a[i] * a[i]
            nb += b[i] * b[i]
        }
        val denom = sqrt(na) * sqrt(nb)
        return if (denom <= 0f) 0f else dot / denom
    }

    internal fun vectorFor(
        cache: HerVectorCache,
        type: String,
        id: String,
        contentHash: String,
        policyHash: String? = null
    ): List<Float>? = cache.entries.firstOrNull {
        it.targetType == type && it.id == id && it.contentHash == contentHash &&
            it.cacheVersion == HER_VECTOR_CACHE_VERSION &&
            (policyHash == null || it.policyHash == policyHash)
    }?.vector?.takeIf { it.isNotEmpty() }

    /** 校验当前缓存是否仍匹配模型/维度，并丢弃失效条目。 */
    internal fun validate(cache: HerVectorCache, model: String): HerVectorCache {
        if (cache.embeddingModel != model || cache.schemaVersion != HER_VECTOR_SCHEMA_VERSION) {
            return HerVectorCache(embeddingModel = model, dimension = 0, entries = emptyList())
        }
        val nonEmpty = cache.entries.filter {
            it.cacheVersion == HER_VECTOR_CACHE_VERSION &&
                it.vector.isNotEmpty() &&
                it.targetType in setOf("memory", "event", "sample")
        }
        if (nonEmpty.isEmpty()) return HerVectorCache(embeddingModel = model, dimension = 0, entries = emptyList())
        val dimension = if (cache.dimension > 0) cache.dimension else nonEmpty.first().vector.size
        val entries = nonEmpty.filter { entry ->
            entry.vector.size == dimension &&
                entry.scopeId.isNotBlank() &&
                entry.characterInstanceId.isNotBlank()
        }
        return cache.copy(dimension = dimension, entries = entries)
    }
}
