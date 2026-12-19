package com.amplayer.navidrome.core.liquidglass.physics

import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.Density
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class LiquidInteractivePhysicsTest {

    @Test
    fun `computeDeformation at rest returns neutral deformation with centered highlight`() {
        val rest = LiquidTouchMath.computeDeformation(
            widthPx = 300f,
            heightPx = 100f,
            pressProgress = 0f,
            touchOriginX = 150f,
            touchOriginY = 50f,
            pointerX = 150f,
            pointerY = 50f,
        )

        assertEquals(0f, rest.translationX, 1e-5f)
        assertEquals(0f, rest.translationY, 1e-5f)
        assertEquals(1f, rest.scaleX, 1e-5f)
        assertEquals(1f, rest.scaleY, 1e-5f)
        assertEquals(0.5f, rest.pivotX, 1e-5f)
        assertEquals(0.5f, rest.pivotY, 1e-5f)
        assertEquals(0f, rest.contentOffsetX, 1e-5f)
        assertEquals(0f, rest.contentOffsetY, 1e-5f)
        assertEquals(150f, rest.highlightCenterX, 1e-4f)
        assertEquals(50f, rest.highlightCenterY, 1e-4f)
        assertEquals(0f, rest.highlightIntensity, 1e-5f)
        assertEquals(0f, rest.edgeBoost, 1e-5f)
        assertEquals(0f, rest.dragRatio, 1e-5f)
    }

    @Test
    fun `hold in place produces symmetric press swell and zero-lag highlight at touch origin`() {
        val params = LiquidPhysicsParams.Default
        val hold = LiquidTouchMath.computeDeformation(
            widthPx = 280f,
            heightPx = 120f,
            pressProgress = 1f,
            touchOriginX = 72f,
            touchOriginY = 48f,
            pointerX = 72f,
            pointerY = 48f,
            params = params,
        )

        val expectedSwell = 1f + params.pressSwell
        assertEquals(expectedSwell, hold.scaleX, 1e-4f)
        assertEquals(expectedSwell, hold.scaleY, 1e-4f)
        assertEquals(0f, hold.translationX, 1e-5f)
        assertEquals(0f, hold.translationY, 1e-5f)
        assertEquals(0f, hold.contentOffsetX, 1e-5f)
        assertEquals(0f, hold.contentOffsetY, 1e-5f)
        assertEquals(0.5f, hold.pivotX, 1e-5f)
        assertEquals(0.5f, hold.pivotY, 1e-5f)
        assertEquals(0f, hold.dragRatio, 1e-5f)
        assertTrue("press highlight intensity should be high", hold.highlightIntensity >= 0.85f)
        assertTrue("press edge boost should be active", hold.edgeBoost >= 0.50f)

        val projectedX = hold.translationX + 280f * hold.pivotX +
            (hold.highlightCenterX - 280f * hold.pivotX) * hold.scaleX
        val projectedY = hold.translationY + 120f * hold.pivotY +
            (hold.highlightCenterY - 120f * hold.pivotY) * hold.scaleY
        assertEquals(72f, projectedX, 1e-3f)
        assertEquals(48f, projectedY, 1e-3f)
    }

    @Test
    fun `right drag elongates horizontally, thins cross-axis, anchors left, and aims rim right`() {
        val hold = LiquidTouchMath.computeDeformation(
            widthPx = 200f,
            heightPx = 160f,
            pressProgress = 1f,
            touchOriginX = 100f,
            touchOriginY = 80f,
            pointerX = 100f,
            pointerY = 80f,
        )
        val rightDrag = LiquidTouchMath.computeDeformation(
            widthPx = 200f,
            heightPx = 160f,
            pressProgress = 1f,
            touchOriginX = 100f,
            touchOriginY = 80f,
            pointerX = 220f,
            pointerY = 80f,
        )

        assertTrue("scaleX should grow on right drag", rightDrag.scaleX > hold.scaleX)
        assertTrue("scaleY should thin slightly on pure horizontal drag", rightDrag.scaleY < hold.scaleY)
        assertTrue("scaleX should exceed scaleY", rightDrag.scaleX > rightDrag.scaleY)
        assertTrue("translationX should be positive", rightDrag.translationX > 0f)
        assertEquals(0f, rightDrag.translationY, 1e-5f)
        assertTrue("pivotX should anchor left (< 0.5)", rightDrag.pivotX < 0.5f)
        assertEquals(0.5f, rightDrag.pivotY, 1e-5f)
        assertTrue("highlightAngleDeg should aim right (~0 deg)", abs(rightDrag.highlightAngleDeg) < 15f)
        assertTrue("edgeBoost should strengthen during drag", rightDrag.edgeBoost > hold.edgeBoost)
    }

    @Test
    fun `up drag elongates vertically, thins horizontally, anchors bottom, and aims rim upward`() {
        val hold = LiquidTouchMath.computeDeformation(
            widthPx = 200f,
            heightPx = 160f,
            pressProgress = 1f,
            touchOriginX = 100f,
            touchOriginY = 80f,
            pointerX = 100f,
            pointerY = 80f,
        )
        val upDrag = LiquidTouchMath.computeDeformation(
            widthPx = 200f,
            heightPx = 160f,
            pressProgress = 1f,
            touchOriginX = 100f,
            touchOriginY = 80f,
            pointerX = 100f,
            pointerY = -40f,
        )

        assertTrue("scaleY should grow on up drag", upDrag.scaleY > hold.scaleY)
        assertTrue("scaleX should thin slightly on pure vertical drag", upDrag.scaleX < hold.scaleX)
        assertTrue("scaleY should exceed scaleX", upDrag.scaleY > upDrag.scaleX)
        assertEquals(0f, upDrag.translationX, 1e-5f)
        assertTrue("translationY should be negative", upDrag.translationY < 0f)
        assertEquals(0.5f, upDrag.pivotX, 1e-5f)
        assertTrue("pivotY should anchor bottom (> 0.5)", upDrag.pivotY > 0.5f)
        assertTrue(
            "highlightAngleDeg should aim up (~-90 deg), got ${upDrag.highlightAngleDeg}",
            abs(upDrag.highlightAngleDeg - (-90f)) < 15f,
        )
    }

    @Test
    fun `diagonal top-right drag stretches toward top-right and reverse drag flips direction`() {
        val topRight = LiquidTouchMath.computeDeformation(
            widthPx = 260f,
            heightPx = 120f,
            pressProgress = 1f,
            touchOriginX = 60f,
            touchOriginY = 60f,
            pointerX = 210f,
            pointerY = -50f,
        )
        val bottomLeft = LiquidTouchMath.computeDeformation(
            widthPx = 260f,
            heightPx = 120f,
            pressProgress = 1f,
            touchOriginX = 60f,
            touchOriginY = 60f,
            pointerX = -40f,
            pointerY = 140f,
        )

        assertTrue("top-right translationX > 0", topRight.translationX > 0f)
        assertTrue("top-right translationY < 0", topRight.translationY < 0f)
        assertTrue("top-right scaleX > 1f", topRight.scaleX > 1f)
        assertTrue("top-right scaleY > 1f", topRight.scaleY > 1f)
        assertTrue("top-right pivot anchors left (< 0.5)", topRight.pivotX < 0.5f)
        assertTrue("top-right pivot anchors bottom (> 0.5)", topRight.pivotY > 0.5f)
        assertTrue("top-right highlight angle in (-90, 0)", topRight.highlightAngleDeg in -89f..-1f)

        assertTrue("reverse translationX < 0", bottomLeft.translationX < 0f)
        assertTrue("reverse translationY > 0", bottomLeft.translationY > 0f)
        assertTrue("reverse pivot flips right (> 0.5)", bottomLeft.pivotX > 0.5f)
        assertTrue("reverse pivot flips top (< 0.5)", bottomLeft.pivotY < 0.5f)
        assertTrue("reverse contentOffsetX flips sign", bottomLeft.contentOffsetX < 0f && topRight.contentOffsetX > 0f)
        assertTrue("reverse contentOffsetY flips sign", bottomLeft.contentOffsetY > 0f && topRight.contentOffsetY < 0f)
        assertTrue("reverse highlight angle in (90, 180)", bottomLeft.highlightAngleDeg in 91f..179f)
    }

    @Test
    fun `foreground content parallax stays strictly at or below 0_30x of body translation`() {
        val defaultDeform = LiquidTouchMath.computeDeformation(
            widthPx = 300f,
            heightPx = 120f,
            pressProgress = 1f,
            touchOriginX = 100f,
            touchOriginY = 60f,
            pointerX = 280f,
            pointerY = -60f,
        )
        assertEquals(
            defaultDeform.translationX * LiquidPhysicsParams.Default.contentParallaxRatio,
            defaultDeform.contentOffsetX,
            1e-4f,
        )
        assertEquals(
            defaultDeform.translationY * LiquidPhysicsParams.Default.contentParallaxRatio,
            defaultDeform.contentOffsetY,
            1e-4f,
        )

        val oversizedParams = LiquidPhysicsParams(contentParallaxRatio = 0.85f)
        val clampedDeform = LiquidTouchMath.computeDeformation(
            widthPx = 300f,
            heightPx = 120f,
            pressProgress = 1f,
            touchOriginX = 100f,
            touchOriginY = 60f,
            pointerX = 280f,
            pointerY = -60f,
            params = oversizedParams,
        )
        assertTrue(
            abs(clampedDeform.contentOffsetX) <=
                abs(clampedDeform.translationX) * LiquidTouchMath.MAX_CONTENT_PARALLAX_RATIO + 1e-4f,
        )
        assertTrue(
            abs(clampedDeform.contentOffsetY) <=
                abs(clampedDeform.translationY) * LiquidTouchMath.MAX_CONTENT_PARALLAX_RATIO + 1e-4f,
        )
    }

    @Test
    fun `computeDampedTranslation is monotonic, odd-symmetric, and strictly bounded under far drags`() {
        val maxShift = 24f
        val decay = 135f

        assertEquals(0f, LiquidTouchMath.computeDampedTranslation(0f, maxShift, decay), 1e-6f)

        val dSmall = LiquidTouchMath.computeDampedTranslation(40f, maxShift, decay)
        val dMed = LiquidTouchMath.computeDampedTranslation(180f, maxShift, decay)
        val dFar = LiquidTouchMath.computeDampedTranslation(1_500f, maxShift, decay)
        val dExtreme = LiquidTouchMath.computeDampedTranslation(50_000f, maxShift, decay)

        assertTrue(dSmall > 0f)
        assertTrue(dSmall < dMed)
        assertTrue(dMed < dFar)
        assertTrue(dFar > maxShift * 0.99f)
        assertTrue(dExtreme <= maxShift)
        assertEquals(-dMed, LiquidTouchMath.computeDampedTranslation(-180f, maxShift, decay), 1e-5f)

        val params = LiquidPhysicsParams.forDensity(Density(3f))
        assertEquals(36f, params.maxTranslationXPx, 1e-4f)
        assertEquals(27f, params.maxTranslationYPx, 1e-4f)

        val farDrag = LiquidTouchMath.computeDeformation(
            widthPx = 320f,
            heightPx = 144f,
            pressProgress = 1f,
            touchOriginX = 160f,
            touchOriginY = 72f,
            pointerX = 8_000f,
            pointerY = -6_000f,
            params = params,
        )
        assertTrue(farDrag.translationX in 35.5f..params.maxTranslationXPx)
        assertTrue(farDrag.translationY in -params.maxTranslationYPx..-26.5f)
        assertTrue(farDrag.scaleX in 0.88f..1.34f)
        assertTrue(farDrag.scaleY in 0.88f..1.34f)
    }

    @Test
    fun `computeCompensatedHighlightPoint counteracts body translation, scale, and pivot shift`() {
        val width = 300f
        val height = 120f
        val pointerX = 210f
        val pointerY = 42f
        val tx = 14f
        val ty = -9f
        val scaleX = 1.09f
        val scaleY = 1.03f
        val pivotX = 0.34f
        val pivotY = 0.62f

        val compensated = LiquidTouchMath.computeCompensatedHighlightPoint(
            pointerLocalX = pointerX,
            pointerLocalY = pointerY,
            bodyTranslationX = tx,
            bodyTranslationY = ty,
            widthPx = width,
            heightPx = height,
            scaleX = scaleX,
            scaleY = scaleY,
            pivotX = pivotX,
            pivotY = pivotY,
        )

        val originX = width * pivotX
        val originY = height * pivotY
        val screenX = tx + originX + (compensated.x - originX) * scaleX
        val screenY = ty + originY + (compensated.y - originY) * scaleY
        assertEquals(pointerX, screenX, 1e-3f)
        assertEquals(pointerY, screenY, 1e-3f)

        val pureShift = LiquidTouchMath.computeCompensatedHighlightPoint(
            pointerLocalX = 180f,
            pointerLocalY = 60f,
            bodyTranslationX = 16f,
            bodyTranslationY = -10f,
            widthPx = width,
            heightPx = height,
        )
        assertEquals(164f, pureShift.x, 1e-4f)
        assertEquals(70f, pureShift.y, 1e-4f)
    }

    @Test
    fun `computeCompensatedHighlightPoint clamps exterior pointer positions inside button bounds`() {
        val topRightOutside = LiquidTouchMath.computeCompensatedHighlightPoint(
            pointerLocalX = 650f,
            pointerLocalY = -200f,
            bodyTranslationX = 20f,
            bodyTranslationY = -15f,
            widthPx = 300f,
            heightPx = 100f,
        )
        assertEquals(300f, topRightOutside.x, 1e-4f)
        assertEquals(0f, topRightOutside.y, 1e-4f)

        val bottomLeftOutside = LiquidTouchMath.computeCompensatedHighlightPoint(
            pointerLocalX = -120f,
            pointerLocalY = 400f,
            bodyTranslationX = -15f,
            bodyTranslationY = 12f,
            widthPx = 300f,
            heightPx = 100f,
        )
        assertEquals(0f, bottomLeftOutside.x, 1e-4f)
        assertEquals(100f, bottomLeftOutside.y, 1e-4f)
    }

    @Test
    fun `resolveDragOrScroll distinguishes tap slop, fast vertical scroll, diagonal drag, and hold drag`() {
        val touchSlop = 24f

        assertEquals(
            GestureResolution.UNDECIDED,
            LiquidTouchMath.resolveDragOrScroll(8f, -12f, touchSlop, 30L),
        )
        assertEquals(
            GestureResolution.YIELD_TO_SCROLL,
            LiquidTouchMath.resolveDragOrScroll(6f, -50f, touchSlop, 45L),
        )
        assertEquals(
            GestureResolution.YIELD_TO_SCROLL,
            LiquidTouchMath.resolveDragOrScroll(-10f, 45f, touchSlop, 60L),
        )
        assertEquals(
            GestureResolution.LOCK_GLASS_DRAG,
            LiquidTouchMath.resolveDragOrScroll(42f, -8f, touchSlop, 35L),
        )
        assertEquals(
            GestureResolution.LOCK_GLASS_DRAG,
            LiquidTouchMath.resolveDragOrScroll(40f, -40f, touchSlop, 40L),
        )
        assertEquals(
            GestureResolution.LOCK_GLASS_DRAG,
            LiquidTouchMath.resolveDragOrScroll(2f, -60f, touchSlop, LiquidTouchMath.DEFAULT_HOLD_LOCK_DELAY_MS),
        )
        assertEquals(
            GestureResolution.LOCK_GLASS_DRAG,
            LiquidTouchMath.resolveDragOrScroll(0f, -60f, touchSlop, 20L, allowVerticalScrollYield = false),
        )
    }

    @Test
    fun `reducedMotion scales down translation, stretch, and pivot while keeping highlight responsive`() {
        val normal = LiquidTouchMath.computeDeformation(
            widthPx = 260f,
            heightPx = 120f,
            pressProgress = 1f,
            touchOriginX = 80f,
            touchOriginY = 60f,
            pointerX = 220f,
            pointerY = -30f,
            reducedMotion = false,
        )
        val reduced = LiquidTouchMath.computeDeformation(
            widthPx = 260f,
            heightPx = 120f,
            pressProgress = 1f,
            touchOriginX = 80f,
            touchOriginY = 60f,
            pointerX = 220f,
            pointerY = -30f,
            reducedMotion = true,
        )

        val expectedScale = LiquidPhysicsParams.Default.reducedMotionScale
        assertEquals(normal.translationX * expectedScale, reduced.translationX, 1e-4f)
        assertEquals(normal.translationY * expectedScale, reduced.translationY, 1e-4f)
        assertTrue(abs(reduced.scaleX - 1f) < abs(normal.scaleX - 1f) * 0.4f)
        assertTrue(abs(reduced.scaleY - 1f) < abs(normal.scaleY - 1f) * 0.4f)
        assertTrue(abs(reduced.pivotX - 0.5f) < abs(normal.pivotX - 0.5f) * 0.4f)
        assertEquals(normal.highlightIntensity, reduced.highlightIntensity, 1e-4f)
        assertTrue(reduced.highlightCenterX in 0f..260f)
        assertTrue(reduced.highlightCenterY in 0f..120f)
    }

    @Test
    fun `non-finite, zero-size, and invalid inputs return safe finite values`() {
        assertEquals(0f, LiquidTouchMath.computeDampedTranslation(Float.NaN, 24f, 135f), 0f)
        assertEquals(0f, LiquidTouchMath.computeDampedTranslation(Float.POSITIVE_INFINITY, 24f, 135f), 0f)
        assertEquals(0f, LiquidTouchMath.computeDampedTranslation(100f, 0f, 135f), 0f)
        assertEquals(0f, LiquidTouchMath.computeDampedTranslation(100f, -10f, 135f), 0f)
        assertEquals(0f, LiquidTouchMath.computeDampedTranslation(100f, 24f, 0f), 0f)

        assertEquals(GestureResolution.UNDECIDED, LiquidTouchMath.resolveDragOrScroll(Float.NaN, 50f, 24f, 30L))
        assertEquals(GestureResolution.UNDECIDED, LiquidTouchMath.resolveDragOrScroll(10f, Float.NEGATIVE_INFINITY, 24f, 30L))
        assertEquals(GestureResolution.UNDECIDED, LiquidTouchMath.resolveDragOrScroll(10f, 50f, Float.NaN, 30L))

        assertEquals(Offset.Zero, LiquidTouchMath.computeCompensatedHighlightPoint(50f, 50f, 0f, 0f, 0f, 100f))
        assertEquals(Offset.Zero, LiquidTouchMath.computeCompensatedHighlightPoint(50f, 50f, 0f, 0f, 100f, -5f))
        assertEquals(Offset.Zero, LiquidTouchMath.computeCompensatedHighlightPoint(Float.NaN, 50f, 0f, 0f, 100f, 100f))
        val fallbackScale = LiquidTouchMath.computeCompensatedHighlightPoint(
            pointerLocalX = 60f,
            pointerLocalY = 40f,
            bodyTranslationX = 10f,
            bodyTranslationY = 5f,
            widthPx = 200f,
            heightPx = 100f,
            scaleX = 0f,
            scaleY = Float.NaN,
            pivotX = Float.POSITIVE_INFINITY,
            pivotY = -5f,
        )
        assertTrue(fallbackScale.x.isFinite() && fallbackScale.x in 0f..200f)
        assertTrue(fallbackScale.y.isFinite() && fallbackScale.y in 0f..100f)

        assertEquals(LiquidDeformation.Rest, LiquidTouchMath.computeDeformation(0f, 100f, 1f, 0f, 0f, 50f, 50f))
        assertEquals(LiquidDeformation.Rest, LiquidTouchMath.computeDeformation(200f, 0f, 1f, 0f, 0f, 50f, 50f))
        assertEquals(LiquidDeformation.Rest, LiquidTouchMath.computeDeformation(Float.NaN, 100f, 1f, 0f, 0f, 50f, 50f))

        val nonFiniteInputs = LiquidTouchMath.computeDeformation(
            widthPx = 240f,
            heightPx = 100f,
            pressProgress = Float.NaN,
            touchOriginX = Float.POSITIVE_INFINITY,
            touchOriginY = Float.NaN,
            pointerX = Float.NEGATIVE_INFINITY,
            pointerY = Float.NaN,
        )
        assertAllFieldsFinite(nonFiniteInputs)
    }

    @Test
    fun `GlassFlex size-adaptive stretch scales smoothly between 44dp and 160dp and caps wide controls`() {
        val density = Density(3f)
        val params = LiquidPhysicsParams.forDensity(density)

        assertEquals(1f, LiquidTouchMath.computeSizeAdaptiveStretchFactor(44f), 1e-4f)
        assertEquals(1f, LiquidTouchMath.computeSizeAdaptiveStretchFactor(32f), 1e-4f)
        val midFactor = LiquidTouchMath.computeSizeAdaptiveStretchFactor(102f)
        val largeFactor = LiquidTouchMath.computeSizeAdaptiveStretchFactor(160f)
        assertTrue("102dp factor ($midFactor) should sit midway between large and compact", midFactor in 0.55f..0.62f)
        assertEquals(0.02f / 0.12f, largeFactor, 1e-4f)
        assertEquals(largeFactor, LiquidTouchMath.computeSizeAdaptiveStretchFactor(320f), 1e-4f)

        // Compact 44dp x 44dp circular glass button vs wide 200dp x 48dp CTA pill under same horizontal drag
        val compactDrag = LiquidTouchMath.computeDeformation(
            widthPx = 44f * 3f,
            heightPx = 44f * 3f,
            pressProgress = 1f,
            touchOriginX = 66f,
            touchOriginY = 66f,
            pointerX = 186f,
            pointerY = 66f,
            params = params,
        )
        val wideDrag = LiquidTouchMath.computeDeformation(
            widthPx = 200f * 3f,
            heightPx = 48f * 3f,
            pressProgress = 1f,
            touchOriginX = 300f,
            touchOriginY = 72f,
            pointerX = 420f,
            pointerY = 72f,
            params = params,
        )
        val baseSwell = 1f + params.pressSwell
        assertTrue("Compact button expands horizontally more than wide CTA", compactDrag.scaleX > wideDrag.scaleX)
        assertTrue("Horizontal drag compresses cross-axis vertically on compact button", compactDrag.scaleY < baseSwell)
        assertTrue("Wide button still gently expands X and compresses Y", wideDrag.scaleX > baseSwell && wideDrag.scaleY < baseSwell)
    }

    @Test
    fun `Mochi-aligned glow radius clamps between 40dp and 160dp and disperses smoothly on release`() {
        val densityPx = 3f
        val tinyRadius = LiquidTouchMath.computeMochiAlignedGlowRadius(20f * densityPx, 20f * densityPx, densityPx, 0f)
        val hugeRadius = LiquidTouchMath.computeMochiAlignedGlowRadius(400f * densityPx, 400f * densityPx, densityPx, 0f)
        val pillRadius = LiquidTouchMath.computeMochiAlignedGlowRadius(120f * densityPx, 48f * densityPx, densityPx, 0f)
        val dispersedRadius = LiquidTouchMath.computeMochiAlignedGlowRadius(120f * densityPx, 48f * densityPx, densityPx, 1f)

        assertEquals(40f * densityPx, tinyRadius, 1e-3f)
        assertEquals(160f * densityPx, hugeRadius, 1e-3f)
        assertTrue("Standard pill radius stays strictly inside 40..160dp", pillRadius in (40f * densityPx)..(160f * densityPx))
        assertEquals(pillRadius * LiquidTouchMath.GLOW_RELEASE_DISPERSION_SCALE, dispersedRadius, 1e-3f)
    }

    @Test
    fun `LiquidButtonState preserves within-slop micro-delta, release snap without zero-flash, and 1-slot deformation memo`() {
        val pausedClock = object : MonotonicFrameClock {
            override suspend fun <R> withFrameNanos(onFrame: (frameTimeNanos: Long) -> R): R =
                kotlinx.coroutines.suspendCancellableCoroutine { /* parked on frame 0 */ }
        }
        val scope = CoroutineScope(Dispatchers.Unconfined + pausedClock)
        try {
            val state = LiquidButtonState(scope = scope)
            val density = Density(3f)
            val size = Size(240f, 96f)

            // Resting calls reuse the exact memoized LiquidDeformation instance
            val restA = state.currentDeformation(size, density, reducedMotion = false)
            val restB = state.currentDeformation(size, density, reducedMotion = false)
            assertSame(restA, restB)

            // Press -> within-slop micro-follow-hand delta (0.35f) must be visible immediately even while !isDragging
            state.onPressDown(Offset(100f, 48f))
            state.onPressMoveWithinSlop(
                pointerPosition = Offset(110f, 58f),
                deltaFromDown = Offset(10f, 10f),
            )
            assertEquals(3.5f, state.dragDelta.x, 1e-4f)
            assertEquals(3.5f, state.dragDelta.y, 1e-4f)

            // Lock into full drag -> direct follow-hand delta
            state.onDragMove(
                pointerPosition = Offset(140f, 68f),
                deltaFromDown = Offset(40f, 20f),
                elapsedSinceDownMs = 120L,
            )
            assertEquals(40f, state.dragDelta.x, 1e-4f)
            assertEquals(20f, state.dragDelta.y, 1e-4f)
            val activeA = state.currentDeformation(size, density, reducedMotion = false)
            val activeB = state.currentDeformation(size, density, reducedMotion = false)
            assertSame(activeA, activeB)
            assertTrue(activeA.translationX > 0f && activeA.translationY > 0f)

            // Release must synchronously snap dragDeltaAnim to (40, 20) BEFORE clearing live touch flags
            // (zero 1-frame flash back to Offset.Zero while waiting for the first rebound VSYNC frame)
            state.onReleaseOrCancel()
            assertEquals(40f, state.dragDelta.x, 1e-4f)
            assertEquals(20f, state.dragDelta.y, 1e-4f)
        } finally {
            scope.cancel()
        }
    }

    private fun assertAllFieldsFinite(d: LiquidDeformation) {
        assertTrue(d.translationX.isFinite())
        assertTrue(d.translationY.isFinite())
        assertTrue(d.scaleX.isFinite())
        assertTrue(d.scaleY.isFinite())
        assertTrue(d.pivotX.isFinite())
        assertTrue(d.pivotY.isFinite())
        assertTrue(d.contentOffsetX.isFinite())
        assertTrue(d.contentOffsetY.isFinite())
        assertTrue(d.highlightCenterX.isFinite())
        assertTrue(d.highlightCenterY.isFinite())
        assertTrue(d.highlightAngleDeg.isFinite())
        assertTrue(d.highlightIntensity.isFinite())
        assertTrue(d.edgeBoost.isFinite())
        assertTrue(d.dragRatio.isFinite())
        assertTrue(d.glowDispersion.isFinite())
    }
}
