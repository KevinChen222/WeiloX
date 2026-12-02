package com.amplayer.navidrome.core.lyrics.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.EaseInOut
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.core.liquidglass.components.LiquidGlassButton
import com.amplayer.navidrome.core.liquidglass.components.LiquidGlassStyle
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdropEffects
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdropHighlight
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.isLiquidGlassLensSupportedShape
import com.amplayer.navidrome.core.liquidglass.optics.liquidBackdropSurface
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassTier
import com.amplayer.navidrome.core.liquidglass.tuning.LocalLiquidGlassTuning
import com.kyant.capsule.ContinuousRoundedRectangle

private val SheetActiveInk = Color(0xFF16161B)
private val SheetCardShape = ContinuousRoundedRectangle(24.dp)
private val SheetSectionDivider = Color.White.copy(alpha = 0.10f)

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
    val onArtworkBlur = tuning.optics.onArtworkButton.blurRadius
    val track = uiState.track
    val hasTrack = track != null && !track.isEmpty
    val isSynced = track?.isSynced == true

    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(animationSpec = tween(durationMillis = 180, easing = LinearOutSlowInEasing)),
        exit = fadeOut(animationSpec = tween(durationMillis = 140, easing = EaseInOut)),
        modifier = modifier.fillMaxSize(),
    ) {
        val scrimInteraction = remember { MutableInteractionSource() }
        val cardInteraction = remember { MutableInteractionSource() }
        val liveFill = remember { LyricsControlsSheetColors.resolveFillColor(isLiveGlass = true) }
        val fallbackFill = remember { LyricsControlsSheetColors.resolveFillColor(isLiveGlass = false) }
        val fallbackBorderBrush = remember {
            Brush.verticalGradient(
                colors = listOf(
                    LyricsControlsSheetColors.BorderTopColor,
                    LyricsControlsSheetColors.BorderBottomColor,
                ),
            )
        }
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
                            animationSpec = tween(durationMillis = 200, easing = LinearOutSlowInEasing),
                        ),
                        exit = scaleOut(
                            targetScale = 0.94f,
                            transformOrigin = TransformOrigin(0.92f, 0f),
                            animationSpec = tween(durationMillis = 140, easing = EaseInOut),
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
                                .border(width = 0.5.dp, brush = fallbackBorderBrush, shape = SheetCardShape)
                        },
                    )
                    .clickable(
                        interactionSource = cardInteraction,
                        indication = null,
                        onClick = {},
                    )
                    .padding(horizontal = 16.dp, vertical = 14.dp),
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
                            text = "歌词控件",
                            color = Color.White,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                        )
                        LiquidGlassButton(
                            onClick = onDismiss,
                            shape = AmShapes.Pill,
                            style = LiquidGlassStyle.ON_ARTWORK,
                            tintColor = Color.White.copy(alpha = 0.14f),
                            backdrop = liquidBackdrop,
                            blurRadius = onArtworkBlur,
                            refractionHeight = 6.dp,
                            refractionAmount = 12.dp,
                            allowVerticalScrollYield = false,
                            contentDescription = "关闭歌词控件",
                            contentPadding = PaddingValues(0.dp),
                            minHeight = 28.dp,
                            modifier = Modifier.size(28.dp),
                        ) {
                            Image(
                                painter = rememberVectorPainter(AmIcons.Close),
                                contentDescription = null,
                                colorFilter = ColorFilter.tint(Color.White.copy(alpha = 0.86f)),
                                modifier = Modifier.size(13.dp),
                            )
                        }
                    }

                    // Section 1: 时间偏移 (only when synced track is present)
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
                                SheetSectionTitle(title = "时间偏移")
                                if (uiState.userOffsetMs != 0L) {
                                    Text(
                                        text = "点击数值归零",
                                        color = Color.White.copy(alpha = 0.48f),
                                        fontSize = 11.sp,
                                        maxLines = 1,
                                    )
                                }
                            }
                            SheetTimingOffsetRow(
                                userOffsetMs = uiState.userOffsetMs,
                                backdrop = liquidBackdrop,
                                onAdjustOffsetMs = onAdjustOffsetMs,
                                onResetOffsetMs = onResetOffsetMs,
                            )
                        }
                        SheetDivider()
                    }

                    // Section 2: 歌词操作 (分享歌词 / 重新获取歌词)
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        SheetSectionTitle(title = "歌词操作")
                        SheetActionButton(
                            label = "分享歌词",
                            icon = AmIcons.ShareLyrics,
                            enabled = hasTrack,
                            testTag = "lyrics_share_button",
                            backdrop = liquidBackdrop,
                            onClick = {
                                onDismiss()
                                onShareLyrics()
                            },
                        )
                        SheetActionButton(
                            label = if (uiState.isLoading) "正在获取歌词…" else "重新获取歌词",
                            icon = RefreshLyricsIcon,
                            enabled = !uiState.isLoading,
                            testTag = "lyrics_refresh_button",
                            backdrop = liquidBackdrop,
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
    backdrop: LiquidBackdrop?,
    onAdjustOffsetMs: (Long) -> Unit,
    onResetOffsetMs: () -> Unit,
) {
    val onArtworkBlur = LocalLiquidGlassTuning.current.optics.onArtworkButton.blurRadius
    val hasOffset = userOffsetMs != 0L
    val formatted = formatOffsetSeconds(userOffsetMs)
    val valueTint by animateColorAsState(
        targetValue = if (hasOffset) SheetActiveInk else Color.White.copy(alpha = 0.90f),
        animationSpec = spring(dampingRatio = 0.85f, stiffness = 420f),
        label = "lyrics_sheet_offset_fg",
    )

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LiquidGlassButton(
            onClick = { onAdjustOffsetMs(-LyricsUiContract.OFFSET_STEP_MS) },
            shape = AmShapes.Pill,
            style = LiquidGlassStyle.ON_ARTWORK,
            tintColor = Color.White.copy(alpha = 0.16f),
            backdrop = backdrop,
            blurRadius = onArtworkBlur,
            refractionHeight = 7.dp,
            refractionAmount = 14.dp,
            allowVerticalScrollYield = false,
            contentDescription = "歌词提前0.1秒",
            contentPadding = PaddingValues(horizontal = 10.dp),
            minHeight = 36.dp,
            modifier = Modifier
                .weight(1f)
                .height(36.dp)
                .testTag("lyrics_offset_minus"),
        ) {
            Image(
                painter = rememberVectorPainter(AmIcons.Minus),
                contentDescription = null,
                colorFilter = ColorFilter.tint(Color.White.copy(alpha = 0.92f)),
                modifier = Modifier.size(12.dp),
            )
            Spacer(modifier = Modifier.width(3.dp))
            Text(
                text = "0.1s",
                style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.SemiBold).tabularNumbers,
                color = Color.White.copy(alpha = 0.92f),
                maxLines = 1,
            )
        }

        LiquidGlassButton(
            onClick = onResetOffsetMs,
            enabled = hasOffset,
            shape = AmShapes.Pill,
            style = if (hasOffset) LiquidGlassStyle.PROMINENT_LIGHT else LiquidGlassStyle.ON_ARTWORK,
            tintColor = if (hasOffset) Color.White else Color.White.copy(alpha = 0.22f),
            backdrop = backdrop,
            blurRadius = onArtworkBlur,
            refractionHeight = 7.dp,
            refractionAmount = 14.dp,
            allowVerticalScrollYield = false,
            contentDescription = "歌词时间偏移 $formatted",
            contentPadding = PaddingValues(horizontal = 10.dp),
            minHeight = 36.dp,
            modifier = Modifier
                .weight(1f)
                .height(36.dp)
                .testTag("lyrics_offset_value"),
        ) {
            Text(
                text = formatted,
                style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.SemiBold).tabularNumbers,
                color = valueTint,
                maxLines = 1,
            )
        }

        LiquidGlassButton(
            onClick = { onAdjustOffsetMs(LyricsUiContract.OFFSET_STEP_MS) },
            shape = AmShapes.Pill,
            style = LiquidGlassStyle.ON_ARTWORK,
            tintColor = Color.White.copy(alpha = 0.16f),
            backdrop = backdrop,
            blurRadius = onArtworkBlur,
            refractionHeight = 7.dp,
            refractionAmount = 14.dp,
            allowVerticalScrollYield = false,
            contentDescription = "歌词延后0.1秒",
            contentPadding = PaddingValues(horizontal = 10.dp),
            minHeight = 36.dp,
            modifier = Modifier
                .weight(1f)
                .height(36.dp)
                .testTag("lyrics_offset_plus"),
        ) {
            Image(
                painter = rememberVectorPainter(AmIcons.Plus),
                contentDescription = null,
                colorFilter = ColorFilter.tint(Color.White.copy(alpha = 0.92f)),
                modifier = Modifier.size(12.dp),
            )
            Spacer(modifier = Modifier.width(3.dp))
            Text(
                text = "0.1s",
                style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.SemiBold).tabularNumbers,
                color = Color.White.copy(alpha = 0.92f),
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun SheetActionButton(
    label: String,
    icon: ImageVector,
    enabled: Boolean,
    testTag: String,
    backdrop: LiquidBackdrop?,
    onClick: () -> Unit,
) {
    val contentAlpha = if (enabled) 0.94f else 0.40f
    val onArtworkBlur = LocalLiquidGlassTuning.current.optics.onArtworkButton.blurRadius
    LiquidGlassButton(
        onClick = onClick,
        enabled = enabled,
        shape = ContinuousRoundedRectangle(14.dp),
        style = LiquidGlassStyle.ON_ARTWORK,
        tintColor = Color.White.copy(alpha = if (enabled) 0.15f else 0.08f),
        backdrop = backdrop,
        blurRadius = onArtworkBlur,
        refractionHeight = 7.dp,
        refractionAmount = 14.dp,
        allowVerticalScrollYield = false,
        contentDescription = label,
        contentPadding = PaddingValues(horizontal = 14.dp),
        minHeight = 40.dp,
        modifier = Modifier
            .fillMaxWidth()
            .height(40.dp)
            .testTag(testTag),
    ) {
        Image(
            painter = rememberVectorPainter(icon),
            contentDescription = null,
            colorFilter = ColorFilter.tint(Color.White.copy(alpha = contentAlpha)),
            modifier = Modifier.size(16.dp),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = label,
            color = Color.White.copy(alpha = contentAlpha),
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
    }
}

private val RefreshLyricsIcon: ImageVector by lazy {
    ImageVector.Builder(
        name = "RefreshLyrics",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        path(
            stroke = SolidColor(Color.White),
            strokeLineWidth = 2.0f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ) {
            moveTo(20f, 12f)
            arcTo(8f, 8f, 0f, isMoreThanHalf = true, isPositiveArc = true, 17.65f, 6.35f)
            moveTo(20f, 4.5f)
            lineTo(20f, 8.5f)
            lineTo(16f, 8.5f)
        }
    }.build()
}
