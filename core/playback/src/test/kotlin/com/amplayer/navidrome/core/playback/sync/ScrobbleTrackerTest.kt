package com.amplayer.navidrome.core.playback.sync

import com.amplayer.navidrome.core.database.PendingScrobbleRecord
import com.amplayer.navidrome.core.database.PendingStarMutation
import com.amplayer.navidrome.core.database.StarTargetType
import com.amplayer.navidrome.core.database.SyncMutationRepository
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.source.PluginErrorCode
import com.amplayer.navidrome.core.source.PluginScrobbleRequest
import com.amplayer.navidrome.core.source.PluginSourceException
import com.amplayer.navidrome.core.source.SourceCapabilities
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class ScrobbleTrackerTest {

    private val serverId = ServerId.forPlugin("weilox.navidrome@nas")

    @Test
    fun submissionThresholdMatchesHalfDurationCappedAtFourMinutes() {
        // 3-minute song -> 90s
        assertEquals(90_000L, ScrobbleTracker.computeSubmissionThresholdMs(180_000L))
        // 10-minute song -> capped at 240s (4 minutes)
        assertEquals(240_000L, ScrobbleTracker.computeSubmissionThresholdMs(600_000L))
        // Unknown duration -> defaults to 240s
        assertEquals(240_000L, ScrobbleTracker.computeSubmissionThresholdMs(0L))
    }

    @Test
    fun emitsNowPlayingOnActualStartAndSubmissionAtHalfDuration_whileExcludingSeekJumps() = runTest {
        val fixture = Fixture(this)
        val tracker = fixture.tracker
        tracker.onTrackSelected(song(durationMs = 120_000L))
        tracker.onPlaybackSample(0L, isPlaying = false, wantsPlayback = true)
        fixture.advance(5_000L) // Initial buffering does not set the play timestamp.
        runCurrent()
        assertTrue(fixture.api.calls.isEmpty())

        val startedAt = fixture.epochMs
        tracker.onPlaybackSample(0L, isPlaying = true)
        runCurrent()
        assertEquals(listOf(ScrobbleCall(serverId, listOf("song-1"), listOf(startedAt), false)), fixture.api.calls)

        fixture.advance(10_000L)
        tracker.onPlaybackSample(10_000L, isPlaying = true)
        fixture.advance(200L)
        tracker.onPositionDiscontinuity(oldPositionMs = 10_200L, newPositionMs = 60_200L)
        assertEquals(10_200L, tracker.currentAccumulatedListenMs)
        assertFalse(tracker.hasSubmittedCurrentTrack)

        fixture.advance(49_799L)
        tracker.onPlaybackSample(109_999L, isPlaying = true)
        assertFalse(tracker.hasSubmittedCurrentTrack)
        fixture.advance(1L)
        tracker.onPlaybackSample(110_000L, isPlaying = true)
        fixture.advance(1_000L)
        tracker.onPlaybackSample(111_000L, isPlaying = true)
        runCurrent()
        assertTrue(tracker.hasSubmittedCurrentTrack)
        assertEquals(1, fixture.api.calls.size)
        assertEquals(listOf(Submission(serverId, "song-1", startedAt)), fixture.submissions)
    }

    @Test
    fun offlineOrFailedNowPlaying_stillHandsQualifiedPlayToOutbox() = runTest {
        for (offline in listOf(false, true)) {
            val fixture = Fixture(this, offline = offline, shouldFail = true)
            fixture.tracker.onTrackSelected(song(id = "song-offline"))
            fixture.tracker.onPlaybackSample(0L, isPlaying = true)
            val startedAt = fixture.epochMs
            fixture.advance(30_000L)
            fixture.tracker.onPlaybackSample(30_000L, isPlaying = true)
            runCurrent()

            assertTrue(fixture.tracker.hasSubmittedCurrentTrack)
            assertEquals(listOf(Submission(serverId, "song-offline", startedAt)), fixture.submissions)
            assertEquals(if (offline) 0 else 1, fixture.api.calls.size)
            assertTrue(fixture.api.calls.none { it.submission })
        }
    }

    @Test
    fun localFolderSongs_skipRemoteScrobbleAndOutbox() = runTest {
        val fixture = Fixture(this)
        fixture.tracker.onTrackSelected(song(server = ServerId("${ServerId.LOCAL_PREFIX}music")))
        fixture.tracker.onPlaybackSample(0L, isPlaying = true)
        fixture.advance(45_000L)
        fixture.tracker.onPlaybackSample(45_000L, isPlaying = true)
        runCurrent()

        assertTrue(fixture.api.calls.isEmpty())
        assertTrue(fixture.submissions.isEmpty())
    }

    @Test
    fun cachedServerSong_usesItsOwnServerAndResumesImmediatelyAfterPause() = runTest {
        val fixture = Fixture(this)
        val tracker = fixture.tracker
        val cachedSong = song(server = ServerId.forPlugin("weilox.navidrome@cache-origin"), durationMs = 60_000L)
        tracker.onTrackSelected(cachedSong)
        val startedAt = fixture.epochMs
        tracker.onPlaybackSample(10_000L, isPlaying = true) // Restored partway through the item.
        runCurrent()
        assertEquals(1, fixture.api.calls.size)

        fixture.advance(780L)
        tracker.onPlaybackSample(10_780L, isPlaying = true)
        fixture.advance(220L)
        tracker.onPlaybackSample(11_000L, isPlaying = false)
        assertEquals(1_000L, tracker.currentAccumulatedListenMs)
        fixture.advance(60_000L)
        fixture.epochMs -= 120_000L // Wall-clock correction must not affect listening or the outbox epoch.
        val resumedAt = fixture.epochMs
        tracker.onPlaybackSample(11_000L, isPlaying = true)
        runCurrent()
        assertEquals(1_000L, tracker.currentAccumulatedListenMs)
        assertEquals(listOf(startedAt, resumedAt).map { ScrobbleCall(cachedSong.serverId, listOf(cachedSong.id), listOf(it), false) }, fixture.api.calls)

        fixture.advance(29_000L)
        tracker.onPlaybackSample(40_000L, isPlaying = true)
        runCurrent()
        assertEquals(listOf(Submission(cachedSong.serverId, cachedSong.id, startedAt)), fixture.submissions)
    }

    @Test
    fun bufferingAndOffsetSeek_doNotCreditGapsOrReannouncePlayback() = runTest {
        val fixture = Fixture(this)
        val tracker = fixture.tracker
        tracker.onTrackSelected(song())
        tracker.onPlaybackSample(20_000L, isPlaying = true)
        runCurrent()
        fixture.advance(250L)
        tracker.onPlaybackSample(20_250L, isPlaying = false, wantsPlayback = true)
        fixture.advance(5_000L)
        tracker.onPlaybackSample(0L, isPlaying = false, wantsPlayback = true, rebasePosition = true)
        tracker.onPlaybackSample(0L, isPlaying = true)
        fixture.advance(250L)
        tracker.onPlaybackSample(250L, isPlaying = true)
        runCurrent()
        assertEquals(500L, tracker.currentAccumulatedListenMs)
        assertEquals(1, fixture.api.calls.size)
    }

    @Test
    fun playbackSpeedChangesAndStalledMedia_doNotInflateListeningTime() = runTest {
        val fixture = Fixture(this)
        val tracker = fixture.tracker
        tracker.onTrackSelected(song())
        tracker.onPlaybackSample(0L, isPlaying = true, speed = 2f)
        fixture.advance(1_000L)
        tracker.onPlaybackSample(2_000L, isPlaying = true, speed = 0.5f)
        fixture.advance(1_000L)
        tracker.onPlaybackSample(2_500L, isPlaying = true, speed = 0.5f)
        fixture.advance(10_000L)
        tracker.onPlaybackSample(2_500L, isPlaying = true, speed = 0.5f)
        assertEquals(2_000L, tracker.currentAccumulatedListenMs)
        assertFalse(tracker.hasSubmittedCurrentTrack)
    }

    @Test
    fun naturalTransitionAndRepeat_settleOutgoingTailAndStartIndependentRounds() = runTest {
        val fixture = Fixture(this)
        val tracker = fixture.tracker
        val first = song(id = "natural", durationMs = 2_000L)
        val repeated = song(id = "repeat", durationMs = 2_000L)
        val firstEpoch = fixture.epochMs
        tracker.onTrackSelected(first)
        tracker.onPlaybackSample(1_000L, isPlaying = true)
        fixture.advance(850L)
        tracker.onPlaybackSample(1_850L, isPlaying = true)
        fixture.advance(150L)
        tracker.onTrackEnded(2_000L)

        val repeatEpoch = fixture.epochMs
        tracker.onTrackSelected(repeated)
        tracker.onPlaybackSample(1_000L, isPlaying = true)
        fixture.advance(1_000L)
        tracker.onPositionDiscontinuity(2_000L, 0L)
        tracker.onTrackEnded()
        val nextRoundEpoch = fixture.epochMs
        tracker.onTrackSelected(repeated)
        tracker.onPlaybackSample(0L, isPlaying = true)
        assertEquals(0L, tracker.currentAccumulatedListenMs)
        fixture.advance(1_000L)
        tracker.onPlaybackSample(1_000L, isPlaying = true)
        runCurrent()

        assertEquals(
            listOf(
                Submission(serverId, first.id, firstEpoch),
                Submission(serverId, repeated.id, repeatEpoch),
                Submission(serverId, repeated.id, nextRoundEpoch),
            ),
            fixture.submissions,
        )
    }

    @Test
    fun manualTransitionSamplesBeforeDiscontinuousPlayerMutation() = runTest {
        val fixture = Fixture(this)
        val tracker = fixture.tracker
        val startedAt = fixture.epochMs
        tracker.onTrackSelected(song(id = "outgoing", durationMs = 2_000L))
        tracker.onPlaybackSample(0L, isPlaying = true)
        fixture.advance(900L)
        tracker.onPlaybackSample(900L, isPlaying = true)
        fixture.advance(100L)
        tracker.onPositionDiscontinuity(1_000L, 1_000L)
        tracker.onTrackSelected(song(id = "incoming", durationMs = 2_000L))
        tracker.onPlaybackSample(0L, isPlaying = true, rebasePosition = true)
        runCurrent()
        assertEquals(listOf(Submission(serverId, "outgoing", startedAt)), fixture.submissions)
        assertEquals(0L, tracker.currentAccumulatedListenMs)
    }

    @Test
    fun stopAndReleaseSampleTail_clearSessionAndKeepAlreadyQualifiedSubmission() = runTest {
        val fixture = Fixture(this)
        val tracker = fixture.tracker
        val stoppedAt = fixture.epochMs
        tracker.onTrackSelected(song(id = "stop", durationMs = 2_000L))
        tracker.onPlaybackSample(0L, isPlaying = true)
        fixture.advance(950L)
        tracker.onPlaybackSample(950L, isPlaying = true)
        fixture.advance(50L)
        tracker.onTrackEnded(1_000L)
        tracker.onTrackEnded(1_000L) // A subsequent idle/release callback is harmless.

        val releasedAt = fixture.epochMs
        tracker.onTrackSelected(song(id = "release", durationMs = 2_000L))
        tracker.onPlaybackSample(500L, isPlaying = true)
        fixture.advance(1_000L)
        tracker.onTrackEnded(1_500L)
        assertEquals(0L, tracker.currentAccumulatedListenMs)
        runCurrent()
        assertEquals(listOf(Submission(serverId, "stop", stoppedAt), Submission(serverId, "release", releasedAt)), fixture.submissions)
    }

    @Test
    fun playerDurationIsUsedWhenSongDurationIsUnknown() = runTest {
        val fixture = Fixture(this)
        val tracker = fixture.tracker
        tracker.onTrackSelected(song(durationMs = 0L))
        tracker.onPlaybackSample(0L, isPlaying = true)
        fixture.advance(1_000L)
        tracker.onPlaybackSample(1_000L, isPlaying = true, durationMs = 2_000L)
        assertTrue(tracker.hasSubmittedCurrentTrack)
    }

    @Test
    fun transientNowPlayingFailure_retriesWithBackoffWhilePlaying() = runTest {
        val fixture = Fixture(this)
        fixture.api.failuresLeft = 2
        fixture.tracker.onTrackSelected(song())
        fixture.tracker.onPlaybackSample(0L, isPlaying = true)
        runCurrent()
        assertEquals(1, fixture.api.calls.size)

        advanceTimeBy(999L)
        runCurrent()
        assertEquals(1, fixture.api.calls.size)
        advanceTimeBy(1L)
        runCurrent()
        assertEquals(2, fixture.api.calls.size)
        advanceTimeBy(1_999L)
        runCurrent()
        assertEquals(2, fixture.api.calls.size)
        advanceTimeBy(1L)
        runCurrent()
        assertEquals(3, fixture.api.calls.size)
        advanceTimeBy(60_000L)
        runCurrent()
        assertEquals(3, fixture.api.calls.size)
        assertTrue(fixture.submissions.isEmpty())
    }

    @Test
    fun pauseAndReleaseCancelInFlightNowPlayingImmediately() = runTest {
        val fixture = Fixture(this)
        fixture.api.holdRequests = true
        val tracker = fixture.tracker
        tracker.onTrackSelected(song())
        tracker.onPlaybackSample(0L, isPlaying = true)
        runCurrent()
        tracker.onPlaybackSample(0L, isPlaying = false)
        runCurrent()
        assertEquals(1, fixture.api.cancelledRequests)
        advanceTimeBy(60_000L)
        runCurrent()
        assertEquals(1, fixture.api.calls.size)

        tracker.onPlaybackSample(0L, isPlaying = true)
        runCurrent()
        assertEquals(2, fixture.api.calls.size)
        tracker.onTrackEnded(0L)
        runCurrent()
        assertEquals(2, fixture.api.cancelledRequests)
        advanceTimeBy(60_000L)
        runCurrent()
        assertEquals(2, fixture.api.calls.size)
    }

    @Test
    fun trackSwitchCancelsOldBackoffAndNewTrackHonorsServerCooldown() = runTest {
        val fixture = Fixture(this)
        fixture.api.failuresLeft = 1
        val tracker = fixture.tracker
        tracker.onTrackSelected(song(id = "old"))
        tracker.onPlaybackSample(0L, isPlaying = true)
        runCurrent()
        tracker.onTrackSelected(song(id = "new"))
        tracker.onPlaybackSample(0L, isPlaying = true)
        runCurrent()
        assertEquals(listOf("old"), fixture.api.calls.flatMap { it.songIds })
        advanceTimeBy(1_000L)
        runCurrent()
        assertEquals(listOf("old", "new"), fixture.api.calls.flatMap { it.songIds })
        advanceTimeBy(60_000L)
        runCurrent()
        assertEquals(listOf("old", "new"), fixture.api.calls.flatMap { it.songIds })
    }

    @Test
    fun continuousFailuresStopAfterThreeAttemptsAndPauseOrReconnectDoesNotResetBudget() = runTest {
        val fixture = Fixture(this, shouldFail = true)
        val tracker = fixture.tracker
        tracker.onTrackSelected(song(durationMs = 2_000L))
        tracker.onPlaybackSample(0L, isPlaying = true)
        runCurrent()
        fixture.advance(1_000L)
        tracker.onPlaybackSample(1_000L, isPlaying = true)
        advanceTimeBy(60_000L)
        runCurrent()
        assertEquals(3, fixture.api.calls.size)
        assertEquals(1, fixture.submissions.size)

        tracker.onPlaybackSample(1_000L, isPlaying = false)
        tracker.onPlaybackSample(1_000L, isPlaying = true)
        fixture.connected.value = false
        runCurrent()
        fixture.connected.value = true
        advanceTimeBy(60_000L)
        runCurrent()
        assertEquals(3, fixture.api.calls.size)
    }

    @Test
    fun retryAfterSuppressesSameServerAcrossTrackChangesWithoutBlockingAnotherServer() = runTest {
        val fixture = Fixture(this)
        val tracker = fixture.tracker
        fixture.api.failure = PluginSourceException(PluginErrorCode.RATE_LIMITED, "busy", httpStatus = 429, retryAfterMs = 90_000L)
        tracker.onTrackSelected(song(id = "limited"))
        tracker.onPlaybackSample(0L, isPlaying = true)
        runCurrent()
        fixture.api.failure = null
        tracker.onTrackSelected(song(id = "healthy", server = ServerId.forPlugin("weilox.navidrome@other")))
        tracker.onPlaybackSample(0L, isPlaying = true)
        runCurrent()
        tracker.onTrackSelected(song(id = "current"))
        tracker.onPlaybackSample(0L, isPlaying = true)
        advanceTimeBy(89_999L)
        runCurrent()
        assertEquals(listOf("limited", "healthy"), fixture.api.calls.flatMap { it.songIds })
        advanceTimeBy(1L)
        runCurrent()
        assertEquals(listOf("limited", "healthy", "current"), fixture.api.calls.flatMap { it.songIds })
    }

    @Test
    fun authenticationErrorStopsAnnouncementsForThePlaybackRound() = runTest {
        val fixture = Fixture(this)
        fixture.api.failure = PluginSourceException(PluginErrorCode.AUTH_EXPIRED, "credentials", httpStatus = 401)
        fixture.tracker.onTrackSelected(song())
        fixture.tracker.onPlaybackSample(0L, isPlaying = true)
        runCurrent()
        fixture.api.failure = null
        fixture.connected.value = false
        runCurrent()
        fixture.connected.value = true
        advanceTimeBy(120_000L)
        runCurrent()
        assertEquals(1, fixture.api.calls.size)
    }

    @Test
    fun rapidSuccessfulTrackChangesCoalesceAtTheServerRequestLimit() = runTest {
        val fixture = Fixture(this)
        repeat(50) {
            fixture.tracker.onTrackSelected(song(id = "track-$it"))
            fixture.tracker.onPlaybackSample(0L, isPlaying = true)
            runCurrent()
        }
        assertEquals(30, fixture.api.calls.size)
        advanceTimeBy(30_000L)
        runCurrent()
        assertEquals(31, fixture.api.calls.size)
        assertEquals(listOf("track-49"), fixture.api.calls.last().songIds)
    }

    @Test
    fun networkRecoveryAndLeavingOfflineModeAnnounceOnlyTheCurrentPlayingTrack() = runTest {
        val fixture = Fixture(this, connected = false)
        val tracker = fixture.tracker
        tracker.onTrackSelected(song(id = "old"))
        tracker.onPlaybackSample(0L, isPlaying = true)
        runCurrent()
        tracker.onTrackSelected(song(id = "current"))
        tracker.onPlaybackSample(0L, isPlaying = true)
        runCurrent()
        assertTrue(fixture.api.calls.isEmpty())

        fixture.connected.value = true
        runCurrent()
        assertEquals(listOf("current"), fixture.api.calls.flatMap { it.songIds })

        fixture.offlineMode.value = true
        fixture.connected.value = false
        runCurrent()
        fixture.connected.value = true
        runCurrent()
        assertEquals(1, fixture.api.calls.size)

        fixture.offlineMode.value = false
        runCurrent()
        assertEquals(listOf("current", "current"), fixture.api.calls.flatMap { it.songIds })

        fixture.connected.value = false
        runCurrent()
        tracker.onPlaybackSample(0L, isPlaying = false)
        fixture.connected.value = true
        runCurrent()
        assertEquals(2, fixture.api.calls.size)
    }

    @Test
    fun roomWriteFailureRetriesSameQualifiedEventAfterTrackRelease() = runTest {
        val room = InMemorySyncMutationRepository()
        val attempts = mutableListOf<Submission>()
        val repository = object : SyncMutationRepository by room {
            override suspend fun enqueueScrobble(serverId: ServerId, songId: String, playedAtEpochMs: Long): Long {
                attempts.add(Submission(serverId, songId, playedAtEpochMs))
                if (attempts.size == 1) throw IllegalStateException("Room write failed")
                return room.enqueueScrobble(serverId, songId, playedAtEpochMs)
            }

            override suspend fun enqueueScrobble(record: PendingScrobbleRecord): Long {
                attempts.add(Submission(record.serverId, record.songId, record.playedAtEpochMs))
                if (attempts.size == 1) throw IllegalStateException("Room write failed")
                return room.enqueueScrobble(record)
            }
        }
        var scheduledCount = 0
        var elapsedMs = 0L
        val epochMs = 1_760_000_000_000L
        val tracker = ScrobbleTracker(
            sourceRegistry = RecordingScrobbleRegistry(),
            submissionSink = ScrobbleReporter(repository, scheduler = { scheduledCount++ }),
            epochClockMs = { epochMs },
            elapsedClockMs = { elapsedMs },
            scope = backgroundScope,
        )
        tracker.onTrackSelected(song(durationMs = 2_000L))
        tracker.onPlaybackSample(0L, isPlaying = true)
        elapsedMs += 1_000L
        tracker.onTrackEnded(1_000L)
        runCurrent()
        assertEquals(1, attempts.size)
        assertTrue(room.scrobbles.isEmpty())
        assertEquals(0, scheduledCount)

        advanceTimeBy(1_000L)
        runCurrent()
        assertEquals(List(2) { Submission(serverId, "song-1", epochMs) }, attempts)
        assertEquals(listOf(epochMs), room.scrobbles.map { it.playedAtEpochMs })
        assertEquals(1, scheduledCount)
    }

    @Test
    fun sourceWithoutScrobbleCapability_skipsNowPlayingAndSubmission() = runTest {
        val unsupportedId = ServerId.forPlugin("plain_plugin")
        val registry = MapSourceRegistry(
            mapOf(
                unsupportedId to StubMusicSource(
                    serverId = unsupportedId,
                    capabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(supportsScrobble = false),
                ),
            ),
        )
        val submissions = mutableListOf<Submission>()
        var elapsed = 0L
        val tracker = ScrobbleTracker(
            sourceRegistry = registry,
            submissionSink = { s, id, t -> submissions.add(Submission(s, id, t)) },
            elapsedClockMs = { elapsed },
            scope = backgroundScope,
        )
        tracker.onTrackSelected(song(id = "no-scrobble", server = unsupportedId, durationMs = 2_000L))
        tracker.onPlaybackSample(0L, isPlaying = true)
        elapsed += 1_500L
        tracker.onPlaybackSample(1_500L, isPlaying = true)
        runCurrent()
        assertFalse(tracker.hasSubmittedCurrentTrack)
        assertTrue(submissions.isEmpty())
    }

    private fun song(id: String = "song-1", server: ServerId = serverId, durationMs: Long = 60_000L) = Song(
        id = id,
        serverId = server,
        title = "晴天",
        displayArtist = "周杰伦",
        durationMs = durationMs,
    )

    private class Fixture(scope: TestScope, offline: Boolean = false, connected: Boolean = true, shouldFail: Boolean = false) {
        var epochMs = 1_760_000_000_000L
        private var elapsedMs = 20_000L
        val offlineMode = MutableStateFlow(offline)
        val connected = MutableStateFlow(connected)
        val api = RecordingScrobbleRegistry(shouldFail)
        val submissions = mutableListOf<Submission>()
        val tracker = ScrobbleTracker(
            sourceRegistry = api,
            submissionSink = { server, song, time -> submissions.add(Submission(server, song, time)) },
            canSendNowPlaying = combine(offlineMode, this.connected) { offlineMode, connected -> !offlineMode && connected },
            epochClockMs = { epochMs },
            elapsedClockMs = { elapsedMs + scope.testScheduler.currentTime },
            scope = scope.backgroundScope,
        )

        fun advance(ms: Long) {
            epochMs += ms
            elapsedMs += ms
        }
    }

    private data class Submission(val serverId: ServerId, val songId: String, val playedAtEpochMs: Long)

    data class ScrobbleCall(
        val serverId: ServerId,
        val songIds: List<String>,
        val timesEpochMs: List<Long>,
        val submission: Boolean,
    )

    private class RecordingScrobbleRegistry(
        private val shouldFail: Boolean = false,
    ) : com.amplayer.navidrome.core.source.SourceRegistry {
        val calls = mutableListOf<ScrobbleCall>()
        var failuresLeft = 0
        var failure: Exception? = null
        var holdRequests = false
        var cancelledRequests = 0

        private val delegate = MapSourceRegistry(
            dynamicFactory = { sid ->
                if (sid.isLocalFolderId) null else object : StubMusicSource(serverId = sid) {
                    override suspend fun scrobble(request: PluginScrobbleRequest): Result<Boolean> {
                        calls.add(
                            ScrobbleCall(
                                serverId = sid,
                                songIds = request.items.map { it.song.id },
                                timesEpochMs = request.items.map { it.playedAtEpochMs ?: 0L },
                                submission = request.submission,
                            ),
                        )
                        if (holdRequests) {
                            try {
                                awaitCancellation()
                            } finally {
                                cancelledRequests++
                            }
                        }
                        failure?.let { return Result.failure(it) }
                        if (shouldFail || failuresLeft > 0) {
                            if (failuresLeft > 0) failuresLeft--
                            return Result.failure(IOException("NAS unreachable"))
                        }
                        return Result.success(true)
                    }
                }
            },
        )

        override val sources = delegate.sources
        override fun getSource(serverId: ServerId) = delegate.getSource(serverId)
        override fun capabilitiesFor(serverId: ServerId) = delegate.capabilitiesFor(serverId)
        override fun onActiveSourceSwitched(nextServerId: ServerId?) = Unit
    }
}

internal class InMemorySyncMutationRepository : SyncMutationRepository {
    val scrobbles = mutableListOf<PendingScrobbleRecord>()
    val starMutations = mutableListOf<PendingStarMutation>()
    val quarantinedScrobbles = mutableListOf<PendingScrobbleRecord>()
    val quarantinedStars = mutableListOf<PendingStarMutation>()
    val albumStarredLocal = mutableMapOf<String, Boolean>()
    val artistStarredLocal = mutableMapOf<String, Boolean>()
    val scrobblePlayLocalUpdates = mutableListOf<Triple<ServerId, String, Long>>()
    private var nextId = 1L

    override suspend fun enqueueScrobble(
        serverId: ServerId,
        songId: String,
        playedAtEpochMs: Long,
    ): Long {
        (scrobbles + quarantinedScrobbles).firstOrNull {
            it.serverId == serverId && it.songId == songId && it.playedAtEpochMs == playedAtEpochMs
        }?.let { return it.id }
        val id = nextId++
        scrobbles.add(PendingScrobbleRecord(id, serverId, songId, playedAtEpochMs, 0))
        return id
    }

    override suspend fun getPendingScrobbles(
        serverId: ServerId,
        limit: Int,
    ): ImmutableList<PendingScrobbleRecord> =
        scrobbles.filter { it.serverId == serverId }.sortedWith(compareBy({ it.retryCount }, { it.playedAtEpochMs }, { it.id }))
            .take(limit).toImmutableList()

    override suspend fun deleteScrobbles(ids: List<Long>) {
        val idSet = ids.toSet()
        scrobbles.removeAll { it.id in idSet }
    }

    override suspend fun incrementScrobbleRetry(ids: List<Long>) {
        val idSet = ids.toSet()
        scrobbles.replaceAll { rec -> if (rec.id in idSet) rec.copy(retryCount = rec.retryCount + 1) else rec }
    }

    override suspend fun quarantineScrobble(id: Long) {
        scrobbles.firstOrNull { it.id == id }?.let { quarantinedScrobbles.add(it) }
        deleteScrobbles(listOf(id))
    }

    override suspend fun recordScrobblePlayLocal(
        serverId: ServerId,
        songId: String,
        playedAtEpochMs: Long,
    ) {
        scrobblePlayLocalUpdates += Triple(serverId, songId, playedAtEpochMs)
    }

    override suspend fun enqueueStarMutation(
        serverId: ServerId,
        targetType: StarTargetType,
        targetId: String,
        isStarred: Boolean,
        createdAtEpochMs: Long,
    ): Long = enqueueStarMutation(serverId, targetType, targetId, isStarred, createdAtEpochMs, null)

    override suspend fun enqueueStarMutation(
        serverId: ServerId,
        targetType: StarTargetType,
        targetId: String,
        isStarred: Boolean,
        createdAtEpochMs: Long,
        inFlightId: Long?,
    ): Long {
        starMutations.removeAll {
            it.serverId == serverId && it.targetType == targetType && it.targetId == targetId && it.id != inFlightId
        }
        val id = nextId++
        starMutations.add(PendingStarMutation(id, serverId, targetType, targetId, isStarred, createdAtEpochMs))
        return id
    }

    override suspend fun compactStarMutations(serverId: ServerId) {
        val latest = starMutations.filter { it.serverId == serverId }.groupBy { it.targetType to it.targetId }
            .values.map { rows -> rows.maxBy { it.id }.id }.toSet()
        starMutations.removeAll { it.serverId == serverId && it.id !in latest }
    }

    override suspend fun quarantineStarMutation(id: Long) {
        starMutations.firstOrNull { it.id == id }?.let { quarantinedStars.add(it) }
        deleteStarMutations(listOf(id))
    }

    override suspend fun countPendingSyncMutations(serverId: ServerId): Int =
        scrobbles.count { it.serverId == serverId } + starMutations.count { it.serverId == serverId }

    override suspend fun getPendingStarMutations(
        serverId: ServerId,
        limit: Int,
    ): ImmutableList<PendingStarMutation> =
        starMutations.filter { it.serverId == serverId }.sortedBy { it.createdAtEpochMs }.take(limit).toImmutableList()

    override suspend fun deleteStarMutations(ids: List<Long>) {
        val idSet = ids.toSet()
        starMutations.removeAll { it.id in idSet }
    }

    override suspend fun setAlbumStarredLocal(
        serverId: ServerId,
        albumId: String,
        isStarred: Boolean,
        starredAtEpochMs: Long?,
    ) {
        albumStarredLocal[albumId] = isStarred
    }

    override suspend fun setArtistStarredLocal(
        serverId: ServerId,
        artistId: String,
        isStarred: Boolean,
        starredAtEpochMs: Long?,
    ) {
        artistStarredLocal[artistId] = isStarred
    }

    override fun observeAllLyricsOffsets(serverId: ServerId): Flow<Map<String, Long>> = flowOf(emptyMap())

    override suspend fun restoreLyricsOffsets(serverId: ServerId, offsetsBySongId: Map<String, Long>) = Unit
}
