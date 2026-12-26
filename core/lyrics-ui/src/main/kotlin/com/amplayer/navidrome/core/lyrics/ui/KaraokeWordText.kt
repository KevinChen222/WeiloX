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
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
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
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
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
import com.amplayer.navidrome.core.lyrics.physics.KaraokeWordSweepRegion
import com.amplayer.navidrome.core.lyrics.physics.LyricsMonotonicPositionGuard
import com.amplayer.navidrome.core.lyrics.physics.LyricsPhysicsMath
import com.amplayer.navidrome.core.lyrics.physics.LyricsSweepMath
import com.amplayer.navidrome.core.lyrics.physics.MutableKaraokeOpticalBloom
import com.amplayer.navidrome.core.lyrics.physics.MutableKaraokeRowSweepState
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
    sharedTextMeasurer: TextMeasurer? = null,
    layoutCache: LyricsLineLayoutCache? = null,
    sharedSweepShaderCache: KaraokeSweepShaderCache? = null,
    isStartedOverride: Boolean? = null,
    animationsDisabledOverride: Boolean? = null,
) {
    val density = LocalDensity.current
    val textMeasurer = sharedTextMeasurer ?: rememberTextMeasurer(cacheSize = 64)
    val isStarted = if (isStartedOverride != null) {
        isStartedOverride
    } else {
        val lifecycleOwner = LocalLifecycleOwner.current
        val lifecycleState by lifecycleOwner.lifecycle.currentStateAsState()
        lifecycleState.isAtLeast(Lifecycle.State.STARTED)
    }
    val animationsDisabled = if (animationsDisabledOverride != null) {
        animationsDisabledOverride
    } else {
        val disabled by rememberAnimationsDisabledState()
        disabled
    }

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

    val showWordRomanization = LocalLyricsShowRomanization.current
    val usesPreparedLayout = line.isWordSynced || shouldUseRubyLayout(line, showWordRomanization)
    val preparedKaraoke = remember(
        line,
        resolvedTextStyle,
        maxWidthPx,
        isRightAligned,
        topHeadroomPx,
        maxLiftPx,
        glowOutsetPx,
        autospaceGapPx,
        showWordRomanization,
        usesPreparedLayout,
        layoutCache,
    ) {
        if (!usesPreparedLayout || maxWidthPx <= 0) {
            null
        } else {
            layoutCache?.getOrMeasureKaraoke(
                line = line,
                textMeasurer = textMeasurer,
                textStyle = resolvedTextStyle,
                maxWidthPx = maxWidthPx,
                isRightAligned = isRightAligned,
                topHeadroomPx = topHeadroomPx,
                maxLiftPx = maxLiftPx,
                glowOutsetPx = glowOutsetPx,
                autospaceGapPx = autospaceGapPx,
                showWordRomanization = showWordRomanization,
            ) ?: buildPreparedKaraokeLine(
                line = line, textMeasurer = textMeasurer, textStyle = resolvedTextStyle,
                maxWidthPx = maxWidthPx.toFloat(), isRightAligned = isRightAligned, topHeadroomPx = topHeadroomPx,
                maxLiftPx = maxLiftPx, glowOutsetPx = glowOutsetPx, autospaceGapPx = autospaceGapPx,
                showWordRomanization = showWordRomanization,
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

    val autospacedPlainText = remember(
        line.text,
        resolvedTextStyle.fontSize,
        usesPreparedLayout,
        layoutCache,
    ) {
        if (usesPreparedLayout || line.text.isEmpty()) {
            null
        } else {
            layoutCache?.getOrBuildAutospacedText(line.text, resolvedTextStyle.fontSize)
                ?: buildCjkLatinAutospacedText(line.text, resolvedTextStyle.fontSize)
        }
    }

    val plainLayout = remember(
        line,
        autospacedPlainText,
        resolvedTextStyle,
        maxWidthPx,
        usesPreparedLayout,
        layoutCache,
    ) {
        if (usesPreparedLayout || maxWidthPx <= 0 || line.text.isEmpty()) {
            null
        } else if (layoutCache != null) {
            layoutCache.getOrMeasurePlain(
                text = line.text,
                autospacedText = autospacedPlainText,
                textMeasurer = textMeasurer,
                textStyle = resolvedTextStyle,
                maxWidthPx = maxWidthPx,
            )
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
                val karaoke = if (usesPreparedLayout) {
                    preparedKaraoke?.takeIf { abs(maxWidthPx - widthInt) <= 1 }
                        ?: layoutCache?.getOrMeasureKaraoke(
                            line = line, textMeasurer = textMeasurer, textStyle = resolvedTextStyle,
                            maxWidthPx = widthInt, isRightAligned = isRightAligned, topHeadroomPx = topHeadroomPx,
                            maxLiftPx = maxLiftPx, glowOutsetPx = glowOutsetPx, autospaceGapPx = autospaceGapPx,
                            showWordRomanization = showWordRomanization,
                        )
                        ?: buildPreparedKaraokeLine(
                            line = line, textMeasurer = textMeasurer, textStyle = resolvedTextStyle,
                            maxWidthPx = size.width, isRightAligned = isRightAligned, topHeadroomPx = topHeadroomPx,
                            maxLiftPx = maxLiftPx, glowOutsetPx = glowOutsetPx, autospaceGapPx = autospaceGapPx,
                            showWordRomanization = showWordRomanization,
                        )
                } else {
                    null
                }
                val fallbackLayout = if (karaoke == null || karaoke.rows.isEmpty()) {
                    plainLayout?.takeIf { abs(it.layoutInput.constraints.maxWidth - widthInt) <= 1 }
                        ?: run {
                            val styled = autospacedPlainText
                                ?: layoutCache?.getOrBuildAutospacedText(line.text, resolvedTextStyle.fontSize)
                                ?: buildCjkLatinAutospacedText(line.text, resolvedTextStyle.fontSize)
                            if (layoutCache != null && line.text.isNotEmpty()) {
                                layoutCache.getOrMeasurePlain(
                                    text = line.text,
                                    autospacedText = styled,
                                    textMeasurer = textMeasurer,
                                    textStyle = resolvedTextStyle,
                                    maxWidthPx = widthInt,
                                )
                            } else if (styled != null) {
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
                val sweepShaderPool = if (karaoke != null && karaoke.rows.isNotEmpty() && line.isWordSynced) {
                    sharedSweepShaderCache?.acquirePool(sungColor, unsungColor, sweepFeatherPx, karaoke.isRtl)
                        ?: KaraokeSweepShaderPool(sungColor, unsungColor, sweepFeatherPx, karaoke.isRtl)
                } else {
                    null
                }
                val rubyFeatherPx = rubySweepFeatherPx(sweepFeatherPx)
                val rubySungColor = rubyTintColor(sungColor, RUBY_SUNG_ALPHA_SCALE)
                val rubyUnsungColor = rubyTintColor(unsungColor, RUBY_UNSUNG_ALPHA_SCALE)
                val rubySweepShaderPool = if (sweepShaderPool != null && karaoke != null && karaoke.hasRuby) {
                    sharedSweepShaderCache?.acquirePool(
                        sungColor = rubySungColor, unsungColor = rubyUnsungColor,
                        featherWidthPx = rubyFeatherPx, isRtl = karaoke.isRtl,
                    ) ?: KaraokeSweepShaderPool(rubySungColor, rubyUnsungColor, rubyFeatherPx, karaoke.isRtl)
                } else {
                    null
                }
                val sweepStateScratch = if (sweepShaderPool != null) MutableKaraokeRowSweepState() else null
                val opticalBloomScratch = if (sweepShaderPool != null) MutableKaraokeOpticalBloom() else null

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

                    if (!line.isWordSynced || karaoke == null || karaoke.rows.isEmpty()) {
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
                        if (karaoke != null && karaoke.rows.isNotEmpty()) {
                            drawPreparedLineSolid(karaoke, baseColor = color)
                        } else {
                            fallbackLayout?.let { layoutResult ->
                                drawText(
                                    textLayoutResult = layoutResult,
                                    color = color,
                                    shadow = Shadow.None,
                                )
                            }
                        }
                        return@onDrawBehind
                    }

                    if (!isActive) {
                        val exitFade = (
                            exitSungFadeProviderState.value?.invoke()
                                ?: exitSungFadeState.value
                            ).coerceIn(0f, 1f)
                        if (exitFade <= 0.005f) {
                            drawPreparedLineSolid(
                                prepared = karaoke,
                                baseColor = baseInactive,
                                rubyColor = rubyTintColor(baseInactive, RUBY_UNSUNG_ALPHA_SCALE),
                            )
                        } else {
                            val settledLiftPx =
                                LyricsPhysicsMath.karaokeLiftOffsetDp(1f, safeLiftScale) * this.density
                            val exitingSungColor = lerp(baseInactive, sungColor, exitFade)
                            val posMs = latestPositionProvider() + offsetMs
                            drawPreparedLineExiting(
                                prepared = karaoke,
                                baseInactive = baseInactive,
                                exitingSungColor = exitingSungColor,
                                settledLiftPx = settledLiftPx,
                                exitFade = exitFade,
                                posMs = posMs,
                            )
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
                        rubySungColor = rubySungColor,
                        rubyUnsungColor = rubyUnsungColor,
                        liftScale = safeLiftScale,
                        sweepFeatherPx = sweepFeatherPx,
                        rubyFeatherPx = rubyFeatherPx,
                        glowEnabled = glowEnabled,
                        glowBlurPx = glowBlurPx,
                        sweepShaderPool = sweepShaderPool!!,
                        rubySweepShaderPool = rubySweepShaderPool,
                        sweepStateScratch = sweepStateScratch!!,
                        opticalBloomScratch = opticalBloomScratch!!,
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
    rubySungColor: Color,
    rubyUnsungColor: Color,
    liftScale: Float,
    sweepFeatherPx: Float,
    rubyFeatherPx: Float,
    glowEnabled: Boolean,
    glowBlurPx: Float,
    sweepShaderPool: KaraokeSweepShaderPool,
    rubySweepShaderPool: KaraokeSweepShaderPool?,
    sweepStateScratch: MutableKaraokeRowSweepState,
    opticalBloomScratch: MutableKaraokeOpticalBloom,
) {
    val isRtl = karaoke.isRtl
    val densityFactor = density
    val settledLiftPx = LyricsPhysicsMath.karaokeLiftOffsetDp(1f, liftScale) * densityFactor

    for (row in karaoke.rows) {
        if (positionMs <= row.earliestAnimStartMs) {
            for (word in row.words) {
                drawText(textLayoutResult = word.layout, color = unsungColor, topLeft = Offset(word.x, word.y), shadow = Shadow.None)
                word.ruby?.let { ruby ->
                    drawText(textLayoutResult = ruby.layout, color = rubyUnsungColor, topLeft = Offset(ruby.x, ruby.y), shadow = Shadow.None)
                }
            }
            continue
        }

        val needsProgressSweep = positionMs < row.lastWordEndMs
        val settled = !needsProgressSweep && positionMs >= row.latestLiftSettleMs
        if (settled) {
            for (word in row.words) {
                drawText(textLayoutResult = word.layout, color = sungColor, topLeft = Offset(word.x, word.y + settledLiftPx), shadow = Shadow.None)
                word.ruby?.let { ruby ->
                    drawText(textLayoutResult = ruby.layout, color = rubySungColor, topLeft = Offset(ruby.x, ruby.y + settledLiftPx), shadow = Shadow.None)
                }
            }
            continue
        }

        val sweepState = if (needsProgressSweep) {
            val currentPixelX = resolveRowCurrentSweepPixelX(
                row = row,
                positionMs = positionMs,
                isRtl = isRtl,
            )
            LyricsSweepMath.fillRowSweepState(
                minX = row.minX,
                maxX = row.maxX,
                currentPixelX = currentPixelX,
                featherWidthPx = sweepFeatherPx,
                isRtl = isRtl,
                out = sweepStateScratch,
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
            var hasOpticalBloom = false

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
                    hasOpticalBloom = LyricsSweepMath.fillLongSyllableBloom(
                        wordLeft = word.x,
                        wordTop = word.y + baseLiftPx + sustainFloatPx,
                        wordWidth = word.width,
                        wordHeight = word.height,
                        wordProgress = wordProgress,
                        glowBlurPx = glowBlurPx,
                        out = opticalBloomScratch,
                    )
                }
            }

            val liftDeltaY = baseLiftPx + sustainFloatPx
            val topLeft = Offset(word.x, word.y + liftDeltaY)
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
                    if (hasOpticalBloom) {
                        drawKaraokeOpticalBloom(opticalBloomScratch, UNIT_GAUSSIAN_BLOOM_BRUSH)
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
                    drawKaraokeWordRuby(
                        word = word,
                        positionMs = positionMs,
                        liftDeltaY = liftDeltaY,
                        rubySungColor = rubySungColor,
                        rubyUnsungColor = rubyUnsungColor,
                        rubyFeatherPx = rubyFeatherPx,
                        isRtl = isRtl,
                        rubySweepShaderPool = rubySweepShaderPool,
                    )
                }
            } else {
                if (hasOpticalBloom) {
                    drawKaraokeOpticalBloom(opticalBloomScratch, UNIT_GAUSSIAN_BLOOM_BRUSH)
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
                drawKaraokeWordRuby(
                    word = word,
                    positionMs = positionMs,
                    liftDeltaY = liftDeltaY,
                    rubySungColor = rubySungColor,
                    rubyUnsungColor = rubyUnsungColor,
                    rubyFeatherPx = rubyFeatherPx,
                    isRtl = isRtl,
                    rubySweepShaderPool = rubySweepShaderPool,
                )
            }
        }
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
 * Shared LRU cache of shaped karaoke & plain lyric line layouts scoped to a single lyrics viewport
 * so lines remain pre-measured across scroll recycling and idle pre-warming frames.
 */
@Stable
class LyricsLineLayoutCache(
    private val maxEntries: Int = 192,
) {
    private data class AutospaceKey(
        val text: String,
        val fontSizeRaw: Long,
    )

    private data class KaraokeKey(
        val line: LyricLine,
        val widthPx: Int,
        val isRightAligned: Boolean,
        val style: TextStyle,
        val topHeadroomPx: Float,
        val maxLiftPx: Float,
        val glowOutsetPx: Float,
        val autospaceGapPx: Float,
        val showWordRomanization: Boolean,
    )

    private data class PlainKey(
        val text: String,
        val widthPx: Int,
        val style: TextStyle,
        val hasAutospaced: Boolean,
    )

    private val autospaceCache = object : LinkedHashMap<AutospaceKey, OptionalAutospace>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<AutospaceKey, OptionalAutospace>?): Boolean =
            size > maxEntries
    }

    private val karaokeCache = object : LinkedHashMap<KaraokeKey, PreparedKaraokeLine>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<KaraokeKey, PreparedKaraokeLine>?): Boolean =
            size > maxEntries
    }

    private val plainCache = object : LinkedHashMap<PlainKey, TextLayoutResult>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<PlainKey, TextLayoutResult>?): Boolean =
            size > maxEntries
    }

    @Immutable
    private class OptionalAutospace(val value: AnnotatedString?)

    fun getOrBuildAutospacedText(
        text: String,
        fontSize: androidx.compose.ui.unit.TextUnit,
    ): AnnotatedString? {
        if (text.isEmpty()) return null
        val key = AutospaceKey(text = text, fontSizeRaw = fontSize.value.toBits().toLong())
        val cached = autospaceCache[key]
        if (cached != null) return cached.value
        val built = buildCjkLatinAutospacedText(text, fontSize)
        autospaceCache[key] = OptionalAutospace(built)
        return built
    }

    internal fun getOrMeasureKaraoke(
        line: LyricLine,
        textMeasurer: TextMeasurer,
        textStyle: TextStyle,
        maxWidthPx: Int,
        isRightAligned: Boolean,
        topHeadroomPx: Float,
        maxLiftPx: Float,
        glowOutsetPx: Float,
        autospaceGapPx: Float,
        showWordRomanization: Boolean = false,
    ): PreparedKaraokeLine {
        val normalizedStyle = if (textStyle.color == Color.Unspecified) {
            textStyle
        } else {
            textStyle.copy(color = Color.Unspecified)
        }
        val key = KaraokeKey(
            line = line,
            widthPx = maxWidthPx,
            isRightAligned = isRightAligned,
            style = normalizedStyle,
            topHeadroomPx = topHeadroomPx,
            maxLiftPx = maxLiftPx,
            glowOutsetPx = glowOutsetPx,
            autospaceGapPx = autospaceGapPx,
            showWordRomanization = showWordRomanization,
        )
        return karaokeCache.getOrPut(key) {
            buildPreparedKaraokeLine(
                line = line,
                textMeasurer = textMeasurer,
                textStyle = normalizedStyle,
                maxWidthPx = maxWidthPx.toFloat(),
                isRightAligned = isRightAligned,
                topHeadroomPx = topHeadroomPx,
                maxLiftPx = maxLiftPx,
                glowOutsetPx = glowOutsetPx,
                autospaceGapPx = autospaceGapPx,
                showWordRomanization = showWordRomanization,
            )
        }
    }

    fun getOrMeasurePlain(
        text: String,
        autospacedText: AnnotatedString?,
        textMeasurer: TextMeasurer,
        textStyle: TextStyle,
        maxWidthPx: Int,
    ): TextLayoutResult {
        val normalizedStyle = if (textStyle.color == Color.Unspecified) {
            textStyle
        } else {
            textStyle.copy(color = Color.Unspecified)
        }
        val key = PlainKey(
            text = text,
            widthPx = maxWidthPx,
            style = normalizedStyle,
            hasAutospaced = autospacedText != null,
        )
        return plainCache.getOrPut(key) {
            if (autospacedText != null) {
                textMeasurer.measure(
                    text = autospacedText,
                    style = normalizedStyle,
                    constraints = Constraints(maxWidth = maxWidthPx),
                )
            } else {
                textMeasurer.measure(
                    text = text,
                    style = normalizedStyle,
                    constraints = Constraints(maxWidth = maxWidthPx),
                )
            }
        }
    }

    fun clear() {
        autospaceCache.clear()
        karaokeCache.clear()
        plainCache.clear()
    }
}

/**
 * Shared sweep-shader cache holding at most a handful of pre-compiled 4-slot [KaraokeSweepShaderPool]
 * instances across all lyric rows so scrolling rows reuse shaders with zero allocations.
 */
@Stable
class KaraokeSweepShaderCache {
    private data class PoolKey(
        val sungArgb: Int,
        val unsungArgb: Int,
        val halfFeatherTenthsPx: Int,
        val isRtl: Boolean,
    )

    private val pools = HashMap<PoolKey, KaraokeSweepShaderPool>(8)

    internal fun acquirePool(
        sungColor: Color,
        unsungColor: Color,
        featherWidthPx: Float,
        isRtl: Boolean,
    ): KaraokeSweepShaderPool {
        val safeHalfTenths = (((featherWidthPx.coerceAtLeast(1f)) * 0.5f) * 10f).toInt()
        val key = PoolKey(
            sungArgb = sungColor.toArgb(),
            unsungArgb = unsungColor.toArgb(),
            halfFeatherTenthsPx = safeHalfTenths,
            isRtl = isRtl,
        )
        return pools.getOrPut(key) {
            KaraokeSweepShaderPool(
                sungColor = sungColor,
                unsungColor = unsungColor,
                featherWidthPx = featherWidthPx,
                isRtl = isRtl,
            )
        }
    }

    fun clear() {
        pools.clear()
    }
}

/**
 * Per-style 4-slot shader pool driving the horizontal karaoke progressive wipe:
 * - **API 33+**: AGSL `RuntimeShader` computing exact analytical cubic smoothstep across `featherWidthPx`.
 * - **API 29–32**: Pre-allocated 5-stop smoothstep `LinearGradient` translated via `Matrix.setTranslate`.
 *
 * Rotating across 4 pre-allocated [KaraokeSweepBrush] slots guarantees Android 10–16 HWUI and
 * Compose `AndroidTextPaint` always observe a distinct `ShaderBrush` reference without allocating
 * any objects per frame.
 */
internal class KaraokeSweepShaderPool(
    sungColor: Color,
    unsungColor: Color,
    featherWidthPx: Float,
    isRtl: Boolean,
) {
    private val halfFeatherPx: Float = (featherWidthPx.coerceAtLeast(1f)) * 0.5f
    private val agslSlots: Array<RuntimeShader?> = arrayOfNulls(POOL_SLOT_COUNT)
    private val gradientSlots: Array<LinearGradient?> = arrayOfNulls(POOL_SLOT_COUNT)
    private val brushSlots: Array<KaraokeSweepBrush?> = arrayOfNulls(POOL_SLOT_COUNT)
    private val matrix: Matrix = Matrix()
    private val useAgsl: Boolean
    private var nextSlot: Int = 0

    init {
        var agslReady = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
        if (agslReady && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            for (i in 0 until POOL_SLOT_COUNT) {
                val shader = createConfiguredAgslShader(sungColor, unsungColor, halfFeatherPx, isRtl)
                if (shader == null) {
                    agslReady = false
                    break
                }
                agslSlots[i] = shader
                brushSlots[i] = KaraokeSweepBrush(shader)
            }
        }
        useAgsl = agslReady
        if (!useAgsl) {
            for (i in 0 until POOL_SLOT_COUNT) {
                agslSlots[i] = null
                val grad = createSmoothstepGradient(sungColor, unsungColor, halfFeatherPx, isRtl)
                gradientSlots[i] = grad
                brushSlots[i] = KaraokeSweepBrush(grad)
            }
        }
    }

    fun acquireBrush(localCenterX: Float): ShaderBrush {
        val slot = nextSlot
        nextSlot = (slot + 1) and (POOL_SLOT_COUNT - 1)
        if (useAgsl && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            agslSlots[slot]?.setFloatUniform("uCenter", localCenterX)
        } else {
            gradientSlots[slot]?.let { grad ->
                matrix.setTranslate(localCenterX, 0f)
                grad.setLocalMatrix(matrix)
            }
        }
        return brushSlots[slot]!!
    }

    private companion object {
        private const val POOL_SLOT_COUNT = 4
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

private class KaraokeSweepBrush(
    private val shader: Shader,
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
