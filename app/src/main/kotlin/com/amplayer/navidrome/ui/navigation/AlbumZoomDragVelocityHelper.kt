package com.amplayer.navidrome.ui.navigation

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.util.VelocityTracker
import kotlin.math.hypot

/**
 * Matches Compose `VelocityTracker1D`'s `AssumePointerMoveStoppedMilliseconds` (`40ms`) for
 * explicit stationary `ACTION_MOVE` hold streams so hold-then-release gestures strictly resolve
 * to `Offset.Zero`.
 */
internal const val ALBUM_ZOOM_VELOCITY_STOP_GAP_MS: Long = 40L

/**
 * Relaxed stop-gap threshold for pure `ACTION_UP` gaps (no stationary `ACTION_MOVE` frames) so a
 * single 40–60ms frame/readback stall does not zero out a fast flick, while >= 85ms silent pauses
 * still resolve to `Offset.Zero`.
 */
internal const val ALBUM_ZOOM_UP_ONLY_STOP_GAP_MS: Long = 85L

private const val ALBUM_ZOOM_VELOCITY_FALLBACK_EPSILON_PX_PER_SEC: Float = 1f
private const val ALBUM_ZOOM_FALLBACK_MAX_SPEED_PX_PER_SEC: Float = 12_000f

/**
 * Hold-safe wrapper around Compose [VelocityTracker] shared by `albumPagePullToDismiss` and
 * `albumCoverSwipeDismiss`:
 * 1. Records every pressed pointer event in start-relative coordinates (`rootPosition - startPosition`)
 *    to avoid floating-point cancellation residuals on constant screen coordinates.
 * 2. Distinguishes explicit stationary `ACTION_MOVE` holds (`>= holdStopTimeoutMs`, strictly
 *    returning [Offset.Zero]) from pure `ACTION_UP` gaps (`>= upOnlyStopTimeoutMs`).
 * 3. Falls back to the clamped instantaneous velocity of the last valid moving segment when
 *    Compose `VelocityTracker1D` resets to near-zero after a single 40–60ms frame stall.
 */
internal class AlbumZoomDragVelocityTracker(
    private val tracker: VelocityTracker = VelocityTracker(),
    private val holdStopTimeoutMs: Long = ALBUM_ZOOM_VELOCITY_STOP_GAP_MS,
    private val upOnlyStopTimeoutMs: Long = ALBUM_ZOOM_UP_ONLY_STOP_GAP_MS,
    private val maxFallbackSpeedPxPerSec: Float = ALBUM_ZOOM_FALLBACK_MAX_SPEED_PX_PER_SEC,
) {
    private var startPosition: Offset = Offset.Zero
    private var prevMovePos: Offset = Offset.Zero
    private var lastPosition: Offset = Offset.Zero
    private var prevMoveTimeMs: Long = Long.MIN_VALUE
    private var lastSampleTimeMs: Long = Long.MIN_VALUE
    private var lastMoveTimeMs: Long = Long.MIN_VALUE
    private var hasRecordedMove: Boolean = false
    private var hasValidMoveSegment: Boolean = false
    private var hasStationaryHold: Boolean = false

    fun reset(downTimeMs: Long, rootPosition: Offset) {
        val safePos = sanitizeOffset(rootPosition)
        startPosition = safePos
        prevMovePos = safePos
        lastPosition = safePos
        prevMoveTimeMs = downTimeMs
        lastSampleTimeMs = downTimeMs
        lastMoveTimeMs = downTimeMs
        hasRecordedMove = false
        hasValidMoveSegment = false
        hasStationaryHold = false
        tracker.resetTracking()
        tracker.addPosition(downTimeMs, Offset.Zero)
    }

    fun recordPressed(eventTimeMs: Long, rootPosition: Offset) {
        val safePos = sanitizeOffset(rootPosition)
        if (lastSampleTimeMs == Long.MIN_VALUE || eventTimeMs >= lastSampleTimeMs) {
            if (safePos != lastPosition) {
                if (lastSampleTimeMs != Long.MIN_VALUE && eventTimeMs > lastSampleTimeMs) {
                    prevMovePos = lastPosition
                    prevMoveTimeMs = lastSampleTimeMs
                    hasValidMoveSegment = true
                }
                lastPosition = safePos
                lastMoveTimeMs = eventTimeMs
                hasRecordedMove = true
                hasStationaryHold = false
            } else if (lastMoveTimeMs != Long.MIN_VALUE && eventTimeMs - lastMoveTimeMs >= holdStopTimeoutMs) {
                hasStationaryHold = true
            }
            tracker.addPosition(eventTimeMs, safePos - startPosition)
            lastSampleTimeMs = eventTimeMs
        }
    }

    fun calculateReleaseVelocity(upTimeMs: Long): Offset {
        if (!hasRecordedMove || hasStationaryHold) return Offset.Zero
        if (lastMoveTimeMs != Long.MIN_VALUE && upTimeMs - lastMoveTimeMs >= upOnlyStopTimeoutMs) {
            return Offset.Zero
        }
        val vel = tracker.calculateVelocity()
        val vx = if (vel.x.isFinite()) vel.x else 0f
        val vy = if (vel.y.isFinite()) vel.y else 0f
        if (hypot(vx, vy) >= ALBUM_ZOOM_VELOCITY_FALLBACK_EPSILON_PX_PER_SEC) {
            return Offset(vx, vy)
        }
        return calculateLastSegmentFallbackVelocity()
    }

    private fun calculateLastSegmentFallbackVelocity(): Offset {
        if (!hasValidMoveSegment) return Offset.Zero
        val dtMs = lastMoveTimeMs - prevMoveTimeMs
        if (dtMs <= 0L) return Offset.Zero
        val dtSec = dtMs / 1000f
        val rawVx = (lastPosition.x - prevMovePos.x) / dtSec
        val rawVy = (lastPosition.y - prevMovePos.y) / dtSec
        if (!rawVx.isFinite() || !rawVy.isFinite()) return Offset.Zero
        val speed = hypot(rawVx, rawVy)
        return if (speed > maxFallbackSpeedPxPerSec && speed > 1f) {
            val scale = maxFallbackSpeedPxPerSec / speed
            Offset(rawVx * scale, rawVy * scale)
        } else {
            Offset(rawVx, rawVy)
        }
    }

    private fun sanitizeOffset(offset: Offset): Offset = Offset(
        x = if (offset.x.isFinite()) offset.x else 0f,
        y = if (offset.y.isFinite()) offset.y else 0f,
    )
}
