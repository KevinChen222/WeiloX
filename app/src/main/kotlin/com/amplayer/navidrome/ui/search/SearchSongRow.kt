package com.amplayer.navidrome.ui.search

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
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
import com.amplayer.navidrome.core.designsystem.theme.AmHardwareShapes
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.ui.common.AmTrackMoreButton
import ui.feice.mochi.basic.Text

@Composable
internal fun SearchSongResultRow(
    song: Song,
    subtitle: String,
    isCurrent: Boolean,
    isPlaying: Boolean,
    moreButtonTag: String,
    onTap: () -> Unit,
    onOpenMenu: (Float, Rect) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = AmTheme.colors
    val rowInteraction = remember { MutableInteractionSource() }
    val rowIndication = amTrackRowPressIndication()
    val moreActionsLabel = stringResource(R.string.bm_more_actions)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .clip(AmHardwareShapes.SearchField)
                .clickable(
                    interactionSource = rowInteraction,
                    indication = rowIndication,
                    onClick = onTap,
                )
                .padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            AmCoverArtwork(
                request = SubsonicCoverRequest.from(song, CoverArtTier.THUMBNAIL_240),
                contentDescription = song.title,
                shape = AmShapes.ArtworkThumb,
                modifier = Modifier.size(44.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = song.title,
                    style = AmTheme.typography.body.copy(
                        fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                    ),
                    color = if (isCurrent) colors.brandText else colors.labelPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = subtitle,
                    style = AmTheme.typography.caption1,
                    color = colors.labelSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (isCurrent) {
                AmNowPlayingEqualizerBars(isPlaying = isPlaying)
            }
        }
        AmTrackMoreButton(
            tint = colors.labelSecondary,
            anchorId = moreButtonTag,
            testTag = moreButtonTag,
            contentDescription = moreActionsLabel,
            onClickLabel = moreActionsLabel,
            onOpenMenu = onOpenMenu,
        )
    }
}
