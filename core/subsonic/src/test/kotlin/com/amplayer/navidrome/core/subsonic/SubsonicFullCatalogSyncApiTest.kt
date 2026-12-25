package com.amplayer.navidrome.core.subsonic

import com.amplayer.navidrome.core.network.AesGcmJvmCredentialCipher
import com.amplayer.navidrome.core.network.ServerDraft
import com.amplayer.navidrome.core.network.ServerRepository
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.amplayer.navidrome.core.model.EndpointRouteMode
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.AlbumListType
import com.amplayer.navidrome.core.subsonic.network.DefaultSubsonicApiClient
import com.amplayer.navidrome.core.subsonic.network.ServerEndpointResolver
import com.amplayer.navidrome.core.subsonic.network.SubsonicHttpExecutor
import com.amplayer.navidrome.core.subsonic.network.SubsonicHttpStatusException
import com.amplayer.navidrome.core.network.SubsonicTraffic
import com.amplayer.navidrome.core.network.storage.DataStoreServerRepository
import com.amplayer.navidrome.core.network.tls.SharedOkHttpClientFactory
import com.amplayer.navidrome.core.network.tls.TofuCertificateRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

class SubsonicFullCatalogSyncApiTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var server: MockWebServer
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
        explicitNulls = false
    }

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `search3Background sends empty query with 500 song page params and BACKGROUND traffic tag`() = runTest {
        val observedTraffic = CopyOnWriteArrayList<Pair<String, SubsonicTraffic?>>()
        val registry = TofuCertificateRegistry()
        val client = SharedOkHttpClientFactory.create(registry, TEST_APP_VERSION_NAME)
            .newBuilder()
            .addInterceptor { chain ->
                val req = chain.request()
                observedTraffic.add(req.url.encodedPath to req.tag(SubsonicTraffic::class.java))
                chain.proceed(req)
            }
            .build()
        val resolver = ServerEndpointResolver()
        val executor = SubsonicHttpExecutor(client, json, registry, resolver)
        val dataStore = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { tempFolder.newFile("sync_api_client.preferences_pb") },
        )
        val repository = DataStoreServerRepository(
            dataStore = dataStore,
            credentialCipher = AesGcmJvmCredentialCipher(),
            json = json,
            certificateRegistry = registry,
            endpointResolver = resolver,
            httpExecutor = executor,
        )
        val apiClient = DefaultSubsonicApiClient(repository, executor)

        // Login handshake (GET-only server to assert query string parameters directly)
        server.enqueue(
            MockResponse().setBody(
                """{"subsonic-response":{"status":"ok","version":"1.16.1","openSubsonic":true,"openSubsonicExtensions":[]}}""",
            ),
        )
        server.enqueue(
            MockResponse().setBody(
                """{"subsonic-response":{"status":"ok","version":"1.16.1","openSubsonic":true}}""",
            ),
        )
        val saved = repository.testAndSaveServer(
            ServerDraft(
                name = "Navidrome",
                primaryUrl = server.url("/").toString(),
                username = "listener",
                secret = "top-secret",
                allowInsecureHttp = true,
            ),
        ).getOrThrow()
        // Drain login requests
        repeat(2) { server.takeRequest(2, TimeUnit.SECONDS) }
        observedTraffic.clear()

        // 1. search3Background with empty query & offset
        server.enqueue(
            MockResponse().setBody(
                """
                {"subsonic-response":{"status":"ok","version":"1.16.1","searchResult3":{"song":[{"id":"s-500","title":"Track 500","artist":"Artist","duration":180}]}}}
                """.trimIndent(),
            ),
        )
        val bgSongs = apiClient.search3Background(
            serverId = saved.id,
            query = "",
            artistCount = 0,
            albumCount = 0,
            songCount = 500,
            songOffset = 500,
            musicFolderId = "3",
        )
        assertEquals(listOf("s-500"), bgSongs.songs.map { it.id })

        val searchReq = server.takeRequest(2, TimeUnit.SECONDS)!!
        val searchUrl = searchReq.requestUrl!!
        assertEquals("/rest/search3", searchUrl.encodedPath)
        assertEquals("", searchUrl.queryParameter("query"))
        assertEquals("0", searchUrl.queryParameter("artistCount"))
        assertEquals("0", searchUrl.queryParameter("albumCount"))
        assertEquals("500", searchUrl.queryParameter("songCount"))
        assertEquals("500", searchUrl.queryParameter("songOffset"))
        assertEquals("3", searchUrl.queryParameter("musicFolderId"))
        assertEquals(SubsonicTraffic.BACKGROUND, observedTraffic.last().second)

        // 2. Interactive search3 uses INTERACTIVE traffic tag
        server.enqueue(
            MockResponse().setBody(
                """{"subsonic-response":{"status":"ok","version":"1.16.1","searchResult3":{"song":[]}}}""",
            ),
        )
        apiClient.search3(serverId = saved.id, query = "daft")
        server.takeRequest(2, TimeUnit.SECONDS)!!
        assertEquals(SubsonicTraffic.INTERACTIVE, observedTraffic.last().second)

        // 3. getAlbumList2Background uses BACKGROUND traffic tag & 500-item paging params
        server.enqueue(
            MockResponse().setBody(
                """{"subsonic-response":{"status":"ok","version":"1.16.1","albumList2":{"album":[{"id":"al-1","name":"Alpha","artist":"A"}]}}}""",
            ),
        )
        val bgAlbums = apiClient.getAlbumList2Background(
            serverId = saved.id,
            type = AlbumListType.ALPHABETICAL_BY_NAME,
            size = 500,
            offset = 1000,
            musicFolderId = "3",
        )
        assertEquals(listOf("al-1"), bgAlbums.map { it.id })
        val albumBgReq = server.takeRequest(2, TimeUnit.SECONDS)!!
        val albumBgUrl = albumBgReq.requestUrl!!
        assertEquals("/rest/getAlbumList2", albumBgUrl.encodedPath)
        assertEquals("alphabeticalByName", albumBgUrl.queryParameter("type"))
        assertEquals("500", albumBgUrl.queryParameter("size"))
        assertEquals("1000", albumBgUrl.queryParameter("offset"))
        assertEquals("3", albumBgUrl.queryParameter("musicFolderId"))
        assertEquals(SubsonicTraffic.BACKGROUND, observedTraffic.last().second)

        // 4. Interactive getAlbumList2 uses INTERACTIVE traffic tag
        server.enqueue(
            MockResponse().setBody(
                """{"subsonic-response":{"status":"ok","version":"1.16.1","albumList2":{"album":[]}}}""",
            ),
        )
        apiClient.getAlbumList2(serverId = saved.id, type = AlbumListType.NEWEST, size = 20, offset = 0)
        server.takeRequest(2, TimeUnit.SECONDS)!!
        assertEquals(SubsonicTraffic.INTERACTIVE, observedTraffic.last().second)
    }

    @Test
    fun `recommendation background methods use auth params, BACKGROUND traffic, and preserve request parameters`() = runTest {
        val observedTraffic = CopyOnWriteArrayList<SubsonicTraffic?>()
        val registry = TofuCertificateRegistry()
        val client = SharedOkHttpClientFactory.create(registry, TEST_APP_VERSION_NAME)
            .newBuilder()
            .addInterceptor { chain ->
                observedTraffic += chain.request().tag(SubsonicTraffic::class.java)
                chain.proceed(chain.request())
            }
            .build()
        val resolver = ServerEndpointResolver()
        val executor = SubsonicHttpExecutor(client, json, registry, resolver)
        val dataStore = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { tempFolder.newFile("recommendations_api.preferences_pb") },
        )
        val repository = DataStoreServerRepository(
            dataStore = dataStore,
            credentialCipher = AesGcmJvmCredentialCipher(),
            json = json,
            certificateRegistry = registry,
            endpointResolver = resolver,
            httpExecutor = executor,
        )
        val apiClient = DefaultSubsonicApiClient(repository, executor)

        server.enqueue(
            MockResponse().setBody(
                """{"subsonic-response":{"status":"ok","version":"1.16.1","openSubsonic":true,"openSubsonicExtensions":[]}}""",
            ),
        )
        server.enqueue(
            MockResponse().setBody(
                """{"subsonic-response":{"status":"ok","version":"1.16.1","openSubsonic":true}}""",
            ),
        )
        val saved = repository.testAndSaveServer(
            ServerDraft(
                name = "Recommendation fixture",
                primaryUrl = server.url("/").toString(),
                username = "fixture-user",
                secret = "fixture-secret",
                allowInsecureHttp = true,
            ),
        ).getOrThrow()
        repeat(2) { server.takeRequest(2, TimeUnit.SECONDS) }
        observedTraffic.clear()

        server.enqueue(
            MockResponse().setBody(
                """{"subsonic-response":{"status":"ok","version":"1.16.1","randomSongs":{"song":[{"id":"random-1","title":"Random","artist":"Fixture","duration":180}]}}}""",
            ),
        )
        val random = apiClient.getRandomSongsBackground(
            serverId = saved.id,
            size = 24,
            genre = "Ambient",
            musicFolderId = "folder-7",
        )
        assertEquals(listOf("random-1"), random.map { it.id })
        val randomRequest = server.takeRequest(2, TimeUnit.SECONDS)!!
        assertEquals("getRandomSongs", randomRequest.requestUrl?.pathSegments?.last())
        assertEquals("24", randomRequest.requestUrl?.queryParameter("size"))
        assertEquals("Ambient", randomRequest.requestUrl?.queryParameter("genre"))
        assertEquals("folder-7", randomRequest.requestUrl?.queryParameter("musicFolderId"))
        assertEquals("fixture-user", randomRequest.requestUrl?.queryParameter("u"))
        assertEquals(SubsonicTraffic.BACKGROUND, observedTraffic.last())

        server.enqueue(
            MockResponse().setBody(
                """{"subsonic-response":{"status":"ok","version":"1.16.1","similarSongs2":{"song":[{"id":"similar-1","title":"Similar","artist":"Fixture","duration":200}]}}}""",
            ),
        )
        val similar = apiClient.getSimilarSongs2Background(saved.id, songId = "seed-1", count = 12)
        assertEquals(listOf("similar-1"), similar.map { it.id })
        val similarRequest = server.takeRequest(2, TimeUnit.SECONDS)!!
        assertEquals("getSimilarSongs2", similarRequest.requestUrl?.pathSegments?.last())
        assertEquals("seed-1", similarRequest.requestUrl?.queryParameter("id"))
        assertEquals("12", similarRequest.requestUrl?.queryParameter("count"))
        assertEquals("fixture-user", similarRequest.requestUrl?.queryParameter("u"))
        assertEquals(SubsonicTraffic.BACKGROUND, observedTraffic.last())
    }

    @Test
    fun `recommendation background preserves Retry-After failure without fallback retry`() = runTest {
        val registry = TofuCertificateRegistry()
        val client = SharedOkHttpClientFactory.create(registry, TEST_APP_VERSION_NAME)
        val resolver = ServerEndpointResolver()
        val executor = SubsonicHttpExecutor(client, json, registry, resolver)
        val dataStore = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { tempFolder.newFile("recommendations_failure.preferences_pb") },
        )
        val repository = DataStoreServerRepository(
            dataStore = dataStore,
            credentialCipher = AesGcmJvmCredentialCipher(),
            json = json,
            certificateRegistry = registry,
            endpointResolver = resolver,
            httpExecutor = executor,
        )
        val apiClient = DefaultSubsonicApiClient(repository, executor)

        server.enqueue(
            MockResponse().setBody(
                """{"subsonic-response":{"status":"ok","version":"1.16.1","openSubsonic":true,"openSubsonicExtensions":[]}}""",
            ),
        )
        server.enqueue(
            MockResponse().setBody(
                """{"subsonic-response":{"status":"ok","version":"1.16.1","openSubsonic":true}}""",
            ),
        )
        val saved = repository.testAndSaveServer(
            ServerDraft(
                name = "Recommendation failure fixture",
                primaryUrl = server.url("/").toString(),
                username = "fixture-user",
                secret = "fixture-secret",
                allowInsecureHttp = true,
            ),
        ).getOrThrow()
        repeat(2) { server.takeRequest(2, TimeUnit.SECONDS) }
        server.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After", "5"))

        val error = runCatching { apiClient.getRandomSongsBackground(saved.id, size = 8) }.exceptionOrNull()
        assertTrue(error is SubsonicHttpStatusException)
        assertEquals(429, (error as SubsonicHttpStatusException).statusCode)
        assertEquals(5_000L, (error as SubsonicHttpStatusException).retryAfterMs)
        assertEquals(1, server.requestCount - 2)
    }

    @Test
    fun `recommendation capability describes the actual backup and empty primary successes remain supported`() = runTest {
        MockWebServer().use { fallback ->
            val (api, repository, saved) = recommendationFixture(backgroundScope, fallback)
            val (primary, backup) = saved.resolvedEndpoints()
            server.enqueue(MockResponse().setResponseCode(502))
            fallback.enqueue(MockResponse().setResponseCode(501))

            val failure = runCatching { api.getRandomSongsBackgroundWithRoute(saved.id) }.exceptionOrNull()
            assertEquals(backup.id, failure?.unsupportedSubsonicRouteId())
            assertEquals(1, server.requestCount)
            assertEquals(1, fallback.requestCount)

            server.enqueue(MockResponse().setResponseCode(504))
            fallback.enqueue(okRecommendation("similarSongs2", """{"song":[{"id":"from-backup"}]}"""))
            val similar = api.getSimilarSongs2BackgroundWithRoute(saved.id, "seed")
            assertEquals(backup.id, similar.routeId)
            assertEquals(listOf("from-backup"), similar.value.map { it.id })

            repository.updateServerRouteSelection(saved.id, EndpointRouteMode.LOCK_PINNED, primary.id).getOrThrow()
            server.enqueue(okRecommendation("randomSongs"))
            val empty = api.getRandomSongsBackgroundWithRoute(saved.id)
            assertTrue(empty.value.isEmpty())
            assertEquals(primary.id, empty.routeId)
            assertNull(empty.retryAfterMs)
            assertEquals(3, server.requestCount)
            assertEquals(2, fallback.requestCount)
        }
    }

    @Test
    fun `recommendation only treats explicit protocol response as unsupported and does not follow redirects`() = runTest {
        MockWebServer().use { fallback ->
            val (api, _, saved) = recommendationFixture(backgroundScope, fallback)
            val primaryId = saved.resolvedEndpoints().first().id
            val replies = listOf(
                MockResponse().setResponseCode(404),
                failedRecommendation(70, "Method not found"),
                failedRecommendation(20).setResponseCode(401),
                MockResponse().setResponseCode(302).setHeader("Location", fallback.url("/rest/getSimilarSongs2")),
                failedRecommendation(20),
            )
            fallback.enqueue(okRecommendation("similarSongs2"))
            for ((index, response) in replies.withIndex()) {
                server.enqueue(response)
                val error = requireNotNull(runCatching {
                    api.getSimilarSongs2BackgroundWithRoute(saved.id, "seed")
                }.exceptionOrNull())
                assertEquals(if (index == replies.lastIndex) primaryId else null, error.unsupportedSubsonicRouteId())
                assertEquals(0, fallback.requestCount)
                assertEquals(index + 1, server.requestCount)
            }
        }
    }

    @Test
    fun `recommendation stops on rate limits and advisory headers regardless of response shape`() = runTest {
        MockWebServer().use { fallback ->
            val (api, _, saved) = recommendationFixture(backgroundScope, fallback)
            fallback.enqueue(okRecommendation("randomSongs"))
            val replies = listOf(
                MockResponse().setResponseCode(429) to 0L,
                MockResponse().setResponseCode(503).setHeader("Retry-After", "0") to 0L,
                MockResponse().setResponseCode(502).setHeader("Retry-After", "invalid") to 0L,
                failedRecommendation(20).setHeader("Retry-After", "9") to 9_000L,
                MockResponse().setBody("invalid JSON").setHeader("Retry-After", "11") to 11_000L,
            )
            replies.forEach { (response, _) -> server.enqueue(response) }
            server.enqueue(okRecommendation("randomSongs").setHeader("Retry-After", "19"))
            for ((index, pair) in replies.withIndex()) {
                val failure = runCatching { api.getRandomSongsBackgroundWithRoute(saved.id) }.exceptionOrNull()
                val delay = when (failure) {
                    is SubsonicApiException -> failure.retryAfterMs
                    is SubsonicHttpStatusException -> failure.retryAfterMs
                    else -> throw AssertionError("Missing structured backoff", failure)
                }
                assertEquals(pair.second, delay)
                assertNull(failure?.unsupportedSubsonicRouteId())
                assertEquals(index + 1, server.requestCount)
                assertEquals(0, fallback.requestCount)
            }
            val success = api.getRandomSongsBackgroundWithRoute(saved.id)
            assertTrue(success.value.isEmpty())
            assertEquals(19_000L, success.retryAfterMs)
        }
    }

    @Test
    fun `recommendation random and search do not infer folder from the filter or song path`() = runTest {
        val (api, _, saved) = recommendationFixture(backgroundScope)
        val songs = """{"song":[
            {"id":"missing","path":"42/track.flac"},
            {"id":"other","musicFolderId":"other"},
            {"id":"match","musicFolderId":42},
            {"id":"invalid","musicFolderId":true},
            {"id":"directory","musicFolderId":42,"isDir":true},
            {"id":"video","musicFolderId":42,"contentType":"video/mp4"}
        ]}""".trimIndent()
        server.enqueue(okRecommendation("randomSongs", songs))
        server.enqueue(okRecommendation("searchResult3", songs))
        val random = api.getRandomSongsBackgroundWithRoute(saved.id, musicFolderId = "42")
        val search = api.searchSongsBackgroundWithRoute(saved.id, query = "known artist", musicFolderId = "42")
        val expectedFolders = listOf(null, "other", "42", null)
        assertEquals(expectedFolders, random.value.map { it.musicFolderId })
        assertEquals(expectedFolders, search.value.map { it.musicFolderId })
        assertTrue((random.value + search.value).all { it.serverId == saved.id })
        assertEquals("42", server.takeRequest(2, TimeUnit.SECONDS)?.requestUrl?.queryParameter("musicFolderId"))
        val query = requireNotNull(server.takeRequest(2, TimeUnit.SECONDS)?.requestUrl)
        assertEquals("42", query.queryParameter("musicFolderId"))
        assertEquals("known artist", query.queryParameter("query"))
        assertEquals("0", query.queryParameter("artistCount"))
        assertEquals("0", query.queryParameter("albumCount"))
    }

    @Test
    fun `cancelled recommendation never falls through to the backup`() = runTest {
        MockWebServer().use { fallback ->
            val (api, _, saved) = recommendationFixture(backgroundScope, fallback)
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            fallback.enqueue(okRecommendation("randomSongs"))
            val request = async { api.getRandomSongsBackgroundWithRoute(saved.id) }
            try {
                withContext(Dispatchers.IO) { requireNotNull(server.takeRequest(3, TimeUnit.SECONDS)) }
            } finally {
                request.cancelAndJoin()
            }
            assertTrue(request.isCancelled)
            assertNull(fallback.takeRequest(100, TimeUnit.MILLISECONDS))
        }
    }

    private suspend fun recommendationFixture(
        scope: CoroutineScope,
        fallback: MockWebServer? = null,
    ): Triple<SubsonicApiClient, ServerRepository, ServerConfig> {
        val registry = TofuCertificateRegistry()
        val client = SharedOkHttpClientFactory.create(registry, TEST_APP_VERSION_NAME)
        val resolver = ServerEndpointResolver()
        val executor = SubsonicHttpExecutor(client, json, registry, resolver)
        val file = tempFolder.newFile("routed_recommendations.preferences_pb")
        val repository = DataStoreServerRepository(
            dataStore = PreferenceDataStoreFactory.create(scope = scope, produceFile = { file }),
            credentialCipher = AesGcmJvmCredentialCipher(),
            json = json,
            certificateRegistry = registry,
            endpointResolver = resolver,
            httpExecutor = executor,
        )
        val saved = repository.saveServer(
            ServerDraft(
                name = "Routed recommendation fixture",
                primaryUrl = server.url("/music").toString(),
                fallbackUrls = listOfNotNull(fallback?.url("/music")?.toString()),
                username = "listener",
                secret = "fixture-credential",
                allowInsecureHttp = true,
                routeMode = EndpointRouteMode.PREFER_PINNED,
            ),
        ).getOrThrow()
        return Triple(DefaultSubsonicApiClient(repository, executor), repository, saved)
    }

    private fun okRecommendation(payload: String, jsonValue: String = "{}") = MockResponse().setBody(
        """{"subsonic-response":{"status":"ok","version":"1.16.1","$payload":$jsonValue}}""",
    )

    private fun failedRecommendation(code: Int, message: String = "Rejected") = MockResponse().setBody(
        """{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":$code,"message":"$message"}}}""",
    )

    @Test
    fun `search3Background preserves empty query parameter in formPost mode`() = runTest {
        val registry = TofuCertificateRegistry()
        val client = SharedOkHttpClientFactory.create(registry, TEST_APP_VERSION_NAME)
        val resolver = ServerEndpointResolver()
        val executor = SubsonicHttpExecutor(client, json, registry, resolver)
        val dataStore = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { tempFolder.newFile("sync_formpost.preferences_pb") },
        )
        val repository = DataStoreServerRepository(
            dataStore = dataStore,
            credentialCipher = AesGcmJvmCredentialCipher(),
            json = json,
            certificateRegistry = registry,
            endpointResolver = resolver,
            httpExecutor = executor,
        )
        val apiClient = DefaultSubsonicApiClient(repository, executor)

        server.enqueue(
            MockResponse().setBody(
                """{"subsonic-response":{"status":"ok","version":"1.16.1","openSubsonic":true,"openSubsonicExtensions":[{"name":"formPost","versions":[1]}]}}""",
            ),
        )
        server.enqueue(
            MockResponse().setBody(
                """{"subsonic-response":{"status":"ok","version":"1.16.1","openSubsonic":true}}""",
            ),
        )
        val saved = repository.testAndSaveServer(
            ServerDraft(
                name = "FormPost Navidrome",
                primaryUrl = server.url("/").toString(),
                username = "listener",
                secret = "top-secret",
                allowInsecureHttp = true,
            ),
        ).getOrThrow()
        repeat(2) { server.takeRequest(2, TimeUnit.SECONDS) }

        server.enqueue(
            MockResponse().setBody(
                """{"subsonic-response":{"status":"ok","version":"1.16.1","searchResult3":{"song":[]}}}""",
            ),
        )
        apiClient.search3Background(
            serverId = saved.id,
            query = "",
            artistCount = 0,
            albumCount = 0,
            songCount = 500,
            songOffset = 250,
        )
        val req = server.takeRequest(2, TimeUnit.SECONDS)!!
        assertEquals("POST", req.method)
        assertEquals("/rest/search3", req.requestUrl?.encodedPath)
        val formParams = req.body.readUtf8().split("&").associate { pair ->
            val idx = pair.indexOf('=')
            val k = URLDecoder.decode(pair.substring(0, idx), StandardCharsets.UTF_8)
            val v = URLDecoder.decode(pair.substring(idx + 1), StandardCharsets.UTF_8)
            k to v
        }
        assertTrue("query key must be present", formParams.containsKey("query"))
        assertEquals("", formParams["query"])
        assertEquals("0", formParams["artistCount"])
        assertEquals("0", formParams["albumCount"])
        assertEquals("500", formParams["songCount"])
        assertEquals("250", formParams["songOffset"])
    }

    @Test
    fun `getAlbum getMusicDirectory fallback recurses 1 level into multi-disc subdirectories`() = runTest {
        val registry = TofuCertificateRegistry()
        val client = SharedOkHttpClientFactory.create(registry, TEST_APP_VERSION_NAME)
        val resolver = ServerEndpointResolver()
        val executor = SubsonicHttpExecutor(client, json, registry, resolver)
        val dataStore = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { tempFolder.newFile("sync_multidisc.preferences_pb") },
        )
        val repository = DataStoreServerRepository(
            dataStore = dataStore,
            credentialCipher = AesGcmJvmCredentialCipher(),
            json = json,
            certificateRegistry = registry,
            endpointResolver = resolver,
            httpExecutor = executor,
        )
        val apiClient = DefaultSubsonicApiClient(repository, executor)

        server.enqueue(
            MockResponse().setBody(
                """{"subsonic-response":{"status":"ok","version":"1.16.1","openSubsonic":true,"openSubsonicExtensions":[]}}""",
            ),
        )
        server.enqueue(
            MockResponse().setBody(
                """{"subsonic-response":{"status":"ok","version":"1.16.1"}}""",
            ),
        )
        val saved = repository.testAndSaveServer(
            ServerDraft(
                name = "Folder Album Server",
                primaryUrl = server.url("/").toString(),
                username = "listener",
                secret = "top-secret",
                allowInsecureHttp = true,
            ),
        ).getOrThrow()
        repeat(2) { server.takeRequest(2, TimeUnit.SECONDS) }

        // 1) getAlbum returns 0 songs
        server.enqueue(
            MockResponse().setBody(
                """{"subsonic-response":{"status":"ok","version":"1.16.1","album":{"id":"alb-box","name":"Box Set","artist":"Composer","song":[]}}}""",
            ),
        )
        // 2) getMusicDirectory(alb-box) returns 2 disc folders
        server.enqueue(
            MockResponse().setBody(
                """{"subsonic-response":{"status":"ok","version":"1.16.1","directory":{"id":"alb-box","name":"Box Set","child":[{"id":"disc-1","title":"Disc 1","isDir":true},{"id":"disc-2","title":"Disc 2","isDir":true}]}}}""",
            ),
        )
        // 3) getMusicDirectory(disc-1) & getMusicDirectory(disc-2) return tracks
        server.enqueue(
            MockResponse().setBody(
                """{"subsonic-response":{"status":"ok","version":"1.16.1","directory":{"id":"disc-1","name":"Disc 1","child":[{"id":"trk-1","title":"Track 1","artist":"Composer","discNumber":1,"track":1,"isDir":false}]}}}""",
            ),
        )
        server.enqueue(
            MockResponse().setBody(
                """{"subsonic-response":{"status":"ok","version":"1.16.1","directory":{"id":"disc-2","name":"Disc 2","child":[{"id":"trk-2","title":"Track 2","artist":"Composer","discNumber":2,"track":1,"isDir":false}]}}}""",
            ),
        )

        val detail = apiClient.getAlbum(serverId = saved.id, albumId = "alb-box")
        assertEquals("alb-box", detail.album.id)
        assertEquals(listOf("trk-1", "trk-2"), detail.songs.map { it.id })
        assertEquals(listOf("alb-box", "alb-box"), detail.songs.map { it.albumId })
    }
}
