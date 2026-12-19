package com.amplayer.navidrome.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import com.amplayer.navidrome.ui.home.reorderHomeSections
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AppUiPreferencesHomeAndCloudQueueTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun `HomeSectionKey defaults keep original 5 shelves ON and 6 newly added sections OFF`() {
        val defaults = AppUiPrefsSnapshot()
        assertEquals(HomeSectionKey.entries, defaults.orderedHomeSections)
        assertEquals(
            setOf(
                HomeSectionKey.RECENT,
                HomeSectionKey.NEWEST,
                HomeSectionKey.FREQUENT,
                HomeSectionKey.STARRED_ALBUMS,
                HomeSectionKey.RANDOM_ALBUMS,
            ),
            defaults.enabledHomeSections,
        )
        assertEquals(
            setOf(
                HomeSectionKey.RANDOM_SONGS,
                HomeSectionKey.RANDOM_ARTISTS,
                HomeSectionKey.ARTIST_RADIO,
                HomeSectionKey.PLAYLISTS,
                HomeSectionKey.GENRES,
                HomeSectionKey.STARRED_SONGS,
            ),
            defaults.hiddenHomeSections,
        )
        assertTrue(defaults.cloudQueueSyncEnabled)
        assertFalse(defaults.cloudQueueAutoResumeEnabled)
    }

    @Test
    fun `HomeSectionKey normalizeOrder deduplicates and backfills missing keys for forward compatibility`() {
        val partial = listOf(
            HomeSectionKey.GENRES,
            HomeSectionKey.RECENT,
            HomeSectionKey.GENRES,
        )
        val normalized = HomeSectionKey.normalizeOrder(partial)
        assertEquals(HomeSectionKey.entries.size, normalized.size)
        assertEquals(HomeSectionKey.GENRES, normalized[0])
        assertEquals(HomeSectionKey.RECENT, normalized[1])
        assertEquals(HomeSectionKey.NEWEST, normalized[2])

        val fromRaw = HomeSectionKey.normalizeOrderFromRaw(
            listOf("artist_radio", "UNKNOWN_FUTURE_SECTION", "STARRED_SONGS", "artist_radio"),
        )
        assertEquals(HomeSectionKey.entries.size, fromRaw.size)
        assertEquals(HomeSectionKey.ARTIST_RADIO, fromRaw[0])
        assertEquals(HomeSectionKey.STARRED_SONGS, fromRaw[1])
        assertEquals(HomeSectionKey.RECENT, fromRaw[2])
    }

    @Test
    fun `Home sections and Cloud Queue preferences persist round-trip and reset cleanly`() = runBlocking {
        val file = File(folder.root, "home_and_cloud_queue.preferences_pb")
        val customOrder = listOf(
            HomeSectionKey.ARTIST_RADIO,
            HomeSectionKey.RANDOM_SONGS,
            HomeSectionKey.RECENT,
        )
        withDataStore(file) { store ->
            val repo = AppUiPreferencesRepository(dataStore = store, context = null)
            val initial = repo.preferences.first()
            assertEquals(HomeSectionKey.DefaultHidden, initial.hiddenHomeSections)
            assertTrue(initial.cloudQueueSyncEnabled)
            assertFalse(initial.cloudQueueAutoResumeEnabled)

            // Toggle an opt-in section ON and an existing section OFF
            repo.toggleHomeSection(HomeSectionKey.ARTIST_RADIO)
            repo.toggleHomeSection(HomeSectionKey.RANDOM_ALBUMS)
            repo.setHomeSectionOrder(customOrder)
            repo.setCloudQueueSyncEnabled(false)
            repo.setCloudQueueAutoResumeEnabled(true)

            val updated = repo.preferences.first()
            assertFalse(HomeSectionKey.ARTIST_RADIO in updated.hiddenHomeSections)
            assertTrue(HomeSectionKey.RANDOM_ALBUMS in updated.hiddenHomeSections)
            assertEquals(HomeSectionKey.ARTIST_RADIO, updated.orderedHomeSections[0])
            assertEquals(HomeSectionKey.RANDOM_SONGS, updated.orderedHomeSections[1])
            assertEquals(HomeSectionKey.RECENT, updated.orderedHomeSections[2])
            assertFalse(updated.cloudQueueSyncEnabled)
            assertTrue(updated.cloudQueueAutoResumeEnabled)
        }

        // Re-open DataStore to verify disk persistence including empty hidden set
        withDataStore(file) { store ->
            val repo = AppUiPreferencesRepository(dataStore = store, context = null)
            val reopened = repo.preferences.first()
            assertFalse(HomeSectionKey.ARTIST_RADIO in reopened.hiddenHomeSections)
            assertTrue(HomeSectionKey.RANDOM_ALBUMS in reopened.hiddenHomeSections)
            assertFalse(reopened.cloudQueueSyncEnabled)
            assertTrue(reopened.cloudQueueAutoResumeEnabled)

            // Enabling all sections persists empty hidden set without reverting to DefaultHidden
            repo.setHiddenHomeSections(emptySet())
            assertTrue(repo.preferences.first().hiddenHomeSections.isEmpty())

            // Reset restores default order and default hidden set
            repo.resetHomeSectionsToDefault()
            val reset = repo.preferences.first()
            assertEquals(HomeSectionKey.DefaultOrder, reset.orderedHomeSections)
            assertEquals(HomeSectionKey.DefaultHidden, reset.hiddenHomeSections)
        }
    }

    @Test
    fun `reorderHomeSections swaps items cleanly and ignores invalid indices`() {
        val base = listOf(
            HomeSectionKey.RECENT,
            HomeSectionKey.NEWEST,
            HomeSectionKey.FREQUENT,
        )
        assertEquals(
            listOf(HomeSectionKey.NEWEST, HomeSectionKey.FREQUENT, HomeSectionKey.RECENT),
            reorderHomeSections(base, fromIndex = 0, toIndex = 2),
        )
        assertNull(reorderHomeSections(base, fromIndex = 1, toIndex = 1))
        assertNull(reorderHomeSections(base, fromIndex = -1, toIndex = 1))
        assertNull(reorderHomeSections(base, fromIndex = 0, toIndex = 5))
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
