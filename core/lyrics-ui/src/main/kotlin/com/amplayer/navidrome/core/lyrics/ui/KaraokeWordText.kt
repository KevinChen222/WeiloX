package com.amplayer.navidrome.core.lyrics.ui

import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import com.amplayer.navidrome.core.lyrics.physics.KaraokeOpticalBloom
import com.amplayer.navidrome.core.lyrics.physics.KaraokeWordSweepRegion
import com.amplayer.navidrome.core.lyrics.physics.LyricsMonotonicPositionGuard
import com.amplayer.navidrome.core.lyrics.physics.LyricsPhysicsMath
import com.amplayer.navidrome.core.lyrics.physics.LyricsSweepMath
import com.amplayer.navidrome.core.model.LyricLine
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.ceil

/**
 * Zero-recomposition, zero-`saveLayer` karaoke word-sweep and line-synced lyric text renderer:
 *
 * - Fully-sung and fully-unsung syllables draw directly with solid colors (fastest GPU glyph path).
 * - Only the 1–2 syllable(s) straddling the `17dp` feathered wipe edge invoke a ping-pong 2-slot
 *   shader (AGSL `RuntimeShader` analytical cubic smoothstep on API 33+; cached `LinearGradient` +
 *   `Matrix` translation on API 29–32), eliminating per-row offscreen `saveLayer`, `BlendMode.DstIn`,
 *   and per-frame gradient/array allocations completely.
 * - Sustained long syllables (`>= 600ms`) render a pure-GPU, zero-allocation Gaussian radial optical
 *   bloom behind the glyph with `Shadow.None` on all `drawText` calls, eliminating Skia
 *   `RuntimeShader + setShadowLayer` drop-shadow box artifacts and hard clip boundaries completely.
 * - Inactive synced upcoming lines strictly render in [inactiveColor] (hollow unsung state) and
 *   never pre-illuminate to solid white before singing begins.
 * - Low-power frame gating skips GPU redraws whenever the line is inactive, paused, buffering
 *   (position unchanged), unstarted, or settled, and never executes per-frame `Settings` IPC.
 */
@Composable
fun KaraokeWordText(
    line: LyricLine,
    isActive: Boolean,
    isPlaying: Boolean,
    positionProvider: PositionProvider,
    offsetMs: Long,
    textStyle: TextStyle,
    modifier: Modifier = Modifier,
    sungColor: Color = Color.White,
    unsungColor: Color = Color.White.copy(alpha = LyricsPhysicsMath.KARAOKE_INACTIVE_ALPHA),
    inactiveColor: Color = unsungColor,
    exitSungFadeFraction: Float = 0f,
    lineSyncHighlightFraction: Float = if (isActive) 1f else 0f,
    isTimedSubLine: Boolean = false,
    maxWidthPx: Int = 0,
    isRightAligned: Boolean = false,
    redrawSignal: Long = 0L,
    redrawSignalProvider: (() -> Long)? = null,
    liftScale: Float = 1f,
    glowEnabled: Boolean = true,
    inactiveAlphaProvider: (() -> Float)? = null,
    exitSungFadeProvider: (() -> Float)? = null,
    lineSyncHighlightProvider: (() -> Float)? = null,
) {
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer(cacheSize = 64)
    val lifecycleOwner = LocalLifecycleOwner.current
    val lifecycleState by lifecycleOwner.lifecycle.currentStateAsState()
    val isStarted = lifecycleState.isAtLeast(Lifecycle.State.STARTED)
    val animationsDisabled by rememberAnimationsDisabledState()

    val latestPositionProvider by rememberUpdatedState(positionProvider)
    val latestIsPlaying by rememberUpdatedState(isPlaying)
    val inactiveColorState = rememberUpdatedState(inactiveColor)
    val exitSungFadeState = rememberUpdatedState(exitSungFadeFraction)
    val lineSyncHighlightState = rememberUpdatedState(lineSyncHighlightFraction)
    val inactiveAlphaProviderState = rememberUpdatedState(inactiveAlphaProvider)
    val exitSungFadeProviderState = rememberUpdatedState(exitSungFadeProvider)
    val lineSyncHighlightProviderState = rememberUpdatedState(lineSyncHighlightProvider)
    val frameTick = remember { mutableLongStateOf(0L) }
    val positionGuard = remember(line) { LyricsMonotonicPositionGuard() }

    val safeLiftScale = liftScale.coerceAtLeast(0f)
    val maxLiftDp = (LyricsPhysicsMath.SYLLABLE_LIFT_DP + abs(LyricsPhysicsMath.LONG_SYLLABLE_MAX_FLOAT_DP)) *
        safeLiftScale
    val topHeadroomPx = with(density) { (maxLiftDp + 2f).dp.toPx() }
    val maxLiftPx = with(density) { maxLiftDp.dp.toPx() }
    val glowBlurPx = with(density) { LyricsPhysicsMath.LONG_SYLLABLE_GLOW_BLUR_DP.dp.toPx() }
    val glowOutsetPx = with(density) {
        (LyricsPhysicsMath.LONG_SYLLABLE_GLOW_BLUR_DP * 1.6f).dp.toPx()
    }
    val sweepFeatherPx = with(density) {
        LyricsPhysicsMath.KARAOKE_SWEEP_FEATHER_DP.dp.toPx()
    }

    val resolvedTextStyle = remember(textStyle) {
        textStyle.copy(
            lineBreak = if (textStyle.lineBreak == LineBreak.Unspecified) LyricsWordLineBreak else textStyle.lineBreak,
            hyphens = if (textStyle.hyphens == Hyphens.Unspecified) Hyphens.None else textStyle.hyphens,
        )
    }
    val autospaceGapPx = with(density) {
        if (resolvedTextStyle.fontSize.isSpecified) {
            (resolvedTextStyle.fontSize * CJK_LATIN_AUTOSPACE_EM).toPx()
        } else {
            0f
        }
    }

    val preparedKaraoke = remember(
        line,
        resolvedTextStyle,
        maxWidthPx,
        isRightAligned,
        topHeadroomPx,
        maxLiftPx,
        glowOutsetPx,
        autospaceGapPx,
    ) {
        if (!line.isWordSynced || maxWidthPx <= 0) {
            null
        } else {
            buildPreparedKaraokeLine(
                line = line,
                textMeasurer = textMeasurer,
                textStyle = resolvedTextStyle,
                maxWidthPx = maxWidthPx.toFloat(),
                isRightAligned = isRightAligned,
                topHeadroomPx = topHeadroomPx,
                maxLiftPx = maxLiftPx,
                glowOutsetPx = glowOutsetPx,
                autospaceGapPx = autospaceGapPx,
            )
        }
    }

    val lineAnimWindow = remember(line, preparedKaraoke, maxLiftPx) {
        if (preparedKaraoke != null && preparedKaraoke.rows.isNotEmpty()) {
            preparedKaraoke.earliestAnimStartMs to preparedKaraoke.latestAnimEndMs
        } else {
            val start = line.words.minOfOrNull { it.startTimeMs } ?: line.startTimeMs
            val end = line.words.maxOfOrNull { word ->
                if (maxLiftPx > 0f) {
                    maxOf(
                        word.endTimeMs,
                        word.startTimeMs + LyricsPhysicsMath.karaokeLiftDurationMs(word.endTimeMs - word.startTimeMs),
                    )
                } else {
                    word.endTimeMs
                }
            } ?: (line.endTimeMs ?: Long.MAX_VALUE)
            start to end
        }
    }

    LaunchedEffect(isActive, isPlaying, isStarted, line, offsetMs, animationsDisabled, isTimedSubLine) {
        positionGuard.reset()
        if (!isActive || !isPlaying || !isStarted || animationsDisabled) {
            return@LaunchedEffect
        }
        if (!line.isWordSynced) {
            if (!isTimedSubLine) return@LaunchedEffect
            val remainingMs = line.startTimeMs - (latestPositionProvider() + offsetMs)
            if (remainingMs > 0L) {
                delay(remainingMs.coerceAtMost(30_000L))
                frameTick.longValue += 1L
            }
            return@LaunchedEffect
        }

        val (earliestAnimStartMs, latestAnimEndMs) = lineAnimWindow
        var lastTickNanos = 0L
        var lastDrawnPositionMs = Long.MIN_VALUE

        while (true) {
            withInfiniteAnimationFrameNanos { frameNanos ->
                if (frameNanos - lastTickNanos < KARAOKE_FRAME_MIN_STEP_NANOS) return@withInfiniteAnimationFrameNanos
                val rawPosMs = latestPositionProvider() + offsetMs
                val filteredPosMs = positionGuard.filter(rawPosMs, isPlaying = true)
                if (
                    LyricsSweepMath.shouldRedrawKaraokeFrame(
                        isActive = true,
                        isPlaying = true,
                        isStarted = true,
                        animationsDisabled = false,
                        positionMs = filteredPosMs,
                        lastDrawnPositionMs = lastDrawnPositionMs,
                        earliestAnimStartMs = earliestAnimStartMs,
                        latestAnimEndMs = latestAnimEndMs,
                    )
                ) {
                    lastTickNanos = frameNanos
                    lastDrawnPositionMs = filteredPosMs
                    frameTick.longValue = frameNanos
                }
            }
        }
    }

    val autospacedPlainText = remember(line.text, resolvedTextStyle.fontSize, line.isWordSynced) {
        if (line.isWordSynced || line.text.isEmpty()) {
            null
        } else {
            buildCjkLatinAutospacedText(line.text, resolvedTextStyle.fontSize)
        }
    }

    val plainLayout = remember(line.text, autospacedPlainText, resolvedTextStyle, maxWidthPx, line.isWordSynced) {
        if (line.isWordSynced || maxWidthPx <= 0 || line.text.isEmpty()) {
            null
        } else if (autospacedPlainText != null) {
            textMeasurer.measure(
                text = autospacedPlainText,
                style = resolvedTextStyle,
                constraints = Constraints(maxWidth = maxWidthPx),
            )
        } else {
            textMeasurer.measure(
                text = line.text,
                style = resolvedTextStyle,
                constraints = Constraints(maxWidth = maxWidthPx),
            )
        }
    }

    val measuredHeightDp = with(density) {
        val px = when {
            preparedKaraoke != null && preparedKaraoke.totalHeightPx > 0f ->
                ceil(preparedKaraoke.totalHeightPx).toInt()
            plainLayout != null ->
                plainLayout.size.height
            else ->
                ceil(resolvedTextStyle.lineHeight.toPx()).toInt()
        }
        px.toDp()
    }

    Spacer(
        modifier = modifier
            .fillMaxWidth()
            .height(measuredHeightDp)
            .drawWithCache {
                val widthInt = size.width.toInt().coerceAtLeast(1)
                val karaoke = if (line.isWordSynced) {
                    preparedKaraoke?.takeIf { maxWidthPx == widthInt }
                        ?: buildPreparedKaraokeLine(
                            line = line,
                            textMeasurer = textMeasurer,
                            textStyle = resolvedTextStyle,
                            maxWidthPx = size.width,
                            isRightAligned = isRightAligned,
                            topHeadroomPx = topHeadroomPx,
                            maxLiftPx = maxLiftPx,
                            glowOutsetPx = glowOutsetPx,
                            autospaceGapPx = autospaceGapPx,
                        )
                } else {
                    null
                }
                val fallbackLayout = if (karaoke == null || karaoke.rows.isEmpty()) {
                    plainLayout?.takeIf { it.layoutInput.constraints.maxWidth == widthInt }
                        ?: run {
                            val styled = autospacedPlainText
                                ?: buildCjkLatinAutospacedText(line.text, resolvedTextStyle.fontSize)
                            if (styled != null) {
                                textMeasurer.measure(
                                    text = styled,
                                    style = resolvedTextStyle,
                                    constraints = Constraints(maxWidth = widthInt),
                                )
                            } else {
                                textMeasurer.measure(
                                    text = line.text,
                                    style = resolvedTextStyle,
                                    constraints = Constraints(maxWidth = widthInt),
                                )
                            }
                        }
                } else {
                    null
                }
                val sweepShaderPool = if (karaoke != null && karaoke.rows.isNotEmpty()) {
                    KaraokeSweepShaderPool(
                        sungColor = sungColor,
                        unsungColor = unsungColor,
                        featherWidthPx = sweepFeatherPx,
                        isRtl = karaoke.isRtl,
                    )
                } else {
                    null
                }

                onDrawBehind {
                    @Suppress("UNUSED_EXPRESSION")
                    redrawSignal
                    redrawSignalProvider?.invoke()
                    if (isActive && (line.isWordSynced || isTimedSubLine)) {
                        @Suppress("UNUSED_EXPRESSION")
                        frameTick.longValue
                    }

                    val baseInactive = inactiveAlphaProviderState.value?.let { provider ->
                        inactiveColorState.value.copy(alpha = provider().coerceIn(0f, 1f))
                    } ?: inactiveColorState.value

                    if (karaoke == null || karaoke.rows.isEmpty()) {
                        fallbackLayout?.let { layoutResult ->
                            val color = if (isTimedSubLine && isActive) {
                                val posMs = latestPositionProvider() + offsetMs
                                if (posMs >= line.startTimeMs) sungColor else unsungColor
                            } else {
                                val highlight = (
                                    lineSyncHighlightProviderState.value?.invoke()
                                        ?: lineSyncHighlightState.value
                                    ).coerceIn(0f, 1f)
                                when {
                                    highlight <= 0.005f -> baseInactive
                                    highlight >= 0.995f -> sungColor
                                    else -> lerp(baseInactive, sungColor, highlight)
                                }
                            }
                            drawText(
                                textLayoutResult = layoutResult,
                                color = color,
                                shadow = Shadow.None,
                            )
                        }
                        return@onDrawBehind
                    }

                    if (!isActive) {
                        val exitFade = (
                            exitSungFadeProviderState.value?.invoke()
                                ?: exitSungFadeState.value
                            ).coerceIn(0f, 1f)
                        if (exitFade <= 0.005f) {
                            for (row in karaoke.rows) {
                                for (word in row.words) {
                                    drawText(
                                        textLayoutResult = word.layout,
                                        color = baseInactive,
                                        topLeft = Offset(word.x, word.y),
                                        shadow = Shadow.None,
                                    )
                                }
                            }
                        } else {
                            val settledLiftPx =
                                LyricsPhysicsMath.karaokeLiftOffsetDp(1f, safeLiftScale) * this.density
                            val exitingSungColor = lerp(baseInactive, sungColor, exitFade)
                            val posMs = latestPositionProvider() + offsetMs
                            for (row in karaoke.rows) {
                                for (word in row.words) {
                                    val wasReached = posMs >= word.sweepStartMs
                                    drawText(
                                        textLayoutResult = word.layout,
                                        color = if (wasReached) exitingSungColor else baseInactive,
                                        topLeft = Offset(
                                            word.x,
                                            word.y + if (wasReached) settledLiftPx * exitFade else 0f,
                                        ),
                                        shadow = Shadow.None,
                                    )
                                }
                            }
                        }
                        return@onDrawBehind
                    }

                    val rawPositionMs = latestPositionProvider() + offsetMs
                    val positionMs = positionGuard.filter(rawPositionMs, isPlaying = latestIsPlaying)
                    drawActiveKaraokeRows(
                        karaoke = karaoke,
                        positionMs = positionMs,
                        sungColor = sungColor,
                        unsungColor = unsungColor,
                        liftScale = safeLiftScale,
                        sweepFeatherPx = sweepFeatherPx,
                        glowEnabled = glowEnabled,
                        glowBlurPx = glowBlurPx,
                        sweepShaderPool = sweepShaderPool!!,
                    )
                }
            },
    )
}

private fun DrawScope.drawActiveKaraokeRows(
    karaoke: PreparedKaraokeLine,
    positionMs: Long,
    sungColor: Color,
    unsungColor: Color,
    liftScale: Float,
    sweepFeatherPx: Float,
    glowEnabled: Boolean,
    glowBlurPx: Float,
    sweepShaderPool: KaraokeSweepShaderPool,
) {
    val isRtl = karaoke.isRtl
    val densityFactor = density
    val settledLiftPx = LyricsPhysicsMath.karaokeLiftOffsetDp(1f, liftScale) * densityFactor

    for (row in karaoke.rows) {
        if (positionMs <= row.earliestAnimStartMs) {
            for (word in row.words) {
                drawText(
                    textLayoutResult = word.layout,
                    color = unsungColor,
                    topLeft = Offset(word.x, word.y),
                    shadow = Shadow.None,
                )
            }
            continue
        }

        val needsProgressSweep = positionMs < row.lastWordEndMs
        val settled = !needsProgressSweep && positionMs >= row.latestLiftSettleMs
        if (settled) {
            for (word in row.words) {
                drawText(
                    textLayoutResult = word.layout,
                    color = sungColor,
                    topLeft = Offset(word.x, word.y + settledLiftPx),
                    shadow = Shadow.None,
                )
            }
            continue
        }

        val sweepState = if (needsProgressSweep) {
            val currentPixelX = resolveRowCurrentSweepPixelX(
                row = row,
                positionMs = positionMs,
                isRtl = isRtl,
            )
            LyricsSweepMath.computeRowSweepState(
                minX = row.minX,
                maxX = row.maxX,
                currentPixelX = currentPixelX,
                featherWidthPx = sweepFeatherPx,
                isRtl = isRtl,
            )
        } else {
            null
        }

        for (word in row.words) {
            val liftProgress = if (word.liftDurationMs > 0L) {
                ((positionMs - word.liftStartMs).toFloat() / word.liftDurationMs.toFloat())
                    .coerceIn(0f, 1f)
            } else if (positionMs >= word.liftStartMs) {
                1f
            } else {
                0f
            }
            val baseLiftPx = LyricsPhysicsMath.karaokeLiftOffsetDp(liftProgress, liftScale) * densityFactor
            val isSweepingWord = positionMs > word.startTimeMs && positionMs < word.endTimeMs

            var sustainFloatPx = 0f
            var scaleFactor = 1f
            var opticalBloom: KaraokeOpticalBloom? = null

            if (isSweepingWord && word.isLongSyllable) {
                val wordProgress = LyricsPhysicsMath.wordSweepProgress(
                    positionMs = positionMs,
                    startTimeMs = word.startTimeMs,
                    endTimeMs = word.endTimeMs,
                )
                sustainFloatPx =
                    LyricsPhysicsMath.longSyllableFloatOffsetDp(wordProgress) * liftScale * densityFactor
                scaleFactor = LyricsPhysicsMath.longSyllableScale(wordProgress)
                if (glowEnabled) {
                    opticalBloom = LyricsSweepMath.computeLongSyllableBloom(
                        wordLeft = word.x,
                        wordTop = word.y + baseLiftPx + sustainFloatPx,
                        wordWidth = word.width,
                        wordHeight = word.height,
                        wordProgress = wordProgress,
                        glowBlurPx = glowBlurPx,
                    )
                }
            }

            val topLeft = Offset(word.x, word.y + baseLiftPx + sustainFloatPx)
            val region = if (sweepState == null) {
                KaraokeWordSweepRegion.FULLY_SUNG
            } else {
                LyricsSweepMath.classifyWordRegion(
                    wordLeft = word.x,
                    wordRight = word.x + word.width,
                    fadeStartX = sweepState.fadeStartX,
                    fadeEndX = sweepState.fadeEndX,
                    isRtl = isRtl,
                )
            }

            if (scaleFactor != 1f) {
                scale(
                    scale = scaleFactor,
                    pivot = Offset(word.x + word.width * 0.5f, topLeft.y + word.height),
                ) {
                    if (opticalBloom != null) {
                        drawOpticalBloom(opticalBloom)
                    }
                    drawSingleKaraokeWord(
                        word = word,
                        region = region,
                        topLeft = topLeft,
                        sungColor = sungColor,
                        unsungColor = unsungColor,
                        fadeCenterX = sweepState?.fadeCenterX ?: 0f,
                        sweepShaderPool = sweepShaderPool,
                    )
                }
            } else {
                if (opticalBloom != null) {
                    drawOpticalBloom(opticalBloom)
                }
                drawSingleKaraokeWord(
                    word = word,
                    region = region,
                    topLeft = topLeft,
                    sungColor = sungColor,
                    unsungColor = unsungColor,
                    fadeCenterX = sweepState?.fadeCenterX ?: 0f,
                    sweepShaderPool = sweepShaderPool,
                )
            }
        }
    }
}

private fun DrawScope.drawOpticalBloom(bloom: KaraokeOpticalBloom) {
    withTransform({
        translate(left = bloom.centerX, top = bloom.centerY)
        scale(scaleX = bloom.radiusX, scaleY = bloom.radiusY, pivot = Offset.Zero)
    }) {
        drawCircle(
            brush = UNIT_GAUSSIAN_BLOOM_BRUSH,
            radius = 1f,
            center = Offset.Zero,
            alpha = bloom.alpha,
        )
    }
}

private fun DrawScope.drawSingleKaraokeWord(
    word: PreparedKaraokeWord,
    region: KaraokeWordSweepRegion,
    topLeft: Offset,
    sungColor: Color,
    unsungColor: Color,
    fadeCenterX: Float,
    sweepShaderPool: KaraokeSweepShaderPool,
) {
    when (region) {
        KaraokeWordSweepRegion.FULLY_SUNG -> {
            drawText(
                textLayoutResult = word.layout,
                color = sungColor,
                topLeft = topLeft,
                shadow = Shadow.None,
            )
        }
        KaraokeWordSweepRegion.FULLY_UNSUNG -> {
            drawText(
                textLayoutResult = word.layout,
                color = unsungColor,
                topLeft = topLeft,
                shadow = Shadow.None,
            )
        }
        KaraokeWordSweepRegion.SWEEPING -> {
            val localCenterX = fadeCenterX - word.x
            val brush = sweepShaderPool.acquireBrush(localCenterX)
            // Always pass alpha = 1f explicitly: previous FULLY_UNSUNG draws leave the reused
            // AndroidTextPaint.alpha at unsungColor.alpha, and Compose's default alpha = NaN
            // does not reset paint.alpha to 255, which would double-multiply shader alpha.
            // Shadow is strictly Shadow.None to avoid Skia RuntimeShader + setShadowLayer box artifacts.
            drawText(
                textLayoutResult = word.layout,
                brush = brush,
                topLeft = topLeft,
                alpha = 1f,
                shadow = Shadow.None,
            )
        }
    }
}

private fun resolveRowCurrentSweepPixelX(
    row: PreparedKaraokeRow,
    positionMs: Long,
    isRtl: Boolean,
): Float {
    if (positionMs <= row.firstWordStartMs) return if (isRtl) row.maxX else row.minX
    if (positionMs >= row.lastWordEndMs) return if (isRtl) row.minX else row.maxX

    val ordered = row.chronologicalWords
    var lastFinished: PreparedKaraokeWord? = null
    for (i in ordered.indices) {
        val word = ordered[i]
        if (positionMs >= word.sweepStartMs && positionMs < word.sweepEndMs) {
            val wordProgress = LyricsPhysicsMath.wordSweepProgress(
                positionMs = positionMs,
                startTimeMs = word.sweepStartMs,
                endTimeMs = word.sweepEndMs,
            )
            return if (isRtl) {
                word.x + word.width * (1f - wordProgress)
            } else {
                word.x + word.width * wordProgress
            }
        }
        if (positionMs >= word.sweepEndMs) {
            lastFinished = word
        } else {
            break
        }
    }
    return if (isRtl) {
        lastFinished?.x ?: row.maxX
    } else {
        lastFinished?.let { it.x + it.width } ?: row.minX
    }
}

/**
 * Ping-pong 2-slot sweep shader pool avoiding `saveLayer` and per-frame gradient/array allocations:
 * - **API 33+**: AGSL `RuntimeShader` computing exact analytical cubic smoothstep across `featherWidthPx`.
 * - **API 29–32**: Pre-allocated 7-stop smoothstep `LinearGradient` translated via `Matrix.setTranslate`.
 *
 * Alternating between slot 0 and slot 1 guarantees Android 10–16 HWUI + Compose `AndroidTextPaint`
 * always observe a distinct `Shader` reference and re-snapshot uniforms/localMatrix cleanly.
 */
private class KaraokeSweepShaderPool(
    sungColor: Color,
    unsungColor: Color,
    featherWidthPx: Float,
    isRtl: Boolean,
) {
    private val halfFeatherPx: Float = (featherWidthPx.coerceAtLeast(1f)) * 0.5f
    private val agslSlot0: RuntimeShader?
    private val agslSlot1: RuntimeShader?
    private val gradientSlot0: LinearGradient?
    private val gradientSlot1: LinearGradient?
    private val matrix: Matrix = Matrix()
    private var nextSlot: Int = 0

    init {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val s0 = createConfiguredAgslShader(sungColor, unsungColor, halfFeatherPx, isRtl)
            val s1 = if (s0 != null) {
                createConfiguredAgslShader(sungColor, unsungColor, halfFeatherPx, isRtl)
            } else {
                null
            }
            if (s0 != null && s1 != null) {
                agslSlot0 = s0
                agslSlot1 = s1
                gradientSlot0 = null
                gradientSlot1 = null
            } else {
                agslSlot0 = null
                agslSlot1 = null
                gradientSlot0 = createSmoothstepGradient(sungColor, unsungColor, halfFeatherPx, isRtl)
                gradientSlot1 = createSmoothstepGradient(sungColor, unsungColor, halfFeatherPx, isRtl)
            }
        } else {
            agslSlot0 = null
            agslSlot1 = null
            gradientSlot0 = createSmoothstepGradient(sungColor, unsungColor, halfFeatherPx, isRtl)
            gradientSlot1 = createSmoothstepGradient(sungColor, unsungColor, halfFeatherPx, isRtl)
        }
    }

    fun acquireBrush(localCenterX: Float): ShaderBrush {
        val slot = nextSlot
        nextSlot = slot xor 1
        val runtime = if (slot == 0) agslSlot0 else agslSlot1
        if (runtime != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runtime.setFloatUniform("uCenter", localCenterX)
            return KaraokeSweepBrush(shader = runtime, localCenterX = localCenterX, slot = slot)
        }
        val grad = (if (slot == 0) gradientSlot0 else gradientSlot1)!!
        matrix.setTranslate(localCenterX, 0f)
        grad.setLocalMatrix(matrix)
        return KaraokeSweepBrush(shader = grad, localCenterX = localCenterX, slot = slot)
    }

    private companion object {
        private const val KARAOKE_SWEEP_AGSL = """
            uniform float uCenter;
            uniform float uHalfFeather;
            uniform float uIsRtl;
            uniform float4 uSungColor;
            uniform float4 uUnsungColor;
            half4 main(float2 fragCoord) {
                float span = max(uHalfFeather * 2.0, 1.0);
                float t = clamp((fragCoord.x - (uCenter - uHalfFeather)) / span, 0.0, 1.0);
                float s = t * t * (3.0 - 2.0 * t);
                float w = mix(1.0 - s, s, uIsRtl);
                return half4(mix(uUnsungColor, uSungColor, w));
            }
        """

        @RequiresApi(Build.VERSION_CODES.TIRAMISU)
        fun createConfiguredAgslShader(
            sungColor: Color,
            unsungColor: Color,
            halfFeatherPx: Float,
            isRtl: Boolean,
        ): RuntimeShader? = runCatching {
            RuntimeShader(KARAOKE_SWEEP_AGSL).apply {
                setFloatUniform("uHalfFeather", halfFeatherPx)
                setFloatUniform("uIsRtl", if (isRtl) 1f else 0f)
                setFloatUniform(
                    "uSungColor",
                    sungColor.red * sungColor.alpha,
                    sungColor.green * sungColor.alpha,
                    sungColor.blue * sungColor.alpha,
                    sungColor.alpha,
                )
                setFloatUniform(
                    "uUnsungColor",
                    unsungColor.red * unsungColor.alpha,
                    unsungColor.green * unsungColor.alpha,
                    unsungColor.blue * unsungColor.alpha,
                    unsungColor.alpha,
                )
                setFloatUniform("uCenter", 0f)
            }
        }.getOrNull()

        fun createSmoothstepGradient(
            sungColor: Color,
            unsungColor: Color,
            halfFeatherPx: Float,
            isRtl: Boolean,
        ): LinearGradient {
            fun lerpColor(weight: Float): Int {
                val w = weight.coerceIn(0f, 1f)
                val inv = 1f - w
                return Color(
                    red = unsungColor.red * inv + sungColor.red * w,
                    green = unsungColor.green * inv + sungColor.green * w,
                    blue = unsungColor.blue * inv + sungColor.blue * w,
                    alpha = unsungColor.alpha * inv + sungColor.alpha * w,
                ).toArgb()
            }

            // Smoothstep weights at t = 0, 0.25, 0.50, 0.75, 1.0:
            // s(0.25) = 0.15625, s(0.5) = 0.5, s(0.75) = 0.84375.
            val colors = if (isRtl) {
                intArrayOf(
                    unsungColor.toArgb(),
                    lerpColor(0.15625f),
                    lerpColor(0.50f),
                    lerpColor(0.84375f),
                    sungColor.toArgb(),
                )
            } else {
                intArrayOf(
                    sungColor.toArgb(),
                    lerpColor(0.84375f),
                    lerpColor(0.50f),
                    lerpColor(0.15625f),
                    unsungColor.toArgb(),
                )
            }
            val positions = floatArrayOf(0f, 0.25f, 0.50f, 0.75f, 1f)
            return LinearGradient(
                -halfFeatherPx,
                0f,
                halfFeatherPx,
                0f,
                colors,
                positions,
                Shader.TileMode.CLAMP,
            )
        }
    }
}

private data class KaraokeSweepBrush(
    private val shader: Shader,
    private val localCenterX: Float,
    private val slot: Int,
) : ShaderBrush() {
    override fun createShader(size: Size): Shader = shader
}

/**
 * Pre-allocated unit-radius Gaussian radial gradient scaled per sustained long syllable (`>= 600ms`)
 * with zero per-frame allocations and zero rectangular drop-shadow clipping artifacts.
 */
private val UNIT_GAUSSIAN_BLOOM_BRUSH: Brush = Brush.radialGradient(
    0.00f to Color.White.copy(alpha = 0.85f),
    0.28f to Color.White.copy(alpha = 0.52f),
    0.56f to Color.White.copy(alpha = 0.18f),
    0.82f to Color.White.copy(alpha = 0.04f),
    1.00f to Color.Transparent,
    center = Offset.Zero,
    radius = 1f,
)

internal const val KARAOKE_FRAME_INTERVAL_NANOS: Long = 8_333_333L
private const val KARAOKE_FRAME_MIN_STEP_NANOS: Long = KARAOKE_FRAME_INTERVAL_NANOS - 500_000L
