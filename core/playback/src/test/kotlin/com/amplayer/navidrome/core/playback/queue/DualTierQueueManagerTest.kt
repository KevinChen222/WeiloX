package com.amplayer.navidrome.core.playback.queue

import com.amplayer.navidrome.core.model.QueueSection
import com.amplayer.navidrome.core.model.QueueSourceContext
import com.amplayer.navidrome.core.model.QueueSourceType
import com.amplayer.navidrome.core.model.RepeatMode
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class DualTierQueueManagerTest {

    private val serverId = ServerId("srv-1")
    private var idCounter = 0

    private fun createManager(): DualTierQueueManager = DualTierQueueManager(
        idGenerator = { "item-${++idCounter}" },
        clockMs = { 1_700_000_000_000L + idCounter },
    )

    private fun song(
        id: String,
        trackNumber: Int? = null,
        albumId: String? = "alb-1",
    ): Song = Song(
        id = id,
        serverId = serverId,
        title = "Song $id",
        albumId = albumId,
        albumTitle = "Album",
        displayArtist = "Artist",
        trackNumber = trackNumber,
        durationMs = 180_000L,
    )

    @Test
    fun album1_playLaterA_playNextB_producesExactAppleMusicOrder() {
        val manager = createManager()
        val s1 = song("#1", trackNumber = 1)
        val s2 = song("#2", trackNumber = 2)
        val s3 = song("#3", trackNumber = 3)
        val songA = song("A", albumId = "alb-other")
        val songB = song("B", albumId = "alb-other")

        manager.setQueue(
            songs = listOf(s1, s2, s3),
            startIndex = 0,
            sourceContext = QueueSourceContext("Album", QueueSourceType.ALBUM, "alb-1"),
        )
        manager.playLater(listOf(songA))
        val snapshot = manager.playNext(listOf(songB))

        assertEquals(listOf("#1", "B", "A", "#2", "#3"), snapshot.items.map { it.song.id })
        assertEquals(0, snapshot.currentIndex)
        assertEquals(QueueSection.CURRENT, snapshot.items[0].section)
        assertEquals(QueueSection.UP_NEXT_PRIORITY, snapshot.items[1].section)
        assertEquals(QueueSection.UP_NEXT_PRIORITY, snapshot.items[2].section)
        assertEquals(QueueSection.CONTINUATION, snapshot.items[3].section)
        assertEquals(QueueSection.CONTINUATION, snapshot.items[4].section)
    }

    @Test
    fun multiTrackAlbum_playNextAndPlayLater_insertAtPriorityHeadAndTailAheadOfContinuation() {
        val songA = song("A", trackNumber = 1, albumId = "alb-main")
        val songB = song("B", trackNumber = 1, albumId = "alb-prio")
        val songC = song("C", trackNumber = 2, albumId = "alb-main")
        val albumDE = listOf(
            song("D", trackNumber = 1, albumId = "alb-new"),
            song("E", trackNumber = 2, albumId = "alb-new"),
        )

        // PLAY_NEXT on [A(cur), B(prio), C(cont)] -> [A, D, E, B, C]
        val nextManager = createManager()
        nextManager.setQueue(listOf(songA, songC), startIndex = 0)
        nextManager.playNext(listOf(songB))
        val afterPlayNext = nextManager.playNext(albumDE)

        assertEquals(listOf("A", "D", "E", "B", "C"), afterPlayNext.items.map { it.song.id })
        assertEquals(0, afterPlayNext.currentIndex)
        assertEquals(
            listOf(
                QueueSection.CURRENT,
                QueueSection.UP_NEXT_PRIORITY,
                QueueSection.UP_NEXT_PRIORITY,
                QueueSection.UP_NEXT_PRIORITY,
                QueueSection.CONTINUATION,
            ),
            afterPlayNext.items.map { it.section },
        )

        // PLAY_LATER on [A(cur), B(prio), C(cont)] -> [A, B, D, E, C]
        val laterManager = createManager()
        laterManager.setQueue(listOf(songA, songC), startIndex = 0)
        laterManager.playNext(listOf(songB))
        val afterPlayLater = laterManager.playLater(albumDE)

        assertEquals(listOf("A", "B", "D", "E", "C"), afterPlayLater.items.map { it.song.id })
        assertEquals(0, afterPlayLater.currentIndex)
        assertEquals(
            listOf(
                QueueSection.CURRENT,
                QueueSection.UP_NEXT_PRIORITY,
                QueueSection.UP_NEXT_PRIORITY,
                QueueSection.UP_NEXT_PRIORITY,
                QueueSection.CONTINUATION,
            ),
            afterPlayLater.items.map { it.section },
        )
    }

    @Test
    fun toggleShuffle_preservesPriorityQueueAndRestoresContinuationOrder() {
        val manager = createManager()
        val albumSongs = (1..8).map { song("track-$it", trackNumber = it) }
        val priority1 = song("prio-1", albumId = "alb-x")
        val priority2 = song("prio-2", albumId = "alb-x")

        manager.setQueue(albumSongs, startIndex = 0)
        manager.playLater(listOf(priority2))
        manager.playNext(listOf(priority1))

        val shuffled = manager.toggleShuffle(random = Random(42))
        assertTrue(shuffled.isShuffleEnabled)
        assertEquals("track-1", shuffled.currentItem?.song?.id)
        // UP_NEXT_PRIORITY must remain completely untouched in exact order.
        assertEquals(listOf("prio-1", "prio-2"), shuffled.priorityUpNextItems.map { it.song.id })
        // Continuation items should be shuffled (with deterministic seed 42 over 7 items).
        val shuffledContIds = shuffled.continuationItems.map { it.song.id }
        assertEquals(
            setOf("track-2", "track-3", "track-4", "track-5", "track-6", "track-7", "track-8"),
            shuffledContIds.toSet(),
        )
        assertTrue(
            "Expected shuffled continuation to differ from sequential order",
            shuffledContIds != (2..8).map { "track-$it" },
        )

        // Turning shuffle off restores continuation to originalIndex order while keeping priority intact.
        val restored = manager.toggleShuffle(random = Random(42))
        assertFalse(restored.isShuffleEnabled)
        assertEquals(listOf("prio-1", "prio-2"), restored.priorityUpNextItems.map { it.song.id })
        assertEquals((2..8).map { "track-$it" }, restored.continuationItems.map { it.song.id })
    }

    @Test
    fun disablingAutoplay_clearsOnlyAutoplaySection() {
        val manager = createManager()
        val s1 = song("s1", 1)
        val s2 = song("s2", 2)
        val s3 = song("s3", 3)
        val prio = song("prio")
        val auto1 = song("auto-1")
        val auto2 = song("auto-2")

        manager.setQueue(listOf(s1, s2, s3), startIndex = 1)
        manager.playNext(listOf(prio))
        manager.setAutoplayEnabled(true)
        val withAutoplay = manager.appendAutoplaySongs(listOf(auto1, auto2))

        assertEquals(listOf("s1"), withAutoplay.historyItems.map { it.song.id })
        assertEquals("s2", withAutoplay.currentItem?.song?.id)
        assertEquals(listOf("prio"), withAutoplay.priorityUpNextItems.map { it.song.id })
        assertEquals(listOf("s3"), withAutoplay.continuationItems.map { it.song.id })
        assertEquals(listOf("auto-1", "auto-2"), withAutoplay.autoplayItems.map { it.song.id })

        val afterDisable = manager.setAutoplayEnabled(false)
        assertFalse(afterDisable.isAutoplayEnabled)
        assertTrue(afterDisable.autoplayItems.isEmpty())
        assertEquals(listOf("s1", "s2", "prio", "s3"), afterDisable.items.map { it.song.id })
        assertEquals(1, afterDisable.currentIndex)
        assertEquals("s2", afterDisable.currentItem?.song?.id)
    }

    @Test
    fun advanceRemoveMoveAndStarredUpdate_maintainSectionInvariants() {
        val manager = createManager()
        val s1 = song("s1", 1)
        val s2 = song("s2", 2)
        val s3 = song("s3", 3)

        manager.setQueue(listOf(s1, s2, s3), startIndex = 0)
        manager.setRepeatMode(RepeatMode.ALL)

        val advanced = manager.advanceToNext()
        assertEquals(1, advanced.currentIndex)
        assertEquals(QueueSection.HISTORY, advanced.items[0].section)
        assertEquals(QueueSection.CURRENT, advanced.items[1].section)

        // Wrap around on RepeatMode.ALL
        manager.advanceToNext() // index 2
        val wrapped = manager.advanceToNext()
        assertEquals(0, wrapped.currentIndex)
        assertEquals("s1", wrapped.currentItem?.song?.id)

        // Move item 2 before item 1
        val moved = manager.moveItem(fromIndex = 2, toIndex = 1)
        assertEquals(listOf("s1", "s3", "s2"), moved.items.map { it.song.id })

        // Update starred flag
        val starred = manager.updateSongStarred(songId = "s1", isStarred = true, starredAtEpochMs = 999L)
        assertTrue(starred.currentItem?.song?.isStarred == true)

        // Remove current item advances cleanly
        val removed = manager.removeItem(starred.items[0].queueItemId)
        assertEquals(listOf("s3", "s2"), removed.items.map { it.song.id })
        assertEquals(0, removed.currentIndex)
        assertEquals(QueueSection.CURRENT, removed.items[0].section)

        // Clear resets queue completely for server switch
        val cleared = manager.clear()
        assertTrue(cleared.items.isEmpty())
        assertEquals(-1, cleared.currentIndex)
        assertEquals(null, cleared.currentItem)
        assertEquals(0L, cleared.positionMs)
        assertEquals(null, cleared.sourceContext)
        assertEquals(RepeatMode.ALL, cleared.repeatMode)
    }

    @Test
    fun setQueueWithShuffle_randomizesStartingTrackWithNoDuplicates() {
        val albumSongs = (1..12).map { song("track-$it", trackNumber = it) }
        val expectedIds = albumSongs.map { it.id }.toSet()
        val firstTrackIds = mutableSetOf<String>()

        for (seed in 1..20) {
            val manager = createManager()
            val snapshot = manager.setQueue(
                songs = albumSongs,
                startIndex = 0,
                sourceContext = QueueSourceContext("Album", QueueSourceType.ALBUM, "alb-1"),
                shuffle = true,
                random = Random(seed),
            )
            assertTrue(snapshot.isShuffleEnabled)
            assertEquals(0, snapshot.currentIndex)
            assertEquals(QueueSection.CURRENT, snapshot.items.first().section)
            assertTrue(snapshot.items.drop(1).all { it.section == QueueSection.CONTINUATION })
            val queuedIds = snapshot.items.map { it.song.id }
            assertEquals(albumSongs.size, queuedIds.size)
            assertEquals(expectedIds, queuedIds.toSet())
            firstTrackIds += queuedIds.first()
        }

        assertTrue(
            "Expected album shuffle to pick diverse starting tracks instead of always track-1, got $firstTrackIds",
            firstTrackIds.size > 1 && firstTrackIds.any { it != "track-1" },
        )

        // Turning shuffle off restores remaining continuation items to original album track order.
        val manager = createManager()
        val shuffled = manager.setQueue(
            songs = albumSongs,
            startIndex = 0,
            shuffle = true,
            random = Random(7),
        )
        val startedId = shuffled.currentItem!!.song.id
        val unshuffled = manager.toggleShuffle(random = Random(7))
        assertFalse(unshuffled.isShuffleEnabled)
        assertEquals(startedId, unshuffled.currentItem?.song?.id)
        assertEquals(
            albumSongs.map { it.id }.filterNot { it == startedId },
            unshuffled.continuationItems.map { it.song.id },
        )
    }

    @Test
    fun setQueueWithShuffleAndExplicitNonZeroStartIndex_pinsRequestedTrack() {
        val manager = createManager()
        val albumSongs = (1..8).map { song("track-$it", trackNumber = it) }

        val snapshot = manager.setQueue(
            songs = albumSongs,
            startIndex = 3,
            shuffle = true,
            random = Random(99),
        )

        assertEquals(0, snapshot.currentIndex)
        assertEquals("track-4", snapshot.currentItem?.song?.id)
        assertEquals(albumSongs.map { it.id }.toSet(), snapshot.items.map { it.song.id }.toSet())
        assertEquals(albumSongs.size, snapshot.items.size)
    }

    @Test
    fun appendContinuationSongs_insertsIntoContinuationBeforeAutoplayAndWorksWithAutoplayOff() {
        val manager = createManager()
        val p1 = song("p1", 1)
        val p2 = song("p2", 2)
        val p3 = song("p3", 3)
        val prio = song("prio")
        val auto1 = song("auto-1")

        // Autoplay OFF path: single song -> append P2, P3 into CONTINUATION + set sourceContext
        val initialOff = manager.setQueue(listOf(p1), startIndex = 0, sourceContext = null)
        assertFalse(initialOff.isAutoplayEnabled)
        val q1Id = initialOff.currentItem!!.queueItemId
        val ctx = QueueSourceContext("Multi-P Series", QueueSourceType.ALBUM, "series-1")
        val afterOff = manager.appendContinuationSongs(q1Id, listOf(p2, p3), sourceContextUpdate = ctx)

        assertEquals(listOf("p1", "p2", "p3"), afterOff.items.map { it.song.id })
        assertEquals(
            listOf(QueueSection.CURRENT, QueueSection.CONTINUATION, QueueSection.CONTINUATION),
            afterOff.items.map { it.section },
        )
        assertEquals(ctx, afterOff.sourceContext)

        // Priority + existing Continuation + Autoplay ordering invariant
        manager.playNext(listOf(prio))
        manager.setAutoplayEnabled(true)
        manager.appendAutoplaySongs(listOf(auto1))
        val p4 = song("p4", 4)
        val existingCtx = manager.currentSnapshot.sourceContext
        val afterOrdering = manager.appendContinuationSongs(
            expectedCurrentQueueItemId = q1Id,
            songs = listOf(p4),
            sourceContextUpdate = QueueSourceContext("Ignored Override", QueueSourceType.PLAYLIST, "other"),
        )

        assertEquals(listOf("p1", "prio", "p2", "p3", "p4", "auto-1"), afterOrdering.items.map { it.song.id })
        assertEquals(
            listOf(
                QueueSection.CURRENT,
                QueueSection.UP_NEXT_PRIORITY,
                QueueSection.CONTINUATION,
                QueueSection.CONTINUATION,
                QueueSection.CONTINUATION,
                QueueSection.AUTOPLAY,
            ),
            afterOrdering.items.map { it.section },
        )
        // Must not clobber existing non-null sourceContext
        assertEquals(existingCtx, afterOrdering.sourceContext)
    }

    @Test
    fun appendContinuationSongs_deduplicatesByServerIdAndIdRejectsMismatchedCurrentAndPreservesShuffleRestore() {
        val manager = createManager()
        val p1 = song("p1", 1)
        val p2 = song("p2", 2)
        val otherServerP1 = p1.copy(serverId = ServerId("srv-2"))

        val started = manager.setQueue(listOf(p1), startIndex = 0, shuffle = true, random = Random(11))
        val q1Id = started.currentItem!!.queueItemId

        // Mismatched queueItemId is a strict no-op
        val ignored = manager.appendContinuationSongs("wrong-id", listOf(p2))
        assertEquals(started, ignored)

        // Deduplicates against active item and incoming duplicates while preserving distinct serverId
        val extra = (2..7).map { song("p$it", it) }
        val appended = manager.appendContinuationSongs(
            expectedCurrentQueueItemId = q1Id,
            songs = listOf(p1, extra[0], extra[0], otherServerP1) + extra.drop(1),
            random = Random(42),
        )
        assertEquals("p1", appended.currentItem?.song?.id)
        val expectedOrderedIds = listOf("p2", "p1", "p3", "p4", "p5", "p6", "p7")
        assertEquals(expectedOrderedIds.size, appended.continuationItems.size)
        assertTrue(appended.continuationItems.any { it.song.serverId == ServerId("srv-2") && it.song.id == "p1" })

        // Turning shuffle OFF restores appended items to exact sequential originalIndex order
        val unshuffled = manager.toggleShuffle(random = Random(42))
        assertFalse(unshuffled.isShuffleEnabled)
        assertEquals(expectedOrderedIds, unshuffled.continuationItems.map { it.song.id })
    }

    @Test
    fun appendContinuationSongs_promotesMatchingAutoplayTracksIntoContinuationWithoutDuplicates() {
        val manager = createManager()
        val h1 = song("h1", 0)
        val p1 = song("p1", 1)
        val prio = song("prio")
        val p2 = song("p2", 2)
        val p3 = song("p3", 3)
        val p4 = song("p4", 4)
        val sim0 = song("sim-0")
        val sim1 = song("sim-1")
        val sim2 = song("sim-2")
        val otherServerP2 = p2.copy(serverId = ServerId("srv-2"))

        val started = manager.setQueue(listOf(h1, p1), startIndex = 1, sourceContext = null)
        val q1Id = started.currentItem!!.queueItemId
        manager.playNext(listOf(prio))
        manager.setAutoplayEnabled(true)
        // Autoplay resolves first containing P2 and P3 interleaved with other similar tracks.
        manager.appendAutoplaySongs(listOf(sim0, p2, otherServerP2, sim1, p3, sim2))

        val ctx = QueueSourceContext("Multi-P Series", QueueSourceType.ALBUM, "series-1")
        val promoted = manager.appendContinuationSongs(
            expectedCurrentQueueItemId = q1Id,
            songs = listOf(h1, p1, prio, p2, p3, p4, p2),
            sourceContextUpdate = ctx,
        )

        assertEquals(
            listOf("h1", "p1", "prio", "p2", "p3", "p4", "sim-0", "p2", "sim-1", "sim-2"),
            promoted.items.map { it.song.id },
        )
        assertEquals(
            listOf(
                QueueSection.HISTORY,
                QueueSection.CURRENT,
                QueueSection.UP_NEXT_PRIORITY,
                QueueSection.CONTINUATION,
                QueueSection.CONTINUATION,
                QueueSection.CONTINUATION,
                QueueSection.AUTOPLAY,
                QueueSection.AUTOPLAY,
                QueueSection.AUTOPLAY,
                QueueSection.AUTOPLAY,
            ),
            promoted.items.map { it.section },
        )
        assertEquals(listOf("p2", "p3", "p4"), promoted.continuationItems.map { it.song.id })
        assertEquals(
            listOf(
                serverId to "sim-0",
                ServerId("srv-2") to "p2",
                serverId to "sim-1",
                serverId to "sim-2",
            ),
            promoted.autoplayItems.map { it.song.serverId to it.song.id },
        )
        assertEquals(
            promoted.items.size,
            promoted.items.map { it.song.serverId to it.song.id }.distinct().size,
        )
        assertEquals(ctx, promoted.sourceContext)
    }
}
