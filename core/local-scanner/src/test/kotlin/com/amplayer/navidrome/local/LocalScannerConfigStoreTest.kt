package com.amplayer.navidrome.local

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LocalScannerConfigStoreTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun allRulesSurviveReopeningTheStoreAndResetTogether() = runTest {
        val file = temporaryFolder.root.resolve("scanner.preferences_pb")
        val firstScope = CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob())
        val original = LocalScannerConfigStore(PreferenceDataStoreFactory.create(scope = firstScope) { file })
        val defaults = LocalScannerConfig()
        val custom = defaults.copy(
            artistSeparators = listOf("feat.", "；", "/"),
            composerSeparators = emptyList(),
            genreSeparators = listOf(";", ","),
            unsplitArtists = listOf("AC/DC", "Earth, Wind & Fire"),
            tagEncoding = "Big5",
            m3uAlwaysUtf8 = false,
            parseCue = false,
        )

        try {
            assertEquals(defaults, original.config.first())
            original.update { custom }
            assertEquals(custom, original.config.first())
        } finally {
            firstScope.coroutineContext.job.cancelAndJoin()
        }

        val reopened = LocalScannerConfigStore(PreferenceDataStoreFactory.create(scope = backgroundScope) { file })
        assertEquals(custom, reopened.config.first())
        reopened.update { it.copy(parseCue = true) }
        assertEquals(custom.copy(parseCue = true), reopened.config.first())
        reopened.reset()
        assertEquals(defaults, reopened.config.first())
    }

    @Test
    fun invalidStoredJsonUsesDefaultsAndCanBeReplaced() = runTest {
        val file = temporaryFolder.root.resolve("scanner.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(scope = backgroundScope) { file }
        dataStore.edit { it[stringPreferencesKey("config")] = "{invalid" }
        val store = LocalScannerConfigStore(dataStore)

        assertEquals(LocalScannerConfig(), store.config.first())
        store.update { it.copy(tagEncoding = "GB18030") }
        assertEquals(LocalScannerConfig(tagEncoding = "GB18030"), store.config.first())
    }
}
