package com.amplayer.navidrome.core.subsonic

import com.amplayer.navidrome.core.network.ServerDraft
import com.amplayer.navidrome.core.network.ServerRepository
import com.amplayer.navidrome.core.model.AuthMode
import com.amplayer.navidrome.core.model.OpenSubsonicCapabilities
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.subsonic.auth.SubsonicAuthGenerator
import com.amplayer.navidrome.core.subsonic.network.DefaultSubsonicApiClient
import com.amplayer.navidrome.core.subsonic.network.ServerEndpointResolver
import com.amplayer.navidrome.core.subsonic.network.SubsonicHttpExecutor
import com.amplayer.navidrome.core.subsonic.network.SubsonicHttpStatusException
import com.amplayer.navidrome.core.network.tls.SharedOkHttpClientFactory
import com.amplayer.navidrome.core.network.tls.TofuCertificateRegistry
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.URLDecoder
import java.util.concurrent.TimeUnit

class SubsonicPlaylistWriteTest {
    @Test
    fun `create uses private formPost and retains duplicate songs and salted auth`() = runTest {
        MockWebServer().use { server ->
            val api = client(server, formPost = true)
            val songs = listOf("a+&", "歌 /b", "a+&")
            // Navidrome omits public when false.
            server.enqueue(playlist(""", "entry":[{"id":"a+&","title":"A"},{"id":"歌 /b","title":"B"},{"id":"a+&","title":"A"}]"""))
            server.enqueue(playlist(""", "public":false"""))

            val created = api.createPlaylist(serverId, "歌单 +&", songs)
            assertEquals("playlist", created.playlist.id)
            assertEquals(serverId, created.playlist.serverId)
            assertFalse(created.playlist.isPublic)
            assertEquals(songs, created.songs.map { it.id })
            api.createPlaylist(serverId, "Empty")

            val request = server.takeNextRequest()
            assertEquals("POST", request.method)
            assertEquals("/navidrome/rest/createPlaylist", request.requestUrl?.encodedPath)
            assertNull(request.requestUrl?.encodedQuery)
            assertTrue(request.getHeader("Content-Type").orEmpty().startsWith("application/x-www-form-urlencoded"))
            val params = request.formParams()
            assertEquals(listOf("歌单 +&"), params["name"])
            assertEquals(listOf("false"), params["public"])
            assertEquals(songs, params["songId"])
            val salt = assertSaltAuth(params)
            val emptyParams = server.takeNextRequest().formParams()
            assertNull(emptyParams["songId"])
            assertEquals(listOf("false"), emptyParams["public"])
            assertNotEquals(salt, assertSaltAuth(emptyParams))
        }
    }

    @Test
    fun `createPlaylist with playlistId verifies private target sends public false and replaces tracks`() = runTest {
        MockWebServer().use { server ->
            val api = client(server, formPost = true, serverType = "other")
            server.enqueue(playlist())
            server.enqueue(playlist(""", "public":false, "entry":[{"id":"s1","title":"One"},{"id":"s2","title":"Two"}]"""))
            server.enqueue(playlist(""", "public":false"""))
            server.enqueue(ok())
            server.enqueue(playlist(""", "entry":[{"id":"s3","title":"Three"}]"""))

            val replaced = api.createPlaylist(
                serverId = serverId,
                name = "Daily Mix",
                songIds = listOf("s1", "s2"),
                playlistId = "playlist",
            )
            assertEquals("playlist", replaced.playlist.id)
            assertFalse(replaced.playlist.isPublic)
            assertEquals(listOf("s1", "s2"), replaced.songs.map { it.id })

            val preCheckReq = server.takeNextRequest()
            assertEquals("/navidrome/rest/getPlaylist", preCheckReq.requestUrl?.encodedPath)
            assertEquals(listOf("playlist"), preCheckReq.formParams()["id"])

            val replaceReq = server.takeNextRequest()
            assertEquals("POST", replaceReq.method)
            assertEquals("/navidrome/rest/createPlaylist", replaceReq.requestUrl?.encodedPath)
            val replaceParams = replaceReq.formParams()
            assertEquals(listOf("playlist"), replaceParams["playlistId"])
            assertEquals(listOf("Daily Mix"), replaceParams["name"])
            assertEquals(listOf("false"), replaceParams["public"])
            assertEquals(listOf("s1", "s2"), replaceParams["songId"])

            val fallbackLoaded = api.createPlaylist(
                serverId = serverId,
                name = "",
                songIds = listOf("s3"),
                playlistId = "playlist",
            )
            assertEquals(listOf("s3"), fallbackLoaded.songs.map { it.id })
            val fallbackPreCheck = server.takeNextRequest()
            assertEquals("/navidrome/rest/getPlaylist", fallbackPreCheck.requestUrl?.encodedPath)
            assertEquals(listOf("playlist"), fallbackPreCheck.formParams()["id"])
            val legacyReplaceParams = server.takeNextRequest().formParams()
            assertEquals(listOf("playlist"), legacyReplaceParams["playlistId"])
            assertNull(legacyReplaceParams["name"])
            assertEquals(listOf("false"), legacyReplaceParams["public"])
            assertEquals(listOf("s3"), legacyReplaceParams["songId"])
            val getReq = server.takeNextRequest()
            assertEquals("/navidrome/rest/getPlaylist", getReq.requestUrl?.encodedPath)
            assertEquals(listOf("playlist"), getReq.formParams()["id"])
            assertEquals(5, server.requestCount)

            val blankIdError = runCatching {
                api.createPlaylist(serverId, name = "Daily Mix", songIds = listOf("s1"), playlistId = "   ")
            }.exceptionOrNull()
            assertTrue(blankIdError is IllegalArgumentException)
            assertEquals(5, server.requestCount)
        }
    }

    @Test
    fun `createPlaylist with playlistId refuses to overwrite an existing public playlist`() = runTest {
        MockWebServer().use { server ->
            val api = client(server, formPost = true)
            server.enqueue(playlist(""", "public":true"""))

            val error = runCatching {
                api.createPlaylist(
                    serverId = serverId,
                    name = "Daily Mix",
                    songIds = listOf("s1"),
                    playlistId = "playlist",
                )
            }.exceptionOrNull()

            assertTrue(error is PlaylistPrivacyException)
            error as PlaylistPrivacyException
            assertEquals("playlist", error.playlistId)
            val preCheck = server.takeNextRequest()
            assertEquals("/navidrome/rest/getPlaylist", preCheck.requestUrl?.encodedPath)
            assertEquals(listOf("playlist"), preCheck.formParams()["id"])
            assertEquals(1, server.requestCount)
        }
    }

    @Test
    fun `createPlaylist with playlistId forces relock to private when direct response turns public`() = runTest {
        for (relockAllowed in listOf(true, false)) {
            MockWebServer().use { server ->
                val api = client(server, formPost = true)
                server.enqueue(playlist(""", "public":false"""))
                server.enqueue(playlist(""", "public":true, "entry":[{"id":"s1","title":"One"}]"""))
                server.enqueue(if (relockAllowed) ok() else MockResponse().setResponseCode(403))

                val error = runCatching {
                    api.createPlaylist(
                        serverId = serverId,
                        name = "Daily Mix",
                        songIds = listOf("s1"),
                        playlistId = "playlist",
                    )
                }.exceptionOrNull()

                assertTrue(error is PlaylistPrivacyException)
                error as PlaylistPrivacyException
                assertEquals("playlist", error.playlistId)
                assertEquals(!relockAllowed, (error.cause as? SubsonicApiException)?.isAuthorizationError == true)

                assertEquals("/navidrome/rest/getPlaylist", server.takeNextRequest().requestUrl?.encodedPath)
                val writeReq = server.takeNextRequest()
                assertEquals("/navidrome/rest/createPlaylist", writeReq.requestUrl?.encodedPath)
                assertEquals(listOf("false"), writeReq.formParams()["public"])
                val relockReq = server.takeNextRequest()
                assertEquals("/navidrome/rest/updatePlaylist", relockReq.requestUrl?.encodedPath)
                val relockParams = relockReq.formParams()
                assertEquals(listOf("playlist"), relockParams["playlistId"])
                assertEquals(listOf("false"), relockParams["public"])
                assertEquals(3, server.requestCount)
            }
        }
    }

    @Test
    fun `createPlaylist with playlistId forces relock to private when fallback getPlaylist returns public`() = runTest {
        MockWebServer().use { server ->
            val api = client(server, formPost = true)
            server.enqueue(playlist(""", "public":false"""))
            server.enqueue(ok())
            server.enqueue(playlist(""", "public":true, "entry":[{"id":"s1","title":"One"}]"""))
            server.enqueue(ok())

            val error = runCatching {
                api.createPlaylist(
                    serverId = serverId,
                    name = "Daily Mix",
                    songIds = listOf("s1"),
                    playlistId = "playlist",
                )
            }.exceptionOrNull()

            assertTrue(error is PlaylistPrivacyException)
            error as PlaylistPrivacyException
            assertEquals("playlist", error.playlistId)
            assertNull(error.cause)

            assertEquals("/navidrome/rest/getPlaylist", server.takeNextRequest().requestUrl?.encodedPath)
            val writeReq = server.takeNextRequest()
            assertEquals("/navidrome/rest/createPlaylist", writeReq.requestUrl?.encodedPath)
            assertEquals(listOf("false"), writeReq.formParams()["public"])
            assertEquals("/navidrome/rest/getPlaylist", server.takeNextRequest().requestUrl?.encodedPath)
            val relockReq = server.takeNextRequest()
            assertEquals("/navidrome/rest/updatePlaylist", relockReq.requestUrl?.encodedPath)
            val relockParams = relockReq.formParams()
            assertEquals(listOf("playlist"), relockParams["playlistId"])
            assertEquals(listOf("false"), relockParams["public"])
            assertEquals(4, server.requestCount)
        }
    }

    @Test
    fun `update uses legacy GET API key and preserves add and remove order and empty comment`() = runTest {
        MockWebServer().use { server ->
            val api = client(server, authMode = AuthMode.OPEN_SUBSONIC_API_KEY)
            server.enqueue(tokenInfo("key-owner"))
            server.enqueue(playlist(owner = "key-owner"))
            server.enqueue(ok())
            api.updatePlaylist(serverId, "playlist", comment = "", isPublic = false,
                songIdsToAdd = listOf("z+", "a&", "z+"), songIndexesToRemove = listOf(3, 0, 2))
            val lookup = requireNotNull(server.takeNextRequest().requestUrl)
            assertEquals("/navidrome/rest/tokenInfo", lookup.encodedPath)
            assertEquals(setOf("apiKey", "v", "c", "f"), lookup.queryParameterNames)
            assertEquals(secret, lookup.queryParameter("apiKey"))
            val detail = requireNotNull(server.takeNextRequest().requestUrl)
            assertEquals("/navidrome/rest/getPlaylist", detail.encodedPath)
            assertEquals(setOf("apiKey", "v", "c", "f", "id"), detail.queryParameterNames)
            val request = server.takeNextRequest()
            assertEquals("GET", request.method)
            val url = requireNotNull(request.requestUrl)
            assertEquals("/navidrome/rest/updatePlaylist", url.encodedPath)
            assertEquals("playlist", url.queryParameter("playlistId"))
            assertEquals(listOf("z+", "a&", "z+"), url.queryParameterValues("songIdToAdd"))
            assertEquals(listOf("3", "0", "2"), url.queryParameterValues("songIndexToRemove"))
            assertEquals("false", url.queryParameter("public"))
            assertEquals("", url.queryParameter("comment"))
            assertEquals(secret, url.queryParameter("apiKey"))
            assertEquals("1.16.1", url.queryParameter("v"))
            assertEquals("WeiloX", url.queryParameter("c"))
            assertEquals("json", url.queryParameter("f"))
            assertTrue(listOf("u", "p", "s", "t", "name").none(url.queryParameterNames::contains))
        }
    }

    @Test
    fun `playlist username uses local salted config and tokenInfo for API key`() = runTest {
        MockWebServer().use { server ->
            val salted = client(server, credential = null)
            assertEquals("listener", salted.getPlaylistUsername(serverId))
            assertNull(salted.getPlaylistUsername(ServerId("unknown")))
            assertNull(client(server, authMode = AuthMode.OPEN_SUBSONIC_API_KEY, credential = null).getPlaylistUsername(serverId))
            assertEquals(0, server.requestCount)

            val api = client(server, formPost = true, authMode = AuthMode.OPEN_SUBSONIC_API_KEY)
            server.enqueue(tokenInfo("key-owner"))
            assertEquals("key-owner", api.getPlaylistUsername(serverId))
            val request = server.takeNextRequest()
            assertEquals("POST", request.method)
            assertEquals("/navidrome/rest/tokenInfo", request.requestUrl?.encodedPath)
            assertNull(request.requestUrl?.encodedQuery)
            assertEquals(
                mapOf("apiKey" to listOf(secret), "v" to listOf("1.16.1"), "c" to listOf("WeiloX"), "f" to listOf("json")),
                request.formParams(),
            )
        }
    }

    @Test
    fun `API key cannot update a playlist owned by configured alias or marked readonly`() = runTest {
        MockWebServer().use { server ->
            val api = client(server, authMode = AuthMode.OPEN_SUBSONIC_API_KEY)
            for (detail in listOf(playlist(owner = "listener"), playlist(""", "readonly":true""", owner = "key-owner"))) {
                server.enqueue(tokenInfo("key-owner"))
                server.enqueue(detail)
                val error = runCatching { api.updatePlaylist(serverId, "playlist", name = "Rename") }.exceptionOrNull()
                assertTrue(error?.isPlaylistPermissionDenied() == true)
                assertEquals("/navidrome/rest/tokenInfo", server.takeNextRequest().requestUrl?.encodedPath)
                assertEquals("/navidrome/rest/getPlaylist", server.takeNextRequest().requestUrl?.encodedPath)
            }
            assertEquals(4, server.requestCount)
        }
    }

    @Test
    fun `unavailable tokenInfo returns null and blocks writes on all routes`() = runTest {
        MockWebServer().use { primary ->
            MockWebServer().use { fallback ->
                val api = client(primary, fallback = fallback, authMode = AuthMode.OPEN_SUBSONIC_API_KEY)
                val failures = listOf(
                    ok(),
                    tokenInfo("   "),
                    MockResponse().setBody("""{"subsonic-response":{"status":"ok","tokenInfo":{"username":123}}}"""),
                    MockResponse().setBody("""{"subsonic-response":{"status":"failed","error":{"code":44}}}"""),
                    MockResponse().setResponseCode(404),
                    MockResponse().setResponseCode(503).setHeader("Retry-After", "0"),
                    MockResponse().setResponseCode(302).setHeader("Location", fallback.url("/rest/tokenInfo")),
                )
                fallback.enqueue(tokenInfo("listener"))
                for (failure in failures) {
                    primary.enqueue(failure)
                    primary.enqueue(failure)
                    assertNull(api.getPlaylistUsername(serverId))
                    val error = runCatching { api.updatePlaylist(serverId, "playlist", name = "Rename") }.exceptionOrNull()
                    assertTrue(error?.isPlaylistPermissionDenied() == true)
                    repeat(2) {
                        assertEquals("/navidrome/rest/tokenInfo", primary.takeNextRequest().requestUrl?.encodedPath)
                    }
                }
                assertEquals(failures.size * 2, primary.requestCount)
                assertEquals(0, fallback.requestCount)
            }
        }
    }

    @Test
    fun `tokenInfo preserves coroutine cancellation`() = runTest {
        MockWebServer().use { server ->
            val api = client(server, authMode = AuthMode.OPEN_SUBSONIC_API_KEY)
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            val result = CompletableDeferred<Throwable?>()
            val lookup = launch(start = CoroutineStart.UNDISPATCHED) {
                result.complete(runCatching { api.getPlaylistUsername(serverId) }.exceptionOrNull())
            }
            assertEquals("/navidrome/rest/tokenInfo", server.takeNextRequest().requestUrl?.encodedPath)
            lookup.cancelAndJoin()
            assertTrue(result.await() is CancellationException)
            assertEquals(1, server.requestCount)
        }
    }

    @Test
    fun `unknown server fails before sending a request`() = runTest {
        MockWebServer().use { server ->
            server.start()
            val error = runCatching {
                client(server, serverType = "other").createPlaylist(serverId, "local name", listOf("private song"))
            }.exceptionOrNull()
            assertTrue(error is PrivatePlaylistCreationUnsupportedException)
            assertFalse(error!!.isPlaylistPermissionDenied())
            assertEquals(0, server.requestCount)
        }
    }

    @Test
    fun `unexpected public playlist is deleted and failure is surfaced even if cleanup is forbidden`() = runTest {
        for (cleanupAllowed in listOf(true, false)) {
            MockWebServer().use { server ->
                val api = client(server)
                server.enqueue(playlist(""", "public":true"""))
                server.enqueue(if (cleanupAllowed) ok() else MockResponse().setResponseCode(403))
                val error = runCatching { api.createPlaylist(serverId, "Private") }.exceptionOrNull()
                assertTrue(error is PlaylistPrivacyException)
                error as PlaylistPrivacyException
                assertEquals("playlist", error.playlistId)
                assertEquals(!cleanupAllowed, (error.cause as? SubsonicApiException)?.isAuthorizationError == true)
                assertEquals("false", server.takeNextRequest().requestUrl?.queryParameter("public"))
                val cleanup = server.takeNextRequest().requestUrl
                assertEquals("/navidrome/rest/deletePlaylist", cleanup?.encodedPath)
                assertEquals("playlist", cleanup?.queryParameter("id"))
                assertEquals(2, server.requestCount)
            }
        }
    }

    @Test
    fun `empty success payload cannot confirm private creation`() = runTest {
        MockWebServer().use { server ->
            val api = client(server)
            server.enqueue(ok())
            val error = runCatching { api.createPlaylist(serverId, "Private") }.exceptionOrNull()
            assertTrue(error is PlaylistPrivacyException && error.playlistId == null)
            assertEquals(1, server.requestCount)
        }
    }

    @Test
    fun `smart read-only foreign or unknown owner never sends update`() = runTest {
        MockWebServer().use { server ->
            val api = client(server)
            val cases = listOf(
                Triple("listener", """, "isSmart":true""", PlaylistWriteRestriction.SMART),
                Triple("listener", """, "readonly":true""", PlaylistWriteRestriction.READ_ONLY),
                Triple("another-user", "", PlaylistWriteRestriction.NOT_OWNER),
                Triple("   ", "", PlaylistWriteRestriction.NOT_OWNER),
                Triple(null, "", PlaylistWriteRestriction.NOT_OWNER),
            )
            for ((owner, fields, restriction) in cases) {
                server.enqueue(playlist(fields, owner = owner))
                server.enqueue(playlist(fields, owner = owner))
                val playlist = api.getPlaylist(serverId, "playlist").playlist
                assertEquals(restriction, playlist.writeRestriction("listener"))
                val error = runCatching {
                    api.updatePlaylist(serverId, "playlist", songIdsToAdd = listOf("song"))
                }.exceptionOrNull()
                assertTrue(error?.isPlaylistPermissionDenied() == true)
                repeat(2) {
                    assertEquals("/navidrome/rest/getPlaylist", server.takeNextRequest().requestUrl?.encodedPath)
                }
            }
            assertEquals(cases.size * 2, server.requestCount)
        }
    }

    @Test
    fun `protocol error 50 and plain HTTP 403 are classifiable on the write itself`() = runTest {
        MockWebServer().use { server ->
            val api = client(server)
            for (status in listOf(null, 403)) {
                server.enqueue(playlist())
                server.enqueue(if (status == null) MockResponse().setBody(
                    """{"subsonic-response":{"status":"failed","error":{"code":50,"message":"Denied"}}}""",
                ) else MockResponse().setResponseCode(status).setBody("Forbidden"))
                val error = runCatching {
                    api.updatePlaylist(serverId, "playlist", name = "New name")
                }.exceptionOrNull()
                assertTrue(error is SubsonicApiException)
                error as SubsonicApiException
                assertEquals(50, error.code)
                assertEquals(status, error.httpStatusCode)
                assertTrue(error.isPlaylistPermissionDenied())
                assertFalse(error.isAuthenticationError)
            }
            assertEquals(4, server.requestCount)
        }
    }

    @Test
    fun `GET creation never retries 503 Retry-After zero or redirects to fallback`() = runTest {
        MockWebServer().use { primary ->
            MockWebServer().use { fallback ->
                val api = client(primary, fallback = fallback)
                primary.enqueue(MockResponse().setResponseCode(503).setHeader("Retry-After", "0"))
                primary.enqueue(MockResponse().setResponseCode(302).setHeader("Location", fallback.url("/redirect")))
                primary.enqueue(playlist())
                fallback.enqueue(playlist())
                for (status in listOf(503, 302)) {
                    val error = runCatching { api.createPlaylist(serverId, "Private") }.exceptionOrNull()
                    assertTrue(error is SubsonicHttpStatusException && error.statusCode == status)
                }
                assertEquals(2, primary.requestCount)
                assertEquals(0, fallback.requestCount)
            }
        }
    }

    @Test
    fun `formPost update never replays after server receives write and disconnects`() = runTest {
        MockWebServer().use { primary ->
            MockWebServer().use { fallback ->
                val api = client(primary, fallback = fallback, formPost = true)
                primary.enqueue(playlist())
                primary.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
                primary.enqueue(ok())
                fallback.enqueue(ok())
                val error = runCatching {
                    api.updatePlaylist(serverId, "playlist", songIdsToAdd = listOf("song-1", "song-2", "song-1"))
                }.exceptionOrNull()
                assertTrue(error is IOException)
                primary.takeNextRequest()
                val update = primary.takeNextRequest()
                assertEquals("POST", update.method)
                assertEquals("/navidrome/rest/updatePlaylist", update.requestUrl?.encodedPath)
                val params = update.formParams()
                assertEquals(listOf("song-1", "song-2", "song-1"), params["songIdToAdd"])
                assertNull(params["public"])
                assertEquals(2, primary.requestCount)
                assertEquals(0, fallback.requestCount)
            }
        }
    }

    private fun client(
        primary: MockWebServer,
        fallback: MockWebServer? = null,
        formPost: Boolean = false,
        serverType: String = "navidrome",
        authMode: AuthMode = AuthMode.SUBSONIC_TOKEN_SALT,
        credential: String? = secret,
    ): SubsonicApiClient {
        val server = ServerConfig(
            serverId, "test-server", primary.url("/navidrome/").toString(),
            fallbackUrl = fallback?.url("/navidrome/")?.toString(), username = "listener", authMode = authMode,
            allowInsecureHttp = true,
            capabilities = OpenSubsonicCapabilities(serverType = serverType, formPostVersion = if (formPost) 1 else null),
        )
        val repository = object : ServerRepository {
            override val servers = flowOf(persistentListOf(server))
            override val activeServer = flowOf(server)
            override suspend fun getDecryptedSecret(serverId: ServerId) = credential
            override suspend fun testAndSaveServer(draft: ServerDraft): Nothing = error("unused")
            override suspend fun saveLocalFolderServer(name: String, folderUri: String, existingId: ServerId?): Nothing = error("unused")
            override suspend fun setActiveServer(serverId: ServerId): Nothing = error("unused")
            override suspend fun deleteServer(serverId: ServerId): Nothing = error("unused")
            override suspend fun updateMusicFolder(serverId: ServerId, folderId: String?): Nothing = error("unused")
        }
        val registry = TofuCertificateRegistry()
        val executor = SubsonicHttpExecutor(
            SharedOkHttpClientFactory.create(registry, TEST_APP_VERSION_NAME, readTimeoutSeconds = 2),
            Json { ignoreUnknownKeys = true }, registry, ServerEndpointResolver(),
        )
        return DefaultSubsonicApiClient(repository, executor)
    }

    private fun MockWebServer.takeNextRequest(): RecordedRequest = requireNotNull(takeRequest(2, TimeUnit.SECONDS))

    private fun RecordedRequest.formParams(): Map<String, List<String>> = body.readUtf8().split('&')
        .map { it.split('=', limit = 2) }
        .groupBy({ URLDecoder.decode(it[0], Charsets.UTF_8) }, { URLDecoder.decode(it[1], Charsets.UTF_8) })

    private fun assertSaltAuth(params: Map<String, List<String>>): String {
        val salt = requireNotNull(params["s"]).single()
        assertTrue(salt.length >= 12)
        assertEquals(listOf("listener"), params["u"])
        assertEquals(listOf(SubsonicAuthGenerator.md5Hex(secret + salt)), params["t"])
        assertEquals(listOf("1.16.1"), params["v"])
        assertEquals(listOf("WeiloX"), params["c"])
        assertEquals(listOf("json"), params["f"])
        assertNull(params["p"])
        assertNull(params["apiKey"])
        return salt
    }

    private fun playlist(fields: String = "", owner: String? = "listener"): MockResponse {
        val ownerField = owner?.let { """, "owner":${JsonPrimitive(it)}""" }.orEmpty()
        return MockResponse().setBody(
            """{"subsonic-response":{"status":"ok","type":"navidrome","playlist":{"id":"playlist","name":"Test"$ownerField$fields}}}""",
        )
    }

    private fun tokenInfo(username: String): MockResponse = MockResponse().setBody(
        """{"subsonic-response":{"status":"ok","tokenInfo":{"username":${JsonPrimitive(username)}}}}""",
    )

    private fun ok() = MockResponse().setBody("""{"subsonic-response":{"status":"ok"}}""")

    private companion object {
        val serverId = ServerId("test-playlists")
        const val secret = "test-secret+&"
    }
}
