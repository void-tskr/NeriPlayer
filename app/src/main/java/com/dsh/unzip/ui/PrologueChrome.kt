package com.dsh.unzip.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.Modifier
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


@androidx.compose.runtime.Composable
internal fun PrologueGlassDialog(
    onDismiss: () -> Unit,
    content: @androidx.compose.runtime.Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit
) {
    androidx.compose.ui.window.Dialog(
        onDismissRequest = onDismiss,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)
    ) {
        var visible by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
        androidx.compose.runtime.LaunchedEffect(Unit) { visible = true }
        androidx.compose.foundation.layout.Box(
            modifier = androidx.compose.ui.Modifier
                .fillMaxSize()
                .clickable(
                    interactionSource = androidx.compose.runtime.remember {
                        androidx.compose.foundation.interaction.MutableInteractionSource()
                    },
                    indication = null
                ) { onDismiss() },
            contentAlignment = androidx.compose.ui.Alignment.Center
        ) {
            androidx.compose.animation.AnimatedVisibility(
                visible = visible,
                enter = androidx.compose.animation.scaleIn(
                    initialScale = 0.92f,
                    animationSpec = androidx.compose.animation.core.spring(
                        dampingRatio = 0.78f,
                        stiffness = 520f
                    )
                ) + androidx.compose.animation.fadeIn(),
                exit = androidx.compose.animation.scaleOut(targetScale = 0.92f) +
                    androidx.compose.animation.fadeOut()
            ) {
                PrologueGlassPanel(
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(24.dp),
                    modifier = androidx.compose.ui.Modifier
                        .padding(horizontal = 24.dp)
                        .fillMaxWidth()
                ) {
                    androidx.compose.foundation.layout.Column(
                        modifier = androidx.compose.ui.Modifier.padding(20.dp),
                        content = content
                    )
                }
            }
        }
    }
}

@androidx.compose.runtime.Composable
internal fun rememberPopupScaleModifier(): androidx.compose.ui.Modifier {
    val scale = androidx.compose.runtime.remember {
        androidx.compose.animation.core.Animatable(0.92f)
    }
    val alpha = androidx.compose.runtime.remember {
        androidx.compose.animation.core.Animatable(0f)
    }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        androidx.compose.animation.core.coroutineScope {
            launch {
                scale.animateTo(
                    1f,
                    androidx.compose.animation.core.spring(dampingRatio = 0.78f, stiffness = 520f)
                )
            }
            launch {
                alpha.animateTo(1f, androidx.compose.animation.core.tween(140))
            }
        }
    }
    return androidx.compose.ui.Modifier.graphicsLayer {
        scaleX = scale.value
        scaleY = scale.value
        this.alpha = alpha.value
    }
}
