package com.amplayer.navidrome.ui.player

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.components.rememberAmHaptics
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.core.liquidglass.components.LiquidGlassButton
import com.amplayer.navidrome.core.liquidglass.components.LiquidGlassStyle
import com.amplayer.navidrome.core.liquidglass.tuning.LocalLiquidGlassTuning
import com.amplayer.navidrome.core.playback.sync.RemotePlayQueuePrompt
import ui.feice.mochi.basic.Text

/**
 * Non-intrusive Mochi / Liquid Glass banner prompting the user to resume a newer cloud play queue
 * saved by another OpenSubsonic / plugin client.
 *
 * Uses zero idle animations to keep 120Hz frame pacing and idle GPU/CPU cost at zero.
 *
 * @param onArtworkGlass When `true`, styles for the dark blurred Now Playing Queue panel; when
 * `false`, styles as a subtle floating top pill over light/dark/OLED browse screens.
 */
@Composable
fun CloudQueueSyncBanner(
    prompt: RemotePlayQueuePrompt,
    onResume: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    onArtworkGlass: Boolean = true,
) {
    val haptics = rememberAmHaptics()
    val colors = AmTheme.colors
    val onArtworkBlur = LocalLiquidGlassTuning.current.optics.onArtworkButton.blurRadius

    val title = prompt.changedBy?.trim()?.takeIf { it.isNotEmpty() }?.let { clientName ->
        stringResource(R.string.cloud_queue_prompt_resume_from, clientName, prompt.trackCount)
    } ?: stringResource(R.string.cloud_queue_prompt_resume_unknown, prompt.trackCount)

    val subtitle = prompt.currentSong?.let { song ->
        if (song.displayArtist.isNotBlank()) "${song.title} · ${song.displayArtist}" else song.title
    }

    val containerBg = when {
        onArtworkGlass -> Color.White.copy(alpha = 0.14f)
        colors.isDark -> colors.surfaceElevated.copy(alpha = 0.94f)
        else -> colors.surfaceElevated.copy(alpha = 0.96f)
    }
    val borderColor = when {
        onArtworkGlass -> Color.White.copy(alpha = 0.22f)
        colors.isDark -> Color.White.copy(alpha = 0.12f)
        else -> Color.Black.copy(alpha = 0.08f)
    }
    val primaryTextColor = if (onArtworkGlass) Color.White else colors.labelPrimary
    val secondaryTextColor = if (onArtworkGlass) Color.White.copy(alpha = 0.72f) else colors.labelSecondary
    val iconTint = if (onArtworkGlass) Color.White.copy(alpha = 0.90f) else colors.brandPrimary
    val dismissLabel = stringResource(R.string.cloud_queue_prompt_dismiss_cd)
    val resumeLabel = stringResource(R.string.cloud_queue_prompt_resume_action)
    val bannerShape = AmShapes.SettingsSectionCard

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(bannerShape)
            .background(containerBg)
            .border(width = 0.75.dp, color = borderColor, shape = bannerShape)
            .padding(horizontal = 12.dp, vertical = 10.dp)
            .testTag("cloud_queue_sync_banner"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Image(
            painter = rememberVectorPainter(WeiloMochiIcons.sync()),
            contentDescription = null,
            colorFilter = ColorFilter.tint(iconTint),
            modifier = Modifier.size(18.dp),
        )

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = AmTheme.typography.subhead.tabularNumbers.copy(fontWeight = FontWeight.SemiBold),
                color = primaryTextColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = AmTheme.typography.caption1,
                    color = secondaryTextColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        if (onArtworkGlass) {
            LiquidGlassButton(
                onClick = {
                    haptics.tick()
                    onResume()
                },
                shape = AmShapes.Pill,
                style = LiquidGlassStyle.ON_ARTWORK,
                blurRadius = onArtworkBlur,
                refractionHeight = 6.dp,
                refractionAmount = 12.dp,
                allowVerticalScrollYield = false,
                contentDescription = resumeLabel,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 5.dp),
                minHeight = 28.dp,
                modifier = Modifier.testTag("cloud_queue_prompt_resume"),
            ) {
                Text(
                    text = resumeLabel,
                    style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
                    color = Color.White,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        } else {
            Box(
                modifier = Modifier
                    .clip(AmShapes.Pill)
                    .background(colors.brandPrimary)
                    .clickable {
                        haptics.tick()
                        onResume()
                    }
                    .padding(horizontal = 12.dp, vertical = 6.dp)
                    .testTag("cloud_queue_prompt_resume"),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = resumeLabel,
                    style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.onBrandPrimary,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }

        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(AmShapes.Pill)
                .semantics {
                    role = Role.Button
                    contentDescription = dismissLabel
                }
                .clickable {
                    haptics.tick()
                    onDismiss()
                }
                .testTag("cloud_queue_prompt_dismiss"),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                painter = rememberVectorPainter(AmIcons.Close),
                contentDescription = null,
                colorFilter = ColorFilter.tint(secondaryTextColor),
                modifier = Modifier.size(14.dp),
            )
        }
    }
}
