package com.amplayer.navidrome.core.liquidglass.tokens

import androidx.compose.ui.graphics.Color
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
            // Allow +/- 0.005f headroom for Compose 8-bit ARGB Color channel quantization
            assertTrue("Dark primaryFill alpha ${tokens.primaryFill.alpha} must be in [0.715, 0.765]", tokens.primaryFill.alpha in 0.715f..0.765f)
            assertTrue("Dark secondaryFill alpha ${tokens.secondaryFill.alpha} must be in [0.755, 0.805]", tokens.secondaryFill.alpha in 0.755f..0.805f)
            assertTrue("Specular top border should be brighter than bottom rim", tokens.borderTop.alpha > tokens.borderBottom.alpha)
            assertTrue("Dark context menu uses white primary ink", tokens.labelPrimary.red > 0.90f && tokens.labelPrimary.green > 0.90f && tokens.labelPrimary.blue > 0.90f)
            assertTrue("Dark context menu uses light secondary ink", tokens.labelSecondary.red > 0.85f)
            assertTrue("Dark context menu uses light tertiary ink", tokens.labelTertiary.red > 0.85f)
        }

        // Light mode MUST always produce a light frosted panel with unified dark ink, even when
        // an immersive album/artwork anchorColor is present (e.g. SOUR purple or warm amber).
        listOf(brightLight, purpleOnLightTheme, warmOnLightTheme).forEach { tokens ->
            assertTrue("Light primaryFill alpha ${tokens.primaryFill.alpha} must be in [0.755, 0.765]", tokens.primaryFill.alpha in 0.755f..0.765f)
            assertTrue("Light secondaryFill alpha ${tokens.secondaryFill.alpha} must be in [0.715, 0.725]", tokens.secondaryFill.alpha in 0.715f..0.725f)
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
        assertTrue("Dark clear control stays translucent", warmDark.primaryFill.alpha in 0.26f..0.42f)
        assertTrue("Light clear control stays airy translucent <= 0.44", lightNeutral.primaryFill.alpha in 0.36f..0.44f)
    }

    @Test
    fun `BOTTOM_DOCK and MINI_PLAYER adapt luminance and hue across all canvases while remaining translucent`() {
        listOf(GlassSurfaceRole.BOTTOM_DOCK, GlassSurfaceRole.MINI_PLAYER).forEach { role ->
            val oled = DynamicGlassTint.resolve(role, palette = oledDarkPalette, isDarkSurface = true)
            val purple = DynamicGlassTint.resolve(role, palette = richPurplePalette, isDarkSurface = true)
            val warm = DynamicGlassTint.resolve(role, palette = warmAmberPalette, isDarkSurface = true)
            val light = DynamicGlassTint.resolve(role, palette = null, isDarkSurface = false)

            assertTrue("$role warm alpha should exceed OLED", warm.primaryFill.alpha > oled.primaryFill.alpha)
            assertTrue("$role purple alpha should exceed OLED", purple.primaryFill.alpha > oled.primaryFill.alpha)
            assertTrue("$role dark/immersive stays translucent <= 0.48", warm.primaryFill.alpha <= 0.48f)
            assertTrue("$role light neutral stays translucent <= 0.50", light.primaryFill.alpha <= 0.50f)
            assertNotEquals(oled.primaryFill.copy(alpha = 1f), purple.primaryFill.copy(alpha = 1f))
            assertNotEquals(purple.primaryFill.copy(alpha = 1f), warm.primaryFill.copy(alpha = 1f))
        }

        val dock = DynamicGlassTint.resolve(GlassSurfaceRole.BOTTOM_DOCK, palette = oledDarkPalette, isDarkSurface = true)
        val mini = DynamicGlassTint.resolve(GlassSurfaceRole.MINI_PLAYER, palette = oledDarkPalette, isDarkSurface = true)
        assertTrue("MINI_PLAYER has slightly richer fill than BOTTOM_DOCK", mini.primaryFill.alpha > dock.primaryFill.alpha)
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
                    assertTrue("$role primaryFill alpha in [0.05, 0.82]", tokens.primaryFill.alpha in 0.05f..0.82f)
                    assertTrue("$role secondaryFill alpha in [0.05, 0.82]", tokens.secondaryFill.alpha in 0.05f..0.82f)
                    assertTrue("$role borderTop > borderBottom", tokens.borderTop.alpha > tokens.borderBottom.alpha)
                    assertTrue("$role labelPrimary legible alpha >= 0.90", tokens.labelPrimary.alpha >= 0.90f)
                    assertTrue("$role destructive fully opaque", tokens.destructive.alpha >= 0.95f)
                }
            }
        }
    }
}
