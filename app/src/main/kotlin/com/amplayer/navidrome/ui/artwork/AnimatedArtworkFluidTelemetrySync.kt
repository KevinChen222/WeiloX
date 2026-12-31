package com.amplayer.navidrome.ui.artwork

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsGate
import com.amplayer.navidrome.core.designsystem.components.AnimatedArtworkTransitionMath
import com.amplayer.navidrome.core.designsystem.components.AnimatedArtworkTransitionPhase
import com.amplayer.navidrome.core.designsystem.diagnostics.ActiveBackdropOwner
import com.amplayer.navidrome.core.designsystem.diagnostics.ArtworkDiagnosticsBridge
import com.amplayer.navidrome.core.designsystem.theme.AnimatedArtworkEdgeSample
import com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkEligibilityInput
import com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkOwner
import com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkPlaybackPhase
import com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkPoolDecision
import com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkVideoPoolPolicy

/**
 * Resolves the canonical adaptive ARGB seed color for an active animated artwork melt backdrop,
 * prioritizing the resolved melt anchor color before raw edge/mood samples.
 */
internal fun resolveAnimatedBackdropSeedArgb(
    edgeSample: AnimatedArtworkEdgeSample?,
    primaryColor: Color?,
): Int {
    val primaryArgb = primaryColor?.toArgb()?.takeIf { it != 0 }
    if (primaryArgb != null) return primaryArgb
    val bottomArgb = edgeSample?.bottomEdgeColor?.toArgb()?.takeIf { it != 0 }
    if (bottomArgb != null) return bottomArgb
    return edgeSample?.overallMoodColor?.toArgb()?.takeIf { it != 0 } ?: 0
}

/**
 * Low-frequency active backdrop telemetry hook for animated artwork layers (`PLAYER` / `ALBUM`).
 * Writes a single atomic reference only when song/album/seed/visibility changes (0 per-frame cost),
 * and also mirrors into gated `ArtworkDiagnosticsBridge.recordFluidPipelineState` when active.
 */
@Composable
internal fun SyncAnimatedArtworkFluidTelemetry(
    owner: ActiveBackdropOwner,
    coverArtId: String?,
    seedArgb: Int,
    isAchromatic: Boolean,
    isActive: Boolean,
    pipeline: String = ArtworkDiagnosticsBridge.PIPELINE_ANIMATED_MELT_BACKDROP,
) {
    val slotToken = remember { Any() }
    DisposableEffect(slotToken, owner, coverArtId, seedArgb, isAchromatic, isActive, pipeline) {
        if (isActive && seedArgb != 0) {
            ArtworkDiagnosticsBridge.registerActiveBackdropSeed(
                owner = owner,
                coverArtId = coverArtId,
                seedArgb = seedArgb,
                pipeline = pipeline,
                isAchromatic = isAchromatic,
                token = slotToken,
            )
            if (DiagnosticsGate.isEnabled(DiagnosticsGate.BIT_ARTWORK_FLUID)) {
                ArtworkDiagnosticsBridge.recordFluidPipelineState(
                    pipeline = pipeline,
                    incomingProgress = 1f,
                    seedArgb = seedArgb,
                    coverArtId = coverArtId,
                )
            }
        } else {
            ArtworkDiagnosticsBridge.clearActiveBackdropSeed(owner, slotToken)
        }
        onDispose { ArtworkDiagnosticsBridge.clearActiveBackdropSeed(owner, slotToken) }
    }
}

/**
 * Frame-0 Now Playing live-handoff seed lookup that avoids redundant `TextureView.getBitmap()` GPU
 * readbacks: consumes an already-cached TTL handoff frame or RAM poster first, falling back to a
 * single live capture strictly when neither frame exists.
 */
internal fun resolveNowPlayingLiveHandoffSeed(
    liveHandoff: AnimatedArtworkLiveHandoffSlot,
    albumKey: String?,
    mediaUrl: String?,
    hasHolderFrame: Boolean,
    hasCachedPoster: Boolean,
): LiveAnimatedArtworkHandoffPayload? {
    if (hasHolderFrame) return null
    val nonBlocking = liveHandoff.peekFor(
        albumKey = albumKey,
        mediaUrl = mediaUrl,
        captureFrame = false,
    ) ?: return null
    if (nonBlocking.frameBitmap != null || hasCachedPoster) return nonBlocking
    return liveHandoff.peekFor(
        albumKey = albumKey,
        mediaUrl = mediaUrl,
        captureFrame = true,
    ) ?: nonBlocking
}

/**
 * Surface-host eligibility evaluator preventing an occluded `ALBUM` host from faking
 * `nowPlayingHasAsset = false` (which previously misreported `"no_asset"` instead of
 * `"occluded_by_now_playing"`).
 */
internal fun evaluateSurfaceHostEligibility(
    owner: AnimatedArtworkOwner,
    featureEnabled: Boolean,
    reduceMotionEnabled: Boolean,
    isAppForeground: Boolean,
    isScreenInteractive: Boolean,
    wifiOnlyEnabled: Boolean,
    isWifiConnected: Boolean,
    isVisible: Boolean,
    hasPlayableAsset: Boolean,
    isRemoteAsset: Boolean,
    isDiskCached: Boolean,
    nowPlayingExpanded: Boolean,
    isAudioPlaying: Boolean,
    isSubViewBlocking: Boolean,
): AnimatedArtworkPoolDecision {
    if (owner == AnimatedArtworkOwner.ALBUM && nowPlayingExpanded) {
        val reason = when {
            !featureEnabled -> AnimatedArtworkVideoPoolPolicy.REASON_SETTING_DISABLED
            reduceMotionEnabled -> AnimatedArtworkVideoPoolPolicy.REASON_REDUCE_MOTION
            !isAppForeground || !isScreenInteractive -> AnimatedArtworkVideoPoolPolicy.REASON_BACKGROUND_OR_SCREEN_OFF
            else -> AnimatedArtworkVideoPoolPolicy.REASON_OCCLUDED_BY_NOW_PLAYING
        }
        return AnimatedArtworkPoolDecision(
            activeOwner = AnimatedArtworkOwner.NONE,
            shouldDecode = false,
            pauseReason = reason,
            activeDecoderCount = 0,
        )
    }
    return AnimatedArtworkVideoPoolPolicy.evaluate(
        AnimatedArtworkEligibilityInput(
            featureEnabled = featureEnabled,
            reduceMotionEnabled = reduceMotionEnabled,
            isAppForeground = isAppForeground,
            isScreenInteractive = isScreenInteractive,
            wifiOnlyEnabled = wifiOnlyEnabled,
            isWifiConnected = isWifiConnected,
            albumDetailVisible = owner == AnimatedArtworkOwner.ALBUM && isVisible,
            albumDetailHasAsset = owner == AnimatedArtworkOwner.ALBUM && hasPlayableAsset,
            albumDetailIsRemoteAsset = owner == AnimatedArtworkOwner.ALBUM && isRemoteAsset,
            albumDetailIsDiskCached = owner == AnimatedArtworkOwner.ALBUM && isDiskCached,
            nowPlayingExpanded = owner == AnimatedArtworkOwner.PLAYER && isVisible,
            nowPlayingHasAsset = owner == AnimatedArtworkOwner.PLAYER && hasPlayableAsset,
            nowPlayingIsRemoteAsset = owner == AnimatedArtworkOwner.PLAYER && isRemoteAsset,
            nowPlayingIsDiskCached = owner == AnimatedArtworkOwner.PLAYER && isDiskCached,
            nowPlayingAudioPlaying = isAudioPlaying,
            nowPlayingSubViewBlocking = isSubViewBlocking,
        ),
    )
}

/**
 * Filters transient `"no_asset"` pause reasons while async `resolver.resolve()` is in flight and
 * preserves `ALBUM`'s `"occluded_by_now_playing"` reason when an expanded static `PLAYER` has no
 * dynamic asset over an occluded Album Detail layer.
 */
internal fun resolveSurfaceHostPublishedPauseReason(
    owner: AnimatedArtworkOwner,
    hasAsset: Boolean,
    isResolving: Boolean,
    decisionPauseReason: String?,
    currentBridgeLastPauseReason: String?,
    nowPlayingExpanded: Boolean,
): String? {
    if (isResolving && !hasAsset && decisionPauseReason == AnimatedArtworkVideoPoolPolicy.REASON_NO_ASSET) {
        return null
    }
    if (owner == AnimatedArtworkOwner.PLAYER &&
        !hasAsset &&
        nowPlayingExpanded &&
        decisionPauseReason == AnimatedArtworkVideoPoolPolicy.REASON_NO_ASSET &&
        currentBridgeLastPauseReason == AnimatedArtworkVideoPoolPolicy.REASON_OCCLUDED_BY_NOW_PLAYING
    ) {
        return null
    }
    return decisionPauseReason
}

internal fun shouldPreserveAnimatedVisualOnPause(
    owner: AnimatedArtworkOwner,
    prefsEnabled: Boolean,
    reduceMotion: Boolean,
    hasPlayableAsset: Boolean,
    hasCurrentDecoderError: Boolean,
    pauseReason: String?,
): Boolean = when (owner) {
    AnimatedArtworkOwner.ALBUM -> prefsEnabled && !reduceMotion && hasPlayableAsset && !hasCurrentDecoderError
    AnimatedArtworkOwner.PLAYER -> prefsEnabled && !reduceMotion && hasPlayableAsset &&
        !hasCurrentDecoderError && pauseReason != AnimatedArtworkVideoPoolPolicy.REASON_WIFI_ONLY_BLOCKED
    AnimatedArtworkOwner.NONE -> false
}

internal fun shouldRestorePausedPlayerHeldVisual(
    owner: AnimatedArtworkOwner,
    isVisible: Boolean,
    effectiveOwnerEligible: Boolean,
    preserveVisualOnPause: Boolean,
    hasAsset: Boolean,
    isCachedHit: Boolean,
    hasCachedPoster: Boolean,
    transitionPhase: AnimatedArtworkTransitionPhase,
    handoffProgress: Float,
    isAudioPlaying: Boolean = false,
): Boolean {
    if (owner != AnimatedArtworkOwner.PLAYER || !isVisible || effectiveOwnerEligible || !preserveVisualOnPause || !hasAsset) return false
    if (isCachedHit && !isAudioPlaying) return true
    return (isCachedHit || hasCachedPoster || transitionPhase == AnimatedArtworkTransitionPhase.PAUSED_FALLBACK) &&
        (transitionPhase == AnimatedArtworkTransitionPhase.PAUSED_FALLBACK || handoffProgress < AnimatedArtworkTransitionMath.COMPLETE_THRESHOLD)
}

internal fun AnimatedArtworkTransitionPhase.toPlaybackPhase(): AnimatedArtworkPlaybackPhase = when (this) {
    AnimatedArtworkTransitionPhase.IDLE -> AnimatedArtworkPlaybackPhase.IDLE
    AnimatedArtworkTransitionPhase.LOADING -> AnimatedArtworkPlaybackPhase.LOADING
    AnimatedArtworkTransitionPhase.HANDOFF -> AnimatedArtworkPlaybackPhase.HANDOFF
    AnimatedArtworkTransitionPhase.PLAYING -> AnimatedArtworkPlaybackPhase.PLAYING
    AnimatedArtworkTransitionPhase.PAUSED_FALLBACK -> AnimatedArtworkPlaybackPhase.PAUSED_FALLBACK
    AnimatedArtworkTransitionPhase.ERROR -> AnimatedArtworkPlaybackPhase.ERROR
}
