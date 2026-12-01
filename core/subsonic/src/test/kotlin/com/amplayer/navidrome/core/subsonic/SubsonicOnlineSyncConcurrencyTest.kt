package com.amplayer.navidrome.core.subsonic

import com.amplayer.navidrome.core.model.OpenSubsonicCapabilities
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.subsonic.model.AlbumListType
import com.amplayer.navidrome.core.subsonic.network.DefaultCoverArtUrlProvider
import com.amplayer.navidrome.core.subsonic.network.DefaultSubsonicApiClient
import com.amplayer.navidrome.core.subsonic.network.ServerEndpointResolver
import com.amplayer.navidrome.core.subsonic.network.SubsonicHttpExecutor
import com.amplayer.navidrome.core.subsonic.network.SubsonicHttpStatusException
import com.amplayer.navidrome.core.subsonic.tls.SharedOkHttpClientFactory
import com.amplayer.navidrome.core.subsonic.tls.TofuCertificateRegistry
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.Request
import okhttp3.ResponseBody
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.ForwardingSource
import okio.buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class SubsonicOnlineSyncConcurrencyTest {
    @Test
    fun `replay and catalog share four slots across servers and executors while stream can start`(): Unit = runBlocking {
        Fixture().use { fixture ->
            withTimeout(10_000) {
                val gates = listOf(
                    fixture.hold("/a/rest/getAlbumList2"),
                    fixture.hold("/b/rest/getArtists"),
                    fixture.hold("/a/rest/star"),
                    fixture.hold("/b/rest/scrobble"),
                )
                val held = listOf(
                    async(start = CoroutineStart.UNDISPATCHED) {
                        fixture.apiA.getAlbumList2(fixture.a.id, AlbumListType.NEWEST)
                    },
                    async(start = CoroutineStart.UNDISPATCHED) { fixture.apiB.getArtists(fixture.b.id) },
                    async(start = CoroutineStart.UNDISPATCHED) { fixture.apiA.star(fixture.a.id, songId = "song") },
                    async(start = CoroutineStart.UNDISPATCHED) {
                        fixture.apiB.scrobble(fixture.b.id, listOf("song"), listOf(123L), submission = true)
                    },
                )
                val unstarGate = fixture.hold("/b/rest/unstar")
                val unstar = async(start = CoroutineStart.UNDISPATCHED) {
                    fixture.apiB.unstar(fixture.b.id, songId = "song")
                }
                val starred = async(start = CoroutineStart.UNDISPATCHED) { fixture.apiA.getStarred2(fixture.a.id) }
                val heldCalls = gates.map { it.entered.await() }
                assertEquals(4, fixture.started.size)
                assertEquals(4, fixture.received.size)
                assertEquals(listOf("GET", "POST", "GET", "POST"), heldCalls.map { it.request().method })
                val scrobble = fixture.received.single { it.requestUrl?.encodedPath == "/b/rest/scrobble" }
                assertEquals("POST", scrobble.method)
                assertEquals(EXPECTED_TEST_USER_AGENT, scrobble.getHeader("User-Agent"))
                assertEquals("WeiloX", scrobble.getHeader("X-Client"))
                val form = scrobble.body.readUtf8().split('&')
                assertTrue(form.containsAll(listOf("id=song", "time=123", "submission=true", "c=WeiloX")))

                val streamUrl = requireNotNull(fixture.urls.buildStreamUrl(fixture.a.id, "song"))
                val streamBody = withContext(Dispatchers.IO) {
                    fixture.streamingClient.newCall(Request.Builder().url(streamUrl).build())
                        .execute().use { it.body.string() }
                }
                assertEquals("audio", streamBody)
                assertEquals("/a/rest/stream", fixture.started.last())
                assertEquals(5, fixture.started.size)

                gates.first().open()
                unstarGate.entered.await()
                assertEquals("/b/rest/unstar", fixture.started.last())
                assertEquals(6, fixture.started.size)

                unstarGate.open()
                unstar.await()
                starred.await()
                assertEquals("/a/rest/getStarred2", fixture.started.last())
                assertEquals(7, fixture.started.size)
                gates.forEach(BodyGate::open)
                held.awaitAll()
            }
        }
    }

    @Test
    fun `queued cancellation skips network and active cancellation holds slot through body cleanup`(): Unit = runBlocking {
        Fixture().use { fixture ->
            withTimeout(10_000) {
                val gates = fixture.holdFourBodies()
                val first = async(start = CoroutineStart.UNDISPATCHED) {
                    fixture.apiA.getAlbumList2(fixture.a.id, AlbumListType.RECENT)
                }
                val others = listOf(
                    async(start = CoroutineStart.UNDISPATCHED) { fixture.apiB.getArtists(fixture.b.id) },
                    async(start = CoroutineStart.UNDISPATCHED) { fixture.apiA.getMusicFolders(fixture.a.id) },
                    async(start = CoroutineStart.UNDISPATCHED) { fixture.apiB.search3(fixture.b.id, "test") },
                )
                val heldCalls = gates.map { it.entered.await() }
                val queued = async(start = CoroutineStart.UNDISPATCHED) { fixture.apiA.getPlaylists(fixture.a.id) }
                val next = async(start = CoroutineStart.UNDISPATCHED) { fixture.apiB.getIndexes(fixture.b.id) }
                assertEquals(4, fixture.started.size)
                queued.cancelAndJoin()
                first.cancelAndJoin()
                yield()
                assertTrue(heldCalls.first().isCanceled())
                assertTrue(next.isActive)
                assertEquals(4, fixture.started.size)

                gates.first().open()
                next.await()
                assertEquals(5, fixture.started.size)
                assertEquals("/b/rest/getIndexes", fixture.started.last())
                gates.drop(1).forEach(BodyGate::open)
                others.awaitAll()
            }
        }
    }

    @Test
    fun `fallback attempt occupies the same slots as primary requests`() = runBlocking {
        Fixture().use { fixture ->
            withTimeout(10_000) {
                val folderGate = fixture.hold("/a/rest/getMusicFolders")
                val artistGate = fixture.hold("/b/rest/getArtists")
                val searchGate = fixture.hold("/b/rest/search3")
                val fallbackGate = fixture.hold("/fallback/rest/getGenres")
                val held = listOf(
                    async(start = CoroutineStart.UNDISPATCHED) { fixture.apiA.getMusicFolders(fixture.a.id) },
                    async(start = CoroutineStart.UNDISPATCHED) { fixture.apiB.getArtists(fixture.b.id) },
                    async(start = CoroutineStart.UNDISPATCHED) { fixture.apiB.search3(fixture.b.id, "test") },
                    async(start = CoroutineStart.UNDISPATCHED) { fixture.apiA.getGenres(fixture.a.id) },
                )
                val gates = listOf(folderGate, artistGate, searchGate, fallbackGate)
                gates.forEach { it.entered.await() }
                assertEquals(listOf("/a/rest/getGenres", "/fallback/rest/getGenres"), fixture.started.takeLast(2))
                val next = async(start = CoroutineStart.UNDISPATCHED) { fixture.apiB.getIndexes(fixture.b.id) }
                assertEquals(5, fixture.started.size)

                fallbackGate.open()
                next.await()
                assertEquals("/b/rest/getIndexes", fixture.started.last())
                gates.forEach(BodyGate::open)
                held.awaitAll()
                assertEquals(6, fixture.started.size)
            }
        }
    }

    @Test
    fun `transport failure can fail over and failed responses do not leak permits`() = runBlocking {
        Fixture().use { fixture ->
            withTimeout(10_000) {
                assertTrue(fixture.apiA.getGenres(fixture.a.id).isEmpty())
                assertEquals(listOf("/a/rest/getGenres", "/fallback/rest/getGenres"), fixture.started.toList())
                val badJson = runCatching { fixture.apiB.getGenres(fixture.b.id) }.exceptionOrNull()
                assertTrue("Expected serialization error, got $badJson", badJson is SerializationException)
                val badStatus = runCatching { fixture.apiB.getPlaylists(fixture.b.id) }.exceptionOrNull()
                assertEquals(503, (badStatus as SubsonicHttpStatusException).statusCode)

                // Exercise all four slots again after onFailure, failover and response/parse errors.
                val gates = fixture.holdFourBodies(useFallbackForA = true)
                val calls = listOf(
                    async(start = CoroutineStart.UNDISPATCHED) { fixture.apiA.getAlbumList2(fixture.a.id, AlbumListType.RANDOM) },
                    async(start = CoroutineStart.UNDISPATCHED) { fixture.apiB.getArtists(fixture.b.id) },
                    async(start = CoroutineStart.UNDISPATCHED) { fixture.apiA.getMusicFolders(fixture.a.id) },
                    async(start = CoroutineStart.UNDISPATCHED) { fixture.apiB.search3(fixture.b.id, "test") },
                )
                gates.forEach { it.entered.await() }
                val next = async(start = CoroutineStart.UNDISPATCHED) { fixture.apiB.getIndexes(fixture.b.id) }
                assertEquals(8, fixture.started.size)
                gates.forEach(BodyGate::open)
                calls.awaitAll()
                next.await()
                assertEquals(9, fixture.started.size)
            }
        }
    }

    private class Fixture : AutoCloseable {
        val received = CopyOnWriteArrayList<RecordedRequest>()
        private val primary = mockServer()
        private val secondary = mockServer()
        val a = ServerConfig(
            id = ServerId("a"), name = "A", primaryUrl = primary.url("/a").toString(),
            fallbackUrl = secondary.url("/fallback").toString(), username = "a", allowInsecureHttp = true,
        )
        val b = ServerConfig(
            id = ServerId("b"), name = "B", primaryUrl = secondary.url("/b").toString(),
            username = "b", allowInsecureHttp = true, capabilities = OpenSubsonicCapabilities(formPostVersion = 1),
        )
        private val repository = TestServerRepository(a, b)
        private val registry = TofuCertificateRegistry()
        private val resolver = ServerEndpointResolver()
        private val json = Json { ignoreUnknownKeys = true }
        private val gates = ConcurrentHashMap<String, BodyGate>()
        val started = CopyOnWriteArrayList<String>()
        private val client = SharedOkHttpClientFactory.create(registry, TEST_APP_VERSION_NAME).newBuilder()
            .dispatcher(okhttp3.Dispatcher().apply { maxRequestsPerHost = 32 })
            .eventListener(object : EventListener() {
                override fun callStart(call: Call) {
                    started.add(call.request().url.encodedPath)
                }
            })
            .addInterceptor { chain ->
                val request = chain.request()
                val path = request.url.encodedPath
                if (path == "/a/rest/getGenres") throw IOException("Primary unavailable")
                val response = chain.proceed(request)
                val gate = gates[path]
                if (gate == null) response else response.newBuilder()
                    .body(gate.wrap(chain.call(), response.body))
                    .build()
            }
            .build()
        val streamingClient = SharedOkHttpClientFactory.createStreamingClient(client)
        val apiA = DefaultSubsonicApiClient(repository, SubsonicHttpExecutor(client, json, registry, resolver))
        val apiB = DefaultSubsonicApiClient(repository, SubsonicHttpExecutor(client, json, registry, resolver))
        val urls = DefaultCoverArtUrlProvider(repository, resolver, registry)

        fun hold(path: String): BodyGate = BodyGate().also { gates[path] = it }

        fun holdFourBodies(useFallbackForA: Boolean = false): List<BodyGate> {
            val pathA = if (useFallbackForA) "/fallback" else "/a"
            return listOf("$pathA/rest/getAlbumList2", "/b/rest/getArtists", "$pathA/rest/getMusicFolders", "/b/rest/search3")
                .map(::hold)
        }

        override fun close() {
            gates.values.forEach(BodyGate::open)
            client.dispatcher.cancelAll()
            client.connectionPool.evictAll()
            primary.close()
            secondary.close()
            client.dispatcher.executorService.shutdown()
        }

        private fun mockServer() = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    received.add(request)
                    return when (request.requestUrl?.encodedPath) {
                        "/a/rest/stream" -> MockResponse().setBody("audio")
                        "/b/rest/getGenres" -> MockResponse().setBody("invalid json")
                        "/b/rest/getPlaylists" -> MockResponse().setResponseCode(503).setBody("unavailable")
                        else -> MockResponse().setBody("""{"subsonic-response":{"status":"ok"}}""")
                    }
                }
            }
            start()
        }
    }

    private class BodyGate {
        val entered = CompletableDeferred<Call>()
        private val release = CountDownLatch(1)

        fun open() = release.countDown()

        fun wrap(call: Call, body: ResponseBody): ResponseBody = object : ResponseBody() {
            private val gatedSource = object : ForwardingSource(body.source()) {
                override fun read(sink: okio.Buffer, byteCount: Long): Long {
                    entered.complete(call)
                    if (!release.await(15, TimeUnit.SECONDS)) throw IOException("Test response body still blocked")
                    return super.read(sink, byteCount)
                }
            }.buffer()

            override fun contentType() = body.contentType()
            override fun contentLength() = body.contentLength()
            override fun source() = gatedSource
        }
    }

    private class TestServerRepository(a: ServerConfig, b: ServerConfig) : ServerRepository {
        override val servers = flowOf(persistentListOf(a, b))
        override val activeServer = flowOf(a)
        override suspend fun getDecryptedSecret(serverId: ServerId) = "test-secret"
        override suspend fun testAndSaveServer(draft: ServerDraft): Result<ServerConfig> = error("Unused")
        override suspend fun saveLocalFolderServer(name: String, folderUri: String, existingId: ServerId?): Result<ServerConfig> =
            error("Unused")
        override suspend fun setActiveServer(serverId: ServerId): Unit = error("Unused")
        override suspend fun deleteServer(serverId: ServerId): Unit = error("Unused")
        override suspend fun updateMusicFolder(serverId: ServerId, folderId: String?): Unit = error("Unused")
    }
}
