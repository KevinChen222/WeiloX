package com.amplayer.navidrome.core.miniplayer

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.ImageBitmap
import com.amplayer.navidrome.core.designsystem.components.AnimatedArtworkTallCardMorphMath
import com.amplayer.navidrome.core.designsystem.theme.NowPlayingMeltGradientSpec
import com.amplayer.navidrome.core.designsystem.theme.VideoEdgeMargins

/**
 * Zero-recomposition provider indicating whether the active track has warm-cached full-bleed
 * dynamic artwork ready for unified tall-card MiniPlayer <-> Now Playing morphing.
 *
 * Defaults to `{ false }` so static-only tracks and standalone hosts remain untouched.
 */
val LocalMiniPlayerDynamicArtworkActiveProvider: ProvidableCompositionLocal<() -> Boolean> =
    staticCompositionLocalOf { { false } }

/**
 * Immutable warm-cached dynamic artwork payload supplied to [UnifiedMiniPlayerHost]'s Layer 2.5
 * tall-card morph so `:core:miniplayer` renders cover-matched poster frames and adaptive melt
 * gradients with zero Media3 or `:core:playback` dependency.
 */
@Immutable
data class MiniPlayerDynamicArtworkSnapshot(
    val posterBitmap: ImageBitmap?,
    val meltSpec: NowPlayingMeltGradientSpec?,
    val edgeMargins: VideoEdgeMargins = VideoEdgeMargins(),
    val videoAspectRatio: Float? = null,
    val isActive: Boolean = false,
)

/**
 * Session-level intent distinguishing fresh MiniPlayer -> Now Playing expands (which scale a
 * cached frame-0 poster and seek to `0ms` on settle) from collapses or drags starting from
 * fullscreen expanded (which freeze and carry the exact paused current frame).
 */
enum class MiniPlayerDynamicMorphIntent {
    /** Fresh expand from resting MiniPlayer -> request cached `firstFramePoster` (frame 0). */
    EXPAND_FROM_MINI,

    /** Collapse or drag started from fullscreen Now Playing -> pause & capture `pausedCurrentFrame`. */
    COLLAPSE_OR_DRAG_FROM_EXPANDED,
}

/**
 * Zero-recomposition provider supplying the active track's [MiniPlayerDynamicArtworkSnapshot] to
 * [UnifiedMiniPlayerHost]. Defaults to `{ null }` so static-only tracks and standalone hosts stay
 * on the standard static cover flight path.
 */
val LocalMiniPlayerDynamicArtworkSnapshotProvider: ProvidableCompositionLocal<() -> MiniPlayerDynamicArtworkSnapshot?> =
    staticCompositionLocalOf { { null } }

/**
 * Intent-aware zero-recomposition snapshot provider supplied to [UnifiedMiniPlayerHost]. When
 * non-null, takes precedence over [LocalMiniPlayerDynamicArtworkSnapshotProvider] so fresh expands
 * fetch `firstFramePoster` ([MiniPlayerDynamicMorphIntent.EXPAND_FROM_MINI]) while collapses and
 * drags from fullscreen freeze/fetch `pausedCurrentFrame`
 * ([MiniPlayerDynamicMorphIntent.COLLAPSE_OR_DRAG_FROM_EXPANDED]).
 *
 * Defaults to `null`, falling back transparently to [LocalMiniPlayerDynamicArtworkSnapshotProvider].
 */
val LocalMiniPlayerDynamicArtworkIntentSnapshotProvider:
    ProvidableCompositionLocal<((MiniPlayerDynamicMorphIntent) -> MiniPlayerDynamicArtworkSnapshot?)?> =
    staticCompositionLocalOf { null }

/**
 * Zero-recomposition opacity provider (`0f..1f`) consumed by Now Playing's settled backdrop layer
 * during MiniPlayer <-> Now Playing dynamic tall-card morphs so the settled backdrop fades in
 * smoothly behind emerging foreground controls while Layer 2.5 hands off onto the live decoder.
 *
 * Defaults to `{ 1f }` so standalone hosts and static tracks render at full opacity.
 */
val LocalMiniPlayerDynamicMorphBackdropAlphaProvider: ProvidableCompositionLocal<() -> Float> =
    staticCompositionLocalOf { { 1f } }

/**
 * Resolves the [MiniPlayerDynamicMorphIntent] for a MiniPlayer <-> Now Playing morph session from
 * the current sheet [direction], [isDragging], and [lastExpandOriginWasDragCancel] state.
 */
fun resolveMiniPlayerDynamicMorphIntent(
    direction: MiniPlayerMorphDirection,
    isDragging: Boolean = false,
    lastExpandOriginWasDragCancel: Boolean = false,
): MiniPlayerDynamicMorphIntent = when {
    direction == MiniPlayerMorphDirection.COLLAPSING ->
        MiniPlayerDynamicMorphIntent.COLLAPSE_OR_DRAG_FROM_EXPANDED
    lastExpandOriginWasDragCancel ->
        MiniPlayerDynamicMorphIntent.COLLAPSE_OR_DRAG_FROM_EXPANDED
    isDragging ->
        MiniPlayerDynamicMorphIntent.EXPAND_FROM_MINI
    else ->
        MiniPlayerDynamicMorphIntent.EXPAND_FROM_MINI
}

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

/**
 * Per-morph-session memo cache for [MiniPlayerDynamicArtworkSnapshot], [latchedIntent], and active
 * dynamic artwork status in [UnifiedMiniPlayerHost].
 *
 * Refreshes once when an active morph session begins (`isMorphActive` transitions `false -> true`),
 * or while active when track identity or provider references change — latching both `intent` and
 * `snapshot` across the entire drag + spring-back session so drag cancels never jump from
 * `pausedCurrentFrame` to `firstFramePoster`, and never firing collapse-freeze lookups while
 * settled (`isMorphActive == false`).
 */
internal class DynamicArtworkSessionCache {
    private var initialized: Boolean = false
    private var wasMorphActive: Boolean = false
    private var lastTrackKey: String? = null
    private var lastSnapshotProvider: (() -> MiniPlayerDynamicArtworkSnapshot?)? = null
    private var lastIntentSnapshotProvider: ((MiniPlayerDynamicMorphIntent) -> MiniPlayerDynamicArtworkSnapshot?)? = null
    private var lastActiveProvider: (() -> Boolean)? = null

    var snapshot: MiniPlayerDynamicArtworkSnapshot? = null
        private set
    var isDynamicActive: Boolean = false
        private set
    var latchedIntent: MiniPlayerDynamicMorphIntent = MiniPlayerDynamicMorphIntent.EXPAND_FROM_MINI
        private set

    fun resolve(
        isMorphActive: Boolean,
        trackKey: String?,
        snapshotProvider: () -> MiniPlayerDynamicArtworkSnapshot?,
        activeProvider: () -> Boolean,
        intent: MiniPlayerDynamicMorphIntent = MiniPlayerDynamicMorphIntent.EXPAND_FROM_MINI,
        intentSnapshotProvider: ((MiniPlayerDynamicMorphIntent) -> MiniPlayerDynamicArtworkSnapshot?)? = null,
    ): MiniPlayerDynamicArtworkSnapshot? {
        val sessionStarted = isMorphActive && !wasMorphActive
        val needsRefresh = isMorphActive && (
            !initialized ||
                sessionStarted ||
                lastTrackKey != trackKey ||
                lastSnapshotProvider !== snapshotProvider ||
                lastIntentSnapshotProvider !== intentSnapshotProvider ||
                lastActiveProvider !== activeProvider
            )
        if (needsRefresh) {
            initialized = true
            lastTrackKey = trackKey
            lastSnapshotProvider = snapshotProvider
            lastIntentSnapshotProvider = intentSnapshotProvider
            lastActiveProvider = activeProvider
            latchedIntent = intent
            val nextSnapshot = if (intentSnapshotProvider != null) {
                intentSnapshotProvider(latchedIntent)
            } else {
                snapshotProvider()
            }
            snapshot = nextSnapshot
            isDynamicActive = nextSnapshot?.isActive == true || activeProvider()
        }
        wasMorphActive = isMorphActive
        return snapshot
    }
}
