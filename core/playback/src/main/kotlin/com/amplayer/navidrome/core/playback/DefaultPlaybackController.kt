package com.amplayer.navidrome.core.playback

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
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
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.UsbDacDevicePreference
import com.amplayer.navidrome.core.playback.dsp.EqPreset
import com.amplayer.navidrome.core.playback.dsp.EqualizerState
import com.amplayer.navidrome.core.playback.sync.PodcastResumeCheckpoint
import com.amplayer.navidrome.core.playback.sync.PodcastResumeTracker
import com.amplayer.navidrome.core.playback.sync.RemotePlayQueuePrompt
import com.amplayer.navidrome.core.playback.timer.SleepTimerState
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.collections.immutable.ImmutableList
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/**
 * Default [PlaybackController] implementation managing a lifecycle-safe Media3 [MediaController]
 * connection to [PlaybackService] using only `applicationContext`.
 *
 * Never retains any Activity, Window, or View reference.
 */
@UnstableApi
internal class DefaultPlaybackController(
    context: Context,
    private val playbackEngine: PlaybackEngine,
    private val podcastResumeTracker: PodcastResumeTracker? = null,
) : PlaybackController {

    private val appContext: Context = context.applicationContext
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var mediaController: MediaController? = null

    override val playbackState: StateFlow<PlaybackUiState>
        get() = playbackEngine.uiState

    override val sleepTimerState: StateFlow<SleepTimerState>
        get() = playbackEngine.sleepTimerState

    override val podcastResumeCheckpoints: Flow<PodcastResumeCheckpoint>
        get() = podcastResumeTracker?.checkpointEvents ?: PodcastResumeTracker.sharedCheckpointEvents

    override val eqState: StateFlow<EqualizerState>
        get() = playbackEngine.eqState

    override val remotePlayQueuePrompt: StateFlow<RemotePlayQueuePrompt?>
        get() = playbackEngine.remotePlayQueuePrompt

    override val isSyncingRemotePlayQueue: StateFlow<Boolean>
        get() = playbackEngine.isSyncingRemotePlayQueue

    override fun currentInterpolatedPositionMs(): Long = playbackEngine.currentInterpolatedPositionMs()

    override fun connect() {
        if (controllerFuture != null) return
        val sessionToken = SessionToken(
            appContext,
            ComponentName(appContext, PlaybackService::class.java),
        )
        val future = MediaController.Builder(appContext, sessionToken).buildAsync()
        controllerFuture = future
        future.addListener(
            {
                if (controllerFuture !== future) return@addListener
                val controller = runCatching { future.get() }.getOrNull()
                mediaController = controller
                playbackEngine.onUiConnectedChanged(controller != null)
            },
            ContextCompat.getMainExecutor(appContext),
        )
    }

    override fun disconnect() {
        val future = controllerFuture
        controllerFuture = null
        mediaController = null
        if (future != null) {
            MediaController.releaseFuture(future)
        }
        playbackEngine.onUiConnectedChanged(false)
    }

    override fun playSongs(
        songs: List<Song>,
        startIndex: Int,
        sourceContext: QueueSourceContext?,
        shuffle: Boolean,
    ) {
        ensureConnectedForPlayback()
        playbackEngine.playSongs(songs, startIndex, sourceContext, shuffle)
    }

    override fun playSongsIfCurrent(
        songs: List<Song>,
        startIndex: Int,
        sourceContext: QueueSourceContext?,
        shuffle: Boolean,
        isCurrent: () -> Boolean,
    ) {
        if (!isCurrent()) return
        ensureConnectedForPlayback()
        playbackEngine.playSongs(songs, startIndex, sourceContext, shuffle, isCurrent)
    }

    override fun enqueueSongIfCurrent(song: Song, next: Boolean, isCurrent: () -> Boolean) {
        if (!isCurrent()) return
        ensureConnectedForPlayback()
        if (next) playbackEngine.playNext(listOf(song), isCurrent)
        else playbackEngine.playLater(listOf(song), isCurrent)
    }

    override fun playAlbum(
        album: Album,
        songs: List<Song>,
        startIndex: Int,
        shuffle: Boolean,
    ) {
        ensureConnectedForPlayback()
        playbackEngine.playAlbum(album, songs, startIndex, shuffle)
    }

    override fun playSongsAtPosition(
        songs: List<Song>,
        startIndex: Int,
        sourceContext: QueueSourceContext?,
        shuffle: Boolean,
        initialPositionMs: Long,
    ) {
        ensureConnectedForPlayback()
        playbackEngine.playSongs(
            songs = songs,
            startIndex = startIndex,
            sourceContext = sourceContext,
            shuffle = shuffle,
            initialPositionMs = initialPositionMs,
        )
    }

    override fun playPodcastEpisodes(
        podcast: Podcast,
        episodes: List<Song>,
        startIndex: Int,
        initialPositionMs: Long,
    ) {
        ensureConnectedForPlayback()
        playbackEngine.playPodcastEpisodes(
            podcast = podcast,
            episodes = episodes,
            startIndex = startIndex,
            initialPositionMs = initialPositionMs,
        )
    }

    override fun playSingleSongOnly(song: Song) {
        ensureConnectedForPlayback()
        playbackEngine.playSingleSongOnly(song)
    }

    override fun playNext(song: Song) = playNext(listOf(song))

    override fun playNext(songs: List<Song>) {
        ensureConnectedForPlayback()
        playbackEngine.playNext(songs)
    }

    override fun playLater(song: Song) = playLater(listOf(song))

    override fun playLater(songs: List<Song>) {
        ensureConnectedForPlayback()
        playbackEngine.playLater(songs)
    }

    override fun appendContinuationSongs(
        expectedCurrentQueueItemId: String,
        songs: List<Song>,
        sourceContextUpdate: QueueSourceContext?,
    ) {
        if (songs.isEmpty()) return
        playbackEngine.appendContinuationSongs(
            expectedCurrentQueueItemId = expectedCurrentQueueItemId,
            songs = songs,
            sourceContextUpdate = sourceContextUpdate,
        )
    }

    override fun removeQueueItem(queueItemId: String) = playbackEngine.removeQueueItem(queueItemId)

    override fun moveQueueItem(fromIndex: Int, toIndex: Int) =
        playbackEngine.moveQueueItem(fromIndex, toIndex)

    override fun skipToQueueIndex(index: Int) {
        ensureConnectedForPlayback()
        playbackEngine.skipToQueueIndex(index)
    }

    override fun togglePlayPause() {
        ensureConnectedForPlayback()
        playbackEngine.togglePlayPause()
    }

    override fun play() {
        ensureConnectedForPlayback()
        playbackEngine.play()
    }

    override fun pause() = playbackEngine.pause()

    override fun stopAndClearQueue() = playbackEngine.stopAndClearQueue()

    override fun seekTo(positionMs: Long) = playbackEngine.seekTo(positionMs)

    override fun seekBy(deltaMs: Long) = playbackEngine.seekBy(deltaMs)

    override fun skipToNext() = playbackEngine.skipToNext()

    override fun skipToPrevious() = playbackEngine.skipToPrevious()

    override fun toggleShuffle() = playbackEngine.toggleShuffle()

    override fun cycleRepeatMode() = playbackEngine.cycleRepeatMode()

    override fun toggleAutoplay() = playbackEngine.toggleAutoplay()

    override fun toggleFavoriteCurrent() = playbackEngine.toggleFavoriteCurrent()

    override fun toggleFavorite(song: Song) = playbackEngine.toggleFavorite(song)

    override fun toggleFavoriteAlbum(album: Album) = playbackEngine.toggleFavoriteAlbum(album)

    override fun toggleFavoriteArtist(artist: Artist) = playbackEngine.toggleFavoriteArtist(artist)

    override fun updateSongRating(
        serverId: ServerId,
        songId: String,
        rating: Int?,
    ) = playbackEngine.updateSongRating(serverId = serverId, songId = songId, rating = rating)

    override fun clearError() = playbackEngine.clearError()

    override fun retryCurrentPlayback() {
        ensureConnectedForPlayback()
        playbackEngine.retryCurrentPlayback()
    }

    override fun startSleepTimer(minutes: Int) = playbackEngine.startSleepTimer(minutes)

    override fun startSleepTimerEndOfTrack() = playbackEngine.startSleepTimerEndOfTrack()

    override fun cancelSleepTimer() = playbackEngine.cancelSleepTimer()

    override fun setPlaybackSpeed(speed: Float) = playbackEngine.setPlaybackSpeed(speed)

    override fun setPodcastOnlyPlaybackSpeedEnabled(enabled: Boolean) =
        playbackEngine.setPodcastOnlyPlaybackSpeedEnabled(enabled)

    override fun setLockPitch(lockPitch: Boolean) = playbackEngine.setLockPitch(lockPitch)

    override fun setEqEnabled(enabled: Boolean) = playbackEngine.setEqEnabled(enabled)

    override fun selectEqPreset(preset: EqPreset) = playbackEngine.selectEqPreset(preset)

    override fun setEqBandLevel(bandIndex: Int, levelMb: Int) =
        playbackEngine.setEqBandLevel(bandIndex, levelMb)

    override fun createSystemEqualizerIntent(): Intent =
        playbackEngine.createSystemEqualizerIntent(appContext.packageName)

    override fun setOfflineMode(enabled: Boolean) = playbackEngine.setOfflineMode(enabled)

    override fun observeDownloads(serverId: ServerId): Flow<ImmutableList<OfflineDownloadRecord>> =
        playbackEngine.observeDownloads(serverId)

    override fun observeDownloadedSongIds(serverId: ServerId): Flow<Set<String>> =
        playbackEngine.observeDownloadedSongIds(serverId)

    override fun downloadSong(song: Song, quality: OfflineDownloadQuality?) =
        playbackEngine.downloadSong(song, quality)

    override fun downloadAlbum(album: Album, songs: List<Song>, quality: OfflineDownloadQuality?) =
        playbackEngine.downloadAlbum(album, songs, quality)

    override fun downloadPlaylist(
        playlist: Playlist,
        songs: List<Song>,
        quality: OfflineDownloadQuality?,
    ) = playbackEngine.downloadPlaylist(playlist, songs, quality)

    override fun pauseDownload(serverId: ServerId, songId: String) =
        playbackEngine.pauseDownload(serverId, songId)

    override fun resumeDownload(serverId: ServerId, songId: String) =
        playbackEngine.resumeDownload(serverId, songId)

    override fun retryDownload(serverId: ServerId, songId: String) =
        playbackEngine.retryDownload(serverId, songId)

    override fun deleteDownload(serverId: ServerId, songId: String) =
        playbackEngine.deleteDownload(serverId, songId)

    override fun deleteAllDownloads(serverId: ServerId) = playbackEngine.deleteAllDownloads(serverId)

    override fun getStreamCacheUsedBytes(): Long = playbackEngine.getStreamCacheUsedBytes()

    override fun getStreamCacheUsageByServer(): Map<ServerId, Long> =
        playbackEngine.getStreamCacheUsageByServer()

    override fun getOfflineDownloadsUsedBytes(): Long = playbackEngine.getOfflineDownloadsUsedBytes()

    override fun clearStreamCache() = playbackEngine.clearStreamCache()

    override suspend fun clearStreamCacheForServer(serverId: ServerId): Long =
        playbackEngine.clearStreamCacheForServer(serverId)

    override fun updateStreamCacheQuotaMb(limitMb: Int) =
        playbackEngine.updateStreamCacheQuotaMb(limitMb)

    override fun getEncryptedSegmentCacheUsedBytes(): Long =
        playbackEngine.getEncryptedSegmentCacheUsedBytes()

    override fun clearEncryptedSegmentCache() =
        playbackEngine.clearEncryptedSegmentCache()

    override suspend fun clearEncryptedSegmentCacheForServer(serverId: ServerId): Long =
        playbackEngine.clearEncryptedSegmentCacheForServer(serverId)

    override fun updateEncryptedSegmentCacheQuotaMb(limitMb: Int) =
        playbackEngine.updateEncryptedSegmentCacheQuotaMb(limitMb)

    override fun triggerOfflineSync() = playbackEngine.triggerOfflineSync()

    override fun setStatusBarLyricsEnabled(enabled: Boolean) =
        playbackEngine.setStatusBarLyricsEnabled(enabled)

    override fun setLockscreenLyricsEnabled(enabled: Boolean) =
        playbackEngine.setLockscreenLyricsEnabled(enabled)

    override fun updateLiveLyricLine(text: String?) = playbackEngine.updateLiveLyricLine(text)

    override fun setDirectBypass(enabled: Boolean) = playbackEngine.setDirectBypass(enabled)

    override fun setOutputBackendPreference(preference: AudioOutputBackendPreference) =
        playbackEngine.setOutputBackendPreference(preference)

    override fun setBufferProfile(profile: AudioBufferProfile) =
        playbackEngine.setBufferProfile(profile)

    override fun setDspSettings(dspSettings: DspSettings) =
        playbackEngine.setDspSettings(dspSettings)

    override fun setPerDeviceProfilesEnabled(enabled: Boolean) =
        playbackEngine.setPerDeviceProfilesEnabled(enabled)

    override fun updatePerDeviceProfile(profile: PerDeviceAudioProfile) =
        playbackEngine.updatePerDeviceProfile(profile)

    override fun setDsdOutputMode(mode: DsdOutputMode) =
        playbackEngine.setDsdOutputMode(mode)

    override fun setUsbExclusiveEnabled(enabled: Boolean) =
        playbackEngine.setUsbExclusiveEnabled(enabled)

    override fun setPauseOnDirectOutputFailure(enabled: Boolean) =
        playbackEngine.setPauseOnDirectOutputFailure(enabled)

    override fun selectAndConnectUsbDevice(deviceKey: String?) =
        playbackEngine.selectAndConnectUsbDevice(deviceKey)

    override fun retryUsbDeviceConnection() =
        playbackEngine.retryUsbDeviceConnection()

    override fun releaseUsbDevice(disableExclusive: Boolean) =
        playbackEngine.releaseUsbDevice(disableExclusive)

    override fun refreshUsbDevices() =
        playbackEngine.refreshUsbDevices()

    override fun acknowledgeUsbVolumeWarning() =
        playbackEngine.acknowledgeUsbVolumeWarning()

    override fun updateUsbDevicePreference(preference: UsbDacDevicePreference) =
        playbackEngine.updateUsbDevicePreference(preference)

    override fun setStreamingQualityCeiling(tier: AudioQualityTier) =
        playbackEngine.setStreamingQualityCeiling(tier)

    override fun dismissRemotePlayQueuePrompt() = playbackEngine.dismissRemotePlayQueuePrompt()

    override fun adoptRemotePlayQueue(prompt: RemotePlayQueuePrompt) =
        playbackEngine.adoptRemotePlayQueue(prompt)

    override fun syncRemotePlayQueueNow() = playbackEngine.syncRemotePlayQueueNow()

    override fun setCloudQueueSyncConfig(enabled: Boolean, autoResumeOnPause: Boolean) =
        playbackEngine.setCloudQueueSyncConfig(enabled = enabled, autoResumeOnPause = autoResumeOnPause)

    override fun onAppBackgrounded() = playbackEngine.onAppBackgrounded()

    override fun onAppForegrounded(serverId: ServerId) = playbackEngine.onAppForegrounded(serverId)

    private fun ensureConnectedForPlayback() {
        if (controllerFuture == null) {
            connect()
        }
    }
}
