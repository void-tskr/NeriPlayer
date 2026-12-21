package com.dsh.unzip.ui.her

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChatBubble
import androidx.compose.material.icons.filled.FormatQuote
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.FormatQuote
import androidx.compose.material.icons.outlined.MenuBook
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import coil.compose.AsyncImage
import android.util.Base64
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import moe.ouom.neriplayer.ui.effect.glass.AdvancedGlassRole
import moe.ouom.neriplayer.ui.effect.glass.AdvancedGlassSurface
import moe.ouom.neriplayer.ui.theme.LocalHasCustomBackground
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** 全局 dock 中「她」图标的窗口坐标中心，供进入房间的锚点扩散使用。 */
internal object PrologueHerDockAnchor {
    var centerInWindow: Offset? = null
}

internal enum class HerTab(val label: String, val icon: ImageVector, val selectedIcon: ImageVector) {
    Chat("对话", Icons.Outlined.ChatBubbleOutline, Icons.Filled.ChatBubble),
    Space("空间", Icons.Outlined.MenuBook, Icons.Filled.MenuBook),
    Memory("记忆", Icons.Outlined.FormatQuote, Icons.Filled.FormatQuote),
    Settings("设定", Icons.Outlined.Tune, Icons.Filled.Tune)
}

internal val HerKindLabels = mapOf(
    "fact" to "事实",
    "preference" to "偏好",
    "event" to "经历",
    "relationship" to "关系",
    "promise" to "约定",
    "intention" to "计划"
)

@Composable
internal fun HerRoomBackground(
    modifier: Modifier = Modifier,
    entryBackdrop: Boolean = false
) {
    val colors = MaterialTheme.colorScheme
    val hasBackground = LocalHasCustomBackground.current
    val dark = colors.surface.luminance() < 0.5f
    val primary = colors.primary
    val entryAlpha by animateFloatAsState(
        targetValue = if (entryBackdrop) 1f else 0f,
        animationSpec = tween(300),
        label = "her_entry_backdrop"
    )
    Box(
        modifier = modifier
            .fillMaxSize()
            .drawBehind {
                if (!hasBackground) {
                    drawRect(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                primary.copy(alpha = if (dark) 0.12f else 0.07f),
                                Color.Transparent
                            ),
                            center = Offset(size.width * 0.5f, -size.height * 0.08f),
                            radius = size.width * 0.95f
                        )
                    )
                } else {
                    // 自定义背景图下只留很轻的中性压暗，别和壁纸打架
                    drawRect(Color.Black.copy(alpha = if (dark) 0.06f else 0.02f))
                }
                if (entryAlpha > 0.01f) {
                    // 进入时给圆形揭示一个独立底色；揭示结束后淡出，露出用户壁纸。
                    drawRect(colors.background, alpha = entryAlpha)
                    drawRect(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                primary.copy(alpha = (if (dark) 0.18f else 0.11f) * entryAlpha),
                                Color.Transparent
                            ),
                            center = Offset(size.width * 0.5f, size.height * 0.08f),
                            radius = size.width * 1.05f
                        )
                    )
                }
            }
    )
}

@Composable
internal fun HerGlassCard(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    AdvancedGlassSurface(
        role = AdvancedGlassRole.SemanticCard,
        shape = RoundedCornerShape(20.dp),
        fallbackColor = colors.surfaceContainerLow.copy(alpha = 0.78f),
        tintColor = colors.surfaceContainerHigh,
        modifier = modifier
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) { content() }
    }
}

@Composable
internal fun HerAvatar(
    name: String,
    modifier: Modifier = Modifier,
    size: Dp = 36.dp,
    avatarBase64: String = ""
) {
    val colors = MaterialTheme.colorScheme
    val avatarBytes = androidx.compose.runtime.remember(avatarBase64) {
        if (avatarBase64.isBlank()) null else runCatching {
            Base64.decode(avatarBase64, Base64.DEFAULT)
        }.getOrNull()
    }
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(
                Brush.radialGradient(
                    colors = listOf(
                        colors.primary.copy(alpha = 0.42f),
                        colors.surfaceContainerHigh
                    )
                )
            )
            .border(1.dp, colors.onSurface.copy(alpha = 0.10f), CircleShape),
        contentAlignment = Alignment.Center
    ) {
        if (avatarBytes != null) {
            AsyncImage(
                model = avatarBytes,
                contentDescription = "$name 的头像",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Text(
                text = name.trim().take(1).ifBlank { "她" },
                color = colors.onSurface,
                fontWeight = FontWeight.SemiBold,
                fontSize = (size.value * 0.38f).sp
            )
        }
    }
}

@Composable
internal fun HerDock(
    selected: HerTab,
    onSelected: (HerTab) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    val tabs = HerTab.entries
    Box(
        modifier = modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.navigationBars)
            .padding(start = 16.dp, end = 16.dp, bottom = 16.dp)
    ) {
        AdvancedGlassSurface(
            role = AdvancedGlassRole.FloatingDock,
            shape = CircleShape,
            fallbackColor = colors.surfaceContainerLow,
            tintColor = colors.surfaceContainerLow,
            modifier = Modifier
                .fillMaxWidth()
                .height(64.dp)
                .shadow(18.dp, CircleShape, clip = false)
        ) {
            BoxWithConstraints(
                modifier = Modifier.fillMaxSize().padding(4.dp)
            ) {
                val itemWidth = maxWidth / tabs.size.toFloat()
                val pillOffset by animateDpAsState(
                    targetValue = itemWidth * selected.ordinal.toFloat(),
                    label = "her_dock_pill"
                )
                Box(
                    modifier = Modifier
                        .offset(x = pillOffset)
                        .width(itemWidth)
                        .fillMaxHeight()
                        .padding(2.dp)
                        .clip(RoundedCornerShape(50))
                        .background(colors.primary.copy(alpha = 0.12f))
                )
                Row(
                    modifier = Modifier.fillMaxSize(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    tabs.forEach { tab ->
                        val active = tab == selected
                        val tint = if (active) colors.primary else colors.onSurface.copy(alpha = 0.72f)
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .clickable(role = Role.Tab) { onSelected(tab) },
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            Icon(
                                imageVector = if (active) tab.selectedIcon else tab.icon,
                                contentDescription = tab.label,
                                tint = tint,
                                modifier = Modifier.size(24.dp)
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                tab.label,
                                fontSize = 10.5.sp,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                color = tint
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun HerErrorBanner(controller: PrologueHerController) {
    val message = controller.error ?: return
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(colors.surfaceContainerHigh.copy(alpha = 0.92f))
            .border(0.5.dp, colors.error.copy(alpha = 0.3f), RoundedCornerShape(16.dp))
            .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            message,
            modifier = Modifier.weight(1f),
            color = colors.error,
            fontSize = 12.sp,
            lineHeight = 17.sp
        )
        androidx.compose.foundation.layout.Box(
            modifier = Modifier
                .size(36.dp)
                .clip(CircleShape)
                .clickable { controller.clearError() },
            contentAlignment = Alignment.Center
        ) {
            Icon(Icons.Outlined.Close, contentDescription = "关闭提示", tint = colors.onSurfaceVariant, modifier = Modifier.size(18.dp))
        }
    }
}

@Composable
internal fun HerChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(
                if (selected) colors.secondaryContainer.copy(alpha = 0.9f)
                else colors.surfaceContainerHigh.copy(alpha = 0.5f)
            )
            .border(
                0.5.dp,
                if (selected) colors.primary.copy(alpha = 0.45f) else colors.outlineVariant.copy(alpha = 0.5f),
                RoundedCornerShape(50)
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            label,
            fontSize = 12.sp,
            color = if (selected) colors.onSecondaryContainer else colors.onSurfaceVariant
        )
    }
}

@Composable
internal fun HerSettingRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    trailing: (@Composable () -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .clip(RoundedCornerShape(20.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(CircleShape)
                .background(colors.secondaryContainer.copy(alpha = 0.85f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, contentDescription = null, tint = colors.primary, modifier = Modifier.size(20.dp))
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = colors.onSurface)
            Spacer(Modifier.height(2.dp))
            Text(
                subtitle,
                fontSize = 11.5.sp,
                color = colors.onSurfaceVariant,
                maxLines = 2,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
            )
        }
        if (trailing != null) {
            Spacer(Modifier.width(8.dp))
            trailing()
        }
    }
}

internal fun herDayLabel(epochMillis: Long): String {
    val date = Instant.ofEpochMilli(epochMillis).atZone(ZoneId.systemDefault()).toLocalDate()
    val today = LocalDate.now()
    return when (date) {
        today -> "今天"
        today.minusDays(1) -> "昨天"
        else -> date.format(DateTimeFormatter.ofPattern("M月d日 EEEE", Locale.CHINA))
    }
}

internal fun herClock(epochMillis: Long): String =
    Instant.ofEpochMilli(epochMillis).atZone(ZoneId.systemDefault())
        .format(DateTimeFormatter.ofPattern("HH:mm"))

internal fun herShortDate(epochMillis: Long): String =
    Instant.ofEpochMilli(epochMillis).atZone(ZoneId.systemDefault())
        .format(DateTimeFormatter.ofPattern("M月d日", Locale.CHINA))

internal fun herSameDay(a: Long, b: Long): Boolean =
    Instant.ofEpochMilli(a).atZone(ZoneId.systemDefault()).toLocalDate() ==
        Instant.ofEpochMilli(b).atZone(ZoneId.systemDefault()).toLocalDate()
