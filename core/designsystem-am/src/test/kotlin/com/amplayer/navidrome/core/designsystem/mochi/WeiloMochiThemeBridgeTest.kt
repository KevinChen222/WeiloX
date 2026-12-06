package com.amplayer.navidrome.core.designsystem.mochi

import androidx.compose.animation.core.SpringSpec
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.designsystem.theme.AmDarkColors
import com.amplayer.navidrome.core.designsystem.theme.AmLightColors
import com.amplayer.navidrome.core.designsystem.theme.AmOledBlackColors
import com.amplayer.navidrome.core.designsystem.theme.AmThemeMode
import com.amplayer.navidrome.core.liquidglass.tokens.LiquidGlassTier
import com.amplayer.navidrome.core.liquidglass.tuning.LiquidGlassTuning
import com.amplayer.navidrome.core.liquidglass.tuning.LiquidOpticsPresets
import com.amplayer.navidrome.core.liquidglass.tuning.LiquidOpticsSpec
import com.amplayer.navidrome.core.liquidglass.tuning.LiquidPressHighlightTuning
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import ui.feice.mochi.icons.MochiIconStyle
import ui.feice.mochi.theme.MochiGraphicsLevel
import ui.feice.mochi.theme.defaultMotionScheme
import ui.feice.mochi.theme.defaultTextStyles

class WeiloMochiThemeBridgeTest {

    @Test
    fun fourStateThemeMode_mapsBrandRedAndOledSurfacesAccurately() {
        val light = buildWeiloMochiColorScheme(AmThemeMode.LIGHT, systemInDarkTheme = true)
        assertFalse(light.isDark)
        assertEquals(AmLightColors.brandPrimary, light.primary)
        assertEquals(AmLightColors.onBrandPrimary, light.onPrimary)
        assertEquals(AmLightColors.destructive, light.error)

        val dark = buildWeiloMochiColorScheme(AmThemeMode.DARK, systemInDarkTheme = false)
        assertTrue(dark.isDark)
        assertEquals(AmDarkColors.brandPrimary, dark.primary)
        assertEquals(Color(0xFF1C1C1E), dark.surfaceContainer)

        val systemLight = buildWeiloMochiColorScheme(AmThemeMode.SYSTEM, systemInDarkTheme = false)
        assertEquals(light, systemLight)

        val systemDark = buildWeiloMochiColorScheme(AmThemeMode.SYSTEM, systemInDarkTheme = true)
        assertEquals(dark, systemDark)

        val oled = buildWeiloMochiColorScheme(AmThemeMode.OLED_BLACK, systemInDarkTheme = false)
        assertTrue(oled.isDark)
        assertEquals(AmOledBlackColors.brandPrimary, oled.primary)
        assertEquals(Color.Black, oled.background)
        assertEquals(Color.Black, oled.surface)
        assertEquals(Color.Black, oled.surfaceContainerLowest)
        assertEquals(WeiloOledCardElevatedColor, oled.surfaceContainer)
        assertEquals(Color(0xFF121214), oled.surfaceContainer)
        assertNotEquals(oled.surface, oled.surfaceContainer)
        assertNotEquals(dark.surfaceContainer, oled.surfaceContainer)
        assertEquals(AmOledBlackColors.surfaceElevated, oled.surfaceContainerHigh)
    }

    @Test
    fun iosPaletteBridge_appliesWeiloBrandPrimaryBrandTextAndOledSurfaces() {
        val lightPalette = buildWeiloIosPalette(AmLightColors)
        assertEquals(AmLightColors.brandPrimary, lightPalette.tint)
        assertEquals(AmLightColors.brandText, lightPalette.link)
        assertEquals(AmLightColors.destructive, lightPalette.red)

        val oledPalette = buildWeiloIosPalette(AmOledBlackColors)
        assertEquals(AmOledBlackColors.brandPrimary, oledPalette.tint)
        assertEquals(AmOledBlackColors.brandText, oledPalette.link)
        assertEquals(Color.Black, oledPalette.background)
        assertEquals(Color.Black, oledPalette.groupedBackground)
        assertEquals(WeiloOledCardElevatedColor, oledPalette.secondaryBackground)
        assertEquals(WeiloOledCardElevatedColor, oledPalette.secondaryGroupedBackground)
        assertEquals(AmOledBlackColors.surfaceElevated, oledPalette.tertiaryBackground)
    }

    @Test
    fun customFontAndSlowMotionBridge_propagateWithoutMutatingDefaults() {
        assertSame(defaultTextStyles(), buildWeiloMochiTextStyles(customFontFamily = null))

        val customStyles = buildWeiloMochiTextStyles(customFontFamily = FontFamily.Serif)
        assertEquals(FontFamily.Serif, customStyles.largeTitle.fontFamily)
        assertEquals(FontFamily.Serif, customStyles.navTitle.fontFamily)
        assertEquals(FontFamily.Serif, customStyles.body.fontFamily)
        assertEquals(FontFamily.Serif, customStyles.bodyLarge.fontFamily)
        assertEquals(FontFamily.Serif, customStyles.footnote.fontFamily)

        assertSame(defaultMotionScheme(), buildWeiloMochiMotionScheme(timeScale = 1.0f))

        val halfSpeed = buildWeiloMochiMotionScheme(timeScale = 0.5f)
        val defaultSpatial = halfSpeed.defaultSpatial as SpringSpec<Float>
        // k' = k * 0.5^2 = 380 * 0.25 = 95
        assertEquals(95f, defaultSpatial.stiffness, 0.01f)
        assertEquals(0.8f, defaultSpatial.dampingRatio, 0.001f)
    }

    @Test
    fun scrollableContainerNodeTraverseKey_resolvesOnCompose1_11_2() {
        // Matches ui.feice.mochi.gesture.MochiPressRhythm.kt reflection contract for 90ms scroll delay.
        val clazz = Class.forName("androidx.compose.foundation.gestures.ScrollableContainerNode")
        val field = clazz.getField("TraverseKey")
        val key = field.get(null)
        assertNotNull(
            "ScrollableContainerNode.TraverseKey must resolve non-null on Compose 1.11.2 so MochiPressRhythm preserves scroll press delay",
            key,
        )
    }

    @Test
    fun api29To32FallbackTier_degradesSafelyWithoutAgslShaders() {
        for (sdk in 29..30) {
            val tier = resolveWeiloMochiGraphicsTier(sdkInt = sdk)
            assertEquals(MochiGraphicsLevel.Mid, tier.level)
            assertFalse("API $sdk must disable AGSL glass", tier.enableGlass)
            assertFalse("API $sdk must disable RenderEffect blur", tier.enableBlur)
        }

        for (sdk in 31..32) {
            val tier = resolveWeiloMochiGraphicsTier(sdkInt = sdk)
            assertEquals(MochiGraphicsLevel.Mid, tier.level)
            assertFalse("API $sdk must disable AGSL glass", tier.enableGlass)
            assertTrue("API $sdk supports RenderEffect blur", tier.enableBlur)
        }

        for (sdk in listOf(33, 34, 35, 36)) {
            val live = resolveWeiloMochiGraphicsTier(sdkInt = sdk, glassTier = LiquidGlassTier.ULTRA_LIQUID_GLASS)
            assertEquals(MochiGraphicsLevel.High, live.level)
            assertTrue("API $sdk enables glass", live.enableGlass)
            assertTrue("API $sdk enables blur", live.enableBlur)

            val staticOverride = resolveWeiloMochiGraphicsTier(sdkInt = sdk, glassTier = LiquidGlassTier.FEATHER_STATIC)
            assertEquals(MochiGraphicsLevel.Mid, staticOverride.level)
            assertFalse(staticOverride.enableGlass)
            assertFalse(staticOverride.enableBlur)
        }
    }

    @Test
    fun glassTuningBridge_alignsWithLiquidGlassTuningAndDisablesPollingLuma() {
        val defaultMochiTuning = buildWeiloMochiGlassTuning(LiquidGlassTuning.Default)
        assertEquals(4.dp, defaultMochiTuning.regularBlurRadius)
        assertEquals(4.dp, defaultMochiTuning.thickBlurRadius)
        assertEquals(10.dp, defaultMochiTuning.refractionHeight)
        assertEquals(20.dp, defaultMochiTuning.refractionAmount)
        assertTrue(defaultMochiTuning.depthEffect)
        assertFalse(defaultMochiTuning.chromaticAberration)
        assertTrue(defaultMochiTuning.vibrancy)
        assertEquals(0.45f, defaultMochiTuning.pressHighlightScale, 0.001f)
        assertFalse(
            "Hard red line #2: Mochi adaptive 250ms polling sampler must remain disabled",
            defaultMochiTuning.allowAdaptiveLumaSampling,
        )

        val customLiquidTuning = LiquidGlassTuning(
            pressHighlight = LiquidPressHighlightTuning(
                masterBrightnessScale = 0.62f,
                backdropHighlightColorAlphaLight = 0.50f,
                backdropHighlightColorAlphaDark = 0.40f,
            ),
            optics = LiquidOpticsPresets(
                surfaceDefault = LiquidOpticsSpec(
                    blurRadius = 6.dp,
                    refractionHeight = 14.dp,
                    refractionAmount = 26.dp,
                    depthEffect = true,
                    chromaticAberration = false,
                    vibrancy = true,
                ),
            ),
        )
        val customMochiTuning = buildWeiloMochiGlassTuning(customLiquidTuning)
        assertEquals(6.dp, customMochiTuning.regularBlurRadius)
        assertEquals(14.dp, customMochiTuning.refractionHeight)
        assertEquals(26.dp, customMochiTuning.refractionAmount)
        assertEquals(0.62f, customMochiTuning.pressHighlightScale, 0.001f)
        assertEquals(0.50f, customMochiTuning.highlightColorAlphaLight, 0.001f)
        assertEquals(0.40f, customMochiTuning.highlightColorAlphaDark, 0.001f)
        assertFalse(customMochiTuning.allowAdaptiveLumaSampling)
    }

    @Test
    fun iconSpec_pairsOutlineAndFilledAndDocumentsPreservedDomainIcons() {
        assertEquals(MochiIconStyle.Outline, WeiloMochiIcons.Star.styleFor(selected = false))
        assertEquals(MochiIconStyle.Filled, WeiloMochiIcons.Star.styleFor(selected = true))
        assertTrue(
            "Must explicitly preserve >= 22 Apple Music domain icons in AmIcons",
            WeiloMochiIcons.PreservedDomainIconNames.size >= 22,
        )
    }
}
