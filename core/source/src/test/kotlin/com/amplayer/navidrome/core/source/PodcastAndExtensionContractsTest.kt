package com.amplayer.navidrome.core.source

import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.PodcastEpisodeSortOrder
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PodcastAndExtensionContractsTest {

    @Test
    fun capabilitiesIncludePodcastAndCustomExtensionFlags() {
        val defaults = SourceCapabilities()
        assertFalse(defaults.supportsPodcasts)
        assertFalse(defaults.supportsUserSubscribedPodcasts)
        assertFalse(defaults.supportsRecommendPodcasts)
        assertFalse(defaults.supportsCustomLibrarySections)
        assertFalse(defaults.supportsCustomHomeSections)
        assertFalse(defaults.supportsAnyUserLibrary)

        assertTrue(defaults.copy(supportsUserSubscribedPodcasts = true).supportsAnyUserLibrary)
        assertTrue(defaults.copy(supportsCustomLibrarySections = true).supportsAnyUserLibrary)
    }

    @Test
    fun searchAndCollectionAndItemTypeAliasesParseCleanly() {
        listOf("podcast", "radio", "djradio", "show", "voicelist").forEach { key ->
            assertEquals(PluginSearchType.PODCAST, PluginSearchType.fromMusicFreeKey(key))
            assertEquals(PluginItemType.PODCAST, PluginItemType.fromWireValue(key))
        }
        listOf("podcast_episode", "episode", "voice", "program").forEach { key ->
            assertEquals(PluginSearchType.PODCAST_EPISODE, PluginSearchType.fromMusicFreeKey(key))
            assertEquals(PluginItemType.PODCAST_EPISODE, PluginItemType.fromWireValue(key))
        }
        assertEquals("podcast", PluginSearchType.PODCAST.musicFreeKey)
        assertEquals("podcast_episode", PluginSearchType.PODCAST_EPISODE.musicFreeKey)

        assertEquals("podcast", PluginCollectionType.PODCAST.wireKey)
        assertEquals(PluginCollectionType.PODCAST, PluginCollectionType.fromWireKey("podcast"))
        assertEquals(PluginCollectionType.PODCAST, PluginCollectionType.fromWireKey("show"))

        assertEquals(PluginItemType.SONG, PluginItemType.fromWireValue("song"))
        assertEquals(PluginItemType.PLAYLIST, PluginItemType.fromWireValue("sheet"))
        assertNull(PluginItemType.fromWireValue("unsupported_kind"))
    }

    @Test
    fun librarySectionSpecAndCustomSearchTabValidationHelpersWork() {
        assertEquals(17, PluginLibrarySectionSpec.ALLOWED_ICON_TOKENS.size)
        assertEquals("cloud", PluginLibrarySectionSpec.normalizeIconToken("CLOUD"))
        assertEquals("folder", PluginLibrarySectionSpec.normalizeIconToken("unknown_icon"))
        assertEquals("folder", PluginLibrarySectionSpec.normalizeIconToken(null))

        assertTrue(PluginCustomSearchTab.isReservedBuiltInId("music"))
        assertTrue(PluginCustomSearchTab.isReservedBuiltInId("podcast"))
        assertTrue(PluginCustomSearchTab.isReservedBuiltInId("podcast_episode"))
        assertTrue(PluginCustomSearchTab.isReservedBuiltInId("sheet"))
        assertFalse(PluginCustomSearchTab.isReservedBuiltInId("audiobooks"))
        assertFalse(PluginCustomSearchTab.isReservedBuiltInId("cloud_tracks"))
    }

    @Test
    fun defaultUnsupportedPodcastAndExtensionMethodsFailGracefully() = runBlocking {
        val serverId = ServerId.forPlugin("minimal_source")
        val source = object : MusicSource {
            override val serverId: ServerId = serverId
            override val displayName: String = "Minimal Source"
            override val capabilities: SourceCapabilities = SourceCapabilities.PLUGIN_DEFAULT

            override suspend fun resolveStream(
                song: Song,
                qualityTier: AudioQualityTier,
                forceRefresh: Boolean,
            ): ResolvedStreamMedia? = null
        }
        val registry = object : SourceRegistry {
            override val sources: StateFlow<ImmutableList<MusicSource>> =
                MutableStateFlow(persistentListOf(source))

            override fun getSource(serverId: ServerId): MusicSource? =
                if (serverId == source.serverId) source else null

            override fun onActiveSourceSwitched(nextServerId: ServerId?) = Unit
        }
        val podcast = Podcast(id = "p1", title = "Show 1")
        val section = PluginLibrarySectionSpec(id = "cloud_drive", title = "Cloud Drive")
        val customTab = PluginCustomSearchTab(id = "live_rooms", title = "Live Rooms", itemType = PluginItemType.SONG)

        assertTrue(registry.getPodcastDetail(serverId, podcast, 1, PodcastEpisodeSortOrder.NEWEST_FIRST).isFailure)
        assertTrue(registry.getPodcastEpisodes(serverId, podcast, 1, PodcastEpisodeSortOrder.OLDEST_FIRST).isFailure)
        assertTrue(registry.getUserSubscribedPodcasts(serverId, 1).isFailure)
        assertTrue(registry.getRecommendPodcasts(serverId, 1).isFailure)
        assertTrue(registry.getLibrarySectionItems(serverId, section, 1).isFailure)
        assertTrue(registry.searchCustomTab(serverId, customTab, "ambient", 1).isFailure)
        assertTrue(registry.getLibrarySections(serverId).getOrThrow().isEmpty())
    }

    @Test
    fun snapshotControllerDefaultsSupportPodcastAndResumeMethods() = runBlocking {
        val serverId = ServerId.forPlugin("noop")
        val recorded = mutableListOf<PluginShelfItem>()
        val controller = object : PluginSnapshotStorageController {
            override suspend fun recordRecentlyPlayedItem(serverId: ServerId, item: PluginShelfItem) {
                recorded.add(item)
            }
        }
        val podcast = Podcast(id = "pod_1", title = "Show")
        controller.recordRecentlyPlayedPodcast(serverId, podcast)
        assertEquals(1, recorded.size)
        assertTrue(recorded.single() is PluginShelfItem.PodcastItem)
        assertNull(controller.loadUserSubscribedPodcastsSnapshot(serverId))
        assertTrue(controller.loadEpisodeResumeMap(serverId).isEmpty())
    }
}
