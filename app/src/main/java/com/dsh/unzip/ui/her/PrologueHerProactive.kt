package com.dsh.unzip.ui.her

internal data class HerProactiveDraft(
    val text: String,
    val memoryId: String? = null
)

/**
 * 主动消息不做自由生成：只引用用户明确确认过的记忆，或者发送固定问候。
 * 这样不会再出现模型自行添加的“上次/刚看到/朋友圈/旧照片”等细节。
 */
internal object PrologueHerProactive {
    private val greetings = listOf(
        "在吗？",
        "今天怎么样？",
        "忙完了吗？",
        "突然想和你说说话。",
        "吃饭了吗？",
        "早点休息。"
    )

    private val memoryTemplates = listOf(
        "突然想起一件事：%s。",
        "刚刚想到：%s。",
        "还记得吗？%s。",
        "突然想起来，%s。"
    )

    internal fun compose(
        state: HerState,
        access: HerAccessContext?,
        now: Long = System.currentTimeMillis()
    ): HerProactiveDraft {
        val targetScopeId = access?.scopeId
        val authorized = access != null && targetScopeId != null &&
            access.canReadScope(targetScopeId) && state.isPrivateAccess(access) &&
            validateAccessInState(state, access) is HerAccessValidation.Valid
        val memory = if (!authorized) {
            null
        } else {
            state.memories
                .asSequence()
                .filter {
                    it.scopeId == targetScopeId &&
                        it.isEffectivelyConfirmed(now) &&
                        it.content.isNotBlank() &&
                        it.isRetrievableMemory(now)
                }
            .sortedWith(
                compareByDescending<HerMemory> { it.importance }
                    .thenBy { it.lastUsedAt ?: Long.MIN_VALUE }
                    .thenByDescending { it.updatedAt }
            )
                .firstOrNull()
        }
        if (memory != null) {
            val content = naturalize(memory.content)
            if (content.isNotBlank()) {
                val template = memoryTemplates[
                    ((now / 60_000L) % memoryTemplates.size.toLong()).toInt()
                ]
                return HerProactiveDraft(template.format(content), memory.id)
            }
        }
        val greeting = greetings[((now / 60_000L) % greetings.size.toLong()).toInt()]
        return HerProactiveDraft(greeting)
    }

    private fun naturalize(text: String): String =
        text.trim()
            .trimEnd('。', '！', '!', '.', '…', '~', ' ')
            .replace("用户", "你")
            .take(120)
}
