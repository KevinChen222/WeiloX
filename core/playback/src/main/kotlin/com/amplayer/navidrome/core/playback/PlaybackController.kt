package com.amplayer.navidrome.core.playback

import android.content.Intent
import com.amplayer.navidrome.core.database.OfflineDownloadRecord
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.AudioBufferProfile
import com.amplayer.navidrome.core.model.AudioOutputBackendPreference
import com.amplayer.navidrome.core.model.DsdOutputMode
import com.amplayer.navidrome.core.model.DspSettings
import com.amplayer.navidrome.core.model.PerDeviceAudioProfile
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.QueueSourceContext
import com.amplayer.navidrome.core.model.QueueSourceType
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.UsbDacDevicePreference
import com.amplayer.navidrome.core.playback.dsp.EqPreset
import com.amplayer.navidrome.core.playback.dsp.EqualizerState
import com.amplayer.navidrome.core.playback.sync.PodcastResumeCheckpoint
import com.amplayer.navidrome.core.playback.sync.RemotePlayQueuePrompt
import com.amplayer.navidrome.core.playback.timer.SleepTimerState
import com.amplayer.navidrome.core.source.AudioQualityTier
import kotlinx.collections.immutable.ImmutableList
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow

/**
 * Core playback transport, queue, favorites, sleep timer, and speed control surface.
 */
interface PlaybackTransportController {
    val playbackState: StateFlow<PlaybackUiState>
    val sleepTimerState: StateFlow<SleepTimerState>

    /**
     * Position-tick-free stream of committed podcast episode resume checkpoints so UI coordinators
     * can update episode progress badges without subscribing to high-frequency [playbackState] ticks.
     */
    val podcastResumeCheckpoints: Flow<PodcastResumeCheckpoint>
        get() = emptyFlow()

    /**
     * Returns a smooth, strictly monotonic playback position in milliseconds suitable for
     * 60Hz–120Hz animations (live lyrics sweep, interlude dots) without increasing background
     * [playbackState] polling frequency.
     */
    fun currentInterpolatedPositionMs(): Long = playbackState.value.positionMs

    /** Connects to the background [PlaybackService] using application context only. */
    fun connect()

    /** Releases the UI-side MediaController connection without interrupting background playback. */
    fun disconnect()

    fun playSongs(
        songs: List<Song>,
        startIndex: Int = 0,
        sourceContext: QueueSourceContext? = null,
        shuffle: Boolean = false,
    )

    /** Revalidate a scoped UI action when the playback service eventually consumes it. */
    fun playSongsIfCurrent(
        songs: List<Song>,
        startIndex: Int,
        sourceContext: QueueSourceContext?,
        shuffle: Boolean,
        isCurrent: () -> Boolean,
    ) {
        if (isCurrent()) playSongs(songs, startIndex, sourceContext, shuffle)
    }

    fun enqueueSongIfCurrent(song: Song, next: Boolean, isCurrent: () -> Boolean) {
        if (!isCurrent()) return
        if (next) playNext(song) else playLater(song)
    }

    fun playAlbum(
        album: Album,
        songs: List<Song>,
        startIndex: Int = 0,
        shuffle: Boolean = false,
    )

    /**
     * Replaces the active queue with [songs] starting at [startIndex] and seeks directly to
     * [initialPositionMs] before starting playback.
     */
    fun playSongsAtPosition(
        songs: List<Song>,
        startIndex: Int = 0,
        sourceContext: QueueSourceContext? = null,
        shuffle: Boolean = false,
        initialPositionMs: Long = 0L,
    ) {
        playSongs(songs, startIndex, sourceContext, shuffle)
        if (initialPositionMs > 0L) seekTo(initialPositionMs)
    }

    /**
     * Starts sequential playback of podcast [episodes] belonging to [podcast] with [QueueSourceType.PODCAST],
     * optionally resuming the selected episode at [initialPositionMs].
     */
    fun playPodcastEpisodes(
        podcast: Podcast,
        episodes: List<Song>,
        startIndex: Int = 0,
        initialPositionMs: Long = 0L,
    ) {
        playSongsAtPosition(
            songs = episodes,
            startIndex = startIndex,
            sourceContext = QueueSourceContext(
                title = podcast.title,
                type = QueueSourceType.PODCAST,
                sourceId = podcast.id,
            ),
            shuffle = false,
            initialPositionMs = initialPositionMs,
        )
    }

    /**
     * Atomically clears the active queue, enqueues and plays only [song], and disables Autoplay
     * so playback stops cleanly when the track finishes.
     */
    fun playSingleSongOnly(song: Song) = Unit

    fun playNext(song: Song)

    fun playNext(songs: List<Song>)

    fun playLater(song: Song)

    fun playLater(songs: List<Song>)

    /**
     * Appends [songs] into `QueueSection.CONTINUATION` when the active queue item still matches
     * [expectedCurrentQueueItemId], syncing Media3 without interrupting active playback.
     */
    fun appendContinuationSongs(
        expectedCurrentQueueItemId: String,
        songs: List<Song>,
        sourceContextUpdate: QueueSourceContext? = null,
    ) = Unit

    fun removeQueueItem(queueItemId: String)

    fun moveQueueItem(fromIndex: Int, toIndex: Int)

    fun skipToQueueIndex(index: Int)

    fun togglePlayPause()

    fun play()

    fun pause()

    /**
     * Immediately stops playback, cancels pending jobs/crossfade, clears ExoPlayer items
     * and the in-memory queue so switching servers starts cleanly with zero stale audio.
     */
    fun stopAndClearQueue()

    fun seekTo(positionMs: Long)

    /**
     * Adjusts the current playback position by [deltaMs] (clamped to `0L..durationMs`), working
     * seamlessly whether playback is currently playing or paused.
     */
    fun seekBy(deltaMs: Long) {
        val state = playbackState.value
        val target = computeClampedRelativePositionMs(
            currentPositionMs = currentInterpolatedPositionMs(),
            deltaMs = deltaMs,
            durationMs = state.durationMs,
        )
        seekTo(target)
    }

    fun skipToNext()

    fun skipToPrevious()

    fun toggleShuffle()

    fun cycleRepeatMode()

    fun toggleAutoplay()

    fun toggleFavoriteCurrent()

    fun toggleFavorite(song: Song)

    fun toggleFavoriteAlbum(album: Album)

    fun toggleFavoriteArtist(artist: Artist)

    fun updateSongRating(
        serverId: ServerId,
        songId: String,
        rating: Int?,
    ) = Unit

    fun clearError()

    /**
     * Rebuilds the media source for the current queue item only, clears any displayed error,
     * and preserves playback intent so the user can retry after transient DRM or network failures.
     */
    fun retryCurrentPlayback() = play()

    // --- Sleep Timer ---

    fun startSleepTimer(minutes: Int)

    fun startSleepTimerEndOfTrack()

    fun cancelSleepTimer()

    // --- Playback Speed & Pitch ---

    fun setPlaybackSpeed(speed: Float)

    fun setPodcastOnlyPlaybackSpeedEnabled(enabled: Boolean) = Unit

    fun setLockPitch(lockPitch: Boolean)
}

/**
 * Offline downloads, offline mode, and offline sync trigger control surface.
 */
interface PlaybackDownloadController {
    fun setOfflineMode(enabled: Boolean)

    fun observeDownloads(serverId: ServerId): Flow<ImmutableList<OfflineDownloadRecord>>

    fun observeDownloadedSongIds(serverId: ServerId): Flow<Set<String>>

    fun downloadSong(song: Song, quality: OfflineDownloadQuality? = null)

    fun downloadAlbum(album: Album, songs: List<Song>, quality: OfflineDownloadQuality? = null)

    fun downloadPlaylist(playlist: Playlist, songs: List<Song>, quality: OfflineDownloadQuality? = null)

    fun pauseDownload(serverId: ServerId, songId: String)

    fun resumeDownload(serverId: ServerId, songId: String)

    fun retryDownload(serverId: ServerId, songId: String)

    fun deleteDownload(serverId: ServerId, songId: String)

    fun deleteAllDownloads(serverId: ServerId)

    fun getOfflineDownloadsUsedBytes(): Long

    fun triggerOfflineSync()
}

/**
 * Streaming audio cache inspection and quota management surface.
 */
interface PlaybackCacheController {
    fun getStreamCacheUsedBytes(): Long

    fun getStreamCacheUsageByServer(): Map<ServerId, Long> = emptyMap()

    fun clearStreamCache()

    suspend fun clearStreamCacheForServer(serverId: ServerId): Long = 0L

    fun updateStreamCacheQuotaMb(limitMb: Int)

    fun getEncryptedSegmentCacheUsedBytes(): Long = 0L

    fun clearEncryptedSegmentCache() = Unit

    suspend fun clearEncryptedSegmentCacheForServer(serverId: ServerId): Long = 0L

    fun updateEncryptedSegmentCacheQuotaMb(limitMb: Int) = Unit
}

/**
 * Audio output backend, equalizer, Hi-Fi DSP, buffer profile, and per-device audio settings surface.
 */
interface PlaybackAudioOutputController {
    val eqState: StateFlow<EqualizerState>

    fun setEqEnabled(enabled: Boolean)

    fun selectEqPreset(preset: EqPreset)

    fun setEqBandLevel(bandIndex: Int, levelMb: Int)

    fun createSystemEqualizerIntent(): Intent

    fun setDirectBypass(enabled: Boolean) = Unit

    fun setOutputBackendPreference(preference: AudioOutputBackendPreference) = Unit

    fun setBufferProfile(profile: AudioBufferProfile) = Unit

    fun setDspSettings(dspSettings: DspSettings) = Unit

    fun setPerDeviceProfilesEnabled(enabled: Boolean) = Unit

    fun updatePerDeviceProfile(profile: PerDeviceAudioProfile) = Unit

    fun setDsdOutputMode(mode: DsdOutputMode) = Unit

    fun setUsbExclusiveEnabled(enabled: Boolean) = Unit

    fun setPauseOnDirectOutputFailure(enabled: Boolean) = Unit

    fun selectAndConnectUsbDevice(deviceKey: String? = null) = Unit

    fun retryUsbDeviceConnection() = Unit

    fun releaseUsbDevice(disableExclusive: Boolean = false) = Unit

    fun refreshUsbDevices() = Unit

    fun acknowledgeUsbVolumeWarning() = Unit

    fun updateUsbDevicePreference(preference: UsbDacDevicePreference) = Unit

    fun setStreamingQualityCeiling(tier: AudioQualityTier) = Unit
}

/**
 * Status bar and lockscreen live lyrics bridge surface.
 */
interface PlaybackLyricsBridgeController {
    fun setStatusBarLyricsEnabled(enabled: Boolean)

    fun setLockscreenLyricsEnabled(enabled: Boolean) = Unit

    fun updateLiveLyricLine(text: String?)
}

private val EmptyRemotePlayQueuePromptFlow: StateFlow<RemotePlayQueuePrompt?> = MutableStateFlow(null)
private val EmptySyncingRemotePlayQueueFlow: StateFlow<Boolean> = MutableStateFlow(false)

/**
 * Cross-player cloud play queue synchronization control surface.
 */
interface PlaybackRemoteQueueSyncController {
    val remotePlayQueuePrompt: StateFlow<RemotePlayQueuePrompt?>
        get() = EmptyRemotePlayQueuePromptFlow

    val isSyncingRemotePlayQueue: StateFlow<Boolean>
        get() = EmptySyncingRemotePlayQueueFlow

    fun dismissRemotePlayQueuePrompt() = Unit

    fun adoptRemotePlayQueue(prompt: RemotePlayQueuePrompt) = Unit

    fun syncRemotePlayQueueNow() = Unit

    fun setCloudQueueSyncConfig(enabled: Boolean, autoResumeOnPause: Boolean) = Unit

    fun onAppBackgrounded() = Unit

    fun onAppForegrounded(serverId: ServerId) = Unit
}

/**
 * Activity-decoupled playback controller bound to [PlaybackService] via Media3 [androidx.media3.session.MediaController].
 *
 * Composes domain-specific narrow interfaces ([PlaybackTransportController],
 * [PlaybackDownloadController], [PlaybackCacheController], [PlaybackAudioOutputController],
 * [PlaybackLyricsBridgeController], [PlaybackRemoteQueueSyncController]) so consumers can depend
 * only on the slice they use.
 *
 * Call [connect] in Activity `onStart()` and [disconnect] in Activity `onStop()`.
 * Implementations must never retain any Activity, Window, or View reference.
 */
interface PlaybackController :
    PlaybackTransportController,
    PlaybackDownloadController,
    PlaybackCacheController,
    PlaybackAudioOutputController,
    PlaybackLyricsBridgeController,
    PlaybackRemoteQueueSyncController

internal fun computeClampedRelativePositionMs(
    currentPositionMs: Long,
    deltaMs: Long,
    durationMs: Long,
): Long {
    val base = currentPositionMs.coerceAtLeast(0L)
    val rawTarget = when {
        deltaMs > 0L && base > Long.MAX_VALUE - deltaMs -> Long.MAX_VALUE
        deltaMs < 0L && base < Long.MIN_VALUE - deltaMs -> 0L
        else -> base + deltaMs
    }
    val upperBound = if (durationMs > 0L) durationMs else Long.MAX_VALUE
    return rawTarget.coerceIn(0L, upperBound)
}
