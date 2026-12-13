package com.amplayer.navidrome.core.lyrics.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.liquidglass.components.LiquidGlassButton
import com.amplayer.navidrome.core.liquidglass.components.LiquidGlassStyle
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.tuning.LocalLiquidGlassTuning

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
            textAlign = TextAlign.Center,
        )
        if (!subtitle.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = subtitle,
                color = Color.White.copy(alpha = 0.54f),
                fontSize = 14.sp,
                textAlign = TextAlign.Center,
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
