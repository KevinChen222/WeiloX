package com.amplayer.navidrome.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.contextmenu.AmContextMenuAction
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ArtistAlbumSortOrder
import com.amplayer.navidrome.ui.common.labelRes
import com.amplayer.navidrome.ui.settings.MenuAlignmentIcons
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList

internal const val ARTIST_DETAIL_MORE_ANCHOR_ID = "artist_detail_more_menu"
internal const val ARTIST_MENU_ACTION_PLAY = "artist_action_play"
internal const val ARTIST_MENU_ACTION_SHUFFLE = "artist_action_shuffle"
internal const val ARTIST_MENU_ACTION_FAVORITE = "artist_action_favorite"
internal const val ARTIST_MENU_ACTION_SHARE = "artist_action_share"
internal const val ARTIST_MENU_ACTION_CUSTOM_PHOTO = "artist_action_custom_photo"
internal const val ARTIST_MENU_ACTION_RESET_PHOTO = "artist_action_reset_photo"
private const val ARTIST_ALBUM_SORT_ACTION_PREFIX = "artist_album_sort_"

internal fun buildArtistMoreMenuActions(
    hasAlbums: Boolean,
    canToggleFavorite: Boolean,
    isStarred: Boolean,
    selectedSortOrder: ArtistAlbumSortOrder,
    activeTint: Color,
    canCustomizePhoto: Boolean = false,
    hasCustomPhoto: Boolean = false,
    customPhotoLabel: String = "",
    resetPhotoLabel: String = "",
    starIcon: ImageVector = if (isStarred) AmIcons.StarFilled else AmIcons.StarOutline,
    customPhotoIcon: ImageVector? = null,
    resetPhotoIcon: ImageVector? = null,
    selectedSortIcon: ImageVector = MenuAlignmentIcons.FallbackCheckmark,
    unselectedSortIcon: ImageVector = MenuAlignmentIcons.EmptySlot,
    canShare: Boolean = false,
    shareLabel: String = "",
    shareIcon: ImageVector? = null,
    context: android.content.Context? = AppContextMenuLocaleBridge.currentContext,
): ImmutableList<AmContextMenuAction> = buildList {
    if (hasAlbums) {
        add(
            AmContextMenuAction(
                id = ARTIST_MENU_ACTION_PLAY,
                label = context?.getString(R.string.bm_play) ?: "Play",
                icon = AmIcons.Play,
                groupId = 0,
            ),
        )
        add(
            AmContextMenuAction(
                id = ARTIST_MENU_ACTION_SHUFFLE,
                label = context?.getString(R.string.bm_shuffle) ?: "Shuffle",
                icon = AmIcons.Shuffle,
                groupId = 0,
            ),
        )
    }
    if (canToggleFavorite) {
        add(
            AmContextMenuAction(
                id = ARTIST_MENU_ACTION_FAVORITE,
                label = if (isStarred) {
                    context?.getString(R.string.bm_unfavorite) ?: "Remove from Favorites"
                } else {
                    context?.getString(R.string.bm_artist_favorite) ?: "Favorite Artist"
                },
                icon = starIcon,
                groupId = 0,
                isActive = isStarred,
                activeTint = activeTint,
            ),
        )
    }
    if (canShare) {
        add(
            AmContextMenuAction(
                id = ARTIST_MENU_ACTION_SHARE,
                label = shareLabel.ifBlank { context?.getString(R.string.artist_action_share) ?: "Share" },
                icon = shareIcon ?: AmIcons.Share,
                groupId = 0,
                testTag = "artist_menu_share",
            ),
        )
    }
    val hasPhotoGroup = (canCustomizePhoto && customPhotoLabel.isNotBlank()) ||
        (hasCustomPhoto && resetPhotoLabel.isNotBlank())
    if (canCustomizePhoto && customPhotoLabel.isNotBlank()) {
        add(
            AmContextMenuAction(
                id = ARTIST_MENU_ACTION_CUSTOM_PHOTO,
                label = customPhotoLabel,
                icon = customPhotoIcon,
                groupId = 1,
                testTag = "artist_menu_custom_photo",
            ),
        )
    }
    if (hasCustomPhoto && resetPhotoLabel.isNotBlank()) {
        add(
            AmContextMenuAction(
                id = ARTIST_MENU_ACTION_RESET_PHOTO,
                label = resetPhotoLabel,
                icon = resetPhotoIcon,
                isDestructive = true,
                groupId = 1,
                testTag = "artist_menu_reset_photo",
            ),
        )
    }
    val sortGroupOffset = if (hasPhotoGroup) 2 else 1
    val sortActions = buildArtistAlbumSortMenuActions(
        selected = selectedSortOrder,
        activeTint = activeTint,
        selectedIcon = selectedSortIcon,
        unselectedIcon = unselectedSortIcon,
        context = context,
    )
    sortActions.forEach { sortAction ->
        add(sortAction.copy(groupId = sortAction.groupId + sortGroupOffset))
    }
}.toImmutableList()

internal fun artistAlbumSortMenuActionId(order: ArtistAlbumSortOrder): String =
    "$ARTIST_ALBUM_SORT_ACTION_PREFIX${order.name.lowercase()}"

internal fun resolveArtistAlbumSortOrderFromMenuAction(actionId: String): ArtistAlbumSortOrder? =
    ArtistAlbumSortOrder.entries.firstOrNull { artistAlbumSortMenuActionId(it) == actionId }

internal fun buildArtistAlbumSortMenuActions(
    selected: ArtistAlbumSortOrder,
    activeTint: Color,
    selectedIcon: ImageVector = MenuAlignmentIcons.FallbackCheckmark,
    unselectedIcon: ImageVector = MenuAlignmentIcons.EmptySlot,
    context: android.content.Context? = AppContextMenuLocaleBridge.currentContext,
): ImmutableList<AmContextMenuAction> = ArtistAlbumSortOrder.entries.map { order ->
    val isSelected = order == selected
    AmContextMenuAction(
        id = artistAlbumSortMenuActionId(order),
        label = context?.getString(order.labelRes()) ?: order.label,
        icon = if (isSelected) selectedIcon else unselectedIcon,
        groupId = order.menuGroupId,
        isActive = isSelected,
        activeTint = activeTint,
    )
}.toImmutableList()

internal fun formatArtistAlbumCardSubtitle(
    album: Album,
    sortOrder: ArtistAlbumSortOrder,
    context: android.content.Context? = AppContextMenuLocaleBridge.currentContext,
): String? {
    val validYear = album.year?.takeIf { it > 0 }
    return when (sortOrder) {
        ArtistAlbumSortOrder.SONG_COUNT_DESC -> when {
            validYear != null && album.songCount > 0 ->
                context?.getString(R.string.bm_artist_album_year_tracks, validYear, album.songCount)
                    ?: "$validYear · ${album.songCount} tracks"
            album.songCount > 0 ->
                context?.resources?.getQuantityString(R.plurals.bm_tracks_count_plural, album.songCount, album.songCount)
                    ?: if (album.songCount == 1) "1 Track" else "${album.songCount} Tracks"
            else -> validYear?.toString()
        }
        else -> validYear?.toString()
    }
}

internal fun formatArtistAlbumCardDisplaySubtitle(
    album: Album,
    sortOrder: ArtistAlbumSortOrder,
    context: android.content.Context? = AppContextMenuLocaleBridge.currentContext,
): String? {
    val validYear = album.year?.takeIf { it > 0 }
    return when (sortOrder) {
        ArtistAlbumSortOrder.SONG_COUNT_DESC -> when {
            validYear != null && album.songCount > 0 ->
                context?.getString(R.string.bm_artist_album_display_year_tracks, validYear, album.songCount)
                    ?: "$validYear · ${album.songCount} tracks"
            album.songCount > 0 ->
                context?.resources?.getQuantityString(R.plurals.bm_tracks_count_plural, album.songCount, album.songCount)
                    ?: if (album.songCount == 1) "1 Track" else "${album.songCount} Tracks"
            else -> validYear?.let { context?.getString(R.string.bm_year_label, it) ?: it.toString() }
        }
        else -> validYear?.let { context?.getString(R.string.bm_year_label, it) ?: it.toString() }
    }
}
