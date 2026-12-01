package com.amplayer.navidrome.core.lyrics.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.ImageVector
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
import com.amplayer.navidrome.core.liquidglass.components.liquidGlassSurface
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.tokens.GlassSurfaceRole
import com.kyant.capsule.ContinuousRoundedRectangle
import java.util.Locale

private val LyricsPillActiveInk = Color(0xFF16161B)
private val LyricsControlHeight = 34.dp

/**
 * Floating iOS 26 Liquid Glass bottom toolbar for the Apple Music live lyrics view:
 * - Left: 「译 / 音」 toggle pills (expands an inline glass popover or toggles directly)
 * - Center: Timing offset fine-tune glass pills (`-2.0s .. +2.0s`, step `0.1s`, tap value to reset)
 * - Right: Share lyrics poster card pill
 */
@Composable
fun LyricsBottomControls(
    hasTranslation: Boolean,
    hasRomanization: Boolean,
    isSynced: Boolean,
    showTranslation: Boolean,
    showRomanization: Boolean,
    userOffsetMs: Long,
    onToggleTranslation: () -> Unit,
    onToggleRomanization: () -> Unit,
    onAdjustOffsetMs: (Long) -> Unit,
    onResetOffsetMs: () -> Unit,
    onOpenShareSheet: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val liquidBackdrop = LocalLiquidBackdrop.current
    var showBilingualPopover by remember { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.Start,
    ) {
        AnimatedVisibility(
            visible = showBilingualPopover,
            enter = fadeIn() + slideInVertically { it / 2 },
            exit = fadeOut() + slideOutVertically { it / 2 },
        ) {
            Row(
                modifier = Modifier
                    .padding(bottom = 8.dp)
                    .liquidGlassSurface(
                        shape = ContinuousRoundedRectangle(18.dp),
                        blurRadius = 10.dp,
                        backdrop = liquidBackdrop,
                        refractionHeight = 8.dp,
                        refractionAmount = 16.dp,
                        dynamicRole = GlassSurfaceRole.ON_ARTWORK_BUTTON,
                    )
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BilingualToggleChip(
                    label = "翻译",
                    active = showTranslation,
                    enabled = hasTranslation || showTranslation,
                    tag = "lyrics_popover_translation",
                    backdrop = liquidBackdrop,
                    onClick = onToggleTranslation,
                )
                BilingualToggleChip(
                    label = "音译",
                    active = showRomanization,
                    enabled = hasRomanization || showRomanization,
                    tag = "lyrics_popover_romanization",
                    backdrop = liquidBackdrop,
                    onClick = onToggleRomanization,
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Left: Bilingual 「译 / 音」 Liquid Glass pills
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val translationTint by animateColorAsState(
                    targetValue = if (showTranslation) LyricsPillActiveInk else Color.White.copy(alpha = 0.90f),
                    animationSpec = spring(dampingRatio = 0.85f, stiffness = 420f),
                    label = "lyrics_translation_fg",
                )
                GlassControlPill(
                    active = showTranslation,
                    contentDescription = "切换歌词翻译",
                    backdrop = liquidBackdrop,
                    modifier = Modifier.testTag("lyrics_toggle_translation"),
                    onClick = onToggleTranslation,
                ) {
                    Text(
                        text = "译",
                        color = translationTint,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                }

                if (hasRomanization || showRomanization) {
                    val romanizationTint by animateColorAsState(
                        targetValue = if (showRomanization) LyricsPillActiveInk else Color.White.copy(alpha = 0.90f),
                        animationSpec = spring(dampingRatio = 0.85f, stiffness = 420f),
                        label = "lyrics_romanization_fg",
                    )
                    GlassControlPill(
                        active = showRomanization,
                        contentDescription = "切换歌词音译",
                        backdrop = liquidBackdrop,
                        modifier = Modifier.testTag("lyrics_toggle_romanization"),
                        onClick = onToggleRomanization,
                    ) {
                        Text(
                            text = "音",
                            color = romanizationTint,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                        )
                    }
                } else {
                    val menuTint by animateColorAsState(
                        targetValue = if (showBilingualPopover) LyricsPillActiveInk else Color.White.copy(alpha = 0.68f),
                        animationSpec = spring(dampingRatio = 0.85f, stiffness = 420f),
                        label = "lyrics_bilingual_menu_fg",
                    )
                    GlassControlPill(
                        active = showBilingualPopover,
                        contentDescription = "翻译与音译选项",
                        backdrop = liquidBackdrop,
                        modifier = Modifier.testTag("lyrics_toggle_bilingual_menu"),
                        onClick = { showBilingualPopover = !showBilingualPopover },
                    ) {
                        Text(
                            text = "音",
                            color = menuTint,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                        )
                    }
                }
            }

            // Center: Timing offset Liquid Glass controls (-2.0s .. +2.0s, step 0.1s)
            if (isSynced) {
                TimingOffsetGlassControls(
                    userOffsetMs = userOffsetMs,
                    backdrop = liquidBackdrop,
                    onAdjustOffsetMs = onAdjustOffsetMs,
                    onResetOffsetMs = onResetOffsetMs,
                )
            } else {
                Spacer(modifier = Modifier.width(8.dp))
            }

            // Right: Share lyrics poster card Liquid Glass pill
            GlassControlPill(
                active = false,
                contentDescription = "分享歌词卡片",
                backdrop = liquidBackdrop,
                contentPadding = PaddingValues(horizontal = 11.dp),
                modifier = Modifier.testTag("lyrics_share_button"),
                onClick = onOpenShareSheet,
            ) {
                Image(
                    painter = rememberVectorPainter(AmIcons.Share),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(Color.White.copy(alpha = 0.92f)),
                    modifier = Modifier.size(15.dp),
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = "分享",
                    color = Color.White.copy(alpha = 0.92f),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun TimingOffsetGlassControls(
    userOffsetMs: Long,
    backdrop: LiquidBackdrop?,
    onAdjustOffsetMs: (Long) -> Unit,
    onResetOffsetMs: () -> Unit,
) {
    val hasOffset = userOffsetMs != 0L
    val formattedOffset = formatOffsetSeconds(userOffsetMs)
    val offsetTint by animateColorAsState(
        targetValue = if (hasOffset) LyricsPillActiveInk else Color.White.copy(alpha = 0.84f),
        animationSpec = spring(dampingRatio = 0.85f, stiffness = 420f),
        label = "lyrics_offset_value_fg",
    )

    Row(
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OffsetStepGlassButton(
            icon = AmIcons.Minus,
            contentDescription = "歌词提前0.1秒",
            testTag = "lyrics_offset_minus",
            backdrop = backdrop,
            onClick = { onAdjustOffsetMs(-LyricsUiContract.OFFSET_STEP_MS) },
        )

        LiquidGlassButton(
            onClick = onResetOffsetMs,
            enabled = hasOffset,
            shape = AmShapes.Pill,
            style = if (hasOffset) LiquidGlassStyle.PROMINENT_LIGHT else LiquidGlassStyle.ON_ARTWORK,
            tintColor = if (hasOffset) Color.White else Color.White.copy(alpha = 0.24f),
            backdrop = backdrop,
            blurRadius = 5.dp,
            refractionHeight = 8.dp,
            refractionAmount = 16.dp,
            allowVerticalScrollYield = false,
            contentDescription = "歌词时间偏移 $formattedOffset",
            contentPadding = PaddingValues(horizontal = 10.dp),
            minHeight = LyricsControlHeight,
            modifier = Modifier
                .height(LyricsControlHeight)
                .testTag("lyrics_offset_value"),
        ) {
            Text(
                text = formattedOffset,
                style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.SemiBold).tabularNumbers,
                color = offsetTint,
                maxLines = 1,
            )
        }

        OffsetStepGlassButton(
            icon = AmIcons.Plus,
            contentDescription = "歌词延后0.1秒",
            testTag = "lyrics_offset_plus",
            backdrop = backdrop,
            onClick = { onAdjustOffsetMs(LyricsUiContract.OFFSET_STEP_MS) },
        )
    }
}

@Composable
private fun OffsetStepGlassButton(
    icon: ImageVector,
    contentDescription: String,
    testTag: String,
    backdrop: LiquidBackdrop?,
    onClick: () -> Unit,
) {
    LiquidGlassButton(
        onClick = onClick,
        shape = AmShapes.Pill,
        style = LiquidGlassStyle.ON_ARTWORK,
        tintColor = Color.White.copy(alpha = 0.16f),
        backdrop = backdrop,
        blurRadius = 5.dp,
        refractionHeight = 8.dp,
        refractionAmount = 16.dp,
        allowVerticalScrollYield = false,
        contentDescription = contentDescription,
        contentPadding = PaddingValues(horizontal = 9.dp),
        minHeight = LyricsControlHeight,
        modifier = Modifier
            .height(LyricsControlHeight)
            .widthIn(min = LyricsControlHeight)
            .testTag(testTag),
    ) {
        Image(
            painter = rememberVectorPainter(icon),
            contentDescription = null,
            colorFilter = ColorFilter.tint(Color.White.copy(alpha = 0.92f)),
            modifier = Modifier.size(14.dp),
        )
    }
}

@Composable
private fun GlassControlPill(
    active: Boolean,
    contentDescription: String,
    backdrop: LiquidBackdrop?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(horizontal = 12.dp),
    content: @Composable RowScope.() -> Unit,
) {
    LiquidGlassButton(
        onClick = onClick,
        shape = AmShapes.Pill,
        style = if (active) LiquidGlassStyle.PROMINENT_LIGHT else LiquidGlassStyle.ON_ARTWORK,
        tintColor = if (active) Color.White else Color.White.copy(alpha = 0.16f),
        backdrop = backdrop,
        blurRadius = 5.dp,
        refractionHeight = 8.dp,
        refractionAmount = 16.dp,
        allowVerticalScrollYield = false,
        contentDescription = contentDescription,
        contentPadding = contentPadding,
        minHeight = LyricsControlHeight,
        modifier = modifier.height(LyricsControlHeight),
        content = content,
    )
}

@Composable
private fun BilingualToggleChip(
    label: String,
    active: Boolean,
    enabled: Boolean,
    tag: String,
    backdrop: LiquidBackdrop?,
    onClick: () -> Unit,
) {
    val targetFg = when {
        active -> LyricsPillActiveInk
        enabled -> Color.White.copy(alpha = 0.92f)
        else -> Color.White.copy(alpha = 0.38f)
    }
    val fg by animateColorAsState(
        targetValue = targetFg,
        animationSpec = spring(dampingRatio = 0.85f, stiffness = 420f),
        label = "lyrics_popover_chip_fg",
    )

    LiquidGlassButton(
        onClick = onClick,
        enabled = enabled,
        shape = AmShapes.Pill,
        style = if (active) LiquidGlassStyle.PROMINENT_LIGHT else LiquidGlassStyle.ON_ARTWORK,
        tintColor = if (active) Color.White else Color.White.copy(alpha = 0.16f),
        backdrop = backdrop,
        blurRadius = 5.dp,
        refractionHeight = 8.dp,
        refractionAmount = 16.dp,
        allowVerticalScrollYield = false,
        contentDescription = label,
        contentPadding = PaddingValues(horizontal = 12.dp),
        minHeight = 32.dp,
        modifier = Modifier
            .height(32.dp)
            .testTag(tag),
    ) {
        Text(
            text = label,
            color = fg,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

internal fun formatOffsetSeconds(offsetMs: Long): String {
    val clamped = offsetMs.coerceIn(LyricsUiContract.MIN_USER_OFFSET_MS, LyricsUiContract.MAX_USER_OFFSET_MS)
    val sign = if (clamped >= 0L) "+" else "-"
    return String.format(Locale.US, "%s%.1fs", sign, kotlin.math.abs(clamped / 1000.0))
}
