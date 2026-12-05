package com.amplayer.navidrome.core.liquidglass.optics

import androidx.compose.foundation.shape.AbsoluteRoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.liquidglass.components.LIQUID_GLASS_STATIC_FALLBACK_MAX_ALPHA_DARK
import com.amplayer.navidrome.core.liquidglass.components.LIQUID_GLASS_STATIC_FALLBACK_MAX_ALPHA_LIGHT
import com.amplayer.navidrome.core.liquidglass.components.LiquidGlassStyle
import com.amplayer.navidrome.core.liquidglass.components.resolveDynamicButtonTints
import com.amplayer.navidrome.core.liquidglass.components.resolveLiquidGlassSurfaceAppearance
import com.amplayer.navidrome.core.liquidglass.components.resolveStaticFallbackButtonTints
import com.amplayer.navidrome.core.liquidglass.components.resolveStaticFallbackGlassMaxAlpha
import com.amplayer.navidrome.core.liquidglass.tokens.GlassSurfaceRole
import com.amplayer.navidrome.core.liquidglass.tokens.LiquidGlassPalette
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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

        // Translucent CLEAR button (e.g. dock search circle at 0.72f) caps to 0.36f light / 0.42f dark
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
        assertEquals(0.36f, lightFallback.primaryFill.alpha, 0.005f)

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
        assertEquals(0.42f, darkFallback.primaryFill.alpha, 0.005f)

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
        assertTrue("CLEAR fill stays translucent", clear.primaryFill.alpha in 0.36f..0.44f)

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
        assertTrue("Glass surface tint stays translucent", surfaceAppearance.tintColor.alpha in 0.32f..0.48f)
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
}
