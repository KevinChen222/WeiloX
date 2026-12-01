package com.amplayer.navidrome.core.database.mapper

import com.amplayer.navidrome.core.database.entity.PlaybackQueueItemEntity
import com.amplayer.navidrome.core.database.entity.PlaybackQueueStateEntity
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.PlaybackQueueItem
import com.amplayer.navidrome.core.model.PlaybackQueueSnapshot
import com.amplayer.navidrome.core.model.QueueSection
import com.amplayer.navidrome.core.model.QueueSourceContext
import com.amplayer.navidrome.core.model.QueueSourceType
import com.amplayer.navidrome.core.model.ReplayGainInfo
import com.amplayer.navidrome.core.model.RepeatMode
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlaybackPersistenceMappersTest {

    private val serverId = ServerId("srv-1")

    private fun song(id: String, title: String) = Song(
        id = id,
        serverId = serverId,
        title = title,
        displayArtist = "Artist",
        artists = persistentListOf(ArtistRef("art-1", "Artist")),
        replayGain = ReplayGainInfo(trackGainDb = -6.2, albumGainDb = -5.8),
    )

    @Test
    fun `queue snapshot round-trips dual-tier sections, duplicate songs and source context`() {
        val song1 = song("s-1", "Track One")
        val song2 = song("s-2", "Track Two")
        val song3 = song("s-3", "Similar Radio")

        val original = PlaybackQueueSnapshot(
            items = persistentListOf(
                PlaybackQueueItem("q-0", song1, QueueSection.HISTORY, originalIndex = 0, addedAtEpochMs = 100L),
                PlaybackQueueItem("q-1", song2, QueueSection.CURRENT, originalIndex = 1, addedAtEpochMs = 200L),
                PlaybackQueueItem("q-2", song1, QueueSection.UP_NEXT_PRIORITY, originalIndex = 2, addedAtEpochMs = 300L),
                PlaybackQueueItem("q-3", song3, QueueSection.AUTOPLAY, originalIndex = 3, addedAtEpochMs = 400L),
            ),
            currentIndex = 1,
            positionMs = 138_420L,
            repeatMode = RepeatMode.ALL,
            isShuffleEnabled = true,
            isAutoplayEnabled = true,
            sourceContext = QueueSourceContext(
                title = "Random Access Memories",
                type = QueueSourceType.ALBUM,
                sourceId = "alb-1",
            ),
        )

        val stateEntity = original.toStateEntity(serverId = serverId, updatedAtEpochMs = 999L)
        val itemEntities = original.toItemEntities(serverId = serverId).reversed()
        val restored = assemblePlaybackQueueSnapshot(
            state = stateEntity,
            itemEntities = itemEntities,
            songsById = mapOf(song1.id to song1, song2.id to song2, song3.id to song3),
        )

        assertEquals(original, restored)
    }

    @Test
    fun `missing songs and unknown enum values degrade gracefully without throwing`() {
        val song1 = song("s-1", "Only Remaining Track")
        val state = PlaybackQueueStateEntity(
            serverId = serverId.value,
            currentIndex = 5,
            positionMs = -42L,
            repeatMode = "UNKNOWN_MODE",
            isShuffleEnabled = false,
            isAutoplayEnabled = true,
            sourceTitle = "Mystery",
            sourceType = "UNKNOWN_SOURCE",
            sourceId = null,
            updatedAtEpochMs = 100L,
        )
        val items = listOf(
            PlaybackQueueItemEntity(
                serverId = serverId.value,
                orderIndex = 0,
                queueItemId = "q-0",
                originalIndex = 0,
                section = "FUTURE_SECTION",
                songId = "s-1",
                addedAtEpochMs = 10L,
            ),
            PlaybackQueueItemEntity(
                serverId = serverId.value,
                orderIndex = 1,
                queueItemId = "q-1",
                originalIndex = 1,
                section = QueueSection.CONTINUATION.name,
                songId = "missing-song",
                addedAtEpochMs = 20L,
            ),
        )

        val restored = assemblePlaybackQueueSnapshot(
            state = state,
            itemEntities = items,
            songsById = mapOf(song1.id to song1),
        )

        assertEquals(1, restored.items.size)
        assertEquals(0, restored.currentIndex)
        assertEquals(0L, restored.positionMs)
        assertEquals(RepeatMode.OFF, restored.repeatMode)
        assertEquals(QueueSection.CONTINUATION, restored.items.single().section)
        assertNull(restored.sourceContext)
    }
}
