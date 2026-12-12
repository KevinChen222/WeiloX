package com.amplayer.navidrome.ui

import androidx.compose.ui.graphics.Color
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ArtistAlbumSortOrder
import com.amplayer.navidrome.core.model.LibraryAlbumSortOrder
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.subsonic.model.AlbumListType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AlbumSortMenuLogicTest {

    @Test
    fun `library album sort pills place release year near the front and preserve legacy tags`() {
        assertEquals(LibraryAlbumSortPill.ReleaseYear, LibraryAlbumSortPills[1])
        assertEquals(
            listOf(
                "newest",
                "release_year",
                "alphabetical_by_name",
                "frequent",
                "recent",
                "starred",
                "random",
            ),
            LibraryAlbumSortPills.map { it.testTagSuffix },
        )
        assertEquals(
            LibraryAlbumSortOrder.RECENTLY_ADDED,
            AlbumListType.NEWEST.toLibraryAlbumSortOrder(),
        )
    }

    @Test
    fun `artist album sort menu marks selected option active and round-trips every option`() {
        val actions = buildArtistAlbumSortMenuActions(
            selected = ArtistAlbumSortOrder.Default,
            activeTint = Color.Red,
        )

        assertEquals(ArtistAlbumSortOrder.entries.size, actions.size)
        assertTrue(actions.first().isActive)
        assertEquals(ArtistAlbumSortOrder.RELEASE_YEAR_DESC, resolveArtistAlbumSortOrderFromMenuAction(actions.first().id))
        assertEquals(1, actions.count { it.isActive })
        // Every row supplies a leading icon slot so active checkmark and inactive labels stay vertically aligned.
        assertTrue(actions.all { it.icon != null })
        // Release-year options sit in group 0; other sort criteria sit in group 1 (separated by divider).
        assertEquals(listOf(0, 0, 1, 1, 1), actions.map { it.groupId })

        for (order in ArtistAlbumSortOrder.entries) {
            val resolved = resolveArtistAlbumSortOrderFromMenuAction(artistAlbumSortMenuActionId(order))
            assertEquals(order, resolved)
        }
        assertNull(resolveArtistAlbumSortOrderFromMenuAction("unrelated_action"))
    }

    @Test
    fun `artist album card subtitle omits zero or missing years and shows track counts when sorted by song count`() {
        val srv = ServerId("s1")
        val normal = Album(id = "1", serverId = srv, title = "A", displayArtist = "X", year = 2023, songCount = 11)
        val zeroYear = Album(id = "2", serverId = srv, title = "B", displayArtist = "X", year = 0, songCount = 7)
        val noYear = Album(id = "3", serverId = srv, title = "C", displayArtist = "X", year = null, songCount = 0)

        assertEquals("2023", formatArtistAlbumCardSubtitle(normal, ArtistAlbumSortOrder.RELEASE_YEAR_DESC))
        assertNull(formatArtistAlbumCardSubtitle(zeroYear, ArtistAlbumSortOrder.RELEASE_YEAR_DESC))
        assertNull(formatArtistAlbumCardSubtitle(noYear, ArtistAlbumSortOrder.RELEASE_YEAR_DESC))

        assertEquals("2023 · 11 tracks", formatArtistAlbumCardSubtitle(normal, ArtistAlbumSortOrder.SONG_COUNT_DESC))
        assertEquals("7 Tracks", formatArtistAlbumCardSubtitle(zeroYear, ArtistAlbumSortOrder.SONG_COUNT_DESC))
        assertNull(formatArtistAlbumCardSubtitle(noYear, ArtistAlbumSortOrder.SONG_COUNT_DESC))
        assertNotNull(formatArtistAlbumCardSubtitle(normal, ArtistAlbumSortOrder.TITLE_ASC))

        assertEquals("2023", formatArtistAlbumCardDisplaySubtitle(normal, ArtistAlbumSortOrder.RELEASE_YEAR_DESC))
        assertEquals("2023 · 11 tracks", formatArtistAlbumCardDisplaySubtitle(normal, ArtistAlbumSortOrder.SONG_COUNT_DESC))
        assertEquals("7 Tracks", formatArtistAlbumCardDisplaySubtitle(zeroYear, ArtistAlbumSortOrder.SONG_COUNT_DESC))
        assertNull(formatArtistAlbumCardDisplaySubtitle(noYear, ArtistAlbumSortOrder.RELEASE_YEAR_DESC))
    }
}
