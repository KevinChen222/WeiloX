package com.amplayer.navidrome.core.designsystem.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import com.amplayer.navidrome.core.designsystem.fluid.AGSL_FLUID_SHADER_SRC
import com.amplayer.navidrome.core.designsystem.fluid.FluidArtworkProcessor
import com.amplayer.navidrome.core.designsystem.fluid.FluidRenderPipeline
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPaletteExtractor
import com.amplayer.navidrome.core.designsystem.theme.HctColorMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class M4PhysicsAndGlassTest {

    @Test
    fun `RubberBandMath returns zero deformation in bounds and monotonic bounded overscroll past edges`() {
        val trackWidth = 600f
        val maxStretch = 42f

        val inBounds = RubberBandMath.computeOverscroll(0.5f, trackWidth, maxStretch)
        assertEquals(0f, inBounds.stretchPx, 1e-4f)
        assertEquals(1f, inBounds.heightScale, 1e-4f)
        assertEquals(0, inBounds.edgeDirection)

        val leftSmall = RubberBandMath.computeOverscroll(-0.08f, trackWidth, maxStretch)
        val leftMed = RubberBandMath.computeOverscroll(-0.25f, trackWidth, maxStretch)
        val leftLarge = RubberBandMath.computeOverscroll(-0.90f, trackWidth, maxStretch)
        val leftExtreme = RubberBandMath.computeOverscroll(-50.0f, trackWidth, maxStretch)

        assertEquals(-1, leftSmall.edgeDirection)
        assertEquals(-1, leftExtreme.edgeDirection)
        assertTrue(leftSmall.stretchPx > 0f)
        assertTrue(leftSmall.stretchPx < leftMed.stretchPx)
        assertTrue(leftMed.stretchPx < leftLarge.stretchPx)
        assertTrue(leftLarge.stretchPx <= leftExtreme.stretchPx)
        assertTrue("Stretch must never exceed maxStretch", leftExtreme.stretchPx <= maxStretch + 1e-4f)

        // Poisson thinning is monotonic downward and bounded >= 1 - 0.24 = 0.76
        assertTrue(leftSmall.heightScale < 1f)
        assertTrue(leftMed.heightScale < leftSmall.heightScale)
        assertTrue(leftExtreme.heightScale >= 1f - RubberBandMath.POISSON_THINNING_RATIO - 1e-4f)

        // Symmetric right overscroll
        val rightMed = RubberBandMath.computeOverscroll(1.25f, trackWidth, maxStretch)
        assertEquals(1, rightMed.edgeDirection)
        assertEquals(leftMed.stretchPx, rightMed.stretchPx, 1e-3f)
        assertEquals(leftMed.heightScale, rightMed.heightScale, 1e-3f)
    }

    @Test
    fun `FluidArtworkProcessor selects API tier accurately and enforces zero-idle clock gating`() {
        assertEquals(FluidRenderPipeline.AGSL_SHADER, FluidArtworkProcessor.selectFluidPipeline(35))
        assertEquals(FluidRenderPipeline.AGSL_SHADER, FluidArtworkProcessor.selectFluidPipeline(33))
        assertEquals(FluidRenderPipeline.RENDER_EFFECT_DRIFT, FluidArtworkProcessor.selectFluidPipeline(32))
        assertEquals(FluidRenderPipeline.RENDER_EFFECT_DRIFT, FluidArtworkProcessor.selectFluidPipeline(31))
        assertEquals(FluidRenderPipeline.RADIAL_GRADIENT, FluidArtworkProcessor.selectFluidPipeline(30))
        assertEquals(FluidRenderPipeline.RADIAL_GRADIENT, FluidArtworkProcessor.selectFluidPipeline(29))

        assertTrue(
            FluidArtworkProcessor.shouldRunFluidClock(
                isExpanded = true,
                isPlaying = true,
                isLifecycleStarted = true,
                motionDurationScale = 1f,
                systemAnimatorScale = 1f,
                isPowerSaveMode = false,
            ),
        )
        // Each single gate halts the loop immediately
        assertFalse(FluidArtworkProcessor.shouldRunFluidClock(false, true, true, 1f, 1f, false))
        assertFalse(FluidArtworkProcessor.shouldRunFluidClock(true, false, true, 1f, 1f, false))
        assertFalse(FluidArtworkProcessor.shouldRunFluidClock(true, true, false, 1f, 1f, false))
        assertFalse(FluidArtworkProcessor.shouldRunFluidClock(true, true, true, 0f, 1f, false))
        assertFalse(FluidArtworkProcessor.shouldRunFluidClock(true, true, true, 1f, 0f, false))
        assertFalse(FluidArtworkProcessor.shouldRunFluidClock(true, true, true, 1f, 1f, true))
    }

    @Test
    fun `immersiveBackdropGradientColors produces distinct Light vs Dark-OLED luminance and Dark WCAG at least 5_2`() {
        val extractor = ArtworkPaletteExtractor()
        val covers = listOf(
            "white" to IntArray(64 * 64) { 0xFFFFFFFF.toInt() },
            "black" to IntArray(64 * 64) { 0xFF000000.toInt() },
            "yellow" to IntArray(64 * 64) { 0xFFFFFF00.toInt() },
            "red" to IntArray(64 * 64) { 0xFFFF0033.toInt() },
            "cyan" to IntArray(64 * 64) { 0xFF00FFFF.toInt() },
        )

        covers.forEach { (id, pixels) ->
            // Dark and OLED modes strictly maintain WCAG >= 5.2 against pure white
            listOf(false, true).forEach { isOled ->
                val palette = extractor.extractFromPixels(id, pixels, isOledMode = isOled, isDarkTheme = true)
                val stops = immersiveBackdropGradientColors(palette, isDarkTheme = true, isOledMode = isOled)
                assertEquals(4, stops.size)
                stops.forEachIndexed { idx, stop ->
                    val contrast = HctColorMath.contrastRatio(Color.White, stop)
                    assertTrue(
                        "$id (oled=$isOled) stop[$idx] contrast vs white must be >= 5.2, got $contrast",
                        contrast >= 5.2,
                    )
                }
            }

            // Light mode stays distinctly brighter (Tone ~24..46.5) than Dark mode on every stop
            val lightPalette = extractor.extractFromPixels(id, pixels, isOledMode = false, isDarkTheme = false)
            val darkPalette = extractor.extractFromPixels(id, pixels, isOledMode = false, isDarkTheme = true)
            val lightStops = immersiveBackdropGradientColors(lightPalette, isDarkTheme = false, isOledMode = false)
            val darkStops = immersiveBackdropGradientColors(darkPalette, isDarkTheme = true, isOledMode = false)
            assertEquals(4, lightStops.size)
            lightStops.indices.forEach { idx ->
                val lightTone = HctColorMath.argbToHct(lightStops[idx].toArgb()).tone
                val darkTone = HctColorMath.argbToHct(darkStops[idx].toArgb()).tone
                assertTrue(
                    "$id light stop[$idx] tone ($lightTone) must be >= 12 L* brighter than dark ($darkTone)",
                    lightTone - darkTone >= 12.0,
                )
                assertTrue("$id light stop[$idx] tone ($lightTone) should stay in [23, 47.5]", lightTone in 23.0..47.5)
            }
        }
    }

    @Test
    fun `resolveAlbumSolidBackdropColor returns identical theme-invariant solid color across Light, Dark, and OLED`() {
        val extractor = ArtworkPaletteExtractor()
        val matchaCover = IntArray(64 * 64) { idx ->
            val x = idx % 64
            val y = idx / 64
            if (x in 18 until 46 && y in 18 until 46) 0xFFF27E9B.toInt() else 0xFFBDC674.toInt()
        }
        val light = extractor.extractFromPixels("dreamer", matchaCover, isOledMode = false, isDarkTheme = false)
        val dark = extractor.extractFromPixels("dreamer", matchaCover, isOledMode = false, isDarkTheme = true)
        val oled = extractor.extractFromPixels("dreamer", matchaCover, isOledMode = true, isDarkTheme = true)

        val solidLight = resolveAlbumSolidBackdropColor(light)
        val solidDark = resolveAlbumSolidBackdropColor(dark)
        val solidOled = resolveAlbumSolidBackdropColor(oled)
        assertEquals(solidLight, solidDark)
        assertEquals(solidDark, solidOled)
        assertTrue(HctColorMath.argbToHct(solidLight.toArgb()).tone >= 70.0)
    }

    @Test
    fun `AGSL fluid shader complies with strict Android SkSL constraints`() {
        val src = AGSL_FLUID_SHADER_SRC
        // Android SkSL forbids `shader` type as a function parameter
        assertFalse(
            "AGSL must not declare helper functions with shader parameters",
            Regex("""\([^)]*\bshader\b[^)]*\)""").containsMatchIn(src),
        )
        // Android SkSL forbids numeric half suffixes like 0.38h
        assertFalse(
            "AGSL must not use illegal half literal suffixes",
            Regex("""\b\d+\.\d+h\b""").containsMatchIn(src),
        )
        assertTrue(src.contains("uNewTex.eval("))
        assertTrue(src.contains("uOldTex.eval("))
        assertTrue(src.contains("uCrossfade < 0.999"))
        assertTrue(src.contains("smoothstep(half(0.25), half(1.35)"))
    }

    @Test
    fun `proportional fluid texture preserves dominant area ratios and Light-Dark separation`() {
        val extractor = ArtworkPaletteExtractor()
        val dominantPixels = IntArray(64 * 64) { idx ->
            if (idx < (64 * 64 * 85) / 100) 0xFF00C853.toInt() else 0xFFFF1744.toInt()
        }
        val balancedPixels = IntArray(64 * 64) { idx ->
            when (idx % 4) {
                0 -> 0xFFFF0033.toInt()
                1 -> 0xFFFFFF00.toInt()
                2 -> 0xFF00E5FF.toInt()
                else -> 0xFF7C4DFF.toInt()
            }
        }
        val dominantDark = extractor.extractFromPixels("dom-green-red", dominantPixels, isOledMode = false, isDarkTheme = true)
        val dominantLight = extractor.extractFromPixels("dom-green-red", dominantPixels, isOledMode = false, isDarkTheme = false)
        val balancedDark = extractor.extractFromPixels("bal-4", balancedPixels, isOledMode = false, isDarkTheme = true)

        val dominantStops = immersiveBackdropGradientStops(dominantDark)
        val balancedStops = immersiveBackdropGradientStops(balancedDark)
        assertEquals(4, dominantStops.size)
        assertEquals(0f, dominantStops[0], 1e-4f)
        assertEquals(1f, dominantStops[3], 1e-4f)
        assertTrue(dominantStops[0] < dominantStops[1] && dominantStops[1] < dominantStops[2] && dominantStops[2] < dominantStops[3])
        assertTrue(
            "Dominant cover stop[1] (${dominantStops[1]}) should extend deeper than balanced cover (${balancedStops[1]})",
            dominantStops[1] > balancedStops[1],
        )

        // Dark proportional 48x48 fluid pixels stay strictly >= 5.2 WCAG contrast against pure white
        val darkFluidPixels = FluidArtworkProcessor.createProportionalFluidPixels(dominantDark)
        val lightFluidPixels = FluidArtworkProcessor.createProportionalFluidPixels(dominantLight)
        assertEquals(FluidArtworkProcessor.TEXTURE_SIZE * FluidArtworkProcessor.TEXTURE_SIZE, darkFluidPixels.size)
        assertEquals(FluidArtworkProcessor.TEXTURE_SIZE * FluidArtworkProcessor.TEXTURE_SIZE, lightFluidPixels.size)
        darkFluidPixels.forEach { argb ->
            val cr = HctColorMath.contrastRatio(0xFFFFFFFF.toInt(), argb)
            assertTrue("Dark proportional fluid pixel contrast vs white must be >= 5.2, got $cr", cr >= 5.2)
        }
        val avgLightLuma = lightFluidPixels.map { HctColorMath.relativeLuminance(it) }.average()
        val avgDarkLuma = darkFluidPixels.map { HctColorMath.relativeLuminance(it) }.average()
        assertTrue(
            "Light fluid texture luminance ($avgLightLuma) must be substantially brighter than Dark ($avgDarkLuma)",
            avgLightLuma > avgDarkLuma * 2.0,
        )
    }
}
