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
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class M3AppleMusicBrowseUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    private lateinit var mockServer: MockWebServer
    private lateinit var wavBytes: ByteArray

    @Before
    fun setUp() {
        wavBytes = WavTestAudioGenerator.generateSineWaveWav(durationSec = 6)
        mockServer = MockWebServer()
        mockServer.dispatcher = M3NavidromeMockDispatcher(wavBytes)
        mockServer.start()
    }

    @After
    fun tearDown() {
        runCatching { mockServer.shutdown() }
    }

    @Test
    fun fullAppleMusicBrowseTabsOledThemeAzIndexEqualizerAndContextMenu() {
        val baseUrl = mockServer.url("/").toString()

        // 1. Connect MockWebServer Navidrome from Onboarding
        composeRule.onNodeWithTag("onboarding_server_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("server_name_input").performTextClearance()
        composeRule.onNodeWithTag("server_name_input").performTextInput("M3 Apple Music NAS")
        composeRule.onNodeWithTag("server_url_input").performTextInput(baseUrl)
        composeRule.onNodeWithTag("server_username_input").performTextInput("alice")
        composeRule.onNodeWithTag("server_secret_input").performTextInput("s3cr3tPass")
        composeRule.onNodeWithTag("onboarding_server_screen").performScrollToKey("onboarding_footer")
        composeRule.onNodeWithTag("server_allow_http_toggle").performClick()
        composeRule.onNodeWithTag("server_save_button").performClick()

        // Verify Listen Now Hero Carousel
        composeRule.waitUntil(timeoutMillis = 12_000L) {
            composeRule
                .onAllNodesWithTag("listen_now_hero_carousel")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithTag("listen_now_hero_carousel").assertIsDisplayed()

        // 2. Open Settings Center via top-right avatar & switch to OLED Black theme
        composeRule.onNodeWithTag("open_settings_avatar").performClick()
        composeRule.onNodeWithTag("settings_center_screen").assertIsDisplayed()
        composeRule.onNodeWithText("OLED 黑").performClick()
        composeRule.onAllNodesWithText("OLED", substring = true).onFirst().assertIsDisplayed()
        composeRule.onNodeWithTag("settings_done_button").performClick()

        // 3. Switch to Library Tab -> edit mode toggle -> All Artists sub-page + A-Z fast index
        composeRule.onNodeWithTag("tab_library").performClick()
        composeRule.onNodeWithTag("library_root_screen").assertIsDisplayed()

        composeRule.onNodeWithTag("library_edit_toggle").performClick()
        composeRule.onNodeWithText("完成").assertIsDisplayed()
        composeRule.onNodeWithTag("library_edit_toggle").performClick()

        composeRule.onNodeWithTag("library_cat_artists").performClick()
        composeRule.waitUntil(timeoutMillis = 8_000L) {
            composeRule
                .onAllNodesWithTag("az_index_bar")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithTag("az_index_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("az_index_bar").performClick()

        // Open Artist Detail & verify immersive color-extracted artist page
        composeRule.waitUntil(timeoutMillis = 8_000L) {
            composeRule
                .onAllNodesWithTag("artist_row_ar-luna")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithTag("artist_row_ar-luna").performClick()
        composeRule.onNodeWithTag("artist_detail_screen").assertIsDisplayed()

        // 4. Switch to Listen Now -> Open multi-disc collaborative Album Detail
        composeRule.onNodeWithTag("tab_listen_now").performClick()
        composeRule.onNodeWithTag("m0_home_list").performScrollToKey("section_newest")
        composeRule.waitUntil(timeoutMillis = 8_000L) {
            composeRule
                .onAllNodesWithTag("album_card_al-disc")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithTag("album_card_al-disc").performClick()

        // Verify multi-disc grouping (Disc 1 / Disc 2)
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            composeRule
                .onAllNodesWithTag("disc_header_1")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithTag("disc_header_1").assertIsDisplayed()
        composeRule.onNodeWithTag("album_detail_list").performScrollToKey("disc_header_2")
        composeRule.onNodeWithTag("disc_header_2").assertIsDisplayed()

        // Play album & verify live animated 3-bar equalizer appears on active track
        composeRule.onNodeWithTag("album_detail_list").performScrollToKey("album_hero")
        composeRule.onNodeWithTag("album_play_button").performClick()
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            composeRule
                .onAllNodesWithTag("now_playing_equalizer")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithTag("now_playing_equalizer").assertIsDisplayed()

        // Trigger iOS 26 Context Menu via ••• and click quick pill "下一首"
        composeRule.onNodeWithTag("album_detail_list").performScrollToKey("sg-d2")
        composeRule.onNodeWithTag("track_menu_sg-d2").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule
                .onAllNodesWithTag("am_context_menu_sheet")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithTag("am_context_menu_quick_row").assertIsDisplayed()
        composeRule.onNodeWithTag("context_menu_action_play_next").performClick()

        // Verify clicking multi-artist name pops up collaborative Artist Picker
        composeRule.onNodeWithTag("album_detail_list").performScrollToKey("album_hero")
        composeRule.onNodeWithTag("album_detail_artist").performClick()
        composeRule.onNodeWithTag("artist_picker_dialog_title").assertIsDisplayed()
        composeRule.onNodeWithText("取消").performClick()

        // 5. Switch to Search Tab -> Verify saturated Genre Browse Grid -> Enter query in bottom-docked pill -> Filter pills
        composeRule.onNodeWithTag("tab_search").performClick()
        composeRule.onNodeWithTag("search_screen").assertIsDisplayed()
        composeRule.waitUntil(timeoutMillis = 8_000L) {
            composeRule
                .onAllNodesWithTag("genre_card_Electronic")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithTag("genre_card_Electronic").assertIsDisplayed()

        composeRule.onNodeWithTag("m1_search_input").performClick()
        composeRule.onNodeWithTag("m1_search_input").performTextInput("Symphony")
        composeRule.waitUntil(timeoutMillis = 8_000L) {
            composeRule
                .onAllNodesWithTag("search_filter_albums")
                .fetchSemanticsNodes()
                .isNotEmpty() &&
                composeRule
                    .onAllNodesWithText("Dual Disc Symphony")
                    .fetchSemanticsNodes()
                    .isNotEmpty()
        }
        composeRule.onNodeWithTag("search_filter_albums").performClick()
        composeRule.onAllNodesWithText("Dual Disc Symphony").onFirst().assertIsDisplayed()
        composeRule.onNodeWithTag("m1_search_clear").performClick()

        // 6. Cleanup: reset theme to System and sign out via Settings Center
        composeRule.onNodeWithTag("tab_listen_now").performClick()
        composeRule.onNodeWithTag("m0_home_list").performScrollToKey("large_header")
        composeRule.onNodeWithTag("open_settings_avatar").performClick()
        composeRule.onNodeWithText("跟随系统").performClick()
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

private class M3NavidromeMockDispatcher(
    private val wavBytes: ByteArray,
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
                        "id": "al-disc",
                        "name": "Dual Disc Symphony",
                        "artist": "Luna & Sol",
                        "artistId": "ar-luna",
                        "displayArtist": "Luna & Sol",
                        "artists": [{"id": "ar-luna", "name": "Luna"}, {"id": "ar-sol", "name": "Sol"}],
                        "albumArtists": [{"id": "ar-luna", "name": "Luna"}, {"id": "ar-sol", "name": "Sol"}],
                        "coverArt": "al-disc",
                        "songCount": 2,
                        "duration": 12,
                        "year": 2025,
                        "genre": "Electronic",
                        "genres": [{"name": "Electronic"}]
                      },
                      {
                        "id": "al-dawn",
                        "name": "Acoustic Dawn",
                        "artist": "Aria",
                        "artistId": "ar-aria",
                        "displayArtist": "Aria",
                        "artists": [{"id": "ar-aria", "name": "Aria"}],
                        "coverArt": "al-dawn",
                        "songCount": 1,
                        "duration": 6,
                        "year": 2024,
                        "genre": "Jazz",
                        "genres": [{"name": "Jazz"}]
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
                      "id": "al-disc",
                      "name": "Dual Disc Symphony",
                      "artist": "Luna & Sol",
                      "artistId": "ar-luna",
                      "displayArtist": "Luna & Sol",
                      "artists": [{"id": "ar-luna", "name": "Luna"}, {"id": "ar-sol", "name": "Sol"}],
                      "albumArtists": [{"id": "ar-luna", "name": "Luna"}, {"id": "ar-sol", "name": "Sol"}],
                      "coverArt": "al-disc",
                      "songCount": 2,
                      "duration": 12,
                      "year": 2025,
                      "genre": "Electronic",
                      "song": [
                        {
                          "id": "sg-d1",
                          "title": "Overture (Disc 1)",
                          "album": "Dual Disc Symphony",
                          "albumId": "al-disc",
                          "artist": "Luna & Sol",
                          "artistId": "ar-luna",
                          "artists": [{"id": "ar-luna", "name": "Luna"}, {"id": "ar-sol", "name": "Sol"}],
                          "coverArt": "al-disc",
                          "track": 1,
                          "discNumber": 1,
                          "duration": 6,
                          "suffix": "wav",
                          "contentType": "audio/wav",
                          "bitDepth": 24,
                          "samplingRate": 96000
                        },
                        {
                          "id": "sg-d2",
                          "title": "Finale (Disc 2)",
                          "album": "Dual Disc Symphony",
                          "albumId": "al-disc",
                          "artist": "Luna & Sol",
                          "artistId": "ar-luna",
                          "artists": [{"id": "ar-luna", "name": "Luna"}, {"id": "ar-sol", "name": "Sol"}],
                          "coverArt": "al-disc",
                          "track": 1,
                          "discNumber": 2,
                          "duration": 6,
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

            path.endsWith("/rest/getArtists") -> json(
                """
                {
                  "subsonic-response": {
                    "status": "ok",
                    "version": "1.16.1",
                    "openSubsonic": true,
                    "artists": {
                      "index": [
                        {"name": "A", "artist": [{"id": "ar-aria", "name": "Aria", "albumCount": 1, "coverArt": "al-dawn"}]},
                        {"name": "L", "artist": [{"id": "ar-luna", "name": "Luna", "albumCount": 1, "coverArt": "al-disc"}]},
                        {"name": "S", "artist": [{"id": "ar-sol", "name": "Sol", "albumCount": 1, "coverArt": "al-disc"}]}
                      ]
                    }
                  }
                }
                """.trimIndent(),
            )

            path.endsWith("/rest/getArtist") -> json(
                """
                {
                  "subsonic-response": {
                    "status": "ok",
                    "version": "1.16.1",
                    "openSubsonic": true,
                    "artist": {
                      "id": "ar-luna",
                      "name": "Luna",
                      "albumCount": 1,
                      "coverArt": "al-disc",
                      "album": [
                        {"id": "al-disc", "name": "Dual Disc Symphony", "artist": "Luna & Sol", "artistId": "ar-luna", "coverArt": "al-disc", "songCount": 2, "duration": 12, "year": 2025}
                      ]
                    }
                  }
                }
                """.trimIndent(),
            )

            path.endsWith("/rest/getPlaylists") -> json(
                """{"subsonic-response":{"status":"ok","version":"1.16.1","playlists":{"playlist":[{"id":"pl-1","name":"Focus Mix","songCount":2,"duration":12,"coverArt":"al-disc"}]}}}""",
            )

            path.endsWith("/rest/getGenres") -> json(
                """{"subsonic-response":{"status":"ok","version":"1.16.1","genres":{"genre":[{"value":"Electronic","songCount":12,"albumCount":2},{"value":"Jazz","songCount":8,"albumCount":1}]}}}""",
            )

            path.endsWith("/rest/getStarred2") -> json(
                """{"subsonic-response":{"status":"ok","version":"1.16.1","starred2":{}}}""",
            )

            path.endsWith("/rest/getMusicFolders") -> json(
                """{"subsonic-response":{"status":"ok","version":"1.16.1","musicFolders":{"musicFolder":[{"id":"1","name":"Lossless"}]}}}""",
            )

            path.endsWith("/rest/search3") -> json(
                """
                {
                  "subsonic-response": {
                    "status": "ok",
                    "version": "1.16.1",
                    "openSubsonic": true,
                    "searchResult3": {
                      "album": [
                        {"id": "al-disc", "name": "Dual Disc Symphony", "artist": "Luna & Sol", "artistId": "ar-luna", "coverArt": "al-disc", "songCount": 2, "duration": 12, "year": 2025}
                      ]
                    }
                  }
                }
                """.trimIndent(),
            )

            path.endsWith("/rest/stream") -> MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "audio/wav")
                .addHeader("Accept-Ranges", "bytes")
                .setBody(Buffer().write(wavBytes))

            path.endsWith("/rest/getCoverArt") -> MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "image/png")
                .setBody(Buffer().write(Base64.decode(CRIMSON_PNG, Base64.DEFAULT)))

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
        private const val CRIMSON_PNG =
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg=="
    }
}
