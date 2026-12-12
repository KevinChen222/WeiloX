package com.amplayer.navidrome.ui

import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.data.LibraryCategoryKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class LibraryEditModeStateTest {

    @Test
    fun `resolveLibraryDisplayedCategories reveals hidden categories in edit mode and filters them in browse mode`() {
        val defaultOrder = LibraryCategoryKey.DefaultOrder.toList()
        val hidden = setOf(LibraryCategoryKey.GENRES, LibraryCategoryKey.MUSIC_FOLDERS)

        val browseVisible = resolveLibraryDisplayedCategories(
            normalizedOrder = defaultOrder,
            workingOrder = defaultOrder,
            pendingCommittedOrder = null,
            hiddenCategories = hidden,
            editMode = false,
            showDownloads = true,
        )
        assertEquals(
            listOf(
                LibraryCategoryKey.DOWNLOADS,
                LibraryCategoryKey.PLAYLISTS,
                LibraryCategoryKey.ARTISTS,
                LibraryCategoryKey.ALBUMS,
                LibraryCategoryKey.SONGS,
                LibraryCategoryKey.STARRED,
            ),
            browseVisible,
        )

        val editVisible = resolveLibraryDisplayedCategories(
            normalizedOrder = defaultOrder,
            workingOrder = defaultOrder,
            pendingCommittedOrder = null,
            hiddenCategories = hidden,
            editMode = true,
            showDownloads = true,
        )
        // Podcasts is hidden in both browse and edit modes on non-podcast sources.
        assertEquals(defaultOrder.filterNot { it == LibraryCategoryKey.PODCASTS }, editVisible)
    }

    @Test
    fun `resolveLibraryDisplayedCategories honors pendingCommittedOrder immediately after exiting edit mode`() {
        val persistedOrder = LibraryCategoryKey.DefaultOrder.toList()
        val committedOrder = listOf(
            LibraryCategoryKey.DOWNLOADS,
            LibraryCategoryKey.SONGS,
            LibraryCategoryKey.PLAYLISTS,
            LibraryCategoryKey.ARTISTS,
            LibraryCategoryKey.ALBUMS,
            LibraryCategoryKey.GENRES,
            LibraryCategoryKey.STARRED,
            LibraryCategoryKey.MUSIC_FOLDERS,
        )

        val displayed = resolveLibraryDisplayedCategories(
            normalizedOrder = persistedOrder,
            workingOrder = committedOrder,
            pendingCommittedOrder = committedOrder,
            hiddenCategories = setOf(LibraryCategoryKey.GENRES),
            editMode = false,
            showDownloads = true,
        )

        assertEquals(
            committedOrder.filterNot { it == LibraryCategoryKey.GENRES },
            displayed,
        )
    }

    @Test
    fun `resolveLibraryDisplayedCategories omits downloads when downloads entry is unavailable`() {
        val defaultOrder = LibraryCategoryKey.DefaultOrder.toList()

        val editWithoutDownloads = resolveLibraryDisplayedCategories(
            normalizedOrder = defaultOrder,
            workingOrder = defaultOrder,
            pendingCommittedOrder = null,
            hiddenCategories = emptySet(),
            editMode = true,
            showDownloads = false,
        )
        assertEquals(
            defaultOrder.filterNot {
                it == LibraryCategoryKey.DOWNLOADS || it == LibraryCategoryKey.PODCASTS
            },
            editWithoutDownloads,
        )
    }

    @Test
    fun `reorderLibraryCategories moves items accurately and maps displayed indices when downloads is omitted`() {
        val initial = LibraryCategoryKey.DefaultOrder.toList()

        // Standard reorder with all categories displayed: move SONGS (4) -> PLAYLISTS (1)
        val movedUp = reorderLibraryCategories(
            workingOrder = initial,
            displayedOrder = initial,
            fromIndex = 4,
            toIndex = 1,
        )
        assertNotNull(movedUp)
        assertEquals(
            listOf(
                LibraryCategoryKey.DOWNLOADS,
                LibraryCategoryKey.SONGS,
                LibraryCategoryKey.PLAYLISTS,
                LibraryCategoryKey.ARTISTS,
                LibraryCategoryKey.ALBUMS,
                LibraryCategoryKey.GENRES,
                LibraryCategoryKey.STARRED,
                LibraryCategoryKey.MUSIC_FOLDERS,
                LibraryCategoryKey.PODCASTS,
            ),
            movedUp,
        )

        // Sequential downward reorder without DOWNLOADS displayed: displayed[0]=SONGS -> displayed[3]=ALBUMS
        val displayedWithoutDownloads = movedUp!!.filterNot { it == LibraryCategoryKey.DOWNLOADS }
        val movedDown = reorderLibraryCategories(
            workingOrder = movedUp,
            displayedOrder = displayedWithoutDownloads,
            fromIndex = 0,
            toIndex = 3,
        )
        assertNotNull(movedDown)
        assertEquals(LibraryCategoryKey.DOWNLOADS, movedDown!!.first())
        assertEquals(initial.toSet(), movedDown.toSet())
        assertEquals(initial.size, movedDown.size)
        assertEquals(
            listOf(
                LibraryCategoryKey.DOWNLOADS,
                LibraryCategoryKey.PLAYLISTS,
                LibraryCategoryKey.ARTISTS,
                LibraryCategoryKey.ALBUMS,
                LibraryCategoryKey.SONGS,
                LibraryCategoryKey.GENRES,
                LibraryCategoryKey.STARRED,
                LibraryCategoryKey.MUSIC_FOLDERS,
                LibraryCategoryKey.PODCASTS,
            ),
            movedDown,
        )
    }

    @Test
    fun `reorderLibraryCategories returns null for no-op or out-of-bounds indices`() {
        val initial = LibraryCategoryKey.DefaultOrder.toList()
        assertNull(reorderLibraryCategories(initial, initial, fromIndex = 2, toIndex = 2))
        assertNull(reorderLibraryCategories(initial, initial, fromIndex = -1, toIndex = 2))
        assertNull(reorderLibraryCategories(initial, initial, fromIndex = 0, toIndex = initial.size))
        assertNull(reorderLibraryCategories(initial, emptyList(), fromIndex = 0, toIndex = 1))
    }

    @Test
    fun `resolveLibraryCategoryDividerInset shifts by edit checkbox slot width in edit mode`() {
        assertEquals(56.dp, resolveLibraryCategoryDividerInset(editMode = false))
        assertEquals(92.dp, resolveLibraryCategoryDividerInset(editMode = true))
    }

    @Test
    fun `resolveLibraryDisplayedCategories falls back to normalizedOrder once pendingCommittedOrder clears`() {
        val externalOrder = listOf(
            LibraryCategoryKey.PLAYLISTS,
            LibraryCategoryKey.ALBUMS,
            LibraryCategoryKey.SONGS,
            LibraryCategoryKey.ARTISTS,
            LibraryCategoryKey.GENRES,
            LibraryCategoryKey.STARRED,
            LibraryCategoryKey.MUSIC_FOLDERS,
            LibraryCategoryKey.DOWNLOADS,
        )
        val staleWorkingOrder = LibraryCategoryKey.DefaultOrder.toList()

        val browseDisplayed = resolveLibraryDisplayedCategories(
            normalizedOrder = externalOrder,
            workingOrder = staleWorkingOrder,
            pendingCommittedOrder = null,
            hiddenCategories = setOf(LibraryCategoryKey.MUSIC_FOLDERS),
            editMode = false,
            showDownloads = true,
        )
        assertEquals(
            externalOrder.filterNot { it == LibraryCategoryKey.MUSIC_FOLDERS },
            browseDisplayed,
        )
    }
}
