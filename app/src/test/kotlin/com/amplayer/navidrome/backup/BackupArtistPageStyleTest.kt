package com.amplayer.navidrome.backup

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.amplayer.navidrome.core.lyrics.data.LyricsPreferences
import com.amplayer.navidrome.core.lyrics.data.LyricsPreferencesRepository
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.playback.PlaybackSettingsRepository
import com.amplayer.navidrome.core.subsonic.ServerBackupEntry
import com.amplayer.navidrome.core.subsonic.ServerRepository
import com.amplayer.navidrome.data.AppUiPreferencesRepository
import com.amplayer.navidrome.data.ArtistPageStyle
import java.io.File
import java.lang.reflect.Proxy
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BackupArtistPageStyleTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `Backup v5 encodes, decodes, and plans artistPageStyle round-trip`() {
        for (style in ArtistPageStyle.entries) {
            val payload = AmPlayerBackupPayload(
                schemaVersion = AmPlayerBackupPayload.CURRENT_SCHEMA_VERSION,
                exportedAtEpochMs = 1_735_000_000_000L,
                artistPageStyle = encodeBackupArtistPageStyle(style),
            )
            val encoded = BackupManager.encode(payload)
            val decoded = BackupManager.decode(encoded).getOrThrow()
            val plan = BackupManager.prepareRestorePlan(decoded)
            assertEquals(style.wireKey, decoded.artistPageStyle)
            assertEquals(style, plan.artistPageStyle)
        }
    }

    @Test
    fun `backup omitting artistPageStyle decodes with null plan override and preserves existing preference`() = runBlocking {
        val legacyJson = """
            {
              "schemaVersion": 5,
              "exportedAtEpochMs": 1735000000000,
              "themeModeName": "DARK",
              "servers": []
            }
        """.trimIndent()
        val decoded = BackupManager.decode(legacyJson).getOrThrow()
        assertNull(decoded.artistPageStyle)
        assertNull(BackupManager.prepareRestorePlan(decoded).artistPageStyle)

        withTempUiPrefs("legacy_target") { targetUiPrefs ->
            targetUiPrefs.setArtistPageStyle(ArtistPageStyle.IOS_27)
            val transfer = BackupTransfer(
                uiPreferences = targetUiPrefs,
                playback = InMemoryPlaybackSettingsRepository(),
                lyrics = InMemoryLyricsPreferencesRepository(),
                servers = EmptyServerRepository(),
            )
            transfer.restore(decoded)
            assertEquals(ArtistPageStyle.IOS_27, targetUiPrefs.preferences.first().artistPageStyle)
        }
    }

    @Test
    fun `invalid artistPageStyle token is rejected before restore`() {
        val invalidJson = """
            {
              "schemaVersion": 5,
              "exportedAtEpochMs": 1735000000000,
              "themeModeName": "DARK",
              "artistPageStyle": "ios99",
              "servers": []
            }
        """.trimIndent()
        assertTrue(BackupManager.decode(invalidJson).isFailure)
        assertTrue(
            runCatching {
                BackupManager.prepareRestorePlan(
                    AmPlayerBackupPayload(
                        schemaVersion = AmPlayerBackupPayload.CURRENT_SCHEMA_VERSION,
                        artistPageStyle = "invalid_style",
                    ),
                )
            }.isFailure,
        )
    }

    @Test
    fun `assessV2Export strips artistPageStyle cleanly`() {
        val v5Payload = AmPlayerBackupPayload(
            schemaVersion = AmPlayerBackupPayload.CURRENT_SCHEMA_VERSION,
            artistPageStyle = "ios27",
        )
        val assessment = BackupManager.assessV2Export(v5Payload)
        assertTrue(assessment is V2ExportAssessment.Lossless)
        val v2 = (assessment as V2ExportAssessment.Lossless).payload
        assertNull(v2.artistPageStyle)
        assertFalse(BackupManager.encode(v2).contains("\"artistPageStyle\": \"ios27\""))
    }

    @Test
    fun `BackupTransfer snapshots and restores artistPageStyle under APPEARANCE`() = runBlocking {
        withTempUiPrefs("source") { sourceUiPrefs ->
            sourceUiPrefs.setArtistPageStyle(ArtistPageStyle.IOS_27)
            val sourceTransfer = BackupTransfer(
                uiPreferences = sourceUiPrefs,
                playback = InMemoryPlaybackSettingsRepository(),
                lyrics = InMemoryLyricsPreferencesRepository(),
                servers = EmptyServerRepository(),
            )
            val exported = sourceTransfer.snapshot(BackupSectionSelection.All)
            assertEquals("ios27", exported.artistPageStyle)

            val audioOnly = sourceTransfer.snapshot(
                BackupSectionSelection(
                    appearanceAndPrefs = false,
                    audioAndHiFi = true,
                    servers = false,
                    localFolders = false,
                    plugins = false,
                    listeningProfiles = false,
                ),
            )
            assertNull(audioOnly.artistPageStyle)

            val decoded = BackupManager.decode(BackupManager.encode(exported)).getOrThrow()
            withTempUiPrefs("target") { targetUiPrefs ->
                assertEquals(ArtistPageStyle.IOS_26, targetUiPrefs.preferences.first().artistPageStyle)
                val targetTransfer = BackupTransfer(
                    uiPreferences = targetUiPrefs,
                    playback = InMemoryPlaybackSettingsRepository(),
                    lyrics = InMemoryLyricsPreferencesRepository(),
                    servers = EmptyServerRepository(),
                )
                targetTransfer.restore(decoded)
                assertEquals(ArtistPageStyle.IOS_27, targetUiPrefs.preferences.first().artistPageStyle)
            }
        }
    }

    private suspend fun withTempUiPrefs(name: String, block: suspend (AppUiPreferencesRepository) -> Unit) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val file = File(tempFolder.root, "$name.preferences_pb")
        try {
            val dataStore = PreferenceDataStoreFactory.create(scope = scope) { file }
            block(AppUiPreferencesRepository(dataStore = dataStore, context = null))
        } finally {
            scope.cancel()
        }
    }

    private class InMemoryPlaybackSettingsRepository : PlaybackSettingsRepository by unusedProxy() {
        private val state = MutableStateFlow(PlaybackSettings())
        override val settings: Flow<PlaybackSettings> = state
        override suspend fun updateSettings(transform: (PlaybackSettings) -> PlaybackSettings) {
            state.value = transform(state.value)
        }
        override suspend fun updateCacheSizeLimitMb(limitMb: Int) {
            state.value = state.value.copy(cacheSizeLimitMb = limitMb)
        }
    }

    private class InMemoryLyricsPreferencesRepository : LyricsPreferencesRepository by unusedProxy() {
        private var prefs = LyricsPreferences()
        override suspend fun currentPreferences(): LyricsPreferences = prefs
        override suspend fun setShowTranslation(show: Boolean) {
            prefs = prefs.copy(showTranslation = show)
        }
        override suspend fun setShowRomanization(show: Boolean) {
            prefs = prefs.copy(showRomanization = show)
        }
        override suspend fun setEnableLrcLib(enabled: Boolean) {
            prefs = prefs.copy(enableLrcLib = enabled)
        }
        override suspend fun setEnableAmllTtmlDb(enabled: Boolean) {
            prefs = prefs.copy(enableAmllTtmlDb = enabled)
        }
    }

    private class EmptyServerRepository : ServerRepository by unusedProxy() {
        override val servers: Flow<ImmutableList<ServerConfig>> = flowOf(persistentListOf())
        override val activeServer: Flow<ServerConfig?> = flowOf(null)
        override suspend fun exportBackupServers(): List<ServerBackupEntry> = emptyList()
    }

    companion object {
        private inline fun <reified T : Any> unusedProxy(): T = Proxy.newProxyInstance(
            T::class.java.classLoader,
            arrayOf(T::class.java),
        ) { _, method, _ ->
            error("Unexpected call to ${T::class.simpleName}.${method.name}")
        } as T
    }
}
