package com.amplayer.navidrome.ui.album

import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AlbumTrackNumberSlotWidthTest {

    @Test
    fun standardOneAndTwoDigitAlbumsPreserveDefaultSlotWidth() {
        assertEquals(26.dp, ALBUM_TRACK_NUMBER_SLOT_WIDTH)
        assertEquals(ALBUM_TRACK_NUMBER_SLOT_WIDTH, resolveAlbumTrackNumberSlotWidth(0))
        assertEquals(ALBUM_TRACK_NUMBER_SLOT_WIDTH, resolveAlbumTrackNumberSlotWidth(1))
        assertEquals(ALBUM_TRACK_NUMBER_SLOT_WIDTH, resolveAlbumTrackNumberSlotWidth(2))
        assertEquals(56.dp, ALBUM_TRACK_DIVIDER_START_INDENT)
        assertEquals(
            ALBUM_TRACK_DIVIDER_START_INDENT,
            resolveAlbumTrackDividerStartIndent(ALBUM_TRACK_NUMBER_SLOT_WIDTH),
        )
    }

    @Test
    fun threeAndFourDigitTrackNumbersExpandSlotAndDividerIndent() {
        val width3 = resolveAlbumTrackNumberSlotWidth(3)
        val width4 = resolveAlbumTrackNumberSlotWidth(4)
        val width5 = resolveAlbumTrackNumberSlotWidth(5)
        assertEquals(34.dp, width3)
        assertEquals(44.dp, width4)
        assertEquals(54.dp, width5)
        assertEquals(64.dp, resolveAlbumTrackDividerStartIndent(width3))
        assertEquals(74.dp, resolveAlbumTrackDividerStartIndent(width4))
    }

    @Test
    fun discGroupsComputeMaxWidthFromExplicitTrackNumbersAndFallbackIndices() {
        val shortSongs = (1..25).map { idx -> fakeSong(id = "s$idx", trackNumber = idx) }
        val shortGroups = shortSongs.groupBy { it.discNumber }.entries.toList()
        assertEquals(26.dp, resolveAlbumTrackNumberSlotWidthForDiscGroups(shortGroups))
        assertEquals(56.dp, resolveAlbumTrackDividerStartIndent(resolveAlbumTrackNumberSlotWidthForDiscGroups(shortGroups)))

        val hundredSongs = (1..105).map { idx -> fakeSong(id = "h$idx", trackNumber = idx) }
        val hundredGroups = hundredSongs.groupBy { it.discNumber }.entries.toList()
        assertEquals(34.dp, resolveAlbumTrackNumberSlotWidthForDiscGroups(hundredGroups))

        // When trackNumber is null, fallback 1-based index >= 100 must also trigger 3-digit width
        val untaggedLongAlbum = (0 until 100).map { idx -> fakeSong(id = "u$idx", trackNumber = null) }
        val untaggedGroups = untaggedLongAlbum.groupBy { it.discNumber }.entries.toList()
        assertEquals(34.dp, resolveAlbumTrackNumberSlotWidthForDiscGroups(untaggedGroups))
    }

    @Test
    fun albumDetailActionIconsShareUniformViewportAndStrokeWidth() {
        assertEquals(24f, AlbumDetailIcons.Shuffle.viewportWidth, 0.001f)
        assertEquals(24f, AlbumDetailIcons.Add.viewportWidth, 0.001f)
        assertEquals(24f, AlbumDetailIcons.Checkmark.viewportWidth, 0.001f)
        assertEquals(24f, AlbumDetailIcons.Add.viewportHeight, 0.001f)
        assertEquals(24f, AlbumDetailIcons.Checkmark.viewportHeight, 0.001f)
        assertTrue(AlbumDetailIcons.ACTION_STROKE_WIDTH == 2.45f)
    }

    private fun fakeSong(id: String, trackNumber: Int?): Song = Song(
        id = id,
        serverId = ServerId("srv-1"),
        title = "Track $id",
        albumId = "alb-1",
        albumTitle = "Album",
        displayArtist = "Artist",
        trackNumber = trackNumber,
        discNumber = 1,
        durationMs = 180_000L,
    )
}
