package com.amplayer.navidrome.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AppUiPreferencesBottomBarBlurTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun `snapshot defaults expose unified glass tier and unset custom font`() {
        val snapshot = AppUiPrefsSnapshot()
        assertEquals(AppUiPrefsSnapshot.DEFAULT_THEME_MODE_NAME, snapshot.themeModeName)
        assertEquals(AppUiPrefsSnapshot.DEFAULT_GLASS_TIER_NAME, snapshot.glassTierName)
        assertEquals("ULTRA_LIQUID_GLASS", snapshot.glassTierName)
        assertEquals(1.0f, snapshot.glassBlurStrength, 1e-5f)
        assertEquals(AppUiPrefsSnapshot.DEFAULT_GLASS_BLUR_STRENGTH, snapshot.glassBlurStrength, 1e-5f)
        assertNull(snapshot.customFontPath)
        assertNull(snapshot.customFontName)
    }

    @Test
    fun `glass tier persists supported styles and normalizes legacy or unknown names safely`() = runBlocking {
        val file = File(folder.root, "glass_tier_round_trip.preferences_pb")
        withDataStore(file) { store ->
            val repo = AppUiPreferencesRepository(dataStore = store, context = null)
            assertEquals("ULTRA_LIQUID_GLASS", repo.preferences.first().glassTierName)

            repo.setGlassTierName("BALANCED_HAZE")
            assertEquals("BALANCED_HAZE", repo.preferences.first().glassTierName)

            repo.setGlassTierName("ULTRA_LIQUID_GLASS")
            assertEquals("ULTRA_LIQUID_GLASS", repo.preferences.first().glassTierName)

            repo.setGlassTierName("FEATHER_STATIC")
            assertEquals("BALANCED_HAZE", repo.preferences.first().glassTierName)

            repo.setGlassTierName("LEGACY_FROSTED")
            assertEquals("ULTRA_LIQUID_GLASS", repo.preferences.first().glassTierName)
        }

        // Re-open DataStore to verify the normalized value survived on disk.
        withDataStore(file) { store ->
            val repo = AppUiPreferencesRepository(dataStore = store, context = null)
            assertEquals("ULTRA_LIQUID_GLASS", repo.preferences.first().glassTierName)
        }
    }

    @Test
    fun `glass blur strength defaults persists within range and clamps unsafe values`() = runBlocking {
        val glassBlurKey = floatPreferencesKey("glass_blur_strength")
        val file = File(folder.root, "glass_blur_strength.preferences_pb")
        withDataStore(file) { store ->
            val repo = AppUiPreferencesRepository(dataStore = store, context = null)
            assertEquals(AppUiPrefsSnapshot.DEFAULT_GLASS_BLUR_STRENGTH, repo.preferences.first().glassBlurStrength, 1e-5f)

            repo.setGlassBlurStrength(0f)
            assertEquals(0f, repo.preferences.first().glassBlurStrength, 1e-5f)

            repo.setGlassBlurStrength(1.5f)
            assertEquals(1.5f, repo.preferences.first().glassBlurStrength, 1e-5f)

            repo.setGlassBlurStrength(2f)
            assertEquals(2f, repo.preferences.first().glassBlurStrength, 1e-5f)

            repo.setGlassBlurStrength(5f)
            assertEquals(AppUiPrefsSnapshot.MAX_GLASS_BLUR_STRENGTH, repo.preferences.first().glassBlurStrength, 1e-5f)

            repo.setGlassBlurStrength(-1f)
            assertEquals(AppUiPrefsSnapshot.MIN_GLASS_BLUR_STRENGTH, repo.preferences.first().glassBlurStrength, 1e-5f)

            repo.setGlassBlurStrength(Float.NaN)
            assertEquals(AppUiPrefsSnapshot.DEFAULT_GLASS_BLUR_STRENGTH, repo.preferences.first().glassBlurStrength, 1e-5f)

            repo.setGlassBlurStrength(Float.POSITIVE_INFINITY)
            assertEquals(AppUiPrefsSnapshot.DEFAULT_GLASS_BLUR_STRENGTH, repo.preferences.first().glassBlurStrength, 1e-5f)
        }

        // Raw out-of-range values written outside the repository are sanitized on read.
        val rawFile = File(folder.root, "glass_blur_strength_raw.preferences_pb")
        withDataStore(rawFile) { store ->
            store.edit { prefs -> prefs[glassBlurKey] = 9f }
        }
        withDataStore(rawFile) { store ->
            val repo = AppUiPreferencesRepository(dataStore = store, context = null)
            assertEquals(
                AppUiPrefsSnapshot.MAX_GLASS_BLUR_STRENGTH,
                repo.preferences.first().glassBlurStrength,
                1e-5f,
            )
        }
    }

    @Test
    fun `legacy bottom_bar_blur_radius_dp key is silently ignored when reading and updating preferences`() = runBlocking {
        val file = File(folder.root, "legacy_blur_prefs.preferences_pb")
        val legacyBlurKey = floatPreferencesKey("bottom_bar_blur_radius_dp")
        val legacyGlassTierKey = stringPreferencesKey("glass_tier")
        val themeKey = stringPreferencesKey("theme_mode")
        val fontPathKey = stringPreferencesKey("custom_font_path")
        val fontNameKey = stringPreferencesKey("custom_font_name")
        val imageCacheLimitKey = intPreferencesKey("image_cache_limit_mb")

        withDataStore(file) { store ->
            store.edit { prefs ->
                prefs[legacyBlurKey] = 18f
                prefs[legacyGlassTierKey] = "LEGACY_FROSTED"
                prefs[themeKey] = "DARK"
                prefs[fontPathKey] = "/data/user/0/app/files/custom_fonts/inter.ttf"
                prefs[fontNameKey] = "Inter"
                prefs[imageCacheLimitKey] = 512
            }
        }

        withDataStore(file) { store ->
            val repo = AppUiPreferencesRepository(dataStore = store, context = null)
            val snapshot = repo.preferences.first()
            assertEquals("DARK", snapshot.themeModeName)
            assertEquals(AppUiPrefsSnapshot.DEFAULT_GLASS_TIER_NAME, snapshot.glassTierName)
            assertEquals("/data/user/0/app/files/custom_fonts/inter.ttf", snapshot.customFontPath)
            assertEquals("Inter", snapshot.customFontName)
            assertEquals(512, snapshot.imageCacheLimitMb)

            repo.setThemeModeName("OLED_BLACK")
            assertEquals("OLED_BLACK", repo.preferences.first().themeModeName)
        }
    }

    @Test
    fun `legacy boundary and non-finite bottom_bar_blur_radius_dp values never throw`() = runBlocking {
        val legacyBlurKey = floatPreferencesKey("bottom_bar_blur_radius_dp")
        val legacyValues = listOf(0f, 32f, -12f, Float.NaN, Float.POSITIVE_INFINITY)

        legacyValues.forEachIndexed { index, legacyValue ->
            val file = File(folder.root, "legacy_blur_edge_$index.preferences_pb")
            withDataStore(file) { store ->
                store.edit { prefs ->
                    prefs[legacyBlurKey] = legacyValue
                }
            }
            withDataStore(file) { store ->
                val repo = AppUiPreferencesRepository(dataStore = store, context = null)
                val snapshot = repo.preferences.first()
                assertEquals(AppUiPrefsSnapshot.DEFAULT_THEME_MODE_NAME, snapshot.themeModeName)
                assertEquals(AppUiPrefsSnapshot.DEFAULT_GLASS_TIER_NAME, snapshot.glassTierName)
            }
        }
    }

    @Test
    fun `snapshot stores custom font path and display name`() {
        val snapshot = AppUiPrefsSnapshot(
            customFontPath = "/data/user/0/app/files/custom_fonts/inter.ttf",
            customFontName = "Inter",
        )
        assertEquals("/data/user/0/app/files/custom_fonts/inter.ttf", snapshot.customFontPath)
        assertEquals("Inter", snapshot.customFontName)
    }

    @Test
    fun `nowPlayingBadgeMode defaults to QUALITY_LABEL persists round-trip and falls back safely`() = runBlocking {
        assertEquals(NowPlayingBadgeMode.QUALITY_LABEL, AppUiPrefsSnapshot().nowPlayingBadgeMode)
        assertEquals(NowPlayingBadgeMode.QUALITY_LABEL, NowPlayingBadgeMode.fromNameOrDefault(null))
        assertEquals(NowPlayingBadgeMode.QUALITY_LABEL, NowPlayingBadgeMode.fromNameOrDefault("INVALID_MODE"))
        assertEquals(NowPlayingBadgeMode.CODEC_FORMAT, NowPlayingBadgeMode.fromNameOrDefault("codec_format"))

        val file = File(folder.root, "now_playing_badge_mode.preferences_pb")
        withDataStore(file) { store ->
            val repo = AppUiPreferencesRepository(dataStore = store, context = null)
            assertEquals(NowPlayingBadgeMode.QUALITY_LABEL, repo.preferences.first().nowPlayingBadgeMode)
            repo.setNowPlayingBadgeMode(NowPlayingBadgeMode.CODEC_FORMAT)
            assertEquals(NowPlayingBadgeMode.CODEC_FORMAT, repo.preferences.first().nowPlayingBadgeMode)
        }

        // Re-open DataStore to verify disk persistence
        withDataStore(file) { store ->
            val repo = AppUiPreferencesRepository(dataStore = store, context = null)
            assertEquals(NowPlayingBadgeMode.CODEC_FORMAT, repo.preferences.first().nowPlayingBadgeMode)
            repo.setNowPlayingBadgeMode(NowPlayingBadgeMode.QUALITY_LABEL)
            assertEquals(NowPlayingBadgeMode.QUALITY_LABEL, repo.preferences.first().nowPlayingBadgeMode)
        }
    }

    @Test
    fun `track swipe actions default to PLAY_NEXT and PLAY_LATER, persist round-trip, and fall back safely`() = runBlocking {
        val defaults = AppUiPrefsSnapshot()
        assertEquals(TrackSwipeAction.PLAY_NEXT, defaults.swipeRightAction)
        assertEquals(TrackSwipeAction.PLAY_LATER, defaults.swipeLeftAction)

        assertEquals(TrackSwipeAction.TOGGLE_FAVORITE, TrackSwipeAction.fromWireKey("toggle_favorite", TrackSwipeAction.DefaultRight))
        assertEquals(TrackSwipeAction.ADD_TO_PLAYLIST, TrackSwipeAction.fromWireKey("ADD_TO_PLAYLIST", TrackSwipeAction.DefaultLeft))
        assertEquals(TrackSwipeAction.PLAY_NEXT, TrackSwipeAction.fromWireKey("bogus_action", TrackSwipeAction.DefaultRight))
        assertEquals(TrackSwipeAction.PLAY_LATER, TrackSwipeAction.fromWireKey(null, TrackSwipeAction.DefaultLeft))
        assertNull(TrackSwipeAction.fromWireKeyOrNull("unknown_swipe_action"))

        val file = File(folder.root, "track_swipe_actions.preferences_pb")
        withDataStore(file) { store ->
            val repo = AppUiPreferencesRepository(dataStore = store, context = null)
            assertEquals(TrackSwipeAction.PLAY_NEXT, repo.preferences.first().swipeRightAction)
            assertEquals(TrackSwipeAction.PLAY_LATER, repo.preferences.first().swipeLeftAction)

            repo.setSwipeRightAction(TrackSwipeAction.TOGGLE_FAVORITE)
            repo.setSwipeLeftAction(TrackSwipeAction.DOWNLOAD_OFFLINE)
            val updated = repo.preferences.first()
            assertEquals(TrackSwipeAction.TOGGLE_FAVORITE, updated.swipeRightAction)
            assertEquals(TrackSwipeAction.DOWNLOAD_OFFLINE, updated.swipeLeftAction)
        }

        // Re-open DataStore to verify disk persistence
        withDataStore(file) { store ->
            val repo = AppUiPreferencesRepository(dataStore = store, context = null)
            val reopened = repo.preferences.first()
            assertEquals(TrackSwipeAction.TOGGLE_FAVORITE, reopened.swipeRightAction)
            assertEquals(TrackSwipeAction.DOWNLOAD_OFFLINE, reopened.swipeLeftAction)

            repo.setSwipeRightAction(TrackSwipeAction.NONE)
            assertEquals(TrackSwipeAction.NONE, repo.preferences.first().swipeRightAction)
        }
    }

    private suspend fun withDataStore(file: File, block: suspend (DataStore<Preferences>) -> Unit) {
        val job = Job()
        try {
            val store = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + job)) { file }
            block(store)
        } finally {
            job.cancelAndJoin()
        }
    }
}
