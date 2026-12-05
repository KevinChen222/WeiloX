package com.amplayer.navidrome.core.playback

import android.content.Intent
import android.media.AudioManager
import android.os.SystemClock
import androidx.annotation.MainThread
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Format
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import com.amplayer.navidrome.core.database.OfflineDownloadRecord
import com.amplayer.navidrome.core.database.PlaybackPersistenceRepository
import com.amplayer.navidrome.core.database.StarTargetType
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.AudioBufferProfile
import com.amplayer.navidrome.core.model.AudioDeviceCategory
import com.amplayer.navidrome.core.model.AudioFormat
import com.amplayer.navidrome.core.model.AudioOutputBackendPreference
import com.amplayer.navidrome.core.model.AudioQualityBadge
import com.amplayer.navidrome.core.model.AudioStreamSpec
import com.amplayer.navidrome.core.model.DsdDeliveryMode
import com.amplayer.navidrome.core.model.DsdOutputMode
import com.amplayer.navidrome.core.model.DspSettings
import com.amplayer.navidrome.core.model.LyricsTrack
import com.amplayer.navidrome.core.model.PerDeviceAudioProfile
import com.amplayer.navidrome.core.model.PlaybackQueueItem
import com.amplayer.navidrome.core.model.PlaybackQueueSnapshot
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.QueueSourceContext
import com.amplayer.navidrome.core.model.QueueSourceType
import com.amplayer.navidrome.core.model.RepeatMode
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.playback.autoplay.AutoplayRadioController
import com.amplayer.navidrome.core.playback.cache.PlaybackStreamRequest
import com.amplayer.navidrome.core.playback.cache.PlaybackStreamUri
import com.amplayer.navidrome.core.playback.crossfade.CrossfadeTransition
import com.amplayer.navidrome.core.playback.download.OfflineDownloadManager
import com.amplayer.navidrome.core.playback.download.StreamCacheController
import com.amplayer.navidrome.core.playback.dsp.AudioEffectsManager
import com.amplayer.navidrome.core.playback.dsp.EqPreset
import com.amplayer.navidrome.core.playback.dsp.EqualizerState
import com.amplayer.navidrome.core.playback.dsp.PlaybackEffectsCoordinator
import com.amplayer.navidrome.core.playback.lyrics.ColorOsLyricInfoFormatter
import com.amplayer.navidrome.core.playback.lyrics.ExternalLyricsSource
import com.amplayer.navidrome.core.playback.lyrics.NoOpExternalLyricsSource
import com.amplayer.navidrome.core.playback.lyrics.OplusNativeLyricsSupport
import com.amplayer.navidrome.core.playback.lyrics.StatusBarLyricsBridge
import com.amplayer.navidrome.core.playback.lyrics.resolveLockscreenLyricFrame
import com.amplayer.navidrome.core.playback.media.MediaMetadataMapper
import com.amplayer.navidrome.core.playback.network.NetworkStreamPolicy
import com.amplayer.navidrome.core.playback.output.PerDeviceProfileCoordinator
import com.amplayer.navidrome.core.playback.queue.DualTierQueueManager
import com.amplayer.navidrome.core.playback.stream.TranscodeOffsetSeekController
import com.amplayer.navidrome.core.playback.stream.TranscodeSeekPlan
import com.amplayer.navidrome.core.playback.stream.logPlaybackFailure
import com.amplayer.navidrome.core.playback.stream.safePlaybackMessage
import com.amplayer.navidrome.core.playback.sync.OfflineSyncScheduler
import com.amplayer.navidrome.core.playback.sync.ScrobbleTracker
import com.amplayer.navidrome.core.playback.sync.StarSyncManager
import com.amplayer.navidrome.core.playback.timer.SleepTimerController
import com.amplayer.navidrome.core.playback.timer.SleepTimerState
import com.amplayer.navidrome.core.subsonic.ServerRepository
import kotlinx.collections.immutable.ImmutableList
import kotlinx.coroutines.CancellationException
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield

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
    private val songMetadataBuilder: (
        song: Song,
        artworkBytes: ByteArray?,
        artworkUri: String?,
        lyricInfoJson: String?,
        lyricInfoRevision: Int?,
        artistOverride: String?,
    ) -> MediaMetadata = mediaMetadataMapper::buildSongMetadata,
    private val artworkFetcher: suspend (Song) -> Pair<ByteArray?, String?> = mediaMetadataMapper::fetchBoundedArtworkBytes,
    private val isOplusNativeLyricsPlatform: Boolean = OplusNativeLyricsSupport.isSupported,
) {
    private data class CurrentTrackMetadataOverlay(
        val queueItemId: String,
        val artworkBytes: ByteArray? = null,
        val artworkUri: String? = null,
        val lyricInfoJson: String? = null,
        val lyricInfoLogicalJson: String? = null,
        val lyricInfoRevision: Int? = null,
        val hasPublishedLyricInfo: Boolean = false,
        val lockscreenSubtitleOverride: String? = null,
    )

    private data class QueueRestoreRequest(
        val serverId: ServerId,
        val sessionGeneration: Long,
        val queueMutationGeneration: Long,
    )

    private val mainScope = CoroutineScope(SupervisorJob() + mainDispatcher)
    private val ioScope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val queuePersistenceWriter = if (queuePersistenceErrorLogger != null) {
        QueuePersistenceWriter(
            repository = persistenceRepository,
            scope = ioScope,
            onError = queuePersistenceErrorLogger,
        )
    } else {
        QueuePersistenceWriter(
            repository = persistenceRepository,
            scope = ioScope,
        )
    }
    private val ioCoordinator = PlaybackIoCoordinator(
        scope = ioScope,
        setStarred = starSyncManager::setStarred,
        settingsRepository = settingsRepository,
        updateStreamCacheQuota = streamCacheController::updateQuotaMb,
        clearStreamCacheAction = streamCacheController::clearStreamCache,
        recordPlayHistoryAction = persistenceRepository::recordPlayHistory,
    )

    private val queueManager = DualTierQueueManager()
    private val seekController = TranscodeOffsetSeekController()

    private val _uiState = MutableStateFlow(PlaybackUiState())
    val uiState: StateFlow<PlaybackUiState> = _uiState.asStateFlow()
    val sleepTimerState: StateFlow<SleepTimerState> get() = sleepTimerController.state
    val eqState: StateFlow<EqualizerState> get() = audioEffectsManager.state

    @Volatile
    private var currentSettings: PlaybackSettings = PlaybackSettings()

    val currentPlaybackSettings: PlaybackSettings
        get() = currentSettings

    val currentPlayerVolume: Float
        get() = player?.volume ?: 1f

    var onOutputBackendConfigChanged: (() -> Unit)? = null
    private val dopReprepareQueued = AtomicBoolean(false)

    @Volatile
    private var lastObservedDeviceCategory: AudioDeviceCategory? = null

    @Volatile
    private var serversById: Map<ServerId, ServerConfig> = emptyMap()

    @Volatile
    private var activeServerId: ServerId? = null

    private var player: ExoPlayer? = null
    private val effects = PlaybackEffectsCoordinator(mainScope, audioEffectsManager)
    private val initialSettingsApplied = CompletableDeferred<Unit>()
    private var attachJob: Job? = null
    private var audioAnalytics: PlaybackAudioAnalytics? = null
    private var decoderRetry: AudioDecoderRetryState? = null
    private var sessionLayoutUpdater: ((isStarred: Boolean, repeatMode: RepeatMode) -> Unit)? = null
    private var pendingServiceActions = ArrayDeque<() -> Unit>()

    private var isInternalMutation: Boolean = false
    private var wasSuppressedByTransientFocusLoss: Boolean = false
    private var lastPersistedPositionElapsedMs: Long = 0L
    private var lastRecordedHistoryItemId: String? = null
    private var sessionGeneration: Long = 0L
    private var queueMutationGeneration: Long = 0L
    private var restoreJob: Job? = null
    private var activeRestoreRequest: QueueRestoreRequest? = null
    private var scrobbleQueueItemId: String? = null

    private var progressTickerJob: Job? = null
    private val progressWakeups = Channel<Unit>(Channel.CONFLATED)
    private var isScreenInteractive: () -> Boolean = { true }
    private var lastTelemetryRefreshElapsedMs: Long = 0L
    private var artworkFetchJob: Job? = null
    private var externalLyricsJob: Job? = null
    private var externalLyricsQueueItemId: String? = null
    private var externalLyricsAllowOnline: Boolean? = null
    private var latestExternalLyricsTrack: LyricsTrack? = null
    private var latestExternalLyricsQueueItemId: String? = null
    private var latestExternalLyricsShowTranslation: Boolean = true
    private var lockscreenLyricsJob: Job? = null
    private var isDeviceInteractive: Boolean = true
    private var isDeviceKeyguardLocked: Boolean = false
    private var currentTrackMetadataOverlay: CurrentTrackMetadataOverlay? = null
    @Volatile
    private var hasNetwork: Boolean = true
    private var autoplayFetchJob: Job? = null
    private var autoplaySeedItemId: String? = null
    private val positionInterpolator = PlaybackPositionInterpolator()

    private val preloadErrorListener = object : AnalyticsListener {
        override fun onLoadError(
            eventTime: AnalyticsListener.EventTime,
            loadEventInfo: LoadEventInfo,
            mediaLoadData: MediaLoadData,
            error: IOException,
            wasCanceled: Boolean,
        ) {
            val exo = player ?: return
            val uid = eventTime.mediaPeriodId?.periodUid ?: return
            val failedItem = eventTime.timeline.mediaIdForPeriod(uid) ?: return
            if (failedItem != exo.currentMediaItem?.mediaId) {
                reportPlaybackFailure("preload", error, mediaLoadData.trackFormat)
            }
        }
    }

    fun currentInterpolatedPositionMs(): Long =
        positionInterpolator.currentPositionMs(elapsedRealtimeNanosProvider())

    internal fun releaseForTesting() {
        mainScope.cancel()
        ioScope.cancel()
    }

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (!isPlaying) {
                effects.onPlaybackInterrupted()
                settlePlaybackInterruption()
            }
            statusBarLyricsBridge.onPlaybackStateChanged(isPlaying)
            syncLockscreenLyricsScheduler()
            refreshUiState()
            if (isPlaying) {
                startProgressTicker()
            } else {
                stopProgressTicker()
                flushPositionAsync()
            }
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (!playWhenReady) settlePlaybackInterruption()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_IDLE || playbackState == Player.STATE_ENDED) {
                stopProgressTicker()
                effects.onPlaybackInterrupted()
            }
            if (playbackState == Player.STATE_IDLE) audioAnalytics?.clear()
            if (!isInternalMutation && (playbackState == Player.STATE_IDLE || playbackState == Player.STATE_ENDED)) {
                endScrobbleTrack(player?.let(::scrobblePosition))
            }
            if (playbackState == Player.STATE_ENDED) {
                sleepTimerController.onCurrentTrackEnded()
                flushPositionAsync()
            }
            refreshUiState()
        }

        override fun onAudioSessionIdChanged(audioSessionId: Int) {
            effects.onAudioSessionIdChanged(audioSessionId)
        }

        override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
            effects.onPlaybackParametersChanged(playbackParameters)
            syncLockscreenLyricsScheduler()
            refreshUiState()
        }

        override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
            val shouldSnapClock = reason == Player.DISCONTINUITY_REASON_SEEK ||
                reason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT ||
                reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION
            if (shouldSnapClock) {
                if (!isInternalMutation) {
                    effects.cancelCrossfade()
                    if (reason == Player.DISCONTINUITY_REASON_SEEK) effects.resetCrossfadeAttempt()
                }
                syncLockscreenLyricsScheduler()
                refreshUiState(forceSnapClock = true)
            }
            val trackedId = scrobbleQueueItemId ?: return
            if (isInternalMutation || oldPosition.mediaItem?.mediaId != trackedId) return
            if (newPosition.mediaItem?.mediaId != trackedId) {
                endScrobbleTrack(oldPosition.positionMs)
            } else {
                scrobbleTracker.onPositionDiscontinuity(oldPosition.positionMs, newPosition.positionMs)
            }
        }

        override fun onEvents(player: Player, events: Player.Events) {
            // Reconcile after discontinuity and transition callbacks have handled the outgoing item.
            if (!isInternalMutation) {
                syncScrobblePlayback(player)
                if (events.contains(Player.EVENT_TIMELINE_CHANGED)) refreshUiState()
                if (events.containsAny(
                        Player.EVENT_TIMELINE_CHANGED,
                        Player.EVENT_POSITION_DISCONTINUITY,
                        Player.EVENT_MEDIA_ITEM_TRANSITION,
                        Player.EVENT_PLAYBACK_PARAMETERS_CHANGED,
                        Player.EVENT_REPEAT_MODE_CHANGED,
                    )
                ) wakeProgressTicker()
            }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            if (isInternalMutation) return
            decoderRetry?.onCurrentItem(mediaItem?.mediaId)
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) {
                // The discontinuity already sampled the end of the previous round.
                endScrobbleTrack()
            }
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) {
                if (sleepTimerController.onCurrentTrackEnded()) effects.cancelCrossfade()
            }
            val exo = player ?: return
            val id = mediaItem?.mediaId ?: return
            if (exo.currentMediaItem?.mediaId != id) return
            val snapshot = queueManager.currentSnapshot
            val newIndex = snapshot.items.indexOfFirst { it.queueItemId == id }
            if (newIndex < 0) return
            if (newIndex != snapshot.currentIndex) {
                effects.cancelCrossfade()
                val updated = queueManager.skipToIndex(newIndex)
                syncMediaItemsWithPlayer(updated)
                onActiveTrackBecameCurrent(updated, recordHistory = true)
                persistSnapshotAsync(updated)
            } else {
                if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) {
                    effects.resetCrossfadeAttempt()
                    seekController.cancelPendingSeek()
                    if (restoreFullStream(exo, id)) seekController.onTrackChanged(id)
                }
                onActiveTrackBecameCurrent(snapshot, recordHistory = false)
            }
            refreshUiState(forceSnapClock = true)
        }

        override fun onRepeatModeChanged(repeatMode: Int) {
            if (isInternalMutation) return
            effects.cancelCrossfade()
            val mapped = repeatMode.toDomainRepeatMode()
            if (queueManager.currentSnapshot.repeatMode != mapped) {
                val updated = queueManager.setRepeatMode(mapped)
                notifySessionCustomLayout(updated)
                persistSnapshotAsync(updated)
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

        override fun onPlayerError(error: PlaybackException) {
            val exo = player ?: return
            val uid = (error as? ExoPlaybackException)?.mediaPeriodId?.periodUid
            val timeline = exo.currentTimeline
            val currentPeriodIndex = exo.currentPeriodIndex
            val currentUid = currentPeriodIndex.takeIf { it in 0 until timeline.periodCount }
                ?.let(timeline::getUidOfPeriod)
            val currentId = exo.currentMediaItem?.mediaId
            if ((uid != null && currentUid != null && uid != currentUid) ||
                currentId == null || currentId != queueManager.currentSnapshot.currentItem?.queueItemId
            ) {
                reportPlaybackFailure("non-current playback", error, null)
                return
            }
            reportPlaybackFailure("playback", error, null)
            stopProgressTicker()
            effects.onPlaybackInterrupted()
            audioAnalytics?.clear()
            val retrying = scheduleFfmpegRetry(error)
            val snapshot = queueManager.currentSnapshot
            val currentSong = snapshot.currentItem?.song
            positionInterpolator.updateAnchor(
                positionMs = _uiState.value.positionMs,
                nowNanos = elapsedRealtimeNanosProvider(),
                isPlaying = false,
                isBuffering = retrying,
                playbackSpeed = effects.effectiveSpeed,
                durationMs = _uiState.value.durationMs,
                trackKey = "${snapshot.currentItem?.queueItemId.orEmpty()}_${currentSong?.serverId?.value.orEmpty()}_${currentSong?.id.orEmpty()}",
                forceSnap = true,
            )
            _uiState.update {
                it.copy(
                    isPlaying = false,
                    isBuffering = retrying,
                    errorMessage = if (retrying) null else error.safePlaybackMessage(),
                    audioTelemetry = null,
                )
            }
        }
    }

    init {
        mainScope.launch {
            settingsRepository.settings.collectLatest { updated ->
                val previous = currentSettings
                currentSettings = updated
                val snapshot = queueManager.currentSnapshot
                if (updated.offlineMode) cancelAutoplayFetch()
                effects.updateSettings(updated, snapshot)
                wakeProgressTicker()
                if (updated.offlineMode != previous.offlineMode) {
                    effects.cancelCrossfade()
                    if (!updated.offlineMode) maybeFetchAutoplayTracks(snapshot)
                }
                statusBarLyricsBridge.setEnabled(updated.statusBarLyricsEnabled)
                if (updated.statusBarLyricsEnabled != previous.statusBarLyricsEnabled ||
                    updated.lockscreenLyricsEnabled != previous.lockscreenLyricsEnabled ||
                    updated.offlineMode != previous.offlineMode
                ) {
                    syncExternalLyricsForCurrentTrack()
                    syncLockscreenLyricsScheduler()
                }
                ioCoordinator.syncStreamCacheQuotaFromSettings(updated.cacheSizeLimitMb)
                val outputConfigChanged =
                    previous.outputBackendPreference != updated.outputBackendPreference ||
                        previous.directBypass != updated.directBypass ||
                        previous.playbackSpeed != updated.playbackSpeed
                val dsdConfigChanged =
                    outputConfigChanged || previous.dsdOutputMode != updated.dsdOutputMode
                if (outputConfigChanged) {
                    onOutputBackendConfigChanged?.invoke()
                }
                if (dsdConfigChanged) {
                    PlaybackOutputRoutes.resetDopProbeCache()
                    val activeDsd = _uiState.value.audioTelemetry?.dsdDeliveryMode
                    if (activeDsd == DsdDeliveryMode.DOP || activeDsd == DsdDeliveryMode.DSD_TO_PCM) {
                        reprepareCurrentTrackPreservingPosition()
                    }
                }
                refreshUiState()
                initialSettingsApplied.complete(Unit)
            }
        }

        mainScope.launch {
            PlaybackOutputRoutes.activeCategory.collectLatest { category ->
                if (category == null) return@collectLatest
                val changed = lastObservedDeviceCategory != null && lastObservedDeviceCategory != category
                lastObservedDeviceCategory = category
                if (changed && currentSettings.perDeviceProfilesEnabled) {
                    PerDeviceProfileCoordinator.resolveDeviceSwitch(currentSettings, category)?.let { resolution ->
                        ioCoordinator.applySettingsTransform("applyPerDeviceProfile($category)") {
                            resolution.updatedSettings
                        }
                        resolution.safeVolumeMaxPercent?.let { percent ->
                            PerDeviceProfileCoordinator.applySafeVolumeCap(audioManager, percent)
                        }
                    }
                }
                if (changed && _uiState.value.audioTelemetry?.dsdDeliveryMode == DsdDeliveryMode.DOP) {
                    reprepareCurrentTrackPreservingPosition()
                }
                refreshUiState()
            }
        }

        mainScope.launch {
            sleepTimerController.state.collectLatest { timerState ->
                if (effects.onSleepTimerChanged(timerState)) wakeProgressTicker()
                _uiState.update { it.copy(sleepTimerState = timerState) }
            }
        }

        mainScope.launch {
            audioEffectsManager.state.collectLatest { eq ->
                effects.onEqualizerStateChanged(eq)
                wakeProgressTicker()
                _uiState.update { it.copy(eqState = eq) }
            }
        }

        mainScope.launch {
            networkStreamPolicy.isMetered.collectLatest {
                refreshUiState()
            }
        }

        mainScope.launch {
            networkStreamPolicy.hasNetwork.collectLatest { available ->
                val changed = hasNetwork != available
                hasNetwork = available
                if (changed && (currentSettings.statusBarLyricsEnabled || currentSettings.lockscreenLyricsEnabled)) {
                    syncExternalLyricsForCurrentTrack()
                }
            }
        }

        mainScope.launch {
            serverRepository.servers.collectLatest { servers ->
                serversById = servers.associateBy { it.id }
            }
        }

        mainScope.launch {
            serverRepository.activeServer.collectLatest { server ->
                val previous = activeServerId
                val nextServerId = server?.id
                val serverChanged = previous != nextServerId
                activeServerId = nextServerId
                if (serverChanged) {
                    sessionGeneration++
                    cancelPendingRestore()
                    cancelAutoplayFetch()
                }
                if (previous != null && serverChanged) {
                    if (queueManager.currentSnapshot.currentItem?.song?.serverId != nextServerId) {
                        stopAndClearQueueOnMain()
                    }
                }
                offlineDownloadManager.bindCompletedIndex(nextServerId)
                if (nextServerId != null && serverChanged &&
                    queueManager.currentSnapshot.items.isEmpty() && pendingServiceActions.isEmpty()
                ) {
                    launchQueueRestoreIfNeeded(nextServerId)
                }
            }
        }
    }

    fun attachServicePlayer(
        primary: PlayerAudioChain,
        audioAnalytics: PlaybackAudioAnalytics?,
        decoderRetry: AudioDecoderRetryState,
        secondaryPlayerFactory: () -> PlayerAudioChain,
        onSecondaryPlayerReleased: () -> Unit = {},
        isScreenInteractive: () -> Boolean = { true },
        onSessionLayoutChanged: (isStarred: Boolean, repeatMode: RepeatMode) -> Unit,
    ) {
        attachJob?.cancel()
        attachJob = mainScope.launch {
            initialSettingsApplied.await()
            endScrobbleTrack(player?.let(::scrobblePosition))
            stopProgressTicker()
            cancelAutoplayFetch()
            player?.removeListener(playerListener)
            player?.removeAnalyticsListener(preloadErrorListener)
            this@PlaybackEngine.audioAnalytics?.onTelemetryChanged = null
            val exoPlayer = primary.player
            player = exoPlayer
            this@PlaybackEngine.audioAnalytics = audioAnalytics
            audioAnalytics?.onTelemetryChanged = { refreshUiState() }
            this@PlaybackEngine.decoderRetry = decoderRetry
            sessionLayoutUpdater = onSessionLayoutChanged
            this@PlaybackEngine.isScreenInteractive = isScreenInteractive
            effects.attach(primary, secondaryPlayerFactory, queueManager.currentSnapshot, onSecondaryPlayerReleased)
            exoPlayer.addListener(playerListener)
            exoPlayer.addAnalyticsListener(preloadErrorListener)
            exoPlayer.repeatMode = queueManager.currentSnapshot.repeatMode.toMedia3RepeatMode()

            sleepTimerController.bindPlayerCallbacks(
                setPlayerVolume = { volume -> mainScope.launch { if (player === exoPlayer) effects.setSleepTimerVolume(volume) } },
                pausePlayback = { mainScope.launch { if (player === exoPlayer) exoPlayer.pause() } },
            )

            if (pendingServiceActions.isNotEmpty()) {
                val actions = pendingServiceActions.toList()
                pendingServiceActions.clear()
                actions.forEach { it.invoke() }
            } else if (queueManager.currentSnapshot.items.isNotEmpty()) {
                loadSnapshotIntoPlayer(
                    snapshot = queueManager.currentSnapshot,
                    autoPlay = false,
                    prepareImmediately = false,
                )
                syncExternalLyricsForCurrentTrack(forceRestart = true)
            } else {
                val targetServer = activeServerId ?: serverRepository.activeServer.firstOrNull()?.id
                if (targetServer != null && activeServerId == targetServer) {
                    launchQueueRestoreIfNeeded(targetServer)
                }
            }

            if (exoPlayer.mediaItemCount > 0 && queueManager.currentSnapshot.currentItem != null) {
                syncExternalLyricsForCurrentTrack()
            }

            notifySessionCustomLayout(queueManager.currentSnapshot)
            refreshUiState()
            if (exoPlayer.isPlaying) startProgressTicker()
        }
    }

    @MainThread
    fun detachServicePlayer() {
        attachJob?.cancel()
        attachJob = null
        endScrobbleTrack(player?.let(::scrobblePosition))
        flushPositionAsync()
        stopProgressTicker()
        seekController.cancelPendingSeek()
        artworkFetchJob?.cancel()
        cancelExternalLyricsObservation()
        cancelLockscreenLyricsScheduler()
        latestExternalLyricsTrack = null
        latestExternalLyricsQueueItemId = null
        currentTrackMetadataOverlay = null
        cancelAutoplayFetch()
        sleepTimerController.unbindPlayerCallbacks()
        effects.detach()
        statusBarLyricsBridge.onPlaybackStateChanged(false)
        player?.removeListener(playerListener)
        player?.removeAnalyticsListener(preloadErrorListener)
        audioAnalytics?.onTelemetryChanged = null
        audioAnalytics = null
        decoderRetry = null
        player = null
        isScreenInteractive = { true }
        sessionLayoutUpdater = null
        refreshUiState(forceSnapClock = true)
    }

    @MainThread
    fun onScreenInteractiveChanged() = wakeProgressTicker()

    @MainThread
    fun setDeviceLockScreenState(isInteractive: Boolean, isKeyguardLocked: Boolean) {
        val changed = isDeviceInteractive != isInteractive || isDeviceKeyguardLocked != isKeyguardLocked
        isDeviceInteractive = isInteractive
        isDeviceKeyguardLocked = isKeyguardLocked
        wakeProgressTicker()
        if (changed) {
            syncLockscreenLyricsScheduler()
        }
    }

    fun onUiConnectedChanged(connected: Boolean) {
        _uiState.update { it.copy(isConnected = connected) }
        mainScope.launch {
            wakeProgressTicker()
            if (connected) {
                if (queueManager.currentSnapshot.items.isEmpty() && pendingServiceActions.isEmpty()) {
                    val serverId = activeServerId ?: serverRepository.activeServer.firstOrNull()?.id
                    if (serverId != null && activeServerId == serverId) {
                        launchQueueRestoreIfNeeded(serverId)
                    }
                }
                refreshUiState()
            } else {
                flushPositionAsync()
            }
        }
    }

    fun playSongs(
        songs: List<Song>,
        startIndex: Int = 0,
        sourceContext: QueueSourceContext? = null,
        shuffle: Boolean = false,
    ) {
        runQueueMutationWithPlayer {
            effects.cancelCrossfade()
            val snapshot = queueManager.setQueue(
                songs = songs,
                startIndex = startIndex,
                sourceContext = sourceContext,
                shuffle = shuffle,
            )
            seekController.onTrackChanged(snapshot.currentItem?.queueItemId)
            loadSnapshotIntoPlayer(snapshot = snapshot, autoPlay = true, prepareImmediately = true)
            onActiveTrackBecameCurrent(snapshot, recordHistory = true)
            persistSnapshotAsync(snapshot)
            refreshUiState()
        }
    }

    fun playAlbum(
        album: Album,
        songs: List<Song>,
        startIndex: Int = 0,
        shuffle: Boolean = false,
    ) {
        playSongs(
            songs = songs,
            startIndex = startIndex,
            sourceContext = QueueSourceContext(
                title = album.title,
                type = QueueSourceType.ALBUM,
                sourceId = album.id,
            ),
            shuffle = shuffle,
        )
    }

    /**
     * Atomically replaces the entire playback queue with only [song], disables Autoplay so
     * playback stops once this song finishes, persists the updated queue state, and starts playback.
     */
    fun playSingleSongOnly(song: Song) {
        runQueueMutationWithPlayer {
            effects.cancelCrossfade()
            cancelAutoplayFetch()
            queueManager.setAutoplayEnabled(false)
            val snapshot = queueManager.setQueue(
                songs = listOf(song),
                startIndex = 0,
                sourceContext = null,
                shuffle = false,
            )
            seekController.onTrackChanged(snapshot.currentItem?.queueItemId)
            loadSnapshotIntoPlayer(snapshot = snapshot, autoPlay = true, prepareImmediately = true)
            onActiveTrackBecameCurrent(snapshot, recordHistory = true)
            persistSnapshotAsync(snapshot)
            refreshUiState()
        }
    }

    fun playNext(songs: List<Song>) {
        if (songs.isEmpty()) return
        runQueueMutationWithPlayer {
            val wasEmpty = queueManager.currentSnapshot.items.isEmpty()
            val snapshot = queueManager.playNext(songs)
            if (wasEmpty) {
                seekController.onTrackChanged(snapshot.currentItem?.queueItemId)
                loadSnapshotIntoPlayer(snapshot = snapshot, autoPlay = true, prepareImmediately = true)
                onActiveTrackBecameCurrent(snapshot, recordHistory = true)
            } else {
                syncMediaItemsWithPlayer(snapshot)
                maybeFetchAutoplayTracks(snapshot)
            }
            persistSnapshotAsync(snapshot)
            refreshUiState()
        }
    }

    fun playLater(songs: List<Song>) {
        if (songs.isEmpty()) return
        runQueueMutationWithPlayer {
            val wasEmpty = queueManager.currentSnapshot.items.isEmpty()
            val snapshot = queueManager.playLater(songs)
            if (wasEmpty) {
                seekController.onTrackChanged(snapshot.currentItem?.queueItemId)
                loadSnapshotIntoPlayer(snapshot = snapshot, autoPlay = true, prepareImmediately = true)
                onActiveTrackBecameCurrent(snapshot, recordHistory = true)
            } else {
                syncMediaItemsWithPlayer(snapshot)
                maybeFetchAutoplayTracks(snapshot)
            }
            persistSnapshotAsync(snapshot)
            refreshUiState()
        }
    }

    fun removeQueueItem(queueItemId: String) {
        runQueueMutationWithPlayer {
            val before = queueManager.currentSnapshot
            val removeIdx = before.items.indexOfFirst { it.queueItemId == queueItemId }
            if (removeIdx < 0) return@runQueueMutationWithPlayer

            val snapshot = queueManager.removeItem(queueItemId)
            syncMediaItemsWithPlayer(snapshot)
            if (before.currentItem?.queueItemId != snapshot.currentItem?.queueItemId) {
                onActiveTrackBecameCurrent(snapshot, recordHistory = true)
            } else {
                maybeFetchAutoplayTracks(snapshot)
            }
            persistSnapshotAsync(snapshot)
            refreshUiState()
        }
    }

    fun moveQueueItem(fromIndex: Int, toIndex: Int) {
        runQueueMutationWithPlayer {
            val before = queueManager.currentSnapshot
            val snapshot = queueManager.moveItem(fromIndex, toIndex)
            if (snapshot === before) return@runQueueMutationWithPlayer

            syncMediaItemsWithPlayer(snapshot)
            persistSnapshotAsync(snapshot)
            refreshUiState()
        }
    }

    fun skipToQueueIndex(index: Int) {
        runQueueMutationWithPlayer {
            val before = queueManager.currentSnapshot
            if (index !in before.items.indices) return@runQueueMutationWithPlayer

            effects.cancelCrossfade()
            effects.resetCrossfadeAttempt()
            val exo = player ?: return@runQueueMutationWithPlayer
            val targetId = before.items[index].queueItemId
            val snapshot = queueManager.skipToIndex(index)
            withInternalMutation {
                var targetIndex = exo.indexOfMediaId(targetId)
                if (targetIndex < 0) {
                    syncMediaItemsWithPlayer(snapshot, selectCurrent = false)
                    targetIndex = exo.indexOfMediaId(targetId)
                }
                if (restoreFullStream(exo, targetId) && seekController.activeQueueItemId == targetId) {
                    seekController.onTrackChanged(targetId)
                }
                if (targetIndex >= 0) exo.seekTo(targetIndex, 0L)
                syncMediaItemsWithPlayer(snapshot)
                if (exo.playbackState == Player.STATE_IDLE) exo.prepare()
                exo.play()
            }
            onActiveTrackBecameCurrent(snapshot, recordHistory = true)
            persistSnapshotAsync(snapshot)
            refreshUiState()
        }
    }

    fun togglePlayPause() {
        runWithPlayer {
            val exo = player ?: return@runWithPlayer
            if (exo.isPlaying) {
                exo.pause()
            } else {
                playInternal(exo)
            }
        }
    }

    fun play() {
        runWithPlayer {
            val exo = player ?: return@runWithPlayer
            playInternal(exo)
        }
    }

    fun pause() {
        runWithPlayer {
            player?.pause()
        }
    }

    fun stopAndClearQueue() {
        mainScope.launch {
            stopAndClearQueueOnMain()
        }
    }

    private fun stopAndClearQueueOnMain() {
        endScrobbleTrack(player?.let(::scrobblePosition))
        effects.onPlaybackInterrupted()
        stopProgressTicker()
        artworkFetchJob?.cancel()
        artworkFetchJob = null
        cancelExternalLyricsObservation()
        cancelLockscreenLyricsScheduler()
        latestExternalLyricsTrack = null
        latestExternalLyricsQueueItemId = null
        currentTrackMetadataOverlay = null
        cancelAutoplayFetch()
        pendingServiceActions.clear()
        lastRecordedHistoryItemId = null
        markUserQueueMutation()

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
        seekController.onTrackChanged(null)
        effects.applyReplayGain(cleared)
        statusBarLyricsBridge.onPlaybackStateChanged(false)
        statusBarLyricsBridge.onTrackChanged(null, null)
        notifySessionCustomLayout(cleared)
        refreshUiState(forceSnapClock = true)
    }

    fun seekTo(positionMs: Long) = seekTo(positionMs, coalesceRemote = true)

    private fun seekTo(positionMs: Long, coalesceRemote: Boolean) {
        mainScope.launch {
            val snapshot = queueManager.currentSnapshot
            val currentItem = snapshot.currentItem ?: return@launch
            val song = currentItem.song
            val exo = player

            effects.cancelCrossfade()
            effects.resetCrossfadeAttempt()
            seekController.cancelPendingSeek()

            val totalDurationMs = resolveDurationMs(exo, song)
            val targetMs = positionMs.coerceIn(0L, totalDurationMs.takeIf { it > 0L } ?: Long.MAX_VALUE)

            if (exo == null || exo.currentMediaItem?.mediaId != currentItem.queueItemId) {
                queueManager.updatePositionMs(targetMs)
                flushPositionAsync()
                refreshUiState(forceSnapClock = true)
                return@launch
            }

            if (exo.playbackState == Player.STATE_IDLE) {
                if (seekController.seekBaseOffsetMs > 0L && restoreFullStream(exo, currentItem.queueItemId)) {
                    seekController.onTrackChanged(currentItem.queueItemId)
                }
                // Update snapshot before exo.seekTo so any synchronous onPositionDiscontinuity sees targetMs.
                queueManager.updatePositionMs(targetMs)
                exo.seekTo(targetMs)
                flushPositionAsync()
                refreshUiState(forceSnapClock = true)
                return@launch
            }

            val local = exo.currentMediaItem?.localConfiguration
            val request = local?.uri?.toString()?.let(PlaybackStreamUri::decode)
            val source = local?.tag as? PlaybackAudioSourceObservation
            val isTranscoded = request?.transcodeProfile?.isOriginalStream == false && source?.routedToStream == true
            val supportsTranscodeOffset = !currentSettings.offlineMode && serversById[song.serverId]
                ?.capabilities?.supportsTranscodeOffset == true

            val bufferedPositionMs = exo.bufferedPosition.coerceAtLeast(0L)
            val baseOffsetMs = seekController.seekBaseOffsetMs
            if (currentSettings.offlineMode && baseOffsetMs > 0L &&
                (!exo.isCurrentMediaItemSeekable || positionMs !in baseOffsetMs..(baseOffsetMs + bufferedPositionMs))
            ) {
                val index = exo.currentMediaItemIndex
                withInternalMutation {
                    if (restoreFullStream(exo, currentItem.queueItemId)) {
                        seekController.onTrackChanged(currentItem.queueItemId)
                        audioAnalytics?.clear()
                        exo.seekTo(index, targetMs)
                        exo.prepare()
                    }
                }
                flushPositionAsync()
                refreshUiState(forceSnapClock = true)
                return@launch
            }
            val plan = seekController.planSeek(
                targetMs = positionMs,
                bufferedPositionMs = bufferedPositionMs,
                totalDurationMs = totalDurationMs,
                isTranscodedStream = isTranscoded,
                supportsTranscodeOffset = supportsTranscodeOffset,
                isPlayerSeekable = exo.isCurrentMediaItemSeekable,
            )
            if (coalesceRemote && plan is TranscodeSeekPlan.ServerTranscodeOffsetSeek) {
                seekController.scheduleRemoteSeek(mainScope) {
                    if (player === exo && queueManager.currentSnapshot.currentItem?.queueItemId == currentItem.queueItemId) {
                        seekTo(positionMs, coalesceRemote = false)
                    }
                }
                return@launch
            }
            when (plan) {
                is TranscodeSeekPlan.LocalPlayerSeek -> {
                    if (!exo.isCurrentMediaItemSeekable) return@launch
                    val effective = seekController.resolveEffectivePositionMs(
                        playerPositionMs = plan.playerPositionMs,
                        totalDurationMs = totalDurationMs,
                    )
                    queueManager.updatePositionMs(effective)
                    exo.seekTo(plan.playerPositionMs)
                }

                is TranscodeSeekPlan.ServerTranscodeOffsetSeek -> {
                    val currentIndex = exo.currentMediaItemIndex
                    val currentMediaItem = exo.currentMediaItem ?: return@launch
                    val offsetMediaItem = currentMediaItem.withStreamOffset(
                        request ?: return@launch,
                        plan.timeOffsetSec.takeIf { it > 0 },
                    )
                    withInternalMutation {
                        audioAnalytics?.clear()
                        seekController.commitServerOffsetSeek(plan.newBaseOffsetMs)
                        exo.replaceMediaItem(currentIndex, offsetMediaItem)
                        exo.seekTo(currentIndex, 0L)
                        exo.prepare()
                    }
                    queueManager.updatePositionMs(plan.newBaseOffsetMs)
                }
            }
            flushPositionAsync()
            syncLockscreenLyricsScheduler()
            refreshUiState(forceSnapClock = true)
        }
    }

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

            val effectivePos = currentEffectivePositionMs(exo, snapshot.currentItem?.song)
            if (effectivePos > PREVIOUS_RESTART_THRESHOLD_MS) {
                seekTo(0L)
                return@runWithPlayer
            }

            val prevIndex = snapshot.currentIndex - 1
            when {
                prevIndex >= 0 -> skipToQueueIndex(prevIndex)
                snapshot.repeatMode == RepeatMode.ALL -> skipToQueueIndex(snapshot.items.lastIndex)
                else -> seekTo(0L)
            }
        }
    }

    fun toggleShuffle() {
        runWithPlayer {
            val snapshot = queueManager.toggleShuffle()
            syncMediaItemsWithPlayer(snapshot)
            effects.applyReplayGain(snapshot)
            persistSnapshotAsync(snapshot)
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
            persistSnapshotAsync(snapshot)
            maybeFetchAutoplayTracks(snapshot)
            refreshUiState()
        }
    }

    fun toggleAutoplay() {
        runWithPlayer {
            val snapshot = queueManager.toggleAutoplay()
            if (!snapshot.isAutoplayEnabled) {
                cancelAutoplayFetch()
                syncMediaItemsWithPlayer(snapshot)
            } else {
                maybeFetchAutoplayTracks(snapshot)
            }
            persistSnapshotAsync(snapshot)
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
        ioCoordinator.enqueueStarMutation(
            serverId = album.serverId,
            targetType = StarTargetType.ALBUM,
            targetId = album.id,
            isStarred = !album.isStarred,
        )
    }

    fun toggleFavoriteArtist(artist: Artist) {
        ioCoordinator.enqueueStarMutation(
            serverId = artist.serverId,
            targetType = StarTargetType.ARTIST,
            targetId = artist.id,
            isStarred = !artist.isStarred,
        )
    }

    fun startSleepTimer(minutes: Int) = sleepTimerController.startMinutes(minutes)

    fun startSleepTimerEndOfTrack() = sleepTimerController.startEndOfCurrentTrack()

    fun cancelSleepTimer() = sleepTimerController.cancel()

    fun setPlaybackSpeed(speed: Float) {
        ioCoordinator.setPlaybackSpeed(speed)
    }

    fun setLockPitch(lockPitch: Boolean) {
        ioCoordinator.setLockPitch(lockPitch)
    }

    fun setEqEnabled(enabled: Boolean) = audioEffectsManager.setEnabled(enabled)

    fun selectEqPreset(preset: EqPreset) = audioEffectsManager.selectPreset(preset)

    fun setEqBandLevel(bandIndex: Int, levelMb: Int) =
        audioEffectsManager.setBandLevel(bandIndex, levelMb)

    fun createSystemEqualizerIntent(packageName: String): Intent =
        audioEffectsManager.createSystemEqualizerIntent(packageName)

    fun setOfflineMode(enabled: Boolean) {
        ioCoordinator.setOfflineMode(enabled)
    }

    fun observeDownloads(serverId: ServerId): Flow<ImmutableList<OfflineDownloadRecord>> =
        offlineDownloadManager.observeDownloads(serverId)

    fun observeDownloadedSongIds(serverId: ServerId): Flow<Set<String>> =
        offlineDownloadManager.observeCompletedSongIds(serverId)

    fun downloadSong(song: Song, quality: OfflineDownloadQuality? = null) =
        offlineDownloadManager.enqueueSong(song, quality)

    fun downloadAlbum(album: Album, songs: List<Song>, quality: OfflineDownloadQuality? = null) =
        offlineDownloadManager.enqueueAlbum(album, songs, quality)

    fun downloadPlaylist(playlist: Playlist, songs: List<Song>, quality: OfflineDownloadQuality? = null) =
        offlineDownloadManager.enqueuePlaylist(playlist, songs, quality)

    fun pauseDownload(serverId: ServerId, songId: String) =
        offlineDownloadManager.pause(serverId, songId)

    fun resumeDownload(serverId: ServerId, songId: String) =
        offlineDownloadManager.resume(serverId, songId)

    fun retryDownload(serverId: ServerId, songId: String) =
        offlineDownloadManager.retry(serverId, songId)

    fun deleteDownload(serverId: ServerId, songId: String) =
        offlineDownloadManager.delete(serverId, songId)

    fun deleteAllDownloads(serverId: ServerId) =
        offlineDownloadManager.deleteAll(serverId)

    fun getStreamCacheUsedBytes(): Long = streamCacheController.getStreamCacheUsedBytes()

    fun getOfflineDownloadsUsedBytes(): Long = streamCacheController.getOfflineDownloadsUsedBytes()

    fun clearStreamCache() {
        ioCoordinator.clearStreamCache()
    }

    fun updateStreamCacheQuotaMb(limitMb: Int) {
        ioCoordinator.updateStreamCacheQuotaMb(limitMb)
    }

    fun triggerOfflineSync() = syncScheduler.scheduleSync()

    fun setStatusBarLyricsEnabled(enabled: Boolean) {
        statusBarLyricsBridge.setEnabled(enabled)
        ioCoordinator.setStatusBarLyricsEnabled(enabled)
    }

    fun setLockscreenLyricsEnabled(enabled: Boolean) {
        ioCoordinator.setLockscreenLyricsEnabled(enabled)
    }

    fun updateLiveLyricLine(text: String?) {
        val song = queueManager.currentSnapshot.currentItem?.song
        statusBarLyricsBridge.updateLiveLyricLine(
            lyricLine = text,
            title = song?.title,
            artist = song?.displayArtist,
        )
    }

    fun clearError() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    fun setDirectBypass(enabled: Boolean) {
        ioCoordinator.setDirectBypass(enabled)
    }

    fun setOutputBackendPreference(preference: AudioOutputBackendPreference) {
        ioCoordinator.setOutputBackendPreference(preference)
    }

    fun setDsdOutputMode(mode: DsdOutputMode) {
        ioCoordinator.setDsdOutputMode(mode)
    }

    fun onDopInvalidatedMidStream() {
        if (dopReprepareQueued.compareAndSet(false, true)) {
            mainScope.launch {
                try {
                    reprepareCurrentTrackPreservingPosition()
                } finally {
                    dopReprepareQueued.set(false)
                }
            }
        }
    }

    @MainThread
    private fun reprepareCurrentTrackPreservingPosition() {
        val exo = player ?: return
        val snapshot = queueManager.currentSnapshot
        val currentSong = snapshot.currentItem?.song ?: return
        if (exo.playbackState == Player.STATE_IDLE || snapshot.items.isEmpty()) return
        val currentPos = currentEffectivePositionMs(exo, currentSong)
        queueManager.updatePositionMs(currentPos)
        PlaybackOutputRoutes.resetDopProbeCache()
        loadSnapshotIntoPlayer(
            snapshot = queueManager.currentSnapshot,
            autoPlay = exo.playWhenReady,
            prepareImmediately = true,
        )
        syncExternalLyricsForCurrentTrack()
    }

    fun setBufferProfile(profile: AudioBufferProfile) {
        ioCoordinator.setBufferProfile(profile)
    }

    fun setDspSettings(dspSettings: DspSettings) {
        ioCoordinator.setDspSettings(dspSettings)
    }

    fun setPerDeviceProfilesEnabled(enabled: Boolean) {
        ioCoordinator.setPerDeviceProfilesEnabled(enabled)
    }

    fun updatePerDeviceProfile(profile: PerDeviceAudioProfile) {
        ioCoordinator.updatePerDeviceProfile(profile)
    }

    private fun playInternal(exo: ExoPlayer) {
        val snapshot = queueManager.currentSnapshot
        if (snapshot.items.isEmpty()) return
        if (exo.mediaItemCount == 0) {
            loadSnapshotIntoPlayer(snapshot = snapshot, autoPlay = true, prepareImmediately = true)
            snapshot.currentItem?.let { currentItem ->
                fetchArtworkForCurrentTrack(currentItem)
                syncExternalLyricsForCurrentTrack(forceRestart = true)
            }
            return
        }
        if (exo.playbackState == Player.STATE_IDLE) {
            val currentId = snapshot.currentItem?.queueItemId
            if (currentId != null && exo.currentMediaItem?.mediaId != currentId) {
                val targetIndex = exo.indexOfMediaId(currentId)
                if (targetIndex >= 0) {
                    withInternalMutation {
                        exo.seekTo(targetIndex, snapshot.positionMs.coerceAtLeast(0L))
                    }
                } else {
                    loadSnapshotIntoPlayer(snapshot = snapshot, autoPlay = true, prepareImmediately = true)
                    snapshot.currentItem?.let { currentItem ->
                        fetchArtworkForCurrentTrack(currentItem)
                        syncExternalLyricsForCurrentTrack(forceRestart = true)
                    }
                    return
                }
            }
            exo.prepare()
            syncExternalLyricsForCurrentTrack()
        } else if (exo.playbackState == Player.STATE_ENDED) {
            val id = snapshot.currentItem?.queueItemId ?: return
            val index = exo.indexOfMediaId(id)
            if (index < 0) return
            effects.resetCrossfadeAttempt()
            withInternalMutation {
                if (restoreFullStream(exo, id)) seekController.onTrackChanged(id)
                exo.seekTo(index, 0L)
            }
        }
        exo.play()
    }

    private fun scheduleFfmpegRetry(error: PlaybackException): Boolean {
        val exo = player ?: return false
        val retry = decoderRetry ?: return false
        val item = exo.currentMediaItem ?: return false
        val queueItem = queueManager.currentSnapshot.currentItem ?: return false
        val period = (error as? ExoPlaybackException)?.mediaPeriodId ?: return false
        val periodIndex = exo.currentPeriodIndex
        val timeline = exo.currentTimeline
        if (item.mediaId != queueItem.queueItemId || periodIndex !in 0 until timeline.periodCount ||
            timeline.getUidOfPeriod(periodIndex) != period.periodUid
        ) return false
        val format = error.ffmpegRetryFormat() ?: return false
        if (!retry.tryBegin(item.mediaId, format)) return false

        mainScope.launch {
            // Let Media3 finish delivering the failed playback update before preparing again.
            yield()
            if (player !== exo || exo.playerError !== error || exo.currentMediaItem?.mediaId != item.mediaId ||
                queueManager.currentSnapshot.currentItem?.queueItemId != item.mediaId
            ) return@launch

            val local = item.localConfiguration
            val request = local?.uri?.toString()?.let(PlaybackStreamUri::decode)
            val source = local?.tag as? PlaybackAudioSourceObservation
            val position = audioDecoderRetryPosition(
                playerPositionMs = exo.currentPosition,
                request = request,
                routedToStream = source?.routedToStream == true,
                supportsTranscodeOffset = !currentSettings.offlineMode &&
                    serversById[queueItem.song.serverId]?.capabilities?.supportsTranscodeOffset == true,
            )
            val index = exo.currentMediaItemIndex
            withInternalMutation {
                audioAnalytics?.clear()
                val offsetSec = position.newTimeOffsetSec
                if (request != null && offsetSec != null) {
                    exo.replaceMediaItem(index, item.withStreamOffset(request, offsetSec))
                    seekController.commitServerOffsetSeek(offsetSec.toLong() * 1_000L)
                }
                // Media3 positions are playlist-window-relative, including clipped CUE windows.
                exo.seekTo(index, position.playerPositionMs)
                exo.prepare()
            }
            refreshUiState()
        }
        return true
    }

    private fun loadSnapshotIntoPlayer(
        snapshot: PlaybackQueueSnapshot,
        autoPlay: Boolean,
        prepareImmediately: Boolean,
    ) {
        val exo = player ?: return
        effects.cancelCrossfade()
        effects.resetCrossfadeAttempt()
        seekController.onTrackChanged(snapshot.currentItem?.queueItemId)
        val profile = activeTranscodeProfile()
        val mediaItems = snapshot.items.map { item ->
            buildMediaItemForQueueItem(item = item, profile = profile, timeOffsetSec = null)
        }
        val currentItem = snapshot.currentItem
        val currentId = currentItem?.queueItemId
        if (currentTrackMetadataOverlay?.queueItemId != currentId) {
            cancelLockscreenLyricsScheduler()
            latestExternalLyricsTrack = null
            latestExternalLyricsQueueItemId = null
            currentTrackMetadataOverlay = currentId?.let { CurrentTrackMetadataOverlay(queueItemId = it) }
        }
        withInternalMutation {
            audioAnalytics?.clear()
            decoderRetry?.onCurrentItem(currentId)
            exo.repeatMode = snapshot.repeatMode.toMedia3RepeatMode()
            if (mediaItems.isEmpty()) {
                exo.stop()
                exo.clearMediaItems()
            } else {
                val safeIndex = snapshot.currentIndex.coerceIn(0, mediaItems.lastIndex)
                val safePos = snapshot.positionMs.coerceAtLeast(0L)
                exo.setMediaItems(mediaItems, safeIndex, safePos)
                if (prepareImmediately) {
                    exo.prepare()
                }
                exo.playWhenReady = autoPlay
            }
        }
        if (currentItem != null) {
            val overlay = currentTrackMetadataOverlay?.takeIf { it.queueItemId == currentItem.queueItemId }
            if (overlay != null &&
                (overlay.artworkBytes != null || overlay.artworkUri != null ||
                    overlay.lyricInfoJson != null || overlay.lockscreenSubtitleOverride != null)
            ) {
                applyCurrentTrackMetadataOverlay(currentItem)
            }
        }
    }

    /** Reconcile by queue-entry ID and retain MediaItems that already exist. */
    private fun syncMediaItemsWithPlayer(snapshot: PlaybackQueueSnapshot, selectCurrent: Boolean = true) {
        val exo = player ?: return
        val currentId = snapshot.currentItem?.queueItemId
        val nextId = snapshot.items.getOrNull(snapshot.currentIndex + 1)?.queueItemId
        val playerNextId = (exo.currentMediaItemIndex + 1).takeIf { it in 0 until exo.mediaItemCount }
            ?.let { exo.getMediaItemAt(it).mediaId }
        if (exo.currentMediaItem?.mediaId != currentId || playerNextId != nextId) effects.cancelCrossfade()
        val desiredIds = snapshot.items.map { it.queueItemId }
        val existingIds = MutableList(exo.mediaItemCount) { exo.getMediaItemAt(it).mediaId }
        if (existingIds == desiredIds && (!selectCurrent || exo.currentMediaItem?.mediaId == currentId)) return
        val desiredSet = desiredIds.toHashSet()
        val profile = activeTranscodeProfile()
        withInternalMutation {
            if (desiredIds.isEmpty()) {
                exo.stop()
                exo.clearMediaItems()
                return@withInternalMutation
            }
            val removedCurrent = exo.currentMediaItem?.mediaId?.let { it !in desiredSet } == true
            for (index in existingIds.indices.reversed()) {
                if (existingIds[index] !in desiredSet) {
                    exo.removeMediaItem(index)
                    existingIds.removeAt(index)
                }
            }
            snapshot.items.forEachIndexed { index, item ->
                if (existingIds.getOrNull(index) == item.queueItemId) return@forEachIndexed
                val existingIndex = existingIds.indexOf(item.queueItemId)
                if (existingIndex >= 0) {
                    exo.moveMediaItem(existingIndex, index)
                    existingIds.add(index, existingIds.removeAt(existingIndex))
                } else {
                    exo.addMediaItems(index, listOf(buildMediaItemForQueueItem(item, profile, null)))
                    existingIds.add(index, item.queueItemId)
                }
            }
            if (selectCurrent && (exo.currentMediaItem?.mediaId != currentId ||
                    (removedCurrent && exo.playbackState == Player.STATE_ENDED))
            ) {
                exo.seekTo(snapshot.currentIndex, snapshot.positionMs)
            }
        }
    }

    private fun restoreFullStream(exo: ExoPlayer, id: String?): Boolean {
        val index = id?.let { exo.indexOfMediaId(it) } ?: return false
        if (index < 0) return false
        val item = exo.getMediaItemAt(index)
        val request = item.localConfiguration?.uri?.toString()?.let(PlaybackStreamUri::decode) ?: return false
        if (!request.isOffsetStream) return false
        withInternalMutation { exo.replaceMediaItem(index, item.withStreamOffset(request, null)) }
        return true
    }

    private fun onActiveTrackBecameCurrent(
        snapshot: PlaybackQueueSnapshot,
        recordHistory: Boolean,
    ) {
        val currentItem = snapshot.currentItem
        val currentId = currentItem?.queueItemId
        decoderRetry?.onCurrentItem(currentId)
        if (seekController.activeQueueItemId != currentId) {
            val previousId = seekController.activeQueueItemId
            seekController.onTrackChanged(currentId)
            effects.resetCrossfadeAttempt()
            player?.let { restoreFullStream(it, previousId) }
        }
        _uiState.update { it.copy(errorMessage = null) }
        effects.applyReplayGain(snapshot)
        notifySessionCustomLayout(snapshot)

        val song = currentItem?.song
        statusBarLyricsBridge.onTrackChanged(song?.title, song?.displayArtist)
        if (currentTrackMetadataOverlay?.queueItemId != currentId) {
            cancelLockscreenLyricsScheduler()
            latestExternalLyricsTrack = null
            latestExternalLyricsQueueItemId = null
            currentTrackMetadataOverlay = currentId?.let { CurrentTrackMetadataOverlay(queueItemId = it) }
        }
        if (song != null) {
            autoplayRadioController.recordPlayedSong(song.id)
            if (recordHistory && lastRecordedHistoryItemId != currentItem.queueItemId) {
                lastRecordedHistoryItemId = currentItem.queueItemId
                ioCoordinator.recordPlayHistory(song = song, durationPlayedMs = 0L)
            }
            fetchArtworkForCurrentTrack(currentItem)
            syncExternalLyricsForCurrentTrack()
        } else {
            cancelExternalLyricsObservation()
            cancelLockscreenLyricsScheduler()
        }

        maybeFetchAutoplayTracks(snapshot)
    }

    private fun fetchArtworkForCurrentTrack(queueItem: PlaybackQueueItem) {
        val expectedPlayer = player ?: return
        val previousArtworkJob = artworkFetchJob
        // Enter the shared artwork request before releasing the previous track's waiter.
        artworkFetchJob = mainScope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            val (artworkBytes, artworkUri) = artworkFetcher(queueItem.song)
            if (artworkBytes == null && artworkUri == null) return@launch

            if (player !== expectedPlayer || queueManager.currentSnapshot.currentItem?.queueItemId != queueItem.queueItemId) {
                return@launch
            }
            val baseOverlay = currentTrackMetadataOverlay
                ?.takeIf { it.queueItemId == queueItem.queueItemId }
                ?: CurrentTrackMetadataOverlay(queueItemId = queueItem.queueItemId)
            currentTrackMetadataOverlay = baseOverlay.copy(
                artworkBytes = artworkBytes,
                artworkUri = artworkUri,
            )
            applyCurrentTrackMetadataOverlay(queueItem)
        }
        previousArtworkJob?.cancel()
    }

    @MainThread
    private fun cancelExternalLyricsObservation() {
        externalLyricsJob?.cancel()
        externalLyricsJob = null
        externalLyricsQueueItemId = null
        externalLyricsAllowOnline = null
    }

    @MainThread
    private fun cancelLockscreenLyricsScheduler() {
        lockscreenLyricsJob?.cancel()
        lockscreenLyricsJob = null
    }

    @MainThread
    private fun clearPublishedLyricInfoIfNeeded(currentItem: PlaybackQueueItem, exo: ExoPlayer) {
        val existingOverlay = currentTrackMetadataOverlay?.takeIf { it.queueItemId == currentItem.queueItemId }
        if (existingOverlay != null && existingOverlay.hasPublishedLyricInfo) {
            // Explicit `noLyric: true` with a fresh revisioned `songId` clears ColorOS 17
            // OplusMediaDataManagerExImpl's same-track LyricData cache.
            val nextRev = nextLyricInfoRevision(exo, existingOverlay.lyricInfoRevision)
            val logicalNoLyric = ColorOsLyricInfoFormatter.formatNoLyric(
                song = currentItem.song,
                artistOverride = existingOverlay.lockscreenSubtitleOverride,
                revision = null,
            )
            val noLyricJson = ColorOsLyricInfoFormatter.formatNoLyric(
                song = currentItem.song,
                artistOverride = existingOverlay.lockscreenSubtitleOverride,
                revision = nextRev,
            )
            currentTrackMetadataOverlay = existingOverlay.copy(
                lyricInfoJson = noLyricJson,
                lyricInfoLogicalJson = logicalNoLyric,
                lyricInfoRevision = nextRev,
                hasPublishedLyricInfo = false,
            )
            applyCurrentTrackMetadataOverlay(currentItem)
        }
    }

    @MainThread
    private fun publishStatusBarLyricInfo(
        activeItem: PlaybackQueueItem,
        exo: ExoPlayer,
        track: LyricsTrack?,
        showTranslation: Boolean,
    ) {
        val baseOverlay = currentTrackMetadataOverlay
            ?.takeIf { it.queueItemId == activeItem.queueItemId }
            ?: CurrentTrackMetadataOverlay(queueItemId = activeItem.queueItemId)
        val logicalFormatted = ColorOsLyricInfoFormatter.format(
            song = activeItem.song,
            track = track,
            showTranslation = showTranslation,
            artistOverride = baseOverlay.lockscreenSubtitleOverride,
            revision = null,
        )
        val targetLogicalJson = logicalFormatted ?: if (baseOverlay.hasPublishedLyricInfo) {
            ColorOsLyricInfoFormatter.formatNoLyric(
                song = activeItem.song,
                artistOverride = baseOverlay.lockscreenSubtitleOverride,
                revision = null,
            )
        } else {
            null
        }
        if (targetLogicalJson == baseOverlay.lyricInfoLogicalJson) return

        val nextRev = nextLyricInfoRevision(exo, baseOverlay.lyricInfoRevision)
        val targetJson = if (logicalFormatted != null) {
            ColorOsLyricInfoFormatter.format(
                song = activeItem.song,
                track = track,
                showTranslation = showTranslation,
                artistOverride = baseOverlay.lockscreenSubtitleOverride,
                revision = nextRev,
            )
        } else if (targetLogicalJson != null) {
            ColorOsLyricInfoFormatter.formatNoLyric(
                song = activeItem.song,
                artistOverride = baseOverlay.lockscreenSubtitleOverride,
                revision = nextRev,
            )
        } else {
            null
        }

        currentTrackMetadataOverlay = baseOverlay.copy(
            lyricInfoJson = targetJson,
            lyricInfoLogicalJson = targetLogicalJson,
            lyricInfoRevision = nextRev,
            hasPublishedLyricInfo = logicalFormatted != null,
        )
        applyCurrentTrackMetadataOverlay(activeItem)
    }

    @MainThread
    private fun syncExternalLyricsForCurrentTrack(forceRestart: Boolean = false) {
        val currentItem = queueManager.currentSnapshot.currentItem
        val exo = player
        if (!currentSettings.statusBarLyricsEnabled && currentItem != null && exo != null) {
            clearPublishedLyricInfoIfNeeded(currentItem, exo)
        }

        val needsExternalLyrics = currentSettings.statusBarLyricsEnabled || currentSettings.lockscreenLyricsEnabled
        if (!needsExternalLyrics || currentItem == null || exo == null) {
            cancelExternalLyricsObservation()
            latestExternalLyricsTrack = null
            latestExternalLyricsQueueItemId = null
            syncLockscreenLyricsScheduler()
            return
        }

        val allowOnline = !currentSettings.offlineMode && hasNetwork
        if (!forceRestart &&
            externalLyricsJob?.isActive == true &&
            externalLyricsQueueItemId == currentItem.queueItemId &&
            externalLyricsAllowOnline == allowOnline
        ) {
            if (currentSettings.statusBarLyricsEnabled && latestExternalLyricsQueueItemId == currentItem.queueItemId) {
                publishStatusBarLyricInfo(
                    activeItem = currentItem,
                    exo = exo,
                    track = latestExternalLyricsTrack,
                    showTranslation = latestExternalLyricsShowTranslation,
                )
            }
            syncLockscreenLyricsScheduler()
            return
        }

        cancelExternalLyricsObservation()
        externalLyricsQueueItemId = currentItem.queueItemId
        externalLyricsAllowOnline = allowOnline
        val expectedPlayer = exo
        externalLyricsJob = mainScope.launch {
            externalLyricsSource.observeLyrics(currentItem.song, allowOnline).collectLatest { snapshot ->
                val stillEnabled = currentSettings.statusBarLyricsEnabled || currentSettings.lockscreenLyricsEnabled
                if (player !== expectedPlayer || !stillEnabled) return@collectLatest
                val activeItem = queueManager.currentSnapshot.currentItem ?: return@collectLatest
                if (activeItem.queueItemId != currentItem.queueItemId) return@collectLatest

                latestExternalLyricsTrack = snapshot.track
                latestExternalLyricsQueueItemId = activeItem.queueItemId
                latestExternalLyricsShowTranslation = snapshot.showTranslation

                if (currentSettings.statusBarLyricsEnabled) {
                    publishStatusBarLyricInfo(
                        activeItem = activeItem,
                        exo = expectedPlayer,
                        track = snapshot.track,
                        showTranslation = snapshot.showTranslation,
                    )
                }
                syncLockscreenLyricsScheduler()
            }
        }
    }

    @MainThread
    private fun syncLockscreenLyricsScheduler() {
        cancelLockscreenLyricsScheduler()
        val exo = player
        val currentItem = queueManager.currentSnapshot.currentItem
        val track = latestExternalLyricsTrack?.takeIf {
            currentItem != null && latestExternalLyricsQueueItemId == currentItem.queueItemId && it.isSynced
        }
        val canRun = currentSettings.lockscreenLyricsEnabled &&
            isDeviceInteractive &&
            isDeviceKeyguardLocked &&
            exo != null &&
            exo.isPlaying &&
            currentItem != null &&
            track != null

        if (!canRun) {
            if (currentItem != null) {
                updateLockscreenSubtitleOverride(currentItem, displayText = null)
            }
            return
        }

        val activeExo = exo
        val activeItem = currentItem
        lockscreenLyricsJob = mainScope.launch(start = CoroutineStart.UNDISPATCHED) {
            while (isActive) {
                val liveExo = player?.takeIf { it === activeExo && it.isPlaying } ?: break
                val liveItem = queueManager.currentSnapshot.currentItem
                    ?.takeIf { it.queueItemId == activeItem.queueItemId } ?: break
                val liveTrack = latestExternalLyricsTrack
                    ?.takeIf { latestExternalLyricsQueueItemId == liveItem.queueItemId && it.isSynced } ?: break
                if (!currentSettings.lockscreenLyricsEnabled || !isDeviceInteractive || !isDeviceKeyguardLocked) {
                    break
                }

                val posMs = currentEffectivePositionMs(liveExo, liveItem.song)
                val speed = liveExo.playbackParameters.speed
                val frame = resolveLockscreenLyricFrame(
                    track = liveTrack,
                    positionMs = posMs,
                    playbackSpeed = speed,
                )
                updateLockscreenSubtitleOverride(liveItem, frame.displayText)

                val delayMs = frame.nextTransitionDelayMs ?: break
                delay(delayMs)
            }
        }
    }

    @MainThread
    private fun updateLockscreenSubtitleOverride(queueItem: PlaybackQueueItem, displayText: String?) {
        val baseOverlay = currentTrackMetadataOverlay
            ?.takeIf { it.queueItemId == queueItem.queueItemId }
            ?: CurrentTrackMetadataOverlay(queueItemId = queueItem.queueItemId)
        if (baseOverlay.lockscreenSubtitleOverride == displayText) return

        var updatedLyricInfoJson = baseOverlay.lyricInfoJson
        var updatedLyricInfoLogicalJson = baseOverlay.lyricInfoLogicalJson
        var updatedLyricInfoRevision = baseOverlay.lyricInfoRevision
        if (currentSettings.statusBarLyricsEnabled &&
            baseOverlay.hasPublishedLyricInfo &&
            latestExternalLyricsQueueItemId == queueItem.queueItemId
        ) {
            val logicalFormatted = ColorOsLyricInfoFormatter.format(
                song = queueItem.song,
                track = latestExternalLyricsTrack,
                showTranslation = latestExternalLyricsShowTranslation,
                artistOverride = displayText,
                revision = null,
            )
            if (logicalFormatted != null && logicalFormatted != baseOverlay.lyricInfoLogicalJson) {
                val nextRev = nextLyricInfoRevision(player, baseOverlay.lyricInfoRevision)
                val revisioned = ColorOsLyricInfoFormatter.format(
                    song = queueItem.song,
                    track = latestExternalLyricsTrack,
                    showTranslation = latestExternalLyricsShowTranslation,
                    artistOverride = displayText,
                    revision = nextRev,
                )
                if (revisioned != null) {
                    updatedLyricInfoJson = revisioned
                    updatedLyricInfoLogicalJson = logicalFormatted
                    updatedLyricInfoRevision = nextRev
                }
            }
        }

        currentTrackMetadataOverlay = baseOverlay.copy(
            lyricInfoJson = updatedLyricInfoJson,
            lyricInfoLogicalJson = updatedLyricInfoLogicalJson,
            lyricInfoRevision = updatedLyricInfoRevision,
            lockscreenSubtitleOverride = displayText,
        )
        applyCurrentTrackMetadataOverlay(queueItem)
    }

    @MainThread
    private fun applyCurrentTrackMetadataOverlay(queueItem: PlaybackQueueItem) {
        val exo = player ?: return
        if (queueManager.currentSnapshot.currentItem?.queueItemId != queueItem.queueItemId) return
        val index = exo.currentMediaItemIndex
        val existing = exo.currentMediaItem ?: return
        if (existing.mediaId != queueItem.queueItemId) return

        val overlay = currentTrackMetadataOverlay
            ?.takeIf { it.queueItemId == queueItem.queueItemId }
            ?: CurrentTrackMetadataOverlay(queueItemId = queueItem.queueItemId)
        val updatedMetadata = songMetadataBuilder(
            queueItem.song,
            overlay.artworkBytes,
            overlay.artworkUri,
            overlay.lyricInfoJson,
            overlay.lyricInfoRevision,
            overlay.lockscreenSubtitleOverride,
        )
        val updatedItem = existing.buildUpon()
            .setMediaMetadata(updatedMetadata)
            .build()

        withInternalMutation {
            // Media3 updates MediaMetadata in-place when URI & localConfiguration are unchanged.
            exo.replaceMediaItem(index, updatedItem)
        }
    }

    private fun nextLyricInfoRevision(exo: ExoPlayer?, currentOverlayRevision: Int?): Int {
        val itemDiscCount = exo?.currentMediaItem?.mediaMetadata?.totalDiscCount
        val playerDiscCount = exo?.mediaMetadata?.totalDiscCount
        val baseline = maxOf(
            LYRIC_INFO_REVISION_BASE,
            currentOverlayRevision ?: LYRIC_INFO_REVISION_BASE,
            itemDiscCount ?: LYRIC_INFO_REVISION_BASE,
            playerDiscCount ?: LYRIC_INFO_REVISION_BASE,
        )
        return baseline + 1
    }

    private fun cancelAutoplayFetch() {
        autoplayFetchJob?.cancel()
        autoplayFetchJob = null
        autoplaySeedItemId = null
    }

    private fun maybeFetchAutoplayTracks(snapshot: PlaybackQueueSnapshot) {
        val exo = player ?: return
        val seed = snapshot.currentItem
        if (seed?.queueItemId != autoplaySeedItemId) cancelAutoplayFetch()
        if (seed == null || currentSettings.offlineMode || seed.song.serverId.isLocalFolderId ||
            !autoplayRadioController.shouldFetchMore(snapshot)
        ) {
            cancelAutoplayFetch()
            return
        }
        if (autoplayFetchJob?.isActive == true) return
        autoplaySeedItemId = seed.queueItemId
        val generation = sessionGeneration

        autoplayFetchJob = mainScope.launch {
            val fetched = autoplayRadioController.fetchNextAutoplayTracks(
                snapshot = snapshot,
                count = AutoplayRadioController.DEFAULT_BATCH_SIZE,
            )
            ensureActive()
            val latest = queueManager.currentSnapshot
            if (player !== exo || sessionGeneration != generation || currentSettings.offlineMode ||
                latest.currentItem?.queueItemId != seed.queueItemId || exo.currentMediaItem?.mediaId != seed.queueItemId ||
                !autoplayRadioController.shouldFetchMore(latest) || exo.mediaItemCount != latest.items.size ||
                latest.items.indices.any { exo.getMediaItemAt(it).mediaId != latest.items[it].queueItemId }
            ) return@launch

            val existingIds = latest.items.mapTo(HashSet()) { it.song.serverId to it.song.id }
            val additions = fetched.filter { it.serverId == seed.song.serverId && existingIds.add(it.serverId to it.id) }
            if (additions.isEmpty()) return@launch
            val updated = queueManager.appendAutoplaySongs(additions)
            val profile = activeTranscodeProfile()
            val mediaItems = updated.items.drop(latest.items.size).map { buildMediaItemForQueueItem(it, profile, null) }
            withInternalMutation { exo.addMediaItems(mediaItems) }
            persistSnapshotAsync(updated)
            if (exo.playbackState == Player.STATE_ENDED && exo.playWhenReady && exo.playerError == null) {
                // Media3 can remain ENDED after appending to an exhausted playlist.
                exo.seekTo(exo.currentMediaItemIndex + 1, 0L)
            }
            refreshUiState()
        }
    }

    private fun startProgressTicker() {
        if (progressTickerJob?.isActive == true) return
        progressTickerJob = mainScope.launch {
            while (isActive) {
                val exo = player?.takeIf { it.isPlaying } ?: break
                val snapshot = queueManager.currentSnapshot
                queueManager.updatePositionMs(currentEffectivePositionMs(exo, snapshot.currentItem?.song))
                val scrobbleDelayMs = if (!isInternalMutation && scrobblePosition(exo) != null) {
                    sampleScrobblePlayback(exo)
                    val song = snapshot.currentItem?.song
                    if (song != null && !song.serverId.isLocalFolderId && !scrobbleTracker.hasSubmittedCurrentTrack) {
                        val thresholdMs = ScrobbleTracker.computeSubmissionThresholdMs(resolveDurationMs(exo, song))
                        (thresholdMs - scrobbleTracker.currentAccumulatedListenMs).coerceAtLeast(PROGRESS_POLL_INTERVAL_MS)
                    } else null
                } else null
                val crossfadeDelayMs = evaluateCrossfade(exo, snapshot)
                val nowElapsed = elapsedRealtimeMsProvider()
                val foreground = _uiState.value.isConnected && isScreenInteractive()
                val needsBackgroundLinePolling = currentSettings.statusBarLyricsEnabled && !isOplusNativeLyricsPlatform
                if (foreground || needsBackgroundLinePolling) {
                    val refreshTelemetry = foreground && nowElapsed - lastTelemetryRefreshElapsedMs >= TELEMETRY_POLL_INTERVAL_MS
                    refreshUiState(progressOnly = !refreshTelemetry)
                }

                if (nowElapsed - lastPersistedPositionElapsedMs >= POSITION_PERSIST_INTERVAL_MS) {
                    lastPersistedPositionElapsedMs = nowElapsed
                    flushPositionAsync()
                }
                val progressDelayMs = when {
                    foreground -> PROGRESS_POLL_INTERVAL_MS
                    needsBackgroundLinePolling -> BACKGROUND_LYRICS_INTERVAL_MS
                    else -> POSITION_PERSIST_INTERVAL_MS
                }
                val persistDelayMs = (POSITION_PERSIST_INTERVAL_MS - (nowElapsed - lastPersistedPositionElapsedMs))
                    .coerceAtLeast(1L)
                val nextDelayMs = minOf(
                    progressDelayMs,
                    persistDelayMs,
                    crossfadeDelayMs ?: progressDelayMs,
                    scrobbleDelayMs ?: progressDelayMs,
                )
                withTimeoutOrNull(nextDelayMs) {
                    progressWakeups.receive()
                }
            }
        }
    }

    private fun wakeProgressTicker() {
        if (progressTickerJob?.isActive == true) progressWakeups.trySend(Unit)
    }

    private fun stopProgressTicker() {
        progressTickerJob?.cancel()
        progressTickerJob = null
        progressWakeups.tryReceive()
    }

    private fun evaluateCrossfade(exo: ExoPlayer, snapshot: PlaybackQueueSnapshot): Long? {
        if (!effects.canEvaluateCrossfade) return null
        val periodIndex = exo.currentPeriodIndex
        val timeline = exo.currentTimeline
        if (periodIndex !in 0 until timeline.periodCount) return null
        val period = timeline.getPeriod(periodIndex, Timeline.Period())
        if (period.durationUs == C.TIME_UNSET ||
            timeline.getWindow(period.windowIndex, Timeline.Window()).lastPeriodIndex != periodIndex
        ) return null
        val periodEndMs = (period.durationUs - period.positionInWindowUs) / 1_000L
        fun targetIndex(transition: CrossfadeTransition): Int? {
            val latest = queueManager.currentSnapshot
            val index = exo.currentMediaItemIndex + 1
            return index.takeIf {
                player === exo && exo.isPlaying && latest.currentItem?.queueItemId == transition.currentId &&
                    exo.currentMediaItem?.mediaId == transition.currentId &&
                    latest.items.getOrNull(latest.currentIndex + 1)?.queueItemId == transition.nextId &&
                    it in 0 until exo.mediaItemCount && exo.getMediaItemAt(it).mediaId == transition.nextId
            }
        }
        return effects.maybeCrossfade(
            snapshot = snapshot,
            remainingMs = periodEndMs - exo.currentPosition,
            mediaItemForId = { id -> exo.indexOfMediaId(id).takeIf { it >= 0 }?.let(exo::getMediaItemAt) },
            isStillCurrent = { targetIndex(it) != null },
            onComplete = handoff@{ transition, handoffPositionMs ->
                val index = targetIndex(transition) ?: return@handoff
                val latest = queueManager.currentSnapshot
                queueManager.skipToIndex(latest.currentIndex + 1)
                val updated = queueManager.updatePositionMs(handoffPositionMs)
                withInternalMutation {
                    exo.seekTo(index, handoffPositionMs)
                    exo.play()
                }
                onActiveTrackBecameCurrent(updated, recordHistory = true)
                persistSnapshotAsync(updated)
                refreshUiState(forceSnapClock = true)
            },
        )
    }

    private fun cancelPendingRestore() {
        restoreJob?.cancel()
        restoreJob = null
        activeRestoreRequest = null
    }

    private fun markUserQueueMutation() {
        queueMutationGeneration++
        cancelPendingRestore()
    }

    private fun isRestoreRequestStillValid(request: QueueRestoreRequest): Boolean =
        activeServerId == request.serverId &&
            sessionGeneration == request.sessionGeneration &&
            queueMutationGeneration == request.queueMutationGeneration &&
            queueManager.currentSnapshot.items.isEmpty() &&
            pendingServiceActions.isEmpty()

    private fun launchQueueRestoreIfNeeded(serverId: ServerId) {
        if (activeServerId != serverId) return
        if (queueManager.currentSnapshot.items.isNotEmpty() || pendingServiceActions.isNotEmpty()) return
        val request = QueueRestoreRequest(
            serverId = serverId,
            sessionGeneration = sessionGeneration,
            queueMutationGeneration = queueMutationGeneration,
        )
        if (activeRestoreRequest == request && restoreJob?.let { !it.isCompleted && !it.isCancelled } == true) {
            return
        }
        cancelPendingRestore()
        activeRestoreRequest = request
        lateinit var launched: Job
        launched = mainScope.launch(start = CoroutineStart.LAZY) {
            try {
                restorePersistedQueue(request)
            } finally {
                if (restoreJob === launched) {
                    restoreJob = null
                    activeRestoreRequest = null
                }
            }
        }
        restoreJob = launched
        launched.start()
    }

    private suspend fun restorePersistedQueue(request: QueueRestoreRequest) {
        if (!isRestoreRequestStillValid(request)) return
        val restored = try {
            queuePersistenceWriter.loadQueueSnapshot(request.serverId)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        } ?: return

        if (restored.items.isEmpty() || !isRestoreRequestStillValid(request)) return
        if (restored.items.any { it.song.serverId != request.serverId }) return

        queueManager.restoreSnapshot(restored)
        seekController.onTrackChanged(restored.currentItem?.queueItemId)
        effects.applyReplayGain(restored)
        if (player != null) {
            loadSnapshotIntoPlayer(snapshot = restored, autoPlay = false, prepareImmediately = false)
            syncExternalLyricsForCurrentTrack(forceRestart = true)
        }
        notifySessionCustomLayout(restored)
        refreshUiState()
    }

    private fun buildMediaItemForQueueItem(
        item: PlaybackQueueItem,
        profile: TranscodeProfile,
        timeOffsetSec: Int?,
    ): MediaItem {
        mediaItemFactory?.let { return it(item, profile, timeOffsetSec) }
        val song = item.song
        val supportsTranscodeOffset = serversById[song.serverId]
            ?.capabilities
            ?.supportsTranscodeOffset == true
        val isTranscoded = !profile.isOriginalStream
        val estimateContentLength = profile.estimateContentLength ||
            TranscodeOffsetSeekController.shouldEstimateContentLength(
                isTranscodedStream = isTranscoded,
                supportsTranscodeOffset = supportsTranscodeOffset,
            )

        return mediaMetadataMapper.buildMediaItem(
            queueItem = item,
            transcodeProfile = profile,
            timeOffsetSec = timeOffsetSec,
            estimateContentLength = estimateContentLength,
        )
    }

    private fun activeTranscodeProfile(): TranscodeProfile =
        networkStreamPolicy.currentProfile(currentSettings)

    private fun currentEffectivePositionMs(exo: ExoPlayer?, song: Song?): Long {
        val snapshot = queueManager.currentSnapshot
        if (exo == null ||
            exo.playbackState == Player.STATE_IDLE ||
            exo.currentMediaItem?.mediaId != snapshot.currentItem?.queueItemId
        ) {
            return snapshot.positionMs
        }
        val durationMs = resolveDurationMs(exo, song)
        if (exo.currentMediaItem?.mediaId != seekController.activeQueueItemId) {
            return exo.currentPosition.coerceAtLeast(0L)
        }
        return seekController.resolveEffectivePositionMs(
            playerPositionMs = exo.currentPosition.coerceAtLeast(0L),
            totalDurationMs = durationMs,
        )
    }

    private fun resolveDurationMs(exo: Player?, song: Song?): Long {
        val currentId = queueManager.currentSnapshot.currentItem?.queueItemId
        val exoDuration = exo?.takeIf { it.currentMediaItem?.mediaId == currentId }?.duration?.takeIf { it > 0L }
        val baseOffsetMs = if (seekController.activeQueueItemId == currentId) seekController.seekBaseOffsetMs else 0L
        return exoDuration?.let { baseOffsetMs + it } ?: (song?.durationMs ?: 0L)
    }

    private fun ExoPlayer.indexOfMediaId(id: String): Int =
        (0 until mediaItemCount).firstOrNull { getMediaItemAt(it).mediaId == id } ?: -1

    private fun Timeline.mediaIdForPeriod(uid: Any): String? {
        val index = getIndexOfPeriod(uid)
        if (index !in 0 until periodCount) return null
        val windowIndex = getPeriod(index, Timeline.Period()).windowIndex
        return getWindow(windowIndex, Timeline.Window()).mediaItem.mediaId
    }

    private fun MediaItem.withStreamOffset(request: PlaybackStreamRequest, offsetSec: Int?): MediaItem {
        val updated = request.copy(timeOffsetSec = offsetSec)
        return buildUpon()
            .setUri(PlaybackStreamUri.encode(updated))
            .setCustomCacheKey(updated.cacheKey.takeUnless { updated.isOffsetStream })
            .setTag(PlaybackAudioSourceObservation())
            .build()
    }

    private fun buildActiveStreamSpec(
        song: Song?,
        profile: TranscodeProfile,
        audioTelemetry: PlaybackAudioTelemetry? = null,
    ): AudioStreamSpec? {
        if (song == null) return null
        val effectiveProfile = effectiveSourceProfile(profile, song.serverId.isLocalFolderId, audioTelemetry)
        val isTranscoded = !effectiveProfile.isOriginalStream
        val observedOriginalInput = audioTelemetry?.input?.takeIf {
            song.serverId.isLocalFolderId || audioTelemetry.isSourceOriginal == true
        }
        val effectiveSourceFormat = song.audioFormat.takeUnless { it == AudioFormat.UNKNOWN }
            ?: observedOriginalInput?.mimeType?.let { AudioFormat.fromSuffixOrMime(suffix = null, contentType = it) }
            ?: AudioFormat.UNKNOWN
        val activeFormat = if (isTranscoded) effectiveProfile.format else effectiveSourceFormat
        val observedAudioBitRateKbps = AudioFormat.bpsToRoundedKbps(
            (if (isTranscoded) audioTelemetry?.input?.bitrateBps else observedOriginalInput?.bitrateBps)?.toLong(),
        )
        val activeBitRate = if (isTranscoded && effectiveProfile.maxBitRateKbps > 0) {
            observedAudioBitRateKbps ?: effectiveProfile.maxBitRateKbps
        } else {
            observedAudioBitRateKbps ?: song.bitRateKbps
        }
        val isDolbyAtmos = !isTranscoded && (
            song.isDolbyAtmos ||
                com.amplayer.navidrome.core.model.DolbyAtmosCodecMatcher.isDolbyAtmos(
                    contentType = observedOriginalInput?.mimeType,
                    codecs = observedOriginalInput?.codecs,
                )
            )
        val effectiveBitDepth = observedOriginalInput?.bitDepth ?: song.bitDepth
        val effectiveSampleRateHz = observedOriginalInput?.sampleRateHz ?: song.samplingRateHz
        val badge = AudioQualityBadge.resolve(
            sourceFormat = effectiveSourceFormat,
            bitRateKbps = activeBitRate,
            bitDepth = effectiveBitDepth,
            samplingRateHz = effectiveSampleRateHz,
            activeTranscodeProfile = effectiveProfile,
            isDolbyAtmos = isDolbyAtmos,
            isLosslessSource = effectiveSourceFormat.isLossless ||
                AudioFormat.isAdditionalLossless(song.suffix, observedOriginalInput?.mimeType ?: song.contentType),
        )
        return AudioStreamSpec(
            sourceFormat = effectiveSourceFormat,
            activeFormat = activeFormat,
            bitRateKbps = activeBitRate,
            bitDepth = if (isTranscoded) null else effectiveBitDepth,
            samplingRateHz = if (isTranscoded) null else effectiveSampleRateHz,
            channelCount = observedOriginalInput?.channelCount ?: song.channelCount,
            fileSizeBytes = song.sizeBytes.takeIf { it > 0L },
            isTranscoded = isTranscoded,
            appliedReplayGainDb = effects.appliedReplayGainDb,
            badge = badge,
        )
    }

    private fun refreshUiState(forceSnapClock: Boolean = false, progressOnly: Boolean = false) {
        if (forceSnapClock) wakeProgressTicker()
        val snapshot = queueManager.currentSnapshot
        val exo = player
        val currentSong = snapshot.currentItem?.song
        val durationMs = resolveDurationMs(exo, currentSong)
        val nowNanos = elapsedRealtimeNanosProvider()
        val positionMs = if (!progressOnly && exo != null && exo.playbackState != Player.STATE_IDLE) {
            currentEffectivePositionMs(exo, currentSong)
        } else {
            snapshot.positionMs
        }
        val isPlayingNow = exo?.isPlaying == true
        val isBufferingNow = exo?.playbackState == Player.STATE_BUFFERING
        positionInterpolator.updateAnchor(
            positionMs = positionMs,
            nowNanos = nowNanos,
            isPlaying = isPlayingNow,
            isBuffering = isBufferingNow,
            playbackSpeed = effects.effectiveSpeed,
            durationMs = durationMs,
            trackKey = "${snapshot.currentItem?.queueItemId.orEmpty()}_${currentSong?.serverId?.value.orEmpty()}_${currentSong?.id.orEmpty()}",
            forceSnap = forceSnapClock,
        )

        if (progressOnly) {
            _uiState.update { it.copy(positionMs = positionMs, durationMs = durationMs, queueSnapshot = snapshot) }
            return
        }
        lastTelemetryRefreshElapsedMs = elapsedRealtimeMsProvider()
        val profile = activeTranscodeProfile()
        val audioTelemetry = exo?.let { audioAnalytics?.snapshot(it, snapshot.currentItem?.queueItemId) }

        _uiState.update { prev ->
            prev.copy(
                currentSong = currentSong,
                isPlaying = isPlayingNow,
                isBuffering = isBufferingNow,
                positionMs = positionMs,
                durationMs = durationMs,
                queueSnapshot = snapshot,
                activeStreamSpec = buildActiveStreamSpec(currentSong, profile, audioTelemetry),
                audioTelemetry = audioTelemetry,
                isMeteredNetwork = networkStreamPolicy.isMetered.value,
                activeTranscodeProfile = profile,
                sleepTimerState = sleepTimerController.state.value,
                playbackSpeed = currentSettings.playbackSpeed,
                lockPitch = currentSettings.lockPitch,
                eqState = audioEffectsManager.state.value,
                offlineMode = currentSettings.offlineMode,
                statusBarLyricsEnabled = currentSettings.statusBarLyricsEnabled,
                lockscreenLyricsEnabled = currentSettings.lockscreenLyricsEnabled,
                directBypass = currentSettings.directBypass,
                outputBackendPreference = currentSettings.outputBackendPreference,
                dsdOutputMode = currentSettings.dsdOutputMode,
                bufferProfile = currentSettings.bufferProfile,
                dspSettings = currentSettings.dspSettings,
                perDeviceProfilesEnabled = currentSettings.perDeviceProfilesEnabled,
                perDeviceProfiles = currentSettings.perDeviceProfiles,
                activeDeviceCategory = lastObservedDeviceCategory ?: PlaybackOutputRoutes.activeCategory.value,
            )
        }
    }

    private fun notifySessionCustomLayout(snapshot: PlaybackQueueSnapshot) {
        sessionLayoutUpdater?.invoke(
            snapshot.currentItem?.song?.isStarred == true,
            snapshot.repeatMode,
        )
    }

    private fun persistSnapshotAsync(snapshot: PlaybackQueueSnapshot) {
        val serverId = snapshot.currentItem?.song?.serverId
            ?: snapshot.items.firstOrNull()?.song?.serverId
            ?: activeServerId
            ?: return
        queuePersistenceWriter.enqueueSnapshot(serverId = serverId, snapshot = snapshot)
    }

    private fun flushPositionAsync() {
        val snapshot = queueManager.currentSnapshot
        val currentSong = snapshot.currentItem?.song ?: return
        if (snapshot.currentIndex < 0) return
        val positionMs = currentEffectivePositionMs(player, currentSong)
        queueManager.updatePositionMs(positionMs)
        queuePersistenceWriter.enqueuePosition(
            serverId = currentSong.serverId,
            currentIndex = snapshot.currentIndex,
            positionMs = positionMs,
        )
    }

    private inline fun runWithPlayer(crossinline block: () -> Unit) {
        mainScope.launch {
            if (player != null) {
                block()
            } else {
                pendingServiceActions.addLast { block() }
            }
        }
    }

    private inline fun runQueueMutationWithPlayer(crossinline block: () -> Unit) {
        mainScope.launch {
            markUserQueueMutation()
            if (player != null) {
                block()
            } else {
                pendingServiceActions.addLast { block() }
            }
        }
    }

    private fun settlePlaybackInterruption() {
        val exo = player ?: return
        if (!isInternalMutation && !exo.isPlaying && scrobblePosition(exo) != null) {
            sampleScrobblePlayback(exo)
        }
    }

    private fun scrobblePosition(exo: Player): Long? {
        val trackedId = scrobbleQueueItemId ?: return null
        return exo.currentPosition.takeIf { exo.currentMediaItem?.mediaId == trackedId }
    }

    private fun endScrobbleTrack(finalPositionMs: Long? = null) {
        scrobbleTracker.onTrackEnded(finalPositionMs)
        scrobbleQueueItemId = null
    }

    private fun syncScrobblePlayback(exo: Player, rebasePosition: Boolean = false) {
        val item = queueManager.currentSnapshot.currentItem
        if (item == null || exo.currentMediaItem?.mediaId != item.queueItemId ||
            exo.playbackState == Player.STATE_IDLE || exo.playbackState == Player.STATE_ENDED
        ) {
            endScrobbleTrack(scrobblePosition(exo))
            return
        }
        if (scrobbleQueueItemId != item.queueItemId) {
            scrobbleTracker.onTrackSelected(item.song)
            scrobbleQueueItemId = item.queueItemId
        }
        sampleScrobblePlayback(exo, rebasePosition)
    }

    private fun sampleScrobblePlayback(exo: Player, rebasePosition: Boolean = false) {
        val song = queueManager.currentSnapshot.currentItem?.song ?: return
        scrobbleTracker.onPlaybackSample(
            positionMs = exo.currentPosition,
            isPlaying = exo.isPlaying,
            wantsPlayback = exo.playWhenReady && exo.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE,
            durationMs = resolveDurationMs(exo, song),
            speed = exo.playbackParameters.speed,
            rebasePosition = rebasePosition,
        )
    }

    private inline fun withInternalMutation(block: () -> Unit) {
        if (isInternalMutation) {
            block()
            return
        }
        val exo = player
        // A mutation can temporarily replace the current source (e.g. transcode offset seek).
        exo?.let(::scrobblePosition)?.let { positionMs ->
            scrobbleTracker.onPositionDiscontinuity(positionMs, positionMs)
        }
        isInternalMutation = true
        try {
            block()
        } finally {
            isInternalMutation = false
            if (exo != null) syncScrobblePlayback(exo, rebasePosition = true)
        }
    }

    private fun RepeatMode.toMedia3RepeatMode(): Int = when (this) {
        RepeatMode.OFF -> Player.REPEAT_MODE_OFF
        RepeatMode.ALL -> Player.REPEAT_MODE_ALL
        RepeatMode.ONE -> Player.REPEAT_MODE_ONE
    }

    private fun Int.toDomainRepeatMode(): RepeatMode = when (this) {
        Player.REPEAT_MODE_ALL -> RepeatMode.ALL
        Player.REPEAT_MODE_ONE -> RepeatMode.ONE
        else -> RepeatMode.OFF
    }

    companion object {
        private const val PROGRESS_POLL_INTERVAL_MS: Long = 250L
        private const val BACKGROUND_LYRICS_INTERVAL_MS: Long = 1_000L
        private const val TELEMETRY_POLL_INTERVAL_MS: Long = 2_000L
        private const val POSITION_PERSIST_INTERVAL_MS: Long = 5_000L
        private const val PREVIOUS_RESTART_THRESHOLD_MS: Long = 3_000L
        private const val LYRIC_INFO_REVISION_BASE: Int = 10_000
    }
}
