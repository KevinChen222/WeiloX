package com.amplayer.navidrome.core.designsystem.mochi

import androidx.compose.animation.core.SnapSpec
import androidx.compose.animation.core.SpringSpec
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.theme.AmArtworkRadii
import com.amplayer.navidrome.core.designsystem.theme.AmDarkColors
import com.amplayer.navidrome.core.designsystem.theme.AmHardwareShapes
import com.amplayer.navidrome.core.designsystem.theme.AmLightColors
import com.amplayer.navidrome.core.designsystem.theme.AmMotion
import com.amplayer.navidrome.core.designsystem.theme.AmOledBlackColors
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmThemeMode
import com.amplayer.navidrome.core.designsystem.theme.amConcentricInnerRadius
import com.amplayer.navidrome.core.designsystem.theme.cachedMochiRoundedRectangle
import com.amplayer.navidrome.core.designsystem.theme.createAmTypography
import com.amplayer.navidrome.core.designsystem.theme.scaledMochiSpring
import com.amplayer.navidrome.core.designsystem.theme.toHardwareClipShape
import com.amplayer.navidrome.core.designsystem.theme.toMochiTextStyles
import com.amplayer.navidrome.core.jelly.JellyTimeScale
import com.amplayer.navidrome.core.jelly.JellyZoomTransitionMath
import com.amplayer.navidrome.core.liquidglass.tokens.LiquidGlassTier
import com.amplayer.navidrome.core.liquidglass.tuning.LiquidGlassFaceRecipe
import com.amplayer.navidrome.core.liquidglass.tuning.LiquidGlassTuning
import com.amplayer.navidrome.core.liquidglass.tuning.LiquidOpticsPresets
import com.amplayer.navidrome.core.liquidglass.tuning.LiquidOpticsSpec
import com.amplayer.navidrome.core.liquidglass.tuning.LiquidPressHighlightTuning
import com.amplayer.navidrome.core.liquidglass.tuning.resolveLiquidGlassTuning
import com.kyant.capsule.ContinuousCapsule
import com.kyant.capsule.ContinuousRoundedRectangle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Shape
import ui.feice.mochi.basic.menu.MochiCoverDismissPolicy
import ui.feice.mochi.basic.menu.MochiReopenSuppressionGuard
import ui.feice.mochi.icons.MochiIconStyle
import ui.feice.mochi.shape.MochiCapsule
import ui.feice.mochi.shape.MochiContinuity
import ui.feice.mochi.shape.MochiRoundedRectangle
import ui.feice.mochi.theme.MochiGraphicsLevel
import ui.feice.mochi.theme.defaultMotionScheme
import ui.feice.mochi.theme.defaultTextStyles

class WeiloMochiThemeBridgeTest {

    @Test
    fun fourStateThemeMode_mapsBrandRedDestructiveAndOledDepthAccurately() {
        val light = buildWeiloMochiColorScheme(AmThemeMode.LIGHT, systemInDarkTheme = true)
        assertFalse(light.isDark)
        assertEquals(Color(0xFFFA233B), light.primary)
        assertEquals(AmLightColors.onBrandPrimary, light.onPrimary)
        assertEquals(Color(0xFFD70015), light.error)

        val dark = buildWeiloMochiColorScheme(AmThemeMode.DARK, systemInDarkTheme = false)
        assertTrue(dark.isDark)
        assertEquals(Color(0xFFFB5C74), dark.primary)
        assertEquals(Color(0xFFFF4245), dark.error)
        assertEquals(Color(0xFF1C1C1E), dark.surfaceContainer)

        val systemLight = buildWeiloMochiColorScheme(AmThemeMode.SYSTEM, systemInDarkTheme = false)
        assertEquals(light, systemLight)

        val systemDark = buildWeiloMochiColorScheme(AmThemeMode.SYSTEM, systemInDarkTheme = true)
        assertEquals(dark, systemDark)

        val oled = buildWeiloMochiColorScheme(AmThemeMode.OLED_BLACK, systemInDarkTheme = false)
        assertTrue(oled.isDark)
        assertEquals(Color(0xFFFB5C74), oled.primary)
        assertEquals(Color(0xFFFF4245), oled.error)
        assertEquals(Color.Black, oled.background)
        assertEquals(Color.Black, oled.surface)
        assertEquals(Color.Black, oled.surfaceContainerLowest)
        assertEquals(Color(0xFF0C0C0E), oled.surfaceContainer)
        assertEquals(Color(0xFF0C0C0E), oled.surfaceContainerLow)
        assertEquals(WeiloOledCardSurfaceColor, oled.surfaceContainer)
        assertEquals(Color(0xFF16161A), oled.surfaceContainerHigh)
        assertEquals(WeiloOledCardElevatedColor, oled.surfaceContainerHigh)
        assertNotEquals(oled.surface, oled.surfaceContainer)
        assertNotEquals("OLED cards must NOT flatten to Dark #1C1C1E", dark.surfaceContainer, oled.surfaceContainer)
    }

    @Test
    fun iosPaletteAndControlPaletteBridge_preservesBrandRedSystemGreenSwitchAndOledDepth() {
        val lightPalette = buildWeiloIosPalette(AmLightColors)
        assertEquals(Color(0xFFFA233B), lightPalette.tint)
        assertEquals(Color(0xFFCC1429), lightPalette.link)
        assertEquals(Color(0xFFD70015), lightPalette.red)

        val oledPalette = buildWeiloIosPalette(AmOledBlackColors)
        assertEquals(Color(0xFFFB5C74), oledPalette.tint)
        assertEquals(Color(0xFFFB5C74), oledPalette.link)
        assertEquals(Color(0xFFFF4245), oledPalette.red)
        assertEquals(Color.Black, oledPalette.background)
        assertEquals(Color.Black, oledPalette.groupedBackground)
        assertEquals(Color(0xFF0C0C0E), oledPalette.secondaryBackground)
        assertEquals(Color(0xFF0C0C0E), oledPalette.secondaryGroupedBackground)
        assertEquals(Color(0xFF16161A), oledPalette.tertiaryBackground)
        assertEquals(Color(0xFF16161A), oledPalette.tertiaryGroupedBackground)

        // iOS 26 system green switch track preserved across all 3 tiers
        val lightControls = buildWeiloMochiControlPalette(AmLightColors)
        val darkControls = buildWeiloMochiControlPalette(AmDarkColors)
        val oledControls = buildWeiloMochiControlPalette(AmOledBlackColors)
        assertEquals(Color(0xFF34C759), lightControls.switchTrack)
        assertEquals(Color(0xFF30D158), darkControls.switchTrack)
        assertEquals(Color(0xFF30D158), oledControls.switchTrack)
    }

    @Test
    fun customFontAndSlowMotionBridge_propagateAcrossAllMochiTextSlotsAndMotionScheme() {
        assertSame(defaultTextStyles(), buildWeiloMochiTextStyles(customFontFamily = null))
        assertSame(defaultTextStyles(), createAmTypography().toMochiTextStyles())

        val customStyles = createAmTypography(FontFamily.Serif).toMochiTextStyles()
        val all20Slots = listOf(
            customStyles.displayLarge,
            customStyles.displayMedium,
            customStyles.displaySmall,
            customStyles.headlineLarge,
            customStyles.headlineMedium,
            customStyles.headlineSmall,
            customStyles.titleLarge,
            customStyles.titleMedium,
            customStyles.titleSmall,
            customStyles.bodyLarge,
            customStyles.bodyMedium,
            customStyles.bodySmall,
            customStyles.labelLarge,
            customStyles.labelMedium,
            customStyles.labelSmall,
            customStyles.largeTitle,
            customStyles.navTitle,
            customStyles.body,
            customStyles.subhead,
            customStyles.footnote,
        )
        all20Slots.forEach { style ->
            assertEquals(FontFamily.Serif, style.fontFamily)
        }
        assertEquals(customStyles, buildWeiloMochiTextStyles(customFontFamily = FontFamily.Serif))

        assertSame(defaultMotionScheme(), buildWeiloMochiMotionScheme(timeScale = 1.0f))

        val halfSpeed = buildWeiloMochiMotionScheme(timeScale = 0.5f)
        val defaultSpatial = halfSpeed.defaultSpatial as SpringSpec<Float>
        // k' = k * 0.5^2 = 380 * 0.25 = 95
        assertEquals(95f, defaultSpatial.stiffness, 0.01f)
        assertEquals(0.8f, defaultSpatial.dampingRatio, 0.001f)
    }

    @Test
    fun artworkRadiiAndShapes_syncWithJellyZoomAndIos26MochiConcentricSpec() {
        assertEquals(16f, AmArtworkRadii.HeroCardDp, 1e-4f)
        assertEquals(12f, AmArtworkRadii.DetailHeroDp, 1e-4f)
        assertEquals(10f, AmArtworkRadii.GridCardDp, 1e-4f)
        assertEquals(6f, AmArtworkRadii.ListThumbDp, 1e-4f)
        assertEquals(8f, AmArtworkRadii.QueueThumbDp, 1e-4f)
        assertEquals(6.5f, AmArtworkRadii.MiniPlayerThumbDp, 1e-4f)

        // Single-source synchronization with Layer-0 JellyZoomTransitionMath
        assertEquals(
            "JellyZoomTransitionMath.DEFAULT_HERO_CORNER_DP must stay synced with AmArtworkRadii.DetailHeroDp",
            AmArtworkRadii.DetailHeroDp,
            JellyZoomTransitionMath.DEFAULT_HERO_CORNER_DP,
            1e-4f,
        )

        // iOS 26 / Mochi standard radii on AmShapes (pure Dp tokens safe on JDK 17 JVM)
        assertEquals(38.dp, AmShapes.DialogRadius)
        assertEquals(32.dp, AmShapes.SheetTopRadius)
        assertEquals(26.dp, AmShapes.FloatingSheetCardRadius)
        assertEquals(32.dp, AmShapes.ContextMenuRadius)
        assertEquals(22.dp, AmShapes.ContextMenuInnerRadius)
        assertEquals(26.dp, AmShapes.SettingsSectionCardRadius)
        assertEquals(26.dp, AmShapes.PopoverRadius)
        assertEquals(22.dp, AmShapes.PreviewCardRadius)
        assertEquals(24.dp, AmShapes.MultilineInputRadius)
        assertEquals(5.dp, AmShapes.BadgeRadius)

        // Concentric corner math: max(outer - inset, 4.dp)
        assertEquals(AmShapes.ContextMenuInnerRadius, amConcentricInnerRadius(outer = AmShapes.ContextMenuRadius, inset = 10.dp))
        assertEquals(22.dp, amConcentricInnerRadius(outer = 32.dp, inset = 10.dp))
        assertEquals(4.dp, amConcentricInnerRadius(outer = 10.dp, inset = 12.dp))
    }

    @Test
    fun amMotionTokensAndScaledMochiSpring_matchIos26SpecAndRespectReduceMotion() {
        assertEquals(1.00f, AmMotion.Page.dampingRatio, 1e-4f)
        assertEquals(223.80f, AmMotion.Page.stiffness, 1e-2f)

        assertEquals(0.86f, AmMotion.Present.dampingRatio, 1e-4f)
        assertEquals(223.80f, AmMotion.Present.stiffness, 1e-2f)

        assertEquals(0.78f, AmMotion.Pop.dampingRatio, 1e-4f)
        assertEquals(304.62f, AmMotion.Pop.stiffness, 1e-2f)

        assertEquals(0.86f, AmMotion.Control.dampingRatio, 1e-4f)
        assertEquals(341.51f, AmMotion.Control.stiffness, 1e-2f)

        assertEquals(1.00f, AmMotion.Settle.dampingRatio, 1e-4f)
        assertEquals(503.55f, AmMotion.Settle.stiffness, 1e-2f)

        assertEquals(0.55f, AmMotion.Bounce.dampingRatio, 1e-4f)
        assertEquals(341.51f, AmMotion.Bounce.stiffness, 1e-2f)

        assertEquals(0.62f, AmMotion.PressDown.dampingRatio, 1e-4f)
        assertEquals(815.67f, AmMotion.PressDown.stiffness, 1e-2f)

        assertEquals(0.62f, AmMotion.PressRelease.dampingRatio, 1e-4f)
        assertEquals(273.40f, AmMotion.PressRelease.stiffness, 1e-2f)

        assertEquals(150, AmMotion.FadeDurationMs)
        assertEquals(120, AmMotion.FadeOutDurationMs)

        // Calibrated PagePushSpring preserved
        assertEquals(0.98f, AmMotion.PagePushSpring.dampingRatio, 1e-4f)
        assertEquals(310f, AmMotion.PagePushSpring.stiffness, 1e-4f)

        // scaledMochiSpring quadratic time-scale & floor k' = max(k * f^2, 0.5f)
        val halfControl = scaledMochiSpring(AmMotion.Control, timeScale = 0.5f) as SpringSpec<Float>
        assertEquals(JellyTimeScale.scaleStiffness(341.51f, 0.5f), halfControl.stiffness, 1e-3f)
        assertEquals(341.51f * 0.25f, halfControl.stiffness, 1e-2f)
        assertEquals(0.86f, halfControl.dampingRatio, 1e-4f)

        val floorScaled = scaledMochiSpring<Float>(stiffness = 1f, dampingRatio = 0.86f, timeScale = 0.05f) as SpringSpec<Float>
        assertEquals(0.5f, floorScaled.stiffness, 1e-4f)

        // Reduce motion collapses to SnapSpec
        val reduced = scaledMochiSpring(AmMotion.Bounce, timeScale = 0.5f, reduceMotion = true)
        assertTrue("Reduce motion must return SnapSpec", reduced is SnapSpec<*>)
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
        // Clear preset pass-through (app default) with zero artificial blur/refraction floors.
        assertEquals(6.dp, defaultMochiTuning.regularBlurRadius)
        assertEquals(8.dp, defaultMochiTuning.thickBlurRadius)
        assertEquals(10.8f, defaultMochiTuning.frostedBlurRadius.value, 0.01f)
        assertEquals(10.dp, defaultMochiTuning.refractionHeight)
        assertEquals(16.dp, defaultMochiTuning.refractionAmount)
        assertEquals(20.dp, defaultMochiTuning.thickRefractionHeight)
        assertEquals(42.dp, defaultMochiTuning.thickRefractionAmount)
        // Clear veil alphas
        assertEquals(0.04f, defaultMochiTuning.regularTintAlphaLight, 0.001f)
        assertEquals(0.04f, defaultMochiTuning.regularTintAlphaDark, 0.001f)
        assertEquals(0.08f, defaultMochiTuning.thickTintAlphaLight, 0.001f)
        assertEquals(0.08f, defaultMochiTuning.thickTintAlphaDark, 0.001f)
        assertEquals(0.54f, defaultMochiTuning.frostedTintAlphaLight, 0.001f)
        assertEquals(0.44f, defaultMochiTuning.frostedTintAlphaDark, 0.001f)
        assertEquals(24.dp, defaultMochiTuning.shadowRadius)
        assertEquals(8.dp, defaultMochiTuning.shadowOffsetY)
        assertEquals(0.16f, defaultMochiTuning.shadowAlphaLight, 0.001f)
        assertEquals(0.22f, defaultMochiTuning.shadowAlphaDark, 0.001f)
        assertEquals(0f, defaultMochiTuning.highlightAngle, 0.001f)

        // Light face mirrors LightRegular (Clear default).
        val lightFace = LiquidGlassFaceRecipe.LightRegular
        assertEquals(lightFace.saturation, defaultMochiTuning.faceSaturationLight, 0.001f)
        assertEquals(1.15f, defaultMochiTuning.faceSaturationLight, 0.001f)
        assertEquals(lightFace.black, defaultMochiTuning.faceBlackLight, 0.001f)
        assertEquals(0.36f, defaultMochiTuning.faceBlackLight, 0.001f)
        assertEquals(lightFace.white, defaultMochiTuning.faceWhiteLight, 0.001f)
        assertEquals(1.00f, defaultMochiTuning.faceWhiteLight, 0.001f)
        assertEquals(lightFace.faceFillAlpha, defaultMochiTuning.faceWhiteFillLight, 0.001f)
        assertEquals(0.22f, defaultMochiTuning.faceWhiteFillLight, 0.001f)

        // Dark regular/thick faces mirror DarkSmall / DarkLarge.
        val darkRegularFace = LiquidGlassFaceRecipe.resolve(
            isDark = true,
            isOled = false,
            isLarge = false,
            isTinted = false,
        )
        val darkThickFace = LiquidGlassFaceRecipe.resolve(
            isDark = true,
            isOled = false,
            isLarge = true,
            isTinted = false,
        )
        assertEquals(darkRegularFace.saturation, defaultMochiTuning.faceSaturationDark, 0.001f)
        assertEquals(1.18f, defaultMochiTuning.faceSaturationDark, 0.001f)
        assertEquals(darkRegularFace.black, defaultMochiTuning.faceBlackDark, 0.001f)
        assertEquals(0.06f, defaultMochiTuning.faceBlackDark, 0.001f)
        assertEquals(darkRegularFace.white, defaultMochiTuning.faceWhiteDark, 0.001f)
        assertEquals(0.92f, defaultMochiTuning.faceWhiteDark, 0.001f)
        assertEquals(darkRegularFace.lumaRollOff, defaultMochiTuning.faceLumaRollOffDarkRegular, 0.001f)
        assertEquals(0.55f, defaultMochiTuning.faceLumaRollOffDarkRegular, 0.001f)
        assertEquals(darkThickFace.lumaRollOff, defaultMochiTuning.faceLumaRollOffDarkThick, 0.001f)
        assertEquals(0.72f, defaultMochiTuning.faceLumaRollOffDarkThick, 0.001f)
        assertEquals(darkThickFace.saturation, defaultMochiTuning.faceSaturationDarkThick, 0.001f)
        assertEquals(1.22f, defaultMochiTuning.faceSaturationDarkThick, 0.001f)
        assertEquals(darkThickFace.black, defaultMochiTuning.faceBlackDarkThick, 0.001f)
        assertEquals(0.03f, defaultMochiTuning.faceBlackDarkThick, 0.001f)
        assertEquals(darkThickFace.white, defaultMochiTuning.faceWhiteDarkThick, 0.001f)

        assertTrue(defaultMochiTuning.depthEffect)
        assertFalse(defaultMochiTuning.chromaticAberration)
        assertTrue(defaultMochiTuning.vibrancy)
        assertEquals(0.45f, defaultMochiTuning.pressHighlightScale, 0.001f)
        assertFalse(
            "Hard red line #2: Mochi adaptive 250ms polling sampler must remain disabled",
            defaultMochiTuning.allowAdaptiveLumaSampling,
        )

        val oledMochiTuning = buildWeiloMochiGlassTuning(
            resolveLiquidGlassTuning(tier = LiquidGlassTier.BALANCED_HAZE),
            isOled = true,
            isTinted = true,
        )
        val oledDarkRegularFace = LiquidGlassFaceRecipe.resolve(
            isDark = true,
            isOled = true,
            isLarge = false,
            isTinted = true,
        )
        val oledDarkThickFace = LiquidGlassFaceRecipe.resolve(
            isDark = true,
            isOled = true,
            isLarge = true,
            isTinted = true,
        )
        val tintedLightFace = LiquidGlassFaceRecipe.LightRegularTinted
        assertEquals(oledDarkRegularFace.saturation, oledMochiTuning.faceSaturationDark, 0.001f)
        assertEquals(1.10f, oledMochiTuning.faceSaturationDark, 0.001f)
        assertEquals(oledDarkRegularFace.black, oledMochiTuning.faceBlackDark, 0.001f)
        assertEquals(0.03f, oledMochiTuning.faceBlackDark, 0.001f)
        assertEquals(oledDarkRegularFace.white, oledMochiTuning.faceWhiteDark, 0.001f)
        assertEquals(0.76f, oledMochiTuning.faceWhiteDark, 0.001f)
        assertEquals(oledDarkRegularFace.lumaRollOff, oledMochiTuning.faceLumaRollOffDarkRegular, 0.001f)
        assertEquals(0.85f, oledMochiTuning.faceLumaRollOffDarkRegular, 0.001f)
        assertEquals(oledDarkThickFace.lumaRollOff, oledMochiTuning.faceLumaRollOffDarkThick, 0.001f)
        assertEquals(0.95f, oledMochiTuning.faceLumaRollOffDarkThick, 0.001f)
        assertEquals(oledDarkThickFace.saturation, oledMochiTuning.faceSaturationDarkThick, 0.001f)
        assertEquals(1.18f, oledMochiTuning.faceSaturationDarkThick, 0.001f)
        assertEquals(oledDarkThickFace.black, oledMochiTuning.faceBlackDarkThick, 0.001f)
        assertEquals(0.02f, oledMochiTuning.faceBlackDarkThick, 0.001f)
        assertEquals(oledDarkThickFace.white, oledMochiTuning.faceWhiteDarkThick, 0.001f)
        assertEquals(tintedLightFace.black, oledMochiTuning.faceBlackLight, 0.001f)
        assertFalse(oledMochiTuning.allowAdaptiveLumaSampling)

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
                contextMenuPanel = LiquidOpticsSpec(
                    blurRadius = 12.dp,
                    refractionHeight = 18.dp,
                    refractionAmount = 34.dp,
                    depthEffect = true,
                    chromaticAberration = false,
                    vibrancy = true,
                ),
            ),
        )
        val customMochiTuning = buildWeiloMochiGlassTuning(customLiquidTuning, isTinted = true)
        assertEquals(6.dp, customMochiTuning.regularBlurRadius)
        assertEquals(12.dp, customMochiTuning.thickBlurRadius)
        assertEquals(10.8f, customMochiTuning.frostedBlurRadius.value, 0.01f)
        assertEquals(14.dp, customMochiTuning.refractionHeight)
        assertEquals(26.dp, customMochiTuning.refractionAmount)
        assertEquals(18.dp, customMochiTuning.thickRefractionHeight)
        assertEquals(34.dp, customMochiTuning.thickRefractionAmount)
        assertEquals(0.62f, customMochiTuning.pressHighlightScale, 0.001f)
        assertEquals(0.50f, customMochiTuning.highlightColorAlphaLight, 0.001f)
        assertEquals(0.40f, customMochiTuning.highlightColorAlphaDark, 0.001f)
        assertEquals(0.28f, customMochiTuning.regularTintAlphaLight, 0.001f)
        assertEquals(0.26f, customMochiTuning.thickTintAlphaDark, 0.001f)
        assertFalse(customMochiTuning.allowAdaptiveLumaSampling)
    }

    @Test
    fun glassTuningBridge_clearVsTintedSeparatesAlphasAndZeroBlurStrengthHasNoFloor() {
        // Clear is the default bridge style; Tinted explicitly raises the veil/tint recipes.
        val clear = buildWeiloMochiGlassTuning(LiquidGlassTuning.Default)
        val tinted = buildWeiloMochiGlassTuning(
            resolveLiquidGlassTuning(tier = LiquidGlassTier.BALANCED_HAZE),
            isTinted = true,
        )

        assertEquals(14.dp, tinted.regularBlurRadius)
        assertEquals(18.dp, tinted.thickBlurRadius)
        assertEquals(25.2f, tinted.frostedBlurRadius.value, 0.01f)
        assertEquals(8.dp, tinted.refractionHeight)
        assertEquals(8.dp, tinted.refractionAmount)
        assertEquals(18.dp, tinted.thickRefractionHeight)
        assertEquals(34.dp, tinted.thickRefractionAmount)
        assertEquals(0.28f, tinted.regularTintAlphaLight, 0.001f)
        assertEquals(0.24f, tinted.regularTintAlphaDark, 0.001f)
        assertEquals(0.26f, tinted.thickTintAlphaLight, 0.001f)
        assertEquals(0.26f, tinted.thickTintAlphaDark, 0.001f)
        assertEquals(0.64f, tinted.frostedTintAlphaLight, 0.001f)
        assertEquals(0.56f, tinted.frostedTintAlphaDark, 0.001f)

        assertEquals(0.04f, clear.regularTintAlphaLight, 0.001f)
        assertEquals(0.04f, clear.regularTintAlphaDark, 0.001f)
        assertEquals(0.08f, clear.thickTintAlphaLight, 0.001f)
        assertEquals(0.08f, clear.thickTintAlphaDark, 0.001f)
        assertEquals(0.54f, clear.frostedTintAlphaLight, 0.001f)
        assertEquals(0.44f, clear.frostedTintAlphaDark, 0.001f)

        // Clear context-menu optics drive Thick blur/refraction when resolved with Clear tier.
        val clearOptics = buildWeiloMochiGlassTuning(
            resolveLiquidGlassTuning(tier = LiquidGlassTier.ULTRA_LIQUID_GLASS),
            isTinted = false,
        )
        assertEquals(8.dp, clearOptics.thickBlurRadius)
        assertEquals(20.dp, clearOptics.thickRefractionHeight)
        assertEquals(42.dp, clearOptics.thickRefractionAmount)

        // Clear drives LightRegular / DarkSmall / DarkLarge face recipes.
        val clearLightFace = LiquidGlassFaceRecipe.LightRegular
        assertEquals(clearLightFace.saturation, clear.faceSaturationLight, 0.001f)
        assertEquals(0.36f, clear.faceBlackLight, 0.001f)
        assertEquals(0.22f, clear.faceWhiteFillLight, 0.001f)
        assertEquals(0.55f, clear.faceLumaRollOffDarkRegular, 0.001f)
        assertEquals(0.72f, clear.faceLumaRollOffDarkThick, 0.001f)

        // blurStrength = 0f must pass 0.dp straight through every blur role.
        val zeroBlurTuning = resolveLiquidGlassTuning(
            tier = LiquidGlassTier.BALANCED_HAZE,
            blurStrength = 0f,
        )
        listOf(true, false).forEach { isTinted ->
            val zero = buildWeiloMochiGlassTuning(zeroBlurTuning, isTinted = isTinted)
            assertEquals(0.dp, zero.regularBlurRadius)
            assertEquals(0.dp, zero.thickBlurRadius)
            assertEquals(0.dp, zero.frostedBlurRadius)
        }
    }

    @Test
    fun mochiCoverDismissPolicy_enforcesCompactAnchorAntiMisclickAndReopenSuppression() {
        val compact = Rect(left = 880f, top = 120f, right = 1012f, bottom = 252f)
        val wide = Rect(left = 24f, top = 240f, right = 1056f, bottom = 390f)
        val panelWidth = 732f

        assertEquals(
            compact,
            MochiCoverDismissPolicy.resolveReservedAnchorRect(cover = true, anchorRect = compact, panelWidthPx = panelWidth),
        )
        assertEquals(
            null,
            MochiCoverDismissPolicy.resolveReservedAnchorRect(cover = false, anchorRect = compact, panelWidthPx = panelWidth),
        )
        assertEquals(
            null,
            MochiCoverDismissPolicy.resolveReservedAnchorRect(cover = true, anchorRect = wide, panelWidthPx = panelWidth),
        )

        assertTrue(
            MochiCoverDismissPolicy.shouldDismissTapAtReservedAnchor(
                downPos = Offset(940f, 180f),
                upPos = Offset(944f, 184f),
                reservedAnchorRect = compact,
                slopPx = 24f,
            ),
        )
        assertTrue(
            MochiCoverDismissPolicy.shouldClaimDragFromReservedAnchor(
                movedPx = 90f,
                dragHysteresisPx = 18f,
                touchSlopPx = 24f,
                currentPos = Offset(940f, 290f),
                reservedAnchorRect = compact,
            ),
        )

        var now = 5_000L
        val guard = MochiReopenSuppressionGuard(uptimeMsProvider = { now })
        guard.recordDismiss(compact)
        assertTrue(guard.isSuppressed(compact))
        now = 5_280L
        assertTrue(guard.isSuppressed(compact))
        now = 5_281L
        assertFalse(guard.isSuppressed(compact))
    }

    @Test
    fun iconCatalog_coversAllChecklistSpecsWithOutlineFilledPairingAndPreservesDomainIcons() {
        // Verify all 35 Checklist A & B icons are registered with exact Ionicons names
        assertEquals(35, WeiloMochiIcons.ChecklistSpecs.size)
        val expectedIoniconNames = mapOf(
            "chevronBack" to "chevron-back",
            "chevronForward" to "chevron-forward",
            "chevronDown" to "chevron-down",
            "chevronExpand" to "chevron-expand",
            "search" to "search",
            "close" to "close",
            "add" to "add",
            "remove" to "remove",
            "addCircle" to "add-circle",
            "ellipsisHorizontal" to "ellipsis-horizontal",
            "infoCircle" to "information-circle",
            "share" to "share",
            "star" to "star",
            "heart" to "heart",
            "checkmark" to "checkmark",
            "checkmarkCircle" to "checkmark-circle",
            "cloudDownload" to "cloud-download",
            "people" to "people",
            "musicalNotes" to "musical-notes",
            "folder" to "folder",
            "reorderThree" to "reorder-three",
            "trash" to "trash",
            "image" to "image",
            "refresh" to "refresh",
            "server" to "server",
            "wifi" to "wifi",
            "bluetooth" to "bluetooth",
            "moon" to "moon",
            "sunny" to "sunny",
            "contrast" to "contrast",
            "timer" to "timer",
            "options" to "options",
            "funnel" to "funnel",
            "swapVertical" to "swap-vertical",
            "sync" to "sync",
        )
        expectedIoniconNames.forEach { (key, ioniconName) ->
            val spec = WeiloMochiIcons.ChecklistSpecs[key]
            assertNotNull("Missing ChecklistSpec for $key", spec)
            assertEquals("Ionicon name mismatch for $key", ioniconName, spec!!.name)
            assertEquals(MochiIconStyle.Outline, spec.styleFor(selected = false))
            assertEquals(MochiIconStyle.Filled, spec.styleFor(selected = true))
        }

        // Inline directional glyphs disable optical scaling to stay crisp beside text
        assertFalse(WeiloMochiIcons.ChevronBack.optical)
        assertFalse(WeiloMochiIcons.ChevronForward.optical)
        assertFalse(WeiloMochiIcons.ChevronDown.optical)
        assertFalse(WeiloMochiIcons.ChevronExpand.optical)
        assertFalse(WeiloMochiIcons.Checkmark.optical)
        assertFalse(WeiloMochiIcons.Close.optical)
        assertTrue(WeiloMochiIcons.Star.optical)
        assertTrue(WeiloMochiIcons.Folder.optical)

        // Library category outline/filled icon specs
        listOf(
            WeiloMochiIcons.ListView to "list",
            WeiloMochiIcons.Albums to "albums",
            WeiloMochiIcons.MusicalNote to "musical-note",
        ).forEach { (spec, ioniconName) ->
            assertEquals(ioniconName, spec.name)
            assertTrue(spec.optical)
            assertEquals(MochiIconStyle.Outline, spec.styleFor(selected = false))
            assertEquals(MochiIconStyle.Filled, spec.styleFor(selected = true))
        }

        // All 22+ Apple Music domain icons are documented and preserved intact in AmIcons
        assertTrue(
            "Must explicitly preserve >= 22 Apple Music domain icons",
            WeiloMochiIcons.PreservedDomainIconNames.size >= 22,
        )
        val retainedAmDomainIcons = listOf(
            AmIcons.Play,
            AmIcons.Pause,
            AmIcons.SkipNext,
            AmIcons.SkipPrevious,
            AmIcons.ListenNow,
            AmIcons.Library,
            AmIcons.MusicNote,
            AmIcons.LyricsBubble,
            AmIcons.LyricsBubbleFilled,
            AmIcons.QueueList,
            AmIcons.PlayNextQueue,
            AmIcons.PlayLaterQueue,
            AmIcons.Shuffle,
            AmIcons.Repeat,
            AmIcons.RepeatOne,
            AmIcons.Infinity,
            AmIcons.ShareLyrics,
            AmIcons.AudioTune,
            AmIcons.AlbumNote,
            AmIcons.ArtistMic,
            AmIcons.PlaylistAdd,
            AmIcons.VolumeLow,
            AmIcons.VolumeHigh,
            AmIcons.Lossless,
        )
        assertEquals(24, retainedAmDomainIcons.size)
        retainedAmDomainIcons.forEach { icon ->
            assertEquals(24f, icon.viewportWidth, 1e-4f)
            assertEquals(24f, icon.viewportHeight, 1e-4f)
            assertTrue("${icon.name} must keep non-empty vector geometry", icon.root.size > 0)
        }
    }

    @Test
    fun themeRevealRouting_classifiesAllFourThemeModesAndDisablesInterpolationWhileRevealing() {
        // Polarity flips -> REVEAL
        assertEquals(
            WeiloThemeTransitionKind.REVEAL,
            resolveWeiloThemeTransitionKind(AmThemeMode.LIGHT, AmThemeMode.DARK, systemIsDark = false, reduceMotion = false),
        )
        assertEquals(
            WeiloThemeTransitionKind.REVEAL,
            resolveWeiloThemeTransitionKind(AmThemeMode.DARK, AmThemeMode.LIGHT, systemIsDark = true, reduceMotion = false),
        )
        assertEquals(
            WeiloThemeTransitionKind.REVEAL,
            resolveWeiloThemeTransitionKind(AmThemeMode.LIGHT, AmThemeMode.OLED_BLACK, systemIsDark = false, reduceMotion = false),
        )
        assertEquals(
            WeiloThemeTransitionKind.REVEAL,
            resolveWeiloThemeTransitionKind(AmThemeMode.OLED_BLACK, AmThemeMode.LIGHT, systemIsDark = true, reduceMotion = false),
        )
        assertEquals(
            WeiloThemeTransitionKind.REVEAL,
            resolveWeiloThemeTransitionKind(AmThemeMode.SYSTEM, AmThemeMode.DARK, systemIsDark = false, reduceMotion = false),
        )
        assertEquals(
            WeiloThemeTransitionKind.REVEAL,
            resolveWeiloThemeTransitionKind(AmThemeMode.SYSTEM, AmThemeMode.LIGHT, systemIsDark = true, reduceMotion = false),
        )

        // Same-dark shade switch (DARK <-> OLED_BLACK, SYSTEM(dark) <-> OLED_BLACK) -> CROSSFADE
        assertEquals(
            WeiloThemeTransitionKind.CROSSFADE,
            resolveWeiloThemeTransitionKind(AmThemeMode.DARK, AmThemeMode.OLED_BLACK, systemIsDark = false, reduceMotion = false),
        )
        assertEquals(
            WeiloThemeTransitionKind.CROSSFADE,
            resolveWeiloThemeTransitionKind(AmThemeMode.OLED_BLACK, AmThemeMode.DARK, systemIsDark = true, reduceMotion = false),
        )
        assertEquals(
            WeiloThemeTransitionKind.CROSSFADE,
            resolveWeiloThemeTransitionKind(AmThemeMode.SYSTEM, AmThemeMode.OLED_BLACK, systemIsDark = true, reduceMotion = false),
        )
        assertEquals(
            WeiloThemeTransitionKind.CROSSFADE,
            resolveWeiloThemeTransitionKind(AmThemeMode.OLED_BLACK, AmThemeMode.SYSTEM, systemIsDark = true, reduceMotion = false),
        )

        // Same mode, identical effective palette, or reduceMotion -> IMMEDIATE
        assertEquals(
            WeiloThemeTransitionKind.IMMEDIATE,
            resolveWeiloThemeTransitionKind(AmThemeMode.DARK, AmThemeMode.DARK, systemIsDark = true, reduceMotion = false),
        )
        assertEquals(
            WeiloThemeTransitionKind.IMMEDIATE,
            resolveWeiloThemeTransitionKind(AmThemeMode.SYSTEM, AmThemeMode.LIGHT, systemIsDark = false, reduceMotion = false),
        )
        assertEquals(
            WeiloThemeTransitionKind.IMMEDIATE,
            resolveWeiloThemeTransitionKind(AmThemeMode.SYSTEM, AmThemeMode.DARK, systemIsDark = true, reduceMotion = false),
        )
        assertEquals(
            WeiloThemeTransitionKind.IMMEDIATE,
            resolveWeiloThemeTransitionKind(AmThemeMode.LIGHT, AmThemeMode.DARK, systemIsDark = false, reduceMotion = true),
        )
        assertEquals(
            WeiloThemeTransitionKind.IMMEDIATE,
            resolveWeiloThemeTransitionKind(AmThemeMode.DARK, AmThemeMode.OLED_BLACK, systemIsDark = true, reduceMotion = true),
        )

        // Null revealState fallback invokes onApply directly
        var applied = 0
        triggerWeiloThemeChange(
            revealState = null,
            fromMode = AmThemeMode.LIGHT,
            toMode = AmThemeMode.DARK,
            systemIsDark = false,
            reduceMotion = false,
            onApply = { applied += 1 },
        )
        assertEquals(1, applied)

        // Critical rule: animate = !revealState.isRevealing
        assertTrue(shouldAnimateWeiloMochiColorScheme(isRevealing = false))
        assertFalse(shouldAnimateWeiloMochiColorScheme(isRevealing = true))
    }

    @Test
    fun hardwareClipShapeTokens_passThroughRectangleShapeAndPreserveRadiusTokens() {
        assertSame(RectangleShape, RectangleShape.toHardwareClipShape())
        assertEquals(16f, AmArtworkRadii.HeroCardDp, 1e-4f)
        assertEquals(12f, AmArtworkRadii.DetailHeroDp, 1e-4f)
        assertEquals(26.dp, AmShapes.SettingsSectionCardRadius)
    }

    @Test
    fun artworkAndHardwareShapes_useMochiContinuityG2AndNeverDowngradeToCircularArcs() {
        // kyant0:capsule:2.1.3 ships classfile version 65 (JVM 21); skip Capsule instantiation on JVM 17.
        val jvmMajor = System.getProperty("java.specification.version")?.substringBefore('.')?.toIntOrNull() ?: 0
        Assume.assumeTrue(
            "Requires JVM 21+ to load com.kyant.capsule.* (class file version 65.0)",
            jvmMajor >= 21,
        )
        verifyMochiContinuityG2Shapes()
    }
}

private fun verifyMochiContinuityG2Shapes() {
    fun assertMochiG2(expected: Shape, actual: Shape) {
        assertTrue("Expected ContinuousRoundedRectangle but was ${actual::class.java.name}", actual is ContinuousRoundedRectangle)
        val rect = actual as ContinuousRoundedRectangle
        assertSame("Expected MochiContinuity", MochiContinuity, rect.continuity)
        assertEquals(expected, rect)
    }

    // All AmArtworkRadii shapes use G2 MochiContinuity
    assertMochiG2(MochiRoundedRectangle(AmArtworkRadii.HeroCardDp.dp), AmArtworkRadii.HeroCardShape)
    assertMochiG2(MochiRoundedRectangle(AmArtworkRadii.DetailHeroDp.dp), AmArtworkRadii.DetailHeroShape)
    assertMochiG2(MochiRoundedRectangle(AmArtworkRadii.GridCardDp.dp), AmArtworkRadii.GridCardShape)
    assertMochiG2(MochiRoundedRectangle(AmArtworkRadii.ListThumbDp.dp), AmArtworkRadii.ListThumbShape)
    assertMochiG2(MochiRoundedRectangle(AmArtworkRadii.QueueThumbDp.dp), AmArtworkRadii.QueueThumbShape)
    assertMochiG2(MochiRoundedRectangle(AmArtworkRadii.MiniPlayerThumbDp.dp), AmArtworkRadii.MiniPlayerThumbShape)

    // AmShapes small tokens also use G2 MochiContinuity
    assertMochiG2(MochiRoundedRectangle(AmShapes.SearchFieldRadius), AmShapes.SearchField)
    assertMochiG2(MochiRoundedRectangle(AmShapes.BadgeRadius), AmShapes.Badge)

    // All AmHardwareShapes properties use G2 MochiContinuity / MochiCapsule
    assertMochiG2(MochiRoundedRectangle(AmArtworkRadii.HeroCardDp.dp), AmHardwareShapes.HeroCard)
    assertMochiG2(MochiRoundedRectangle(AmArtworkRadii.DetailHeroDp.dp), AmHardwareShapes.DetailHero)
    assertMochiG2(MochiRoundedRectangle(AmArtworkRadii.GridCardDp.dp), AmHardwareShapes.GridCard)
    assertMochiG2(MochiRoundedRectangle(AmArtworkRadii.ListThumbDp.dp), AmHardwareShapes.ListThumb)
    assertMochiG2(MochiRoundedRectangle(AmArtworkRadii.QueueThumbDp.dp), AmHardwareShapes.QueueThumb)
    assertMochiG2(MochiRoundedRectangle(AmArtworkRadii.MiniPlayerThumbDp.dp), AmHardwareShapes.MiniPlayerThumb)
    assertMochiG2(
        ContinuousRoundedRectangle(
            topStart = 32.dp,
            topEnd = 32.dp,
            bottomEnd = 0.dp,
            bottomStart = 0.dp,
            continuity = MochiContinuity,
        ),
        AmHardwareShapes.SheetTop,
    )
    assertMochiG2(MochiRoundedRectangle(AmShapes.SettingsSectionCardRadius), AmHardwareShapes.SettingsSectionCard)
    assertMochiG2(MochiRoundedRectangle(AmShapes.SearchFieldRadius), AmHardwareShapes.SearchField)
    assertMochiG2(MochiRoundedRectangle(AmShapes.BadgeRadius), AmHardwareShapes.Badge)
    assertSame(MochiCapsule, AmHardwareShapes.Capsule)

    // toHardwareClipShape preserves MochiContinuity G2 shapes identically and upgrades plain circular shapes
    val g2 = MochiRoundedRectangle(16.dp)
    assertSame(g2, g2.toHardwareClipShape())
    assertSame(MochiCapsule, MochiCapsule.toHardwareClipShape())
    assertSame(MochiCapsule, ContinuousCapsule.toHardwareClipShape())
    assertSame(MochiCapsule, CircleShape.toHardwareClipShape())
    assertSame(RectangleShape, RectangleShape.toHardwareClipShape())
    assertMochiG2(MochiRoundedRectangle(16.dp), RoundedCornerShape(16.dp).toHardwareClipShape())
    assertMochiG2(MochiRoundedRectangle(12.dp), ContinuousRoundedRectangle(12.dp).toHardwareClipShape())

    // Quantized cache reuses identical G2 instances for dynamic radii
    val q1 = cachedMochiRoundedRectangle(12.dp)
    val q2 = cachedMochiRoundedRectangle(12.05.dp)
    assertSame(q1, q2)
    assertSame(MochiContinuity, q1.continuity)
}
