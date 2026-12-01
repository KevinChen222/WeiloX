package com.amplayer.navidrome.core.liquidglass.tuning

import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.liquidglass.optics.computeSafeLiquidGlassEffects
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BottomBarBlurDefaultsTest {

    @Test
    fun `clampRadiusDp enforces 0 through 32 dp bounds and guards non-finite values`() {
        assertEquals(0f, BottomBarBlurDefaults.clampRadiusDp(-5f), 1e-4f)
        assertEquals(0f, BottomBarBlurDefaults.clampRadiusDp(0f), 1e-4f)
        assertEquals(10f, BottomBarBlurDefaults.clampRadiusDp(10f), 1e-4f)
        assertEquals(24.5f, BottomBarBlurDefaults.clampRadiusDp(24.5f), 1e-4f)
        assertEquals(32f, BottomBarBlurDefaults.clampRadiusDp(32f), 1e-4f)
        assertEquals(32f, BottomBarBlurDefaults.clampRadiusDp(80f), 1e-4f)
        assertEquals(10f, BottomBarBlurDefaults.clampRadiusDp(Float.NaN), 1e-4f)
        assertEquals(10f, BottomBarBlurDefaults.clampRadiusDp(Float.POSITIVE_INFINITY), 1e-4f)
        assertEquals(10f, BottomBarBlurDefaults.clampRadiusDp(Float.NEGATIVE_INFINITY), 1e-4f)
    }

    @Test
    fun `resolveEffectiveBlurDp collapses values at or below 0_5dp to 0dp so blur is safely skipped`() {
        assertEquals(0.dp, BottomBarBlurDefaults.resolveEffectiveBlurDp(0f))
        assertEquals(0.dp, BottomBarBlurDefaults.resolveEffectiveBlurDp(0.5f))
        assertEquals(0.dp, BottomBarBlurDefaults.resolveEffectiveBlurDp(-2f))
    }

    @Test
    fun `resolveEffectiveBlurDp preserves 10dp default baseline and scales up to 32dp`() {
        assertEquals(10.dp, BottomBarBlurDefaults.resolveEffectiveBlurDp(BottomBarBlurDefaults.DEFAULT_RADIUS_DP))
        assertEquals(32.dp, BottomBarBlurDefaults.resolveEffectiveBlurDp(32f))
    }

    @Test
    fun `resolveTabLensBlurDp matches 3dp rest and 1dp active at default and zeroes out at 0dp`() {
        assertEquals(3f, BottomBarBlurDefaults.resolveTabLensBlurDp(10f, 0f), 1e-4f)
        assertEquals(1f, BottomBarBlurDefaults.resolveTabLensBlurDp(10f, 1f), 1e-4f)
        assertEquals(0f, BottomBarBlurDefaults.resolveTabLensBlurDp(0f, 0f), 1e-4f)
        assertEquals(0f, BottomBarBlurDefaults.resolveTabLensBlurDp(0f, 1f), 1e-4f)
        assertEquals(3f, BottomBarBlurDefaults.resolveTabLensBlurDp(Float.NaN, Float.NaN), 1e-4f)
    }

    @Test
    fun `zero dp bottom bar blur passes safely through computeSafeLiquidGlassEffects without disabling lens`() {
        val resolvedDp = BottomBarBlurDefaults.resolveEffectiveBlurDp(0f)
        val safe = computeSafeLiquidGlassEffects(
            widthPx = 600f,
            heightPx = 156f,
            blurRadiusPx = resolvedDp.value * 3f,
            refractionHeightPx = 36f,
            refractionAmountPx = 66f,
            shapeSupportedForLens = true,
        )
        assertFalse(safe.skipAllEffects)
        assertEquals(0f, safe.blurRadiusPx, 1e-4f)
        assertTrue(safe.applyLens)
    }

    @Test
    fun `LiquidGlassTuning defaults calibrate calm press highlights, crisp context menu optics, and safe scaling`() {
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
        assertTrue("Resting dock lens gating defaults to true for quiet resting mask", optics.gateDockRestingLens)
        assertEquals(22.dp, optics.surfaceDefault.blurRadius)
        assertEquals(6.dp, optics.buttonDefault.blurRadius)
        assertEquals(9.dp, optics.contextMenuPanel.blurRadius)
        assertEquals(18.dp, optics.contextMenuPanel.refractionHeight)
        assertEquals(34.dp, optics.contextMenuPanel.refractionAmount)
        assertTrue(optics.contextMenuPanel.vibrancy)
        assertTrue(optics.contextMenuPanel.chromaticAberration)
        assertEquals(0.30f, optics.surfaceHighlightAlpha, 1e-5f)

        val dimmed = LiquidPressHighlightTuning(masterBrightnessScale = 0.5f, lensSheenBrightnessScale = 0.8f)
        assertEquals(0.20f, dimmed.scaledAlpha(0.40f), 1e-5f)
        assertEquals(0.16f, dimmed.scaledLensAlpha(0.40f), 1e-5f)

        val invalid = LiquidPressHighlightTuning(masterBrightnessScale = Float.NaN)
        assertEquals(0f, invalid.scaledAlpha(0.5f), 1e-5f)
        assertEquals(0f, invalid.scaledLensAlpha(0.5f), 1e-5f)
    }
}
