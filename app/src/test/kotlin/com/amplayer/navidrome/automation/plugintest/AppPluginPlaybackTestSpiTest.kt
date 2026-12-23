package com.amplayer.navidrome.automation.plugintest

import android.content.Intent
import com.amplayer.navidrome.core.automation.plugintest.PluginLyricsParseTestRequest
import com.amplayer.navidrome.core.automation.plugintest.PluginPlaybackTestRequest
import com.amplayer.navidrome.core.automation.plugintest.PluginTestCachedEntity
import com.amplayer.navidrome.core.automation.plugintest.PluginTestLyricProbe
import com.amplayer.navidrome.core.automation.session.MonotonicClock
import com.amplayer.navidrome.core.database.OfflineDownloadRecord
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.AudioFormat
import com.amplayer.navidrome.core.model.AudioStreamSpec
import com.amplayer.navidrome.core.model.PlaybackQueueItem
import com.amplayer.navidrome.core.model.PlaybackQueueSnapshot
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.QueueSection
import com.amplayer.navidrome.core.model.QueueSourceContext
import com.amplayer.navidrome.core.model.QueueSourceType
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.OfflineDownloadQuality
import com.amplayer.navidrome.core.playback.PlaybackController
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.amplayer.navidrome.core.playback.dsp.EqPreset
import com.amplayer.navidrome.core.playback.dsp.EqualizerState
import com.amplayer.navidrome.core.playback.timer.SleepTimerState
import com.amplayer.navidrome.core.source.PluginErrorCode
import com.amplayer.navidrome.core.source.PluginLyricsResolver
import com.amplayer.navidrome.core.source.PluginRawLyrics
import com.amplayer.navidrome.core.source.PluginStructuredLyricLine
import com.amplayer.navidrome.core.source.PluginStructuredLyricWord
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestEntityKind
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestRootCauseCategory
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppPluginPlaybackTestSpiTest {

    private class FakePlaybackController(
        initial: PlaybackUiState = PlaybackUiState(),
    ) : PlaybackController {
        val state = MutableStateFlow(initial)
        override val playbackState: StateFlow<PlaybackUiState> = state
        override val sleepTimerState: StateFlow<SleepTimerState> = MutableStateFlow(SleepTimerState())
        override val eqState: StateFlow<EqualizerState> = MutableStateFlow(EqualizerState())

        var playSongsHandler: ((List<Song>, Int, QueueSourceContext?, Boolean) -> Unit)? = null
        var stopAndClearCount: Int = 0
        var lastRestoredPositionMs: Long? = null
        var pauseCallCount: Int = 0

        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun playSongs(
            songs: List<Song>,
            startIndex: Int,
            sourceContext: QueueSourceContext?,
            shuffle: Boolean,
        ) {
            playSongsHandler?.invoke(songs, startIndex, sourceContext, shuffle) ?: run {
                val target = songs.getOrNull(startIndex)
                val items = songs.mapIndexed { idx, s ->
                    PlaybackQueueItem(
                        queueItemId = "q_${idx}_${s.id}",
                        song = s,
                        section = QueueSection.CONTINUATION,
                        originalIndex = idx,
                    )
                }.toImmutableList()
                state.value = state.value.copy(
                    currentSong = target,
                    isPlaying = target != null,
                    isBuffering = false,
                    positionMs = 0L,
                    durationMs = 180_000L,
                    queueSnapshot = PlaybackQueueSnapshot(
                        items = items,
                        currentIndex = if (target != null) startIndex else -1,
                        positionMs = 0L,
                        isShuffleEnabled = shuffle,
                        sourceContext = sourceContext,
                    ),
                    errorMessage = null,
                    errorPluginCode = null,
                )
            }
        }

        override fun playSongsAtPosition(
            songs: List<Song>,
            startIndex: Int,
            sourceContext: QueueSourceContext?,
            shuffle: Boolean,
            initialPositionMs: Long,
        ) {
            lastRestoredPositionMs = initialPositionMs
            playSongs(songs, startIndex, sourceContext, shuffle)
            state.value = state.value.copy(positionMs = initialPositionMs)
        }

        override fun playAlbum(album: Album, songs: List<Song>, startIndex: Int, shuffle: Boolean) = Unit
        override fun playNext(song: Song) = Unit
        override fun playNext(songs: List<Song>) = Unit
        override fun playLater(song: Song) = Unit
        override fun playLater(songs: List<Song>) = Unit
        override fun removeQueueItem(queueItemId: String) = Unit
        override fun moveQueueItem(fromIndex: Int, toIndex: Int) = Unit
        override fun skipToQueueIndex(index: Int) = Unit
        override fun togglePlayPause() = Unit
        override fun play() {
            state.value = state.value.copy(isPlaying = true)
        }

        override fun pause() {
            pauseCallCount++
            state.value = state.value.copy(isPlaying = false)
        }

        override fun stopAndClearQueue() {
            stopAndClearCount++
            state.value = PlaybackUiState()
        }

        override fun seekTo(positionMs: Long) {
            state.value = state.value.copy(positionMs = positionMs)
        }

        override fun skipToNext() = Unit
        override fun skipToPrevious() = Unit
        override fun toggleShuffle() = Unit
        override fun cycleRepeatMode() = Unit
        override fun toggleAutoplay() = Unit
        override fun toggleFavoriteCurrent() = Unit
        override fun toggleFavorite(song: Song) = Unit
        override fun toggleFavoriteAlbum(album: Album) = Unit
        override fun toggleFavoriteArtist(artist: Artist) = Unit
        override fun clearError() {
            state.value = state.value.copy(errorMessage = null, errorPluginCode = null)
        }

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

    private val cachedTrack = PluginTestCachedEntity(
        refId = "ref_1",
        kind = PluginTestEntityKind.SONG,
        pluginId = "mf_demo",
        serverId = "plugin:mf_demo",
        accountRef = "anon",
        entityId = "song_42",
        title = "Demo Song",
        subtitle = "Demo Artist",
        sourcePayloadJson = """{"id":"song_42","secretToken":"internal"}""",
    )

    @Test
    fun `testTrackPlayback verifies buffering, playing, progression, pause-resume, seek, and lyrics sync`() =
        runBlocking {
            val controller = FakePlaybackController()
            val lyricsResolver = object : PluginLyricsResolver {
                override suspend fun fetchRawLyrics(song: Song): PluginRawLyrics = PluginRawLyrics(
                    rawLrc = "[00:01.00]First line\n[00:10.00]Second line\n[00:25.00]Third line",
                )
            }
            val spi = AppPluginPlaybackTestSpi.createForTesting(
                playbackController = controller,
                pluginLyricsResolver = lyricsResolver,
                clock = MonotonicClock { 1_000L },
                progressObserveWindowMs = 250L,
                controlTransitionTimeoutMs = 500L,
            )

            controller.playSongsHandler = { songs, _, _, _ ->
                val target = songs.first()
                controller.state.value = PlaybackUiState(
                    currentSong = target,
                    isBuffering = true,
                    isPlaying = false,
                    positionMs = 0L,
                    durationMs = 180_000L,
                )
                launch {
                    delay(20L)
                    controller.state.value = controller.state.value.copy(
                        isBuffering = false,
                        isPlaying = true,
                        positionMs = 500L,
                        activeStreamSpec = AudioStreamSpec(
                            sourceFormat = AudioFormat.FLAC,
                            activeFormat = AudioFormat.FLAC,
                            bitRateKbps = 960,
                        ),
                    )
                    delay(20L)
                    controller.state.value = controller.state.value.copy(positionMs = 1_500L)
                }
            }

            val outcome = spi.testTrackPlayback(
                PluginPlaybackTestRequest(
                    requestId = "req-1",
                    runId = "run-1",
                    stepId = "step-1",
                    pluginId = "mf_demo",
                    serverId = "plugin:mf_demo",
                    resolvedTrack = cachedTrack,
                    seekTargetMs = 25_000L,
                    verifyPauseResume = true,
                    verifyLyricsSync = true,
                    timeoutMs = 2_000L,
                ),
            )

            assertTrue(outcome.ok)
            assertTrue(outcome.bufferingObserved)
            assertTrue(outcome.playingObserved)
            assertTrue(outcome.pauseResumeVerified)
            assertTrue(outcome.seekVerified)
            assertTrue(outcome.positionProgressedMs >= 1_000L)
            assertTrue(outcome.lyricsSyncVerified)
            assertEquals(3, outcome.lyricsLineCount)
            assertEquals("flac", outcome.streamFormat)
            assertEquals("960kbps", outcome.resolvedQuality)
        }

    @Test
    fun `testTrackPlayback classifies playback error codes cleanly`() = runBlocking {
        val controller = FakePlaybackController()
        val spi = AppPluginPlaybackTestSpi.createForTesting(
            playbackController = controller,
            clock = MonotonicClock { 2_000L },
        )
        controller.playSongsHandler = { songs, _, _, _ ->
            controller.state.value = PlaybackUiState(
                currentSong = songs.first(),
                isPlaying = false,
                errorMessage = "Upstream returned HTTP 401",
                errorPluginCode = PluginErrorCode.AUTH_EXPIRED,
            )
        }

        val outcome = spi.testTrackPlayback(
            PluginPlaybackTestRequest(
                requestId = "req-2",
                runId = "run-2",
                stepId = "step-1",
                pluginId = "mf_demo",
                serverId = "plugin:mf_demo",
                resolvedTrack = cachedTrack,
                timeoutMs = 1_000L,
            ),
        )

        assertFalse(outcome.ok)
        assertFalse(outcome.playingObserved)
        assertEquals("AUTH_EXPIRED", outcome.playbackErrorCode)
        assertEquals(PluginTestRootCauseCategory.AUTH_EXPIRED_OR_MISSING, outcome.rootCauseCategory)
    }

    @Test
    fun `capture and restorePlaybackContext restore queue, position, and paused state even under cancellation`() =
        runBlocking {
            val origSong1 = Song(id = "orig-1", serverId = ServerId("srv-1"), title = "Orig 1", displayArtist = "A")
            val origSong2 = Song(id = "orig-2", serverId = ServerId("srv-1"), title = "Orig 2", displayArtist = "B")
            val origQueue = PlaybackQueueSnapshot(
                items = persistentListOf(
                    PlaybackQueueItem("q1", origSong1, QueueSection.HISTORY, 0),
                    PlaybackQueueItem("q2", origSong2, QueueSection.CONTINUATION, 1),
                ),
                currentIndex = 1,
                positionMs = 42_500L,
                isShuffleEnabled = false,
                sourceContext = QueueSourceContext("Album X", QueueSourceType.ALBUM, "alb-1"),
            )
            val controller = FakePlaybackController(
                initial = PlaybackUiState(
                    currentSong = origSong2,
                    isPlaying = false,
                    positionMs = 42_500L,
                    queueSnapshot = origQueue,
                ),
            )
            val spi = AppPluginPlaybackTestSpi.createForTesting(playbackController = controller)

            val snapshot = spi.capturePlaybackContext()
            assertNotNull(snapshot)
            assertEquals(2, snapshot!!.queueSize)
            assertEquals("orig-2", snapshot.currentSongId)
            assertFalse(snapshot.wasPlaying)
            assertEquals(42_500L, snapshot.positionMs)

            // Mutate playback state during a test run, then cancel a job whose finally block restores context.
            controller.playSongs(listOf(Song(id = "temp", serverId = ServerId("plugin:mf_demo"), title = "T", displayArtist = "A")))
            assertEquals("temp", controller.playbackState.value.currentSong?.id)

            val job = launch {
                try {
                    delay(10_000L)
                } finally {
                    val restored = spi.restorePlaybackContext(snapshot)
                    assertTrue(restored)
                }
            }
            delay(20L)
            job.cancel(CancellationException("test_cancel"))
            job.join()

            assertEquals("orig-2", controller.playbackState.value.currentSong?.id)
            assertEquals(42_500L, controller.lastRestoredPositionMs)
            assertFalse(controller.playbackState.value.isPlaying)
            assertTrue(controller.pauseCallCount >= 1)
        }

    @Test
    fun `restorePlaybackContext clears queue when original context was empty`() = runBlocking {
        val controller = FakePlaybackController(initial = PlaybackUiState())
        val spi = AppPluginPlaybackTestSpi.createForTesting(playbackController = controller)

        val snapshot = spi.capturePlaybackContext()!!
        assertEquals(0, snapshot.queueSize)

        controller.playSongs(listOf(Song(id = "temp", serverId = ServerId("plugin:mf_demo"), title = "T", displayArtist = "A")))
        assertTrue(spi.restorePlaybackContext(snapshot))
        assertEquals(1, controller.stopAndClearCount)
        assertFalse(controller.playbackState.value.hasQueue)
    }

    @Test
    fun `inspectLyricsParse delegates to real PluginLyricsParseInspector for YRC, LRC, and empty probes`() =
        runBlocking {
            val spi = AppPluginPlaybackTestSpi.createForTesting(playbackController = FakePlaybackController())

            val yrcOutcome = spi.inspectLyricsParse(
                PluginLyricsParseTestRequest(
                    pluginId = "mf_demo",
                    trackId = "song_42",
                    lyricProbe = PluginTestLyricProbe(
                        hasRawYrc = true,
                        rawLyricText = "[1000,1500](1000,500,0)Hel(1500,1000,0)lo",
                    ),
                ),
            )
            assertTrue(yrcOutcome.ok)
            assertEquals("yrc", yrcOutcome.parserFormat)
            assertEquals(1, yrcOutcome.parsedLineCount)
            assertEquals(1, yrcOutcome.wordTimedLineCount)

            val emptyOutcome = spi.inspectLyricsParse(
                PluginLyricsParseTestRequest(
                    pluginId = "mf_demo",
                    trackId = "song_42",
                    lyricProbe = PluginTestLyricProbe(rawLyricText = "   "),
                ),
            )
            assertFalse(emptyOutcome.ok)
            assertEquals(0, emptyOutcome.parsedLineCount)
            assertEquals("empty", emptyOutcome.parserFormat)

            val translatedLrcProbe = AppPluginTestRuntimeSupport.toLyricProbe(
                PluginRawLyrics(
                    rawLrc = "[00:01.00]Glass light bends\n[00:05.00]Every note stays clear",
                    translation = "[00:01.00]琉璃微光掠过\n[00:05.00]每个音符澄澈",
                ),
            )
            val translatedLrcOutcome = spi.inspectLyricsParse(
                PluginLyricsParseTestRequest(
                    pluginId = "mf_demo",
                    trackId = "song_42",
                    lyricProbe = translatedLrcProbe,
                ),
            )
            assertTrue(translatedLrcOutcome.ok)
            assertTrue(translatedLrcOutcome.hasTranslation)
            assertEquals(2, translatedLrcOutcome.parsedLineCount)

            val structuredProbe = AppPluginTestRuntimeSupport.toLyricProbe(
                PluginRawLyrics(
                    lines = listOf(
                        PluginStructuredLyricLine(
                            startMs = 1_000L,
                            endMs = 3_000L,
                            text = "Hello world",
                            translation = "你好世界",
                            words = listOf(
                                PluginStructuredLyricWord(1_000L, 1_800L, "Hello "),
                                PluginStructuredLyricWord(1_800L, 3_000L, "world"),
                            ),
                        ),
                    ),
                    rawLrc = "[00:01.00]Hello world",
                    translation = "[00:01.00]你好世界",
                ),
            )
            val structuredOutcome = spi.inspectLyricsParse(
                PluginLyricsParseTestRequest(
                    pluginId = "mf_demo",
                    trackId = "song_42",
                    lyricProbe = structuredProbe,
                ),
            )
            assertTrue(structuredOutcome.ok)
            assertTrue(structuredOutcome.hasTranslation)
            assertEquals("structured_word", structuredOutcome.parserFormat)
            assertEquals(1, structuredOutcome.wordTimedLineCount)
        }
}
