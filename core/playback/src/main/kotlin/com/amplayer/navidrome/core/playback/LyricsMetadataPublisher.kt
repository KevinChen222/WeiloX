package com.amplayer.navidrome.core.playback

import androidx.annotation.MainThread
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.amplayer.navidrome.core.model.LyricsTrack
import com.amplayer.navidrome.core.model.PlaybackQueueItem
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.lyrics.ColorOsLyricInfoFormatter
import com.amplayer.navidrome.core.playback.lyrics.ExternalLyricsSource
import com.amplayer.navidrome.core.playback.lyrics.resolveLockscreenLyricFrame
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Main-thread collaborator owned by [PlaybackEngine] that merges per-track artwork, ColorOS
 * status-bar `lyricInfo`, and lockscreen subtitle overrides into a single [MediaMetadata] overlay
 * so independent updates never clobber each other.
 */
@UnstableApi
internal class LyricsMetadataPublisher(
    private val mainScope: CoroutineScope,
    private val externalLyricsSource: ExternalLyricsSource,
    private val songMetadataBuilder: (
        song: Song,
        artworkBytes: ByteArray?,
        artworkUri: String?,
        lyricInfoJson: String?,
        lyricInfoRevision: Int?,
        artistOverride: String?,
    ) -> MediaMetadata,
    private val artworkFetcher: suspend (Song) -> Pair<ByteArray?, String?>,
    private val playerProvider: () -> ExoPlayer?,
    private val currentQueueItemProvider: () -> PlaybackQueueItem?,
    private val settingsProvider: () -> PlaybackSettings,
    private val hasNetworkProvider: () -> Boolean,
    private val currentEffectivePositionMs: (ExoPlayer, Song?) -> Long,
    private val withInternalMutation: (() -> Unit) -> Unit,
    private val isPlayingProvider: (ExoPlayer) -> Boolean = { it.isPlaying },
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

    @MainThread
    fun resetAll() {
        artworkFetchJob?.cancel()
        artworkFetchJob = null
        cancelExternalLyricsObservation()
        cancelLockscreenLyricsScheduler()
        latestExternalLyricsTrack = null
        latestExternalLyricsQueueItemId = null
        currentTrackMetadataOverlay = null
    }

    @MainThread
    fun updateDeviceLockScreenState(isInteractive: Boolean, isKeyguardLocked: Boolean): Boolean {
        val changed = isDeviceInteractive != isInteractive || isDeviceKeyguardLocked != isKeyguardLocked
        isDeviceInteractive = isInteractive
        isDeviceKeyguardLocked = isKeyguardLocked
        return changed
    }

    @MainThread
    fun prepareOverlayForTrack(currentId: String?) {
        if (currentTrackMetadataOverlay?.queueItemId != currentId) {
            cancelLockscreenLyricsScheduler()
            latestExternalLyricsTrack = null
            latestExternalLyricsQueueItemId = null
            currentTrackMetadataOverlay = currentId?.let { CurrentTrackMetadataOverlay(queueItemId = it) }
        }
    }

    @MainThread
    fun reapplyOverlayIfPresent(currentItem: PlaybackQueueItem) {
        val overlay = currentTrackMetadataOverlay?.takeIf { it.queueItemId == currentItem.queueItemId }
        if (overlay != null &&
            (overlay.artworkBytes != null || overlay.artworkUri != null ||
                overlay.lyricInfoJson != null || overlay.lockscreenSubtitleOverride != null)
        ) {
            applyCurrentTrackMetadataOverlay(currentItem)
        }
    }

    @MainThread
    fun onNoActiveTrack() {
        cancelExternalLyricsObservation()
        cancelLockscreenLyricsScheduler()
    }

    @MainThread
    fun fetchArtworkForCurrentTrack(queueItem: PlaybackQueueItem) {
        val expectedPlayer = playerProvider() ?: return
        val previousArtworkJob = artworkFetchJob
        // Enter the shared artwork request before releasing the previous track's waiter.
        artworkFetchJob = mainScope.launch(start = CoroutineStart.UNDISPATCHED) {
            val (artworkBytes, artworkUri) = artworkFetcher(queueItem.song)
            if (artworkBytes == null && artworkUri == null) return@launch

            if (playerProvider() !== expectedPlayer || currentQueueItemProvider()?.queueItemId != queueItem.queueItemId) {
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
        val formattedPair = ColorOsLyricInfoFormatter.formatWithConditionalRevision(
            song = activeItem.song,
            track = track,
            previousLogicalJson = baseOverlay.lyricInfoLogicalJson,
            nextRevisionProvider = { nextLyricInfoRevision(exo, baseOverlay.lyricInfoRevision) },
            showTranslation = showTranslation,
            artistOverride = baseOverlay.lockscreenSubtitleOverride,
        )
        if (formattedPair != null) {
            if (formattedPair.logicalJson == baseOverlay.lyricInfoLogicalJson) return
            currentTrackMetadataOverlay = baseOverlay.copy(
                lyricInfoJson = formattedPair.revisionedJson,
                lyricInfoLogicalJson = formattedPair.logicalJson,
                lyricInfoRevision = formattedPair.revision,
                hasPublishedLyricInfo = true,
            )
            applyCurrentTrackMetadataOverlay(activeItem)
            return
        }

        val targetLogicalJson = if (baseOverlay.hasPublishedLyricInfo) {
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
        val targetJson = if (targetLogicalJson != null) {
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
            hasPublishedLyricInfo = false,
        )
        applyCurrentTrackMetadataOverlay(activeItem)
    }

    @MainThread
    fun syncExternalLyricsForCurrentTrack(forceRestart: Boolean = false) {
        val currentItem = currentQueueItemProvider()
        val exo = playerProvider()
        val currentSettings = settingsProvider()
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

        val allowOnline = !currentSettings.offlineMode && hasNetworkProvider()
        val alreadyObservingCurrentTrack = !forceRestart &&
            externalLyricsJob?.isActive == true &&
            externalLyricsQueueItemId == currentItem.queueItemId
        // Defer plugin external lyrics sync until the player reaches STATE_READY so getLyric
        // never contends with getMediaSource on track start, while still clearing stale lyrics
        // from the previous track immediately.
        if (currentItem.song.serverId.isPluginId &&
            !alreadyObservingCurrentTrack &&
            exo.playbackState != Player.STATE_READY
        ) {
            cancelExternalLyricsObservation()
            latestExternalLyricsTrack = null
            latestExternalLyricsQueueItemId = null
            syncLockscreenLyricsScheduler()
            return
        }

        if (alreadyObservingCurrentTrack &&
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
                val liveSettings = settingsProvider()
                val stillEnabled = liveSettings.statusBarLyricsEnabled || liveSettings.lockscreenLyricsEnabled
                if (playerProvider() !== expectedPlayer || !stillEnabled) return@collectLatest
                val activeItem = currentQueueItemProvider() ?: return@collectLatest
                if (activeItem.queueItemId != currentItem.queueItemId) return@collectLatest

                latestExternalLyricsTrack = snapshot.track
                latestExternalLyricsQueueItemId = activeItem.queueItemId
                latestExternalLyricsShowTranslation = snapshot.showTranslation

                if (liveSettings.statusBarLyricsEnabled) {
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
    fun syncLockscreenLyricsScheduler() {
        cancelLockscreenLyricsScheduler()
        val exo = playerProvider()
        val currentItem = currentQueueItemProvider()
        val currentSettings = settingsProvider()
        val track = latestExternalLyricsTrack?.takeIf {
            currentItem != null && latestExternalLyricsQueueItemId == currentItem.queueItemId && it.isSynced
        }
        val canRun = currentSettings.lockscreenLyricsEnabled &&
            isDeviceInteractive &&
            isDeviceKeyguardLocked &&
            exo != null &&
            isPlayingProvider(exo) &&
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
                val liveExo = playerProvider()?.takeIf { it === activeExo && isPlayingProvider(it) } ?: break
                val liveItem = currentQueueItemProvider()
                    ?.takeIf { it.queueItemId == activeItem.queueItemId } ?: break
                val liveTrack = latestExternalLyricsTrack
                    ?.takeIf { latestExternalLyricsQueueItemId == liveItem.queueItemId && it.isSynced } ?: break
                if (!settingsProvider().lockscreenLyricsEnabled || !isDeviceInteractive || !isDeviceKeyguardLocked) {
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
        if (settingsProvider().statusBarLyricsEnabled &&
            baseOverlay.hasPublishedLyricInfo &&
            latestExternalLyricsQueueItemId == queueItem.queueItemId
        ) {
            val formattedPair = ColorOsLyricInfoFormatter.formatWithConditionalRevision(
                song = queueItem.song,
                track = latestExternalLyricsTrack,
                previousLogicalJson = baseOverlay.lyricInfoLogicalJson,
                nextRevisionProvider = { nextLyricInfoRevision(playerProvider(), baseOverlay.lyricInfoRevision) },
                showTranslation = latestExternalLyricsShowTranslation,
                artistOverride = displayText,
            )
            if (formattedPair != null &&
                formattedPair.logicalJson != baseOverlay.lyricInfoLogicalJson &&
                formattedPair.revisionedJson != null
            ) {
                updatedLyricInfoJson = formattedPair.revisionedJson
                updatedLyricInfoLogicalJson = formattedPair.logicalJson
                updatedLyricInfoRevision = formattedPair.revision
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
        val exo = playerProvider() ?: return
        if (currentQueueItemProvider()?.queueItemId != queueItem.queueItemId) return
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

    companion object {
        private const val LYRIC_INFO_REVISION_BASE: Int = 10_000
    }
}
