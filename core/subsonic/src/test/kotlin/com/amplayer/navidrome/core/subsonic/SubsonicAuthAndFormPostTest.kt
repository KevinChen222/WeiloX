package com.amplayer.navidrome.core.subsonic

import com.amplayer.navidrome.core.network.AesGcmJvmCredentialCipher
import com.amplayer.navidrome.core.network.ServerDraft
import com.amplayer.navidrome.core.network.ServerRepository
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.amplayer.navidrome.core.model.AuthMode
import com.amplayer.navidrome.core.subsonic.auth.SubsonicAuthGenerator
import com.amplayer.navidrome.core.model.AlbumListType
import com.amplayer.navidrome.core.subsonic.network.DefaultSubsonicApiClient
import com.amplayer.navidrome.core.subsonic.network.ServerEndpointResolver
import com.amplayer.navidrome.core.subsonic.network.SubsonicHttpExecutor
import com.amplayer.navidrome.core.network.storage.DataStoreServerRepository
import com.amplayer.navidrome.core.network.tls.SharedOkHttpClientFactory
import com.amplayer.navidrome.core.network.tls.TofuCertificateRegistry
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.URLDecoder

class SubsonicAuthAndFormPostTest {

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

    private fun createStack(scope: kotlinx.coroutines.CoroutineScope): Triple<ServerRepository, SubsonicApiClient, TofuCertificateRegistry> {
        val registry = TofuCertificateRegistry()
        val client = SharedOkHttpClientFactory.create(registry, TEST_APP_VERSION_NAME)
        val resolver = ServerEndpointResolver()
        val executor = SubsonicHttpExecutor(client, json, registry, resolver)
        val dataStore = PreferenceDataStoreFactory.create(
            scope = scope,
            produceFile = { tempFolder.newFile("servers_${System.nanoTime()}.preferences_pb") },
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
        return Triple(repository, apiClient, registry)
    }

    @Test
    fun `negotiates OpenSubsonic capabilities and sends formPost with dynamic MD5 salt and zero plaintext password`() = runTest {
        val (repository, apiClient, _) = createStack(backgroundScope)

        // 1. Unauthenticated getOpenSubsonicExtensions
        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "subsonic-response": {
                    "status": "ok",
                    "version": "1.16.1",
                    "type": "navidrome",
                    "serverVersion": "0.55.0",
                    "openSubsonic": true,
                    "openSubsonicExtensions": [
                      {"name": "formPost", "versions": [1]},
                      {"name": "transcodeOffset", "versions": [1]},
                      {"name": "songLyrics", "versions": [1, 2]},
                      {"name": "apiKeyAuthentication", "versions": [1]}
                    ]
                  }
                }
                """.trimIndent(),
            ),
        )
        // 2. Authenticated ping (expects POST formPost)
        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "subsonic-response": {
                    "status": "ok",
                    "version": "1.16.1",
                    "type": "navidrome",
                    "serverVersion": "0.55.0",
                    "openSubsonic": true
                  }
                }
                """.trimIndent(),
            ),
        )
        // 3. Subsequent getAlbumList2 (expects POST formPost with fresh salt)
        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "subsonic-response": {
                    "status": "ok",
                    "version": "1.16.1",
                    "albumList2": { "album": [] }
                  }
                }
                """.trimIndent(),
            ),
        )

        val baseUrlWithSubpath = server.url("/navidrome/").toString()
        val saved = repository.testAndSaveServer(
            ServerDraft(
                name = "Home NAS",
                primaryUrl = baseUrlWithSubpath,
                username = "alice",
                secret = "SuperSecret#2026",
                authMode = AuthMode.SUBSONIC_TOKEN_SALT,
                allowInsecureHttp = true,
            ),
        ).getOrThrow()

        assertTrue(saved.capabilities.isOpenSubsonic)
        assertTrue(saved.capabilities.supportsFormPost)
        assertTrue(saved.capabilities.supportsTranscodeOffset)
        assertTrue(saved.capabilities.supportsSongLyrics)
        assertTrue(saved.capabilities.supportsEnhancedSongLyrics)
        assertTrue(saved.capabilities.supportsApiKeyAuth)
        assertEquals("navidrome", saved.capabilities.serverType)
        assertEquals("0.55.0", saved.capabilities.serverVersion)

        apiClient.getAlbumList2(saved.id, type = AlbumListType.NEWEST, size = 50, offset = 0)

        // Inspect Request 1: unauthenticated GET /navidrome/rest/getOpenSubsonicExtensions
        val extReq = server.takeRequest()
        assertEquals("GET", extReq.method)
        assertEquals("/navidrome/rest/getOpenSubsonicExtensions", extReq.requestUrl?.encodedPath)
        assertNull(extReq.requestUrl?.queryParameter("u"))
        assertNull(extReq.requestUrl?.queryParameter("p"))
        assertNull(extReq.requestUrl?.queryParameter("t"))
        assertEquals("1.16.1", extReq.requestUrl?.queryParameter("v"))
        assertEquals("WeiloX", extReq.requestUrl?.queryParameter("c"))
        assertEquals(EXPECTED_TEST_USER_AGENT, extReq.getHeader("User-Agent"))
        assertEquals("WeiloX", extReq.getHeader("X-Client"))
        assertEquals("json", extReq.requestUrl?.queryParameter("f"))

        // Inspect Request 2: POST /navidrome/rest/ping with formPost body
        val pingReq = server.takeRequest()
        assertEquals("POST", pingReq.method)
        assertEquals("/navidrome/rest/ping", pingReq.requestUrl?.encodedPath)
        assertTrue(pingReq.requestUrl?.queryParameterNames.orEmpty().isEmpty())
        assertTrue(pingReq.getHeader("Content-Type").orEmpty().startsWith("application/x-www-form-urlencoded"))

        val pingParams = parseFormBody(pingReq.body.readUtf8())
        assertFalse("Plaintext password parameter 'p' must never be sent", pingParams.containsKey("p"))
        assertEquals("alice", pingParams["u"])
        assertEquals("1.16.1", pingParams["v"])
        assertEquals("WeiloX", pingParams["c"])
        assertEquals(EXPECTED_TEST_USER_AGENT, pingReq.getHeader("User-Agent"))
        assertEquals("WeiloX", pingReq.getHeader("X-Client"))
        assertEquals("json", pingParams["f"])
        val salt1 = requireNotNull(pingParams["s"])
        assertTrue("Salt must be >= 12 chars, got ${salt1.length}", salt1.length >= 12)
        assertEquals(SubsonicAuthGenerator.md5Hex("SuperSecret#2026$salt1"), pingParams["t"])

        // Inspect Request 3: POST /navidrome/rest/getAlbumList2 with a fresh dynamic salt
        val albumsReq = server.takeRequest()
        assertEquals("POST", albumsReq.method)
        assertEquals("/navidrome/rest/getAlbumList2", albumsReq.requestUrl?.encodedPath)
        assertTrue(albumsReq.requestUrl?.queryParameterNames.orEmpty().isEmpty())
        val albumParams = parseFormBody(albumsReq.body.readUtf8())
        assertFalse(albumParams.containsKey("p"))
        val salt2 = requireNotNull(albumParams["s"])
        assertTrue(salt2.length >= 12)
        assertNotEquals("Every request must use a fresh random salt", salt1, salt2)
        assertEquals(SubsonicAuthGenerator.md5Hex("SuperSecret#2026$salt2"), albumParams["t"])
        assertEquals("newest", albumParams["type"])
        assertEquals("50", albumParams["size"])
    }

    @Test
    fun `parses Subsonic code 40 authentication error and supports OpenSubsonic API Key mode`() = runTest {
        val (repository, _, _) = createStack(backgroundScope)

        // Legacy server (no formPost) returning code=40 on ping
        server.enqueue(MockResponse().setResponseCode(404))
        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "subsonic-response": {
                    "status": "failed",
                    "version": "1.16.1",
                    "error": {
                      "code": 40,
                      "message": "Wrong username or password."
                    }
                  }
                }
                """.trimIndent(),
            ),
        )

        val failedResult = repository.testAndSaveServer(
            ServerDraft(
                name = "Legacy Server",
                primaryUrl = server.url("/").toString(),
                username = "bob",
                secret = "wrong-pass",
                allowInsecureHttp = true,
            ),
        )
        assertTrue(failedResult.isFailure)
        val apiError = failedResult.exceptionOrNull() as SubsonicApiException
        assertEquals(40, apiError.code)
        assertEquals("Wrong username or password.", apiError.message)
        assertTrue(apiError.isAuthenticationError)

        // Drain the two requests from failed attempt
        server.takeRequest()
        val failedPingReq = server.takeRequest()
        assertEquals("GET", failedPingReq.method)
        assertNull(failedPingReq.requestUrl?.queryParameter("p"))

        // Now test OpenSubsonic API Key mode without formPost (GET)
        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "subsonic-response": {
                    "status": "ok",
                    "version": "1.16.1",
                    "openSubsonic": true,
                    "openSubsonicExtensions": [
                      {"name": "apiKeyAuthentication", "versions": [1]}
                    ]
                  }
                }
                """.trimIndent(),
            ),
        )
        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "subsonic-response": {
                    "status": "ok",
                    "version": "1.16.1",
                    "openSubsonic": true
                  }
                }
                """.trimIndent(),
            ),
        )

        val apiKeySaved = repository.testAndSaveServer(
            ServerDraft(
                name = "API Key Server",
                primaryUrl = server.url("/").toString(),
                username = "bob",
                secret = "nd-api-key-998877",
                authMode = AuthMode.OPEN_SUBSONIC_API_KEY,
                allowInsecureHttp = true,
            ),
        ).getOrThrow()

        assertEquals(AuthMode.OPEN_SUBSONIC_API_KEY, apiKeySaved.authMode)
        server.takeRequest() // getOpenSubsonicExtensions
        val apiKeyPingReq = server.takeRequest()
        assertEquals("GET", apiKeyPingReq.method)
        assertEquals("nd-api-key-998877", apiKeyPingReq.requestUrl?.queryParameter("apiKey"))
        assertNull(apiKeyPingReq.requestUrl?.queryParameter("u"))
        assertNull(apiKeyPingReq.requestUrl?.queryParameter("t"))
        assertNull(apiKeyPingReq.requestUrl?.queryParameter("s"))
        assertNull(apiKeyPingReq.requestUrl?.queryParameter("p"))
    }

    private fun parseFormBody(body: String): Map<String, String> =
        body.split('&')
            .filter { it.isNotBlank() }
            .associate { pair ->
                val idx = pair.indexOf('=')
                val key = URLDecoder.decode(pair.substring(0, idx), Charsets.UTF_8)
                val value = URLDecoder.decode(pair.substring(idx + 1), Charsets.UTF_8)
                key to value
            }
}
