package com.amplayer.navidrome.core.liquidglass.optics

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiquidProgressiveBlurTest {

    @Test
    fun `computeProgressiveTopBlurSpec disables blur on zero, tiny, or non-finite inputs`() {
        val invalid = listOf(
            Triple(0f, 240f, 36f),
            Triple(1080f, 0f, 36f),
            Triple(3f, 240f, 36f),
            Triple(1080f, 2f, 36f),
            Triple(1080f, 240f, 0f),
            Triple(1080f, 240f, -12f),
            Triple(Float.NaN, 240f, 36f),
            Triple(1080f, Float.POSITIVE_INFINITY, 36f),
            Triple(1080f, 240f, Float.NaN),
        )
        invalid.forEach { (w, h, r) ->
            val spec = computeProgressiveTopBlurSpec(w, h, r)
            assertFalse("Expected inactive spec for ($w, $h, $r)", spec.active)
        }
    }

    @Test
    fun `computeProgressiveTopBlurSpec selects 0_5x half-res with bottom apron for standard top bars`() {
        // 1080x280px top scrim at 3x density with 12dp (36px) blur radius
        val spec = computeProgressiveTopBlurSpec(
            widthPx = 1080f,
            heightPx = 280f,
            maxBlurRadiusPx = 36f,
        )
        assertTrue(spec.active)
        assertEquals(0.5f, spec.samplingScale, 1e-4f)
        assertEquals(540, spec.scaledWidth)
        assertEquals(140, spec.scaledActiveHeight)
        assertTrue("Bottom apron must be >= 2px to cover downward Gaussian taps", spec.scaledBottomPad >= 2)
        assertEquals(spec.scaledActiveHeight + spec.scaledBottomPad, spec.layerHeight)
        assertTrue("Expected full 17-tap kernel for large sigma", !spec.useFastKernel)
        assertTrue(spec.scaledMaxSigma > 8f && spec.scaledMaxSigma < 15f)
    }

    @Test
    fun `computeProgressiveTopBlurSpec stays at 1_0x and fast kernel for small blur radii`() {
        val spec = computeProgressiveTopBlurSpec(
            widthPx = 720f,
            heightPx = 160f,
            maxBlurRadiusPx = 4f,
        )
        assertTrue(spec.active)
        assertEquals(1.0f, spec.samplingScale, 1e-4f)
        assertEquals(720, spec.scaledWidth)
        assertEquals(160, spec.scaledActiveHeight)
        assertTrue(spec.useFastKernel)
    }

    @Test
    fun `evaluateProgressiveTopBlurMask decreases monotonically from 1 at top to 0 at bottom`() {
        assertEquals(1f, evaluateProgressiveTopBlurMask(0f), 1e-5f)
        assertEquals(0.5f, evaluateProgressiveTopBlurMask(0.5f), 1e-5f)
        assertEquals(0f, evaluateProgressiveTopBlurMask(1f), 1e-5f)
        assertEquals(1f, evaluateProgressiveTopBlurMask(-0.5f), 1e-5f)
        assertEquals(0f, evaluateProgressiveTopBlurMask(1.5f), 1e-5f)
        assertEquals(0f, evaluateProgressiveTopBlurMask(Float.NaN), 1e-5f)

        var prev = evaluateProgressiveTopBlurMask(0f)
        for (i in 1..100) {
            val t = i / 100f
            val cur = evaluateProgressiveTopBlurMask(t)
            assertTrue("Expected monotonic decrease at t=$t ($cur <= $prev)", cur <= prev + 1e-6f)
            prev = cur
        }
    }

    @Test
    fun `evaluateProgressiveTopEdgeAlpha stays opaque across top 72 percent then feathers cleanly to 0`() {
        assertEquals(1f, evaluateProgressiveTopEdgeAlpha(0f), 1e-5f)
        assertEquals(1f, evaluateProgressiveTopEdgeAlpha(0.5f), 1e-5f)
        assertEquals(1f, evaluateProgressiveTopEdgeAlpha(PROGRESSIVE_TOP_EDGE_FEATHER_START), 1e-5f)
        assertEquals(0f, evaluateProgressiveTopEdgeAlpha(1f), 1e-5f)
        assertEquals(0f, evaluateProgressiveTopEdgeAlpha(1.2f), 1e-5f)
        assertEquals(0f, evaluateProgressiveTopEdgeAlpha(Float.NaN), 1e-5f)

        val midFeather = (PROGRESSIVE_TOP_EDGE_FEATHER_START + 1f) * 0.5f
        assertEquals(0.5f, evaluateProgressiveTopEdgeAlpha(midFeather), 1e-4f)

        var prev = 1f
        for (i in 72..100) {
            val t = i / 100f
            val cur = evaluateProgressiveTopEdgeAlpha(t)
            assertTrue("Expected monotonic feather decrease at t=$t", cur <= prev + 1e-6f)
            prev = cur
        }
    }

    @Test
    fun `buildProgressiveTopBlurAgsl emits normalized bilinear-paired Gaussian kernels`() {
        for (halfTaps in listOf(8, 16)) {
            val agsl = buildProgressiveTopBlurAgsl(halfTaps)
            assertTrue(agsl.contains("uniform shader content;"))
            assertTrue(agsl.contains("uniform float2 uLayerSize;"))
            assertTrue(agsl.contains("uniform float uActiveHeight;"))
            assertTrue(agsl.contains("uniform float uMaxSigma;"))
            assertTrue(agsl.contains("uniform float2 uDir;"))
            assertTrue(agsl.contains("uniform float uApplyEdgeFade;"))

            // Extract center weight + paired tap weights (each pair covers +d and -d, so counts 2x).
            val centerMatch = Regex("""content\.eval\(clamp\(p, lo, hi\)\) \* half\(([0-9.]+)\)""").find(agsl)
            assertTrue("Center tap weight missing for halfTaps=$halfTaps", centerMatch != null)
            val w0 = centerMatch!!.groupValues[1].toDouble()

            val pairWeights = Regex("""acc \+= tap\(p, stepVec \* [0-9.]+, lo, hi\) \* half\(([0-9.]+)\);""")
                .findAll(agsl)
                .map { it.groupValues[1].toDouble() }
                .toList()
            assertEquals(halfTaps / 2, pairWeights.size)

            val totalWeight = w0 + 2.0 * pairWeights.sum()
            assertEquals("Gaussian kernel weights must sum to 1.0", 1.0, totalWeight, 1e-5)
        }

        // 16-halfTap shader includes adaptive low-sigma 5-tap & 9-tap branches with strict SkSL compliance
        val fullAgsl = buildProgressiveTopBlurAgsl(16)
        assertTrue(fullAgsl.contains("if (s < 1.5)"))
        assertTrue(fullAgsl.contains("if (s < 3.6)"))
        assertFalse(Regex("""\b\d+\.\d+h\b""").containsMatchIn(fullAgsl))
        assertFalse(Regex("""\bvec[234]\b""").containsMatchIn(fullAgsl))
    }

    @Test
    fun `sanitizeProgressiveAlpha clamps invalid values safely`() {
        assertEquals(0f, sanitizeProgressiveAlpha(Float.NaN), 1e-5f)
        assertEquals(0f, sanitizeProgressiveAlpha(Float.NEGATIVE_INFINITY), 1e-5f)
        assertEquals(0f, sanitizeProgressiveAlpha(-0.2f), 1e-5f)
        assertEquals(0.45f, sanitizeProgressiveAlpha(0.45f), 1e-5f)
        assertEquals(1f, sanitizeProgressiveAlpha(1.8f), 1e-5f)
    }

    @Test
    fun `resolveAdaptiveProgressiveTopScrimColor preserves base when darkness absent and adapts otherwise`() {
        val base = Color(0xFFFFFFFF)
        assertEquals(base, resolveAdaptiveProgressiveTopScrimColor(base, null))
        assertEquals(base, resolveAdaptiveProgressiveTopScrimColor(base, Float.NaN))
        val darkAdapted = resolveAdaptiveProgressiveTopScrimColor(base, 1f)
        assertTrue("Darkness=1 should darken light base mist", darkAdapted.red < 0.4f)
        assertEquals(base.alpha, darkAdapted.alpha, 1e-4f)
    }
}
