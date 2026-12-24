package com.dsh.unzip.ui.her

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** 1.7.1 read-only Inner World page. All values come from authorized projection. */
private fun innerWorldTime(ms: Long): String {
    if (ms <= 0L) return "尚未记录"
    return DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.getDefault())
        .withZone(ZoneId.systemDefault())
        .format(Instant.ofEpochMilli(ms))
}

private fun pct(value: Float): String = "${(value.coerceIn(0f, 1f) * 100).toInt()}%"

private fun statusLabel(status: Enum<*>): String = when (status) {
    HerInterestStatus.CANDIDATE -> "候选"
    HerInterestStatus.ACTIVE -> "活跃"
    HerInterestStatus.DORMANT -> "休眠"
    HerInterestStatus.ARCHIVED -> "归档"
    HerBeliefStatus.CANDIDATE -> "候选判断"
    HerBeliefStatus.ADOPTED -> "当前采纳"
    HerBeliefStatus.QUESTIONED -> "受到质疑"
    HerBeliefStatus.CONFLICTED -> "存在冲突"
    HerBeliefStatus.REVISED -> "已修正"
    HerBeliefStatus.SUPERSEDED -> "已被取代"
    HerBeliefStatus.INVALID -> "已失效"
    HerGoalStatus.PROPOSED -> "候选目标"
    HerGoalStatus.ACTIVE -> "进行中"
    HerGoalStatus.PAUSED -> "已暂停"
    HerGoalStatus.COMPLETED -> "已完成"
    HerGoalStatus.ABANDONED -> "已放弃"
    HerGoalStatus.EXPIRED -> "已过期"
    HerGoalStatus.FAILED -> "未达成"
    HerGoalStatus.ARCHIVED -> "已归档"
    HerOpenThreadStatus.OPEN -> "待处理"
    HerOpenThreadStatus.WAITING -> "等待条件"
    HerOpenThreadStatus.RESOLVED -> "已解决"
    HerOpenThreadStatus.ABANDONED -> "已放弃"
    HerOpenThreadStatus.EXPIRED -> "已过期"
    HerWorldLinkStatus.CANDIDATE -> "候选关联"
    HerWorldLinkStatus.CONFIRMED -> "已确认关联"
    HerWorldLinkStatus.WEAKENED -> "弱化关联"
    HerWorldLinkStatus.INVALID -> "已失效"
    else -> status.name
}

@Composable
private fun InnerWorldCard(
    tag: String,
    title: String,
    subtitle: String = "",
    body: @Composable () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    // Use the same app-wide frosted glass card as every other Prologue module.
    HerGlassCard(modifier = Modifier.fillMaxWidth().testTag(tag)) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
        if (subtitle.isNotBlank()) {
            Spacer(Modifier.height(2.dp))
            Text(
                subtitle, fontSize = 11.5.sp, lineHeight = 16.sp,
                color = colors.onSurfaceVariant
            )
        }
        Spacer(Modifier.height(4.dp))
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            body()
        }
    }
}

private fun LazyListScope.section(title: String, subtitle: String) {
    item(key = "inner-title-$title") {
        Column(Modifier.fillMaxWidth().padding(horizontal = 2.dp, vertical = 2.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
            Spacer(Modifier.height(2.dp))
            Text(
                subtitle, fontSize = 11.sp, lineHeight = 16.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

internal fun LazyListScope.innerWorldItems(
    projection: HerInnerWorldProjection,
    now: Long = System.currentTimeMillis()
) {
    if (projection.accessDenied) {
        item(key = "inner-world-denied") {
            InnerWorldCard(tag = "inner-world-denied", title = "不可访问") {
                Text("当前 Scope 无权查看内部世界。", fontSize = 12.5.sp, color = MaterialTheme.colorScheme.error)
            }
        }
        return
    }
    item(key = "inner-world-overview") {
        InnerWorldCard(
            tag = "inner-world-overview",
            title = "内部世界",
            subtitle = "Scope 私有认知 · 只显示真实证据形成的状态"
        ) {
            Text(
                "活跃兴趣 ${projection.activeInterestCount} · 有效信念 ${projection.effectiveBeliefCount} · 内部目标 ${projection.activeGoalCount} · 未完成事项 ${projection.unresolvedThreadCount}",
                fontSize = 12.5.sp, lineHeight = 19.sp, color = MaterialTheme.colorScheme.onSurface
            )
            Text("最近推进：${innerWorldTime(projection.lastAdvancedAt)}", fontSize = 11.sp, lineHeight = 16.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("最近反思：${innerWorldTime(projection.lastReflectionAt ?: 0L)}", fontSize = 11.sp, lineHeight = 16.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            val total = projection.interests.size + projection.beliefs.size + projection.goals.size + projection.openThreads.size + projection.worldLinks.size
            if (total == 0) {
                Text("还没有内部世界记录。认知只会从真实经历、证据和反思中逐步形成。", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    section("持续兴趣", "长期关注倾向；不等同于用户偏好或完整欲望")
    if (projection.interests.isEmpty()) {
        item(key = "inner-interest-empty") {
            InnerWorldCard(tag = "inner-interest-empty", title = "还没有持续兴趣记录") {
                Text("当前没有足够证据形成长期兴趣；页面不会生成示例兴趣。", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    } else {
        items(projection.interests, key = { "inner-interest-${it.id}" }) { item ->
            InnerWorldCard(
                tag = "inner-interest-${item.id}",
                title = item.topic,
                subtitle = "${statusLabel(item.status)} · 强度 ${pct(item.strength)} · 好奇 ${pct(item.curiosity)} · 置信 ${pct(item.confidence)}"
            ) {
                if (item.description.isNotBlank()) Text(item.description, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface)
                Text("证据 ${item.sourceIds.size} 条 · 强化 ${item.reinforcementCount} 次 · 最近关注 ${innerWorldTime(item.lastEngagedAt)}", fontSize = 10.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                val related = item.relatedInterestIds.mapNotNull { id -> projection.interests.firstOrNull { it.id == id }?.topic }
                if (related.isNotEmpty()) Text("关联兴趣：${related.joinToString("、")}", fontSize = 10.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    section("通用信念", "经证据校准的判断；不等同于确定事实")
    if (projection.beliefs.isEmpty()) {
        item(key = "inner-belief-empty") {
            InnerWorldCard(tag = "inner-belief-empty", title = "还没有信念记录") {
                Text("尚未从真实经历中形成可追溯判断；不会将普通记忆自动转成信念。", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    } else {
        items(projection.beliefs, key = { "inner-belief-${it.id}" }) { item ->
            InnerWorldCard(
                tag = "inner-belief-${item.id}",
                title = item.proposition,
                subtitle = "${statusLabel(item.status)} · ${item.category.value} · 置信 ${pct(item.confidence)}"
            ) {
                if (item.subject.isNotBlank()) Text("对象：${item.subject}", fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("证据 ${item.evidenceIds.size} 条 · 反证 ${item.contradictionIds.size} 条 · 强化 ${item.reinforcementCount} 次 · 更新 ${innerWorldTime(item.updatedAt)}", fontSize = 10.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                item.supersededBy?.takeIf { it.isNotBlank() }?.let { Text("被新判断取代：$it", fontSize = 10.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        }
    }
    section("内部目标", "只表示她想推进的内部事项，不授权外部行动")
    if (projection.goals.isEmpty()) {
        item(key = "inner-goal-empty") {
            InnerWorldCard(tag = "inner-goal-empty", title = "还没有内部目标") {
                Text("没有真实证据支持的目标；不会伪造目标或自动执行操作。", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    } else {
        items(projection.goals, key = { "inner-goal-${it.id}" }) { item ->
            InnerWorldCard(
                tag = "inner-goal-${item.id}",
                title = item.title,
                subtitle = "${statusLabel(item.status)} · 优先级 ${pct(item.priority)} · 进展 ${pct(item.progress)}"
            ) {
                if (item.description.isNotBlank()) Text(item.description, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface)
                if (item.motivation.isNotBlank()) Text("动机：${item.motivation}", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                val links = buildList {
                    addAll(item.relatedInterestIds.mapNotNull { id -> projection.interests.firstOrNull { it.id == id }?.topic?.let { "兴趣：$it" } })
                    addAll(item.relatedThreadIds.mapNotNull { id -> projection.openThreads.firstOrNull { it.id == id }?.title?.let { "事项：$it" } })
                }
                if (links.isNotEmpty()) Text(links.joinToString(" · "), fontSize = 10.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("证据 ${item.evidenceIds.size} 条 · 更新 ${innerWorldTime(item.updatedAt)}", fontSize = 10.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    section("未完成事项", "有后续意义的悬而未决事项；不是每个问题都会进入")
    if (projection.openThreads.isEmpty()) {
        item(key = "inner-thread-empty") {
            InnerWorldCard(tag = "inner-thread-empty", title = "还没有未完成事项") {
                Text("目前没有需要后续跟进的真实事项。", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    } else {
        items(projection.openThreads, key = { "inner-thread-${it.id}" }) { item ->
            InnerWorldCard(
                tag = "inner-thread-${item.id}",
                title = item.title,
                subtitle = "${statusLabel(item.status)} · 重要性 ${pct(item.importance)}"
            ) {
                if (item.description.isNotBlank()) Text(item.description, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface)
                val goals = item.relatedGoalIds.mapNotNull { id -> projection.goals.firstOrNull { it.id == id }?.title }
                if (goals.isNotEmpty()) Text("关联目标：${goals.joinToString("、")}", fontSize = 10.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("来源消息 ${item.originMessageIds.size} · 关联记忆 ${item.relatedMemoryIds.size} · 证据 ${item.evidenceIds.size} · 最近相关 ${innerWorldTime(item.lastRelevantAt)}", fontSize = 10.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (item.resolutionEvidenceIds.isNotEmpty()) Text("解决依据 ${item.resolutionEvidenceIds.size} 条", fontSize = 10.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    section("认知关联", "全部关系来自真实 WorldLink 与其证据")
    if (projection.worldLinks.isEmpty()) {
        item(key = "inner-link-empty") {
            InnerWorldCard(tag = "inner-link-empty", title = "还没有认知关联") {
                Text("没有证据支持稳定关系；不会因文本同时出现就绘制关系线。", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    } else {
        item(key = "inner-world-links") {
            InnerWorldLinksCard(projection)
        }
    }
}

@Composable
private fun InnerWorldLinksCard(projection: HerInnerWorldProjection) {
    var selected by remember(projection.worldLinks) { mutableStateOf<String?>(null) }
    fun label(type: String, id: String): String = when (type) {
        HER_INNER_TYPE_INTEREST -> projection.interests.firstOrNull { it.id == id }?.topic
        HER_INNER_TYPE_BELIEF -> projection.beliefs.firstOrNull { it.id == id }?.proposition
        HER_INNER_TYPE_GOAL -> projection.goals.firstOrNull { it.id == id }?.title
        HER_INNER_TYPE_OPEN_THREAD -> projection.openThreads.firstOrNull { it.id == id }?.title
        else -> null
    }?.take(28) ?: id
    InnerWorldCard(
        tag = "inner-link-list",
        title = "认知关联图（${projection.worldLinks.size} 条关系）",
        subtitle = "节点来自真实认知对象；点击关系查看证据"
    ) {
        projection.worldLinks.forEach { link ->
            val open = selected == link.id
            Column(
                Modifier.fillMaxWidth().testTag("inner-link-${link.id}")
                    .clickable { selected = if (open) null else link.id }
                    .padding(vertical = 4.dp)
            ) {
                Text(
                    "${label(link.sourceType, link.sourceId)} —${link.relationType.value}→ ${label(link.targetType, link.targetId)}",
                    fontSize = 12.sp, fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    "${statusLabel(link.status)} · 强度 ${pct(link.strength)} · 置信 ${pct(link.confidence)} · 证据 ${link.evidenceIds.size} 条",
                    fontSize = 10.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (open) {
                    Column(Modifier.testTag("inner-link-detail-${link.id}")) {
                        Text("关系类型：${link.relationType.value}", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        link.evidenceIds.forEach { ref ->
                            Text("证据：${ref.kind} · ${ref.id}", fontSize = 10.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Text("更新：${innerWorldTime(link.updatedAt)}", fontSize = 10.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}
