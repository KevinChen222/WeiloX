package com.amplayer.navidrome.core.jelly

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class JellyZoomTransitionMathTest {

    private val viewport = Rect(0f, 0f, 1080f, 2400f)
    private val sourceTile = Rect(360f, 1480f, 360f + 420f, 1480f + 420f)
    private val heroArtwork = Rect(168f, 280f, 168f + 744f, 280f + 744f)
    private val density = 3f

    @Test
    fun `frame at p=0 matches source artwork tile pixel-for-pixel with hidden detail text`() {
        val frame = JellyZoomTransitionMath.computeFrame(
            rawProgress = 0f,
            offsetPx = Offset.Zero,
            phase = JellyZoomPhase.OPENING,
            sourceArtworkRect = sourceTile,
            fullViewportRect = viewport,
            targetHeroArtworkRect = heroArtwork,
            sourceCornerDp = 12f,
            screenCornerRadiusPx = 108f,
            densityPxPerDp = density,
        )

        assertEquals(sourceTile.left, frame.containerRect.left, 0.5f)
        assertEquals(sourceTile.top, frame.containerRect.top, 0.5f)
        assertEquals(sourceTile.width, frame.containerRect.width, 0.5f)
        assertEquals(sourceTile.height, frame.containerRect.height, 0.5f)
        assertEquals(sourceTile.left, frame.artworkRect.left, 0.5f)
        assertEquals(sourceTile.top, frame.artworkRect.top, 0.5f)
        assertEquals(sourceTile.width, frame.artworkRect.width, 0.5f)
        assertEquals(sourceTile.height, frame.artworkRect.height, 0.5f)
        assertEquals(0f, frame.detailContentAlpha, 0.001f)
        assertEquals(0f, frame.topChromeAlpha, 0.001f)
        assertTrue(frame.isSharedArtworkVisible)
        assertFalse(frame.isHeroArtworkVisible)
    }

    @Test
    fun `frame at settled p=1 matches full screen and target hero artwork with zero clip`() {
        val frame = JellyZoomTransitionMath.computeFrame(
            rawProgress = 1f,
            offsetPx = Offset.Zero,
            phase = JellyZoomPhase.SETTLED,
            sourceArtworkRect = sourceTile,
            fullViewportRect = viewport,
            targetHeroArtworkRect = heroArtwork,
            sourceCornerDp = 12f,
            screenCornerRadiusPx = 108f,
            densityPxPerDp = density,
            settledHandoffLatched = true,
        )

        assertEquals(0f, frame.containerRect.left, 0.5f)
        assertEquals(0f, frame.containerRect.top, 0.5f)
        assertEquals(viewport.width, frame.containerRect.width, 0.5f)
        assertEquals(viewport.height, frame.containerRect.height, 0.5f)
        assertEquals(heroArtwork.left, frame.artworkRect.left, 0.5f)
        assertEquals(heroArtwork.top, frame.artworkRect.top, 0.5f)
        assertEquals(heroArtwork.width, frame.artworkRect.width, 0.5f)
        assertEquals(heroArtwork.height, frame.artworkRect.height, 0.5f)
        assertEquals(1f, frame.detailContentAlpha, 0.001f)
        assertEquals(1f, frame.topChromeAlpha, 0.001f)
        assertFalse(frame.isSharedArtworkVisible)
        assertTrue(frame.isHeroArtworkVisible)
        assertFalse(frame.clipContainer)
    }

    @Test
    fun `shared square artwork remains 1-to-1 and strictly inside container across all open and close progress`() {
        val phases = listOf(JellyZoomPhase.OPENING, JellyZoomPhase.CLOSING)
        for (phase in phases) {
            for (step in 0..100) {
                val p = step / 100f
                val frame = JellyZoomTransitionMath.computeFrame(
                    rawProgress = p,
                    offsetPx = Offset.Zero,
                    phase = phase,
                    sourceArtworkRect = sourceTile,
                    fullViewportRect = viewport,
                    targetHeroArtworkRect = heroArtwork,
                    sourceCornerDp = 12f,
                    screenCornerRadiusPx = 108f,
                    densityPxPerDp = density,
                )
                assertEquals(
                    "Artwork must stay 1:1 square at p=$p phase=$phase",
                    frame.artworkRect.width,
                    frame.artworkRect.height,
                    0.5f,
                )
                assertTrue(
                    "Artwork left inside container at p=$p",
                    frame.artworkRect.left >= frame.containerRect.left - 0.5f,
                )
                assertTrue(
                    "Artwork right inside container at p=$p",
                    frame.artworkRect.right <= frame.containerRect.right + 0.5f,
                )
                assertTrue(
                    "Artwork top inside container at p=$p",
                    frame.artworkRect.top >= frame.containerRect.top - 0.5f,
                )
                assertTrue(
                    "Artwork bottom inside container at p=$p",
                    frame.artworkRect.bottom <= frame.containerRect.bottom + 0.5f,
                )
            }
        }
    }

    @Test
    fun `interactive cover drag shrinks card smoothly and follows 2D finger offset`() {
        val drag = JellyZoomTransitionMath.computeInteractiveDrag(
            dragDeltaPx = Offset(360f, 180f),
            viewportWidthPx = viewport.width,
            viewportHeightPx = viewport.height,
        )
        assertTrue("Expected card shrink in [0.48, 0.95], got ${drag.progress}", drag.progress in 0.48f..0.95f)
        assertTrue("Expected positive rightward follow", drag.offsetPx.x > 200f)
        assertTrue("Expected positive downward follow", drag.offsetPx.y > 100f)

        val dragFrame = JellyZoomTransitionMath.computeFrame(
            rawProgress = drag.progress,
            offsetPx = drag.offsetPx,
            phase = JellyZoomPhase.DRAGGING,
            sourceArtworkRect = sourceTile,
            fullViewportRect = viewport,
            targetHeroArtworkRect = heroArtwork,
            sourceCornerDp = 12f,
            screenCornerRadiusPx = 108f,
            densityPxPerDp = density,
        )
        assertTrue("Dragged card shifts right of center", dragFrame.containerRect.center.x > viewport.center.x + 200f)
        assertTrue("Dragged card has rounded corners", dragFrame.containerCornerRadiusPx > 20f)
        assertEquals(1f, dragFrame.detailContentAlpha, 0.001f)
    }

    @Test
    fun `fling away velocity causes initial overshoot in fling direction then accelerates back to zero with zero tail bounce`() {
        val trajectory = JellyPhysics.simulateSpringTrajectory(
            start = 320f,
            target = 0f,
            profile = JellyZoomTransitionMath.FlingReturnOffsetProfile,
            initialVelocity = 4200f,
            durationSeconds = 0.60f,
            fps = 120,
        )
        val peak = trajectory.maxOrNull() ?: 0f
        val trough = trajectory.minOrNull() ?: 0f
        assertTrue("Rightward fling must carry card further right before snapping back (peak=$peak)", peak > 350f)
        assertTrue("Fling return must not bounce past source slot with tail wobble (min=$trough)", trough >= -2.5f)
        val finalValue = trajectory.last()
        assertTrue("Spring must converge promptly back to source slot (final=$finalValue)", kotlin.math.abs(finalValue) < 2.5f)
    }

    @Test
    fun `close spring settles smoothly to sub-pixel threshold with zero negative tail overshoot jitter`() {
        assertEquals(1.20f, JellyZoomTransitionMath.CloseProfile.dampingRatio, 1e-5f)
        assertEquals(327f, JellyZoomTransitionMath.CloseProfile.stiffness, 1e-3f)

        val trajectory = JellyPhysics.simulateSpringTrajectory(
            start = 1f,
            target = 0f,
            profile = JellyZoomTransitionMath.CloseProfile,
            initialVelocity = 0f,
            durationSeconds = 0.85f,
            fps = 120,
        )
        val minVal = trajectory.minOrNull() ?: 0f
        assertTrue("CloseProfile must not bounce below 0 (min=$minVal)", minVal >= -0.0005f)
        assertTrue(
            "CloseProfile must cross sub-pixel settle threshold within 0.85s (final=${trajectory.last()})",
            trajectory.last() <= JellyZoomTransitionMath.CLOSE_SETTLE_PROGRESS,
        )
    }

    @Test
    fun `open spring matches locked overdamped profile and drives subtle liquid portal zoom settling to 1`() {
        assertEquals(1.20f, JellyZoomTransitionMath.OpenProfile.dampingRatio, 1e-5f)
        assertEquals(759f, JellyZoomTransitionMath.OpenProfile.stiffness, 1e-3f)

        val trajectory = JellyPhysics.simulateSpringTrajectory(
            start = 0f,
            target = 1f,
            profile = JellyZoomTransitionMath.OpenProfile,
            initialVelocity = 0f,
            durationSeconds = 0.60f,
            fps = 120,
        )
        val idx120ms = (0.12f * 120f).toInt().coerceAtMost(trajectory.lastIndex)
        val idx365ms = (0.365f * 120f).toInt().coerceAtMost(trajectory.lastIndex)
        val maxVal = trajectory.maxOrNull() ?: 0f
        assertTrue("Overdamped OpenProfile must not overshoot 1 (max=$maxVal)", maxVal <= 1.001f)
        assertTrue(
            "OpenProfile should follow crisp overdamped cadence at 120ms (at120=${trajectory[idx120ms]})",
            trajectory[idx120ms] in 0.65f..0.86f,
        )
        assertTrue(
            "OpenProfile should reach >= 0.98 by 365ms (at365=${trajectory[idx365ms]})",
            trajectory[idx365ms] >= 0.98f,
        )
        val midOpen = JellyZoomTransitionMath.computeFrame(
            rawProgress = 0.25f,
            offsetPx = Offset.Zero,
            phase = JellyZoomPhase.OPENING,
            sourceArtworkRect = sourceTile,
            fullViewportRect = viewport,
            targetHeroArtworkRect = heroArtwork,
            sourceCornerDp = 12f,
            screenCornerRadiusPx = 108f,
            densityPxPerDp = density,
        )
        assertTrue("Mid-open frame should apply subtle liquid portal zoom > 1f", midOpen.contentZoom in 1.001f..1.04f)
        // Near p=0.10, container height should stay close to square cover (no dangling blank slab)
        val earlyOpen = JellyZoomTransitionMath.computeFrame(
            rawProgress = 0.10f,
            offsetPx = Offset.Zero,
            phase = JellyZoomPhase.OPENING,
            sourceArtworkRect = sourceTile,
            fullViewportRect = viewport,
            targetHeroArtworkRect = heroArtwork,
            sourceCornerDp = 12f,
            screenCornerRadiusPx = 108f,
            densityPxPerDp = density,
        )
        assertTrue(
            "Early open height should hug artwork closely (containerH=${earlyOpen.containerRect.height}, artH=${earlyOpen.artworkRect.height})",
            earlyOpen.containerRect.height - earlyOpen.artworkRect.height < 140f,
        )

        val settled = JellyZoomTransitionMath.computeFrame(
            rawProgress = 1f,
            offsetPx = Offset.Zero,
            phase = JellyZoomPhase.SETTLED,
            sourceArtworkRect = sourceTile,
            fullViewportRect = viewport,
            targetHeroArtworkRect = heroArtwork,
            sourceCornerDp = 12f,
            screenCornerRadiusPx = 108f,
            densityPxPerDp = density,
            settledHandoffLatched = true,
        )
        assertEquals(1f, settled.contentZoom, 0.0001f)
    }

    @Test
    fun `mid-flight open to close reversal preserves exact C0 container and artwork continuity`() {
        for (p in listOf(0.15f, 0.35f, 0.55f, 0.80f)) {
            val openFrame = JellyZoomTransitionMath.computeFrame(
                rawProgress = p,
                offsetPx = Offset.Zero,
                phase = JellyZoomPhase.OPENING,
                sourceArtworkRect = sourceTile,
                fullViewportRect = viewport,
                targetHeroArtworkRect = heroArtwork,
                sourceCornerDp = 12f,
                screenCornerRadiusPx = 108f,
                densityPxPerDp = density,
            )
            val closeFrame = JellyZoomTransitionMath.computeFrame(
                rawProgress = p,
                offsetPx = Offset.Zero,
                phase = JellyZoomPhase.CLOSING,
                sourceArtworkRect = sourceTile,
                fullViewportRect = viewport,
                targetHeroArtworkRect = heroArtwork,
                sourceCornerDp = 12f,
                screenCornerRadiusPx = 108f,
                densityPxPerDp = density,
                closingFromMidOpen = true,
            )
            assertEquals("Container left jump at p=$p", openFrame.containerRect.left, closeFrame.containerRect.left, 0.5f)
            assertEquals("Container top jump at p=$p", openFrame.containerRect.top, closeFrame.containerRect.top, 0.5f)
            assertEquals("Container width jump at p=$p", openFrame.containerRect.width, closeFrame.containerRect.width, 0.5f)
            assertEquals("Container height jump at p=$p", openFrame.containerRect.height, closeFrame.containerRect.height, 0.5f)
            assertEquals("Corner jump at p=$p", openFrame.containerCornerRadiusPx, closeFrame.containerCornerRadiusPx, 0.5f)
            assertEquals("Artwork left jump at p=$p", openFrame.artworkRect.left, closeFrame.artworkRect.left, 0.01f)
            assertEquals("Artwork top jump at p=$p", openFrame.artworkRect.top, closeFrame.artworkRect.top, 0.01f)
            assertEquals("Artwork width jump at p=$p", openFrame.artworkRect.width, closeFrame.artworkRect.width, 0.01f)
            assertEquals("Artwork height jump at p=$p", openFrame.artworkRect.height, closeFrame.artworkRect.height, 0.01f)
            assertEquals("Artwork corner jump at p=$p", openFrame.artworkCornerDp, closeFrame.artworkCornerDp, 0.01f)
        }
    }

    @Test
    fun `close visual settle and touch unblock invariants behave consistently`() {
        assertFalse(JellyZoomTransitionMath.isCloseVisuallySettled(0.05f, Offset.Zero))
        assertFalse(JellyZoomTransitionMath.isCloseVisuallySettled(0.005f, Offset.Zero))
        assertFalse(JellyZoomTransitionMath.isCloseVisuallySettled(0.001f, Offset.Zero))
        assertFalse(JellyZoomTransitionMath.isCloseVisuallySettled(0.0005f, Offset(1.5f, 0f)))
        assertTrue(JellyZoomTransitionMath.isCloseVisuallySettled(0.0005f, Offset(0.4f, 0.4f)))
        assertTrue(JellyZoomTransitionMath.shouldBlockUnderlyingTouches(JellyZoomPhase.CLOSING, 0.10f, Offset.Zero))
        assertFalse(JellyZoomTransitionMath.shouldBlockUnderlyingTouches(JellyZoomPhase.CLOSING, 0.02f, Offset(1f, 1f)))
        assertFalse(JellyZoomTransitionMath.shouldBlockUnderlyingTouches(JellyZoomPhase.SETTLED, 1f, Offset.Zero))
    }

    @Test
    fun `dismiss decision accepts downward or sideways drag or fast fling and rejects pure upward flick`() {
        // Horizontal drag exceeding 120dp default threshold commits at low velocity
        assertTrue(
            JellyZoomTransitionMath.shouldCommitDismiss(
                dragDeltaPx = Offset(400f, 40f),
                velocityPxPerSec = Offset(200f, 0f),
                densityPxPerDp = density,
            ),
        )
        // Fast downward flick commits even at short distance
        assertTrue(
            JellyZoomTransitionMath.shouldCommitDismiss(
                dragDeltaPx = Offset(20f, 60f),
                velocityPxPerSec = Offset(0f, 2000f),
                densityPxPerDp = density,
            ),
        )
        // Short low-velocity drag rebounds
        assertFalse(
            JellyZoomTransitionMath.shouldCommitDismiss(
                dragDeltaPx = Offset(20f, 30f),
                velocityPxPerSec = Offset(100f, 100f),
                densityPxPerDp = density,
            ),
        )
        // Pure upward flick rejects dismiss
        assertFalse(
            JellyZoomTransitionMath.shouldCommitDismiss(
                dragDeltaPx = Offset(10f, -60f),
                velocityPxPerSec = Offset(0f, -2400f),
                densityPxPerDp = density,
            ),
        )

        // Issue 5a: S24+ (1080x2340 @ 2.8125 px/dp) zero-velocity hold releases must rebound at 11% and 24% height
        val s24W = 1080f
        val s24H = 2340f
        val s24Density = 2.8125f
        assertFalse(
            "11% screen-height hold (0.24->0.35) must rebound at zero velocity",
            JellyZoomTransitionMath.shouldCommitDismiss(
                dragDeltaPx = Offset(0f, 257f),
                velocityPxPerSec = Offset.Zero,
                densityPxPerDp = s24Density,
                viewportWidthPx = s24W,
                viewportHeightPx = s24H,
            ),
        )
        assertFalse(
            "24% screen-height hold (0.24->0.48) must rebound at zero velocity",
            JellyZoomTransitionMath.shouldCommitDismiss(
                dragDeltaPx = Offset(0f, 561f),
                velocityPxPerSec = Offset.Zero,
                densityPxPerDp = s24Density,
                viewportWidthPx = s24W,
                viewportHeightPx = s24H,
            ),
        )
        assertTrue(
            ">= 28% screen-height vertical drag must commit dismiss at zero velocity",
            JellyZoomTransitionMath.shouldCommitDismiss(
                dragDeltaPx = Offset(0f, 660f),
                velocityPxPerSec = Offset.Zero,
                densityPxPerDp = s24Density,
                viewportWidthPx = s24W,
                viewportHeightPx = s24H,
            ),
        )
        assertTrue(
            ">= 34% screen-width horizontal drag must commit dismiss at zero velocity",
            JellyZoomTransitionMath.shouldCommitDismiss(
                dragDeltaPx = Offset(370f, 0f),
                velocityPxPerSec = Offset.Zero,
                densityPxPerDp = s24Density,
                viewportWidthPx = s24W,
                viewportHeightPx = s24H,
            ),
        )
        assertTrue(
            "Fast flick dismisses effortlessly even at short 11% distance",
            JellyZoomTransitionMath.shouldCommitDismiss(
                dragDeltaPx = Offset(0f, 257f),
                velocityPxPerSec = Offset(0f, 1500f),
                densityPxPerDp = s24Density,
                viewportWidthPx = s24W,
                viewportHeightPx = s24H,
            ),
        )
    }

    @Test
    fun `fractional non-integer source rect never throws 1-ULP coerceIn exception across full sweep`() {
        val oddSource = Rect(54.0263f, 1088.3334f, 520.02625f, 1554.3333f)
        for (phase in JellyZoomPhase.entries) {
            for (step in -10..510) {
                val p = step / 500f
                val frame = JellyZoomTransitionMath.computeFrame(
                    rawProgress = p,
                    offsetPx = Offset(0.0001f, -0.0001f),
                    phase = phase,
                    sourceArtworkRect = oddSource,
                    fullViewportRect = viewport,
                    targetHeroArtworkRect = heroArtwork,
                    sourceCornerDp = 12f,
                    screenCornerRadiusPx = 108f,
                    densityPxPerDp = density,
                )
                assertTrue(frame.artworkRect.left.isFinite())
                assertTrue(frame.artworkRect.top.isFinite())
            }
        }
    }

    @Test
    fun `drag release into CLOSING or CANCELING preserves exact C0 container, artwork, corner, and alpha continuity`() {
        val testDrags = listOf(
            Offset(320f, 180f),
            Offset(-240f, 260f),
            Offset(0f, 420f),
            Offset(480f, 360f),
            Offset(70f, 35f),
            Offset(20f, 15f),
        )
        for (delta in testDrags) {
            val drag = JellyZoomTransitionMath.computeInteractiveDrag(
                dragDeltaPx = delta,
                viewportWidthPx = viewport.width,
                viewportHeightPx = viewport.height,
            )
            val dragFrame = JellyZoomTransitionMath.computeFrame(
                rawProgress = drag.progress,
                offsetPx = drag.offsetPx,
                phase = JellyZoomPhase.DRAGGING,
                sourceArtworkRect = sourceTile,
                fullViewportRect = viewport,
                targetHeroArtworkRect = heroArtwork,
                sourceCornerDp = 12f,
                screenCornerRadiusPx = 108f,
                densityPxPerDp = density,
            )

            // 1. Release into DISMISS (CLOSING with captured closingOriginRect & rebased offset)
            val rebasedOffset = dragFrame.containerRect.center - sourceTile.center
            val dismissFrame0 = JellyZoomTransitionMath.computeFrame(
                rawProgress = 1f,
                offsetPx = rebasedOffset,
                phase = JellyZoomPhase.CLOSING,
                sourceArtworkRect = sourceTile,
                fullViewportRect = viewport,
                targetHeroArtworkRect = heroArtwork,
                sourceCornerDp = 12f,
                screenCornerRadiusPx = 108f,
                densityPxPerDp = density,
                closingOriginRect = dragFrame.containerRect,
                closingOriginCornerPx = dragFrame.containerCornerRadiusPx,
            )
            assertEquals("Dismiss C0 left jump for $delta", dragFrame.containerRect.left, dismissFrame0.containerRect.left, 0.5f)
            assertEquals("Dismiss C0 top jump for $delta", dragFrame.containerRect.top, dismissFrame0.containerRect.top, 0.5f)
            assertEquals("Dismiss C0 right jump for $delta", dragFrame.containerRect.right, dismissFrame0.containerRect.right, 0.5f)
            assertEquals("Dismiss C0 bottom jump for $delta", dragFrame.containerRect.bottom, dismissFrame0.containerRect.bottom, 0.5f)
            assertEquals("Dismiss C0 artwork top jump for $delta", dragFrame.artworkRect.top, dismissFrame0.artworkRect.top, 0.5f)
            assertEquals("Dismiss C0 artwork width jump for $delta", dragFrame.artworkRect.width, dismissFrame0.artworkRect.width, 0.5f)
            assertEquals("Dismiss C0 corner jump for $delta", dragFrame.containerCornerRadiusPx, dismissFrame0.containerCornerRadiusPx, 0.5f)
            assertEquals("Dismiss C0 content alpha jump for $delta", dragFrame.detailContentAlpha, dismissFrame0.detailContentAlpha, 0.001f)
            assertEquals("Dismiss C0 backdrop scrim flash for $delta", dragFrame.backdropScrimAlpha, dismissFrame0.backdropScrimAlpha, 0.001f)
            assertEquals("Dismiss C0 top chrome alpha jump for $delta", dragFrame.topChromeAlpha, dismissFrame0.topChromeAlpha, 0.001f)

            // Final landing at p=0, offset=0 must match sourceTile exactly
            val dismissFinal = JellyZoomTransitionMath.computeFrame(
                rawProgress = 0f,
                offsetPx = Offset.Zero,
                phase = JellyZoomPhase.CLOSING,
                sourceArtworkRect = sourceTile,
                fullViewportRect = viewport,
                targetHeroArtworkRect = heroArtwork,
                sourceCornerDp = 12f,
                screenCornerRadiusPx = 108f,
                densityPxPerDp = density,
                closingOriginRect = dragFrame.containerRect,
                closingOriginCornerPx = dragFrame.containerCornerRadiusPx,
            )
            assertEquals(sourceTile.left, dismissFinal.containerRect.left, 0.5f)
            assertEquals(sourceTile.top, dismissFinal.containerRect.top, 0.5f)
            assertEquals(sourceTile.width, dismissFinal.containerRect.width, 0.5f)
            assertEquals(sourceTile.height, dismissFinal.containerRect.height, 0.5f)
            assertEquals(sourceTile.width, dismissFinal.artworkRect.width, 0.5f)
            assertEquals(sourceTile.height, dismissFinal.artworkRect.height, 0.5f)
            assertEquals(0f, dismissFinal.backdropScrimAlpha, 0.001f)
            assertEquals(0f, dismissFinal.topChromeAlpha, 0.001f)

            // 2. Release into CANCEL (CANCELING phase) must preserve exact 0px continuity too
            val cancelFrame0 = JellyZoomTransitionMath.computeFrame(
                rawProgress = drag.progress,
                offsetPx = drag.offsetPx,
                phase = JellyZoomPhase.CANCELING,
                sourceArtworkRect = sourceTile,
                fullViewportRect = viewport,
                targetHeroArtworkRect = heroArtwork,
                sourceCornerDp = 12f,
                screenCornerRadiusPx = 108f,
                densityPxPerDp = density,
            )
            assertEquals("Cancel C0 left jump for $delta", dragFrame.containerRect.left, cancelFrame0.containerRect.left, 0.5f)
            assertEquals("Cancel C0 top jump for $delta", dragFrame.containerRect.top, cancelFrame0.containerRect.top, 0.5f)
            assertEquals("Cancel C0 width jump for $delta", dragFrame.containerRect.width, cancelFrame0.containerRect.width, 0.5f)
            assertEquals("Cancel C0 height jump for $delta", dragFrame.containerRect.height, cancelFrame0.containerRect.height, 0.5f)
            assertEquals("Cancel C0 corner jump for $delta", dragFrame.containerCornerRadiusPx, cancelFrame0.containerCornerRadiusPx, 0.5f)
        }
    }

    @Test
    fun `rectangular HeroAlbumCard source fills full source rect at p=0 and morphs cleanly to 1-to-1 hero artwork`() {
        val heroCardSource = Rect(60f, 540f, 60f + 816f, 540f + 960f)
        val frame0 = JellyZoomTransitionMath.computeFrame(
            rawProgress = 0f,
            offsetPx = Offset.Zero,
            phase = JellyZoomPhase.OPENING,
            sourceArtworkRect = heroCardSource,
            fullViewportRect = viewport,
            targetHeroArtworkRect = heroArtwork,
            sourceCornerDp = 16f,
            screenCornerRadiusPx = 108f,
            densityPxPerDp = density,
        )
        assertEquals(heroCardSource.width, frame0.artworkRect.width, 0.5f)
        assertEquals(heroCardSource.height, frame0.artworkRect.height, 0.5f)

        val frame1 = JellyZoomTransitionMath.computeFrame(
            rawProgress = 1f,
            offsetPx = Offset.Zero,
            phase = JellyZoomPhase.SETTLED,
            sourceArtworkRect = heroCardSource,
            fullViewportRect = viewport,
            targetHeroArtworkRect = heroArtwork,
            sourceCornerDp = 16f,
            screenCornerRadiusPx = 108f,
            densityPxPerDp = density,
            settledHandoffLatched = true,
        )
        assertEquals(heroArtwork.width, frame1.artworkRect.width, 0.5f)
        assertEquals(heroArtwork.height, frame1.artworkRect.height, 0.5f)
    }

    @Test
    fun `partially offscreen square album cover stays 1-to-1 un-squished on left right top and bottom edges`() {
        val offscreenCases = listOf(
            // Left-edge offscreen (Horizontal LazyRow, matches bug report video)
            Pair(Rect(-240f, 700f, 228f, 1168f), Rect(0f, 700f, 228f, 1168f)),
            // Right-edge offscreen (Horizontal LazyRow)
            Pair(Rect(880f, 700f, 1348f, 1168f), Rect(880f, 700f, 1080f, 1168f)),
            // Top-edge offscreen (Vertical LazyColumn)
            Pair(Rect(60f, -180f, 528f, 288f), Rect(60f, 0f, 528f, 288f)),
            // Bottom-edge offscreen (Vertical LazyColumn)
            Pair(Rect(60f, 2140f, 528f, 2608f), Rect(60f, 2140f, 528f, 2400f)),
        )
        for ((unclippedSource, visibleSlice) in offscreenCases) {
            // Screen-edge clipping needs no interior viewport clip (host clipToBounds handles screen edges)
            assertEquals(
                null,
                JellyZoomTransitionMath.resolveSourceViewportClipRect(
                    sourceArtworkRect = unclippedSource,
                    sourceVisibleRect = visibleSlice,
                    fullViewportRect = viewport,
                ),
            )
            for (phase in listOf(JellyZoomPhase.OPENING, JellyZoomPhase.CLOSING)) {
                for (step in 0..50) {
                    val p = step / 50f
                    val frame = JellyZoomTransitionMath.computeFrame(
                        rawProgress = p,
                        offsetPx = Offset.Zero,
                        phase = phase,
                        sourceArtworkRect = unclippedSource,
                        fullViewportRect = viewport,
                        targetHeroArtworkRect = heroArtwork,
                        sourceCornerDp = 10f,
                        screenCornerRadiusPx = 108f,
                        densityPxPerDp = density,
                        sourceVisibleRect = visibleSlice,
                    )
                    assertEquals(
                        "Offscreen square cover must never squish at p=$p phase=$phase source=$unclippedSource",
                        frame.artworkRect.width,
                        frame.artworkRect.height,
                        0.5f,
                    )
                    if (step == 0) {
                        assertEquals(unclippedSource.left, frame.artworkRect.left, 0.5f)
                        assertEquals(unclippedSource.top, frame.artworkRect.top, 0.5f)
                        assertEquals(unclippedSource.width, frame.artworkRect.width, 0.5f)
                        assertEquals(unclippedSource.height, frame.artworkRect.height, 0.5f)
                    }
                }
            }
        }
    }

    @Test
    fun `interior container top clip (e_g_ Library grid below pinned top bar) smoothly clips near p=0 and releases cleanly`() {
        val unclippedTile = Rect(60f, 120f, 500f, 560f)
        val clippedUnderTopBar = Rect(60f, 264f, 500f, 560f)

        val resolvedClip = JellyZoomTransitionMath.resolveSourceViewportClipRect(
            sourceArtworkRect = unclippedTile,
            sourceVisibleRect = clippedUnderTopBar,
            fullViewportRect = viewport,
        )
        assertTrue("Expected interior clip rect below pinned top bar", resolvedClip != null)
        assertEquals(0f, resolvedClip!!.left, 0.5f)
        assertEquals(264f, resolvedClip.top, 0.5f)
        assertEquals(viewport.right, resolvedClip.right, 0.5f)
        assertEquals(viewport.bottom, resolvedClip.bottom, 0.5f)

        val frameAtZero = JellyZoomTransitionMath.computeFrame(
            rawProgress = 0f,
            offsetPx = Offset.Zero,
            phase = JellyZoomPhase.CLOSING,
            sourceArtworkRect = unclippedTile,
            fullViewportRect = viewport,
            targetHeroArtworkRect = heroArtwork,
            sourceCornerDp = 10f,
            screenCornerRadiusPx = 108f,
            densityPxPerDp = density,
            sourceVisibleRect = clippedUnderTopBar,
        )
        assertEquals(unclippedTile.width, frameAtZero.artworkRect.width, 0.5f)
        assertEquals(unclippedTile.height, frameAtZero.artworkRect.height, 0.5f)
        assertEquals(264f, frameAtZero.viewportClipRect!!.top, 0.5f)

        val frameMidClip = JellyZoomTransitionMath.computeFrame(
            rawProgress = 0.16f,
            offsetPx = Offset.Zero,
            phase = JellyZoomPhase.CLOSING,
            sourceArtworkRect = unclippedTile,
            fullViewportRect = viewport,
            targetHeroArtworkRect = heroArtwork,
            sourceCornerDp = 10f,
            screenCornerRadiusPx = 108f,
            densityPxPerDp = density,
            sourceVisibleRect = clippedUnderTopBar,
        )
        assertTrue(
            "Viewport clip top should interpolate smoothly between 0 and 264 (got ${frameMidClip.viewportClipRect?.top})",
            frameMidClip.viewportClipRect != null && frameMidClip.viewportClipRect!!.top in 50f..220f,
        )

        val frameReleased = JellyZoomTransitionMath.computeFrame(
            rawProgress = 0.40f,
            offsetPx = Offset.Zero,
            phase = JellyZoomPhase.CLOSING,
            sourceArtworkRect = unclippedTile,
            fullViewportRect = viewport,
            targetHeroArtworkRect = heroArtwork,
            sourceCornerDp = 10f,
            screenCornerRadiusPx = 108f,
            densityPxPerDp = density,
            sourceVisibleRect = clippedUnderTopBar,
        )
        assertEquals(null, frameReleased.viewportClipRect)

        // Mid-flight open -> close reversal must match viewportClipRect continuously
        val openMid = JellyZoomTransitionMath.computeFrame(
            rawProgress = 0.16f,
            offsetPx = Offset.Zero,
            phase = JellyZoomPhase.OPENING,
            sourceArtworkRect = unclippedTile,
            fullViewportRect = viewport,
            targetHeroArtworkRect = heroArtwork,
            sourceCornerDp = 10f,
            screenCornerRadiusPx = 108f,
            densityPxPerDp = density,
            sourceVisibleRect = clippedUnderTopBar,
        )
        assertEquals(openMid.viewportClipRect!!.top, frameMidClip.viewportClipRect!!.top, 0.01f)
    }

    @Test
    fun `top-row mid-row and bottom-row cards expand with strictly monotonic container edges and no blank close slab`() {
        val candidateTiles = listOf(
            Rect(540f, 0f, 880f, 340f),       // Top-row card behind pinned top bar (依旧bug.mp4)
            Rect(60f, 220f, 400f, 560f),      // Upper-half card
            Rect(360f, 1030f, 700f, 1370f),   // Center card
            Rect(60f, 1980f, 400f, 2320f),    // Bottom-row card
        )
        for (tile in candidateTiles) {
            var prevTop = tile.top
            var prevBottom = tile.bottom
            var prevLeft = tile.left
            var prevRight = tile.right
            for (step in 1..100) {
                val p = step / 100f
                val frame = JellyZoomTransitionMath.computeFrame(
                    rawProgress = p,
                    offsetPx = Offset.Zero,
                    phase = JellyZoomPhase.OPENING,
                    sourceArtworkRect = tile,
                    fullViewportRect = viewport,
                    targetHeroArtworkRect = heroArtwork,
                    sourceCornerDp = 12f,
                    screenCornerRadiusPx = 108f,
                    densityPxPerDp = density,
                )
                assertTrue(
                    "containerRect.top must decrease monotonically (no downward dip) for $tile at p=$p: ${frame.containerRect.top} > $prevTop",
                    frame.containerRect.top <= prevTop + 0.05f,
                )
                assertTrue(
                    "containerRect.bottom must increase monotonically for $tile at p=$p: ${frame.containerRect.bottom} < $prevBottom",
                    frame.containerRect.bottom >= prevBottom - 0.05f,
                )
                assertTrue(
                    "containerRect.left must decrease monotonically for $tile at p=$p",
                    frame.containerRect.left <= prevLeft + 0.05f,
                )
                assertTrue(
                    "containerRect.right must increase monotonically for $tile at p=$p",
                    frame.containerRect.right >= prevRight - 0.05f,
                )
                prevTop = frame.containerRect.top
                prevBottom = frame.containerRect.bottom
                prevLeft = frame.containerRect.left
                prevRight = frame.containerRect.right
            }
        }

        // On normal close, container hugs artwork tightly before dissolving final backing seam
        val closeLow = JellyZoomTransitionMath.computeFrame(
            rawProgress = 0.04f,
            offsetPx = Offset.Zero,
            phase = JellyZoomPhase.CLOSING,
            sourceArtworkRect = sourceTile,
            fullViewportRect = viewport,
            targetHeroArtworkRect = heroArtwork,
            sourceCornerDp = 12f,
            screenCornerRadiusPx = 108f,
            densityPxPerDp = density,
        )
        assertEquals(0f, closeLow.detailContentAlpha, 0.001f)
        assertEquals("Backing dissolved cleanly by p=0.04", 0f, closeLow.cardBackgroundAlpha, 0.001f)
        assertTrue(
            "Container shell is flush with artwork at p=0.04 (gapB=${closeLow.containerRect.bottom - closeLow.artworkRect.bottom})",
            closeLow.containerRect.bottom - closeLow.artworkRect.bottom < 1.5f,
        )

        val dragDismissLow = JellyZoomTransitionMath.computeFrame(
            rawProgress = 0.14f,
            offsetPx = Offset(30f, 30f),
            phase = JellyZoomPhase.CLOSING,
            sourceArtworkRect = sourceTile,
            fullViewportRect = viewport,
            targetHeroArtworkRect = heroArtwork,
            sourceCornerDp = 12f,
            screenCornerRadiusPx = 108f,
            densityPxPerDp = density,
            closingOriginRect = Rect(120f, 200f, 840f, 1800f),
            closingOriginCornerPx = 96f,
        )
        assertEquals(0f, dragDismissLow.detailContentAlpha, 0.001f)
        assertEquals("No empty dark slab on drag-dismiss when detail content has faded", 0f, dragDismissLow.cardBackgroundAlpha, 0.001f)
    }

    @Test
    fun `artworkRect moves strictly monotonically across p in 0 to 1 for both OPENING and CLOSING across all card positions and portrait HeroAlbumCard`() {
        val emulatorHero = Rect(175f, 330f, 906f, 1061f)
        val cases = listOf(
            "top-row" to Rect(540f, 0f, 880f, 340f),
            "upper-half (GUTS 407->330)" to Rect(541f, 407f, 991f, 857f),
            "mid-row" to Rect(360f, 1030f, 700f, 1370f),
            "lower-half (1562->330)" to Rect(541f, 1562f, 991f, 2012f),
            "bottom-row" to Rect(60f, 1980f, 400f, 2320f),
            "partially-top-clipped" to Rect(60f, -120f, 510f, 330f),
            "portrait-HeroAlbumCard (714x840)" to Rect(53f, 600f, 767f, 1440f),
        )
        fun assertMonotonicDirection(
            label: String,
            start: Float,
            end: Float,
            prev: Float,
            curr: Float,
        ) {
            val eps = 0.01f
            when {
                end > start + eps -> assertTrue("$label reversed downward: $prev -> $curr (start=$start, end=$end)", curr >= prev - eps)
                end < start - eps -> assertTrue("$label reversed upward: $prev -> $curr (start=$start, end=$end)", curr <= prev + eps)
                else -> assertEquals("$label drifted from constant", start, curr, 0.05f)
            }
        }

        for ((name, src) in cases) {
            val isOnScreen = src.left >= viewport.left && src.right <= viewport.right &&
                src.top >= viewport.top && src.bottom <= viewport.bottom
            for (phase in listOf(JellyZoomPhase.OPENING, JellyZoomPhase.CLOSING)) {
                var prevArt: Rect? = null
                for (step in 0..100) {
                    val p = step / 100f
                    val frame = JellyZoomTransitionMath.computeFrame(
                        rawProgress = p,
                        offsetPx = Offset.Zero,
                        phase = phase,
                        sourceArtworkRect = src,
                        fullViewportRect = viewport,
                        targetHeroArtworkRect = emulatorHero,
                        sourceCornerDp = if (src.height > src.width) 16f else 12f,
                        screenCornerRadiusPx = 108f,
                        densityPxPerDp = 2.625f,
                    )
                    val a = frame.artworkRect
                    if (isOnScreen) {
                        assertTrue("$name $phase p=$p art.left inside container", a.left >= frame.containerRect.left - 0.5f)
                        assertTrue("$name $phase p=$p art.right inside container", a.right <= frame.containerRect.right + 0.5f)
                    }
                    assertTrue("$name $phase p=$p art.top inside container", a.top >= frame.containerRect.top - 0.5f)
                    assertTrue("$name $phase p=$p art.bottom inside container", a.bottom <= frame.containerRect.bottom + 0.5f)

                    prevArt?.let { prev ->
                        assertMonotonicDirection("$name $phase p=$p left", src.left, emulatorHero.left, prev.left, a.left)
                        assertMonotonicDirection("$name $phase p=$p top", src.top, emulatorHero.top, prev.top, a.top)
                        assertMonotonicDirection("$name $phase p=$p right", src.right, emulatorHero.right, prev.right, a.right)
                        assertMonotonicDirection("$name $phase p=$p bottom", src.bottom, emulatorHero.bottom, prev.bottom, a.bottom)
                        assertMonotonicDirection("$name $phase p=$p width", src.width, emulatorHero.width, prev.width, a.width)
                        assertMonotonicDirection("$name $phase p=$p height", src.height, emulatorHero.height, prev.height, a.height)
                        assertMonotonicDirection("$name $phase p=$p centerX", src.center.x, emulatorHero.center.x, prev.center.x, a.center.x)
                        assertMonotonicDirection("$name $phase p=$p centerY", src.center.y, emulatorHero.center.y, prev.center.y, a.center.y)
                    }
                    prevArt = a
                }
            }

            // Spring overshoot above p = 1f must clamp artworkRect cleanly to targetHeroArtworkRect
            val overshootFrame = JellyZoomTransitionMath.computeFrame(
                rawProgress = 1.03f,
                offsetPx = Offset.Zero,
                phase = JellyZoomPhase.OPENING,
                sourceArtworkRect = src,
                fullViewportRect = viewport,
                targetHeroArtworkRect = emulatorHero,
                sourceCornerDp = 12f,
                screenCornerRadiusPx = 108f,
                densityPxPerDp = 2.625f,
            )
            assertEquals("$name overshoot left", emulatorHero.left, overshootFrame.artworkRect.left, 0.05f)
            assertEquals("$name overshoot top", emulatorHero.top, overshootFrame.artworkRect.top, 0.05f)
            assertEquals("$name overshoot width", emulatorHero.width, overshootFrame.artworkRect.width, 0.05f)
            assertEquals("$name overshoot height", emulatorHero.height, overshootFrame.artworkRect.height, 0.05f)
        }
    }

    @Test
    fun `closingFromScrolledHero keeps scrolled detail screen intact at p=1 and smoothly cross-fades into source tile`() {
        val portraitSource = Rect(53f, 600f, 767f, 1440f)
        val portraitAspect = portraitSource.height / portraitSource.width

        for ((label, src) in listOf("square" to sourceTile, "portrait" to portraitSource)) {
            val frameAt1 = JellyZoomTransitionMath.computeFrame(
                rawProgress = 1f,
                offsetPx = Offset.Zero,
                phase = JellyZoomPhase.CLOSING,
                sourceArtworkRect = src,
                fullViewportRect = viewport,
                targetHeroArtworkRect = Rect(175f, -358f, 906f, 373f),
                sourceCornerDp = 16f,
                screenCornerRadiusPx = 108f,
                densityPxPerDp = density,
                closingFromScrolledHero = true,
            )
            assertTrue("$label p=1 must keep real scrolled hero visible", frameAt1.isHeroArtworkVisible)
            assertEquals("$label p=1 must hide floating cover (zero pop-in)", 0f, frameAt1.sharedArtworkAlpha, 0.001f)
            assertEquals("$label p=1 must hide source overlay", 0f, frameAt1.sourceOverlayAlpha, 0.001f)
            assertEquals("$label p=1 detail content stays fully opaque", 1f, frameAt1.detailContentAlpha, 0.001f)

            val frameMid = JellyZoomTransitionMath.computeFrame(
                rawProgress = 0.33f,
                offsetPx = Offset.Zero,
                phase = JellyZoomPhase.CLOSING,
                sourceArtworkRect = src,
                fullViewportRect = viewport,
                targetHeroArtworkRect = Rect(175f, -358f, 906f, 373f),
                sourceCornerDp = 16f,
                screenCornerRadiusPx = 108f,
                densityPxPerDp = density,
                closingFromScrolledHero = true,
            )
            assertTrue("$label p=0.33 sharedArtworkAlpha mid cross-fade", frameMid.sharedArtworkAlpha in 0.35f..0.65f)
            assertTrue("$label p=0.33 detailContentAlpha fading out", frameMid.detailContentAlpha in 0.40f..0.75f)
            if (label == "portrait") {
                assertEquals(
                    "Portrait scrolled-hero close preserves source aspect ratio",
                    portraitAspect,
                    frameMid.artworkRect.height / frameMid.artworkRect.width,
                    0.01f,
                )
            } else {
                assertEquals(
                    "Square scrolled-hero close stays 1:1",
                    frameMid.artworkRect.width,
                    frameMid.artworkRect.height,
                    0.5f,
                )
            }

            val frameAt012 = JellyZoomTransitionMath.computeFrame(
                rawProgress = 0.12f,
                offsetPx = Offset.Zero,
                phase = JellyZoomPhase.CLOSING,
                sourceArtworkRect = src,
                fullViewportRect = viewport,
                targetHeroArtworkRect = Rect(175f, -358f, 906f, 373f),
                sourceCornerDp = 16f,
                screenCornerRadiusPx = 108f,
                densityPxPerDp = density,
                closingFromScrolledHero = true,
            )
            assertEquals("$label p=0.12 detailContentAlpha == 0", 0f, frameAt012.detailContentAlpha, 0.001f)
            assertEquals("$label p=0.12 cardBackgroundAlpha == 0", 0f, frameAt012.cardBackgroundAlpha, 0.001f)
            assertEquals("$label p=0.12 sharedArtworkAlpha == 1", 1f, frameAt012.sharedArtworkAlpha, 0.001f)
            assertTrue("$label p=0.12 sourceOverlayAlpha smoothly fading back in", frameAt012.sourceOverlayAlpha in 0.25f..0.65f)

            val frameAt0 = JellyZoomTransitionMath.computeFrame(
                rawProgress = 0f,
                offsetPx = Offset.Zero,
                phase = JellyZoomPhase.CLOSING,
                sourceArtworkRect = src,
                fullViewportRect = viewport,
                targetHeroArtworkRect = Rect(175f, -358f, 906f, 373f),
                sourceCornerDp = 16f,
                screenCornerRadiusPx = 108f,
                densityPxPerDp = density,
                closingFromScrolledHero = true,
            )
            assertEquals(src.left, frameAt0.artworkRect.left, 0.5f)
            assertEquals(src.top, frameAt0.artworkRect.top, 0.5f)
            assertEquals(src.width, frameAt0.artworkRect.width, 0.5f)
            assertEquals(src.height, frameAt0.artworkRect.height, 0.5f)
            assertEquals(1f, frameAt0.sharedArtworkAlpha, 0.001f)
            assertEquals(1f, frameAt0.sourceOverlayAlpha, 0.001f)
        }
    }

    @Test
    fun `portrait HeroAlbumCard fades source overlay smoothly ramps backing opaque quickly and delays detail title fade`() {
        val portraitSource = Rect(53f, 600f, 767f, 1440f)
        val emulatorHero = Rect(175f, 330f, 906f, 1061f)

        val open0 = JellyZoomTransitionMath.computeFrame(
            rawProgress = 0f,
            offsetPx = Offset.Zero,
            phase = JellyZoomPhase.OPENING,
            sourceArtworkRect = portraitSource,
            fullViewportRect = viewport,
            targetHeroArtworkRect = emulatorHero,
            sourceCornerDp = 16f,
            screenCornerRadiusPx = 108f,
            densityPxPerDp = 2.625f,
        )
        assertEquals(1f, open0.sourceOverlayAlpha, 0.001f)
        assertEquals(0f, open0.cardBackgroundAlpha, 0.001f)

        val open016 = JellyZoomTransitionMath.computeFrame(
            rawProgress = 0.16f,
            offsetPx = Offset.Zero,
            phase = JellyZoomPhase.OPENING,
            sourceArtworkRect = portraitSource,
            fullViewportRect = viewport,
            targetHeroArtworkRect = emulatorHero,
            sourceCornerDp = 16f,
            screenCornerRadiusPx = 108f,
            densityPxPerDp = 2.625f,
        )
        assertEquals("Backing must be 100% opaque by p=0.16 to prevent header bleed-through", 1f, open016.cardBackgroundAlpha, 0.001f)
        assertEquals("Portrait detail content stays hidden at p=0.16 before cover clears title", 0f, open016.detailContentAlpha, 0.001f)
        assertTrue("Editorial overlay fades smoothly between 0 and 0.22", open016.sourceOverlayAlpha in 0.05f..0.40f)

        val open022 = JellyZoomTransitionMath.computeFrame(
            rawProgress = 0.22f,
            offsetPx = Offset.Zero,
            phase = JellyZoomPhase.OPENING,
            sourceArtworkRect = portraitSource,
            fullViewportRect = viewport,
            targetHeroArtworkRect = emulatorHero,
            sourceCornerDp = 16f,
            screenCornerRadiusPx = 108f,
            densityPxPerDp = 2.625f,
        )
        assertEquals("Editorial overlay fully dissolved by p=0.22", 0f, open022.sourceOverlayAlpha, 0.001f)

        val close026 = JellyZoomTransitionMath.computeFrame(
            rawProgress = 0.26f,
            offsetPx = Offset.Zero,
            phase = JellyZoomPhase.CLOSING,
            sourceArtworkRect = portraitSource,
            fullViewportRect = viewport,
            targetHeroArtworkRect = emulatorHero,
            sourceCornerDp = 16f,
            screenCornerRadiusPx = 108f,
            densityPxPerDp = 2.625f,
        )
        assertEquals("Closing backing stays 100% opaque down to p=0.26", 1f, close026.cardBackgroundAlpha, 0.001f)
    }

    @Test
    fun `normal settled close hugs artwork shell concentrically with zero trailing skirt, zero text overlap, and sub-pixel handoff`() {
        val emulatorHero = Rect(175f, 330f, 906f, 1061f)
        val cases = listOf(
            "square-recent" to Rect(54f, 1611f, 504f, 2061f),
            "portrait-hero" to Rect(53f, 600f, 767f, 1440f),
            "top-row" to Rect(540f, 0f, 880f, 340f),
        )
        for ((name, src) in cases) {
            val srcCornerDp = if (src.height > src.width) 16f else 10f
            for (step in 0..200) {
                val p = step / 200f
                val frame = JellyZoomTransitionMath.computeFrame(
                    rawProgress = p,
                    offsetPx = Offset.Zero,
                    phase = JellyZoomPhase.CLOSING,
                    sourceArtworkRect = src,
                    fullViewportRect = viewport,
                    targetHeroArtworkRect = emulatorHero,
                    sourceCornerDp = srcCornerDp,
                    screenCornerRadiusPx = 108f,
                    densityPxPerDp = 2.625f,
                )
                // 1. Zero double-text overlap: editorial overlay and detail text never coexist
                assertFalse(
                    "$name p=$p detailContentAlpha=${frame.detailContentAlpha} overlapped sourceOverlayAlpha=${frame.sourceOverlayAlpha}",
                    frame.detailContentAlpha > 0.001f && frame.sourceOverlayAlpha > 0.001f,
                )
                // 2. Concentric corner safety: outer corner radius never clips inner artwork corners
                val minMargin = minOf(
                    frame.artworkRect.left - frame.containerRect.left,
                    frame.artworkRect.top - frame.containerRect.top,
                    frame.containerRect.right - frame.artworkRect.right,
                    frame.containerRect.bottom - frame.artworkRect.bottom,
                )
                assertTrue("$name p=$p artwork must stay inside container (minMargin=$minMargin)", minMargin >= -0.05f)
                val artCornerPx = frame.artworkCornerDp * 2.625f
                assertTrue(
                    "$name p=$p outer corner ${frame.containerCornerRadiusPx} must stay concentric with artwork corner $artCornerPx (margin=$minMargin)",
                    frame.containerCornerRadiusPx <= artCornerPx + minMargin.coerceAtLeast(0f) * 2.5f + 0.5f,
                )
            }

            // 3. No ghostly trailing skirt during backing fade (p <= 0.12 -> shell tucked tightly behind cover)
            val frameAt012 = JellyZoomTransitionMath.computeFrame(
                rawProgress = 0.12f,
                offsetPx = Offset.Zero,
                phase = JellyZoomPhase.CLOSING,
                sourceArtworkRect = src,
                fullViewportRect = viewport,
                targetHeroArtworkRect = emulatorHero,
                sourceCornerDp = srcCornerDp,
                screenCornerRadiusPx = 108f,
                densityPxPerDp = 2.625f,
            )
            assertEquals("$name p=0.12 backing still solid before final seam dissolve", 1f, frameAt012.cardBackgroundAlpha, 0.001f)
            assertTrue(
                "$name p=0.12 bottom skirt must be < 10px (got ${frameAt012.containerRect.bottom - frameAt012.artworkRect.bottom})",
                frameAt012.containerRect.bottom - frameAt012.artworkRect.bottom < 10f,
            )
            assertTrue(
                "$name p=0.12 side skirt must be < 3px (got ${frameAt012.containerRect.width - frameAt012.artworkRect.width})",
                frameAt012.containerRect.width - frameAt012.artworkRect.width < 3f,
            )

            // 4. Sub-pixel handoff accuracy at CLOSE_SETTLE_PROGRESS
            val frameAtSettle = JellyZoomTransitionMath.computeFrame(
                rawProgress = JellyZoomTransitionMath.CLOSE_SETTLE_PROGRESS,
                offsetPx = Offset.Zero,
                phase = JellyZoomPhase.CLOSING,
                sourceArtworkRect = src,
                fullViewportRect = viewport,
                targetHeroArtworkRect = emulatorHero,
                sourceCornerDp = srcCornerDp,
                screenCornerRadiusPx = 108f,
                densityPxPerDp = 2.625f,
            )
            val maxEdgeError = maxOf(
                kotlin.math.abs(frameAtSettle.artworkRect.left - src.left),
                kotlin.math.abs(frameAtSettle.artworkRect.top - src.top),
                kotlin.math.abs(frameAtSettle.artworkRect.right - src.right),
                kotlin.math.abs(frameAtSettle.artworkRect.bottom - src.bottom),
            )
            assertTrue(
                "$name settle handoff must be sub-pixel (<0.75px), got ${maxEdgeError}px",
                maxEdgeError < 0.75f,
            )
            assertEquals("$name settle sourceOverlayAlpha fully landed", 1f, frameAtSettle.sourceOverlayAlpha, 0.001f)
            assertEquals("$name settle cardBackgroundAlpha fully cleared", 0f, frameAtSettle.cardBackgroundAlpha, 0.001f)
        }
    }

    @Test
    fun `reversingFromTightClose matches normal settled close frame-for-frame and lands cleanly at p=1`() {
        val emulatorHero = Rect(175f, 330f, 906f, 1061f)
        val cases = listOf(
            "square" to sourceTile,
            "portrait" to Rect(53f, 600f, 767f, 1440f),
        )
        for ((label, src) in cases) {
            val cornerDp = if (src.height > src.width) 16f else 12f
            for (p in listOf(0.05f, 0.15f, 0.32f, 0.55f, 0.78f, 0.92f)) {
                val closingFrame = JellyZoomTransitionMath.computeFrame(
                    rawProgress = p,
                    offsetPx = Offset.Zero,
                    phase = JellyZoomPhase.CLOSING,
                    sourceArtworkRect = src,
                    fullViewportRect = viewport,
                    targetHeroArtworkRect = emulatorHero,
                    sourceCornerDp = cornerDp,
                    screenCornerRadiusPx = 108f,
                    densityPxPerDp = 2.625f,
                )
                val reversedOpenFrame = JellyZoomTransitionMath.computeFrame(
                    rawProgress = p,
                    offsetPx = Offset.Zero,
                    phase = JellyZoomPhase.OPENING,
                    sourceArtworkRect = src,
                    fullViewportRect = viewport,
                    targetHeroArtworkRect = emulatorHero,
                    sourceCornerDp = cornerDp,
                    screenCornerRadiusPx = 108f,
                    densityPxPerDp = 2.625f,
                    reversingFromTightClose = true,
                )
                assertEquals("$label container left jump at p=$p", closingFrame.containerRect.left, reversedOpenFrame.containerRect.left, 0.01f)
                assertEquals("$label container top jump at p=$p", closingFrame.containerRect.top, reversedOpenFrame.containerRect.top, 0.01f)
                assertEquals("$label container right jump at p=$p", closingFrame.containerRect.right, reversedOpenFrame.containerRect.right, 0.01f)
                assertEquals("$label container bottom jump at p=$p", closingFrame.containerRect.bottom, reversedOpenFrame.containerRect.bottom, 0.01f)
                assertEquals("$label corner jump at p=$p", closingFrame.containerCornerRadiusPx, reversedOpenFrame.containerCornerRadiusPx, 0.01f)
                assertEquals("$label artwork jump at p=$p", closingFrame.artworkRect, reversedOpenFrame.artworkRect)
                assertEquals("$label detail alpha jump at p=$p", closingFrame.detailContentAlpha, reversedOpenFrame.detailContentAlpha, 0.0001f)
                assertEquals("$label backing alpha jump at p=$p", closingFrame.cardBackgroundAlpha, reversedOpenFrame.cardBackgroundAlpha, 0.0001f)
                assertEquals("$label top chrome jump at p=$p", closingFrame.topChromeAlpha, reversedOpenFrame.topChromeAlpha, 0.0001f)
                assertEquals("$label scrim jump at p=$p", closingFrame.backdropScrimAlpha, reversedOpenFrame.backdropScrimAlpha, 0.0001f)
                assertEquals("$label overlay jump at p=$p", closingFrame.sourceOverlayAlpha, reversedOpenFrame.sourceOverlayAlpha, 0.0001f)
                assertEquals("$label zoom jump at p=$p", closingFrame.contentZoom, reversedOpenFrame.contentZoom, 0.0001f)
            }

            val fullOpen = JellyZoomTransitionMath.computeFrame(
                rawProgress = 1f,
                offsetPx = Offset.Zero,
                phase = JellyZoomPhase.OPENING,
                sourceArtworkRect = src,
                fullViewportRect = viewport,
                targetHeroArtworkRect = emulatorHero,
                sourceCornerDp = cornerDp,
                screenCornerRadiusPx = 108f,
                densityPxPerDp = 2.625f,
                reversingFromTightClose = true,
            )
            assertEquals("$label p=1 container matches full viewport", viewport, fullOpen.containerRect)
            assertEquals("$label p=1 artwork matches hero", emulatorHero, fullOpen.artworkRect)
            assertEquals(1f, fullOpen.detailContentAlpha, 0.001f)
            assertEquals(1f, fullOpen.topChromeAlpha, 0.001f)
            assertEquals(1f, fullOpen.cardBackgroundAlpha, 0.001f)
            assertEquals(0f, fullOpen.sourceOverlayAlpha, 0.001f)
        }
    }

    @Test
    fun `isClosingDetailContentVisible matches detailContentAlpha zero thresholds across all closing modes`() {
        // Normal settled close fades detail out completely at p <= 0.24f
        assertTrue(JellyZoomTransitionMath.isClosingDetailContentVisible(0.30f, false, false, false))
        assertFalse(JellyZoomTransitionMath.isClosingDetailContentVisible(0.24f, false, false, false))
        assertFalse(JellyZoomTransitionMath.isClosingDetailContentVisible(0.10f, false, false, false))

        // Drag-dismiss close fades detail out at p <= 0.14f
        assertTrue(JellyZoomTransitionMath.isClosingDetailContentVisible(0.20f, true, false, false))
        assertFalse(JellyZoomTransitionMath.isClosingDetailContentVisible(0.14f, true, false, false))

        // Scrolled-hero and mid-open closes fade detail out at p <= 0.12f
        assertTrue(JellyZoomTransitionMath.isClosingDetailContentVisible(0.18f, false, true, false))
        assertFalse(JellyZoomTransitionMath.isClosingDetailContentVisible(0.12f, false, true, false))
        assertTrue(JellyZoomTransitionMath.isClosingDetailContentVisible(0.18f, false, false, true))
        assertFalse(JellyZoomTransitionMath.isClosingDetailContentVisible(0.12f, false, false, true))

        // NaN safety
        assertFalse(JellyZoomTransitionMath.isClosingDetailContentVisible(Float.NaN, false, false, false))
    }

    @Test
    fun `NaN inputs never produce NaN geometry`() {
        val frame = JellyZoomTransitionMath.computeFrame(
            rawProgress = Float.NaN,
            offsetPx = Offset(Float.NaN, Float.POSITIVE_INFINITY),
            phase = JellyZoomPhase.CLOSING,
            sourceArtworkRect = sourceTile,
            fullViewportRect = viewport,
            targetHeroArtworkRect = heroArtwork,
            sourceCornerDp = 12f,
            screenCornerRadiusPx = 108f,
            densityPxPerDp = density,
        )
        assertTrue(frame.containerRect.left.isFinite())
        assertTrue(frame.containerRect.width.isFinite())
        assertTrue(frame.artworkRect.left.isFinite())
        assertTrue(frame.artworkRect.width.isFinite())
        assertTrue(frame.detailContentAlpha.isFinite())
    }

    @Test
    fun `FlingReturnOffsetProfile is critically damped and dampenClosingReleaseVelocity curbs downward overshoot`() {
        assertEquals(1.0f, JellyZoomTransitionMath.FlingReturnOffsetProfile.dampingRatio, 1e-5f)
        assertEquals(215f, JellyZoomTransitionMath.FlingReturnOffsetProfile.stiffness, 1e-3f)

        // Card already below source (startOffsetY > 0) with downward fling (vy > 0):
        // horizontal vx preserved, downward vy damped by 0.45x and capped at 900 dp/s.
        val mildDown = JellyZoomTransitionMath.dampenClosingReleaseVelocity(
            vx = 650f,
            vy = 4000f,
            startOffsetY = 240f,
            densityPxPerDp = density,
        )
        assertEquals(650f, mildDown.x, 1e-4f)
        assertEquals(1800f, mildDown.y, 1e-4f)

        val fastDown = JellyZoomTransitionMath.dampenClosingReleaseVelocity(
            vx = -900f,
            vy = 10800f,
            startOffsetY = 300f,
            densityPxPerDp = density,
        )
        assertEquals(-900f, fastDown.x, 1e-4f)
        assertEquals(900f * density, fastDown.y, 1e-4f)

        // 3-arg default overload (density = 1f) also damps and caps cleanly
        val defaultDensityDown = JellyZoomTransitionMath.dampenClosingReleaseVelocity(
            vx = 300f,
            vy = 5000f,
            startOffsetY = 120f,
        )
        assertEquals(300f, defaultDensityDown.x, 1e-4f)
        assertEquals(900f, defaultDensityDown.y, 1e-4f)

        // Card above source (startOffsetY <= 0) or moving upward toward source (vy <= 0): untouched
        assertEquals(
            Offset(420f, 3600f),
            JellyZoomTransitionMath.dampenClosingReleaseVelocity(420f, 3600f, -120f, density),
        )
        assertEquals(
            Offset(420f, -2400f),
            JellyZoomTransitionMath.dampenClosingReleaseVelocity(420f, -2400f, 180f, density),
        )

        // Non-finite inputs sanitize to 0f
        assertEquals(
            Offset.Zero,
            JellyZoomTransitionMath.dampenClosingReleaseVelocity(Float.NaN, Float.POSITIVE_INFINITY, Float.NaN, density),
        )

        // Simulated 120Hz critically damped trajectory confirms dampened release curbs downward dip
        val startY = 300f // 100dp below source
        val rawTrajectory = JellyPhysics.simulateSpringTrajectory(
            start = startY,
            target = 0f,
            profile = JellyZoomTransitionMath.FlingReturnOffsetProfile,
            initialVelocity = 9000f,
            durationSeconds = 0.60f,
            fps = 120,
        )
        val dampedTrajectory = JellyPhysics.simulateSpringTrajectory(
            start = startY,
            target = 0f,
            profile = JellyZoomTransitionMath.FlingReturnOffsetProfile,
            initialVelocity = fastDown.y,
            durationSeconds = 0.60f,
            fps = 120,
        )
        val rawOvershoot = (rawTrajectory.maxOrNull() ?: startY) - startY
        val dampedOvershoot = (dampedTrajectory.maxOrNull() ?: startY) - startY
        assertTrue(
            "Dampened downward overshoot ($dampedOvershoot px) must be sharply smaller than raw ($rawOvershoot px)",
            dampedOvershoot < rawOvershoot * 0.35f && dampedOvershoot < 45f,
        )
        assertTrue(
            "Critically damped return must not reverse-overshoot below 0 (min=${dampedTrajectory.minOrNull()})",
            (dampedTrajectory.minOrNull() ?: 0f) >= -0.5f,
        )
    }

    @Test
    fun `BUG-A dynamic full-bleed shell moves all 4 edges strictly monotonically with 0px reversals while static path stays untouched`() {
        val emulatorHero = Rect(175f, 330f, 906f, 1061f)
        val cases = listOf(
            "left-col-card (BUG-A)" to Rect(81f, 1500f, 521f, 1940f),
            "right-col-card" to Rect(559f, 1500f, 999f, 1940f),
            "top-row" to Rect(540f, 0f, 880f, 340f),
            "upper-half" to Rect(541f, 407f, 991f, 857f),
            "center" to Rect(360f, 1030f, 700f, 1370f),
            "lower-half" to Rect(54f, 1611f, 504f, 2061f),
            "bottom-row" to Rect(60f, 1980f, 400f, 2320f),
            "portrait-hero" to Rect(53f, 600f, 767f, 1440f),
        )
        for ((name, src) in cases) {
            val cornerDp = if (src.height > src.width) 16f else 12f
            val srcCornerPx = cornerDp * 2.625f
            for (phase in listOf(JellyZoomPhase.OPENING, JellyZoomPhase.CLOSING)) {
                var prevContainer: Rect? = null
                for (step in 0..100) {
                    val p = step / 100f
                    val dyn = JellyZoomTransitionMath.computeFrame(
                        rawProgress = p, offsetPx = Offset.Zero, phase = phase,
                        sourceArtworkRect = src, fullViewportRect = viewport, targetHeroArtworkRect = emulatorHero,
                        sourceCornerDp = cornerDp, screenCornerRadiusPx = 108f, densityPxPerDp = 2.625f,
                        isDynamicFullBleed = true,
                    )
                    val c = dyn.containerRect
                    // Left-column card (left < hero.left) must NEVER overshoot rightward toward 16.15% hero slot
                    assertTrue("$name $phase p=$p left stays <= src.left (${c.left} <= ${src.left})", c.left <= src.left + 0.05f)
                    assertTrue("$name $phase p=$p right stays >= src.right", c.right >= src.right - 0.05f)
                    assertTrue("$name $phase p=$p top stays <= src.top", c.top <= src.top + 0.05f)
                    assertTrue("$name $phase p=$p bottom stays >= src.bottom", c.bottom >= src.bottom - 0.05f)

                    // Strictly monotonic 4 edges across p = 0 -> 1
                    prevContainer?.let { prev ->
                        assertTrue("$name $phase p=$p container.left monotonic", c.left <= prev.left + 0.05f)
                        assertTrue("$name $phase p=$p container.top monotonic", c.top <= prev.top + 0.05f)
                        assertTrue("$name $phase p=$p container.right monotonic", c.right >= prev.right - 0.05f)
                        assertTrue("$name $phase p=$p container.bottom monotonic", c.bottom >= prev.bottom - 0.05f)
                    }
                    prevContainer = c

                    // Smooth corner interpolation between sourceCornerPx and screenCornerRadiusPx
                    val expectedCorner = (srcCornerPx + (108f - srcCornerPx) * JellyPhysics.smoothstep(p))
                        .coerceIn(0f, minOf(c.width, c.height) * 0.5f)
                    assertEquals("$name $phase p=$p corner", expectedCorner, dyn.containerCornerRadiusPx, 0.05f)

                    // cardBackgroundAlpha tail: 0f for p <= 0.08, 1f for p >= 0.28
                    if (p <= 0.08f) assertEquals("$name $phase p=$p bgAlpha=0", 0f, dyn.cardBackgroundAlpha, 1e-4f)
                    if (p >= 0.28f) assertEquals("$name $phase p=$p bgAlpha=1", 1f, dyn.cardBackgroundAlpha, 1e-4f)
                }
            }

            // 0.000px midpoint reversal continuity for BOTH mid-close reversal and mid-open reversal
            for (p in listOf(0.10f, 0.25f, 0.50f, 0.64f, 0.85f)) {
                val open = JellyZoomTransitionMath.computeFrame(
                    rawProgress = p, offsetPx = Offset.Zero, phase = JellyZoomPhase.OPENING,
                    sourceArtworkRect = src, fullViewportRect = viewport, targetHeroArtworkRect = emulatorHero,
                    sourceCornerDp = cornerDp, screenCornerRadiusPx = 108f, densityPxPerDp = 2.625f,
                    isDynamicFullBleed = true,
                )
                val close = JellyZoomTransitionMath.computeFrame(
                    rawProgress = p, offsetPx = Offset.Zero, phase = JellyZoomPhase.CLOSING,
                    sourceArtworkRect = src, fullViewportRect = viewport, targetHeroArtworkRect = emulatorHero,
                    sourceCornerDp = cornerDp, screenCornerRadiusPx = 108f, densityPxPerDp = 2.625f,
                    isDynamicFullBleed = true,
                )
                val revFromClose = JellyZoomTransitionMath.computeFrame(
                    rawProgress = p, offsetPx = Offset.Zero, phase = JellyZoomPhase.OPENING,
                    sourceArtworkRect = src, fullViewportRect = viewport, targetHeroArtworkRect = emulatorHero,
                    sourceCornerDp = cornerDp, screenCornerRadiusPx = 108f, densityPxPerDp = 2.625f,
                    reversingFromTightClose = true, isDynamicFullBleed = true,
                )
                val closeFromMidOpen = JellyZoomTransitionMath.computeFrame(
                    rawProgress = p, offsetPx = Offset.Zero, phase = JellyZoomPhase.CLOSING,
                    sourceArtworkRect = src, fullViewportRect = viewport, targetHeroArtworkRect = emulatorHero,
                    sourceCornerDp = cornerDp, screenCornerRadiusPx = 108f, densityPxPerDp = 2.625f,
                    closingFromMidOpen = true, isDynamicFullBleed = true,
                )
                assertEquals("$name open==close containerRect at p=$p", open.containerRect, close.containerRect)
                assertEquals("$name open==close corner at p=$p", open.containerCornerRadiusPx, close.containerCornerRadiusPx, 0.01f)
                assertEquals("$name open==close bgAlpha at p=$p", open.cardBackgroundAlpha, close.cardBackgroundAlpha, 1e-4f)
                assertEquals("$name mid-close reversal containerRect at p=$p", close.containerRect, revFromClose.containerRect)
                assertEquals("$name mid-close reversal detailAlpha at p=$p", close.detailContentAlpha, revFromClose.detailContentAlpha, 1e-4f)
                assertEquals("$name mid-close reversal bgAlpha at p=$p", close.cardBackgroundAlpha, revFromClose.cardBackgroundAlpha, 1e-4f)
                assertEquals("$name mid-open reversal containerRect at p=$p", open.containerRect, closeFromMidOpen.containerRect)
                assertEquals("$name mid-open reversal bgAlpha at p=$p", open.cardBackgroundAlpha, closeFromMidOpen.cardBackgroundAlpha, 1e-4f)
            }
        }

        // Static path (isDynamicFullBleed = false) remains 100% untouched (still uses tight shell on close)
        val leftCard = Rect(81f, 1500f, 521f, 1940f)
        val staticCloseAt035 = JellyZoomTransitionMath.computeFrame(
            rawProgress = 0.35f, offsetPx = Offset.Zero, phase = JellyZoomPhase.CLOSING,
            sourceArtworkRect = leftCard, fullViewportRect = viewport, targetHeroArtworkRect = emulatorHero,
            sourceCornerDp = 12f, screenCornerRadiusPx = 108f, densityPxPerDp = 2.625f,
            isDynamicFullBleed = false,
        )
        val dynamicCloseAt035 = JellyZoomTransitionMath.computeFrame(
            rawProgress = 0.35f, offsetPx = Offset.Zero, phase = JellyZoomPhase.CLOSING,
            sourceArtworkRect = leftCard, fullViewportRect = viewport, targetHeroArtworkRect = emulatorHero,
            sourceCornerDp = 12f, screenCornerRadiusPx = 108f, densityPxPerDp = 2.625f,
            isDynamicFullBleed = true,
        )
        assertTrue(
            "Static tight-shell path pulls container right of leftCard.left at p=0.35 while dynamic full-bleed stays strictly left (${dynamicCloseAt035.containerRect.left} < ${leftCard.left} < ${staticCloseAt035.containerRect.left})",
            dynamicCloseAt035.containerRect.left < leftCard.left && staticCloseAt035.containerRect.left > leftCard.left,
        )

        // Drag-dismiss (0.82x release) keeps monotonic dragDismissOrigin shell and hits ~1:1 by p=0.30
        val squareTile = Rect(54f, 1611f, 504f, 2061f)
        val dragOrigin = Rect(97.2f, 210.6f, 982.8f, 2129.4f) // 0.82x of 1080x2340
        var prevW = Float.POSITIVE_INFINITY
        var prevH = Float.POSITIVE_INFINITY
        for (step in 100 downTo 0) {
            val p = step / 100f
            val dragFrame = JellyZoomTransitionMath.computeFrame(
                rawProgress = p, offsetPx = Offset.Zero, phase = JellyZoomPhase.CLOSING,
                sourceArtworkRect = squareTile, fullViewportRect = viewport, targetHeroArtworkRect = emulatorHero,
                sourceCornerDp = 12f, screenCornerRadiusPx = 108f, densityPxPerDp = 2.625f,
                closingOriginRect = dragOrigin, closingOriginCornerPx = 96f, isDynamicFullBleed = true,
            )
            assertTrue("Drag-dismiss width must decrease monotonically at p=$p", dragFrame.containerRect.width <= prevW + 0.05f)
            assertTrue("Drag-dismiss height must decrease monotonically at p=$p", dragFrame.containerRect.height <= prevH + 0.05f)
            prevW = dragFrame.containerRect.width
            prevH = dragFrame.containerRect.height
        }
        val dragAt030 = JellyZoomTransitionMath.computeFrame(
            rawProgress = 0.30f, offsetPx = Offset.Zero, phase = JellyZoomPhase.CLOSING,
            sourceArtworkRect = squareTile, fullViewportRect = viewport, targetHeroArtworkRect = emulatorHero,
            sourceCornerDp = 12f, screenCornerRadiusPx = 108f, densityPxPerDp = 2.625f,
            closingOriginRect = dragOrigin, closingOriginCornerPx = 96f, isDynamicFullBleed = true,
        )
        val aspectAt030 = dragAt030.containerRect.height / dragAt030.containerRect.width
        assertTrue("Drag-dismiss container must hit ~1:1 square by p=0.30 (got H/W=$aspectAt030)", aspectAt030 in 0.98f..1.03f)
    }
}
