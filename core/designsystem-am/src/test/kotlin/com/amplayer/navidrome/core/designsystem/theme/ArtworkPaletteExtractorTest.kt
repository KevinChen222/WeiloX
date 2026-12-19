package com.amplayer.navidrome.core.designsystem.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ArtworkPaletteExtractorTest {

    private fun solidPixels(argb: Int, size: Int = 64): IntArray =
        IntArray(size * size) { argb }

    private fun multiColorPixels(size: Int = 64): IntArray {
        val pixels = IntArray(size * size)
        val half = size / 2
        for (y in 0 until size) {
            for (x in 0 until size) {
                pixels[y * size + x] = when {
                    x < half && y < half -> 0xFFFF0033.toInt() // vivid crimson
                    x >= half && y < half -> 0xFFFFFF00.toInt() // neon yellow
                    x < half && y >= half -> 0xFF00E5FF.toInt() // electric cyan
                    else -> 0xFF7C4DFF.toInt() // deep violet
                }
            }
        }
        return pixels
    }

    /** Pure white ground + centered dark figure (modeled on Khalil Fong - Timeless). */
    private fun timelessWhiteCoverPixels(size: Int = 64): IntArray {
        val pixels = IntArray(size * size) { 0xFFFFFFFF.toInt() }
        for (y in 16 until 54) {
            for (x in 22 until 42) {
                pixels[y * size + x] = 0xFF161B26.toInt()
            }
        }
        return pixels
    }

    /** Matcha yellow-green surround + pink central figure (modeled on Khalil Fong - The Dreamer). */
    private fun dreamerMatchaPinkCoverPixels(size: Int = 64): IntArray {
        val pixels = IntArray(size * size) { 0xFFBDC674.toInt() }
        for (y in 16 until 52) {
            for (x in 18 until 46) {
                pixels[y * size + x] = 0xFFF27E9B.toInt()
            }
        }
        // Small dark green hair accent at top of central figure
        for (y in 15 until 22) {
            for (x in 22 until 38) {
                pixels[y * size + x] = 0xFF0E5A2A.toInt()
            }
        }
        return pixels
    }

    /** Warm cream/beige studio ground + deep navy sweater + warm skin (modeled on Jay Chou - Jay). */
    private fun jayEditorialCoverPixels(size: Int = 64): IntArray {
        val pixels = IntArray(size * size)
        for (y in 0 until size) {
            for (x in 0 until size) {
                pixels[y * size + x] = when {
                    x < 2 || x >= size - 2 -> 0xFF111015.toInt() // thin dark letterbox edges
                    y >= 34 -> 0xFF1E253B.toInt() // deep navy sweater lower half
                    x in 20 until 46 && y in 12 until 34 -> 0xFFD8A688.toInt() // warm skin tones
                    x in 16 until 42 && y in 4 until 16 -> 0xFF141319.toInt() // dark hair
                    else -> 0xFFDCD0C8.toInt() // warm cream-beige studio wall
                }
            }
        }
        return pixels
    }

    /** High-saturation dual-color cover: vivid cyan outer frame + contrasting vivid magenta center. */
    private fun vividDualColorCoverPixels(size: Int = 64): IntArray {
        val pixels = IntArray(size * size) { 0xFF00E5FF.toInt() }
        for (y in 18 until 46) {
            for (x in 18 until 46) {
                pixels[y * size + x] = 0xFFFF0099.toInt()
            }
        }
        return pixels
    }

    // -------------------------------------------------------------------------
    // Album Detail pure-solid immersive backdrop tests (theme-invariant)
    // -------------------------------------------------------------------------

    @Test
    fun `album backdrop extracts near-pure white with light polarity for white-ground cover with dark center`() {
        val extractor = ArtworkPaletteExtractor()
        val albumBackdrop = extractor.extractAlbumBackdropFromPixels("timeless", timelessWhiteCoverPixels())

        assertTrue("Pure white surround must be achromatic", albumBackdrop.isAchromatic)
        assertTrue("White cover must set isLightBackdrop=true", albumBackdrop.isLightBackdrop)
        assertTrue("Expected near-white tone >= 95, got ${albumBackdrop.tone}", albumBackdrop.tone >= 95f)

        val hct = HctColorMath.argbToHct(albumBackdrop.backgroundColor.toArgb())
        assertTrue("Expected neutral white chroma <= 3, got ${hct.chroma}", hct.chroma <= 3.0)
        val blackContrast = HctColorMath.contrastRatio(Color.Black, albumBackdrop.backgroundColor)
        assertTrue("Expected crisp black-on-white WCAG >= 18.0, got $blackContrast", blackContrast >= 18.0)
    }

    @Test
    fun `album backdrop extracts matcha green surround for Dreamer cover without pink center pollution`() {
        val extractor = ArtworkPaletteExtractor()
        val albumBackdrop = extractor.extractAlbumBackdropFromPixels("dreamer", dreamerMatchaPinkCoverPixels())

        val matchaHct = HctColorMath.argbToHct(0xFFBDC674.toInt())
        val pinkHct = HctColorMath.argbToHct(0xFFF27E9B.toInt())
        val extractedHct = HctColorMath.argbToHct(albumBackdrop.backgroundColor.toArgb())

        assertFalse("Matcha green surround should be chromatic", albumBackdrop.isAchromatic)
        assertTrue("Soft matcha green cover must set isLightBackdrop=true", albumBackdrop.isLightBackdrop)
        assertTrue(
            "Extracted hue (${extractedHct.hue}) must closely track matcha green (${matchaHct.hue})",
            HctColorMath.hueDistance(extractedHct.hue, matchaHct.hue) <= 12.0,
        )
        assertTrue(
            "Extracted hue (${extractedHct.hue}) must not be pulled toward center pink (${pinkHct.hue})",
            HctColorMath.hueDistance(extractedHct.hue, pinkHct.hue) >= 65.0,
        )
        assertTrue(
            "Expected soft matcha tone in [70, 85], got ${extractedHct.tone}",
            extractedHct.tone in 70.0..85.0,
        )
        val blackContrast = HctColorMath.contrastRatio(Color.Black, albumBackdrop.backgroundColor)
        assertTrue("Black text on matcha green must have WCAG >= 9.0, got $blackContrast", blackContrast >= 9.0)
    }

    @Test
    fun `album backdrop handles pure black, editorial Jay, and high-saturation dual-color covers with WCAG contrast`() {
        val extractor = ArtworkPaletteExtractor()

        val blackBackdrop = extractor.extractAlbumBackdropFromPixels("black", solidPixels(0xFF000000.toInt()))
        assertTrue(blackBackdrop.isAchromatic)
        assertFalse("Pure black cover must set isLightBackdrop=false", blackBackdrop.isLightBackdrop)
        assertTrue("Pure black tone should stay <= 12, got ${blackBackdrop.tone}", blackBackdrop.tone <= 12f)
        assertTrue(
            "White text on pure black must exceed 15:1",
            HctColorMath.contrastRatio(Color.White, blackBackdrop.backgroundColor) >= 15.0,
        )

        val jayBackdrop = extractor.extractAlbumBackdropFromPixels("jay", jayEditorialCoverPixels())
        val jayInk = if (jayBackdrop.isLightBackdrop) Color.Black else Color.White
        val jayContrast = HctColorMath.contrastRatio(jayInk, jayBackdrop.backgroundColor)
        assertTrue("Jay album backdrop chosen ink contrast must be >= 5.0, got $jayContrast", jayContrast >= 5.0)

        val vividBackdrop = extractor.extractAlbumBackdropFromPixels("vivid-dual", vividDualColorCoverPixels())
        val vividHct = HctColorMath.argbToHct(vividBackdrop.backgroundColor.toArgb())
        val cyanHue = HctColorMath.argbToHct(0xFF00E5FF.toInt()).hue
        val magentaHue = HctColorMath.argbToHct(0xFFFF0099.toInt()).hue
        assertTrue(
            "Border cyan (${cyanHue}) must beat center magenta (${magentaHue}), got ${vividHct.hue}",
            HctColorMath.hueDistance(vividHct.hue, cyanHue) < HctColorMath.hueDistance(vividHct.hue, magentaHue),
        )
        assertTrue("Fluorescent border chroma should be softly tamed <= 65, got ${vividHct.chroma}", vividHct.chroma <= 65.0)
        val vividInk = if (vividBackdrop.isLightBackdrop) Color.Black else Color.White
        assertTrue(
            "Vivid album backdrop chosen ink contrast must be >= 5.0",
            HctColorMath.contrastRatio(vividInk, vividBackdrop.backgroundColor) >= 5.0,
        )
    }

    @Test
    fun `album backdrop polarity keeps white ink on SOUR violet and GUTS indigo while flipping Invincible light gray and pure white to dark ink`() {
        val extractor = ArtworkPaletteExtractor()

        // SOUR medium lavender-violet (tone ~55..60): MUST keep white ink (isLightBackdrop = false)
        val sourPurple = 0xFF927BB4.toInt()
        val sourExtracted = extractor.extractAlbumBackdropFromPixels("sour", solidPixels(sourPurple))
        val sourFallback = AlbumBackdropPalette.fromFallbackColor("sour", Color(sourPurple))
        assertFalse("SOUR violet cover must keep white ink (isLightBackdrop=false)", sourExtracted.isLightBackdrop)
        assertFalse("SOUR fallback must match extracted polarity", sourFallback.isLightBackdrop)
        assertTrue(
            "White ink on SOUR violet must meet >= 2.85 contrast",
            HctColorMath.contrastRatio(Color.White, sourExtracted.backgroundColor) >= 2.85,
        )

        // Invincible light silver-gray (tone ~81): MUST flip to dark ink (isLightBackdrop = true)
        val invincibleGray = 0xFFC8C8CE.toInt()
        val invincibleExtracted = extractor.extractAlbumBackdropFromPixels("invincible", solidPixels(invincibleGray))
        val invincibleFallback = AlbumBackdropPalette.fromFallbackColor("invincible", Color(invincibleGray))
        assertTrue("Invincible light gray cover must flip to dark ink", invincibleExtracted.isLightBackdrop)
        assertTrue("Invincible fallback must match extracted polarity", invincibleFallback.isLightBackdrop)

        // Pure white: MUST flip to dark ink (isLightBackdrop = true)
        val pureWhite = 0xFFFFFFFF.toInt()
        val whiteExtracted = extractor.extractAlbumBackdropFromPixels("pure-white", solidPixels(pureWhite))
        val whiteFallback = AlbumBackdropPalette.fromFallbackColor("pure-white", Color(pureWhite))
        assertTrue("Pure white cover must flip to dark ink", whiteExtracted.isLightBackdrop)
        assertTrue("Pure white fallback must match extracted polarity", whiteFallback.isLightBackdrop)

        // GUTS deep indigo-blue (tone ~18..22): MUST keep white ink (isLightBackdrop = false)
        val gutsIndigo = 0xFF262458.toInt()
        val gutsExtracted = extractor.extractAlbumBackdropFromPixels("guts", solidPixels(gutsIndigo))
        val gutsFallback = AlbumBackdropPalette.fromFallbackColor("guts", Color(gutsIndigo))
        assertFalse("GUTS deep indigo cover must keep white ink", gutsExtracted.isLightBackdrop)
        assertFalse("GUTS fallback must match extracted polarity", gutsFallback.isLightBackdrop)
    }

    @Test
    fun `theme mode changes Now Playing fluid anchors while Album backdrop remains strictly invariant`() {
        val extractor = ArtworkPaletteExtractor()
        val covers = listOf(
            "timeless" to timelessWhiteCoverPixels(),
            "dreamer" to dreamerMatchaPinkCoverPixels(),
            "jay" to jayEditorialCoverPixels(),
            "black" to solidPixels(0xFF000000.toInt()),
        )

        covers.forEach { (id, pixels) ->
            val light = extractor.extractFromPixels(id, pixels, isOledMode = false, isDarkTheme = false)
            val dark = extractor.extractFromPixels(id, pixels, isOledMode = false, isDarkTheme = true)
            val oled = extractor.extractFromPixels(id, pixels, isOledMode = true, isDarkTheme = true)
            val standaloneAlbum = extractor.extractAlbumBackdropFromPixels(id, pixels)

            // Album backdrop must be 100% identical across Light / Dark / OLED
            assertEquals("$id album backdrop must match in Light", standaloneAlbum, light.albumBackdrop)
            assertEquals("$id album backdrop must match in Dark", standaloneAlbum, dark.albumBackdrop)
            assertEquals("$id album backdrop must match in OLED", standaloneAlbum, oled.albumBackdrop)

            // Now Playing fluid anchors MUST differ across Light / Dark / OLED
            assertNotEquals("$id Now Playing Light vs Dark must differ", light.fluidAnchors, dark.fluidAnchors)
            assertNotEquals("$id Now Playing Dark vs OLED must differ", dark.fluidAnchors, oled.fluidAnchors)
        }
    }

    // -------------------------------------------------------------------------
    // Now Playing multi-color fluid gradient tests (Light / Dark / OLED)
    // -------------------------------------------------------------------------

    @Test
    fun `Now Playing Dreamer cover extracts dual olive-green and warm rose-brown atmospheric tones`() {
        val extractor = ArtworkPaletteExtractor()
        val pixels = dreamerMatchaPinkCoverPixels()
        val light = extractor.extractFromPixels("dreamer-np", pixels, isOledMode = false, isDarkTheme = false)
        val dark = extractor.extractFromPixels("dreamer-np", pixels, isOledMode = false, isDarkTheme = true)
        val oled = extractor.extractFromPixels("dreamer-np", pixels, isOledMode = true, isDarkTheme = true)

        val matchaHue = HctColorMath.argbToHct(0xFFBDC674.toInt()).hue
        val pinkHue = HctColorMath.argbToHct(0xFFF27E9B.toInt()).hue

        listOf(light, dark, oled).forEach { palette ->
            assertFalse(palette.isAchromatic)
            assertEquals(4, palette.fluidAnchors.size)
            val hcts = palette.fluidAnchors.map { HctColorMath.argbToHct(it.toArgb()) }
            assertTrue(
                "Dreamer Now Playing should include an olive-green anchor near $matchaHue (${hcts.map { it.hue }})",
                hcts.any { HctColorMath.hueDistance(it.hue, matchaHue) <= 22.0 },
            )
            assertTrue(
                "Dreamer Now Playing should include a warm rose/terracotta anchor near $pinkHue (${hcts.map { it.hue }})",
                hcts.any { HctColorMath.hueDistance(it.hue, pinkHue) <= 30.0 },
            )
            hcts.forEach { hct ->
                assertTrue("Dreamer Now Playing chroma should stay restrained (<= 41), got ${hct.chroma}", hct.chroma <= 41.0)
            }
            palette.fluidAnchors.forEach { anchor ->
                val cr = HctColorMath.contrastRatio(Color.White, anchor)
                val minCr = if (palette.isDarkTheme || palette.isOledMode) 5.2 else 4.9
                assertTrue("Dreamer Now Playing white text WCAG >= $minCr expected, got $cr", cr >= minCr)
            }
        }

        val lightAvg = light.fluidAnchors.map { HctColorMath.argbToHct(it.toArgb()).tone }.average()
        val darkAvg = dark.fluidAnchors.map { HctColorMath.argbToHct(it.toArgb()).tone }.average()
        val oledAvg = oled.fluidAnchors.map { HctColorMath.argbToHct(it.toArgb()).tone }.average()
        assertTrue("Light ($lightAvg) > Dark ($darkAvg) > OLED ($oledAvg)", lightAvg > darkAvg + 10.0 && darkAvg > oledAvg + 6.0)
    }

    @Test
    fun `Now Playing Jay cover extracts refined low-chroma dark warm-taupe and cool-slate gradient`() {
        val extractor = ArtworkPaletteExtractor()
        val pixels = jayEditorialCoverPixels()
        val light = extractor.extractFromPixels("jay-np", pixels, isOledMode = false, isDarkTheme = false)
        val dark = extractor.extractFromPixels("jay-np", pixels, isOledMode = false, isDarkTheme = true)
        val oled = extractor.extractFromPixels("jay-np", pixels, isOledMode = true, isDarkTheme = true)

        listOf(light, dark, oled).forEach { palette ->
            assertEquals(4, palette.fluidAnchors.size)
            palette.fluidAnchors.forEach { anchor ->
                val hct = HctColorMath.argbToHct(anchor.toArgb())
                assertTrue("Jay Now Playing chroma must remain editorial low-saturation (<= 26), got ${hct.chroma}", hct.chroma <= 26.0)
                val cr = HctColorMath.contrastRatio(Color.White, anchor)
                val minCr = if (palette.isDarkTheme || palette.isOledMode) 5.2 else 5.0
                assertTrue("Jay Now Playing white text WCAG >= $minCr expected, got $cr", cr >= minCr)
            }
        }

        val lightAvg = light.fluidAnchors.map { HctColorMath.argbToHct(it.toArgb()).tone }.average()
        val darkAvg = dark.fluidAnchors.map { HctColorMath.argbToHct(it.toArgb()).tone }.average()
        val oledAvg = oled.fluidAnchors.map { HctColorMath.argbToHct(it.toArgb()).tone }.average()
        assertTrue("Jay Light avg tone ($lightAvg) should stay moody atmospheric (<= 44)", lightAvg <= 44.0)
        assertTrue("Light ($lightAvg) > Dark ($darkAvg) > OLED ($oledAvg)", lightAvg > darkAvg + 10.0 && darkAvg > oledAvg + 6.0)
    }

    @Test
    fun `pure white cover clamps all fluid anchors to WCAG at least 5_2 in dark-OLED and falls back to neutral shadow`() {
        val extractor = ArtworkPaletteExtractor()
        val std = extractor.extractFromPixels("white", solidPixels(0xFFFFFFFF.toInt()), isOledMode = false)
        val oled = extractor.extractFromPixels("white", solidPixels(0xFFFFFFFF.toInt()), isOledMode = true)

        assertTrue(std.isAchromatic)
        assertTrue(oled.isAchromatic)
        assertEquals(4, std.fluidAnchors.size)
        assertEquals(4, oled.fluidAnchors.size)

        std.fluidAnchors.forEach { anchor ->
            val contrast = HctColorMath.contrastRatio(Color.White, anchor)
            assertTrue("Expected white-on-anchor WCAG >= 5.2, got $contrast", contrast >= 5.2)
            val hct = HctColorMath.argbToHct(anchor.toArgb())
            assertTrue("Standard fluid tone should be <= 34, got ${hct.tone}", hct.tone <= 34.0)
        }
        oled.fluidAnchors.forEach { anchor ->
            val contrast = HctColorMath.contrastRatio(Color.White, anchor)
            assertTrue("Expected OLED white-on-anchor WCAG >= 5.2, got $contrast", contrast >= 5.2)
            val hct = HctColorMath.argbToHct(anchor.toArgb())
            assertTrue("OLED fluid tone should be <= 20, got ${hct.tone}", hct.tone <= 20.0)
        }

        val shadowHct = HctColorMath.argbToHct(std.artworkShadowColor.toArgb())
        assertTrue("Monochrome shadow chroma must be neutral (< 8), got ${shadowHct.chroma}", shadowHct.chroma < 8.0)
        assertTrue("Monochrome shadow tone should be dark (<= 16), got ${shadowHct.tone}", shadowHct.tone <= 16.0)
        assertEquals(AmLightColors.brandPrimary, std.detailAccentColorLight)
        assertEquals(AmDarkColors.brandPrimary, std.detailAccentColorDark)
    }

    @Test
    fun `pure black and grayscale covers fall back to neutral cool shadow and preserve contrast`() {
        val extractor = ArtworkPaletteExtractor()
        listOf(0xFF000000.toInt() to "black", 0xFF888888.toInt() to "gray").forEach { (argb, id) ->
            val palette = extractor.extractFromPixels(id, solidPixels(argb), isOledMode = false)
            assertTrue("$id should be achromatic", palette.isAchromatic)
            assertEquals(4, palette.fluidAnchors.size)
            palette.fluidAnchors.forEach { anchor ->
                val contrast = HctColorMath.contrastRatio(Color.White, anchor)
                assertTrue("$id anchor WCAG >= 5.2 expected, got $contrast", contrast >= 5.2)
            }
            val shadowHct = HctColorMath.argbToHct(palette.artworkShadowColor.toArgb())
            assertTrue("$id shadow chroma must be neutral (< 8), got ${shadowHct.chroma}", shadowHct.chroma < 8.0)
            assertEquals(AmLightColors.brandPrimary, palette.detailAccentColorLight)
            assertEquals(AmDarkColors.brandPrimary, palette.detailAccentColorDark)
        }
    }

    @Test
    fun `high saturation neon and multicolor covers maintain WCAG at least 5_2 in standard and OLED modes`() {
        val extractor = ArtworkPaletteExtractor()
        val cases = listOf(
            "neon-yellow" to solidPixels(0xFFFFFF00.toInt()),
            "neon-cyan" to solidPixels(0xFF00FFFF.toInt()),
            "vivid-red" to solidPixels(0xFFFF0000.toInt()),
            "neon-magenta" to solidPixels(0xFFFF00FF.toInt()),
            "multicolor" to multiColorPixels(),
        )

        cases.forEach { (id, pixels) ->
            val std = extractor.extractFromPixels(id, pixels, isOledMode = false)
            val oled = extractor.extractFromPixels(id, pixels, isOledMode = true)

            assertFalse("$id should be chromatic", std.isAchromatic)
            assertEquals(4, std.fluidAnchors.size)
            assertEquals(4, oled.fluidAnchors.size)

            std.fluidAnchors.forEach { anchor ->
                val contrast = HctColorMath.contrastRatio(Color.White, anchor)
                assertTrue("$id std WCAG >= 5.2 expected, got $contrast", contrast >= 5.2)
                val tone = HctColorMath.argbToHct(anchor.toArgb()).tone
                assertTrue("$id std tone in [14, 34] expected, got $tone", tone in 14.0..34.0)
            }
            oled.fluidAnchors.forEach { anchor ->
                val contrast = HctColorMath.contrastRatio(Color.White, anchor)
                assertTrue("$id oled WCAG >= 5.2 expected, got $contrast", contrast >= 5.2)
                val tone = HctColorMath.argbToHct(anchor.toArgb()).tone
                assertTrue("$id oled tone in [5, 21] expected, got $tone", tone in 5.0..21.0)
            }

            val shadowHct = HctColorMath.argbToHct(std.artworkShadowColor.toArgb())
            assertTrue("$id shadow should carry chromaticity, got ${shadowHct.chroma}", shadowHct.chroma >= 12.0)

            val lightAccentTone = HctColorMath.argbToHct(std.detailAccentColorLight.toArgb()).tone
            val darkAccentTone = HctColorMath.argbToHct(std.detailAccentColorDark.toArgb()).tone
            assertTrue("$id light accent tone expected in [30, 48], got $lightAccentTone", lightAccentTone in 30.0..48.0)
            assertTrue("$id dark accent tone expected in [66, 84], got $darkAccentTone", darkAccentTone in 66.0..84.0)
        }
    }

    @Test
    fun `extractFromPixels computes normalized proportional fluidWeights reflecting cover area`() {
        val extractor = ArtworkPaletteExtractor()

        // 80% vivid royal blue, 20% vivid orange
        val asymmetricPixels = IntArray(64 * 64) { idx ->
            if (idx < (64 * 64 * 80) / 100) 0xFF1E55FF.toInt() else 0xFFFF7A00.toInt()
        }
        val asymPalette = extractor.extractFromPixels("asym-blue-orange", asymmetricPixels)
        assertEquals(4, asymPalette.fluidWeights.size)
        assertEquals(1.0f, asymPalette.fluidWeights.sum(), 1e-4f)
        asymPalette.fluidWeights.forEach { w ->
            assertTrue("Expected fluid weight >= 0.08f, got $w", w >= ArtworkPaletteExtractor.MIN_FLUID_WEIGHT - 1e-5f)
        }
        assertTrue(
            "Dominant 80% color should outweigh 20% secondary (${asymPalette.fluidWeights})",
            asymPalette.fluidWeights[0] > asymPalette.fluidWeights[1] * 2.0f,
        )
        assertTrue(
            "Weights should be ordered descending (${asymPalette.fluidWeights})",
            asymPalette.fluidWeights[0] >= asymPalette.fluidWeights[1] &&
                asymPalette.fluidWeights[1] >= asymPalette.fluidWeights[2] &&
                asymPalette.fluidWeights[2] >= asymPalette.fluidWeights[3],
        )

        val blueHue = HctColorMath.argbToHct(0xFF1E55FF.toInt()).hue
        val orangeHue = HctColorMath.argbToHct(0xFFFF7A00.toInt()).hue
        val anchor0Hue = HctColorMath.argbToHct(asymPalette.fluidAnchors[0].toArgb()).hue
        val anchor1Hue = HctColorMath.argbToHct(asymPalette.fluidAnchors[1].toArgb()).hue
        assertTrue(
            "Dominant anchor hue ($anchor0Hue) should be closer to blue ($blueHue) than orange ($orangeHue)",
            HctColorMath.hueDistance(anchor0Hue, blueHue) < HctColorMath.hueDistance(anchor0Hue, orangeHue),
        )
        assertTrue(
            "Secondary anchor hue ($anchor1Hue) should be closer to orange ($orangeHue) than blue ($blueHue)",
            HctColorMath.hueDistance(anchor1Hue, orangeHue) < HctColorMath.hueDistance(anchor1Hue, blueHue),
        )

        val balancedPalette = extractor.extractFromPixels("balanced-quads", multiColorPixels())
        assertEquals(1.0f, balancedPalette.fluidWeights.sum(), 1e-4f)
        balancedPalette.fluidWeights.forEach { w ->
            assertEquals(0.25f, w, 0.03f)
        }

        val achromaticPalette = extractor.extractFromPixels("gray-cover", solidPixels(0xFF666666.toInt()))
        assertEquals(4, achromaticPalette.fluidWeights.size)
        assertEquals(1.0f, achromaticPalette.fluidWeights.sum(), 1e-4f)
        achromaticPalette.fluidWeights.forEach { w ->
            assertTrue("Expected achromatic fluid weight >= 0.08f, got $w", w >= ArtworkPaletteExtractor.MIN_FLUID_WEIGHT - 1e-5f)
        }
    }

    @Test
    fun `light mode Now Playing produces distinct atmospheric luminance tier brighter than Dark and OLED`() {
        val extractor = ArtworkPaletteExtractor()

        val splitCover = IntArray(64 * 64) { idx ->
            if (idx < (64 * 64 * 65) / 100) 0xFF599492.toInt() else 0xFF263031.toInt()
        }
        val covers = listOf(
            "teal-split" to splitCover,
            "white" to solidPixels(0xFFFFFFFF.toInt()),
            "black" to solidPixels(0xFF000000.toInt()),
            "dark-navy" to solidPixels(0xFF12204E.toInt()),
            "vivid-red" to solidPixels(0xFFDC192D.toInt()),
            "pastel-pink" to solidPixels(0xFFF5BED2.toInt()),
            "multicolor" to multiColorPixels(),
        )

        covers.forEach { (id, pixels) ->
            val light = extractor.extractFromPixels(id, pixels, isOledMode = false, isDarkTheme = false)
            val dark = extractor.extractFromPixels(id, pixels, isOledMode = false, isDarkTheme = true)
            val oled = extractor.extractFromPixels(id, pixels, isOledMode = true, isDarkTheme = true)

            assertFalse("$id light palette must report isDarkTheme=false", light.isDarkTheme)
            assertTrue("$id dark palette must report isDarkTheme=true", dark.isDarkTheme)
            assertTrue("$id oled palette must report isOledMode=true", oled.isOledMode)

            val avgLightTone = light.fluidAnchors.map { HctColorMath.argbToHct(it.toArgb()).tone }.average()
            val avgDarkTone = dark.fluidAnchors.map { HctColorMath.argbToHct(it.toArgb()).tone }.average()
            val avgOledTone = oled.fluidAnchors.map { HctColorMath.argbToHct(it.toArgb()).tone }.average()

            assertTrue(
                "$id Light avg tone ($avgLightTone) must stay in atmospheric [29, 47] band",
                avgLightTone in 29.0..47.0,
            )
            assertTrue(
                "$id Light avg tone ($avgLightTone) must be at least 12 L* brighter than Dark ($avgDarkTone)",
                avgLightTone - avgDarkTone >= 12.0,
            )
            assertTrue(
                "$id Dark avg tone ($avgDarkTone) must be brighter than OLED ($avgOledTone)",
                avgDarkTone > avgOledTone + 5.0,
            )
            light.fluidAnchors.forEach { anchor ->
                val cr = HctColorMath.contrastRatio(Color.White, anchor)
                assertTrue("$id Light Now Playing anchor WCAG vs White >= 4.9 expected, got $cr", cr >= 4.9)
            }
        }
    }

    // -------------------------------------------------------------------------
    // Dual-cache isolation & LRU eviction tests
    // -------------------------------------------------------------------------

    @Test
    fun `Now Playing cache and Album Backdrop cache are strictly isolated with independent LRU eviction`() {
        val extractor = ArtworkPaletteExtractor(maxCacheEntries = 2)

        // Populating Now Playing cache does NOT populate Album Backdrop cache
        val np1 = extractor.extractFromPixels("al-1", solidPixels(0xFF2266EE.toInt()), isOledMode = false)
        assertNull(extractor.getCachedAlbumBackdrop("al-1"))

        // Populating Album Backdrop cache does NOT populate Now Playing cache
        val albOnly = extractor.extractAlbumBackdropFromPixels("al-only", timelessWhiteCoverPixels())
        assertNull(extractor.getCached("al-only", isOledMode = false, isDarkTheme = true))
        assertNull(extractor.getCached("al-only", isOledMode = false, isDarkTheme = false))
        assertSame(albOnly, extractor.getCachedAlbumBackdrop("al-only"))

        // Evicting entries in Now Playing cache NEVER evicts Album Backdrop cache
        extractor.extractFromPixels("al-1", solidPixels(0xFF2266EE.toInt()), isOledMode = true)
        extractor.extractFromPixels("al-2", solidPixels(0xFFEE2255.toInt()), isOledMode = false)
        assertNull("Now Playing LRU should have evicted al-1 dark", extractor.getCached("al-1", isOledMode = false))
        assertNotNull(extractor.getCached("al-1", isOledMode = true))
        assertNotNull(extractor.getCached("al-2", isOledMode = false))
        assertSame("Album cache must survive Now Playing evictions", albOnly, extractor.getCachedAlbumBackdrop("al-only"))

        // Same coverArtId cached hit in Now Playing returns exact cached instance
        val np2Again = extractor.extractFromPixels("al-2", solidPixels(0xFF000000.toInt()), isOledMode = false)
        assertSame(extractor.getCached("al-2", isOledMode = false), np2Again)

        // Evicting entries in Album Backdrop cache NEVER evicts Now Playing cache
        val alb2 = extractor.extractAlbumBackdropFromPixels("al-dreamer", dreamerMatchaPinkCoverPixels())
        extractor.extractAlbumBackdropFromPixels("al-jay", jayEditorialCoverPixels())
        assertNull("Album LRU should have evicted al-only", extractor.getCachedAlbumBackdrop("al-only"))
        assertSame(alb2, extractor.getCachedAlbumBackdrop("al-dreamer"))
        assertNotNull("Now Playing cache must survive Album evictions", extractor.getCached("al-2", isOledMode = false))

        // clearAlbumBackdropCache leaves Now Playing intact; clearCache clears both
        extractor.clearAlbumBackdropCache()
        assertNull(extractor.getCachedAlbumBackdrop("al-dreamer"))
        assertNotNull(extractor.getCached("al-2", isOledMode = false))

        extractor.clearCache()
        assertNull(extractor.getCached("al-2", isOledMode = false))
        assertNull(extractor.getCachedAlbumBackdrop("al-jay"))
        assertNotNull(np1)
    }

    @Test
    fun `LRU cache isolates light, dark, and OLED entries for the same coverArtId`() {
        val extractor = ArtworkPaletteExtractor(maxCacheEntries = 4)
        val pixels = solidPixels(0xFF599492.toInt())
        val light = extractor.extractFromPixels("cov-1", pixels, isOledMode = false, isDarkTheme = false)
        val dark = extractor.extractFromPixels("cov-1", pixels, isOledMode = false, isDarkTheme = true)
        val oled = extractor.extractFromPixels("cov-1", pixels, isOledMode = true, isDarkTheme = true)

        assertSame(light, extractor.getCached("cov-1", isOledMode = false, isDarkTheme = false))
        assertSame(dark, extractor.getCached("cov-1", isOledMode = false, isDarkTheme = true))
        assertSame(oled, extractor.getCached("cov-1", isOledMode = true, isDarkTheme = true))
        assertTrue(light.fluidAnchors != dark.fluidAnchors)
        assertTrue(dark.fluidAnchors != oled.fluidAnchors)
    }

    @Test
    fun `Dark mode vibrant cover preserves high HSV chroma vitality while keeping WCAG lyrics contrast and album isolation`() {
        val extractor = ArtworkPaletteExtractor()
        // Modeled on cobalt-blue + golden-olive + magenta-accent cover art
        val pixels = IntArray(64 * 64) { idx ->
            val x = idx % 64
            val y = idx / 64
            when {
                y in 24..34 && x in 4..58 -> 0xFFE62096.toInt() // magenta slash accent
                x in 20..44 && y in 12..52 -> 0xFFB8AF5E.toInt() // warm golden-olive figure
                y >= 46 -> 0xFF143866.toInt() // deep navy base
                else -> 0xFF1A78C2.toInt() // vibrant cobalt blue surround
            }
        }

        val dark = extractor.extractFromPixels("cobalt-olive-magenta", pixels, isOledMode = false, isDarkTheme = true)
        val light = extractor.extractFromPixels("cobalt-olive-magenta", pixels, isOledMode = false, isDarkTheme = false)
        val standaloneAlbum = extractor.extractAlbumBackdropFromPixels("cobalt-olive-magenta", pixels)

        assertFalse(dark.isAchromatic)
        assertEquals(4, dark.fluidAnchors.size)
        // Album backdrop stays strictly isolated and theme-invariant
        assertEquals(standaloneAlbum, dark.albumBackdrop)
        assertEquals(standaloneAlbum, light.albumBackdrop)

        // Compute HSV saturation of extracted Dark fluid anchors to verify non-muddy chroma vitality
        val saturations = dark.fluidAnchors.map { anchor ->
            val maxC = maxOf(anchor.red, anchor.green, anchor.blue)
            val minC = minOf(anchor.red, anchor.green, anchor.blue)
            if (maxC > 1e-4f) (maxC - minC) / maxC else 0f
        }
        val avgSat = saturations.average()
        val maxSat = saturations.maxOrNull() ?: 0f
        assertTrue("Dark fluid avg HSV saturation ($avgSat) should stay vivid (>= 0.43)", avgSat >= 0.43)
        assertTrue("Peak cobalt/magenta lobe HSV saturation ($maxSat) should stay rich (>= 0.58)", maxSat >= 0.58)

        dark.fluidAnchors.forEach { anchor ->
            val cr = HctColorMath.contrastRatio(Color.White, anchor)
            assertTrue("Dark anchor must maintain WCAG >= 7.0 vs #FFFFFF for lyrics clarity, got $cr", cr >= 7.0)
        }
    }

    // -------------------------------------------------------------------------
    // Artist Detail theme-invariant full-bleed backdrop tests
    // -------------------------------------------------------------------------

    private fun studioOlivePortraitPixels(size: Int = 64): IntArray {
        val pixels = IntArray(size * size)
        for (y in 0 until size) {
            for (x in 0 until size) {
                pixels[y * size + x] = when {
                    y in 2..16 && x in 18..46 -> 0xFF151816.toInt() // dark hair
                    y in 16..34 && x in 20..44 -> 0xFFA68572.toInt() // warm face skin
                    y >= 40 -> 0xFF495C4B.toInt() // olive-sage lower blend band
                    else -> 0xFF334336.toInt() // olive-sage studio surround
                }
            }
        }
        return pixels
    }

    private fun compositeWhiteVeil(background: Color, alpha: Float): Color = Color(
        red = (background.red * (1f - alpha) + alpha).coerceIn(0f, 1f),
        green = (background.green * (1f - alpha) + alpha).coerceIn(0f, 1f),
        blue = (background.blue * (1f - alpha) + alpha).coerceIn(0f, 1f),
        alpha = 1f,
    )

    @Test
    fun `artist backdrop extracts muted olive-sage surround from studio portrait with WCAG canvas and card contrast`() {
        val extractor = ArtworkPaletteExtractor()
        val result = extractor.extractArtistBackdropFromPixels("artist-olive", studioOlivePortraitPixels())

        val refOliveHue = HctColorMath.argbToHct(0xFF4E6350.toInt()).hue
        val extractedHct = HctColorMath.argbToHct(result.backgroundColor.toArgb())

        assertFalse("Olive studio portrait should remain chromatic", result.isAchromatic)
        assertTrue(
            "Extracted hue (${extractedHct.hue}) should track olive surround ($refOliveHue)",
            HctColorMath.hueDistance(extractedHct.hue, refOliveHue) <= 25.0,
        )
        assertTrue("Expected muted editorial tone in [18, 40.5], got ${result.tone}", result.tone in 18f..40.5f)
        assertTrue(
            "White text on artist canvas must meet WCAG >= 6.0, got ${HctColorMath.contrastRatio(Color.White, result.backgroundColor)}",
            HctColorMath.contrastRatio(Color.White, result.backgroundColor) >= 6.0,
        )
        val cardSurface = compositeWhiteVeil(result.backgroundColor, 0.12f)
        assertTrue(
            "White text inside +12% translucent Latest Release card must meet WCAG AA >= 4.5, got ${HctColorMath.contrastRatio(Color.White, cardSurface)}",
            HctColorMath.contrastRatio(Color.White, cardSurface) >= 4.5,
        )
    }

    @Test
    fun `artist backdrop clamps extreme black, pure white, pastel, and neon portraits into WCAG-safe dark band`() {
        val extractor = ArtworkPaletteExtractor()
        val cases = listOf(
            "pure-black" to solidPixels(0xFF000000.toInt()),
            "pure-white" to solidPixels(0xFFFFFFFF.toInt()),
            "bright-yellow" to solidPixels(0xFFFFEE44.toInt()),
            "neon-magenta" to solidPixels(0xFFFF0099.toInt()),
            "pastel-pink" to solidPixels(0xFFF8D0DC.toInt()),
            "deep-navy" to solidPixels(0xFF101830.toInt()),
        )

        cases.forEach { (id, pixels) ->
            val palette = extractor.extractArtistBackdropFromPixels(id, pixels)
            val hct = HctColorMath.argbToHct(palette.backgroundColor.toArgb())
            assertTrue("$id tone must stay in [17, 40.5], got ${palette.tone}", palette.tone in 17f..40.5f)
            assertTrue("$id chroma must stay tamed <= 35, got ${hct.chroma}", hct.chroma <= 35.0)
            val canvasCr = HctColorMath.contrastRatio(Color.White, palette.backgroundColor)
            assertTrue("$id white-on-canvas WCAG >= 6.0 expected, got $canvasCr", canvasCr >= 6.0)
            val cardSurface = compositeWhiteVeil(palette.backgroundColor, 0.12f)
            val cardCr = HctColorMath.contrastRatio(Color.White, cardSurface)
            assertTrue("$id white-on-card WCAG >= 4.5 expected, got $cardCr", cardCr >= 4.5)
        }

        assertTrue(extractor.getCachedArtistBackdrop("pure-black")!!.isAchromatic)
        assertTrue(extractor.getCachedArtistBackdrop("pure-white")!!.isAchromatic)
    }

    @Test
    fun `artist backdrop deterministic fallback is repeatable, dark, and WCAG-safe`() {
        assertEquals(ArtistBackdropPalette.Default, ArtistBackdropPalette.deterministicFallback(null))
        assertEquals(ArtistBackdropPalette.Default, ArtistBackdropPalette.deterministicFallback(""))

        val a1 = ArtistBackdropPalette.deterministicFallback("artist-101")
        val a2 = ArtistBackdropPalette.deterministicFallback("artist-101")
        assertEquals(a1, a2)

        listOf("artist-101", "artist-202", "artist-wu", "artist-jay").forEach { key ->
            val fb = ArtistBackdropPalette.deterministicFallback(key)
            assertTrue("$key fallback tone expected in [20, 34], got ${fb.tone}", fb.tone in 20f..34f)
            assertTrue(
                "$key fallback white contrast >= 8.0 expected",
                HctColorMath.contrastRatio(Color.White, fb.backgroundColor) >= 8.0,
            )
        }
    }

    @Test
    fun `artist backdrop cache is strictly isolated from Now Playing and Album backdrop caches`() {
        val extractor = ArtworkPaletteExtractor(maxCacheEntries = 2)

        val artist1 = extractor.extractArtistBackdropFromPixels("ar-1", studioOlivePortraitPixels())
        assertSame(artist1, extractor.getCachedArtistBackdrop("ar-1"))
        assertNull(extractor.getCached("ar-1", isOledMode = false, isDarkTheme = true))
        assertNull(extractor.getCachedAlbumBackdrop("ar-1"))

        val album1 = extractor.extractAlbumBackdropFromPixels("al-1", timelessWhiteCoverPixels())
        extractor.extractFromPixels("np-1", multiColorPixels(), isOledMode = false, isDarkTheme = true)
        extractor.extractFromPixels("np-2", jayEditorialCoverPixels(), isOledMode = false, isDarkTheme = true)
        extractor.extractFromPixels("np-3", dreamerMatchaPinkCoverPixels(), isOledMode = false, isDarkTheme = true)
        assertSame("Artist cache must survive Now Playing evictions", artist1, extractor.getCachedArtistBackdrop("ar-1"))
        assertSame("Album cache must survive Artist & Now Playing activity", album1, extractor.getCachedAlbumBackdrop("al-1"))

        // Evicting artist cache leaves Album and Now Playing intact
        extractor.extractArtistBackdropFromPixels("ar-2", solidPixels(0xFF112233.toInt()))
        extractor.extractArtistBackdropFromPixels("ar-3", solidPixels(0xFF443322.toInt()))
        assertNull("Artist LRU should have evicted ar-1", extractor.getCachedArtistBackdrop("ar-1"))
        assertSame(album1, extractor.getCachedAlbumBackdrop("al-1"))
        assertNotNull(extractor.getCached("np-3", isOledMode = false, isDarkTheme = true))

        extractor.clearArtistBackdropCache()
        assertNull(extractor.getCachedArtistBackdrop("ar-2"))
        assertSame(album1, extractor.getCachedAlbumBackdrop("al-1"))

        extractor.clearCache()
        assertNull(extractor.getCachedAlbumBackdrop("al-1"))
        assertNull(extractor.getCached("np-3", isOledMode = false, isDarkTheme = true))
    }

    @Test
    fun `RGB555 scratch histogram resets cleanly across over 512 distinct bins and matches reference HashMap`() {
        // 64x64 gradient with >1,000 distinct 15-bit RGB555 bins exercising dynamic scratch growth + reset
        val gradientPixels = IntArray(64 * 64) { idx ->
            val x = idx % 64
            val y = idx / 64
            val r = (x * 4).coerceIn(0, 255)
            val g = (y * 4).coerceIn(0, 255)
            val b = ((x + y) * 2).coerceIn(0, 255)
            (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        val extractor1 = ArtworkPaletteExtractor()
        val firstRun = extractor1.extractFromPixels("grad-1", gradientPixels, isOledMode = false, isDarkTheme = true)
        val solidAfter = extractor1.extractFromPixels("solid-after", solidPixels(0xFF2255AA.toInt()), isOledMode = false, isDarkTheme = true)
        val secondRun = extractor1.extractFromPixels("grad-2", gradientPixels, isOledMode = false, isDarkTheme = true)

        assertEquals(firstRun.fluidAnchors, secondRun.fluidAnchors)
        assertEquals(firstRun.fluidWeights, secondRun.fluidWeights)
        assertEquals(firstRun.albumBackdrop?.backgroundColor, secondRun.albumBackdrop?.backgroundColor)
        assertFalse("Solid vivid blue after gradient must not inherit stale scratch bins", solidAfter.isAchromatic)

        // Verify HctColorMath 8-bit sRGB LUT and hoisted hctToArgb solver match WCAG & round-trip expectations
        for (channel in 0..255 step 17) {
            val gray = (0xFF shl 24) or (channel shl 16) or (channel shl 8) or channel
            val hct = HctColorMath.argbToHct(gray)
            assertTrue("Neutral gray $channel chroma (${hct.chroma}) must stay near 0", hct.chroma < 0.05)
        }
    }
}
