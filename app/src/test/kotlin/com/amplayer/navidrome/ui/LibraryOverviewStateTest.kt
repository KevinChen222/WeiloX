package com.amplayer.navidrome.ui

import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.subsonic.model.StarredItems
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Test

class LibraryOverviewStateTest {

    @Test
    fun `buildLibraryOverviewState pre-sorts artists case-insensitively and builds letter index map`() {
        val srv = ServerId("srv-1")
        val raw = persistentListOf(
            Artist(serverId = srv, id = "1", name = "Zedd", albumCount = 3),
            Artist(serverId = srv, id = "2", name = "周杰伦", albumCount = 10),
            Artist(serverId = srv, id = "3", name = "adele", albumCount = 4),
            Artist(serverId = srv, id = "4", name = "Aimer", albumCount = 6),
            Artist(serverId = srv, id = "5", name = "100 gecs", albumCount = 2),
        )

        val state = buildLibraryOverviewState(
            artists = raw,
            playlists = persistentListOf(),
            genres = persistentListOf(),
            starred = StarredItems(),
            musicFolders = persistentListOf(),
        )

        assertEquals(
            listOf("100 gecs", "adele", "Aimer", "Zedd", "周杰伦"),
            state.sortedArtists.map { it.name },
        )
        assertEquals(0, state.artistLetterIndexMap['#'])
        assertEquals(1, state.artistLetterIndexMap['A'])
        assertEquals(3, state.artistLetterIndexMap['Z'])
        assertEquals(3, state.artistLetterIndexMap.size)
    }
}
