package com.amplayer.navidrome.ui.local

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import ui.feice.mochi.basic.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.designsystem.components.AmNowPlayingEqualizerBars
import com.amplayer.navidrome.core.designsystem.components.amTrackRowPressIndication
import com.amplayer.navidrome.core.designsystem.cover.AmCoverArtwork
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiChip
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiChipGroup
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.core.model.LibraryTechFilter
import com.amplayer.navidrome.core.model.LocalTechFacets
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.ui.common.AmTrackMoreButton
import com.amplayer.navidrome.ui.common.TrackSwipeActionRow
import ui.feice.mochi.basic.MochiBadge

private val SupportedCodecOrder = listOf("FLAC", "ALAC", "WAV", "AIFF", "DSD", "APE", "WV")
private val SampleRatePresets = listOf(48_000 to "≥48k", 96_000 to "≥96k", 192_000 to "≥192k")

internal fun countActiveLocalTechFilters(filter: LibraryTechFilter): Int {
    var count = 0
    if (filter.hiResOnly) count++
    if (filter.losslessOnly) count++
    if (!filter.codec.isNullOrBlank()) count++
    if (filter.minSampleRateHz != null) count++
    if (filter.minBitDepth != null) count++
    if (filter.channels != null) count++
    return count
}

@Composable
internal fun LocalTechFilterBar(
    filter: LibraryTechFilter,
    facets: LocalTechFacets,
    onFilterChange: (LibraryTechFilter) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = AmTheme.colors
    val activeFilterCount = remember(filter) { countActiveLocalTechFilters(filter) }
    val availableCodecs = remember(facets.codecs) {
        val normalized = facets.codecs.map { it.uppercase() }.toSet()
        if (normalized.isEmpty()) {
            SupportedCodecOrder
        } else {
            val ordered = SupportedCodecOrder.filter { it in normalized }
            val extras = normalized.filterNot { it in SupportedCodecOrder }.sorted()
            ordered + extras
        }
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .testTag("local_tech_filter_bar"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        WeiloMochiChipGroup(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(0.dp),
            spacing = 8.dp,
        ) {
            TechFilterChip(
                label = stringResource(R.string.local_tech_filter_all),
                selected = activeFilterCount == 0,
                testTag = "local_tech_chip_all",
                onClick = { onFilterChange(LibraryTechFilter()) },
            )
            TechFilterChip(
                label = stringResource(R.string.local_tech_filter_hires),
                selected = filter.hiResOnly,
                testTag = "local_tech_chip_hires",
                onClick = {
                    onFilterChange(
                        filter.copy(hiResOnly = !filter.hiResOnly),
                    )
                },
            )
            TechFilterChip(
                label = stringResource(R.string.local_tech_filter_lossless),
                selected = filter.losslessOnly,
                testTag = "local_tech_chip_lossless",
                onClick = {
                    onFilterChange(
                        filter.copy(losslessOnly = !filter.losslessOnly),
                    )
                },
            )
            availableCodecs.forEach { codec ->
                val selected = filter.codec.equals(codec, ignoreCase = true)
                TechFilterChip(
                    label = codec,
                    selected = selected,
                    testTag = "local_tech_chip_codec_${codec.lowercase()}",
                    onClick = {
                        onFilterChange(
                            filter.copy(codec = if (selected) null else codec),
                        )
                    },
                )
            }
            SampleRatePresets.forEach { (hz, label) ->
                val selected = filter.minSampleRateHz == hz
                TechFilterChip(
                    label = label,
                    selected = selected,
                    testTag = "local_tech_chip_rate_$hz",
                    onClick = {
                        onFilterChange(
                            filter.copy(minSampleRateHz = if (selected) null else hz),
                        )
                    },
                )
            }
            val bit24Selected = (filter.minBitDepth ?: 0) >= 24
            TechFilterChip(
                label = "24-bit+",
                selected = bit24Selected,
                testTag = "local_tech_chip_bit24",
                onClick = {
                    onFilterChange(
                        filter.copy(minBitDepth = if (bit24Selected) null else 24),
                    )
                },
            )
        }
        MochiBadge(
            text = activeFilterCount.takeIf { it > 0 }?.toString(),
            color = colors.brandPrimary,
            contentColor = colors.onBrandPrimary,
            modifier = Modifier
                .padding(start = 8.dp)
                .testTag("local_tech_filter_active_badge"),
        )
    }
}

@Composable
private fun TechFilterChip(
    label: String,
    selected: Boolean,
    testTag: String,
    onClick: () -> Unit,
) {
    WeiloMochiChip(
        label = label,
        selected = selected,
        onClick = onClick,
        modifier = Modifier.testTag(testTag),
    )
}

@Composable
internal fun LocalTechSongRow(
    song: Song,
    isCurrent: Boolean,
    isPlaying: Boolean,
    deferColdLoad: Boolean,
    onClick: () -> Unit,
    onOpenMenu: (anchorYFraction: Float, anchorBoundsInRoot: Rect) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = AmTheme.colors
    val techSummary = remember(song) { LocalFolderBrowserLogic.formatTechSpecSummary(song) }
    val subtitle = remember(song.displayArtist, techSummary) {
        listOfNotNull(
            song.displayArtist.takeIf { it.isNotBlank() },
            techSummary,
        ).joinToString(" · ")
    }

    TrackSwipeActionRow(
        itemKey = "local_tech_${song.serverId.value}_${song.id}",
        song = song,
        onPlayNext = null,
        onPlayLater = null,
        isDownloadSupported = false,
    ) {
        val rowInteraction = remember { MutableInteractionSource() }
        val rowIndication = amTrackRowPressIndication()
        Row(
            modifier = modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 56.dp)
                    .clip(AmShapes.ArtworkThumb)
                    .clickable(
                        interactionSource = rowInteraction,
                        indication = rowIndication,
                        onClick = onClick,
                    )
                    .padding(vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AmCoverArtwork(
                    request = SubsonicCoverRequest.from(song, CoverArtTier.THUMBNAIL_240),
                    contentDescription = song.title,
                    shape = AmShapes.ArtworkThumb,
                    deferColdLoad = deferColdLoad,
                    modifier = Modifier.size(44.dp),
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = song.title,
                        style = AmTheme.typography.body.copy(
                            fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                        ),
                        color = if (isCurrent) colors.brandText else colors.labelPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (subtitle.isNotEmpty()) {
                        Text(
                            text = subtitle,
                            style = AmTheme.typography.caption1.tabularNumbers,
                            color = colors.labelSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (isCurrent) {
                    AmNowPlayingEqualizerBars(isPlaying = isPlaying)
                    Spacer(modifier = Modifier.width(4.dp))
                }
            }
            AmTrackMoreButton(
                contentDescription = song.title,
                tint = colors.labelSecondary,
                anchorId = "local_song_${song.id}",
                onOpenMenu = onOpenMenu,
            )
        }
    }
}
