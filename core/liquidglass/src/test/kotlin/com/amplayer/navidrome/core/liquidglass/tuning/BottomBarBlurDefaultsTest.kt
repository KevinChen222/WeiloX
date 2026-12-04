package com.amplayer.navidrome.core.liquidglass.tuning

import androidx.compose.ui.unit.dp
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
    fun `LiquidGlassTuning defaults unify all optics presets to 4dp blur including zero-refraction pinnedTopBar`() {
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
        assertEquals(4.dp, LiquidOpticsPresets.UNIFIED_BLUR_RADIUS)
        assertTrue("Resting dock lens gating defaults to true for quiet resting mask", optics.gateDockRestingLens)

        // All 8 glass presets unify to 4dp blur
        assertEquals(4.dp, optics.surfaceDefault.blurRadius)
        assertEquals(4.dp, optics.buttonDefault.blurRadius)
        assertEquals(4.dp, optics.circleButtonDefault.blurRadius)
        assertEquals(4.dp, optics.onArtworkButton.blurRadius)
        assertEquals(4.dp, optics.dockCapsule.blurRadius)
        assertEquals(4.dp, optics.miniPlayerCapsule.blurRadius)
        assertEquals(4.dp, optics.contextMenuPanel.blurRadius)
        assertEquals(4.dp, optics.pinnedTopBar.blurRadius)

        // Dock & mini-player capsule refraction presets
        assertEquals(12.dp, optics.dockCapsule.refractionHeight)
        assertEquals(24.dp, optics.dockCapsule.refractionAmount)
        assertEquals(12.dp, optics.miniPlayerCapsule.refractionHeight)
        assertEquals(24.dp, optics.miniPlayerCapsule.refractionAmount)

        // Context menu optical depth & vibrancy (chromatic aberration globally disabled)
        assertEquals(18.dp, optics.contextMenuPanel.refractionHeight)
        assertEquals(34.dp, optics.contextMenuPanel.refractionAmount)
        assertTrue(optics.contextMenuPanel.vibrancy)
        assertFalse(optics.contextMenuPanel.chromaticAberration)
        assertFalse(optics.surfaceDefault.chromaticAberration)
        assertFalse(optics.buttonDefault.chromaticAberration)
        assertFalse(optics.circleButtonDefault.chromaticAberration)
        assertFalse(optics.onArtworkButton.chromaticAberration)
        assertFalse(optics.dockCapsule.chromaticAberration)
        assertFalse(optics.miniPlayerCapsule.chromaticAberration)

        // Pinned top bar: 4dp real blur with zero edge refraction and vibrancy enabled
        assertEquals(0.dp, optics.pinnedTopBar.refractionHeight)
        assertEquals(0.dp, optics.pinnedTopBar.refractionAmount)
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
    }
}
