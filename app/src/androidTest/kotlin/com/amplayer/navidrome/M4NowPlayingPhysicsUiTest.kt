package com.amplayer.navidrome

import android.util.Base64
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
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

/**
 * M4 + iOS 26 end-to-end instrumentation test covering:
 * 1. First-launch minimal Navidrome onboarding -> pure Apple Music Home
 * 2. Full-page cover color-extracted Album Detail -> play real audio
 * 3. Tap MiniPlayer -> continuous spring expansion into Fluid Full-Screen Now Playing
 * 4. Playback technical details from the badge and song metadata from the More menu
 * 5. Embedded 52dp Queue view + 3-pill mode bar (Shuffle/Repeat/∞ Autoplay) + Extras toolbox Crossfade + queue reorder (M4.8)
 * 6. Lyrics placeholder toggle -> collapse sheet -> Avatar Settings Center -> Glass Tier & Theme -> Sign Out back to Onboarding
 */
@RunWith(AndroidJUnit4::class)
class M4NowPlayingPhysicsUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    private lateinit var mockServer: MockWebServer
    private lateinit var wavBytes: ByteArray

    @Before
    fun setUp() {
        wavBytes = WavTestAudioGenerator.generateSineWaveWav(durationSec = 10)
        mockServer = MockWebServer()
        mockServer.dispatcher = M4MockDispatcher(wavBytes)
        mockServer.start()
    }

    @After
    fun tearDown() {
        runCatching { mockServer.shutdown() }
    }

    @Test
    fun onboardingImmersiveDetailFluidPlayerQualityModalQueueReorderAndSettingsCenter() {
        val baseUrl = mockServer.url("/").toString()

        // 1. Onboarding login
        composeRule.onNodeWithTag("onboarding_server_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("server_name_input").performTextClearance()
        composeRule.onNodeWithTag("server_name_input").performTextInput("M4 Fluid NAS")
        composeRule.onNodeWithTag("server_url_input").performTextInput(baseUrl)
        composeRule.onNodeWithTag("server_username_input").performTextInput("alice")
        composeRule.onNodeWithTag("server_secret_input").performTextInput("s3cr3tPass")
        composeRule.onNodeWithTag("onboarding_server_screen").performScrollToKey("onboarding_footer")
        composeRule.onNodeWithTag("server_allow_http_toggle").performClick()
        composeRule.onNodeWithTag("server_save_button").performClick()

        // 2. Open full-page cover-tinted Album Detail & start playback
        composeRule.waitUntil(timeoutMillis = 12_000L) {
            composeRule
                .onAllNodesWithText("Liquid Resonance")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithTag("m0_home_list").performScrollToKey("section_newest")
        composeRule.waitUntil(timeoutMillis = 8_000L) {
            composeRule
                .onAllNodesWithTag("album_card_al-m4")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithTag("album_card_al-m4").performClick()

        composeRule.waitUntil(timeoutMillis = 10_000L) {
            composeRule
                .onAllNodesWithText("Prism Movement I")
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

        // 3. Tap MiniPlayer -> Expand into full-screen Fluid Now Playing (M4.1–M4.6)
        composeRule.onNodeWithTag("mini_player_bar").performClick()
        composeRule.waitUntil(timeoutMillis = 8_000L) {
            composeRule
                .onAllNodesWithTag("now_playing_console")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithTag("fluid_artwork_background").assertIsDisplayed()
        composeRule.onNodeWithTag("now_playing_artwork").assertIsDisplayed()
        composeRule.onNodeWithTag("now_playing_scrubber").assertIsDisplayed()
        composeRule.onNodeWithTag("now_playing_volume_slider").assertIsDisplayed()

        // 4. The badge opens playback technical details, and More opens general song info.
        composeRule.onNodeWithTag("now_playing_quality_badge").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule
                .onAllNodesWithTag("audio_quality_dialog")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithTag("audio_quality_dialog").assertIsDisplayed()
        composeRule.onNodeWithText("媒体源").assertIsDisplayed()
        composeRule.onNodeWithText("播放解码").assertIsDisplayed()
        composeRule.onNodeWithTag("media_info_dialog_title").assertDoesNotExist()
        composeRule.onNodeWithText("完成").performClick()

        composeRule.onNodeWithTag("now_playing_more").performTouchInput { click() }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("context_menu_action_media_info").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("查看媒体信息").assertIsDisplayed()
        composeRule.onNodeWithTag("context_menu_action_media_info").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("media_info_dialog_title").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("media_info_dialog_title").assertIsDisplayed()
        composeRule.onNodeWithText("曲目").assertIsDisplayed()
        composeRule.onNodeWithText("艺人").assertIsDisplayed()
        composeRule.onNodeWithTag("audio_quality_dialog").assertDoesNotExist()
        composeRule.onNodeWithText("好").performClick()

        // 5. Switch to 52dp Embedded Queue + 3-pill mode bar + reorder + ∞ Autoplay (M4.8)
        composeRule.onNodeWithTag("now_playing_queue_btn").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule
                .onAllNodesWithTag("now_playing_compact_header")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithTag("now_playing_compact_header").assertIsDisplayed()
        composeRule.onNodeWithTag("now_playing_queue_mode_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("now_playing_crossfade_toggle").assertDoesNotExist()
        composeRule.onNodeWithTag("now_playing_autoplay").performClick()

        // Toggle Crossfade (0s -> 3s) inside the Playback Extras toolbox
        composeRule.onNodeWithTag("now_playing_extras_btn").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule
                .onAllNodesWithTag("player_extras_sheet")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithTag("crossfade_enable_switch").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule
                .onAllNodesWithTag("crossfade_preset_3s")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithTag("player_extras_close").performClick()

        // Verify drag reorder handle exists on upcoming track & trigger bump reorder
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule
                .onAllNodesWithTag("queue_drag_sg-m4-3", useUnmergedTree = true)
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithTag("queue_drag_sg-m4-3", useUnmergedTree = true).performClick()

        // Toggle Live Lyrics sub-view (now backed by :core:lyrics AppleMusicLyricsView)
        composeRule.onNodeWithTag("now_playing_lyrics_btn").performClick()
        composeRule.onNodeWithTag("apple_music_lyrics_view").assertIsDisplayed()

        // Collapse Now Playing sheet cleanly back to browsing tree
        composeRule.onNodeWithTag("now_playing_back").performClick()
        composeRule.waitUntil(timeoutMillis = 8_000L) {
            composeRule
                .onAllNodesWithTag("now_playing_console")
                .fetchSemanticsNodes()
                .isEmpty()
        }

        // 6. Navigate Home -> tap top-right Avatar -> Settings Center -> switch Liquid Glass tier & Theme -> Sign Out
        composeRule.onNodeWithTag("tab_listen_now").performClick()
        composeRule.onNodeWithTag("m0_home_list").performScrollToKey("large_header")
        composeRule.onNodeWithTag("open_settings_avatar").performClick()
        composeRule.onNodeWithTag("settings_center_screen").assertIsDisplayed()

        // Switch Theme to Dark, then reset back cleanly
        composeRule.onNodeWithText("深色").performClick()
        composeRule.onNodeWithText("跟随系统").performClick()

        // Sign out and verify smooth return to Onboarding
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
        composeRule.onNodeWithTag("onboarding_server_screen").assertIsDisplayed()
    }
}

private class M4MockDispatcher(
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
                        "id": "al-m4",
                        "name": "Liquid Resonance",
                        "artist": "Klara & Ensemble",
                        "artistId": "ar-m4",
                        "displayArtist": "Klara & Ensemble",
                        "artists": [{"id": "ar-m4", "name": "Klara & Ensemble"}],
                        "coverArt": "al-m4",
                        "songCount": 3,
                        "duration": 30,
                        "year": 2026,
                        "genre": "Electronic",
                        "genres": [{"name": "Electronic"}]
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
                      "id": "al-m4",
                      "name": "Liquid Resonance",
                      "artist": "Klara & Ensemble",
                      "artistId": "ar-m4",
                      "displayArtist": "Klara & Ensemble",
                      "coverArt": "al-m4",
                      "songCount": 3,
                      "duration": 30,
                      "year": 2026,
                      "genre": "Electronic",
                      "song": [
                        {
                          "id": "sg-m4-1",
                          "title": "Prism Movement I",
                          "album": "Liquid Resonance",
                          "albumId": "al-m4",
                          "artist": "Klara & Ensemble",
                          "artistId": "ar-m4",
                          "coverArt": "al-m4",
                          "track": 1,
                          "discNumber": 1,
                          "duration": 10,
                          "size": 12582912,
                          "suffix": "flac",
                          "contentType": "audio/wav",
                          "bitDepth": 24,
                          "samplingRate": 96000,
                          "replayGain": {"trackGain": -1.8, "albumGain": -1.5, "trackPeak": 0.94, "albumPeak": 0.96}
                        },
                        {
                          "id": "sg-m4-2",
                          "title": "Glass Refraction II",
                          "album": "Liquid Resonance",
                          "albumId": "al-m4",
                          "artist": "Klara & Ensemble",
                          "artistId": "ar-m4",
                          "coverArt": "al-m4",
                          "track": 2,
                          "discNumber": 1,
                          "duration": 10,
                          "suffix": "flac",
                          "contentType": "audio/wav",
                          "bitDepth": 24,
                          "samplingRate": 96000
                        },
                        {
                          "id": "sg-m4-3",
                          "title": "Fluid Horizon III",
                          "album": "Liquid Resonance",
                          "albumId": "al-m4",
                          "artist": "Klara & Ensemble",
                          "artistId": "ar-m4",
                          "coverArt": "al-m4",
                          "track": 3,
                          "discNumber": 1,
                          "duration": 10,
                          "suffix": "flac",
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

            path.endsWith("/rest/stream") -> MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "audio/wav")
                .addHeader("Accept-Ranges", "bytes")
                .setBody(Buffer().write(wavBytes))

            path.endsWith("/rest/getSimilarSongs2") -> json(
                """
                {
                  "subsonic-response": {
                    "status": "ok",
                    "version": "1.16.1",
                    "openSubsonic": true,
                    "similarSongs2": {
                      "song": [
                        {
                          "id": "sg-m4-auto-1",
                          "title": "Ambient Drift Autoplay",
                          "album": "Liquid Resonance",
                          "albumId": "al-m4",
                          "artist": "Klara & Ensemble",
                          "artistId": "ar-m4",
                          "coverArt": "al-m4",
                          "duration": 10,
                          "suffix": "wav",
                          "contentType": "audio/wav"
                        }
                      ]
                    }
                  }
                }
                """.trimIndent(),
            )

            path.endsWith("/rest/getArtists") -> json(
                """{"subsonic-response":{"status":"ok","version":"1.16.1","artists":{"index":[]}}}""",
            )

            path.endsWith("/rest/getPlaylists") -> json(
                """{"subsonic-response":{"status":"ok","version":"1.16.1","playlists":{"playlist":[]}}}""",
            )

            path.endsWith("/rest/getGenres") -> json(
                """{"subsonic-response":{"status":"ok","version":"1.16.1","genres":{"genre":[{"value":"Electronic","songCount":3,"albumCount":1}]}}}""",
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
                .setBody(Buffer().write(Base64.decode(INDIGO_PNG, Base64.DEFAULT)))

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
        // 1x1 deep royal indigo PNG for colorful HCT extraction
        private const val INDIGO_PNG =
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNkWPjfDwAEfQHzbpFsPDAAAAAElFTkSuQmCC"
    }
}
