package com.amplayer.navidrome.automation.plugintest

import android.content.Intent
import com.amplayer.navidrome.automation.AppAutomationStateProvider
import com.amplayer.navidrome.core.automation.capture.DiagnosticsSessionCoordinator
import com.amplayer.navidrome.core.automation.capture.StreamingDiagnosticsZipPackager
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsClockSource
import com.amplayer.navidrome.core.automation.navigation.UiAutomationEngine
import com.amplayer.navidrome.core.automation.navigation.UiNavStepSpec
import com.amplayer.navidrome.core.automation.navigation.UiVisibleElement
import com.amplayer.navidrome.core.automation.plugintest.BuiltInPluginContractTestContributor
import com.amplayer.navidrome.core.automation.plugintest.BuiltInPluginIntegrationTestContributor
import com.amplayer.navidrome.core.automation.plugintest.BuiltInPluginRuntimeTestContributor
import com.amplayer.navidrome.core.automation.plugintest.PluginCapabilitiesToolResponse
import com.amplayer.navidrome.core.automation.plugintest.PluginTestCaseRegistry
import com.amplayer.navidrome.core.automation.plugintest.PluginTestEntityRefCache
import com.amplayer.navidrome.core.automation.plugintest.PluginTestRunner
import com.amplayer.navidrome.core.automation.plugintest.PluginTestRunToolResponse
import com.amplayer.navidrome.core.automation.plugintest.PluginTestToolDispatcher
import com.amplayer.navidrome.core.automation.plugintest.PluginTestToolNames
import com.amplayer.navidrome.core.automation.protocol.AutomationJson
import com.amplayer.navidrome.core.automation.protocol.AutomationRequestRegistry
import com.amplayer.navidrome.core.automation.registry.AutomationToolRequest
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
import java.io.File
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import com.amplayer.navidrome.core.database.OfflineDownloadRecord
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.PlaybackQueueItem
import com.amplayer.navidrome.core.model.PlaybackQueueSnapshot
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.QueueSection
import com.amplayer.navidrome.core.model.QueueSourceContext
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.OfflineDownloadQuality
import com.amplayer.navidrome.core.playback.PlaybackController
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.amplayer.navidrome.core.playback.dsp.EqPreset
import com.amplayer.navidrome.core.playback.dsp.EqualizerState
import com.amplayer.navidrome.core.playback.timer.SleepTimerState
import com.amplayer.navidrome.core.pluginruntime.testing.PluginLxActionProbeResult
import com.amplayer.navidrome.core.pluginruntime.testing.PluginRuntimeExportSnapshot
import com.amplayer.navidrome.core.pluginruntime.testing.PluginRuntimeTestBridge
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.MusicSource
import com.amplayer.navidrome.core.source.NoOpPluginDiagnosticLogger
import com.amplayer.navidrome.core.source.NoOpPluginRateLimitInspector
import com.amplayer.navidrome.core.source.PluginAccountInfo
import com.amplayer.navidrome.core.source.PluginAlbumDetail
import com.amplayer.navidrome.core.source.PluginAuthState
import com.amplayer.navidrome.core.source.PluginBackupEntry
import com.amplayer.navidrome.core.source.PluginCatalogPage
import com.amplayer.navidrome.core.source.PluginErrorCode
import com.amplayer.navidrome.core.source.PluginImportResult
import com.amplayer.navidrome.core.source.PluginKind
import com.amplayer.navidrome.core.source.PluginLyricsResolver
import com.amplayer.navidrome.core.source.PluginManager
import com.amplayer.navidrome.core.source.PluginPackageFormat
import com.amplayer.navidrome.core.source.PluginPreviewInfo
import com.amplayer.navidrome.core.source.PluginQrPollResult
import com.amplayer.navidrome.core.source.PluginQrSession
import com.amplayer.navidrome.core.source.PluginQrStatus
import com.amplayer.navidrome.core.source.PluginRawLyrics
import com.amplayer.navidrome.core.source.PluginSearchResult
import com.amplayer.navidrome.core.source.PluginSearchType
import com.amplayer.navidrome.core.source.PluginShareLinkResult
import com.amplayer.navidrome.core.source.PluginShareTargetType
import com.amplayer.navidrome.core.source.PluginSourceException
import com.amplayer.navidrome.core.source.ResolvedStreamMedia
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.core.source.SourceRegistry
import com.amplayer.navidrome.core.source.plugin.testing.PluginDeclarativeTestAssertion
import com.amplayer.navidrome.core.source.plugin.testing.PluginDeclarativeTestPlan
import com.amplayer.navidrome.core.source.plugin.testing.PluginDeclarativeTestStep
import com.amplayer.navidrome.core.source.plugin.testing.PluginHookAvailability
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestLayer
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestRootCauseCategory
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestRunStatus
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestStepStatus
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Full-stack mock plugin scenarios driving `PluginTestToolDispatcher` -> `PluginTestRunner` ->
 * `AppPluginTestRuntimeSpi` + `AppPluginPlaybackTestSpi` + `AppPluginIntegrationTestSpi` +
 * `PluginTestEntityRefCache` + `PluginLyricsParseInspector`.
 */
class PluginTestFullStackScenariosTest {

    @get:Rule
    val tempFolder: TemporaryFolder = TemporaryFolder()

    private class ScenarioPlaybackController(initial: PlaybackUiState) : PlaybackController {
        val state = MutableStateFlow(initial)
        override val playbackState: StateFlow<PlaybackUiState> = state
        override val sleepTimerState: StateFlow<SleepTimerState> = MutableStateFlow(SleepTimerState())
        override val eqState: StateFlow<EqualizerState> = MutableStateFlow(EqualizerState())
        val seekTargets = mutableListOf<Long>()
        var restoredPositionMs: Long? = null
        var restoredSongId: String? = null

        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun playSongs(songs: List<Song>, startIndex: Int, sourceContext: QueueSourceContext?, shuffle: Boolean) {
            val target = songs.getOrNull(startIndex)
            val items = songs.mapIndexed { idx, s ->
                PlaybackQueueItem("qi_${idx}_${s.id}", s, QueueSection.CONTINUATION, idx)
            }.toImmutableList()
            state.value = state.value.copy(
                currentSong = target,
                isPlaying = target != null,
                isBuffering = false,
                positionMs = 1_200L,
                durationMs = 200_000L,
                queueSnapshot = PlaybackQueueSnapshot(
                    items = items,
                    currentIndex = if (target != null) startIndex else -1,
                    positionMs = 1_200L,
                    isShuffleEnabled = shuffle,
                    sourceContext = sourceContext,
                ),
                errorMessage = null,
                errorPluginCode = null,
            )
        }
        override fun playSongsAtPosition(songs: List<Song>, startIndex: Int, sourceContext: QueueSourceContext?, shuffle: Boolean, initialPositionMs: Long) {
            restoredPositionMs = initialPositionMs
            restoredSongId = songs.getOrNull(startIndex)?.id
            playSongs(songs, startIndex, sourceContext, shuffle)
            state.value = state.value.copy(positionMs = initialPositionMs)
        }
        override fun playAlbum(album: Album, songs: List<Song>, startIndex: Int, shuffle: Boolean) = Unit
        override fun playNext(song: Song) = Unit
        override fun playNext(songs: List<Song>) = Unit
        override fun playLater(song: Song) = Unit
        override fun playLater(songs: List<Song>) = Unit
        override fun removeQueueItem(queueItemId: String) = Unit
        override fun moveQueueItem(fromIndex: Int, toIndex: Int) = Unit
        override fun skipToQueueIndex(index: Int) = Unit
        override fun togglePlayPause() { state.value = state.value.copy(isPlaying = !state.value.isPlaying) }
        override fun pause() { state.value = state.value.copy(isPlaying = false) }
        override fun play() { state.value = state.value.copy(isPlaying = true, positionMs = state.value.positionMs + 600L) }
        override fun stopAndClearQueue() { state.value = PlaybackUiState() }
        override fun seekTo(positionMs: Long) {
            seekTargets += positionMs
            state.value = state.value.copy(positionMs = positionMs)
        }
        override fun skipToNext() = Unit
        override fun skipToPrevious() = Unit
        override fun toggleShuffle() = Unit
        override fun cycleRepeatMode() = Unit
        override fun toggleAutoplay() = Unit
        override fun toggleFavoriteCurrent() = Unit
        override fun toggleFavorite(song: Song) = Unit
        override fun toggleFavoriteAlbum(album: Album) = Unit
        override fun toggleFavoriteArtist(artist: Artist) = Unit
        override fun clearError() { state.value = state.value.copy(errorMessage = null, errorPluginCode = null) }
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

    private class ScenarioMusicSource(
        override val serverId: ServerId,
        override val capabilities: SourceCapabilities = SourceCapabilities.PLUGIN_DEFAULT,
    ) : MusicSource {
        override val displayName: String = "Scenario Plugin"
        var hookFailure: Throwable? = null
        var shareUrlToReturn: String = "https://music.example.com/share/s1"
        var callCount: Int = 0
        var receivedPayloads = mutableListOf<String?>()

        private val artist = Artist("art_7", serverId, "Bill Evans", sourcePayloadJson = "{\"artSecret\":\"opaque_art_7\"}")
        private val album = Album("alb_7", serverId, "Waltz for Debby", displayArtist = "Bill Evans", sourcePayloadJson = "{\"albSecret\":\"opaque_alb_7\"}")
        private val song = Song("song_7", serverId, "My Foolish Heart", displayArtist = "Bill Evans", durationMs = 200_000L, sourcePayloadJson = "{\"songSecret\":\"opaque_song_7\"}")

        override suspend fun search(query: String, type: PluginSearchType, page: Int): Result<PluginSearchResult> {
            callCount++
            hookFailure?.let { return Result.failure(it) }
            return when (type) {
                PluginSearchType.ARTIST -> Result.success(PluginSearchResult(query, type, page, artists = persistentListOf(artist)))
                else -> Result.success(PluginSearchResult(query, type, page, songs = persistentListOf(song)))
            }
        }
        override suspend fun getArtistWorks(artist: Artist, type: PluginSearchType, page: Int): Result<PluginSearchResult> {
            callCount++
            receivedPayloads += artist.sourcePayloadJson
            hookFailure?.let { return Result.failure(it) }
            return Result.success(PluginSearchResult(artist.name, type, page, albums = persistentListOf(album)))
        }
        override suspend fun getAlbumDetail(album: Album, page: Int): Result<PluginAlbumDetail> {
            callCount++
            receivedPayloads += album.sourcePayloadJson
            hookFailure?.let { return Result.failure(it) }
            return Result.success(PluginAlbumDetail(album, PluginCatalogPage(persistentListOf(song))))
        }
        override suspend fun fetchRawLyrics(song: Song): PluginRawLyrics {
            callCount++
            receivedPayloads += song.sourcePayloadJson
            hookFailure?.let { throw it }
            return PluginRawLyrics(rawLrc = "[00:00.50]The night is like a lovely tune\n[00:05.00]Beware my foolish heart")
        }
        override suspend fun resolveStream(song: Song, qualityTier: AudioQualityTier, forceRefresh: Boolean): ResolvedStreamMedia {
            callCount++
            receivedPayloads += song.sourcePayloadJson
            hookFailure?.let { throw it }
            return ResolvedStreamMedia(uri = "https://cdn.example.com/track7.flac?token=secret_ephemeral_tok", actualQuality = qualityTier)
        }
        override suspend fun getShareLink(targetType: PluginShareTargetType, targetId: String, targetPayloadJson: String?): Result<PluginShareLinkResult?> {
            callCount++
            hookFailure?.let { return Result.failure(it) }
            return Result.success(PluginShareLinkResult(shareUrlToReturn))
        }
    }

    private inner class ScenarioEnv(
        initialPlugins: List<InstalledPlugin>,
        val source: ScenarioMusicSource,
        exportedByPlugin: MutableMap<String, Set<String>>,
    ) {
        var nowMonoMs: Long = 10_000L
        val clock = MonotonicClock { nowMonoMs }
        val pluginsFlow = MutableStateFlow(initialPlugins.toImmutableList())
        val exportedHooksMap = exportedByPlugin

        val priorSong = Song("prior_1", ServerId("subsonic:main"), "Prior Track", displayArtist = "Miles Davis", durationMs = 240_000L)
        val priorQueue = PlaybackQueueSnapshot(
            items = persistentListOf(PlaybackQueueItem("pq_0", priorSong, QueueSection.CONTINUATION, 0)),
            currentIndex = 0,
            positionMs = 42_000L,
        )
        val playbackController = ScenarioPlaybackController(
            PlaybackUiState(currentSong = priorSong, isPlaying = true, positionMs = 42_000L, durationMs = 240_000L, queueSnapshot = priorQueue),
        )
        val sessionManager = AdbAutomationSessionManager(clock)
        val lifecycleGuard = AutomationLifecycleGuard(sessionManager, clock).apply {
            onForegroundChanged(true)
            onWindowFocusChanged(true)
            onKeyguardLockedChanged(false)
            onInteractiveChanged(true)
        }
        val refCache = PluginTestEntityRefCache.createForTesting(clock, sessionManager)
        val pluginManager = object : PluginManager {
            override val installedPlugins: StateFlow<ImmutableList<InstalledPlugin>> = pluginsFlow
            override suspend fun previewPluginFromSource(sourceCode: String, srcUrl: String?): Result<PluginPreviewInfo> = error("unused")
            override suspend fun previewPluginFromUrl(url: String): Result<PluginPreviewInfo> = error("unused")
            override suspend fun confirmInstallPlugin(preview: PluginPreviewInfo): Result<PluginImportResult> = error("unused")
            override suspend fun updatePluginFromUrl(pluginId: String): Result<PluginImportResult> = error("unused")
            override suspend fun setPluginEnabled(pluginId: String, enabled: Boolean): Result<Unit> = Result.success(Unit)
            override suspend fun uninstallPlugin(pluginId: String): Result<Unit> = Result.success(Unit)
            override suspend fun attachEnhancer(primaryPluginId: String, enhancerPluginId: String?): Result<Unit> = Result.success(Unit)
            override suspend fun getUserVariables(pluginId: String): Map<String, String> = emptyMap()
            override suspend fun saveUserVariables(pluginId: String, values: Map<String, String>): Result<PluginAuthState> = Result.success(PluginAuthState())
            override suspend fun startQrLogin(pluginId: String): Result<PluginQrSession> = Result.success(PluginQrSession("k", "https://qr.example.com", 60))
            override suspend fun pollQrLogin(pluginId: String, key: String): Result<PluginQrPollResult> = Result.success(PluginQrPollResult(PluginQrStatus.WAITING))
            override suspend fun submitWebAuthCookies(pluginId: String, cookiesByDomain: Map<String, Map<String, String>>, rawCookieHeader: String?): Result<PluginAuthState> = Result.success(PluginAuthState())
            override suspend fun refreshAuthStatus(pluginId: String): Result<PluginAuthState> = Result.success(PluginAuthState(loggedIn = true))
            override suspend fun logoutPlugin(pluginId: String): Result<PluginAuthState> = Result.success(PluginAuthState(loggedIn = false))
            override suspend fun exportBackupManifest(includeLocalScripts: Boolean): List<PluginBackupEntry> = emptyList()
            override suspend fun restoreBackupManifest(entries: List<PluginBackupEntry>): Result<Int> = Result.success(0)
            override fun onActiveSourceSwitched(nextServerId: ServerId?) = Unit
        }
        val sourceRegistry = object : SourceRegistry {
            override val sources: StateFlow<ImmutableList<MusicSource>> = MutableStateFlow(persistentListOf(source))
            override fun getSource(serverId: ServerId): MusicSource? = if (serverId == source.serverId) source else null
            override fun onActiveSourceSwitched(nextServerId: ServerId?) = Unit
        }
        val bridge = object : PluginRuntimeTestBridge {
            override suspend fun inspectInstalledExports(plugin: InstalledPlugin): PluginRuntimeExportSnapshot =
                PluginRuntimeExportSnapshot(exportedHooks = exportedHooksMap[plugin.pluginId].orEmpty(), hostVersion = "2.0.51")
            override suspend fun executeLxAction(enhancer: InstalledPlugin, action: String, song: Song, qualityTier: AudioQualityTier, sourceKeyOverride: String?): PluginLxActionProbeResult =
                PluginLxActionProbeResult(ok = false, errorCode = "UNSUPPORTED")
            override suspend fun userVariablePresence(plugin: InstalledPlugin): Map<String, Boolean> = emptyMap()
        }
        val lyricsResolver = object : PluginLyricsResolver {
            override suspend fun fetchRawLyrics(song: Song): PluginRawLyrics = source.fetchRawLyrics(song)
        }
        val runtimeSpi = AppPluginTestRuntimeSpi(
            pluginManager = pluginManager,
            sourceRegistry = sourceRegistry,
            streamUrlResolver = null,
            lyricsResolver = lyricsResolver,
            drmLicenseResolver = null,
            rateLimitInspector = NoOpPluginRateLimitInspector,
            diagnosticLogger = NoOpPluginDiagnosticLogger,
            runtimeBridge = bridge,
            clock = clock,
        )
        val playbackSpi = AppPluginPlaybackTestSpi.createForTesting(
            playbackController = playbackController,
            pluginLyricsResolver = lyricsResolver,
            clock = clock,
            progressObserveWindowMs = 20L,
            controlTransitionTimeoutMs = 200L,
        )
        val integrationSpi = buildIntegrationSpi(clock)
        val caseRegistry = PluginTestCaseRegistry.createForTesting(
            setOf(
                BuiltInPluginContractTestContributor(),
                BuiltInPluginRuntimeTestContributor(),
                BuiltInPluginIntegrationTestContributor(),
            ),
        )
        val runner = PluginTestRunner.createForTesting(
            sessionManager = sessionManager,
            caseRegistry = caseRegistry,
            entityRefCache = refCache,
            clock = clock,
            runtimeSpi = runtimeSpi,
            playbackSpi = playbackSpi,
            integrationSpi = integrationSpi,
        )
        val dispatcher = PluginTestToolDispatcher.createForTesting(
            sessionManager = sessionManager,
            caseRegistry = caseRegistry,
            runner = runner,
            runtimeSpi = runtimeSpi,
        )

        private fun buildIntegrationSpi(clock: MonotonicClock): AppPluginIntegrationTestSpi {
            val requestRegistry = AutomationRequestRegistry.createForTesting(clock, sessionManager)
            val hostBridge = object : UiAutomationHostBridge {
                override fun currentSnapshot() = UiHostSnapshot(revision = 1L, currentPage = "player", currentTab = "player")
                override fun listVisibleElements() = listOf(UiVisibleElement(targetId = "player", role = "page"))
                override suspend fun listChildren(parentId: String, params: Map<String, String>) = UiChildrenPage()
                override suspend fun executeStep(step: UiNavStepSpec) = UiStepExecutionOutcome(ok = true, newPage = step.to)
                override suspend fun waitForSettled(timeoutMs: Long) = true
                override suspend fun inspectTarget(targetId: String, params: Map<String, String>) =
                    UiTargetInspection(found = true, visible = true, enabled = true, settled = true)
                override suspend fun executeAction(targetId: String, action: String, params: Map<String, String>) =
                    UiActionExecutionOutcome(ok = true, actionExecuted = true)
            }
            val uiEngine = UiAutomationEngine.createForTesting(sessionManager, lifecycleGuard, requestRegistry, hostBridge, clock)
            val packager = StreamingDiagnosticsZipPackager.createForTesting(
                File(tempFolder.root, "diag_${System.nanoTime()}"),
                clock,
            )
            val clockSource = object : DiagnosticsClockSource {
                override fun monoNanos(): Long = nowMonoMs * 1_000_000L
                override fun bootNanos(): Long = nowMonoMs * 1_000_000L
                override fun wallEpochMs(): Long = 1_700_000_000_000L + nowMonoMs
            }
            val stateProvider = object : AutomationHostStateProvider {
                override fun currentHostState(): AutomationHostStateSnapshot = AutomationHostStateSnapshot(
                    currentRoute = "player",
                    activeServerId = source.serverId.value,
                    playbackState = if (playbackController.state.value.isPlaying) {
                        AppAutomationStateProvider.PLAYBACK_STATE_PLAYING
                    } else {
                        AppAutomationStateProvider.PLAYBACK_STATE_PAUSED
                    },
                )
            }
            val diagnosticsCatalog = object : AutomationDiagnosticsCatalog {
                override fun listSources(): List<DiagnosticsSource> = emptyList()
            }
            val diagCoord = DiagnosticsSessionCoordinator.createForTesting(
                sessionManager = sessionManager,
                lifecycleGuard = lifecycleGuard,
                requestRegistry = requestRegistry,
                uiEngine = uiEngine,
                diagnosticsCatalog = diagnosticsCatalog,
                hostStateProvider = stateProvider,
                frameSamplers = emptySet(),
                zipPackager = packager,
                clock = clock,
                clockSource = clockSource,
                defaultPreRollMs = 0L,
                defaultPostRollMs = 0L,
            )
            return AppPluginIntegrationTestSpi(uiEngine, diagCoord, stateProvider, playbackController, clock)
        }
    }

    @Test
    fun `covers contract mismatch timeout rate limit and auth expiry circuit breaking`() = runBlocking {
        val serverId = ServerId("plugin:mf_faulty")
        val plugin = InstalledPlugin(
            pluginId = "mf_faulty", serverId = serverId, name = "Faulty Plugin", version = "1.0.0",
            authState = PluginAuthState(loggedIn = true, account = PluginAccountInfo(id = "u1")),
        )
        val source = ScenarioMusicSource(serverId)
        val env = ScenarioEnv(
            initialPlugins = listOf(plugin),
            source = source,
            exportedByPlugin = mutableMapOf("mf_faulty" to setOf("search", "getShareLink", "getAuthStatus")),
        )
        env.sessionManager.startSession(setOf(AdbAutomationScope.PLUGIN_TEST_READ), ttlMs = 120_000L)

        // 1. Contract mismatch (non-HTTP share link scheme).
        source.shareUrlToReturn = "javascript:alert(1)"
        val badShare = env.dispatcher.invoke(
            AutomationToolRequest("sc-contract", PluginTestToolNames.PLUGIN_TEST_RUN, mapOf("pluginId" to "mf_faulty", "caseId" to "runtime.hook.getShareLink", "paramsJson" to """{"id":"s1"}""")),
        )
        val badShareReport = AutomationJson.decodeFromString<PluginTestRunToolResponse>(badShare.payloadJson).report
        assertEquals(PluginTestRunStatus.FAILED, badShareReport.status)
        assertEquals(PluginTestRootCauseCategory.CONTRACT_MISMATCH, badShareReport.steps.single().rootCauseCategory)

        // 2. Timeout.
        source.hookFailure = PluginSourceException(PluginErrorCode.TIMEOUT, "upstream timed out")
        val timeoutRes = env.dispatcher.invoke(
            AutomationToolRequest("sc-timeout", PluginTestToolNames.PLUGIN_TEST_RUN, mapOf("pluginId" to "mf_faulty", "caseId" to "runtime.hook.search")),
        )
        val timeoutReport = AutomationJson.decodeFromString<PluginTestRunToolResponse>(timeoutRes.payloadJson).report
        assertEquals("TIMEOUT", timeoutReport.steps.single().businessErrorCode)
        assertNotNull(timeoutReport.steps.single().networkError)
        assertEquals(PluginTestRootCauseCategory.UPSTREAM_PLATFORM_ERROR, timeoutReport.steps.single().rootCauseCategory)

        // 3. Rate limit (with retryAfterMs & unknownRecovery) -> immediate circuit break!
        source.callCount = 0
        source.hookFailure = PluginSourceException(PluginErrorCode.RATE_LIMITED, "429", httpStatus = 429, retryAfterMs = 20_000L, unknownRecovery = false)
        val rlPlan = PluginDeclarativeTestPlan(
            planId = "rl_cb", pluginId = "mf_faulty",
            steps = listOf(
                PluginDeclarativeTestStep("s1", "runtime.hook.search"),
                PluginDeclarativeTestStep("s2", "runtime.hook.getAuthStatus"),
            ),
        )
        val rlRes = env.dispatcher.invoke(
            AutomationToolRequest("sc-rl", PluginTestToolNames.PLUGIN_TEST_RUN, mapOf("planJson" to AutomationJson.encodeToString(rlPlan))),
        )
        val rlReport = AutomationJson.decodeFromString<PluginTestRunToolResponse>(rlRes.payloadJson).report
        assertTrue(rlReport.circuitBroken)
        assertEquals(PluginTestRunner.CIRCUIT_RATE_LIMITED, rlReport.circuitBreakReason)
        assertEquals(1, source.callCount)
        assertEquals(PluginTestStepStatus.BLOCKED, rlReport.steps[1].status)

        // 3b. Rate limit with unknownRecovery=true (no Retry-After) -> also circuit-breaks immediately!
        source.callCount = 0
        source.hookFailure = PluginSourceException(PluginErrorCode.RATE_LIMITED, "429 no retry-after", httpStatus = 429, retryAfterMs = null, unknownRecovery = true)
        val rlUnknownRes = env.dispatcher.invoke(
            AutomationToolRequest("sc-rl-unk", PluginTestToolNames.PLUGIN_TEST_RUN, mapOf("planJson" to AutomationJson.encodeToString(rlPlan.copy(planId = "rl_unknown_cb")))),
        )
        val rlUnknownReport = AutomationJson.decodeFromString<PluginTestRunToolResponse>(rlUnknownRes.payloadJson).report
        assertTrue(rlUnknownReport.circuitBroken)
        assertEquals(1, source.callCount)
        assertEquals(PluginTestStepStatus.BLOCKED, rlUnknownReport.steps[1].status)

        // 4. Auth required & auth expired -> classified AUTH_EXPIRED_OR_MISSING and auth expired circuit-breaks!
        source.hookFailure = PluginSourceException(PluginErrorCode.AUTH_REQUIRED, "login required", httpStatus = 401)
        val authReqRes = env.dispatcher.invoke(
            AutomationToolRequest("sc-auth-req", PluginTestToolNames.PLUGIN_TEST_RUN, mapOf("pluginId" to "mf_faulty", "caseId" to "runtime.hook.search")),
        )
        val authReqReport = AutomationJson.decodeFromString<PluginTestRunToolResponse>(authReqRes.payloadJson).report
        assertEquals("AUTH_REQUIRED", authReqReport.steps.single().businessErrorCode)
        assertEquals(PluginTestRootCauseCategory.AUTH_EXPIRED_OR_MISSING, authReqReport.steps.single().rootCauseCategory)

        source.callCount = 0
        source.hookFailure = PluginSourceException(PluginErrorCode.AUTH_EXPIRED, "session expired", httpStatus = 401)
        val authRes = env.dispatcher.invoke(
            AutomationToolRequest("sc-auth", PluginTestToolNames.PLUGIN_TEST_RUN, mapOf("planJson" to AutomationJson.encodeToString(rlPlan.copy(planId = "auth_cb")))),
        )
        val authReport = AutomationJson.decodeFromString<PluginTestRunToolResponse>(authRes.payloadJson).report
        assertTrue(authReport.circuitBroken)
        assertEquals(PluginTestRunner.CIRCUIT_AUTH_EXPIRED, authReport.circuitBreakReason)
        assertEquals(PluginTestRootCauseCategory.AUTH_EXPIRED_OR_MISSING, authReport.steps[0].rootCauseCategory)
        assertEquals(PluginTestStepStatus.BLOCKED, authReport.steps[1].status)
    }

    @Test
    fun `covers partial feature set same-version hot reload and legacy single-file js compatibility`() = runBlocking {
        val serverId = ServerId("plugin:mf_partial")
        // Coarse SourceCapabilities booleans are true even though only 1 hook per pair is actually exported!
        val partialCaps = SourceCapabilities.PLUGIN_DEFAULT.copy(
            supportsImportLink = true,
            supportsUserLikedSongs = true,
            supportsPlaylistEditTracks = true,
            supportsRemotePlayQueue = true,
            supportsSearch = true,
            supportsDownload = true,
        )
        val pluginV1 = InstalledPlugin(
            pluginId = "mf_partial", serverId = serverId, name = "Partial Legacy", version = "1.0.0",
            packageFormat = PluginPackageFormat.SINGLE_JS,
            capabilities = partialCaps,
            contentSha256 = "sha256_v1_aaa",
            authState = PluginAuthState(loggedIn = true, account = PluginAccountInfo(id = "u1")),
        )
        val source = ScenarioMusicSource(serverId, partialCaps)
        val env = ScenarioEnv(
            initialPlugins = listOf(pluginV1),
            source = source,
            exportedByPlugin = mutableMapOf(
                "mf_partial" to setOf("search", "getMediaSource", "importMusicItem", "getUserLikedSongIds", "addSongsToPlaylist", "getPlayQueue"),
            ),
        )
        env.sessionManager.startSession(setOf(AdbAutomationScope.PLUGIN_TEST_READ), ttlMs = 120_000L)

        // 5. Partial feature set: unexported peers MUST be unsupported_with_reason despite coarse booleans!
        val capRes = env.dispatcher.invoke(
            AutomationToolRequest("sc-partial", PluginTestToolNames.PLUGIN_CAPABILITIES, mapOf("pluginId" to "mf_partial")),
        )
        val caps = AutomationJson.decodeFromString<PluginCapabilitiesToolResponse>(capRes.payloadJson).capabilities.associateBy { it.hookName }
        assertTrue(caps["importMusicItem"]!!.exported)
        assertEquals(PluginHookAvailability.UNSUPPORTED_WITH_REASON, caps["importMusicSheet"]!!.availability)
        assertTrue(caps["getUserLikedSongIds"]!!.exported)
        assertEquals(PluginHookAvailability.UNSUPPORTED_WITH_REASON, caps["getUserLikedSongs"]!!.availability)
        assertTrue(caps["addSongsToPlaylist"]!!.exported)
        assertEquals(PluginHookAvailability.UNSUPPORTED_WITH_REASON, caps["removeSongsFromPlaylist"]!!.availability)
        assertTrue(caps["getPlayQueue"]!!.exported)
        assertEquals(PluginHookAvailability.UNSUPPORTED_WITH_REASON, caps["savePlayQueue"]!!.availability)

        // 6. Same-version hot reload (same version "1.0.0", updated contentSha256 + stale ref invalidation).
        val r1 = AutomationJson.decodeFromString<PluginTestRunToolResponse>(
            env.dispatcher.invoke(AutomationToolRequest("sc-hot1", PluginTestToolNames.PLUGIN_TEST_RUN, mapOf("pluginId" to "mf_partial", "caseId" to "runtime.hook.search"))).payloadJson,
        ).report
        assertEquals("sha256_v1_aaa", r1.contentSha256)
        val oldRef = r1.steps.single().emittedEntityRefs.single()

        // Simulate hot reload with identical version but new sha256 and cache invalidation.
        env.pluginsFlow.value = persistentListOf(pluginV1.copy(contentSha256 = "sha256_v1_bbb"))
        env.refCache.invalidatePlugin("mf_partial")
        val r2 = AutomationJson.decodeFromString<PluginTestRunToolResponse>(
            env.dispatcher.invoke(
                AutomationToolRequest("sc-hot2", PluginTestToolNames.PLUGIN_TEST_RUN, mapOf("pluginId" to "mf_partial", "caseId" to "runtime.hook.getMediaSource", "entityRef" to oldRef)),
            ).payloadJson,
        ).report
        assertEquals("sha256_v1_bbb", r2.contentSha256)
        assertEquals(PluginTestStepStatus.FAILED, r2.steps.single().status)
        assertEquals("entity_ref_unknown", r2.steps.single().failedStage)

        // 8. Legacy single-file .js plugin compatibility suite passes cleanly (unexported hooks skipped).
        val legacySuite = AutomationJson.decodeFromString<PluginTestRunToolResponse>(
            env.dispatcher.invoke(
                AutomationToolRequest("sc-legacy", PluginTestToolNames.PLUGIN_TEST_SUITE, mapOf("pluginId" to "mf_partial", "suite" to "compatibility", "layer" to "contract")),
            ).payloadJson,
        ).report
        assertEquals(PluginTestRunStatus.SUCCEEDED, legacySuite.status)
        assertTrue(legacySuite.skippedSteps > 0)
    }

    @Test
    fun `covers full chained entity flow artist to album to song to lyric parse to mediaSource to real playback seek and context restore`() = runBlocking {
        val serverId = ServerId("plugin:mf_chain")
        val plugin = InstalledPlugin(
            pluginId = "mf_chain", serverId = serverId, name = "Chain Source", version = "2.0.0",
            contentSha256 = "sha_chain",
            authState = PluginAuthState(loggedIn = true, account = PluginAccountInfo(id = "u7")),
        )
        val source = ScenarioMusicSource(serverId)
        val env = ScenarioEnv(
            initialPlugins = listOf(plugin),
            source = source,
            exportedByPlugin = mutableMapOf("mf_chain" to setOf("search", "getArtistWorks", "getAlbumInfo", "getLyric", "getMediaSource")),
        )
        env.sessionManager.startSession(
            setOf(
                AdbAutomationScope.PLUGIN_TEST_READ,
                AdbAutomationScope.PLUGIN_TEST_PLAYBACK,
                AdbAutomationScope.UI_READ_NAV,
                AdbAutomationScope.DIAGNOSTICS,
            ),
            ttlMs = 120_000L,
        )

        val chainPlan = PluginDeclarativeTestPlan(
            planId = "full_chain_e2e",
            pluginId = "mf_chain",
            restorePlaybackContext = true,
            steps = listOf(
                PluginDeclarativeTestStep("s1_artist", "runtime.hook.search", params = mapOf("query" to "Bill Evans", "type" to "artist"), outputRefAlias = "artist"),
                PluginDeclarativeTestStep("s2_album", "runtime.hook.getArtistWorks", params = mapOf("type" to "album"), inputRefBindings = mapOf("entityRef" to "artist"), outputRefAlias = "album"),
                PluginDeclarativeTestStep("s3_song", "runtime.hook.getAlbumInfo", inputRefBindings = mapOf("entityRef" to "album"), outputRefAlias = "song"),
                PluginDeclarativeTestStep("s4_lyric", "runtime.hook.getLyric", inputRefBindings = mapOf("entityRef" to "song")),
                PluginDeclarativeTestStep("s5_media", "runtime.hook.getMediaSource", inputRefBindings = mapOf("entityRef" to "song")),
                PluginDeclarativeTestStep("s6_playback", BuiltInPluginRuntimeTestContributor.CASE_RUNTIME_PLAYBACK_E2E, params = mapOf("seekTargetMs" to "15000", "verifyPauseResume" to "true", "verifyLyricsSync" to "true"), inputRefBindings = mapOf("entityRef" to "song")),
                PluginDeclarativeTestStep("s7_lyrics_parse", BuiltInPluginRuntimeTestContributor.CASE_RUNTIME_LYRICS_PARSE, inputRefBindings = mapOf("entityRef" to "song"), assertions = listOf(PluginDeclarativeTestAssertion("entityCount", "gte", "2"))),
                PluginDeclarativeTestStep("s8_integration", BuiltInPluginIntegrationTestContributor.CASE_INTEGRATION_PLAYBACK_SYNC, params = mapOf("capture" to "trace")),
            ),
        )
        val res = env.dispatcher.invoke(
            AutomationToolRequest("sc-chain", PluginTestToolNames.PLUGIN_TEST_RUN, mapOf("planJson" to AutomationJson.encodeToString(chainPlan))),
        )
        assertTrue("Expected full chain to succeed: ${res.payloadJson}", res.ok)
        val report = AutomationJson.decodeFromString<PluginTestRunToolResponse>(res.payloadJson).report
        assertEquals(PluginTestRunStatus.SUCCEEDED, report.status)
        assertEquals(8, report.passedSteps)

        // Verify real playback seek occurred during playback e2e step.
        assertTrue("Expected seek to 15000ms during playback e2e", 15_000L in env.playbackController.seekTargets)

        // Verify opaque sourcePayloadJson passed through host memory at every step, never leaked to output!
        assertTrue(source.receivedPayloads.contains("{\"artSecret\":\"opaque_art_7\"}"))
        assertTrue(source.receivedPayloads.contains("{\"albSecret\":\"opaque_alb_7\"}"))
        assertTrue(source.receivedPayloads.contains("{\"songSecret\":\"opaque_song_7\"}"))
        assertFalse(res.payloadJson.contains("opaque_art_7"))
        assertFalse(res.payloadJson.contains("opaque_alb_7"))
        assertFalse(res.payloadJson.contains("opaque_song_7"))
        assertFalse(res.payloadJson.contains("secret_ephemeral_tok"))

        // Verify playback context was automatically restored to prior song & position!
        assertEquals("prior_1", env.playbackController.restoredSongId)
        assertEquals(42_000L, env.playbackController.restoredPositionMs)
    }
}
