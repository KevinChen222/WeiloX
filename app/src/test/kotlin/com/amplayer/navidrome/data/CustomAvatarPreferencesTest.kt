package com.amplayer.navidrome.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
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

class CustomAvatarPreferencesTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun `reopening datastore preserves chosen avatar then preserves reset`() = runBlocking {
        val file = File(folder.root, "ui.preferences_pb")
        val path = "/private/custom_avatars/avatar_example.png"
        withRepository(file) { repo ->
            assertNull(repo.preferences.first().customAvatarPath)
            repo.setCustomFont("/fonts/one.ttf", "One")
            repo.setCustomAvatarPath(path)
        }
        withRepository(file) { repo ->
            assertEquals(path, repo.preferences.first().customAvatarPath)
            repo.setCustomAvatarPath(null)
        }
        withRepository(file) { repo ->
            val snapshot = repo.preferences.first()
            assertNull(snapshot.customAvatarPath)
            assertEquals("One", snapshot.customFontName)
        }
    }

    private suspend fun withRepository(file: File, block: suspend (AppUiPreferencesRepository) -> Unit) {
        val job = Job()
        try {
            val store = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + job)) { file }
            block(AppUiPreferencesRepository(store, context = null))
        } finally {
            job.cancelAndJoin()
        }
    }
}
