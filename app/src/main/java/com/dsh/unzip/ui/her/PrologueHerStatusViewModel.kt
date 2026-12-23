package com.dsh.unzip.ui.her

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class HerStatusMemorySearchState(
    val scopeId: String = "",
    val loading: Boolean = false,
    val failed: Boolean = false,
    val errorMessage: String = "",
    val page: HerStatusMemoryPageUi = HerStatusMemoryPageUi()
)

/**
 * UI state owner for the character status center. It never reads or writes the
 * authoritative HerState directly: the Compose layer passes an already loaded
 * snapshot plus the already validated Access, and the pure query adapter runs
 * off the main thread. Results are tagged with the request generation and Scope
 * so a Scope switch / cancelled input can never reveal stale rows.
 */
internal class PrologueHerStatusViewModel(
    private val pageProvider: suspend (
        HerState, HerAccessContext?, HerStatusMemoryQuery, Int, List<HerReflexEntry>, Long
    ) -> HerStatusMemoryPageUi = { state, access, query, limit, reflex, now ->
        buildHerStatusMemoryPage(state, access, query, limit, reflex, now)
    }
) : ViewModel() {
    var searchState by mutableStateOf(HerStatusMemorySearchState())
        private set

    private var generation: Long = 0L
    private var boundScopeId: String = ""

    /** Called whenever the resolved Scope changes; clears any old Scope results. */
    fun onScopeBinding(scopeId: String?) {
        val normalized = scopeId.orEmpty()
        if (normalized == boundScopeId) return
        boundScopeId = normalized
        generation++
        searchState = HerStatusMemorySearchState(
            scopeId = normalized,
            page = HerStatusMemoryPageUi(scopeId = normalized)
        )
    }

    fun clear() {
        generation++
        searchState = HerStatusMemorySearchState(scopeId = boundScopeId)
    }

    suspend fun search(
        state: HerState,
        access: HerAccessContext?,
        query: HerStatusMemoryQuery,
        limit: Int = HER_STATUS_MEMORY_PAGE_SIZE,
        reflexEntries: List<HerReflexEntry> = emptyList(),
        now: Long = System.currentTimeMillis()
    ) {
        val scopeId = access?.scopeId.orEmpty()
        if (scopeId != boundScopeId) onScopeBinding(scopeId)
        val request = ++generation
        val safeLimit = limit.coerceAtLeast(1)
        val snapshotState = state
        val snapshotQuery = query
        val snapshotReflex = reflexEntries
        searchState = HerStatusMemorySearchState(
            scopeId = scopeId,
            loading = true,
            page = HerStatusMemoryPageUi(scopeId = scopeId, layer = query.layer)
        )
        try {
            val page = withContext(Dispatchers.Default) {
                pageProvider(
                    snapshotState, access, snapshotQuery, safeLimit, snapshotReflex, now
                )
            }
            if (request != generation || boundScopeId != scopeId) return
            if (page.scopeId != scopeId || page.denied) {
                searchState = HerStatusMemorySearchState(
                    scopeId = scopeId,
                    page = HerStatusMemoryPageUi(scopeId = scopeId, denied = page.denied, layer = query.layer)
                )
            } else {
                searchState = HerStatusMemorySearchState(scopeId = scopeId, page = page)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            if (request != generation || boundScopeId != scopeId) return
            searchState = HerStatusMemorySearchState(
                scopeId = scopeId,
                failed = true,
                errorMessage = error.message ?: "读取记忆失败",
                page = HerStatusMemoryPageUi(scopeId = scopeId, layer = query.layer)
            )
        }
    }
}
