package com.amplayer.navidrome.core.subsonic

import com.amplayer.navidrome.core.network.ServerDraft
import com.amplayer.navidrome.core.network.ServerRepository
import com.amplayer.navidrome.core.model.AuthMode
import com.amplayer.navidrome.core.model.OpenSubsonicCapabilities
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.subsonic.network.DefaultSubsonicApiClient
import com.amplayer.navidrome.core.subsonic.network.ServerEndpointResolver
import com.amplayer.navidrome.core.subsonic.network.SubsonicHttpExecutor
import com.amplayer.navidrome.core.network.tls.SharedOkHttpClientFactory
import com.amplayer.navidrome.core.network.tls.TofuCertificateRegistry
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URLDecoder
import java.util.concurrent.TimeUnit

class SubsonicShareApiTest {

    @Test
    fun `createShare sends single ID and parses returned share metadata`() = runTest {
        MockWebServer().use { server ->
            val api = client(server, formPost = true)
            server.enqueue(
                MockResponse().setBody(
                    """
                    {
                      "subsonic-response": {
                        "status": "ok",
                        "version": "1.16.1",
                        "type": "navidrome",
                        "shares": {
                          "share": [
                            {
                              "id": "sh-1",
                              "url": "https://music.example.com/share/sh-1",
                              "username": "listener",
                              "created": "2026-04-01T10:15:30Z",
                              "visitCount": 0,
                              "entry": [
                                { "id": "song-1", "title": "Night Drive", "artist": "Synthwave" }
                              ]
                            }
                          ]
                        }
                      }
                    }
                    """.trimIndent(),
                ),
            )

            val share = api.createShare(serverId = serverId, ids = listOf("song-1"))
            assertEquals("sh-1", share.id)
            assertEquals("https://music.example.com/share/sh-1", share.url)
            assertNull(share.description)
            assertEquals("listener", share.username)
            assertEquals("2026-04-01T10:15:30Z", share.created)
            assertNotNull(share.createdAtEpochMs)
            assertNull(share.expires)
            assertEquals(0, share.visitCount)
            assertEquals(1, share.entries.size)
            assertEquals("song-1", share.entries.single().id)
            assertEquals("Night Drive", share.entries.single().title)

            val request = server.takeNextRequest()
            assertEquals("POST", request.method)
            assertEquals("/navidrome/rest/createShare", request.requestUrl?.encodedPath)
            val params = request.formParams()
            assertEquals(listOf("song-1"), params["id"])
            assertNull(params["description"])
            assertNull(params["expires"])
        }
    }

    @Test
    fun `createShare sends multiple IDs with description and expires over GET and formPost`() = runTest {
        MockWebServer().use { server ->
            val api = client(server, formPost = false)
            val expiresMs = 1_790_000_000_000L
            server.enqueue(
                MockResponse().setBody(
                    """
                    {
                      "subsonic-response": {
                        "status": "ok",
                        "shares": {
                          "share": [
                            {
                              "id": "sh-multi",
                              "url": "https://music.example.com/share/sh-multi",
                              "description": "Road Trip Mix",
                              "username": "listener",
                              "created": "2026-04-01T10:00:00Z",
                              "expires": "2026-09-21T16:53:20Z",
                              "lastVisited": "2026-04-02T12:00:00Z",
                              "visitCount": 5,
                              "entry": [
                                { "id": "s1", "title": "Track 1", "artist": "Artist A" },
                                { "id": "s2", "title": "Track 2", "artist": "Artist B" }
                              ]
                            }
                          ]
                        }
                      }
                    }
                    """.trimIndent(),
                ),
            )

            val share = api.createShare(
                serverId = serverId,
                ids = listOf("s1", "s2"),
                description = "  Road Trip Mix  ",
                expiresEpochMs = expiresMs,
            )
            assertEquals("sh-multi", share.id)
            assertEquals("Road Trip Mix", share.description)
            assertEquals(5, share.visitCount)
            assertNotNull(share.expiresAtEpochMs)
            assertNotNull(share.lastVisitedAtEpochMs)
            assertEquals(listOf("s1", "s2"), share.entries.map { it.id })

            val request = server.takeNextRequest()
            assertEquals("GET", request.method)
            val url = requireNotNull(request.requestUrl)
            assertEquals("/navidrome/rest/createShare", url.encodedPath)
            assertEquals(listOf("s1", "s2"), url.queryParameterValues("id"))
            assertEquals(listOf("Road Trip Mix"), url.queryParameterValues("description"))
            assertEquals(listOf(expiresMs.toString()), url.queryParameterValues("expires"))
        }
    }

    @Test
    fun `getShares lists shares safely and skips malformed entries without id or url`() = runTest {
        MockWebServer().use { server ->
            val api = client(server, formPost = true)
            server.enqueue(
                MockResponse().setBody(
                    """
                    {
                      "subsonic-response": {
                        "status": "ok",
                        "shares": {
                          "share": [
                            {
                              "id": "sh-a",
                              "url": "https://music.example.com/share/a",
                              "description": "Album Share",
                              "username": "alice",
                              "created": "2026-03-01T00:00:00Z",
                              "visitCount": 12
                            },
                            {
                              "id": "",
                              "url": "https://music.example.com/share/invalid-id"
                            },
                            {
                              "id": "sh-no-url"
                            },
                            {
                              "id": 42,
                              "url": "https://music.example.com/share/42",
                              "visitCount": -3
                            }
                          ]
                        }
                      }
                    }
                    """.trimIndent(),
                ),
            )

            val shares = api.getShares(serverId)
            assertEquals(2, shares.size)
            assertEquals("sh-a", shares[0].id)
            assertEquals("Album Share", shares[0].description)
            assertEquals(12, shares[0].visitCount)
            assertEquals("42", shares[1].id)
            assertEquals("https://music.example.com/share/42", shares[1].url)
            assertEquals(0, shares[1].visitCount)

            val request = server.takeNextRequest()
            assertEquals("/navidrome/rest/getShares", request.requestUrl?.encodedPath)
        }
    }

    @Test
    fun `deleteShare sends share id and rejects blank shareId`() = runTest {
        MockWebServer().use { server ->
            val api = client(server, formPost = true)
            server.enqueue(MockResponse().setBody("""{"subsonic-response":{"status":"ok"}}"""))

            api.deleteShare(serverId, "sh-delete-1")

            val request = server.takeNextRequest()
            assertEquals("POST", request.method)
            assertEquals("/navidrome/rest/deleteShare", request.requestUrl?.encodedPath)
            assertEquals(listOf("sh-delete-1"), request.formParams()["id"])

            val blankError = runCatching { api.deleteShare(serverId, "   ") }.exceptionOrNull()
            assertTrue(blankError is IllegalArgumentException)
            assertEquals(1, server.requestCount)
        }
    }

    @Test
    fun `createShare propagates Subsonic error 50 when sharing is disabled`() = runTest {
        MockWebServer().use { server ->
            val api = client(server, formPost = true)
            server.enqueue(
                MockResponse().setBody(
                    """
                    {
                      "subsonic-response": {
                        "status": "failed",
                        "version": "1.16.1",
                        "error": {
                          "code": 50,
                          "message": "Sharing is disabled on this server"
                        }
                      }
                    }
                    """.trimIndent(),
                ),
            )

            val error = runCatching {
                api.createShare(serverId, listOf("song-1"))
            }.exceptionOrNull()

            assertTrue("Expected SubsonicApiException, got $error", error is SubsonicApiException)
            error as SubsonicApiException
            assertEquals(SubsonicApiException.ERROR_NOT_AUTHORIZED, error.code)
            assertTrue(error.isAuthorizationError)
            assertEquals("Sharing is disabled on this server", error.message)
        }
    }

    private fun client(
        primary: MockWebServer,
        formPost: Boolean = false,
        authMode: AuthMode = AuthMode.SUBSONIC_TOKEN_SALT,
    ): SubsonicApiClient {
        val server = ServerConfig(
            id = serverId,
            name = "test-server",
            primaryUrl = primary.url("/navidrome/").toString(),
            username = "listener",
            authMode = authMode,
            allowInsecureHttp = true,
            capabilities = OpenSubsonicCapabilities(
                serverType = "navidrome",
                formPostVersion = if (formPost) 1 else null,
            ),
        )
        val repository = object : ServerRepository {
            override val servers = flowOf(persistentListOf(server))
            override val activeServer = flowOf(server)
            override suspend fun getDecryptedSecret(serverId: ServerId) = "test-secret"
            override suspend fun testAndSaveServer(draft: ServerDraft): Nothing = error("unused")
            override suspend fun saveLocalFolderServer(name: String, folderUri: String, existingId: ServerId?): Nothing = error("unused")
            override suspend fun setActiveServer(serverId: ServerId): Nothing = error("unused")
            override suspend fun deleteServer(serverId: ServerId): Nothing = error("unused")
            override suspend fun updateMusicFolder(serverId: ServerId, folderId: String?): Nothing = error("unused")
        }
        val registry = TofuCertificateRegistry()
        val executor = SubsonicHttpExecutor(
            SharedOkHttpClientFactory.create(registry, TEST_APP_VERSION_NAME, readTimeoutSeconds = 2),
            Json { ignoreUnknownKeys = true },
            registry,
            ServerEndpointResolver(),
        )
        return DefaultSubsonicApiClient(repository, executor)
    }

    private fun MockWebServer.takeNextRequest(): RecordedRequest = requireNotNull(takeRequest(2, TimeUnit.SECONDS))

    private fun RecordedRequest.formParams(): Map<String, List<String>> = body.readUtf8().split('&')
        .map { it.split('=', limit = 2) }
        .groupBy({ URLDecoder.decode(it[0], Charsets.UTF_8) }, { URLDecoder.decode(it[1], Charsets.UTF_8) })

    private companion object {
        val serverId = ServerId("test-shares")
    }
}
