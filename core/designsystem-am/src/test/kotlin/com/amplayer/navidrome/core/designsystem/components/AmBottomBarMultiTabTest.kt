package com.amplayer.navidrome.core.designsystem.components

import com.amplayer.navidrome.core.liquidglass.optics.BackdropSampleRegion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AmBottomBarMultiTabTest {

    @Test
    fun `resolvePrimaryTabs defaults to Home and Library and supports up to 2 extra tabs`() {
        assertEquals(
            listOf(AmTabDestination.LISTEN_NOW, AmTabDestination.LIBRARY),
            AmTabDestination.resolvePrimaryTabs(emptyList()),
        )

        assertEquals(
            listOf(AmTabDestination.LISTEN_NOW, AmTabDestination.LIBRARY, AmTabDestination.PLAYLISTS),
            AmTabDestination.resolvePrimaryTabs(listOf(AmTabDestination.PLAYLISTS)),
        )

        assertEquals(
            listOf(
                AmTabDestination.LISTEN_NOW,
                AmTabDestination.LIBRARY,
                AmTabDestination.PLAYLISTS,
                AmTabDestination.ALBUMS,
            ),
            AmTabDestination.resolvePrimaryTabs(
                listOf(AmTabDestination.PLAYLISTS, AmTabDestination.ALBUMS),
            ),
        )
    }

    @Test
    fun `sanitizeExtraPinnedTabs clamps max 2, deduplicates preserving order, and rejects fixed or search tabs`() {
        val sanitized = AmTabDestination.sanitizeExtraPinnedTabs(
            listOf(
                AmTabDestination.LISTEN_NOW,
                AmTabDestination.SEARCH,
                AmTabDestination.STARRED,
                AmTabDestination.LIBRARY,
                AmTabDestination.STARRED,
                AmTabDestination.ARTISTS,
                AmTabDestination.GENRES,
            ),
        )
        assertEquals(
            listOf(AmTabDestination.STARRED, AmTabDestination.ARTISTS),
            sanitized,
        )
    }

    @Test
    fun `parseExtraPinnedTabsFromRaw handles wire keys, enum names, unknown tokens, and max-2 clamping`() {
        val parsed = AmTabDestination.parseExtraPinnedTabsFromRaw(
            listOf(
                " ",
                "home",
                "search",
                "unknown_future_tab",
                "music_folders",
                "MUSIC_FOLDERS",
                "PODCASTS",
                "songs",
            ),
        )
        assertEquals(
            listOf(AmTabDestination.MUSIC_FOLDERS, AmTabDestination.PODCASTS),
            parsed,
        )
        assertNull(AmTabDestination.fromWireKeyOrNull("non_existent_key"))
        assertNull(AmTabDestination.fromWireKeyOrNull("   "))
        assertEquals(AmTabDestination.DOWNLOADS, AmTabDestination.fromWireKeyOrNull("downloads"))
        assertEquals(AmTabDestination.DOWNLOADS, AmTabDestination.fromWireKeyOrNull("DOWNLOADS"))
    }

    @Test
    fun `resolveDockTabItemMetrics preserves exact 2-tab calibration and adapts smoothly for 3 and 4 tabs`() {
        val two = resolveDockTabItemMetrics(2)
        val three = resolveDockTabItemMetrics(3)
        val four = resolveDockTabItemMetrics(4)

        assertEquals(8f, two.horizontalPaddingDp, 1e-4f)
        assertEquals(DOCK_TAB_ICON_SIZE_DP, two.iconSizeDp, 1e-4f)
        assertEquals(1.14f, two.lensPressScaleX, 1e-4f)

        assertTrue(three.horizontalPaddingDp < two.horizontalPaddingDp)
        assertTrue(four.horizontalPaddingDp < three.horizontalPaddingDp)
        assertTrue(four.horizontalPaddingDp >= 2f)

        assertTrue(three.iconSizeDp <= two.iconSizeDp)
        assertTrue(four.iconSizeDp <= three.iconSizeDp)
        assertTrue(four.iconSizeDp >= 20f)

        assertTrue(four.lensPressScaleX <= three.lensPressScaleX)
        assertTrue(three.lensPressScaleX <= two.lensPressScaleX)
    }

    @Test
    fun `AmTabLensMath maps slot centers and bounded trail physics cleanly for 3 and 4 tabs`() {
        val containerWidth = 300f
        val padding = 10f
        val usable = containerWidth - padding * 2f

        for (tabCount in listOf(3, 4)) {
            val slotW = usable / tabCount.toFloat()
            for (i in 0 until tabCount) {
                val centerX = padding + (i + 0.5f) * slotW
                val progress = AmTabLensMath.computeRubberBandDragProgress(
                    pointerX = centerX,
                    containerWidthPx = containerWidth,
                    tabCount = tabCount,
                    horizontalPaddingPx = padding,
                )
                assertEquals(i.toFloat(), progress, 1e-3f)
                assertEquals(i, AmTabLensMath.resolveTargetIndex(progress, tabCount))
            }

            // Past-end drag stays cleanly within endpoint rubberband cap
            val rightOvershoot = AmTabLensMath.computeRubberBandDragProgress(
                pointerX = containerWidth + 120f,
                containerWidthPx = containerWidth,
                tabCount = tabCount,
                horizontalPaddingPx = padding,
            )
            assertTrue(rightOvershoot > (tabCount - 1).toFloat())
            assertTrue(rightOvershoot <= (tabCount - 1).toFloat() + AmTabLensMath.TAB_ENDPOINT_RUBBERBAND_MAX + 1e-3f)
            assertEquals(tabCount - 1, AmTabLensMath.resolveTargetIndex(rightOvershoot, tabCount))
        }

        // Jump across 4 tabs (0 -> 3) keeps trail width & cross-axis thinning strictly bounded
        val wideJump = AmTabLensMath.computeTrailIndicatorGeometry(headPos = 3f, tailPos = 0f)
        assertTrue(wideJump.widthMultiplier in 1f..1.85f)
        assertTrue(wideJump.heightThinningScale in (1f - AmTabLensMath.TAB_MAX_CROSS_AXIS_THINNING)..1f)
    }

    @Test
    fun `resolveDockTextProbeRegions weights unselected adaptive tabs over selected red tab for 3 and 4 tabs`() {
        fun weightAt(regions: List<BackdropSampleRegion>, u: Float, v: Float): Float =
            regions.filter { it.contains(u, v) }.sumOf { it.weight.toDouble() }.toFloat()

        val fourTabs = AmTabDestination.resolvePrimaryTabs(
            listOf(AmTabDestination.PLAYLISTS, AmTabDestination.ALBUMS),
        )
        val regions = resolveDockTextProbeRegions(
            selectedTab = AmTabDestination.PLAYLISTS,
            primaryTabs = fourTabs,
        )

        // Capsule [0.04..0.78] split into 4 slots of width 0.185:
        // slot 0 center = 0.1325 (Home - unselected)
        // slot 2 center = 0.5025 (Playlists - selected red)
        // slot 3 center = 0.6875 (Albums - unselected)
        val unselectedWeight = weightAt(regions, u = 0.1325f, v = 0.72f)
        val selectedWeight = weightAt(regions, u = 0.5025f, v = 0.72f)
        val fourthSlotUnselected = weightAt(regions, u = 0.6875f, v = 0.72f)
        val searchWeight = weightAt(regions, u = 0.91f, v = 0.50f)

        assertTrue("Unselected slot should carry higher adaptive weight than selected red slot", unselectedWeight > selectedWeight * 2f)
        assertEquals(unselectedWeight, fourthSlotUnselected, 1e-4f)
        assertTrue("Search circle retains positive probe weight", searchWeight > 0.5f)
        assertEquals("Inter-capsule gap carries zero probe weight", 0f, weightAt(regions, u = 0.83f, v = 0.50f), 1e-5f)
        assertFalse(AmTabDestination.LISTEN_NOW.isPinnableExtra)
        assertFalse(AmTabDestination.LIBRARY.isPinnableExtra)
        assertFalse(AmTabDestination.SEARCH.isPinnableExtra)
        assertTrue(AmTabDestination.PLAYLISTS.isPinnableExtra)
    }
}
