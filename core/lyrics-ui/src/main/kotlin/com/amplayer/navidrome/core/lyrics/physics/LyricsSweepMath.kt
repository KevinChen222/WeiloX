package com.amplayer.navidrome.core.lyrics.physics

import com.amplayer.navidrome.core.model.LyricLine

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
data class KaraokeRowSweepState(
    val progress01: Float,
    val fadeCenterX: Float,
    val fadeStartX: Float,
    val fadeEndX: Float,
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
data class KaraokeOpticalBloom(
    val centerX: Float,
    val centerY: Float,
    val radiusX: Float,
    val radiusY: Float,
    val alpha: Float,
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
        return KaraokeRowSweepState(
            progress01 = progress01,
            fadeCenterX = fadeCenterX,
            fadeStartX = fadeCenterX - halfFeather,
            fadeEndX = fadeCenterX + halfFeather,
        )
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
     * Computes adaptive sleep interval until the next lyric line boundary so focus transitions
     * happen within ~16ms while minimizing idle coroutine wakeups mid-line.
     */
    fun adaptiveFocusPollDelayMs(
        lines: List<LyricLine>,
        positionMs: Long,
        offsetMs: Long,
        isPlaying: Boolean,
    ): Long {
        if (!isPlaying) return PAUSED_FOCUS_POLL_MS
        if (lines.isEmpty()) return MID_LINE_FOCUS_POLL_MS

        val adjustedMs = positionMs + offsetMs
        var nearestDeltaMs = Long.MAX_VALUE
        for (index in lines.indices) {
            val line = lines[index]
            val startDelta = line.startTimeMs - adjustedMs
            if (startDelta in 1L until nearestDeltaMs) {
                nearestDeltaMs = startDelta
            }
            val endMs = line.endTimeMs
            if (endMs != null) {
                val endDelta = endMs - adjustedMs
                if (endDelta in 1L until nearestDeltaMs) {
                    nearestDeltaMs = endDelta
                }
            }
            if (line.startTimeMs > adjustedMs + MID_LINE_FOCUS_POLL_MS) break
        }

        return when {
            nearestDeltaMs <= NEAR_BOUNDARY_WINDOW_MS -> NEAR_BOUNDARY_POLL_MS
            nearestDeltaMs <= APPROACHING_BOUNDARY_WINDOW_MS -> APPROACHING_BOUNDARY_POLL_MS
            else -> MID_LINE_FOCUS_POLL_MS
        }
    }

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
        if (wordWidth <= 0f || wordHeight <= 0f || glowBlurPx <= 0f || maxAlpha <= 0f) return null
        val envelope = LyricsPhysicsMath.longSyllableEnvelope(wordProgress)
        val alpha = (maxAlpha * envelope).coerceIn(0f, 1f)
        if (alpha <= MIN_OPTICAL_BLOOM_ALPHA) return null
        val radiusX = wordWidth * 0.52f + glowBlurPx
        val radiusY = wordHeight * 0.46f + glowBlurPx
        return KaraokeOpticalBloom(
            centerX = wordLeft + wordWidth * 0.5f,
            centerY = wordTop + wordHeight * 0.52f,
            radiusX = radiusX,
            radiusY = radiusY,
            alpha = alpha,
        )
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
