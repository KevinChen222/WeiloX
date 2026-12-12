package com.amplayer.navidrome.core.pluginruntime.cache

import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.source.EpisodeResumeProgress
import com.amplayer.navidrome.core.source.PluginAccountInfo
import com.amplayer.navidrome.core.source.PluginAuthState
import com.amplayer.navidrome.core.source.PluginCatalogPage
import com.amplayer.navidrome.core.source.PluginHomeShelfFeed
import com.amplayer.navidrome.core.source.PluginHomeShelfSection
import com.amplayer.navidrome.core.source.PluginShelfItem
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicLong
import kotlinx.collections.immutable.persistentListOf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PodcastSnapshotCacheStoreTest {

    private lateinit var rootDir: File
    private val clockMs = AtomicLong(1_770_000_000_000L)

    @Before
    fun setUp() {
        rootDir = Files.createTempDirectory("podcast_snapshot_store_test").toFile()
    }

    @After
    fun tearDown() {
        rootDir.deleteRecursively()
    }

    @Test
    fun subscribedPodcastsSnapshotRoundTripsAcrossRestartAndIsolatesAccounts() {
        val pluginId = "demo_podcast"
        val serverId = ServerId.forPlugin(pluginId)
        val userA = PluginAuthState(loggedIn = true, account = PluginAccountInfo(id = "u_a", nickname = "Alice"))
        val userB = PluginAuthState(loggedIn = true, account = PluginAccountInfo(id = "u_b", nickname = "Bob"))

        val podcast = Podcast(
            id = "pod_100",
            title = "Design Notes",
            host = "Studio Host",
            hostId = "h_1",
            description = "Deep dives into product craft",
            category = "Design",
            coverArt = "https://img.example.test/pod_100.jpg",
            episodeCount = 42,
            subscriberCount = 8_900L,
            playCount = 123_456L,
            latestEpisodeTimeMs = 1_769_999_000_000L,
            subscribed = true,
            sourcePayloadJson = """{"id":"pod_100","token":"should_be_stripped","extraKey":"kept"}""",
            serverId = serverId,
        )

        val store = PluginSnapshotCacheStore(rootDir = rootDir, clockMs = clockMs::get)
        store.saveSubscribedPodcasts(
            serverId = serverId,
            authState = userA,
            page = PluginCatalogPage(items = persistentListOf(podcast), page = 1, isEnd = false),
        )

        // Fresh store simulates process restart from disk
        val restarted = PluginSnapshotCacheStore(rootDir = rootDir, clockMs = clockMs::get)
        val loadedA = restarted.loadSubscribedPodcasts(serverId, userA)
        assertNotNull(loadedA)
        assertTrue(loadedA!!.isFresh)
        assertFalse(loadedA.value.isEnd)
        val restored = loadedA.value.items.single()
        assertEquals("pod_100", restored.id)
        assertEquals("Design Notes", restored.title)
        assertEquals("Studio Host", restored.host)
        assertEquals(42, restored.episodeCount)
        assertEquals(8_900L, restored.subscriberCount)
        assertEquals(serverId, restored.serverId)
        assertTrue(restored.sourcePayloadJson.orEmpty().contains("extraKey"))
        assertFalse(restored.sourcePayloadJson.orEmpty().contains("should_be_stripped"))

        // Different account scope must not leak userA's subscribed podcasts
        assertNull(restarted.loadSubscribedPodcasts(serverId, userB))
    }

    @Test
    fun homeFeedAndRecentCollectionsRoundTripPodcastSongAndArtistShelfItems() {
        val pluginId = "demo_ext"
        val serverId = ServerId.forPlugin(pluginId)
        val scope = PluginSnapshotCacheStore.accountScopeKey(loggedIn = false, accountId = null)

        val podcast = Podcast(
            id = "pod_1",
            title = "Evening Talk",
            host = "Host Eve",
            coverArt = "https://img.example.test/eve.jpg",
            serverId = serverId,
        )
        val song = Song(
            id = "s_1",
            serverId = serverId,
            title = "Cloud Track",
            displayArtist = "Cloud Artist",
        )
        val artist = Artist(
            id = "art_1",
            serverId = serverId,
            name = "Featured Creator",
        )
        val album = Album(
            id = "alb_1",
            serverId = serverId,
            title = "Night Album",
            displayArtist = "Artist",
        )

        val feed = PluginHomeShelfFeed(
            heroItems = persistentListOf(PluginShelfItem.PodcastItem(podcast, eyebrow = "PODCAST")),
            sections = persistentListOf(
                PluginHomeShelfSection(
                    id = "custom_mix",
                    title = "Custom Shelf",
                    subtitle = "Mixed declarative items",
                    items = persistentListOf(
                        PluginShelfItem.PodcastItem(podcast, subtitleOverride = "Host Eve"),
                        PluginShelfItem.SongItem(song, subtitleOverride = "Cloud Artist"),
                        PluginShelfItem.ArtistItem(artist),
                        PluginShelfItem.AlbumItem(album),
                    ),
                ),
            ),
        )

        val store = PluginSnapshotCacheStore(rootDir = rootDir, clockMs = clockMs::get)
        store.saveHomeFeed(pluginId, scope, feed)
        store.recordRecentPodcast(pluginId, scope, podcast)
        store.recordRecentAlbum(pluginId, scope, album)
        // Re-recording podcast promotes it back to index 0 without duplication
        store.recordRecentPodcast(pluginId, scope, podcast)

        val restarted = PluginSnapshotCacheStore(rootDir = rootDir, clockMs = clockMs::get)
        val loadedFeed = restarted.loadHomeFeed(pluginId, scope)!!.value
        assertEquals(1, loadedFeed.heroItems.size)
        assertTrue(loadedFeed.heroItems.single() is PluginShelfItem.PodcastItem)
        val section = loadedFeed.sections.single()
        assertEquals("Mixed declarative items", section.subtitle)
        assertEquals(4, section.items.size)
        assertTrue(section.items[0] is PluginShelfItem.PodcastItem)
        assertTrue(section.items[1] is PluginShelfItem.SongItem)
        assertTrue(section.items[2] is PluginShelfItem.ArtistItem)
        assertTrue(section.items[3] is PluginShelfItem.AlbumItem)

        val recents = restarted.loadRecentCollections(pluginId, scope)
        assertEquals(2, recents.size)
        assertTrue(recents[0] is PluginShelfItem.PodcastItem)
        assertEquals("pod_1", (recents[0] as PluginShelfItem.PodcastItem).podcast.id)
        assertTrue(recents[1] is PluginShelfItem.AlbumItem)
    }

    @Test
    fun episodeResumeProgressRoundTripsAtomicallyAndBoundsTo200MostRecentEntries() {
        val pluginId = "demo_podcast"
        val scope = PluginSnapshotCacheStore.accountScopeKey(loggedIn = true, accountId = "u_1")
        val store = PluginSnapshotCacheStore(rootDir = rootDir, clockMs = clockMs::get)

        // Insert 225 entries with strictly increasing updatedAtMs
        for (i in 1..225) {
            store.saveEpisodeResumeProgress(
                pluginId = pluginId,
                accountScopeKey = scope,
                progress = EpisodeResumeProgress(
                    episodeId = "ep_$i",
                    podcastId = "pod_${i % 5}",
                    positionMs = i * 1_000L,
                    durationMs = 1_800_000L,
                    updatedAtMs = 1_770_000_000_000L + i * 100L,
                    completed = i % 10 == 0,
                ),
            )
        }

        // Update an existing entry and verify disk round-trip from a brand-new instance
        store.saveEpisodeResumeProgress(
            pluginId = pluginId,
            accountScopeKey = scope,
            progress = EpisodeResumeProgress(
                episodeId = "ep_200",
                podcastId = "pod_0",
                positionMs = 999_000L,
                durationMs = 1_800_000L,
                updatedAtMs = 1_770_000_999_999L,
                completed = true,
            ),
        )

        val restarted = PluginSnapshotCacheStore(rootDir = rootDir, clockMs = clockMs::get)
        val map = restarted.loadEpisodeResumeMap(pluginId, scope)
        assertEquals(PluginSnapshotCacheStore.MAX_EPISODE_RESUME_ENTRIES, map.size)
        // Oldest 25 entries (ep_1..ep_25) were evicted
        assertFalse(map.containsKey("ep_1"))
        assertFalse(map.containsKey("ep_25"))
        // Newest entries remain intact with updated fields
        assertTrue(map.containsKey("ep_26"))
        assertTrue(map.containsKey("ep_225"))
        val updated200 = map["ep_200"]!!
        assertEquals(999_000L, updated200.positionMs)
        assertTrue(updated200.completed)
    }
}
