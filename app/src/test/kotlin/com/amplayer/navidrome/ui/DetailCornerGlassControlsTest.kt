package com.amplayer.navidrome.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.liquidglass.physics.resolveDualContrastGlassContourParams
import com.amplayer.navidrome.core.liquidglass.tokens.LiquidGlassPalette
import com.amplayer.navidrome.core.liquidglass.tuning.LiquidGlassFaceRecipe
import com.amplayer.navidrome.core.liquidglass.tuning.LiquidOpticsPresets
import com.amplayer.navidrome.core.liquidglass.tuning.LiquidPressHighlightTuning
import kotlin.math.max
import kotlin.math.min
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DetailCornerGlassControlsTest {

    @Test
    fun `unified geometry metrics preserve Album Detail refined proportions`() {
        assertEquals(44.dp, DetailCornerChromeMetrics.ControlHeight)
        assertEquals(52.dp, DetailCornerChromeMetrics.PillSlotWidth)
        assertEquals(20.dp, DetailCornerChromeMetrics.HorizontalPadding)
        assertEquals(6.dp, DetailCornerChromeMetrics.TopOffset)
        assertEquals(28.dp, DetailCornerChromeMetrics.TopBarCenterOffsetFromStatusBar)
        assertEquals(6.dp, DetailCornerChromeMetrics.BlurRadius)
        assertEquals(
            LiquidOpticsPresets.Default.buttonDefault.blurRadius,
            DetailCornerChromeMetrics.BlurRadius,
        )
        assertEquals(10.dp, DetailCornerChromeMetrics.RefractionHeight)
        assertEquals(16.dp, DetailCornerChromeMetrics.RefractionAmount)
    }

    @Test
    fun `dark album cover and artist dark or hero surfaces share transparent smoked-crystal spec`() {
        val darkAlbumPalette = LiquidGlassPalette(
            anchorColor = Color(0xFF0D0D0D),
            isAchromatic = true,
        )
        val darkAlbumSpec = resolveDetailCornerGlassSpec(
            isLightSurface = false,
            palette = darkAlbumPalette,
            isOverHeroArtwork = false,
        )
        val artistHeroSpec = resolveDetailCornerGlassSpec(
            isLightSurface = false,
            palette = null,
            isOverHeroArtwork = true,
        )
        val artistDarkCanvasSpec = resolveDetailCornerGlassSpec(
            isLightSurface = false,
            palette = null,
            isOverHeroArtwork = false,
        )

        listOf(darkAlbumSpec, artistHeroSpec, artistDarkCanvasSpec).forEach { spec ->
            assertEquals(DetailCornerGlassMode.DARK_TRANSLUCENT, spec.mode)
            assertFalse(spec.isLightSurface)
            assertEquals(0f, spec.lightSurfaceWeight, 1e-4f)
            assertEquals(Color.White, spec.iconTint)
            // Live glass must remain genuinely transparent (~60-70% backdrop transmission)
            assertTrue(
                "Expected live transmission in [0.58, 0.72] but got ${spec.liveBackdropTransmission}",
                spec.liveBackdropTransmission in 0.58f..0.72f,
            )
            // API 29-32 static fallback must stay translucent (never opaque)
            assertTrue(
                "Expected fallback transmission in [0.48, 0.65] but got ${spec.fallbackBackdropTransmission}",
                spec.fallbackBackdropTransmission in 0.48f..0.65f,
            )
            assertTrue(spec.fallbackBackdropTransmission < spec.liveBackdropTransmission)
        }

        // Over #0D0D0D dark cover, smoked-crystal resting composite matches Album Detail's refined ~#2B-#2D tone
        val compositeOnDark = compositeTwoLayers(
            background = Color(0xFF0D0D0D),
            scrim = darkAlbumSpec.secondaryScrim,
            fill = darkAlbumSpec.primaryFill,
        )
        val redByte = (compositeOnDark.red * 255f)
        assertTrue("Expected subtle smoked depth ~36..52, got $redByte", redByte in 36f..52f)
        assertTrue(wcagContrast(Color.White, compositeOnDark) >= 10.0f)

        // Hero photo mode enforces slightly stronger legibility scrim than solid dark canvas
        assertTrue(artistHeroSpec.secondaryScrim.alpha >= artistDarkCanvasSpec.secondaryScrim.alpha)
        val compositeOverMidHero = compositeTwoLayers(
            background = Color(0xFF808080),
            scrim = artistHeroSpec.secondaryScrim,
            fill = artistHeroSpec.primaryFill,
        )
        assertTrue(
            "White icon over mid-tone hero photo must exceed WCAG AA 4.5:1",
            wcagContrast(Color.White, compositeOverMidHero) >= 4.5f,
        )
    }

    @Test
    fun `light album covers and artist light canvas use genuinely transparent single-fill crystal glass`() {
        val whiteCoverPalette = LiquidGlassPalette(
            anchorColor = Color.White,
            isAchromatic = true,
        )
        val matchaCoverPalette = LiquidGlassPalette(
            anchorColor = Color(0xFFCFE0A8),
            isAchromatic = false,
        )
        val whiteAlbumSpec = resolveDetailCornerGlassSpec(
            isLightSurface = true,
            palette = whiteCoverPalette,
        )
        val matchaAlbumSpec = resolveDetailCornerGlassSpec(
            isLightSurface = true,
            palette = matchaCoverPalette,
        )
        val artistLightSpec = resolveDetailCornerGlassSpec(
            isLightSurface = true,
            palette = null,
        )

        listOf(whiteAlbumSpec, matchaAlbumSpec, artistLightSpec).forEach { spec ->
            assertEquals(DetailCornerGlassMode.LIGHT_TRANSLUCENT, spec.mode)
            assertTrue(spec.isLightSurface)
            assertEquals(1f, spec.lightSurfaceWeight, 1e-4f)
            assertEquals(Color(0xFF0A0A0C), spec.iconTint)
            // Never double-draw secondary scrim on light glass (fixes previous Artist right-pill bug)
            assertEquals(0f, spec.secondaryScrim.alpha, 1e-4f)
            assertEquals(0f, spec.fallbackSecondaryScrim.alpha, 1e-4f)
            // Must be genuinely transparent (replacing old 0.66f opaque Album light fill)
            assertTrue(
                "Expected light live fill alpha <= 0.45f, got ${spec.primaryFill.alpha}",
                spec.primaryFill.alpha in 0.38f..0.45f,
            )
            assertTrue(
                "Expected live transmission in [0.55, 0.62], got ${spec.liveBackdropTransmission}",
                spec.liveBackdropTransmission in 0.55f..0.62f,
            )
            // API 29-32 fallback remains translucent (~44-50% transmission)
            assertTrue(
                "Expected fallback transmission in [0.42, 0.52], got ${spec.fallbackBackdropTransmission}",
                spec.fallbackBackdropTransmission in 0.42f..0.52f,
            )
            // Even if pitch-black artwork scrolls behind light glass, dark icon keeps >= 3.0:1 UI contrast
            val overBlackArtwork = compositeTwoLayers(
                background = Color.Black,
                scrim = spec.secondaryScrim,
                fill = spec.primaryFill,
            )
            assertTrue(
                "Expected WCAG UI contrast >= 3.0:1 over black artwork, got ${wcagContrast(spec.iconTint, overBlackArtwork)}",
                wcagContrast(spec.iconTint, overBlackArtwork) >= 3.0f,
            )
        }

        // Pastel light cover subtly harmonizes green channel relative to neutral white/artist canvas
        assertTrue(matchaAlbumSpec.primaryFill.green > matchaAlbumSpec.primaryFill.blue)
    }

    @Test
    fun `lerpDetailCornerGlassSpec interpolates smoothly and clamps invalid fractions`() {
        val darkSpec = resolveDetailCornerGlassSpec(isLightSurface = false, palette = null, isOverHeroArtwork = true)
        val lightSpec = resolveDetailCornerGlassSpec(isLightSurface = true, palette = null, isOverHeroArtwork = false)

        assertEquals(darkSpec, lerpDetailCornerGlassSpec(darkSpec, lightSpec, 0f))
        assertEquals(darkSpec, lerpDetailCornerGlassSpec(darkSpec, lightSpec, -2f))
        assertEquals(lightSpec, lerpDetailCornerGlassSpec(darkSpec, lightSpec, 1f))
        assertEquals(lightSpec, lerpDetailCornerGlassSpec(darkSpec, lightSpec, 3f))
        assertEquals(lightSpec, lerpDetailCornerGlassSpec(darkSpec, lightSpec, Float.NaN))

        val mid = lerpDetailCornerGlassSpec(darkSpec, lightSpec, 0.5f)
        assertEquals(0.5f, mid.lightSurfaceWeight, 1e-4f)
        assertTrue(mid.isLightSurface)
        assertTrue(mid.secondaryScrim.alpha in 0.01f..darkSpec.secondaryScrim.alpha)
        assertTrue(mid.liveBackdropTransmission in 0.50f..0.75f)

        val quarter = lerpDetailCornerGlassSpec(darkSpec, lightSpec, 0.25f)
        assertFalse(quarter.isLightSurface)
        assertEquals(0.25f, quarter.lightSurfaceWeight, 1e-4f)

        // Icon tint interpolates continuously with zero hard-snap across t = 0.49 -> 0.51
        val icon49 = lerpDetailCornerGlassSpec(darkSpec, lightSpec, 0.49f).iconTint
        val icon51 = lerpDetailCornerGlassSpec(darkSpec, lightSpec, 0.51f).iconTint
        assertTrue(kotlin.math.abs(icon49.red - icon51.red) < 0.03f)
        assertTrue(icon49.red in 0.45f..0.55f)
    }

    @Test
    fun `transmission press highlight and shadow helpers stay bounded for edge inputs`() {
        assertEquals(1f, computeDetailCornerBackdropTransmission(0f, 0f), 1e-4f)
        assertEquals(0f, computeDetailCornerBackdropTransmission(1f, 0f), 1e-4f)
        assertEquals(0.64f, computeDetailCornerBackdropTransmission(0.20f, 0.20f), 1e-4f)
        assertEquals(1f, computeDetailCornerBackdropTransmission(Float.NaN, Float.NEGATIVE_INFINITY), 1e-4f)

        val tuning = LiquidPressHighlightTuning.Default
        val darkRest = computeDetailCornerPressHighlightAlpha(0f, 0f, tuning)
        val darkPressed = computeDetailCornerPressHighlightAlpha(0f, 1f, tuning)
        val lightRest = computeDetailCornerPressHighlightAlpha(1f, 0f, tuning)
        val lightPressed = computeDetailCornerPressHighlightAlpha(1f, 1f, tuning)
        assertTrue(darkPressed > darkRest)
        assertTrue(lightPressed > lightRest)
        assertTrue(lightRest > darkRest)
        assertEquals(darkRest, computeDetailCornerPressHighlightAlpha(Float.NaN, Float.NaN, tuning), 1e-4f)

        val darkColorAlpha = computeDetailCornerPressHighlightColorAlpha(0f, tuning)
        val lightColorAlpha = computeDetailCornerPressHighlightColorAlpha(1f, tuning)
        assertTrue(lightColorAlpha > darkColorAlpha)

        val darkSpec = resolveDetailCornerGlassSpec(isLightSurface = false)
        assertEquals(darkSpec.shadowRestAlpha, computeDetailCornerShadowAlpha(darkSpec, 0f), 1e-4f)
        assertEquals(darkSpec.shadowPeakAlpha, computeDetailCornerShadowAlpha(darkSpec, 1f), 1e-4f)
        assertEquals(darkSpec.shadowRestAlpha, computeDetailCornerShadowAlpha(darkSpec, Float.NaN), 1e-4f)
    }

    @Test
    fun `resolveArtistTopBarIsOverHero flips exactly as hero bottom crosses top bar center`() {
        val heroHeightPx = 1080f
        val topBarCenterPx = 180f // threshold = 900px

        assertTrue(resolveArtistTopBarIsOverHero(0, 0, heroHeightPx, topBarCenterPx))
        assertTrue(resolveArtistTopBarIsOverHero(0, 899, heroHeightPx, topBarCenterPx))
        assertFalse(resolveArtistTopBarIsOverHero(0, 900, heroHeightPx, topBarCenterPx))
        assertFalse(resolveArtistTopBarIsOverHero(1, 0, heroHeightPx, topBarCenterPx))
        assertTrue(resolveArtistTopBarIsOverHero(0, 0, 100f, 180f).not())
        assertTrue(resolveArtistTopBarIsOverHero(0, 0, Float.NaN, topBarCenterPx))
    }

    @Test
    fun `resolveDetailCornerFaceRecipe resolves cross-polarity cover and hero surfaces continuously without t=0_5 snap`() {
        // Dark cover / Artist hero in Light or Dark mode -> DarkSmall (no LightRegular milky lift)
        val darkFace = resolveDetailCornerFaceRecipe(lightSurfaceWeight = 0f, isOled = false)
        assertEquals(LiquidGlassFaceRecipe.DarkSmall, darkFace)
        assertEquals(LiquidGlassFaceRecipe.DarkSmall.faceFillAlpha, darkFace.faceFillAlpha, 1e-4f)

        // Dark cover / Artist hero in OLED mode -> OledDarkSmall
        val oledDarkFace = resolveDetailCornerFaceRecipe(lightSurfaceWeight = 0f, isOled = true)
        assertEquals(LiquidGlassFaceRecipe.OledDarkSmall, oledDarkFace)

        // Light cover in Light, Dark, or OLED mode -> LightRegular (no DarkSmall muddy roll-off)
        assertEquals(
            LiquidGlassFaceRecipe.LightRegular,
            resolveDetailCornerFaceRecipe(lightSurfaceWeight = 1f, isOled = false),
        )
        assertEquals(
            LiquidGlassFaceRecipe.LightRegular,
            resolveDetailCornerFaceRecipe(lightSurfaceWeight = 1f, isOled = true),
        )

        // Continuous across t = 0.49 -> 0.50 -> 0.51 with zero discrete jump
        val below = resolveDetailCornerFaceRecipe(lightSurfaceWeight = 0.49f, isOled = false)
        val atMid = resolveDetailCornerFaceRecipe(lightSurfaceWeight = 0.50f, isOled = false)
        val above = resolveDetailCornerFaceRecipe(lightSurfaceWeight = 0.51f, isOled = false)
        assertTrue(kotlin.math.abs(atMid.black - below.black) < 0.01f)
        assertTrue(kotlin.math.abs(above.black - atMid.black) < 0.01f)
        assertTrue(kotlin.math.abs(atMid.lumaRollOff - below.lumaRollOff) < 0.01f)
        assertTrue(kotlin.math.abs(above.lumaRollOff - atMid.lumaRollOff) < 0.01f)

        // Continuous contour parameters derived from lerped lightSurfaceWeight have zero t = 0.5 snap
        val darkSpec = resolveDetailCornerGlassSpec(isLightSurface = false, isOverHeroArtwork = true)
        val lightSpec = resolveDetailCornerGlassSpec(isLightSurface = true, isOverHeroArtwork = false)
        val spec49 = lerpDetailCornerGlassSpec(darkSpec, lightSpec, 0.49f)
        val spec51 = lerpDetailCornerGlassSpec(darkSpec, lightSpec, 0.51f)
        val contour49 = resolveDualContrastGlassContourParams(spec49.lightSurfaceWeight, edgeBoost = 0f)
        val contour51 = resolveDualContrastGlassContourParams(spec51.lightSurfaceWeight, edgeBoost = 0f)
        assertTrue(kotlin.math.abs(contour51.darkStrokeAlpha - contour49.darkStrokeAlpha) < 0.005f)
        assertTrue(kotlin.math.abs(contour51.contactCenterRatio - contour49.contactCenterRatio) < 0.02f)
        assertTrue(kotlin.math.abs(contour51.topWhiteAlpha - contour49.topWhiteAlpha) < 0.005f)

        // Non-finite guard falls back cleanly to DarkSmall
        assertEquals(
            LiquidGlassFaceRecipe.DarkSmall,
            resolveDetailCornerFaceRecipe(lightSurfaceWeight = Float.NaN, isOled = false),
        )
    }

    @Test
    fun `detail corner glass controls stay on cached HalfResLiquidBackdropNode fast path`() {
        val candidates = listOf(
            java.io.File("src/main/kotlin/com/amplayer/navidrome/ui/DetailCornerGlassControls.kt"),
            java.io.File("app/src/main/kotlin/com/amplayer/navidrome/ui/DetailCornerGlassControls.kt"),
        )
        val sourceFile = candidates.firstOrNull { it.isFile }
            ?: error("Could not locate DetailCornerGlassControls.kt from ${java.io.File(".").absolutePath}")
        val source = sourceFile.readText()
        val callCount = Regex("""\.liquidBackdropSurface\(""").findAll(source).count()
        val allowHalfResCount = Regex("""allowHalfResBackdrop\s*=\s*true""").findAll(source).count()
        val exteriorShadowPainterCount = Regex("""exteriorShadowPainter\.draw\(""").findAll(source).count()

        assertEquals("Expected 4 DetailCornerGlassControls liquidBackdropSurface call sites", 4, callCount)
        assertEquals("Every DetailCornerGlassControls surface must enable allowHalfResBackdrop = true", callCount, allowHalfResCount)
        assertEquals("Every DetailCornerGlassControls surface must paint shadow via LiquidGlassExteriorShadowPainter", callCount, exteriorShadowPainterCount)
        assertFalse("kyant0 highlight override breaks HalfResLiquidBackdropNode caching", Regex("""\bhighlight\s*=""").containsMatchIn(source))
        assertFalse("kyant0 shadow override breaks HalfResLiquidBackdropNode caching", Regex("""\bshadow\s*=\s*\{""").containsMatchIn(source))
        assertFalse("kyant0 innerShadow override breaks HalfResLiquidBackdropNode caching", Regex("""\binnerShadow\s*=""").containsMatchIn(source))
        assertFalse("kyant0 layerBlock override breaks HalfResLiquidBackdropNode caching", Regex("""\blayerBlock\s*=""").containsMatchIn(source))
    }

    private fun compositeTwoLayers(
        background: Color,
        scrim: Color,
        fill: Color,
    ): Color {
        val afterScrim = alphaBlendOver(foreground = scrim, background = background)
        return alphaBlendOver(foreground = fill, background = afterScrim)
    }

    private fun alphaBlendOver(foreground: Color, background: Color): Color {
        val a = foreground.alpha.coerceIn(0f, 1f)
        val inv = 1f - a
        return Color(
            red = (foreground.red * a + background.red * inv).coerceIn(0f, 1f),
            green = (foreground.green * a + background.green * inv).coerceIn(0f, 1f),
            blue = (foreground.blue * a + background.blue * inv).coerceIn(0f, 1f),
            alpha = 1f,
        )
    }

    private fun wcagContrast(c1: Color, c2: Color): Float {
        val l1 = c1.luminance()
        val l2 = c2.luminance()
        val hi = max(l1, l2)
        val lo = min(l1, l2)
        return (hi + 0.05f) / (lo + 0.05f)
    }
}
