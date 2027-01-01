package com.amplayer.navidrome.core.designsystem.theme

import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AnimatedArtworkTopBorderDetectorTest {

    private fun rgb(r: Int, g: Int, b: Int): Int =
        (0xFF shl 24) or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)

    @Test
    fun `detects 1989-style 3_35 percent cream Polaroid top border with H264 noise and adds AA bleed`() {
        val w = 300
        val h = 300
        val borderRows = 10 // 3.33%
        val pixels = IntArray(w * h) { idx ->
            val x = idx % w
            val y = idx / w
            if (y < borderRows) {
                // Cream #D3CFC3 (211, 207, 195) with slight ±2 H.264 grain
                val grain = ((x + y) % 5) - 2
                rgb(211 + grain, 207 + grain, 195 + grain)
            } else {
                // Blue photographic interior (#5C82A6)
                rgb(92 + (x % 9), 130 + (y % 7), 166)
            }
        }
        val margins = AnimatedArtworkTopBorderDetector.detectUniformVideoEdgeMargins(pixels, w, h)
        assertTrue("Expected top trim ~0.0393, got ${margins.trimTopFraction}", margins.trimTopFraction in 0.036f..0.044f)
        assertEquals("Bottom has no border", 0f, margins.trimBottomFraction, 1e-4f)
        assertTrue(margins.hasTrim)
    }

    @Test
    fun `detects QQ Music 176px solid top and bottom bars and caps strictly at 0_18f per side`() {
        val w = 240
        val h = 1080
        val barRows = 176 // 16.3%
        val pixels = IntArray(w * h) { idx ->
            val y = idx / w
            if (y < barRows || y >= h - barRows) {
                rgb(8, 8, 8)
            } else {
                rgb(120, 90, 145)
            }
        }
        val margins = AnimatedArtworkTopBorderDetector.detectUniformVideoEdgeMargins(pixels, w, h)
        assertTrue("Top bar trim (${margins.trimTopFraction}) should cover 16.3% + AA bleed", margins.trimTopFraction in 0.165f..0.18f)
        assertTrue("Bottom bar trim (${margins.trimBottomFraction}) should cover 16.3% + AA bleed", margins.trimBottomFraction in 0.165f..0.18f)

        // Bar right near cap (~17.8%) must still cap <= 0.18f
        val nearCapH = 200
        val nearCapRows = 35 // 17.5% -> + 0.6% = 18.1% -> capped at 18.0%
        val capPixels = IntArray(120 * nearCapH) { idx ->
            val y = idx / 120
            if (y < nearCapRows) rgb(230, 226, 214) else rgb(40, 70, 110)
        }
        val capped = AnimatedArtworkTopBorderDetector.detectUniformVideoEdgeMargins(capPixels, 120, nearCapH)
        assertEquals(AnimatedArtworkTopBorderDetector.MAX_TRIM_FRACTION, capped.trimTopFraction, 1e-4f)
    }

    @Test
    fun `detects uniform border even when high-contrast textured interior has matching mean RGB`() {
        val w = 160
        val h = 160
        val pixels = IntArray(w * h) { idx ->
            val x = idx % w
            val y = idx / w
            if (y < 10) {
                rgb(128, 128, 128)
            } else {
                // Alternating dark/bright checkerboard whose row mean is still (128, 128, 128)
                if ((x + y) % 2 == 0) rgb(20, 20, 20) else rgb(236, 236, 236)
            }
        }
        val margins = AnimatedArtworkTopBorderDetector.detectUniformVideoEdgeMargins(pixels, w, h)
        assertTrue("Textured interior with matching mean must still trigger step >= 36", margins.trimTopFraction in 0.06f..0.08f)
    }

    @Test
    fun `returns zero cleanly for smooth sky gradients solid covers oversized margins and textured photos`() {
        val w = 200
        val h = 200

        // 1. Smooth vertical sky gradient (#2060B0 -> #B8DCFF)
        val gradient = IntArray(w * h) { idx ->
            val t = (idx / w).toFloat() / (h - 1).toFloat()
            rgb((32 + 152 * t).toInt(), (96 + 124 * t).toInt(), (176 + 79 * t).toInt())
        }
        assertFalse(AnimatedArtworkTopBorderDetector.detectUniformVideoEdgeMargins(gradient, w, h).hasTrim)

        // 2. Pure solid-color cover
        val solid = IntArray(w * h) { rgb(211, 207, 195) }
        assertFalse(AnimatedArtworkTopBorderDetector.detectUniformVideoEdgeMargins(solid, w, h).hasTrim)

        // 3. Textured photograph starting immediately at y = 0
        val photo = IntArray(w * h) { idx ->
            val x = idx % w; val y = idx / w
            rgb((40 + (x * 7 + y * 3) % 180), (60 + (x * 5 + y * 11) % 150), (90 + (x * 13 + y) % 140))
        }
        assertFalse(AnimatedArtworkTopBorderDetector.detectUniformVideoEdgeMargins(photo, w, h).hasTrim)

        // 4. Minimalist album cover with > 22% solid white background around center subject (must NOT trim!)
        val minimalist = IntArray(w * h) { idx ->
            val x = idx % w; val y = idx / w
            if (x in 50..150 && y in 50..150) rgb(25, 25, 25) else rgb(250, 250, 250)
        }
        assertFalse(AnimatedArtworkTopBorderDetector.detectUniformVideoEdgeMargins(minimalist, w, h).hasTrim)

        // 5. Subtle step below threshold (< 36 RGB Euclidean)
        val subtle = IntArray(w * h) { idx ->
            val y = idx / w
            if (y < 10) rgb(150, 150, 150) else rgb(162, 162, 162) // Euclidean = 20.8 < 36
        }
        assertFalse(AnimatedArtworkTopBorderDetector.detectUniformVideoEdgeMargins(subtle, w, h).hasTrim)
    }

    @Test
    fun `computeTrimmedCenterCropTransform proves exact aspect ratio sx ge 1 and zero top or bottom border leak`() {
        val cases = listOf(
            Triple(1280, 1680, 1f) to VideoEdgeMargins(),
            Triple(1080, 1440, 664f / 886f) to VideoEdgeMargins(),
            Triple(1080, 1428, 1.0f) to VideoEdgeMargins(0.04f, 0f),
            Triple(1080, 1680, 1.0f) to VideoEdgeMargins(0.0395f, 0.0395f),
            Triple(1080, 1440, 0.75f) to VideoEdgeMargins(0.168f, 0.168f),
            Triple(1080, 1080, 0.75f) to VideoEdgeMargins(0.05f, 0.02f),
            Triple(1080, 1920, 1.333f) to VideoEdgeMargins(0.08f, 0.04f),
            Triple(1080, 1428, 1.0f) to VideoEdgeMargins(0f, 0f),
        )
        for ((dims, margins) in cases) {
            val (viewW, viewH, videoRatio) = dims
            val viewRatio = viewW.toFloat() / viewH.toFloat()
            val t = AnimatedArtworkTopBorderDetector.computeTrimmedCenterCropTransform(viewW, viewH, videoRatio, margins)

            // 1. Exact aspect preservation: sx / sy == videoRatio / viewRatio
            assertEquals(
                "Aspect ratio mismatch for $dims / $margins",
                videoRatio / viewRatio,
                t.scaleX / t.scaleY,
                1e-4f,
            )
            // 2. Zero horizontal side gap: sx >= 1f
            assertTrue("scaleX (${t.scaleX}) must be >= 1f for $dims / $margins", t.scaleX >= 1f - 1e-5f)
            // 3. Mapped top interior edge y'(trimTop) <= 0
            val yTop = viewH * (0.5f + (margins.sanitizedTop - 0.5f) * t.scaleY) + t.translateYPx
            assertTrue("y'(trimTop)=$yTop must be <= 0 for $dims / $margins", yTop <= 1e-3f)
            // 4. Mapped bottom interior edge y'(1 - trimBottom) >= viewHeight
            val yBot = viewH * (0.5f + (1f - margins.sanitizedBottom - 0.5f) * t.scaleY) + t.translateYPx
            assertTrue("y'(1 - trimBottom)=$yBot must be >= $viewH for $dims / $margins", yBot >= viewH - 1e-3f)
        }

        // Zero margins yields zero vertical translation
        val plain = AnimatedArtworkTopBorderDetector.computeTrimmedCenterCropTransform(1080, 1440, 1.0f, VideoEdgeMargins())
        assertEquals(0f, abs(plain.translateYPx), 1e-5f)
        assertEquals(1.0f / (1080f / 1440f), plain.scaleX, 1e-4f)
        assertEquals(1f, plain.scaleY, 1e-4f)
    }
}
