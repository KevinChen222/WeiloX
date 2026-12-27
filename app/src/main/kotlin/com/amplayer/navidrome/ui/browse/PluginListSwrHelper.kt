package com.amplayer.navidrome.ui.browse

import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.ui.RouteDetailFreshness
import com.amplayer.navidrome.ui.RouteDetailStateCache

internal data class PluginListSwrKey(
    val serverId: ServerId,
    val authRevision: Long,
    val isLoggedIn: Boolean,
    val listId: String,
)

/**
 * Thread-safe bounded LRU freshness index backing SWR reuse for in-memory plugin lists and
 * section loaders without introducing Room writes or leaking entries across accounts.
 */
internal class PluginSwrTimestampIndex<K>(
    private val maxEntries: Int = BROWSE_DETAIL_CACHE_LIMIT,
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private val lock = Any()
    private val timestamps = LinkedHashMap<K, Long>(maxEntries + 2, 0.75f, true)

    fun record(key: K, nowMs: Long = clockMs()) {
        synchronized(lock) {
            timestamps[key] = nowMs
            while (timestamps.size > maxEntries) {
                val eldest = timestamps.keys.firstOrNull() ?: break
                timestamps.remove(eldest)
            }
        }
    }

    fun evaluateFreshness(
        key: K,
        freshTtlMs: Long = RouteDetailStateCache.FRESH_TTL_MS,
        staleRevalidateTtlMs: Long = RouteDetailStateCache.STALE_REVALIDATE_TTL_MS,
        nowMs: Long = clockMs(),
    ): RouteDetailFreshness = synchronized(lock) {
        val cachedAt = timestamps[key] ?: return RouteDetailFreshness.MISS
        val ageMs = nowMs - cachedAt
        if (ageMs < 0L) return RouteDetailFreshness.STALE_REVALIDATE
        if (freshTtlMs > 0L && ageMs < freshTtlMs) return RouteDetailFreshness.FRESH
        val effectiveStale = maxOf(freshTtlMs, staleRevalidateTtlMs)
        if (effectiveStale > 0L && ageMs < effectiveStale) {
            RouteDetailFreshness.STALE_REVALIDATE
        } else {
            RouteDetailFreshness.EXPIRED
        }
    }

    fun isFresh(
        key: K,
        freshTtlMs: Long = RouteDetailStateCache.FRESH_TTL_MS,
        nowMs: Long = clockMs(),
    ): Boolean = evaluateFreshness(
        key = key,
        freshTtlMs = freshTtlMs,
        staleRevalidateTtlMs = maxOf(freshTtlMs, RouteDetailStateCache.STALE_REVALIDATE_TTL_MS),
        nowMs = nowMs,
    ) == RouteDetailFreshness.FRESH

    fun invalidate(key: K) {
        synchronized(lock) {
            timestamps.remove(key)
        }
    }

    fun invalidateWhere(predicate: (K) -> Boolean) {
        synchronized(lock) {
            val iter = timestamps.keys.iterator()
            while (iter.hasNext()) {
                if (predicate(iter.next())) iter.remove()
            }
        }
    }

    fun clear() {
        synchronized(lock) {
            timestamps.clear()
        }
    }

    fun size(): Int = synchronized(lock) { timestamps.size }
}
