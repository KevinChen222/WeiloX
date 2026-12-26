package com.amplayer.navidrome.core.miniplayer

import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.staticCompositionLocalOf
import com.amplayer.navidrome.core.designsystem.components.AnimatedArtworkTallCardMorphMath

/**
 * Zero-recomposition provider indicating whether the active track has warm-cached full-bleed
 * dynamic artwork ready for unified tall-card MiniPlayer <-> Now Playing morphing.
 *
 * Defaults to `{ false }` so static-only tracks and standalone hosts remain untouched.
 */
val LocalMiniPlayerDynamicArtworkActiveProvider: ProvidableCompositionLocal<() -> Boolean> =
    staticCompositionLocalOf { { false } }

/**
 * Computes `[0f, 1f]` opacity for the MiniPlayer square cover artwork during MiniPlayer <-> Now
 * Playing container morphs:
 * - Static-only tracks (`dynamicArtworkActive == false`) or Lyrics/Queue compact-header anchors
 *   (`useCompactArtworkAnchor == true`) return `1f` unconditionally so existing flights stay intact.
 * - Expanding (`0f -> 1f`): keeps the `1:1` thumb opaque at launch and fades it out across
 *   `p in [0.20f, 0.58f]` as the expanding rounded `containerRect` reveals full-bleed dynamic art.
 * - Collapsing (`1f -> 0f`): keeps the static square suppressed (`0f`) while the tall rounded
 *   dynamic card shrinks, then fades the `1:1` thumb back in across `p in [0.30f, 0.04f]` into
 *   the resting MiniPlayer thumbnail slot.
 */
fun computeMiniPlayerDynamicArtworkAlpha(
    progress: Float,
    direction: MiniPlayerMorphDirection,
    dynamicArtworkActive: Boolean,
    useCompactArtworkAnchor: Boolean,
): Float {
    if (!dynamicArtworkActive || useCompactArtworkAnchor) return 1f
    val isOpening = direction == MiniPlayerMorphDirection.EXPANDING
    return AnimatedArtworkTallCardMorphMath.computeDynamicSharedCoverAlpha(
        openProgress = progress,
        dynamicBlend = 1f,
        isOpening = isOpening,
        isDraggingOrCanceling = false,
        isClosing = !isOpening,
    )
}

/**
 * Returns `true` when the floating static hero square drop shadow must be suppressed because
 * full-bleed dynamic artwork owns the expanding/collapsing tall rounded sheet container.
 */
fun shouldSuppressMiniPlayerHeroShadow(
    dynamicArtworkActive: Boolean,
    useCompactArtworkAnchor: Boolean,
): Boolean = dynamicArtworkActive && !useCompactArtworkAnchor
