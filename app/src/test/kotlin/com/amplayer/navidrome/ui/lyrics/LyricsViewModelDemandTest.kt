package com.amplayer.navidrome.ui.lyrics

import com.amplayer.navidrome.core.database.CachedLyricsRecord
import com.amplayer.navidrome.core.lyrics.data.LyricsLoadResult
import com.amplayer.navidrome.core.lyrics.data.LyricsLookupMode
import com.amplayer.navidrome.core.lyrics.data.LyricsPreferences
import com.amplayer.navidrome.core.lyrics.data.LyricsPreferencesRepository
import com.amplayer.navidrome.core.lyrics.data.LyricsRepository
import com.amplayer.navidrome.core.model.LyricsTrack
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.PlaybackController
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.playback.PlaybackSettingsRepository
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.amplayer.navidrome.core.playback.network.NetworkStreamPolicy
import java.io.IOException
import java.lang.reflect.Proxy
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsViewModelDemandTest {
    private val firstSong = Song(id = "first", serverId = ServerId("server"), title = "First", displayArtist = "Artist")
    private val nextSong = firstSong.copy(id = "next")

    @Test
    fun mountedHostOnlyLooksUpRemotelyForPanelOrStatusBarDemand() = runBlocking {
        withTimeout(5_000L) {
            val repo = RecordingRepository()
            val requests = MutableStateFlow(request(firstSong, panel = null))
            val collector = launch {
                observeRequestedLyrics(requests, MutableSharedFlow(), repo).collect {}
            }
            assertEquals(firstSong to LyricsLookupMode.CACHE_ONLY, repo.observations.receive())
            requests.value = request(nextSong, panel = false)
            assertEquals(nextSong to LyricsLookupMode.CACHE_ONLY, repo.observations.receive())

            requests.value = request(nextSong, panel = true)
            assertEquals(nextSong to LyricsLookupMode.ONLINE, repo.observations.receive())
            requests.value = request(firstSong, panel = true)
            assertEquals(nextSong, repo.cancelledOnline.receive())
            assertEquals(firstSong to LyricsLookupMode.ONLINE, repo.observations.receive())

            requests.value = request(firstSong, panel = false)
            assertEquals(firstSong, repo.cancelledOnline.receive())
            assertEquals(firstSong to LyricsLookupMode.CACHE_ONLY, repo.observations.receive())
            requests.value = request(nextSong, panel = false)
            assertEquals(nextSong to LyricsLookupMode.CACHE_ONLY, repo.observations.receive())

            requests.value = request(nextSong, panel = false, statusBar = true)
            assertEquals(nextSong to LyricsLookupMode.ONLINE, repo.observations.receive())
            requests.value = request(nextSong, panel = false, statusBar = true, online = false)
            assertEquals(nextSong, repo.cancelledOnline.receive())
            assertEquals(nextSong to LyricsLookupMode.LOCAL_ONLY, repo.observations.receive())
            requests.value = request(nextSong, panel = false, statusBar = false)
            assertEquals(nextSong to LyricsLookupMode.CACHE_ONLY, repo.observations.receive())
            collector.cancelAndJoin()
        }
    }

    @Test
    fun legacyRetryWorksAndBothOfflineAndPanelCloseCancelOnlineRetry() = runBlocking {
        withTimeout(5_000L) {
            val repo = RecordingRepository()
            val requests = MutableStateFlow(request(firstSong, panel = null))
            val retries = MutableSharedFlow<LyricsSongKey>()
            val retrySubscriptions = Channel<Unit>(Channel.UNLIMITED)
            val collector = launch {
                observeRequestedLyrics(requests, retries.onSubscription { retrySubscriptions.send(Unit) }, repo).collect {}
            }
            assertEquals(firstSong to LyricsLookupMode.CACHE_ONLY, repo.observations.receive())
            retrySubscriptions.receive()
            retries.emit(firstSong.lyricsKey())
            assertEquals(firstSong to LyricsLookupMode.ONLINE, repo.refreshes.receive())

            requests.value = request(firstSong, panel = null, online = false)
            assertEquals(firstSong, repo.cancelledRefresh.receive())
            retrySubscriptions.receive()
            retries.emit(firstSong.lyricsKey())
            assertEquals(firstSong to LyricsLookupMode.LOCAL_ONLY, repo.refreshes.receive())

            requests.value = request(firstSong, panel = true)
            assertEquals(firstSong to LyricsLookupMode.ONLINE, repo.observations.receive())
            retrySubscriptions.receive()
            retries.emit(firstSong.lyricsKey())
            assertEquals(firstSong to LyricsLookupMode.ONLINE, repo.refreshes.receive())
            requests.value = request(firstSong, panel = false)
            assertEquals(firstSong, repo.cancelledRefresh.receive())
            assertEquals(firstSong, repo.cancelledOnline.receive())
            assertEquals(firstSong to LyricsLookupMode.CACHE_ONLY, repo.observations.receive())
            assertNull(requests.value.refreshMode)
            collector.cancelAndJoin()
        }
    }

    @Test
    fun activePlaybackAutoPreloadsLyricsEvenWhenPanelAndStatusBarAreOff() = runBlocking {
        withTimeout(5_000L) {
            val repo = RecordingRepository()
            withLyricsViewModel(repo, preloadDebounceMs = 40L) { viewModel, playbackState ->
                // Paused restored track on cold start stays CACHE_ONLY (no network fetch).
                viewModel.setLyricsPanelVisible(false)
                playbackState.value = PlaybackUiState(currentSong = firstSong, isPlaying = false, isBuffering = false)
                assertEquals(firstSong to LyricsLookupMode.CACHE_ONLY, repo.observations.receive())

                // User taps play -> automatically preloads online lyrics even with panel hidden & status bar OFF.
                playbackState.value = PlaybackUiState(currentSong = firstSong, isPlaying = true, statusBarLyricsEnabled = false)
                assertEquals(firstSong to LyricsLookupMode.ONLINE, repo.observations.receive())

                // Opening the lyrics panel while preload is already active/completed must NOT cancel or duplicate it.
                viewModel.setLyricsPanelVisible(true)
                delay(80L)
                assertTrue("Opening panel must not cancel in-flight preload", repo.cancelledOnline.tryReceive().isFailure)
                assertTrue("Opening panel must not duplicate observeLyrics", repo.observations.tryReceive().isFailure)
            }
        }
    }

    @Test
    fun rapidSkippingCancelsIntermediatePreloadsAndOnlyFetchesSettledTrack() = runBlocking {
        withTimeout(5_000L) {
            val repo = RecordingRepository()
            val requests = MutableStateFlow<LyricsRequest?>(null)
            val collector = launch {
                observeRequestedLyrics(requests, MutableSharedFlow(), repo).collect {}
            }

            val skippedTracks = (1..5).map { idx ->
                firstSong.copy(id = "skip-$idx", title = "Skip $idx")
            }
            val finalTrack = firstSong.copy(id = "final-track", title = "Final")

            for (track in skippedTracks) {
                requests.value = LyricsRequest.forPlayback(
                    song = track,
                    panelVisible = false,
                    statusBarEnabled = false,
                    remoteAllowed = true,
                    isPlaybackActive = true,
                    preloadDebounceMs = 120L,
                )
                delay(15L)
            }
            requests.value = LyricsRequest.forPlayback(
                song = finalTrack,
                panelVisible = false,
                statusBarEnabled = false,
                remoteAllowed = true,
                isPlaybackActive = true,
                preloadDebounceMs = 120L,
            )

            assertEquals(finalTrack to LyricsLookupMode.ONLINE, repo.observations.receive())
            assertTrue("No skipped tracks should have started lookup", repo.observations.tryReceive().isFailure)
            collector.cancelAndJoin()
        }
    }

    @Test
    fun openingLyricsPanelDuringPreloadDebounceStartsLookupImmediately() = runBlocking {
        withTimeout(5_000L) {
            val repo = RecordingRepository()
            val requests = MutableStateFlow<LyricsRequest?>(
                LyricsRequest.forPlayback(
                    song = firstSong,
                    panelVisible = false,
                    statusBarEnabled = false,
                    remoteAllowed = true,
                    isPlaybackActive = true,
                    preloadDebounceMs = 3_000L,
                ),
            )
            val collector = launch {
                observeRequestedLyrics(requests, MutableSharedFlow(), repo).collect {}
            }

            delay(30L)
            assertTrue("Should still be debouncing", repo.observations.tryReceive().isFailure)

            // Opening the lyrics panel wakes up the debounce immediately without waiting 3s.
            requests.value = LyricsRequest.forPlayback(
                song = firstSong,
                panelVisible = true,
                statusBarEnabled = false,
                remoteAllowed = true,
                isPlaybackActive = true,
                preloadDebounceMs = 3_000L,
            )
            withTimeout(500L) {
                assertEquals(firstSong to LyricsLookupMode.ONLINE, repo.observations.receive())
            }
            collector.cancelAndJoin()
        }
    }

    @Test
    fun offlineModeAutoPreloadsLocalOnlyWithoutOnlineLookup() = runBlocking {
        withTimeout(5_000L) {
            val repo = RecordingRepository()
            withLyricsViewModel(repo, preloadDebounceMs = 20L) { viewModel, playbackState ->
                viewModel.setLyricsPanelVisible(false)
                playbackState.value = PlaybackUiState(
                    currentSong = firstSong,
                    isBuffering = true,
                    offlineMode = true,
                )
                assertEquals(firstSong to LyricsLookupMode.LOCAL_ONLY, repo.observations.receive())
            }
        }
    }

    @Test
    fun pluginTrackDefersBackgroundAndStatusBarLyricsWhileBufferingButLoadsImmediatelyWhenPanelVisible() = runBlocking {
        withTimeout(5_000L) {
            val pluginSong = Song(
                id = "plg-1",
                serverId = ServerId.forPlugin("demo_plugin"),
                title = "Plugin Track",
                displayArtist = "Plugin Artist",
            )
            val repo = RecordingRepository()
            withLyricsViewModel(repo, preloadDebounceMs = 20L) { viewModel, playbackState ->
                // Buffering plugin track with panel closed (and even statusBarLyricsEnabled = true) must stay CACHE_ONLY.
                viewModel.setLyricsPanelVisible(false)
                playbackState.value = PlaybackUiState(
                    currentSong = pluginSong,
                    isPlaying = false,
                    isBuffering = true,
                    statusBarLyricsEnabled = true,
                )
                assertEquals(pluginSong to LyricsLookupMode.CACHE_ONLY, repo.observations.receive())
                delay(60L)
                assertTrue("Buffering plugin track must not start ONLINE getLyric", repo.observations.tryReceive().isFailure)

                // Once ready and playing, ONLINE lookup fires immediately.
                playbackState.value = PlaybackUiState(
                    currentSong = pluginSong,
                    isPlaying = true,
                    isBuffering = false,
                    statusBarLyricsEnabled = true,
                )
                assertEquals(pluginSong to LyricsLookupMode.ONLINE, repo.observations.receive())

                // Next plugin track starts buffering with lyrics panel explicitly visible -> loads ONLINE immediately.
                val secondPluginSong = pluginSong.copy(id = "plg-2", title = "Plugin Track 2")
                viewModel.setLyricsPanelVisible(true)
                playbackState.value = PlaybackUiState(
                    currentSong = secondPluginSong,
                    isPlaying = false,
                    isBuffering = true,
                    statusBarLyricsEnabled = false,
                )
                assertEquals(secondPluginSong to LyricsLookupMode.ONLINE, repo.observations.receive())
            }
        }
    }

    @Test
    fun rapidAdjustmentsWhileFirstWriteAndFlowEchoAreDelayedAccumulateWithoutLostUpdates() = runBlocking {
        withTimeout(5_000L) {
            val firstWriteStarted = CompletableDeferred<Unit>()
            val allowFirstWrite = CompletableDeferred<Unit>()
            val repo = DelayedOffsetLyricsRepository(
                autoEchoFlow = false,
                firstWriteStarted = firstWriteStarted,
                allowFirstWrite = allowFirstWrite,
            )
            withLyricsViewModel(repo) { viewModel, playbackState ->
                playbackState.value = PlaybackUiState(currentSong = firstSong)
                viewModel.lyricsState.first { it.song == firstSong }

                viewModel.adjustOffsetMs(100L)
                firstWriteStarted.await()
                assertEquals(0L, viewModel.lyricsState.value.userOffsetMs)

                viewModel.adjustOffsetMs(100L)
                allowFirstWrite.complete(Unit)

                assertEquals(firstSong.lyricsKey() to 100L, repo.completedWrites.receive())
                assertEquals(firstSong.lyricsKey() to 200L, repo.completedWrites.receive())
                assertEquals(200L, repo.persistedOffset(firstSong))

                repo.flushFlowEcho()
                assertEquals(200L, viewModel.lyricsState.first { it.userOffsetMs == 200L }.userOffsetMs)
            }
        }
    }

    @Test
    fun adjustResetAndNegativeAdjustExecuteInExactOrder() = runBlocking {
        withTimeout(5_000L) {
            val firstWriteStarted = CompletableDeferred<Unit>()
            val allowFirstWrite = CompletableDeferred<Unit>()
            val repo = DelayedOffsetLyricsRepository(
                autoEchoFlow = true,
                firstWriteStarted = firstWriteStarted,
                allowFirstWrite = allowFirstWrite,
            )
            withLyricsViewModel(repo) { viewModel, playbackState ->
                playbackState.value = PlaybackUiState(currentSong = firstSong)
                viewModel.lyricsState.first { it.song == firstSong }

                viewModel.adjustOffsetMs(100L)
                firstWriteStarted.await()
                viewModel.resetOffsetMs()
                viewModel.adjustOffsetMs(-100L)
                allowFirstWrite.complete(Unit)

                assertEquals(firstSong.lyricsKey() to 100L, repo.completedWrites.receive())
                assertEquals(firstSong.lyricsKey() to 0L, repo.completedWrites.receive())
                assertEquals(firstSong.lyricsKey() to -100L, repo.completedWrites.receive())
                assertEquals(-100L, repo.persistedOffset(firstSong))
                assertEquals(-100L, viewModel.lyricsState.first { it.userOffsetMs == -100L }.userOffsetMs)
            }
        }
    }

    @Test
    fun adjustmentsClampAtBoundariesBeforeApplyingSubsequentDelta() = runBlocking {
        withTimeout(5_000L) {
            val firstWriteStarted = CompletableDeferred<Unit>()
            val allowFirstWrite = CompletableDeferred<Unit>()
            val repo = DelayedOffsetLyricsRepository(
                autoEchoFlow = false,
                firstWriteStarted = firstWriteStarted,
                allowFirstWrite = allowFirstWrite,
            )
            withLyricsViewModel(repo) { viewModel, playbackState ->
                playbackState.value = PlaybackUiState(currentSong = firstSong)
                viewModel.lyricsState.first { it.song == firstSong }

                viewModel.adjustOffsetMs(1_500L)
                firstWriteStarted.await()
                viewModel.adjustOffsetMs(1_000L)
                viewModel.adjustOffsetMs(-100L)
                viewModel.resetOffsetMs()
                viewModel.adjustOffsetMs(-1_500L)
                viewModel.adjustOffsetMs(-1_000L)
                viewModel.adjustOffsetMs(100L)
                allowFirstWrite.complete(Unit)

                val observed = List(7) { repo.completedWrites.receive().second }
                assertEquals(listOf(1_500L, 2_000L, 1_900L, 0L, -1_500L, -2_000L, -1_900L), observed)

                repo.flushFlowEcho()
                assertEquals(-1_900L, viewModel.lyricsState.first { it.userOffsetMs == -1_900L }.userOffsetMs)
            }
        }
    }

    @Test
    fun rapidSongSwitchKeepsPendingOffsetCommandsBoundToOriginalSong() = runBlocking {
        withTimeout(5_000L) {
            val firstWriteStarted = CompletableDeferred<Unit>()
            val allowFirstWrite = CompletableDeferred<Unit>()
            val repo = DelayedOffsetLyricsRepository(
                autoEchoFlow = true,
                firstWriteStarted = firstWriteStarted,
                allowFirstWrite = allowFirstWrite,
            )
            withLyricsViewModel(repo) { viewModel, playbackState ->
                playbackState.value = PlaybackUiState(currentSong = firstSong)
                viewModel.lyricsState.first { it.song == firstSong }

                viewModel.adjustOffsetMs(100L)
                firstWriteStarted.await()
                viewModel.adjustOffsetMs(100L)

                playbackState.value = PlaybackUiState(currentSong = nextSong)
                viewModel.lyricsState.first { it.song == nextSong }
                viewModel.adjustOffsetMs(-100L)

                allowFirstWrite.complete(Unit)

                assertEquals(firstSong.lyricsKey() to 100L, repo.completedWrites.receive())
                assertEquals(firstSong.lyricsKey() to 200L, repo.completedWrites.receive())
                assertEquals(nextSong.lyricsKey() to -100L, repo.completedWrites.receive())
                assertEquals(200L, repo.persistedOffset(firstSong))
                assertEquals(-100L, repo.persistedOffset(nextSong))
                assertEquals(-100L, viewModel.lyricsState.first { it.song == nextSong && it.userOffsetMs == -100L }.userOffsetMs)
            }
        }
    }

    @Test
    fun singleOffsetWriteFailureDoesNotStopSubsequentCommands() = runBlocking {
        withTimeout(5_000L) {
            val repo = DelayedOffsetLyricsRepository(autoEchoFlow = true).apply {
                failNextWrite = IOException("storage temporarily busy")
            }
            withLyricsViewModel(repo) { viewModel, playbackState ->
                playbackState.value = PlaybackUiState(currentSong = firstSong)
                viewModel.lyricsState.first { it.song == firstSong }

                viewModel.adjustOffsetMs(100L)
                viewModel.adjustOffsetMs(100L)

                assertEquals(firstSong.lyricsKey() to 100L, repo.completedWrites.receive())
                assertEquals(100L, viewModel.lyricsState.first { it.userOffsetMs == 100L }.userOffsetMs)
            }
        }
    }

    @Test
    fun `inactive line blur and keep screen on toggles persist and reflect in lyricsState`() = runBlocking {
        withTimeout(5_000) {
            withLyricsViewModel(RecordingRepository()) { viewModel, _ ->
                val initial = viewModel.lyricsState.value
                assertTrue(initial.inactiveLineBlurEnabled)
                assertFalse(initial.keepScreenOn)

                viewModel.toggleInactiveLineBlur()
                val blurDisabled = viewModel.lyricsState.first { !it.inactiveLineBlurEnabled }
                assertFalse(blurDisabled.inactiveLineBlurEnabled)
                assertFalse(viewModel.preferences.first { !it.inactiveLineBlurEnabled }.inactiveLineBlurEnabled)

                viewModel.toggleKeepScreenOn()
                val keepOnEnabled = viewModel.lyricsState.first { it.keepScreenOn }
                assertTrue(keepOnEnabled.keepScreenOn)
                assertTrue(viewModel.preferences.first { it.keepScreenOn }.keepScreenOn)

                viewModel.setInactiveLineBlurEnabled(true)
                viewModel.setKeepScreenOn(false)
                val restored = viewModel.lyricsState.first { it.inactiveLineBlurEnabled && !it.keepScreenOn }
                assertTrue(restored.inactiveLineBlurEnabled)
                assertFalse(restored.keepScreenOn)
            }
        }
    }

    private suspend fun withLyricsViewModel(
        repository: LyricsRepository,
        preloadDebounceMs: Long = LYRICS_PRELOAD_DEBOUNCE_MS,
        block: suspend (LyricsViewModel, MutableStateFlow<PlaybackUiState>) -> Unit,
    ) {
        val vmScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val playbackState = MutableStateFlow(PlaybackUiState())
        val viewModel = LyricsViewModel(
            playbackController = FakePlaybackController(playbackState),
            lyricsRepository = repository,
            lyricsPreferencesRepository = FakeLyricsPreferencesRepository(),
            playbackSettingsRepository = FakePlaybackSettingsRepository(),
            networkStreamPolicy = FakeNetworkStreamPolicy(),
            scopeOverride = vmScope,
            preloadDebounceMs = preloadDebounceMs,
        )
        try {
            block(viewModel, playbackState)
        } finally {
            vmScope.cancel()
        }
    }

    private fun request(song: Song, panel: Boolean?, statusBar: Boolean = false, online: Boolean = true) =
        LyricsRequest.forPlayback(song, panel, statusBar, online)

    private class RecordingRepository : LyricsRepository {
        val observations = Channel<Pair<Song, LyricsLookupMode>>(Channel.UNLIMITED)
        val refreshes = Channel<Pair<Song, LyricsLookupMode>>(Channel.UNLIMITED)
        val cancelledOnline = Channel<Song>(Channel.UNLIMITED)
        val cancelledRefresh = Channel<Song>(Channel.UNLIMITED)

        override fun observeLyrics(song: Song, mode: LyricsLookupMode): Flow<LyricsLoadResult> = flow {
            observations.send(song to mode)
            emit(LyricsLoadResult())
            try {
                awaitCancellation()
            } finally {
                if (mode == LyricsLookupMode.ONLINE) cancelledOnline.trySend(song)
            }
        }

        override suspend fun refreshLyrics(song: Song, mode: LyricsLookupMode): LyricsTrack? {
            refreshes.send(song to mode)
            if (mode != LyricsLookupMode.ONLINE) return null
            try {
                awaitCancellation()
            } finally {
                cancelledRefresh.trySend(song)
            }
        }

        override suspend fun updateUserOffsetMs(serverId: ServerId, songId: String, offsetMs: Long) = Unit

        override suspend fun adjustUserOffsetMs(serverId: ServerId, songId: String, deltaMs: Long) = Unit
    }

    private class DelayedOffsetLyricsRepository(
        private val autoEchoFlow: Boolean = true,
        private val firstWriteStarted: CompletableDeferred<Unit>? = null,
        private val allowFirstWrite: CompletableDeferred<Unit>? = null,
    ) : LyricsRepository {
        private val persistedOffsets = MutableStateFlow<Map<LyricsSongKey, Long>>(emptyMap())
        private val echoedOffsets = MutableStateFlow<Map<LyricsSongKey, Long>>(emptyMap())
        private var blockedFirstWrite = false

        var failNextWrite: Throwable? = null
        val completedWrites = Channel<Pair<LyricsSongKey, Long>>(Channel.UNLIMITED)

        fun persistedOffset(song: Song): Long = persistedOffsets.value[song.lyricsKey()] ?: 0L

        fun flushFlowEcho() {
            echoedOffsets.value = persistedOffsets.value
        }

        override fun observeLyrics(song: Song, mode: LyricsLookupMode): Flow<LyricsLoadResult> =
            echoedOffsets.map { offsets ->
                LyricsLoadResult(userOffsetMs = offsets[song.lyricsKey()] ?: 0L)
            }

        override suspend fun refreshLyrics(song: Song, mode: LyricsLookupMode): LyricsTrack? = null

        override suspend fun updateUserOffsetMs(serverId: ServerId, songId: String, offsetMs: Long) {
            awaitFirstWriteGateIfNeeded()
            failNextWrite?.let { failure ->
                failNextWrite = null
                throw failure
            }
            val key = serverId to songId
            val clamped = CachedLyricsRecord.clampUserOffsetMs(offsetMs)
            persistedOffsets.value = persistedOffsets.value + (key to clamped)
            if (autoEchoFlow) {
                echoedOffsets.value = persistedOffsets.value
            }
            completedWrites.send(key to clamped)
        }

        override suspend fun adjustUserOffsetMs(serverId: ServerId, songId: String, deltaMs: Long) {
            awaitFirstWriteGateIfNeeded()
            failNextWrite?.let { failure ->
                failNextWrite = null
                throw failure
            }
            val key = serverId to songId
            val current = persistedOffsets.value[key] ?: 0L
            val clamped = CachedLyricsRecord.clampUserOffsetMs(current + deltaMs)
            persistedOffsets.value = persistedOffsets.value + (key to clamped)
            if (autoEchoFlow) {
                echoedOffsets.value = persistedOffsets.value
            }
            completedWrites.send(key to clamped)
        }

        private suspend fun awaitFirstWriteGateIfNeeded() {
            if (!blockedFirstWrite && allowFirstWrite != null) {
                blockedFirstWrite = true
                firstWriteStarted?.complete(Unit)
                allowFirstWrite.await()
            }
        }
    }

    private class FakePlaybackController(
        override val playbackState: StateFlow<PlaybackUiState>,
    ) : PlaybackController by unusedProxy() {
        override fun updateLiveLyricLine(text: String?) = Unit
    }

    private class FakePlaybackSettingsRepository : PlaybackSettingsRepository by unusedProxy() {
        override val settings: Flow<PlaybackSettings> = MutableStateFlow(PlaybackSettings())
    }

    private class FakeLyricsPreferencesRepository : LyricsPreferencesRepository {
        private val state = MutableStateFlow(LyricsPreferences())
        override val preferences: Flow<LyricsPreferences> = state
        override suspend fun currentPreferences(): LyricsPreferences = state.value
        override suspend fun setEnableLrcLib(enabled: Boolean) { state.value = state.value.copy(enableLrcLib = enabled) }
        override suspend fun setEnableAmllTtmlDb(enabled: Boolean) { state.value = state.value.copy(enableAmllTtmlDb = enabled) }
        override suspend fun setShowTranslation(show: Boolean) { state.value = state.value.copy(showTranslation = show) }
        override suspend fun setShowRomanization(show: Boolean) { state.value = state.value.copy(showRomanization = show) }
        override suspend fun setInactiveLineBlurEnabled(enabled: Boolean) { state.value = state.value.copy(inactiveLineBlurEnabled = enabled) }
        override suspend fun setKeepScreenOn(enabled: Boolean) { state.value = state.value.copy(keepScreenOn = enabled) }
    }

    private class FakeNetworkStreamPolicy : NetworkStreamPolicy {
        override val isMetered: StateFlow<Boolean> = MutableStateFlow(false)
    }

    companion object {
        private inline fun <reified T : Any> unusedProxy(): T = Proxy.newProxyInstance(
            T::class.java.classLoader,
            arrayOf(T::class.java),
        ) { _, method, _ -> error("Unexpected call to ${T::class.simpleName}.${method.name}") } as T
    }
}
