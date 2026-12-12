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
import com.amplayer.navidrome.core.playback.sync.ScrobbleSubmissionSink
import com.amplayer.navidrome.core.playback.sync.ScrobbleTracker
import com.amplayer.navidrome.core.subsonic.CoverArtUrlProvider
import com.amplayer.navidrome.core.subsonic.CoverArtworkCache
import com.amplayer.navidrome.core.subsonic.SubsonicApiClient
import java.lang.reflect.Proxy
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@UnstableApi
class PodcastPlaybackGuardrailsTest {

    private val pluginServerId = ServerId.forPlugin("demo_podcast")
    private val subsonicServerId = ServerId("srv_1")

    private fun musicSong(id: String, serverId: ServerId = subsonicServerId): Song = Song(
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

    private fun recordingSubsonicApi(invocations: AtomicInteger): SubsonicApiClient =
        Proxy.newProxyInstance(
            SubsonicApiClient::class.java.classLoader,
            arrayOf(SubsonicApiClient::class.java),
        ) { _, method, _ ->
            if (method.name == "toString") return@newProxyInstance "RecordingSubsonicApi"
            invocations.incrementAndGet()
            throw AssertionError("Unexpected SubsonicApiClient invocation: ${method.name}")
        } as SubsonicApiClient

    private object UnusedCoverArtUrlProvider : CoverArtUrlProvider {
        override suspend fun buildCoverArtUrl(serverId: ServerId, coverArtId: String, sizePx: Int?): String? = null
        override suspend fun buildStreamUrl(
            serverId: ServerId,
            songId: String,
            transcodeProfile: TranscodeProfile,
            timeOffsetSec: Int?,
            estimateContentLength: Boolean,
        ): String? = null
    }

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
    fun scrobbleTrackerExplicitlySkipsPodcastEpisodesEvenOnSubsonicServer() {
        val apiCalls = AtomicInteger(0)
        val api = recordingSubsonicApi(apiCalls)
        val submitted = mutableListOf<String>()
        var elapsedMs = 0L
        val tracker = ScrobbleTracker(
            subsonicApiClient = api,
            submissionSink = ScrobbleSubmissionSink { _, songId, _ -> submitted.add(songId) },
            elapsedClockMs = { elapsedMs },
            epochClockMs = { 1_700_000_000_000L + elapsedMs },
        )

        val episode = podcastEpisode("301", serverId = subsonicServerId)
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
        val api = recordingSubsonicApi(apiCalls)
        val controller = AutoplayRadioController(api)

        val ep = podcastEpisode("401", serverId = subsonicServerId)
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
