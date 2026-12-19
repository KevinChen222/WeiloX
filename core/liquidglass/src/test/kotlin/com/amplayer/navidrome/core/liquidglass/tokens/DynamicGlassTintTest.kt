package com.amplayer.navidrome.core.liquidglass.tokens

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DynamicGlassTintTest {

    private val oledDarkPalette = LiquidGlassPalette(
        anchorColor = Color(0xFF0A0A0E),
        accentColorLight = Color(0xFFFA233B),
        accentColorDark = Color(0xFFFF375F),
        isAchromatic = true,
    )

    private val richPurplePalette = LiquidGlassPalette(
        anchorColor = Color(0xFF6B3FA0),
        accentColorLight = Color(0xFF7D43BF),
        accentColorDark = Color(0xFFC292FF),
        isAchromatic = false,
    )

    private val warmAmberPalette = LiquidGlassPalette(
        anchorColor = Color(0xFFC98A2E),
        accentColorLight = Color(0xFFB87414),
        accentColorDark = Color(0xFFFFC266),
        isAchromatic = false,
    )

    @Test
    fun `CONTEXT_MENU follows isDarkSurface polarity regardless of anchorColor and keeps legible frosting`() {
        val oled = DynamicGlassTint.resolve(
            role = GlassSurfaceRole.CONTEXT_MENU,
            palette = oledDarkPalette,
            isDarkSurface = true,
        )
        val neutralDark = DynamicGlassTint.resolve(
            role = GlassSurfaceRole.CONTEXT_MENU,
            palette = null,
            isDarkSurface = true,
        )
        val purpleDark = DynamicGlassTint.resolve(
            role = GlassSurfaceRole.CONTEXT_MENU,
            palette = richPurplePalette,
            isDarkSurface = true,
        )
        val warmDark = DynamicGlassTint.resolve(
            role = GlassSurfaceRole.CONTEXT_MENU,
            palette = warmAmberPalette,
            isDarkSurface = true,
        )
        val purpleOnLightTheme = DynamicGlassTint.resolve(
            role = GlassSurfaceRole.CONTEXT_MENU,
            palette = richPurplePalette,
            isDarkSurface = false,
        )
        val warmOnLightTheme = DynamicGlassTint.resolve(
            role = GlassSurfaceRole.CONTEXT_MENU,
            palette = warmAmberPalette,
            isDarkSurface = false,
        )
        val brightLight = DynamicGlassTint.resolve(
            role = GlassSurfaceRole.CONTEXT_MENU,
            palette = null,
            isDarkSurface = false,
        )

        listOf(oled, neutralDark, purpleDark, warmDark).forEach { tokens ->
            // De-fogged live API 33+ veil (0.14–0.20f) pairs with Glasmio Dark Large lumaRollOff=0.65
            assertTrue("Dark primaryFill alpha ${tokens.primaryFill.alpha} must be in [0.135, 0.195]", tokens.primaryFill.alpha in 0.135f..0.195f)
            assertTrue("Dark secondaryFill alpha ${tokens.secondaryFill.alpha} must be in [0.145, 0.205]", tokens.secondaryFill.alpha in 0.145f..0.205f)
            assertTrue("Specular top border should be brighter than bottom rim", tokens.borderTop.alpha > tokens.borderBottom.alpha)
            assertTrue("Dark context menu uses white primary ink", tokens.labelPrimary.red > 0.90f && tokens.labelPrimary.green > 0.90f && tokens.labelPrimary.blue > 0.90f)
            assertTrue("Dark context menu uses light secondary ink", tokens.labelSecondary.red > 0.85f)
            assertTrue("Dark context menu uses light tertiary ink", tokens.labelTertiary.red > 0.85f)
        }

        // Light mode MUST always produce a light frosted panel with unified dark ink, even when
        // an immersive album/artwork anchorColor is present (e.g. SOUR purple or warm amber).
        listOf(brightLight, purpleOnLightTheme, warmOnLightTheme).forEach { tokens ->
            assertTrue("Light primaryFill alpha ${tokens.primaryFill.alpha} must be in [0.175, 0.225]", tokens.primaryFill.alpha in 0.175f..0.225f)
            assertTrue("Light secondaryFill alpha ${tokens.secondaryFill.alpha} must be in [0.155, 0.205]", tokens.secondaryFill.alpha in 0.155f..0.205f)
            assertTrue("Light context menu surface must remain bright", tokens.primaryFill.red > 0.85f && tokens.primaryFill.green > 0.85f && tokens.primaryFill.blue > 0.85f)
            assertTrue("Light context menu uses dark primary ink", tokens.labelPrimary.red < 0.15f && tokens.labelPrimary.green < 0.15f && tokens.labelPrimary.blue < 0.15f)
            assertTrue("Light context menu uses dark secondary ink", tokens.labelSecondary.red < 0.30f && tokens.labelSecondary.green < 0.30f && tokens.labelSecondary.blue < 0.30f)
            assertTrue("Light context menu uses dark tertiary ink", tokens.labelTertiary.red < 0.30f)
        }

        assertNotEquals(brightLight.primaryFill.copy(alpha = 1f), purpleOnLightTheme.primaryFill.copy(alpha = 1f))
        assertTrue("Light purple menu subtly infuses cooler hue than warm amber", purpleOnLightTheme.primaryFill.blue > warmOnLightTheme.primaryFill.blue)

        assertTrue("Purple veil should be slightly richer than OLED dark", purpleDark.primaryFill.alpha > oled.primaryFill.alpha)
        assertTrue("Warm bright amber veil should be richer than purple", warmDark.primaryFill.alpha > purpleDark.primaryFill.alpha)

        assertNotEquals(neutralDark.primaryFill.copy(alpha = 1f), purpleDark.primaryFill.copy(alpha = 1f))
        assertNotEquals(purpleDark.primaryFill.copy(alpha = 1f), warmDark.primaryFill.copy(alpha = 1f))
        assertTrue("Purple menu infuses more blue than warm amber", purpleDark.primaryFill.blue > warmDark.primaryFill.blue)
        assertTrue("Warm amber menu infuses more red than purple", warmDark.primaryFill.red > purpleDark.primaryFill.red)
    }

    @Test
    fun `ON_ARTWORK_BUTTON scales dark scrim with backdrop luminance and keeps translucent veil`() {
        val oled = DynamicGlassTint.resolve(
            role = GlassSurfaceRole.ON_ARTWORK_BUTTON,
            palette = oledDarkPalette,
            isDarkSurface = true,
        )
        val purple = DynamicGlassTint.resolve(
            role = GlassSurfaceRole.ON_ARTWORK_BUTTON,
            palette = richPurplePalette,
            isDarkSurface = true,
        )
        val warm = DynamicGlassTint.resolve(
            role = GlassSurfaceRole.ON_ARTWORK_BUTTON,
            palette = warmAmberPalette,
            isDarkSurface = true,
        )

        assertTrue("Warm bright cover needs stronger dark scrim than OLED", warm.secondaryFill.alpha > oled.secondaryFill.alpha)
        assertTrue("Purple dark scrim sits between OLED and warm amber", purple.secondaryFill.alpha in oled.secondaryFill.alpha..warm.secondaryFill.alpha)
        assertTrue("OLED dark cover has slightly brighter misty veil than bright warm cover", oled.primaryFill.alpha > warm.primaryFill.alpha)
        assertTrue("primaryFill stays translucent", warm.primaryFill.alpha in 0.12f..0.22f)
        assertTrue("secondaryFill scrim stays translucent", warm.secondaryFill.alpha in 0.14f..0.26f)
    }

    @Test
    fun `CLEAR_CONTROL adapts to luminance across dark, colored, and light canvases`() {
        val oled = DynamicGlassTint.resolve(
            role = GlassSurfaceRole.CLEAR_CONTROL,
            palette = oledDarkPalette,
            isDarkSurface = true,
        )
        val warmDark = DynamicGlassTint.resolve(
            role = GlassSurfaceRole.CLEAR_CONTROL,
            palette = warmAmberPalette,
            isDarkSurface = true,
        )
        val lightNeutral = DynamicGlassTint.resolve(
            role = GlassSurfaceRole.CLEAR_CONTROL,
            palette = null,
            isDarkSurface = false,
        )

        assertTrue("Brighter backdrop increases dark clear control veil", warmDark.primaryFill.alpha > oled.primaryFill.alpha)
        assertTrue("Dark clear control stays de-fogged in [0.005, 0.065]", warmDark.primaryFill.alpha in 0.005f..0.065f)
        assertTrue("Light clear control stays de-fogged in [0.035, 0.085]", lightNeutral.primaryFill.alpha in 0.035f..0.085f)
    }

    @Test
    fun `BOTTOM_DOCK and MINI_PLAYER adapt luminance and hue across all canvases while remaining de-fogged`() {
        listOf(GlassSurfaceRole.BOTTOM_DOCK, GlassSurfaceRole.MINI_PLAYER).forEach { role ->
            val oled = DynamicGlassTint.resolve(role, palette = oledDarkPalette, isDarkSurface = true)
            val purple = DynamicGlassTint.resolve(role, palette = richPurplePalette, isDarkSurface = true)
            val warm = DynamicGlassTint.resolve(role, palette = warmAmberPalette, isDarkSurface = true)
            val darkNeutral = DynamicGlassTint.resolve(role, palette = null, isDarkSurface = true)
            val light = DynamicGlassTint.resolve(role, palette = null, isDarkSurface = false)
            val lightOverDarkPalette = DynamicGlassTint.resolve(role, palette = oledDarkPalette, isDarkSurface = false)
            val lightOverPurplePalette = DynamicGlassTint.resolve(role, palette = richPurplePalette, isDarkSurface = false)

            assertTrue("$role warm alpha should exceed OLED", warm.primaryFill.alpha > oled.primaryFill.alpha)
            assertTrue("$role purple alpha should exceed OLED", purple.primaryFill.alpha > oled.primaryFill.alpha)
            assertTrue("$role artwork-infused veil stays in [0.095, 0.165]", warm.primaryFill.alpha in 0.095f..0.165f)
            assertTrue("$role dark neutral stays de-fogged in [0.005, 0.065]", darkNeutral.primaryFill.alpha in 0.005f..0.065f)
            assertTrue("$role light neutral stays de-fogged in [0.055, 0.105]", light.primaryFill.alpha in 0.055f..0.105f)
            assertTrue(
                "$role light mode over dark/rich palette stays bright light-frosted with dark ink",
                lightOverDarkPalette.primaryFill.red > 0.85f &&
                    lightOverDarkPalette.primaryFill.green > 0.85f &&
                    lightOverDarkPalette.primaryFill.blue > 0.85f &&
                    lightOverDarkPalette.labelPrimary.red < 0.15f &&
                    lightOverPurplePalette.primaryFill.red > 0.85f &&
                    lightOverPurplePalette.labelPrimary.red < 0.15f,
            )
            assertNotEquals(oled.primaryFill.copy(alpha = 1f), purple.primaryFill.copy(alpha = 1f))
            assertNotEquals(purple.primaryFill.copy(alpha = 1f), warm.primaryFill.copy(alpha = 1f))
        }

        val dock = DynamicGlassTint.resolve(GlassSurfaceRole.BOTTOM_DOCK, palette = oledDarkPalette, isDarkSurface = true)
        val mini = DynamicGlassTint.resolve(GlassSurfaceRole.MINI_PLAYER, palette = oledDarkPalette, isDarkSurface = true)
        assertTrue("MINI_PLAYER has slightly richer fill than BOTTOM_DOCK", mini.primaryFill.alpha > dock.primaryFill.alpha)

        // Glasmio API 29-32 static fallback fills
        val lightFallback = DynamicGlassTint.resolveStaticFallbackFill(isDarkSurface = false)
        val darkFallback = DynamicGlassTint.resolveStaticFallbackFill(isDarkSurface = true, isOled = false)
        val oledFallback = DynamicGlassTint.resolveStaticFallbackFill(isDarkSurface = true, isOled = true)
        assertEquals(Color(0xFFF8F8FA).copy(alpha = 0.64f), lightFallback)
        assertEquals(Color(0xFF1C1C1E).copy(alpha = 0.54f), darkFallback)
        assertEquals(Color(0xFF121216).copy(alpha = 0.62f), oledFallback)
    }

    @Test
    fun `all five GlassSurfaceRole entries produce valid finite tokens across every theme`() {
        val palettes = listOf(null, oledDarkPalette, richPurplePalette, warmAmberPalette)
        GlassSurfaceRole.entries.forEach { role ->
            palettes.forEach { palette ->
                listOf(true, false).forEach { isDark ->
                    val tokens = DynamicGlassTint.resolve(
                        role = role,
                        palette = palette,
                        isDarkSurface = isDark,
                    )
                    assertTrue("$role primaryFill alpha in [0.005, 0.28]", tokens.primaryFill.alpha in 0.005f..0.28f)
                    assertTrue("$role secondaryFill alpha in [0.005, 0.28]", tokens.secondaryFill.alpha in 0.005f..0.28f)
                    assertTrue("$role borderTop > borderBottom", tokens.borderTop.alpha > tokens.borderBottom.alpha)
                    assertTrue("$role labelPrimary legible alpha >= 0.90", tokens.labelPrimary.alpha >= 0.90f)
                    assertTrue("$role destructive fully opaque", tokens.destructive.alpha >= 0.95f)
                }
            }
        }
    }
}
