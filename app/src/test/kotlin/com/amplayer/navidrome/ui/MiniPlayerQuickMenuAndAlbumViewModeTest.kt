package com.amplayer.navidrome.ui

import androidx.compose.ui.graphics.Color
import com.amplayer.navidrome.core.model.LibraryAlbumSortOrder
import com.amplayer.navidrome.data.LibraryAlbumViewMode
import com.amplayer.navidrome.ui.settings.MenuAlignmentIcons
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MiniPlayerQuickMenuAndAlbumViewModeTest {

    @Test
    fun `MiniPlayer quick menu builds all four action groups with dynamic star and lyrics states`() {
        val actions = buildMiniPlayerQuickMenuActions(
            isStarred = true,
            statusBarLyricsEnabled = true,
            hasAlbum = true,
            activeTint = Color.Red,
        )

        assertEquals(5, actions.size)
        assertEquals(MINI_PLAYER_QUICK_ACTION_FAVORITE, actions[0].id)
        assertEquals("Remove from Favorites", actions[0].label)
        assertTrue(actions[0].isActive)
        assertEquals(0, actions[0].groupId)

        assertEquals(MINI_PLAYER_QUICK_ACTION_SHARE, actions[1].id)
        assertEquals(0, actions[1].groupId)

        assertEquals(MINI_PLAYER_QUICK_ACTION_STATUS_BAR_LYRICS, actions[2].id)
        assertEquals("Status Bar Lyrics · On", actions[2].label)
        assertTrue(actions[2].isActive)
        assertEquals(1, actions[2].groupId)

        assertEquals(MINI_PLAYER_QUICK_ACTION_GO_TO_ALBUM, actions[3].id)
        assertEquals(2, actions[3].groupId)
        assertEquals(MINI_PLAYER_QUICK_ACTION_OPEN_QUEUE, actions[4].id)
        assertEquals(2, actions[4].groupId)
    }

    @Test
    fun `MiniPlayer quick menu omits album action when song has no album and reflects off states`() {
        val actions = buildMiniPlayerQuickMenuActions(
            isStarred = false,
            statusBarLyricsEnabled = false,
            hasAlbum = false,
            activeTint = Color.Red,
        )

        assertEquals(4, actions.size)
        assertEquals("Favorite", actions[0].label)
        assertFalse(actions[0].isActive)
        assertEquals("Status Bar Lyrics · Off", actions[2].label)
        assertFalse(actions[2].isActive)
        assertTrue(actions.none { it.id == MINI_PLAYER_QUICK_ACTION_GO_TO_ALBUM })
        assertEquals(MINI_PLAYER_QUICK_ACTION_OPEN_QUEUE, actions[3].id)
    }

    @Test
    fun `LibraryAlbumViewMode parses persisted values safely with GRID default`() {
        assertEquals(LibraryAlbumViewMode.GRID, LibraryAlbumViewMode.fromNameOrDefault(null))
        assertEquals(LibraryAlbumViewMode.GRID, LibraryAlbumViewMode.fromNameOrDefault(""))
        assertEquals(LibraryAlbumViewMode.GRID, LibraryAlbumViewMode.fromNameOrDefault("UNKNOWN"))
        assertEquals(LibraryAlbumViewMode.LIST, LibraryAlbumViewMode.fromNameOrDefault("LIST"))
        assertEquals(LibraryAlbumViewMode.LIST, LibraryAlbumViewMode.fromNameOrDefault(" list "))
        assertEquals(LibraryAlbumViewMode.GRID, LibraryAlbumViewMode.fromNameOrDefault("grid"))
    }

    @Test
    fun `Library album sort menu places view mode toggles in top group and resolves selections`() {
        val actions = buildLibraryAlbumSortMenuActions(
            effectiveAlbumSortOrder = LibraryAlbumSortOrder.ALPHABETICAL_BY_NAME,
            activeTint = Color.Red,
            albumViewMode = LibraryAlbumViewMode.LIST,
            includeViewModeToggle = true,
        )

        val viewActions = actions.filter { it.groupId == 0 }
        val sortActions = actions.filter { it.groupId == 1 }
        assertEquals(2, viewActions.size)
        assertFalse(viewActions[0].isActive)
        assertEquals(MenuAlignmentIcons.EmptySlot, viewActions[0].icon)
        assertTrue(viewActions[1].isActive)
        assertEquals(MenuAlignmentIcons.FallbackCheckmark, viewActions[1].icon)
        assertEquals(LibraryAlbumViewMode.GRID, resolveLibraryAlbumViewModeFromMenuAction(viewActions[0].id))
        assertEquals(LibraryAlbumViewMode.LIST, resolveLibraryAlbumViewModeFromMenuAction(viewActions[1].id))
        assertNull(resolveLibraryAlbumViewModeFromMenuAction(sortActions.first().id))
        assertEquals(LibraryAlbumSortPills.size, sortActions.size)
        val activeSortActions = sortActions.filter { it.isActive }
        assertEquals(1, activeSortActions.size)
        assertEquals(MenuAlignmentIcons.FallbackCheckmark, activeSortActions.single().icon)
        assertTrue(sortActions.filterNot { it.isActive }.all { it.icon == MenuAlignmentIcons.EmptySlot })
    }
}
