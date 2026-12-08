package com.amplayer.navidrome.widget

import android.content.Intent
import com.amplayer.navidrome.core.database.OfflineDownloadRecord
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.QueueSourceContext
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.OfflineDownloadQuality
import com.amplayer.navidrome.core.playback.PlaybackController
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.amplayer.navidrome.core.playback.dsp.EqPreset
import com.amplayer.navidrome.core.playback.dsp.EqualizerState
import com.amplayer.navidrome.core.playback.timer.SleepTimerState
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test

class GlanceWidgetSyncTest {

    private fun song(id: String, title: String, artist: String) = Song(
        id = id,
        serverId = ServerId("srv-1"),
        title = title,
        displayArtist = artist,
        durationMs = 240_000L,
    )

    @Test
    fun `ignores positionMs ticks and updates only on track or play-state changes`(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val controller = FakePlaybackController(
                PlaybackUiState(
                    currentSong = song("s1", "Track One", "Artist A"),
                    isPlaying = true,
                    positionMs = 0L,
                ),
            )
            val snapshots = mutableListOf<GlanceWidgetTrackSnapshot>()
            val sync = GlanceWidgetSync(
                playbackController = controller,
                updateWidget = { snapshots += it },
                scope = scope,
            )

            // Idempotent start
            sync.start()
            sync.start()

            withTimeout(1_000L) {
                while (snapshots.size < 1) delay(5L)
            }
            assertEquals(1, snapshots.size)
            assertEquals("Track One", snapshots.last().title)
            assertEquals(true, snapshots.last().isPlaying)

            // High-frequency position ticks MUST NOT trigger widget updates
            for (tick in 1..20) {
                controller.state.update { it.copy(positionMs = tick * 250L) }
            }
            delay(30L)
            assertEquals("positionMs ticks must not trigger Glance writes", 1, snapshots.size)

            // Pausing triggers an update
            controller.state.update { it.copy(isPlaying = false) }
            withTimeout(1_000L) {
                while (snapshots.size < 2) delay(5L)
            }
            assertEquals(false, snapshots.last().isPlaying)

            // Background track skip triggers an update
            controller.state.update {
                it.copy(
                    currentSong = song("s2", "Track Two", "Artist B"),
                    isPlaying = true,
                    positionMs = 0L,
                )
            }
            withTimeout(1_000L) {
                while (snapshots.size < 3) delay(5L)
            }
            assertEquals(
                GlanceWidgetTrackSnapshot(
                    songId = "s2",
                    title = "Track Two",
                    artist = "Artist B",
                    isPlaying = true,
                ),
                snapshots.last(),
            )
        } finally {
            scope.cancel()
        }
    }

    private class FakePlaybackController(initial: PlaybackUiState) : PlaybackController {
        val state = MutableStateFlow(initial)
        override val playbackState: StateFlow<PlaybackUiState> = state
        override val sleepTimerState: StateFlow<SleepTimerState> = MutableStateFlow(SleepTimerState())
        override val eqState: StateFlow<EqualizerState> = MutableStateFlow(EqualizerState())
        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun playSongs(songs: List<Song>, startIndex: Int, sourceContext: QueueSourceContext?, shuffle: Boolean) = Unit
        override fun playAlbum(album: Album, songs: List<Song>, startIndex: Int, shuffle: Boolean) = Unit
        override fun playNext(song: Song) = Unit
        override fun playNext(songs: List<Song>) = Unit
        override fun playLater(song: Song) = Unit
        override fun playLater(songs: List<Song>) = Unit
        override fun removeQueueItem(queueItemId: String) = Unit
        override fun moveQueueItem(fromIndex: Int, toIndex: Int) = Unit
        override fun skipToQueueIndex(index: Int) = Unit
        override fun togglePlayPause() = Unit
        override fun play() = Unit
        override fun pause() = Unit
        override fun stopAndClearQueue() = Unit
        override fun seekTo(positionMs: Long) = Unit
        override fun skipToNext() = Unit
        override fun skipToPrevious() = Unit
        override fun toggleShuffle() = Unit
        override fun cycleRepeatMode() = Unit
        override fun toggleAutoplay() = Unit
        override fun toggleFavoriteCurrent() = Unit
        override fun toggleFavorite(song: Song) = Unit
        override fun toggleFavoriteAlbum(album: Album) = Unit
        override fun toggleFavoriteArtist(artist: Artist) = Unit
        override fun clearError() = Unit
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
}
