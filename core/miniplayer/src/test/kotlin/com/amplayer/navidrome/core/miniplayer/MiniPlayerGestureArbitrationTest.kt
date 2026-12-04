package com.amplayer.navidrome.core.miniplayer

import com.amplayer.navidrome.core.liquidglass.physics.GestureResolution
import com.amplayer.navidrome.core.liquidglass.physics.LiquidTouchMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MiniPlayerGestureArbitrationTest {

    @Test
    fun `action button hit height spans full 44dp bar while visual icons and 5dp gap remain unchanged`() {
        assertEquals(44f, MiniPlayerChromeSpec.COMPACT_BAR_HEIGHT_DP, 1e-4f)
        assertEquals(34f, MiniPlayerChromeSpec.ACTION_BUTTON_SIZE_DP, 1e-4f)
        assertEquals(
            MiniPlayerChromeSpec.COMPACT_BAR_HEIGHT_DP,
            MiniPlayerChromeSpec.ACTION_BUTTON_HIT_HEIGHT_DP,
            1e-4f,
        )
        assertEquals(20f, MiniPlayerChromeSpec.PLAY_PAUSE_ICON_SIZE_DP, 1e-4f)
        assertEquals(24f, MiniPlayerChromeSpec.SKIP_NEXT_ICON_SIZE_DP, 1e-4f)
        assertEquals(5f, MiniPlayerChromeSpec.PLAY_TO_NEXT_GAP_DP, 1e-4f)
    }

    @Test
    fun `parent axis arbiter yields immediately when child button consumes pointer for LOCK_GLASS_DRAG`() {
        val touchSlopPx = 24f
        // Child enters LOCK_GLASS_DRAG on a horizontal drag or deliberate hold-drag and consumes.
        val childResolution = LiquidTouchMath.resolveDragOrScroll(
            dxPx = -30f,
            dyPx = 2f,
            touchSlopPx = touchSlopPx,
            elapsedMs = 40L,
            allowVerticalScrollYield = true,
        )
        assertEquals(GestureResolution.LOCK_GLASS_DRAG, childResolution)

        val parentHorizontal = MiniPlayerGestureArbitration.resolveParentAxis(
            currentAxis = MiniPlayerDragAxis.UNDECIDED,
            isConsumed = true,
            totalDxPx = -30f,
            totalDyPx = 2f,
            touchSlopPx = touchSlopPx,
            canDragVertically = true,
        )
        assertEquals(MiniPlayerDragAxis.CONSUMED_BY_CHILD, parentHorizontal)

        val parentSlowVertical = MiniPlayerGestureArbitration.resolveParentAxis(
            currentAxis = MiniPlayerDragAxis.UNDECIDED,
            isConsumed = true,
            totalDxPx = 0f,
            totalDyPx = -36f,
            touchSlopPx = touchSlopPx,
            canDragVertically = true,
        )
        assertEquals(MiniPlayerDragAxis.CONSUMED_BY_CHILD, parentSlowVertical)
    }

    @Test
    fun `parent axis matches child touchSlop boundary across densities and accepts yielded fast vertical drags`() {
        for (touchSlopPx in listOf(16f, 24f, 30f, 36f)) {
            // Strictly below viewConfiguration.touchSlop: both child and parent stay undecided.
            val below = touchSlopPx - 0.5f
            assertEquals(
                GestureResolution.UNDECIDED,
                LiquidTouchMath.resolveDragOrScroll(
                    dxPx = 0f,
                    dyPx = -below,
                    touchSlopPx = touchSlopPx,
                    elapsedMs = 30L,
                    allowVerticalScrollYield = true,
                ),
            )
            assertEquals(
                MiniPlayerDragAxis.UNDECIDED,
                MiniPlayerGestureArbitration.resolveParentAxis(
                    currentAxis = MiniPlayerDragAxis.UNDECIDED,
                    isConsumed = false,
                    totalDxPx = 0f,
                    totalDyPx = -below,
                    touchSlopPx = touchSlopPx,
                    canDragVertically = true,
                ),
            )

            // Fast upward vertical drag at exact touchSlop: child yields unconsumed, parent locks vertical drag.
            val childVertical = LiquidTouchMath.resolveDragOrScroll(
                dxPx = 0f,
                dyPx = -touchSlopPx,
                touchSlopPx = touchSlopPx,
                elapsedMs = 45L,
                allowVerticalScrollYield = true,
            )
            assertEquals(GestureResolution.YIELD_TO_SCROLL, childVertical)
            assertEquals(
                MiniPlayerDragAxis.VERTICAL_SHEET_DRAG,
                MiniPlayerGestureArbitration.resolveParentAxis(
                    currentAxis = MiniPlayerDragAxis.UNDECIDED,
                    isConsumed = false,
                    totalDxPx = 0f,
                    totalDyPx = -touchSlopPx,
                    touchSlopPx = touchSlopPx,
                    canDragVertically = true,
                ),
            )

            // Unconsumed horizontal swipe on the bar locks horizontal track skip.
            assertEquals(
                MiniPlayerDragAxis.HORIZONTAL_TRACK_SWIPE,
                MiniPlayerGestureArbitration.resolveParentAxis(
                    currentAxis = MiniPlayerDragAxis.UNDECIDED,
                    isConsumed = false,
                    totalDxPx = -touchSlopPx,
                    totalDyPx = 2f,
                    touchSlopPx = touchSlopPx,
                    canDragVertically = true,
                ),
            )
        }
    }

    @Test
    fun `parent axis preserves already-locked axis and guards non-finite inputs`() {
        assertEquals(
            MiniPlayerDragAxis.VERTICAL_SHEET_DRAG,
            MiniPlayerGestureArbitration.resolveParentAxis(
                currentAxis = MiniPlayerDragAxis.VERTICAL_SHEET_DRAG,
                isConsumed = true,
                totalDxPx = -120f,
                totalDyPx = -10f,
                touchSlopPx = 24f,
                canDragVertically = true,
            ),
        )
        assertEquals(
            MiniPlayerDragAxis.HORIZONTAL_TRACK_SWIPE,
            MiniPlayerGestureArbitration.resolveParentAxis(
                currentAxis = MiniPlayerDragAxis.HORIZONTAL_TRACK_SWIPE,
                isConsumed = true,
                totalDxPx = 0f,
                totalDyPx = -120f,
                touchSlopPx = 24f,
                canDragVertically = true,
            ),
        )
        assertEquals(
            MiniPlayerDragAxis.UNDECIDED,
            MiniPlayerGestureArbitration.resolveParentAxis(
                currentAxis = MiniPlayerDragAxis.UNDECIDED,
                isConsumed = false,
                totalDxPx = Float.NaN,
                totalDyPx = -40f,
                touchSlopPx = 24f,
                canDragVertically = true,
            ),
        )
        assertEquals(
            MiniPlayerDragAxis.UNDECIDED,
            MiniPlayerGestureArbitration.resolveParentAxis(
                currentAxis = MiniPlayerDragAxis.UNDECIDED,
                isConsumed = false,
                totalDxPx = 0f,
                totalDyPx = -40f,
                touchSlopPx = 24f,
                canDragVertically = false,
            ),
        )
    }

    @Test
    fun `controls gap tap swallow consumes only unconsumed taps within touchSlop`() {
        assertTrue(
            MiniPlayerGestureArbitration.shouldSwallowControlsGapTapOnUp(
                isConsumed = false,
                maxDistFromDownPx = 0f,
                touchSlopPx = 24f,
            ),
        )
        assertTrue(
            MiniPlayerGestureArbitration.shouldSwallowControlsGapTapOnUp(
                isConsumed = false,
                maxDistFromDownPx = 18f,
                touchSlopPx = 24f,
            ),
        )
        // Child button already consumed tap release -> do not re-consume
        assertFalse(
            MiniPlayerGestureArbitration.shouldSwallowControlsGapTapOnUp(
                isConsumed = true,
                maxDistFromDownPx = 2f,
                touchSlopPx = 24f,
            ),
        )
        // Drag past slop -> yield to parent
        assertFalse(
            MiniPlayerGestureArbitration.shouldSwallowControlsGapTapOnUp(
                isConsumed = false,
                maxDistFromDownPx = 24f,
                touchSlopPx = 24f,
            ),
        )
        assertFalse(
            MiniPlayerGestureArbitration.shouldSwallowControlsGapTapOnUp(
                isConsumed = false,
                maxDistFromDownPx = Float.NaN,
                touchSlopPx = 24f,
            ),
        )
    }

    @Test
    fun `stationary 320ms hold enters long-press menu while drags, short taps, and action buttons stay unaffected`() {
        val slop = 24f
        assertEquals(320L, MiniPlayerGestureArbitration.HOLD_LONG_PRESS_DELAY_MS)

        // Short tap (< 320ms): does not trigger long-press (expands Now Playing normally)
        assertFalse(
            MiniPlayerGestureArbitration.shouldTriggerHoldLongPress(
                currentAxis = MiniPlayerDragAxis.UNDECIDED,
                hasLongPressCallbacks = true,
                isConsumed = false,
                inActionControlsArea = false,
                maxDistFromDownPx = 2f,
                touchSlopPx = slop,
                elapsedMs = 180L,
            ),
        )

        // Vertical or horizontal drag past touchSlop before 320ms: cancels long-press cleanly
        assertFalse(
            MiniPlayerGestureArbitration.shouldTriggerHoldLongPress(
                currentAxis = MiniPlayerDragAxis.UNDECIDED,
                hasLongPressCallbacks = true,
                isConsumed = false,
                inActionControlsArea = false,
                maxDistFromDownPx = slop,
                touchSlopPx = slop,
                elapsedMs = 350L,
            ),
        )
        assertFalse(
            MiniPlayerGestureArbitration.shouldTriggerHoldLongPress(
                currentAxis = MiniPlayerDragAxis.VERTICAL_SHEET_DRAG,
                hasLongPressCallbacks = true,
                isConsumed = false,
                inActionControlsArea = false,
                maxDistFromDownPx = 0f,
                touchSlopPx = slop,
                elapsedMs = 350L,
            ),
        )
        assertFalse(
            MiniPlayerGestureArbitration.shouldTriggerHoldLongPress(
                currentAxis = MiniPlayerDragAxis.HORIZONTAL_TRACK_SWIPE,
                hasLongPressCallbacks = true,
                isConsumed = false,
                inActionControlsArea = false,
                maxDistFromDownPx = 0f,
                touchSlopPx = slop,
                elapsedMs = 350L,
            ),
        )

        // Holding on Play/Pause or Next button zone never hijacks button press
        assertFalse(
            MiniPlayerGestureArbitration.shouldTriggerHoldLongPress(
                currentAxis = MiniPlayerDragAxis.UNDECIDED,
                hasLongPressCallbacks = true,
                isConsumed = false,
                inActionControlsArea = true,
                maxDistFromDownPx = 0f,
                touchSlopPx = slop,
                elapsedMs = 400L,
            ),
        )

        // Stationary hold >= 320ms inside bar body triggers long-press menu
        assertTrue(
            MiniPlayerGestureArbitration.shouldTriggerHoldLongPress(
                currentAxis = MiniPlayerDragAxis.UNDECIDED,
                hasLongPressCallbacks = true,
                isConsumed = false,
                inActionControlsArea = false,
                maxDistFromDownPx = 6f,
                touchSlopPx = slop,
                elapsedMs = 320L,
            ),
        )

        // Once locked into LONG_PRESS_MENU, resolveParentAxis preserves it across drags
        assertEquals(
            MiniPlayerDragAxis.LONG_PRESS_MENU,
            MiniPlayerGestureArbitration.resolveParentAxis(
                currentAxis = MiniPlayerDragAxis.LONG_PRESS_MENU,
                isConsumed = false,
                totalDxPx = 80f,
                totalDyPx = -120f,
                touchSlopPx = slop,
                canDragVertically = true,
            ),
        )
    }
}
