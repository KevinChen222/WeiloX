package com.amplayer.navidrome.ui.artist.ios27

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.contextmenu.AM_CONTEXT_MENU_PREVIEW_ARTWORK_CORNER_DP
import com.amplayer.navidrome.core.contextmenu.AmContextMenuAction
import com.amplayer.navidrome.core.contextmenu.LocalAmContextMenuState
import com.amplayer.navidrome.core.contextmenu.amContextMenuAnchorTrigger
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.cover.AmCoverArtwork
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.liquidmenu.liquidMenuPressAnticipation
import com.amplayer.navidrome.core.liquidmenu.rememberLiquidMenuPressAnticipationState
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ReleaseDateUtils
import com.amplayer.navidrome.ui.AlbumQuickPlayMode
import com.amplayer.navidrome.ui.AppShareBridge
import com.amplayer.navidrome.ui.AppToastBridge
import com.amplayer.navidrome.ui.artist.ArtistAlbumCardActions
import com.amplayer.navidrome.ui.buildAlbumMoreMenuSpec
import com.amplayer.navidrome.ui.common.LocalSongActions
import com.amplayer.navidrome.ui.common.captureEntityPreviewTriggerBounds
import com.amplayer.navidrome.ui.common.toPreviewCard
import com.amplayer.navidrome.ui.navigation.AlbumTileBoundsRef
import com.amplayer.navidrome.ui.navigation.LocalAlbumZoomController
import com.amplayer.navidrome.ui.navigation.albumZoomSourceArtwork
import com.amplayer.navidrome.ui.navigation.withFloatingPreviewOpening
import com.amplayer.navidrome.ui.playlists.LocalPlaylistActions
import kotlinx.collections.immutable.toImmutableList
import ui.feice.mochi.basic.Text

@Immutable
internal data class ArtistIos27LatestCardStyle(
    val isDarkSurface: Boolean,
    val primaryInk: Color,
    val secondaryInk: Color,
    val cardSurfaceColor: Color,
    val cardBorderColor: Color,
    val artworkBorder: Color,
)

@Composable
internal fun ArtistIos27LatestReleaseCard(
    spotlight: Ios27SpotlightRelease,
    artistKey: String?,
    metrics: ArtistIos27LayoutMetrics,
    style: ArtistIos27LatestCardStyle,
    actions: ArtistAlbumCardActions,
    modifier: Modifier = Modifier,
) {
    val album = spotlight.album
    val context = LocalContext.current
    val contextMenu = LocalAmContextMenuState.current
    val appMenuBackdrop = LocalLiquidBackdrop.current
    val songActions = LocalSongActions.current
    val playlistActions = LocalPlaylistActions.current
    val zoomController = LocalAlbumZoomController.current
    val onOpenWithAnchor = actions.onOpenAlbumWithAnchor
    val playNowLabel = stringResource(R.string.bm_play_now)
    val cardShape = remember(metrics.latestCardCornerRadius) {
        RoundedCornerShape(metrics.latestCardCornerRadius)
    }
    val coverShape = remember(metrics.latestCardCoverRadius) {
        RoundedCornerShape(metrics.latestCardCoverRadius)
    }
    val coverCornerDp = metrics.latestCardCoverRadius.value
    val sourceKey = "artist_latest_${artistKey ?: album.serverId.value}_album_${album.id}"
    val boundsRef = remember(sourceKey) { AlbumTileBoundsRef() }
    val anticipationState = rememberLiquidMenuPressAnticipationState()
    val openAlbumTile: (Album) -> Unit = { target ->
        val anchor = boundsRef.toAnchor(sourceKey = sourceKey, cornerRadiusDp = coverCornerDp)
        if (onOpenWithAnchor != null && anchor != null) {
            onOpenWithAnchor(target, anchor)
        } else {
            actions.onOpenAlbum(target)
        }
    }
    val dateDisplay = remember(album.originalReleaseDate, album.year) {
        ReleaseDateUtils.formatDisplayLabel(album.originalReleaseDate, album.year)
    }
    val eyebrowLabel = if (spotlight.isFeatured) {
        stringResource(R.string.artist_featured_release_section)
    } else {
        dateDisplay ?: stringResource(R.string.bm_artist_latest_release)
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 24.dp, start = metrics.horizontalPadding, end = metrics.horizontalPadding)
            .heightIn(min = metrics.latestCardMinHeight)
            .background(style.cardSurfaceColor, cardShape)
            .border(width = 0.5.dp, color = style.cardBorderColor, shape = cardShape)
            .testTag("artist_ios27_latest_release_card")
            .automationTarget(
                id = "library.artist.detail.latest_release",
                type = AutomationTargetType.ALBUM_CARD,
                label = album.title,
                onClick = { openAlbumTile(album) },
            )
            .amContextMenuAnchorTrigger(
                onTap = { openAlbumTile(album) },
                anchorId = sourceKey,
                anticipationState = anticipationState,
                onOpenMenu = { anchorY, anchorBounds ->
                    val triggerBounds = captureEntityPreviewTriggerBounds(
                        anchorY, anchorBounds, boundsRef, anticipationState, squareFallbackFromTop = false,
                    )
                    val subtitle = listOfNotNull(album.displayArtist.takeIf { it.isNotBlank() }, dateDisplay)
                        .joinToString(" · ")
                    val previewCard = triggerBounds.toPreviewCard(
                        title = album.title,
                        subtitle = subtitle,
                        coverRequest = SubsonicCoverRequest.from(album, CoverArtTier.GRID_400),
                        sourceCornerRadiusDp = coverCornerDp,
                        onPreviewClick = { liveArtworkBounds ->
                            val anchor = boundsRef.toAnchor(
                                sourceKey = sourceKey,
                                cornerRadiusDp = coverCornerDp,
                            )?.withFloatingPreviewOpening(
                                liveArtworkBoundsInRoot = liveArtworkBounds,
                                cornerRadiusDp = AM_CONTEXT_MENU_PREVIEW_ARTWORK_CORNER_DP,
                            )
                            if (onOpenWithAnchor != null && anchor != null) {
                                onOpenWithAnchor(album, anchor)
                                true
                            } else {
                                actions.onOpenAlbum(album)
                                false
                            }
                        },
                    )
                    val spec = buildAlbumMoreMenuSpec(
                        album = album,
                        includePlayNext = true,
                        includePlayLater = true,
                        context = context,
                    )
                    val playNowAction = AmContextMenuAction(
                        id = "play_now",
                        label = playNowLabel,
                        icon = AmIcons.Play,
                        groupId = 0,
                    )
                    val combinedActions = (listOf(playNowAction) + spec.actions).toImmutableList()
                    contextMenu?.show(
                        header = null,
                        actions = combinedActions,
                        quickActions = spec.quickActions,
                        anchorYFraction = triggerBounds.anchorY,
                        anchorBoundsInRoot = triggerBounds.restingAnchorBounds,
                        anchorId = sourceKey,
                        isDarkSurface = style.isDarkSurface,
                        backdrop = appMenuBackdrop,
                        albumPreview = previewCard,
                        onAction = { action ->
                            when (action.id) {
                                "play_now" -> actions.onPlayAlbumQuick(album, AlbumQuickPlayMode.PLAY_NOW)
                                "play_next" -> actions.onPlayAlbumQuick(album, AlbumQuickPlayMode.PLAY_NEXT)
                                "play_later" -> actions.onPlayAlbumQuick(album, AlbumQuickPlayMode.PLAY_LATER)
                                "add_to_library" -> openAlbumTile(album)
                                "favorite" -> songActions.toggleStarAlbum(album)
                                "add_to_playlist" -> playlistActions.addAlbum(album)
                                "share" -> AppShareBridge.shareAlbum(context, album, AppToastBridge.current)
                            }
                        },
                    )
                },
            )
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AmCoverArtwork(
            request = SubsonicCoverRequest.from(album, CoverArtTier.GRID_400),
            contentDescription = album.title,
            shape = coverShape,
            borderColor = style.artworkBorder,
            onPainterLoaded = { painter -> zoomController?.registerSourceCoverPainter(sourceKey, painter) },
            modifier = Modifier
                .size(metrics.latestCardCoverSize)
                .albumZoomSourceArtwork(sourceKey = sourceKey, boundsRef = boundsRef)
                .liquidMenuPressAnticipation(anticipationState, coverShape, style.isDarkSurface),
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 6.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = eyebrowLabel,
                style = AmTheme.typography.caption1.copy(
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    fontWeight = FontWeight.Medium,
                ),
                color = style.secondaryInk,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = album.title,
                style = AmTheme.typography.headline.copy(
                    fontSize = 16.sp,
                    lineHeight = 20.sp,
                    fontWeight = FontWeight.Bold,
                ),
                color = style.primaryInk,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (album.songCount > 0) {
                Text(
                    text = pluralStringResource(R.plurals.bm_tracks_count_plural, album.songCount, album.songCount),
                    style = AmTheme.typography.caption1.copy(
                        fontSize = 13.sp,
                        lineHeight = 16.sp,
                    ),
                    color = style.secondaryInk,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
