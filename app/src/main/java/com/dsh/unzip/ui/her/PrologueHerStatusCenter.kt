package com.dsh.unzip.ui.her

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import moe.ouom.neriplayer.ui.component.overlay.DropdownMenu
import moe.ouom.neriplayer.ui.component.overlay.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.ui.component.overlay.CleanAlertDialog

/** User actions wired to the real Controller/Coordinator; defaults keep previews/tests safe. */
internal class HerStatusActions(
    val moduleChange: (HerStatusModule) -> Unit = {},
    val queryChange: (String) -> Unit = {},
    val kindChange: (String) -> Unit = {},
    val layerChange: (String) -> Unit = {},
    val statusChange: (String) -> Unit = {},
    val loadMore: () -> Unit = {},
    val retrySearch: () -> Unit = {},
    val selectMemory: (String) -> Unit = {},
    val backToList: () -> Unit = {},
    val updateMemory: (
        HerMemory, String, String, Int, Boolean, (HerStateCommitResult) -> Unit
    ) -> Unit = { _, _, _, _, _, _ -> },
    val confirmMemory: (HerMemory, (HerStateCommitResult) -> Unit) -> Unit = { _, _ -> },
    val eraseMemory: (HerMemory, (HerStateCommitResult) -> Unit) -> Unit = { _, _ -> },
    val pickPortrait: () -> Unit = {},
    val clearPortrait: () -> Unit = {},
    val writeDiary: () -> Unit = {},
    val generateSelf: () -> Unit = {},
    val openDiaryArchive: () -> Unit = {},
    val openPersona: () -> Unit = {},
    val checkUnknownDispatches: () -> Unit = {},
    val isolateUnknown: (String) -> Unit = {},
    val markUnknownUnresolved: (String) -> Unit = {},
    val endUnknownIntention: (String) -> Unit = {}
)

internal fun herStatusCommitError(result: HerStateCommitResult): String = when (result) {
    is HerStateCommitResult.Committed -> ""
    is HerStateCommitResult.Conflict -> "状态已被其他操作更新，请重试"
    is HerStateCommitResult.BackupFailed -> "提交前备份失败，已取消：" + (result.cause.message ?: "未知错误")
    is HerStateCommitResult.PersistFailed -> "保存失败，原数据未修改：" + (result.cause.message ?: "未知错误")
    is HerStateCommitResult.Unavailable -> "读取状态失败，已停止写入"
    is HerStateCommitResult.TransformFailed -> "状态更新失败：" + (result.cause.message ?: "未知错误")
    is HerStateCommitResult.PermissionDenied -> "权限拒绝：" + result.reason
    is HerStateCommitResult.AccessStale -> "权限已失效：" + result.reason
}

internal fun encodeHerPortraitUri(context: Context, uri: Uri, maxSide: Int = 1024): String? {
    val bytes = runCatching {
        context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
    }.getOrNull() ?: return null
    val bitmap = runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }.getOrNull()
        ?: return null
    val side = maxSide.coerceAtLeast(256)
    val scale = minOf(1f, side.toFloat() / maxOf(bitmap.width, bitmap.height).coerceAtLeast(1))
    val scaled = if (scale < 1f) {
        Bitmap.createScaledBitmap(
            bitmap,
            (bitmap.width * scale).toInt().coerceAtLeast(1),
            (bitmap.height * scale).toInt().coerceAtLeast(1),
            true
        )
    } else bitmap
    val output = ByteArrayOutputStream()
    val ok = runCatching { scaled.compress(Bitmap.CompressFormat.JPEG, 88, output) }.getOrDefault(false)
    if (!ok) return null
    return Base64.encodeToString(output.toByteArray(), Base64.NO_WRAP)
}

/**
 * Production integration inside the existing character home tab. It only calls
 * Controller APIs; no core state is mutated from Compose and every query/action
 * remains scoped to the current local owner Access.
 */
@Composable
internal fun HerCharacterStatusCenter(
    controller: PrologueHerController,
    selectedModule: HerStatusModule,
    onSelectModule: (HerStatusModule) -> Unit,
    query: String,
    onQueryChange: (String) -> Unit,
    kind: String,
    onKindChange: (String) -> Unit,
    layer: String,
    onLayerChange: (String) -> Unit,
    status: String,
    onStatusChange: (String) -> Unit,
    selectedMemoryId: String?,
    onSelectMemory: (String?) -> Unit,
    limit: Int,
    onLoadMore: () -> Unit,
    viewModel: PrologueHerStatusViewModel,
    onOpenDiaryArchive: () -> Unit,
    onOpenPersona: () -> Unit
) {
    val context = LocalContext.current
    val state = controller.state
    val access = remember(state) { state.localOwnerMemoryAccess() }
    val scopeId = access?.scopeId
    val now = remember(state.stateRevision, scopeId) { System.currentTimeMillis() }
    val graph = remember(state, scopeId, now) { buildHerStatusGraph(state, access, now) }
    val overview = remember(state, access, graph, controller.reflexEntries, now) {
        buildHerStatusCenterUi(state, access, graph, controller.reflexEntries, now)
    }
    val detail = remember(state, scopeId, selectedMemoryId, graph, now) {
        selectedMemoryId?.let { buildHerStatusMemoryDetail(state, access, it, graph, now) }
    }
    val scopedSearch = viewModel.searchState.takeIf { it.scopeId == scopeId.orEmpty() }
        ?: HerStatusMemorySearchState(
            scopeId = scopeId.orEmpty(),
            page = HerStatusMemoryPageUi(scopeId = scopeId.orEmpty(), layer = layer)
        )
    val retryKey = remember { mutableIntStateOf(0) }
    var expandedFeeling by rememberSaveable { mutableStateOf(false) }
    val coroutineScope = rememberCoroutineScope()
    val portraitLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) {
            coroutineScope.launch {
                val encoded = withContext(Dispatchers.IO) {
                    encodeHerPortraitUri(context, uri)
                }
                if (encoded == null) {
                    Toast.makeText(context, "立绘读取失败", Toast.LENGTH_SHORT).show()
                } else {
                    controller.savePersona(
                        controller.state.persona.copy(portraitBase64 = encoded)
                    ) { result ->
                        Toast.makeText(
                            context,
                            if (result is HerStateCommitResult.Committed) "立绘已更换"
                            else "立绘保存失败：" + herStatusCommitError(result),
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
        }
    }

    LaunchedEffect(scopeId) {
        viewModel.onScopeBinding(scopeId)
        if (selectedMemoryId != null) onSelectMemory(null)
    }
    LaunchedEffect(
        scopeId, state.stateRevision, state.messages.size, selectedModule, selectedMemoryId,
        query, kind, layer, status, limit, retryKey.intValue
    ) {
        if (scopeId == null || access == null) {
            viewModel.onScopeBinding(null)
            return@LaunchedEffect
        }
        if (selectedModule != HerStatusModule.MEMORY || selectedMemoryId != null) return@LaunchedEffect
        if (query.isNotBlank() || kind != HER_MEMORY_FILTER_ALL ||
            layer != HER_STATUS_LAYER_ALL || status != HER_MEMORY_FILTER_ALL
        ) {
            delay(160)
        }
        viewModel.search(
            state = state,
            access = access,
            query = HerStatusMemoryQuery(query, kind, layer, status),
            limit = limit,
            reflexEntries = controller.reflexEntries,
            now = System.currentTimeMillis()
        )
    }

    val actions = HerStatusActions(
        moduleChange = { module ->
            onSelectModule(module)
            if (module != HerStatusModule.MEMORY) onSelectMemory(null)
        },
        queryChange = onQueryChange,
        kindChange = onKindChange,
        layerChange = onLayerChange,
        statusChange = onStatusChange,
        loadMore = onLoadMore,
        retrySearch = { retryKey.intValue++ },
        selectMemory = { onSelectMemory(it) },
        backToList = { onSelectMemory(null) },
        updateMemory = { memory, content, memoryKind, importance, confirmed, done ->
            controller.updateMemory(memory.id, content, memoryKind, importance, confirmed, done)
        },
        confirmMemory = { memory, done -> controller.confirmMemory(memory.id, true, done) },
        eraseMemory = { memory, done -> controller.eraseMemoryPermanently(memory.id, done) },
        pickPortrait = { portraitLauncher.launch("image/*") },
        clearPortrait = {
            controller.savePersona(controller.state.persona.copy(portraitBase64 = "")) { result ->
                Toast.makeText(
                    context,
                    if (result is HerStateCommitResult.Committed) "已恢复默认立绘"
                    else "清除失败：" + herStatusCommitError(result),
                    Toast.LENGTH_SHORT
                ).show()
            }
        },
        writeDiary = { controller.generateDiary() },
        generateSelf = { controller.generateSelf() },
        openDiaryArchive = onOpenDiaryArchive,
        openPersona = onOpenPersona,
        checkUnknownDispatches = { controller.checkUnknownDispatches() },
        isolateUnknown = { controller.isolateUnknown(it) },
        markUnknownUnresolved = { controller.markUnknownUnresolved(it) },
        endUnknownIntention = { controller.endUnknownIntention(it) }
    )

    HerStatusCenterContent(
        state = state,
        access = access,
        overview = overview,
        persona = state.persona,
        selectedModule = selectedModule,
        selectedMemoryId = selectedMemoryId,
        memoryDetail = detail,
        searchState = scopedSearch,
        query = query,
        kind = kind,
        layer = layer,
        status = status,
        expandedFeeling = expandedFeeling,
        onToggleFeeling = { expandedFeeling = !expandedFeeling },
        actions = actions,
        modifier = Modifier.fillMaxSize()
    )

    val pending = controller.pendingSelfContent
    if (pending != null) {
        val old = state.selfVersions
            .filter { it.scopeId == access?.scopeId && access?.canReadScope(it.scopeId) == true }
            .maxByOrNull { it.createdAt }?.content.orEmpty()
        CleanAlertDialog(
            onDismissRequest = { controller.discardPendingSelf() },
            title = { Text("她眼中的自己") },
            text = {
                Column(Modifier.heightIn(max = 340.dp).verticalScroll(rememberScrollState())) {
                    Text("现在的自述", fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        old.ifBlank { "（暂无）" }, fontSize = 13.sp, lineHeight = 20.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(14.dp))
                    Text("新的自述", fontSize = 11.5.sp, color = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.height(4.dp))
                    Text(pending, fontSize = 14.sp, lineHeight = 22.sp, color = MaterialTheme.colorScheme.onSurface)
                }
            },
            confirmButton = {
                TextButton(onClick = { controller.applyPendingSelf() }) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { controller.discardPendingSelf() }) { Text("先不要") }
            },
            icon = null,
            properties = DialogProperties(),
            modifier = Modifier
        )
    }
}

/**
 * Testable, stateless rendering entry. The same composable is used by the app
 * and by Compose tests/screenshots; all data comes from [overview] and
 * [searchState], which are derived from the current authorized Scope only.
 */
@Composable
internal fun HerStatusCenterContent(
    state: HerState,
    access: HerAccessContext?,
    overview: HerStatusCenterUi,
    persona: HerPersona,
    selectedModule: HerStatusModule,
    selectedMemoryId: String?,
    memoryDetail: HerStatusMemoryDetailUi?,
    searchState: HerStatusMemorySearchState,
    query: String,
    kind: String,
    layer: String,
    status: String,
    expandedFeeling: Boolean,
    onToggleFeeling: () -> Unit,
    actions: HerStatusActions,
    modifier: Modifier = Modifier
) {
    var actionError by remember(selectedMemoryId) { mutableStateOf<String?>(null) }
    var actionNotice by remember(selectedMemoryId) { mutableStateOf<String?>(null) }
    var editingTarget by remember { mutableStateOf<HerMemory?>(null) }
    var eraseTarget by remember { mutableStateOf<HerMemory?>(null) }
    BackHandler(enabled = selectedMemoryId != null) { actions.backToList() }

    BoxWithConstraints(modifier.fillMaxSize().testTag("status-center")) {
        val fontScale = LocalDensity.current.fontScale
        val stacked = maxWidth < 340.dp || (fontScale > 1.3f && maxWidth < 480.dp)
        if (stacked) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                statusLeftPortraitItem(
                    overview = overview,
                    persona = persona,
                    compact = true,
                    actions = actions
                )
                item(key = "status-tabs") { StatusTabs(selectedModule, actions.moduleChange) }
                if (actionError != null && selectedMemoryId == null) {
                    item(key = "status-action-error") { StatusMessageCard(actionError!!, isError = true) }
                }
                if (selectedMemoryId != null) {
                    item(key = "status-memory-detail") {
                        MemoryDetailPanel(
                            state = state,
                            overview = overview,
                            detail = memoryDetail,
                            actionError = actionError,
                            actionNotice = actionNotice,
                            actions = actions,
                            onEdit = { editingTarget = it },
                            onEraseRequest = { editingTarget = null; eraseTarget = it },
                            onConfirm = { memory ->
                                actions.confirmMemory(memory) { result ->
                                    if (result is HerStateCommitResult.Committed) {
                                        actionError = null; actionNotice = "记忆已确认"
                                    } else {
                                        actionNotice = null; actionError = herStatusCommitError(result)
                                    }
                                }
                            }
                        )
                    }
                } else {
                    statusModuleItems(
                        state = state,
                        access = access,
                        overview = overview,
                        selectedModule = selectedModule,
                        searchState = searchState,
                        query = query,
                        kind = kind,
                        layer = layer,
                        status = status,
                        actions = actions,
                        showActionNotice = actionNotice
                    )
                }
                statusLeftMetaItems(
                    overview = overview,
                    expandedFeeling = expandedFeeling,
                    onToggleFeeling = onToggleFeeling,
                    actions = actions
                )
            }
        } else {
            Row(
                modifier = Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                LazyColumn(
                    modifier = Modifier.weight(0.42f).fillMaxHeight(),
                    contentPadding = PaddingValues(bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    state = rememberLazyListState()
                ) {
                    statusLeftPortraitItem(
                        overview = overview,
                        persona = persona,
                        compact = false,
                        actions = actions
                    )
                    statusLeftMetaItems(
                        overview = overview,
                        expandedFeeling = expandedFeeling,
                        onToggleFeeling = onToggleFeeling,
                        actions = actions
                    )
                }
                Column(Modifier.weight(0.58f).fillMaxHeight()) {
                    StatusTabs(selectedModule, actions.moduleChange)
                    if (actionError != null && selectedMemoryId == null) {
                        Spacer(Modifier.height(8.dp))
                        StatusMessageCard(actionError!!, isError = true)
                    }
                    if (selectedMemoryId != null) {
                        Column(
                            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                                .padding(top = 10.dp, bottom = 18.dp)
                        ) {
                            MemoryDetailPanel(
                                state = state,
                                overview = overview,
                                detail = memoryDetail,
                                actionError = actionError,
                                actionNotice = actionNotice,
                                actions = actions,
                                onEdit = { editingTarget = it },
                                onEraseRequest = { editingTarget = null; eraseTarget = it },
                                onConfirm = { memory ->
                                    actions.confirmMemory(memory) { result ->
                                        if (result is HerStateCommitResult.Committed) {
                                            actionError = null; actionNotice = "记忆已确认"
                                        } else {
                                            actionNotice = null; actionError = herStatusCommitError(result)
                                        }
                                    }
                                }
                            )
                        }
                    } else {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize().padding(top = 10.dp),
                            contentPadding = PaddingValues(bottom = 18.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            state = rememberLazyListState()
                        ) {
                            statusModuleItems(
                                state = state,
                                access = access,
                                overview = overview,
                                selectedModule = selectedModule,
                                searchState = searchState,
                                query = query,
                                kind = kind,
                                layer = layer,
                                status = status,
                                actions = actions,
                                showActionNotice = actionNotice
                            )
                        }
                    }
                }
            }
        }
    }

    editingTarget?.let { memory ->
        HerMemoryDialog(
            memory = memory,
            isNew = false,
            onDismiss = { editingTarget = null },
            onSave = { content, memoryKind, importance, confirmed ->
                actions.updateMemory(memory, content, memoryKind, importance, confirmed) { result ->
                    if (result is HerStateCommitResult.Committed) {
                        editingTarget = null
                        actionError = null
                        actionNotice = "记忆已更新"
                    } else {
                        actionNotice = null
                        actionError = herStatusCommitError(result)
                    }
                }
            },
            onDelete = {
                editingTarget = null
                eraseTarget = memory
            },
            deleteLabel = "删除记忆（精准擦除）"
        )
    }

    eraseTarget?.let { memory ->
        CleanAlertDialog(
            onDismissRequest = { eraseTarget = null },
            title = { Text("删除这条记忆？") },
            text = {
                Text(
                    "将调用 1.7.0 精准 ERASURE：删除记忆本身及对应来源贡献，重算其他有效来源支持的派生认知，" +
                        "清理仅由它支撑的情绪体验、Recall、反刍、Trace、缓存与索引，并清理相关备份。其他 Scope 不受影响，此操作不可恢复。",
                    fontSize = 13.sp, lineHeight = 20.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    actions.eraseMemory(memory) { result ->
                        eraseTarget = null
                        if (result is HerStateCommitResult.Committed) {
                            actionError = null
                            actionNotice = "记忆已彻底删除"
                            actions.backToList()
                        } else {
                            actionNotice = null
                            actionError = herStatusCommitError(result)
                        }
                    }
                }) { Text("确认删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { eraseTarget = null }) { Text("取消") }
            },
            icon = null,
            properties = DialogProperties(),
            modifier = Modifier
        )
    }
}

@Composable
private fun StatusTabs(selected: HerStatusModule, onSelect: (HerStatusModule) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val modules = HerStatusModule.entries
    val crowded = modules.size > 4
    @Composable
    fun TabButton(module: HerStatusModule, modifier: Modifier) {
        val active = module == selected
        Box(
            modifier = modifier
                .height(if (crowded) 38.dp else 40.dp)
                .testTag("status-tab-${module.name.lowercase()}")
                .clip(RoundedCornerShape(12.dp))
                .background(
                    if (active) colors.primaryContainer.copy(alpha = 0.90f)
                    else colors.surfaceContainerHigh.copy(alpha = 0.72f)
                )
                .border(
                    1.dp,
                    if (active) colors.primary.copy(alpha = 0.55f) else colors.outlineVariant.copy(alpha = 0.55f),
                    RoundedCornerShape(12.dp)
                )
                .selectable(selected = active, role = Role.Tab, onClick = { onSelect(module) }),
            contentAlignment = Alignment.Center
        ) {
            Text(
                module.label,
                fontSize = if (crowded) 12.5.sp else 13.sp,
                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                color = if (active) colors.onPrimaryContainer else colors.onSurfaceVariant,
                maxLines = 1, softWrap = false,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                modifier = Modifier.padding(horizontal = 4.dp)
                    .testTag("status-tab-label-${module.name.lowercase()}")
            )
        }
    }
    if (crowded) {
        // Five modules are grouped 3 + 2 instead of squeezing five labels into one
        // narrow row; the second row gives Memory/Inner World comfortable touch width.
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            modules.chunked(3).forEach { rowModules ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    rowModules.forEach { module ->
                        TabButton(module, Modifier.weight(1f))
                    }
                }
            }
        }
    } else {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            modules.forEach { module -> TabButton(module, Modifier.weight(1f)) }
        }
    }
}
@Composable
private fun StatusChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(
                if (selected) colors.primary.copy(alpha = 0.16f)
                else colors.surfaceContainerHigh.copy(alpha = 0.7f)
            )
            .border(
                1.dp,
                if (selected) colors.primary.copy(alpha = 0.5f) else colors.outlineVariant.copy(alpha = 0.45f),
                RoundedCornerShape(50)
            )
            .clickable(role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            label,
            fontSize = 11.5.sp,
            color = if (selected) colors.primary else colors.onSurfaceVariant,
            maxLines = 1
        )
    }
}

@Composable
private fun StatusMessageCard(
    message: String,
    modifier: Modifier = Modifier,
    isError: Boolean = false,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null
) {
    val colors = MaterialTheme.colorScheme
    HerGlassCard(modifier = modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                message,
                fontSize = 12.5.sp,
                lineHeight = 19.sp,
                color = if (isError) colors.error else colors.onSurfaceVariant,
                modifier = Modifier.weight(1f)
            )
            if (actionLabel != null && onAction != null) {
                TextButton(onClick = onAction) { Text(actionLabel) }
            }
        }
    }
}

@Composable
private fun StatusSectionHeader(title: String, subtitle: String? = null) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(horizontal = 2.dp, vertical = 2.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
        if (!subtitle.isNullOrBlank()) {
            Spacer(Modifier.height(2.dp))
            Text(subtitle, fontSize = 11.sp, lineHeight = 16.sp, color = colors.onSurfaceVariant)
        }
    }
}

@Composable
private fun StatusBadge(text: String, emphasized: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    Text(
        text,
        fontSize = 10.5.sp,
        color = if (emphasized) colors.primary else colors.onSurfaceVariant,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(
                if (emphasized) colors.primary.copy(alpha = 0.14f)
                else colors.secondaryContainer.copy(alpha = 0.62f)
            )
            .padding(horizontal = 7.dp, vertical = 2.dp),
        maxLines = 1
    )
}

@Composable
private fun StatusMetricCard(
    metric: HerStatusMetricUi,
    modifier: Modifier = Modifier,
    compact: Boolean = false
) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .background(colors.surfaceContainerLow.copy(alpha = 0.72f))
            .border(0.5.dp, colors.outlineVariant.copy(alpha = 0.45f), RoundedCornerShape(16.dp))
            .padding(if (compact) 8.dp else 10.dp)
    ) {
        Text(
            metric.value,
            fontSize = if (compact) 19.sp else 22.sp,
            lineHeight = if (compact) 23.sp else 27.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (metric.available) colors.onSurface else colors.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(Modifier.height(2.dp))
        Text(metric.label, fontSize = 11.5.sp, color = colors.onSurfaceVariant, maxLines = 2)
        if (metric.note.isNotBlank()) {
            Spacer(Modifier.height(3.dp))
            Text(
                metric.note,
                fontSize = 9.5.sp,
                lineHeight = 13.sp,
                color = colors.onSurfaceVariant.copy(alpha = 0.85f),
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun StatusProgressBar(fraction: Float?, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(6.dp)
            .clip(RoundedCornerShape(50))
            .background(colors.surfaceVariant.copy(alpha = 0.75f))
    ) {
        if (fraction != null) {
            Box(
                Modifier
                    .fillMaxWidth(fraction.coerceIn(0f, 1f))
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(50))
                    .background(colors.primary)
            )
        }
    }
}

@Composable
private fun StatusBarRow(
    metric: HerStatusMetricUi,
    showNote: Boolean = false,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    Column(modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                metric.label,
                fontSize = 12.5.sp,
                color = colors.onSurface,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.width(8.dp))
            Text(
                metric.value,
                fontSize = 12.sp,
                color = if (metric.available) colors.onSurfaceVariant else colors.onSurfaceVariant.copy(alpha = 0.8f),
                maxLines = 1
            )
        }
        if (metric.fraction != null) {
            Spacer(Modifier.height(4.dp))
            StatusProgressBar(metric.fraction)
        }
        if (showNote && metric.note.isNotBlank()) {
            Spacer(Modifier.height(3.dp))
            Text(metric.note, fontSize = 10.sp, lineHeight = 14.sp, color = colors.onSurfaceVariant)
        }
    }
}

private fun LazyListScope.statusLeftPortraitItem(
    overview: HerStatusCenterUi,
    persona: HerPersona,
    compact: Boolean,
    actions: HerStatusActions
) {
    item(key = "status-left-portrait") {
        StatusPortraitCard(
            overview = overview.left,
            persona = persona,
            compact = compact,
            actions = actions
        )
    }
}

private fun LazyListScope.statusLeftMetaItems(
    overview: HerStatusCenterUi,
    expandedFeeling: Boolean,
    onToggleFeeling: () -> Unit,
    actions: HerStatusActions
) {
    item(key = "status-left-recent") {
        RecentFeelingCard(
            feeling = overview.left.recentFeeling,
            expanded = expandedFeeling,
            onToggle = onToggleFeeling
        )
    }
    item(key = "status-left-interactions") {
        StatusInteractionsCard()
    }
    item(key = "status-left-stats") {
        StatusStatsRow(overview.left)
    }
    item(key = "status-left-links") {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(
                onClick = actions.openDiaryArchive,
                enabled = !overview.left.accessDenied,
                modifier = Modifier.weight(1f)
            ) { Text("日记归档", maxLines = 1) }
            TextButton(
                onClick = actions.openPersona,
                modifier = Modifier.weight(1f)
            ) { Text("角色设定", maxLines = 1) }
        }
    }
}

@Composable
private fun StatusPortraitCard(
    overview: HerStatusLeftUi,
    persona: HerPersona,
    compact: Boolean,
    actions: HerStatusActions
) {
    val colors = MaterialTheme.colorScheme
    var menuOpen by remember { mutableStateOf(false) }
    val portraitBytes = remember(persona.portraitBase64) {
        if (persona.portraitBase64.isBlank()) null else runCatching {
            Base64.decode(persona.portraitBase64, Base64.DEFAULT)
        }.getOrNull()
    }
    val avatarBytes = remember(persona.avatarBase64) {
        if (persona.avatarBase64.isBlank()) null else runCatching {
            Base64.decode(persona.avatarBase64, Base64.DEFAULT)
        }.getOrNull()
    }
    val shownBytes = portraitBytes ?: avatarBytes
    val name = persona.name.ifBlank { "她" }
    HerGlassCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            StatusBadge(overview.activityLabel, emphasized = !overview.accessDenied)
            Spacer(Modifier.weight(1f))
            Box {
                IconButton(
                    onClick = { menuOpen = true },
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        Icons.Outlined.MoreVert,
                        contentDescription = "立绘操作",
                        tint = colors.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text("更换立绘") },
                        onClick = { menuOpen = false; actions.pickPortrait() }
                    )
                    DropdownMenuItem(
                        text = { Text("清除自选立绘") },
                        enabled = persona.portraitBase64.isNotBlank(),
                        onClick = { menuOpen = false; actions.clearPortrait() }
                    )
                    DropdownMenuItem(
                        text = { Text("角色设定") },
                        onClick = { menuOpen = false; actions.openPersona() }
                    )
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    if (compact) Modifier.height(150.dp)
                    else Modifier.aspectRatio(0.82f)
                )
                .clip(RoundedCornerShape(18.dp))
                .background(colors.surfaceVariant.copy(alpha = 0.35f))
                .clickable(role = Role.Button, onClick = actions.pickPortrait)
                .semantics { contentDescription = "角色立绘，点击更换" },
            contentAlignment = Alignment.Center
        ) {
            if (shownBytes != null) {
                AsyncImage(
                    model = shownBytes,
                    contentDescription = "$name 的立绘",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    HerAvatar(name = name, size = 84.dp, avatarBase64 = persona.avatarBase64)
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "点击选择立绘",
                        fontSize = 11.sp,
                        color = colors.onSurfaceVariant
                    )
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        Text(
            overview.headline,
            style = MaterialTheme.typography.titleLarge,
            color = colors.onSurface
        )
        Spacer(Modifier.height(3.dp))
        Text(
            overview.description,
            fontSize = 12.5.sp,
            lineHeight = 19.sp,
            color = colors.onSurfaceVariant,
            maxLines = 5,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun RecentFeelingCard(
    feeling: HerRecentFeelingUi,
    expanded: Boolean,
    onToggle: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val hasLongText = feeling.summary.length > 60 || feeling.sourceExcerpt.length > 60
    HerGlassCard(
        modifier = if (feeling.available) Modifier.clickable(onClick = onToggle) else Modifier
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("最近一次感受", style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
            Spacer(Modifier.weight(1f))
            if (feeling.available && hasLongText) {
                Text(if (expanded) "收起" else "展开", fontSize = 11.sp, color = colors.primary)
            }
        }
        Spacer(Modifier.height(7.dp))
        if (!feeling.available) {
            Text(
                "还没有记录到有效的情绪体验。",
                fontSize = 12.5.sp,
                color = colors.onSurfaceVariant
            )
        } else {
            Text(
                feeling.summary,
                fontSize = 13.sp,
                lineHeight = 20.sp,
                color = colors.onSurface,
                maxLines = if (expanded) Int.MAX_VALUE else 4,
                overflow = TextOverflow.Ellipsis
            )
            if (feeling.sourceExcerpt.isNotBlank()) {
                Spacer(Modifier.height(5.dp))
                Text(
                    "当时记录：${feeling.sourceExcerpt}",
                    fontSize = 11.5.sp,
                    lineHeight = 17.sp,
                    color = colors.onSurfaceVariant,
                    maxLines = if (expanded) Int.MAX_VALUE else 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                "${feeling.sourceLabel} · ${feeling.timeLabel}",
                fontSize = 11.sp,
                color = colors.onSurfaceVariant,
                maxLines = 2
            )
        }
    }
}

@Composable
private fun StatusInteractionsCard() {
    val colors = MaterialTheme.colorScheme
    val labels = listOf("摸摸头", "戳戳脸", "投喂", "哄睡")
    HerGlassCard {
        Text("互动", style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
        Spacer(Modifier.height(8.dp))
        Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
            labels.chunked(2).forEach { row ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    row.forEach { label ->
                        OutlinedButton(
                            onClick = {},
                            enabled = false,
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp)
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(label, fontSize = 12.sp, maxLines = 1)
                                Text("未接入", fontSize = 9.sp, maxLines = 1)
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(5.dp))
        Text(
            "互动接口尚未接入；这里的按钮不会假装执行成功。",
            fontSize = 10.5.sp,
            lineHeight = 15.sp,
            color = colors.onSurfaceVariant
        )
    }
}

@Composable
private fun StatusStatsRow(left: HerStatusLeftUi) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        StatusStatCard(
            value = left.memoryCount.toString(),
            label = "记忆",
            note = "",
            modifier = Modifier.weight(1f)
        )
        StatusStatCard(
            value = left.graphNodeCount.toString(),
            label = "节点",
            note = "",
            modifier = Modifier.weight(1f)
        )
        StatusStatCard(
            value = left.thoughtCount?.toString() ?: "—",
            label = "念头",
            note = if (left.thoughtCount == null) "未建模" else "",
            modifier = Modifier.weight(1f)
        )
    }
    if (left.statsNote.isNotBlank()) {
        Spacer(Modifier.height(4.dp))
        Text(
            left.statsNote + " · 念头计数尚无接口",
            fontSize = 9.5.sp,
            lineHeight = 13.sp,
            color = colors.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 2.dp)
        )
    }
}

@Composable
private fun StatusStatCard(
    value: String,
    label: String,
    note: String,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(colors.surfaceContainerLow.copy(alpha = 0.72f))
            .border(0.5.dp, colors.outlineVariant.copy(alpha = 0.42f), RoundedCornerShape(14.dp))
            .padding(vertical = 9.dp, horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            value,
            fontSize = 20.sp,
            fontWeight = FontWeight.SemiBold,
            color = colors.onSurface,
            maxLines = 1
        )
        Text(label, fontSize = 10.5.sp, color = colors.onSurfaceVariant, maxLines = 1)
        if (note.isNotBlank()) {
            Text(note, fontSize = 8.5.sp, color = colors.onSurfaceVariant, maxLines = 1)
        }
    }
}

private fun LazyListScope.statusModuleItems(
    state: HerState,
    access: HerAccessContext?,
    overview: HerStatusCenterUi,
    selectedModule: HerStatusModule,
    searchState: HerStatusMemorySearchState,
    query: String,
    kind: String,
    layer: String,
    status: String,
    actions: HerStatusActions,
    showActionNotice: String?
) {
    when (selectedModule) {
        HerStatusModule.HEALTH -> item(key = "status-health") {
            HealthModule(overview.health, overview.accessDenied, actions)
        }
        HerStatusModule.BRAIN -> item(key = "status-brain") {
            BrainModule(overview.brain, overview.accessDenied)
        }
        HerStatusModule.SELF -> item(key = "status-self") {
            SelfModule(overview.self, overview.accessDenied, actions)
        }
        HerStatusModule.INNER_WORLD -> {
            val projection = PrologueHerInnerWorld.project(state, access)
            innerWorldItems(projection)
        }
        HerStatusModule.MEMORY -> {
            item(key = "status-memory-overview") {
                MemoryOverviewCard(overview, state, access, showActionNotice)
            }
            if (!overview.accessDenied && overview.memory.available) {
                item(key = "status-memory-search") {
                    OutlinedTextField(
                        value = query,
                        onValueChange = actions.queryChange,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("status-memory-search")
                            .semantics { contentDescription = "搜索当前 Scope 的全部记忆" },
                        placeholder = { Text("搜索记忆内容…", fontSize = 13.sp) },
                        leadingIcon = {
                            Icon(
                                Icons.Outlined.Search,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        },
                        trailingIcon = if (query.isNotBlank()) {
                            {
                                IconButton(onClick = { actions.queryChange("") }) {
                                    Icon(Icons.Outlined.Close, contentDescription = "清空搜索")
                                }
                            }
                        } else null,
                        singleLine = true,
                        shape = RoundedCornerShape(18.dp),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = {})
                    )
                }
                item(key = "status-memory-kind-filter") {
                    MemoryFilterRow(
                        label = "类型",
                        items = listOf(HER_MEMORY_FILTER_ALL to "全部") +
                            HerKindLabels.map { (key, label) -> key to label },
                        selected = kind,
                        onSelect = actions.kindChange
                    )
                }
                item(key = "status-memory-layer-filter") {
                    MemoryFilterRow(
                        label = "层级",
                        items = listOf(HER_STATUS_LAYER_ALL to "全部") +
                            listOf("L3", "L2", "L1", "L0").map { id ->
                                val title = herMemoryLayerById(id)?.title ?: id
                                id to "$id $title"
                            },
                        selected = layer,
                        onSelect = actions.layerChange
                    )
                }
                if (layer != HER_MEMORY_LAYER_L0) {
                    item(key = "status-memory-status-filter") {
                        MemoryFilterRow(
                            label = "状态",
                            items = listOf(
                                HER_MEMORY_FILTER_ALL to "全部有效",
                                HER_MEMORY_FILTER_CONFIRMED to "已确认",
                                HER_MEMORY_FILTER_PENDING to "待确认"
                            ),
                            selected = status,
                            onSelect = actions.statusChange
                        )
                    }
                }
                if (searchState.loading) {
                    item(key = "status-memory-loading") {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 14.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                "正在读取当前 Scope 的记忆…",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                } else if (searchState.failed) {
                    item(key = "status-memory-error") {
                        StatusMessageCard(
                            message = "加载记忆失败：" + searchState.errorMessage.ifBlank { "未知错误" },
                            isError = true,
                            actionLabel = "重试",
                            onAction = actions.retrySearch
                        )
                    }
                } else if (searchState.page.denied) {
                    item(key = "status-memory-denied") {
                        StatusMessageCard("当前 Scope 无权读取记忆", isError = true)
                    }
                } else if (layer == HER_MEMORY_LAYER_L0) {
                    val entries = searchState.page.runtimeEntries
                    if (entries.isEmpty()) {
                        item(key = "status-l0-empty") {
                            StatusMessageCard(
                                if (query.isNotBlank()) "没有找到匹配“$query”的 L0 即时记忆"
                                else "L0 即时记忆暂时为空。它只保存在进程内 TTL 缓冲和当前会话短期上下文中，不是长期记忆。"
                            )
                        }
                    } else {
                        item(key = "status-l0-header") {
                            StatusSectionHeader(
                                "L0 即时记忆",
                                "运行时接入 · 进程内 TTL / 当前会话短期上下文 · ${searchState.page.runtimeTotal} 条"
                            )
                        }
                        items(entries, key = { "status-runtime-${it.key}" }) { entry ->
                            StatusRuntimeEntryCard(entry)
                        }
                        if (searchState.page.runtimeTotal > entries.size) {
                            item(key = "status-l0-more") {
                                OutlinedButton(
                                    onClick = actions.loadMore,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text("加载更多（已显示 ${entries.size} / ${searchState.page.runtimeTotal}）")
                                }
                            }
                        }
                    }
                } else {
                    val page = searchState.page
                    val hasFilters = query.isNotBlank() ||
                        kind != HER_MEMORY_FILTER_ALL ||
                        layer != HER_STATUS_LAYER_ALL ||
                        status != HER_MEMORY_FILTER_ALL
                    if (page.total == 0) {
                        item(key = "status-memory-empty") {
                            StatusMessageCard(
                                message = when {
                                    hasFilters && query.isNotBlank() -> "没有找到匹配“$query”的记忆"
                                    hasFilters -> "当前筛选条件下没有记忆"
                                    else -> "当前 Scope 还没有有效记忆"
                                },
                                actionLabel = if (hasFilters) "清除筛选" else null,
                                onAction = if (hasFilters) {
                                    {
                                        actions.queryChange("")
                                        actions.kindChange(HER_MEMORY_FILTER_ALL)
                                        actions.layerChange(HER_STATUS_LAYER_ALL)
                                        actions.statusChange(HER_MEMORY_FILTER_ALL)
                                    }
                                } else null
                            )
                        }
                    } else {
                        item(key = "status-memory-header") {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    "记忆记录",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Spacer(Modifier.weight(1f))
                                Text(
                                    "${page.total} 条",
                                    fontSize = 11.5.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        items(page.items, key = { "status-memory-${it.id}" }) { memory ->
                            StatusMemoryCard(memory, onClick = { actions.selectMemory(memory.id) })
                        }
                        item(key = "status-memory-footer") {
                            if (page.total > page.items.size) {
                                OutlinedButton(
                                    onClick = actions.loadMore,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text("加载更多（已显示 ${page.items.size} / ${page.total}）")
                                }
                            } else {
                                Text(
                                    "已显示全部 ${page.total} 条记忆",
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MemoryFilterRow(
    label: String,
    items: List<Pair<String, String>>,
    selected: String,
    onSelect: (String) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            label,
            fontSize = 10.5.sp,
            color = colors.onSurfaceVariant,
            modifier = Modifier.width(34.dp)
        )
        Row(
            modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            items.forEach { (value, text) ->
                StatusChip(
                    label = text,
                    selected = selected == value,
                    onClick = { onSelect(value) },
                    modifier = Modifier.testTag("status-filter-$label-$value")
                )
            }
        }
    }
}

@Composable
private fun MemoryOverviewCard(
    overview: HerStatusCenterUi,
    state: HerState,
    access: HerAccessContext?,
    actionNotice: String?
) {
    val colors = MaterialTheme.colorScheme
    val memory = overview.memory
    HerGlassCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("记忆库", style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
                Text(
                    "${herMemoryScopeLabel(overview.scopeId, state)} · 当前 Scope 真实数据",
                    fontSize = 11.sp,
                    color = colors.onSurfaceVariant
                )
            }
            if (memory.available) StatusBadge("当前 Scope", emphasized = true)
        }
        if (!memory.available) {
            Spacer(Modifier.height(8.dp))
            Text(
                "当前 Scope 无权读取记忆，或页面尚未加载完成。",
                fontSize = 12.5.sp,
                color = colors.onSurfaceVariant
            )
            return@HerGlassCard
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                memory.activeCount.toString(),
                fontSize = 34.sp,
                lineHeight = 38.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.onSurface
            )
            Spacer(Modifier.width(8.dp))
            Column(Modifier.padding(bottom = 2.dp)) {
                Text("当前有效记忆", fontSize = 11.5.sp, color = colors.onSurfaceVariant)
                Text(
                    "可查看 ${memory.accessibleTotal} 条 · 总计含历史归属",
                    fontSize = 10.5.sp,
                    color = colors.onSurfaceVariant
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(memory.statusText, fontSize = 11.5.sp, color = colors.onSurfaceVariant)
        if (memory.kindCounts.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                memory.kindCounts.forEach { (label, count) ->
                    StatusBadge("$label $count")
                }
            }
        }
        if (actionNotice != null) {
            Spacer(Modifier.height(6.dp))
            Text(actionNotice, fontSize = 11.5.sp, color = colors.primary)
        }
    }
}

@Composable
private fun StatusMemoryCard(memory: HerMemory, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val title = memory.content.lineSequence().firstOrNull()?.trim().orEmpty()
        .ifBlank { "（无文本记忆）" }.take(34)
    val preview = memory.content.replace('\n', ' ').take(120)
    val date = Instant.ofEpochMilli(memory.updatedAt.coerceAtLeast(0L))
        .atZone(ZoneId.systemDefault())
        .format(DateTimeFormatter.ofPattern("M月d日", Locale.CHINA))
    HerGlassCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("status-memory-card-${memory.id}")
            .clip(RoundedCornerShape(20.dp))
            .clickable(role = Role.Button, onClick = onClick)
    ) {
        Row(verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f)) {
                Text(
                    title,
                    fontSize = 14.sp,
                    lineHeight = 19.sp,
                    fontWeight = FontWeight.Medium,
                    color = colors.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (preview != title) {
                    Spacer(Modifier.height(3.dp))
                    Text(
                        preview,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        color = colors.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Icon(
                Icons.Outlined.KeyboardArrowRight,
                contentDescription = "查看记忆详情",
                tint = colors.onSurfaceVariant,
                modifier = Modifier.padding(start = 4.dp, top = 1.dp).size(18.dp)
            )
        }
        Spacer(Modifier.height(7.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            StatusBadge(herMemoryKindLabel(memory))
            Spacer(Modifier.width(5.dp))
            StatusBadge(herMemoryStatusLabel(memory), emphasized = memory.isEffectivelyConfirmed())
            Spacer(Modifier.weight(1f))
            Text(date, fontSize = 10.5.sp, color = colors.onSurfaceVariant, maxLines = 1)
        }
    }
}

@Composable
private fun StatusRuntimeEntryCard(entry: HerMemoryLayerEntryUi) {
    val colors = MaterialTheme.colorScheme
    HerGlassCard {
        Text(
            entry.content.ifBlank { "（无文本）" },
            fontSize = 13.sp,
            lineHeight = 19.sp,
            color = colors.onSurface,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(Modifier.height(5.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            StatusBadge(entry.layerId, emphasized = true)
            Spacer(Modifier.width(5.dp))
            StatusBadge(entry.statusLabel)
        }
        Spacer(Modifier.height(4.dp))
        Text(entry.metaLabel, fontSize = 10.5.sp, lineHeight = 15.sp, color = colors.onSurfaceVariant)
    }
}

@Composable
private fun StatusMetricsGrid(metrics: List<HerStatusMetricUi>) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        metrics.chunked(2).forEach { row ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                row.forEach { metric ->
                    StatusMetricCard(metric, modifier = Modifier.weight(1f))
                }
                if (row.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun StatusDetailsExpandable(
    details: List<HerStatusDetailGroupUi>,
    expanded: Boolean,
    onToggle: () -> Unit
) {
    if (details.isEmpty()) return
    TextButton(
        onClick = onToggle,
        modifier = Modifier.fillMaxWidth().padding(top = 2.dp)
    ) {
        Text(if (expanded) "收起进一步详情" else "进一步查看")
    }
    if (expanded) {
        details.forEach { group ->
            HerGlassCard {
                Text(group.title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
                Spacer(Modifier.height(6.dp))
                if (group.lines.isEmpty()) {
                    Text(group.emptyText, fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    group.lines.forEach { line ->
                        Text(
                            line,
                            fontSize = 11.5.sp,
                            lineHeight = 17.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 2.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HealthModule(
    health: HerStatusHealthUi,
    accessDenied: Boolean,
    actions: HerStatusActions
) {
    val colors = MaterialTheme.colorScheme
    var showAllEmotions by rememberSaveable { mutableStateOf(false) }
    var showDetails by rememberSaveable { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (accessDenied) {
            StatusMessageCard("当前 Scope 无权查看身心状态。", isError = true)
            return@Column
        }
        if (!health.available) {
            HerGlassCard {
                Text("还没有身心状态记录", style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
                Spacer(Modifier.height(4.dp))
                Text(
                    "她还没有产生可投影的 1.7 情绪/内在状态。这里不会用示例数值填充；聊几句或等待下一轮状态更新后再来看。",
                    fontSize = 12.5.sp, lineHeight = 19.sp, color = colors.onSurfaceVariant
                )
            }
            return@Column
        }
        StatusSectionHeader("身心状态", "当前 Scope 的 1.7 认知投影；部分指标为推导值，卡片已标注来源")
        StatusMetricsGrid(health.metrics)
        StatusSectionHeader("情绪起伏", "当前情绪使用主进度条；下方小字区分快速变化与持续余波")
        HerGlassCard {
            if (health.emotions.isEmpty()) {
                Text("当前没有显著的情绪维度记录。", fontSize = 12.5.sp, color = colors.onSurfaceVariant)
            } else {
                val visible = if (showAllEmotions) health.emotions else health.emotions.take(6)
                visible.forEachIndexed { index, emotion ->
                    if (index > 0) Spacer(Modifier.height(7.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(emotion.label, fontSize = 12.5.sp, color = colors.onSurface, modifier = Modifier.weight(1f))
                        Text(
                            String.format(Locale.US, "%.2f", emotion.current),
                            fontSize = 12.sp,
                            color = colors.onSurfaceVariant
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    StatusProgressBar(emotion.current)
                    Spacer(Modifier.height(2.dp))
                    Text(
                        "快速 ${statusPercent(emotion.fast)} · 持续余波 ${statusPercent(emotion.tail)}",
                        fontSize = 9.5.sp,
                        color = colors.onSurfaceVariant
                    )
                }
                if (health.emotions.size > 6) {
                    TextButton(onClick = { showAllEmotions = !showAllEmotions }) {
                        Text(if (showAllEmotions) "收起情绪维度" else "查看全部 ${health.emotions.size} 项情绪")
                    }
                }
            }
        }
        HerGlassCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("心境", style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
                Spacer(Modifier.width(8.dp))
                StatusBadge(health.mood.label, emphasized = true)
            }
            Spacer(Modifier.height(5.dp))
            Text(health.mood.description, fontSize = 12.5.sp, lineHeight = 19.sp, color = colors.onSurface)
            Spacer(Modifier.height(5.dp))
            Text(
                "${health.mood.baselineLabel} · ${health.mood.shiftLabel}",
                fontSize = 10.5.sp,
                color = colors.onSurfaceVariant
            )
        }
        if (health.unknownActions.isNotEmpty()) {
            StatusSectionHeader(
                "UNKNOWN 待复核",
                "只做手动复核/隔离/结束 Intention；不会自动标记失败、退款或重试"
            )
            HerGlassCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "当前有 ${health.unknownActions.size} 个结果未确认的行动",
                        fontSize = 12.5.sp,
                        color = colors.onSurface,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = actions.checkUnknownDispatches) { Text("检查") }
                }
                health.unknownActions.forEachIndexed { index, action ->
                    if (index > 0) Spacer(Modifier.height(8.dp))
                    Text(
                        "${action.actionType} · ${action.summary.ifBlank { "（无摘要）" }}",
                        fontSize = 12.5.sp,
                        color = colors.onSurface
                    )
                    Text(
                        "开始：${action.sinceLabel.ifBlank { "未记录" }} · 容量：${action.capacityState} · 复核：${action.reviewState}",
                        fontSize = 10.sp,
                        lineHeight = 15.sp,
                        color = colors.onSurfaceVariant
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { actions.isolateUnknown(action.actionId) }) { Text("隔离") }
                        if (!action.intentionId.isNullOrBlank()) {
                            TextButton(onClick = { actions.endUnknownIntention(action.intentionId) }) { Text("结束 Intention") }
                        }
                        TextButton(onClick = { actions.markUnknownUnresolved(action.actionId) }) { Text("标记未解决") }
                    }
                }
            }
        }
        StatusSectionHeader("身体时钟", "只展示可用字段；未建模项明确标注")
        HerGlassCard {
            health.bodyClock.forEachIndexed { index, metric ->
                if (index > 0) Spacer(Modifier.height(4.dp))
                StatusBarRow(metric, showNote = true)
            }
        }
        StatusDetailsExpandable(health.details, showDetails) { showDetails = !showDetails }
    }
}

@Composable
private fun BrainModule(brain: HerStatusBrainUi, accessDenied: Boolean) {
    val colors = MaterialTheme.colorScheme
    var showDetails by rememberSaveable { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (accessDenied) {
            StatusMessageCard("当前 Scope 无权查看认知状态。", isError = true)
            return@Column
        }
        if (!brain.available) {
            HerGlassCard {
                Text("还没有认知状态记录", style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
                Spacer(Modifier.height(4.dp))
                Text(
                    "当前 Scope 还没有可投影的认知/自我模型状态。页面不会生成示例注意力、预测误差或虚构认知活动。",
                    fontSize = 12.5.sp, lineHeight = 19.sp, color = colors.onSurfaceVariant
                )
            }
            return@Column
        }
        StatusSectionHeader("认知状态", "认知投影与自我模型；推导值均在卡片中标注")
        StatusMetricsGrid(brain.metrics)
        StatusSectionHeader("认知活动", "区分真实字段、推导指标与尚未建模的字段")
        HerGlassCard {
            brain.activities.forEach { metric ->
                StatusBarRow(metric, showNote = true)
            }
        }
        HerGlassCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("最近认知活动", style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
                Spacer(Modifier.weight(1f))
                if (brain.recentAvailable) StatusBadge(brain.recentType, emphasized = true)
            }
            Spacer(Modifier.height(6.dp))
            if (!brain.recentAvailable) {
                Text(
                    brain.recentDescription,
                    fontSize = 12.5.sp, lineHeight = 19.sp, color = colors.onSurfaceVariant
                )
            } else {
                Text(
                    brain.recentDescription,
                    fontSize = 12.5.sp, lineHeight = 19.sp, color = colors.onSurface
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    "${brain.recentSource} · ${brain.recentTime}",
                    fontSize = 11.sp, color = colors.onSurfaceVariant
                )
            }
        }
        StatusDetailsExpandable(brain.details, showDetails) { showDetails = !showDetails }
    }
}

@Composable
private fun SelfModule(self: HerStatusSelfUi, accessDenied: Boolean, actions: HerStatusActions) {
    val colors = MaterialTheme.colorScheme
    var showDetails by rememberSaveable { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (accessDenied) {
            StatusMessageCard("当前 Scope 无权查看自我状态。", isError = true)
            return@Column
        }
        if (!self.available) {
            HerGlassCard {
                Text("还没有自我状态记录", style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
                Spacer(Modifier.height(4.dp))
                Text(
                    "当前 Scope 还没有 1.7 自我模型、心理倾向或需求记录。页面不会自动生成自我报告。",
                    fontSize = 12.5.sp, lineHeight = 19.sp, color = colors.onSurfaceVariant
                )
            }
        } else {
            StatusSectionHeader("自我状态", "自我模型、关系与心理倾向；区分直接字段与推导投影")
            StatusMetricsGrid(self.metrics)
            StatusSectionHeader("心理倾向")
            HerGlassCard {
                self.tendencies.forEach { metric ->
                    StatusBarRow(metric, showNote = true)
                }
            }
            HerGlassCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("最近一次自我反思", style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
                    Spacer(Modifier.weight(1f))
                    if (self.reflection.available) StatusBadge(self.reflection.provenanceLabel)
                }
                Spacer(Modifier.height(6.dp))
                if (!self.reflection.available) {
                    Text("还没有自我反思记录。", fontSize = 12.5.sp, color = colors.onSurfaceVariant)
                } else {
                    Text(
                        self.reflection.content,
                        fontSize = 13.sp, lineHeight = 20.sp, color = colors.onSurface,
                        maxLines = 6, overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        self.reflection.timeLabel,
                        fontSize = 10.5.sp, color = colors.onSurfaceVariant
                    )
                    if (self.reflection.sourceLabel.isNotBlank()) {
                        Spacer(Modifier.height(3.dp))
                        Text(
                            self.reflection.sourceLabel,
                            fontSize = 10.5.sp, lineHeight = 15.sp, color = colors.onSurfaceVariant,
                            maxLines = 3, overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
            HerGlassCard {
                Text("当前需求", style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
                Spacer(Modifier.height(2.dp))
                Text(
                    "1.7 被动稳态需求，仅作状态观察；不会转成主动联系或行动意图。",
                    fontSize = 10.5.sp, lineHeight = 15.sp, color = colors.onSurfaceVariant
                )
                Spacer(Modifier.height(6.dp))
                self.needs.forEachIndexed { index, need ->
                    if (index > 0) Spacer(Modifier.height(7.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(need.label, fontSize = 12.5.sp, color = colors.onSurface, modifier = Modifier.weight(1f))
                        StatusBadge(need.statusLabel)
                    }
                    Spacer(Modifier.height(4.dp))
                    StatusProgressBar(need.level)
                    Spacer(Modifier.height(2.dp))
                    Text(
                        need.valueLabel,
                        fontSize = 9.5.sp, color = colors.onSurfaceVariant
                    )
                }
            }
            StatusDetailsExpandable(self.details, showDetails) { showDetails = !showDetails }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            OutlinedButton(onClick = actions.writeDiary, modifier = Modifier.weight(1f)) {
                Text("写今天的日记", maxLines = 1, fontSize = 11.5.sp)
            }
            Button(onClick = actions.generateSelf, modifier = Modifier.weight(1f)) {
                Text("更新自述", maxLines = 1, fontSize = 11.5.sp)
            }
        }
        TextButton(
            onClick = actions.openDiaryArchive,
            modifier = Modifier.fillMaxWidth()
        ) { Text("查看日记归档") }
    }
}

@Composable
private fun MemoryDetailPanel(
    state: HerState,
    overview: HerStatusCenterUi,
    detail: HerStatusMemoryDetailUi?,
    actionError: String?,
    actionNotice: String?,
    actions: HerStatusActions,
    onEdit: (HerMemory) -> Unit,
    onEraseRequest: (HerMemory) -> Unit,
    onConfirm: (HerMemory) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = Modifier.fillMaxWidth().testTag("status-memory-detail")
            .semantics { contentDescription = "记忆详情" },
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = actions.backToList) {
                Icon(
                    Icons.Outlined.ArrowBack,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(Modifier.width(4.dp))
                Text("返回记忆列表")
            }
            Spacer(Modifier.weight(1f))
            Text(
                "记忆详情",
                style = MaterialTheme.typography.titleMedium,
                color = colors.onSurface
            )
        }
        if (actionError != null) {
            StatusMessageCard(actionError, isError = true)
        } else if (actionNotice != null) {
            StatusMessageCard(actionNotice)
        }
        if (detail == null) {
            HerGlassCard {
                Text("记忆不存在或无权访问", style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
                Spacer(Modifier.height(4.dp))
                Text(
                    "这条记忆可能已被删除、已不属于当前 Scope，或页面缓存已随 Scope 切换失效。不会展示上一 Scope 的旧内容。",
                    fontSize = 12.5.sp, lineHeight = 19.sp, color = colors.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                Button(onClick = actions.backToList) { Text("返回记忆列表") }
            }
            return@Column
        }
        val memory = detail.memory
        val title = memory.content.lineSequence().firstOrNull()?.trim().orEmpty()
            .ifBlank { "（无文本记忆）" }
        HerGlassCard {
            Text(
                title.take(60),
                style = MaterialTheme.typography.titleLarge,
                color = colors.onSurface
            )
            Spacer(Modifier.height(6.dp))
            Text(
                memory.content.ifBlank { "（无文本内容）" },
                fontSize = 14.sp,
                lineHeight = 22.sp,
                color = colors.onSurface
            )
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                StatusBadge("${memory.layer} · ${detail.layerTitle}", emphasized = true)
                StatusBadge(detail.typeLabel)
                StatusBadge(detail.statusLabel, emphasized = memory.isEffectivelyConfirmed())
                StatusBadge("重要度 ${memory.importance}/5")
                if (memory.isEffectivelyConfirmed()) StatusBadge("已确认", emphasized = true)
            }
            Spacer(Modifier.height(8.dp))
            Text(
                "内容模型没有独立标题字段：上方标题取自记忆内容首行，下面保留完整原文。",
                fontSize = 9.5.sp,
                lineHeight = 13.sp,
                color = colors.onSurfaceVariant
            )
        }
        HerGlassCard {
            Text("基本信息", style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
            Spacer(Modifier.height(6.dp))
            MemoryMetaRow("记忆类型", detail.typeLabel)
            MemoryMetaRow("当前状态", detail.statusLabel)
            MemoryMetaRow("记忆层级", "${memory.layer} · ${detail.layerTitle}（${detail.layerSource}）")
            MemoryMetaRow("重要程度", "${memory.importance} / 5")
            MemoryMetaRow("置信度", String.format(Locale.US, "%.2f", memory.confidence))
            MemoryMetaRow("创建时间", detail.createdLabel)
            MemoryMetaRow("更新时间", detail.updatedLabel)
            MemoryMetaRow("所属 Scope", detail.scopeLabel)
            MemoryMetaRow("来源追溯", herMemoryProvenanceLabel(memory))
            if (memory.revokedAt != null) {
                MemoryMetaRow("撤销时间", formatHerMemoryTime(memory.revokedAt) ?: "未知")
            }
            if (!memory.supersededBy.isNullOrBlank()) {
                MemoryMetaRow("已被替代", memory.supersededBy!!)
            }
        }
        HerGlassCard {
            Text("来源追踪", style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
            Spacer(Modifier.height(4.dp))
            Text(detail.sourceNote, fontSize = 10.5.sp, lineHeight = 15.sp, color = colors.onSurfaceVariant)
            Spacer(Modifier.height(7.dp))
            if (detail.sourceMessages.isEmpty() && detail.sourceEvents.isEmpty()) {
                Text(
                    "暂无已记录且当前 Scope 可访问的来源消息或事件。",
                    fontSize = 12.sp, lineHeight = 18.sp, color = colors.onSurfaceVariant
                )
            }
            detail.sourceMessages.forEach { message ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(colors.surfaceContainerLow.copy(alpha = 0.65f))
                        .padding(9.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        StatusBadge(message.roleLabel)
                        Spacer(Modifier.width(5.dp))
                        StatusBadge(message.channelLabel)
                        Spacer(Modifier.weight(1f))
                        Text(message.timeLabel, fontSize = 9.5.sp, color = colors.onSurfaceVariant, maxLines = 1)
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        message.content.ifBlank { "（空消息）" },
                        fontSize = 12.sp, lineHeight = 18.sp, color = colors.onSurface,
                        maxLines = 6, overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        "消息 ${message.id.take(14)} · ${message.provenanceLabel}",
                        fontSize = 9.5.sp, color = colors.onSurfaceVariant
                    )
                }
            }
            detail.sourceEvents.forEach { event ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 3.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(colors.surfaceContainerLow.copy(alpha = 0.55f))
                        .padding(9.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        StatusBadge("相关事件", emphasized = true)
                        Spacer(Modifier.weight(1f))
                        Text(event.statusLabel, fontSize = 9.5.sp, color = colors.onSurfaceVariant)
                    }
                    Spacer(Modifier.height(3.dp))
                    Text(
                        event.summary.ifBlank { "（无摘要事件）" },
                        fontSize = 12.sp, lineHeight = 17.sp, color = colors.onSurface,
                        maxLines = 4, overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
        HerMemoryEvidenceTraceCard(detail = detail.detail, state = state)
        HerGlassCard {
            Text("关联信息", style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
            Spacer(Modifier.height(4.dp))
            Text(
                "关联节点 ${detail.graphNodeCount} · 关联边 ${detail.graphEdgeCount}（当前 Scope 的 MemoryGraph）",
                fontSize = 10.5.sp, lineHeight = 15.sp, color = colors.onSurfaceVariant
            )
            Spacer(Modifier.height(7.dp))
            Text("相关记忆", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface)
            if (detail.relatedMemories.isEmpty()) {
                Text(
                    "没有记录到关联记忆。",
                    fontSize = 11.5.sp, color = colors.onSurfaceVariant
                )
            } else {
                detail.relatedMemories.forEach { related ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 3.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(colors.surfaceContainerLow.copy(alpha = 0.55f))
                            .clickable(role = Role.Button) { actions.selectMemory(related.memory.id) }
                            .padding(9.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                related.memory.content.lineSequence().firstOrNull()?.take(48).orEmpty()
                                    .ifBlank { "（无文本记忆）" },
                                fontSize = 12.sp, color = colors.onSurface,
                                maxLines = 2, overflow = TextOverflow.Ellipsis
                            )
                            Spacer(Modifier.height(3.dp))
                            Text(
                                "${related.relationLabel} · ${(related.weight * 100f).toInt()}% · " +
                                    "${related.memory.layer} · ${related.memory.id.take(12)}",
                                fontSize = 9.5.sp, color = colors.onSurfaceVariant,
                                maxLines = 2, overflow = TextOverflow.Ellipsis
                            )
                        }
                        Icon(
                            Icons.Outlined.KeyboardArrowRight,
                            contentDescription = "打开相关记忆",
                            tint = colors.onSurfaceVariant,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
            Spacer(Modifier.height(7.dp))
            Text("可确认的情绪体验关联", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface)
            if (detail.emotionLinks.isEmpty()) {
                Text("暂无可确认的情绪体验关联。", fontSize = 11.5.sp, color = colors.onSurfaceVariant)
            } else {
                detail.emotionLinks.forEach { link ->
                    val dims = link.dims.take(4).joinToString("、") { (label, value) ->
                        "$label ${statusPercent(value)}"
                    }
                    Column(Modifier.padding(vertical = 3.dp)) {
                        Text(
                            "情绪体验 · 强度 ${statusPercent(link.intensity)} · ${link.timeLabel}",
                            fontSize = 11.5.sp, color = colors.onSurface
                        )
                        if (dims.isNotBlank()) {
                            Text(dims, fontSize = 10.5.sp, color = colors.onSurfaceVariant)
                        }
                        if (link.sourceExcerpt.isNotBlank()) {
                            Text(
                                "来源：${link.sourceExcerpt}",
                                fontSize = 10.5.sp, lineHeight = 15.sp,
                                color = colors.onSurfaceVariant,
                                maxLines = 2, overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
        if (detail.detail.revisions.isNotEmpty() || detail.detail.relatedProposals.isNotEmpty()) {
            HerGlassCard {
                Text("修订与提案", style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
                Spacer(Modifier.height(5.dp))
                detail.detail.revisions.take(3).forEach { revision ->
                    Text(
                        "${herMemoryRevisionLabel(revision.action)} · ${formatHerMemoryTime(revision.createdAt) ?: "时间未知"} · ${revision.actor}",
                        fontSize = 11.5.sp, color = colors.onSurface
                    )
                    if (revision.reason.isNotBlank()) {
                        Text("原因：${revision.reason}", fontSize = 10.5.sp, color = colors.onSurfaceVariant)
                    }
                }
                detail.detail.relatedProposals.take(3).forEach { proposal ->
                    Text(
                        "提案 ${proposal.id.take(12)} · ${herMemoryProposalOperationLabel(proposal.operation)} · " +
                            herMemoryProposalStatusLabel(proposal.governanceStatus),
                        fontSize = 11.5.sp, color = colors.onSurface
                    )
                }
            }
        }
        HerGlassCard {
            Text("记忆管理", style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
            Spacer(Modifier.height(6.dp))
            if (detail.canModify) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { onEdit(memory) },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Outlined.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("编辑")
                    }
                    if (detail.canConfirm) {
                        Button(
                            onClick = { onConfirm(memory) },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Outlined.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("确认记忆")
                        }
                    }
                }
                if (!detail.canConfirm) {
                    Spacer(Modifier.height(5.dp))
                    Text(
                        "这条记忆已确认，不显示候选确认操作。",
                        fontSize = 10.5.sp, color = colors.onSurfaceVariant
                    )
                }
            } else {
                Text(
                    if (detail.canErase) "当前记忆处于历史/只读状态，不能编辑或确认；仍可按精准 ERASURE 删除。"
                    else "当前 Scope 没有写权限，不能编辑、确认或删除这条记忆。",
                    fontSize = 11.5.sp, lineHeight = 17.sp, color = colors.onSurfaceVariant
                )
            }
            if (detail.canErase) {
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = { onEraseRequest(memory) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(
                        Icons.Outlined.DeleteOutline,
                        contentDescription = null,
                        tint = colors.error,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text("删除记忆（精准 ERASURE）", color = colors.error)
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    "删除会调用 1.7.0 正式精准 ERASURE，清理来源贡献、派生认知与相关备份，只影响当前 Scope。",
                    fontSize = 10.sp, lineHeight = 14.sp, color = colors.onSurfaceVariant
                )
            }
        }
        OutlinedButton(
            onClick = actions.backToList,
            modifier = Modifier.fillMaxWidth()
        ) { Text("返回记忆列表") }
    }
}
