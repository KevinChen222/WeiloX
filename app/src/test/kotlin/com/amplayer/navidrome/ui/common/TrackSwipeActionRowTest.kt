package com.amplayer.navidrome.ui.common

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.designsystem.mochi.WeiloToastController
import com.amplayer.navidrome.core.designsystem.mochi.WeiloToastKind
import com.amplayer.navidrome.data.TrackSwipeAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackSwipeActionRowTest {

    @Test
    fun `evaluateGestureLock guards left edge for back gesture, yields vertical, and locks valid horizontal swipes`() {
        val slop = 16f
        val leftGuard = 72f // 24dp @ 3x

        // Below touch slop remains undecided
        assertEquals(
            TrackSwipeActionMath.GestureLockDecision.UNDECIDED,
            TrackSwipeActionMath.evaluateGestureLock(
                downX = 200f,
                leftEdgeGuardPx = leftGuard,
                totalDxPx = 10f,
                totalDyPx = 6f,
                touchSlopPx = slop,
                enablePlayNext = true,
                enablePlayLater = true,
            ),
        )

        // Vertical drag yields to LazyColumn
        assertEquals(
            TrackSwipeActionMath.GestureLockDecision.YIELD,
            TrackSwipeActionMath.evaluateGestureLock(
                downX = 200f,
                leftEdgeGuardPx = leftGuard,
                totalDxPx = 8f,
                totalDyPx = 28f,
                touchSlopPx = slop,
                enablePlayNext = true,
                enablePlayLater = true,
            ),
        )

        // Swipe right starting inside left edge guard yields to system/parallax back navigation
        assertEquals(
            TrackSwipeActionMath.GestureLockDecision.YIELD,
            TrackSwipeActionMath.evaluateGestureLock(
                downX = 40f,
                leftEdgeGuardPx = leftGuard,
                totalDxPx = 42f,
                totalDyPx = 4f,
                touchSlopPx = slop,
                enablePlayNext = true,
                enablePlayLater = true,
            ),
        )

        // Swipe right starting past left edge guard locks horizontal for Play Next
        assertEquals(
            TrackSwipeActionMath.GestureLockDecision.LOCK_HORIZONTAL,
            TrackSwipeActionMath.evaluateGestureLock(
                downX = 120f,
                leftEdgeGuardPx = leftGuard,
                totalDxPx = 42f,
                totalDyPx = 4f,
                touchSlopPx = slop,
                enablePlayNext = true,
                enablePlayLater = true,
            ),
        )

        // Swipe left locks horizontal for Play Later even near left edge
        assertEquals(
            TrackSwipeActionMath.GestureLockDecision.LOCK_HORIZONTAL,
            TrackSwipeActionMath.evaluateGestureLock(
                downX = 40f,
                leftEdgeGuardPx = leftGuard,
                totalDxPx = -42f,
                totalDyPx = 4f,
                touchSlopPx = slop,
                enablePlayNext = true,
                enablePlayLater = true,
            ),
        )

        // Disabled directions yield
        assertEquals(
            TrackSwipeActionMath.GestureLockDecision.YIELD,
            TrackSwipeActionMath.evaluateGestureLock(
                downX = 200f,
                leftEdgeGuardPx = leftGuard,
                totalDxPx = 42f,
                totalDyPx = 2f,
                touchSlopPx = slop,
                enablePlayNext = false,
                enablePlayLater = true,
            ),
        )
        assertEquals(
            TrackSwipeActionMath.GestureLockDecision.YIELD,
            TrackSwipeActionMath.evaluateGestureLock(
                downX = 200f,
                leftEdgeGuardPx = leftGuard,
                totalDxPx = -42f,
                totalDyPx = 2f,
                touchSlopPx = slop,
                enablePlayNext = true,
                enablePlayLater = false,
            ),
        )
    }

    @Test
    fun `mapRawOffsetToVisualPx tracks 1-to-1 within threshold and rubber-bands both directions beyond threshold`() {
        val threshold = 216f
        val overswipe = 108f

        assertEquals(100f, TrackSwipeActionMath.mapRawOffsetToVisualPx(100f, threshold, overswipe, true, true), 1e-4f)
        assertEquals(-100f, TrackSwipeActionMath.mapRawOffsetToVisualPx(-100f, threshold, overswipe, true, true), 1e-4f)
        assertEquals(threshold, TrackSwipeActionMath.mapRawOffsetToVisualPx(threshold, threshold, overswipe, true, true), 1e-4f)
        assertEquals(-threshold, TrackSwipeActionMath.mapRawOffsetToVisualPx(-threshold, threshold, overswipe, true, true), 1e-4f)

        val overRight = TrackSwipeActionMath.mapRawOffsetToVisualPx(450f, threshold, overswipe, true, true)
        assertTrue(overRight > threshold && overRight < threshold + overswipe)

        val overLeft = TrackSwipeActionMath.mapRawOffsetToVisualPx(-450f, threshold, overswipe, true, true)
        assertTrue(overLeft < -threshold && overLeft > -(threshold + overswipe))

        // Disabled direction clamps at 0
        assertEquals(0f, TrackSwipeActionMath.mapRawOffsetToVisualPx(120f, threshold, overswipe, false, true), 1e-4f)
        assertEquals(0f, TrackSwipeActionMath.mapRawOffsetToVisualPx(-120f, threshold, overswipe, true, false), 1e-4f)
    }

    @Test
    fun `evaluateArmedDirection distinguishes play next, play later, and retreat cancellation`() {
        val threshold = 216f

        assertEquals(
            TrackSwipeActionMath.SwipeDirection.NONE,
            TrackSwipeActionMath.evaluateArmedDirection(0f, threshold),
        )
        assertEquals(
            TrackSwipeActionMath.SwipeDirection.NONE,
            TrackSwipeActionMath.evaluateArmedDirection(180f, threshold),
        )
        assertEquals(
            TrackSwipeActionMath.SwipeDirection.NONE,
            TrackSwipeActionMath.evaluateArmedDirection(-180f, threshold),
        )
        assertEquals(
            TrackSwipeActionMath.SwipeDirection.PLAY_NEXT,
            TrackSwipeActionMath.evaluateArmedDirection(216f, threshold),
        )
        assertEquals(
            TrackSwipeActionMath.SwipeDirection.PLAY_LATER,
            TrackSwipeActionMath.evaluateArmedDirection(-216f, threshold),
        )

        // Visuals reflect armed state cleanly
        val rightArmed = TrackSwipeActionMath.computeRevealVisuals(230f, threshold, TrackSwipeActionMath.SwipeDirection.PLAY_NEXT)
        assertTrue(rightArmed.isArmed)
        assertEquals(1f, rightArmed.iconAlpha, 1e-4f)

        val leftArmed = TrackSwipeActionMath.computeRevealVisuals(-230f, threshold, TrackSwipeActionMath.SwipeDirection.PLAY_LATER)
        assertTrue(leftArmed.isArmed)
        assertEquals(1f, leftArmed.iconAlpha, 1e-4f)

        val idleOpposite = TrackSwipeActionMath.computeRevealVisuals(230f, threshold, TrackSwipeActionMath.SwipeDirection.PLAY_LATER)
        assertFalse(idleOpposite.isArmed)
        assertEquals(0f, idleOpposite.iconAlpha, 1e-4f)
    }

    @Test
    fun `trigger tiles lock exact #626FFE for Play Next and #FF9F0A for Play Later with white icon foreground`() {
        val playNextTile = TrackSwipeActionMath.PLAY_NEXT_TILE_COLOR
        val playLaterTile = TrackSwipeActionMath.PLAY_LATER_TILE_COLOR
        val icon = TrackSwipeActionMath.TRIGGER_ICON_COLOR

        assertEquals(Color(0xFF626FFE), playNextTile)
        assertEquals(Color(0xFFFF9F0A), playLaterTile)
        assertEquals(Color.White, icon)

        // Lock exact sRGB byte channels for Play Later (#FF9F0A = rgb(255, 159, 10))
        assertEquals(255, kotlin.math.round(playLaterTile.red * 255f).toInt())
        assertEquals(159, kotlin.math.round(playLaterTile.green * 255f).toInt())
        assertEquals(10, kotlin.math.round(playLaterTile.blue * 255f).toInt())
        assertEquals(1f, playLaterTile.alpha, 1e-4f)

        // Direction mapping helper resolves each swipe direction cleanly
        assertEquals(
            Color(0xFF626FFE),
            TrackSwipeActionMath.resolveArmedTileColor(TrackSwipeActionMath.SwipeDirection.PLAY_NEXT),
        )
        assertEquals(
            Color(0xFFFF9F0A),
            TrackSwipeActionMath.resolveArmedTileColor(TrackSwipeActionMath.SwipeDirection.PLAY_LATER),
        )
        assertEquals(
            Color.Transparent,
            TrackSwipeActionMath.resolveArmedTileColor(TrackSwipeActionMath.SwipeDirection.NONE),
        )

        val playNextContrast = (icon.luminance() + 0.05f) / (playNextTile.luminance() + 0.05f)
        assertTrue("Expected crisp WCAG UI contrast >= 3.0 for Play Next, got $playNextContrast", playNextContrast >= 3.0f)
    }

    @Test
    fun `computeTileGeometry grows from circle into symmetric capsule tile with clean insets and zero row overlap`() {
        val density = 3f
        val rowW = 360f * density
        val rowH = 54f * density
        val threshold = TrackSwipeActionMath.TRIGGER_THRESHOLD_DP * density
        val outerInset = TrackSwipeActionMath.TILE_OUTER_INSET_DP * density
        val rowGap = TrackSwipeActionMath.TILE_ROW_GAP_DP * density
        val vInset = TrackSwipeActionMath.TILE_VERTICAL_INSET_DP * density
        val maxH = TrackSwipeActionMath.TILE_MAX_HEIGHT_DP * density
        val iconPx = TrackSwipeActionMath.ICON_SIZE_DP * density
        val deadzone = TrackSwipeActionMath.TILE_REVEAL_DEADZONE_DP * density

        // Deadzone & spring bounce-back remain hidden
        val atRest = TrackSwipeActionMath.computeTileGeometry(
            offsetPx = 0f,
            rowWidthPx = rowW,
            rowHeightPx = rowH,
            triggerThresholdPx = threshold,
            outerInsetPx = outerInset,
            rowGapPx = rowGap,
            verticalInsetPx = vInset,
            maxTileHeightPx = maxH,
            iconSizePx = iconPx,
            revealDeadzonePx = deadzone,
            direction = TrackSwipeActionMath.SwipeDirection.PLAY_NEXT,
        )
        assertFalse(atRest.isVisible)

        val tinyBounceBack = TrackSwipeActionMath.computeTileGeometry(
            offsetPx = -3f, // tiny opposite-side spring overshoot
            rowWidthPx = rowW,
            rowHeightPx = rowH,
            triggerThresholdPx = threshold,
            outerInsetPx = outerInset,
            rowGapPx = rowGap,
            verticalInsetPx = vInset,
            maxTileHeightPx = maxH,
            iconSizePx = iconPx,
            revealDeadzonePx = deadzone,
            direction = TrackSwipeActionMath.SwipeDirection.PLAY_LATER,
        )
        assertFalse(tinyBounceBack.isVisible)

        // Mid-drag emerges as a perfect circle while narrow, keeping icon inside bounds
        val midCircle = TrackSwipeActionMath.computeTileGeometry(
            offsetPx = 44f * density,
            rowWidthPx = rowW,
            rowHeightPx = rowH,
            triggerThresholdPx = threshold,
            outerInsetPx = outerInset,
            rowGapPx = rowGap,
            verticalInsetPx = vInset,
            maxTileHeightPx = maxH,
            iconSizePx = iconPx,
            revealDeadzonePx = deadzone,
            direction = TrackSwipeActionMath.SwipeDirection.PLAY_NEXT,
        )
        assertTrue(midCircle.isVisible)
        assertEquals(midCircle.widthPx, midCircle.heightPx, 1e-3f)
        assertEquals(midCircle.heightPx * 0.5f, midCircle.cornerRadiusPx, 1e-3f)
        assertTrue(iconPx * midCircle.iconScale < midCircle.heightPx)

        // At threshold (72dp), renders full floating capsule (54dp x 44dp, cornerRadius 22dp)
        // with 10dp outer margin and 8dp breathing gap to the sliding row
        val armedRight = TrackSwipeActionMath.computeTileGeometry(
            offsetPx = threshold,
            rowWidthPx = rowW,
            rowHeightPx = rowH,
            triggerThresholdPx = threshold,
            outerInsetPx = outerInset,
            rowGapPx = rowGap,
            verticalInsetPx = vInset,
            maxTileHeightPx = maxH,
            iconSizePx = iconPx,
            revealDeadzonePx = deadzone,
            direction = TrackSwipeActionMath.SwipeDirection.PLAY_NEXT,
        )
        assertTrue(armedRight.isVisible)
        assertEquals(outerInset, armedRight.leftPx, 1e-3f)
        assertEquals(threshold - outerInset - rowGap, armedRight.widthPx, 1e-3f)
        assertEquals(44f * density, armedRight.heightPx, 1e-3f)
        assertEquals(22f * density, armedRight.cornerRadiusPx, 1e-3f)
        assertEquals(threshold - rowGap, armedRight.rightPx, 1e-3f)
        assertEquals(1f, armedRight.tileAlpha, 1e-4f)
        assertEquals(1f, armedRight.iconAlpha, 1e-4f)
        assertEquals(1f, armedRight.iconScale, 1e-4f)

        // Swipe left (PLAY_LATER) is exact mirror symmetry of swipe right (PLAY_NEXT)
        val armedLeft = TrackSwipeActionMath.computeTileGeometry(
            offsetPx = -threshold,
            rowWidthPx = rowW,
            rowHeightPx = rowH,
            triggerThresholdPx = threshold,
            outerInsetPx = outerInset,
            rowGapPx = rowGap,
            verticalInsetPx = vInset,
            maxTileHeightPx = maxH,
            iconSizePx = iconPx,
            revealDeadzonePx = deadzone,
            direction = TrackSwipeActionMath.SwipeDirection.PLAY_LATER,
        )
        assertTrue(armedLeft.isVisible)
        assertEquals(armedRight.widthPx, armedLeft.widthPx, 1e-3f)
        assertEquals(armedRight.heightPx, armedLeft.heightPx, 1e-3f)
        assertEquals(armedRight.cornerRadiusPx, armedLeft.cornerRadiusPx, 1e-3f)
        assertEquals(rowW - outerInset, armedLeft.rightPx, 1e-3f)
        assertEquals(rowW - threshold + rowGap, armedLeft.leftPx, 1e-3f)

        // Overswipe stretches capsule width cleanly while keeping full capsule height & radius
        val overswiped = TrackSwipeActionMath.computeTileGeometry(
            offsetPx = 90f * density,
            rowWidthPx = rowW,
            rowHeightPx = rowH,
            triggerThresholdPx = threshold,
            outerInsetPx = outerInset,
            rowGapPx = rowGap,
            verticalInsetPx = vInset,
            maxTileHeightPx = maxH,
            iconSizePx = iconPx,
            revealDeadzonePx = deadzone,
            direction = TrackSwipeActionMath.SwipeDirection.PLAY_NEXT,
        )
        assertTrue(overswiped.widthPx > armedRight.widthPx)
        assertEquals(armedRight.heightPx, overswiped.heightPx, 1e-3f)
        assertEquals(armedRight.cornerRadiusPx, overswiped.cornerRadiusPx, 1e-3f)
        assertEquals(90f * density - rowGap, overswiped.rightPx, 1e-3f)
    }

    @Test
    fun `computeTileGeometry clamps icon scale on compact rows and handles invalid inputs safely`() {
        val compact = TrackSwipeActionMath.computeTileGeometry(
            offsetPx = 216f,
            rowWidthPx = 1080f,
            rowHeightPx = 96f, // 32dp compact row -> 22dp tile height
            triggerThresholdPx = 216f,
            outerInsetPx = 30f,
            rowGapPx = 24f,
            verticalInsetPx = 15f,
            maxTileHeightPx = 138f,
            iconSizePx = 66f,
            revealDeadzonePx = 12f,
            direction = TrackSwipeActionMath.SwipeDirection.PLAY_NEXT,
        )
        assertTrue(compact.isVisible)
        assertTrue(66f * compact.iconScale <= compact.heightPx * 0.8f)

        val invalid = TrackSwipeActionMath.computeTileGeometry(
            offsetPx = Float.NaN,
            rowWidthPx = 1080f,
            rowHeightPx = 162f,
            triggerThresholdPx = 216f,
            outerInsetPx = 30f,
            rowGapPx = 24f,
            verticalInsetPx = 15f,
            maxTileHeightPx = 138f,
            iconSizePx = 66f,
            revealDeadzonePx = 12f,
            direction = TrackSwipeActionMath.SwipeDirection.PLAY_NEXT,
        )
        assertFalse(invalid.isVisible)
    }

    @Test
    fun `idle tile and sliding row surfaces adapt cleanly across dark and light backdrops`() {
        val darkBackdropIdleTile = TrackSwipeActionMath.resolveIdleTileColor(Color.White.copy(alpha = 0.78f))
        val lightBackdropIdleTile = TrackSwipeActionMath.resolveIdleTileColor(Color.Black.copy(alpha = 0.72f))
        assertEquals(1f, darkBackdropIdleTile.red, 1e-4f)
        assertEquals(0f, lightBackdropIdleTile.red, 1e-4f)
        assertTrue(darkBackdropIdleTile.alpha in 0.1f..0.2f)
        assertTrue(lightBackdropIdleTile.alpha in 0.05f..0.15f)

        val darkRowHighlight = TrackSwipeActionMath.resolveSlidingRowHighlightColor(Color.White.copy(alpha = 0.78f))
        val lightRowHighlight = TrackSwipeActionMath.resolveSlidingRowHighlightColor(Color.Black.copy(alpha = 0.72f))
        assertEquals(1f, darkRowHighlight.red, 1e-4f)
        assertEquals(0f, lightRowHighlight.red, 1e-4f)

        assertEquals(0f, TrackSwipeActionMath.computeSlidingRowSurfaceAlpha(0f, 216f), 1e-4f)
        assertEquals(0f, TrackSwipeActionMath.computeSlidingRowSurfaceAlpha(0.4f, 216f), 1e-4f)
        assertTrue(TrackSwipeActionMath.computeSlidingRowSurfaceAlpha(45f, 216f) in 0.1f..0.9f)
        assertEquals(1f, TrackSwipeActionMath.computeSlidingRowSurfaceAlpha(120f, 216f), 1e-4f)
        assertEquals(1f, TrackSwipeActionMath.computeSlidingRowSurfaceAlpha(-120f, 216f), 1e-4f)
    }

    @Test
    fun `shouldYieldToMenuInteraction yields whenever context menu or liquid menu drag or overlay is active`() {
        assertFalse(
            TrackSwipeActionMath.shouldYieldToMenuInteraction(
                isContextMenuVisible = false,
                isLiquidMenuDragging = false,
                isLiquidMenuOverlayVisible = false,
            ),
        )
        assertTrue(
            TrackSwipeActionMath.shouldYieldToMenuInteraction(
                isContextMenuVisible = true,
                isLiquidMenuDragging = false,
                isLiquidMenuOverlayVisible = false,
            ),
        )
        assertTrue(
            TrackSwipeActionMath.shouldYieldToMenuInteraction(
                isContextMenuVisible = false,
                isLiquidMenuDragging = true,
                isLiquidMenuOverlayVisible = false,
            ),
        )
        assertTrue(
            TrackSwipeActionMath.shouldYieldToMenuInteraction(
                isContextMenuVisible = false,
                isLiquidMenuDragging = false,
                isLiquidMenuOverlayVisible = true,
            ),
        )
        assertTrue(
            TrackSwipeActionMath.shouldYieldToMenuInteraction(
                isContextMenuVisible = true,
                isLiquidMenuDragging = true,
                isLiquidMenuOverlayVisible = true,
            ),
        )
    }

    @Test
    fun `playlist 60dp track row centers symmetric 46dp floating capsules and adapts to light and dark canvas inks`() {
        val density = 3f
        val rowW = 360f * density
        val playlistRowH = 60f * density // 44dp cover + 16dp vertical padding
        val threshold = TrackSwipeActionMath.TRIGGER_THRESHOLD_DP * density
        val outerInset = TrackSwipeActionMath.TILE_OUTER_INSET_DP * density
        val rowGap = TrackSwipeActionMath.TILE_ROW_GAP_DP * density
        val vInset = TrackSwipeActionMath.TILE_VERTICAL_INSET_DP * density
        val maxH = TrackSwipeActionMath.TILE_MAX_HEIGHT_DP * density
        val iconPx = TrackSwipeActionMath.ICON_SIZE_DP * density
        val deadzone = TrackSwipeActionMath.TILE_REVEAL_DEADZONE_DP * density

        val playNext = TrackSwipeActionMath.computeTileGeometry(
            offsetPx = threshold,
            rowWidthPx = rowW,
            rowHeightPx = playlistRowH,
            triggerThresholdPx = threshold,
            outerInsetPx = outerInset,
            rowGapPx = rowGap,
            verticalInsetPx = vInset,
            maxTileHeightPx = maxH,
            iconSizePx = iconPx,
            revealDeadzonePx = deadzone,
            direction = TrackSwipeActionMath.SwipeDirection.PLAY_NEXT,
        )
        val playLater = TrackSwipeActionMath.computeTileGeometry(
            offsetPx = -threshold,
            rowWidthPx = rowW,
            rowHeightPx = playlistRowH,
            triggerThresholdPx = threshold,
            outerInsetPx = outerInset,
            rowGapPx = rowGap,
            verticalInsetPx = vInset,
            maxTileHeightPx = maxH,
            iconSizePx = iconPx,
            revealDeadzonePx = deadzone,
            direction = TrackSwipeActionMath.SwipeDirection.PLAY_LATER,
        )

        assertTrue(playNext.isVisible && playLater.isVisible)
        assertEquals(maxH, playNext.heightPx, 1e-3f)
        assertEquals(7f * density, playNext.topPx, 1e-3f) // (60 - 46) / 2
        assertEquals(playNext.widthPx, playLater.widthPx, 1e-3f)
        assertEquals(playNext.heightPx, playLater.heightPx, 1e-3f)
        assertEquals(playNext.topPx, playLater.topPx, 1e-3f)
        assertEquals(outerInset, playNext.leftPx, 1e-3f)
        assertEquals(rowW - outerInset, playLater.rightPx, 1e-3f)

        // PlaylistDetailScreen passes colors.labelPrimary.copy(alpha = 0.72f)
        val lightLabelInk = Color(0xFF1C1C1E).copy(alpha = 0.72f)
        val darkLabelInk = Color(0xFFF5F5F7).copy(alpha = 0.72f)
        assertEquals(Color.Black.copy(alpha = 0.08f), TrackSwipeActionMath.resolveIdleTileColor(lightLabelInk))
        assertEquals(Color.White.copy(alpha = 0.14f), TrackSwipeActionMath.resolveIdleTileColor(darkLabelInk))
        assertEquals(Color.Black.copy(alpha = 0.05f), TrackSwipeActionMath.resolveSlidingRowHighlightColor(lightLabelInk))
        assertEquals(Color.White.copy(alpha = 0.08f), TrackSwipeActionMath.resolveSlidingRowHighlightColor(darkLabelInk))
    }

    @Test
    fun `dispatchTriggeredAction invokes callback and emits single confirmation toast for right and left swipes`() {
        val toastController = WeiloToastController.createForTest()
        var playNextCount = 0
        var playLaterCount = 0

        // Right swipe -> Play Next
        val dispatchedNext = TrackSwipeActionMath.dispatchTriggeredAction(
            direction = TrackSwipeActionMath.SwipeDirection.PLAY_NEXT,
            onPlayNext = { playNextCount++ },
            onPlayLater = { playLaterCount++ },
            toastController = toastController,
            playNextToastTitle = "Added to Play Next",
            playLaterToastTitle = "Added to Play Later",
            toastSubtitle = "Song Title",
        )
        assertTrue(dispatchedNext)
        assertEquals(1, playNextCount)
        assertEquals(0, playLaterCount)
        assertEquals(1L, toastController.showCount)
        assertEquals(WeiloToastKind.Success, toastController.activeToast?.kind)
        assertEquals("Added to Play Next", toastController.activeToast?.title)
        assertEquals("Song Title", toastController.activeToast?.subtitle)

        // Left swipe -> Play Later
        val dispatchedLater = TrackSwipeActionMath.dispatchTriggeredAction(
            direction = TrackSwipeActionMath.SwipeDirection.PLAY_LATER,
            onPlayNext = { playNextCount++ },
            onPlayLater = { playLaterCount++ },
            toastController = toastController,
            playNextToastTitle = "Added to Play Next",
            playLaterToastTitle = "Added to Play Later",
        )
        assertTrue(dispatchedLater)
        assertEquals(1, playNextCount)
        assertEquals(1, playLaterCount)
        assertEquals(2L, toastController.showCount)
        assertEquals(WeiloToastKind.Success, toastController.activeToast?.kind)
        assertEquals("Added to Play Later", toastController.activeToast?.title)
        assertNull(toastController.activeToast?.subtitle)

        // NONE or missing callback dispatches nothing and emits zero toasts
        assertFalse(
            TrackSwipeActionMath.dispatchTriggeredAction(
                direction = TrackSwipeActionMath.SwipeDirection.NONE,
                onPlayNext = { playNextCount++ },
                onPlayLater = { playLaterCount++ },
                toastController = toastController,
                playNextToastTitle = "Added to Play Next",
                playLaterToastTitle = "Added to Play Later",
            ),
        )
        assertFalse(
            TrackSwipeActionMath.dispatchTriggeredAction(
                direction = TrackSwipeActionMath.SwipeDirection.PLAY_NEXT,
                onPlayNext = null,
                onPlayLater = { playLaterCount++ },
                toastController = toastController,
                playNextToastTitle = "Added to Play Next",
                playLaterToastTitle = "Added to Play Later",
            ),
        )
        assertEquals(2L, toastController.showCount)

        // Explicit showToast = false suppresses toast to prevent duplicate toasts
        assertTrue(
            TrackSwipeActionMath.dispatchTriggeredAction(
                direction = TrackSwipeActionMath.SwipeDirection.PLAY_NEXT,
                onPlayNext = { playNextCount++ },
                onPlayLater = { playLaterCount++ },
                toastController = toastController,
                playNextToastTitle = "Added to Play Next",
                playLaterToastTitle = "Added to Play Later",
                showToast = false,
            ),
        )
        assertEquals(2, playNextCount)
        assertEquals(2L, toastController.showCount)
    }

    @Test
    fun `resolveActionToastRes maps every TrackSwipeAction to its expected Dynamic Island toast resource`() {
        assertEquals(
            R.string.bm_toast_added_play_next,
            TrackSwipeActionMath.resolveActionToastRes(TrackSwipeAction.PLAY_NEXT),
        )
        assertEquals(
            R.string.bm_toast_added_play_later,
            TrackSwipeActionMath.resolveActionToastRes(TrackSwipeAction.PLAY_LATER),
        )
        assertEquals(
            R.string.bm_toast_favorited,
            TrackSwipeActionMath.resolveActionToastRes(
                action = TrackSwipeAction.TOGGLE_FAVORITE,
                isStarredBeforeToggle = false,
            ),
        )
        assertEquals(
            R.string.bm_toast_unfavorited,
            TrackSwipeActionMath.resolveActionToastRes(
                action = TrackSwipeAction.TOGGLE_FAVORITE,
                isStarredBeforeToggle = true,
            ),
        )
        assertEquals(
            R.string.swipe_toast_download_started,
            TrackSwipeActionMath.resolveActionToastRes(TrackSwipeAction.DOWNLOAD_OFFLINE),
        )
        assertNull(TrackSwipeActionMath.resolveActionToastRes(TrackSwipeAction.ADD_TO_PLAYLIST))
        assertNull(TrackSwipeActionMath.resolveActionToastRes(TrackSwipeAction.NONE))
    }

    @Test
    fun `dispatchConfiguredAction respects custom config, disabled directions, local download guard, and single toast`() {
        val toastController = WeiloToastController.createForTest()
        var playNextCount = 0
        var playLaterCount = 0
        var favoriteCount = 0
        var addToPlaylistCount = 0
        var downloadCount = 0
        var isStarred = false

        val titleLookup: (TrackSwipeAction) -> String? = { action ->
            when (action) {
                TrackSwipeAction.PLAY_NEXT -> "Added to Play Next"
                TrackSwipeAction.PLAY_LATER -> "Added to Play Later"
                TrackSwipeAction.TOGGLE_FAVORITE -> if (isStarred) "Removed from Favorites" else "Added to Favorites"
                TrackSwipeAction.DOWNLOAD_OFFLINE -> "Started offline download"
                TrackSwipeAction.ADD_TO_PLAYLIST, TrackSwipeAction.NONE -> null
            }
        }

        // Default config: right = Play Next, left = Play Later
        assertTrue(
            TrackSwipeActionMath.dispatchConfiguredAction(
                direction = TrackSwipeActionMath.SwipeDirection.PLAY_NEXT,
                config = TrackSwipeConfig.Default,
                onPlayNext = { playNextCount++ },
                onPlayLater = { playLaterCount++ },
                toastController = toastController,
                toastTitleForAction = titleLookup,
                toastSubtitle = "Track A",
            ),
        )
        assertEquals(1, playNextCount)
        assertEquals(1L, toastController.showCount)
        assertEquals("Added to Play Next", toastController.activeToast?.title)
        assertEquals("Track A", toastController.activeToast?.subtitle)

        // Swapped custom config: right = Toggle Favorite, left = Add to Playlist
        val customConfig = TrackSwipeConfig(
            rightAction = TrackSwipeAction.TOGGLE_FAVORITE,
            leftAction = TrackSwipeAction.ADD_TO_PLAYLIST,
        )
        assertTrue(
            TrackSwipeActionMath.dispatchConfiguredAction(
                direction = TrackSwipeActionMath.SwipeDirection.PLAY_NEXT,
                config = customConfig,
                onPlayNext = { playNextCount++ },
                onPlayLater = { playLaterCount++ },
                onToggleFavorite = {
                    isStarred = !isStarred
                    favoriteCount++
                },
                onAddToPlaylist = { addToPlaylistCount++ },
                toastController = toastController,
                toastTitleForAction = titleLookup,
                toastSubtitle = "Track A",
            ),
        )
        // Toast title was resolved from pre-toggle starred=false ("Added to Favorites")
        assertTrue(isStarred)
        assertEquals(1, favoriteCount)
        assertEquals(2L, toastController.showCount)
        assertEquals("Added to Favorites", toastController.activeToast?.title)

        // Second toggle resolves pre-toggle starred=true ("Removed from Favorites")
        assertTrue(
            TrackSwipeActionMath.dispatchConfiguredAction(
                direction = TrackSwipeActionMath.SwipeDirection.PLAY_NEXT,
                config = customConfig,
                onPlayNext = { playNextCount++ },
                onPlayLater = { playLaterCount++ },
                onToggleFavorite = {
                    isStarred = !isStarred
                    favoriteCount++
                },
                toastController = toastController,
                toastTitleForAction = titleLookup,
                toastSubtitle = "Track A",
            ),
        )
        assertFalse(isStarred)
        assertEquals(2, favoriteCount)
        assertEquals(3L, toastController.showCount)
        assertEquals("Removed from Favorites", toastController.activeToast?.title)

        // Add to Playlist invokes callback but emits NO duplicate completion toast (modal handles its own feedback)
        assertTrue(
            TrackSwipeActionMath.dispatchConfiguredAction(
                direction = TrackSwipeActionMath.SwipeDirection.PLAY_LATER,
                config = customConfig,
                onPlayNext = { playNextCount++ },
                onPlayLater = { playLaterCount++ },
                onAddToPlaylist = { addToPlaylistCount++ },
                toastController = toastController,
                toastTitleForAction = titleLookup,
                toastSubtitle = "Track A",
            ),
        )
        assertEquals(1, addToPlaylistCount)
        assertEquals(3L, toastController.showCount)

        // Disabled direction (NONE) dispatches nothing and emits zero toasts
        val disabledRightConfig = TrackSwipeConfig(
            rightAction = TrackSwipeAction.NONE,
            leftAction = TrackSwipeAction.DOWNLOAD_OFFLINE,
        )
        assertFalse(
            TrackSwipeActionMath.dispatchConfiguredAction(
                direction = TrackSwipeActionMath.SwipeDirection.PLAY_NEXT,
                config = disabledRightConfig,
                onPlayNext = { playNextCount++ },
                onPlayLater = { playLaterCount++ },
                onDownloadOffline = { downloadCount++ },
                toastController = toastController,
                toastTitleForAction = titleLookup,
            ),
        )
        assertEquals(1, playNextCount)
        assertEquals(3L, toastController.showCount)

        // Local folder song cannot trigger DOWNLOAD_OFFLINE
        assertFalse(
            TrackSwipeActionMath.dispatchConfiguredAction(
                direction = TrackSwipeActionMath.SwipeDirection.PLAY_LATER,
                config = disabledRightConfig,
                onPlayNext = { playNextCount++ },
                onPlayLater = { playLaterCount++ },
                onDownloadOffline = { downloadCount++ },
                isLocalFolderSong = true,
                toastController = toastController,
                toastTitleForAction = titleLookup,
            ),
        )
        assertEquals(0, downloadCount)
        assertEquals(3L, toastController.showCount)

        // Online song triggers DOWNLOAD_OFFLINE and emits single toast
        assertTrue(
            TrackSwipeActionMath.dispatchConfiguredAction(
                direction = TrackSwipeActionMath.SwipeDirection.PLAY_LATER,
                config = disabledRightConfig,
                onPlayNext = { playNextCount++ },
                onPlayLater = { playLaterCount++ },
                onDownloadOffline = { downloadCount++ },
                isLocalFolderSong = false,
                isDownloadSupported = true,
                toastController = toastController,
                toastTitleForAction = titleLookup,
                toastSubtitle = "Track B",
            ),
        )
        assertEquals(1, downloadCount)
        assertEquals(4L, toastController.showCount)
        assertEquals("Started offline download", toastController.activeToast?.title)
        assertEquals("Track B", toastController.activeToast?.subtitle)

        // Below-threshold / cancelled (NONE direction) emits zero toasts and invokes zero callbacks
        assertFalse(
            TrackSwipeActionMath.dispatchConfiguredAction(
                direction = TrackSwipeActionMath.SwipeDirection.NONE,
                config = TrackSwipeConfig.Default,
                onPlayNext = { playNextCount++ },
                onPlayLater = { playLaterCount++ },
                toastController = toastController,
                toastTitleForAction = titleLookup,
            ),
        )
        assertEquals(1, playNextCount)
        assertEquals(0, playLaterCount)
        assertEquals(4L, toastController.showCount)
    }
}
