package com.amplayer.navidrome.core.designsystem.components

import com.amplayer.navidrome.core.designsystem.theme.AnimatedArtworkTopBorderDetector
import com.amplayer.navidrome.core.designsystem.theme.VideoEdgeMargins
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.roundToInt

class AnimatedArtworkMeltVisualsTest {

    @Test
    fun `resolveEffectiveFrozenFrameAspectRatio prefers explicit valid videoAspectRatio over rounded bitmap ratio`() {
        // 361x480 has 1px integer downscale rounding (0.75208f), explicit 0.75f must win
        val explicit = resolveEffectiveFrozenFrameAspectRatio(
            bitmapWidth = 361,
            bitmapHeight = 480,
            videoAspectRatio = 0.75f,
        )
        assertEquals(0.75f, explicit ?: -1f, 1e-6f)

        // Null / invalid explicit ratio falls back to bitmap ratio
        assertEquals(
            720f / 960f,
            resolveEffectiveFrozenFrameAspectRatio(720, 960, null) ?: -1f,
            1e-6f,
        )
        assertEquals(
            720f / 960f,
            resolveEffectiveFrozenFrameAspectRatio(720, 960, Float.NaN) ?: -1f,
            1e-6f,
        )
        assertEquals(
            720f / 960f,
            resolveEffectiveFrozenFrameAspectRatio(720, 960, 0.01f) ?: -1f,
            1e-6f,
        )
        assertNull(resolveEffectiveFrozenFrameAspectRatio(0, 960, null))
    }

    @Test
    fun `computeFrozenFrameShaderTransform is algebraically identical to TextureView applyCenterCropTransform`() {
        val cases = listOf(
            // (viewW, viewH, bmpW, bmpH, videoAspectRatio, margins)
            arrayOf(1080f, 1498f, 720, 960, 0.75f, VideoEdgeMargins()),
            arrayOf(1080f, 1498f, 361, 480, 0.75f, VideoEdgeMargins()),
            arrayOf(1080f, 1498f, 1080, 1080, 1.0f, VideoEdgeMargins()),
            arrayOf(1080f, 1498f, 720, 960, 0.75f, VideoEdgeMargins(trimTopFraction = 0.06f, trimBottomFraction = 0f)),
            arrayOf(1080f, 1498f, 720, 960, 0.75f, VideoEdgeMargins(trimTopFraction = 0.04f, trimBottomFraction = 0.05f)),
            arrayOf(1080f, 1498f, 540, 960, 0.5625f, VideoEdgeMargins(trimTopFraction = 0.03f, trimBottomFraction = 0.02f)),
            arrayOf(1080f, 1080f, 720, 960, null, VideoEdgeMargins(trimTopFraction = 0.05f, trimBottomFraction = 0.01f)),
        )

        val uvSamples = listOf(0f, 0.25f, 0.5f, 0.75f, 1f)
        for (case in cases) {
            val viewW = case[0] as Float
            val viewH = case[1] as Float
            val bmpW = case[2] as Int
            val bmpH = case[3] as Int
            val videoAspect = case[4] as Float?
            val margins = case[5] as VideoEdgeMargins

            val shaderTransform = computeFrozenFrameShaderTransform(
                viewWidth = viewW,
                viewHeight = viewH,
                bitmapWidth = bmpW,
                bitmapHeight = bmpH,
                videoAspectRatio = videoAspect,
                edgeMargins = margins,
            )
            val effectiveRatio = videoAspect ?: (bmpW.toFloat() / bmpH.toFloat())
            val expectedTrim = AnimatedArtworkTopBorderDetector.computeTrimmedCenterCropTransform(
                viewWidth = viewW.roundToInt(),
                viewHeight = viewH.roundToInt(),
                videoAspectRatio = effectiveRatio,
                margins = margins,
            )
            assertEquals(expectedTrim, shaderTransform.trim)

            for (u in uvSamples) {
                for (v in uvSamples) {
                    val (mappedX, mappedY) = shaderTransform.mapBitmapPoint(u * bmpW, v * bmpH)
                    // FeatheredAnimatedArtworkView.applyCenterCropTransform maps normalized TextureView
                    // point (u * viewW, v * viewH) around pivot (viewW/2, viewH/2) + postTranslate(0, ty).
                    val tvX = (u * viewW - viewW * 0.5f) * expectedTrim.scaleX + viewW * 0.5f
                    val tvY = (v * viewH - viewH * 0.5f) * expectedTrim.scaleY + viewH * 0.5f + expectedTrim.translateYPx
                    assertEquals("X mismatch for u=$u v=$v", tvX, mappedX, 1e-3f)
                    assertEquals("Y mismatch for u=$u v=$v", tvY, mappedY, 1e-3f)
                }
            }
        }
    }

    @Test
    fun `computeFrozenFrameShaderTransform pushes trimmed edge strips completely outside viewport and preserves aspect`() {
        val margins = VideoEdgeMargins(trimTopFraction = 0.06f, trimBottomFraction = 0.02f)
        val viewW = 1080f
        val viewH = 1498f
        val bmpW = 720
        val bmpH = 960
        val transform = computeFrozenFrameShaderTransform(
            viewWidth = viewW,
            viewHeight = viewH,
            bitmapWidth = bmpW,
            bitmapHeight = bmpH,
            videoAspectRatio = 0.75f,
            edgeMargins = margins,
        )

        // Uniform pixel scale when videoAspectRatio matches bitmap aspect
        assertEquals(transform.scaleX, transform.scaleY, 1e-4f)

        // Top trimmed seam maps at or above y = 0; bottom trimmed seam maps at or below y = viewH
        val (_, topEdgeY) = transform.mapBitmapPoint(bmpW * 0.5f, margins.sanitizedTop * bmpH)
        val (_, bottomEdgeY) = transform.mapBitmapPoint(bmpW * 0.5f, (1f - margins.sanitizedBottom) * bmpH)
        assertTrue("Top trim seam ($topEdgeY) must be <= 0", topEdgeY <= 0.01f)
        assertTrue("Bottom trim seam ($bottomEdgeY) must be >= $viewH", bottomEdgeY >= viewH - 0.01f)
    }

    @Test
    fun `computeFrozenFrameShaderTransform returns safe identity on non-positive or non-finite inputs`() {
        val invalid = computeFrozenFrameShaderTransform(
            viewWidth = Float.NaN,
            viewHeight = 1498f,
            bitmapWidth = 720,
            bitmapHeight = 960,
        )
        assertEquals(1f, invalid.scaleX, 1e-6f)
        assertEquals(1f, invalid.scaleY, 1e-6f)
        assertEquals(0f, invalid.translateX, 1e-6f)
        assertEquals(0f, invalid.translateY, 1e-6f)
    }

    @Test
    fun `buildInverseFeatherBackingStopColors matches 1 minus FEATHER_STOP_ALPHAS and preserves RGB`() {
        val backingRgb = 0x585185
        val backingArgb = (0xFF shl 24) or backingRgb
        val stops = buildInverseFeatherBackingStopColors(backingArgb)
        val featherAlphas = com.amplayer.navidrome.core.designsystem.theme.AnimatedArtworkEdgeSampler.FEATHER_STOP_ALPHAS
        assertEquals(featherAlphas.size, stops.size)
        for (i in featherAlphas.indices) {
            val expectedAlpha = ((1f - featherAlphas[i]) * 255f + 0.5f).toInt().coerceIn(0, 255)
            val actualAlpha = (stops[i] ushr 24) and 0xFF
            val actualRgb = stops[i] and 0x00FFFFFF
            assertEquals("Inverse alpha mismatch at stop $i", expectedAlpha, actualAlpha)
            assertEquals("RGB mismatch at stop $i", backingRgb, actualRgb)
        }
        // Top of feather band is 0% backing (100% bitmap); bottom >= 0.95 is 100% opaque backing.
        assertEquals(0, (stops.first() ushr 24) and 0xFF)
        assertEquals(255, (stops.last() ushr 24) and 0xFF)
    }
}
