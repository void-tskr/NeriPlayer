package moe.ouom.neriplayer.ui.onboarding

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import com.materialkolor.PaletteStyle
import com.materialkolor.dynamiccolor.ColorSpec
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.ui.theme.NeriTheme

/**
 * 引导页的主题输入。界面风格已固定为 Clean 简洁风格，引导里不再有风格选择步骤，
 * 这里只保留主题包装和测试仍在使用的输入快照。
 */
@Immutable
internal data class StartupThemeInputs(
    val isDark: Boolean,
    val dynamicColor: Boolean,
    val seedColorHex: String,
    val paletteStyle: PaletteStyle,
    val colorSpec: ColorSpec.SpecVersion
)

@Composable
internal fun StartupStyleTheme(
    style: UiStyle,
    inputs: StartupThemeInputs,
    animateColors: Boolean = true,
    liquidGlass: Boolean = false,
    enhancedEffects: Boolean = false,
    content: @Composable () -> Unit
) {
    // 忽略旧调用传入的 style，始终走 Clean
    NeriTheme(
        followSystemDark = false,
        forceDark = inputs.isDark,
        dynamicColor = inputs.dynamicColor,
        seedColorHex = inputs.seedColorHex,
        paletteStyle = inputs.paletteStyle,
        colorSpec = inputs.colorSpec,
        uiStyle = UiStyle.Clean,
        liquidGlass = liquidGlass,
        enhancedEffects = enhancedEffects,
        animateColors = animateColors,
        content = content
    )
}
