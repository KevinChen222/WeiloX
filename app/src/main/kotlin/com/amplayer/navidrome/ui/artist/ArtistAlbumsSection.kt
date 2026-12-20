package com.amplayer.navidrome.ui.artist

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.contextmenu.AM_CONTEXT_MENU_PREVIEW_ARTWORK_CORNER_DP
import com.amplayer.navidrome.core.contextmenu.AmContextMenuAlbumPreview
import com.amplayer.navidrome.core.contextmenu.AmContextMenuState
import com.amplayer.navidrome.core.contextmenu.amContextMenuAnchorTrigger
import com.amplayer.navidrome.core.designsystem.cover.AmCoverArtwork
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiActivityIndicator
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.weiloCardPressFeedback
import com.amplayer.navidrome.core.designsystem.mochi.weiloMochiButtonColors
import com.amplayer.navidrome.core.designsystem.theme.AmArtworkRadii
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPalette
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ArtistAlbumSortOrder
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.ui.AlbumQuickPlayMode
import com.amplayer.navidrome.ui.common.SongActions
import com.amplayer.navidrome.ui.formatArtistAlbumCardDisplaySubtitle
import com.amplayer.navidrome.ui.navigation.AlbumTileBoundsRef
import com.amplayer.navidrome.ui.navigation.AlbumZoomAnchor
import com.amplayer.navidrome.ui.navigation.LocalAlbumZoomController
import com.amplayer.navidrome.ui.navigation.albumZoomSourceArtwork
import com.amplayer.navidrome.ui.navigation.withFloatingPreviewOpening
import com.amplayer.navidrome.ui.playlists.PlaylistActions
import com.amplayer.navidrome.ui.plugin.PluginAuthTab
import com.amplayer.navidrome.ui.plugin.PluginErrorRemediation
import com.amplayer.navidrome.ui.plugin.toInitialAuthTab
import com.amplayer.navidrome.ui.showAlbumMenu
import kotlinx.collections.immutable.ImmutableList
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.Text

@Composable
internal fun ArtistAlbumsSectionHeader(
    albumCount: Int,
    hasMoreAlbums: Boolean,
    primaryInk: Color,
    secondaryInk: Color,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                start = ARTIST_CONTENT_HORIZONTAL_PADDING,
                end = ARTIST_CONTENT_HORIZONTAL_PADDING,
                top = 18.dp,
                bottom = 14.dp,
            ),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Bottom,
    ) {
        Text(
            text = stringResource(R.string.bm_artist_albums_section),
            style = AmTheme.typography.title2.copy(
                fontSize = 21.sp,
                lineHeight = 26.sp,
                fontWeight = FontWeight.Bold,
            ),
            color = primaryInk,
        )
        if (albumCount > 0) {
            val countText = if (hasMoreAlbums) {
                stringResource(R.string.artist_albums_loaded_count, albumCount)
            } else {
                stringResource(R.string.artist_albums_total_count, albumCount)
            }
            Text(
                text = countText,
                style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.Medium),
                color = secondaryInk,
                modifier = Modifier.testTag("artist_albums_count_label"),
            )
        }
    }
}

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
    val actionColors = weiloMochiButtonColors(style = MochiButtonStyle.Tonal).copy(
        container = secondaryCircleFill,
        content = primaryInk,
    )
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
            style = AmTheme.typography.headline.copy(
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
            ),
            color = primaryInk,
        )
        Text(
            text = errorMessage,
            style = AmTheme.typography.subhead.copy(textAlign = TextAlign.Center),
            color = secondaryInk,
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (errorRemediation != null && onOpenPluginAuth != null) {
                val remediationLabel = when (errorRemediation) {
                    PluginErrorRemediation.SIGN_IN ->
                        stringResource(R.string.plugin_error_action_sign_in)
                    PluginErrorRemediation.CONFIGURE_VARS ->
                        stringResource(R.string.plugin_error_action_configure)
                }
                WeiloMochiButton(
                    onClick = { onOpenPluginAuth(errorRemediation.toInitialAuthTab()) },
                    style = MochiButtonStyle.Filled,
                    minHeight = 38.dp,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    modifier = Modifier.testTag("artist_detail_remediate_btn"),
                ) {
                    Text(
                        text = remediationLabel,
                        style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                        color = Color.White,
                    )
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
                    Text(
                        text = stringResource(R.string.bm_retry),
                        style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                        color = primaryInk,
                    )
                }
            }
        }
    }
}

@Composable
internal fun ArtistAlbumsEmptyBlock(
    secondaryInk: Color,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 32.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = stringResource(R.string.bm_artist_no_albums),
            style = AmTheme.typography.subhead,
            color = secondaryInk,
        )
    }
}

@Composable
internal fun ArtistAlbumGridRow(
    pair: List<Album>,
    artistKey: String?,
    selectedSortOrder: ArtistAlbumSortOrder,
    artistArtworkPalette: ArtworkPalette,
    primaryInk: Color,
    secondaryInk: Color,
    artworkBorder: Color,
    contextMenu: AmContextMenuState?,
    appMenuBackdrop: LiquidBackdrop?,
    songActions: SongActions,
    playlistActions: PlaylistActions,
    onOpenAlbum: (Album) -> Unit,
    onOpenAlbumWithAnchor: ((Album, AlbumZoomAnchor) -> Unit)?,
    onPlayAlbumQuick: (Album, AlbumQuickPlayMode) -> Unit,
    onGoToArtists: (ServerId, ImmutableList<ArtistRef>) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = ARTIST_CONTENT_HORIZONTAL_PADDING)
            .padding(bottom = ARTIST_ALBUM_GRID_ROW_GAP),
        horizontalArrangement = Arrangement.spacedBy(ARTIST_ALBUM_GRID_COLUMN_GAP),
    ) {
        pair.forEach { album ->
            key(album.id) {
                val sourceKey = "artist_${artistKey ?: album.serverId.value}_album_${album.id}"
                val boundsRef = remember(sourceKey) { AlbumTileBoundsRef() }
                val openAlbumTile: (Album) -> Unit = { target ->
                    val anchor = boundsRef.toAnchor(
                        sourceKey = sourceKey,
                        cornerRadiusDp = AmArtworkRadii.GridCardDp,
                    )
                    if (onOpenAlbumWithAnchor != null && anchor != null) {
                        onOpenAlbumWithAnchor(target, anchor)
                    } else {
                        onOpenAlbum(target)
                    }
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .amContextMenuAnchorTrigger(
                            onTap = { openAlbumTile(album) },
                            onOpenMenu = { anchorY, anchorBounds ->
                                val cardSubtitle = formatArtistAlbumCardDisplaySubtitle(
                                    album = album,
                                    sortOrder = selectedSortOrder,
                                )?.let { "${album.displayArtist} · $it" } ?: album.displayArtist
                                contextMenu?.showAlbumMenu(
                                    album = album,
                                    anchorYFraction = anchorY,
                                    anchorBoundsInRoot = anchorBounds,
                                    isDarkSurface = true,
                                    ambientPalette = artistArtworkPalette,
                                    backdrop = appMenuBackdrop,
                                    previewCard = AmContextMenuAlbumPreview(
                                        title = album.title,
                                        subtitle = cardSubtitle,
                                        coverRequest = SubsonicCoverRequest.from(album, CoverArtTier.GRID_400),
                                        sourceArtworkBoundsInRoot = boundsRef.currentUnclippedBoundsInRoot()
                                            ?: Rect(
                                                anchorBounds.left,
                                                anchorBounds.top,
                                                anchorBounds.right,
                                                anchorBounds.top + anchorBounds.width,
                                            ),
                                        sourceCornerRadiusDp = AmArtworkRadii.GridCardDp,
                                        onPreviewClick = { liveArtworkBounds ->
                                            val anchor = boundsRef.toAnchor(
                                                sourceKey = sourceKey,
                                                cornerRadiusDp = AmArtworkRadii.GridCardDp,
                                            )?.withFloatingPreviewOpening(
                                                liveArtworkBoundsInRoot = liveArtworkBounds,
                                                cornerRadiusDp = AM_CONTEXT_MENU_PREVIEW_ARTWORK_CORNER_DP,
                                            )
                                            if (onOpenAlbumWithAnchor != null && anchor != null) {
                                                onOpenAlbumWithAnchor(album, anchor)
                                                true
                                            } else {
                                                onOpenAlbum(album)
                                                false
                                            }
                                        },
                                    ),
                                    onPlayNext = { onPlayAlbumQuick(it, AlbumQuickPlayMode.PLAY_NEXT) },
                                    onPlayLater = { onPlayAlbumQuick(it, AlbumQuickPlayMode.PLAY_LATER) },
                                    onOpenDetail = openAlbumTile,
                                    onToggleFavorite = songActions::toggleStarAlbum,
                                    onAddToPlaylist = playlistActions::addAlbum,
                                    onGoToArtists = onGoToArtists,
                                )
                            },
                        ),
                ) {
                    val zoomController = LocalAlbumZoomController.current
                    AmCoverArtwork(
                        request = SubsonicCoverRequest.from(album, CoverArtTier.GRID_400),
                        contentDescription = album.title,
                        shape = AmArtworkRadii.GridCardShape,
                        borderColor = artworkBorder,
                        onPainterLoaded = { painter ->
                            zoomController?.registerSourceCoverPainter(sourceKey, painter)
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .albumZoomSourceArtwork(
                                sourceKey = sourceKey,
                                boundsRef = boundsRef,
                            )
                            .weiloCardPressFeedback(shape = AmArtworkRadii.GridCardShape),
                    )
                    Spacer(modifier = Modifier.height(7.dp))
                    Text(
                        text = album.title,
                        style = AmTheme.typography.subhead.copy(
                            fontSize = 14.5.sp,
                            lineHeight = 18.sp,
                            fontWeight = FontWeight.SemiBold,
                        ),
                        color = primaryInk,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val subtitle = formatArtistAlbumCardDisplaySubtitle(album, selectedSortOrder)
                    if (subtitle != null) {
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = subtitle,
                            style = AmTheme.typography.caption1.copy(
                                fontSize = 13.sp,
                                lineHeight = 16.sp,
                            ),
                            color = secondaryInk,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
        if (pair.size == 1) {
            Spacer(modifier = Modifier.weight(1f))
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
    val footerButtonColors = weiloMochiButtonColors(style = MochiButtonStyle.Tonal).copy(
        container = secondaryCircleFill,
        content = primaryInk,
    )
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                horizontal = ARTIST_CONTENT_HORIZONTAL_PADDING,
                vertical = 10.dp,
            )
            .testTag("artist_albums_pagination_footer"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        when {
            isLoadingMoreAlbums -> {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    WeiloMochiActivityIndicator(size = 16.dp, color = primaryInk)
                    Text(
                        text = stringResource(R.string.artist_albums_loading_more),
                        style = AmTheme.typography.caption1,
                        color = secondaryInk,
                    )
                }
            }

            hasMoreAlbums && onLoadMoreAlbums != null -> {
                if (!loadMoreAlbumsError.isNullOrBlank()) {
                    Text(
                        text = loadMoreAlbumsError,
                        style = AmTheme.typography.caption1.copy(
                            textAlign = TextAlign.Center,
                        ),
                        color = secondaryInk,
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
                    Text(
                        text = stringResource(
                            if (!loadMoreAlbumsError.isNullOrBlank()) {
                                R.string.artist_albums_retry_load_more
                            } else {
                                R.string.artist_albums_load_more
                            },
                        ),
                        style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                        color = primaryInk,
                    )
                }
            }

            !hasMoreAlbums && sortedAlbumsCount > 20 -> {
                Text(
                    text = stringResource(R.string.artist_albums_all_loaded, sortedAlbumsCount),
                    style = AmTheme.typography.caption1,
                    color = secondaryInk,
                )
            }
        }
    }
}
