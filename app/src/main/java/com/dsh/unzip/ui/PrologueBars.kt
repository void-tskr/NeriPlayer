package com.dsh.unzip.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.ui.draw.shadow
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** 统一的玻璃操作栏：图标 + 文字居中，超出可横向滑动。 */
@Composable
fun PrologueActionBar(
    actions: List<Pair<String, ImageVector>>,
    onAction: (Int) -> Unit,
    modifier: Modifier = Modifier,
    dangerIndex: Int = -1
) {
    moe.ouom.neriplayer.ui.effect.glass.AdvancedGlassSurface(
        role = moe.ouom.neriplayer.ui.effect.glass.AdvancedGlassRole.BottomNavigation,
        shape = androidx.compose.foundation.shape.CircleShape,
        fallbackColor = MaterialTheme.colorScheme.surfaceContainerLow,
        tintColor = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier
            .height(64.dp)
            .shadow(
                elevation = 18.dp,
                shape = androidx.compose.foundation.shape.CircleShape,
                clip = false
            )
            .border(
                0.5.dp,
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                androidx.compose.foundation.shape.CircleShape
            )
            .clip(androidx.compose.foundation.shape.CircleShape)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            actions.forEachIndexed { index, (label, icon) ->
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(14.dp))
                        .clickable { onAction(index) }
                        .padding(vertical = 6.dp)
                ) {
                    Icon(
                        icon,
                        contentDescription = label,
                        modifier = Modifier.size(20.dp),
                        tint = if (index == dangerIndex) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        label,
                        fontSize = 10.sp,
                        maxLines = 1,
                        textAlign = TextAlign.Center,
                        color = if (index == dangerIndex) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.onSurface
                    )
                }
            }
        }
    }
}
