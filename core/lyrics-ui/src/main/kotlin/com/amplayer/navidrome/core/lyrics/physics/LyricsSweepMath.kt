package com.amplayer.navidrome.core.lyrics.physics

import androidx.compose.runtime.Immutable
import com.amplayer.navidrome.core.model.LyricLine
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * Monotonic position guard preventing tiny audio-clock backward jitter (`< 120ms`) from causing
 * syllable glow/sweep double-flashes during continuous playback, while allowing immediate snaps
 * on intentional seeks (`>= 120ms`), pause, or line/track changes.
 */
class LyricsMonotonicPositionGuard {
    private var lastPositionMs: Long = Long.MIN_VALUE

    fun reset() {
        lastPositionMs = Long.MIN_VALUE
    }

    fun filter(rawPositionMs: Long, isPlaying: Boolean): Long {
        if (!isPlaying || lastPositionMs == Long.MIN_VALUE) {
            lastPositionMs = rawPositionMs
            return rawPositionMs
        }
        val delta = rawPositionMs - lastPositionMs
        return if (delta in -BACKWARD_JITTER_SUPPRESS_MS until 0L) {
            lastPositionMs
        } else {
            lastPositionMs = rawPositionMs
            rawPositionMs
        }
    }

    companion object {
        const val BACKWARD_JITTER_SUPPRESS_MS: Long = 120L
    }
}

/**
 * Continuous proportional slew-rate playback clock (PLL) for 120Hz karaoke word sweeping.
 *
 * Smooths player sampling jitter (`100–500ms`) by gently adjusting clock speed within `[0.88x, 1.12x]`
 * outside a `±12ms` deadband, suppresses single backward outlier samples using a `150ms` confirmation
 * window, preserves forward monotonicity on pause transitions, and rebases immediately on explicit
 * seeks or large forward discontinuities (`>= 260ms`).
 */
class LyricsSmoothPlaybackClock {
    private var initialized: Boolean = false
    private var lastPlaying: Boolean = false
    private var anchorWallMs: Long = 0L
    private var anchorPosMs: Double = 0.0
    private var rate: Double = 1.0
    private var lastSampleMs: Long = Long.MIN_VALUE
    private var lastRawAdvanceWallMs: Long = Long.MIN_VALUE
    private var lastEmittedMs: Long = Long.MIN_VALUE
    private var backwardPendingSinceMs: Long = Long.MIN_VALUE

    fun reset() {
        initialized = false
        lastPlaying = false
        anchorWallMs = 0L
        anchorPosMs = 0.0
        rate = 1.0
        lastSampleMs = Long.MIN_VALUE
        lastRawAdvanceWallMs = Long.MIN_VALUE
        lastEmittedMs = Long.MIN_VALUE
        backwardPendingSinceMs = Long.MIN_VALUE
    }

    fun rebase(positionMs: Long, nowMs: Long) {
        val safePos = positionMs.coerceAtLeast(0L)
        initialized = true
        anchorWallMs = nowMs
        anchorPosMs = safePos.toDouble()
        rate = 1.0
        lastSampleMs = safePos
        lastRawAdvanceWallMs = nowMs
        lastEmittedMs = safePos
        backwardPendingSinceMs = Long.MIN_VALUE
    }

    fun sample(
        rawPositionMs: Long,
        isPlaying: Boolean,
        nowMs: Long,
        isSeek: Boolean = false,
    ): Long {
        val safeRaw = rawPositionMs.coerceAtLeast(0L)
        if (!initialized || isSeek) {
            rebase(safeRaw, nowMs)
            lastPlaying = isPlaying
            return safeRaw
        }

        val elapsedWallMs = (nowMs - anchorWallMs).coerceAtLeast(0L)
        val projected = if (lastPlaying) {
            (anchorPosMs + elapsedWallMs * rate).coerceAtLeast(0.0)
        } else {
            anchorPosMs
        }

        if (!isPlaying) {
            val resolved = if (lastPlaying && lastEmittedMs != Long.MIN_VALUE) {
                // Avoid snapping a swept word backward when transitioning from playing to paused.
                maxOf(safeRaw, lastEmittedMs)
            } else {
                safeRaw
            }
            anchorPosMs = resolved.toDouble()
            anchorWallMs = nowMs
            rate = 1.0
            lastSampleMs = safeRaw
            lastRawAdvanceWallMs = nowMs
            lastEmittedMs = resolved
            backwardPendingSinceMs = Long.MIN_VALUE
            lastPlaying = false
            return resolved
        }

        if (!lastPlaying) {
            // Resuming playback: rebase cleanly on authoritative player position.
            anchorPosMs = safeRaw.toDouble()
            anchorWallMs = nowMs
            rate = 1.0
            lastSampleMs = safeRaw
            lastRawAdvanceWallMs = nowMs
            lastEmittedMs = safeRaw
            backwardPendingSinceMs = Long.MIN_VALUE
            lastPlaying = true
            return safeRaw
        }

        val isBackwardJump = lastSampleMs != Long.MIN_VALUE &&
            safeRaw < lastSampleMs - BACKWARD_JITTER_MS
        if (isBackwardJump) {
            if (backwardPendingSinceMs == Long.MIN_VALUE) {
                backwardPendingSinceMs = nowMs
            }
            if (nowMs - backwardPendingSinceMs < BACKWARD_CONFIRM_WINDOW_MS) {
                // Hold continuous projection during confirmation window so a single stale sample
                // never flashes the sweep backward.
                anchorPosMs = projected
                anchorWallMs = nowMs
                rate = 1.0
                val held = maxOf(projected.roundToLong(), lastEmittedMs)
                lastEmittedMs = held
                return held
            }
            // Confirmed backward jump (e.g. loop or external rewind): rebase immediately.
            rebase(safeRaw, nowMs)
            lastPlaying = true
            return safeRaw
        }

        backwardPendingSinceMs = Long.MIN_VALUE
        val sampleChanged = safeRaw != lastSampleMs
        if (sampleChanged) {
            lastRawAdvanceWallMs = nowMs
        } else if (
            lastRawAdvanceWallMs != Long.MIN_VALUE &&
            (nowMs - lastRawAdvanceWallMs) >= STALL_HOLD_MS
        ) {
            // Player position has stopped advancing (e.g. network buffering): freeze projection
            // without snapping backward until authoritative samples resume.
            val held = if (lastEmittedMs != Long.MIN_VALUE) lastEmittedMs else safeRaw
            anchorPosMs = held.toDouble()
            anchorWallMs = nowMs
            rate = 1.0
            return held
        }

        val error = safeRaw.toDouble() - projected
        if (sampleChanged && error >= HARD_FORWARD_JUMP_MS) {
            rebase(safeRaw, nowMs)
            lastPlaying = true
            return safeRaw
        }

        val nextRate = if (abs(error) <= DEADBAND_MS) {
            1.0
        } else {
            (1.0 + error / SLEW_HORIZON_MS).coerceIn(1.0 - MAX_SLEW_RATE_DELTA, 1.0 + MAX_SLEW_RATE_DELTA)
        }
        anchorPosMs = projected
        anchorWallMs = nowMs
        rate = nextRate
        lastSampleMs = safeRaw
        val emitted = if (lastEmittedMs != Long.MIN_VALUE) {
            maxOf(projected.roundToLong(), lastEmittedMs)
        } else {
            projected.roundToLong()
        }
        lastEmittedMs = emitted
        return emitted
    }

    companion object {
        const val DEADBAND_MS: Long = 12L
        const val SLEW_HORIZON_MS: Double = 500.0
        const val MAX_SLEW_RATE_DELTA: Double = 0.12
        const val HARD_FORWARD_JUMP_MS: Long = 260L
        const val BACKWARD_JITTER_MS: Long = 120L
        const val BACKWARD_CONFIRM_WINDOW_MS: Long = 150L
        const val STALL_HOLD_MS: Long = 450L
    }
}

/**
 * Optimistic seek preview guard with confirmation and timeout rollback.
 *
 * Holds the clicked lyric line's target timestamp while the player finishes seeking so stale
 * pre-seek position polls never bounce focus back to the old line. Confirms automatically once the
 * player reports a position near the target (tolerating decoder frame-start alignment up to 120ms
 * early) or rolls back cleanly to the authoritative player position after [confirmTimeoutMs].
 */
class LyricsOptimisticSeekGuard(
    private val confirmTimeoutMs: Long = DEFAULT_CONFIRM_TIMEOUT_MS,
) {
    private var pendingTargetMs: Long? = null
    private var startedAtWallMs: Long = 0L

    val isPreviewActive: Boolean
        get() = pendingTargetMs != null

    fun beginPreview(targetPositionMs: Long, nowWallMs: Long) {
        pendingTargetMs = targetPositionMs.coerceAtLeast(0L)
        startedAtWallMs = nowWallMs
    }

    fun cancel() {
        pendingTargetMs = null
        startedAtWallMs = 0L
    }

    fun resolvePosition(rawPlayerPositionMs: Long, nowWallMs: Long): Long {
        val target = pendingTargetMs ?: return rawPlayerPositionMs
        val confirmedWindowStart = (target - CONFIRM_EARLY_TOLERANCE_MS).coerceAtLeast(0L)
        val confirmedWindowEnd = target + CONFIRM_LATE_TOLERANCE_MS
        if (rawPlayerPositionMs in confirmedWindowStart..confirmedWindowEnd) {
            pendingTargetMs = null
            startedAtWallMs = 0L
            return maxOf(rawPlayerPositionMs, target)
        }
        if ((nowWallMs - startedAtWallMs) >= confirmTimeoutMs) {
            pendingTargetMs = null
            startedAtWallMs = 0L
            return rawPlayerPositionMs
        }
        return target
    }

    companion object {
        const val DEFAULT_CONFIRM_TIMEOUT_MS: Long = 700L
        const val CONFIRM_EARLY_TOLERANCE_MS: Long = 120L
        const val CONFIRM_LATE_TOLERANCE_MS: Long = 1_500L
    }
}

/**
 * Non-overlapping, chronologically monotonic sweep timing window for a single karaoke token.
 */
data class KaraokeSweepSpan(
    val startMs: Long,
    val endMs: Long,
)

/**
 * Classification of a karaoke word relative to the feathered sweep band `[fadeStartX, fadeEndX]`.
 */
enum class KaraokeWordSweepRegion {
    FULLY_SUNG,
    SWEEPING,
    FULLY_UNSUNG,
}

/**
 * Resolved row-level horizontal sweep edge geometry (in DrawScope pixels).
 */
@Immutable
data class KaraokeRowSweepState(
    val progress01: Float,
    val fadeCenterX: Float,
    val fadeStartX: Float,
    val fadeEndX: Float,
)

/**
 * Reusable zero-allocation scratch holder populated by [LyricsSweepMath.fillRowSweepState] inside
 * 60/120Hz `onDrawBehind` loops.
 */
class MutableKaraokeRowSweepState(
    var progress01: Float = 0f,
    var fadeCenterX: Float = 0f,
    var fadeStartX: Float = 0f,
    var fadeEndX: Float = 0f,
)

/**
 * Rendering mode for a lyric line when it is not currently the active singing line.
 */
enum class InactiveKaraokeLineMode {
    /** Unsynced plain-text lyrics (no timestamps) remain crisp readable white. */
    PLAIN_UNSYNCED,

    /** Upcoming or quiet-gap waiting synced line: strictly hollow unsung state, never pre-solid. */
    UPCOMING_HOLLOW,

    /** Past synced line above the active focus: smoothly fades from sung to hollow/browsing. */
    PAST_SETTLED,
}

/**
 * Axis-aligned soft Gaussian optical bloom ellipse for sustained long syllables (`>= 600ms`).
 * Fades smoothly to `alpha = 0` at its elliptical perimeter with zero `setShadowLayer` or box clip.
 */
@Immutable
data class KaraokeOpticalBloom(
    val centerX: Float,
    val centerY: Float,
    val radiusX: Float,
    val radiusY: Float,
    val alpha: Float,
)

/**
 * Reusable zero-allocation scratch holder populated by [LyricsSweepMath.fillLongSyllableBloom]
 * inside 60/120Hz `onDrawBehind` loops.
 */
class MutableKaraokeOpticalBloom(
    var centerX: Float = 0f,
    var centerY: Float = 0f,
    var radiusX: Float = 0f,
    var radiusY: Float = 0f,
    var alpha: Float = 0f,
)

/**
 * Pure-Kotlin karaoke sweep math and low-power frame-gating helpers (zero Android deps).
 */
object LyricsSweepMath {

    /**
     * Converts raw consecutive word timestamps (which in TTML/ELRC frequently overlap slightly)
     * into continuous, non-overlapping monotonic `[startMs, endMs]` sweep spans so the horizontal
     * wipe edge never jumps abruptly at word boundaries.
     */
    fun sanitizeSweepSpans(rawSpans: List<Pair<Long, Long>>): List<KaraokeSweepSpan> {
        if (rawSpans.isEmpty()) return emptyList()
        val result = ArrayList<KaraokeSweepSpan>(rawSpans.size)
        var prevEnd = Long.MIN_VALUE
        for (i in rawSpans.indices) {
            val rawStart = rawSpans[i].first.coerceAtLeast(0L)
            val rawEnd = rawSpans[i].second.coerceAtLeast(rawStart)
            val start = if (prevEnd == Long.MIN_VALUE) rawStart else maxOf(rawStart, prevEnd)
            val nextRawStart = rawSpans.getOrNull(i + 1)?.first
            val cappedEnd = if (nextRawStart != null && nextRawStart > start && rawEnd > nextRawStart) {
                nextRawStart
            } else {
                rawEnd
            }
            val end = maxOf(start, cappedEnd)
            result.add(KaraokeSweepSpan(startMs = start, endMs = end))
            prevEnd = end
        }
        return result
    }

    /**
     * Computes exact feathered wipe band `[fadeStartX, fadeEndX]` for a visual row.
     * Guarantees C0 continuity at both boundaries:
     * - At `progress01 == 0f` (LTR): `fadeEndX == minX` (100% unsung).
     * - At `progress01 == 1f` (LTR): `fadeStartX == maxX` (100% sung).
     * - Symmetric for RTL (`progress01 == 0f` -> `fadeStartX == maxX`, `1f` -> `fadeEndX == minX`).
     */
    fun computeRowSweepState(
        minX: Float,
        maxX: Float,
        currentPixelX: Float,
        featherWidthPx: Float,
        isRtl: Boolean,
    ): KaraokeRowSweepState {
        val out = fillRowSweepState(
            minX = minX,
            maxX = maxX,
            currentPixelX = currentPixelX,
            featherWidthPx = featherWidthPx,
            isRtl = isRtl,
            out = MutableKaraokeRowSweepState(),
        )
        return KaraokeRowSweepState(
            progress01 = out.progress01,
            fadeCenterX = out.fadeCenterX,
            fadeStartX = out.fadeStartX,
            fadeEndX = out.fadeEndX,
        )
    }

    /**
     * Zero-allocation variant of [computeRowSweepState] writing directly into [out].
     */
    fun fillRowSweepState(
        minX: Float,
        maxX: Float,
        currentPixelX: Float,
        featherWidthPx: Float,
        isRtl: Boolean,
        out: MutableKaraokeRowSweepState,
    ): MutableKaraokeRowSweepState {
        val totalWidth = (maxX - minX).coerceAtLeast(0f)
        val safeFeather = featherWidthPx.coerceAtLeast(1f)
        val halfFeather = safeFeather * 0.5f

        val progress01 = if (totalWidth <= 0f) {
            if (isRtl) {
                if (currentPixelX <= minX) 1f else 0f
            } else {
                if (currentPixelX >= maxX) 1f else 0f
            }
        } else if (isRtl) {
            ((maxX - currentPixelX) / totalWidth).coerceIn(0f, 1f)
        } else {
            ((currentPixelX - minX) / totalWidth).coerceIn(0f, 1f)
        }

        val fadeCenterX = if (isRtl) {
            (maxX + halfFeather) - (totalWidth + safeFeather) * progress01
        } else {
            (minX - halfFeather) + (totalWidth + safeFeather) * progress01
        }
        out.progress01 = progress01
        out.fadeCenterX = fadeCenterX
        out.fadeStartX = fadeCenterX - halfFeather
        out.fadeEndX = fadeCenterX + halfFeather
        return out
    }

    /**
     * Classifies a word spanning `[wordLeft, wordRight]` against the feathered sweep band so
     * already-sung and not-yet-sung words use fast solid-color draws and only the 1–2 words
     * intersecting the feather band invoke the sweep shader.
     */
    fun classifyWordRegion(
        wordLeft: Float,
        wordRight: Float,
        fadeStartX: Float,
        fadeEndX: Float,
        isRtl: Boolean,
    ): KaraokeWordSweepRegion = if (isRtl) {
        when {
            wordLeft >= fadeEndX -> KaraokeWordSweepRegion.FULLY_SUNG
            wordRight <= fadeStartX -> KaraokeWordSweepRegion.FULLY_UNSUNG
            else -> KaraokeWordSweepRegion.SWEEPING
        }
    } else {
        when {
            wordRight <= fadeStartX -> KaraokeWordSweepRegion.FULLY_SUNG
            wordLeft >= fadeEndX -> KaraokeWordSweepRegion.FULLY_UNSUNG
            else -> KaraokeWordSweepRegion.SWEEPING
        }
    }

    /**
     * Low-power frame gating for an active word-synced lyric line.
     * Returns `false` (skip GPU redraw) when paused, hidden, buffering (position unchanged), or
     * when the line is already fully settled/unstarted and was already drawn in that boundary state.
     */
    fun shouldRedrawKaraokeFrame(
        isActive: Boolean,
        isPlaying: Boolean,
        isStarted: Boolean,
        animationsDisabled: Boolean,
        positionMs: Long,
        lastDrawnPositionMs: Long,
        earliestAnimStartMs: Long,
        latestAnimEndMs: Long,
    ): Boolean {
        if (!isActive || !isPlaying || !isStarted || animationsDisabled) return false
        if (positionMs == lastDrawnPositionMs) return false
        if (lastDrawnPositionMs == Long.MIN_VALUE) return true

        val wasBeforeWindow = lastDrawnPositionMs <= earliestAnimStartMs
        val isBeforeWindow = positionMs <= earliestAnimStartMs
        if (wasBeforeWindow && isBeforeWindow) return false

        val wasAfterWindow = lastDrawnPositionMs >= latestAnimEndMs
        val isAfterWindow = positionMs >= latestAnimEndMs
        if (wasAfterWindow && isAfterWindow) return false

        return true
    }

    /**
     * Low-power adaptive frame pacing for the three interlude countdown dots:
     * - Returns `false` if inactive/paused/buffering (position unchanged) or outside active span.
     * - On high-refresh panels (`nativeFrameStepNanos < 10ms`, i.e. 120Hz+), paces gentle
     *   breathing dots cleanly at half VSync (60Hz) to cut GPU/display power in half without
     *   beat-aliasing on 60Hz or 90Hz panels.
     */
    fun shouldRedrawInterludeFrame(
        isActive: Boolean,
        isPlaying: Boolean,
        isStarted: Boolean,
        animationsDisabled: Boolean,
        positionMs: Long,
        lastDrawnPositionMs: Long,
        startTimeMs: Long,
        endTimeMs: Long,
        elapsedSinceLastDrawNanos: Long,
        estimatedVsyncPeriodNanos: Long,
    ): Boolean {
        if (!isActive || !isPlaying || !isStarted || animationsDisabled) return false
        if (positionMs == lastDrawnPositionMs) return false
        if (lastDrawnPositionMs != Long.MIN_VALUE) {
            if (lastDrawnPositionMs < startTimeMs && positionMs < startTimeMs) return false
            if (lastDrawnPositionMs >= endTimeMs && positionMs >= endTimeMs) return false
        }

        // Only apply 60Hz pacing on 120Hz+ panels (VSync < 10ms); on 60Hz/90Hz hit every VSync
        // to eliminate beat-aliasing judder completely.
        if (estimatedVsyncPeriodNanos in 1L until HIGH_REFRESH_VSYNC_THRESHOLD_NANOS) {
            if (elapsedSinceLastDrawNanos < INTERLUDE_60HZ_MIN_STEP_NANOS) return false
        }
        return true
    }

    /**
     * Computes adaptive sleep interval until the next lyric line boundary (including the visual
     * scroll-entry lead boundary `startTimeMs - visualEntryLeadMs`) so focus and auto-scroll
     * transitions start within ~16ms while minimizing idle coroutine wakeups mid-line.
     */
    fun adaptiveFocusPollDelayMs(
        lines: List<LyricLine>,
        positionMs: Long,
        offsetMs: Long,
        isPlaying: Boolean,
        visualEntryLeadMs: Long = LyricsPhysicsMath.DEFAULT_VISUAL_ENTRY_LEAD_MS,
    ): Long {
        if (!isPlaying) return PAUSED_FOCUS_POLL_MS
        if (lines.isEmpty()) return MID_LINE_FOCUS_POLL_MS

        val adjustedMs = positionMs + offsetMs
        val safeLeadMs = visualEntryLeadMs.coerceAtLeast(0L)
        val searchHorizonMs = adjustedMs + MID_LINE_FOCUS_POLL_MS + safeLeadMs
        var nearestDeltaMs = Long.MAX_VALUE
        for (index in lines.indices) {
            val line = lines[index]
            val startDelta = line.startTimeMs - adjustedMs
            if (startDelta in 1L until nearestDeltaMs) {
                nearestDeltaMs = startDelta
            }
            if (!line.isInterlude && safeLeadMs > 0L) {
                val leadDelta = (line.startTimeMs - safeLeadMs) - adjustedMs
                if (leadDelta in 1L until nearestDeltaMs) {
                    nearestDeltaMs = leadDelta
                }
            }
            val endMs = line.endTimeMs
            if (endMs != null) {
                val endDelta = endMs - adjustedMs
                if (endDelta in 1L until nearestDeltaMs) {
                    nearestDeltaMs = endDelta
                }
            }
            if (line.startTimeMs > searchHorizonMs) break
        }

        return when {
            nearestDeltaMs <= NEAR_BOUNDARY_WINDOW_MS -> NEAR_BOUNDARY_POLL_MS
            nearestDeltaMs <= APPROACHING_BOUNDARY_WINDOW_MS -> APPROACHING_BOUNDARY_POLL_MS
            else -> MID_LINE_FOCUS_POLL_MS
        }
    }

    /**
     * Demand-driven gate deciding whether the lyrics viewport should cast a high-refresh-rate
     * (`120Hz`) frame-rate vote. Returns `true` strictly during active line-transition waves,
     * focus-change settle windows, or user scrolling, and `false` whenever settled, paused,
     * hidden, or reduced-motion so LTPO/VRR panels save power between line transitions.
     */
    fun shouldRequestHighRefreshRate(
        isVisiblyActive: Boolean,
        animationsDisabled: Boolean,
        isWaveActive: Boolean,
        isFocusTransitionActive: Boolean,
        isScrollInProgress: Boolean,
    ): Boolean = isVisiblyActive &&
        !animationsDisabled &&
        (isWaveActive || isFocusTransitionActive || isScrollInProgress)

    /**
     * Classifies how an inactive lyric line renders so synced upcoming and quiet-gap waiting lines
     * (`signedDistance >= 0`) stay strictly hollow and never pre-illuminate to solid white before
     * singing starts.
     */
    fun resolveInactiveLineMode(
        isSynced: Boolean,
        signedDistance: Int,
    ): InactiveKaraokeLineMode = when {
        !isSynced -> InactiveKaraokeLineMode.PLAIN_UNSYNCED
        signedDistance < 0 -> InactiveKaraokeLineMode.PAST_SETTLED
        else -> InactiveKaraokeLineMode.UPCOMING_HOLLOW
    }

    /**
     * Resolves the effective word region for a word-synced line at [positionMs], unifying inactive
     * pre-singing states (`!isActive && signedDistance >= 0`) and active pre-first-word lead-in
     * (`positionMs <= earliestAnimStartMs`) onto [KaraokeWordSweepRegion.FULLY_UNSUNG].
     */
    fun resolveWordRegionForTimeline(
        isSynced: Boolean,
        isActive: Boolean,
        signedDistance: Int,
        positionMs: Long,
        rowEarliestAnimStartMs: Long,
        wordLeft: Float,
        wordRight: Float,
        sweepState: KaraokeRowSweepState?,
        isRtl: Boolean,
    ): KaraokeWordSweepRegion {
        if (!isSynced) return KaraokeWordSweepRegion.FULLY_SUNG
        if (!isActive) {
            return if (signedDistance < 0) {
                KaraokeWordSweepRegion.FULLY_SUNG
            } else {
                KaraokeWordSweepRegion.FULLY_UNSUNG
            }
        }
        if (positionMs <= rowEarliestAnimStartMs) return KaraokeWordSweepRegion.FULLY_UNSUNG
        if (sweepState == null) return KaraokeWordSweepRegion.FULLY_SUNG
        return classifyWordRegion(
            wordLeft = wordLeft,
            wordRight = wordRight,
            fadeStartX = sweepState.fadeStartX,
            fadeEndX = sweepState.fadeEndX,
            isRtl = isRtl,
        )
    }

    /**
     * Computes soft Gaussian elliptical optical bloom geometry for a sustained long syllable
     * (`>= 600ms`), returning `null` outside `(0, 1)` or when alpha is imperceptible.
     */
    fun computeLongSyllableBloom(
        wordLeft: Float,
        wordTop: Float,
        wordWidth: Float,
        wordHeight: Float,
        wordProgress: Float,
        glowBlurPx: Float,
        maxAlpha: Float = LyricsPhysicsMath.LONG_SYLLABLE_MAX_GLOW_ALPHA,
    ): KaraokeOpticalBloom? {
        val scratch = MutableKaraokeOpticalBloom()
        if (
            !fillLongSyllableBloom(
                wordLeft = wordLeft,
                wordTop = wordTop,
                wordWidth = wordWidth,
                wordHeight = wordHeight,
                wordProgress = wordProgress,
                glowBlurPx = glowBlurPx,
                out = scratch,
                maxAlpha = maxAlpha,
            )
        ) {
            return null
        }
        return KaraokeOpticalBloom(
            centerX = scratch.centerX,
            centerY = scratch.centerY,
            radiusX = scratch.radiusX,
            radiusY = scratch.radiusY,
            alpha = scratch.alpha,
        )
    }

    /**
     * Zero-allocation variant of [computeLongSyllableBloom] populating [out] in place and returning
     * `true` when bloom alpha exceeds [MIN_OPTICAL_BLOOM_ALPHA], or `false` when imperceptible.
     */
    fun fillLongSyllableBloom(
        wordLeft: Float,
        wordTop: Float,
        wordWidth: Float,
        wordHeight: Float,
        wordProgress: Float,
        glowBlurPx: Float,
        out: MutableKaraokeOpticalBloom,
        maxAlpha: Float = LyricsPhysicsMath.LONG_SYLLABLE_MAX_GLOW_ALPHA,
    ): Boolean {
        if (wordWidth <= 0f || wordHeight <= 0f || glowBlurPx <= 0f || maxAlpha <= 0f) return false
        val envelope = LyricsPhysicsMath.longSyllableEnvelope(wordProgress)
        val alpha = (maxAlpha * envelope).coerceIn(0f, 1f)
        if (alpha <= MIN_OPTICAL_BLOOM_ALPHA) return false
        out.centerX = wordLeft + wordWidth * 0.5f
        out.centerY = wordTop + wordHeight * 0.52f
        out.radiusX = wordWidth * 0.52f + glowBlurPx
        out.radiusY = wordHeight * 0.46f + glowBlurPx
        out.alpha = alpha
        return true
    }

    private const val MIN_OPTICAL_BLOOM_ALPHA: Float = 0.002f
    private const val HIGH_REFRESH_VSYNC_THRESHOLD_NANOS: Long = 10_000_000L
    private const val INTERLUDE_60HZ_MIN_STEP_NANOS: Long = 14_500_000L
    private const val NEAR_BOUNDARY_WINDOW_MS: Long = 80L
    private const val APPROACHING_BOUNDARY_WINDOW_MS: Long = 220L
    private const val NEAR_BOUNDARY_POLL_MS: Long = 16L
    private const val APPROACHING_BOUNDARY_POLL_MS: Long = 40L
    private const val MID_LINE_FOCUS_POLL_MS: Long = 100L
    private const val PAUSED_FOCUS_POLL_MS: Long = 250L
}
