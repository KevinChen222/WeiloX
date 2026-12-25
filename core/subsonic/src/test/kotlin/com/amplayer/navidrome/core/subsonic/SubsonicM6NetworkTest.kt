package com.amplayer.navidrome.core.subsonic

import com.amplayer.navidrome.core.network.AesGcmJvmCredentialCipher
import com.amplayer.navidrome.core.network.CoverArtUrlProvider
import com.amplayer.navidrome.core.network.ServerDraft
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.amplayer.navidrome.core.model.AuthMode
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.subsonic.di.SubsonicModule
import com.amplayer.navidrome.core.subsonic.network.DefaultCoverArtUrlProvider
import com.amplayer.navidrome.core.subsonic.network.DefaultSubsonicApiClient
import com.amplayer.navidrome.core.subsonic.network.ServerEndpointResolver
import com.amplayer.navidrome.core.subsonic.network.SubsonicHttpExecutor
import com.amplayer.navidrome.core.subsonic.network.SubsonicHttpStatusException
import com.amplayer.navidrome.core.network.storage.DataStoreServerRepository
import com.amplayer.navidrome.core.network.tls.SharedOkHttpClientFactory
import com.amplayer.navidrome.core.network.tls.TofuCertificateRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.net.URLDecoder
import java.util.concurrent.TimeUnit

class SubsonicM6NetworkTest {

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
    fun `scrobble submits single now-playing and batch offline history via formPost`() = runTest {
        val (saved, apiClient, _) = registerServer(
            scope = backgroundScope,
            extensionsJson = """[{"name":"formPost","versions":[1]}]""",
            fileName = "scrobble_formpost.preferences_pb",
        )

        // 1. Single Now Playing report (submission=false)
        server.enqueue(MockResponse().setBody("""{"subsonic-response":{"status":"ok","version":"1.16.1"}}"""))
        apiClient.scrobble(
            serverId = saved.id,
            songIds = listOf("song-now"),
            timesEpochMs = listOf(1_700_000_001_000L),
            submission = false,
        )

        val nowReq = server.takeRequest()
        assertIdentity(nowReq)
        assertEquals("POST", nowReq.method)
        assertEquals("/music/rest/scrobble", nowReq.requestUrl?.encodedPath)
        assertTrue(nowReq.requestUrl?.queryParameterNames.orEmpty().isEmpty())
        val nowParams = parseFormParamsMulti(nowReq.body.readUtf8())
        assertEquals(listOf("WeiloX"), nowParams["c"])
        assertEquals(listOf("song-now"), nowParams["id"])
        assertEquals(listOf("1700000001000"), nowParams["time"])
        assertEquals(listOf("false"), nowParams["submission"])
        assertFalse(nowParams.containsKey("p"))

        // 2. Batch offline scrobble flush (submission=true)
        server.enqueue(MockResponse().setBody("""{"subsonic-response":{"status":"ok","version":"1.16.1"}}"""))
        apiClient.scrobble(
            serverId = saved.id,
            songIds = listOf("song-1", "song-2", "song-3"),
            timesEpochMs = listOf(1_700_000_100_000L, 1_700_000_200_000L, 1_700_000_300_000L),
            submission = true,
        )

        val batchReq = server.takeRequest()
        assertIdentity(batchReq)
        assertEquals("POST", batchReq.method)
        assertEquals("/music/rest/scrobble", batchReq.requestUrl?.encodedPath)
        assertTrue(batchReq.requestUrl?.queryParameterNames.orEmpty().isEmpty())
        val batchParams = parseFormParamsMulti(batchReq.body.readUtf8())
        assertEquals(listOf("WeiloX"), batchParams["c"])
        assertEquals(listOf("song-1", "song-2", "song-3"), batchParams["id"])
        assertEquals(
            listOf("1700000100000", "1700000200000", "1700000300000"),
            batchParams["time"],
        )
        assertEquals(listOf("true"), batchParams["submission"])
        assertEquals(4, server.requestCount) // two registration requests and two reports
    }

    @Test
    fun `scrobble falls back to GET query params on legacy servers and rejects mismatched arguments`() = runTest {
        val (saved, apiClient, _) = registerServer(
            scope = backgroundScope,
            extensionsJson = """[]""",
            fileName = "scrobble_legacy.preferences_pb",
        )

        server.enqueue(MockResponse().setBody("""{"subsonic-response":{"status":"ok","version":"1.16.1"}}"""))
        apiClient.scrobble(
            serverId = saved.id,
            songIds = listOf("legacy-1", "legacy-2"),
            timesEpochMs = listOf(1_700_000_400_000L, 1_700_000_500_000L),
            submission = true,
        )

        val req = server.takeRequest()
        assertIdentity(req)
        assertEquals("GET", req.method)
        assertEquals(0L, req.bodySize)
        assertEquals("/music/rest/scrobble", req.requestUrl?.encodedPath)
        assertEquals(listOf("WeiloX"), req.requestUrl?.queryParameterValues("c"))
        assertEquals(listOf("legacy-1", "legacy-2"), req.requestUrl?.queryParameterValues("id"))
        assertEquals(
            listOf("1700000400000", "1700000500000"),
            req.requestUrl?.queryParameterValues("time"),
        )
        assertEquals("true", req.requestUrl?.queryParameter("submission"))

        var emptyFailed = false
        try {
            apiClient.scrobble(saved.id, emptyList(), emptyList(), submission = true)
        } catch (_: IllegalArgumentException) {
            emptyFailed = true
        }
        assertTrue(emptyFailed)

        var mismatchFailed = false
        try {
            apiClient.scrobble(saved.id, listOf("s1", "s2"), listOf(1_000L), submission = true)
        } catch (_: IllegalArgumentException) {
            mismatchFailed = true
        }
        assertTrue(mismatchFailed)
        assertEquals(3, server.requestCount)
    }

    @Test
    fun `local scrobbles bypass the network for both submission modes`() = runTest {
        val (_, apiClient, _) = registerServer(backgroundScope, "[]", "local_scrobble.preferences_pb")
        for (submission in listOf(false, true)) {
            apiClient.scrobble(ServerId("local:library"), listOf("local-track"), listOf(1_700_000_001_000L), submission)
        }
        assertEquals(2, server.requestCount) // registration only
    }

    @Test
    fun `scrobble does not replay on 503 Retry-After zero or follow a redirect to fallback`() = runTest {
        MockWebServer().use { fallback ->
            fallback.start()
            val (legacy, legacyApi, _) = registerServer(
                backgroundScope, "[]", "legacy_no_replay.preferences_pb", fallbackUrl = fallback.url("/music").toString(),
            )
            val (modern, modernApi, _) = registerServer(
                backgroundScope, """[{"name":"formPost","versions":[1]}]""", "form_no_replay.preferences_pb",
                fallbackUrl = fallback.url("/music").toString(),
            )
            fallback.enqueue(MockResponse().setBody(OK_RESPONSE))
            fallback.enqueue(MockResponse().setBody(OK_RESPONSE))
            server.enqueue(MockResponse().setResponseCode(503).setHeader("Retry-After", "0"))
            server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", fallback.url("/music/rest/scrobble")))

            val time = 1_700_000_123_456L
            val failure = runCatching {
                legacyApi.scrobble(legacy.id, listOf("legacy"), listOf(time), submission = true)
            }.exceptionOrNull() as? SubsonicHttpStatusException
            assertEquals(503, failure?.statusCode)
            val redirect = runCatching {
                modernApi.scrobble(modern.id, listOf("modern"), listOf(time), submission = false)
            }.exceptionOrNull() as? SubsonicHttpStatusException
            assertEquals(302, redirect?.statusCode)

            assertEquals(6, server.requestCount) // four registration requests and two reports
            assertEquals(0, fallback.requestCount)
            val get = requireNotNull(server.takeRequest(2, TimeUnit.SECONDS))
            val post = requireNotNull(server.takeRequest(2, TimeUnit.SECONDS))
            assertEquals(listOf("GET", "POST"), listOf(get.method, post.method))
            assertIdentity(get)
            assertIdentity(post)

            val invalidCredentials = """{"subsonic-response":{"status":"failed","error":{"code":40}}}"""
            server.enqueue(MockResponse().setResponseCode(503).setBody(invalidCredentials))
            server.enqueue(MockResponse().setBody(OK_RESPONSE))
            val authError = runCatching {
                modernApi.scrobble(modern.id, listOf("modern"), listOf(time), submission = false)
            }.exceptionOrNull() as? SubsonicApiException
            assertEquals(SubsonicApiException.ERROR_WRONG_CREDENTIALS, authError?.code)
            modernApi.scrobble(modern.id, listOf("modern"), listOf(time), submission = false)
            assertEquals(8, server.requestCount)
            assertEquals(0, fallback.requestCount)
        }
    }

    @Test
    fun `scrobble rotates after gateway errors on later calls and leaves other writes on primary`() = runTest {
        MockWebServer().use { fallback ->
            fallback.start()
            var nowMs = 0L
            val (saved, api, _) = registerServer(
                backgroundScope, "[]", "scrobble_gateway_rotation.preferences_pb",
                fallbackUrl = fallback.url("/backup").toString(),
                resolver = ServerEndpointResolver(clockMs = { nowMs }),
            )
            val time = 1_700_000_123_456L
            server.enqueue(MockResponse().setResponseCode(503).setHeader("Retry-After", "0"))
            server.enqueue(MockResponse().setBody(OK_RESPONSE)) // unstar
            server.enqueue(MockResponse().setBody(OK_RESPONSE)) // scrobble after backup fails
            fallback.enqueue(MockResponse().setBody(OK_RESPONSE))
            fallback.enqueue(MockResponse().setResponseCode(504))

            val primaryError = runCatching {
                api.scrobble(saved.id, listOf("track"), listOf(time), submission = true)
            }.exceptionOrNull() as? SubsonicHttpStatusException
            assertEquals(503, primaryError?.statusCode)
            assertEquals(3, server.requestCount) // registration plus one report
            assertEquals(0, fallback.requestCount)

            // A worker retry can happen after the regular endpoint preference TTL expires.
            nowMs += ServerEndpointResolver.DEFAULT_FALLBACK_TTL_MS + 1
            api.scrobble(saved.id, listOf("track"), listOf(time), submission = true)
            assertEquals(3, server.requestCount)
            assertEquals(1, fallback.requestCount)
            val request = requireNotNull(fallback.takeRequest(2, TimeUnit.SECONDS))
            assertIdentity(request)
            assertEquals("/backup/rest/scrobble", request.requestUrl?.encodedPath)
            assertEquals("track", request.requestUrl?.queryParameter("id"))
            assertEquals(time.toString(), request.requestUrl?.queryParameter("time"))
            assertEquals("true", request.requestUrl?.queryParameter("submission"))

            api.unstar(saved.id, songId = "track")
            val backupError = runCatching {
                api.scrobble(saved.id, listOf("track-2"), listOf(time), submission = true)
            }.exceptionOrNull() as? SubsonicHttpStatusException
            assertEquals(504, backupError?.statusCode)
            assertEquals(4, server.requestCount)
            assertEquals(2, fallback.requestCount)

            api.scrobble(saved.id, listOf("track-2"), listOf(time), submission = true)
            val paths = List(3) { requireNotNull(server.takeRequest(2, TimeUnit.SECONDS)).requestUrl?.encodedPath }
            assertEquals(listOf("/music/rest/scrobble", "/music/rest/unstar", "/music/rest/scrobble"), paths)
            assertEquals(2, fallback.requestCount)
        }
    }

    @Test
    fun `scrobble rotates after losing the response without repeating the same call`() = runTest {
        MockWebServer().use { fallback ->
            fallback.start()
            val (saved, api, _) = registerServer(
                backgroundScope, """[{"name":"formPost","versions":[1]}]""", "scrobble_disconnect.preferences_pb",
                fallbackUrl = fallback.url("/backup").toString(),
            )
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
            server.enqueue(MockResponse().setBody(OK_RESPONSE))
            fallback.enqueue(MockResponse().setBody(OK_RESPONSE))

            val failure = runCatching {
                api.scrobble(saved.id, listOf("track"), listOf(123L), submission = false)
            }.exceptionOrNull()
            assertTrue(failure is IOException)
            assertEquals(3, server.requestCount)
            assertEquals(0, fallback.requestCount)

            api.scrobble(saved.id, listOf("track"), listOf(123L), submission = false)
            assertEquals(3, server.requestCount)
            assertEquals(1, fallback.requestCount)
            val request = requireNotNull(fallback.takeRequest(2, TimeUnit.SECONDS))
            assertIdentity(request)
            assertEquals("POST", request.method)
            assertEquals("/backup/rest/scrobble", request.requestUrl?.encodedPath)
            assertEquals(listOf("false"), parseFormParamsMulti(request.body.readUtf8())["submission"])
        }
    }

    @Test
    fun `cover stream and download transport send the brand with authenticated GET URLs`() = runTest {
        val (saved, _, urls) = registerServer(backgroundScope, "[]", "media_identity.preferences_pb")
        val shared = SharedOkHttpClientFactory.create(TofuCertificateRegistry(), TEST_APP_VERSION_NAME)
        val streaming = SharedOkHttpClientFactory.createStreamingClient(shared)
        val requests = listOf(
            Triple(shared, urls.buildCoverArtUrl(saved.id, "cover"), "getCoverArt"),
            Triple(streaming, urls.buildStreamUrl(saved.id, "song"), "stream"),
            Triple(streaming, urls.buildDownloadUrl(saved.id, "song"), "download"),
        )
        for ((client, url, endpoint) in requests) {
            server.enqueue(MockResponse().setBody("media"))
            client.newCall(Request.Builder().url(requireNotNull(url)).build()).execute().use {
                assertTrue(it.isSuccessful)
            }
            val request = requireNotNull(server.takeRequest(2, TimeUnit.SECONDS))
            assertIdentity(request)
            assertEquals("GET", request.method)
            assertEquals("/music/rest/$endpoint", request.requestUrl?.encodedPath)
            assertEquals(listOf("WeiloX"), request.requestUrl?.queryParameterValues("c"))
        }
    }

    @Test
    fun `buildDownloadUrl builds authenticated lossless download URL with subpath and handles invalid input`() = runTest {
        val (saved, _, urlProvider) = registerServer(
            scope = backgroundScope,
            extensionsJson = """[{"name":"formPost","versions":[1]}]""",
            fileName = "download_url.preferences_pb",
        )

        val rawUrl = urlProvider.buildDownloadUrl(saved.id, "song-flac-99")
        assertNotNull(rawUrl)
        val parsed = rawUrl!!.toHttpUrl()
        assertEquals("/music/rest/download", parsed.encodedPath)
        assertEquals("song-flac-99", parsed.queryParameter("id"))
        assertEquals("listener", parsed.queryParameter("u"))
        assertEquals("1.16.1", parsed.queryParameter("v"))
        assertEquals("WeiloX", parsed.queryParameter("c"))
        assertEquals("json", parsed.queryParameter("f"))
        assertNotNull(parsed.queryParameter("t"))
        assertNotNull(parsed.queryParameter("s"))
        assertNull(parsed.queryParameter("p"))
        assertNull(parsed.queryParameter("format"))
        assertNull(parsed.queryParameter("maxBitRate"))

        assertNull(urlProvider.buildDownloadUrl(saved.id, "   "))
        assertNull(urlProvider.buildDownloadUrl(ServerId("missing-server"), "song-flac-99"))
    }

    @Test
    fun `buildDownloadUrl supports OpenSubsonic API key mode`() = runTest {
        val (saved, _, urlProvider) = registerServer(
            scope = backgroundScope,
            extensionsJson = """[{"name":"apiKeyAuthentication","versions":[1]}]""",
            fileName = "download_apikey.preferences_pb",
            authMode = AuthMode.OPEN_SUBSONIC_API_KEY,
            secret = "nd-api-key-download",
        )

        val rawUrl = urlProvider.buildDownloadUrl(saved.id, "song-raw-1")
        assertNotNull(rawUrl)
        val parsed = rawUrl!!.toHttpUrl()
        assertEquals("/music/rest/download", parsed.encodedPath)
        assertEquals("song-raw-1", parsed.queryParameter("id"))
        assertEquals("nd-api-key-download", parsed.queryParameter("apiKey"))
        assertNull(parsed.queryParameter("u"))
        assertNull(parsed.queryParameter("t"))
        assertNull(parsed.queryParameter("s"))
    }

    @Test
    fun `streaming OkHttpClient shares ConnectionPool and TOFU TLS routing with NAS spin-up timeouts`() {
        val registry = TofuCertificateRegistry()
        val sharedClient = SharedOkHttpClientFactory.create(registry, TEST_APP_VERSION_NAME)
        val streamingClient = SharedOkHttpClientFactory.createStreamingClient(sharedClient)

        assertEquals(10_000, sharedClient.connectTimeoutMillis)
        assertEquals(15_000, streamingClient.connectTimeoutMillis)
        assertEquals(25_000, streamingClient.readTimeoutMillis)
        assertEquals(
            SharedOkHttpClientFactory.STREAMING_WRITE_TIMEOUT_SECONDS * 1_000L,
            streamingClient.writeTimeoutMillis.toLong(),
        )
        assertSame(sharedClient.connectionPool, streamingClient.connectionPool)
        assertNotSame(sharedClient.dispatcher, streamingClient.dispatcher)
        assertSame(sharedClient.sslSocketFactory, streamingClient.sslSocketFactory)
        assertSame(sharedClient.hostnameVerifier, streamingClient.hostnameVerifier)
        assertEquals(sharedClient.interceptors, streamingClient.interceptors)
    }

    private suspend fun registerServer(
        scope: CoroutineScope,
        extensionsJson: String,
        fileName: String,
        authMode: AuthMode = AuthMode.SUBSONIC_TOKEN_SALT,
        secret: String = "secret-pass",
        fallbackUrl: String? = null,
        resolver: ServerEndpointResolver = ServerEndpointResolver(),
    ): Triple<ServerConfig, SubsonicApiClient, CoverArtUrlProvider> {
        val registry = TofuCertificateRegistry()
        val client = SharedOkHttpClientFactory.create(registry, TEST_APP_VERSION_NAME, readTimeoutSeconds = 2)
        val executor = SubsonicHttpExecutor(client, json, registry, resolver)
        val dataStore = PreferenceDataStoreFactory.create(
            scope = scope,
            produceFile = { tempFolder.newFile(fileName) },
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
        val urlProvider = DefaultCoverArtUrlProvider(repository, resolver, registry)

        server.enqueue(
            MockResponse().setBody(
                """{"subsonic-response":{"status":"ok","version":"1.16.1","openSubsonic":true,"openSubsonicExtensions":$extensionsJson}}""",
            ),
        )
        server.enqueue(
            MockResponse().setBody(
                """{"subsonic-response":{"status":"ok","version":"1.16.1","openSubsonic":true}}""",
            ),
        )
        val saved = repository.testAndSaveServer(
            ServerDraft(
                name = "Navidrome M6",
                primaryUrl = server.url("/music/").toString(),
                fallbackUrl = fallbackUrl,
                username = "listener",
                secret = secret,
                authMode = authMode,
                allowInsecureHttp = true,
            ),
        ).getOrThrow()
        server.takeRequest()
        server.takeRequest()
        return Triple(saved, apiClient, urlProvider)
    }

    private fun assertIdentity(request: RecordedRequest) {
        assertEquals(listOf(EXPECTED_TEST_USER_AGENT), request.headers.values("User-Agent"))
        assertEquals(listOf("WeiloX"), request.headers.values("X-Client"))
    }

    private companion object {
        const val OK_RESPONSE = """{"subsonic-response":{"status":"ok","version":"1.16.1"}}"""
    }

    private fun parseFormParamsMulti(body: String): Map<String, List<String>> {
        val result = LinkedHashMap<String, MutableList<String>>()
        body.split('&')
            .filter { it.isNotBlank() }
            .forEach { pair ->
                val idx = pair.indexOf('=')
                val key = URLDecoder.decode(pair.substring(0, idx), Charsets.UTF_8)
                val value = URLDecoder.decode(pair.substring(idx + 1), Charsets.UTF_8)
                result.getOrPut(key) { mutableListOf() }.add(value)
            }
        return result
    }
}
