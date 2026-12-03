package com.amplayer.navidrome.core.playback

import android.content.Intent
import android.media.AudioManager
import android.os.SystemClock
import androidx.annotation.MainThread
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.ExoPlayer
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
import com.amplayer.navidrome.core.playback.cache.PlaybackStreamUri
import com.amplayer.navidrome.core.playback.download.OfflineDownloadManager
import com.amplayer.navidrome.core.playback.download.StreamCacheController
import com.amplayer.navidrome.core.playback.dsp.AudioEffectsManager
import com.amplayer.navidrome.core.playback.dsp.EqPreset
import com.amplayer.navidrome.core.playback.dsp.EqualizerState
import com.amplayer.navidrome.core.playback.dsp.PlaybackEffectsCoordinator
import com.amplayer.navidrome.core.playback.lyrics.StatusBarLyricsBridge
import com.amplayer.navidrome.core.playback.media.MediaMetadataMapper
import com.amplayer.navidrome.core.playback.network.NetworkStreamPolicy
import com.amplayer.navidrome.core.playback.output.PerDeviceProfileCoordinator
import com.amplayer.navidrome.core.playback.queue.DualTierQueueManager
import com.amplayer.navidrome.core.playback.stream.TranscodeOffsetSeekController
import com.amplayer.navidrome.core.playback.stream.TranscodeSeekPlan
import com.amplayer.navidrome.core.playback.sync.OfflineSyncScheduler
import com.amplayer.navidrome.core.playback.sync.ScrobbleTracker
import com.amplayer.navidrome.core.playback.sync.StarSyncManager
import com.amplayer.navidrome.core.playback.timer.SleepTimerController
import com.amplayer.navidrome.core.playback.timer.SleepTimerState
import com.amplayer.navidrome.core.subsonic.ServerRepository
import kotlinx.collections.immutable.ImmutableList
import kotlinx.coroutines.CancellationException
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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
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
    mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val elapsedRealtimeNanosProvider: () -> Long = SystemClock::elapsedRealtimeNanos,
    private val elapsedRealtimeMsProvider: () -> Long = SystemClock::elapsedRealtime,
    private val mediaItemFactory: ((PlaybackQueueItem, TranscodeProfile, Int?) -> MediaItem)? = null,
    queuePersistenceErrorLogger: ((operation: String, error: Throwable) -> Unit)? = null,
    private val audioManager: AudioManager? = null,
) {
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
    private var artworkFetchJob: Job? = null
    private var autoplayFetchJob: Job? = null
    private var autoplaySeedItemId: String? = null
    private val positionInterpolator = PlaybackPositionInterpolator()

    fun currentInterpolatedPositionMs(): Long =
        positionInterpolator.currentPositionMs(elapsedRealtimeNanosProvider())

    internal fun releaseForTesting() {
        mainScope.cancel()
        ioScope.cancel()
    }

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (!isPlaying) {
                effects.cancelCrossfade()
                settlePlaybackInterruption()
            }
            statusBarLyricsBridge.onPlaybackStateChanged(isPlaying)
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
            if (playbackState == Player.STATE_IDLE) audioAnalytics?.clear()
            if (!isInternalMutation && (playbackState == Player.STATE_IDLE || playbackState == Player.STATE_ENDED)) {
                endScrobbleTrack(player?.let(::scrobblePosition))
            }
            if (playbackState == Player.STATE_ENDED) {
                effects.cancelCrossfade()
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
            refreshUiState()
        }

        override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
            val shouldSnapClock = reason == Player.DISCONTINUITY_REASON_SEEK ||
                reason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT ||
                reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION
            if (shouldSnapClock) {
                if (!isInternalMutation) effects.cancelCrossfade()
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
            if (!isInternalMutation) syncScrobblePlayback(player)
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
            val newIndex = exo.currentMediaItemIndex
            val snapshot = queueManager.currentSnapshot
            if (newIndex in snapshot.items.indices && newIndex != snapshot.currentIndex) {
                val updated = queueManager.skipToIndex(newIndex)
                onActiveTrackBecameCurrent(updated, recordHistory = true)
                persistSnapshotAsync(updated)
            } else {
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
            effects.cancelCrossfade()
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
                    errorMessage = if (retrying) null else error.localizedMessage ?: error.errorCodeName,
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
                if (updated.offlineMode) autoplayFetchJob?.cancel()
                effects.updateSettings(updated, queueManager.currentSnapshot)
                statusBarLyricsBridge.setEnabled(updated.statusBarLyricsEnabled)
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
                effects.onSleepTimerChanged(timerState)
                _uiState.update { it.copy(sleepTimerState = timerState) }
            }
        }

        mainScope.launch {
            audioEffectsManager.state.collectLatest { eq ->
                effects.onEqualizerStateChanged(eq)
                _uiState.update { it.copy(eqState = eq) }
            }
        }

        mainScope.launch {
            networkStreamPolicy.isMetered.collectLatest {
                refreshUiState()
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
        onSessionLayoutChanged: (isStarred: Boolean, repeatMode: RepeatMode) -> Unit,
    ) {
        attachJob?.cancel()
        attachJob = mainScope.launch {
            initialSettingsApplied.await()
            endScrobbleTrack(player?.let(::scrobblePosition))
            stopProgressTicker()
            player?.removeListener(playerListener)
            this@PlaybackEngine.audioAnalytics?.onTelemetryChanged = null
            val exoPlayer = primary.player
            player = exoPlayer
            this@PlaybackEngine.audioAnalytics = audioAnalytics
            audioAnalytics?.onTelemetryChanged = ::refreshUiState
            this@PlaybackEngine.decoderRetry = decoderRetry
            sessionLayoutUpdater = onSessionLayoutChanged
            effects.attach(primary, secondaryPlayerFactory, queueManager.currentSnapshot)
            exoPlayer.addListener(playerListener)
            exoPlayer.repeatMode = queueManager.currentSnapshot.repeatMode.toMedia3RepeatMode()

            sleepTimerController.bindPlayerCallbacks(
                setPlayerVolume = { volume -> mainScope.launch { effects.setSleepTimerVolume(volume) } },
                pausePlayback = { mainScope.launch { player?.pause() } },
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
            } else {
                val targetServer = activeServerId ?: serverRepository.activeServer.firstOrNull()?.id
                if (targetServer != null && activeServerId == targetServer) {
                    launchQueueRestoreIfNeeded(targetServer)
                }
            }

            notifySessionCustomLayout(queueManager.currentSnapshot)
            refreshUiState()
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
        autoplayFetchJob?.cancel()
        sleepTimerController.unbindPlayerCallbacks()
        effects.detach()
        statusBarLyricsBridge.onPlaybackStateChanged(false)
        player?.removeListener(playerListener)
        audioAnalytics?.onTelemetryChanged = null
        audioAnalytics = null
        decoderRetry = null
        player = null
        sessionLayoutUpdater = null
        _uiState.update { it.copy(audioTelemetry = null) }
    }

    fun onUiConnectedChanged(connected: Boolean) {
        _uiState.update { it.copy(isConnected = connected) }
        if (connected) {
            mainScope.launch {
                if (queueManager.currentSnapshot.items.isEmpty() && pendingServiceActions.isEmpty()) {
                    val serverId = activeServerId ?: serverRepository.activeServer.firstOrNull()?.id
                    if (serverId != null && activeServerId == serverId) {
                        launchQueueRestoreIfNeeded(serverId)
                    }
                }
                refreshUiState()
            }
        } else {
            mainScope.launch {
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
            autoplayFetchJob?.cancel()
            autoplayFetchJob = null
            autoplaySeedItemId = null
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
                syncUpcomingMediaItemsWithPlayer(snapshot)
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
                syncUpcomingMediaItemsWithPlayer(snapshot)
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
            val exo = player ?: return@runQueueMutationWithPlayer
            effects.cancelCrossfade()
            withInternalMutation {
                if (snapshot.items.isEmpty()) {
                    exo.stop()
                    exo.clearMediaItems()
                } else if (removeIdx in 0 until exo.mediaItemCount) {
                    exo.removeMediaItem(removeIdx)
                }
            }
            if (removeIdx == before.currentIndex) {
                seekController.onTrackChanged(snapshot.currentItem?.queueItemId)
                onActiveTrackBecameCurrent(snapshot, recordHistory = true)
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

            val exo = player ?: return@runQueueMutationWithPlayer
            effects.cancelCrossfade()
            withInternalMutation {
                if (fromIndex in 0 until exo.mediaItemCount && toIndex in 0 until exo.mediaItemCount) {
                    exo.moveMediaItem(fromIndex, toIndex)
                }
            }
            persistSnapshotAsync(snapshot)
            refreshUiState()
        }
    }

    fun skipToQueueIndex(index: Int) {
        runQueueMutationWithPlayer {
            val before = queueManager.currentSnapshot
            if (index !in before.items.indices) return@runQueueMutationWithPlayer

            effects.cancelCrossfade()
            val snapshot = queueManager.skipToIndex(index)
            seekController.onTrackChanged(snapshot.currentItem?.queueItemId)

            val exo = player ?: return@runQueueMutationWithPlayer
            if (index < before.currentIndex && before.priorityUpNextItems.isNotEmpty()) {
                // Backward jump re-normalized section order; reload cleanly at target index.
                loadSnapshotIntoPlayer(snapshot = snapshot, autoPlay = true, prepareImmediately = true)
            } else {
                withInternalMutation {
                    if (exo.mediaItemCount != snapshot.items.size) {
                        loadSnapshotIntoPlayer(snapshot = snapshot, autoPlay = true, prepareImmediately = true)
                    } else {
                        exo.seekTo(index, 0L)
                        if (exo.playbackState == Player.STATE_IDLE) {
                            exo.prepare()
                        }
                        exo.play()
                    }
                }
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
        effects.cancelCrossfade()
        stopProgressTicker()
        artworkFetchJob?.cancel()
        artworkFetchJob = null
        autoplayFetchJob?.cancel()
        autoplayFetchJob = null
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
        runWithPlayer {
            val exo = player ?: return@runWithPlayer
            val snapshot = queueManager.currentSnapshot
            val currentItem = snapshot.currentItem ?: return@runWithPlayer
            val song = currentItem.song
            val activeProfile = activeTranscodeProfile()
            val isTranscoded = !song.serverId.isLocalFolderId && !activeProfile.isOriginalStream
            val supportsTranscodeOffset = serversById[song.serverId]
                ?.capabilities
                ?.supportsTranscodeOffset == true

            effects.cancelCrossfade()

            val totalDurationMs = resolveDurationMs(exo, song)
            val plan = seekController.planSeek(
                targetMs = positionMs,
                bufferedPositionMs = exo.bufferedPosition.coerceAtLeast(0L),
                totalDurationMs = totalDurationMs,
                isTranscodedStream = isTranscoded,
                supportsTranscodeOffset = supportsTranscodeOffset,
            )

            seekController.cancelPendingSeek()
            if (coalesceRemote && plan is TranscodeSeekPlan.ServerTranscodeOffsetSeek) {
                seekController.scheduleRemoteSeek(mainScope) {
                    if (player === exo && queueManager.currentSnapshot.currentItem?.queueItemId == currentItem.queueItemId) {
                        seekTo(positionMs, coalesceRemote = false)
                    }
                }
                return@runWithPlayer
            }
            when (plan) {
                is TranscodeSeekPlan.LocalPlayerSeek -> {
                    exo.seekTo(plan.playerPositionMs)
                    val effective = seekController.resolveEffectivePositionMs(
                        playerPositionMs = plan.playerPositionMs,
                        totalDurationMs = totalDurationMs,
                    )
                    queueManager.updatePositionMs(effective)
                }

                is TranscodeSeekPlan.ServerTranscodeOffsetSeek -> {
                    seekController.commitServerOffsetSeek(plan.newBaseOffsetMs)
                    val offsetMediaItem = buildMediaItemForQueueItem(
                        item = currentItem,
                        profile = activeProfile,
                        timeOffsetSec = plan.timeOffsetSec.takeIf { it > 0 },
                    )
                    val currentIndex = snapshot.currentIndex
                    val wasPlaying = exo.playWhenReady
                    withInternalMutation {
                        if (currentIndex in 0 until exo.mediaItemCount) {
                            audioAnalytics?.clear()
                            exo.removeMediaItem(currentIndex)
                            exo.addMediaItem(currentIndex, offsetMediaItem)
                            exo.seekTo(currentIndex, 0L)
                            exo.prepare()
                            exo.playWhenReady = wasPlaying
                        }
                    }
                    queueManager.updatePositionMs(plan.newBaseOffsetMs)
                }
            }
            flushPositionAsync()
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
            syncUpcomingMediaItemsWithPlayer(snapshot)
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
                autoplayFetchJob?.cancel()
                syncUpcomingMediaItemsWithPlayer(snapshot)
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
            return
        }
        if (exo.playbackState == Player.STATE_IDLE) {
            exo.prepare()
        } else if (exo.playbackState == Player.STATE_ENDED) {
            exo.seekTo(snapshot.currentIndex.coerceAtLeast(0), 0L)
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
                supportsTranscodeOffset = serversById[queueItem.song.serverId]?.capabilities?.supportsTranscodeOffset == true,
            )
            val index = exo.currentMediaItemIndex
            withInternalMutation {
                audioAnalytics?.clear()
                val offsetSec = position.newTimeOffsetSec
                if (request != null && offsetSec != null) {
                    val newRequest = request.copy(timeOffsetSec = offsetSec)
                    val retryItem = item.buildUpon()
                        .setUri(PlaybackStreamUri.encode(newRequest))
                        .setCustomCacheKey(newRequest.cacheKey.takeUnless { newRequest.isOffsetStream })
                        .setTag(PlaybackAudioSourceObservation())
                        .build()
                    exo.replaceMediaItem(index, retryItem)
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
        val profile = activeTranscodeProfile()
        val mediaItems = snapshot.items.map { item ->
            buildMediaItemForQueueItem(item = item, profile = profile, timeOffsetSec = null)
        }
        withInternalMutation {
            audioAnalytics?.clear()
            decoderRetry?.onCurrentItem(snapshot.currentItem?.queueItemId)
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
    }

    /**
     * Updates ExoPlayer items strictly AFTER `currentIndex` without interrupting the currently
     * playing audio stream (Gapless-safe).
     */
    private fun syncUpcomingMediaItemsWithPlayer(snapshot: PlaybackQueueSnapshot) {
        val exo = player ?: return
        if (snapshot.items.isEmpty() || snapshot.currentIndex < 0) return
        effects.cancelCrossfade()
        if (exo.mediaItemCount == 0) {
            loadSnapshotIntoPlayer(snapshot = snapshot, autoPlay = exo.playWhenReady, prepareImmediately = false)
            return
        }

        val profile = activeTranscodeProfile()
        val insertFrom = snapshot.currentIndex + 1
        val upcomingItems = if (insertFrom < snapshot.items.size) {
            snapshot.items.subList(insertFrom, snapshot.items.size).map { item ->
                buildMediaItemForQueueItem(item = item, profile = profile, timeOffsetSec = null)
            }
        } else {
            emptyList()
        }

        withInternalMutation {
            if (exo.mediaItemCount > insertFrom) {
                exo.removeMediaItems(insertFrom, exo.mediaItemCount)
            }
            if (upcomingItems.isNotEmpty()) {
                exo.addMediaItems(insertFrom, upcomingItems)
            }
        }
    }

    private fun onActiveTrackBecameCurrent(
        snapshot: PlaybackQueueSnapshot,
        recordHistory: Boolean,
    ) {
        val currentItem = snapshot.currentItem
        decoderRetry?.onCurrentItem(currentItem?.queueItemId)
        seekController.onTrackChanged(currentItem?.queueItemId)
        effects.applyReplayGain(snapshot)
        notifySessionCustomLayout(snapshot)

        val song = currentItem?.song
        statusBarLyricsBridge.onTrackChanged(song?.title, song?.displayArtist)
        if (song != null) {
            autoplayRadioController.recordPlayedSong(song.id)
            if (recordHistory && lastRecordedHistoryItemId != currentItem.queueItemId) {
                lastRecordedHistoryItemId = currentItem.queueItemId
                ioCoordinator.recordPlayHistory(song = song, durationPlayedMs = 0L)
            }
            fetchArtworkForCurrentTrack(snapshot.currentIndex, currentItem)
        }

        maybeFetchAutoplayTracks(snapshot)
    }

    private fun fetchArtworkForCurrentTrack(
        expectedIndex: Int,
        queueItem: PlaybackQueueItem,
    ) {
        val previousArtworkJob = artworkFetchJob
        // Enter the shared artwork request before releasing the previous track's waiter.
        artworkFetchJob = mainScope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            val (artworkBytes, artworkUri) = mediaMetadataMapper.fetchBoundedArtworkBytes(queueItem.song)
            if (artworkBytes == null && artworkUri == null) return@launch

            val exo = player ?: return@launch
            val currentSnapshot = queueManager.currentSnapshot
            if (currentSnapshot.currentIndex != expectedIndex) return@launch
            if (currentSnapshot.currentItem?.queueItemId != queueItem.queueItemId) return@launch
            if (expectedIndex !in 0 until exo.mediaItemCount) return@launch

            val existing = exo.getMediaItemAt(expectedIndex)
            if (existing.mediaId != queueItem.queueItemId) return@launch
            val updatedMetadata = mediaMetadataMapper.buildSongMetadata(
                song = queueItem.song,
                artworkBytes = artworkBytes,
                artworkUri = artworkUri,
            )
            val updatedItem = existing.buildUpon()
                .setMediaMetadata(updatedMetadata)
                .build()

            withInternalMutation {
                // Media3 updates MediaMetadata in-place when URI & localConfiguration are unchanged.
                exo.replaceMediaItem(expectedIndex, updatedItem)
            }
        }
        previousArtworkJob?.cancel()
    }

    private fun maybeFetchAutoplayTracks(snapshot: PlaybackQueueSnapshot) {
        val seed = snapshot.currentItem?.queueItemId
        if (seed != autoplaySeedItemId) {
            autoplayFetchJob?.cancel()
            autoplaySeedItemId = seed
        }
        val currentSong = snapshot.currentItem?.song
        if (currentSettings.offlineMode || currentSong == null || currentSong.serverId.isLocalFolderId) return
        if (!autoplayRadioController.shouldFetchMore(snapshot)) return
        if (autoplayFetchJob?.isActive == true) return

        autoplayFetchJob = mainScope.launch {
            val fetched = autoplayRadioController.fetchNextAutoplayTracks(
                snapshot = snapshot,
                count = AutoplayRadioController.DEFAULT_BATCH_SIZE,
            )
            if (fetched.isEmpty()) return@launch
            val latest = queueManager.currentSnapshot
            if (currentSettings.offlineMode || !autoplayRadioController.shouldFetchMore(latest) ||
                latest.currentItem?.queueItemId != snapshot.currentItem?.queueItemId || latest.items != snapshot.items
            ) return@launch

            val updated = queueManager.appendAutoplaySongs(fetched)
            syncUpcomingMediaItemsWithPlayer(updated)
            persistSnapshotAsync(updated)
            refreshUiState()
        }
    }

    private fun startProgressTicker() {
        if (progressTickerJob?.isActive == true) return
        progressTickerJob = mainScope.launch {
            while (isActive) {
                val exo = player ?: break
                val snapshot = queueManager.currentSnapshot
                val currentSong = snapshot.currentItem?.song
                val effectivePos = currentEffectivePositionMs(exo, currentSong)
                val durationMs = resolveDurationMs(exo, currentSong)

                queueManager.updatePositionMs(effectivePos)
                if (!isInternalMutation && exo.isPlaying && scrobblePosition(exo) != null) {
                    sampleScrobblePlayback(exo)
                }
                evaluateCrossfade(exo, snapshot, durationMs - effectivePos)
                refreshUiState()

                val nowElapsed = elapsedRealtimeMsProvider()
                if (nowElapsed - lastPersistedPositionElapsedMs >= POSITION_PERSIST_INTERVAL_MS) {
                    lastPersistedPositionElapsedMs = nowElapsed
                    flushPositionAsync()
                }
                delay(PROGRESS_POLL_INTERVAL_MS)
            }
        }
    }

    private fun stopProgressTicker() {
        progressTickerJob?.cancel()
        progressTickerJob = null
    }

    private fun evaluateCrossfade(
        exo: ExoPlayer,
        snapshot: PlaybackQueueSnapshot,
        remainingMs: Long,
    ) {
        effects.maybeCrossfade(
            snapshot = snapshot,
            remainingMs = remainingMs,
            mediaItemAt = { nextIndex ->
                if (nextIndex in 0 until exo.mediaItemCount) exo.getMediaItemAt(nextIndex)
                else buildMediaItemForQueueItem(snapshot.items[nextIndex], activeTranscodeProfile(), timeOffsetSec = null)
            },
            onComplete = { targetIndex, handoffPositionMs ->
                val updated = queueManager.skipToIndex(targetIndex)
                withInternalMutation {
                    if (targetIndex in 0 until exo.mediaItemCount) {
                        exo.seekTo(targetIndex, handoffPositionMs)
                        exo.play()
                    }
                }
                onActiveTrackBecameCurrent(updated, recordHistory = true)
                persistSnapshotAsync(updated)
                refreshUiState()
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
        if (exo == null) return queueManager.currentSnapshot.positionMs
        val durationMs = resolveDurationMs(exo, song)
        return seekController.resolveEffectivePositionMs(
            playerPositionMs = exo.currentPosition.coerceAtLeast(0L),
            totalDurationMs = durationMs,
        )
    }

    private fun resolveDurationMs(exo: Player?, song: Song?): Long {
        val songDuration = song?.durationMs ?: 0L
        if (songDuration > 0L) return songDuration
        val exoDuration = exo?.duration?.takeIf { it > 0L } ?: 0L
        return if (exoDuration > 0L) seekController.seekBaseOffsetMs + exoDuration else 0L
    }

    private fun buildActiveStreamSpec(
        song: Song?,
        profile: TranscodeProfile,
        audioTelemetry: PlaybackAudioTelemetry? = null,
    ): AudioStreamSpec? {
        if (song == null) return null
        val effectiveProfile = if (song.serverId.isLocalFolderId) {
            TranscodeProfile(format = AudioFormat.RAW, maxBitRateKbps = 0)
        } else {
            profile
        }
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

    private fun refreshUiState(forceSnapClock: Boolean = false) {
        val snapshot = queueManager.currentSnapshot
        val exo = player
        val currentSong = snapshot.currentItem?.song
        val profile = activeTranscodeProfile()
        val durationMs = resolveDurationMs(exo, currentSong)
        val nowNanos = elapsedRealtimeNanosProvider()
        val positionMs = if (exo != null && exo.playbackState != Player.STATE_IDLE) {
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
        private const val POSITION_PERSIST_INTERVAL_MS: Long = 5_000L
        private const val PREVIOUS_RESTART_THRESHOLD_MS: Long = 3_000L
    }
}
