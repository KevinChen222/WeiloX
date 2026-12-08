package com.amplayer.navidrome.ui

import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ServerId
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class ListenNowMergeTest {

    @Test
    fun `pull-to-refresh preserves existing Home hero albums across Stage 1 and unchanged Stage 2`() {
        val server = ServerId("srv-refresh")
        fun album(id: String) = Album(
            id = id,
            serverId = server,
            title = "Album $id",
            displayArtist = "Artist $id",
            coverArtId = "cov-$id",
        )

        val newest = persistentListOf(album("n1"), album("n2"))
        val recent = persistentListOf(album("r1"))
        val frequent = persistentListOf(album("f1"), album("f2"))
        val starred = persistentListOf(album("s1"))
        val random = persistentListOf(album("x1"))

        val initial = LibraryBrowseViewModel.mergeStage2ListenNow(
            current = LibraryBrowseViewModel.mergeStage1ListenNow(
                current = ListenNowSectionsState(),
                newest = newest,
                recent = recent,
            ),
            newest = newest,
            recent = recent,
            frequent = frequent,
            starred = starred,
            random = random,
        )
        assertEquals(listOf("f1", "f2", "n1", "n2", "r1"), initial.heroAlbums.map { it.id })

        // Pull-to-refresh Stage 1 MUST NOT overwrite heroAlbums with newest + recent
        val refreshStage1 = LibraryBrowseViewModel.mergeStage1ListenNow(
            current = initial,
            newest = newest,
            recent = recent,
        )
        assertSame(initial, refreshStage1)
        assertEquals(listOf("f1", "f2", "n1", "n2", "r1"), refreshStage1.heroAlbums.map { it.id })

        // Pull-to-refresh Stage 2 with identical hero IDs keeps the exact heroAlbums instance
        val refreshStage2 = LibraryBrowseViewModel.mergeStage2ListenNow(
            current = refreshStage1,
            newest = newest,
            recent = recent,
            frequent = frequent,
            starred = starred,
            random = random,
        )
        assertSame(initial, refreshStage2)

        // Transient empty network response in Stage 2 preserves existing heroAlbums
        val emptyStage2 = LibraryBrowseViewModel.mergeStage2ListenNow(
            current = refreshStage1,
            newest = persistentListOf(),
            recent = persistentListOf(),
            frequent = persistentListOf(),
            starred = persistentListOf(),
            random = persistentListOf(),
        )
        assertSame(initial.heroAlbums, emptyStage2.heroAlbums)
    }
}
