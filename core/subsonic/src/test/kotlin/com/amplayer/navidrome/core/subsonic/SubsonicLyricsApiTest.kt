package com.amplayer.navidrome.core.subsonic

import com.amplayer.navidrome.core.network.AesGcmJvmCredentialCipher
import com.amplayer.navidrome.core.network.ServerDraft
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.subsonic.network.DefaultSubsonicApiClient
import com.amplayer.navidrome.core.subsonic.network.ServerEndpointResolver
import com.amplayer.navidrome.core.subsonic.network.SubsonicHttpExecutor
import com.amplayer.navidrome.core.subsonic.network.SubsonicHttpStatusException
import com.amplayer.navidrome.core.network.storage.DataStoreServerRepository
import com.amplayer.navidrome.core.network.tls.SharedOkHttpClientFactory
import com.amplayer.navidrome.core.network.tls.TofuCertificateRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SubsonicLyricsApiTest {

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
    fun `getLyricsBySongId sends enhanced=true for songLyrics v2 and parses words, endMs, and agent`() = runTest {
        val (saved, apiClient) = registerServer(
            scope = backgroundScope,
            extensionsJson = """[{"name":"formPost","versions":[1]},{"name":"songLyrics","versions":[1,2]}]""",
            fileName = "lyrics_v2.preferences_pb",
        )
        assertTrue(saved.capabilities.supportsEnhancedSongLyrics)

        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "subsonic-response": {
                    "status": "ok",
                    "version": "1.16.1",
                    "openSubsonic": true,
                    "lyricsList": {
                      "structuredLyrics": [
                        {
                          "displayArtist": "Daft Punk",
                          "displayTitle": "Instant Crush",
                          "lang": "en",
                          "offset": -150,
                          "synced": true,
                          "line": [
                            {
                              "start": 12000,
                              "end": 15400,
                              "value": "I didn't want to be the one to forget",
                              "agent": "v1",
                              "words": [
                                {"start": 12000, "end": 12350, "value": "I "},
                                {"start": 12350, "end": 13100, "value": "didn't "},
                                {"start": 13100, "end": 15400, "value": "forget"}
                              ]
                            },
                            {
                              "start": 16000,
                              "end": 18200,
                              "agent": "v2",
                              "words": [
                                {"start": 16000, "end": 17000, "value": "I thought "},
                                {"start": 17000, "end": 18200, "value": "of everything"}
                              ]
                            }
                          ]
                        }
                      ]
                    }
                  }
                }
                """.trimIndent(),
            ),
        )

        val tracks = apiClient.getLyricsBySongId(saved.id, songId = "song-v2")
        assertEquals(1, tracks.size)
        val track = tracks.single()
        assertEquals("Daft Punk", track.displayArtist)
        assertEquals("Instant Crush", track.displayTitle)
        assertEquals("en", track.lang)
        assertEquals(-150L, track.offsetMs)
        assertTrue(track.synced)
        assertEquals(2, track.lines.size)

        val firstLine = track.lines[0]
        assertEquals(12_000L, firstLine.startMs)
        assertEquals(15_400L, firstLine.endMs)
        assertEquals("v1", firstLine.agent)
        assertEquals("I didn't want to be the one to forget", firstLine.value)
        assertTrue(firstLine.isWordSynced)
        assertEquals(3, firstLine.words.size)
        assertEquals("didn't ", firstLine.words[1].value)
        assertEquals(12_350L, firstLine.words[1].startMs)
        assertEquals(13_100L, firstLine.words[1].endMs)

        // When v2 omits line.value, text is synthesized from words
        val secondLine = track.lines[1]
        assertEquals("v2", secondLine.agent)
        assertEquals("I thought of everything", secondLine.value)
        assertEquals(16_000L, secondLine.startMs)
        assertEquals(18_200L, secondLine.endMs)

        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/music/rest/getLyricsBySongId", request.requestUrl?.encodedPath)
        val body = request.body.readUtf8()
        assertTrue(body.contains("id=song-v2"))
        assertTrue(body.contains("enhanced=true"))
    }

    @Test
    fun `getLyricsBySongId omits enhanced param on songLyrics v1 server and parses line-synced + unsynced tracks`() = runTest {
        val (saved, apiClient) = registerServer(
            scope = backgroundScope,
            extensionsJson = """[{"name":"songLyrics","versions":[1]}]""",
            fileName = "lyrics_v1.preferences_pb",
        )
        assertTrue(saved.capabilities.supportsSongLyrics)
        assertFalse(saved.capabilities.supportsEnhancedSongLyrics)

        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "subsonic-response": {
                    "status": "ok",
                    "version": "1.16.1",
                    "openSubsonic": true,
                    "lyricsList": {
                      "structuredLyrics": [
                        {
                          "displayArtist": "宇多田ヒカル",
                          "displayTitle": "First Love",
                          "lang": "ja",
                          "offset": 100,
                          "synced": true,
                          "line": [
                            {"start": 18200, "value": "最後のキスは"},
                            {"start": 21500, "value": "タバコのflavorがした"}
                          ]
                        },
                        {
                          "lang": "zh",
                          "synced": false,
                          "line": [
                            {"value": "最后的吻"},
                            {"value": "有着烟草的味道"}
                          ]
                        }
                      ]
                    }
                  }
                }
                """.trimIndent(),
            ),
        )

        val tracks = apiClient.getLyricsBySongId(saved.id, songId = "song-v1")
        assertEquals(2, tracks.size)
        assertEquals("ja", tracks[0].lang)
        assertEquals(100L, tracks[0].offsetMs)
        assertTrue(tracks[0].synced)
        assertFalse(tracks[0].lines.first().isWordSynced)
        assertEquals(18_200L, tracks[0].lines[0].startMs)
        assertEquals("最後のキスは", tracks[0].lines[0].value)

        assertEquals("zh", tracks[1].lang)
        assertFalse(tracks[1].synced)
        assertNull(tracks[1].lines[0].startMs)
        assertEquals("最后的吻", tracks[1].lines[0].value)

        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/music/rest/getLyricsBySongId", request.requestUrl?.encodedPath)
        assertEquals("song-v1", request.requestUrl?.queryParameter("id"))
        assertNull(request.requestUrl?.queryParameter("enhanced"))
    }

    @Test
    fun `getLyricsBySongId and getLyrics gracefully handle empty lyrics payloads`() = runTest {
        val (saved, apiClient) = registerServer(
            scope = backgroundScope,
            extensionsJson = """[{"name":"songLyrics","versions":[1]}]""",
            fileName = "lyrics_empty.preferences_pb",
        )

        // Empty lyricsList object
        server.enqueue(
            MockResponse().setBody(
                """{"subsonic-response":{"status":"ok","version":"1.16.1","lyricsList":{}}}""",
            ),
        )
        assertTrue(apiClient.getLyricsBySongId(saved.id, "song-none").isEmpty())
        server.takeRequest()

        // structuredLyrics entry with no lines
        server.enqueue(
            MockResponse().setBody(
                """{"subsonic-response":{"status":"ok","version":"1.16.1","lyricsList":{"structuredLyrics":[{"lang":"en","synced":true,"line":[]}]}}}""",
            ),
        )
        assertTrue(apiClient.getLyricsBySongId(saved.id, "song-blank").isEmpty())
        server.takeRequest()

        // Legacy getLyrics with valid lyrics
        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "subsonic-response": {
                    "status": "ok",
                    "version": "1.16.1",
                    "lyrics": {
                      "artist": "Pink Floyd",
                      "title": "Time",
                      "value": "Ticking away the moments that make up a dull day\nFritter and waste the hours in an offhand way"
                    }
                  }
                }
                """.trimIndent(),
            ),
        )
        val legacy = apiClient.getLyrics(saved.id, artist = "Pink Floyd", title = "Time")
        assertNotNull(legacy)
        assertEquals("Pink Floyd", legacy!!.artist)
        assertEquals("Time", legacy.title)
        assertTrue(legacy.value.contains("Ticking away"))
        val legacyReq = server.takeRequest()
        assertEquals("/music/rest/getLyrics", legacyReq.requestUrl?.encodedPath)
        assertEquals("Pink Floyd", legacyReq.requestUrl?.queryParameter("artist"))
        assertEquals("Time", legacyReq.requestUrl?.queryParameter("title"))

        // Legacy getLyrics with empty value returns null
        server.enqueue(
            MockResponse().setBody(
                """{"subsonic-response":{"status":"ok","version":"1.16.1","lyrics":{"artist":"Pink Floyd","title":"Instrumental","value":"   "}}}""",
            ),
        )
        assertNull(apiClient.getLyrics(saved.id, artist = "Pink Floyd", title = "Instrumental"))
        server.takeRequest()

        // Legacy getLyrics with missing lyrics object returns null
        server.enqueue(
            MockResponse().setBody(
                """{"subsonic-response":{"status":"ok","version":"1.16.1"}}""",
            ),
        )
        assertNull(apiClient.getLyrics(saved.id, title = "Unknown"))
    }

    @Test
    fun `getLyricsBySongId parses Navidrome v2 cueLine by 0-based index, preserves spaces, and maps agents`() = runTest {
        val (saved, apiClient) = registerServer(
            scope = backgroundScope,
            extensionsJson = """[{"name":"formPost","versions":[1]},{"name":"songLyrics","versions":[1,2]}]""",
            fileName = "lyrics_cueline.preferences_pb",
        )
        assertTrue(saved.capabilities.supportsEnhancedSongLyrics)

        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "subsonic-response": {
                    "status": "ok",
                    "version": "1.16.1",
                    "openSubsonic": true,
                    "lyricsList": {
                      "structuredLyrics": [
                        {
                          "displayArtist": "Michael Jackson",
                          "displayTitle": "Black or White",
                          "lang": "en",
                          "synced": true,
                          "kind": "main",
                          "agents": [
                            {"id": "v1", "role": "main"},
                            {"id": "__nd_bg__|v1", "role": "bg"}
                          ],
                          "line": [
                            {"start": 63112, "value": "Plain intro line"},
                            {"start": 76394, "value": "I took "},
                            {"start": 80000, "value": "Hold on (Ooh)"}
                          ],
                          "cueLine": [
                            {
                              "index": 1,
                              "start": 76394,
                              "end": 76937,
                              "value": "I took ",
                              "agentId": "v1",
                              "cue": [
                                {"start": 76394, "end": 76705, "byteStart": 0, "byteEnd": 1, "value": "I "},
                                {"start": 76705, "end": 76937, "byteStart": 2, "byteEnd": 6, "value": "took "}
                              ]
                            },
                            {
                              "index": 2,
                              "start": 80500,
                              "end": 81500,
                              "value": "(Ooh)",
                              "agentId": "__nd_bg__|v1",
                              "cue": [
                                {"start": 80500, "end": 81500, "byteStart": 0, "byteEnd": 4, "value": "(Ooh)"}
                              ]
                            },
                            {
                              "index": 2,
                              "start": 80000,
                              "end": 81200,
                              "value": "Hold on",
                              "agentId": "v1",
                              "cue": [
                                {"start": 80000, "end": 80400, "byteStart": 0, "byteEnd": 3, "value": "Hold"},
                                {"start": 80400, "end": 81200, "byteStart": 5, "byteEnd": 6, "value": "on"}
                              ]
                            }
                          ]
                        }
                      ]
                    }
                  }
                }
                """.trimIndent(),
            ),
        )

        val tracks = apiClient.getLyricsBySongId(saved.id, songId = "0LxJw6PBVMPIpItIRhHDWw")
        assertEquals(1, tracks.size)
        val track = tracks.single()
        assertEquals("main", track.kind)
        assertEquals(4, track.lines.size)

        // Line 0 remains plain line-level text
        assertFalse(track.lines[0].isWordSynced)
        assertEquals("Plain intro line", track.lines[0].value)
        assertEquals(63_112L, track.lines[0].startMs)

        // Line 1 attaches cueLine with exact timestamps and spaces
        val line1 = track.lines[1]
        assertTrue(line1.isWordSynced)
        assertEquals("main", line1.agent)
        assertEquals(2, line1.words.size)
        assertEquals("I ", line1.words[0].value)
        assertEquals(76_394L, line1.words[0].startMs)
        assertEquals(76_705L, line1.words[0].endMs)
        assertEquals("took ", line1.words[1].value)
        assertEquals(76_705L, line1.words[1].startMs)
        assertEquals(76_937L, line1.words[1].endMs)

        // Line 2 splits into main first (even though bg appeared first in JSON), preserving byte-gap space
        val line2Main = track.lines[2]
        assertEquals("main", line2Main.agent)
        assertEquals("Hold on", line2Main.value)
        assertEquals(2, line2Main.words.size)
        assertEquals("Hold ", line2Main.words[0].value)
        assertEquals("on", line2Main.words[1].value)

        val line2Bg = track.lines[3]
        assertEquals("bg", line2Bg.agent)
        assertEquals("(Ooh)", line2Bg.value)
        assertEquals(1, line2Bg.words.size)

        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertTrue(request.body.readUtf8().contains("enhanced=true"))
    }

    @Test
    fun `getLyricsBySongId handles out-of-bounds cueLine, empty cue, duplicate index, syllables, and inline+cueLine coexistence`() = runTest {
        val (saved, apiClient) = registerServer(
            scope = backgroundScope,
            extensionsJson = """[{"name":"songLyrics","versions":[1,2]}]""",
            fileName = "lyrics_cueline_edges.preferences_pb",
        )

        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "subsonic-response": {
                    "status": "ok",
                    "version": "1.16.1",
                    "openSubsonic": true,
                    "lyricsList": {
                      "structuredLyrics": [
                        {
                          "lang": "en",
                          "synced": true,
                          "line": [
                            {"start": 1000, "value": "Empty cue fallback"},
                            {
                              "start": 2000,
                              "value": "Inline syllables",
                              "syllables": [
                                {"start": 2000, "end": 2400, "value": "In"},
                                {"start": 2400, "end": 2900, "value": "line"}
                              ]
                            },
                            {
                              "start": 4000,
                              "value": "Both inline and cueLine",
                              "words": [
                                {"start": 4000, "end": 4500, "value": "Old "}
                              ]
                            }
                          ],
                          "cueLine": [
                            {"index": -1, "start": 500, "cue": [{"start": 500, "end": 800, "value": "Neg"}]},
                            {"index": 99, "start": 99000, "cue": [{"start": 99000, "end": 99500, "value": "OOB"}]},
                            {"index": 0, "start": 1000, "value": "Empty cue fallback", "cue": []},
                            {
                              "index": 2,
                              "start": 4000,
                              "end": 5000,
                              "value": "Main cue",
                              "cue": [
                                {"start": 4000, "end": 4400, "value": "Main "},
                                {"start": 4400, "end": 5000, "value": "cue"}
                              ]
                            },
                            {
                              "index": 2,
                              "start": 4000,
                              "end": 5000,
                              "value": "Duplicate overwrite attempt",
                              "cue": [
                                {"start": 4000, "end": 5000, "value": "Wrong"}
                              ]
                            }
                          ]
                        }
                      ]
                    }
                  }
                }
                """.trimIndent(),
            ),
        )

        val tracks = apiClient.getLyricsBySongId(saved.id, songId = "song-edges")
        assertEquals(1, tracks.size)
        val lines = tracks.single().lines
        assertEquals(3, lines.size)

        // Line 0: empty cue degrades cleanly to plain line text
        assertEquals("Empty cue fallback", lines[0].value)
        assertFalse(lines[0].isWordSynced)

        // Line 1: inline syllables still work
        assertTrue(lines[1].isWordSynced)
        assertEquals(listOf("In", "line"), lines[1].words.map { it.value })

        // Line 2: coexistence produces only ONE word list and duplicate index does not overwrite main cue
        assertTrue(lines[2].isWordSynced)
        assertEquals(listOf("Main ", "cue"), lines[2].words.map { it.value })
    }

    @Test
    fun `getLyricsBySongId omits enhanced param on legacy server without OpenSubsonic extensions`() = runTest {
        val registry = TofuCertificateRegistry()
        val client = SharedOkHttpClientFactory.create(registry, TEST_APP_VERSION_NAME)
        val resolver = ServerEndpointResolver()
        val executor = SubsonicHttpExecutor(client, json, registry, resolver)
        val dataStore = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { tempFolder.newFile("lyrics_legacy_server.preferences_pb") },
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

        // Legacy server returns 404 on getOpenSubsonicExtensions, succeeds on ping
        server.enqueue(MockResponse().setResponseCode(404))
        server.enqueue(
            MockResponse().setBody(
                """{"subsonic-response":{"status":"ok","version":"1.16.1"}}""",
            ),
        )
        val saved = repository.testAndSaveServer(
            ServerDraft(
                name = "Legacy Subsonic",
                primaryUrl = server.url("/music/").toString(),
                username = "listener",
                secret = "secret-pass",
                allowInsecureHttp = true,
            ),
        ).getOrThrow()
        server.takeRequest()
        server.takeRequest()

        assertFalse(saved.capabilities.supportsEnhancedSongLyrics)

        server.enqueue(
            MockResponse().setBody(
                """{"subsonic-response":{"status":"ok","version":"1.16.1","lyricsList":{"structuredLyrics":[{"synced":true,"line":[{"start":1000,"value":"Legacy line"}]}]}}}""",
            ),
        )

        val tracks = apiClient.getLyricsBySongId(saved.id, songId = "song-legacy")
        assertEquals(1, tracks.size)
        assertEquals("Legacy line", tracks.single().lines.single().value)

        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("song-legacy", request.requestUrl?.queryParameter("id"))
        assertNull(request.requestUrl?.queryParameter("enhanced"))
    }

    @Test
    fun `getLyricsBySongId auto-refreshes stale persisted songLyrics v1 server to v2 once per session`() = runTest {
        val prefsFile = tempFolder.newFile("lyrics_stale_v1_upgrade.preferences_pb")
        val cipher = AesGcmJvmCredentialCipher()

        // Session 1: Server originally saved when Navidrome only advertised songLyrics v1
        val registry1 = TofuCertificateRegistry()
        val client1 = SharedOkHttpClientFactory.create(registry1, TEST_APP_VERSION_NAME)
        val resolver1 = ServerEndpointResolver()
        val executor1 = SubsonicHttpExecutor(client1, json, registry1, resolver1)
        val dataStore1 = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { prefsFile },
        )
        val repository1 = DataStoreServerRepository(
            dataStore = dataStore1,
            credentialCipher = cipher,
            json = json,
            certificateRegistry = registry1,
            endpointResolver = resolver1,
            httpExecutor = executor1,
        )

        server.enqueue(
            MockResponse().setBody(
                """{"subsonic-response":{"status":"ok","version":"1.16.1","openSubsonic":true,"type":"navidrome","serverVersion":"0.58.0","openSubsonicExtensions":[{"name":"formPost","versions":[1]},{"name":"songLyrics","versions":[1]}]}}""",
            ),
        )
        server.enqueue(
            MockResponse().setBody(
                """{"subsonic-response":{"status":"ok","version":"1.16.1","openSubsonic":true,"type":"navidrome","serverVersion":"0.58.0"}}""",
            ),
        )
        val savedV1 = repository1.testAndSaveServer(
            ServerDraft(
                name = "Upgraded Navidrome",
                primaryUrl = server.url("/music/").toString(),
                username = "listener",
                secret = "secret-pass",
                allowInsecureHttp = true,
            ),
        ).getOrThrow()
        assertFalse(savedV1.capabilities.supportsEnhancedSongLyrics)
        server.takeRequest()
        server.takeRequest()

        // Session 2: Fresh repository & API client sharing the persisted DataStore (hasProbedCapabilitiesInSession == false)
        val registry2 = TofuCertificateRegistry()
        val client2 = SharedOkHttpClientFactory.create(registry2, TEST_APP_VERSION_NAME)
        val resolver2 = ServerEndpointResolver()
        val executor2 = SubsonicHttpExecutor(client2, json, registry2, resolver2)
        val repository2 = DataStoreServerRepository(
            dataStore = dataStore1,
            credentialCipher = cipher,
            json = json,
            certificateRegistry = registry2,
            endpointResolver = resolver2,
            httpExecutor = executor2,
        )
        val apiClient2 = DefaultSubsonicApiClient(repository2, executor2)
        assertFalse(repository2.hasProbedCapabilitiesInSession(savedV1.id))

        // Upgraded Navidrome 0.64.2 now advertises songLyrics [1,2] and returns cueLine
        server.enqueue(
            MockResponse().setBody(
                """{"subsonic-response":{"status":"ok","version":"1.16.1","openSubsonic":true,"type":"navidrome","serverVersion":"0.64.2","openSubsonicExtensions":[{"name":"formPost","versions":[1]},{"name":"songLyrics","versions":[1,2]}]}}""",
            ),
        )
        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "subsonic-response": {
                    "status": "ok",
                    "version": "1.16.1",
                    "openSubsonic": true,
                    "lyricsList": {
                      "structuredLyrics": [
                        {
                          "lang": "en",
                          "synced": true,
                          "kind": "main",
                          "line": [
                            {"start": 63112, "value": "Plain line"},
                            {"start": 76394, "value": "I took "}
                          ],
                          "cueLine": [
                            {
                              "index": 1,
                              "start": 76394,
                              "end": 76937,
                              "value": "I took ",
                              "cue": [
                                {"start": 76394, "end": 76705, "value": "I "},
                                {"start": 76705, "end": 76937, "value": "took "}
                              ]
                            }
                          ]
                        }
                      ]
                    }
                  }
                }
                """.trimIndent(),
            ),
        )

        val tracks = apiClient2.getLyricsBySongId(savedV1.id, songId = "0LxJw6PBVMPIpItIRhHDWw")
        assertEquals(1, tracks.size)
        assertTrue(tracks.single().lines[1].isWordSynced)
        assertEquals(listOf("I ", "took "), tracks.single().lines[1].words.map { it.value })

        // Verify probe happened first, followed immediately by getLyricsBySongId with enhanced=true
        val probeReq = server.takeRequest()
        assertEquals("/music/rest/getOpenSubsonicExtensions", probeReq.requestUrl?.encodedPath)
        val lyricsReq = server.takeRequest()
        assertEquals("/music/rest/getLyricsBySongId", lyricsReq.requestUrl?.encodedPath)
        assertEquals("POST", lyricsReq.method)
        assertTrue(lyricsReq.body.readUtf8().contains("enhanced=true"))

        // Verify capabilities were persisted in DataStore
        val persisted = repository2.servers.first().single { it.id == savedV1.id }
        assertTrue(persisted.capabilities.supportsEnhancedSongLyrics)
        assertEquals(2, persisted.capabilities.songLyricsVersion)
        assertEquals("0.64.2", persisted.capabilities.serverVersion)
        assertTrue(repository2.hasProbedCapabilitiesInSession(savedV1.id))
    }

    @Test
    fun `getLyricsBySongId slices UTF-8 byteStart-byteEnd when cue value is omitted and falls back if enhanced=true fails`() = runTest {
        val (saved, apiClient) = registerServer(
            scope = backgroundScope,
            extensionsJson = """[{"name":"formPost","versions":[1]},{"name":"songLyrics","versions":[1,2]}]""",
            fileName = "lyrics_byte_slice_and_fallback.preferences_pb",
        )

        // Case 1: cue omits `value`, relying purely on UTF-8 byteStart/byteEnd into cueLine.value
        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "subsonic-response": {
                    "status": "ok",
                    "version": "1.16.1",
                    "openSubsonic": true,
                    "lyricsList": {
                      "structuredLyrics": [
                        {
                          "lang": "en",
                          "synced": true,
                          "agents": [
                            {"id": "v1", "role": "person"},
                            {"id": "v2", "role": "person"}
                          ],
                          "line": [
                            {"start": 1000, "value": "Hold on"}
                          ],
                          "cueLine": [
                            {
                              "index": 0,
                              "start": 1000,
                              "end": 2200,
                              "value": "Hold on",
                              "agentId": "v2",
                              "cue": [
                                {"start": 1000, "end": 1500, "byteStart": 0, "byteEnd": 3},
                                {"start": 1500, "end": 2200, "byteStart": 5, "byteEnd": 6}
                              ]
                            }
                          ]
                        }
                      ]
                    }
                  }
                }
                """.trimIndent(),
            ),
        )
        val byteSlicedTracks = apiClient.getLyricsBySongId(saved.id, songId = "song-bytes")
        assertEquals(1, byteSlicedTracks.size)
        val slicedLine = byteSlicedTracks.single().lines.single()
        assertEquals("secondary", slicedLine.agent)
        assertTrue(slicedLine.isWordSynced)
        assertEquals(listOf("Hold ", "on"), slicedLine.words.map { it.value })
        server.takeRequest()

        // Case 2: Server uses exclusive [byteStart, byteEnd) UTF-8 byte ranges with punctuation & CJK
        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "subsonic-response": {
                    "status": "ok",
                    "version": "1.16.1",
                    "openSubsonic": true,
                    "lyricsList": {
                      "structuredLyrics": [
                        {
                          "lang": "zh",
                          "synced": true,
                          "line": [
                            {"start": 1000, "value": "Hello, world"},
                            {"start": 3000, "value": "你好，世界"}
                          ],
                          "cueLine": [
                            {
                              "index": 0,
                              "start": 1000,
                              "end": 2000,
                              "value": "Hello, world",
                              "cue": [
                                {"start": 1000, "end": 1500, "byteStart": 0, "byteEnd": 5},
                                {"start": 1500, "end": 2000, "byteStart": 7, "byteEnd": 12}
                              ]
                            },
                            {
                              "index": 1,
                              "start": 3000,
                              "end": 4200,
                              "value": "你好，世界",
                              "cue": [
                                {"start": 3000, "end": 3600, "byteStart": 0, "byteEnd": 6},
                                {"start": 3600, "end": 4200, "byteStart": 9, "byteEnd": 15}
                              ]
                            }
                          ]
                        }
                      ]
                    }
                  }
                }
                """.trimIndent(),
            ),
        )
        val exclusiveTracks = apiClient.getLyricsBySongId(saved.id, songId = "song-bytes-exclusive")
        assertEquals(1, exclusiveTracks.size)
        val asciiLine = exclusiveTracks.single().lines[0]
        assertEquals(listOf("Hello ", "world"), asciiLine.words.map { it.value })
        val cjkLine = exclusiveTracks.single().lines[1]
        assertEquals(listOf("你好", "世界"), cjkLine.words.map { it.value })
        server.takeRequest()

        // Case 3: Server rejects enhanced=true as unsupported parameter (HTTP 400) -> client retries once without enhanced=true
        server.enqueue(MockResponse().setResponseCode(400))
        server.enqueue(
            MockResponse().setBody(
                """{"subsonic-response":{"status":"ok","version":"1.16.1","lyricsList":{"structuredLyrics":[{"synced":true,"line":[{"start":2000,"value":"Fallback v1 line"}]}]}}}""",
            ),
        )
        val fallbackTracks = apiClient.getLyricsBySongId(saved.id, songId = "song-fallback")
        assertEquals(1, fallbackTracks.size)
        assertEquals("Fallback v1 line", fallbackTracks.single().lines.single().value)
        val firstAttempt = server.takeRequest()
        assertTrue(firstAttempt.body.readUtf8().contains("enhanced=true"))
        val retryAttempt = server.takeRequest()
        assertFalse(retryAttempt.body.readUtf8().contains("enhanced=true"))
    }

    @Test
    fun `getLyricsBySongId retries enhanced only on parameter-protocol incompatibility and fails fast on 5xx, auth, and 429`() = runTest {
        val (saved, apiClient) = registerServer(
            scope = backgroundScope,
            extensionsJson = """[{"name":"formPost","versions":[1]},{"name":"songLyrics","versions":[1,2]}]""",
            fileName = "lyrics_fallback_policy.preferences_pb",
        )
        val baselineRequests = server.requestCount

        // 1. Subsonic protocol error (code 20) -> retries once without enhanced (2 requests)
        server.enqueue(
            MockResponse().setBody(
                """{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":20,"message":"Incompatible protocol"}}}""",
            ),
        )
        server.enqueue(
            MockResponse().setBody(
                """{"subsonic-response":{"status":"ok","version":"1.16.1","lyricsList":{"structuredLyrics":[{"synced":true,"line":[{"start":1000,"value":"Standard v1"}]}]}}}""",
            ),
        )
        val downgraded = apiClient.getLyricsBySongId(saved.id, songId = "song-compat")
        assertEquals("Standard v1", downgraded.single().lines.single().value)
        assertEquals(baselineRequests + 2, server.requestCount)
        assertTrue(server.takeRequest().body.readUtf8().contains("enhanced=true"))
        assertFalse(server.takeRequest().body.readUtf8().contains("enhanced=true"))

        // 2. Empty structured lyrics -> 1 request (no retry)
        server.enqueue(
            MockResponse().setBody(
                """{"subsonic-response":{"status":"ok","version":"1.16.1","lyricsList":{}}}""",
            ),
        )
        assertTrue(apiClient.getLyricsBySongId(saved.id, songId = "song-empty").isEmpty())
        assertEquals(baselineRequests + 3, server.requestCount)
        server.takeRequest()

        // 3. HTTP 500 -> 1 request (no fallback retry)
        server.enqueue(MockResponse().setResponseCode(500))
        val err500 = runCatching { apiClient.getLyricsBySongId(saved.id, songId = "song-500") }.exceptionOrNull()
        assertTrue(err500 is SubsonicHttpStatusException && err500.statusCode == 500)
        assertEquals(baselineRequests + 4, server.requestCount)
        server.takeRequest()

        // 4. HTTP 503 -> 1 request (no fallback retry)
        server.enqueue(MockResponse().setResponseCode(503))
        val err503 = runCatching { apiClient.getLyricsBySongId(saved.id, songId = "song-503") }.exceptionOrNull()
        assertTrue(err503 is SubsonicHttpStatusException && err503.statusCode == 503)
        assertEquals(baselineRequests + 5, server.requestCount)
        server.takeRequest()

        // 5. HTTP 429 Retry-After -> 1 request (no fallback retry)
        server.enqueue(MockResponse().setResponseCode(429).addHeader("Retry-After", "5"))
        val err429 = runCatching { apiClient.getLyricsBySongId(saved.id, songId = "song-429") }.exceptionOrNull()
        assertTrue(err429 is SubsonicHttpStatusException && err429.statusCode == 429)
        assertEquals(baselineRequests + 6, server.requestCount)
        server.takeRequest()

        // 6. Subsonic auth error (code 40) -> 1 request (no fallback retry)
        server.enqueue(
            MockResponse().setBody(
                """{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":40,"message":"Wrong username or password"}}}""",
            ),
        )
        val errAuth = runCatching { apiClient.getLyricsBySongId(saved.id, songId = "song-auth") }.exceptionOrNull()
        assertTrue(errAuth is SubsonicApiException && errAuth.code == SubsonicApiException.ERROR_WRONG_CREDENTIALS)
        assertEquals(baselineRequests + 7, server.requestCount)
        server.takeRequest()

        // 7. HTTP 429 (without Retry-After) returning Subsonic JSON error code=0 -> 1 request (no fallback retry)
        server.enqueue(
            MockResponse()
                .setResponseCode(429)
                .setBody("""{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":0,"message":"Too many requests"}}}"""),
        )
        val err429Json = runCatching { apiClient.getLyricsBySongId(saved.id, songId = "song-429-json") }.exceptionOrNull()
        assertTrue(err429Json is SubsonicApiException && err429Json.httpStatusCode == 429 && err429Json.code == 0)
        assertEquals(baselineRequests + 8, server.requestCount)
        server.takeRequest()

        // 8. HTTP 501 returning Subsonic JSON error code=0 -> retries once without enhanced (2 requests)
        server.enqueue(
            MockResponse()
                .setResponseCode(501)
                .setBody("""{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":0,"message":"Enhanced lyrics not implemented"}}}"""),
        )
        server.enqueue(
            MockResponse().setBody(
                """{"subsonic-response":{"status":"ok","version":"1.16.1","lyricsList":{"structuredLyrics":[{"synced":true,"line":[{"start":1500,"value":"Recovered after 501 JSON"}]}]}}}""",
            ),
        )
        val recovered501 = apiClient.getLyricsBySongId(saved.id, songId = "song-501-json")
        assertEquals("Recovered after 501 JSON", recovered501.single().lines.single().value)
        assertEquals(baselineRequests + 10, server.requestCount)
        assertTrue(server.takeRequest().body.readUtf8().contains("enhanced=true"))
        assertFalse(server.takeRequest().body.readUtf8().contains("enhanced=true"))
    }

    private suspend fun registerServer(
        scope: CoroutineScope,
        extensionsJson: String,
        fileName: String,
    ): Pair<ServerConfig, SubsonicApiClient> {
        val registry = TofuCertificateRegistry()
        val client = SharedOkHttpClientFactory.create(registry, TEST_APP_VERSION_NAME)
        val resolver = ServerEndpointResolver()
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
                name = "Navidrome Lyrics",
                primaryUrl = server.url("/music/").toString(),
                username = "listener",
                secret = "secret-pass",
                allowInsecureHttp = true,
            ),
        ).getOrThrow()
        // Drain handshake requests so test assertions inspect only lyrics calls
        server.takeRequest()
        server.takeRequest()
        return saved to apiClient
    }
}
