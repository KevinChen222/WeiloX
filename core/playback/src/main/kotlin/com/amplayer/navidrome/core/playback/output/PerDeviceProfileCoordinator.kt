package com.amplayer.navidrome.core.playback.output

import android.media.AudioManager
import com.amplayer.navidrome.core.model.AudioDeviceCategory
import com.amplayer.navidrome.core.model.PerDeviceAudioProfile
import com.amplayer.navidrome.core.playback.PlaybackSettings

internal data class DeviceSwitchResolution(
    val updatedSettings: PlaybackSettings,
    val safeVolumeMaxPercent: Int?,
)

/**
 * Pure JVM helper resolving per-device Hi-Fi profile application and safe volume limits
 * when the active [AudioDeviceCategory] switches.
 */
internal object PerDeviceProfileCoordinator {

    fun resolveDeviceSwitch(
        currentSettings: PlaybackSettings,
        newCategory: AudioDeviceCategory,
    ): DeviceSwitchResolution? {
        if (!currentSettings.perDeviceProfilesEnabled) return null
        val profile = currentSettings.perDeviceProfiles[newCategory] ?: return null
        val updatedDsp = currentSettings.dspSettings.copy(
            parametricEq = profile.peq,
            crossfeed = profile.crossfeed,
        )
        val updatedSettings = currentSettings.copy(
            directBypass = profile.directBypass,
            replayGainMode = profile.replayGainMode ?: currentSettings.replayGainMode,
            dspSettings = updatedDsp,
        )
        val volumeLimit = profile.safeVolumeRestorePercent?.takeIf {
            newCategory != AudioDeviceCategory.SPEAKER
        }
        return DeviceSwitchResolution(
            updatedSettings = updatedSettings,
            safeVolumeMaxPercent = volumeLimit,
        )
    }

    fun captureIntoProfile(
        settings: PlaybackSettings,
        category: AudioDeviceCategory,
    ): PerDeviceAudioProfile {
        val existing = settings.perDeviceProfiles[category]
        return PerDeviceAudioProfile(
            category = category,
            directBypass = settings.directBypass,
            peq = settings.dspSettings.parametricEq,
            replayGainMode = settings.replayGainMode,
            crossfeed = settings.dspSettings.crossfeed,
            safeVolumeRestorePercent = existing?.safeVolumeRestorePercent ?: 60,
        )
    }

    fun applySafeVolumeCap(audioManager: AudioManager?, maxPercent: Int) {
        val manager = audioManager ?: return
        val clampedPercent = maxPercent.coerceIn(0, 100)
        runCatching {
            val maxIndex = manager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            if (maxIndex <= 0) return
            val currentIndex = manager.getStreamVolume(AudioManager.STREAM_MUSIC)
            val safeCapIndex = ((maxIndex * clampedPercent) / 100).coerceIn(0, maxIndex)
            if (currentIndex > safeCapIndex) {
                manager.setStreamVolume(AudioManager.STREAM_MUSIC, safeCapIndex, 0)
            }
        }
    }
}
