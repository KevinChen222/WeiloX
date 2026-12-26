package com.amplayer.navidrome.core.playback.sync

import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.amplayer.navidrome.core.playback.PlaybackSettings

/**
 * DataStore Preferences codec for global and per-source listening history sync privacy toggles.
 * Stores non-secret server/plugin identifiers opted out of scrobbling (all sources default ON).
 */
internal object ScrobbleSettingsCodec {
    val KEY_SCROBBLE_HISTORY_SYNC_ENABLED = booleanPreferencesKey("scrobble_history_sync_enabled")
    val KEY_DISABLED_SCROBBLE_SERVER_IDS = stringPreferencesKey("disabled_scrobble_server_ids_v1")

    const val MAX_TRACKED_SERVER_IDS: Int = 256

    fun readGlobalEnabled(prefs: Preferences): Boolean =
        prefs[KEY_SCROBBLE_HISTORY_SYNC_ENABLED] ?: PlaybackSettings.DEFAULT_SCROBBLE_HISTORY_SYNC_ENABLED

    fun readDisabledServerIds(prefs: Preferences): Set<String> =
        decodeServerIds(prefs[KEY_DISABLED_SCROBBLE_SERVER_IDS])

    fun writeAll(prefs: MutablePreferences, settings: PlaybackSettings) {
        prefs[KEY_SCROBBLE_HISTORY_SYNC_ENABLED] = settings.scrobbleHistorySyncEnabled
        val sanitized = sanitizeServerIds(settings.disabledScrobbleServerIds)
        if (sanitized.isEmpty()) {
            prefs.remove(KEY_DISABLED_SCROBBLE_SERVER_IDS)
        } else {
            prefs[KEY_DISABLED_SCROBBLE_SERVER_IDS] = encodeServerIds(sanitized)
        }
    }

    fun sanitizeServerIds(raw: Iterable<String>): Set<String> = raw
        .asSequence()
        .map { it.replace('\n', ' ').replace('\r', ' ').trim() }
        .filter { it.isNotEmpty() && it.length <= 128 }
        .distinct()
        .take(MAX_TRACKED_SERVER_IDS)
        .toCollection(LinkedHashSet())

    fun encodeServerIds(ids: Set<String>): String =
        sanitizeServerIds(ids).sorted().joinToString("\n")

    fun decodeServerIds(raw: String?): Set<String> {
        if (raw.isNullOrBlank()) return emptySet()
        return sanitizeServerIds(raw.lineSequence().asIterable())
    }
}
