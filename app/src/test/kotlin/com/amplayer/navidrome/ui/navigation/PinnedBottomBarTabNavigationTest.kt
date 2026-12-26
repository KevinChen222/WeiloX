package com.amplayer.navidrome.ui.navigation

import androidx.compose.runtime.saveable.SaverScope
import com.amplayer.navidrome.core.designsystem.components.AmTabDestination
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerKind
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.ui.LibrarySubPage
import com.amplayer.navidrome.ui.shell.PinnedPluginPrefetchSlice
import com.amplayer.navidrome.ui.shell.isPinnedTabSupportedForSource
import com.amplayer.navidrome.ui.shell.pinnedTabToLibrarySubPage
import com.amplayer.navidrome.ui.shell.resolvePinnedPluginPrefetchSlice
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PinnedBottomBarTabNavigationTest {

    private val srv = ServerId("srv-pinned")

    @Test
    fun `pinnedTabToLibrarySubPage maps all subpage categories and leaves Downloads and fixed tabs null`() {
        assertEquals(LibrarySubPage.ALL_PLAYLISTS, pinnedTabToLibrarySubPage(AmTabDestination.PLAYLISTS))
        assertEquals(LibrarySubPage.ALL_ARTISTS, pinnedTabToLibrarySubPage(AmTabDestination.ARTISTS))
        assertEquals(LibrarySubPage.ALL_ALBUMS, pinnedTabToLibrarySubPage(AmTabDestination.ALBUMS))
        assertEquals(LibrarySubPage.ALL_SONGS, pinnedTabToLibrarySubPage(AmTabDestination.SONGS))
        assertEquals(LibrarySubPage.STARRED, pinnedTabToLibrarySubPage(AmTabDestination.STARRED))
        assertEquals(LibrarySubPage.ALL_GENRES, pinnedTabToLibrarySubPage(AmTabDestination.GENRES))
        assertEquals(LibrarySubPage.MUSIC_FOLDERS, pinnedTabToLibrarySubPage(AmTabDestination.MUSIC_FOLDERS))
        assertEquals(LibrarySubPage.ALL_PODCASTS, pinnedTabToLibrarySubPage(AmTabDestination.PODCASTS))

        assertNull(pinnedTabToLibrarySubPage(AmTabDestination.DOWNLOADS))
        assertNull(pinnedTabToLibrarySubPage(AmTabDestination.LISTEN_NOW))
        assertNull(pinnedTabToLibrarySubPage(AmTabDestination.LIBRARY))
        assertNull(pinnedTabToLibrarySubPage(AmTabDestination.SEARCH))
    }

    @Test
    fun `isPinnedTabSupportedForSource handles Subsonic, Local, and Plugin source capabilities gracefully`() {
        // Subsonic & Local support all standard Library tabs except Podcasts
        for (kind in listOf(ServerKind.SUBSONIC, ServerKind.LOCAL_FOLDER)) {
            assertTrue(isPinnedTabSupportedForSource(AmTabDestination.PLAYLISTS, kind))
            assertTrue(isPinnedTabSupportedForSource(AmTabDestination.ARTISTS, kind))
            assertTrue(isPinnedTabSupportedForSource(AmTabDestination.ALBUMS, kind))
            assertTrue(isPinnedTabSupportedForSource(AmTabDestination.SONGS, kind))
            assertTrue(isPinnedTabSupportedForSource(AmTabDestination.STARRED, kind))
            assertTrue(isPinnedTabSupportedForSource(AmTabDestination.GENRES, kind))
            assertTrue(isPinnedTabSupportedForSource(AmTabDestination.DOWNLOADS, kind))
            assertTrue(isPinnedTabSupportedForSource(AmTabDestination.MUSIC_FOLDERS, kind))
            assertFalse(isPinnedTabSupportedForSource(AmTabDestination.PODCASTS, kind))
        }

        // Plugin without podcast or library capabilities
        val minimalPluginCaps = SourceCapabilities(
            supportsPodcasts = false,
            supportsUserSubscribedPodcasts = false,
            supportsRecommendPodcasts = false,
            supportsUserLikedSongs = false,
            supportsUserSavedAlbums = false,
            supportsUserFollowedArtists = false,
        )
        assertTrue(isPinnedTabSupportedForSource(AmTabDestination.PLAYLISTS, ServerKind.PLUGIN, pluginCapabilities = minimalPluginCaps))
        assertTrue(isPinnedTabSupportedForSource(AmTabDestination.DOWNLOADS, ServerKind.PLUGIN, pluginCapabilities = minimalPluginCaps))
        assertFalse(isPinnedTabSupportedForSource(AmTabDestination.GENRES, ServerKind.PLUGIN, pluginCapabilities = minimalPluginCaps))
        assertFalse(isPinnedTabSupportedForSource(AmTabDestination.MUSIC_FOLDERS, ServerKind.PLUGIN, pluginCapabilities = minimalPluginCaps))
        assertFalse(isPinnedTabSupportedForSource(AmTabDestination.PODCASTS, ServerKind.PLUGIN, pluginCapabilities = minimalPluginCaps))
        assertFalse(isPinnedTabSupportedForSource(AmTabDestination.SONGS, ServerKind.PLUGIN, pluginCapabilities = minimalPluginCaps))
        assertFalse(isPinnedTabSupportedForSource(AmTabDestination.ALBUMS, ServerKind.PLUGIN, pluginCapabilities = minimalPluginCaps))
        assertFalse(isPinnedTabSupportedForSource(AmTabDestination.ARTISTS, ServerKind.PLUGIN, pluginCapabilities = minimalPluginCaps))
        assertFalse(isPinnedTabSupportedForSource(AmTabDestination.STARRED, ServerKind.PLUGIN, pluginCapabilities = minimalPluginCaps))

        // Plugin with full capabilities + podcasts
        val richPluginCaps = SourceCapabilities(
            supportsPodcasts = true,
            supportsUserLikedSongs = true,
            supportsUserSavedAlbums = true,
            supportsUserFollowedArtists = true,
        )
        assertTrue(isPinnedTabSupportedForSource(AmTabDestination.PODCASTS, ServerKind.PLUGIN, pluginCapabilities = richPluginCaps))
        assertTrue(isPinnedTabSupportedForSource(AmTabDestination.SONGS, ServerKind.PLUGIN, pluginCapabilities = richPluginCaps))
        assertTrue(isPinnedTabSupportedForSource(AmTabDestination.ALBUMS, ServerKind.PLUGIN, pluginCapabilities = richPluginCaps))
        assertTrue(isPinnedTabSupportedForSource(AmTabDestination.ARTISTS, ServerKind.PLUGIN, pluginCapabilities = richPluginCaps))
        assertTrue(isPinnedTabSupportedForSource(AmTabDestination.STARRED, ServerKind.PLUGIN, pluginCapabilities = richPluginCaps))
    }

    @Test
    fun `pinned tab tracks Search return target, Saver round-trip, pop-to-root, reselect, and unpin fallback`() = runBlocking {
        var nowMs = 1_000L
        val nav = AppShellNavigationState(
            uptimeMsProvider = { nowMs },
            eventLogger = { _, _ -> },
        )
        val reselects = mutableListOf<AmTabDestination>()
        val collector = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            nav.tabReselectEvents.collect { reselects.add(it) }
        }

        // Switch to pinned Playlists tab and push a PlaylistDetail
        nav.selectTab(AmTabDestination.PLAYLISTS) {}
        assertEquals(AmTabDestination.PLAYLISTS, nav.selectedTab)
        assertEquals(AmTabDestination.PLAYLISTS, nav.lastPrimaryTab)

        nav.pushRoute(BrowseRoute.PlaylistDetail(srv, "pl-1"))
        assertTrue(nav.canPopBrowseRoute)

        // Tapping active pinned tab pops back to pinned tab root
        nowMs += 400L
        assertEquals(
            TabTapAction.POP_TO_TAB_ROOT,
            nav.handleTabTap(tab = AmTabDestination.PLAYLISTS, isDockVisuallyMinimized = false),
        )
        assertEquals(BrowseRoute.TabRoot, nav.currentRoute)
        assertTrue(reselects.isEmpty())

        // Tapping active pinned tab again emits RESELECT_TAB_ROOT -> SCROLL_TO_TOP when scrolled, NO_OP at top
        nowMs += 200L
        assertEquals(
            TabTapAction.RESELECT_TAB_ROOT,
            nav.handleTabTap(tab = AmTabDestination.PLAYLISTS, isDockVisuallyMinimized = false),
        )
        assertEquals(listOf(AmTabDestination.PLAYLISTS), reselects)
        assertEquals(
            RootTabReselectOutcome.SCROLL_TO_TOP,
            resolveRootTabReselectOutcome(
                tab = AmTabDestination.PLAYLISTS,
                firstVisibleItemIndex = 3,
                firstVisibleItemScrollOffset = 50,
                isScrollToTopInProgress = false,
                isHomeRefreshing = false,
            ),
        )
        assertEquals(
            RootTabReselectOutcome.NO_OP,
            resolveRootTabReselectOutcome(
                tab = AmTabDestination.PLAYLISTS,
                firstVisibleItemIndex = 0,
                firstVisibleItemScrollOffset = 0,
                isScrollToTopInProgress = false,
                isHomeRefreshing = false,
            ),
        )

        // Enter Search from pinned tab -> return circle returns straight back to Playlists
        nav.selectTab(AmTabDestination.SEARCH) {}
        assertEquals(AmTabDestination.SEARCH, nav.selectedTab)
        assertEquals(AmTabDestination.PLAYLISTS, nav.lastPrimaryTab)

        // Saver round-trips pinned lastPrimaryTab
        val scope = SaverScope { true }
        val saved = with(AppShellNavigationState.Saver) { scope.save(nav) }!!
        val restored = AppShellNavigationState.Saver.restore(saved)!!
        assertEquals(AmTabDestination.SEARCH, restored.selectedTab)
        assertEquals(AmTabDestination.PLAYLISTS, restored.lastPrimaryTab)

        nav.exitSearchToPreviousTab()
        assertEquals(AmTabDestination.PLAYLISTS, nav.selectedTab)

        // Unpinning Playlists falls back cleanly to LISTEN_NOW
        nav.ensureValidSelectedTab(AmTabDestination.DefaultPrimaryTabs)
        assertEquals(AmTabDestination.LISTEN_NOW, nav.selectedTab)
        assertEquals(AmTabDestination.LISTEN_NOW, nav.lastPrimaryTab)
        assertEquals(BrowseRoute.TabRoot, nav.currentRoute)

        collector.cancel()
    }

    @Test
    fun `resolvePinnedPluginPrefetchSlice scopes each pinned tab to its own slice instead of root fan-out`() {
        assertEquals(PinnedPluginPrefetchSlice.PLAYLISTS, resolvePinnedPluginPrefetchSlice(LibrarySubPage.ALL_PLAYLISTS))
        assertEquals(PinnedPluginPrefetchSlice.SAVED_ALBUMS, resolvePinnedPluginPrefetchSlice(LibrarySubPage.ALL_ALBUMS))
        assertEquals(PinnedPluginPrefetchSlice.FOLLOWED_ARTISTS, resolvePinnedPluginPrefetchSlice(LibrarySubPage.ALL_ARTISTS))
        assertEquals(PinnedPluginPrefetchSlice.LIKED_SONGS, resolvePinnedPluginPrefetchSlice(LibrarySubPage.ALL_SONGS))
        assertEquals(PinnedPluginPrefetchSlice.PODCASTS, resolvePinnedPluginPrefetchSlice(LibrarySubPage.ALL_PODCASTS))
        assertEquals(PinnedPluginPrefetchSlice.STARRED_ROOT, resolvePinnedPluginPrefetchSlice(LibrarySubPage.STARRED))
        assertEquals(PinnedPluginPrefetchSlice.NONE, resolvePinnedPluginPrefetchSlice(LibrarySubPage.ALL_GENRES))
        assertEquals(PinnedPluginPrefetchSlice.NONE, resolvePinnedPluginPrefetchSlice(LibrarySubPage.MUSIC_FOLDERS))
    }
}
