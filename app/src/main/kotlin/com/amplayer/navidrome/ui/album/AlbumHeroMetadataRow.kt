package com.amplayer.navidrome.ui.album

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.model.AudioQualityBadge
import com.amplayer.navidrome.ui.AlbumMetadataFormatter
import com.amplayer.navidrome.ui.player.NowPlayingIcons
import ui.feice.mochi.basic.Text

internal val ALBUM_HERO_METADATA_TOP_SPACING = 5.dp
internal val ALBUM_HERO_METADATA_MIN_HEIGHT = 14.dp

/**
 * Reserves the metadata row slot while songs are still loading (`!hasSongs`) or whenever any
 * metadata chip (genre, year, quality badge) is present, preventing Play/Shuffle vertical jumps
 * on cold entry.
 */
internal fun shouldReserveAlbumHeroMetadataSlot(
    hasSongs: Boolean,
    hasGenre: Boolean,
    hasYear: Boolean,
    hasQualityBadges: Boolean,
): Boolean = !hasSongs || hasGenre || hasYear || hasQualityBadges

@Composable
internal fun AlbumHeroMetadataRowSlot(
    hasSongs: Boolean,
    genreLabel: String?,
    yearLabel: String?,
    qualityItems: List<Pair<AudioQualityBadge, String>>,
    metaInk: Color,
) {
    val hasQualityBadges = qualityItems.isNotEmpty()
    val hasMetadataContent = genreLabel != null || yearLabel != null || hasQualityBadges
    if (
        !shouldReserveAlbumHeroMetadataSlot(
            hasSongs = hasSongs,
            hasGenre = genreLabel != null,
            hasYear = yearLabel != null,
            hasQualityBadges = hasQualityBadges,
        )
    ) {
        return
    }
    Spacer(modifier = Modifier.height(ALBUM_HERO_METADATA_TOP_SPACING))
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = ALBUM_HERO_METADATA_MIN_HEIGHT),
        contentAlignment = Alignment.Center,
    ) {
        if (hasMetadataContent) {
            val metaStyle = AmTheme.typography.caption1.copy(
                fontSize = 11.sp,
                lineHeight = 14.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Row(
                modifier = Modifier.fillMaxWidth().testTag("album_detail_metadata"),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (genreLabel != null) {
                    Text(
                        text = genreLabel,
                        style = metaStyle,
                        color = metaInk,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (yearLabel != null || hasQualityBadges) {
                        Text(AlbumMetadataFormatter.METADATA_DOT_SEPARATOR, style = metaStyle, color = metaInk, maxLines = 1, softWrap = false)
                    }
                }
                if (yearLabel != null) {
                    Text(
                        text = if (hasQualityBadges) "$yearLabel${AlbumMetadataFormatter.METADATA_DOT_SEPARATOR}" else yearLabel,
                        style = metaStyle,
                        color = metaInk,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
                qualityItems.forEachIndexed { index, (badge, qualityLabel) ->
                    if (index > 0) {
                        Text(AlbumMetadataFormatter.METADATA_DOT_SEPARATOR, style = metaStyle, color = metaInk, maxLines = 1, softWrap = false)
                    }
                    when {
                        badge is AudioQualityBadge.DolbyAtmos -> {
                            val fontScale = LocalDensity.current.fontScale
                            val atmosMetrics = remember(fontScale) {
                                NowPlayingIcons.computeDolbyAtmosWordmarkMetrics(
                                    referenceFontSizeSp = 11.0f,
                                    fontScale = fontScale,
                                    heightToFontRatio = 1.07f,
                                    extraBaselineBiasFraction = 0.035f,
                                )
                            }
                            Image(
                                painter = rememberVectorPainter(NowPlayingIcons.DolbyAtmosWordmark),
                                contentDescription = qualityLabel,
                                colorFilter = ColorFilter.tint(metaInk),
                                modifier = Modifier
                                    .size(width = atmosMetrics.widthDp.dp, height = atmosMetrics.heightDp.dp)
                                    .offset(y = atmosMetrics.verticalOffsetDp.dp),
                            )
                        }
                        badge.isLossless -> {
                            Image(
                                painter = rememberVectorPainter(NowPlayingIcons.Lossless),
                                contentDescription = null,
                                colorFilter = ColorFilter.tint(metaInk),
                                modifier = Modifier.size(width = 16.dp, height = 8.5.dp),
                            )
                            Spacer(modifier = Modifier.width(3.dp))
                            Text(qualityLabel, style = metaStyle, color = metaInk, maxLines = 1, softWrap = false)
                        }
                        else -> Text(qualityLabel, style = metaStyle, color = metaInk, maxLines = 1, softWrap = false)
                    }
                }
            }
        }
    }
}
