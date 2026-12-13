package com.amplayer.navidrome.core.playback

import android.media.AudioManager
import androidx.annotation.MainThread
import androidx.media3.common.C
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
import com.amplayer.navidrome.core.model.AudioDeviceCategory
import com.amplayer.navidrome.core.model.AudioFormat
import com.amplayer.navidrome.core.model.AudioQualityBadge
import com.amplayer.navidrome.core.model.AudioStreamSpec
import com.amplayer.navidrome.core.model.DolbyAtmosCodecMatcher
import com.amplayer.navidrome.core.model.DsdDeliveryMode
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
import com.amplayer.navidrome.core.playback.stream.safePlaybackMessage
import java.io.IOException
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
    private val applyPlayerErrorUiState: (retrying: Boolean, errorMessage: String?) -> Unit,
    private val resolveString: PlaybackStringResolver? = null,
    private val onPluginRetryCurrentTrack: ((serverId: ServerId, songId: String) -> Unit)? = null,
) {
    var onOutputBackendConfigChanged: (() -> Unit)? = null

    private val dopReprepareQueued = AtomicBoolean(false)
    private var adaptiveUrlRefreshAttemptedQueueItemId: String? = null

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
    }

    private fun Timeline.mediaIdForPeriod(uid: Any): String? {
        val index = getIndexOfPeriod(uid)
        if (index !in 0 until periodCount) return null
        val windowIndex = getPeriod(index, Timeline.Period()).windowIndex
        return getWindow(windowIndex, Timeline.Window()).mediaItem.mediaId
    }

    @MainThread
    fun onSettingsUpdated(
        previous: PlaybackSettings,
        updated: PlaybackSettings,
        hasAppliedInitialSettings: Boolean,
        snapshot: PlaybackQueueSnapshot,
    ) {
        val outputConfigChanged =
            previous.outputBackendPreference != updated.outputBackendPreference ||
                previous.directBypass != updated.directBypass ||
                previous.playbackSpeed != updated.playbackSpeed
        val dsdConfigChanged =
            outputConfigChanged || previous.dsdOutputMode != updated.dsdOutputMode
        if (outputConfigChanged) {
            onOutputBackendConfigChanged?.invoke()
        }
        var repreparedCurrentTrack = false
        if (dsdConfigChanged) {
            PlaybackOutputRoutes.resetDopProbeCache()
            val activeDsd = host.uiStateValue.audioTelemetry?.dsdDeliveryMode
            if (activeDsd == DsdDeliveryMode.DOP || activeDsd == DsdDeliveryMode.DSD_TO_PCM) {
                reprepareCurrentTrackPreservingPosition()
                repreparedCurrentTrack = true
            }
        }
        val activeSong = snapshot.currentItem?.song
        val pluginQualityChanged = previous.streamingQualityCeiling != updated.streamingQualityCeiling
        val subsonicProfileChanged =
            networkStreamPolicy.currentProfile(previous) != networkStreamPolicy.currentProfile(updated)
        if (pluginQualityChanged && (hasAppliedInitialSettings || activeSong != null)) {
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
            activeSong.serverId.isSubsonicServerId -> subsonicProfileChanged
            else -> false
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
        if (changed && host.uiStateValue.audioTelemetry?.dsdDeliveryMode == DsdDeliveryMode.DOP) {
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
                exo.playbackState == Player.STATE_IDLE ||
                exo.playbackState == Player.STATE_ENDED ||
                exo.playerError != null ||
                !exo.isCurrentMediaItemSeekable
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
        host.queueManager.updatePositionMs(currentPos)
        PlaybackOutputRoutes.resetDopProbeCache()
        queueRestoreProvider().loadSnapshotIntoPlayer(
            snapshot = host.queueManager.currentSnapshot,
            autoPlay = exo.playWhenReady,
            prepareImmediately = true,
        )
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
        onPluginAuthRevisionChanged?.invoke()
        nextTrackPreloader?.cancel()
        val snapshot = host.queueManager.currentSnapshot
        val hasPluginItems = snapshot.items.any { it.song.serverId.isPluginId }
        if (!hasPluginItems) return
        val exo = host.player
        val currentIsPreview = isCurrentItemPreview(exo)
        host.audioAnalytics?.clear()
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
    }

    @MainThread
    fun onNetworkSwitched() {
        adaptiveUrlRefreshAttemptedQueueItemId = null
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

        host.clearErrorMessage()
        nextTrackPreloader?.cancel()
        host.effects.cancelCrossfade()
        host.effects.resetCrossfadeAttempt()
        host.decoderRetry?.onCurrentItem(null)
        adaptiveUrlRefreshAttemptedQueueItemId = null
        if (song.serverId.isPluginId) {
            onPluginRetryCurrentTrack?.invoke(song.serverId, song.id)
        }

        val targetPositionMs = resolveRetryPositionMs(exo, currentItem.queueItemId, song, snapshot.positionMs)
        host.queueManager.updatePositionMs(targetPositionMs)
        val currentIndex = exo.indexOfMediaId(currentItem.queueItemId)
        if (exo.mediaItemCount == 0 || currentIndex < 0) {
            queueRestoreProvider().loadSnapshotIntoPlayer(
                snapshot = host.queueManager.currentSnapshot,
                autoPlay = autoPlay,
                prepareImmediately = true,
            )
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
        val retrying = scheduleFfmpegRetry(error) || scheduleAdaptiveUrlRefreshRetry(error)
        val snapshot = host.queueManager.currentSnapshot
        updateInterpolatorOnError(snapshot, retrying)
        applyPlayerErrorUiState(
            retrying,
            if (retrying) null else error.safePlaybackMessage(resolveString = resolveString),
        )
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
        val isPluginTrack = song.serverId.isPluginId
        val isTranscoded = !isPluginTrack &&
            request?.transcodeProfile?.isOriginalStream == false &&
            source?.routedToStream == true
        val supportsTranscodeOffset = !isPluginTrack &&
            !host.currentSettings.offlineMode &&
            host.serversById[song.serverId]?.capabilities?.supportsTranscodeOffset == true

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

    fun resolveCurrentItemSeekable(exo: Player?, song: Song?): Boolean {
        if (song == null) return false
        val currentId = host.queueManager.currentSnapshot.currentItem?.queueItemId ?: return false
        if (exo == null || exo.playbackState == Player.STATE_IDLE || exo.currentMediaItem?.mediaId != currentId) {
            return true
        }
        if (exo.isCurrentMediaItemSeekable) return true
        // Non-plugin Subsonic transcoded streams remain seekable via server-side timeOffsetSec.
        if (!song.serverId.isPluginId && !host.currentSettings.offlineMode) {
            val local = exo.currentMediaItem?.localConfiguration
            val request = local?.uri?.toString()?.let(PlaybackStreamUri::decode)
            val source = local?.tag as? PlaybackAudioSourceObservation
            val isTranscoded = request?.transcodeProfile?.isOriginalStream == false && source?.routedToStream == true
            val supportsTranscodeOffset = host.serversById[song.serverId]?.capabilities?.supportsTranscodeOffset == true
            if (isTranscoded && supportsTranscodeOffset) return true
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
                supportsTranscodeOffset = !host.currentSettings.offlineMode &&
                    host.serversById[queueItem.song.serverId]?.capabilities?.supportsTranscodeOffset == true,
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
        internal fun isAdaptiveUrlExpiryEligible(error: PlaybackException): Boolean {
            val code = error.errorCode
            if (code in PlaybackException.ERROR_CODE_DRM_UNSPECIFIED..PlaybackException.ERROR_CODE_DRM_LICENSE_EXPIRED) {
                return false
            }
            val chain = generateSequence<Throwable>(error) { it.cause }.take(12).toList()
            if (chain.any { it is DrmCallbackStageException }) return false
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
            val safeCurrentMs = currentPositionMs.coerceAtLeast(0L)
            val rawTargetMs = resumePositionMs ?: (safeCurrentMs - lostBufferedMs).coerceAtLeast(0L)
            val deltaMs = safeCurrentMs - rawTargetMs
            if (deltaMs < -STALL_RECOVERY_BACKWARD_TOLERANCE_MS ||
                deltaMs > lostBufferedMs + STALL_RECOVERY_DRIFT_TOLERANCE_MS
            ) {
                return null
            }
            val boundedMax = if (durationMs > 0L) minOf(safeCurrentMs, durationMs) else safeCurrentMs
            return rawTargetMs.coerceIn(0L, boundedMax)
        }
    }
}
