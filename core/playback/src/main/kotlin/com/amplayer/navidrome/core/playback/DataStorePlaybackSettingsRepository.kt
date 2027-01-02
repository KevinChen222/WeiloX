package com.amplayer.navidrome.core.playback

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.amplayer.navidrome.core.model.AudioBufferProfile
import com.amplayer.navidrome.core.model.AudioDeviceCategory
import com.amplayer.navidrome.core.model.AudioFormat
import com.amplayer.navidrome.core.model.AudioOutputBackendPreference
import com.amplayer.navidrome.core.model.CrossfadeMode
import com.amplayer.navidrome.core.model.DitherMode
import com.amplayer.navidrome.core.model.DsdOutputMode
import com.amplayer.navidrome.core.model.DspSettings
import com.amplayer.navidrome.core.model.LimiterSettings
import com.amplayer.navidrome.core.model.ParametricEqSettings
import com.amplayer.navidrome.core.model.PerDeviceAudioProfile
import com.amplayer.navidrome.core.model.PeqBand
import com.amplayer.navidrome.core.model.PeqFilterType
import com.amplayer.navidrome.core.model.ReplayGainMode
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.model.UsbDacDevicePreference
import com.amplayer.navidrome.core.playback.cache.EncryptedSegmentCacheSettingsCodec
import com.amplayer.navidrome.core.playback.dsp.PlaybackSpeedConfig
import com.amplayer.navidrome.core.playback.sync.ScrobbleSettingsCodec
import com.amplayer.navidrome.core.playback.usb.UsbSettingsCodec
import com.amplayer.navidrome.core.source.AudioQualityTier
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

    override suspend fun updateReplayGainMode(mode: ReplayGainMode) { dataStore.edit { it[KEY_REPLAY_GAIN_MODE] = mode.name } }

    override suspend fun updateReplayGainPreAmpDb(preAmpDb: Double) {
        dataStore.edit { it[KEY_REPLAY_GAIN_PRE_AMP_DB] = preAmpDb.coerceIn(PlaybackSettings.MIN_PRE_AMP_DB, PlaybackSettings.MAX_PRE_AMP_DB) }
    }

    override suspend fun updateCrossfadeDurationSec(seconds: Int) {
        val clamped = seconds.coerceIn(
            PlaybackSettings.MIN_CROSSFADE_DURATION_SEC,
            PlaybackSettings.MAX_CROSSFADE_DURATION_SEC,
        )
        dataStore.edit { prefs ->
            prefs[KEY_CROSSFADE_SEC] = clamped
            prefs[KEY_CROSSFADE_MODE] = CrossfadeMode.fromLegacyDurationSec(clamped).wireKey
        }
    }

    override suspend fun updateCrossfadeMode(
        mode: CrossfadeMode,
        fixedDurationSec: Int?,
    ) {
        dataStore.edit { prefs ->
            val updated = prefs.toPlaybackSettings().withCrossfadeMode(
                mode = mode,
                fixedDurationSec = fixedDurationSec,
            )
            prefs[KEY_CROSSFADE_MODE] = updated.crossfadeMode.wireKey
            prefs[KEY_CROSSFADE_SEC] = updated.crossfadeDurationSec
        }
    }

    override suspend fun updateCacheSizeLimitMb(limitMb: Int) {
        dataStore.edit { it[KEY_CACHE_LIMIT_MB] = limitMb.coerceIn(PlaybackSettings.MIN_CACHE_SIZE_LIMIT_MB, PlaybackSettings.MAX_CACHE_SIZE_LIMIT_MB) }
    }
    override suspend fun updateEncryptedSegmentCacheQuotaMb(limitMb: Int) {
        dataStore.edit { EncryptedSegmentCacheSettingsCodec.writeQuotaMb(it, limitMb) }
    }

    override suspend fun updateOfflineMode(enabled: Boolean) { dataStore.edit { it[KEY_OFFLINE_MODE] = enabled } }
    override suspend fun updateWifiOnlyDownloads(wifiOnly: Boolean) { dataStore.edit { it[KEY_WIFI_ONLY_DOWNLOADS] = wifiOnly } }
    override suspend fun updateOfflineDownloadQuality(quality: OfflineDownloadQuality) { dataStore.edit { it[KEY_OFFLINE_DOWNLOAD_QUALITY] = quality.name } }
    override suspend fun updatePlaybackSpeed(speed: Float) { dataStore.edit { it[KEY_PLAYBACK_SPEED] = PlaybackSpeedConfig.sanitizeSpeed(speed) } }

    override suspend fun updatePodcastPlaybackSpeed(podcastKey: String, speed: Float) {
        val cleanKey = podcastKey.trim()
        if (cleanKey.isEmpty()) return
        val sanitized = PlaybackSpeedConfig.sanitizeSpeed(speed)
        dataStore.edit { prefs ->
            val current = PerPodcastPlaybackSpeedCodec.decode(prefs[KEY_PER_PODCAST_PLAYBACK_SPEEDS])
            val updated = upsertPerPodcastPlaybackSpeed(current, cleanKey, sanitized)
            prefs[KEY_PER_PODCAST_PLAYBACK_SPEEDS] = PerPodcastPlaybackSpeedCodec.encode(updated)
        }
    }

    override suspend fun removePodcastPlaybackSpeed(podcastKey: String) {
        val cleanKey = podcastKey.trim()
        if (cleanKey.isEmpty()) return
        dataStore.edit { prefs ->
            val current = PerPodcastPlaybackSpeedCodec.decode(prefs[KEY_PER_PODCAST_PLAYBACK_SPEEDS])
            if (cleanKey in current) {
                prefs[KEY_PER_PODCAST_PLAYBACK_SPEEDS] = PerPodcastPlaybackSpeedCodec.encode(current - cleanKey)
            }
        }
    }

    override suspend fun enablePodcastPlaybackSpeed(
        podcastKey: String,
        speed: Float,
        restoredGlobalSpeed: Float?,
    ) {
        val cleanKey = podcastKey.trim()
        if (cleanKey.isEmpty()) return
        val sanitizedPodcastSpeed = PlaybackSpeedConfig.sanitizeSpeed(speed)
        val sanitizedGlobalSpeed = restoredGlobalSpeed?.let(PlaybackSpeedConfig::sanitizeSpeed)
        dataStore.edit { prefs ->
            val current = PerPodcastPlaybackSpeedCodec.decode(prefs[KEY_PER_PODCAST_PLAYBACK_SPEEDS])
            val updated = upsertPerPodcastPlaybackSpeed(current, cleanKey, sanitizedPodcastSpeed)
            prefs[KEY_PER_PODCAST_PLAYBACK_SPEEDS] = PerPodcastPlaybackSpeedCodec.encode(updated)
            if (sanitizedGlobalSpeed != null) {
                prefs[KEY_PLAYBACK_SPEED] = sanitizedGlobalSpeed
            }
        }
    }

    override suspend fun updateLockPitch(lockPitch: Boolean) { dataStore.edit { it[KEY_LOCK_PITCH] = lockPitch } }
    override suspend fun updateStatusBarLyricsEnabled(enabled: Boolean) { dataStore.edit { it[KEY_STATUS_BAR_LYRICS_ENABLED] = enabled } }
    override suspend fun setLockscreenLyricsEnabled(enabled: Boolean) { dataStore.edit { it[KEY_LOCKSCREEN_LYRICS_ENABLED] = enabled } }
    override suspend fun setDirectBypass(enabled: Boolean) { dataStore.edit { it[KEY_DIRECT_BYPASS] = enabled } }

    override suspend fun updateOutputBackendPreference(preference: AudioOutputBackendPreference) { dataStore.edit { it[KEY_OUTPUT_BACKEND_PREFERENCE] = preference.name } }
    override suspend fun updateBufferProfile(profile: AudioBufferProfile) { dataStore.edit { it[KEY_BUFFER_PROFILE] = profile.name } }
    override suspend fun updateDspSettings(dspSettings: DspSettings) { dataStore.edit { it.writeDspSettings(dspSettings) } }
    override suspend fun updatePerDeviceProfilesEnabled(enabled: Boolean) { dataStore.edit { it[KEY_PER_DEVICE_PROFILES_ENABLED] = enabled } }

    override suspend fun updatePerDeviceProfile(profile: PerDeviceAudioProfile) {
        dataStore.edit { prefs ->
            val current = decodePerDeviceProfiles(prefs[KEY_PER_DEVICE_PROFILES])
            prefs[KEY_PER_DEVICE_PROFILES] = encodePerDeviceProfiles(current + (profile.category to profile))
        }
    }

    override suspend fun updateDsdOutputMode(mode: DsdOutputMode) {
        dataStore.edit { it[KEY_DSD_OUTPUT_MODE] = mode.wireKey }
    }
    override suspend fun updateUsbExclusiveEnabled(enabled: Boolean) {
        dataStore.edit { it[UsbSettingsCodec.KEY_USB_EXCLUSIVE_ENABLED] = enabled }
    }
    override suspend fun updatePauseOnDirectOutputFailure(enabled: Boolean) { dataStore.edit { it[UsbSettingsCodec.KEY_PAUSE_ON_DIRECT_OUTPUT_FAILURE] = enabled } }
    override suspend fun updateSelectedUsbDeviceKey(deviceKey: String?) { dataStore.edit { prefs -> UsbSettingsCodec.sanitizeDeviceKey(deviceKey)?.let { prefs[UsbSettingsCodec.KEY_SELECTED_USB_DEVICE_KEY] = it } ?: prefs.remove(UsbSettingsCodec.KEY_SELECTED_USB_DEVICE_KEY) } }
    override suspend fun updateUsbDevicePreference(preference: UsbDacDevicePreference) { dataStore.edit { UsbSettingsCodec.upsertDevicePreference(it, preference) } }
    override suspend fun updateStreamingQualityCeiling(tier: AudioQualityTier) { dataStore.edit { it[KEY_STREAMING_QUALITY_CEILING] = tier.wireKey } }
    override suspend fun updatePlayPauseFadeEnabled(enabled: Boolean) { dataStore.edit { it[KEY_PLAY_PAUSE_FADE_ENABLED] = enabled } }
    override suspend fun updatePlayPauseFadeDurationMs(durationMs: Int) { dataStore.edit { it[KEY_PLAY_PAUSE_FADE_DURATION_MS] = PlaybackSettings.sanitizePlayPauseFadeDurationMs(durationMs) } }
    override suspend fun resetPlayPauseFadeDurationMs() { dataStore.edit { it.remove(KEY_PLAY_PAUSE_FADE_DURATION_MS) } }
    override suspend fun updateScrobbleHistorySyncEnabled(enabled: Boolean) { dataStore.edit { it[ScrobbleSettingsCodec.KEY_SCROBBLE_HISTORY_SYNC_ENABLED] = enabled } }
    override suspend fun updateServerScrobbleSyncEnabled(serverId: ServerId, enabled: Boolean) {
        dataStore.edit { prefs ->
            val current = ScrobbleSettingsCodec.readDisabledServerIds(prefs)
            val next = ScrobbleSettingsCodec.sanitizeServerIds(if (enabled) current - serverId.value else current + serverId.value)
            if (next.isEmpty()) prefs.remove(ScrobbleSettingsCodec.KEY_DISABLED_SCROBBLE_SERVER_IDS)
            else prefs[ScrobbleSettingsCodec.KEY_DISABLED_SCROBBLE_SERVER_IDS] = ScrobbleSettingsCodec.encodeServerIds(next)
        }
    }

    override suspend fun updateSettings(transform: (PlaybackSettings) -> PlaybackSettings) {
        dataStore.edit { prefs ->
            val current = prefs.toPlaybackSettings()
            val updated = transform(current)
            prefs[KEY_WIFI_FORMAT] = updated.wifiProfile.format.name
            prefs[KEY_WIFI_BITRATE] = updated.wifiProfile.maxBitRateKbps
            prefs[KEY_WIFI_ESTIMATE_LENGTH] = updated.wifiProfile.estimateContentLength
            prefs[KEY_CELLULAR_FORMAT] = updated.cellularProfile.format.name
            prefs[KEY_CELLULAR_BITRATE] = updated.cellularProfile.maxBitRateKbps
            prefs[KEY_CELLULAR_ESTIMATE_LENGTH] = updated.cellularProfile.estimateContentLength
            prefs[KEY_REPLAY_GAIN_MODE] = updated.replayGainMode.name
            prefs[KEY_REPLAY_GAIN_PRE_AMP_DB] = updated.replayGainPreAmpDb
            prefs[KEY_CROSSFADE_SEC] = updated.crossfadeDurationSec
            prefs[KEY_CROSSFADE_MODE] = updated.crossfadeMode.wireKey
            prefs[KEY_CACHE_LIMIT_MB] = updated.cacheSizeLimitMb
            EncryptedSegmentCacheSettingsCodec.writeQuotaMb(prefs, updated.encryptedSegmentCacheQuotaMb)
            prefs[KEY_OFFLINE_MODE] = updated.offlineMode
            prefs[KEY_WIFI_ONLY_DOWNLOADS] = updated.wifiOnlyDownloads
            prefs[KEY_OFFLINE_DOWNLOAD_QUALITY] = updated.offlineDownloadQuality.name
            prefs[KEY_PLAYBACK_SPEED] = PlaybackSpeedConfig.sanitizeSpeed(updated.playbackSpeed)
            prefs[KEY_PER_PODCAST_PLAYBACK_SPEEDS] =
                PerPodcastPlaybackSpeedCodec.encode(updated.perPodcastPlaybackSpeeds)
            prefs[KEY_LOCK_PITCH] = updated.lockPitch
            prefs[KEY_STATUS_BAR_LYRICS_ENABLED] = updated.statusBarLyricsEnabled
            prefs[KEY_LOCKSCREEN_LYRICS_ENABLED] = updated.lockscreenLyricsEnabled
            prefs[KEY_DIRECT_BYPASS] = updated.directBypass
            prefs[KEY_OUTPUT_BACKEND_PREFERENCE] = updated.outputBackendPreference.name
            prefs[KEY_BUFFER_PROFILE] = updated.bufferProfile.name
            prefs.writeDspSettings(updated.dspSettings)
            prefs[KEY_PER_DEVICE_PROFILES_ENABLED] = updated.perDeviceProfilesEnabled
            prefs[KEY_PER_DEVICE_PROFILES] = encodePerDeviceProfiles(updated.perDeviceProfiles)
            prefs[KEY_DSD_OUTPUT_MODE] = updated.dsdOutputMode.wireKey
            UsbSettingsCodec.writeAll(prefs, updated)
            prefs[KEY_STREAMING_QUALITY_CEILING] = updated.streamingQualityCeiling.wireKey
            if (KEY_PLAY_PAUSE_FADE_ENABLED in prefs || updated.playPauseFadeEnabled != current.playPauseFadeEnabled) {
                prefs[KEY_PLAY_PAUSE_FADE_ENABLED] = updated.playPauseFadeEnabled
            }
            val fadeDurationMs = PlaybackSettings.sanitizePlayPauseFadeDurationMs(updated.playPauseFadeDurationMs)
            if (KEY_PLAY_PAUSE_FADE_DURATION_MS in prefs || fadeDurationMs != current.playPauseFadeDurationMs) {
                prefs[KEY_PLAY_PAUSE_FADE_DURATION_MS] = fadeDurationMs
            }
            ScrobbleSettingsCodec.writeAll(prefs, updated)
        }
    }

    private fun MutablePreferences.writeDspSettings(dsp: DspSettings) {
        this[KEY_PEQ_ENABLED] = dsp.parametricEq.enabled
        this[KEY_PEQ_PREAMP_DB] = dsp.parametricEq.preampDb.coerceIn(-24.0, 24.0)
        this[KEY_PEQ_BANDS] = encodePeqBands(dsp.parametricEq.bands)
        this[KEY_LIMITER_ENABLED] = dsp.limiter.enabled
        this[KEY_LIMITER_THRESHOLD_DB] = dsp.limiter.thresholdDb.coerceIn(-24.0, 0.0)
        this[KEY_RG_PREVENT_CLIPPING] = dsp.replayGainPreventClipping
        this[KEY_DSP_BALANCE] = DspSettings.sanitizeBalance(dsp.balance)
        this[KEY_DSP_MONO] = dsp.mono
        this[KEY_DSP_CROSSFEED] = DspSettings.sanitizeCrossfeed(dsp.crossfeed)
        this[KEY_DSP_DITHER] = dsp.dither.name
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
        val crossfadeMode = this[KEY_CROSSFADE_MODE]?.let(CrossfadeMode::fromWireKey)
            ?: CrossfadeMode.fromLegacyDurationSec(crossfadeSec)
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

        val peqPreamp = (this[KEY_PEQ_PREAMP_DB] ?: 0.0)
            .takeIf { it.isFinite() }
            ?.coerceIn(-24.0, 24.0)
            ?: 0.0
        val peqBands = decodePeqBands(this[KEY_PEQ_BANDS])
        val limiterThreshold = (this[KEY_LIMITER_THRESHOLD_DB] ?: -1.0)
            .takeIf { it.isFinite() }
            ?.coerceIn(-24.0, 0.0)
            ?: -1.0
        val dspSettings = DspSettings(
            parametricEq = ParametricEqSettings(
                enabled = this[KEY_PEQ_ENABLED] ?: false,
                preampDb = peqPreamp,
                bands = peqBands,
            ),
            limiter = LimiterSettings(
                enabled = this[KEY_LIMITER_ENABLED] ?: false,
                thresholdDb = limiterThreshold,
            ),
            replayGainPreventClipping = this[KEY_RG_PREVENT_CLIPPING] ?: true,
            balance = DspSettings.sanitizeBalance(this[KEY_DSP_BALANCE] ?: 0f),
            mono = this[KEY_DSP_MONO] ?: false,
            crossfeed = DspSettings.sanitizeCrossfeed(this[KEY_DSP_CROSSFEED] ?: 0f),
            dither = this[KEY_DSP_DITHER]?.let(::parseDitherMode) ?: DitherMode.OFF,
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
            crossfadeMode = crossfadeMode,
            cacheSizeLimitMb = cacheLimitMb,
            encryptedSegmentCacheQuotaMb = EncryptedSegmentCacheSettingsCodec.readQuotaMb(this),
            offlineMode = this[KEY_OFFLINE_MODE] ?: false,
            wifiOnlyDownloads = this[KEY_WIFI_ONLY_DOWNLOADS] ?: true,
            offlineDownloadQuality = downloadQuality,
            playbackSpeed = playbackSpeed,
            perPodcastPlaybackSpeeds = PerPodcastPlaybackSpeedCodec.decode(this[KEY_PER_PODCAST_PLAYBACK_SPEEDS]),
            lockPitch = this[KEY_LOCK_PITCH] ?: true,
            statusBarLyricsEnabled = this[KEY_STATUS_BAR_LYRICS_ENABLED] ?: false,
            lockscreenLyricsEnabled = this[KEY_LOCKSCREEN_LYRICS_ENABLED] ?: false,
            directBypass = this[KEY_DIRECT_BYPASS] ?: false,
            outputBackendPreference = this[KEY_OUTPUT_BACKEND_PREFERENCE]?.let(::parseBackendPreference)
                ?: AudioOutputBackendPreference.AUTO,
            bufferProfile = this[KEY_BUFFER_PROFILE]?.let(::parseBufferProfile)
                ?: AudioBufferProfile.STANDARD,
            dspSettings = dspSettings,
            perDeviceProfilesEnabled = this[KEY_PER_DEVICE_PROFILES_ENABLED] ?: false,
            perDeviceProfiles = decodePerDeviceProfiles(this[KEY_PER_DEVICE_PROFILES]),
            dsdOutputMode = DsdOutputMode.fromWireOrLegacy(this[KEY_DSD_OUTPUT_MODE])
                ?: DsdOutputMode.AUTO,
            usbExclusiveEnabled = UsbSettingsCodec.readExclusiveEnabled(this),
            pauseOnDirectOutputFailure = UsbSettingsCodec.readPauseOnDirectFailure(this),
            selectedUsbDeviceKey = UsbSettingsCodec.readSelectedDeviceKey(this),
            usbDevicePreferences = UsbSettingsCodec.readDevicePreferences(this),
            streamingQualityCeiling = this[KEY_STREAMING_QUALITY_CEILING]
                ?.let(AudioQualityTier::fromWireKey)
                ?: AudioQualityTier.HI_RES,
            playPauseFadeEnabled = this[KEY_PLAY_PAUSE_FADE_ENABLED] ?: PlaybackSettings.DEFAULT_PLAY_PAUSE_FADE_ENABLED,
            playPauseFadeDurationMs = this[KEY_PLAY_PAUSE_FADE_DURATION_MS]?.let(PlaybackSettings::sanitizePlayPauseFadeDurationMs) ?: PlaybackSettings.DEFAULT_PLAY_PAUSE_FADE_MS,
            scrobbleHistorySyncEnabled = ScrobbleSettingsCodec.readGlobalEnabled(this),
            disabledScrobbleServerIds = ScrobbleSettingsCodec.readDisabledServerIds(this),
        )
    }

    private fun parseAudioFormat(raw: String): AudioFormat? =
        AudioFormat.entries.firstOrNull { it.name == raw }

    private fun parseReplayGainMode(raw: String): ReplayGainMode? =
        ReplayGainMode.entries.firstOrNull { it.name == raw }

    private fun parseDownloadQuality(raw: String): OfflineDownloadQuality? =
        OfflineDownloadQuality.entries.firstOrNull { it.name == raw }

    private fun parseBackendPreference(raw: String): AudioOutputBackendPreference? =
        AudioOutputBackendPreference.entries.firstOrNull { it.name == raw }

    private fun parseBufferProfile(raw: String): AudioBufferProfile? =
        AudioBufferProfile.entries.firstOrNull { it.name == raw }

    private fun parseDitherMode(raw: String): DitherMode? =
        DitherMode.entries.firstOrNull { it.name == raw }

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
        val KEY_CROSSFADE_MODE = stringPreferencesKey("crossfade_mode")
        val KEY_CACHE_LIMIT_MB = intPreferencesKey("cache_size_limit_mb")
        val KEY_OFFLINE_MODE = booleanPreferencesKey("offline_mode")
        val KEY_WIFI_ONLY_DOWNLOADS = booleanPreferencesKey("wifi_only_downloads")
        val KEY_OFFLINE_DOWNLOAD_QUALITY = stringPreferencesKey("offline_download_quality")
        val KEY_PLAYBACK_SPEED = floatPreferencesKey("playback_speed")
        val KEY_PER_PODCAST_PLAYBACK_SPEEDS = stringPreferencesKey("per_podcast_playback_speeds_v1")
        val KEY_LOCK_PITCH = booleanPreferencesKey("lock_pitch")
        val KEY_STATUS_BAR_LYRICS_ENABLED = booleanPreferencesKey("status_bar_lyrics_enabled")
        val KEY_LOCKSCREEN_LYRICS_ENABLED = booleanPreferencesKey("lockscreen_lyrics_enabled")
        val KEY_DIRECT_BYPASS = booleanPreferencesKey("direct_bypass")

        val KEY_OUTPUT_BACKEND_PREFERENCE = stringPreferencesKey("output_backend_preference")
        val KEY_BUFFER_PROFILE = stringPreferencesKey("audio_buffer_profile")
        val KEY_PEQ_ENABLED = booleanPreferencesKey("dsp_peq_enabled")
        val KEY_PEQ_PREAMP_DB = doublePreferencesKey("dsp_peq_preamp_db")
        val KEY_PEQ_BANDS = stringPreferencesKey("dsp_peq_bands")
        val KEY_LIMITER_ENABLED = booleanPreferencesKey("dsp_limiter_enabled")
        val KEY_LIMITER_THRESHOLD_DB = doublePreferencesKey("dsp_limiter_threshold_db")
        val KEY_RG_PREVENT_CLIPPING = booleanPreferencesKey("dsp_rg_prevent_clipping")
        val KEY_DSP_BALANCE = floatPreferencesKey("dsp_balance")
        val KEY_DSP_MONO = booleanPreferencesKey("dsp_mono")
        val KEY_DSP_CROSSFEED = floatPreferencesKey("dsp_crossfeed")
        val KEY_DSP_DITHER = stringPreferencesKey("dsp_dither")
        val KEY_PER_DEVICE_PROFILES_ENABLED = booleanPreferencesKey("per_device_profiles_enabled")
        val KEY_PER_DEVICE_PROFILES = stringPreferencesKey("per_device_profiles_v1")
        val KEY_DSD_OUTPUT_MODE = stringPreferencesKey("dsd_output_mode")
        val KEY_STREAMING_QUALITY_CEILING = stringPreferencesKey("streaming_quality_ceiling")
        val KEY_PLAY_PAUSE_FADE_ENABLED = booleanPreferencesKey("play_pause_fade_enabled")
        val KEY_PLAY_PAUSE_FADE_DURATION_MS = intPreferencesKey("play_pause_fade_duration_ms")

        fun encodePeqBands(bands: List<PeqBand>): String =
            bands.take(ParametricEqSettings.MAX_BANDS).joinToString(";") { band ->
                "${band.type.name}:${band.frequencyHz}:${band.q}:${band.gainDb}"
            }

        fun decodePeqBands(raw: String?): List<PeqBand> {
            if (raw.isNullOrBlank()) return emptyList()
            return raw.split(';')
                .mapNotNull { token ->
                    val parts = token.split(':')
                    if (parts.size != 4) return@mapNotNull null
                    runCatching {
                        val type = PeqFilterType.entries.firstOrNull { it.name == parts[0] }
                            ?: return@runCatching null
                        PeqBand(
                            type = type,
                            frequencyHz = parts[1].toDouble(),
                            q = parts[2].toDouble(),
                            gainDb = parts[3].toDouble(),
                        )
                    }.getOrNull()
                }
                .take(ParametricEqSettings.MAX_BANDS)
        }

        fun encodePerDeviceProfiles(profiles: Map<AudioDeviceCategory, PerDeviceAudioProfile>): String =
            profiles.values.joinToString("\n") { p ->
                val rg = p.replayGainMode?.name.orEmpty()
                val safeVol = p.safeVolumeRestorePercent?.toString().orEmpty()
                val bands = encodePeqBands(p.peq.bands)
                listOf(
                    p.category.name,
                    p.directBypass.toString(),
                    rg,
                    p.crossfeed.toString(),
                    safeVol,
                    p.peq.enabled.toString(),
                    p.peq.preampDb.toString(),
                    bands,
                ).joinToString("|")
            }

        fun decodePerDeviceProfiles(raw: String?): Map<AudioDeviceCategory, PerDeviceAudioProfile> {
            if (raw.isNullOrBlank()) return emptyMap()
            val map = LinkedHashMap<AudioDeviceCategory, PerDeviceAudioProfile>()
            raw.lineSequence().forEach { line ->
                if (line.isBlank()) return@forEach
                val parts = line.split('|', limit = 8)
                if (parts.size < 8) return@forEach
                runCatching {
                    val category = AudioDeviceCategory.entries.firstOrNull { it.name == parts[0] }
                        ?: return@runCatching
                    val direct = parts[1].toBooleanStrictOrNull() ?: false
                    val rgMode = parts[2].takeIf { it.isNotEmpty() }?.let { name ->
                        ReplayGainMode.entries.firstOrNull { it.name == name }
                    }
                    val crossfeed = DspSettings.sanitizeCrossfeed(parts[3].toFloatOrNull() ?: 0f)
                    val safeVol = parts[4].takeIf { it.isNotEmpty() }?.toIntOrNull()?.coerceIn(0, 100)
                    val peqEnabled = parts[5].toBooleanStrictOrNull() ?: false
                    val peqPreamp = (parts[6].toDoubleOrNull() ?: 0.0).coerceIn(-24.0, 24.0)
                    val peqBands = decodePeqBands(parts[7])
                    map[category] = PerDeviceAudioProfile(
                        category = category,
                        directBypass = direct,
                        peq = ParametricEqSettings(
                            enabled = peqEnabled,
                            preampDb = peqPreamp,
                            bands = peqBands,
                        ),
                        replayGainMode = rgMode,
                        crossfeed = crossfeed,
                        safeVolumeRestorePercent = safeVol,
                    )
                }
            }
            return map
        }
    }
}
