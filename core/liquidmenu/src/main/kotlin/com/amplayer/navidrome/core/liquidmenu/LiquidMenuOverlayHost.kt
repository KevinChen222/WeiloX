package com.amplayer.navidrome.core.liquidmenu

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.jelly.LocalJellyTimeScale
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.rememberQuantizedBlurEffectPool
import com.amplayer.navidrome.core.liquidglass.tokens.LiquidGlassPalette
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassEnvironment
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassPalette
import com.kyant.capsule.ContinuousRoundedRectangle
import kotlinx.coroutines.flow.first
import kotlin.math.roundToInt

private class CachedInnerClipShapeHolder {
    private var lastKey: Int = Int.MIN_VALUE
    private var cached: ContinuousRoundedRectangle? = null

    fun get(radiusDp: Float): ContinuousRoundedRectangle {
        val safe = if (radiusDp.isFinite()) radiusDp.coerceAtLeast(1f) else LiquidMenuAnchor.DEFAULT_CORNER_RADIUS_DP
        val key = (safe * 4f).roundToInt()
        val existing = cached
        if (key != lastKey || existing == null) {
            lastKey = key
            val created = ContinuousRoundedRectangle((key * 0.25f).dp)
            cached = created
            return created
        }
        return existing
    }
}

/**
 * Computes the local (unscaled) corner radius in dp for the fixed resting-size Liquid Menu shell
 * so that after GPU `layerBlock` scaling `(liveWidthPx / restWidthPx, liveHeightPx / restHeightPx)`
 * the rendered droplet matches [targetCornerRadiusDp] cleanly without propagating NaN/Infinity.
 */
internal fun computeLiquidMenuLocalCornerRadiusDp(
    liveWidthPx: Float,
    liveHeightPx: Float,
    restWidthPx: Float,
    restHeightPx: Float,
    targetCornerRadiusDp: Float,
    densityPx: Float,
): Float {
    val safeDensity = if (densityPx.isFinite() && densityPx > 0f) densityPx else 1f
    val safeRestW = if (restWidthPx.isFinite()) restWidthPx.coerceAtLeast(1f) else 1f
    val safeRestH = if (restHeightPx.isFinite()) restHeightPx.coerceAtLeast(1f) else 1f
    val safeLiveW = if (liveWidthPx.isFinite()) liveWidthPx.coerceAtLeast(0f) else safeRestW
    val safeLiveH = if (liveHeightPx.isFinite()) liveHeightPx.coerceAtLeast(0f) else safeRestH
    val minScale = minOf(safeLiveW / safeRestW, safeLiveH / safeRestH).coerceAtLeast(0.12f)
    val maxLocalDp = ((minOf(safeRestW, safeRestH) * 0.5f) / safeDensity).coerceAtLeast(1f)
    val raw = if (targetCornerRadiusDp.isFinite() && targetCornerRadiusDp > 0f) {
        targetCornerRadiusDp
    } else {
        LiquidMenuAnchor.DEFAULT_CORNER_RADIUS_DP
    }
    return (raw / minScale).coerceIn(1f, maxLocalDp)
}

/**
 * Scope exposed to the [LiquidMenuOverlayHost] `panelContent` slot.
 */
@Immutable
data class LiquidMenuHostScope(
    val placement: LiquidMenuPlacement,
    val hoveredTargetId: String?,
    val isDarkSurface: Boolean,
    val targetRegistry: LiquidMenuTargetRegistry,
)

/**
 * Generic, reusable Liquid Menu overlay host suitable for context menus, toolbar dropdowns,
 * and anchored inline popovers (such as Now Playing song/artist Go-To capsules).
 *
 * Key guarantees:
 * - **Zero full-screen background blur and zero full-screen dark scrim**: the click-outside
 *   dismiss layer is 100% transparent, keeping underlying artwork and text completely sharp.
 * - **Fixed-size GPU-driven droplet morph**: measures and places the glass shell once at its
 *   resting `(restW, restH)` bounds and drives the live droplet morph and rubberband stretch
 *   purely via `graphicsLayer` (`layerBlock`) scale/translation with scale-compensated corners,
 *   eliminating per-frame Skia Vulkan `VkImage` reallocations while keeping backdrop refraction
 *   and edge curvature razor-sharp. Only inner menu content scales & clears transient blur inside
 *   the hardware-clipped shell.
 * - **Trigger source handoff**: hides the live anchor trigger cleanly via [dragSession] while
 *   mounted above the handoff threshold, restoring it seamlessly on collapse.
 * - **Centered rubberband flex & continuous drag-select**: applies rubberband stretch on its own
 *   `graphicsLayer` with centered horizontal pivot (`pivotX = 0.5f`) and scaled translation.
 */
@Composable
fun LiquidMenuOverlayHost(
    visible: Boolean,
    anchor: LiquidMenuAnchor,
    onDismiss: () -> Unit,
    onCommitTarget: (String) -> Unit,
    modifier: Modifier = Modifier,
    backdrop: LiquidBackdrop? = LocalLiquidBackdrop.current,
    isDarkSurface: Boolean = LocalLiquidGlassEnvironment.current.isDark,
    ambientPalette: LiquidGlassPalette? = LocalLiquidGlassPalette.current,
    dragSession: LiquidMenuDragSession? = LocalLiquidMenuDragSession.current,
    dismissOnDragReleaseOutside: Boolean = false,
    immediateDismissEpoch: Long = 0L,
    onHoveredTargetChanged: (String?) -> Unit = {},
    onCollapseFinished: (() -> Unit)? = null,
    scrimTestTag: String? = null,
    panelTestTag: String? = null,
    panelContent: @Composable BoxScope.(LiquidMenuHostScope) -> Unit,
) {
    val activeSession = dragSession ?: rememberLiquidMenuDragSession()
    val targetRegistry = rememberLiquidMenuTargetRegistry()
    val pillState = rememberLiquidMenuSlidingPillState()
    // Single-bucket 9px blur pool keeps portal reveal blur cached on one VkImage pair across
    // open/close on QHD+ displays (0 per-frame vkAllocateMemory, minimal GPU fill-rate).
    val internalContentBlurPool = rememberQuantizedBlurEffectPool(stepPx = 9f)
    val density = LocalDensity.current
    val densityPx = density.density
    val timeScale by rememberUpdatedState(LocalJellyTimeScale.current)
    val currentVisible by rememberUpdatedState(visible)

    val topInsetPx = WindowInsets.statusBars.getTop(density).toFloat()
    val bottomInsetPx = WindowInsets.navigationBars.getBottom(density).toFloat()

    // Preserve last visible anchor during collapse animation so geometry never resets mid-close.
    var activeAnchor by remember { mutableStateOf(anchor) }
    if (visible) {
        activeAnchor = anchor
    }

    val morphEngine = remember {
        LiquidMenuMorphEngine(
            panelWidthDp = anchor.preferredWidthDp,
            targetCornerRadiusDp = anchor.cornerRadiusDp,
            density = densityPx,
            startExpanded = false,
        )
    }
    val flexEngine = remember { LiquidMenuPanelFlexEngine() }

    var isMounted by remember { mutableStateOf(visible) }
    var wakeCounter by remember { mutableIntStateOf(0) }
    var morphFrame by remember { mutableStateOf(morphEngine.currentFrame()) }
    var flexFrame by remember { mutableStateOf(flexEngine.currentFrame()) }

    var hostOriginInRoot by remember { mutableStateOf(Offset.Zero) }

    val layoutHolder = remember {
        val initialPlacement = LiquidMenuPlacementMath.estimateInitialPlacement(
            anchor = anchor,
            hostWidthPx = 393f * densityPx,
            hostHeightPx = 852f * densityPx,
            hostOriginInRoot = Offset.Zero,
            density = densityPx,
            windowTopInsetPx = topInsetPx,
            windowBottomInsetPx = bottomInsetPx,
        )
        HostLayoutHolder(
            hostWidthPx = 393f * densityPx,
            hostHeightPx = 852f * densityPx,
            placement = initialPlacement,
            anchorBoundsInHost = anchor.anchorBoundsInRoot,
            liveLeftPx = initialPlacement.leftPx,
            liveTopPx = initialPlacement.topPx,
        )
    }

    val currentOnDismiss by rememberUpdatedState(onDismiss)
    val currentOnCommitTarget by rememberUpdatedState(onCommitTarget)
    val currentDismissOnOutside by rememberUpdatedState(dismissOnDragReleaseOutside)
    val currentOnCollapseFinished by rememberUpdatedState(onCollapseFinished)

    var lastHandledImmediateDismissEpoch by remember { mutableLongStateOf(immediateDismissEpoch) }
    var pendingImmediateCollapseNotify by remember { mutableStateOf(false) }
    if (immediateDismissEpoch != lastHandledImmediateDismissEpoch) {
        lastHandledImmediateDismissEpoch = immediateDismissEpoch
        if (!visible && isMounted) {
            targetRegistry.clear()
            morphEngine.resetCollapsed()
            morphFrame = morphEngine.currentFrame()
            flexEngine.reset(opensAbove = layoutHolder.placement.opensAbove)
            flexFrame = flexEngine.currentFrame()
            layoutHolder.invalidatePlacementCache()
            isMounted = false
            pendingImmediateCollapseNotify = true
        }
    }

    LaunchedEffect(immediateDismissEpoch) {
        if (immediateDismissEpoch != 0L && !currentVisible) {
            pillState.snapReset()
            activeSession.notifyImmediateDismiss()
            if (pendingImmediateCollapseNotify) {
                pendingImmediateCollapseNotify = false
                currentOnCollapseFinished?.invoke()
            }
        }
    }

    // Bind active drag session callbacks and target registry while mounted.
    DisposableEffect(activeSession, targetRegistry, isMounted) {
        if (isMounted) {
            activeSession.targetRegistry = targetRegistry
            activeSession.onCommitHovered = { targetId ->
                currentOnCommitTarget(targetId)
            }
            activeSession.onReleaseOutside = {
                if (currentDismissOnOutside) {
                    activeSession.dismissActiveMenu(
                        anchorId = activeAnchor.anchorId,
                        anchorBoundsInRoot = activeAnchor.anchorBoundsInRoot,
                        invokeCallback = false,
                    )
                    currentOnDismiss()
                }
            }
            activeSession.onRequestDismiss = {
                currentOnDismiss()
            }
        }
        onDispose {
            if (activeSession.targetRegistry === targetRegistry) {
                activeSession.updateOverlayVisibility(visible = false)
                activeSession.updateMenuReadyForScrub(false)
                activeSession.updateMountedAnchor(anchorId = null, anchorBoundsInRoot = null, hidden = false)
                activeSession.targetRegistry = null
                activeSession.onCommitHovered = null
                activeSession.onReleaseOutside = null
                activeSession.onRequestDismiss = null
            }
        }
    }

    // Trigger open / close retargeting without destroying in-flight spring velocity.
    LaunchedEffect(visible) {
        if (visible) {
            layoutHolder.invalidatePlacementCache()
            activeSession.updateOverlayVisibility(
                visible = true,
                anchorId = activeAnchor.anchorId,
                anchorBoundsInRoot = activeAnchor.anchorBoundsInRoot,
            )
            val anchorInHost = activeAnchor.anchorBoundsInRoot?.translate(
                -hostOriginInRoot.x,
                -hostOriginInRoot.y,
            )
            val estimated = LiquidMenuPlacementMath.estimateInitialPlacement(
                anchor = activeAnchor,
                hostWidthPx = layoutHolder.hostWidthPx,
                hostHeightPx = layoutHolder.hostHeightPx,
                hostOriginInRoot = hostOriginInRoot,
                density = densityPx,
                windowTopInsetPx = topInsetPx,
                windowBottomInsetPx = bottomInsetPx,
            )
            layoutHolder.placement = estimated
            layoutHolder.anchorBoundsInHost = anchorInHost

            if (!isMounted) {
                // Fresh launch from unmounted state: snap collapsed droplet cleanly to new trigger.
                morphEngine.resetCollapsed()
            }
            morphEngine.updateGeometry(
                targetBoundsInHost = estimated.boundsInRoot,
                anchorBoundsInHost = anchorInHost,
                targetCornerRadiusDp = activeAnchor.cornerRadiusDp,
                opensAbove = estimated.opensAbove,
                anchorOriginXFraction = estimated.anchorOriginXFraction,
                density = densityPx,
            )
            morphEngine.retarget(expanded = true)
            val launchFrame = morphEngine.currentFrame()
            layoutHolder.liveLeftPx = launchFrame.leftPx
            layoutHolder.liveTopPx = launchFrame.topPx
            morphFrame = launchFrame
            isMounted = true
            wakeCounter++
        } else if (isMounted) {
            activeSession.updateOverlayVisibility(visible = false)
            activeSession.updateMenuReadyForScrub(false)
            flexEngine.release()
            morphEngine.retarget(expanded = false)
            morphFrame = morphEngine.currentFrame()
            wakeCounter++
        }
    }

    // Keep drag-session anchor metadata aligned when the active menu is synchronously replaced
    // with another request while `visible` remains `true`.
    LaunchedEffect(visible, activeAnchor.anchorId, activeAnchor.anchorBoundsInRoot) {
        if (visible) {
            activeSession.updateOverlayVisibility(
                visible = true,
                anchorId = activeAnchor.anchorId,
                anchorBoundsInRoot = activeAnchor.anchorBoundsInRoot,
            )
        }
    }

    // Single 120Hz frame loop keyed ONLY on isMounted so toggling drag never restarts the clock.
    // Parks with zero frame callbacks via snapshotFlow whenever morph & all flex channels are settled
    // (including during a stationary finger hold while reading menu options).
    LaunchedEffect(isMounted) {
        if (!isMounted) return@LaunchedEffect

        var hasParkedSnapshot = false
        var lastParkedWake = 0
        var lastParkedDragging = false
        var lastParkedDragOrigin: Offset? = null
        var lastParkedDragPos: Offset? = null
        var lastParkedPanelBounds: Rect = Rect.Zero

        while (isMounted) {
            snapshotFlow {
                // Read all wake sources unconditionally before any short-circuit
                // so Compose Snapshot subscribes to every wake signal while parked.
                val wake = wakeCounter
                val vis = currentVisible
                val dragging = activeSession.isDragging
                val dragOrigin = activeSession.dragOriginInRoot
                val dragPos = activeSession.dragPositionInRoot
                val panelBounds = targetRegistry.panelBoundsInRoot

                val needsMorph = vis != morphEngine.targetExpanded || !morphEngine.isSettled
                val dragInputsChanged = !hasParkedSnapshot ||
                    wake != lastParkedWake ||
                    dragging != lastParkedDragging ||
                    dragOrigin != lastParkedDragOrigin ||
                    dragPos != lastParkedDragPos ||
                    (dragging && panelBounds != lastParkedPanelBounds)
                val needsFlex = !flexEngine.areAllChannelsSettled ||
                    dragInputsChanged ||
                    (!dragging && flexEngine.isDragging)
                val needsCloseUnmount = !vis && isMounted
                needsMorph || needsFlex || needsCloseUnmount
            }.first { it }

            var lastFrameNanos = 0L
            while (isMounted) {
                val frameNanos = withFrameNanos { it }
                val dtSeconds = if (lastFrameNanos == 0L) {
                    1f / 120f
                } else {
                    ((frameNanos - lastFrameNanos) / 1_000_000_000f).coerceIn(1f / 240f, 0.05f)
                }
                lastFrameNanos = frameNanos

                val stepWake = wakeCounter
                val currentScale = timeScale
                val currentPlacement = layoutHolder.placement
                val nextMorph = morphEngine.step(dtSeconds, currentScale)
                layoutHolder.liveLeftPx = nextMorph.leftPx
                layoutHolder.liveTopPx = nextMorph.topPx
                morphFrame = nextMorph

                val panelOverlapsAnchor = layoutHolder.anchorBoundsInHost?.let { anchorRect ->
                    !anchorRect.isEmpty && currentPlacement.boundsInRoot.overlaps(anchorRect)
                } == true
                activeSession.updateMountedAnchor(
                    anchorId = activeAnchor.anchorId,
                    anchorBoundsInRoot = activeAnchor.anchorBoundsInRoot,
                    hidden = activeAnchor.hideTriggerSource && panelOverlapsAnchor && nextMorph.isTriggerHidden,
                )

                val readyForScrub = currentVisible &&
                    nextMorph.contentProgress >= LiquidMenuDragSession.SCRUB_READY_PROGRESS
                activeSession.updateMenuReadyForScrub(readyForScrub)

                val stepDragging = activeSession.isDragging
                val dragOrigin = activeSession.dragOriginInRoot
                val dragPos = activeSession.dragPositionInRoot
                val stepPanelBounds = targetRegistry.panelBoundsInRoot
                if (stepDragging && readyForScrub && dragOrigin != null && dragPos != null) {
                    flexEngine.updateDrag(
                        dragOriginInRoot = dragOrigin,
                        dragPositionInRoot = dragPos,
                        panelBoundsInRoot = stepPanelBounds,
                        opensAbove = currentPlacement.opensAbove,
                        density = densityPx,
                        dtSeconds = dtSeconds,
                    )
                } else if (flexEngine.isDragging) {
                    flexEngine.release()
                }

                val nextFlex = flexEngine.step(dtSeconds, currentScale)
                flexFrame = nextFlex

                if (!currentVisible &&
                    (nextMorph.isVisuallyCollapsed ||
                        nextMorph.panelAlpha <= LiquidMenuMorphEngine.COLLAPSE_UNMOUNT_ALPHA_THRESHOLD)
                ) {
                    isMounted = false
                    hasParkedSnapshot = false
                    activeSession.updateOverlayVisibility(visible = false)
                    activeSession.updateMountedAnchor(anchorId = null, anchorBoundsInRoot = null, hidden = false)
                    activeSession.updateMenuReadyForScrub(false)
                    targetRegistry.clear()
                    pillState.snapReset()
                    morphEngine.resetCollapsed()
                    morphFrame = morphEngine.currentFrame()
                    flexEngine.reset(opensAbove = currentPlacement.opensAbove)
                    flexFrame = flexEngine.currentFrame()
                    layoutHolder.invalidatePlacementCache()
                    currentOnCollapseFinished?.invoke()
                    break
                }

                if (nextMorph.isSettled &&
                    flexEngine.areAllChannelsSettled &&
                    currentVisible == morphEngine.targetExpanded
                ) {
                    val postWake = wakeCounter
                    val postDragging = activeSession.isDragging
                    val postOrigin = activeSession.dragOriginInRoot
                    val postPos = activeSession.dragPositionInRoot
                    val postBounds = targetRegistry.panelBoundsInRoot
                    if (
                        postWake == stepWake &&
                        postDragging == stepDragging &&
                        postOrigin == dragOrigin &&
                        postPos == dragPos &&
                        (!postDragging || postBounds == stepPanelBounds) &&
                        (postDragging || !flexEngine.isDragging)
                    ) {
                        hasParkedSnapshot = true
                        lastParkedWake = postWake
                        lastParkedDragging = postDragging
                        lastParkedDragOrigin = postOrigin
                        lastParkedDragPos = postPos
                        lastParkedPanelBounds = postBounds
                        break
                    }
                }
            }
        }
    }

    if (!isMounted) return

    val innerClipShapeHolder = remember { CachedInnerClipShapeHolder() }
    val dismissFromOverlay: () -> Unit = {
        if (currentVisible) {
            activeSession.dismissActiveMenu(
                anchorId = activeAnchor.anchorId,
                anchorBoundsInRoot = activeAnchor.anchorBoundsInRoot,
                invokeCallback = false,
            )
            currentOnDismiss()
        }
    }

    fun computeLocalCornerRadiusDp(m: LiquidMenuMorphFrame): Float {
        val p = layoutHolder.placement
        return computeLiquidMenuLocalCornerRadiusDp(
            liveWidthPx = m.widthPx,
            liveHeightPx = m.heightPx,
            restWidthPx = p.widthPx,
            restHeightPx = p.heightPx,
            targetCornerRadiusDp = m.cornerRadiusDp,
            densityPx = densityPx,
        )
    }

    Layout(
        modifier = modifier
            .fillMaxSize()
            .onGloballyPositioned { coords ->
                if (coords.isAttached) {
                    val newOrigin = coords.localToRoot(Offset.Zero)
                    if (newOrigin != hostOriginInRoot) {
                        hostOriginInRoot = newOrigin
                    }
                    val currentPlacement = layoutHolder.placement
                    targetRegistry.updatePanelFrame(
                        originInRoot = newOrigin + Offset(currentPlacement.leftPx, currentPlacement.topPx),
                        widthPx = currentPlacement.widthPx,
                        heightPx = currentPlacement.heightPx,
                        density = densityPx,
                    )
                }
            },
        content = {
            // Child 0: 100% transparent click-outside dismiss surface (zero blur, zero scrim dim).
            // Consumes the full down..up pointer stream in Initial pass so tapping anywhere on the
            // page or on the exposed original trigger button reliably dismisses once without ever
            // passing through to reopen the menu or activate underlying controls.
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .semantics {
                        if (scrimTestTag != null) {
                            testTag = scrimTestTag
                        }
                        onClick {
                            dismissFromOverlay()
                            true
                        }
                    }
                    .pointerInput(activeSession) {
                        awaitEachGesture {
                            val down = awaitFirstDown(
                                requireUnconsumed = false,
                                pass = PointerEventPass.Initial,
                            )
                            down.consume()
                            val dismissedOnDown = currentVisible
                            if (dismissedOnDown) {
                                dismissFromOverlay()
                            } else {
                                activeSession.extendReopenSuppression()
                            }
                            try {
                                while (true) {
                                    val event = awaitPointerEvent(pass = PointerEventPass.Initial)
                                    event.changes.forEach { it.consume() }
                                    if (event.changes.none { it.pressed }) {
                                        break
                                    }
                                }
                            } finally {
                                if (dismissedOnDown) {
                                    activeSession.extendReopenSuppression()
                                }
                            }
                        }
                    },
            )

            // Child 1: Fixed resting-size Liquid Glass shell driven purely by GPU layerBlock
            // scale/translation (zero per-frame layout resizes -> zero Skia Vulkan VkImage
            // reallocations; unclipped outer shadow; hardware analytical inner clip).
            Layout(
                modifier = Modifier
                    .then(
                        if (panelTestTag != null) {
                            Modifier.semantics { testTag = panelTestTag }
                        } else {
                            Modifier
                        },
                    )
                    .liquidMenuPanelDrag(
                        session = activeSession,
                        panelOriginInRootProvider = {
                            val p = layoutHolder.placement
                            hostOriginInRoot + Offset(p.leftPx, p.topPx)
                        },
                        enabled = visible && activeSession.isMenuReadyForScrub,
                        isVisible = visible,
                        anchorBoundsInRootProvider = {
                            LiquidMenuTapPolicy.resolveEffectivePanelDismissZone(
                                dismissZoneInRoot = activeSession.resolveDismissZoneBoundsInRoot(
                                    fallbackAnchorBounds = activeAnchor.anchorBoundsInRoot,
                                    anchorId = activeAnchor.anchorId,
                                ),
                                panelWidthPx = layoutHolder.placement.widthPx,
                            )
                        },
                        onDismissAtAnchor = dismissFromOverlay,
                    )
                    .liquidMenuGlassPanel(
                        cornerRadiusDpProvider = { computeLocalCornerRadiusDp(morphFrame) },
                        opticsWeightProvider = { morphFrame.opticsWeight },
                        edgeLensBoostProvider = { morphFrame.edgeLensBoost },
                        flexFrameProvider = { flexFrame },
                        isMorphingProvider = { !morphFrame.isSettled },
                        shadowProgressProvider = { morphFrame.openProgress },
                        layerBlock = {
                            val m = morphFrame
                            val f = flexFrame
                            val p = layoutHolder.placement
                            val restW = size.width.coerceAtLeast(1f)
                            val restH = size.height.coerceAtLeast(1f)
                            val morphSx = (m.widthPx / restW).coerceAtLeast(0.05f)
                            val morphSy = (m.heightPx / restH).coerceAtLeast(0.05f)
                            val flexWeight = m.contentProgress.coerceIn(0f, 1f)
                            val flexSx = (1f + (f.scaleX - 1f) * flexWeight).coerceAtLeast(0.82f)
                            val flexSy = (1f + (f.scaleY - 1f) * flexWeight).coerceAtLeast(0.82f)
                            val restCx = p.leftPx + restW * 0.5f
                            val restCy = p.topPx + restH * 0.5f
                            val liveCx = m.leftPx + m.widthPx * 0.5f
                            val liveCy = m.topPx + m.heightPx * 0.5f
                            val flexPivotShiftY = (if (p.opensAbove) 0.5f else -0.5f) * m.heightPx * (1f - flexSy)

                            transformOrigin = TransformOrigin(0.5f, 0.5f)
                            scaleX = morphSx * flexSx
                            scaleY = morphSy * flexSy
                            translationX = (liveCx - restCx) + f.translationXPx * flexSx * flexWeight
                            translationY = (liveCy - restCy) + flexPivotShiftY + f.translationYPx * flexSy * flexWeight
                            alpha = m.panelAlpha
                            clip = false
                        },
                        backdrop = backdrop,
                        isDarkSurface = isDarkSurface,
                        ambientPalette = ambientPalette,
                    ),
                content = {
                    CompositionLocalProvider(
                        LocalLiquidMenuTargetRegistry provides targetRegistry,
                    ) {
                        // G2 ContinuousRoundedRectangle clip (0.25dp quantized cache)
                        // wrapping the inner portal-zoomed & transiently blurred menu content.
                        Box(
                            modifier = Modifier.graphicsLayer {
                                shape = innerClipShapeHolder.get(computeLocalCornerRadiusDp(morphFrame))
                                clip = true
                            },
                        ) {
                            Box(
                                modifier = Modifier
                                    .graphicsLayer {
                                        val m = morphFrame
                                        val zoom = m.contentZoom
                                        transformOrigin = TransformOrigin(0.5f, 0.5f)
                                        scaleX = zoom
                                        scaleY = zoom
                                        alpha = m.contentAlpha
                                        val blurPx = (m.contentBlurDp * densityPx).coerceAtMost(9f)
                                        renderEffect = if (m.contentBlurDp >= 1.35f && blurPx >= 3f) {
                                            internalContentBlurPool.getOrNullForRadiusPx(radiusPx = blurPx)
                                        } else {
                                            null
                                        }
                                    }
                                    .onPlaced { coords ->
                                        if (coords.isAttached) {
                                            targetRegistry.setContainerCoordinates(coords)
                                        }
                                    },
                            ) {
                                LiquidMenuSlidingLensOverlay(
                                    hoveredTargetId = activeSession.hoveredTargetId,
                                    registry = targetRegistry,
                                    isDarkSurface = isDarkSurface,
                                    backdrop = backdrop,
                                    pillState = pillState,
                                    isDragging = activeSession.isDragging,
                                    dragPositionInRootProvider = { activeSession.dragPositionInRoot },
                                    canSampleBackdropProvider = {
                                        morphFrame.contentProgress >= LiquidMenuDragSession.SCRUB_READY_PROGRESS
                                    },
                                    onHoveredTargetChanged = onHoveredTargetChanged,
                                    modifier = Modifier.matchParentSize(),
                                )
                                val hostScope = LiquidMenuHostScope(
                                    placement = layoutHolder.placement,
                                    hoveredTargetId = activeSession.hoveredTargetId,
                                    isDarkSurface = isDarkSurface,
                                    targetRegistry = targetRegistry,
                                )
                                panelContent(hostScope)
                            }
                        }
                    }
                },
            ) { innerMeasurables, shellConstraints ->
                val viewportW = shellConstraints.maxWidth.coerceAtLeast(1)
                val viewportH = shellConstraints.maxHeight.coerceAtLeast(1)

                val horizontalMarginPx = (activeAnchor.horizontalMarginDp * densityPx).roundToInt()
                val verticalMarginPx = (activeAnchor.verticalEdgeInsetDp * densityPx).roundToInt()
                val currentHostOrigin = hostOriginInRoot
                val adjustedTopInsetPx = (topInsetPx - currentHostOrigin.y).coerceAtLeast(0f)
                val maxPanelW = (viewportW - 2 * horizontalMarginPx).coerceAtLeast(1)
                val targetPanelW = (activeAnchor.preferredWidthDp * densityPx).roundToInt().coerceIn(1, maxPanelW)
                val maxPanelH = (viewportH - adjustedTopInsetPx.roundToInt() - bottomInsetPx.roundToInt() - 2 * verticalMarginPx)
                    .coerceAtLeast(1)

                // Always measure inner content and shell at stable resting (restW, restH) so
                // drawBackdrop never resizes its offscreen RenderNode/VkImage during 120Hz morph.
                val innerPlaceable = innerMeasurables[0].measure(
                    Constraints(
                        minWidth = targetPanelW,
                        maxWidth = targetPanelW,
                        minHeight = 0,
                        maxHeight = maxPanelH,
                    ),
                )

                val geometryRefreshed = layoutHolder.needsPlacementRefresh(
                    viewportW = viewportW,
                    viewportH = viewportH,
                    hostOrigin = currentHostOrigin,
                    innerW = innerPlaceable.width,
                    innerH = innerPlaceable.height,
                    anchor = activeAnchor,
                    topInsetPx = topInsetPx,
                    bottomInsetPx = bottomInsetPx,
                )
                if (geometryRefreshed) {
                    val placement = LiquidMenuPlacementMath.computePlacementInHost(
                        hostWidthPx = viewportW.toFloat(),
                        hostHeightPx = viewportH.toFloat(),
                        hostOriginInRoot = currentHostOrigin,
                        panelHeightPx = innerPlaceable.height.toFloat(),
                        anchor = activeAnchor,
                        density = densityPx,
                        windowTopInsetPx = topInsetPx,
                        windowBottomInsetPx = bottomInsetPx,
                        panelWidthPxOverride = innerPlaceable.width.toFloat(),
                    )
                    val anchorInHost = activeAnchor.anchorBoundsInRoot?.translate(
                        -currentHostOrigin.x,
                        -currentHostOrigin.y,
                    )

                    layoutHolder.recordPlacement(
                        viewportW = viewportW,
                        viewportH = viewportH,
                        hostOrigin = currentHostOrigin,
                        innerW = innerPlaceable.width,
                        innerH = innerPlaceable.height,
                        anchor = activeAnchor,
                        topInsetPx = topInsetPx,
                        bottomInsetPx = bottomInsetPx,
                        placement = placement,
                        anchorBoundsInHost = anchorInHost,
                    )

                    morphEngine.updateGeometry(
                        targetBoundsInHost = placement.boundsInRoot,
                        anchorBoundsInHost = anchorInHost,
                        targetCornerRadiusDp = activeAnchor.cornerRadiusDp,
                        opensAbove = placement.opensAbove,
                        anchorOriginXFraction = placement.anchorOriginXFraction,
                        density = densityPx,
                    )

                    targetRegistry.updatePanelFrame(
                        originInRoot = currentHostOrigin + Offset(placement.leftPx, placement.topPx),
                        widthPx = placement.widthPx,
                        heightPx = placement.heightPx,
                        density = densityPx,
                    )
                }

                layout(innerPlaceable.width.coerceAtLeast(1), innerPlaceable.height.coerceAtLeast(1)) {
                    innerPlaceable.placeRelative(0, 0)
                }
            }
        },
    ) { measurables, constraints ->
        val viewportW = constraints.maxWidth.coerceAtLeast(1)
        val viewportH = constraints.maxHeight.coerceAtLeast(1)
        layoutHolder.hostWidthPx = viewportW.toFloat()
        layoutHolder.hostHeightPx = viewportH.toFloat()

        val scrimPlaceable = measurables[0].measure(
            Constraints.fixed(viewportW, viewportH),
        )
        val shellPlaceable = measurables[1].measure(
            Constraints(
                minWidth = 0,
                maxWidth = viewportW,
                minHeight = 0,
                maxHeight = viewportH,
            ),
        )

        layout(viewportW, viewportH) {
            val restingPlacement = layoutHolder.placement
            scrimPlaceable.placeRelative(0, 0)
            shellPlaceable.placeRelative(
                x = restingPlacement.leftPx.roundToInt(),
                y = restingPlacement.topPx.roundToInt(),
            )
        }
    }
}

private class HostLayoutHolder(
    var hostWidthPx: Float,
    var hostHeightPx: Float,
    var placement: LiquidMenuPlacement,
    var anchorBoundsInHost: Rect?,
    var liveLeftPx: Float,
    var liveTopPx: Float,
) {
    private var lastViewportW: Int = -1
    private var lastViewportH: Int = -1
    private var lastHostOrigin: Offset = Offset.Unspecified
    private var lastInnerW: Int = -1
    private var lastInnerH: Int = -1
    private var lastAnchor: LiquidMenuAnchor? = null
    private var lastTopInsetPx: Float = Float.NaN
    private var lastBottomInsetPx: Float = Float.NaN

    fun invalidatePlacementCache() {
        lastViewportW = -1
        lastViewportH = -1
        lastHostOrigin = Offset.Unspecified
        lastInnerW = -1
        lastInnerH = -1
        lastAnchor = null
        lastTopInsetPx = Float.NaN
        lastBottomInsetPx = Float.NaN
    }

    fun needsPlacementRefresh(
        viewportW: Int,
        viewportH: Int,
        hostOrigin: Offset,
        innerW: Int,
        innerH: Int,
        anchor: LiquidMenuAnchor,
        topInsetPx: Float,
        bottomInsetPx: Float,
    ): Boolean =
        viewportW != lastViewportW ||
            viewportH != lastViewportH ||
            hostOrigin != lastHostOrigin ||
            innerW != lastInnerW ||
            innerH != lastInnerH ||
            anchor != lastAnchor ||
            topInsetPx != lastTopInsetPx ||
            bottomInsetPx != lastBottomInsetPx

    fun recordPlacement(
        viewportW: Int,
        viewportH: Int,
        hostOrigin: Offset,
        innerW: Int,
        innerH: Int,
        anchor: LiquidMenuAnchor,
        topInsetPx: Float,
        bottomInsetPx: Float,
        placement: LiquidMenuPlacement,
        anchorBoundsInHost: Rect?,
    ) {
        lastViewportW = viewportW
        lastViewportH = viewportH
        lastHostOrigin = hostOrigin
        lastInnerW = innerW
        lastInnerH = innerH
        lastAnchor = anchor
        lastTopInsetPx = topInsetPx
        lastBottomInsetPx = bottomInsetPx
        this.placement = placement
        this.anchorBoundsInHost = anchorBoundsInHost
    }
}
