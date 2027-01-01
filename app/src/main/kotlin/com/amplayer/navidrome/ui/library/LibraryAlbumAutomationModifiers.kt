package com.amplayer.navidrome.ui.library

import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.liquidmenu.LiquidMenuPressAnticipationState
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.ui.common.EntityPreviewTriggerBounds
import com.amplayer.navidrome.ui.common.captureEntityPreviewTriggerBounds
import com.amplayer.navidrome.ui.navigation.AlbumTileBoundsRef

internal const val TARGET_LIBRARY_ALBUMS_ITEM: String = "library.albums.item"

internal fun buildLibraryAlbumAutomationEntryId(album: Album): String =
    "${album.serverId.value}:${album.id}"

/**
 * Registers a Library album grid card or list row in the ADB Automation target tree so
 * `/v1/visible`, `act library.albums.item`, and `act library.album.detail` operate across
 * local, full-sync plugin, and online streaming plugin album grids/lists via the real Zoom anchor.
 */
internal fun Modifier.libraryAlbumCardAutomationTarget(
    album: Album,
    occurrence: Int = 1,
    onOpen: () -> Unit,
    onLongClick: (() -> Unit)? = null,
): Modifier = automationTarget(
    id = TARGET_LIBRARY_ALBUMS_ITEM,
    type = AutomationTargetType.ALBUM_CARD,
    label = album.title,
    dataId = album.id,
    entryId = buildLibraryAlbumAutomationEntryId(album),
    occurrence = occurrence,
    onClick = onOpen,
    onLongClick = onLongClick,
)

internal fun buildLibraryAlbumLongClickAction(
    boundsRef: AlbumTileBoundsRef,
    anticipationState: LiquidMenuPressAnticipationState,
    squareFallbackFromTop: Boolean,
    onLongPress: (EntityPreviewTriggerBounds, (Album) -> Unit, (Rect) -> Boolean) -> Unit,
    openAlbumTile: (Album) -> Unit,
    openAlbumFromPreview: (Rect) -> Boolean,
): () -> Unit = {
    val anchorBounds = boundsRef.currentUnclippedBoundsInRoot() ?: Rect.Zero
    val triggerBounds = captureEntityPreviewTriggerBounds(
        anchorY = 0.5f,
        anchorBounds = anchorBounds,
        boundsRef = boundsRef,
        anticipationState = anticipationState,
        squareFallbackFromTop = squareFallbackFromTop,
    )
    onLongPress(triggerBounds, openAlbumTile, openAlbumFromPreview)
}
