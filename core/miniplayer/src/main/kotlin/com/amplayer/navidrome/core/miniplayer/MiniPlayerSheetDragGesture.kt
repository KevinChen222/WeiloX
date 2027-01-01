package com.amplayer.navidrome.core.miniplayer

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import kotlin.math.abs
import kotlin.math.sign

/**
 * Matches Compose `VelocityTracker1D.AssumePointerMoveStoppedMilliseconds` (`40ms`):
 * if the pointer has been stationary for at least this duration before release, release
 * velocity resolves cleanly to `0f` without attenuating fast flicks (`dt < 40ms`).
 */
internal const val EXPANDED_SHEET_DRAG_HOLD_STOP_MS: Long = 40L

/**
 * Hold-aware vertical velocity tracker for the expanded Now Playing sheet drag gesture.
 *
 * Unlike `detectVerticalDragGestures` (which filters out zero-delta stationary `ACTION_MOVE`
 * frames and invokes `onDragEnd()` without the release timestamp), this tracker records every
 * pressed sample — including stationary hold frames — and checks elapsed stillness on release
 * so both real-finger holds and synthetic `holdMs` gestures settle with `0f` velocity instead
 * of stale pre-hold downward momentum.
 */
internal class ExpandedSheetDragVelocityTracker(
    private val velocityTracker: VelocityTracker = VelocityTracker(),
    private val holdStopTimeoutMs: Long = EXPANDED_SHEET_DRAG_HOLD_STOP_MS,
) {
    private var cumulativeDragY: Float = 0f
    private var lastMoveTimeMs: Long = Long.MIN_VALUE
    private var hasRecordedMove: Boolean = false

    fun reset(startTimeMs: Long) {
        cumulativeDragY = 0f
        lastMoveTimeMs = startTimeMs
        hasRecordedMove = false
        velocityTracker.resetTracking()
        velocityTracker.addPosition(startTimeMs, Offset.Zero)
    }

    fun recordSample(uptimeMillis: Long, deltaYPx: Float) {
        val safeDeltaY = if (deltaYPx.isFinite()) deltaYPx else 0f
        if (safeDeltaY != 0f) {
            cumulativeDragY += safeDeltaY
            lastMoveTimeMs = uptimeMillis
            hasRecordedMove = true
        }
        velocityTracker.addPosition(uptimeMillis, Offset(0f, cumulativeDragY))
    }

    fun calculateReleaseVelocityY(releaseTimeMs: Long): Float {
        if (!hasRecordedMove) return 0f
        val idleMs = releaseTimeMs - lastMoveTimeMs
        if (idleMs >= holdStopTimeoutMs) return 0f
        val vy = velocityTracker.calculateVelocity().y
        return if (vy.isFinite()) vy else 0f
    }
}

private data class ExpandedVerticalDragStart(
    val pointerId: PointerId,
    val uptimeMillis: Long,
    val initialDeltaY: Float,
)

private sealed interface ExpandedSheetDragOutcome {
    data class Released(val uptimeMillis: Long) : ExpandedSheetDragOutcome
    data object Cancelled : ExpandedSheetDragOutcome
}

private class ExpandedDragSessionState(
    var settled: Boolean = false,
)

/**
 * Interactive vertical pull-to-collapse gesture detector for [UnifiedMiniPlayerHost].
 *
 * Uses raw `awaitEachGesture` / `awaitPointerEvent` rather than `detectVerticalDragGestures`
 * so stationary hold frames update [ExpandedSheetDragVelocityTracker] and release timestamps
 * clear stale pre-hold momentum. Structured with flat suspend helpers and a single suspension
 * point inside `try/finally` (zero early returns) for R8/ART coroutine state-machine safety.
 */
internal suspend fun PointerInputScope.detectExpandedSheetVerticalDrag(
    travelDistancePx: Float,
    sheetState: MiniPlayerSheetState,
    settleVelocityPx: Float,
) {
    val tracker = ExpandedSheetDragVelocityTracker()
    val touchSlop = viewConfiguration.touchSlop
    awaitEachGesture {
        val start = awaitExpandedVerticalDragStart(touchSlop = touchSlop, sheetState = sheetState)
        if (start != null) {
            tracker.reset(start.uptimeMillis)
            sheetState.beginInteractiveDrag(fromExpanded = true)
            if (start.initialDeltaY > 0f || sheetState.progress < 0.999f) {
                tracker.recordSample(start.uptimeMillis, start.initialDeltaY)
                sheetState.dragBy(deltaYPx = start.initialDeltaY, travelDistancePx = travelDistancePx)
            }
            val session = ExpandedDragSessionState()
            try {
                runAndSettleExpandedSheetDrag(
                    pointerId = start.pointerId,
                    travelDistancePx = travelDistancePx,
                    sheetState = sheetState,
                    settleVelocityPx = settleVelocityPx,
                    tracker = tracker,
                    session = session,
                )
            } finally {
                settleExpandedSheetIfInterrupted(
                    session = session,
                    sheetState = sheetState,
                    settleVelocityPx = settleVelocityPx,
                )
            }
        }
    }
}

private suspend fun AwaitPointerEventScope.awaitExpandedVerticalDragStart(
    touchSlop: Float,
    sheetState: MiniPlayerSheetState,
): ExpandedVerticalDragStart? {
    val down = awaitFirstDown(requireUnconsumed = false)
    var totalDx = 0f
    var totalDy = 0f
    while (true) {
        val event = awaitPointerEvent(PointerEventPass.Main)
        val change = event.changes.firstOrNull { it.id == down.id } ?: return null
        if (!change.pressed || change.isConsumed) return null
        val delta = change.positionChange()
        totalDx += delta.x
        totalDy += delta.y
        if (abs(totalDx) > touchSlop && abs(totalDx) > abs(totalDy)) return null
        if (abs(totalDy) > touchSlop) {
            if (totalDy < 0f && sheetState.progress >= 0.999f) return null
            val overSlop = totalDy - sign(totalDy) * touchSlop
            change.consume()
            return ExpandedVerticalDragStart(
                pointerId = down.id,
                uptimeMillis = change.uptimeMillis,
                initialDeltaY = overSlop,
            )
        }
    }
}

private suspend fun AwaitPointerEventScope.runAndSettleExpandedSheetDrag(
    pointerId: PointerId,
    travelDistancePx: Float,
    sheetState: MiniPlayerSheetState,
    settleVelocityPx: Float,
    tracker: ExpandedSheetDragVelocityTracker,
    session: ExpandedDragSessionState,
) {
    val outcome = runExpandedSheetDragLoop(
        pointerId = pointerId,
        travelDistancePx = travelDistancePx,
        sheetState = sheetState,
        tracker = tracker,
    )
    val releaseVelocityY = when (outcome) {
        is ExpandedSheetDragOutcome.Released -> tracker.calculateReleaseVelocityY(outcome.uptimeMillis)
        ExpandedSheetDragOutcome.Cancelled -> 0f
    }
    session.settled = true
    sheetState.settleInteractiveDrag(
        velocityYPxPerSec = releaseVelocityY,
        velocityThresholdPxPerSec = settleVelocityPx,
    )
}

private suspend fun AwaitPointerEventScope.runExpandedSheetDragLoop(
    pointerId: PointerId,
    travelDistancePx: Float,
    sheetState: MiniPlayerSheetState,
    tracker: ExpandedSheetDragVelocityTracker,
): ExpandedSheetDragOutcome {
    while (true) {
        val event = awaitPointerEvent(PointerEventPass.Main)
        val change = event.changes.firstOrNull { it.id == pointerId }
            ?: return ExpandedSheetDragOutcome.Cancelled
        if (!change.pressed) {
            change.consume()
            return ExpandedSheetDragOutcome.Released(change.uptimeMillis)
        }
        if (change.isConsumed) {
            return ExpandedSheetDragOutcome.Cancelled
        }
        val dy = change.positionChange().y
        if (dy != 0f) {
            if (dy > 0f || sheetState.progress < 0.999f) {
                change.consume()
                tracker.recordSample(change.uptimeMillis, dy)
                sheetState.dragBy(deltaYPx = dy, travelDistancePx = travelDistancePx)
            } else {
                tracker.recordSample(change.uptimeMillis, 0f)
            }
        } else {
            change.consume()
            tracker.recordSample(change.uptimeMillis, 0f)
        }
    }
}

private fun settleExpandedSheetIfInterrupted(
    session: ExpandedDragSessionState,
    sheetState: MiniPlayerSheetState,
    settleVelocityPx: Float,
) {
    if (!session.settled && sheetState.isDragging) {
        sheetState.settleInteractiveDrag(
            velocityYPxPerSec = 0f,
            velocityThresholdPxPerSec = settleVelocityPx,
        )
    }
}
