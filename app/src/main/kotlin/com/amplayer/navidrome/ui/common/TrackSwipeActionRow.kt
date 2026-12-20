package com.amplayer.navidrome.ui.common

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidatePlacement
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.contextmenu.AmContextMenuState
import com.amplayer.navidrome.core.contextmenu.LocalAmContextMenuState
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.components.rememberAmHaptics
import com.amplayer.navidrome.core.designsystem.mochi.LocalWeiloToastController
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.WeiloToastController
import com.amplayer.navidrome.core.designsystem.mochi.rememberWeiloMochiIcon
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.LocalAmMotionConfig
import com.amplayer.navidrome.core.liquidmenu.LiquidMenuDragSession
import com.amplayer.navidrome.core.liquidmenu.LocalLiquidMenuDragSession
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.data.TrackSwipeAction
import com.amplayer.navidrome.ui.playlists.LocalPlaylistActions
import kotlin.math.abs
import kotlin.math.min
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * G2 continuous clip shape (`AmShapes.ContextMenuInner`, `22.dp`) applied to the sliding track row
 * only while actively dragged, matching the floating swipe capsule tile's curvature.
 */
private val TrackSwipeActiveRowShape: Shape
    get() = AmShapes.ContextMenuInner

/**
 * User-configured bidirectional track swipe actions propagated via [LocalTrackSwipeConfig] so
 * every list screen inherits preference changes without per-screen parameter threading.
 */
@Immutable
data class TrackSwipeConfig(
    val rightAction: TrackSwipeAction = TrackSwipeAction.DefaultRight,
    val leftAction: TrackSwipeAction = TrackSwipeAction.DefaultLeft,
) {
    companion object {
        val Default: TrackSwipeConfig = TrackSwipeConfig()
    }
}

internal val LocalTrackSwipeConfig = staticCompositionLocalOf { TrackSwipeConfig.Default }

/**
 * Pure gesture arbitration, rubber-band mapping, floating capsule tile geometry, and threshold
 * state machine for configurable bidirectional track row swipe actions:
 * - Default swipe right (`offsetX > 0`): Play Next (`AmIcons.PlayNextQueue`)
 * - Default swipe left (`offsetX < 0`): Play Later (`AmIcons.PlayLaterQueue`)
 */
internal object TrackSwipeActionMath {
    const val LEFT_EDGE_GUARD_DP: Float = 24f
    const val TRIGGER_THRESHOLD_DP: Float = 72f
    const val ACTION_SLOT_WIDTH_DP: Float = 68f
    const val MAX_OVERSWIPE_DP: Float = 36f
    const val ICON_SIZE_DP: Float = 22f
    const val TILE_OUTER_INSET_DP: Float = 10f
    const val TILE_ROW_GAP_DP: Float = 8f
    const val TILE_VERTICAL_INSET_DP: Float = 5f
    const val TILE_MAX_HEIGHT_DP: Float = 46f
    const val TILE_REVEAL_DEADZONE_DP: Float = 4f
    const val SLIDING_ROW_CORNER_RADIUS_DP: Float = 22f
    const val SLIDING_ROW_VERTICAL_INSET_DP: Float = 2f
    const val HORIZONTAL_LOCK_RATIO: Float = HorizontalSwipeLock.HORIZONTAL_LOCK_RATIO
    const val SWIPE_SPRING_DAMPING: Float = 0.82f
    const val SWIPE_SPRING_STIFFNESS: Float = 480f

    /** Trigger fill color (`#626FFE`) for the Play Next floating capsule tile. */
    val PLAY_NEXT_TILE_COLOR: Color = Color(0xFF626FFE)

    /** Trigger fill color (`#FF9F0A`) for the Play Later / Add to Queue End floating capsule tile. */
    val PLAY_LATER_TILE_COLOR: Color = Color(0xFFFF9F0A)

    /** Trigger fill color (`#FA2D48`) for the Toggle Favorite floating capsule tile. */
    val FAVORITE_TILE_COLOR: Color = Color(0xFFFA2D48)

    /** Trigger fill color (`#34C759`) for the Add to Playlist floating capsule tile. */
    val ADD_TO_PLAYLIST_TILE_COLOR: Color = Color(0xFF34C759)

    /** Trigger fill color (`#007AFF`) for the Save Offline floating capsule tile. */
    val DOWNLOAD_OFFLINE_TILE_COLOR: Color = Color(0xFF007AFF)

    /** High-contrast foreground icon tint inside the armed floating capsule tile. */
    val TRIGGER_ICON_COLOR: Color = Color.White

    enum class SwipeDirection {
        NONE,
        PLAY_NEXT,
        PLAY_LATER,
    }

    /**
     * Resolves the armed floating capsule tile fill color for the given swipe [direction].
     */
    fun resolveArmedTileColor(direction: SwipeDirection): Color = when (direction) {
        SwipeDirection.PLAY_NEXT -> PLAY_NEXT_TILE_COLOR
        SwipeDirection.PLAY_LATER -> PLAY_LATER_TILE_COLOR
        SwipeDirection.NONE -> Color.Transparent
    }

    /**
     * Resolves the armed floating capsule tile fill color for a configured [TrackSwipeAction].
     */
    fun resolveArmedTileColor(
        action: TrackSwipeAction,
        playNextOverride: Color = PLAY_NEXT_TILE_COLOR,
        playLaterOverride: Color = PLAY_LATER_TILE_COLOR,
    ): Color = when (action) {
        TrackSwipeAction.PLAY_NEXT -> playNextOverride
        TrackSwipeAction.PLAY_LATER -> playLaterOverride
        TrackSwipeAction.TOGGLE_FAVORITE -> FAVORITE_TILE_COLOR
        TrackSwipeAction.ADD_TO_PLAYLIST -> ADD_TO_PLAYLIST_TILE_COLOR
        TrackSwipeAction.DOWNLOAD_OFFLINE -> DOWNLOAD_OFFLINE_TILE_COLOR
        TrackSwipeAction.NONE -> Color.Transparent
    }

    /**
     * Resolves the dynamic vector icon for a configured [TrackSwipeAction].
     * Reflects [isStarred] for [TrackSwipeAction.TOGGLE_FAVORITE] and returns `null` for [TrackSwipeAction.NONE].
     */
    fun resolveActionIcon(
        action: TrackSwipeAction,
        isStarred: Boolean = false,
        downloadIcon: ImageVector = AmIcons.AddCircleFilled,
    ): ImageVector? = when (action) {
        TrackSwipeAction.PLAY_NEXT -> AmIcons.PlayNextQueue
        TrackSwipeAction.PLAY_LATER -> AmIcons.PlayLaterQueue
        TrackSwipeAction.TOGGLE_FAVORITE -> if (isStarred) AmIcons.StarFilled else AmIcons.StarOutline
        TrackSwipeAction.ADD_TO_PLAYLIST -> AmIcons.PlaylistAdd
        TrackSwipeAction.DOWNLOAD_OFFLINE -> downloadIcon
        TrackSwipeAction.NONE -> null
    }

    /** Resolves the localized Settings & accessibility label string resource for [action]. */
    @StringRes
    fun resolveActionLabelRes(action: TrackSwipeAction): Int = when (action) {
        TrackSwipeAction.PLAY_NEXT -> R.string.swipe_action_play_next
        TrackSwipeAction.PLAY_LATER -> R.string.swipe_action_play_later
        TrackSwipeAction.TOGGLE_FAVORITE -> R.string.swipe_action_toggle_favorite
        TrackSwipeAction.ADD_TO_PLAYLIST -> R.string.swipe_action_add_to_playlist
        TrackSwipeAction.DOWNLOAD_OFFLINE -> R.string.swipe_action_download_offline
        TrackSwipeAction.NONE -> R.string.swipe_action_none
    }

    /**
     * Resolves the Dynamic Island confirmation Toast title resource for [action], or `null` when
     * the action opens its own modal flow (such as Add to Playlist) or is disabled.
     */
    @StringRes
    fun resolveActionToastRes(
        action: TrackSwipeAction,
        isStarredBeforeToggle: Boolean = false,
    ): Int? = when (action) {
        TrackSwipeAction.PLAY_NEXT -> R.string.bm_toast_added_play_next
        TrackSwipeAction.PLAY_LATER -> R.string.bm_toast_added_play_later
        TrackSwipeAction.TOGGLE_FAVORITE ->
            if (isStarredBeforeToggle) R.string.bm_toast_unfavorited else R.string.bm_toast_favorited
        TrackSwipeAction.ADD_TO_PLAYLIST -> null
        TrackSwipeAction.DOWNLOAD_OFFLINE -> R.string.swipe_toast_download_started
        TrackSwipeAction.NONE -> null
    }

    /** Maps a swipe [direction] (`PLAY_NEXT` = right, `PLAY_LATER` = left) to the configured action. */
    fun resolveConfiguredAction(
        direction: SwipeDirection,
        config: TrackSwipeConfig,
    ): TrackSwipeAction = when (direction) {
        SwipeDirection.PLAY_NEXT -> config.rightAction
        SwipeDirection.PLAY_LATER -> config.leftAction
        SwipeDirection.NONE -> TrackSwipeAction.NONE
    }

    /**
     * Returns `true` when [action] is enabled and executable for the current track & source.
     * Gracefully disables swipe in directions bound to [TrackSwipeAction.NONE], local tracks when
     * bound to [TrackSwipeAction.DOWNLOAD_OFFLINE], or missing callbacks.
     */
    fun isActionAvailable(
        action: TrackSwipeAction,
        hasPlayNext: Boolean,
        hasPlayLater: Boolean,
        hasToggleFavorite: Boolean,
        hasAddToPlaylist: Boolean,
        hasDownloadOffline: Boolean,
        isLocalFolderSong: Boolean = false,
        isDownloadSupported: Boolean = true,
    ): Boolean = when (action) {
        TrackSwipeAction.PLAY_NEXT -> hasPlayNext
        TrackSwipeAction.PLAY_LATER -> hasPlayLater
        TrackSwipeAction.TOGGLE_FAVORITE -> hasToggleFavorite
        TrackSwipeAction.ADD_TO_PLAYLIST -> hasAddToPlaylist
        TrackSwipeAction.DOWNLOAD_OFFLINE -> hasDownloadOffline && !isLocalFolderSong && isDownloadSupported
        TrackSwipeAction.NONE -> false
    }

    enum class GestureLockDecision {
        UNDECIDED,
        LOCK_HORIZONTAL,
        YIELD,
    }

    @Immutable
    data class RevealVisuals(
        val iconAlpha: Float,
        val iconScale: Float,
        val iconTranslationXPx: Float,
        val isArmed: Boolean,
    )

    @Immutable
    data class TileGeometry(
        val leftPx: Float,
        val topPx: Float,
        val widthPx: Float,
        val heightPx: Float,
        val cornerRadiusPx: Float,
        val tileAlpha: Float,
        val iconAlpha: Float,
        val iconScale: Float,
        val isVisible: Boolean,
    ) {
        val rightPx: Float get() = leftPx + widthPx
        val centerX: Float get() = leftPx + widthPx * 0.5f
        val centerY: Float get() = topPx + heightPx * 0.5f
    }

    private val HIDDEN_TILE_GEOMETRY = TileGeometry(
        leftPx = 0f,
        topPx = 0f,
        widthPx = 0f,
        heightPx = 0f,
        cornerRadiusPx = 0f,
        tileAlpha = 0f,
        iconAlpha = 0f,
        iconScale = 0.62f,
        isVisible = false,
    )

    /**
     * Returns `true` when an enclosing Liquid Menu or context menu owns the active gesture or
     * overlay, so horizontal track swipe yields before locking in `PointerEventPass.Initial`.
     */
    fun shouldYieldToMenuInteraction(
        isContextMenuVisible: Boolean,
        isLiquidMenuDragging: Boolean,
        isLiquidMenuOverlayVisible: Boolean,
    ): Boolean = isContextMenuVisible || isLiquidMenuDragging || isLiquidMenuOverlayVisible

    /**
     * Arbitrates between horizontal track swipe, vertical list scrolling, and left-edge system/page
     * back gestures (`downX < leftEdgeGuardPx` always yields right-swipes to navigation).
     */
    fun evaluateGestureLock(
        downX: Float,
        leftEdgeGuardPx: Float,
        totalDxPx: Float,
        totalDyPx: Float,
        touchSlopPx: Float,
        enablePlayNext: Boolean,
        enablePlayLater: Boolean,
    ): GestureLockDecision = when (
        HorizontalSwipeLock.evaluateGestureLock(
            totalDxPx = totalDxPx,
            totalDyPx = totalDyPx,
            touchSlopPx = touchSlopPx,
            allowRightSwipe = enablePlayNext,
            allowLeftSwipe = enablePlayLater,
            downX = downX,
            leftEdgeGuardPx = leftEdgeGuardPx,
        )
    ) {
        HorizontalSwipeLock.Decision.UNDECIDED -> GestureLockDecision.UNDECIDED
        HorizontalSwipeLock.Decision.LOCK_HORIZONTAL -> GestureLockDecision.LOCK_HORIZONTAL
        HorizontalSwipeLock.Decision.YIELD -> GestureLockDecision.YIELD
    }

    fun initialDragDeltaAfterLock(
        totalDxPx: Float,
        touchSlopPx: Float,
    ): Float = HorizontalSwipeLock.initialDragDeltaAfterLock(
        totalDxPx = totalDxPx,
        touchSlopPx = touchSlopPx,
    )

    /**
     * Maps raw horizontal drag displacement into finger-locked visual translation with 1:1 tracking
     * inside `[-triggerThresholdPx, +triggerThresholdPx]` and smooth asymptotic damping beyond it.
     */
    fun mapRawOffsetToVisualPx(
        rawOffsetPx: Float,
        triggerThresholdPx: Float,
        maxOverswipePx: Float,
        enablePlayNext: Boolean,
        enablePlayLater: Boolean,
    ): Float {
        if (!rawOffsetPx.isFinite() || !triggerThresholdPx.isFinite() || triggerThresholdPx <= 0f) {
            return 0f
        }
        if (rawOffsetPx > 0f && !enablePlayNext) return 0f
        if (rawOffsetPx < 0f && !enablePlayLater) return 0f

        val absRaw = abs(rawOffsetPx)
        if (absRaw <= triggerThresholdPx) return rawOffsetPx

        val safeOverswipe = if (maxOverswipePx.isFinite()) maxOverswipePx.coerceAtLeast(0f) else 0f
        val dampedMagnitude = if (safeOverswipe <= 0f) {
            triggerThresholdPx
        } else {
            val excess = absRaw - triggerThresholdPx
            triggerThresholdPx + safeOverswipe * (excess / (excess + safeOverswipe * 1.8f))
        }
        return if (rawOffsetPx > 0f) dampedMagnitude else -dampedMagnitude
    }

    /**
     * Evaluates which swipe action is currently armed (or would fire on release).
     * Sliding past threshold and retreating back inside threshold cleanly disarms (`NONE`).
     */
    fun evaluateArmedDirection(
        offsetPx: Float,
        triggerThresholdPx: Float,
    ): SwipeDirection {
        if (!offsetPx.isFinite() || !triggerThresholdPx.isFinite() || triggerThresholdPx <= 0f) {
            return SwipeDirection.NONE
        }
        return when {
            offsetPx >= triggerThresholdPx -> SwipeDirection.PLAY_NEXT
            offsetPx <= -triggerThresholdPx -> SwipeDirection.PLAY_LATER
            else -> SwipeDirection.NONE
        }
    }

    fun computeRevealVisuals(
        offsetPx: Float,
        triggerThresholdPx: Float,
        direction: SwipeDirection,
    ): RevealVisuals {
        if (!offsetPx.isFinite() || !triggerThresholdPx.isFinite() || triggerThresholdPx <= 0f) {
            return RevealVisuals(
                iconAlpha = 0f,
                iconScale = 0.76f,
                iconTranslationXPx = 0f,
                isArmed = false,
            )
        }
        val activeTravel = when (direction) {
            SwipeDirection.PLAY_NEXT -> offsetPx.coerceAtLeast(0f)
            SwipeDirection.PLAY_LATER -> (-offsetPx).coerceAtLeast(0f)
            SwipeDirection.NONE -> 0f
        }
        if (activeTravel <= 0f) {
            return RevealVisuals(
                iconAlpha = 0f,
                iconScale = 0.76f,
                iconTranslationXPx = 0f,
                isArmed = false,
            )
        }
        val progress = (activeTravel / triggerThresholdPx).coerceIn(0f, 1f)
        val alpha = ((progress - 0.14f) / 0.62f).coerceIn(0f, 1f)
        val scale = 0.78f + 0.22f * progress
        val shiftMag = (1f - progress) * (triggerThresholdPx * 0.18f)
        val shiftX = when (direction) {
            SwipeDirection.PLAY_NEXT -> -shiftMag
            SwipeDirection.PLAY_LATER -> shiftMag
            SwipeDirection.NONE -> 0f
        }
        return RevealVisuals(
            iconAlpha = alpha,
            iconScale = scale,
            iconTranslationXPx = shiftX,
            isArmed = activeTravel >= triggerThresholdPx,
        )
    }

    /**
     * Computes the floating rounded capsule tile frame and centered icon transform for the active
     * swipe displacement.
     *
     * Mirrors Mochi's capsule swipe geometry: emerges cleanly past [revealDeadzonePx] as a compact
     * circle, grows seamlessly to full tile height (`min(rowHeight - 2*vInset, maxTileHeight)`),
     * and elongates horizontally into a capsule pill (`cornerRadius = height / 2`) while preserving
     * symmetric outer inset and breathing gap next to the sliding row.
     */
    fun computeTileGeometry(
        offsetPx: Float,
        rowWidthPx: Float,
        rowHeightPx: Float,
        triggerThresholdPx: Float,
        outerInsetPx: Float,
        rowGapPx: Float,
        verticalInsetPx: Float,
        maxTileHeightPx: Float,
        iconSizePx: Float,
        revealDeadzonePx: Float,
        direction: SwipeDirection,
    ): TileGeometry {
        if (
            !offsetPx.isFinite() ||
            !rowWidthPx.isFinite() ||
            !rowHeightPx.isFinite() ||
            !triggerThresholdPx.isFinite() ||
            rowWidthPx <= 0f ||
            rowHeightPx <= 0f ||
            triggerThresholdPx <= 0f
        ) {
            return HIDDEN_TILE_GEOMETRY
        }

        val safeDeadzone = if (revealDeadzonePx.isFinite()) revealDeadzonePx.coerceAtLeast(0f) else 0f
        val activeTravel = when (direction) {
            SwipeDirection.PLAY_NEXT -> offsetPx.coerceAtLeast(0f)
            SwipeDirection.PLAY_LATER -> (-offsetPx).coerceAtLeast(0f)
            SwipeDirection.NONE -> 0f
        }.coerceAtMost(rowWidthPx)
        if (activeTravel <= safeDeadzone) {
            return HIDDEN_TILE_GEOMETRY
        }

        val safeVInset = if (verticalInsetPx.isFinite()) {
            verticalInsetPx.coerceIn(0f, rowHeightPx * 0.4f)
        } else {
            0f
        }
        val rawFullHeight = (rowHeightPx - 2f * safeVInset).coerceAtLeast(0f)
        val fullHeight = if (maxTileHeightPx.isFinite() && maxTileHeightPx > 0f) {
            min(rawFullHeight, maxTileHeightPx)
        } else {
            rawFullHeight
        }
        if (fullHeight <= 1f) {
            return HIDDEN_TILE_GEOMETRY
        }

        val safeOuter = if (outerInsetPx.isFinite()) outerInsetPx.coerceAtLeast(0f) else 0f
        val safeGap = if (rowGapPx.isFinite()) rowGapPx.coerceAtLeast(0f) else 0f
        val marginRampSpan = (safeOuter + safeGap + fullHeight * 0.36f).coerceAtLeast(1f)
        val marginProgress = (activeTravel / marginRampSpan).coerceIn(0f, 1f)
        val effectiveOuter = safeOuter * marginProgress
        val effectiveGap = safeGap * marginProgress

        val tileWidth = (activeTravel - effectiveOuter - effectiveGap).coerceAtLeast(0f)
        if (tileWidth <= 1f) {
            return HIDDEN_TILE_GEOMETRY
        }

        val tileHeight = min(fullHeight, tileWidth)
        val cornerRadiusPx = tileHeight * 0.5f
        val leftPx = when (direction) {
            SwipeDirection.PLAY_NEXT -> effectiveOuter
            SwipeDirection.PLAY_LATER -> (rowWidthPx - effectiveOuter - tileWidth).coerceAtLeast(0f)
            SwipeDirection.NONE -> 0f
        }
        val topPx = (rowHeightPx - tileHeight) * 0.5f

        val tileAlphaRampEnd = (triggerThresholdPx * 0.25f).coerceAtLeast(safeDeadzone + 1f)
        val tileAlpha = ((activeTravel - safeDeadzone) / (tileAlphaRampEnd - safeDeadzone)).coerceIn(0f, 1f)

        val safeIcon = if (iconSizePx.isFinite() && iconSizePx > 0f) iconSizePx else 1f
        val iconStartWidth = safeIcon * 0.95f
        val iconFullWidth = (safeIcon * 1.75f).coerceAtLeast(iconStartWidth + 1f)
        val iconProgress = ((tileWidth - iconStartWidth) / (iconFullWidth - iconStartWidth)).coerceIn(0f, 1f)
        val maxSafeIconScale = (tileHeight * 0.78f / safeIcon).coerceIn(0.35f, 1f)
        val iconScale = (0.62f + 0.38f * iconProgress).coerceAtMost(maxSafeIconScale)

        return TileGeometry(
            leftPx = leftPx,
            topPx = topPx,
            widthPx = tileWidth,
            heightPx = tileHeight,
            cornerRadiusPx = cornerRadiusPx,
            tileAlpha = tileAlpha,
            iconAlpha = iconProgress,
            iconScale = iconScale,
            isVisible = true,
        )
    }

    /**
     * Resolves a neutral translucent capsule surface for the unarmed drag state based on
     * [idleIconTint] polarity so the tile stays crisp over Light, Dark, OLED, and tinted backdrops.
     */
    fun resolveIdleTileColor(idleIconTint: Color): Color =
        if (idleIconTint.luminance() > 0.5f) {
            Color.White.copy(alpha = 0.14f)
        } else {
            Color.Black.copy(alpha = 0.08f)
        }

    /**
     * Resolves the subtle elevated rounded highlight behind the sliding track row while swiping.
     */
    fun resolveSlidingRowHighlightColor(idleIconTint: Color): Color =
        if (idleIconTint.luminance() > 0.5f) {
            Color.White.copy(alpha = 0.08f)
        } else {
            Color.Black.copy(alpha = 0.05f)
        }

    /**
     * Ramps the sliding row highlight smoothly from `0f` at rest to `1f` by 45% of threshold.
     */
    fun computeSlidingRowSurfaceAlpha(
        offsetPx: Float,
        triggerThresholdPx: Float,
    ): Float {
        if (!offsetPx.isFinite() || !triggerThresholdPx.isFinite() || triggerThresholdPx <= 0f) {
            return 0f
        }
        val travel = abs(offsetPx)
        if (travel <= 0.5f) return 0f
        return (travel / (triggerThresholdPx * 0.45f)).coerceIn(0f, 1f)
    }

    /**
     * Executes the triggered swipe queue callback and emits a single Dynamic Island confirmation
     * toast when [showToast] is enabled. Returns `true` when an action was dispatched.
     */
    fun dispatchTriggeredAction(
        direction: SwipeDirection,
        onPlayNext: (() -> Unit)?,
        onPlayLater: (() -> Unit)?,
        toastController: WeiloToastController?,
        playNextToastTitle: String,
        playLaterToastTitle: String,
        toastSubtitle: String? = null,
        showToast: Boolean = true,
    ): Boolean = when (direction) {
        SwipeDirection.PLAY_NEXT -> {
            val callback = onPlayNext ?: return false
            callback.invoke()
            if (showToast) {
                toastController?.showSuccess(
                    title = playNextToastTitle,
                    subtitle = toastSubtitle,
                )
            }
            true
        }
        SwipeDirection.PLAY_LATER -> {
            val callback = onPlayLater ?: return false
            callback.invoke()
            if (showToast) {
                toastController?.showSuccess(
                    title = playLaterToastTitle,
                    subtitle = toastSubtitle,
                )
            }
            true
        }
        SwipeDirection.NONE -> false
    }

    /**
     * Executes the configured [TrackSwipeAction] for [direction] and emits a single Dynamic Island
     * confirmation toast when [showToast] is enabled and [toastTitleForAction] yields a title.
     */
    fun dispatchConfiguredAction(
        direction: SwipeDirection,
        config: TrackSwipeConfig,
        onPlayNext: (() -> Unit)?,
        onPlayLater: (() -> Unit)?,
        onToggleFavorite: (() -> Unit)? = null,
        onAddToPlaylist: (() -> Unit)? = null,
        onDownloadOffline: (() -> Unit)? = null,
        isLocalFolderSong: Boolean = false,
        isDownloadSupported: Boolean = true,
        toastController: WeiloToastController? = null,
        toastTitleForAction: (TrackSwipeAction) -> String? = { null },
        toastSubtitle: String? = null,
        showToast: Boolean = true,
    ): Boolean {
        val action = resolveConfiguredAction(direction, config)
        val available = isActionAvailable(
            action = action,
            hasPlayNext = onPlayNext != null,
            hasPlayLater = onPlayLater != null,
            hasToggleFavorite = onToggleFavorite != null,
            hasAddToPlaylist = onAddToPlaylist != null,
            hasDownloadOffline = onDownloadOffline != null,
            isLocalFolderSong = isLocalFolderSong,
            isDownloadSupported = isDownloadSupported,
        )
        if (!available) return false

        val callback = when (action) {
            TrackSwipeAction.PLAY_NEXT -> onPlayNext
            TrackSwipeAction.PLAY_LATER -> onPlayLater
            TrackSwipeAction.TOGGLE_FAVORITE -> onToggleFavorite
            TrackSwipeAction.ADD_TO_PLAYLIST -> onAddToPlaylist
            TrackSwipeAction.DOWNLOAD_OFFLINE -> onDownloadOffline
            TrackSwipeAction.NONE -> null
        } ?: return false

        // Resolve toast title before executing callback so favorite state reflects pre-toggle value.
        val toastTitle = if (showToast) {
            toastTitleForAction(action)?.takeIf { it.isNotBlank() }
        } else {
            null
        }
        callback.invoke()
        if (toastTitle != null) {
            toastController?.showSuccess(
                title = toastTitle,
                subtitle = toastSubtitle,
            )
        }
        return true
    }
}

@Stable
private class TrackSwipeRowState(
    private val scope: CoroutineScope,
) {
    private val animOffset = Animatable(0f)
    private val liveDragOffsetPx = mutableFloatStateOf(0f)
    private val useLiveDragOffset = mutableStateOf(false)
    private val latchedDirectionState = mutableStateOf(TrackSwipeActionMath.SwipeDirection.NONE)
    private val isOffsetActiveState = derivedStateOf { abs(currentOffsetPx()) > 0.5f }
    private var settleGeneration: Long = 0L
    private var settleJob: Job? = null

    val isOffsetActive: Boolean
        get() = isOffsetActiveState.value

    val latchedTriggeredDirection: TrackSwipeActionMath.SwipeDirection
        get() = latchedDirectionState.value

    fun currentOffsetPx(): Float =
        if (useLiveDragOffset.value) liveDragOffsetPx.floatValue else animOffset.value

    fun beginDrag(): Float {
        val startOffset = currentOffsetPx()
        settleGeneration += 1L
        val previousJob = settleJob
        settleJob = null
        previousJob?.cancel()
        latchedDirectionState.value = TrackSwipeActionMath.SwipeDirection.NONE
        liveDragOffsetPx.floatValue = startOffset
        useLiveDragOffset.value = true
        return startOffset
    }

    fun updateDragOffset(offsetPx: Float) {
        liveDragOffsetPx.floatValue = offsetPx
    }

    fun latchTriggeredDirection(direction: TrackSwipeActionMath.SwipeDirection) {
        latchedDirectionState.value = direction
    }

    fun settleToRest(stiffness: Float) {
        val fromPx = currentOffsetPx()
        val generation = ++settleGeneration
        val previousJob = settleJob
        settleJob = null
        previousJob?.cancel()

        liveDragOffsetPx.floatValue = fromPx
        useLiveDragOffset.value = true

        settleJob = scope.launch {
            try {
                animOffset.snapTo(fromPx)
                if (settleGeneration != generation) return@launch
                useLiveDragOffset.value = false
                if (abs(fromPx) > 0.5f) {
                    animOffset.animateTo(
                        targetValue = 0f,
                        animationSpec = spring(
                            dampingRatio = TrackSwipeActionMath.SWIPE_SPRING_DAMPING,
                            stiffness = stiffness,
                        ),
                    )
                } else {
                    animOffset.snapTo(0f)
                }
            } finally {
                if (settleGeneration == generation) {
                    latchedDirectionState.value = TrackSwipeActionMath.SwipeDirection.NONE
                }
            }
        }
    }
}

/**
 * Zero-idle-layer offset & hardware-rounded-clip modifier for the sliding track row:
 * - At rest (`!rowState.isOffsetActive`): uses plain `place(0, 0)` with zero `graphicsLayer`
 *   allocation to preserve 120Hz scrolling performance across large track lists.
 * - While actively swiping: promotes the single active row into `placeWithLayer` with G2
 *   `AmShapes.ContextMenuInner` clip and draw-phase `translationX`.
 */
private data class TrackSwipeOffsetElement(
    val rowState: TrackSwipeRowState,
    val activeClipShape: Shape,
) : ModifierNodeElement<TrackSwipeOffsetNode>() {
    override fun create(): TrackSwipeOffsetNode = TrackSwipeOffsetNode(rowState, activeClipShape)

    override fun update(node: TrackSwipeOffsetNode) {
        if (node.rowState !== rowState || node.activeClipShape != activeClipShape) {
            node.rowState = rowState
            node.activeClipShape = activeClipShape
            node.invalidatePlacement()
        }
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "trackSwipeOffset"
    }
}

private class TrackSwipeOffsetNode(
    var rowState: TrackSwipeRowState,
    var activeClipShape: Shape,
) : Modifier.Node(), LayoutModifierNode {
    private val layerBlock: GraphicsLayerScope.() -> Unit = {
        translationX = rowState.currentOffsetPx()
        shape = activeClipShape
        clip = true
    }

    override fun MeasureScope.measure(
        measurable: Measurable,
        constraints: Constraints,
    ): MeasureResult {
        val placeable = measurable.measure(constraints)
        return layout(placeable.width, placeable.height) {
            if (rowState.isOffsetActive) {
                placeable.placeWithLayer(0, 0, layerBlock = layerBlock)
            } else {
                placeable.place(0, 0)
            }
        }
    }
}

/**
 * Reusable 120Hz bidirectional swipe-to-enqueue track row:
 * - Swipe right (`offsetX > 0`): reveals a floating rounded capsule tile with [AmIcons.PlayNextQueue]
 *   on the leading edge and invokes [onPlayNext] upon release past threshold, then springs back.
 * - Swipe left (`offsetX < 0`): reveals a floating rounded capsule tile with [AmIcons.PlayLaterQueue]
 *   on the trailing edge and invokes [onPlayLater] upon release past threshold, then springs back.
 * - Guards the leading `24dp` edge so system/parallax back gestures are never obstructed.
 *
 * The armed floating capsule tiles use [playNextTileColor] (default `#626FFE`) for Play Next and
 * [playLaterTileColor] (default `#FF9F0A`) for Play Later / Add to Queue End, both paired with
 * [actionIconTint] (default pure white). [armedIconTint] is retained in the signature for call-site
 * compatibility.
 */
@Composable
internal fun TrackSwipeActionRow(
    itemKey: String,
    onPlayNext: (() -> Unit)?,
    onPlayLater: (() -> Unit)?,
    modifier: Modifier = Modifier,
    song: Song? = null,
    enabled: Boolean = true,
    onToggleFavorite: (() -> Unit)? = null,
    onAddToPlaylist: (() -> Unit)? = null,
    onDownloadOffline: (() -> Unit)? = null,
    isDownloadSupported: Boolean = song?.serverId?.isLocalFolderId != true,
    swipeConfig: TrackSwipeConfig = LocalTrackSwipeConfig.current,
    idleIconTint: Color = AmTheme.colors.labelPrimary.copy(alpha = 0.72f),
    @Suppress("UNUSED_PARAMETER")
    armedIconTint: Color = TrackSwipeActionMath.TRIGGER_ICON_COLOR,
    playNextTileColor: Color = TrackSwipeActionMath.PLAY_NEXT_TILE_COLOR,
    playLaterTileColor: Color = TrackSwipeActionMath.PLAY_LATER_TILE_COLOR,
    actionIconTint: Color = TrackSwipeActionMath.TRIGGER_ICON_COLOR,
    showActionToast: Boolean = true,
    toastSubtitle: String? = song?.title,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val viewConfig = LocalViewConfiguration.current
    val motionConfig = LocalAmMotionConfig.current
    val contextMenuState = LocalAmContextMenuState.current
    val liquidMenuDragSession = LocalLiquidMenuDragSession.current
    val toastController = LocalWeiloToastController.current
    val songActions = LocalSongActions.current
    val hasShellSongActions = songActions !== NoOpSongActions
    val needsDefaultPlaylistAction = song != null && onAddToPlaylist == null &&
        (swipeConfig.rightAction == TrackSwipeAction.ADD_TO_PLAYLIST ||
            swipeConfig.leftAction == TrackSwipeAction.ADD_TO_PLAYLIST)
    val playlistActions = if (needsDefaultPlaylistAction) LocalPlaylistActions.current else null
    val haptics = rememberAmHaptics()
    val scope = rememberCoroutineScope()

    val isLocalFolderSong = song?.serverId?.isLocalFolderId == true
    val songIsStarred = song?.isStarred == true
    val effectivePlayNext = onPlayNext ?: song?.takeIf { hasShellSongActions }?.let { target ->
        { songActions.playNext(target) }
    }
    val effectivePlayLater = onPlayLater ?: song?.takeIf { hasShellSongActions }?.let { target ->
        { songActions.playLater(target) }
    }
    val effectiveToggleFavorite = onToggleFavorite ?: song?.takeIf { hasShellSongActions }?.let { target ->
        { songActions.toggleStar(target) }
    }
    val effectiveAddToPlaylist = onAddToPlaylist ?: song?.let { target ->
        playlistActions?.let { actions -> { actions.add(listOf(target)) } }
    }
    val effectiveDownloadOffline = if (isDownloadSupported && !isLocalFolderSong) {
        onDownloadOffline ?: song?.takeIf { hasShellSongActions }?.let { target ->
            { songActions.downloadSong(target) }
        }
    } else {
        null
    }

    val leftEdgeGuardPx = with(density) { TrackSwipeActionMath.LEFT_EDGE_GUARD_DP.dp.toPx() }
    val triggerThresholdPx = with(density) { TrackSwipeActionMath.TRIGGER_THRESHOLD_DP.dp.toPx() }
    val maxOverswipePx = with(density) { TrackSwipeActionMath.MAX_OVERSWIPE_DP.dp.toPx() }
    val outerInsetPx = with(density) { TrackSwipeActionMath.TILE_OUTER_INSET_DP.dp.toPx() }
    val rowGapPx = with(density) { TrackSwipeActionMath.TILE_ROW_GAP_DP.dp.toPx() }
    val verticalInsetPx = with(density) { TrackSwipeActionMath.TILE_VERTICAL_INSET_DP.dp.toPx() }
    val maxTileHeightPx = with(density) { TrackSwipeActionMath.TILE_MAX_HEIGHT_DP.dp.toPx() }
    val iconSizePx = with(density) { TrackSwipeActionMath.ICON_SIZE_DP.dp.toPx() }
    val revealDeadzonePx = with(density) { TrackSwipeActionMath.TILE_REVEAL_DEADZONE_DP.dp.toPx() }
    val slidingRowCornerRadiusPx = with(density) { AmShapes.ContextMenuInnerRadius.toPx() }
    val slidingRowVerticalInsetPx = with(density) { TrackSwipeActionMath.SLIDING_ROW_VERTICAL_INSET_DP.dp.toPx() }
    val stiffness = motionConfig.effectiveStiffness(TrackSwipeActionMath.SWIPE_SPRING_STIFFNESS)

    val rowState = remember(itemKey) { TrackSwipeRowState(scope) }

    val enablePlayNext = enabled && TrackSwipeActionMath.isActionAvailable(
        action = swipeConfig.rightAction,
        hasPlayNext = effectivePlayNext != null,
        hasPlayLater = effectivePlayLater != null,
        hasToggleFavorite = effectiveToggleFavorite != null,
        hasAddToPlaylist = effectiveAddToPlaylist != null,
        hasDownloadOffline = effectiveDownloadOffline != null,
        isLocalFolderSong = isLocalFolderSong,
        isDownloadSupported = isDownloadSupported,
    )
    val enablePlayLater = enabled && TrackSwipeActionMath.isActionAvailable(
        action = swipeConfig.leftAction,
        hasPlayNext = effectivePlayNext != null,
        hasPlayLater = effectivePlayLater != null,
        hasToggleFavorite = effectiveToggleFavorite != null,
        hasAddToPlaylist = effectiveAddToPlaylist != null,
        hasDownloadOffline = effectiveDownloadOffline != null,
        isLocalFolderSong = isLocalFolderSong,
        isDownloadSupported = isDownloadSupported,
    )
    val latest = remember(itemKey) {
        TrackSwipeLatestParams(
            swipeConfig = swipeConfig,
            context = context,
        )
    }.also { params ->
        params.swipeConfig = swipeConfig
        params.onPlayNext = effectivePlayNext
        params.onPlayLater = effectivePlayLater
        params.onToggleFavorite = effectiveToggleFavorite
        params.onAddToPlaylist = effectiveAddToPlaylist
        params.onDownloadOffline = effectiveDownloadOffline
        params.isLocalFolderSong = isLocalFolderSong
        params.isDownloadSupported = isDownloadSupported
        params.songIsStarred = songIsStarred
        params.stiffness = stiffness
        params.contextMenuState = contextMenuState
        params.liquidMenuDragSession = liquidMenuDragSession
        params.toastController = toastController
        params.context = context
        params.showActionToast = showActionToast
        params.toastSubtitle = toastSubtitle
        params.enablePlayNext = enablePlayNext
        params.enablePlayLater = enablePlayLater
    }

    val downloadIcon = if (
        swipeConfig.rightAction == TrackSwipeAction.DOWNLOAD_OFFLINE ||
        swipeConfig.leftAction == TrackSwipeAction.DOWNLOAD_OFFLINE
    ) {
        rememberWeiloMochiIcon(WeiloMochiIcons.CloudDownload) ?: AmIcons.AddCircleFilled
    } else {
        AmIcons.AddCircleFilled
    }
    val rightActionIcon = TrackSwipeActionMath.resolveActionIcon(
        action = swipeConfig.rightAction,
        isStarred = songIsStarred,
        downloadIcon = downloadIcon,
    )
    val leftActionIcon = TrackSwipeActionMath.resolveActionIcon(
        action = swipeConfig.leftAction,
        isStarred = songIsStarred,
        downloadIcon = downloadIcon,
    )
    val rightActionTileColor = TrackSwipeActionMath.resolveArmedTileColor(
        action = swipeConfig.rightAction,
        playNextOverride = playNextTileColor,
        playLaterOverride = playLaterTileColor,
    )
    val leftActionTileColor = TrackSwipeActionMath.resolveArmedTileColor(
        action = swipeConfig.leftAction,
        playNextOverride = playNextTileColor,
        playLaterOverride = playLaterTileColor,
    )

    fun isMenuInteractionActive(): Boolean = TrackSwipeActionMath.shouldYieldToMenuInteraction(
        isContextMenuVisible = latest.contextMenuState?.isVisible == true,
        isLiquidMenuDragging = latest.liquidMenuDragSession?.isDragging == true,
        isLiquidMenuOverlayVisible = latest.liquidMenuDragSession?.isOverlayVisible == true,
    )

    val idleTileColor = remember(idleIconTint) {
        TrackSwipeActionMath.resolveIdleTileColor(idleIconTint)
    }
    val slidingRowHighlightColor = remember(idleIconTint) {
        TrackSwipeActionMath.resolveSlidingRowHighlightColor(idleIconTint)
    }

    val showPlayNext by remember(itemKey, revealDeadzonePx) {
        derivedStateOf { rowState.currentOffsetPx() > revealDeadzonePx }
    }
    val showPlayLater by remember(itemKey, revealDeadzonePx) {
        derivedStateOf { rowState.currentOffsetPx() < -revealDeadzonePx }
    }
    val isSwipeRevealOrLatched = showPlayNext ||
        showPlayLater ||
        rowState.latchedTriggeredDirection != TrackSwipeActionMath.SwipeDirection.NONE
    val armedDirection = if (isSwipeRevealOrLatched) {
        val armedDirectionState = remember(itemKey, triggerThresholdPx) {
            derivedStateOf {
                val liveArmed = TrackSwipeActionMath.evaluateArmedDirection(
                    offsetPx = rowState.currentOffsetPx(),
                    triggerThresholdPx = triggerThresholdPx,
                )
                if (liveArmed != TrackSwipeActionMath.SwipeDirection.NONE) {
                    liveArmed
                } else {
                    rowState.latchedTriggeredDirection
                }
            }
        }
        armedDirectionState.value
    } else {
        TrackSwipeActionMath.SwipeDirection.NONE
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .drawWithContent {
                if (rowState.isOffsetActive) {
                    clipRect {
                        this@drawWithContent.drawContent()
                    }
                } else {
                    drawContent()
                }
            }
            .pointerInput(itemKey) {
                val touchSlopPx = viewConfig.touchSlop
                awaitEachGesture {
                    val down = awaitFirstDown(
                        requireUnconsumed = false,
                        pass = PointerEventPass.Initial,
                    )
                    if (!latest.enablePlayNext && !latest.enablePlayLater) return@awaitEachGesture
                    if (isMenuInteractionActive()) return@awaitEachGesture

                    val pointerId = down.id
                    val downX = down.position.x
                    var totalDx = 0f
                    var totalDy = 0f
                    var horizontalLocked = false
                    var rawOffsetPx = 0f
                    var lastArmed = TrackSwipeActionMath.SwipeDirection.NONE
                    var settled = false

                    try {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            val change = event.changes.firstOrNull { it.id == pointerId } ?: break

                            if (!change.pressed) {
                                if (horizontalLocked) {
                                    change.consume()
                                    val releaseAction = TrackSwipeActionMath.evaluateArmedDirection(
                                        offsetPx = rowState.currentOffsetPx(),
                                        triggerThresholdPx = triggerThresholdPx,
                                    )
                                    val dispatched = TrackSwipeActionMath.dispatchConfiguredAction(
                                        direction = releaseAction,
                                        config = latest.swipeConfig,
                                        onPlayNext = latest.onPlayNext,
                                        onPlayLater = latest.onPlayLater,
                                        onToggleFavorite = latest.onToggleFavorite,
                                        onAddToPlaylist = latest.onAddToPlaylist,
                                        onDownloadOffline = latest.onDownloadOffline,
                                        isLocalFolderSong = latest.isLocalFolderSong,
                                        isDownloadSupported = latest.isDownloadSupported,
                                        toastController = latest.toastController,
                                        toastTitleForAction = { action ->
                                            TrackSwipeActionMath.resolveActionToastRes(
                                                action = action,
                                                isStarredBeforeToggle = latest.songIsStarred,
                                            )?.let(latest.context::getString)
                                        },
                                        toastSubtitle = latest.toastSubtitle,
                                        showToast = latest.showActionToast,
                                    )
                                    if (dispatched) {
                                        haptics.confirm()
                                        rowState.latchTriggeredDirection(releaseAction)
                                    }
                                    rowState.settleToRest(latest.stiffness)
                                    settled = true
                                }
                                break
                            }

                            if (!horizontalLocked && (change.isConsumed || isMenuInteractionActive())) {
                                break
                            }

                            val delta = change.positionChange()
                            if (!horizontalLocked) {
                                totalDx += delta.x
                                totalDy += delta.y
                                when (
                                    TrackSwipeActionMath.evaluateGestureLock(
                                        downX = downX,
                                        leftEdgeGuardPx = leftEdgeGuardPx,
                                        totalDxPx = totalDx,
                                        totalDyPx = totalDy,
                                        touchSlopPx = touchSlopPx,
                                        enablePlayNext = latest.enablePlayNext,
                                        enablePlayLater = latest.enablePlayLater,
                                    )
                                ) {
                                    TrackSwipeActionMath.GestureLockDecision.UNDECIDED -> Unit
                                    TrackSwipeActionMath.GestureLockDecision.YIELD -> break
                                    TrackSwipeActionMath.GestureLockDecision.LOCK_HORIZONTAL -> {
                                        horizontalLocked = true
                                        val startOffset = rowState.beginDrag()
                                        rawOffsetPx = startOffset + TrackSwipeActionMath.initialDragDeltaAfterLock(
                                            totalDxPx = totalDx,
                                            touchSlopPx = touchSlopPx,
                                        )
                                        change.consume()
                                        val visualOffset = TrackSwipeActionMath.mapRawOffsetToVisualPx(
                                            rawOffsetPx = rawOffsetPx,
                                            triggerThresholdPx = triggerThresholdPx,
                                            maxOverswipePx = maxOverswipePx,
                                            enablePlayNext = latest.enablePlayNext,
                                            enablePlayLater = latest.enablePlayLater,
                                        )
                                        rowState.updateDragOffset(visualOffset)
                                        val armedNow = TrackSwipeActionMath.evaluateArmedDirection(
                                            offsetPx = visualOffset,
                                            triggerThresholdPx = triggerThresholdPx,
                                        )
                                        if (armedNow != lastArmed) {
                                            if (armedNow != TrackSwipeActionMath.SwipeDirection.NONE) {
                                                haptics.segmentTick()
                                            }
                                            lastArmed = armedNow
                                        }
                                    }
                                }
                            } else {
                                change.consume()
                                if (delta.x != 0f) {
                                    rawOffsetPx += delta.x
                                    val visualOffset = TrackSwipeActionMath.mapRawOffsetToVisualPx(
                                        rawOffsetPx = rawOffsetPx,
                                        triggerThresholdPx = triggerThresholdPx,
                                        maxOverswipePx = maxOverswipePx,
                                        enablePlayNext = latest.enablePlayNext,
                                        enablePlayLater = latest.enablePlayLater,
                                    )
                                    rowState.updateDragOffset(visualOffset)
                                    val armedNow = TrackSwipeActionMath.evaluateArmedDirection(
                                        offsetPx = visualOffset,
                                        triggerThresholdPx = triggerThresholdPx,
                                    )
                                    if (armedNow != lastArmed) {
                                        if (armedNow != TrackSwipeActionMath.SwipeDirection.NONE) {
                                            haptics.segmentTick()
                                        }
                                        lastArmed = armedNow
                                    }
                                }
                            }
                        }
                    } finally {
                        if (horizontalLocked && !settled) {
                            rowState.settleToRest(latest.stiffness)
                        }
                    }
                }
            },
    ) {
        if (enablePlayNext && showPlayNext && rightActionIcon != null) {
            TrackSwipeActionTileRevealLayer(
                icon = rightActionIcon,
                direction = TrackSwipeActionMath.SwipeDirection.PLAY_NEXT,
                isArmed = armedDirection == TrackSwipeActionMath.SwipeDirection.PLAY_NEXT,
                triggerThresholdPx = triggerThresholdPx,
                outerInsetPx = outerInsetPx,
                rowGapPx = rowGapPx,
                verticalInsetPx = verticalInsetPx,
                maxTileHeightPx = maxTileHeightPx,
                iconSizePx = iconSizePx,
                revealDeadzonePx = revealDeadzonePx,
                idleIconTint = idleIconTint,
                idleTileColor = idleTileColor,
                armedTileColor = rightActionTileColor,
                armedIconTint = actionIconTint,
                offsetProvider = { rowState.currentOffsetPx() },
                modifier = Modifier.matchParentSize(),
            )
        }
        if (enablePlayLater && showPlayLater && leftActionIcon != null) {
            TrackSwipeActionTileRevealLayer(
                icon = leftActionIcon,
                direction = TrackSwipeActionMath.SwipeDirection.PLAY_LATER,
                isArmed = armedDirection == TrackSwipeActionMath.SwipeDirection.PLAY_LATER,
                triggerThresholdPx = triggerThresholdPx,
                outerInsetPx = outerInsetPx,
                rowGapPx = rowGapPx,
                verticalInsetPx = verticalInsetPx,
                maxTileHeightPx = maxTileHeightPx,
                iconSizePx = iconSizePx,
                revealDeadzonePx = revealDeadzonePx,
                idleIconTint = idleIconTint,
                idleTileColor = idleTileColor,
                armedTileColor = leftActionTileColor,
                armedIconTint = actionIconTint,
                offsetProvider = { rowState.currentOffsetPx() },
                modifier = Modifier.matchParentSize(),
            )
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    TrackSwipeOffsetElement(
                        rowState = rowState,
                        activeClipShape = TrackSwipeActiveRowShape,
                    ),
                )
                .drawBehind {
                    if (!rowState.isOffsetActive) return@drawBehind
                    val surfaceAlpha = TrackSwipeActionMath.computeSlidingRowSurfaceAlpha(
                        offsetPx = rowState.currentOffsetPx(),
                        triggerThresholdPx = triggerThresholdPx,
                    )
                    if (surfaceAlpha > 0.004f) {
                        val vInset = slidingRowVerticalInsetPx.coerceAtMost(size.height * 0.25f)
                        val surfaceHeight = (size.height - 2f * vInset).coerceAtLeast(0f)
                        if (surfaceHeight > 0.5f) {
                            val cornerRadius = min(slidingRowCornerRadiusPx, surfaceHeight * 0.5f)
                            drawRoundRect(
                                color = slidingRowHighlightColor.copy(
                                    alpha = slidingRowHighlightColor.alpha * surfaceAlpha,
                                ),
                                topLeft = Offset(0f, vInset),
                                size = Size(size.width, surfaceHeight),
                                cornerRadius = CornerRadius(cornerRadius, cornerRadius),
                            )
                        }
                    }
                },
        ) {
            content()
        }
    }
}

private class TrackSwipeLatestParams(
    var swipeConfig: TrackSwipeConfig,
    var context: Context,
    var onPlayNext: (() -> Unit)? = null,
    var onPlayLater: (() -> Unit)? = null,
    var onToggleFavorite: (() -> Unit)? = null,
    var onAddToPlaylist: (() -> Unit)? = null,
    var onDownloadOffline: (() -> Unit)? = null,
    var isLocalFolderSong: Boolean = false,
    var isDownloadSupported: Boolean = false,
    var songIsStarred: Boolean = false,
    var stiffness: Float = TrackSwipeActionMath.SWIPE_SPRING_STIFFNESS,
    var contextMenuState: AmContextMenuState? = null,
    var liquidMenuDragSession: LiquidMenuDragSession? = null,
    var toastController: WeiloToastController? = null,
    var showActionToast: Boolean = true,
    var toastSubtitle: String? = null,
    var enablePlayNext: Boolean = false,
    var enablePlayLater: Boolean = false,
)

@Composable
private fun TrackSwipeActionTileRevealLayer(
    icon: ImageVector,
    direction: TrackSwipeActionMath.SwipeDirection,
    isArmed: Boolean,
    triggerThresholdPx: Float,
    outerInsetPx: Float,
    rowGapPx: Float,
    verticalInsetPx: Float,
    maxTileHeightPx: Float,
    iconSizePx: Float,
    revealDeadzonePx: Float,
    idleIconTint: Color,
    idleTileColor: Color,
    armedTileColor: Color,
    armedIconTint: Color,
    offsetProvider: () -> Float,
    modifier: Modifier = Modifier,
) {
    val tileFillColorState = animateColorAsState(
        targetValue = if (isArmed) armedTileColor else idleTileColor,
        animationSpec = spring(dampingRatio = 0.86f, stiffness = 560f),
        label = "track_swipe_tile_fill",
    )
    val iconTintState = animateColorAsState(
        targetValue = if (isArmed) armedIconTint else idleIconTint,
        animationSpec = spring(dampingRatio = 0.86f, stiffness = 560f),
        label = "track_swipe_icon_tint",
    )
    val armedPopState = animateFloatAsState(
        targetValue = if (isArmed) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.68f, stiffness = 540f),
        label = "track_swipe_armed_pop",
    )
    val iconPainter = rememberVectorPainter(icon)
    val steadyArmedColorFilter = remember(armedIconTint) { ColorFilter.tint(armedIconTint) }
    val steadyIdleColorFilter = remember(idleIconTint) { ColorFilter.tint(idleIconTint) }

    Spacer(
        modifier = modifier.drawBehind {
            val offsetX = offsetProvider()
            val geometry = TrackSwipeActionMath.computeTileGeometry(
                offsetPx = offsetX,
                rowWidthPx = size.width,
                rowHeightPx = size.height,
                triggerThresholdPx = triggerThresholdPx,
                outerInsetPx = outerInsetPx,
                rowGapPx = rowGapPx,
                verticalInsetPx = verticalInsetPx,
                maxTileHeightPx = maxTileHeightPx,
                iconSizePx = iconSizePx,
                revealDeadzonePx = revealDeadzonePx,
                direction = direction,
            )
            if (!geometry.isVisible) return@drawBehind

            val armedPop = armedPopState.value
            val tileScale = (1f + 0.035f * armedPop).coerceAtLeast(0.92f)
            val activeReveal = abs(offsetX).coerceAtMost(size.width)
            val maxSafeTileWidth = (activeReveal - 2f).coerceAtLeast(geometry.widthPx)
            val maxSafeTileHeight = (size.height - 2f).coerceAtLeast(geometry.heightPx)
            val drawWidth = (geometry.widthPx * tileScale).coerceAtMost(maxSafeTileWidth)
            val drawHeight = (geometry.heightPx * tileScale).coerceAtMost(maxSafeTileHeight)
            val minCorridorLeft = when (direction) {
                TrackSwipeActionMath.SwipeDirection.PLAY_NEXT -> 0f
                TrackSwipeActionMath.SwipeDirection.PLAY_LATER -> (size.width - activeReveal).coerceAtLeast(0f)
                TrackSwipeActionMath.SwipeDirection.NONE -> 0f
            }
            val maxCorridorLeft = when (direction) {
                TrackSwipeActionMath.SwipeDirection.PLAY_NEXT -> (activeReveal - drawWidth).coerceAtLeast(0f)
                TrackSwipeActionMath.SwipeDirection.PLAY_LATER -> (size.width - drawWidth).coerceAtLeast(minCorridorLeft)
                TrackSwipeActionMath.SwipeDirection.NONE -> 0f
            }
            val drawLeft = (geometry.centerX - drawWidth * 0.5f)
                .coerceIn(minCorridorLeft, maxCorridorLeft)
            val drawTop = (geometry.centerY - drawHeight * 0.5f)
                .coerceIn(0f, (size.height - drawHeight).coerceAtLeast(0f))
            val drawCornerRadius = min(drawWidth, drawHeight) * 0.5f

            val fillColor = tileFillColorState.value
            val tileAlpha = (fillColor.alpha * geometry.tileAlpha).coerceIn(0f, 1f)
            if (tileAlpha > 0.004f) {
                drawRoundRect(
                    color = fillColor.copy(alpha = tileAlpha),
                    topLeft = Offset(drawLeft, drawTop),
                    size = Size(drawWidth, drawHeight),
                    cornerRadius = CornerRadius(drawCornerRadius, drawCornerRadius),
                )
            }

            val iconAlpha = geometry.iconAlpha
            if (iconAlpha > 0.004f && iconSizePx > 0f) {
                val iconTotalScale = (geometry.iconScale * (1f + 0.08f * armedPop)).coerceAtLeast(0.1f)
                val tint = iconTintState.value
                val colorFilter = when (tint) {
                    armedIconTint -> steadyArmedColorFilter
                    idleIconTint -> steadyIdleColorFilter
                    else -> ColorFilter.tint(tint)
                }
                val centerX = drawLeft + drawWidth * 0.5f
                val centerY = drawTop + drawHeight * 0.5f
                val halfIcon = iconSizePx * 0.5f
                scale(
                    scale = iconTotalScale,
                    pivot = Offset(centerX, centerY),
                ) {
                    translate(
                        left = centerX - halfIcon,
                        top = centerY - halfIcon,
                    ) {
                        with(iconPainter) {
                            draw(
                                size = Size(iconSizePx, iconSizePx),
                                alpha = iconAlpha,
                                colorFilter = colorFilter,
                            )
                        }
                    }
                }
            }
        },
    )
}
