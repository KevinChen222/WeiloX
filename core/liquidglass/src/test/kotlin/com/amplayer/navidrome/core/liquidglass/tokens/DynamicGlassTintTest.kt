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
    fun `CONTEXT_MENU stays genuinely translucent across OLED dark, rich colored, and bright light canvases`() {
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
        val purple = DynamicGlassTint.resolve(
            role = GlassSurfaceRole.CONTEXT_MENU,
            palette = richPurplePalette,
            isDarkSurface = true,
        )
        val warm = DynamicGlassTint.resolve(
            role = GlassSurfaceRole.CONTEXT_MENU,
            palette = warmAmberPalette,
            isDarkSurface = true,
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

        listOf(oled, neutralDark, purple, warm, warmOnLightTheme).forEach { tokens ->
            // Allow +/- 0.005f headroom for Compose 8-bit ARGB Color channel quantization
            assertTrue("primaryFill alpha ${tokens.primaryFill.alpha} must be in [0.415, 0.485]", tokens.primaryFill.alpha in 0.415f..0.485f)
            assertTrue("secondaryFill alpha ${tokens.secondaryFill.alpha} must be in [0.455, 0.525]", tokens.secondaryFill.alpha in 0.455f..0.525f)
            assertTrue("Specular top border should be brighter than bottom rim", tokens.borderTop.alpha > tokens.borderBottom.alpha)
        }

        assertTrue("Light context menu primaryFill alpha ${brightLight.primaryFill.alpha} must be in [0.535, 0.605]", brightLight.primaryFill.alpha in 0.535f..0.605f)
        assertTrue("Light context menu secondaryFill alpha ${brightLight.secondaryFill.alpha} must be in [0.535, 0.605]", brightLight.secondaryFill.alpha in 0.535f..0.605f)
        assertTrue("Light context menu uses dark primary ink", brightLight.labelPrimary.red < 0.15f)

        assertTrue("Purple veil should be slightly richer than OLED dark", purple.primaryFill.alpha > oled.primaryFill.alpha)
        assertTrue("Warm bright amber veil should be richer than purple", warm.primaryFill.alpha > purple.primaryFill.alpha)

        assertNotEquals(neutralDark.primaryFill.copy(alpha = 1f), purple.primaryFill.copy(alpha = 1f))
        assertNotEquals(purple.primaryFill.copy(alpha = 1f), warm.primaryFill.copy(alpha = 1f))
        assertTrue("Purple menu infuses more blue than warm amber", purple.primaryFill.blue > warm.primaryFill.blue)
        assertTrue("Warm amber menu infuses more red than purple", warm.primaryFill.red > purple.primaryFill.red)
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
                    assertTrue("$role primaryFill alpha in [0.05, 0.72]", tokens.primaryFill.alpha in 0.05f..0.72f)
                    assertTrue("$role secondaryFill alpha in [0.05, 0.72]", tokens.secondaryFill.alpha in 0.05f..0.72f)
                    assertTrue("$role borderTop > borderBottom", tokens.borderTop.alpha > tokens.borderBottom.alpha)
                    assertTrue("$role labelPrimary legible alpha >= 0.90", tokens.labelPrimary.alpha >= 0.90f)
                    assertTrue("$role destructive fully opaque", tokens.destructive.alpha >= 0.95f)
                }
            }
        }
    }
}
