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
import ui.feice.mochi.effect.glass.engine.outlineReach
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
        assertTrue(defaults.regularBlurRadius > 0.dp)
        assertTrue(defaults.thickBlurRadius >= defaults.regularBlurRadius)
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
}
