package com.amplayer.navidrome.core.liquidmenu

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class LiquidMenuPanelFlexTest {

    private val density = 3f
    private val dt120Hz = 1f / 120f
    private val panelBounds = Rect(
        left = 100f * density,
        top = 120f * density,
        right = 336f * density,
        bottom = 440f * density,
    )

    @Test
    fun internalDragProducesResponsiveJellyFlexWithZeroEdgeGlow() {
        val origin = Offset(200f * density, 200f * density)
        val insidePos = Offset(210f * density, 320f * density)

        val target = LiquidMenuPanelFlexMath.computeTarget(
            dragOriginInRoot = origin,
            dragPositionInRoot = insidePos,
            panelBoundsInRoot = panelBounds,
            opensAbove = false,
            density = density,
        )

        assertTrue(
            "Internal stretch should be subtle and restrained (1.001..1.015), got ${target.scaleY}",
            target.scaleY in 1.001f..1.015f,
        )
        assertTrue(
            "Internal squeeze should gently preserve volume (0.985..0.999), got ${target.scaleX}",
            target.scaleX in 0.985f..0.999f,
        )
        assertTrue(
            "Internal drag should follow overall finger trend subtly (0.8..3.5dp), got ${target.translationYPx / density}dp",
            target.translationYPx in (0.8f * density)..(3.5f * density),
        )
        assertEquals(0f, target.edgeGlowIntensity, 1e-4f)
        assertEquals(LiquidMenuPullEdge.NONE, target.edgeGlowSide)
    }

    @Test
    fun downwardOverscrollStretchesSubtlySqueezesHorizontallyAndActivatesBottomGlow() {
        val origin = Offset(220f * density, 260f * density)
        val pulledDown = Offset(300f * density, panelBounds.bottom + 110f * density)

        val target = LiquidMenuPanelFlexMath.computeTarget(
            dragOriginInRoot = origin,
            dragPositionInRoot = pulledDown,
            panelBoundsInRoot = panelBounds,
            opensAbove = false,
            density = density,
        )

        assertTrue("Downward pull should elongate scaleY subtly (1.02..1.055), got ${target.scaleY}", target.scaleY in 1.02f..1.055f)
        assertTrue("Downward pull should gently squeeze scaleX (0.955..0.99), got ${target.scaleX}", target.scaleX in 0.955f..0.99f)
        assertTrue("Downward pull should shift panel smoothly (7..16dp), got ${target.translationYPx / density}dp", target.translationYPx in (7f * density)..(16f * density))
        assertEquals(LiquidMenuPullEdge.BOTTOM, target.edgeGlowSide)
        assertTrue(
            "Bottom edge glow intensity should be clearly visible (> 0.80), got ${target.edgeGlowIntensity}",
            target.edgeGlowIntensity > 0.80f,
        )
        assertTrue(
            "Touch X fraction should track right-side pull (> 0.70), got ${target.touchXFraction}",
            target.touchXFraction > 0.70f,
        )
    }

    @Test
    fun upwardOverscrollActivatesTopGlowAndNegativeTranslation() {
        val origin = Offset(200f * density, 260f * density)
        val pulledUp = Offset(150f * density, panelBounds.top - 95f * density)

        val target = LiquidMenuPanelFlexMath.computeTarget(
            dragOriginInRoot = origin,
            dragPositionInRoot = pulledUp,
            panelBoundsInRoot = panelBounds,
            opensAbove = true,
            density = density,
        )

        assertTrue("Upward pull should elongate scaleY subtly (1.02..1.055), got ${target.scaleY}", target.scaleY in 1.02f..1.055f)
        assertTrue("Upward pull should gently squeeze scaleX (0.955..0.99), got ${target.scaleX}", target.scaleX in 0.955f..0.99f)
        assertTrue("Upward pull should translate panel upward (-16..-6dp), got ${target.translationYPx / density}dp", target.translationYPx in (-16f * density)..(-6f * density))
        assertEquals(LiquidMenuPullEdge.TOP, target.edgeGlowSide)
        assertTrue(target.edgeGlowIntensity > 0.75f)
        assertEquals(1f, target.pivotY, 1e-4f)
    }

    @Test
    fun extremeOverscrollRemainsSoftClampedAndFinite() {
        val origin = Offset(200f * density, 260f * density)
        val extremePull = Offset(200f * density, panelBounds.bottom + 2000f * density)

        val target = LiquidMenuPanelFlexMath.computeTarget(
            dragOriginInRoot = origin,
            dragPositionInRoot = extremePull,
            panelBoundsInRoot = panelBounds,
            opensAbove = false,
            density = density,
        )

        assertTrue(target.scaleX.isFinite() && target.scaleY.isFinite())
        assertTrue("scaleY must stay soft-clamped in 1.03..1.07, got ${target.scaleY}", target.scaleY in 1.03f..1.07f)
        assertTrue("scaleX must stay soft-clamped in 0.93..0.98, got ${target.scaleX}", target.scaleX in 0.93f..0.98f)
        assertTrue("edgeGlowIntensity must stay within 0..1", target.edgeGlowIntensity in 0f..1f)
    }

    @Test
    fun flexEngineTracksPullThenReboundsCleanlyWithoutExaggeratedOscillation() {
        val engine = LiquidMenuPanelFlexEngine()
        val origin = Offset(220f * density, 260f * density)
        val pulled = Offset(280f * density, panelBounds.bottom + 120f * density)

        var frame = engine.currentFrame()
        repeat(36) { // 300ms drag tracking
            engine.updateDrag(
                dragOriginInRoot = origin,
                dragPositionInRoot = pulled,
                panelBoundsInRoot = panelBounds,
                opensAbove = false,
                density = density,
                dtSeconds = dt120Hz,
            )
            frame = engine.step(dt120Hz)
        }

        assertFalse(frame.isSettled)
        assertTrue("Tracked scaleY should stretch subtly (1.02..1.06), got ${frame.scaleY}", frame.scaleY in 1.02f..1.06f)
        assertTrue("Tracked scaleX should gently squeeze (0.95..0.99), got ${frame.scaleX}", frame.scaleX in 0.95f..0.99f)
        assertEquals(LiquidMenuPullEdge.BOTTOM, frame.edgeGlowSide)
        assertTrue(frame.edgeGlowIntensity > 0.70f)

        // Release and verify calm refined rebound (no wild multi-cycle gelatin bounce)
        engine.release()
        var minScaleYAfterRelease = Float.POSITIVE_INFINITY
        repeat(360) { // 3.0s at 120Hz
            frame = engine.step(dt120Hz)
            if (frame.scaleY < minScaleYAfterRelease) {
                minScaleYAfterRelease = frame.scaleY
            }
        }

        assertTrue(
            "Refined ReleaseSpring (zeta=0.68) should not undershoot aggressively (>= 0.994), got $minScaleYAfterRelease",
            minScaleYAfterRelease >= 0.994f,
        )
        assertTrue("Flex engine must settle cleanly after release", frame.isSettled)
        assertEquals(1f, frame.scaleX, 0.002f)
        assertEquals(1f, frame.scaleY, 0.002f)
        assertEquals(0f, frame.translationXPx, 0.5f)
        assertEquals(0f, frame.translationYPx, 0.5f)
        assertEquals(0f, frame.edgeGlowIntensity, 0.005f)
        assertEquals(LiquidMenuPullEdge.NONE, frame.edgeGlowSide)
    }

    @Test
    fun flexPivotIsStrictlyCenteredHorizontallyAndHandoffProducesZeroVelocitySpike() {
        val engine = LiquidMenuPanelFlexEngine()
        val origin = Offset(340f * density, 90f * density)
        // Finger already moved 140dp downward when scrub readiness unlocks at contentProgress == 0.45f
        val initialReadyPos = Offset(260f * density, 230f * density)

        // First null -> non-null updateDrag handoff must NOT inject a huge velocity pulse spike
        engine.updateDrag(
            dragOriginInRoot = origin,
            dragPositionInRoot = initialReadyPos,
            panelBoundsInRoot = panelBounds,
            opensAbove = false,
            density = density,
            dtSeconds = dt120Hz,
        )
        assertEquals(
            "Initial null -> non-null drag handoff must have zero pulse velocity",
            0f,
            engine.verticalPulseVelocityPxPerSec(),
            1e-3f,
        )

        val firstFrame = engine.step(dt120Hz)
        assertEquals("Flex pivotX must always be centered (0.5f)", 0.5f, firstFrame.pivotX, 1e-4f)
        assertEquals("Downward menu pivotY must be 0f", 0f, firstFrame.pivotY, 1e-4f)
        assertEquals(
            "After single step with stationary finger at handoff, pulse velocity stays zero",
            0f,
            engine.verticalPulseVelocityPxPerSec(),
            1e-2f,
        )

        // Continuous downward scrub drives smooth PulseSpring velocity
        var y = initialReadyPos.y
        repeat(6) {
            y += 12f * density
            engine.updateDrag(
                dragOriginInRoot = origin,
                dragPositionInRoot = Offset(260f * density, y),
                panelBoundsInRoot = panelBounds,
                opensAbove = false,
                density = density,
                dtSeconds = dt120Hz,
            )
            engine.step(dt120Hz)
        }
        assertTrue(
            "Active downward drag should build smooth positive PulseSpring velocity",
            engine.verticalPulseVelocityPxPerSec() > 150f,
        )

        // Verify upward menu keeps centered pivotX = 0.5f and pivotY = 1f
        engine.reset(opensAbove = true)
        val upFrame = engine.currentFrame()
        assertEquals(0.5f, upFrame.pivotX, 1e-4f)
        assertEquals(1f, upFrame.pivotY, 1e-4f)
    }

    @Test
    fun itemSwitchProducesZeroPerOptionJellyWobble() {
        val engine = LiquidMenuPanelFlexEngine()
        engine.pulseItemSwitch(deltaX = 0f, deltaY = 140f, density = density)
        engine.pulseItemSwitch(deltaX = 180f, deltaY = 0f, density = density)
        repeat(24) {
            val frame = engine.step(dt120Hz)
            assertEquals("Option switch must not distort scaleY", 1f, frame.scaleY, 1e-4f)
            assertEquals("Option switch must not distort scaleX", 1f, frame.scaleX, 1e-4f)
            assertEquals("Option switch must not jitter translationY", 0f, frame.translationYPx, 1e-4f)
            assertEquals("Option switch must not jitter translationX", 0f, frame.translationXPx, 1e-4f)
            assertTrue(frame.isSettled)
        }
    }

    @Test
    fun stationaryFingerHoldConvergesAllChannelsForLoopParkingAndWakesImmediatelyOnMove() {
        val engine = LiquidMenuPanelFlexEngine()
        val origin = Offset(200f * density, 220f * density)
        val stationaryHold = Offset(230f * density, panelBounds.bottom + 80f * density)

        repeat(180) { // 1.5s stationary hold at 120Hz
            engine.updateDrag(
                dragOriginInRoot = origin,
                dragPositionInRoot = stationaryHold,
                panelBoundsInRoot = panelBounds,
                opensAbove = false,
                density = density,
                dtSeconds = dt120Hz,
            )
            engine.step(dt120Hz)
        }

        // Public frame.isSettled stays false while finger is held, while areAllChannelsSettled
        // becomes true so LiquidMenuOverlayHost parks its 120Hz withFrameNanos loop at 0% CPU.
        assertFalse(engine.currentFrame().isSettled)
        assertTrue(engine.areAllChannelsSettled)
        val parkedFrame = engine.currentFrame()

        // Any 20dp pointer move immediately un-settles channels and tracks cleanly
        val movedPos = Offset(230f * density, stationaryHold.y + 20f * density)
        engine.updateDrag(
            dragOriginInRoot = origin,
            dragPositionInRoot = movedPos,
            panelBoundsInRoot = panelBounds,
            opensAbove = false,
            density = density,
            dtSeconds = dt120Hz,
        )
        assertFalse(engine.areAllChannelsSettled)
        val activeFrame = engine.step(dt120Hz)
        assertTrue(activeFrame.translationYPx > parkedFrame.translationYPx)
    }
}
