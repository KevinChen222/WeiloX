package com.amplayer.navidrome.core.database.repository

import com.amplayer.navidrome.core.database.entity.PlaylistEntity
import com.amplayer.navidrome.core.database.entity.PlaylistSongCrossRef
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import org.junit.Assert.assertEquals
import org.junit.Test

class LocalPlaylistRescanTest {
    private val serverId = ServerId("local:library")
    private val playlist = PlaylistEntity(
        serverId = serverId.value,
        id = "device-playlist:mix",
        name = "Mix",
        songCount = 4,
        durationSec = 99,
        coverArtId = "old-cover",
        createdAtEpochMs = 100L,
        changedAtEpochMs = 200L,
    )

    @Test
    fun `retained tracks follow playlist order with fresh metadata and no duplicates`() {
        val scan = listOf(song("a", 2_900, "a-cover"), song("new", 500, null), song("b", 1_800, "b-cover"))
        val (summary, refs) = rebuildLocalDevicePlaylist(
            playlist,
            listOf("missing", "b", "a", "b"),
            scan.associateBy { it.id },
        )

        assertEquals(playlist.copy(songCount = 2, durationSec = 3, coverArtId = "b-cover"), summary)
        assertEquals(
            listOf(
                PlaylistSongCrossRef(serverId.value, playlist.id, "b", 0),
                PlaylistSongCrossRef(serverId.value, playlist.id, "a", 1),
            ),
            refs,
        )
    }

    @Test
    fun `empty scan keeps playlist metadata and clears track totals`() {
        val (summary, refs) = rebuildLocalDevicePlaylist(playlist, listOf("missing"), emptyMap())

        assertEquals(playlist.copy(songCount = 0, durationSec = 0, coverArtId = null), summary)
        assertEquals(emptyList<PlaylistSongCrossRef>(), refs)
    }

    @Test
    fun `empty playlist never gains tracks from a scan`() {
        val empty = playlist.copy(songCount = 0, durationSec = 0, coverArtId = null)
        val (summary, refs) = rebuildLocalDevicePlaylist(empty, emptyList(), mapOf("a" to song("a", 1000, null)))

        assertEquals(empty, summary)
        assertEquals(emptyList<PlaylistSongCrossRef>(), refs)
    }

    private fun song(id: String, durationMs: Long, coverArtId: String?) = Song(
        id = id,
        serverId = serverId,
        title = id,
        displayArtist = "Artist",
        durationMs = durationMs,
        coverArtId = coverArtId,
    )
}
