package com.amplayer.navidrome.ui.library

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.contextmenu.amContextMenuAnchorTrigger
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.weiloMochiButtonColors
import com.amplayer.navidrome.core.designsystem.mochi.weiloTrackRowPressFeedback
import com.amplayer.navidrome.core.designsystem.theme.AmArtworkRadii
import com.amplayer.navidrome.core.designsystem.theme.AmHardwareShapes
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.core.liquidmenu.liquidMenuPressAnticipation
import com.amplayer.navidrome.core.liquidmenu.rememberLiquidMenuPressAnticipationState
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.ui.common.EntityPreviewTriggerBounds
import com.amplayer.navidrome.ui.common.PlaylistCoverArtwork
import com.amplayer.navidrome.ui.common.captureEntityPreviewTriggerBounds
import com.amplayer.navidrome.ui.navigation.AlbumTileBoundsRef
import com.amplayer.navidrome.ui.navigation.LocalMochiCardExpandParentRoute
import com.amplayer.navidrome.ui.navigation.LocalMochiCardExpandRegistry
import com.amplayer.navidrome.ui.navigation.MochiCardExpandKey
import com.amplayer.navidrome.ui.navigation.MochiCardExpandSharedSlot
import com.amplayer.navidrome.ui.navigation.albumZoomSourceArtwork
import com.amplayer.navidrome.ui.navigation.mochiCardExpandSharedSource
import com.amplayer.navidrome.ui.navigation.mochiCardExpandSource
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.Text

internal val LibraryCategoryCardCorner = 26.dp
internal val LibraryEditCheckSlotWidth = 36.dp
internal val LibraryEditDragHandleWidth = 40.dp

@Composable
internal fun LibraryPlaylistRow(
    playlist: Playlist,
    sourceKey: String,
    subtitleText: String,
    isNavTransitioning: Boolean,
    onTap: () -> Unit,
    onOpenMenu: (EntityPreviewTriggerBounds) -> Unit,
    leadingBadgeIcon: ImageVector? = null,
) {
    val colors = AmTheme.colors
    val mochiCardRegistry = LocalMochiCardExpandRegistry.current
    val parentRoute = LocalMochiCardExpandParentRoute.current
    val boundsRef = remember(sourceKey) { AlbumTileBoundsRef() }
    val anticipationState = rememberLiquidMenuPressAnticipationState()
    val expandKey = remember(playlist.serverId, playlist.id) {
        MochiCardExpandKey.PlaylistRow(playlist.serverId, playlist.id)
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("playlist_row_${playlist.id}")
            .mochiCardExpandSource(
                key = expandKey,
                sourceId = sourceKey,
                cornerRadius = 14.dp,
                containerColor = colors.bgCanvas,
            )
            .weiloTrackRowPressFeedback(shape = AmHardwareShapes.ListThumb)
            .amContextMenuAnchorTrigger(
                onTap = {
                    mochiCardRegistry?.selectSourceForNextTransition(expandKey, parentRoute, sourceKey)
                    onTap()
                },
                anchorId = sourceKey,
                anticipationState = anticipationState,
                onOpenMenu = { anchorY, anchorBounds ->
                    mochiCardRegistry?.selectSourceForNextTransition(expandKey, parentRoute, sourceKey)
                    val triggerBounds = captureEntityPreviewTriggerBounds(
                        anchorY = anchorY,
                        anchorBounds = anchorBounds,
                        boundsRef = boundsRef,
                        anticipationState = anticipationState,
                        squareFallbackFromTop = false,
                    )
                    onOpenMenu(triggerBounds)
                },
            )
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        PlaylistCoverArtwork(
            playlist = playlist,
            tier = CoverArtTier.THUMBNAIL_240,
            contentDescription = playlist.name,
            shape = AmShapes.ArtworkThumb,
            deferColdLoad = isNavTransitioning,
            onPainterLoaded = { painter ->
                mochiCardRegistry?.updateCoverPainter(expandKey, painter)
            },
            modifier = Modifier
                .size(48.dp)
                .mochiCardExpandSharedSource(
                    key = expandKey,
                    sourceId = sourceKey,
                    slot = MochiCardExpandSharedSlot.COVER,
                    cornerRadius = AmArtworkRadii.ListThumbDp.dp,
                )
                .albumZoomSourceArtwork(sourceKey = sourceKey, boundsRef = boundsRef)
                .liquidMenuPressAnticipation(anticipationState, AmShapes.ArtworkThumb, colors.isDark),
            placeholderContent = {
                Image(
                    painter = rememberVectorPainter(leadingBadgeIcon ?: AmIcons.MusicNote),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(
                        if (leadingBadgeIcon != null) colors.brandPrimary else colors.labelTertiary,
                    ),
                    modifier = Modifier.size(20.dp),
                )
            },
        )
        Column(modifier = Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                if (leadingBadgeIcon != null) {
                    Image(
                        painter = rememberVectorPainter(leadingBadgeIcon),
                        contentDescription = null,
                        colorFilter = ColorFilter.tint(colors.brandPrimary),
                        modifier = Modifier.size(14.dp),
                    )
                }
                Text(
                    text = playlist.name,
                    style = AmTheme.typography.body.copy(fontWeight = FontWeight.Medium),
                    color = colors.labelPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = subtitleText,
                style = AmTheme.typography.caption1.tabularNumbers,
                color = colors.labelSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Image(
            painter = rememberVectorPainter(AmIcons.ChevronRight),
            contentDescription = null,
            colorFilter = ColorFilter.tint(colors.labelTertiary),
            modifier = Modifier.size(18.dp),
        )
    }
}

@Composable
internal fun FavoritesPrimaryActionButton(
    label: String,
    icon: ImageVector,
    testTag: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = AmTheme.colors
    val baseTonal = weiloMochiButtonColors(style = MochiButtonStyle.Tonal)
    val buttonColors = remember(baseTonal, colors) {
        baseTonal.copy(
            container = colors.surfaceElevated,
            content = colors.brandPrimary,
            pressedContainer = colors.brandPrimary.copy(alpha = 0.12f),
            glow = colors.brandPrimary.copy(alpha = 0.18f),
        )
    }
    WeiloMochiButton(
        onClick = onClick,
        modifier = modifier.testTag(testTag),
        style = MochiButtonStyle.Tonal,
        minHeight = 44.dp,
        contentPadding = PaddingValues(horizontal = 16.dp),
        colors = buttonColors,
    ) {
        Image(
            painter = rememberVectorPainter(icon),
            contentDescription = null,
            colorFilter = ColorFilter.tint(colors.brandPrimary),
            modifier = Modifier.size(16.dp),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = label,
            style = AmTheme.typography.headline,
            color = colors.brandPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
