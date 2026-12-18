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
    /** 笔记编辑器等沉浸页面直接隐藏底部 dock 和 mini player。 */
    var hideBottomChrome: Boolean by mutableStateOf(false)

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
