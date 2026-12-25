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
import java.net.URLDecoder
import java.time.Instant
import java.util.concurrent.TimeUnit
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

class SubsonicPlayQueueApiTest {

    @Test
    fun `getPlayQueue parses entries, current song, position, and ISO changed timestamp`() = runTest {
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
                        "playQueue": {
                          "current": "song-2",
                          "position": 42500,
                          "username": "listener",
                          "changed": "2026-04-12T15:30:45Z",
                          "changedBy": "Feishin",
                          "entry": [
                            { "id": "song-1", "title": "Opening", "artist": "Synth", "duration": 180 },
                            { "id": "song-2", "title": "Midnight Run", "artist": "Synth", "duration": 240 }
                          ]
                        }
                      }
                    }
                    """.trimIndent(),
                ),
            )

            val queue = api.getPlayQueue(serverId)
            assertNotNull(queue)
            queue!!
            assertEquals("song-2", queue.currentSongId)
            assertEquals(1, queue.currentIndex)
            assertEquals(42_500L, queue.positionMs)
            assertEquals("listener", queue.username)
            assertEquals("Feishin", queue.changedBy)
            assertEquals("2026-04-12T15:30:45Z", queue.changedIso)
            assertEquals(Instant.parse("2026-04-12T15:30:45Z").toEpochMilli(), queue.changedEpochMs)
            assertEquals(listOf("song-1", "song-2"), queue.entries.map { it.id })

            val request = server.takeNextRequest()
            assertEquals("POST", request.method)
            assertEquals("/navidrome/rest/getPlayQueue", request.requestUrl?.encodedPath)
        }
    }

    @Test
    fun `getPlayQueue returns null when playQueue element is absent and handles empty entry list`() = runTest {
        MockWebServer().use { server ->
            val api = client(server, formPost = false)
            server.enqueue(MockResponse().setBody("""{"subsonic-response":{"status":"ok","version":"1.16.1"}}"""))
            server.enqueue(
                MockResponse().setBody(
                    """
                    {
                      "subsonic-response": {
                        "status": "ok",
                        "playQueue": {
                          "username": "listener",
                          "changed": "not-a-timestamp",
                          "changedBy": "WebUI",
                          "position": -50,
                          "entry": []
                        }
                      }
                    }
                    """.trimIndent(),
                ),
            )

            assertNull(api.getPlayQueue(serverId))

            val emptyQueue = api.getPlayQueue(serverId)
            assertNotNull(emptyQueue)
            emptyQueue!!
            assertTrue(emptyQueue.entries.isEmpty())
            assertNull(emptyQueue.currentIndex)
            assertNull(emptyQueue.currentSongId)
            assertEquals(0L, emptyQueue.positionMs)
            assertNull(emptyQueue.changedEpochMs)
            assertEquals("WebUI", emptyQueue.changedBy)
        }
    }

    @Test
    fun `savePlayQueue sends repeated id params with current and position over formPost and GET`() = runTest {
        MockWebServer().use { server ->
            val postApi = client(server, formPost = true)
            val getApi = client(server, formPost = false)
            server.enqueue(MockResponse().setBody("""{"subsonic-response":{"status":"ok"}}"""))
            server.enqueue(MockResponse().setBody("""{"subsonic-response":{"status":"ok"}}"""))

            postApi.savePlayQueue(
                serverId = serverId,
                songIds = listOf("s1", "s2", "s3"),
                currentSongId = "s2",
                positionMs = 15_000L,
            )
            val postReq = server.takeNextRequest()
            assertEquals("POST", postReq.method)
            assertEquals("/navidrome/rest/savePlayQueue", postReq.requestUrl?.encodedPath)
            val formParams = postReq.formParams()
            assertEquals(listOf("s1", "s2", "s3"), formParams["id"])
            assertEquals(listOf("s2"), formParams["current"])
            assertEquals(listOf("15000"), formParams["position"])

            getApi.savePlayQueue(
                serverId = serverId,
                songIds = listOf("s10", "s11"),
                currentSongId = "s10",
                positionMs = 0L,
            )
            val getReq = server.takeNextRequest()
            assertEquals("GET", getReq.method)
            val url = requireNotNull(getReq.requestUrl)
            assertEquals("/navidrome/rest/savePlayQueue", url.encodedPath)
            assertEquals(listOf("s10", "s11"), url.queryParameterValues("id"))
            assertEquals(listOf("s10"), url.queryParameterValues("current"))
            assertEquals(listOf("0"), url.queryParameterValues("position"))
        }
    }

    @Test
    fun `getPlayQueueByIndex resolves duplicate tracks by exact currentIndex and parses offset ISO timestamp`() = runTest {
        MockWebServer().use { server ->
            val api = client(server, formPost = true)
            server.enqueue(
                MockResponse().setBody(
                    """
                    {
                      "subsonic-response": {
                        "status": "ok",
                        "openSubsonic": true,
                        "playQueueByIndex": {
                          "currentIndex": 2,
                          "position": 91000,
                          "username": "listener",
                          "changed": "2026-04-12T23:30:45+08:00",
                          "changedBy": "Supersonic",
                          "entry": [
                            { "id": "dup-1", "title": "Track A", "artist": "Artist" },
                            { "id": "other-2", "title": "Track B", "artist": "Artist" },
                            { "id": "dup-1", "title": "Track A", "artist": "Artist" }
                          ]
                        }
                      }
                    }
                    """.trimIndent(),
                ),
            )

            val queue = api.getPlayQueueByIndex(serverId)
            assertNotNull(queue)
            queue!!
            assertEquals(2, queue.currentIndex)
            assertEquals("dup-1", queue.currentSongId)
            assertEquals(91_000L, queue.positionMs)
            assertEquals("Supersonic", queue.changedBy)
            assertEquals(Instant.parse("2026-04-12T15:30:45Z").toEpochMilli(), queue.changedEpochMs)
            assertEquals(3, queue.entries.size)

            val request = server.takeNextRequest()
            assertEquals("/navidrome/rest/getPlayQueueByIndex", request.requestUrl?.encodedPath)
        }
    }

    @Test
    fun `savePlayQueueByIndex sends currentIndex and validates negative arguments`() = runTest {
        MockWebServer().use { server ->
            val api = client(server, formPost = true)
            server.enqueue(MockResponse().setBody("""{"subsonic-response":{"status":"ok"}}"""))

            api.savePlayQueueByIndex(
                serverId = serverId,
                songIds = listOf("a", "b", "a"),
                currentIndex = 2,
                positionMs = 64_000L,
            )

            val req = server.takeNextRequest()
            assertEquals("POST", req.method)
            assertEquals("/navidrome/rest/savePlayQueueByIndex", req.requestUrl?.encodedPath)
            val params = req.formParams()
            assertEquals(listOf("a", "b", "a"), params["id"])
            assertEquals(listOf("2"), params["currentIndex"])
            assertEquals(listOf("64000"), params["position"])
            assertNull(params["current"])

            val negIndexErr = runCatching {
                api.savePlayQueueByIndex(serverId, listOf("a"), currentIndex = -1)
            }.exceptionOrNull()
            assertTrue(negIndexErr is IllegalArgumentException)

            val negPosErr = runCatching {
                api.savePlayQueueByIndex(serverId, listOf("a"), currentIndex = 0, positionMs = -5L)
            }.exceptionOrNull()
            assertTrue(negPosErr is IllegalArgumentException)
            assertEquals(1, server.requestCount)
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
        val serverId = ServerId("test-playqueue")
    }
}
