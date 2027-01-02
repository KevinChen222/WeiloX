package com.amplayer.navidrome.ui.navigation

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import com.amplayer.navidrome.core.jelly.JellyZoomPhase
import com.amplayer.navidrome.core.jelly.JellyZoomTransitionMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AlbumZoomDynamicHandoffMathTest {

    private val viewport = Rect(0f, 0f, 1080f, 2340f)
    private val heroRect = Rect(175f, 330f, 906f, 1061f)

    @Test
    fun `CLOSING keeps C2 opaque (alphaTotal == 1), fades frame over 0_86 to 0_38, clears melt over 0_46 to 0_20, and reuses static detail alpha`() {
        var prevFrame = Float.POSITIVE_INFINITY
        var prevMelt = Float.POSITIVE_INFINITY
        var prevDragFrame = Float.POSITIVE_INFINITY

        for (i in 1000 downTo 0) {
            val p = i / 1000f
            val alphas = evaluateAlbumZoomDynamicHandoff(
                openProgress = p,
                dynamicBlend = 1f,
                isOpening = false,
                isDraggingOrCanceling = false,
                isClosing = true,
            )
            val dragAlphas = evaluateAlbumZoomDynamicHandoff(
                openProgress = p,
                dynamicBlend = 1f,
                isOpening = false,
                isDraggingOrCanceling = false,
                isClosing = true,
                isDragDismissClosing = true,
            )

            // Bottom C2 is ALWAYS 1.0f opaque -> combined SrcOver opacity is identically 1.0f
            assertEquals("C2 sharedCoverAlpha must stay 1.0f at p=$p", 1f, alphas.sharedCoverAlpha, 1e-6f)
            assertEquals("Combined opacity alphaTotal must be 1.0f at p=$p", 1f, alphas.combinedCoverOpacity, 1e-6f)
            assertEquals("Drag C2 sharedCoverAlpha must stay 1.0f at p=$p", 1f, dragAlphas.sharedCoverAlpha, 1e-6f)
            assertEquals("Drag combined opacity must be 1.0f at p=$p", 1f, dragAlphas.combinedCoverOpacity, 1e-6f)
            assertEquals("Normal and drag-dismiss close share unified cadence at p=$p", alphas, dragAlphas)

            // Compatibility wrapper functions stay 100% identical to evaluateAlbumZoomDynamicHandoff
            assertEquals(alphas.dynamicFrameAlpha, computeAlbumZoomDynamicTallCardAlpha(p, 1f, false, false, true), 1e-6f)
            assertEquals(alphas.sharedCoverAlpha, computeAlbumZoomDynamicSharedCoverAlpha(p, 1f, false, false, true), 1e-6f)
            assertEquals(alphas.meltOverlayAlpha, computeAlbumZoomDynamicMeltOverlayAlpha(p, 1f, false, false, true), 1e-6f)
            assertEquals(dragAlphas.dynamicFrameAlpha, computeAlbumZoomDynamicTallCardAlpha(p, 1f, false, false, true, isDragDismissClosing = true), 1e-6f)

            // Monotonic decrease as p descends 1 -> 0
            assertTrue("dynamicFrameAlpha monotonic at p=$p", alphas.dynamicFrameAlpha <= prevFrame + 1e-6f)
            assertTrue("meltOverlayAlpha monotonic at p=$p", alphas.meltOverlayAlpha <= prevMelt + 1e-6f)
            assertTrue("drag dynamicFrameAlpha monotonic at p=$p", dragAlphas.dynamicFrameAlpha <= prevDragFrame + 1e-6f)
            prevFrame = alphas.dynamicFrameAlpha
            prevMelt = alphas.meltOverlayAlpha
            prevDragFrame = dragAlphas.dynamicFrameAlpha

            // Melt tail clears over [0.46, 0.20]
            if (p >= DYNAMIC_CLOSE_MELT_OUT_START_OPEN_PROGRESS) assertEquals(1f, alphas.meltOverlayAlpha, 1e-5f)
            if (p <= DYNAMIC_CLOSE_MELT_OUT_END_OPEN_PROGRESS) assertEquals(0f, alphas.meltOverlayAlpha, 1e-5f)

            // Dynamic frame clears over [0.86, 0.38]; p <= 0.38 is 100% pure sharp C2 cover
            if (p >= DYNAMIC_CLOSE_FRAME_OUT_START_OPEN_PROGRESS) {
                assertEquals(1f, alphas.dynamicFrameAlpha, 1e-5f)
                assertEquals(1f, dragAlphas.dynamicFrameAlpha, 1e-5f)
            }
            if (p <= DYNAMIC_CLOSE_FRAME_OUT_END_OPEN_PROGRESS) {
                assertEquals(0f, alphas.dynamicFrameAlpha, 1e-5f)
                assertEquals(0f, dragAlphas.dynamicFrameAlpha, 1e-5f)
            }
        }

        // Exact midpoint checks (smoothstep(0.5) == 0.5)
        assertEquals(0.5f, evaluateAlbumZoomDynamicHandoff(0.33f, 1f, false, false, true).meltOverlayAlpha, 1e-4f)
        assertEquals(0.5f, evaluateAlbumZoomDynamicHandoff(0.62f, 1f, false, false, true).dynamicFrameAlpha, 1e-4f)
        assertEquals(0.5f, evaluateAlbumZoomDynamicHandoff(0.62f, 1f, false, false, true, isDragDismissClosing = true).dynamicFrameAlpha, 1e-4f)

        // C1 directly reuses static detailContentAlpha with zero early truncation
        for (p in listOf(0.96f, 0.87f, 0.78f, 0.50f, 0.30f)) {
            assertEquals(0.65f, computeAlbumZoomDynamicClosingDetailAlpha(p, 1f, 0.65f), 1e-6f)
            assertEquals(0.65f, computeAlbumZoomDynamicClosingDetailAlpha(p, 0f, 0.65f), 1e-6f)
        }
        assertEquals(0f, computeAlbumZoomDynamicClosingDetailAlpha(0.5f, 1f, Float.NaN), 1e-6f)

        // Closing soft shadow helper remains well-defined
        assertEquals(0f, computeAlbumZoomDynamicClosingShadowAlpha(0.78f, 1f, isClosing = true), 1e-5f)
        assertEquals(0.5f, computeAlbumZoomDynamicClosingShadowAlpha(0.70f, 1f, isClosing = true), 1e-4f)
        assertEquals(1f, computeAlbumZoomDynamicClosingShadowAlpha(0.62f, 1f, isClosing = true), 1e-5f)
        assertEquals(1f, computeAlbumZoomDynamicClosingShadowAlpha(0.40f, 1f, isClosing = true), 1e-5f)
        assertEquals(1f, computeAlbumZoomDynamicClosingShadowAlpha(0.95f, 0f, isClosing = true), 1e-5f)

        // Partial dynamicBlend still keeps alphaTotal == 1.0f everywhere
        for (i in 0..100) {
            val partial = evaluateAlbumZoomDynamicHandoff(i / 100f, 0.5f, false, false, true)
            assertEquals(1f, partial.sharedCoverAlpha, 1e-6f)
            assertEquals(1f, partial.combinedCoverOpacity, 1e-6f)
        }
    }

    @Test
    fun `OPENING keeps alphaTotal == 1 everywhere, fades frame over 0_08 to 0_54 and melt over 0_12 to 0_58`() {
        var prevFrame = -1f
        var prevMelt = -1f

        for (i in 0..1000) {
            val p = i / 1000f
            val alphas = evaluateAlbumZoomDynamicHandoff(
                openProgress = p,
                dynamicBlend = 1f,
                isOpening = true,
                isDraggingOrCanceling = false,
                isClosing = false,
            )

            assertEquals("C2 sharedCoverAlpha must stay 1.0f during OPENING at p=$p", 1f, alphas.sharedCoverAlpha, 1e-6f)
            assertEquals("Combined opacity alphaTotal must be 1.0f during OPENING at p=$p", 1f, alphas.combinedCoverOpacity, 1e-6f)
            assertTrue("dynamicFrameAlpha non-decreasing at p=$p", alphas.dynamicFrameAlpha >= prevFrame - 1e-6f)
            assertTrue("meltOverlayAlpha non-decreasing at p=$p", alphas.meltOverlayAlpha >= prevMelt - 1e-6f)
            prevFrame = alphas.dynamicFrameAlpha
            prevMelt = alphas.meltOverlayAlpha

            if (p <= DYNAMIC_OPEN_FRAME_IN_START_OPEN_PROGRESS) {
                assertEquals("Pure static start through p=0.08 (p=$p)", 0f, alphas.dynamicFrameAlpha, 1e-5f)
                assertEquals("Pure static start has 0 melt through p=0.08 (p=$p)", 0f, alphas.meltOverlayAlpha, 1e-5f)
            }
            if (p >= DYNAMIC_OPEN_FRAME_IN_END_OPEN_PROGRESS) assertEquals(1f, alphas.dynamicFrameAlpha, 1e-5f)
            if (p <= DYNAMIC_OPEN_MELT_IN_START_OPEN_PROGRESS) assertEquals(0f, alphas.meltOverlayAlpha, 1e-5f)
            if (p >= DYNAMIC_OPEN_MELT_IN_END_OPEN_PROGRESS) assertEquals(1f, alphas.meltOverlayAlpha, 1e-5f)
        }

        // Exact midpoint checks
        assertEquals(0.5f, evaluateAlbumZoomDynamicHandoff(0.31f, 1f, true, false, false).dynamicFrameAlpha, 1e-4f)
        assertEquals(0.5f, evaluateAlbumZoomDynamicHandoff(0.35f, 1f, true, false, false).meltOverlayAlpha, 1e-4f)
    }

    @Test
    fun `BUG-A resolveAlbumZoomDynamicMorphCoverRect and CornerPx flush 3 edges to containerRect with monotonic bottom morph, continuous corners, and 0px reversals`() {
        val squareCases = listOf(
            "left-col-card" to Rect(81f, 1500f, 521f, 1940f),
            "right-col-card" to Rect(559f, 1500f, 999f, 1940f),
            "top-row" to Rect(540f, 0f, 880f, 340f),
            "upper-half" to Rect(541f, 407f, 991f, 857f),
            "center" to Rect(360f, 1030f, 700f, 1370f),
            "lower-half" to Rect(54f, 1611f, 504f, 2061f),
            "bottom-row" to Rect(60f, 1980f, 400f, 2320f),
            "plan-480" to Rect(60f, 1500f, 540f, 1980f),
        )
        val density = 2.625f

        for ((name, src) in squareCases) {
            // 1. Normal CLOSING (p: 1.00 -> 0.00): left/right/top strictly flush with containerRect, monotonic W/H, bottom morphs 0.90 -> 0.36
            var prevCloseW = Float.POSITIVE_INFINITY
            var prevCloseH = Float.POSITIVE_INFINITY
            var prevLeft = -Float.MAX_VALUE
            for (step in 100 downTo 0) {
                val p = step / 100f
                val frame = JellyZoomTransitionMath.computeFrame(
                    rawProgress = p, offsetPx = Offset.Zero, phase = JellyZoomPhase.CLOSING,
                    sourceArtworkRect = src, fullViewportRect = viewport, targetHeroArtworkRect = heroRect,
                    sourceCornerDp = 12f, screenCornerRadiusPx = 108f, densityPxPerDp = density,
                    isDynamicFullBleed = true,
                )
                val morph = resolveAlbumZoomDynamicMorphCoverRect(
                    frame = frame, openProgress = p, dynamicBlend = 1f, phase = JellyZoomPhase.CLOSING,
                    fullViewportHeightPx = viewport.height, stageFraction = 0.60f, sourceBoundsInRoot = src,
                )
                val cornerPx = resolveAlbumZoomDynamicMorphCornerPx(
                    frame = frame, openProgress = p, densityPxPerDp = density, dynamicBlend = 1f, phase = JellyZoomPhase.CLOSING,
                )
                // Strictly flush left/right/top to full-bleed containerRect (zero 67.7% heroRect offset!)
                assertEquals("$name close morph.left == container.left at p=$p", frame.containerRect.left, morph.left, 1e-3f)
                assertEquals("$name close morph.right == container.right at p=$p", frame.containerRect.right, morph.right, 1e-3f)
                assertEquals("$name close morph.top == container.top at p=$p", frame.containerRect.top, morph.top, 1e-3f)
                assertTrue("$name close morph.bottom <= container.bottom at p=$p", morph.bottom <= frame.containerRect.bottom + 0.5f)
                // Corner tracks containerCornerRadiusPx continuously across full close
                assertEquals("$name close morphCorner == containerCorner at p=$p", frame.containerCornerRadiusPx, cornerPx, 1e-3f)
                // Monotonic shrink & monotonic left progression (left card never jumps right of src.left!)
                assertTrue("$name close width monotonic at p=$p", morph.width <= prevCloseW + 0.05f)
                assertTrue("$name close height monotonic at p=$p", morph.height <= prevCloseH + 0.05f)
                assertTrue("$name close left monotonic toward src.left at p=$p", morph.left >= prevLeft - 0.05f)
                assertTrue("$name close left never overshoots src.left at p=$p", morph.left <= src.left + 0.05f)
                prevCloseW = morph.width
                prevCloseH = morph.height
                prevLeft = morph.left

                if (p <= DYNAMIC_MORPH_CLOSE_END_OPEN_PROGRESS) {
                    val expectedBottom = minOf(frame.containerRect.bottom, frame.containerRect.top + frame.containerRect.width)
                    assertEquals("$name p=$p <= 0.36 morph hits tileBottom", expectedBottom, morph.bottom, 0.5f)
                }
                if (p >= DYNAMIC_MORPH_CLOSE_START_OPEN_PROGRESS) {
                    val stageRect = resolveAlbumZoomDynamicStageRect(frame, viewport.height, 0.60f)
                    assertEquals("$name p=$p >= 0.90 morph matches stageRect", stageRect, morph)
                }
                if (step == 0) {
                    assertEquals("$name p=0 left matches src", src.left, morph.left, 0.05f)
                    assertEquals("$name p=0 top matches src", src.top, morph.top, 0.05f)
                    assertEquals("$name p=0 right matches src", src.right, morph.right, 0.05f)
                    assertEquals("$name p=0 bottom matches src", src.bottom, morph.bottom, 0.05f)
                }
                if (step == 100) {
                    assertEquals("$name p=1 full width", 1080f, morph.width, 0.5f)
                    assertEquals("$name p=1 full stage height", 1404f, morph.height, 0.5f)
                    assertEquals("$name p=1 screen corner", 108f, cornerPx, 0.5f)
                }

                // Mid-close interruption -> OPENING (reversingFromTightClose = true): exact 0px & 0 alpha continuity
                if (step in listOf(15, 36, 62, 78, 90)) {
                    val revFrame = JellyZoomTransitionMath.computeFrame(
                        rawProgress = p, offsetPx = Offset.Zero, phase = JellyZoomPhase.OPENING,
                        sourceArtworkRect = src, fullViewportRect = viewport, targetHeroArtworkRect = heroRect,
                        sourceCornerDp = 12f, screenCornerRadiusPx = 108f, densityPxPerDp = density,
                        reversingFromTightClose = true, isDynamicFullBleed = true,
                    )
                    val revMorph = resolveAlbumZoomDynamicMorphCoverRect(
                        frame = revFrame, openProgress = p, dynamicBlend = 1f, phase = JellyZoomPhase.OPENING,
                        fullViewportHeightPx = viewport.height, stageFraction = 0.60f, sourceBoundsInRoot = src,
                        reversingFromTightClose = true,
                    )
                    val revCorner = resolveAlbumZoomDynamicMorphCornerPx(
                        frame = revFrame, openProgress = p, densityPxPerDp = density, dynamicBlend = 1f,
                        phase = JellyZoomPhase.OPENING, reversingFromTightClose = true,
                    )
                    assertEquals("$name mid-close reversal 0px morph continuity at p=$p", morph, revMorph)
                    assertEquals("$name mid-close reversal 0px corner continuity at p=$p", cornerPx, revCorner, 1e-4f)
                    val closeAlpha = evaluateAlbumZoomDynamicHandoff(p, 1f, false, false, true)
                    val revAlpha = evaluateAlbumZoomDynamicHandoff(p, 1f, true, false, false, reversingFromTightClose = true)
                    assertEquals("$name mid-close reversal alpha continuity at p=$p", closeAlpha, revAlpha)
                }
            }

            // 2. Fresh OPENING (p: 0.00 -> 1.00): 3 edges flush with containerRect, bottom morphs 0.06 -> 0.58, 0px mid-open reversal
            var prevOpenW = -1f
            var prevOpenH = -1f
            for (step in 0..100) {
                val p = step / 100f
                val openFrame = JellyZoomTransitionMath.computeFrame(
                    rawProgress = p, offsetPx = Offset.Zero, phase = JellyZoomPhase.OPENING,
                    sourceArtworkRect = src, fullViewportRect = viewport, targetHeroArtworkRect = heroRect,
                    sourceCornerDp = 12f, screenCornerRadiusPx = 108f, densityPxPerDp = density,
                    isDynamicFullBleed = true,
                )
                val openMorph = resolveAlbumZoomDynamicMorphCoverRect(
                    frame = openFrame, openProgress = p, dynamicBlend = 1f, phase = JellyZoomPhase.OPENING,
                    fullViewportHeightPx = viewport.height, stageFraction = 0.60f, sourceBoundsInRoot = src,
                )
                val openCorner = resolveAlbumZoomDynamicMorphCornerPx(
                    frame = openFrame, openProgress = p, densityPxPerDp = density, dynamicBlend = 1f, phase = JellyZoomPhase.OPENING,
                )
                assertEquals("$name open morph.left == container.left at p=$p", openFrame.containerRect.left, openMorph.left, 1e-3f)
                assertEquals("$name open morph.right == container.right at p=$p", openFrame.containerRect.right, openMorph.right, 1e-3f)
                assertEquals("$name open morph.top == container.top at p=$p", openFrame.containerRect.top, openMorph.top, 1e-3f)
                assertEquals("$name open morphCorner == containerCorner at p=$p", openFrame.containerCornerRadiusPx, openCorner, 1e-3f)
                assertTrue("$name open width monotonic at p=$p", openMorph.width >= prevOpenW - 0.05f)
                assertTrue("$name open height monotonic at p=$p", openMorph.height >= prevOpenH - 0.05f)
                assertTrue("$name open morph stays inside containerRect at p=$p", openMorph.bottom <= openFrame.containerRect.bottom + 0.5f)
                prevOpenW = openMorph.width
                prevOpenH = openMorph.height

                if (p <= DYNAMIC_MORPH_OPEN_START_OPEN_PROGRESS) {
                    val expectedBottom = minOf(openFrame.containerRect.bottom, openFrame.containerRect.top + openFrame.containerRect.width)
                    assertEquals("$name open p=$p <= 0.06 at tileBottom", expectedBottom, openMorph.bottom, 0.5f)
                }
                if (p >= DYNAMIC_MORPH_OPEN_END_OPEN_PROGRESS) {
                    val stageRect = resolveAlbumZoomDynamicStageRect(openFrame, viewport.height, 0.60f)
                    assertEquals("$name open p=$p >= 0.58 matches stageRect", stageRect, openMorph)
                }

                // Mid-open interruption -> CLOSING (closingFromMidOpen = true): exact 0px & 0 alpha continuity
                if (step in listOf(6, 25, 45, 58, 80)) {
                    val midCloseFrame = JellyZoomTransitionMath.computeFrame(
                        rawProgress = p, offsetPx = Offset.Zero, phase = JellyZoomPhase.CLOSING,
                        sourceArtworkRect = src, fullViewportRect = viewport, targetHeroArtworkRect = heroRect,
                        sourceCornerDp = 12f, screenCornerRadiusPx = 108f, densityPxPerDp = density,
                        closingFromMidOpen = true, isDynamicFullBleed = true,
                    )
                    val midCloseMorph = resolveAlbumZoomDynamicMorphCoverRect(
                        frame = midCloseFrame, openProgress = p, dynamicBlend = 1f, phase = JellyZoomPhase.CLOSING,
                        fullViewportHeightPx = viewport.height, stageFraction = 0.60f, sourceBoundsInRoot = src,
                        closingFromMidOpen = true,
                    )
                    val midCloseCorner = resolveAlbumZoomDynamicMorphCornerPx(
                        frame = midCloseFrame, openProgress = p, densityPxPerDp = density, dynamicBlend = 1f,
                        phase = JellyZoomPhase.CLOSING, closingFromMidOpen = true,
                    )
                    assertEquals("$name mid-open reversal 0px morph continuity at p=$p", openMorph, midCloseMorph)
                    assertEquals("$name mid-open reversal 0px corner continuity at p=$p", openCorner, midCloseCorner, 1e-4f)
                    val openAlpha = evaluateAlbumZoomDynamicHandoff(p, 1f, true, false, false)
                    val midCloseAlpha = evaluateAlbumZoomDynamicHandoff(p, 1f, false, false, true, closingFromMidOpen = true)
                    assertEquals("$name mid-open reversal alpha continuity at p=$p", openAlpha, midCloseAlpha)
                }
            }
        }

        // 3. Drag-dismiss CLOSING (0.82x release): 3 edges flush with containerRect, monotonic W/H, ~1:1 by p=0.30, zero lower tail for p <= 0.28
        val dragSrc = Rect(60f, 1500f, 540f, 1980f)
        val dragOrigin = Rect(97.2f, 210.6f, 982.8f, 2129.4f) // 0.82x of 1080x2340
        var prevDragW = Float.POSITIVE_INFINITY
        var prevDragH = Float.POSITIVE_INFINITY
        for (step in 100 downTo 0) {
            val p = step / 100f
            val dragFrame = JellyZoomTransitionMath.computeFrame(
                rawProgress = p, offsetPx = Offset.Zero, phase = JellyZoomPhase.CLOSING,
                sourceArtworkRect = dragSrc, fullViewportRect = viewport, targetHeroArtworkRect = heroRect,
                sourceCornerDp = 12f, screenCornerRadiusPx = 108f, densityPxPerDp = density,
                closingOriginRect = dragOrigin, closingOriginCornerPx = 96f, isDynamicFullBleed = true,
            )
            val dragMorph = resolveAlbumZoomDynamicMorphCoverRect(
                frame = dragFrame, openProgress = p, dynamicBlend = 1f, phase = JellyZoomPhase.CLOSING,
                fullViewportHeightPx = viewport.height, stageFraction = 0.60f, sourceBoundsInRoot = dragSrc,
                isDragDismissClosing = true,
            )
            assertEquals("Drag morph left flush at p=$p", dragFrame.containerRect.left, dragMorph.left, 1e-3f)
            assertEquals("Drag morph right flush at p=$p", dragFrame.containerRect.right, dragMorph.right, 1e-3f)
            assertEquals("Drag morph top flush at p=$p", dragFrame.containerRect.top, dragMorph.top, 1e-3f)
            assertTrue("Drag morph width must decrease monotonically (zero width pulse) at p=$p", dragMorph.width <= prevDragW + 0.05f)
            assertTrue("Drag morph height must decrease monotonically at p=$p", dragMorph.height <= prevDragH + 0.05f)
            prevDragW = dragMorph.width
            prevDragH = dragMorph.height

            if (step == 36) {
                assertEquals("Drag morph hits exact 1:1 top tile at p=0.36", dragMorph.width, dragMorph.height, 0.5f)
            }
            if (step == 28) {
                assertEquals("Zero dark chin below cover by p=0.28", dragFrame.containerRect.bottom, dragMorph.bottom, 0.5f)
            }
        }
    }

    @Test
    fun `DRAGGING-CANCELING, static blend, stage backing suppression, backdrop freeze gate, and non-finite inputs remain safe`() {
        val dragging = evaluateAlbumZoomDynamicHandoff(0.85f, 1f, false, true, false)
        assertEquals(0f, dragging.sharedCoverAlpha, 1e-6f)
        assertEquals(1f, dragging.dynamicFrameAlpha, 1e-6f)
        assertEquals(1f, dragging.meltOverlayAlpha, 1e-6f)
        assertEquals(1f, dragging.combinedCoverOpacity, 1e-6f)

        // Exact C0 continuity at DRAGGING -> CLOSING finger lift when rawProgress = 1.0f
        val closeRelease = evaluateAlbumZoomDynamicHandoff(1f, 1f, false, false, true, isDragDismissClosing = true)
        assertEquals(dragging.dynamicFrameAlpha, closeRelease.dynamicFrameAlpha, 1e-6f)
        assertEquals(dragging.meltOverlayAlpha, closeRelease.meltOverlayAlpha, 1e-6f)
        assertEquals(1f, closeRelease.sharedCoverAlpha, 1e-6f)
        assertEquals(1f, closeRelease.combinedCoverOpacity, 1e-6f)

        // Static & NaN inputs
        val staticClose = evaluateAlbumZoomDynamicHandoff(0.5f, 0f, false, false, true)
        assertEquals(1f, staticClose.sharedCoverAlpha, 1e-6f)
        assertEquals(0f, staticClose.dynamicFrameAlpha, 1e-6f)
        assertEquals(0f, staticClose.meltOverlayAlpha, 1e-6f)
        assertEquals(1f, staticClose.combinedCoverOpacity, 1e-6f)

        val nanClose = evaluateAlbumZoomDynamicHandoff(Float.NaN, Float.NaN, false, false, true)
        assertEquals(1f, nanClose.sharedCoverAlpha, 1e-6f)
        assertEquals(0f, nanClose.dynamicFrameAlpha, 1e-6f)
        assertEquals(0f, nanClose.meltOverlayAlpha, 1e-6f)

        val nanProgress = evaluateAlbumZoomDynamicHandoff(Float.NaN, 1f, false, false, true)
        assertEquals(1f, nanProgress.sharedCoverAlpha, 1e-6f)
        assertEquals(0f, nanProgress.dynamicFrameAlpha, 1e-6f)
        assertEquals(0f, nanProgress.meltOverlayAlpha, 1e-6f)
        assertEquals(1f, nanProgress.combinedCoverOpacity, 1e-6f)

        // Stage backing suppression: CLOSING & ready DRAG always true; OPENING true only for p < 0.64 (or < 0.99 on reversal); static & frame-less drag always false
        assertFalse(shouldSuppressAlbumDetailDynamicStageBacking(false, false, 0.2f))
        assertFalse(shouldSuppressAlbumDetailDynamicStageBacking(false, false, 0.85f, hasDynamicDragCard = false))
        assertTrue(shouldSuppressAlbumDetailDynamicStageBacking(false, false, 0.85f, hasDynamicDragCard = true))
        assertTrue(shouldSuppressAlbumDetailDynamicStageBacking(true, false, 0.2f))
        assertTrue(shouldSuppressAlbumDetailDynamicStageBacking(false, true, 0.63f))
        assertFalse(shouldSuppressAlbumDetailDynamicStageBacking(false, true, 0.64f))
        assertTrue(shouldSuppressAlbumDetailDynamicStageBacking(false, true, 0.80f, reversingFromTightClose = true))
        assertFalse(shouldSuppressAlbumDetailDynamicStageBacking(false, true, 0.995f, reversingFromTightClose = true))

        // activeGlassBackdrop freeze state:
        // 1. Frozen while OPENING suppressed, 1-frame capture at p >= 0.64 (even when shouldFreeze or isIdleDynamicAtTop), then re-frozen
        val latch = booleanArrayOf(false)
        assertTrue(resolveAlbumDetailBackdropFreezeState(true, isSuppressed = true, isOpeningPhase = true, latch))
        assertTrue(latch[0])
        assertFalse("Must unfreeze for 1 frame right at p=0.64 to capture real Frame-0 poster", resolveAlbumDetailBackdropFreezeState(true, isSuppressed = false, isOpeningPhase = true, latch, isIdleDynamicAtTop = true))
        assertFalse(latch[0])
        assertTrue("Must re-freeze on following frame", resolveAlbumDetailBackdropFreezeState(true, isSuppressed = false, isOpeningPhase = true, latch))
        // 2. BUG-B secondary guard: isSuppressed == true ALWAYS freezes unconditionally (even if shouldFreezeBackdrop == false during crossfade/drag/cancel/close)
        assertTrue("Dynamic DRAGGING/CANCELING/CLOSING freezes unconditionally when suppressed", resolveAlbumDetailBackdropFreezeState(shouldFreezeBackdrop = false, isSuppressed = true, isOpeningPhase = false, latch))
        assertFalse("Non-opening suppression does not arm opening recapture latch", latch[0])
        // 3. WP-3b idle top-bar freeze: settled dynamic at scroll top freezes, immediately unfreezing on scroll or crossfade
        assertTrue("Idle dynamic at scroll top must freeze top-bar backdrop", resolveAlbumDetailBackdropFreezeState(shouldFreezeBackdrop = false, isSuppressed = false, isOpeningPhase = false, latch, isIdleDynamicAtTop = true))
        assertFalse("Scrolling or crossfade immediately unfreezes backdrop", resolveAlbumDetailBackdropFreezeState(shouldFreezeBackdrop = false, isSuppressed = false, isOpeningPhase = false, latch, isIdleDynamicAtTop = false))
    }

    @Test
    fun `BUG-A computeAlbumZoomDynamicBackingAlpha holds shell through p=0_28, clears by p=0_08, opens over 0_04 to 0_40 with exact C0 reversals`() {
        var prevBackClose = Float.POSITIVE_INFINITY
        var prevDragClose = Float.POSITIVE_INFINITY
        var prevOpen = -1f
        for (i in 1000 downTo 0) {
            val p = i / 1000f
            val backClose = computeAlbumZoomDynamicBackingAlpha(p, 1f, isOpening = false, isDraggingOrCanceling = false, isClosing = true)
            val dragClose = computeAlbumZoomDynamicBackingAlpha(p, 1f, isOpening = false, isDraggingOrCanceling = false, isClosing = true, isDragDismissClosing = true)
            assertTrue("Back-close backing alpha monotonic at p=$p", backClose <= prevBackClose + 1e-6f)
            assertTrue("Drag-close backing alpha monotonic at p=$p", dragClose <= prevDragClose + 1e-6f)
            prevBackClose = backClose
            prevDragClose = dragClose

            if (p >= DYNAMIC_CLOSE_BACKING_OUT_START_OPEN_PROGRESS) {
                assertEquals("Solid shell down to p=0.28 (p=$p)", 1f, backClose, 1e-5f)
                assertEquals("Solid drag shell down to p=0.28 (p=$p)", 1f, dragClose, 1e-5f)
            }
            if (p <= DYNAMIC_CLOSE_BACKING_OUT_END_OPEN_PROGRESS) {
                assertEquals("Zero dark chin on landing tail p=$p <= 0.08", 0f, backClose, 1e-5f)
            }
            if (p <= DYNAMIC_DRAG_CLOSE_BACKING_OUT_END_OPEN_PROGRESS) {
                assertEquals("Zero dark chin on drag landing tail p=$p <= 0.08", 0f, dragClose, 1e-5f)
            }

            // Exact 0.000 C0 continuity on mid-close reversal (CLOSING -> OPENING with reversingFromTightClose = true)
            val revFromClose = computeAlbumZoomDynamicBackingAlpha(p, 1f, isOpening = true, isDraggingOrCanceling = false, isClosing = false, reversingFromTightClose = true)
            assertEquals("Exact C0 mid-close reversal continuity at p=$p", backClose, revFromClose, 1e-6f)
        }
        assertEquals(0.5f, computeAlbumZoomDynamicBackingAlpha(0.18f, 1f, false, false, true), 1e-4f)

        for (i in 0..1000) {
            val p = i / 1000f
            val openAlpha = computeAlbumZoomDynamicBackingAlpha(p, 1f, isOpening = true, isDraggingOrCanceling = false, isClosing = false)
            assertTrue("Fresh opening backing alpha non-decreasing at p=$p", openAlpha >= prevOpen - 1e-6f)
            prevOpen = openAlpha
            if (p <= DYNAMIC_OPEN_BACKING_IN_START_OPEN_PROGRESS) {
                assertEquals("Zero early dark frame at opening launch p=$p <= 0.04", 0f, openAlpha, 1e-5f)
            }
            if (p >= DYNAMIC_OPEN_BACKING_IN_END_OPEN_PROGRESS) {
                assertEquals("100% opaque ahead of p=0.64 Layer A->B handoff at p=$p >= 0.40", 1f, openAlpha, 1e-5f)
            }
            // Exact 0.000 C0 continuity on mid-open back press (OPENING -> CLOSING with closingFromMidOpen = true)
            val midOpenClose = computeAlbumZoomDynamicBackingAlpha(p, 1f, isOpening = false, isDraggingOrCanceling = false, isClosing = true, closingFromMidOpen = true)
            assertEquals("Exact C0 mid-open reversal continuity at p=$p", openAlpha, midOpenClose, 1e-6f)
        }
        assertEquals(0.5f, computeAlbumZoomDynamicBackingAlpha(0.22f, 1f, true, false, false), 1e-4f)

        // DRAGGING/CANCELING stay 1f; static (blend=0) always stays 1f; partial blend interpolates; non-finite safe
        assertEquals(1f, computeAlbumZoomDynamicBackingAlpha(0.75f, 1f, false, true, false), 1e-6f)
        assertEquals(1f, computeAlbumZoomDynamicBackingAlpha(0.05f, 0f, false, false, true), 1e-6f)
        assertEquals(1f, computeAlbumZoomDynamicBackingAlpha(0.02f, 0f, true, false, false), 1e-6f)
        assertEquals(0.5f, computeAlbumZoomDynamicBackingAlpha(0.05f, 0.5f, false, false, true), 1e-4f)
        assertEquals(1f, computeAlbumZoomDynamicBackingAlpha(Float.NaN, Float.NaN, false, false, true), 1e-6f)
        assertEquals(0f, computeAlbumZoomDynamicBackingAlpha(Float.NaN, 1f, false, false, true), 1e-6f)
    }

    @Test
    fun `BUG-01 resolveAlbumZoomClosingDetailZIndex places static C1 strictly behind C2 and dynamic C1 above C0`() {
        val staticZ = resolveAlbumZoomClosingDetailZIndex(hasDynamicClosingCard = false)
        val dynamicZ = resolveAlbumZoomClosingDetailZIndex(hasDynamicClosingCard = true)
        assertEquals(0.5f, staticZ, 1e-6f)
        assertEquals(3f, dynamicZ, 1e-6f)
        assertTrue("Static C1 ($staticZ) must sit strictly behind C2 (1f)", staticZ < 1f && staticZ > 0f)
        assertTrue("Dynamic C1 ($dynamicZ) must sit strictly above C0 (2f) and below C3 (4f)", dynamicZ > 2f && dynamicZ < 4f)
    }

    @Test
    fun `BUG-03 computeDynamicCrossfadeBlurDp forms symmetric 3_5dp bell curve and zeroes at ends and under reduceMotion`() {
        // Endpoints & dead-zone are strictly 0dp (razor-sharp start & landing)
        assertEquals(0f, computeDynamicCrossfadeBlurDp(0f), 1e-6f)
        assertEquals(0f, computeDynamicCrossfadeBlurDp(0.04f), 1e-6f)
        assertEquals(0f, computeDynamicCrossfadeBlurDp(0.96f), 1e-6f)
        assertEquals(0f, computeDynamicCrossfadeBlurDp(1f), 1e-6f)
        assertEquals(0f, computeDynamicCrossfadeBlurDp(-0.2f), 1e-6f)
        assertEquals(0f, computeDynamicCrossfadeBlurDp(1.5f), 1e-6f)
        assertEquals(0f, computeDynamicCrossfadeBlurDp(Float.NaN), 1e-6f)
        assertEquals(0f, computeDynamicCrossfadeBlurDp(Float.POSITIVE_INFINITY), 1e-6f)

        // Peak at 0.5 == 3.5dp and symmetric around 0.5
        assertEquals(3.5f, computeDynamicCrossfadeBlurDp(0.5f), 1e-5f)
        assertEquals(2.625f, computeDynamicCrossfadeBlurDp(0.25f), 1e-5f)
        assertEquals(computeDynamicCrossfadeBlurDp(0.25f), computeDynamicCrossfadeBlurDp(0.75f), 1e-5f)
        assertEquals(computeDynamicCrossfadeBlurDp(0.5f), computeDynamicCloseCrossfadeBlurDp(0.5f), 1e-6f)
        assertTrue(computeDynamicCrossfadeBlurDp(0.10f) in 1.0f..1.5f)
        assertTrue(computeDynamicCrossfadeBlurDp(0.5f) > computeDynamicCrossfadeBlurDp(0.3f))

        // Reduce motion disables crossfade blur completely across entire sweep
        for (i in 0..100) {
            assertEquals(0f, computeDynamicCrossfadeBlurDp(i / 100f, reduceMotion = true), 1e-6f)
        }
    }

    @Test
    fun `WS4-A shouldFreezeBrowseBackdropForAlbumZoom freezes idle dynamic at top, pending Frame-0 close, dynamic close top occlusion, and close tail`() {
        val viewportH = 2340f
        val dockH = 528f
        val aboveDockBottom = 1200f
        val behindDockBottom = 2100f

        // 1. SETTLED + idle dynamic at top -> freeze
        assertTrue(
            shouldFreezeBrowseBackdropForAlbumZoom(
                phase = JellyZoomPhase.SETTLED, hasRetiringFlights = false, isHandingOffToNavPush = false,
                activeDetailIdleDynamicAtTop = true, pendingDynamicCloseDismiss = false,
                hasDynamicClosingCard = false, isOffscreenDissolving = false, closeProgress = 1f,
                isUserScrolling = false, targetBottomInHostPx = Float.NaN, viewportHeightPx = viewportH, dockExclusionHeightPx = dockH,
            ),
        )
        // 2. User scrolling immediately unfreezes even if activeDetailIdleDynamicAtTop is true
        assertFalse(
            shouldFreezeBrowseBackdropForAlbumZoom(
                phase = JellyZoomPhase.SETTLED, hasRetiringFlights = false, isHandingOffToNavPush = false,
                activeDetailIdleDynamicAtTop = true, pendingDynamicCloseDismiss = true,
                hasDynamicClosingCard = false, isOffscreenDissolving = false, closeProgress = 1f,
                isUserScrolling = true, targetBottomInHostPx = Float.NaN, viewportHeightPx = viewportH, dockExclusionHeightPx = dockH,
            ),
        )
        // 3. Pending Frame-0 dynamic close stagger keeps Layer 0 frozen even if idle flag cleared
        assertTrue(
            shouldFreezeBrowseBackdropForAlbumZoom(
                phase = JellyZoomPhase.SETTLED, hasRetiringFlights = false, isHandingOffToNavPush = false,
                activeDetailIdleDynamicAtTop = false, pendingDynamicCloseDismiss = true,
                hasDynamicClosingCard = false, isOffscreenDissolving = false, closeProgress = 1f,
                isUserScrolling = false, targetBottomInHostPx = Float.NaN, viewportHeightPx = viewportH, dockExclusionHeightPx = dockH,
            ),
        )
        // 4. Non-dynamic / scrolled SETTLED does NOT freeze
        assertFalse(
            shouldFreezeBrowseBackdropForAlbumZoom(
                phase = JellyZoomPhase.SETTLED, hasRetiringFlights = false, isHandingOffToNavPush = false,
                activeDetailIdleDynamicAtTop = false, pendingDynamicCloseDismiss = false,
                hasDynamicClosingCard = false, isOffscreenDissolving = false, closeProgress = 1f,
                isUserScrolling = false, targetBottomInHostPx = Float.NaN, viewportHeightPx = viewportH, dockExclusionHeightPx = dockH,
            ),
        )
        // 5. Retiring flights or nav-push handoff never freeze
        assertFalse(
            shouldFreezeBrowseBackdropForAlbumZoom(
                phase = JellyZoomPhase.SETTLED, hasRetiringFlights = true, isHandingOffToNavPush = false,
                activeDetailIdleDynamicAtTop = true, pendingDynamicCloseDismiss = false,
                hasDynamicClosingCard = false, isOffscreenDissolving = false, closeProgress = 1f,
                isUserScrolling = false, targetBottomInHostPx = Float.NaN, viewportHeightPx = viewportH, dockExclusionHeightPx = dockH,
            ),
        )
        assertFalse(
            shouldFreezeBrowseBackdropForAlbumZoom(
                phase = JellyZoomPhase.SETTLED, hasRetiringFlights = false, isHandingOffToNavPush = true,
                activeDetailIdleDynamicAtTop = true, pendingDynamicCloseDismiss = false,
                hasDynamicClosingCard = false, isOffscreenDissolving = false, closeProgress = 1f,
                isUserScrolling = false, targetBottomInHostPx = Float.NaN, viewportHeightPx = viewportH, dockExclusionHeightPx = dockH,
            ),
        )
        // 6. Dynamic & static CLOSING stay frozen across the ENTIRE flight (p = 1.0..0.0) until clearState(),
        //    while immediately unfreezing on user scroll or offscreen dissolve.
        for (p in listOf(1.0f, 0.95f, 0.85f, 0.84f, 0.80f, 0.40f, 0.15f, 0.05f, 0.0f)) {
            for (isDynamic in listOf(true, false)) {
                assertTrue(
                    "CLOSING (dynamic=$isDynamic) must keep Layer 0 frozen throughout flight at p=$p",
                    shouldFreezeBrowseBackdropForAlbumZoom(
                        phase = JellyZoomPhase.CLOSING, hasRetiringFlights = false, isHandingOffToNavPush = false,
                        activeDetailIdleDynamicAtTop = false, hasDynamicClosingCard = isDynamic, isOffscreenDissolving = false,
                        closeProgress = p, isUserScrolling = false, targetBottomInHostPx = behindDockBottom,
                        viewportHeightPx = viewportH, dockExclusionHeightPx = dockH,
                    ),
                )
                assertFalse(
                    "User scrolling during CLOSING (dynamic=$isDynamic) must immediately unfreeze at p=$p",
                    shouldFreezeBrowseBackdropForAlbumZoom(
                        phase = JellyZoomPhase.CLOSING, hasRetiringFlights = false, isHandingOffToNavPush = false,
                        activeDetailIdleDynamicAtTop = false, hasDynamicClosingCard = isDynamic, isOffscreenDissolving = false,
                        closeProgress = p, isUserScrolling = true, targetBottomInHostPx = behindDockBottom,
                        viewportHeightPx = viewportH, dockExclusionHeightPx = dockH,
                    ),
                )
            }
        }
        assertFalse(
            shouldFreezeBrowseBackdropForAlbumZoom(
                phase = JellyZoomPhase.CLOSING, hasRetiringFlights = false, isHandingOffToNavPush = false,
                activeDetailIdleDynamicAtTop = false, hasDynamicClosingCard = false, isOffscreenDissolving = true,
                closeProgress = 0.95f, isUserScrolling = false, targetBottomInHostPx = behindDockBottom,
                viewportHeightPx = viewportH, dockExclusionHeightPx = dockH,
            ),
        )
        assertFalse(
            shouldFreezeBrowseBackdropForAlbumZoom(
                phase = JellyZoomPhase.CLOSING, hasRetiringFlights = false, isHandingOffToNavPush = false,
                activeDetailIdleDynamicAtTop = false, hasDynamicClosingCard = true, isOffscreenDissolving = true,
                closeProgress = 0.95f, isUserScrolling = false, targetBottomInHostPx = behindDockBottom,
                viewportHeightPx = viewportH, dockExclusionHeightPx = dockH,
            ),
        )
        // 7. Static close above-dock (p = 0.20) and final landing (p = 0.05) stay frozen when un-scrolled
        assertTrue(
            shouldFreezeBrowseBackdropForAlbumZoom(
                phase = JellyZoomPhase.CLOSING, hasRetiringFlights = false, isHandingOffToNavPush = false,
                activeDetailIdleDynamicAtTop = false, hasDynamicClosingCard = false, isOffscreenDissolving = false,
                closeProgress = 0.20f, isUserScrolling = false, targetBottomInHostPx = aboveDockBottom,
                viewportHeightPx = viewportH, dockExclusionHeightPx = dockH,
            ),
        )
        assertTrue(
            shouldFreezeBrowseBackdropForAlbumZoom(
                phase = JellyZoomPhase.CLOSING, hasRetiringFlights = false, isHandingOffToNavPush = false,
                activeDetailIdleDynamicAtTop = false, hasDynamicClosingCard = false, isOffscreenDissolving = false,
                closeProgress = 0.05f, isUserScrolling = false, targetBottomInHostPx = behindDockBottom,
                viewportHeightPx = viewportH, dockExclusionHeightPx = dockH,
            ),
        )
        // 8. OPENING / DRAGGING / CANCELING never freeze Layer 0
        for (phase in listOf(JellyZoomPhase.OPENING, JellyZoomPhase.DRAGGING, JellyZoomPhase.CANCELING)) {
            assertFalse(
                shouldFreezeBrowseBackdropForAlbumZoom(
                    phase = phase, hasRetiringFlights = false, isHandingOffToNavPush = false,
                    activeDetailIdleDynamicAtTop = true, hasDynamicClosingCard = true, isOffscreenDissolving = false,
                    closeProgress = 0.95f, isUserScrolling = false, targetBottomInHostPx = aboveDockBottom,
                    viewportHeightPx = viewportH, dockExclusionHeightPx = dockH,
                ),
            )
        }
    }

    @Test
    fun `WS4-C shouldKeepAlbumDetailMountedDuringClose defers dynamic unmount until settle while preserving static and dissolve unmount`() {
        // Non-closing phases always stay mounted
        assertTrue(shouldKeepAlbumDetailMountedDuringClose(isClosing = false, isClosingDetailFadeActive = false, hasDynamicClosingCard = false, isOffscreenDissolving = false))
        // Active fade stays mounted for both static and dynamic
        assertTrue(shouldKeepAlbumDetailMountedDuringClose(isClosing = true, isClosingDetailFadeActive = true, hasDynamicClosingCard = false, isOffscreenDissolving = false))
        assertTrue(shouldKeepAlbumDetailMountedDuringClose(isClosing = true, isClosingDetailFadeActive = true, hasDynamicClosingCard = true, isOffscreenDissolving = false))
        // Dynamic non-dissolving stays parked & mounted after fade ends (eliminates mid-flight TextureView release spike)
        assertTrue(shouldKeepAlbumDetailMountedDuringClose(isClosing = true, isClosingDetailFadeActive = false, hasDynamicClosingCard = true, isOffscreenDissolving = false))
        // Static and offscreen-dissolving unmount immediately once fade ends
        assertFalse(shouldKeepAlbumDetailMountedDuringClose(isClosing = true, isClosingDetailFadeActive = false, hasDynamicClosingCard = false, isOffscreenDissolving = false))
        assertFalse(shouldKeepAlbumDetailMountedDuringClose(isClosing = true, isClosingDetailFadeActive = false, hasDynamicClosingCard = true, isOffscreenDissolving = true))
    }

    @Test
    fun `WS4-C and B2-b computeEffectiveAlbumZoomUnderlayBlurDp skips blur for p at or above 0_94 and preserves continuity elsewhere`() {
        // Near-full-occlusion CLOSING (p >= 0.94f) skips mochiBlur FBO cold-start
        for (p in listOf(1.0f, 0.99f, 0.95f, 0.94f)) {
            assertEquals(
                "Expected 0f blur for occluded CLOSING at p=$p",
                0f,
                computeEffectiveAlbumZoomUnderlayBlurDp(
                    isActive = true, phase = JellyZoomPhase.CLOSING, isHandingOffToNavPush = false,
                    progress = p, dissolveAlpha = 1.0f, reduceMotion = false,
                ),
                1e-5f,
            )
        }
        // Below 0.94f (edges uncovering) delegates directly to computeAlbumZoomUnderlayBlurDp
        assertEquals(
            computeAlbumZoomUnderlayBlurDp(true, JellyZoomPhase.CLOSING, false, 0.93f, 1f, false),
            computeEffectiveAlbumZoomUnderlayBlurDp(true, JellyZoomPhase.CLOSING, false, 0.93f, 1f, false),
            1e-5f,
        )
        assertTrue(
            computeEffectiveAlbumZoomUnderlayBlurDp(true, JellyZoomPhase.CLOSING, false, 0.93f, 1f, false) > 5f,
        )
        // Non-zero drag offset or active retiring flight or offscreen dissolve still blurs normally
        assertTrue(
            computeEffectiveAlbumZoomUnderlayBlurDp(
                isActive = true, phase = JellyZoomPhase.CLOSING, isHandingOffToNavPush = false,
                progress = 1.0f, dissolveAlpha = 1.0f, reduceMotion = false, offsetPx = Offset(12f, 0f),
            ) > 6f,
        )
        assertTrue(
            computeEffectiveAlbumZoomUnderlayBlurDp(
                isActive = true, phase = JellyZoomPhase.CLOSING, isHandingOffToNavPush = false,
                progress = 1.0f, dissolveAlpha = 1.0f, reduceMotion = false, retiringUnderlayFactor = 0.5f,
            ) > 6f,
        )
        assertTrue(
            computeEffectiveAlbumZoomUnderlayBlurDp(
                isActive = true, phase = JellyZoomPhase.OPENING, isHandingOffToNavPush = false,
                progress = 1.0f, dissolveAlpha = 1.0f, reduceMotion = false,
            ) > 6f,
        )
    }
}
