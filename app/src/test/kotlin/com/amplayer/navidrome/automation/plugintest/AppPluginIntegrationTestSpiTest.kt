package com.amplayer.navidrome.automation.plugintest

import android.content.Intent
import com.amplayer.navidrome.automation.AppAutomationStateProvider
import com.amplayer.navidrome.core.automation.capture.DiagnosticsSessionCoordinator
import com.amplayer.navidrome.core.automation.capture.StreamingDiagnosticsZipPackager
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsClockSource
import com.amplayer.navidrome.core.automation.navigation.UiAutomationEngine
import com.amplayer.navidrome.core.automation.navigation.UiNavStepSpec
import com.amplayer.navidrome.core.automation.navigation.UiVisibleElement
import com.amplayer.navidrome.core.automation.plugintest.PluginIntegrationCheckRequest
import com.amplayer.navidrome.core.automation.protocol.AutomationRequestRegistry
import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.automation.session.AdbAutomationSessionManager
import com.amplayer.navidrome.core.automation.session.AutomationLifecycleGuard
import com.amplayer.navidrome.core.automation.session.MonotonicClock
import com.amplayer.navidrome.core.automation.spi.AutomationDiagnosticsCatalog
import com.amplayer.navidrome.core.automation.spi.AutomationHostStateProvider
import com.amplayer.navidrome.core.automation.spi.AutomationHostStateSnapshot
import com.amplayer.navidrome.core.automation.spi.UiActionExecutionOutcome
import com.amplayer.navidrome.core.automation.spi.UiAutomationHostBridge
import com.amplayer.navidrome.core.automation.spi.UiChildrenPage
import com.amplayer.navidrome.core.automation.spi.UiHostSnapshot
import com.amplayer.navidrome.core.automation.spi.UiStepExecutionOutcome
import com.amplayer.navidrome.core.automation.spi.UiTargetInspection
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsSource
import com.amplayer.navidrome.core.database.OfflineDownloadRecord
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.QueueSourceContext
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.OfflineDownloadQuality
import com.amplayer.navidrome.core.playback.PlaybackController
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.amplayer.navidrome.core.playback.dsp.EqPreset
import com.amplayer.navidrome.core.playback.dsp.EqualizerState
import com.amplayer.navidrome.core.playback.timer.SleepTimerState
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestRootCauseCategory
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AppPluginIntegrationTestSpiTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class StubPlaybackController(
        initial: PlaybackUiState = PlaybackUiState(),
    ) : PlaybackController {
        val state = MutableStateFlow(initial)
        override val playbackState: StateFlow<PlaybackUiState> = state
        override val sleepTimerState: StateFlow<SleepTimerState> = MutableStateFlow(SleepTimerState())
        override val eqState: StateFlow<EqualizerState> = MutableStateFlow(EqualizerState())
        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun playSongs(songs: List<Song>, startIndex: Int, sourceContext: QueueSourceContext?, shuffle: Boolean) = Unit
        override fun playAlbum(album: Album, songs: List<Song>, startIndex: Int, shuffle: Boolean) = Unit
        override fun playNext(song: Song) = Unit
        override fun playNext(songs: List<Song>) = Unit
        override fun playLater(song: Song) = Unit
        override fun playLater(songs: List<Song>) = Unit
        override fun removeQueueItem(queueItemId: String) = Unit
        override fun moveQueueItem(fromIndex: Int, toIndex: Int) = Unit
        override fun skipToQueueIndex(index: Int) = Unit
        override fun togglePlayPause() = Unit
        override fun play() = Unit
        override fun pause() = Unit
        override fun stopAndClearQueue() = Unit
        override fun seekTo(positionMs: Long) = Unit
        override fun skipToNext() = Unit
        override fun skipToPrevious() = Unit
        override fun toggleShuffle() = Unit
        override fun cycleRepeatMode() = Unit
        override fun toggleAutoplay() = Unit
        override fun toggleFavoriteCurrent() = Unit
        override fun toggleFavorite(song: Song) = Unit
        override fun toggleFavoriteAlbum(album: Album) = Unit
        override fun toggleFavoriteArtist(artist: Artist) = Unit
        override fun clearError() = Unit
        override fun startSleepTimer(minutes: Int) = Unit
        override fun startSleepTimerEndOfTrack() = Unit
        override fun cancelSleepTimer() = Unit
        override fun setPlaybackSpeed(speed: Float) = Unit
        override fun setLockPitch(lockPitch: Boolean) = Unit
        override fun setEqEnabled(enabled: Boolean) = Unit
        override fun selectEqPreset(preset: EqPreset) = Unit
        override fun setEqBandLevel(bandIndex: Int, levelMb: Int) = Unit
        override fun createSystemEqualizerIntent(): Intent = Intent()
        override fun setOfflineMode(enabled: Boolean) = Unit
        override fun observeDownloads(serverId: ServerId): Flow<ImmutableList<OfflineDownloadRecord>> = flowOf(persistentListOf())
        override fun observeDownloadedSongIds(serverId: ServerId): Flow<Set<String>> = flowOf(emptySet())
        override fun downloadSong(song: Song, quality: OfflineDownloadQuality?) = Unit
        override fun downloadAlbum(album: Album, songs: List<Song>, quality: OfflineDownloadQuality?) = Unit
        override fun downloadPlaylist(playlist: Playlist, songs: List<Song>, quality: OfflineDownloadQuality?) = Unit
        override fun pauseDownload(serverId: ServerId, songId: String) = Unit
        override fun resumeDownload(serverId: ServerId, songId: String) = Unit
        override fun retryDownload(serverId: ServerId, songId: String) = Unit
        override fun deleteDownload(serverId: ServerId, songId: String) = Unit
        override fun deleteAllDownloads(serverId: ServerId) = Unit
        override fun getStreamCacheUsedBytes(): Long = 0L
        override fun getOfflineDownloadsUsedBytes(): Long = 0L
        override fun clearStreamCache() = Unit
        override fun updateStreamCacheQuotaMb(limitMb: Int) = Unit
        override fun triggerOfflineSync() = Unit
        override fun setStatusBarLyricsEnabled(enabled: Boolean) = Unit
        override fun updateLiveLyricLine(text: String?) = Unit
    }

    private fun createHarness(
        scopes: Set<AdbAutomationScope> = setOf(
            AdbAutomationScope.UI_READ_NAV,
            AdbAutomationScope.DIAGNOSTICS,
            AdbAutomationScope.PLUGIN_TEST_READ,
            AdbAutomationScope.PLUGIN_TEST_PLAYBACK,
        ),
        hostStateRef: AtomicReference<AutomationHostStateSnapshot>,
        playbackController: PlaybackController,
    ): AppPluginIntegrationTestSpi {
        val nowMs = 5_000L
        val clock = MonotonicClock { nowMs }
        val sessionManager = AdbAutomationSessionManager(clock)
        sessionManager.startSession(scopes)
        val lifecycleGuard = AutomationLifecycleGuard(sessionManager, clock).apply {
            onForegroundChanged(true)
            onWindowFocusChanged(true)
            onKeyguardLockedChanged(false)
            onInteractiveChanged(true)
        }
        val requestRegistry = AutomationRequestRegistry.createForTesting(clock, sessionManager)
        val currentPage = AtomicReference("home")
        val bridge = object : UiAutomationHostBridge {
            override fun currentSnapshot() = UiHostSnapshot(
                revision = 2L,
                currentPage = currentPage.get(),
                currentTab = currentPage.get(),
            )
            override fun listVisibleElements() = listOf(
                UiVisibleElement(targetId = currentPage.get(), role = "page"),
            )
            override suspend fun listChildren(parentId: String, params: Map<String, String>) = UiChildrenPage()
            override suspend fun executeStep(step: UiNavStepSpec): UiStepExecutionOutcome {
                currentPage.set(step.to)
                return UiStepExecutionOutcome(ok = true, newPage = step.to)
            }
            override suspend fun waitForSettled(timeoutMs: Long) = true
            override suspend fun inspectTarget(targetId: String, params: Map<String, String>) =
                UiTargetInspection(found = true, visible = true, enabled = true, settled = true)
            override suspend fun executeAction(targetId: String, action: String, params: Map<String, String>) =
                UiActionExecutionOutcome(ok = true, actionExecuted = true)
        }
        val uiEngine = UiAutomationEngine.createForTesting(sessionManager, lifecycleGuard, requestRegistry, bridge, clock)
        val packager = StreamingDiagnosticsZipPackager.createForTesting(
            File(tempFolder.root, "diag_${System.nanoTime()}"),
            clock,
        )
        val clockSource = object : DiagnosticsClockSource {
            override fun monoNanos(): Long = nowMs * 1_000_000L
            override fun bootNanos(): Long = nowMs * 1_000_000L
            override fun wallEpochMs(): Long = 1_700_000_000_000L + nowMs
        }
        val hostStateProvider = object : AutomationHostStateProvider {
            override fun currentHostState(): AutomationHostStateSnapshot = hostStateRef.get()
        }
        val diagnosticsCatalog = object : AutomationDiagnosticsCatalog {
            override fun listSources(): List<DiagnosticsSource> = emptyList()
        }
        val coordinator = DiagnosticsSessionCoordinator.createForTesting(
            sessionManager = sessionManager,
            lifecycleGuard = lifecycleGuard,
            requestRegistry = requestRegistry,
            uiEngine = uiEngine,
            diagnosticsCatalog = diagnosticsCatalog,
            hostStateProvider = hostStateProvider,
            frameSamplers = emptySet(),
            zipPackager = packager,
            clock = clock,
            clockSource = clockSource,
            defaultPreRollMs = 0L,
            defaultPostRollMs = 0L,
        )
        return AppPluginIntegrationTestSpi(
            uiAutomationEngine = uiEngine,
            diagnosticsCoordinator = coordinator,
            hostStateProvider = hostStateProvider,
            playbackController = playbackController,
            clock = clock,
        )
    }

    @Test
    fun `runIntegrationCheck correlates trace diagnostics artifact and verifies UI browse consistency`() = runBlocking {
        val hostStateRef = AtomicReference(
            AutomationHostStateSnapshot(
                currentRoute = "library",
                activeServerId = "plugin:mf_demo",
                playbackState = AppAutomationStateProvider.PLAYBACK_STATE_IDLE,
            ),
        )
        val spi = createHarness(hostStateRef = hostStateRef, playbackController = StubPlaybackController())

        val outcome = spi.runIntegrationCheck(
            PluginIntegrationCheckRequest(
                requestId = "req-int-1",
                runId = "ptf_1",
                stepId = "step_1",
                pluginId = "mf_demo",
                serverId = "plugin:mf_demo",
                checkKind = AppPluginIntegrationTestSpi.CHECK_UI_BROWSE,
                captureMode = "trace",
            ),
        )

        assertTrue(outcome.ok)
        assertTrue(outcome.uiConsistent)
        assertNotNull(outcome.diagnosticsArtifactUri)
        assertTrue(outcome.diagnosticsArtifactUri!!.contains("req-int-1_step_1"))
    }

    @Test
    fun `runIntegrationCheck flags UI and playback inconsistency when host state diverges from PlaybackController`() =
        runBlocking {
            val playingSong = Song(
                id = "song_10",
                serverId = ServerId("plugin:mf_demo"),
                title = "Track Ten",
                displayArtist = "Artist",
            )
            val controller = StubPlaybackController(
                initial = PlaybackUiState(currentSong = playingSong, isPlaying = true),
            )
            val hostStateRef = AtomicReference(
                AutomationHostStateSnapshot(
                    currentRoute = "player",
                    activeServerId = "plugin:mf_demo",
                    playbackState = AppAutomationStateProvider.PLAYBACK_STATE_IDLE,
                    extras = mapOf(AppAutomationStateProvider.EXTRA_CURRENT_SONG_ID to "wrong_song"),
                ),
            )
            val spi = createHarness(hostStateRef = hostStateRef, playbackController = controller)

            val outcome = spi.runIntegrationCheck(
                PluginIntegrationCheckRequest(
                    requestId = "req-int-2",
                    runId = "ptf_2",
                    stepId = "step_1",
                    pluginId = "mf_demo",
                    serverId = "plugin:mf_demo",
                    checkKind = AppPluginIntegrationTestSpi.CHECK_UI_PLAYBACK_SYNC,
                    captureMode = "trace",
                ),
            )

            assertFalse(outcome.ok)
            assertFalse(outcome.uiConsistent)
            assertEquals(PluginTestRootCauseCategory.UI_OR_DATA_INCONSISTENCY, outcome.rootCauseCategory)
        }

    @Test
    fun `runIntegrationCheck blocks self-elevation protected target before navigation`() = runBlocking {
        val hostStateRef = AtomicReference(AutomationHostStateSnapshot(currentRoute = "home"))
        val spi = createHarness(hostStateRef = hostStateRef, playbackController = StubPlaybackController())

        val outcome = spi.runIntegrationCheck(
            PluginIntegrationCheckRequest(
                requestId = "req-int-3",
                runId = "ptf_3",
                stepId = "step_1",
                pluginId = "mf_demo",
                serverId = "plugin:mf_demo",
                checkKind = AppPluginIntegrationTestSpi.CHECK_UI_BROWSE,
                captureMode = "trace",
                params = mapOf("targetId" to "settings.adb_test_session"),
            ),
        )

        assertFalse(outcome.ok)
        assertFalse(outcome.uiConsistent)
        assertEquals("self_elevation_guard", outcome.failedStage)
    }
}
