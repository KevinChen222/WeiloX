package com.amplayer.navidrome.core.liquidglass.tuning

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.liquidglass.components.resolveLiquidGlassElevationShadow
import com.amplayer.navidrome.core.liquidglass.components.resolveLiquidGlassOuterContactStrokeColor
import com.amplayer.navidrome.core.liquidglass.optics.computeSafeLiquidGlassEffects
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BottomBarBlurDefaultsTest {

    @Test
    fun `unified blur baseline is fixed at 4dp and TabBar lens fades continuously from 1_2dp to 0dp`() {
        assertEquals(4f, BottomBarBlurDefaults.UNIFIED_BLUR_RADIUS_DP, 1e-4f)
        assertEquals(1.2f, BottomBarBlurDefaults.TAB_LENS_REST_BLUR_DP, 1e-4f)
        assertEquals(0f, BottomBarBlurDefaults.TAB_LENS_ACTIVE_BLUR_DP, 1e-4f)

        assertEquals(1.2f, BottomBarBlurDefaults.resolveTabLensBlurDp(0f), 1e-4f)
        assertEquals(0.6f, BottomBarBlurDefaults.resolveTabLensBlurDp(0.5f), 1e-4f)
        assertEquals(0f, BottomBarBlurDefaults.resolveTabLensBlurDp(1f), 1e-4f)
        assertEquals(1.2f, BottomBarBlurDefaults.resolveTabLensBlurDp(-0.5f), 1e-4f)
        assertEquals(0f, BottomBarBlurDefaults.resolveTabLensBlurDp(1.5f), 1e-4f)
        assertEquals(1.2f, BottomBarBlurDefaults.resolveTabLensBlurDp(Float.NaN), 1e-4f)
        assertEquals(1.2f, BottomBarBlurDefaults.resolveTabLensBlurDp(Float.POSITIVE_INFINITY), 1e-4f)
        assertEquals(1.2f, BottomBarBlurDefaults.resolveTabLensBlurDp(Float.NEGATIVE_INFINITY), 1e-4f)

        // Verify strict monotonic C0 continuity across [0f, 1f] with zero hard cutoff jump
        val steps = 120
        var prevBlurDp = BottomBarBlurDefaults.resolveTabLensBlurDp(0f)
        var maxDeltaDp = 0f
        for (i in 1..steps) {
            val progress = i / steps.toFloat()
            val blurDp = BottomBarBlurDefaults.resolveTabLensBlurDp(progress)
            assertTrue(
                "Tab lens blur must decrease monotonically at progress=$progress ($prevBlurDp -> $blurDp)",
                blurDp <= prevBlurDp + 1e-5f,
            )
            maxDeltaDp = maxOf(maxDeltaDp, prevBlurDp - blurDp)
            prevBlurDp = blurDp
        }
        assertEquals(0f, prevBlurDp, 1e-5f)
        assertTrue("Per-step blur delta must stay smooth without cutoff snap (got $maxDeltaDp)", maxDeltaDp <= 0.02f)
    }

    @Test
    fun `zero dp active lens blur passes safely through computeSafeLiquidGlassEffects without disabling lens`() {
        val resolvedDp = BottomBarBlurDefaults.resolveTabLensBlurDp(1f)
        assertEquals(0f, resolvedDp, 1e-4f)
        val safe = computeSafeLiquidGlassEffects(
            widthPx = 600f,
            heightPx = 156f,
            blurRadiusPx = resolvedDp * 3f,
            refractionHeightPx = 36f,
            refractionAmountPx = 66f,
            shapeSupportedForLens = true,
        )
        assertFalse(safe.skipAllEffects)
        assertEquals(0f, safe.blurRadiusPx, 1e-4f)
        assertTrue(safe.applyLens)
    }

    @Test
    fun `LiquidGlassTuning defaults unify Regular optics to 5dp blur with Glasmio dual-ray refraction and face recipes`() {
        val defaultTuning = LiquidGlassTuning.Default
        val press = defaultTuning.pressHighlight
        assertEquals(0.45f, press.masterBrightnessScale, 1e-5f)
        assertEquals(0.50f, press.lensSheenBrightnessScale, 1e-5f)
        assertEquals(0.08f, press.outerHaloCoreAlphaDark, 1e-5f)
        assertEquals(0.07f, press.outerHaloCoreAlphaLight, 1e-5f)
        assertEquals(0.05f, press.surfaceLiftAlphaDark, 1e-5f)
        assertEquals(0.24f, press.darkPoolCoreAlpha, 1e-5f)
        assertEquals(0.24f, press.lightPoolCoreAlpha, 1e-5f)
        assertEquals(0.12f, press.lightPoolPlusCoreAlpha, 1e-5f)
        assertEquals(0.30f, press.rimPeakAlphaDark, 1e-5f)
        assertEquals(0.30f, press.rimPeakAlphaLight, 1e-5f)
        assertEquals(0.34f, press.backdropHighlightPeakAlphaDark, 1e-5f)

        val optics = defaultTuning.optics
        assertEquals(5.dp, LiquidOpticsPresets.UNIFIED_BLUR_RADIUS)
        assertTrue("Resting dock lens gating defaults to true for quiet resting mask", optics.gateDockRestingLens)

        // Clear default presets (ULTRA_LIQUID_GLASS): 6dp capsule / 8dp menu / 2dp onArtwork with pronounced dual-ray refraction
        assertEquals(6.dp, optics.surfaceDefault.blurRadius)
        assertEquals(6.dp, optics.buttonDefault.blurRadius)
        assertEquals(6.dp, optics.circleButtonDefault.blurRadius)
        assertEquals(2.dp, optics.onArtworkButton.blurRadius)
        assertEquals(0f, optics.onArtworkButton.outerRefractionOpacity, 1e-5f)
        assertEquals(6.dp, optics.dockCapsule.blurRadius)
        assertEquals(6.dp, optics.miniPlayerCapsule.blurRadius)
        assertEquals(8.dp, optics.contextMenuPanel.blurRadius)
        assertEquals(6.dp, optics.pinnedTopBar.blurRadius)

        // Calibrated Clear dock & mini-player dual-ray refraction presets
        assertEquals(10.dp, optics.dockCapsule.refractionHeight)
        assertEquals(16.dp, optics.dockCapsule.refractionAmount)
        assertEquals(12.dp, optics.dockCapsule.outerRefractionHeight)
        assertEquals(10.dp, optics.dockCapsule.outerRefractionAmount)
        assertEquals(0.48f, optics.dockCapsule.outerRefractionOpacity, 1e-5f)
        assertEquals(10.dp, optics.miniPlayerCapsule.refractionHeight)
        assertEquals(16.dp, optics.miniPlayerCapsule.refractionAmount)

        // Context menu optical depth & vibrancy (chromatic aberration globally disabled)
        assertEquals(20.dp, optics.contextMenuPanel.refractionHeight)
        assertEquals(42.dp, optics.contextMenuPanel.refractionAmount)

        // Tinted Balanced-Haze preset preserves its denser frosted parameters
        val tintedOptics = LiquidOpticsPresets.TintedDefault
        assertEquals(14.dp, tintedOptics.dockCapsule.blurRadius)
        assertEquals(18.dp, tintedOptics.contextMenuPanel.blurRadius)
        assertEquals(6.dp, tintedOptics.onArtworkButton.blurRadius)
        assertEquals(8.dp, tintedOptics.dockCapsule.refractionHeight)
        assertEquals(8.dp, tintedOptics.dockCapsule.refractionAmount)
        assertEquals(0.35f, tintedOptics.dockCapsule.outerRefractionOpacity, 1e-5f)
        assertTrue(optics.contextMenuPanel.vibrancy)
        assertFalse(optics.contextMenuPanel.chromaticAberration)
        assertFalse(optics.surfaceDefault.chromaticAberration)
        assertFalse(optics.buttonDefault.chromaticAberration)
        assertFalse(optics.circleButtonDefault.chromaticAberration)
        assertFalse(optics.onArtworkButton.chromaticAberration)
        assertFalse(optics.dockCapsule.chromaticAberration)
        assertFalse(optics.miniPlayerCapsule.chromaticAberration)

        // Pinned top bar: 5dp real blur with zero edge refraction and Glasmio planar face enabled
        assertEquals(0.dp, optics.pinnedTopBar.refractionHeight)
        assertEquals(0.dp, optics.pinnedTopBar.refractionAmount)
        assertEquals(0f, optics.pinnedTopBar.outerRefractionOpacity, 1e-5f)
        assertFalse(optics.pinnedTopBar.depthEffect)
        assertFalse(optics.pinnedTopBar.chromaticAberration)
        assertTrue(optics.pinnedTopBar.vibrancy)

        assertEquals(0.30f, optics.surfaceHighlightAlpha, 1e-5f)

        val dimmed = LiquidPressHighlightTuning(masterBrightnessScale = 0.5f, lensSheenBrightnessScale = 0.8f)
        assertEquals(0.20f, dimmed.scaledAlpha(0.40f), 1e-5f)
        assertEquals(0.16f, dimmed.scaledLensAlpha(0.40f), 1e-5f)

        val invalid = LiquidPressHighlightTuning(masterBrightnessScale = Float.NaN)
        assertEquals(0f, invalid.scaledAlpha(0.5f), 1e-5f)
        assertEquals(0f, invalid.scaledLensAlpha(0.5f), 1e-5f)

        // Glasmio Light, Dark, OLED, and Clear face recipe presets & lerp
        val light = LiquidGlassFaceRecipe.LightRegular
        assertEquals(1.15f, light.saturation, 1e-5f)
        assertEquals(0.36f, light.black, 1e-5f)
        assertEquals(1.00f, light.white, 1e-5f)
        assertEquals(0.22f, light.faceFillAlpha, 1e-5f)
        assertEquals(0.0f, light.lumaRollOff, 1e-5f)

        val darkSmall = LiquidGlassFaceRecipe.DarkSmall
        assertEquals(1.18f, darkSmall.saturation, 1e-5f)
        assertEquals(0.06f, darkSmall.black, 1e-5f)
        assertEquals(0.92f, darkSmall.white, 1e-5f)
        assertEquals(0.16f, darkSmall.faceFillAlpha, 1e-5f)
        assertEquals(0.55f, darkSmall.lumaRollOff, 1e-5f)

        val oledSmall = LiquidGlassFaceRecipe.OledDarkSmall
        assertEquals(0.04f, oledSmall.black, 1e-5f)
        assertEquals(0.62f, oledSmall.lumaRollOff, 1e-5f)

        val darkLarge = LiquidGlassFaceRecipe.DarkLarge
        assertEquals(0.72f, darkLarge.lumaRollOff, 1e-5f)

        val oledLarge = LiquidGlassFaceRecipe.OledDarkLarge
        assertEquals(0.02f, oledLarge.black, 1e-5f)
        assertEquals(0.80f, oledLarge.lumaRollOff, 1e-5f)

        val darkLargeTinted = LiquidGlassFaceRecipe.DarkLargeTinted
        assertEquals(0.025f, darkLargeTinted.black, 1e-5f)
        assertEquals(1.20f, darkLargeTinted.saturation, 1e-5f)

        val oledLargeTinted = LiquidGlassFaceRecipe.OledDarkLargeTinted
        assertEquals(0.02f, oledLargeTinted.black, 1e-5f)
        assertEquals(1.18f, oledLargeTinted.saturation, 1e-5f)

        val clear = LiquidGlassFaceRecipe.Clear
        assertEquals(1.06f, clear.saturation, 1e-5f)
        assertEquals(0.125f, clear.black, 1e-5f)
        assertEquals(1.08f, clear.white, 1e-5f)
        assertEquals(0.0f, clear.lumaRollOff, 1e-5f)

        val mid = LiquidGlassFaceRecipe.lerp(light, darkSmall, 0.5f)
        assertEquals(1.165f, mid.saturation, 1e-4f)
        assertEquals(0.21f, mid.black, 1e-4f)
        assertEquals(0.19f, mid.faceFillAlpha, 1e-4f)
        assertEquals(0.275f, mid.lumaRollOff, 1e-4f)
        assertEquals(light, LiquidGlassFaceRecipe.lerp(light, darkSmall, 0f))
        assertEquals(darkSmall, LiquidGlassFaceRecipe.lerp(light, darkSmall, 1f))
        assertEquals(oledLarge, LiquidGlassFaceRecipe.resolve(isDark = true, isOled = true, isLarge = true))
        assertEquals(clear, LiquidGlassFaceRecipe.resolve(isDark = true, isClear = true))

        // Dark/OLED themes always stay on their dark recipes even over bright backdrops,
        // while Light theme adapts smoothly between LightRegular and LightOnDark (and Tinted
        // equivalents) without ever flipping to dark black glass.
        assertEquals(1f, LiquidGlassFaceRecipe.DARK_THEME_MIN_DARK_FRACTION, 1e-5f)
        assertEquals(darkSmall, LiquidGlassFaceRecipe.resolve(isDark = true, isOled = false, darkFraction = 0f))
        assertEquals(oledSmall, LiquidGlassFaceRecipe.resolve(isDark = true, isOled = true, darkFraction = 0f))

        val lightOnDark = LiquidGlassFaceRecipe.LightOnDark
        val lightOnDarkTinted = LiquidGlassFaceRecipe.LightOnDarkTinted
        assertEquals(light, LiquidGlassFaceRecipe.resolve(isDark = false, isOled = false, darkFraction = 0f))
        assertEquals(lightOnDark, LiquidGlassFaceRecipe.resolve(isDark = false, isOled = false, darkFraction = 1f))
        assertEquals(
            LiquidGlassFaceRecipe.lerp(light, lightOnDark, 0.5f),
            LiquidGlassFaceRecipe.resolve(isDark = false, isOled = false, darkFraction = 0.5f),
        )
        assertEquals(
            LiquidGlassFaceRecipe.LightRegularTinted,
            LiquidGlassFaceRecipe.resolve(isDark = false, isOled = false, darkFraction = 0f, isTinted = true),
        )
        assertEquals(
            lightOnDarkTinted,
            LiquidGlassFaceRecipe.resolve(isDark = false, isOled = false, darkFraction = 1f, isTinted = true),
        )
        // Light-on-dark recipes remain bright frosted (high white veil, zero lumaRollOff, desaturated chroma)
        assertEquals(0.0f, lightOnDark.lumaRollOff, 1e-5f)
        assertEquals(0.0f, lightOnDarkTinted.lumaRollOff, 1e-5f)
        assertTrue(lightOnDark.saturation < light.saturation)
        assertTrue(lightOnDark.faceFillAlpha > light.faceFillAlpha)
        assertTrue(lightOnDarkTinted.faceFillAlpha > lightOnDark.faceFillAlpha)
        assertTrue(
            "LightOnDark face luma over pitch-black backdrop stays bright frosted (>= 0.60)",
            com.amplayer.navidrome.core.liquidglass.tuning.evaluateLiquidGlassFaceLuma(0f, lightOnDark) >= 0.60f,
        )
        assertTrue(
            "LightOnDarkTinted face luma over pitch-black backdrop stays brighter than Clear",
            com.amplayer.navidrome.core.liquidglass.tuning.evaluateLiquidGlassFaceLuma(0f, lightOnDarkTinted) >
                com.amplayer.navidrome.core.liquidglass.tuning.evaluateLiquidGlassFaceLuma(0f, lightOnDark),
        )
    }

    @Test
    fun `outer contact stroke stays transparent to avoid double dark lines and elevation shadow adapts cleanly`() {
        assertEquals(
            Color.Transparent,
            resolveLiquidGlassOuterContactStrokeColor(isDarkSurface = true, backdropDarkness = 0f),
        )
        assertEquals(
            Color.Transparent,
            resolveLiquidGlassOuterContactStrokeColor(isDarkSurface = false, backdropDarkness = 0f),
        )
        assertEquals(
            Color.Transparent,
            resolveLiquidGlassOuterContactStrokeColor(isDarkSurface = false, backdropDarkness = 1f),
        )
        assertEquals(
            resolveLiquidGlassElevationShadow(isDarkSurface = true, backdropDarkness = 1f),
            resolveLiquidGlassElevationShadow(isDarkSurface = true, backdropDarkness = 0f),
        )
        val lightOnWhiteShadow = resolveLiquidGlassElevationShadow(isDarkSurface = false, backdropDarkness = 0f)
        val lightOnDarkShadow = resolveLiquidGlassElevationShadow(isDarkSurface = false, backdropDarkness = 1f)
        assertTrue(
            "Light-on-white shadow stays ultra-restrained (<= 0.06 alpha)",
            lightOnWhiteShadow.color.alpha <= 0.06f,
        )
        assertTrue(
            "Light-on-dark cover shadow deepens to lift bright frosted pills cleanly",
            lightOnDarkShadow.color.alpha > lightOnWhiteShadow.color.alpha &&
                lightOnDarkShadow.radius > lightOnWhiteShadow.radius,
        )
    }
}
