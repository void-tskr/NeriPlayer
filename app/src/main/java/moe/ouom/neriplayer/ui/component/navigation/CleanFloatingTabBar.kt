package moe.ouom.neriplayer.ui.component.navigation

import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.first
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavDestination
import moe.ouom.neriplayer.navigation.Destinations
import moe.ouom.neriplayer.ui.effect.glass.AdvancedGlassRole
import moe.ouom.neriplayer.ui.effect.glass.AdvancedGlassSurface
import moe.ouom.neriplayer.ui.effect.glass.enhancedGlassRim
import moe.ouom.neriplayer.ui.haptic.performHapticFeedback
import moe.ouom.neriplayer.ui.theme.NeriDesign
import kotlin.math.roundToInt

private val FloatingBarHeight = 64.dp
private val FloatingBarHorizontalMargin = 16.dp
// floats clear of the system gesture strip so a press-and-slide never reads as a home swipe
private val FloatingBarBottomMargin = 16.dp

/**
 * Floating capsule tab bar for the clean style, after the iOS 26 tab bar: inset glass capsule
 * with a hairline rim and a soft shadow, a quiet pill behind the selected tab, and on drag a
 * larger glass lens that lifts out of the bar, follows the finger and magnifies the tab below.
 */
internal data class CleanTabBarItem(
    val label: String,
    val icon: ImageVector,
    val selectedIcon: ImageVector? = null
)

/**
 * Floating capsule tab bar for the clean style, after the iOS 26 tab bar: inset glass capsule
 * with a hairline rim and a soft shadow, a quiet pill behind the selected tab, and on drag a
 * larger glass lens that lifts out of the bar, follows the finger and magnifies the tab below.
 *
 * Destinations 版本保留给全局导航；内部四项 dock 使用通用 item 重载，两处共用同一套实现。
 */
@Composable
internal fun CleanFloatingTabBar(
    items: List<Pair<Destinations, ImageVector>>,
    currentDestination: NavDestination?,
    onItemSelected: (Destinations) -> Unit,
    modifier: Modifier = Modifier,
    showLabels: Boolean = true,
    useLens: Boolean = true
) {
    val selectedIndex = items.indexOfFirst { (dest, _) ->
        isNeriNavigationDestinationSelected(currentDestination, dest)
    }
    val labels = items.map { stringResource(it.first.labelResId) }
    CleanFloatingTabBarImpl(
        itemCount = items.size,
        selectedIndex = selectedIndex,
        labelFor = { index -> labels.getOrElse(index) { "" } },
        iconFor = { index -> items[index].second },
        selectedIconFor = { index -> cleanSelectedTabIcon(items[index].first) },
        onItemSelected = { index ->
            if (index in items.indices) {
                onItemSelected(items[index].first)
            }
        },
        onItemPositioned = { index, coordinates ->
            if (items.getOrNull(index)?.first == Destinations.Her) {
                com.dsh.unzip.ui.her.PrologueHerDockAnchor.centerInWindow =
                    coordinates.boundsInWindow().center
            }
        },
        modifier = modifier,
        showLabels = showLabels,
        useLens = useLens
    )
}

/** 通用 item 版本：内部四项 dock 与全局 dock 共用同一套玻璃、选中透镜和拖动动画。 */
@Composable
internal fun CleanFloatingTabBar(
    items: List<CleanTabBarItem>,
    selectedIndex: Int,
    onItemSelected: (Int) -> Unit,
    modifier: Modifier = Modifier,
    showLabels: Boolean = true,
    useLens: Boolean = true
) {
    val labels = items.map { it.label }
    CleanFloatingTabBarImpl(
        itemCount = items.size,
        selectedIndex = selectedIndex,
        labelFor = { index -> labels.getOrElse(index) { "" } },
        iconFor = { index -> items[index].icon },
        selectedIconFor = { index -> items[index].selectedIcon },
        onItemSelected = onItemSelected,
        onItemPositioned = { _, _ -> },
        modifier = modifier,
        showLabels = showLabels,
        useLens = useLens
    )
}

@Composable
private fun CleanFloatingTabBarImpl(
    itemCount: Int,
    selectedIndex: Int,
    labelFor: (Int) -> String,
    iconFor: (Int) -> ImageVector,
    selectedIconFor: (Int) -> ImageVector?,
    onItemSelected: (Int) -> Unit,
    onItemPositioned: (Int, LayoutCoordinates) -> Unit,
    modifier: Modifier = Modifier,
    showLabels: Boolean = true,
    useLens: Boolean = true
) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val dark = colors.surface.luminance() < 0.5f
    val enhanced = NeriDesign.tokens.enhancedEffects
    val tabDrag = remember { CleanTabDragState() }
    val host = remember { LensHost() }
    val latestOnItemSelected by rememberUpdatedState(onItemSelected)
    val latestOnItemPositioned by rememberUpdatedState(onItemPositioned)
    val latestSelectedIndex by rememberUpdatedState(selectedIndex)
    val density = LocalDensity.current
    val barHeightPx = with(density) { FloatingBarHeight.toPx() }
    val barLayer = rememberGraphicsLayer()
    val lensPath = remember { Path() }
    SideEffect { tabDrag.trimItems(itemCount) }
    LaunchedEffect(selectedIndex, tabDrag.layoutVersion) {
        tabDrag.settleOn(selectedIndex)
    }
    if (enhanced) {
        LaunchedEffect(tabDrag) {
            // 只在透镜被按住或正在移动时逐帧推进果冻弹簧，静止时不占用帧
            while (true) {
                snapshotFlow { tabDrag.jellyActive() }.first { it }
                tabDrag.runJelly()
            }
        }
    }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.navigationBars)
            .padding(
                start = FloatingBarHorizontalMargin,
                end = FloatingBarHorizontalMargin,
                bottom = FloatingBarBottomMargin
            )
            .onGloballyPositioned { host.coordinates = it }
    ) {
        AdvancedGlassSurface(
            role = AdvancedGlassRole.BottomNavigation,
            modifier = Modifier
                .fillMaxWidth()
                .height(FloatingBarHeight)
                .shadow(
                    elevation = if (enhanced) 26.dp else 18.dp,
                    shape = CircleShape,
                    clip = false,
                    ambientColor = Color.Black.copy(alpha = 0.06f),
                    spotColor = Color.Black.copy(alpha = if (dark) 0.3f else 0.12f)
                )
                .then(if (enhanced) Modifier.enhancedGlassRim(CircleShape, dark) else Modifier.border(
                    width = 0.5.dp,
                    color = if (dark) Color.White.copy(alpha = 0.10f) else Color.White.copy(alpha = 0.7f),
                    shape = CircleShape
                )),
            shape = CircleShape,
            // 无模糊时内容会从悬浮底栏后面滚过, 半透明底色会透出杂乱内容, 直接用纯色
            fallbackColor = colors.surfaceContainerLow,
            tintColor = colors.surfaceContainerLow
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .fillMaxHeight()
                    .padding(horizontal = 6.dp)
                    .onGloballyPositioned { tabDrag.bar = it }
                    .cleanTabDragGesture(tabDrag, enhanced) { index ->
                        if (index == latestSelectedIndex) return@cleanTabDragGesture
                        latestOnItemSelected(index)
                    }
                    .then(
                        if (useLens) {
                            Modifier.drawWithContent {
                                drawBarContentAroundIndicator(
                                    layer = barLayer,
                                    indicator = tabDrag.indicatorRect(barHeightPx, density, enhanced),
                                    path = lensPath
                                )
                            }
                        } else {
                            Modifier
                        }
                    ),
                verticalAlignment = Alignment.CenterVertically
            ) {
                for (index in 0 until itemCount) {
                    val selected = index == selectedIndex
                    val label = labelFor(index)
                    val icon = iconFor(index)
                    val selectedIcon = selectedIconFor(index)
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .then(
                                if (!useLens) {
                                    Modifier.drawBehind {
                                        if (selected) {
                                            val inset = 6.dp.toPx()
                                            val pillWidth = (size.width - inset * 2f).coerceAtLeast(0f)
                                            val pillHeight = (size.height - inset * 2f).coerceAtLeast(0f)
                                            drawRoundRect(
                                                color = colors.primary.copy(alpha = 0.12f),
                                                topLeft = Offset(inset, inset),
                                                size = Size(pillWidth, pillHeight),
                                                cornerRadius = CornerRadius(pillHeight / 2f)
                                            )
                                        }
                                    }
                                } else {
                                    Modifier
                                }
                            )
                            .onGloballyPositioned {
                                tabDrag.reportItem(index, it)
                                latestOnItemPositioned(index, it)
                            }
                            .semantics {
                                role = Role.Tab
                                this.selected = selected
                            }
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null
                            ) {
                                context.performHapticFeedback()
                                latestOnItemSelected(index)
                            },
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        TabGlyph(icon, selectedIcon, selected, label, showLabels)
                    }
                }
            }
        }

        if (useLens) {
            CleanTabIndicator(
                tabDrag = tabDrag,
                hostCoordinates = { host.coordinates },
                barLayer = barLayer,
                barHeightPx = barHeightPx,
                dark = dark,
                enhanced = enhanced
            )
        }
    }
}

@Composable
private fun TabGlyph(
    icon: ImageVector,
    selectedIcon: ImageVector?,
    selected: Boolean,
    label: String,
    showLabel: Boolean = true
) {
    val colors = MaterialTheme.colorScheme
    val tint = if (selected) colors.primary else colors.onSurface.copy(alpha = 0.72f)
    CompositionLocalProvider(LocalContentColor provides tint) {
        CleanTabIconGlyph(icon, selectedIcon, selected, label)
    }
    if (showLabel) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(
                fontSize = 10.5.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
            ),
            color = tint,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis
        )
    }
}

private class LensHost {
    var coordinates: LayoutCoordinates? = null
}
