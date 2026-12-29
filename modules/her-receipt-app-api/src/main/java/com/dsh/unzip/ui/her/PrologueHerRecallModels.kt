package com.dsh.unzip.ui.her

public data class HerRecallMemoryHit(
    val memoryId: String,
    val scopeId: String = "",
    val layer: String = HER_MEMORY_LAYER_L1,
    val importance: Int = 3,
    val confidence: Float = 0f,
    val score: Float = 0f
)


public data class HerRecallEventHit(
    val eventId: String,
    val scopeId: String = "",
    val importance: Int = 3,
    val score: Float = 0f
)


public data class HerRecallAudit(
    val retrievalExecuted: Boolean = false,
    val queryBlank: Boolean = false,
    val accessValid: Boolean = true,
    val authorizedScopes: Int = 0,
    val vectorUsed: Boolean = false,
    val keywordUsed: Boolean = false,
    val scannedMemories: Int = 0,
    val scannedEvents: Int = 0,
    val eligibleMemories: Int = 0,
    val eligibleEvents: Int = 0,
    val relevantMemories: Int = 0,
    val relevantEvents: Int = 0,
    val recalledMemories: Int = 0,
    val recalledEvents: Int = 0,
    val filterCounts: Map<String, Int> = emptyMap(),
    val memoryHits: List<HerRecallMemoryHit> = emptyList(),
    val eventHits: List<HerRecallEventHit> = emptyList()
)


