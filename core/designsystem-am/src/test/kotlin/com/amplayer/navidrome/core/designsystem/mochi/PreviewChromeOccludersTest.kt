package com.amplayer.navidrome.core.designsystem.mochi

import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PreviewChromeOccludersTest {

    @Test
    fun snapshotCapturesVisibleCapsulesAndTopFeatherAndFiltersHiddenOrOffscreenEntries() {
        val registry = PreviewChromeOccluderRegistry()
        val miniToken = Any()
        val tabToken = Any()
        val hiddenToken = Any()
        val offscreenToken = Any()
        val backToken = Any()
        val bgFeatherToken = Any()
        val fgFeatherToken = Any()

        registry.registerCapsuleBounds(
            token = miniToken,
            zone = PreviewChromeOccluderZone.BOTTOM_CAPSULE,
            boundsProvider = { Rect(48f, 1980f, 1032f, 2112f) },
        )
        registry.registerCapsuleBounds(
            token = tabToken,
            zone = PreviewChromeOccluderZone.BOTTOM_CAPSULE,
            boundsProvider = { Rect(48f, 2133f, 840f, 2295f) },
        )
        registry.registerCapsuleBounds(
            token = hiddenToken,
            zone = PreviewChromeOccluderZone.BOTTOM_CAPSULE,
            boundsProvider = { Rect(860f, 2133f, 1022f, 2295f) },
            alphaProvider = { 0f },
        )
        registry.registerCapsuleBounds(
            token = offscreenToken,
            zone = PreviewChromeOccluderZone.TOP_CAPSULE,
            boundsProvider = { Rect(-300f, 120f, -100f, 252f) },
        )
        registry.registerCapsuleBounds(
            token = backToken,
            zone = PreviewChromeOccluderZone.TOP_CAPSULE,
            boundsProvider = { Rect(60f, 126f, 192f, 258f) },
        )
        registry.registerTopFeatherBounds(
            token = bgFeatherToken,
            boundsProvider = { Rect(0f, 0f, 1080f, 260f) },
            alphaProvider = { 0f },
        )
        registry.registerTopFeatherBounds(
            token = fgFeatherToken,
            boundsProvider = { Rect(0f, 0f, 1080f, 312f) },
            solidFraction = 0.25f,
            alphaProvider = { 1f },
        )

        val snap = registry.snapshotOcclusionSpec(windowWidthPx = 1080f)
        assertEquals(2, snap.bottomCapsules.size)
        assertEquals(66f, snap.bottomCapsules[0].cornerRadiusPx, 0.1f)
        assertEquals(81f, snap.bottomCapsules[1].cornerRadiusPx, 0.1f)

        assertEquals(1, snap.topCapsules.size)
        assertEquals(66f, snap.topCapsules[0].cornerRadiusPx, 0.1f)

        val feather = snap.topFeather
        assertNotNull(feather)
        assertEquals(78f, feather!!.solidEndYPx, 0.1f)
        assertEquals(312f, feather.fadeEndYPx, 0.1f)

        // Unregister removes entries cleanly
        registry.unregister(miniToken)
        registry.unregister(fgFeatherToken)
        val afterUnregister = registry.snapshotOcclusionSpec(windowWidthPx = 1080f)
        assertEquals(1, afterUnregister.bottomCapsules.size)
        assertNull(afterUnregister.topFeather)
        assertTrue(afterUnregister.topCapsules.size == 1)
    }
}
