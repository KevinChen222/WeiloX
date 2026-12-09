package com.amplayer.navidrome.ui.player

import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.designsystem.components.AmGaussianShadowPainter
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.Text
import com.amplayer.navidrome.core.jelly.JellyBloomConfig
import com.amplayer.navidrome.core.jelly.JellyBloomOverlayTransition
import com.amplayer.navidrome.core.jelly.JellyOverlayTransition
import com.amplayer.navidrome.core.jelly.JellyOverlayTransitionContext
import com.amplayer.navidrome.core.jelly.JellyOverlayTransitionFrame
import com.amplayer.navidrome.core.jelly.JellySpringProfile
import com.amplayer.navidrome.core.jelly.JellyTransitionPhase
import com.amplayer.navidrome.core.jelly.LocalJellyTimeScale
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdropEffects
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdropHighlight
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.isLiquidGlassLensSupportedShape
import com.amplayer.navidrome.core.liquidglass.optics.liquidBackdropSurface
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassTier
import com.amplayer.navidrome.core.liquidglass.tuning.LocalLiquidGlassTuning
import com.kyant.capsule.ContinuousRoundedRectangle

private val NowPlayingOverlayCardCornerRadius = 28.dp
private val NowPlayingOverlayCardShape = ContinuousRoundedRectangle(NowPlayingOverlayCardCornerRadius)
private val NowPlayingOverlayLiveFill = Color(0xFF16161C).copy(alpha = 0.68f)
private val NowPlayingOverlayFallbackFill = Color(0xFF16161C).copy(alpha = 0.92f)
private val NowPlayingOverlayFallbackBorderTop = Color.White.copy(alpha = 0.24f)
private val NowPlayingOverlayFallbackBorderBottom = Color.White.copy(alpha = 0.08f)

@Immutable
internal data class NowPlayingOverlayAnchorPivot(
    val pivotX: Float,
    val pivotY: Float,
    val flipUpward: Boolean,
)

/**
 * Pure geometry and transition configuration for in-window Now Playing overlays (Toolbox, Audio
 * Quality / Signal Path, Hi-Fi DSP, and Lyrics Share Card).
 *
 * Couples `:core:jelly`'s [JellyOverlayTransition] directly to root-space trigger anchors so every
 * overlay blooms out of its triggering button/badge and retracts back along the exact reverse path
 * with zero cross-Window flicker or per-frame recompositions.
 */
@Immutable
internal object NowPlayingGlassOverlayMath {
    const val OVERLAY_UNMOUNT_EPSILON: Float = 0.002f
    const val MAX_SCRIM_ALPHA: Float = 0.44f
    const val SHARE_SCRIM_ALPHA: Float = 0.56f

    val CardOpenProfile: JellySpringProfile = JellySpringProfile(
        dampingRatio = 0.84f,
        stiffness = 290f,
        visibilityThreshold = 0.0008f,
    )

    val CardCloseProfile: JellySpringProfile = JellySpringProfile(
        dampingRatio = 1.0f,
        stiffness = 420f,
        visibilityThreshold = 0.001f,
    )

    val ShareOpenProfile: JellySpringProfile = JellySpringProfile(
        dampingRatio = 0.90f,
        stiffness = 280f,
        visibilityThreshold = 0.0008f,
    )

    val ShareCloseProfile: JellySpringProfile = JellySpringProfile(
        dampingRatio = 1.0f,
        stiffness = 380f,
        visibilityThreshold = 0.001f,
    )

    val DefaultCardTransition: JellyOverlayTransition = JellyBloomOverlayTransition(
        config = JellyBloomConfig(
            openProfile = CardOpenProfile,
            closeProfile = CardCloseProfile,
            initialScaleX = 0.72f,
            initialScaleY = 0.64f,
            overshootStretchX = 0.14f,
            overshootStretchY = 0.18f,
            anchorPullDp = 28f,
            contentRevealStart = 0.10f,
            contentRevealEnd = 0.60f,
            glassOpticsRampEnd = 0.46f,
            reducedMotionScale = 0.22f,
        ),
    )

    val FullScreenShareTransition: JellyOverlayTransition = JellyBloomOverlayTransition(
        config = JellyBloomConfig(
            openProfile = ShareOpenProfile,
            closeProfile = ShareCloseProfile,
            initialScaleX = 0.94f,
            initialScaleY = 0.92f,
            overshootStretchX = 0.0f,
            overshootStretchY = 0.0f,
            anchorPullDp = 36f,
            contentRevealStart = 0.0f,
            contentRevealEnd = 0.40f,
            glassOpticsRampEnd = 0.45f,
            reducedMotionScale = 0.20f,
        ),
    )

    fun shouldStayMounted(visible: Boolean, progress: Float): Boolean {
        val safeProgress = if (progress.isFinite()) progress else 0f
        return visible || safeProgress > OVERLAY_UNMOUNT_EPSILON
    }

    fun shouldDeferOpeningFrame(visible: Boolean, currentProgress: Float): Boolean =
        visible && currentProgress.isFinite() && currentProgress <= OVERLAY_UNMOUNT_EPSILON

    fun shouldSampleGlassBackdrop(glassOpticsWeight: Float): Boolean =
        glassOpticsWeight.isFinite() && glassOpticsWeight > 0.01f

    fun shouldUseOpticalHighlight(isAnimating: Boolean, glassOpticsWeight: Float): Boolean =
        !isAnimating && shouldSampleGlassBackdrop(glassOpticsWeight)

    fun shouldIncludeSignalPathDetails(
        isExpanded: Boolean,
        showQualityDialog: Boolean,
        isQualityOverlayMounted: Boolean,
        isHostStarted: Boolean,
    ): Boolean = isExpanded && (showQualityDialog || isQualityOverlayMounted) && isHostStarted

    fun shouldKeepMenuBackdropActive(
        isContextMenuActive: Boolean,
        showGoToSheet: Boolean,
        showQualityDialog: Boolean,
        isQualityOverlayMounted: Boolean,
        showExtrasSheet: Boolean,
        isExtrasOverlayMounted: Boolean,
        showHifiDspSheet: Boolean,
        isHifiDspOverlayMounted: Boolean,
    ): Boolean = isContextMenuActive ||
        showGoToSheet ||
        showQualityDialog ||
        isQualityOverlayMounted ||
        showExtrasSheet ||
        isExtrasOverlayMounted ||
        showHifiDspSheet ||
        isHifiDspOverlayMounted

    fun shouldFreezeAnchoredOverlayBackdrop(
        isContextMenuActive: Boolean,
        showGoToSheet: Boolean,
        isAnchoredOverlayMounted: Boolean,
    ): Boolean = isAnchoredOverlayMounted && !isContextMenuActive && !showGoToSheet

    fun shouldDismissOnScrimRelease(
        isVisible: Boolean,
        exceededTouchSlop: Boolean,
        childConsumedGesture: Boolean,
    ): Boolean = isVisible && !exceededTouchSlop && !childConsumedGesture

    fun computeScrimAlpha(
        backdropBlurFraction: Float,
        maxScrimAlpha: Float = MAX_SCRIM_ALPHA,
    ): Float {
        val safeFraction = if (backdropBlurFraction.isFinite()) backdropBlurFraction.coerceIn(0f, 1f) else 0f
        val safeMax = if (maxScrimAlpha.isFinite()) maxScrimAlpha.coerceIn(0f, 1f) else MAX_SCRIM_ALPHA
        return (safeFraction * safeMax).coerceIn(0f, 1f)
    }

    fun computeAnchorPivot(
        anchorBoundsInRoot: Rect?,
        cardBoundsInRoot: Rect?,
        fallbackPivotX: Float = 0.5f,
        fallbackPivotY: Float = 1.0f,
    ): NowPlayingOverlayAnchorPivot {
        val safeFallbackX = if (fallbackPivotX.isFinite()) fallbackPivotX.coerceIn(0f, 1f) else 0.5f
        val safeFallbackY = if (fallbackPivotY.isFinite()) fallbackPivotY.coerceIn(0f, 1f) else 1.0f
        if (anchorBoundsInRoot == null ||
            anchorBoundsInRoot.isEmpty ||
            cardBoundsInRoot == null ||
            cardBoundsInRoot.width <= 1f ||
            cardBoundsInRoot.height <= 1f
        ) {
            return NowPlayingOverlayAnchorPivot(
                pivotX = safeFallbackX,
                pivotY = safeFallbackY,
                flipUpward = safeFallbackY >= 0.5f,
            )
        }
        val rawX = (anchorBoundsInRoot.center.x - cardBoundsInRoot.left) / cardBoundsInRoot.width
        val rawY = (anchorBoundsInRoot.center.y - cardBoundsInRoot.top) / cardBoundsInRoot.height
        val clampedX = if (rawX.isFinite()) rawX.coerceIn(0.12f, 0.88f) else safeFallbackX
        val clampedY = if (rawY.isFinite()) rawY.coerceIn(0.08f, 1.0f) else safeFallbackY
        return NowPlayingOverlayAnchorPivot(
            pivotX = clampedX,
            pivotY = clampedY,
            flipUpward = anchorBoundsInRoot.center.y >= cardBoundsInRoot.center.y,
        )
    }
}

/**
 * In-window anchored/bottom-sheet Liquid Glass overlay host driven by `:core:jelly`'s
 * [JellyOverlayTransition] and `:core:liquidglass`'s live [Modifier.liquidBackdropSurface].
 *
 * All per-frame progress reads stay strictly inside draw/graphicsLayer phases (`drawBehind`,
 * `layerBlock`, `effects`, `highlight`, `shadow`, `graphicsLayer`) so 120Hz open/close springs
 * incur zero per-frame recompositions and zero `VkImage` layout resizes.
 */
@Composable
internal fun NowPlayingAnchoredGlassOverlay(
    visible: Boolean,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    anchorBoundsInRoot: Rect? = null,
    backdrop: LiquidBackdrop? = LocalLiquidBackdrop.current,
    alignment: Alignment = Alignment.BottomCenter,
    cardMaxWidth: Dp = 440.dp,
    transition: JellyOverlayTransition = NowPlayingGlassOverlayMath.DefaultCardTransition,
    interceptBack: Boolean = true,
    dismissOnCardTap: Boolean = false,
    onMountedChanged: ((Boolean) -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val timeScale = LocalJellyTimeScale.current
    val glassTier = LocalLiquidGlassTier.current
    val tuning = LocalLiquidGlassTuning.current
    val surfaceOptics = tuning.optics.surfaceDefault

    val progress = remember { Animatable(0f) }
    var phase by remember { mutableStateOf(JellyTransitionPhase.OPENING) }
    var isAnimating by remember { mutableStateOf(false) }
    var cardBoundsInRoot by remember { mutableStateOf<Rect?>(null) }

    val latestVisible = rememberUpdatedState(visible)
    val latestOnDismiss = rememberUpdatedState(onDismiss)
    val latestOnMountedChanged = rememberUpdatedState(onMountedChanged)
    val latestAnchorBounds = rememberUpdatedState(anchorBoundsInRoot)
    val latestCardBounds = rememberUpdatedState(cardBoundsInRoot)

    val reducedMotion = remember(context) {
        runCatching {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            ) <= 0f
        }.getOrDefault(false)
    }

    LaunchedEffect(visible, timeScale, transition) {
        phase = if (visible) JellyTransitionPhase.OPENING else JellyTransitionPhase.CLOSING
        val target = if (visible) 1f else 0f
        val spec = if (visible) {
            transition.openAnimationSpec(timeScale = timeScale)
        } else {
            transition.closeAnimationSpec(timeScale = timeScale)
        }
        isAnimating = true
        try {
            if (NowPlayingGlassOverlayMath.shouldDeferOpeningFrame(visible, progress.value)) {
                // Allow Frame-0 composition, layout, and cold nowPlayingMenuBackdrop capture to
                // commit cleanly before starting the 120Hz opening spring clock.
                withFrameNanos { }
            }
            progress.animateTo(targetValue = target, animationSpec = spec)
        } finally {
            isAnimating = false
        }
    }

    val isMounted by remember {
        derivedStateOf {
            NowPlayingGlassOverlayMath.shouldStayMounted(
                visible = latestVisible.value,
                progress = progress.value,
            )
        }
    }

    LaunchedEffect(isMounted) {
        latestOnMountedChanged.value?.invoke(isMounted)
    }

    DisposableEffect(Unit) {
        onDispose {
            latestOnMountedChanged.value?.invoke(false)
        }
    }

    BackHandler(enabled = interceptBack && visible) {
        latestOnDismiss.value()
    }

    if (!isMounted) return

    val lensShapeSupported = remember { isLiquidGlassLensSupportedShape(NowPlayingOverlayCardShape) }
    val shadowPainter = remember { AmGaussianShadowPainter() }
    val fallbackBorderBrush = remember {
        Brush.verticalGradient(
            colors = listOf(
                NowPlayingOverlayFallbackBorderTop,
                NowPlayingOverlayFallbackBorderBottom,
            ),
        )
    }
    val overlayNestedScrollBarrier = remember {
        object : NestedScrollConnection {
            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource,
            ): Offset = available

            override suspend fun onPostFling(
                consumed: Velocity,
                available: Velocity,
            ): Velocity = available
        }
    }

    val evaluateFrame: () -> JellyOverlayTransitionFrame = {
        val anchor = latestAnchorBounds.value
        val pivot = NowPlayingGlassOverlayMath.computeAnchorPivot(
            anchorBoundsInRoot = anchor,
            cardBoundsInRoot = latestCardBounds.value,
        )
        transition.computeFrame(
            JellyOverlayTransitionContext(
                rawProgress = progress.value,
                phase = phase,
                isAnchored = anchor != null && !anchor.isEmpty,
                flipUpward = pivot.flipUpward,
                defaultPivotX = pivot.pivotX,
                defaultPivotY = pivot.pivotY,
                densityPxPerDp = density.density,
                reducedMotion = reducedMotion,
            ),
        )
    }

    val cardLayerBlock: GraphicsLayerScope.() -> Unit = {
        val frame = evaluateFrame()
        scaleX = frame.scaleX
        scaleY = frame.scaleY
        translationX = frame.translationXPx
        translationY = frame.translationYPx
        alpha = frame.alpha
        transformOrigin = TransformOrigin(frame.pivotX, frame.pivotY)
    }

    val closeLabel = stringResource(R.string.signal_overlay_close)

    Box(
        modifier = modifier
            .fillMaxSize()
            .nestedScroll(overlayNestedScrollBarrier)
            .drawBehind {
                val frame = evaluateFrame()
                val scrimAlpha = NowPlayingGlassOverlayMath.computeScrimAlpha(frame.backdropBlurFraction)
                if (scrimAlpha > 0.001f) {
                    drawRect(Color.Black.copy(alpha = scrimAlpha))
                }
            }
            .semantics {
                if (visible) {
                    onClick(label = closeLabel) {
                        if (latestVisible.value) {
                            latestOnDismiss.value()
                            true
                        } else {
                            false
                        }
                    }
                }
            }
            .pointerInput(Unit) {
                // Full-screen pointer barrier: consumes all unconsumed drags/moves in Main pass
                // so vertical swipes while Signal Path / overlay is open never leak up to
                // UnifiedMiniPlayerHost's collapse gesture, while clean taps dismiss the overlay.
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (!latestVisible.value) return@awaitEachGesture
                    val downPos = down.position
                    val slop = viewConfiguration.touchSlop
                    var exceededSlop = false
                    var childConsumed = down.isConsumed
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Main)
                        val primary = event.changes.firstOrNull { it.id == down.id }
                        if (primary != null) {
                            if (primary.isConsumed) {
                                childConsumed = true
                            }
                            if ((primary.position - downPos).getDistance() > slop) {
                                exceededSlop = true
                            }
                        }
                        event.changes.forEach { change ->
                            if (!change.isConsumed) {
                                change.consume()
                            }
                        }
                        val allReleased = event.changes.none { it.pressed }
                        if (primary == null || !primary.pressed) {
                            if (allReleased) {
                                if (NowPlayingGlassOverlayMath.shouldDismissOnScrimRelease(
                                        isVisible = latestVisible.value,
                                        exceededTouchSlop = exceededSlop,
                                        childConsumedGesture = childConsumed,
                                    )
                                ) {
                                    latestOnDismiss.value()
                                }
                                break
                            }
                        }
                    }
                }
            },
    ) {
        // Untransformed layout wrapper records steady-state root bounds for accurate anchor pivots
        // without feedback from the card's animated scale/translation graphicsLayer, and renders
        // the single-pass analytical AGSL Gaussian drop shadow (zero offscreen 90px Shadow FBO).
        Box(
            modifier = Modifier
                .align(alignment)
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 14.dp)
                .widthIn(max = cardMaxWidth)
                .fillMaxWidth()
                .onGloballyPositioned { coords ->
                    if (coords.isAttached && coords.size.width > 0 && coords.size.height > 0) {
                        cardBoundsInRoot = coords.boundsInRoot()
                    }
                }
                .drawBehind {
                    val frame = evaluateFrame()
                    if (frame.alpha <= 0.002f) return@drawBehind
                    val pivotPxX = size.width * frame.pivotX
                    val pivotPxY = size.height * frame.pivotY
                    val scaledW = size.width * frame.scaleX
                    val scaledH = size.height * frame.scaleY
                    val left = pivotPxX - pivotPxX * frame.scaleX + frame.translationXPx
                    val top = pivotPxY - pivotPxY * frame.scaleY + frame.translationYPx
                    val cornerPx = NowPlayingOverlayCardCornerRadius.toPx() * minOf(frame.scaleX, frame.scaleY)
                    shadowPainter.draw(
                        drawScope = this,
                        rect = Rect(left, top, left + scaledW, top + scaledH),
                        cornerRadiusPx = cornerPx,
                        blurRadiusPx = 24.dp.toPx(),
                        offsetYPx = 8.dp.toPx(),
                        alpha = 0.42f * frame.alpha,
                    )
                },
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .blockPointersWhenOutgoing(isOutgoing = !visible)
                    .liquidBackdropSurface(
                        backdrop = backdrop,
                        shape = { NowPlayingOverlayCardShape },
                        glassTier = glassTier,
                        effects = { _ ->
                            val opticsWeight = evaluateFrame().glassOpticsWeight
                            if (!NowPlayingGlassOverlayMath.shouldSampleGlassBackdrop(opticsWeight)) {
                                LiquidBackdropEffects.Disabled
                            } else {
                                LiquidBackdropEffects(
                                    blurRadiusPx = surfaceOptics.blurRadius.toPx(),
                                    refractionHeightPx = surfaceOptics.refractionHeight.toPx() * opticsWeight,
                                    refractionAmountPx = surfaceOptics.refractionAmount.toPx() * opticsWeight,
                                    depthEffect = surfaceOptics.depthEffect,
                                    chromaticAberration = surfaceOptics.chromaticAberration,
                                    applyVibrancy = surfaceOptics.vibrancy,
                                )
                            }
                        },
                        canSampleBackdrop = {
                            NowPlayingGlassOverlayMath.shouldSampleGlassBackdrop(
                                evaluateFrame().glassOpticsWeight,
                            )
                        },
                        highlight = {
                            val opticsWeight = evaluateFrame().glassOpticsWeight
                            if (
                                lensShapeSupported &&
                                NowPlayingGlassOverlayMath.shouldUseOpticalHighlight(isAnimating, opticsWeight)
                            ) {
                                LiquidBackdropHighlight(
                                    width = tuning.optics.surfaceHighlightWidth,
                                    blurRadius = tuning.optics.surfaceHighlightBlur,
                                    alpha = tuning.optics.surfaceHighlightAlpha * opticsWeight,
                                    color = Color.White.copy(alpha = tuning.optics.surfaceHighlightColorAlpha),
                                    angle = 45f,
                                    falloff = tuning.optics.surfaceHighlightFalloff,
                                )
                            } else {
                                null
                            }
                        },
                        // Single-pass analytical AGSL shadow on the wrapper replaces the offscreen
                        // 90px Shadow RenderNode (~14 MB VRAM & ~13ms GPU/frame on QHD+ Vulkan).
                        shadow = null,
                        layerBlock = cardLayerBlock,
                        onDrawSurface = {
                            drawRect(color = NowPlayingOverlayLiveFill)
                        },
                        onDrawFront = {
                            val opticsWeight = evaluateFrame().glassOpticsWeight
                            if (isAnimating && opticsWeight > 0.01f) {
                                val r = NowPlayingOverlayCardCornerRadius.toPx()
                                drawRoundRect(
                                    color = Color.White.copy(alpha = 0.16f * opticsWeight),
                                    cornerRadius = CornerRadius(r, r),
                                    style = Stroke(width = 0.6.dp.toPx()),
                                )
                            }
                        },
                        fallback = {
                            this
                                .graphicsLayer(block = cardLayerBlock)
                                .clip(NowPlayingOverlayCardShape)
                                .background(color = NowPlayingOverlayFallbackFill, shape = NowPlayingOverlayCardShape)
                                .border(
                                    width = 0.6.dp,
                                    brush = fallbackBorderBrush,
                                    shape = NowPlayingOverlayCardShape,
                                )
                        },
                    )
                    .then(
                        if (!dismissOnCardTap) {
                            Modifier.pointerInput(Unit) {
                                // Non-dismissing sheets (Extras / DSP) absorb taps on empty card
                                // regions so tapping inside the sheet does not trigger scrim dismiss.
                                awaitEachGesture {
                                    val down = awaitFirstDown(requireUnconsumed = false)
                                    while (true) {
                                        val event = awaitPointerEvent(PointerEventPass.Main)
                                        val primary = event.changes.firstOrNull { it.id == down.id }
                                        if (primary != null && !primary.pressed && !primary.isConsumed) {
                                            primary.consume()
                                        }
                                        if (event.changes.none { it.pressed }) break
                                    }
                                }
                            }
                        } else {
                            Modifier
                        },
                    )
                    .padding(horizontal = 20.dp, vertical = 16.dp),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .graphicsLayer {
                            alpha = evaluateFrame().contentAlpha
                        },
                    content = content,
                )
            }
        }
    }
}

/**
 * Shared floating glass sheet header with a subtle top grabber pill, bold title, optional badge row,
 * and a compact translucent "Done" pill button.
 */
@Composable
internal fun NowPlayingGlassOverlayHeader(
    title: String,
    doneLabel: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    titleTestTag: String? = null,
    doneTestTag: String? = null,
    subtitleContent: (@Composable () -> Unit)? = null,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier.fillMaxWidth(),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .width(36.dp)
                    .height(4.dp)
                    .clip(AmShapes.Pill)
                    .background(Color.White.copy(alpha = 0.26f)),
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Top,
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = title,
                    style = AmTheme.typography.headline.copy(fontWeight = FontWeight.Bold),
                    color = Color.White,
                    modifier = if (titleTestTag != null) Modifier.testTag(titleTestTag) else Modifier,
                )
                subtitleContent?.invoke()
            }

            WeiloMochiButton(
                onClick = onDismiss,
                style = MochiButtonStyle.Tonal,
                onDarkGlass = true,
                minHeight = 32.dp,
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                modifier = if (doneTestTag != null) Modifier.testTag(doneTestTag) else Modifier,
            ) {
                Text(
                    text = doneLabel,
                    style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                    color = AmTheme.colors.brandPrimary,
                    maxLines = 1,
                )
            }
        }

        Spacer(modifier = Modifier.height(2.dp))
    }
}

/**
 * In-window animated overlay wrapper for full-screen sheets such as `LyricsShareCardSheet`,
 * replacing hard conditional mounting with a smooth `:core:jelly` [JellyOverlayTransition] bloom
 * and reverse retraction plus priority [BackHandler].
 */
@Composable
internal fun NowPlayingFullScreenAnimatedOverlay(
    visible: Boolean,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    transition: JellyOverlayTransition = NowPlayingGlassOverlayMath.FullScreenShareTransition,
    interceptBack: Boolean = true,
    onMountedChanged: ((Boolean) -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val timeScale = LocalJellyTimeScale.current

    val progress = remember { Animatable(0f) }
    var phase by remember { mutableStateOf(JellyTransitionPhase.OPENING) }

    val latestVisible = rememberUpdatedState(visible)
    val latestOnDismiss = rememberUpdatedState(onDismiss)
    val latestOnMountedChanged = rememberUpdatedState(onMountedChanged)

    val reducedMotion = remember(context) {
        runCatching {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            ) <= 0f
        }.getOrDefault(false)
    }

    LaunchedEffect(visible, timeScale, transition) {
        phase = if (visible) JellyTransitionPhase.OPENING else JellyTransitionPhase.CLOSING
        val target = if (visible) 1f else 0f
        val spec = if (visible) {
            transition.openAnimationSpec(timeScale = timeScale)
        } else {
            transition.closeAnimationSpec(timeScale = timeScale)
        }
        progress.animateTo(targetValue = target, animationSpec = spec)
    }

    val isMounted by remember {
        derivedStateOf {
            NowPlayingGlassOverlayMath.shouldStayMounted(
                visible = latestVisible.value,
                progress = progress.value,
            )
        }
    }

    LaunchedEffect(isMounted) {
        latestOnMountedChanged.value?.invoke(isMounted)
    }

    DisposableEffect(Unit) {
        onDispose {
            latestOnMountedChanged.value?.invoke(false)
        }
    }

    BackHandler(enabled = interceptBack && visible) {
        latestOnDismiss.value()
    }

    if (!isMounted) return

    val evaluateFrame: () -> JellyOverlayTransitionFrame = {
        transition.computeFrame(
            JellyOverlayTransitionContext(
                rawProgress = progress.value,
                phase = phase,
                isAnchored = false,
                flipUpward = true,
                defaultPivotX = 0.5f,
                defaultPivotY = 1.0f,
                densityPxPerDp = density.density,
                reducedMotion = reducedMotion,
            ),
        )
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .drawBehind {
                val frame = evaluateFrame()
                val scrimAlpha = NowPlayingGlassOverlayMath.computeScrimAlpha(
                    backdropBlurFraction = frame.backdropBlurFraction,
                    maxScrimAlpha = NowPlayingGlassOverlayMath.SHARE_SCRIM_ALPHA,
                )
                if (scrimAlpha > 0.001f) {
                    drawRect(Color.Black.copy(alpha = scrimAlpha))
                }
            },
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .blockPointersWhenOutgoing(isOutgoing = !visible)
                .graphicsLayer {
                    val frame = evaluateFrame()
                    scaleX = frame.scaleX
                    scaleY = frame.scaleY
                    translationY = frame.translationYPx
                    alpha = frame.alpha
                    transformOrigin = TransformOrigin(frame.pivotX, frame.pivotY)
                },
        ) {
            content()
        }
    }
}
