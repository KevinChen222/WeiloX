package com.amplayer.navidrome.core.playback.download

import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheEvictor
import androidx.media3.datasource.cache.CacheSpan
import java.util.TreeSet

/**
 * Dynamic-quota LRU [CacheEvictor] for Media3 `SimpleCache` (M6.3).
 *
 * Supports live quota updates (`0 / 512 / 2048 / 5120 / 10240 MB`) at runtime without
 * recreating the underlying `SimpleCache` instance.
 */
@UnstableApi
class DynamicLruCacheEvictor(
    initialMaxBytes: Long,
) : CacheEvictor {

    @Volatile
    private var maxBytes: Long = initialMaxBytes.coerceAtLeast(0L)

    private val leastRecentlyUsed = TreeSet<CacheSpan>(::compareSpans)
    private var currentSizeBytes: Long = 0L

    val currentLimitBytes: Long
        get() = maxBytes

    fun updateMaxBytes(newMaxBytes: Long, cache: Cache?) {
        val clamped = newMaxBytes.coerceAtLeast(0L)
        maxBytes = clamped
        if (cache != null) {
            synchronized(leastRecentlyUsed) {
                evictCache(cache, requiredSpace = 0L)
            }
        }
    }

    override fun requiresCacheSpanTouches(): Boolean = true

    override fun onCacheInitialized() {
        // No-op: spans are populated via onSpanAdded during SimpleCache startup.
    }

    override fun onStartFile(cache: Cache, key: String, position: Long, length: Long) {
        if (length != -1L) {
            synchronized(leastRecentlyUsed) {
                evictCache(cache, requiredSpace = length)
            }
        }
    }

    override fun onSpanAdded(cache: Cache, span: CacheSpan) {
        synchronized(leastRecentlyUsed) {
            leastRecentlyUsed.add(span)
            currentSizeBytes += span.length
            evictCache(cache, requiredSpace = 0L)
        }
    }

    override fun onSpanRemoved(cache: Cache, span: CacheSpan) {
        synchronized(leastRecentlyUsed) {
            if (leastRecentlyUsed.remove(span)) {
                currentSizeBytes = (currentSizeBytes - span.length).coerceAtLeast(0L)
            }
        }
    }

    override fun onSpanTouched(cache: Cache, oldSpan: CacheSpan, newSpan: CacheSpan) {
        synchronized(leastRecentlyUsed) {
            if (leastRecentlyUsed.remove(oldSpan)) {
                currentSizeBytes = (currentSizeBytes - oldSpan.length).coerceAtLeast(0L)
            }
            leastRecentlyUsed.add(newSpan)
            currentSizeBytes += newSpan.length
            evictCache(cache, requiredSpace = 0L)
        }
    }

    private fun evictCache(cache: Cache, requiredSpace: Long) {
        val limit = maxBytes
        while (currentSizeBytes + requiredSpace > limit && leastRecentlyUsed.isNotEmpty()) {
            val oldest = leastRecentlyUsed.first()
            runCatching { cache.removeSpan(oldest) }
            // Guard against infinite loop if removeSpan could not immediately remove the span.
            if (leastRecentlyUsed.contains(oldest)) {
                leastRecentlyUsed.remove(oldest)
                currentSizeBytes = (currentSizeBytes - oldest.length).coerceAtLeast(0L)
            }
        }
    }

    private fun compareSpans(lhs: CacheSpan, rhs: CacheSpan): Int {
        val delta = lhs.lastTouchTimestamp - rhs.lastTouchTimestamp
        if (delta == 0L) {
            return lhs.compareTo(rhs)
        }
        return if (lhs.lastTouchTimestamp < rhs.lastTouchTimestamp) -1 else 1
    }
}
