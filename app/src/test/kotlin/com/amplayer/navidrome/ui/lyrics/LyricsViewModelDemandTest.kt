package com.amplayer.navidrome.ui.lyrics

import com.amplayer.navidrome.core.lyrics.data.LyricsLoadResult
import com.amplayer.navidrome.core.lyrics.data.LyricsLookupMode
import com.amplayer.navidrome.core.lyrics.data.LyricsRepository
import com.amplayer.navidrome.core.model.LyricsTrack
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LyricsViewModelDemandTest {
    private val firstSong = Song(id = "first", serverId = ServerId("server"), title = "First", displayArtist = "Artist")
    private val nextSong = firstSong.copy(id = "next")

    @Test
    fun mountedHostOnlyLooksUpRemotelyForPanelOrStatusBarDemand() = runBlocking {
        withTimeout(5_000L) {
            val repo = RecordingRepository()
            val requests = MutableStateFlow(request(firstSong, panel = null))
            val collector = launch {
                observeRequestedLyrics(requests, MutableSharedFlow(), repo).collect {}
            }
            assertEquals(firstSong to LyricsLookupMode.CACHE_ONLY, repo.observations.receive())
            requests.value = request(nextSong, panel = false)
            assertEquals(nextSong to LyricsLookupMode.CACHE_ONLY, repo.observations.receive())

            requests.value = request(nextSong, panel = true)
            assertEquals(nextSong to LyricsLookupMode.ONLINE, repo.observations.receive())
            requests.value = request(firstSong, panel = true)
            assertEquals(nextSong, repo.cancelledOnline.receive())
            assertEquals(firstSong to LyricsLookupMode.ONLINE, repo.observations.receive())

            requests.value = request(firstSong, panel = false)
            assertEquals(firstSong, repo.cancelledOnline.receive())
            assertEquals(firstSong to LyricsLookupMode.CACHE_ONLY, repo.observations.receive())
            requests.value = request(nextSong, panel = false)
            assertEquals(nextSong to LyricsLookupMode.CACHE_ONLY, repo.observations.receive())

            requests.value = request(nextSong, panel = false, statusBar = true)
            assertEquals(nextSong to LyricsLookupMode.ONLINE, repo.observations.receive())
            requests.value = request(nextSong, panel = false, statusBar = true, online = false)
            assertEquals(nextSong, repo.cancelledOnline.receive())
            assertEquals(nextSong to LyricsLookupMode.LOCAL_ONLY, repo.observations.receive())
            requests.value = request(nextSong, panel = false, statusBar = false)
            assertEquals(nextSong to LyricsLookupMode.CACHE_ONLY, repo.observations.receive())
            collector.cancelAndJoin()
        }
    }

    @Test
    fun legacyRetryWorksAndBothOfflineAndPanelCloseCancelOnlineRetry() = runBlocking {
        withTimeout(5_000L) {
            val repo = RecordingRepository()
            val requests = MutableStateFlow(request(firstSong, panel = null))
            val retries = MutableSharedFlow<LyricsSongKey>()
            val retrySubscriptions = Channel<Unit>(Channel.UNLIMITED)
            val collector = launch {
                observeRequestedLyrics(requests, retries.onSubscription { retrySubscriptions.send(Unit) }, repo).collect {}
            }
            assertEquals(firstSong to LyricsLookupMode.CACHE_ONLY, repo.observations.receive())
            retrySubscriptions.receive()
            retries.emit(firstSong.lyricsKey())
            assertEquals(firstSong to LyricsLookupMode.ONLINE, repo.refreshes.receive())

            requests.value = request(firstSong, panel = null, online = false)
            assertEquals(firstSong, repo.cancelledRefresh.receive())
            assertEquals(firstSong to LyricsLookupMode.CACHE_ONLY, repo.observations.receive())
            retrySubscriptions.receive()
            retries.emit(firstSong.lyricsKey())
            assertEquals(firstSong to LyricsLookupMode.LOCAL_ONLY, repo.refreshes.receive())

            requests.value = request(firstSong, panel = true)
            assertEquals(firstSong to LyricsLookupMode.ONLINE, repo.observations.receive())
            retrySubscriptions.receive()
            retries.emit(firstSong.lyricsKey())
            assertEquals(firstSong to LyricsLookupMode.ONLINE, repo.refreshes.receive())
            requests.value = request(firstSong, panel = false)
            assertEquals(firstSong, repo.cancelledRefresh.receive())
            assertEquals(firstSong, repo.cancelledOnline.receive())
            assertEquals(firstSong to LyricsLookupMode.CACHE_ONLY, repo.observations.receive())
            assertNull(requests.value.refreshMode)
            collector.cancelAndJoin()
        }
    }

    private fun request(song: Song, panel: Boolean?, statusBar: Boolean = false, online: Boolean = true) =
        LyricsRequest.forPlayback(song, panel, statusBar, online)

    private class RecordingRepository : LyricsRepository {
        val observations = Channel<Pair<Song, LyricsLookupMode>>(Channel.UNLIMITED)
        val refreshes = Channel<Pair<Song, LyricsLookupMode>>(Channel.UNLIMITED)
        val cancelledOnline = Channel<Song>(Channel.UNLIMITED)
        val cancelledRefresh = Channel<Song>(Channel.UNLIMITED)

        override fun observeLyrics(song: Song, mode: LyricsLookupMode): Flow<LyricsLoadResult> = flow {
            observations.send(song to mode)
            emit(LyricsLoadResult())
            try {
                awaitCancellation()
            } finally {
                if (mode == LyricsLookupMode.ONLINE) cancelledOnline.trySend(song)
            }
        }

        override suspend fun refreshLyrics(song: Song, mode: LyricsLookupMode): LyricsTrack? {
            refreshes.send(song to mode)
            if (mode != LyricsLookupMode.ONLINE) return null
            try {
                awaitCancellation()
            } finally {
                cancelledRefresh.trySend(song)
            }
        }

        override suspend fun updateUserOffsetMs(serverId: ServerId, songId: String, offsetMs: Long) = Unit
    }
}
