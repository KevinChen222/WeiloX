package com.amplayer.navidrome.automation.plugintest

import android.content.Intent
import com.amplayer.navidrome.core.automation.plugintest.PlaybackControlAction
import com.amplayer.navidrome.core.automation.plugintest.PlaybackControlRequest
import com.amplayer.navidrome.core.automation.plugintest.PluginPlaybackTestRequest
import com.amplayer.navidrome.core.automation.plugintest.PluginTestCachedEntity
import com.amplayer.navidrome.core.automation.plugintest.ScrobbleE2eFinishMode
import com.amplayer.navidrome.core.automation.plugintest.ScrobbleE2eRequest
import com.amplayer.navidrome.core.automation.session.MonotonicClock
import com.amplayer.navidrome.core.database.OfflineDownloadRecord
import com.amplayer.navidrome.core.database.PendingScrobbleRecord
import com.amplayer.navidrome.core.database.PendingStarMutation
import com.amplayer.navidrome.core.database.StarTargetType
import com.amplayer.navidrome.core.database.SyncMutationRepository
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.PlaybackQueueItem
import com.amplayer.navidrome.core.model.PlaybackQueueSnapshot
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.QueueSection
import com.amplayer.navidrome.core.model.QueueSourceContext
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.OfflineDownloadQuality
import com.amplayer.navidrome.core.playback.PlaybackController
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.amplayer.navidrome.core.playback.dsp.EqPreset
import com.amplayer.navidrome.core.playback.dsp.EqualizerState
import com.amplayer.navidrome.core.playback.sync.ScrobbleDiagnostics
import com.amplayer.navidrome.core.playback.sync.ScrobbleFlushOutcome
import com.amplayer.navidrome.core.playback.sync.ScrobbleOutboxFlusher
import com.amplayer.navidrome.core.playback.sync.ScrobbleSubmissionEvent
import com.amplayer.navidrome.core.playback.sync.ScrobbleSubmissionSink
import com.amplayer.navidrome.core.playback.sync.ScrobbleTracker
import com.amplayer.navidrome.core.playback.timer.SleepTimerState
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.MusicSource
import com.amplayer.navidrome.core.source.PluginScrobblePolicy
import com.amplayer.navidrome.core.source.ResolvedStreamMedia
import com.amplayer.navidrome.core.source.ScrobbleEndReason
import com.amplayer.navidrome.core.source.ScrobbleSubmissionTiming
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.core.source.SourceRegistry
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestEntityKind
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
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
import org.junit.Assert.assertTrue
import org.junit.Test

class AppPluginScrobbleAndPlaybackControlSpiTest {

    private class FakeVolumeAccess(var currentVolume: Int = 9) : StreamMusicVolumeAccess {
        val history = ArrayList<Int>()
        override fun getStreamMusicVolume(): Int = currentVolume
        override fun setStreamMusicVolume(volume: Int): Boolean {
            currentVolume = volume
            history += volume
            return true
        }
    }

    private class FakeSyncMutationRepository : SyncMutationRepository {
        private val seq = AtomicLong(1L)
        private val rows = LinkedHashMap<Long, PendingScrobbleRecord>()

        fun addPending(serverId: ServerId, songId: String): Long {
            val id = seq.getAndIncrement()
            rows[id] = PendingScrobbleRecord(id = id, serverId = serverId, songId = songId, playedAtEpochMs = 1_000L, retryCount = 0)
            return id
        }

        fun addQuarantined(serverId: ServerId, songId: String): Long {
            val id = seq.getAndIncrement()
            rows[id] = PendingScrobbleRecord(id = id, serverId = serverId, songId = songId, playedAtEpochMs = 1_000L, retryCount = -1)
            return id
        }

        override suspend fun enqueueScrobble(serverId: ServerId, songId: String, playedAtEpochMs: Long): Long =
            addPending(serverId, songId)

        override suspend fun enqueueScrobble(record: PendingScrobbleRecord): Long {
            val id = seq.getAndIncrement()
            rows[id] = record.copy(id = id)
            return id
        }

        override suspend fun countPendingScrobbles(serverId: ServerId): Int =
            rows.values.count { it.serverId == serverId && it.retryCount >= 0 && !it.isDraft }

        override suspend fun countQuarantinedScrobbles(serverId: ServerId): Int =
            rows.values.count { it.serverId == serverId && it.retryCount < 0 }

        override suspend fun listScrobbleOutboxServerIds(): List<ServerId> =
            rows.values.map { it.serverId }.distinct()

        override suspend fun clearPendingScrobbles(serverId: ServerId): Int {
            var count = 0
            val iter = rows.entries.iterator()
            while (iter.hasNext()) {
                val r = iter.next().value
                if (r.serverId == serverId && r.retryCount >= 0) {
                    iter.remove()
                    count++
                }
            }
            return count
        }

        override suspend fun clearQuarantinedScrobbles(serverId: ServerId): Int {
            var count = 0
            val iter = rows.entries.iterator()
            while (iter.hasNext()) {
                val r = iter.next().value
                if (r.serverId == serverId && r.retryCount < 0) {
                    iter.remove()
                    count++
                }
            }
            return count
        }

        override suspend fun getPendingScrobbles(serverId: ServerId, limit: Int): ImmutableList<PendingScrobbleRecord> =
            rows.values.filter { it.serverId == serverId && it.retryCount >= 0 && !it.isDraft }.take(limit).toImmutableList()

        override suspend fun deleteScrobbles(ids: List<Long>) {
            ids.forEach { rows.remove(it) }
        }

        override suspend fun incrementScrobbleRetry(ids: List<Long>) = Unit
        override suspend fun quarantineScrobble(id: Long) {
            rows[id]?.let { rows[id] = it.copy(retryCount = -1) }
        }

        override suspend fun enqueueStarMutation(serverId: ServerId, targetType: StarTargetType, targetId: String, isStarred: Boolean, createdAtEpochMs: Long): Long = 0L
        override suspend fun enqueueStarMutation(serverId: ServerId, targetType: StarTargetType, targetId: String, isStarred: Boolean, createdAtEpochMs: Long, inFlightId: Long?): Long = 0L
        override suspend fun compactStarMutations(serverId: ServerId) = Unit
        override suspend fun getPendingStarMutations(serverId: ServerId, limit: Int): ImmutableList<PendingStarMutation> = persistentListOf()
        override suspend fun deleteStarMutations(ids: List<Long>) = Unit
        override suspend fun quarantineStarMutation(id: Long) = Unit
        override suspend fun setAlbumStarredLocal(serverId: ServerId, albumId: String, isStarred: Boolean, starredAtEpochMs: Long?) = Unit
        override suspend fun setArtistStarredLocal(serverId: ServerId, artistId: String, isStarred: Boolean, starredAtEpochMs: Long?) = Unit
        override fun observeAllLyricsOffsets(serverId: ServerId): Flow<Map<String, Long>> = flowOf(emptyMap())
        override suspend fun restoreLyricsOffsets(serverId: ServerId, offsetsBySongId: Map<String, Long>) = Unit
    }

    private class FakePlaybackController(initial: PlaybackUiState = PlaybackUiState()) : PlaybackController {
        val state = MutableStateFlow(initial)
        override val playbackState: StateFlow<PlaybackUiState> = state
        override val sleepTimerState: StateFlow<SleepTimerState> = MutableStateFlow(SleepTimerState())
        override val eqState: StateFlow<EqualizerState> = MutableStateFlow(EqualizerState())

        var onPlaySongs: ((List<Song>) -> Unit)? = null
        var onSeek: ((Long) -> Unit)? = null
        var onSkipNext: (() -> Unit)? = null
        var onStop: (() -> Unit)? = null
        val seekTargets = ArrayList<Long>()

        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun playSongs(songs: List<Song>, startIndex: Int, sourceContext: QueueSourceContext?, shuffle: Boolean) {
            val items = songs.mapIndexed { idx, s -> PlaybackQueueItem("q_${idx}_${s.id}", s, QueueSection.CONTINUATION, idx) }.toImmutableList()
            val current = songs.getOrNull(startIndex)
            state.value = state.value.copy(
                currentSong = current,
                isPlaying = current != null,
                isBuffering = false,
                positionMs = 0L,
                durationMs = current?.durationMs?.takeIf { it > 0L } ?: 180_000L,
                queueSnapshot = PlaybackQueueSnapshot(items = items, currentIndex = if (current != null) startIndex else -1),
                errorMessage = null,
                errorPluginCode = null,
            )
            onPlaySongs?.invoke(songs)
        }

        override fun playSongsAtPosition(songs: List<Song>, startIndex: Int, sourceContext: QueueSourceContext?, shuffle: Boolean, initialPositionMs: Long) {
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
            state.value = state.value.copy(isPlaying = false)
        }

        override fun stopAndClearQueue() {
            state.value = PlaybackUiState()
            onStop?.invoke()
        }

        override fun seekTo(positionMs: Long) {
            seekTargets += positionMs
            state.value = state.value.copy(positionMs = positionMs)
            onSeek?.invoke(positionMs)
        }

        override fun skipToNext() {
            val snap = state.value.queueSnapshot
            val nextIdx = snap.currentIndex + 1
            if (nextIdx in snap.items.indices) {
                state.value = state.value.copy(
                    currentSong = snap.items[nextIdx].song,
                    queueSnapshot = snap.copy(currentIndex = nextIdx),
                    positionMs = 0L,
                )
            }
            onSkipNext?.invoke()
        }

        override fun skipToPrevious() {
            val snap = state.value.queueSnapshot
            val prevIdx = snap.currentIndex - 1
            if (prevIdx in snap.items.indices) {
                state.value = state.value.copy(
                    currentSong = snap.items[prevIdx].song,
                    queueSnapshot = snap.copy(currentIndex = prevIdx),
                    positionMs = 0L,
                )
            } else {
                state.value = state.value.copy(positionMs = 0L)
            }
        }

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

    @Test
    fun `TestStreamMusicMuteGuard saves mutes and always restores volume under normal exception cancellation and nesting`() =
        runBlocking {
            val volume = FakeVolumeAccess(currentVolume = 11)
            val guard = TestStreamMusicMuteGuard.createForTesting(volume)

            // muteDuringTest = false does not touch volume.
            val unmuted = guard.withMutedIfRequested(false) { "ok" }
            assertEquals("ok", unmuted.value)
            assertFalse(unmuted.muteApplied)
            assertEquals(11, volume.currentVolume)
            assertTrue(volume.history.isEmpty())

            // Normal execution saves 11, mutes to 0, restores to 11.
            var volumeInside = -1
            val muted = guard.withMutedIfRequested(true) {
                volumeInside = volume.currentVolume
                "muted-ok"
            }
            assertEquals(0, volumeInside)
            assertTrue(muted.muteApplied)
            assertTrue(muted.volumeRestored)
            assertEquals(11, volume.currentVolume)
            assertEquals(listOf(0, 11), volume.history)

            // Exception inside block still restores 11 inside NonCancellable finally.
            volume.history.clear()
            val err = runCatching {
                guard.withMutedIfRequested(true) {
                    assertEquals(0, volume.currentVolume)
                    throw IllegalStateException("boom")
                }
            }.exceptionOrNull()
            assertTrue(err is IllegalStateException)
            assertEquals(11, volume.currentVolume)
            assertEquals(listOf(0, 11), volume.history)

            // Coroutine cancellation still restores 11 inside NonCancellable finally.
            volume.history.clear()
            val job = launch {
                guard.withMutedIfRequested(true) {
                    assertEquals(0, volume.currentVolume)
                    delay(10_000L)
                }
            }
            delay(20L)
            assertEquals(0, volume.currentVolume)
            job.cancel(CancellationException("cancel_test"))
            job.join()
            assertEquals(11, volume.currentVolume)
            assertEquals(listOf(0, 11), volume.history)

            // Nested leases keep original volume 11 and only restore on outermost release.
            volume.history.clear()
            guard.withMutedIfRequested(true) {
                assertEquals(0, volume.currentVolume)
                guard.withMutedIfRequested(true) {
                    assertEquals(0, volume.currentVolume)
                }
                assertEquals(0, volume.currentVolume)
            }
            assertEquals(11, volume.currentVolume)
            assertEquals(listOf(0, 11), volume.history)
        }

    @Test
    fun `AppPluginPlaybackTestSpi and AppPlaybackControlSpi honor muteDuringTest and restore volume on completion and cancellation`() =
        runBlocking {
            val volume = FakeVolumeAccess(currentVolume = 8)
            val guard = TestStreamMusicMuteGuard.createForTesting(volume)
            val song1 = Song(id = "s1", serverId = ServerId("plugin:mf_demo"), title = "One", displayArtist = "A", durationMs = 180_000L)
            val song2 = Song(id = "s2", serverId = ServerId("plugin:mf_demo"), title = "Two", displayArtist = "B", durationMs = 180_000L)
            val controller = FakePlaybackController(
                initial = PlaybackUiState(
                    currentSong = song1,
                    isPlaying = true,
                    positionMs = 5_000L,
                    durationMs = 180_000L,
                    queueSnapshot = PlaybackQueueSnapshot(
                        items = persistentListOf(
                            PlaybackQueueItem("q0", song1, QueueSection.CONTINUATION, 0),
                            PlaybackQueueItem("q1", song2, QueueSection.CONTINUATION, 1),
                        ),
                        currentIndex = 0,
                    ),
                ),
            )
            val controlSpi = AppPlaybackControlSpi.createForTesting(controller, guard)

            // All 7 playback.control actions.
            val pauseRes = controlSpi.executeControl(PlaybackControlRequest("r-pause", PlaybackControlAction.PAUSE, muteDuringTest = true))
            assertTrue(pauseRes.ok)
            assertFalse(pauseRes.isPlaying)
            assertTrue(pauseRes.muteApplied)
            assertTrue(pauseRes.volumeRestored)
            assertEquals(8, volume.currentVolume)

            val resumeRes = controlSpi.executeControl(PlaybackControlRequest("r-resume", PlaybackControlAction.RESUME, muteDuringTest = true))
            assertTrue(resumeRes.ok)
            assertTrue(resumeRes.isPlaying)
            assertEquals(8, volume.currentVolume)

            val seekRes = controlSpi.executeControl(PlaybackControlRequest("r-seek", PlaybackControlAction.SEEK_MS, positionMs = 30_000L))
            assertTrue(seekRes.ok)
            assertEquals(30_000L, seekRes.positionMs)

            val nextRes = controlSpi.executeControl(PlaybackControlRequest("r-next", PlaybackControlAction.NEXT))
            assertTrue(nextRes.ok)
            assertEquals("s2", nextRes.currentSongId)

            val prevRes = controlSpi.executeControl(PlaybackControlRequest("r-prev", PlaybackControlAction.PREVIOUS))
            assertTrue(prevRes.ok)
            assertEquals("s1", prevRes.currentSongId)

            val playRes = controlSpi.executeControl(
                PlaybackControlRequest(
                    requestId = "r-play",
                    action = PlaybackControlAction.PLAY_TRACK,
                    serverId = "plugin:mf_demo",
                    songId = "s2",
                    muteDuringTest = true,
                ),
            )
            assertTrue(playRes.ok)
            assertEquals("s2", playRes.currentSongId)
            assertEquals(8, volume.currentVolume)

            val stopRes = controlSpi.executeControl(PlaybackControlRequest("r-stop", PlaybackControlAction.STOP))
            assertTrue(stopRes.ok)
            assertFalse(stopRes.isPlaying)
            assertFalse(stopRes.hasQueue)

            // AppPluginPlaybackTestSpi with muteDuringTest = true restores volume even when cancelled mid-playback.
            val pbSpi = AppPluginPlaybackTestSpi.createForTesting(
                playbackController = controller,
                streamMusicMuteGuard = guard,
                progressObserveWindowMs = 5_000L,
            )
            val cached = PluginTestCachedEntity(
                refId = "ref_1",
                kind = PluginTestEntityKind.SONG,
                pluginId = "mf_demo",
                serverId = "plugin:mf_demo",
                accountRef = "__guest__",
                entityId = "s1",
                title = "One",
            )
            val cancelJob = launch {
                pbSpi.testTrackPlayback(
                    PluginPlaybackTestRequest(
                        requestId = "pb-cancel",
                        runId = "run-1",
                        stepId = "step-1",
                        pluginId = "mf_demo",
                        serverId = "plugin:mf_demo",
                        resolvedTrack = cached,
                        muteDuringTest = true,
                        timeoutMs = 5_000L,
                    ),
                )
            }
            delay(30L)
            assertEquals(0, volume.currentVolume)
            cancelJob.cancel(CancellationException("abort_playback_test"))
            cancelJob.join()
            assertEquals(8, volume.currentVolume)
        }

    @Test
    fun `AppPluginScrobbleTestSpi supports status redaction flush outbox clear and accelerated scrobble E2E`() =
        runBlocking {
            val serverId = ServerId("plugin:mf_demo")
            val song = Song(id = "song_e2e", serverId = serverId, title = "Secret Track Title", displayArtist = "A", durationMs = 200_000L)
            val volume = FakeVolumeAccess(currentVolume = 7)
            val guard = TestStreamMusicMuteGuard.createForTesting(volume)
            val repo = FakeSyncMutationRepository()
            val diagnostics = ScrobbleDiagnostics()
            val controller = FakePlaybackController()

            val policy = PluginScrobblePolicy(
                submissionTiming = ScrobbleSubmissionTiming.TRACK_END,
                minListenSeconds = 5,
                minListenRatio = 0.0,
            )
            val fakeSource = object : MusicSource {
                override val serverId: ServerId = serverId
                override val displayName: String = "Demo"
                override val capabilities: SourceCapabilities = SourceCapabilities(supportsScrobble = true)
                override val scrobblePolicy: PluginScrobblePolicy = policy
                override suspend fun resolveStream(
                    song: Song,
                    qualityTier: AudioQualityTier,
                    forceRefresh: Boolean,
                ): ResolvedStreamMedia? = null
            }
            val registry = object : SourceRegistry {
                override val sources: StateFlow<ImmutableList<MusicSource>> = MutableStateFlow(persistentListOf(fakeSource))
                override fun getSource(serverId: ServerId): MusicSource? = if (serverId == fakeSource.serverId) fakeSource else null
                override fun onActiveSourceSwitched(nextServerId: ServerId?) = Unit
            }

            var fakeElapsedMs = 1_000L
            val tracker = ScrobbleTracker(
                sourceRegistry = registry,
                submissionSink = object : ScrobbleSubmissionSink {
                    override suspend fun submit(serverId: ServerId, songId: String, playedAtEpochMs: Long) {
                        repo.addPending(serverId, songId)
                        diagnostics.queued(serverId)
                    }

                    override suspend fun submitEvent(event: ScrobbleSubmissionEvent) {
                        repo.addPending(event.song.serverId, event.song.id)
                        diagnostics.queued(event.song.serverId)
                    }
                },
                elapsedClockMs = { fakeElapsedMs },
            )
            val flusher = object : ScrobbleOutboxFlusher {
                override suspend fun flush(serverIds: List<ServerId>): ScrobbleFlushOutcome {
                    for (id in serverIds) {
                        val pending = repo.getPendingScrobbles(id, 100)
                        if (pending.isNotEmpty()) {
                            repo.deleteScrobbles(pending.map { it.id })
                            diagnostics.recordServerDelivered(id, pending.size)
                        }
                    }
                    return ScrobbleFlushOutcome.COMPLETE
                }
            }
            val playbackTestSpi = AppPluginPlaybackTestSpi.createForTesting(controller, streamMusicMuteGuard = guard)
            val scrobbleSpi = AppPluginScrobbleTestSpi.createForTesting(
                playbackController = controller,
                settingsProvider = { PlaybackSettings(scrobbleHistorySyncEnabled = true) },
                scrobbleDiagnostics = diagnostics,
                scrobbleTracker = tracker,
                syncMutationRepository = repo,
                scrobbleOutboxFlusher = flusher,
                installedPluginsProvider = {
                    listOf(
                        InstalledPlugin(
                            pluginId = "mf_demo",
                            serverId = serverId,
                            name = "Demo",
                            capabilities = SourceCapabilities(supportsScrobble = true),
                            scrobblePolicy = policy,
                        ),
                    )
                },
                sourceRegistryProvider = { registry },
                playbackTestSpi = playbackTestSpi,
                streamMusicMuteGuard = guard,
                pollIntervalMs = 10L,
                postEndSettleMs = 80L,
            )

            // 1. Status redacts URLs and reports pending + quarantined counts.
            repo.addPending(serverId, "song_a")
            repo.addQuarantined(serverId, "song_q")
            diagnostics.retained(1, IOException("POST https://api.secret.test/scrobble?token=xyz failed"), serverId)
            val status = scrobbleSpi.getStatus(serverId.value)
            assertEquals(1, status.totalPendingCount)
            assertEquals(1, status.totalQuarantinedCount)
            assertEquals("NETWORK_IO", status.servers.single().lastFailureCode)
            assertFalse((status.servers.single().lastError ?: "").contains("api.secret.test"))

            // 2. Flush delivers pending item and leaves quarantined untouched.
            val flushRes = scrobbleSpi.flush(serverId.value)
            assertTrue(flushRes.ok)
            assertEquals("complete", flushRes.outcome)
            assertEquals(1, flushRes.pendingBefore)
            assertEquals(0, flushRes.pendingAfter)
            assertEquals(1L, flushRes.deliveredDelta)
            assertEquals(1, repo.countQuarantinedScrobbles(serverId))

            // 3. Outbox clear removes quarantined item.
            val clearRes = scrobbleSpi.clearOutbox(serverId.value, includePending = false, includeQuarantined = true)
            assertTrue(clearRes.ok)
            assertEquals(0, clearRes.clearedPendingCount)
            assertEquals(1, clearRes.clearedQuarantinedCount)
            assertEquals(0, clearRes.remainingQuarantinedCount)

            // 4. Accelerated scrobble E2E: fast-seek near track end -> natural finish -> flush -> volume & context restored.
            controller.onPlaySongs = { songs ->
                val active = songs.first()
                tracker.onTrackSelected(active)
                tracker.onPlaybackSample(positionMs = 0L, isPlaying = true, durationMs = active.durationMs)
                fakeElapsedMs += 6_000L
                tracker.onPlaybackSample(positionMs = 6_000L, isPlaying = true, durationMs = active.durationMs)
            }
            controller.onSeek = { targetMs ->
                tracker.onPositionDiscontinuity(6_000L, targetMs)
                fakeElapsedMs += 2_500L
                tracker.onTrackEnded(finalPositionMs = song.durationMs, endReason = ScrobbleEndReason.COMPLETED)
                controller.state.value = controller.state.value.copy(isPlaying = false, positionMs = song.durationMs)
            }

            val e2eOutcome = scrobbleSpi.runScrobbleE2e(
                ScrobbleE2eRequest(
                    requestId = "e2e-1",
                    pluginId = "mf_demo",
                    serverId = serverId.value,
                    resolvedTrack = PluginTestCachedEntity(
                        refId = "ref_e2e",
                        kind = PluginTestEntityKind.SONG,
                        pluginId = "mf_demo",
                        serverId = serverId.value,
                        accountRef = "__guest__",
                        entityId = song.id,
                        title = song.title,
                    ),
                    fastSeekBeforeEndMs = 2_500L,
                    finishMode = ScrobbleE2eFinishMode.NATURAL,
                    flushAfterEnd = true,
                    muteDuringTest = true,
                    restorePlaybackContext = true,
                    timeoutMs = 5_000L,
                ),
            )
            assertTrue("Expected E2E success, got: $e2eOutcome", e2eOutcome.ok)
            assertTrue(e2eOutcome.playingObserved)
            assertTrue(e2eOutcome.fastSeekPerformed)
            assertTrue(e2eOutcome.trackEndedObserved)
            assertEquals(1L, e2eOutcome.deliveredDelta)
            assertEquals(0, e2eOutcome.pendingAfter)
            assertTrue(e2eOutcome.muteApplied)
            assertTrue(e2eOutcome.volumeRestored)
            assertTrue(e2eOutcome.playbackContextRestored)
            assertEquals(7, volume.currentVolume)
            assertEquals(listOf(177_500L), controller.seekTargets)
            assertFalse((e2eOutcome.actual ?: "").contains("Secret Track Title"))

            // 5. Skip finish mode settles scrobble via skipToNext / stop fallback and delivers.
            controller.seekTargets.clear()
            controller.onSeek = null
            controller.onSkipNext = {
                fakeElapsedMs += 1_000L
                tracker.onTrackEnded(finalPositionMs = 7_000L, endReason = ScrobbleEndReason.SKIPPED)
                controller.state.value = controller.state.value.copy(isPlaying = false)
            }
            val skipOutcome = scrobbleSpi.runScrobbleE2e(
                ScrobbleE2eRequest(
                    requestId = "e2e-skip",
                    pluginId = "mf_demo",
                    serverId = serverId.value,
                    songId = song.id,
                    finishMode = ScrobbleE2eFinishMode.SKIP,
                    flushAfterEnd = true,
                    muteDuringTest = true,
                    restorePlaybackContext = true,
                    timeoutMs = 5_000L,
                ),
            )
            assertTrue("Expected SKIP E2E success, got: $skipOutcome", skipOutcome.ok)
            assertFalse(skipOutcome.fastSeekPerformed)
            assertTrue(skipOutcome.trackEndedObserved)
            assertEquals(1L, skipOutcome.deliveredDelta)
            assertEquals(7, volume.currentVolume)
            assertTrue(controller.seekTargets.isEmpty())

            // 6. Cancellation mid-runScrobbleE2e still restores STREAM_MUSIC volume inside NonCancellable finally.
            controller.onPlaySongs = { _ ->
                // Leave playback running without triggering completion so cancellation happens mid-flight.
            }
            val cancelJob = launch {
                scrobbleSpi.runScrobbleE2e(
                    ScrobbleE2eRequest(
                        requestId = "e2e-cancel",
                        pluginId = "mf_demo",
                        serverId = serverId.value,
                        songId = song.id,
                        listenMs = 10_000L,
                        finishMode = ScrobbleE2eFinishMode.NATURAL,
                        muteDuringTest = true,
                        restorePlaybackContext = true,
                        timeoutMs = 15_000L,
                    ),
                )
            }
            delay(30L)
            assertEquals(0, volume.currentVolume)
            cancelJob.cancel(CancellationException("cancel_scrobble_e2e"))
            cancelJob.join()
            assertEquals(7, volume.currentVolume)
        }
}
