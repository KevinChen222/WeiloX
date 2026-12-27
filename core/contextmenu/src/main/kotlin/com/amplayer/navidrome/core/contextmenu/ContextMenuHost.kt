package com.amplayer.navidrome.core.contextmenu

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.components.rememberAmHaptics
import com.amplayer.navidrome.core.designsystem.cover.AmCoverArtwork
import com.amplayer.navidrome.core.designsystem.mochi.LocalPreviewChromeOccluders
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.toLiquidGlassPalette
import com.amplayer.navidrome.core.jelly.LocalJellyTimeScale
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.asRawBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.backdropEpoch
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassPalette
import com.amplayer.navidrome.core.liquidglass.tokens.effectiveLiquidStiffness
import com.amplayer.navidrome.core.liquidmenu.LiquidMenuDragSession
import com.amplayer.navidrome.core.liquidmenu.LiquidMenuPressAnticipationState
import com.amplayer.navidrome.core.liquidmenu.LiquidMenuVerticalPreference
import com.amplayer.navidrome.core.liquidmenu.LocalLiquidMenuDragSession
import com.amplayer.navidrome.core.liquidmenu.liquidMenuLongPressTriggerWithRootHeight
import com.amplayer.navidrome.core.liquidmenu.liquidMenuTriggerWithRootHeight
import com.amplayer.navidrome.core.liquidmenu.rememberLiquidMenuDragSession
import kotlin.math.min
import kotlinx.collections.immutable.ImmutableList
import kotlinx.coroutines.flow.distinctUntilChanged
import ui.feice.mochi.basic.MochiAlign
import ui.feice.mochi.basic.MochiAnchoredMenuController
import ui.feice.mochi.basic.MochiAnchoredMenuItem
import ui.feice.mochi.basic.MochiAnchoredMenuOverlay
import ui.feice.mochi.basic.MochiFloatingPreviewRenderState
import ui.feice.mochi.basic.MochiFloatingPreviewSpec
import ui.feice.mochi.basic.MochiOpenMode
import ui.feice.mochi.basic.MochiPreviewOcclusionSpec
import ui.feice.mochi.basic.mochiMenuTarget
import ui.feice.mochi.basic.rememberMochiAnchoredMenuController
import ui.feice.mochi.effect.glass.mochiBackdropFromRaw
import ui.feice.mochi.shape.MochiRoundedRectangle

private const val WIDE_ANCHOR_THRESHOLD_DP: Float = 180f
private const val WIDE_ANCHOR_LEFT_FRACTION: Float = 0.35f
private const val WIDE_ANCHOR_RIGHT_FRACTION: Float = 0.65f
private const val UNREACHED_EXTERNAL_DRAG_THRESHOLD_PX: Float = 1_000_000f
private const val AM_CONTEXT_MENU_PREVIEW_ANCHOR_GAP_DP: Float = 10f
private const val AM_CONTEXT_MENU_PREVIEW_DEFAULT_WIDTH_DP: Float = 224f
private const val AM_CONTEXT_MENU_PREVIEW_GRID_MAX_SOURCE_DP: Float = 240f
private const val AM_CONTEXT_MENU_PREVIEW_GRID_SCALE: Float = 1.15f
private const val AM_CONTEXT_MENU_PREVIEW_GRID_MIN_WIDTH_DP: Float = 216f
private const val AM_CONTEXT_MENU_PREVIEW_GRID_MAX_WIDTH_DP: Float = 256f
private const val AM_CONTEXT_MENU_PREVIEW_HERO_MAX_WIDTH_DP: Float = 272f
private const val AM_CONTEXT_MENU_PREVIEW_FULL_BLEED_HERO_LIFT_SCALE: Float = 1.03f
private const val AM_CONTEXT_MENU_PREVIEW_FULL_BLEED_HERO_MIN_WIDTH_DP: Float = 240f
private const val AM_CONTEXT_MENU_PREVIEW_FULL_BLEED_HERO_MAX_WIDTH_DP: Float = 282f
private const val AM_CONTEXT_MENU_PREVIEW_WIDE_ROW_ASPECT_RATIO: Float = 0.6f
private const val AM_CONTEXT_MENU_PREVIEW_DARK_SCRIM_ALPHA: Float = 0.46f
private const val AM_CONTEXT_MENU_PREVIEW_LIGHT_SCRIM_ALPHA: Float = 0.36f

/**
 * Returns the exact dim scrim alpha used behind an album floating preview menu so a destination
 * zoom transition can take over the scrim on Frame 0 with zero brightness flash.
 */
fun resolveAmContextMenuPreviewScrimAlpha(isDarkSurface: Boolean): Float =
    if (isDarkSurface) AM_CONTEXT_MENU_PREVIEW_DARK_SCRIM_ALPHA else AM_CONTEXT_MENU_PREVIEW_LIGHT_SCRIM_ALPHA

/**
 * Converts an Android Window-space [Rect] back into Compose root-space coordinates using the
 * host's `rootToWindowOffset = positionInWindow() - positionInRoot()`.
 */
internal fun convertWindowRectToRoot(
    rectInWindow: Rect,
    rootToWindowOffset: Offset,
): Rect {
    val dx = if (rootToWindowOffset.x.isFinite()) rootToWindowOffset.x else 0f
    val dy = if (rootToWindowOffset.y.isFinite()) rootToWindowOffset.y else 0f
    return rectInWindow.translate(-dx, -dy)
}

internal fun resolveShouldHideContextMenuSource(
    isOverlayMounted: Boolean,
    shouldHideTriggerSource: Boolean,
    triggerHidden: Boolean,
): Boolean = isOverlayMounted && shouldHideTriggerSource && triggerHidden

@Immutable
private data class MochiTriggerHandoffSnapshot(
    val triggerHidden: Boolean,
    val sourceVisibilityAlpha: Float,
    val isScrubReady: Boolean,
    val isOverlayMounted: Boolean,
)

/**
 * Resolved Mochi positioning & trigger-handoff specification derived from an [AmContextMenuRequest].
 */
@Immutable
internal data class AmMochiMenuPlacementSpec(
    val openMode: MochiOpenMode,
    val anchorGapDp: Float,
    val preferAbove: Boolean,
    val align: MochiAlign,
    val shouldHideTriggerSource: Boolean,
    val scrimColor: Color = Color.Transparent,
)

/**
 * Resolves the target resting width for the floating album preview card from its source bounds:
 * - Full-bleed hero cards (`FULL_BLEED_HERO`) -> subtle outward lift `(sourceW * 1.03f).coerceIn(240.dp, 282.dp)`
 * - Wide list rows (`sourceH < sourceW * 0.6f`) -> `224.dp`
 * - Grid / carousel cards (`sourceW <= 240.dp`) -> `(sourceW * 1.15f).coerceIn(216.dp, 256.dp)`
 * - Framed hero cards (`sourceW > 240.dp`) -> `min(sourceW, 272.dp)`
 */
internal fun resolvePreferredPreviewWidthDp(
    sourceBoundsInWindow: Rect?,
    density: Float = 1f,
    style: AmContextMenuAlbumPreviewStyle = AmContextMenuAlbumPreviewStyle.HOME_PROMINENT_SQUARE,
    hostWidthDp: Float = 0f,
): Dp {
    if (style == AmContextMenuAlbumPreviewStyle.HOME_PROMINENT_SQUARE) {
        return computeHomeProminentPreviewSpec(availableWidthDp = hostWidthDp).previewWidthDp
    }
    if (sourceBoundsInWindow == null || sourceBoundsInWindow.isEmpty) {
        return AM_CONTEXT_MENU_PREVIEW_DEFAULT_WIDTH_DP.dp
    }
    val sourceW = sourceBoundsInWindow.width
    val sourceH = sourceBoundsInWindow.height
    if (!sourceW.isFinite() || !sourceH.isFinite() || sourceW <= 0f || sourceH <= 0f) {
        return AM_CONTEXT_MENU_PREVIEW_DEFAULT_WIDTH_DP.dp
    }
    val safeDensity = if (density.isFinite() && density > 0f) density else 1f
    val sourceWidthDp = sourceW / safeDensity
    if (style == AmContextMenuAlbumPreviewStyle.FULL_BLEED_HERO) {
        return (sourceWidthDp * AM_CONTEXT_MENU_PREVIEW_FULL_BLEED_HERO_LIFT_SCALE)
            .coerceIn(AM_CONTEXT_MENU_PREVIEW_FULL_BLEED_HERO_MIN_WIDTH_DP, AM_CONTEXT_MENU_PREVIEW_FULL_BLEED_HERO_MAX_WIDTH_DP)
            .dp
    }
    if (sourceH < sourceW * AM_CONTEXT_MENU_PREVIEW_WIDE_ROW_ASPECT_RATIO) {
        return AM_CONTEXT_MENU_PREVIEW_DEFAULT_WIDTH_DP.dp
    }
    return if (sourceWidthDp <= AM_CONTEXT_MENU_PREVIEW_GRID_MAX_SOURCE_DP) {
        (sourceWidthDp * AM_CONTEXT_MENU_PREVIEW_GRID_SCALE)
            .coerceIn(AM_CONTEXT_MENU_PREVIEW_GRID_MIN_WIDTH_DP, AM_CONTEXT_MENU_PREVIEW_GRID_MAX_WIDTH_DP)
            .dp
    } else {
        min(sourceWidthDp, AM_CONTEXT_MENU_PREVIEW_HERO_MAX_WIDTH_DP).dp
    }
}

/**
 * Resolves the preview artwork aspect ratio (`width / height`), preserving `1f` for standard framed
 * square cards and the source portrait aspect ratio for full-bleed editorial hero cards.
 */
internal fun resolvePreviewArtworkAspectRatio(
    preview: AmContextMenuAlbumPreview,
    sourceBoundsInWindow: Rect?,
): Float {
    if (preview.style != AmContextMenuAlbumPreviewStyle.FULL_BLEED_HERO) return 1f
    val explicit = preview.artworkAspectRatio
    if (explicit.isFinite() && explicit in 0.4f..2.5f && explicit != 1f) {
        return explicit
    }
    if (sourceBoundsInWindow != null &&
        !sourceBoundsInWindow.isEmpty &&
        sourceBoundsInWindow.width > 1f &&
        sourceBoundsInWindow.height > 1f
    ) {
        return (sourceBoundsInWindow.width / sourceBoundsInWindow.height).coerceIn(0.4f, 2.5f)
    }
    return explicit.takeIf { it.isFinite() && it in 0.4f..2.5f } ?: 1f
}

/**
 * Pure placement mapper translating [AmContextMenuRequest] onto [MochiAnchoredMenuOverlay] modes:
 * - Album floating preview menus (`albumPreview != null`): [MochiOpenMode.Detach] with `10.dp`
 *   separation below the lifted preview card, source-card hiding, and a crisp dim scrim without blur.
 * - Standard button menus (`anchorGapDp <= 0f`): [MochiOpenMode.Cover] flush over trigger with
 *   Mochi's Cover-mode tap-original-anchor-to-dismiss anti-misclick guard and source hiding.
 * - Explicit detached menus (`anchorGapDp > 0f`, e.g. wide MiniPlayer bar or inline popovers):
 *   [MochiOpenMode.Detach] separated by `anchorGapDp` without hiding the trigger source.
 */
internal fun resolveAmMochiMenuPlacementSpec(
    request: AmContextMenuRequest?,
    anchorBoundsInWindow: Rect?,
    hostWidthPx: Float,
    density: Float,
    isDarkSurface: Boolean = false,
): AmMochiMenuPlacementSpec {
    val previewStyle = request?.albumPreview?.style
    val hasAlbumPreview = previewStyle != null
    val isHomeProminentPreview = previewStyle == AmContextMenuAlbumPreviewStyle.HOME_PROMINENT_SQUARE
    val rawGapDp = request?.anchorGapDp?.takeIf { it.isFinite() && it > 0f } ?: 0f
    val openMode = if (hasAlbumPreview || rawGapDp > 0f) MochiOpenMode.Detach else MochiOpenMode.Cover
    val anchorGapDp = when {
        isHomeProminentPreview -> HOME_PREVIEW_MENU_GAP_DP
        hasAlbumPreview -> AM_CONTEXT_MENU_PREVIEW_ANCHOR_GAP_DP
        openMode == MochiOpenMode.Detach -> rawGapDp
        else -> 0f
    }
    val preferAbove = if (hasAlbumPreview) false else request?.verticalPreference == LiquidMenuVerticalPreference.PREFER_ABOVE
    val hideTriggerSource = request?.hideTriggerSource != false
    val shouldHideTriggerSource = (hasAlbumPreview || openMode == MochiOpenMode.Cover) && hideTriggerSource
    val scrimColor = when {
        isHomeProminentPreview -> Color.Black.copy(
            alpha = if (isDarkSurface) HOME_PREVIEW_DARK_SCRIM_ALPHA else HOME_PREVIEW_LIGHT_SCRIM_ALPHA,
        )
        hasAlbumPreview -> Color.Black.copy(alpha = resolveAmContextMenuPreviewScrimAlpha(isDarkSurface))
        else -> Color.Transparent
    }
    val align = resolveAmMochiMenuAlign(
        anchorBoundsInWindow = anchorBoundsInWindow,
        hostWidthPx = hostWidthPx,
        density = density,
    )
    return AmMochiMenuPlacementSpec(
        openMode = openMode,
        anchorGapDp = anchorGapDp,
        preferAbove = preferAbove,
        align = align,
        shouldHideTriggerSource = shouldHideTriggerSource,
        scrimColor = scrimColor,
    )
}

internal fun resolveAmMochiMenuAlign(
    anchorBoundsInWindow: Rect?,
    hostWidthPx: Float,
    density: Float,
): MochiAlign {
    if (anchorBoundsInWindow == null || anchorBoundsInWindow.isEmpty || !hostWidthPx.isFinite() || hostWidthPx <= 0f) {
        return MochiAlign.End
    }
    val safeDensity = if (density.isFinite() && density > 0f) density else 1f
    val isWideAnchor = anchorBoundsInWindow.width >= WIDE_ANCHOR_THRESHOLD_DP * safeDensity
    val centerFraction = (anchorBoundsInWindow.center.x / hostWidthPx).coerceIn(0f, 1f)
    return if (isWideAnchor) {
        when {
            centerFraction < WIDE_ANCHOR_LEFT_FRACTION -> MochiAlign.Start
            centerFraction > WIDE_ANCHOR_RIGHT_FRACTION -> MochiAlign.End
            else -> MochiAlign.Center
        }
    } else {
        if (centerFraction >= 0.5f) MochiAlign.End else MochiAlign.Start
    }
}

/**
 * Pure mapper converting [AmContextMenuAction] rows into [MochiAnchoredMenuItem] entries while
 * preserving group dividers (`groupIndex`), subtitles, disclosure chevrons, destructive & active
 * tints, and deterministic `testTag` contracts.
 */
internal fun buildMochiAnchoredMenuItems(
    actions: List<AmContextMenuAction>,
    brandAccent: Color,
    resolveIcon: (ImageVector) -> ImageVector = { it },
    onSelect: (AmContextMenuAction) -> Unit,
): List<MochiAnchoredMenuItem> = actions.map { action ->
    MochiAnchoredMenuItem(
        id = action.id,
        label = action.label,
        subtitle = action.subtitle,
        icon = action.icon?.let(resolveIcon),
        trailingIcon = null,
        checked = false,
        destructive = action.isDestructive,
        enabled = true,
        showChevron = action.showChevron,
        activeTint = if (action.isDestructive || !action.isActive) null else (action.activeTint ?: brandAccent),
        groupIndex = action.groupId,
        testTag = action.testTag ?: "context_menu_action_${action.id}",
        onClick = { onSelect(action) },
    )
}

/**
 * Root host rendering the unified iOS 26 Liquid Glass context menu overlay powered by Mochi's
 * [MochiAnchoredMenuOverlay]:
 * - Zero full-screen background blur and zero background recede scaling; standard menus use a
 *   transparent scrim while album floating-preview menus use a crisp dim scrim without blur.
 * - Provides [LocalAmContextMenuState] and [LocalLiquidMenuDragSession] across [content], bridging
 *   trigger press-hold-drag sessions, source-trigger handoff hiding, and reopen suppression cleanly
 *   with [MochiAnchoredMenuController].
 * - Bridges [AmContextMenuRequest.backdrop] via `mochiBackdropFromRaw(backdrop?.asRawBackdrop())`
 *   with zero duplicate `GraphicsLayer` recording passes.
 */
@Composable
fun AmContextMenuHost(
    state: AmContextMenuState,
    modifier: Modifier = Modifier,
    isDarkSurface: Boolean? = null,
    content: @Composable () -> Unit,
) {
    val haptics = rememberAmHaptics()
    val density = LocalDensity.current
    val previewChromeOccluders = LocalPreviewChromeOccluders.current
    val dragSession = rememberLiquidMenuDragSession()
    val mochiController = rememberMochiAnchoredMenuController()
    val targetRequest = state.currentRequest
    val immediateDismissEpoch = state.immediateDismissEpoch

    var renderedRequest by remember { mutableStateOf<AmContextMenuRequest?>(null) }
    var lastObservedImmediateDismissEpoch by remember { mutableLongStateOf(immediateDismissEpoch) }
    if (targetRequest != null) {
        renderedRequest = targetRequest
        lastObservedImmediateDismissEpoch = immediateDismissEpoch
    } else if (immediateDismissEpoch != lastObservedImmediateDismissEpoch) {
        lastObservedImmediateDismissEpoch = immediateDismissEpoch
        renderedRequest = null
    }

    var rootToWindowOffset by remember { mutableStateOf(Offset.Zero) }
    var hostWidthPx by remember { mutableFloatStateOf(0f) }
    var hostHeightPx by remember { mutableFloatStateOf(0f) }
    var lastDragPosInWindow by remember { mutableStateOf<Offset?>(null) }

    val active = renderedRequest
    val isVisible = targetRequest != null
    val useDarkCards = active?.isDarkSurface ?: isDarkSurface ?: AmTheme.colors.isDark
    val localGlassPalette = LocalLiquidGlassPalette.current
    val activeGlassPalette = remember(active?.ambientPalette, localGlassPalette) {
        active?.ambientPalette?.toLiquidGlassPalette() ?: localGlassPalette
    }
    val menuBackdrop = active?.backdrop ?: LocalLiquidBackdrop.current
    val mochiExternalBackdrop = remember(menuBackdrop) {
        menuBackdrop?.let { mochiBackdropFromRaw(it.asRawBackdrop()) { it.backdropEpoch() } }
    }
    val activeAnchorInWindow = remember(active?.anchorBoundsInRoot, rootToWindowOffset) {
        active?.anchorBoundsInRoot
            ?.takeIf { !it.isEmpty }
            ?.translate(rootToWindowOffset)
    }
    val activeAlbumPreview = active?.albumPreview
    val previewSourceBoundsInWindow = remember(
        activeAlbumPreview?.sourceArtworkBoundsInRoot,
        activeAnchorInWindow,
        rootToWindowOffset,
    ) {
        activeAlbumPreview?.sourceArtworkBoundsInRoot
            ?.takeIf { !it.isEmpty }
            ?.translate(rootToWindowOffset)
            ?: activeAnchorInWindow
    }
    val placementSpec = remember(active, activeAnchorInWindow, hostWidthPx, density.density, useDarkCards) {
        resolveAmMochiMenuPlacementSpec(active, activeAnchorInWindow, hostWidthPx, density.density, useDarkCards)
    }
    val currentHaptics by rememberUpdatedState(haptics)
    val currentActive by rememberUpdatedState(active)
    val currentPlacementSpec by rememberUpdatedState(placementSpec)
    val currentVisible by rememberUpdatedState(isVisible)
    val currentAnchorInWindow by rememberUpdatedState(activeAnchorInWindow)
    val currentRootToWindow by rememberUpdatedState(rootToWindowOffset)

    val safeHostWidthDp = if (hostWidthPx > 0f && density.density > 0f) hostWidthPx / density.density else 0f
    val safeHostHeightDp = if (hostHeightPx > 0f && density.density > 0f) hostHeightPx / density.density else 0f
    val homeProminentSpec = remember(activeAlbumPreview?.style, safeHostWidthDp, safeHostHeightDp, useDarkCards) {
        if (activeAlbumPreview?.style == AmContextMenuAlbumPreviewStyle.HOME_PROMINENT_SQUARE) {
            computeHomeProminentPreviewSpec(safeHostWidthDp, safeHostHeightDp, useDarkCards)
        } else {
            null
        }
    }
    val floatingPreviewSpec = remember(
        activeAlbumPreview, previewSourceBoundsInWindow, density.density, previewChromeOccluders, hostWidthPx, homeProminentSpec,
    ) {
        if (activeAlbumPreview == null || previewSourceBoundsInWindow == null) {
            null
        } else {
            val occlusionSpec = previewChromeOccluders?.snapshotOcclusionSpec(
                windowWidthPx = if (hostWidthPx > 0f) hostWidthPx else Float.POSITIVE_INFINITY,
            ) ?: MochiPreviewOcclusionSpec()
            val previewClickCallback = activeAlbumPreview.onPreviewClick
            val isFullBleedHero = activeAlbumPreview.style == AmContextMenuAlbumPreviewStyle.FULL_BLEED_HERO
            val resolvedAspectRatio = resolvePreviewArtworkAspectRatio(activeAlbumPreview, previewSourceBoundsInWindow)
            MochiFloatingPreviewSpec(
                sourceBoundsInWindow = previewSourceBoundsInWindow,
                preferredWidthDp = homeProminentSpec?.previewWidthDp ?: resolvePreferredPreviewWidthDp(
                    sourceBoundsInWindow = previewSourceBoundsInWindow,
                    density = density.density,
                    style = activeAlbumPreview.style,
                    hostWidthDp = safeHostWidthDp,
                ),
                footerHeightDp = when {
                    isFullBleedHero -> 0.dp
                    homeProminentSpec != null -> homeProminentSpec.footerHeightDp
                    else -> AM_CONTEXT_MENU_PREVIEW_FOOTER_HEIGHT_DP.dp
                },
                artworkInsetDp = when {
                    isFullBleedHero -> 0.dp
                    homeProminentSpec != null -> homeProminentSpec.artworkInsetDp
                    else -> AM_CONTEXT_MENU_PREVIEW_ARTWORK_INSET_DP.dp
                },
                artworkAspectRatio = resolvedAspectRatio,
                openStartPressScale = activeAlbumPreview.openStartPressScale,
                occlusion = occlusionSpec,
                onPreviewClick = previewClickCallback?.let { callback ->
                    { liveArtworkBoundsInWindow: Rect ->
                        val liveArtworkBoundsInRoot = convertWindowRectToRoot(
                            rectInWindow = liveArtworkBoundsInWindow,
                            rootToWindowOffset = currentRootToWindow,
                        )
                        callback(liveArtworkBoundsInRoot)
                    }
                },
            )
        }
    }

    DisposableEffect(state, dragSession) {
        onDispose {
            state.updateOverlayMounted(false)
            dragSession.updateOverlayVisibility(visible = false)
            dragSession.updateMenuReadyForScrub(false)
            dragSession.updateMountedAnchor(anchorId = null, anchorBoundsInRoot = null, hidden = false)
            dragSession.onRequestDismiss = null
            dragSession.onReleaseOutside = null
        }
    }

    LaunchedEffect(targetRequest) {
        if (targetRequest != null) {
            currentHaptics.tick()
        }
    }

    LaunchedEffect(immediateDismissEpoch) {
        if (immediateDismissEpoch != 0L && state.currentRequest == null) {
            dragSession.notifyImmediateDismiss()
            mochiController.cancelExternalDrag()
            lastDragPosInWindow = null
        }
    }

    LaunchedEffect(isVisible, active?.anchorId, active?.anchorBoundsInRoot) {
        if (isVisible) {
            dragSession.updateOverlayVisibility(
                visible = true,
                anchorId = active?.anchorId,
                anchorBoundsInRoot = active?.anchorBoundsInRoot,
            )
        } else {
            dragSession.updateOverlayVisibility(visible = false)
            dragSession.updateMenuReadyForScrub(false)
            state.updateSettledMenuState(settledOpen = false, request = null)
        }
    }

    // Mirror Mochi's source-trigger handoff and scrub-readiness via distinctUntilChanged for zero idle work.
    LaunchedEffect(mochiController, dragSession, state) {
        snapshotFlow {
            MochiTriggerHandoffSnapshot(
                triggerHidden = mochiController.isTriggerHidden,
                sourceVisibilityAlpha = mochiController.sourceVisibilityAlpha,
                isScrubReady = mochiController.isMenuReadyForScrub,
                isOverlayMounted = mochiController.isOverlayMounted,
            )
        }.distinctUntilChanged().collect { snap ->
            val req = currentActive
            val hideSource = resolveShouldHideContextMenuSource(
                isOverlayMounted = snap.isOverlayMounted,
                shouldHideTriggerSource = currentPlacementSpec.shouldHideTriggerSource, triggerHidden = snap.triggerHidden,
            )
            dragSession.updateMountedAnchor(
                anchorId = req?.anchorId,
                anchorBoundsInRoot = req?.anchorBoundsInRoot,
                hidden = hideSource,
                sourceAlpha = if (hideSource) snap.sourceVisibilityAlpha else 1f,
            )
            val settledOpen = currentVisible && snap.isScrubReady
            dragSession.updateMenuReadyForScrub(settledOpen)
            state.updateSettledMenuState(settledOpen = settledOpen, request = req)
        }
    }

    // Bind dismissal & zero-lift drag commit callbacks from triggers using LocalLiquidMenuDragSession.
    DisposableEffect(dragSession, mochiController) {
        dragSession.onRequestDismiss = {
            mochiController.recordDismiss(currentAnchorInWindow)
            state.dismiss()
        }
        dragSession.onReleaseOutside = {
            if (mochiController.isExternalDragging) {
                mochiController.finishExternalDrag(
                    finalPointerInWindow = lastDragPosInWindow,
                    dismissIfReleasedOutside = false,
                )
                lastDragPosInWindow = null
            }
        }
        onDispose {
            dragSession.onRequestDismiss = null
            dragSession.onReleaseOutside = null
        }
    }

    // Stream live root-space external drag coordinates from triggers into MochiAnchoredMenuController.
    LaunchedEffect(dragSession, mochiController) {
        var wasDragging = false
        snapshotFlow {
            val pos = dragSession.dragPositionInRoot
            ExternalMenuDragSnapshot(
                isDragging = dragSession.isDragging,
                hasPosition = pos != null,
                posX = pos?.x ?: 0f,
                posY = pos?.y ?: 0f,
                hasMovedBeyondThreshold = dragSession.hasMovedBeyondDragThreshold,
            )
        }.collect { snap ->
            if (snap.isDragging && snap.hasPosition) {
                val posInWindow = Offset(snap.posX, snap.posY) + currentRootToWindow
                lastDragPosInWindow = posInWindow
                if (!wasDragging) {
                    wasDragging = true
                    mochiController.startExternalDrag(
                        pointerInWindow = posInWindow,
                        movedBeyondThreshold = snap.hasMovedBeyondThreshold,
                    )
                } else if (!mochiController.isExternalDragging) {
                    mochiController.startExternalDrag(
                        pointerInWindow = posInWindow,
                        movedBeyondThreshold = snap.hasMovedBeyondThreshold,
                    )
                } else {
                    mochiController.updateExternalDrag(
                        pointerInWindow = posInWindow,
                        dragThresholdPx = if (snap.hasMovedBeyondThreshold) 0f else UNREACHED_EXTERNAL_DRAG_THRESHOLD_PX,
                    )
                }
            } else if (wasDragging) {
                wasDragging = false
                if (mochiController.isExternalDragging) {
                    mochiController.cancelExternalDrag()
                }
                lastDragPosInWindow = null
            }
        }
    }

    val brandAccent = AmTheme.colors.brandPrimary
    val starFilledIcon = WeiloMochiIcons.star(selected = true)
    val starOutlineIcon = WeiloMochiIcons.star(selected = false)
    val resolveDisplayIcon: (ImageVector) -> ImageVector = remember(starFilledIcon, starOutlineIcon) {
        { icon ->
            when (icon) {
                AmIcons.StarFilled -> starFilledIcon
                AmIcons.StarOutline -> starOutlineIcon
                else -> icon
            }
        }
    }
    val surfaceTokens = remember(useDarkCards, activeGlassPalette) {
        resolveAmContextMenuSurfaceTokens(
            isDarkSurface = useDarkCards,
            glassPalette = activeGlassPalette,
        )
    }

    val onSelectAction: (AmContextMenuAction) -> Unit = remember(state, dragSession, mochiController) {
        { action ->
            val req = currentActive ?: state.currentRequest
            if (req != null) {
                dispatchAmContextMenuAction(
                    state = state,
                    dragSession = dragSession,
                    expectedRequest = req,
                    action = action,
                    onHapticTick = { currentHaptics.tick() },
                    mochiController = mochiController,
                    anchorBoundsInWindow = currentAnchorInWindow,
                )
            }
        }
    }

    val mochiItems = remember(active, brandAccent, resolveDisplayIcon, onSelectAction) {
        if (active == null || active.actions.isEmpty()) {
            emptyList()
        } else {
            buildMochiAnchoredMenuItems(
                actions = active.actions,
                brandAccent = brandAccent,
                resolveIcon = resolveDisplayIcon,
                onSelect = onSelectAction,
            )
        }
    }

    val hasCompactHeader = active?.header?.title?.isNotBlank() == true
    val hasPromptTitle = !active?.promptTitle?.trim().isNullOrEmpty()
    val hasQuickActions = active?.quickActions?.isNotEmpty() == true
    val hoveredTargetKeyProvider: () -> String? = remember(mochiController) {
        { mochiController.hoveredTargetKey }
    }
    val headerSlot: (@Composable () -> Unit)? = if (active != null && (hasCompactHeader || hasPromptTitle || hasQuickActions)) {
        {
            AmContextMenuHeaderAndQuickSection(
                request = active,
                tokens = surfaceTokens,
                hoveredTargetKeyProvider = hoveredTargetKeyProvider,
                resolveIcon = resolveDisplayIcon,
                onSelect = onSelectAction,
            )
        }
    } else {
        null
    }

    val floatingPreviewSlot: (@Composable (previewState: MochiFloatingPreviewRenderState, targetWidthDp: Dp) -> Unit)? =
        if (activeAlbumPreview != null && floatingPreviewSpec != null) {
            { previewState, targetWidthDp ->
                ContextMenuAlbumPreviewCard(
                    preview = activeAlbumPreview,
                    targetWidthDp = targetWidthDp,
                    previewProgress = { previewState.flightProgress },
                    useDarkCards = useDarkCards,
                    chromeDissolveAlpha = { previewState.chromeDissolveAlpha },
                    isArtworkHandedOff = { previewState.isArtworkHandedOff },
                    isOpeningProvider = { currentVisible },
                )
            }
        } else {
            null
        }

    CompositionLocalProvider(
        LocalAmContextMenuState provides state,
        LocalLiquidMenuDragSession provides dragSession,
    ) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .onGloballyPositioned { coords ->
                    if (coords.isAttached) {
                        rootToWindowOffset = coords.positionInWindow() - coords.positionInRoot()
                        hostWidthPx = coords.size.width.toFloat()
                        hostHeightPx = coords.size.height.toFloat()
                    }
                },
        ) {
            content()

            MochiAnchoredMenuOverlay(
                visible = isVisible,
                onDismissRequest = {
                    val activeReq = state.currentRequest ?: currentActive
                    if (activeReq != null) {
                        dragSession.recordDismissedAnchor(
                            anchorId = activeReq.anchorId,
                            anchorBoundsInRoot = activeReq.anchorBoundsInRoot,
                        )
                    }
                    mochiController.recordDismiss(currentAnchorInWindow)
                    state.dismiss()
                },
                anchorBoundsInWindow = activeAnchorInWindow,
                anchorYFraction = active?.anchorYFraction ?: 0.45f,
                openMode = placementSpec.openMode,
                align = placementSpec.align,
                anchorGap = placementSpec.anchorGapDp.dp,
                preferAbove = placementSpec.preferAbove,
                panelWidth = homeProminentSpec?.menuWidthDp ?: (active?.preferredWidthDp ?: AM_CONTEXT_MENU_WIDTH_DP).dp,
                panelCornerRadius = (active?.cornerRadiusDp ?: AM_CONTEXT_MENU_CORNER_RADIUS_DP).dp,
                externalBackdrop = mochiExternalBackdrop,
                isDarkSurfaceOverride = useDarkCards,
                scrimColor = if (floatingPreviewSpec != null) placementSpec.scrimColor else Color.Transparent,
                controller = mochiController,
                autoDismissOnSelect = false,
                immediateDismissEpoch = immediateDismissEpoch,
                headerContent = headerSlot,
                items = mochiItems,
                onCollapseFinished = {
                    if (state.currentRequest == null) {
                        renderedRequest = null
                        state.updateOverlayMounted(false)
                        dragSession.updateMountedAnchor(
                            anchorId = null,
                            anchorBoundsInRoot = null,
                            hidden = false,
                            sourceAlpha = 1f,
                        )
                    }
                },
                scrimTestTag = "am_context_menu_scrim",
                panelTestTag = active?.panelTestTag ?: "am_context_menu_sheet",
                floatingPreview = floatingPreviewSpec,
                floatingPreviewContent = floatingPreviewSlot,
            )
        }
    }
}

/**
 * Header & top 3-column quick-action section mounted inside [MochiAnchoredMenuOverlay]'s
 * `headerContent` slot so quick-action tiles share Mochi's unified target registry, dual-spring
 * trailing highlight pill, fingertip glow, and Cover-mode anti-misclick guard alongside `items`.
 */
@Composable
private fun AmContextMenuHeaderAndQuickSection(
    request: AmContextMenuRequest,
    tokens: AmContextMenuSurfaceTokens,
    hoveredTargetKeyProvider: () -> String?,
    resolveIcon: (ImageVector) -> ImageVector,
    onSelect: (AmContextMenuAction) -> Unit,
) {
    val header = request.header?.takeIf { it.title.isNotBlank() }
    val promptTitle = request.promptTitle?.trim()?.takeIf { it.isNotEmpty() }
    val hasQuickActions = request.quickActions.isNotEmpty()

    Column(modifier = Modifier.fillMaxWidth()) {
        if (header != null) {
            ContextMenuCompactHeader(
                header = header,
                tokens = tokens,
            )
            if (promptTitle != null || hasQuickActions) {
                ContextMenuInsetDivider(color = tokens.dividerColor)
            }
        }

        if (promptTitle != null) {
            BasicText(
                text = promptTitle,
                style = AmTheme.typography.subhead.copy(
                    fontSize = 13.5.sp,
                    lineHeight = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = tokens.labelPrimary.copy(alpha = 0.90f),
                    textAlign = TextAlign.Center,
                ),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            )
            if (hasQuickActions) {
                ContextMenuInsetDivider(color = tokens.dividerColor)
            }
        }

        if (hasQuickActions) {
            ContextMenuQuickActionStrip(
                quickActions = request.quickActions,
                tokens = tokens,
                hoveredTargetKeyProvider = hoveredTargetKeyProvider,
                resolveIcon = resolveIcon,
                onSelect = onSelect,
            )
        }
    }
}

@Composable
private fun ContextMenuInsetDivider(
    color: Color,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp)
            .height(0.5.dp)
            .background(color),
    )
}

@Composable
private fun ContextMenuCompactHeader(
    header: AmContextMenuHeader,
    tokens: AmContextMenuSurfaceTokens,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AmCoverArtwork(
            request = header.coverRequest,
            contentDescription = header.title,
            shape = AmShapes.ArtworkQueue,
            modifier = Modifier.size(40.dp),
            placeholderContent = {
                Image(
                    painter = rememberVectorPainter(AmIcons.MusicNote),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(tokens.labelTertiary),
                    modifier = Modifier.size(18.dp),
                )
            },
        )
        Spacer(modifier = Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            BasicText(
                text = header.title,
                style = AmTheme.typography.headline.copy(
                    fontSize = 14.5.sp,
                    lineHeight = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = tokens.labelPrimary,
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (header.subtitle.isNotBlank()) {
                Spacer(modifier = Modifier.height(1.dp))
                BasicText(
                    text = header.subtitle,
                    style = AmTheme.typography.subhead.copy(
                        fontSize = 12.sp,
                        lineHeight = 15.sp,
                        color = tokens.labelSecondary,
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * Top 3-column horizontal quick-action strip (`~58.dp` tall icon+label tiles, or compact `46.dp`
 * text-only confirm tiles) registered with [Modifier.mochiMenuTarget] so tiles share the same
 * continuous dual-spring highlight pill, fingertip glow, and drag-select handoff as rows below.
 */
@Composable
private fun ContextMenuQuickActionStrip(
    quickActions: ImmutableList<AmContextMenuAction>,
    tokens: AmContextMenuSurfaceTokens,
    hoveredTargetKeyProvider: () -> String?,
    resolveIcon: (ImageVector) -> ImageVector,
    onSelect: (AmContextMenuAction) -> Unit,
) {
    val brandAccent = AmTheme.colors.brandPrimary
    val timeScale = LocalJellyTimeScale.current
    val isTextOnlyRow = remember(quickActions) { quickActions.all { it.icon == null } }
    val tileCornerRadius = AM_CONTEXT_MENU_QUICK_TILE_CORNER_RADIUS_DP.dp
    val tileShape = remember(tileCornerRadius) { MochiRoundedRectangle(tileCornerRadius) }
    val tileHeight = if (isTextOnlyRow) 46.dp else AM_CONTEXT_MENU_QUICK_TILE_HEIGHT_DP.dp
    val innerInset = AM_CONTEXT_MENU_INNER_INSET_DP.dp

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("am_context_menu_quick_row")
            .padding(horizontal = innerInset, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(if (isTextOnlyRow) 6.dp else 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        quickActions.take(3).forEach { action ->
            ContextMenuQuickActionTile(
                action = action,
                tokens = tokens,
                brandAccent = brandAccent,
                timeScale = timeScale,
                isTextOnlyRow = isTextOnlyRow,
                tileCornerRadius = tileCornerRadius,
                tileShape = tileShape,
                tileHeight = tileHeight,
                hoveredTargetKeyProvider = hoveredTargetKeyProvider,
                resolveIcon = resolveIcon,
                onSelect = onSelect,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun ContextMenuQuickActionTile(
    action: AmContextMenuAction,
    tokens: AmContextMenuSurfaceTokens,
    brandAccent: Color,
    timeScale: Float,
    isTextOnlyRow: Boolean,
    tileCornerRadius: Dp,
    tileShape: Shape,
    tileHeight: Dp,
    hoveredTargetKeyProvider: () -> String?,
    resolveIcon: (ImageVector) -> ImageVector,
    onSelect: (AmContextMenuAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    val targetKey = "quick:${action.id}"
    val isHovered by remember(targetKey, hoveredTargetKeyProvider) {
        derivedStateOf { hoveredTargetKeyProvider() == targetKey }
    }
    val hoverScaleState = animateFloatAsState(
        targetValue = if (isHovered) 1.055f else 1f,
        animationSpec = spring(
            dampingRatio = 0.85f,
            stiffness = effectiveLiquidStiffness(520f, timeScale),
        ),
        label = "context_menu_quick_hover_scale",
    )
    val iconTint = resolveActionIconTint(
        action = action,
        tokens = tokens,
        defaultActiveTint = brandAccent,
    )
    val labelTint = when {
        action.isDestructive -> tokens.destructive
        isTextOnlyRow && action.isActive -> action.activeTint ?: brandAccent
        isHovered -> tokens.labelPrimary
        else -> tokens.labelPrimary.copy(alpha = 0.94f)
    }

    Box(
        modifier = modifier
            .height(tileHeight)
            .clip(tileShape)
            .testTag(action.testTag ?: "context_menu_action_${action.id}")
            .mochiMenuTarget(
                key = targetKey,
                enabled = true,
                cornerRadius = tileCornerRadius,
                onSelect = { onSelect(action) },
            )
            .semantics(mergeDescendants = true) {
                role = Role.Button
                onClick {
                    onSelect(action)
                    true
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier
                .graphicsLayer {
                    val s = hoverScaleState.value
                    scaleX = s
                    scaleY = s
                }
                .padding(horizontal = 4.dp),
        ) {
            if (action.icon != null) {
                val resolvedIcon = resolveIcon(action.icon)
                Image(
                    painter = rememberVectorPainter(resolvedIcon),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(iconTint),
                    modifier = Modifier.size(20.dp),
                )
                Spacer(modifier = Modifier.height(4.dp))
            }
            BasicText(
                text = action.label,
                style = AmTheme.typography.caption1.copy(
                    fontSize = if (isTextOnlyRow) 15.5.sp else 12.sp,
                    lineHeight = if (isTextOnlyRow) 19.sp else 14.5.sp,
                    color = labelTint,
                    fontWeight = if (isTextOnlyRow) FontWeight.SemiBold else FontWeight.Medium,
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

internal fun dispatchAmContextMenuAction(
    state: AmContextMenuState,
    dragSession: LiquidMenuDragSession,
    expectedRequest: AmContextMenuRequest?,
    action: AmContextMenuAction,
    onHapticTick: () -> Unit = {},
    mochiController: MochiAnchoredMenuController? = null,
    anchorBoundsInWindow: Rect? = null,
): Boolean {
    val current = state.currentRequest ?: return false
    if (expectedRequest != null && current !== expectedRequest) return false
    onHapticTick()
    val epochBefore = state.immediateDismissEpoch
    current.onAction(action)
    when {
        state.currentRequest === current -> {
            dragSession.recordDismissedAnchor(
                anchorId = current.anchorId,
                anchorBoundsInRoot = current.anchorBoundsInRoot,
            )
            mochiController?.recordDismiss(anchorBoundsInWindow)
            state.dismiss()
        }

        state.currentRequest == null -> {
            if (state.immediateDismissEpoch != epochBefore) {
                dragSession.notifyImmediateDismiss()
            } else {
                dragSession.recordDismissedAnchor(
                    anchorId = current.anchorId,
                    anchorBoundsInRoot = current.anchorBoundsInRoot,
                )
                mochiController?.recordDismiss(anchorBoundsInWindow)
            }
        }

        else -> {
            // Callback synchronously replaced the menu with a new request (with or without
            // calling dismissImmediately() first): preserve the new menu and its drag session.
        }
    }
    return true
}

internal fun resolveActionIconTint(
    action: AmContextMenuAction,
    tokens: AmContextMenuSurfaceTokens,
    defaultActiveTint: Color,
): Color = when {
    action.isDestructive -> tokens.destructive
    action.isActive -> action.activeTint ?: defaultActiveTint
    else -> tokens.labelPrimary
}

/**
 * Convenience modifier adding iOS-style long-press gesture that automatically captures the item's
 * vertical screen fraction so [AmContextMenuHost] flips intelligently near the bottom edge and
 * hands off continuous hold-drag selection into [LocalLiquidMenuDragSession].
 */
fun Modifier.amContextMenuTrigger(
    onTap: (() -> Unit)? = null,
    onOpenMenu: (anchorYFraction: Float) -> Unit,
    enabled: Boolean = true,
    onTapLabel: String? = null,
    onOpenMenuLabel: String? = null,
): Modifier = this.liquidMenuLongPressTriggerWithRootHeight(
    onTap = onTap,
    enabled = enabled,
    isInScrollableContainer = true,
    onTapLabel = onTapLabel,
    onOpenMenuLabel = onOpenMenuLabel,
    onOpenMenu = { boundsInRoot, rootHeightPx ->
        val rootHeight = rootHeightPx.coerceAtLeast(1).toFloat()
        val centerYFraction = if (boundsInRoot.isEmpty || !boundsInRoot.center.y.isFinite()) {
            0.45f
        } else {
            (boundsInRoot.center.y / rootHeight).coerceIn(0.05f, 0.95f)
        }
        onOpenMenu(centerYFraction)
    },
)

/**
 * Anchored Liquid Menu trigger modifier capturing both vertical screen fraction and root-space
 * bounding [Rect] so [AmContextMenuHost] expands directly from the trigger button.
 *
 * When [onTap] is `null` (dedicated `...` menu buttons), delegates directly to
 * [Modifier.liquidMenuTriggerWithRootHeight] for press-hold radial glass bloom, lift scaling,
 * vertical drag auto-open, single-tap open, and zero-lift continuous drag selection.
 *
 * When [onTap] is non-null (song rows, album/playlist cards), delegates directly to
 * [Modifier.liquidMenuLongPressTriggerWithRootHeight] so quick tap executes [onTap] while holding
 * still opens the menu and supports both lift-in-place and continuous hold-drag selection.
 */
fun Modifier.amContextMenuAnchorTrigger(
    onTap: (() -> Unit)? = null,
    enabled: Boolean = true,
    isInScrollableContainer: Boolean = false,
    bloomShape: Shape = CircleShape,
    bloomLiftScale: Float = 1.12f,
    anchorId: String? = null,
    onTapLabel: String? = null,
    onOpenMenuLabel: String? = null,
    mergeDescendants: Boolean = false,
    anticipationState: LiquidMenuPressAnticipationState? = null,
    onOpenMenu: (anchorYFraction: Float, anchorBoundsInRoot: Rect) -> Unit,
): Modifier = if (onTap == null) {
    this.liquidMenuTriggerWithRootHeight(
        enabled = enabled, isInScrollableContainer = isInScrollableContainer,
        bloomShape = bloomShape, bloomLiftScale = bloomLiftScale,
        anchorId = anchorId, accessibilityActionLabel = onOpenMenuLabel,
        onOpen = { boundsInRoot, rootHeightPx ->
            val rootHeight = rootHeightPx.coerceAtLeast(1).toFloat()
            onOpenMenu((boundsInRoot.center.y / rootHeight).coerceIn(0.05f, 0.95f), boundsInRoot)
        },
    )
} else {
    this.liquidMenuLongPressTriggerWithRootHeight(
        onTap = onTap, enabled = enabled, isInScrollableContainer = true,
        anchorId = anchorId, onTapLabel = onTapLabel, onOpenMenuLabel = onOpenMenuLabel,
        mergeDescendants = mergeDescendants, anticipationState = anticipationState,
        onOpenMenu = { boundsInRoot, rootHeightPx ->
            val rootHeight = rootHeightPx.coerceAtLeast(1).toFloat()
            val centerYFraction = if (boundsInRoot.isEmpty || !boundsInRoot.center.y.isFinite()) 0.45f else (boundsInRoot.center.y / rootHeight).coerceIn(0.05f, 0.95f)
            onOpenMenu(centerYFraction, boundsInRoot)
        },
    )
}

@Immutable
private data class ExternalMenuDragSnapshot(
    val isDragging: Boolean,
    val hasPosition: Boolean,
    val posX: Float,
    val posY: Float,
    val hasMovedBeyondThreshold: Boolean,
)
