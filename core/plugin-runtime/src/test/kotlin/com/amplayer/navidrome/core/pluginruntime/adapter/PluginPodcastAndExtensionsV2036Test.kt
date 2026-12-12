package com.amplayer.navidrome.core.pluginruntime.adapter

import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.PodcastEpisodeSortOrder
import com.amplayer.navidrome.core.model.isPodcastEpisode
import com.amplayer.navidrome.core.model.podcastEpisodeMeta
import com.amplayer.navidrome.core.pluginruntime.auth.PluginAuthCoordinator
import com.amplayer.navidrome.core.pluginruntime.cache.PluginSnapshotCacheStore
import com.amplayer.navidrome.core.pluginruntime.http.OkHttpPluginHttpProxy
import com.amplayer.navidrome.core.pluginruntime.manager.DefaultPluginManager
import com.amplayer.navidrome.core.pluginruntime.pkg.PluginZipExtractor
import com.amplayer.navidrome.core.pluginruntime.sandbox.InProcessQuickJsEngine
import com.amplayer.navidrome.core.pluginruntime.security.AesGcmJvmPluginSecretCipher
import com.amplayer.navidrome.core.pluginruntime.security.PluginCookieJarRegistry
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedFileStore
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedStorage
import com.amplayer.navidrome.core.pluginruntime.security.PluginUserVariablesStore
import com.amplayer.navidrome.core.pluginruntime.verifier.PluginScriptVerifier
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.EpisodeResumeProgress
import com.amplayer.navidrome.core.source.PluginCollectionType
import com.amplayer.navidrome.core.source.PluginCustomSearchTab
import com.amplayer.navidrome.core.source.PluginItemType
import com.amplayer.navidrome.core.source.PluginLibrarySectionSpec
import com.amplayer.navidrome.core.source.PluginSearchType
import com.amplayer.navidrome.core.source.PluginShelfItem
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Clean-room v2.0.36 JVM QuickJS integration tests for:
 * - First-class Podcast search, detail, episodes sort order & fallback, subscribed/recommended podcasts
 * - Podcast collection subscription (`PluginCollectionType.PODCAST`) with preserved payload
 * - Stream & lyrics enhancer bypass guardrail for podcast episodes
 * - Flexible Plugin Extension Framework (`librarySections`, `hiddenLibraryCategories`,
 *   `customSearchTabs`, `getLibrarySectionItems`, `searchCustomTab`, `getHomeSections`)
 * - `PluginScriptVerifier` capability summary and spec validation enforcement
 */
class PluginPodcastAndExtensionsV2036Test {

    private lateinit var filesRootDir: File
    private lateinit var cacheRootDir: File
    private lateinit var cipher: AesGcmJvmPluginSecretCipher
    private lateinit var fileStore: PluginEncryptedFileStore
    private lateinit var cookieRegistry: PluginCookieJarRegistry
    private lateinit var varsStore: PluginUserVariablesStore
    private lateinit var encryptedStorage: PluginEncryptedStorage
    private lateinit var httpProxy: OkHttpPluginHttpProxy
    private lateinit var engine: InProcessQuickJsEngine
    private lateinit var mfAdapter: MusicFreePluginAdapter
    private lateinit var lxAdapter: LxEnhancerAdapter
    private lateinit var authCoordinator: PluginAuthCoordinator
    private lateinit var snapshotStore: PluginSnapshotCacheStore
    private lateinit var manager: DefaultPluginManager

    private val nowMs = AtomicLong(1_773_000_000_000L)
    private val hostVersion = AtomicReference("2.0.36")
    private val hostLanguage = AtomicReference("zh-CN")

    @Before
    fun setUp() {
        filesRootDir = Files.createTempDirectory("plugin_v2036_nobackup").toFile()
        cacheRootDir = Files.createTempDirectory("plugin_v2036_cache").toFile()
        cipher = AesGcmJvmPluginSecretCipher()
        fileStore = PluginEncryptedFileStore(filesRootDir, cipher)
        cookieRegistry = PluginCookieJarRegistry(fileStore, clockMs = nowMs::get)
        varsStore = PluginUserVariablesStore(fileStore)
        encryptedStorage = PluginEncryptedStorage(fileStore)
        httpProxy = OkHttpPluginHttpProxy(cookieRegistry, allowLoopbackForTests = true)
        engine = InProcessQuickJsEngine(httpProxy)
        mfAdapter = MusicFreePluginAdapter(
            jsEngine = engine,
            clockMs = nowMs::get,
            encryptedStorage = encryptedStorage,
            hostVersionProvider = hostVersion::get,
            languageProvider = hostLanguage::get,
        )
        lxAdapter = LxEnhancerAdapter(
            jsEngine = engine,
            clockMs = nowMs::get,
            encryptedStorage = encryptedStorage,
            languageProvider = hostLanguage::get,
        )
        authCoordinator = PluginAuthCoordinator(
            adapter = mfAdapter,
            fileStore = fileStore,
            cookieJarRegistry = cookieRegistry,
            userVariablesStore = varsStore,
            clockMs = nowMs::get,
        )
        snapshotStore = PluginSnapshotCacheStore(
            rootDir = File(cacheRootDir, PluginSnapshotCacheStore.SNAPSHOT_DIR_NAME),
            clockMs = nowMs::get,
        )
        manager = createManager()
    }

    @After
    fun tearDown() {
        engine.close()
        filesRootDir.deleteRecursively()
        cacheRootDir.deleteRecursively()
    }

    private fun createManager(): DefaultPluginManager = DefaultPluginManager(
        fileStore = fileStore,
        jsEngine = engine,
        httpProxy = httpProxy,
        musicFreeAdapter = mfAdapter,
        lxEnhancerAdapter = lxAdapter,
        authCoordinator = authCoordinator,
        snapshotCacheStore = snapshotStore,
        encryptedStorage = encryptedStorage,
        clockMs = nowMs::get,
    )

    @Test
    fun podcastSearchDetailSortOrdersSubscribedRecommendHomeAndSubscriptionsWorkEndToEnd() = runBlocking {
        val preview = manager.previewPluginFromSource(FULL_PODCAST_PLUGIN_JS).getOrThrow()
        assertTrue(preview.capabilities.supportsPodcasts)
        assertTrue(preview.capabilities.supportsUserSubscribedPodcasts)
        assertTrue(preview.capabilities.supportsRecommendPodcasts)
        assertTrue(preview.capabilities.supportsHomeFeed)
        assertTrue(PluginSearchType.PODCAST in preview.supportedSearchTypes)
        assertTrue(PluginSearchType.PODCAST_EPISODE in preview.supportedSearchTypes)

        val installed = manager.confirmInstallPlugin(preview).getOrThrow().plugin
        val serverId = installed.serverId

        // 1. Search podcasts with {size} cover normalization
        val podSearch = manager.search(serverId, "stories", PluginSearchType.PODCAST, 1).getOrThrow()
        assertEquals(1, podSearch.podcasts.size)
        val show = podSearch.podcasts.single()
        assertEquals("pod_42", show.id)
        assertEquals("Evening Stories", show.title)
        assertEquals("Host Nora", show.host)
        assertEquals("host_7", show.hostId)
        assertEquals("Audio essays every week", show.description)
        assertEquals("Culture · Stories", show.category)
        assertEquals("https://img.example.test/show_42_640.jpg", show.coverArt)
        assertEquals(20, show.episodeCount)
        assertEquals(15_000L, show.subscriberCount)
        assertEquals(500_000L, show.playCount)
        assertEquals(1_772_900_000_000L, show.latestEpisodeTimeMs)
        assertEquals(serverId, show.serverId)

        // 2. Search podcast episodes: namespaced ep_ ID, raw payload preserved, duration in seconds
        val epSearch = manager.search(serverId, "stories", PluginSearchType.PODCAST_EPISODE, 1).getOrThrow()
        assertEquals(2, epSearch.songs.size)
        val ep1 = epSearch.songs[0]
        val ep2 = epSearch.songs[1]
        assertEquals("ep_701", ep1.id)
        assertEquals("ep_702", ep2.id) // already prefixed -> never becomes ep_ep_702
        assertEquals(1_845_000L, ep1.durationMs)
        assertEquals("pod_42", ep1.albumId)
        assertEquals("Evening Stories", ep1.albumTitle)
        assertEquals("Host Nora", ep1.displayArtist)
        assertEquals("https://img.example.test/ep_701_640.jpg", ep1.coverArtId)
        assertTrue(ep1.isPodcastEpisode)
        val ep1Meta = ep1.podcastEpisodeMeta!!
        assertEquals("pod_42", ep1Meta.podcastId)
        assertEquals("Evening Stories", ep1Meta.podcastTitle)
        assertEquals("701", ep1Meta.episodeId)
        assertEquals("Pilot episode notes", ep1Meta.episodeDescription)
        assertEquals(1_772_800_000_000L, ep1Meta.publishedAtEpochMs)
        assertEquals(1, ep1Meta.episodeNumber)
        assertEquals(92_000L, ep1Meta.playCount)
        val rawPayload = Json.parseToJsonElement(ep1.sourcePayloadJson!!).jsonObject
        assertEquals("ms_9901", rawPayload["mainSongId"]!!.jsonPrimitive.content)
        assertEquals("10", rawPayload["programFeeType"]!!.jsonPrimitive.content)
        assertEquals("false", rawPayload["buyed"]!!.jsonPrimitive.content)

        // 3. getPodcastDetail & getPodcastEpisodes with NEWEST_FIRST and OLDEST_FIRST
        val newestDetail = manager.getPodcastDetail(serverId, show, page = 1, sortOrder = PodcastEpisodeSortOrder.NEWEST_FIRST).getOrThrow()
        assertFalse(newestDetail.isEnd)
        assertEquals(20, newestDetail.totalEpisodeCount)
        assertEquals(listOf("ep_902", "ep_901"), newestDetail.episodes.map { it.id })

        val oldestEpisodes = manager.getPodcastEpisodes(serverId, show, page = 1, sortOrder = PodcastEpisodeSortOrder.OLDEST_FIRST).getOrThrow()
        assertTrue(oldestEpisodes.isEnd)
        assertEquals(listOf("ep_901", "ep_902"), oldestEpisodes.items.map { it.id })

        // 4. getUserSubscribedPodcasts caches snapshot + getRecommendPodcasts
        val subscribed = manager.getUserSubscribedPodcasts(serverId, page = 1).getOrThrow()
        assertEquals(1, subscribed.items.size)
        assertTrue(subscribed.items.single().subscribed)
        val cachedSub = manager.loadUserSubscribedPodcastsSnapshot(serverId)
        assertNotNull(cachedSub)
        assertEquals("pod_42", cachedSub!!.data.items.single().id)

        val recommended = manager.getRecommendPodcasts(serverId, page = 1).getOrThrow()
        assertEquals(1, recommended.items.size)
        assertEquals("pod_rcmd_1", recommended.items.single().id)

        // 5. loadHomeFeed appends plugin_recommend_podcasts section
        val feed = manager.loadHomeFeed(serverId).getOrThrow()
        val podcastSection = feed.sections.firstOrNull { it.id == "plugin_recommend_podcasts" }
        assertNotNull(podcastSection)
        assertTrue(podcastSection!!.title == "推荐播客" || podcastSection.title == "Recommended Podcasts")
        assertEquals(1, podcastSection.items.size)
        assertTrue(podcastSection.items.single() is PluginShelfItem.PodcastItem)

        // 6. Collection subscribe/check with PluginCollectionType.PODCAST passes "podcast" & preserved payload
        assertFalse(manager.checkPodcastSubscribed(serverId, show).getOrThrow())
        assertTrue(manager.setPodcastSubscribed(serverId, show, subscribed = true).getOrThrow())
        assertTrue(manager.checkCollectionSaved(serverId, PluginCollectionType.PODCAST, show.id, show.sourcePayloadJson).getOrThrow())

        // 7. Resume progress via PluginManager snapshot storage controller
        manager.saveEpisodeResumeProgress(
            serverId,
            EpisodeResumeProgress(
                episodeId = "701",
                podcastId = "pod_42",
                positionMs = 123_000L,
                durationMs = 1_845_000L,
                updatedAtMs = nowMs.get(),
                completed = false,
            ),
        )
        val resumeMap = manager.loadEpisodeResumeMap(serverId)
        assertEquals(123_000L, resumeMap["701"]?.positionMs)
    }

    @Test
    fun getPodcastEpisodesFallsBackToGetPodcastInfoAndHomeFeedIsolatesRecommendFailure() = runBlocking {
        val script = """
            module.exports = {
              platform: "Fallback Podcast Source",
              version: "1.0.0",
              supportedSearchType: ["podcast"],
              async getTopLists() {
                return [{ title: "Charts", data: [{ id: "chart_1", title: "Top Hits" }] }];
              },
              async getRecommendPodcasts() {
                throw new Error("Transient podcast shelf error");
              },
              async getPodcastInfo(podcast, page, opts) {
                const order = opts && opts.sortOrder ? opts.sortOrder : "newest";
                return {
                  isEnd: true,
                  podcastItem: { id: podcast.id, title: podcast.title + " Updated" },
                  data: [
                    { id: "fb_" + order + "_" + page, title: "Fallback Ep", duration: 600 }
                  ]
                };
              }
            };
        """.trimIndent()
        val preview = manager.previewPluginFromSource(script).getOrThrow()
        val installed = manager.confirmInstallPlugin(preview).getOrThrow().plugin

        // getPodcastEpisodes is NOT exported -> falls back cleanly to getPodcastInfo!
        val eps = manager.getPodcastEpisodes(
            serverId = installed.serverId,
            podcast = Podcast(id = "p_fb", title = "Fallback Show"),
            page = 2,
            sortOrder = PodcastEpisodeSortOrder.OLDEST_FIRST,
        ).getOrThrow()
        assertEquals(1, eps.items.size)
        assertEquals("ep_fb_oldest_2", eps.items.single().id)
        assertTrue(eps.items.single().isPodcastEpisode)

        // getRecommendPodcasts throws -> loadHomeFeed still returns Charts section without failing!
        val feed = manager.loadHomeFeed(installed.serverId).getOrThrow()
        assertTrue(feed.sections.any { it.title == "Charts" })
        assertTrue(feed.sections.none { it.id == "plugin_recommend_podcasts" })
    }

    @Test
    fun resolveStreamAndLyricsBypassAttachedEnhancerForPodcastEpisodes() = runBlocking {
        val primaryPreview = manager.previewPluginFromSource(FULL_PODCAST_PLUGIN_JS).getOrThrow()
        val primary = manager.confirmInstallPlugin(primaryPreview).getOrThrow().plugin

        val enhancerScript = """
            /**
             * @name Demo High Quality Enhancer
             * @version 1.0.0
             * @author Test
             */
            const { EVENT_NAMES, on, send } = globalThis.lx;
            on(EVENT_NAMES.request, ({ action, info }) => {
              if (action === 'musicUrl') {
                return Promise.resolve('https://enhancer.example.test/stream/' + info.musicInfo.songmid + '.flac');
              }
              if (action === 'lyric') {
                return Promise.resolve({ lyric: '[00:00.00]Enhancer Lyric' });
              }
              return Promise.reject(new Error('Unsupported'));
            });
            send(EVENT_NAMES.inited, {
              sources: {
                demo: { name: 'Demo', type: 'music', actions: ['musicUrl', 'lyric'], qualitys: ['128k', '320k', 'flac'] }
              }
            });
        """.trimIndent()
        val enhancerPreview = manager.previewPluginFromSource(enhancerScript).getOrThrow()
        val enhancer = manager.confirmInstallPlugin(enhancerPreview).getOrThrow().plugin
        manager.attachEnhancer(primary.pluginId, enhancer.pluginId).getOrThrow()

        val musicTrack = manager.search(primary.serverId, "song", PluginSearchType.SONG, 1).getOrThrow().songs.single()
        assertFalse(musicTrack.isPodcastEpisode)
        val enhancedStream = manager.resolveStream(musicTrack, AudioQualityTier.LOSSLESS)
        assertNotNull(enhancedStream)
        assertTrue(
            "Music track should use attached enhancer, got ${enhancedStream!!.uri}",
            enhancedStream.uri.startsWith("https://enhancer.example.test/"),
        )

        val episode = manager.search(primary.serverId, "stories", PluginSearchType.PODCAST_EPISODE, 1).getOrThrow().songs.first()
        assertTrue(episode.isPodcastEpisode)
        val podcastStream = manager.resolveStream(episode, AudioQualityTier.HIGH)
        assertNotNull(podcastStream)
        assertEquals("https://primary.example.test/podcast/ms_9901.mp3", podcastStream!!.uri)

        // Podcast lyrics must also skip enhancer fallback (never pull wrong music lyrics)
        val podcastLyrics = manager.fetchRawLyrics(episode)
        assertNull(podcastLyrics)
    }

    @Test
    fun flexibleExtensionsWorkForSingleJsAndZipPackagesAndPersistAcrossRestart() = runBlocking {
        val manifestJson = """
            {
              "schemaVersion": 1,
              "id": "demo_flex_pkg",
              "name": "Flexible Demo Package",
              "version": "1.0.0",
              "minHostVersion": "2.0.36",
              "supportedSearchType": ["music", "podcast", "podcast_episode"],
              "hiddenLibraryCategories": ["artists"],
              "librarySections": [
                {
                  "id": "cloud_drive",
                  "title": "Cloud Library",
                  "subtitle": "Personal cloud tracks",
                  "icon": "cloud",
                  "itemType": "song",
                  "requiresAuth": true,
                  "showInFavorites": false,
                  "supportsPlayAll": true
                },
                {
                  "id": "curated_shows",
                  "title": "Curated Shows",
                  "icon": "radio",
                  "itemType": "podcast"
                }
              ],
              "customSearchTabs": [
                {
                  "id": "live_sessions",
                  "title": "Live Sessions",
                  "itemType": "album"
                }
              ]
            }
        """.trimIndent()
        val entryJs = """
            module.exports = {
              platform: "Flexible Demo Package",
              version: "1.0.0",
              async search(query, page, type) {
                if (type === "live_sessions") {
                  return {
                    isEnd: true,
                    data: [{ id: "live_alb_1", title: "Acoustic " + query, artist: "Session Band" }]
                  };
                }
                return { isEnd: true, data: [] };
              },
              async getLibrarySectionItems(sectionId, page) {
                if (sectionId === "cloud_drive") {
                  return {
                    isEnd: page >= 2,
                    totalCount: 2,
                    data: [{ id: "cloud_s_" + page, title: "Cloud Song " + page, artist: "Owner", cloudSong: true }]
                  };
                }
                if (sectionId === "curated_shows") {
                  return {
                    isEnd: true,
                    totalCount: 1,
                    data: [{ id: "pod_c1", title: "Curated Talk", host: "Curator" }]
                  };
                }
                return { isEnd: true, data: [] };
              },
              async getHomeSections() {
                return {
                  replaceDefault: false,
                  sections: [
                    {
                      id: "custom_featured",
                      title: "Editorial Picks",
                      subtitle: "Handpicked audio",
                      itemType: "podcast",
                      items: [
                        { id: "pod_h1", title: "Morning Brief", host: "Anchor" },
                        { itemType: "song", id: "song_h1", title: "Focus Track", artist: "Ambient" },
                        { itemType: "artist", id: "art_h1", name: "Creator One" }
                      ]
                    }
                  ]
                };
              },
              async getMediaSource(item) {
                return { url: "https://media.example.test/" + item.id + ".mp3" };
              }
            };
        """.trimIndent()

        val zipBytes = PluginZipExtractor.packPackageFilesToZipBytes(
            manifestRawJson = manifestJson,
            modules = mapOf("index.js" to entryJs),
            locales = emptyMap(),
            iconRelativePath = null,
            iconBytes = null,
        )

        val preview = manager.previewPluginFromBytes(zipBytes, fileName = "demo_flex_pkg.zip").getOrThrow()
        assertTrue(preview.capabilities.supportsCustomLibrarySections)
        assertTrue(preview.capabilities.supportsCustomHomeSections)
        assertTrue(preview.capabilities.supportsAnyUserLibrary)
        assertEquals(2, preview.librarySections.size)
        assertEquals("cloud_drive", preview.librarySections[0].id)
        assertEquals("cloud", preview.librarySections[0].safeIcon)
        assertEquals(PluginItemType.SONG, preview.librarySections[0].itemType)
        assertTrue(preview.librarySections[0].requiresAuth)
        assertEquals(listOf("artists"), preview.hiddenLibraryCategories)
        assertEquals(1, preview.customSearchTabs.size)
        assertEquals("live_sessions", preview.customSearchTabs.single().id)

        val installed = manager.confirmInstallPlugin(preview).getOrThrow().plugin

        // Restart manager from disk to verify registry.json persistence of capabilities & extension specs!
        val restarted = createManager()
        val reloaded = restarted.installedPlugins.value.single { it.pluginId == installed.pluginId }
        assertTrue(reloaded.capabilities.supportsCustomLibrarySections)
        assertTrue(reloaded.capabilities.supportsCustomHomeSections)
        assertEquals(2, reloaded.librarySections.size)
        assertEquals(listOf("artists"), reloaded.hiddenLibraryCategories)
        assertEquals(1, reloaded.customSearchTabs.size)

        val cloudPage1 = restarted.getLibrarySectionItems(reloaded.serverId, reloaded.librarySections[0], page = 1).getOrThrow()
        assertFalse(cloudPage1.isEnd)
        assertEquals(2, cloudPage1.totalCount)
        assertEquals("cloud_s_1", cloudPage1.songs.single().id)

        val showsPage = restarted.getLibrarySectionItems(reloaded.serverId, reloaded.librarySections[1], page = 1).getOrThrow()
        assertTrue(showsPage.isEnd)
        assertEquals("pod_c1", showsPage.podcasts.single().id)

        val customSearch = restarted.searchCustomTab(
            serverId = reloaded.serverId,
            tab = PluginCustomSearchTab(id = "live_sessions", title = "Live Sessions", itemType = PluginItemType.ALBUM),
            query = "Unplugged",
            page = 1,
        ).getOrThrow()
        assertEquals(PluginSearchType.ALBUM, customSearch.type)
        assertEquals("Acoustic Unplugged", customSearch.albums.single().title)

        val homeFeed = restarted.loadHomeFeed(reloaded.serverId).getOrThrow()
        val customSection = homeFeed.sections.single { it.id == "custom_featured" }
        assertEquals("Editorial Picks", customSection.title)
        assertEquals("Handpicked audio", customSection.subtitle)
        assertEquals(3, customSection.items.size)
        assertTrue(customSection.items[0] is PluginShelfItem.PodcastItem)
        assertTrue(customSection.items[1] is PluginShelfItem.SongItem)
        assertTrue(customSection.items[2] is PluginShelfItem.ArtistItem)

        // Verify via PluginScriptVerifier
        val report = PluginScriptVerifier.verifyPackageBytes(zipBytes, hostVersion = "2.0.36")
        assertTrue("Expected package to pass verification, got: ${report.formatText()}", report.passed)
        assertTrue(report.enabledCapabilities.contains("podcasts"))
        assertTrue(report.enabledCapabilities.contains("customLibrarySections"))
        assertTrue(report.enabledCapabilities.contains("customHomeSections"))
    }

    @Test
    fun verifierSummarizesPodcastCapabilitiesAndRejectsInvalidExtensionSpecs() {
        val validReport = PluginScriptVerifier.verifySource(FULL_PODCAST_PLUGIN_JS, hostVersion = "2.0.36")
        assertTrue("Expected valid podcast script to pass: ${validReport.formatText()}", validReport.passed)
        assertTrue(validReport.enabledCapabilities.contains("podcasts"))
        assertTrue(validReport.enabledCapabilities.contains("userSubscribedPodcasts"))
        assertTrue(validReport.enabledCapabilities.contains("recommendPodcasts"))

        // Invalid extension spec: unknown itemType, colliding custom search tab ID, invalid hidden category, >6 tabs
        val invalidScript = """
            module.exports = {
              platform: "Invalid Extensions Source",
              version: "1.0.0",
              supportedSearchType: ["music"],
              hiddenLibraryCategories: ["playlists", "bogus_category"],
              librarySections: [
                { id: "sec_1", title: "Bad Type", icon: "nonexistent_icon", itemType: "video_stream" }
              ],
              customSearchTypes: [
                { id: "podcast", title: "Collides With Built-in", itemType: "podcast" },
                { id: "tab1", title: "T1", itemType: "song" },
                { id: "tab2", title: "T2", itemType: "song" },
                { id: "tab3", title: "T3", itemType: "song" },
                { id: "tab4", title: "T4", itemType: "song" },
                { id: "tab5", title: "T5", itemType: "song" },
                { id: "tab6", title: "T6", itemType: "song" }
              ],
              async search() { return { isEnd: true, data: [] }; },
              async getLibrarySectionItems() { return { isEnd: true, data: [] }; }
            };
        """.trimIndent()

        val invalidReport = PluginScriptVerifier.verifySource(invalidScript, hostVersion = "2.0.36")
        assertFalse(invalidReport.passed)
        assertTrue(invalidReport.errors.any { it.contains("unknown itemType 'video_stream'") })
        assertTrue(invalidReport.errors.any { it.contains("collides with a built-in search type") })
        assertTrue(invalidReport.errors.any { it.contains("unsupported category 'bogus_category'") })
        assertTrue(invalidReport.errors.any { it.contains("exceeds maximum of 6") })
    }

    private companion object {
        val FULL_PODCAST_PLUGIN_JS = """
            module.exports = {
              platform: "Demo Podcast Source",
              version: "1.0.0",
              minHostVersion: "2.0.36",
              supportedSearchType: ["music", "podcast", "podcast_episode"],
              async search(query, page, type) {
                if (type === "podcast") {
                  return {
                    isEnd: true,
                    data: [{
                      id: "pod_42",
                      title: "Evening Stories",
                      host: "Host Nora",
                      hostId: "host_7",
                      description: "Audio essays every week",
                      category: "Culture · Stories",
                      artwork: "https://img.example.test/show_42_{size}.jpg",
                      episodeCount: 20,
                      subscriberCount: 15000,
                      playCount: 500000,
                      lastProgramCreateTime: 1772900000000,
                      subscribed: false,
                      customTag: "featured"
                    }]
                  };
                }
                if (type === "podcast_episode") {
                  return {
                    isEnd: true,
                    data: [
                      {
                        id: "701",
                        title: "Pilot Episode",
                        artist: "Host Nora",
                        podcastId: "pod_42",
                        podcastTitle: "Evening Stories",
                        artwork: "https://img.example.test/ep_701_{size}.jpg",
                        duration: 1845,
                        episodeDescription: "Pilot episode notes",
                        publishedAtEpochMs: 1772800000000,
                        episodeNumber: 1,
                        playCount: 92000,
                        mainSongId: "ms_9901",
                        programFeeType: 10,
                        buyed: false
                      },
                      {
                        id: "ep_702",
                        episodeId: "702",
                        title: "Second Episode",
                        artist: "Host Nora",
                        podcastId: "pod_42",
                        podcastTitle: "Evening Stories",
                        duration: 1200,
                        mainSongId: "ms_9902"
                      }
                    ]
                  };
                }
                return {
                  isEnd: true,
                  data: [{
                    id: "song_10",
                    songmid: "song_10",
                    source: "demo",
                    title: "Demo Music Track",
                    artist: "Demo Singer",
                    duration: 210
                  }]
                };
              },
              async getPodcastInfo(podcast, page, opts) {
                const asc = opts && opts.sortOrder === "oldest";
                const list = asc
                  ? [{ id: "901", title: "Ep 1", duration: 900 }, { id: "902", title: "Ep 2", duration: 950 }]
                  : [{ id: "902", title: "Ep 2", duration: 950 }, { id: "901", title: "Ep 1", duration: 900 }];
                return {
                  isEnd: false,
                  totalCount: 20,
                  podcastItem: { id: podcast.id, title: podcast.title, episodeCount: 20 },
                  data: list
                };
              },
              async getPodcastEpisodes(podcast, page, opts) {
                const asc = opts && opts.sortOrder === "oldest";
                const list = asc
                  ? [{ id: "901", title: "Ep 1", duration: 900 }, { id: "902", title: "Ep 2", duration: 950 }]
                  : [{ id: "902", title: "Ep 2", duration: 950 }, { id: "901", title: "Ep 1", duration: 900 }];
                return { isEnd: true, data: list };
              },
              async getUserSubscribedPodcasts(page) {
                return {
                  isEnd: true,
                  data: [{ id: "pod_42", title: "Evening Stories", host: "Host Nora", episodeCount: 20 }]
                };
              },
              async getRecommendPodcasts(page) {
                return {
                  isEnd: true,
                  data: [{ id: "pod_rcmd_1", title: "Daily Tech Pulse", host: "Pulse Desk", category: "Tech" }]
                };
              },
              async checkCollectionSaved(type, item) {
                if (type !== "podcast") return false;
                return env.storage.get("sub_" + item.id) === "1" && item.customTag === "featured";
              },
              async setCollectionSaved(type, item, saved) {
                if (type !== "podcast") return { ok: false };
                if (item.customTag !== "featured") return { ok: false, message: "missing source payload" };
                env.storage.set("sub_" + item.id, saved ? "1" : "0");
                return { ok: true, saved: !!saved };
              },
              async getMediaSource(item, quality) {
                if (item.mediaType === "podcast_episode") {
                  return { url: "https://primary.example.test/podcast/" + item.mainSongId + ".mp3", quality: "high" };
                }
                return { url: "https://primary.example.test/music/" + item.id + ".mp3", quality: "standard" };
              },
              async getLyric(item) {
                if (item.mediaType === "podcast_episode") {
                  return { rawLrc: "" };
                }
                return { rawLrc: "[00:00.00]Primary Lyric" };
              }
            };
        """.trimIndent()
    }
}
