package moe.ouom.neriplayer.ui.effect.glass

internal enum class AdvancedGlassRole {
    MiniPlayer,
    BottomNavigation,
    /** 页面内的独立 dock：采样背景但不对页面内容做 contentBlur，避免把自己的图标一起糊掉。 */
    FloatingDock,
    NavigationRail,
    ScreenTopTab,
    SettingsGroup,
    SettingsHeader,
    SettingsSection,
    PlaylistSheet,
    SemanticCard,
    ExploreTag,
    ThemeModeToggle,
    InlineControl
}

internal fun isGlobalAdvancedGlassNavigation(role: AdvancedGlassRole): Boolean =
    role == AdvancedGlassRole.MiniPlayer || role == AdvancedGlassRole.BottomNavigation ||
        role == AdvancedGlassRole.FloatingDock || role == AdvancedGlassRole.NavigationRail

internal fun advancedGlassRegionNavigationOwner(role: AdvancedGlassRole, navigationOwner: Any?): Any? =
    if (isGlobalAdvancedGlassNavigation(role)) null else navigationOwner
