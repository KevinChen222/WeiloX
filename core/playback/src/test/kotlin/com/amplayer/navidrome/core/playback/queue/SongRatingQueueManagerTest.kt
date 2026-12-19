package com.amplayer.navidrome.core.playback.queue

import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class SongRatingQueueManagerTest {

    private val serverA = ServerId("srv-a")
    private val serverB = ServerId("srv-b")

    private fun song(serverId: ServerId, id: String, rating: Int? = null): Song = Song(
        id = id,
        serverId = serverId,
        title = "Track $id",
        displayArtist = "Artist",
        userRating = rating,
    )

    @Test
    fun `updateSongRating updates all matching items for serverId and clears on 0 or null`() {
        val manager = DualTierQueueManager()
        manager.setQueue(
            songs = listOf(
                song(serverA, "s1"),
                song(serverA, "s2"),
                song(serverA, "s1"),
                song(serverB, "s1", rating = 5),
            ),
            startIndex = 0,
        )

        val rated = manager.updateSongRating(serverA, "s1", 4)
        assertEquals(4, rated.currentItem?.song?.userRating)
        assertEquals(listOf(4, null, 4, 5), rated.items.map { it.song.userRating })

        val clearedByZero = manager.updateSongRating(serverA, "s1", 0)
        assertNull(clearedByZero.currentItem?.song?.userRating)
        assertEquals(listOf(null, null, null, 5), clearedByZero.items.map { it.song.userRating })

        // No-op when target song is not in queue returns identical snapshot reference
        val before = manager.currentSnapshot
        val unchanged = manager.updateSongRating(serverA, "missing", 3)
        assertSame(before, unchanged)
    }
}
