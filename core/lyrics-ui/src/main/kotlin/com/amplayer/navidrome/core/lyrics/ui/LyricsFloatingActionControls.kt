package com.amplayer.navidrome.core.lyrics.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.designsystem.automation.AutomationTargetHookSpec
import com.amplayer.navidrome.core.designsystem.automation.automationTargetHook
import com.amplayer.navidrome.core.designsystem.components.rememberAmHaptics
import com.amplayer.navidrome.core.liquidglass.components.liquidInteractiveGlass
import com.amplayer.navidrome.core.model.LyricsTrack
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import ui.feice.mochi.effect.content.mochiBounce

/**
 * Visibility state for the translation and pronunciation/romanization toggle buttons based on
 * whether the currently loaded [LyricsTrack] actually provides non-blank translation / phonetic
 * annotations.
 */
@Immutable
data class LyricsBilingualButtonsVisibility(
    val showTranslationButton: Boolean,
    val showRomanizationButton: Boolean,
) {
    val hasAnyButton: Boolean
        get() = showTranslationButton || showRomanizationButton
}

/**
 * Visual color & backing recipe for a single lyrics floating toggle button.
 *
 * - Inactive: transparent background (no circular frame or shadow) with translucent white glyphs
 *   matching the inactive Now Playing bottom-dock lyrics/queue icons.
 * - Active: translucent white circular disc with inverted dark glyphs matching the active
 *   bottom-left lyrics toggle button.
 */
@Immutable
internal data class LyricsFloatingButtonStyle(
    val containerColor: Color,
    val iconTint: Color,
    val showCircularBacking: Boolean,
)

/**
 * Pure Kotlin geometry, styling, and visibility-gating rules for the paired circular floating
 * translation & pronunciation buttons docked above the Now Playing progress scrubber.
 */
object LyricsFloatingActionMath {
    const val FLOATING_BUTTON_SIZE_DP: Float = 38f
    const val FLOATING_ICON_SIZE_DP: Float = 26.5f
    const val FLOATING_HORIZONTAL_PADDING_DP: Float = 26f
    const val FLOATING_DEFAULT_BOTTOM_PADDING_DP: Float = 16f
    const val INTERACTIVE_ALPHA_THRESHOLD: Float = 0.05f
    const val TAP_EXCLUSION_SLOP_DP: Float = 8f

    // Use white@0f (not black@0f) for inactive container so active/inactive spring transitions
    // interpolate purely in white alpha without passing through a dark grey intermediate frame.
    internal val INACTIVE_CONTAINER_COLOR: Color = Color.White.copy(alpha = 0f)
    internal val ACTIVE_CONTAINER_COLOR: Color = Color.White.copy(alpha = 0.78f)
    internal val INACTIVE_ICON_TINT: Color = Color.White.copy(alpha = 0.62f)
    internal val ACTIVE_ICON_TINT: Color = Color(0xFF1A1E24).copy(alpha = 0.90f)

    internal fun resolveButtonStyle(active: Boolean): LyricsFloatingButtonStyle =
        if (active) {
            LyricsFloatingButtonStyle(
                containerColor = ACTIVE_CONTAINER_COLOR,
                iconTint = ACTIVE_ICON_TINT,
                showCircularBacking = true,
            )
        } else {
            LyricsFloatingButtonStyle(
                containerColor = INACTIVE_CONTAINER_COLOR,
                iconTint = INACTIVE_ICON_TINT,
                showCircularBacking = false,
            )
        }

    /** Clamps raw floating overlay alpha into `[0f, 1f]`, treating non-finite values as hidden. */
    fun sanitizeAlpha(rawAlpha: Float): Float =
        if (rawAlpha.isFinite()) rawAlpha.coerceIn(0f, 1f) else 0f

    /** Returns `true` only when the overlay is sufficiently visible to accept touch input. */
    fun isInteractive(rawAlpha: Float): Boolean =
        sanitizeAlpha(rawAlpha) > INTERACTIVE_ALPHA_THRESHOLD

    /**
     * Resolves which translation / pronunciation toggle buttons should be rendered for [track].
     * Each button is shown only when a non-empty track provides at least one line with non-blank
     * content for that annotation channel.
     */
    fun resolveButtonsVisibility(track: LyricsTrack?): LyricsBilingualButtonsVisibility =
        resolveButtonsVisibility(
            hasLyricsTrack = track != null && !track.isEmpty,
            hasTranslation = track?.hasTranslation == true,
            hasRomanization = track?.hasRomanization == true,
        )

    /**
     * Resolves button visibility from precomputed track presence and channel availability flags.
     */
    fun resolveButtonsVisibility(
        hasLyricsTrack: Boolean,
        hasTranslation: Boolean,
        hasRomanization: Boolean,
    ): LyricsBilingualButtonsVisibility {
        if (!hasLyricsTrack) {
            return LyricsBilingualButtonsVisibility(
                showTranslationButton = false,
                showRomanizationButton = false,
            )
        }
        return LyricsBilingualButtonsVisibility(
            showTranslationButton = hasTranslation,
            showRomanizationButton = hasRomanization,
        )
    }

    /**
     * Checks whether a pointer-down position in the lyrics viewport belongs to an interactive
     * floating action button and must therefore be excluded from lower-half auto-hide taps.
     */
    fun isPointInsideFloatingButtons(
        point: Offset,
        alpha: Float,
        translationBounds: Rect?,
        romanizationBounds: Rect?,
        slopPx: Float,
    ): Boolean {
        if (!isInteractive(alpha)) return false
        val safeSlop = if (slopPx.isFinite()) slopPx.coerceAtLeast(0f) else 0f
        val inTranslation = translationBounds?.inflate(safeSlop)?.contains(point) == true
        val inRomanization = romanizationBounds?.inflate(safeSlop)?.contains(point) == true
        return inTranslation || inRomanization
    }
}

/**
 * Symmetrical circular floating action row docked above the playback scrubber:
 * - Left: Translation display toggle (`A / 文` overlapping speech bubbles), rendered only when
 *   the current lyrics track contains translation text.
 * - Right: Pronunciation / romanization display toggle (`ā` phonetic speech bubble + sound waves),
 *   rendered only when the current lyrics track contains pronunciation/romanization text.
 *
 * Reads [alphaProvider] solely in `graphicsLayer` and a thresholded `derivedStateOf` so 120Hz
 * auto-hide fades incur zero per-frame recomposition while disabling clicks when hidden.
 */
@Composable
internal fun LyricsFloatingActionBar(
    showTranslation: Boolean,
    showRomanization: Boolean,
    visibility: LyricsBilingualButtonsVisibility,
    alphaProvider: () -> Float,
    onToggleTranslation: () -> Unit,
    onToggleRomanization: () -> Unit,
    onTranslationButtonPositioned: (LayoutCoordinates) -> Unit,
    onRomanizationButtonPositioned: (LayoutCoordinates) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!visibility.hasAnyButton) return

    val latestAlphaProvider by rememberUpdatedState(alphaProvider)
    val isInteractive by remember {
        derivedStateOf { LyricsFloatingActionMath.isInteractive(latestAlphaProvider()) }
    }

    Row(
        modifier = modifier.graphicsLayer {
            alpha = LyricsFloatingActionMath.sanitizeAlpha(latestAlphaProvider())
        },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (visibility.showTranslationButton) {
            LyricsFloatingCircleButton(
                active = showTranslation, enabled = isInteractive,
                contentDescription = androidx.compose.ui.res.stringResource(
                    if (showTranslation) R.string.lyrics_hide_translation else R.string.lyrics_show_translation,
                ),
                stateDescriptionText = null, testTag = "lyrics_toggle_translation",
                automationTargetId = "player.lyrics.toggle_translation",
                onAutomationClick = onToggleTranslation,
                onClick = { if (LyricsFloatingActionMath.isInteractive(latestAlphaProvider())) onToggleTranslation() },
                modifier = Modifier.onGloballyPositioned(onTranslationButtonPositioned),
            ) { iconTint ->
                LyricsTranslationIcon(tint = iconTint, modifier = Modifier.size(LyricsFloatingActionMath.FLOATING_ICON_SIZE_DP.dp))
            }
        }

        Spacer(modifier = Modifier.weight(1f))

        if (visibility.showRomanizationButton) {
            LyricsFloatingCircleButton(
                active = showRomanization, enabled = isInteractive,
                contentDescription = androidx.compose.ui.res.stringResource(
                    if (showRomanization) R.string.lyrics_hide_romanization else R.string.lyrics_show_romanization,
                ),
                stateDescriptionText = null, testTag = "lyrics_toggle_romanization",
                automationTargetId = "player.lyrics.toggle_romanization",
                onAutomationClick = onToggleRomanization,
                onClick = { if (LyricsFloatingActionMath.isInteractive(latestAlphaProvider())) onToggleRomanization() },
                modifier = Modifier.onGloballyPositioned(onRomanizationButtonPositioned),
            ) { iconTint ->
                LyricsPronunciationIcon(tint = iconTint, modifier = Modifier.size(LyricsFloatingActionMath.FLOATING_ICON_SIZE_DP.dp))
            }
        }
    }
}

@Composable
private fun LyricsFloatingCircleButton(
    active: Boolean,
    enabled: Boolean,
    contentDescription: String,
    stateDescriptionText: String?,
    testTag: String,
    automationTargetId: String,
    onAutomationClick: () -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    iconContent: @Composable (Color) -> Unit,
) {
    val haptics = rememberAmHaptics()
    val stateSpring = remember { spring<Color>(dampingRatio = 0.85f, stiffness = 420f) }
    val targetStyle = LyricsFloatingActionMath.resolveButtonStyle(active)
    val containerColor by animateColorAsState(targetStyle.containerColor, stateSpring, label = "lyrics_floating_btn_bg")
    val iconTint by animateColorAsState(targetStyle.iconTint, stateSpring, label = "lyrics_floating_btn_icon")
    val visibilityHint = if (enabled) "visible" else "immersive_hidden"

    Box(
        modifier = modifier
            .size(LyricsFloatingActionMath.FLOATING_BUTTON_SIZE_DP.dp)
            .testTag(testTag)
            .automationTargetHook(
                AutomationTargetHookSpec(
                    id = automationTargetId, role = "switch", label = contentDescription,
                    enabled = true, checked = active, value = visibilityHint, onClick = onAutomationClick,
                ),
            )
            .semantics {
                selected = active
                if (stateDescriptionText != null) stateDescription = stateDescriptionText
            }
            .liquidInteractiveGlass(
                onClick = { haptics.tick(); onClick() }, shape = CircleShape, enabled = enabled,
                allowVerticalScrollYield = false, role = Role.Button, highlightColor = Color.White,
                isLightSurface = active, contentDescription = contentDescription,
            )
            .clip(CircleShape)
            .background(color = containerColor, shape = CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier.mochiBounce(trigger = active, depth = 0.16f),
            contentAlignment = Alignment.Center,
        ) {
            iconContent(iconTint)
        }
    }
}

/**
 * Overlapping double-bubble `A / 文` translation vector glyph on a 24×24 virtual canvas:
 * - Upper-left: rounded outlined speech bubble with curved bottom-left tail and bold rounded `A`
 * - Lower-right: solid rounded speech bubble with curved bottom-right tail and negative-space `文`
 *
 * Uses `drawWithCache` to build all [Path] instances once per size change (0 per-frame allocations)
 * and `CompositingStrategy.Offscreen` + `BlendMode.Clear` so the `文` knockout cleanly reveals the
 * circular button background in both active and inactive states.
 */
@Composable
internal fun LyricsTranslationIcon(
    tint: Color,
    modifier: Modifier = Modifier,
) {
    val latestTint by rememberUpdatedState(tint)
    Spacer(
        modifier = modifier
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawWithCache {
                val s = minOf(size.width, size.height) / 24f
                val ox = (size.width - 24f * s) * 0.5f
                val oy = (size.height - 24f * s) * 0.5f
                fun px(x: Float) = ox + x * s
                fun py(y: Float) = oy + y * s

                val upperBubbleOutline = Path().apply {
                    val left = 2.0f
                    val top = 4.6f
                    val right = 13.2f
                    val bottom = 13.0f
                    val r = 2.45f
                    moveTo(px(9.6f), py(bottom))
                    lineTo(px(8.0f), py(bottom))
                    quadraticTo(px(6.7f), py(14.35f), px(5.55f), py(15.05f))
                    quadraticTo(px(4.95f), py(15.35f), px(5.05f), py(14.65f))
                    quadraticTo(px(5.25f), py(13.85f), px(5.25f), py(bottom))
                    lineTo(px(left + r), py(bottom))
                    arcTo(
                        rect = Rect(px(left), py(bottom - 2f * r), px(left + 2f * r), py(bottom)),
                        startAngleDegrees = 90f,
                        sweepAngleDegrees = 90f,
                        forceMoveTo = false,
                    )
                    lineTo(px(left), py(top + r))
                    arcTo(
                        rect = Rect(px(left), py(top), px(left + 2f * r), py(top + 2f * r)),
                        startAngleDegrees = 180f,
                        sweepAngleDegrees = 90f,
                        forceMoveTo = false,
                    )
                    lineTo(px(right - r), py(top))
                    arcTo(
                        rect = Rect(px(right - 2f * r), py(top), px(right), py(top + 2f * r)),
                        startAngleDegrees = 270f,
                        sweepAngleDegrees = 90f,
                        forceMoveTo = false,
                    )
                    lineTo(px(right), py(7.8f))
                }

                val letterAPath = Path().apply {
                    moveTo(px(5.65f), py(10.80f))
                    lineTo(px(7.30f), py(6.85f))
                    lineTo(px(8.95f), py(10.80f))
                }
                val letterABarStart = Offset(px(6.25f), py(9.72f))
                val letterABarEnd = Offset(px(8.35f), py(9.72f))

                val lowerBubbleFill = Path().apply {
                    val left = 10.0f
                    val top = 7.7f
                    val right = 22.0f
                    val bottom = 17.1f
                    val r = 3.05f
                    moveTo(px(left + r), py(top))
                    lineTo(px(right - r), py(top))
                    arcTo(
                        rect = Rect(px(right - 2f * r), py(top), px(right), py(top + 2f * r)),
                        startAngleDegrees = 270f,
                        sweepAngleDegrees = 90f,
                        forceMoveTo = false,
                    )
                    lineTo(px(right), py(bottom - r))
                    arcTo(
                        rect = Rect(px(right - 2f * r), py(bottom - 2f * r), px(right), py(bottom)),
                        startAngleDegrees = 0f,
                        sweepAngleDegrees = 90f,
                        forceMoveTo = false,
                    )
                    lineTo(px(18.95f), py(bottom))
                    quadraticTo(px(19.0f), py(18.25f), px(19.15f), py(19.05f))
                    quadraticTo(px(19.25f), py(19.75f), px(18.50f), py(19.45f))
                    quadraticTo(px(17.10f), py(18.70f), px(15.85f), py(bottom))
                    lineTo(px(left + r), py(bottom))
                    arcTo(
                        rect = Rect(px(left), py(bottom - 2f * r), px(left + 2f * r), py(bottom)),
                        startAngleDegrees = 90f,
                        sweepAngleDegrees = 90f,
                        forceMoveTo = false,
                    )
                    lineTo(px(left), py(top + r))
                    arcTo(
                        rect = Rect(px(left), py(top), px(left + 2f * r), py(top + 2f * r)),
                        startAngleDegrees = 180f,
                        sweepAngleDegrees = 90f,
                        forceMoveTo = false,
                    )
                    close()
                }

                val wenDotStart = Offset(px(15.90f), py(9.65f))
                val wenDotEnd = Offset(px(16.15f), py(10.35f))
                val wenBarStart = Offset(px(13.55f), py(11.15f))
                val wenBarEnd = Offset(px(18.55f), py(11.15f))
                val wenSweepsPath = Path().apply {
                    // Left-down sweep
                    moveTo(px(17.50f), py(11.30f))
                    quadraticTo(px(16.60f), py(13.85f), px(13.85f), py(15.05f))
                    // Right-down sweep
                    moveTo(px(14.65f), py(11.30f))
                    quadraticTo(px(15.55f), py(13.85f), px(18.25f), py(15.05f))
                }

                val bubbleStroke = Stroke(
                    width = 1.90f * s,
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round,
                )
                val letterAStroke = Stroke(
                    width = 1.48f * s,
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round,
                )
                val letterABarWidth = 1.32f * s
                val wenDotWidth = 1.18f * s
                val wenLineWidth = 1.16f * s
                val wenSweepStroke = Stroke(
                    width = wenLineWidth,
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round,
                )

                onDrawBehind {
                    val ink = latestTint
                    drawPath(path = upperBubbleOutline, color = ink, style = bubbleStroke)
                    drawPath(path = letterAPath, color = ink, style = letterAStroke)
                    drawLine(
                        color = ink,
                        start = letterABarStart,
                        end = letterABarEnd,
                        strokeWidth = letterABarWidth,
                        cap = StrokeCap.Round,
                    )
                    drawPath(path = lowerBubbleFill, color = ink)
                    drawLine(
                        color = Color.Transparent,
                        start = wenDotStart,
                        end = wenDotEnd,
                        strokeWidth = wenDotWidth,
                        cap = StrokeCap.Round,
                        blendMode = BlendMode.Clear,
                    )
                    drawLine(
                        color = Color.Transparent,
                        start = wenBarStart,
                        end = wenBarEnd,
                        strokeWidth = wenLineWidth,
                        cap = StrokeCap.Round,
                        blendMode = BlendMode.Clear,
                    )
                    drawPath(
                        path = wenSweepsPath,
                        color = Color.Transparent,
                        style = wenSweepStroke,
                        blendMode = BlendMode.Clear,
                    )
                }
            },
    )
}

/**
 * Paired pronunciation / romanization vector glyph on the same 24×24 virtual canvas and optical
 * weight as [LyricsTranslationIcon]:
 * - Left-center: solid rounded speech bubble with matching curved bottom-left tail and crisp
 *   negative-space phonetic `ā` (macron tone mark + single-story rounded `a`)
 * - Right: two concentric rounded acoustic sound-wave arcs radiating smoothly from the bubble
 */
@Composable
internal fun LyricsPronunciationIcon(
    tint: Color,
    modifier: Modifier = Modifier,
) {
    val latestTint by rememberUpdatedState(tint)
    Spacer(
        modifier = modifier
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawWithCache {
                val s = minOf(size.width, size.height) / 24f
                val ox = (size.width - 24f * s) * 0.5f
                val oy = (size.height - 24f * s) * 0.5f
                fun px(x: Float) = ox + x * s
                fun py(y: Float) = oy + y * s

                val bubbleFill = Path().apply {
                    val left = 2.4f
                    val top = 5.5f
                    val right = 15.2f
                    val bottom = 16.5f
                    val r = 3.15f
                    moveTo(px(left + r), py(top))
                    lineTo(px(right - r), py(top))
                    arcTo(
                        rect = Rect(px(right - 2f * r), py(top), px(right), py(top + 2f * r)),
                        startAngleDegrees = 270f,
                        sweepAngleDegrees = 90f,
                        forceMoveTo = false,
                    )
                    lineTo(px(right), py(bottom - r))
                    arcTo(
                        rect = Rect(px(right - 2f * r), py(bottom - 2f * r), px(right), py(bottom)),
                        startAngleDegrees = 0f,
                        sweepAngleDegrees = 90f,
                        forceMoveTo = false,
                    )
                    lineTo(px(8.6f), py(bottom))
                    quadraticTo(px(7.35f), py(17.95f), px(5.90f), py(18.75f))
                    quadraticTo(px(5.15f), py(19.05f), px(5.25f), py(18.30f))
                    quadraticTo(px(5.45f), py(17.45f), px(5.50f), py(bottom))
                    lineTo(px(left + r), py(bottom))
                    arcTo(
                        rect = Rect(px(left), py(bottom - 2f * r), px(left + 2f * r), py(bottom)),
                        startAngleDegrees = 90f,
                        sweepAngleDegrees = 90f,
                        forceMoveTo = false,
                    )
                    lineTo(px(left), py(top + r))
                    arcTo(
                        rect = Rect(px(left), py(top), px(left + 2f * r), py(top + 2f * r)),
                        startAngleDegrees = 180f,
                        sweepAngleDegrees = 90f,
                        forceMoveTo = false,
                    )
                    close()
                }

                val macronStart = Offset(px(6.75f), py(7.95f))
                val macronEnd = Offset(px(10.85f), py(7.95f))
                val bowlCenter = Offset(px(8.45f), py(12.25f))
                val bowlRadius = 1.98f * s
                val stemStart = Offset(px(10.43f), py(10.30f))
                val stemEnd = Offset(px(10.43f), py(14.20f))

                val wavesPath = Path().apply {
                    addAcousticArc(
                        cx = 15.0f,
                        cy = 11.0f,
                        radius = 3.2f,
                        halfAngleDeg = 39f,
                        px = ::px,
                        py = ::py,
                    )
                    addAcousticArc(
                        cx = 15.0f,
                        cy = 11.0f,
                        radius = 6.0f,
                        halfAngleDeg = 43f,
                        px = ::px,
                        py = ::py,
                    )
                }

                val macronWidth = 1.24f * s
                val letterStrokeWidth = 1.28f * s
                val bowlStroke = Stroke(
                    width = letterStrokeWidth,
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round,
                )
                val waveStroke = Stroke(
                    width = 1.82f * s,
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round,
                )

                onDrawBehind {
                    val ink = latestTint
                    drawPath(path = bubbleFill, color = ink)
                    drawLine(
                        color = Color.Transparent,
                        start = macronStart,
                        end = macronEnd,
                        strokeWidth = macronWidth,
                        cap = StrokeCap.Round,
                        blendMode = BlendMode.Clear,
                    )
                    drawCircle(
                        color = Color.Transparent,
                        radius = bowlRadius,
                        center = bowlCenter,
                        style = bowlStroke,
                        blendMode = BlendMode.Clear,
                    )
                    drawLine(
                        color = Color.Transparent,
                        start = stemStart,
                        end = stemEnd,
                        strokeWidth = letterStrokeWidth,
                        cap = StrokeCap.Round,
                        blendMode = BlendMode.Clear,
                    )
                    drawPath(path = wavesPath, color = ink, style = waveStroke)
                }
            },
    )
}

private inline fun Path.addAcousticArc(
    cx: Float,
    cy: Float,
    radius: Float,
    halfAngleDeg: Float,
    px: (Float) -> Float,
    py: (Float) -> Float,
) {
    val startRad = (-halfAngleDeg) * PI / 180.0
    val startX = cx + (radius * cos(startRad)).toFloat()
    val startY = cy + (radius * sin(startRad)).toFloat()
    moveTo(px(startX), py(startY))
    arcTo(
        rect = Rect(
            left = px(cx - radius),
            top = py(cy - radius),
            right = px(cx + radius),
            bottom = py(cy + radius),
        ),
        startAngleDegrees = -halfAngleDeg,
        sweepAngleDegrees = halfAngleDeg * 2f,
        forceMoveTo = false,
    )
}
