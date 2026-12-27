package com.amplayer.navidrome.core.playback.sync

import androidx.paging.PagingData
import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.database.PendingScrobbleRecord
import com.amplayer.navidrome.core.database.PendingStarMutation
import com.amplayer.navidrome.core.database.PlaybackPersistenceRepository
import com.amplayer.navidrome.core.database.SearchUiResult
import com.amplayer.navidrome.core.database.StarTargetType
import com.amplayer.navidrome.core.database.SyncMutationRepository
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.AlbumListType
import com.amplayer.navidrome.core.model.AlbumWithSongs
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.ArtistWithAlbums
import com.amplayer.navidrome.core.model.Genre
import com.amplayer.navidrome.core.model.MusicFolder
import com.amplayer.navidrome.core.model.PlaybackQueueItem
import com.amplayer.navidrome.core.model.PlaybackQueueSnapshot
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.PlaylistWithSongs
import com.amplayer.navidrome.core.model.QueueSection
import com.amplayer.navidrome.core.model.QueueSourceContext
import com.amplayer.navidrome.core.model.QueueSourceType
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.StarredItems
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.playback.ScrobblePlaybackSync
import com.amplayer.navidrome.core.source.MusicSource
import com.amplayer.navidrome.core.source.PluginErrorCode
import com.amplayer.navidrome.core.source.PluginRequestPolicy
import com.amplayer.navidrome.core.source.PluginScrobbleItem
import com.amplayer.navidrome.core.source.PluginScrobblePolicy
import com.amplayer.navidrome.core.source.PluginScrobbleRequest
import com.amplayer.navidrome.core.source.PluginSourceException
import com.amplayer.navidrome.core.source.ScrobbleEndReason
import com.amplayer.navidrome.core.source.ScrobbleEventType
import com.amplayer.navidrome.core.source.ScrobbleMediaType
import com.amplayer.navidrome.core.source.ScrobbleSourceContext
import com.amplayer.navidrome.core.source.ScrobbleSourceType
import com.amplayer.navidrome.core.source.ScrobbleSubmissionTiming
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.core.source.SourceRegistry
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.yield
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ScrobbleLifecycleAndDeliveryTest {

    private val serverId = ServerId.forPlugin("demo.streaming@main")
    private val trackEndPolicy = PluginScrobblePolicy(
        supportsNowPlaying = true,
        submissionTiming = ScrobbleSubmissionTiming.TRACK_END,
        maxBatchSize = 25,
        minListenSeconds = 30,
        minListenRatio = 0.5,
        supportsPodcastProgress = false,
        podcastProgressIntervalSec = 60,
        requiresAuth = true,
    )

    @Test
    fun `track_end settles final effective playedDurationMs across pause, buffering, seeks, completion, skip, stop, replace, error, and repeat rounds`() =
        runTest {
            val harness = createHarness(policy = trackEndPolicy)
            val song = richSong(id = "tr_1", durationMs = 120_000L)
            val albumCtx = ScrobbleSourceContext(ScrobbleSourceType.ALBUM, "alb_1", "Discovery")

            // Round 1: play 40s, pause 30s (ignored), buffer 20s (ignored), seek forward 50s (ignored), play 25s -> total effective 65s -> natural completion.
            harness.tracker.onTrackSelected(song, sourceContext = albumCtx, initialPositionMs = 0L)
            harness.tracker.onPlaybackSample(positionMs = 0L, isPlaying = true, durationMs = 120_000L, speed = 1.0f)
            runCurrent()
            assertEquals(1, harness.api.nowPlayingRequests.size)
            assertEquals(ScrobbleEventType.NOW_PLAYING, harness.api.nowPlayingRequests.single().items.single().eventType)

            harness.advance(40_000L)
            harness.tracker.onPlaybackSample(positionMs = 40_000L, isPlaying = true, durationMs = 120_000L)
            // Pause for 30s -> must NOT inflate playedDurationMs
            harness.tracker.onPlaybackSample(positionMs = 40_000L, isPlaying = false, wantsPlayback = false, durationMs = 120_000L)
            harness.advance(30_000L)
            // Buffering for 20s -> must NOT inflate playedDurationMs
            harness.tracker.onPlaybackSample(positionMs = 40_000L, isPlaying = false, wantsPlayback = true, durationMs = 120_000L)
            harness.advance(20_000L)
            // Resume at 40s, then seek forward to 90s -> jump of 50s must NOT count!
            harness.tracker.onPlaybackSample(positionMs = 40_000L, isPlaying = true, durationMs = 120_000L)
            harness.tracker.onPositionDiscontinuity(oldPositionMs = 40_000L, newPositionMs = 90_000L)
            harness.advance(25_000L)
            harness.tracker.onPlaybackSample(positionMs = 115_000L, isPlaying = true, durationMs = 120_000L)
            runCurrent()

            // Threshold (60s) crossed -> draft persisted, NO final submission yet!
            assertEquals(0, harness.repo.countPendingScrobbles(serverId))
            assertEquals(1, harness.repo.allRows().count { it.isDraft })

            // Natural completion -> settles 1 final row with exact 65_000ms effective duration.
            harness.tracker.onTrackEnded(finalPositionMs = 120_000L, endReason = ScrobbleEndReason.COMPLETED)
            runCurrent()
            assertEquals(1, harness.repo.countPendingScrobbles(serverId))
            assertEquals(0, harness.repo.allRows().count { it.isDraft })

            harness.drain()
            val round1 = harness.api.submittedItems.single()
            assertEquals(65_000L, round1.playedDurationMs)
            assertEquals(120_000L, round1.durationMs)
            assertEquals(0L, round1.startPositionMs)
            assertEquals(120_000L, round1.endPositionMs)
            assertEquals(ScrobbleEndReason.COMPLETED, round1.endReason)
            assertEquals(ScrobbleEventType.ENDED, round1.eventType)
            assertEquals(ScrobbleMediaType.SONG, round1.mediaType)
            assertEquals(albumCtx, round1.sourceContext)
            val round1Start = round1.startedAtEpochMs!!

            // Round 2 (single-track repeat!): distinct startedAtEpochMs, ends via SKIPPED after 70s
            harness.advance(5_000L)
            harness.tracker.onTrackSelected(song, sourceContext = albumCtx, initialPositionMs = 0L)
            harness.tracker.onPlaybackSample(positionMs = 0L, isPlaying = true, durationMs = 120_000L)
            harness.advance(70_000L)
            harness.tracker.onTrackEnded(finalPositionMs = 70_000L, endReason = ScrobbleEndReason.SKIPPED)
            runCurrent()
            harness.drain()
            assertEquals(2, harness.api.submittedItems.size)
            val round2 = harness.api.submittedItems[1]
            assertTrue("Repeat round must have distinct startedAtEpochMs", round2.startedAtEpochMs!! > round1Start)
            assertEquals(ScrobbleEndReason.SKIPPED, round2.endReason)
            assertEquals(70_000L, round2.playedDurationMs)

            // Round 3: skipped BEFORE threshold -> 0 submissions!
            harness.advance(5_000L)
            harness.tracker.onTrackSelected(song, sourceContext = albumCtx, initialPositionMs = 0L)
            harness.tracker.onPlaybackSample(positionMs = 0L, isPlaying = true, durationMs = 120_000L)
            harness.advance(10_000L)
            harness.tracker.onTrackEnded(finalPositionMs = 10_000L, endReason = ScrobbleEndReason.SKIPPED)
            runCurrent()
            assertEquals(0, harness.repo.countPendingScrobbles(serverId))

            // Round 4, 5, 6: STOPPED, REPLACED, ERROR end reasons
            for (reason in listOf(ScrobbleEndReason.STOPPED, ScrobbleEndReason.REPLACED, ScrobbleEndReason.ERROR)) {
                harness.advance(5_000L)
                harness.tracker.onTrackSelected(song, initialPositionMs = 0L)
                harness.tracker.onPlaybackSample(positionMs = 0L, isPlaying = true, durationMs = 120_000L)
                harness.advance(65_000L)
                harness.tracker.onTrackEnded(finalPositionMs = 65_000L, endReason = reason)
                runCurrent()
            }
            harness.drain()
            assertEquals(
                listOf(
                    ScrobbleEndReason.COMPLETED,
                    ScrobbleEndReason.SKIPPED,
                    ScrobbleEndReason.STOPPED,
                    ScrobbleEndReason.REPLACED,
                    ScrobbleEndReason.ERROR,
                ),
                harness.api.submittedItems.map { it.endReason },
            )
        }

    @Test
    fun `track_end crash-safe draft survives abnormal process kill and replays once on next launch`() = runTest {
        val harness = createHarness(policy = trackEndPolicy)
        val song = richSong(id = "tr_crash", durationMs = 100_000L)

        harness.tracker.onTrackSelected(song, initialPositionMs = 0L)
        harness.tracker.onPlaybackSample(positionMs = 0L, isPlaying = true, durationMs = 100_000L)
        harness.advance(55_000L)
        harness.tracker.onPlaybackSample(positionMs = 55_000L, isPlaying = true, durationMs = 100_000L)
        runCurrent()

        // While actively playing, draft exists and activeDraftsRegistry protects it from premature promotion.
        assertEquals(1, harness.repo.allRows().size)
        assertTrue(harness.repo.allRows().single().isDraft)
        assertEquals(1, harness.activeDrafts.snapshot().size)
        harness.drain()
        assertTrue("Active draft must NOT be delivered mid-track", harness.api.submittedItems.isEmpty())

        // Simulate abnormal process kill: new OfflineSyncDelivery starts with empty activeDraftsRegistry!
        val nextLaunchDelivery = OfflineSyncDelivery(
            repository = harness.repo,
            sourceRegistry = harness.api,
            starSyncManager = harness.starSyncManager,
            diagnostics = harness.diagnostics,
            activeDraftSessionKeysProvider = { emptySet() },
            epochClockMs = { harness.epochMs },
            elapsedClockMs = { harness.elapsedMs },
        )
        assertEquals(OfflineSyncDelivery.Outcome.COMPLETE, nextLaunchDelivery.drain(listOf(serverId)))
        assertEquals(1, harness.api.submittedItems.size)
        val replayed = harness.api.submittedItems.single()
        assertEquals("tr_crash", replayed.song.id)
        assertEquals("Digital Love", replayed.song.title)
        assertEquals("""{"vendorMid":"mid_tr_crash","opaque":42}""", replayed.song.sourcePayloadJson)
        assertEquals(55_000L, replayed.playedDurationMs)
        assertTrue("Outbox must be empty after crash-draft replay", harness.repo.allRows().isEmpty())
    }

    @Test
    fun `sourceContext attribution excludes UP_NEXT_PRIORITY and marks AUTOPLAY as radio without container sourceId`() {
        val container = QueueSourceContext(
            type = QueueSourceType.PLAYLIST,
            sourceId = "pl_123",
            title = "Roadtrip Classics",
        )
        val song = richSong(id = "tr_ctx", durationMs = 180_000L)

        // Regular continuation item promoted to CURRENT still keeps originSection = CONTINUATION -> inherits playlist!
        val regularItem = PlaybackQueueItem(
            queueItemId = "q1",
            song = song,
            section = QueueSection.CURRENT,
            originalIndex = 0,
            originSection = QueueSection.CONTINUATION,
        )
        val regularCtx = ScrobblePlaybackSync.resolveScrobbleSourceContext(regularItem, container)
        assertEquals(
            ScrobbleSourceContext(ScrobbleSourceType.PLAYLIST, "pl_123", "Roadtrip Classics"),
            regularCtx,
        )

        // Priority Play-Next item promoted to CURRENT keeps originSection = UP_NEXT_PRIORITY -> MUST omit container!
        val priorityItem = PlaybackQueueItem(
            queueItemId = "q2",
            song = song,
            section = QueueSection.CURRENT,
            originalIndex = 1,
            originSection = QueueSection.UP_NEXT_PRIORITY,
        )
        assertNull(
            "Priority queue insert must never be misattributed to previous playlist",
            ScrobblePlaybackSync.resolveScrobbleSourceContext(priorityItem, container),
        )

        // Autoplay item promoted to CURRENT keeps originSection = AUTOPLAY -> RADIO with sourceId = null!
        val autoplayItem = PlaybackQueueItem(
            queueItemId = "q3",
            song = song,
            section = QueueSection.CURRENT,
            originalIndex = 2,
            originSection = QueueSection.AUTOPLAY,
        )
        assertEquals(
            ScrobbleSourceContext(ScrobbleSourceType.RADIO, sourceId = null, title = null),
            ScrobblePlaybackSync.resolveScrobbleSourceContext(autoplayItem, container),
        )
    }

    @Test
    fun `podcast progress policy lifts podcast filter and emits progress on interval, pause, switch, and ended on completion`() =
        runTest {
            val episode = Song(
                id = "ep_42",
                serverId = serverId,
                title = "Episode 42: Architecture",
                albumId = "pod_1",
                albumTitle = "Systems Podcast",
                displayArtist = "Host A",
                durationMs = 1_800_000L,
                sourcePayloadJson = """{"mediaType":"podcast_episode","__weiloxMediaType":"podcast_episode","podcastId":"pod_1"}""",
            )

            // Default policy (supportsPodcastProgress = false) skips podcasts completely.
            val defaultHarness = createHarness(policy = PluginScrobblePolicy.DEFAULT)
            assertFalse(defaultHarness.tracker.shouldTrackSong(episode))
            defaultHarness.tracker.onTrackSelected(episode)
            defaultHarness.tracker.onPlaybackSample(0L, isPlaying = true, durationMs = 1_800_000L)
            defaultHarness.advance(120_000L)
            defaultHarness.tracker.onTrackEnded(120_000L, ScrobbleEndReason.COMPLETED)
            runCurrent()
            assertEquals(0, defaultHarness.repo.countPendingScrobbles(serverId))

            // Policy with supportsPodcastProgress = true & 30s interval reports progress & completion.
            val podPolicy = PluginScrobblePolicy(
                supportsNowPlaying = false,
                submissionTiming = ScrobbleSubmissionTiming.TRACK_END,
                supportsPodcastProgress = true,
                podcastProgressIntervalSec = 30,
                requiresAuth = false,
            )
            val podHarness = createHarness(policy = podPolicy)
            assertTrue(podHarness.tracker.shouldTrackSong(episode))
            podHarness.tracker.onTrackSelected(
                episode,
                sourceContext = ScrobbleSourceContext(ScrobbleSourceType.PODCAST, "pod_1", "Systems Podcast"),
                initialPositionMs = 0L,
            )
            podHarness.tracker.onPlaybackSample(0L, isPlaying = true, durationMs = 1_800_000L, speed = 1.5f)
            runCurrent()
            assertTrue("supportsNowPlaying=false must emit 0 now_playing calls", podHarness.api.nowPlayingRequests.isEmpty())

            // Interval checkpoint at 30s
            podHarness.advance(30_000L)
            podHarness.tracker.onPlaybackSample(45_000L, isPlaying = true, durationMs = 1_800_000L, speed = 1.5f)
            runCurrent()
            podHarness.drain()
            assertEquals(1, podHarness.api.submittedItems.size)
            val progress1 = podHarness.api.submittedItems[0]
            assertEquals(ScrobbleEventType.PROGRESS, progress1.eventType)
            assertEquals(ScrobbleMediaType.PODCAST_EPISODE, progress1.mediaType)
            assertEquals(45_000L, progress1.endPositionMs)
            assertEquals(1.5f, progress1.playbackSpeed)

            // Pause triggers progress checkpoint
            podHarness.advance(10_000L)
            podHarness.tracker.onPlaybackSample(60_000L, isPlaying = true, durationMs = 1_800_000L, speed = 1.5f)
            podHarness.tracker.onPlaybackSample(60_000L, isPlaying = false, wantsPlayback = false, durationMs = 1_800_000L)
            runCurrent()
            podHarness.drain()
            assertEquals(2, podHarness.api.submittedItems.size)
            assertEquals(ScrobbleEventType.PROGRESS, podHarness.api.submittedItems[1].eventType)
            assertEquals(60_000L, podHarness.api.submittedItems[1].endPositionMs)

            // Completion emits ENDED
            podHarness.tracker.onTrackEnded(1_800_000L, ScrobbleEndReason.COMPLETED)
            runCurrent()
            podHarness.drain()
            assertEquals(3, podHarness.api.submittedItems.size)
            val completed = podHarness.api.submittedItems[2]
            assertEquals(ScrobbleEventType.ENDED, completed.eventType)
            assertEquals(ScrobbleEndReason.COMPLETED, completed.endReason)
            assertEquals(ScrobbleMediaType.PODCAST_EPISODE, completed.mediaType)
        }

    @Test
    fun `global master and per-plugin privacy toggles enforce incognito mode and delete active drafts`() = runTest {
        val settingsFlow = MutableStateFlow(PlaybackSettings())
        val harness = createHarness(policy = trackEndPolicy, settingsFlow = settingsFlow)
        val song = richSong(id = "tr_priv", durationMs = 100_000L)

        // Master toggle OFF -> 0 now_playing, 0 pending rows
        settingsFlow.value = PlaybackSettings(scrobbleHistorySyncEnabled = false)
        harness.tracker.onTrackSelected(song)
        harness.tracker.onPlaybackSample(0L, isPlaying = true, durationMs = 100_000L)
        harness.advance(60_000L)
        harness.tracker.onTrackEnded(60_000L, ScrobbleEndReason.COMPLETED)
        runCurrent()
        assertTrue(harness.api.nowPlayingRequests.isEmpty())
        assertTrue(harness.repo.allRows().isEmpty())

        // Master ON, per-server OFF -> 0 now_playing, 0 pending rows
        settingsFlow.value = PlaybackSettings(
            scrobbleHistorySyncEnabled = true,
            disabledScrobbleServerIds = setOf(serverId.value),
        )
        harness.tracker.onTrackSelected(song)
        harness.tracker.onPlaybackSample(0L, isPlaying = true, durationMs = 100_000L)
        harness.advance(60_000L)
        harness.tracker.onTrackEnded(60_000L, ScrobbleEndReason.COMPLETED)
        runCurrent()
        assertTrue(harness.api.nowPlayingRequests.isEmpty())
        assertTrue(harness.repo.allRows().isEmpty())

        // Enabled -> crosses threshold (creates draft) -> user toggles OFF mid-track -> draft deleted & 0 submissions!
        settingsFlow.value = PlaybackSettings(scrobbleHistorySyncEnabled = true)
        harness.tracker.onTrackSelected(song)
        harness.tracker.onPlaybackSample(0L, isPlaying = true, durationMs = 100_000L)
        harness.advance(55_000L)
        harness.tracker.onPlaybackSample(55_000L, isPlaying = true, durationMs = 100_000L)
        runCurrent()
        assertEquals(1, harness.repo.allRows().size)

        settingsFlow.value = PlaybackSettings(scrobbleHistorySyncEnabled = false)
        harness.tracker.onTrackEnded(80_000L, ScrobbleEndReason.COMPLETED)
        runCurrent()
        assertTrue("Draft must be purged when privacy toggle is switched OFF mid-track", harness.repo.allRows().isEmpty())
    }

    @Test
    fun `offline delivery honors maxBatchSize, minRequestIntervalMs, auth and rate-limit cooldown without retry burn, and queue cap plus TTL`() =
        runTest {
            val batchPolicy = PluginScrobblePolicy(
                maxBatchSize = 2,
                requiresAuth = true,
            )
            val pacingPolicy = PluginRequestPolicy(minRequestIntervalMs = 250L)
            val delays = mutableListOf<Long>()
            var authenticated = false
            var authRevision = 1L
            val harness = createHarness(
                policy = batchPolicy,
                requestPolicy = pacingPolicy,
                isAuthenticated = { authenticated },
                authRevisionProvider = { authRevision },
                delayFn = { ms -> delays += ms; },
                maxPendingPerServer = 4,
                pendingTtlMs = 3_600_000L,
            )

            // 1. requiresAuth = true while logged out -> skips queueing via ScrobbleReporter!
            val song0 = richSong("tr_unauth", 120_000L)
            harness.reporter.submitEvent(
                ScrobbleSubmissionEvent(song = song0, playedAtEpochMs = harness.epochMs, eventType = ScrobbleEventType.THRESHOLD),
            )
            assertTrue(harness.repo.allRows().isEmpty())

            // Seed 5 rows directly (including 1 expired beyond TTL and 5 exceeding cap 4)
            harness.repo.enqueueScrobble(
                PendingScrobbleRecord(
                    serverId = serverId,
                    songId = "tr_expired",
                    playedAtEpochMs = harness.epochMs - 4_000_000L,
                    retryCount = 0,
                ),
            )
            for (i in 1..5) {
                harness.repo.enqueueScrobble(
                    PendingScrobbleRecord(
                        serverId = serverId,
                        songId = "tr_$i",
                        playedAtEpochMs = harness.epochMs + i * 1_000L,
                        retryCount = 0,
                        songSnapshotJson = com.amplayer.navidrome.core.source.ScrobbleSongSnapshotCodec.encodeSongSnapshot(
                            richSong("tr_$i", 180_000L),
                        ),
                    ),
                )
            }

            // Logged out -> drain skips network without burning retryCount and marks diagnostics pausedForAuth.
            assertEquals(OfflineSyncDelivery.Outcome.COMPLETE, harness.drain())
            assertEquals(0, harness.api.batchCalls.size)
            assertTrue(harness.diagnostics.snapshotFor(serverId).isPausedForAuth)
            // TTL + cap pruned down to latest 4 rows (`tr_2..tr_5`).
            assertEquals(listOf("tr_2", "tr_3", "tr_4", "tr_5"), harness.repo.getPendingScrobbles(serverId).map { it.songId })
            assertTrue(harness.repo.getPendingScrobbles(serverId).all { it.retryCount == 0 })

            // 2. Log in -> hit RATE_LIMITED with unknownRecovery -> cools down for 15 min WITHOUT incrementing retryCount!
            authenticated = true
            authRevision++
            harness.api.failWith = PluginSourceException(
                code = PluginErrorCode.RATE_LIMITED,
                message = "Too many requests",
                httpStatus = 429,
                unknownRecovery = true,
            )
            assertEquals(OfflineSyncDelivery.Outcome.RETRY, harness.drain())
            assertEquals(1, harness.api.batchCalls.size)
            assertTrue(harness.diagnostics.snapshotFor(serverId).isCoolingDown)
            assertEquals(PluginErrorCode.RATE_LIMITED.name, harness.diagnostics.snapshotFor(serverId).lastFailureCode)
            assertTrue("RATE_LIMITED must NEVER burn retryCount", harness.repo.getPendingScrobbles(serverId).all { it.retryCount == 0 })

            // Repeated drains during cooldown must NOT issue any network calls (no hot loop).
            repeat(5) { assertEquals(OfflineSyncDelivery.Outcome.RETRY, harness.drain()) }
            assertEquals(1, harness.api.batchCalls.size)

            // 3. Advance past 15-min cooldown -> hit AUTH_EXPIRED -> pauses without burning retryCount!
            harness.advance(SyncRequestBudget.UNKNOWN_RECOVERY_COOLDOWN_MS + 1_000L)
            harness.api.failWith = PluginSourceException(
                code = PluginErrorCode.AUTH_EXPIRED,
                message = "Session expired",
                httpStatus = 401,
            )
            assertEquals(OfflineSyncDelivery.Outcome.RETRY, harness.drain())
            assertEquals(2, harness.api.batchCalls.size)
            assertTrue(harness.diagnostics.snapshotFor(serverId).isPausedForAuth)
            assertEquals(PluginErrorCode.AUTH_EXPIRED.name, harness.diagnostics.snapshotFor(serverId).lastFailureCode)
            assertTrue("AUTH_EXPIRED must NEVER burn retryCount", harness.repo.getPendingScrobbles(serverId).all { it.retryCount == 0 })

            // 4. User re-authenticates (authRevision increments) -> resumes IMMEDIATELY without waiting 60s!
            harness.api.failWith = null
            authRevision++
            assertEquals(OfflineSyncDelivery.Outcome.COMPLETE, harness.drain())
            // 4 items with maxBatchSize=2 -> 2 batches of size 2, paced by minRequestIntervalMs=250ms
            // (once after the immediate re-auth retry and once between consecutive batches)!
            assertEquals(listOf(2, 2), harness.api.deliveredBatchSizes)
            assertEquals(listOf(250L, 250L), delays)
            assertTrue(harness.repo.allRows().isEmpty())
            assertFalse(harness.diagnostics.snapshotFor(serverId).isPausedForAuth)
            assertFalse(harness.diagnostics.snapshotFor(serverId).isCoolingDown)
            assertNull(harness.diagnostics.snapshotFor(serverId).lastFailureCode)
            // Full Song metadata + sourcePayloadJson preserved across offline replay!
            val firstReplayed = harness.api.submittedItems.first()
            assertEquals("tr_2", firstReplayed.song.id)
            assertEquals("Digital Love", firstReplayed.song.title)
            assertEquals("""{"vendorMid":"mid_tr_2","opaque":42}""", firstReplayed.song.sourcePayloadJson)
        }

    @Test
    fun `scrobble returning false is never swallowed, retains row with retry backoff, recovers on true, or quarantines after retries`() =
        runTest {
            val harness = createHarness(policy = PluginScrobblePolicy(maxBatchSize = 10, requiresAuth = false))
            val song = richSong(id = "tr_false_recover", durationMs = 120_000L)
            harness.reporter.submitEvent(
                ScrobbleSubmissionEvent(
                    song = song,
                    playedAtEpochMs = harness.epochMs,
                    eventType = ScrobbleEventType.THRESHOLD,
                ),
            )
            assertEquals(1, harness.repo.countPendingScrobbles(serverId))

            // 1. Plugin returns false -> row must NOT be deleted and deliveredItemsCount stays 0.
            harness.api.returnFalsePredicate = { true }
            assertEquals(OfflineSyncDelivery.Outcome.RETRY, harness.drain())
            assertEquals(1, harness.repo.countPendingScrobbles(serverId))
            assertEquals(1, harness.repo.getPendingScrobbles(serverId).single().retryCount)
            val rejectedSnap = harness.diagnostics.snapshotFor(serverId)
            assertEquals(0L, rejectedSnap.deliveredItemsCount)
            assertEquals(ScrobbleDiagnostics.OUTCOME_RETURNED_FALSE, rejectedSnap.lastOutcome)
            assertEquals(ScrobbleDiagnostics.CODE_SCROBBLE_REJECTED_FALSE, rejectedSnap.lastFailureCode)

            // 2. After cooldown, plugin accepts (returns true) -> row delivered & cleared.
            harness.advance(120_000L)
            harness.api.returnFalsePredicate = { false }
            assertEquals(OfflineSyncDelivery.Outcome.COMPLETE, harness.drain())
            assertEquals(0, harness.repo.countPendingScrobbles(serverId))
            assertEquals(1, harness.api.submittedItems.size)
            val okSnap = harness.diagnostics.snapshotFor(serverId)
            assertEquals(1L, okSnap.deliveredItemsCount)
            assertEquals(ScrobbleDiagnostics.OUTCOME_OK, okSnap.lastOutcome)
            assertNull(okSnap.lastFailureCode)

            // 3. Persistent false across retry limit quarantines the single item instead of dropping or looping forever.
            harness.advance(5_000L)
            harness.reporter.submitEvent(
                ScrobbleSubmissionEvent(
                    song = richSong(id = "tr_false_quarantine", durationMs = 120_000L),
                    playedAtEpochMs = harness.epochMs,
                    eventType = ScrobbleEventType.THRESHOLD,
                ),
            )
            harness.api.returnFalsePredicate = { true }
            assertEquals(OfflineSyncDelivery.Outcome.RETRY, harness.drain()) // retryCount 0 -> 1
            harness.advance(120_000L)
            assertEquals(OfflineSyncDelivery.Outcome.RETRY, harness.drain()) // retryCount 1 -> 2
            harness.advance(120_000L)
            assertEquals(OfflineSyncDelivery.Outcome.COMPLETE, harness.drain()) // retryCount 2 -> quarantined
            assertEquals(0, harness.repo.countPendingScrobbles(serverId))
            val quarantinedSnap = harness.diagnostics.snapshotFor(serverId)
            assertEquals(1L, quarantinedSnap.deliveredItemsCount) // unchanged from earlier recovery
            assertEquals(1L, quarantinedSnap.quarantinedItemsCount)
            assertEquals(ScrobbleDiagnostics.OUTCOME_RETURNED_FALSE, quarantinedSnap.lastOutcome)
            assertEquals(ScrobbleDiagnostics.CODE_SCROBBLE_REJECTED_FALSE, quarantinedSnap.lastFailureCode)
        }

    @Test
    fun `multi-item batch returning false isolates bad item while delivering healthy siblings`() = runTest {
        val harness = createHarness(policy = PluginScrobblePolicy(maxBatchSize = 10, requiresAuth = false))
        for (id in listOf("good_1", "bad_item", "good_2")) {
            harness.advance(1_000L)
            harness.reporter.submitEvent(
                ScrobbleSubmissionEvent(
                    song = richSong(id = id, durationMs = 120_000L),
                    playedAtEpochMs = harness.epochMs,
                    eventType = ScrobbleEventType.THRESHOLD,
                ),
            )
        }
        harness.api.returnFalsePredicate = { req -> req.items.any { it.song.id == "bad_item" } }

        // First drain isolates batch, delivers good_1, then hits bad_item and pauses for retry.
        assertEquals(OfflineSyncDelivery.Outcome.RETRY, harness.drain())
        assertEquals(listOf("good_1"), harness.api.submittedItems.map { it.song.id })
        assertEquals(2, harness.repo.countPendingScrobbles(serverId))

        // After cooldown, good_2 (retryCount=0) is picked ahead of bad_item (retryCount=1) and delivered!
        harness.advance(120_000L)
        assertEquals(OfflineSyncDelivery.Outcome.RETRY, harness.drain())
        assertEquals(listOf("good_1", "good_2"), harness.api.submittedItems.map { it.song.id })
        assertEquals(listOf("bad_item"), harness.repo.getPendingScrobbles(serverId).map { it.songId })
        assertEquals(2L, harness.diagnostics.snapshotFor(serverId).deliveredItemsCount)
        assertEquals(ScrobbleDiagnostics.OUTCOME_RETURNED_FALSE, harness.diagnostics.snapshotFor(serverId).lastOutcome)
    }

    @Test
    fun `nowPlaying returning false is recorded as SCROBBLE_REJECTED_FALSE rather than silent success`() = runTest {
        val harness = createHarness(policy = trackEndPolicy)
        harness.api.nowPlayingReturnFalse = true
        val song = richSong(id = "tr_np_false", durationMs = 120_000L)

        harness.tracker.onTrackSelected(song)
        harness.tracker.onPlaybackSample(positionMs = 0L, isPlaying = true, durationMs = 120_000L)
        runCurrent()

        assertEquals(1, harness.api.nowPlayingRequests.size)
        val snap = harness.diagnostics.snapshotFor(serverId)
        assertEquals(ScrobbleDiagnostics.OUTCOME_RETURNED_FALSE, snap.lastOutcome)
        assertEquals(ScrobbleDiagnostics.CODE_SCROBBLE_REJECTED_FALSE, snap.lastFailureCode)
    }

    @Test
    fun `late duration resolution recalculates threshold, nextPollDelayMs, and triggers submission even on rebase sample while preserving payload and context`() =
        runTest {
            val harness = createHarness(policy = PluginScrobblePolicy.DEFAULT)
            val song = richSong(id = "tr_late_dur", durationMs = 0L)
            val ctx = ScrobbleSourceContext(ScrobbleSourceType.PLAYLIST, "pl_99", "Late Duration Mix")

            harness.tracker.onTrackSelected(song, sourceContext = ctx, initialPositionMs = 0L)
            harness.tracker.onPlaybackSample(positionMs = 0L, isPlaying = true, durationMs = 0L)
            runCurrent()

            // Unknown duration -> fallback threshold 240_000ms.
            val initialSnap = harness.tracker.activeSessionSnapshot()
            assertTrue(initialSnap.hasActiveSession)
            assertEquals(serverId, initialSnap.serverId)
            assertEquals(240_000L, initialSnap.thresholdMs)
            assertFalse(initialSnap.submissionTriggered)
            assertEquals("threshold", initialSnap.submissionTiming)
            assertEquals(240_000L, harness.tracker.nextPollDelayMs(song, resolvedDurationMs = 0L, minPollIntervalMs = 250L))

            // Listen 65s with duration still unknown -> not submitted yet.
            harness.advance(65_000L)
            harness.tracker.onPlaybackSample(positionMs = 65_000L, isPlaying = true, durationMs = 0L)
            assertFalse(harness.tracker.hasSubmittedCurrentTrack)
            assertEquals(175_000L, harness.tracker.nextPollDelayMs(song, resolvedDurationMs = 0L, minPollIntervalMs = 250L))

            // Duration resolves late to 120s (threshold drops to 60s) during a rebase sample -> triggers immediately!
            harness.tracker.onPlaybackSample(
                positionMs = 65_000L,
                isPlaying = false,
                wantsPlayback = true,
                durationMs = 120_000L,
                rebasePosition = true,
            )
            runCurrent()
            assertTrue(harness.tracker.hasSubmittedCurrentTrack)
            val postSnap = harness.tracker.activeSessionSnapshot()
            assertEquals(65_000L, postSnap.accumulatedListenMs)
            assertEquals(60_000L, postSnap.thresholdMs)
            assertTrue(postSnap.submissionTriggered)
            assertNull(harness.tracker.nextPollDelayMs(song, resolvedDurationMs = 120_000L, minPollIntervalMs = 250L))

            harness.drain()
            val submitted = harness.api.submittedItems.single()
            assertEquals(120_000L, submitted.durationMs)
            assertEquals(120_000L, submitted.song.durationMs)
            assertEquals("""{"vendorMid":"mid_tr_late_dur","opaque":42}""", submitted.song.sourcePayloadJson)
            assertEquals(ctx, submitted.sourceContext)

            harness.tracker.onTrackEnded(finalPositionMs = 65_000L, endReason = ScrobbleEndReason.STOPPED)
            assertFalse(harness.tracker.activeSessionSnapshot().hasActiveSession)
        }

    @Test
    fun `track_end serializes draft upsert before final submission and protects active draft from concurrent drain duplication`() =
        runTest {
            val draftEntered = CompletableDeferred<Unit>()
            val releaseDraft = CompletableDeferred<Unit>()
            val harness = createHarness(
                policy = trackEndPolicy,
                onUpsertDraftHook = {
                    draftEntered.complete(Unit)
                    releaseDraft.await()
                },
                deliverOnlinePageOnSubmit = true,
            )
            val song = richSong(id = "tr_fifo", durationMs = 120_000L)
            harness.tracker.onTrackSelected(song, initialPositionMs = 0L)
            harness.tracker.onPlaybackSample(positionMs = 0L, isPlaying = true, durationMs = 120_000L)
            harness.advance(65_000L)
            // Crosses threshold -> starts upsertDraft which suspends on releaseDraft.
            harness.tracker.onPlaybackSample(positionMs = 65_000L, isPlaying = true, durationMs = 120_000L)
            runCurrent()
            draftEntered.await()

            // Track ends immediately while upsertDraft is still suspended!
            harness.advance(5_000L)
            harness.tracker.onTrackEnded(finalPositionMs = 70_000L, endReason = ScrobbleEndReason.COMPLETED)
            runCurrent()

            // A concurrent drain() during in-flight settlement MUST NOT promote the draft or emit a duplicate!
            assertEquals(OfflineSyncDelivery.Outcome.COMPLETE, harness.drain())
            assertTrue("Concurrent drain must not deliver in-flight draft", harness.api.submittedItems.isEmpty())

            // Release the suspended draft write -> FIFO queue finishes upsertDraft, then promotes via submitEvent + sendOnlinePage!
            releaseDraft.complete(Unit)
            runCurrent()

            assertEquals(1, harness.api.submittedItems.size)
            val delivered = harness.api.submittedItems.single()
            assertEquals(70_000L, delivered.playedDurationMs)
            assertEquals(ScrobbleEndReason.COMPLETED, delivered.endReason)
            assertTrue("No orphaned drafts or pending rows may remain", harness.repo.allRows().isEmpty())
            assertTrue("Active draft key must be released after settlement", harness.activeDrafts.snapshot().isEmpty())
        }

    @Test
    fun `multi-threaded rapid track_end draft and submit bursts remain strictly serialized without concurrent drain overlap`() =
        runTest {
            val activeOps = AtomicInteger(0)
            val maxConcurrentOps = AtomicInteger(0)
            val recordedOrder = Collections.synchronizedList(mutableListOf<String>())
            val totalRounds = 40
            val allDone = CompletableDeferred<Unit>()
            val completedRounds = AtomicInteger(0)

            val sink = object : ScrobbleSubmissionSink {
                override suspend fun submit(serverId: ServerId, songId: String, playedAtEpochMs: Long) = Unit

                override suspend fun upsertDraft(event: ScrobbleSubmissionEvent) {
                    val concurrent = activeOps.incrementAndGet()
                    maxConcurrentOps.accumulateAndGet(concurrent, ::maxOf)
                    try {
                        recordedOrder += "draft:${event.song.id}"
                        yield()
                    } finally {
                        activeOps.decrementAndGet()
                    }
                }

                override suspend fun submitEvent(event: ScrobbleSubmissionEvent) {
                    val concurrent = activeOps.incrementAndGet()
                    maxConcurrentOps.accumulateAndGet(concurrent, ::maxOf)
                    try {
                        recordedOrder += "submit:${event.song.id}"
                        yield()
                        if (completedRounds.incrementAndGet() == totalRounds) {
                            allDone.complete(Unit)
                        }
                    } finally {
                        activeOps.decrementAndGet()
                    }
                }
            }

            var epochMs = 1_760_000_000_000L
            var elapsedMs = 10_000L
            val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val tracker = ScrobbleTracker(
                    sourceRegistry = RecordingPolicyScrobbleRegistry(trackEndPolicy, PluginRequestPolicy.DEFAULT),
                    submissionSink = sink,
                    canSendNowPlaying = flowOf(false),
                    epochClockMs = { epochMs },
                    elapsedClockMs = { elapsedMs },
                    scope = ioScope,
                )

                val expectedOrder = mutableListOf<String>()
                for (i in 0 until totalRounds) {
                    val song = richSong(id = "r_$i", durationMs = 120_000L)
                    tracker.onTrackSelected(song, initialPositionMs = 0L)
                    tracker.onPlaybackSample(positionMs = 0L, isPlaying = true, durationMs = 120_000L)
                    epochMs += 65_000L
                    elapsedMs += 65_000L
                    tracker.onPlaybackSample(positionMs = 65_000L, isPlaying = true, durationMs = 120_000L)
                    epochMs += 5_000L
                    elapsedMs += 5_000L
                    tracker.onTrackEnded(finalPositionMs = 70_000L, endReason = ScrobbleEndReason.COMPLETED)
                    expectedOrder += "draft:r_$i"
                    expectedOrder += "submit:r_$i"
                    // Allow intermittent drain job completion/restart boundaries between bursts.
                    if (i % 5 == 0) delay(1L)
                }

                allDone.await()
                assertEquals("Drain jobs must never overlap", 1, maxConcurrentOps.get())
                assertEquals(expectedOrder, recordedOrder.toList())
            } finally {
                ioScope.cancel()
            }
        }

    private fun richSong(id: String, durationMs: Long): Song = Song(
        id = id,
        serverId = serverId,
        title = "Digital Love",
        albumId = "alb_1",
        albumTitle = "Discovery",
        displayArtist = "Daft Punk",
        artistId = "art_1",
        durationMs = durationMs,
        sourcePayloadJson = """{"vendorMid":"mid_$id","opaque":42}""",
    )

    private fun TestScope.createHarness(
        policy: PluginScrobblePolicy,
        requestPolicy: PluginRequestPolicy = PluginRequestPolicy.DEFAULT,
        settingsFlow: MutableStateFlow<PlaybackSettings> = MutableStateFlow(PlaybackSettings()),
        isAuthenticated: (ServerId) -> Boolean = { true },
        authRevisionProvider: () -> Long = { 0L },
        delayFn: suspend (Long) -> Unit = {},
        maxPendingPerServer: Int = SyncMutationRepository.DEFAULT_MAX_PENDING_SCROBBLES_PER_SERVER,
        pendingTtlMs: Long = SyncMutationRepository.DEFAULT_PENDING_SCROBBLE_TTL_MS,
        onUpsertDraftHook: (suspend () -> Unit)? = null,
        deliverOnlinePageOnSubmit: Boolean = false,
    ): Harness {
        var epochMs = 1_760_000_000_000L
        var elapsedMs = 10_000L
        val repo = FullInMemorySyncMutationRepository()
        val api = RecordingPolicyScrobbleRegistry(policy, requestPolicy)
        val diagnostics = ScrobbleDiagnostics(epochClockMs = { epochMs })
        val activeDrafts = ScrobbleActiveDraftsRegistry()
        val budget = SyncRequestBudget(clockMs = { elapsedMs })
        val starManager = StarSyncManager(
            persistenceRepository = NoOpPersistenceRepo(),
            syncMutationRepository = repo,
            libraryRepository = NoOpLibraryRepo(),
            sourceRegistry = api,
            syncScheduler = {},
        ).apply { deliveryBudget = budget }
        val delivery = OfflineSyncDelivery(
            repository = repo,
            sourceRegistry = api,
            starSyncManager = starManager,
            diagnostics = diagnostics,
            isHistorySyncEnabled = { id -> settingsFlow.value.isScrobbleSyncEnabledFor(id) },
            isAuthenticated = isAuthenticated,
            authRevisionProvider = authRevisionProvider,
            activeDraftSessionKeysProvider = activeDrafts::snapshot,
            epochClockMs = { epochMs },
            elapsedClockMs = { elapsedMs },
            delayFn = delayFn,
            maxPendingPerServer = maxPendingPerServer,
            pendingTtlMs = pendingTtlMs,
        )
        val reporter = ScrobbleReporter(
            repository = repo,
            scheduler = {},
            diagnostics = diagnostics,
            supportsScrobble = { true },
            isHistorySyncEnabled = { id -> settingsFlow.value.isScrobbleSyncEnabledFor(id) },
            scrobblePolicyFor = { policy },
            isAuthenticated = isAuthenticated,
            epochClockMs = { epochMs },
            maxPendingPerServer = maxPendingPerServer,
            pendingTtlMs = pendingTtlMs,
            deliverOnlinePage = { srv ->
                if (deliverOnlinePageOnSubmit) {
                    delivery.sendOnlinePage(srv) { true }
                }
            },
        )
        val sink: ScrobbleSubmissionSink = if (onUpsertDraftHook == null) {
            reporter
        } else {
            object : ScrobbleSubmissionSink {
                override suspend fun submit(serverId: ServerId, songId: String, playedAtEpochMs: Long) =
                    reporter.submit(serverId, songId, playedAtEpochMs)

                override suspend fun submitEvent(event: ScrobbleSubmissionEvent) =
                    reporter.submitEvent(event)

                override suspend fun upsertDraft(event: ScrobbleSubmissionEvent) {
                    onUpsertDraftHook()
                    reporter.upsertDraft(event)
                }

                override suspend fun deleteDraft(serverId: ServerId, sessionKey: String) =
                    reporter.deleteDraft(serverId, sessionKey)
            }
        }
        val tracker = ScrobbleTracker(
            sourceRegistry = api,
            submissionSink = sink,
            canSendNowPlaying = flowOf(true),
            epochClockMs = { epochMs },
            elapsedClockMs = { elapsedMs },
            scope = backgroundScope,
            reportNowPlayingForServer = { srv, err -> diagnostics.nowPlaying(err, srv) },
            isHistorySyncEnabled = { id -> settingsFlow.value.isScrobbleSyncEnabledFor(id) },
            isAuthenticated = isAuthenticated,
            activeDraftsRegistry = activeDrafts,
        )
        return Harness(
            repo = repo,
            api = api,
            diagnostics = diagnostics,
            activeDrafts = activeDrafts,
            starSyncManager = starManager,
            delivery = delivery,
            reporter = reporter,
            tracker = tracker,
            getEpoch = { epochMs },
            getElapsed = { elapsedMs },
            advanceFn = { delta ->
                epochMs += delta
                elapsedMs += delta
            },
        )
    }

    private class Harness(
        val repo: FullInMemorySyncMutationRepository,
        val api: RecordingPolicyScrobbleRegistry,
        val diagnostics: ScrobbleDiagnostics,
        val activeDrafts: ScrobbleActiveDraftsRegistry,
        val starSyncManager: StarSyncManager,
        val delivery: OfflineSyncDelivery,
        val reporter: ScrobbleReporter,
        val tracker: ScrobbleTracker,
        private val getEpoch: () -> Long,
        private val getElapsed: () -> Long,
        private val advanceFn: (Long) -> Unit,
    ) {
        val epochMs: Long get() = getEpoch()
        val elapsedMs: Long get() = getElapsed()
        fun advance(deltaMs: Long) = advanceFn(deltaMs)
        suspend fun drain(): OfflineSyncDelivery.Outcome = delivery.drain(listOf(ServerId.forPlugin("demo.streaming@main")))
    }

    private class RecordingPolicyScrobbleRegistry(
        private val policy: PluginScrobblePolicy,
        private val requestPolicy: PluginRequestPolicy,
    ) : SourceRegistry {
        override val sources: StateFlow<ImmutableList<MusicSource>> = MutableStateFlow(persistentListOf())
        override fun getSource(serverId: ServerId): MusicSource? = null
        override fun onActiveSourceSwitched(nextServerId: ServerId?) = Unit

        val nowPlayingRequests = mutableListOf<PluginScrobbleRequest>()
        val batchCalls = mutableListOf<PluginScrobbleRequest>()
        val deliveredBatchSizes = mutableListOf<Int>()
        val submittedItems = mutableListOf<PluginScrobbleItem>()
        var failWith: Exception? = null
        var returnFalsePredicate: (PluginScrobbleRequest) -> Boolean = { false }
        var nowPlayingReturnFalse: Boolean = false

        override fun capabilitiesFor(serverId: ServerId): SourceCapabilities =
            SourceCapabilities.PLUGIN_DEFAULT.copy(supportsScrobble = true)

        override fun scrobblePolicyFor(serverId: ServerId): PluginScrobblePolicy = policy

        override fun requestPolicyFor(serverId: ServerId): PluginRequestPolicy = requestPolicy

        override suspend fun scrobble(serverId: ServerId, request: PluginScrobbleRequest): Result<Boolean> {
            if (!request.submission) {
                nowPlayingRequests += request
                return Result.success(!nowPlayingReturnFalse)
            }
            batchCalls += request
            failWith?.let { return Result.failure(it) }
            if (returnFalsePredicate(request)) {
                return Result.success(false)
            }
            deliveredBatchSizes += request.items.size
            submittedItems += request.items
            return Result.success(true)
        }
    }

    private class FullInMemorySyncMutationRepository : SyncMutationRepository {
        private val rows = mutableListOf<PendingScrobbleRecord>()
        private var nextId = 1L

        fun allRows(): List<PendingScrobbleRecord> = rows.toList()

        override suspend fun enqueueScrobble(serverId: ServerId, songId: String, playedAtEpochMs: Long): Long =
            enqueueScrobble(PendingScrobbleRecord(serverId = serverId, songId = songId, playedAtEpochMs = playedAtEpochMs, retryCount = 0))

        override suspend fun enqueueScrobble(record: PendingScrobbleRecord): Long {
            val key = record.sessionKey?.takeIf { it.isNotBlank() }
            if (key != null) {
                val idx = rows.indexOfFirst { it.serverId == record.serverId && it.sessionKey == key }
                if (idx >= 0) {
                    val existing = rows[idx]
                    if (!existing.isDraft && record.isDraft) return existing.id
                    if (!existing.isDraft && !record.isDraft && record.eventType != "progress") return existing.id
                    rows[idx] = record.copy(id = existing.id, retryCount = existing.retryCount.coerceAtLeast(0))
                    return existing.id
                }
            } else {
                rows.firstOrNull {
                    it.serverId == record.serverId && it.songId == record.songId && it.playedAtEpochMs == record.playedAtEpochMs
                }?.let { return it.id }
            }
            val id = nextId++
            rows += record.copy(id = id)
            return id
        }

        override suspend fun deleteScrobbleDraft(serverId: ServerId, sessionKey: String) {
            rows.removeAll { it.serverId == serverId && it.sessionKey == sessionKey && it.isDraft }
        }

        override suspend fun promoteOrphanScrobbleDrafts(activeSessionKeys: Set<String>): Int {
            var count = 0
            rows.replaceAll { r ->
                if (r.isDraft && (r.sessionKey == null || r.sessionKey !in activeSessionKeys)) {
                    count++
                    r.copy(isDraft = false)
                } else {
                    r
                }
            }
            return count
        }

        override suspend fun pruneScrobbles(serverId: ServerId, maxEntries: Int, minTimestampEpochMs: Long): Int {
            var removed = 0
            val expired = rows.filter { it.serverId == serverId && !it.isDraft && it.playedAtEpochMs < minTimestampEpochMs }
            removed += expired.size
            rows.removeAll(expired.toSet())
            val keepIds = rows
                .filter { it.serverId == serverId && !it.isDraft }
                .sortedWith(compareByDescending<PendingScrobbleRecord> { it.playedAtEpochMs }.thenByDescending { it.id })
                .take(maxEntries.coerceAtLeast(1))
                .map { it.id }
                .toSet()
            val excess = rows.filter { it.serverId == serverId && !it.isDraft && it.id !in keepIds }
            removed += excess.size
            rows.removeAll(excess.toSet())
            return removed
        }

        override suspend fun getPendingScrobbles(serverId: ServerId, limit: Int): ImmutableList<PendingScrobbleRecord> =
            rows.filter { it.serverId == serverId && it.retryCount >= 0 && !it.isDraft }
                .sortedWith(compareBy({ it.retryCount }, { it.playedAtEpochMs }, { it.id }))
                .take(limit)
                .toImmutableList()

        override suspend fun countPendingScrobbles(serverId: ServerId): Int =
            rows.count { it.serverId == serverId && it.retryCount >= 0 && !it.isDraft }

        override suspend fun deleteScrobbles(ids: List<Long>) {
            val idSet = ids.toSet()
            rows.removeAll { it.id in idSet }
        }

        override suspend fun incrementScrobbleRetry(ids: List<Long>) {
            val idSet = ids.toSet()
            rows.replaceAll { if (it.id in idSet) it.copy(retryCount = it.retryCount + 1) else it }
        }

        override suspend fun quarantineScrobble(id: Long) {
            rows.replaceAll { if (it.id == id) it.copy(retryCount = -1) else it }
        }

        override suspend fun recordScrobblePlayLocal(serverId: ServerId, songId: String, playedAtEpochMs: Long) = Unit
        override suspend fun enqueueStarMutation(serverId: ServerId, targetType: StarTargetType, targetId: String, isStarred: Boolean, createdAtEpochMs: Long): Long = 0L
        override suspend fun enqueueStarMutation(serverId: ServerId, targetType: StarTargetType, targetId: String, isStarred: Boolean, createdAtEpochMs: Long, inFlightId: Long?): Long = 0L
        override suspend fun compactStarMutations(serverId: ServerId) = Unit
        override suspend fun quarantineStarMutation(id: Long) = Unit
        override suspend fun countPendingSyncMutations(serverId: ServerId): Int = countPendingScrobbles(serverId)
        override suspend fun getPendingStarMutations(serverId: ServerId, limit: Int): ImmutableList<PendingStarMutation> = emptyList<PendingStarMutation>().toImmutableList()
        override suspend fun deleteStarMutations(ids: List<Long>) = Unit
        override suspend fun setAlbumStarredLocal(serverId: ServerId, albumId: String, isStarred: Boolean, starredAtEpochMs: Long?) = Unit
        override suspend fun setArtistStarredLocal(serverId: ServerId, artistId: String, isStarred: Boolean, starredAtEpochMs: Long?) = Unit
        override fun observeAllLyricsOffsets(serverId: ServerId): Flow<Map<String, Long>> = flowOf(emptyMap())
        override suspend fun restoreLyricsOffsets(serverId: ServerId, offsetsBySongId: Map<String, Long>) = Unit
    }

    private class NoOpPersistenceRepo : PlaybackPersistenceRepository {
        override suspend fun saveQueueSnapshot(serverId: ServerId, snapshot: PlaybackQueueSnapshot) = Unit
        override suspend fun updatePlaybackPosition(serverId: ServerId, currentIndex: Int, positionMs: Long) = Unit
        override suspend fun loadQueueSnapshot(serverId: ServerId): PlaybackQueueSnapshot? = null
        override suspend fun recordPlayHistory(song: Song, playedAtEpochMs: Long, durationPlayedMs: Long) = Unit
        override fun observeRecentHistory(serverId: ServerId, limit: Int): Flow<ImmutableList<Song>> = flowOf(persistentListOf())
        override suspend fun setSongStarredLocal(serverId: ServerId, songId: String, isStarred: Boolean, starredAtEpochMs: Long?) = Unit
    }

    private class NoOpLibraryRepo : LibraryRepository {
        override fun pagedAlbums(serverId: ServerId, type: AlbumListType, genre: String?, musicFolderId: String?): Flow<PagingData<Album>> = emptyFlow()
        override fun pagedAlbumsByReleaseYear(serverId: ServerId, descending: Boolean, musicFolderId: String?): Flow<PagingData<Album>> = emptyFlow()
        override fun observeAlbumDetail(serverId: ServerId, albumId: String): Flow<AlbumWithSongs?> = flowOf(null)
        override suspend fun refreshAlbumDetail(serverId: ServerId, albumId: String): Result<AlbumWithSongs> = Result.failure(UnsupportedOperationException())
        override fun observeArtists(serverId: ServerId): Flow<ImmutableList<Artist>> = flowOf(persistentListOf())
        override suspend fun refreshArtists(serverId: ServerId, musicFolderId: String?): Result<Unit> = Result.success(Unit)
        override fun observeArtistDetail(serverId: ServerId, artistId: String): Flow<ArtistWithAlbums?> = flowOf(null)
        override suspend fun refreshArtistDetail(serverId: ServerId, artistId: String): Result<ArtistWithAlbums> = Result.failure(UnsupportedOperationException())
        override fun observePlaylists(serverId: ServerId): Flow<ImmutableList<Playlist>> = flowOf(persistentListOf())
        override suspend fun refreshPlaylists(serverId: ServerId): Result<Unit> = Result.success(Unit)
        override fun observePlaylistDetail(serverId: ServerId, playlistId: String): Flow<PlaylistWithSongs?> = flowOf(null)
        override suspend fun refreshPlaylistDetail(serverId: ServerId, playlistId: String): Result<PlaylistWithSongs> = Result.failure(UnsupportedOperationException())
        override fun observeGenres(serverId: ServerId): Flow<ImmutableList<Genre>> = flowOf(persistentListOf())
        override suspend fun refreshGenres(serverId: ServerId): Result<Unit> = Result.success(Unit)
        override fun observeStarred(serverId: ServerId): Flow<StarredItems> = flowOf(StarredItems())
        override suspend fun reconcileStarred(serverId: ServerId, musicFolderId: String?, afterQueueDrain: Boolean): Result<Unit> = Result.success(Unit)
        override suspend fun refreshStarred(serverId: ServerId, musicFolderId: String?): Result<Unit> = Result.success(Unit)
        override fun observeMusicFolders(serverId: ServerId): Flow<ImmutableList<MusicFolder>> = flowOf(persistentListOf())
        override suspend fun refreshMusicFolders(serverId: ServerId): Result<Unit> = Result.success(Unit)
        override fun search(serverId: ServerId, queryFlow: Flow<String>, offlineOnly: Boolean, musicFolderId: String?): Flow<SearchUiResult> = emptyFlow()
        override suspend fun clearServerData(serverId: ServerId) = Unit
        override suspend fun replaceLocalFolderLibrary(
            serverId: ServerId,
            songs: List<Song>,
            albums: List<Album>,
            artists: List<Artist>,
            genres: List<Genre>,
            playlists: List<PlaylistWithSongs>,
        ) = Unit
        override suspend fun loadLocalAlbums(serverId: ServerId, listType: AlbumListType, limit: Int): ImmutableList<Album> = persistentListOf()
    }
}
