package com.dsh.unzip.ui.her

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/**
 * 三种样本格式的兼容解析与原子合并。
 * A/A' 旧 JSONL（user/assistant）→ source=legacy_unknown、reviewStatus=candidate。
 * B/C 新格式（userText/herText）→ source=imported_jsonl、reviewStatus=candidate。
 * 输入中的 source 字段不会被信任，导入样本永远不能获得本地 manual 来源。
 * 历史记录中的 source=jsonl / import / legacy_state 继续按导入来源兼容识别。
 */
internal object PrologueHerSampleImport {
    internal data class ImportResult(
        val samples: List<HerDialogueSample>,
        val added: Int
    )

    internal fun parseJsonl(text: String): List<HerDialogueSample> {
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.isEmpty()) throw IllegalArgumentException("没有可导入的行")
        val result = ArrayList<HerDialogueSample>()
        lines.forEachIndexed { index, line ->
            val obj = runCatching { JsonParser.parseString(line) }.getOrNull()
                ?.takeIf { it.isJsonObject }?.asJsonObject
                ?: throw IllegalArgumentException("第 ${index + 1} 行不是 JSON 对象")
            result += parseObject(obj, index + 1)
        }
        return result
    }

    private fun parseObject(obj: JsonObject, lineNo: Int): HerDialogueSample {
        fun string(vararg keys: String): String? {
            for (key in keys) {
                val element = obj.get(key)?.takeIf { !it.isJsonNull } ?: continue
                runCatching { element.asString }.getOrNull()?.let { return it }
            }
            return null
        }
        fun bool(vararg keys: String): Boolean? {
            for (key in keys) {
                val element = obj.get(key)?.takeIf { !it.isJsonNull } ?: continue
                runCatching { element.asBoolean }.getOrNull()?.let { return it }
            }
            return null
        }
        fun int(vararg keys: String): Int? {
            for (key in keys) {
                val element = obj.get(key)?.takeIf { !it.isJsonNull } ?: continue
                runCatching { element.asInt }.getOrNull()?.let { return it }
            }
            return null
        }
        fun long(vararg keys: String): Long? {
            for (key in keys) {
                val element = obj.get(key)?.takeIf { !it.isJsonNull } ?: continue
                runCatching { element.asLong }.getOrNull()?.let { return it }
            }
            return null
        }
        val legacyFormat = obj.has("user") || obj.has("assistant")
        val userText = string("userText", "user")?.trim().orEmpty()
        val herText = string("herText", "assistant")?.trim().orEmpty()
        if (userText.isBlank() || herText.isBlank()) {
            throw IllegalArgumentException("第 $lineNo 行缺少 userText/user 或 herText/assistant")
        }
        val tags = parseTags(obj.get("tags"))
        val starred = bool("starred", "star") ?: false
        // Stage 3B: import never grants review approval. Owner must review in-app.
        val status = HER_SAMPLE_REVIEW_CANDIDATE
        // Imported samples never claim local-manual origin, even if the JSONL
        // supplies a "source" value. Local manual origin is assigned only by
        // the Owner-facing local creation path.
        val source = if (legacyFormat) {
            HER_SAMPLE_SOURCE_LEGACY_UNKNOWN
        } else {
            HER_SAMPLE_SOURCE_JSONL
        }
        return HerDialogueSample(
            id = string("id")?.trim()?.ifBlank { null } ?: newHerId("sample"),
            userText = userText,
            herText = herText,
            tags = tags,
            starred = starred,
            createdAt = long("createdAt", "updatedAt") ?: System.currentTimeMillis(),
            scenario = string("scenario")?.trim().orEmpty(),
            mood = string("mood")?.trim().orEmpty(),
            relationStage = string("relationStage")?.trim().orEmpty(),
            intensity = (int("intensity") ?: 3).coerceIn(1, 5),
            targetLength = (int("targetLength") ?: 0).coerceAtLeast(0),
            behavior = string("behavior")?.trim().orEmpty(),
            containsFact = bool("containsFact") ?: legacyFormat,
            rarity = (int("rarity") ?: 1).coerceIn(1, 5),
            reviewStatus = status,
            source = source
        )
    }

    private fun parseTags(element: JsonElement?): List<String> {
        if (element == null || element.isJsonNull) return emptyList()
        if (element.isJsonArray) {
            return element.asJsonArray.mapNotNull { e ->
                e.takeIf { !it.isJsonNull }?.let { runCatching { it.asString }.getOrNull() }
            }.map { it.trim() }.filter { it.isNotBlank() }
        }
        if (element.isJsonPrimitive) {
            return runCatching { element.asString }.getOrNull()
                ?.split(',', '，')?.map { it.trim() }?.filter { it.isNotBlank() }
                .orEmpty()
        }
        return emptyList()
    }

    /**
     * 合并到已有样本：按规范化 userText+herText 去重，保留已有 ID；
     * 重复项不覆盖已有人工审核状态。
     */
    internal fun merge(
        existing: List<HerDialogueSample>,
        incoming: List<HerDialogueSample>
    ): ImportResult {
        val seenIds = existing.map { it.id }.toMutableSet()
        val seenKeys = existing.map { PrologueHerMigration.sampleKey(it) }.toMutableSet()
        val merged = ArrayList(existing)
        var added = 0
        incoming.forEach { sample ->
            val key = PrologueHerMigration.sampleKey(sample)
            if (key in seenKeys) return@forEach
            val id = sample.id.takeIf { it.isNotBlank() && it !in seenIds } ?: newHerId("sample")
            seenIds += id
            seenKeys += key
            merged += sample.copy(id = id)
            added++
        }
        return ImportResult(merged, added)
    }
}
