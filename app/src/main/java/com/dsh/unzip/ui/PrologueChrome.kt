package com.dsh.unzip.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp

/** 多选态时用操作栏替换底部 dock，并隐藏迷你播放条。 */
object PrologueChrome {
    var selectionActions: List<Pair<String, ImageVector>> by mutableStateOf(emptyList())
    var selectionHandler: ((Int) -> Unit)? by mutableStateOf(null)

    val active: Boolean get() = selectionActions.isNotEmpty() && selectionHandler != null

    fun enter(actions: List<Pair<String, ImageVector>>, handler: (Int) -> Unit) {
        selectionActions = actions
        selectionHandler = handler
    }

    fun exit() {
        selectionActions = emptyList()
        selectionHandler = null
    }
}

@androidx.compose.runtime.Composable
internal fun PrologueGlassPanel(
    modifier: androidx.compose.ui.Modifier = androidx.compose.ui.Modifier,
    shape: androidx.compose.ui.graphics.Shape = androidx.compose.foundation.shape.RoundedCornerShape(20.dp),
    role: moe.ouom.neriplayer.ui.effect.glass.AdvancedGlassRole = moe.ouom.neriplayer.ui.effect.glass.AdvancedGlassRole.SettingsSection,
    content: @androidx.compose.runtime.Composable androidx.compose.foundation.layout.BoxScope.() -> Unit
) {
    moe.ouom.neriplayer.ui.effect.glass.AdvancedGlassSurface(
        role = role,
        shape = shape,
        fallbackColor = androidx.compose.material3.MaterialTheme.colorScheme.surface.copy(alpha = 0.82f),
        modifier = modifier
    ) { content() }
}

