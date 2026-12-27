package com.amplayer.navidrome.ui.settings

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.amplayer.navidrome.core.database.DatabaseOtherCacheBytes
import com.amplayer.navidrome.core.database.OtherCacheRepository
import com.amplayer.navidrome.core.database.dao.SongDao
import com.amplayer.navidrome.core.lyrics.data.LyricsPreferences
import com.amplayer.navidrome.core.lyrics.data.LyricsPreferencesRepository
import com.amplayer.navidrome.core.lyrics.data.LyricsRepository
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.playback.PlaybackController
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.playback.PlaybackSettingsRepository
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.amplayer.navidrome.core.playback.dsp.EqualizerState
import com.amplayer.navidrome.core.playback.network.NetworkStreamPolicy
import com.amplayer.navidrome.core.playback.timer.SleepTimerState
import com.amplayer.navidrome.core.network.ServerRepository
import com.amplayer.navidrome.data.AppUiPreferencesRepository
import com.amplayer.navidrome.ui.downloads.DownloadsViewModel
import com.amplayer.navidrome.ui.lyrics.LyricsViewModel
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
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SettingsLyricsActionsTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun eachActionInvokesOnlyItsCorrespondingOwnerMethodOnce() = runBlocking {
        withTimeout(5_000L) {
            val host = createHost("single_owner_routing")
            try {
                val actions = bindSettingsLyricsActions(host.lyricsViewModel, host.downloadsViewModel)

                actions.setShowTranslation(false)
                awaitEventCount(host.events, 1)
                assertEquals(listOf("lyrics:showTranslation=false"), host.events.value)

                actions.setShowRomanization(true)
                awaitEventCount(host.events, 2)
                assertEquals(
                    listOf("lyrics:showTranslation=false", "lyrics:showRomanization=true"),
                    host.events.value,
                )

                actions.setInactiveLineBlurEnabled(false)
                awaitEventCount(host.events, 3)
                assertEquals("lyrics:inactiveLineBlur=false", host.events.value.last())

                actions.setKeepScreenOn(true)
                awaitEventCount(host.events, 4)
                assertEquals("lyrics:keepScreenOn=true", host.events.value.last())

                actions.setEnableLrcLib(true)
                awaitEventCount(host.events, 5)
                assertEquals("lyrics:enableLrcLib=true", host.events.value.last())

                actions.setEnableAmllTtmlDb(true)
                awaitEventCount(host.events, 6)
                assertEquals("lyrics:enableAmllTtmlDb=true", host.events.value.last())

                actions.setStatusBarLyricsEnabled(true)
                awaitEventCount(host.events, 8)
                assertEquals(
                    listOf(
                        "playbackController:statusBarLyrics=true",
                        "playbackSettingsRepo:statusBarLyrics=true",
                    ),
                    host.events.value.takeLast(2),
                )

                actions.setLockscreenLyricsEnabled(true)
                awaitEventCount(host.events, 9)
                assertEquals("playbackController:lockscreenLyrics=true", host.events.value.last())
                assertEquals(9, host.events.value.size)
            } finally {
                host.close()
            }
        }
    }

    @Test
    fun consecutiveTranslationAndRomanizationTogglesDoNotOverwriteEachOther() = runBlocking {
        withTimeout(5_000L) {
            val host = createHost("consecutive_translation_romanization")
            try {
                val actions = bindSettingsLyricsActions(host.lyricsViewModel, host.downloadsViewModel)

                actions.setShowTranslation(false)
                actions.setShowRomanization(true)

                val settled = host.lyricsPrefsRepo.preferences.first { prefs ->
                    !prefs.showTranslation && prefs.showRomanization
                }
                assertFalse(settled.showTranslation)
                assertTrue(settled.showRomanization)
                assertTrue(settled.inactiveLineBlurEnabled)
                assertFalse(settled.keepScreenOn)
                assertFalse(settled.enableLrcLib)
                assertFalse(settled.enableAmllTtmlDb)
            } finally {
                host.close()
            }
        }
    }

    @Test
    fun rebindingToNewOwnersRoutesSubsequentEventsOnlyToNewOwners() = runBlocking {
        withTimeout(5_000L) {
            val firstHost = createHost("host_first")
            val secondHost = createHost("host_second")
            try {
                var actions = bindSettingsLyricsActions(firstHost.lyricsViewModel, firstHost.downloadsViewModel)
                actions.setShowTranslation(false)
                actions.setStatusBarLyricsEnabled(true)
                awaitEventCount(firstHost.events, 3)

                actions = bindSettingsLyricsActions(secondHost.lyricsViewModel, secondHost.downloadsViewModel)
                actions.setShowTranslation(true)
                actions.setShowRomanization(true)
                actions.setInactiveLineBlurEnabled(false)
                actions.setKeepScreenOn(true)
                actions.setEnableLrcLib(true)
                actions.setEnableAmllTtmlDb(true)
                actions.setStatusBarLyricsEnabled(true)
                actions.setLockscreenLyricsEnabled(true)
                awaitEventCount(secondHost.events, 9)

                assertEquals(
                    listOf(
                        "lyrics:showTranslation=false",
                        "playbackController:statusBarLyrics=true",
                        "playbackSettingsRepo:statusBarLyrics=true",
                    ),
                    firstHost.events.value,
                )
                assertEquals(
                    listOf(
                        "lyrics:showTranslation=true",
                        "lyrics:showRomanization=true",
                        "lyrics:inactiveLineBlur=false",
                        "lyrics:keepScreenOn=true",
                        "lyrics:enableLrcLib=true",
                        "lyrics:enableAmllTtmlDb=true",
                        "playbackController:statusBarLyrics=true",
                        "playbackSettingsRepo:statusBarLyrics=true",
                        "playbackController:lockscreenLyrics=true",
                    ),
                    secondHost.events.value,
                )
            } finally {
                firstHost.close()
                secondHost.close()
            }
        }
    }

    @Test
    fun reenteringWithUpdatedPreferencesAndPlaybackSettingsReflectsPersistedState() = runBlocking {
        withTimeout(5_000L) {
            val host = createHost("reenter_persisted_state")
            try {
                val actions = bindSettingsLyricsActions(host.lyricsViewModel, host.downloadsViewModel)
                actions.setShowTranslation(false)
                actions.setShowRomanization(true)
                actions.setInactiveLineBlurEnabled(false)
                actions.setKeepScreenOn(true)
                actions.setEnableLrcLib(true)
                actions.setEnableAmllTtmlDb(true)
                actions.setStatusBarLyricsEnabled(true)
                actions.setLockscreenLyricsEnabled(true)

                val persistedLyrics = host.lyricsPrefsRepo.preferences.first { prefs ->
                    !prefs.showTranslation &&
                        prefs.showRomanization &&
                        !prefs.inactiveLineBlurEnabled &&
                        prefs.keepScreenOn &&
                        prefs.enableLrcLib &&
                        prefs.enableAmllTtmlDb
                }
                val persistedPlayback = host.playbackSettingsRepo.settings.first { settings ->
                    settings.statusBarLyricsEnabled && settings.lockscreenLyricsEnabled
                }

                assertEquals(
                    LyricsPreferences(
                        enableLrcLib = true,
                        enableAmllTtmlDb = true,
                        showTranslation = false,
                        showRomanization = true,
                        inactiveLineBlurEnabled = false,
                        keepScreenOn = true,
                    ),
                    persistedLyrics,
                )
                assertTrue(persistedPlayback.statusBarLyricsEnabled)
                assertTrue(persistedPlayback.lockscreenLyricsEnabled)
            } finally {
                host.close()
            }
        }
    }

    private suspend fun awaitEventCount(events: MutableStateFlow<List<String>>, expectedCount: Int) {
        events.first { it.size >= expectedCount }
    }

    private fun createHost(name: String): LyricsSettingsTestHost {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val events = MutableStateFlow<List<String>>(emptyList())
        val record: (String) -> Unit = { event -> events.update { it + event } }

        val lyricsPrefsRepo = RecordingLyricsPreferencesRepository(record)
        val playbackSettingsRepo = RecordingPlaybackSettingsRepository(record)
        val playbackController = RecordingPlaybackController(
            record = record,
            onLockscreenLyricsChanged = { enabled ->
                playbackSettingsRepo.setLockscreenLyricsDirect(enabled)
            },
        )
        val prefsFile = File(tempFolder.root, "$name.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(scope = scope) { prefsFile }
        val uiPrefsRepo = AppUiPreferencesRepository(dataStore = dataStore, context = null)

        val lyricsViewModel = LyricsViewModel(
            playbackController = playbackController,
            lyricsRepository = unusedProxy<LyricsRepository>(),
            lyricsPreferencesRepository = lyricsPrefsRepo,
            playbackSettingsRepository = playbackSettingsRepo,
            networkStreamPolicy = FakeNetworkStreamPolicy(),
            scopeOverride = scope,
        )
        val downloadsViewModel = DownloadsViewModel(
            serverRepository = EmptyServerRepository(),
            playbackController = playbackController,
            playbackSettingsRepository = playbackSettingsRepo,
            uiPreferencesRepository = uiPrefsRepo,
            otherCacheRepository = EmptyOtherCacheRepository(),
            songDao = unusedProxy<SongDao>(),
            remoteCoverCacheBytesProvider = { 0L },
            localPreviewCacheBytesProvider = { 0L },
            clearRemoteCoverCacheAction = {},
            scopeOverride = scope,
            ioDispatcher = Dispatchers.Unconfined,
            streamClearSettleDelaysMs = emptyList(),
        )
        return LyricsSettingsTestHost(
            scope = scope,
            events = events,
            lyricsPrefsRepo = lyricsPrefsRepo,
            playbackSettingsRepo = playbackSettingsRepo,
            lyricsViewModel = lyricsViewModel,
            downloadsViewModel = downloadsViewModel,
        )
    }

    private class LyricsSettingsTestHost(
        private val scope: CoroutineScope,
        val events: MutableStateFlow<List<String>>,
        val lyricsPrefsRepo: RecordingLyricsPreferencesRepository,
        val playbackSettingsRepo: RecordingPlaybackSettingsRepository,
        val lyricsViewModel: LyricsViewModel,
        val downloadsViewModel: DownloadsViewModel,
    ) {
        fun close() {
            scope.cancel()
        }
    }

    private class RecordingLyricsPreferencesRepository(
        private val record: (String) -> Unit,
    ) : LyricsPreferencesRepository {
        private val state = MutableStateFlow(LyricsPreferences())
        override val preferences: Flow<LyricsPreferences> = state

        override suspend fun currentPreferences(): LyricsPreferences = state.value

        override suspend fun setEnableLrcLib(enabled: Boolean) {
            state.update { it.copy(enableLrcLib = enabled) }
            record("lyrics:enableLrcLib=$enabled")
        }

        override suspend fun setEnableAmllTtmlDb(enabled: Boolean) {
            state.update { it.copy(enableAmllTtmlDb = enabled) }
            record("lyrics:enableAmllTtmlDb=$enabled")
        }

        override suspend fun setShowTranslation(show: Boolean) {
            state.update { it.copy(showTranslation = show) }
            record("lyrics:showTranslation=$show")
        }

        override suspend fun setShowRomanization(show: Boolean) {
            state.update { it.copy(showRomanization = show) }
            record("lyrics:showRomanization=$show")
        }

        override suspend fun setInactiveLineBlurEnabled(enabled: Boolean) {
            state.update { it.copy(inactiveLineBlurEnabled = enabled) }
            record("lyrics:inactiveLineBlur=$enabled")
        }

        override suspend fun setKeepScreenOn(enabled: Boolean) {
            state.update { it.copy(keepScreenOn = enabled) }
            record("lyrics:keepScreenOn=$enabled")
        }
    }

    private class RecordingPlaybackSettingsRepository(
        private val record: (String) -> Unit,
    ) : PlaybackSettingsRepository by unusedProxy() {
        private val state = MutableStateFlow(PlaybackSettings())
        override val settings: Flow<PlaybackSettings> = state

        override suspend fun updateStatusBarLyricsEnabled(enabled: Boolean) {
            state.update { it.copy(statusBarLyricsEnabled = enabled) }
            record("playbackSettingsRepo:statusBarLyrics=$enabled")
        }

        fun setLockscreenLyricsDirect(enabled: Boolean) {
            state.update { it.copy(lockscreenLyricsEnabled = enabled) }
        }
    }

    private class RecordingPlaybackController(
        private val record: (String) -> Unit,
        private val onLockscreenLyricsChanged: (Boolean) -> Unit,
    ) : PlaybackController by unusedProxy() {
        override val playbackState: StateFlow<PlaybackUiState> = MutableStateFlow(PlaybackUiState())
        override val sleepTimerState: StateFlow<SleepTimerState> = MutableStateFlow(SleepTimerState())
        override val eqState: StateFlow<EqualizerState> = MutableStateFlow(EqualizerState())

        override fun getStreamCacheUsedBytes(): Long = 0L

        override fun getEncryptedSegmentCacheUsedBytes(): Long = 0L

        override fun getOfflineDownloadsUsedBytes(): Long = 0L

        override fun setStatusBarLyricsEnabled(enabled: Boolean) {
            record("playbackController:statusBarLyrics=$enabled")
        }

        override fun setLockscreenLyricsEnabled(enabled: Boolean) {
            onLockscreenLyricsChanged(enabled)
            record("playbackController:lockscreenLyrics=$enabled")
        }

        override fun updateLiveLyricLine(text: String?) = Unit
    }

    private class EmptyOtherCacheRepository : OtherCacheRepository by unusedProxy() {
        override suspend fun estimateDatabaseOtherCacheBytes(serverId: ServerId?): DatabaseOtherCacheBytes =
            DatabaseOtherCacheBytes()
    }

    private class EmptyServerRepository : ServerRepository by unusedProxy() {
        override val servers: Flow<ImmutableList<ServerConfig>> = flowOf(persistentListOf())
        override val activeServer: Flow<ServerConfig?> = flowOf(null)
    }

    private class FakeNetworkStreamPolicy : NetworkStreamPolicy {
        override val isMetered: StateFlow<Boolean> = MutableStateFlow(false)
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
