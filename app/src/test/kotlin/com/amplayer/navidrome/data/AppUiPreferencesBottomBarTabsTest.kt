package com.amplayer.navidrome.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import com.amplayer.navidrome.core.designsystem.components.AmTabDestination
import com.amplayer.navidrome.ui.settings.reorderPinnedBottomBarTabs
import com.amplayer.navidrome.ui.settings.togglePinnedBottomBarTabList
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AppUiPreferencesBottomBarTabsTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun `default snapshot keeps only Home and Library on left bottom capsule`() {
        val defaults = AppUiPrefsSnapshot()
        assertTrue(defaults.pinnedBottomBarTabs.isEmpty())
        assertEquals(
            listOf(AmTabDestination.LISTEN_NOW, AmTabDestination.LIBRARY),
            defaults.bottomBarPrimaryTabs,
        )
    }

    @Test
    fun `pinned bottom bar tabs persist round-trip, clamp to max 2, dedup, and survive unknown keys`() = runBlocking {
        val file = File(folder.root, "bottom_bar_tabs.preferences_pb")
        withDataStore(file) { store ->
            val repo = AppUiPreferencesRepository(dataStore = store, context = null)
            assertTrue(repo.preferences.first().pinnedBottomBarTabs.isEmpty())

            // Fixed / search tabs cannot be toggled in as extras
            repo.togglePinnedBottomBarTab(AmTabDestination.LISTEN_NOW)
            repo.togglePinnedBottomBarTab(AmTabDestination.LIBRARY)
            repo.togglePinnedBottomBarTab(AmTabDestination.SEARCH)
            assertTrue(repo.preferences.first().pinnedBottomBarTabs.isEmpty())

            // Toggle 2 valid extra tabs ON; 3rd toggle is ignored by max-2 limit
            repo.togglePinnedBottomBarTab(AmTabDestination.PLAYLISTS)
            repo.togglePinnedBottomBarTab(AmTabDestination.ALBUMS)
            repo.togglePinnedBottomBarTab(AmTabDestination.SONGS)
            val afterThreeToggles = repo.preferences.first()
            assertEquals(
                listOf(AmTabDestination.PLAYLISTS, AmTabDestination.ALBUMS),
                afterThreeToggles.pinnedBottomBarTabs,
            )
            assertEquals(
                listOf(
                    AmTabDestination.LISTEN_NOW,
                    AmTabDestination.LIBRARY,
                    AmTabDestination.PLAYLISTS,
                    AmTabDestination.ALBUMS,
                ),
                afterThreeToggles.bottomBarPrimaryTabs,
            )

            // Reorder via setPinnedBottomBarTabs with duplicates & overflow -> sanitized cleanly
            repo.setPinnedBottomBarTabs(
                listOf(
                    AmTabDestination.ALBUMS,
                    AmTabDestination.ALBUMS,
                    AmTabDestination.LISTEN_NOW,
                    AmTabDestination.STARRED,
                    AmTabDestination.ARTISTS,
                ),
            )
            assertEquals(
                listOf(AmTabDestination.ALBUMS, AmTabDestination.STARRED),
                repo.preferences.first().pinnedBottomBarTabs,
            )
        }

        // Re-open DataStore and verify persistence + resilience to unknown raw wire keys
        withDataStore(file) { store ->
            val repo = AppUiPreferencesRepository(dataStore = store, context = null)
            assertEquals(
                listOf(AmTabDestination.ALBUMS, AmTabDestination.STARRED),
                repo.preferences.first().pinnedBottomBarTabs,
            )

            store.edit { prefs ->
                prefs[AppUiPreferencesRepository.KEY_PINNED_BOTTOM_BAR_TABS] =
                    "future_unknown,podcasts,podcasts,search,genres,songs"
            }
            assertEquals(
                listOf(AmTabDestination.PODCASTS, AmTabDestination.GENRES),
                repo.preferences.first().pinnedBottomBarTabs,
            )

            // Toggle an existing tab OFF and reset cleanly
            repo.togglePinnedBottomBarTab(AmTabDestination.PODCASTS)
            assertEquals(listOf(AmTabDestination.GENRES), repo.preferences.first().pinnedBottomBarTabs)

            repo.resetPinnedBottomBarTabs()
            assertTrue(repo.preferences.first().pinnedBottomBarTabs.isEmpty())
            assertEquals(
                listOf(AmTabDestination.LISTEN_NOW, AmTabDestination.LIBRARY),
                repo.preferences.first().bottomBarPrimaryTabs,
            )
        }
    }

    @Test
    fun `editor pure helpers enforce max-2 limit and swap pinned order cleanly`() {
        val one = togglePinnedBottomBarTabList(emptyList(), AmTabDestination.PLAYLISTS)
        assertEquals(listOf(AmTabDestination.PLAYLISTS), one)

        val two = togglePinnedBottomBarTabList(one!!, AmTabDestination.STARRED)
        assertEquals(listOf(AmTabDestination.PLAYLISTS, AmTabDestination.STARRED), two)

        // Third add is rejected with null
        assertNull(togglePinnedBottomBarTabList(two!!, AmTabDestination.ALBUMS))
        // Non-pinnable is rejected with null
        assertNull(togglePinnedBottomBarTabList(emptyList(), AmTabDestination.LISTEN_NOW))

        // Reorder swaps cleanly
        assertEquals(
            listOf(AmTabDestination.STARRED, AmTabDestination.PLAYLISTS),
            reorderPinnedBottomBarTabs(two, fromIndex = 0, toIndex = 1),
        )
        assertNull(reorderPinnedBottomBarTabs(two, fromIndex = 0, toIndex = 0))
        assertNull(reorderPinnedBottomBarTabs(two, fromIndex = -1, toIndex = 1))
        assertNull(reorderPinnedBottomBarTabs(one, fromIndex = 0, toIndex = 0))

        // Unpinning an existing tab succeeds even when at max 2
        assertEquals(
            listOf(AmTabDestination.STARRED),
            togglePinnedBottomBarTabList(two, AmTabDestination.PLAYLISTS),
        )
    }

    private suspend fun withDataStore(file: File, block: suspend (DataStore<Preferences>) -> Unit) {
        val job = Job()
        try {
            val store = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + job)) { file }
            block(store)
        } finally {
            job.cancelAndJoin()
        }
    }
}
