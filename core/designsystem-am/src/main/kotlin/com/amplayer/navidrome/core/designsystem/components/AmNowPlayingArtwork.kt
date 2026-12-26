package com.amplayer.navidrome.core.designsystem.components

import android.content.Context
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.compose.ui.zIndex
import coil3.Image as CoilImage
import coil3.compose.AsyncImage
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsGate
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.LocalNowPlayingLiveCoverPainterHolder
import com.amplayer.navidrome.core.designsystem.cover.NowPlayingLiveCoverPainterHolder
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.cover.cachedHeroPreview
import com.amplayer.navidrome.core.designsystem.cover.rememberLiveNowPlayingCoverPainter
import com.amplayer.navidrome.core.designsystem.cover.toCoilImageRequest
import com.amplayer.navidrome.core.designsystem.diagnostics.ArtworkDiagnosticsBridge
import com.amplayer.navidrome.core.designsystem.theme.AmMotionConfig
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.LocalAmMotionConfig
import com.amplayer.navidrome.core.designsystem.theme.cachedMochiRoundedRectangle
import com.amplayer.navidrome.core.designsystem.theme.toHardwareClipShape
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import ui.feice.mochi.anim.mochiReduceMotion

/**
 * Full-screen WeiloX Now Playing hero artwork:
 * - **Natural aspect ratio**: measures each cover's intrinsic dimensions and fits the rounded
 *   G2 frame, hairline border, and diffuse ambient shadow strictly to the original aspect ratio
 *   inside the available bounding box without stretching or forced cropping.
 * - **Playing**: expands to `scale = 1.0f` via a resonant spring (`ζ = 0.65, k = 150` by default,
 *   or live Motion Lab overrides) with a soft colored diffuse ambient shadow offset `+12dp` below.
 * - **Paused**: retracts gracefully to `scale = 0.78f` via a critically damped physics spring
 *   (velocity continuity from the play spring) while the ambient shadow softens and recedes.
 * - **Reduce motion**: snaps directly between `1.0f` and `0.78f` with no animation.
 * - **Track switch**: keeps the previous cover underneath until an incoming cached preview or
 *   decoded image is ready, then crossfades over `420ms` with a `0.95f -> 1.0f` scale bloom.
 */
@Composable
fun AmNowPlayingArtwork(
    coverRequest: SubsonicCoverRequest?,
    contentDescription: String?,
    isPlaying: Boolean,
    shadowColor: Color,
    modifier: Modifier = Modifier,
    shape: Shape = AmShapes.ArtworkHero,
    cornerRadius: Dp = 12.dp,
    expandProgress: () -> Float = { 1f },
    artworkFrameAlpha: (() -> Float)? = null,
    shadowStrengthProvider: () -> Float = { 1f },
    onArtworkFramePositioned: ((LayoutCoordinates) -> Unit)? = null,
    placeholderContent: (@Composable () -> Unit)? = null,
    loadPrimaryArtwork: Boolean = true,
) {
    val context = LocalContext.current
    val motion = LocalAmMotionConfig.current
    val placeholderColor = AmTheme.colors.artworkPlaceholder
    val breathScale = remember { Animatable(if (isPlaying) PLAYING_SCALE else PAUSED_SCALE) }
    val reduceMotion = mochiReduceMotion()

    LaunchedEffect(isPlaying, motion, reduceMotion) {
        if (reduceMotion) {
            breathScale.snapTo(if (isPlaying) PLAYING_SCALE else PAUSED_SCALE)
            return@LaunchedEffect
        }
        val usingCustomLabPlay = motion.artworkBreathPlayStiffness != AmMotionConfig.Default.artworkBreathPlayStiffness ||
            motion.artworkBreathPlayDamping != AmMotionConfig.Default.artworkBreathPlayDamping

        if (isPlaying) {
            val playSpec = if (usingCustomLabPlay) {
                motion.artworkBreathPlaySpring()
            } else {
                spring(
                    dampingRatio = MEILOX_PLAY_DAMPING,
                    stiffness = motion.effectiveStiffness(MEILOX_PLAY_STIFFNESS),
                    visibilityThreshold = 0.001f,
                )
            }
            breathScale.animateTo(targetValue = PLAYING_SCALE, animationSpec = playSpec)
        } else {
            breathScale.animateTo(
                targetValue = PAUSED_SCALE,
                animationSpec = motion.artworkBreathPauseSpring(),
            )
        }
    }

    // Two-slot retained ping-pong cover crossfade:
    // - The settled slot stays painted underneath at full opacity while the incoming slot loads.
    // - Once the incoming slot reports Success (instant when pre-warmed) or Error, it smoothly
    //   crossfades in over 420ms and becomes the new settled slot without tearing down its Painter.
    val currentPreview = remember(context, coverRequest) {
        coverRequest?.cachedHeroPreview(context)
    }
    val initialCachedAspect = remember(context) {
        currentPreview?.let { resolveNaturalArtworkAspectRatio(it.width, it.height) }
    }
    var activeSlot by remember { mutableIntStateOf(0) }
    var slot0Request by remember { mutableStateOf(coverRequest) }
    var slot1Request by remember { mutableStateOf<SubsonicCoverRequest?>(null) }
    var slot0AspectRatio by remember {
        mutableFloatStateOf(initialCachedAspect ?: 1f)
    }
    var slot1AspectRatio by remember { mutableFloatStateOf(1f) }
    var initialAspectResolved by remember { mutableStateOf(initialCachedAspect != null) }
    var hasSettledInitialAspect by remember { mutableStateOf(initialCachedAspect != null) }
    var transitioningToSlot by remember { mutableStateOf<Int?>(null) }
    var incomingReady by remember { mutableStateOf(false) }
    var transitionEpoch by remember { mutableIntStateOf(0) }
    val incomingProgress = remember { Animatable(1f) }
    val animatedAspectRatio = remember { Animatable(initialCachedAspect ?: 1f) }

    val activeRequest = if (activeSlot == 0) slot0Request else slot1Request
    LaunchedEffect(coverRequest) {
        if (coverRequest == activeRequest && transitioningToSlot == null) {
            return@LaunchedEffect
        }
        val targetSlot = 1 - activeSlot
        val currentSettled = if (activeSlot == 0) slot0Request else slot1Request
        val currentAspect = if (activeSlot == 0) slot0AspectRatio else slot1AspectRatio
        if (coverRequest == currentSettled && transitioningToSlot != null) {
            // Reversed back to the already-settled cover mid-transition: fade incoming back out smoothly
            val reverseMs = (COVER_CROSSFADE_DURATION_MS * incomingProgress.value.coerceIn(0f, 1f) /
                motion.slowMotionFactor.coerceIn(0.2f, 2f))
                .roundToInt()
                .coerceAtLeast(60)
            incomingProgress.animateTo(0f, tween(durationMillis = reverseMs, easing = FastOutSlowInEasing))
            transitioningToSlot = null
            incomingReady = false
            return@LaunchedEffect
        }
        if (currentSettled == null || coverRequest == null) {
            // Initial mount or clearing cover: switch immediately into the active slot
            val cachedAspect = if (coverRequest == null) {
                null
            } else {
                currentPreview?.let { resolveNaturalArtworkAspectRatio(it.width, it.height) }
                    ?: resolveCachedAspectRatio(context, coverRequest)
            }
            val nextAspect = cachedAspect ?: 1f
            if (activeSlot == 0) {
                slot0Request = coverRequest
                slot0AspectRatio = nextAspect
            } else {
                slot1Request = coverRequest
                slot1AspectRatio = nextAspect
            }
            initialAspectResolved = cachedAspect != null
            hasSettledInitialAspect = cachedAspect != null
            transitioningToSlot = null
            incomingReady = false
            incomingProgress.snapTo(1f)
            return@LaunchedEffect
        }
        val prewarmedAspect = currentPreview?.let { resolveNaturalArtworkAspectRatio(it.width, it.height) }
            ?: resolveCachedAspectRatio(context, coverRequest)
            ?: currentAspect
        if (targetSlot == 0) {
            slot0Request = coverRequest
            slot0AspectRatio = prewarmedAspect
        } else {
            slot1Request = coverRequest
            slot1AspectRatio = prewarmedAspect
        }
        incomingReady = false
        incomingProgress.snapTo(0f)
        transitioningToSlot = targetSlot
        transitionEpoch += 1
        if (DiagnosticsGate.isEnabled(DiagnosticsGate.BIT_ARTWORK_FLUID)) ArtworkDiagnosticsBridge.recordFluidPingPongState(activeSlot, incomingProgress.value, coverArtId = coverRequest?.coverArtId)
    }

    LaunchedEffect(transitioningToSlot, incomingReady, transitionEpoch, motion.slowMotionFactor) {
        val targetSlot = transitioningToSlot ?: return@LaunchedEffect
        if (!incomingReady) return@LaunchedEffect
        val durationMs = (COVER_CROSSFADE_DURATION_MS / motion.slowMotionFactor.coerceIn(0.2f, 2f))
            .roundToInt()
            .coerceAtLeast(120)
        incomingProgress.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = durationMs, easing = FastOutSlowInEasing),
        )
        activeSlot = targetSlot
        transitioningToSlot = null
        incomingReady = false
        if (DiagnosticsGate.isEnabled(DiagnosticsGate.BIT_ARTWORK_FLUID)) ArtworkDiagnosticsBridge.recordFluidPingPongState(activeSlot, incomingProgress.value, coverArtId = coverRequest?.coverArtId)
    }

    val targetAspectRatio = when {
        transitioningToSlot == 0 && incomingReady -> slot0AspectRatio
        transitioningToSlot == 1 && incomingReady -> slot1AspectRatio
        activeSlot == 0 -> slot0AspectRatio
        else -> slot1AspectRatio
    }
    LaunchedEffect(targetAspectRatio, transitioningToSlot, initialAspectResolved, motion.slowMotionFactor) {
        val shouldSnap = shouldSnapArtworkAspectRatio(
            hasSettledInitialAspect = hasSettledInitialAspect,
            isCrossfadingTracks = transitioningToSlot != null,
            expandProgress = expandProgress(),
        )
        if (shouldSnap) {
            animatedAspectRatio.snapTo(targetAspectRatio)
            if (initialAspectResolved) {
                hasSettledInitialAspect = true
            }
        } else {
            val durationMs = (COVER_CROSSFADE_DURATION_MS / motion.slowMotionFactor.coerceIn(0.2f, 2f))
                .roundToInt()
                .coerceAtLeast(120)
            animatedAspectRatio.animateTo(
                targetValue = targetAspectRatio,
                animationSpec = tween(durationMillis = durationMs, easing = FastOutSlowInEasing),
            )
            if (initialAspectResolved) {
                hasSettledInitialAspect = true
            }
        }
    }

    val shadowColorStops = remember(shadowColor) {
        arrayOf(
            0.00f to shadowColor.copy(alpha = 0.78f),
            0.35f to shadowColor.copy(alpha = 0.44f),
            0.68f to shadowColor.copy(alpha = 0.12f),
            0.88f to shadowColor.copy(alpha = 0.03f),
            1.00f to Color.Transparent,
        )
    }

    val borderColor = Color.White.copy(alpha = 0.10f)
    val gaussianShadowPainter = remember { AmGaussianShadowPainter() }

    BoxWithConstraints(
        modifier = modifier,
        contentAlignment = Alignment.Center,
    ) {
        val safeMaxHeight = if (maxHeight == Dp.Infinity) maxWidth else maxHeight
        val fitted = computeFittedArtworkSize(
            maxWidth = maxWidth.value,
            maxHeight = safeMaxHeight.value,
            aspectRatio = animatedAspectRatio.value,
        )
        val fittedWidth = fitted.width.dp
        val fittedHeight = fitted.height.dp

        // Zero-realtime-blur colored diffuse ambient glow + single-pass analytical Gaussian
        // rounded-rectangle drop shadow synchronized with breathScale, expandProgress, and
        // shadowStrengthProvider. When hosted inside UnifiedMiniPlayerHost (`artworkFrameAlpha != null`),
        // defers cleanly until the exact p = 0.990f atomic handoff frame so the flying cover owns
        // the shadow during expand/collapse with zero premature gray halo or double-shadow pop.
        Box(
            modifier = Modifier
                .size(width = fittedWidth, height = fittedHeight)
                .graphicsLayer {
                    val b = ((breathScale.value - PAUSED_SCALE) / (PLAYING_SCALE - PAUSED_SCALE))
                        .coerceIn(0f, 1.15f)
                    val expand = expandProgress().coerceIn(0f, 1f)
                    val handoffAlpha = artworkFrameAlpha?.invoke()?.coerceIn(0f, 1f) ?: 1f
                    val strength = shadowStrengthProvider().let { if (it.isFinite()) it.coerceIn(0f, 1f) else 1f }
                    val s = lerp(0.74f, 1.12f, b.coerceAtMost(1f))
                    scaleX = s
                    scaleY = s * 0.94f
                    translationY = lerp(4.dp.toPx(), 12.dp.toPx(), b.coerceAtMost(1f)) * strength
                    alpha = computeAmbientShadowAlpha(
                        breathFraction = b.coerceAtMost(1f),
                        expandProgress = expand,
                    ) * handoffAlpha * strength
                }
                .drawWithCache {
                    val radius = size.maxDimension * 0.63f
                    val center = Offset(size.width * 0.5f, size.height * 0.54f)
                    val ambientBrush = Brush.radialGradient(
                        colorStops = shadowColorStops,
                        center = center,
                        radius = radius,
                    )
                    onDrawBehind {
                        drawCircle(
                            brush = ambientBrush,
                            radius = radius,
                            center = center,
                        )
                    }
                },
        )

        Box(
            modifier = Modifier
                .size(width = fittedWidth, height = fittedHeight)
                .graphicsLayer {
                    val s = breathScale.value
                    scaleX = s
                    scaleY = s
                }
                .drawBehind {
                    val handoffAlpha = artworkFrameAlpha?.invoke()?.coerceIn(0f, 1f) ?: 1f
                    if (handoffAlpha <= 0.002f || size.width <= 2f || size.height <= 2f) {
                        return@drawBehind
                    }
                    val b = ((breathScale.value - PAUSED_SCALE) / (PLAYING_SCALE - PAUSED_SCALE))
                        .coerceIn(0f, 1f)
                    val params = computeArtworkDropShadowParams(
                        breathFraction = b,
                        expandProgress = expandProgress(),
                        shadowStrength = shadowStrengthProvider(),
                    )
                    val effectiveAlpha = (params.alpha * handoffAlpha).coerceIn(0f, 1f)
                    if (effectiveAlpha <= 0.002f) return@drawBehind
                    gaussianShadowPainter.draw(this, Rect(0f, 0f, size.width, size.height), cornerRadius.toPx().coerceIn(0f, size.minDimension * 0.5f), params.spreadDp.dp.toPx(), params.offsetYDp.dp.toPx(), effectiveAlpha)
                },
        )

        // Untransformed fitted frame wrapper reports steady-state visual cover bounds for morphs,
        // while the inner frame owns breathScale, G2 corners, handoff alpha, and cached hairline.
        Box(
            modifier = Modifier
                .size(width = fittedWidth, height = fittedHeight)
                .then(
                    if (onArtworkFramePositioned != null) {
                        Modifier.onGloballyPositioned(onArtworkFramePositioned)
                    } else {
                        Modifier
                    },
                ),
            contentAlignment = Alignment.Center,
        ) {
            // Continuous G2 squircle corners backed by MochiContinuity (GPU-convex paths +
            // quantized shape/outline caches) for both static and animated corner radii.
            val heroShape = remember(shape, cornerRadius) {
                if (shape == AmShapes.ArtworkHero && cornerRadius != 12.dp) {
                    cachedMochiRoundedRectangle(cornerRadius)
                } else {
                    shape.toHardwareClipShape()
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val s = breathScale.value
                        scaleX = s
                        scaleY = s
                        alpha = artworkFrameAlpha?.invoke()?.coerceIn(0f, 1f) ?: 1f
                    }
                    .clip(heroShape)
                    .background(placeholderColor)
                    .drawWithCache {
                        val stroke = Stroke(width = 1.dp.toPx())
                        val outline = heroShape.createOutline(size, layoutDirection, this)
                        onDrawWithContent {
                            drawContent()
                            drawOutline(
                                outline = outline,
                                color = borderColor,
                                style = stroke,
                            )
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                if (placeholderContent != null) {
                    placeholderContent()
                }

                // Render Slot 0 and Slot 1 at fixed call sites with zIndex ordering so promoting
                // activeSlot = targetSlot NEVER tears down or recreates the active AsyncImage Painter.
                val slot0Visible = activeSlot == 0 || transitioningToSlot == 0
                val slot1Visible = activeSlot == 1 || transitioningToSlot == 1

                if (slot0Visible) {
                    val isSlot0Incoming = transitioningToSlot == 0
                    val slot0MatchesCurrent = slot0Request == coverRequest
                    ArtworkCrossfadeSlot(
                        coverRequest = slot0Request,
                        hasPreResolvedPreview = slot0MatchesCurrent,
                        preResolvedPreview = if (slot0MatchesCurrent) currentPreview else null,
                        loadPrimaryArtwork = loadPrimaryArtwork && slot0MatchesCurrent,
                        contentDescription = if (!isSlot0Incoming) contentDescription else null,
                        isIncoming = isSlot0Incoming,
                        progressProvider = if (isSlot0Incoming) {
                            { incomingProgress.value }
                        } else {
                            { 1f }
                        },
                        onAspectRatioResolved = { ratio ->
                            slot0AspectRatio = ratio
                            if (activeSlot == 0) {
                                initialAspectResolved = true
                            }
                        },
                        onReady = {
                            if (transitioningToSlot == 0) {
                                incomingReady = true
                            }
                        },
                        modifier = Modifier.zIndex(if (isSlot0Incoming) 1f else 0f),
                    )
                }

                if (slot1Visible) {
                    val isSlot1Incoming = transitioningToSlot == 1
                    val slot1MatchesCurrent = slot1Request == coverRequest
                    ArtworkCrossfadeSlot(
                        coverRequest = slot1Request,
                        hasPreResolvedPreview = slot1MatchesCurrent,
                        preResolvedPreview = if (slot1MatchesCurrent) currentPreview else null,
                        loadPrimaryArtwork = loadPrimaryArtwork && slot1MatchesCurrent,
                        contentDescription = if (!isSlot1Incoming) contentDescription else null,
                        isIncoming = isSlot1Incoming,
                        progressProvider = if (isSlot1Incoming) {
                            { incomingProgress.value }
                        } else {
                            { 1f }
                        },
                        onAspectRatioResolved = { ratio ->
                            slot1AspectRatio = ratio
                            if (activeSlot == 1) {
                                initialAspectResolved = true
                            }
                        },
                        onReady = {
                            if (transitioningToSlot == 1) {
                                incomingReady = true
                            }
                        },
                        modifier = Modifier.zIndex(if (isSlot1Incoming) 1f else 0f),
                    )
                }
            }
        }
    }
}

@Composable
private fun ArtworkCrossfadeSlot(
    coverRequest: SubsonicCoverRequest?,
    hasPreResolvedPreview: Boolean = false,
    preResolvedPreview: CoilImage? = null,
    loadPrimaryArtwork: Boolean,
    contentDescription: String?,
    isIncoming: Boolean,
    progressProvider: () -> Float,
    onAspectRatioResolved: (Float) -> Unit,
    onReady: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (coverRequest == null) return
    val context = LocalContext.current
    val liveCoverHolder = LocalNowPlayingLiveCoverPainterHolder.current
    val preview = remember(context, coverRequest, hasPreResolvedPreview, preResolvedPreview) {
        if (hasPreResolvedPreview) preResolvedPreview else coverRequest.cachedHeroPreview(context)
    }
    val fallbackPainter = rememberLiveNowPlayingCoverPainter(
        context, coverRequest, preview, liveCoverHolder)
    val thumbRequest = remember(context, coverRequest, fallbackPainter) {
        if (fallbackPainter != null || coverRequest.tier == CoverArtTier.THUMBNAIL_240) null
        else coverRequest.copy(tier = CoverArtTier.THUMBNAIL_240)
            .toCoilImageRequest(context = context, crossfadeMillis = 0)
    }
    var thumbnailFinished by remember(thumbRequest) { mutableStateOf(thumbRequest == null) }
    var retryAttempt by remember(coverRequest) { mutableIntStateOf(0) }
    var pendingRetry by remember(coverRequest) { mutableStateOf(false) }
    var primaryLoaded by remember(coverRequest) { mutableStateOf(false) }
    var primaryFailed by remember(coverRequest) { mutableStateOf(false) }
    // Retain a started primary painter through the handoff, including interrupted collapses.
    var primaryRequested by remember(coverRequest) { mutableStateOf(loadPrimaryArtwork) }

    LaunchedEffect(coverRequest, loadPrimaryArtwork) {
        if (loadPrimaryArtwork) primaryRequested = true
    }
    LaunchedEffect(coverRequest, pendingRetry, retryAttempt, loadPrimaryArtwork) {
        if (!pendingRetry || !loadPrimaryArtwork) return@LaunchedEffect
        val backoffMs = if (retryAttempt == 0) 350L else 1000L
        delay(backoffMs)
        pendingRetry = false
        retryAttempt += 1
    }
    LaunchedEffect(coverRequest, preview, fallbackPainter) {
        if (fallbackPainter != null && !primaryLoaded) {
            val ratio = preview?.let { resolveNaturalArtworkAspectRatio(it.width, it.height) }
                ?: liveCoverHolder?.aspectRatioFor(coverRequest.artworkIdentityKey)
            ratio?.let(onAspectRatioResolved)
            onReady()
        }
    }
    LaunchedEffect(coverRequest, primaryFailed, thumbnailFinished) { if (primaryFailed && thumbnailFinished) onReady() }

    Box(
        modifier = modifier
            .fillMaxSize()
            .graphicsLayer {
                if (isIncoming) {
                    val p = progressProvider().coerceIn(0f, 1f)
                    alpha = p
                    val s = lerp(COVER_INCOMING_INITIAL_SCALE, 1f, p)
                    scaleX = s
                    scaleY = s
                } else {
                    alpha = 1f
                    scaleX = 1f
                    scaleY = 1f
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        if (!primaryLoaded) {
            if (fallbackPainter != null) {
                Image(
                    painter = fallbackPainter,
                    contentDescription = contentDescription,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                )
            } else if (thumbRequest != null) {
                AsyncImage(
                    model = thumbRequest,
                    contentDescription = contentDescription,
                    contentScale = ContentScale.Fit,
                    onSuccess = { state ->
                        thumbnailFinished = true
                        val ratio = resolveNaturalArtworkAspectRatio(state.result.image.width, state.result.image.height)
                        liveCoverHolder?.publish(coverRequest.artworkIdentityKey, state.painter, NowPlayingLiveCoverPainterHolder.PRIORITY_THUMBNAIL, ratio)
                        if (!primaryLoaded) {
                            ratio?.let(onAspectRatioResolved)
                            onReady()
                        }
                    },
                    onError = { thumbnailFinished = true },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }

        if (primaryRequested) {
            val primaryRequest = remember(context, coverRequest) {
                coverRequest.toCoilImageRequest(context = context, crossfadeMillis = 0)
            }
            key(coverRequest, retryAttempt) {
                AsyncImage(
                    model = primaryRequest,
                    contentDescription = if (primaryLoaded || (fallbackPainter == null && thumbRequest == null)) {
                        contentDescription
                    } else {
                        null
                    },
                    contentScale = ContentScale.Fit,
                    onSuccess = { state ->
                        pendingRetry = false
                        primaryLoaded = true
                        val ratio = resolveNaturalArtworkAspectRatio(state.result.image.width, state.result.image.height)
                        liveCoverHolder?.publish(coverRequest.artworkIdentityKey, state.painter, NowPlayingLiveCoverPainterHolder.PRIORITY_HERO, ratio)
                        ratio?.let(onAspectRatioResolved)
                        onReady()
                    },
                    onError = {
                        if (retryAttempt < MAX_COVER_RETRY_ATTEMPTS) {
                            pendingRetry = true
                        } else {
                            primaryFailed = true
                        }
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }
}

private fun resolveCachedAspectRatio(context: Context, coverRequest: SubsonicCoverRequest?): Float? =
    coverRequest?.cachedHeroPreview(context)?.let { resolveNaturalArtworkAspectRatio(it.width, it.height) }

internal data class FittedArtworkSize(
    val width: Float,
    val height: Float,
)

internal fun resolveNaturalArtworkAspectRatio(
    widthPx: Int,
    heightPx: Int,
): Float? {
    if (widthPx <= 0 || heightPx <= 0) return null
    val raw = widthPx.toFloat() / heightPx.toFloat()
    if (!raw.isFinite() || raw <= 0f) return null
    return raw.coerceIn(MIN_ARTWORK_ASPECT_RATIO, MAX_ARTWORK_ASPECT_RATIO)
}

internal fun computeFittedArtworkSize(
    maxWidth: Float,
    maxHeight: Float,
    aspectRatio: Float,
): FittedArtworkSize {
    if (!maxWidth.isFinite() || !maxHeight.isFinite() || maxWidth <= 0f || maxHeight <= 0f) {
        return FittedArtworkSize(width = 0f, height = 0f)
    }
    val safeAspect = if (aspectRatio.isFinite() && aspectRatio > 0f) {
        aspectRatio.coerceIn(MIN_ARTWORK_ASPECT_RATIO, MAX_ARTWORK_ASPECT_RATIO)
    } else {
        1f
    }
    val containerAspect = maxWidth / maxHeight
    return if (safeAspect >= containerAspect) {
        FittedArtworkSize(width = maxWidth, height = maxWidth / safeAspect)
    } else {
        FittedArtworkSize(width = maxHeight * safeAspect, height = maxHeight)
    }
}

/**
 * Rounded-rectangle drop shadow parameters shared by [AmNowPlayingArtwork] and
 * `UnifiedMiniPlayerHost` so the flying cover hands off 1:1 with the settled hero artwork.
 */
data class ArtworkDropShadowParams(
    val alpha: Float,
    val offsetYDp: Float,
    val spreadDp: Float,
)

/**
 * Computes the rounded-rect dark contact + diffuse outer drop shadow parameters for
 * [AmNowPlayingArtwork] across paused (`breathFraction = 0f`: `+6dp`, `14dp` blur, `0.26f` alpha)
 * and playing (`breathFraction = 1f`: `+10dp`, `22dp` blur, `0.42f` alpha — calibrated to match
 * Album Detail's dark/colored backdrop shadow) states, smoothly ramped over sheet expansion
 * `[0.45f, 0.95f]`.
 */
fun computeArtworkDropShadowParams(
    breathFraction: Float,
    expandProgress: Float,
    shadowStrength: Float = 1f,
): ArtworkDropShadowParams {
    val b = if (breathFraction.isFinite()) breathFraction.coerceIn(0f, 1f) else 0f
    val safeExpand = if (expandProgress.isFinite()) expandProgress.coerceIn(0f, 1f) else 1f
    val safeStrength = if (shadowStrength.isFinite()) shadowStrength.coerceIn(0f, 1f) else 1f
    val t = ((safeExpand - 0.45f) / 0.50f).coerceIn(0f, 1f)
    val smoothRamp = t * t * (3f - 2f * t)
    return ArtworkDropShadowParams(
        alpha = lerp(DROP_SHADOW_PAUSED_ALPHA, DROP_SHADOW_PLAYING_ALPHA, b) * smoothRamp * safeStrength,
        offsetYDp = lerp(DROP_SHADOW_PAUSED_OFFSET_Y_DP, DROP_SHADOW_PLAYING_OFFSET_Y_DP, b) * safeStrength,
        spreadDp = lerp(DROP_SHADOW_PAUSED_SPREAD_DP, DROP_SHADOW_PLAYING_SPREAD_DP, b) * safeStrength,
    )
}

/**
 * Smoothly ramps the colored ambient artwork halo across sheet expansion (`0.45f -> 0.95f`) using
 * C1 smoothstep and caps peak playing opacity at `0.22f` so the halo settles well before the
 * `0.990f` hero artwork reveal with zero ring pop.
 */
fun computeAmbientShadowAlpha(
    breathFraction: Float,
    expandProgress: Float,
): Float {
    val b = breathFraction.coerceIn(0f, 1f)
    val t = ((expandProgress.coerceIn(0f, 1f) - 0.45f) / 0.50f).coerceIn(0f, 1f)
    val smoothRamp = t * t * (3f - 2f * t)
    return lerp(AMBIENT_SHADOW_PAUSED_ALPHA, AMBIENT_SHADOW_PLAYING_ALPHA, b) * smoothRamp
}

/**
 * Snaps the artwork bounding box immediately to the decoded natural aspect ratio when resolving a
 * cold initial cover or while hidden during MiniPlayer expand (`expandProgress < 0.99`), avoiding
 * a 420ms mid-morph target-rect drift while preserving smooth track-to-track crossfade aspect
 * animation once settled expanded.
 */
internal fun shouldSnapArtworkAspectRatio(
    hasSettledInitialAspect: Boolean,
    isCrossfadingTracks: Boolean,
    expandProgress: Float,
): Boolean {
    if (isCrossfadingTracks) return false
    if (!hasSettledInitialAspect) return true
    val safeProgress = if (expandProgress.isFinite()) expandProgress else 1f
    return safeProgress < INITIAL_ASPECT_SNAP_EXPAND_THRESHOLD
}

private const val INITIAL_ASPECT_SNAP_EXPAND_THRESHOLD: Float = 0.990f

private const val MIN_ARTWORK_ASPECT_RATIO: Float = 0.25f
private const val MAX_ARTWORK_ASPECT_RATIO: Float = 4.0f
private const val PLAYING_SCALE: Float = 1.0f
private const val PAUSED_SCALE: Float = 0.78f
private const val AMBIENT_SHADOW_PAUSED_ALPHA: Float = 0.08f
private const val AMBIENT_SHADOW_PLAYING_ALPHA: Float = 0.22f
private const val DROP_SHADOW_PAUSED_ALPHA: Float = 0.26f
private const val DROP_SHADOW_PLAYING_ALPHA: Float = 0.42f
private const val DROP_SHADOW_PAUSED_OFFSET_Y_DP: Float = 6f
private const val DROP_SHADOW_PLAYING_OFFSET_Y_DP: Float = 10f
private const val DROP_SHADOW_PAUSED_SPREAD_DP: Float = 14f
private const val DROP_SHADOW_PLAYING_SPREAD_DP: Float = 22f
private const val MEILOX_PLAY_DAMPING: Float = 0.65f
private const val MEILOX_PLAY_STIFFNESS: Float = 150f
private const val COVER_CROSSFADE_DURATION_MS: Int = 420
private const val COVER_INCOMING_INITIAL_SCALE: Float = 0.95f
private const val MAX_COVER_RETRY_ATTEMPTS: Int = 2
