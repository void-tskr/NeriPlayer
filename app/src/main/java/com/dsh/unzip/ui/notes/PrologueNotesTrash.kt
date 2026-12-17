package com.dsh.unzip.ui.notes

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import com.dsh.unzip.ui.ProloguePillButton
import com.dsh.unzip.ui.PrologueRefresh
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.ui.component.overlay.CleanAlertDialog
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 全局回收站页里的「笔记」tab 内容（页面外壳由 PrologueTrashHub 提供）。
 *
 * 只读取 notes 数据层里 deletedAt 非空的笔记；锁定笔记在回收站里同样不显示标题/摘要。
 * 恢复 / 永久删除 / 清空都会同时通知 [PrologueRefresh]，让笔记页、抽屉等处的计数刷新。
 *
 * @param modifier 由宿主页面控制尺寸
 * @param onChanged 数据变化后的额外回调（可选）
 */
@Composable
internal fun PrologueNotesTrashContent(
    modifier: Modifier = Modifier,
    onChanged: () -> Unit = {}
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var entries by remember { mutableStateOf<List<NoteMeta>>(emptyList()) }
    var loaded by remember { mutableStateOf(false) }
    var refresh by remember { mutableStateOf(0) }
    var pendingDelete by remember { mutableStateOf<NoteMeta?>(null) }
    var clearConfirm by remember { mutableStateOf(false) }

    fun notifyChanged() {
        refresh++
        PrologueRefresh.bump()
        onChanged()
    }

    LaunchedEffect(refresh, PrologueRefresh.version) {
        val snapshot = runCatching { PrologueNotesStore.snapshot(context) }.getOrNull()
        entries = snapshot
            ?.notes
            ?.filter { it.deletedAt != null }
            ?.sortedByDescending { it.deletedAt }
            .orEmpty()
        loaded = true
    }

    Column(modifier = modifier) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
        ) {
            Text(
                "${entries.size} 条",
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f)
            )
            TextButton(
                onClick = { clearConfirm = true },
                enabled = entries.isNotEmpty()
            ) {
                Text(
                    "清空",
                    color = if (entries.isEmpty()) {
                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                    } else {
                        MaterialTheme.colorScheme.error
                    }
                )
            }
        }

        when {
            !loaded -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }

            entries.isEmpty() -> Column(
                modifier = Modifier.fillMaxSize(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Icon(
                    Icons.Outlined.Delete,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
                    modifier = Modifier.size(40.dp)
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    "笔记回收站是空的",
                    fontSize = 17.sp,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    "删除的笔记会暂存在这里，可以恢复或永久删除",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            else -> LazyColumn(
                contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 32.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                items(entries, key = { it.id }) { meta ->
                    NoteTrashRow(
                        meta = meta,
                        onRestore = {
                            scope.launch {
                                val count = PrologueNotesStore.restore(context, listOf(meta.id))
                                Toast.makeText(
                                    context,
                                    if (count > 0) "已恢复" else "恢复失败",
                                    Toast.LENGTH_SHORT
                                ).show()
                                notifyChanged()
                            }
                        },
                        onDeleteForever = { pendingDelete = meta }
                    )
                }
            }
        }
    }

    val deleting = pendingDelete
    if (deleting != null) {
        CleanAlertDialog(
            modifier = Modifier,
            icon = null,
            properties = DialogProperties(),
            onDismissRequest = { pendingDelete = null },
            title = { Text("永久删除") },
            text = {
                Text(
                    if (deleting.locked) {
                        "永久删除这篇私密笔记后无法恢复，关联的图片也会被清理。"
                    } else {
                        "永久删除「${deleting.title.ifBlank { "未命名笔记" }}」后无法恢复，关联的图片也会被清理。"
                    }
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingDelete = null
                    scope.launch {
                        val count = PrologueNotesStore.deleteForever(context, listOf(deleting.id))
                        Toast.makeText(
                            context,
                            if (count > 0) "已永久删除" else "删除失败",
                            Toast.LENGTH_SHORT
                        ).show()
                        notifyChanged()
                    }
                }) { Text("永久删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text("取消") }
            }
        )
    }

    if (clearConfirm) {
        CleanAlertDialog(
            modifier = Modifier,
            icon = null,
            properties = DialogProperties(),
            textBottomPadding = 0.dp,
            onDismissRequest = { clearConfirm = false },
            title = { Text("清空笔记回收站") },
            text = {
                Column(Modifier.fillMaxWidth()) {
                    Text("回收站里的 ${entries.size} 条笔记会被永久删除，清空后无法恢复。")
                    Spacer(Modifier.height(18.dp))
                    ProloguePillButton("清空回收站", danger = true) {
                        clearConfirm = false
                        scope.launch {
                            PrologueNotesStore.emptyTrash(context)
                            Toast.makeText(context, "已清空回收站", Toast.LENGTH_SHORT).show()
                            notifyChanged()
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    ProloguePillButton("取消") { clearConfirm = false }
                }
            },
            confirmButton = {},
            dismissButton = null
        )
    }
}

/** 回收站行：标题/摘要（锁定笔记隐藏）、删除时间，右侧 44dp 高的恢复/永久删除。 */
@Composable
private fun NoteTrashRow(
    meta: NoteMeta,
    onRestore: () -> Unit,
    onDeleteForever: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp)
            .clip(RoundedCornerShape(16.dp)),
        shape = RoundedCornerShape(16.dp),
        color = colors.surfaceContainerHigh
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(colors.onSurface.copy(alpha = 0.06f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    if (meta.locked) Icons.Outlined.Lock else Icons.Outlined.Description,
                    contentDescription = null,
                    tint = colors.onSurfaceVariant
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    if (meta.locked) "已锁定笔记" else meta.title.ifBlank { "未命名笔记" },
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    if (meta.locked) "解锁后查看内容" else meta.excerpt.ifBlank { "还没有内容" },
                    fontSize = 12.sp,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    "删除于 " + SimpleDateFormat("M月d日 HH:mm", Locale.getDefault())
                        .format(Date(meta.deletedAt ?: 0L)),
                    fontSize = 11.sp,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Column(horizontalAlignment = Alignment.End) {
                TextButton(
                    onClick = onRestore,
                    modifier = Modifier.heightIn(min = 44.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Text("恢复", fontSize = 13.sp)
                }
                TextButton(
                    onClick = onDeleteForever,
                    modifier = Modifier.heightIn(min = 44.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Text("永久删除", fontSize = 13.sp, color = colors.error)
                }
            }
        }
    }
}
