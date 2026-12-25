package com.amplayer.navidrome.core.pluginruntime.navidrome

import com.amplayer.navidrome.core.model.AlbumListType
import com.amplayer.navidrome.core.model.EndpointNetworkScope
import com.amplayer.navidrome.core.model.EndpointProbeStatus
import com.amplayer.navidrome.core.model.EndpointRouteMode
import com.amplayer.navidrome.core.model.EndpointTlsMode
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerEndpoint
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.network.PluginCoverArtUrlResolver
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
import com.amplayer.navidrome.core.pluginruntime.pkg.PluginZipExtractor
import com.amplayer.navidrome.core.pluginruntime.sandbox.InProcessQuickJsEngine
import com.amplayer.navidrome.core.pluginruntime.sandbox.ServerEndpointSandboxBridge
import com.amplayer.navidrome.core.pluginruntime.security.PluginCookieJarRegistry
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedFileStore
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedStorage
import com.amplayer.navidrome.core.pluginruntime.security.PluginSecretCipher
import com.amplayer.navidrome.core.pluginruntime.security.PluginUserVariablesStore
import com.amplayer.navidrome.core.pluginruntime.verifier.PluginContractTestRunner
import com.amplayer.navidrome.core.pluginruntime.verifier.PluginScriptVerifier
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.CatalogSyncPageRequest
import com.amplayer.navidrome.core.source.CatalogSyncScope
import com.amplayer.navidrome.core.source.HostAccessDecision
import com.amplayer.navidrome.core.source.INTERNAL_PLUGIN_SERVER_ID_HEADER
import com.amplayer.navidrome.core.source.PluginEffectiveNetworkPolicyRegistry
import com.amplayer.navidrome.core.source.PluginEndpointListCodec
import com.amplayer.navidrome.core.source.PluginEndpointListConfig
import com.amplayer.navidrome.core.source.PluginPlaylistCreateRequest
import com.amplayer.navidrome.core.source.PluginPlaylistMetadataPatch
import com.amplayer.navidrome.core.source.PluginPlaylistReplaceRequest
import com.amplayer.navidrome.core.source.PluginRandomSongsRequest
import com.amplayer.navidrome.core.source.PluginSavePlayQueueRequest
import com.amplayer.navidrome.core.source.PluginScrobbleItem
import com.amplayer.navidrome.core.source.PluginScrobbleRequest
import com.amplayer.navidrome.core.source.PluginShareCreateOptions
import com.amplayer.navidrome.core.source.PluginShareTargetType
import com.amplayer.navidrome.core.source.PluginVariableType
import com.amplayer.navidrome.core.source.StreamPurpose
import com.amplayer.navidrome.core.source.StreamResolutionHints
import com.amplayer.navidrome.core.source.StreamTranscodeHint
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestRunStatus
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * End-to-end JVM verification of `plugins/navidrome/` running inside the real QuickJS sandbox
 * wired to [OkHttpPluginHttpProxy], [TofuCertificateRegistry], [ServerEndpointResolver],
 * [DefaultPerSourceTrafficBudget], [PluginEffectiveNetworkPolicyRegistry],
 * [DefaultPluginInstanceNetworkRegistrar], [ServerEndpointSandboxBridge], and [DefaultPluginManager]
 * against live [MockOpenSubsonicServer] instances (HTTP LAN and self-signed HTTPS TOFU).
 */
class NavidromePluginMockWebServerE2eTest {

    private lateinit var tempDir: File
    private lateinit var tofuRegistry: TofuCertificateRegistry
    private lateinit var endpointResolver: ServerEndpointResolver
    private lateinit var trafficBudget: DefaultPerSourceTrafficBudget
    private lateinit var effectivePolicyRegistry: PluginEffectiveNetworkPolicyRegistry
    private lateinit var fileStore: PluginEncryptedFileStore
    private lateinit var encryptedStorage: PluginEncryptedStorage
    private lateinit var httpProxy: OkHttpPluginHttpProxy
    private lateinit var jsEngine: InProcessQuickJsEngine
    private lateinit var manager: DefaultPluginManager
    private lateinit var navidromeDir: File
    private lateinit var navidromeZipBytes: ByteArray

    private val passThroughCipher = object : PluginSecretCipher {
        override fun encrypt(plaintext: String): String = plaintext
        override fun decrypt(ciphertext: String): String = ciphertext
    }

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("navidrome_e2e_").toFile()
        navidromeDir = resolveNavidromePluginDir()
        navidromeZipBytes = PluginZipExtractor.extractFromDirectory(navidromeDir).rawZipBytes

        tofuRegistry = TofuCertificateRegistry()
        endpointResolver = ServerEndpointResolver()
        trafficBudget = DefaultPerSourceTrafficBudget()
        effectivePolicyRegistry = PluginEffectiveNetworkPolicyRegistry()

        fileStore = PluginEncryptedFileStore(File(tempDir, "plugins"), passThroughCipher)
        val cookieJarRegistry = PluginCookieJarRegistry(fileStore)
        val userVarsStore = PluginUserVariablesStore(fileStore)
        encryptedStorage = PluginEncryptedStorage(fileStore)
        val snapshotCache = PluginSnapshotCacheStore(File(tempDir, "snapshots"))

        httpProxy = OkHttpPluginHttpProxy(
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
        val musicFreeAdapter = MusicFreePluginAdapter(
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
    fun `verifyDirectory and testPluginContract pass on navidrome plugin with zero allowedHosts warnings`() {
        val report = PluginScriptVerifier.verifyDirectory(navidromeDir)
        assertTrue("Expected PASS, got:\n${report.formatText()}", report.passed)
        assertTrue("Expected 0 errors, got: ${report.errors}", report.errors.isEmpty())
        assertTrue(
            "Expected 0 allowedHosts warnings, got: ${report.warnings}",
            report.warnings.none { it.contains("allowedHosts", ignoreCase = true) },
        )
        val preview = requireNotNull(report.preview)
        assertEquals("weilox.navidrome", preview.pluginId)
        assertTrue("supportsMultiInstance must be true", preview.supportsMultiInstance)
        assertTrue("deriveHostsFromEndpointVariables must be true", preview.networkPolicy.deriveHostsFromEndpointVariables)
        val epVar = preview.authSpec.userVariables.firstOrNull { it.key == "endpoints" }
        assertNotNull("endpoints userVariable missing", epVar)
        assertEquals(PluginVariableType.ENDPOINT_LIST, epVar?.effectiveType)
        assertNotNull("endpointListSpec should be preserved from plugin.json", epVar?.endpointListSpec)

        val contractReport = PluginContractTestRunner.runDirectory(navidromeDir)
        assertEquals(
            "Expected contract SUCCEEDED:\n${PluginContractTestRunner.formatTextSummary(contractReport)}",
            PluginTestRunStatus.SUCCEEDED,
            contractReport.status,
        )
        assertEquals(0, contractReport.failedSteps)
    }

    @Test
    fun `token_salt and api_key auth negotiate formPost with zero plaintext password leakage`() = runBlocking {
        MockOpenSubsonicServer(serverLabel = "auth").use { server ->
            installNavidromePackage()
            val inst = manager.createInstance(
                packageId = "weilox.navidrome",
                instanceName = "Auth Server",
                instanceId = "auth",
                initialUserVariables = mapOf(
                    "endpoints" to encodeSingleEndpoint(server.baseUrl, id = "lan", allowInsecureHttp = true),
                    "authMode" to "token_salt",
                    "username" to server.expectedUsername,
                    "password" to server.expectedPassword,
                ),
            ).getOrThrow()

            assertTrue("token_salt login must succeed", inst.authState.loggedIn)
            assertEquals(server.expectedUsername, inst.authState.account?.nickname)

            // Subsequent call should automatically use POST formPost once capabilities are cached.
            val source = requireNotNull(manager.getSource(inst.serverId))
            val folders = source.getMusicFolders().getOrThrow()
            assertEquals(2, folders.size)

            val folderCall = server.recordedCalls.last { it.endpoint == "getMusicFolders" }
            assertEquals("Expected formPost negotiation to switch to POST", "POST", folderCall.method)
            assertTrue(
                "Expected application/x-www-form-urlencoded",
                folderCall.contentType?.contains("application/x-www-form-urlencoded", ignoreCase = true) == true,
            )

            // Verify zero plaintext password `p=` anywhere across every recorded call.
            for (call in server.recordedCalls) {
                assertTrue("Plaintext p= must never be sent: $call", call.param("p") == null)
                assertFalse("Raw password must not appear in URL path", call.rawPath.contains(server.expectedPassword))
                if (call.endpoint != "getOpenSubsonicExtensions") {
                    assertTrue("Salt must be >= 12 chars", (call.param("s")?.length ?: 0) >= 12)
                    assertNotNull("MD5 token t= required", call.param("t"))
                }
            }

            // Switch to api_key authentication mode and verify /rest/tokenInfo + apiKey= param.
            server.recordedCalls.clear()
            val apiKeyState = manager.saveUserVariables(
                inst.pluginId,
                mapOf(
                    "endpoints" to encodeSingleEndpoint(server.baseUrl, id = "lan", allowInsecureHttp = true),
                    "authMode" to "api_key",
                    "apiKey" to server.expectedApiKey,
                ),
            ).getOrThrow()
            assertTrue("api_key login must succeed", apiKeyState.loggedIn)
            assertEquals(server.expectedUsername, apiKeyState.account?.nickname)
            val pingCall = server.recordedCalls.last { it.endpoint == "ping" }
            assertEquals(server.expectedApiKey, pingCall.param("apiKey"))
            assertTrue(server.recordedCalls.none { it.param("p") != null })
        }
    }

    @Test
    fun `multi-endpoint failover and host-side CERT_UNTRUSTED enforcement before and after TOFU pin`() = runBlocking {
        // Part 1: HTTP multi-endpoint failover (primary 503 -> secondary 200)
        MockOpenSubsonicServer(serverLabel = "primary", failAllWithStatus = 503).use { primary ->
            MockOpenSubsonicServer(serverLabel = "backup").use { backup ->
                installNavidromePackage()
                val multiEpJson = PluginEndpointListCodec.encode(
                    PluginEndpointListConfig(
                        routeMode = EndpointRouteMode.AUTO,
                        endpoints = listOf(
                            ServerEndpoint(
                                id = "ep-primary",
                                label = "Primary",
                                url = primary.baseUrl,
                                allowInsecureHttp = true,
                                networkScope = EndpointNetworkScope.ANY,
                            ),
                            ServerEndpoint(
                                id = "ep-backup",
                                label = "Backup",
                                url = backup.baseUrl,
                                allowInsecureHttp = true,
                                networkScope = EndpointNetworkScope.ANY,
                            ),
                        ),
                    ),
                )
                val inst = manager.createInstance(
                    packageId = "weilox.navidrome",
                    instanceName = "Failover",
                    instanceId = "failover",
                    initialUserVariables = mapOf(
                        "endpoints" to multiEpJson,
                        "authMode" to "token_salt",
                        "username" to backup.expectedUsername,
                        "password" to backup.expectedPassword,
                    ),
                ).getOrThrow()

                assertTrue("Failover login must succeed via backup", inst.authState.loggedIn)
                assertTrue("Primary should have been attempted first", primary.recordedCalls.isNotEmpty())
                assertTrue("Backup should have served request", backup.recordedCalls.any { it.endpoint == "ping" })

                val routeState = endpointResolver.routeRuntimeStates.value[inst.serverId]
                assertNotNull("Route state should be tracked", routeState)
                assertEquals(EndpointProbeStatus.UNREACHABLE, routeState?.endpointHealth?.get("ep-primary")?.status)
                assertEquals(EndpointProbeStatus.REACHABLE, routeState?.endpointHealth?.get("ep-backup")?.status)
            }
        }

        // Part 2: Self-signed HTTPS TOFU rejection before pin, then success after pin
        MockOpenSubsonicServer(serverLabel = "tofu", useTls = true).use { tlsServer ->
            val expectedPin = requireNotNull(tlsServer.certSha256)
            val inst = manager.createInstance(
                packageId = "weilox.navidrome",
                instanceName = "TLS Home",
                instanceId = "tls",
            ).getOrThrow()

            val unpinnedVars = mapOf(
                "endpoints" to PluginEndpointListCodec.encode(
                    PluginEndpointListConfig(
                        endpoints = listOf(
                            ServerEndpoint(
                                id = "ep-tls",
                                label = "HTTPS",
                                url = tlsServer.baseUrl,
                                allowInsecureHttp = false,
                                tlsMode = EndpointTlsMode.SYSTEM_DEFAULT,
                            ),
                        ),
                    ),
                ),
                "authMode" to "token_salt",
                "username" to tlsServer.expectedUsername,
                "password" to tlsServer.expectedPassword,
            )
            // saveUserVariables calls refreshAuthStatus; untrusted self-signed cert must be rejected by host TLS!
            val unpinnedResult = manager.saveUserVariables(inst.pluginId, unpinnedVars)
            val failedOrNotLoggedIn = unpinnedResult.isFailure || !unpinnedResult.getOrThrow().loggedIn
            assertTrue("Unpinned self-signed TLS must not succeed", failedOrNotLoggedIn)
            assertTrue(
                "Unpinned self-signed TLS data calls must fail",
                requireNotNull(manager.getSource(inst.serverId)).getMusicFolders().isFailure,
            )
            assertTrue("Unpinned TLS server must receive 0 authenticated ping calls", tlsServer.recordedCalls.isEmpty())

            val tlsHealth = endpointResolver.routeRuntimeStates.value[inst.serverId]?.endpointHealth?.get("ep-tls")
            assertEquals(
                "Host OkHttpPluginHttpProxy must record CERT_UNTRUSTED",
                EndpointProbeStatus.CERT_UNTRUSTED,
                tlsHealth?.status,
            )
            assertEquals(expectedPin, tlsHealth?.untrustedCertFingerprint)

            // Now save pinned SHA-256 fingerprint via userVariables -> DefaultPluginInstanceNetworkRegistrar updates TOFU registry!
            val pinnedVars = mapOf(
                "endpoints" to PluginEndpointListCodec.encode(
                    PluginEndpointListConfig(
                        endpoints = listOf(
                            ServerEndpoint(
                                id = "ep-tls",
                                label = "HTTPS",
                                url = tlsServer.baseUrl,
                                allowInsecureHttp = false,
                                tlsMode = EndpointTlsMode.PINNED_SHA256,
                                pinnedCertSha256 = expectedPin,
                            ),
                        ),
                    ),
                ),
                "authMode" to "token_salt",
                "username" to tlsServer.expectedUsername,
                "password" to tlsServer.expectedPassword,
            )
            val pinnedState = manager.saveUserVariables(inst.pluginId, pinnedVars).getOrThrow()
            assertTrue("Pinned self-signed HTTPS must succeed", pinnedState.loggedIn)
            assertTrue(
                "HTTPS server must have received ping",
                tlsServer.recordedCalls.any { it.endpoint == "ping" },
            )
        }
    }

    @Test
    fun `getCoverArt opaque coverArtId, multi-candidate cache, invalidation, and getMediaSource PLAY and DOWNLOAD`() = runBlocking {
        MockOpenSubsonicServer(serverLabel = "media1").use { s1 ->
            MockOpenSubsonicServer(serverLabel = "media2").use { s2 ->
                installNavidromePackage()
                val dualEndpoints = PluginEndpointListCodec.encode(
                    PluginEndpointListConfig(
                        endpoints = listOf(
                            ServerEndpoint(id = "ep-1", url = s1.baseUrl, allowInsecureHttp = true),
                            ServerEndpoint(id = "ep-2", url = s2.baseUrl, allowInsecureHttp = true),
                        ),
                    ),
                )
                val inst = manager.createInstance(
                    packageId = "weilox.navidrome",
                    instanceName = "Media",
                    instanceId = "media",
                    initialUserVariables = mapOf(
                        "endpoints" to dualEndpoints,
                        "authMode" to "token_salt",
                        "username" to s1.expectedUsername,
                        "password" to s1.expectedPassword,
                    ),
                ).getOrThrow()
                val source = requireNotNull(manager.getSource(inst.serverId))

                // 1. Opaque coverArtId preserved because supportsCoverArtResolution == true
                val songsPage = source.syncCatalogPage(CatalogSyncPageRequest(scope = CatalogSyncScope.SONGS)).getOrThrow()
                val song = songsPage.songs.first()
                assertEquals("mf-media1-1", song.coverArtId)

                // 2. Multi-candidate getCoverArt + PluginCoverArtCache + PluginCoverArtUrlResolver
                val coverCandidates1 = manager.resolveArtworkCandidates(inst.serverId, "al-media1-1", 512)
                assertEquals(2, coverCandidates1.size)
                assertEquals("ep-1", coverCandidates1[0].endpointId)
                assertEquals("ep-2", coverCandidates1[1].endpointId)
                assertTrue(coverCandidates1[0].url.contains("/rest/getCoverArt"))
                assertTrue(coverCandidates1[0].url.contains("id=al-media1-1"))
                assertTrue(coverCandidates1[0].url.contains("size=512"))
                assertNotEquals(
                    "Each endpoint candidate must use a fresh salt",
                    coverCandidates1[0].url.substringAfter("s=").substringBefore('&'),
                    coverCandidates1[1].url.substringAfter("s=").substringBefore('&'),
                )

                // Second call hits PluginCoverArtCache (exact same cached URLs)
                val resolvedMediaUrls = PluginCoverArtUrlResolver.resolveCandidates(
                    serverId = inst.serverId,
                    coverArtId = "al-media1-1",
                    sizePx = 512,
                    artworkUrlResolver = manager,
                )
                assertEquals(2, resolvedMediaUrls.size)
                assertEquals(coverCandidates1[0].url, resolvedMediaUrls[0].url)
                assertEquals(coverCandidates1[1].url, resolvedMediaUrls[1].url)
                assertEquals(inst.serverId.value, resolvedMediaUrls[0].headers[INTERNAL_PLUGIN_SERVER_ID_HEADER])

                // Invalidation forces fresh generation with new salt
                manager.invalidateCoverArtForServer(inst.serverId)
                val coverCandidatesAfterInvalidate = manager.resolveArtworkCandidates(inst.serverId, "al-media1-1", 512)
                assertNotEquals(coverCandidates1[0].url, coverCandidatesAfterInvalidate[0].url)

                // 3. getMediaSource PLAY (raw + transcode + timeOffset) & DOWNLOAD + fallbackCandidates
                val rawStream = requireNotNull(
                    manager.resolveStream(
                        song = song,
                        qualityTier = AudioQualityTier.LOSSLESS,
                        hints = StreamResolutionHints(purpose = StreamPurpose.PLAY, forceRefresh = true),
                    ),
                )
                assertTrue(rawStream.uri.contains("/rest/stream"))
                assertTrue(rawStream.uri.contains("format=raw"))
                assertTrue(rawStream.uri.contains("maxBitRate=0"))
                assertEquals("ep-1", rawStream.endpointId)
                assertEquals(1, rawStream.fallbackCandidates.size)
                assertEquals("ep-2", rawStream.fallbackCandidates[0].endpointId)
                assertTrue(rawStream.supportsTranscodeOffsetSeek)

                val transcodeStream = requireNotNull(
                    manager.resolveStream(
                        song = song,
                        qualityTier = AudioQualityTier.STANDARD,
                        hints = StreamResolutionHints(
                            purpose = StreamPurpose.PLAY,
                            forceRefresh = true,
                            transcodeProfile = StreamTranscodeHint(
                                format = "mp3",
                                maxBitRateKbps = 192,
                                isOriginalStream = false,
                            ),
                            timeOffsetSec = 42,
                            estimateContentLength = true,
                        ),
                    ),
                )
                assertTrue(transcodeStream.uri.contains("/rest/stream"))
                assertTrue(transcodeStream.uri.contains("format=mp3"))
                assertTrue(transcodeStream.uri.contains("maxBitRate=192"))
                assertTrue(transcodeStream.uri.contains("timeOffset=42"))
                assertTrue(transcodeStream.uri.contains("estimateContentLength=true"))

                val downloadStream = requireNotNull(
                    manager.resolveStream(
                        song = song,
                        qualityTier = AudioQualityTier.LOSSLESS,
                        hints = StreamResolutionHints(
                            purpose = StreamPurpose.DOWNLOAD,
                            forceRefresh = true,
                            transcodeProfile = StreamTranscodeHint(
                                format = "raw",
                                maxBitRateKbps = 0,
                                isOriginalStream = true,
                            ),
                        ),
                    ),
                )
                assertTrue("DOWNLOAD original must use /rest/download", downloadStream.uri.contains("/rest/download"))
                assertEquals(1, downloadStream.fallbackCandidates.size)
                assertTrue(downloadStream.fallbackCandidates[0].uri.contains("/rest/download"))
            }
        }
    }

    @Test
    fun `syncCatalogPage covers all 6 scopes, getMusicFolders, getGenres, and getLyric v2 v1 legacy`() = runBlocking {
        MockOpenSubsonicServer(serverLabel = "sync").use { server ->
            installNavidromePackage()
            val inst = createConnectedInstance(server, "sync")
            val source = requireNotNull(manager.getSource(inst.serverId))

            // getMusicFolders & getGenres
            assertEquals(2, source.getMusicFolders().getOrThrow().size)
            assertEquals(2, source.getGenres().getOrThrow().size)

            // 1. ARTISTS
            val artistsPage = source.syncCatalogPage(CatalogSyncPageRequest(scope = CatalogSyncScope.ARTISTS)).getOrThrow()
            assertEquals(2, artistsPage.artists.size)
            assertTrue(artistsPage.isEnd)

            // 2. ALBUMS (paginated limit=2 -> 2 then 1)
            val albPage1 = source.syncCatalogPage(
                CatalogSyncPageRequest(scope = CatalogSyncScope.ALBUMS, limit = 2),
            ).getOrThrow()
            assertEquals(2, albPage1.albums.size)
            assertFalse(albPage1.isEnd)
            assertEquals("2", albPage1.nextCursor)
            val albPage2 = source.syncCatalogPage(
                CatalogSyncPageRequest(scope = CatalogSyncScope.ALBUMS, cursor = albPage1.nextCursor, limit = 2),
            ).getOrThrow()
            assertEquals(1, albPage2.albums.size)
            assertTrue(albPage2.isEnd)

            // 3. SONGS (paginated limit=2 -> 2 then 1)
            val songPage1 = source.syncCatalogPage(
                CatalogSyncPageRequest(scope = CatalogSyncScope.SONGS, limit = 2),
            ).getOrThrow()
            assertEquals(2, songPage1.songs.size)
            assertFalse(songPage1.isEnd)
            val songPage2 = source.syncCatalogPage(
                CatalogSyncPageRequest(scope = CatalogSyncScope.SONGS, cursor = songPage1.nextCursor, limit = 2),
            ).getOrThrow()
            assertEquals(1, songPage2.songs.size)
            assertTrue(songPage2.isEnd)

            // 4. PLAYLISTS
            val playlistsPage = source.syncCatalogPage(CatalogSyncPageRequest(scope = CatalogSyncScope.PLAYLISTS)).getOrThrow()
            assertTrue(playlistsPage.playlists.size >= 2)

            // 5. STARRED
            val starredPage = source.syncCatalogPage(CatalogSyncPageRequest(scope = CatalogSyncScope.STARRED)).getOrThrow()
            assertEquals(1, starredPage.starred?.songs?.size)
            assertEquals(1, starredPage.starred?.albums?.size)
            assertEquals(1, starredPage.starred?.artists?.size)

            // 6. ALBUM_LIST
            val albumListPage = source.syncCatalogPage(
                CatalogSyncPageRequest(
                    scope = CatalogSyncScope.ALBUM_LIST,
                    albumListType = AlbumListType.NEWEST,
                    limit = 10,
                ),
            ).getOrThrow()
            assertEquals(3, albumListPage.albums.size)

            // Lyrics: v2 enhanced UTF-8 byte-slice cues + agents + translation
            val song = songPage1.songs.first()
            val v2Lyrics = requireNotNull(manager.fetchRawLyrics(song))
            assertEquals("Top-level offsetMs must be 0 when structuredTracks carry per-track offsetMs", 0L, v2Lyrics.offsetMs)
            assertEquals(2, v2Lyrics.structuredTracks.size)
            val primaryTrack = v2Lyrics.structuredTracks[0]
            assertEquals(-150L, primaryTrack.offsetMs)
            assertEquals("zh", primaryTrack.lang)
            assertEquals(3, primaryTrack.lines.size)
            // Line 0: UTF-8 byte slice "你好 " + "world"
            assertEquals(2, primaryTrack.lines[0].words.size)
            assertEquals("你好 ", primaryTrack.lines[0].words[0].text)
            assertEquals("world", primaryTrack.lines[0].words[1].text)
            assertEquals("main", primaryTrack.lines[0].voiceAgent)
            // Line 1 & 2 sorted by voice priority: secondary ("v2") before bg ("__nd_bg__|v1")
            assertEquals("secondary", primaryTrack.lines[1].voiceAgent)
            assertEquals("bg", primaryTrack.lines[2].voiceAgent)
            assertEquals("translation", v2Lyrics.structuredTracks[1].kind)

            // Lyrics: v1 fallback when server rejects enhanced=true with HTTP 400
            server.rejectEnhancedLyricsParam = true
            val v1Lyrics = requireNotNull(manager.fetchRawLyrics(song))
            assertEquals(1, v1Lyrics.structuredTracks.size)
            assertEquals("V1 fallback line 1", v1Lyrics.structuredTracks[0].lines[0].text)

            // Lyrics: legacy /rest/getLyrics fallback when getLyricsBySongId returns 404
            server.rejectLyricsBySongIdWith404 = true
            val legacyLyrics = requireNotNull(manager.fetchRawLyrics(song))
            assertTrue(legacyLyrics.rawLrc?.contains("Legacy line one") == true)
        }
    }

    @Test
    fun `parity hooks cover scrobble, playQueue, rating, radio, playlist CRUD with privacy lock, and shares`() = runBlocking {
        MockOpenSubsonicServer(serverLabel = "ops").use { server ->
            installNavidromePackage()
            val inst = createConnectedInstance(server, "ops")
            val source = requireNotNull(manager.getSource(inst.serverId))
            val songs = source.syncCatalogPage(CatalogSyncPageRequest(scope = CatalogSyncScope.SONGS)).getOrThrow().songs
            val song1 = songs[0]
            val song2 = songs[1]

            // Scrobble
            assertTrue(
                source.scrobble(
                    PluginScrobbleRequest(
                        items = listOf(PluginScrobbleItem(song = song1, playedAtEpochMs = 1_700_000_000_000L)),
                        submission = true,
                    ),
                ).getOrThrow(),
            )
            assertEquals(1, server.recordedScrobbles.size)
            assertEquals(listOf(song1.id), server.recordedScrobbles.first()["id"])
            assertEquals(listOf("1700000000000"), server.recordedScrobbles.first()["time"])
            assertEquals(listOf("true"), server.recordedScrobbles.first()["submission"])

            // Play queue (indexBasedQueue)
            assertTrue(
                source.savePlayQueue(
                    PluginSavePlayQueueRequest(
                        songs = listOf(song1, song2),
                        currentSongId = song2.id,
                        currentIndex = 1,
                        positionMs = 54_321L,
                    ),
                ).getOrThrow(),
            )
            assertTrue("Expected savePlayQueueByIndex endpoint", server.savedQueueUsedIndexEndpoint)
            val remoteQueue = requireNotNull(source.getPlayQueue().getOrThrow())
            assertEquals(1, remoteQueue.currentIndex)
            assertEquals(54_321L, remoteQueue.positionMs)
            assertEquals(2, remoteQueue.entries.size)

            // Rating & Radio
            assertTrue(source.setSongRating(song1, 5).getOrThrow())
            assertEquals(5, server.ratingsBySongId[song1.id])
            assertEquals(2, source.getSimilarSongs(song1, 10).getOrThrow().size)
            assertEquals(2, source.getRandomSongs(PluginRandomSongsRequest(size = 10)).getOrThrow().size)

            // Playlist CRUD + updatePlaylistMetadata + replacePlaylistTracks privacy lock
            val created = source.createPlaylist(
                PluginPlaylistCreateRequest(
                    title = "Daily Private",
                    description = "Hidden mix",
                    isPrivate = true,
                    initialSongs = listOf(song1),
                ),
            ).getOrThrow()
            assertEquals("Daily Private", created.name)
            assertFalse(created.isPublic)

            source.addSongsToPlaylist(created, listOf(song2)).getOrThrow()
            assertEquals(listOf(song1.id, song2.id), server.playlists[created.id]?.songIds)

            source.removeSongsFromPlaylist(created, listOf(song1)).getOrThrow()
            assertEquals(listOf(song2.id), server.playlists[created.id]?.songIds)

            val updatedMeta = source.updatePlaylistMetadata(
                playlist = created,
                patch = PluginPlaylistMetadataPatch(title = "Daily Private v2", description = "Updated desc", isPrivate = true),
            ).getOrThrow()
            assertEquals("Daily Private v2", updatedMeta.name)
            assertEquals("Updated desc", server.playlists[created.id]?.comment)

            // replacePlaylistTracks with enforcePrivateLock = true succeeds on private playlist
            val replaced = source.replacePlaylistTracks(
                playlist = updatedMeta,
                songs = listOf(song1, song2),
                request = PluginPlaylistReplaceRequest(isPrivate = true, enforcePrivateLock = true),
            ).getOrThrow()
            assertEquals(2, replaced.songs.size)

            // replacePlaylistTracks with enforcePrivateLock = true REFUSES public playlist
            val publicPlaylist = Playlist(
                id = "ops-pl-public",
                serverId = inst.serverId,
                name = "Public Mix (ops)",
                isPublic = true,
            )
            val publicOverwriteResult = source.replacePlaylistTracks(
                playlist = publicPlaylist,
                songs = listOf(song1),
                request = PluginPlaylistReplaceRequest(isPrivate = true, enforcePrivateLock = true),
            )
            assertTrue("Public playlist overwrite must be rejected", publicOverwriteResult.isFailure)

            // If server flips playlist public on replace, plugin must relock to private and throw
            server.forceReplacedPlaylistPublic = true
            val flippedResult = source.replacePlaylistTracks(
                playlist = updatedMeta,
                songs = listOf(song1),
                request = PluginPlaylistReplaceRequest(isPrivate = true, enforcePrivateLock = true),
            )
            assertTrue("Server-flipped public playlist must fail", flippedResult.isFailure)
            assertFalse("Playlist must be forced back to private", server.playlists[created.id]?.isPublic == true)
            server.forceReplacedPlaylistPublic = false

            source.deletePlaylist(updatedMeta).getOrThrow()
            assertFalse(created.id in server.playlists)

            // Shares CRUD
            val shareLink = requireNotNull(
                source.getShareLink(
                    targetType = PluginShareTargetType.SONG,
                    targetId = song1.id,
                    options = PluginShareCreateOptions(description = "Check this track"),
                ).getOrThrow(),
            )
            assertTrue(shareLink.url.startsWith("https://share.example.test/ops/"))
            val allShares = source.listShares().getOrThrow()
            val createdShare = allShares.firstOrNull { it.url == shareLink.url }
            assertNotNull("Created share must appear in listShares", createdShare)
            assertTrue(source.deleteShare(createdShare!!.id).getOrThrow())
            assertTrue(source.listShares().getOrThrow().none { it.id == createdShare.id })
        }
    }

    @Test
    fun `two multi-instance navidrome instances home and office are completely isolated`() = runBlocking {
        MockOpenSubsonicServer(
            serverLabel = "home",
            expectedUsername = "alice",
            expectedPassword = "home-secret-password",
            hostOverride = "127.0.0.1",
        ).use { homeServer ->
            MockOpenSubsonicServer(
                serverLabel = "office",
                expectedUsername = "bob",
                expectedPassword = "office-secret-password",
                hostOverride = "localhost",
            ).use { officeServer ->
                installNavidromePackage()
                assertEquals(1, manager.installedPackages.value.size)

                val homeInst = createConnectedInstance(homeServer, "home")
                val officeInst = createConnectedInstance(officeServer, "office")

                assertEquals(1, manager.installedPackages.value.size)
                assertEquals(2, manager.installedPlugins.value.size)
                assertEquals("weilox.navidrome@home", homeInst.pluginId)
                assertEquals("weilox.navidrome@office", officeInst.pluginId)
                assertEquals("weilox.navidrome", homeInst.packageId)
                assertEquals("weilox.navidrome", officeInst.packageId)
                assertEquals("alice", homeInst.authState.account?.nickname)
                assertEquals("bob", officeInst.authState.account?.nickname)

                // Verify distinct catalog results from separate servers
                val homeSource = requireNotNull(manager.getSource(homeInst.serverId))
                val officeSource = requireNotNull(manager.getSource(officeInst.serverId))
                val homeArtists = homeSource.syncCatalogPage(CatalogSyncPageRequest(scope = CatalogSyncScope.ARTISTS)).getOrThrow().artists
                val officeArtists = officeSource.syncCatalogPage(CatalogSyncPageRequest(scope = CatalogSyncScope.ARTISTS)).getOrThrow().artists
                assertTrue(homeArtists.all { it.name.contains("(home)") })
                assertTrue(officeArtists.all { it.name.contains("(office)") })

                // Verify per-instance dynamic host allowlist isolation (127.0.0.1 vs localhost)
                val homePolicy = requireNotNull(effectivePolicyRegistry.get(homeInst.pluginId))
                val officePolicy = requireNotNull(effectivePolicyRegistry.get(officeInst.pluginId))
                assertEquals(HostAccessDecision.ALLOWED, homePolicy.checkHostAccess("127.0.0.1"))
                assertEquals(HostAccessDecision.BLOCKED_NOT_IN_ALLOWLIST, homePolicy.checkHostAccess("localhost"))
                assertEquals(HostAccessDecision.ALLOWED, officePolicy.checkHostAccess("localhost"))
                assertEquals(HostAccessDecision.BLOCKED_NOT_IN_ALLOWLIST, officePolicy.checkHostAccess("127.0.0.1"))

                // Verify env.storage isolation (separate capability caches per instance)
                val homeCapsJson = encryptedStorage.getString(homeInst.pluginId, "navidrome_caps_v1")
                val officeCapsJson = encryptedStorage.getString(officeInst.pluginId, "navidrome_caps_v1")
                assertNotNull(homeCapsJson)
                assertNotNull(officeCapsJson)
                assertNotEquals(homeCapsJson, officeCapsJson)

                // Verify zero credential leakage across servers
                assertTrue(homeServer.recordedCalls.all { it.param("u") == null || it.param("u") == "alice" })
                assertTrue(officeServer.recordedCalls.all { it.param("u") == null || it.param("u") == "bob" })

                // Deleting @home clears @home's registries/storage without disturbing @office
                manager.deleteInstance(homeInst.pluginId).getOrThrow()
                assertTrue(effectivePolicyRegistry.get(homeInst.pluginId) == null)
                assertTrue(endpointResolver.orderedCandidateEndpoints(homeInst.serverId).isEmpty())
                assertTrue(encryptedStorage.getString(homeInst.pluginId, "navidrome_caps_v1") == null)

                assertNotNull(effectivePolicyRegistry.get(officeInst.pluginId))
                assertTrue(officeSource.getMusicFolders().getOrThrow().isNotEmpty())
            }
        }
    }

    private suspend fun installNavidromePackage() {
        manager.installFromZipBytes(
            rawZipBytes = navidromeZipBytes,
            srcUrl = null,
            autoCreateInstance = false,
        ).getOrThrow()
    }

    private suspend fun createConnectedInstance(
        server: MockOpenSubsonicServer,
        instanceId: String,
    ) = manager.createInstance(
        packageId = "weilox.navidrome",
        instanceName = "Navidrome ($instanceId)",
        instanceId = instanceId,
        initialUserVariables = mapOf(
            "endpoints" to encodeSingleEndpoint(server.baseUrl, id = "lan-$instanceId", allowInsecureHttp = !server.useTls),
            "authMode" to "token_salt",
            "username" to server.expectedUsername,
            "password" to server.expectedPassword,
        ),
    ).getOrThrow()

    private fun encodeSingleEndpoint(
        url: String,
        id: String,
        allowInsecureHttp: Boolean,
    ): String = PluginEndpointListCodec.encode(
        PluginEndpointListConfig(
            endpoints = listOf(
                ServerEndpoint(
                    id = id,
                    label = id,
                    url = url,
                    allowInsecureHttp = allowInsecureHttp,
                    tlsMode = EndpointTlsMode.SYSTEM_DEFAULT,
                ),
            ),
        ),
    )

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
