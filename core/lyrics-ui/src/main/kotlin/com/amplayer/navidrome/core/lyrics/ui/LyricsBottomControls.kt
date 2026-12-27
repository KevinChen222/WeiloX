package com.amplayer.navidrome.core.lyrics.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.spring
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
import com.amplayer.navidrome.core.designsystem.automation.AutomationTargetHookSpec
import com.amplayer.navidrome.core.designsystem.automation.automationTargetHook
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.core.liquidglass.components.LiquidGlassButton
import com.amplayer.navidrome.core.liquidglass.components.LiquidGlassStyle
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.tuning.LocalLiquidGlassTuning
import java.util.Locale

private val LyricsPillActiveInk = Color(0xFF16161B)
private val LyricsControlHeight = 34.dp

/**
 * Floating iOS 26 Liquid Glass bottom toolbar for the Apple Music live lyrics view:
 * - Left: 「译 / 音」 toggle pills (each shown only when the current lyrics track provides
 *   translation / pronunciation annotations)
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
    val visibility = LyricsFloatingActionMath.resolveButtonsVisibility(
        hasLyricsTrack = true,
        hasTranslation = hasTranslation,
        hasRomanization = hasRomanization,
    )

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.Start,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Left: Bilingual 「译 / 音」 Liquid Glass pills (only shown when present in track)
            if (visibility.hasAnyButton) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (visibility.showTranslationButton) {
                        val translationCd = androidx.compose.ui.res.stringResource(R.string.lyrics_toggle_translation)
                        val translationTint by animateColorAsState(
                            targetValue = if (showTranslation) LyricsPillActiveInk else Color.White.copy(alpha = 0.90f),
                            animationSpec = spring(dampingRatio = 0.85f, stiffness = 420f),
                            label = "lyrics_translation_fg",
                        )
                        GlassControlPill(
                            active = showTranslation,
                            contentDescription = translationCd,
                            backdrop = liquidBackdrop,
                            modifier = Modifier
                                .testTag("lyrics_toggle_translation")
                                .automationTargetHook(
                                    AutomationTargetHookSpec(
                                        id = "player.lyrics.toggle_translation",
                                        role = "switch",
                                        label = translationCd,
                                        enabled = true,
                                        checked = showTranslation,
                                        onClick = onToggleTranslation,
                                    ),
                                ),
                            onClick = onToggleTranslation,
                        ) {
                            Text(
                                text = androidx.compose.ui.res.stringResource(R.string.lyrics_translation_short),
                                color = translationTint,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                            )
                        }
                    }

                    if (visibility.showRomanizationButton) {
                        val romanizationCd = androidx.compose.ui.res.stringResource(R.string.lyrics_toggle_romanization)
                        val romanizationTint by animateColorAsState(
                            targetValue = if (showRomanization) LyricsPillActiveInk else Color.White.copy(alpha = 0.90f),
                            animationSpec = spring(dampingRatio = 0.85f, stiffness = 420f),
                            label = "lyrics_romanization_fg",
                        )
                        GlassControlPill(
                            active = showRomanization,
                            contentDescription = romanizationCd,
                            backdrop = liquidBackdrop,
                            modifier = Modifier
                                .testTag("lyrics_toggle_romanization")
                                .automationTargetHook(
                                    AutomationTargetHookSpec(
                                        id = "player.lyrics.toggle_romanization",
                                        role = "switch",
                                        label = romanizationCd,
                                        enabled = true,
                                        checked = showRomanization,
                                        onClick = onToggleRomanization,
                                    ),
                                ),
                            onClick = onToggleRomanization,
                        ) {
                            Text(
                                text = androidx.compose.ui.res.stringResource(R.string.lyrics_romanization_short),
                                color = romanizationTint,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                            )
                        }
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
                Spacer(modifier = Modifier.width(if (visibility.hasAnyButton) 8.dp else 1.dp))
            }

            // Right: Share lyrics poster card Liquid Glass pill
            GlassControlPill(
                active = false,
                contentDescription = androidx.compose.ui.res.stringResource(R.string.lyrics_action_share_card),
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
                    text = androidx.compose.ui.res.stringResource(R.string.lyrics_action_share_short),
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
            contentDescription = androidx.compose.ui.res.stringResource(R.string.lyrics_offset_earlier),
            testTag = "lyrics_offset_minus",
            backdrop = backdrop,
            onClick = { onAdjustOffsetMs(-LyricsUiContract.OFFSET_STEP_MS) },
        )

        val onArtworkOptics = LocalLiquidGlassTuning.current.optics.onArtworkButton
        LiquidGlassButton(
            onClick = onResetOffsetMs,
            enabled = hasOffset,
            shape = AmShapes.Pill,
            style = if (hasOffset) LiquidGlassStyle.PROMINENT_LIGHT else LiquidGlassStyle.ON_ARTWORK,
            tintColor = if (hasOffset) Color.White else Color.White.copy(alpha = 0.24f),
            backdrop = backdrop,
            blurRadius = onArtworkOptics.blurRadius,
            refractionHeight = onArtworkOptics.refractionHeight,
            refractionAmount = onArtworkOptics.refractionAmount,
            allowVerticalScrollYield = false,
            contentDescription = androidx.compose.ui.res.stringResource(R.string.lyrics_offset_value_cd, formattedOffset),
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
            contentDescription = androidx.compose.ui.res.stringResource(R.string.lyrics_offset_later),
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
    val onArtworkOptics = LocalLiquidGlassTuning.current.optics.onArtworkButton
    LiquidGlassButton(
        onClick = onClick,
        shape = AmShapes.Pill,
        style = LiquidGlassStyle.ON_ARTWORK,
        tintColor = Color.White.copy(alpha = 0.16f),
        backdrop = backdrop,
        blurRadius = onArtworkOptics.blurRadius,
        refractionHeight = onArtworkOptics.refractionHeight,
        refractionAmount = onArtworkOptics.refractionAmount,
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
    val onArtworkOptics = LocalLiquidGlassTuning.current.optics.onArtworkButton
    LiquidGlassButton(
        onClick = onClick,
        shape = AmShapes.Pill,
        style = if (active) LiquidGlassStyle.PROMINENT_LIGHT else LiquidGlassStyle.ON_ARTWORK,
        tintColor = if (active) Color.White else Color.White.copy(alpha = 0.16f),
        backdrop = backdrop,
        blurRadius = onArtworkOptics.blurRadius,
        refractionHeight = onArtworkOptics.refractionHeight,
        refractionAmount = onArtworkOptics.refractionAmount,
        allowVerticalScrollYield = false,
        contentDescription = contentDescription,
        contentPadding = contentPadding,
        minHeight = LyricsControlHeight,
        modifier = modifier.height(LyricsControlHeight),
        content = content,
    )
}

internal fun formatOffsetSeconds(offsetMs: Long): String {
    val clamped = offsetMs.coerceIn(LyricsUiContract.MIN_USER_OFFSET_MS, LyricsUiContract.MAX_USER_OFFSET_MS)
    val sign = if (clamped >= 0L) "+" else "-"
    return String.format(Locale.US, "%s%.1fs", sign, kotlin.math.abs(clamped / 1000.0))
}
