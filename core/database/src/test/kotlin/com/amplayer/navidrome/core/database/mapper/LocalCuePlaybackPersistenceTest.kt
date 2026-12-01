package com.amplayer.navidrome.core.database.mapper

import com.amplayer.navidrome.core.database.entity.SongWithRelations
import com.amplayer.navidrome.core.model.LocalCuePlaybackPath
import com.amplayer.navidrome.core.model.PlaybackQueueItem
import com.amplayer.navidrome.core.model.PlaybackQueueSnapshot
import com.amplayer.navidrome.core.model.QueueSection
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Test

class LocalCuePlaybackPersistenceTest {
    @Test
    fun `queue restore retrieves each CUE span by song ID and retains clip-relative position`() {
        val server = ServerId("local:test")
        val uri = "content://music/document/primary%3AMusic%2Fimage.flac"
        val ranges = listOf(LocalCuePlaybackPath(uri, 0, 40_013), LocalCuePlaybackPath(uri, 40_013, null))
        val songs = ranges.mapIndexed { index, range ->
            Song(id = "virtual-$index", serverId = server, title = "Track $index", displayArtist = "Artist", path = range.encode())
        }
        val current = PlaybackQueueItem("q-1", songs[1], QueueSection.CURRENT, 0, 100)
        val next = PlaybackQueueItem("q-2", songs[0], QueueSection.CONTINUATION, 1, 100)
        val snapshot = PlaybackQueueSnapshot(items = persistentListOf(current, next), currentIndex = 0, positionMs = 1_234)
        val catalogFromRoom = songs.map { SongWithRelations(it.toEntity(), emptyList(), emptyList()).toDomain() }
        val restored = assemblePlaybackQueueSnapshot(
            state = snapshot.toStateEntity(server, 100),
            itemEntities = snapshot.toItemEntities(server),
            songsById = catalogFromRoom.associateBy { it.id },
        )
        assertEquals(1_234L, restored.positionMs)
        assertEquals(listOf("q-1", "q-2"), restored.items.map { it.queueItemId })
        assertEquals(ranges.reversed(), restored.items.map { LocalCuePlaybackPath.decode(it.song.path) })
    }
}
