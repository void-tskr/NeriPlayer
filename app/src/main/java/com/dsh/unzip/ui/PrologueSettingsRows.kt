package com.dsh.unzip.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun PrologueInfoRows(items: List<Pair<String, String>>) {
    Column(Modifier.fillMaxWidth()) {
        items.forEachIndexed { index, (title, subtitle) ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp)
            ) {
                Column {
                    Text(title, fontSize = 16.sp, color = MaterialTheme.colorScheme.onSurface)
                    Spacer(Modifier.height(2.dp))
                    Text(
                        subtitle,
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            if (index != items.lastIndex) {
                HorizontalDivider(
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f),
                    modifier = Modifier.padding(start = 16.dp)
                )
            }
        }
    }
}

@Composable
fun PrologueLibraryHint(route: String?, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val prefs = remember { ctx.getSharedPreferences("prologue_hints", Context.MODE_PRIVATE) }
    var seen by remember { mutableStateOf(prefs.getBoolean("library_hint_seen", false)) }
    val onMusic = route == "home" || route == "library"
    if (!onMusic || seen) return
    LaunchedEffect(route) {
        if (route == "library") {
            prefs.edit().putBoolean("library_hint_seen", true).apply()
            seen = true
        }
    }
    Row(
        modifier = modifier.padding(bottom = 4.dp),
        horizontalArrangement = Arrangement.Center
    ) {
        val active = route == "library"
        Box(
            Modifier
                .size(4.dp)
                .clip(CircleShape)
                .background(
                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (active) 0.75f else 0.35f)
                )
        )
        Spacer(Modifier.width(6.dp))
        Box(
            Modifier
                .size(4.dp)
                .clip(CircleShape)
                .background(
                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (active) 0.35f else 0.75f)
                )
        )
    }
}

object PrologueBg {
    var isLight: Boolean = false
    var setLightAlpha: ((Float) -> Unit)? = null
}


object PrologueDock {
    var onDrag: ((Float) -> Unit)? = null
    var onRelease: ((Float) -> Unit)? = null
}

fun prologueGlassToast(ctx: android.content.Context, message: String) {
    try {
        val tv = android.widget.TextView(ctx).apply {
            text = message
            setTextColor(0xFFFFFFFF.toInt())
            textSize = 13f
            val pad = (ctx.resources.displayMetrics.density * 16).toInt()
            val padV = (ctx.resources.displayMetrics.density * 10).toInt()
            setPadding(pad, padV, pad, padV)
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = 22f * ctx.resources.displayMetrics.density
                setColor(0xE61C1B20.toInt())
                setStroke((ctx.resources.displayMetrics.density).toInt(), 0x33FFFFFF)
            }
        }
        android.widget.Toast(ctx).apply {
            duration = android.widget.Toast.LENGTH_SHORT
            view = tv
        }.show()
    } catch (_: Exception) {
    }
}
