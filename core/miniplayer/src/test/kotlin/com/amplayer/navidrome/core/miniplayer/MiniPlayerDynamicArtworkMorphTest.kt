package com.amplayer.navidrome.core.miniplayer

import androidx.compose.ui.geometry.Rect
import com.amplayer.navidrome.core.designsystem.components.AnimatedArtworkTallCardMorphMath
import com.amplayer.navidrome.core.designsystem.motion.AmJellyPhysics
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MiniPlayerDynamicArtworkMorphTest {

    private val density = 2.625f
    private val fullRect = Rect(0f, 0f, 1080f, 2400f)
    private val miniArtwork = Rect(68f, 2060f, 162f, 2154f)
    private val screenCornerPx = 96f

    @Test
    fun `static-only songs and compact lyrics or queue anchors keep 100 percent static square flight untouched`() {
        assertFalse(shouldSuppressMiniPlayerHeroShadow(dynamicArtworkActive = false, useCompactArtworkAnchor = false))
        assertFalse(shouldSuppressMiniPlayerHeroShadow(dynamicArtworkActive = false, useCompactArtworkAnchor = true))
        assertFalse(shouldSuppressMiniPlayerHeroShadow(dynamicArtworkActive = true, useCompactArtworkAnchor = true))
        assertTrue(shouldSuppressMiniPlayerHeroShadow(dynamicArtworkActive = true, useCompactArtworkAnchor = false))

        for (dir in MiniPlayerMorphDirection.entries) {
            for (step in 0..20) {
                val p = step / 20f
                assertEquals(
                    "Static track must stay 1f at p=$p dir=$dir",
                    1f,
                    computeMiniPlayerDynamicArtworkAlpha(p, dir, dynamicArtworkActive = false, useCompactArtworkAnchor = false),
                    1e-6f,
                )
                assertEquals(
                    "Compact anchor must stay 1f at p=$p dir=$dir",
                    1f,
                    computeMiniPlayerDynamicArtworkAlpha(p, dir, dynamicArtworkActive = true, useCompactArtworkAnchor = true),
                    1e-6f,
                )
            }
        }
    }

    @Test
    fun `dynamic expanding crossfades MiniPlayer square thumb out into expanding tall rounded card`() {
        // Launch band p in [0.00, 0.20]: resting 30dp thumb stays 100% solid
        assertEquals(1f, computeMiniPlayerDynamicArtworkAlpha(0.00f, MiniPlayerMorphDirection.EXPANDING, true, false), 1e-6f)
        assertEquals(1f, computeMiniPlayerDynamicArtworkAlpha(0.20f, MiniPlayerMorphDirection.EXPANDING, true, false), 1e-6f)

        // Upper expand band p in [0.58, 1.00]: static square hero fully suppressed
        assertEquals(0f, computeMiniPlayerDynamicArtworkAlpha(0.58f, MiniPlayerMorphDirection.EXPANDING, true, false), 1e-6f)
        assertEquals(0f, computeMiniPlayerDynamicArtworkAlpha(0.85f, MiniPlayerMorphDirection.EXPANDING, true, false), 1e-6f)
        assertEquals(0f, computeMiniPlayerDynamicArtworkAlpha(1.00f, MiniPlayerMorphDirection.EXPANDING, true, false), 1e-6f)

        // Monotonic fade-out matching AnimatedArtworkTallCardMorphMath exactly
        var prev = 1f
        for (step in 0..100) {
            val p = step / 100f
            val alpha = computeMiniPlayerDynamicArtworkAlpha(p, MiniPlayerMorphDirection.EXPANDING, true, false)
            val expected = AnimatedArtworkTallCardMorphMath.computeDynamicSharedCoverAlpha(
                openProgress = p, dynamicBlend = 1f, isOpening = true, isDraggingOrCanceling = false, isClosing = false,
            )
            assertEquals("Parity with AnimatedArtworkTallCardMorphMath at p=$p", expected, alpha, 1e-6f)
            assertTrue("Must be monotonically non-increasing at p=$p", alpha <= prev + 1e-6f)
            prev = alpha
        }
    }

    @Test
    fun `dynamic collapsing keeps static square suppressed through tall-card shrink then reveals thumb cleanly`() {
        // Upper/mid collapse p in [0.30, 1.00]: static square stays 0f so shrinking tall card owns containerRect
        assertEquals(0f, computeMiniPlayerDynamicArtworkAlpha(1.00f, MiniPlayerMorphDirection.COLLAPSING, true, false), 1e-6f)
        assertEquals(0f, computeMiniPlayerDynamicArtworkAlpha(0.65f, MiniPlayerMorphDirection.COLLAPSING, true, false), 1e-6f)
        assertEquals(0f, computeMiniPlayerDynamicArtworkAlpha(0.30f, MiniPlayerMorphDirection.COLLAPSING, true, false), 1e-6f)

        // Landing band p in [0.00, 0.04]: 30dp thumb reaches solid 1f before resting MiniPlayerBar handoff
        assertEquals(1f, computeMiniPlayerDynamicArtworkAlpha(0.04f, MiniPlayerMorphDirection.COLLAPSING, true, false), 1e-6f)
        assertEquals(1f, computeMiniPlayerDynamicArtworkAlpha(0.00f, MiniPlayerMorphDirection.COLLAPSING, true, false), 1e-6f)

        // Monotonic reveal as p decreases from 1f -> 0f, matching AnimatedArtworkTallCardMorphMath
        var prev = 0f
        for (step in 100 downTo 0) {
            val p = step / 100f
            val alpha = computeMiniPlayerDynamicArtworkAlpha(p, MiniPlayerMorphDirection.COLLAPSING, true, false)
            val expected = AnimatedArtworkTallCardMorphMath.computeDynamicSharedCoverAlpha(
                openProgress = p, dynamicBlend = 1f, isOpening = false, isDraggingOrCanceling = false, isClosing = true,
            )
            assertEquals("Parity with AnimatedArtworkTallCardMorphMath at p=$p", expected, alpha, 1e-6f)
            assertTrue("Must be monotonically non-decreasing as p -> 0 at p=$p", alpha >= prev - 1e-6f)
            prev = alpha
        }
    }

    @Test
    fun `non-finite and out-of-range progress values clamp safely`() {
        for (dir in MiniPlayerMorphDirection.entries) {
            for (bad in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, -0.5f, 1.5f)) {
                val value = computeMiniPlayerDynamicArtworkAlpha(bad, dir, dynamicArtworkActive = true, useCompactArtworkAnchor = false)
                assertTrue("Result for $bad ($dir) must be finite in [0, 1], got $value", value.isFinite() && value in 0f..1f)

                val frame = MiniPlayerDynamicMorphMath.computeFrame(
                    rawProgress = bad,
                    direction = dir,
                    miniArtworkRect = miniArtwork,
                    fullContainerRect = fullRect,
                    screenCornerRadiusPx = screenCornerPx,
                    densityPxPerDp = density,
                )
                assertTrue("innerCardRect must be finite for $bad ($dir)", frame.innerCardRect.left.isFinite() && frame.innerCardRect.width >= 1f && frame.innerCardRect.height >= 1f)
                assertTrue("cardCornerPx must be finite >= 0 for $bad ($dir)", frame.cardCornerPx.isFinite() && frame.cardCornerPx >= 0f)
                assertTrue("contentScale must be finite > 0 for $bad ($dir)", frame.contentScale.isFinite() && frame.contentScale > 0f)
                assertTrue("Alphas must be finite in [0, 1] for $bad ($dir)",
                    frame.outerVesselAlpha in 0f..1f &&
                        frame.launchThumbCrossfadeAlpha in 0f..1f &&
                        frame.tallCardLayerAlpha in 0f..1f &&
                        frame.settledBackdropAlpha in 0f..1f,
                )
            }
        }
    }

    @Test
    fun `dynamic tall-card morph hits 0px anchor alignment at p=0 and p=1 across expand and collapse`() {
        val expectedMiniCornerPx = MiniPlayerMorphEngine.MINI_ARTWORK_CORNER_DP * density
        for (dir in MiniPlayerMorphDirection.entries) {
            val rest = MiniPlayerDynamicMorphMath.computeFrame(
                rawProgress = 0f,
                direction = dir,
                miniArtworkRect = miniArtwork,
                fullContainerRect = fullRect,
                screenCornerRadiusPx = screenCornerPx,
                densityPxPerDp = density,
            )
            assertEquals("p=0 left ($dir)", miniArtwork.left, rest.innerCardRect.left, 1e-4f)
            assertEquals("p=0 top ($dir)", miniArtwork.top, rest.innerCardRect.top, 1e-4f)
            assertEquals("p=0 right ($dir)", miniArtwork.right, rest.innerCardRect.right, 1e-4f)
            assertEquals("p=0 bottom ($dir)", miniArtwork.bottom, rest.innerCardRect.bottom, 1e-4f)
            assertEquals("p=0 corner ($dir)", expectedMiniCornerPx, rest.cardCornerPx, 1e-4f)
            assertEquals("p=0 outerVesselAlpha ($dir)", 1f, rest.outerVesselAlpha, 1e-6f)
            assertEquals("p=0 launchThumbCrossfadeAlpha ($dir)", 1f, rest.launchThumbCrossfadeAlpha, 1e-6f)
            assertEquals("p=0 tallCardLayerAlpha ($dir)", 1f, rest.tallCardLayerAlpha, 1e-6f)
            assertEquals("p=0 settledBackdropAlpha ($dir)", 0f, rest.settledBackdropAlpha, 1e-6f)
            assertTrue("p=0 clipCard ($dir)", rest.clipCard)

            val settled = MiniPlayerDynamicMorphMath.computeFrame(
                rawProgress = 1f,
                direction = dir,
                miniArtworkRect = miniArtwork,
                fullContainerRect = fullRect,
                screenCornerRadiusPx = screenCornerPx,
                densityPxPerDp = density,
            )
            assertEquals("p=1 left ($dir)", fullRect.left, settled.innerCardRect.left, 1e-4f)
            assertEquals("p=1 top ($dir)", fullRect.top, settled.innerCardRect.top, 1e-4f)
            assertEquals("p=1 right ($dir)", fullRect.right, settled.innerCardRect.right, 1e-4f)
            assertEquals("p=1 bottom ($dir)", fullRect.bottom, settled.innerCardRect.bottom, 1e-4f)
            assertEquals("p=1 corner ($dir)", 0f, settled.cardCornerPx, 1e-4f)
            assertEquals("p=1 contentScale ($dir)", 1f, settled.contentScale, 1e-5f)
            assertEquals("p=1 contentTranslationX ($dir)", 0f, settled.contentTranslationX, 1e-4f)
            assertEquals("p=1 contentTranslationY ($dir)", 0f, settled.contentTranslationY, 1e-4f)
            assertEquals("p=1 outerVesselAlpha ($dir)", 0f, settled.outerVesselAlpha, 1e-6f)
            assertEquals("p=1 launchThumbCrossfadeAlpha ($dir)", 0f, settled.launchThumbCrossfadeAlpha, 1e-6f)
            assertEquals("p=1 tallCardLayerAlpha ($dir)", 0f, settled.tallCardLayerAlpha, 1e-6f)
            assertEquals("p=1 settledBackdropAlpha ($dir)", 1f, settled.settledBackdropAlpha, 1e-6f)
            assertFalse("p=1 clipCard ($dir)", settled.clipCard)
        }

        val latched = MiniPlayerDynamicMorphMath.computeFrame(
            rawProgress = 0.997f,
            direction = MiniPlayerMorphDirection.EXPANDING,
            miniArtworkRect = miniArtwork,
            fullContainerRect = fullRect,
            screenCornerRadiusPx = screenCornerPx,
            densityPxPerDp = density,
            isDragging = false,
            expandedHandoffLatched = true,
        )
        assertEquals(fullRect, latched.innerCardRect)
        assertEquals(0f, latched.cardCornerPx, 1e-6f)
        assertEquals(0f, latched.tallCardLayerAlpha, 1e-6f)
        assertEquals(1f, latched.settledBackdropAlpha, 1e-6f)
        assertFalse(latched.clipCard)
    }

    @Test
    fun `dynamic tall-card morph guarantees zero opacity vacuum and exact top-center content coverage across p=0 to 1`() {
        val steps = 200
        for (dir in MiniPlayerMorphDirection.entries) {
            for (i in 0..steps) {
                val p = i.toFloat() / steps.toFloat()
                val frame = MiniPlayerDynamicMorphMath.computeFrame(
                    rawProgress = p,
                    direction = dir,
                    miniArtworkRect = miniArtwork,
                    fullContainerRect = fullRect,
                    screenCornerRadiusPx = screenCornerPx,
                    densityPxPerDp = density,
                    isDragging = false,
                )

                // Zero opacity vacuum: Layer 2.5 stays 1f opaque through p=0.92 while settled backdrop
                // fades in [0.84, 0.985] before Layer 2.5 hands off [0.92, 0.996].
                val combinedOpacity = 1f - (1f - frame.settledBackdropAlpha) * (1f - frame.tallCardLayerAlpha)
                assertTrue(
                    "Opacity vacuum detected at p=$p ($dir): tall=${frame.tallCardLayerAlpha}, settled=${frame.settledBackdropAlpha}, combined=$combinedOpacity",
                    combinedOpacity >= 0.94f,
                )
                if (p <= MiniPlayerDynamicMorphMath.TALL_CARD_HANDOFF_START + 1e-5f) {
                    assertEquals("Layer 2.5 must be 100% opaque at p=$p ($dir)", 1f, frame.tallCardLayerAlpha, 1e-6f)
                }
                if (p >= MiniPlayerDynamicMorphMath.SETTLED_BACKDROP_FADE_END - 1e-5f) {
                    assertEquals("Settled backdrop must be 100% opaque at p=$p ($dir)", 1f, frame.settledBackdropAlpha, 1e-6f)
                }

                // Uniform top-center-anchored content scale covers innerCardRect with 0px top drift
                val scaledW = fullRect.width * frame.contentScale
                val scaledH = fullRect.height * frame.contentScale
                assertTrue(
                    "Scaled content width ($scaledW) must cover innerCardRect width (${frame.innerCardRect.width}) at p=$p",
                    scaledW >= frame.innerCardRect.width - 0.5f,
                )
                assertTrue(
                    "Scaled content height ($scaledH) must cover innerCardRect height (${frame.innerCardRect.height}) at p=$p",
                    scaledH >= frame.innerCardRect.height - 0.5f,
                )
                assertEquals(
                    "Top edge must align to innerCardRect.top with 0px drift at p=$p",
                    frame.innerCardRect.top,
                    fullRect.top + frame.contentTranslationY,
                    1e-4f,
                )
                assertEquals(
                    "Horizontal center must align to innerCardRect.center.x with 0px drift at p=$p",
                    frame.innerCardRect.center.x,
                    fullRect.center.x + frame.contentTranslationX,
                    1e-4f,
                )
            }
        }
    }

    @Test
    fun `outer vessel and launch thumb crossfade ranges match double-layer nested specification`() {
        // Expand outerVesselAlpha: [0.08, 0.36] -> 1f..0f
        assertEquals(1f, MiniPlayerDynamicMorphMath.computeOuterVesselAlpha(0.08f, MiniPlayerMorphDirection.EXPANDING), 1e-6f)
        assertEquals(0.5f, MiniPlayerDynamicMorphMath.computeOuterVesselAlpha(0.22f, MiniPlayerMorphDirection.EXPANDING), 1e-4f)
        assertEquals(0f, MiniPlayerDynamicMorphMath.computeOuterVesselAlpha(0.36f, MiniPlayerMorphDirection.EXPANDING), 1e-6f)

        // Collapse outerVesselAlpha: [0.38, 0.06] -> 0f..1f
        assertEquals(0f, MiniPlayerDynamicMorphMath.computeOuterVesselAlpha(0.38f, MiniPlayerMorphDirection.COLLAPSING), 1e-6f)
        assertEquals(0.5f, MiniPlayerDynamicMorphMath.computeOuterVesselAlpha(0.22f, MiniPlayerMorphDirection.COLLAPSING), 1e-4f)
        assertEquals(1f, MiniPlayerDynamicMorphMath.computeOuterVesselAlpha(0.06f, MiniPlayerMorphDirection.COLLAPSING), 1e-6f)

        // Expand launchThumbCrossfadeAlpha: [0.00, 0.20] -> 1f..0f
        assertEquals(1f, MiniPlayerDynamicMorphMath.computeLaunchThumbCrossfadeAlpha(0.00f, MiniPlayerMorphDirection.EXPANDING), 1e-6f)
        assertEquals(0.5f, MiniPlayerDynamicMorphMath.computeLaunchThumbCrossfadeAlpha(0.10f, MiniPlayerMorphDirection.EXPANDING), 1e-4f)
        assertEquals(0f, MiniPlayerDynamicMorphMath.computeLaunchThumbCrossfadeAlpha(0.20f, MiniPlayerMorphDirection.EXPANDING), 1e-6f)

        // Collapse launchThumbCrossfadeAlpha: [0.22, 0.02] -> 0f..1f
        assertEquals(0f, MiniPlayerDynamicMorphMath.computeLaunchThumbCrossfadeAlpha(0.22f, MiniPlayerMorphDirection.COLLAPSING), 1e-6f)
        assertEquals(0.5f, MiniPlayerDynamicMorphMath.computeLaunchThumbCrossfadeAlpha(0.12f, MiniPlayerMorphDirection.COLLAPSING), 1e-4f)
        assertEquals(1f, MiniPlayerDynamicMorphMath.computeLaunchThumbCrossfadeAlpha(0.02f, MiniPlayerMorphDirection.COLLAPSING), 1e-6f)

        // Corner radius peaks at max(32dp, screenCorner) mid-flight, hits screenCorner near full, then 0f
        val smallScreenCornerPx = 40f // < 32dp * 2.625 = 84px
        val peakFrame = MiniPlayerDynamicMorphMath.computeFrame(
            rawProgress = MiniPlayerDynamicMorphMath.CORNER_PEAK_PROGRESS,
            direction = MiniPlayerMorphDirection.EXPANDING,
            miniArtworkRect = miniArtwork,
            fullContainerRect = fullRect,
            screenCornerRadiusPx = smallScreenCornerPx,
            densityPxPerDp = density,
        )
        assertEquals(32f * density, peakFrame.cardCornerPx, 1e-3f)
        val preFlushFrame = MiniPlayerDynamicMorphMath.computeFrame(
            rawProgress = MiniPlayerDynamicMorphMath.CORNER_FLUSH_START_PROGRESS,
            direction = MiniPlayerMorphDirection.EXPANDING,
            miniArtworkRect = miniArtwork,
            fullContainerRect = fullRect,
            screenCornerRadiusPx = smallScreenCornerPx,
            densityPxPerDp = density,
        )
        assertEquals(smallScreenCornerPx, preFlushFrame.cardCornerPx, 1e-3f)
    }

    @Test
    fun `mid-flight reverse drag preserves strict C0 C1 continuity with zero geometry jump`() {
        val steps = 400
        var prevExp: MiniPlayerDynamicMorphFrame? = null
        var maxRectEdgeStepPx = 0f
        var maxCornerStepPx = 0f
        var maxAlphaStep = 0f

        for (i in 0..steps) {
            val p = i.toFloat() / steps.toFloat()
            val exp = MiniPlayerDynamicMorphMath.computeFrame(
                rawProgress = p,
                direction = MiniPlayerMorphDirection.EXPANDING,
                miniArtworkRect = miniArtwork,
                fullContainerRect = fullRect,
                screenCornerRadiusPx = screenCornerPx,
                densityPxPerDp = density,
                isDragging = true,
            )
            val col = MiniPlayerDynamicMorphMath.computeFrame(
                rawProgress = p,
                direction = MiniPlayerMorphDirection.COLLAPSING,
                miniArtworkRect = miniArtwork,
                fullContainerRect = fullRect,
                screenCornerRadiusPx = screenCornerPx,
                densityPxPerDp = density,
                isDragging = true,
            )

            // Direction flip at any p has 0px geometry, corner, scale, and handoff jump
            assertEquals("innerCardRect must be direction-invariant at p=$p", exp.innerCardRect, col.innerCardRect)
            assertEquals("cardCornerPx must be direction-invariant at p=$p", exp.cardCornerPx, col.cardCornerPx, 1e-6f)
            assertEquals("contentScale must be direction-invariant at p=$p", exp.contentScale, col.contentScale, 1e-6f)
            assertEquals("tallCardLayerAlpha must be direction-invariant at p=$p", exp.tallCardLayerAlpha, col.tallCardLayerAlpha, 1e-6f)
            assertEquals("settledBackdropAlpha must be direction-invariant at p=$p", exp.settledBackdropAlpha, col.settledBackdropAlpha, 1e-6f)

            prevExp?.let { prev ->
                val edgeStep = maxOf(
                    abs(exp.innerCardRect.left - prev.innerCardRect.left),
                    abs(exp.innerCardRect.top - prev.innerCardRect.top),
                    abs(exp.innerCardRect.right - prev.innerCardRect.right),
                    abs(exp.innerCardRect.bottom - prev.innerCardRect.bottom),
                )
                if (edgeStep > maxRectEdgeStepPx) maxRectEdgeStepPx = edgeStep
                val cornerStep = abs(exp.cardCornerPx - prev.cardCornerPx)
                if (cornerStep > maxCornerStepPx) maxCornerStepPx = cornerStep
                val alphaStep = maxOf(
                    abs(exp.outerVesselAlpha - prev.outerVesselAlpha),
                    abs(exp.launchThumbCrossfadeAlpha - prev.launchThumbCrossfadeAlpha),
                    abs(exp.tallCardLayerAlpha - prev.tallCardLayerAlpha),
                    abs(exp.settledBackdropAlpha - prev.settledBackdropAlpha),
                )
                if (alphaStep > maxAlphaStep) maxAlphaStep = alphaStep
            }
            prevExp = exp
        }

        assertTrue("innerCardRect edge velocity must stay smooth (maxEdgeStep=${maxRectEdgeStepPx}px)", maxRectEdgeStepPx <= 18f)
        assertTrue("cardCornerPx must stay C0/C1 smooth (maxCornerStep=${maxCornerStepPx}px)", maxCornerStepPx <= 10f)
        assertTrue("Alphas must stay C0/C1 smooth (maxAlphaStep=$maxAlphaStep)", maxAlphaStep <= 0.06f)

        // Collapse lower breach rides the landing cushion synchronously without exceeding cap
        val cushionFrame = MiniPlayerDynamicMorphMath.computeFrame(
            rawProgress = -0.05f,
            direction = MiniPlayerMorphDirection.COLLAPSING,
            miniArtworkRect = miniArtwork,
            fullContainerRect = fullRect,
            screenCornerRadiusPx = screenCornerPx,
            densityPxPerDp = density,
        )
        val dipPx = cushionFrame.innerCardRect.top - miniArtwork.top
        assertTrue("Collapse cushion must dip inner card smoothly below rest ($dipPx px)", dipPx > 1f)
        assertTrue(
            "Collapse cushion dip must remain within MAX_COLLAPSE_CUSHION_BOTTOM_DIP_DP cap",
            dipPx <= MiniPlayerMorphEngine.MAX_COLLAPSE_CUSHION_BOTTOM_DIP_DP * density + 0.5f,
        )
    }

    @Test
    fun `120Hz programmatic tap expand reaches 95 percent settle time in 330 to 420ms`() {
        val profile = resolveProgrammaticSheetExpandProfile(initialVelocity = 0f)
        val traj = AmJellyPhysics.simulateSpringTrajectory(
            start = 0f,
            target = 1f,
            profile = profile,
            durationSeconds = 1.0f,
            fps = 120,
        )
        val frame95 = traj.indexOfFirst { it >= 0.95f }
        assertTrue("Programmatic expand must reach 95% within 1.0s", frame95 > 0)
        val settle95Ms = frame95 * (1000f / 120f)
        assertTrue(
            "120Hz programmatic expand 95% settle time must be in 330..420ms (actual=${settle95Ms}ms)",
            settle95Ms in 330f..420f,
        )
    }
}
