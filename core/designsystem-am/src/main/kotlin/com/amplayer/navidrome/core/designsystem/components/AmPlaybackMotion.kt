package com.amplayer.navidrome.core.designsystem.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.EaseOutQuad
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorProducer
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.designsystem.theme.LocalAmMotionConfig
import com.amplayer.navidrome.core.jelly.JellyTimeScale
import kotlin.math.roundToInt
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import ui.feice.mochi.anim.mochiReduceMotion

/**
 * Pose of a single triangle glyph during the MeiloX-style 3-triangle skip ribbon exchange.
 */
@Immutable
data class AmSkipTrianglePose(
    val position: Float,
    val scale: Float,
    val alpha: Float,
)

/**
 * Complete 3-triangle frame for [AmSkipRibbonIcon]: entering rear triangle, shifting center
 * triangle, and shrinking front triangle.
 */
@Immutable
data class AmSkipRibbonFrame(
    val entering: AmSkipTrianglePose,
    val moving: AmSkipTrianglePose,
    val exiting: AmSkipTrianglePose,
)

/**
 * Pure Kotlin monotone cubic Hermite spline evaluator powering [AmSkipRibbonIcon].
 * Produces smooth 520ms ribbon exchange with subtle end rebound and zero artificial extrema.
 */
@Immutable
object AmSkipRibbonMath {
    const val DURATION_MILLIS: Int = 520

    private val keyframes: List<Pair<Int, AmSkipRibbonFrame>> = listOf(
        0 to AmSkipRibbonFrame(
            entering = AmSkipTrianglePose(-0.50f, 0.00f, 0.00f),
            moving = AmSkipTrianglePose(0.00f, 1.00f, 1.00f),
            exiting = AmSkipTrianglePose(1.00f, 1.00f, 1.00f),
        ),
        40 to AmSkipRibbonFrame(
            entering = AmSkipTrianglePose(-0.42f, 0.22f, 0.44f),
            moving = AmSkipTrianglePose(0.20f, 0.97f, 1.00f),
            exiting = AmSkipTrianglePose(1.13f, 0.46f, 0.42f),
        ),
        80 to AmSkipRibbonFrame(
            entering = AmSkipTrianglePose(-0.22f, 0.46f, 0.78f),
            moving = AmSkipTrianglePose(0.48f, 0.90f, 1.00f),
            exiting = AmSkipTrianglePose(1.32f, 0.12f, 0.14f),
        ),
        110 to AmSkipRibbonFrame(
            entering = AmSkipTrianglePose(-0.14f, 0.56f, 0.86f),
            moving = AmSkipTrianglePose(0.60f, 0.89f, 1.00f),
            exiting = AmSkipTrianglePose(1.36f, 0.00f, 0.00f),
        ),
        190 to AmSkipRibbonFrame(
            entering = AmSkipTrianglePose(0.03f, 0.84f, 0.98f),
            moving = AmSkipTrianglePose(0.90f, 0.90f, 1.00f),
            exiting = AmSkipTrianglePose(1.36f, 0.00f, 0.00f),
        ),
        290 to AmSkipRibbonFrame(
            entering = AmSkipTrianglePose(0.068f, 1.00f, 1.00f),
            moving = AmSkipTrianglePose(1.042f, 0.96f, 1.00f),
            exiting = AmSkipTrianglePose(1.36f, 0.00f, 0.00f),
        ),
        410 to AmSkipRibbonFrame(
            entering = AmSkipTrianglePose(0.016f, 1.00f, 1.00f),
            moving = AmSkipTrianglePose(1.024f, 1.00f, 1.00f),
            exiting = AmSkipTrianglePose(1.36f, 0.00f, 0.00f),
        ),
        DURATION_MILLIS to AmSkipRibbonFrame(
            entering = AmSkipTrianglePose(0.00f, 1.00f, 1.00f),
            moving = AmSkipTrianglePose(1.00f, 1.00f, 1.00f),
            exiting = AmSkipTrianglePose(1.36f, 0.00f, 0.00f),
        ),
    )

    private val tangents: List<AmSkipRibbonFrame> = keyframes.indices.map { i ->
        fun slope(selector: (AmSkipRibbonFrame) -> Float): Float {
            if (i == 0 || i == keyframes.lastIndex) return 0f
            val (tPrev, fPrev) = keyframes[i - 1]
            val (tCur, fCur) = keyframes[i]
            val (tNext, fNext) = keyframes[i + 1]
            val dtBefore = (tCur - tPrev).toFloat()
            val dtAfter = (tNext - tCur).toFloat()
            val sIn = (selector(fCur) - selector(fPrev)) / dtBefore
            val sOut = (selector(fNext) - selector(fCur)) / dtAfter
            if (sIn * sOut <= 0f) return 0f
            val w1 = 2f * dtAfter + dtBefore
            val w2 = dtAfter + 2f * dtBefore
            return (w1 + w2) / (w1 / sIn + w2 / sOut)
        }
        AmSkipRibbonFrame(
            entering = AmSkipTrianglePose(
                position = slope { it.entering.position },
                scale = slope { it.entering.scale },
                alpha = slope { it.entering.alpha },
            ),
            moving = AmSkipTrianglePose(
                position = slope { it.moving.position },
                scale = slope { it.moving.scale },
                alpha = slope { it.moving.alpha },
            ),
            exiting = AmSkipTrianglePose(
                position = slope { it.exiting.position },
                scale = slope { it.exiting.scale },
                alpha = slope { it.exiting.alpha },
            ),
        )
    }

    /** Evaluates the ribbon frame at normalized [fraction] in `[0f, 1f]`. */
    fun sample(fraction: Float): AmSkipRibbonFrame {
        val safe = if (fraction.isFinite()) fraction.coerceIn(0f, 1f) else 0f
        val millis = safe * DURATION_MILLIS
        val nextIdx = keyframes.indexOfFirst { it.first >= millis }.coerceAtLeast(0)
        if (nextIdx == 0) return keyframes.first().second
        val (t0, a) = keyframes[nextIdx - 1]
        val (t1, b) = keyframes[nextIdx]
        val dt = (t1 - t0).toFloat().coerceAtLeast(1f)
        val u = ((millis - t0) / dt).coerceIn(0f, 1f)
        val u2 = u * u
        val u3 = u2 * u
        val h00 = 2f * u3 - 3f * u2 + 1f
        val h10 = u3 - 2f * u2 + u
        val h01 = -2f * u3 + 3f * u2
        val h11 = u3 - u2

        fun hermite(v0: Float, v1: Float, m0: Float, m1: Float): Float =
            (h00 * v0 + h10 * dt * m0 + h01 * v1 + h11 * dt * m1)
                .coerceIn(minOf(v0, v1), maxOf(v0, v1))

        fun interp(
            p0: AmSkipTrianglePose,
            p1: AmSkipTrianglePose,
            m0: AmSkipTrianglePose,
            m1: AmSkipTrianglePose,
        ) = AmSkipTrianglePose(
            position = hermite(p0.position, p1.position, m0.position, m1.position),
            scale = hermite(p0.scale, p1.scale, m0.scale, m1.scale),
            alpha = hermite(p0.alpha, p1.alpha, m0.alpha, m1.alpha),
        )

        val m0 = tangents[nextIdx - 1]
        val m1 = tangents[nextIdx]
        return AmSkipRibbonFrame(
            entering = interp(a.entering, b.entering, m0.entering, m1.entering),
            moving = interp(a.moving, b.moving, m0.moving, m1.moving),
            exiting = interp(a.exiting, b.exiting, m0.exiting, m1.exiting),
        )
    }
}

private class PlayPauseLayer(val isPlaying: Boolean, initialAlpha: Float) {
    val alpha = Animatable(initialAlpha)
}

/**
 * MeiloX-style reversible play/pause icon morph: rapidly contracts to `0.38f` while cross-fading
 * the incoming glyph, then springs smoothly back to `1.0f` with the calibrated Music.app snap-in
 * spring. Reduce Motion swaps the glyph immediately with no scale bounce.
 */
@Composable
fun AmPlayPauseMorphIcon(
    isPlaying: Boolean,
    size: Dp,
    tint: Color = Color.Unspecified,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    playIcon: ImageVector = AmIcons.Play,
    pauseIcon: ImageVector = AmIcons.Pause,
    tintProvider: ColorProducer? = null,
) {
    var layers by remember { mutableStateOf(listOf(PlayPauseLayer(isPlaying, 1f))) }
    val scale = remember { Animatable(1f) }
    val reduceMotion = mochiReduceMotion()
    val motion = LocalAmMotionConfig.current

    LaunchedEffect(isPlaying, reduceMotion, motion) {
        if (layers.size == 1 && layers.single().isPlaying == isPlaying && scale.value == 1f) {
            return@LaunchedEffect
        }
        val incoming = layers.find { it.isPlaying == isPlaying }
            ?: PlayPauseLayer(isPlaying, 0f).also { layers = layers + it }
        if (reduceMotion) {
            scale.snapTo(1f)
            layers.forEach { layer ->
                layer.alpha.snapTo(if (layer === incoming) 1f else 0f)
            }
            layers = listOf(incoming)
            return@LaunchedEffect
        }
        val dipDurationMs = JellyTimeScale.scaleDurationMs(60, motion.slowMotionFactor)
        val fadeInDelayMs = JellyTimeScale.scaleDurationMs(20, motion.slowMotionFactor)
        val fadeInDurationMs = JellyTimeScale.scaleDurationMs(220, motion.slowMotionFactor)
        val fadeOutDurationMs = JellyTimeScale.scaleDurationMs(80, motion.slowMotionFactor)
        coroutineScope {
            launch {
                scale.animateTo(0.38f, tween(durationMillis = dipDurationMs, easing = EaseOutQuad))
                scale.animateTo(1.00f, motion.appleSnapInSpring())
            }
            layers.forEach { layer ->
                launch {
                    if (layer === incoming) {
                        layer.alpha.animateTo(
                            targetValue = maxOf(0.5f, layer.alpha.value),
                            animationSpec = tween(
                                durationMillis = dipDurationMs,
                                delayMillis = fadeInDelayMs,
                                easing = LinearEasing,
                            ),
                        )
                        layer.alpha.animateTo(
                            1f,
                            tween(durationMillis = fadeInDurationMs, easing = LinearEasing),
                        )
                    } else {
                        layer.alpha.animateTo(
                            0f,
                            tween(durationMillis = fadeOutDurationMs, easing = LinearEasing),
                        )
                    }
                }
            }
        }
        layers = listOf(incoming)
    }

    Box(
        modifier = modifier
            .size(size)
            .graphicsLayer {
                scaleX = scale.value
                scaleY = scale.value
            },
        contentAlignment = Alignment.Center,
    ) {
        layers.forEach { layer ->
            val icon = if (layer.isPlaying) pauseIcon else playIcon
            AmTintedIcon(
                painter = rememberVectorPainter(icon),
                contentDescription = if (layer.isPlaying == isPlaying) contentDescription else null,
                tint = tintProvider,
                staticTint = tint,
                modifier = Modifier
                    .size(size)
                    .offset(x = if (!layer.isPlaying) (size * PLAY_OPTICAL_OFFSET_FRACTION) else 0.dp)
                    .graphicsLayer { alpha = layer.alpha.value },
            )
        }
    }
}

internal const val PLAY_OPTICAL_OFFSET_FRACTION: Float = 0.035f

/**
 * MeiloX-style 3-triangle ribbon exchange icon for Skip Next / Skip Previous.
 * Increment [triggerCount] on each tap to trigger a continuous, multi-tap chainable exchange.
 *
 * Uses [triangleIcon] at full [size] with [spacingFraction] so the resting 2-triangle geometry is
 * sub-pixel identical to the paired static double-triangle icon.
 */
@Composable
fun AmSkipRibbonIcon(
    forward: Boolean,
    triggerCount: Int,
    size: Dp,
    tint: Color = Color.Unspecified,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    triangleIcon: ImageVector = AmIcons.SkipTriangle,
    spacingFraction: Float = AmIcons.SKIP_RIBBON_SPACING_FRACTION,
    tintProvider: ColorProducer? = null,
) {
    val travel = remember { Animatable(triggerCount.toFloat()) }
    val frame = remember { derivedStateOf { AmSkipRibbonMath.sample(travel.value % 1f) } }
    val reduceMotion = mochiReduceMotion()
    val motion = LocalAmMotionConfig.current

    LaunchedEffect(triggerCount, reduceMotion, motion) {
        val remaining = triggerCount.toFloat() - travel.value
        if (remaining > 0f) {
            if (reduceMotion) {
                travel.snapTo(triggerCount.toFloat())
            } else {
                val baseDuration = (remaining * AmSkipRibbonMath.DURATION_MILLIS)
                    .roundToInt()
                    .coerceAtLeast(1)
                val duration = JellyTimeScale.scaleDurationMs(baseDuration, motion.slowMotionFactor)
                travel.animateTo(
                    targetValue = triggerCount.toFloat(),
                    animationSpec = tween(durationMillis = duration, easing = LinearEasing),
                )
            }
        } else if (remaining < 0f) {
            travel.snapTo(triggerCount.toFloat())
        }
    }

    val trianglePainter = rememberVectorPainter(triangleIcon)
    val spacing = size * spacingFraction

    Box(
        modifier = modifier
            .size(size)
            .graphicsLayer { scaleX = if (forward) 1f else -1f },
        contentAlignment = Alignment.Center,
    ) {
        repeat(3) { idx ->
            AmTintedIcon(
                painter = trianglePainter,
                contentDescription = if (idx == 1) contentDescription else null,
                tint = tintProvider,
                staticTint = tint,
                modifier = Modifier
                    .size(size)
                    .graphicsLayer {
                        val pose = when (idx) {
                            0 -> frame.value.entering
                            1 -> frame.value.moving
                            else -> frame.value.exiting
                        }
                        scaleX = pose.scale
                        scaleY = pose.scale
                        alpha = pose.alpha
                        translationX = (pose.position - 0.5f) * spacing.toPx()
                    },
            )
        }
    }
}

/**
 * MeiloX-style favorite star pop spring controller: scales to `1.30f` (180ms) then bounces back
 * to `1.0f` (`dampingRatio = 0.6f, stiffness = 300f`) whenever favorited.
 */
@Composable
fun rememberFavoritePopScale(
    isFavorite: Boolean,
    trackKey: Any?,
): () -> Float {
    val scale = remember(trackKey) { Animatable(1f) }
    var previous by remember(trackKey) { mutableStateOf(isFavorite) }
    val reduceMotion = mochiReduceMotion()
    val motion = LocalAmMotionConfig.current

    LaunchedEffect(isFavorite, trackKey, reduceMotion, motion) {
        if (isFavorite && !previous) {
            scale.snapTo(1f)
            if (!reduceMotion) {
                val expandDurationMs = JellyTimeScale.scaleDurationMs(180, motion.slowMotionFactor)
                scale.animateTo(1.30f, tween(durationMillis = expandDurationMs))
                scale.animateTo(
                    1.00f,
                    spring(
                        dampingRatio = 0.60f,
                        stiffness = motion.effectiveStiffness(300f),
                    ),
                )
            }
        } else if (!isFavorite) {
            scale.snapTo(1f)
        }
        previous = isFavorite
    }

    return remember(scale) { { scale.value } }
}
