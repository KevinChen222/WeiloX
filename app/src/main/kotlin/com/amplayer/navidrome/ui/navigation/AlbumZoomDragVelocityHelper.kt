package com.amplayer.navidrome.ui.navigation

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.util.VelocityTracker

/**
 * Matches Compose `VelocityTracker1D`'s `AssumePointerMoveStoppedMilliseconds` (`40ms`) so both
 * stationary `ACTION_MOVE` hold streams and digitizers that suppress stationary moves resolve to
 * an exact `Offset.Zero` release velocity without attenuating fast flings (`dt < 40ms`).
 */
internal const val ALBUM_ZOOM_VELOCITY_STOP_GAP_MS: Long = 40L

/**
 * Hold-safe wrapper around Compose [VelocityTracker] shared by `albumPagePullToDismiss` and
 * `albumCoverSwipeDismiss`:
 * 1. Records every pressed pointer event in start-relative coordinates (`rootPosition - startPosition`)
 *    to avoid floating-point cancellation residuals on constant screen coordinates.
 * 2. Advances [lastMoveTimeMs] strictly when position changes, returning exact [Offset.Zero] on
 *    release whenever no motion occurred or elapsed stillness reaches [holdStopTimeoutMs].
 */
internal class AlbumZoomDragVelocityTracker(
    private val tracker: VelocityTracker = VelocityTracker(),
    private val holdStopTimeoutMs: Long = ALBUM_ZOOM_VELOCITY_STOP_GAP_MS,
) {
    private var startPosition: Offset = Offset.Zero
    private var lastPosition: Offset = Offset.Zero
    private var lastSampleTimeMs: Long = Long.MIN_VALUE
    private var lastMoveTimeMs: Long = Long.MIN_VALUE
    private var hasRecordedMove: Boolean = false

    fun reset(downTimeMs: Long, rootPosition: Offset) {
        val safePos = sanitizeOffset(rootPosition)
        startPosition = safePos
        lastPosition = safePos
        lastSampleTimeMs = downTimeMs
        lastMoveTimeMs = downTimeMs
        hasRecordedMove = false
        tracker.resetTracking()
        tracker.addPosition(downTimeMs, Offset.Zero)
    }

    fun recordPressed(eventTimeMs: Long, rootPosition: Offset) {
        val safePos = sanitizeOffset(rootPosition)
        if (lastSampleTimeMs == Long.MIN_VALUE || eventTimeMs >= lastSampleTimeMs) {
            if (safePos != lastPosition) {
                lastPosition = safePos
                lastMoveTimeMs = eventTimeMs
                hasRecordedMove = true
            }
            tracker.addPosition(eventTimeMs, safePos - startPosition)
            lastSampleTimeMs = eventTimeMs
        }
    }

    fun calculateReleaseVelocity(upTimeMs: Long): Offset {
        if (!hasRecordedMove) return Offset.Zero
        if (lastMoveTimeMs != Long.MIN_VALUE && upTimeMs - lastMoveTimeMs >= holdStopTimeoutMs) {
            return Offset.Zero
        }
        val vel = tracker.calculateVelocity()
        return Offset(
            x = if (vel.x.isFinite()) vel.x else 0f,
            y = if (vel.y.isFinite()) vel.y else 0f,
        )
    }

    private fun sanitizeOffset(offset: Offset): Offset = Offset(
        x = if (offset.x.isFinite()) offset.x else 0f,
        y = if (offset.y.isFinite()) offset.y else 0f,
    )
}
