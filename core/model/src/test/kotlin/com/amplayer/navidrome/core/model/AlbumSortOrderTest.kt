package com.amplayer.navidrome.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AlbumSortOrderTest {

    private val serverId = ServerId("srv-1")

    private fun album(
        id: String,
        title: String,
        sortName: String? = null,
        year: Int? = null,
        createdAtEpochMs: Long? = null,
        songCount: Int = 10,
    ) = Album(
        id = id,
        serverId = serverId,
        title = title,
        sortName = sortName,
        displayArtist = "Artist",
        year = year,
        createdAtEpochMs = createdAtEpochMs,
        songCount = songCount,
    )

    @Test
    fun `library release year descending places newest first and missing or non-positive years last`() {
        val albums = listOf(
            album(id = "a-null", title = "Alpha Unknown", year = null),
            album(id = "a-zero", title = "Beta Zero", year = 0),
            album(id = "a-neg", title = "Gamma Negative", year = -1),
            album(id = "a-2019", title = "Older", year = 2019),
            album(id = "a-2024-b", title = "Zeta", year = 2024),
            album(id = "a-2024-a", title = "alpha", year = 2024),
            album(id = "a-2024-sort", title = "The Middle", sortName = "Middle", year = 2024),
            album(id = "a-2024-tie2", title = "alpha", year = 2024),
            album(id = "a-2024-tie1", title = "Alpha", year = 2024),
        )

        val sorted = AlbumSortComparators.sortByReleaseYear(albums, descending = true)

        assertEquals(
            listOf(
                "a-2024-a",
                "a-2024-tie1",
                "a-2024-tie2",
                "a-2024-sort",
                "a-2024-b",
                "a-2019",
                "a-null",
                "a-zero",
                "a-neg",
            ),
            sorted.map { it.id },
        )
    }

    @Test
    fun `library release year ascending places oldest valid year first and missing or non-positive years last`() {
        val albums = listOf(
            album(id = "a-null", title = "Alpha Unknown", year = null),
            album(id = "a-zero", title = "Beta Zero", year = 0),
            album(id = "a-2025", title = "Newest", year = 2025),
            album(id = "a-1998", title = "Classic", year = 1998),
            album(id = "a-2010", title = "Mid", year = 2010),
        )

        val sorted = AlbumSortComparators.sortByReleaseYear(albums, descending = false)

        assertEquals(
            listOf("a-1998", "a-2010", "a-2025", "a-null", "a-zero"),
            sorted.map { it.id },
        )
    }

    @Test
    fun `empty sortName falls back to title for tie-breaking`() {
        val albums = listOf(
            album(id = "b", title = "Bravo", sortName = "", year = 2022),
            album(id = "a", title = "Alpha", sortName = null, year = 2022),
        )

        val sorted = AlbumSortComparators.sortByReleaseYear(albums, descending = true)

        assertEquals(listOf("a", "b"), sorted.map { it.id })
    }

    @Test
    fun `library release year sort pill toggles direction cleanly`() {
        assertTrue(LibraryAlbumSortOrder.RELEASE_YEAR_DESC.isReleaseYearSort)
        assertTrue(LibraryAlbumSortOrder.RELEASE_YEAR_ASC.isReleaseYearSort)
        assertFalse(LibraryAlbumSortOrder.RECENTLY_ADDED.isReleaseYearSort)

        assertEquals("Release Date", LibraryAlbumSortOrder.RELEASE_YEAR_DESC.pillLabel(selected = false))
        assertEquals("Release Date ↓", LibraryAlbumSortOrder.RELEASE_YEAR_DESC.pillLabel(selected = true))
        assertEquals("Release Date ↑", LibraryAlbumSortOrder.RELEASE_YEAR_ASC.pillLabel(selected = true))

        assertEquals(
            LibraryAlbumSortOrder.RELEASE_YEAR_DESC,
            LibraryAlbumSortOrder.RECENTLY_ADDED.toggledReleaseYearOrder(),
        )
        assertEquals(
            LibraryAlbumSortOrder.RELEASE_YEAR_ASC,
            LibraryAlbumSortOrder.RELEASE_YEAR_DESC.toggledReleaseYearOrder(),
        )
        assertEquals(
            LibraryAlbumSortOrder.RELEASE_YEAR_DESC,
            LibraryAlbumSortOrder.RELEASE_YEAR_ASC.toggledReleaseYearOrder(),
        )
    }

    @Test
    fun `artist album sort defaults to newest to oldest and supports all sort modes`() {
        assertEquals(ArtistAlbumSortOrder.RELEASE_YEAR_DESC, ArtistAlbumSortOrder.Default)

        val albums = listOf(
            album(id = "old", title = "Charlie", year = 2015, createdAtEpochMs = 3_000L, songCount = 14),
            album(id = "new", title = "Bravo", year = 2024, createdAtEpochMs = 1_000L, songCount = 8),
            album(id = "nodate", title = "Alpha", year = null, createdAtEpochMs = null, songCount = 20),
            album(id = "mid", title = "Delta", year = 2020, createdAtEpochMs = 2_000L, songCount = 14),
        )

        assertEquals(
            listOf("new", "mid", "old", "nodate"),
            AlbumSortComparators.sortArtistAlbums(albums).map { it.id },
        )
        assertEquals(
            listOf("old", "mid", "new", "nodate"),
            AlbumSortComparators.sortArtistAlbums(albums, ArtistAlbumSortOrder.RELEASE_YEAR_ASC).map { it.id },
        )
        assertEquals(
            listOf("nodate", "new", "old", "mid"),
            AlbumSortComparators.sortArtistAlbums(albums, ArtistAlbumSortOrder.TITLE_ASC).map { it.id },
        )
        assertEquals(
            listOf("old", "mid", "new", "nodate"),
            AlbumSortComparators.sortArtistAlbums(albums, ArtistAlbumSortOrder.RECENTLY_ADDED).map { it.id },
        )
        assertEquals(
            listOf("nodate", "mid", "old", "new"),
            AlbumSortComparators.sortArtistAlbums(albums, ArtistAlbumSortOrder.SONG_COUNT_DESC).map { it.id },
        )
    }
}
