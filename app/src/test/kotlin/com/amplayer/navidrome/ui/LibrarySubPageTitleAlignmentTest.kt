package com.amplayer.navidrome.ui

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.designsystem.components.AmTopChromeMetrics
import com.amplayer.navidrome.core.designsystem.theme.DefaultAmSpacing
import com.amplayer.navidrome.ui.common.RootTabLargeTitleMetrics
import com.amplayer.navidrome.ui.downloads.computeDownloadsTopContentPadding
import com.amplayer.navidrome.ui.home.HomeResponsiveMetrics
import com.amplayer.navidrome.ui.navigation.MochiCardExpandMath
import com.amplayer.navidrome.ui.settings.SettingsSubPageMetrics
import com.amplayer.navidrome.ui.settings.computeSettingsSubPageTopClearance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibrarySubPageTitleAlignmentTest {

    /**
     * Exact top offset (below status bar) of Home's top chrome header (`HomeTopChromeHeader`) and
     * `RootTabLargeTitleHeader` on Library & Search: `RootTabLargeTitleMetrics.TopOffset` (`14.dp`)
     * plus vertical centering inside the `max(RowMinHeight = 44.dp, titleTextHeight)` row.
     */
    private fun referenceRootTabLargeTitleTopBelowStatusBar(titleTextHeight: Dp): Dp {
        val rowHeight = maxOf(HomeResponsiveMetrics.HEADER_ROW_MIN_HEIGHT_DP.dp, titleTextHeight)
        return HomeResponsiveMetrics.HEADER_TOP_OFFSET_DP.dp + (rowHeight - titleTextHeight) / 2f
    }

    @Test
    fun `root-tab top content padding matches Home top chrome across status bar heights`() {
        for (statusBarTop in listOf(0.dp, 24.dp, 32.dp, 48.dp)) {
            val expectedRootTop = statusBarTop + RootTabLargeTitleMetrics.TopOffset

            assertEquals(
                expectedRootTop,
                computeLibrarySubPageTopContentPadding(statusBarTop = statusBarTop, isRootTab = true),
            )
            assertEquals(
                expectedRootTop,
                computeDownloadsTopContentPadding(statusBarTop = statusBarTop, isEmbeddedTab = true),
            )
        }
    }

    @Test
    fun `root-tab large title matches Home and Library vertical position across font scales`() {
        // Test default 40dp line height (1.0x), compact 34dp (0.85x), and enlarged 52dp/60dp (1.3x/1.5x).
        for (textHeight in listOf(34.dp, 40.dp, 44.dp, 52.dp, 60.dp)) {
            assertEquals(
                referenceRootTabLargeTitleTopBelowStatusBar(textHeight),
                computeLibrarySubPageLargeTitleTopOffsetBelowStatusBar(
                    isRootTab = true,
                    titleTextHeight = textHeight,
                ),
            )
        }

        // At default 1.0x font scale (40dp lineHeight), text top is exactly 16dp below status bar
        // (14dp TopOffset + (44dp - 40dp) / 2), vertically centered at 36dp below status bar.
        assertEquals(
            16.dp,
            computeLibrarySubPageLargeTitleTopOffsetBelowStatusBar(
                isRootTab = true,
                titleTextHeight = 40.dp,
            ),
        )
    }

    @Test
    fun `horizontal start padding matches Home and Library screenHorizontal`() {
        assertEquals(DefaultAmSpacing.screenHorizontal, LibrarySubPageMetrics.HorizontalPadding)
        assertEquals(DefaultAmSpacing.screenHorizontal, SettingsSubPageMetrics.HorizontalPadding)
        assertEquals(DefaultAmSpacing.screenHorizontal, DetailCornerChromeMetrics.HorizontalPadding)
    }

    @Test
    fun `pushed subpage preserves 60dp top clearance and MochiCardExpand target geometry`() {
        val statusBarTop = 32.dp
        val pushedSubPageTop = computeLibrarySubPageTopContentPadding(
            statusBarTop = statusBarTop,
            isRootTab = false,
        )
        val pushedDownloadsTop = computeDownloadsTopContentPadding(
            statusBarTop = statusBarTop,
            isEmbeddedTab = false,
        )

        assertEquals(statusBarTop + 60.dp, pushedSubPageTop)
        assertEquals(computeSettingsSubPageTopClearance(statusBarTop), pushedDownloadsTop)
        assertEquals(pushedSubPageTop, pushedDownloadsTop)
        assertEquals(
            MochiCardExpandMath.DEFAULT_TARGET_TOP_BELOW_STATUS_DP.dp,
            computeLibrarySubPageLargeTitleTopOffsetBelowStatusBar(isRootTab = false),
        )
    }

    @Test
    fun `root-tab trailing title clearance keeps 12dp gap from floating top-bar controls`() {
        // No trailing button -> zero extra end padding
        assertEquals(
            0.dp,
            computeLibraryRootTabTitleEndPadding(
                isRootTab = true,
                trailingActionWidth = 0.dp,
                contentPaddingEnd = 20.dp,
            ),
        )

        // Playlists '+' circle (44dp) -> 44dp + 12dp = 56dp extra end padding
        assertEquals(
            56.dp,
            computeLibraryRootTabTitleEndPadding(
                isRootTab = true,
                trailingActionWidth = 44.dp,
                contentPaddingEnd = 20.dp,
            ),
        )

        // Albums / Songs sort pill (112dp) without AZ bar -> 112dp + 12dp = 124dp
        assertEquals(
            124.dp,
            computeLibraryRootTabTitleEndPadding(
                isRootTab = true,
                trailingActionWidth = 112.dp,
                contentPaddingEnd = 20.dp,
            ),
        )

        // Albums / Songs sort pill (112dp) WITH AZ bar (contentPaddingEnd = 28dp) ->
        // neededFromScreenEnd = 20 + 112 + 12 = 144dp, minus 28dp = 116dp
        assertEquals(
            116.dp,
            computeLibraryRootTabTitleEndPadding(
                isRootTab = true,
                trailingActionWidth = 112.dp,
                contentPaddingEnd = 28.dp,
            ),
        )

        // Pushed subpage -> title sits below the top bar, so zero extra end padding
        assertEquals(
            0.dp,
            computeLibraryRootTabTitleEndPadding(
                isRootTab = false,
                trailingActionWidth = 112.dp,
                contentPaddingEnd = 20.dp,
            ),
        )
    }

    @Test
    fun `top-bar backdrop recording sleeps at scroll 0 on root tabs without trailing glass controls`() {
        // Root tab without trailing action at scroll 0 -> idle (no offscreen recording)
        assertFalse(
            shouldEnableLibrarySubPageTopBarBackdrop(
                isRootTab = true,
                hasTrailingAction = false,
                isPinned = false,
                isScrimVisible = false,
                isOccludedByAlbumZoom = false,
                browseBackdropAllowed = true,
            ),
        )

        // Root tab without trailing action once scrolled past pin threshold -> enabled
        assertTrue(
            shouldEnableLibrarySubPageTopBarBackdrop(
                isRootTab = true,
                hasTrailingAction = false,
                isPinned = true,
                isScrimVisible = false,
                isOccludedByAlbumZoom = false,
                browseBackdropAllowed = true,
            ),
        )

        // Root tab WITH trailing Liquid Glass button at scroll 0 -> enabled so button refracts live
        assertTrue(
            shouldEnableLibrarySubPageTopBarBackdrop(
                isRootTab = true,
                hasTrailingAction = true,
                isPinned = false,
                isScrimVisible = false,
                isOccludedByAlbumZoom = false,
                browseBackdropAllowed = true,
            ),
        )

        // Pushed subpage always records when unobstructed (for floating back button & scrim)
        assertTrue(
            shouldEnableLibrarySubPageTopBarBackdrop(
                isRootTab = false,
                hasTrailingAction = false,
                isPinned = false,
                isScrimVisible = false,
                isOccludedByAlbumZoom = false,
                browseBackdropAllowed = true,
            ),
        )

        // Occluded by AlbumZoom or disallowed browse backdrop -> always disabled
        assertFalse(
            shouldEnableLibrarySubPageTopBarBackdrop(
                isRootTab = false,
                hasTrailingAction = true,
                isPinned = true,
                isScrimVisible = true,
                isOccludedByAlbumZoom = true,
                browseBackdropAllowed = true,
            ),
        )
        assertFalse(
            shouldEnableLibrarySubPageTopBarBackdrop(
                isRootTab = true,
                hasTrailingAction = true,
                isPinned = true,
                isScrimVisible = true,
                isOccludedByAlbumZoom = false,
                browseBackdropAllowed = false,
            ),
        )
    }

    @Test
    fun `shouldSuppressLibrarySubPageTopBarBackdropForAlbumZoom holds across SETTLED and un-scrolled CLOSING then restores on scroll dissolve or idle`() {
        assertTrue(
            shouldSuppressLibrarySubPageTopBarBackdropForAlbumZoom(
                isActive = true,
                phase = com.amplayer.navidrome.core.jelly.JellyZoomPhase.SETTLED,
                hasActiveSourceScrolled = false,
                isOffscreenDissolving = false,
            ),
        )
        assertTrue(
            shouldSuppressLibrarySubPageTopBarBackdropForAlbumZoom(
                isActive = true,
                phase = com.amplayer.navidrome.core.jelly.JellyZoomPhase.CLOSING,
                hasActiveSourceScrolled = false,
                isOffscreenDissolving = false,
            ),
        )
        assertFalse(
            shouldSuppressLibrarySubPageTopBarBackdropForAlbumZoom(
                isActive = true,
                phase = com.amplayer.navidrome.core.jelly.JellyZoomPhase.CLOSING,
                hasActiveSourceScrolled = true,
                isOffscreenDissolving = false,
            ),
        )
        assertFalse(
            shouldSuppressLibrarySubPageTopBarBackdropForAlbumZoom(
                isActive = true,
                phase = com.amplayer.navidrome.core.jelly.JellyZoomPhase.CLOSING,
                hasActiveSourceScrolled = false,
                isOffscreenDissolving = true,
            ),
        )
        assertFalse(
            shouldSuppressLibrarySubPageTopBarBackdropForAlbumZoom(
                isActive = false,
                phase = com.amplayer.navidrome.core.jelly.JellyZoomPhase.SETTLED,
                hasActiveSourceScrolled = false,
                isOffscreenDissolving = false,
            ),
        )
        assertFalse(
            shouldSuppressLibrarySubPageTopBarBackdropForAlbumZoom(
                isActive = true,
                phase = com.amplayer.navidrome.core.jelly.JellyZoomPhase.OPENING,
                hasActiveSourceScrolled = false,
                isOffscreenDissolving = false,
            ),
        )
    }
}
