package com.amplayer.navidrome.core.playback.dsp

import androidx.media3.common.Player
import com.amplayer.navidrome.core.model.DsdDeliveryMode
import com.amplayer.navidrome.core.model.MixerNegotiationStatus
import com.amplayer.navidrome.core.playback.PlaybackOutputRoutes
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.playback.usb.UsbExclusiveOutputBridge
import com.amplayer.navidrome.core.source.SourceCapabilities
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

internal enum class PlayPauseFadePhase { IDLE, PENDING_FADE_IN, FADING_IN, FADING_OUT }

/** Pure perceptual fade curves and proportional reversal duration helpers. */
internal object PlayPauseFadeMath {
    const val FRAME_STEP_MS: Long = 16L
    const val UNITY_THRESHOLD: Float = 0.999f
    const val SILENCE_THRESHOLD: Float = 0.001f

    fun fadeInGain(startGain: Float, progress: Float): Float {
        val s = startGain.coerceIn(0f, 1f)
        return (s + (1f - s) * sin(progress.coerceIn(0f, 1f) * (PI / 2.0)).toFloat()).coerceIn(0f, 1f)
    }

    fun fadeOutGain(startGain: Float, progress: Float): Float {
        val rem = 1f - progress.coerceIn(0f, 1f)
        return (startGain.coerceIn(0f, 1f) * rem * rem).coerceIn(0f, 1f)
    }

    fun scaleDurationMs(fullDurationMs: Int, fraction: Float): Int {
        val safe = fraction.coerceIn(0f, 1f)
        return if (safe <= SILENCE_THRESHOLD) 0 else (fullDurationMs * safe).roundToInt().coerceAtLeast(1)
    }
}

/**
 * Single gain owner for the primary player composing sleep timer, crossfade/focus, and
 * play/pause fade multipliers (`effectiveVolume = sleepTimerGain * crossfadeGain * playPauseFadeGain`).
 */
internal class PlayerGainCompositor(
    private val onVolumeApplied: (Float) -> Unit = {},
) {
    var sleepTimerGain: Float = 1f
        private set
    var crossfadeGain: Float = 1f
        private set
    var playPauseFadeGain: Float = 1f
        private set

    val effectiveGain: Float
        get() = sanitizeGain(sleepTimerGain * crossfadeGain * playPauseFadeGain)

    fun setSleepTimerGain(player: Player?, gain: Float): Float {
        sleepTimerGain = sanitizeGain(gain)
        return apply(player)
    }

    fun setCrossfadeGain(player: Player?, gain: Float): Float {
        crossfadeGain = sanitizeGain(gain)
        return apply(player)
    }

    fun setPlayPauseFadeGain(player: Player?, gain: Float): Float {
        playPauseFadeGain = sanitizeGain(gain)
        return apply(player)
    }

    fun resetCrossfadeGain(player: Player? = null, applyToPlayer: Boolean = false): Float {
        crossfadeGain = 1f
        return if (applyToPlayer) apply(player) else effectiveGain
    }

    fun resetAll(player: Player? = null, applyToPlayer: Boolean = false): Float {
        sleepTimerGain = 1f
        crossfadeGain = 1f
        playPauseFadeGain = 1f
        return if (applyToPlayer) apply(player) else 1f
    }

    private fun apply(player: Player?): Float {
        val composed = if (UsbExclusiveOutputBridge.isDirectDsdOrDopActive) 1f else effectiveGain
        player?.volume = composed
        onVolumeApplied(composed)
        return composed
    }

    private fun sanitizeGain(value: Float): Float =
        if (value.isFinite()) value.coerceIn(0f, 1f) else 1f
}

/** Evaluates whether play/pause fade must be bypassed for bit-perfect, DoP, or non-DSP streams. */
internal object PlayPauseFadeBypassPolicy {
    fun shouldBypass(
        settings: PlaybackSettings,
        sourceCapabilities: SourceCapabilities?,
        activeDsdDeliveryMode: DsdDeliveryMode?,
        isDopAllowedNow: Boolean = PlaybackOutputRoutes.isDopAllowedNow(),
        activeMixerStatus: MixerNegotiationStatus? = PlaybackOutputRoutes.currentTelemetrySnapshot()?.mixerStatus,
    ): Boolean {
        if (settings.directBypass) return true
        if (sourceCapabilities != null && (sourceCapabilities.isDelegatedDrm || !sourceCapabilities.supportsDsp)) return true
        if (isDopAllowedNow || activeDsdDeliveryMode == DsdDeliveryMode.DOP ||
            activeDsdDeliveryMode == DsdDeliveryMode.NATIVE_DSD ||
            UsbExclusiveOutputBridge.isDirectDsdOrDopActive
        ) return true
        return activeMixerStatus == MixerNegotiationStatus.BIT_PERFECT_ACTIVE
    }
}
