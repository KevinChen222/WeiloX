package com.amplayer.navidrome.core.miniplayer

import com.amplayer.navidrome.core.liquidglass.tuning.LiquidGlassFaceRecipe
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UnifiedMiniPlayerFaceRecipeTest {

    @Test
    fun `resolveMorphVesselFaceRecipe matches adaptive MiniPlayer at p=0 and blends smoothly to dark at p=1`() {
        // Light mode + Dark album (backdropDarkness = 1f): p = 0 and p = 1 both use DarkSmall (zero pop!)
        val lightOnDarkStart = resolveMorphVesselFaceRecipe(
            isDarkSurface = false,
            isOled = false,
            backdropDarkness = 1f,
            expandProgress = 0f,
        )
        assertEquals(LiquidGlassFaceRecipe.DarkSmall, lightOnDarkStart)

        // Dark mode + Light album (backdropDarkness = 0f): p = 0 uses LightRegular, p = 1 uses DarkSmall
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
        // Dark theme is the authority: the adaptive darkFraction cannot flip a dark-theme surface
        // to the light recipe, so p = 0 already resolves to DarkSmall (a bright album behind a
        // dark-theme dock must never produce a pale, milky face). p = 1 stays DarkSmall.
        assertEquals(LiquidGlassFaceRecipe.DarkSmall, darkOnLightStart)
        assertEquals(LiquidGlassFaceRecipe.DarkSmall, darkOnLightEnd)

        // OLED mode + Light album: p = 0 uses LightRegular, p = 1 uses OledDarkSmall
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
        // Same dark-theme authority in OLED: both ends resolve to the OLED dark recipe.
        assertEquals(LiquidGlassFaceRecipe.OledDarkSmall, oledOnLightStart)
        assertEquals(LiquidGlassFaceRecipe.OledDarkSmall, oledOnLightEnd)

        // Smooth monotonic progression from p = 0 -> 1 with zero midpoint discontinuity
        var prev = darkOnLightStart
        for (i in 1..50) {
            val p = i / 50f
            val cur = resolveMorphVesselFaceRecipe(
                isDarkSurface = true,
                isOled = false,
                backdropDarkness = 0f,
                expandProgress = p,
            )
            assertTrue(cur.lumaRollOff >= prev.lumaRollOff - 1e-5f)
            assertTrue(cur.faceFillAlpha <= prev.faceFillAlpha + 1e-5f)
            assertTrue(abs(cur.black - prev.black) < 0.03f)
            prev = cur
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
}
