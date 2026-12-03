package com.amplayer.navidrome

import android.util.Base64
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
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

/**
 * M6 Daily-Driver & Debug Motion Lab end-to-end instrumentation test covering:
 * 1. Opening Debug Motion Lab directly from Onboarding via Debug Perf HUD (`LAB`) + switching slow-mo & scenes
 * 2. Offline mode toggle, Downloads & Stream Cache Management (`DownloadsScreen`)
 * 3. Status Bar / ColorOS lyrics toggle, ColorOS keep-alive guide & Backup section in Settings Center
 * 4. Album offline download trigger -> Play -> Now Playing Extras Toolbox (Sleep Timer, Speed/Pitch, 5-Band EQ)
 */
@RunWith(AndroidJUnit4::class)
class M6DailyDriverUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    private lateinit var mockServer: MockWebServer
    private lateinit var wavBytes: ByteArray

    @Before
    fun setUp() {
        wavBytes = WavTestAudioGenerator.generateSineWaveWav(durationSec = 10)
        mockServer = MockWebServer()
        mockServer.dispatcher = M6MockDispatcher(wavBytes)
        mockServer.start()
    }

    @After
    fun tearDown() {
        runCatching { mockServer.shutdown() }
    }

    @Test
    fun motionLabOfflineDownloadsExtrasToolboxAndSettingsCompatEndToEnd() {
        val baseUrl = mockServer.url("/").toString()

        // 1. Open Debug Motion Lab without logging in -> test slow-mo & scenes -> close
        composeRule.onNodeWithTag("debug_perf_hud").performClick()
        composeRule.onNodeWithTag("debug_hud_lab_button").performClick()
        composeRule.onNodeWithTag("motion_lab_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("motion_lab_speed_25").performClick()
        composeRule.onNodeWithTag("motion_lab_scene_2").performScrollTo().performClick()
        composeRule.onNodeWithTag("motion_lab_parallax_scene").assertIsDisplayed()
        composeRule.onNodeWithTag("motion_lab_scene_4").performScrollTo().performClick()
        composeRule.onNodeWithTag("motion_lab_elastic_slider_scene").assertIsDisplayed()
        composeRule.onNodeWithTag("motion_lab_close").performClick()

        // 2. Login via Onboarding
        composeRule.onNodeWithTag("onboarding_server_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("server_name_input").performTextClearance()
        composeRule.onNodeWithTag("server_name_input").performTextInput("M6 Daily NAS")
        composeRule.onNodeWithTag("server_url_input").performTextInput(baseUrl)
        composeRule.onNodeWithTag("server_username_input").performTextInput("alice")
        composeRule.onNodeWithTag("server_secret_input").performTextInput("s3cr3tPass")
        composeRule.onNodeWithTag("onboarding_server_screen").performScrollToKey("onboarding_footer")
        composeRule.onNodeWithTag("server_allow_http_toggle").performClick()
        composeRule.onNodeWithTag("server_save_button").performClick()

        composeRule.waitUntil(timeoutMillis = 12_000L) {
            composeRule
                .onAllNodesWithText("Daily Driver Suite")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }

        // 3. Settings Center -> verify Offline, ColorOS, StatusBar Lyrics, Backup -> open Downloads screen
        composeRule.onNodeWithTag("open_settings_avatar").performClick()
        composeRule.onNodeWithTag("settings_center_list").performScrollToKey("settings_system_compat")
        composeRule.onNodeWithTag("settings_statusbar_lyrics_switch").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_statusbar_lyrics_switch").performClick()
        composeRule.onNodeWithTag("settings_statusbar_lyrics_switch").performClick()
        composeRule.onNodeWithTag("settings_coloros_keepalive").assertIsDisplayed()

        composeRule.onNodeWithTag("settings_center_list").performScrollToKey("settings_backup")
        composeRule.onNodeWithTag("settings_backup_export").assertIsDisplayed()

        composeRule.onNodeWithTag("settings_center_list").performScrollToKey("settings_offline")
        composeRule.onNodeWithTag("settings_open_downloads").performClick()
        composeRule.onNodeWithTag("downloads_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("downloads_offline_mode_switch").performClick()
        composeRule.onNodeWithTag("downloads_offline_mode_switch").performClick()
        composeRule.onNodeWithTag("downloads_list").performScrollToKey("stream_cache_card")
        composeRule.onNodeWithTag("cache_quota_2048").performScrollTo().performClick()
        composeRule.onNodeWithTag("clear_stream_cache_button").performClick()
        composeRule.onNodeWithTag("downloads_back").performClick()
        composeRule.waitUntil(timeoutMillis = 8_000L) {
            composeRule
                .onAllNodesWithTag("settings_done_button")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithTag("settings_done_button").performClick()
        composeRule.waitUntil(timeoutMillis = 8_000L) {
            composeRule
                .onAllNodesWithTag("settings_center_screen")
                .fetchSemanticsNodes()
                .isEmpty()
        }

        // 4. Open Album Detail -> Trigger offline download -> Play -> Open Now Playing Extras Toolbox
        composeRule.onNodeWithTag("m0_home_list").performScrollToKey("section_newest")
        composeRule.waitUntil(timeoutMillis = 8_000L) {
            composeRule
                .onAllNodesWithTag("album_card_al-m6")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithTag("album_card_al-m6").performClick()

        composeRule.waitUntil(timeoutMillis = 10_000L) {
            composeRule
                .onAllNodesWithText("Morning Commute")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithTag("album_download_button").performClick()
        composeRule.onNodeWithTag("album_play_button").performClick()

        composeRule.waitUntil(timeoutMillis = 12_000L) {
            composeRule
                .onAllNodesWithTag("mini_player_bar")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithTag("mini_player_bar").performClick()
        composeRule.waitUntil(timeoutMillis = 8_000L) {
            composeRule
                .onAllNodesWithTag("now_playing_extras_btn")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }

        // Open M6.6~M6.8 Player Extras Sheet
        composeRule.onNodeWithTag("now_playing_extras_btn").performClick()
        composeRule.onNodeWithTag("player_extras_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("sleep_timer_end_of_track").performScrollTo().performClick()
        composeRule.onNodeWithTag("sleep_timer_active_badge").assertIsDisplayed()
        composeRule.onNodeWithTag("sleep_timer_cancel").performScrollTo().performClick()

        composeRule.onNodeWithTag("speed_preset_125").performScrollTo().performClick()
        composeRule.onNodeWithTag("speed_preset_100").performScrollTo().performClick()

        composeRule.onNodeWithTag("eq_enable_switch").performScrollTo().performClick()
        composeRule.onNodeWithTag("eq_preset_BASS_BOOST").performScrollTo().performClick()
        composeRule.onNodeWithTag("eq_enable_switch").performScrollTo().performClick()
        composeRule.onNodeWithTag("player_extras_close").performClick()

        // Collapse & Sign Out cleanly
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

private class M6MockDispatcher(
    private val wavBytes: ByteArray,
) : Dispatcher() {

    override fun dispatch(request: RecordedRequest): MockResponse {
        val path = request.requestUrl?.encodedPath.orEmpty()
        return when {
            path.endsWith("/rest/getOpenSubsonicExtensions") -> json(
                """{"subsonic-response":{"status":"ok","version":"1.16.1","type":"navidrome","serverVersion":"0.64.2","openSubsonic":true,"openSubsonicExtensions":[{"name":"formPost","versions":[1]},{"name":"transcodeOffset","versions":[1]},{"name":"songLyrics","versions":[1,2]}]}}""",
            )

            path.endsWith("/rest/ping") -> json(
                """{"subsonic-response":{"status":"ok","version":"1.16.1","type":"navidrome","serverVersion":"0.64.2","openSubsonic":true}}""",
            )

            path.endsWith("/rest/getAlbumList2") -> {
                val offset = request.requestUrl?.queryParameter("offset")?.toIntOrNull() ?: 0
                val albums = if (offset == 0) {
                    """[{"id":"al-m6","name":"Daily Driver Suite","artist":"Studio Mono","artistId":"ar-m6","displayArtist":"Studio Mono","artists":[{"id":"ar-m6","name":"Studio Mono"}],"coverArt":"al-m6","songCount":1,"duration":10,"year":2026,"genre":"Electronic","genres":[{"name":"Electronic"}]}]"""
                } else {
                    "[]"
                }
                json("""{"subsonic-response":{"status":"ok","version":"1.16.1","openSubsonic":true,"albumList2":{"album":$albums}}}""")
            }

            path.endsWith("/rest/getAlbum") -> json(
                """{"subsonic-response":{"status":"ok","version":"1.16.1","openSubsonic":true,"album":{"id":"al-m6","name":"Daily Driver Suite","artist":"Studio Mono","artistId":"ar-m6","displayArtist":"Studio Mono","coverArt":"al-m6","songCount":1,"duration":10,"year":2026,"genre":"Electronic","song":[{"id":"sg-m6-1","title":"Morning Commute","album":"Daily Driver Suite","albumId":"al-m6","artist":"Studio Mono","artistId":"ar-m6","coverArt":"al-m6","track":1,"discNumber":1,"duration":10,"suffix":"wav","contentType":"audio/wav","bitDepth":16,"samplingRate":44100}]}}}""",
            )

            path.endsWith("/rest/stream") || path.endsWith("/rest/download") -> MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "audio/wav")
                .addHeader("Accept-Ranges", "bytes")
                .setBody(Buffer().write(wavBytes))

            path.endsWith("/rest/getArtists") -> json("""{"subsonic-response":{"status":"ok","version":"1.16.1","artists":{"index":[]}}}""")
            path.endsWith("/rest/getPlaylists") -> json("""{"subsonic-response":{"status":"ok","version":"1.16.1","playlists":{"playlist":[]}}}""")
            path.endsWith("/rest/getGenres") -> json("""{"subsonic-response":{"status":"ok","version":"1.16.1","genres":{"genre":[{"value":"Electronic","songCount":1,"albumCount":1}]}}}""")
            path.endsWith("/rest/getStarred2") -> json("""{"subsonic-response":{"status":"ok","version":"1.16.1","starred2":{}}}""")
            path.endsWith("/rest/getMusicFolders") -> json("""{"subsonic-response":{"status":"ok","version":"1.16.1","musicFolders":{"musicFolder":[{"id":"1","name":"Lossless"}]}}}""")
            path.endsWith("/rest/scrobble") -> json("""{"subsonic-response":{"status":"ok","version":"1.16.1","openSubsonic":true}}""")
            path.endsWith("/rest/getCoverArt") -> MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "image/png")
                .setBody(Buffer().write(Base64.decode(TEAL_PNG, Base64.DEFAULT)))

            else -> MockResponse().setResponseCode(404)
        }
    }

    private fun json(body: String): MockResponse =
        MockResponse()
            .setResponseCode(200)
            .addHeader("Content-Type", "application/json; charset=utf-8")
            .setBody(body)

    companion object {
        private const val TEAL_PNG =
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M/wHwAEBgIApD5fRAAAAABJRU5ErkJggg=="
    }
}
