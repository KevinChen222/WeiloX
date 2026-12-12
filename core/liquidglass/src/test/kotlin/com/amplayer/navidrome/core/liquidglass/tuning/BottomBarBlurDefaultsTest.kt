package com.amplayer.navidrome.core.liquidglass.tuning

import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.liquidglass.optics.LiquidSlidingLensStyle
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

        // Regular presets unify to 5dp blur; Clear onArtworkButton uses 2dp blur with zero outer ray
        assertEquals(5.dp, optics.surfaceDefault.blurRadius)
        assertEquals(5.dp, optics.buttonDefault.blurRadius)
        assertEquals(5.dp, optics.circleButtonDefault.blurRadius)
        assertEquals(2.dp, optics.onArtworkButton.blurRadius)
        assertEquals(0f, optics.onArtworkButton.outerRefractionOpacity, 1e-5f)
        assertEquals(5.dp, optics.dockCapsule.blurRadius)
        assertEquals(5.dp, optics.miniPlayerCapsule.blurRadius)
        assertEquals(5.dp, optics.contextMenuPanel.blurRadius)
        assertEquals(5.dp, optics.pinnedTopBar.blurRadius)

        // Glasmio-calibrated dock & mini-player dual-ray refraction presets
        assertEquals(14.dp, optics.dockCapsule.refractionHeight)
        assertEquals(28.dp, optics.dockCapsule.refractionAmount)
        assertEquals(16.dp, optics.dockCapsule.outerRefractionHeight)
        assertEquals(16.dp, optics.dockCapsule.outerRefractionAmount)
        assertEquals(0.60f, optics.dockCapsule.outerRefractionOpacity, 1e-5f)
        assertEquals(14.dp, optics.miniPlayerCapsule.refractionHeight)
        assertEquals(28.dp, optics.miniPlayerCapsule.refractionAmount)

        // Context menu optical depth & vibrancy (chromatic aberration stays off outside the dock)
        assertEquals(20.dp, optics.contextMenuPanel.refractionHeight)
        assertEquals(48.dp, optics.contextMenuPanel.refractionAmount)
        assertTrue(optics.contextMenuPanel.vibrancy)
        assertFalse(optics.contextMenuPanel.chromaticAberration)
        assertFalse(optics.surfaceDefault.chromaticAberration)
        assertFalse(optics.buttonDefault.chromaticAberration)
        assertFalse(optics.circleButtonDefault.chromaticAberration)
        assertFalse(optics.onArtworkButton.chromaticAberration)
        assertFalse(optics.miniPlayerCapsule.chromaticAberration)
        // No optics preset carries dispersion: the Dock glass face keeps the shared half-res strip.
        // RGB fringe is a lens-style property (`LiquidSlidingLensStyle.chromaticAberration`) so the
        // menu pill can never inherit it from the dock preset.
        assertFalse("Dock face must not carry surface dispersion", optics.dockCapsule.chromaticAberration)
        assertTrue(
            "Dock lens style opts into real RGB dispersion",
            LiquidSlidingLensStyle.TabBarDefault.chromaticAberration,
        )
        assertFalse(
            "Context-menu lens style stays dispersion-free",
            LiquidSlidingLensStyle.ContextMenuDefault.chromaticAberration,
        )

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
        assertEquals(1.20f, light.saturation, 1e-5f)
        assertEquals(0.40f, light.black, 1e-5f)
        assertEquals(1.03f, light.white, 1e-5f)
        assertEquals(0.20f, light.faceFillAlpha, 1e-5f)
        assertEquals(0.0f, light.lumaRollOff, 1e-5f)

        val darkSmall = LiquidGlassFaceRecipe.DarkSmall
        assertEquals(1.30f, darkSmall.saturation, 1e-5f)
        assertEquals(0.125f, darkSmall.black, 1e-5f)
        assertEquals(1.125f, darkSmall.white, 1e-5f)
        assertEquals(0.0f, darkSmall.faceFillAlpha, 1e-5f)
        assertEquals(0.40f, darkSmall.lumaRollOff, 1e-5f)

        val oledSmall = LiquidGlassFaceRecipe.OledDarkSmall
        assertEquals(0.08f, oledSmall.black, 1e-5f)
        assertEquals(0.48f, oledSmall.lumaRollOff, 1e-5f)

        val darkLarge = LiquidGlassFaceRecipe.DarkLarge
        assertEquals(0.65f, darkLarge.lumaRollOff, 1e-5f)

        val oledLarge = LiquidGlassFaceRecipe.OledDarkLarge
        assertEquals(0.08f, oledLarge.black, 1e-5f)
        assertEquals(0.70f, oledLarge.lumaRollOff, 1e-5f)

        val clear = LiquidGlassFaceRecipe.Clear
        assertEquals(1.06f, clear.saturation, 1e-5f)
        assertEquals(0.125f, clear.black, 1e-5f)
        assertEquals(1.08f, clear.white, 1e-5f)
        assertEquals(0.0f, clear.lumaRollOff, 1e-5f)

        val mid = LiquidGlassFaceRecipe.lerp(light, darkSmall, 0.5f)
        assertEquals(1.25f, mid.saturation, 1e-4f)
        assertEquals(0.2625f, mid.black, 1e-4f)
        assertEquals(0.10f, mid.faceFillAlpha, 1e-4f)
        assertEquals(0.20f, mid.lumaRollOff, 1e-4f)
        assertEquals(light, LiquidGlassFaceRecipe.lerp(light, darkSmall, 0f))
        assertEquals(darkSmall, LiquidGlassFaceRecipe.lerp(light, darkSmall, 1f))
        assertEquals(oledLarge, LiquidGlassFaceRecipe.resolve(isDark = true, isOled = true, isLarge = true))
        assertEquals(clear, LiquidGlassFaceRecipe.resolve(isDark = true, isClear = true))
    }

    @Test
    fun `dark theme ignores backdrop luminance so bright artwork cannot flip glass to light`() {
        val darkSmall = LiquidGlassFaceRecipe.DarkSmall
        val darkLarge = LiquidGlassFaceRecipe.DarkLarge
        val oledSmall = LiquidGlassFaceRecipe.OledDarkSmall
        assertEquals(1f, LiquidGlassFaceRecipe.DARK_THEME_MIN_DARK_FRACTION, 1e-5f)

        // Bright artwork behind a dark-theme dock reports darkFraction ~ 0; the face must stay dark.
        assertEquals(darkSmall, LiquidGlassFaceRecipe.resolve(isDark = true, darkFraction = 0f))
        assertEquals(darkSmall, LiquidGlassFaceRecipe.resolve(isDark = true, darkFraction = 0.3f))
        assertEquals(darkSmall, LiquidGlassFaceRecipe.resolve(isDark = true, darkFraction = 1f))
        assertEquals(darkSmall, LiquidGlassFaceRecipe.resolve(isDark = true, darkFraction = -1f))
        assertEquals(darkSmall, LiquidGlassFaceRecipe.resolve(isDark = true, darkFraction = Float.NaN))

        // Size and OLED presets keep winning on a dark theme.
        assertEquals(darkLarge, LiquidGlassFaceRecipe.resolve(isDark = true, isLarge = true, darkFraction = 0f))
        assertEquals(oledSmall, LiquidGlassFaceRecipe.resolve(isDark = true, isOled = true, darkFraction = 0f))
        assertEquals(
            LiquidGlassFaceRecipe.OledDarkLarge,
            LiquidGlassFaceRecipe.resolve(isDark = true, isOled = true, isLarge = true, darkFraction = 0f),
        )

        // Light theme keeps the full 0..1 adaptive range: a dark backdrop may darken light glass.
        assertEquals(
            LiquidGlassFaceRecipe.LightRegular,
            LiquidGlassFaceRecipe.resolve(isDark = false, darkFraction = 0f),
        )
        assertEquals(
            LiquidGlassFaceRecipe.lerp(LiquidGlassFaceRecipe.LightRegular, darkSmall, 0.5f),
            LiquidGlassFaceRecipe.resolve(isDark = false, darkFraction = 0.5f),
        )
        assertEquals(darkSmall, LiquidGlassFaceRecipe.resolve(isDark = false, darkFraction = 1f))
        assertEquals(
            LiquidGlassFaceRecipe.LightRegular,
            LiquidGlassFaceRecipe.resolve(isDark = false, darkFraction = Float.NaN),
        )
    }
}
