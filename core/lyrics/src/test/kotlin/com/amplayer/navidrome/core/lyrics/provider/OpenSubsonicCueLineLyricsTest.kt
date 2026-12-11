package com.amplayer.navidrome.core.lyrics.provider

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.amplayer.navidrome.core.lyrics.parser.LyricsTimestampUtil
import com.amplayer.navidrome.core.model.LyricsSource
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.VoiceAgent
import com.amplayer.navidrome.core.subsonic.CredentialCipher
import com.amplayer.navidrome.core.subsonic.ServerDraft
import com.amplayer.navidrome.core.subsonic.SubsonicApiClient
import com.amplayer.navidrome.core.subsonic.SubsonicClientFactory
import com.amplayer.navidrome.core.subsonic.network.SubsonicHttpStatusException
import com.amplayer.navidrome.core.subsonic.tls.SharedOkHttpClientFactory
import com.amplayer.navidrome.core.subsonic.tls.TofuCertificateRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.runTest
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

class OpenSubsonicCueLineLyricsTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var server: MockWebServer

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
    fun endToEndHttpJsonCueLineAttachesToIndexedLinePreservingExactMsAndEnglishSpaces() = runTest {
        val (saved, apiClient) = registerServer(
            scope = backgroundScope,
            extensionsJson = """[{"name":"formPost","versions":[1]},{"name":"songLyrics","versions":[1,2]}]""",
            fileName = "e2e_cueline.preferences_pb",
        )
        assertTrue(saved.capabilities.supportsEnhancedSongLyrics)

        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "subsonic-response": {
                    "status": "ok",
                    "version": "1.16.1",
                    "type": "navidrome",
                    "serverVersion": "0.64.2",
                    "openSubsonic": true,
                    "lyricsList": {
                      "structuredLyrics": [
                        {
                          "displayArtist": "Michael Jackson",
                          "displayTitle": "Black or White",
                          "lang": "en",
                          "synced": true,
                          "kind": "main",
                          "line": [
                            {"start": 63112, "value": "Plain line zero"},
                            {"start": 76394, "value": "I took "}
                          ],
                          "cueLine": [
                            {
                              "index": 1,
                              "start": 76394,
                              "end": 76937,
                              "value": "I took ",
                              "cue": [
                                {"start": 76394, "end": 76705, "byteStart": 0, "byteEnd": 1, "value": "I "},
                                {"start": 76705, "end": 76937, "byteStart": 2, "byteEnd": 6, "value": "took "}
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

        val provider = OpenSubsonicLyricsProvider(apiClient)
        val song = Song(
            id = "0LxJw6PBVMPIpItIRhHDWw",
            serverId = saved.id,
            title = "Black or White",
            displayArtist = "Michael Jackson",
            albumTitle = "Dangerous",
            durationMs = 256_000L,
        )

        val track = provider.fetch(song, LyricsFetchOptions())
        assertNotNull(track)
        assertTrue(track!!.isSynced)
        assertTrue(track.isWordByWord)

        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/music/rest/getLyricsBySongId", request.requestUrl?.encodedPath)
        val body = request.body.readUtf8()
        assertTrue(body.contains("id=0LxJw6PBVMPIpItIRhHDWw"))
        assertTrue(body.contains("enhanced=true"))

        val contentLines = track.lines.filterNot { it.isInterlude }
        assertEquals(2, contentLines.size)

        // Line 0: plain line-level text only
        val line0 = contentLines[0]
        assertEquals(63_112L, line0.startTimeMs)
        assertEquals("Plain line zero", line0.text)
        assertFalse(line0.isWordSynced)
        assertTrue(line0.words.isEmpty())

        // Line 1: cueLine.index = 1 attached with exact ms and preserved English word space
        val line1 = contentLines[1]
        assertEquals(76_394L, line1.startTimeMs)
        assertEquals(76_937L, line1.endTimeMs)
        assertTrue(line1.isWordSynced)
        assertEquals(2, line1.words.size)

        assertEquals("I", line1.words[0].text)
        assertEquals(76_394L, line1.words[0].startTimeMs)
        assertEquals(76_705L, line1.words[0].endTimeMs)
        assertTrue(line1.words[0].isTrailingSpace)

        assertEquals("took", line1.words[1].text)
        assertEquals(76_705L, line1.words[1].startTimeMs)
        assertEquals(76_937L, line1.words[1].endTimeMs)

        assertEquals("I took", LyricsTimestampUtil.joinWordsText(line1.words))
    }

    @Test
    fun endToEndPlainLineOnlyAndLegacyServerOmitEnhancedParam() = runTest {
        val (saved, apiClient) = registerServer(
            scope = backgroundScope,
            extensionsJson = """[{"name":"songLyrics","versions":[1]}]""",
            fileName = "e2e_plain_v1.preferences_pb",
        )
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
                          "lang": "en",
                          "synced": true,
                          "line": [
                            {"start": 1000, "value": "First plain line"},
                            {"start": 3500, "value": "Second plain line"}
                          ]
                        }
                      ]
                    }
                  }
                }
                """.trimIndent(),
            ),
        )

        val track = OpenSubsonicLyricsProvider(apiClient).fetch(
            song = Song(id = "song-v1", serverId = saved.id, title = "Plain", displayArtist = "Artist", albumTitle = "Album", durationMs = 120_000L),
            options = LyricsFetchOptions(),
        )
        assertNotNull(track)
        assertTrue(track!!.isSynced)
        assertFalse(track.isWordByWord)
        val contentLines = track.lines.filterNot { it.isInterlude }
        assertEquals(2, contentLines.size)
        assertEquals("First plain line", contentLines[0].text)
        assertEquals("Second plain line", contentLines[1].text)
        assertTrue(contentLines.all { it.words.isEmpty() })

        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertNull(request.requestUrl?.queryParameter("enhanced"))
    }

    @Test
    fun endToEndPreservesInlineWordsAndSyllablesSamples() = runTest {
        val (saved, apiClient) = registerServer(
            scope = backgroundScope,
            extensionsJson = """[{"name":"formPost","versions":[1]},{"name":"songLyrics","versions":[1,2]}]""",
            fileName = "e2e_inline_words_syllables.preferences_pb",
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
                            {
                              "start": 1000,
                              "end": 2200,
                              "value": "Hello, world!",
                              "words": [
                                {"start": 1000, "end": 1600, "value": "Hello, "},
                                {"start": 1600, "end": 2200, "value": "world!"}
                              ]
                            },
                            {
                              "start": 3000,
                              "end": 4200,
                              "value": "To-gether",
                              "syllables": [
                                {"start": 3000, "end": 3400, "value": "To-"},
                                {"start": 3400, "end": 4200, "value": "gether"}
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

        val track = OpenSubsonicLyricsProvider(apiClient).fetch(
            song = Song(id = "song-inline", serverId = saved.id, title = "Inline", displayArtist = "Artist", albumTitle = "Album", durationMs = 120_000L),
            options = LyricsFetchOptions(),
        )
        assertNotNull(track)
        val contentLines = track!!.lines.filterNot { it.isInterlude }
        assertEquals(2, contentLines.size)

        assertEquals("Hello, world!", LyricsTimestampUtil.joinWordsText(contentLines[0].words))
        assertEquals(1_000L, contentLines[0].words[0].startTimeMs)
        assertEquals(1_600L, contentLines[0].words[0].endTimeMs)

        assertEquals("To-gether", LyricsTimestampUtil.joinWordsText(contentLines[1].words))
        assertEquals(3_000L, contentLines[1].words[0].startTimeMs)
        assertEquals(3_400L, contentLines[1].words[0].endTimeMs)
    }

    @Test
    fun endToEndInfersOmittedEndTimesAndPreservesByteOffsetSpacesAndPunctuation() = runTest {
        val (saved, apiClient) = registerServer(
            scope = backgroundScope,
            extensionsJson = """[{"name":"formPost","versions":[1]},{"name":"songLyrics","versions":[1,2]}]""",
            fileName = "e2e_omitted_end.preferences_pb",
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
                            {"start": 1000, "value": "Don't stop, baby!"},
                            {"start": 4000, "value": "Last word"}
                          ],
                          "cueLine": [
                            {
                              "index": 0,
                              "start": 1000,
                              "value": "Don't stop, baby!",
                              "cue": [
                                {"start": 1000, "byteStart": 0, "byteEnd": 4, "value": "Don't"},
                                {"start": 1500, "byteStart": 6, "byteEnd": 10, "value": "stop,"},
                                {"start": 2300, "byteStart": 12, "byteEnd": 16, "value": "baby!"}
                              ]
                            },
                            {
                              "index": 1,
                              "start": 4000,
                              "value": "Last word",
                              "cue": [
                                {"start": 4000, "value": "Last"},
                                {"start": 4600, "value": " word"}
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

        val track = OpenSubsonicLyricsProvider(apiClient).fetch(
            song = Song(id = "song-omitted-end", serverId = saved.id, title = "Infer", displayArtist = "Artist", albumTitle = "Album", durationMs = 120_000L),
            options = LyricsFetchOptions(),
        )
        assertNotNull(track)
        val contentLines = track!!.lines.filterNot { it.isInterlude }
        assertEquals(2, contentLines.size)

        // Line 0: omitted end inferred from next word start, last word inferred from next line start
        val l0 = contentLines[0]
        assertEquals("Don't stop, baby!", LyricsTimestampUtil.joinWordsText(l0.words))
        assertEquals(1_000L, l0.words[0].startTimeMs)
        assertEquals(1_500L, l0.words[0].endTimeMs)
        assertEquals(1_500L, l0.words[1].startTimeMs)
        assertEquals(2_300L, l0.words[1].endTimeMs)
        assertEquals(2_300L, l0.words[2].startTimeMs)
        assertEquals(4_000L, l0.words[2].endTimeMs)

        // Line 1: leading space preserved on second word, final word inferred as start + 450ms
        val l1 = contentLines[1]
        assertEquals("Last word", LyricsTimestampUtil.joinWordsText(l1.words))
        assertEquals(4_000L, l1.words[0].startTimeMs)
        assertEquals(4_600L, l1.words[0].endTimeMs)
        assertEquals(4_600L, l1.words[1].startTimeMs)
        assertEquals(5_050L, l1.words[1].endTimeMs)
    }

    @Test
    fun endToEndHandlesMultiVoiceCueLinesDuplicateIndexUnsortedLinesCoexistenceAndInvalidIndices() = runTest {
        val (saved, apiClient) = registerServer(
            scope = backgroundScope,
            extensionsJson = """[{"name":"formPost","versions":[1]},{"name":"songLyrics","versions":[1,2]}]""",
            fileName = "e2e_multivoice_edges.preferences_pb",
        )

        // Intentionally includes:
        // - Unsorted line timestamps (line 0 starts at 3000, line 1 starts at 1000) to prove cueLine indexes BEFORE sorting
        // - line 0: multi-voice main + bg sharing index 0 (bg listed before main in JSON)
        // - line 1: duet main + voice sharing index 1
        // - line 2: empty cueLine -> preserves plain line text
        // - line 3: both inline words AND cueLine + duplicate anonymous cueLine -> single word list, main not overwritten
        // - out-of-bounds cueLine indices (-1 and 99) -> ignored cleanly
        // - secondary translation & pronunciation tracks with Navidrome `kind`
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
                          "kind": "translation",
                          "line": [
                            {"start": 1000, "value": "第一句翻译"},
                            {"start": 3000, "value": "第二句翻译"}
                          ]
                        },
                        {
                          "lang": "en",
                          "synced": true,
                          "kind": "main",
                          "agents": [
                            {"id": "v1", "role": "main"},
                            {"id": "v2", "role": "voice"},
                            {"id": "__nd_bg__|v1", "role": "bg"}
                          ],
                          "line": [
                            {"start": 3000, "value": "Main line (echo)"},
                            {"start": 1000, "value": "Lead & Duet"},
                            {"start": 6000, "value": "Plain fallback line"},
                            {
                              "start": 8000,
                              "value": "Single word list",
                              "words": [
                                {"start": 8000, "end": 8500, "value": "Inline "}
                              ]
                            }
                          ],
                          "cueLine": [
                            {"index": -1, "start": 100, "cue": [{"start": 100, "end": 200, "value": "Bad"}]},
                            {"index": 99, "start": 99000, "cue": [{"start": 99000, "end": 99500, "value": "OOB"}]},
                            {
                              "index": 0,
                              "start": 3400,
                              "end": 4200,
                              "value": "(echo)",
                              "agentId": "__nd_bg__|v1",
                              "cue": [
                                {"start": 3400, "end": 4200, "value": "(echo)"}
                              ]
                            },
                            {
                              "index": 0,
                              "start": 3000,
                              "end": 4500,
                              "value": "Main line",
                              "agentId": "v1",
                              "cue": [
                                {"start": 3000, "end": 3500, "value": "Main "},
                                {"start": 3500, "end": 4500, "value": "line"}
                              ]
                            },
                            {
                              "index": 1,
                              "start": 1000,
                              "end": 2000,
                              "value": "Lead part",
                              "agentId": "v1",
                              "cue": [
                                {"start": 1000, "end": 1400, "value": "Lead "},
                                {"start": 1400, "end": 2000, "value": "part"}
                              ]
                            },
                            {
                              "index": 1,
                              "start": 1200,
                              "end": 2200,
                              "value": "Duet part",
                              "agentId": "v2",
                              "cue": [
                                {"start": 1200, "end": 1700, "value": "Duet "},
                                {"start": 1700, "end": 2200, "value": "part"}
                              ]
                            },
                            {
                              "index": 2,
                              "start": 6000,
                              "value": "Plain fallback line",
                              "cue": []
                            },
                            {
                              "index": 3,
                              "start": 8000,
                              "end": 9000,
                              "value": "Cue wins once",
                              "cue": [
                                {"start": 8000, "end": 8300, "value": "Cue "},
                                {"start": 8300, "end": 8600, "value": "wins "},
                                {"start": 8600, "end": 9000, "value": "once"}
                              ]
                            },
                            {
                              "index": 3,
                              "start": 8000,
                              "end": 9000,
                              "value": "Duplicate ignored",
                              "cue": [
                                {"start": 8000, "end": 9000, "value": "Wrong"}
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

        val track = OpenSubsonicLyricsProvider(apiClient).fetch(
            song = Song(id = "song-multivoice", serverId = saved.id, title = "Multi", displayArtist = "Artist", albumTitle = "Album", durationMs = 120_000L),
            options = LyricsFetchOptions(),
        )
        assertNotNull(track)
        assertTrue(track!!.isWordByWord)
        assertTrue(track.hasDuet)
        assertTrue(track.hasTranslation)

        val contentLines = track.lines.filterNot { it.isInterlude }
        // Sorted chronologically:
        // [0] 1000ms Lead part (PRIMARY, translated)
        // [1] 1200ms Duet part (SECONDARY)
        // [2] 3000ms Main line (PRIMARY, with bg "(echo)" attached, translated)
        // [3] 6000ms Plain fallback line (no words)
        // [4] 8000ms Cue wins once (single word list, 3 words)
        assertEquals(5, contentLines.size)

        assertEquals(1_000L, contentLines[0].startTimeMs)
        assertEquals(VoiceAgent.PRIMARY, contentLines[0].voiceAgent)
        assertEquals("Lead part", LyricsTimestampUtil.joinWordsText(contentLines[0].words))
        assertEquals("第一句翻译", contentLines[0].translation)

        assertEquals(1_200L, contentLines[1].startTimeMs)
        assertEquals(VoiceAgent.SECONDARY, contentLines[1].voiceAgent)
        assertEquals("Duet part", LyricsTimestampUtil.joinWordsText(contentLines[1].words))

        assertEquals(3_000L, contentLines[2].startTimeMs)
        assertEquals(VoiceAgent.PRIMARY, contentLines[2].voiceAgent)
        assertEquals("Main line", LyricsTimestampUtil.joinWordsText(contentLines[2].words))
        assertEquals("第二句翻译", contentLines[2].translation)
        assertEquals(1, contentLines[2].backgroundLines.size)
        val bgLine = contentLines[2].backgroundLines.single()
        assertEquals(VoiceAgent.BACKGROUND, bgLine.voiceAgent)
        assertEquals("(echo)", LyricsTimestampUtil.joinWordsText(bgLine.words))
        assertEquals(3_400L, bgLine.words.single().startTimeMs)
        assertEquals(4_200L, bgLine.words.single().endTimeMs)

        assertEquals(6_000L, contentLines[3].startTimeMs)
        assertEquals("Plain fallback line", contentLines[3].text)
        assertFalse(contentLines[3].isWordSynced)

        assertEquals(8_000L, contentLines[4].startTimeMs)
        assertEquals(3, contentLines[4].words.size)
        assertEquals("Cue wins once", LyricsTimestampUtil.joinWordsText(contentLines[4].words))
    }

    @Test
    fun endToEndRequestCountsForUnsupportedEnhancedParamEmptyStructuredAnd5xx() = runTest {
        val (saved, apiClient) = registerServer(
            scope = backgroundScope,
            extensionsJson = """[{"name":"formPost","versions":[1]},{"name":"songLyrics","versions":[1,2]}]""",
            fileName = "e2e_request_counts.preferences_pb",
        )
        val provider = OpenSubsonicLyricsProvider(apiClient)
        val song = Song(
            id = "song-req-count",
            serverId = saved.id,
            title = "Midnight City",
            displayArtist = "M83",
            albumTitle = "Hurry Up",
            durationMs = 243_000L,
        )

        // 1. Unsupported `enhanced=true` param (HTTP 400) -> 1 retry without enhanced -> 2 requests total
        val beforeUnsupported = server.requestCount
        server.enqueue(MockResponse().setResponseCode(400))
        server.enqueue(
            MockResponse().setBody(
                """{"subsonic-response":{"status":"ok","version":"1.16.1","lyricsList":{"structuredLyrics":[{"synced":true,"line":[{"start":1000,"value":"V1 recovered"}]}]}}}""",
            ),
        )
        val recovered = provider.fetch(song, LyricsFetchOptions())
        assertNotNull(recovered)
        assertEquals(LyricsSource.OPEN_SUBSONIC_STRUCTURED, recovered!!.source)
        assertEquals(2, server.requestCount - beforeUnsupported)
        val req1 = server.takeRequest()
        assertEquals("/music/rest/getLyricsBySongId", req1.requestUrl?.encodedPath)
        assertTrue(req1.body.readUtf8().contains("enhanced=true"))
        val req2 = server.takeRequest()
        assertEquals("/music/rest/getLyricsBySongId", req2.requestUrl?.encodedPath)
        assertFalse(req2.body.readUtf8().contains("enhanced=true"))

        // 2. Empty structured response -> falls back once to legacy getLyrics -> 2 requests total
        val beforeEmpty = server.requestCount
        server.enqueue(
            MockResponse().setBody(
                """{"subsonic-response":{"status":"ok","version":"1.16.1","lyricsList":{}}}""",
            ),
        )
        server.enqueue(
            MockResponse().setBody(
                """{"subsonic-response":{"status":"ok","version":"1.16.1","lyrics":{"artist":"M83","title":"Midnight City","value":"Legacy line"}}}""",
            ),
        )
        val legacy = provider.fetch(song, LyricsFetchOptions())
        assertNotNull(legacy)
        assertEquals(LyricsSource.OPEN_SUBSONIC_LEGACY, legacy!!.source)
        assertEquals(2, server.requestCount - beforeEmpty)
        assertEquals("/music/rest/getLyricsBySongId", server.takeRequest().requestUrl?.encodedPath)
        assertEquals("/music/rest/getLyrics", server.takeRequest().requestUrl?.encodedPath)

        // 3. Transient HTTP 503 -> fails fast with 1 request total (zero enhanced retry, zero legacy fallback)
        val before503 = server.requestCount
        server.enqueue(MockResponse().setResponseCode(503))
        val err = runCatching { provider.fetch(song, LyricsFetchOptions()) }.exceptionOrNull()
        assertTrue(err is SubsonicHttpStatusException && err.statusCode == 503)
        assertEquals(1, server.requestCount - before503)
        assertEquals("/music/rest/getLyricsBySongId", server.takeRequest().requestUrl?.encodedPath)
    }

    @Test
    fun providerSkipsPluginAndLocalServerIdsWithZeroApiCalls() = runTest {
        val (_, apiClient) = registerServer(
            scope = backgroundScope,
            extensionsJson = """[{"name":"songLyrics","versions":[1,2]}]""",
            fileName = "skip_non_subsonic.preferences_pb",
        )
        val requestsBefore = server.requestCount
        val provider = OpenSubsonicLyricsProvider(apiClient)

        val pluginSong = Song(
            id = "p-track-1",
            serverId = ServerId("${ServerId.PLUGIN_PREFIX}demo"),
            title = "Plugin Track",
            displayArtist = "Plugin Artist",
            durationMs = 180_000L,
        )
        val localSong = Song(
            id = "l-track-1",
            serverId = ServerId("${ServerId.LOCAL_PREFIX}music"),
            title = "Local Track",
            displayArtist = "Local Artist",
            durationMs = 180_000L,
        )

        assertNull(provider.fetch(pluginSong, LyricsFetchOptions()))
        assertNull(provider.fetch(localSong, LyricsFetchOptions()))
        assertEquals(requestsBefore, server.requestCount)
    }

    private suspend fun registerServer(
        scope: CoroutineScope,
        extensionsJson: String,
        fileName: String,
    ): Pair<ServerConfig, SubsonicApiClient> {
        val registry = TofuCertificateRegistry()
        val okHttpClient = SharedOkHttpClientFactory.create(registry, "test-1.0")
        val dataStore = PreferenceDataStoreFactory.create(
            scope = scope,
            produceFile = { tempFolder.newFile(fileName) },
        )
        val (serverRepository, apiClient) = SubsonicClientFactory.create(
            dataStore = dataStore,
            credentialCipher = PassthroughTestCipher,
            okHttpClient = okHttpClient,
            certificateRegistry = registry,
        )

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
        val saved = serverRepository.testAndSaveServer(
            ServerDraft(
                name = "Navidrome E2E",
                primaryUrl = server.url("/music/").toString(),
                username = "test-user",
                secret = "test-secret",
                allowInsecureHttp = true,
            ),
        ).getOrThrow()
        server.takeRequest()
        server.takeRequest()
        return saved to apiClient
    }
}

private object PassthroughTestCipher : CredentialCipher {
    override fun encrypt(plaintext: String): String = "enc:$plaintext"
    override fun decrypt(ciphertext: String): String = ciphertext.removePrefix("enc:")
}
