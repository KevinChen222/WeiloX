package com.amplayer.navidrome.ui.navigation

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import com.amplayer.navidrome.core.jelly.JellyZoomPhase
import com.amplayer.navidrome.core.jelly.JellyZoomTransitionMath
import com.amplayer.navidrome.ui.artwork.resolveAlbumZoomSharedArtworkCornerPx
import com.amplayer.navidrome.ui.artwork.resolveAlbumZoomSharedArtworkRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * Pure-JVM regression tests for Module 2 (Album Detail dynamic artwork collapse fixes A1 & A2):
 * - One-way opaque coverage invariant `1 - (1 - tallAlpha) * (1 - sharedCoverAlpha) == 1.0f`
 *   across the entire dynamic `CLOSING` flight (C0 fades `1 -> 0` over `p in [0.76, 0.46]` above
 *   strictly `1.0f` opaque C2 backing).
 * - Shared `frame.containerRect` geometry for C2 and C0 during dynamic `CLOSING`, guaranteeing
 *   monotonic downward bottom-edge motion (zero `-12 px` upward rebound) and continuous H/W
 *   convergence (zero `1.09 -> 1.01` cliff).
 * - Parked Layer B mount retention during dynamic `CLOSING` to prevent mid-flight `p = 0.24f`
 *   `TextureView` / `releaseOwner(ALBUM)` 1-frame stall.
 */
class AlbumZoomDynamicHandoffMathTest {

    private val fullRect = Rect(0f, 0f, 1080f, 2400f)
    private val heroRect = Rect(175f, 330f, 906f, 1061f)

    @Test
    fun `dynamic CLOSING maintains strict 1_0f combined opacity across all progress and blend levels`() {
        assertEquals(0.76f, DYNAMIC_CLOSE_TALL_OUT_START_OPEN_PROGRESS, 1e-6f)
        assertEquals(0.46f, DYNAMIC_CLOSE_TALL_OUT_END_OPEN_PROGRESS, 1e-6f)

        val blends = floatArrayOf(0f, 0.002f, 0.25f, 0.6f, 1f, Float.NaN, -0.5f, 1.5f)
        for (blend in blends) {
            var prevTall = 0f
            for (step in 0..100) {
                val p = step / 100f
                val tallAlpha = computeAlbumZoomDynamicTallCardAlpha(
                    openProgress = p,
                    dynamicBlend = blend,
                    isOpening = false,
                    isDraggingOrCanceling = false,
                    isClosing = true,
                )
                val sharedCoverAlpha = computeAlbumZoomDynamicSharedCoverAlpha(
                    openProgress = p,
                    dynamicBlend = blend,
                    isOpening = false,
                    isDraggingOrCanceling = false,
                    isClosing = true,
                )
                val combined = 1f - (1f - tallAlpha) * (1f - sharedCoverAlpha)
                assertEquals("C2 must remain strictly 1.0f opaque (blend=$blend, p=$p)", 1f, sharedCoverAlpha, 1e-6f)
                assertEquals("Combined opacity must be strictly 1.0f (blend=$blend, p=$p)", 1f, combined, 1e-6f)
                assertTrue("tallAlpha must be monotonic with openProgress (blend=$blend, p=$p)", tallAlpha >= prevTall - 1e-6f)
                prevTall = tallAlpha
            }
        }

        // Exact endpoints and symmetric midpoint for full dynamic blend
        assertEquals(1f, computeAlbumZoomDynamicTallCardAlpha(1.00f, 1f, false, false, true), 1e-5f)
        assertEquals(1f, computeAlbumZoomDynamicTallCardAlpha(0.76f, 1f, false, false, true), 1e-5f)
        assertEquals(0.5f, computeAlbumZoomDynamicTallCardAlpha(0.61f, 1f, false, false, true), 1e-4f)
        assertEquals(0f, computeAlbumZoomDynamicTallCardAlpha(0.46f, 1f, false, false, true), 1e-5f)
        assertEquals(0f, computeAlbumZoomDynamicTallCardAlpha(0.00f, 1f, false, false, true), 1e-5f)
        assertEquals(0f, computeAlbumZoomDynamicTallCardAlpha(Float.NaN, 1f, false, false, true), 1e-5f)

        // Non-closing phases remain governed by AnimatedArtworkTallCardMorphMath (DRAGGING suppresses C2)
        assertEquals(0f, computeAlbumZoomDynamicSharedCoverAlpha(0.85f, 1f, false, true, false), 1e-5f)
        assertEquals(1f, computeAlbumZoomDynamicTallCardAlpha(0.85f, 1f, false, true, false), 1e-5f)
    }

    @Test
    fun `dynamic CLOSING C2 shares containerRect with C0, moves bottom edge monotonically downward without rebound, and keeps H-over-W continuous`() {
        // Lower-half "Recently Played" 1:1 grid tile where old topAnchored caused a -12px bottom rebound & 1.09->1.01 H/W cliff
        val recentlyPlayedSource = Rect(60f, 1450f, 560f, 1950f)
        var prevHw = Float.POSITIVE_INFINITY
        var prevLowerBottom = Float.NEGATIVE_INFINITY
        var prevTop = Float.NEGATIVE_INFINITY

        for (step in 100 downTo 0) {
            val p = step / 100f
            val baseFrame = JellyZoomTransitionMath.computeFrame(
                rawProgress = p,
                offsetPx = Offset.Zero,
                phase = JellyZoomPhase.CLOSING,
                sourceArtworkRect = recentlyPlayedSource,
                fullViewportRect = fullRect,
                targetHeroArtworkRect = heroRect,
                sourceCornerDp = 12f,
                screenCornerRadiusPx = 108f,
                densityPxPerDp = 3f,
            )
            val frame = refineZoomFrameForHost(
                baseFrame = baseFrame,
                phase = JellyZoomPhase.CLOSING,
                rawProgress = p,
                offsetPx = Offset.Zero,
                sourceRect = recentlyPlayedSource,
                heroRect = heroRect,
                fullRect = fullRect,
                closingOriginRect = null,
                closingOriginCornerPx = null,
                sourceCornerDp = 12f,
                targetHeroCornerDp = 12f,
                densityPxPerDp = 3f,
                settledHandoffLatched = false,
                isHandingOffToNavPush = false,
            )

            val helperRect = resolveAlbumZoomDynamicClosingCoverRect(frame, dynamicBlend = 1f, isClosing = true)
            val sharedRect = resolveAlbumZoomSharedArtworkRect(frame, recentlyPlayedSource, dynamicBlend = 1f, phase = JellyZoomPhase.CLOSING)
            val sharedCornerPx = resolveAlbumZoomSharedArtworkCornerPx(frame, densityPxPerDp = 3f, dynamicBlend = 1f, phase = JellyZoomPhase.CLOSING)

            // C2 and C0 share identical containerRect and outer corner radius (zero double-rounded-corner edge artifact)
            assertEquals("resolveAlbumZoomDynamicClosingCoverRect must equal containerRect at p=$p", frame.containerRect, helperRect)
            assertEquals("resolveAlbumZoomSharedArtworkRect must equal containerRect at p=$p", frame.containerRect, sharedRect)
            assertEquals("Shared cover corner must match containerCornerRadiusPx at p=$p", frame.containerCornerRadiusPx, sharedCornerPx, 1e-4f)

            // Top edge moves strictly downward from 0 -> source.top
            assertTrue("Top edge must move monotonically downward at p=$p (${sharedRect.top} >= $prevTop)", sharedRect.top >= prevTop - 1e-3f)
            prevTop = sharedRect.top

            // Aspect ratio H/W converges monotonically and smoothly with zero cliff
            val hw = sharedRect.height / sharedRect.width.coerceAtLeast(1f)
            assertTrue("H/W must decrease monotonically at p=$p ($hw <= $prevHw)", hw <= prevHw + 1e-4f)
            if (prevHw.isFinite()) {
                assertTrue("H/W must be continuous without cliff at p=$p (delta=${abs(hw - prevHw)})", abs(hw - prevHw) < 0.05f)
            }
            prevHw = hw

            // Across the lower closing flight (p <= 0.26 -> 0.00), bottom edge moves monotonically downward to 1950px (zero -12px rebound)
            if (p <= 0.26f) {
                assertTrue(
                    "Bottom edge must move monotonically downward without upward rebound at p=$p (${sharedRect.bottom} >= $prevLowerBottom)",
                    sharedRect.bottom >= prevLowerBottom - 1e-3f,
                )
                prevLowerBottom = sharedRect.bottom
            }

            if (step == 0) {
                assertEquals("Must converge with 0px error to source card at p=0", recentlyPlayedSource, sharedRect)
            }
        }
        assertEquals(1f, prevHw, 1e-4f)
    }

    @Test
    fun `drag-dismiss dynamic CLOSING also shares containerRect while static CLOSING and dynamic OPENING retain existing rect semantics`() {
        val sourceRect = Rect(60f, 1450f, 560f, 1950f)
        val originRect = Rect(120f, 360f, 960f, 2226f)
        var prevHw = Float.POSITIVE_INFINITY

        for (step in 100 downTo 0) {
            val p = step / 100f
            val offset = Offset((originRect.center.x - sourceRect.center.x) * p, (originRect.center.y - sourceRect.center.y) * p)
            val baseFrame = JellyZoomTransitionMath.computeFrame(
                rawProgress = p,
                offsetPx = offset,
                phase = JellyZoomPhase.CLOSING,
                sourceArtworkRect = sourceRect,
                fullViewportRect = fullRect,
                targetHeroArtworkRect = heroRect,
                sourceCornerDp = 12f,
                screenCornerRadiusPx = 108f,
                densityPxPerDp = 3f,
                closingOriginRect = originRect,
                closingOriginCornerPx = 96f,
            )
            val frame = refineZoomFrameForHost(
                baseFrame = baseFrame,
                phase = JellyZoomPhase.CLOSING,
                rawProgress = p,
                offsetPx = offset,
                sourceRect = sourceRect,
                heroRect = heroRect,
                fullRect = fullRect,
                closingOriginRect = originRect,
                closingOriginCornerPx = 96f,
                sourceCornerDp = 12f,
                targetHeroCornerDp = 12f,
                densityPxPerDp = 3f,
                settledHandoffLatched = false,
                isHandingOffToNavPush = false,
            )

            val dynRect = resolveAlbumZoomSharedArtworkRect(frame, sourceRect, dynamicBlend = 1f, phase = JellyZoomPhase.CLOSING)
            assertEquals(frame.containerRect, dynRect)
            val hw = dynRect.height / dynRect.width.coerceAtLeast(1f)
            assertTrue("Drag-dismiss H/W must decrease monotonically at p=$p ($hw <= $prevHw)", hw <= prevHw + 1e-4f)
            if (prevHw.isFinite()) {
                assertTrue("Drag-dismiss H/W must be continuous at p=$p", abs(hw - prevHw) < 0.06f)
            }
            prevHw = hw

            // Static closing (blend == 0f) and non-closing calls fall back to frame.artworkRect
            assertEquals(frame.artworkRect, resolveAlbumZoomDynamicClosingCoverRect(frame, dynamicBlend = 0f, isClosing = true))
            assertEquals(frame.artworkRect, resolveAlbumZoomDynamicClosingCoverRect(frame, dynamicBlend = 1f, isClosing = false))
            assertEquals(frame.artworkRect, resolveAlbumZoomSharedArtworkRect(frame, sourceRect, dynamicBlend = 0f, phase = JellyZoomPhase.CLOSING))
        }

        // Dynamic OPENING still uses top-anchored square cover rect
        val openFrame = JellyZoomTransitionMath.computeFrame(
            rawProgress = 0.50f,
            offsetPx = Offset.Zero,
            phase = JellyZoomPhase.OPENING,
            sourceArtworkRect = sourceRect,
            fullViewportRect = fullRect,
            targetHeroArtworkRect = heroRect,
            sourceCornerDp = 12f,
            screenCornerRadiusPx = 108f,
            densityPxPerDp = 3f,
        )
        val openRect = resolveAlbumZoomSharedArtworkRect(openFrame, sourceRect, dynamicBlend = 1f, phase = JellyZoomPhase.OPENING)
        assertEquals(openFrame.containerRect.left, openRect.left, 1e-3f)
        assertEquals(openFrame.containerRect.top, openRect.top, 1e-3f)
        assertEquals(openFrame.containerRect.width, openRect.width, 1e-3f)
        assertEquals(openFrame.containerRect.width, openRect.height, 1e-3f)
        assertTrue("OPENING top-anchored height should remain shorter than full container height", openRect.height < openFrame.containerRect.height)
    }

    @Test
    fun `parked Layer B stays mounted throughout dynamic CLOSING past p=0_24f while static CLOSING still unmounts when detail fade ends`() {
        // Non-closing phases always keep detail mounted
        assertTrue(shouldKeepAlbumZoomDetailMounted(isClosing = false, isClosingDetailFadeActive = false, dynamicBlend = 0f, hasDynamicFrame = false))

        // Static closing: unmounts once isClosingDetailFadeActive becomes false
        assertTrue(shouldKeepAlbumZoomDetailMounted(isClosing = true, isClosingDetailFadeActive = true, dynamicBlend = 0f, hasDynamicFrame = false))
        assertFalse(shouldKeepAlbumZoomDetailMounted(isClosing = true, isClosingDetailFadeActive = false, dynamicBlend = 0f, hasDynamicFrame = false))
        assertFalse(shouldKeepAlbumZoomDetailMounted(isClosing = true, isClosingDetailFadeActive = false, dynamicBlend = 1f, hasDynamicFrame = false))
        assertFalse(shouldKeepAlbumZoomDetailMounted(isClosing = true, isClosingDetailFadeActive = false, dynamicBlend = 0.002f, hasDynamicFrame = true))
        assertFalse(shouldKeepAlbumZoomDetailMounted(isClosing = true, isClosingDetailFadeActive = false, dynamicBlend = Float.NaN, hasDynamicFrame = true))

        // Dynamic closing: stays mounted past p=0.24f even after isClosingDetailFadeActive turns false
        assertTrue(isAlbumZoomDynamicClosingActive(isClosing = true, dynamicBlend = 1f, hasDynamicFrame = true))
        assertTrue(shouldKeepAlbumZoomDetailMounted(isClosing = true, isClosingDetailFadeActive = false, dynamicBlend = 1f, hasDynamicFrame = true))
        assertTrue(shouldKeepAlbumZoomDetailMounted(isClosing = true, isClosingDetailFadeActive = false, dynamicBlend = 0.5f, hasDynamicFrame = true))
    }
}
