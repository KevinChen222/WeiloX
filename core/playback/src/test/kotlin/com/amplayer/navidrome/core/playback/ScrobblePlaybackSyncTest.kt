package com.amplayer.navidrome.core.playback

import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import com.amplayer.navidrome.core.model.PlaybackQueueItem
import com.amplayer.navidrome.core.model.PlaybackQueueSnapshot
import com.amplayer.navidrome.core.model.QueueSection
import com.amplayer.navidrome.core.model.QueueSourceContext
import com.amplayer.navidrome.core.model.QueueSourceType
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.sync.MapSourceRegistry
import com.amplayer.navidrome.core.playback.sync.ScrobbleSubmissionEvent
import com.amplayer.navidrome.core.playback.sync.ScrobbleSubmissionSink
import com.amplayer.navidrome.core.playback.sync.ScrobbleTracker
import com.amplayer.navidrome.core.playback.sync.StubMusicSource
import com.amplayer.navidrome.core.source.PluginScrobblePolicy
import com.amplayer.navidrome.core.source.ScrobbleEndReason
import com.amplayer.navidrome.core.source.ScrobbleSubmissionTiming
import com.amplayer.navidrome.core.source.SourceCapabilities
import java.lang.reflect.Proxy
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ScrobblePlaybackSyncTest {

    private val serverId = ServerId.forPlugin("demo.streaming@main")

    @Test
    fun `single-track repeat discontinuity settles completed round with exact end position and starts fresh round`() =
        runTest {
            val policy = PluginScrobblePolicy(
                supportsNowPlaying = false,
                submissionTiming = ScrobbleSubmissionTiming.TRACK_END,
                minListenSeconds = 30,
                minListenRatio = 0.5,
            )
            val song = song("s1", durationMs = 120_000L)
            val snapshot = singleItemSnapshot("q1", song)
            val events = mutableListOf<ScrobbleSubmissionEvent>()
            var epochMs = 1_760_000_000_000L
            var elapsedMs = 1_000L
            val tracker = createTracker(
                policy = policy,
                events = events,
                epochClockMs = { epochMs },
                elapsedClockMs = { elapsedMs },
                scope = backgroundScope,
            )
            val playerState = FakePlayerState(
                mediaId = "q1",
                positionMs = 0L,
                durationMs = 120_000L,
                isPlaying = true,
                playWhenReady = true,
                playbackState = Player.STATE_READY,
            )
            val sync = ScrobblePlaybackSync(
                scrobbleTracker = tracker,
                currentQueueSnapshotProvider = { snapshot },
                resolveDurationMs = { exo, s -> exo.duration.takeIf { it > 0L } ?: s.durationMs },
            )

            sync.syncPlayback(playerState.player)
            epochMs += 65_000L
            elapsedMs += 65_000L
            playerState.positionMs = 65_000L
            sync.onProgressTick(playerState.player, isInternalMutation = false, song = song, minPollIntervalMs = 250L)

            epochMs += 55_000L
            elapsedMs += 55_000L
            // ExoPlayer fires AUTO_TRANSITION discontinuity with identical mediaId on repeat wrap.
            val oldPos = positionInfo(mediaId = "q1", positionMs = 120_000L)
            val newPos = positionInfo(mediaId = "q1", positionMs = 0L)
            sync.onPositionDiscontinuity(oldPos, newPos, Player.DISCONTINUITY_REASON_AUTO_TRANSITION)
            // Subsequent onRepeatTransition must be an idempotent no-op.
            sync.onRepeatTransition()
            runCurrent()

            assertEquals(1, events.size)
            assertEquals(120_000L, events.single().playedDurationMs)
            assertEquals(120_000L, events.single().endPositionMs)
            assertEquals(ScrobbleEndReason.COMPLETED, events.single().endReason)

            // Next sync starts Round 2 cleanly at 0ms.
            playerState.positionMs = 0L
            sync.syncPlayback(playerState.player)
            assertTrue(tracker.hasActiveSessionFor(song))
            assertEquals(0L, tracker.currentAccumulatedListenMs)
        }

    @Test
    fun `mid-track privacy opt-in and late duration resolution recover tracking on progress ticks`() = runTest {
        val song = song("s_late", durationMs = 0L)
        val snapshot = singleItemSnapshot("q_late", song)
        val events = mutableListOf<ScrobbleSubmissionEvent>()
        var syncEnabled = false
        var epochMs = 1_760_000_000_000L
        var elapsedMs = 1_000L
        val tracker = createTracker(
            policy = PluginScrobblePolicy.DEFAULT.copy(supportsNowPlaying = false),
            events = events,
            epochClockMs = { epochMs },
            elapsedClockMs = { elapsedMs },
            isHistorySyncEnabled = { syncEnabled },
            scope = backgroundScope,
        )
        val playerState = FakePlayerState(
            mediaId = "q_late",
            positionMs = 0L,
            durationMs = 0L,
            isPlaying = true,
            playWhenReady = true,
            playbackState = Player.STATE_READY,
        )
        val sync = ScrobblePlaybackSync(
            scrobbleTracker = tracker,
            currentQueueSnapshotProvider = { snapshot },
            resolveDurationMs = { exo, s -> exo.duration.takeIf { it > 0L } ?: s.durationMs },
        )

        // Initially disabled -> syncPlayback does not bind stale queueItemId.
        sync.syncPlayback(playerState.player)
        assertFalse(tracker.hasActiveSessionFor(song))

        // User enables scrobble sync mid-track -> next progress tick recovers alignment automatically!
        syncEnabled = true
        val initialDelay = sync.onProgressTick(
            exo = playerState.player,
            isInternalMutation = false,
            song = song,
            minPollIntervalMs = 250L,
        )
        assertTrue(tracker.hasActiveSessionFor(song))
        assertEquals(240_000L, initialDelay)

        // Advance 20s and resolve ExoPlayer duration to 60s -> threshold drops to 30s, nextPollDelayMs drops to 10s!
        epochMs += 20_000L
        elapsedMs += 20_000L
        playerState.positionMs = 20_000L
        playerState.durationMs = 60_000L
        val recalculatedDelay = sync.onProgressTick(
            exo = playerState.player,
            isInternalMutation = false,
            song = song,
            minPollIntervalMs = 250L,
        )
        assertEquals(10_000L, recalculatedDelay)
        assertFalse(tracker.hasSubmittedCurrentTrack)

        // Advance remaining 10s -> threshold submission fires with resolved 60s duration!
        epochMs += 10_000L
        elapsedMs += 10_000L
        playerState.positionMs = 30_000L
        sync.onProgressTick(
            exo = playerState.player,
            isInternalMutation = false,
            song = song,
            minPollIntervalMs = 250L,
        )
        runCurrent()
        assertTrue(tracker.hasSubmittedCurrentTrack)
        assertEquals(1, events.size)
        assertEquals(60_000L, events.single().durationMs)
    }

    @Test
    fun `mediaId mismatch between ExoPlayer and queue snapshot prevents cross-track position leakage`() = runTest {
        val songA = song("songA", durationMs = 60_000L)
        val songB = song("songB", durationMs = 60_000L)
        var snapshot = singleItemSnapshot("qA", songA)
        val events = mutableListOf<ScrobbleSubmissionEvent>()
        var epochMs = 1_760_000_000_000L
        var elapsedMs = 1_000L
        val tracker = createTracker(
            policy = PluginScrobblePolicy.DEFAULT.copy(supportsNowPlaying = false),
            events = events,
            epochClockMs = { epochMs },
            elapsedClockMs = { elapsedMs },
            scope = backgroundScope,
        )
        val playerState = FakePlayerState(
            mediaId = "qA",
            positionMs = 0L,
            durationMs = 60_000L,
            isPlaying = true,
            playWhenReady = true,
            playbackState = Player.STATE_READY,
        )
        val sync = ScrobblePlaybackSync(
            scrobbleTracker = tracker,
            currentQueueSnapshotProvider = { snapshot },
            resolveDurationMs = { exo, s -> exo.duration.takeIf { it > 0L } ?: s.durationMs },
        )

        sync.syncPlayback(playerState.player)
        epochMs += 10_000L
        elapsedMs += 10_000L
        playerState.positionMs = 10_000L
        sync.onProgressTick(playerState.player, isInternalMutation = false, song = songA, minPollIntervalMs = 250L)
        assertEquals(10_000L, tracker.currentAccumulatedListenMs)

        // ExoPlayer moved to qB while snapshot still points to qA -> ends qA cleanly instead of crediting qB's position.
        playerState.mediaId = "qB"
        playerState.positionMs = 45_000L
        sync.onProgressTick(playerState.player, isInternalMutation = false, song = songA, minPollIntervalMs = 250L)
        runCurrent()
        assertFalse(tracker.hasActiveSessionFor(songA))
        assertTrue(events.isEmpty())

        // Once snapshot aligns to qB, tracking starts fresh for songB.
        snapshot = singleItemSnapshot("qB", songB)
        playerState.positionMs = 0L
        sync.onProgressTick(playerState.player, isInternalMutation = false, song = songB, minPollIntervalMs = 250L)
        assertTrue(tracker.hasActiveSessionFor(songB))
        assertEquals(0L, tracker.currentAccumulatedListenMs)
    }

    private fun createTracker(
        policy: PluginScrobblePolicy,
        events: MutableList<ScrobbleSubmissionEvent>,
        epochClockMs: () -> Long,
        elapsedClockMs: () -> Long,
        isHistorySyncEnabled: (ServerId) -> Boolean = { true },
        scope: kotlinx.coroutines.CoroutineScope,
    ): ScrobbleTracker {
        val registry = MapSourceRegistry(
            mapOf(
                serverId to object : StubMusicSource(
                    serverId = serverId,
                    capabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(supportsScrobble = true),
                ) {
                    override val scrobblePolicy: PluginScrobblePolicy = policy
                },
            ),
        )
        val sink = object : ScrobbleSubmissionSink {
            override suspend fun submit(serverId: ServerId, songId: String, playedAtEpochMs: Long) = Unit
            override suspend fun submitEvent(event: ScrobbleSubmissionEvent) {
                events += event
            }
        }
        return ScrobbleTracker(
            sourceRegistry = registry,
            submissionSink = sink,
            canSendNowPlaying = flowOf(false),
            epochClockMs = epochClockMs,
            elapsedClockMs = elapsedClockMs,
            scope = scope,
            isHistorySyncEnabled = isHistorySyncEnabled,
        )
    }

    private fun song(id: String, durationMs: Long): Song = Song(
        id = id,
        serverId = serverId,
        title = "Track $id",
        displayArtist = "Artist",
        durationMs = durationMs,
        sourcePayloadJson = """{"vendorId":"v_$id"}""",
    )

    private fun singleItemSnapshot(queueItemId: String, song: Song): PlaybackQueueSnapshot =
        PlaybackQueueSnapshot(
            items = persistentListOf(
                PlaybackQueueItem(
                    queueItemId = queueItemId,
                    song = song,
                    section = QueueSection.CURRENT,
                    originalIndex = 0,
                    originSection = QueueSection.CONTINUATION,
                ),
            ),
            currentIndex = 0,
            sourceContext = QueueSourceContext(
                title = "Album Title",
                type = QueueSourceType.ALBUM,
                sourceId = "alb_1",
            ),
        )

    private fun positionInfo(mediaId: String, positionMs: Long): Player.PositionInfo =
        Player.PositionInfo(
            null,
            0,
            MediaItem.Builder().setMediaId(mediaId).build(),
            null,
            0,
            positionMs,
            positionMs,
            -1,
            -1,
        )

    private class FakePlayerState(
        var mediaId: String?,
        var positionMs: Long,
        var durationMs: Long,
        var isPlaying: Boolean,
        var playWhenReady: Boolean,
        var playbackState: Int,
        var speed: Float = 1.0f,
    ) {
        val player: Player = Proxy.newProxyInstance(
            Player::class.java.classLoader,
            arrayOf(Player::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "getCurrentMediaItem" -> mediaId?.let { MediaItem.Builder().setMediaId(it).build() }
                "getCurrentPosition" -> positionMs
                "getDuration" -> durationMs
                "isPlaying" -> isPlaying
                "getPlayWhenReady" -> playWhenReady
                "getPlaybackState" -> playbackState
                "getPlaybackSuppressionReason" -> Player.PLAYBACK_SUPPRESSION_REASON_NONE
                "getPlaybackParameters" -> PlaybackParameters(speed)
                else -> when (method.returnType) {
                    java.lang.Boolean.TYPE -> false
                    java.lang.Integer.TYPE -> 0
                    java.lang.Long.TYPE -> 0L
                    java.lang.Float.TYPE -> 0f
                    java.lang.Double.TYPE -> 0.0
                    else -> null
                }
            }
        } as Player
    }
}
