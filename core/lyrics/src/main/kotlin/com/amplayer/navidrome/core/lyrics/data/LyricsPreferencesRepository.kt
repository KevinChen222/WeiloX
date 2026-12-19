package com.amplayer.navidrome.core.lyrics.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/**
 * User preferences governing optional external lyrics sources and lyrics viewport display toggles.
 */
data class LyricsPreferences(
    val enableLrcLib: Boolean = false,
    val enableAmllTtmlDb: Boolean = false,
    val showTranslation: Boolean = true,
    val showRomanization: Boolean = false,
    val inactiveLineBlurEnabled: Boolean = true,
    val keepScreenOn: Boolean = false,
)

/**
 * Persistent preferences repository for lyrics fetching and rendering options.
 */
interface LyricsPreferencesRepository {
    val preferences: Flow<LyricsPreferences>

    suspend fun currentPreferences(): LyricsPreferences

    suspend fun setEnableLrcLib(enabled: Boolean)

    suspend fun setEnableAmllTtmlDb(enabled: Boolean)

    suspend fun setShowTranslation(show: Boolean)

    suspend fun setShowRomanization(show: Boolean)

    suspend fun setInactiveLineBlurEnabled(enabled: Boolean)

    suspend fun setKeepScreenOn(enabled: Boolean)
}

internal class DataStoreLyricsPreferencesRepository(
    private val dataStore: DataStore<Preferences>,
) : LyricsPreferencesRepository {

    override val preferences: Flow<LyricsPreferences> = dataStore.data.map { prefs ->
        LyricsPreferences(
            enableLrcLib = prefs[KEY_ENABLE_LRCLIB] ?: false,
            enableAmllTtmlDb = prefs[KEY_ENABLE_AMLL_TTML_DB] ?: false,
            showTranslation = prefs[KEY_SHOW_TRANSLATION] ?: true,
            showRomanization = prefs[KEY_SHOW_ROMANIZATION] ?: false,
            inactiveLineBlurEnabled = prefs[KEY_INACTIVE_LINE_BLUR_ENABLED] ?: true,
            keepScreenOn = prefs[KEY_KEEP_SCREEN_ON] ?: false,
        )
    }

    override suspend fun currentPreferences(): LyricsPreferences = preferences.first()

    override suspend fun setEnableLrcLib(enabled: Boolean) {
        dataStore.edit { it[KEY_ENABLE_LRCLIB] = enabled }
    }

    override suspend fun setEnableAmllTtmlDb(enabled: Boolean) {
        dataStore.edit { it[KEY_ENABLE_AMLL_TTML_DB] = enabled }
    }

    override suspend fun setShowTranslation(show: Boolean) {
        dataStore.edit { it[KEY_SHOW_TRANSLATION] = show }
    }

    override suspend fun setShowRomanization(show: Boolean) {
        dataStore.edit { it[KEY_SHOW_ROMANIZATION] = show }
    }

    override suspend fun setInactiveLineBlurEnabled(enabled: Boolean) {
        dataStore.edit { it[KEY_INACTIVE_LINE_BLUR_ENABLED] = enabled }
    }

    override suspend fun setKeepScreenOn(enabled: Boolean) {
        dataStore.edit { it[KEY_KEEP_SCREEN_ON] = enabled }
    }

    private companion object {
        val KEY_ENABLE_LRCLIB = booleanPreferencesKey("lyrics_enable_lrclib")
        val KEY_ENABLE_AMLL_TTML_DB = booleanPreferencesKey("lyrics_enable_amll_ttml_db")
        val KEY_SHOW_TRANSLATION = booleanPreferencesKey("lyrics_show_translation")
        val KEY_SHOW_ROMANIZATION = booleanPreferencesKey("lyrics_show_romanization")
        val KEY_INACTIVE_LINE_BLUR_ENABLED = booleanPreferencesKey("lyrics_inactive_line_blur_enabled")
        val KEY_KEEP_SCREEN_ON = booleanPreferencesKey("lyrics_keep_screen_on")
    }
}
