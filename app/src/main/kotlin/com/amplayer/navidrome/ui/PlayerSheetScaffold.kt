package com.amplayer.navidrome.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.util.lerp
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.motion.AmJellyPhysics
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPalette
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.miniplayer.MiniPlayerLongPressMenuCallbacks
import com.amplayer.navidrome.core.miniplayer.MiniPlayerMorphEngine
import com.amplayer.navidrome.core.miniplayer.MiniPlayerSharedTarget
import com.amplayer.navidrome.core.miniplayer.MiniPlayerSheetState
import com.amplayer.navidrome.core.miniplayer.MiniPlayerUiData
import com.amplayer.navidrome.core.miniplayer.UnifiedMiniPlayerHost
import com.amplayer.navidrome.core.miniplayer.rememberMiniPlayerSheetState
import com.amplayer.navidrome.debug.DebugEventRecorder

/**
 * Type alias bridging `:app` callers directly to the standalone `:core:miniplayer` state holder.
 */
typealias PlayerSheetState = MiniPlayerSheetState

/**
 * Compatibility facade forwarding sheet motion math directly to [MiniPlayerMorphEngine] in
 * `:core:miniplayer`.
 */
@Immutable
object PlayerSheetMotionMath {
    const val HERO_ARTWORK_REVEAL_PROGRESS: Float = MiniPlayerMorphEngine.HERO_ARTWORK_REVEAL_PROGRESS
    const val SHARED_ARTWORK_HANDOFF_PROGRESS: Float = MiniPlayerMorphEngine.SETTLED_HANDOFF_PROGRESS
    const val SHARED_ARTWORK_HIDE_LOW_PROGRESS: Float = MiniPlayerMorphEngine.SHARED_ARTWORK_HIDE_LOW_PROGRESS
    const val MINI_ARTWORK_REVEAL_PROGRESS: Float = MiniPlayerMorphEngine.MINI_ARTWORK_REVEAL_PROGRESS
    const val MINI_CHROME_FADE_END_PROGRESS: Float = MiniPlayerMorphEngine.MINI_CHROME_FADE_END_PROGRESS
    const val EXPANDED_KEEP_THRESHOLD: Float = MiniPlayerMorphEngine.EXPANDED_KEEP_THRESHOLD
    const val COLLAPSED_EXPAND_THRESHOLD: Float = MiniPlayerMorphEngine.COLLAPSED_EXPAND_THRESHOLD
    const val SETTLE_VELOCITY_THRESHOLD_DP: Float = MiniPlayerMorphEngine.SETTLE_VELOCITY_THRESHOLD_DP

    fun isSharedArtworkVisible(progress: Float, isDragging: Boolean): Boolean =
        MiniPlayerMorphEngine.isSharedArtworkVisible(progress, isDragging)

    fun isHeroArtworkVisible(progress: Float, hideForSubViewMorph: Boolean): Boolean =
        MiniPlayerMorphEngine.isHeroArtworkVisible(progress, hideForSubViewMorph)

    fun shouldExpandAfterDrag(
        progress: Float,
        dragStartedExpanded: Boolean,
        velocityYPxPerSec: Float,
        velocityThresholdPxPerSec: Float,
    ): Boolean = MiniPlayerMorphEngine.shouldExpandAfterDrag(
        progress = progress,
        dragStartedExpanded = dragStartedExpanded,
        velocityYPxPerSec = velocityYPxPerSec,
        velocityThresholdPxPerSec = velocityThresholdPxPerSec,
    )

    fun easeInCubic(value: Float): Float {
        val t = value.coerceIn(0f, 1f)
        return t * t * t
    }

    fun easeOutCubic(value: Float): Float = 1f - easeInCubic(1f - value.coerceIn(0f, 1f))

    fun smoothstep(value: Float): Float = AmJellyPhysics.smoothstep(value)

    fun miniChromeAlpha(progress: Float): Float =
        1f - smoothstep(progress / MINI_CHROME_FADE_END_PROGRESS)

    fun bottomDockUnderMorphAlpha(progress: Float): Float =
        MiniPlayerMorphEngine.bottomDockUnderMorphAlpha(progress)

    fun backgroundAlpha(progress: Float): Float = easeInCubic(progress / 0.99f)

    fun contentAlpha(progress: Float): Float = easeInCubic((progress - 0.30f) / 0.60f)

    fun unifiedContentRevealAlpha(progress: Float): Float =
        MiniPlayerMorphEngine.unifiedContentRevealAlpha(progress)

    fun artworkCenterProgress(progress: Float): Pair<Float, Float> {
        val p = progress.coerceIn(0f, 1f)
        val s = smoothstep(p)
        val xProgress = lerp(s, easeOutCubic(p), 0.46f)
        val warpedY = p * (0.72f + 0.28f * p)
        val yProgress = lerp(smoothstep(warpedY), p, 0.22f)
        return xProgress to yProgress
    }

    fun artworkScaleProgress(progress: Float): Float {
        val p = progress.coerceIn(0f, 1f)
        val outQuad = 1f - (1f - p) * (1f - p)
        return lerp(smoothstep(p), outQuad, 0.35f)
    }

    typealias SharedArtworkTarget = MiniPlayerSharedTarget

    fun resolveSharedArtworkTarget(
        useCompactArtworkAnchor: Boolean,
        compactArtworkBounds: Rect?,
        resolvedHeroRect: Rect,
        isPlaying: Boolean,
    ): SharedArtworkTarget? = MiniPlayerMorphEngine.resolveSharedArtworkTarget(
        useCompactArtworkAnchor = useCompactArtworkAnchor,
        compactArtworkBounds = compactArtworkBounds,
        resolvedHeroRect = resolvedHeroRect,
        isPlaying = isPlaying,
    )

    fun containerCornerRadiusPx(
        sourceRadiusPx: Float,
        screenRadiusPx: Float,
        progress: Float,
    ): Float {
        val p = progress.coerceIn(0f, 1f)
        if (p >= SHARED_ARTWORK_HANDOFF_PROGRESS) return 0f
        return lerp(sourceRadiusPx.coerceAtLeast(0f), screenRadiusPx.coerceAtLeast(0f), p)
    }
}

@Composable
fun rememberPlayerSheetState(): PlayerSheetState = rememberMiniPlayerSheetState { message ->
    DebugEventRecorder.log("PLAYER_SHEET", message)
}

@Composable
fun PlayerSheetOverlay(
    sheetState: PlayerSheetState,
    enabled: Boolean,
    sharedCoverRequest: SubsonicCoverRequest?,
    sharedCoverTitle: String?,
    miniPlayerArtworkBounds: Rect?,
    heroArtworkBounds: Rect?,
    isPlaying: Boolean = true,
    compactArtworkBounds: Rect? = null,
    useCompactArtworkAnchor: Boolean = false,
    interceptBackForSubView: Boolean = false,
    miniContainerBounds: Rect? = null,
    miniPlayerArtist: String? = null,
    ambientPalette: ArtworkPalette? = null,
    backdrop: LiquidBackdrop? = LocalLiquidBackdrop.current,
    miniPlayerData: MiniPlayerUiData? = null,
    compactMode: Boolean = false,
    backdropDarknessProvider: () -> Float? = { null },
    longPressMenuCallbacks: MiniPlayerLongPressMenuCallbacks? = null,
    isOccludedByModal: Boolean = false,
    modifier: Modifier = Modifier,
    content: @Composable (expandProgress: () -> Float, isExpanded: Boolean) -> Unit,
) {
    UnifiedMiniPlayerHost(
        sheetState = sheetState,
        enabled = enabled,
        sharedCoverRequest = sharedCoverRequest,
        sharedCoverTitle = sharedCoverTitle,
        miniPlayerArtworkBounds = miniPlayerArtworkBounds,
        heroArtworkBounds = heroArtworkBounds,
        isPlaying = isPlaying,
        compactArtworkBounds = compactArtworkBounds,
        useCompactArtworkAnchor = useCompactArtworkAnchor,
        interceptBackForSubView = interceptBackForSubView,
        miniContainerBounds = miniContainerBounds,
        miniPlayerArtist = miniPlayerArtist,
        ambientPalette = ambientPalette,
        backdrop = backdrop,
        miniPlayerData = miniPlayerData,
        compactMode = compactMode,
        backdropDarknessProvider = backdropDarknessProvider,
        longPressMenuCallbacks = longPressMenuCallbacks,
        isOccludedByModal = isOccludedByModal,
        modifier = modifier,
        content = content,
    )
}
