package com.amplayer.navidrome.ui.navigation

import androidx.compose.runtime.saveable.SaverScope
import com.amplayer.navidrome.core.designsystem.components.AmTabDestination
import com.amplayer.navidrome.core.model.ArtistAlbumSortOrder
import com.amplayer.navidrome.core.model.ServerId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class AppShellNavigationStateTest {

    private val srv = ServerId("srv-1")

    @Test
    fun `pushRoute debounces accidental rapid double push, unwinds cycles, and pops cleanly`() {
        var nowMs = 1_000L
        val state = AppShellNavigationState(
            uptimeMsProvider = { nowMs },
            eventLogger = { _, _ -> },
        )
        val syncedRoutes = mutableListOf<BrowseRoute>()

        val albumA = BrowseRoute.AlbumDetail(srv, "alb-a")
        val artistX = BrowseRoute.ArtistDetail(srv, "art-x", "Artist X")

        assertTrue(state.pushRoute(albumA, onSyncRoute = syncedRoutes::add))
        assertEquals(albumA, state.currentRoute)
        assertTrue(state.canPopBrowseRoute)
        assertTrue(state.lastNavForward)
        assertFalse(state.lastNavWasRootSwitch)

        // Accidental double tap within 280ms is ignored
        nowMs += 100L
        assertFalse(state.pushRoute(albumA, onSyncRoute = syncedRoutes::add))
        assertEquals(2, state.backStack.size)

        // Push Artist X
        nowMs += 300L
        assertTrue(state.pushRoute(artistX, onSyncRoute = syncedRoutes::add))
        assertEquals(3, state.backStack.size)
        assertEquals(artistX, state.currentRoute)

        // Cycle back to Album A -> unwinds backward and triggers onSyncRoute
        nowMs += 300L
        assertTrue(state.pushRoute(albumA, onSyncRoute = syncedRoutes::add))
        assertEquals(2, state.backStack.size)
        assertEquals(albumA, state.currentRoute)
        assertFalse(state.lastNavForward)
        assertEquals(listOf<BrowseRoute>(albumA), syncedRoutes)

        // Pop back to TabRoot
        assertTrue(state.popRoute(onSyncRoute = syncedRoutes::add))
        assertEquals(BrowseRoute.TabRoot, state.currentRoute)
        assertFalse(state.canPopBrowseRoute)

        // Pop at root is a safe no-op
        assertFalse(state.popRoute(onSyncRoute = syncedRoutes::add))
    }

    @Test
    fun `pushRoute with silent flag suppresses slide transition, deduplicates identical top album without rebuild, and resets on subsequent nav`() {
        var nowMs = 1_000L
        val state = AppShellNavigationState(
            uptimeMsProvider = { nowMs },
            eventLogger = { _, _ -> },
        )
        val albumA = BrowseRoute.AlbumDetail(srv, "alb-a")
        val artistX = BrowseRoute.ArtistDetail(srv, "art-x", "Artist X")

        // Silent push underneath expanded Now Playing marks ROOT_FADE (no horizontal slide)
        assertTrue(state.pushRoute(albumA, silent = true))
        assertEquals(albumA, state.currentRoute)
        assertTrue(state.lastNavForward)
        assertTrue(state.lastNavWasRootSwitch)
        assertTrue(state.lastNavWasSilent)
        val originalAlbumEntry = state.currentEntry

        // Repeating the exact same (serverId, albumId) well past debounce window reuses entry in place
        nowMs += 5_000L
        assertFalse(state.pushRoute(BrowseRoute.AlbumDetail(srv, "alb-a"), silent = true))
        assertEquals(2, state.backStack.size)
        assertEquals(originalAlbumEntry, state.currentEntry)

        // Normal push clears silent & rootSwitch flags so regular iOS parallax PUSH applies
        nowMs += 500L
        assertTrue(state.pushRoute(artistX, silent = false))
        assertFalse(state.lastNavWasRootSwitch)
        assertFalse(state.lastNavWasSilent)
        assertTrue(state.lastNavForward)

        // Silent unwind back to existing Album A reuses original entry ID with silent flag set
        nowMs += 500L
        assertTrue(state.pushRoute(albumA, silent = true))
        assertEquals(2, state.backStack.size)
        assertEquals(originalAlbumEntry, state.currentEntry)
        assertFalse(state.lastNavForward)
        assertTrue(state.lastNavWasRootSwitch)
        assertTrue(state.lastNavWasSilent)

        // Popping back to TabRoot clears silent & rootSwitch flags for normal iOS POP animation
        assertTrue(state.popRoute())
        assertFalse(state.lastNavWasRootSwitch)
        assertFalse(state.lastNavWasSilent)
        assertFalse(state.lastNavForward)
        assertEquals(BrowseRoute.TabRoot, state.currentRoute)
    }

    @Test
    fun `selectTab enters search browse without auto-focusing, tracks lastPrimaryTab, and manages active search lifecycle`() {
        val state = AppShellNavigationState(
            uptimeMsProvider = { 1_000L },
            eventLogger = { _, _ -> },
        )
        var clearCount = 0

        // Start from LIBRARY so we verify lastPrimaryTab tracks LIBRARY cleanly
        state.selectTab(AmTabDestination.LIBRARY) { clearCount++ }
        assertEquals(AmTabDestination.LIBRARY, state.lastPrimaryTab)

        state.updateDockMinimized(true)
        state.pushRoute(BrowseRoute.AlbumDetail(srv, "alb-1"))
        state.markClearSearchOnNextOpen()

        // Selecting SEARCH clears stale query after playback, enters Browse (isSearchActive = false),
        // and does NOT auto-open keyboard until the user taps the bottom Search Bar.
        state.selectTab(AmTabDestination.SEARCH) { clearCount++ }
        assertEquals(AmTabDestination.SEARCH, state.selectedTab)
        assertEquals(AmTabDestination.LIBRARY, state.lastPrimaryTab)
        assertEquals(BrowseRoute.TabRoot, state.currentRoute)
        assertFalse(state.isDockMinimized)
        assertFalse(state.isSearchActive)
        assertTrue(state.lastNavWasRootSwitch)
        assertEquals(1, clearCount)
        assertEquals(0, state.searchAutoFocusToken)
        assertFalse(state.clearSearchQueryOnNextOpen)

        // Tapping the Search Bar activates search input & requests IME focus
        state.activateSearchInput()
        assertTrue(state.isSearchActive)
        assertEquals(1, state.searchAutoFocusToken)

        // Tapping the external X button exits Active Search back to Search Browse and clears query
        state.exitSearchInput { clearCount++ }
        assertFalse(state.isSearchActive)
        assertEquals(AmTabDestination.SEARCH, state.selectedTab)
        assertEquals(2, clearCount)

        // Tapping the left previous-tab circle returns to LIBRARY
        state.exitSearchToPreviousTab()
        assertEquals(AmTabDestination.LIBRARY, state.selectedTab)
        assertFalse(state.isSearchActive)

        // App Shortcut opens Search directly into Active Search with auto-focus
        state.openSearchFromShortcut { clearCount++ }
        assertEquals(AmTabDestination.SEARCH, state.selectedTab)
        assertEquals(AmTabDestination.LIBRARY, state.lastPrimaryTab)
        assertTrue(state.isSearchActive)
        assertEquals(2, state.searchAutoFocusToken)

        // Marking clear then editing query cancels the pending clear
        state.markClearSearchOnNextOpen()
        state.onSearchQueryEdited()
        state.selectTab(AmTabDestination.SEARCH) { clearCount++ }
        assertEquals(2, clearCount)
    }

    @Test
    fun `modal overlay helpers refresh storage stats only for Settings and Downloads`() {
        val state = AppShellNavigationState(eventLogger = { _, _ -> })
        var refreshCount = 0

        state.openModal(AppShellModalOverlay.SERVERS, forward = true) { refreshCount++ }
        assertEquals(AppShellModalOverlay.SERVERS, state.modalOverlay)
        assertTrue(state.isModalOpen)
        assertEquals(0, refreshCount)

        state.openModal(AppShellModalOverlay.SETTINGS, forward = true) { refreshCount++ }
        assertEquals(AppShellModalOverlay.SETTINGS, state.modalOverlay)
        assertEquals(1, refreshCount)

        state.openDownloadsFrom(AppShellModalOverlay.SETTINGS) { refreshCount++ }
        assertEquals(AppShellModalOverlay.DOWNLOADS, state.modalOverlay)
        assertEquals(AppShellModalOverlay.SETTINGS, state.downloadsReturnTarget)
        assertTrue(state.modalNavForward)
        assertEquals(2, refreshCount)

        state.openServersFrom(AppShellModalOverlay.NONE)
        assertEquals(AppShellModalOverlay.SERVERS, state.modalOverlay)
        assertEquals(AppShellModalOverlay.NONE, state.serversReturnTarget)
        assertTrue(state.modalNavForward)
        assertEquals(2, refreshCount)

        state.openServersFrom(AppShellModalOverlay.SETTINGS)
        assertEquals(AppShellModalOverlay.SERVERS, state.modalOverlay)
        assertEquals(AppShellModalOverlay.SETTINGS, state.serversReturnTarget)

        state.closeModal()
        assertEquals(AppShellModalOverlay.NONE, state.modalOverlay)
        assertFalse(state.isModalOpen)
        assertFalse(state.modalNavForward)
    }

    @Test
    fun `resetForServerSwitch collapses sheet, resets browse stack, and preserves Licenses on sign-out`() {
        val state = AppShellNavigationState(
            uptimeMsProvider = { 1_000L },
            eventLogger = { _, _ -> },
        )
        var collapseCount = 0

        state.updateDockMinimized(true)
        state.pushRoute(BrowseRoute.AlbumDetail(srv, "alb-1"))
        state.openModal(AppShellModalOverlay.SETTINGS, forward = true)

        // Sign-out closes Settings modal
        state.resetForServerSwitch(nextServerId = null) { collapseCount++ }
        assertEquals(1, collapseCount)
        assertFalse(state.isDockMinimized)
        assertEquals(BrowseRoute.TabRoot, state.currentRoute)
        assertEquals(AppShellModalOverlay.NONE, state.modalOverlay)

        // Sign-out preserves LICENSES modal
        state.openModal(AppShellModalOverlay.LICENSES, forward = true)
        state.resetForServerSwitch(nextServerId = null) { collapseCount++ }
        assertEquals(AppShellModalOverlay.LICENSES, state.modalOverlay)
    }

    @Test
    fun `Saver round-trips persisted navigation flags and gracefully falls back on invalid or truncated lists`() {
        val original = AppShellNavigationState(
            initialSelectedTab = AmTabDestination.SEARCH,
            initialClearSearchQueryOnNextOpen = true,
            initialModalOverlay = AppShellModalOverlay.DOWNLOADS,
            initialDownloadsReturnTarget = AppShellModalOverlay.SETTINGS,
            initialServersReturnTarget = AppShellModalOverlay.NONE,
            initialDockMinimized = true,
            initialLastPrimaryTab = AmTabDestination.LIBRARY,
            initialSearchActive = true,
            eventLogger = { _, _ -> },
        )
        val scope = SaverScope { true }
        val saved = with(AppShellNavigationState.Saver) { scope.save(original) }!!
        val restored = AppShellNavigationState.Saver.restore(saved)!!

        assertEquals(AmTabDestination.SEARCH, restored.selectedTab)
        assertEquals(AmTabDestination.LIBRARY, restored.lastPrimaryTab)
        assertTrue(restored.isSearchActive)
        assertTrue(restored.clearSearchQueryOnNextOpen)
        assertEquals(AppShellModalOverlay.DOWNLOADS, restored.modalOverlay)
        assertEquals(AppShellModalOverlay.SETTINGS, restored.downloadsReturnTarget)
        assertEquals(AppShellModalOverlay.NONE, restored.serversReturnTarget)
        assertTrue(restored.isDockMinimized)

        // Corrupted / truncated lists fall back to safe defaults without crashing
        val corrupted = listOf("UNKNOWN_TAB", false, "BAD_MODAL")
        val fallback = AppShellNavigationState.Saver.restore(corrupted)!!
        assertEquals(AmTabDestination.LISTEN_NOW, fallback.selectedTab)
        assertEquals(AmTabDestination.LISTEN_NOW, fallback.lastPrimaryTab)
        assertFalse(fallback.isSearchActive)
        assertEquals(AppShellModalOverlay.NONE, fallback.modalOverlay)
        assertEquals(AppShellModalOverlay.NONE, fallback.downloadsReturnTarget)
        assertEquals(AppShellModalOverlay.SETTINGS, fallback.serversReturnTarget)
        assertFalse(fallback.isDockMinimized)
    }

    @Test
    fun `BrowseDetailScrollStates preserves ArtistDetail LazyListState and sort order across AlbumDetail push-pop and prunes popped entries`() {
        val store = BrowseDetailScrollStates(maxEntries = 3)
        val nav = AppShellNavigationState(
            uptimeMsProvider = { 1_000L },
            eventLogger = { _, _ -> },
        )

        // Push ArtistDetail and acquire its LazyListState + custom sort order
        nav.pushRoute(BrowseRoute.ArtistDetail(srv, "art-1", "Rihanna"))
        val artistEntryId = nav.currentEntry.id
        val artistListState = store.listStateFor(artistEntryId)
        store.updateArtistSortOrder(artistEntryId, ArtistAlbumSortOrder.RELEASE_YEAR_ASC)

        // Push AlbumDetail on top (simulates ArtistDetail leaving IosParallaxNavHost composition)
        nav.pushRoute(BrowseRoute.AlbumDetail(srv, "alb-1"))
        val albumEntryId = nav.currentEntry.id
        val albumListState = store.listStateFor(albumEntryId)

        // Retain entries currently on backStack: ArtistDetail stays preserved
        store.retainEntries(nav.backStack.mapTo(HashSet()) { it.id }, protectedEntryId = artistEntryId)
        assertSame(artistListState, store.listStateFor(artistEntryId))
        assertSame(albumListState, store.listStateFor(albumEntryId))
        assertEquals(ArtistAlbumSortOrder.RELEASE_YEAR_ASC, store.artistSortOrderFor(artistEntryId))

        // Pop AlbumDetail back to ArtistDetail: exact same LazyListState instance returns
        assertTrue(nav.popRoute())
        assertEquals(artistEntryId, nav.currentEntry.id)
        store.retainEntries(nav.backStack.mapTo(HashSet()) { it.id }, protectedEntryId = albumEntryId)
        assertSame(artistListState, store.listStateFor(artistEntryId))

        // Once popped AlbumDetail disposes, removing it frees memory without affecting ArtistDetail
        store.remove(albumEntryId)
        assertEquals(1, store.trackedListStateCount)
        assertSame(artistListState, store.listStateFor(artistEntryId))
        assertEquals(ArtistAlbumSortOrder.RELEASE_YEAR_ASC, store.artistSortOrderFor(artistEntryId))

        // Popping ArtistDetail itself and pruning releases its state; reopening allocates a fresh one
        assertTrue(nav.popRoute())
        store.retainEntries(nav.backStack.mapTo(HashSet()) { it.id })
        assertEquals(0, store.trackedListStateCount)
        assertEquals(0, store.trackedSortOrderCount)
        assertNotSame(artistListState, store.listStateFor(artistEntryId))
    }

    @Test
    fun `BrowseDetailScrollStates enforces bounded LRU cap`() {
        val store = BrowseDetailScrollStates(maxEntries = 2)
        val s1 = store.listStateFor(1L)
        val s2 = store.listStateFor(2L)
        assertEquals(2, store.trackedListStateCount)
        assertSame(s1, store.listStateFor(1L)) // Touch 1L so 2L is eldest

        store.listStateFor(3L)
        assertEquals(2, store.trackedListStateCount)
        assertSame(s1, store.listStateFor(1L))
        assertNotSame(s2, store.listStateFor(2L))
    }
}
