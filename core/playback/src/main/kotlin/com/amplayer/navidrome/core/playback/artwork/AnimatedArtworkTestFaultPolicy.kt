package com.amplayer.navidrome.core.playback.artwork

import androidx.annotation.VisibleForTesting
import java.util.concurrent.atomic.AtomicInteger

/**
 * Immutable snapshot of the active bounded weak-network / load-failure fault injection policy
 * for animated album artwork automation testing (M3).
 */
data class AnimatedArtworkFaultConfig(
    val metadataDelayMs: Long = 0L,
    val videoOpenDelayMs: Long = 0L,
    val failNextVideoLoads: Int = 0,
    val ttlMs: Long = AnimatedArtworkTestFaultPolicy.DEFAULT_TTL_MS,
    val configuredAtMonoMs: Long = 0L,
    val expiresAtMonoMs: Long = 0L,
    val remainingVideoLoadFailures: Int = failNextVideoLoads,
)

/**
 * Per-open decision returned by [AnimatedArtworkTestFaultPolicy.consumeVideoOpenDecision].
 */
data class VideoOpenFaultDecision(
    val delayMs: Long,
    val failOpen: Boolean,
)

/**
 * Process-wide `@Volatile` zero-overhead test fault-injection hook for animated artwork cold-load
 * and weak-network verification.
 *
 * Production steady-state invariants:
 * - [activeState] defaults to `null`, so production hot paths perform a single volatile null read
 *   with zero allocations, zero locks, and zero Media3 `DataSource` wrapping.
 * - Every configured fault automatically expires after at most [MAX_TTL_MS] (`60_000ms`), and
 *   automation tools additionally register a session revocation listener so faults clear
 *   immediately when the ADB automation session ends or is revoked.
 */
object AnimatedArtworkTestFaultPolicy {

    const val MAX_TTL_MS: Long = 60_000L
    const val DEFAULT_TTL_MS: Long = 30_000L
    const val MAX_METADATA_DELAY_MS: Long = 15_000L
    const val MAX_VIDEO_OPEN_DELAY_MS: Long = 15_000L
    const val MAX_FAIL_NEXT_VIDEO_LOADS: Int = 10

    private const val NANOS_PER_MS: Long = 1_000_000L

    private class ActiveState(
        val metadataDelayMs: Long,
        val videoOpenDelayMs: Long,
        val initialFailNextVideoLoads: Int,
        val remainingVideoFailures: AtomicInteger,
        val ttlMs: Long,
        val configuredAtMonoMs: Long,
        val expiresAtMonoMs: Long,
    ) {
        fun isExpired(nowMonoMs: Long): Boolean = nowMonoMs >= expiresAtMonoMs

        fun toConfig(): AnimatedArtworkFaultConfig = AnimatedArtworkFaultConfig(
            metadataDelayMs = metadataDelayMs,
            videoOpenDelayMs = videoOpenDelayMs,
            failNextVideoLoads = initialFailNextVideoLoads,
            ttlMs = ttlMs,
            configuredAtMonoMs = configuredAtMonoMs,
            expiresAtMonoMs = expiresAtMonoMs,
            remainingVideoLoadFailures = remainingVideoFailures.get().coerceAtLeast(0),
        )
    }

    @Volatile
    private var activeState: ActiveState? = null

    @Volatile
    private var monoClockMs: () -> Long = { System.nanoTime() / NANOS_PER_MS }

    /**
     * Installs bounded fault parameters. Values are strictly clamped to safe upper bounds
     * (including hard [MAX_TTL_MS] = `60_000ms`). If all fault inputs are zero, clears the policy
     * and returns `null`.
     */
    fun configure(
        metadataDelayMs: Long = 0L,
        videoOpenDelayMs: Long = 0L,
        failNextVideoLoads: Int = 0,
        ttlMs: Long = DEFAULT_TTL_MS,
    ): AnimatedArtworkFaultConfig? {
        val clampedMeta = metadataDelayMs.coerceIn(0L, MAX_METADATA_DELAY_MS)
        val clampedOpen = videoOpenDelayMs.coerceIn(0L, MAX_VIDEO_OPEN_DELAY_MS)
        val clampedFails = failNextVideoLoads.coerceIn(0, MAX_FAIL_NEXT_VIDEO_LOADS)
        val clampedTtl = ttlMs.coerceIn(1L, MAX_TTL_MS)
        if (clampedMeta == 0L && clampedOpen == 0L && clampedFails == 0) {
            clear()
            return null
        }
        val now = monoClockMs()
        val state = ActiveState(
            metadataDelayMs = clampedMeta,
            videoOpenDelayMs = clampedOpen,
            initialFailNextVideoLoads = clampedFails,
            remainingVideoFailures = AtomicInteger(clampedFails),
            ttlMs = clampedTtl,
            configuredAtMonoMs = now,
            expiresAtMonoMs = now + clampedTtl,
        )
        activeState = state
        return state.toConfig()
    }

    /** Clears any active fault policy immediately. */
    fun clear() {
        activeState = null
    }

    /** Returns the active non-expired policy snapshot, or `null` (auto-clearing if expired). */
    fun currentConfigOrNull(): AnimatedArtworkFaultConfig? =
        currentLiveStateOrNull()?.toConfig()

    /** Fast-path zero-allocation check for whether any video open delay or failure is active. */
    fun hasActiveVideoFault(): Boolean {
        val state = currentLiveStateOrNull() ?: return false
        return state.videoOpenDelayMs > 0L || state.remainingVideoFailures.get() > 0
    }

    /** Fast-path zero-allocation lookup for metadata delay in ms (`0L` when inactive or expired). */
    fun currentMetadataDelayMs(): Long {
        val state = currentLiveStateOrNull() ?: return 0L
        return state.metadataDelayMs
    }

    /**
     * Atomically evaluates video-open fault injection for a single Media3 `DataSource.open` call.
     * Returns `null` on the zero-overhead fast path when inactive, expired, or exhausted.
     */
    fun consumeVideoOpenDecision(): VideoOpenFaultDecision? {
        val state = currentLiveStateOrNull() ?: return null
        val shouldFail = decrementFailureBudgetIfPositive(state.remainingVideoFailures)
        val delayMs = state.videoOpenDelayMs
        if (!shouldFail && delayMs <= 0L) return null
        return VideoOpenFaultDecision(delayMs = delayMs, failOpen = shouldFail)
    }

    @VisibleForTesting
    fun setClockForTesting(clockProvider: () -> Long) {
        monoClockMs = clockProvider
    }

    @VisibleForTesting
    fun resetClockForTesting() {
        monoClockMs = { System.nanoTime() / NANOS_PER_MS }
    }

    private fun currentLiveStateOrNull(): ActiveState? {
        val state = activeState ?: return null
        val now = monoClockMs()
        if (state.isExpired(now)) {
            if (activeState === state) {
                activeState = null
            }
            return null
        }
        return state
    }

    private fun decrementFailureBudgetIfPositive(counter: AtomicInteger): Boolean {
        while (true) {
            val current = counter.get()
            if (current <= 0) return false
            if (counter.compareAndSet(current, current - 1)) return true
        }
    }
}
