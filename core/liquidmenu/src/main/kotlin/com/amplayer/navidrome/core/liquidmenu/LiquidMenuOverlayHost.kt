package com.amplayer.navidrome.core.liquidmenu

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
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

private val ReusableShellContentClipPath: ThreadLocal<Path> = object : ThreadLocal<Path>() {
    override fun initialValue(): Path = Path()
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
 * - **True physical-bounds droplet morph**: measures and places the glass shell directly at live
 *   physical `(liveLeftPx, liveTopPx, liveWidthPx, liveHeightPx)` with `ContinuousRoundedRectangle`
 *   corners so backdrop refraction and edge curvature stay razor-sharp on every frame, while only
 *   the inner menu content scales & clears transient blur inside the clipped shell.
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
    val internalContentBlurPool = rememberQuantizedBlurEffectPool(stepPx = 1.5f)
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

    // Single 120Hz frame loop keyed ONLY on isMounted so toggling drag never restarts the clock.
    // Parks with zero frame callbacks via snapshotFlow whenever morph & flex are both settled.
    LaunchedEffect(isMounted) {
        if (!isMounted) return@LaunchedEffect

        while (isMounted) {
            snapshotFlow {
                wakeCounter
                val needsMorph = currentVisible != morphEngine.targetExpanded || !morphEngine.isSettled
                val needsFlex = !flexEngine.isSettled || activeSession.isDragging
                val needsCloseUnmount = !currentVisible && isMounted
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

                val currentScale = timeScale
                val currentPlacement = layoutHolder.placement
                val nextMorph = morphEngine.step(dtSeconds, currentScale)
                layoutHolder.liveLeftPx = nextMorph.leftPx
                layoutHolder.liveTopPx = nextMorph.topPx
                morphFrame = nextMorph

                activeSession.updateMountedAnchor(
                    anchorId = activeAnchor.anchorId,
                    anchorBoundsInRoot = activeAnchor.anchorBoundsInRoot,
                    hidden = activeAnchor.hideTriggerSource && nextMorph.isTriggerHidden,
                )

                val readyForScrub = currentVisible &&
                    nextMorph.contentProgress >= LiquidMenuDragSession.SCRUB_READY_PROGRESS
                activeSession.updateMenuReadyForScrub(readyForScrub)

                val dragOrigin = activeSession.dragOriginInRoot
                val dragPos = activeSession.dragPositionInRoot
                if (activeSession.isDragging && readyForScrub && dragOrigin != null && dragPos != null) {
                    flexEngine.updateDrag(
                        dragOriginInRoot = dragOrigin,
                        dragPositionInRoot = dragPos,
                        panelBoundsInRoot = targetRegistry.panelBoundsInRoot,
                        opensAbove = currentPlacement.opensAbove,
                        density = densityPx,
                        dtSeconds = dtSeconds,
                    )
                } else if (flexEngine.isDragging) {
                    flexEngine.release()
                }

                val nextFlex = flexEngine.step(dtSeconds, currentScale)
                flexFrame = nextFlex

                if (!currentVisible && nextMorph.isVisuallyCollapsed) {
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
                    isMounted = false
                    currentOnCollapseFinished?.invoke()
                    break
                }

                if (nextMorph.isSettled &&
                    nextFlex.isSettled &&
                    !activeSession.isDragging &&
                    currentVisible == morphEngine.targetExpanded
                ) {
                    break
                }
            }
        }
    }

    if (!isMounted) return

    val dismissInteraction = remember { MutableInteractionSource() }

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
            // Child 0: 100% transparent click-outside dismiss surface (zero blur, zero scrim dim)
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .then(
                        if (scrimTestTag != null) {
                            Modifier.semantics { testTag = scrimTestTag }
                        } else {
                            Modifier
                        },
                    )
                    .clickable(
                        interactionSource = dismissInteraction,
                        indication = null,
                        onClick = {
                            if (currentVisible) {
                                activeSession.dismissActiveMenu(
                                    anchorId = activeAnchor.anchorId,
                                    anchorBoundsInRoot = activeAnchor.anchorBoundsInRoot,
                                    invokeCallback = false,
                                )
                                currentOnDismiss()
                            }
                        },
                    ),
            )

            // Child 1: Physical-bounds Liquid Glass shell (unclipped outer flex & shadow layer,
            // physical live width/height glass backdrop, draw-phase squircle clip around scaled content).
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
                            hostOriginInRoot + Offset(layoutHolder.liveLeftPx, layoutHolder.liveTopPx)
                        },
                        enabled = visible && activeSession.isMenuReadyForScrub,
                        isVisible = visible,
                        anchorBoundsInRootProvider = {
                            activeSession.resolveDismissZoneBoundsInRoot(
                                fallbackAnchorBounds = activeAnchor.anchorBoundsInRoot,
                                anchorId = activeAnchor.anchorId,
                            )
                        },
                        onDismissAtAnchor = {
                            if (currentVisible) {
                                activeSession.dismissActiveMenu(
                                    anchorId = activeAnchor.anchorId,
                                    anchorBoundsInRoot = activeAnchor.anchorBoundsInRoot,
                                    invokeCallback = false,
                                )
                                currentOnDismiss()
                            }
                        },
                    )
                    .graphicsLayer {
                        // Dedicated P1 rubberband flex layer with strictly centered pivotX = 0.5f
                        // and unclipped overshoot space for outer shadow and elastic stretch.
                        val m = morphFrame
                        val f = flexFrame
                        val p = layoutHolder.placement
                        val flexWeight = m.contentProgress.coerceIn(0f, 1f)

                        transformOrigin = TransformOrigin(
                            pivotFractionX = 0.5f,
                            pivotFractionY = if (p.opensAbove) 1f else 0f,
                        )
                        val sx = (1f + (f.scaleX - 1f) * flexWeight).coerceAtLeast(0.82f)
                        val sy = (1f + (f.scaleY - 1f) * flexWeight).coerceAtLeast(0.82f)
                        scaleX = sx
                        scaleY = sy
                        translationX = f.translationXPx * sx * flexWeight
                        translationY = f.translationYPx * sy * flexWeight
                        alpha = m.panelAlpha
                        clip = false
                    }
                    .liquidMenuGlassPanel(
                        cornerRadiusDpProvider = { morphFrame.cornerRadiusDp },
                        opticsWeightProvider = { morphFrame.opticsWeight },
                        edgeLensBoostProvider = { morphFrame.edgeLensBoost },
                        flexFrameProvider = { flexFrame },
                        isMorphingProvider = { !morphFrame.isSettled },
                        shadowProgressProvider = { morphFrame.openProgress },
                        backdrop = backdrop,
                        isDarkSurface = isDarkSurface,
                        ambientPalette = ambientPalette,
                    )
                    .drawWithContent {
                        // Clip inner content cleanly to the live physical ContinuousRoundedRectangle
                        // without clipping the exterior drop shadow drawn by liquidMenuGlassPanel.
                        val radiusDp = morphFrame.cornerRadiusDp.let {
                            if (it.isFinite()) it.coerceAtLeast(1f) else LiquidMenuAnchor.DEFAULT_CORNER_RADIUS_DP
                        }
                        val outline = ContinuousRoundedRectangle(radiusDp.dp)
                            .createOutline(size, layoutDirection, this)
                        when (outline) {
                            is Outline.Rectangle -> {
                                clipRect(
                                    left = outline.rect.left,
                                    top = outline.rect.top,
                                    right = outline.rect.right,
                                    bottom = outline.rect.bottom,
                                ) {
                                    this@drawWithContent.drawContent()
                                }
                            }

                            else -> {
                                val path = (ReusableShellContentClipPath.get() ?: Path()).apply {
                                    rewind()
                                    addOutline(outline)
                                }
                                clipPath(path) {
                                    this@drawWithContent.drawContent()
                                }
                            }
                        }
                    },
                content = {
                    CompositionLocalProvider(
                        LocalLiquidMenuTargetRegistry provides targetRegistry,
                    ) {
                        // Inner menu content measured at resting (restW, restH) and scaled/blurred
                        // exclusively inside the clipped live physical glass shell.
                        Box(
                            modifier = Modifier.graphicsLayer {
                                val m = morphFrame
                                val restW = size.width.coerceAtLeast(1f)
                                val restH = size.height.coerceAtLeast(1f)
                                val liveW = m.widthPx.coerceAtLeast(1f)
                                val liveH = m.heightPx.coerceAtLeast(1f)
                                val zoom = m.contentZoom

                                transformOrigin = TransformOrigin(0f, 0f)
                                scaleX = (liveW / restW) * zoom
                                scaleY = (liveH / restH) * zoom
                                translationX = liveW * 0.5f * (1f - zoom)
                                translationY = liveH * 0.5f * (1f - zoom)
                                alpha = m.contentAlpha
                                val blurPx = m.contentBlurDp * densityPx
                                renderEffect = if (blurPx >= 0.75f) {
                                    internalContentBlurPool.getOrNullForRadiusPx(radiusPx = blurPx)
                                } else {
                                    null
                                }
                            },
                        ) {
                            Box(
                                modifier = Modifier.onPlaced { coords ->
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

                // Always measure inner content at its stable resting (restW, restH).
                val innerPlaceable = innerMeasurables[0].measure(
                    Constraints(
                        minWidth = targetPanelW,
                        maxWidth = targetPanelW,
                        minHeight = 0,
                        maxHeight = maxPanelH,
                    ),
                )

                // Recompute placement, morph target geometry, and target registry frame only when
                // resting inputs actually change — never on every 120Hz morph resize tick.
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

                // Observe morphFrame state so the shell resizes physically at 120Hz during morph
                // and settles to zero re-measures while open.
                val observedFrame = morphFrame
                val liveFrame = if (geometryRefreshed) morphEngine.currentFrame() else observedFrame

                layoutHolder.liveLeftPx = liveFrame.leftPx
                layoutHolder.liveTopPx = liveFrame.topPx

                val liveW = liveFrame.widthPx.roundToInt().coerceIn(1, viewportW)
                val liveH = liveFrame.heightPx.roundToInt().coerceIn(1, viewportH)

                layout(liveW, liveH) {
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
            // Read morphFrame strictly inside placement so outer host never re-measures scrim
            // or children at 120Hz while the droplet translates across the viewport.
            val liveFrame = morphFrame
            scrimPlaceable.placeRelative(0, 0)
            shellPlaceable.placeRelative(
                x = liveFrame.leftPx.roundToInt(),
                y = liveFrame.topPx.roundToInt(),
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
