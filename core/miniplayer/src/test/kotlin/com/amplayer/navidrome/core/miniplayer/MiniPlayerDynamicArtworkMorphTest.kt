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

                // Zero opacity vacuum: Layer 3 settled backdrop reaches 1f across [0.94, 0.985]
                // while Layer 2.5 stays 1f opaque through 0.985 before handing off [0.985, 0.996].
                assertEquals(
                    "max(tallCardLayerAlpha, settledBackdropAlpha) must be 1f at p=$p ($dir)",
                    1f,
                    maxOf(frame.tallCardLayerAlpha, frame.settledBackdropAlpha),
                    1e-6f,
                )
                val combinedOpacity = 1f - (1f - frame.settledBackdropAlpha) * (1f - frame.tallCardLayerAlpha)
                assertTrue(
                    "Opacity vacuum detected at p=$p ($dir): tall=${frame.tallCardLayerAlpha}, settled=${frame.settledBackdropAlpha}, combined=$combinedOpacity",
                    combinedOpacity >= 0.9999f,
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

        // Tightened zero-displacement Layer 2.5 -> Layer 3 handoff window prevents double-image ghosting
        assertEquals(0.94f, MiniPlayerDynamicMorphMath.SETTLED_BACKDROP_FADE_START, 1e-6f)
        assertEquals(0.985f, MiniPlayerDynamicMorphMath.SETTLED_BACKDROP_FADE_END, 1e-6f)
        assertEquals(0.985f, MiniPlayerDynamicMorphMath.TALL_CARD_HANDOFF_START, 1e-6f)
        assertEquals(0.996f, MiniPlayerDynamicMorphMath.TALL_CARD_HANDOFF_END, 1e-6f)
        assertEquals(0f, MiniPlayerDynamicMorphMath.computeSettledBackdropAlpha(0.94f), 1e-6f)
        assertEquals(1f, MiniPlayerDynamicMorphMath.computeSettledBackdropAlpha(0.985f), 1e-6f)
        assertEquals(1f, MiniPlayerDynamicMorphMath.computeTallCardLayerAlpha(0.985f), 1e-6f)
        assertEquals(0f, MiniPlayerDynamicMorphMath.computeTallCardLayerAlpha(0.996f), 1e-6f)
    }

    @Test
    fun `outer vessel and launch thumb crossfade ranges match double-layer nested specification`() {
        // Expand outerVesselAlpha: [0.04, 0.22] -> 1f..0f
        assertEquals(1f, MiniPlayerDynamicMorphMath.computeOuterVesselAlpha(0.04f, MiniPlayerMorphDirection.EXPANDING), 1e-6f)
        assertEquals(0.5f, MiniPlayerDynamicMorphMath.computeOuterVesselAlpha(0.13f, MiniPlayerMorphDirection.EXPANDING), 1e-4f)
        assertEquals(0f, MiniPlayerDynamicMorphMath.computeOuterVesselAlpha(0.22f, MiniPlayerMorphDirection.EXPANDING), 1e-6f)

        // Collapse outerVesselAlpha: [0.26, 0.08] -> 0f..1f (eliminates mid-air frosted brick)
        assertEquals(0f, MiniPlayerDynamicMorphMath.computeOuterVesselAlpha(0.45f, MiniPlayerMorphDirection.COLLAPSING), 1e-6f)
        assertEquals(0f, MiniPlayerDynamicMorphMath.computeOuterVesselAlpha(0.26f, MiniPlayerMorphDirection.COLLAPSING), 1e-6f)
        assertEquals(0.5f, MiniPlayerDynamicMorphMath.computeOuterVesselAlpha(0.17f, MiniPlayerMorphDirection.COLLAPSING), 1e-4f)
        assertEquals(1f, MiniPlayerDynamicMorphMath.computeOuterVesselAlpha(0.08f, MiniPlayerMorphDirection.COLLAPSING), 1e-6f)

        // Expand launchThumbCrossfadeAlpha: [0.00, 0.20] -> 1f..0f
        assertEquals(1f, MiniPlayerDynamicMorphMath.computeLaunchThumbCrossfadeAlpha(0.00f, MiniPlayerMorphDirection.EXPANDING), 1e-6f)
        assertEquals(0.5f, MiniPlayerDynamicMorphMath.computeLaunchThumbCrossfadeAlpha(0.10f, MiniPlayerMorphDirection.EXPANDING), 1e-4f)
        assertEquals(0f, MiniPlayerDynamicMorphMath.computeLaunchThumbCrossfadeAlpha(0.20f, MiniPlayerMorphDirection.EXPANDING), 1e-6f)

        // Collapse launchThumbCrossfadeAlpha: [0.22, 0.02] -> 0f..1f
        assertEquals(0f, MiniPlayerDynamicMorphMath.computeLaunchThumbCrossfadeAlpha(0.22f, MiniPlayerMorphDirection.COLLAPSING), 1e-6f)
        assertEquals(0.5f, MiniPlayerDynamicMorphMath.computeLaunchThumbCrossfadeAlpha(0.12f, MiniPlayerMorphDirection.COLLAPSING), 1e-4f)
        assertEquals(1f, MiniPlayerDynamicMorphMath.computeLaunchThumbCrossfadeAlpha(0.02f, MiniPlayerMorphDirection.COLLAPSING), 1e-6f)

        // Size-coupled corner radius stays capped <= 0.24*min(w,h) (squircle, never circular),
        // tracks screenCorner as the card approaches full viewport at p=0.80, then flushes to 0f.
        assertEquals(0.80f, MiniPlayerDynamicMorphMath.CORNER_FLUSH_START_PROGRESS, 1e-6f)
        val miniCornerPx = MiniPlayerMorphEngine.MINI_ARTWORK_CORNER_DP * density
        val smallScreenCornerPx = 40f
        val preFlushFrame = MiniPlayerDynamicMorphMath.computeFrame(
            rawProgress = MiniPlayerDynamicMorphMath.CORNER_FLUSH_START_PROGRESS,
            direction = MiniPlayerMorphDirection.EXPANDING,
            miniArtworkRect = miniArtwork,
            fullContainerRect = fullRect,
            screenCornerRadiusPx = smallScreenCornerPx,
            densityPxPerDp = density,
        )
        assertTrue(
            "Pre-flush corner (${preFlushFrame.cardCornerPx}) should track smallScreenCornerPx ($smallScreenCornerPx)",
            preFlushFrame.cardCornerPx in (smallScreenCornerPx * 0.90f)..(smallScreenCornerPx + 0.1f),
        )
        val midFlushFrame = MiniPlayerDynamicMorphMath.computeFrame(
            rawProgress = 0.90f,
            direction = MiniPlayerMorphDirection.EXPANDING,
            miniArtworkRect = miniArtwork,
            fullContainerRect = fullRect,
            screenCornerRadiusPx = smallScreenCornerPx,
            densityPxPerDp = density,
        )
        assertEquals(smallScreenCornerPx * 0.5f, midFlushFrame.cardCornerPx, 0.5f)
        val compactSquareCorner = MiniPlayerDynamicVesselMath.computeSizeCoupledDynamicCardCornerPx(
            progress = 0.25f,
            innerCardRect = Rect(70f, 1940f, 200f, 2070f), // 130x130px
            miniArtworkRect = miniArtwork,
            fullContainerRect = fullRect,
            screenCornerRadiusPx = 120f,
            densityPxPerDp = density,
        )
        assertTrue(
            "130px square corner ($compactSquareCorner) must stay <= 31.2px squircle cap (never 65px circle)",
            compactSquareCorner <= maxOf(miniCornerPx, 130f * MiniPlayerDynamicVesselMath.MAX_DYNAMIC_CARD_CORNER_RATIO) + 1e-4f,
        )
    }

    @Test
    fun `expand and collapse dynamic channels preserve strict C0 C1 continuity and smooth handoff`() {
        val steps = 400
        for (dir in MiniPlayerMorphDirection.entries) {
            var prevFrame: MiniPlayerDynamicMorphFrame? = null
            var maxRectEdgeStepPx = 0f
            var maxCornerStepPx = 0f
            var maxVesselOrThumbAlphaStep = 0f
            var maxSettledBackdropStep = 0f
            var maxHandoffAlphaStep = 0f

            for (i in 0..steps) {
                val p = i.toFloat() / steps.toFloat()
                val frame = MiniPlayerDynamicMorphMath.computeFrame(
                    rawProgress = p,
                    direction = dir,
                    miniArtworkRect = miniArtwork,
                    fullContainerRect = fullRect,
                    screenCornerRadiusPx = screenCornerPx,
                    densityPxPerDp = density,
                    isDragging = true,
                )

                prevFrame?.let { prev ->
                    val edgeStep = maxOf(
                        abs(frame.innerCardRect.left - prev.innerCardRect.left),
                        abs(frame.innerCardRect.top - prev.innerCardRect.top),
                        abs(frame.innerCardRect.right - prev.innerCardRect.right),
                        abs(frame.innerCardRect.bottom - prev.innerCardRect.bottom),
                    )
                    if (edgeStep > maxRectEdgeStepPx) maxRectEdgeStepPx = edgeStep
                    val cornerStep = abs(frame.cardCornerPx - prev.cardCornerPx)
                    if (cornerStep > maxCornerStepPx) maxCornerStepPx = cornerStep
                    val vesselThumbStep = maxOf(
                        abs(frame.outerVesselAlpha - prev.outerVesselAlpha),
                        abs(frame.launchThumbCrossfadeAlpha - prev.launchThumbCrossfadeAlpha),
                    )
                    if (vesselThumbStep > maxVesselOrThumbAlphaStep) maxVesselOrThumbAlphaStep = vesselThumbStep
                    val backdropStep = abs(frame.settledBackdropAlpha - prev.settledBackdropAlpha)
                    if (backdropStep > maxSettledBackdropStep) maxSettledBackdropStep = backdropStep
                    val handoffStep = abs(frame.tallCardLayerAlpha - prev.tallCardLayerAlpha)
                    if (handoffStep > maxHandoffAlphaStep) maxHandoffAlphaStep = handoffStep
                }
                prevFrame = frame
            }

            assertTrue("innerCardRect edge velocity ($dir) must stay smooth (maxEdgeStep=${maxRectEdgeStepPx}px)", maxRectEdgeStepPx <= 18f)
            assertTrue("cardCornerPx ($dir) must stay C0/C1 smooth (maxCornerStep=${maxCornerStepPx}px)", maxCornerStepPx <= 3.5f)
            assertTrue("Vessel/thumb alphas ($dir) must stay smooth (maxStep=$maxVesselOrThumbAlphaStep)", maxVesselOrThumbAlphaStep <= 0.06f)
            assertTrue("Tightened settled backdrop alpha ($dir) must stay C0/C1 smooth (maxStep=$maxSettledBackdropStep)", maxSettledBackdropStep <= 0.09f)
            assertTrue("Tightened tall-card handoff alpha ($dir) must stay C0/C1 smooth (maxStep=$maxHandoffAlphaStep)", maxHandoffAlphaStep <= 0.35f)
        }

        // Handoff alphas remain strictly direction-invariant across mid-flight reversals
        for (i in 0..100) {
            val p = i / 100f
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
            assertEquals("tallCardLayerAlpha must be direction-invariant at p=$p", exp.tallCardLayerAlpha, col.tallCardLayerAlpha, 1e-6f)
            assertEquals("settledBackdropAlpha must be direction-invariant at p=$p", exp.settledBackdropAlpha, col.settledBackdropAlpha, 1e-6f)
        }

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
    fun `hard envelope clamp keeps innerCardRect strictly inside outerContainerRect for regular and compact dock`() {
        val regularMiniContainer = Rect(42f, 2040f, 1038f, 2176f)
        val regularMiniArtwork = Rect(68f, 2060f, 162f, 2154f)
        val compactMiniContainer = Rect(248f, 2204f, 920f, 2320f)
        val compactMiniArtwork = Rect(280f, 2222f, 359f, 2301f)
        val heroArtwork = Rect(84f, 300f, 996f, 1212f)
        val regularDockTopPx = regularMiniContainer.bottom + 7f * density

        val dockConfigs = listOf(
            Triple("regular", regularMiniContainer, regularMiniArtwork),
            Triple("compact", compactMiniContainer, compactMiniArtwork),
        )

        for ((label, miniContainer, miniArt) in dockConfigs) {
            val miniCornerPx = miniContainer.height * 0.5f
            for (dir in MiniPlayerMorphDirection.entries) {
                var prevExpandCard: Rect? = null
                var maxReleaseStepPx = 0f
                val samples = buildList {
                    if (dir == MiniPlayerMorphDirection.COLLAPSING) {
                        addAll(listOf(-0.14f, -0.05f, -0.01f))
                    }
                    for (step in 0..200) add(step / 200f)
                }
                for (rawP in samples) {
                    val outerFrame = MiniPlayerMorphEngine.computeFrame(
                        rawProgress = rawP,
                        direction = dir,
                        miniContainerRect = miniContainer,
                        miniArtworkRect = miniArt,
                        fullContainerRect = fullRect,
                        targetArtworkRect = heroArtwork,
                        miniCornerRadiusPx = miniCornerPx,
                        screenCornerRadiusPx = screenCornerPx,
                        targetArtworkScale = 1f,
                        targetArtworkCornerDp = 12f,
                        densityPxPerDp = density,
                        isDragging = false,
                    )
                    val dyn = MiniPlayerDynamicMorphMath.computeFrame(
                        rawProgress = rawP,
                        direction = dir,
                        miniArtworkRect = miniArt,
                        fullContainerRect = fullRect,
                        screenCornerRadiusPx = screenCornerPx,
                        densityPxPerDp = density,
                        isDragging = false,
                        outerContainerRect = outerFrame.containerRect,
                    )

                    val mustContain = dir == MiniPlayerMorphDirection.COLLAPSING ||
                        rawP < MiniPlayerDynamicMorphMath.ENVELOPE_CLAMP_EXPAND_END_PROGRESS
                    if (mustContain) {
                        val env = outerFrame.containerRect
                        assertTrue(
                            "$label ($dir, p=$rawP) innerCard.left (${dyn.innerCardRect.left}) < env.left (${env.left})",
                            dyn.innerCardRect.left >= env.left - 1e-3f,
                        )
                        assertTrue(
                            "$label ($dir, p=$rawP) innerCard.top (${dyn.innerCardRect.top}) < env.top (${env.top})",
                            dyn.innerCardRect.top >= env.top - 1e-3f,
                        )
                        assertTrue(
                            "$label ($dir, p=$rawP) innerCard.right (${dyn.innerCardRect.right}) > env.right (${env.right})",
                            dyn.innerCardRect.right <= env.right + 1e-3f,
                        )
                        assertTrue(
                            "$label ($dir, p=$rawP) innerCard.bottom (${dyn.innerCardRect.bottom}) > env.bottom (${env.bottom})",
                            dyn.innerCardRect.bottom <= env.bottom + 1e-3f,
                        )
                    }

                    if (label == "regular" && dir == MiniPlayerMorphDirection.COLLAPSING && rawP <= 0.35f) {
                        assertTrue(
                            "Regular collapse innerCard.bottom (${dyn.innerCardRect.bottom}) poked into bottom dock ($regularDockTopPx) at p=$rawP",
                            dyn.innerCardRect.bottom < regularDockTopPx,
                        )
                    }

                    if (dir == MiniPlayerMorphDirection.EXPANDING && rawP in 0.50f..0.75f) {
                        prevExpandCard?.let { prev ->
                            val step = maxOf(
                                abs(dyn.innerCardRect.left - prev.left),
                                abs(dyn.innerCardRect.top - prev.top),
                                abs(dyn.innerCardRect.right - prev.right),
                                abs(dyn.innerCardRect.bottom - prev.bottom),
                            )
                            if (step > maxReleaseStepPx) maxReleaseStepPx = step
                        }
                        prevExpandCard = dyn.innerCardRect
                    }
                }
                if (dir == MiniPlayerMorphDirection.EXPANDING) {
                    assertTrue(
                        "$label expand clamp release across [0.55, 0.72] must have no step jump (maxStep=${maxReleaseStepPx}px)",
                        maxReleaseStepPx <= 28f,
                    )
                }
            }
        }
    }

    @Test
    fun `staggered outerVesselAlpha and miniChromeAlpha eliminate capsule ghosting and initial title overlap`() {
        val regularMiniContainer = Rect(42f, 2040f, 1038f, 2176f)
        val heroArtwork = Rect(84f, 300f, 996f, 1212f)
        fun chromeAt(p: Float, dir: MiniPlayerMorphDirection) = MiniPlayerMorphEngine.computeFrame(
            rawProgress = p,
            direction = dir,
            miniContainerRect = regularMiniContainer,
            miniArtworkRect = miniArtwork,
            fullContainerRect = fullRect,
            targetArtworkRect = heroArtwork,
            miniCornerRadiusPx = 68f,
            screenCornerRadiusPx = screenCornerPx,
            targetArtworkScale = 1f,
            targetArtworkCornerDp = 12f,
            densityPxPerDp = density,
            isDragging = false,
        ).miniChromeAlpha

        // Expand: miniChrome vanishes by p=0.10 while outerVessel is still fading over [0.04, 0.22]
        assertEquals(0f, chromeAt(0.10f, MiniPlayerMorphDirection.EXPANDING), 1e-5f)
        assertTrue(
            "outerVessel must still be fading at p=0.10 when miniChrome finishes",
            MiniPlayerDynamicMorphMath.computeOuterVesselAlpha(0.10f, MiniPlayerMorphDirection.EXPANDING) > 0.5f,
        )
        assertEquals(0f, MiniPlayerDynamicMorphMath.computeOuterVesselAlpha(0.22f, MiniPlayerMorphDirection.EXPANDING), 1e-6f)

        // Collapse: outerVessel stays hidden (0f) above p=0.26 to eliminate giant mid-air grey brick,
        // then emerges across [0.26, 0.08] strictly ahead of dynamic miniChrome starting at p=0.18.
        assertEquals(0f, MiniPlayerDynamicMorphMath.computeOuterVesselAlpha(0.45f, MiniPlayerMorphDirection.COLLAPSING), 1e-6f)
        assertEquals(0f, MiniPlayerDynamicMorphMath.computeOuterVesselAlpha(0.26f, MiniPlayerMorphDirection.COLLAPSING), 1e-6f)
        assertTrue(
            "outerVessel must already be emerging at p=0.20 before dynamic miniChrome starts at p=0.18",
            MiniPlayerDynamicMorphMath.computeOuterVesselAlpha(0.20f, MiniPlayerMorphDirection.COLLAPSING) > 0.2f,
        )
        assertEquals(0f, chromeAt(0.38f, MiniPlayerMorphDirection.COLLAPSING), 1e-5f)
        assertEquals(0.5f, chromeAt(0.25f, MiniPlayerMorphDirection.COLLAPSING), 1e-4f)
        assertEquals(1f, chromeAt(0.12f, MiniPlayerMorphDirection.COLLAPSING), 1e-5f)
        assertEquals(1f, MiniPlayerDynamicMorphMath.computeOuterVesselAlpha(0.08f, MiniPlayerMorphDirection.COLLAPSING), 1e-6f)
    }

    @Test
    fun `expand synchronized centerX and width avoids premature left wall collision and converges both edges in 0_95 to 0_97`() {
        val fixtures = listOf(
            Triple("default-1080x2400", Rect(68f, 2060f, 162f, 2154f), fullRect),
            Triple("s24plus-1080x2340", Rect(82f, 2000f, 170f, 2088f), Rect(0f, 0f, 1080f, 2340f)),
            Triple("compact-1080x2400", Rect(280f, 2222f, 359f, 2301f), fullRect),
        )

        for ((label, miniArt, targetFull) in fixtures) {
            val frame50 = MiniPlayerDynamicMorphMath.computeFrame(
                rawProgress = 0.50f,
                direction = MiniPlayerMorphDirection.EXPANDING,
                miniArtworkRect = miniArt,
                fullContainerRect = targetFull,
                screenCornerRadiusPx = screenCornerPx,
                densityPxPerDp = density,
            )
            assertTrue("$label p=0.50 left (${frame50.innerCardRect.left}) must breathe off left wall", frame50.innerCardRect.left > 40f)
            assertTrue("$label p=0.50 right (${frame50.innerCardRect.right}) must advance symmetrically", frame50.innerCardRect.right < 880f)

            val frame72 = MiniPlayerDynamicMorphMath.computeFrame(
                rawProgress = 0.72f,
                direction = MiniPlayerMorphDirection.EXPANDING,
                miniArtworkRect = miniArt,
                fullContainerRect = targetFull,
                screenCornerRadiusPx = screenCornerPx,
                densityPxPerDp = density,
            )
            assertTrue(
                "$label p=0.72 innerCardRect.left (${frame72.innerCardRect.left}) must stay > 20px (no early left-wall hit)",
                frame72.innerCardRect.left > 20f,
            )

            // Across p in [0, 0.94], left edge never prematurely slams to x = 0
            for (step in 0..94) {
                val p = step / 100f
                val f = MiniPlayerDynamicMorphMath.computeFrame(
                    rawProgress = p,
                    direction = MiniPlayerMorphDirection.EXPANDING,
                    miniArtworkRect = miniArt,
                    fullContainerRect = targetFull,
                    screenCornerRadiusPx = screenCornerPx,
                    densityPxPerDp = density,
                )
                assertTrue(
                    "$label p=$p left (${f.innerCardRect.left}) must not slam into left wall before handoff",
                    f.innerCardRect.left > 0.1f,
                )
            }

            // Both left and right converge synchronously to fullContainerRect within p in [0.95, 0.97]
            var firstLeftFlushP = -1f
            var firstRightFlushP = -1f
            for (step in 900..1000) {
                val p = step / 1000f
                val f = MiniPlayerDynamicMorphMath.computeFrame(
                    rawProgress = p,
                    direction = MiniPlayerMorphDirection.EXPANDING,
                    miniArtworkRect = miniArt,
                    fullContainerRect = targetFull,
                    screenCornerRadiusPx = screenCornerPx,
                    densityPxPerDp = density,
                )
                if (firstLeftFlushP < 0f && abs(f.innerCardRect.left - targetFull.left) <= 0.01f) firstLeftFlushP = p
                if (firstRightFlushP < 0f && abs(f.innerCardRect.right - targetFull.right) <= 0.01f) firstRightFlushP = p
            }
            assertTrue(
                "$label left flush p=$firstLeftFlushP must land in 0.95..0.97",
                firstLeftFlushP in 0.95f..0.97f,
            )
            assertTrue(
                "$label right flush p=$firstRightFlushP must land in 0.95..0.97",
                firstRightFlushP in 0.95f..0.97f,
            )
            assertTrue(
                "$label left ($firstLeftFlushP) and right ($firstRightFlushP) must converge synchronously",
                abs(firstLeftFlushP - firstRightFlushP) <= 0.01f,
            )
        }
    }

    @Test
    fun `expand initial phase p up to 0_16 never penetrates bottom dock across regular and compact modes`() {
        val regularMiniContainer = Rect(42f, 2040f, 1038f, 2176f)
        val regularMiniArtwork = Rect(68f, 2060f, 162f, 2154f)
        val compactMiniContainer = Rect(248f, 2204f, 920f, 2320f)
        val compactMiniArtwork = Rect(280f, 2222f, 359f, 2301f)
        val heroArtwork = Rect(84f, 300f, 996f, 1212f)

        val modes = listOf(
            Triple("regular", regularMiniContainer, regularMiniArtwork),
            Triple("compact", compactMiniContainer, compactMiniArtwork),
        )
        for ((label, miniContainer, miniArt) in modes) {
            val miniCornerPx = miniContainer.height * 0.5f
            for (step in 0..32) {
                val p = step * 0.005f // 0.000f .. 0.160f
                val outer = MiniPlayerMorphEngine.computeFrame(
                    rawProgress = p,
                    direction = MiniPlayerMorphDirection.EXPANDING,
                    miniContainerRect = miniContainer,
                    miniArtworkRect = miniArt,
                    fullContainerRect = fullRect,
                    targetArtworkRect = heroArtwork,
                    miniCornerRadiusPx = miniCornerPx,
                    screenCornerRadiusPx = screenCornerPx,
                    targetArtworkScale = 1f,
                    targetArtworkCornerDp = 12f,
                    densityPxPerDp = density,
                    isDragging = false,
                )
                if (p <= 0.12f + 1e-6f) {
                    assertEquals(
                        "$label outer containerRect.bottom must hold resting dock clearance at p=$p",
                        miniContainer.bottom,
                        outer.containerRect.bottom,
                        1e-3f,
                    )
                }
                for (outerRect in listOf(outer.containerRect, null)) {
                    val dyn = MiniPlayerDynamicMorphMath.computeFrame(
                        rawProgress = p,
                        direction = MiniPlayerMorphDirection.EXPANDING,
                        miniArtworkRect = miniArt,
                        fullContainerRect = fullRect,
                        screenCornerRadiusPx = screenCornerPx,
                        densityPxPerDp = density,
                        outerContainerRect = outerRect,
                    )
                    assertTrue(
                        "$label (outer=${outerRect != null}) innerCardRect.bottom (${dyn.innerCardRect.bottom}) pierced miniContainer.bottom (${miniContainer.bottom}) at p=$p",
                        dyn.innerCardRect.bottom <= miniContainer.bottom + 1e-4f,
                    )
                }
            }
        }
    }

    @Test
    fun `collapse emerges compact outer vessel across 0_26 to 0_08 and coordinates aspect ratio without skinny vertical bar`() {
        assertEquals(0.26f, MiniPlayerDynamicMorphMath.OUTER_VESSEL_COLLAPSE_HIGH, 1e-6f)
        assertEquals(0.08f, MiniPlayerDynamicMorphMath.OUTER_VESSEL_COLLAPSE_LOW, 1e-6f)
        assertEquals(
            "outerVesselAlpha must remain 0f at collapse p=0.45 (no mid-air frosted brick)",
            0f,
            MiniPlayerDynamicMorphMath.computeOuterVesselAlpha(0.45f, MiniPlayerMorphDirection.COLLAPSING),
            1e-6f,
        )
        assertTrue(
            "outerVesselAlpha must be > 0f at collapse p=0.20",
            MiniPlayerDynamicMorphMath.computeOuterVesselAlpha(0.20f, MiniPlayerMorphDirection.COLLAPSING) > 0f,
        )
        assertEquals(
            "outerVesselAlpha must reach 1f by collapse p=0.08",
            1f,
            MiniPlayerDynamicMorphMath.computeOuterVesselAlpha(0.08f, MiniPlayerMorphDirection.COLLAPSING),
            1e-6f,
        )

        val regularMiniContainer = Rect(42f, 2040f, 1038f, 2176f)
        val regularMiniArtwork = Rect(68f, 2060f, 162f, 2154f)
        val compactMiniContainer = Rect(248f, 2204f, 920f, 2320f)
        val compactMiniArtwork = Rect(280f, 2222f, 359f, 2301f)
        val heroArtwork = Rect(84f, 300f, 996f, 1212f)

        for ((label, miniContainer, miniArt) in listOf(
            Triple("regular", regularMiniContainer, regularMiniArtwork),
            Triple("compact", compactMiniContainer, compactMiniArtwork),
        )) {
            for (step in 0..100) {
                val p = step / 100f
                val outer = MiniPlayerMorphEngine.computeFrame(
                    rawProgress = p,
                    direction = MiniPlayerMorphDirection.COLLAPSING,
                    miniContainerRect = miniContainer,
                    miniArtworkRect = miniArt,
                    fullContainerRect = fullRect,
                    targetArtworkRect = heroArtwork,
                    miniCornerRadiusPx = miniContainer.height * 0.5f,
                    screenCornerRadiusPx = screenCornerPx,
                    targetArtworkScale = 1f,
                    targetArtworkCornerDp = 12f,
                    densityPxPerDp = density,
                    isDragging = false,
                )
                val dyn = MiniPlayerDynamicMorphMath.computeFrame(
                    rawProgress = p,
                    direction = MiniPlayerMorphDirection.COLLAPSING,
                    miniArtworkRect = miniArt,
                    fullContainerRect = fullRect,
                    screenCornerRadiusPx = screenCornerPx,
                    densityPxPerDp = density,
                    outerContainerRect = outer.containerRect,
                )
                val aspect = dyn.innerCardRect.width / dyn.innerCardRect.height.coerceAtLeast(1f)
                assertTrue(
                    "$label collapse card must stay balanced (aspect=$aspect >= 0.44) at p=$p",
                    aspect >= 0.44f,
                )
            }
        }
    }

    @Test
    fun `zero-displacement handoff at p=0_94 converges within 3px and keeps max alpha equal to 1 across entire sweep`() {
        val regularMiniContainer = Rect(42f, 2040f, 1038f, 2176f)
        val regularMiniArtwork = Rect(68f, 2060f, 162f, 2154f)
        val compactMiniContainer = Rect(248f, 2204f, 920f, 2320f)
        val compactMiniArtwork = Rect(280f, 2222f, 359f, 2301f)
        val heroArtwork = Rect(84f, 300f, 996f, 1212f)

        for ((label, miniContainer, miniArt) in listOf(
            Triple("regular", regularMiniContainer, regularMiniArtwork),
            Triple("compact", compactMiniContainer, compactMiniArtwork),
        )) {
            val outer = MiniPlayerMorphEngine.computeFrame(
                rawProgress = MiniPlayerDynamicMorphMath.SETTLED_BACKDROP_FADE_START,
                direction = MiniPlayerMorphDirection.EXPANDING,
                miniContainerRect = miniContainer,
                miniArtworkRect = miniArt,
                fullContainerRect = fullRect,
                targetArtworkRect = heroArtwork,
                miniCornerRadiusPx = miniContainer.height * 0.5f,
                screenCornerRadiusPx = screenCornerPx,
                targetArtworkScale = 1f,
                targetArtworkCornerDp = 12f,
                densityPxPerDp = density,
                isDragging = false,
            )
            for (env in listOf(outer.containerRect, null)) {
                val handoffFrame = MiniPlayerDynamicMorphMath.computeFrame(
                    rawProgress = MiniPlayerDynamicMorphMath.SETTLED_BACKDROP_FADE_START,
                    direction = MiniPlayerMorphDirection.EXPANDING,
                    miniArtworkRect = miniArt,
                    fullContainerRect = fullRect,
                    screenCornerRadiusPx = screenCornerPx,
                    densityPxPerDp = density,
                    outerContainerRect = env,
                )
                val maxEdgeErr = maxOf(
                    abs(handoffFrame.innerCardRect.left - fullRect.left),
                    abs(handoffFrame.innerCardRect.top - fullRect.top),
                    abs(handoffFrame.innerCardRect.right - fullRect.right),
                    abs(handoffFrame.innerCardRect.bottom - fullRect.bottom),
                )
                assertTrue(
                    "$label (env=${env != null}) handoff start p=0.94 error (${maxEdgeErr}px) must be < 3px",
                    maxEdgeErr < 3f,
                )
            }
        }

        val probePoints = buildList {
            for (i in 0..1000) add(i / 1000f)
            addAll(listOf(0.94f, 0.96f, 0.9849f, 0.985f, 0.9851f, 0.996f))
        }
        for (p in probePoints) {
            val tall = MiniPlayerDynamicMorphMath.computeTallCardLayerAlpha(p)
            val settled = MiniPlayerDynamicMorphMath.computeSettledBackdropAlpha(p)
            assertEquals(
                "Zero opacity vacuum: max(tallCardLayerAlpha=$tall, settledBackdropAlpha=$settled) must equal 1f at p=$p",
                1f,
                maxOf(tall, settled),
                1e-6f,
            )
        }
    }

    @Test
    fun `vessel backdrop pre-mounts silently at collapse p up to 0_34 honors reduceMotion and fades in edge lens on collapse and drag`() {
        // Silent pre-mount window during dynamic tall-card collapse: p in (0.26, 0.34]
        assertFalse(
            MiniPlayerDynamicMorphMath.shouldMountVesselBackdrop(
                progress = 0.35f,
                direction = MiniPlayerMorphDirection.COLLAPSING,
                isVesselVisibleOwner = true,
                isDynamicTallCardMode = true,
                isDragging = false,
                reduceMotion = false,
            ),
        )
        for (preMountP in listOf(0.34f, 0.30f, 0.26f)) {
            assertEquals(0f, MiniPlayerDynamicMorphMath.computeOuterVesselAlpha(preMountP, MiniPlayerMorphDirection.COLLAPSING), 1e-6f)
            assertTrue(
                "Dynamic collapse must pre-mount vessel backdrop silently at p=$preMountP",
                MiniPlayerDynamicMorphMath.shouldMountVesselBackdrop(
                    progress = preMountP,
                    direction = MiniPlayerMorphDirection.COLLAPSING,
                    isVesselVisibleOwner = true,
                    isDynamicTallCardMode = true,
                    isDragging = false,
                    reduceMotion = false,
                ),
            )
        }
        // Dynamic expand still unmounts once outerVesselAlpha fades out
        assertFalse(
            MiniPlayerDynamicMorphMath.shouldMountVesselBackdrop(
                progress = 0.25f,
                direction = MiniPlayerMorphDirection.EXPANDING,
                isVesselVisibleOwner = true,
                isDynamicTallCardMode = true,
                isDragging = false,
                reduceMotion = false,
            ),
        )

        // reduceMotion suppresses backdrop mount when not dragging, but allows active drag
        for (dynamicMode in listOf(false, true)) {
            assertFalse(
                "reduceMotion + !isDragging must unmount vessel backdrop (dynamic=$dynamicMode)",
                MiniPlayerDynamicMorphMath.shouldMountVesselBackdrop(
                    progress = 0.10f,
                    direction = MiniPlayerMorphDirection.COLLAPSING,
                    isVesselVisibleOwner = true,
                    isDynamicTallCardMode = dynamicMode,
                    isDragging = false,
                    reduceMotion = true,
                ),
            )
            assertTrue(
                "reduceMotion + isDragging may still mount vessel backdrop (dynamic=$dynamicMode)",
                MiniPlayerDynamicMorphMath.shouldMountVesselBackdrop(
                    progress = 0.10f,
                    direction = MiniPlayerMorphDirection.COLLAPSING,
                    isVesselVisibleOwner = true,
                    isDynamicTallCardMode = dynamicMode,
                    isDragging = true,
                    reduceMotion = true,
                ),
            )
        }

        // Static & dynamic spring collapse: 0f at p=0.24, smooth ramp through mid-landing, 1.0f at p=0 and cushion dip p=-0.04
        for (dynamicMode in listOf(false, true)) {
            assertEquals(
                0f,
                MiniPlayerDynamicMorphMath.resolveMorphVesselLensWeight(
                    progress = MiniPlayerDynamicMorphMath.VESSEL_COLLAPSE_LENS_MAX_PROGRESS,
                    opticalLensWeight = 1f,
                    vesselAlpha = 1f,
                    direction = MiniPlayerMorphDirection.COLLAPSING,
                    isDynamicTallCardMode = dynamicMode,
                    isDragging = false,
                ),
                1e-6f,
            )
            val midCollapse = MiniPlayerDynamicMorphMath.resolveMorphVesselLensWeight(
                progress = 0.12f,
                opticalLensWeight = 0.9f,
                vesselAlpha = 1f,
                direction = MiniPlayerMorphDirection.COLLAPSING,
                isDynamicTallCardMode = dynamicMode,
                isDragging = false,
            )
            assertEquals("Mid-landing collapse lens weight (dynamic=$dynamicMode)", 0.45f, midCollapse, 1e-4f)
            assertEquals(
                1f,
                MiniPlayerDynamicMorphMath.resolveMorphVesselLensWeight(
                    progress = 0.0f,
                    opticalLensWeight = 1f,
                    vesselAlpha = 1f,
                    direction = MiniPlayerMorphDirection.COLLAPSING,
                    isDynamicTallCardMode = dynamicMode,
                    isDragging = false,
                ),
                1e-6f,
            )
            assertEquals(
                1f,
                MiniPlayerDynamicMorphMath.resolveMorphVesselLensWeight(
                    progress = -0.04f,
                    opticalLensWeight = 1f,
                    vesselAlpha = 1f,
                    direction = MiniPlayerMorphDirection.COLLAPSING,
                    isDynamicTallCardMode = dynamicMode,
                    isDragging = false,
                ),
                1e-6f,
            )

            // Monotonic C1 collapse fade-in coupled with optical lens weight & outerVesselAlpha
            var prevWeight = 0f
            for (step in 24 downTo 0) {
                val p = step / 100f
                val opt = MiniPlayerMorphEngine.computeVesselOpticalState(p, clipContainer = true, activeOwner = true)
                val alpha = opt.vesselLayerAlpha * if (dynamicMode) {
                    MiniPlayerDynamicMorphMath.computeOuterVesselAlpha(p, MiniPlayerMorphDirection.COLLAPSING)
                } else {
                    1f
                }
                val w = MiniPlayerDynamicMorphMath.resolveMorphVesselLensWeight(
                    progress = p,
                    opticalLensWeight = opt.lensWeight,
                    vesselAlpha = alpha,
                    direction = MiniPlayerMorphDirection.COLLAPSING,
                    isDynamicTallCardMode = dynamicMode,
                    isDragging = false,
                )
                assertTrue("Collapse lens weight must ramp monotonically at p=$p (dynamic=$dynamicMode, prev=$prevWeight, cur=$w)", w >= prevWeight - 1e-6f)
                prevWeight = w
            }
            assertEquals("Collapse lens weight must settle at 1.0f at p=0 (dynamic=$dynamicMode)", 1f, prevWeight, 1e-6f)

            // Programmatic expand stays 0f across entire flight (keeps cold-mount expand free of mid-blur bakes)
            for (expandP in listOf(-0.04f, 0f, 0.05f, 0.12f, 0.24f)) {
                assertEquals(
                    "Programmatic expand must stay 0f at p=$expandP (dynamic=$dynamicMode)",
                    0f,
                    MiniPlayerDynamicMorphMath.resolveMorphVesselLensWeight(
                        progress = expandP,
                        opticalLensWeight = 1f,
                        vesselAlpha = 1f,
                        direction = MiniPlayerMorphDirection.EXPANDING,
                        isDynamicTallCardMode = dynamicMode,
                        isDragging = false,
                    ),
                    1e-6f,
                )
            }

            // Interactive drag (static & dynamic, both directions) locks at 1f at p<=0 and tapers smoothly to 0f at p=0.25
            for (dir in MiniPlayerMorphDirection.entries) {
                assertEquals(
                    0f,
                    MiniPlayerDynamicMorphMath.resolveMorphVesselLensWeight(
                        progress = MiniPlayerDynamicMorphMath.VESSEL_DRAG_LENS_MAX_PROGRESS,
                        opticalLensWeight = 0.5f,
                        vesselAlpha = 1f,
                        direction = dir,
                        isDynamicTallCardMode = dynamicMode,
                        isDragging = true,
                    ),
                    1e-6f,
                )
                assertEquals(
                    1f,
                    MiniPlayerDynamicMorphMath.resolveMorphVesselLensWeight(
                        progress = 0.0f,
                        opticalLensWeight = 1f,
                        vesselAlpha = 1f,
                        direction = dir,
                        isDynamicTallCardMode = dynamicMode,
                        isDragging = true,
                    ),
                    1e-6f,
                )
                assertEquals(
                    1f,
                    MiniPlayerDynamicMorphMath.resolveMorphVesselLensWeight(
                        progress = -0.04f,
                        opticalLensWeight = 1f,
                        vesselAlpha = 1f,
                        direction = dir,
                        isDynamicTallCardMode = dynamicMode,
                        isDragging = true,
                    ),
                    1e-6f,
                )
                val midDragLens = MiniPlayerDynamicMorphMath.resolveMorphVesselLensWeight(
                    progress = 0.125f,
                    opticalLensWeight = 0.9f,
                    vesselAlpha = 1f,
                    direction = dir,
                    isDynamicTallCardMode = dynamicMode,
                    isDragging = true,
                )
                assertEquals("Interactive drag mid lens weight (dynamic=$dynamicMode, dir=$dir)", 0.45f, midDragLens, 1e-4f)
            }

            // reduceMotion = true suppresses non-dragging collapse lens while allowing active drag
            assertEquals(
                0f,
                MiniPlayerDynamicMorphMath.resolveMorphVesselLensWeight(
                    progress = 0.0f,
                    opticalLensWeight = 1f,
                    vesselAlpha = 1f,
                    direction = MiniPlayerMorphDirection.COLLAPSING,
                    isDynamicTallCardMode = dynamicMode,
                    isDragging = false,
                    reduceMotion = true,
                ),
                1e-6f,
            )
            assertEquals(
                1f,
                MiniPlayerDynamicMorphMath.resolveMorphVesselLensWeight(
                    progress = 0.0f,
                    opticalLensWeight = 1f,
                    vesselAlpha = 1f,
                    direction = MiniPlayerMorphDirection.COLLAPSING,
                    isDynamicTallCardMode = dynamicMode,
                    isDragging = true,
                    reduceMotion = true,
                ),
                1e-6f,
            )

            // Low vesselAlpha <= 0.02f, low opticalLensWeight <= 0.002f, and non-finite inputs stay 0f
            for (lowAlpha in listOf(0.02f, 0.01f, 0f, -0.1f)) {
                assertEquals(
                    "Low vesselAlpha=$lowAlpha must stay 0f (dynamic=$dynamicMode)",
                    0f,
                    MiniPlayerDynamicMorphMath.resolveMorphVesselLensWeight(
                        progress = 0.0f,
                        opticalLensWeight = 1f,
                        vesselAlpha = lowAlpha,
                        direction = MiniPlayerMorphDirection.COLLAPSING,
                        isDynamicTallCardMode = dynamicMode,
                        isDragging = false,
                    ),
                    1e-6f,
                )
            }
            assertEquals(
                0f,
                MiniPlayerDynamicMorphMath.resolveMorphVesselLensWeight(
                    progress = 0.0f,
                    opticalLensWeight = 0.002f,
                    vesselAlpha = 1f,
                    direction = MiniPlayerMorphDirection.COLLAPSING,
                    isDynamicTallCardMode = dynamicMode,
                    isDragging = false,
                ),
                1e-6f,
            )
            for (bad in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
                assertEquals(0f, MiniPlayerDynamicMorphMath.resolveMorphVesselLensWeight(bad, 1f, 1f, MiniPlayerMorphDirection.COLLAPSING, dynamicMode, false), 1e-6f)
                assertEquals(0f, MiniPlayerDynamicMorphMath.resolveMorphVesselLensWeight(0f, bad, 1f, MiniPlayerMorphDirection.COLLAPSING, dynamicMode, false), 1e-6f)
                assertEquals(0f, MiniPlayerDynamicMorphMath.resolveMorphVesselLensWeight(0f, 1f, bad, MiniPlayerMorphDirection.COLLAPSING, dynamicMode, false), 1e-6f)
            }
        }
    }

    @Test
    fun `DynamicArtworkSessionCache caches snapshot once per morph session and refreshes on new session or track change`() {
        val cache = DynamicArtworkSessionCache()
        val snapA = MiniPlayerDynamicArtworkSnapshot(posterBitmap = null, meltSpec = null, isActive = true)
        val snapB = MiniPlayerDynamicArtworkSnapshot(posterBitmap = null, meltSpec = null, isActive = false)
        var currentSnap: MiniPlayerDynamicArtworkSnapshot? = snapA
        var snapshotCalls = 0
        var activeCalls = 0
        val snapshotProvider: () -> MiniPlayerDynamicArtworkSnapshot? = {
            snapshotCalls++
            currentSnap
        }
        val activeProvider: () -> Boolean = {
            activeCalls++
            false
        }

        // First expand session: fetched once and reused across repeated mid-flight frames
        assertEquals(snapA, cache.resolve(isMorphActive = true, trackKey = "track-1", snapshotProvider, activeProvider))
        assertEquals(1, snapshotCalls)
        assertTrue(cache.isDynamicActive)

        repeat(5) {
            assertEquals(snapA, cache.resolve(isMorphActive = true, trackKey = "track-1", snapshotProvider, activeProvider))
        }
        assertEquals("Mid-flight frames must reuse cached snapshot without re-querying", 1, snapshotCalls)

        // Settled expanded (isMorphActive = false): keeps cached snapshot stable without re-querying
        assertEquals(snapA, cache.resolve(isMorphActive = false, trackKey = "track-1", snapshotProvider, activeProvider))
        assertEquals(1, snapshotCalls)

        // New collapse session (isMorphActive: false -> true): refreshes once
        currentSnap = snapB
        assertEquals(snapB, cache.resolve(isMorphActive = true, trackKey = "track-1", snapshotProvider, activeProvider))
        assertEquals(2, snapshotCalls)
        assertFalse(cache.isDynamicActive)

        // Mid-collapse frames reuse refreshed snapshot
        assertEquals(snapB, cache.resolve(isMorphActive = true, trackKey = "track-1", snapshotProvider, activeProvider))
        assertEquals(2, snapshotCalls)

        // Track change refreshes immediately
        currentSnap = snapA
        assertEquals(snapA, cache.resolve(isMorphActive = true, trackKey = "track-2", snapshotProvider, activeProvider))
        assertEquals(3, snapshotCalls)
        assertTrue(cache.isDynamicActive)
    }

    @Test
    fun `120Hz programmatic tap expand reaches 95 percent settle time in 275 to 315ms`() {
        val profile = resolveProgrammaticSheetExpandProfile(initialVelocity = 0f)
        val traj = AmJellyPhysics.simulateSpringTrajectory(
            start = 0f,
            target = 1f,
            profile = profile,
            durationSeconds = 1.0f,
            fps = 120,
        )
        val frame95 = traj.indexOfFirst { it >= 0.95f }
        val frameLatch = traj.indexOfFirst { it >= MiniPlayerMorphEngine.SETTLED_HANDOFF_PROGRESS }
        assertTrue("Programmatic expand must reach 95% within 1.0s", frame95 > 0)
        assertTrue("Programmatic expand must reach 99.6% latch within 1.0s", frameLatch > frame95)
        val settle95Ms = frame95 * (1000f / 120f)
        val latchMs = frameLatch * (1000f / 120f)
        assertTrue(
            "120Hz programmatic expand 95% settle time must be in 275..315ms (actual=${settle95Ms}ms)",
            settle95Ms in 275f..315f,
        )
        assertTrue(
            "120Hz programmatic expand 99.6% latch time must be in 365..420ms (actual=${latchMs}ms)",
            latchMs in 365f..420f,
        )
    }

    @Test
    fun `resolveMiniPlayerDynamicMorphIntent and DynamicArtworkSessionCache latch intent and snapshot across drag cancel`() {
        assertEquals(
            MiniPlayerDynamicMorphIntent.EXPAND_FROM_MINI,
            resolveMiniPlayerDynamicMorphIntent(MiniPlayerMorphDirection.EXPANDING, isDragging = false, lastExpandOriginWasDragCancel = false),
        )
        assertEquals(
            MiniPlayerDynamicMorphIntent.EXPAND_FROM_MINI,
            resolveMiniPlayerDynamicMorphIntent(MiniPlayerMorphDirection.EXPANDING, isDragging = true, lastExpandOriginWasDragCancel = false),
        )
        assertEquals(
            MiniPlayerDynamicMorphIntent.COLLAPSE_OR_DRAG_FROM_EXPANDED,
            resolveMiniPlayerDynamicMorphIntent(MiniPlayerMorphDirection.COLLAPSING, isDragging = false, lastExpandOriginWasDragCancel = false),
        )
        assertEquals(
            MiniPlayerDynamicMorphIntent.COLLAPSE_OR_DRAG_FROM_EXPANDED,
            resolveMiniPlayerDynamicMorphIntent(MiniPlayerMorphDirection.COLLAPSING, isDragging = true, lastExpandOriginWasDragCancel = false),
        )
        assertEquals(
            MiniPlayerDynamicMorphIntent.COLLAPSE_OR_DRAG_FROM_EXPANDED,
            resolveMiniPlayerDynamicMorphIntent(MiniPlayerMorphDirection.EXPANDING, isDragging = false, lastExpandOriginWasDragCancel = true),
        )

        val cache = DynamicArtworkSessionCache()
        val firstFrameSnap = MiniPlayerDynamicArtworkSnapshot(posterBitmap = null, meltSpec = null, videoAspectRatio = 0.75f, isActive = true)
        val pausedFrameSnap = MiniPlayerDynamicArtworkSnapshot(posterBitmap = null, meltSpec = null, videoAspectRatio = 0.80f, isActive = true)
        val recordedIntents = mutableListOf<MiniPlayerDynamicMorphIntent>()
        val legacyCalls = intArrayOf(0)
        val legacyProvider: () -> MiniPlayerDynamicArtworkSnapshot? = {
            legacyCalls[0]++
            firstFrameSnap
        }
        val intentProvider: (MiniPlayerDynamicMorphIntent) -> MiniPlayerDynamicArtworkSnapshot? = { intent ->
            recordedIntents += intent
            when (intent) {
                MiniPlayerDynamicMorphIntent.EXPAND_FROM_MINI -> firstFrameSnap
                MiniPlayerDynamicMorphIntent.COLLAPSE_OR_DRAG_FROM_EXPANDED -> pausedFrameSnap
            }
        }
        val activeProvider: () -> Boolean = { true }

        // 1. Fresh expand from MiniPlayer fetches EXPAND_FROM_MINI -> firstFramePoster
        assertEquals(
            firstFrameSnap,
            cache.resolve(
                isMorphActive = true, trackKey = "track-1", snapshotProvider = legacyProvider,
                activeProvider = activeProvider, intent = MiniPlayerDynamicMorphIntent.EXPAND_FROM_MINI,
                intentSnapshotProvider = intentProvider,
            ),
        )
        assertEquals(MiniPlayerDynamicMorphIntent.EXPAND_FROM_MINI, cache.latchedIntent)
        assertEquals(listOf(MiniPlayerDynamicMorphIntent.EXPAND_FROM_MINI), recordedIntents)
        assertEquals("Legacy provider must not be called when intentProvider is present", 0, legacyCalls[0])

        // 2. Settled fullscreen (isMorphActive = false): even a track change must NOT trigger collapse-freeze lookup
        assertEquals(
            firstFrameSnap,
            cache.resolve(
                isMorphActive = false, trackKey = "track-2", snapshotProvider = legacyProvider,
                activeProvider = activeProvider, intent = MiniPlayerDynamicMorphIntent.COLLAPSE_OR_DRAG_FROM_EXPANDED,
                intentSnapshotProvider = intentProvider,
            ),
        )
        assertEquals(1, recordedIntents.size)

        // 3. Downward drag starts from fullscreen -> refreshes once with COLLAPSE_OR_DRAG_FROM_EXPANDED (pausedCurrentFrame)
        assertEquals(
            pausedFrameSnap,
            cache.resolve(
                isMorphActive = true, trackKey = "track-2", snapshotProvider = legacyProvider,
                activeProvider = activeProvider, intent = MiniPlayerDynamicMorphIntent.COLLAPSE_OR_DRAG_FROM_EXPANDED,
                intentSnapshotProvider = intentProvider,
            ),
        )
        assertEquals(MiniPlayerDynamicMorphIntent.COLLAPSE_OR_DRAG_FROM_EXPANDED, cache.latchedIntent)
        assertEquals(2, recordedIntents.size)

        // 4. Drag cancel springs back to expanded (continuous active session): keeps latched pausedCurrentFrame
        // even if caller's direction flips to EXPANDING; zero re-query and zero jump to firstFramePoster!
        assertEquals(
            pausedFrameSnap,
            cache.resolve(
                isMorphActive = true, trackKey = "track-2", snapshotProvider = legacyProvider,
                activeProvider = activeProvider, intent = MiniPlayerDynamicMorphIntent.EXPAND_FROM_MINI,
                intentSnapshotProvider = intentProvider,
            ),
        )
        assertEquals(MiniPlayerDynamicMorphIntent.COLLAPSE_OR_DRAG_FROM_EXPANDED, cache.latchedIntent)
        assertEquals(2, recordedIntents.size)
    }

    @Test
    fun `meltTailAlpha clears early on collapse and blooms smoothly on expand so 30dp thumbnail has no dark block`() {
        // Expand: 0f across [0.00, 0.16], midpoint 0.5f at 0.35, full 1f across [0.54, 1.00]
        assertEquals(0f, MiniPlayerDynamicMorphMath.computeMeltTailAlpha(0.00f, MiniPlayerMorphDirection.EXPANDING), 1e-6f)
        assertEquals(0f, MiniPlayerDynamicMorphMath.computeMeltTailAlpha(0.16f, MiniPlayerMorphDirection.EXPANDING), 1e-6f)
        assertEquals(0.5f, MiniPlayerDynamicMorphMath.computeMeltTailAlpha(0.35f, MiniPlayerMorphDirection.EXPANDING), 1e-4f)
        assertEquals(1f, MiniPlayerDynamicMorphMath.computeMeltTailAlpha(0.54f, MiniPlayerMorphDirection.EXPANDING), 1e-6f)
        assertEquals(1f, MiniPlayerDynamicMorphMath.computeMeltTailAlpha(1.00f, MiniPlayerMorphDirection.EXPANDING), 1e-6f)

        // Collapse: full 1f across [0.86, 1.00] (parity at handoff), midpoint 0.5f at 0.64, 0f across [0.00, 0.42]
        assertEquals(1f, MiniPlayerDynamicMorphMath.computeMeltTailAlpha(1.00f, MiniPlayerMorphDirection.COLLAPSING), 1e-6f)
        assertEquals(1f, MiniPlayerDynamicMorphMath.computeMeltTailAlpha(0.86f, MiniPlayerMorphDirection.COLLAPSING), 1e-6f)
        assertEquals(0.5f, MiniPlayerDynamicMorphMath.computeMeltTailAlpha(0.64f, MiniPlayerMorphDirection.COLLAPSING), 1e-4f)
        assertEquals(0f, MiniPlayerDynamicMorphMath.computeMeltTailAlpha(0.42f, MiniPlayerMorphDirection.COLLAPSING), 1e-6f)
        assertEquals(0f, MiniPlayerDynamicMorphMath.computeMeltTailAlpha(0.00f, MiniPlayerMorphDirection.COLLAPSING), 1e-6f)

        // Monotonic C1 sweep & computeFrame parity across p in [0, 1]
        var prevExp = 0f
        var prevCol = 1f
        for (step in 0..100) {
            val pExp = step / 100f
            val expFrame = MiniPlayerDynamicMorphMath.computeFrame(
                rawProgress = pExp, direction = MiniPlayerMorphDirection.EXPANDING,
                miniArtworkRect = miniArtwork, fullContainerRect = fullRect,
                screenCornerRadiusPx = screenCornerPx, densityPxPerDp = density,
            )
            assertTrue("Expand meltTailAlpha must increase monotonically at p=$pExp", expFrame.meltTailAlpha >= prevExp - 1e-6f)
            assertTrue(expFrame.meltTailAlpha in 0f..1f)
            prevExp = expFrame.meltTailAlpha

            val pCol = (100 - step) / 100f
            val colFrame = MiniPlayerDynamicMorphMath.computeFrame(
                rawProgress = pCol, direction = MiniPlayerMorphDirection.COLLAPSING,
                miniArtworkRect = miniArtwork, fullContainerRect = fullRect,
                screenCornerRadiusPx = screenCornerPx, densityPxPerDp = density,
            )
            assertTrue("Collapse meltTailAlpha must decrease monotonically as p -> 0 at p=$pCol", colFrame.meltTailAlpha <= prevCol + 1e-6f)
            assertTrue(colFrame.meltTailAlpha in 0f..1f)
            prevCol = colFrame.meltTailAlpha
        }

        // NaN safety
        for (dir in MiniPlayerMorphDirection.entries) {
            val safe = MiniPlayerDynamicMorphMath.computeMeltTailAlpha(Float.NaN, dir)
            assertEquals(0f, safe, 1e-6f)
        }
    }

    @Test
    fun `drag cancel and predictive back cancel preserve C0 innerCardRect continuity at p=0_90 and p=0_76 and settle cleanly at p=1`() {
        val manualDispatcher = object : kotlinx.coroutines.CoroutineDispatcher() {
            override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) = Unit
        }
        val state = MiniPlayerSheetState(
            scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + manualDispatcher),
        )
        val regularMiniContainer = Rect(42f, 2040f, 1038f, 2176f)
        val heroArtwork = Rect(84f, 300f, 996f, 1212f)
        val miniCornerPx = regularMiniContainer.height * 0.5f

        fun computeDynamicPair(
            p: Float,
            direction: MiniPlayerMorphDirection = state.geometryDirection,
            isDragging: Boolean = state.isDragging,
            latched: Boolean = state.expandedHandoffLatched,
        ): Pair<MiniPlayerMorphFrame, MiniPlayerDynamicMorphFrame> {
            val outer = MiniPlayerMorphEngine.computeFrame(
                rawProgress = p,
                direction = direction,
                miniContainerRect = regularMiniContainer,
                miniArtworkRect = miniArtwork,
                fullContainerRect = fullRect,
                targetArtworkRect = heroArtwork,
                miniCornerRadiusPx = miniCornerPx,
                screenCornerRadiusPx = screenCornerPx,
                targetArtworkScale = 1f,
                targetArtworkCornerDp = 12f,
                densityPxPerDp = density,
                isDragging = isDragging,
                expandedHandoffLatched = latched,
            )
            val dyn = MiniPlayerDynamicMorphMath.computeFrame(
                rawProgress = p,
                direction = direction,
                miniArtworkRect = miniArtwork,
                fullContainerRect = fullRect,
                screenCornerRadiusPx = screenCornerPx,
                densityPxPerDp = density,
                isDragging = isDragging,
                expandedHandoffLatched = latched,
                outerContainerRect = outer.containerRect,
                miniContainerRect = regularMiniContainer,
                miniCornerRadiusPx = miniCornerPx,
            )
            return outer to dyn
        }

        // 1. Pull-down drag cancel at p = 0.90: innerCardRect and containerRect stay C0-continuous (< 0.01px)
        state.beginInteractiveDrag(fromExpanded = true)
        kotlinx.coroutines.runBlocking { state.snapProgress(0.90f) }
        val (preOuter90, preDyn90) = computeDynamicPair(0.90f)

        state.settleInteractiveDrag(velocityYPxPerSec = 0f, velocityThresholdPxPerSec = 700f)
        assertTrue(state.lastExpandOriginWasDragCancel)
        assertEquals(MiniPlayerMorphDirection.EXPANDING, state.morphDirection)
        assertEquals(MiniPlayerMorphDirection.COLLAPSING, state.geometryDirection)
        val (postOuter90, postDyn90) = computeDynamicPair(0.90f)

        assertEquals(preOuter90.containerRect.top, postOuter90.containerRect.top, 0.01f)
        assertEquals(preDyn90.innerCardRect.left, postDyn90.innerCardRect.left, 0.01f)
        assertEquals(preDyn90.innerCardRect.top, postDyn90.innerCardRect.top, 0.01f)
        assertEquals(preDyn90.innerCardRect.right, postDyn90.innerCardRect.right, 0.01f)
        assertEquals(preDyn90.innerCardRect.bottom, postDyn90.innerCardRect.bottom, 0.01f)
        assertEquals(preDyn90.cardCornerPx, postDyn90.cardCornerPx, 0.01f)
        assertEquals(preDyn90.contentScale, postDyn90.contentScale, 1e-5f)
        assertEquals(preDyn90.contentTranslationX, postDyn90.contentTranslationX, 0.01f)
        assertEquals(preDyn90.contentTranslationY, postDyn90.contentTranslationY, 0.01f)
        assertEquals(preDyn90.outerVesselAlpha, postDyn90.outerVesselAlpha, 1e-6f)
        assertEquals(preDyn90.outerVesselRect.left, postDyn90.outerVesselRect.left, 0.01f)
        assertEquals(preDyn90.outerVesselRect.top, postDyn90.outerVesselRect.top, 0.01f)
        assertEquals(preDyn90.outerVesselRect.right, postDyn90.outerVesselRect.right, 0.01f)
        assertEquals(preDyn90.outerVesselRect.bottom, postDyn90.outerVesselRect.bottom, 0.01f)
        assertEquals(preDyn90.outerVesselCornerPx, postDyn90.outerVesselCornerPx, 0.01f)
        assertEquals(preDyn90.meltTailAlpha, postDyn90.meltTailAlpha, 1e-6f)

        // Regression guard: flipping innerCardRect to EXPANDING at p = 0.90 would teleport > 150px
        val (_, wrongDyn90) = computeDynamicPair(0.90f, direction = MiniPlayerMorphDirection.EXPANDING)
        assertTrue(
            "Regression guard: EXPANDING vs COLLAPSING innerCardRect.top delta at p=0.90 must be > 150px",
            abs(preDyn90.innerCardRect.top - wrongDyn90.innerCardRect.top) > 150f,
        )

        // 2. Predictive-back cancel at p = 0.76 via cancelCollapseToExpanded(): < 0.01px delta
        state.beginInteractiveDrag(fromExpanded = true)
        kotlinx.coroutines.runBlocking { state.snapProgress(0.76f) }
        val (preOuter76, preDyn76) = computeDynamicPair(0.76f)

        state.cancelCollapseToExpanded()
        assertTrue(state.lastExpandOriginWasDragCancel)
        assertEquals(MiniPlayerMorphDirection.EXPANDING, state.morphDirection)
        assertEquals(MiniPlayerMorphDirection.COLLAPSING, state.geometryDirection)
        val (postOuter76, postDyn76) = computeDynamicPair(0.76f)

        assertEquals(preOuter76.containerRect.left, postOuter76.containerRect.left, 0.01f)
        assertEquals(preOuter76.containerRect.top, postOuter76.containerRect.top, 0.01f)
        assertEquals(preOuter76.containerRect.right, postOuter76.containerRect.right, 0.01f)
        assertEquals(preOuter76.containerRect.bottom, postOuter76.containerRect.bottom, 0.01f)
        assertEquals(preDyn76.innerCardRect.left, postDyn76.innerCardRect.left, 0.01f)
        assertEquals(preDyn76.innerCardRect.top, postDyn76.innerCardRect.top, 0.01f)
        assertEquals(preDyn76.innerCardRect.right, postDyn76.innerCardRect.right, 0.01f)
        assertEquals(preDyn76.innerCardRect.bottom, postDyn76.innerCardRect.bottom, 0.01f)
        assertEquals(preDyn76.cardCornerPx, postDyn76.cardCornerPx, 0.01f)

        // 3. Vessel backdrop stays unmounted at p=0.45 (no mid-air slab) and mounts during
        // low-progress drag cancel (p = 0.22 / premount 0.30) matching outerVesselAlpha > 0
        assertFalse(
            MiniPlayerDynamicMorphMath.shouldMountVesselBackdrop(
                progress = 0.45f,
                direction = state.geometryDirection,
                isVesselVisibleOwner = true,
                isDynamicTallCardMode = true,
                isDragging = false,
                reduceMotion = false,
            ),
        )
        assertTrue(
            MiniPlayerDynamicMorphMath.shouldMountVesselBackdrop(
                progress = 0.22f,
                direction = state.geometryDirection,
                isVesselVisibleOwner = true,
                isDynamicTallCardMode = true,
                isDragging = false,
                reduceMotion = false,
            ),
        )

        // 4. Clean p = 1f settle in COLLAPSING geometryDirection (unlatched and latched)
        for (latched in listOf(false, true)) {
            val (settledOuter, settledDyn) = computeDynamicPair(
                p = 1f,
                direction = MiniPlayerMorphDirection.COLLAPSING,
                isDragging = false,
                latched = latched,
            )
            assertEquals(fullRect.left, settledDyn.innerCardRect.left, 0.01f)
            assertEquals(fullRect.top, settledDyn.innerCardRect.top, 0.01f)
            assertEquals(fullRect.right, settledDyn.innerCardRect.right, 0.01f)
            assertEquals(fullRect.bottom, settledDyn.innerCardRect.bottom, 0.01f)
            assertEquals(0f, settledDyn.cardCornerPx, 1e-5f)
            assertEquals(0f, settledDyn.tallCardLayerAlpha, 1e-5f)
            assertEquals(1f, settledDyn.settledBackdropAlpha, 1e-5f)
            assertFalse(settledDyn.clipCard)
            assertEquals(0f, settledOuter.containerCornerRadiusPx, 1e-5f)
            assertEquals(1f, settledOuter.fullContentAlpha, 1e-5f)
        }
    }

    @Test
    fun `collapse innerCardRect converges early to 1_1 square before lower half eliminating grey-mauve slab`() {
        assertEquals(0.92f, MiniPlayerDynamicMorphMath.COLLAPSE_INNER_CONVERGE_END_U, 1e-6f)
        val fixtures = listOf(
            Triple("regular-1080x2400", Rect(42f, 2040f, 1038f, 2176f), Rect(68f, 2060f, 162f, 2154f)) to fullRect,
            Triple("compact-1080x2400", Rect(248f, 2204f, 920f, 2320f), Rect(280f, 2222f, 359f, 2301f)) to fullRect,
            Triple("regular-s24plus", Rect(45f, 1982f, 1035f, 2106f), Rect(79f, 2002f, 163f, 2086f)) to Rect(0f, 0f, 1080f, 2340f),
            Triple("compact-s24plus", Rect(248f, 2140f, 920f, 2264f), Rect(282f, 2160f, 366f, 2244f)) to Rect(0f, 0f, 1080f, 2340f),
        )
        val heroArtwork = Rect(84f, 300f, 996f, 1212f)

        for ((dock, targetFull) in fixtures) {
            val (label, miniContainer, miniArt) = dock
            val d = if ("s24plus" in label) 2.8125f else density
            for (step in 0..100) {
                val p = step / 100f
                val outer = MiniPlayerMorphEngine.computeFrame(
                    rawProgress = p,
                    direction = MiniPlayerMorphDirection.COLLAPSING,
                    miniContainerRect = miniContainer,
                    miniArtworkRect = miniArt,
                    fullContainerRect = targetFull,
                    targetArtworkRect = heroArtwork,
                    miniCornerRadiusPx = miniContainer.height * 0.5f,
                    screenCornerRadiusPx = screenCornerPx,
                    targetArtworkScale = 1f,
                    targetArtworkCornerDp = 12f,
                    densityPxPerDp = d,
                    isDragging = false,
                )
                val dyn = MiniPlayerDynamicMorphMath.computeFrame(
                    rawProgress = p,
                    direction = MiniPlayerMorphDirection.COLLAPSING,
                    miniArtworkRect = miniArt,
                    fullContainerRect = targetFull,
                    screenCornerRadiusPx = screenCornerPx,
                    densityPxPerDp = d,
                    outerContainerRect = outer.containerRect,
                    miniContainerRect = miniContainer,
                    miniCornerRadiusPx = miniContainer.height * 0.5f,
                )
                val hw = dyn.innerCardRect.height / dyn.innerCardRect.width.coerceAtLeast(1f)
                assertTrue("$label collapse must never squash into wide bar (H/W=$hw >= 0.90) at p=$p", hw >= 0.90f)
                if (p <= 0.50f) {
                    assertTrue(
                        "$label collapse H/W ($hw) must reach <= 1.12 by p=$p to eliminate bottom grey-mauve slab",
                        hw <= 1.12f,
                    )
                }
                if (p <= 1f - MiniPlayerDynamicMorphMath.COLLAPSE_INNER_CONVERGE_END_U + 1e-5f) {
                    assertEquals("$label converged left at p=$p", miniArt.left, dyn.innerCardRect.left, 0.01f)
                    assertEquals("$label converged top at p=$p", miniArt.top, dyn.innerCardRect.top, 0.01f)
                    assertEquals("$label converged right at p=$p", miniArt.right, dyn.innerCardRect.right, 0.01f)
                    assertEquals("$label converged bottom at p=$p", miniArt.bottom, dyn.innerCardRect.bottom, 0.01f)
                }
            }
            // Relaxed endU=0.92 keeps the thumbnail gliding smoothly at p=0.14 instead of stalling 6 frames early
            val p14 = MiniPlayerDynamicMorphMath.computeFrame(
                rawProgress = 0.14f,
                direction = MiniPlayerMorphDirection.COLLAPSING,
                miniArtworkRect = miniArt,
                fullContainerRect = targetFull,
                screenCornerRadiusPx = screenCornerPx,
                densityPxPerDp = d,
                miniContainerRect = miniContainer,
                miniCornerRadiusPx = miniContainer.height * 0.5f,
            )
            assertTrue(
                "$label thumbnail must still be gliding smoothly at p=0.14 (w=${p14.innerCardRect.width} > ${miniArt.width})",
                p14.innerCardRect.width > miniArt.width + 2f,
            )
        }
    }
}
