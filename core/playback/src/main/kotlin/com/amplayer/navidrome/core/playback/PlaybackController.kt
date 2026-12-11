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
import com.amplayer.navidrome.core.model.QueueSourceContext
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.dsp.EqPreset
import com.amplayer.navidrome.core.playback.dsp.EqualizerState
import com.amplayer.navidrome.core.playback.timer.SleepTimerState
import com.amplayer.navidrome.core.source.AudioQualityTier
import kotlinx.collections.immutable.ImmutableList
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/**
 * Core playback transport, queue, favorites, sleep timer, and speed control surface.
 */
interface PlaybackTransportController {
    val playbackState: StateFlow<PlaybackUiState>
    val sleepTimerState: StateFlow<SleepTimerState>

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
     * Atomically clears the active queue, enqueues and plays only [song], and disables Autoplay
     * so playback stops cleanly when the track finishes.
     */
    fun playSingleSongOnly(song: Song) = Unit

    fun playNext(song: Song)

    fun playNext(songs: List<Song>)

    fun playLater(song: Song)

    fun playLater(songs: List<Song>)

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

    fun skipToNext()

    fun skipToPrevious()

    fun toggleShuffle()

    fun cycleRepeatMode()

    fun toggleAutoplay()

    fun toggleFavoriteCurrent()

    fun toggleFavorite(song: Song)

    fun toggleFavoriteAlbum(album: Album)

    fun toggleFavoriteArtist(artist: Artist)

    fun clearError()

    // --- Sleep Timer ---

    fun startSleepTimer(minutes: Int)

    fun startSleepTimerEndOfTrack()

    fun cancelSleepTimer()

    // --- Playback Speed & Pitch ---

    fun setPlaybackSpeed(speed: Float)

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

/**
 * Activity-decoupled playback controller bound to [PlaybackService] via Media3 [androidx.media3.session.MediaController].
 *
 * Composes domain-specific narrow interfaces ([PlaybackTransportController],
 * [PlaybackDownloadController], [PlaybackCacheController], [PlaybackAudioOutputController],
 * [PlaybackLyricsBridgeController]) so consumers can depend only on the slice they use.
 *
 * Call [connect] in Activity `onStart()` and [disconnect] in Activity `onStop()`.
 * Implementations must never retain any Activity, Window, or View reference.
 */
interface PlaybackController :
    PlaybackTransportController,
    PlaybackDownloadController,
    PlaybackCacheController,
    PlaybackAudioOutputController,
    PlaybackLyricsBridgeController
