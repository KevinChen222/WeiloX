package com.amplayer.navidrome.core.playback

import com.amplayer.navidrome.core.model.AudioBufferProfile
import com.amplayer.navidrome.core.model.AudioDeviceCategory
import com.amplayer.navidrome.core.model.AudioOutputBackendPreference
import com.amplayer.navidrome.core.model.AudioOutputDeviceMode
import com.amplayer.navidrome.core.model.CrossfadeMode
import com.amplayer.navidrome.core.model.DsdOutputMode
import com.amplayer.navidrome.core.model.DspSettings
import com.amplayer.navidrome.core.model.PerDeviceAudioProfile
import com.amplayer.navidrome.core.model.ReplayGainMode
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.model.UsbDacDevicePreference
import com.amplayer.navidrome.core.playback.dsp.PlaybackSpeedConfig
import com.amplayer.navidrome.core.source.AudioQualityTier
import kotlinx.coroutines.flow.Flow

/**
 * Offline download audio quality mode.
 */
enum class OfflineDownloadQuality {
    /** Downloads the untouched source file via Subsonic `/rest/download`. */
    ORIGINAL_LOSSLESS,

    /** Downloads a space-saving 128 kbps Opus stream via `/rest/stream`. */
    OPUS_SPACE_SAVER,
}

/**
 * User-configurable audio streaming, loudness normalization, crossfade, cache,
 * offline mode, playback speed, output backend, buffer profile, DSP, and per-device profiles.
 */
data class PlaybackSettings(
    val wifiProfile: TranscodeProfile = TranscodeProfile.WiFiDefault,
    val cellularProfile: TranscodeProfile = TranscodeProfile.CellularDefault,
    val replayGainMode: ReplayGainMode = ReplayGainMode.AUTO,
    val replayGainPreAmpDb: Double = DEFAULT_PRE_AMP_DB,
    val crossfadeDurationSec: Int = DEFAULT_CROSSFADE_DURATION_SEC,
    val crossfadeMode: CrossfadeMode = CrossfadeMode.fromLegacyDurationSec(crossfadeDurationSec),
    val cacheSizeLimitMb: Int = DEFAULT_CACHE_SIZE_LIMIT_MB,
    val encryptedSegmentCacheQuotaMb: Int = DEFAULT_ENCRYPTED_SEGMENT_CACHE_QUOTA_MB,
    val offlineMode: Boolean = false,
    val wifiOnlyDownloads: Boolean = true,
    val offlineDownloadQuality: OfflineDownloadQuality = OfflineDownloadQuality.ORIGINAL_LOSSLESS,
    val playbackSpeed: Float = PlaybackSpeedConfig.DEFAULT_SPEED,
    val perPodcastPlaybackSpeeds: Map<String, Float> = emptyMap(),
    val lockPitch: Boolean = true,
    val statusBarLyricsEnabled: Boolean = false,
    val lockscreenLyricsEnabled: Boolean = false,
    val directBypass: Boolean = false,
    val outputBackendPreference: AudioOutputBackendPreference = AudioOutputBackendPreference.AUTO,
    val bufferProfile: AudioBufferProfile = AudioBufferProfile.STANDARD,
    val dspSettings: DspSettings = DspSettings(),
    val perDeviceProfilesEnabled: Boolean = false,
    val perDeviceProfiles: Map<AudioDeviceCategory, PerDeviceAudioProfile> = emptyMap(),
    val dsdOutputMode: DsdOutputMode = DsdOutputMode.AUTO,
    val usbExclusiveEnabled: Boolean = false,
    val pauseOnDirectOutputFailure: Boolean = false,
    val selectedUsbDeviceKey: String? = null,
    val usbDevicePreferences: Map<String, UsbDacDevicePreference> = emptyMap(),
    val streamingQualityCeiling: AudioQualityTier = AudioQualityTier.HI_RES,
    val playPauseFadeEnabled: Boolean = DEFAULT_PLAY_PAUSE_FADE_ENABLED,
    val playPauseFadeDurationMs: Int = DEFAULT_PLAY_PAUSE_FADE_MS,
    val scrobbleHistorySyncEnabled: Boolean = DEFAULT_SCROBBLE_HISTORY_SYNC_ENABLED,
    val disabledScrobbleServerIds: Set<String> = emptySet(),
) {
    init {
        require(replayGainPreAmpDb.isFinite() && replayGainPreAmpDb in MIN_PRE_AMP_DB..MAX_PRE_AMP_DB) {
            "replayGainPreAmpDb must be in $MIN_PRE_AMP_DB..$MAX_PRE_AMP_DB"
        }
        require(crossfadeDurationSec in MIN_CROSSFADE_DURATION_SEC..MAX_CROSSFADE_DURATION_SEC) {
            "crossfadeDurationSec must be in $MIN_CROSSFADE_DURATION_SEC..$MAX_CROSSFADE_DURATION_SEC"
        }
        require(cacheSizeLimitMb in MIN_CACHE_SIZE_LIMIT_MB..MAX_CACHE_SIZE_LIMIT_MB) {
            "cacheSizeLimitMb must be in $MIN_CACHE_SIZE_LIMIT_MB..$MAX_CACHE_SIZE_LIMIT_MB"
        }
        require(
            encryptedSegmentCacheQuotaMb in MIN_ENCRYPTED_SEGMENT_CACHE_QUOTA_MB..MAX_ENCRYPTED_SEGMENT_CACHE_QUOTA_MB,
        ) {
            "encryptedSegmentCacheQuotaMb must be in " +
                "$MIN_ENCRYPTED_SEGMENT_CACHE_QUOTA_MB..$MAX_ENCRYPTED_SEGMENT_CACHE_QUOTA_MB"
        }
        require(playbackSpeed.isFinite() && playbackSpeed in PlaybackSpeedConfig.MIN_SPEED..PlaybackSpeedConfig.MAX_SPEED) {
            "playbackSpeed must be in ${PlaybackSpeedConfig.MIN_SPEED}..${PlaybackSpeedConfig.MAX_SPEED}"
        }
        require(playPauseFadeDurationMs in MIN_PLAY_PAUSE_FADE_MS..MAX_PLAY_PAUSE_FADE_MS) {
            "playPauseFadeDurationMs must be in $MIN_PLAY_PAUSE_FADE_MS..$MAX_PLAY_PAUSE_FADE_MS"
        }
        for ((podcastKey, speed) in perPodcastPlaybackSpeeds) {
            require(podcastKey.isNotBlank()) { "perPodcastPlaybackSpeeds key must not be blank" }
            require(speed.isFinite() && speed in PlaybackSpeedConfig.MIN_SPEED..PlaybackSpeedConfig.MAX_SPEED) {
                "perPodcastPlaybackSpeeds[$podcastKey] must be in ${PlaybackSpeedConfig.MIN_SPEED}..${PlaybackSpeedConfig.MAX_SPEED}"
            }
        }
    }

    val cacheSizeLimitBytes: Long
        get() = cacheSizeLimitMb.toLong() * 1024L * 1024L

    val encryptedSegmentCacheQuotaBytes: Long
        get() = encryptedSegmentCacheQuotaMb.toLong() * 1024L * 1024L

    val outputDeviceMode: AudioOutputDeviceMode
        get() = if (usbExclusiveEnabled) AudioOutputDeviceMode.USB_EXCLUSIVE else AudioOutputDeviceMode.SYSTEM

    fun isServerScrobbleSyncEnabled(serverId: ServerId): Boolean =
        serverId.value !in disabledScrobbleServerIds

    fun isScrobbleSyncEnabledFor(serverId: ServerId): Boolean =
        scrobbleHistorySyncEnabled && isServerScrobbleSyncEnabled(serverId)

    fun resolvedDsdOutputModeForUsb(deviceKey: String?): DsdOutputMode =
        deviceKey?.let { usbDevicePreferences[it]?.preferredDsdMode } ?: dsdOutputMode

    val effectiveCrossfadeMode: CrossfadeMode
        get() = when (crossfadeMode) {
            CrossfadeMode.OFF -> CrossfadeMode.OFF
            CrossfadeMode.FIXED -> if (crossfadeDurationSec > 0) CrossfadeMode.FIXED else CrossfadeMode.OFF
            CrossfadeMode.AUTOMIX -> CrossfadeMode.AUTOMIX
        }

    val isCrossfadeOrAutomixEnabled: Boolean
        get() = effectiveCrossfadeMode != CrossfadeMode.OFF

    val effectivePreloadCrossfadeSec: Int
        get() = when (effectiveCrossfadeMode) {
            CrossfadeMode.OFF -> 0
            CrossfadeMode.FIXED -> crossfadeDurationSec
            CrossfadeMode.AUTOMIX -> maxOf(crossfadeDurationSec, AUTOMIX_PRELOAD_CROSSFADE_BUDGET_SEC)
        }

    fun withCrossfadeMode(
        mode: CrossfadeMode,
        fixedDurationSec: Int? = null,
    ): PlaybackSettings = when (mode) {
        CrossfadeMode.OFF -> copy(
            crossfadeMode = CrossfadeMode.OFF,
            crossfadeDurationSec = 0,
        )
        CrossfadeMode.FIXED -> {
            val resolvedSec = (fixedDurationSec ?: crossfadeDurationSec.takeIf { it > 0 } ?: DEFAULT_ENABLED_FIXED_CROSSFADE_SEC)
                .coerceIn(1, MAX_CROSSFADE_DURATION_SEC)
            copy(
                crossfadeMode = CrossfadeMode.FIXED,
                crossfadeDurationSec = resolvedSec,
            )
        }
        CrossfadeMode.AUTOMIX -> copy(
            crossfadeMode = CrossfadeMode.AUTOMIX,
            crossfadeDurationSec = fixedDurationSec
                ?.coerceIn(MIN_CROSSFADE_DURATION_SEC, MAX_CROSSFADE_DURATION_SEC)
                ?: crossfadeDurationSec,
        )
    }

    val speedConfig: PlaybackSpeedConfig
        get() = PlaybackSpeedConfig(speed = playbackSpeed, lockPitch = lockPitch)

    internal val effectiveSpeedConfig: PlaybackSpeedConfig
        get() = if (directBypass) PlaybackSpeedConfig() else speedConfig

    fun isPodcastOnlySpeedEnabledFor(song: Song?): Boolean {
        val key = resolvePodcastSpeedKey(song) ?: return false
        return key in perPodcastPlaybackSpeeds
    }

    fun resolvedPlaybackSpeedFor(song: Song?): Float {
        val key = resolvePodcastSpeedKey(song)
        return if (key != null) {
            perPodcastPlaybackSpeeds[key] ?: playbackSpeed
        } else {
            playbackSpeed
        }
    }

    fun speedConfigFor(song: Song?): PlaybackSpeedConfig =
        PlaybackSpeedConfig(speed = resolvedPlaybackSpeedFor(song), lockPitch = lockPitch)

    internal fun effectiveSpeedConfigFor(song: Song?): PlaybackSpeedConfig =
        if (directBypass) PlaybackSpeedConfig() else speedConfigFor(song)

    internal fun withPodcastPlaybackSpeed(podcastKey: String, speed: Float): PlaybackSettings =
        copy(
            perPodcastPlaybackSpeeds = upsertPerPodcastPlaybackSpeed(
                existing = perPodcastPlaybackSpeeds,
                podcastKey = podcastKey,
                speed = speed,
            ),
        )

    internal fun withoutPodcastPlaybackSpeed(podcastKey: String): PlaybackSettings =
        if (podcastKey in perPodcastPlaybackSpeeds) {
            copy(perPodcastPlaybackSpeeds = perPodcastPlaybackSpeeds - podcastKey)
        } else {
            this
        }

    companion object {
        const val MIN_PRE_AMP_DB: Double = -12.0
        const val MAX_PRE_AMP_DB: Double = 12.0
        const val DEFAULT_PRE_AMP_DB: Double = 0.0

        const val MIN_CROSSFADE_DURATION_SEC: Int = 0
        const val MAX_CROSSFADE_DURATION_SEC: Int = 12
        const val DEFAULT_CROSSFADE_DURATION_SEC: Int = 0
        const val DEFAULT_ENABLED_FIXED_CROSSFADE_SEC: Int = 3
        const val AUTOMIX_PRELOAD_CROSSFADE_BUDGET_SEC: Int = 10

        const val MIN_CACHE_SIZE_LIMIT_MB: Int = 0
        const val MAX_CACHE_SIZE_LIMIT_MB: Int = 16_384
        const val DEFAULT_CACHE_SIZE_LIMIT_MB: Int = 1024

        const val MIN_ENCRYPTED_SEGMENT_CACHE_QUOTA_MB: Int = 0
        const val MAX_ENCRYPTED_SEGMENT_CACHE_QUOTA_MB: Int = 4_096
        const val DEFAULT_ENCRYPTED_SEGMENT_CACHE_QUOTA_MB: Int = 512

        const val DEFAULT_PLAY_PAUSE_FADE_ENABLED: Boolean = true
        const val MIN_PLAY_PAUSE_FADE_MS: Int = 50
        const val MAX_PLAY_PAUSE_FADE_MS: Int = 1_000
        const val DEFAULT_PLAY_PAUSE_FADE_MS: Int = 500
        const val PLAY_PAUSE_FADE_STEP_MS: Int = 50
        const val DEFAULT_SCROBBLE_HISTORY_SYNC_ENABLED: Boolean = true

        fun sanitizePlayPauseFadeDurationMs(durationMs: Int): Int {
            val clamped = durationMs.coerceIn(MIN_PLAY_PAUSE_FADE_MS, MAX_PLAY_PAUSE_FADE_MS)
            val steps = ((clamped - MIN_PLAY_PAUSE_FADE_MS) + PLAY_PAUSE_FADE_STEP_MS / 2) / PLAY_PAUSE_FADE_STEP_MS
            return (MIN_PLAY_PAUSE_FADE_MS + steps * PLAY_PAUSE_FADE_STEP_MS)
                .coerceIn(MIN_PLAY_PAUSE_FADE_MS, MAX_PLAY_PAUSE_FADE_MS)
        }
    }
}

/**
 * Persistent store for [PlaybackSettings] backed by DataStore Preferences.
 */
interface PlaybackSettingsRepository {
    val settings: Flow<PlaybackSettings>

    suspend fun updateWifiProfile(profile: TranscodeProfile)

    suspend fun updateCellularProfile(profile: TranscodeProfile)

    suspend fun updateReplayGainMode(mode: ReplayGainMode)

    suspend fun updateReplayGainPreAmpDb(preAmpDb: Double)

    suspend fun updateCrossfadeDurationSec(seconds: Int)

    suspend fun updateCrossfadeMode(
        mode: CrossfadeMode,
        fixedDurationSec: Int? = null,
    ) = updateSettings { it.withCrossfadeMode(mode = mode, fixedDurationSec = fixedDurationSec) }

    suspend fun updateCacheSizeLimitMb(limitMb: Int)

    suspend fun updateEncryptedSegmentCacheQuotaMb(limitMb: Int) = updateSettings {
        it.copy(
            encryptedSegmentCacheQuotaMb = limitMb.coerceIn(
                PlaybackSettings.MIN_ENCRYPTED_SEGMENT_CACHE_QUOTA_MB,
                PlaybackSettings.MAX_ENCRYPTED_SEGMENT_CACHE_QUOTA_MB,
            ),
        )
    }

    suspend fun updateOfflineMode(enabled: Boolean)

    suspend fun updateWifiOnlyDownloads(wifiOnly: Boolean)

    suspend fun updateOfflineDownloadQuality(quality: OfflineDownloadQuality)

    suspend fun updatePlaybackSpeed(speed: Float)

    suspend fun updatePodcastPlaybackSpeed(podcastKey: String, speed: Float) =
        updateSettings { it.withPodcastPlaybackSpeed(podcastKey, speed) }

    suspend fun removePodcastPlaybackSpeed(podcastKey: String) =
        updateSettings { it.withoutPodcastPlaybackSpeed(podcastKey) }

    suspend fun enablePodcastPlaybackSpeed(
        podcastKey: String,
        speed: Float,
        restoredGlobalSpeed: Float? = null,
    ) = updateSettings { current ->
        val updated = current.withPodcastPlaybackSpeed(podcastKey, speed)
        if (restoredGlobalSpeed != null) {
            updated.copy(playbackSpeed = PlaybackSpeedConfig.sanitizeSpeed(restoredGlobalSpeed))
        } else {
            updated
        }
    }

    suspend fun updateLockPitch(lockPitch: Boolean)

    suspend fun updateStatusBarLyricsEnabled(enabled: Boolean)

    suspend fun setLockscreenLyricsEnabled(enabled: Boolean) =
        updateSettings { it.copy(lockscreenLyricsEnabled = enabled) }

    suspend fun setDirectBypass(enabled: Boolean) = updateSettings { it.copy(directBypass = enabled) }

    suspend fun updateOutputBackendPreference(preference: AudioOutputBackendPreference) =
        updateSettings { it.copy(outputBackendPreference = preference) }

    suspend fun updateBufferProfile(profile: AudioBufferProfile) =
        updateSettings { it.copy(bufferProfile = profile) }

    suspend fun updateDspSettings(dspSettings: DspSettings) =
        updateSettings { it.copy(dspSettings = dspSettings) }

    suspend fun updatePerDeviceProfilesEnabled(enabled: Boolean) =
        updateSettings { it.copy(perDeviceProfilesEnabled = enabled) }

    suspend fun updatePerDeviceProfile(profile: PerDeviceAudioProfile) =
        updateSettings { it.copy(perDeviceProfiles = it.perDeviceProfiles + (profile.category to profile)) }

    suspend fun updateDsdOutputMode(mode: DsdOutputMode) =
        updateSettings { it.copy(dsdOutputMode = mode) }

    suspend fun updateUsbExclusiveEnabled(enabled: Boolean) =
        updateSettings { it.copy(usbExclusiveEnabled = enabled) }

    suspend fun updatePauseOnDirectOutputFailure(enabled: Boolean) =
        updateSettings { it.copy(pauseOnDirectOutputFailure = enabled) }

    suspend fun updateSelectedUsbDeviceKey(deviceKey: String?) =
        updateSettings { it.copy(selectedUsbDeviceKey = deviceKey?.trim()?.takeIf(String::isNotEmpty)) }

    suspend fun updateUsbDevicePreference(preference: UsbDacDevicePreference) =
        updateSettings {
            it.copy(usbDevicePreferences = it.usbDevicePreferences + (preference.deviceKey to preference))
        }

    suspend fun updateStreamingQualityCeiling(tier: AudioQualityTier) =
        updateSettings { it.copy(streamingQualityCeiling = tier) }

    suspend fun updatePlayPauseFadeEnabled(enabled: Boolean) =
        updateSettings { it.copy(playPauseFadeEnabled = enabled) }

    suspend fun updatePlayPauseFadeDurationMs(durationMs: Int) =
        updateSettings { it.copy(playPauseFadeDurationMs = PlaybackSettings.sanitizePlayPauseFadeDurationMs(durationMs)) }

    suspend fun resetPlayPauseFadeDurationMs() =
        updateSettings { it.copy(playPauseFadeDurationMs = PlaybackSettings.DEFAULT_PLAY_PAUSE_FADE_MS) }

    suspend fun updateScrobbleHistorySyncEnabled(enabled: Boolean) =
        updateSettings { it.copy(scrobbleHistorySyncEnabled = enabled) }

    suspend fun updateServerScrobbleSyncEnabled(serverId: ServerId, enabled: Boolean) =
        updateSettings { current ->
            val nextDisabled = if (enabled) {
                current.disabledScrobbleServerIds - serverId.value
            } else {
                current.disabledScrobbleServerIds + serverId.value
            }
            current.copy(disabledScrobbleServerIds = nextDisabled)
        }

    suspend fun updateSettings(transform: (PlaybackSettings) -> PlaybackSettings)
}
