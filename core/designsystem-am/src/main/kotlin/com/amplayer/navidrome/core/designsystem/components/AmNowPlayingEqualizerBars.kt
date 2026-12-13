package com.amplayer.navidrome.core.designsystem.components

import android.provider.Settings
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import kotlin.math.abs
import kotlinx.coroutines.delay

/** Normalized duration of Apple Music's iOS 26 `BouncyBars.caar.json` loop. */
internal const val BOUNCY_BARS_DURATION_SEC: Float = 2.66f

/** Normalized CA keyframe times for `BouncyBars` `VariantA`. */
internal val BOUNCY_BARS_KEY_TIMES: FloatArray = floatArrayOf(
    0f,
    0.091f,
    0.1818f,
    0.2727f,
    0.3636f,
    0.4545f,
    0.5454f,
    0.6363f,
    0.7272f,
    0.8181f,
    0.909f,
    1.0f,
)

/**
 * Exact iOS 26 `BouncyBars.caar.json` `VariantA` normalized heights for the five closed-loop bars.
 * Every bar's final frame matches its first frame for a seamless periodic loop.
 */
internal val BOUNCY_BARS_BAR_HEIGHTS: Array<FloatArray> = arrayOf(
    floatArrayOf(0.490f, 0.510f, 0.429f, 0.789f, 0.655f, 0.310f, 0.473f, 0.510f, 0.532f, 0.688f, 0.709f, 0.490f),
    floatArrayOf(0.770f, 0.480f, 0.770f, 0.552f, 0.451f, 0.461f, 0.881f, 0.700f, 0.907f, 0.534f, 0.519f, 0.770f),
    floatArrayOf(0.600f, 0.680f, 0.580f, 0.829f, 0.680f, 0.790f, 0.614f, 0.880f, 0.571f, 0.829f, 0.620f, 0.600f),
    floatArrayOf(0.330f, 0.589f, 0.680f, 0.469f, 0.937f, 0.599f, 0.717f, 0.520f, 0.688f, 0.440f, 0.730f, 0.330f),
    floatArrayOf(0.400f, 0.240f, 0.489f, 0.570f, 0.421f, 0.339f, 0.250f, 0.720f, 0.290f, 0.588f, 0.501f, 0.400f),
)

private const val BOUNCY_BARS_BAR_COUNT: Int = 5
private const val BOUNCY_BARS_UNIQUE_FRAME_COUNT: Int = 11

/**
 * Samples one bar of the iOS 26 `BouncyBars` sequence at [phaseSeconds] using periodic
 * Catmull-Rom/cubic Hermite interpolation, matching Core Animation's `calculationMode = "cubic"`.
 *
 * The 2.66-second loop wraps cleanly, so `sample(0f) == sample(2.66f)`, and every result is
 * clamped to the drawable height range `[RESTING_BAR_HEIGHT, 1f]`.
 */
internal fun sampleBouncyBarHeight(barIndex: Int, phaseSeconds: Float): Float {
    val safeBarIndex = barIndex.coerceIn(0, BOUNCY_BARS_BAR_COUNT - 1)
    val heights = BOUNCY_BARS_BAR_HEIGHTS[safeBarIndex]
    if (!phaseSeconds.isFinite()) return heights[0].coerceIn(RESTING_BAR_HEIGHT, 1f)

    var wrapped = phaseSeconds % BOUNCY_BARS_DURATION_SEC
    if (wrapped < 0f) wrapped += BOUNCY_BARS_DURATION_SEC
    var normalized = wrapped / BOUNCY_BARS_DURATION_SEC
    if (normalized >= 1f) normalized = 0f

    // Preserve exact CA keyframe values even when the caller's seconds -> normalized conversion
    // lands a few float ULPs before a key time.
    BOUNCY_BARS_KEY_TIMES.forEachIndexed { index, keyTime ->
        if (abs(normalized - keyTime) <= 1e-5f) {
            return heights[index.coerceAtMost(heights.lastIndex)]
                .coerceIn(RESTING_BAR_HEIGHT, 1f)
        }
    }

    val lastUniqueIndex = BOUNCY_BARS_UNIQUE_FRAME_COUNT - 1
    var segment = 0
    while (segment < lastUniqueIndex && normalized >= BOUNCY_BARS_KEY_TIMES[segment + 1]) {
        segment++
    }

    fun valueAt(index: Int): Float =
        heights[((index % BOUNCY_BARS_UNIQUE_FRAME_COUNT) + BOUNCY_BARS_UNIQUE_FRAME_COUNT) %
            BOUNCY_BARS_UNIQUE_FRAME_COUNT]

    fun keyTimeAt(index: Int): Float =
        BOUNCY_BARS_KEY_TIMES[
            ((index % BOUNCY_BARS_UNIQUE_FRAME_COUNT) + BOUNCY_BARS_UNIQUE_FRAME_COUNT) %
                BOUNCY_BARS_UNIQUE_FRAME_COUNT
        ]

    val t0 = BOUNCY_BARS_KEY_TIMES[segment]
    val t1 = if (segment == lastUniqueIndex) {
        1f
    } else {
        BOUNCY_BARS_KEY_TIMES[segment + 1]
    }
    val dt = (t1 - t0).coerceAtLeast(1e-6f)
    val u = ((normalized - t0) / dt).coerceIn(0f, 1f)

    val v0 = valueAt(segment - 1)
    val v1 = valueAt(segment)
    val v2 = valueAt(segment + 1)
    val v3 = valueAt(segment + 2)

    val tPrev = if (segment == 0) {
        keyTimeAt(lastUniqueIndex) - 1f
    } else {
        BOUNCY_BARS_KEY_TIMES[segment - 1]
    }
    val tNext = if (segment + 2 >= BOUNCY_BARS_UNIQUE_FRAME_COUNT) {
        keyTimeAt(segment + 2) + 1f
    } else {
        BOUNCY_BARS_KEY_TIMES[segment + 2]
    }

    val m0 = (v2 - v0) / (t1 - tPrev).coerceAtLeast(1e-6f)
    val m1 = (v3 - v1) / (tNext - t0).coerceAtLeast(1e-6f)

    val u2 = u * u
    val u3 = u2 * u
    val h00 = 2f * u3 - 3f * u2 + 1f
    val h10 = u3 - 2f * u2 + u
    val h01 = -2f * u3 + 3f * u2
    val h11 = u3 - u2
    val sampled = h00 * v1 + h10 * dt * m0 + h01 * v2 + h11 * dt * m1

    return if (sampled.isFinite()) {
        sampled.coerceIn(RESTING_BAR_HEIGHT, 1f)
    } else {
        v1.coerceIn(RESTING_BAR_HEIGHT, 1f)
    }
}

/**
 * Apple Music "Now Playing" animated equalizer icon (`APPLE_MUSIC_UI_SPEC.md` §2.7 & §4.3).
 *
 * Defaults to the five-bar iOS 26 `BouncyBars.caar.json` animation; pass [barCount] `3` for the
 * compact legacy three-bar meter. Other values are coerced to the nearest supported count.
 *
 * Performance guarantees:
 * - Pure `Modifier.drawBehind` drawing rounded vertical bars inside `14dp x 14dp`.
 * - Frame-paced **20fps** (`delay(42ms)` + `withFrameNanos`) so 120Hz panels incur **0** intermediate
 *   VSYNC coroutine wakeups between 50ms steps.
 * - Automatically gated by [Lifecycle.State.RESUMED] and [LocalAmBrowseBackdropAllowed] so occluded
 *   browse rows render **0** frames behind settled Now Playing or full-screen modal sheets.
 * - Smoothly settles to resting horizontal dashes at the bottom when paused.
 * - Bar heights are read strictly inside `drawBehind`, causing **0 parent recompositions**.
 */
@Composable
fun AmNowPlayingEqualizerBars(
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
    barColor: Color = AmTheme.colors.brandPrimary,
    size: Dp = 14.dp,
    barCount: Int = 5,
) {
    val resolvedBarCount = when (barCount) {
        3 -> 3
        5 -> 5
        else -> if (barCount < 4) 3 else 5
    }
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val lifecycleState by lifecycleOwner.lifecycle.currentStateAsState()
    val isResumed = lifecycleState.isAtLeast(Lifecycle.State.RESUMED)
    val browseBackdropAllowedProvider = LocalAmBrowseBackdropAllowed.current
    val isBackdropAllowed by remember(browseBackdropAllowedProvider) {
        derivedStateOf { browseBackdropAllowedProvider() }
    }
    val canAnimateVisible = isResumed && isBackdropAllowed

    val barHeights = remember {
        List(BOUNCY_BARS_BAR_COUNT) { mutableFloatStateOf(RESTING_BAR_HEIGHT) }
    }
    val phaseState = remember { mutableFloatStateOf(0f) }

    LaunchedEffect(isPlaying, canAnimateVisible, resolvedBarCount) {
        if (!canAnimateVisible) {
            if (!isPlaying) {
                barHeights.forEach { it.floatValue = RESTING_BAR_HEIGHT }
            }
            return@LaunchedEffect
        }

        val motionScale = coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
        val systemAnimatorScale = runCatching {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            )
        }.getOrDefault(1f)
        val animationsDisabled = motionScale <= 0f || systemAnimatorScale <= 0f

        if (animationsDisabled) {
            if (isPlaying) {
                for (index in 0 until resolvedBarCount) {
                    barHeights[index].floatValue = STATIC_PLAYING_BAR_HEIGHTS[index]
                }
            } else {
                barHeights.forEach { it.floatValue = RESTING_BAR_HEIGHT }
            }
            return@LaunchedEffect
        }

        if (isPlaying) {
            var lastStepNanos = 0L
            while (true) {
                val liveScale = coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
                if (liveScale <= 0f) {
                    for (index in 0 until resolvedBarCount) {
                        barHeights[index].floatValue = STATIC_PLAYING_BAR_HEIGHTS[index]
                    }
                    return@LaunchedEffect
                }
                withFrameNanos { frameNanos ->
                    val deltaNanos = if (lastStepNanos == 0L) {
                        FRAME_INTERVAL_20FPS_NANOS
                    } else {
                        (frameNanos - lastStepNanos).coerceAtLeast(1L)
                    }
                    lastStepNanos = frameNanos
                    val deltaSeconds = (deltaNanos / 1_000_000_000f).coerceAtMost(0.1f)
                    val nextPhase = (phaseState.floatValue + deltaSeconds) % BOUNCY_BARS_DURATION_SEC
                    phaseState.floatValue = nextPhase

                    for (index in 0 until resolvedBarCount) {
                        barHeights[index].floatValue = sampleBouncyBarHeight(index, nextPhase)
                    }
                }
                delay(FRAME_SLEEP_20FPS_MS)
            }
        } else {
            val initialDelta = (0 until resolvedBarCount).maxOf { index ->
                abs(barHeights[index].floatValue - RESTING_BAR_HEIGHT)
            }
            if (initialDelta < 0.01f) {
                barHeights.forEach { it.floatValue = RESTING_BAR_HEIGHT }
                return@LaunchedEffect
            }

            var settled = false
            while (!settled) {
                withFrameNanos {
                    for (index in 0 until resolvedBarCount) {
                        barHeights[index].floatValue +=
                            (RESTING_BAR_HEIGHT - barHeights[index].floatValue) * 0.42f
                    }

                    val maxDelta = (0 until resolvedBarCount).maxOf { index ->
                        abs(barHeights[index].floatValue - RESTING_BAR_HEIGHT)
                    }
                    if (maxDelta < 0.01f) {
                        barHeights.forEach { it.floatValue = RESTING_BAR_HEIGHT }
                        settled = true
                    }
                }
                if (!settled) {
                    delay(FRAME_SLEEP_20FPS_MS)
                }
            }
        }
    }

    Spacer(
        modifier = modifier
            .size(size)
            .drawBehind {
                val widthPx = this.size.width
                val heightPx = this.size.height
                val barWidthPx: Float
                val gapPx: Float
                if (resolvedBarCount == 5) {
                    barWidthPx = widthPx * 0.125f
                    gapPx = (widthPx - barWidthPx * 5f) / 4f
                } else {
                    gapPx = widthPx * 0.14f
                    barWidthPx = (widthPx - gapPx * 2f) / 3f
                }
                val cornerRadius = CornerRadius(barWidthPx * 0.45f, barWidthPx * 0.45f)

                for (index in 0 until resolvedBarCount) {
                    val barHeightPx = (heightPx * barHeights[index].floatValue)
                        .coerceAtLeast(barWidthPx * 0.65f)
                    drawRoundRect(
                        color = barColor,
                        topLeft = Offset(
                            x = index * (barWidthPx + gapPx),
                            y = heightPx - barHeightPx,
                        ),
                        size = Size(barWidthPx, barHeightPx),
                        cornerRadius = cornerRadius,
                    )
                }
            },
    )
}

internal const val FRAME_INTERVAL_20FPS_NANOS: Long = 50_000_000L
internal const val FRAME_SLEEP_20FPS_MS: Long = 42L
private const val RESTING_BAR_HEIGHT: Float = 0.17f
private val STATIC_PLAYING_BAR_HEIGHTS: FloatArray = floatArrayOf(
    0.49f,
    0.77f,
    0.60f,
    0.33f,
    0.40f,
)
