package com.amplayer.navidrome.core.pluginruntime.manager

import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.source.ResolvedArtworkMedia
import com.amplayer.navidrome.core.source.StreamCachePolicy

private data class CoverArtCacheKey(
    val serverId: ServerId,
    val coverArtId: String,
    val sizePx: Int?,
)

/**
 * Bounded in-memory LRU cache for resolved `getCoverArt` candidate lists so scrolling large
 * album/artist grids does not spawn repeated QuickJS evaluations.
 */
internal class PluginCoverArtCache(
    private val maxEntries: Int = MAX_ENTRIES,
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    private val lock = Any()
    private val entries = object : LinkedHashMap<CoverArtCacheKey, List<ResolvedArtworkMedia>>(64, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<CoverArtCacheKey, List<ResolvedArtworkMedia>>?,
        ): Boolean = size > maxEntries
    }

    fun get(serverId: ServerId, coverArtId: String, sizePx: Int?): List<ResolvedArtworkMedia>? {
        val key = CoverArtCacheKey(serverId, coverArtId, sizePx)
        val now = clockMs()
        return synchronized(lock) {
            val cached = entries[key] ?: return@synchronized null
            val expired = cached.any { item ->
                item.cachePolicy != StreamCachePolicy.ALLOW ||
                    (item.expiresAtMs != null && now >= item.expiresAtMs!!)
            }
            if (expired) {
                entries.remove(key)
                null
            } else {
                cached
            }
        }
    }

    fun put(serverId: ServerId, coverArtId: String, sizePx: Int?, candidates: List<ResolvedArtworkMedia>) {
        if (candidates.isEmpty()) return
        val now = clockMs()
        val cacheable = candidates.filter { item ->
            item.cachePolicy == StreamCachePolicy.ALLOW &&
                (item.expiresAtMs == null || now < item.expiresAtMs!!)
        }
        if (cacheable.isEmpty()) return
        val key = CoverArtCacheKey(serverId, coverArtId, sizePx)
        synchronized(lock) {
            entries[key] = cacheable
        }
    }

    fun invalidateForServer(serverId: ServerId) {
        synchronized(lock) {
            entries.keys.removeIf { it.serverId == serverId }
        }
    }

    fun clear() {
        synchronized(lock) { entries.clear() }
    }

    internal fun size(): Int = synchronized(lock) { entries.size }

    companion object {
        const val MAX_ENTRIES: Int = 512
    }
}
