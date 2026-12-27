package com.amplayer.navidrome.core.playback.cache

import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.intPreferencesKey
import com.amplayer.navidrome.core.playback.PlaybackSettings

/**
 * DataStore preferences codec for the independent encrypted HLS segment cache quota (`0` = off,
 * default `512 MiB`).
 */
internal object EncryptedSegmentCacheSettingsCodec {
    val KEY_ENCRYPTED_SEGMENT_CACHE_QUOTA_MB = intPreferencesKey("encrypted_segment_cache_quota_mb")

    fun clampQuotaMb(limitMb: Int): Int = limitMb.coerceIn(
        PlaybackSettings.MIN_ENCRYPTED_SEGMENT_CACHE_QUOTA_MB,
        PlaybackSettings.MAX_ENCRYPTED_SEGMENT_CACHE_QUOTA_MB,
    )

    fun readQuotaMb(prefs: Preferences): Int = clampQuotaMb(
        prefs[KEY_ENCRYPTED_SEGMENT_CACHE_QUOTA_MB]
            ?: PlaybackSettings.DEFAULT_ENCRYPTED_SEGMENT_CACHE_QUOTA_MB,
    )

    fun writeQuotaMb(prefs: MutablePreferences, limitMb: Int) {
        prefs[KEY_ENCRYPTED_SEGMENT_CACHE_QUOTA_MB] = clampQuotaMb(limitMb)
    }
}
