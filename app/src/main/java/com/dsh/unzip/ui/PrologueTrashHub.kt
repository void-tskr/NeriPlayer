package com.dsh.unzip.ui

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.ui.component.common.CleanSegmentedTabs
import moe.ouom.neriplayer.ui.component.overlay.CleanAlertDialog

/**
 * 抽屉里的「回收站」：一个全屏页，4 个 tab（相册 / 文件 / 笔记 / 私密）。
 * 私密 tab 每次打开都需要先过私密锁屏；相册/文件沿用原有的 PrologueTrash 分桶。
 */
@Composable
internal fun PrologueTrashHubScreen(onClose: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var tab by remember { mutableStateOf(0) }
    var unlockedPrivate by remember { mutableStateOf(false) }
    var showPrivateLock by remember { mutableStateOf(false) }
    var privateAcquiring by remember { mutableStateOf(false) }
    var closing by remember { mutableStateOf(false) }
    var vaultLease by remember { mutableStateOf<ProloguePrivateVault.Lease?>(null) }
    val requestClose: () -> Unit = {
        if (!closing) {
            closing = true
            scope.launch {
                val lease = vaultLease
                vaultLease = null
                if (lease != null) {
                    runCatching { withContext(Dispatchers.IO) { lease.release() } }
                }
                onClose()
            }
        }
    }

    if (showPrivateLock) {
        ProloguePrivateLockScreen(
            onCancel = { showPrivateLock = false },
            onUnlocked = {
                showPrivateLock = false
                privateAcquiring = true
                scope.launch {
                    val lease = runCatching { ProloguePrivateVault.acquireLease(ctx) }.getOrNull()
                    privateAcquiring = false
                    if (lease != null) {
                        vaultLease = lease
                        unlockedPrivate = true
                        tab = 3
                    } else {
                        Toast.makeText(ctx, "解锁私密内容失败", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        )
        return
    }
    if (privateAcquiring || closing) {
        Dialog(
            onDismissRequest = {},
            properties = DialogProperties(
                dismissOnBackPress = false,
                dismissOnClickOutside = false
            )
        ) {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 18.dp)
                ) {
                    CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.5.dp)
                    Text(
                        if (privateAcquiring) "正在解锁私密内容…" else "正在锁定…",
                        fontSize = 14.sp
                    )
                }
            }
        }
        return
    }

    Dialog(
        onDismissRequest = requestClose,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        Box(Modifier.fillMaxSize()) {
            ProloguePrivateBackdrop(Modifier.fillMaxSize())
            Column(
                Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.statusBars)
                    .windowInsetsPadding(WindowInsets.navigationBars)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 6.dp)
                ) {
                    IconButton(onClick = requestClose) {
                        Icon(
                            Icons.AutoMirrored.Outlined.ArrowBack,
                            contentDescription = "返回"
                        )
                    }
                    Text(
                        "回收站",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(1f)
                    )
                }
                CleanSegmentedTabs(
                    labels = listOf("相册", "文件", "笔记", "私密"),
                    selectedIndex = tab,
                    onSelected = { index ->
                        if (index == 3 && !unlockedPrivate) {
                            showPrivateLock = true
                        } else {
                            tab = index
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp)
                )
                Spacer(Modifier.height(8.dp))
                when (tab) {
                    0 -> TrashBucketTab(
                        bucket = PrologueTrash.Bucket.ALBUM,
                        modifier = Modifier.fillMaxWidth().weight(1f)
                    )

                    1 -> TrashBucketTab(
                        bucket = PrologueTrash.Bucket.FILES,
                        modifier = Modifier.fillMaxWidth().weight(1f)
                    )

                    2 -> Box(
                        Modifier
                            .fillMaxWidth()
                            .weight(1f)
                    ) {
                        com.dsh.unzip.ui.notes.PrologueNotesTrashContent(
                            modifier = Modifier.fillMaxSize(),
                            onChanged = { PrologueRefresh.bump() }
                        )
                    }

                    else -> if (unlockedPrivate) {
                        TrashBucketTab(
                            bucket = PrologueTrash.Bucket.PRIVATE,
                            modifier = Modifier.fillMaxWidth().weight(1f)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TrashBucketTab(
    bucket: PrologueTrash.Bucket,
    modifier: Modifier = Modifier
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var entries by remember(bucket) { mutableStateOf<List<PrologueTrash.Entry>>(emptyList()) }
    var loaded by remember(bucket) { mutableStateOf(false) }
    var refresh by remember(bucket) { mutableStateOf(0) }
    var clearConfirm by remember(bucket) { mutableStateOf(false) }
    var deleteForeverEntry by remember(bucket) { mutableStateOf<PrologueTrash.Entry?>(null) }

    LaunchedEffect(refresh, bucket) {
        entries = withContext(Dispatchers.IO) { PrologueTrash.list(ctx, bucket) }
        loaded = true
    }

    Column(modifier) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
        ) {
            Text(
                "${entries.size} 项",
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
                    "回收站是空的",
                    fontSize = 17.sp,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    "删除的照片和文件会暂存在这里，可以恢复或永久删除",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            else -> LazyColumn(
                contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 32.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                items(entries, key = { it.file.absolutePath }) { entry ->
                    TrashRow(
                        entry = entry,
                        onRestore = {
                            scope.launch {
                                val target = withContext(Dispatchers.IO) {
                                    PrologueTrash.restore(ctx, entry)
                                }
                                Toast.makeText(
                                    ctx,
                                    if (target != null) "已恢复"
                                    else "恢复失败",
                                    Toast.LENGTH_SHORT
                                ).show()
                                refresh++
                                PrologueRefresh.bump()
                            }
                        },
                        onDeleteForever = { deleteForeverEntry = entry }
                    )
                }
            }
        }
    }

    val pendingDelete = deleteForeverEntry
    if (pendingDelete != null) {
        CleanAlertDialog(
            modifier = Modifier,
            icon = null,
            properties = DialogProperties(),
            onDismissRequest = { deleteForeverEntry = null },
            title = { Text("永久删除") },
            text = { Text("永久删除「${pendingDelete.displayName}」后无法恢复。") },
            confirmButton = {
                TextButton(onClick = {
                    deleteForeverEntry = null
                    scope.launch {
                        val ok = withContext(Dispatchers.IO) {
                            PrologueTrash.deleteForever(pendingDelete)
                        }
                        Toast.makeText(
                            ctx,
                            if (ok) "已永久删除" else "删除失败",
                            Toast.LENGTH_SHORT
                        ).show()
                        refresh++
                        PrologueRefresh.bump()
                    }
                }) { Text("永久删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { deleteForeverEntry = null }) { Text("取消") }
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
            title = { Text("清空${bucket.title}") },
            text = {
                Column(Modifier.fillMaxWidth()) {
                    Text("回收站里的 ${entries.size} 项会被永久删除，清空后无法恢复。")
                    Spacer(Modifier.height(18.dp))
                    ProloguePillButton("清空回收站", danger = true) {
                        clearConfirm = false
                        scope.launch {
                            withContext(Dispatchers.IO) { PrologueTrash.clear(ctx, bucket) }
                            Toast.makeText(ctx, "已清空回收站", Toast.LENGTH_SHORT).show()
                            refresh++
                            PrologueRefresh.bump()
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
