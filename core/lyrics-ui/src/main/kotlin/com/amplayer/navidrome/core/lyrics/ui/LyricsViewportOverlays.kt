package com.amplayer.navidrome.core.lyrics.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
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
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.tuning.LocalLiquidGlassTuning

/**
 * Manual-scroll center timeline guide line & clickable Liquid Glass jump capsule.
 */
@Composable
internal fun ManualTimelineIndicator(
    timestampMs: Long,
    onJumpClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val liquidBackdrop = LocalLiquidBackdrop.current
    val onArtworkBlur = LocalLiquidGlassTuning.current.optics.onArtworkButton.blurRadius
    val formattedTimestamp = formatLyricsTimestamp(timestampMs)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier
                .weight(1f)
                .height(1.dp)
                .background(Color.White.copy(alpha = 0.28f)),
        )
        LiquidGlassButton(
            onClick = onJumpClick,
            shape = AmShapes.Pill,
            style = LiquidGlassStyle.ON_ARTWORK,
            tintColor = Color.White.copy(alpha = 0.16f),
            backdrop = liquidBackdrop,
            blurRadius = onArtworkBlur,
            refractionHeight = 7.dp,
            refractionAmount = 14.dp,
            allowVerticalScrollYield = false,
            contentDescription = "跳转到 $formattedTimestamp",
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 5.dp),
            minHeight = 28.dp,
            modifier = Modifier.testTag("lyrics_timeline_jump_pill"),
        ) {
            Image(
                painter = rememberVectorPainter(AmIcons.Play),
                contentDescription = null,
                colorFilter = ColorFilter.tint(Color.White),
                modifier = Modifier.size(10.dp),
            )
            Spacer(modifier = Modifier.width(5.dp))
            Text(
                text = formattedTimestamp,
                style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.SemiBold).tabularNumbers,
                color = Color.White,
                maxLines = 1,
            )
        }
    }
}

/**
 * Calm Apple Music style placeholder displayed while loading or when a track has no lyrics.
 */
@Composable
internal fun LyricsEmptyPlaceholder(
    title: String,
    subtitle: String?,
    actionLabel: String?,
    onAction: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val liquidBackdrop = LocalLiquidBackdrop.current

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 32.dp)
            .testTag("lyrics_empty_placeholder"),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = title,
            color = Color.White.copy(alpha = 0.85f),
            fontSize = 20.sp,
            fontWeight = FontWeight.SemiBold,
        )
        if (!subtitle.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = subtitle,
                color = Color.White.copy(alpha = 0.54f),
                fontSize = 14.sp,
            )
        }
        if (actionLabel != null && onAction != null) {
            val onArtworkOptics = LocalLiquidGlassTuning.current.optics.onArtworkButton
            Spacer(modifier = Modifier.height(16.dp))
            LiquidGlassButton(
                onClick = onAction,
                shape = AmShapes.Pill,
                style = LiquidGlassStyle.ON_ARTWORK,
                tintColor = Color.White.copy(alpha = 0.16f),
                backdrop = liquidBackdrop,
                blurRadius = onArtworkOptics.blurRadius,
                refractionHeight = onArtworkOptics.refractionHeight,
                refractionAmount = onArtworkOptics.refractionAmount,
                allowVerticalScrollYield = false,
                contentDescription = actionLabel,
                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 9.dp),
                minHeight = 38.dp,
                modifier = Modifier.testTag("lyrics_retry_button"),
            ) {
                Text(
                    text = actionLabel,
                    color = Color.White,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
            }
        }
    }
}
