// Copyright 2026, mochi-compose contributors
// SPDX-License-Identifier: Apache-2.0

package ui.feice.mochi.effect.glass

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ui.feice.mochi.effect.glass.engine.GlassDampedSpring
import ui.feice.mochi.effect.glass.engine.GlassMergeBuffer
import ui.feice.mochi.effect.glass.engine.MOCHI_GLASMIO_FACE_AGSL
import ui.feice.mochi.effect.glass.engine.outlineReach
import ui.feice.mochi.effect.glass.engine.shouldUseFrozenGlassCache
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
    fun frozenGlassCacheGateEnablesStrictlyForSingleAnimatedFrozenSurfaces() {
        assertTrue(
            "Animated frozen single-panel glass (MochiAnchoredMenuOverlay) must use single-bake cache",
            shouldUseFrozenGlassCache(
                hasFreezeBackdrop = true,
                hasMerge = false,
                hasGlow = false,
                hasDynamicThickness = false,
                isTransformAnimated = true,
            ),
        )
        assertFalse(
            "Unfrozen glass must not use frozen cache",
            shouldUseFrozenGlassCache(false, false, false, false, true),
        )
        assertFalse(
            "Merged glass (e.g. MochiSheet / pill groups) must not use frozen cache",
            shouldUseFrozenGlassCache(true, true, false, false, true),
        )
        assertFalse(
            "Interactive glowing glass must not freeze glow updates",
            shouldUseFrozenGlassCache(true, false, true, false, true),
        )
        assertFalse(
            "Dynamic thickness glass must stay live",
            shouldUseFrozenGlassCache(true, false, false, true, true),
        )
        assertFalse(
            "Static non-animated glass does not need offscreen transform wrapper",
            shouldUseFrozenGlassCache(true, false, false, false, false),
        )
    }
}
