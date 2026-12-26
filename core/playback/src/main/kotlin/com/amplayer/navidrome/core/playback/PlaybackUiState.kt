package com.amplayer.navidrome.core.playback

import com.amplayer.navidrome.core.model.AudioBufferProfile
import com.amplayer.navidrome.core.model.AudioDeviceCategory
import com.amplayer.navidrome.core.model.AudioOutputBackendPreference
import com.amplayer.navidrome.core.model.AudioStreamSpec
import com.amplayer.navidrome.core.model.DsdOutputMode
import com.amplayer.navidrome.core.model.DspSettings
import com.amplayer.navidrome.core.model.PerDeviceAudioProfile
import com.amplayer.navidrome.core.model.PlaybackQueueSnapshot
import com.amplayer.navidrome.core.model.RepeatMode
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.model.UsbDacDevicePreference
import com.amplayer.navidrome.core.model.UsbDeviceSummary
import com.amplayer.navidrome.core.model.UsbExclusiveConnectionState
import com.amplayer.navidrome.core.playback.dsp.EqualizerState
import com.amplayer.navidrome.core.playback.dsp.PlaybackSpeedConfig
import com.amplayer.navidrome.core.playback.timer.SleepTimerState
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.PluginErrorCode

/**
 * Immutable UI-facing playback state emitted by [PlaybackController.playbackState].
 *
 * Strictly free of Android / Compose / ExoPlayer types so any UI layer can observe it cleanly.
 */
data class PlaybackUiState(
    val currentSong: Song? = null,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val bufferedPositionMs: Long = 0L,
    val activeAudioFocus: Boolean = false,
    val queueSnapshot: PlaybackQueueSnapshot = PlaybackQueueSnapshot(),
    val activeStreamSpec: AudioStreamSpec? = null,
    val errorMessage: String? = null,
    val errorPluginCode: PluginErrorCode? = null,
    val isConnected: Boolean = false,
    val isMeteredNetwork: Boolean = false,
    val activeTranscodeProfile: TranscodeProfile = TranscodeProfile.WiFiDefault,
    val sleepTimerState: SleepTimerState = SleepTimerState(),
    val playbackSpeed: Float = PlaybackSpeedConfig.DEFAULT_SPEED,
    val isPodcastOnlySpeedEnabled: Boolean = false,
    val lockPitch: Boolean = true,
    val eqState: EqualizerState = EqualizerState(),
    val offlineMode: Boolean = false,
    val statusBarLyricsEnabled: Boolean = false,
    val lockscreenLyricsEnabled: Boolean = false,
    val audioTelemetry: PlaybackAudioTelemetry? = null,
    val directBypass: Boolean = false,
    val outputBackendPreference: AudioOutputBackendPreference = AudioOutputBackendPreference.AUTO,
    val bufferProfile: AudioBufferProfile = AudioBufferProfile.STANDARD,
    val dspSettings: DspSettings = DspSettings(),
    val perDeviceProfilesEnabled: Boolean = false,
    val perDeviceProfiles: Map<AudioDeviceCategory, PerDeviceAudioProfile> = emptyMap(),
    val activeDeviceCategory: AudioDeviceCategory? = null,
    val dsdOutputMode: DsdOutputMode = DsdOutputMode.AUTO,
    val usbExclusiveEnabled: Boolean = false,
    val usbExclusiveState: UsbExclusiveConnectionState = UsbExclusiveConnectionState.DISABLED,
    val usbAttachedDevices: List<UsbDeviceSummary> = emptyList(),
    val selectedUsbDeviceKey: String? = null,
    val activeUsbDeviceName: String? = null,
    val pauseOnDirectOutputFailure: Boolean = false,
    val usbDevicePreferences: Map<String, UsbDacDevicePreference> = emptyMap(),
    val usbVolumeWarningAcknowledged: Boolean = false,
    val usbFallbackReason: String? = null,
    val streamingQualityCeiling: AudioQualityTier = AudioQualityTier.HI_RES,
    val isCurrentItemSeekable: Boolean = true,
    val playPauseFadeEnabled: Boolean = PlaybackSettings.DEFAULT_PLAY_PAUSE_FADE_ENABLED,
    val playPauseFadeDurationMs: Int = PlaybackSettings.DEFAULT_PLAY_PAUSE_FADE_MS,
    val isPlayPauseFading: Boolean = false,
) {
    val hasQueue: Boolean
        get() = queueSnapshot.items.isNotEmpty()

    val repeatMode: RepeatMode
        get() = queueSnapshot.repeatMode

    val isShuffleEnabled: Boolean
        get() = queueSnapshot.isShuffleEnabled

    val isAutoplayEnabled: Boolean
        get() = queueSnapshot.isAutoplayEnabled

    val isCurrentSongStarred: Boolean
        get() = currentSong?.isStarred == true

    val progressFraction: Float
        get() = if (durationMs > 0L) {
            (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
        } else {
            0f
        }
}
