package com.amplayer.navidrome

import android.util.Base64
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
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

@RunWith(AndroidJUnit4::class)
class M2PlaybackFlowUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    private lateinit var mockServer: MockWebServer
    private val streamRequests = AtomicInteger(0)
    private val starRequests = AtomicInteger(0)
    private val similarSongsRequests = AtomicInteger(0)
    private lateinit var wavBytes: ByteArray

    @Before
    fun setUp() {
        wavBytes = WavTestAudioGenerator.generateSineWaveWav(durationSec = 8)
        mockServer = MockWebServer()
        mockServer.dispatcher = M2NavidromeMockDispatcher(
            wavBytes = wavBytes,
            streamCounter = streamRequests,
            starCounter = starRequests,
            similarCounter = similarSongsRequests,
        )
        mockServer.start()
    }

    @After
    fun tearDown() {
        runCatching { mockServer.shutdown() }
    }

    @Test
    fun realAudioStreamDualTierQueueAutoplayFavoriteAndReconnectRestore() {
        val baseUrl = mockServer.url("/").toString()

        // 1. Connect via Onboarding screen
        composeRule.onNodeWithTag("onboarding_server_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("server_name_input").performTextClearance()
        composeRule.onNodeWithTag("server_name_input").performTextInput("M2 Playback NAS")
        composeRule.onNodeWithTag("server_url_input").performTextInput(baseUrl)
        composeRule.onNodeWithTag("server_username_input").performTextInput("alice")
        composeRule.onNodeWithTag("server_secret_input").performTextInput("s3cr3tPass")
        composeRule.onNodeWithTag("onboarding_server_screen").performScrollToKey("onboarding_footer")
        composeRule.onNodeWithTag("server_allow_http_toggle").performClick()
        composeRule.onNodeWithTag("server_save_button").performClick()

        // Wait for synced album card and open Album Detail
        composeRule.waitUntil(timeoutMillis = 12_000L) {
            composeRule
                .onAllNodesWithText("Acoustic Horizon")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithTag("m0_home_list").performScrollToKey("section_newest")
        composeRule.waitUntil(timeoutMillis = 8_000L) {
            composeRule
                .onAllNodesWithTag("album_card_al-m2")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithTag("album_card_al-m2").performClick()

        // Wait for Album Detail tracks from getAlbum
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            composeRule
                .onAllNodesWithText("Track Alpha")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }

        // 2. Start playing real WAV audio stream via ExoPlayer
        composeRule.onNodeWithTag("album_play_button").performClick()

        composeRule.waitUntil(timeoutMillis = 12_000L) {
            streamRequests.get() > 0 &&
                composeRule
                    .onAllNodesWithTag("mini_player_bar")
                    .fetchSemanticsNodes()
                    .isNotEmpty() &&
                composeRule
                    .onAllNodesWithContentDescription("暂停", useUnmergedTree = true)
                    .fetchSemanticsNodes()
                    .isNotEmpty()
        }
        assertTrue("Expected real /rest/stream audio request", streamRequests.get() > 0)

        // 3. Test dual-tier queue ordering via iOS 26 Context Menu:
        //    Play Later (Track Gamma) then Play Next (Track Beta) -> strictly [Track Beta, Track Gamma]
        composeRule.onNodeWithTag("album_detail_list").performScrollToKey("sg-3")
        composeRule.onNodeWithTag("track_menu_sg-3").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule
                .onAllNodesWithTag("context_menu_action_play_later")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithTag("context_menu_action_play_later").performClick()

        composeRule.onNodeWithTag("album_detail_list").performScrollToKey("sg-2")
        composeRule.onNodeWithTag("track_menu_sg-2").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule
                .onAllNodesWithTag("context_menu_action_play_next")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithTag("context_menu_action_play_next").performClick()

        // 4. Expand M4 Fluid Now Playing Sheet & verify playback progress advances
        composeRule.onNodeWithTag("mini_player_bar").performClick()
        composeRule.waitUntil(timeoutMillis = 8_000L) {
            composeRule
                .onAllNodesWithTag("now_playing_console")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithTag("now_playing_console").assertIsDisplayed()

        // Verify ExoPlayer playback position advances beyond 0:00
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            composeRule
                .onAllNodesWithText("0:00")
                .fetchSemanticsNodes()
                .isEmpty()
        }

        // Open embedded Queue view and assert priority positions [0: sg-2 (Track Beta), 1: sg-3 (Track Gamma)]
        composeRule.onNodeWithTag("now_playing_queue_btn").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule
                .onAllNodesWithTag("queue_priority_0_sg-2")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithTag("queue_priority_0_sg-2").assertIsDisplayed()
        composeRule.onNodeWithTag("queue_priority_1_sg-3").assertIsDisplayed()

        // Return to Controls view and advance through the two priority tracks
        composeRule.onNodeWithTag("now_playing_queue_btn").performClick()
        composeRule.onNodeWithTag("now_playing_next").performClick()
        composeRule.waitUntil(timeoutMillis = 8_000L) {
            composeRule
                .onAllNodesWithText("Track Beta")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithTag("now_playing_next").performClick()
        composeRule.waitUntil(timeoutMillis = 8_000L) {
            composeRule
                .onAllNodesWithText("Track Gamma")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }

        // 5. Open Queue view, enable Autoplay ∞ and verify getSimilarSongs2 appends Radio Echo 1
        composeRule.onNodeWithTag("now_playing_queue_btn").performClick()
        composeRule.onNodeWithTag("now_playing_autoplay").performClick()
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            similarSongsRequests.get() > 0
        }
        assertTrue("Expected getSimilarSongs2 call on Autoplay toggle", similarSongsRequests.get() > 0)

        composeRule.waitUntil(timeoutMillis = 8_000L) {
            composeRule
                .onAllNodesWithText("Radio Echo 1")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithText("Radio Echo 1").assertIsDisplayed()

        // 6. Toggle favorite star and verify /rest/star call
        composeRule.onNodeWithTag("now_playing_compact_favorite").performClick()
        composeRule.waitUntil(timeoutMillis = 8_000L) {
            starRequests.get() > 0
        }
        assertTrue("Expected /rest/star call on favorite toggle", starRequests.get() > 0)

        // Return to Controls, pause before recreate so state flushes cleanly to Room, and collapse sheet
        composeRule.onNodeWithTag("now_playing_queue_btn").performClick()
        composeRule.onNodeWithTag("now_playing_play_pause").performClick()
        composeRule.onNodeWithTag("now_playing_back").performClick()

        // 7. Recreate MainActivity (triggers onStop -> disconnect & onStart -> reconnect) and verify queue restored
        composeRule.activityRule.scenario.recreate()
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            composeRule
                .onAllNodesWithTag("mini_player_bar")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithTag("mini_player_bar").assertIsDisplayed()

        // 8. Cleanup via Settings Center sign-out
        composeRule.onNodeWithTag("tab_listen_now").performClick()
        composeRule.onNodeWithTag("m0_home_list").performScrollToKey("large_header")
        composeRule.onNodeWithTag("open_settings_avatar").performClick()
        composeRule.onNodeWithTag("settings_center_list").performScrollToKey("settings_sign_out")
        composeRule.onNodeWithTag("settings_logout_button").performClick()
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

private class M2NavidromeMockDispatcher(
    private val wavBytes: ByteArray,
    private val streamCounter: AtomicInteger,
    private val starCounter: AtomicInteger,
    private val similarCounter: AtomicInteger,
) : Dispatcher() {

    override fun dispatch(request: RecordedRequest): MockResponse {
        val path = request.requestUrl?.encodedPath.orEmpty()
        return when {
            path.endsWith("/rest/getOpenSubsonicExtensions") -> jsonResponse(
                """
                {
                  "subsonic-response": {
                    "status": "ok",
                    "version": "1.16.1",
                    "type": "navidrome",
                    "serverVersion": "0.55.0",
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

            path.endsWith("/rest/ping") -> jsonResponse(
                """
                {
                  "subsonic-response": {
                    "status": "ok",
                    "version": "1.16.1",
                    "type": "navidrome",
                    "serverVersion": "0.55.0",
                    "openSubsonic": true
                  }
                }
                """.trimIndent(),
            )

            path.endsWith("/rest/getAlbumList2") -> {
                val offset = extractParam(request, "offset")?.toIntOrNull() ?: 0
                val albumsJson = if (offset == 0) {
                    """
                    [
                      {
                        "id": "al-m2",
                        "name": "Acoustic Horizon",
                        "artist": "Studio Trio",
                        "artistId": "ar-m2",
                        "displayArtist": "Studio Trio",
                        "artists": [{"id": "ar-m2", "name": "Studio Trio"}],
                        "coverArt": "al-m2",
                        "songCount": 3,
                        "duration": 24,
                        "year": 2025,
                        "genre": "Jazz",
                        "genres": [{"name": "Jazz"}]
                      }
                    ]
                    """.trimIndent()
                } else {
                    "[]"
                }
                jsonResponse(
                    """
                    {
                      "subsonic-response": {
                        "status": "ok",
                        "version": "1.16.1",
                        "openSubsonic": true,
                        "albumList2": { "album": $albumsJson }
                      }
                    }
                    """.trimIndent(),
                )
            }

            path.endsWith("/rest/getAlbum") -> jsonResponse(
                """
                {
                  "subsonic-response": {
                    "status": "ok",
                    "version": "1.16.1",
                    "openSubsonic": true,
                    "album": {
                      "id": "al-m2",
                      "name": "Acoustic Horizon",
                      "artist": "Studio Trio",
                      "artistId": "ar-m2",
                      "displayArtist": "Studio Trio",
                      "coverArt": "al-m2",
                      "songCount": 3,
                      "duration": 24,
                      "year": 2025,
                      "genre": "Jazz",
                      "song": [
                        {
                          "id": "sg-1",
                          "title": "Track Alpha",
                          "album": "Acoustic Horizon",
                          "albumId": "al-m2",
                          "artist": "Studio Trio",
                          "artistId": "ar-m2",
                          "coverArt": "al-m2",
                          "track": 1,
                          "discNumber": 1,
                          "duration": 8,
                          "suffix": "wav",
                          "contentType": "audio/wav",
                          "bitDepth": 16,
                          "samplingRate": 16000,
                          "replayGain": {"trackGain": -2.5, "albumGain": -2.0, "trackPeak": 0.92, "albumPeak": 0.95}
                        },
                        {
                          "id": "sg-2",
                          "title": "Track Beta",
                          "album": "Acoustic Horizon",
                          "albumId": "al-m2",
                          "artist": "Studio Trio",
                          "artistId": "ar-m2",
                          "coverArt": "al-m2",
                          "track": 2,
                          "discNumber": 1,
                          "duration": 8,
                          "suffix": "wav",
                          "contentType": "audio/wav",
                          "bitDepth": 24,
                          "samplingRate": 96000
                        },
                        {
                          "id": "sg-3",
                          "title": "Track Gamma",
                          "album": "Acoustic Horizon",
                          "albumId": "al-m2",
                          "artist": "Studio Trio",
                          "artistId": "ar-m2",
                          "coverArt": "al-m2",
                          "track": 3,
                          "discNumber": 1,
                          "duration": 8,
                          "suffix": "wav",
                          "contentType": "audio/wav",
                          "bitDepth": 16,
                          "samplingRate": 44100
                        }
                      ]
                    }
                  }
                }
                """.trimIndent(),
            )

            path.endsWith("/rest/stream") -> {
                streamCounter.incrementAndGet()
                MockResponse()
                    .setResponseCode(200)
                    .addHeader("Content-Type", "audio/wav")
                    .addHeader("Accept-Ranges", "bytes")
                    .setBody(Buffer().write(wavBytes))
            }

            path.endsWith("/rest/getSimilarSongs2") -> {
                similarCounter.incrementAndGet()
                jsonResponse(
                    """
                    {
                      "subsonic-response": {
                        "status": "ok",
                        "version": "1.16.1",
                        "openSubsonic": true,
                        "similarSongs2": {
                          "song": [
                            {
                              "id": "sg-radio-1",
                              "title": "Radio Echo 1",
                              "album": "Endless Signals",
                              "albumId": "al-radio",
                              "artist": "Nocturne Ensemble",
                              "artistId": "ar-radio",
                              "coverArt": "al-m2",
                              "duration": 8,
                              "suffix": "wav",
                              "contentType": "audio/wav"
                            },
                            {
                              "id": "sg-radio-2",
                              "title": "Radio Echo 2",
                              "album": "Endless Signals",
                              "albumId": "al-radio",
                              "artist": "Nocturne Ensemble",
                              "artistId": "ar-radio",
                              "coverArt": "al-m2",
                              "duration": 8,
                              "suffix": "wav",
                              "contentType": "audio/wav"
                            }
                          ]
                        }
                      }
                    }
                    """.trimIndent(),
                )
            }

            path.endsWith("/rest/star") || path.endsWith("/rest/unstar") -> {
                starCounter.incrementAndGet()
                jsonResponse(
                    """
                    {
                      "subsonic-response": {
                        "status": "ok",
                        "version": "1.16.1",
                        "openSubsonic": true
                      }
                    }
                    """.trimIndent(),
                )
            }

            path.endsWith("/rest/getArtists") -> jsonResponse(
                """{"subsonic-response":{"status":"ok","version":"1.16.1","artists":{"index":[]}}}""",
            )

            path.endsWith("/rest/getPlaylists") -> jsonResponse(
                """{"subsonic-response":{"status":"ok","version":"1.16.1","playlists":{"playlist":[]}}}""",
            )

            path.endsWith("/rest/getGenres") -> jsonResponse(
                """{"subsonic-response":{"status":"ok","version":"1.16.1","genres":{"genre":[]}}}""",
            )

            path.endsWith("/rest/getStarred2") -> jsonResponse(
                """{"subsonic-response":{"status":"ok","version":"1.16.1","starred2":{}}}""",
            )

            path.endsWith("/rest/getMusicFolders") -> jsonResponse(
                """{"subsonic-response":{"status":"ok","version":"1.16.1","musicFolders":{"musicFolder":[{"id":"1","name":"Lossless"}]}}}""",
            )

            path.endsWith("/rest/getCoverArt") -> {
                val pngBytes = Base64.decode(CRIMSON_1X1_PNG, Base64.DEFAULT)
                MockResponse()
                    .setResponseCode(200)
                    .addHeader("Content-Type", "image/png")
                    .setBody(Buffer().write(pngBytes))
            }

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

    private fun jsonResponse(body: String): MockResponse =
        MockResponse()
            .setResponseCode(200)
            .addHeader("Content-Type", "application/json; charset=utf-8")
            .setBody(body)

    companion object {
        private const val CRIMSON_1X1_PNG =
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg=="
    }
}
