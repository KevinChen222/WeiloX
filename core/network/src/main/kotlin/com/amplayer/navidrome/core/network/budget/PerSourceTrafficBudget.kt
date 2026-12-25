package com.amplayer.navidrome.core.network.budget

import com.amplayer.navidrome.core.model.ServerId
import java.io.Closeable
import java.io.IOException

/**
 * Unified 4-tier traffic priority shared across QuickJS HTTP proxy, Media3 audio streaming,
 * Coil cover art fetches, and offline track downloads for a single [ServerId].
 */
enum class SourceTrafficPriority(val rank: Int) {
    /** Active Media3 stream open/range/manifest/DRM and foreground stream resolution. */
    PLAYBACK(0),

    /** User-facing search, detail pages, visible artwork, auth, and playlist/star mutations. */
    INTERACTIVE(1),

    /** Offline track download transfers (bounded to `<= max(1, totalSlots - 2)`). */
    DOWNLOAD(2),

    /** Full catalog sync, next-track preload, background cover prefetch, discovery, and scrobble drain. */
    BACKGROUND(3),
}

/**
 * Concurrency and lane-reservation policy for a single [ServerId].
 */
data class SourceBudgetPolicy(
    val maxConcurrent: Int = DEFAULT_MAX_CONCURRENT,
    val reservedPlaybackSlots: Int = DEFAULT_RESERVED_PLAYBACK_SLOTS,
    val maxDownloadSlots: Int = DEFAULT_MAX_DOWNLOAD_SLOTS,
) {
    val effectiveMaxConcurrent: Int
        get() = maxConcurrent.coerceIn(1, MAX_ALLOWED_CONCURRENT)

    val effectiveReservedPlayback: Int
        get() = if (effectiveMaxConcurrent >= 2) {
            reservedPlaybackSlots.coerceIn(1, effectiveMaxConcurrent - 1)
        } else {
            0
        }

    val effectiveMaxDownload: Int
        get() = if (effectiveMaxConcurrent >= 3) {
            maxDownloadSlots.coerceIn(1, effectiveMaxConcurrent - 2)
        } else {
            1
        }

    val nonPlaybackCap: Int
        get() = (effectiveMaxConcurrent - effectiveReservedPlayback).coerceAtLeast(1)

    companion object {
        const val DEFAULT_MAX_CONCURRENT: Int = 4
        const val DEFAULT_RESERVED_PLAYBACK_SLOTS: Int = 1
        const val DEFAULT_MAX_DOWNLOAD_SLOTS: Int = 2
        const val MAX_ALLOWED_CONCURRENT: Int = 8

        val DEFAULT: SourceBudgetPolicy = SourceBudgetPolicy()
    }
}

/**
 * Thrown when acquiring a [TrafficPermit] exceeds the caller-specified wait timeout.
 */
class TrafficBudgetTimeoutException(
    val serverId: ServerId,
    val priority: SourceTrafficPriority,
    val waitTimeoutMs: Long,
    message: String = "Timed out after ${waitTimeoutMs}ms awaiting $priority traffic slot for ${serverId.value}",
) : IOException(message)

/**
 * Idempotent lease for a single concurrency slot inside [PerSourceTrafficBudget].
 */
interface TrafficPermit : Closeable {
    val serverId: ServerId
    val priority: SourceTrafficPriority
    fun release()
    override fun close() = release()
}

/**
 * Point-in-time occupancy snapshot of a [ServerId]'s traffic budget.
 */
data class SourceBudgetSnapshot(
    val serverId: ServerId,
    val maxConcurrent: Int,
    val activeTotal: Int,
    val activePlayback: Int,
    val activeInteractive: Int,
    val activeDownload: Int,
    val activeBackground: Int,
    val queuedCount: Int,
)

/**
 * Cross-channel per-source concurrency coordinator enforcing strict priority ordering
 * (`PLAYBACK > INTERACTIVE > DOWNLOAD > BACKGROUND`) and playback lane reservation.
 */
interface PerSourceTrafficBudget {
    fun configure(serverId: ServerId, policy: SourceBudgetPolicy)
    fun remove(serverId: ServerId)

    /**
     * Suspends in strict priority order until a slot is available or [waitTimeoutMs] elapses
     * (throwing [TrafficBudgetTimeoutException] on timeout). Never blocks threads and is fully
     * cancellation-safe.
     */
    suspend fun acquire(
        serverId: ServerId,
        priority: SourceTrafficPriority,
        waitTimeoutMs: Long? = null,
    ): TrafficPermit

    /**
     * Blocking bridge for OkHttp interceptor threads. Honors thread interruption and
     * [waitTimeoutMs] timeout.
     */
    fun acquireBlocking(
        serverId: ServerId,
        priority: SourceTrafficPriority,
        waitTimeoutMs: Long = DEFAULT_BLOCKING_WAIT_TIMEOUT_MS,
    ): TrafficPermit = acquireBlocking(
        serverId = serverId,
        priority = priority,
        waitTimeoutMs = waitTimeoutMs,
        isCanceled = { false },
    )

    /** Blocking bridge that also polls [isCanceled] so canceled OkHttp calls wake promptly. */
    fun acquireBlocking(
        serverId: ServerId,
        priority: SourceTrafficPriority,
        waitTimeoutMs: Long = DEFAULT_BLOCKING_WAIT_TIMEOUT_MS,
        isCanceled: () -> Boolean,
    ): TrafficPermit

    fun snapshot(serverId: ServerId): SourceBudgetSnapshot

    companion object {
        const val DEFAULT_BLOCKING_WAIT_TIMEOUT_MS: Long = 30_000L
    }
}
