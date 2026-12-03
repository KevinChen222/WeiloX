package com.amplayer.navidrome

import android.util.Base64
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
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
class M1NavidromeFlowUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    private lateinit var mockServer: MockWebServer
    private val coverArtRequests = AtomicInteger(0)

    @Before
    fun setUp() {
        mockServer = MockWebServer()
        mockServer.dispatcher = NavidromeMockDispatcher(coverArtRequests)
        mockServer.start()
    }

    @After
    fun tearDown() {
        runCatching { mockServer.shutdown() }
    }

    @Test
    fun loginSyncPagingOnlineSearchAndOfflineFtsFallbackEndToEnd() {
        val baseUrl = mockServer.url("/").toString()

        // 1. Fresh launch lands directly on minimal Apple Music Onboarding screen
        composeRule.onNodeWithTag("onboarding_server_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("server_name_input").performTextClearance()
        composeRule.onNodeWithTag("server_name_input").performTextInput("Mock Navidrome")
        composeRule.onNodeWithTag("server_url_input").performTextInput(baseUrl)
        composeRule.onNodeWithTag("server_username_input").performTextInput("alice")
        composeRule.onNodeWithTag("server_secret_input").performTextInput("s3cr3tPass")

        composeRule.onNodeWithTag("onboarding_server_screen").performScrollToKey("onboarding_footer")
        composeRule.onNodeWithTag("server_allow_http_toggle").performClick()
        composeRule.onNodeWithTag("server_save_button").performClick()

        // 2. Verify pure Apple Music Home ("主页") + Paging 3 Room SSOT album rendering
        composeRule.waitUntil(timeoutMillis = 12_000L) {
            composeRule
                .onAllNodesWithText("Midnight Echoes")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onAllNodesWithText("主页").onFirst().assertIsDisplayed()
        composeRule.onAllNodesWithText("Midnight Echoes").onFirst().assertIsDisplayed()

        // Verify Coil 3 three-tier cover fetcher hit getCoverArt
        composeRule.waitUntil(timeoutMillis = 8_000L) {
            coverArtRequests.get() > 0
        }
        assertTrue("Expected Coil 3 to fetch cover art via MockWebServer", coverArtRequests.get() > 0)

        // 3. Switch to Search Tab and verify bottom-docked glass pill + online search3
        composeRule.onNodeWithTag("tab_search").performClick()
        composeRule.onNodeWithTag("bottom_docked_search_pill").assertIsDisplayed()
        composeRule.onNodeWithTag("m1_search_input").performClick()
        composeRule.onNodeWithTag("m1_search_input").performTextInput("Midnight")
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            composeRule
                .onAllNodesWithText("在线 search3")
                .fetchSemanticsNodes()
                .isNotEmpty() &&
                composeRule
                    .onAllNodesWithText("Velvet Horizon")
                    .fetchSemanticsNodes()
                    .isNotEmpty()
        }
        composeRule.onNodeWithText("在线 search3").assertIsDisplayed()
        composeRule.onAllNodesWithText("Velvet Horizon").onFirst().assertIsDisplayed()

        // 4. Shut down MockWebServer to simulate offline mode and verify Room FTS4 fallback
        mockServer.shutdown()

        composeRule.onNodeWithTag("m1_search_clear").performClick()
        composeRule.onNodeWithTag("m1_search_input").performTextInput("夜曲")

        composeRule.waitUntil(timeoutMillis = 10_000L) {
            composeRule
                .onAllNodesWithText("离线 FTS4")
                .fetchSemanticsNodes()
                .isNotEmpty() &&
                composeRule
                    .onAllNodesWithText("夜曲集")
                    .fetchSemanticsNodes()
                    .isNotEmpty()
        }
        composeRule.onNodeWithText("离线 FTS4").assertIsDisplayed()
        composeRule.onAllNodesWithText("夜曲集").onFirst().assertIsDisplayed()

        // Clean up via Settings Center sign-out so subsequent tests observe a fresh baseline
        composeRule.onNodeWithTag("m1_search_clear").performClick()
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

private class NavidromeMockDispatcher(
    private val coverArtCounter: AtomicInteger,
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
                      {"name": "songLyrics", "versions": [1, 2]},
                      {"name": "apiKeyAuthentication", "versions": [1]}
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
                        "id": "al-1",
                        "name": "Midnight Echoes",
                        "artist": "Luna & Sol",
                        "artistId": "ar-1",
                        "displayArtist": "Luna & Sol",
                        "artists": [{"id": "ar-1", "name": "Luna"}, {"id": "ar-2", "name": "Sol"}],
                        "coverArt": "al-1",
                        "songCount": 10,
                        "duration": 2400,
                        "year": 2025,
                        "genre": "Electronic",
                        "genres": [{"name": "Electronic"}, {"name": "Ambient"}]
                      },
                      {
                        "id": "al-2",
                        "name": "夜曲集",
                        "artist": "林晓风",
                        "artistId": "ar-3",
                        "displayArtist": "林晓风",
                        "artists": [{"id": "ar-3", "name": "林晓风"}],
                        "coverArt": "al-2",
                        "songCount": 8,
                        "duration": 1920,
                        "year": 2024,
                        "genre": "Classical",
                        "genres": [{"name": "Classical"}]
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

            path.endsWith("/rest/getArtists") -> jsonResponse(
                """
                {
                  "subsonic-response": {
                    "status": "ok",
                    "version": "1.16.1",
                    "openSubsonic": true,
                    "artists": {
                      "index": [
                        {
                          "name": "L",
                          "artist": [
                            {"id": "ar-1", "name": "Luna", "albumCount": 3, "coverArt": "ar-1"},
                            {"id": "ar-3", "name": "林晓风", "albumCount": 2, "coverArt": "ar-3"}
                          ]
                        }
                      ]
                    }
                  }
                }
                """.trimIndent(),
            )

            path.endsWith("/rest/getPlaylists") -> jsonResponse(
                """
                {
                  "subsonic-response": {
                    "status": "ok",
                    "version": "1.16.1",
                    "openSubsonic": true,
                    "playlists": {
                      "playlist": [
                        {"id": "pl-1", "name": "Late Night Hi-Res", "songCount": 12, "duration": 3100, "coverArt": "pl-1"}
                      ]
                    }
                  }
                }
                """.trimIndent(),
            )

            path.endsWith("/rest/getGenres") -> jsonResponse(
                """
                {
                  "subsonic-response": {
                    "status": "ok",
                    "version": "1.16.1",
                    "openSubsonic": true,
                    "genres": {
                      "genre": [
                        {"value": "Electronic", "songCount": 24, "albumCount": 3},
                        {"value": "Classical", "songCount": 16, "albumCount": 2}
                      ]
                    }
                  }
                }
                """.trimIndent(),
            )

            path.endsWith("/rest/getStarred2") -> jsonResponse(
                """
                {
                  "subsonic-response": {
                    "status": "ok",
                    "version": "1.16.1",
                    "openSubsonic": true,
                    "starred2": {
                      "song": [
                        {
                          "id": "sg-1",
                          "title": "Velvet Horizon",
                          "album": "Midnight Echoes",
                          "albumId": "al-1",
                          "artist": "Luna & Sol",
                          "artistId": "ar-1",
                          "coverArt": "al-1",
                          "duration": 245,
                          "suffix": "flac",
                          "bitDepth": 24,
                          "samplingRate": 96000
                        }
                      ]
                    }
                  }
                }
                """.trimIndent(),
            )

            path.endsWith("/rest/getMusicFolders") -> jsonResponse(
                """
                {
                  "subsonic-response": {
                    "status": "ok",
                    "version": "1.16.1",
                    "openSubsonic": true,
                    "musicFolders": {
                      "musicFolder": [{"id": "1", "name": "Lossless Library"}]
                    }
                  }
                }
                """.trimIndent(),
            )

            path.endsWith("/rest/search3") -> jsonResponse(
                """
                {
                  "subsonic-response": {
                    "status": "ok",
                    "version": "1.16.1",
                    "openSubsonic": true,
                    "searchResult3": {
                      "artist": [{"id": "ar-1", "name": "Luna", "albumCount": 3}],
                      "album": [
                        {
                          "id": "al-1",
                          "name": "Midnight Echoes",
                          "artist": "Luna & Sol",
                          "artistId": "ar-1",
                          "coverArt": "al-1",
                          "songCount": 10,
                          "duration": 2400,
                          "year": 2025
                        }
                      ],
                      "song": [
                        {
                          "id": "sg-1",
                          "title": "Velvet Horizon",
                          "album": "Midnight Echoes",
                          "albumId": "al-1",
                          "artist": "Luna & Sol",
                          "artistId": "ar-1",
                          "coverArt": "al-1",
                          "duration": 245,
                          "suffix": "flac"
                        }
                      ]
                    }
                  }
                }
                """.trimIndent(),
            )

            path.endsWith("/rest/getCoverArt") -> {
                coverArtCounter.incrementAndGet()
                val pngBytes = Base64.decode(TINY_1X1_PNG_BASE64, Base64.DEFAULT)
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
        private const val TINY_1X1_PNG_BASE64 =
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg=="
    }
}
