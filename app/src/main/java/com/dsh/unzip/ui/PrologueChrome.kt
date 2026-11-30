package com.dsh.unzip.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.vector.ImageVector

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
