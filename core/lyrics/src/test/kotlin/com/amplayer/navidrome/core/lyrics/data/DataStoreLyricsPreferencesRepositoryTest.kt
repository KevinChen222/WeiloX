package com.amplayer.navidrome.core.lyrics.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DataStoreLyricsPreferencesRepositoryTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun defaultsPreserveCurrentBlurEnabledAndKeepScreenOnDisabled() = runBlocking {
        val file = File(tempFolder.root, "lyrics_prefs_defaults.preferences_pb")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val dataStore = PreferenceDataStoreFactory.create(scope = scope) { file }
            val repo = DataStoreLyricsPreferencesRepository(dataStore)

            val prefs = repo.currentPreferences()
            assertTrue(prefs.inactiveLineBlurEnabled)
            assertFalse(prefs.keepScreenOn)
            assertTrue(prefs.showTranslation)
            assertFalse(prefs.showRomanization)
            assertFalse(prefs.enableLrcLib)
            assertFalse(prefs.enableAmllTtmlDb)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun inactiveLineBlurAndKeepScreenOnPersistAcrossRepositoryInstances() = runBlocking {
        val file = File(tempFolder.root, "lyrics_prefs_roundtrip.preferences_pb")

        val writeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val writer = DataStoreLyricsPreferencesRepository(
                PreferenceDataStoreFactory.create(scope = writeScope) { file },
            )
            writer.setInactiveLineBlurEnabled(false)
            writer.setKeepScreenOn(true)

            val written = writer.currentPreferences()
            assertFalse(written.inactiveLineBlurEnabled)
            assertTrue(written.keepScreenOn)
        } finally {
            writeScope.cancel()
        }

        val readScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val reader = DataStoreLyricsPreferencesRepository(
                PreferenceDataStoreFactory.create(scope = readScope) { file },
            )
            val restored = reader.currentPreferences()
            assertEquals(
                LyricsPreferences(
                    inactiveLineBlurEnabled = false,
                    keepScreenOn = true,
                ),
                restored,
            )

            reader.setInactiveLineBlurEnabled(true)
            reader.setKeepScreenOn(false)
            val reset = reader.currentPreferences()
            assertTrue(reset.inactiveLineBlurEnabled)
            assertFalse(reset.keepScreenOn)
        } finally {
            readScope.cancel()
        }
    }
}
