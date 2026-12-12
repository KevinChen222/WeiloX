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
import kotlin.math.sin
import kotlinx.coroutines.delay

/**
 * Apple Music "Now Playing" animated 3-bar audio equalizer icon (`APPLE_MUSIC_UI_SPEC.md` §2.7 & §4.3).
 *
 * Performance guarantees:
 * - Pure `Modifier.drawBehind` drawing 3 rounded vertical bars inside `14dp x 14dp`.
 * - Frame-paced **20fps** (`delay(42ms)` + `withFrameNanos`) so 120Hz panels incur **0** intermediate
 *   VSYNC coroutine wakeups between 50ms steps.
 * - Automatically gated by [Lifecycle.State.RESUMED] and [LocalAmBrowseBackdropAllowed] so occluded
 *   browse rows render **0** frames behind settled Now Playing or full-screen modal sheets.
 * - Smoothly settles to three resting horizontal dashes at the bottom when paused.
 * - Bar heights are read strictly inside `drawBehind`, causing **0 parent recompositions**.
 */
@Composable
fun AmNowPlayingEqualizerBars(
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
    barColor: Color = AmTheme.colors.brandPrimary,
    size: Dp = 14.dp,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val lifecycleState by lifecycleOwner.lifecycle.currentStateAsState()
    val isResumed = lifecycleState.isAtLeast(Lifecycle.State.RESUMED)
    val browseBackdropAllowedProvider = LocalAmBrowseBackdropAllowed.current
    val isBackdropAllowed by remember(browseBackdropAllowedProvider) {
        derivedStateOf { browseBackdropAllowedProvider() }
    }
    val canAnimateVisible = isResumed && isBackdropAllowed

    val bar0 = remember { mutableFloatStateOf(RESTING_BAR_HEIGHT) }
    val bar1 = remember { mutableFloatStateOf(RESTING_BAR_HEIGHT) }
    val bar2 = remember { mutableFloatStateOf(RESTING_BAR_HEIGHT) }
    val phaseState = remember { mutableFloatStateOf(0f) }

    LaunchedEffect(isPlaying, canAnimateVisible) {
        if (!canAnimateVisible) {
            if (!isPlaying) {
                bar0.floatValue = RESTING_BAR_HEIGHT
                bar1.floatValue = RESTING_BAR_HEIGHT
                bar2.floatValue = RESTING_BAR_HEIGHT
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
                bar0.floatValue = STATIC_PLAYING_BAR_0
                bar1.floatValue = STATIC_PLAYING_BAR_1
                bar2.floatValue = STATIC_PLAYING_BAR_2
            } else {
                bar0.floatValue = RESTING_BAR_HEIGHT
                bar1.floatValue = RESTING_BAR_HEIGHT
                bar2.floatValue = RESTING_BAR_HEIGHT
            }
            return@LaunchedEffect
        }

        if (isPlaying) {
            var lastStepNanos = 0L
            while (true) {
                val liveScale = coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
                if (liveScale <= 0f) {
                    bar0.floatValue = STATIC_PLAYING_BAR_0
                    bar1.floatValue = STATIC_PLAYING_BAR_1
                    bar2.floatValue = STATIC_PLAYING_BAR_2
                    return@LaunchedEffect
                }
                withFrameNanos { frameNanos ->
                    val deltaNanos = if (lastStepNanos == 0L) {
                        FRAME_INTERVAL_20FPS_NANOS
                    } else {
                        (frameNanos - lastStepNanos).coerceAtLeast(1L)
                    }
                    lastStepNanos = frameNanos
                    val nextPhase = (phaseState.floatValue + (deltaNanos / 1_000_000_000f).coerceAtMost(0.1f)) % 3600f
                    phaseState.floatValue = nextPhase

                    val t0 = 0.24f + 0.72f * (0.5f + 0.5f * sin(nextPhase * 7.3f + 0.2f))
                    val t1 = 0.30f + 0.68f * (0.5f + 0.5f * sin(nextPhase * 9.1f + 2.1f))
                    val t2 = 0.22f + 0.74f * (0.5f + 0.5f * sin(nextPhase * 6.2f + 4.3f))

                    bar0.floatValue += (t0 - bar0.floatValue) * 0.45f
                    bar1.floatValue += (t1 - bar1.floatValue) * 0.45f
                    bar2.floatValue += (t2 - bar2.floatValue) * 0.45f
                }
                delay(FRAME_SLEEP_20FPS_MS)
            }
        } else {
            val initialDelta = maxOf(
                abs(bar0.floatValue - RESTING_BAR_HEIGHT),
                abs(bar1.floatValue - RESTING_BAR_HEIGHT),
                abs(bar2.floatValue - RESTING_BAR_HEIGHT),
            )
            if (initialDelta < 0.01f) {
                bar0.floatValue = RESTING_BAR_HEIGHT
                bar1.floatValue = RESTING_BAR_HEIGHT
                bar2.floatValue = RESTING_BAR_HEIGHT
                return@LaunchedEffect
            }

            var settled = false
            while (!settled) {
                withFrameNanos {
                    bar0.floatValue += (RESTING_BAR_HEIGHT - bar0.floatValue) * 0.42f
                    bar1.floatValue += (RESTING_BAR_HEIGHT - bar1.floatValue) * 0.42f
                    bar2.floatValue += (RESTING_BAR_HEIGHT - bar2.floatValue) * 0.42f

                    val maxDelta = maxOf(
                        abs(bar0.floatValue - RESTING_BAR_HEIGHT),
                        abs(bar1.floatValue - RESTING_BAR_HEIGHT),
                        abs(bar2.floatValue - RESTING_BAR_HEIGHT),
                    )
                    if (maxDelta < 0.01f) {
                        bar0.floatValue = RESTING_BAR_HEIGHT
                        bar1.floatValue = RESTING_BAR_HEIGHT
                        bar2.floatValue = RESTING_BAR_HEIGHT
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
                val gapPx = widthPx * 0.14f
                val barWidthPx = (widthPx - gapPx * 2f) / 3f
                val cornerRadius = CornerRadius(barWidthPx * 0.45f, barWidthPx * 0.45f)

                val h0 = (heightPx * bar0.floatValue).coerceAtLeast(barWidthPx * 0.65f)
                val h1 = (heightPx * bar1.floatValue).coerceAtLeast(barWidthPx * 0.65f)
                val h2 = (heightPx * bar2.floatValue).coerceAtLeast(barWidthPx * 0.65f)

                drawRoundRect(
                    color = barColor,
                    topLeft = Offset(0f, heightPx - h0),
                    size = Size(barWidthPx, h0),
                    cornerRadius = cornerRadius,
                )
                drawRoundRect(
                    color = barColor,
                    topLeft = Offset(barWidthPx + gapPx, heightPx - h1),
                    size = Size(barWidthPx, h1),
                    cornerRadius = cornerRadius,
                )
                drawRoundRect(
                    color = barColor,
                    topLeft = Offset((barWidthPx + gapPx) * 2f, heightPx - h2),
                    size = Size(barWidthPx, h2),
                    cornerRadius = cornerRadius,
                )
            },
    )
}

internal const val FRAME_INTERVAL_20FPS_NANOS: Long = 50_000_000L
internal const val FRAME_SLEEP_20FPS_MS: Long = 42L
private const val RESTING_BAR_HEIGHT: Float = 0.17f
private const val STATIC_PLAYING_BAR_0: Float = 0.62f
private const val STATIC_PLAYING_BAR_1: Float = 0.94f
private const val STATIC_PLAYING_BAR_2: Float = 0.44f
