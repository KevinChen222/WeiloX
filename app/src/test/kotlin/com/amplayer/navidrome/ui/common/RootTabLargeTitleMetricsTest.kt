package com.amplayer.navidrome.ui.common

import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amplayer.navidrome.core.designsystem.components.AmTabDestination
import com.amplayer.navidrome.core.designsystem.components.AmTopChromeMetrics
import com.amplayer.navidrome.core.designsystem.theme.DefaultAmTypography
import com.amplayer.navidrome.ui.DetailCornerChromeMetrics
import com.amplayer.navidrome.ui.LibrarySubPageMetrics
import com.amplayer.navidrome.ui.USER_AVATAR_DEFAULT_INITIAL_FONT_SIZE
import com.amplayer.navidrome.ui.USER_AVATAR_DEFAULT_SIZE
import com.amplayer.navidrome.ui.computeLibrarySubPageLargeTitleTopOffsetBelowStatusBar
import com.amplayer.navidrome.ui.computeLibrarySubPageTopContentPadding
import com.amplayer.navidrome.ui.downloads.computeDownloadsTopContentPadding
import com.amplayer.navidrome.ui.home.HomeResponsiveMetrics
import com.amplayer.navidrome.ui.library.LibraryHeaderCollapseMetrics
import com.amplayer.navidrome.ui.navigation.MochiCardExpandMath
import com.amplayer.navidrome.ui.shell.pinnedTabToLibrarySubPage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RootTabLargeTitleMetricsTest {

    @Test
    fun `SSOT matches Home top chrome geometry and typography exactly`() {
        val homeMetrics = HomeResponsiveMetrics.Reference420
        assertEquals(homeMetrics.headerTopOffset, RootTabLargeTitleMetrics.TopOffset)
        assertEquals(14.dp, RootTabLargeTitleMetrics.TopOffset)
        assertEquals(homeMetrics.headerRowMinHeight, RootTabLargeTitleMetrics.RowMinHeight)
        assertEquals(44.dp, RootTabLargeTitleMetrics.RowMinHeight)
        assertEquals(30.dp, homeMetrics.avatarSize)
        assertEquals(USER_AVATAR_DEFAULT_SIZE, homeMetrics.avatarSize)
        assertEquals(13.sp, USER_AVATAR_DEFAULT_INITIAL_FONT_SIZE)
        assertEquals(AmTopChromeMetrics.ControlRowHeight, RootTabLargeTitleMetrics.RowMinHeight)

        val resolvedStyle = RootTabLargeTitleMetrics.resolveTitleStyle(DefaultAmTypography)
        assertEquals(34.sp, resolvedStyle.fontSize)
        assertEquals(40.sp, resolvedStyle.lineHeight)
        assertEquals(FontWeight.ExtraBold, resolvedStyle.fontWeight)
        assertEquals(DefaultAmTypography.largeTitle.letterSpacing, resolvedStyle.letterSpacing)
        assertEquals(DefaultAmTypography.largeTitle.fontFamily, resolvedStyle.fontFamily)
    }

    @Test
    fun `Home, Library, Search, Downloads, and all custom root tabs share identical vertical Y height`() {
        val homeMetrics = HomeResponsiveMetrics.Reference420
        val homeRowTopBelowStatus = homeMetrics.headerTopOffset
        val homeRowCenterBelowStatus = homeRowTopBelowStatus + homeMetrics.headerRowMinHeight / 2f
        val homeTitleTopBelowStatus =
            homeRowTopBelowStatus + (homeMetrics.headerRowMinHeight - RootTabLargeTitleMetrics.DefaultTitleLineHeight) / 2f

        // Exact reference coordinates: row top = 14dp, title text top = 16dp, centerline = 36dp
        assertEquals(14.dp, homeRowTopBelowStatus)
        assertEquals(16.dp, homeTitleTopBelowStatus)
        assertEquals(36.dp, homeRowCenterBelowStatus)

        // Library root tab collapse start aligns with Home row top
        assertEquals(homeRowTopBelowStatus, LibraryHeaderCollapseMetrics.CollapseStartDp)

        // RootTabLargeTitleMetrics helpers match Home identically
        assertEquals(homeTitleTopBelowStatus, RootTabLargeTitleMetrics.titleTopOffsetBelowStatusBar())
        assertEquals(homeRowCenterBelowStatus, RootTabLargeTitleMetrics.titleCenterYBelowStatusBar())
        assertEquals(homeRowCenterBelowStatus, RootTabLargeTitleMetrics.controlCenterYBelowStatusBar())

        // Every status bar inset produces identical top content padding across Library, Search, Downloads, and SubPages
        for (statusBarTop in listOf(0.dp, 24.dp, 32.dp, 40.dp, 48.dp)) {
            val expectedTop = statusBarTop + homeRowTopBelowStatus
            assertEquals(expectedTop, RootTabLargeTitleMetrics.topContentPadding(statusBarTop))
            assertEquals(expectedTop, computeLibrarySubPageTopContentPadding(statusBarTop, isRootTab = true))
            assertEquals(expectedTop, computeDownloadsTopContentPadding(statusBarTop, isEmbeddedTab = true))
        }

        // Root subpage large title vertical offset matches Home's title text top (0 dp jump)
        assertEquals(
            homeTitleTopBelowStatus,
            computeLibrarySubPageLargeTitleTopOffsetBelowStatusBar(isRootTab = true),
        )
    }

    @Test
    fun `floating trailing glass controls on root tabs align on the exact same centerline as Home avatar`() {
        val rootTopBarOffset = RootTabLargeTitleMetrics.topOffsetFor(isRootTab = true)
        val rootTrailingControlCenterY = rootTopBarOffset + DetailCornerChromeMetrics.ControlHeight / 2f
        val homeAvatarCenterY = HomeResponsiveMetrics.Reference420.headerTopOffset +
            HomeResponsiveMetrics.Reference420.headerRowMinHeight / 2f

        assertEquals(HomeResponsiveMetrics.Reference420.headerTopOffset, rootTopBarOffset)
        assertEquals(36.dp, homeAvatarCenterY)
        assertEquals(homeAvatarCenterY, rootTrailingControlCenterY)
        assertEquals(RootTabLargeTitleMetrics.titleCenterYBelowStatusBar(), rootTrailingControlCenterY)

        // Unified 30dp avatar across Home, Library, and Search centers on the exact 36dp centerline
        assertEquals(30.dp, HomeResponsiveMetrics.Reference420.avatarSize)
        assertEquals(homeAvatarCenterY, RootTabLargeTitleMetrics.controlCenterYBelowStatusBar(USER_AVATAR_DEFAULT_SIZE))
        assertEquals(
            homeAvatarCenterY,
            RootTabLargeTitleMetrics.controlCenterYBelowStatusBar(HomeResponsiveMetrics.Reference420.avatarSize),
        )
    }

    @Test
    fun `every pinnable bottom-bar extra tab is routed through an aligned root-tab host`() {
        assertTrue(AmTabDestination.PinnableExtraTabs.isNotEmpty())
        for (tab in AmTabDestination.PinnableExtraTabs) {
            if (tab == AmTabDestination.DOWNLOADS) {
                assertEquals(
                    RootTabLargeTitleMetrics.topContentPadding(32.dp),
                    computeDownloadsTopContentPadding(statusBarTop = 32.dp, isEmbeddedTab = true),
                )
            } else {
                assertNotNull(
                    "Expected pinnable tab $tab to map to a LibrarySubPage hosted via LibrarySubPageScaffold/SongsScreen",
                    pinnedTabToLibrarySubPage(tab),
                )
            }
        }
    }

    @Test
    fun `pushed sub-pages preserve non-overlapping back-button clearance and MochiCardExpand target`() {
        val pushedTopBarOffset = RootTabLargeTitleMetrics.topOffsetFor(isRootTab = false)
        assertEquals(AmTopChromeMetrics.TopOffset, pushedTopBarOffset)
        assertEquals(DetailCornerChromeMetrics.TopOffset, pushedTopBarOffset)

        val backButtonBottomBelowStatus = pushedTopBarOffset + DetailCornerChromeMetrics.ControlHeight
        val pushedTitleTopBelowStatus = computeLibrarySubPageLargeTitleTopOffsetBelowStatusBar(isRootTab = false)

        // Back button ends at 50dp below status bar; pushed title starts at 60dp (10dp gap, zero overlap)
        assertEquals(50.dp, backButtonBottomBelowStatus)
        assertEquals(60.dp, pushedTitleTopBelowStatus)
        assertEquals(
            LibrarySubPageMetrics.PushedSubPageTopExtraGap,
            pushedTitleTopBelowStatus - backButtonBottomBelowStatus,
        )
        assertEquals(MochiCardExpandMath.DEFAULT_TARGET_TOP_BELOW_STATUS_DP.dp, pushedTitleTopBelowStatus)

        // Both pushed Library subpages and pushed Downloads clear the floating back button identically
        val statusBarTop = 32.dp
        assertEquals(
            statusBarTop + pushedTitleTopBelowStatus,
            computeLibrarySubPageTopContentPadding(statusBarTop = statusBarTop, isRootTab = false),
        )
        assertEquals(
            statusBarTop + pushedTitleTopBelowStatus,
            computeDownloadsTopContentPadding(statusBarTop = statusBarTop, isEmbeddedTab = false),
        )
    }
}
