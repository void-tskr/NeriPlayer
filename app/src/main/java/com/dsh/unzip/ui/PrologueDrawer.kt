package com.dsh.unzip.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import moe.ouom.neriplayer.ui.effect.glass.AdvancedGlassRole
import moe.ouom.neriplayer.ui.effect.glass.AdvancedGlassSurface
import moe.ouom.neriplayer.ui.effect.glass.enhancedGlassRim
import moe.ouom.neriplayer.ui.theme.LocalHasCustomBackground
import moe.ouom.neriplayer.ui.theme.NeriDesign

/**
 * 侧边抽屉的全局入口：各主页标题左侧的 ≡ 调 [open]，宿主在 AppNavigationScaffold 里
 * 监听 [openToken] 打开 ModalNavigationDrawer。
 */
object PrologueDrawer {
    var openToken by mutableIntStateOf(0)
        private set

    fun open() {
        openToken++
    }

    /** 抽屉里的「私密相册」：让相册页显示解锁界面。 */
    var openPrivateAlbum by mutableStateOf(false)

    /** 抽屉里的「关于」：设置页打开后跳到关于页。 */
    var openAbout by mutableStateOf(false)

    /** 抽屉里的「设置」：设置页打开后回到设置首页。 */
    var openSettingsHome by mutableStateOf(false)
}

/** 回收站（四 tab）或抽屉操作改动数据后，让相册/文件/笔记页重新加载。 */
object PrologueRefresh {
    var version by mutableIntStateOf(0)
        private set

    fun bump() {
        version++
    }
}

@Composable
internal fun PrologueDrawerContent(
    onSettings: () -> Unit,
    onPrivateAlbum: () -> Unit,
    onTrash: () -> Unit,
    onAbout: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val dark = colors.surface.luminance() < 0.5f
    val shape = RoundedCornerShape(topEnd = 30.dp, bottomEnd = 30.dp)
    val hasBackground = LocalHasCustomBackground.current
    val enhanced = NeriDesign.tokens.enhancedEffects
    AdvancedGlassSurface(
        role = AdvancedGlassRole.NavigationRail,
        shape = shape,
        fallbackColor = colors.surfaceContainerLow.copy(
            alpha = if (hasBackground) 0.62f else 0.94f
        ),
        tintColor = colors.surfaceContainerLow,
        modifier = Modifier
            .fillMaxHeight()
            .width(296.dp)
            .then(
                if (enhanced) Modifier.enhancedGlassRim(shape, dark)
                else Modifier
            )
    ) {
        Column(
            Modifier
                .fillMaxHeight()
                .fillMaxWidth()
                .background(colors.surfaceContainerLow.copy(alpha = if (hasBackground) 0.90f else 0.94f))
                .windowInsetsPadding(WindowInsets.statusBars)
                .windowInsetsPadding(WindowInsets.navigationBars)
                .padding(horizontal = 20.dp)
        ) {
            Spacer(Modifier.height(20.dp))
            Text("序", style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(3.dp))
            Text(
                "本地相册 · 音乐 · 文件 · 笔记",
                fontSize = 12.sp,
                color = colors.onSurfaceVariant
            )
            Spacer(Modifier.height(22.dp))
            PrologueDrawerItem(Icons.Outlined.Settings, "设置", onSettings)
            Spacer(Modifier.height(6.dp))
            PrologueDrawerItem(Icons.Outlined.Lock, "私密相册", onPrivateAlbum)
            Spacer(Modifier.height(6.dp))
            PrologueDrawerItem(Icons.Outlined.Delete, "回收站", onTrash)
            Spacer(Modifier.height(6.dp))
            PrologueDrawerItem(Icons.Outlined.Info, "关于", onAbout)
            Spacer(Modifier.weight(1f))
            Text(
                "v${moe.ouom.neriplayer.BuildConfig.VERSION_NAME}",
                fontSize = 11.sp,
                color = colors.onSurfaceVariant
            )
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun PrologueDrawerItem(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(52.dp)
            .clip(RoundedCornerShape(26.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(22.dp)
        )
        Spacer(Modifier.width(14.dp))
        Text(
            label,
            fontSize = 14.5.sp,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}
