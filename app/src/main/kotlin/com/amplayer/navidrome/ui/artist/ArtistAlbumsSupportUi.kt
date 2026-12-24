package com.amplayer.navidrome.ui.artist

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiActivityIndicator
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.weiloMochiButtonColors
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.ui.plugin.PluginAuthTab
import com.amplayer.navidrome.ui.plugin.PluginErrorRemediation
import com.amplayer.navidrome.ui.plugin.toInitialAuthTab
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.Text

@Composable
internal fun artistTonalButtonColors(primaryInk: Color, container: Color) =
    weiloMochiButtonColors(style = MochiButtonStyle.Tonal).copy(container = container, content = primaryInk)

@Composable
internal fun ArtistAlbumsErrorBlock(
    errorMessage: String,
    errorRemediation: PluginErrorRemediation?,
    onOpenPluginAuth: ((PluginAuthTab?) -> Unit)?,
    onRetry: (() -> Unit)?,
    primaryInk: Color,
    secondaryInk: Color,
    secondaryCircleFill: Color,
) {
    val actionColors = artistTonalButtonColors(primaryInk, secondaryCircleFill)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = ARTIST_CONTENT_HORIZONTAL_PADDING, vertical = 28.dp)
            .testTag("artist_detail_error_state"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = stringResource(R.string.artist_detail_load_failed),
            style = AmTheme.typography.headline.copy(fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center),
            color = primaryInk,
        )
        Text(
            text = errorMessage,
            style = AmTheme.typography.subhead.copy(textAlign = TextAlign.Center),
            color = secondaryInk,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            if (errorRemediation != null && onOpenPluginAuth != null) {
                val label = when (errorRemediation) {
                    PluginErrorRemediation.SIGN_IN -> stringResource(R.string.plugin_error_action_sign_in)
                    PluginErrorRemediation.CONFIGURE_VARS -> stringResource(R.string.plugin_error_action_configure)
                }
                WeiloMochiButton(
                    onClick = { onOpenPluginAuth(errorRemediation.toInitialAuthTab()) },
                    style = MochiButtonStyle.Filled,
                    minHeight = 38.dp,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    modifier = Modifier.testTag("artist_detail_remediate_btn"),
                ) {
                    Text(label, style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold), color = Color.White)
                }
            }
            if (onRetry != null) {
                WeiloMochiButton(
                    onClick = onRetry,
                    style = MochiButtonStyle.Tonal,
                    colors = actionColors,
                    minHeight = 38.dp,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    modifier = Modifier.testTag("artist_detail_retry_btn"),
                ) {
                    Text(stringResource(R.string.bm_retry), style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold), color = primaryInk)
                }
            }
        }
    }
}

@Composable
internal fun ArtistAlbumsEmptyBlock(secondaryInk: Color, modifier: Modifier = Modifier) {
    Box(modifier = modifier.fillMaxWidth().padding(vertical = 32.dp), contentAlignment = Alignment.Center) {
        Text(stringResource(R.string.bm_artist_no_albums), style = AmTheme.typography.subhead, color = secondaryInk)
    }
}

@Composable
internal fun ArtistDiscographyRailPaginationCard(
    isLoadingMore: Boolean,
    hasMore: Boolean,
    loadMoreError: String?,
    onLoadMore: (() -> Unit)?,
    cardWidth: Dp,
    cardCornerRadius: Dp,
    primaryInk: Color,
    secondaryInk: Color,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .width(cardWidth)
            .heightIn(min = 96.dp)
            .clip(RoundedCornerShape(cardCornerRadius))
            .background(AmTheme.colors.surfaceElevated)
            .testTag("artist_disc_rail_pagination_card"),
        contentAlignment = Alignment.Center,
    ) {
        if (isLoadingMore) {
            WeiloMochiActivityIndicator(size = 18.dp, color = primaryInk)
        } else if (hasMore && onLoadMore != null) {
            val buttonColors = artistTonalButtonColors(primaryInk, primaryInk.copy(alpha = 0.10f))
            Column(
                modifier = Modifier.padding(horizontal = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (!loadMoreError.isNullOrBlank()) {
                    Text(
                        text = loadMoreError,
                        color = secondaryInk,
                        maxLines = 2,
                        style = AmTheme.typography.caption1.copy(textAlign = TextAlign.Center),
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                WeiloMochiButton(
                    onClick = onLoadMore,
                    style = MochiButtonStyle.Tonal,
                    colors = buttonColors,
                    yieldToScroll = true,
                    minHeight = 34.dp,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    modifier = Modifier.testTag("artist_rail_load_more_albums_btn"),
                ) {
                    Text(
                        text = stringResource(
                            if (!loadMoreError.isNullOrBlank()) R.string.artist_albums_retry_load_more
                            else R.string.artist_albums_load_more,
                        ),
                        style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
                        color = primaryInk,
                    )
                }
            }
        }
    }
}

@Composable
internal fun ArtistDiscographySkeletonRail(
    metrics: ArtistLayoutMetrics,
    surfaceColor: Color,
    modifier: Modifier = Modifier,
) {
    val cardShape = remember(metrics.cardCornerRadius) { RoundedCornerShape(metrics.cardCornerRadius) }
    LazyRow(
        modifier = modifier.fillMaxWidth().testTag("artist_discography_skeleton_rail"),
        userScrollEnabled = false,
        contentPadding = PaddingValues(horizontal = metrics.horizontalPadding),
        horizontalArrangement = Arrangement.spacedBy(metrics.cardSpacing),
    ) {
        items(count = 4, contentType = { "artist_discography_skeleton_card" }) {
            Column(modifier = Modifier.width(metrics.regularCardWidth)) {
                Box(modifier = Modifier.fillMaxWidth().aspectRatio(1f).clip(cardShape).background(surfaceColor))
                Spacer(modifier = Modifier.height(8.dp))
                Box(modifier = Modifier.fillMaxWidth(0.72f).height(12.dp).clip(RoundedCornerShape(4.dp)).background(surfaceColor))
                Spacer(modifier = Modifier.height(4.dp))
                Box(modifier = Modifier.fillMaxWidth(0.42f).height(10.dp).clip(RoundedCornerShape(4.dp)).background(surfaceColor))
            }
        }
    }
}

@Composable
internal fun ArtistAlbumsPaginationFooter(
    isLoadingMoreAlbums: Boolean,
    hasMoreAlbums: Boolean,
    loadMoreAlbumsError: String?,
    sortedAlbumsCount: Int,
    onLoadMoreAlbums: (() -> Unit)?,
    primaryInk: Color,
    secondaryInk: Color,
    secondaryCircleFill: Color,
) {
    val footerButtonColors = artistTonalButtonColors(primaryInk, secondaryCircleFill)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = ARTIST_CONTENT_HORIZONTAL_PADDING, vertical = 10.dp)
            .testTag("artist_albums_pagination_footer"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        when {
            isLoadingMoreAlbums -> Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                WeiloMochiActivityIndicator(size = 16.dp, color = primaryInk)
                Text(stringResource(R.string.artist_albums_loading_more), style = AmTheme.typography.caption1, color = secondaryInk)
            }
            hasMoreAlbums && onLoadMoreAlbums != null -> {
                if (!loadMoreAlbumsError.isNullOrBlank()) {
                    Text(
                        text = loadMoreAlbumsError,
                        color = secondaryInk,
                        style = AmTheme.typography.caption1.copy(textAlign = TextAlign.Center),
                    )
                }
                WeiloMochiButton(
                    onClick = onLoadMoreAlbums,
                    style = MochiButtonStyle.Tonal,
                    colors = footerButtonColors,
                    yieldToScroll = true,
                    minHeight = 40.dp,
                    contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp),
                    modifier = Modifier.testTag("artist_load_more_albums_btn"),
                ) {
                    val labelRes = if (!loadMoreAlbumsError.isNullOrBlank()) R.string.artist_albums_retry_load_more
                    else R.string.artist_albums_load_more
                    Text(stringResource(labelRes), style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold), color = primaryInk)
                }
            }
            !hasMoreAlbums && sortedAlbumsCount > 20 -> Text(
                text = stringResource(R.string.artist_albums_all_loaded, sortedAlbumsCount),
                style = AmTheme.typography.caption1,
                color = secondaryInk,
            )
        }
    }
}

@Composable
internal fun ArtistSongsPaginationFooter(
    isLoadingMoreSongs: Boolean,
    hasMoreSongs: Boolean,
    loadMoreSongsError: String?,
    onLoadMoreSongs: (() -> Unit)?,
    primaryInk: Color,
    secondaryInk: Color,
    secondaryCircleFill: Color,
) {
    val songFooterButtonColors = artistTonalButtonColors(primaryInk, secondaryCircleFill)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = ARTIST_CONTENT_HORIZONTAL_PADDING, vertical = 10.dp)
            .testTag("artist_songs_pagination_footer"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (isLoadingMoreSongs) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                WeiloMochiActivityIndicator(size = 16.dp, color = primaryInk)
                Text(
                    text = stringResource(R.string.playlist_songs_loading_more),
                    style = AmTheme.typography.caption1,
                    color = secondaryInk,
                )
            }
        } else if (hasMoreSongs && onLoadMoreSongs != null) {
            if (!loadMoreSongsError.isNullOrBlank()) {
                Text(
                    text = loadMoreSongsError,
                    style = AmTheme.typography.caption1.copy(textAlign = TextAlign.Center),
                    color = secondaryInk,
                )
            }
            WeiloMochiButton(
                onClick = onLoadMoreSongs,
                style = MochiButtonStyle.Tonal,
                colors = songFooterButtonColors,
                yieldToScroll = true,
                minHeight = 40.dp,
                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp),
                modifier = Modifier.testTag("artist_load_more_songs_btn"),
            ) {
                Text(
                    text = stringResource(
                        if (!loadMoreSongsError.isNullOrBlank()) {
                            R.string.playlist_songs_retry_load_more
                        } else {
                            R.string.playlist_songs_load_more
                        },
                    ),
                    style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                    color = primaryInk,
                )
            }
        }
    }
}
