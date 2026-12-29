package com.dsh.unzip.ui.her

public data class HerPromptMessage(
    val role: String,
    val content: String,
    val images: List<String> = emptyList()
)
