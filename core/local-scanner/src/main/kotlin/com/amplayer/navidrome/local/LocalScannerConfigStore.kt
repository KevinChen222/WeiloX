package com.amplayer.navidrome.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

private val Context.localScannerPreferences by preferencesDataStore(
    name = "am_local_scanner_settings",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)

/** Shared by local folder scans. One transaction updates the complete set of rules. */
@Singleton
class LocalScannerConfigStore internal constructor(
    private val preferences: DataStore<Preferences>,
) {
    @Inject
    constructor(@ApplicationContext context: Context) : this(context.localScannerPreferences)

    val config: Flow<LocalScannerConfig> = preferences.data
        .map { it.readConfig() }
        .distinctUntilChanged()

    suspend fun update(transform: (LocalScannerConfig) -> LocalScannerConfig) {
        preferences.edit { prefs ->
            val next = transform(prefs.readConfig())
            if (next == Defaults) {
                prefs.remove(ConfigKey)
            } else {
                prefs[ConfigKey] = ConfigJson.encodeToString(LocalScannerConfig.serializer(), next)
            }
        }
    }

    suspend fun reset() {
        preferences.edit { it.remove(ConfigKey) }
    }

    private fun Preferences.readConfig(): LocalScannerConfig {
        val encoded = this[ConfigKey] ?: return Defaults
        return try {
            ConfigJson.decodeFromString(LocalScannerConfig.serializer(), encoded)
        } catch (_: SerializationException) {
            Defaults
        }
    }

    private companion object {
        val Defaults = LocalScannerConfig()
        val ConfigKey = stringPreferencesKey("config")
        val ConfigJson = Json { ignoreUnknownKeys = true }
    }
}
