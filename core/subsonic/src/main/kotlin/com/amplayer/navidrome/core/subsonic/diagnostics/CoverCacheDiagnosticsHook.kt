package com.amplayer.navidrome.core.subsonic.diagnostics

import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsGate
import java.util.concurrent.atomic.AtomicLong

/**
 * Immutable snapshot of remote cover cache hits, misses, and timing metrics.
 */
data class CoverCacheDiagnosticSnapshot(
    val requestGen: Long = 0L,
    val tier: String = CoverCacheDiagnosticsHook.TIER_UNKNOWN,
    val cacheHit: String = CoverCacheDiagnosticsHook.CACHE_HIT_NONE,
    val decodeMs: Long = -1L,
    val firstPaintedMs: Long = -1L,
    val hitCount: Long = 0L,
    val missCount: Long = 0L,
    val lastCoverKey: String? = null,
    val updatedMonoNanos: Long = 0L,
)

/**
 * Lock-free diagnostics bridge for cover artwork caching and decode/paint latency.
 *
 * Every recording entry point checks [DiagnosticsGate.BIT_ARTWORK_COVER] on its first line so
 * inactive paths incur zero allocations, zero locks, and zero callbacks.
 */
object CoverCacheDiagnosticsHook {

    const val CACHE_HIT_NONE: String = "none"
    const val CACHE_HIT_MEMORY_EXACT: String = "memory_exact"
    const val CACHE_HIT_MEMORY_FALLBACK: String = "memory_fallback"
    const val CACHE_HIT_DISK: String = "disk"
    const val CACHE_HIT_NETWORK: String = "network"
    const val CACHE_HIT_MISS: String = "miss"

    const val TIER_UNKNOWN: String = "unknown"
    const val TIER_AMBIENT_64: String = "ambient_64"
    const val TIER_THUMBNAIL_240: String = "thumbnail_240"
    const val TIER_GRID_400: String = "grid_400"
    const val TIER_DETAIL_640: String = "detail_640"
    const val TIER_ORIGINAL: String = "original"

    private val requestGenCounter = AtomicLong(0L)
    private val hitCounter = AtomicLong(0L)
    private val missCounter = AtomicLong(0L)

    @Volatile
    private var lastTier: String = TIER_UNKNOWN

    @Volatile
    private var lastCacheHit: String = CACHE_HIT_NONE

    @Volatile
    private var lastDecodeMs: Long = -1L

    @Volatile
    private var lastFirstPaintedMs: Long = -1L

    @Volatile
    private var lastCoverKey: String? = null

    @Volatile
    private var lastUpdatedMonoNanos: Long = 0L

    /**
     * Records one cover cache resolution outcome (`memory_exact`, `memory_fallback`, `disk`,
     * `network`, or `miss`). Cache hits increment [CoverCacheDiagnosticSnapshot.hitCount];
     * `network` and `miss` outcomes increment [CoverCacheDiagnosticSnapshot.missCount].
     */
    fun recordCacheOutcome(
        tier: String,
        cacheHit: String,
        decodeMs: Long = -1L,
        coverKey: String? = null,
        nowMonoNanos: Long = System.nanoTime(),
    ) {
        if (!DiagnosticsGate.isEnabled(DiagnosticsGate.BIT_ARTWORK_COVER)) return
        requestGenCounter.incrementAndGet()
        when (cacheHit) {
            CACHE_HIT_MEMORY_EXACT,
            CACHE_HIT_MEMORY_FALLBACK,
            CACHE_HIT_DISK,
            -> hitCounter.incrementAndGet()
            CACHE_HIT_NETWORK,
            CACHE_HIT_MISS,
            -> missCounter.incrementAndGet()
        }
        lastTier = tier
        lastCacheHit = cacheHit
        if (decodeMs >= 0L) {
            lastDecodeMs = decodeMs
        }
        if (coverKey != null) {
            lastCoverKey = coverKey
        }
        lastUpdatedMonoNanos = nowMonoNanos
    }

    /**
     * Records decoded bitmap latency in milliseconds for the latest cover request.
     */
    fun recordDecodeTiming(
        tier: String,
        decodeMs: Long,
        cacheHit: String? = null,
        coverKey: String? = null,
        nowMonoNanos: Long = System.nanoTime(),
    ) {
        if (!DiagnosticsGate.isEnabled(DiagnosticsGate.BIT_ARTWORK_COVER)) return
        lastTier = tier
        lastDecodeMs = decodeMs.coerceAtLeast(0L)
        if (cacheHit != null) {
            lastCacheHit = cacheHit
        }
        if (coverKey != null) {
            lastCoverKey = coverKey
        }
        lastUpdatedMonoNanos = nowMonoNanos
    }

    /**
     * Records time-to-first-painted cover latency in milliseconds.
     */
    fun recordFirstPainted(
        firstPaintedMs: Long,
        tier: String? = null,
        coverKey: String? = null,
        nowMonoNanos: Long = System.nanoTime(),
    ) {
        if (!DiagnosticsGate.isEnabled(DiagnosticsGate.BIT_ARTWORK_COVER)) return
        lastFirstPaintedMs = firstPaintedMs.coerceAtLeast(0L)
        if (tier != null) {
            lastTier = tier
        }
        if (coverKey != null) {
            lastCoverKey = coverKey
        }
        lastUpdatedMonoNanos = nowMonoNanos
    }

    /**
     * Maps a requested cover size in pixels (`null` for original) to a canonical tier label.
     */
    fun tierForSizePx(sizePx: Int?): String = when {
        sizePx == null -> TIER_ORIGINAL
        sizePx <= 64 -> TIER_AMBIENT_64
        sizePx <= 240 -> TIER_THUMBNAIL_240
        sizePx <= 400 -> TIER_GRID_400
        sizePx <= 640 -> TIER_DETAIL_640
        else -> TIER_ORIGINAL
    }

    fun snapshot(): CoverCacheDiagnosticSnapshot = CoverCacheDiagnosticSnapshot(
        requestGen = requestGenCounter.get(),
        tier = lastTier,
        cacheHit = lastCacheHit,
        decodeMs = lastDecodeMs,
        firstPaintedMs = lastFirstPaintedMs,
        hitCount = hitCounter.get(),
        missCount = missCounter.get(),
        lastCoverKey = lastCoverKey,
        updatedMonoNanos = lastUpdatedMonoNanos,
    )

    fun reset() {
        requestGenCounter.set(0L)
        hitCounter.set(0L)
        missCounter.set(0L)
        lastTier = TIER_UNKNOWN
        lastCacheHit = CACHE_HIT_NONE
        lastDecodeMs = -1L
        lastFirstPaintedMs = -1L
        lastCoverKey = null
        lastUpdatedMonoNanos = 0L
    }
}
