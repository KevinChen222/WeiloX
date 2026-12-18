// Copyright 2026, mochi-compose contributors
// SPDX-License-Identifier: Apache-2.0

package ui.feice.mochi.effect.glass

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import ui.feice.mochi.basic.computeCoverTriggerSourceAlpha
import ui.feice.mochi.basic.computeDropletMetaballPanelAlpha
import ui.feice.mochi.basic.computeEffectiveMetaballSmoothPx
import ui.feice.mochi.basic.menu.morphClose
import ui.feice.mochi.effect.content.continuousBlurDownsample
import ui.feice.mochi.effect.glass.engine.GlassDampedSpring
import ui.feice.mochi.effect.glass.engine.GlassMergeBuffer
import ui.feice.mochi.effect.glass.engine.MOCHI_EXTERIOR_SHADOW_AGSL
import ui.feice.mochi.effect.glass.engine.MOCHI_GLASMIO_FACE_AGSL
import ui.feice.mochi.effect.glass.engine.MOCHI_LIVE_LENS_AGSL
import ui.feice.mochi.effect.glass.engine.MOCHI_PYRAMID_MASK_AGSL
import ui.feice.mochi.effect.glass.engine.MOCHI_PYRAMID_MID_BLUR_RATIO
import ui.feice.mochi.effect.glass.engine.computeLiveGlassRectFromTransform
import ui.feice.mochi.effect.glass.engine.computeMochiPyramidBlurWeights
import ui.feice.mochi.effect.glass.engine.computeScreenSpaceGlassRoi
import ui.feice.mochi.effect.glass.engine.outlineReach
import ui.feice.mochi.effect.glass.engine.resolveLiveGlassSamplingScale
import ui.feice.mochi.effect.glass.engine.resolveMochiEdgeClearBlurBand
import ui.feice.mochi.effect.glass.engine.resolveMochiPyramidMidBlurPx
import ui.feice.mochi.effect.glass.engine.resolveMochiSpecularRimAlphas
import ui.feice.mochi.effect.glass.engine.shouldRebakeScreenSpaceGlassBackdrop
import ui.feice.mochi.effect.glass.engine.shouldUseLiveScreenSpaceGlass
import ui.feice.mochi.effect.glass.engine.shouldUseLiveScreenSpaceVariableBlur
import ui.feice.mochi.theme.MochiGlass
import ui.feice.mochi.theme.MochiGlassStyle

class CleanRoomGlassEngineTest {
    @Test
    fun glassTuningDefaultsHaveNoChromaticAberrationAndNoPolling() {
        val defaults = MochiGlassTuning.Default
        assertFalse(defaults.chromaticAberration)
        assertFalse(defaults.allowAdaptiveLumaSampling)
        assertTrue(defaults.vibrancy)
        assertTrue(defaults.depthEffect)
        assertEquals(5.dp, defaults.regularBlurRadius)
        assertEquals(6.dp, defaults.thickBlurRadius)
        assertEquals(24.dp, defaults.shadowRadius)
        assertEquals(8.dp, defaults.shadowOffsetY)
        assertEquals(0f, defaults.highlightAngle, 1e-4f)
        assertEquals(0.04f, defaults.regularTintAlphaLight, 1e-4f)
        assertEquals(0.02f, defaults.regularTintAlphaDark, 1e-4f)
        assertEquals(0.16f, defaults.thickTintAlphaLight, 1e-4f)
        assertEquals(0.14f, defaults.thickTintAlphaDark, 1e-4f)
        assertEquals(0.64f, defaults.frostedTintAlphaLight, 1e-4f)
        assertEquals(0.54f, defaults.frostedTintAlphaDark, 1e-4f)
        assertEquals(1.20f, defaults.faceSaturationLight, 1e-4f)
        assertEquals(1.30f, defaults.faceSaturationDark, 1e-4f)
        assertEquals(0.40f, defaults.faceBlackLight, 1e-4f)
        assertEquals(0.125f, defaults.faceBlackDark, 1e-4f)
        assertEquals(1.03f, defaults.faceWhiteLight, 1e-4f)
        assertEquals(1.125f, defaults.faceWhiteDark, 1e-4f)
        assertEquals(0.20f, defaults.faceWhiteFillLight, 1e-4f)
        assertEquals(0.40f, defaults.faceLumaRollOffDarkRegular, 1e-4f)
        assertEquals(0.65f, defaults.faceLumaRollOffDarkThick, 1e-4f)
        assertFalse(Regex("""\([^)]*\bshader\b[^)]*\)""").containsMatchIn(MOCHI_GLASMIO_FACE_AGSL))
        assertFalse(Regex("""\b\d+\.\d+h\b""").containsMatchIn(MOCHI_GLASMIO_FACE_AGSL))
        assertTrue(MOCHI_GLASMIO_FACE_AGSL.contains("half4 main(float2 coord)"))
        assertTrue(MOCHI_GLASMIO_FACE_AGSL.contains("uniform float4 uFaceParams"))
        assertTrue(MOCHI_GLASMIO_FACE_AGSL.contains("uniform float4 uFaceFill"))
    }

    @Test
    fun dampedSpringConvergesToTarget() {
        val spring = GlassDampedSpring(omega = 18f, zeta = 0.78f, initial = 0f)
        spring.target = 100f
        repeat(150) {
            spring.step(1f / 120f)
        }
        assertEquals(100f, spring.x, 0.25f)
        assertTrue(spring.settled)
    }

    @Test
    fun glassGroupStatePlacesAndPopulatesMergeBuffer() {
        val state = MochiGlassGroupState()
        val a = state.item(cornerRadius = 16.dp, visible = true)
        val b = state.item(cornerRadius = null, visible = true)
        state.place(a, Offset(100f, 100f), Size(80f, 44f), snap = true)
        state.place(b, Offset(200f, 100f), Size(44f, 44f), snap = true)
        state.step(0.016f)

        val buf = GlassMergeBuffer()
        assertTrue(state.fillMerge(density = 3f, spacing = 24f, out = buf))
        assertEquals(1, buf.partnerCount)
        assertEquals(44f, state.stableRecipeSidePx() ?: 0f, 0.01f)
    }

    @Test
    fun outlineReachMatchesStyleHierarchy() {
        val frosted = MochiGlass(style = MochiGlassStyle.Frosted).outlineReach(dark = false)
        val regular = MochiGlass(style = MochiGlassStyle.Regular).outlineReach(dark = false)
        val thick = MochiGlass(style = MochiGlassStyle.Thick).outlineReach(dark = true)
        assertTrue(frosted <= regular)
        assertTrue(regular <= thick)
    }

    @Test
    fun scrollableContainerTraverseKeyResolvesUnderCompose111() {
        val clazz = Class.forName("androidx.compose.foundation.gestures.ScrollableContainerNode")
        val field = clazz.getField("TraverseKey")
        val key = field.get(null)
        assertNotNull("ScrollableContainerNode.TraverseKey must resolve in Compose 1.11.2", key)
    }

    @Test
    fun liveScreenSpaceGlassGateEnablesForLiveRectAndFrozenAnimatedSurfacesOnly() {
        assertTrue(
            "Explicit liveRect menus (MochiAnchoredMenuOverlay, DropdownOverlay, MochiPopover) must use live screen-space glass",
            shouldUseLiveScreenSpaceGlass(
                hasLiveRect = true,
                hasFreezeBackdrop = false,
                hasMerge = false,
                hasGlow = false,
                hasDynamicThickness = false,
                isTransformAnimated = false,
            ),
        )
        assertTrue(
            "Frozen transform-animated glass (MochiRadialMenu) must use live screen-space glass",
            shouldUseLiveScreenSpaceGlass(
                hasLiveRect = false,
                hasFreezeBackdrop = true,
                hasMerge = false,
                hasGlow = false,
                hasDynamicThickness = false,
                isTransformAnimated = true,
            ),
        )
        assertFalse(
            "Unfrozen non-liveRect glass stays on standard drawBackdrop",
            shouldUseLiveScreenSpaceGlass(false, false, false, false, false, true),
        )
        assertFalse(
            "Merged glass (MochiSheet / button groups) must not bypass merge renderer",
            shouldUseLiveScreenSpaceGlass(true, true, true, false, false, true),
        )
        assertFalse(
            "Interactive glowing glass must stay on interactive renderer",
            shouldUseLiveScreenSpaceGlass(true, true, false, true, false, true),
        )
        assertFalse(
            "Dynamic thickness glass must stay live",
            shouldUseLiveScreenSpaceGlass(true, true, false, false, true, true),
        )
        assertFalse(
            "Static non-animated glass without liveRect does not need screen-space ROI cache",
            shouldUseLiveScreenSpaceGlass(false, true, false, false, false, false),
        )
    }

    @Test
    fun liveScreenSpaceVariableBlurGateRoutesApi33PlusLiveBlurredGlassOnly() {
        assertFalse(
            "API 33+ live blurred glass with lens params must stay on uniform Stage-1 Gaussian " +
                "blur to avoid the pre-refraction blur valley discontinuity",
            shouldUseLiveScreenSpaceVariableBlur(
                sdkInt = 33,
                isApi33Plus = true,
                blurEnabled = true,
                scaledBlurPx = 15f,
                isFrosted = false,
                hasLensParams = true,
            ),
        )
        assertFalse(
            "Frosted glass keeps its static frosted bake",
            shouldUseLiveScreenSpaceVariableBlur(
                sdkInt = 33,
                isApi33Plus = true,
                blurEnabled = true,
                scaledBlurPx = 15f,
                isFrosted = true,
                hasLensParams = true,
            ),
        )
        assertFalse(
            "Zero blur must stay a clear interior with no variable blur",
            shouldUseLiveScreenSpaceVariableBlur(
                sdkInt = 33,
                isApi33Plus = true,
                blurEnabled = true,
                scaledBlurPx = 0f,
                isFrosted = false,
                hasLensParams = true,
            ),
        )
        assertFalse(
            "Sub-threshold blur (<= 0.5px) must not build a variable blur",
            shouldUseLiveScreenSpaceVariableBlur(
                sdkInt = 33,
                isApi33Plus = true,
                blurEnabled = true,
                scaledBlurPx = 0.5f,
                isFrosted = false,
                hasLensParams = true,
            ),
        )
        assertFalse(
            "Non-finite blur radius must not build a variable blur",
            shouldUseLiveScreenSpaceVariableBlur(
                sdkInt = 33,
                isApi33Plus = true,
                blurEnabled = true,
                scaledBlurPx = Float.NaN,
                isFrosted = false,
                hasLensParams = true,
            ),
        )
        assertFalse(
            "Glass without clamped lens params must stay on the static bake layer",
            shouldUseLiveScreenSpaceVariableBlur(
                sdkInt = 33,
                isApi33Plus = true,
                blurEnabled = true,
                scaledBlurPx = 15f,
                isFrosted = false,
                hasLensParams = false,
            ),
        )
        assertFalse(
            "Disabled global blur must stay on the static bake layer",
            shouldUseLiveScreenSpaceVariableBlur(
                sdkInt = 33,
                isApi33Plus = true,
                blurEnabled = false,
                scaledBlurPx = 15f,
                isFrosted = false,
                hasLensParams = true,
            ),
        )
        assertFalse(
            "API 31-32 lacks AGSL variable blur",
            shouldUseLiveScreenSpaceVariableBlur(
                sdkInt = 31,
                isApi33Plus = false,
                blurEnabled = true,
                scaledBlurPx = 15f,
                isFrosted = false,
                hasLensParams = true,
            ),
        )
        assertFalse(
            "API 31-32 lacks AGSL variable blur",
            shouldUseLiveScreenSpaceVariableBlur(
                sdkInt = 32,
                isApi33Plus = false,
                blurEnabled = true,
                scaledBlurPx = 15f,
                isFrosted = false,
                hasLensParams = true,
            ),
        )
    }

    @Test
    fun liveScreenSpaceGlassRoiSamplingRebakeAndShadersMeetGuards() {
        // Sampling scale: 0.5x for blur >= 8px without chromatic aberration, else 1.0x
        assertEquals(0.5f, resolveLiveGlassSamplingScale(blurPx = 18f, chromaticAberration = false), 1e-5f)
        assertEquals(0.5f, resolveLiveGlassSamplingScale(blurPx = 8f, chromaticAberration = false), 1e-5f)
        assertEquals(1.0f, resolveLiveGlassSamplingScale(blurPx = 6f, chromaticAberration = false), 1e-5f)
        assertEquals(1.0f, resolveLiveGlassSamplingScale(blurPx = 18f, chromaticAberration = true), 1e-5f)

        // Grow-only ROI clamping & reuse across morph + rubberband expansion
        val initialHint = Rect(600f, 120f, 1020f, 900f)
        val roi1 = computeScreenSpaceGlassRoi(
            liveRect = Rect(920f, 130f, 1010f, 220f),
            hintRect = initialHint,
            prevRoi = null,
            containerW = 1080f,
            containerH = 2400f,
            effectPadPx = 40f,
        )
        assertTrue(roi1.left >= 0f && roi1.top >= 0f && roi1.right <= 1080f && roi1.bottom <= 2400f)
        assertTrue(roi1.left <= 560f && roi1.top <= 80f && roi1.right >= 1060f && roi1.bottom >= 940f)

        // Moving inside ROI reuses exact same instance (zero reallocation)
        val roi2 = computeScreenSpaceGlassRoi(
            liveRect = Rect(620f, 150f, 1000f, 880f),
            hintRect = initialHint,
            prevRoi = roi1,
            containerW = 1080f,
            containerH = 2400f,
            effectPadPx = 40f,
        )
        assertSame("ROI must stay stable while liveRect remains enclosed", roi1, roi2)

        // Rubberband overshoot past initial sweep expands grow-only ROI cleanly
        val roi3 = computeScreenSpaceGlassRoi(
            liveRect = Rect(620f, 150f, 1000f, 1060f),
            hintRect = initialHint,
            prevRoi = roi2,
            containerW = 1080f,
            containerH = 2400f,
            effectPadPx = 40f,
        )
        assertTrue(roi3.left <= roi2.left && roi3.top <= roi2.top && roi3.right >= roi2.right)
        assertTrue("Expanded ROI must cover overshot bottom + pad", roi3.bottom >= 1100f)

        // Stage-1 rebake gate: never locks blank when epoch == 0L, zero mid-morph epoch re-blur, live settled refresh
        assertFalse(
            "Cold unrecorded backdrop (epoch=0) must never lock in a blank bake",
            shouldRebakeScreenSpaceGlassBackdrop(
                hasBaked = false,
                backdropEpoch = 0L,
                lastBakedEpoch = Long.MIN_VALUE,
                isActivelyMorphing = true,
                geometryOrStyleChanged = true,
            ),
        )
        assertTrue(
            "First valid recorded epoch must trigger initial bake",
            shouldRebakeScreenSpaceGlassBackdrop(
                hasBaked = false,
                backdropEpoch = 1L,
                lastBakedEpoch = Long.MIN_VALUE,
                isActivelyMorphing = true,
                geometryOrStyleChanged = true,
            ),
        )
        assertFalse(
            "Mid-morph epoch tick (Now Playing fluid bg) must not re-blur once ROI is baked",
            shouldRebakeScreenSpaceGlassBackdrop(
                hasBaked = true,
                backdropEpoch = 5L,
                lastBakedEpoch = 1L,
                isActivelyMorphing = true,
                geometryOrStyleChanged = false,
            ),
        )
        assertTrue(
            "Settled menu refreshes when live backdrop epoch advances",
            shouldRebakeScreenSpaceGlassBackdrop(
                hasBaked = true,
                backdropEpoch = 5L,
                lastBakedEpoch = 1L,
                isActivelyMorphing = false,
                geometryOrStyleChanged = false,
            ),
        )
        assertFalse(
            "Static settled screen stays at zero rebakes",
            shouldRebakeScreenSpaceGlassBackdrop(
                hasBaked = true,
                backdropEpoch = 5L,
                lastBakedEpoch = 5L,
                isActivelyMorphing = false,
                geometryOrStyleChanged = false,
            ),
        )

        // Centered transform rect derivation for radial menus
        val transformed = computeLiveGlassRectFromTransform(
            containerW = 400f,
            containerH = 400f,
            scaleX = 0.5f,
            scaleY = 0.5f,
            translationX = 20f,
            translationY = -10f,
        )
        assertEquals(Rect(120f, 90f, 320f, 290f), transformed)

        // AGSL syntax & UV clamp guards
        for (shader in listOf(MOCHI_LIVE_LENS_AGSL, MOCHI_EXTERIOR_SHADOW_AGSL)) {
            assertFalse(Regex("""\([^)]*\bshader\b[^)]*\)""").containsMatchIn(shader))
            assertFalse(Regex("""\b\d+\.\d+h\b""").containsMatchIn(shader))
            assertTrue(shader.contains("half4 main(float2 coord)"))
        }
        assertTrue(
            "Live lens shader must clamp UV sampling strictly inside ROI texture bounds",
            MOCHI_LIVE_LENS_AGSL.contains("clamp(sampleCoord, float2(0.5), uTexBounds)"),
        )
        assertTrue(
            "Live lens shader must early-exit dead ROI pixels outside the live rect",
            MOCHI_LIVE_LENS_AGSL.contains("if (sd > 4.0)"),
        )
        assertTrue(
            "Pyramid mask shader must early-exit padding pixels for blurred levels",
            MOCHI_PYRAMID_MASK_AGSL.contains("if (uLevel >= 0.5 && (local.x < 0.0"),
        )
    }

    @Test
    fun freezeBackdropSuppressesSettledRebakeButNeverSkipsInitialBake() {
        assertFalse(
            "Frozen backdrop must not rebake on advancing epoch once a valid ROI is baked",
            shouldRebakeScreenSpaceGlassBackdrop(
                hasBaked = true,
                backdropEpoch = 9L,
                lastBakedEpoch = 1L,
                isActivelyMorphing = false,
                geometryOrStyleChanged = false,
                freezeBackdrop = true,
            ),
        )
        assertTrue(
            "Frozen backdrop must still perform the initial bake",
            shouldRebakeScreenSpaceGlassBackdrop(
                hasBaked = false,
                backdropEpoch = 9L,
                lastBakedEpoch = Long.MIN_VALUE,
                isActivelyMorphing = false,
                geometryOrStyleChanged = false,
                freezeBackdrop = true,
            ),
        )
        assertTrue(
            "Unfrozen settled glass keeps refreshing when the live epoch advances",
            shouldRebakeScreenSpaceGlassBackdrop(
                hasBaked = true,
                backdropEpoch = 9L,
                lastBakedEpoch = 1L,
                isActivelyMorphing = false,
                geometryOrStyleChanged = false,
                freezeBackdrop = false,
            ),
        )
    }

    @Test
    fun dropletMetaballPanelAlphaDissolvesOnClose() {
        assertEquals(
            1f,
            computeDropletMetaballPanelAlpha(
                settled = 0f,
                absorbed = 0f,
                isClosing = true,
                closeFraction = 0.60f,
            ),
            1e-5f,
        )
        val mid = computeDropletMetaballPanelAlpha(
            settled = 0f,
            absorbed = 0f,
            isClosing = true,
            closeFraction = 0.67f,
        )
        assertTrue("Close midpoint must be partially transparent", mid > 0f && mid < 1f)
        var previous = computeDropletMetaballPanelAlpha(0f, 0f, true, closeFraction = 0.64f)
        for (closeFraction in listOf(0.66f, 0.68f, 0.70f)) {
            val alpha = computeDropletMetaballPanelAlpha(0f, 0f, true, closeFraction = closeFraction)
            assertTrue(
                "Panel alpha must decrease monotonically from closeFraction 0.64 to 0.70",
                alpha < previous,
            )
            previous = alpha
        }
        assertEquals(
            0f,
            computeDropletMetaballPanelAlpha(
                settled = 0f,
                absorbed = 0f,
                isClosing = true,
                closeFraction = 0.74f,
            ),
            1e-5f,
        )
        assertEquals(
            0f,
            computeDropletMetaballPanelAlpha(settled = 0f, absorbed = 0f, isClosing = false),
            1e-5f,
        )
        assertEquals(
            1f,
            computeDropletMetaballPanelAlpha(settled = 0.10f, absorbed = 0f, isClosing = false),
            1e-5f,
        )
        val openPanel = computeDropletMetaballPanelAlpha(settled = 0.09f, absorbed = 0f, isClosing = false)
        val openSource = computeCoverTriggerSourceAlpha(settled = 0.09f, isClosing = false, overlapsAnchor = true)
        assertTrue(
            "Open handoff must not dip below full opacity",
            openPanel + openSource >= 1.0f,
        )
    }

    @Test
    fun coverTriggerSourceAlphaHidesOverlappingAnchorOnClose() {
        assertEquals(
            0f,
            computeCoverTriggerSourceAlpha(
                settled = 0f,
                isClosing = true,
                overlapsAnchor = true,
                closeFraction = 0.56f,
            ),
            1e-5f,
        )
        val mid = computeCoverTriggerSourceAlpha(
            settled = 0f,
            isClosing = true,
            overlapsAnchor = true,
            closeFraction = 0.62f,
        )
        assertTrue("Close midpoint must be partially visible", mid > 0f && mid < 1f)
        assertEquals(
            1f,
            computeCoverTriggerSourceAlpha(
                settled = 0f,
                isClosing = true,
                overlapsAnchor = true,
                closeFraction = 0.68f,
            ),
            1e-5f,
        )
        assertEquals(
            1f,
            computeCoverTriggerSourceAlpha(
                settled = 0f,
                isClosing = true,
                overlapsAnchor = false,
                closeFraction = 0.62f,
            ),
            1e-5f,
        )
    }

    @Test
    fun effectiveMetaballSmoothTapersToZeroOnClose() {
        assertEquals(
            18f,
            computeEffectiveMetaballSmoothPx(
                rawFusePx = 18f,
                settled = 0f,
                isClosing = true,
                closeFraction = 0.36f,
            ),
            1e-5f,
        )
        val mid = computeEffectiveMetaballSmoothPx(18f, 0f, true, closeFraction = 0.46f)
        assertTrue("Close midpoint must be partially fused", mid > 0f && mid < 18f)
        assertEquals(
            0f,
            computeEffectiveMetaballSmoothPx(
                rawFusePx = 18f,
                settled = 0f,
                isClosing = true,
                closeFraction = 0.56f,
            ),
            1e-5f,
        )
        assertEquals(
            18f,
            computeEffectiveMetaballSmoothPx(rawFusePx = 18f, settled = 0f, isClosing = false),
            1e-5f,
        )
        assertEquals(
            0f,
            computeEffectiveMetaballSmoothPx(rawFusePx = Float.NaN, settled = 1f, isClosing = false),
            1e-5f,
        )
    }

    @Test
    fun morphCloseWithZeroLiftScaleConvergesOntoFixedAnchor() {
        val frame = morphClose(
            t = 0.34f,
            startT = null,
            anchor = Rect(200f, 40f, 512f, 172f),
            card = Rect(50f, 190f, 512f, 970f),
            cardRadius = 72f,
            density = 3f,
            detach = false,
            liftScale = 0f,
        )
        assertTrue("Droplet top must not lift above the fixed anchor", frame.droplet.top >= 40f - 0.5f)
        assertTrue(abs(frame.droplet.width - 312f) < 1f)
        assertTrue(abs(frame.droplet.height - 132f) < 1f)
        assertTrue("Platter must stay at or above the anchor bottom", frame.platter.bottom <= 172f + 0.5f)
    }

    @Test
    fun continuousBlurDownsampleLocksToQuarterResAcrossDragRange() {
        assertEquals(4, continuousBlurDownsample(10.1f))
        assertEquals(4, continuousBlurDownsample(16.5f))
        assertEquals(4, continuousBlurDownsample(21.0f))
        assertEquals(8, continuousBlurDownsample(28.0f))
        assertEquals(1, continuousBlurDownsample(2.0f))
        assertEquals(2, continuousBlurDownsample(5.0f))
    }

    @Test
    fun edgeClearBlurBandScalesForButtonsAndMenuPanels() {
        // 44dp button at density 3 -> 132px
        val button = resolveMochiEdgeClearBlurBand(minDimensionPx = 44f * 3f, density = 3f)
        assertEquals(44f * 0.045f * 3f, button.clearRimPx, 1e-4f)
        assertEquals(44f * 0.25f * 3f, button.fadeEndPx, 1e-4f)

        // 254dp menu panel at density 3 -> 762px, clamped clear rim (2.0dp) & fade end (22dp)
        val menu = resolveMochiEdgeClearBlurBand(minDimensionPx = 254f * 3f, density = 3f)
        assertEquals(2.0f * 3f, menu.clearRimPx, 1e-4f)
        assertEquals(22f * 3f, menu.fadeEndPx, 1e-4f)
        assertTrue(menu.clearRimPx < menu.fadeEndPx)

        // Density 1 keeps the dp clamps visible but smaller in px
        val buttonDp1 = resolveMochiEdgeClearBlurBand(minDimensionPx = 44f, density = 1f)
        assertEquals(44f * 0.045f, buttonDp1.clearRimPx, 1e-4f)
        assertEquals(11f, buttonDp1.fadeEndPx, 1e-4f)

        // Degenerate inputs fall back safely and never produce a sub-pixel clear rim
        val invalid = resolveMochiEdgeClearBlurBand(minDimensionPx = Float.NaN, density = 0f)
        assertEquals(1.25f, invalid.clearRimPx, 1e-4f)
        assertEquals(8f, invalid.fadeEndPx, 1e-4f)
        val tiny = resolveMochiEdgeClearBlurBand(minDimensionPx = 1f, density = 3f)
        assertTrue(tiny.clearRimPx >= 1f)
        assertTrue(tiny.fadeEndPx >= tiny.clearRimPx + 2f)
    }

    @Test
    fun pyramidBlurWeightsConserveUnitSumWithZeroSharpDeepOverlap() {
        val sharp = computeMochiPyramidBlurWeights(0f)
        assertEquals(1f, sharp.w0, 1e-5f)
        assertEquals(0f, sharp.w1, 1e-5f)
        assertEquals(0f, sharp.w2, 1e-5f)

        val mid = computeMochiPyramidBlurWeights(0.5f)
        assertEquals(0f, mid.w0, 1e-5f)
        assertEquals(1f, mid.w1, 1e-5f)
        assertEquals(0f, mid.w2, 1e-5f)

        val deep = computeMochiPyramidBlurWeights(1f)
        assertEquals(0f, deep.w0, 1e-5f)
        assertEquals(0f, deep.w1, 1e-5f)
        assertEquals(1f, deep.w2, 1e-5f)

        for (step in 0..100) {
            val weights = computeMochiPyramidBlurWeights(step / 100f)
            assertEquals(1f, weights.w0 + weights.w1 + weights.w2, 1e-4f)
            assertTrue(weights.w0 >= -1e-5f)
            assertTrue(weights.w1 >= -1e-5f)
            assertTrue(weights.w2 >= -1e-5f)
            assertTrue("Sharp and deep levels must not overlap", weights.w0 <= 1e-5f || weights.w2 <= 1e-5f)
        }

        // Out-of-range and non-finite fades clamp safely.
        assertEquals(1f, computeMochiPyramidBlurWeights(-1f).w0, 1e-5f)
        assertEquals(1f, computeMochiPyramidBlurWeights(Float.NaN).w2, 1e-5f)

        assertEquals(12f * MOCHI_PYRAMID_MID_BLUR_RATIO, resolveMochiPyramidMidBlurPx(12f), 1e-4f)
        assertEquals(0.5f, resolveMochiPyramidMidBlurPx(1f), 1e-5f)
        assertEquals(0f, resolveMochiPyramidMidBlurPx(0.05f), 1e-5f)
        assertEquals(0f, resolveMochiPyramidMidBlurPx(Float.NaN), 1e-5f)
    }

    @Test
    fun pyramidMaskAgslContainsSingleTapLevelSelectionAndSafeEarlyExit() {
        val shader = MOCHI_PYRAMID_MASK_AGSL
        assertTrue(shader.contains("uniform shader content;"))
        assertTrue(shader.contains("uniform float2 uSize;"))
        assertTrue(shader.contains("uniform float2 uOffset;"))
        assertTrue(shader.contains("uniform float4 uCornerRadii;"))
        assertTrue(shader.contains("uniform float2 uLayerBounds;"))
        assertTrue(shader.contains("uniform float uEdgeClearPx;"))
        assertTrue(shader.contains("uniform float uEdgeFadeEndPx;"))
        assertTrue(shader.contains("uniform float uLevel;"))
        assertTrue(shader.contains("half4 main(float2 coord)"))
        assertTrue(shader.contains("float sd = sdRoundedRect(centered, halfSize, r);"))
        assertTrue(shader.contains("float d = max(0.0, -sd);"))
        assertTrue(
            shader.contains(
                "float fade = smoothstep(uEdgeClearPx, max(uEdgeFadeEndPx, uEdgeClearPx + 1.0), d);",
            ),
        )
        assertTrue(shader.contains("float u01 = smoothstep(0.0, 0.5, fade);"))
        assertTrue(shader.contains("float u12 = smoothstep(0.5, 1.0, fade);"))
        assertTrue(shader.contains("float w = uLevel < 0.5 ? (1.0 - u01) : (uLevel < 1.5 ? (u01 - u12) : u12);"))
        assertTrue(shader.contains("if (w <= 0.0005) {"))
        assertTrue(shader.contains("return half4(0.0);"))
        assertTrue(shader.contains("return content.eval(clamp(coord, float2(0.0), uLayerBounds)) * half(w);"))
        assertEquals(1, Regex("""content\.eval""").findAll(shader).count())
        assertFalse(Regex("""\bvec[234]\b""").containsMatchIn(shader))
        assertFalse(Regex("""\([^)]*\bshader\b[^)]*\)""").containsMatchIn(shader))
        assertFalse(shader.contains("0.0h"))
    }

    @Test
    fun liveLensAgslIncludesSdfFadedVeilAndSpecularRimStaysVisibleInDarkMode() {
        assertTrue(MOCHI_LIVE_LENS_AGSL.contains("uniform float uVeilFadeEndPx;"))
        assertTrue(MOCHI_LIVE_LENS_AGSL.contains("float computeVeilScale(float sd, float fadeEndPx)"))
        assertTrue(MOCHI_LIVE_LENS_AGSL.contains("computeVeilScale(sd, uVeilFadeEndPx)"))
        assertTrue(MOCHI_LIVE_LENS_AGSL.contains("mix(0.25, 1.0, smoothstep(0.0, fadeEndPx, d))"))
        assertFalse(
            "Metaball lens must avoid speculative normalize(grad) at zero-gradient saddle points",
            MOCHI_LIVE_LENS_AGSL.contains("normalize(grad)"),
        )
        assertTrue(
            MOCHI_LIVE_LENS_AGSL.contains(
                "float2 unitGrad = gradLen > 0.0001 ? (grad / max(gradLen, 0.0001)) : float2(0.0, -1.0);",
            ),
        )
        assertTrue(
            "Metaball rim must composite SrcOver and clamp premultiplied rgb <= outA",
            MOCHI_LIVE_LENS_AGSL.contains("rgb = rgb * (1.0 - rim) + float3(rim);") &&
                MOCHI_LIVE_LENS_AGSL.contains("outA = rim + outA * (1.0 - rim);") &&
                MOCHI_LIVE_LENS_AGSL.contains("rgb = clamp(rgb, float3(0.0), float3(outA));"),
        )

        val darkRim = resolveMochiSpecularRimAlphas(
            isDark = true,
            pressBoost = 0f,
            tuning = MochiGlassTuning.Default,
        )
        assertTrue(darkRim.topAlpha in 0.24f..0.32f)
        assertTrue(darkRim.contactAlpha >= 0.20f)
        assertTrue(darkRim.midAlpha > 0f)
        assertTrue(darkRim.bottomAlpha > 0f)

        val pressed = resolveMochiSpecularRimAlphas(
            isDark = true,
            pressBoost = 1f,
            tuning = MochiGlassTuning.Default,
        )
        assertTrue(pressed.topAlpha >= darkRim.topAlpha)
        assertTrue(pressed.bottomAlpha >= darkRim.bottomAlpha)
        assertTrue(pressed.topAlpha <= 0.60f)
        assertTrue(pressed.bottomAlpha <= 0.36f)
    }

    @Test
    fun glasmioFaceAgsUsesLowAlphaGuardAndHuePreservingSoftKnee() {
        assertTrue(MOCHI_GLASMIO_FACE_AGSL.contains("if (sampled.a <= half(0.004)) {"))
        assertTrue(MOCHI_GLASMIO_FACE_AGSL.contains("return half4(0.0);"))
        assertTrue(
            MOCHI_GLASMIO_FACE_AGSL.contains(
                "half3 c = clamp(sampled.rgb / sampled.a, half3(0.0), half3(1.0));",
            ),
        )
        assertTrue(
            MOCHI_GLASMIO_FACE_AGSL.contains(
                "half scale = half(1.0) / (half(1.0) + Y * fp.w * half(2.2));",
            ),
        )
        assertTrue(MOCHI_GLASMIO_FACE_AGSL.contains("half compressedY = Y * scale;"))
        assertFalse(
            "Face shader must avoid speculative 0/0 division on OLED black pixels",
            MOCHI_GLASMIO_FACE_AGSL.contains("compressedY / Y"),
        )
        assertTrue(
            MOCHI_GLASMIO_FACE_AGSL.contains(
                "half chromaDamp = clamp(half(1.0) - Y * fp.w * half(0.25), half(0.70), half(1.0));",
            ),
        )
        assertTrue(MOCHI_GLASMIO_FACE_AGSL.contains("half mappedY = Y * (fp.z - fp.y) + fp.y;"))
        assertTrue(MOCHI_GLASMIO_FACE_AGSL.contains("if (maxC > half(1.0)) {"))
        assertTrue(MOCHI_GLASMIO_FACE_AGSL.contains("c = mix(c, ff.rgb, ff.a);"))
        assertTrue(MOCHI_GLASMIO_FACE_AGSL.contains("return half4(c * sampled.a, sampled.a);"))
    }
}
