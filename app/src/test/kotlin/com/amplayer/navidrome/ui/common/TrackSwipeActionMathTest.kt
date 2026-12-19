package com.amplayer.navidrome.ui.common

import androidx.compose.ui.graphics.Color
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.mochi.WeiloToastController
import com.amplayer.navidrome.core.designsystem.mochi.WeiloToastKind
import com.amplayer.navidrome.data.TrackSwipeAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackSwipeActionMathTest {

    @Test
    fun `resolveArmedTileColor maps every TrackSwipeAction to its exact visual spec color`() {
        assertEquals(Color(0xFF626FFE), TrackSwipeActionMath.resolveArmedTileColor(TrackSwipeAction.PLAY_NEXT))
        assertEquals(Color(0xFFFF9F0A), TrackSwipeActionMath.resolveArmedTileColor(TrackSwipeAction.PLAY_LATER))
        assertEquals(Color(0xFFFA2D48), TrackSwipeActionMath.resolveArmedTileColor(TrackSwipeAction.TOGGLE_FAVORITE))
        assertEquals(Color(0xFF34C759), TrackSwipeActionMath.resolveArmedTileColor(TrackSwipeAction.ADD_TO_PLAYLIST))
        assertEquals(Color(0xFF007AFF), TrackSwipeActionMath.resolveArmedTileColor(TrackSwipeAction.DOWNLOAD_OFFLINE))
        assertEquals(Color.Transparent, TrackSwipeActionMath.resolveArmedTileColor(TrackSwipeAction.NONE))
    }

    @Test
    fun `resolveActionIcon reflects starred state dynamically for favorite and returns null for NONE`() {
        assertEquals(AmIcons.PlayNextQueue, TrackSwipeActionMath.resolveActionIcon(TrackSwipeAction.PLAY_NEXT))
        assertEquals(AmIcons.PlayLaterQueue, TrackSwipeActionMath.resolveActionIcon(TrackSwipeAction.PLAY_LATER))
        assertEquals(
            AmIcons.StarOutline,
            TrackSwipeActionMath.resolveActionIcon(TrackSwipeAction.TOGGLE_FAVORITE, isStarred = false),
        )
        assertEquals(
            AmIcons.StarFilled,
            TrackSwipeActionMath.resolveActionIcon(TrackSwipeAction.TOGGLE_FAVORITE, isStarred = true),
        )
        assertEquals(AmIcons.PlaylistAdd, TrackSwipeActionMath.resolveActionIcon(TrackSwipeAction.ADD_TO_PLAYLIST))
        assertEquals(AmIcons.AddCircleFilled, TrackSwipeActionMath.resolveActionIcon(TrackSwipeAction.DOWNLOAD_OFFLINE))
        assertNull(TrackSwipeActionMath.resolveActionIcon(TrackSwipeAction.NONE))
    }

    @Test
    fun `resolveActionLabelRes and resolveActionToastRes cover all TrackSwipeAction values`() {
        assertEquals(R.string.swipe_action_play_next, TrackSwipeActionMath.resolveActionLabelRes(TrackSwipeAction.PLAY_NEXT))
        assertEquals(R.string.swipe_action_play_later, TrackSwipeActionMath.resolveActionLabelRes(TrackSwipeAction.PLAY_LATER))
        assertEquals(R.string.swipe_action_toggle_favorite, TrackSwipeActionMath.resolveActionLabelRes(TrackSwipeAction.TOGGLE_FAVORITE))
        assertEquals(R.string.swipe_action_add_to_playlist, TrackSwipeActionMath.resolveActionLabelRes(TrackSwipeAction.ADD_TO_PLAYLIST))
        assertEquals(R.string.swipe_action_download_offline, TrackSwipeActionMath.resolveActionLabelRes(TrackSwipeAction.DOWNLOAD_OFFLINE))
        assertEquals(R.string.swipe_action_none, TrackSwipeActionMath.resolveActionLabelRes(TrackSwipeAction.NONE))

        assertEquals(R.string.bm_toast_added_play_next, TrackSwipeActionMath.resolveActionToastRes(TrackSwipeAction.PLAY_NEXT))
        assertEquals(R.string.bm_toast_added_play_later, TrackSwipeActionMath.resolveActionToastRes(TrackSwipeAction.PLAY_LATER))
        assertEquals(
            R.string.bm_toast_favorited,
            TrackSwipeActionMath.resolveActionToastRes(TrackSwipeAction.TOGGLE_FAVORITE, isStarredBeforeToggle = false),
        )
        assertEquals(
            R.string.bm_toast_unfavorited,
            TrackSwipeActionMath.resolveActionToastRes(TrackSwipeAction.TOGGLE_FAVORITE, isStarredBeforeToggle = true),
        )
        assertNull(TrackSwipeActionMath.resolveActionToastRes(TrackSwipeAction.ADD_TO_PLAYLIST))
        assertEquals(R.string.swipe_toast_download_started, TrackSwipeActionMath.resolveActionToastRes(TrackSwipeAction.DOWNLOAD_OFFLINE))
        assertNull(TrackSwipeActionMath.resolveActionToastRes(TrackSwipeAction.NONE))
    }

    @Test
    fun `isActionAvailable disables NONE, local downloads, unsupported sources, and missing callbacks`() {
        assertFalse(
            TrackSwipeActionMath.isActionAvailable(
                action = TrackSwipeAction.NONE,
                hasPlayNext = true,
                hasPlayLater = true,
                hasToggleFavorite = true,
                hasAddToPlaylist = true,
                hasDownloadOffline = true,
            ),
        )
        assertTrue(
            TrackSwipeActionMath.isActionAvailable(
                action = TrackSwipeAction.DOWNLOAD_OFFLINE,
                hasPlayNext = true,
                hasPlayLater = true,
                hasToggleFavorite = true,
                hasAddToPlaylist = true,
                hasDownloadOffline = true,
                isLocalFolderSong = false,
                isDownloadSupported = true,
            ),
        )
        assertFalse(
            TrackSwipeActionMath.isActionAvailable(
                action = TrackSwipeAction.DOWNLOAD_OFFLINE,
                hasPlayNext = true,
                hasPlayLater = true,
                hasToggleFavorite = true,
                hasAddToPlaylist = true,
                hasDownloadOffline = true,
                isLocalFolderSong = true,
                isDownloadSupported = true,
            ),
        )
        assertFalse(
            TrackSwipeActionMath.isActionAvailable(
                action = TrackSwipeAction.DOWNLOAD_OFFLINE,
                hasPlayNext = true,
                hasPlayLater = true,
                hasToggleFavorite = true,
                hasAddToPlaylist = true,
                hasDownloadOffline = true,
                isLocalFolderSong = false,
                isDownloadSupported = false,
            ),
        )
        assertFalse(
            TrackSwipeActionMath.isActionAvailable(
                action = TrackSwipeAction.TOGGLE_FAVORITE,
                hasPlayNext = true,
                hasPlayLater = true,
                hasToggleFavorite = false,
                hasAddToPlaylist = true,
                hasDownloadOffline = true,
            ),
        )
    }

    @Test
    fun `dispatchConfiguredAction routes custom right and left actions with accurate toasts`() {
        val toastController = WeiloToastController.createForTest()
        var isStarred = false
        var favoriteCount = 0
        var addToPlaylistCount = 0
        var downloadCount = 0

        val favConfig = TrackSwipeConfig(
            rightAction = TrackSwipeAction.TOGGLE_FAVORITE,
            leftAction = TrackSwipeAction.ADD_TO_PLAYLIST,
        )

        // Swipe right -> Favorite (toast reflects pre-toggle state = Added to Favorites)
        val favDispatched = TrackSwipeActionMath.dispatchConfiguredAction(
            direction = TrackSwipeActionMath.SwipeDirection.PLAY_NEXT,
            config = favConfig,
            onPlayNext = {},
            onPlayLater = {},
            onToggleFavorite = {
                favoriteCount++
                isStarred = !isStarred
            },
            onAddToPlaylist = { addToPlaylistCount++ },
            toastController = toastController,
            toastTitleForAction = { action ->
                when (action) {
                    TrackSwipeAction.TOGGLE_FAVORITE -> if (isStarred) "Removed from Favorites" else "Added to Favorites"
                    else -> null
                }
            },
            toastSubtitle = "Nightcall",
        )
        assertTrue(favDispatched)
        assertEquals(1, favoriteCount)
        assertTrue(isStarred)
        assertEquals(1L, toastController.showCount)
        assertEquals(WeiloToastKind.Success, toastController.activeToast?.kind)
        assertEquals("Added to Favorites", toastController.activeToast?.title)
        assertEquals("Nightcall", toastController.activeToast?.subtitle)

        // Swipe left -> Add to Playlist (opens sheet without emitting duplicate swipe toast)
        val playlistDispatched = TrackSwipeActionMath.dispatchConfiguredAction(
            direction = TrackSwipeActionMath.SwipeDirection.PLAY_LATER,
            config = favConfig,
            onPlayNext = {},
            onPlayLater = {},
            onToggleFavorite = { favoriteCount++ },
            onAddToPlaylist = { addToPlaylistCount++ },
            toastController = toastController,
            toastTitleForAction = { null },
        )
        assertTrue(playlistDispatched)
        assertEquals(1, addToPlaylistCount)
        assertEquals(1L, toastController.showCount)

        // Swipe right -> Save Offline on online vs local track
        val downloadConfig = TrackSwipeConfig(
            rightAction = TrackSwipeAction.DOWNLOAD_OFFLINE,
            leftAction = TrackSwipeAction.NONE,
        )
        assertTrue(
            TrackSwipeActionMath.dispatchConfiguredAction(
                direction = TrackSwipeActionMath.SwipeDirection.PLAY_NEXT,
                config = downloadConfig,
                onPlayNext = {},
                onPlayLater = {},
                onDownloadOffline = { downloadCount++ },
                isLocalFolderSong = false,
                isDownloadSupported = true,
                toastController = toastController,
                toastTitleForAction = { "Started offline download" },
                toastSubtitle = "Nightcall",
            ),
        )
        assertEquals(1, downloadCount)
        assertEquals(2L, toastController.showCount)
        assertEquals("Started offline download", toastController.activeToast?.title)

        // Local track cannot trigger DOWNLOAD_OFFLINE; NONE direction cannot trigger
        assertFalse(
            TrackSwipeActionMath.dispatchConfiguredAction(
                direction = TrackSwipeActionMath.SwipeDirection.PLAY_NEXT,
                config = downloadConfig,
                onPlayNext = {},
                onPlayLater = {},
                onDownloadOffline = { downloadCount++ },
                isLocalFolderSong = true,
                isDownloadSupported = true,
                toastController = toastController,
                toastTitleForAction = { "Started offline download" },
            ),
        )
        assertFalse(
            TrackSwipeActionMath.dispatchConfiguredAction(
                direction = TrackSwipeActionMath.SwipeDirection.PLAY_LATER,
                config = downloadConfig,
                onPlayNext = {},
                onPlayLater = {},
                onDownloadOffline = { downloadCount++ },
                toastController = toastController,
            ),
        )
        assertEquals(1, downloadCount)
        assertEquals(2L, toastController.showCount)
    }
}
