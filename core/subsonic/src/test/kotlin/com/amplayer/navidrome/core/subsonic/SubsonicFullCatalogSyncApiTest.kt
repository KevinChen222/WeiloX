package com.amplayer.navidrome.core.subsonic

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.amplayer.navidrome.core.subsonic.model.AlbumListType
import com.amplayer.navidrome.core.subsonic.network.DefaultSubsonicApiClient
import com.amplayer.navidrome.core.subsonic.network.ServerEndpointResolver
import com.amplayer.navidrome.core.subsonic.network.SubsonicHttpExecutor
import com.amplayer.navidrome.core.subsonic.network.SubsonicTraffic
import com.amplayer.navidrome.core.subsonic.storage.DataStoreServerRepository
import com.amplayer.navidrome.core.subsonic.tls.SharedOkHttpClientFactory
import com.amplayer.navidrome.core.subsonic.tls.TofuCertificateRegistry
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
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
