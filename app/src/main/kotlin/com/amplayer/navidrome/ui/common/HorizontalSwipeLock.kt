package com.amplayer.navidrome.ui.common

import kotlin.math.abs

/**
 * Shared horizontal-vs-vertical pointer gesture lock arbitration and post-slop delta helpers
 * used by bidirectional track swipe rows and single-sided queue swipe-to-remove rows.
 */
internal object HorizontalSwipeLock {
    const val HORIZONTAL_LOCK_RATIO: Float = 1.25f

    enum class Decision {
        UNDECIDED,
        LOCK_HORIZONTAL,
        YIELD,
    }

    /**
     * Arbitrates whether accumulated pointer travel since touch-down should lock horizontal swipe,
     * yield to vertical scrolling / parent navigation, or wait for additional travel.
     */
    fun evaluateGestureLock(
        totalDxPx: Float,
        totalDyPx: Float,
        touchSlopPx: Float,
        allowRightSwipe: Boolean,
        allowLeftSwipe: Boolean,
        downX: Float = Float.NaN,
        leftEdgeGuardPx: Float = 0f,
        horizontalLockRatio: Float = HORIZONTAL_LOCK_RATIO,
    ): Decision {
        if (!totalDxPx.isFinite() || !totalDyPx.isFinite()) return Decision.YIELD
        val absX = abs(totalDxPx)
        val absY = abs(totalDyPx)
        val slop = touchSlopPx.coerceAtLeast(1f)

        if (absX < slop && absY < slop) {
            return Decision.UNDECIDED
        }
        if (absY >= slop && absY * horizontalLockRatio >= absX) {
            return Decision.YIELD
        }
        if (absX >= slop && absX > absY * horizontalLockRatio) {
            if (totalDxPx > 0f) {
                val safeGuard = leftEdgeGuardPx.coerceAtLeast(0f)
                if (!allowRightSwipe || (downX.isFinite() && downX < safeGuard)) {
                    return Decision.YIELD
                }
                return Decision.LOCK_HORIZONTAL
            }
            if (totalDxPx < 0f) {
                if (!allowLeftSwipe) {
                    return Decision.YIELD
                }
                return Decision.LOCK_HORIZONTAL
            }
        }
        return Decision.UNDECIDED
    }

    /**
     * Subtracts [touchSlopPx] along the swipe direction on the frame horizontal lock engages so
     * the row begins gliding smoothly from its resting offset instead of snapping by a full slop.
     */
    fun initialDragDeltaAfterLock(
        totalDxPx: Float,
        touchSlopPx: Float,
    ): Float {
        if (!totalDxPx.isFinite()) return 0f
        val slop = touchSlopPx.coerceAtLeast(0f)
        return when {
            totalDxPx > 0f -> (totalDxPx - slop).coerceAtLeast(0f)
            totalDxPx < 0f -> (totalDxPx + slop).coerceAtMost(0f)
            else -> 0f
        }
    }
}
