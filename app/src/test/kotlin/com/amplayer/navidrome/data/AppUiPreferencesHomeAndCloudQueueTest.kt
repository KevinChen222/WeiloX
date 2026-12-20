package com.amplayer.navidrome.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import com.amplayer.navidrome.core.model.ServerId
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

    @Test
    fun `plugin home section orders persist independently per source across restarts and resets`() = runBlocking {
        val file = File(folder.root, "plugin_home_orders.preferences_pb")
        val pluginA = ServerId.forPlugin("source-alpha")
        val pluginB = ServerId.forPlugin("source-beta")
        val navidrome = ServerId("srv-navidrome")

        withDataStore(file) { store ->
            val repo = AppUiPreferencesRepository(dataStore = store, context = null)
            assertTrue(repo.preferences.first().pluginHomeSectionOrderFor(pluginA).isEmpty())
            assertTrue(repo.preferences.first().pluginHomeSectionOrderFor(pluginB).isEmpty())

            repo.setHomeSectionOrder(listOf(HomeSectionKey.GENRES, HomeSectionKey.RECENT))
            repo.setPluginHomeSectionOrder(
                pluginA,
                listOf(" plugin_hot ", "recent", "plugin_hot", " ", "plugin_daily_playlists"),
            )
            repo.setPluginHomeSectionOrder(
                pluginB,
                listOf("plugin_podcasts", "plugin_albums"),
            )

            val snap = repo.preferences.first()
            assertEquals(
                listOf("plugin_hot", "recent", "plugin_daily_playlists"),
                snap.pluginHomeSectionOrderFor(pluginA),
            )
            assertEquals(
                listOf("plugin_podcasts", "plugin_albums"),
                snap.pluginHomeSectionOrderFor(pluginB),
            )
            // Navidrome/server order stays completely independent
            assertEquals(HomeSectionKey.GENRES, snap.orderedHomeSections[0])
            assertTrue(snap.pluginHomeSectionOrderFor(navidrome).isEmpty())
        }

        // Re-open DataStore to verify persistence across app restart and isolated reset
        withDataStore(file) { store ->
            val repo = AppUiPreferencesRepository(dataStore = store, context = null)
            val reopened = repo.preferences.first()
            assertEquals(
                listOf("plugin_hot", "recent", "plugin_daily_playlists"),
                reopened.pluginHomeSectionOrderFor(pluginA),
            )
            assertEquals(
                listOf("plugin_podcasts", "plugin_albums"),
                reopened.pluginHomeSectionOrderFor(pluginB),
            )

            // Resetting pluginA leaves pluginB and server home order untouched
            repo.resetPluginHomeSectionOrder(pluginA)
            val afterResetA = repo.preferences.first()
            assertTrue(afterResetA.pluginHomeSectionOrderFor(pluginA).isEmpty())
            assertEquals(
                listOf("plugin_podcasts", "plugin_albums"),
                afterResetA.pluginHomeSectionOrderFor(pluginB),
            )
            assertEquals(HomeSectionKey.GENRES, afterResetA.orderedHomeSections[0])
        }
    }

    @Test
    fun `PluginHomeSectionOrderCodec handles malformed json and blank entries cleanly`() {
        assertTrue(PluginHomeSectionOrderCodec.decode(null).isEmpty())
        assertTrue(PluginHomeSectionOrderCodec.decode("{not valid json").isEmpty())
        val sanitized = PluginHomeSectionOrderCodec.sanitizeMap(
            mapOf(
                " " to listOf("a"),
                "plugin:empty" to listOf(" ", ""),
                " plugin:demo " to listOf("sec_b", " sec_a ", "sec_b", ""),
            ),
        )
        assertEquals(mapOf("plugin:demo" to listOf("sec_b", "sec_a")), sanitized)
        assertNull(PluginHomeSectionOrderCodec.encode(mapOf("plugin:empty" to emptyList())))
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
