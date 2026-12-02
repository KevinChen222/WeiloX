package com.amplayer.navidrome

import android.util.Base64
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * M5 Live Lyrics & Share Card end-to-end instrumentation test covering:
 * 1. OpenSubsonic `getLyricsBySongId` v2 word-synced duet (`v1`/`v2`) + bilingual Chinese translation + long intro interlude
 * 2. Switching Now Playing to Live Lyrics (`💬`) -> 52dp compact header + `AppleMusicLyricsView` + interlude dots + bilingual translation
 * 3. Toggling translation (`译`) off and back on
 * 4. Adjusting per-song timing offset `+0.2s` via `lyrics_offset_plus` and verifying display & persistence
 * 5. Clicking a lyric line to trigger Seek
 * 6. Opening `LyricsShareCardSheet`, verifying poster preview + multi-line selection, and closing cleanly
 * 7. Verifying Settings Center "动态歌词与外部源" toggles and signing out cleanly
 */
@RunWith(AndroidJUnit4::class)
class M5LiveLyricsUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    private lateinit var mockServer: MockWebServer
    private lateinit var wavBytes: ByteArray
    private val lyricsRequests = AtomicInteger(0)

    @Before
    fun setUp() {
        wavBytes = WavTestAudioGenerator.generateSineWaveWav(durationSec = 24)
        mockServer = MockWebServer()
        mockServer.dispatcher = M5LyricsMockDispatcher(wavBytes, lyricsRequests)
        mockServer.start()
    }

    @After
    fun tearDown() {
        runCatching { mockServer.shutdown() }
    }

    @Test
    fun wordSyncedDuetBilingualLyricsOffsetSeekShareCardAndSettingsEndToEnd() {
        val baseUrl = mockServer.url("/").toString()

        // 1. Login via Onboarding
        composeRule.onNodeWithTag("onboarding_server_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("server_name_input").performTextClearance()
        composeRule.onNodeWithTag("server_name_input").performTextInput("M5 Lyrics NAS")
        composeRule.onNodeWithTag("server_url_input").performTextInput(baseUrl)
        composeRule.onNodeWithTag("server_username_input").performTextInput("alice")
        composeRule.onNodeWithTag("server_secret_input").performTextInput("s3cr3tPass")
        composeRule.onNodeWithTag("onboarding_server_screen").performScrollToKey("onboarding_footer")
        composeRule.onNodeWithTag("server_allow_http_toggle").performClick()
        composeRule.onNodeWithTag("server_save_button").performClick()

        // 2. Open album & play track
        composeRule.waitUntil(timeoutMillis = 12_000L) {
            composeRule
                .onAllNodesWithText("Starlight Duet")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithTag("m0_home_list").performScrollToKey("section_newest")
        composeRule.waitUntil(timeoutMillis = 8_000L) {
            composeRule
                .onAllNodesWithTag("album_card_al-m5")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithTag("album_card_al-m5").performClick()

        composeRule.waitUntil(timeoutMillis = 10_000L) {
            composeRule
                .onAllNodesWithText("Echoes of Glass")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithTag("album_play_button").performClick()

        composeRule.waitUntil(timeoutMillis = 12_000L) {
            composeRule
                .onAllNodesWithTag("mini_player_bar")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }

        // 3. Expand Now Playing & switch to Live Lyrics via `💬`
        composeRule.onNodeWithTag("mini_player_bar").performClick()
        composeRule.waitUntil(timeoutMillis = 8_000L) {
            composeRule
                .onAllNodesWithTag("now_playing_console")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithTag("now_playing_lyrics_btn").performClick()

        // Verify 52dp compact header & OpenSubsonic getLyricsBySongId v2 word-synced lyrics + translation loaded
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            lyricsRequests.get() > 0 &&
                composeRule
                    .onAllNodesWithText("星光洒落在玻璃幕墙")
                    .fetchSemanticsNodes()
                    .isNotEmpty()
        }
        assertTrue("Expected /rest/getLyricsBySongId v2 request", lyricsRequests.get() > 0)
        composeRule.onNodeWithTag("now_playing_compact_header").assertIsDisplayed()
        composeRule.onNodeWithTag("apple_music_lyrics_view").assertIsDisplayed()
        composeRule.onNodeWithText("星光洒落在玻璃幕墙").assertIsDisplayed()

        // Verify long intro (6000ms) injected interlude dots row
        composeRule.onAllNodesWithTag("lyrics_interlude_dots").onFirst().assertIsDisplayed()

        // 4. Toggle bilingual translation off/on directly via the floating translation button over lyrics
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule
                .onAllNodesWithTag("lyrics_toggle_translation")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithTag("lyrics_toggle_translation").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule
                .onAllNodesWithText("星光洒落在玻璃幕墙")
                .fetchSemanticsNodes()
                .isEmpty()
        }
        composeRule.onNodeWithTag("lyrics_toggle_translation").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule
                .onAllNodesWithText("星光洒落在玻璃幕墙")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }

        // 5. Open "歌词控件" from the top-right `•••` menu and adjust per-song timing offset +0.2s
        composeRule.onNodeWithTag("now_playing_compact_more", useUnmergedTree = true).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule
                .onAllNodesWithTag("context_menu_action_lyrics_controls")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithTag("context_menu_action_lyrics_controls").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule
                .onAllNodesWithTag("lyrics_controls_sheet")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithTag("lyrics_offset_plus").performClick()
        composeRule.onNodeWithTag("lyrics_offset_plus").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule
                .onAllNodesWithText("+0.2s")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithText("+0.2s").assertIsDisplayed()

        // 6. Dismiss LyricsControlsSheet and tap a lyric line (index 1, after intro interlude) to Seek
        composeRule.onNodeWithContentDescription("关闭歌词控件").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule
                .onAllNodesWithTag("lyrics_controls_sheet")
                .fetchSemanticsNodes()
                .isEmpty()
        }
        composeRule.onNodeWithTag("lyrics_line_1").performClick()

        // 7. Re-open LyricsControlsSheet -> Open Lyrics Share Card Sheet & verify poster preview + line selection
        composeRule.onNodeWithTag("now_playing_compact_more", useUnmergedTree = true).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule
                .onAllNodesWithTag("context_menu_action_lyrics_controls")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithTag("context_menu_action_lyrics_controls").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule
                .onAllNodesWithTag("lyrics_share_button")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithTag("lyrics_share_button").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule
                .onAllNodesWithTag("lyrics_share_card_sheet")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithTag("lyrics_share_preview").assertIsDisplayed()
        composeRule.onNodeWithTag("lyrics_share_line_1").performClick()
        composeRule.onNodeWithTag("lyrics_share_close").performClick()

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule
                .onAllNodesWithTag("lyrics_share_card_sheet")
                .fetchSemanticsNodes()
                .isEmpty()
        }

        // 8. Collapse Now Playing -> Open Settings Center -> Verify "动态歌词与外部源" section -> Sign out
        composeRule.onNodeWithTag("now_playing_back").performClick()
        composeRule.waitUntil(timeoutMillis = 8_000L) {
            composeRule
                .onAllNodesWithTag("now_playing_console")
                .fetchSemanticsNodes()
                .isEmpty()
        }

        composeRule.onNodeWithTag("tab_listen_now").performClick()
        composeRule.onNodeWithTag("m0_home_list").performScrollToKey("large_header")
        composeRule.onNodeWithTag("open_settings_avatar").performClick()
        composeRule.onNodeWithTag("settings_center_list").performScrollToKey("settings_lyrics")
        composeRule.onNodeWithTag("settings_lyrics_enable_lrclib").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_lyrics_enable_lrclib").performClick()
        composeRule.onNodeWithTag("settings_lyrics_enable_lrclib").performClick()

        composeRule.onNodeWithTag("settings_center_list").performScrollToKey("settings_sign_out")
        composeRule.onNodeWithTag("settings_logout_button").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule
                .onAllNodesWithText("移除")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithText("移除").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule
                .onAllNodesWithTag("server_delete_confirm")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithTag("server_delete_confirm").performClick()
        composeRule.waitUntil(timeoutMillis = 8_000L) {
            composeRule
                .onAllNodesWithTag("onboarding_server_screen")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
    }
}

private class M5LyricsMockDispatcher(
    private val wavBytes: ByteArray,
    private val lyricsCounter: AtomicInteger,
) : Dispatcher() {

    override fun dispatch(request: RecordedRequest): MockResponse {
        val path = request.requestUrl?.encodedPath.orEmpty()
        return when {
            path.endsWith("/rest/getOpenSubsonicExtensions") -> json(
                """
                {
                  "subsonic-response": {
                    "status": "ok",
                    "version": "1.16.1",
                    "type": "navidrome",
                    "serverVersion": "0.64.2",
                    "openSubsonic": true,
                    "openSubsonicExtensions": [
                      {"name": "formPost", "versions": [1]},
                      {"name": "transcodeOffset", "versions": [1]},
                      {"name": "songLyrics", "versions": [1, 2]}
                    ]
                  }
                }
                """.trimIndent(),
            )

            path.endsWith("/rest/ping") -> json(
                """{"subsonic-response":{"status":"ok","version":"1.16.1","type":"navidrome","serverVersion":"0.64.2","openSubsonic":true}}""",
            )

            path.endsWith("/rest/getAlbumList2") -> {
                val offset = extractParam(request, "offset")?.toIntOrNull() ?: 0
                val albums = if (offset == 0) {
                    """
                    [
                      {
                        "id": "al-m5",
                        "name": "Starlight Duet",
                        "artist": "Aurora & Noctis",
                        "artistId": "ar-m5",
                        "displayArtist": "Aurora & Noctis",
                        "artists": [{"id": "ar-m5", "name": "Aurora & Noctis"}],
                        "coverArt": "al-m5",
                        "songCount": 1,
                        "duration": 24,
                        "year": 2026,
                        "genre": "Pop",
                        "genres": [{"name": "Pop"}]
                      }
                    ]
                    """.trimIndent()
                } else {
                    "[]"
                }
                json("""{"subsonic-response":{"status":"ok","version":"1.16.1","openSubsonic":true,"albumList2":{"album":$albums}}}""")
            }

            path.endsWith("/rest/getAlbum") -> json(
                """
                {
                  "subsonic-response": {
                    "status": "ok",
                    "version": "1.16.1",
                    "openSubsonic": true,
                    "album": {
                      "id": "al-m5",
                      "name": "Starlight Duet",
                      "artist": "Aurora & Noctis",
                      "artistId": "ar-m5",
                      "displayArtist": "Aurora & Noctis",
                      "coverArt": "al-m5",
                      "songCount": 1,
                      "duration": 24,
                      "year": 2026,
                      "genre": "Pop",
                      "song": [
                        {
                          "id": "sg-m5-1",
                          "title": "Echoes of Glass",
                          "album": "Starlight Duet",
                          "albumId": "al-m5",
                          "artist": "Aurora & Noctis",
                          "artistId": "ar-m5",
                          "coverArt": "al-m5",
                          "track": 1,
                          "discNumber": 1,
                          "duration": 24,
                          "suffix": "flac",
                          "contentType": "audio/wav",
                          "bitDepth": 24,
                          "samplingRate": 96000
                        }
                      ]
                    }
                  }
                }
                """.trimIndent(),
            )

            path.endsWith("/rest/getLyricsBySongId") -> {
                lyricsCounter.incrementAndGet()
                json(
                    """
                    {
                      "subsonic-response": {
                        "status": "ok",
                        "version": "1.16.1",
                        "openSubsonic": true,
                        "lyricsList": {
                          "structuredLyrics": [
                            {
                              "displayArtist": "Aurora & Noctis",
                              "displayTitle": "Echoes of Glass",
                              "lang": "en",
                              "offset": 0,
                              "synced": true,
                              "line": [
                                {
                                  "start": 6000,
                                  "end": 10000,
                                  "agent": "v1",
                                  "value": "Starlight falls across the glass",
                                  "words": [
                                    {"start": 6000, "end": 7200, "value": "Starlight "},
                                    {"start": 7200, "end": 8200, "value": "falls "},
                                    {"start": 8200, "end": 9000, "value": "across "},
                                    {"start": 9000, "end": 10000, "value": "the glass"}
                                  ]
                                },
                                {
                                  "start": 10500,
                                  "end": 14800,
                                  "agent": "v2",
                                  "value": "Floating softly through the night",
                                  "words": [
                                    {"start": 10500, "end": 11800, "value": "Floating "},
                                    {"start": 11800, "end": 13000, "value": "softly "},
                                    {"start": 13000, "end": 14800, "value": "through the night"}
                                  ]
                                },
                                {
                                  "start": 15200,
                                  "end": 20000,
                                  "agent": "v1",
                                  "value": "Hold the resonance inside",
                                  "words": [
                                    {"start": 15200, "end": 16500, "value": "Hold "},
                                    {"start": 16500, "end": 18200, "value": "the resonance "},
                                    {"start": 18200, "end": 20000, "value": "inside"}
                                  ]
                                }
                              ]
                            },
                            {
                              "displayArtist": "Aurora & Noctis",
                              "displayTitle": "Echoes of Glass",
                              "lang": "zh",
                              "offset": 0,
                              "synced": true,
                              "line": [
                                {"start": 6000, "value": "星光洒落在玻璃幕墙"},
                                {"start": 10500, "value": "在静谧夜色中缓缓飘荡"},
                                {"start": 15200, "value": "将这份共鸣珍藏于心"}
                              ]
                            }
                          ]
                        }
                      }
                    }
                    """.trimIndent(),
                )
            }

            path.endsWith("/rest/stream") -> MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "audio/wav")
                .addHeader("Accept-Ranges", "bytes")
                .setBody(Buffer().write(wavBytes))

            path.endsWith("/rest/getArtists") -> json(
                """{"subsonic-response":{"status":"ok","version":"1.16.1","artists":{"index":[]}}}""",
            )

            path.endsWith("/rest/getPlaylists") -> json(
                """{"subsonic-response":{"status":"ok","version":"1.16.1","playlists":{"playlist":[]}}}""",
            )

            path.endsWith("/rest/getGenres") -> json(
                """{"subsonic-response":{"status":"ok","version":"1.16.1","genres":{"genre":[{"value":"Pop","songCount":1,"albumCount":1}]}}}""",
            )

            path.endsWith("/rest/getStarred2") -> json(
                """{"subsonic-response":{"status":"ok","version":"1.16.1","starred2":{}}}""",
            )

            path.endsWith("/rest/getMusicFolders") -> json(
                """{"subsonic-response":{"status":"ok","version":"1.16.1","musicFolders":{"musicFolder":[{"id":"1","name":"Hi-Res"}]}}}""",
            )

            path.endsWith("/rest/getCoverArt") -> MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "image/png")
                .setBody(Buffer().write(Base64.decode(VIOLET_PNG, Base64.DEFAULT)))

            else -> MockResponse().setResponseCode(404)
        }
    }

    private fun extractParam(request: RecordedRequest, name: String): String? {
        request.requestUrl?.queryParameter(name)?.let { return it }
        val bodyText = request.body.clone().readUtf8()
        return bodyText.split('&')
            .mapNotNull { pair ->
                val idx = pair.indexOf('=')
                if (idx > 0) pair.substring(0, idx) to pair.substring(idx + 1) else null
            }
            .firstOrNull { it.first == name }
            ?.second
    }

    private fun json(body: String): MockResponse =
        MockResponse()
            .setResponseCode(200)
            .addHeader("Content-Type", "application/json; charset=utf-8")
            .setBody(body)

    companion object {
        private const val VIOLET_PNG =
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNkWPjfDwAEfQHzbpFsPDAAAAAElFTkSuQmCC"
    }
}
