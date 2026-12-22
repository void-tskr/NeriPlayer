package com.dsh.unzip.ui.her

import com.google.gson.GsonBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sqrt

internal const val HER_MEMORY_GRAPH_SCHEMA_VERSION = 1
internal const val HER_MEMORY_GRAPH_MAX_EDGES_PER_SCOPE = 4_000
internal const val HER_MEMORY_GRAPH_DEFAULT_HALF_LIFE_DAYS = 30.0
internal const val HER_MEMORY_GRAPH_MIN_WEIGHT = 0.02

internal data class HerMemoryGraphNode(
    val scopeId: String,
    val memoryId: String,
    val layer: String = HER_MEMORY_LAYER_L1,
    val contentHash: String = ""
)

internal data class HerMemoryGraphEdge(
    val scopeId: String,
    val fromMemoryId: String,
    val toMemoryId: String,
    val relationKind: String = "association",
    val weight: Float = 0.2f,
    val uses: Int = 0,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
    val lastActivatedAt: Long = 0L,
    val halfLifeDays: Double = HER_MEMORY_GRAPH_DEFAULT_HALF_LIFE_DAYS
)

internal data class HerScopeMemoryGraph(
    val scopeId: String,
    val graphVersion: Int = HER_MEMORY_GRAPH_SCHEMA_VERSION,
    /** Informational only; validity is governed by memoryDataVersion, never global stateRevision. */
    val sourceStateRevision: Long = 0L,
    val characterInstanceId: String = "",
    /** Hash over this Scope's Memory/Event/Evidence governance data only. */
    val memoryDataVersion: String = "",
    val embeddingModelHash: String = "",
    val nodes: List<HerMemoryGraphNode> = emptyList(),
    val edges: List<HerMemoryGraphEdge> = emptyList(),
    val lastDecayAt: Long = 0L,
    val checksum: String = ""
)

internal data class HerMemoryGraphBundle(
    val schemaVersion: Int = HER_MEMORY_GRAPH_SCHEMA_VERSION,
    val graphs: List<HerScopeMemoryGraph> = emptyList()
)

internal data class HerGraphSpreadResult(
    val activation: Map<String, Float>,
    val hops: Map<String, Int>
)

/**
 * Pure Scope-local graph operations. Each graph contains one Scope only; cross-Scope
 * edges are rejected by validation and by construction. It stores only IDs/hashes/edges.
 */
internal object PrologueHerMemoryGraph {
    private fun tokens(text: String): Set<String> {
        val normalized = normalizeMemoryContentForHash(text).filterNot { it.isWhitespace() }
        if (normalized.isEmpty()) return emptySet()
        val result = HashSet<String>()
        if (normalized.length == 1) result += normalized
        for (i in 0 until normalized.length - 1) result += normalized.substring(i, i + 2)
        return result
    }

    private fun similarity(a: Set<String>, b: Set<String>): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        val common = a.count { it in b }
        return common.toDouble() / (a.size + b.size - common).coerceAtLeast(1)
    }

    private fun sha256(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    fun modelHash(state: HerState): String =
        sha256(state.settings.cloud.embeddingModel.ifBlank { "BAAI/bge-m3" })

    /**
     * Dedicated per-Scope memory data version. Chat messages, dynamic state,
     * settings and other non-memory commits do not change it.
     */
    fun scopeDataVersion(state: HerState, scopeId: String): String {
        val canonical = buildString {
            append("memory-graph-scope-v1|").append(scopeId).append('|')
                .append(state.characterInstanceId)
            state.memories.filter { it.scopeId == scopeId }.sortedBy { it.id }.forEach { memory ->
                append("|m:").append(memory.id).append(',').append(memory.layer).append(',')
                    .append(memory.lifecycle).append(',').append(memory.sourceNature).append(',')
                    .append(memory.provenanceStatus).append(',').append(memory.userConfirmed).append(',')
                    .append(memory.importance).append(',').append(memory.confidence).append(',')
                    .append(memory.revokedAt).append(',').append(memory.supersededBy.orEmpty()).append(',')
                    .append(memory.validUntil).append(',').append(memory.updatedAt).append(',')
                    .append(memory.normalizedKey).append(',')
                    .append(memory.sourceMessageIds.sorted().joinToString(",")).append(',')
                    .append(memory.sourceMessageId.orEmpty()).append(',')
                    .append(memoryContentHash(memory.content, scopeId, memory.layer))
            }
            state.events.filter { it.scopeId == scopeId }.sortedBy { it.id }.forEach { event ->
                append("|e:").append(event.id).append(',').append(event.lifecycle).append(',')
                    .append(event.sourceNature).append(',').append(event.revokedAt).append(',')
                    .append(event.supersededBy.orEmpty()).append(',')
                    .append(event.sourceMessageIds.sorted().joinToString(",")).append(',')
                    .append(event.updatedAt).append(',')
                    .append(sha256(event.summary))
            }
            state.memoryEvidences.filter { it.scopeId == scopeId }.sortedBy { it.id }.forEach { evidence ->
                append("|v:").append(evidence.id).append(',').append(evidence.sourceId).append(',')
                    .append(evidence.contentHash).append(',')
                    .append(evidence.memoryIds.sorted().joinToString(",")).append(',')
                    .append(evidence.eventIds.sorted().joinToString(",")).append(',')
                    .append(evidence.createdAt)
            }
        }
        return sha256(canonical)
    }

    fun isUsable(
        graph: HerScopeMemoryGraph,
        state: HerState,
        scopeId: String,
        now: Long = System.currentTimeMillis()
    ): Boolean {
        if (scopeId.isBlank() || graph.scopeId != scopeId) return false
        if (validate(graph) != null) return false
        if (graph.characterInstanceId.isBlank() || graph.characterInstanceId != state.characterInstanceId) return false
        val scope = state.identity.scopes.firstOrNull { it.id == scopeId } ?: return false
        if (scope.characterInstanceId.isNotBlank() && scope.characterInstanceId != state.characterInstanceId) return false
        if (graph.memoryDataVersion.isBlank() || graph.memoryDataVersion != scopeDataVersion(state, scopeId)) return false
        if (graph.embeddingModelHash != modelHash(state)) return false
        val allowedIds = state.memories.filter {
            it.scopeId == scopeId && it.isRetrievableMemory(now)
        }.mapTo(HashSet()) { it.id }
        val nodeIds = graph.nodes.mapTo(HashSet()) { it.memoryId }
        if (nodeIds != allowedIds) return false
        return graph.edges.all { it.fromMemoryId in allowedIds && it.toMemoryId in allowedIds }
    }

    fun build(state: HerState, scopeId: String, now: Long = System.currentTimeMillis()): HerScopeMemoryGraph {
        check(scopeId.isNotBlank()) { "graph scopeId is required" }
        val memories = state.memories.filter {
            it.scopeId == scopeId && it.isRetrievableMemory(now)
        }.distinctBy { it.id }
        val nodes = memories.map {
            HerMemoryGraphNode(scopeId, it.id, it.layer, memoryContentHash(it.content, scopeId, it.layer))
        }
        val tokenMap = memories.associate { it.id to tokens(it.content) }
        val sourceMap = memories.associate { it.id to (it.sourceMessageIds + listOfNotNull(it.sourceMessageId)).toSet() }
        val edges = LinkedHashMap<String, HerMemoryGraphEdge>()
        for (i in memories.indices) {
            val a = memories[i]
            var count = 0
            val candidates = ArrayList<Pair<Int, Double>>()
            for (j in 0 until memories.size) {
                if (i == j) continue
                val b = memories[j]
                val sharedSource = sourceMap[a.id].orEmpty().any { it in sourceMap[b.id].orEmpty() }
                val sim = similarity(tokenMap[a.id].orEmpty(), tokenMap[b.id].orEmpty())
                if (sharedSource || sim >= 0.15) {
                    candidates += j to maxOf(if (sharedSource) 0.65 else 0.0, sim)
                }
            }
            candidates.sortByDescending { it.second }
            for ((j, score) in candidates) {
                if (count >= 5) break
                val b = memories[j]
                if (a.id >= b.id) continue
                val from = a.id
                val to = b.id
                val key = from + "|" + to
                if (key in edges) continue
                val weight = (0.25 + score * 0.75).coerceIn(0.05, 1.0).toFloat()
                edges[key] = HerMemoryGraphEdge(
                    scopeId = scopeId,
                    fromMemoryId = from,
                    toMemoryId = to,
                    relationKind = if (sourceMap[a.id].orEmpty().any { it in sourceMap[b.id].orEmpty() }) "source_overlap" else "association",
                    weight = weight,
                    createdAt = now,
                    updatedAt = now,
                    lastActivatedAt = now
                )
                count++
            }
        }
        val limitedEdges = edges.values.sortedByDescending { it.weight }.take(HER_MEMORY_GRAPH_MAX_EDGES_PER_SCOPE)
        return HerScopeMemoryGraph(
            scopeId = scopeId,
            sourceStateRevision = state.stateRevision,
            characterInstanceId = state.characterInstanceId,
            memoryDataVersion = scopeDataVersion(state, scopeId),
            embeddingModelHash = modelHash(state),
            nodes = nodes,
            edges = limitedEdges,
            lastDecayAt = now
        ).withChecksum()
    }

    /** Closed-form elapsed-time decay; tick frequency cannot change the result. */
    fun decay(graph: HerScopeMemoryGraph, at: Long): HerScopeMemoryGraph {
        if (at <= graph.lastDecayAt || graph.edges.isEmpty()) {
            return if (at > graph.lastDecayAt) graph.copy(lastDecayAt = at).withChecksum() else graph
        }
        val elapsedDays = (at - graph.lastDecayAt).toDouble() / 86_400_000.0
        val decayed = graph.edges.mapNotNull { edge ->
            val factor = 2.0.pow(-elapsedDays / edge.halfLifeDays.coerceAtLeast(0.01))
            val weight = (edge.weight.toDouble() * factor).toFloat()
            if (weight < HER_MEMORY_GRAPH_MIN_WEIGHT) null else edge.copy(weight = weight, updatedAt = at)
        }
        return graph.copy(edges = decayed, lastDecayAt = at).withChecksum()
    }

    fun spread(
        graph: HerScopeMemoryGraph,
        seedWeights: Map<String, Float>,
        maxHops: Int = 3,
        minPass: Float = 0.15f,
        excluded: Set<String> = emptySet()
    ): HerGraphSpreadResult {
        val nodeIds = graph.nodes.mapTo(HashSet()) { it.memoryId }
        val adjacency = HashMap<String, MutableList<Pair<String, Float>>>()
        for (edge in graph.edges) {
            if (!edge.scopeId.let { it == graph.scopeId }) continue
            if (edge.fromMemoryId !in nodeIds || edge.toMemoryId !in nodeIds) continue
            adjacency.getOrPut(edge.fromMemoryId) { ArrayList() }.add(edge.toMemoryId to edge.weight.coerceAtLeast(0f))
            adjacency.getOrPut(edge.toMemoryId) { ArrayList() }.add(edge.fromMemoryId to edge.weight.coerceAtLeast(0f))
        }
        val activation = LinkedHashMap<String, Float>()
        val hops = LinkedHashMap<String, Int>()
        val frontier = ArrayDeque<String>()
        for ((id, value) in seedWeights) {
            if (id !in nodeIds || id in excluded || value <= 0f) continue
            val existing = activation[id] ?: Float.NEGATIVE_INFINITY
            if (value > existing) {
                activation[id] = value.coerceIn(0f, 1f)
                hops[id] = 0
                if (id !in frontier) frontier.add(id)
            }
        }
        var currentHop = 0
        while (currentHop < maxHops && frontier.isNotEmpty()) {
            val next = ArrayList<String>()
            val frontierSnapshot = frontier.toList()
            frontier.clear()
            for (from in frontierSnapshot) {
                val fromActivation = activation[from] ?: continue
                for ((to, weight) in adjacency[from].orEmpty()) {
                    if (to in excluded || to in seedWeights) continue
                    val pass = fromActivation * weight
                    if (pass < minPass) continue
                    val existing = activation[to] ?: 0f
                    if (pass > existing + 1e-6f) {
                        activation[to] = pass.coerceAtMost(1f)
                        hops[to] = currentHop + 1
                        next += to
                    }
                }
            }
            frontier.addAll(next.distinct())
            currentHop++
        }
        return HerGraphSpreadResult(activation, hops)
    }

    fun validate(graph: HerScopeMemoryGraph): String? {
        if (graph.scopeId.isBlank()) return "graph scope missing"
        if (graph.graphVersion != HER_MEMORY_GRAPH_SCHEMA_VERSION) return "graph version mismatch"
        if (graph.characterInstanceId.isBlank()) return "graph character missing"
        if (graph.memoryDataVersion.isBlank()) return "graph memory version missing"
        if (graph.embeddingModelHash.isBlank()) return "graph model hash missing"
        val nodeIds = graph.nodes.map { it.memoryId }
        if (nodeIds.size != nodeIds.toSet().size) return "duplicate graph node"
        if (graph.nodes.any { it.scopeId != graph.scopeId }) return "cross-scope graph node"
        val nodeSet = nodeIds.toSet()
        for (edge in graph.edges) {
            if (edge.scopeId != graph.scopeId) return "cross-scope graph edge"
            if (edge.fromMemoryId !in nodeSet || edge.toMemoryId !in nodeSet) return "dangling graph edge"
            if (edge.fromMemoryId == edge.toMemoryId) return "self graph edge"
            if (!edge.weight.isFinite() || edge.weight < 0f) return "invalid graph weight"
        }
        if (graph.checksum != checksum(graph)) return "graph checksum mismatch"
        return null
    }

    fun checksum(graph: HerScopeMemoryGraph): String {
        val canonical = buildString {
            append(graph.scopeId).append('|').append(graph.graphVersion).append('|')
            append(graph.sourceStateRevision).append('|').append(graph.characterInstanceId).append('|')
            append(graph.memoryDataVersion).append('|').append(graph.embeddingModelHash).append('|')
            append(graph.lastDecayAt)
            graph.nodes.sortedBy { it.memoryId }.forEach {
                append("|n:").append(it.scopeId).append(',').append(it.memoryId).append(',')
                    .append(it.layer).append(',').append(it.contentHash)
            }
            graph.edges.sortedWith(compareBy({ it.fromMemoryId }, { it.toMemoryId }, { it.relationKind })).forEach {
                append("|e:").append(it.scopeId).append(',').append(it.fromMemoryId).append(',')
                    .append(it.toMemoryId).append(',').append(it.relationKind).append(',')
                    .append(it.weight).append(',').append(it.uses).append(',').append(it.lastActivatedAt)
            }
        }
        val digest = MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun withChecksum(graph: HerScopeMemoryGraph): HerScopeMemoryGraph =
        graph.copy(checksum = checksum(graph.copy(checksum = "")))
}

internal fun HerScopeMemoryGraph.withChecksum(): HerScopeMemoryGraph =
    PrologueHerMemoryGraph.withChecksum(this)

internal interface HerMemoryGraphStorage {
    suspend fun load(): Result<HerMemoryGraphBundle>
    suspend fun save(bundle: HerMemoryGraphBundle): Result<Unit>
}

internal class PrologueHerMemoryGraphStore(
    private val storage: HerMemoryGraphStorage
) {
    private val mutex = Mutex()

    suspend fun loadValidated(): Result<HerMemoryGraphBundle> = mutex.withLock {
        storage.load().mapCatching { bundle ->
            val valid = bundle.graphs.filter { PrologueHerMemoryGraph.validate(it) == null }
            HerMemoryGraphBundle(schemaVersion = HER_MEMORY_GRAPH_SCHEMA_VERSION, graphs = valid)
        }
    }

    suspend fun saveGraph(graph: HerScopeMemoryGraph): Result<Unit> = mutex.withLock {
        val bundle = storage.load().getOrElse { HerMemoryGraphBundle() }
        val validGraph = graph.withChecksum()
        check(PrologueHerMemoryGraph.validate(validGraph) == null) { "invalid scope graph" }
        val graphs = bundle.graphs.filterNot { it.scopeId == validGraph.scopeId } + validGraph
        storage.save(HerMemoryGraphBundle(graphs = graphs))
    }

    suspend fun removeScope(scopeId: String): Result<Unit> = mutex.withLock {
        val bundle = storage.load().getOrElse { HerMemoryGraphBundle() }
        storage.save(bundle.copy(graphs = bundle.graphs.filterNot { it.scopeId == scopeId }))
    }
}

internal class PrologueHerGraphFileStorage(
    private val file: File
) : HerMemoryGraphStorage {
    private val gson = GsonBuilder().disableHtmlEscaping().create()

    override suspend fun load(): Result<HerMemoryGraphBundle> = withContext(Dispatchers.IO) {
        runCatching {
            if (!file.isFile) return@runCatching HerMemoryGraphBundle()
            val plain = PrologueHerCrypto.decryptText(file.readBytes())
            gson.fromJson(plain, HerMemoryGraphBundle::class.java) ?: HerMemoryGraphBundle()
        }
    }

    override suspend fun save(bundle: HerMemoryGraphBundle): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            file.parentFile?.mkdirs()
            PrologueHerAtomicFile.writeBlocking(
                file,
                PrologueHerCrypto.encryptText(gson.toJson(bundle))
            )
        }
    }
}

/**
 * Restores persisted Scope graphs on process start / on demand. Corruption or version
 * mismatch discards only the affected Scope and rebuilds it from authoritative State.
 */
internal object PrologueHerMemoryGraphRuntime {
    suspend fun restore(
        state: HerState,
        store: PrologueHerMemoryGraphStore,
        now: Long = System.currentTimeMillis()
    ): Map<String, HerScopeMemoryGraph> {
        val persisted = store.loadValidated().getOrElse { HerMemoryGraphBundle() }.graphs
        val restored = LinkedHashMap<String, HerScopeMemoryGraph>()
        for (graph in persisted) {
            if (PrologueHerMemoryGraph.isUsable(graph, state, graph.scopeId, now)) {
                restored[graph.scopeId] = graph
            }
        }
        val scopeIds = (state.identity.scopes.map { it.id } + state.memories.map { it.scopeId })
            .filter { it.isNotBlank() }.distinct()
        for (scopeId in scopeIds) {
            if (scopeId in restored) continue
            val hasActiveMemories = state.memories.any {
                it.scopeId == scopeId && it.isRetrievableMemory(now)
            }
            if (hasActiveMemories) {
                val rebuilt = PrologueHerMemoryGraph.build(state, scopeId, now)
                restored[scopeId] = rebuilt
                store.saveGraph(rebuilt)
            } else if (persisted.any { it.scopeId == scopeId }) {
                store.removeScope(scopeId)
            }
        }
        // Drop persisted graphs for scopes that are no longer present.
        for (graph in persisted) {
            if (graph.scopeId !in scopeIds && graph.scopeId !in restored) {
                store.removeScope(graph.scopeId)
            }
        }
        PrologueHerStores.memoryGraphs = restored
        return restored
    }

    fun invalidateChanged(state: HerState, now: Long = System.currentTimeMillis()): Set<String> {
        val current = PrologueHerStores.memoryGraphs
        val kept = LinkedHashMap<String, HerScopeMemoryGraph>()
        val removed = LinkedHashSet<String>()
        for ((scopeId, graph) in current) {
            if (PrologueHerMemoryGraph.isUsable(graph, state, scopeId, now)) {
                kept[scopeId] = graph
            } else {
                removed += scopeId
            }
        }
        if (removed.isNotEmpty()) PrologueHerStores.memoryGraphs = kept
        return removed
    }

    fun graphForRecall(
        state: HerState,
        scopeId: String,
        now: Long = System.currentTimeMillis()
    ): HerScopeMemoryGraph {
        val cached = PrologueHerStores.memoryGraphs[scopeId]
        if (cached != null && PrologueHerMemoryGraph.isUsable(cached, state, scopeId, now)) return cached
        val rebuilt = PrologueHerMemoryGraph.build(state, scopeId, now)
        PrologueHerStores.memoryGraphs = PrologueHerStores.memoryGraphs + (scopeId to rebuilt)
        return rebuilt
    }

    suspend fun removeScope(scopeId: String) {
        PrologueHerStores.memoryGraphs = PrologueHerStores.memoryGraphs - scopeId
        PrologueHerRecallRuntime.clearScope(scopeId)
    }
}

internal data class HerRecallInhibition(
    val winnerId: String,
    val at: Long
)

internal data class HerRecallEphemeralState(
    val primed: Map<String, Long> = emptyMap(),
    val contextQuery: String = "",
    val contextAt: Long = 0L,
    val tips: Map<String, Long> = emptyMap(),
    /** Scope-local competition: loserMemoryId -> winner/time (short TTL, no disk). */
    val inhibitions: Map<String, HerRecallInhibition> = emptyMap()
)

/** Bounded, TTL-limited, process-local Recall state. It is never written per turn. */
internal object PrologueHerRecallRuntime {
    private const val MAX_ENTRIES_PER_SCOPE = 32
    private const val TTL_MS = 30 * 60_000L
    private val mutex = Mutex()
    private val stateByScope = HashMap<String, HerRecallEphemeralState>()

    suspend fun snapshot(scopeId: String, now: Long = System.currentTimeMillis()): HerRecallEphemeralState =
        mutex.withLock {
            val state = stateByScope[scopeId] ?: return@withLock HerRecallEphemeralState()
            val primed = state.primed.filterValues { now - it <= TTL_MS }.entries.toList()
                .takeLast(MAX_ENTRIES_PER_SCOPE).associate { it.key to it.value }
            val tips = state.tips.filterValues { now - it <= TTL_MS }.entries.toList()
                .takeLast(MAX_ENTRIES_PER_SCOPE).associate { it.key to it.value }
            val normalized = state.copy(
                primed = primed,
                tips = tips,
                contextQuery = if (now - state.contextAt <= TTL_MS) state.contextQuery else "",
                contextAt = if (now - state.contextAt <= TTL_MS) state.contextAt else 0L,
                inhibitions = state.inhibitions.filterValues { now - it.at <= TTL_MS }
            )
            stateByScope[scopeId] = normalized
            normalized
        }

    suspend fun noteRecalled(
        scopeId: String,
        memoryIds: List<String>,
        query: String,
        now: Long = System.currentTimeMillis()
    ) = mutex.withLock {
        check(scopeId.isNotBlank()) { "scopeId is required" }
        val old = stateByScope[scopeId] ?: HerRecallEphemeralState()
        val primed = (old.primed.filterValues { now - it <= TTL_MS } +
            memoryIds.distinct().take(MAX_ENTRIES_PER_SCOPE).associateWith { now })
            .entries.toList().takeLast(MAX_ENTRIES_PER_SCOPE).associate { it.key to it.value }
        stateByScope[scopeId] = old.copy(primed = primed, contextQuery = query.take(200), contextAt = now)
    }

    suspend fun noteCompetition(
        scopeId: String,
        winnerId: String,
        loserIds: List<String>,
        now: Long = System.currentTimeMillis()
    ) = mutex.withLock {
        if (scopeId.isBlank() || winnerId.isBlank() || loserIds.isEmpty()) return@withLock
        val old = stateByScope[scopeId] ?: HerRecallEphemeralState()
        val next = old.inhibitions.filterValues { now - it.at <= TTL_MS }.toMutableMap()
        loserIds.filter { it.isNotBlank() && it != winnerId }.take(MAX_ENTRIES_PER_SCOPE).forEach {
            next[it] = HerRecallInhibition(winnerId, now)
        }
        stateByScope[scopeId] = old.copy(inhibitions = next.entries.toList().takeLast(MAX_ENTRIES_PER_SCOPE)
            .associate { it.key to it.value })
    }

    suspend fun clear() = mutex.withLock { stateByScope.clear() }

    suspend fun clearScope(scopeId: String) = mutex.withLock { stateByScope.remove(scopeId) }
}

internal object PrologueHerMemoryRecall {
    private data class Counters {
        val values = LinkedHashMap<String, Int>()
        fun add(key: String, amount: Int = 1) {
            if (amount != 0) values[key] = (values[key] ?: 0) + amount
        }
        fun snapshot(): Map<String, Int> = values.toMap()
    }

    internal suspend fun recallWithAudit(
        state: HerState,
        access: HerAccessContext,
        query: String,
        queryVector: List<Float>?,
        graphForScope: (String) -> HerScopeMemoryGraph? = { null },
        now: Long = System.currentTimeMillis()
    ): HerRecallResult {
        if (query.isBlank()) {
            PrologueHerMemoryTrace.record(HerMemoryTraceEvent(
                event = "retrieval_completed", scopeId = access.scopeId.orEmpty(),
                reasonCode = "empty_query", resultCount = 0
            ))
            return HerRecallResult(
                recall = HerRecall(),
                audit = HerRecallAudit(
                    retrievalExecuted = false, queryBlank = true, accessValid = true
                )
            )
        }
        if (validateAccessInState(state, access) !is HerAccessValidation.Valid) {
            PrologueHerMemoryTrace.record(HerMemoryTraceEvent(
                event = "acl_rejected", scopeId = access.scopeId.orEmpty(),
                reasonCode = "access_invalid"
            ))
            return HerRecallResult(
                recall = HerRecall(),
                audit = HerRecallAudit(
                    retrievalExecuted = false, queryBlank = false, accessValid = false
                )
            )
        }
        val cache = PrologueHerStores.vectorCacheOrEmpty()
        val model = state.settings.cloud.embeddingModel.ifBlank { "BAAI/bge-m3" }
        val vectorOk = queryVector != null && queryVector.isNotEmpty() &&
            cache.embeddingModel == model &&
            (cache.dimension == 0 || cache.dimension == queryVector.size)
        // Authorized scopes are processed independently; no global seed and no cross-Scope
        // propagation/competition. Results are merged only after each Scope is complete.
        val authorizedScopes = access.grants.filter {
            HER_SCOPE_CAPABILITY_READ in it.capabilities
        }.map { it.scopeId }.distinct().filter { it.isNotBlank() }
        val counters = Counters()
        val readableMemories = state.readableMemories(access)
        val readableEvents = state.readableEvents(access)
        // Scope mismatch count only: unauthorized Scope content/IDs never enter retrieval.
        val authorizedScopeSet = authorizedScopes.toSet()
        val scopeMismatch = state.memories.count {
            !access.canReadScope(it.scopeId) || it.scopeId !in authorizedScopeSet
        } + state.events.count {
            !access.canReadScope(it.scopeId) || it.scopeId !in authorizedScopeSet
        }
        counters.add(HER_RECALL_FILTER_SCOPE_MISMATCH, scopeMismatch)
        var scannedMemories = 0
        var scannedEvents = 0
        var eligibleMemories = 0
        var eligibleEvents = 0
        var relevantMemories = 0
        var relevantEvents = 0
        val mergedMemories = ArrayList<Pair<HerMemory, Float>>()
        val mergedEvents = ArrayList<Pair<HerEvent, Float>>()
        for (scopeId in authorizedScopes) {
            val scopeMemories = readableMemories.filter { it.scopeId == scopeId }
            val memories = ArrayList<HerMemory>()
            for (memory in scopeMemories) {
                scannedMemories++
                when {
                    memory.content.isBlank() -> counters.add(HER_RECALL_FILTER_BLANK)
                    !memory.isRetrievableMemory(now) -> counters.add(HER_RECALL_FILTER_NOT_RETRIEVABLE)
                    else -> {
                        eligibleMemories++
                        memories += memory
                    }
                }
            }
            val relevant = memories.mapNotNull { memory ->
                val keyword = PrologueHerRetrieval.keywordScore(query, memory.content)
                val similarity = if (vectorOk) {
                    PrologueHerVector.vectorFor(cache, "memory", memory.id, PrologueHerVector.memoryHash(memory))
                        ?.let { PrologueHerVector.cosine(queryVector!!, it) } ?: 0f
                } else 0f
                if (keyword < HER_RECALL_MIN_KEYWORD_RELEVANCE &&
                    similarity < HER_RECALL_MIN_VECTOR_SIMILARITY
                ) {
                    counters.add(HER_RECALL_FILTER_BELOW_RELEVANCE)
                    return@mapNotNull null
                }
                relevantMemories++
                val relevance = maxOf(
                    keyword,
                    if (similarity >= HER_RECALL_MIN_VECTOR_SIMILARITY) {
                        ((similarity - HER_RECALL_MIN_VECTOR_SIMILARITY) /
                            (1f - HER_RECALL_MIN_VECTOR_SIMILARITY)).coerceIn(0f, 1f) * 0.8f
                    } else 0f
                )
                memory to relevance
            }.associate { (memory, relevance) -> memory.id to relevance }
            val seeds = relevant.mapValues { it.value.coerceIn(0f, 1f) }
            val allowedIds = memories.mapTo(HashSet()) { it.id }
            val graph = graphForScope(scopeId)?.takeIf {
                PrologueHerMemoryGraph.isUsable(it, state, scopeId, now) &&
                    it.nodes.all { node -> node.memoryId in allowedIds } &&
                    it.edges.all { edge -> edge.fromMemoryId in allowedIds && edge.toMemoryId in allowedIds }
            }
            val propagated = if (graph != null) {
                PrologueHerMemoryGraph.spread(graph, seeds, maxHops = 3, minPass = 0.15f).activation
            } else emptyMap()
            val ephemeral = PrologueHerRecallRuntime.snapshot(scopeId, now)
            val localIds = memories.mapTo(HashSet()) { it.id }
            val localScores = ArrayList<Pair<HerMemory, Float>>()
            for (memory in memories) {
                val relevance = relevant[memory.id] ?: continue
                val graphBoost = (propagated[memory.id] ?: 0f) * 0.35f
                val ageDays = ((now - (memory.occurredAt ?: memory.updatedAt)) / 86_400_000.0)
                    .coerceAtLeast(0.0)
                val recency = (1.0 / (1.0 + ageDays / 30.0)).toFloat()
                val score = relevance.toFloat() * 2.0f + graphBoost.toFloat() +
                    memory.importance * 0.12f +
                    (if (memory.userConfirmed) 0.4f else 0f) +
                    memory.confidence * 0.2f +
                    recency * 0.15f
                localScores.add(memory to score)
            }
            // Competition/inhibition is scoped to this graph; a duplicate/weaker claim
            // never suppresses a memory from another Scope.
            val sortedLocal = localScores.sortedByDescending { it.second }
            val accepted = ArrayList<Pair<HerMemory, Float>>()
            val winnerByClaim = HashMap<String, String>()
            val losersByWinner = HashMap<String, MutableList<String>>()
            for ((memory, score) in sortedLocal) {
                val inhibited = ephemeral.inhibitions[memory.id]?.takeIf {
                    now - it.at <= 30 * 60_000L && it.winnerId in localIds
                }
                if (inhibited != null) {
                    counters.add(HER_RECALL_FILTER_INHIBITED)
                    continue
                }
                val claim = memory.normalizedKey.ifBlank { normalizeMemoryContentForHash(memory.content) }
                val winner = winnerByClaim.getOrPut(claim) { memory.id }
                if (winner != memory.id) {
                    counters.add(HER_RECALL_FILTER_DUPLICATE_CLAIM)
                    losersByWinner.getOrPut(winner) { ArrayList() }.add(memory.id)
                    continue
                }
                accepted.add(memory to score)
            }
            if (losersByWinner.isNotEmpty()) {
                for ((winner, losers) in losersByWinner) {
                    PrologueHerRecallRuntime.noteCompetition(scopeId, winner, losers, now)
                }
            }
            mergedMemories.addAll(accepted)
            val scopeEvents = readableEvents.filter { it.scopeId == scopeId }
            for (event in scopeEvents) {
                scannedEvents++
                when {
                    event.summary.isBlank() -> {
                        counters.add(HER_RECALL_FILTER_BLANK)
                        continue
                    }
                    !event.isRetrievableEvent(now) -> {
                        counters.add(HER_RECALL_FILTER_NOT_RETRIEVABLE)
                        continue
                    }
                    else -> eligibleEvents++
                }
                val keyword = PrologueHerRetrieval.keywordScore(query, event.summary)
                val similarity = if (vectorOk) {
                    PrologueHerVector.vectorFor(cache, "event", event.id, PrologueHerVector.eventHash(event))
                        ?.let { PrologueHerVector.cosine(queryVector!!, it) } ?: 0f
                } else 0f
                if (keyword < HER_RECALL_MIN_KEYWORD_RELEVANCE &&
                    similarity < HER_RECALL_MIN_VECTOR_SIMILARITY
                ) {
                    counters.add(HER_RECALL_FILTER_BELOW_RELEVANCE)
                    continue
                }
                relevantEvents++
                val relevance = maxOf(
                    keyword,
                    if (similarity >= HER_RECALL_MIN_VECTOR_SIMILARITY) {
                        ((similarity - HER_RECALL_MIN_VECTOR_SIMILARITY) /
                            (1f - HER_RECALL_MIN_VECTOR_SIMILARITY)).coerceIn(0f, 1f) * 0.8f
                    } else 0f
                )
                val ageDays = ((now - (event.occurredAt ?: event.extractedAt ?: event.updatedAt)) / 86_400_000.0)
                    .coerceAtLeast(0.0)
                val recency = (1.0 / (1.0 + ageDays / 30.0)).toFloat()
                mergedEvents.add(event to (relevance.toFloat() * 1.8f + event.importance * 0.12f + recency * 0.25f))
            }
        }
        val sortedMergedMemories = mergedMemories.sortedByDescending { it.second }
        val selectedMemories = sortedMergedMemories.take(6)
        val sortedMergedEvents = mergedEvents.sortedByDescending { it.second }
        val selectedEvents = sortedMergedEvents.take(3)
        counters.add(HER_RECALL_FILTER_OVER_LIMIT, sortedMergedMemories.size - selectedMemories.size)
        counters.add(HER_RECALL_FILTER_OVER_LIMIT, sortedMergedEvents.size - selectedEvents.size)
        val memories = selectedMemories.map { it.first }
        val events = selectedEvents.map { it.first }
        // Primed state is recorded per Scope only; retrieval itself never uses another
        // Scope's primed/context/inhibition values.
        for (scopeId in authorizedScopes) {
            val ids = memories.filter { it.scopeId == scopeId }.map { it.id }
            if (ids.isNotEmpty()) PrologueHerRecallRuntime.noteRecalled(scopeId, ids, query, now)
        }
        for (memory in memories) {
            PrologueHerMemoryReflex.remember(
                scopeId = memory.scopeId,
                content = memory.content,
                now = now,
                sourceType = HER_REFLEX_SOURCE_RECALL,
                sourceId = memory.id
            )
        }
        for (event in events) {
            PrologueHerMemoryReflex.remember(
                scopeId = event.scopeId,
                content = event.summary,
                now = now,
                sourceType = HER_REFLEX_SOURCE_EVENT_RECALL,
                sourceId = event.id
            )
        }
        PrologueHerMemoryTrace.record(HerMemoryTraceEvent(
            event = "retrieval_completed",
            scopeId = access.scopeId.orEmpty(),
            reasonCode = if (memories.isEmpty() && events.isEmpty()) "no_relevant_candidates" else "ok",
            resultCount = memories.size + events.size
        ))
        val audit = HerRecallAudit(
            retrievalExecuted = true,
            queryBlank = false,
            accessValid = true,
            authorizedScopes = authorizedScopes.size,
            vectorUsed = vectorOk,
            keywordUsed = true,
            scannedMemories = scannedMemories,
            scannedEvents = scannedEvents,
            eligibleMemories = eligibleMemories,
            eligibleEvents = eligibleEvents,
            relevantMemories = relevantMemories,
            relevantEvents = relevantEvents,
            recalledMemories = memories.size,
            recalledEvents = events.size,
            filterCounts = counters.snapshot(),
            memoryHits = selectedMemories.map { (memory, score) ->
                HerRecallMemoryHit(
                    memoryId = memory.id,
                    scopeId = memory.scopeId,
                    layer = memory.layer,
                    importance = memory.importance,
                    confidence = memory.confidence,
                    score = score
                )
            },
            eventHits = selectedEvents.map { (event, score) ->
                HerRecallEventHit(
                    eventId = event.id,
                    scopeId = event.scopeId,
                    importance = event.importance,
                    score = score
                )
            }
        )
        return HerRecallResult(
            recall = HerRecall(memories = memories, events = events),
            audit = audit
        )
    }

    internal suspend fun recall(
        state: HerState,
        access: HerAccessContext,
        query: String,
        queryVector: List<Float>?,
        graphForScope: (String) -> HerScopeMemoryGraph? = { null },
        now: Long = System.currentTimeMillis()
    ): HerRecall = recallWithAudit(state, access, query, queryVector, graphForScope, now).recall
}
