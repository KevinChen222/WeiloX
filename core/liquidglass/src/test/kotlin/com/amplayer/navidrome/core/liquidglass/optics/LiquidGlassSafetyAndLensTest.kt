package com.amplayer.navidrome.core.liquidglass.optics

import androidx.compose.foundation.shape.AbsoluteRoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawTransform
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.liquidglass.components.LIQUID_GLASS_STATIC_FALLBACK_MAX_ALPHA_DARK
import com.amplayer.navidrome.core.liquidglass.components.LIQUID_GLASS_STATIC_FALLBACK_MAX_ALPHA_LIGHT
import com.amplayer.navidrome.core.liquidglass.components.LiquidGlassStyle
import com.amplayer.navidrome.core.liquidglass.components.resolveDynamicButtonTints
import com.amplayer.navidrome.core.liquidglass.components.resolveLiquidGlassBackdropGatePolicy
import com.amplayer.navidrome.core.liquidglass.components.resolveLiquidGlassButtonHighlightParams
import com.amplayer.navidrome.core.liquidglass.components.resolveLiquidGlassButtonLightSurfaceWeight
import com.amplayer.navidrome.core.liquidglass.components.resolveLiquidGlassElevationShadow
import com.amplayer.navidrome.core.liquidglass.components.resolveLiquidGlassOuterContactStrokeColor
import com.amplayer.navidrome.core.liquidglass.components.resolveLiquidGlassSurfaceAppearance
import com.amplayer.navidrome.core.liquidglass.components.resolveLiquidGlassSurfaceLightWeight
import com.amplayer.navidrome.core.liquidglass.components.resolveStaticFallbackButtonTints
import com.amplayer.navidrome.core.liquidglass.components.resolveStaticFallbackGlassMaxAlpha
import com.amplayer.navidrome.core.liquidglass.physics.LiquidGlassOutlineCache
import com.amplayer.navidrome.core.liquidglass.physics.computeFeatheredGlassVeilEffectiveAlphas
import com.amplayer.navidrome.core.liquidglass.physics.isHardwareRoundedShape
import com.amplayer.navidrome.core.liquidglass.physics.isPillOrCircleShape
import com.amplayer.navidrome.core.liquidglass.physics.resolveDualContrastGlassContourParams
import com.amplayer.navidrome.core.liquidglass.tokens.GlassSurfaceRole
import com.amplayer.navidrome.core.liquidglass.tokens.LiquidGlassPalette
import com.amplayer.navidrome.core.liquidglass.tokens.LiquidGlassTier
import com.amplayer.navidrome.core.liquidglass.tuning.LiquidGlassFaceRecipe
import com.amplayer.navidrome.core.liquidglass.tuning.LiquidOpticsPresets
import com.amplayer.navidrome.core.liquidglass.tuning.LiquidPressHighlightTuning
import com.amplayer.navidrome.core.liquidglass.tuning.MAX_EFFECTIVE_GLASS_BLUR_DP
import com.amplayer.navidrome.core.liquidglass.tuning.evaluateLiquidGlassFaceLuma
import com.amplayer.navidrome.core.liquidglass.tuning.resolveLiquidGlassTuning
import com.kyant.capsule.ContinuousCapsule
import com.kyant.capsule.ContinuousRoundedRectangle
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test

class LiquidGlassSafetyAndLensTest {

    @Test
    fun `computeSafeLiquidGlassEffects skips all effects on zero, negative, non-finite, or tiny surfaces`() {
        val unsafeCases = listOf(
            0f to 0f,
            0f to 120f,
            240f to 0f,
            -10f to 80f,
            3.9f to 100f,
            100f to 2.5f,
            Float.NaN to 100f,
            100f to Float.POSITIVE_INFINITY,
            Float.NEGATIVE_INFINITY to 50f,
        )

        unsafeCases.forEach { (w, h) ->
            val safe = computeSafeLiquidGlassEffects(
                widthPx = w,
                heightPx = h,
                blurRadiusPx = 44f,
                refractionHeightPx = 30f,
                refractionAmountPx = 60f,
                shapeSupportedForLens = true,
            )
            assertTrue("Expected skipAllEffects=true for ($w x $h)", safe.skipAllEffects)
            assertFalse("Expected applyLens=false for ($w x $h)", safe.applyLens)
            assertEquals(0f, safe.blurRadiusPx, 1e-4f)
            assertEquals(0f, safe.refractionHeightPx, 1e-4f)
            assertEquals(0f, safe.refractionAmountPx, 1e-4f)
        }
    }

    @Test
    fun `resolveLiquidGlassTuning scales dock menu and surface blur while pinning top bar blur`() {
        listOf(LiquidGlassTier.ULTRA_LIQUID_GLASS, LiquidGlassTier.BALANCED_HAZE).forEach { tier ->
            val baseline = resolveLiquidGlassTuning(tier = tier, blurStrength = 1f)
            val zero = resolveLiquidGlassTuning(tier = tier, blurStrength = 0f)
            val doubled = resolveLiquidGlassTuning(tier = tier, blurStrength = 2f)

            // Dock / menu / surface blur follow the global blur strength.
            assertEquals(0.dp, zero.optics.dockCapsule.blurRadius)
            assertEquals(0.dp, zero.optics.contextMenuPanel.blurRadius)
            assertEquals(0.dp, zero.optics.surfaceDefault.blurRadius)
            assertEquals(
                baseline.optics.dockCapsule.blurRadius * 2f,
                doubled.optics.dockCapsule.blurRadius,
            )
            assertEquals(
                baseline.optics.contextMenuPanel.blurRadius * 2f,
                doubled.optics.contextMenuPanel.blurRadius,
            )
            assertEquals(
                baseline.optics.surfaceDefault.blurRadius * 2f,
                doubled.optics.surfaceDefault.blurRadius,
            )

            // Pinned top bar blur stays fixed regardless of blur strength.
            assertEquals(
                baseline.optics.pinnedTopBar.blurRadius,
                zero.optics.pinnedTopBar.blurRadius,
            )
            assertEquals(
                baseline.optics.pinnedTopBar.blurRadius,
                doubled.optics.pinnedTopBar.blurRadius,
            )
        }
    }

    @Test
    fun `computeSafeLiquidGlassEffects dynamically clamps refractionHeight strictly below half minDimension`() {
        val tiny6px = computeSafeLiquidGlassEffects(
            widthPx = 6f,
            heightPx = 180f,
            blurRadiusPx = 44f,
            refractionHeightPx = 30f,
            refractionAmountPx = 60f,
            shapeSupportedForLens = true,
        )
        assertFalse(tiny6px.skipAllEffects)
        assertTrue(tiny6px.blurRadiusPx > 0f)
        assertTrue(tiny6px.blurRadiusPx <= 6f * 0.65f + 1e-4f)
        assertFalse(tiny6px.applyLens)

        val compact24px = computeSafeLiquidGlassEffects(
            widthPx = 240f,
            heightPx = 24f,
            blurRadiusPx = 44f,
            refractionHeightPx = 30f,
            refractionAmountPx = 60f,
            shapeSupportedForLens = true,
        )
        assertFalse(compact24px.skipAllEffects)
        assertTrue(compact24px.applyLens)
        assertTrue("2 * refractionHeight must remain strictly < minDimension", compact24px.refractionHeightPx * 2f < 24f)
        assertEquals(24f * 0.40f, compact24px.refractionHeightPx, 1e-3f)
        assertEquals(24f * 0.45f, compact24px.refractionAmountPx, 1e-3f)

        val fullPill = computeSafeLiquidGlassEffects(
            widthPx = 640f,
            heightPx = 160f,
            blurRadiusPx = 44f,
            refractionHeightPx = 30f,
            refractionAmountPx = 60f,
            shapeSupportedForLens = true,
        )
        assertFalse(fullPill.skipAllEffects)
        assertTrue(fullPill.applyLens)
        assertEquals(44f, fullPill.blurRadiusPx, 1e-3f)
        assertEquals(30f, fullPill.refractionHeightPx, 1e-3f)
        assertEquals(60f, fullPill.refractionAmountPx, 1e-3f)
    }

    @Test
    fun `isLiquidGlassLensSupportedShape blocks RectangleShape and permits CornerBasedShapes`() {
        val customNonCornerShape = object : Shape {
            override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline =
                RectangleShape.createOutline(size, layoutDirection, density)
        }
        assertFalse(isLiquidGlassLensSupportedShape(RectangleShape))
        assertFalse(isLiquidGlassLensSupportedShape(customNonCornerShape))
        assertTrue(isLiquidGlassLensSupportedShape(RoundedCornerShape(16.dp)))
        assertTrue(isLiquidGlassLensSupportedShape(AbsoluteRoundedCornerShape(12.dp)))
        assertTrue(isLiquidGlassLensSupportedShape(CircleShape))

        val rectSafe = computeSafeLiquidGlassEffects(
            widthPx = 1080f,
            heightPx = 180f,
            blurRadiusPx = 44f,
            refractionHeightPx = 30f,
            refractionAmountPx = 60f,
            shapeSupportedForLens = isLiquidGlassLensSupportedShape(RectangleShape),
        )
        assertFalse(rectSafe.skipAllEffects)
        assertFalse("RectangleShape must never enter lens()", rectSafe.applyLens)
        assertEquals(44f, rectSafe.blurRadiusPx, 1e-3f)
    }

    @Test
    fun `LiquidBackdropRecordingGuard tracks nested recording depth safely even on exception`() {
        assertFalse(LiquidBackdropRecordingGuard.isRecording())
        LiquidBackdropRecordingGuard.whileRecording {
            assertTrue(LiquidBackdropRecordingGuard.isRecording())
            LiquidBackdropRecordingGuard.whileRecording {
                assertTrue(LiquidBackdropRecordingGuard.isRecording())
            }
            assertTrue(LiquidBackdropRecordingGuard.isRecording())
        }
        assertFalse(LiquidBackdropRecordingGuard.isRecording())

        runCatching {
            LiquidBackdropRecordingGuard.whileRecording {
                assertTrue(LiquidBackdropRecordingGuard.isRecording())
                error("simulated draw failure")
            }
        }
        assertFalse("Recording guard must reset cleanly after exception", LiquidBackdropRecordingGuard.isRecording())
    }

    @Test
    fun `computeSafeLiquidGlassEffects preserves sub-0_5px blur above LIQUID_GLASS_MIN_BLUR_PX for smooth lens fade`() {
        val aboveFloor = listOf(0.06f, 0.12f, 0.25f, 0.45f, 0.50f)
        aboveFloor.forEach { radiusPx ->
            val safe = computeSafeLiquidGlassEffects(
                widthPx = 360f,
                heightPx = 156f,
                blurRadiusPx = radiusPx,
                refractionHeightPx = 30f,
                refractionAmountPx = 60f,
                shapeSupportedForLens = true,
            )
            assertFalse(safe.skipAllEffects)
            assertEquals(
                "Sub-0.5px blur ($radiusPx) must pass through continuously without cutoff pop",
                radiusPx,
                safe.blurRadiusPx,
                1e-4f,
            )
        }

        val atOrBelowFloor = listOf(LIQUID_GLASS_MIN_BLUR_PX, 0.02f, 0f, -1f, Float.NaN)
        atOrBelowFloor.forEach { radiusPx ->
            val safe = computeSafeLiquidGlassEffects(
                widthPx = 360f,
                heightPx = 156f,
                blurRadiusPx = radiusPx,
                refractionHeightPx = 30f,
                refractionAmountPx = 60f,
                shapeSupportedForLens = true,
            )
            assertFalse(safe.skipAllEffects)
            assertEquals("Blur <= LIQUID_GLASS_MIN_BLUR_PX ($radiusPx) collapses to 0f", 0f, safe.blurRadiusPx, 1e-4f)
        }
    }

    @Test
    fun `LiquidBackdropRecordingGuard isolates sibling backdrop tokens while blocking self-recursion`() {
        val outerToken = Any()
        val innerToken = Any()

        assertFalse(LiquidBackdropRecordingGuard.isRecording())
        assertFalse(LiquidBackdropRecordingGuard.isRecording(outerToken))
        assertFalse(LiquidBackdropRecordingGuard.isRecording(innerToken))

        LiquidBackdropRecordingGuard.whileRecording(outerToken) {
            assertTrue(LiquidBackdropRecordingGuard.isRecording())
            assertTrue("Outer backdrop must block self-recursion", LiquidBackdropRecordingGuard.isRecording(outerToken))
            assertFalse("Sibling inner backdrop stays sampleable during outer recording", LiquidBackdropRecordingGuard.isRecording(innerToken))

            LiquidBackdropRecordingGuard.whileRecording(innerToken) {
                assertTrue(LiquidBackdropRecordingGuard.isRecording())
                assertTrue(LiquidBackdropRecordingGuard.isRecording(outerToken))
                assertTrue(LiquidBackdropRecordingGuard.isRecording(innerToken))
            }

            assertTrue(LiquidBackdropRecordingGuard.isRecording(outerToken))
            assertFalse(LiquidBackdropRecordingGuard.isRecording(innerToken))
        }

        assertFalse(LiquidBackdropRecordingGuard.isRecording())
        assertFalse(LiquidBackdropRecordingGuard.isRecording(outerToken))
        assertFalse(LiquidBackdropRecordingGuard.isRecording(innerToken))

        // Anonymous recording blocks all tokens for backward compatibility
        LiquidBackdropRecordingGuard.whileRecording {
            assertTrue(LiquidBackdropRecordingGuard.isRecording())
            assertTrue(LiquidBackdropRecordingGuard.isRecording(outerToken))
            assertTrue(LiquidBackdropRecordingGuard.isRecording(innerToken))
        }
        assertFalse(LiquidBackdropRecordingGuard.isRecording())

        // Token stack cleans up safely on exception
        runCatching {
            LiquidBackdropRecordingGuard.whileRecording(outerToken) {
                error("simulated nested draw failure")
            }
        }
        assertFalse(LiquidBackdropRecordingGuard.isRecording())
        assertFalse(LiquidBackdropRecordingGuard.isRecording(outerToken))
    }

    @Test
    fun `resolveStaticFallbackButtonTints aligns translucent CLEAR buttons without mutating opaque or prominent styles`() {
        assertEquals(LIQUID_GLASS_STATIC_FALLBACK_MAX_ALPHA_LIGHT, resolveStaticFallbackGlassMaxAlpha(isDark = false), 1e-5f)
        assertEquals(LIQUID_GLASS_STATIC_FALLBACK_MAX_ALPHA_DARK, resolveStaticFallbackGlassMaxAlpha(isDark = true), 1e-5f)

        // Translucent CLEAR button (e.g. dock search circle at 0.72f) caps to 0.64f light / 0.54f dark
        val lightDockTint = Color.White.copy(alpha = 0.72f)
        val lightLive = resolveDynamicButtonTints(
            style = LiquidGlassStyle.CLEAR,
            tintColor = lightDockTint,
            palette = null,
            isDark = false,
        )
        val lightFallback = resolveStaticFallbackButtonTints(
            style = LiquidGlassStyle.CLEAR,
            tintColor = lightDockTint,
            liveTints = lightLive,
            isDark = false,
        )
        assertEquals(0.64f, lightFallback.primaryFill.alpha, 0.005f)

        val darkDockTint = Color(0xFF1C1C1E).copy(alpha = 0.72f)
        val darkLive = resolveDynamicButtonTints(
            style = LiquidGlassStyle.CLEAR,
            tintColor = darkDockTint,
            palette = null,
            isDark = true,
        )
        val darkFallback = resolveStaticFallbackButtonTints(
            style = LiquidGlassStyle.CLEAR,
            tintColor = darkDockTint,
            liveTints = darkLive,
            isDark = true,
        )
        assertEquals(0.54f, darkFallback.primaryFill.alpha, 0.005f)

        // Unspecified CLEAR lifts de-fogged live veil to readable Glasmio static fallback
        val unspecifiedLightLive = resolveDynamicButtonTints(
            style = LiquidGlassStyle.CLEAR,
            tintColor = Color.Unspecified,
            palette = null,
            isDark = false,
        )
        val unspecifiedLightFallback = resolveStaticFallbackButtonTints(
            style = LiquidGlassStyle.CLEAR,
            tintColor = Color.Unspecified,
            liveTints = unspecifiedLightLive,
            isDark = false,
        )
        assertEquals(0.64f, unspecifiedLightFallback.primaryFill.alpha, 0.005f)

        // Already translucent CLEAR below cap is preserved untouched
        val airyClearTint = Color.White.copy(alpha = 0.28f)
        val airyLive = resolveDynamicButtonTints(
            style = LiquidGlassStyle.CLEAR,
            tintColor = airyClearTint,
            palette = null,
            isDark = false,
        )
        assertEquals(
            airyLive,
            resolveStaticFallbackButtonTints(LiquidGlassStyle.CLEAR, airyClearTint, airyLive, isDark = false),
        )

        // Intentionally opaque card button (alpha >= 0.99f) stays untouched even when disabled
        val opaqueCardTint = Color(0xFF2C2C2E)
        val opaqueLive = resolveDynamicButtonTints(
            style = LiquidGlassStyle.CLEAR,
            tintColor = opaqueCardTint,
            palette = null,
            isDark = true,
            disabledFactor = 0.55f,
        )
        assertEquals(
            opaqueLive,
            resolveStaticFallbackButtonTints(LiquidGlassStyle.CLEAR, opaqueCardTint, opaqueLive, isDark = true),
        )

        // PROMINENT_LIGHT, PROMINENT_TINTED, and ON_ARTWORK remain untouched
        listOf(
            LiquidGlassStyle.PROMINENT_LIGHT,
            LiquidGlassStyle.PROMINENT_TINTED,
            LiquidGlassStyle.ON_ARTWORK,
        ).forEach { style ->
            val live = resolveDynamicButtonTints(
                style = style,
                tintColor = Color.Unspecified,
                palette = null,
                isDark = true,
            )
            assertEquals(
                "Style $style must not be capped by CLEAR static fallback",
                live,
                resolveStaticFallbackButtonTints(style, Color.Unspecified, live, isDark = true),
            )
        }
    }

    @Test
    fun `LiquidSlidingLens gating distinguishes resting mask vs active refractive glass cleanly`() {
        // Default (gateRestingLens = false): preserves continuous refractive lens at rest
        assertEquals(
            LiquidSlidingLensMode.ACTIVE_REFRACTIVE_LENS,
            resolveSlidingLensMode(liquidIntensity = 0f, gateRestingLens = false),
        )
        assertEquals(1f, computeSlidingLensActiveWeight(liquidIntensity = 0f, gateRestingLens = false), 1e-5f)

        // Gated mode (gateRestingLens = true): collapses idle lens to zero-cost resting mask
        assertEquals(
            LiquidSlidingLensMode.RESTING_MASK,
            resolveSlidingLensMode(liquidIntensity = 0f, gateRestingLens = true),
        )
        assertEquals(
            LiquidSlidingLensMode.RESTING_MASK,
            resolveSlidingLensMode(liquidIntensity = DEFAULT_SLIDING_LENS_REST_THRESHOLD, gateRestingLens = true),
        )
        assertEquals(
            LiquidSlidingLensMode.RESTING_MASK,
            resolveSlidingLensMode(liquidIntensity = Float.NaN, gateRestingLens = true),
        )
        assertEquals(0f, computeSlidingLensActiveWeight(liquidIntensity = 0f, gateRestingLens = true), 1e-5f)

        // Active press / slide engages smoothly across DEFAULT_SLIDING_LENS_ENGAGE_BAND (0.52f)
        // and saturates cleanly to 1f without slamming shut in the final 2 frames of release.
        assertEquals(
            LiquidSlidingLensMode.ACTIVE_REFRACTIVE_LENS,
            resolveSlidingLensMode(liquidIntensity = 0.05f, gateRestingLens = true),
        )
        val midIntensity = DEFAULT_SLIDING_LENS_REST_THRESHOLD + DEFAULT_SLIDING_LENS_ENGAGE_BAND * 0.5f
        val midWeight = computeSlidingLensActiveWeight(liquidIntensity = midIntensity, gateRestingLens = true)
        assertTrue("Expected smooth partial engagement weight near 0.5, got $midWeight", midWeight in 0.45f..0.55f)
        assertEquals(1f, computeSlidingLensActiveWeight(liquidIntensity = 0.60f, gateRestingLens = true), 1e-5f)
        assertEquals(1f, computeSlidingLensActiveWeight(liquidIntensity = 1.0f, gateRestingLens = true), 1e-5f)

        // Resting mask alpha stays 1f throughout the release crossfade (smoothWeight <= 0.72f) for
        // opaque hardware backdrops, then smoothly clears to 0f at full active lens swell.
        assertEquals(1f, computeSlidingLensRestingMaskAlpha(activeWeight = 0f, hasOpaqueBackdrop = true), 1e-5f)
        assertEquals(1f, computeSlidingLensRestingMaskAlpha(activeWeight = 0.5f, hasOpaqueBackdrop = true), 1e-5f)
        assertEquals(0f, computeSlidingLensRestingMaskAlpha(activeWeight = 1f, hasOpaqueBackdrop = true), 1e-5f)
        assertEquals(1f, computeSlidingLensRestingMaskAlpha(activeWeight = 0f, hasOpaqueBackdrop = false), 1e-5f)
        assertEquals(0.5f, computeSlidingLensRestingMaskAlpha(activeWeight = 0.5f, hasOpaqueBackdrop = false), 1e-4f)
        assertEquals(0f, computeSlidingLensRestingMaskAlpha(activeWeight = 1f, hasOpaqueBackdrop = false), 1e-5f)

        // Verify simulated SrcOver release luminance sweep (1f -> 0f) is strictly monotonic with zero pop
        var prevComposite = 0.12f
        val lensLuma = 0.12f
        val restingMaskLuma = 0.24f
        for (step in 100 downTo 0) {
            val intensity = step / 100f
            val w = computeSlidingLensActiveWeight(intensity, gateRestingLens = true)
            val glassAlpha = computeSlidingLensBackdropAlpha(w)
            val maskAlpha = computeSlidingLensRestingMaskAlpha(w, hasOpaqueBackdrop = true)
            val under = 0.09f + (restingMaskLuma - 0.09f) * maskAlpha
            val composite = glassAlpha * lensLuma + (1f - glassAlpha) * under
            assertTrue(
                "Release crossfade luminance must progress monotonically with zero dip/flash at intensity=$intensity ($prevComposite -> $composite)",
                composite >= prevComposite - 1e-4f,
            )
            prevComposite = composite
        }
    }

    @Test
    fun `LiquidSlidingLens release tail never collapses blur to 0px and crossfades backdrop smoothly`() {
        // Backdrop alpha uses Hermite smoothstep so tiny activeWeights dissolve invisibly
        assertEquals(0f, computeSlidingLensBackdropAlpha(0f), 1e-5f)
        assertEquals(0f, computeSlidingLensBackdropAlpha(Float.NaN), 1e-5f)
        assertEquals(0f, computeSlidingLensBackdropAlpha(0.001f), 1e-5f)
        assertTrue(
            "Low activeWeight (0.05) must have near-invisible backdrop alpha (< 0.01)",
            computeSlidingLensBackdropAlpha(0.05f) < 0.01f,
        )
        assertEquals(0.5f, computeSlidingLensBackdropAlpha(0.5f), 1e-4f)
        assertEquals(1f, computeSlidingLensBackdropAlpha(1f), 1e-5f)

        // When blur is disabled by user (0dp), stays 0dp cleanly
        assertEquals(
            0f,
            resolveSlidingLensBlurDp(baseBlurDp = 0f, restBlurDp = 3f, activeWeight = 0.2f, gateRestingLens = true),
            1e-5f,
        )

        // Ungated lenses keep their exact baseBlurDp
        assertEquals(
            2.5f,
            resolveSlidingLensBlurDp(baseBlurDp = 2.5f, restBlurDp = 3f, activeWeight = 0.1f, gateRestingLens = false),
            1e-5f,
        )

        // Regression guard for press-release unblurred-text flash bug:
        // Across the ENTIRE release sweep (including tiny rebound ticks right above restThreshold),
        // whenever backdrop sampling is enabled, blur MUST stay >= baseBlurDp and > 0.5px so raw
        // unblurred page text can never punch through the frosted outer Dock capsule.
        val style = LiquidSlidingLensStyle.TabBarDefault.copy(gateRestingLens = true)
        val density = 3f
        val sweepIntensities = listOf(1.0f, 0.5f, 0.20f, 0.10f, 0.05f, 0.025f, 0.015f, 0.0114f, 0.0105f)
        for (intensity in sweepIntensities) {
            val activeWeight = computeSlidingLensActiveWeight(
                liquidIntensity = intensity,
                restThreshold = style.restThreshold,
                gateRestingLens = true,
            )
            val smoothAlpha = computeSlidingLensBackdropAlpha(activeWeight)
            if (smoothAlpha > 0.001f) {
                val baseBlurDp = style.restBlurDp + (style.activeBlurDp - style.restBlurDp) * intensity
                val effectiveBlurDp = resolveSlidingLensBlurDp(
                    baseBlurDp = baseBlurDp,
                    restBlurDp = style.restBlurDp,
                    activeWeight = activeWeight,
                    gateRestingLens = true,
                )
                assertTrue(
                    "Blur must never shrink below baseBlurDp at intensity=$intensity (got $effectiveBlurDp < $baseBlurDp)",
                    effectiveBlurDp >= baseBlurDp - 1e-4f,
                )
                val safe = computeSafeLiquidGlassEffects(
                    widthPx = 360f,
                    heightPx = 156f,
                    blurRadiusPx = effectiveBlurDp * density,
                    refractionHeightPx = (style.restRefractionHeightDp * density) * smoothAlpha,
                    refractionAmountPx = (style.restRefractionAmountDp * density) * smoothAlpha,
                    shapeSupportedForLens = true,
                )
                assertTrue(
                    "Safe blurRadiusPx must remain visibly frosted (> 2px) whenever backdrop draws at intensity=$intensity, got ${safe.blurRadiusPx}",
                    safe.blurRadiusPx > 2f,
                )
            }
        }
    }

    @Test
    fun `resolveDynamicButtonTints and resolveLiquidGlassSurfaceAppearance produce calibrated translucent tokens`() {
        val warmPalette = LiquidGlassPalette(
            anchorColor = Color(0xFFC98A2E),
            accentColorLight = Color(0xFFB87414),
            accentColorDark = Color(0xFFFFC266),
            isAchromatic = false,
        )

        val onArtwork = resolveDynamicButtonTints(
            style = LiquidGlassStyle.ON_ARTWORK,
            tintColor = Color.Unspecified,
            palette = warmPalette,
            isDark = true,
        )
        assertTrue("ON_ARTWORK primary fill stays translucent", onArtwork.primaryFill.alpha in 0.12f..0.22f)
        assertTrue("ON_ARTWORK scrim stays translucent", onArtwork.secondaryScrim.alpha in 0.14f..0.26f)

        val clear = resolveDynamicButtonTints(
            style = LiquidGlassStyle.CLEAR,
            tintColor = Color.Unspecified,
            palette = warmPalette,
            isDark = false,
        )
        assertTrue("CLEAR fill stays de-fogged translucent in [0.035, 0.085]", clear.primaryFill.alpha in 0.035f..0.085f)

        val prominentTinted = resolveDynamicButtonTints(
            style = LiquidGlassStyle.PROMINENT_TINTED,
            tintColor = Color.Unspecified,
            palette = warmPalette,
            isDark = true,
            defaultBrandAccent = Color(0xFFFB5C74),
        )
        assertEquals(Color(0xFFFB5C74).copy(alpha = 0.62f), prominentTinted.primaryFill)

        val surfaceAppearance = resolveLiquidGlassSurfaceAppearance(
            tintColor = Color(0x881A1A1E),
            defaultTintBarColor = Color(0x881A1A1E),
            borderColor = Color.White.copy(alpha = 0.18f),
            palette = warmPalette,
            isDarkSurface = true,
            dynamicRole = GlassSurfaceRole.BOTTOM_DOCK,
        )
        assertTrue("Glass surface tint stays de-fogged translucent in [0.095, 0.165]", surfaceAppearance.tintColor.alpha in 0.095f..0.165f)
        assertTrue("Glass surface specular rim top > bottom", surfaceAppearance.borderTop.alpha > surfaceAppearance.borderBottom.alpha)
    }

    @Test
    fun `ContextMenuDefault keeps restrained drag highlight brightness while TabBarDefault remains untouched`() {
        val menu = LiquidSlidingLensStyle.ContextMenuDefault
        val dock = LiquidSlidingLensStyle.TabBarDefault

        // Restrained active highlight & additive fingertip bloom on ContextMenuDefault
        assertTrue("ContextMenu highlightAlphaActive stays restrained (0.55..0.80)", menu.highlightAlphaActive in 0.55f..0.80f)
        assertTrue("ContextMenu highlightAlphaActive exceeds rest", menu.highlightAlphaActive > menu.highlightAlphaRest)
        assertTrue("ContextMenu upperSheenDarkActive stays restrained (0.20..0.40)", menu.upperSheenDarkActive in 0.20f..0.40f)
        assertTrue("ContextMenu upperSheenLightActive stays restrained (0.22..0.44)", menu.upperSheenLightActive in 0.22f..0.44f)
        assertTrue("ContextMenu additive fingertipCoreDark stays restrained (0.16..0.34)", menu.fingertipCoreDark in 0.16f..0.34f)
        assertTrue("ContextMenu additive fingertipCoreLight stays restrained (0.18..0.38)", menu.fingertipCoreLight in 0.18f..0.38f)
        assertTrue("ContextMenu rimWhiteTopDarkActive stays restrained (0.60..0.82)", menu.rimWhiteTopDarkActive in 0.60f..0.82f)
        assertTrue("ContextMenu rimWhiteTopLightActive stays restrained (0.62..0.84)", menu.rimWhiteTopLightActive in 0.62f..0.84f)
        assertTrue("ContextMenu refraction depth stays vivid", menu.activeRefractionHeightDp >= 20f && menu.activeRefractionAmountDp >= 44f)

        // Dock TabBarDefault invariants remain untouched
        assertEquals(0.78f, dock.highlightAlphaActive, 1e-4f)
        assertEquals(0.16f, dock.upperSheenDarkActive, 1e-4f)
        assertEquals(0.22f, dock.upperSheenLightActive, 1e-4f)
        assertEquals(0.12f, dock.fingertipCoreDark, 1e-4f)
        assertEquals(0.18f, dock.fingertipCoreLight, 1e-4f)
        assertEquals(0.76f, dock.rimWhiteTopDarkActive, 1e-4f)
        assertEquals(0.72f, dock.rimWhiteTopLightActive, 1e-4f)
    }

    @Test
    fun `shouldSkipBackdropRecord preserves pristine GraphicsLayer only when frozen and already recorded`() {
        assertTrue(
            shouldSkipBackdropRecord(isFrozen = true, hasRecorded = true, isReleased = false),
        )
        assertFalse(
            shouldSkipBackdropRecord(isFrozen = false, hasRecorded = true, isReleased = false),
        )
        assertFalse(
            shouldSkipBackdropRecord(isFrozen = true, hasRecorded = false, isReleased = false),
        )
        assertFalse(
            shouldSkipBackdropRecord(isFrozen = true, hasRecorded = true, isReleased = true),
        )
    }

    @Test
    fun `shouldUseSinglePassBackdropRecord eliminates double drawContent traversal when unfrozen and overlay-free`() {
        assertTrue(
            shouldUseSinglePassBackdropRecord(isFrozen = false, hasOverlay = false, isReleased = false),
        )
        assertFalse(
            shouldUseSinglePassBackdropRecord(isFrozen = true, hasOverlay = false, isReleased = false),
        )
        assertFalse(
            shouldUseSinglePassBackdropRecord(isFrozen = false, hasOverlay = true, isReleased = false),
        )
        assertFalse(
            shouldUseSinglePassBackdropRecord(isFrozen = false, hasOverlay = false, isReleased = true),
        )
    }

    @Test
    fun `resolveBackdropSamplingScale selects 0_5x Nyquist half-res at or above 8px blur and 1x otherwise`() {
        assertEquals(0.5f, resolveBackdropSamplingScale(blurRadiusPx = 15f), 1e-5f) // 4dp @ QHD+ 3.75x
        assertEquals(0.5f, resolveBackdropSamplingScale(blurRadiusPx = 12f), 1e-5f) // 4dp @ FHD+ 3x
        assertEquals(0.5f, resolveBackdropSamplingScale(blurRadiusPx = HALF_RES_BACKDROP_MIN_BLUR_PX), 1e-5f)
        assertEquals(1f, resolveBackdropSamplingScale(blurRadiusPx = 7.9f), 1e-5f)
        assertEquals(1f, resolveBackdropSamplingScale(blurRadiusPx = 0f), 1e-5f)
        assertEquals(1f, resolveBackdropSamplingScale(blurRadiusPx = Float.NaN), 1e-5f)
        assertEquals(1f, resolveBackdropSamplingScale(blurRadiusPx = 15f, chromaticAberration = true), 1e-5f)
        assertEquals(1f, resolveBackdropSamplingScale(blurRadiusPx = 15f, allowHalfRes = false), 1e-5f)
    }

    @Test
    fun `half-res refraction, planar face, multi-capsule, and exterior shadow AGSL shaders comply with strict Android SkSL rules`() {
        listOf(
            "planar_face" to LIQUID_GLASS_PLANAR_FACE_AGSL,
            "refraction" to LIQUID_GLASS_ROUNDED_REFRACTION_AGSL,
            "multi_capsule" to LIQUID_GLASS_MULTI_CAPSULE_REFRACTION_AGSL,
            "exterior_shadow" to LIQUID_GLASS_EXTERIOR_SHADOW_AGSL,
        ).forEach { (name, src) ->
            assertFalse(
                "$name AGSL must not declare helper functions with shader parameters",
                Regex("""\([^)]*\bshader\b[^)]*\)""").containsMatchIn(src),
            )
            assertFalse(
                "$name AGSL must not use illegal half literal suffixes",
                Regex("""\b\d+\.\d+h\b""").containsMatchIn(src),
            )
            assertTrue("$name AGSL must expose half4 main(float2 coord)", src.contains("half4 main(float2 coord)"))
        }
        assertTrue(LIQUID_GLASS_PLANAR_FACE_AGSL.contains("uniform float4 uFaceParams"))
        assertTrue(LIQUID_GLASS_PLANAR_FACE_AGSL.contains("uniform float4 uFaceFill"))
        assertTrue(LIQUID_GLASS_ROUNDED_REFRACTION_AGSL.contains("content.eval("))
        assertTrue(LIQUID_GLASS_ROUNDED_REFRACTION_AGSL.contains("uniform float uVibrancy"))
        assertTrue(LIQUID_GLASS_ROUNDED_REFRACTION_AGSL.contains("uniform float4 uOuterLens"))
        assertTrue(LIQUID_GLASS_ROUNDED_REFRACTION_AGSL.contains("uniform float4 uFaceParams"))
        assertTrue(LIQUID_GLASS_ROUNDED_REFRACTION_AGSL.contains("uniform float4 uFaceFill"))
        assertTrue(LIQUID_GLASS_EXTERIOR_SHADOW_AGSL.contains("uniform float2 uOffset"))
        assertTrue(LIQUID_GLASS_EXTERIOR_SHADOW_AGSL.contains("erfApprox("))
        assertTrue(LIQUID_GLASS_EXTERIOR_SHADOW_AGSL.contains("smoothstep(-0.75, 0.5, sdf)"))
    }

    @Test
    fun `canUseSharedBlurredBackdrop gates bounds, blur tolerance, chromatic aberration, and layer lifecycle`() {
        // Happy path: capsule inside shared bottom dock strip + extra margin, matching 15px blur
        assertTrue(
            canUseSharedBlurredBackdrop(
                sameSource = true,
                hasRecorded = true,
                isLayerReleased = false,
                requestedBlurPx = 15f,
                stripBlurPx = 15f,
                chromaticAberration = false,
                relLeft = 10f,
                relTop = 10f,
                relRight = 1080f,
                relBottom = 210f,
                stripWidth = 1320f,
                stripHeight = 390f,
                extraMarginPx = 67.5f,
            ),
        )
        // Press swell / drag pull extending slightly outside strip bounds within extraMarginPx still qualifies
        assertTrue(
            canUseSharedBlurredBackdrop(
                sameSource = true,
                hasRecorded = true,
                isLayerReleased = false,
                requestedBlurPx = 15f,
                stripBlurPx = 15f,
                chromaticAberration = false,
                relLeft = -30f,
                relTop = -20f,
                relRight = 1340f,
                relBottom = 410f,
                stripWidth = 1320f,
                stripHeight = 390f,
                extraMarginPx = 67.5f,
            ),
        )
        // Pushed outside strip margin (e.g. sheet expand push-down) falls back cleanly
        assertFalse(
            canUseSharedBlurredBackdrop(
                sameSource = true,
                hasRecorded = true,
                isLayerReleased = false,
                requestedBlurPx = 15f,
                stripBlurPx = 15f,
                chromaticAberration = false,
                relLeft = 10f,
                relTop = 420f,
                relRight = 1080f,
                relBottom = 620f,
                stripWidth = 1320f,
                stripHeight = 390f,
                extraMarginPx = 67.5f,
            ),
        )
        // Mismatched blur radius, different source, unreleased/unrecorded, or chromatic aberration rejected
        assertFalse(
            canUseSharedBlurredBackdrop(
                sameSource = true,
                hasRecorded = true,
                isLayerReleased = false,
                requestedBlurPx = 10f,
                stripBlurPx = 15f,
                chromaticAberration = false,
                relLeft = 10f,
                relTop = 10f,
                relRight = 200f,
                relBottom = 200f,
                stripWidth = 1320f,
                stripHeight = 390f,
                extraMarginPx = 67.5f,
            ),
        )
        assertFalse(
            canUseSharedBlurredBackdrop(
                sameSource = false,
                hasRecorded = true,
                isLayerReleased = false,
                requestedBlurPx = 15f,
                stripBlurPx = 15f,
                chromaticAberration = false,
                relLeft = 10f,
                relTop = 10f,
                relRight = 200f,
                relBottom = 200f,
                stripWidth = 1320f,
                stripHeight = 390f,
                extraMarginPx = 67.5f,
            ),
        )
        assertFalse(
            canUseSharedBlurredBackdrop(
                sameSource = true,
                hasRecorded = false,
                isLayerReleased = false,
                requestedBlurPx = 15f,
                stripBlurPx = 15f,
                chromaticAberration = false,
                relLeft = 10f,
                relTop = 10f,
                relRight = 200f,
                relBottom = 200f,
                stripWidth = 1320f,
                stripHeight = 390f,
                extraMarginPx = 67.5f,
            ),
        )
        assertFalse(
            canUseSharedBlurredBackdrop(
                sameSource = true,
                hasRecorded = true,
                isLayerReleased = false,
                requestedBlurPx = 15f,
                stripBlurPx = 15f,
                chromaticAberration = true,
                relLeft = 10f,
                relTop = 10f,
                relRight = 200f,
                relBottom = 200f,
                stripWidth = 1320f,
                stripHeight = 390f,
                extraMarginPx = 67.5f,
            ),
        )
    }

    @Test
    fun `LiquidGlassOutlineCache reuses cached veil and contour gradient brushes across identical frames`() {
        val cache = LiquidGlassOutlineCache()
        val tint = Color.White.copy(alpha = 0.25f)

        val veil1 = cache.getFeatheredVeilBrush(bodyColor = tint, insetFrac = 0.08f, heightPx = 180f)
        val veil2 = cache.getFeatheredVeilBrush(bodyColor = tint, insetFrac = 0.08f, heightPx = 180f)
        val veil3 = cache.getFeatheredVeilBrush(bodyColor = tint, insetFrac = 0.08f, heightPx = 220f)
        assertTrue("Identical veil parameters must reuse exact Brush instance", veil1 === veil2)
        assertFalse("Changed height must refresh cached veil Brush", veil1 === veil3)

        val outer1 = cache.getOuterFresnelBrush(1000f, 200f, 0.24f, 0.04f, 0.14f)
        val outer2 = cache.getOuterFresnelBrush(1000f, 200f, 0.24f, 0.04f, 0.14f)
        val outer3 = cache.getOuterFresnelBrush(1000f, 200f, 0.36f, 0.06f, 0.20f)
        assertTrue("Identical outer contour parameters must reuse exact Brush instance", outer1 === outer2)
        assertFalse("Changed alpha must refresh cached outer contour Brush", outer1 === outer3)

        val inner1 = cache.getInnerBevelBrush(980f, 180f, 0.12f, 0.08f)
        val inner2 = cache.getInnerBevelBrush(980f, 180f, 0.12f, 0.08f)
        val inner3 = cache.getInnerBevelBrush(800f, 180f, 0.12f, 0.08f)
        assertTrue("Identical inner bevel parameters must reuse exact Brush instance", inner1 === inner2)
        assertFalse("Changed width must refresh cached inner bevel Brush", inner1 === inner3)

        val contact1 = cache.getContactContourBrush(980f, 0.10f, isLightSurface = true)
        val contact2 = cache.getContactContourBrush(980f, 0.10f, isLightSurface = true)
        val contact3 = cache.getContactContourBrush(980f, 0.10f, isLightSurface = false)
        assertTrue("Identical contact contour parameters must reuse exact Brush instance", contact1 === contact2)
        assertFalse("Changed polarity must refresh cached contact contour Brush", contact1 === contact3)

        val lip1 = cache.getInnerTopLipBrush(180f, 0.06f)
        val lip2 = cache.getInnerTopLipBrush(180f, 0.06f)
        val lip3 = cache.getInnerTopLipBrush(220f, 0.06f)
        assertTrue("Identical inner top lip parameters must reuse exact Brush instance", lip1 === lip2)
        assertFalse("Changed height must refresh cached inner top lip Brush", lip1 === lip3)
    }

    @Test
    fun `SharedBlurredBackdrop multi-capsule slot registry accepts disjoint dock capsules and rejects overlap or overflow`() {
        assertTrue(canBakeCapsuleIntoSharedStrip(relScaleX = 1f, relScaleY = 1f))
        assertTrue(canBakeCapsuleIntoSharedStrip(relScaleX = 1.045f, relScaleY = 1.045f))
        assertFalse(canBakeCapsuleIntoSharedStrip(relScaleX = 1.18f, relScaleY = 0.94f))
        assertFalse(canBakeCapsuleIntoSharedStrip(relScaleX = Float.NaN, relScaleY = 1f))

        assertFalse(
            "Dock capsules separated by >= 7dp gap must not overlap",
            sharedBackdropRectsOverlap(
                leftA = 42f,
                topA = 42f,
                widthA = 649f,
                heightA = 83f,
                leftB = 42f,
                topB = 138f,
                widthB = 535f,
                heightB = 102f,
            ),
        )
        assertTrue(
            "Overlapping capsules or colliding bilinear aprons must be rejected",
            sharedBackdropRectsOverlap(
                leftA = 42f,
                topA = 138f,
                widthA = 535f,
                heightA = 102f,
                leftB = 576f,
                topB = 138f,
                widthB = 102f,
                heightB = 102f,
            ),
        )

        val shared = SharedBlurredBackdrop()
        var changeNotifications = 0
        shared.onSlotsChanged = { changeNotifications++ }

        val miniOwner = Any()
        val tabOwner = Any()
        val searchOwner = Any()
        val auxOwner = Any()
        val fifthOwner = Any()
        val overlappingOwner = Any()

        assertTrue(
            shared.registerOrUpdateCapsule(
                owner = miniOwner,
                rectLeft = 42f,
                rectTop = 42f,
                rectWidth = 649f,
                rectHeight = 83f,
                c0 = 41.5f,
                c1 = 41.5f,
                c2 = 41.5f,
                c3 = 41.5f,
                refrH = 22.5f,
                refrAmtSigned = -45f,
                depthEffect = 1f,
                applyVibrancy = 1f,
            ),
        )
        assertTrue(
            shared.registerOrUpdateCapsule(
                owner = tabOwner,
                rectLeft = 42f,
                rectTop = 138f,
                rectWidth = 535f,
                rectHeight = 102f,
                c0 = 51f,
                c1 = 51f,
                c2 = 51f,
                c3 = 51f,
                refrH = 22.5f,
                refrAmtSigned = -45f,
                depthEffect = 1f,
                applyVibrancy = 1f,
            ),
        )
        assertTrue(
            shared.registerOrUpdateCapsule(
                owner = searchOwner,
                rectLeft = 592f,
                rectTop = 138f,
                rectWidth = 102f,
                rectHeight = 102f,
                c0 = 51f,
                c1 = 51f,
                c2 = 51f,
                c3 = 51f,
                refrH = 22.5f,
                refrAmtSigned = -45f,
                depthEffect = 1f,
                applyVibrancy = 1f,
            ),
        )
        assertEquals("Initial 3 distinct capsules should notify 3 times", 3, changeNotifications)

        // Re-registering identical steady-scroll geometry must NOT trigger effect re-bake
        assertTrue(
            shared.registerOrUpdateCapsule(
                owner = miniOwner,
                rectLeft = 42f,
                rectTop = 42f,
                rectWidth = 649f,
                rectHeight = 83f,
                c0 = 41.5f,
                c1 = 41.5f,
                c2 = 41.5f,
                c3 = 41.5f,
                refrH = 22.5f,
                refrAmtSigned = -45f,
                depthEffect = 1f,
                applyVibrancy = 1f,
            ),
        )
        assertEquals("Unchanged geometry must not fire redundant onSlotsChanged", 3, changeNotifications)

        // Overlapping capsule rejected cleanly without disturbing existing slots
        assertFalse(
            shared.registerOrUpdateCapsule(
                owner = overlappingOwner,
                rectLeft = 100f,
                rectTop = 150f,
                rectWidth = 100f,
                rectHeight = 80f,
                c0 = 20f,
                c1 = 20f,
                c2 = 20f,
                c3 = 20f,
                refrH = 10f,
                refrAmtSigned = -20f,
                depthEffect = 1f,
                applyVibrancy = 1f,
            ),
        )

        // 4th disjoint slot fits, 5th exceeds MAX_SHARED_BACKDROP_CAPSULES and falls back
        assertTrue(
            shared.registerOrUpdateCapsule(
                owner = auxOwner,
                rectLeft = 710f,
                rectTop = 138f,
                rectWidth = 60f,
                rectHeight = 60f,
                c0 = 30f,
                c1 = 30f,
                c2 = 30f,
                c3 = 30f,
                refrH = 12f,
                refrAmtSigned = -24f,
                depthEffect = 1f,
                applyVibrancy = 1f,
            ),
        )
        assertFalse(
            shared.registerOrUpdateCapsule(
                owner = fifthOwner,
                rectLeft = 800f,
                rectTop = 138f,
                rectWidth = 60f,
                rectHeight = 60f,
                c0 = 30f,
                c1 = 30f,
                c2 = 30f,
                c3 = 30f,
                refrH = 12f,
                refrAmtSigned = -24f,
                depthEffect = 1f,
                applyVibrancy = 1f,
            ),
        )

        // Unregistering frees the slot cleanly
        shared.unregisterCapsule(auxOwner)
        assertTrue(
            shared.registerOrUpdateCapsule(
                owner = fifthOwner,
                rectLeft = 800f,
                rectTop = 138f,
                rectWidth = 60f,
                rectHeight = 60f,
                c0 = 30f,
                c1 = 30f,
                c2 = 30f,
                c3 = 30f,
                refrH = 12f,
                refrAmtSigned = -24f,
                depthEffect = 1f,
                applyVibrancy = 1f,
            ),
        )

        // Face recipe change on existing slot triggers exactly one onSlotsChanged rebake
        val countBeforeFaceUpdate = changeNotifications
        assertTrue(
            shared.registerOrUpdateCapsule(
                owner = miniOwner,
                rectLeft = 42f,
                rectTop = 42f,
                rectWidth = 649f,
                rectHeight = 83f,
                c0 = 41.5f,
                c1 = 41.5f,
                c2 = 41.5f,
                c3 = 41.5f,
                refrH = 22.5f,
                refrAmtSigned = -45f,
                depthEffect = 1f,
                applyVibrancy = 1f,
                faceRecipe = LiquidGlassFaceRecipe.DarkSmall,
            ),
        )
        assertEquals(countBeforeFaceUpdate + 1, changeNotifications)

        assertTrue(LIQUID_GLASS_MULTI_CAPSULE_REFRACTION_AGSL.contains("uniform float uCount;"))
        assertTrue(LIQUID_GLASS_MULTI_CAPSULE_REFRACTION_AGSL.contains("uniform float4 uRect3;"))
        assertTrue(LIQUID_GLASS_MULTI_CAPSULE_REFRACTION_AGSL.contains("uniform float4 uRadii3;"))
        assertTrue(LIQUID_GLASS_MULTI_CAPSULE_REFRACTION_AGSL.contains("uniform float4 uParams3;"))
        assertTrue(LIQUID_GLASS_MULTI_CAPSULE_REFRACTION_AGSL.contains("uniform float4 uOuter3;"))
        assertTrue(LIQUID_GLASS_MULTI_CAPSULE_REFRACTION_AGSL.contains("uniform float4 uFace3;"))
        assertTrue(LIQUID_GLASS_MULTI_CAPSULE_REFRACTION_AGSL.contains("uniform float4 uFaceFill3;"))
        assertTrue(LIQUID_GLASS_MULTI_CAPSULE_REFRACTION_AGSL.contains("half3(0.2126, 0.7152, 0.0722)"))
    }

    @Test
    fun `shouldRefreshSharedBackdropOnPreDraw skips Layer-1-only ticks while preserving Layer-0 scroll and draw updates`() {
        val t0 = 10_000_000_000L
        val activeUntil = t0 + LAYER0_SCROLL_ACTIVITY_GRACE_NS

        // New Layer-0 draw epoch always forces refresh even if grace window expired
        assertTrue(
            shouldRefreshSharedBackdropOnPreDraw(
                layer0DrawEpoch = 5L,
                lastBakedDrawEpoch = 4L,
                nowNs = activeUntil + 1_000_000_000L,
                layer0ActiveUntilNs = activeUntil,
            ),
        )

        // Active Layer-0 scroll/fling grace window refreshes every frame even without root draw epoch bump
        assertTrue(
            shouldRefreshSharedBackdropOnPreDraw(
                layer0DrawEpoch = 5L,
                lastBakedDrawEpoch = 5L,
                nowNs = t0 + 16_000_000L,
                layer0ActiveUntilNs = activeUntil,
            ),
        )
        assertTrue(
            shouldRefreshSharedBackdropOnPreDraw(
                layer0DrawEpoch = 5L,
                lastBakedDrawEpoch = 5L,
                nowNs = activeUntil,
                layer0ActiveUntilNs = activeUntil,
            ),
        )

        // Once Layer-0 is static past grace window, Layer-1-only ticks (marquee / buffering spinner)
        // must NOT re-bake the shared blurred strip
        assertFalse(
            shouldRefreshSharedBackdropOnPreDraw(
                layer0DrawEpoch = 5L,
                lastBakedDrawEpoch = 5L,
                nowNs = activeUntil + 1L,
                layer0ActiveUntilNs = activeUntil,
            ),
        )
        assertFalse(
            shouldRefreshSharedBackdropOnPreDraw(
                layer0DrawEpoch = 0L,
                lastBakedDrawEpoch = 0L,
                nowNs = t0,
                layer0ActiveUntilNs = 0L,
            ),
        )
    }

    @Test
    fun `liquidGlassSourceForSdk keeps FreezableLayerBackdropElement attached across enabled toggles without detaching pointer input`() {
        val enabledMod = Modifier.liquidGlassSourceForSdk(
            backdrop = null,
            enabled = true,
            sdkInt = 33,
        )
        val disabledMod = Modifier.liquidGlassSourceForSdk(
            backdrop = null,
            enabled = false,
            sdkInt = 33,
        )
        assertTrue(
            "API 33+ enabled liquidGlassSource must emit FreezableLayerBackdropElement",
            enabledMod is FreezableLayerBackdropElement,
        )
        assertTrue(
            "API 33+ disabled liquidGlassSource must keep FreezableLayerBackdropElement attached for in-place update",
            disabledMod is FreezableLayerBackdropElement,
        )
        assertEquals(enabledMod::class, disabledMod::class)

        // Direct element equality must reflect enabled changes so Compose calls update(node)
        val elOn = FreezableLayerBackdropElement(
            backdrop = null,
            enabled = true,
            freezeRecording = null,
            onDrawOverlay = null,
        )
        val elOff = FreezableLayerBackdropElement(
            backdrop = null,
            enabled = false,
            freezeRecording = null,
            onDrawOverlay = null,
        )
        assertFalse("Toggling enabled must produce non-equal elements so update(node) runs", elOn == elOff)

        // Pre-API 33 remains a pure no-op Modifier
        assertTrue(
            "Pre-API 33 liquidGlassSource must return unchanged Modifier",
            Modifier.liquidGlassSourceForSdk(backdrop = null, enabled = true, sdkInt = 32) === Modifier,
        )

        // Consumer sampling gate preserves exact disabled parity without detaching the node
        assertTrue(canSampleFreezableBackdrop(isSourceEnabled = true, hasRecorded = true, isReleased = false))
        assertFalse(canSampleFreezableBackdrop(isSourceEnabled = false, hasRecorded = true, isReleased = false))
        assertFalse(canSampleFreezableBackdrop(isSourceEnabled = true, hasRecorded = false, isReleased = false))
        assertFalse(canSampleFreezableBackdrop(isSourceEnabled = true, hasRecorded = true, isReleased = true))
    }

    @Test
    fun `resolveLiquidGlassBackdropGatePolicy keeps shadow, veil, and contour active when backdrop sampling is paused`() {
        val paused = resolveLiquidGlassBackdropGatePolicy(canSampleBackdrop = false)
        assertFalse("Paused gate must skip offscreen backdrop sampling & blur effects", paused.sampleBackdropAndEffects)
        assertTrue("Paused gate must keep exterior shadow active from Frame 0", paused.drawExteriorShadow)
        assertTrue("Paused gate must keep translucent glass veil active from Frame 0", paused.drawSurfaceVeil)
        assertTrue("Paused gate must keep dual-contrast front contour active from Frame 0", paused.drawFrontContour)

        val active = resolveLiquidGlassBackdropGatePolicy(canSampleBackdrop = true)
        assertTrue(active.sampleBackdropAndEffects)
        assertTrue(active.drawExteriorShadow)
        assertTrue(active.drawSurfaceVeil)
        assertTrue(active.drawFrontContour)
        assertTrue(
            "Policy lookup must return cached zero-allocation singleton instances",
            paused === resolveLiquidGlassBackdropGatePolicy(false) &&
                active === resolveLiquidGlassBackdropGatePolicy(true),
        )

        // Resting elevation shadow & outer contact stroke remain finite & calibrated across light/dark/large/NaN
        val lightShadow = resolveLiquidGlassElevationShadow(isDarkSurface = false, backdropDarkness = 0f)
        val lightOnDarkShadow = resolveLiquidGlassElevationShadow(isDarkSurface = false, backdropDarkness = 1f)
        val darkShadow = resolveLiquidGlassElevationShadow(isDarkSurface = true, backdropDarkness = 1f)
        val largeShadow = resolveLiquidGlassElevationShadow(isDarkSurface = true, isLargeSurface = true)
        val nanShadow = resolveLiquidGlassElevationShadow(isDarkSurface = false, backdropDarkness = Float.NaN)
        assertEquals(10f, lightShadow.radius.value, 1e-4f)
        assertEquals(0.055f, lightShadow.color.alpha, 0.005f)
        assertEquals(4.dp, lightShadow.offsetY)
        assertEquals(12f, lightOnDarkShadow.radius.value, 1e-4f)
        assertEquals(0.20f, lightOnDarkShadow.color.alpha, 0.005f)
        assertEquals(6.dp, lightOnDarkShadow.offsetY)
        assertEquals(8f, darkShadow.radius.value, 1e-4f)
        assertEquals(0.16f, darkShadow.color.alpha, 0.005f)
        assertEquals(8.dp, darkShadow.offsetY)
        assertEquals(24f, largeShadow.radius.value, 1e-4f)
        assertEquals(0.18f, largeShadow.color.alpha, 0.005f)
        assertEquals(8.dp, largeShadow.offsetY)
        assertEquals(lightShadow, nanShadow)

        val lightStroke = resolveLiquidGlassOuterContactStrokeColor(isDarkSurface = false, backdropDarkness = 0f)
        val darkStroke = resolveLiquidGlassOuterContactStrokeColor(isDarkSurface = true, backdropDarkness = 1f)
        assertEquals(0f, lightStroke.alpha, 1e-4f)
        assertEquals(0f, darkStroke.alpha, 1e-4f)
    }

    @Test
    fun `computeMorphVesselLensUniforms matches resting half-res capsule at lensWeight=1 and bypasses smoothly at 0`() {
        val miniRect = Rect(left = 48f, top = 2040f, right = 1032f, bottom = 2172f) // 984x132 @ 3x (44dp pill)
        val restingUniforms = computeMorphVesselLensUniforms(
            rect = miniRect,
            cornerRadiusPx = 66f,
            lensWeight = 1f,
            samplingScale = 0.5f,
            blurRadiusPx = 12f,
            refractionHeightPx = 36f,
            refractionAmountPx = 72f,
            depthEffect = true,
        )
        assertTrue(restingUniforms.active)
        assertEquals(miniRect.width * 0.5f, restingUniforms.uSizeX, 1e-4f)
        assertEquals(miniRect.height * 0.5f, restingUniforms.uSizeY, 1e-4f)
        assertEquals(-miniRect.left * 0.5f, restingUniforms.uOffsetX, 1e-4f)
        assertEquals(-miniRect.top * 0.5f, restingUniforms.uOffsetY, 1e-4f)
        assertEquals(33f, restingUniforms.cornerRadiusScaled, 1e-4f)
        assertTrue(restingUniforms.depthEffect)

        // Exact parity with computeSafeLiquidGlassEffects -> SharedBlurredBackdropNode scaled refraction
        val expectedSafe = computeSafeLiquidGlassEffects(
            widthPx = miniRect.width,
            heightPx = miniRect.height,
            blurRadiusPx = 12f,
            refractionHeightPx = 36f,
            refractionAmountPx = 72f,
            shapeSupportedForLens = true,
        )
        assertEquals(expectedSafe.refractionHeightPx * 0.5f, restingUniforms.refractionHeightScaled, 1e-4f)
        assertEquals(-expectedSafe.refractionAmountPx * 0.5f, restingUniforms.refractionAmountSignedScaled, 1e-4f)

        // Smooth dissolve across lensWeight 1 -> 0.005 (linear displacement down to near-zero before bypass)
        val midUniforms = computeMorphVesselLensUniforms(
            rect = miniRect,
            cornerRadiusPx = 66f,
            lensWeight = 0.5f,
            samplingScale = 0.5f,
            blurRadiusPx = 12f,
            refractionHeightPx = 36f,
            refractionAmountPx = 72f,
            depthEffect = true,
        )
        assertTrue(midUniforms.active)
        assertEquals(
            restingUniforms.refractionAmountSignedScaled * 0.5f,
            midUniforms.refractionAmountSignedScaled,
            1e-4f,
        )

        val tinyUniforms = computeMorphVesselLensUniforms(
            rect = miniRect,
            cornerRadiusPx = 66f,
            lensWeight = 0.005f,
            samplingScale = 0.5f,
            blurRadiusPx = 12f,
            refractionHeightPx = 36f,
            refractionAmountPx = 72f,
            depthEffect = true,
        )
        assertTrue("Small positive lensWeight above cutoff must still dissolve continuously", tinyUniforms.active)
        assertTrue(kotlin.math.abs(tinyUniforms.refractionAmountSignedScaled) < 0.25f)

        // Below MORPH_VESSEL_LENS_ACTIVE_MIN_WEIGHT (p >= 0.50f) or invalid inputs -> bypass lens layer cleanly
        for (weight in listOf(0f, MORPH_VESSEL_LENS_ACTIVE_MIN_WEIGHT, -0.1f, Float.NaN)) {
            val bypassed = computeMorphVesselLensUniforms(
                rect = miniRect,
                cornerRadiusPx = 66f,
                lensWeight = weight,
                samplingScale = 0.5f,
                blurRadiusPx = 12f,
                refractionHeightPx = 36f,
                refractionAmountPx = 72f,
                depthEffect = true,
            )
            assertFalse("Expected lens bypass for lensWeight=$weight", bypassed.active)
        }
    }

    @Test
    fun `shouldRebakeMorphVesselBlur skips rebake on pure spring frames and triggers on epoch, size, or recipe change`() {
        // Steady spring frame after initial bake -> 0 rebakes (0 per-frame Gaussian blurs)
        assertFalse(
            shouldRebakeMorphVesselBlur(
                hasBakedBlur = true,
                layerWidth = 540,
                layerHeight = 1181,
                lastLayerWidth = 540,
                lastLayerHeight = 1181,
                blurKey = 24,
                lastBlurKey = 24,
                applyVibrancy = true,
                lastApplyVibrancy = true,
                layer0DrawEpoch = 12L,
                lastBakedLayer0DrawEpoch = 12L,
            ),
        )
        // Initial mount always bakes
        assertTrue(
            shouldRebakeMorphVesselBlur(
                hasBakedBlur = false,
                layerWidth = 540,
                layerHeight = 1181,
                lastLayerWidth = 540,
                lastLayerHeight = 1181,
                blurKey = 24,
                lastBlurKey = 24,
                applyVibrancy = true,
                lastApplyVibrancy = true,
                layer0DrawEpoch = 12L,
                lastBakedLayer0DrawEpoch = 12L,
            ),
        )
        // Layer-0 draw epoch bump forces refresh
        assertTrue(
            shouldRebakeMorphVesselBlur(
                hasBakedBlur = true,
                layerWidth = 540,
                layerHeight = 1181,
                lastLayerWidth = 540,
                lastLayerHeight = 1181,
                blurKey = 24,
                lastBlurKey = 24,
                applyVibrancy = true,
                lastApplyVibrancy = true,
                layer0DrawEpoch = 13L,
                lastBakedLayer0DrawEpoch = 12L,
            ),
        )
        // Viewport resize, blur radius change, or vibrancy toggle forces refresh
        assertTrue(
            shouldRebakeMorphVesselBlur(
                hasBakedBlur = true,
                layerWidth = 720,
                layerHeight = 1181,
                lastLayerWidth = 540,
                lastLayerHeight = 1181,
                blurKey = 24,
                lastBlurKey = 24,
                applyVibrancy = true,
                lastApplyVibrancy = true,
                layer0DrawEpoch = 12L,
                lastBakedLayer0DrawEpoch = 12L,
            ),
        )
        assertTrue(
            shouldRebakeMorphVesselBlur(
                hasBakedBlur = true,
                layerWidth = 540,
                layerHeight = 1181,
                lastLayerWidth = 540,
                lastLayerHeight = 1181,
                blurKey = 30,
                lastBlurKey = 24,
                applyVibrancy = true,
                lastApplyVibrancy = true,
                layer0DrawEpoch = 12L,
                lastBakedLayer0DrawEpoch = 12L,
            ),
        )
        assertTrue(
            shouldRebakeMorphVesselBlur(
                hasBakedBlur = true,
                layerWidth = 540,
                layerHeight = 1181,
                lastLayerWidth = 540,
                lastLayerHeight = 1181,
                blurKey = 24,
                lastBlurKey = 24,
                applyVibrancy = false,
                lastApplyVibrancy = true,
                layer0DrawEpoch = 12L,
                lastBakedLayer0DrawEpoch = 12L,
            ),
        )
        assertTrue(
            shouldRebakeMorphVesselBlur(
                hasBakedBlur = true,
                layerWidth = 540,
                layerHeight = 1181,
                lastLayerWidth = 540,
                lastLayerHeight = 1181,
                blurKey = 24,
                lastBlurKey = 24,
                applyVibrancy = true,
                lastApplyVibrancy = true,
                layer0DrawEpoch = 12L,
                lastBakedLayer0DrawEpoch = 12L,
                faceRecipeKey = LiquidGlassFaceRecipe.DarkSmall.quantizedHashKey(),
                lastFaceRecipeKey = LiquidGlassFaceRecipe.LightRegular.quantizedHashKey(),
            ),
        )
    }

    @Test
    fun `computeFeatheredGlassVeilEffectiveAlphas matches two-pass SrcOver stacking exactly`() {
        for (alpha in listOf(0f, 0.24f, 0.36f, 0.42f, 0.58f, 0.75f, 1f)) {
            val (edgeAlpha, effectiveBodyAlpha) = computeFeatheredGlassVeilEffectiveAlphas(
                tintAlpha = alpha,
                edgeRimFraction = 0.64f,
            )
            val expectedEdge = alpha * 0.64f
            val expectedDelta = alpha - expectedEdge
            val expectedBody = expectedEdge + expectedDelta * (1f - expectedEdge)
            assertEquals(expectedEdge, edgeAlpha, 1e-6f)
            assertEquals(expectedBody, effectiveBodyAlpha, 1e-6f)
        }
        // Light-mode resting MiniPlayer 0.42f alpha yields exact 0.37936f effective body alpha (not 0.42f!)
        val (edge42, body42) = computeFeatheredGlassVeilEffectiveAlphas(0.42f)
        assertEquals(0.2688f, edge42, 1e-4f)
        assertEquals(0.37936f, body42, 1e-4f)

        // NaN guard
        val (nanEdge, nanBody) = computeFeatheredGlassVeilEffectiveAlphas(Float.NaN)
        assertEquals(0f, nanEdge, 1e-6f)
        assertEquals(0f, nanBody, 1e-6f)
    }

    @Test
    fun `SharedBlurredBackdrop preserves slots while strip is paused and forces one pre-draw commit on dynamic slot change past idle grace`() {
        val t0 = 20_000_000_000L
        assertEquals(140_000_000L, LAYER0_DRAW_ACTIVITY_GRACE_NS)
        assertEquals(450_000_000L, LAYER0_SCROLL_ACTIVITY_GRACE_NS)
        val activeUntil = t0 + LAYER0_DRAW_ACTIVITY_GRACE_NS

        // Past the 140ms grace window with no epoch bump, pendingSlotRebake = true MUST still trigger
        // one clean pre-draw commit so dynamically registered capsules never stall transparent on API 37.
        assertTrue(
            shouldRefreshSharedBackdropOnPreDraw(
                layer0DrawEpoch = 9L,
                lastBakedDrawEpoch = 9L,
                nowNs = activeUntil + 500_000_000L,
                layer0ActiveUntilNs = activeUntil,
                pendingSlotRebake = true,
            ),
        )
        // Once pendingSlotRebake clears to false, idle pre-draw returns false (preserving 0Hz idle)
        assertFalse(
            shouldRefreshSharedBackdropOnPreDraw(
                layer0DrawEpoch = 9L,
                lastBakedDrawEpoch = 9L,
                nowNs = activeUntil + 500_000_000L,
                layer0ActiveUntilNs = activeUntil,
                pendingSlotRebake = false,
            ),
        )

        // Unregister only while both Layer 0 and shared strip are actively recording
        assertTrue(
            shouldUnregisterCapsuleFromSharedStrip(
                registeredInSharedStrip = false,
                isSourceEnabled = true,
                hasStripRecorded = true,
            ),
        )
        assertFalse(
            shouldUnregisterCapsuleFromSharedStrip(
                registeredInSharedStrip = true,
                isSourceEnabled = true,
                hasStripRecorded = true,
            ),
        )
        // Temporarily paused strip (e.g. expanded Now Playing p >= 0.58f) must preserve registered slots
        assertFalse(
            shouldUnregisterCapsuleFromSharedStrip(
                registeredInSharedStrip = false,
                isSourceEnabled = true,
                hasStripRecorded = false,
            ),
        )
        assertFalse(
            shouldUnregisterCapsuleFromSharedStrip(
                registeredInSharedStrip = false,
                isSourceEnabled = false,
                hasStripRecorded = true,
            ),
        )
    }

    @Test
    fun `FreezableLayerBackdrop keeps recorded frame sampleable while frozen and blocks when unrecorded or released`() {
        // Frozen + recorded + not released -> skips re-record AND stays sampleable (0-snap drag/close/push)
        assertTrue(shouldSkipBackdropRecord(isFrozen = true, hasRecorded = true, isReleased = false))
        assertTrue(canSampleFreezableBackdrop(isSourceEnabled = true, hasRecorded = true, isReleased = false))

        // Frozen BEFORE first frame recorded -> MUST record 1 warmup frame first, cannot sample yet
        assertFalse(shouldSkipBackdropRecord(isFrozen = true, hasRecorded = false, isReleased = false))
        assertFalse(canSampleFreezableBackdrop(isSourceEnabled = true, hasRecorded = false, isReleased = false))

        // Released graphics layer -> neither skips nor samples
        assertFalse(shouldSkipBackdropRecord(isFrozen = true, hasRecorded = true, isReleased = true))
        assertFalse(canSampleFreezableBackdrop(isSourceEnabled = true, hasRecorded = true, isReleased = true))

        // Explicitly disabled source -> cannot sample
        assertFalse(canSampleFreezableBackdrop(isSourceEnabled = false, hasRecorded = true, isReleased = false))
    }

    @Test
    fun `LiquidGlassSurface and LiquidGlassButton keep theme polarity and continuously adapt contour rim over dark covers`() {
        val tuning = LiquidPressHighlightTuning.Default

        // Surface light weight strictly follows theme polarity (never flips Light <-> Dark on backdrop)
        assertEquals(0f, resolveLiquidGlassSurfaceLightWeight(isDarkSurface = true, faceDarkFraction = 0f), 1e-5f)
        assertEquals(1f, resolveLiquidGlassSurfaceLightWeight(isDarkSurface = false, faceDarkFraction = 1f), 1e-5f)
        assertEquals(1f, resolveLiquidGlassSurfaceLightWeight(isDarkSurface = false, faceDarkFraction = 0.5f), 1e-5f)
        assertEquals(0f, resolveLiquidGlassSurfaceLightWeight(isDarkSurface = true, faceDarkFraction = null), 1e-5f)
        assertEquals(1f, resolveLiquidGlassSurfaceLightWeight(isDarkSurface = false, faceDarkFraction = Float.NaN), 1e-5f)

        // Button light weight keeps CLEAR strictly aligned to theme polarity
        assertEquals(
            1f,
            resolveLiquidGlassButtonLightSurfaceWeight(LiquidGlassStyle.CLEAR, envIsDark = false, faceDarkFraction = 1f),
            1e-5f,
        )
        assertEquals(
            0f,
            resolveLiquidGlassButtonLightSurfaceWeight(LiquidGlassStyle.CLEAR, envIsDark = true, faceDarkFraction = 0f),
            1e-5f,
        )
        assertEquals(
            1f,
            resolveLiquidGlassButtonLightSurfaceWeight(LiquidGlassStyle.PROMINENT_LIGHT, envIsDark = true, faceDarkFraction = 1f),
            1e-5f,
        )
        assertEquals(
            0f,
            resolveLiquidGlassButtonLightSurfaceWeight(LiquidGlassStyle.ON_ARTWORK, envIsDark = false, faceDarkFraction = 0f),
            1e-5f,
        )

        // In Light mode, contour transitions smoothly from whisper-soft hairline on pure white
        // (darkStrokeAlpha <= 0.05) to zero dark stroke + crisp bright white inner specular border on dark covers.
        val lightOnWhite = resolveDualContrastGlassContourParams(
            lightSurfaceWeight = 1f,
            edgeBoost = 0f,
            tuning = tuning,
            backdropDarkness = 0f,
        )
        val lightOnDark = resolveDualContrastGlassContourParams(
            lightSurfaceWeight = 1f,
            edgeBoost = 0f,
            tuning = tuning,
            backdropDarkness = 1f,
        )
        assertTrue("Light-on-white dark stroke must stay whisper-soft (<= 0.05)", lightOnWhite.darkStrokeAlpha <= 0.05f)
        assertEquals(0f, lightOnDark.darkStrokeAlpha, 1e-5f)
        assertTrue("Light-on-dark boosts white inner specular rim", lightOnDark.topWhiteAlpha > lightOnWhite.topWhiteAlpha * 2f)
        assertTrue("Light-on-dark boosts bottom reflected rim", lightOnDark.bottomWhiteAlpha > lightOnWhite.bottomWhiteAlpha * 2f)
        assertTrue("Light-on-dark widens specular stroke cleanly", lightOnDark.specularStrokeBaseDp > lightOnWhite.specularStrokeBaseDp)

        // Dark mode contour remains completely invariant to backdropDarkness
        val darkOnDark = resolveDualContrastGlassContourParams(
            lightSurfaceWeight = 0f,
            edgeBoost = 0f,
            tuning = tuning,
            backdropDarkness = 1f,
        )
        val darkOnWhite = resolveDualContrastGlassContourParams(
            lightSurfaceWeight = 0f,
            edgeBoost = 0f,
            tuning = tuning,
            backdropDarkness = 0f,
        )
        assertEquals(darkOnDark, darkOnWhite)

        // Monotonic, jump-free Light-mode contour & button highlight sweep across backdropDarkness in [0f, 1f]
        var prevContour = lightOnWhite
        var prevHighlight = resolveLiquidGlassButtonHighlightParams(
            lightSurfaceWeight = 1f,
            pressBoost = 0f,
            tuning = tuning,
            backdropDarkness = 0f,
        )
        for (step in 1..100) {
            val darkFraction = step / 100f
            val contour = resolveDualContrastGlassContourParams(
                lightSurfaceWeight = 1f,
                edgeBoost = 0f,
                tuning = tuning,
                backdropDarkness = darkFraction,
            )
            val highlight = resolveLiquidGlassButtonHighlightParams(
                lightSurfaceWeight = 1f,
                pressBoost = 0f,
                tuning = tuning,
                backdropDarkness = darkFraction,
            )

            assertTrue(contour.darkStrokeAlpha <= prevContour.darkStrokeAlpha + 1e-5f)
            assertTrue(contour.topWhiteAlpha >= prevContour.topWhiteAlpha - 1e-5f)
            assertTrue(contour.bottomWhiteAlpha >= prevContour.bottomWhiteAlpha - 1e-5f)
            assertTrue(highlight.alpha >= prevHighlight.alpha - 1e-5f)
            assertTrue(highlight.colorAlpha >= prevHighlight.colorAlpha - 1e-5f)
            assertTrue(abs(contour.topWhiteAlpha - prevContour.topWhiteAlpha) < 0.01f)
            assertTrue(abs(highlight.alpha - prevHighlight.alpha) < 0.01f)

            prevContour = contour
            prevHighlight = highlight
        }
    }

    @Test
    fun `applyInverseLayerTransform inverts only linear scale and rotation at top-left without doubling translation or pivot`() {
        val ops = mutableListOf<String>()
        val recordingTransform = object : DrawTransform {
            override val size: Size = Size(300f, 500f)
            override fun inset(left: Float, top: Float, right: Float, bottom: Float) {}
            override fun clipRect(left: Float, top: Float, right: Float, bottom: Float, clipOp: ClipOp) {}
            override fun clipPath(path: Path, clipOp: ClipOp) {}
            override fun translate(left: Float, top: Float) {
                ops += "translate($left,$top)"
            }
            override fun rotate(degrees: Float, pivot: Offset) {
                ops += "rotate($degrees,${pivot.x},${pivot.y})"
            }
            override fun scale(scaleX: Float, scaleY: Float, pivot: Offset) {
                ops += "scale($scaleX,$scaleY,${pivot.x},${pivot.y})"
            }
            override fun transform(matrix: Matrix) {
                ops += "matrix"
            }
        }
        val scope = BackdropInverseLayerScope()
        applyInverseLayerTransform(
            drawTransform = recordingTransform,
            scope = scope,
            density = Density(3f),
            layerBlock = {
                translationX = 64f
                translationY = -120f
                scaleX = 0.5f
                scaleY = 0.25f
                rotationZ = 15f
                transformOrigin = TransformOrigin(0.5f, 0.5f)
            },
        )
        assertEquals(
            listOf("scale(2.0,4.0,0.0,0.0)", "rotate(-15.0,0.0,0.0)"),
            ops,
        )

        // Translation-only layerBlock needs zero extra inverse ops because localPositionOf already reflects translation.
        ops.clear()
        scope.reset()
        applyInverseLayerTransform(
            drawTransform = recordingTransform,
            scope = scope,
            density = Density(3f),
            layerBlock = {
                translationX = 180f
                translationY = 48f
            },
        )
        assertTrue("Translation-only layerBlock must emit zero extra inverse ops", ops.isEmpty())
    }

    @Test
    fun `resolveBackdropRecordHeightPx caps top-band recording height safely without single-pass mismatch`() {
        assertEquals(3120, resolveBackdropRecordHeightPx(fullHeightPx = 3120, maxRecordHeightPx = null))
        assertEquals(3120, resolveBackdropRecordHeightPx(fullHeightPx = 3120, maxRecordHeightPx = 0))
        assertEquals(3120, resolveBackdropRecordHeightPx(fullHeightPx = 3120, maxRecordHeightPx = -10))
        assertEquals(3120, resolveBackdropRecordHeightPx(fullHeightPx = 3120, maxRecordHeightPx = 4000))
        assertEquals(420, resolveBackdropRecordHeightPx(fullHeightPx = 3120, maxRecordHeightPx = 420))
        assertEquals(0, resolveBackdropRecordHeightPx(fullHeightPx = 0, maxRecordHeightPx = 420))

        // Height-capped sources render full content on screen and record only the clipped top band
        assertFalse(
            shouldUseSinglePassBackdropRecord(
                isFrozen = false,
                hasOverlay = false,
                isReleased = false,
                isHeightCapped = true,
            ),
        )
        assertTrue(
            shouldUseSinglePassBackdropRecord(
                isFrozen = false,
                hasOverlay = false,
                isReleased = false,
                isHeightCapped = false,
            ),
        )
    }

    @Test
    fun `glass face AGSL shaders premultiply output RGB by raw sampled alpha`() {
        assertTrue(
            "Planar face shader must premultiply RGB by sampled.a (not clamped divisor a)",
            LIQUID_GLASS_PLANAR_FACE_AGSL.contains("return half4(c * sampled.a, sampled.a);"),
        )
        assertFalse(
            "Planar face shader must not premultiply by clamped a (violates premul when alpha == 0)",
            LIQUID_GLASS_PLANAR_FACE_AGSL.contains("return half4(c * a, sampled.a);"),
        )
        assertTrue(
            "Rounded refraction face helper must premultiply RGB by sampled.a",
            LIQUID_GLASS_ROUNDED_REFRACTION_AGSL.contains("return half4(c * sampled.a, sampled.a);"),
        )
        assertFalse(
            "Rounded refraction face helper must not premultiply by clamped a",
            LIQUID_GLASS_ROUNDED_REFRACTION_AGSL.contains("return half4(c * a, sampled.a);"),
        )
    }

    @Test
    fun `dark small glass faces keep highlight luma under calibrated ceilings`() {
        assertTrue(
            "DarkSmall highlight luma must stay <= 0.45 (got ${evaluateLiquidGlassFaceLuma(1f, LiquidGlassFaceRecipe.DarkSmall)})",
            evaluateLiquidGlassFaceLuma(1f, LiquidGlassFaceRecipe.DarkSmall) <= 0.45f,
        )
        assertTrue(
            "OledDarkSmall highlight luma must stay <= 0.38",
            evaluateLiquidGlassFaceLuma(1f, LiquidGlassFaceRecipe.OledDarkSmall) <= 0.38f,
        )
        assertTrue(
            "DarkSmallTinted highlight luma must stay <= 0.28",
            evaluateLiquidGlassFaceLuma(1f, LiquidGlassFaceRecipe.DarkSmallTinted) <= 0.28f,
        )
        assertTrue(
            "OledDarkSmallTinted highlight luma must stay <= 0.24",
            evaluateLiquidGlassFaceLuma(1f, LiquidGlassFaceRecipe.OledDarkSmallTinted) <= 0.24f,
        )
    }

    @Test
    fun `resolveLiquidGlassTuning keeps Tinted denser than Clear and clamps blur strength within the hard ceiling`() {
        val tinted = resolveLiquidGlassTuning(tier = LiquidGlassTier.BALANCED_HAZE, blurStrength = 1f)
        val clear = resolveLiquidGlassTuning(tier = LiquidGlassTier.ULTRA_LIQUID_GLASS, blurStrength = 1f)

        assertEquals(14f, tinted.optics.dockCapsule.blurRadius.value, 1e-4f)
        assertEquals(6f, clear.optics.dockCapsule.blurRadius.value, 1e-4f)
        assertTrue(
            "Tinted style must frost more than Clear across capsule and panel roles",
            tinted.optics.dockCapsule.blurRadius > clear.optics.dockCapsule.blurRadius &&
                tinted.optics.contextMenuPanel.blurRadius > clear.optics.contextMenuPanel.blurRadius &&
                tinted.optics.onArtworkButton.blurRadius > clear.optics.onArtworkButton.blurRadius,
        )

        val sharp = resolveLiquidGlassTuning(tier = LiquidGlassTier.BALANCED_HAZE, blurStrength = 0f)
        assertEquals(0f, sharp.optics.surfaceDefault.blurRadius.value, 1e-4f)
        assertEquals(0f, sharp.optics.dockCapsule.blurRadius.value, 1e-4f)

        val doubled = resolveLiquidGlassTuning(tier = LiquidGlassTier.BALANCED_HAZE, blurStrength = 2f)
        assertEquals(28f, doubled.optics.dockCapsule.blurRadius.value, 1e-4f)
        listOf(
            doubled.optics.surfaceDefault,
            doubled.optics.buttonDefault,
            doubled.optics.circleButtonDefault,
            doubled.optics.onArtworkButton,
            doubled.optics.dockCapsule,
            doubled.optics.miniPlayerCapsule,
            doubled.optics.contextMenuPanel,
            doubled.optics.pinnedTopBar,
        ).forEach { spec ->
            assertTrue(
                "Resolved blur ${spec.blurRadius} must never exceed $MAX_EFFECTIVE_GLASS_BLUR_DP",
                spec.blurRadius <= MAX_EFFECTIVE_GLASS_BLUR_DP,
            )
            assertTrue("Resolved blur must stay non-negative", spec.blurRadius.value >= 0f)
        }

        // Out-of-range and non-finite strengths fall back to the safe bounds/defaults.
        val clampedHigh = resolveLiquidGlassTuning(tier = LiquidGlassTier.BALANCED_HAZE, blurStrength = 99f)
        assertEquals(doubled.optics.dockCapsule.blurRadius, clampedHigh.optics.dockCapsule.blurRadius)
        val nan = resolveLiquidGlassTuning(tier = LiquidGlassTier.BALANCED_HAZE, blurStrength = Float.NaN)
        assertEquals(tinted, nan)
    }

    @Test
    fun `resolveEdgeClearBlurBand maps 44dp 56dp and 254dp surfaces to calibrated clear rims`() {
        val density = 3f
        val mini = resolveEdgeClearBlurBand(minDimensionPx = 44f * density, density = density)
        assertEquals(1.98f * density, mini.clearRimPx, 1e-3f)
        assertEquals(11f * density, mini.fadeEndPx, 1e-3f)

        val tab = resolveEdgeClearBlurBand(minDimensionPx = 56f * density, density = density)
        assertEquals(2.0f * density, tab.clearRimPx, 1e-3f)
        assertEquals(14f * density, tab.fadeEndPx, 1e-3f)

        val panel = resolveEdgeClearBlurBand(minDimensionPx = 254f * density, density = density)
        assertEquals(2.0f * density, panel.clearRimPx, 1e-3f)
        assertEquals(22f * density, panel.fadeEndPx, 1e-3f)

        // Invalid or tiny dimensions collapse to the calibrated dp floor without NaN propagation.
        val floor = resolveEdgeClearBlurBand(minDimensionPx = 0f, density = Float.NaN)
        assertEquals(1.25f, floor.clearRimPx, 1e-4f)
        assertEquals(8f, floor.fadeEndPx, 1e-4f)
        assertTrue(panel.fadeEndPx >= panel.clearRimPx + 2f)

        val degenerateDensity = resolveEdgeClearBlurBand(minDimensionPx = 44f, density = 0f)
        assertEquals(1.98f, degenerateDensity.clearRimPx, 1e-4f)
        assertEquals(11f, degenerateDensity.fadeEndPx, 1e-4f)
    }

    @Test
    fun `computePyramidBlurWeights partitions fade range into non-overlapping unit-sum levels`() {
        assertEquals(0.28f, PYRAMID_MID_BLUR_RATIO, 1e-6f)

        val samples = 200
        for (i in 0 until samples) {
            val fade = i / (samples - 1).toFloat()
            val weights = computePyramidBlurWeights(fade)
            assertTrue("w0 must stay non-negative", weights.w0 >= 0f)
            assertTrue("w1 must stay non-negative", weights.w1 >= 0f)
            assertTrue("w2 must stay non-negative", weights.w2 >= 0f)
            assertEquals("Pyramid weights must sum to 1 at fade=$fade", 1f, weights.w0 + weights.w1 + weights.w2, 1e-5f)
            assertEquals(
                "Level 0 and level 2 weights must never overlap at fade=$fade",
                0f,
                weights.w0 * weights.w2,
                0f,
            )
        }

        val clear = computePyramidBlurWeights(0f)
        assertEquals(1f, clear.w0, 1e-6f)
        assertEquals(0f, clear.w1, 1e-6f)
        assertEquals(0f, clear.w2, 1e-6f)

        val quarter = computePyramidBlurWeights(0.25f)
        assertEquals(0.5f, quarter.w0, 1e-6f)
        assertEquals(0.5f, quarter.w1, 1e-6f)
        assertEquals(0f, quarter.w2, 1e-6f)

        val middle = computePyramidBlurWeights(0.5f)
        assertEquals(0f, middle.w0, 1e-6f)
        assertEquals(1f, middle.w1, 1e-6f)
        assertEquals(0f, middle.w2, 1e-6f)

        val threeQuarter = computePyramidBlurWeights(0.75f)
        assertEquals(0f, threeQuarter.w0, 1e-6f)
        assertEquals(0.5f, threeQuarter.w1, 1e-6f)
        assertEquals(0.5f, threeQuarter.w2, 1e-6f)

        val blurred = computePyramidBlurWeights(1f)
        assertEquals(0f, blurred.w0, 1e-6f)
        assertEquals(0f, blurred.w1, 1e-6f)
        assertEquals(1f, blurred.w2, 1e-6f)

        // Out-of-range and non-finite fades collapse to the clear level without NaN propagation.
        assertEquals(clear, computePyramidBlurWeights(-1f))
        assertEquals(clear, computePyramidBlurWeights(Float.NaN))
        assertEquals(clear, computePyramidBlurWeights(Float.NEGATIVE_INFINITY))
        assertEquals(blurred, computePyramidBlurWeights(2f))
        assertEquals(clear, computePyramidBlurWeights(Float.POSITIVE_INFINITY))
    }

    @Test
    fun `resolvePyramidMidBlurPx keeps a floor above zero and scales the full blur`() {
        assertEquals(0f, resolvePyramidMidBlurPx(0f), 0f)
        assertEquals(0f, resolvePyramidMidBlurPx(0.05f), 0f)
        assertEquals(0f, resolvePyramidMidBlurPx(-4f), 0f)
        assertEquals(0f, resolvePyramidMidBlurPx(Float.NaN), 0f)
        assertEquals(0f, resolvePyramidMidBlurPx(Float.NEGATIVE_INFINITY), 0f)
        assertEquals(0.5f, resolvePyramidMidBlurPx(0.06f), 1e-5f)
        assertEquals(24f * PYRAMID_MID_BLUR_RATIO, resolvePyramidMidBlurPx(24f), 1e-4f)
        assertEquals(100f * PYRAMID_MID_BLUR_RATIO, resolvePyramidMidBlurPx(100f), 1e-4f)
        assertEquals(0.5f, resolvePyramidMidBlurPx(0.5f), 1e-5f)
    }

    @Test
    fun `pyramid mask AGSL exposes edge fade uniforms and strict ES2 output`() {
        val src = LIQUID_GLASS_PYRAMID_MASK_AGSL
        listOf(
            "uniform shader content;",
            "uniform float2 uSize;",
            "uniform float2 uOffset;",
            "uniform float4 uCornerRadii;",
            "uniform float2 uLayerBounds;",
            "uniform float uEdgeClearPx;",
            "uniform float uEdgeFadeEndPx;",
            "uniform float uLevel;",
        ).forEach { uniform ->
            assertTrue("Pyramid mask AGSL must declare $uniform", src.contains(uniform))
        }
        assertTrue(src.contains("half4 main(float2 coord)"))
        assertTrue(src.contains("float sdRoundedRect(float2 p, float2 b, float r)"))
        assertTrue(src.contains("float d = max(0.0, -sd);"))
        assertTrue(src.contains("float fade = smoothstep(uEdgeClearPx, max(uEdgeFadeEndPx, uEdgeClearPx + 1.0), d);"))
        assertTrue(src.contains("float u01 = smoothstep(0.0, 0.5, fade);"))
        assertTrue(src.contains("float u12 = smoothstep(0.5, 1.0, fade);"))
        assertTrue(src.contains("if (w <= 0.0005)"))
        assertTrue(src.contains("return content.eval(clamp(coord, float2(0.0), uLayerBounds)) * half(w);"))
        assertFalse("Pyramid mask AGSL must not use vec2/3/4", Regex("""\bvec[234]\b""").containsMatchIn(src))
        assertFalse(
            "Pyramid mask AGSL must not declare helper functions with shader parameters",
            Regex("""\([^)]*\bshader\b[^)]*\)""").containsMatchIn(src),
        )
        assertFalse("Pyramid mask AGSL must not use illegal half literal suffixes", Regex("""\b\d+\.\d+h\b""").containsMatchIn(src))
        assertFalse(src.contains("0.0h"))
    }

    @Test
    fun `multi-capsule pyramid mask AGSL keeps constant ES2 loop and four capsule uniforms`() {
        val src = LIQUID_GLASS_MULTI_PYRAMID_MASK_AGSL
        listOf(
            "uniform shader content;",
            "uniform float uCount;",
            "uniform float2 uLayerBounds;",
            "uniform float uLevel;",
        ).forEach { uniform ->
            assertTrue("Multi pyramid mask AGSL must declare $uniform", src.contains(uniform))
        }
        (0..3).forEach { i ->
            assertTrue(src.contains("uniform float4 uRect$i;"))
            assertTrue(src.contains("uniform float4 uRadii$i;"))
            assertTrue(src.contains("uniform float2 uEdge$i;"))
        }
        assertTrue(src.contains("half4 main(float2 coord)"))
        assertTrue(src.contains("for (int i = 0; i < 4; i++)"))
        assertFalse(src.contains("i < uCount"))
        assertTrue(src.contains("if (float(i) < uCount)"))
        assertTrue(src.contains("maxFade = max(maxFade, smoothstep"))
        assertTrue(src.contains("float u01 = smoothstep(0.0, 0.5, maxFade);"))
        assertTrue(src.contains("float u12 = smoothstep(0.5, 1.0, maxFade);"))
        assertTrue(src.contains("if (w <= 0.0005)"))
        assertTrue(src.contains("return content.eval(clamp(coord, float2(0.0), uLayerBounds)) * half(w);"))
        assertFalse("Multi pyramid mask AGSL must not use vec2/3/4", Regex("""\bvec[234]\b""").containsMatchIn(src))
        assertFalse(
            "Multi pyramid mask AGSL must not declare helper functions with shader parameters",
            Regex("""\([^)]*\bshader\b[^)]*\)""").containsMatchIn(src),
        )
        assertFalse("Multi pyramid mask AGSL must not use illegal half literal suffixes", Regex("""\b\d+\.\d+h\b""").containsMatchIn(src))
        assertFalse(src.contains("0.0h"))
    }

    @Test
    fun `multi-capsule refraction face uses FP16 half3 low-alpha guard and preserve-hue soft-knee compression`() {
        val src = LIQUID_GLASS_MULTI_CAPSULE_REFRACTION_AGSL
        assertTrue(src.contains("if (sampled.a <= half(0.004))"))
        assertTrue(src.contains("half scale = half(1.0) / (half(1.0) + Y * fp.w * half(2.2));"))
        assertTrue(src.contains("half compressedY = Y * scale;"))
        assertFalse("Must avoid speculative 0/0 division", src.contains("compressedY / Y"))
        assertTrue(src.contains("half chromaDamp = clamp(half(1.0) - Y * fp.w * half(0.25), half(0.70), half(1.0));"))
        assertTrue(src.contains("return half4(c * sampled.a, sampled.a);"))
        assertTrue("Multi-capsule shader must skip dead corner triangles outside capsules", src.contains("if (sd > 4.0)"))
        assertFalse(src.contains("float gain = clamp(1.0 - Y * faceParams.w, 0.0, 1.0)"))

        listOf(LIQUID_GLASS_PLANAR_FACE_AGSL, LIQUID_GLASS_ROUNDED_REFRACTION_AGSL).forEach { faceSrc ->
            assertTrue(faceSrc.contains("half scale = half(1.0) / (half(1.0) + Y * fp.w * half(2.2));"))
            assertTrue(faceSrc.contains("half compressedY = Y * scale;"))
            assertFalse("Face shader must avoid speculative 0/0 division", faceSrc.contains("compressedY / Y"))
        }
        assertTrue(
            "Single-capsule refraction shader must reject pad pixels outside capsule bounds",
            LIQUID_GLASS_ROUNDED_REFRACTION_AGSL.contains("if (sd > 4.0)"),
        )
    }

    @Test
    fun `Two-Tier Hybrid pyramid blur scale, low-blur shared strip support, and G2 shapes stay calibrated`() {
        // Default optics preset is Clear (ULTRA_LIQUID_GLASS)
        assertEquals(LiquidOpticsPresets.ClearDefault, LiquidOpticsPresets.Default)

        // Two-Tier Hybrid blur layer scale: 0.5x at >= 8px (Clear 6dp = 22.5px & Tinted 14dp = 52.5px at 600dpi)
        assertEquals(0.5f, resolvePyramidBlurLayerScale(fullBlurPx = 22.5f), 1e-5f)
        assertEquals(0.5f, resolvePyramidBlurLayerScale(fullBlurPx = 52.5f), 1e-5f)
        assertEquals(0.5f, resolvePyramidBlurLayerScale(fullBlurPx = HALF_RES_BACKDROP_MIN_BLUR_PX), 1e-5f)
        assertEquals(1.0f, resolvePyramidBlurLayerScale(fullBlurPx = 7.9f), 1e-5f)
        assertEquals(1.0f, resolvePyramidBlurLayerScale(fullBlurPx = 0f), 1e-5f)
        assertEquals(1.0f, resolvePyramidBlurLayerScale(fullBlurPx = Float.NaN), 1e-5f)
        assertEquals(1.0f, resolvePyramidBlurLayerScale(fullBlurPx = 22.5f, chromaticAberration = true), 1e-5f)

        // Shared strip stays active for Clear mode even at low/zero blurStrength (no 3-layer fallback)
        assertTrue(
            canUseSharedBlurredBackdrop(
                sameSource = true,
                hasRecorded = true,
                isLayerReleased = false,
                requestedBlurPx = 6.75f,
                stripBlurPx = 6.75f,
                chromaticAberration = false,
                relLeft = 10f,
                relTop = 10f,
                relRight = 1080f,
                relBottom = 210f,
                stripWidth = 1320f,
                stripHeight = 390f,
                extraMarginPx = 67.5f,
            ),
        )
        assertTrue(
            canUseSharedBlurredBackdrop(
                sameSource = true,
                hasRecorded = true,
                isLayerReleased = false,
                requestedBlurPx = 0f,
                stripBlurPx = 0f,
                chromaticAberration = false,
                relLeft = 10f,
                relTop = 10f,
                relRight = 1080f,
                relBottom = 210f,
                stripWidth = 1320f,
                stripHeight = 390f,
                extraMarginPx = 67.5f,
            ),
        )
        assertFalse(
            canUseSharedBlurredBackdrop(
                sameSource = true,
                hasRecorded = true,
                isLayerReleased = false,
                requestedBlurPx = -1f,
                stripBlurPx = -1f,
                chromaticAberration = false,
                relLeft = 10f,
                relTop = 10f,
                relRight = 200f,
                relBottom = 200f,
                stripWidth = 1320f,
                stripHeight = 390f,
                extraMarginPx = 67.5f,
            ),
        )

        // Sequential SrcOver cumulative mid-weight mode (uLevel == 3) and AABB early-out guards
        assertTrue(LIQUID_GLASS_PYRAMID_MASK_AGSL.contains("if (uLevel >= 0.5 && (local.x < 0.0"))
        assertTrue(LIQUID_GLASS_MULTI_PYRAMID_MASK_AGSL.contains("if (maxFade <= 0.0005 && uLevel >= 0.5)"))

        // Standard Compose rounded shape classification (runs on JDK 17+)
        assertTrue(isHardwareRoundedShape(RoundedCornerShape(12.dp)))
        assertTrue(isHardwareRoundedShape(CircleShape))
        assertFalse(isHardwareRoundedShape(RectangleShape))
        assertTrue(isPillOrCircleShape(CircleShape))
        assertFalse(isPillOrCircleShape(RoundedCornerShape(12.dp)))
    }

    @Test
    fun `G2 ContinuousRoundedRectangle and ContinuousCapsule shapes integrate cleanly with lens, contour, and corner radii`() {
        // kyant0:capsule:2.1.3 ships classfile v65 (Java 21)
        val jvmMajor = System.getProperty("java.specification.version")
            ?.substringBefore('.')
            ?.toIntOrNull()
            ?: 0
        Assume.assumeTrue("Capsule 2.1.3 requires JVM 21+", jvmMajor >= 21)

        val g2Rect = ContinuousRoundedRectangle(16.dp)
        val g2Capsule = ContinuousCapsule
        assertTrue(isLiquidGlassLensSupportedShape(g2Rect))
        assertTrue(isLiquidGlassLensSupportedShape(g2Capsule))
        assertTrue(isHardwareRoundedShape(g2Rect))
        assertTrue(isHardwareRoundedShape(g2Capsule))

        // Only true CircleShape takes the circular drawRoundRect shortcut; G2 capsules stroke true G2 outline
        assertFalse(isPillOrCircleShape(g2Capsule))
        assertFalse(isPillOrCircleShape(g2Rect))

        // resolveCornerRadiiInto resolves G2 continuous shapes accurately
        val radii = FloatArray(4)
        resolveCornerRadiiInto(g2Rect, Size(300f, 120f), Density(3f), radii)
        assertEquals(48f, radii[0], 1e-3f)
        assertEquals(48f, radii[1], 1e-3f)
        assertEquals(48f, radii[2], 1e-3f)
        assertEquals(48f, radii[3], 1e-3f)

        resolveCornerRadiiInto(g2Capsule, Size(300f, 120f), Density(3f), radii)
        assertEquals(60f, radii[0], 1e-3f)
        assertEquals(60f, radii[1], 1e-3f)
        assertEquals(60f, radii[2], 1e-3f)
        assertEquals(60f, radii[3], 1e-3f)
    }
}
