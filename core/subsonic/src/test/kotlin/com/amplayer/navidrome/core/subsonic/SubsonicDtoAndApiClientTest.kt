package com.amplayer.navidrome.core.subsonic

import com.amplayer.navidrome.core.network.AesGcmJvmCredentialCipher
import com.amplayer.navidrome.core.network.CoverArtUrlProvider
import com.amplayer.navidrome.core.network.ServerDraft
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.AudioFormat
import com.amplayer.navidrome.core.model.AudioQualityBadge
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerKind
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.model.AlbumListType
import com.amplayer.navidrome.core.subsonic.network.DefaultCoverArtUrlProvider
import com.amplayer.navidrome.core.subsonic.network.DefaultSubsonicApiClient
import com.amplayer.navidrome.core.subsonic.network.ServerEndpointResolver
import com.amplayer.navidrome.core.subsonic.network.SubsonicHttpExecutor
import com.amplayer.navidrome.core.network.storage.DataStoreServerRepository
import com.amplayer.navidrome.core.network.tls.SharedOkHttpClientFactory
import com.amplayer.navidrome.core.network.tls.TofuCertificateRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SubsonicDtoAndApiClientTest {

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
    fun `maps OpenSubsonic multi-artist, genres, discTitles, ReplayGain, all endpoints and CoverArtUrlProvider`() = runTest {
        val registry = TofuCertificateRegistry()
        val client = SharedOkHttpClientFactory.create(registry, TEST_APP_VERSION_NAME)
        val resolver = ServerEndpointResolver()
        val executor = SubsonicHttpExecutor(client, json, registry, resolver)
        val dataStore = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { tempFolder.newFile("api_client.preferences_pb") },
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
        val coverArtUrlProvider = DefaultCoverArtUrlProvider(repository, resolver, registry)

        // Login handshake
        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "subsonic-response": {
                    "status": "ok",
                    "version": "1.16.1",
                    "openSubsonic": true,
                    "openSubsonicExtensions": [{"name": "formPost", "versions": [1]}]
                  }
                }
                """.trimIndent(),
            ),
        )
        server.enqueue(
            MockResponse().setBody(
                """{"subsonic-response": {"status": "ok", "version": "1.16.1", "openSubsonic": true}}""",
            ),
        )
        val saved = repository.testAndSaveServer(
            ServerDraft(
                name = "Navidrome",
                primaryUrl = server.url("/music/").toString(),
                username = "listener",
                secret = "top-secret",
                allowInsecureHttp = true,
            ),
        ).getOrThrow()

        // 1. getAlbum with multi-artist, multi-genre, discTitles, Hi-Res FLAC & ReplayGain
        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "subsonic-response": {
                    "status": "ok",
                    "version": "1.16.1",
                    "album": {
                      "id": "al-1",
                      "name": "Random Access Memories",
                      "sortName": "random access memories",
                      "artist": "Daft Punk",
                      "displayArtist": "Daft Punk",
                      "artistId": "ar-1",
                      "albumArtists": [{"id": "ar-1", "name": "Daft Punk"}],
                      "artists": [
                        {"id": "ar-1", "name": "Daft Punk"},
                        {"id": "ar-2", "name": "Pharrell Williams"}
                      ],
                      "coverArt": "al-1",
                      "songCount": 1,
                      "duration": 369,
                      "playCount": 42,
                      "year": 2013,
                      "created": "2024-05-01T12:00:00Z",
                      "starred": "2024-05-02T08:30:00Z",
                      "genres": [{"name": "Electronic"}, {"name": "Funk"}],
                      "discTitles": [{"disc": 1, "title": "Side A"}],
                      "musicFolderId": 1,
                      "song": [
                        {
                          "id": "so-1",
                          "title": "Get Lucky",
                          "album": "Random Access Memories",
                          "albumId": "al-1",
                          "artist": "Daft Punk",
                          "displayArtist": "Daft Punk feat. Pharrell Williams",
                          "displayAlbumArtist": "Daft Punk",
                          "artistId": "ar-1",
                          "artists": [
                            {"id": "ar-1", "name": "Daft Punk"},
                            {"id": "ar-2", "name": "Pharrell Williams"}
                          ],
                          "albumArtists": [{"id": "ar-1", "name": "Daft Punk"}],
                          "genres": [{"name": "Disco"}, {"name": "Electronic"}],
                          "coverArt": "al-1",
                          "track": 8,
                          "discNumber": 1,
                          "year": 2013,
                          "duration": 369,
                          "size": 124567890,
                          "suffix": "flac",
                          "contentType": "audio/flac",
                          "bitRate": 2822,
                          "bitDepth": 24,
                          "samplingRate": 88200,
                          "channelCount": 2,
                          "playCount": 19,
                          "starred": "2024-05-02T08:30:00Z",
                          "userRating": 5,
                          "explicitStatus": "explicit",
                          "musicFolderId": 1,
                          "replayGain": {
                            "trackGain": -7.24,
                            "albumGain": -6.81,
                            "trackPeak": 0.9885,
                            "albumPeak": 1.0,
                            "baseGain": 0.0,
                            "fallbackGain": -3.0
                          }
                        }
                      ]
                    }
                  }
                }
                """.trimIndent(),
            ),
        )

        val albumWithSongs = apiClient.getAlbum(saved.id, "al-1")
        assertEquals("Random Access Memories", albumWithSongs.album.title)
        assertEquals(listOf("Electronic", "Funk"), albumWithSongs.album.genres)
        assertEquals(mapOf(1 to "Side A"), albumWithSongs.album.discTitles)
        assertEquals("1", albumWithSongs.album.musicFolderId)
        assertTrue(albumWithSongs.album.isStarred)
        assertNotNull(albumWithSongs.album.createdAtEpochMs)

        val song = albumWithSongs.songs.single()
        assertEquals("Get Lucky", song.title)
        assertEquals("Daft Punk feat. Pharrell Williams", song.displayArtist)
        assertEquals(
            listOf(ArtistRef("ar-1", "Daft Punk"), ArtistRef("ar-2", "Pharrell Williams")),
            song.artists,
        )
        assertTrue(song.hasMultipleArtists)
        assertEquals(listOf("Disco", "Electronic"), song.genres)
        assertEquals(369_000L, song.durationMs)
        assertEquals(AudioQualityBadge.HiResLossless, song.sourceQualityBadge)
        assertTrue(song.isExplicit)
        assertEquals(5, song.userRating)
        val rg = requireNotNull(song.replayGain)
        assertEquals(-7.24, rg.trackGainDb!!, 1e-6)
        assertEquals(-6.81, rg.albumGainDb!!, 1e-6)
        assertEquals(0.9885, rg.trackPeak!!, 1e-6)
        assertEquals(1.0, rg.albumPeak!!, 1e-6)
        assertEquals(0.0, rg.baseGainDb!!, 1e-6)
        assertEquals(-3.0, rg.fallbackGainDb!!, 1e-6)

        // 2. getArtists, getArtist, getPlaylists, getPlaylist, getStarred2, getMusicFolders, getIndexes, search3
        server.enqueue(
            MockResponse().setBody(
                """
                {"subsonic-response":{"status":"ok","version":"1.16.1","artists":{"index":[{"name":"D","artist":[{"id":"ar-1","name":"Daft Punk","albumCount":4,"roles":["artist","composer"]}]}]}}}
                """.trimIndent(),
            ),
        )
        server.enqueue(
            MockResponse().setBody(
                """
                {"subsonic-response":{"status":"ok","version":"1.16.1","artist":{"id":"ar-1","name":"Daft Punk","albumCount":1,"album":[{"id":"al-1","name":"Discovery","artist":"Daft Punk"}]}}}
                """.trimIndent(),
            ),
        )
        server.enqueue(
            MockResponse().setBody(
                """
                {"subsonic-response":{"status":"ok","version":"1.16.1","playlists":{"playlist":[{"id":"pl-1","name":"Late Night","owner":"listener","public":true,"songCount":2,"duration":400}]}}}
                """.trimIndent(),
            ),
        )
        server.enqueue(
            MockResponse().setBody(
                """
                {"subsonic-response":{"status":"ok","version":"1.16.1","playlist":{"id":"pl-1","name":"Late Night","entry":[{"id":"so-1","title":"One More Time","artist":"Daft Punk","duration":320}]}}}
                """.trimIndent(),
            ),
        )
        server.enqueue(
            MockResponse().setBody(
                """
                {"subsonic-response":{"status":"ok","version":"1.16.1","starred2":{"artist":[{"id":"ar-1","name":"Daft Punk"}],"album":[{"id":"al-1","name":"Discovery","artist":"Daft Punk"}],"song":[{"id":"so-1","title":"One More Time","artist":"Daft Punk"}]}}}
                """.trimIndent(),
            ),
        )
        server.enqueue(
            MockResponse().setBody(
                """
                {"subsonic-response":{"status":"ok","version":"1.16.1","musicFolders":{"musicFolder":[{"id":1,"name":"FLAC Library"},{"id":2,"name":"Soundtracks"}]}}}
                """.trimIndent(),
            ),
        )
        server.enqueue(
            MockResponse().setBody(
                """
                {"subsonic-response":{"status":"ok","version":"1.16.1","indexes":{"lastModified":1700000000000,"ignoredArticles":"The El","index":[{"name":"D","artist":[{"id":"ar-1","name":"Daft Punk"}]}]}}}
                """.trimIndent(),
            ),
        )
        server.enqueue(
            MockResponse().setBody(
                """
                {"subsonic-response":{"status":"ok","version":"1.16.1","searchResult3":{"artist":[{"id":"ar-1","name":"Daft Punk"}],"album":[{"id":"al-1","name":"Discovery","artist":"Daft Punk"}],"song":[{"id":"so-1","title":"Digital Love","artist":"Daft Punk"}]}}}
                """.trimIndent(),
            ),
        )

        val artists = apiClient.getArtists(saved.id)
        assertEquals(1, artists.size)
        assertEquals(listOf("artist", "composer"), artists.single().roles)

        val artistDetail = apiClient.getArtist(saved.id, "ar-1")
        assertEquals("Discovery", artistDetail.albums.single().title)

        val playlists = apiClient.getPlaylists(saved.id)
        assertEquals("Late Night", playlists.single().name)
        assertTrue(playlists.single().isPublic)

        val playlistDetail = apiClient.getPlaylist(saved.id, "pl-1")
        assertEquals("One More Time", playlistDetail.songs.single().title)

        val starred = apiClient.getStarred2(saved.id)
        assertEquals(1, starred.artists.size)
        assertEquals(1, starred.albums.size)
        assertEquals(1, starred.songs.size)

        val folders = apiClient.getMusicFolders(saved.id)
        assertEquals(listOf("1" to "FLAC Library", "2" to "Soundtracks"), folders.map { it.id to it.name })

        val indexes = apiClient.getIndexes(saved.id)
        assertEquals(1700000000000L, indexes.lastModifiedEpochMs)
        assertEquals("D", indexes.indexes.single().name)

        val searchResults = apiClient.search3(saved.id, query = "Daft")
        assertEquals("Digital Love", searchResults.songs.single().title)

        // 3. CoverArtUrlProvider & Stream URL builder
        val coverUrl = requireNotNull(coverArtUrlProvider.buildCoverArtUrl(saved.id, "al-1", sizePx = 400))
            .toHttpUrl()
        assertEquals("/music/rest/getCoverArt", coverUrl.encodedPath)
        assertEquals("al-1", coverUrl.queryParameter("id"))
        assertEquals("400", coverUrl.queryParameter("size"))
        assertNull(coverUrl.queryParameter("p"))
        assertTrue(requireNotNull(coverUrl.queryParameter("s")).length >= 12)

        val streamUrl = requireNotNull(
            coverArtUrlProvider.buildStreamUrl(
                serverId = saved.id,
                songId = "so-1",
                transcodeProfile = TranscodeProfile(AudioFormat.OPUS, 160),
                timeOffsetSec = 95,
                estimateContentLength = true,
            ),
        ).toHttpUrl()
        assertEquals("/music/rest/stream", streamUrl.encodedPath)
        assertEquals("so-1", streamUrl.queryParameter("id"))
        assertEquals("opus", streamUrl.queryParameter("format"))
        assertEquals("160", streamUrl.queryParameter("maxBitRate"))
        assertEquals("95", streamUrl.queryParameter("timeOffset"))
        assertEquals("true", streamUrl.queryParameter("estimateContentLength"))
        assertNull(streamUrl.queryParameter("p"))
    }

    @Test
    fun `supports getSimilarSongs2, getRandomSongs, star, and unstar via formPost`() = runTest {
        val registry = TofuCertificateRegistry()
        val client = SharedOkHttpClientFactory.create(registry, TEST_APP_VERSION_NAME)
        val resolver = ServerEndpointResolver()
        val executor = SubsonicHttpExecutor(client, json, registry, resolver)
        val dataStore = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { tempFolder.newFile("m2_endpoints.preferences_pb") },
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

        // Login with formPost enabled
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
                name = "Navidrome M2",
                primaryUrl = server.url("/sub").toString(),
                username = "dj",
                secret = "mix-pass",
                allowInsecureHttp = true,
            ),
        ).getOrThrow()
        // Drain handshake requests
        server.takeRequest()
        server.takeRequest()

        // 1. getSimilarSongs2
        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "subsonic-response": {
                    "status": "ok",
                    "version": "1.16.1",
                    "similarSongs2": {
                      "song": [
                        {
                          "id": "sim-1",
                          "title": "Instant Crush",
                          "artist": "Daft Punk",
                          "artists": [
                            {"id": "ar-1", "name": "Daft Punk"},
                            {"id": "ar-3", "name": "Julian Casablancas"}
                          ],
                          "duration": 337,
                          "replayGain": {"trackGain": -5.5, "trackPeak": 0.95}
                        }
                      ]
                    }
                  }
                }
                """.trimIndent(),
            ),
        )
        val similar = apiClient.getSimilarSongs2(saved.id, songId = "so-1", count = 15)
        assertEquals(1, similar.size)
        assertEquals("Instant Crush", similar.single().title)
        assertEquals(2, similar.single().artists.size)
        assertEquals(-5.5, similar.single().replayGain?.trackGainDb!!, 1e-6)

        val simReq = server.takeRequest()
        assertEquals("POST", simReq.method)
        assertEquals("/sub/rest/getSimilarSongs2", simReq.requestUrl?.encodedPath)
        val simBody = simReq.body.readUtf8()
        assertTrue(simBody.contains("id=so-1"))
        assertTrue(simBody.contains("count=15"))

        // 2. getRandomSongs
        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "subsonic-response": {
                    "status": "ok",
                    "version": "1.16.1",
                    "randomSongs": {
                      "song": [
                        {"id": "rnd-1", "title": "Voyager", "artist": "Daft Punk", "genres": [{"name": "Electronic"}], "duration": 227}
                      ]
                    }
                  }
                }
                """.trimIndent(),
            ),
        )
        val randomSongs = apiClient.getRandomSongs(saved.id, size = 10, genre = "Electronic", musicFolderId = "2")
        assertEquals(listOf("Voyager"), randomSongs.map { it.title })
        assertEquals(listOf("Electronic"), randomSongs.single().genres)

        val rndReq = server.takeRequest()
        assertEquals("POST", rndReq.method)
        assertEquals("/sub/rest/getRandomSongs", rndReq.requestUrl?.encodedPath)
        val rndBody = rndReq.body.readUtf8()
        assertTrue(rndBody.contains("size=10"))
        assertTrue(rndBody.contains("genre=Electronic"))
        assertTrue(rndBody.contains("musicFolderId=2"))

        // 3. star & unstar
        server.enqueue(MockResponse().setBody("""{"subsonic-response":{"status":"ok","version":"1.16.1"}}"""))
        server.enqueue(MockResponse().setBody("""{"subsonic-response":{"status":"ok","version":"1.16.1"}}"""))

        apiClient.star(saved.id, songId = "so-1", albumId = "al-1")
        apiClient.unstar(saved.id, artistId = "ar-1")

        val starReq = server.takeRequest()
        assertEquals("POST", starReq.method)
        assertEquals("/sub/rest/star", starReq.requestUrl?.encodedPath)
        val starBody = starReq.body.readUtf8()
        assertTrue(starBody.contains("id=so-1"))
        assertTrue(starBody.contains("albumId=al-1"))

        val unstarReq = server.takeRequest()
        assertEquals("POST", unstarReq.method)
        assertEquals("/sub/rest/unstar", unstarReq.requestUrl?.encodedPath)
        val unstarBody = unstarReq.body.readUtf8()
        assertTrue(unstarBody.contains("artistId=ar-1"))

        // Empty star/unstar rejected
        val invalidStar = runCatching { apiClient.star(saved.id) }
        assertTrue(invalidStar.isFailure)
        assertTrue(invalidStar.exceptionOrNull() is IllegalArgumentException)
    }

    @Test
    fun `saveLocalFolderServer persists, activates, and survives reload without network access`() = runTest {
        val prefsFile = tempFolder.newFile("local_folder_server.preferences_pb")
        val registry = TofuCertificateRegistry()
        val client = SharedOkHttpClientFactory.create(registry, TEST_APP_VERSION_NAME)
        val resolver = ServerEndpointResolver()
        val executor = SubsonicHttpExecutor(client, json, registry, resolver)

        val dataStore = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { prefsFile },
        )
        val repository = DataStoreServerRepository(
            dataStore = dataStore,
            credentialCipher = AesGcmJvmCredentialCipher(),
            json = json,
            certificateRegistry = registry,
            endpointResolver = resolver,
            httpExecutor = executor,
        )
        val coverArtUrlProvider = DefaultCoverArtUrlProvider(repository, resolver, registry)

        val folderUri = "content://com.android.externalstorage.documents/tree/primary%3AMusic"
        val saved = repository.saveLocalFolderServer(
            name = "  SD Card Music  ",
            folderUri = "  $folderUri  ",
        ).getOrThrow()

        assertTrue(saved.id.isLocalFolderId)
        assertTrue(saved.id.value.startsWith(ServerId.LOCAL_PREFIX))
        assertEquals("SD Card Music", saved.name)
        assertEquals(folderUri, saved.primaryUrl)
        assertEquals("本地音乐", saved.username)
        assertEquals(ServerKind.LOCAL_FOLDER, saved.kind)
        assertTrue(saved.isLocalFolder)
        assertTrue(saved.isActive)
        assertEquals(0, server.requestCount)
        assertNull(repository.getDecryptedSecret(saved.id))
        assertNull(coverArtUrlProvider.buildCoverArtUrl(saved.id, "local-art:audio:uri", 400))
        assertNull(coverArtUrlProvider.buildStreamUrl(saved.id, "song-1", TranscodeProfile.WiFiDefault))
        assertNull(coverArtUrlProvider.buildDownloadUrl(saved.id, "song-1"))

        val active = repository.activeServer.first()
        assertEquals(saved.id, active?.id)
        assertEquals(ServerKind.LOCAL_FOLDER, active?.kind)

        // Survives reload via a fresh repository over the same DataStore
        val reloadedRepo = DataStoreServerRepository(
            dataStore = dataStore,
            credentialCipher = AesGcmJvmCredentialCipher(),
            json = json,
            certificateRegistry = registry,
            endpointResolver = resolver,
            httpExecutor = executor,
        )
        val reloadedList = reloadedRepo.servers.first()
        assertEquals(1, reloadedList.size)
        val reloaded = reloadedList.single()
        assertEquals(saved.id, reloaded.id)
        assertEquals(ServerKind.LOCAL_FOLDER, reloaded.kind)
        assertTrue(reloaded.isLocalFolder)
        assertEquals(folderUri, reloaded.primaryUrl)
        assertEquals(0, server.requestCount)

        // Blank name / URI fail cleanly
        assertTrue(repository.saveLocalFolderServer("   ", folderUri).isFailure)
        assertTrue(repository.saveLocalFolderServer("Valid", "   ").isFailure)
    }

    @Test
    fun `resolveContentType enriches generic mp4 container with optional server codec hints`() {
        assertEquals("audio/alac", com.amplayer.navidrome.core.subsonic.dto.SubsonicMappers.resolveContentType("audio/mp4", "alac"))
        assertEquals("audio/mp4a-latm", com.amplayer.navidrome.core.subsonic.dto.SubsonicMappers.resolveContentType("audio/mp4", "aac"))
        assertEquals("audio/eac3-joc", com.amplayer.navidrome.core.subsonic.dto.SubsonicMappers.resolveContentType("audio/mp4", "eac3joc"))
        assertEquals("audio/ac4; codecs=ac-4.02.02", com.amplayer.navidrome.core.subsonic.dto.SubsonicMappers.resolveContentType("audio/mp4", "ac4ims"))
        assertEquals("audio/ac4; codecs=ac-4.02.01", com.amplayer.navidrome.core.subsonic.dto.SubsonicMappers.resolveContentType("audio/mp4", "ac4ajoc"))
        assertEquals("audio/mp4", com.amplayer.navidrome.core.subsonic.dto.SubsonicMappers.resolveContentType("audio/mp4", null))
        assertEquals("audio/flac", com.amplayer.navidrome.core.subsonic.dto.SubsonicMappers.resolveContentType("audio/flac", "aac"))
    }

    @Test
    fun `getAlbum normalizes missing song albumId and falls back to getMusicDirectory on empty or code 70`() = runTest {
        val registry = TofuCertificateRegistry()
        val client = SharedOkHttpClientFactory.create(registry, TEST_APP_VERSION_NAME)
        val resolver = ServerEndpointResolver()
        val executor = SubsonicHttpExecutor(client, json, registry, resolver)
        val dataStore = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { tempFolder.newFile("album_fallback.preferences_pb") },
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

        server.enqueue(MockResponse().setBody("""{"subsonic-response":{"status":"ok","version":"1.16.1"}}"""))
        server.enqueue(MockResponse().setBody("""{"subsonic-response":{"status":"ok","version":"1.16.1"}}"""))
        val saved = repository.testAndSaveServer(
            ServerDraft(
                name = "Fallback Test",
                primaryUrl = server.url("/sub").toString(),
                username = "u",
                secret = "p",
                allowInsecureHttp = true,
                backgroundCatalogSyncEnabled = false,
            ),
        ).getOrThrow()
        assertEquals(false, saved.backgroundCatalogSyncEnabled)
        assertEquals(false, repository.activeServer.first()?.backgroundCatalogSyncEnabled)
        repository.updateBackgroundCatalogSyncEnabled(saved.id, true)
        assertEquals(true, repository.activeServer.first()?.backgroundCatalogSyncEnabled)
        repository.updateBackgroundCatalogSyncEnabled(saved.id, false)
        assertEquals(false, repository.activeServer.first()?.backgroundCatalogSyncEnabled)

        // Drain handshake requests
        server.takeRequest()
        server.takeRequest()

        // 1. getAlbum returns alias album ID and songs missing/mismatched albumId -> normalized to requested albumId
        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "subsonic-response": {
                    "status": "ok",
                    "version": "1.16.1",
                    "album": {
                      "id": "al-alias",
                      "name": "Kind of Blue",
                      "artist": "Miles Davis",
                      "songCount": 0,
                      "song": [
                        {"id": "s1", "title": "So What", "artist": "Miles Davis", "duration": 562},
                        {"id": "s2", "title": "Freddie Freeloader", "albumId": "other-id", "artist": "Miles Davis", "duration": 586}
                      ]
                    }
                  }
                }
                """.trimIndent(),
            ),
        )
        val normalized = apiClient.getAlbum(saved.id, "al-requested")
        assertEquals("al-requested", normalized.album.id)
        assertEquals(2, normalized.album.songCount)
        assertEquals(listOf("al-requested", "al-requested"), normalized.songs.map { it.albumId })
        assertEquals(listOf("Kind of Blue", "Kind of Blue"), normalized.songs.map { it.albumTitle })

        // 2. getAlbum returns code 70 -> falls back to getMusicDirectory and ignores isDir=true children
        server.enqueue(
            MockResponse().setBody(
                """{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":70,"message":"Album not found"}}}""",
            ),
        )
        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "subsonic-response": {
                    "status": "ok",
                    "version": "1.16.1",
                    "directory": {
                      "id": "dir-42",
                      "name": "Directory Album",
                      "child": [
                        {"id": "sub-1", "isDir": true, "title": "Artwork"},
                        {"id": "t-1", "isDir": false, "title": "Track One", "artist": "Dir Artist", "duration": 200}
                      ]
                    }
                  }
                }
                """.trimIndent(),
            ),
        )
        val fromDir = apiClient.getAlbum(saved.id, "dir-42")
        assertEquals("dir-42", fromDir.album.id)
        assertEquals("Directory Album", fromDir.album.title)
        assertEquals(1, fromDir.songs.size)
        assertEquals("t-1", fromDir.songs.single().id)
        assertEquals("dir-42", fromDir.songs.single().albumId)
    }
}
