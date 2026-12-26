package com.amplayer.navidrome.data

import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import dagger.hilt.android.qualifiers.ApplicationContext
import java.net.URI
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Immutable preference snapshot for Apple Music-style animated album artwork.
 *
 * Defaults:
 * - [enabled] = `true` (zero cost on static albums; activates for local sidecars & native/plugin assets),
 * - [wifiOnly] = `true` (protects cellular data for remote video covers),
 * - [externalSourceEnabled] = `false` (strictly opt-in; zero hardcoded third-party endpoints or keys).
 */
@Immutable
data class AnimatedArtworkPrefsSnapshot(
    val enabled: Boolean = DEFAULT_ENABLED,
    val wifiOnly: Boolean = DEFAULT_WIFI_ONLY,
    val externalSourceEnabled: Boolean = DEFAULT_EXTERNAL_SOURCE_ENABLED,
    val externalEndpointUrl: String = DEFAULT_EXTERNAL_ENDPOINT_URL,
) {
    val sanitizedExternalEndpointUrl: String?
        get() = sanitizeExternalEndpointUrl(externalEndpointUrl)

    companion object {
        const val DEFAULT_ENABLED: Boolean = true
        const val DEFAULT_WIFI_ONLY: Boolean = true
        const val DEFAULT_EXTERNAL_SOURCE_ENABLED: Boolean = false
        const val DEFAULT_EXTERNAL_ENDPOINT_URL: String = ""
        const val MAX_ENDPOINT_URL_LENGTH: Int = 512

        /**
         * Validates a user-configured external metadata endpoint URL.
         * Accepts only `https://` or `http://` URLs with a non-blank host and NO embedded
         * userinfo (`user:pass@`), returning `null` for blank or unsafe inputs.
         */
        fun sanitizeExternalEndpointUrl(raw: String?): String? {
            val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() && it.length <= MAX_ENDPOINT_URL_LENGTH }
                ?: return null
            val uri = try {
                URI(trimmed)
            } catch (_: Exception) {
                return null
            }
            val scheme = uri.scheme?.lowercase() ?: return null
            if (scheme != "https" && scheme != "http") return null
            if (uri.host.isNullOrBlank()) return null
            if (!uri.rawUserInfo.isNullOrBlank()) return null
            return trimmed
        }
    }
}

/**
 * Isolated DataStore repository for animated album artwork preferences so `AppUiPreferences.kt`
 * stays strictly within its hygiene baseline.
 */
@Singleton
class AnimatedArtworkPreferencesRepository internal constructor(
    private val dataStore: DataStore<Preferences>,
) {
    @Inject
    constructor(@ApplicationContext context: Context) : this(
        dataStore = PreferenceDataStoreFactory.create { context.preferencesDataStoreFile(DATASTORE_FILE_NAME) },
    )

    private val warmScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    var latestSnapshot: AnimatedArtworkPrefsSnapshot = AnimatedArtworkPrefsSnapshot()
        private set

    val preferences: Flow<AnimatedArtworkPrefsSnapshot> = dataStore.data
        .catch { emit(androidx.datastore.preferences.core.emptyPreferences()) }
        .map { prefs ->
            AnimatedArtworkPrefsSnapshot(
                enabled = prefs[KEY_ENABLED] ?: AnimatedArtworkPrefsSnapshot.DEFAULT_ENABLED,
                wifiOnly = prefs[KEY_WIFI_ONLY] ?: AnimatedArtworkPrefsSnapshot.DEFAULT_WIFI_ONLY,
                externalSourceEnabled = prefs[KEY_EXTERNAL_ENABLED] ?: AnimatedArtworkPrefsSnapshot.DEFAULT_EXTERNAL_SOURCE_ENABLED,
                externalEndpointUrl = prefs[KEY_EXTERNAL_ENDPOINT_URL] ?: AnimatedArtworkPrefsSnapshot.DEFAULT_EXTERNAL_ENDPOINT_URL,
            ).also { latestSnapshot = it }
        }

    init { warmScope.launch { runSuspendCatching { preferences.first() } } }

    suspend fun currentSnapshot(): AnimatedArtworkPrefsSnapshot = preferences.first()

    suspend fun setEnabled(enabled: Boolean) {
        dataStore.edit { it[KEY_ENABLED] = enabled }; latestSnapshot = latestSnapshot.copy(enabled = enabled)
    }

    suspend fun setWifiOnly(wifiOnly: Boolean) {
        dataStore.edit { it[KEY_WIFI_ONLY] = wifiOnly }; latestSnapshot = latestSnapshot.copy(wifiOnly = wifiOnly)
    }

    suspend fun setExternalSourceEnabled(enabled: Boolean) {
        dataStore.edit { it[KEY_EXTERNAL_ENABLED] = enabled }; latestSnapshot = latestSnapshot.copy(externalSourceEnabled = enabled)
    }

    suspend fun setExternalEndpointUrl(rawUrl: String): Boolean {
        val trimmed = rawUrl.trim()
        val sanitized = if (trimmed.isEmpty()) "" else AnimatedArtworkPrefsSnapshot.sanitizeExternalEndpointUrl(trimmed) ?: return false
        dataStore.edit { it[KEY_EXTERNAL_ENDPOINT_URL] = sanitized }
        latestSnapshot = latestSnapshot.copy(externalEndpointUrl = sanitized)
        return true
    }

    suspend fun restoreFromBackup(
        enabled: Boolean?,
        wifiOnly: Boolean?,
        externalSourceEnabled: Boolean?,
    ) {
        if (enabled == null && wifiOnly == null && externalSourceEnabled == null) return
        dataStore.edit { prefs ->
            enabled?.let { prefs[KEY_ENABLED] = it }
            wifiOnly?.let { prefs[KEY_WIFI_ONLY] = it }
            externalSourceEnabled?.let { prefs[KEY_EXTERNAL_ENABLED] = it }
        }
        latestSnapshot = latestSnapshot.copy(
            enabled = enabled ?: latestSnapshot.enabled,
            wifiOnly = wifiOnly ?: latestSnapshot.wifiOnly,
            externalSourceEnabled = externalSourceEnabled ?: latestSnapshot.externalSourceEnabled,
        )
    }

    private companion object {
        const val DATASTORE_FILE_NAME = "animated_artwork_prefs"
        val KEY_ENABLED = booleanPreferencesKey("animated_artwork_enabled")
        val KEY_WIFI_ONLY = booleanPreferencesKey("animated_artwork_wifi_only")
        val KEY_EXTERNAL_ENABLED = booleanPreferencesKey("animated_artwork_external_enabled")
        val KEY_EXTERNAL_ENDPOINT_URL = stringPreferencesKey("animated_artwork_external_endpoint_url")
    }
}
