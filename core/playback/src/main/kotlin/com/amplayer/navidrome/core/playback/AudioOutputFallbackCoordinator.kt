package com.amplayer.navidrome.core.playback

import android.media.AudioManager
import android.media.DeniedByServerException
import android.util.Log
import androidx.annotation.MainThread
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.drm.UnsupportedDrmException
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import com.amplayer.navidrome.core.model.AudioDeviceCategory
import com.amplayer.navidrome.core.model.AudioFormat
import com.amplayer.navidrome.core.model.AudioQualityBadge
import com.amplayer.navidrome.core.model.AudioStreamSpec
import com.amplayer.navidrome.core.model.DolbyAtmosCodecMatcher
import com.amplayer.navidrome.core.model.DsdDeliveryMode
import com.amplayer.navidrome.core.model.PlaybackQueueItem
import com.amplayer.navidrome.core.model.PlaybackQueueSnapshot
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.playback.cache.NextTrackStreamPreloader
import com.amplayer.navidrome.core.playback.cache.PlaybackStreamUri
import com.amplayer.navidrome.core.playback.network.NetworkStreamPolicy
import com.amplayer.navidrome.core.playback.output.PerDeviceProfileCoordinator
import com.amplayer.navidrome.core.playback.stream.AdaptiveMediaUrlExpiredException
import com.amplayer.navidrome.core.playback.stream.DrmCallbackStageException
import com.amplayer.navidrome.core.playback.stream.PlaybackStringResolver
import com.amplayer.navidrome.core.playback.stream.TranscodeSeekPlan
import com.amplayer.navidrome.core.playback.stream.buildPlaybackFailureDiagnosticSummary
import com.amplayer.navidrome.core.playback.stream.classifyPlaybackPluginErrorCode
import com.amplayer.navidrome.core.playback.stream.drm.DrmNativeStageException
import com.amplayer.navidrome.core.playback.stream.drm.MediaDrmErrorExtractor
import com.amplayer.navidrome.core.playback.stream.playbackFailureDetails
import com.amplayer.navidrome.core.playback.stream.safePlaybackMessage
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.NoOpPluginDiagnosticLogger
import com.amplayer.navidrome.core.source.PluginDiagnosticLogger
import com.amplayer.navidrome.core.source.PluginErrorCode
import com.amplayer.navidrome.core.source.PluginLogCategory
import com.amplayer.navidrome.core.source.PluginLogLevel
import java.io.IOException
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield

/**
 * Main-thread collaborator owned by [PlaybackEngine] responsible for AAudio/output stall rewind
 * recovery, route/device profile switching, DoP/quality/auth reconfiguration, FFmpeg decoder retry,
 * transcode-offset / offline seek fallback, and active audio stream spec resolution.
 */
@UnstableApi
internal class AudioOutputFallbackCoordinator(
    private val host: PlaybackEngineHost,
    private val networkStreamPolicy: NetworkStreamPolicy,
    private val ioCoordinator: PlaybackIoCoordinator,
    private val nextTrackPreloader: NextTrackStreamPreloader?,
    private val audioManager: AudioManager?,
    private val elapsedRealtimeMsProvider: () -> Long,
    private val reportPlaybackFailure: (String, Throwable, Format?) -> Unit,
    private val onPluginQualityCeilingChanged: ((serverId: ServerId?, songId: String?) -> Unit)?,
    private val onPluginAuthRevisionChanged: (() -> Unit)?,
    private val queueRestoreProvider: () -> QueueRestoreCoordinator,
    private val stopProgressTicker: () -> Unit,
    private val updateInterpolatorOnError: (snapshot: PlaybackQueueSnapshot, retrying: Boolean) -> Unit,
    private val applyPlayerErrorUiState: (retrying: Boolean, errorMessage: String?, errorPluginCode: PluginErrorCode?) -> Unit,
    private val resolveString: PlaybackStringResolver? = null,
    private val onPluginRetryCurrentTrack: ((serverId: ServerId, songId: String) -> Unit)? = null,
    private val onPluginCompatibleFallback: (
        (serverId: ServerId, songId: String, excludeCodecs: List<String>, qualityOverride: AudioQualityTier?) -> Unit
    )? = null,
    private val diagnosticLogger: PluginDiagnosticLogger = NoOpPluginDiagnosticLogger,
) {
    private enum class CompatibleFallbackOutcome {
        SCHEDULED,
        IN_FLIGHT,
        EXHAUSTED,
        NOT_ELIGIBLE,
    }

    var onOutputBackendConfigChanged: (() -> Unit)? = null

    private val dopReprepareQueued = AtomicBoolean(false)
    private var adaptiveUrlRefreshAttemptedQueueItemId: String? = null
    private var compatibleAudioFallbackQueueItemId: String? = null
    private var compatibleAudioFallbackStep: Int = 0
    private val compatibleAudioExcludedCodecs = LinkedHashSet<String>()
    private var compatibleAudioFallbackInFlight: Boolean = false
    private var compatibleAudioFallbackGeneration: Long = 0L

    @Volatile
    var lastObservedDeviceCategory: AudioDeviceCategory? = null
        private set

    private var lastStallRecoveryElapsedMs: Long = Long.MIN_VALUE

    val preloadErrorListener: AnalyticsListener = object : AnalyticsListener {
        override fun onLoadError(
            eventTime: AnalyticsListener.EventTime,
            loadEventInfo: LoadEventInfo,
            mediaLoadData: MediaLoadData,
            error: IOException,
            wasCanceled: Boolean,
        ) {
            val exo = host.player ?: return
            val uid = eventTime.mediaPeriodId?.periodUid ?: return
            val failedItem = eventTime.timeline.mediaIdForPeriod(uid) ?: return
            if (failedItem != exo.currentMediaItem?.mediaId) {
                reportPlaybackFailure("preload", error, mediaLoadData.trackFormat)
            }
        }

        override fun onAudioPositionAdvancing(eventTime: AnalyticsListener.EventTime, playoutStartSystemTimeMs: Long) =
            host.onAudioPositionAdvancing()
    }

    private fun Timeline.mediaIdForPeriod(uid: Any): String? {
        val index = getIndexOfPeriod(uid)
        if (index !in 0 until periodCount) return null
        val windowIndex = getPeriod(index, Timeline.Period()).windowIndex
        return getWindow(windowIndex, Timeline.Window()).mediaItem.mediaId
    }

    @MainThread
    fun onEffectivePlaybackSpeedChanged(
        previousEffectiveSpeed: Float,
        updatedEffectiveSpeed: Float,
    ) {
        if (previousEffectiveSpeed == updatedEffectiveSpeed) return
        onOutputBackendConfigChanged?.invoke()
        PlaybackOutputRoutes.resetDopProbeCache()
        val activeDsd = host.uiStateValue.audioTelemetry?.dsdDeliveryMode
        if (activeDsd == DsdDeliveryMode.DOP || activeDsd == DsdDeliveryMode.DSD_TO_PCM) {
            reprepareCurrentTrackPreservingPosition()
        }
    }

    @MainThread
    fun onSettingsUpdated(
        previous: PlaybackSettings,
        updated: PlaybackSettings,
        hasAppliedInitialSettings: Boolean,
        snapshot: PlaybackQueueSnapshot,
    ) {
        val activeSong = snapshot.currentItem?.song
        val prevEffectiveSpeed = previous.effectiveSpeedConfigFor(activeSong).sanitizedSpeed
        val nextEffectiveSpeed = updated.effectiveSpeedConfigFor(activeSong).sanitizedSpeed
        val outputConfigChanged =
            previous.outputBackendPreference != updated.outputBackendPreference ||
                previous.directBypass != updated.directBypass ||
                previous.usbExclusiveEnabled != updated.usbExclusiveEnabled ||
                previous.selectedUsbDeviceKey != updated.selectedUsbDeviceKey ||
                previous.pauseOnDirectOutputFailure != updated.pauseOnDirectOutputFailure ||
                prevEffectiveSpeed != nextEffectiveSpeed
        val dsdConfigChanged =
            outputConfigChanged || previous.dsdOutputMode != updated.dsdOutputMode || previous.usbDevicePreferences != updated.usbDevicePreferences
        if (outputConfigChanged) onOutputBackendConfigChanged?.invoke()
        var repreparedCurrentTrack = false
        if (dsdConfigChanged) {
            PlaybackOutputRoutes.resetDopProbeCache()
            val activeDsd = host.uiStateValue.audioTelemetry?.dsdDeliveryMode
            if (activeDsd == DsdDeliveryMode.DOP || activeDsd == DsdDeliveryMode.NATIVE_DSD || activeDsd == DsdDeliveryMode.DSD_TO_PCM) {
                reprepareCurrentTrackPreservingPosition(); repreparedCurrentTrack = true
            }
        }
        val pluginQualityChanged = previous.streamingQualityCeiling != updated.streamingQualityCeiling
        val subsonicProfileChanged =
            networkStreamPolicy.currentProfile(previous) != networkStreamPolicy.currentProfile(updated)
        if (pluginQualityChanged && (hasAppliedInitialSettings || activeSong != null)) {
            resetCompatibleAudioFallbackState()
            val pluginServerId = activeSong?.serverId?.takeIf { it.isPluginId }
                ?: host.activeServerId?.takeIf { it.isPluginId }
            nextTrackPreloader?.cancel()
            host.audioAnalytics?.clear()
            onPluginQualityCeilingChanged?.invoke(
                pluginServerId,
                activeSong?.takeIf { it.serverId.isPluginId }?.id,
            )
        }
        val shouldReloadForQuality = !repreparedCurrentTrack && activeSong != null && when {
            activeSong.serverId.isPluginId -> pluginQualityChanged
            activeSong.serverId.isLocalFolderId -> false
            else -> subsonicProfileChanged
        }
        if (shouldReloadForQuality) {
            val exo = host.player
            if (exo != null && exo.playbackState != Player.STATE_IDLE) {
                reprepareCurrentTrackPreservingPosition()
            } else if (exo != null && snapshot.items.isNotEmpty() && exo.mediaItemCount > 0) {
                queueRestoreProvider().loadSnapshotIntoPlayer(
                    snapshot = snapshot,
                    autoPlay = false,
                    prepareImmediately = false,
                )
            }
        }
    }

    @MainThread
    fun onDeviceCategoryChanged(category: AudioDeviceCategory) {
        val changed = lastObservedDeviceCategory != null && lastObservedDeviceCategory != category
        lastObservedDeviceCategory = category
        val currentSettings = host.currentSettings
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
        if (changed && (host.uiStateValue.audioTelemetry?.dsdDeliveryMode == DsdDeliveryMode.DOP || host.uiStateValue.audioTelemetry?.dsdDeliveryMode == DsdDeliveryMode.NATIVE_DSD)) {
            reprepareCurrentTrackPreservingPosition()
        }
        host.refreshUiState()
    }

    fun onDopInvalidatedMidStream() {
        if (dopReprepareQueued.compareAndSet(false, true)) {
            host.mainScope.launch {
                try {
                    reprepareCurrentTrackPreservingPosition()
                } finally {
                    dopReprepareQueued.set(false)
                }
            }
        }
    }

    /**
     * Rewinds the player to the pre-stall playout position when a stalled AudioOutput is flushed
     * by Media3 so unplayed PCM queued in the stalled output is not skipped on fallback.
     */
    fun onAudioOutputStallFallback(lostBufferedMs: Long, resumePositionMs: Long?) {
        if (lostBufferedMs < MIN_STALL_REWIND_MS) return
        host.mainScope.launch {
            val exo = host.player ?: return@launch
            if (!exo.playWhenReady ||
                !host.isEffectivelyPlaying(exo) ||
                exo.playbackState == Player.STATE_IDLE ||
                exo.playbackState == Player.STATE_ENDED ||
                exo.playerError != null || !exo.isCurrentMediaItemSeekable
            ) {
                return@launch
            }
            val nowMs = elapsedRealtimeMsProvider()
            if (lastStallRecoveryElapsedMs != Long.MIN_VALUE &&
                nowMs - lastStallRecoveryElapsedMs < STALL_RECOVERY_COOLDOWN_MS
            ) {
                return@launch
            }
            val currentPlayerPosMs = exo.currentPosition.coerceAtLeast(0L)
            val playerDurationMs = exo.duration.takeIf { it != C.TIME_UNSET && it > 0L } ?: 0L
            val targetPlayerMs = resolveStallRecoveryTargetMs(
                currentPositionMs = currentPlayerPosMs,
                lostBufferedMs = lostBufferedMs,
                resumePositionMs = resumePositionMs,
                durationMs = playerDurationMs,
            ) ?: return@launch
            lastStallRecoveryElapsedMs = nowMs
            host.withInternalMutation {
                exo.seekTo(targetPlayerMs)
            }
            val currentSong = host.queueManager.currentSnapshot.currentItem?.song
            host.queueManager.updatePositionMs(currentEffectivePositionMs(exo, currentSong))
            host.refreshUiState(forceSnapClock = true)
        }
    }

    @MainThread
    fun reprepareCurrentTrackPreservingPosition() {
        val exo = host.player ?: return
        val snapshot = host.queueManager.currentSnapshot
        val currentSong = snapshot.currentItem?.song ?: return
        if (exo.playbackState == Player.STATE_IDLE || snapshot.items.isEmpty()) return
        val currentPos = currentEffectivePositionMs(exo, currentSong)
        host.cancelPlayPauseFade("reprepare_track")
        host.queueManager.updatePositionMs(currentPos)
        PlaybackOutputRoutes.resetDopProbeCache()
        queueRestoreProvider().loadSnapshotIntoPlayer(host.queueManager.currentSnapshot, autoPlay = exo.playWhenReady, prepareImmediately = true)
        host.lyricsMetadataPublisher.syncExternalLyricsForCurrentTrack()
    }

    /**
     * Cascades plugin authentication / user-variable / logout changes across:
     * 1) `StreamResolvingDataSourceFactory` 30s no-store handoff cache & old telemetry;
     * 2) `NextTrackStreamPreloader`;
     * 3) ExoPlayer's currently prepared/loaded plugin queue items so a song previewed <30s ago
     *    never reuses its preview URL or stale prepared timeline after pairing/login.
     */
    @MainThread
    fun invalidatePluginPlaybackAfterAuthChange() {
        resetCompatibleAudioFallbackState()
        onPluginAuthRevisionChanged?.invoke()
        nextTrackPreloader?.cancel()
        val snapshot = host.queueManager.currentSnapshot
        val hasPluginItems = snapshot.items.any { it.song.serverId.isPluginId }
        if (!hasPluginItems) return
        val exo = host.player
        val currentIsPreview = isCurrentItemPreview(exo)
        host.audioAnalytics?.clear()
        host.cancelPlayPauseFade("auth_reprepare")
        host.effects.cancelCrossfade()
        host.effects.resetCrossfadeAttempt()
        if (exo == null || exo.mediaItemCount == 0) {
            if (currentIsPreview) {
                host.queueManager.updatePositionMs(0L)
            }
            host.refreshUiState(forceSnapClock = true)
            return
        }
        val wasActivelyPlaying = exo.playWhenReady &&
            exo.playbackState != Player.STATE_IDLE &&
            exo.playbackState != Player.STATE_ENDED
        val currentSong = snapshot.currentItem?.song
        if (currentIsPreview || !wasActivelyPlaying) {
            host.queueManager.updatePositionMs(0L)
        } else if (currentSong != null) {
            host.queueManager.updatePositionMs(currentEffectivePositionMs(exo, currentSong))
        }
        queueRestoreProvider().loadSnapshotIntoPlayer(
            snapshot = host.queueManager.currentSnapshot,
            autoPlay = wasActivelyPlaying,
            prepareImmediately = wasActivelyPlaying,
        )
        host.refreshUiState(forceSnapClock = true)
    }

    @MainThread
    fun onActiveTrackChanged(queueItemId: String?) {
        if (adaptiveUrlRefreshAttemptedQueueItemId != queueItemId) {
            adaptiveUrlRefreshAttemptedQueueItemId = null
        }
        if (queueItemId == null || compatibleAudioFallbackQueueItemId != queueItemId) {
            resetCompatibleAudioFallbackState()
        }
    }

    @MainThread
    fun onServicePlayerDetached() {
        resetCompatibleAudioFallbackState()
    }

    @MainThread
    fun onNetworkSwitched() {
        adaptiveUrlRefreshAttemptedQueueItemId = null
    }

    @MainThread
    private fun resetCompatibleAudioFallbackState() {
        compatibleAudioFallbackQueueItemId = null
        compatibleAudioFallbackStep = 0
        compatibleAudioExcludedCodecs.clear()
        compatibleAudioFallbackInFlight = false
        compatibleAudioFallbackGeneration++
    }

    /**
     * Detects when Media3 reaches [Player.STATE_READY] on a plugin track whose audio track groups
     * are completely unselected and unsupported by all local renderers (e.g. unsupported encrypted
     * audio codec) while audio is not explicitly disabled, and executes bounded compatible-audio
     * fallback instead of silently advancing at 0 audio.
     */
    @MainThread
    fun onTracksChanged(tracks: Tracks) = evaluateUnsupportedAudioTracks(tracks)

    @MainThread
    fun evaluateUnsupportedAudioTracks(tracks: Tracks) {
        val exo = host.player ?: return
        if (exo.playbackState != Player.STATE_READY || exo.playerError != null) return
        val queueItem = host.queueManager.currentSnapshot.currentItem ?: return
        val currentMediaId = exo.currentMediaItem?.mediaId ?: return
        if (currentMediaId != queueItem.queueItemId || !queueItem.song.serverId.isPluginId) return

        val audioGroups = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO && it.length > 0 }
        if (audioGroups.isEmpty()) return
        if (audioGroups.any { it.isSelected }) return

        val audioExplicitlyDisabled = runCatching {
            exo.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_AUDIO)
        }.getOrDefault(false)
        if (audioExplicitlyDisabled) return

        val hasAnySupportedAudioTrack = audioGroups.any { group ->
            (0 until group.length).any { idx -> group.isTrackSupported(idx) }
        }
        if (hasAnySupportedAudioTrack) return

        val unsupportedMimes = buildList {
            for (group in audioGroups) {
                for (trackIndex in 0 until group.length) {
                    val support = group.getTrackSupport(trackIndex)
                    if (support != C.FORMAT_HANDLED && support != C.FORMAT_UNSUPPORTED_DRM) {
                        group.getTrackFormat(trackIndex).sampleMimeType?.let(::add)
                    }
                }
            }
        }
        if (unsupportedMimes.isEmpty()) return
        handleUnsupportedAudioTracks(queueItem, exo, unsupportedMimes)
    }

    /**
     * Rebuilds the media source strictly for the current queue item while preserving its playback
     * position and play intent. Never modifies other queue items, clears authentication, or
     * downgrades to a preview stream.
     */
    @MainThread
    fun retryCurrentPlayback(autoPlay: Boolean = true) {
        val exo = host.player ?: return
        val snapshot = host.queueManager.currentSnapshot
        val currentItem = snapshot.currentItem ?: return
        val song = currentItem.song

        host.cancelPlayPauseFade("retry_playback")
        host.clearErrorMessage()
        nextTrackPreloader?.cancel()
        host.effects.cancelCrossfade()
        host.effects.resetCrossfadeAttempt()
        host.decoderRetry?.onCurrentItem(null)
        adaptiveUrlRefreshAttemptedQueueItemId = null
        resetCompatibleAudioFallbackState()
        if (song.serverId.isPluginId) {
            onPluginRetryCurrentTrack?.invoke(song.serverId, song.id)
        }

        val targetPositionMs = resolveRetryPositionMs(exo, currentItem.queueItemId, song, snapshot.positionMs)
        host.queueManager.updatePositionMs(targetPositionMs)
        val currentIndex = exo.indexOfMediaId(currentItem.queueItemId)
        if (exo.mediaItemCount == 0 || currentIndex < 0) {
            queueRestoreProvider().loadSnapshotIntoPlayer(host.queueManager.currentSnapshot, autoPlay = autoPlay, prepareImmediately = true)
        } else {
            val profile = host.activeTranscodeProfile()
            val rebuiltItem = queueRestoreProvider().buildMediaItemForQueueItem(
                item = currentItem,
                profile = profile,
                timeOffsetSec = null,
            )
            host.withInternalMutation {
                host.audioAnalytics?.clear()
                host.seekController.onTrackChanged(currentItem.queueItemId)
                exo.replaceMediaItem(currentIndex, rebuiltItem)
                exo.seekTo(currentIndex, targetPositionMs)
                exo.playWhenReady = autoPlay
                exo.prepare()
                if (autoPlay) {
                    exo.play()
                }
            }
        }
        host.lyricsMetadataPublisher.syncExternalLyricsForCurrentTrack()
        host.refreshUiState(forceSnapClock = true)
    }

    @MainThread
    fun handlePlayerError(error: PlaybackException) {
        val exo = host.player ?: return
        val uid = (error as? ExoPlaybackException)?.mediaPeriodId?.periodUid
        val timeline = exo.currentTimeline
        val currentPeriodIndex = exo.currentPeriodIndex
        val currentUid = currentPeriodIndex.takeIf { it in 0 until timeline.periodCount }
            ?.let(timeline::getUidOfPeriod)
        val currentId = exo.currentMediaItem?.mediaId
        if ((uid != null && currentUid != null && uid != currentUid) ||
            currentId == null || currentId != host.queueManager.currentSnapshot.currentItem?.queueItemId
        ) {
            reportPlaybackFailure("non-current playback", error, null)
            return
        }
        reportPlaybackFailure("playback", error, null)
        nextTrackPreloader?.cancel()
        stopProgressTicker()
        host.effects.onPlaybackInterrupted()
        host.audioAnalytics?.clear()
        val ffmpegRetrying = scheduleFfmpegRetry(error)
        val compatibleOutcome = if (ffmpegRetrying) {
            CompatibleFallbackOutcome.NOT_ELIGIBLE
        } else {
            handleCompatibleAudioFallbackForPlayerError(error)
        }
        val adaptiveRetrying = if (ffmpegRetrying ||
            compatibleOutcome == CompatibleFallbackOutcome.SCHEDULED ||
            compatibleOutcome == CompatibleFallbackOutcome.IN_FLIGHT
        ) {
            false
        } else {
            scheduleAdaptiveUrlRefreshRetry(error)
        }
        val retrying = ffmpegRetrying ||
            compatibleOutcome == CompatibleFallbackOutcome.SCHEDULED ||
            compatibleOutcome == CompatibleFallbackOutcome.IN_FLIGHT ||
            adaptiveRetrying
        val snapshot = host.queueManager.currentSnapshot
        val failingSong = snapshot.currentItem?.song
        if (failingSong != null && failingSong.serverId.isPluginId) {
            val detailsLine = playbackFailureDetails("playback", error, null)
            diagnosticLogger.log(
                level = PluginLogLevel.ERROR,
                category = PluginLogCategory.PLAYBACK,
                pluginId = failingSong.serverId.pluginIdOrNull,
                event = "player_error",
                message = "PlaybackException code=${error.errorCode}(${error.errorCodeName}) song=${failingSong.id} retrying=$retrying",
                detail = "$detailsLine ffmpeg=$ffmpegRetrying codecFallback=${compatibleOutcome.name} adaptiveRefresh=$adaptiveRetrying",
            )
            if (!retrying) {
                val pluginId = failingSong.serverId.pluginIdOrNull
                diagnosticLogger.recordFailureSummary(
                    buildPlaybackFailureDiagnosticSummary(
                        error = error,
                        pluginId = pluginId,
                        summaryMessage = detailsLine,
                        recentSummary = diagnosticLogger.latestFailureSummary(pluginId),
                    ),
                )
            }
        }
        updateInterpolatorOnError(snapshot, retrying)
        val errorMessage = when {
            retrying -> null
            compatibleOutcome == CompatibleFallbackOutcome.EXHAUSTED -> {
                runCatching {
                    Log.w(
                        "PlaybackEngine",
                        "compatibleAudioFallback exhausted on playerError code=${error.errorCode} " +
                            "step=$compatibleAudioFallbackStep codecs=${compatibleAudioExcludedCodecs.joinToString(",")}",
                    )
                }
                resolveUnsupportedCodecErrorMessage()
            }
            else -> error.safePlaybackMessage(resolveString = resolveString)
        }
        val errorPluginCode = when {
            retrying -> null
            compatibleOutcome == CompatibleFallbackOutcome.EXHAUSTED -> PluginErrorCode.UNSUPPORTED
            else -> classifyPlaybackPluginErrorCode(error)
        }
        applyPlayerErrorUiState(retrying, errorMessage, errorPluginCode)
    }

    fun seekBy(deltaMs: Long) {
        host.mainScope.launch {
            val snapshot = host.queueManager.currentSnapshot
            val currentItem = snapshot.currentItem ?: return@launch
            val song = currentItem.song
            val exo = host.player
            val currentPositionMs = if (exo != null && exo.currentMediaItem?.mediaId == currentItem.queueItemId) {
                currentEffectivePositionMs(exo, song)
            } else {
                snapshot.positionMs.coerceAtLeast(0L)
            }
            val totalDurationMs = resolveDurationMs(exo, song)
            val targetMs = computeClampedRelativePositionMs(
                currentPositionMs = currentPositionMs,
                deltaMs = deltaMs,
                durationMs = totalDurationMs,
            )
            seekToOnMain(positionMs = targetMs, coalesceRemote = true)
        }
    }

    fun seekTo(positionMs: Long, coalesceRemote: Boolean = true) {
        host.mainScope.launch {
            seekToOnMain(positionMs = positionMs, coalesceRemote = coalesceRemote)
        }
    }

    @MainThread
    private fun seekToOnMain(positionMs: Long, coalesceRemote: Boolean) {
        val queueRestore = queueRestoreProvider()
        val snapshot = host.queueManager.currentSnapshot
        val currentItem = snapshot.currentItem ?: return
        val song = currentItem.song
        val exo = host.player

        host.finalizePendingPauseForSeek()
        host.effects.cancelCrossfade()
        host.effects.resetCrossfadeAttempt()
        host.seekController.cancelPendingSeek()
        val totalDurationMs = resolveDurationMs(exo, song)
        val targetMs = positionMs.coerceIn(0L, totalDurationMs.takeIf { it > 0L } ?: Long.MAX_VALUE)

        if (exo == null || exo.currentMediaItem?.mediaId != currentItem.queueItemId) {
            host.queueManager.updatePositionMs(targetMs)
            queueRestore.flushPositionAsync()
            queueRestore.notifyPodcastSeek(currentItem.queueItemId, song, targetMs, totalDurationMs)
            host.refreshUiState(forceSnapClock = true)
            return
        }

        if (exo.playbackState == Player.STATE_IDLE) {
            if (host.seekController.seekBaseOffsetMs > 0L && queueRestore.restoreFullStream(exo, currentItem.queueItemId)) {
                host.seekController.onTrackChanged(currentItem.queueItemId)
            }
            // Update snapshot before exo.seekTo so any synchronous onPositionDiscontinuity sees targetMs.
            host.queueManager.updatePositionMs(targetMs)
            exo.seekTo(targetMs)
            queueRestore.flushPositionAsync()
            queueRestore.notifyPodcastSeek(currentItem.queueItemId, song, targetMs, totalDurationMs)
            host.refreshUiState(forceSnapClock = true)
            return
        }

        val local = exo.currentMediaItem?.localConfiguration
        val request = local?.uri?.toString()?.let(PlaybackStreamUri::decode)
        val source = local?.tag as? PlaybackAudioSourceObservation
        val isRemoteTrack = !song.serverId.isLocalFolderId
        val isTranscoded = isRemoteTrack && request?.transcodeProfile?.isOriginalStream == false && source?.routedToStream == true
        val supportsTranscodeOffset = isRemoteTrack && !host.currentSettings.offlineMode && supportsTranscodeOffsetFor(song.serverId, source)

        val bufferedPositionMs = exo.bufferedPosition.coerceAtLeast(0L)
        val baseOffsetMs = host.seekController.seekBaseOffsetMs
        if (host.currentSettings.offlineMode && baseOffsetMs > 0L &&
            (!exo.isCurrentMediaItemSeekable || positionMs !in baseOffsetMs..(baseOffsetMs + bufferedPositionMs))
        ) {
            val index = exo.currentMediaItemIndex
            host.withInternalMutation {
                if (queueRestore.restoreFullStream(exo, currentItem.queueItemId)) {
                    host.seekController.onTrackChanged(currentItem.queueItemId)
                    host.audioAnalytics?.clear()
                    exo.seekTo(index, targetMs)
                    exo.prepare()
                }
            }
            queueRestore.flushPositionAsync()
            queueRestore.notifyPodcastSeek(currentItem.queueItemId, song, targetMs, totalDurationMs)
            host.refreshUiState(forceSnapClock = true)
            return
        }
        val plan = host.seekController.planSeek(
            targetMs = positionMs,
            bufferedPositionMs = bufferedPositionMs,
            totalDurationMs = totalDurationMs,
            isTranscodedStream = isTranscoded,
            supportsTranscodeOffset = supportsTranscodeOffset,
            isPlayerSeekable = exo.isCurrentMediaItemSeekable,
        )
        if (coalesceRemote && plan is TranscodeSeekPlan.ServerTranscodeOffsetSeek) {
            host.seekController.scheduleRemoteSeek(host.mainScope) {
                if (host.player === exo && host.queueManager.currentSnapshot.currentItem?.queueItemId == currentItem.queueItemId) {
                    seekTo(positionMs, coalesceRemote = false)
                }
            }
            return
        }
        when (plan) {
            is TranscodeSeekPlan.LocalPlayerSeek -> {
                if (!exo.isCurrentMediaItemSeekable) return
                val effective = host.seekController.resolveEffectivePositionMs(
                    playerPositionMs = plan.playerPositionMs,
                    totalDurationMs = totalDurationMs,
                )
                host.queueManager.updatePositionMs(effective)
                exo.seekTo(plan.playerPositionMs)
            }

            is TranscodeSeekPlan.ServerTranscodeOffsetSeek -> {
                val currentIndex = exo.currentMediaItemIndex
                val currentMediaItem = exo.currentMediaItem ?: return
                val offsetMediaItem = currentMediaItem.withStreamOffset(
                    request ?: return,
                    plan.timeOffsetSec.takeIf { it > 0 },
                )
                host.withInternalMutation {
                    host.audioAnalytics?.clear()
                    host.seekController.commitServerOffsetSeek(plan.newBaseOffsetMs)
                    exo.replaceMediaItem(currentIndex, offsetMediaItem)
                    exo.seekTo(currentIndex, 0L)
                    exo.prepare()
                }
                host.queueManager.updatePositionMs(plan.newBaseOffsetMs)
            }
        }
        queueRestore.flushPositionAsync()
        queueRestore.notifyPodcastSeek(currentItem.queueItemId, song, host.queueManager.currentSnapshot.positionMs, totalDurationMs)
        host.lyricsMetadataPublisher.syncLockscreenLyricsScheduler()
        host.refreshUiState(forceSnapClock = true)
    }

    fun currentEffectivePositionMs(exo: ExoPlayer?, song: Song?): Long {
        val snapshot = host.queueManager.currentSnapshot
        if (exo == null ||
            exo.playbackState == Player.STATE_IDLE ||
            exo.currentMediaItem?.mediaId != snapshot.currentItem?.queueItemId
        ) {
            return snapshot.positionMs
        }
        val durationMs = resolveDurationMs(exo, song)
        if (exo.currentMediaItem?.mediaId != host.seekController.activeQueueItemId) {
            return exo.currentPosition.coerceAtLeast(0L)
        }
        return host.seekController.resolveEffectivePositionMs(
            playerPositionMs = exo.currentPosition.coerceAtLeast(0L),
            totalDurationMs = durationMs,
        )
    }

    fun isCurrentItemPreview(exo: Player?): Boolean {
        val currentId = host.queueManager.currentSnapshot.currentItem?.queueItemId ?: return false
        val item = exo?.currentMediaItem?.takeIf { it.mediaId == currentId } ?: return false
        val tag = item.localConfiguration?.tag as? PlaybackAudioSourceObservation
        return tag?.pluginStreamTelemetry?.isPreview == true
    }

    fun resolveDurationMs(exo: Player?, song: Song?): Long {
        val currentId = host.queueManager.currentSnapshot.currentItem?.queueItemId
        val matchedExo = exo?.takeIf { it.currentMediaItem?.mediaId == currentId }
        val exoDuration = matchedExo?.duration?.takeIf { it != C.TIME_UNSET && it > 0L }
        val baseOffsetMs = if (host.seekController.activeQueueItemId == currentId) host.seekController.seekBaseOffsetMs else 0L
        if (exoDuration != null) {
            return baseOffsetMs + exoDuration
        }
        if (isCurrentItemPreview(matchedExo)) {
            // Preview clip (e.g. 30s sample): never substitute full 4-minute song metadata duration.
            return 0L
        }
        return song?.durationMs ?: 0L
    }

    private fun supportsTranscodeOffsetFor(serverId: ServerId, source: PlaybackAudioSourceObservation?): Boolean =
        source?.pluginStreamTelemetry?.supportsTranscodeOffsetSeek == true ||
            host.serversById[serverId]?.capabilities?.supportsTranscodeOffset == true

    fun resolveCurrentItemSeekable(exo: Player?, song: Song?): Boolean {
        if (song == null) return false
        val currentId = host.queueManager.currentSnapshot.currentItem?.queueItemId ?: return false
        if (exo == null || exo.playbackState == Player.STATE_IDLE || exo.currentMediaItem?.mediaId != currentId) {
            return true
        }
        if (exo.isCurrentMediaItemSeekable) return true
        // Remote transcoded streams remain seekable when server-side timeOffsetSec is supported.
        if (!song.serverId.isLocalFolderId && !host.currentSettings.offlineMode) {
            val local = exo.currentMediaItem?.localConfiguration
            val request = local?.uri?.toString()?.let(PlaybackStreamUri::decode)
            val source = local?.tag as? PlaybackAudioSourceObservation
            val isTranscoded = request?.transcodeProfile?.isOriginalStream == false && source?.routedToStream == true
            if (isTranscoded && supportsTranscodeOffsetFor(song.serverId, source)) return true
        }
        return false
    }

    fun buildActiveStreamSpec(
        song: Song?,
        profile: TranscodeProfile,
        audioTelemetry: PlaybackAudioTelemetry? = null,
    ): AudioStreamSpec? {
        if (song == null) return null
        val effectiveProfile = effectiveSourceProfile(
            requested = profile,
            local = song.serverId.isLocalFolderId || song.serverId.isPluginId,
            telemetry = audioTelemetry,
        )
        val isTranscoded = !effectiveProfile.isOriginalStream
        val observedOriginalInput = audioTelemetry?.input?.takeIf {
            song.serverId.isLocalFolderId || song.serverId.isPluginId || audioTelemetry.isSourceOriginal == true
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
                DolbyAtmosCodecMatcher.isDolbyAtmos(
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
            appliedReplayGainDb = host.effects.appliedReplayGainDb,
            badge = badge,
        )
    }

    private fun scheduleFfmpegRetry(error: PlaybackException): Boolean {
        val exo = host.player ?: return false
        val retry = host.decoderRetry ?: return false
        val item = exo.currentMediaItem ?: return false
        val queueItem = host.queueManager.currentSnapshot.currentItem ?: return false
        val period = (error as? ExoPlaybackException)?.mediaPeriodId ?: return false
        val periodIndex = exo.currentPeriodIndex
        val timeline = exo.currentTimeline
        if (item.mediaId != queueItem.queueItemId || periodIndex !in 0 until timeline.periodCount ||
            timeline.getUidOfPeriod(periodIndex) != period.periodUid
        ) return false
        val format = error.ffmpegRetryFormat() ?: return false
        if (!retry.tryBegin(item.mediaId, format)) return false

        host.mainScope.launch {
            // Let Media3 finish delivering the failed playback update before preparing again.
            yield()
            if (host.player !== exo || exo.playerError !== error || exo.currentMediaItem?.mediaId != item.mediaId ||
                host.queueManager.currentSnapshot.currentItem?.queueItemId != item.mediaId
            ) return@launch

            val local = item.localConfiguration
            val request = local?.uri?.toString()?.let(PlaybackStreamUri::decode)
            val source = local?.tag as? PlaybackAudioSourceObservation
            val position = audioDecoderRetryPosition(
                playerPositionMs = exo.currentPosition,
                request = request,
                routedToStream = source?.routedToStream == true,
                supportsTranscodeOffset = !host.currentSettings.offlineMode && supportsTranscodeOffsetFor(queueItem.song.serverId, source),
            )
            val index = exo.currentMediaItemIndex
            host.withInternalMutation {
                host.audioAnalytics?.clear()
                val offsetSec = position.newTimeOffsetSec
                if (request != null && offsetSec != null) {
                    exo.replaceMediaItem(index, item.withStreamOffset(request, offsetSec))
                    host.seekController.commitServerOffsetSeek(offsetSec.toLong() * 1_000L)
                }
                // Media3 positions are playlist-window-relative, including clipped CUE windows.
                exo.seekTo(index, position.playerPositionMs)
                exo.prepare()
            }
            host.refreshUiState()
        }
        return true
    }

    @MainThread
    private fun handleUnsupportedAudioTracks(
        queueItem: PlaybackQueueItem,
        exo: ExoPlayer,
        unsupportedMimes: List<String>,
    ) {
        when (
            scheduleCompatibleAudioFallbackRetry(
                queueItem = queueItem,
                exo = exo,
                unsupportedMimes = unsupportedMimes,
                triggeringError = null,
            )
        ) {
            CompatibleFallbackOutcome.SCHEDULED -> {
                nextTrackPreloader?.cancel()
                stopProgressTicker()
                host.effects.onPlaybackInterrupted()
                host.audioAnalytics?.clear()
                val snapshot = host.queueManager.currentSnapshot
                updateInterpolatorOnError(snapshot, true)
                applyPlayerErrorUiState(true, null, null)
            }
            CompatibleFallbackOutcome.IN_FLIGHT,
            CompatibleFallbackOutcome.NOT_ELIGIBLE -> Unit
            CompatibleFallbackOutcome.EXHAUSTED -> {
                val redactedCodecs = expandExcludedAudioCodecs(
                    compatibleAudioExcludedCodecs + unsupportedMimes,
                ).joinToString(",")
                runCatching {
                    Log.w(
                        "PlaybackEngine",
                        "compatibleAudioFallback exhausted server=${queueItem.song.serverId.value} " +
                            "step=$compatibleAudioFallbackStep codecs=$redactedCodecs",
                    )
                }
                diagnosticLogger.log(
                    level = PluginLogLevel.ERROR,
                    category = PluginLogCategory.PLAYBACK,
                    pluginId = queueItem.song.serverId.pluginIdOrNull,
                    event = "codec_fallback_exhausted",
                    message = "Compatible audio fallback exhausted for song=${queueItem.song.id} step=$compatibleAudioFallbackStep",
                    detail = "excludedCodecs=[$redactedCodecs]",
                )
                nextTrackPreloader?.cancel()
                stopProgressTicker()
                host.effects.onPlaybackInterrupted()
                host.audioAnalytics?.clear()
                host.withInternalMutation {
                    exo.playWhenReady = false
                    exo.stop()
                }
                val snapshot = host.queueManager.currentSnapshot
                updateInterpolatorOnError(snapshot, false)
                applyPlayerErrorUiState(false, resolveUnsupportedCodecErrorMessage(), PluginErrorCode.UNSUPPORTED)
            }
        }
    }

    @MainThread
    private fun handleCompatibleAudioFallbackForPlayerError(error: PlaybackException): CompatibleFallbackOutcome {
        if (!isCompatibleAudioDecoderFailureEligible(error)) return CompatibleFallbackOutcome.NOT_ELIGIBLE
        val exo = host.player ?: return CompatibleFallbackOutcome.NOT_ELIGIBLE
        val item = exo.currentMediaItem ?: return CompatibleFallbackOutcome.NOT_ELIGIBLE
        val queueItem = host.queueManager.currentSnapshot.currentItem ?: return CompatibleFallbackOutcome.NOT_ELIGIBLE
        if (item.mediaId != queueItem.queueItemId || !queueItem.song.serverId.isPluginId) {
            return CompatibleFallbackOutcome.NOT_ELIGIBLE
        }
        val failedMime = (error as? ExoPlaybackException)?.rendererFormat?.sampleMimeType
        return scheduleCompatibleAudioFallbackRetry(
            queueItem = queueItem,
            exo = exo,
            unsupportedMimes = listOfNotNull(failedMime),
            triggeringError = error,
        )
    }

    /**
     * Bounded 2-step compatible-audio fallback for plugin items:
     * - Step 1: excludes the failed codec family at the same quality tier so smart plugins can
     *   pick another playable codec without unnecessary quality downgrade.
     * - Step 2: if Step 1 still fails and current quality ceiling > [AudioQualityTier.HIGH],
     *   retries with `qualityOverride = AudioQualityTier.HIGH` so plugins ignoring `excludeCodecs`
     *   fall back to a widely playable codec.
     */
    @MainThread
    private fun scheduleCompatibleAudioFallbackRetry(
        queueItem: PlaybackQueueItem,
        exo: ExoPlayer,
        unsupportedMimes: Iterable<String>,
        triggeringError: PlaybackException?,
    ): CompatibleFallbackOutcome {
        if (!queueItem.song.serverId.isPluginId) return CompatibleFallbackOutcome.NOT_ELIGIBLE
        if (compatibleAudioFallbackQueueItemId != queueItem.queueItemId) {
            compatibleAudioFallbackQueueItemId = queueItem.queueItemId
            compatibleAudioFallbackStep = 0
            compatibleAudioExcludedCodecs.clear()
            compatibleAudioFallbackInFlight = false
        }
        if (compatibleAudioFallbackInFlight) return CompatibleFallbackOutcome.IN_FLIGHT

        compatibleAudioExcludedCodecs.addAll(expandExcludedAudioCodecs(unsupportedMimes))

        val nextStep: Int
        val qualityOverride: AudioQualityTier?
        when (compatibleAudioFallbackStep) {
            0 -> {
                nextStep = 1
                qualityOverride = null
            }
            1 -> {
                if (host.currentSettings.streamingQualityCeiling > AudioQualityTier.HIGH) {
                    nextStep = 2
                    qualityOverride = AudioQualityTier.HIGH
                } else {
                    return CompatibleFallbackOutcome.EXHAUSTED
                }
            }
            else -> return CompatibleFallbackOutcome.EXHAUSTED
        }

        val preservedPlayWhenReady = exo.playWhenReady
        val preservedPositionMs = resolveRetryPositionMs(
            exo = exo,
            queueItemId = queueItem.queueItemId,
            song = queueItem.song,
            fallbackPositionMs = host.queueManager.currentSnapshot.positionMs,
        )
        val excludeCodecsSnapshot = compatibleAudioExcludedCodecs.toList()
        compatibleAudioFallbackStep = nextStep
        compatibleAudioFallbackInFlight = true
        val scheduledGeneration = ++compatibleAudioFallbackGeneration

        runCatching {
            Log.w(
                "PlaybackEngine",
                "compatibleAudioFallback step=$nextStep server=${queueItem.song.serverId.value} " +
                    "excludeCodecs=${excludeCodecsSnapshot.joinToString(",")} " +
                    "qualityOverride=${qualityOverride?.wireKey ?: "same"}",
            )
        }
        diagnosticLogger.log(
            level = PluginLogLevel.WARN,
            category = PluginLogCategory.PLAYBACK,
            pluginId = queueItem.song.serverId.pluginIdOrNull,
            event = "codec_fallback_step",
            message = "Scheduling compatible audio fallback step=$nextStep for song=${queueItem.song.id}",
            detail = "excludeCodecs=[${excludeCodecsSnapshot.joinToString(",")}] qualityOverride=${qualityOverride?.wireKey ?: "same"}",
        )

        host.mainScope.launch {
            try {
                yield()
                if (host.player !== exo ||
                    (triggeringError != null && exo.playerError !== triggeringError) ||
                    exo.currentMediaItem?.mediaId != queueItem.queueItemId ||
                    host.queueManager.currentSnapshot.currentItem?.queueItemId != queueItem.queueItemId ||
                    compatibleAudioFallbackGeneration != scheduledGeneration
                ) {
                    return@launch
                }
                val currentIndex = exo.indexOfMediaId(queueItem.queueItemId)
                if (currentIndex < 0) return@launch
                compatibleAudioFallbackInFlight = false
                onPluginCompatibleFallback?.invoke(
                    queueItem.song.serverId,
                    queueItem.song.id,
                    excludeCodecsSnapshot,
                    qualityOverride,
                )
                val profile = host.activeTranscodeProfile()
                val rebuiltItem = queueRestoreProvider().buildMediaItemForQueueItem(
                    item = queueItem,
                    profile = profile,
                    timeOffsetSec = null,
                    qualityTierOverride = qualityOverride,
                )
                host.queueManager.updatePositionMs(preservedPositionMs)
                host.withInternalMutation {
                    host.audioAnalytics?.clear()
                    exo.replaceMediaItem(currentIndex, rebuiltItem)
                    exo.seekTo(currentIndex, preservedPositionMs)
                    exo.playWhenReady = preservedPlayWhenReady
                    exo.prepare()
                    if (preservedPlayWhenReady) {
                        exo.play()
                    }
                }
                host.refreshUiState()
            } finally {
                if (compatibleAudioFallbackGeneration == scheduledGeneration) {
                    compatibleAudioFallbackInFlight = false
                }
            }
        }
        return CompatibleFallbackOutcome.SCHEDULED
    }

    private fun resolveUnsupportedCodecErrorMessage(): String =
        resolveString?.let { resolver ->
            runCatching { resolver(R.string.playback_error_audio_codec_unsupported, emptyArray()) }
                .getOrNull()
                ?.takeIf { it.isNotBlank() }
        } ?: FALLBACK_AUDIO_CODEC_UNSUPPORTED_MESSAGE

    /**
     * Performs at most one forced stream re-resolution and MediaSource rebuild for the current
     * plugin item when an HLS/DASH manifest or segment URL expires with HTTP 403/410.
     * Strictly ignores all DRM errors (6000..6008 / [DrmCallbackStageException]) so license
     * denials are never misclassified as URL expiry.
     */
    private fun scheduleAdaptiveUrlRefreshRetry(error: PlaybackException): Boolean {
        if (!isAdaptiveUrlExpiryEligible(error)) return false
        val exo = host.player ?: return false
        val item = exo.currentMediaItem ?: return false
        val queueItem = host.queueManager.currentSnapshot.currentItem ?: return false
        if (item.mediaId != queueItem.queueItemId || !queueItem.song.serverId.isPluginId) return false
        if (adaptiveUrlRefreshAttemptedQueueItemId == queueItem.queueItemId) return false

        val preservedPlayWhenReady = exo.playWhenReady
        val preservedPositionMs = resolveRetryPositionMs(
            exo = exo,
            queueItemId = queueItem.queueItemId,
            song = queueItem.song,
            fallbackPositionMs = host.queueManager.currentSnapshot.positionMs,
        )
        adaptiveUrlRefreshAttemptedQueueItemId = queueItem.queueItemId
        diagnosticLogger.log(
            level = PluginLogLevel.WARN,
            category = PluginLogCategory.PLAYBACK,
            pluginId = queueItem.song.serverId.pluginIdOrNull,
            event = "adaptive_url_refresh_retry",
            message = "Scheduling single adaptive URL refresh retry for song=${queueItem.song.id}",
        )

        host.mainScope.launch {
            yield()
            if (host.player !== exo ||
                exo.playerError !== error ||
                exo.currentMediaItem?.mediaId != queueItem.queueItemId ||
                host.queueManager.currentSnapshot.currentItem?.queueItemId != queueItem.queueItemId
            ) {
                return@launch
            }
            val currentIndex = exo.indexOfMediaId(queueItem.queueItemId)
            if (currentIndex < 0) return@launch
            onPluginRetryCurrentTrack?.invoke(queueItem.song.serverId, queueItem.song.id)
            val profile = host.activeTranscodeProfile()
            val rebuiltItem = queueRestoreProvider().buildMediaItemForQueueItem(
                item = queueItem,
                profile = profile,
                timeOffsetSec = null,
            )
            host.queueManager.updatePositionMs(preservedPositionMs)
            host.withInternalMutation {
                host.audioAnalytics?.clear()
                exo.replaceMediaItem(currentIndex, rebuiltItem)
                exo.seekTo(currentIndex, preservedPositionMs)
                exo.playWhenReady = preservedPlayWhenReady
                exo.prepare()
            }
            host.refreshUiState()
        }
        return true
    }

    private fun resolveRetryPositionMs(
        exo: ExoPlayer,
        queueItemId: String,
        song: Song,
        fallbackPositionMs: Long,
    ): Long {
        if (exo.currentMediaItem?.mediaId != queueItemId) {
            return fallbackPositionMs.coerceAtLeast(0L)
        }
        val rawPlayerPosMs = exo.currentPosition.coerceAtLeast(0L)
        if (rawPlayerPosMs > 0L) {
            val durationMs = resolveDurationMs(exo, song)
            return if (host.seekController.activeQueueItemId == queueItemId) {
                host.seekController.resolveEffectivePositionMs(rawPlayerPosMs, durationMs)
            } else {
                rawPlayerPosMs
            }
        }
        return currentEffectivePositionMs(exo, song).coerceAtLeast(0L)
    }

    companion object {
        private val DOLBY_FAMILY_MIMES = setOf(
            "audio/eac3-joc",
            "audio/eac3",
            "audio/ec-3",
            "audio/ac3",
            "audio/ac-3",
        )
        private val DOLBY_EXPANDED_MIMES = listOf(
            "audio/eac3-joc",
            "audio/eac3",
            "audio/ac3",
        )
        internal const val FALLBACK_AUDIO_CODEC_UNSUPPORTED_MESSAGE =
            "This device does not support the encrypted audio codec for this track."

        internal fun expandExcludedAudioCodecs(mimes: Iterable<String>): List<String> {
            val result = LinkedHashSet<String>()
            for (raw in mimes) {
                val normalized = raw.trim().lowercase(Locale.ROOT)
                if (!normalized.startsWith("audio/") || normalized.length <= "audio/".length) continue
                if (normalized in DOLBY_FAMILY_MIMES) {
                    result.addAll(DOLBY_EXPANDED_MIMES)
                    result.add(normalized)
                } else {
                    result.add(normalized)
                }
            }
            return result.toList()
        }

        internal fun isCompatibleAudioDecoderFailureEligible(error: PlaybackException): Boolean {
            val code = error.errorCode
            if (code in PlaybackException.ERROR_CODE_DRM_UNSPECIFIED..PlaybackException.ERROR_CODE_DRM_LICENSE_EXPIRED) {
                return false
            }
            val isDecoderOrAudioInitError = when (code) {
                PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
                PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
                PlaybackException.ERROR_CODE_DECODING_FAILED,
                PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED -> true
                else -> false
            }
            if (!isDecoderOrAudioInitError) return false
            val chain = MediaDrmErrorExtractor.walkCauseChain(error)
            if (chain.any {
                    it is DrmCallbackStageException ||
                        it is DrmNativeStageException ||
                        MediaDrmErrorExtractor.isMediaDrmStateThrowable(it) ||
                        it is UnsupportedDrmException ||
                        it is DeniedByServerException
                }
            ) {
                return false
            }
            return true
        }

        internal fun isAdaptiveUrlExpiryEligible(error: PlaybackException): Boolean {
            val code = error.errorCode
            if (code in PlaybackException.ERROR_CODE_DRM_UNSPECIFIED..PlaybackException.ERROR_CODE_DRM_LICENSE_EXPIRED) {
                return false
            }
            val chain = MediaDrmErrorExtractor.walkCauseChain(error)
            if (chain.any {
                    it is DrmCallbackStageException ||
                        it is DrmNativeStageException ||
                        MediaDrmErrorExtractor.isMediaDrmStateThrowable(it)
                }
            ) {
                return false
            }
            return chain.any { it is AdaptiveMediaUrlExpiredException }
        }
        private const val MIN_STALL_REWIND_MS: Long = 100L
        private const val STALL_RECOVERY_BACKWARD_TOLERANCE_MS: Long = 100L
        private const val STALL_RECOVERY_DRIFT_TOLERANCE_MS: Long = 2_000L
        private const val STALL_RECOVERY_COOLDOWN_MS: Long = 2_000L

        internal fun resolveStallRecoveryTargetMs(
            currentPositionMs: Long,
            lostBufferedMs: Long,
            resumePositionMs: Long?,
            durationMs: Long,
        ): Long? {
            if (lostBufferedMs < MIN_STALL_REWIND_MS) return null
            if (resumePositionMs != null && resumePositionMs < 0L) return null
            val safeCurrentMs = currentPositionMs.coerceAtLeast(0L)
            val rawTargetMs = resumePositionMs ?: if (safeCurrentMs > lostBufferedMs) safeCurrentMs - lostBufferedMs else 0L
            val maxAllowedDeltaMs = if (lostBufferedMs > Long.MAX_VALUE - STALL_RECOVERY_DRIFT_TOLERANCE_MS) Long.MAX_VALUE else lostBufferedMs + STALL_RECOVERY_DRIFT_TOLERANCE_MS
            val deltaMs = safeCurrentMs - rawTargetMs
            if (deltaMs < -STALL_RECOVERY_BACKWARD_TOLERANCE_MS || deltaMs > maxAllowedDeltaMs) return null
            val boundedMax = if (durationMs > 0L) minOf(safeCurrentMs, durationMs) else safeCurrentMs
            return rawTargetMs.coerceIn(0L, boundedMax)
        }
    }
}
