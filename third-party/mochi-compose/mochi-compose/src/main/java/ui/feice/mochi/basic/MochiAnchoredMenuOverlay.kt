// Copyright 2026, mochi-compose contributors
// SPDX-License-Identifier: Apache-2.0

@file:Suppress("ktlint:compose:compositionlocal-allowlist")

package ui.feice.mochi.basic

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.toSize
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import ui.feice.mochi.anim.MochiMotionTokens
import ui.feice.mochi.anim.MochiMotions
import ui.feice.mochi.anim.awaitFrameSettle
import ui.feice.mochi.anim.mochiReduceMotion
import ui.feice.mochi.anim.rememberFramePeriodNanos
import ui.feice.mochi.basic.menu.DropdownFrame
import ui.feice.mochi.effect.mask.mochiScrollFadeMask
import ui.feice.mochi.basic.menu.LiquidPanelGlass
import ui.feice.mochi.basic.menu.MochiCoverDismissPolicy
import ui.feice.mochi.basic.menu.MochiReopenSuppression
import ui.feice.mochi.basic.menu.MorphCloseSeconds
import ui.feice.mochi.basic.menu.MorphFrame
import ui.feice.mochi.basic.menu.MorphOpenSeconds
import ui.feice.mochi.basic.menu.PanelClipShapeCache
import ui.feice.mochi.basic.menu.computeCompensatedCornerRadiusPx
import ui.feice.mochi.basic.menu.morphClose
import ui.feice.mochi.basic.menu.morphOpen
import ui.feice.mochi.basic.menu.morphReopenProgress
import ui.feice.mochi.basic.menu.round
import ui.feice.mochi.basic.menu.towardButtonResist
import ui.feice.mochi.basic.menu.unionWith
import ui.feice.mochi.basic.parts.MochiGlyphs
import ui.feice.mochi.effect.elastic.rememberMochiRubberBandState
import ui.feice.mochi.effect.elastic.rubberStretched
import ui.feice.mochi.effect.glass.GlassFill
import ui.feice.mochi.effect.glass.GlassMotionWhile
import ui.feice.mochi.effect.glass.GlassRole
import ui.feice.mochi.effect.glass.MochiBackdrop
import ui.feice.mochi.effect.glass.MochiGlassContent
import ui.feice.mochi.effect.glass.engine.QuantizedRoundedShapeCache
import ui.feice.mochi.effect.glass.glassOn
import ui.feice.mochi.effect.glass.overlayBackdropSource
import ui.feice.mochi.effect.glass.rememberGlassFill
import ui.feice.mochi.effect.glow.MochiGlowDefaults
import ui.feice.mochi.effect.glow.MochiGlowSpec
import ui.feice.mochi.effect.glow.drawGlow
import ui.feice.mochi.effect.glow.rememberMochiGlowState
import ui.feice.mochi.overlay.InWindowOverlay
import ui.feice.mochi.shape.G2PathCache
import ui.feice.mochi.shape.MochiRoundedRectangle
import ui.feice.mochi.theme.MochiDefaults
import ui.feice.mochi.theme.MochiGlassDefaults
import ui.feice.mochi.theme.MochiTheme
import ui.feice.mochi.utils.MochiHapticProfile
import ui.feice.mochi.utils.MochiHaptics
import ui.feice.mochi.utils.smoothstep
import ui.feice.mochi.utils.windowOriginOnScreen

private const val AnchoredMenuScreenMarginDp = 12f
private const val AnchoredMenuInsetDp = 10f
private const val AnchoredMenuRubberMaxDp = 72f
private const val AnchoredMenuDragBridgeRadiusDp = 20f
private const val AnchoredMenuItemPressScale = 0.96f
private const val AnchoredMenuItemFollowDp = 3f
private const val AnchoredMenuTriggerHandoffProgress = 0.04f
private const val AnchoredMenuScrubReadyProgress = 0.42f
private const val DefaultSpatialBaselineStiffness = 380f
private const val AnchoredPreviewHorizMarginDp = 16f
private const val AnchoredPreviewVertMarginDp = 12f
private const val AnchoredPreviewDefaultGapDp = 10f
private const val AnchoredPreviewMinMenuHeightDp = 120f
private const val AnchoredPreviewSeedHeightDp = 28f
private const val AnchoredPreviewMinWidthPx = 96f
private const val AnchoredPreviewMinContainerWidthPx = 120f
private const val AnchoredPreviewMinAvailHeightPx = 200f
private const val AnchoredPreviewMaxHeightFraction = 0.56f
private const val AnchoredPreviewAlignLeftThreshold = 0.42f
private const val AnchoredPreviewAlignRightThreshold = 0.58f
private const val AnchoredPreviewMinStartScale = 0.20f
private const val AnchoredPreviewMaxStartScale = 1.80f
private const val FloatingPreviewCloseSeconds = 0.24f
private const val FloatingPreviewHandoffSeconds = 0.11f
private val FloatingPreviewCloseEasing = CubicBezierEasing(0.25f, 0.1f, 0.25f, 1.0f)
internal const val FloatingPreviewSourceRevealThreshold = 0.12f
internal const val FloatingPreviewTopMaskFadeStart = 0.18f
internal const val FloatingPreviewTopMaskFadeEnd = 0.78f

internal enum class FloatingPreviewExitMode {
    RETURN_TO_SOURCE,
    HANDOFF_ZOOM,
    HANDOFF_NAVIGATE,
}

/**
 * Window-space rounded pill/circle chrome occluder (e.g. MiniPlayer bar, bottom tab capsule,
 * search circle, top-bar Back/Sort glass pills) that the floating preview card glides behind
 * during open/close flight.
 */
@Immutable
public data class MochiRoundedOccluder(
    public val boundsInWindow: Rect,
    public val cornerRadiusPx: Float,
)

/**
 * Window-space vertical progressive blur occluder band at the top of the viewport.
 * Above [solidEndYPx] the returning preview card dissolves fully; between [solidEndYPx] and
 * [fadeEndYPx] it feathers smoothly into the top progressive blur.
 */
@Immutable
public data class MochiTopFeatherOccluder(
    public val solidEndYPx: Float,
    public val fadeEndYPx: Float,
)

/**
 * Snapshot of live chrome occluders captured when a floating preview menu opens.
 */
@Immutable
public data class MochiPreviewOcclusionSpec(
    public val bottomCapsules: List<MochiRoundedOccluder> = emptyList(),
    public val topCapsules: List<MochiRoundedOccluder> = emptyList(),
    public val topFeather: MochiTopFeatherOccluder? = null,
) {
    public val isEmpty: Boolean
        get() = bottomCapsules.isEmpty() && topCapsules.isEmpty() && topFeather == null
}

/**
 * Draw-phase read-only render state passed to [MochiAnchoredMenuOverlay]'s `floatingPreviewContent`
 * slot so the preview card can animate chrome/footer/artwork opacity at 120Hz with zero
 * recompositions during both standard lift/return flight and zoom-handoff dissolution.
 */
@Stable
public class MochiFloatingPreviewRenderState internal constructor(
    private val flightProgressProvider: () -> Float,
    private val chromeDissolveAlphaProvider: () -> Float = { 1f },
    private val artworkHandedOffProvider: () -> Boolean = { false },
) {
    /** Current open/return flight progress in `0f..1f`. */
    public val flightProgress: Float
        get() = flightProgressProvider()

    /** In-place handoff dissolve alpha (`1f` normally; smoothly fades `1f -> 0f` on preview tap). */
    public val chromeDissolveAlpha: Float
        get() = chromeDissolveAlphaProvider()

    /** True once artwork ownership has transferred synchronously to a destination zoom transition. */
    public val isArtworkHandedOff: Boolean
        get() = artworkHandedOffProvider()
}

/**
 * Geometry and click spec for an iOS-style floating preview card rendered above
 * [MochiAnchoredMenuOverlay] (e.g. a long-pressed album card preview).
 */
@Immutable
public data class MochiFloatingPreviewSpec(
    public val sourceBoundsInWindow: Rect,
    public val preferredWidthDp: Dp,
    public val footerHeightDp: Dp = 64.dp,
    public val artworkInsetDp: Dp = 12.dp,
    public val occlusion: MochiPreviewOcclusionSpec = MochiPreviewOcclusionSpec(),
    /**
     * Width-to-height ratio of the preview card's artwork region (`1f` for square album cards,
     * `< 1f` for portrait full-bleed hero cards such as Home "为你精选").
     */
    public val artworkAspectRatio: Float = 1f,
    /**
     * Optional pre-open press compression scale (`0.85f..1f`) matching the source card's active
     * press feedback on Open Frame 0 so the preview springs smoothly outward without a 1-frame pop,
     * while Close always lands cleanly at `1.00x` resting [sourceBoundsInWindow].
     */
    public val openStartPressScale: Float = 1f,
    /**
     * Invoked when the user taps the lifted floating preview card with the preview card's exact
     * live inner-artwork bounds in Android Window coordinates.
     *
     * Return `true` when the caller synchronously hands off artwork ownership to a shared-element
     * zoom transition (so the overlay hides its scrim and preview artwork on Frame 0 and dissolves
     * the card frame and menu cleanly in place without reverse-gliding back to the source slot).
     * Return `false` for non-zoom navigation (dissolves the entire overlay smoothly in place).
     */
    public val onPreviewClick: ((liveArtworkBoundsInWindow: Rect) -> Boolean)? = null,
)

/**
 * Top quick-action tile rendered in a 3-column horizontal strip at the top of [MochiAnchoredMenuOverlay].
 */
@Immutable
public data class MochiQuickAction(
    public val id: String,
    public val label: String,
    public val icon: ImageVector,
    public val activeTint: Color? = null,
    public val destructive: Boolean = false,
    public val enabled: Boolean = true,
    public val testTag: String? = null,
    public val onClick: () -> Unit,
)

/**
 * Rich menu row item rendered inside [MochiAnchoredMenuOverlay].
 */
@Immutable
public data class MochiAnchoredMenuItem(
    public val id: String,
    public val label: String,
    public val subtitle: String? = null,
    public val icon: ImageVector? = null,
    public val trailingIcon: ImageVector? = null,
    public val checked: Boolean = false,
    public val destructive: Boolean = false,
    public val enabled: Boolean = true,
    public val showChevron: Boolean = false,
    public val activeTint: Color? = null,
    public val groupIndex: Int = 0,
    public val testTag: String? = null,
    public val onClick: () -> Unit,
)

/**
 * Determines whether a scrollable [MochiAnchoredMenuOverlay] should claim vertical scrolling for a
 * drag gesture. Requires vertical displacement beyond [touchSlopPx] and vertical dominance so
 * horizontal child gestures (e.g. sliders inside custom content) remain undisturbed.
 */
internal fun shouldClaimAnchoredMenuVerticalScroll(
    canScrollVertically: Boolean,
    dxFromDownPx: Float,
    dyFromDownPx: Float,
    touchSlopPx: Float,
): Boolean {
    if (!canScrollVertically) return false
    val absY = abs(dyFromDownPx)
    val absX = abs(dxFromDownPx)
    return absY > touchSlopPx && absY >= absX
}

/**
 * Determines whether [MochiAnchoredMenuOverlay] should yield the rest of a pointer gesture to an
 * interactive child inside `customContent`. Plain `.clickable` children consume the initial DOWN
 * event in `Main` pass, so initial DOWN alone must never lock out vertical scrolling of overflowing
 * custom menus (such as the Library source switcher with many plugins).
 */
internal fun shouldYieldAnchoredMenuToCustomChild(
    isCustomContent: Boolean,
    changeConsumed: Boolean,
    isPressed: Boolean,
    isInitialDownEvent: Boolean,
    canScrollVertically: Boolean,
    dxFromDownPx: Float,
    dyFromDownPx: Float,
    touchSlopPx: Float,
): Boolean {
    if (!isCustomContent || !changeConsumed || !isPressed) return false
    if (isInitialDownEvent) return false
    if (!canScrollVertically) return true
    val absX = abs(dxFromDownPx)
    val absY = abs(dyFromDownPx)
    return absX > touchSlopPx && absX > absY
}

/**
 * Placement output computed for [MochiAnchoredMenuOverlay] in overlay-local pixels.
 */
@Immutable
internal data class AnchoredMenuPlacement(
    val rect: Rect,
    val upward: Boolean,
)

/**
 * Pure, unit-testable placement math for [MochiAnchoredMenuOverlay], supporting both
 * [MochiOpenMode.Cover] (flush over anchor) and [MochiOpenMode.Detach] (offset by [anchorGapPx]),
 * plus [preferAbove] flip preference and viewport safe-area clamping.
 */
internal fun computeAnchoredMenuPlacement(
    anchor: Rect,
    container: Size,
    panelWidthPx: Float,
    contentHeightPx: Float,
    maxHeightPx: Float,
    openMode: MochiOpenMode,
    align: MochiAlign,
    anchorGapPx: Float,
    preferAbove: Boolean,
    marginPx: Float,
    safeTopPx: Float,
    safeBottomPx: Float,
): AnchoredMenuPlacement {
    val maxW = (container.width - marginPx * 2f).coerceAtLeast(1f)
    val w = min(panelWidthPx.coerceAtLeast(1f), maxW)
    val ceilY = safeTopPx + marginPx
    val floorY = (container.height - safeBottomPx - marginPx).coerceAtLeast(ceilY + 1f)
    val maxAvailableH = (floorY - ceilY).coerceAtLeast(1f)
    val wantedH = min(contentHeightPx.coerceAtLeast(1f), min(maxHeightPx.coerceAtLeast(1f), maxAvailableH))

    val cover = openMode == MochiOpenMode.Cover
    val gap = if (cover) 0f else anchorGapPx.coerceAtLeast(0f)
    val roomBelow = if (cover) floorY - anchor.top else floorY - anchor.bottom - gap
    val roomAbove = if (cover) anchor.bottom - ceilY else anchor.top - gap - ceilY

    val upward = if (preferAbove) {
        !(roomAbove < wantedH && roomBelow > roomAbove)
    } else {
        roomBelow < wantedH && roomAbove > roomBelow
    }

    val chosenRoom = if (upward) roomAbove else roomBelow
    val h = min(wantedH, chosenRoom.coerceAtLeast(min(wantedH, maxAvailableH)))

    var left = when (align) {
        MochiAlign.Start -> anchor.left
        MochiAlign.Center -> anchor.center.x - w * 0.5f
        MochiAlign.End -> anchor.right - w
    }
    left = left.coerceIn(marginPx, max(marginPx, container.width - marginPx - w))

    var top = when {
        cover && upward -> anchor.bottom - h
        cover -> anchor.top
        upward -> anchor.top - gap - h
        else -> anchor.bottom + gap
    }
    top = top.coerceIn(ceilY, max(ceilY, floorY - h))

    return AnchoredMenuPlacement(
        rect = Rect(left, top, left + w, top + h),
        upward = upward,
    )
}

/**
 * Placement output for a floating preview card stacked above its Mochi anchored menu in
 * overlay-local pixel coordinates.
 */
@Immutable
internal data class AnchoredFloatingPreviewPlacement(
    val previewRect: Rect,
    val menuRect: Rect,
    val align: MochiAlign,
    val menuSeedRect: Rect,
)

/**
 * Pure, unit-testable placement math for [MochiAnchoredMenuOverlay] when a
 * [MochiFloatingPreviewSpec] is active: stacks the preview card ON TOP and the Liquid Glass menu
 * BELOW across all 9 screen regions (clamping top cards below status bar, lifting middle cards in
 * place, gliding bottom cards up above navigation bar, adapting Start/Center/End alignment, and
 * proportionally shrinking the preview on short/landscape viewports).
 */
internal fun computeAnchoredFloatingPreviewPlacement(
    containerW: Float,
    containerH: Float,
    safeTop: Float,
    safeBottom: Float,
    horizMargin: Float,
    gap: Float,
    sourceBoundsInWindow: Rect,
    preferredWidthPx: Float,
    footerHeightPx: Float,
    menuWidthPx: Float,
    measuredMenuHeightPx: Float,
    menuMaxHeightPx: Float,
    density: Float = 1f,
    measuredPreviewHeightPx: Float? = null,
    measuredPreviewWidthPx: Float? = null,
    artworkAspectRatio: Float = 1f,
): AnchoredFloatingPreviewPlacement {
    val safeDensity = if (density.isFinite() && density > 0f) density else 1f
    val safeContainerW = if (containerW.isFinite()) containerW.coerceAtLeast(1f) else 1f
    val safeContainerH = if (containerH.isFinite()) containerH.coerceAtLeast(1f) else 1f
    val safeTopPx = if (safeTop.isFinite()) safeTop.coerceAtLeast(0f) else 0f
    val safeBottomPx = if (safeBottom.isFinite()) safeBottom.coerceAtLeast(0f) else 0f
    val safeHorizMargin = if (horizMargin.isFinite()) horizMargin.coerceAtLeast(0f) else 0f
    val safeGap = if (gap.isFinite()) gap.coerceAtLeast(0f) else 0f
    val safeFooterH = if (footerHeightPx.isFinite()) footerHeightPx.coerceAtLeast(0f) else 0f
    val safeAspect = if (artworkAspectRatio.isFinite() && artworkAspectRatio > 0f) {
        artworkAspectRatio.coerceIn(0.4f, 2.5f)
    } else {
        1f
    }
    val vertMarginPx = AnchoredPreviewVertMarginDp * safeDensity
    val minMenuFloorPx = AnchoredPreviewMinMenuHeightDp * safeDensity

    val ceilY = safeTopPx + vertMarginPx
    val floorY = (safeContainerH - safeBottomPx - vertMarginPx).coerceAtLeast(ceilY + 1f)
    val availH = (floorY - ceilY).coerceAtLeast(AnchoredPreviewMinAvailHeightPx)

    val maxPreviewW = (safeContainerW - 2f * safeHorizMargin).coerceAtLeast(AnchoredPreviewMinContainerWidthPx)
    val basePreviewW = (if (preferredWidthPx.isFinite()) preferredWidthPx else maxPreviewW)
        .coerceIn(1f, maxPreviewW)
    val hasMeasuredPreviewH = measuredPreviewHeightPx != null &&
        measuredPreviewHeightPx.isFinite() &&
        measuredPreviewHeightPx > 1f
    val isFullBleedAspectLocked = safeFooterH <= 0.5f && abs(safeAspect - 1f) > 1e-3f
    var previewW = basePreviewW
    var previewH: Float
    val maxPreviewH = ((availH - safeGap) * AnchoredPreviewMaxHeightFraction).coerceAtLeast(1f)
    if (isFullBleedAspectLocked) {
        val effectiveAspect = if (hasMeasuredPreviewH &&
            measuredPreviewWidthPx != null &&
            measuredPreviewWidthPx.isFinite() &&
            measuredPreviewWidthPx > 1f
        ) {
            (measuredPreviewWidthPx / measuredPreviewHeightPx).coerceIn(0.4f, 2.5f)
        } else {
            safeAspect
        }
        previewH = (previewW / effectiveAspect).coerceAtLeast(1f)
        if (previewH > maxPreviewH) {
            previewW = (maxPreviewH * effectiveAspect).coerceIn(AnchoredPreviewMinWidthPx, maxPreviewW)
            previewH = (previewW / effectiveAspect).coerceIn(1f, maxPreviewH)
        }
    } else {
        val effectiveFooterOffsetPx = if (hasMeasuredPreviewH) {
            val refW = if (measuredPreviewWidthPx != null &&
                measuredPreviewWidthPx.isFinite() &&
                measuredPreviewWidthPx > 1f
            ) {
                measuredPreviewWidthPx
            } else {
                basePreviewW
            }
            measuredPreviewHeightPx - refW
        } else {
            safeFooterH
        }
        previewH = (previewW + effectiveFooterOffsetPx).coerceAtLeast(1f)
        if (previewH > maxPreviewH) {
            val shrunkW = (maxPreviewH - effectiveFooterOffsetPx).coerceAtLeast(AnchoredPreviewMinWidthPx)
            previewW = shrunkW.coerceAtMost(maxPreviewW)
            previewH = (previewW + effectiveFooterOffsetPx).coerceIn(1f, maxPreviewH)
        }
    }

    val remainingMenuH = (availH - previewH - safeGap).coerceAtLeast(minMenuFloorPx)
    val safeMeasuredMenuH = if (measuredMenuHeightPx.isFinite()) measuredMenuHeightPx.coerceAtLeast(1f) else 1f
    val safeMenuMaxH = if (menuMaxHeightPx.isFinite()) menuMaxHeightPx.coerceAtLeast(1f) else remainingMenuH
    val wantedMenuH = min(safeMeasuredMenuH, min(safeMenuMaxH, remainingMenuH))

    val totalH = previewH + safeGap + wantedMenuH
    val maxPreviewTop = max(ceilY, floorY - totalH)
    val previewTop = sourceBoundsInWindow.top.coerceIn(ceilY, maxPreviewTop)
    val menuTop = (previewTop + previewH + safeGap).coerceAtMost(max(ceilY, floorY - wantedMenuH))

    val maxMenuW = (safeContainerW - 2f * safeHorizMargin).coerceAtLeast(1f)
    val effectiveMenuW = (if (menuWidthPx.isFinite()) menuWidthPx else maxMenuW).coerceIn(1f, maxMenuW)
    val maxPreviewLeft = max(safeHorizMargin, safeContainerW - safeHorizMargin - previewW)
    val maxMenuLeft = max(safeHorizMargin, safeContainerW - safeHorizMargin - effectiveMenuW)

    val centerFrac = sourceBoundsInWindow.center.x / safeContainerW
    val align: MochiAlign
    val previewLeft: Float
    val menuLeft: Float
    when {
        centerFrac < AnchoredPreviewAlignLeftThreshold -> {
            align = MochiAlign.Start
            previewLeft = sourceBoundsInWindow.left.coerceIn(safeHorizMargin, maxPreviewLeft)
            menuLeft = previewLeft.coerceIn(safeHorizMargin, maxMenuLeft)
        }

        centerFrac > AnchoredPreviewAlignRightThreshold -> {
            align = MochiAlign.End
            val minPreviewRight = safeHorizMargin + previewW
            val maxPreviewRight = max(minPreviewRight, safeContainerW - safeHorizMargin)
            val previewRight = sourceBoundsInWindow.right.coerceIn(minPreviewRight, maxPreviewRight)
            previewLeft = (previewRight - previewW).coerceIn(safeHorizMargin, maxPreviewLeft)
            menuLeft = (previewRight - effectiveMenuW).coerceIn(safeHorizMargin, maxMenuLeft)
        }

        else -> {
            align = MochiAlign.Center
            previewLeft = (sourceBoundsInWindow.center.x - previewW * 0.5f).coerceIn(safeHorizMargin, maxPreviewLeft)
            menuLeft = (sourceBoundsInWindow.center.x - effectiveMenuW * 0.5f).coerceIn(safeHorizMargin, maxMenuLeft)
        }
    }

    val previewRect = Rect(previewLeft, previewTop, previewLeft + previewW, previewTop + previewH)
    val menuRect = Rect(menuLeft, menuTop, menuLeft + effectiveMenuW, menuTop + wantedMenuH)
    val seedH = min(AnchoredPreviewSeedHeightDp * safeDensity, previewH.coerceAtLeast(1f))
    val menuSeedRect = Rect(
        left = menuRect.left,
        top = (previewRect.bottom - seedH).coerceAtLeast(previewRect.top),
        right = menuRect.right,
        bottom = previewRect.bottom,
    )

    return AnchoredFloatingPreviewPlacement(
        previewRect = previewRect,
        menuRect = menuRect,
        align = align,
        menuSeedRect = menuSeedRect,
    )
}

/**
 * Per-frame GPU layer transform for the floating preview card, computed purely from resting
 * target bounds, source bounds, and analytical flight progress.
 */
@Immutable
internal data class FloatingPreviewTransform(
    val translationX: Float,
    val translationY: Float,
    val scale: Float,
    val alpha: Float,
    val progress: Float,
)

private fun floatingPreviewDampedSpring(stiffness: Float, dampingRatio: Float, tSec: Float): Float {
    if (tSec <= 0f) return 0f
    val w = sqrt(stiffness)
    val zw = dampingRatio * w
    val wd = w * sqrt((1f - dampingRatio * dampingRatio).coerceAtLeast(1e-4f))
    return 1f - exp(-zw * tSec) * (cos(wd * tSec) + (zw / wd) * sin(wd * tSec))
}

internal fun computeFloatingPreviewFlightProgress(
    linearProgress: Float,
    closeFrom: Float?,
    reduceMotion: Boolean,
): Float {
    val v = linearProgress.coerceIn(0f, 1f)
    if (reduceMotion) return v
    if (closeFrom == null) {
        if (v <= 0f) return 0f
        if (v >= 1f) return 1f
        return floatingPreviewDampedSpring(stiffness = 400f, dampingRatio = 0.754f, tSec = v * MorphOpenSeconds)
    }
    if (v <= 0f) return 0f
    val safeFrom = closeFrom.coerceIn(1e-3f, 1f)
    val startVal = if (safeFrom >= 1f) {
        1f
    } else {
        floatingPreviewDampedSpring(stiffness = 400f, dampingRatio = 0.754f, tSec = safeFrom * MorphOpenSeconds)
    }
    val u = (1f - v / safeFrom).coerceIn(0f, 1f)
    val eased = FloatingPreviewCloseEasing.transform(u).coerceIn(0f, 1f)
    return (startVal * (1f - eased)).coerceAtLeast(0f)
}

internal fun computeFloatingPreviewTransform(
    sourceBoundsInOverlay: Rect,
    targetBoundsInOverlay: Rect,
    flightProgress: Float,
    artworkInsetPx: Float = 0f,
    isOpening: Boolean = true,
    openStartPressScale: Float = 1f,
): FloatingPreviewTransform {
    val hasValidSource = !sourceBoundsInOverlay.isEmpty &&
        sourceBoundsInOverlay.width > 1f &&
        sourceBoundsInOverlay.height > 1f &&
        sourceBoundsInOverlay.left.isFinite() &&
        sourceBoundsInOverlay.top.isFinite()
    val targetW = targetBoundsInOverlay.width.coerceAtLeast(1f)
    if (!hasValidSource) {
        val clamped = flightProgress.coerceIn(0f, 1f)
        val scale = (0.88f + (1f - 0.88f) * flightProgress).coerceAtLeast(0.05f)
        return FloatingPreviewTransform(
            translationX = 0f,
            translationY = 0f,
            scale = scale,
            alpha = clamped,
            progress = clamped,
        )
    }
    val effectiveSource = if (isOpening &&
        openStartPressScale.isFinite() &&
        openStartPressScale in 0.85f..0.999f
    ) {
        val pressRelease = smoothstep(0f, 0.35f, flightProgress.coerceIn(0f, 1f))
        val pressScale = openStartPressScale + (1f - openStartPressScale) * pressRelease
        val halfW = sourceBoundsInOverlay.width * 0.5f * pressScale
        val halfH = sourceBoundsInOverlay.height * 0.5f * pressScale
        val cx = sourceBoundsInOverlay.center.x
        val cy = sourceBoundsInOverlay.center.y
        Rect(cx - halfW, cy - halfH, cx + halfW, cy + halfH)
    } else {
        sourceBoundsInOverlay
    }
    val localArtInset = if (artworkInsetPx.isFinite()) artworkInsetPx.coerceIn(0f, targetW * 0.45f) else 0f
    val localArtSize = (targetW - 2f * localArtInset).coerceAtLeast(1f)
    val startScale = (effectiveSource.width / localArtSize)
        .coerceIn(AnchoredPreviewMinStartScale, AnchoredPreviewMaxStartScale)
    val startTx = (effectiveSource.left - targetBoundsInOverlay.left) - localArtInset * startScale
    val startTy = (effectiveSource.top - targetBoundsInOverlay.top) - localArtInset * startScale
    val tx = startTx + (0f - startTx) * flightProgress
    val ty = startTy + (0f - startTy) * flightProgress
    val scale = (startScale + (1f - startScale) * flightProgress).coerceAtLeast(0.05f)
    return FloatingPreviewTransform(
        translationX = tx,
        translationY = ty,
        scale = scale,
        alpha = 1f,
        progress = flightProgress.coerceIn(0f, 1f),
    )
}

/**
 * Computes the exact live inner-artwork bounding [Rect] of the floating preview card in overlay
 * pixel coordinates at [flightProgress], matching Layer 3's GPU `graphicsLayer` transform.
 */
internal fun computeFloatingPreviewLiveArtworkBoundsInOverlay(
    sourceBoundsInOverlay: Rect,
    targetBoundsInOverlay: Rect,
    flightProgress: Float,
    artworkInsetPx: Float = 0f,
    artworkAspectRatio: Float = 1f,
    isOpening: Boolean = true,
    openStartPressScale: Float = 1f,
): Rect {
    val targetW = targetBoundsInOverlay.width.coerceAtLeast(1f)
    val localArtInset = if (artworkInsetPx.isFinite()) artworkInsetPx.coerceIn(0f, targetW * 0.45f) else 0f
    val localArtSize = (targetW - 2f * localArtInset).coerceAtLeast(1f)
    val safeAspect = if (artworkAspectRatio.isFinite() && artworkAspectRatio > 0f) {
        artworkAspectRatio.coerceIn(0.4f, 2.5f)
    } else {
        1f
    }
    val transform = computeFloatingPreviewTransform(
        sourceBoundsInOverlay = sourceBoundsInOverlay,
        targetBoundsInOverlay = targetBoundsInOverlay,
        flightProgress = flightProgress,
        artworkInsetPx = localArtInset,
        isOpening = isOpening,
        openStartPressScale = openStartPressScale,
    )
    val hasValidSource = !sourceBoundsInOverlay.isEmpty &&
        sourceBoundsInOverlay.width > 1f &&
        sourceBoundsInOverlay.height > 1f &&
        sourceBoundsInOverlay.left.isFinite() &&
        sourceBoundsInOverlay.top.isFinite()
    val scale = transform.scale
    val artWidth = (localArtSize * scale).coerceAtLeast(1f)
    val artHeight = (artWidth / safeAspect).coerceAtLeast(1f)
    val artLeft: Float
    val artTop: Float
    if (hasValidSource) {
        artLeft = targetBoundsInOverlay.left + transform.translationX + localArtInset * scale
        artTop = targetBoundsInOverlay.top + transform.translationY + localArtInset * scale
    } else {
        val targetH = targetBoundsInOverlay.height.coerceAtLeast(1f)
        artLeft = targetBoundsInOverlay.center.x + transform.translationX + (localArtInset - targetW * 0.5f) * scale
        artTop = targetBoundsInOverlay.center.y + transform.translationY + (localArtInset - targetH * 0.5f) * scale
    }
    return Rect(
        left = artLeft,
        top = artTop,
        right = artLeft + artWidth,
        bottom = artTop + artHeight,
    )
}

/**
 * Smooth ease-out dissolve curve (`1f -> 0f`) for the Liquid Glass menu panel during a
 * preview-tap zoom/navigation handoff (`remain` runs linearly `1f -> 0f` over ~110ms).
 */
internal fun computeFloatingPreviewHandoffMenuAlpha(remain: Float): Float {
    val r = if (remain.isFinite()) remain.coerceIn(0f, 1f) else 0f
    return r * r
}

/**
 * Crisp front-loaded dissolve curve (`1f -> 0f`) for the floating preview card's outer chrome
 * and footer during a preview-tap handoff, vanishing by `remain = 0.35` (~72ms) as the
 * expanding album detail sheet sweeps outward.
 */
internal fun computeFloatingPreviewHandoffChromeAlpha(remain: Float): Float {
    val r = if (remain.isFinite()) remain.coerceIn(0f, 1f) else 0f
    if (r <= 0.35f) return 0f
    val u = ((r - 0.35f) / 0.65f).coerceIn(0f, 1f)
    return smoothstep(0f, 1f, u)
}

internal fun doesSourceOverlapBottomOccluders(
    sourceBoundsInOverlay: Rect,
    bottomCapsulesInOverlay: List<MochiRoundedOccluder>,
): Boolean {
    if (sourceBoundsInOverlay.isEmpty || bottomCapsulesInOverlay.isEmpty()) return false
    return bottomCapsulesInOverlay.any { !it.boundsInWindow.isEmpty && sourceBoundsInOverlay.overlaps(it.boundsInWindow) }
}

/**
 * Checks whether the floating preview card's live animated bounding rect at [flightProgress]
 * actually intersects any rounded chrome occluder in [occludersInOverlay], allowing Layer 3 to
 * skip expensive full-screen `ClipOp.Difference` stencil clipping on every frame where the card
 * is clear of the bottom chrome capsules.
 */
internal fun doesAnimatedPreviewOverlapOccluders(
    sourceBoundsInOverlay: Rect,
    targetBoundsInOverlay: Rect,
    flightProgress: Float,
    artworkInsetPx: Float,
    occludersInOverlay: List<MochiRoundedOccluder>,
    isOpening: Boolean = true,
    openStartPressScale: Float = 1f,
): Boolean {
    if (occludersInOverlay.isEmpty() || targetBoundsInOverlay.isEmpty) return false
    val transform = computeFloatingPreviewTransform(
        sourceBoundsInOverlay = sourceBoundsInOverlay,
        targetBoundsInOverlay = targetBoundsInOverlay,
        flightProgress = flightProgress,
        artworkInsetPx = artworkInsetPx,
        isOpening = isOpening,
        openStartPressScale = openStartPressScale,
    )
    val liveLeft = targetBoundsInOverlay.left + transform.translationX
    val liveTop = targetBoundsInOverlay.top + transform.translationY
    val liveRect = Rect(
        left = liveLeft,
        top = liveTop,
        right = liveLeft + targetBoundsInOverlay.width * transform.scale,
        bottom = liveTop + targetBoundsInOverlay.height * transform.scale,
    )
    return occludersInOverlay.any { !it.boundsInWindow.isEmpty && liveRect.overlaps(it.boundsInWindow) }
}

internal fun doesSourceOverlapTopOccluders(
    sourceBoundsInOverlay: Rect,
    topFeatherInOverlay: MochiTopFeatherOccluder?,
    topCapsulesInOverlay: List<MochiRoundedOccluder>,
): Boolean {
    if (sourceBoundsInOverlay.isEmpty) return false
    if (topFeatherInOverlay != null && sourceBoundsInOverlay.top < topFeatherInOverlay.fadeEndYPx) {
        return true
    }
    return topCapsulesInOverlay.any { !it.boundsInWindow.isEmpty && sourceBoundsInOverlay.overlaps(it.boundsInWindow) }
}

internal fun computeFloatingPreviewTopMaskStrength(
    flightProgress: Float,
    sourceOverlapsTop: Boolean,
): Float {
    if (!sourceOverlapsTop) return 0f
    val f = flightProgress.coerceIn(0f, 1f)
    if (f >= FloatingPreviewTopMaskFadeEnd) return 0f
    return 1f - smoothstep(FloatingPreviewTopMaskFadeStart, FloatingPreviewTopMaskFadeEnd, f)
}

internal fun computeFloatingPreviewSourceRevealAlpha(
    flightProgress: Float,
    isClosing: Boolean,
    previewPlaced: Boolean,
    isVisible: Boolean = true,
    isOverlayMounted: Boolean = true,
    isHandoffExit: Boolean = false,
): Float {
    if (!isOverlayMounted || !previewPlaced || isHandoffExit) return 1f
    if (!isClosing) {
        return if (isVisible) 0f else 1f
    }
    val f = flightProgress.coerceIn(0f, 1f)
    if (f >= FloatingPreviewSourceRevealThreshold) return 0f
    return 1f - smoothstep(0f, FloatingPreviewSourceRevealThreshold, f)
}

/**
 * Panel opacity for the droplet-metaball menu surface.
 * During close the panel dissolves with the absorbed droplet, while open leaves the source
 * anchor only after the droplet has visibly detached.
 */
internal fun computeDropletMetaballPanelAlpha(
    settled: Float,
    absorbed: Float,
    isClosing: Boolean,
    closeFraction: Float = 0f,
): Float = if (isClosing) {
    (1f - smoothstep(0.60f, 0.74f, closeFraction.coerceIn(0f, 1f))).coerceIn(0f, 1f)
} else {
    smoothstep(0.00f, 0.10f, settled).coerceIn(0f, 1f)
}

/**
 * Source trigger visibility while the Cover-mode panel overlaps its anchor.
 * Non-overlapping anchors always stay fully visible.
 */
internal fun computeCoverTriggerSourceAlpha(
    settled: Float,
    isClosing: Boolean,
    overlapsAnchor: Boolean,
    closeFraction: Float = 0f,
): Float {
    if (!overlapsAnchor) return 1f
    return if (isClosing) {
        smoothstep(0.56f, 0.68f, closeFraction.coerceIn(0f, 1f)).coerceIn(0f, 1f)
    } else {
        (1f - smoothstep(0.04f, 0.14f, settled)).coerceIn(0f, 1f)
    }
}

/**
 * Effective metaball smooth radius; tapers to zero while the droplet is re-absorbed on close.
 */
internal fun computeEffectiveMetaballSmoothPx(
    rawFusePx: Float,
    settled: Float,
    isClosing: Boolean,
    closeFraction: Float = 0f,
): Float {
    val safeFuse = if (rawFusePx.isFinite()) rawFusePx.coerceAtLeast(0f) else 0f
    return if (isClosing) {
        (safeFuse * (1f - smoothstep(0.36f, 0.56f, closeFraction.coerceIn(0f, 1f)))).coerceAtLeast(0f)
    } else {
        safeFuse
    }
}

private class PanelContentBlurEffectCache {
    var cachedBlurHalfPx: Int = -1
    var cachedBlurEffect: RenderEffect? = null
}

private class TopFeatherMaskBrushCache {
    private var cachedBucket: Int = -1
    private var cachedSolidEndY: Float = Float.NaN
    private var cachedFadeEndY: Float = Float.NaN
    private var cachedBrush: Brush? = null

    fun obtain(maskStrength: Float, solidEndY: Float, fadeEndY: Float): Brush {
        val clamped = maskStrength.coerceIn(0f, 1f)
        val bucket = (clamped * 64f).roundToInt()
        val existing = cachedBrush
        if (existing != null &&
            cachedBucket == bucket &&
            cachedSolidEndY == solidEndY &&
            cachedFadeEndY == fadeEndY
        ) {
            return existing
        }
        val strength = bucket / 64f
        val topAlpha = (1f - strength).coerceIn(0f, 1f)
        val safeFadeEnd = fadeEndY.coerceAtLeast(1f)
        val safeSolidEnd = solidEndY.coerceIn(0f, safeFadeEnd)
        val span = (safeFadeEnd - safeSolidEnd).coerceAtLeast(1f)
        val created = Brush.verticalGradient(
            0.00f to Color.White.copy(alpha = topAlpha),
            0.25f to Color.White.copy(alpha = topAlpha + (1f - topAlpha) * 0.15625f),
            0.50f to Color.White.copy(alpha = topAlpha + (1f - topAlpha) * 0.50f),
            0.75f to Color.White.copy(alpha = topAlpha + (1f - topAlpha) * 0.84375f),
            1.00f to Color.White,
            startY = safeSolidEnd,
            endY = safeSolidEnd + span,
        )
        cachedBucket = bucket
        cachedSolidEndY = solidEndY
        cachedFadeEndY = fadeEndY
        cachedBrush = created
        return created
    }
}

private fun buildRoundedOccludersPath(occluders: List<MochiRoundedOccluder>): Path =
    Path().apply {
        for (occluder in occluders) {
            val rect = occluder.boundsInWindow
            if (rect.isEmpty || rect.width <= 0.5f || rect.height <= 0.5f) continue
            val r = occluder.cornerRadiusPx.coerceIn(0f, min(rect.width, rect.height) * 0.5f)
            addRoundRect(RoundRect(rect = rect, cornerRadius = CornerRadius(r, r)))
        }
    }

/**
 * Registered hit-target entry inside [MochiMenuTargetRegistry] in untransformed content coordinates.
 */
@Immutable
internal data class MochiMenuTargetEntry(
    val key: String,
    val boundsInContent: Rect,
    val cornerRadiusPx: Float,
    val enabled: Boolean,
    val onSelect: () -> Unit,
) {
    fun contains(pointInContent: Offset): Boolean {
        if (!enabled || boundsInContent.isEmpty) return false
        return pointInContent.x >= boundsInContent.left &&
            pointInContent.x <= boundsInContent.right &&
            pointInContent.y >= boundsInContent.top &&
            pointInContent.y <= boundsInContent.bottom
    }
}

/**
 * Untransformed target registry supporting quick-action tiles, menu items, and custom menu rows
 * inside [MochiAnchoredMenuOverlay].
 */
@Stable
internal class MochiMenuTargetRegistry {
    private val _entries = mutableStateMapOf<String, MochiMenuTargetEntry>()
    private val nodes = LinkedHashMap<String, RegisteredNode>()

    internal var contentCoordinates: LayoutCoordinates? = null
        private set

    var panelWidthPx: Float = 0f
    var densityPx: Float = 3f

    val entries: Map<String, MochiMenuTargetEntry>
        get() = _entries

    fun get(key: String): MochiMenuTargetEntry? = _entries[key]

    fun setContentCoordinates(coords: LayoutCoordinates) {
        if (!coords.isAttached) return
        contentCoordinates = coords
        if (nodes.isNotEmpty()) {
            val iter = nodes.entries.iterator()
            while (iter.hasNext()) {
                val (key, node) = iter.next()
                if (!node.coords.isAttached) {
                    iter.remove()
                    continue
                }
                val entry = resolveEntry(key, coords, node)
                if (entry != null && _entries[key] != entry) {
                    _entries[key] = entry
                }
            }
        }
    }

    fun registerNode(
        key: String,
        coords: LayoutCoordinates,
        explicitCornerRadiusPx: Float?,
        enabled: Boolean,
        onSelect: () -> Unit,
    ) {
        if (!coords.isAttached) return
        val node = RegisteredNode(coords, explicitCornerRadiusPx, enabled, onSelect)
        nodes[key] = node
        val container = contentCoordinates
        if (container != null && container.isAttached) {
            val entry = resolveEntry(key, container, node)
            if (entry != null && _entries[key] != entry) {
                _entries[key] = entry
            }
        }
    }

    fun unregister(key: String) {
        nodes.remove(key)
        _entries.remove(key)
    }

    fun clear() {
        nodes.clear()
        _entries.clear()
        contentCoordinates = null
    }

    fun hitTest(pointInContent: Offset): MochiMenuTargetEntry? {
        if (!pointInContent.x.isFinite() || !pointInContent.y.isFinite()) return null
        for (entry in _entries.values) {
            if (entry.contains(pointInContent)) return entry
        }
        return null
    }

    fun hitTestForDrag(
        pointInContent: Offset,
        bridgeRadiusPx: Float = AnchoredMenuDragBridgeRadiusDp * densityPx,
    ): MochiMenuTargetEntry? {
        if (!pointInContent.x.isFinite() || !pointInContent.y.isFinite()) return null
        hitTest(pointInContent)?.let { return it }

        // Never jump across a disabled item onto its neighbor.
        for (entry in _entries.values) {
            val r = entry.boundsInContent
            if (!entry.enabled && !r.isEmpty &&
                pointInContent.x >= r.left && pointInContent.x <= r.right &&
                pointInContent.y >= r.top && pointInContent.y <= r.bottom
            ) {
                return null
            }
        }

        val safeRadius = if (bridgeRadiusPx.isFinite()) bridgeRadiusPx.coerceAtLeast(0f) else 0f
        if (safeRadius <= 0f) return null

        var minLeft = Float.POSITIVE_INFINITY
        var minTop = Float.POSITIVE_INFINITY
        var maxRight = Float.NEGATIVE_INFINITY
        var maxBottom = Float.NEGATIVE_INFINITY
        for (entry in _entries.values) {
            val r = entry.boundsInContent
            if (!entry.enabled || r.isEmpty) continue
            if (r.left < minLeft) minLeft = r.left
            if (r.top < minTop) minTop = r.top
            if (r.right > maxRight) maxRight = r.right
            if (r.bottom > maxBottom) maxBottom = r.bottom
        }
        if (!minLeft.isFinite()) return null

        val sideTol = if (panelWidthPx > 0f) {
            max(minLeft, panelWidthPx - maxRight).coerceIn(0f, 12f * densityPx)
        } else {
            8f * densityPx
        }
        if (pointInContent.y < minTop || pointInContent.y > maxBottom ||
            pointInContent.x < minLeft - sideTol || pointInContent.x > maxRight + sideTol
        ) {
            return null
        }

        val maxDistSq = safeRadius * safeRadius
        var best: MochiMenuTargetEntry? = null
        var bestDistSq = Float.POSITIVE_INFINITY
        for (entry in _entries.values) {
            val r = entry.boundsInContent
            if (!entry.enabled || r.isEmpty) continue
            val cx = pointInContent.x.coerceIn(r.left, r.right)
            val cy = pointInContent.y.coerceIn(r.top, r.bottom)
            val dx = pointInContent.x - cx
            val dy = pointInContent.y - cy
            val distSq = dx * dx + dy * dy
            if (distSq <= maxDistSq && distSq < bestDistSq) {
                bestDistSq = distSq
                best = entry
            }
        }
        return best
    }

    private fun resolveEntry(
        key: String,
        containerCoords: LayoutCoordinates,
        node: RegisteredNode,
    ): MochiMenuTargetEntry? {
        val bounds = runCatching {
            containerCoords.localBoundingBoxOf(node.coords, clipBounds = false)
        }.getOrNull() ?: return null
        if (bounds.isEmpty) return null
        val radiusPx = node.explicitCornerRadiusPx?.coerceIn(0f, bounds.minDimension * 0.5f)
            ?: min(bounds.height * 0.5f, 22f * densityPx)
        return MochiMenuTargetEntry(
            key = key,
            boundsInContent = bounds,
            cornerRadiusPx = radiusPx,
            enabled = node.enabled,
            onSelect = node.onSelect,
        )
    }

    private data class RegisteredNode(
        val coords: LayoutCoordinates,
        val explicitCornerRadiusPx: Float?,
        val enabled: Boolean,
        val onSelect: () -> Unit,
    )
}

internal val LocalMochiMenuTargetRegistry: ProvidableCompositionLocal<MochiMenuTargetRegistry?> =
    compositionLocalOf { null }

/**
 * Scope passed to [MochiAnchoredMenuOverlay]'s `customContent` slot.
 *
 * Reads `hoveredTargetKey` lazily via provider so menus that don't inspect hover state inside
 * `customContent` incur zero recompositions during 120Hz drag-select scrubbing.
 */
@Stable
public class MochiAnchoredMenuScope internal constructor(
    private val hoveredTargetKeyProvider: () -> String?,
    public val isDarkSurface: Boolean,
    public val dismiss: () -> Unit,
) {
    public val hoveredTargetKey: String?
        get() = hoveredTargetKeyProvider()
}

/**
 * Registers a composable row or tile inside [MochiAnchoredMenuOverlay]'s `customContent` slot so
 * it participates in Mochi's dual-spring trailing highlight pill, fingertip glow, and continuous
 * drag-to-select handoff.
 */
@Composable
public fun Modifier.mochiMenuTarget(
    key: String,
    enabled: Boolean = true,
    cornerRadius: Dp = Dp.Unspecified,
    onSelect: () -> Unit,
): Modifier {
    val registry = LocalMochiMenuTargetRegistry.current ?: return this
    val density = LocalDensity.current
    val currentOnSelect by rememberUpdatedState(onSelect)

    DisposableEffect(registry, key) {
        onDispose { registry.unregister(key) }
    }

    return this.onPlaced { coords ->
        if (!coords.isAttached) return@onPlaced
        val radiusPx = if (cornerRadius != Dp.Unspecified) {
            with(density) { cornerRadius.toPx() }
        } else {
            null
        }
        registry.registerNode(
            key = key,
            coords = coords,
            explicitCornerRadiusPx = radiusPx,
            enabled = enabled,
            onSelect = { currentOnSelect() },
        )
    }
}

/**
 * State and external zero-lift drag-to-select controller for [MochiAnchoredMenuOverlay].
 *
 * Allows long-press / press-drag triggers (such as song rows, album cards, or the MiniPlayer bar)
 * to stream live window pointer coordinates straight into an opening Mochi menu without lifting
 * the finger, while exposing [isOverlayMounted], [isTriggerHidden], and [morphProgress] so source
 * triggers can hide cleanly while covered.
 */
@Stable
public class MochiAnchoredMenuController {
    /** True while the overlay is mounted (opening, settled open, or closing morph). */
    public var isOverlayMounted: Boolean by mutableStateOf(false)
        internal set

    /** True when the Cover-mode morph or floating preview owns the source trigger/card slot. */
    public var isTriggerHidden: Boolean by mutableStateOf(false)
        internal set

    /**
     * Continuous visibility alpha (`0f..1f`) for the underlying source trigger/card.
     * `0f` while fully covered/lifted; smoothly ramps `0f -> 1f` across floating-preview close
     * landing so occluded covers behind translucent chrome crossfade back with zero 1-frame pop.
     */
    public var sourceVisibilityAlpha: Float by mutableFloatStateOf(1f)
        internal set

    /** Current morph openness progress in `0f..1f`. */
    public var morphProgress: Float by mutableFloatStateOf(0f)
        internal set

    /** Key of the currently hovered menu target, or `null`. */
    public var hoveredTargetKey: String? by mutableStateOf(null)
        internal set

    /** True while an external trigger is actively streaming drag-select coordinates. */
    public var isExternalDragging: Boolean by mutableStateOf(false)
        internal set

    internal var externalDragOriginInWindow: Offset? by mutableStateOf(null)
    internal var externalPointerInWindow: Offset? by mutableStateOf(null)
    internal var externalMovedBeyondThreshold: Boolean by mutableStateOf(false)
    public var isMenuReadyForScrub: Boolean by mutableStateOf(false)
        internal set

    internal var onEvaluateExternalPointer: ((Offset, Boolean) -> String?)? = null
    internal var onCommitExternalTarget: ((String) -> Unit)? = null
    internal var onExternalReleaseOutside: (() -> Unit)? = null

    /**
     * Begins an external zero-lift press-drag-select session in Android Window coordinates.
     */
    public fun startExternalDrag(
        pointerInWindow: Offset,
        movedBeyondThreshold: Boolean = false,
    ) {
        if (!pointerInWindow.x.isFinite() || !pointerInWindow.y.isFinite()) return
        isExternalDragging = true
        externalDragOriginInWindow = pointerInWindow
        externalPointerInWindow = pointerInWindow
        externalMovedBeyondThreshold = movedBeyondThreshold
        refreshExternalHover()
    }

    /**
     * Streams a live window-coordinate pointer position during an external drag session.
     */
    public fun updateExternalDrag(
        pointerInWindow: Offset,
        dragThresholdPx: Float = 0f,
    ) {
        if (!isExternalDragging) return
        if (!pointerInWindow.x.isFinite() || !pointerInWindow.y.isFinite()) return
        externalPointerInWindow = pointerInWindow
        val origin = externalDragOriginInWindow
        if (!externalMovedBeyondThreshold && origin != null) {
            val safeThreshold = if (dragThresholdPx.isFinite()) dragThresholdPx.coerceAtLeast(0f) else 0f
            if ((pointerInWindow - origin).getDistance() >= safeThreshold) {
                externalMovedBeyondThreshold = true
            }
        }
        refreshExternalHover()
    }

    /**
     * Completes an active external drag session on finger up.
     *
     * Returns `true` when an enabled target was committed, or `false` when the menu stayed open
     * (lifted in place without dragging) or released outside all targets.
     */
    public fun finishExternalDrag(
        finalPointerInWindow: Offset? = null,
        dismissIfReleasedOutside: Boolean = false,
    ): Boolean {
        if (!isExternalDragging) return false
        if (finalPointerInWindow != null &&
            finalPointerInWindow.x.isFinite() &&
            finalPointerInWindow.y.isFinite()
        ) {
            externalPointerInWindow = finalPointerInWindow
            refreshExternalHover()
        }
        val targetKey = if (isMenuReadyForScrub) hoveredTargetKey else null
        val didMove = externalMovedBeyondThreshold
        clearExternalDrag()

        if (targetKey != null && didMove) {
            onCommitExternalTarget?.invoke(targetKey)
            return true
        }
        if (didMove && dismissIfReleasedOutside) {
            onExternalReleaseOutside?.invoke()
        }
        return false
    }

    /** Cancels an active external drag session without committing any item. */
    public fun cancelExternalDrag() {
        clearExternalDrag()
    }

    /** Returns `true` when [anchorBoundsInWindow] is currently inside the 280ms reopen-suppression window. */
    public fun isReopenSuppressed(anchorBoundsInWindow: Rect?): Boolean =
        MochiReopenSuppression.isSuppressed(anchorBoundsInWindow)

    /** Records a reopen-suppression window for [anchorBoundsInWindow]. */
    public fun recordDismiss(anchorBoundsInWindow: Rect?) {
        MochiReopenSuppression.recordDismiss(anchorBoundsInWindow)
    }

    internal fun refreshExternalHover() {
        val ptr = externalPointerInWindow
        if (!isExternalDragging || ptr == null || !isMenuReadyForScrub) {
            if (isExternalDragging) hoveredTargetKey = null
            return
        }
        val hit = onEvaluateExternalPointer?.invoke(ptr, externalMovedBeyondThreshold)
        hoveredTargetKey = hit
        if (hit != null) {
            externalMovedBeyondThreshold = true
        }
    }

    private fun clearExternalDrag() {
        isExternalDragging = false
        externalDragOriginInWindow = null
        externalPointerInWindow = null
        externalMovedBeyondThreshold = false
        hoveredTargetKey = null
    }
}

/** Remembers a [MochiAnchoredMenuController] for driving [MochiAnchoredMenuOverlay]. */
@Composable
public fun rememberMochiAnchoredMenuController(): MochiAnchoredMenuController =
    remember { MochiAnchoredMenuController() }

/**
 * Unified Liquid Glass anchored menu overlay powered by Mochi's `DropdownMorph`, `LiquidPanelGlass`,
 * `MochiRubberBand`, G2 continuous squircle, dual-spring trailing highlight pill, fingertip glow,
 * and Cover-mode anti-misclick guard.
 *
 * Supports:
 * - [MochiOpenMode.Cover] (flush over trigger button with compact-anchor anti-misclick guard) and
 *   [MochiOpenMode.Detach] (non-overlapping popover separated by [anchorGap]).
 * - Optional [headerContent], 3-column [quickActions], grouped [items], or arbitrary [customContent]
 *   with [Modifier.mochiMenuTarget] drag-select registration.
 * - Zero-lift external press-drag handoff via [controller].
 * - Live zero-duplicate-recording backdrop via [externalBackdrop] or `ProvideMochiExternalBackdrop`,
 *   with [isDarkSurfaceOverride] for dark artwork / immersive media surfaces even in Light mode.
 */
@Composable
public fun MochiAnchoredMenuOverlay(
    visible: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    anchorBoundsInWindow: Rect? = null,
    anchorYFraction: Float = 0.5f,
    openMode: MochiOpenMode = MochiOpenMode.Cover,
    align: MochiAlign = MochiAlign.End,
    anchorGap: Dp = 0.dp,
    preferAbove: Boolean = false,
    panelWidth: Dp = 244.dp,
    maxHeight: Dp = 520.dp,
    panelCornerRadius: Dp = 32.dp,
    externalBackdrop: MochiBackdrop? = null,
    isDarkSurfaceOverride: Boolean? = null,
    scrimColor: Color = Color.Transparent,
    controller: MochiAnchoredMenuController = rememberMochiAnchoredMenuController(),
    autoDismissOnSelect: Boolean = true,
    dismissDelayMillis: Long = 100L,
    immediateDismissEpoch: Long = 0L,
    headerContent: (@Composable () -> Unit)? = null,
    quickActions: List<MochiQuickAction> = emptyList(),
    items: List<MochiAnchoredMenuItem> = emptyList(),
    onMorphProgress: ((Float) -> Unit)? = null,
    onCollapseFinished: (() -> Unit)? = null,
    scrimTestTag: String? = null,
    panelTestTag: String? = null,
    floatingPreview: MochiFloatingPreviewSpec? = null,
    floatingPreviewContent: (@Composable (previewState: MochiFloatingPreviewRenderState, targetWidthDp: Dp) -> Unit)? = null,
    customContent: (@Composable MochiAnchoredMenuScope.() -> Unit)? = null,
) {
    val progress = remember { Animatable(0f) }
    var overlayVisible by remember { mutableStateOf(false) }
    var closeFrom by remember { mutableStateOf<Float?>(null) }
    var previewExitMode by remember { mutableStateOf(FloatingPreviewExitMode.RETURN_TO_SOURCE) }
    var handoffFrozenFlight by remember { mutableStateOf<Float?>(null) }
    var measured by remember { mutableStateOf(false) }
    var lastAnchorBounds by remember { mutableStateOf(anchorBoundsInWindow) }
    var lastFloatingPreview by remember { mutableStateOf(floatingPreview) }
    var lastFloatingPreviewContent by remember { mutableStateOf(floatingPreviewContent) }
    if (visible && anchorBoundsInWindow != null && !anchorBoundsInWindow.isEmpty) {
        lastAnchorBounds = anchorBoundsInWindow
    } else if (visible && anchorBoundsInWindow == null) {
        lastAnchorBounds = null
    }
    if (visible) {
        lastFloatingPreview = floatingPreview
        lastFloatingPreviewContent = floatingPreviewContent
    }

    val reduceMotion = mochiReduceMotion()
    val framePeriod = rememberFramePeriodNanos()
    val currentVisible by rememberUpdatedState(visible)
    val currentOnDismiss by rememberUpdatedState(onDismissRequest)
    val currentOnMorphProgress by rememberUpdatedState(onMorphProgress)
    val currentOnCollapseFinished by rememberUpdatedState(onCollapseFinished)

    // Scale morph duration cleanly when Debug Motion Lab adjusts MochiTheme.motionScheme stiffness.
    val motionStiffness = (MochiTheme.motionScheme.defaultSpatial as? SpringSpec<*>)?.stiffness ?: DefaultSpatialBaselineStiffness
    val timeScale = remember(motionStiffness) {
        sqrt((motionStiffness / DefaultSpatialBaselineStiffness).coerceIn(0.01f, 4f))
    }

    var lastImmediateEpoch by remember { mutableLongStateOf(immediateDismissEpoch) }
    if (immediateDismissEpoch != lastImmediateEpoch) {
        lastImmediateEpoch = immediateDismissEpoch
        if (!visible && overlayVisible) {
            overlayVisible = false
            measured = false
            closeFrom = null
            previewExitMode = FloatingPreviewExitMode.RETURN_TO_SOURCE
            handoffFrozenFlight = null
            controller.isOverlayMounted = false
            controller.isTriggerHidden = false
            controller.sourceVisibilityAlpha = 1f
            controller.morphProgress = 0f
            controller.isMenuReadyForScrub = false
            controller.cancelExternalDrag()
            currentOnMorphProgress?.invoke(0f)
            currentOnCollapseFinished?.invoke()
        }
    }

    LaunchedEffect(immediateDismissEpoch) {
        if (immediateDismissEpoch != 0L && !currentVisible && progress.value > 0f) {
            progress.snapTo(0f)
        }
    }

    LaunchedEffect(visible, reduceMotion, timeScale) {
        if (visible) {
            previewExitMode = FloatingPreviewExitMode.RETURN_TO_SOURCE
            handoffFrozenFlight = null
            if (reduceMotion) {
                closeFrom = null
                overlayVisible = true
                controller.isOverlayMounted = true
                progress.snapTo(1f)
                return@LaunchedEffect
            }
            val closing = closeFrom
            if (closing != null && progress.value > 0f) {
                progress.snapTo(morphReopenProgress(closing, progress.value))
            }
            closeFrom = null
            val fresh = !overlayVisible
            overlayVisible = true
            controller.isOverlayMounted = true
            if (fresh) {
                snapshotFlow { measured }.first { it }
                awaitFrameSettle(framePeriod)
            }
            val ms = ((MorphOpenSeconds * 1000f * (1f - progress.value)) / timeScale).toInt().coerceAtLeast(1)
            progress.animateTo(1f, tween(ms, easing = LinearEasing))
        } else if (overlayVisible) {
            controller.cancelExternalDrag()
            controller.isMenuReadyForScrub = false
            if (reduceMotion) {
                closeFrom = null
                previewExitMode = FloatingPreviewExitMode.RETURN_TO_SOURCE
                handoffFrozenFlight = null
                progress.snapTo(0f)
                overlayVisible = false
                measured = false
                controller.isOverlayMounted = false
                controller.isTriggerHidden = false
                controller.sourceVisibilityAlpha = 1f
                controller.morphProgress = 0f
                currentOnMorphProgress?.invoke(0f)
                currentOnCollapseFinished?.invoke()
                return@LaunchedEffect
            }
            closeFrom = progress.value.coerceAtLeast(1e-3f)
            val hasActivePreview = lastFloatingPreview != null && lastFloatingPreviewContent != null
            val closeSeconds = when {
                hasActivePreview && previewExitMode != FloatingPreviewExitMode.RETURN_TO_SOURCE ->
                    FloatingPreviewHandoffSeconds
                hasActivePreview -> FloatingPreviewCloseSeconds
                else -> MorphCloseSeconds
            }
            val ms = ((closeSeconds * 1000f) / timeScale).toInt().coerceAtLeast(1)
            progress.animateTo(0f, tween(ms, easing = LinearEasing))
            overlayVisible = false
            measured = false
            closeFrom = null
            previewExitMode = FloatingPreviewExitMode.RETURN_TO_SOURCE
            handoffFrozenFlight = null
            controller.isOverlayMounted = false
            controller.isTriggerHidden = false
            controller.sourceVisibilityAlpha = 1f
            controller.morphProgress = 0f
            currentOnMorphProgress?.invoke(0f)
            currentOnCollapseFinished?.invoke()
        }
    }

    DisposableEffect(controller) {
        onDispose {
            controller.isOverlayMounted = false
            controller.isTriggerHidden = false
            controller.sourceVisibilityAlpha = 1f
            controller.morphProgress = 0f
            controller.isMenuReadyForScrub = false
            controller.cancelExternalDrag()
        }
    }

    BackHandler(enabled = visible) {
        MochiReopenSuppression.recordDismiss(lastAnchorBounds)
        currentOnDismiss()
    }

    if (!overlayVisible) return

    val needsBackdrop = externalBackdrop != null || glassOn(GlassRole.Menu) || glassOn(GlassRole.Control)
    InWindowOverlay(
        leaving = { !currentVisible },
        needsBackdrop = needsBackdrop,
    ) {
        AnchoredMenuOverlaySurface(
            modifier = modifier,
            visible = visible,
            progress = progress,
            closeFromProvider = { closeFrom },
            previewExitModeProvider = { previewExitMode },
            handoffFrozenFlightProvider = { handoffFrozenFlight },
            onPreviewHandoffStarted = { mode, frozenFlight ->
                previewExitMode = mode
                handoffFrozenFlight = frozenFlight
            },
            anchorBoundsInWindow = lastAnchorBounds,
            anchorYFraction = anchorYFraction,
            openMode = openMode,
            align = align,
            anchorGap = anchorGap,
            preferAbove = preferAbove,
            panelWidth = panelWidth,
            maxHeight = maxHeight,
            panelCornerRadius = panelCornerRadius,
            externalBackdrop = externalBackdrop,
            isDarkSurfaceOverride = isDarkSurfaceOverride,
            scrimColor = scrimColor,
            controller = controller,
            autoDismissOnSelect = autoDismissOnSelect,
            dismissDelayMillis = dismissDelayMillis,
            headerContent = headerContent,
            quickActions = quickActions,
            items = items,
            scrimTestTag = scrimTestTag,
            panelTestTag = panelTestTag,
            floatingPreview = lastFloatingPreview,
            floatingPreviewContent = lastFloatingPreviewContent,
            customContent = customContent,
            onMeasured = { measured = true },
            onMorphProgress = { p -> currentOnMorphProgress?.invoke(p) },
            onDismissRequest = { currentOnDismiss() },
        )
    }
}

@Composable
private fun AnchoredMenuOverlaySurface(
    modifier: Modifier,
    visible: Boolean,
    progress: Animatable<Float, *>,
    closeFromProvider: () -> Float?,
    previewExitModeProvider: () -> FloatingPreviewExitMode,
    handoffFrozenFlightProvider: () -> Float?,
    onPreviewHandoffStarted: (FloatingPreviewExitMode, Float) -> Unit,
    anchorBoundsInWindow: Rect?,
    anchorYFraction: Float,
    openMode: MochiOpenMode,
    align: MochiAlign,
    anchorGap: Dp,
    preferAbove: Boolean,
    panelWidth: Dp,
    maxHeight: Dp,
    panelCornerRadius: Dp,
    externalBackdrop: MochiBackdrop?,
    isDarkSurfaceOverride: Boolean?,
    scrimColor: Color,
    controller: MochiAnchoredMenuController,
    autoDismissOnSelect: Boolean,
    dismissDelayMillis: Long,
    headerContent: (@Composable () -> Unit)?,
    quickActions: List<MochiQuickAction>,
    items: List<MochiAnchoredMenuItem>,
    scrimTestTag: String?,
    panelTestTag: String?,
    floatingPreview: MochiFloatingPreviewSpec?,
    floatingPreviewContent: (@Composable (previewState: MochiFloatingPreviewRenderState, targetWidthDp: Dp) -> Unit)?,
    customContent: (@Composable MochiAnchoredMenuScope.() -> Unit)?,
    onMeasured: () -> Unit,
    onMorphProgress: (Float) -> Unit,
    onDismissRequest: () -> Unit,
) {
    val view = LocalView.current
    val density = LocalDensity.current
    val dens = density.density
    val reduceMotion = mochiReduceMotion()
    val scope = rememberCoroutineScope()
    val haptics = remember(view) { MochiHaptics(view, MochiHapticProfile.IosLike) }
    val resolvedDark = isDarkSurfaceOverride ?: MochiTheme.colorScheme.isDark
    val activeFloatingPreview = if (floatingPreview != null && floatingPreviewContent != null) floatingPreview else null
    val activeFloatingPreviewContent = if (activeFloatingPreview != null) floatingPreviewContent else null
    val hasFloatingPreview = activeFloatingPreview != null
    val cover = openMode == MochiOpenMode.Cover && !hasFloatingPreview
    val useDropletMetaball = !hasFloatingPreview && cover && !reduceMotion
    val scrollState = rememberScrollState()
    var flingJob by remember { mutableStateOf<Job?>(null) }
    val targetRegistry = remember { MochiMenuTargetRegistry() }
    val clipShapeCache = remember { PanelClipShapeCache() }

    var overlayPosInWindow by remember { mutableStateOf<Offset?>(null) }
    var overlayOriginOnScreen by remember { mutableStateOf<Offset?>(null) }
    var containerSize by remember { mutableStateOf(Size.Zero) }
    var measuredContentHeight by remember { mutableFloatStateOf(0f) }
    var measuredPreviewHeight by remember { mutableFloatStateOf(0f) }
    var measuredPreviewWidth by remember { mutableFloatStateOf(0f) }
    var internalPointerOnScreen by remember { mutableStateOf<Offset?>(null) }
    var closingScheduled by remember { mutableStateOf(false) }
    var previewPlaced by remember { mutableStateOf(false) }

    LaunchedEffect(activeFloatingPreview) {
        measuredPreviewHeight = 0f
        measuredPreviewWidth = 0f
        previewPlaced = false
    }

    LaunchedEffect(visible) {
        if (visible) {
            closingScheduled = false
            flingJob?.cancel()
            flingJob = null
            if (scrollState.value != 0) {
                scrollState.scrollTo(0)
            }
        } else {
            flingJob?.cancel()
            flingJob = null
        }
    }

    val currentVisible by rememberUpdatedState(visible)
    val currentOnDismiss by rememberUpdatedState(onDismissRequest)
    val currentAnchorInWindow by rememberUpdatedState(anchorBoundsInWindow)
    val currentAutoDismiss by rememberUpdatedState(autoDismissOnSelect)
    val currentDismissDelay by rememberUpdatedState(dismissDelayMillis)

    val dismissWithSuppression: () -> Unit = remember {
        {
            MochiReopenSuppression.recordDismiss(currentAnchorInWindow)
            if (currentVisible) {
                currentOnDismiss()
            }
        }
    }

    val commitTargetByKey: (String, Boolean) -> Unit = remember {
        { key, allowAutoDismiss ->
            val entry = targetRegistry.get(key)
            if (entry != null && entry.enabled && !closingScheduled) {
                haptics.confirm()
                entry.onSelect()
                if (allowAutoDismiss && currentAutoDismiss) {
                    closingScheduled = true
                    MochiReopenSuppression.recordDismiss(currentAnchorInWindow)
                    scope.launch {
                        if (!reduceMotion && currentDismissDelay > 0L) {
                            delay(currentDismissDelay)
                        }
                        if (currentVisible) {
                            currentOnDismiss()
                        }
                    }
                }
            }
        }
    }

    // Active pointer in screen coordinates (either internal panel drag or external trigger drag).
    val activePointerOnScreen: () -> Offset? = {
        internalPointerOnScreen ?: controller.externalPointerInWindow?.let { ext ->
            ext + view.windowOriginOnScreen()
        }
    }

    var latestTargetOnScreen by remember { mutableStateOf(Rect.Zero) }
    var latestUpward by remember { mutableStateOf(false) }

    val rubber = rememberMochiRubberBandState(
        pointer = activePointerOnScreen,
        bounds = { latestTargetOnScreen },
        maxPull = AnchoredMenuRubberMaxDp.dp,
        adjust = { towardButtonResist(it, latestUpward) },
    )

    // Haptic tick when hovered target changes.
    LaunchedEffect(controller) {
        snapshotFlow { controller.hoveredTargetKey }.distinctUntilChanged().collect { key ->
            if (key != null) haptics.tick()
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .onGloballyPositioned { coords ->
                if (coords.isAttached) {
                    val posWin = coords.positionInWindow()
                    overlayPosInWindow = posWin
                    overlayOriginOnScreen = posWin + view.windowOriginOnScreen()
                    containerSize = coords.size.toSize()
                }
            },
    ) {
        // Layer 0: Sibling full-screen dismiss scrim behind the panel (never intercepts panel touches).
        Box(
            modifier = Modifier
                .fillMaxSize()
                .drawBehind {
                    if (scrimColor.alpha > 0f) {
                        val scrimAlpha = if (hasFloatingPreview) {
                            when (previewExitModeProvider()) {
                                FloatingPreviewExitMode.HANDOFF_ZOOM -> 0f
                                FloatingPreviewExitMode.HANDOFF_NAVIGATE -> {
                                    val from = closeFromProvider()
                                    val remain = if (from == null) {
                                        1f
                                    } else {
                                        (progress.value / from.coerceAtLeast(1e-3f)).coerceIn(0f, 1f)
                                    }
                                    val frozen = handoffFrozenFlightProvider() ?: 1f
                                    smoothstep(0f, 0.5f, frozen) * computeFloatingPreviewHandoffMenuAlpha(remain)
                                }
                                FloatingPreviewExitMode.RETURN_TO_SOURCE -> {
                                    val flight = computeFloatingPreviewFlightProgress(
                                        linearProgress = progress.value,
                                        closeFrom = closeFromProvider(),
                                        reduceMotion = reduceMotion,
                                    )
                                    smoothstep(0f, 0.5f, flight)
                                }
                            }
                        } else {
                            smoothstep(0f, 0.4f, progress.value)
                        }
                        if (scrimAlpha > 0.002f) {
                            drawRect(scrimColor, alpha = scrimAlpha)
                        }
                    }
                }
                .then(
                    if (scrimTestTag != null) {
                        Modifier.testTag(scrimTestTag)
                    } else {
                        Modifier
                    },
                )
                .semantics {
                    onClick {
                        dismissWithSuppression()
                        true
                    }
                }
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        down.consume()
                        val wasVisible = currentVisible
                        if (wasVisible) {
                            dismissWithSuppression()
                        } else {
                            MochiReopenSuppression.recordDismiss(currentAnchorInWindow)
                        }
                        try {
                            while (true) {
                                val event = awaitPointerEvent(pass = PointerEventPass.Initial)
                                event.changes.forEach { it.consume() }
                                if (event.changes.none { it.pressed }) break
                            }
                        } finally {
                            if (wasVisible) {
                                MochiReopenSuppression.recordDismiss(currentAnchorInWindow)
                            }
                        }
                    }
                },
        )

        val posWin = overlayPosInWindow ?: return@Box
        val originScreen = overlayOriginOnScreen ?: return@Box
        if (containerSize == Size.Zero) return@Box

        val safeTop = WindowInsets.statusBars.getTop(density).toFloat()
        val safeBottom = WindowInsets.navigationBars.getBottom(density).toFloat()
        val marginPx = with(density) { AnchoredMenuScreenMarginDp.dp.toPx() }
        val gapPx = with(density) { anchorGap.toPx() }
        val panelWidthPx = with(density) { panelWidth.toPx() }
        val maxHeightPx = with(density) { maxHeight.toPx() }
        val cornerPx = with(density) { panelCornerRadius.toPx() }

        val physicalAnchorInOverlay = anchorBoundsInWindow
            ?.takeIf { !it.isEmpty }
            ?.translate(-posWin.x, -posWin.y)

        val effectiveAnchor = physicalAnchorInOverlay ?: run {
            val cx = containerSize.width * 0.5f
            val cy = (containerSize.height * anchorYFraction.coerceIn(0.1f, 0.9f))
                .coerceIn(safeTop + marginPx + 24f, max(safeTop + marginPx + 24f, containerSize.height - safeBottom - marginPx - 24f))
            val half = 24f * dens
            Rect(cx - half, cy - half, cx + half, cy + half)
        }
        val effectiveAlign = if (physicalAnchorInOverlay == null) MochiAlign.Center else align

        val estimatedHeightPx = if (measuredContentHeight > 0f) {
            measuredContentHeight
        } else {
            val quickH = if (quickActions.isNotEmpty()) 80f * dens else 0f
            val itemsH = items.size * 46f * dens
            val headerH = if (headerContent != null) 64f * dens else 0f
            val fallback = (quickH + itemsH + headerH + 24f * dens).coerceIn(120f * dens, maxHeightPx)
            fallback
        }

        val previewSourceInOverlay = activeFloatingPreview?.sourceBoundsInWindow?.translate(-posWin.x, -posWin.y)
        val previewPlacement = if (activeFloatingPreview != null && previewSourceInOverlay != null) {
            val previewHorizMarginPx = with(density) { AnchoredPreviewHorizMarginDp.dp.toPx() }
            val previewGapPx = if (gapPx > 0f) gapPx else with(density) { AnchoredPreviewDefaultGapDp.dp.toPx() }
            val preferredPreviewWidthPx = with(density) { activeFloatingPreview.preferredWidthDp.toPx() }
            val previewFooterHeightPx = with(density) { activeFloatingPreview.footerHeightDp.toPx() }
            computeAnchoredFloatingPreviewPlacement(
                containerW = containerSize.width,
                containerH = containerSize.height,
                safeTop = safeTop,
                safeBottom = safeBottom,
                horizMargin = previewHorizMarginPx,
                gap = previewGapPx,
                sourceBoundsInWindow = previewSourceInOverlay,
                preferredWidthPx = preferredPreviewWidthPx,
                footerHeightPx = previewFooterHeightPx,
                menuWidthPx = panelWidthPx,
                measuredMenuHeightPx = estimatedHeightPx,
                menuMaxHeightPx = maxHeightPx,
                density = dens,
                measuredPreviewHeightPx = measuredPreviewHeight.takeIf { it > 0f },
                measuredPreviewWidthPx = measuredPreviewWidth.takeIf { it > 0f },
                artworkAspectRatio = activeFloatingPreview.artworkAspectRatio,
            )
        } else {
            null
        }

        val target: Rect
        val upward: Boolean
        val morphAnchor: Rect
        if (previewPlacement != null) {
            target = previewPlacement.menuRect
            upward = false
            morphAnchor = previewPlacement.menuSeedRect
        } else {
            val placement = computeAnchoredMenuPlacement(
                anchor = effectiveAnchor,
                container = containerSize,
                panelWidthPx = panelWidthPx,
                contentHeightPx = estimatedHeightPx,
                maxHeightPx = maxHeightPx,
                openMode = openMode,
                align = effectiveAlign,
                anchorGapPx = gapPx,
                preferAbove = preferAbove,
                marginPx = marginPx,
                safeTopPx = safeTop,
                safeBottomPx = safeBottom,
            )
            target = placement.rect
            upward = placement.upward
            morphAnchor = effectiveAnchor
        }

        SideEffect {
            latestTargetOnScreen = target.translate(originScreen)
            latestUpward = upward
            targetRegistry.panelWidthPx = target.width
            targetRegistry.densityPx = dens
            if (hasFloatingPreview && previewPlaced && visible && controller.isOverlayMounted && closeFromProvider() == null) {
                controller.isTriggerHidden = true
                controller.sourceVisibilityAlpha = 0f
            }
        }

        // Resolve live glass fill: explicit externalBackdrop wins, else Mochi's bridged overlay source.
        val menuGlassMaterial = MochiTheme.materials.menuGlass
        val effectiveGlassSource = externalBackdrop?.source ?: overlayBackdropSource()
        val glassFill: GlassFill? = if (glassOn(GlassRole.Menu) && effectiveGlassSource != null) {
            rememberGlassFill(
                material = remember(menuGlassMaterial) {
                    menuGlassMaterial?.let { if (it.adaptive) it.copy(adaptive = false) else it }
                },
                source = effectiveGlassSource,
            )
        } else {
            null
        }

        if (glassFill != null) {
            AnchoredMenuGlassMotion(progress)
        }

        val morphState = remember(morphAnchor, target, cornerPx, dens, openMode, hasFloatingPreview, reduceMotion) {
            derivedStateOf {
                val v = progress.value
                val exitMode = previewExitModeProvider()
                if (hasFloatingPreview && exitMode != FloatingPreviewExitMode.RETURN_TO_SOURCE) {
                    val from = closeFromProvider()
                    val remain = if (from == null) 1f else (v / from.coerceAtLeast(1e-3f)).coerceIn(0f, 1f)
                    val dissolve = if (reduceMotion) remain else computeFloatingPreviewHandoffMenuAlpha(remain)
                    val scale = if (reduceMotion) 1f else (0.96f + 0.04f * dissolve)
                    val scaledW = target.width * scale
                    val scaledH = target.height * scale
                    val scaledPlatter = Rect(
                        left = target.center.x - scaledW * 0.5f,
                        top = target.top,
                        right = target.center.x + scaledW * 0.5f,
                        bottom = target.top + scaledH,
                    )
                    return@derivedStateOf MorphFrame(
                        platter = scaledPlatter,
                        radius = cornerPx * scale,
                        droplet = morphAnchor,
                        blend = 0f,
                        settled = dissolve,
                        reveal = dissolve,
                        blur = 0f,
                        contentScale = scale,
                        glyphAlpha = 0f,
                        glyphBlur = 0f,
                        absorbed = 1f - dissolve,
                    )
                }
                if (reduceMotion) {
                    val c = v.coerceIn(0f, 1f)
                    return@derivedStateOf MorphFrame(
                        platter = target,
                        radius = cornerPx,
                        droplet = morphAnchor,
                        blend = 0f,
                        settled = c,
                        reveal = c,
                        blur = 0f,
                        contentScale = 1f,
                        glyphAlpha = 1f - c,
                        glyphBlur = 0f,
                        absorbed = 1f - c,
                    )
                }
                val from = closeFromProvider()
                val detach = !cover
                if (from == null) {
                    morphOpen(v.coerceIn(0f, 1f) * MorphOpenSeconds, morphAnchor, target, cornerPx, dens, detach = detach)
                } else {
                    val t = (1f - v / from).coerceIn(0f, 1f) * MorphCloseSeconds
                    morphClose(
                        t = t,
                        startT = if (from >= 1f) null else from * MorphOpenSeconds,
                        anchor = morphAnchor,
                        card = target,
                        cardRadius = cornerPx,
                        density = dens,
                        detach = detach,
                        liftScale = if (useDropletMetaball) 0f else 1f,
                    )
                }
            }
        }

        val elastic = if (reduceMotion) 0f else 1f
        val frameState = remember(target, cornerPx, elastic, morphState) {
            derivedStateOf {
                val m = morphState.value
                val k = m.settled * elastic
                val stretched = m.platter.rubberStretched(Offset(rubber.pull.x * k, rubber.pull.y * k))
                val pill = min(m.droplet.width, m.droplet.height) * 0.5f
                DropdownFrame(
                    button = m.droplet,
                    buttonRadius = pill,
                    panel = stretched,
                    panelRadius = m.radius,
                    fuse = m.blend,
                    blend = 1f,
                    scale = 1f,
                    cover = 0f,
                )
            }
        }
        val frame = { frameState.value }

        // Propagate morph progress, scrub-readiness, and trigger-handoff visibility to controller.
        val currentTarget by rememberUpdatedState(target)
        val currentPhysicalAnchor by rememberUpdatedState(physicalAnchorInOverlay)
        val currentCover by rememberUpdatedState(cover)
        val currentHasFloatingPreview by rememberUpdatedState(hasFloatingPreview)
        val currentPosWin by rememberUpdatedState(posWin)
        val currentOriginScreen by rememberUpdatedState(originScreen)
        val currentHasCustomContent by rememberUpdatedState(customContent != null)

        LaunchedEffect(progress, controller) {
            snapshotFlow {
                val mounted = controller.isOverlayMounted
                val settled = morphState.value.settled
                val closingFrom = closeFromProvider()
                val closeFrac = if (closingFrom != null) {
                    (1f - progress.value / closingFrom.coerceAtLeast(1e-3f)).coerceIn(0f, 1f)
                } else {
                    0f
                }
                val sourceAlpha = if (!mounted) {
                    1f
                } else if (currentHasFloatingPreview) {
                    val isHandoffExit = previewExitModeProvider() != FloatingPreviewExitMode.RETURN_TO_SOURCE
                    val flight = computeFloatingPreviewFlightProgress(
                        linearProgress = progress.value,
                        closeFrom = closingFrom,
                        reduceMotion = reduceMotion,
                    )
                    computeFloatingPreviewSourceRevealAlpha(
                        flightProgress = flight,
                        isClosing = closingFrom != null,
                        previewPlaced = previewPlaced,
                        isVisible = currentVisible,
                        isOverlayMounted = mounted,
                        isHandoffExit = isHandoffExit,
                    )
                } else {
                    val overlapsAnchor = currentPhysicalAnchor?.let { !it.isEmpty && currentTarget.overlaps(it) } == true
                    if (currentCover && overlapsAnchor) {
                        if (!reduceMotion) {
                            computeCoverTriggerSourceAlpha(
                                settled = settled,
                                isClosing = closingFrom != null,
                                overlapsAnchor = true,
                                closeFraction = closeFrac,
                            )
                        } else {
                            if (settled > AnchoredMenuTriggerHandoffProgress) 0f else 1f
                        }
                    } else {
                        1f
                    }
                }
                AnchoredMorphProgressSnapshot(mounted, settled, sourceAlpha)
            }.collect { (mounted, settled, sourceAlpha) ->
                if (!mounted) {
                    controller.sourceVisibilityAlpha = 1f
                    controller.isTriggerHidden = false
                    controller.isMenuReadyForScrub = false
                    return@collect
                }
                controller.morphProgress = settled
                onMorphProgress(settled)
                controller.sourceVisibilityAlpha = sourceAlpha
                controller.isTriggerHidden = if (currentHasFloatingPreview) {
                    previewPlaced && sourceAlpha < 0.999f
                } else {
                    sourceAlpha < 0.999f
                }
                val ready = currentVisible && settled >= AnchoredMenuScrubReadyProgress
                if (controller.isMenuReadyForScrub != ready) {
                    controller.isMenuReadyForScrub = ready
                    if (ready) {
                        controller.refreshExternalHover()
                    } else if (controller.isExternalDragging) {
                        controller.hoveredTargetKey = null
                    }
                }
            }
        }

        // Bind external drag evaluation & commit handlers to controller.
        DisposableEffect(controller, targetRegistry, scrollState) {
            controller.onEvaluateExternalPointer = { ptrInWindow, movedBeyond ->
                val ptrInOverlay = ptrInWindow - currentPosWin
                val reserved = MochiCoverDismissPolicy.resolveReservedAnchorRect(
                    cover = currentCover,
                    anchorRect = currentPhysicalAnchor,
                    panelWidthPx = currentTarget.width,
                )
                if (!movedBeyond && MochiCoverDismissPolicy.isPointInsideRect(ptrInOverlay, reserved)) {
                    null
                } else {
                    val pointInPanel = ptrInOverlay - currentTarget.topLeft
                    val pointInContent = Offset(pointInPanel.x, pointInPanel.y + scrollState.value.toFloat())
                    targetRegistry.hitTestForDrag(pointInContent)?.key
                }
            }
            controller.onCommitExternalTarget = { key ->
                val isBuiltIn = key.startsWith("quick:") || key.startsWith("item:")
                commitTargetByKey(key, isBuiltIn)
            }
            controller.onExternalReleaseOutside = {
                dismissWithSuppression()
            }
            onDispose {
                controller.onEvaluateExternalPointer = null
                controller.onCommitExternalTarget = null
                controller.onExternalReleaseOutside = null
            }
        }

        // Layer 1: Liquid Glass panel surface (fixed resting size + GPU layerBlock transform, zero flicker).
        val sweep = remember(morphAnchor, target, dens) {
            val pad = AnchoredMenuRubberMaxDp * dens + 0.1f * max(target.width, target.height)
            morphAnchor.unionWith(target).inflate(pad)
        }
        val panelGlassAlpha: () -> Float = {
            if (useDropletMetaball) {
                val m = morphState.value
                val from = closeFromProvider()
                val closeFrac = if (from != null) {
                    (1f - progress.value / from.coerceAtLeast(1e-3f)).coerceIn(0f, 1f)
                } else {
                    0f
                }
                computeDropletMetaballPanelAlpha(
                    settled = m.settled,
                    absorbed = m.absorbed,
                    isClosing = closeFromProvider() != null,
                    closeFraction = closeFrac,
                )
            } else {
                val exitMode = previewExitModeProvider()
                if (hasFloatingPreview && exitMode != FloatingPreviewExitMode.RETURN_TO_SOURCE) {
                    val from = closeFromProvider()
                    val remain = if (from == null) 1f else (progress.value / from.coerceAtLeast(1e-3f)).coerceIn(0f, 1f)
                    if (reduceMotion) remain else computeFloatingPreviewHandoffMenuAlpha(remain)
                } else {
                    val m = morphState.value
                    val base = if (reduceMotion) {
                        m.settled
                    } else {
                        smoothstep(0.08f, 0.48f, m.settled) * (1f - m.absorbed)
                    }
                    val closingFrom = closeFromProvider()
                    if (hasFloatingPreview && closingFrom != null && !reduceMotion) {
                        val closeRatio = (progress.value / closingFrom.coerceAtLeast(1e-3f)).coerceIn(0f, 1f)
                        base * smoothstep(0.18f, 0.85f, closeRatio)
                    } else {
                        base
                    }
                }
            }
        }
        if (glassFill != null) {
            LiquidPanelGlass(
                glass = glassFill,
                frame = frame,
                corner = panelCornerRadius,
                group = null,
                smooth = {
                    val f = frame()
                    val m = morphState.value
                    val from = closeFromProvider()
                    val closeFrac = if (from != null) {
                        (1f - progress.value / from.coerceAtLeast(1e-3f)).coerceIn(0f, 1f)
                    } else {
                        0f
                    }
                    computeEffectiveMetaballSmoothPx(f.fuse, m.settled, from != null, closeFraction = closeFrac)
                },
                sweep = { sweep },
                recipeSide = { min(target.width, target.height) },
                shadowScale = { morphState.value.settled },
                freezeBackdrop = { closeFromProvider() != null },
                target = target,
                dark = { resolvedDark },
                alpha = panelGlassAlpha,
                liveDroplet = if (useDropletMetaball) {
                    {
                        val f = frame()
                        val m = morphState.value
                        val closing = closeFromProvider() != null
                        if (closing) {
                            if (m.settled < 0.99f) f.button else null
                        } else {
                            if (m.settled < 0.35f || f.fuse > 0.5f) f.button else null
                        }
                    }
                } else {
                    null
                },
            )
        } else {
            StaticAnchoredMenuPanelShell(
                target = target,
                frame = frame,
                isDark = resolvedDark,
                reduceMotion = reduceMotion,
                morphAlpha = panelGlassAlpha,
            )
        }

        // Layer 2: Clipped panel content with Cover-mode anti-misclick guard + unified Mochi highlight pill + drawGlow.
        val labelColor = MochiGlassContent.label(resolvedDark)
        val secondaryColor = MochiGlassContent.secondary(resolvedDark)
        val dividerColor = MochiGlassContent.separator(resolvedDark)
        val destructiveColor = MochiTheme.colorScheme.error
        val highlightColor = labelColor.copy(alpha = if (resolvedDark) 0.14f else 0.08f)
        val glowColor = Color.White.copy(alpha = if (resolvedDark) 0.16f else 0.30f)
        val contentBlurCache = remember { PanelContentBlurEffectCache() }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val f = frame()
                    val isMorphing = abs(f.panel.width - target.width) > 0.5f ||
                        abs(f.panel.height - target.height) > 0.5f
                    clip = true
                    shape = clipShapeCache.get(
                        rect = f.panel,
                        radiusPx = f.panelRadius,
                        smoothing = 1f,
                        fast = isMorphing,
                    )
                },
        ) {
            with(density) {
                Box(
                    modifier = Modifier
                        .offset { target.topLeft.round() }
                        .size(target.width.coerceAtLeast(1f).toDp(), target.height.coerceAtLeast(1f).toDp())
                        .then(if (panelTestTag != null) Modifier.testTag(panelTestTag) else Modifier)
                        .graphicsLayer {
                            val m = morphState.value
                            val p = frame().panel
                            val s = m.contentScale.coerceAtLeast(0.01f)
                            alpha = m.reveal
                            val blurDp = m.blur
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                                !reduceMotion &&
                                blurDp > 0.25f &&
                                m.reveal > 0.01f
                            ) {
                                val blurPx = (blurDp * dens).coerceAtMost(28f)
                                val halfKey = (blurPx * 2f).roundToInt().coerceAtLeast(1)
                                if (halfKey != contentBlurCache.cachedBlurHalfPx || contentBlurCache.cachedBlurEffect == null) {
                                    contentBlurCache.cachedBlurHalfPx = halfKey
                                    contentBlurCache.cachedBlurEffect = BlurEffect(blurPx, blurPx, TileMode.Decal)
                                }
                                renderEffect = contentBlurCache.cachedBlurEffect
                                compositingStrategy = CompositingStrategy.Auto
                            } else {
                                renderEffect = null
                                compositingStrategy = if (m.reveal < 0.999f) {
                                    CompositingStrategy.ModulateAlpha
                                } else {
                                    CompositingStrategy.Auto
                                }
                            }
                            scaleX = s
                            scaleY = s
                            transformOrigin = TransformOrigin.Center
                            translationX = p.center.x - target.center.x
                            translationY = p.center.y - target.center.y
                        }
                        .semantics {
                            paneTitle = "菜单"
                            isTraversalGroup = true
                        }
                        .pointerInput(visible, targetRegistry, scrollState, controller) {
                            if (!visible) return@pointerInput
                            val velocityTracker = VelocityTracker()
                            val flingDecay = exponentialDecay<Float>(frictionMultiplier = 1.6f)
                            awaitEachGesture {
                                // Inspect pointer down in Initial pass first so a compact Cover-mode
                                // reserved anchor intercepts taps before any child clickable runs.
                                val initialDown = awaitFirstDown(
                                    requireUnconsumed = false,
                                    pass = PointerEventPass.Initial,
                                )
                                flingJob?.cancel()
                                flingJob = null
                                val origin2 = currentTarget.topLeft + currentOriginScreen
                                val reservedAnchor = MochiCoverDismissPolicy.resolveReservedAnchorRect(
                                    cover = currentCover,
                                    anchorRect = currentPhysicalAnchor,
                                    panelWidthPx = currentTarget.width,
                                )
                                val downInOverlay = currentTarget.topLeft + initialDown.position
                                val startedInReserved = MochiCoverDismissPolicy.isPointInsideRect(downInOverlay, reservedAnchor)
                                var escapedReserved = !startedInReserved
                                var lastInOverlay = downInOverlay
                                var lastUpConsumedByChild = false
                                val canScroll = scrollState.maxValue > 0
                                var scrolling = false
                                var contentOwns = false
                                val slop = viewConfiguration.touchSlop
                                val dragHysteresisPx = with(density) {
                                    MochiCoverDismissPolicy.DEFAULT_DRAG_HYSTERESIS_DP.dp.toPx()
                                }
                                velocityTracker.resetTracking()
                                velocityTracker.addPosition(initialDown.uptimeMillis, initialDown.position)

                                fun updateHoverAt(localPos: Offset, isDrag: Boolean) {
                                    internalPointerOnScreen = origin2 + localPos
                                    val ptInContent = Offset(localPos.x, localPos.y + scrollState.value.toFloat())
                                    val hit = if (isDrag) {
                                        targetRegistry.hitTestForDrag(ptInContent)
                                    } else {
                                        targetRegistry.hitTest(ptInContent)
                                    }
                                    controller.hoveredTargetKey = hit?.key
                                }

                                try {
                                    if (startedInReserved) {
                                        initialDown.consume()
                                    } else {
                                        updateHoverAt(initialDown.position, isDrag = false)
                                        if (!currentHasCustomContent) {
                                            initialDown.consume()
                                        }
                                    }
                                    while (true) {
                                        val useInitialPass = !escapedReserved || scrolling || (canScroll && currentHasCustomContent)
                                        val pass = if (useInitialPass) PointerEventPass.Initial else PointerEventPass.Main
                                        val c = awaitPointerEvent(pass = pass).changes
                                            .firstOrNull { it.id == initialDown.id } ?: break
                                        val curInOverlay = currentTarget.topLeft + c.position
                                        lastInOverlay = curInOverlay
                                        val dxFromDown = c.position.x - initialDown.position.x
                                        val dyFromDown = c.position.y - initialDown.position.y
                                        if (!escapedReserved) {
                                            val moved = (c.position - initialDown.position).getDistance()
                                            if (MochiCoverDismissPolicy.shouldClaimDragFromReservedAnchor(
                                                    movedPx = moved,
                                                    dragHysteresisPx = dragHysteresisPx,
                                                    touchSlopPx = slop,
                                                    currentPos = curInOverlay,
                                                    reservedAnchorRect = reservedAnchor,
                                                )
                                            ) {
                                                escapedReserved = true
                                                if (shouldClaimAnchoredMenuVerticalScroll(
                                                        canScrollVertically = canScroll,
                                                        dxFromDownPx = dxFromDown,
                                                        dyFromDownPx = dyFromDown,
                                                        touchSlopPx = slop,
                                                    )
                                                ) {
                                                    scrolling = true
                                                    internalPointerOnScreen = null
                                                    controller.hoveredTargetKey = null
                                                } else {
                                                    updateHoverAt(c.position, isDrag = true)
                                                }
                                            }
                                            velocityTracker.addPosition(c.uptimeMillis, c.position)
                                            c.consume()
                                            if (!c.pressed) break
                                            continue
                                        }
                                        if (!scrolling && !contentOwns && shouldClaimAnchoredMenuVerticalScroll(
                                                canScrollVertically = canScroll,
                                                dxFromDownPx = dxFromDown,
                                                dyFromDownPx = dyFromDown,
                                                touchSlopPx = slop,
                                            )
                                        ) {
                                            scrolling = true
                                            internalPointerOnScreen = null
                                            controller.hoveredTargetKey = null
                                        }
                                        if (scrolling) {
                                            velocityTracker.addPosition(c.uptimeMillis, c.position)
                                            val dy = c.position.y - c.previousPosition.y
                                            if (dy != 0f) {
                                                scrollState.dispatchRawDelta(-dy)
                                            }
                                            c.consume()
                                            if (!c.pressed) break
                                            continue
                                        }
                                        if (useInitialPass && currentHasCustomContent) {
                                            // Let child targets observe Main pass before checking whether
                                            // a child gesture (e.g. horizontal slider or tap) consumed it.
                                            val finalChange = awaitPointerEvent(pass = PointerEventPass.Final).changes
                                                .firstOrNull { it.id == initialDown.id } ?: break
                                            if (!contentOwns && shouldYieldAnchoredMenuToCustomChild(
                                                    isCustomContent = currentHasCustomContent,
                                                    changeConsumed = finalChange.isConsumed,
                                                    isPressed = finalChange.pressed,
                                                    isInitialDownEvent = finalChange.changedToDownIgnoreConsumed(),
                                                    canScrollVertically = canScroll,
                                                    dxFromDownPx = dxFromDown,
                                                    dyFromDownPx = dyFromDown,
                                                    touchSlopPx = slop,
                                                )
                                            ) {
                                                contentOwns = true
                                                internalPointerOnScreen = null
                                                controller.hoveredTargetKey = null
                                            }
                                            if (contentOwns) {
                                                if (!finalChange.pressed) break
                                                continue
                                            }
                                            velocityTracker.addPosition(finalChange.uptimeMillis, finalChange.position)
                                            val moved = (finalChange.position - initialDown.position).getDistance()
                                            updateHoverAt(finalChange.position, isDrag = moved > slop * 0.5f)
                                            if (!finalChange.pressed) {
                                                lastUpConsumedByChild = finalChange.isConsumed
                                                break
                                            }
                                            continue
                                        }
                                        if (!contentOwns && shouldYieldAnchoredMenuToCustomChild(
                                                isCustomContent = currentHasCustomContent,
                                                changeConsumed = c.isConsumed,
                                                isPressed = c.pressed,
                                                isInitialDownEvent = c.changedToDownIgnoreConsumed(),
                                                canScrollVertically = canScroll,
                                                dxFromDownPx = dxFromDown,
                                                dyFromDownPx = dyFromDown,
                                                touchSlopPx = slop,
                                            )
                                        ) {
                                            contentOwns = true
                                            internalPointerOnScreen = null
                                            controller.hoveredTargetKey = null
                                        }
                                        if (contentOwns) {
                                            if (!c.pressed) break
                                            continue
                                        }
                                        velocityTracker.addPosition(c.uptimeMillis, c.position)
                                        val moved = (c.position - initialDown.position).getDistance()
                                        updateHoverAt(c.position, isDrag = moved > slop * 0.5f)
                                        if (!c.pressed) {
                                            lastUpConsumedByChild = currentHasCustomContent && c.isConsumed
                                            if (!currentHasCustomContent) c.consume()
                                            break
                                        }
                                        if (!currentHasCustomContent) c.consume()
                                    }
                                } finally {
                                    internalPointerOnScreen = null
                                }

                                if (scrolling) {
                                    controller.hoveredTargetKey = null
                                    val vy = velocityTracker.calculateVelocity().y
                                    if (abs(vy) > 120f && scrollState.maxValue > 0) {
                                        flingJob = scope.launch {
                                            var prev = 0f
                                            AnimationState(initialValue = 0f, initialVelocity = -vy)
                                                .animateDecay(flingDecay) {
                                                    val delta = value - prev
                                                    prev = value
                                                    val consumed = scrollState.dispatchRawDelta(delta)
                                                    if (abs(delta) > 0.5f && abs(consumed) < 0.01f) {
                                                        cancelAnimation()
                                                    }
                                                }
                                        }
                                    }
                                    return@awaitEachGesture
                                }
                                if (contentOwns) {
                                    controller.hoveredTargetKey = null
                                    return@awaitEachGesture
                                }
                                if (startedInReserved && !escapedReserved) {
                                    controller.hoveredTargetKey = null
                                    if (MochiCoverDismissPolicy.shouldDismissTapAtReservedAnchor(
                                            downPos = downInOverlay,
                                            upPos = lastInOverlay,
                                            reservedAnchorRect = reservedAnchor,
                                            slopPx = slop,
                                        )
                                    ) {
                                        dismissWithSuppression()
                                    }
                                    return@awaitEachGesture
                                }

                                val hitKey = controller.hoveredTargetKey
                                controller.hoveredTargetKey = null
                                if (hitKey != null && !lastUpConsumedByChild) {
                                    val isBuiltIn = hitKey.startsWith("quick:") || hitKey.startsWith("item:")
                                    commitTargetByKey(hitKey, isBuiltIn)
                                }
                            }
                        },
                ) {
                    AnchoredMenuHighlightBackdrop(
                        targetRegistry = targetRegistry,
                        hoveredKey = { controller.hoveredTargetKey },
                        pointerOnScreen = activePointerOnScreen,
                        panelOriginOnScreen = { currentOriginScreen + currentTarget.topLeft },
                        scrollState = scrollState,
                        highlightColor = highlightColor,
                        glowColor = glowColor,
                        modifier = Modifier
                            .fillMaxSize()
                            .mochiScrollFadeMask(scrollState, extent = 14.dp),
                    ) {
                        CompositionLocalProvider(LocalMochiMenuTargetRegistry provides targetRegistry) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .verticalScroll(scrollState, enabled = false)
                                    .onPlaced { coords ->
                                        if (coords.isAttached) {
                                            targetRegistry.setContentCoordinates(coords)
                                        }
                                    }
                                    .onSizeChanged { size ->
                                        val h = size.height.toFloat()
                                        if (h > 0f) {
                                            measuredContentHeight = h
                                            if (!hasFloatingPreview || measuredPreviewHeight > 0f) {
                                                onMeasured()
                                            }
                                        }
                                    },
                            ) {
                                val hasHeader = headerContent != null
                                val hasQuick = quickActions.isNotEmpty()
                                val hasItems = items.isNotEmpty()
                                val hasCustom = customContent != null

                                if (hasHeader) {
                                    headerContent.invoke()
                                    if (hasQuick || hasItems || hasCustom) {
                                        AnchoredMenuInsetDivider(color = dividerColor)
                                    }
                                }

                                if (hasQuick) {
                                    AnchoredMenuQuickActionStrip(
                                        quickActions = quickActions,
                                        labelColor = labelColor,
                                        destructiveColor = destructiveColor,
                                        onSelectAction = { action ->
                                            commitTargetByKey("quick:${action.id}", true)
                                        },
                                    )
                                    if (hasItems || hasCustom) {
                                        AnchoredMenuInsetDivider(color = dividerColor)
                                    }
                                }

                                if (hasItems) {
                                    AnchoredMenuItemsColumn(
                                        items = items,
                                        labelColor = labelColor,
                                        secondaryColor = secondaryColor,
                                        destructiveColor = destructiveColor,
                                        dividerColor = dividerColor,
                                        hasSectionAbove = hasHeader || hasQuick,
                                        onSelectItem = { item ->
                                            commitTargetByKey("item:${item.id}", true)
                                        },
                                    )
                                }

                                if (hasCustom) {
                                    val menuScope = remember(controller, resolvedDark, dismissWithSuppression) {
                                        MochiAnchoredMenuScope(
                                            hoveredTargetKeyProvider = { controller.hoveredTargetKey },
                                            isDarkSurface = resolvedDark,
                                            dismiss = dismissWithSuppression,
                                        )
                                    }
                                    customContent.invoke(menuScope)
                                }
                            }
                        }
                    }
                }
            }
        }

        // Layer 3 (Foreground): Floating preview card above Layer 1/2 menu so the lifted card
        // always stays in front of the blooming/retracting menu on all screen positions (incl. bottom row).
        // Wrapped in a full-screen overlay-coordinate occlusion host so live bottom chrome capsules
        // (MiniPlayer, Tab Bar, Search circle) and top progressive blur + glass pills mask the
        // returning/departing cover seamlessly with zero per-frame Path allocations.
        if (activeFloatingPreview != null && activeFloatingPreviewContent != null && previewPlacement != null && previewSourceInOverlay != null) {
            val previewTargetRect = previewPlacement.previewRect
            val currentPreviewTargetRect by rememberUpdatedState(previewTargetRect)
            val currentPreviewSourceRect by rememberUpdatedState(previewSourceInOverlay)
            val currentOnPreviewClick by rememberUpdatedState(activeFloatingPreview.onPreviewClick)
            val artworkInsetPx = with(density) { activeFloatingPreview.artworkInsetDp.toPx() }
            val currentArtworkInsetPx by rememberUpdatedState(artworkInsetPx)
            val currentArtworkAspectRatio by rememberUpdatedState(activeFloatingPreview.artworkAspectRatio)
            val currentOpenStartPressScale by rememberUpdatedState(
                if (reduceMotion) 1f else activeFloatingPreview.openStartPressScale,
            )

            val previewFlightState = remember(reduceMotion) {
                derivedStateOf {
                    val exitMode = previewExitModeProvider()
                    if (exitMode != FloatingPreviewExitMode.RETURN_TO_SOURCE) {
                        handoffFrozenFlightProvider() ?: 1f
                    } else {
                        computeFloatingPreviewFlightProgress(
                            linearProgress = progress.value,
                            closeFrom = closeFromProvider(),
                            reduceMotion = reduceMotion,
                        )
                    }
                }
            }
            val previewRenderState = remember(previewFlightState, reduceMotion) {
                MochiFloatingPreviewRenderState(
                    flightProgressProvider = { previewFlightState.value.coerceIn(0f, 1f) },
                    chromeDissolveAlphaProvider = {
                        val exitMode = previewExitModeProvider()
                        if (exitMode == FloatingPreviewExitMode.RETURN_TO_SOURCE) {
                            1f
                        } else {
                            val from = closeFromProvider()
                            val remain = if (from == null) {
                                1f
                            } else {
                                (progress.value / from.coerceAtLeast(1e-3f)).coerceIn(0f, 1f)
                            }
                            if (reduceMotion) remain else computeFloatingPreviewHandoffChromeAlpha(remain)
                        }
                    },
                    artworkHandedOffProvider = {
                        previewExitModeProvider() == FloatingPreviewExitMode.HANDOFF_ZOOM
                    },
                )
            }
            val triggerPreviewClick: () -> Boolean = {
                if (currentVisible &&
                    !controller.isExternalDragging &&
                    previewExitModeProvider() == FloatingPreviewExitMode.RETURN_TO_SOURCE
                ) {
                    val clickHandler = currentOnPreviewClick
                    if (clickHandler != null) {
                        val flight = previewFlightState.value
                        val liveArtworkInOverlay = computeFloatingPreviewLiveArtworkBoundsInOverlay(
                            sourceBoundsInOverlay = currentPreviewSourceRect,
                            targetBoundsInOverlay = currentPreviewTargetRect,
                            flightProgress = flight,
                            artworkInsetPx = currentArtworkInsetPx,
                            artworkAspectRatio = currentArtworkAspectRatio,
                            isOpening = closeFromProvider() == null,
                            openStartPressScale = currentOpenStartPressScale,
                        )
                        val liveArtworkInWindow = liveArtworkInOverlay.translate(currentPosWin.x, currentPosWin.y)
                        haptics.confirm()
                        val handedOffToZoom = clickHandler.invoke(liveArtworkInWindow)
                        onPreviewHandoffStarted(
                            if (handedOffToZoom) {
                                FloatingPreviewExitMode.HANDOFF_ZOOM
                            } else {
                                FloatingPreviewExitMode.HANDOFF_NAVIGATE
                            },
                            flight,
                        )
                        controller.isTriggerHidden = false
                        controller.sourceVisibilityAlpha = 1f
                    }
                    dismissWithSuppression()
                    true
                } else {
                    false
                }
            }

            val currentTriggerPreviewClick by rememberUpdatedState(triggerPreviewClick)

            val bottomCapsulesInOverlay = remember(activeFloatingPreview.occlusion.bottomCapsules, posWin) {
                activeFloatingPreview.occlusion.bottomCapsules.map { occluder ->
                    occluder.copy(boundsInWindow = occluder.boundsInWindow.translate(-posWin.x, -posWin.y))
                }
            }
            val topCapsulesInOverlay = remember(activeFloatingPreview.occlusion.topCapsules, posWin) {
                activeFloatingPreview.occlusion.topCapsules.map { occluder ->
                    occluder.copy(boundsInWindow = occluder.boundsInWindow.translate(-posWin.x, -posWin.y))
                }
            }
            val topFeatherInOverlay = remember(activeFloatingPreview.occlusion.topFeather, posWin) {
                activeFloatingPreview.occlusion.topFeather?.let { feather ->
                    MochiTopFeatherOccluder(
                        solidEndYPx = feather.solidEndYPx - posWin.y,
                        fadeEndYPx = feather.fadeEndYPx - posWin.y,
                    )
                }
            }
            val bottomCapsulePath = remember(bottomCapsulesInOverlay) {
                buildRoundedOccludersPath(bottomCapsulesInOverlay)
            }
            val topCapsulePath = remember(topCapsulesInOverlay) {
                buildRoundedOccludersPath(topCapsulesInOverlay)
            }
            val sourceOverlapsTop = remember(previewSourceInOverlay, topFeatherInOverlay, topCapsulesInOverlay) {
                doesSourceOverlapTopOccluders(
                    sourceBoundsInOverlay = previewSourceInOverlay,
                    topFeatherInOverlay = topFeatherInOverlay,
                    topCapsulesInOverlay = topCapsulesInOverlay,
                )
            }
            val topFeatherBrushCache = remember { TopFeatherMaskBrushCache() }

            val previewWidthDp = with(density) { previewTargetRect.width.coerceAtLeast(1f).toDp() }
            val maxPreviewHeightPx = ((containerSize.height - safeTop - safeBottom - 2f * AnchoredPreviewVertMarginDp * dens - gapPx)
                .coerceAtLeast(AnchoredPreviewMinAvailHeightPx) * AnchoredPreviewMaxHeightFraction)
                .coerceAtLeast(1f)
            val maxPreviewHeightDp = with(density) { maxPreviewHeightPx.toDp() }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val isHandoffExit = previewExitModeProvider() != FloatingPreviewExitMode.RETURN_TO_SOURCE
                        val maskStrength = if (isHandoffExit) {
                            0f
                        } else {
                            computeFloatingPreviewTopMaskStrength(
                                flightProgress = previewFlightState.value,
                                sourceOverlapsTop = sourceOverlapsTop,
                            )
                        }
                        compositingStrategy = if (maskStrength > 0.005f) {
                            CompositingStrategy.Offscreen
                        } else {
                            CompositingStrategy.Auto
                        }
                    }
                    .drawWithContent {
                        val isHandoffExit = previewExitModeProvider() != FloatingPreviewExitMode.RETURN_TO_SOURCE
                        val flight = previewFlightState.value
                        val maskStrength = if (isHandoffExit) {
                            0f
                        } else {
                            computeFloatingPreviewTopMaskStrength(
                                flightProgress = flight,
                                sourceOverlapsTop = sourceOverlapsTop,
                            )
                        }
                        val shouldClipBottom = !isHandoffExit &&
                            bottomCapsulesInOverlay.isNotEmpty() &&
                            flight < 0.98f &&
                            doesAnimatedPreviewOverlapOccluders(
                                sourceBoundsInOverlay = currentPreviewSourceRect,
                                targetBoundsInOverlay = currentPreviewTargetRect,
                                flightProgress = flight,
                                artworkInsetPx = currentArtworkInsetPx,
                                occludersInOverlay = bottomCapsulesInOverlay,
                                isOpening = closeFromProvider() == null,
                                openStartPressScale = currentOpenStartPressScale,
                            )
                        if (shouldClipBottom) {
                            clipPath(bottomCapsulePath, clipOp = ClipOp.Difference) {
                                this@drawWithContent.drawContent()
                            }
                        } else {
                            drawContent()
                        }
                        if (maskStrength > 0.005f) {
                            if (topFeatherInOverlay != null && topFeatherInOverlay.fadeEndYPx > 0.5f) {
                                val featherBrush = topFeatherBrushCache.obtain(
                                    maskStrength = maskStrength,
                                    solidEndY = topFeatherInOverlay.solidEndYPx,
                                    fadeEndY = topFeatherInOverlay.fadeEndYPx,
                                )
                                drawRect(
                                    brush = featherBrush,
                                    topLeft = Offset.Zero,
                                    size = Size(
                                        width = size.width,
                                        height = topFeatherInOverlay.fadeEndYPx.coerceIn(0f, size.height),
                                    ),
                                    blendMode = BlendMode.DstIn,
                                )
                            }
                            if (topCapsulesInOverlay.isNotEmpty()) {
                                drawPath(
                                    path = topCapsulePath,
                                    color = Color.Black,
                                    alpha = maskStrength,
                                    blendMode = BlendMode.DstOut,
                                )
                            }
                        }
                    },
            ) {
                Box(
                    modifier = Modifier
                        .offset { previewTargetRect.topLeft.round() }
                        .width(previewWidthDp)
                        .heightIn(max = maxPreviewHeightDp)
                        .wrapContentHeight()
                        .onSizeChanged { size ->
                            val w = size.width.toFloat()
                            val h = size.height.toFloat()
                            if (w > 0f && h > 0f) {
                                measuredPreviewWidth = w
                                measuredPreviewHeight = h
                                if (measuredContentHeight > 0f) {
                                    onMeasured()
                                }
                            }
                        }
                        .onPlaced { coords ->
                            if (coords.isAttached && coords.size.width > 0 && coords.size.height > 0) {
                                if (!previewPlaced) {
                                    previewPlaced = true
                                }
                                if (currentVisible && controller.isOverlayMounted && closeFromProvider() == null) {
                                    controller.isTriggerHidden = true
                                    controller.sourceVisibilityAlpha = 0f
                                }
                            }
                        }
                        .graphicsLayer {
                            val srcRect = currentPreviewSourceRect
                            val hasValidSrc = !srcRect.isEmpty && srcRect.width > 1f && srcRect.height > 1f
                            val transform = computeFloatingPreviewTransform(
                                sourceBoundsInOverlay = srcRect,
                                targetBoundsInOverlay = currentPreviewTargetRect,
                                flightProgress = previewFlightState.value,
                                artworkInsetPx = currentArtworkInsetPx,
                                isOpening = closeFromProvider() == null,
                                openStartPressScale = currentOpenStartPressScale,
                            )
                            transformOrigin = if (hasValidSrc) TransformOrigin(0f, 0f) else TransformOrigin.Center
                            scaleX = transform.scale
                            scaleY = transform.scale
                            translationX = transform.translationX
                            translationY = transform.translationY
                            alpha = transform.alpha
                            compositingStrategy = if (transform.alpha < 0.999f) {
                                CompositingStrategy.ModulateAlpha
                            } else {
                                CompositingStrategy.Auto
                            }
                        }
                        .semantics {
                            role = Role.Button
                            onClick { currentTriggerPreviewClick() }
                        }
                        .pointerInput(controller) {
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                if (!currentVisible || controller.isExternalDragging) {
                                    return@awaitEachGesture
                                }
                                down.consume()
                                val slop = viewConfiguration.touchSlop
                                var exceededSlop = false
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                    if (controller.isExternalDragging) {
                                        return@awaitEachGesture
                                    }
                                    change.consume()
                                    if (!exceededSlop && (change.position - down.position).getDistance() > slop) {
                                        exceededSlop = true
                                    }
                                    if (!change.pressed) {
                                        if (!exceededSlop) {
                                            currentTriggerPreviewClick()
                                        }
                                        break
                                    }
                                }
                            }
                        },
                ) {
                    activeFloatingPreviewContent.invoke(previewRenderState, previewWidthDp)
                }
            }
        }
    }
}

@Composable
private fun AnchoredMenuGlassMotion(progress: Animatable<Float, *>) {
    val active by remember(progress) {
        derivedStateOf { progress.value < 0.995f || progress.isRunning }
    }
    GlassMotionWhile(active)
}

@Composable
private fun StaticAnchoredMenuPanelShell(
    target: Rect,
    frame: () -> DropdownFrame,
    isDark: Boolean,
    reduceMotion: Boolean,
    morphAlpha: () -> Float,
) {
    val density = LocalDensity.current
    val fallbackColor = MochiGlassDefaults.Thick.fallbackColor(isDark)
    val rimBrush = remember(isDark) {
        Brush.linearGradient(
            colors = listOf(
                Color.White.copy(alpha = if (isDark) 0.20f else 0.42f),
                Color.White.copy(alpha = if (isDark) 0.05f else 0.12f),
                Color.White.copy(alpha = if (isDark) 0.12f else 0.24f),
            ),
        )
    }
    val currentTarget by rememberUpdatedState(target)
    val shapeCache = remember { QuantizedRoundedShapeCache() }
    val borderShape = remember { MochiRoundedRectangle(32.dp) }
    with(density) {
        Box(
            modifier = Modifier
                .offset { currentTarget.topLeft.round() }
                .size(currentTarget.width.coerceAtLeast(1f).toDp(), currentTarget.height.coerceAtLeast(1f).toDp())
                .graphicsLayer {
                    val f = frame()
                    val t = currentTarget
                    val restW = t.width.coerceAtLeast(1f)
                    val restH = t.height.coerceAtLeast(1f)
                    val sx = (f.panel.width / restW).coerceAtLeast(0.05f)
                    val sy = (f.panel.height / restH).coerceAtLeast(0.05f)
                    scaleX = if (reduceMotion) 1f else sx
                    scaleY = if (reduceMotion) 1f else sy
                    translationX = if (reduceMotion) 0f else f.panel.center.x - t.center.x
                    translationY = if (reduceMotion) 0f else f.panel.center.y - t.center.y
                    alpha = morphAlpha().coerceIn(0f, 1f)
                    val localRadiusPx = computeCompensatedCornerRadiusPx(
                        liveWidthPx = f.panel.width,
                        liveHeightPx = f.panel.height,
                        restWidthPx = restW,
                        restHeightPx = restH,
                        targetRadiusPx = f.panelRadius,
                    )
                    shape = shapeCache.get(localRadiusPx / density.density)
                    clip = true
                }
                .background(fallbackColor)
                .border(
                    width = 0.5.dp,
                    brush = rimBrush,
                    shape = borderShape,
                ),
        )
    }
}

/**
 * Draws Mochi's dual-spring trailing highlight pill (`hlLeft`/`hlTop`/`hlRight`/`hlBottom` with
 * fast leading edge + slow trailing edge), press scale (`0.96f`), fingertip follow (`3.dp` tanh),
 * and fingertip `drawGlow` behind all registered targets (quick actions, items, custom rows).
 */
@Composable
private fun AnchoredMenuHighlightBackdrop(
    targetRegistry: MochiMenuTargetRegistry,
    hoveredKey: () -> String?,
    pointerOnScreen: () -> Offset?,
    panelOriginOnScreen: () -> Offset,
    scrollState: ScrollState,
    highlightColor: Color,
    glowColor: Color,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val density = LocalDensity.current
    val pathCache = remember { G2PathCache() }
    val currentHover by rememberUpdatedState(hoveredKey)
    val currentPointer by rememberUpdatedState(pointerOnScreen)

    val hlLeft = remember { Animatable(0f) }
    val hlTop = remember { Animatable(0f) }
    val hlRight = remember { Animatable(0f) }
    val hlBottom = remember { Animatable(0f) }
    val hlRadius = remember { Animatable(with(density) { 22.dp.toPx() }) }
    val hlAlpha = remember { Animatable(0f) }
    val hlPress = remember { Animatable(1f) }

    val itemGlowSpec = remember(glowColor) {
        MochiGlowSpec(glowColor, followResponse = 0.16f, followDamping = 0.8f)
    }
    val itemGlow = rememberMochiGlowState(itemGlowSpec, pointer = { currentPointer() ?: Offset.Zero })

    LaunchedEffect(targetRegistry) {
        snapshotFlow { currentPointer() != null && currentHover() != null }.distinctUntilChanged().collect { active ->
            if (active) {
                val entry = currentHover()?.let { targetRegistry.get(it) }
                val targetSize = entry?.boundsInContent?.size ?: Size(200f, 44f)
                launch { itemGlow.press(radius = MochiGlowDefaults.radius(targetSize, density)) }
                launch { hlPress.animateTo(AnchoredMenuItemPressScale, MochiMotionTokens.PressDown) }
            } else {
                itemGlow.markReleased()
                launch { itemGlow.release() }
                launch { hlPress.animateTo(1f, MochiMotionTokens.PressRelease) }
            }
        }
    }

    LaunchedEffect(targetRegistry) {
        var prevRect: Rect? = null
        snapshotFlow { currentHover() }.collect { key ->
            val entry = key?.let { targetRegistry.get(it) }
            if (entry == null) {
                prevRect = null
                launch { hlAlpha.animateTo(0f, MochiMotions.responseSpring(0.18f, 1f)) }
                return@collect
            }
            val r = entry.boundsInContent
            val prev = prevRect
            prevRect = r
            if (prev == null || hlAlpha.value < 0.05f) {
                hlLeft.snapTo(r.left)
                hlTop.snapTo(r.top)
                hlRight.snapTo(r.right)
                hlBottom.snapTo(r.bottom)
                hlRadius.snapTo(entry.cornerRadiusPx)
            } else {
                val fast = MochiMotions.responseSpring(0.19f, 0.78f)
                val slow = MochiMotions.responseSpring(0.32f, 0.86f)
                launch { hlLeft.animateTo(r.left, if (r.left < prev.left) fast else slow) }
                launch { hlRight.animateTo(r.right, if (r.right > prev.right) fast else slow) }
                launch { hlTop.animateTo(r.top, if (r.top < prev.top) fast else slow) }
                launch { hlBottom.animateTo(r.bottom, if (r.bottom > prev.bottom) fast else slow) }
                launch { hlRadius.animateTo(entry.cornerRadiusPx, fast) }
            }
            launch { hlAlpha.animateTo(1f, MochiMotions.responseSpring(0.12f, 1f)) }
        }
    }

    Box(
        modifier = modifier.drawBehind {
            val a = hlAlpha.value.coerceIn(0f, 1f)
            if (a <= 0.01f) return@drawBehind
            val scrollY = scrollState.value.toFloat()
            val left = min(hlLeft.value, hlRight.value)
            val right = max(hlLeft.value, hlRight.value)
            val top = min(hlTop.value, hlBottom.value) - scrollY
            val bottom = max(hlTop.value, hlBottom.value) - scrollY
            val w = (right - left).coerceAtLeast(1f)
            val h = (bottom - top).coerceAtLeast(1f)
            val base = Rect(left, top, left + w, top + h)

            val k = hlPress.value
            val pressed = ((1f - k) / (1f - AnchoredMenuItemPressScale)).coerceIn(0f, 1f)
            val light = itemGlow.center - panelOriginOnScreen()
            val follow = AnchoredMenuItemFollowDp.dp.toPx() * pressed
            val shift = Offset(
                follow * tanh((light.x - base.center.x) / (base.width * 0.5f).coerceAtLeast(1f)),
                follow * tanh((light.y - base.center.y) / (base.height * 0.5f).coerceAtLeast(1f)),
            )
            val half = Offset(base.width * k * 0.5f, base.height * k * 0.5f)
            val rect = Rect(base.center - half, base.center + half).translate(shift)
            val radius = (hlRadius.value * k).coerceAtMost(rect.minDimension * 0.5f)
            val path = pathCache.get(rect, radius, 1f)
            drawPath(path, highlightColor, alpha = a)
            if (itemGlow.intensity * a > 0.01f) {
                drawGlow(itemGlow, Outline.Generic(path), light, intensityScale = a, base = highlightColor)
            }
        },
    ) {
        content()
    }
}

@Composable
private fun AnchoredMenuInsetDivider(color: Color) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp)
            .height(0.5.dp)
            .background(color),
    )
}

@Composable
private fun AnchoredMenuQuickActionStrip(
    quickActions: List<MochiQuickAction>,
    labelColor: Color,
    destructiveColor: Color,
    onSelectAction: (MochiQuickAction) -> Unit,
) {
    val quickTileShape = remember { MochiRoundedRectangle(22.dp) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = AnchoredMenuInsetDp.dp, vertical = AnchoredMenuInsetDp.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        quickActions.forEach { action ->
            val baseTint = when {
                action.activeTint != null -> action.activeTint
                action.destructive -> destructiveColor
                else -> labelColor
            }
            val effectiveTint = if (action.enabled) {
                baseTint
            } else {
                baseTint.copy(alpha = baseTint.alpha * MochiDefaults.DisabledAlpha)
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .height(64.dp)
                    .clip(quickTileShape)
                    .then(if (action.testTag != null) Modifier.testTag(action.testTag) else Modifier)
                    .mochiMenuTarget(
                        key = "quick:${action.id}",
                        enabled = action.enabled,
                        cornerRadius = 22.dp,
                        onSelect = action.onClick,
                    )
                    .semantics(mergeDescendants = true) {
                        role = Role.Button
                        if (!action.enabled) disabled()
                        onClick {
                            if (action.enabled) {
                                onSelectAction(action)
                                true
                            } else {
                                false
                            }
                        }
                    }
                    .padding(horizontal = 4.dp, vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Image(
                    painter = rememberVectorPainter(action.icon),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(effectiveTint),
                    modifier = Modifier.size(22.dp),
                )
                Spacer(modifier = Modifier.height(5.dp))
                BasicText(
                    text = action.label,
                    style = MochiTheme.textStyles.footnote.copy(
                        fontSize = 11.5.sp,
                        lineHeight = 14.sp,
                        fontWeight = FontWeight.Medium,
                        color = effectiveTint,
                        textAlign = TextAlign.Center,
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun AnchoredMenuItemsColumn(
    items: List<MochiAnchoredMenuItem>,
    labelColor: Color,
    secondaryColor: Color,
    destructiveColor: Color,
    dividerColor: Color,
    hasSectionAbove: Boolean,
    onSelectItem: (MochiAnchoredMenuItem) -> Unit,
) {
    val hasAnyChecked = remember(items) { items.any { it.checked } }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                start = AnchoredMenuInsetDp.dp,
                end = AnchoredMenuInsetDp.dp,
                top = if (hasSectionAbove) 6.dp else AnchoredMenuInsetDp.dp,
                bottom = AnchoredMenuInsetDp.dp,
            ),
    ) {
        items.forEachIndexed { index, item ->
            if (index > 0 && item.groupIndex != items[index - 1].groupIndex) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 5.dp)
                        .height(0.5.dp)
                        .background(dividerColor),
                )
            }
            val baseTint = when {
                item.activeTint != null -> item.activeTint
                item.destructive -> destructiveColor
                else -> labelColor
            }
            val effectiveTint = if (item.enabled) {
                baseTint
            } else {
                baseTint.copy(alpha = baseTint.alpha * MochiDefaults.DisabledAlpha)
            }
            val effectiveSubtitleTint = if (item.enabled) {
                secondaryColor
            } else {
                secondaryColor.copy(alpha = secondaryColor.alpha * MochiDefaults.DisabledAlpha)
            }
            val minRowHeight = if (!item.subtitle.isNullOrBlank()) 54.dp else 44.dp

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = minRowHeight)
                    .then(if (item.testTag != null) Modifier.testTag(item.testTag) else Modifier)
                    .mochiMenuTarget(
                        key = "item:${item.id}",
                        enabled = item.enabled,
                        cornerRadius = 22.dp,
                        onSelect = item.onClick,
                    )
                    .semantics(mergeDescendants = true) {
                        role = Role.Button
                        if (!item.enabled) disabled()
                        onClick {
                            if (item.enabled) {
                                onSelectItem(item)
                                true
                            } else {
                                false
                            }
                        }
                    }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (hasAnyChecked) {
                    Box(
                        modifier = Modifier.size(20.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (item.checked) {
                            MochiGlyphs.Check(effectiveTint)
                        }
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                }
                if (item.icon != null) {
                    Image(
                        painter = rememberVectorPainter(item.icon),
                        contentDescription = null,
                        colorFilter = ColorFilter.tint(effectiveTint),
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                }
                Column(modifier = Modifier.weight(1f)) {
                    BasicText(
                        text = item.label,
                        style = MochiTheme.textStyles.bodyLarge.copy(
                            color = effectiveTint,
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val subtitle = item.subtitle
                    if (!subtitle.isNullOrBlank()) {
                        Spacer(modifier = Modifier.height(1.dp))
                        BasicText(
                            text = subtitle,
                            style = MochiTheme.textStyles.footnote.copy(
                                color = effectiveSubtitleTint,
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (item.trailingIcon != null) {
                    Spacer(modifier = Modifier.width(10.dp))
                    Image(
                        painter = rememberVectorPainter(item.trailingIcon),
                        contentDescription = null,
                        colorFilter = ColorFilter.tint(effectiveTint),
                        modifier = Modifier.size(18.dp),
                    )
                }
                if (item.showChevron) {
                    Spacer(modifier = Modifier.width(8.dp))
                    MochiGlyphs.Chevron(effectiveTint.copy(alpha = 0.6f), size = 13.dp)
                }
            }
        }
    }
}

@Immutable
private data class AnchoredMorphProgressSnapshot(
    val mounted: Boolean,
    val settled: Float,
    val sourceAlpha: Float,
)
