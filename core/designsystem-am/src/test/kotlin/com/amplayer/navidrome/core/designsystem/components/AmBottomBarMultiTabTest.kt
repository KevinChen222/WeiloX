package com.amplayer.navidrome.core.designsystem.components

import com.amplayer.navidrome.core.liquidglass.optics.BackdropSampleRegion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AmBottomBarMultiTabTest {

    @Test
    fun `resolvePrimaryTabs always pins Home leftmost and Library rightmost with up to 2 extras in between`() {
        val two = AmTabDestination.resolvePrimaryTabs(emptyList())
        assertEquals(
            listOf(AmTabDestination.LISTEN_NOW, AmTabDestination.LIBRARY),
            two,
        )
        assertEquals(AmTabDestination.LISTEN_NOW, two.first())
        assertEquals(AmTabDestination.LIBRARY, two.last())

        val three = AmTabDestination.resolvePrimaryTabs(listOf(AmTabDestination.PLAYLISTS))
        assertEquals(
            listOf(AmTabDestination.LISTEN_NOW, AmTabDestination.PLAYLISTS, AmTabDestination.LIBRARY),
            three,
        )
        assertEquals(AmTabDestination.LISTEN_NOW, three.first())
        assertEquals(AmTabDestination.LIBRARY, three.last())

        val four = AmTabDestination.resolvePrimaryTabs(
            listOf(AmTabDestination.PLAYLISTS, AmTabDestination.ALBUMS),
        )
        assertEquals(
            listOf(
                AmTabDestination.LISTEN_NOW,
                AmTabDestination.PLAYLISTS,
                AmTabDestination.ALBUMS,
                AmTabDestination.LIBRARY,
            ),
            four,
        )
        assertEquals(AmTabDestination.LISTEN_NOW, four.first())
        assertEquals(AmTabDestination.LIBRARY, four.last())

        // Reordering extra tabs preserves Home at index 0 and Library at lastIndex
        val reordered = AmTabDestination.resolvePrimaryTabs(
            listOf(AmTabDestination.ALBUMS, AmTabDestination.PLAYLISTS),
        )
        assertEquals(
            listOf(
                AmTabDestination.LISTEN_NOW,
                AmTabDestination.ALBUMS,
                AmTabDestination.PLAYLISTS,
                AmTabDestination.LIBRARY,
            ),
            reordered,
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
        // slot 1 center = 0.3175 (Playlists - selected red)
        // slot 2 center = 0.5025 (Albums - unselected)
        // slot 3 center = 0.6875 (Library - unselected, always rightmost)
        val unselectedHomeWeight = weightAt(regions, u = 0.1325f, v = 0.72f)
        val selectedPlaylistsWeight = weightAt(regions, u = 0.3175f, v = 0.72f)
        val unselectedAlbumsWeight = weightAt(regions, u = 0.5025f, v = 0.72f)
        val unselectedLibraryWeight = weightAt(regions, u = 0.6875f, v = 0.72f)
        val searchWeight = weightAt(regions, u = 0.91f, v = 0.50f)

        assertTrue(
            "Unselected slot should carry higher adaptive weight than selected red slot",
            unselectedHomeWeight > selectedPlaylistsWeight * 2f,
        )
        assertEquals(unselectedHomeWeight, unselectedAlbumsWeight, 1e-4f)
        assertEquals(unselectedHomeWeight, unselectedLibraryWeight, 1e-4f)
        assertTrue("Search circle retains positive probe weight", searchWeight > 0.5f)
        assertEquals("Inter-capsule gap carries zero probe weight", 0f, weightAt(regions, u = 0.83f, v = 0.50f), 1e-5f)
        assertFalse(AmTabDestination.LISTEN_NOW.isPinnableExtra)
        assertFalse(AmTabDestination.LIBRARY.isPinnableExtra)
        assertFalse(AmTabDestination.SEARCH.isPinnableExtra)
        assertTrue(AmTabDestination.PLAYLISTS.isPinnableExtra)
    }

    @Test
    fun `4-tab overshoot at last tab followed by tap on earlier tabs never snaps and glides smoothly across all pairs`() {
        val fourTabs = AmTabDestination.resolvePrimaryTabs(
            listOf(AmTabDestination.PLAYLISTS, AmTabDestination.ALBUMS),
        )
        assertEquals(AmTabDestination.LISTEN_NOW, fourTabs[0])
        assertEquals(AmTabDestination.LIBRARY, fourTabs[3])

        // 1. Confirm 0 -> 3 underdamped glide genuinely overshoots past maxIndex (3.0f),
        //    reproducing the exact condition that previously triggered an erroneous snapTo().
        val spring = AmTabDualSpringState(initialPos = 0f)
        var peakPos = 0f
        var peakTail = 0f
        repeat(120) {
            val snap = spring.step(target = 3f, dtSeconds = 1f / 120f, held = false)
            if (snap.pos > peakPos) {
                peakPos = snap.pos
                peakTail = snap.tail
            }
        }
        assertTrue("0 -> 3 underdamped spring should overshoot > 3.0f (peak=$peakPos)", peakPos > 3.01f)

        // 2. While liveHeadPos > maxIndex on the same 4-tab list, tapping ANY earlier tab (0/1/2)
        //    must NEVER snap — resolveTabBarListChangeSnapTarget returns null.
        for (targetIdx in listOf(0, 1, 2)) {
            val snapDecision = resolveTabBarListChangeSnapTarget(
                previousTabs = fourTabs,
                currentTabs = fourTabs,
                previousSelectedTab = fourTabs[3],
                currentSelectedTab = fourTabs[targetIdx],
                selectedPrimaryIndex = targetIdx,
                liveHeadPos = peakPos,
                liveTailPos = peakTail,
            )
            assertNull(
                "Tapping earlier tab $targetIdx from last tab overshoot must glide, not snap",
                snapDecision,
            )
        }

        // 3. Reversing from peak overshoot at tab 3 to 0, 1, and 2 glides smoothly through
        //    intermediate positions and settles cleanly with zero teleportation.
        for (targetIdx in listOf(0, 1, 2)) {
            val reverseSpring = AmTabDualSpringState(initialPos = 0f)
            // Advance 0 -> 3 until peak overshoot (> 3.0f)
            var currentSnap = reverseSpring.step(target = 3f, dtSeconds = 1f / 120f, held = false)
            repeat(60) {
                if (currentSnap.pos <= 3.01f) {
                    currentSnap = reverseSpring.step(target = 3f, dtSeconds = 1f / 120f, held = false)
                }
            }
            assertTrue("Expected overshoot > 3.0f before reversal", currentSnap.pos > 3.01f)

            val firstReverseFrame = reverseSpring.step(
                target = targetIdx.toFloat(),
                dtSeconds = 1f / 120f,
                held = false,
            )
            // Must NOT teleport to target on the first frame
            assertTrue(
                "First frame of 3 -> $targetIdx should remain close to tab 3, got ${firstReverseFrame.pos}",
                firstReverseFrame.pos > targetIdx.toFloat() + 0.5f,
            )

            var sawIntermediate = false
            val midpoint = (3f + targetIdx.toFloat()) * 0.5f
            var finalSnap = firstReverseFrame
            repeat(300) {
                finalSnap = reverseSpring.step(
                    target = targetIdx.toFloat(),
                    dtSeconds = 1f / 120f,
                    held = false,
                )
                if (kotlin.math.abs(finalSnap.pos - midpoint) < 0.35f) {
                    sawIntermediate = true
                }
                val geom = AmTabLensMath.computeTrailIndicatorGeometry(finalSnap.pos, finalSnap.tail)
                assertTrue(geom.widthMultiplier in 1f..1.85f)
                assertTrue(geom.heightThinningScale in (1f - AmTabLensMath.TAB_MAX_CROSS_AXIS_THINNING)..1f)
            }
            assertTrue("3 -> $targetIdx must pass smoothly through intermediate region", sawIntermediate)
            assertTrue("3 -> $targetIdx must settle to rest", finalSnap.isAtRest)
            assertEquals(targetIdx.toFloat(), finalSnap.pos, 1e-3f)
            assertEquals(targetIdx.toFloat(), finalSnap.tail, 1e-3f)
        }

        // 4. Exhaustively verify EVERY directed pair (i -> j) across 2, 3, and 4 tabs glides
        //    smoothly without snapping and settles accurately.
        for (tabCount in listOf(2, 3, 4)) {
            for (from in 0 until tabCount) {
                for (to in 0 until tabCount) {
                    if (from == to) continue
                    val pairSpring = AmTabDualSpringState(initialPos = from.toFloat())
                    val firstFrame = pairSpring.step(target = to.toFloat(), dtSeconds = 1f / 120f, held = false)
                    assertTrue(
                        "$tabCount-tab $from -> $to must not snap on first frame (pos=${firstFrame.pos})",
                        kotlin.math.abs(firstFrame.pos - to.toFloat()) > 0.2f,
                    )
                    var last = firstFrame
                    repeat(300) {
                        last = pairSpring.step(target = to.toFloat(), dtSeconds = 1f / 120f, held = false)
                    }
                    assertTrue("$tabCount-tab $from -> $to must settle to rest", last.isAtRest)
                    assertEquals(to.toFloat(), last.pos, 1e-3f)
                }
            }
        }
    }

    @Test
    fun `resolveTabBarListChangeSnapTarget snaps only on genuine tab-list edits or non-finite state`() {
        val twoTabs = AmTabDestination.resolvePrimaryTabs(emptyList())
        val fourTabs = AmTabDestination.resolvePrimaryTabs(
            listOf(AmTabDestination.PLAYLISTS, AmTabDestination.ALBUMS),
        )

        // Same 4-tab list with negative overshoot at index 0 -> no snap
        assertNull(
            resolveTabBarListChangeSnapTarget(
                previousTabs = fourTabs,
                currentTabs = fourTabs,
                previousSelectedTab = AmTabDestination.LISTEN_NOW,
                currentSelectedTab = AmTabDestination.LIBRARY,
                selectedPrimaryIndex = 3,
                liveHeadPos = -0.09f,
                liveTailPos = -0.04f,
            ),
        )

        // Expanding 2 -> 4 while Library stays selected (index 1 -> 3) snaps cleanly to index 3
        assertEquals(
            3f,
            resolveTabBarListChangeSnapTarget(
                previousTabs = twoTabs,
                currentTabs = fourTabs,
                previousSelectedTab = AmTabDestination.LIBRARY,
                currentSelectedTab = AmTabDestination.LIBRARY,
                selectedPrimaryIndex = 3,
                liveHeadPos = 1f,
                liveTailPos = 1f,
            ),
        )

        // Shrinking 4 -> 2 while Library stays selected (index 3 -> 1) snaps cleanly to index 1
        assertEquals(
            1f,
            resolveTabBarListChangeSnapTarget(
                previousTabs = fourTabs,
                currentTabs = twoTabs,
                previousSelectedTab = AmTabDestination.LIBRARY,
                currentSelectedTab = AmTabDestination.LIBRARY,
                selectedPrimaryIndex = 1,
                liveHeadPos = 3f,
                liveTailPos = 3f,
            ),
        )

        // Shrinking 4 -> 2 after unpinning active Albums (pos 2.0f > maxIndex 1.0f, fallback Home)
        assertEquals(
            0f,
            resolveTabBarListChangeSnapTarget(
                previousTabs = fourTabs,
                currentTabs = twoTabs,
                previousSelectedTab = AmTabDestination.ALBUMS,
                currentSelectedTab = AmTabDestination.LISTEN_NOW,
                selectedPrimaryIndex = 0,
                liveHeadPos = 2f,
                liveTailPos = 2f,
            ),
        )

        // Non-finite state recovers safely to valid target
        assertEquals(
            2f,
            resolveTabBarListChangeSnapTarget(
                previousTabs = fourTabs,
                currentTabs = fourTabs,
                previousSelectedTab = AmTabDestination.PLAYLISTS,
                currentSelectedTab = AmTabDestination.ALBUMS,
                selectedPrimaryIndex = 2,
                liveHeadPos = Float.NaN,
                liveTailPos = 1f,
            ),
        )
    }
}
