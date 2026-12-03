package com.amplayer.navidrome.core.playback

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.amplayer.navidrome.core.model.AudioFormat
import com.amplayer.navidrome.core.model.ReplayGainMode
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.playback.dsp.PlaybackSpeedConfig
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import java.io.IOException

internal class DataStorePlaybackSettingsRepository(
    private val dataStore: DataStore<Preferences>,
) : PlaybackSettingsRepository {

    override val settings: Flow<PlaybackSettings> = dataStore.data
        .catch { cause ->
            if (cause is IOException) {
                emit(emptyPreferences())
            } else {
                throw cause
            }
        }
        .map { prefs -> prefs.toPlaybackSettings() }

    override suspend fun updateWifiProfile(profile: TranscodeProfile) {
        dataStore.edit { prefs ->
            prefs[KEY_WIFI_FORMAT] = profile.format.name
            prefs[KEY_WIFI_BITRATE] = profile.maxBitRateKbps
            prefs[KEY_WIFI_ESTIMATE_LENGTH] = profile.estimateContentLength
        }
    }

    override suspend fun updateCellularProfile(profile: TranscodeProfile) {
        dataStore.edit { prefs ->
            prefs[KEY_CELLULAR_FORMAT] = profile.format.name
            prefs[KEY_CELLULAR_BITRATE] = profile.maxBitRateKbps
            prefs[KEY_CELLULAR_ESTIMATE_LENGTH] = profile.estimateContentLength
        }
    }

    override suspend fun updateReplayGainMode(mode: ReplayGainMode) {
        dataStore.edit { prefs -> prefs[KEY_REPLAY_GAIN_MODE] = mode.name }
    }

    override suspend fun updateReplayGainPreAmpDb(preAmpDb: Double) {
        val clamped = preAmpDb.coerceIn(
            PlaybackSettings.MIN_PRE_AMP_DB,
            PlaybackSettings.MAX_PRE_AMP_DB,
        )
        dataStore.edit { prefs -> prefs[KEY_REPLAY_GAIN_PRE_AMP_DB] = clamped }
    }

    override suspend fun updateCrossfadeDurationSec(seconds: Int) {
        val clamped = seconds.coerceIn(
            PlaybackSettings.MIN_CROSSFADE_DURATION_SEC,
            PlaybackSettings.MAX_CROSSFADE_DURATION_SEC,
        )
        dataStore.edit { prefs -> prefs[KEY_CROSSFADE_SEC] = clamped }
    }

    override suspend fun updateCacheSizeLimitMb(limitMb: Int) {
        val clamped = limitMb.coerceIn(
            PlaybackSettings.MIN_CACHE_SIZE_LIMIT_MB,
            PlaybackSettings.MAX_CACHE_SIZE_LIMIT_MB,
        )
        dataStore.edit { prefs -> prefs[KEY_CACHE_LIMIT_MB] = clamped }
    }

    override suspend fun updateOfflineMode(enabled: Boolean) {
        dataStore.edit { prefs -> prefs[KEY_OFFLINE_MODE] = enabled }
    }

    override suspend fun updateWifiOnlyDownloads(wifiOnly: Boolean) {
        dataStore.edit { prefs -> prefs[KEY_WIFI_ONLY_DOWNLOADS] = wifiOnly }
    }

    override suspend fun updateOfflineDownloadQuality(quality: OfflineDownloadQuality) {
        dataStore.edit { prefs -> prefs[KEY_OFFLINE_DOWNLOAD_QUALITY] = quality.name }
    }

    override suspend fun updatePlaybackSpeed(speed: Float) {
        val sanitized = PlaybackSpeedConfig.sanitizeSpeed(speed)
        dataStore.edit { prefs -> prefs[KEY_PLAYBACK_SPEED] = sanitized }
    }

    override suspend fun updateLockPitch(lockPitch: Boolean) {
        dataStore.edit { prefs -> prefs[KEY_LOCK_PITCH] = lockPitch }
    }

    override suspend fun updateStatusBarLyricsEnabled(enabled: Boolean) {
        dataStore.edit { prefs -> prefs[KEY_STATUS_BAR_LYRICS_ENABLED] = enabled }
    }

    override suspend fun setDirectBypass(enabled: Boolean) {
        dataStore.edit { prefs -> prefs[KEY_DIRECT_BYPASS] = enabled }
    }

    override suspend fun updateSettings(transform: (PlaybackSettings) -> PlaybackSettings) {
        dataStore.edit { prefs ->
            val updated = transform(prefs.toPlaybackSettings())
            prefs[KEY_WIFI_FORMAT] = updated.wifiProfile.format.name
            prefs[KEY_WIFI_BITRATE] = updated.wifiProfile.maxBitRateKbps
            prefs[KEY_WIFI_ESTIMATE_LENGTH] = updated.wifiProfile.estimateContentLength
            prefs[KEY_CELLULAR_FORMAT] = updated.cellularProfile.format.name
            prefs[KEY_CELLULAR_BITRATE] = updated.cellularProfile.maxBitRateKbps
            prefs[KEY_CELLULAR_ESTIMATE_LENGTH] = updated.cellularProfile.estimateContentLength
            prefs[KEY_REPLAY_GAIN_MODE] = updated.replayGainMode.name
            prefs[KEY_REPLAY_GAIN_PRE_AMP_DB] = updated.replayGainPreAmpDb
            prefs[KEY_CROSSFADE_SEC] = updated.crossfadeDurationSec
            prefs[KEY_CACHE_LIMIT_MB] = updated.cacheSizeLimitMb
            prefs[KEY_OFFLINE_MODE] = updated.offlineMode
            prefs[KEY_WIFI_ONLY_DOWNLOADS] = updated.wifiOnlyDownloads
            prefs[KEY_OFFLINE_DOWNLOAD_QUALITY] = updated.offlineDownloadQuality.name
            prefs[KEY_PLAYBACK_SPEED] = PlaybackSpeedConfig.sanitizeSpeed(updated.playbackSpeed)
            prefs[KEY_LOCK_PITCH] = updated.lockPitch
            prefs[KEY_STATUS_BAR_LYRICS_ENABLED] = updated.statusBarLyricsEnabled
            prefs[KEY_DIRECT_BYPASS] = updated.directBypass
        }
    }

    private fun Preferences.toPlaybackSettings(): PlaybackSettings {
        val wifiFormat = this[KEY_WIFI_FORMAT]?.let(::parseAudioFormat)
            ?: TranscodeProfile.WiFiDefault.format
        val wifiBitrate = (this[KEY_WIFI_BITRATE] ?: TranscodeProfile.WiFiDefault.maxBitRateKbps)
            .coerceAtLeast(0)
        val wifiEstimate = this[KEY_WIFI_ESTIMATE_LENGTH]
            ?: TranscodeProfile.WiFiDefault.estimateContentLength

        val cellFormat = this[KEY_CELLULAR_FORMAT]?.let(::parseAudioFormat)
            ?: TranscodeProfile.CellularDefault.format
        val cellBitrate = (this[KEY_CELLULAR_BITRATE] ?: TranscodeProfile.CellularDefault.maxBitRateKbps)
            .coerceAtLeast(0)
        val cellEstimate = this[KEY_CELLULAR_ESTIMATE_LENGTH]
            ?: TranscodeProfile.CellularDefault.estimateContentLength

        val rgMode = this[KEY_REPLAY_GAIN_MODE]?.let(::parseReplayGainMode)
            ?: ReplayGainMode.AUTO
        val rgPreAmp = (this[KEY_REPLAY_GAIN_PRE_AMP_DB] ?: PlaybackSettings.DEFAULT_PRE_AMP_DB)
            .takeIf { it.isFinite() }
            ?.coerceIn(PlaybackSettings.MIN_PRE_AMP_DB, PlaybackSettings.MAX_PRE_AMP_DB)
            ?: PlaybackSettings.DEFAULT_PRE_AMP_DB
        val crossfadeSec = (this[KEY_CROSSFADE_SEC] ?: PlaybackSettings.DEFAULT_CROSSFADE_DURATION_SEC)
            .coerceIn(
                PlaybackSettings.MIN_CROSSFADE_DURATION_SEC,
                PlaybackSettings.MAX_CROSSFADE_DURATION_SEC,
            )
        val cacheLimitMb = (this[KEY_CACHE_LIMIT_MB] ?: PlaybackSettings.DEFAULT_CACHE_SIZE_LIMIT_MB)
            .coerceIn(
                PlaybackSettings.MIN_CACHE_SIZE_LIMIT_MB,
                PlaybackSettings.MAX_CACHE_SIZE_LIMIT_MB,
            )
        val downloadQuality = this[KEY_OFFLINE_DOWNLOAD_QUALITY]?.let(::parseDownloadQuality)
            ?: OfflineDownloadQuality.ORIGINAL_LOSSLESS
        val playbackSpeed = PlaybackSpeedConfig.sanitizeSpeed(
            this[KEY_PLAYBACK_SPEED] ?: PlaybackSpeedConfig.DEFAULT_SPEED,
        )

        return PlaybackSettings(
            wifiProfile = TranscodeProfile(
                format = wifiFormat,
                maxBitRateKbps = wifiBitrate,
                estimateContentLength = wifiEstimate,
            ),
            cellularProfile = TranscodeProfile(
                format = cellFormat,
                maxBitRateKbps = cellBitrate,
                estimateContentLength = cellEstimate,
            ),
            replayGainMode = rgMode,
            replayGainPreAmpDb = rgPreAmp,
            crossfadeDurationSec = crossfadeSec,
            cacheSizeLimitMb = cacheLimitMb,
            offlineMode = this[KEY_OFFLINE_MODE] ?: false,
            wifiOnlyDownloads = this[KEY_WIFI_ONLY_DOWNLOADS] ?: true,
            offlineDownloadQuality = downloadQuality,
            playbackSpeed = playbackSpeed,
            lockPitch = this[KEY_LOCK_PITCH] ?: true,
            statusBarLyricsEnabled = this[KEY_STATUS_BAR_LYRICS_ENABLED] ?: false,
            directBypass = this[KEY_DIRECT_BYPASS] ?: false,
        )
    }

    private fun parseAudioFormat(raw: String): AudioFormat? =
        AudioFormat.entries.firstOrNull { it.name == raw }

    private fun parseReplayGainMode(raw: String): ReplayGainMode? =
        ReplayGainMode.entries.firstOrNull { it.name == raw }

    private fun parseDownloadQuality(raw: String): OfflineDownloadQuality? =
        OfflineDownloadQuality.entries.firstOrNull { it.name == raw }

    private companion object {
        val KEY_WIFI_FORMAT = stringPreferencesKey("wifi_format")
        val KEY_WIFI_BITRATE = intPreferencesKey("wifi_bitrate_kbps")
        val KEY_WIFI_ESTIMATE_LENGTH = booleanPreferencesKey("wifi_estimate_content_length")
        val KEY_CELLULAR_FORMAT = stringPreferencesKey("cellular_format")
        val KEY_CELLULAR_BITRATE = intPreferencesKey("cellular_bitrate_kbps")
        val KEY_CELLULAR_ESTIMATE_LENGTH = booleanPreferencesKey("cellular_estimate_content_length")
        val KEY_REPLAY_GAIN_MODE = stringPreferencesKey("replay_gain_mode")
        val KEY_REPLAY_GAIN_PRE_AMP_DB = doublePreferencesKey("replay_gain_pre_amp_db")
        val KEY_CROSSFADE_SEC = intPreferencesKey("crossfade_duration_sec")
        val KEY_CACHE_LIMIT_MB = intPreferencesKey("cache_size_limit_mb")
        val KEY_OFFLINE_MODE = booleanPreferencesKey("offline_mode")
        val KEY_WIFI_ONLY_DOWNLOADS = booleanPreferencesKey("wifi_only_downloads")
        val KEY_OFFLINE_DOWNLOAD_QUALITY = stringPreferencesKey("offline_download_quality")
        val KEY_PLAYBACK_SPEED = floatPreferencesKey("playback_speed")
        val KEY_LOCK_PITCH = booleanPreferencesKey("lock_pitch")
        val KEY_STATUS_BAR_LYRICS_ENABLED = booleanPreferencesKey("status_bar_lyrics_enabled")
        val KEY_DIRECT_BYPASS = booleanPreferencesKey("direct_bypass")
    }
}
