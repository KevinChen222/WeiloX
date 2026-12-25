package com.amplayer.navidrome.core.pluginruntime

import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.pluginruntime.adapter.LxEnhancerAdapter
import com.amplayer.navidrome.core.pluginruntime.adapter.MusicFreePluginAdapter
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
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.PluginCatalogPage
import com.amplayer.navidrome.core.source.PluginCollectionType
import com.amplayer.navidrome.core.source.PluginHomeShelfFeed
import com.amplayer.navidrome.core.source.PluginHomeShelfSection
import com.amplayer.navidrome.core.source.PluginPlaylistCreateRequest
import com.amplayer.navidrome.core.source.PluginRecommendTagGroups
import com.amplayer.navidrome.core.source.PluginSearchType
import com.amplayer.navidrome.core.source.PluginShelfItem
import com.amplayer.navidrome.core.source.PluginUserPlaylistsPage
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicLong
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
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

class Stage2ManagerAndCacheSplitTest {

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

    private val nowMs = AtomicLong(1_780_000_000_000L)

    @Before
    fun setUp() {
        filesRootDir = Files.createTempDirectory("stage2_plugin_files_").toFile()
        cacheRootDir = Files.createTempDirectory("stage2_plugin_cache_").toFile()
        cipher = AesGcmJvmPluginSecretCipher()
        fileStore = PluginEncryptedFileStore(rootDir = filesRootDir, cipher = cipher)
        cookieRegistry = PluginCookieJarRegistry(fileStore)
        varsStore = PluginUserVariablesStore(fileStore)
        encryptedStorage = PluginEncryptedStorage(fileStore)
        httpProxy = OkHttpPluginHttpProxy(cookieRegistry, allowLoopbackForTests = true)
        engine = InProcessQuickJsEngine(httpProxy = httpProxy)
        mfAdapter = MusicFreePluginAdapter(
            jsEngine = engine,
            encryptedStorage = encryptedStorage,
            hostVersionProvider = { "2.0.36" },
        )
        lxAdapter = LxEnhancerAdapter(
            jsEngine = engine,
            encryptedStorage = encryptedStorage,
        )
        authCoordinator = PluginAuthCoordinator(
            adapter = mfAdapter,
            fileStore = fileStore,
            cookieJarRegistry = cookieRegistry,
            userVariablesStore = varsStore,
        )
        snapshotStore = PluginSnapshotCacheStore(
            rootDir = File(cacheRootDir, PluginSnapshotCacheStore.SNAPSHOT_DIR_NAME),
            clockMs = nowMs::get,
        )
        manager = newManager()
    }

    @After
    fun tearDown() {
        engine.close()
        filesRootDir.deleteRecursively()
        cacheRootDir.deleteRecursively()
    }

    private fun newManager(
        customSnapshotStore: PluginSnapshotCacheStore = snapshotStore,
    ): DefaultPluginManager = DefaultPluginManager(
        fileStore = fileStore,
        jsEngine = engine,
        httpProxy = httpProxy,
        musicFreeAdapter = mfAdapter,
        lxEnhancerAdapter = lxAdapter,
        authCoordinator = authCoordinator,
        snapshotCacheStore = customSnapshotStore,
        encryptedStorage = encryptedStorage,
        clockMs = nowMs::get,
    )

    @Test
    fun `lazy PluginPackageStorage boots with 0 cached JS bundles and trimMemory evicts inactive bundles and snapshots`() =
        runBlocking {
            val jsPreview = manager.previewPluginFromSource(buildSimplePrimaryJs("Lazy JS")).getOrThrow()
            val jsInstalled = manager.confirmInstallPlugin(jsPreview).getOrThrow().plugin

            val zipBytes = buildModularZipPackage(
                id = "lazy_zip_pkg",
                name = "Lazy Zip",
                includeTopLists = true,
            )
            val zipPreview = manager.previewPluginFromBytes(zipBytes, fileName = "lazy_zip_pkg.zip").getOrThrow()
            val zipInstalled = manager.confirmInstallPlugin(zipPreview).getOrThrow().plugin

            val lxPreview = manager.previewPluginFromSource(buildLxEnhancerJs()).getOrThrow()
            val lxInstalled = manager.confirmInstallPlugin(lxPreview).getOrThrow().plugin
            manager.attachEnhancer(jsInstalled.pluginId, lxInstalled.pluginId).getOrThrow()

            // Cold boot over existing registry.json v5: 0 JS/module bundles loaded into main-process RAM!
            val coldSnapshotStore = PluginSnapshotCacheStore(
                rootDir = File(cacheRootDir, PluginSnapshotCacheStore.SNAPSHOT_DIR_NAME),
                clockMs = nowMs::get,
            )
            val coldManager = newManager(customSnapshotStore = coldSnapshotStore)
            assertEquals(3, coldManager.installedPlugins.value.size)
            assertEquals(2, coldManager.sources.value.size)
            assertEquals(0, coldManager.cachedCodeBundleCountForTest)

            // Lazy disk load on first execution for each plugin
            val jsSongs = coldManager.search(jsInstalled.serverId, "hello", PluginSearchType.SONG, 1)
                .getOrThrow()
                .songs
            assertEquals(1, jsSongs.size)
            assertTrue(coldManager.isCodeBundleCachedForTest(jsInstalled.pluginId))
            assertFalse(coldManager.isCodeBundleCachedForTest(zipInstalled.pluginId))

            val zipSongs = coldManager.search(zipInstalled.serverId, "world", PluginSearchType.SONG, 1)
                .getOrThrow()
                .songs
            assertEquals(1, zipSongs.size)
            assertTrue(coldManager.isCodeBundleCachedForTest(zipInstalled.pluginId))

            // Populate snapshot slots for both plugins
            val jsFeed = PluginHomeShelfFeed(
                sections = persistentListOf(
                    PluginHomeShelfSection(
                        id = "s1",
                        title = "JS Shelf",
                        items = persistentListOf(PluginShelfItem.SongItem(jsSongs.single())),
                    ),
                ),
            )
            val zipFeed = PluginHomeShelfFeed(
                sections = persistentListOf(
                    PluginHomeShelfSection(
                        id = "s2",
                        title = "ZIP Shelf",
                        items = persistentListOf(PluginShelfItem.SongItem(zipSongs.single())),
                    ),
                ),
            )
            coldManager.saveHomeFeedSnapshot(jsInstalled.serverId, jsFeed)
            coldManager.saveHomeFeedSnapshot(zipInstalled.serverId, zipFeed)
            assertEquals(2, coldSnapshotStore.inMemorySlotCount)

            // trimMemory(keepActivePluginId = jsInstalled.pluginId) evicts zipInstalled JS bundle & snapshot memory slot
            coldManager.trimMemory(keepActivePluginId = jsInstalled.pluginId)
            assertTrue(coldManager.isCodeBundleCachedForTest(jsInstalled.pluginId))
            assertFalse(coldManager.isCodeBundleCachedForTest(zipInstalled.pluginId))
            assertEquals(1, coldSnapshotStore.inMemorySlotCount)

            // Disk snapshot for zipInstalled remains intact and transparently reloads on next read
            val reloadedZipFeed = coldManager.loadHomeFeedSnapshot(zipInstalled.serverId)
            assertNotNull(reloadedZipFeed)
            assertEquals("ZIP Shelf", reloadedZipFeed!!.data.sections.single().title)

            // Switching active source to non-plugin (null / Subsonic) evicts all JS bundles & snapshot memory slots
            coldManager.onActiveSourceSwitched(nextServerId = null)
            assertEquals(0, coldManager.cachedCodeBundleCountForTest)
            assertEquals(0, coldSnapshotStore.inMemorySlotCount)

            // Subsequent call on zipInstalled lazily re-hydrates bundle from disk without data loss
            val zipTopLists = coldManager.getTopLists(zipInstalled.serverId).getOrThrow()
            assertEquals("Zip Charts", zipTopLists.single().title)
            assertTrue(coldManager.isCodeBundleCachedForTest(zipInstalled.pluginId))

            // Backup export works even immediately after full trimMemory()
            coldManager.trimMemory(keepActivePluginId = null)
            assertEquals(0, coldManager.cachedCodeBundleCountForTest)
            val backup = coldManager.exportBackupManifest(includeLocalScripts = true)
            assertNotNull(backup.first { it.pluginId == jsInstalled.pluginId }.localScriptSource)
            assertNotNull(backup.first { it.pluginId == zipInstalled.pluginId }.localPackageBase64)
        }

    @Test
    fun `unified registry migration re-inspects both SINGLE_JS and ZIP_PACKAGE and fills legacy capability defaults`() =
        runBlocking {
            val jsInstalled = manager.confirmInstallPlugin(
                manager.previewPluginFromSource(buildSimplePrimaryJs("Legacy Mig JS", includeTopLists = true)).getOrThrow(),
            ).getOrThrow().plugin
            val zipInstalled = manager.confirmInstallPlugin(
                manager.previewPluginFromBytes(
                    buildModularZipPackage(id = "legacy_mig_zip", name = "Legacy Mig ZIP", includeTopLists = true),
                    fileName = "legacy_mig_zip.zip",
                ).getOrThrow(),
            ).getOrThrow().plugin

            // Downgrade registry.json to version 4 with stale supportsTopLists=false and omitted supportsDownload/supportsPreload
            val downgradedJson = """
                {
                  "version": 4,
                  "plugins": [
                    {
                      "pluginId": "${jsInstalled.pluginId}",
                      "name": "Legacy Mig JS",
                      "kind": "PRIMARY",
                      "enabled": true,
                      "packageFormat": "SINGLE_JS",
                      "capabilities": {
                        "playbackBackendMode": "UNKNOWN_FUTURE_MODE",
                        "supportsSearch": true,
                        "supportsTopLists": false
                      }
                    },
                    {
                      "pluginId": "${zipInstalled.pluginId}",
                      "name": "Legacy Mig ZIP",
                      "kind": "PRIMARY",
                      "enabled": true,
                      "packageFormat": "ZIP_PACKAGE",
                      "packageFileCount": 2,
                      "capabilities": {
                        "supportsSearch": true,
                        "supportsTopLists": false
                      }
                    }
                  ]
                }
            """.trimIndent()
            fileStore.writePlainText("registry.json", downgradedJson)

            val migratedManager = newManager()
            val initialJsCaps = migratedManager.capabilitiesFor(jsInstalled.serverId)!!
            assertTrue(initialJsCaps.supportsDownload)
            assertTrue(initialJsCaps.supportsPreload)

            migratedManager.awaitRegistryMigration()

            val postJsCaps = migratedManager.capabilitiesFor(jsInstalled.serverId)!!
            val postZipCaps = migratedManager.capabilitiesFor(zipInstalled.serverId)!!
            assertTrue(postJsCaps.supportsTopLists)
            assertTrue(postZipCaps.supportsTopLists)

            val persistedRoot = Json.parseToJsonElement(fileStore.readPlainText("registry.json")!!).jsonObject
            assertEquals(6, persistedRoot["version"]!!.jsonPrimitive.int)
        }

    @Test
    fun `ManagedPluginMusicSource invalidates snapshots on write mutations gates unsupported methods and checks lxSource`() =
        runBlocking {
            val preview = manager.previewPluginFromSource(buildMutableLibraryJs()).getOrThrow()
            val installed = manager.confirmInstallPlugin(preview).getOrThrow().plugin
            val serverId = installed.serverId
            val source = manager.getSource(serverId)!!

            // 1. Uniform capability gating when supportsRecommendSheets / supportsTopLists / supportsImportLink are false:
            //    evict bundle first and verify zero JS bundle reload / zero QuickJS execution!
            manager.trimMemory(keepActivePluginId = null)
            assertFalse(manager.isCodeBundleCachedForTest(installed.pluginId))
            assertFalse(source.capabilities.supportsRecommendSheets)
            assertFalse(source.capabilities.supportsTopLists)
            assertFalse(source.capabilities.supportsImportLink)
            assertEquals(PluginRecommendTagGroups(), source.getRecommendSheetTags().getOrThrow())
            assertTrue(source.getRecommendSheetsByTag(null, 1).getOrThrow().items.isEmpty())
            assertTrue(source.getTopLists().getOrThrow().isEmpty())
            assertTrue(source.importMusicSheet("https://example.com/p/1").isFailure)
            assertTrue(source.importMusicItem("https://example.com/s/1").isFailure)
            assertFalse(manager.isCodeBundleCachedForTest(installed.pluginId))

            // 2. Write-through snapshot invalidation on playlist, song-like, and collection-save mutations
            val samplePlaylist = Playlist(
                id = "pl_100",
                serverId = serverId,
                name = "My List",
                songCount = 1,
                durationSec = 200,
            )
            val sampleSong = Song(
                id = "song_100",
                serverId = serverId,
                title = "Track 100",
                displayArtist = "Artist",
                albumTitle = "Album",
                albumId = "alb_100",
                artistId = "art_100",
                durationMs = 200_000L,
            )
            val sampleAlbum = Album(
                id = "alb_100",
                serverId = serverId,
                title = "Album 100",
                displayArtist = "Artist",
                artistId = "art_100",
                songCount = 1,
                durationSec = 200,
            )
            val sampleArtist = Artist(id = "art_100", serverId = serverId, name = "Artist 100")
            val samplePodcast = Podcast(id = "pod_100", title = "Pod 100", host = "Host", serverId = serverId)

            val playlistsSnapshot = PluginUserPlaylistsPage(
                created = persistentListOf(samplePlaylist),
                page = 1,
                isEnd = true,
            )
            manager.saveUserPlaylistsSnapshot(serverId, playlistsSnapshot)
            manager.recordRecentlyPlayedItem(serverId, PluginShelfItem.PlaylistItem(samplePlaylist))
            assertNotNull(manager.loadUserPlaylistsSnapshot(serverId))
            assertEquals(1, manager.loadRecentlyPlayedItems(serverId)!!.data.size)

            source.createPlaylist(PluginPlaylistCreateRequest(title = "Created")).getOrThrow()
            assertNull(manager.loadUserPlaylistsSnapshot(serverId))

            manager.saveUserPlaylistsSnapshot(serverId, playlistsSnapshot)
            source.renamePlaylist(samplePlaylist, "Renamed").getOrThrow()
            assertNull(manager.loadUserPlaylistsSnapshot(serverId))

            manager.saveUserPlaylistsSnapshot(serverId, playlistsSnapshot)
            source.addSongsToPlaylist(samplePlaylist, listOf(sampleSong)).getOrThrow()
            assertNull(manager.loadUserPlaylistsSnapshot(serverId))

            manager.saveUserPlaylistsSnapshot(serverId, playlistsSnapshot)
            source.removeSongsFromPlaylist(samplePlaylist, listOf(sampleSong)).getOrThrow()
            assertNull(manager.loadUserPlaylistsSnapshot(serverId))

            manager.saveUserPlaylistsSnapshot(serverId, playlistsSnapshot)
            source.reorderPlaylistTracks(samplePlaylist, 0, 1).getOrThrow()
            assertNull(manager.loadUserPlaylistsSnapshot(serverId))

            manager.saveUserPlaylistsSnapshot(serverId, playlistsSnapshot)
            source.deletePlaylist(samplePlaylist).getOrThrow()
            assertNull(manager.loadUserPlaylistsSnapshot(serverId))
            assertTrue(manager.loadRecentlyPlayedItems(serverId)!!.data.isEmpty())

            manager.saveUserLikedSongsSnapshot(
                serverId,
                PluginCatalogPage(items = persistentListOf(sampleSong), page = 1, isEnd = true),
            )
            assertNotNull(manager.loadUserLikedSongsSnapshot(serverId))
            source.setSongLiked(sampleSong, liked = true).getOrThrow()
            assertNull(manager.loadUserLikedSongsSnapshot(serverId))

            manager.saveUserSavedAlbumsSnapshot(
                serverId,
                PluginCatalogPage(items = persistentListOf(sampleAlbum), page = 1, isEnd = true),
            )
            manager.saveUserFollowedArtistsSnapshot(
                serverId,
                PluginCatalogPage(items = persistentListOf(sampleArtist), page = 1, isEnd = true),
            )
            manager.saveUserSubscribedPodcastsSnapshot(
                serverId,
                PluginCatalogPage(items = persistentListOf(samplePodcast), page = 1, isEnd = true),
            )
            source.setCollectionSaved(PluginCollectionType.ALBUM, sampleAlbum.id, saved = true).getOrThrow()
            assertNull(manager.loadUserSavedAlbumsSnapshot(serverId))
            source.setCollectionSaved(PluginCollectionType.ARTIST, sampleArtist.id, saved = true).getOrThrow()
            assertNull(manager.loadUserFollowedArtistsSnapshot(serverId))
            source.setPodcastSubscribed(samplePodcast, subscribed = false).getOrThrow()
            assertNull(manager.loadUserSubscribedPodcastsSnapshot(serverId))

            // 3. Attached LX enhancer quality resolution returns primary-only tiers when explicit lxSource mismatches
            val lxInstalled = manager.confirmInstallPlugin(
                manager.previewPluginFromSource(buildLxEnhancerJs()).getOrThrow(),
            ).getOrThrow().plugin
            manager.attachEnhancer(installed.pluginId, lxInstalled.pluginId).getOrThrow()
            val refreshedSource = manager.getSource(serverId)!!

            val mismatchedSong = sampleSong.copy(sourcePayloadJson = """{"id":"100","lxSource":"tx"}""")
            assertEquals(
                listOf(AudioQualityTier.STANDARD),
                refreshedSource.getAvailableQualities(mismatchedSong).getOrThrow(),
            )

            val matchedSong = sampleSong.copy(sourcePayloadJson = """{"id":"100","lxSource":"kw"}""")
            assertEquals(
                listOf(AudioQualityTier.HI_RES, AudioQualityTier.LOSSLESS, AudioQualityTier.STANDARD),
                refreshedSource.getAvailableQualities(matchedSong).getOrThrow(),
            )
        }

    @Test
    fun `per-plugin locks in PluginUserVariablesStore and PluginEncryptedStorage handle parallel multi-plugin writes`() =
        runBlocking {
            coroutineScope {
                val jobs = (1..16).map { workerIdx ->
                    async(Dispatchers.IO) {
                        val pluginId = "conc_plugin_${workerIdx % 8}"
                        varsStore.mergeVariables(
                            pluginId,
                            mapOf(
                                "k_$workerIdx" to "v_$workerIdx",
                                "shared" to "val_$workerIdx",
                            ),
                        )
                        encryptedStorage.set(pluginId, "slot_$workerIdx", JsonPrimitive("payload_$workerIdx"))
                        assertEquals("payload_$workerIdx", encryptedStorage.getString(pluginId, "slot_$workerIdx"))
                    }
                }
                jobs.awaitAll()
            }
            encryptedStorage.flushAll()

            val reloadedVars = PluginUserVariablesStore(fileStore)
            val reloadedStorage = PluginEncryptedStorage(fileStore)
            for (i in 0 until 8) {
                val pluginId = "conc_plugin_$i"
                assertTrue(reloadedVars.getVariables(pluginId).isNotEmpty())
                val matchingWorkers = (1..16).filter { it % 8 == i }
                for (w in matchingWorkers) {
                    assertEquals("payload_$w", reloadedStorage.getString(pluginId, "slot_$w"))
                }
            }
        }

    private fun buildSimplePrimaryJs(
        platformName: String,
        includeTopLists: Boolean = false,
    ): String {
        val topListsSnippet = if (includeTopLists) {
            """
            async getTopLists() {
              return [{ title: "JS Charts", data: [{ id: "top_1", title: "Hot 100" }] }];
            },
            """.trimIndent()
        } else {
            ""
        }
        return """
            module.exports = {
              platform: "$platformName",
              version: "1.0.0",
              supportedSearchType: ["music"],
              async search(query, page, type) {
                return {
                  isEnd: true,
                  data: [{ id: "s_" + query, title: "Song " + query, artist: "Tester", album: "Demo" }]
                };
              },
              $topListsSnippet
              async getMediaSource(item, quality) {
                return { url: "https://cdn.example.com/" + item.id + ".mp3" };
              }
            };
        """.trimIndent()
    }

    private fun buildModularZipPackage(
        id: String,
        name: String,
        includeTopLists: Boolean,
    ): ByteArray {
        val manifest = """
            {
              "manifestVersion": 1,
              "id": "$id",
              "name": "$name",
              "version": "1.2.0",
              "kind": "primary",
              "main": "index.js"
            }
        """.trimIndent()
        val helperJs = """
            module.exports = {
              makeTrack(q) {
                return { id: "zip_" + q, title: "Zip " + q, artist: "PkgArtist", album: "PkgAlbum" };
              }
            };
        """.trimIndent()
        val topListsMethod = if (includeTopLists) {
            """
            async getTopLists() {
              return [{ title: "Zip Charts", data: [{ id: "ztop_1", title: "Zip Top 50" }] }];
            },
            """.trimIndent()
        } else {
            ""
        }
        val indexJs = """
            const helper = require("./lib/helper");
            module.exports = {
              platform: "$name",
              version: "1.2.0",
              supportedSearchType: ["music"],
              async search(query, page, type) {
                return { isEnd: true, data: [helper.makeTrack(query)] };
              },
              $topListsMethod
              async getMediaSource(item, quality) {
                return { url: "https://cdn.example.com/" + item.id + ".flac" };
              }
            };
        """.trimIndent()
        return PluginZipExtractor.packPackageFilesToZipBytes(
            manifestRawJson = manifest,
            modules = linkedMapOf(
                "plugin.json" to manifest,
                "index.js" to indexJs,
                "lib/helper.js" to helperJs,
            ),
            locales = emptyMap(),
            iconRelativePath = null,
            iconBytes = null,
        )
    }

    private fun buildMutableLibraryJs(): String = """
        module.exports = {
          platform: "Mutable Lib Source",
          version: "1.0.0",
          supportedSearchType: ["music"],
          async search(query, page, type) {
            return { isEnd: true, data: [] };
          },
          async getMediaSource(item, quality) {
            return { url: "https://cdn.example.com/" + item.id + ".mp3" };
          },
          async getAvailableQualities(item) {
            return ["standard"];
          },
          async getUserPlaylists(page) {
            return { isEnd: true, created: [], collected: [] };
          },
          async getUserLikedSongs(page) {
            return { isEnd: true, data: [] };
          },
          async getUserSavedAlbums(page) {
            return { isEnd: true, data: [] };
          },
          async getUserFollowedArtists(page) {
            return { isEnd: true, data: [] };
          },
          async getUserSubscribedPodcasts(page) {
            return { isEnd: true, data: [] };
          },
          async setSongLiked(item, liked) {
            return true;
          },
          async setCollectionSaved(type, id, saved) {
            return true;
          },
          async createPlaylist(req) {
            return { id: "pl_new", title: (req && (req.name || req.title)) || "New" };
          },
          async deletePlaylist(sheet) {
            return true;
          },
          async addSongsToPlaylist(sheet, tracks) {
            return true;
          },
          async removeSongsFromPlaylist(sheet, tracks) {
            return true;
          },
          async renamePlaylist(sheet, title) {
            return { id: sheet.id, title: title };
          },
          async reorderPlaylistTracks(sheet, fromIdx, toIdx) {
            return true;
          }
        };
    """.trimIndent()

    private fun buildLxEnhancerJs(): String = """
        /*!
         * @name Stage2KwEnhancer
         * @description KW-only Hi-Res enhancer
         * @version 1.0.0
         * @author Tester
         */
        const { EVENT_NAMES, on, send } = globalThis.lx;
        on(EVENT_NAMES.request, ({ source, action, info }) => {
          return Promise.resolve("https://lx.example.com/" + source + "/" + info.type + ".flac");
        });
        send(EVENT_NAMES.inited, {
          openDevTools: false,
          sources: {
            kw: {
              name: "KW",
              type: "music",
              actions: ["musicUrl"],
              qualitys: ["128k", "flac", "flac24bit"]
            }
          }
        });
    """.trimIndent()
}
