package com.amplayer.navidrome.core.playback

import android.content.Intent
import android.media.AudioManager
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.MainThread
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.amplayer.navidrome.core.database.OfflineDownloadRecord
import com.amplayer.navidrome.core.database.PlaybackPersistenceRepository
import com.amplayer.navidrome.core.database.StarTargetType
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.AudioBufferProfile
import com.amplayer.navidrome.core.model.AudioOutputBackendPreference
import com.amplayer.navidrome.core.model.DsdOutputMode
import com.amplayer.navidrome.core.model.DspSettings
import com.amplayer.navidrome.core.model.MixerNegotiationStatus
import com.amplayer.navidrome.core.model.PerDeviceAudioProfile
import com.amplayer.navidrome.core.model.PlaybackQueueItem
import com.amplayer.navidrome.core.model.PlaybackQueueSnapshot
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.QueueSourceContext
import com.amplayer.navidrome.core.model.QueueSourceType
import com.amplayer.navidrome.core.model.RepeatMode
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.model.UsbDacDevicePreference
import com.amplayer.navidrome.core.playback.usb.UsbExclusiveEngineCoordinator
import com.amplayer.navidrome.core.playback.usb.UsbExclusiveSessionManager
import com.amplayer.navidrome.core.playback.usb.UsbHostGateway
import com.amplayer.navidrome.core.playback.usb.UsbNegotiationResult
import com.amplayer.navidrome.core.playback.autoplay.AutoplayRadioController
import com.amplayer.navidrome.core.playback.cache.EncryptedSegmentCacheController
import com.amplayer.navidrome.core.playback.cache.NextTrackStreamPreloader
import com.amplayer.navidrome.core.playback.crossfade.AutomixTransitionAnalyzer
import com.amplayer.navidrome.core.playback.download.OfflineDownloadManager
import com.amplayer.navidrome.core.playback.download.StreamCacheController
import com.amplayer.navidrome.core.playback.dsp.AudioEffectsManager
import com.amplayer.navidrome.core.playback.dsp.EqPreset
import com.amplayer.navidrome.core.playback.dsp.EqualizerState
import com.amplayer.navidrome.core.playback.dsp.PlayPauseFadeBypassPolicy
import com.amplayer.navidrome.core.playback.dsp.PlayPauseFadeController
import com.amplayer.navidrome.core.playback.dsp.PlaybackEffectsCoordinator
import com.amplayer.navidrome.core.playback.dsp.PlaybackSpeedConfig
import com.amplayer.navidrome.core.playback.lyrics.ExternalLyricsSource
import com.amplayer.navidrome.core.playback.lyrics.NoOpExternalLyricsSource
import com.amplayer.navidrome.core.playback.lyrics.OplusNativeLyricsSupport
import com.amplayer.navidrome.core.playback.lyrics.StatusBarLyricsBridge
import com.amplayer.navidrome.core.playback.media.MediaMetadataMapper
import com.amplayer.navidrome.core.playback.network.NetworkStreamPolicy
import com.amplayer.navidrome.core.playback.queue.DualTierQueueManager
import com.amplayer.navidrome.core.playback.stream.PlaybackStringResolver
import com.amplayer.navidrome.core.playback.stream.TranscodeOffsetSeekController
import com.amplayer.navidrome.core.playback.stream.logPlaybackFailure
import com.amplayer.navidrome.core.playback.sync.OfflineSyncScheduler
import com.amplayer.navidrome.core.playback.sync.PodcastResumeTracker
import com.amplayer.navidrome.core.playback.sync.RemotePlayQueuePrompt
import com.amplayer.navidrome.core.playback.sync.RemotePlayQueueSyncCoordinator
import com.amplayer.navidrome.core.playback.sync.ScrobbleTracker
import com.amplayer.navidrome.core.playback.sync.StarSyncManager
import com.amplayer.navidrome.core.playback.timer.SleepTimerController
import com.amplayer.navidrome.core.playback.timer.SleepTimerMode
import com.amplayer.navidrome.core.playback.timer.SleepTimerState
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.NoOpPluginDiagnosticLogger
import com.amplayer.navidrome.core.source.PluginDiagnosticLogger
import com.amplayer.navidrome.core.source.PluginSandboxKeepAlive
import com.amplayer.navidrome.core.source.SourceRegistry
import com.amplayer.navidrome.core.network.ServerRepository
import java.util.concurrent.atomic.AtomicLong
import kotlinx.collections.immutable.ImmutableList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Application-scoped playback coordinator attached to [PlaybackService]'s singleton [ExoPlayer].
 *
 * Bridges queue management, DSP (ReplayGain/Speed/EQ), sleep timer, status bar lyrics,
 * scrobbling/favorite sync, offline downloads, and stream cache quota controls.
 */
@UnstableApi
internal class PlaybackEngine(
    private val settingsRepository: PlaybackSettingsRepository,
    private val networkStreamPolicy: NetworkStreamPolicy,
    private val autoplayRadioController: AutoplayRadioController,
    private val mediaMetadataMapper: MediaMetadataMapper,
    private val persistenceRepository: PlaybackPersistenceRepository,
    private val serverRepository: ServerRepository,
    private val sleepTimerController: SleepTimerController,
    private val audioEffectsManager: AudioEffectsManager,
    private val statusBarLyricsBridge: StatusBarLyricsBridge,
    private val scrobbleTracker: ScrobbleTracker,
    private val starSyncManager: StarSyncManager,
    private val offlineDownloadManager: OfflineDownloadManager,
    private val streamCacheController: StreamCacheController,
    private val syncScheduler: OfflineSyncScheduler,
    private val externalLyricsSource: ExternalLyricsSource = NoOpExternalLyricsSource,
    mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val elapsedRealtimeNanosProvider: () -> Long = SystemClock::elapsedRealtimeNanos,
    private val elapsedRealtimeMsProvider: () -> Long = SystemClock::elapsedRealtime,
    private val mediaItemFactory: ((PlaybackQueueItem, TranscodeProfile, Int?) -> MediaItem)? = null,
    queuePersistenceErrorLogger: ((operation: String, error: Throwable) -> Unit)? = null,
    private val audioManager: AudioManager? = null,
    private val reportPlaybackFailure: (String, Throwable, Format?) -> Unit = ::logPlaybackFailure,
    private val songMetadataBuilder: (Song, ByteArray?, String?, String?, Int?, String?) -> MediaMetadata = mediaMetadataMapper::buildSongMetadata,
    private val artworkFetcher: suspend (Song) -> Pair<ByteArray?, String?> = mediaMetadataMapper::fetchBoundedArtworkBytes,
    private val isOplusNativeLyricsPlatform: Boolean = OplusNativeLyricsSupport.isSupported,
    private val nextTrackPreloader: NextTrackStreamPreloader? = null,
    private val onSourceSwitched: ((previousServerId: ServerId?) -> Unit)? = null,
    private val onPluginQualityCeilingChanged: ((serverId: ServerId?, songId: String?) -> Unit)? = null,
    private val qualityAwareMediaItemFactory: ((PlaybackQueueItem, TranscodeProfile, Int?, AudioQualityTier?) -> MediaItem)? = null,
    private val podcastResumeTracker: PodcastResumeTracker? = null,
    private val pluginAuthRevision: StateFlow<Long>? = null,
    private val onPluginAuthRevisionChanged: (() -> Unit)? = null,
    private val resolveString: PlaybackStringResolver? = null,
    private val onPluginRetryCurrentTrack: ((serverId: ServerId, songId: String) -> Unit)? = null,
    private val onPluginCompatibleFallback: ((ServerId, String, List<String>, AudioQualityTier?) -> Unit)? = null,
    private val onNetworkSwitched: (() -> Unit)? = null,
    private val pluginSandboxKeepAlive: PluginSandboxKeepAlive? = null,
    private val pluginDiagnosticLogger: PluginDiagnosticLogger = NoOpPluginDiagnosticLogger,
    private val sourceRegistry: SourceRegistry? = null,
    private val localQueueUpdatedAtProvider: (suspend (ServerId) -> Long)? = null,
    private val automixAnalyzer: AutomixTransitionAnalyzer? = null,
    private val usbHostGateway: UsbHostGateway? = null,
    private val encryptedSegmentCacheController: EncryptedSegmentCacheController? = null,
    private val onPlaybackLooperChanged: ((Looper?) -> Unit)? = null,
) {
    private val mainScope = CoroutineScope(SupervisorJob() + mainDispatcher)
    private val ioScope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val ioCoordinator = PlaybackIoCoordinator(
        scope = ioScope,
        setStarred = starSyncManager::setStarred,
        settingsRepository = settingsRepository,
        updateStreamCacheQuota = streamCacheController::updateQuotaMb,
        clearStreamCacheAction = streamCacheController::clearStreamCache,
        updateEncryptedSegmentCacheQuota = { limitMb -> encryptedSegmentCacheController?.updateQuotaMb(limitMb) },
        clearEncryptedSegmentCacheAction = { encryptedSegmentCacheController?.clearAll() },
        recordPlayHistoryAction = persistenceRepository::recordPlayHistory,
    )

    private val queueManager = DualTierQueueManager()
    private val seekController = TranscodeOffsetSeekController()
    private val usbCoordinator: UsbExclusiveEngineCoordinator = UsbExclusiveEngineCoordinator(
        gateway = usbHostGateway,
        ioCoordinator = ioCoordinator,
        sourceRegistry = sourceRegistry,
        currentSongProvider = { queueManager.currentSnapshot.currentItem?.song },
        onRoutingInvalidated = { mainScope.launch { onOutputBackendConfigChanged?.invoke(); refreshUiState() } },
        onUrgentPausePlayback = { reason ->
            mainScope.launch {
                playPauseFadeController.abortImmediate(player, "usb_$reason")
                player?.let { exo -> exo.playWhenReady = false; exo.pause() }
                refreshUiState(forceSnapClock = true)
            }
        },
    )
    internal val usbSessionManager: UsbExclusiveSessionManager get() = usbCoordinator.sessionManager
    internal fun currentSourceSupportsBitPerfect(): Boolean = usbCoordinator.currentSourceSupportsBitPerfect()
    internal fun onUsbDirectOutputFailurePauseRequested(result: UsbNegotiationResult) = usbCoordinator.onDirectOutputFailurePauseRequested(result)

    private val _uiState = MutableStateFlow(PlaybackUiState())
    val uiState: StateFlow<PlaybackUiState> = _uiState.asStateFlow()
    val sleepTimerState: StateFlow<SleepTimerState> get() = sleepTimerController.state
    val eqState: StateFlow<EqualizerState> get() = audioEffectsManager.state

    @Volatile private var currentSettings: PlaybackSettings = PlaybackSettings()
    val currentPlaybackSettings: PlaybackSettings get() = currentSettings
    val currentEffectivePlaybackSpeed: Float
        get() = currentSettings.effectiveSpeedConfigFor(queueManager.currentSnapshot.currentItem?.song).sanitizedSpeed

    // Lock-free cache updated on main so background loader threads never call ExoPlayer.getVolume().
    @Volatile private var cachedPlayerVolume: Float = 1f
    val currentPlayerVolume: Float get() = cachedPlayerVolume

    private fun updateCachedPlayerVolume(volume: Float) {
        cachedPlayerVolume = if (volume.isFinite()) volume.coerceIn(0f, 1f) else 1f
    }

    @Volatile private var serversById: Map<ServerId, ServerConfig> = emptyMap()
    @Volatile private var activeServerId: ServerId? = null

    private var player: ExoPlayer? = null
    private var primaryChain: PlayerAudioChain? = null
    private var attachGeneration: Long = 0L
    private var onPrimaryPlayerPromotedCallback: ((oldPrimary: PlayerAudioChain, newPrimary: PlayerAudioChain) -> Unit)? = null
    internal var onSessionPlaybackIntentChanged: (() -> Unit)? = null
    private val effects = PlaybackEffectsCoordinator(
        scope = mainScope,
        sessionEffects = audioEffectsManager,
        elapsedRealtimeMsProvider = elapsedRealtimeMsProvider,
        automixAnalyzer = automixAnalyzer,
        activeMixerStatusProvider = {
            PlaybackOutputRoutes.currentTelemetrySnapshot()?.mixerStatus ?: MixerNegotiationStatus.NOT_APPLICABLE
        },
        isWeakOrMeteredNetworkProvider = { !hasNetwork || networkStreamPolicy.isMetered.value },
        onAutomixAnalysisReady = { mainScope.launch { crossfadeAndTicker.wake() } },
        onPlayerVolumeApplied = ::updateCachedPlayerVolume,
        isPlayPauseFadingOutProvider = { playPauseFadeController.isFadingOut },
    )
    private val playPauseFadeController: PlayPauseFadeController = PlayPauseFadeController(
        scope = mainScope, elapsedRealtimeMsProvider = elapsedRealtimeMsProvider,
        settingsProvider = { currentSettings }, shouldBypassExternal = ::shouldBypassPlayPauseFade,
        applyPlayPauseGain = effects::setPlayPauseFadeGain, onCancelCrossfadeForPause = effects::cancelCrossfadeForPause,
        onIntentChanged = ::onPlayPauseFadeIntentChanged,
        onFadingStateChanged = { fading -> _uiState.update { it.copy(isPlayPauseFading = fading) } },
    )
    internal val effectiveSessionPlayingOverride: Boolean? get() = playPauseFadeController.effectiveIsPlayingIntent
    private val initialSettingsApplied = CompletableDeferred<Unit>()
    private var attachJob: Job? = null
    private var audioAnalytics: PlaybackAudioAnalytics? = null
    private var decoderRetry: AudioDecoderRetryState? = null
    private var sessionLayoutUpdater: ((isStarred: Boolean, repeatMode: RepeatMode) -> Unit)? = null
    private val pendingServiceActions = ArrayDeque<() -> Boolean>()

    private data class PendingPriorGlobalSpeed(
        val podcastKey: String,
        val scopeGeneration: Long,
        val priorGlobalSpeed: Float,
    )

    private var isInternalMutation: Boolean = false
    private var wasSuppressedByTransientFocusLoss: Boolean = false
    private var lastRecordedHistoryItemId: String? = null
    private var activePodcastSpeedKey: String? = null
    private var podcastSpeedScopeGeneration: Long = 0L
    private var pendingPriorGlobalSpeed: PendingPriorGlobalSpeed? = null
    private var latestSpeedMutationSeq: Long = 0L
    private val completedSpeedMutationSeq = AtomicLong(0L)
    private var lastReportedPluginSandboxKeepAlive: Boolean = false

    @Volatile
    private var hasNetwork: Boolean = true

    private val lyricsMetadataPublisher: LyricsMetadataPublisher = LyricsMetadataPublisher(
        mainScope = mainScope,
        externalLyricsSource = externalLyricsSource,
        songMetadataBuilder = songMetadataBuilder,
        artworkFetcher = artworkFetcher,
        playerProvider = { player },
        currentQueueItemProvider = { queueManager.currentSnapshot.currentItem },
        settingsProvider = { currentSettings },
        hasNetworkProvider = { hasNetwork },
        currentEffectivePositionMs = { exo, song -> audioOutputFallbackCoordinator.currentEffectivePositionMs(exo, song) },
        withInternalMutation = { block -> withInternalMutation(block) },
        isPlayingProvider = { exo -> playPauseFadeController.isEffectivelyPlaying(exo) },
    )

    private val scrobblePlaybackSync: ScrobblePlaybackSync = ScrobblePlaybackSync(
        scrobbleTracker = scrobbleTracker,
        currentQueueSnapshotProvider = { queueManager.currentSnapshot },
        resolveDurationMs = { exo, song -> audioOutputFallbackCoordinator.resolveDurationMs(exo, song) },
    )

    private val engineHost: PlaybackEngineHost = object : PlaybackEngineHost {
        override val mainScope: CoroutineScope get() = this@PlaybackEngine.mainScope
        override val queueManager: DualTierQueueManager get() = this@PlaybackEngine.queueManager
        override val seekController: TranscodeOffsetSeekController get() = this@PlaybackEngine.seekController
        override val effects: PlaybackEffectsCoordinator get() = this@PlaybackEngine.effects
        override val lyricsMetadataPublisher: LyricsMetadataPublisher get() = this@PlaybackEngine.lyricsMetadataPublisher
        override val scrobblePlaybackSync: ScrobblePlaybackSync get() = this@PlaybackEngine.scrobblePlaybackSync
        override val player: ExoPlayer? get() = this@PlaybackEngine.player
        override val primaryChain: PlayerAudioChain? get() = this@PlaybackEngine.primaryChain
        override val audioAnalytics: PlaybackAudioAnalytics? get() = this@PlaybackEngine.audioAnalytics
        override val decoderRetry: AudioDecoderRetryState? get() = this@PlaybackEngine.decoderRetry
        override val activeServerId: ServerId? get() = this@PlaybackEngine.activeServerId
        override val serversById: Map<ServerId, ServerConfig> get() = this@PlaybackEngine.serversById
        override val currentSettings: PlaybackSettings get() = this@PlaybackEngine.currentSettings
        override val hasNetwork: Boolean get() = this@PlaybackEngine.hasNetwork
        override val isInternalMutation: Boolean get() = this@PlaybackEngine.isInternalMutation
        override val uiStateValue: PlaybackUiState get() = _uiState.value
        override val hasPendingServiceActions: Boolean get() = pendingServiceActions.isNotEmpty()
        override val isPlayPauseFading: Boolean get() = playPauseFadeController.isFading
        override fun isEffectivelyPlaying(exo: ExoPlayer?): Boolean = playPauseFadeController.isEffectivelyPlaying(exo)
        override fun finalizePendingPauseForSeek() = playPauseFadeController.finalizePendingPauseImmediate(player, "seek")
        override fun cancelPlayPauseFade(reason: String) = playPauseFadeController.abortImmediate(player, reason)
        override fun onAudioPositionAdvancing() = playPauseFadeController.onAudioPositionAdvancing()
        override fun activeTranscodeProfile(): TranscodeProfile = networkStreamPolicy.currentProfile(currentSettings)
        override fun withInternalMutation(block: () -> Unit) = this@PlaybackEngine.withInternalMutation(block)
        override fun refreshUiState(forceSnapClock: Boolean, progressOnly: Boolean) =
            crossfadeAndTicker.refreshUiState(forceSnapClock = forceSnapClock, progressOnly = progressOnly)
        override fun notifySessionCustomLayout(snapshot: PlaybackQueueSnapshot) =
            this@PlaybackEngine.notifySessionCustomLayout(snapshot)
        override fun onActiveTrackBecameCurrent(snapshot: PlaybackQueueSnapshot, recordHistory: Boolean) =
            this@PlaybackEngine.onActiveTrackBecameCurrent(snapshot, recordHistory = recordHistory)
        override fun syncActiveTrackSpeed(snapshot: PlaybackQueueSnapshot) =
            this@PlaybackEngine.syncActiveTrackSpeed(snapshot)
        override fun stopAndClearQueueOnMain() = this@PlaybackEngine.stopAndClearQueueOnMain()
        override fun updateActiveServerId(serverId: ServerId?) { this@PlaybackEngine.activeServerId = serverId }
        override fun clearErrorMessage() = this@PlaybackEngine.clearError()
        override fun retryCurrentPlayback(autoPlay: Boolean) =
            audioOutputFallbackCoordinator.retryCurrentPlayback(autoPlay = autoPlay)
        override fun tryPromoteActiveCrossfade(
            targetQueueItemId: String,
            outgoingPositionMs: Long?,
            hasExplicitOutgoingPosition: Boolean,
            userSkip: Boolean,
            allowStandbyAtZero: Boolean,
            expectedTargetQueueIndex: Int?,
        ): Boolean = crossfadeAndTicker.tryPromoteActiveCrossfade(
            targetQueueItemId = targetQueueItemId,
            outgoingPositionMs = outgoingPositionMs,
            hasExplicitOutgoingPosition = hasExplicitOutgoingPosition,
            userSkip = userSkip,
            allowStandbyAtZero = allowStandbyAtZero,
            expectedTargetQueueIndex = expectedTargetQueueIndex,
        )
    }

    private val audioOutputFallbackCoordinator: AudioOutputFallbackCoordinator = AudioOutputFallbackCoordinator(
        host = engineHost,
        networkStreamPolicy = networkStreamPolicy,
        ioCoordinator = ioCoordinator,
        nextTrackPreloader = nextTrackPreloader,
        audioManager = audioManager,
        elapsedRealtimeMsProvider = elapsedRealtimeMsProvider,
        reportPlaybackFailure = reportPlaybackFailure,
        onPluginQualityCeilingChanged = onPluginQualityCeilingChanged,
        onPluginAuthRevisionChanged = onPluginAuthRevisionChanged,
        queueRestoreProvider = { queueRestoreCoordinator },
        stopProgressTicker = { crossfadeAndTicker.stop() },
        updateInterpolatorOnError = { snapshot, retrying ->
            val currentSong = snapshot.currentItem?.song
            crossfadeAndTicker.updateInterpolatorAnchor(
                positionMs = _uiState.value.positionMs,
                isPlaying = false,
                isBuffering = retrying,
                playbackSpeed = effects.effectiveSpeed,
                durationMs = _uiState.value.durationMs,
                trackKey = crossfadeAndTicker.resolveTrackKey(snapshot.currentItem?.queueItemId, currentSong),
                forceSnap = true,
            )
        },
        applyPlayerErrorUiState = { retrying, errorMessage, errorPluginCode ->
            _uiState.update {
                it.copy(
                    isPlaying = false,
                    isBuffering = retrying,
                    errorMessage = errorMessage,
                    errorPluginCode = errorPluginCode,
                    audioTelemetry = null,
                )
            }
        },
        resolveString = resolveString,
        onPluginRetryCurrentTrack = onPluginRetryCurrentTrack,
        onPluginCompatibleFallback = onPluginCompatibleFallback,
        diagnosticLogger = pluginDiagnosticLogger,
    )

    var onOutputBackendConfigChanged: (() -> Unit)?
        get() = audioOutputFallbackCoordinator.onOutputBackendConfigChanged
        set(value) {
            audioOutputFallbackCoordinator.onOutputBackendConfigChanged = value
        }

    private val queueRestoreCoordinator: QueueRestoreCoordinator = QueueRestoreCoordinator(
        host = engineHost,
        ioScope = ioScope,
        persistenceRepository = persistenceRepository,
        queuePersistenceErrorLogger = queuePersistenceErrorLogger,
        serverRepository = serverRepository,
        offlineDownloadManager = offlineDownloadManager,
        mediaMetadataMapper = mediaMetadataMapper,
        podcastResumeTracker = podcastResumeTracker,
        nextTrackPreloader = nextTrackPreloader,
        mediaItemFactory = mediaItemFactory,
        qualityAwareMediaItemFactory = qualityAwareMediaItemFactory,
        onSourceSwitched = onSourceSwitched,
        elapsedRealtimeMsProvider = elapsedRealtimeMsProvider,
        currentEffectivePositionMs = audioOutputFallbackCoordinator::currentEffectivePositionMs,
        resolveDurationMs = audioOutputFallbackCoordinator::resolveDurationMs,
        cancelAutoplayFetch = { autoplayQueueFeeder.cancel() },
        onLocalQueuePersisted = { serverId -> remotePlayQueueSyncCoordinator.onLocalQueueMutated(serverId) },
    )

    private val remotePlayQueueSyncCoordinator: RemotePlayQueueSyncCoordinator = RemotePlayQueueSyncCoordinator(
        ioScope = ioScope,
        sourceRegistry = sourceRegistry,
        persistenceRepository = persistenceRepository,
        capabilitiesProvider = { serverId -> sourceRegistry?.capabilitiesFor(serverId) },
        isOfflineModeProvider = { currentSettings.offlineMode },
        hasNetworkProvider = { hasNetwork },
        isLocalPlayingProvider = { _uiState.value.isPlaying },
        currentSnapshotProvider = { queueManager.currentSnapshot },
        currentPositionMsProvider = { currentInterpolatedPositionMs() },
        activeServerIdProvider = { activeServerId },
        localQueueUpdatedAtProvider = localQueueUpdatedAtProvider ?: { 0L },
        onAdoptRemoteQueue = { prompt, autoPlay ->
            mainScope.launch {
                adoptRemotePlayQueueOnMain(prompt = prompt, autoPlay = autoPlay)
            }
        },
    )

    val remotePlayQueuePrompt: StateFlow<RemotePlayQueuePrompt?>
        get() = remotePlayQueueSyncCoordinator.remotePlayQueuePrompt

    val isSyncingRemotePlayQueue: StateFlow<Boolean>
        get() = remotePlayQueueSyncCoordinator.isSyncingRemotePlayQueue

    private val autoplayQueueFeeder: AutoplayQueueFeeder = AutoplayQueueFeeder(
        host = engineHost,
        autoplayRadioController = autoplayRadioController,
        queueRestoreCoordinator = queueRestoreCoordinator,
        nextTrackPreloader = nextTrackPreloader,
        streamCacheController = streamCacheController,
    )

    private val crossfadeAndTicker: PlaybackCrossfadeAndTicker = PlaybackCrossfadeAndTicker(
        host = engineHost,
        uiState = _uiState,
        networkStreamPolicy = networkStreamPolicy,
        sleepTimerController = sleepTimerController,
        audioEffectsManager = audioEffectsManager,
        queueRestoreCoordinator = queueRestoreCoordinator,
        audioOutputFallbackCoordinator = audioOutputFallbackCoordinator,
        autoplayQueueFeeder = autoplayQueueFeeder,
        elapsedRealtimeNanosProvider = elapsedRealtimeNanosProvider,
        elapsedRealtimeMsProvider = elapsedRealtimeMsProvider,
        isOplusNativeLyricsPlatform = isOplusNativeLyricsPlatform,
        detachOutgoingPlayer = { oldExo ->
            oldExo.removeListener(playerListener)
            oldExo.removeAnalyticsListener(audioOutputFallbackCoordinator.preloadErrorListener)
            audioAnalytics?.onTelemetryChanged = null
        },
        bindPromotedPrimary = { normalizedPromoted ->
            primaryChain = normalizedPromoted
            player = normalizedPromoted.player
            onPlaybackLooperChanged?.invoke(normalizedPromoted.player.playbackLooper)
            playPauseFadeController.onPrimaryPlayerPromoted(normalizedPromoted.player)
            updateCachedPlayerVolume(normalizedPromoted.player.volume)
            audioAnalytics = normalizedPromoted.audioAnalytics
            audioAnalytics?.onTelemetryChanged = { refreshUiState() }
            decoderRetry = normalizedPromoted.decoderRetry
            syncPluginSandboxKeepAlive()
        },
        runPromotionPlaylistMutation = { promotedExo, mutation ->
            isInternalMutation = true
            try {
                mutation()
            } finally {
                isInternalMutation = false
                scrobblePlaybackSync.syncPlayback(promotedExo, rebasePosition = true)
            }
        },
        finalizePromotedPlayer = { oldChain, normalizedPromoted ->
            normalizedPromoted.player.addListener(playerListener)
            normalizedPromoted.player.addAnalyticsListener(audioOutputFallbackCoordinator.preloadErrorListener)
            onPrimaryPlayerPromotedCallback?.invoke(oldChain, normalizedPromoted)
        },
    )

    fun currentInterpolatedPositionMs(): Long = crossfadeAndTicker.currentInterpolatedPositionMs()

    internal fun releaseForTesting() {
        autoplayQueueFeeder.cancelNextTrackPreload(clearPrefetch = true)
        mainScope.cancel()
        ioScope.cancel()
    }

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            player?.let { playPauseFadeController.onIsPlayingChanged(it, isPlaying) }
            if (!isPlaying) {
                effects.onPlaybackInterrupted()
                settlePlaybackInterruption()
            }
            val effectivePlaying = playPauseFadeController.isEffectivelyPlaying(player)
            statusBarLyricsBridge.onPlaybackStateChanged(effectivePlaying)
            lyricsMetadataPublisher.syncLockscreenLyricsScheduler()
            syncPluginSandboxKeepAlive()
            refreshUiState()
            if (effectivePlaying) {
                crossfadeAndTicker.start()
            } else {
                crossfadeAndTicker.stop()
                if (!isPlaying) {
                    queueRestoreCoordinator.flushPositionAsync()
                    queueRestoreCoordinator.flushPodcastPauseOrStop(clearTracking = false)
                }
            }
            remotePlayQueueSyncCoordinator.onPlaybackStateChanged(effectivePlaying)
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            player?.let { playPauseFadeController.onPlayWhenReadyChanged(it, playWhenReady, reason) }
            if (!playWhenReady) {
                if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS) usbCoordinator.onAudioFocusLost()
                settlePlaybackInterruption()
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_ENDED && !isInternalMutation) {
                val sleepTimerStopsAtTrackEnd =
                    sleepTimerController.state.value.mode == SleepTimerMode.END_OF_CURRENT_TRACK
                val nextCrossfadeId = effects.activeCrossfadeTransition?.nextId
                if (!sleepTimerStopsAtTrackEnd && nextCrossfadeId != null) {
                    if (crossfadeAndTicker.tryPromoteActiveCrossfade(
                            targetQueueItemId = nextCrossfadeId,
                            outgoingPositionMs = null,
                            hasExplicitOutgoingPosition = false,
                            userSkip = false,
                            allowStandbyAtZero = false,
                        )
                    ) {
                        return
                    }
                }
            }
            if (playbackState == Player.STATE_IDLE || playbackState == Player.STATE_ENDED) {
                crossfadeAndTicker.stop()
                effects.onPlaybackInterrupted()
                usbCoordinator.onPlaybackStoppedOrDetached()
            }
            if (playbackState == Player.STATE_IDLE) audioAnalytics?.clear()
            if (!isInternalMutation && (playbackState == Player.STATE_IDLE || playbackState == Player.STATE_ENDED)) {
                scrobblePlaybackSync.onPlayerStoppedOrEnded(player, endedNaturally = playbackState == Player.STATE_ENDED)
            }
            if (playbackState == Player.STATE_ENDED) {
                sleepTimerController.onCurrentTrackEnded()
                queueRestoreCoordinator.flushPositionAsync()
                queueRestoreCoordinator.flushPodcastPauseOrStop(clearTracking = false, endedNaturally = true)
            } else if (playbackState == Player.STATE_IDLE && !isInternalMutation) {
                queueRestoreCoordinator.flushPodcastPauseOrStop(clearTracking = false)
            }
            if (playbackState == Player.STATE_READY) {
                player?.currentTracks?.let(audioOutputFallbackCoordinator::evaluateUnsupportedAudioTracks)
                lyricsMetadataPublisher.syncExternalLyricsForCurrentTrack()
            }
            player?.let { playPauseFadeController.onPlaybackStateChanged(it, playbackState) }
            syncPluginSandboxKeepAlive()
            refreshUiState()
        }

        override fun onAudioSessionIdChanged(audioSessionId: Int) = effects.onAudioSessionIdChanged(audioSessionId)

        override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
            effects.onPlaybackParametersChanged(playbackParameters)
            lyricsMetadataPublisher.syncLockscreenLyricsScheduler()
            refreshUiState()
        }

        override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
            if (!isInternalMutation) {
                val oldId = oldPosition.mediaItem?.mediaId
                val newId = newPosition.mediaItem?.mediaId
                val currentQueueId = queueManager.currentSnapshot.currentItem?.queueItemId
                val sleepTimerStopsAtTrackEnd =
                    sleepTimerController.state.value.mode == SleepTimerMode.END_OF_CURRENT_TRACK
                if (newId != null && newId != oldId && oldId != null && oldId == currentQueueId) {
                    val isAutoTransition = reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION &&
                        !sleepTimerStopsAtTrackEnd
                    val isExternalNextSeek = reason == Player.DISCONTINUITY_REASON_SEEK &&
                        newPosition.positionMs <= EXTERNAL_NEXT_SEEK_MAX_START_POSITION_MS
                    if (isAutoTransition || isExternalNextSeek) {
                        if (crossfadeAndTicker.tryPromoteActiveCrossfade(
                                targetQueueItemId = newId,
                                outgoingPositionMs = oldPosition.positionMs.coerceAtLeast(0L),
                                hasExplicitOutgoingPosition = true,
                                userSkip = isExternalNextSeek,
                                allowStandbyAtZero = isExternalNextSeek,
                            )
                        ) {
                            return
                        }
                    }
                }
            }
            val shouldSnapClock = reason == Player.DISCONTINUITY_REASON_SEEK ||
                reason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT ||
                reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION
            if (shouldSnapClock) {
                if (!isInternalMutation) {
                    effects.cancelCrossfade()
                    if (reason == Player.DISCONTINUITY_REASON_SEEK) {
                        effects.resetCrossfadeAttempt()
                        effects.resetOutroStatsTap()
                    }
                }
                lyricsMetadataPublisher.syncLockscreenLyricsScheduler()
                refreshUiState(forceSnapClock = true)
            }
            if (!isInternalMutation) {
                scrobblePlaybackSync.onPositionDiscontinuity(oldPosition, newPosition, reason)
            }
        }

        override fun onEvents(player: Player, events: Player.Events) {
            if (player !== this@PlaybackEngine.player) return
            // Reconcile after discontinuity and transition callbacks have handled the outgoing item.
            if (!isInternalMutation) {
                scrobblePlaybackSync.syncPlayback(player)
                if (events.contains(Player.EVENT_TIMELINE_CHANGED)) refreshUiState()
                if (events.containsAny(
                        Player.EVENT_TIMELINE_CHANGED,
                        Player.EVENT_POSITION_DISCONTINUITY,
                        Player.EVENT_MEDIA_ITEM_TRANSITION,
                        Player.EVENT_PLAYBACK_PARAMETERS_CHANGED,
                        Player.EVENT_REPEAT_MODE_CHANGED,
                    )
                ) crossfadeAndTicker.wake()
            }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            if (isInternalMutation) return
            playPauseFadeController.onMediaItemTransition(player, reason)
            queueRestoreCoordinator.handleMediaItemTransition(
                mediaItem = mediaItem,
                reason = reason,
                onAutoTrackEnded = sleepTimerController::onCurrentTrackEnded,
            )
        }

        override fun onRepeatModeChanged(repeatMode: Int) {
            if (isInternalMutation) return
            effects.cancelCrossfade()
            val mapped = repeatMode.toDomainRepeatMode()
            if (queueManager.currentSnapshot.repeatMode != mapped) {
                val updated = queueManager.setRepeatMode(mapped)
                notifySessionCustomLayout(updated)
                queueRestoreCoordinator.persistSnapshotAsync(updated)
                refreshUiState()
            }
        }

        override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) {
            val exo = player ?: return
            when (playbackSuppressionReason) {
                Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS -> {
                    wasSuppressedByTransientFocusLoss = true
                }
                Player.PLAYBACK_SUPPRESSION_REASON_NONE -> {
                    if (wasSuppressedByTransientFocusLoss && exo.playWhenReady) {
                        wasSuppressedByTransientFocusLoss = false
                        effects.onFocusRecovered()
                    }
                }
            }
        }

        override fun onVolumeChanged(volume: Float) = updateCachedPlayerVolume(volume)

        override fun onTracksChanged(tracks: Tracks) = audioOutputFallbackCoordinator.onTracksChanged(tracks)

        override fun onPlayerError(error: PlaybackException) {
            scrobblePlaybackSync.onPlayerError(player); playPauseFadeController.abortImmediate(player, "player_error")
            audioOutputFallbackCoordinator.handlePlayerError(error)
        }
    }

    init {
        mainScope.launch {
            settingsRepository.settings.collectLatest { emitted ->
                val previous = currentSettings
                val hasAppliedInitialSettings = initialSettingsApplied.isCompleted
                val updated = if (hasAppliedInitialSettings && completedSpeedMutationSeq.get() < latestSpeedMutationSeq) {
                    emitted.copy(
                        playbackSpeed = previous.playbackSpeed,
                        perPodcastPlaybackSpeeds = previous.perPodcastPlaybackSpeeds,
                    )
                } else {
                    emitted
                }
                currentSettings = updated
                val snapshot = queueManager.currentSnapshot
                if (updated.offlineMode) autoplayQueueFeeder.cancel()
                effects.updateSettings(updated, snapshot)
                playPauseFadeController.onSettingsUpdated(updated, player)
                crossfadeAndTicker.wake()
                if (updated.offlineMode != previous.offlineMode) {
                    effects.cancelCrossfade()
                    if (!updated.offlineMode) autoplayQueueFeeder.maybeFetchAutoplayTracks(snapshot)
                }
                statusBarLyricsBridge.setEnabled(updated.statusBarLyricsEnabled)
                if (updated.statusBarLyricsEnabled != previous.statusBarLyricsEnabled ||
                    updated.lockscreenLyricsEnabled != previous.lockscreenLyricsEnabled ||
                    updated.offlineMode != previous.offlineMode
                ) {
                    lyricsMetadataPublisher.syncExternalLyricsForCurrentTrack()
                    lyricsMetadataPublisher.syncLockscreenLyricsScheduler()
                }
                ioCoordinator.syncStreamCacheQuotaFromSettings(updated.cacheSizeLimitMb)
                ioCoordinator.syncEncryptedSegmentCacheQuotaFromSettings(updated.encryptedSegmentCacheQuotaMb)
                audioOutputFallbackCoordinator.onSettingsUpdated(
                    previous = previous,
                    updated = updated,
                    hasAppliedInitialSettings = hasAppliedInitialSettings,
                    snapshot = snapshot,
                )
                usbCoordinator.onSettingsUpdated(previous, updated)
                refreshUiState()
                initialSettingsApplied.complete(Unit)
            }
        }
        mainScope.launch { usbCoordinator.snapshot.collectLatest { playPauseFadeController.onSettingsUpdated(currentSettings, player); refreshUiState() } }

        pluginAuthRevision?.let { revisionFlow ->
            mainScope.launch {
                revisionFlow.drop(1).collectLatest { invalidatePluginPlaybackAfterAuthChange() }
            }
        }

        mainScope.launch {
            PlaybackOutputRoutes.activeCategory.collectLatest { category ->
                if (category != null) audioOutputFallbackCoordinator.onDeviceCategoryChanged(category)
            }
        }

        mainScope.launch {
            sleepTimerController.state.collectLatest { timerState ->
                if (effects.onSleepTimerChanged(timerState)) crossfadeAndTicker.wake()
                _uiState.update { it.copy(sleepTimerState = timerState) }
            }
        }
        mainScope.launch {
            audioEffectsManager.state.collectLatest { eq ->
                effects.onEqualizerStateChanged(eq)
                crossfadeAndTicker.wake()
                _uiState.update { it.copy(eqState = eq) }
            }
        }
        mainScope.launch { networkStreamPolicy.isMetered.collectLatest { refreshUiState() } }
        mainScope.launch {
            networkStreamPolicy.hasNetwork.collectLatest { available ->
                val changed = hasNetwork != available
                hasNetwork = available
                if (changed) {
                    if (currentSettings.statusBarLyricsEnabled || currentSettings.lockscreenLyricsEnabled) {
                        lyricsMetadataPublisher.syncExternalLyricsForCurrentTrack()
                    }
                    autoplayQueueFeeder.syncNextTrackPreload()
                }
            }
        }
        mainScope.launch {
            networkStreamPolicy.networkEpoch.drop(1).collectLatest {
                onNetworkSwitched?.invoke()
                audioOutputFallbackCoordinator.onNetworkSwitched()
            }
        }
        mainScope.launch {
            serverRepository.servers.collectLatest { servers -> serversById = servers.associateBy { it.id } }
        }
        mainScope.launch {
            serverRepository.activeServer.collectLatest { server ->
                queueRestoreCoordinator.onActiveServerChanged(server?.id)
                remotePlayQueueSyncCoordinator.onServerActivated(server?.id)
            }
        }
    }

    fun attachServicePlayer(
        primary: PlayerAudioChain,
        audioAnalytics: PlaybackAudioAnalytics?,
        decoderRetry: AudioDecoderRetryState,
        secondaryPlayerFactory: () -> PlayerAudioChain,
        onSecondaryPlayerReleased: () -> Unit = {},
        onPrimaryPlayerPromoted: (oldPrimary: PlayerAudioChain, newPrimary: PlayerAudioChain) -> Unit = { old, _ ->
            old.player.release()
        },
        isScreenInteractive: () -> Boolean = { true },
        onSessionLayoutChanged: (isStarred: Boolean, repeatMode: RepeatMode) -> Unit,
    ) {
        attachJob?.cancel()
        attachJob = mainScope.launch {
            initialSettingsApplied.await()
            val generation = ++attachGeneration
            scrobblePlaybackSync.onPlayerStoppedOrEnded(player)
            autoplayQueueFeeder.cancelNextTrackPreload()
            crossfadeAndTicker.stop()
            autoplayQueueFeeder.cancel()
            player?.removeListener(playerListener)
            player?.removeAnalyticsListener(audioOutputFallbackCoordinator.preloadErrorListener)
            this@PlaybackEngine.audioAnalytics?.onTelemetryChanged = null
            val normalizedPrimary = primary.copy(audioAnalytics = audioAnalytics ?: primary.audioAnalytics, decoderRetry = primary.decoderRetry ?: decoderRetry)
            val exoPlayer = normalizedPrimary.player
            primaryChain = normalizedPrimary
            player = exoPlayer
            onPlaybackLooperChanged?.invoke(exoPlayer.playbackLooper)
            updateCachedPlayerVolume(exoPlayer.volume)
            onPrimaryPlayerPromotedCallback = onPrimaryPlayerPromoted
            this@PlaybackEngine.audioAnalytics = normalizedPrimary.audioAnalytics
            normalizedPrimary.audioAnalytics?.onTelemetryChanged = { refreshUiState() }
            this@PlaybackEngine.decoderRetry = normalizedPrimary.decoderRetry
            sessionLayoutUpdater = onSessionLayoutChanged
            crossfadeAndTicker.setScreenInteractiveProvider(isScreenInteractive)
            val attachedSnapshot = queueManager.currentSnapshot
            effects.attach(normalizedPrimary, secondaryPlayerFactory, attachedSnapshot, onSecondaryPlayerReleased)
            val attachedPodcastKey = resolvePodcastSpeedKey(attachedSnapshot.currentItem?.song)
            if (attachedPodcastKey != activePodcastSpeedKey) {
                activePodcastSpeedKey = attachedPodcastKey
                podcastSpeedScopeGeneration++
                pendingPriorGlobalSpeed = null
            }
            exoPlayer.addListener(playerListener)
            exoPlayer.addAnalyticsListener(audioOutputFallbackCoordinator.preloadErrorListener)
            exoPlayer.repeatMode = queueManager.currentSnapshot.repeatMode.toMedia3RepeatMode()

            sleepTimerController.bindPlayerCallbacks(
                setPlayerVolume = { volume -> mainScope.launch { if (attachGeneration == generation && player != null) { effects.setSleepTimerVolume(volume); updateCachedPlayerVolume(player?.volume ?: volume) } } },
                pausePlayback = { mainScope.launch { if (attachGeneration == generation) { playPauseFadeController.abortImmediate(player, "sleep_timer"); player?.pause() } } },
            )

            var appliedAction = false
            while (pendingServiceActions.isNotEmpty()) {
                if (pendingServiceActions.removeFirst().invoke()) appliedAction = true
            }
            queueRestoreCoordinator.reconcileAfterServiceAttach(appliedAction, exoPlayer)

            notifySessionCustomLayout(queueManager.currentSnapshot)
            syncPluginSandboxKeepAlive()
            refreshUiState()
            if (exoPlayer.isPlaying) crossfadeAndTicker.start()
        }
    }

    @MainThread
    fun detachServicePlayer() {
        attachJob?.cancel()
        attachJob = null
        attachGeneration++
        scrobblePlaybackSync.onPlayerStoppedOrEnded(player)
        queueRestoreCoordinator.flushPositionAsync()
        queueRestoreCoordinator.flushPodcastPauseOrStop(clearTracking = false)
        remotePlayQueueSyncCoordinator.onAppBackgrounded()
        autoplayQueueFeeder.cancelNextTrackPreload(clearPrefetch = true)
        crossfadeAndTicker.stop()
        seekController.cancelPendingSeek()
        lyricsMetadataPublisher.resetAll()
        autoplayQueueFeeder.cancel()
        sleepTimerController.unbindPlayerCallbacks()
        playPauseFadeController.detach()
        effects.detach()
        usbCoordinator.onPlaybackStoppedOrDetached()
        statusBarLyricsBridge.onPlaybackStateChanged(false)
        player?.removeListener(playerListener)
        player?.removeAnalyticsListener(audioOutputFallbackCoordinator.preloadErrorListener)
        audioAnalytics?.onTelemetryChanged = null
        audioAnalytics = null
        decoderRetry = null
        audioOutputFallbackCoordinator.onServicePlayerDetached()
        onPlaybackLooperChanged?.invoke(null)
        primaryChain = null
        player = null
        cachedPlayerVolume = 1f
        onPrimaryPlayerPromotedCallback = null
        crossfadeAndTicker.resetScreenInteractiveProvider()
        sessionLayoutUpdater = null
        syncPluginSandboxKeepAlive()
        refreshUiState(forceSnapClock = true)
    }

    @MainThread
    fun onScreenInteractiveChanged() = crossfadeAndTicker.wake()

    @MainThread
    fun setDeviceLockScreenState(isInteractive: Boolean, isKeyguardLocked: Boolean) {
        val changed = lyricsMetadataPublisher.updateDeviceLockScreenState(isInteractive, isKeyguardLocked)
        crossfadeAndTicker.wake()
        if (changed) lyricsMetadataPublisher.syncLockscreenLyricsScheduler()
    }

    fun onUiConnectedChanged(connected: Boolean) {
        _uiState.update { it.copy(isConnected = connected) }
        mainScope.launch {
            crossfadeAndTicker.wake()
            if (connected) {
                queueRestoreCoordinator.reconcileOnUiConnected()
                refreshUiState()
            } else {
                queueRestoreCoordinator.flushPositionAsync()
            }
        }
    }

    fun playSongs(
        songs: List<Song>,
        startIndex: Int = 0,
        sourceContext: QueueSourceContext? = null,
        shuffle: Boolean = false,
        isCurrent: () -> Boolean = { true },
        initialPositionMs: Long = 0L,
    ) {
        runQueueMutationWithPlayer(isCurrent) {
            scrobblePlaybackSync.onQueueReplaced(player); queueRestoreCoordinator.flushPodcastPauseOrStop(clearTracking = false)
            effects.cancelCrossfade()
            val snapshot = queueManager.setQueue(
                songs = songs,
                startIndex = startIndex,
                sourceContext = sourceContext,
                shuffle = shuffle,
                initialPositionMs = initialPositionMs,
            )
            seekController.onTrackChanged(snapshot.currentItem?.queueItemId)
            prepareFadeInAndLoadSnapshot(snapshot = snapshot, autoPlay = true, prepareImmediately = true)
            onActiveTrackBecameCurrent(snapshot, recordHistory = true)
            queueRestoreCoordinator.persistSnapshotAsync(snapshot)
            refreshUiState()
        }
    }

    fun playAlbum(
        album: Album,
        songs: List<Song>,
        startIndex: Int = 0,
        shuffle: Boolean = false,
    ) = playSongs(
        songs = songs,
        startIndex = startIndex,
        sourceContext = QueueSourceContext(title = album.title, type = QueueSourceType.ALBUM, sourceId = album.id),
        shuffle = shuffle,
    )

    fun playPodcastEpisodes(
        podcast: Podcast,
        episodes: List<Song>,
        startIndex: Int = 0,
        initialPositionMs: Long = 0L,
    ) = playSongs(
        songs = episodes,
        startIndex = startIndex,
        sourceContext = QueueSourceContext(title = podcast.title, type = QueueSourceType.PODCAST, sourceId = podcast.id),
        shuffle = false,
        initialPositionMs = initialPositionMs,
    )

    /**
     * Atomically replaces the entire playback queue with only [song], disables Autoplay so
     * playback stops once this song finishes, persists the updated queue state, and starts playback.
     */
    fun playSingleSongOnly(song: Song) {
        runQueueMutationWithPlayer {
            scrobblePlaybackSync.onQueueReplaced(player); queueRestoreCoordinator.flushPodcastPauseOrStop(clearTracking = false)
            effects.cancelCrossfade()
            autoplayQueueFeeder.cancel()
            queueManager.setAutoplayEnabled(false)
            val snapshot = queueManager.setQueue(
                songs = listOf(song),
                startIndex = 0,
                sourceContext = null,
                shuffle = false,
            )
            seekController.onTrackChanged(snapshot.currentItem?.queueItemId)
            prepareFadeInAndLoadSnapshot(snapshot = snapshot, autoPlay = true, prepareImmediately = true)
            onActiveTrackBecameCurrent(snapshot, recordHistory = true)
            queueRestoreCoordinator.persistSnapshotAsync(snapshot)
            refreshUiState()
        }
    }

    fun playNext(songs: List<Song>, isCurrent: () -> Boolean = { true }) =
        enqueueSongs(songs, isCurrent) { queueManager.playNext(songs) }

    fun playLater(songs: List<Song>, isCurrent: () -> Boolean = { true }) =
        enqueueSongs(songs, isCurrent) { queueManager.playLater(songs) }

    fun appendContinuationSongs(
        expectedCurrentQueueItemId: String,
        songs: List<Song>,
        sourceContextUpdate: QueueSourceContext? = null,
        isCurrent: () -> Boolean = { true },
    ) {
        if (songs.isEmpty()) return
        runQueueMutationWithPlayer(isCurrent) {
            val before = queueManager.currentSnapshot
            val snapshot = queueManager.appendContinuationSongs(expectedCurrentQueueItemId, songs, sourceContextUpdate)
            if (snapshot === before) return@runQueueMutationWithPlayer
            queueRestoreCoordinator.syncMediaItemsWithPlayer(snapshot)
            if (before.sourceContext == null && snapshot.sourceContext != null) effects.applyReplayGain(snapshot)
            autoplayQueueFeeder.maybeFetchAutoplayTracks(snapshot)
            queueRestoreCoordinator.persistSnapshotAsync(snapshot)
            refreshUiState()
        }
    }

    private inline fun enqueueSongs(
        songs: List<Song>,
        crossinline isCurrent: () -> Boolean,
        crossinline mutateQueue: () -> PlaybackQueueSnapshot,
    ) {
        if (songs.isEmpty()) return
        runQueueMutationWithPlayer(isCurrent) {
            val wasEmpty = queueManager.currentSnapshot.items.isEmpty()
            val snapshot = mutateQueue()
            if (wasEmpty) {
                playPauseFadeController.abortImmediate(player, "enqueue_songs")
                seekController.onTrackChanged(snapshot.currentItem?.queueItemId)
                queueRestoreCoordinator.loadSnapshotIntoPlayer(snapshot = snapshot, autoPlay = true, prepareImmediately = true)
                onActiveTrackBecameCurrent(snapshot, recordHistory = true)
            } else {
                queueRestoreCoordinator.syncMediaItemsWithPlayer(snapshot)
                autoplayQueueFeeder.maybeFetchAutoplayTracks(snapshot)
            }
            queueRestoreCoordinator.persistSnapshotAsync(snapshot)
            refreshUiState()
        }
    }

    fun removeQueueItem(queueItemId: String) {
        runQueueMutationWithPlayer {
            val before = queueManager.currentSnapshot
            val removeIdx = before.items.indexOfFirst { it.queueItemId == queueItemId }
            if (removeIdx < 0) return@runQueueMutationWithPlayer
            if (before.currentItem?.queueItemId == queueItemId) queueRestoreCoordinator.flushPodcastPauseOrStop(clearTracking = false)

            val snapshot = queueManager.removeItem(queueItemId)
            queueRestoreCoordinator.syncMediaItemsWithPlayer(snapshot)
            if (before.currentItem?.queueItemId != snapshot.currentItem?.queueItemId) {
                playPauseFadeController.abortImmediate(player, "remove_current_item")
                onActiveTrackBecameCurrent(snapshot, recordHistory = true)
            } else {
                autoplayQueueFeeder.maybeFetchAutoplayTracks(snapshot)
            }
            queueRestoreCoordinator.persistSnapshotAsync(snapshot)
            refreshUiState()
        }
    }

    fun moveQueueItem(fromIndex: Int, toIndex: Int) {
        runQueueMutationWithPlayer {
            val before = queueManager.currentSnapshot
            val snapshot = queueManager.moveItem(fromIndex, toIndex)
            if (snapshot === before) return@runQueueMutationWithPlayer

            queueRestoreCoordinator.syncMediaItemsWithPlayer(snapshot)
            queueRestoreCoordinator.persistSnapshotAsync(snapshot)
            refreshUiState()
        }
    }

    fun skipToQueueIndex(index: Int, userSkip: Boolean = true) {
        runQueueMutationWithPlayer {
            queueRestoreCoordinator.performSkipToQueueIndex(index = index, userSkip = userSkip)
        }
    }

    fun togglePlayPause() = runWithPlayer {
        val exo = player ?: return@runWithPlayer
        if (playPauseFadeController.shouldToggleToPause(exo)) playPauseFadeController.requestPause(exo)
        else playPauseFadeController.requestPlay(exo) { queueRestoreCoordinator.playInternal(exo) }
    }
    fun play() = runWithPlayer { val exo = player ?: return@runWithPlayer; playPauseFadeController.requestPlay(exo) { queueRestoreCoordinator.playInternal(exo) } }
    fun pause() = runWithPlayer { player?.let(playPauseFadeController::requestPause) }
    fun stopAndClearQueue() { mainScope.launch { stopAndClearQueueOnMain() } }

    private fun stopAndClearQueueOnMain() {
        queueRestoreCoordinator.flushPodcastPauseOrStop(clearTracking = true)
        scrobblePlaybackSync.onQueueCleared(player)
        autoplayQueueFeeder.cancelNextTrackPreload(clearPrefetch = true)
        playPauseFadeController.abortImmediate(player, "stop_clear")
        effects.onPlaybackInterrupted()
        usbCoordinator.onPlaybackStoppedOrDetached()
        crossfadeAndTicker.stop()
        lyricsMetadataPublisher.resetAll()
        autoplayQueueFeeder.cancel()
        pendingServiceActions.clear()
        lastRecordedHistoryItemId = null
        queueRestoreCoordinator.markUserQueueMutation()

        val exo = player
        audioAnalytics?.clear()
        if (exo != null) {
            withInternalMutation {
                exo.playWhenReady = false
                exo.pause()
                exo.stop()
                exo.clearMediaItems()
            }
        }

        val cleared = queueManager.clear()
        decoderRetry?.onCurrentItem(null)
        audioOutputFallbackCoordinator.onActiveTrackChanged(null)
        seekController.onTrackChanged(null)
        _uiState.update { it.copy(errorMessage = null, errorPluginCode = null) }
        effects.applyReplayGain(cleared)
        syncActiveTrackSpeed(cleared)
        statusBarLyricsBridge.onPlaybackStateChanged(false)
        statusBarLyricsBridge.onTrackChanged(null, null)
        syncPluginSandboxKeepAlive()
        notifySessionCustomLayout(cleared)
        refreshUiState(forceSnapClock = true)
    }

    fun seekTo(positionMs: Long) = audioOutputFallbackCoordinator.seekTo(positionMs, coalesceRemote = true)

    fun seekBy(deltaMs: Long) = audioOutputFallbackCoordinator.seekBy(deltaMs)

    fun skipToNext() {
        runWithPlayer {
            val snapshot = queueManager.currentSnapshot
            if (snapshot.items.isEmpty() || snapshot.currentIndex < 0) return@runWithPlayer
            val nextIndex = snapshot.currentIndex + 1
            when {
                nextIndex in snapshot.items.indices -> skipToQueueIndex(nextIndex)
                snapshot.repeatMode == RepeatMode.ALL -> skipToQueueIndex(0)
                else -> Unit
            }
        }
    }

    fun skipToPrevious() {
        runWithPlayer {
            val exo = player ?: return@runWithPlayer
            val snapshot = queueManager.currentSnapshot
            if (snapshot.items.isEmpty() || snapshot.currentIndex < 0) return@runWithPlayer

            val effectivePos = audioOutputFallbackCoordinator.currentEffectivePositionMs(exo, snapshot.currentItem?.song)
            if (effectivePos > PREVIOUS_RESTART_THRESHOLD_MS) {
                seekTo(0L)
                return@runWithPlayer
            }

            val prevIndex = snapshot.currentIndex - 1
            when {
                prevIndex >= 0 -> skipToQueueIndex(prevIndex, userSkip = false)
                snapshot.repeatMode == RepeatMode.ALL -> skipToQueueIndex(snapshot.items.lastIndex, userSkip = false)
                else -> seekTo(0L)
            }
        }
    }

    fun toggleShuffle() {
        runWithPlayer {
            val snapshot = queueManager.toggleShuffle()
            queueRestoreCoordinator.syncMediaItemsWithPlayer(snapshot)
            effects.applyReplayGain(snapshot)
            queueRestoreCoordinator.persistSnapshotAsync(snapshot)
            refreshUiState()
        }
    }

    fun cycleRepeatMode() {
        runWithPlayer {
            effects.cancelCrossfade()
            val snapshot = queueManager.cycleRepeatMode()
            withInternalMutation {
                player?.repeatMode = snapshot.repeatMode.toMedia3RepeatMode()
            }
            notifySessionCustomLayout(snapshot)
            queueRestoreCoordinator.persistSnapshotAsync(snapshot)
            autoplayQueueFeeder.maybeFetchAutoplayTracks(snapshot)
            refreshUiState()
        }
    }

    fun toggleAutoplay() {
        runWithPlayer {
            val snapshot = queueManager.toggleAutoplay()
            if (!snapshot.isAutoplayEnabled) {
                autoplayQueueFeeder.cancel()
                queueRestoreCoordinator.syncMediaItemsWithPlayer(snapshot)
            } else {
                autoplayQueueFeeder.maybeFetchAutoplayTracks(snapshot)
            }
            queueRestoreCoordinator.persistSnapshotAsync(snapshot)
            refreshUiState()
        }
    }

    fun toggleFavoriteCurrent() {
        val currentSong = queueManager.currentSnapshot.currentItem?.song ?: return
        toggleFavorite(currentSong)
    }

    fun toggleFavorite(song: Song) {
        val newStarred = !song.isStarred
        val now = System.currentTimeMillis()
        val updated = queueManager.updateSongStarred(
            songId = song.id,
            isStarred = newStarred,
            starredAtEpochMs = if (newStarred) now else null,
        )
        notifySessionCustomLayout(updated)
        refreshUiState()

        ioCoordinator.enqueueStarMutation(
            serverId = song.serverId,
            targetType = StarTargetType.SONG,
            targetId = song.id,
            isStarred = newStarred,
        )
    }

    fun toggleFavoriteAlbum(album: Album) {
        ioCoordinator.enqueueStarMutation(album.serverId, StarTargetType.ALBUM, album.id, !album.isStarred)
    }

    fun toggleFavoriteArtist(artist: Artist) {
        ioCoordinator.enqueueStarMutation(artist.serverId, StarTargetType.ARTIST, artist.id, !artist.isStarred)
    }

    fun dismissRemotePlayQueuePrompt() = remotePlayQueueSyncCoordinator.dismissRemotePlayQueuePrompt()
    fun adoptRemotePlayQueue(prompt: RemotePlayQueuePrompt) = remotePlayQueueSyncCoordinator.adoptRemotePlayQueue(prompt, autoPlay = false)
    fun syncRemotePlayQueueNow() = remotePlayQueueSyncCoordinator.syncRemotePlayQueueNow()
    fun setCloudQueueSyncConfig(enabled: Boolean, autoResumeOnPause: Boolean) =
        remotePlayQueueSyncCoordinator.setCloudQueueSyncConfig(enabled, autoResumeOnPause)
    fun onAppBackgrounded() = remotePlayQueueSyncCoordinator.onAppBackgrounded()
    fun onAppForegrounded(serverId: ServerId) = remotePlayQueueSyncCoordinator.onAppForegrounded(serverId)

    @MainThread
    private fun adoptRemotePlayQueueOnMain(prompt: RemotePlayQueuePrompt, autoPlay: Boolean) {
        if (prompt.entries.isEmpty()) return
        if (activeServerId != null && activeServerId != prompt.serverId) return
        queueRestoreCoordinator.markUserQueueMutation()
        queueRestoreCoordinator.flushPodcastPauseOrStop(clearTracking = false)
        effects.cancelCrossfade()
        val safeIndex = prompt.currentIndex.coerceIn(0, prompt.entries.lastIndex)
        val safePositionMs = prompt.positionMs.coerceAtLeast(0L)
        val snapshot = queueManager.setQueue(
            songs = prompt.entries,
            startIndex = safeIndex,
            sourceContext = null,
            shuffle = false,
            initialPositionMs = safePositionMs,
        )
        seekController.onTrackChanged(snapshot.currentItem?.queueItemId)
        effects.applyReplayGain(snapshot)
        syncActiveTrackSpeed(snapshot)
        if (player != null) {
            prepareFadeInAndLoadSnapshot(snapshot = snapshot, autoPlay = autoPlay, prepareImmediately = autoPlay)
            if (autoPlay) {
                onActiveTrackBecameCurrent(snapshot, recordHistory = true)
            } else {
                snapshot.currentItem?.let { currentItem ->
                    lyricsMetadataPublisher.fetchArtworkForCurrentTrack(currentItem)
                    lyricsMetadataPublisher.syncExternalLyricsForCurrentTrack(forceRestart = true)
                }
            }
        }
        queueRestoreCoordinator.persistSnapshotAsync(snapshot, notifyRemoteSync = false)
        notifySessionCustomLayout(snapshot)
        refreshUiState(forceSnapClock = true)
    }

    fun updateSongRating(
        serverId: ServerId,
        songId: String,
        rating: Int?,
    ) {
        val normalizedRating = rating?.takeIf { it in 1..5 }
        queueManager.updateSongRating(
            serverId = serverId,
            songId = songId,
            rating = normalizedRating,
        )
        refreshUiState()
    }

    fun startSleepTimer(minutes: Int) = sleepTimerController.startMinutes(minutes)

    fun startSleepTimerEndOfTrack() = sleepTimerController.startEndOfCurrentTrack()

    fun cancelSleepTimer() = sleepTimerController.cancel()

    fun setPlaybackSpeed(speed: Float) {
        mainScope.launch {
            if (!initialSettingsApplied.isCompleted) {
                initialSettingsApplied.await()
            }
            val sanitized = PlaybackSpeedConfig.sanitizeSpeed(speed)
            val snapshot = queueManager.currentSnapshot
            val currentSong = snapshot.currentItem?.song
            val podcastKey = resolvePodcastSpeedKey(currentSong)
            val previous = currentSettings
            val seq = ++latestSpeedMutationSeq
            val markSettled = {
                completedSpeedMutationSeq.updateAndGet { cur -> maxOf(cur, seq) }
                Unit
            }

            if (podcastKey != null && podcastKey in previous.perPodcastPlaybackSpeeds) {
                pendingPriorGlobalSpeed = null
                val updated = previous.withPodcastPlaybackSpeed(podcastKey, sanitized)
                applyOptimisticSpeedSettings(previous, updated, snapshot)
                ioCoordinator.setPodcastPlaybackSpeed(podcastKey, sanitized, onSettled = markSettled)
            } else {
                if (podcastKey != null) {
                    val currentPending = pendingPriorGlobalSpeed
                    if (currentPending == null ||
                        currentPending.podcastKey != podcastKey ||
                        currentPending.scopeGeneration != podcastSpeedScopeGeneration
                    ) {
                        pendingPriorGlobalSpeed = PendingPriorGlobalSpeed(
                            podcastKey = podcastKey,
                            scopeGeneration = podcastSpeedScopeGeneration,
                            priorGlobalSpeed = previous.playbackSpeed,
                        )
                    }
                } else {
                    pendingPriorGlobalSpeed = null
                }
                val updated = previous.copy(playbackSpeed = sanitized)
                applyOptimisticSpeedSettings(previous, updated, snapshot)
                ioCoordinator.setPlaybackSpeed(sanitized, onSettled = markSettled)
            }
        }
    }

    fun setPodcastOnlyPlaybackSpeedEnabled(enabled: Boolean) {
        mainScope.launch {
            if (!initialSettingsApplied.isCompleted) {
                initialSettingsApplied.await()
            }
            val snapshot = queueManager.currentSnapshot
            val currentSong = snapshot.currentItem?.song
            val podcastKey = resolvePodcastSpeedKey(currentSong) ?: return@launch
            val previous = currentSettings
            val seq = ++latestSpeedMutationSeq
            val markSettled = {
                completedSpeedMutationSeq.updateAndGet { cur -> maxOf(cur, seq) }
                Unit
            }

            if (enabled) {
                val effectiveSpeed = previous.resolvedPlaybackSpeedFor(currentSong)
                val restoredGlobal = pendingPriorGlobalSpeed
                    ?.takeIf {
                        it.podcastKey == podcastKey && it.scopeGeneration == podcastSpeedScopeGeneration
                    }
                    ?.priorGlobalSpeed
                pendingPriorGlobalSpeed = null
                val withOverride = previous.withPodcastPlaybackSpeed(podcastKey, effectiveSpeed)
                val updated = if (restoredGlobal != null) {
                    withOverride.copy(playbackSpeed = restoredGlobal)
                } else {
                    withOverride
                }
                applyOptimisticSpeedSettings(previous, updated, snapshot)
                ioCoordinator.enablePodcastPlaybackSpeed(
                    podcastKey = podcastKey,
                    speed = effectiveSpeed,
                    restoredGlobalSpeed = restoredGlobal,
                    onSettled = markSettled,
                )
            } else {
                pendingPriorGlobalSpeed = null
                val updated = previous.withoutPodcastPlaybackSpeed(podcastKey)
                applyOptimisticSpeedSettings(previous, updated, snapshot)
                ioCoordinator.removePodcastPlaybackSpeed(podcastKey, onSettled = markSettled)
            }
        }
    }

    private fun applyOptimisticSpeedSettings(
        previous: PlaybackSettings,
        updated: PlaybackSettings,
        snapshot: PlaybackQueueSnapshot,
    ) {
        currentSettings = updated
        effects.updateSettings(updated, snapshot)
        crossfadeAndTicker.wake()
        val activeSong = snapshot.currentItem?.song
        audioOutputFallbackCoordinator.onEffectivePlaybackSpeedChanged(
            previousEffectiveSpeed = previous.effectiveSpeedConfigFor(activeSong).sanitizedSpeed,
            updatedEffectiveSpeed = updated.effectiveSpeedConfigFor(activeSong).sanitizedSpeed,
        )
        refreshUiState()
    }

    private fun syncActiveTrackSpeed(snapshot: PlaybackQueueSnapshot) {
        val nextPodcastKey = resolvePodcastSpeedKey(snapshot.currentItem?.song)
        if (nextPodcastKey != activePodcastSpeedKey) {
            activePodcastSpeedKey = nextPodcastKey
            podcastSpeedScopeGeneration++
            pendingPriorGlobalSpeed = null
        }
        val previousEffectiveSpeed = effects.configuredEffectiveSpeed
        val changed = effects.applyPlaybackSpeed(snapshot)
        if (changed) {
            val nextEffectiveSpeed = effects.configuredEffectiveSpeed
            if ((previousEffectiveSpeed == PlaybackSpeedConfig.DEFAULT_SPEED) !=
                (nextEffectiveSpeed == PlaybackSpeedConfig.DEFAULT_SPEED)
            ) {
                audioOutputFallbackCoordinator.onEffectivePlaybackSpeedChanged(
                    previousEffectiveSpeed = previousEffectiveSpeed,
                    updatedEffectiveSpeed = nextEffectiveSpeed,
                )
            }
        }
    }

    fun setLockPitch(lockPitch: Boolean) = ioCoordinator.setLockPitch(lockPitch)
    fun setEqEnabled(enabled: Boolean) = audioEffectsManager.setEnabled(enabled)
    fun selectEqPreset(preset: EqPreset) = audioEffectsManager.selectPreset(preset)
    fun setEqBandLevel(bandIndex: Int, levelMb: Int) = audioEffectsManager.setBandLevel(bandIndex, levelMb)
    fun createSystemEqualizerIntent(packageName: String): Intent = audioEffectsManager.createSystemEqualizerIntent(packageName)
    fun setOfflineMode(enabled: Boolean) = ioCoordinator.setOfflineMode(enabled)
    fun observeDownloads(serverId: ServerId): Flow<ImmutableList<OfflineDownloadRecord>> = offlineDownloadManager.observeDownloads(serverId)
    fun observeDownloadedSongIds(serverId: ServerId): Flow<Set<String>> = offlineDownloadManager.observeCompletedSongIds(serverId)
    fun downloadSong(song: Song, quality: OfflineDownloadQuality? = null) = offlineDownloadManager.enqueueSong(song, quality)
    fun downloadAlbum(album: Album, songs: List<Song>, quality: OfflineDownloadQuality? = null) = offlineDownloadManager.enqueueAlbum(album, songs, quality)
    fun downloadPlaylist(playlist: Playlist, songs: List<Song>, quality: OfflineDownloadQuality? = null) = offlineDownloadManager.enqueuePlaylist(playlist, songs, quality)
    fun pauseDownload(serverId: ServerId, songId: String) = offlineDownloadManager.pause(serverId, songId)
    fun resumeDownload(serverId: ServerId, songId: String) = offlineDownloadManager.resume(serverId, songId)
    fun retryDownload(serverId: ServerId, songId: String) = offlineDownloadManager.retry(serverId, songId)
    fun deleteDownload(serverId: ServerId, songId: String) = offlineDownloadManager.delete(serverId, songId)
    fun deleteAllDownloads(serverId: ServerId) = offlineDownloadManager.deleteAll(serverId)
    fun getStreamCacheUsedBytes(): Long = streamCacheController.getStreamCacheUsedBytes()
    fun getStreamCacheUsageByServer(): Map<ServerId, Long> = streamCacheController.getStreamCacheUsageByServer()
    fun getOfflineDownloadsUsedBytes(): Long = streamCacheController.getOfflineDownloadsUsedBytes()
    fun clearStreamCache() { autoplayQueueFeeder.cancelNextTrackPreload(clearPrefetch = true); ioCoordinator.clearStreamCache() }
    suspend fun clearStreamCacheForServer(serverId: ServerId): Long { autoplayQueueFeeder.cancelNextTrackPreload(clearServerId = serverId); return streamCacheController.clearStreamCacheForServer(serverId) }
    fun updateStreamCacheQuotaMb(limitMb: Int) { if (limitMb <= 0) autoplayQueueFeeder.cancelNextTrackPreload(); ioCoordinator.updateStreamCacheQuotaMb(limitMb) }
    fun getEncryptedSegmentCacheUsedBytes(): Long = encryptedSegmentCacheController?.getUsedBytes() ?: 0L
    fun clearEncryptedSegmentCache() { ioCoordinator.clearEncryptedSegmentCache() }
    suspend fun clearEncryptedSegmentCacheForServer(serverId: ServerId): Long = encryptedSegmentCacheController?.clearServer(serverId) ?: 0L
    fun updateEncryptedSegmentCacheQuotaMb(limitMb: Int) = ioCoordinator.updateEncryptedSegmentCacheQuotaMb(limitMb)
    fun triggerOfflineSync() = syncScheduler.scheduleSync()
    fun setStatusBarLyricsEnabled(enabled: Boolean) { statusBarLyricsBridge.setEnabled(enabled); ioCoordinator.setStatusBarLyricsEnabled(enabled) }
    fun setLockscreenLyricsEnabled(enabled: Boolean) = ioCoordinator.setLockscreenLyricsEnabled(enabled)
    fun updateLiveLyricLine(text: String?) { val song = queueManager.currentSnapshot.currentItem?.song; statusBarLyricsBridge.updateLiveLyricLine(text, song?.title, song?.displayArtist) }
    fun clearError() { _uiState.update { it.copy(errorMessage = null, errorPluginCode = null) } }
    fun retryCurrentPlayback() = runWithPlayer { audioOutputFallbackCoordinator.retryCurrentPlayback(autoPlay = true) }
    fun setDirectBypass(enabled: Boolean) = ioCoordinator.setDirectBypass(enabled)
    fun setOutputBackendPreference(preference: AudioOutputBackendPreference) = ioCoordinator.setOutputBackendPreference(preference)
    fun setDsdOutputMode(mode: DsdOutputMode) = ioCoordinator.setDsdOutputMode(mode)
    fun setUsbExclusiveEnabled(enabled: Boolean) = usbCoordinator.setUsbExclusiveEnabled(enabled, currentSettings)
    fun setPauseOnDirectOutputFailure(enabled: Boolean) = usbCoordinator.setPauseOnDirectOutputFailure(enabled)
    fun selectAndConnectUsbDevice(deviceKey: String?) = usbCoordinator.selectAndConnectDevice(deviceKey, currentSettings)
    fun retryUsbDeviceConnection() = usbCoordinator.retryConnection()
    fun releaseUsbDevice(disableExclusive: Boolean = false) = usbCoordinator.releaseDevice(disableExclusive)
    fun refreshUsbDevices() = usbCoordinator.refreshDevices()
    fun acknowledgeUsbVolumeWarning() = usbCoordinator.acknowledgeVolumeWarning()
    fun updateUsbDevicePreference(preference: UsbDacDevicePreference) = usbCoordinator.updateDevicePreference(preference)
    fun onDopInvalidatedMidStream() = audioOutputFallbackCoordinator.onDopInvalidatedMidStream()
    internal fun onAudioOutputStallFallback(lostBufferedMs: Long, resumePositionMs: Long?) = audioOutputFallbackCoordinator.onAudioOutputStallFallback(lostBufferedMs, resumePositionMs)
    @MainThread internal fun invalidatePluginPlaybackAfterAuthChange() = audioOutputFallbackCoordinator.invalidatePluginPlaybackAfterAuthChange()
    fun setBufferProfile(profile: AudioBufferProfile) = ioCoordinator.setBufferProfile(profile)
    fun setDspSettings(dspSettings: DspSettings) = ioCoordinator.setDspSettings(dspSettings)
    fun setPerDeviceProfilesEnabled(enabled: Boolean) = ioCoordinator.setPerDeviceProfilesEnabled(enabled)
    fun updatePerDeviceProfile(profile: PerDeviceAudioProfile) = ioCoordinator.updatePerDeviceProfile(profile)
    fun setStreamingQualityCeiling(tier: AudioQualityTier) = ioCoordinator.setStreamingQualityCeiling(tier)

    private fun onActiveTrackBecameCurrent(
        snapshot: PlaybackQueueSnapshot,
        recordHistory: Boolean,
    ) {
        autoplayQueueFeeder.cancelNextTrackPreload()
        val currentItem = snapshot.currentItem
        val currentId = currentItem?.queueItemId
        decoderRetry?.onCurrentItem(currentId)
        audioOutputFallbackCoordinator.onActiveTrackChanged(currentId)
        if (seekController.activeQueueItemId != currentId) {
            val previousId = seekController.activeQueueItemId
            seekController.onTrackChanged(currentId)
            effects.resetCrossfadeAttempt()
            effects.resetOutroStatsTap()
            player?.let { queueRestoreCoordinator.restoreFullStream(it, previousId) }
        }
        _uiState.update { it.copy(errorMessage = null, errorPluginCode = null) }
        effects.applyReplayGain(snapshot)
        syncActiveTrackSpeed(snapshot)
        notifySessionCustomLayout(snapshot)

        val song = currentItem?.song
        queueRestoreCoordinator.onPodcastTrackTransition(
            incomingQueueItemId = currentId,
            incomingSong = song,
            incomingPositionMs = snapshot.positionMs,
        )
        statusBarLyricsBridge.onTrackChanged(song?.title, song?.displayArtist)
        lyricsMetadataPublisher.prepareOverlayForTrack(currentId)
        if (song != null) {
            autoplayQueueFeeder.recordPlayedSongIfEligible(song)
            if (recordHistory && lastRecordedHistoryItemId != currentItem.queueItemId) {
                lastRecordedHistoryItemId = currentItem.queueItemId
                ioCoordinator.recordPlayHistory(song = song, durationPlayedMs = 0L)
            }
            lyricsMetadataPublisher.fetchArtworkForCurrentTrack(currentItem)
            lyricsMetadataPublisher.syncExternalLyricsForCurrentTrack()
        } else {
            lyricsMetadataPublisher.onNoActiveTrack()
        }
        syncPluginSandboxKeepAlive()

        autoplayQueueFeeder.maybeFetchAutoplayTracks(snapshot)
    }

    private fun syncPluginSandboxKeepAlive() {
        val keepAlive = pluginSandboxKeepAlive ?: return
        val currentSong = queueManager.currentSnapshot.currentItem?.song
        val active = playPauseFadeController.isEffectivelyPlaying(player) && currentSong?.serverId?.isPluginId == true
        if (active != lastReportedPluginSandboxKeepAlive) {
            lastReportedPluginSandboxKeepAlive = active
            keepAlive.setPluginPlaybackActive(active)
        }
    }

    private fun prepareFadeInAndLoadSnapshot(snapshot: PlaybackQueueSnapshot, autoPlay: Boolean, prepareImmediately: Boolean) {
        val exo = player
        if (autoPlay && exo != null && snapshot.items.isNotEmpty()) playPauseFadeController.prepareFadeInForStart(exo)
        else if (exo != null) playPauseFadeController.abortImmediate(exo, "load_snapshot")
        queueRestoreCoordinator.loadSnapshotIntoPlayer(snapshot = snapshot, autoPlay = autoPlay, prepareImmediately = prepareImmediately)
        if (autoPlay && exo != null) playPauseFadeController.onPlaybackStateChanged(exo, exo.playbackState)
    }

    private fun shouldBypassPlayPauseFade(): Boolean = PlayPauseFadeBypassPolicy.shouldBypass(
        settings = currentSettings,
        sourceCapabilities = queueManager.currentSnapshot.currentItem?.song?.serverId?.let { sourceRegistry?.capabilitiesFor(it) },
        activeDsdDeliveryMode = _uiState.value.audioTelemetry?.dsdDeliveryMode,
    )

    private fun onPlayPauseFadeIntentChanged() {
        val exo = player
        val effectivePlaying = playPauseFadeController.isEffectivelyPlaying(exo)
        statusBarLyricsBridge.onPlaybackStateChanged(effectivePlaying)
        lyricsMetadataPublisher.syncLockscreenLyricsScheduler()
        syncPluginSandboxKeepAlive()
        refreshUiState(forceSnapClock = true)
        if (effectivePlaying && exo?.isPlaying == true) crossfadeAndTicker.start()
        else if (playPauseFadeController.isFadingOut) crossfadeAndTicker.stop()
        onSessionPlaybackIntentChanged?.invoke()
    }

    private fun refreshUiState(forceSnapClock: Boolean = false, progressOnly: Boolean = false) =
        crossfadeAndTicker.refreshUiState(forceSnapClock = forceSnapClock, progressOnly = progressOnly)

    private fun notifySessionCustomLayout(snapshot: PlaybackQueueSnapshot) {
        sessionLayoutUpdater?.invoke(
            snapshot.currentItem?.song?.isStarred == true,
            snapshot.repeatMode,
        )
    }

    private inline fun runWithPlayer(crossinline block: () -> Unit) {
        mainScope.launch {
            if (player != null) {
                block()
            } else {
                pendingServiceActions.addLast {
                    block()
                    true
                }
            }
        }
    }

    private inline fun runQueueMutationWithPlayer(
        crossinline isCurrent: () -> Boolean = { true },
        crossinline block: () -> Unit,
    ) {
        mainScope.launch {
            if (!isCurrent()) return@launch
            queueRestoreCoordinator.markUserQueueMutation()
            if (player != null) {
                block()
            } else {
                pendingServiceActions.addLast {
                    if (isCurrent()) {
                        block()
                        true
                    } else false
                }
            }
        }
    }

    private fun settlePlaybackInterruption() = scrobblePlaybackSync.settlePlaybackInterruption(player, isInternalMutation)

    private inline fun withInternalMutation(block: () -> Unit) {
        if (isInternalMutation) {
            block()
            return
        }
        val exo = player
        scrobblePlaybackSync.beforeInternalMutation(exo)
        isInternalMutation = true
        try {
            block()
        } finally {
            isInternalMutation = false
            if (exo != null) scrobblePlaybackSync.syncPlayback(exo, rebasePosition = true)
        }
    }

    companion object {
        private const val PREVIOUS_RESTART_THRESHOLD_MS: Long = 3_000L
        private const val EXTERNAL_NEXT_SEEK_MAX_START_POSITION_MS: Long = 1_000L

        internal fun resolveStallRecoveryTargetMs(
            currentPositionMs: Long, lostBufferedMs: Long, resumePositionMs: Long?, durationMs: Long,
        ): Long? = AudioOutputFallbackCoordinator.resolveStallRecoveryTargetMs(currentPositionMs, lostBufferedMs, resumePositionMs, durationMs)
    }
}
