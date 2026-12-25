package com.amplayer.navidrome.core.subsonic

import com.amplayer.navidrome.core.network.AesGcmJvmCredentialCipher
import com.amplayer.navidrome.core.network.ServerDraft
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.subsonic.dto.ChildDto
import com.amplayer.navidrome.core.subsonic.dto.SubsonicMappers
import com.amplayer.navidrome.core.subsonic.network.DefaultSubsonicApiClient
import com.amplayer.navidrome.core.subsonic.network.ServerEndpointResolver
import com.amplayer.navidrome.core.subsonic.network.SubsonicHttpExecutor
import com.amplayer.navidrome.core.network.storage.DataStoreServerRepository
import com.amplayer.navidrome.core.network.tls.SharedOkHttpClientFactory
import com.amplayer.navidrome.core.network.tls.TofuCertificateRegistry
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.URLDecoder
import java.time.Instant

class SubsonicRecommendationSignalsApiTest {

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
    fun `toSong safely parses ISO-8601 played timestamps and returns null on malformed values`() {
        val serverId = ServerId("srv-1")
        val baseExpected = Instant.parse("2026-12-07T10:20:30Z").toEpochMilli()
        val millisExpected = Instant.parse("2026-12-07T10:20:30.456Z").toEpochMilli()

        val utcSong = SubsonicMappers.toSong(
            ChildDto(id = JsonPrimitive("s1"), title = "UTC", played = "2026-12-07T10:20:30Z"),
            serverId,
        )
        assertEquals(baseExpected, utcSong?.playedAtEpochMs)

        val offsetSong = SubsonicMappers.toSong(
            ChildDto(id = JsonPrimitive("s2"), title = "Offset", played = "2026-12-07T18:20:30+08:00"),
            serverId,
        )
        assertEquals(baseExpected, offsetSong?.playedAtEpochMs)

        val millisSong = SubsonicMappers.toSong(
            ChildDto(id = JsonPrimitive("s3"), title = "Millis", played = "2026-12-07T10:20:30.456Z"),
            serverId,
        )
        assertEquals(millisExpected, millisSong?.playedAtEpochMs)

        val invalidSong = SubsonicMappers.toSong(
            ChildDto(id = JsonPrimitive("s4"), title = "Bad", played = "not-a-timestamp"),
            serverId,
        )
        assertNull(invalidSong?.playedAtEpochMs)

        val blankSong = SubsonicMappers.toSong(
            ChildDto(id = JsonPrimitive("s5"), title = "Blank", played = "   "),
            serverId,
        )
        assertNull(blankSong?.playedAtEpochMs)

        val missingSong = SubsonicMappers.toSong(
            ChildDto(id = JsonPrimitive("s6"), title = "Missing", played = null),
            serverId,
        )
        assertNull(missingSong?.playedAtEpochMs)
    }

    @Test
    fun `setRating validates range and sends id and rating via formPost`() = runTest {
        val (apiClient, serverId) = createConnectedClient("set_rating.preferences_pb")

        server.enqueue(MockResponse().setBody("""{"subsonic-response":{"status":"ok","version":"1.16.1"}}"""))
        server.enqueue(MockResponse().setBody("""{"subsonic-response":{"status":"ok","version":"1.16.1"}}"""))

        apiClient.setRating(serverId, id = "song-42", rating = 5)
        apiClient.setRating(serverId, id = "song-42", rating = 0)

        val setReq = server.takeRequest()
        assertEquals("POST", setReq.method)
        assertEquals("/sub/rest/setRating", setReq.requestUrl?.encodedPath)
        val setParams = setReq.body.readUtf8().parseFormParams()
        assertEquals(listOf("song-42"), setParams["id"])
        assertEquals(listOf("5"), setParams["rating"])

        val clearReq = server.takeRequest()
        assertEquals("POST", clearReq.method)
        assertEquals("/sub/rest/setRating", clearReq.requestUrl?.encodedPath)
        val clearParams = clearReq.body.readUtf8().parseFormParams()
        assertEquals(listOf("song-42"), clearParams["id"])
        assertEquals(listOf("0"), clearParams["rating"])

        val requestsBeforeInvalid = server.requestCount
        for (invalidRating in listOf(-1, 6, 99)) {
            val result = runCatching { apiClient.setRating(serverId, id = "song-42", rating = invalidRating) }
            assertTrue(result.exceptionOrNull() is IllegalArgumentException)
        }
        assertTrue(runCatching { apiClient.setRating(serverId, id = "  ", rating = 3) }.exceptionOrNull() is IllegalArgumentException)
        assertEquals(requestsBeforeInvalid, server.requestCount)
    }

    @Test
    fun `getTopSongs parses topSongs payload including played timestamp and validates artistName`() = runTest {
        val (apiClient, serverId) = createConnectedClient("top_songs.preferences_pb")

        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "subsonic-response": {
                    "status": "ok",
                    "version": "1.16.1",
                    "topSongs": {
                      "song": [
                        {
                          "id": "top-1",
                          "title": "One More Time",
                          "artist": "Daft Punk",
                          "duration": 320,
                          "playCount": 12,
                          "userRating": 5,
                          "played": "2026-12-07T10:20:30.250Z"
                        },
                        {
                          "id": "top-2",
                          "title": "Aerodynamic",
                          "artist": "Daft Punk",
                          "duration": 207,
                          "played": "invalid-date"
                        }
                      ]
                    }
                  }
                }
                """.trimIndent(),
            ),
        )
        server.enqueue(MockResponse().setBody("""{"subsonic-response":{"status":"ok","version":"1.16.1"}}"""))

        val songs = apiClient.getTopSongs(serverId, artistName = "Daft Punk", count = 15)
        assertEquals(listOf("top-1", "top-2"), songs.map { it.id })
        assertEquals(Instant.parse("2026-12-07T10:20:30.250Z").toEpochMilli(), songs[0].playedAtEpochMs)
        assertEquals(5, songs[0].userRating)
        assertNull(songs[1].playedAtEpochMs)

        val req = server.takeRequest()
        assertEquals("POST", req.method)
        assertEquals("/sub/rest/getTopSongs", req.requestUrl?.encodedPath)
        val params = req.body.readUtf8().parseFormParams()
        assertEquals(listOf("Daft Punk"), params["artist"])
        assertEquals(listOf("15"), params["count"])

        val empty = apiClient.getTopSongs(serverId, artistName = "Unknown Artist")
        assertTrue(empty.isEmpty())
        val defaultReq = server.takeRequest()
        assertEquals(listOf("20"), defaultReq.body.readUtf8().parseFormParams()["count"])

        val requestsBeforeInvalid = server.requestCount
        assertTrue(runCatching { apiClient.getTopSongs(serverId, artistName = "   ") }.exceptionOrNull() is IllegalArgumentException)
        assertEquals(requestsBeforeInvalid, server.requestCount)
    }

    @Test
    fun `getArtistInfo2 parses biography metadata and similarArtists and validates artistId`() = runTest {
        val (apiClient, serverId) = createConnectedClient("artist_info2.preferences_pb")

        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "subsonic-response": {
                    "status": "ok",
                    "version": "1.16.1",
                    "artistInfo2": {
                      "biography": "  French electronic duo formed in Paris.  ",
                      "musicBrainzId": "056e4f3e-d505-4dad-8ec1-d04f521cbb56",
                      "lastFmUrl": "https://www.last.fm/music/Daft+Punk",
                      "smallImageUrl": "https://img.example/s.jpg",
                      "mediumImageUrl": "https://img.example/m.jpg",
                      "largeImageUrl": "https://img.example/l.jpg",
                      "similarArtist": [
                        {"id": "ar-2", "name": "Justice", "albumCount": 4},
                        {"id": "ar-3", "name": "Air", "albumCount": 6}
                      ]
                    }
                  }
                }
                """.trimIndent(),
            ),
        )
        server.enqueue(MockResponse().setBody("""{"subsonic-response":{"status":"ok","version":"1.16.1"}}"""))

        val info = apiClient.getArtistInfo2(serverId, artistId = "ar-1", count = 8)
        assertEquals("French electronic duo formed in Paris.", info.biography)
        assertEquals("056e4f3e-d505-4dad-8ec1-d04f521cbb56", info.musicBrainzId)
        assertEquals("https://www.last.fm/music/Daft+Punk", info.lastFmUrl)
        assertEquals("https://img.example/s.jpg", info.smallImageUrl)
        assertEquals("https://img.example/m.jpg", info.mediumImageUrl)
        assertEquals("https://img.example/l.jpg", info.largeImageUrl)
        assertEquals(listOf("ar-2" to "Justice", "ar-3" to "Air"), info.similarArtists.map { it.id to it.name })
        assertTrue(info.similarArtists.all { it.serverId == serverId })

        val req = server.takeRequest()
        assertEquals("POST", req.method)
        assertEquals("/sub/rest/getArtistInfo2", req.requestUrl?.encodedPath)
        val params = req.body.readUtf8().parseFormParams()
        assertEquals(listOf("ar-1"), params["id"])
        assertEquals(listOf("8"), params["count"])

        val emptyInfo = apiClient.getArtistInfo2(serverId, artistId = "ar-1")
        assertNull(emptyInfo.biography)
        assertTrue(emptyInfo.similarArtists.isEmpty())
        val defaultReq = server.takeRequest()
        assertEquals(listOf("10"), defaultReq.body.readUtf8().parseFormParams()["count"])

        val requestsBeforeInvalid = server.requestCount
        assertTrue(runCatching { apiClient.getArtistInfo2(serverId, artistId = "") }.exceptionOrNull() is IllegalArgumentException)
        assertEquals(requestsBeforeInvalid, server.requestCount)
    }

    private suspend fun kotlinx.coroutines.test.TestScope.createConnectedClient(
        prefsFileName: String,
    ): Pair<SubsonicApiClient, ServerId> {
        val registry = TofuCertificateRegistry()
        val client = SharedOkHttpClientFactory.create(registry, TEST_APP_VERSION_NAME)
        val resolver = ServerEndpointResolver()
        val executor = SubsonicHttpExecutor(client, json, registry, resolver)
        val dataStore = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { tempFolder.newFile(prefsFileName) },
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
                name = "Navidrome",
                primaryUrl = server.url("/sub").toString(),
                username = "listener",
                secret = "top-secret",
                allowInsecureHttp = true,
            ),
        ).getOrThrow()
        server.takeRequest()
        server.takeRequest()
        return apiClient to saved.id
    }

    private fun String.parseFormParams(): Map<String, List<String>> = split('&')
        .filter { it.isNotEmpty() }
        .map { it.split('=', limit = 2) }
        .groupBy(
            { URLDecoder.decode(it[0], Charsets.UTF_8) },
            { URLDecoder.decode(it.getOrElse(1) { "" }, Charsets.UTF_8) },
        )
}
