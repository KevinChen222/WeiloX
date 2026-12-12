package com.amplayer.navidrome.core.playback

import com.amplayer.navidrome.core.model.PODCAST_EPISODE_MEDIA_TYPE
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.sync.PodcastResumeCheckpoint
import com.amplayer.navidrome.core.playback.sync.PodcastResumeTracker
import com.amplayer.navidrome.core.source.EpisodeResumeProgress
import com.amplayer.navidrome.core.source.PluginSnapshotStorageController
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class Stage3PodcastResumeCheckpointTest {

    @Test
    fun `checkpointEvents emits position-free checkpoints strictly after storage save and ignores music ticks`() =
        runTest {
            val testDispatcher = UnconfinedTestDispatcher(testScheduler)
            val persisted = CopyOnWriteArrayList<EpisodeResumeProgress>()
            val checkpointsSeenWithPersistedCount = CopyOnWriteArrayList<Pair<PodcastResumeCheckpoint, Int>>()
            var nowMs = 1_785_000_000_000L

            val storageController = object : PluginSnapshotStorageController {
                override suspend fun saveEpisodeResumeProgress(
                    serverId: ServerId,
                    progress: EpisodeResumeProgress,
                ) {
                    persisted += progress
                }
            }

            val tracker = PodcastResumeTracker(
                snapshotStorageController = storageController,
                ioDispatcher = testDispatcher,
                checkpointIntervalMs = 30_000L,
                wallClockMs = { nowMs },
            )

            val collectorJob = backgroundScope.launch(testDispatcher) {
                tracker.checkpointEvents.collect { cp ->
                    checkpointsSeenWithPersistedCount += cp to persisted.size
                }
            }

            val pluginServer = ServerId.forPlugin("pod_demo")
            val musicSong = Song(
                id = "music_1",
                serverId = pluginServer,
                title = "Normal Song",
                displayArtist = "Artist",
                durationMs = 240_000L,
            )
            val podcastEpisode = Song(
                id = "ep_42",
                serverId = pluginServer,
                title = "Episode 42",
                displayArtist = "Host",
                durationMs = 600_000L,
                sourcePayloadJson = """{"__weiloxMediaType":"$PODCAST_EPISODE_MEDIA_TYPE","podcastId":"pod_9","episodeId":"ep_42"}""",
            )

            // 1. Normal music playback emits 0 checkpoints
            tracker.onActivePlaybackTick("q1", musicSong, positionMs = 45_000L, durationMs = 240_000L, elapsedMs = 45_000L)
            tracker.onPauseOrStop("q1", musicSong, positionMs = 50_000L, durationMs = 240_000L, elapsedMs = 50_000L)
            assertTrue(checkpointsSeenWithPersistedCount.isEmpty())

            // 2. Podcast playback emits initial 30s checkpoint ONLY after storageController.saveEpisodeResumeProgress completes
            tracker.onActivePlaybackTick("q2", podcastEpisode, positionMs = 15_000L, durationMs = 600_000L, elapsedMs = 10_000L)
            assertEquals(1, checkpointsSeenWithPersistedCount.size)
            val (firstCp, countAtFirstEmit) = checkpointsSeenWithPersistedCount.single()
            assertEquals("Snapshot must already be saved before checkpointEvents emits", 1, countAtFirstEmit)
            assertEquals(pluginServer, firstCp.serverId)
            assertEquals("ep_42", firstCp.episodeId)
            assertEquals("pod_9", firstCp.podcastId)
            assertEquals(15_000L, firstCp.positionMs)
            assertEquals(600_000L, firstCp.durationMs)
            assertFalse(firstCp.completed)
            assertEquals(nowMs, firstCp.updatedAtEpochMs)
            assertEquals(persisted.single(), firstCp.toEpisodeResumeProgress())

            // 3. Intermediate ticks < 30s emit 0 checkpoints (0 high-frequency positionMs spam)
            nowMs += 10_000L
            tracker.onActivePlaybackTick("q2", podcastEpisode, positionMs = 25_000L, durationMs = 600_000L, elapsedMs = 20_000L)
            assertEquals(1, checkpointsSeenWithPersistedCount.size)

            // 4. Pause immediately flushes & emits updated checkpoint, and completion marks completed=true
            nowMs += 5_000L
            tracker.onPauseOrStop("q2", podcastEpisode, positionMs = 595_000L, durationMs = 600_000L, elapsedMs = 25_000L)
            assertEquals(2, checkpointsSeenWithPersistedCount.size)
            val (finalCp, countAtFinalEmit) = checkpointsSeenWithPersistedCount.last()
            assertEquals(2, countAtFinalEmit)
            assertTrue(finalCp.completed)
            assertEquals(600_000L, finalCp.positionMs)

            collectorJob.cancel()
        }
}
