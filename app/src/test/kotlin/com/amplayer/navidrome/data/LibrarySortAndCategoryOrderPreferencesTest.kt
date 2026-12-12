package com.amplayer.navidrome.data

import androidx.compose.ui.graphics.Color
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import com.amplayer.navidrome.core.model.ArtistAlbumSortOrder
import com.amplayer.navidrome.core.model.LibraryAlbumSortOrder
import com.amplayer.navidrome.core.model.LibrarySongSortOrder
import com.amplayer.navidrome.core.model.LocalDirectorySortOrder
import com.amplayer.navidrome.ui.buildLibrarySongsSortMenuActions
import com.amplayer.navidrome.ui.resolveLibrarySongSortOrderFromMenuAction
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

class LibrarySortAndCategoryOrderPreferencesTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun `all four library sort orders persist across sessions and fall back on invalid values`() = runBlocking {
        val file = File(folder.root, "sort_orders.preferences_pb")

        withDataStore(file) { store ->
            val repo = AppUiPreferencesRepository(dataStore = store, context = null)
            val initial = repo.preferences.first()
            assertEquals(LibraryAlbumSortOrder.RECENTLY_ADDED, initial.libraryAlbumSortOrder)
            assertEquals(ArtistAlbumSortOrder.Default, initial.artistAlbumSortOrder)
            assertEquals(LocalDirectorySortOrder.Default, initial.localDirectorySortOrder)
            assertEquals(LibrarySongSortOrder.Default, initial.librarySongSortOrder)

            repo.setLibraryAlbumSortOrder(LibraryAlbumSortOrder.RELEASE_YEAR_ASC)
            repo.setArtistAlbumSortOrder(ArtistAlbumSortOrder.SONG_COUNT_DESC)
            repo.setLocalDirectorySortOrder(LocalDirectorySortOrder.TRACK_NUMBER)
            repo.setLibrarySongSortOrder(LibrarySongSortOrder.DURATION_DESC)
        }

        // Simulate app restart with fresh DataStore & Repository instance
        withDataStore(file) { store ->
            val repo = AppUiPreferencesRepository(dataStore = store, context = null)
            val restored = repo.preferences.first()
            assertEquals(LibraryAlbumSortOrder.RELEASE_YEAR_ASC, restored.libraryAlbumSortOrder)
            assertEquals(ArtistAlbumSortOrder.SONG_COUNT_DESC, restored.artistAlbumSortOrder)
            assertEquals(LocalDirectorySortOrder.TRACK_NUMBER, restored.localDirectorySortOrder)
            assertEquals(LibrarySongSortOrder.DURATION_DESC, restored.librarySongSortOrder)

            // Corrupt values fall back cleanly to defaults
            store.edit { prefs ->
                prefs[AppUiPreferencesRepository.KEY_LIBRARY_ALBUM_SORT_ORDER] = "UNKNOWN_ALBUM_SORT"
                prefs[AppUiPreferencesRepository.KEY_ARTIST_ALBUM_SORT_ORDER] = "UNKNOWN_ARTIST_SORT"
                prefs[AppUiPreferencesRepository.KEY_LOCAL_DIRECTORY_SORT_ORDER] = "UNKNOWN_LOCAL_SORT"
                prefs[AppUiPreferencesRepository.KEY_LIBRARY_SONG_SORT_ORDER] = "UNKNOWN_SONG_SORT"
            }
            val fallback = repo.preferences.first()
            assertEquals(LibraryAlbumSortOrder.RECENTLY_ADDED, fallback.libraryAlbumSortOrder)
            assertEquals(ArtistAlbumSortOrder.Default, fallback.artistAlbumSortOrder)
            assertEquals(LocalDirectorySortOrder.Default, fallback.localDirectorySortOrder)
            assertEquals(LibrarySongSortOrder.Default, fallback.librarySongSortOrder)
        }
    }

    @Test
    fun `libraryCategoryOrder persists across restarts and backfills newly added categories like SONGS`() = runBlocking {
        val file = File(folder.root, "category_order.preferences_pb")

        // Simulate legacy persisted order before SONGS was added (plus an unknown & duplicate entry)
        withDataStore(file) { store ->
            store.edit { prefs ->
                prefs[AppUiPreferencesRepository.KEY_LIBRARY_CATEGORY_ORDER] =
                    "ALBUMS,PLAYLISTS,UNKNOWN_KEY,ALBUMS,STARRED"
            }
        }

        withDataStore(file) { store ->
            val repo = AppUiPreferencesRepository(dataStore = store, context = null)
            val snapshot = repo.preferences.first()
            assertEquals(
                listOf(
                    LibraryCategoryKey.DOWNLOADS,
                    LibraryCategoryKey.ALBUMS,
                    LibraryCategoryKey.PLAYLISTS,
                    LibraryCategoryKey.STARRED,
                    LibraryCategoryKey.ARTISTS,
                    LibraryCategoryKey.SONGS,
                    LibraryCategoryKey.GENRES,
                    LibraryCategoryKey.MUSIC_FOLDERS,
                    LibraryCategoryKey.PODCASTS,
                ),
                snapshot.orderedLibraryCategories,
            )

            // Reorder with SONGS moved to the top and DOWNLOADS moved down, then persist
            val customOrder = listOf(
                LibraryCategoryKey.SONGS,
                LibraryCategoryKey.ALBUMS,
                LibraryCategoryKey.DOWNLOADS,
                LibraryCategoryKey.ARTISTS,
                LibraryCategoryKey.PLAYLISTS,
                LibraryCategoryKey.STARRED,
                LibraryCategoryKey.GENRES,
                LibraryCategoryKey.MUSIC_FOLDERS,
                LibraryCategoryKey.PODCASTS,
            )
            repo.setLibraryCategoryOrder(customOrder)
        }

        // Verify persistence after restart and visibleLibraryCategories preserves custom order + hiding DOWNLOADS
        withDataStore(file) { store ->
            val repo = AppUiPreferencesRepository(dataStore = store, context = null)
            repo.toggleLibraryCategoryVisible(LibraryCategoryKey.GENRES)
            repo.toggleLibraryCategoryVisible(LibraryCategoryKey.DOWNLOADS)
            val restored = repo.preferences.first()
            assertEquals(LibraryCategoryKey.SONGS, restored.orderedLibraryCategories.first())
            assertEquals(LibraryCategoryKey.DOWNLOADS, restored.orderedLibraryCategories[2])
            assertEquals(
                listOf(
                    LibraryCategoryKey.SONGS,
                    LibraryCategoryKey.ALBUMS,
                    LibraryCategoryKey.ARTISTS,
                    LibraryCategoryKey.PLAYLISTS,
                    LibraryCategoryKey.STARRED,
                    LibraryCategoryKey.MUSIC_FOLDERS,
                    LibraryCategoryKey.PODCASTS,
                ),
                restored.visibleLibraryCategories,
            )
        }
    }

    @Test
    fun `LibrarySongsScreen sort menu actions match LibrarySongSortOrder and resolve cleanly`() {
        val actions = buildLibrarySongsSortMenuActions(
            selectedSortOrder = LibrarySongSortOrder.RECENTLY_ADDED,
            activeTint = Color.Red,
            canRefreshOnline = true,
        )
        val sortActions = actions.filter { it.groupId == 0 }
        assertEquals(LibrarySongSortOrder.entries.size, sortActions.size)
        val activeSort = sortActions.single { it.isActive }
        assertEquals(LibrarySongSortOrder.RECENTLY_ADDED, resolveLibrarySongSortOrderFromMenuAction(activeSort.id))
        assertTrue(actions.any { it.groupId == 1 && it.label.contains("Refresh") })
        assertNull(resolveLibrarySongSortOrderFromMenuAction("library_songs_refresh"))
    }

    private suspend fun withDataStore(
        file: File,
        block: suspend (DataStore<Preferences>) -> Unit,
    ) {
        val job = Job()
        val scope = CoroutineScope(Dispatchers.IO + job)
        val store = PreferenceDataStoreFactory.create(
            scope = scope,
            produceFile = { file },
        )
        try {
            block(store)
        } finally {
            job.cancelAndJoin()
        }
    }
}
