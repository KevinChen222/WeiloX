package com.amplayer.navidrome.core.pluginruntime.navidrome

import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.EndpointTlsMode
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerEndpoint
import com.amplayer.navidrome.core.network.ServerEndpointResolver
import com.amplayer.navidrome.core.network.budget.DefaultPerSourceTrafficBudget
import com.amplayer.navidrome.core.network.tls.TofuCertificateRegistry
import com.amplayer.navidrome.core.pluginruntime.adapter.LxEnhancerAdapter
import com.amplayer.navidrome.core.pluginruntime.adapter.MusicFreePluginAdapter
import com.amplayer.navidrome.core.pluginruntime.auth.PluginAuthCoordinator
import com.amplayer.navidrome.core.pluginruntime.cache.PluginSnapshotCacheStore
import com.amplayer.navidrome.core.pluginruntime.http.OkHttpPluginHttpProxy
import com.amplayer.navidrome.core.pluginruntime.manager.DefaultPluginInstanceNetworkRegistrar
import com.amplayer.navidrome.core.pluginruntime.manager.DefaultPluginManager
import com.amplayer.navidrome.core.pluginruntime.pkg.PluginCodeBundle
import com.amplayer.navidrome.core.pluginruntime.pkg.PluginZipExtractor
import com.amplayer.navidrome.core.pluginruntime.sandbox.InProcessQuickJsEngine
import com.amplayer.navidrome.core.pluginruntime.sandbox.ServerEndpointSandboxBridge
import com.amplayer.navidrome.core.pluginruntime.security.PluginCookieJarRegistry
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedFileStore
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedStorage
import com.amplayer.navidrome.core.pluginruntime.security.PluginSecretCipher
import com.amplayer.navidrome.core.pluginruntime.security.PluginUserVariablesStore
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.CatalogSyncPageRequest
import com.amplayer.navidrome.core.source.CatalogSyncScope
import com.amplayer.navidrome.core.source.PluginEffectiveNetworkPolicyRegistry
import com.amplayer.navidrome.core.source.PluginEndpointListCodec
import com.amplayer.navidrome.core.source.PluginEndpointListConfig
import com.amplayer.navidrome.core.source.PluginPlaylistReplaceRequest
import com.amplayer.navidrome.core.source.PluginSavePlayQueueRequest
import com.amplayer.navidrome.core.source.StreamPurpose
import com.amplayer.navidrome.core.source.StreamResolutionHints
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Targeted regression suite covering `plugins/navidrome` error propagation, playlist mutation
 * guards, and cold-cache OpenSubsonic capability probing.
 */
class NavidromePluginHardeningE2eTest {

    private lateinit var tempDir: File
    private lateinit var encryptedStorage: PluginEncryptedStorage
    private lateinit var jsEngine: InProcessQuickJsEngine
    private lateinit var musicFreeAdapter: MusicFreePluginAdapter
    private lateinit var manager: DefaultPluginManager
    private lateinit var navidromeZipBytes: ByteArray
    private lateinit var navidromeBundle: PluginCodeBundle

    private val passThroughCipher = object : PluginSecretCipher {
        override fun encrypt(plaintext: String): String = plaintext
        override fun decrypt(ciphertext: String): String = ciphertext
    }

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("navidrome_hardening_").toFile()
        val extracted = PluginZipExtractor.extractFromDirectory(resolveNavidromePluginDir())
        navidromeZipBytes = extracted.rawZipBytes
        navidromeBundle = PluginCodeBundle(
            entryCode = extracted.modules[extracted.entryModulePath].orEmpty(),
            entryModulePath = extracted.entryModulePath,
            packageModules = extracted.modules,
        )

        val tofuRegistry = TofuCertificateRegistry()
        val endpointResolver = ServerEndpointResolver()
        val trafficBudget = DefaultPerSourceTrafficBudget()
        val effectivePolicyRegistry = PluginEffectiveNetworkPolicyRegistry()
        val fileStore = PluginEncryptedFileStore(File(tempDir, "plugins"), passThroughCipher)
        val cookieJarRegistry = PluginCookieJarRegistry(fileStore)
        val userVarsStore = PluginUserVariablesStore(fileStore)
        encryptedStorage = PluginEncryptedStorage(fileStore)
        val snapshotCache = PluginSnapshotCacheStore(File(tempDir, "snapshots"))

        val httpProxy = OkHttpPluginHttpProxy(
            cookieJarRegistry = cookieJarRegistry,
            allowLoopbackForTests = true,
            certificateRegistry = tofuRegistry,
            endpointResolver = endpointResolver,
            perSourceTrafficBudget = trafficBudget,
        )
        val sandboxBridge = ServerEndpointSandboxBridge(
            endpointResolver = endpointResolver,
            certificateRegistry = tofuRegistry,
        )
        jsEngine = InProcessQuickJsEngine(
            httpProxy = httpProxy,
            endpointContextProvider = sandboxBridge,
            endpointOutcomeReporter = sandboxBridge,
        )
        musicFreeAdapter = MusicFreePluginAdapter(
            jsEngine = jsEngine,
            encryptedStorage = encryptedStorage,
            httpProxy = httpProxy,
        )
        val lxAdapter = LxEnhancerAdapter(
            jsEngine = jsEngine,
            encryptedStorage = encryptedStorage,
        )
        val authCoordinator = PluginAuthCoordinator(
            adapter = musicFreeAdapter,
            fileStore = fileStore,
            cookieJarRegistry = cookieJarRegistry,
            userVariablesStore = userVarsStore,
        )
        val registrar = DefaultPluginInstanceNetworkRegistrar(
            certificateRegistry = tofuRegistry,
            endpointResolver = endpointResolver,
            httpProxy = httpProxy,
            effectivePolicyRegistry = effectivePolicyRegistry,
            perSourceTrafficBudget = trafficBudget,
        )
        manager = DefaultPluginManager(
            fileStore = fileStore,
            jsEngine = jsEngine,
            httpProxy = httpProxy,
            musicFreeAdapter = musicFreeAdapter,
            lxEnhancerAdapter = lxAdapter,
            authCoordinator = authCoordinator,
            snapshotCacheStore = snapshotCache,
            encryptedStorage = encryptedStorage,
            networkRegistrar = registrar,
        )
    }

    @After
    fun tearDown() {
        runCatching { jsEngine.close() }
        runCatching { tempDir.deleteRecursively() }
    }

    @Test
    fun `getHomeSections and getArtistSections propagate server errors instead of swallowing into empty sections`() =
        runBlocking {
            MockOpenSubsonicServer(serverLabel = "err").use { server ->
                installNavidromePackage()
                val inst = createConnectedInstance(server, "err")
                val source = requireNotNull(manager.getSource(inst.serverId))

                // Baseline healthy call succeeds with sections.
                val healthyHome = source.loadHomeFeed().getOrThrow()
                assertTrue("Expected non-empty home sections when healthy", healthyHome.sections.isNotEmpty())

                // Simulate server outage (HTTP 500 across all sub-requests): plugin getHomeSections hook
                // must throw instead of silently returning { sections: [] }.
                server.failAllWithStatus = 500
                val userVars = mapOf(
                    "endpoints" to PluginEndpointListCodec.encode(
                        PluginEndpointListConfig(
                            endpoints = listOf(
                                ServerEndpoint(
                                    id = "lan-err",
                                    label = "lan-err",
                                    url = server.baseUrl,
                                    allowInsecureHttp = true,
                                    tlsMode = EndpointTlsMode.SYSTEM_DEFAULT,
                                ),
                            ),
                        ),
                    ),
                    "authMode" to "token_salt",
                    "username" to server.expectedUsername,
                    "password" to server.expectedPassword,
                )
                val failedHome = runCatching {
                    musicFreeAdapter.callMethod(
                        pluginId = inst.pluginId,
                        scriptCode = navidromeBundle.entryCode,
                        userVariables = userVars,
                        methodPath = "getHomeSections",
                        args = JsonArray(emptyList()),
                        codeBundle = navidromeBundle,
                    )
                }
                assertTrue("getHomeSections must throw when all sub-requests error", failedHome.isFailure)

                val failedArtistSections = source.getArtistSections(
                    Artist(id = "err-art-1", serverId = inst.serverId, name = "Artist 1"),
                )
                assertTrue("getArtistSections must fail when all sub-requests error", failedArtistSections.isFailure)
            }
        }

    @Test
    fun `playlist mutation guards enforce ownership on deletePlaylist and replacePlaylistTracks`() = runBlocking {
        MockOpenSubsonicServer(serverLabel = "guard").use { server ->
            server.playlists["guard-pl-foreign"] = MockOpenSubsonicServer.MockPlaylist(
                id = "guard-pl-foreign",
                name = "Foreign List",
                owner = "other_user",
                isPublic = false,
                songIds = mutableListOf("guard-song-1"),
            )
            installNavidromePackage()
            val inst = createConnectedInstance(server, "guard")
            val source = requireNotNull(manager.getSource(inst.serverId))
            val songs = source.syncCatalogPage(CatalogSyncPageRequest(scope = CatalogSyncScope.SONGS)).getOrThrow().songs
            val foreignPlaylist = Playlist(
                id = "guard-pl-foreign",
                serverId = inst.serverId,
                name = "Foreign List",
                owner = "other_user",
                isPublic = false,
            )

            // deletePlaylist must refuse deleting a playlist owned by another user.
            val deleteForeign = source.deletePlaylist(foreignPlaylist)
            assertTrue("deletePlaylist must reject non-owner playlist", deleteForeign.isFailure)
            assertTrue("Foreign playlist must still exist on server", "guard-pl-foreign" in server.playlists)

            // replacePlaylistTracks must refuse replacing a playlist owned by another user.
            val replaceForeign = source.replacePlaylistTracks(
                playlist = foreignPlaylist,
                songs = listOf(songs.first()),
                request = PluginPlaylistReplaceRequest(isPrivate = true, enforcePrivateLock = false),
            )
            assertTrue("replacePlaylistTracks must reject non-owner playlist", replaceForeign.isFailure)
            assertEquals(listOf("guard-song-1"), server.playlists["guard-pl-foreign"]?.songIds)

            // removeSongsFromPlaylist must reject out-of-bounds or negative songIndexes before calling updatePlaylist.
            val ownPlaylist = Playlist(
                id = "guard-pl-1",
                serverId = inst.serverId,
                name = "Favorites (guard)",
                owner = server.expectedUsername,
                isPublic = false,
            )
            server.recordedCalls.clear()
            val outOfBounds = source.removeSongsFromPlaylist(ownPlaylist, listOf(songs.first()), songIndexes = listOf(99))
            assertTrue("Out-of-bounds songIndex must be rejected", outOfBounds.isFailure)
            val negativeIndex = source.removeSongsFromPlaylist(ownPlaylist, listOf(songs.first()), songIndexes = listOf(-1))
            assertTrue("Negative songIndex must be rejected", negativeIndex.isFailure)
            assertFalse(
                "Invalid songIndexes must fail before issuing updatePlaylist",
                server.recordedCalls.any { it.endpoint == "updatePlaylist" },
            )
        }
    }

    @Test
    fun `queue and media endpoints probe capabilities lazily when capability cache is cold`() = runBlocking {
        MockOpenSubsonicServer(serverLabel = "caps").use { server ->
            installNavidromePackage()
            val inst = createConnectedInstance(server, "caps")
            val source = requireNotNull(manager.getSource(inst.serverId))
            val songs = source.syncCatalogPage(CatalogSyncPageRequest(scope = CatalogSyncScope.SONGS)).getOrThrow().songs

            // Wipe cached capabilities to simulate cold start / cache expiry before queue operations.
            encryptedStorage.remove(inst.pluginId, "navidrome_caps_v1")
            server.recordedCalls.clear()
            server.savedQueueUsedIndexEndpoint = false

            assertTrue(
                source.savePlayQueue(
                    PluginSavePlayQueueRequest(
                        songs = listOf(songs[0], songs[1]),
                        currentSongId = songs[1].id,
                        currentIndex = 1,
                        positionMs = 4_200L,
                    ),
                ).getOrThrow(),
            )
            assertTrue(
                "savePlayQueue must probe getOpenSubsonicExtensions on cold cache",
                server.recordedCalls.any { it.endpoint == "getOpenSubsonicExtensions" },
            )
            assertTrue("Expected index-based queue endpoint after capability probe", server.savedQueueUsedIndexEndpoint)

            // Wipe again and verify getPlayQueue probes capabilities lazily too.
            encryptedStorage.remove(inst.pluginId, "navidrome_caps_v1")
            server.recordedCalls.clear()
            val queue = requireNotNull(source.getPlayQueue().getOrThrow())
            assertEquals(2, queue.entries.size)
            assertTrue(
                "getPlayQueue must probe getOpenSubsonicExtensions on cold cache",
                server.recordedCalls.any { it.endpoint == "getOpenSubsonicExtensions" },
            )

            // Wipe again and verify resolveStream probes capabilities so supportsTranscodeOffsetSeek is accurate.
            encryptedStorage.remove(inst.pluginId, "navidrome_caps_v1")
            server.recordedCalls.clear()
            val media = manager.resolveStream(
                song = songs[0],
                qualityTier = AudioQualityTier.LOSSLESS,
                hints = StreamResolutionHints(purpose = StreamPurpose.PLAY, forceRefresh = true),
            )
            assertNotNull(media)
            assertTrue("Expected supportsTranscodeOffsetSeek == true after cold probe", media!!.supportsTranscodeOffsetSeek)
            assertTrue(
                "getMediaSource must probe getOpenSubsonicExtensions on cold cache",
                server.recordedCalls.any { it.endpoint == "getOpenSubsonicExtensions" },
            )
        }
    }

    private suspend fun installNavidromePackage() {
        manager.installFromZipBytes(
            rawZipBytes = navidromeZipBytes,
            srcUrl = null,
            autoCreateInstance = false,
        ).getOrThrow()
    }

    private suspend fun createConnectedInstance(server: MockOpenSubsonicServer, instanceId: String) =
        manager.createInstance(
            packageId = "weilox.navidrome",
            instanceName = "Navidrome ($instanceId)",
            instanceId = instanceId,
            initialUserVariables = mapOf(
                "endpoints" to PluginEndpointListCodec.encode(
                    PluginEndpointListConfig(
                        endpoints = listOf(
                            ServerEndpoint(
                                id = "lan-$instanceId",
                                label = "lan-$instanceId",
                                url = server.baseUrl,
                                allowInsecureHttp = true,
                                tlsMode = EndpointTlsMode.SYSTEM_DEFAULT,
                            ),
                        ),
                    ),
                ),
                "authMode" to "token_salt",
                "username" to server.expectedUsername,
                "password" to server.expectedPassword,
            ),
        ).getOrThrow()

    private fun resolveNavidromePluginDir(): File {
        val candidates = listOf(
            File("plugins/navidrome"),
            File("../plugins/navidrome"),
            File("../../plugins/navidrome"),
        )
        return candidates.firstOrNull { File(it, "plugin.json").isFile }
            ?: error("Could not locate plugins/navidrome from cwd=${File(".").absolutePath}")
    }
}
