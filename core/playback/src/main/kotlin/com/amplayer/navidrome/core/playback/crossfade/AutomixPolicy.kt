package com.amplayer.navidrome.core.playback.crossfade

import com.amplayer.navidrome.core.model.AudioOutputBackendPreference
import com.amplayer.navidrome.core.model.CrossfadeMode
import com.amplayer.navidrome.core.model.MixerNegotiationStatus
import com.amplayer.navidrome.core.model.QueueSourceType
import com.amplayer.navidrome.core.model.RepeatMode
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.isPodcastEpisode
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.playback.usb.UsbExclusiveOutputBridge

/**
 * Reason why Automix / Crossfade was strictly bypassed or degraded to fallback.
 */
enum class AutomixDecisionReason {
    MODE_OFF,
    DIRECT_BYPASS,
    ANDROID14_BIT_PERFECT,
    EXTERNAL_SESSION_EQUALIZER,
    SLEEP_TIMER_BLOCKED,
    REPEAT_ONE,
    MISSING_TRACK,
    PODCAST_EXEMPT,
    SEQUENTIAL_ALBUM_GAPLESS,
    SAME_CUE_SOURCE_GAPLESS,
    SABR_STREAM_UNSUPPORTED,
    PREVIEW_CLIP_UNSUPPORTED,
    DRM_PROTECTED_SKIP_PCM,
    UNBUFFERED_OR_WEAK_NETWORK_SKIP_PCM,
    ACTIVE_FIXED,
    ACTIVE_AUTOMIX,
}

/**
 * Effective transition strategy returned by [AutomixPolicy.evaluate].
 */
sealed interface AutomixTransitionDecision {
    val reason: AutomixDecisionReason

    /** Native 0s gapless playback on the primary player (zero standby, zero PCM probe). */
    data class NativeGapless(
        override val reason: AutomixDecisionReason,
    ) : AutomixTransitionDecision

    /** Fixed-seconds logarithmic crossfade without PCM cue analysis or bass-swap. */
    data class FixedCrossfade(
        val durationSec: Int,
        override val reason: AutomixDecisionReason,
    ) : AutomixTransitionDecision

    /** Full content-aware Automix with PCM cue analysis, standby pre-position, and transient bass-swap. */
    data object AutomixEligible : AutomixTransitionDecision {
        override val reason: AutomixDecisionReason = AutomixDecisionReason.ACTIVE_AUTOMIX
    }
}

/**
 * Inputs to [AutomixPolicy.evaluate] capturing playback mode, output path, queue context,
 * stream security/transport type, and buffer readiness.
 */
data class AutomixPolicyInput(
    val mode: CrossfadeMode,
    val fixedCrossfadeDurationSec: Int,
    val currentSong: Song?,
    val nextSong: Song?,
    val isShuffleEnabled: Boolean,
    val repeatMode: RepeatMode = RepeatMode.OFF,
    val sourceType: QueueSourceType? = null,
    val directBypass: Boolean = false,
    val outputBackendPreference: AudioOutputBackendPreference = AudioOutputBackendPreference.AUTO,
    val activeMixerStatus: MixerNegotiationStatus = MixerNegotiationStatus.NOT_APPLICABLE,
    val hasSessionEqualizer: Boolean = false,
    val sleepTimerBlocksCrossfade: Boolean = false,
    val isCurrentOrNextSabr: Boolean = false,
    val isCurrentOrNextDrm: Boolean = false,
    val isCurrentOrNextPreview: Boolean = false,
    val isNextTrackBufferedForAnalysis: Boolean = true,
    val isWeakOrMeteredNetwork: Boolean = false,
)

/**
 * Pure JVM strict bypass and fallback decision matrix for 3-state Crossfade / Automix.
 */
object AutomixPolicy {

    fun isBitPerfectBypass(
        outputBackendPreference: AudioOutputBackendPreference,
        activeMixerStatus: MixerNegotiationStatus,
    ): Boolean = outputBackendPreference == AudioOutputBackendPreference.ANDROID14_BIT_PERFECT ||
        activeMixerStatus == MixerNegotiationStatus.BIT_PERFECT_ACTIVE ||
        UsbExclusiveOutputBridge.isDirectDsdOrDopActive

    fun evaluate(input: AutomixPolicyInput): AutomixTransitionDecision {
        if (input.mode == CrossfadeMode.OFF) {
            return AutomixTransitionDecision.NativeGapless(AutomixDecisionReason.MODE_OFF)
        }
        if (input.directBypass) {
            return AutomixTransitionDecision.NativeGapless(AutomixDecisionReason.DIRECT_BYPASS)
        }
        if (isBitPerfectBypass(input.outputBackendPreference, input.activeMixerStatus)) {
            return AutomixTransitionDecision.NativeGapless(AutomixDecisionReason.ANDROID14_BIT_PERFECT)
        }
        if (input.hasSessionEqualizer) {
            return AutomixTransitionDecision.NativeGapless(AutomixDecisionReason.EXTERNAL_SESSION_EQUALIZER)
        }
        if (input.sleepTimerBlocksCrossfade) {
            return AutomixTransitionDecision.NativeGapless(AutomixDecisionReason.SLEEP_TIMER_BLOCKED)
        }
        if (input.repeatMode == RepeatMode.ONE) {
            return AutomixTransitionDecision.NativeGapless(AutomixDecisionReason.REPEAT_ONE)
        }

        val current = input.currentSong
        val next = input.nextSong
        if (current == null || next == null) {
            return AutomixTransitionDecision.NativeGapless(AutomixDecisionReason.MISSING_TRACK)
        }
        if (input.sourceType == QueueSourceType.PODCAST ||
            current.isPodcastEpisode || next.isPodcastEpisode ||
            current.id.startsWith("ep_", ignoreCase = false) ||
            next.id.startsWith("ep_", ignoreCase = false)
        ) {
            return AutomixTransitionDecision.NativeGapless(AutomixDecisionReason.PODCAST_EXEMPT)
        }
        if (CrossfadePolicy.isSameCueSource(current, next)) {
            return AutomixTransitionDecision.NativeGapless(AutomixDecisionReason.SAME_CUE_SOURCE_GAPLESS)
        }
        if (CrossfadePolicy.shouldExemptAlbumTransition(current, next, input.isShuffleEnabled)) {
            return AutomixTransitionDecision.NativeGapless(AutomixDecisionReason.SEQUENTIAL_ALBUM_GAPLESS)
        }

        val clampedFixedSec = input.fixedCrossfadeDurationSec.coerceIn(
            PlaybackSettings.MIN_CROSSFADE_DURATION_SEC,
            PlaybackSettings.MAX_CROSSFADE_DURATION_SEC,
        )

        if (input.mode == CrossfadeMode.FIXED) {
            return if (clampedFixedSec > 0) {
                AutomixTransitionDecision.FixedCrossfade(
                    durationSec = clampedFixedSec,
                    reason = AutomixDecisionReason.ACTIVE_FIXED,
                )
            } else {
                AutomixTransitionDecision.NativeGapless(AutomixDecisionReason.MODE_OFF)
            }
        }

        // Mode == AUTOMIX: apply strict stream-security & buffer-readiness fallbacks (0 extra HTTP).
        if (input.isCurrentOrNextSabr) {
            return AutomixTransitionDecision.NativeGapless(AutomixDecisionReason.SABR_STREAM_UNSUPPORTED)
        }
        if (input.isCurrentOrNextPreview) {
            return AutomixTransitionDecision.NativeGapless(AutomixDecisionReason.PREVIEW_CLIP_UNSUPPORTED)
        }
        if (input.isCurrentOrNextDrm) {
            return if (clampedFixedSec > 0) {
                AutomixTransitionDecision.FixedCrossfade(
                    durationSec = clampedFixedSec,
                    reason = AutomixDecisionReason.DRM_PROTECTED_SKIP_PCM,
                )
            } else {
                AutomixTransitionDecision.NativeGapless(AutomixDecisionReason.DRM_PROTECTED_SKIP_PCM)
            }
        }
        if (!input.isNextTrackBufferedForAnalysis) {
            return if (clampedFixedSec > 0 && !input.isWeakOrMeteredNetwork) {
                AutomixTransitionDecision.FixedCrossfade(
                    durationSec = clampedFixedSec,
                    reason = AutomixDecisionReason.UNBUFFERED_OR_WEAK_NETWORK_SKIP_PCM,
                )
            } else {
                AutomixTransitionDecision.NativeGapless(AutomixDecisionReason.UNBUFFERED_OR_WEAK_NETWORK_SKIP_PCM)
            }
        }

        return AutomixTransitionDecision.AutomixEligible
    }
}
