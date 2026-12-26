package com.amplayer.navidrome.core.lyrics.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.EaseInOut
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextMotion
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.amplayer.navidrome.core.designsystem.components.rememberAmHaptics
import com.amplayer.navidrome.core.designsystem.theme.LocalAmCustomFontFamily
import com.amplayer.navidrome.core.lyrics.physics.LyricsDepthBlurPool
import com.amplayer.navidrome.core.lyrics.physics.LyricsPhysicsMath
import com.amplayer.navidrome.core.model.LyricLine
import com.amplayer.navidrome.core.model.VoiceAgent
import kotlin.math.roundToInt

/**
 * Single Live Lyrics line row:
 * - Scale `0.975f <-> 1.00f`, strictly left-anchored (`TransformOrigin(0f, 0.5f)`) for LTR or
 *   right-anchored (`TransformOrigin(1f, 0.5f)`) for secondary duet / RTL lines.
 * - Density-scaled depth-of-field blur (capped at `18px` across `1.5px` quantized `TileMode.Clamp`
 *   RenderEffect slots) and calibrated `BlendMode.Plus` hollow-to-solid alpha ladder with asymmetric timing:
 *   focus-slot arrival sharpens smoothly (`320ms EaseInOut`), exiting active dims & blurs rapidly
 *   (`150ms`), and manual drag clears blur to `0dp` immediately while lifting inactive lines uniformly
 *   to `0.42f`.
 * - Internal `28dp` horizontal and `14dp` vertical padding inside the row layer (with zero outer
 *   shape clipping) ensures sustained syllable optical blooms and hardware blur RenderNodes never
 *   encounter hard rectangular edges.
 * - Animated background vocals (`~64%` font scale, `260ms` expand / `200ms` collapse, `0dp` blur
 *   when parent active, subordinate `0.18 -> 0.56` Plus luminance), plus expandable romanization &
 *   bilingual translation, tap-to-seek and long-press share.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun LyricsLineRow(
    rowIndex: Int,
    isFocused: Boolean,
    distanceFromFocus: Int,
    line: LyricLine,
    isSynced: Boolean,
    isPlaying: Boolean,
    isBrowsing: Boolean,
    isManualScrolling: Boolean,
    animationsDisabled: Boolean,
    showTranslation: Boolean,
    showRomanization: Boolean,
    offsetMs: Long,
    positionProvider: PositionProvider,
    redrawSignal: Long,
    blurPool: LyricsDepthBlurPool,
    onLineClick: (LyricLine) -> Unit,
    onLineLongClick: (Int, LyricLine) -> Unit,
    modifier: Modifier = Modifier,
    isExpandedLayout: Boolean = false,
    signedDistanceFromFocus: Int = distanceFromFocus,
    redrawSignalProvider: (() -> Long)? = null,
    viewportWidthPx: Int = 0,
    browsingInactiveAlphaProvider: (() -> Float)? = null,
    sharedTextMeasurer: TextMeasurer? = null,
    layoutCache: LyricsLineLayoutCache? = null,
    sharedSweepShaderCache: KaraokeSweepShaderCache? = null,
    inactiveLineBlurEnabled: Boolean = true,
    isStarted: Boolean? = null,
) {
    if (line.isInterlude) {
        InterludeDotsRow(
            line = line,
            isActive = isSynced && isFocused,
            isPlaying = isPlaying,
            positionProvider = positionProvider,
            offsetMs = offsetMs,
            redrawSignalProvider = redrawSignalProvider,
            isStartedOverride = isStarted,
            animationsDisabledOverride = animationsDisabled,
            modifier = modifier.padding(
                horizontal = (LyricsPhysicsMath.LYRICS_ROW_HORIZONTAL_PADDING_DP + 4f).dp,
            ),
        )
        return
    }

    val density = LocalDensity.current
    val haptics = rememberAmHaptics()
    val interactionSource = remember { MutableInteractionSource() }

    val isSecondary = line.voiceAgent == VoiceAgent.SECONDARY
    val isLineRtl = remember(line) {
        containsRtlCharacters(line.text) || line.words.any { containsRtlCharacters(it.text) }
    }
    val isVisualRightAligned = remember(isSecondary, isLineRtl) {
        if (isSecondary) !isLineRtl else isLineRtl
    }
    val horizontalAlignment = if (isVisualRightAligned) Alignment.End else Alignment.Start
    val textAlign = if (isVisualRightAligned) TextAlign.End else TextAlign.Start
    val rowTransformOrigin = if (isVisualRightAligned) {
        TransformOrigin(1f, 0.5f)
    } else {
        TransformOrigin(0f, 0.5f)
    }

    var previousFocused by remember { mutableStateOf(isFocused) }
    val wasFocused = previousFocused
    SideEffect {
        previousFocused = isFocused
    }

    val effectiveFocused = !isSynced || isFocused
    val targetScale = LyricsPhysicsMath.targetLineScale(effectiveFocused)
    val scaleState = animateFloatAsState(
        targetValue = targetScale,
        animationSpec = when {
            animationsDisabled -> snap()
            effectiveFocused -> spring(
                dampingRatio = LyricsPhysicsMath.FOCUS_IN_SCALE_DAMPING_RATIO,
                stiffness = LyricsPhysicsMath.FOCUS_IN_SCALE_STIFFNESS,
                visibilityThreshold = 0.0005f,
            )
            else -> spring(
                dampingRatio = LyricsPhysicsMath.FOCUS_OUT_SCALE_DAMPING_RATIO,
                stiffness = LyricsPhysicsMath.FOCUS_OUT_SCALE_STIFFNESS,
                visibilityThreshold = 0.0005f,
            )
        },
        label = "lyricsRowScale",
    )

    val clearBlurImmediately = isBrowsing || isManualScrolling || !inactiveLineBlurEnabled
    val targetBlurRadiusPx = LyricsPhysicsMath.targetRenderBlurRadiusPx(
        isSynced = isSynced,
        isFocused = isFocused,
        clearBlurImmediately = isBrowsing || isManualScrolling,
        signedDistance = signedDistanceFromFocus,
        density = density.density,
        inactiveLineBlurEnabled = inactiveLineBlurEnabled,
    )
    val blurDurationMs = LyricsPhysicsMath.effectiveBlurTransitionDurationMs(
        wasFocused = wasFocused,
        isFocused = isFocused,
        isBrowsing = clearBlurImmediately,
        signedDistance = signedDistanceFromFocus,
    )
    val blurRadiusState = animateFloatAsState(
        targetValue = targetBlurRadiusPx,
        animationSpec = if (animationsDisabled || blurDurationMs <= 0) {
            snap()
        } else {
            tween(
                durationMillis = blurDurationMs,
                easing = EaseInOut,
            )
        },
        label = "lyricsRowBlur",
    )

    val targetDistanceAlpha = if (!isSynced) {
        LyricsPhysicsMath.ACTIVE_LINE_LUMINANCE
    } else {
        LyricsPhysicsMath.targetRowDepthAlpha(
            isFocused = isFocused,
            isBrowsing = isBrowsing,
            signedDistance = signedDistanceFromFocus,
        )
    }
    val alphaDurationMs = LyricsPhysicsMath.alphaTransitionDurationMs(
        wasFocused = wasFocused,
        isFocused = isFocused,
        isBrowsing = isBrowsing,
        signedDistance = signedDistanceFromFocus,
    )
    val distanceAlphaState = animateFloatAsState(
        targetValue = targetDistanceAlpha,
        animationSpec = if (animationsDisabled || alphaDurationMs <= 0) {
            snap()
        } else {
            tween(
                durationMillis = alphaDurationMs,
                easing = EaseInOut,
            )
        },
        label = "lyricsRowDistanceAlpha",
    )

    val isPastLine = isSynced && !isFocused && signedDistanceFromFocus < 0
    val inactiveAlphaProvider: () -> Float = if (browsingInactiveAlphaProvider != null) {
        browsingInactiveAlphaProvider
    } else {
        val targetInactiveBaseAlpha = when {
            !isSynced -> LyricsPhysicsMath.ACTIVE_LINE_LUMINANCE
            isBrowsing -> LyricsPhysicsMath.BROWSING_INACTIVE_LINE_LUMINANCE
            else -> LyricsPhysicsMath.KARAOKE_INACTIVE_ALPHA
        }
        val inactiveBaseAlphaState = animateFloatAsState(
            targetValue = targetInactiveBaseAlpha,
            animationSpec = if (animationsDisabled) {
                snap()
            } else {
                tween(
                    durationMillis = LyricsPhysicsMath.BLUR_EXIT_DURATION_MS,
                    easing = EaseInOut,
                )
            },
            label = "lyricsRowInactiveBaseAlpha",
        )
        remember(inactiveBaseAlphaState) { { inactiveBaseAlphaState.value } }
    }

    val exitSungFadeProvider: (() -> Float)?
    val lineSyncHighlightProvider: (() -> Float)?
    if (line.isWordSynced) {
        val exitSungFadeState = animateFloatAsState(
            targetValue = if (isSynced && isFocused) 1f else 0f,
            animationSpec = when {
                animationsDisabled -> snap()
                isSynced && isFocused -> snap()
                isPastLine -> tween(
                    durationMillis = LyricsPhysicsMath.BLUR_EXIT_DURATION_MS,
                    easing = EaseInOut,
                )
                else -> snap()
            },
            label = "lyricsRowExitSungFade",
        )
        exitSungFadeProvider = remember(exitSungFadeState) { { exitSungFadeState.value } }
        lineSyncHighlightProvider = null
    } else {
        val lineSyncHighlightState = animateFloatAsState(
            targetValue = if (!isSynced || isFocused) 1f else 0f,
            animationSpec = when {
                animationsDisabled || !isSynced -> snap()
                isFocused -> tween(
                    durationMillis = LyricsPhysicsMath.BLUR_SHARPEN_DURATION_MS,
                    easing = EaseInOut,
                )
                isPastLine || wasFocused -> tween(
                    durationMillis = LyricsPhysicsMath.BLUR_EXIT_DURATION_MS,
                    easing = EaseInOut,
                )
                else -> snap()
            },
            label = "lyricsRowLineSyncHighlight",
        )
        exitSungFadeProvider = null
        lineSyncHighlightProvider = remember(lineSyncHighlightState) { { lineSyncHighlightState.value } }
    }

    val lyricsFontFamily = LocalAmCustomFontFamily.current ?: FontFamily.Default
    val mainFontSize = if (isExpandedLayout) 34.sp else 29.sp
    val bgFontSize = (mainFontSize.value * LyricsPhysicsMath.BG_VOCAL_FONT_SCALE).sp
    val mainStyle = remember(mainFontSize, textAlign, lyricsFontFamily) {
        createMainLyricsTextStyle(
            fontFamily = lyricsFontFamily,
            fontSize = mainFontSize,
            textAlign = textAlign,
        )
    }
    val bgStyle = remember(bgFontSize, textAlign, lyricsFontFamily) {
        createBgLyricsTextStyle(
            fontFamily = lyricsFontFamily,
            fontSize = bgFontSize,
            textAlign = textAlign,
        )
    }
    val romanStyle = remember(textAlign, lyricsFontFamily) {
        TextStyle(
            fontFamily = lyricsFontFamily,
            fontWeight = FontWeight.Medium,
            fontSize = 13.sp,
            lineHeight = 1.2.em,
            textAlign = textAlign,
            textMotion = TextMotion.Static,
            lineBreak = LyricsWordLineBreak,
            hyphens = Hyphens.None,
        )
    }
    val translationStyle = remember(textAlign, lyricsFontFamily) {
        TextStyle(
            fontFamily = lyricsFontFamily,
            fontWeight = FontWeight.SemiBold,
            fontSize = 17.sp,
            lineHeight = 1.25.em,
            textAlign = textAlign,
            textMotion = TextMotion.Static,
            lineBreak = LyricsWordLineBreak,
            hyphens = Hyphens.None,
        )
    }

    val widthFraction = if (isSecondary) 0.86f else 0.92f
    val knownContentMaxWidthPx = if (viewportWidthPx > 0) {
        val sidePadPx = with(density) { LyricsPhysicsMath.LYRICS_ROW_HORIZONTAL_PADDING_DP.dp.roundToPx() }
        val innerWidthPx = (viewportWidthPx - sidePadPx * 2).coerceAtLeast(1)
        (innerWidthPx * widthFraction).roundToInt().coerceAtLeast(1)
    } else {
        0
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .graphicsLayer {
                val scale = scaleState.value
                transformOrigin = rowTransformOrigin
                scaleX = scale
                scaleY = scale
                alpha = distanceAlphaState.value
                // Parent LazyColumn already blends the entire lyrics layer onto the fluid
                // background with Offscreen + BlendMode.Plus; using Auto + SrcOver here avoids
                // allocating a redundant per-frame offscreen FBO on the active sweeping line
                // while preserving HWUI cached blurred RenderNodes on inactive depth-blurred rows.
                blendMode = BlendMode.SrcOver
                compositingStrategy = CompositingStrategy.Auto
                renderEffect = if (inactiveLineBlurEnabled) {
                    blurPool.blurEffectForRenderRadiusPx(
                        radiusPx = blurRadiusState.value,
                        signedDistance = signedDistanceFromFocus,
                    )
                } else {
                    null
                }
            }
            .combinedClickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = {
                    if (isSynced) {
                        haptics.segmentTick()
                        onLineClick(line)
                    }
                },
                onLongClick = {
                    haptics.longPress()
                    onLineLongClick(rowIndex, line)
                },
            )
            .padding(
                horizontal = LyricsPhysicsMath.LYRICS_ROW_HORIZONTAL_PADDING_DP.dp,
                vertical = LyricsPhysicsMath.LYRICS_ROW_VERTICAL_PADDING_DP.dp,
            )
            .semantics {
                stateDescription = if (isSynced && isFocused) "active" else "inactive"
            }
            .testTag("lyrics_line_$rowIndex"),
        contentAlignment = if (isVisualRightAligned) Alignment.CenterEnd else Alignment.CenterStart,
    ) {
        if (knownContentMaxWidthPx > 0) {
            Box(
                modifier = Modifier.fillMaxWidth(widthFraction),
            ) {
                LyricsRowBodyColumn(
                    rowIndex = rowIndex,
                    line = line,
                    isSynced = isSynced,
                    isFocused = isFocused,
                    isPlaying = isPlaying,
                    isBrowsing = isBrowsing,
                    animationsDisabled = animationsDisabled,
                    showTranslation = showTranslation,
                    showRomanization = showRomanization,
                    offsetMs = offsetMs,
                    positionProvider = positionProvider,
                    redrawSignal = redrawSignal,
                    redrawSignalProvider = redrawSignalProvider,
                    horizontalAlignment = horizontalAlignment,
                    isVisualRightAligned = isVisualRightAligned,
                    maxWidthPx = knownContentMaxWidthPx,
                    mainStyle = mainStyle,
                    bgStyle = bgStyle,
                    romanStyle = romanStyle,
                    translationStyle = translationStyle,
                    inactiveAlphaProvider = inactiveAlphaProvider,
                    exitSungFadeProvider = exitSungFadeProvider,
                    lineSyncHighlightProvider = lineSyncHighlightProvider,
                    sharedTextMeasurer = sharedTextMeasurer,
                    layoutCache = layoutCache,
                    sharedSweepShaderCache = sharedSweepShaderCache,
                    isStarted = isStarted,
                )
            }
        } else {
            BoxWithConstraints(
                modifier = Modifier.fillMaxWidth(widthFraction),
            ) {
                val maxWidthPx = if (constraints.hasBoundedWidth) {
                    constraints.maxWidth
                } else {
                    with(density) { maxWidth.roundToPx() }
                }
                LyricsRowBodyColumn(
                    rowIndex = rowIndex,
                    line = line,
                    isSynced = isSynced,
                    isFocused = isFocused,
                    isPlaying = isPlaying,
                    isBrowsing = isBrowsing,
                    animationsDisabled = animationsDisabled,
                    showTranslation = showTranslation,
                    showRomanization = showRomanization,
                    offsetMs = offsetMs,
                    positionProvider = positionProvider,
                    redrawSignal = redrawSignal,
                    redrawSignalProvider = redrawSignalProvider,
                    horizontalAlignment = horizontalAlignment,
                    isVisualRightAligned = isVisualRightAligned,
                    maxWidthPx = maxWidthPx,
                    mainStyle = mainStyle,
                    bgStyle = bgStyle,
                    romanStyle = romanStyle,
                    translationStyle = translationStyle,
                    inactiveAlphaProvider = inactiveAlphaProvider,
                    exitSungFadeProvider = exitSungFadeProvider,
                    lineSyncHighlightProvider = lineSyncHighlightProvider,
                    sharedTextMeasurer = sharedTextMeasurer,
                    layoutCache = layoutCache,
                    sharedSweepShaderCache = sharedSweepShaderCache,
                    isStarted = isStarted,
                )
            }
        }
    }
}

@Composable
private fun LyricsRowBodyColumn(
    rowIndex: Int,
    line: LyricLine,
    isSynced: Boolean,
    isFocused: Boolean,
    isPlaying: Boolean,
    isBrowsing: Boolean,
    animationsDisabled: Boolean,
    showTranslation: Boolean,
    showRomanization: Boolean,
    offsetMs: Long,
    positionProvider: PositionProvider,
    redrawSignal: Long,
    redrawSignalProvider: (() -> Long)?,
    horizontalAlignment: Alignment.Horizontal,
    isVisualRightAligned: Boolean,
    maxWidthPx: Int,
    mainStyle: TextStyle,
    bgStyle: TextStyle,
    romanStyle: TextStyle,
    translationStyle: TextStyle,
    inactiveAlphaProvider: () -> Float,
    exitSungFadeProvider: (() -> Float)?,
    lineSyncHighlightProvider: (() -> Float)?,
    sharedTextMeasurer: TextMeasurer?,
    layoutCache: LyricsLineLayoutCache?,
    sharedSweepShaderCache: KaraokeSweepShaderCache?,
    isStarted: Boolean?,
) {
    CompositionLocalProvider(LocalLyricsShowRomanization provides showRomanization) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = horizontalAlignment,
    ) {
        AnimatedVisibility(
            visible = showRomanization && !line.romanization.isNullOrBlank() && !line.hasWordRomanization,
            enter = expandVertically(animationSpec = spring(dampingRatio = 0.85f, stiffness = 300f)) + fadeIn(),
            exit = shrinkVertically(animationSpec = spring(dampingRatio = 0.85f, stiffness = 300f)) + fadeOut(),
        ) {
            val targetRomanAlpha = when {
                !isSynced -> 0.56f
                isFocused -> 0.46f
                isBrowsing -> 0.32f
                else -> 0.20f
            }
            val romanAlphaState = animateFloatAsState(
                targetValue = targetRomanAlpha,
                animationSpec = if (animationsDisabled) {
                    snap()
                } else {
                    tween(
                        durationMillis = if (isFocused) {
                            LyricsPhysicsMath.BLUR_SHARPEN_DURATION_MS
                        } else {
                            LyricsPhysicsMath.BLUR_EXIT_DURATION_MS
                        },
                        easing = if (isFocused) LinearOutSlowInEasing else EaseInOut,
                    )
                },
                label = "lyricsRowRomanAlpha",
            )
            Text(
                text = line.romanization.orEmpty(),
                style = romanStyle,
                color = Color.White,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 4.dp)
                    .graphicsLayer { alpha = romanAlphaState.value }
                    .testTag("lyrics_roman_$rowIndex"),
            )
        }

        KaraokeWordText(
            line = line,
            isActive = isSynced && isFocused,
            isPlaying = isPlaying,
            positionProvider = positionProvider,
            offsetMs = offsetMs,
            textStyle = mainStyle,
            inactiveColor = Color.White.copy(alpha = LyricsPhysicsMath.KARAOKE_INACTIVE_ALPHA),
            inactiveAlphaProvider = inactiveAlphaProvider,
            exitSungFadeProvider = exitSungFadeProvider,
            lineSyncHighlightProvider = lineSyncHighlightProvider,
            maxWidthPx = maxWidthPx,
            isRightAligned = isVisualRightAligned,
            redrawSignal = redrawSignal,
            redrawSignalProvider = redrawSignalProvider,
            sharedTextMeasurer = sharedTextMeasurer,
            layoutCache = layoutCache,
            sharedSweepShaderCache = sharedSweepShaderCache,
            isStartedOverride = isStarted,
            animationsDisabledOverride = animationsDisabled,
        )

        if (line.backgroundLines.isNotEmpty()) {
            AnimatedVisibility(
                visible = !isSynced || isFocused,
                enter = if (animationsDisabled) {
                    expandVertically(animationSpec = snap()) + fadeIn(animationSpec = snap())
                } else {
                    expandVertically(
                        animationSpec = tween(
                            durationMillis = LyricsPhysicsMath.BG_VOCAL_EXPAND_DURATION_MS,
                            easing = LinearOutSlowInEasing,
                        ),
                    ) + fadeIn(
                        animationSpec = tween(
                            durationMillis = LyricsPhysicsMath.BG_VOCAL_EXPAND_DURATION_MS,
                            easing = LinearOutSlowInEasing,
                        ),
                    )
                },
                exit = if (animationsDisabled) {
                    shrinkVertically(animationSpec = snap()) + fadeOut(animationSpec = snap())
                } else {
                    shrinkVertically(
                        animationSpec = tween(
                            durationMillis = LyricsPhysicsMath.BG_VOCAL_COLLAPSE_DURATION_MS,
                            easing = EaseInOut,
                        ),
                    ) + fadeOut(
                        animationSpec = tween(
                            durationMillis = LyricsPhysicsMath.BG_VOCAL_COLLAPSE_DURATION_MS,
                            easing = EaseInOut,
                        ),
                    )
                },
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = horizontalAlignment,
                ) {
                    Spacer(modifier = Modifier.height(12.dp))
                    for (bgLine in line.backgroundLines) {
                        KaraokeWordText(
                            line = bgLine,
                            isActive = isSynced && isFocused,
                            isPlaying = isPlaying,
                            positionProvider = positionProvider,
                            offsetMs = offsetMs,
                            textStyle = bgStyle,
                            sungColor = Color.White.copy(alpha = LyricsPhysicsMath.BG_VOCAL_SUNG_ALPHA),
                            unsungColor = Color.White.copy(alpha = LyricsPhysicsMath.BG_VOCAL_UNSUNG_ALPHA),
                            inactiveColor = Color.White.copy(alpha = LyricsPhysicsMath.BG_VOCAL_UNSUNG_ALPHA),
                            isTimedSubLine = isSynced,
                            maxWidthPx = maxWidthPx,
                            isRightAligned = isVisualRightAligned,
                            redrawSignal = redrawSignal,
                            redrawSignalProvider = redrawSignalProvider,
                            liftScale = LyricsPhysicsMath.BG_VOCAL_LIFT_SCALE,
                            glowEnabled = false,
                            sharedTextMeasurer = sharedTextMeasurer,
                            layoutCache = layoutCache,
                            sharedSweepShaderCache = sharedSweepShaderCache,
                            isStartedOverride = isStarted,
                            animationsDisabledOverride = animationsDisabled,
                        )
                    }
                }
            }
        }

        AnimatedVisibility(
            visible = showTranslation && !line.translation.isNullOrBlank(),
            enter = expandVertically(animationSpec = spring(dampingRatio = 0.85f, stiffness = 300f)) + fadeIn(),
            exit = shrinkVertically(animationSpec = spring(dampingRatio = 0.85f, stiffness = 300f)) + fadeOut(),
        ) {
            val targetTranslationAlpha = when {
                !isSynced -> 0.52f
                isFocused -> 0.44f
                isBrowsing -> 0.30f
                else -> 0.20f
            }
            val translationAlphaState = animateFloatAsState(
                targetValue = targetTranslationAlpha,
                animationSpec = if (animationsDisabled) {
                    snap()
                } else {
                    tween(
                        durationMillis = if (isFocused) {
                            LyricsPhysicsMath.BLUR_SHARPEN_DURATION_MS
                        } else {
                            LyricsPhysicsMath.BLUR_EXIT_DURATION_MS
                        },
                        easing = if (isFocused) LinearOutSlowInEasing else EaseInOut,
                    )
                },
                label = "lyricsRowTranslationAlpha",
            )
            val translationRaw = line.translation.orEmpty()
            val autospacedTranslation = remember(translationRaw, translationStyle.fontSize, layoutCache) {
                if (translationRaw.isEmpty()) {
                    null
                } else {
                    layoutCache?.getOrBuildAutospacedText(translationRaw, translationStyle.fontSize)
                        ?: buildCjkLatinAutospacedText(translationRaw, translationStyle.fontSize)
                }
            }
            val translationModifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp)
                .graphicsLayer { alpha = translationAlphaState.value }
                .testTag("lyrics_translation_$rowIndex")
            if (autospacedTranslation != null) {
                Text(
                    text = autospacedTranslation, style = translationStyle, color = Color.White, modifier = translationModifier,
                )
            } else {
                Text(
                    text = translationRaw,
                    style = translationStyle,
                    color = Color.White,
                    modifier = translationModifier,
                )
            }
        }
    }
    }
}

internal fun createMainLyricsTextStyle(
    fontFamily: FontFamily,
    fontSize: TextUnit,
    textAlign: TextAlign,
): TextStyle = TextStyle(
    fontFamily = fontFamily,
    fontWeight = FontWeight.Bold,
    fontSize = fontSize,
    lineHeight = 1.22.em,
    letterSpacing = (-0.2).sp,
    textAlign = textAlign,
    textMotion = TextMotion.Animated,
    lineBreak = LyricsWordLineBreak,
    hyphens = Hyphens.None,
)

internal fun createBgLyricsTextStyle(
    fontFamily: FontFamily,
    fontSize: TextUnit,
    textAlign: TextAlign,
): TextStyle = TextStyle(
    fontFamily = fontFamily,
    fontWeight = FontWeight.SemiBold,
    fontSize = fontSize,
    lineHeight = 1.22.em,
    letterSpacing = (-0.15).sp,
    textAlign = textAlign,
    textMotion = TextMotion.Animated,
    lineBreak = LyricsWordLineBreak,
    hyphens = Hyphens.None,
)
