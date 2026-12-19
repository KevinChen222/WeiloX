package com.amplayer.navidrome.core.database.repository

import com.amplayer.navidrome.core.database.dao.AlbumGenreCoverRow
import com.amplayer.navidrome.core.database.dao.ByGenreListCoverRow
import com.amplayer.navidrome.core.database.dao.SongGenreCoverRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GenreCoverLookupHelperTest {

    @Test
    fun parseByGenreFilterKey_parsesGenreAndFolderSafely() {
        assertEquals("Jazz" to "", parseByGenreFilterKey("genre=Jazz|folder="))
        assertEquals("Electronic" to "f-2", parseByGenreFilterKey("genre=Electronic|folder=f-2"))
        assertEquals("Rock|Indie" to "f-1", parseByGenreFilterKey("genre=Rock|Indie|folder=f-1"))
        assertNull(parseByGenreFilterKey("genre=|folder="))
        assertNull(parseByGenreFilterKey("folder=f-1"))
        assertNull(parseByGenreFilterKey("invalid"))
    }

    @Test
    fun mergeCachedGenreCoverArtIds_prioritizesGenreMatchedSourcesAndFiltersFolder() {
        val merged = mergeCachedGenreCoverArtIds(
            expectedFolder = "folder-1",
            byGenreListRows = listOf(
                ByGenreListCoverRow("genre=Jazz|folder=folder-1", "cover-jazz-list", 0),
                ByGenreListCoverRow("genre=Jazz|folder=folder-2", "cover-wrong-folder", 0),
                ByGenreListCoverRow("genre=Pop|folder=folder-2", "cover-pop-wrong-folder", 0),
                ByGenreListCoverRow("genre=Rock|folder=folder-1", "   ", 0),
            ),
            albumGenreRows = listOf(
                AlbumGenreCoverRow("cover-jazz-album", listOf("Jazz", "Soul")),
                AlbumGenreCoverRow("cover-electronic-album", listOf(" Electronic ", "Ambient")),
                AlbumGenreCoverRow("", listOf("Classical")),
            ),
            songGenreRows = listOf(
                SongGenreCoverRow("SOUL", "cover-soul-song"),
                SongGenreCoverRow("Classical", "cover-classical-song"),
                SongGenreCoverRow("Pop", "cover-pop-song"),
            ),
        )

        // BY_GENRE list wins for Jazz (within matching folder).
        assertEquals("cover-jazz-list", merged["jazz"])
        // Album genres beat song genres for Soul and cover Electronic/Ambient.
        assertEquals("cover-jazz-album", merged["soul"])
        assertEquals("cover-electronic-album", merged["electronic"])
        assertEquals("cover-electronic-album", merged["ambient"])
        // Song genre fallback supplies Classical and Pop (wrong-folder BY_GENRE ignored).
        assertEquals("cover-classical-song", merged["classical"])
        assertEquals("cover-pop-song", merged["pop"])
        // Blank cover entries are never emitted.
        assertNull(merged["rock"])
    }
}
