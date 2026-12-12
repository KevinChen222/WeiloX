package com.amplayer.navidrome.core.model

import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PodcastModelsTest {

    private val pluginServerId = ServerId.forPlugin("demo_podcast")

    @Test
    fun podcastModelDefaultsAndValidation() {
        val podcast = Podcast(
            id = "pod_1",
            title = "Midnight Stories",
            host = "Host Lin",
            hostId = "host_42",
            description = "Weekly audio essays",
            category = "Culture",
            coverArt = "https://cdn.example.test/cover.jpg",
            episodeCount = 24,
            subscriberCount = 12_500L,
            playCount = 340_000L,
            latestEpisodeTimeMs = 1_700_000_000_000L,
            subscribed = true,
            sourcePayloadJson = """{"id":"pod_1","custom":"value"}""",
        )

        assertEquals("pod_1", podcast.id)
        assertEquals("Midnight Stories", podcast.title)
        assertEquals("Host Lin", podcast.host)
        assertEquals("host_42", podcast.hostId)
        assertEquals(24, podcast.episodeCount)
        assertEquals(12_500L, podcast.subscriberCount)
        assertEquals(340_000L, podcast.playCount)
        assertTrue(podcast.subscribed)
        assertNull(podcast.serverId)
    }

    @Test
    fun podcastEpisodeSortOrderWireValuesRoundTrip() {
        assertEquals("newest", PodcastEpisodeSortOrder.NEWEST_FIRST.wireValue)
        assertEquals("oldest", PodcastEpisodeSortOrder.OLDEST_FIRST.wireValue)
        assertEquals(PodcastEpisodeSortOrder.NEWEST_FIRST, PodcastEpisodeSortOrder.fromWireValue("newest"))
        assertEquals(PodcastEpisodeSortOrder.OLDEST_FIRST, PodcastEpisodeSortOrder.fromWireValue("OLDEST"))
        assertEquals(PodcastEpisodeSortOrder.NEWEST_FIRST, PodcastEpisodeSortOrder.fromWireValue(null))
        assertEquals(PodcastEpisodeSortOrder.NEWEST_FIRST, PodcastEpisodeSortOrder.fromWireValue("unknown"))
    }

    @Test
    fun songPodcastEpisodeMetaParsesStandardAndAliasFieldsSafely() {
        val standard = Song(
            id = "ep_9001",
            serverId = pluginServerId,
            title = "Episode 1",
            albumId = "pod_1",
            albumTitle = "Midnight Stories",
            displayArtist = "Host Lin",
            durationMs = 1_800_000L,
            sourcePayloadJson = """
                {
                  "__weiloxMediaType": "podcast_episode",
                  "podcastId": "pod_1",
                  "podcastTitle": "Midnight Stories",
                  "episodeId": "9001",
                  "episodeDescription": "Intro episode notes",
                  "publishedAtEpochMs": 1700000000000,
                  "episodeNumber": 12,
                  "playCount": 88420
                }
            """.trimIndent(),
        )
        assertTrue(standard.isPodcastEpisode)
        val meta = standard.podcastEpisodeMeta
        assertNotNull(meta)
        assertEquals("pod_1", meta!!.podcastId)
        assertEquals("Midnight Stories", meta.podcastTitle)
        assertEquals("9001", meta.episodeId)
        assertEquals("Intro episode notes", meta.episodeDescription)
        assertEquals(1_700_000_000_000L, meta.publishedAtEpochMs)
        assertEquals(12, meta.episodeNumber)
        assertEquals(88_420L, meta.playCount)

        // Alias fields (`mediaType`, `podcastName`, `description`, `publishedAt`, `serialNum`)
        val aliasSong = Song(
            id = "ep_9002",
            serverId = pluginServerId,
            title = "Episode 2",
            displayArtist = "Host Lin",
            sourcePayloadJson = """
                {
                  "mediaType": "podcast_episode",
                  "podcastId": "pod_2",
                  "podcastName": "Science Hour",
                  "description": "Deep dive",
                  "publishedAt": 1700000500000,
                  "serialNum": 7
                }
            """.trimIndent(),
        )
        assertTrue(aliasSong.isPodcastEpisode)
        val aliasMeta = aliasSong.podcastEpisodeMeta!!
        assertEquals("pod_2", aliasMeta.podcastId)
        assertEquals("Science Hour", aliasMeta.podcastTitle)
        assertEquals("9002", aliasMeta.episodeId)
        assertEquals("Deep dive", aliasMeta.episodeDescription)
        assertEquals(1_700_000_500_000L, aliasMeta.publishedAtEpochMs)
        assertEquals(7, aliasMeta.episodeNumber)

        // Timestamp-like serialNum (>= 1_000_000_000) is filtered out safely
        val timestampSerialSong = Song(
            id = "ep_9003",
            serverId = pluginServerId,
            title = "Episode 3",
            displayArtist = "Host Lin",
            sourcePayloadJson = """{"mediaType":"podcast_episode","podcastId":"pod_3","serialNum":1710000000}""",
        )
        assertTrue(timestampSerialSong.isPodcastEpisode)
        assertNull(timestampSerialSong.podcastEpisodeMeta?.episodeNumber)
    }

    @Test
    fun songPodcastEpisodeMetaReturnsNullForRegularMusicAndMalformedJson() {
        val regularSong = Song(
            id = "song_1",
            serverId = pluginServerId,
            title = "Regular Track",
            displayArtist = "Artist",
            sourcePayloadJson = """{"id":"song_1","title":"Regular Track"}""",
        )
        assertFalse(regularSong.isPodcastEpisode)
        assertNull(regularSong.podcastEpisodeMeta)

        val malformed = regularSong.copy(
            id = "ep_broken",
            sourcePayloadJson = """{"mediaType":"podcast_episode", INVALID_JSON""",
        )
        assertFalse(malformed.isPodcastEpisode)
        assertNull(malformed.podcastEpisodeMeta)

        val blankPayload = regularSong.copy(sourcePayloadJson = "   ")
        assertFalse(blankPayload.isPodcastEpisode)
        assertNull(blankPayload.podcastEpisodeMeta)
    }

    @Test
    fun queueSourceTypeIncludesPodcastWithoutAlbumReplayGain() {
        val episode = Song(
            id = "ep_1",
            serverId = pluginServerId,
            title = "Ep 1",
            displayArtist = "Host",
        )
        val snapshot = PlaybackQueueSnapshot(
            items = persistentListOf(
                PlaybackQueueItem(
                    queueItemId = "q1",
                    song = episode,
                    section = QueueSection.CURRENT,
                    originalIndex = 0,
                ),
            ),
            currentIndex = 0,
            sourceContext = QueueSourceContext(
                title = "Midnight Stories",
                type = QueueSourceType.PODCAST,
                sourceId = "pod_1",
            ),
        )
        assertEquals(QueueSourceType.PODCAST, snapshot.sourceContext?.type)
        assertFalse(snapshot.preferAlbumReplayGain)
    }

    @Test
    fun songPodcastEpisodeMetaMemoizesJsonParsingPerSongInstance() {
        var parseCount = 0
        onPodcastJsonParseForTest = { parseCount++ }
        try {
            // 1. Music track with unicode escapes (\u) in a large 50 KiB payload: parses JSON once, never again.
            val largeUnicodeMusicPayload = buildString {
                append("""{"id":"song_u","artist":"\u5468\u6770\u4f26","blob":"""")
                repeat(50_000) { append('x') }
                append("\"}")
            }
            val unicodeMusicSong = Song(
                id = "song_u",
                serverId = pluginServerId,
                title = "Unicode Track",
                displayArtist = "Artist",
                sourcePayloadJson = largeUnicodeMusicPayload,
            )
            repeat(50) {
                assertFalse(unicodeMusicSong.isPodcastEpisode)
                assertNull(unicodeMusicSong.podcastEpisodeMeta)
            }
            assertEquals("Music payload with \\u escapes must be parsed at most once", 1, parseCount)

            // 2. Podcast episode accessed repeatedly across hot paths: parses JSON once.
            parseCount = 0
            val episode = Song(
                id = "ep_memo",
                serverId = pluginServerId,
                title = "Memoized Episode",
                displayArtist = "Host",
                sourcePayloadJson = """{"__weiloxMediaType":"podcast_episode","podcastId":"pod_9","podcastTitle":"Show","episodeId":"memo"}""",
            )
            repeat(50) {
                assertTrue(episode.isPodcastEpisode)
                assertEquals("pod_9", episode.podcastEpisodeMeta?.podcastId)
            }
            assertEquals("Podcast payload must be parsed at most once per Song instance", 1, parseCount)

            // 3. data class copy() preserves equals/hashCode and evaluates fresh payload on modified copy.
            val starredCopy = episode.copy(isStarred = true)
            assertTrue(starredCopy.isPodcastEpisode)
            assertEquals(2, parseCount)
            val regularCopy = episode.copy(sourcePayloadJson = """{"id":"regular"}""")
            assertFalse(regularCopy.isPodcastEpisode)
            assertEquals(2, parseCount)
        } finally {
            onPodcastJsonParseForTest = null
        }
    }
}
