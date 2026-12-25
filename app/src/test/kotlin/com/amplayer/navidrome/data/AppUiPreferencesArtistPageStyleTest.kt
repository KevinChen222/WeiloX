package com.amplayer.navidrome.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AppUiPreferencesArtistPageStyleTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun `default snapshot and wire key parsing default to iOS 27`() {
        assertEquals(ArtistPageStyle.IOS_27, AppUiPrefsSnapshot().artistPageStyle)
        assertEquals(ArtistPageStyle.IOS_27, ArtistPageStyle.Default)
        assertEquals(ArtistPageStyle.IOS_27, ArtistPageStyle.fromWireKey(null))
        assertEquals(ArtistPageStyle.IOS_27, ArtistPageStyle.fromWireKey(""))
        assertEquals(ArtistPageStyle.IOS_27, ArtistPageStyle.fromWireKey("unknown_style"))
        assertEquals(ArtistPageStyle.IOS_26, ArtistPageStyle.fromWireKey("ios26"))
        assertEquals(ArtistPageStyle.IOS_26, ArtistPageStyle.fromWireKey(" IOS26 "))
        assertEquals(ArtistPageStyle.IOS_26, ArtistPageStyle.fromWireKey("IOS_26"))
        assertEquals(ArtistPageStyle.IOS_27, ArtistPageStyle.fromWireKey("ios27"))
        assertEquals(ArtistPageStyle.IOS_27, ArtistPageStyle.fromWireKey(" IOS27 "))
        assertEquals(ArtistPageStyle.IOS_27, ArtistPageStyle.fromWireKey("IOS_27"))
        assertNull(ArtistPageStyle.fromWireKeyOrNull(null))
        assertNull(ArtistPageStyle.fromWireKeyOrNull("  "))
        assertNull(ArtistPageStyle.fromWireKeyOrNull("ios28"))
    }

    @Test
    fun `artist page style persists explicit iOS 26 across DataStore reopen and falls back to iOS 27 on unknown wire key`() = runBlocking {
        val file = File(folder.root, "artist_page_style.preferences_pb")
        withDataStore(file) { store ->
            val repo = AppUiPreferencesRepository(dataStore = store, context = null)
            assertEquals(ArtistPageStyle.IOS_27, repo.preferences.first().artistPageStyle)

            repo.setArtistPageStyle(ArtistPageStyle.IOS_26)
            assertEquals(ArtistPageStyle.IOS_26, repo.preferences.first().artistPageStyle)
        }

        withDataStore(file) { store ->
            val repo = AppUiPreferencesRepository(dataStore = store, context = null)
            assertEquals(ArtistPageStyle.IOS_26, repo.preferences.first().artistPageStyle)

            store.edit { prefs ->
                prefs[AppUiPreferencesRepository.KEY_ARTIST_PAGE_STYLE] = "future_unknown_style"
            }
            assertEquals(ArtistPageStyle.IOS_27, repo.preferences.first().artistPageStyle)

            repo.setArtistPageStyle(ArtistPageStyle.IOS_27)
            assertEquals(ArtistPageStyle.IOS_27, repo.preferences.first().artistPageStyle)
        }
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
