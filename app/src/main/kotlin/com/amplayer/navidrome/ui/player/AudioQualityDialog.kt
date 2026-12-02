package com.amplayer.navidrome.ui.player

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.kyant.capsule.ContinuousRoundedRectangle

internal fun buildDolbyAtmosBadgeLabel(): AnnotatedString = buildAnnotatedString {
    withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append("Dolby") }
    append(' ')
    withStyle(SpanStyle(fontWeight = FontWeight.Light)) { append("Atmos") }
}

internal fun buildQualityBadgeLabel(mediaInfo: PlayerMediaInfo): AnnotatedString =
    if (mediaInfo.isAtmos) {
        buildDolbyAtmosBadgeLabel()
    } else {
        AnnotatedString(mediaInfo.badgeLabel.takeIf { it.isNotBlank() } ?: DEFAULT_QUALITY_BADGE_LABEL)
    }

@Composable
internal fun NowPlayingMediaInfoDialog(
    mediaInfo: PlayerMediaInfo,
    onDismiss: () -> Unit,
) {
    val badgeShape = remember { ContinuousRoundedRectangle(5.dp) }
    val badgeLabel = remember(mediaInfo.isAtmos, mediaInfo.badgeLabel) {
        buildQualityBadgeLabel(mediaInfo)
    }
    val badgeTint = if (mediaInfo.isAtmos) {
        Color.White.copy(alpha = 0.92f)
    } else {
        Color.White.copy(alpha = 0.88f)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xEE18181C),
        titleContentColor = Color.White,
        textContentColor = Color.White.copy(alpha = 0.80f),
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "技术详情",
                    style = AmTheme.typography.headline.copy(fontWeight = FontWeight.Bold),
                    color = Color.White,
                    modifier = Modifier.testTag("audio_quality_dialog"),
                )
                val badgeContainerModifier = if (mediaInfo.isAtmos) {
                    // Apple Music-style borderless Dolby Atmos emblem without enclosing pill/frame.
                    Modifier
                        .wrapContentWidth()
                        .height(22.dp)
                } else {
                    Modifier
                        .wrapContentWidth()
                        .height(22.dp)
                        .clip(badgeShape)
                        .background(Color.White.copy(alpha = 0.14f), badgeShape)
                        .padding(horizontal = 8.dp)
                }
                Row(
                    modifier = badgeContainerModifier,
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (mediaInfo.isAtmos) {
                        Image(
                            painter = rememberVectorPainter(NowPlayingIcons.DolbyDoubleD),
                            contentDescription = null,
                            colorFilter = ColorFilter.tint(badgeTint),
                            modifier = Modifier.size(width = 13.5.dp, height = 9.6.dp),
                        )
                    }
                    Text(
                        text = badgeLabel,
                        style = AmTheme.typography.badgeMicro.copy(
                            fontSize = if (mediaInfo.isAtmos) 12.sp else 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            lineHeight = 14.sp,
                        ),
                        color = badgeTint,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                MediaInfoSection(title = "媒体源", rows = mediaInfo.sourceRows)
                MediaInfoSection(title = "播放解码", rows = mediaInfo.decoderRows)
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("完成", color = AmTheme.colors.brandPrimary, fontWeight = FontWeight.SemiBold)
            }
        },
    )
}

@Composable
private fun MediaInfoSection(title: String, rows: List<Pair<String, String>>) {
    val secondaryColor = Color.White.copy(alpha = 0.62f)
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            text = title,
            style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
            color = Color.White,
        )
        if (rows.isEmpty()) {
            Text(text = "暂无信息", style = AmTheme.typography.caption1, color = secondaryColor)
        }
        for ((label, value) in rows) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = label,
                    modifier = Modifier.weight(0.4f),
                    style = AmTheme.typography.caption1,
                    color = secondaryColor,
                )
                Text(
                    text = value,
                    modifier = Modifier.weight(0.6f),
                    style = AmTheme.typography.caption1.tabularNumbers.copy(fontWeight = FontWeight.SemiBold),
                    color = Color.White,
                    textAlign = TextAlign.End,
                )
            }
        }
    }
}
