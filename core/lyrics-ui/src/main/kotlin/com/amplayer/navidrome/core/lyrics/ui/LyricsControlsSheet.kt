package com.amplayer.navidrome.core.lyrics.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIconButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiRepeatStepperButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiSwitch
import com.amplayer.navidrome.core.designsystem.mochi.weiloMochiButtonColors
import com.amplayer.navidrome.core.designsystem.theme.AmMotion
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.amConcentricInnerRadius
import com.amplayer.navidrome.core.designsystem.theme.rememberScaledMochiSpring
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdropEffects
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdropHighlight
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.isLiquidGlassLensSupportedShape
import com.amplayer.navidrome.core.liquidglass.optics.liquidBackdropSurface
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassTier
import com.amplayer.navidrome.core.liquidglass.tuning.LocalLiquidGlassTuning
import ui.feice.mochi.anim.MochiMotionTokens
import ui.feice.mochi.basic.MochiButtonDefaults
import ui.feice.mochi.basic.MochiButtonGroup
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.effect.content.MochiBlurVisibility
import ui.feice.mochi.effect.content.MochiCounterText
import ui.feice.mochi.shape.MochiRoundedRectangle
import ui.feice.mochi.shape.mochiBorder
import ui.feice.mochi.theme.LocalContentColor
import ui.feice.mochi.utils.rememberMochiHaptics

private val SheetActiveInk = Color(0xFF16161B)
private val SheetCardShape by lazy(LazyThreadSafetyMode.PUBLICATION) {
    AmShapes.FloatingSheetCard
}
private val SheetSectionDivider = Color.White.copy(alpha = 0.10f)

internal object LyricsControlsSheetTokens {
    val CardCornerRadius: Dp = AmShapes.FloatingSheetCardRadius
    val ContentPaddingHorizontal: Dp = 16.dp
    val ContentPaddingVertical: Dp = 14.dp
    val ActionButtonCornerRadius: Dp = amConcentricInnerRadius(
        outer = CardCornerRadius,
        inset = ContentPaddingVertical,
    )
}

internal object LyricsControlsSheetColors {
    val BaseFillColor: Color = Color(0xFF1A1A20)
    const val LIVE_FILL_ALPHA: Float = 0.48f
    const val FALLBACK_FILL_ALPHA: Float = 0.86f
    val ScrimColor: Color = Color.Black.copy(alpha = 0.22f)
    val BorderTopColor: Color = Color.White.copy(alpha = 0.22f)
    val BorderBottomColor: Color = Color.White.copy(alpha = 0.12f)

    fun resolveFillColor(isLiveGlass: Boolean): Color =
        BaseFillColor.copy(alpha = if (isLiveGlass) LIVE_FILL_ALPHA else FALLBACK_FILL_ALPHA)
}

/**
 * Compact translucent Liquid Glass floating panel triggered from the Lyrics page top-right
 * `•••` menu ("歌词控件").
 *
 * Houses live timing-offset fine-tuning (`-0.1s` / tap-to-reset / `+0.1s`, keeping the sheet open
 * so users observe live lyrics sync behind translucent glass) and lyrics actions (`分享歌词` /
 * `重新获取歌词`). Translation and pronunciation toggles live directly on the lyrics viewport.
 */
@Suppress("UNUSED_PARAMETER")
@Composable
fun LyricsControlsSheet(
    visible: Boolean,
    uiState: LyricsUiState,
    onDismiss: () -> Unit,
    onToggleTranslation: () -> Unit = {},
    onToggleRomanization: () -> Unit = {},
    onToggleInactiveLineBlur: () -> Unit = {},
    onToggleKeepScreenOn: () -> Unit = {},
    onAdjustOffsetMs: (Long) -> Unit,
    onResetOffsetMs: () -> Unit,
    onShareLyrics: () -> Unit,
    onRetryFetch: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val liquidBackdrop = LocalLiquidBackdrop.current
    val glassTier = LocalLiquidGlassTier.current
    val tuning = LocalLiquidGlassTuning.current
    val surfaceOptics = tuning.optics.surfaceDefault
    val track = uiState.track
    val hasTrack = track != null && !track.isEmpty
    val isSynced = track?.isSynced == true

    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(animationSpec = MochiMotionTokens.Fade),
        exit = fadeOut(animationSpec = MochiMotionTokens.FadeOut),
        modifier = modifier.fillMaxSize(),
    ) {
        val scrimInteraction = remember { MutableInteractionSource() }
        val cardInteraction = remember { MutableInteractionSource() }
        val liveFill = remember { LyricsControlsSheetColors.resolveFillColor(isLiveGlass = true) }
        val fallbackFill = remember { LyricsControlsSheetColors.resolveFillColor(isLiveGlass = false) }
        val lensShapeSupported = remember { isLiquidGlassLensSupportedShape(SheetCardShape) }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(LyricsControlsSheetColors.ScrimColor)
                .clickable(
                    interactionSource = scrimInteraction,
                    indication = null,
                    onClick = onDismiss,
                ),
            contentAlignment = Alignment.TopEnd,
        ) {
            Box(
                modifier = Modifier
                    .statusBarsPadding()
                    .padding(top = 74.dp, start = 16.dp, end = 16.dp)
                    .widthIn(min = 268.dp, max = 312.dp)
                    .animateEnterExit(
                        enter = scaleIn(
                            initialScale = 0.92f,
                            transformOrigin = TransformOrigin(0.92f, 0f),
                            animationSpec = MochiMotionTokens.Pop,
                        ),
                        exit = scaleOut(
                            targetScale = 0.94f,
                            transformOrigin = TransformOrigin(0.92f, 0f),
                            animationSpec = MochiMotionTokens.Settle,
                        ),
                    )
                    .testTag("lyrics_controls_sheet")
                    .liquidBackdropSurface(
                        backdrop = liquidBackdrop,
                        shape = { SheetCardShape },
                        glassTier = glassTier,
                        effects = { _ ->
                            LiquidBackdropEffects(
                                blurRadiusPx = surfaceOptics.blurRadius.toPx(),
                                refractionHeightPx = surfaceOptics.refractionHeight.toPx(),
                                refractionAmountPx = surfaceOptics.refractionAmount.toPx(),
                                depthEffect = surfaceOptics.depthEffect,
                                chromaticAberration = surfaceOptics.chromaticAberration,
                                applyVibrancy = surfaceOptics.vibrancy,
                            )
                        },
                        highlight = {
                            if (lensShapeSupported) {
                                LiquidBackdropHighlight(
                                    width = tuning.optics.surfaceHighlightWidth,
                                    blurRadius = tuning.optics.surfaceHighlightBlur,
                                    alpha = tuning.optics.surfaceHighlightAlpha,
                                    color = Color.White.copy(alpha = tuning.optics.surfaceHighlightColorAlpha),
                                    angle = 45f,
                                    falloff = tuning.optics.surfaceHighlightFalloff,
                                )
                            } else {
                                null
                            }
                        },
                        onDrawSurface = {
                            drawRect(color = liveFill)
                        },
                        fallback = {
                            this
                                .clip(SheetCardShape)
                                .background(color = fallbackFill, shape = SheetCardShape)
                                .mochiBorder(
                                    width = 0.5.dp,
                                    color = LyricsControlsSheetColors.BorderTopColor,
                                    shape = SheetCardShape,
                                )
                        },
                    )
                    .clickable(
                        interactionSource = cardInteraction,
                        indication = null,
                        onClick = {},
                    )
                    .padding(
                        horizontal = LyricsControlsSheetTokens.ContentPaddingHorizontal,
                        vertical = LyricsControlsSheetTokens.ContentPaddingVertical,
                    ),
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    // Header
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = androidx.compose.ui.res.stringResource(R.string.lyrics_controls_title),
                            color = Color.White,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                        )
                        WeiloMochiIconButton(
                            onClick = onDismiss,
                            contentDescription = androidx.compose.ui.res.stringResource(R.string.lyrics_controls_close),
                            size = 30.dp,
                            style = MochiButtonStyle.Tonal,
                            onDarkGlass = true,
                            yieldToScroll = false,
                        ) {
                            Image(
                                painter = rememberVectorPainter(AmIcons.Close),
                                contentDescription = null,
                                colorFilter = ColorFilter.tint(Color.White.copy(alpha = 0.88f)),
                                modifier = Modifier.size(13.dp),
                            )
                        }
                    }

                    // Section 1: Timing offset (only when synced track is present)
                    if (isSynced) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                SheetSectionTitle(title = androidx.compose.ui.res.stringResource(R.string.lyrics_offset_section))
                                MochiBlurVisibility(visible = uiState.userOffsetMs != 0L) {
                                    Text(
                                        text = androidx.compose.ui.res.stringResource(R.string.lyrics_offset_reset_hint),
                                        color = Color.White.copy(alpha = 0.52f),
                                        fontSize = 11.sp,
                                        maxLines = 1,
                                    )
                                }
                            }
                            SheetTimingOffsetRow(
                                userOffsetMs = uiState.userOffsetMs,
                                onAdjustOffsetMs = onAdjustOffsetMs,
                                onResetOffsetMs = onResetOffsetMs,
                            )
                        }
                        SheetDivider()
                    }

                    // Section 2: Display toggles (keep sheet open so blur toggle previews live)
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        SheetSectionTitle(title = androidx.compose.ui.res.stringResource(R.string.lyrics_display_section))
                        SheetToggleRow(
                            label = androidx.compose.ui.res.stringResource(R.string.lyrics_toggle_inactive_blur),
                            checked = uiState.inactiveLineBlurEnabled,
                            testTag = "lyrics_inactive_blur_toggle",
                            onToggle = onToggleInactiveLineBlur,
                        )
                        SheetToggleRow(
                            label = androidx.compose.ui.res.stringResource(R.string.lyrics_toggle_keep_screen_on),
                            checked = uiState.keepScreenOn,
                            testTag = "lyrics_keep_screen_on_toggle",
                            onToggle = onToggleKeepScreenOn,
                        )
                    }
                    SheetDivider()

                    // Section 3: Lyrics actions
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        SheetSectionTitle(title = androidx.compose.ui.res.stringResource(R.string.lyrics_actions_section))
                        SheetActionButton(
                            label = androidx.compose.ui.res.stringResource(R.string.lyrics_action_share),
                            icon = AmIcons.ShareLyrics,
                            enabled = hasTrack,
                            loading = false,
                            testTag = "lyrics_share_button",
                            onClick = {
                                onDismiss()
                                onShareLyrics()
                            },
                        )
                        SheetActionButton(
                            label = androidx.compose.ui.res.stringResource(
                                if (uiState.isLoading) R.string.lyrics_action_fetching else R.string.lyrics_action_refetch,
                            ),
                            icon = WeiloMochiIcons.refresh(),
                            enabled = !uiState.isLoading,
                            loading = uiState.isLoading,
                            testTag = "lyrics_refresh_button",
                            onClick = onRetryFetch,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SheetSectionTitle(title: String) {
    Text(
        text = title,
        color = Color.White.copy(alpha = 0.62f),
        fontSize = 12.sp,
        fontWeight = FontWeight.Medium,
        maxLines = 1,
    )
}

@Composable
private fun SheetDivider() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(0.5.dp)
            .background(SheetSectionDivider),
    )
}

@Composable
private fun SheetTimingOffsetRow(
    userOffsetMs: Long,
    onAdjustOffsetMs: (Long) -> Unit,
    onResetOffsetMs: () -> Unit,
) {
    val clampedOffsetMs = userOffsetMs.coerceIn(
        LyricsUiContract.MIN_USER_OFFSET_MS,
        LyricsUiContract.MAX_USER_OFFSET_MS,
    )
    val latestOffsetMs by rememberUpdatedState(clampedOffsetMs)
    val latestOnAdjust by rememberUpdatedState(onAdjustOffsetMs)
    val haptics = rememberMochiHaptics()

    val hasOffset = clampedOffsetMs != 0L
    val canDecrement = clampedOffsetMs > LyricsUiContract.MIN_USER_OFFSET_MS
    val canIncrement = clampedOffsetMs < LyricsUiContract.MAX_USER_OFFSET_MS
    val formatted = formatOffsetSeconds(clampedOffsetMs)
    val earlierCd = androidx.compose.ui.res.stringResource(R.string.lyrics_offset_earlier)
    val valueCd = androidx.compose.ui.res.stringResource(R.string.lyrics_offset_value_cd, formatted)
    val laterCd = androidx.compose.ui.res.stringResource(R.string.lyrics_offset_later)
    val valueTintSpec = rememberScaledMochiSpring<Color>(
        stiffness = AmMotion.Control.stiffness,
        dampingRatio = AmMotion.Control.dampingRatio,
    )
    val valueTint by animateColorAsState(
        targetValue = if (hasOffset) SheetActiveInk else Color.White.copy(alpha = 0.90f),
        animationSpec = valueTintSpec,
        label = "lyrics_sheet_offset_fg",
    )
    val tonalColors = weiloMochiButtonColors(
        style = MochiButtonStyle.Tonal,
        onDarkGlass = true,
    )
    val resetColors = remember(tonalColors, hasOffset) {
        if (hasOffset) {
            tonalColors.copy(
                container = Color.White,
                content = SheetActiveInk,
                pressedContainer = Color.White.copy(alpha = 0.88f),
                glow = Color.White.copy(alpha = 0.28f),
            )
        } else {
            tonalColors.copy(
                container = Color.White.copy(alpha = 0.18f),
                disabledContainer = Color.White.copy(alpha = 0.18f),
                disabledContent = Color.White.copy(alpha = 0.90f),
            )
        }
    }
    val stepperBehavior = remember {
        MochiButtonDefaults.behavior(maxGrow = 3.dp, yieldToScroll = false)
    }

    MochiButtonGroup(
        modifier = Modifier.fillMaxWidth(),
        spacing = 4.dp,
    ) {
        WeiloMochiRepeatStepperButton(
            onStep = {
                if (latestOffsetMs <= LyricsUiContract.MIN_USER_OFFSET_MS) return@WeiloMochiRepeatStepperButton false
                haptics.tick()
                latestOnAdjust(-LyricsUiContract.OFFSET_STEP_MS)
                true
            },
            enabled = canDecrement,
            style = MochiButtonStyle.Tonal,
            onDarkGlass = true,
            yieldToScroll = false,
            colors = tonalColors,
            behavior = stepperBehavior,
            contentPadding = PaddingValues(horizontal = 8.dp),
            minHeight = 36.dp,
            modifier = Modifier
                .weight(1f)
                .height(36.dp)
                .testTag("lyrics_offset_minus")
                .semantics { contentDescription = earlierCd },
        ) {
            val contentTint = LocalContentColor.current
            Image(
                painter = rememberVectorPainter(AmIcons.Minus),
                contentDescription = null,
                colorFilter = ColorFilter.tint(contentTint),
                modifier = Modifier.size(12.dp),
            )
            Spacer(modifier = Modifier.width(3.dp))
            Text(
                text = "0.1s",
                style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.SemiBold).tabularNumbers,
                color = contentTint,
                maxLines = 1,
            )
        }

        WeiloMochiButton(
            onClick = {
                haptics.tick()
                onResetOffsetMs()
            },
            enabled = hasOffset,
            style = MochiButtonStyle.Tonal,
            onDarkGlass = true,
            yieldToScroll = false,
            colors = resetColors,
            behavior = stepperBehavior,
            contentPadding = PaddingValues(horizontal = 8.dp),
            minHeight = 36.dp,
            modifier = Modifier
                .weight(1f)
                .height(36.dp)
                .testTag("lyrics_offset_value")
                .semantics { contentDescription = valueCd },
        ) {
            MochiCounterText(
                value = clampedOffsetMs,
                format = ::formatOffsetSeconds,
                style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.SemiBold).tabularNumbers,
                color = valueTint,
            )
        }

        WeiloMochiRepeatStepperButton(
            onStep = {
                if (latestOffsetMs >= LyricsUiContract.MAX_USER_OFFSET_MS) return@WeiloMochiRepeatStepperButton false
                haptics.tick()
                latestOnAdjust(LyricsUiContract.OFFSET_STEP_MS)
                true
            },
            enabled = canIncrement,
            style = MochiButtonStyle.Tonal,
            onDarkGlass = true,
            yieldToScroll = false,
            colors = tonalColors,
            behavior = stepperBehavior,
            contentPadding = PaddingValues(horizontal = 8.dp),
            minHeight = 36.dp,
            modifier = Modifier
                .weight(1f)
                .height(36.dp)
                .testTag("lyrics_offset_plus")
                .semantics { contentDescription = laterCd },
        ) {
            val contentTint = LocalContentColor.current
            Image(
                painter = rememberVectorPainter(AmIcons.Plus),
                contentDescription = null,
                colorFilter = ColorFilter.tint(contentTint),
                modifier = Modifier.size(12.dp),
            )
            Spacer(modifier = Modifier.width(3.dp))
            Text(
                text = "0.1s",
                style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.SemiBold).tabularNumbers,
                color = contentTint,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun SheetToggleRow(
    label: String,
    checked: Boolean,
    testTag: String,
    onToggle: () -> Unit,
) {
    val rowShape = remember { MochiRoundedRectangle(LyricsControlsSheetTokens.ActionButtonCornerRadius) }
    val interactionSource = remember { MutableInteractionSource() }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(rowShape)
            .toggleable(
                value = checked,
                interactionSource = interactionSource,
                indication = null,
                role = Role.Switch,
                onValueChange = { onToggle() },
            )
            .padding(horizontal = 2.dp, vertical = 4.dp)
            .testTag(testTag),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            color = Color.White.copy(alpha = 0.94f),
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp),
        )
        WeiloMochiSwitch(
            checked = checked,
            onCheckedChange = { onToggle() },
            onDarkGlass = true,
            modifier = Modifier.clearAndSetSemantics {},
        )
    }
}

@Composable
private fun SheetActionButton(
    label: String,
    icon: ImageVector,
    enabled: Boolean,
    loading: Boolean,
    testTag: String,
    onClick: () -> Unit,
) {
    val contentAlpha = if (enabled) 0.94f else 0.48f
    WeiloMochiButton(
        onClick = onClick,
        enabled = enabled,
        loading = loading,
        style = MochiButtonStyle.Tonal,
        onDarkGlass = true,
        yieldToScroll = false,
        cornerRadius = LyricsControlsSheetTokens.ActionButtonCornerRadius,
        contentPadding = PaddingValues(horizontal = 14.dp),
        minHeight = 42.dp,
        modifier = Modifier
            .fillMaxWidth()
            .height(42.dp)
            .testTag(testTag)
            .semantics { contentDescription = label },
    ) {
        if (!loading) {
            Image(
                painter = rememberVectorPainter(icon),
                contentDescription = null,
                colorFilter = ColorFilter.tint(Color.White.copy(alpha = contentAlpha)),
                modifier = Modifier.size(16.dp),
            )
            Spacer(modifier = Modifier.width(8.dp))
        } else {
            Spacer(modifier = Modifier.width(8.dp))
        }
        Text(
            text = label,
            color = Color.White.copy(alpha = contentAlpha),
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
    }
}
