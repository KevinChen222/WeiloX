package com.amplayer.navidrome.core.miniplayer

import com.amplayer.navidrome.core.liquidglass.tokens.LiquidGlassPalette
import com.amplayer.navidrome.core.liquidglass.tuning.LiquidGlassFaceRecipe
import androidx.compose.ui.graphics.Color
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UnifiedMiniPlayerFaceRecipeTest {

    @Test
    fun `resolveMorphVesselFaceRecipe matches light frosted MiniPlayer at p=0 and blends smoothly to dark at p=1`() {
        // Light mode + Dark album (backdropDarkness = 1f): p = 0 stays bright frosted LightOnDark
        // (matching resting MiniPlayerBar without dark-glass inversion), p = 1 blends to DarkSmall.
        val lightOnDarkStart = resolveMorphVesselFaceRecipe(
            isDarkSurface = false,
            isOled = false,
            backdropDarkness = 1f,
            expandProgress = 0f,
        )
        val lightOnDarkEnd = resolveMorphVesselFaceRecipe(
            isDarkSurface = false,
            isOled = false,
            backdropDarkness = 1f,
            expandProgress = 1f,
        )
        assertEquals(LiquidGlassFaceRecipe.LightOnDark, lightOnDarkStart)
        assertEquals(LiquidGlassFaceRecipe.DarkSmall, lightOnDarkEnd)

        val lightOnDarkTintedStart = resolveMorphVesselFaceRecipe(
            isDarkSurface = false,
            isOled = false,
            backdropDarkness = 1f,
            expandProgress = 0f,
            isTinted = true,
        )
        val lightOnDarkTintedEnd = resolveMorphVesselFaceRecipe(
            isDarkSurface = false,
            isOled = false,
            backdropDarkness = 1f,
            expandProgress = 1f,
            isTinted = true,
        )
        assertEquals(LiquidGlassFaceRecipe.LightOnDarkTinted, lightOnDarkTintedStart)
        assertEquals(LiquidGlassFaceRecipe.DarkSmallTinted, lightOnDarkTintedEnd)

        // Dark/OLED themes enforce dark polarity even over bright albums,
        // so both p = 0 and p = 1 stay on DarkSmall / OledDarkSmall (matching light foreground ink).
        val darkOnLightStart = resolveMorphVesselFaceRecipe(
            isDarkSurface = true,
            isOled = false,
            backdropDarkness = 0f,
            expandProgress = 0f,
        )
        val darkOnLightEnd = resolveMorphVesselFaceRecipe(
            isDarkSurface = true,
            isOled = false,
            backdropDarkness = 0f,
            expandProgress = 1f,
        )
        assertEquals(LiquidGlassFaceRecipe.DarkSmall, darkOnLightStart)
        assertEquals(LiquidGlassFaceRecipe.DarkSmall, darkOnLightEnd)

        val oledOnLightStart = resolveMorphVesselFaceRecipe(
            isDarkSurface = true,
            isOled = true,
            backdropDarkness = 0f,
            expandProgress = 0f,
        )
        val oledOnLightEnd = resolveMorphVesselFaceRecipe(
            isDarkSurface = true,
            isOled = true,
            backdropDarkness = 0f,
            expandProgress = 1f,
        )
        assertEquals(LiquidGlassFaceRecipe.OledDarkSmall, oledOnLightStart)
        assertEquals(LiquidGlassFaceRecipe.OledDarkSmall, oledOnLightEnd)

        // Light mode + Bright album (backdropDarkness = 0f): p = 0 uses LightRegular, p = 1 uses DarkSmall
        val lightOnBrightStart = resolveMorphVesselFaceRecipe(
            isDarkSurface = false,
            isOled = false,
            backdropDarkness = 0f,
            expandProgress = 0f,
        )
        val lightOnBrightEnd = resolveMorphVesselFaceRecipe(
            isDarkSurface = false,
            isOled = false,
            backdropDarkness = 0f,
            expandProgress = 1f,
        )
        assertEquals(LiquidGlassFaceRecipe.LightRegular, lightOnBrightStart)
        assertEquals(LiquidGlassFaceRecipe.DarkSmall, lightOnBrightEnd)

        // Smooth monotonic progression from p = 0 -> 1 in light mode (over both bright and dark covers)
        for (darkness in listOf(0f, 1f)) {
            var prev = resolveMorphVesselFaceRecipe(
                isDarkSurface = false,
                isOled = false,
                backdropDarkness = darkness,
                expandProgress = 0f,
            )
            for (i in 1..50) {
                val p = i / 50f
                val cur = resolveMorphVesselFaceRecipe(
                    isDarkSurface = false,
                    isOled = false,
                    backdropDarkness = darkness,
                    expandProgress = p,
                )
                assertTrue(cur.lumaRollOff >= prev.lumaRollOff - 1e-5f)
                assertTrue(cur.faceFillAlpha <= prev.faceFillAlpha + 1e-5f)
                assertTrue(abs(cur.black - prev.black) < 0.03f)
                prev = cur
            }
        }

        // Non-finite progress/darkness guards stay safe
        val safeNaN = resolveMorphVesselFaceRecipe(
            isDarkSurface = false,
            isOled = false,
            backdropDarkness = Float.NaN,
            expandProgress = Float.NaN,
        )
        assertEquals(LiquidGlassFaceRecipe.LightRegular, safeNaN)
    }

    @Test
    fun `resolveRestingGlassTokens clamps dark theme bright backdrop to dark floor`() {
        val brightTokens = MiniPlayerMorphEngine.resolveRestingGlassTokens(
            dynamicPalette = null,
            isDarkSurface = true,
            glassTintBar = Color(0xCC1C1C1E),
            glassBorderHighlight = Color.White,
            defaultSurfaceTint = Color(0xCC1C1C1E),
            backdropDarkness = 0f,
        )
        val darkTokens = MiniPlayerMorphEngine.resolveRestingGlassTokens(
            dynamicPalette = null,
            isDarkSurface = true,
            glassTintBar = Color(0xCC1C1C1E),
            glassBorderHighlight = Color.White,
            defaultSurfaceTint = Color(0xCC1C1C1E),
            backdropDarkness = 1f,
        )
        assertTrue(brightTokens.backdropFill.alpha > darkTokens.backdropFill.alpha)
    }

    @Test
    fun `Tinted tier resolves a denser MiniPlayer face recipe than Clear`() {
        val tintedLight = resolveMorphVesselFaceRecipe(
            isDarkSurface = false,
            isOled = false,
            backdropDarkness = 0f,
            expandProgress = 0f,
            isTinted = true,
        )
        val clearLight = resolveMorphVesselFaceRecipe(
            isDarkSurface = false,
            isOled = false,
            backdropDarkness = 0f,
            expandProgress = 0f,
            isTinted = false,
        )
        assertEquals(LiquidGlassFaceRecipe.LightRegularTinted, tintedLight)
        assertEquals(LiquidGlassFaceRecipe.LightRegular, clearLight)
        assertTrue(
            "Tinted light face must carry denser frost than Clear",
            tintedLight.faceFillAlpha > clearLight.faceFillAlpha,
        )

        val tintedDark = resolveMorphVesselFaceRecipe(
            isDarkSurface = true,
            isOled = false,
            backdropDarkness = 1f,
            expandProgress = 0f,
            isTinted = true,
        )
        val clearDark = resolveMorphVesselFaceRecipe(
            isDarkSurface = true,
            isOled = false,
            backdropDarkness = 1f,
            expandProgress = 0f,
            isTinted = false,
        )
        assertEquals(LiquidGlassFaceRecipe.DarkSmallTinted, tintedDark)
        assertEquals(LiquidGlassFaceRecipe.DarkSmall, clearDark)
        assertTrue("Tinted dark face compresses highlights harder", tintedDark.lumaRollOff > clearDark.lumaRollOff)
        assertTrue("Tinted dark face adds denser fill", tintedDark.faceFillAlpha > clearDark.faceFillAlpha)

        val oledTinted = resolveMorphVesselFaceRecipe(
            isDarkSurface = true,
            isOled = true,
            backdropDarkness = 1f,
            expandProgress = 0f,
            isTinted = true,
        )
        assertEquals(LiquidGlassFaceRecipe.OledDarkSmallTinted, oledTinted)
        assertTrue(
            "OLED tinted face must be denser than the non-OLED tinted face",
            oledTinted.faceFillAlpha > tintedDark.faceFillAlpha,
        )
    }

    @Test
    fun `resolveMorphVesselFaceRecipe converges to dark polarity by p=0_36 when useCompactArtworkAnchor is true`() {
        for (isTinted in listOf(false, true)) {
            val expectedDark = if (isTinted) LiquidGlassFaceRecipe.DarkSmallTinted else LiquidGlassFaceRecipe.DarkSmall
            val expectedRest = if (isTinted) LiquidGlassFaceRecipe.LightRegularTinted else LiquidGlassFaceRecipe.LightRegular

            val atRest = resolveMorphVesselFaceRecipe(
                isDarkSurface = false,
                isOled = false,
                backdropDarkness = 0f,
                expandProgress = 0f,
                isTinted = isTinted,
                useCompactArtworkAnchor = true,
            )
            assertEquals("p=0 must preserve resting light frosted parity", expectedRest, atRest)

            val compactMid = resolveMorphVesselFaceRecipe(
                isDarkSurface = false,
                isOled = false,
                backdropDarkness = 0f,
                expandProgress = 0.18f,
                isTinted = isTinted,
                useCompactArtworkAnchor = true,
            )
            val regularMid = resolveMorphVesselFaceRecipe(
                isDarkSurface = false,
                isOled = false,
                backdropDarkness = 0f,
                expandProgress = 0.18f,
                isTinted = isTinted,
                useCompactArtworkAnchor = false,
            )
            assertTrue(
                "Compact anchor must converge toward dark polarity faster than regular expand at p=0.18",
                compactMid.lumaRollOff > regularMid.lumaRollOff &&
                    compactMid.faceFillAlpha < regularMid.faceFillAlpha,
            )

            val atCompactEnd = resolveMorphVesselFaceRecipe(
                isDarkSurface = false,
                isOled = false,
                backdropDarkness = 0f,
                expandProgress = MiniPlayerMorphEngine.COMPACT_ANCHOR_BACKGROUND_FADE_END_PROGRESS,
                isTinted = isTinted,
                useCompactArtworkAnchor = true,
            )
            assertEquals("Compact anchor must reach full dark polarity by p=0.36", expectedDark, atCompactEnd)
        }
    }
}
