package com.amplayer.navidrome.ui.browse

import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.ui.RouteDetailFreshness
import com.amplayer.navidrome.ui.RouteDetailStateCache
import com.amplayer.navidrome.ui.plugin.PluginSearchUiState
import java.util.Locale

internal data class PluginSearchSnapshotKey(
    val serverId: ServerId,
    val authRevision: Long,
    val normalizedQuery: String,
)

internal data class PluginSearchSnapshotLookup(
    val state: PluginSearchUiState,
    val freshness: RouteDetailFreshness,
)

/**
 * Bounded per-`(serverId, authRevision, query)` in-memory SWR snapshot cache so revisiting a
 * recent plugin search query or bouncing between search tabs renders immediately without
 * re-fetching inside the fresh window and revalidates silently when stale.
 */
internal class PluginSearchSnapshotCache(
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private data class Entry(
        val state: PluginSearchUiState,
        val cachedAtElapsedMs: Long,
    )

    private val lock = Any()
    private val entries = LinkedHashMap<PluginSearchSnapshotKey, Entry>(maxEntries + 2, 0.75f, true)

    fun put(
        serverId: ServerId,
        authRevision: Long,
        query: String,
        state: PluginSearchUiState,
        nowMs: Long = clockMs(),
    ) {
        val normalized = normalizeQuery(query)
        if (normalized.isEmpty()) return
        val key = PluginSearchSnapshotKey(serverId, authRevision, normalized)
        val cleanState = state.copy(
            isLoadingInitial = false,
            isLoadingMore = false,
            isLoadingSuggestions = false,
            errorMessage = null,
            errorRemediation = null,
        )
        synchronized(lock) {
            entries[key] = Entry(state = cleanState, cachedAtElapsedMs = nowMs)
            while (entries.size > maxEntries) {
                val eldest = entries.keys.firstOrNull() ?: break
                entries.remove(eldest)
            }
        }
    }

    fun lookup(
        serverId: ServerId,
        authRevision: Long,
        query: String,
        freshTtlMs: Long = RouteDetailStateCache.FRESH_TTL_MS,
        staleRevalidateTtlMs: Long = RouteDetailStateCache.STALE_REVALIDATE_TTL_MS,
        nowMs: Long = clockMs(),
    ): PluginSearchSnapshotLookup? {
        val normalized = normalizeQuery(query)
        if (normalized.isEmpty()) return null
        val key = PluginSearchSnapshotKey(serverId, authRevision, normalized)
        synchronized(lock) {
            val entry = entries[key] ?: return null
            val ageMs = nowMs - entry.cachedAtElapsedMs
            val freshness = when {
                ageMs < 0L -> RouteDetailFreshness.STALE_REVALIDATE
                freshTtlMs > 0L && ageMs < freshTtlMs -> RouteDetailFreshness.FRESH
                maxOf(freshTtlMs, staleRevalidateTtlMs) > 0L &&
                    ageMs < maxOf(freshTtlMs, staleRevalidateTtlMs) -> RouteDetailFreshness.STALE_REVALIDATE
                else -> RouteDetailFreshness.EXPIRED
            }
            if (freshness == RouteDetailFreshness.EXPIRED) {
                entries.remove(key)
                return null
            }
            return PluginSearchSnapshotLookup(state = entry.state, freshness = freshness)
        }
    }

    fun invalidateQuery(serverId: ServerId, query: String) {
        val normalized = normalizeQuery(query)
        if (normalized.isEmpty()) return
        synchronized(lock) {
            entries.keys.removeAll { it.serverId == serverId && it.normalizedQuery == normalized }
        }
    }

    fun invalidateByServer(serverId: ServerId) {
        synchronized(lock) {
            entries.keys.removeAll { it.serverId == serverId }
        }
    }

    fun clear() {
        synchronized(lock) {
            entries.clear()
        }
    }

    fun size(): Int = synchronized(lock) { entries.size }

    private fun normalizeQuery(raw: String): String =
        raw.trim().lowercase(Locale.ROOT)

    companion object {
        const val DEFAULT_MAX_ENTRIES: Int = 24
    }
}
