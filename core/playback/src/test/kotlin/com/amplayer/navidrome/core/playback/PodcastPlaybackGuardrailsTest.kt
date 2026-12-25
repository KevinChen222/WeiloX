package com.amplayer.navidrome.core.playback

import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import com.amplayer.navidrome.core.model.PODCAST_EPISODE_MEDIA_TYPE
import com.amplayer.navidrome.core.model.PlaybackQueueItem
import com.amplayer.navidrome.core.model.PlaybackQueueSnapshot
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.QueueSection
import com.amplayer.navidrome.core.model.QueueSourceContext
import com.amplayer.navidrome.core.model.QueueSourceType
import com.amplayer.navidrome.core.model.RepeatMode
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.playback.autoplay.AutoplayRadioController
import com.amplayer.navidrome.core.playback.crossfade.CrossfadePolicy
import com.amplayer.navidrome.core.playback.media.MediaMetadataMapper
import com.amplayer.navidrome.core.playback.queue.DualTierQueueManager
import com.amplayer.navidrome.core.playback.sync.MapSourceRegistry
import com.amplayer.navidrome.core.playback.sync.ScrobbleSubmissionSink
import com.amplayer.navidrome.core.playback.sync.ScrobbleTracker
import com.amplayer.navidrome.core.playback.sync.StubMusicSource
import com.amplayer.navidrome.core.source.PluginRandomSongsRequest
import com.amplayer.navidrome.core.source.PluginScrobbleRequest
import com.amplayer.navidrome.core.source.SourceRegistry
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@UnstableApi
class PodcastPlaybackGuardrailsTest {

    private val pluginServerId = ServerId.forPlugin("demo_podcast")
    private val navidromeServerId = ServerId.forPlugin("weilox.navidrome@home")

    private fun musicSong(id: String, serverId: ServerId = navidromeServerId): Song = Song(
        id = id,
        serverId = serverId,
        title = "Track $id",
        albumId = "alb_$id",
        albumTitle = "Album $id",
        displayArtist = "Artist",
        durationMs = 200_000L,
    )

    private fun podcastEpisode(id: String, serverId: ServerId = pluginServerId): Song = Song(
        id = "ep_$id",
        serverId = serverId,
        title = "Episode $id",
        albumId = "pod_1",
        albumTitle = "Tech Weekly",
        displayArtist = "Host A",
        durationMs = 1_800_000L,
        sourcePayloadJson = """
            {
              "__weiloxMediaType": "$PODCAST_EPISODE_MEDIA_TYPE",
              "mediaType": "$PODCAST_EPISODE_MEDIA_TYPE",
              "podcastId": "pod_1",
              "podcastTitle": "Tech Weekly",
              "episodeId": "$id"
            }
        """.trimIndent(),
    )

    private fun recordingSourceRegistry(invocations: AtomicInteger): SourceRegistry =
        MapSourceRegistry(
            dynamicFactory = { id ->
                object : StubMusicSource(serverId = id) {
                    override suspend fun scrobble(request: PluginScrobbleRequest): Result<Boolean> {
                        invocations.incrementAndGet()
                        throw AssertionError("Unexpected scrobble invocation")
                    }

                    override suspend fun getSimilarSongs(song: Song, count: Int): Result<ImmutableList<Song>> {
                        invocations.incrementAndGet()
                        throw AssertionError("Unexpected getSimilarSongs invocation")
                    }

                    override suspend fun getRandomSongs(request: PluginRandomSongsRequest): Result<ImmutableList<Song>> {
                        invocations.incrementAndGet()
                        throw AssertionError("Unexpected getRandomSongs invocation")
                    }
                }
            },
        )

    @Test
    fun crossfadePolicyDisablesCrossfadeWheneverEitherTrackIsPodcastEpisode() {
        val songA = musicSong("a")
        val songB = musicSong("b")
        val ep1 = podcastEpisode("1")
        val ep2 = podcastEpisode("2")

        assertEquals(
            8,
            CrossfadePolicy.resolveEffectiveCrossfadeSec(
                configuredDurationSec = 8,
                currentSong = songA,
                nextSong = songB,
                isShuffleEnabled = false,
            ),
        )
        assertEquals(
            0,
            CrossfadePolicy.resolveEffectiveCrossfadeSec(
                configuredDurationSec = 8,
                currentSong = ep1,
                nextSong = ep2,
                isShuffleEnabled = false,
            ),
        )
        assertEquals(
            0,
            CrossfadePolicy.resolveEffectiveCrossfadeSec(
                configuredDurationSec = 8,
                currentSong = ep1,
                nextSong = songB,
                isShuffleEnabled = false,
            ),
        )
        assertEquals(
            0,
            CrossfadePolicy.resolveEffectiveCrossfadeSec(
                configuredDurationSec = 8,
                currentSong = songA,
                nextSong = ep2,
                isShuffleEnabled = false,
            ),
        )
    }

    @Test
    fun mediaMetadataMapperSetsPodcastEpisodeMediaType() {
        assertEquals(
            MediaMetadata.MEDIA_TYPE_PODCAST_EPISODE,
            MediaMetadataMapper.resolveMediaType(podcastEpisode("101")),
        )
        assertEquals(
            MediaMetadata.MEDIA_TYPE_MUSIC,
            MediaMetadataMapper.resolveMediaType(musicSong("202")),
        )
    }

    @Test
    fun scrobbleTrackerExplicitlySkipsPodcastEpisodesEvenOnScrobbleCapableSource() {
        val apiCalls = AtomicInteger(0)
        val registry = recordingSourceRegistry(apiCalls)
        val submitted = mutableListOf<String>()
        var elapsedMs = 0L
        val tracker = ScrobbleTracker(
            sourceRegistry = registry,
            submissionSink = ScrobbleSubmissionSink { _, songId, _ -> submitted.add(songId) },
            elapsedClockMs = { elapsedMs },
            epochClockMs = { 1_700_000_000_000L + elapsedMs },
        )

        val episode = podcastEpisode("301", serverId = navidromeServerId)
        tracker.onTrackSelected(episode)
        tracker.onPlaybackSample(positionMs = 0L, isPlaying = true, durationMs = episode.durationMs)
        elapsedMs = 300_000L
        tracker.onPlaybackSample(positionMs = 300_000L, isPlaying = true, durationMs = episode.durationMs)
        tracker.onTrackEnded(finalPositionMs = 300_000L)

        assertEquals(0L, tracker.currentAccumulatedListenMs)
        assertFalse(tracker.hasSubmittedCurrentTrack)
        assertTrue(submitted.isEmpty())
        assertEquals(0, apiCalls.get())
    }

    @Test
    fun autoplayRadioControllerSkipsPodcastQueueAndPodcastEpisodes() = runBlocking {
        val apiCalls = AtomicInteger(0)
        val registry = recordingSourceRegistry(apiCalls)
        val controller = AutoplayRadioController(registry)

        val ep = podcastEpisode("401", serverId = navidromeServerId)
        val podcastContextSnapshot = PlaybackQueueSnapshot(
            items = persistentListOf(
                PlaybackQueueItem("q1", musicSong("m1"), QueueSection.CURRENT, 0),
            ),
            currentIndex = 0,
            repeatMode = RepeatMode.OFF,
            isAutoplayEnabled = true,
            sourceContext = QueueSourceContext("Tech Weekly", QueueSourceType.PODCAST, "pod_1"),
        )
        assertFalse(controller.shouldFetchMore(podcastContextSnapshot))
        assertTrue(controller.fetchNextAutoplayTracks(podcastContextSnapshot).isEmpty())

        val episodeItemSnapshot = PlaybackQueueSnapshot(
            items = persistentListOf(
                PlaybackQueueItem("q2", ep, QueueSection.CURRENT, 0),
            ),
            currentIndex = 0,
            repeatMode = RepeatMode.OFF,
            isAutoplayEnabled = true,
            sourceContext = QueueSourceContext("Search", QueueSourceType.SEARCH),
        )
        assertFalse(controller.shouldFetchMore(episodeItemSnapshot))
        assertTrue(controller.fetchNextAutoplayTracks(episodeItemSnapshot).isEmpty())
        assertEquals(0, apiCalls.get())
    }

    @Test
    fun dualTierQueueManagerRespectsInitialPositionMsForPodcastResume() {
        val manager = DualTierQueueManager()
        val podcast = Podcast(id = "pod_1", title = "Tech Weekly")
        val episodes = listOf(podcastEpisode("1"), podcastEpisode("2"))
        val snapshot = manager.setQueue(
            songs = episodes,
            startIndex = 1,
            sourceContext = QueueSourceContext(
                title = podcast.title,
                type = QueueSourceType.PODCAST,
                sourceId = podcast.id,
            ),
            shuffle = false,
            initialPositionMs = 425_000L,
        )

        assertEquals(1, snapshot.currentIndex)
        assertEquals(425_000L, snapshot.positionMs)
        assertEquals(QueueSourceType.PODCAST, snapshot.sourceContext?.type)
        assertEquals("pod_1", snapshot.sourceContext?.sourceId)
    }

    @Test
    fun relativeSeekHelperClampsToBoundsWithoutOverflow() {
        assertEquals(0L, computeClampedRelativePositionMs(5_000L, -15_000L, 600_000L))
        assertEquals(45_000L, computeClampedRelativePositionMs(15_000L, 30_000L, 600_000L))
        assertEquals(600_000L, computeClampedRelativePositionMs(590_000L, 30_000L, 600_000L))
        assertEquals(Long.MAX_VALUE, computeClampedRelativePositionMs(Long.MAX_VALUE - 10L, 1_000L, 0L))
        assertEquals(0L, computeClampedRelativePositionMs(10L, Long.MIN_VALUE, 600_000L))
    }
}
