package com.amplayer.navidrome.core.playback

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.TrackGroup
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheSpan
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.cache.DefaultContentMetadata
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MediaSource
import com.amplayer.navidrome.core.database.DownloadStatus
import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.database.OfflineDownloadRecord
import com.amplayer.navidrome.core.database.OfflineDownloadStore
import com.amplayer.navidrome.core.database.PlaybackPersistenceRepository
import com.amplayer.navidrome.core.model.AuthMode
import com.amplayer.navidrome.core.model.AudioFormat
import com.amplayer.navidrome.core.model.LyricLine
import com.amplayer.navidrome.core.model.LyricsSource
import com.amplayer.navidrome.core.model.LyricsTrack
import com.amplayer.navidrome.core.model.PlaybackQueueItem
import com.amplayer.navidrome.core.model.PlaybackQueueSnapshot
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.QueueSection
import com.amplayer.navidrome.core.model.QueueSourceContext
import com.amplayer.navidrome.core.model.QueueSourceType
import com.amplayer.navidrome.core.model.ReplayGainMode
import com.amplayer.navidrome.core.model.RepeatMode
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerKind
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.playback.autoplay.AutoplayRadioController
import com.amplayer.navidrome.core.playback.download.DynamicLruCacheEvictor
import com.amplayer.navidrome.core.playback.download.OfflineDownloadManager
import com.amplayer.navidrome.core.playback.download.OfflineStorageDirs
import com.amplayer.navidrome.core.playback.download.StreamCacheController
import com.amplayer.navidrome.core.playback.dsp.AudioEffectSessionBroadcaster
import com.amplayer.navidrome.core.playback.dsp.AudioEffectsManager
import com.amplayer.navidrome.core.playback.dsp.ReplayGainAudioProcessor
import com.amplayer.navidrome.core.playback.lyrics.ExternalLyricsSnapshot
import com.amplayer.navidrome.core.playback.lyrics.ExternalLyricsSource
import com.amplayer.navidrome.core.playback.lyrics.NoOpExternalLyricsSource
import com.amplayer.navidrome.core.playback.lyrics.StatusBarLyricsBridge
import com.amplayer.navidrome.core.playback.media.MediaMetadataMapper
import com.amplayer.navidrome.core.playback.network.NetworkStreamPolicy
import com.amplayer.navidrome.core.playback.stream.AdaptiveMediaUrlExpiredException
import com.amplayer.navidrome.core.playback.stream.DrmCallbackStageException
import com.amplayer.navidrome.core.playback.stream.DrmNetworkStage
import com.amplayer.navidrome.core.playback.stream.DrmRequestPhase
import com.amplayer.navidrome.core.playback.stream.PlaybackStringResolver
import com.amplayer.navidrome.core.playback.stream.playbackFailureDetails
import com.amplayer.navidrome.core.playback.sync.InMemorySyncMutationRepository
import com.amplayer.navidrome.core.playback.sync.MapSourceRegistry
import com.amplayer.navidrome.core.playback.sync.OfflineSyncScheduler
import com.amplayer.navidrome.core.playback.sync.RecommendationListenResult
import com.amplayer.navidrome.core.playback.sync.RecommendationListenStore
import com.amplayer.navidrome.core.playback.sync.ScrobbleSubmissionSink
import com.amplayer.navidrome.core.playback.sync.ScrobbleTracker
import com.amplayer.navidrome.core.playback.sync.StarSyncManager
import com.amplayer.navidrome.core.playback.sync.StubMusicSource
import com.amplayer.navidrome.core.playback.timer.SleepTimerController
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.network.CoverArtUrlProvider
import com.amplayer.navidrome.core.network.CoverArtworkCache
import com.amplayer.navidrome.core.network.ServerDraft
import com.amplayer.navidrome.core.network.ServerRepository
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.lang.reflect.Proxy
import java.util.NavigableSet
import java.util.TreeSet
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@UnstableApi
class PlaybackEngineTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val serverA = serverConfig("srv-a")
    private val serverB = serverConfig("srv-b")

    @Test
    fun coldRestore_emptySnapshot_leavesUiAndPlayerEmpty() = runTest {
        val harness = createHarness(testScheduler, initialServer = serverA)
        try {
            harness.attachPlayer()
            testScheduler.advanceUntilIdle()

            assertTrue(harness.engine.uiState.value.queueSnapshot.items.isEmpty())
            assertTrue(harness.player.currentMediaIds.isEmpty())
            assertEquals(0, harness.player.setMediaItemsCalls)
            assertTrue(harness.persistenceErrors.isEmpty())
        } finally {
            harness.close()
        }
    }

    @Test
    fun coldRestore_validSnapshot_loadsUiAndAttachedPlayer() = runTest {
        val snapshotA = snapshot(serverA.id, listOf("a1", "a2"), currentIndex = 1, positionMs = 12_000L)
        val harness = createHarness(
            scheduler = testScheduler,
            initialServer = serverA,
            onLoad = { _, serverId -> if (serverId == serverA.id) snapshotA else null },
        )
        try {
            harness.attachPlayer()
            harness.engine.onUiConnectedChanged(true)
            testScheduler.advanceUntilIdle()

            assertEquals(listOf("a1", "a2"), harness.engine.uiState.value.queueSnapshot.items.map { it.song.id })
            assertEquals(1, harness.engine.uiState.value.queueSnapshot.currentIndex)
            assertEquals(12_000L, harness.engine.uiState.value.positionMs)
            assertEquals(listOf("srv-a-a1-0", "srv-a-a2-1"), harness.player.currentMediaIds)
            assertEquals(1, harness.player.lastStartIndex)
            assertEquals(12_000L, harness.player.lastStartPositionMs)
            assertFalse(harness.player.playWhenReady)
            assertEquals(1, harness.persistence.loadCalls(serverA.id))
        } finally {
            harness.close()
        }
    }

    @Test
    fun coldRestore_readError_reportsDiagnosticSkipsRestoreAndAllowsManualPlay() = runTest {
        val harness = createHarness(
            scheduler = testScheduler,
            initialServer = serverA,
            onLoad = { _, _ -> throw IOException("SQLite read error") },
        )
        try {
            harness.attachPlayer()
            testScheduler.advanceUntilIdle()

            assertEquals(1, harness.persistenceErrors.size)
            assertEquals("loadQueueSnapshot(srv-a)", harness.persistenceErrors.single().first)
            assertTrue(harness.persistenceErrors.single().second is IOException)
            assertTrue(harness.engine.uiState.value.queueSnapshot.items.isEmpty())
            assertTrue(harness.player.currentMediaIds.isEmpty())
            assertEquals(0, harness.player.setMediaItemsCalls)

            harness.engine.playSongs(listOf(song(serverA.id, "manual-1")))
            testScheduler.advanceUntilIdle()

            assertEquals(listOf("manual-1"), harness.engine.uiState.value.queueSnapshot.items.map { it.song.id })
            assertEquals(1, harness.player.currentMediaIds.size)
            assertTrue(harness.player.playWhenReady)
        } finally {
            harness.close()
        }
    }

    @Test
    fun coldRestore_cancellation_propagatesWithoutLoggingErrorOrApplyingSnapshot() = runTest {
        val loadEntered = CompletableDeferred<Unit>()
        val loadGate = CompletableDeferred<Unit>()
        val harness = createHarness(
            scheduler = testScheduler,
            initialServer = serverA,
            onLoad = { _, _ ->
                loadEntered.complete(Unit)
                loadGate.await()
                throw CancellationException("cancelled read")
            },
        )
        try {
            harness.attachPlayer()
            testScheduler.runCurrent()
            assertTrue(loadEntered.isCompleted)

            // Switching server cancels the active restore coroutine; releasing gate must not report an error.
            harness.servers.setActive(null)
            testScheduler.runCurrent()
            loadGate.complete(Unit)
            testScheduler.advanceUntilIdle()

            assertTrue("Cancellation must not be logged as a persistence error", harness.persistenceErrors.isEmpty())
            assertTrue(harness.engine.uiState.value.queueSnapshot.items.isEmpty())
            assertTrue(harness.player.currentMediaIds.isEmpty())
            assertEquals(0, harness.player.setMediaItemsCalls)
            assertEquals(0, harness.downloadStore.activeSubscriptions(serverA.id))
        } finally {
            harness.close()
        }
    }

    @Test
    fun serverSwitchAtoB_whileARestoreSuspended_staleASnapshotNeverReachesUiOrPlayer() = runTest {
        val loadAEntered = CompletableDeferred<Unit>()
        val loadAGate = CompletableDeferred<Unit>()
        val snapshotA = snapshot(serverA.id, listOf("a1", "a2"), currentIndex = 0, positionMs = 5_000L)
        val harness = createHarness(
            scheduler = testScheduler,
            initialServer = serverA,
            onLoad = { _, serverId ->
                if (serverId == serverA.id) {
                    loadAEntered.complete(Unit)
                    loadAGate.await()
                    snapshotA
                } else {
                    null
                }
            },
        )
        try {
            harness.attachPlayer()
            harness.engine.onUiConnectedChanged(true)
            testScheduler.runCurrent()
            assertTrue(loadAEntered.isCompleted)

            // Switch to server B whose persisted queue is empty, leaving memory queue empty.
            harness.servers.setActive(serverB)
            testScheduler.runCurrent()

            // Release A's delayed read; stale A snapshot must NEVER reach UI or ExoPlayer.
            loadAGate.complete(Unit)
            testScheduler.advanceUntilIdle()

            assertTrue(harness.engine.uiState.value.queueSnapshot.items.isEmpty())
            assertTrue(harness.player.currentMediaIds.isEmpty())
            assertTrue(harness.player.loadedHistory.isEmpty())
            assertEquals(0, harness.downloadStore.activeSubscriptions(serverA.id))
            assertEquals(1, harness.downloadStore.activeSubscriptions(serverB.id))
        } finally {
            harness.close()
        }
    }

    @Test
    fun serverSwitchAtoBtoA_whileFirstARestoreSuspended_staleFirstAResultNeverApplies() = runTest {
        val firstAEntered = CompletableDeferred<Unit>()
        val firstAGate = CompletableDeferred<Unit>()
        val staleA1 = snapshot(serverA.id, listOf("stale-a"), currentIndex = 0, positionMs = 1_000L)
        val freshA2 = snapshot(serverA.id, listOf("fresh-a"), currentIndex = 0, positionMs = 9_000L)
        val harness = createHarness(
            scheduler = testScheduler,
            initialServer = serverA,
            onLoad = { callIndex, serverId ->
                when {
                    serverId == serverA.id && callIndex == 1 -> {
                        firstAEntered.complete(Unit)
                        firstAGate.await()
                        staleA1
                    }
                    serverId == serverA.id -> freshA2
                    else -> null
                }
            },
        )
        try {
            harness.attachPlayer()
            testScheduler.runCurrent()
            assertTrue(firstAEntered.isCompleted)

            // Rapidly switch A -> B -> A while A's first restore read is still suspended.
            harness.servers.setActive(serverB)
            testScheduler.runCurrent()
            harness.servers.setActive(serverA)
            testScheduler.runCurrent()

            firstAGate.complete(Unit)
            testScheduler.advanceUntilIdle()

            assertEquals(listOf("fresh-a"), harness.engine.uiState.value.queueSnapshot.items.map { it.song.id })
            assertEquals(listOf("srv-a-fresh-a-0"), harness.player.currentMediaIds)
            assertTrue(
                "Stale first-generation A snapshot must never touch ExoPlayer",
                harness.player.loadedHistory.flatten().none { it.contains("stale-a") },
            )
            assertEquals(1, harness.downloadStore.activeSubscriptions(serverA.id))
            assertEquals(0, harness.downloadStore.activeSubscriptions(serverB.id))
        } finally {
            harness.close()
        }
    }

    @Test
    fun manualPlayAndClear_whileRestoreSuspended_protectsManualQueueAndClearedQueue() = runTest {
        val loadEntered = CompletableDeferred<Unit>()
        val loadGate = CompletableDeferred<Unit>()
        val persistedA = snapshot(serverA.id, listOf("old-1", "old-2"), currentIndex = 0, positionMs = 3_000L)
        val harness = createHarness(
            scheduler = testScheduler,
            initialServer = serverA,
            onLoad = { _, _ ->
                loadEntered.complete(Unit)
                loadGate.await()
                persistedA
            },
        )
        try {
            harness.attachPlayer()
            testScheduler.runCurrent()
            assertTrue(loadEntered.isCompleted)

            val manualSong = song(serverA.id, "manual-now")
            harness.engine.playSongs(listOf(manualSong))
            testScheduler.runCurrent()

            assertEquals(listOf("manual-now"), harness.engine.uiState.value.queueSnapshot.items.map { it.song.id })

            // Even if user clears the queue (returning items to empty) before the old read returns,
            // the stale persisted snapshot must NOT resurrect the old queue.
            harness.engine.stopAndClearQueue()
            testScheduler.runCurrent()
            assertTrue(harness.engine.uiState.value.queueSnapshot.items.isEmpty())

            loadGate.complete(Unit)
            testScheduler.advanceUntilIdle()

            assertTrue(harness.engine.uiState.value.queueSnapshot.items.isEmpty())
            assertTrue(harness.player.currentMediaIds.isEmpty())
            assertTrue(
                "Persisted snapshot must never reach ExoPlayer after manual queue mutation",
                harness.player.loadedHistory.flatten().none { it.contains("old-1") },
            )
        } finally {
            harness.close()
        }
    }

    @Test
    fun serverSwitchAndSignOut_withNullCurrentSongAndNonEmptyQueue_stopsAndClearsStaleQueue() = runTest {
        val staleUnstartedA = snapshot(
            serverId = serverA.id,
            songIds = listOf("stale-1", "stale-2"),
            currentIndex = -1,
            positionMs = 0L,
        )
        val harness = createHarness(
            scheduler = testScheduler,
            initialServer = serverA,
            onLoad = { _, serverId -> if (serverId == serverA.id) staleUnstartedA else null },
        )
        try {
            harness.attachPlayer()
            testScheduler.advanceUntilIdle()

            assertNull(harness.engine.uiState.value.currentSong)
            assertEquals(
                listOf("stale-1", "stale-2"),
                harness.engine.uiState.value.queueSnapshot.items.map { it.song.id },
            )

            // Sign out (serverA -> null) while currentItem == null must still stop and clear stale queue.
            harness.servers.setActive(null)
            testScheduler.advanceUntilIdle()
            assertTrue(harness.engine.uiState.value.queueSnapshot.items.isEmpty())
            assertTrue(harness.player.currentMediaIds.isEmpty())

            // Re-activate serverA so stale unstarted queue restores, then switch serverA -> serverB.
            harness.servers.setActive(serverA)
            testScheduler.advanceUntilIdle()
            assertNull(harness.engine.uiState.value.currentSong)
            assertEquals(2, harness.engine.uiState.value.queueSnapshot.items.size)

            harness.servers.setActive(serverB)
            testScheduler.advanceUntilIdle()
            assertTrue(harness.engine.uiState.value.queueSnapshot.items.isEmpty())
            assertTrue(harness.player.currentMediaIds.isEmpty())
        } finally {
            harness.close()
        }
    }

    @Test
    fun manualPlayBeforePlayerAttach_whileRestoreSuspended_winsOverDelayedRestore() = runTest {
        val loadEntered = CompletableDeferred<Unit>()
        val loadGate = CompletableDeferred<Unit>()
        val persistedA = snapshot(serverA.id, listOf("old-before-attach"), currentIndex = 0, positionMs = 2_000L)
        val harness = createHarness(
            scheduler = testScheduler,
            initialServer = serverA,
            onLoad = { _, _ ->
                loadEntered.complete(Unit)
                loadGate.await()
                persistedA
            },
        )
        try {
            // Player is NOT attached yet; activeServer triggers cold restore and suspends.
            testScheduler.runCurrent()
            assertTrue(loadEntered.isCompleted)

            // User taps a song before PlaybackService attaches -> queued into pendingServiceActions.
            harness.engine.playSongs(listOf(song(serverA.id, "queued-before-attach")))
            testScheduler.runCurrent()

            // Release delayed cold restore before player attaches: must NOT apply.
            loadGate.complete(Unit)
            testScheduler.advanceUntilIdle()
            assertTrue(harness.engine.uiState.value.queueSnapshot.items.isEmpty())

            // Attach player: pending manual playSongs runs and loads the user's song.
            harness.attachPlayer()
            testScheduler.advanceUntilIdle()

            assertEquals(
                listOf("queued-before-attach"),
                harness.engine.uiState.value.queueSnapshot.items.map { it.song.id },
            )
            assertEquals(1, harness.player.currentMediaIds.size)
            assertTrue(
                harness.player.loadedHistory.flatten().none { it.contains("old-before-attach") },
            )
        } finally {
            harness.close()
        }
    }

    @Test
    fun expiredGuardedActionsBeforeAttach_doNotSuppressLoadingTheRestoredQueue() = runTest {
        val restored = snapshot(serverA.id, listOf("restored"), currentIndex = 0, positionMs = 2_000L)
        val h = createHarness(testScheduler, serverA, onLoad = { _, _ -> restored })
        try {
            testScheduler.runCurrent()
            assertEquals("restored", h.engine.uiState.value.currentSong?.id)
            var current = true
            h.engine.playSongs(listOf(song(serverA.id, "expired-replacement")), isCurrent = { current })
            h.engine.playNext(listOf(song(serverA.id, "expired-insertion")), isCurrent = { current })
            testScheduler.runCurrent()
            current = false

            h.attachPlayer()
            testScheduler.runCurrent()

            assertEquals(restored.items.map { it.queueItemId }, h.player.currentMediaIds)
            assertEquals(2_000L, h.player.lastStartPositionMs)
            assertEquals(listOf("restored"), h.engine.uiState.value.queueSnapshot.items.map { it.song.id })
            assertFalse(h.player.playWhenReady)
        } finally {
            h.close()
        }
    }

    @Test
    fun expiredGuardedActionBeforeAttach_restartsColdRestoreIfQueueIsEmpty() = runTest {
        val firstLoad = CompletableDeferred<Unit>()
        val restored = snapshot(serverA.id, listOf("cold-restore"), currentIndex = 0, positionMs = 2_000L)
        val h = createHarness(testScheduler, serverA, onLoad = { call, _ ->
            if (call == 1) firstLoad.await()
            restored
        })
        try {
            testScheduler.runCurrent()
            assertEquals(1, h.persistence.loadCalls(serverA.id))
            var current = true
            h.engine.playSongs(listOf(song(serverA.id, "expired")), isCurrent = { current })
            testScheduler.runCurrent()
            current = false
            firstLoad.complete(Unit) // Allow the cancelled read to leave the serial persistence lane.
            testScheduler.runCurrent()
            assertTrue(h.engine.uiState.value.queueSnapshot.items.isEmpty())

            h.attachPlayer()
            testScheduler.runCurrent()

            assertEquals(2, h.persistence.loadCalls(serverA.id))
            assertEquals(restored.items.map { it.queueItemId }, h.player.currentMediaIds)
            assertFalse(h.player.playWhenReady)
        } finally {
            h.close()
        }
    }

    @Test
    fun recommendationResultsKeepOutgoingRoundTokenAcrossDelayedIoAndServerSwitch() = runTest {
        val tokenA = CompletableDeferred<String?>()
        val store = FakeRecommendationStore { if (it == serverA.id) tokenA.await() else "token-b" }
        val h = createHarness(testScheduler, serverA, emitPlaybackEvents = true, recommendationStore = store)
        try {
            h.attachPlayer()
            h.engine.playSongs(listOf(song(serverA.id, "same-id"), song(serverA.id, "next")))
            testScheduler.runCurrent()
            testScheduler.advanceTimeBy(1_250L)
            h.player.setPosition(1_250L)
            h.engine.skipToNext()
            testScheduler.runCurrent()
            assertEquals("next", h.engine.uiState.value.currentSong?.id)

            h.servers.setActive(serverB)
            testScheduler.runCurrent()
            h.engine.playSongs(listOf(song(serverB.id, "same-id").copy(durationMs = 3_000L)))
            testScheduler.runCurrent()
            testScheduler.advanceTimeBy(1_500L)
            h.player.setPosition(1_500L)
            h.engine.pause()
            testScheduler.runCurrent()

            tokenA.complete("token-a")
            testScheduler.runCurrent()
            assertEquals(listOf("token-a", "token-b"), store.writes.map { it.first })
            val results = store.writes.map { it.second }
            assertEquals(listOf(serverA.id, serverB.id), results.map { it.serverId })
            assertEquals(listOf("same-id", "same-id"), results.map { it.songId })
            assertEquals(listOf(1_250L, 1_500L), results.map { it.heardMs })
            assertEquals(listOf(true, false), results.map { it.earlySkip })
        } finally {
            h.close()
        }
    }

    @Test
    fun serviceReattachKeepsTheRoundButDoesNotCreditTheGap() = runTest {
        val store = FakeRecommendationStore { "token-a" }
        val h = createHarness(testScheduler, serverA, emitPlaybackEvents = true, recommendationStore = store)
        try {
            h.attachPlayer()
            h.engine.playSongs(listOf(song(serverA.id, "current").copy(durationMs = 10_000L)))
            testScheduler.runCurrent()
            testScheduler.advanceTimeBy(2_000L)
            h.player.setPosition(2_000L)
            h.engine.detachServicePlayer()
            testScheduler.runCurrent()
            testScheduler.advanceTimeBy(10_000L)
            h.attachPlayer()
            h.engine.play()
            testScheduler.runCurrent()
            assertTrue(store.writes.isEmpty())
            assertEquals(2_000L, h.player.lastStartPositionMs)

            testScheduler.advanceTimeBy(3_000L)
            h.player.setPosition(5_000L)
            h.engine.pause()
            testScheduler.runCurrent()
            assertEquals(5_000L, store.writes.single().second.heardMs)
            assertFalse(store.writes.single().second.earlySkip)
        } finally {
            h.close()
        }
    }

    @Test
    fun seekBackFromEndedKeepsTheRoundButReplayStartsAnother() = runTest {
        val store = FakeRecommendationStore { "token-a" }
        val h = createHarness(testScheduler, serverA, emitPlaybackEvents = true, recommendationStore = store)
        fun advancePlaying(fromMs: Long, steps: Int) {
            repeat(steps) { step ->
                testScheduler.advanceTimeBy(250L)
                h.player.setPosition(fromMs + (step + 1) * 250L)
                testScheduler.runCurrent()
            }
        }
        try {
            h.attachPlayer()
            h.engine.playSongs(listOf(song(serverA.id, "current").copy(durationMs = 5_000L)))
            testScheduler.runCurrent()
            advancePlaying(fromMs = 0L, steps = 20)
            h.player.endPlayback()
            testScheduler.runCurrent()
            val originalEvent = store.writes.single().second.eventId

            h.engine.seekTo(1_000L)
            // The fake emits individual callbacks, not batched onEvents. Queue reconciliation
            // resamples the same item without selecting a new one.
            h.engine.playLater(listOf(song(serverA.id, "later")))
            testScheduler.runCurrent()
            advancePlaying(fromMs = 1_000L, steps = 16)
            h.player.endPlayback()
            testScheduler.runCurrent()
            assertEquals(originalEvent, store.writes.single().second.eventId)

            h.engine.play() // Explicit restart from ENDED.
            testScheduler.runCurrent()
            assertEquals(0L, h.player.lastStartPositionMs)
            advancePlaying(fromMs = 0L, steps = 10)
            h.engine.pause()
            testScheduler.runCurrent()
            assertEquals(2, store.writes.map { it.second.eventId }.distinct().size)
            assertTrue(store.writes.none { it.second.earlySkip })
        } finally {
            h.close()
        }
    }

    @Test
    fun explicitNextThatFailsToSwitchDoesNotRecordEarlySkip() = runTest {
        val store = FakeRecommendationStore { "token-a" }
        val h = createHarness(testScheduler, serverA, emitPlaybackEvents = true, recommendationStore = store)
        try {
            h.attachPlayer()
            h.engine.playSongs(listOf(song(serverA.id, "first"), song(serverA.id, "second")))
            testScheduler.runCurrent()
            val outgoingId = h.player.proxy.currentMediaItem?.mediaId
            testScheduler.advanceTimeBy(2_000L)
            h.player.setPosition(2_000L)
            h.player.ignoreSeeks = true
            h.engine.skipToNext()
            testScheduler.runCurrent()

            assertEquals(outgoingId, h.player.proxy.currentMediaItem?.mediaId)
            assertTrue(store.writes.isEmpty())
        } finally {
            h.close()
        }
    }

    @Test
    fun recommendationTrackerEmitsCompletedReplayAndMidAbandonViaPlaybackEngine() = runTest {
        val store = FakeRecommendationStore { "token-a" }
        val h = createHarness(testScheduler, serverA, emitPlaybackEvents = true, recommendationStore = store)
        fun advancePlaying(fromMs: Long, durationMs: Long) {
            val steps = (durationMs / 250L).toInt()
            repeat(steps) { step ->
                h.player.setPosition(fromMs + (step + 1) * 250L)
                testScheduler.advanceTimeBy(250L)
                testScheduler.runCurrent()
            }
        }
        try {
            h.attachPlayer()
            val track1 = song(serverA.id, "track-1").copy(durationMs = 100_000L)
            val track2 = song(serverA.id, "track-2").copy(durationMs = 100_000L)
            h.engine.playSongs(listOf(track1, track2))
            testScheduler.runCurrent()

            // Play to 30s -> QUALIFIED, then 85s -> COMPLETED (same eventId), then repeat transition -> REPLAY
            advancePlaying(fromMs = 0L, durationMs = 30_000L)
            advancePlaying(fromMs = 30_000L, durationMs = 55_000L)
            advancePlaying(fromMs = 85_000L, durationMs = 15_000L)
            h.player.repeatCurrentItem(fromPositionMs = 100_000L)
            testScheduler.runCurrent()

            val firstRoundWrites = store.writes.map { it.second }
            assertEquals(
                listOf(
                    RecommendationListenResult.OUTCOME_QUALIFIED,
                    RecommendationListenResult.OUTCOME_COMPLETED,
                    RecommendationListenResult.OUTCOME_REPLAY,
                ),
                firstRoundWrites.map { it.outcome },
            )
            assertEquals(1, firstRoundWrites.map { it.eventId }.distinct().size)

            // Skip after 20s on track-2 (15s <= 20s < 50s) -> MID_ABANDON
            h.engine.playSongs(listOf(track2, track1))
            testScheduler.runCurrent()
            val beforeSkip = store.writes.size
            advancePlaying(fromMs = 0L, durationMs = 20_000L)
            h.engine.skipToNext()
            testScheduler.runCurrent()
            val midAbandon = store.writes.drop(beforeSkip).single().second
            assertEquals("track-2", midAbandon.songId)
            assertEquals(RecommendationListenResult.OUTCOME_MID_ABANDON, midAbandon.outcome)
            assertFalse(midAbandon.earlySkip)
        } finally {
            h.close()
        }
    }

    @Test
    fun playSingleSongOnly_clearsQueueEnqueuesSingleSongAndDisablesAutoplay() = runTest {
        val harness = createHarness(testScheduler, initialServer = serverA)
        try {
            harness.attachPlayer()
            testScheduler.advanceUntilIdle()

            // Seed a multi-song queue with Autoplay enabled
            harness.engine.playSongs(
                songs = listOf(
                    song(serverA.id, "s1"),
                    song(serverA.id, "s2"),
                    song(serverA.id, "s3"),
                ),
                startIndex = 0,
            )
            harness.engine.toggleAutoplay()
            testScheduler.advanceUntilIdle()

            assertEquals(3, harness.engine.uiState.value.queueSnapshot.items.size)
            assertTrue(harness.engine.uiState.value.isAutoplayEnabled)

            // Play a single song only -> clears entire queue, keeps only that song, disables Autoplay
            val targetSong = song(serverA.id, "solo-track")
            harness.engine.playSingleSongOnly(targetSong)
            testScheduler.advanceUntilIdle()

            val state = harness.engine.uiState.value
            assertEquals(listOf("solo-track"), state.queueSnapshot.items.map { it.song.id })
            assertEquals(0, state.queueSnapshot.currentIndex)
            assertFalse(state.isAutoplayEnabled)
            assertFalse(state.queueSnapshot.isAutoplayEnabled)
            assertFalse(state.isShuffleEnabled)
            assertEquals(1, harness.player.currentMediaIds.size)
            assertTrue(harness.player.playWhenReady)
        } finally {
            harness.close()
        }
    }

    @Test
    fun transitionAndQueueEditsKeepTheMatchingEntryAndItsMediaItem() = runTest {
        val harness = createHarness(testScheduler, serverA)
        try {
            harness.attachPlayer()
            val duplicate = song(serverA.id, "duplicate")
            harness.engine.playSongs(listOf(duplicate, duplicate, song(serverA.id, "tail")))
            testScheduler.advanceUntilIdle()
            val original = harness.player.mediaItems

            // Simulate a controller moving the duplicate in the player before selecting it.
            harness.player.proxy.moveMediaItem(1, 0)
            harness.player.transitionTo(0)
            val selected = harness.engine.uiState.value.queueSnapshot
            assertEquals(original[1].mediaId, selected.currentItem?.queueItemId)
            assertEquals(original.map { it.mediaId }, harness.player.currentMediaIds)
            harness.engine.removeQueueItem(original[0].mediaId)
            harness.engine.playNext(listOf(song(serverA.id, "priority")))
            testScheduler.advanceUntilIdle()
            assertTrue(harness.player.mediaItems.first() === original[1])
            assertTrue(harness.player.mediaItems.last() === original[2])
            assertEquals(1, harness.player.setMediaItemsCalls)
        } finally {
            harness.close()
        }
    }

    @Test
    fun autoplayAddsOnlyNewTailItemsAfterQueueEditAndIgnoresCancelledRequest() = runTest {
        var result: Continuation<ImmutableList<Song>>? = null
        val harness = createHarness(testScheduler, serverA, similarSongs = { suspendCoroutine { result = it } })
        try {
            harness.attachPlayer()
            harness.engine.playSongs(listOf(song(serverA.id, "seed"), song(serverA.id, "already-queued")))
            harness.engine.toggleAutoplay()
            testScheduler.advanceUntilIdle()
            val queuedByUser = song(serverA.id, "queued-while-waiting")
            harness.engine.playLater(listOf(queuedByUser))
            testScheduler.advanceUntilIdle()
            val prefix = harness.player.mediaItems
            val queuedIds = harness.engine.uiState.value.queueSnapshot.items.map { it.song.id }
            result!!.resume(persistentListOf(queuedByUser, song(serverA.id, "radio")))
            testScheduler.advanceUntilIdle()
            assertEquals(queuedIds + "radio", harness.engine.uiState.value.queueSnapshot.items.map { it.song.id })
            assertTrue(prefix.indices.all { harness.player.mediaItems[it] === prefix[it] })

            harness.engine.playSongs(listOf(song(serverA.id, "new-seed")))
            testScheduler.advanceUntilIdle()
            val late = requireNotNull(result)
            harness.engine.toggleAutoplay()
            testScheduler.advanceUntilIdle()
            late.resume(persistentListOf(song(serverA.id, "late-radio")))
            testScheduler.advanceUntilIdle()
            assertEquals(listOf("new-seed"), harness.engine.uiState.value.queueSnapshot.items.map { it.song.id })
            assertEquals(1, harness.player.mediaItems.size)
        } finally {
            harness.close()
        }
    }

    @Test
    fun errorForNonCurrentPeriodIsDiagnosticOnlyAndMessagesAreRedacted() = runTest {
        val harness = createHarness(testScheduler, serverA)
        try {
            harness.attachPlayer()
            harness.engine.playSongs(listOf(song(serverA.id, "playing"), song(serverA.id, "preloading")))
            testScheduler.advanceUntilIdle()
            val cause = IOException("url=https://private.test/?token=secret")
            harness.player.reportError(rendererPlaybackError(periodUid = 1, cause = cause))
            assertEquals("playing", harness.engine.uiState.value.currentSong?.id)
            assertNull(harness.engine.uiState.value.errorMessage)
            assertTrue(harness.playbackFailures.single().startsWith("non-current playback"))
            harness.player.reportError(rendererPlaybackError(periodUid = 0, cause = cause))
            assertEquals("ERROR_CODE_DECODING_FAILED", harness.engine.uiState.value.errorMessage)
            assertTrue(harness.playbackFailures.all { "IOException" in it && "secret" !in it })
        } finally {
            harness.close()
        }
    }

    @Test
    fun screenOffPersistsWithoutUiTicksAndExternalPauseCanResume() = runTest {
        val h = createHarness(testScheduler, serverA, emitPlaybackEvents = true)
        var interactive = false
        try {
            h.attachPlayer(isScreenInteractive = { interactive })
            h.engine.onUiConnectedChanged(true)
            testScheduler.runCurrent()
            h.engine.playSongs(listOf(song(serverA.id, "playing")))
            testScheduler.runCurrent()
            assertTrue(h.engine.uiState.value.isPlaying)

            h.player.setPosition(4_999L)
            testScheduler.advanceTimeBy(4_999L)
            testScheduler.runCurrent()
            assertEquals(0L, h.engine.uiState.value.positionMs)
            assertTrue(h.persistence.positions.isEmpty())
            h.player.setPosition(5_000L)
            testScheduler.advanceTimeBy(1L)
            testScheduler.runCurrent()
            assertEquals(listOf(5_000L), h.persistence.positions)
            assertEquals(0L, h.engine.uiState.value.positionMs)

            h.player.setPosition(5_150L)
            h.player.proxy.pause() // MediaSession pauses the same primary player.
            testScheduler.runCurrent()
            assertEquals(5_150L, h.persistence.positions.last())
            assertFalse(h.engine.uiState.value.isPlaying)
            val pausedReads = h.player.positionReads
            testScheduler.advanceTimeBy(10_000L)
            testScheduler.runCurrent()
            assertEquals(pausedReads, h.player.positionReads)
            assertEquals(Player.STATE_READY, h.player.playbackState)
            assertEquals(1, h.player.currentMediaIds.size)

            h.player.proxy.play()
            testScheduler.runCurrent()
            interactive = true
            h.engine.onScreenInteractiveChanged()
            h.player.setPosition(5_400L)
            testScheduler.runCurrent()
            assertTrue(h.engine.uiState.value.isPlaying)
            assertEquals(5_400L, h.engine.uiState.value.positionMs)
            h.engine.detachServicePlayer()
            testScheduler.runCurrent()
            assertFalse(h.engine.uiState.value.isPlaying)
            assertEquals(5_400L, h.persistence.positions.last())
            val detachedReads = h.player.positionReads
            testScheduler.advanceTimeBy(10_000L)
            testScheduler.runCurrent()
            assertEquals(detachedReads, h.player.positionReads)
        } finally {
            h.close()
        }
    }

    @Test
    fun screenOffStillSchedulesCrossfadeAndStopErrorAndDetachReleaseSecondary() = runTest {
        val h = createHarness(
            testScheduler, serverA, emitPlaybackEvents = true,
            initialSettings = PlaybackSettings(crossfadeDurationSec = 4),
        )
        val secondaries = mutableListOf<RecordingExoPlayer>()
        var providerReleases = 0
        try {
            h.player.periodDurationMs = 10_000L
            h.attachPlayer(
                createSecondary = { RecordingExoPlayer().also(secondaries::add) },
                onSecondaryPlayerReleased = { providerReleases++ },
            )
            testScheduler.runCurrent()
            h.engine.playSongs(listOf(song(serverA.id, "first"), song(serverA.id, "second")))
            testScheduler.runCurrent()
            h.player.setPosition(5_000L)
            testScheduler.advanceTimeBy(5_000L)
            testScheduler.runCurrent()
            h.player.setPosition(6_000L)
            testScheduler.advanceTimeBy(999L)
            testScheduler.runCurrent()
            assertTrue(secondaries.isEmpty())
            testScheduler.advanceTimeBy(1L)
            testScheduler.runCurrent()
            assertEquals(1, secondaries.size)

            h.player.proxy.stop()
            testScheduler.runCurrent()
            assertEquals(1, secondaries[0].releaseCount)
            assertEquals(1, providerReleases)
            val stoppedReads = h.player.positionReads
            testScheduler.advanceTimeBy(5_000L)
            testScheduler.runCurrent()
            assertEquals(stoppedReads, h.player.positionReads)
            assertEquals(2, h.player.currentMediaIds.size)

            h.player.proxy.prepare()
            h.player.proxy.play()
            testScheduler.runCurrent()
            assertEquals(2, secondaries.size)
            h.player.reportError(rendererPlaybackError(periodUid = 0, cause = IOException("stream failed")))
            testScheduler.runCurrent()
            assertEquals(1, secondaries[1].releaseCount)
            assertEquals(2, providerReleases)
            val errorReads = h.player.positionReads
            testScheduler.advanceTimeBy(5_000L)
            testScheduler.runCurrent()
            assertEquals(errorReads, h.player.positionReads)

            h.player.proxy.stop()
            h.player.proxy.prepare()
            testScheduler.runCurrent()
            assertEquals(3, secondaries.size)
            h.engine.detachServicePlayer()
            testScheduler.runCurrent()
            assertEquals(listOf(1, 1, 1), secondaries.map { it.releaseCount })
            assertEquals(3, providerReleases)
        } finally {
            h.close()
        }
    }

    @Test
    fun crossfadeCompletionPromotesSecondaryWithoutSeekOrReleaseAndSupportsBackToBackAndSleepTimer() = runTest {
        val h = createHarness(
            testScheduler,
            serverA,
            emitPlaybackEvents = true,
            initialSettings = PlaybackSettings(crossfadeDurationSec = 4),
        )
        val secondaries = mutableListOf<RecordingExoPlayer>()
        val promotions = mutableListOf<Pair<ExoPlayer, ExoPlayer>>()
        try {
            h.player.periodDurationMs = 10_000L
            h.attachPlayer(
                createSecondary = {
                    RecordingExoPlayer(emitPlaybackEvents = true).apply {
                        periodDurationMs = 10_000L
                    }.also(secondaries::add)
                },
                onPrimaryPlayerPromoted = { oldPrimary, newPrimary ->
                    promotions += oldPrimary.player to newPrimary.player
                    oldPrimary.player.release()
                },
            )
            testScheduler.runCurrent()

            val t1 = song(serverA.id, "t1")
            val t2 = song(serverA.id, "t2")
            val t3 = song(serverA.id, "t3")
            h.engine.onUiConnectedChanged(true)
            h.engine.playSongs(listOf(t1, t2, t3))
            testScheduler.runCurrent()
            assertEquals("t1", h.engine.uiState.value.currentSong?.id)

            // Crossfade 1: t1 -> t2
            h.player.setPosition(6_000L)
            testScheduler.advanceTimeBy(250L)
            testScheduler.runCurrent()
            assertEquals(1, secondaries.size)
            val sec1 = secondaries[0]
            assertEquals(1, sec1.prepareCalls)
            assertTrue("Secondary must have zero seeks during crossfade", sec1.seekHistory.isEmpty())

            // Advance outgoing t1 to crossfade completion while sec1 plays smoothly at 3_880ms
            sec1.setPosition(3_880L)
            h.player.setPosition(9_900L)
            testScheduler.advanceTimeBy(40L)
            testScheduler.runCurrent()

            assertEquals(1, promotions.size)
            assertEquals("t2", h.engine.uiState.value.currentSong?.id)
            assertEquals(1, h.player.releaseCount)
            assertEquals("Promoted secondary must NEVER be released", 0, sec1.releaseCount)
            assertEquals("Promoted secondary must NEVER be re-prepared", 1, sec1.prepareCalls)
            assertTrue("Promoted secondary must NEVER be seeked on handoff", sec1.seekHistory.isEmpty())
            assertEquals(3, sec1.currentMediaIds.size)
            assertEquals(1, sec1.lastStartIndex)
            assertEquals(h.engine.uiState.value.queueSnapshot.items.map { it.queueItemId }, sec1.currentMediaIds)

            // Crossfade 2 (back-to-back): t2 (now primary = sec1) -> t3 (sec2)
            sec1.setPosition(6_000L)
            testScheduler.advanceTimeBy(250L)
            testScheduler.runCurrent()
            assertEquals(2, secondaries.size)
            val sec2 = secondaries[1]
            sec2.setPosition(3_880L)
            sec1.setPosition(9_900L)
            testScheduler.advanceTimeBy(40L)
            testScheduler.runCurrent()

            assertEquals(2, promotions.size)
            assertEquals("t3", h.engine.uiState.value.currentSong?.id)
            assertEquals(1, sec1.releaseCount)
            assertEquals(0, sec2.releaseCount)
            assertEquals(1, sec2.prepareCalls)
            assertTrue(sec2.seekHistory.isEmpty())
            assertEquals(3, sec2.currentMediaIds.size)
            assertEquals(2, sec2.lastStartIndex)

            // Sleep timer must still pause the promoted player (not the stale initial player)
            h.engine.startSleepTimer(1)
            testScheduler.advanceTimeBy(61_000L)
            testScheduler.runCurrent()
            assertFalse("Sleep timer must pause the promoted player", sec2.proxy.isPlaying)
        } finally {
            h.close()
        }
    }

    private fun rendererPlaybackError(
        periodUid: Any,
        cause: Throwable,
        errorCode: Int = PlaybackException.ERROR_CODE_DECODING_FAILED,
        type: Int = ExoPlaybackException.TYPE_RENDERER,
        rendererName: String = "renderer",
        format: Format? = null,
    ): PlaybackException {
        // The public factory calls Android TextUtils and SystemClock on this JVM.
        val constructor = ExoPlaybackException::class.java.declaredConstructors.single { it.parameterCount == 11 }
        constructor.isAccessible = true
        return constructor.newInstance(
            "renderer failure", cause, errorCode,
            type, rendererName, 0, format, C.FORMAT_HANDLED,
            MediaSource.MediaPeriodId(periodUid), 0L, false,
        ) as PlaybackException
    }

    private fun createHarness(
        scheduler: TestCoroutineScheduler,
        initialServer: ServerConfig?,
        similarSongs: suspend () -> ImmutableList<Song> = { persistentListOf() },
        emitPlaybackEvents: Boolean = false,
        initialSettings: PlaybackSettings = PlaybackSettings(),
        onLoad: suspend (callIndex: Int, serverId: ServerId) -> PlaybackQueueSnapshot? = { _, _ -> null },
        externalLyricsSource: ExternalLyricsSource = NoOpExternalLyricsSource,
        songMetadataBuilder: ((
            song: Song,
            artworkBytes: ByteArray?,
            artworkUri: String?,
            lyricInfoJson: String?,
            lyricInfoRevision: Int?,
            artistOverride: String?,
        ) -> MediaMetadata)? = null,
        artworkFetcher: (suspend (Song) -> Pair<ByteArray?, String?>)? = null,
        isOplusNativeLyricsPlatform: Boolean = false,
        recommendationStore: RecommendationListenStore? = null,
        onPluginQualityCeilingChanged: ((serverId: ServerId?, songId: String?) -> Unit)? = null,
        qualityAwareMediaItemFactory: ((PlaybackQueueItem, TranscodeProfile, Int?, AudioQualityTier?) -> MediaItem)? = null,
        resolveString: PlaybackStringResolver? = null,
        onPluginRetryCurrentTrack: ((ServerId, String) -> Unit)? = null,
        onPluginCompatibleFallback: ((ServerId, String, List<String>, AudioQualityTier?) -> Unit)? = null,
        onNetworkSwitched: (() -> Unit)? = null,
        networkPolicy: FakeNetworkStreamPolicy = FakeNetworkStreamPolicy(),
        onUpdatePlaybackSpeed: (suspend (Float) -> Unit)? = null,
        pluginSandboxKeepAlive: com.amplayer.navidrome.core.source.PluginSandboxKeepAlive? = null,
    ): TestHarness {
        val dispatcher = StandardTestDispatcher(scheduler)
        val managerScope = CoroutineScope(SupervisorJob() + dispatcher)
        val scrobbleScope = CoroutineScope(SupervisorJob() + dispatcher)
        val dirs = OfflineStorageDirs(
            offlineDownloadsDir = tempFolder.newFolder("engine_dl_${System.nanoTime()}"),
            streamCacheDir = tempFolder.newFolder("engine_cache_${System.nanoTime()}"),
        )
        val settingsRepo = FakePlaybackSettingsRepository(initialSettings, onUpdatePlaybackSpeed)
        val persistence = FakePersistenceRepository(onLoad = onLoad)
        val servers = FakeServerRepository(initialServer)
        val downloadStore = TrackingOfflineDownloadStore()
        val streamCacheController = StreamCacheController(EmptyCache(), DynamicLruCacheEvictor(1024 * 1024), dirs)
        val coverArtUrlProvider = object : CoverArtUrlProvider {
            override suspend fun buildCoverArtUrl(serverId: ServerId, coverArtId: String, sizePx: Int?): String? = null
            override suspend fun buildStreamUrl(
                serverId: ServerId,
                songId: String,
                transcodeProfile: TranscodeProfile,
                timeOffsetSec: Int?,
                estimateContentLength: Boolean,
            ): String? = null
            override suspend fun buildDownloadUrl(serverId: ServerId, songId: String): String? = null
        }
        val okHttp = OkHttpClient()
        val offlineDownloadManager = OfflineDownloadManager(
            downloadStore = downloadStore,
            coverArtUrlProvider = coverArtUrlProvider,
            streamingOkHttpClient = okHttp,
            streamCacheController = streamCacheController,
            storageDirs = dirs,
            settingsRepository = settingsRepo,
            networkStreamPolicy = networkPolicy,
            scope = managerScope,
        )
        val sourceRegistry = MapSourceRegistry(
            dynamicFactory = { sid ->
                if (sid.isLocalFolderId) null else object : StubMusicSource(serverId = sid) {
                    override suspend fun getSimilarSongs(song: Song, count: Int): Result<ImmutableList<Song>> =
                        Result.success(similarSongs())
                }
            },
        )
        val noOpLibrary = Proxy.newProxyInstance(
            LibraryRepository::class.java.classLoader,
            arrayOf(LibraryRepository::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "equals" -> false
                "hashCode" -> 0
                "toString" -> "NoOpLibraryRepositoryProxy"
                else -> Unit
            }
        } as LibraryRepository
        val errors = mutableListOf<Pair<String, Throwable>>()
        val playbackFailures = mutableListOf<String>()
        val metadataMapper = MediaMetadataMapper(
            okHttpClient = okHttp,
            coverArtUrlProvider = coverArtUrlProvider,
            coverArtworkCache = CoverArtworkCache.inMemory(),
            context = null,
        )
        val engine = PlaybackEngine(
            settingsRepository = settingsRepo,
            networkStreamPolicy = networkPolicy,
            autoplayRadioController = AutoplayRadioController(sourceRegistry),
            mediaMetadataMapper = metadataMapper,
            persistenceRepository = persistence,
            serverRepository = servers,
            sleepTimerController = SleepTimerController(
                scope = managerScope,
                clockMs = { scheduler.currentTime },
            ),
            audioEffectsManager = AudioEffectsManager(
                sessionBroadcaster = object : AudioEffectSessionBroadcaster {
                    override fun openSession(audioSessionId: Int) = Unit
                    override fun closeSession(audioSessionId: Int) = Unit
                },
            ),
            statusBarLyricsBridge = StatusBarLyricsBridge(initialSinks = emptyList()),
            scrobbleTracker = ScrobbleTracker(
                sourceRegistry = sourceRegistry,
                submissionSink = ScrobbleSubmissionSink { _, _, _ -> },
                scope = scrobbleScope,
            ),
            starSyncManager = StarSyncManager(
                persistenceRepository = persistence,
                syncMutationRepository = InMemorySyncMutationRepository(),
                libraryRepository = noOpLibrary,
                sourceRegistry = sourceRegistry,
                syncScheduler = OfflineSyncScheduler {},
            ),
            offlineDownloadManager = offlineDownloadManager,
            streamCacheController = streamCacheController,
            syncScheduler = OfflineSyncScheduler {},
            externalLyricsSource = externalLyricsSource,
            mainDispatcher = dispatcher,
            ioDispatcher = dispatcher,
            elapsedRealtimeNanosProvider = { scheduler.currentTime * 1_000_000L },
            elapsedRealtimeMsProvider = { scheduler.currentTime },
            mediaItemFactory = { item, _, _ ->
                MediaItem.Builder().setMediaId(item.queueItemId).build()
            },
            queuePersistenceErrorLogger = { op, err -> errors += op to err },
            reportPlaybackFailure = { stage, error, format -> playbackFailures += playbackFailureDetails(stage, error, format) },
            songMetadataBuilder = songMetadataBuilder ?: metadataMapper::buildSongMetadata,
            artworkFetcher = artworkFetcher ?: metadataMapper::fetchBoundedArtworkBytes,
            isOplusNativeLyricsPlatform = isOplusNativeLyricsPlatform,
            recommendationStore = recommendationStore,
            onPluginQualityCeilingChanged = onPluginQualityCeilingChanged,
            qualityAwareMediaItemFactory = qualityAwareMediaItemFactory,
            resolveString = resolveString,
            onPluginRetryCurrentTrack = onPluginRetryCurrentTrack,
            onPluginCompatibleFallback = onPluginCompatibleFallback,
            onNetworkSwitched = onNetworkSwitched,
            pluginSandboxKeepAlive = pluginSandboxKeepAlive,
        )
        return TestHarness(
            engine = engine,
            servers = servers,
            settingsRepo = settingsRepo,
            persistence = persistence,
            downloadStore = downloadStore,
            player = RecordingExoPlayer(emitPlaybackEvents),
            networkPolicy = networkPolicy,
            persistenceErrors = errors,
            playbackFailures = playbackFailures,
            extraScopes = listOf(managerScope, scrobbleScope),
        )
    }

    private class TestHarness(
        val engine: PlaybackEngine,
        val servers: FakeServerRepository,
        val settingsRepo: FakePlaybackSettingsRepository,
        val persistence: FakePersistenceRepository,
        val downloadStore: TrackingOfflineDownloadStore,
        val player: RecordingExoPlayer,
        val networkPolicy: FakeNetworkStreamPolicy,
        val persistenceErrors: List<Pair<String, Throwable>>,
        val playbackFailures: List<String>,
        private val extraScopes: List<CoroutineScope>,
    ) {
        fun attachPlayer(
            isScreenInteractive: () -> Boolean = { true },
            createSecondary: () -> RecordingExoPlayer = { RecordingExoPlayer() },
            onSecondaryPlayerReleased: () -> Unit = {},
            onPrimaryPlayerPromoted: (PlayerAudioChain, PlayerAudioChain) -> Unit = { old, _ -> old.player.release() },
        ) {
            engine.attachServicePlayer(
                primary = PlayerAudioChain(player.proxy, ReplayGainAudioProcessor()),
                audioAnalytics = null,
                decoderRetry = AudioDecoderRetryState(),
                secondaryPlayerFactory = { PlayerAudioChain(createSecondary().proxy, ReplayGainAudioProcessor()) },
                onSecondaryPlayerReleased = onSecondaryPlayerReleased,
                onPrimaryPlayerPromoted = onPrimaryPlayerPromoted,
                isScreenInteractive = isScreenInteractive,
                onSessionLayoutChanged = { _, _ -> },
            )
        }

        fun close() {
            engine.releaseForTesting()
            extraScopes.forEach { it.cancel() }
        }
    }

    private class RecordingExoPlayer(private val emitPlaybackEvents: Boolean = false) {
        var periodDurationMs: Long = C.TIME_UNSET
        var windowDurationMs: Long = C.TIME_UNSET
        var positionReads = 0
            private set
        var releaseCount = 0
            private set
        var volume = 1f
            private set
        private val items = mutableListOf<MediaItem>()
        private var listener: Player.Listener? = null
        val mediaItems: List<MediaItem> get() = items.toList()

        var activePlayerError: PlaybackException? = null
            private set

        fun reportError(error: PlaybackException) {
            activePlayerError = error
            changePlayback(state = Player.STATE_IDLE)
            listener?.onPlayerError(error)
        }

        var currentTracks: Tracks = Tracks.EMPTY
            private set

        fun reportTracks(tracks: Tracks) {
            currentTracks = tracks
            listener?.onTracksChanged(tracks)
        }

        fun setPlaybackStateForTest(state: Int) = changePlayback(state = state)
        private val timeline = object : Timeline() {
            override fun getWindowCount() = items.size
            override fun getPeriodCount() = items.size
            override fun getUidOfPeriod(periodIndex: Int): Any = periodIndex
            override fun getIndexOfPeriod(uid: Any): Int = (uid as? Int)?.takeIf { it in items.indices } ?: C.INDEX_UNSET
            override fun getWindow(windowIndex: Int, window: Window, defaultPositionProjectionUs: Long): Window =
                window.apply {
                    mediaItem = items[windowIndex]
                    firstPeriodIndex = windowIndex
                    lastPeriodIndex = windowIndex
                    durationUs = if (windowDurationMs != C.TIME_UNSET) {
                        androidx.media3.common.util.Util.msToUs(windowDurationMs)
                    } else {
                        C.TIME_UNSET
                    }
                }
            override fun getPeriod(periodIndex: Int, period: Period, setIds: Boolean): Period =
                period.set(null, if (setIds) periodIndex else null, periodIndex, androidx.media3.common.util.Util.msToUs(periodDurationMs), 0L)
        }

        fun setPosition(positionMs: Long) {
            lastStartPositionMs = positionMs
        }

        fun setPlaybackSpeed(speed: Float) {
            playbackParameters = PlaybackParameters(speed)
            if (emitPlaybackEvents) listener?.onPlaybackParametersChanged(playbackParameters)
        }

        private val playing: Boolean
            get() = emitPlaybackEvents && playWhenReady && playbackState == Player.STATE_READY

        private fun changePlayback(state: Int = playbackState, wantsPlayback: Boolean = playWhenReady) {
            val wasPlaying = playing
            val previousState = playbackState
            val previouslyWantedPlayback = playWhenReady
            playbackState = state
            playWhenReady = wantsPlayback
            if (!emitPlaybackEvents) return
            if (previousState != state) listener?.onPlaybackStateChanged(state)
            if (previouslyWantedPlayback != wantsPlayback) {
                listener?.onPlayWhenReadyChanged(wantsPlayback, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            }
            if (wasPlaying != playing) listener?.onIsPlayingChanged(playing)
        }

        fun endPlayback() = changePlayback(state = Player.STATE_ENDED)

        fun transitionTo(index: Int) {
            lastStartIndex = index
            lastStartPositionMs = 0L
            listener?.onMediaItemTransition(items[index], Player.MEDIA_ITEM_TRANSITION_REASON_SEEK)
        }

        fun autoTransitionToNextItem(fromPositionMs: Long) {
            val oldIdx = lastStartIndex
            val oldItem = items.getOrNull(oldIdx) ?: return
            val newIdx = when {
                oldIdx + 1 in items.indices -> oldIdx + 1
                repeatMode == Player.REPEAT_MODE_ALL && items.isNotEmpty() -> 0
                else -> return
            }
            val newItem = items[newIdx]
            lastStartIndex = newIdx
            lastStartPositionMs = 0L
            val oldPos = Player.PositionInfo(
                null, oldIdx, oldItem, null, oldIdx,
                fromPositionMs, fromPositionMs, C.INDEX_UNSET, C.INDEX_UNSET,
            )
            val newPos = Player.PositionInfo(
                null, newIdx, newItem, null, newIdx,
                0L, 0L, C.INDEX_UNSET, C.INDEX_UNSET,
            )
            listener?.onPositionDiscontinuity(oldPos, newPos, Player.DISCONTINUITY_REASON_AUTO_TRANSITION)
            listener?.onMediaItemTransition(newItem, Player.MEDIA_ITEM_TRANSITION_REASON_AUTO)
        }

        fun externalSeekToItem(targetIndex: Int, fromPositionMs: Long) {
            val oldIdx = lastStartIndex
            val oldItem = items.getOrNull(oldIdx) ?: return
            val newItem = items.getOrNull(targetIndex) ?: return
            lastStartIndex = targetIndex
            lastStartPositionMs = 0L
            val oldPos = Player.PositionInfo(
                null, oldIdx, oldItem, null, oldIdx,
                fromPositionMs, fromPositionMs, C.INDEX_UNSET, C.INDEX_UNSET,
            )
            val newPos = Player.PositionInfo(
                null, targetIndex, newItem, null, targetIndex,
                0L, 0L, C.INDEX_UNSET, C.INDEX_UNSET,
            )
            listener?.onPositionDiscontinuity(oldPos, newPos, Player.DISCONTINUITY_REASON_SEEK)
            listener?.onMediaItemTransition(newItem, Player.MEDIA_ITEM_TRANSITION_REASON_SEEK)
        }

        fun repeatCurrentItem(fromPositionMs: Long) {
            val currentItem = items.getOrNull(lastStartIndex) ?: return
            lastStartPositionMs = 0L
            val oldPos = Player.PositionInfo(
                null, lastStartIndex, currentItem, null, lastStartIndex,
                fromPositionMs, fromPositionMs, C.INDEX_UNSET, C.INDEX_UNSET,
            )
            val newPos = Player.PositionInfo(
                null, lastStartIndex, currentItem, null, lastStartIndex,
                0L, 0L, C.INDEX_UNSET, C.INDEX_UNSET,
            )
            listener?.onPositionDiscontinuity(oldPos, newPos, Player.DISCONTINUITY_REASON_AUTO_TRANSITION)
            listener?.onMediaItemTransition(currentItem, Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT)
        }
        val loadedHistory = mutableListOf<List<String>>()
        val replaceMediaItemHistory = mutableListOf<Pair<Int, MediaItem>>()
        var setMediaItemsCalls: Int = 0
            private set
        var prepareCalls: Int = 0
            private set
        var stopCalls: Int = 0
            private set
        var trackSelectionParameters: TrackSelectionParameters = TrackSelectionParameters.DEFAULT
        val seekHistory = mutableListOf<Long>()
        var isSeekableWhenReady: Boolean = true
        var ignoreSeeks = false
        var lastStartIndex: Int = -1
            private set
        var lastStartPositionMs: Long = 0L
            private set
        var playWhenReady: Boolean = false
            private set
        var repeatMode: Int = Player.REPEAT_MODE_OFF
            private set
        var playbackParameters: PlaybackParameters = PlaybackParameters.DEFAULT
            private set
        var playbackState: Int = Player.STATE_IDLE
            private set

        val currentMediaIds: List<String> get() = items.map { it.mediaId }

        val proxy: ExoPlayer = Proxy.newProxyInstance(
            ExoPlayer::class.java.classLoader,
            arrayOf(ExoPlayer::class.java),
        ) { _, method, args ->
            when (method.name) {
                "setMediaItem" -> {
                    val incoming = args[0] as MediaItem
                    items.clear()
                    items.add(incoming)
                    lastStartIndex = 0
                    lastStartPositionMs = 0L
                    setMediaItemsCalls++
                    loadedHistory += listOf(incoming.mediaId)
                    Unit
                }
                "setMediaItems" -> {
                    @Suppress("UNCHECKED_CAST")
                    val incoming = args[0] as List<MediaItem>
                    items.clear()
                    items.addAll(incoming)
                    setMediaItemsCalls++
                    loadedHistory += incoming.map { it.mediaId }
                    if (args.size >= 3) {
                        lastStartIndex = args[1] as Int
                        lastStartPositionMs = args[2] as Long
                    }
                    Unit
                }
                "clearMediaItems" -> {
                    items.clear()
                    Unit
                }
                "addListener" -> Unit.also { listener = args[0] as Player.Listener }
                "removeListener" -> Unit.also { listener = null }
                "moveMediaItem" -> {
                    val active = items.getOrNull(lastStartIndex)
                    items.add(args[1] as Int, items.removeAt(args[0] as Int))
                    lastStartIndex = items.indexOf(active)
                    Unit
                }
                "seekTo" -> {
                    if (ignoreSeeks) return@newProxyInstance Unit
                    val oldIndex = lastStartIndex.coerceAtLeast(0)
                    val oldPos = lastStartPositionMs
                    val oldItem = items.getOrNull(lastStartIndex)
                    if (args.size == 2) lastStartIndex = args[0] as Int
                    val newPos = args.last() as Long
                    lastStartPositionMs = newPos
                    seekHistory += newPos
                    if (emitPlaybackEvents) {
                        val newIndex = lastStartIndex.coerceAtLeast(0)
                        val newItem = items.getOrNull(lastStartIndex)
                        listener?.onPositionDiscontinuity(
                            Player.PositionInfo(null, oldIndex, oldItem, null, oldIndex, oldPos, oldPos, C.INDEX_UNSET, C.INDEX_UNSET),
                            Player.PositionInfo(null, newIndex, newItem, null, newIndex, newPos, newPos, C.INDEX_UNSET, C.INDEX_UNSET),
                            Player.DISCONTINUITY_REASON_SEEK,
                        )
                    }
                    if (playbackState == Player.STATE_ENDED) changePlayback(state = Player.STATE_READY)
                    Unit
                }
                "removeMediaItem" -> {
                    val idx = args[0] as Int
                    if (idx in items.indices) {
                        items.removeAt(idx)
                        if (idx < lastStartIndex) lastStartIndex--
                        if (idx == lastStartIndex && lastStartIndex > items.lastIndex) lastStartIndex = items.lastIndex
                    }
                    Unit
                }
                "removeMediaItems" -> {
                    val from = (args[0] as Int).coerceIn(0, items.size)
                    val to = (args[1] as Int).coerceIn(from, items.size)
                    items.subList(from, to).clear()
                    Unit
                }
                "addMediaItems" -> {
                    @Suppress("UNCHECKED_CAST")
                    if (args.size == 2) {
                        val index = args[0] as Int
                        val list = args[1] as List<MediaItem>
                        items.addAll(index, list)
                        if (lastStartIndex >= index) lastStartIndex += list.size
                    } else {
                        items.addAll(args[0] as List<MediaItem>)
                    }
                    Unit
                }
                "replaceMediaItem" -> {
                    val idx = args[0] as Int
                    val item = args[1] as MediaItem
                    if (idx in items.indices) {
                        items[idx] = item
                    }
                    replaceMediaItemHistory += idx to item
                    Unit
                }
                "getMediaMetadata" -> items.getOrNull(lastStartIndex)?.mediaMetadata ?: MediaMetadata.EMPTY
                "getMediaItemCount" -> items.size
                "getMediaItemAt" -> items[args[0] as Int]
                "getCurrentMediaItem" -> items.getOrNull(lastStartIndex)
                "getCurrentMediaItemIndex" -> lastStartIndex.coerceAtLeast(0)
                "getPlayWhenReady" -> playWhenReady
                "setPlayWhenReady" -> changePlayback(wantsPlayback = args[0] as Boolean)
                "getRepeatMode" -> repeatMode
                "setRepeatMode" -> {
                    repeatMode = args[0] as Int
                    Unit
                }
                "getPlaybackParameters" -> playbackParameters
                "setPlaybackParameters" -> {
                    playbackParameters = args[0] as PlaybackParameters
                    Unit
                }
                "getPlaybackState" -> playbackState
                "isCurrentMediaItemSeekable" -> playbackState != Player.STATE_IDLE && isSeekableWhenReady
                "prepare" -> {
                    activePlayerError = null
                    currentTracks = Tracks.EMPTY
                    prepareCalls++
                    changePlayback(state = Player.STATE_READY)
                }
                "stop" -> {
                    currentTracks = Tracks.EMPTY
                    stopCalls++
                    changePlayback(state = Player.STATE_IDLE)
                }
                "getCurrentTracks" -> currentTracks
                "getTrackSelectionParameters" -> trackSelectionParameters
                "pause" -> changePlayback(wantsPlayback = false)
                "play" -> changePlayback(wantsPlayback = true)
                "isPlaying" -> playing
                "getCurrentPosition" -> lastStartPositionMs.also { positionReads++ }
                "getVolume" -> volume
                "setVolume" -> Unit.also { volume = args[0] as Float }
                "release" -> Unit.also { releaseCount++ }
                "getBufferedPosition" -> 0L
                "getDuration" -> if (periodDurationMs != C.TIME_UNSET) periodDurationMs else windowDurationMs
                "getAudioSessionId" -> C.AUDIO_SESSION_ID_UNSET
                "getPlaybackSuppressionReason" -> Player.PLAYBACK_SUPPRESSION_REASON_NONE
                "getCurrentTimeline" -> timeline
                "getCurrentPeriodIndex" -> lastStartIndex.coerceAtLeast(0)
                "getPlayerError" -> activePlayerError
                "equals" -> proxy === args[0]
                "hashCode" -> System.identityHashCode(this)
                "toString" -> "RecordingExoPlayer"
                else -> when (method.returnType) {
                    java.lang.Boolean.TYPE -> false
                    java.lang.Integer.TYPE -> 0
                    java.lang.Long.TYPE -> 0L
                    java.lang.Float.TYPE -> 0f
                    java.lang.Double.TYPE -> 0.0
                    else -> null
                }
            }
        } as ExoPlayer
    }

    private class FakeServerRepository(initial: ServerConfig?) : ServerRepository {
        private val _servers = MutableStateFlow(listOfNotNull(initial).toImmutableList())
        private val _active = MutableStateFlow(initial)
        override val servers: Flow<ImmutableList<ServerConfig>> = _servers.asStateFlow()
        override val activeServer: Flow<ServerConfig?> = _active.asStateFlow()

        fun setActive(server: ServerConfig?) {
            if (server != null && _servers.value.none { it.id == server.id }) {
                _servers.value = (_servers.value + server).toImmutableList()
            }
            _active.value = server
        }

        override suspend fun testAndSaveServer(draft: ServerDraft): Result<ServerConfig> =
            Result.failure(UnsupportedOperationException())
        override suspend fun saveLocalFolderServer(
            name: String,
            folderUri: String,
            existingId: ServerId?,
        ): Result<ServerConfig> = Result.failure(UnsupportedOperationException())
        override suspend fun setActiveServer(serverId: ServerId) {
            _active.value = _servers.value.firstOrNull { it.id == serverId }
        }
        override suspend fun deleteServer(serverId: ServerId) = Unit
        override suspend fun updateMusicFolder(serverId: ServerId, folderId: String?) = Unit
        override suspend fun getDecryptedSecret(serverId: ServerId): String? = null
    }

    private class FakeRecommendationStore(private val lookupToken: suspend (ServerId) -> String?) : RecommendationListenStore {
        val writes = mutableListOf<Pair<String, RecommendationListenResult>>()
        override suspend fun tokenFor(serverId: ServerId): String? = lookupToken(serverId)
        override suspend fun record(token: String, result: RecommendationListenResult) {
            writes += token to result
        }
    }

    private class FakePersistenceRepository(
        private val onLoad: suspend (callIndex: Int, serverId: ServerId) -> PlaybackQueueSnapshot?,
    ) : PlaybackPersistenceRepository {
        private val loadCounts = ConcurrentHashMap<ServerId, AtomicInteger>()

        fun loadCalls(serverId: ServerId): Int = loadCounts[serverId]?.get() ?: 0

        val positions = mutableListOf<Long>()

        override suspend fun saveQueueSnapshot(serverId: ServerId, snapshot: PlaybackQueueSnapshot) = Unit
        override suspend fun updatePlaybackPosition(serverId: ServerId, currentIndex: Int, positionMs: Long) {
            positions += positionMs
        }
        override suspend fun loadQueueSnapshot(serverId: ServerId): PlaybackQueueSnapshot? {
            val callIndex = loadCounts.computeIfAbsent(serverId) { AtomicInteger(0) }.incrementAndGet()
            return onLoad(callIndex, serverId)
        }
        override suspend fun recordPlayHistory(song: Song, playedAtEpochMs: Long, durationPlayedMs: Long) = Unit
        override fun observeRecentHistory(serverId: ServerId, limit: Int): Flow<ImmutableList<Song>> = emptyFlow()
        override suspend fun setSongStarredLocal(
            serverId: ServerId,
            songId: String,
            isStarred: Boolean,
            starredAtEpochMs: Long?,
        ) = Unit
    }

    private class TrackingOfflineDownloadStore : OfflineDownloadStore {
        private val state = MutableStateFlow<Map<Pair<ServerId, String>, OfflineDownloadRecord>>(emptyMap())
        private val activeSubs = ConcurrentHashMap<ServerId, AtomicInteger>()

        fun activeSubscriptions(serverId: ServerId): Int = activeSubs[serverId]?.get() ?: 0

        override fun observeAll(serverId: ServerId): Flow<ImmutableList<OfflineDownloadRecord>> =
            state.map { map -> map.values.filter { it.serverId == serverId }.toImmutableList() }
                .onStart { activeSubs.computeIfAbsent(serverId) { AtomicInteger(0) }.incrementAndGet() }
                .onCompletion { activeSubs.computeIfAbsent(serverId) { AtomicInteger(0) }.decrementAndGet() }

        override fun observeCompletedSongIds(serverId: ServerId): Flow<Set<String>> = emptyFlow()
        override suspend fun getDownload(serverId: ServerId, songId: String): OfflineDownloadRecord? =
            state.value[serverId to songId]
        override suspend fun upsert(record: OfflineDownloadRecord) {
            state.update { it + ((record.serverId to record.songId) to record) }
        }
        override suspend fun updateProgress(
            serverId: ServerId,
            songId: String,
            bytesDownloaded: Long,
            totalBytes: Long,
            status: DownloadStatus,
        ) = Unit
        override suspend fun markCompleted(
            serverId: ServerId,
            songId: String,
            localFilePath: String,
            totalBytes: Long,
            completedAtEpochMs: Long,
        ) = Unit
        override suspend fun markStatus(
            serverId: ServerId,
            songId: String,
            status: DownloadStatus,
            errorMessage: String?,
        ) = Unit
        override suspend fun delete(serverId: ServerId, songId: String) {
            state.update { it - (serverId to songId) }
        }
        override suspend fun deleteAll(serverId: ServerId) = Unit
    }

    private class FakeNetworkStreamPolicy : NetworkStreamPolicy {
        override val isMetered: StateFlow<Boolean> = MutableStateFlow(false)
        private val _networkEpoch = MutableStateFlow(0L)
        override val networkEpoch: StateFlow<Long> = _networkEpoch.asStateFlow()

        fun triggerNetworkSwitch() {
            _networkEpoch.value = _networkEpoch.value + 1L
        }
    }

    private class FakePlaybackSettingsRepository(
        initialSettings: PlaybackSettings,
        private val onUpdatePlaybackSpeed: (suspend (Float) -> Unit)? = null,
    ) : PlaybackSettingsRepository {
        private val flow = MutableStateFlow(initialSettings)
        override val settings: Flow<PlaybackSettings> = flow.asStateFlow()
        val current: PlaybackSettings get() = flow.value
        override suspend fun updateWifiProfile(profile: TranscodeProfile) {
            flow.update { it.copy(wifiProfile = profile) }
        }
        override suspend fun updateCellularProfile(profile: TranscodeProfile) {
            flow.update { it.copy(cellularProfile = profile) }
        }
        override suspend fun updateReplayGainMode(mode: ReplayGainMode) = Unit
        override suspend fun updateReplayGainPreAmpDb(preAmpDb: Double) = Unit
        override suspend fun updateCrossfadeDurationSec(seconds: Int) = Unit
        override suspend fun updateCacheSizeLimitMb(limitMb: Int) = Unit
        override suspend fun updateOfflineMode(enabled: Boolean) = Unit
        override suspend fun updateWifiOnlyDownloads(wifiOnly: Boolean) = Unit
        override suspend fun updateOfflineDownloadQuality(quality: OfflineDownloadQuality) = Unit
        override suspend fun updatePlaybackSpeed(speed: Float) {
            onUpdatePlaybackSpeed?.invoke(speed)
            flow.update { it.copy(playbackSpeed = com.amplayer.navidrome.core.playback.dsp.PlaybackSpeedConfig.sanitizeSpeed(speed)) }
        }
        override suspend fun updateLockPitch(lockPitch: Boolean) = Unit
        override suspend fun updateStatusBarLyricsEnabled(enabled: Boolean) {
            flow.update { it.copy(statusBarLyricsEnabled = enabled) }
        }
        override suspend fun updateSettings(transform: (PlaybackSettings) -> PlaybackSettings) {
            flow.update(transform)
        }
    }

    private class EmptyCache : Cache {
        override fun getUid(): Long = 1L
        override fun release() = Unit
        override fun addListener(key: String, listener: Cache.Listener): NavigableSet<CacheSpan> = TreeSet()
        override fun removeListener(key: String, listener: Cache.Listener) = Unit
        override fun getCachedSpans(key: String): NavigableSet<CacheSpan> = TreeSet()
        override fun getKeys(): MutableSet<String> = mutableSetOf()
        override fun getCacheSpace(): Long = 0L
        override fun startReadWrite(key: String, position: Long, length: Long): CacheSpan =
            throw UnsupportedOperationException()
        override fun startReadWriteNonBlocking(key: String, position: Long, length: Long): CacheSpan? = null
        override fun startFile(key: String, position: Long, length: Long): File =
            throw UnsupportedOperationException()
        override fun commitFile(file: File, length: Long) = Unit
        override fun releaseHoleSpan(holeSpan: CacheSpan) = Unit
        override fun removeResource(key: String) = Unit
        override fun removeSpan(span: CacheSpan) = Unit
        override fun isCached(key: String, position: Long, length: Long): Boolean = false
        override fun getCachedLength(key: String, position: Long, length: Long): Long = -length
        override fun getCachedBytes(key: String, position: Long, length: Long): Long = 0L
        override fun applyContentMetadataMutations(key: String, mutations: ContentMetadataMutations) = Unit
        override fun getContentMetadata(key: String): ContentMetadata = DefaultContentMetadata.EMPTY
    }

    private fun serverConfig(id: String): ServerConfig = ServerConfig(
        id = ServerId(id),
        name = "Server $id",
        primaryUrl = "https://$id.example.com",
        username = "tester",
        authMode = AuthMode.SUBSONIC_TOKEN_SALT,
    )

    @Test
    fun externalLyrics_disabledByDefault_neverObservesOrReplacesMetadata() = runTest {
        val observedSongs = mutableListOf<String>()
        val source = object : ExternalLyricsSource {
            override fun observeLyrics(song: Song, allowOnline: Boolean): Flow<ExternalLyricsSnapshot> {
                observedSongs += song.id
                return MutableStateFlow(ExternalLyricsSnapshot())
            }
        }
        val recordedMetadata = mutableListOf<Pair<String?, Int?>>()
        val harness = createHarness(
            scheduler = testScheduler,
            initialServer = serverA,
            initialSettings = PlaybackSettings(statusBarLyricsEnabled = false),
            externalLyricsSource = source,
            songMetadataBuilder = { song, _, _, lyricInfoJson, revision, _ ->
                recordedMetadata += lyricInfoJson to revision
                MediaMetadata.Builder().setTitle(song.title).setTotalDiscCount(revision).build()
            },
        )
        try {
            harness.attachPlayer()
            testScheduler.advanceUntilIdle()

            harness.engine.playSongs(listOf(song(serverA.id, "s1")))
            testScheduler.advanceUntilIdle()

            assertTrue("Must not observe lyrics when disabled", observedSongs.isEmpty())
            assertTrue("Must not replace metadata when disabled", recordedMetadata.isEmpty())
            assertTrue(harness.player.replaceMediaItemHistory.isEmpty())
        } finally {
            harness.close()
        }
    }

    @Test
    fun externalLyrics_asyncArrivalOffsetUpdateArtworkAntiClobberAndToggleOff() = runTest {
        val lyricFlows = ConcurrentHashMap<String, MutableStateFlow<ExternalLyricsSnapshot>>()
        val activeSubscriptions = AtomicInteger(0)
        val source = object : ExternalLyricsSource {
            override fun observeLyrics(song: Song, allowOnline: Boolean): Flow<ExternalLyricsSnapshot> {
                val flow = lyricFlows.computeIfAbsent(song.id) { MutableStateFlow(ExternalLyricsSnapshot()) }
                return flow
                    .onStart { activeSubscriptions.incrementAndGet() }
                    .onCompletion { activeSubscriptions.decrementAndGet() }
            }
        }
        val artworkGates = ConcurrentHashMap<String, CompletableDeferred<Pair<ByteArray?, String?>>>()
        data class BuiltOverlay(
            val songId: String,
            val artworkBytes: ByteArray?,
            val lyricInfoJson: String?,
            val revision: Int?,
        )
        val builtOverlays = mutableListOf<BuiltOverlay>()
        val coverBytes = byteArrayOf(0x11, 0x22, 0x33)

        val harness = createHarness(
            scheduler = testScheduler,
            initialServer = serverA,
            initialSettings = PlaybackSettings(statusBarLyricsEnabled = true),
            externalLyricsSource = source,
            artworkFetcher = { target ->
                artworkGates.computeIfAbsent(target.id) { CompletableDeferred() }.await()
            },
            songMetadataBuilder = { song, artworkBytes, _, lyricInfoJson, revision, _ ->
                builtOverlays += BuiltOverlay(song.id, artworkBytes, lyricInfoJson, revision)
                MediaMetadata.Builder()
                    .setTitle(song.title)
                    .apply {
                        if (artworkBytes != null) {
                            setArtworkData(artworkBytes, MediaMetadata.PICTURE_TYPE_FRONT_COVER)
                        }
                        revision?.let { setTotalDiscCount(it) }
                    }
                    .build()
            },
        )
        try {
            harness.attachPlayer()
            testScheduler.advanceUntilIdle()

            // Start playback with lyrics & artwork both pending -> zero premature replaceMediaItem IPCs.
            harness.engine.playSongs(listOf(song(serverA.id, "s1"), song(serverA.id, "s2")))
            testScheduler.advanceUntilIdle()
            assertEquals(1, activeSubscriptions.get())
            assertTrue(builtOverlays.isEmpty())

            // Async lyrics arrive FIRST -> single in-place replaceMediaItem with lyricInfo + revision > 10_000.
            val baseTrack = LyricsTrack(
                songId = "s1",
                serverId = serverA.id,
                source = LyricsSource.LRCLIB,
                lines = persistentListOf(LyricLine(startTimeMs = 10_000L, text = "Hello ColorOS")),
                offsetMs = 0L,
                isSynced = true,
            )
            lyricFlows["s1"]!!.value = ExternalLyricsSnapshot(track = baseTrack, userOffsetMs = 0L)
            testScheduler.advanceUntilIdle()

            assertEquals(1, builtOverlays.size)
            val first = builtOverlays.last()
            assertEquals("s1", first.songId)
            assertNull(first.artworkBytes)
            assertTrue(first.lyricInfoJson!!.contains("[00:10.000]Hello ColorOS\\n"))
            assertTrue(first.revision!! > 10_000)
            assertTrue(first.lyricInfoJson.contains("\"songId\":\"srv-a:s1#${first.revision}\""))

            // Re-emitting identical logical snapshot must be deduped (0 extra IPC / no revision bump).
            lyricFlows["s1"]!!.value = ExternalLyricsSnapshot(track = baseTrack.copy(), userOffsetMs = 0L)
            testScheduler.advanceUntilIdle()
            assertEquals(1, builtOverlays.size)

            // Artwork arrives SECOND -> MUST preserve lyricInfoJson & revision (anti-clobber!).
            artworkGates["s1"]!!.complete(coverBytes to null)
            testScheduler.advanceUntilIdle()

            assertEquals(2, builtOverlays.size)
            val afterArtwork = builtOverlays.last()
            assertTrue(afterArtwork.artworkBytes.contentEquals(coverBytes))
            assertEquals(first.lyricInfoJson, afterArtwork.lyricInfoJson)
            assertEquals(first.revision, afterArtwork.revision)

            // User adjusts offset (+500ms) -> new LRC timestamp [00:09.500], higher revision & fresh songId#rev, artwork preserved!
            lyricFlows["s1"]!!.value = ExternalLyricsSnapshot(
                track = baseTrack.copy(offsetMs = 500L),
                userOffsetMs = 500L,
            )
            testScheduler.advanceUntilIdle()

            assertEquals(3, builtOverlays.size)
            val afterOffset = builtOverlays.last()
            assertTrue(afterOffset.artworkBytes.contentEquals(coverBytes))
            assertTrue(afterOffset.lyricInfoJson!!.contains("[00:09.500]Hello ColorOS\\n"))
            assertTrue(afterOffset.revision!! > first.revision)
            assertTrue(afterOffset.lyricInfoJson.contains("\"songId\":\"srv-a:s1#${afterOffset.revision}\""))

            // Toggle statusBarLyricsEnabled OFF -> cancels observer, emits explicit noLyric=true with bumped revision & fresh songId#rev, keeps artwork.
            harness.engine.setStatusBarLyricsEnabled(false)
            testScheduler.advanceUntilIdle()

            assertEquals(0, activeSubscriptions.get())
            assertEquals(4, builtOverlays.size)
            val cleared = builtOverlays.last()
            assertTrue(cleared.artworkBytes.contentEquals(coverBytes))
            assertTrue(cleared.lyricInfoJson!!.contains("\"noLyric\":true"))
            assertTrue(cleared.lyricInfoJson.contains("\"lyric\":\"\""))
            assertTrue(cleared.revision!! > afterOffset.revision)
            assertTrue(cleared.lyricInfoJson.contains("\"songId\":\"srv-a:s1#${cleared.revision}\""))

            // Further lyric emissions while OFF produce strictly zero updates.
            lyricFlows["s1"]!!.value = ExternalLyricsSnapshot(
                track = baseTrack.copy(offsetMs = 1_000L),
                userOffsetMs = 1_000L,
            )
            testScheduler.advanceUntilIdle()
            assertEquals(4, builtOverlays.size)

            // Switching to another track while OFF omits lyricInfo completely (0 extra metadata IPC).
            harness.engine.skipToQueueIndex(1)
            testScheduler.advanceUntilIdle()
            assertEquals(0, activeSubscriptions.get())
            assertEquals(4, builtOverlays.size)

            // Switch back to track 1 and toggle back ON mid-track -> immediately re-observes & pushes latest lyricInfo without restarting.
            harness.engine.skipToQueueIndex(0)
            testScheduler.advanceUntilIdle()
            val setMediaItemsBeforeReEnable = harness.player.setMediaItemsCalls
            harness.engine.setStatusBarLyricsEnabled(true)
            testScheduler.advanceUntilIdle()
            assertEquals(setMediaItemsBeforeReEnable, harness.player.setMediaItemsCalls)
            assertTrue(builtOverlays.last().lyricInfoJson!!.contains("[00:09.000]Hello ColorOS\\n"))

            // Skip to track 2 where artwork arrives BEFORE lyrics -> both preserved cleanly.
            harness.engine.skipToQueueIndex(1)
            testScheduler.advanceUntilIdle()
            assertEquals(1, activeSubscriptions.get())
            val coverBytes2 = byteArrayOf(0x44, 0x55)
            artworkGates["s2"]!!.complete(coverBytes2 to null)
            testScheduler.advanceUntilIdle()
            assertEquals("s2", builtOverlays.last().songId)
            assertTrue(builtOverlays.last().artworkBytes.contentEquals(coverBytes2))
            assertNull(builtOverlays.last().lyricInfoJson)

            lyricFlows["s2"]!!.value = ExternalLyricsSnapshot(
                track = baseTrack.copy(
                    songId = "s2",
                    lines = persistentListOf(LyricLine(startTimeMs = 2_000L, text = "Track Two")),
                    offsetMs = 0L,
                ),
            )
            testScheduler.advanceUntilIdle()
            assertEquals("s2", builtOverlays.last().songId)
            assertTrue(builtOverlays.last().artworkBytes.contentEquals(coverBytes2))
            assertTrue(builtOverlays.last().lyricInfoJson!!.contains("[00:02.000]Track Two\\n"))
        } finally {
            harness.close()
        }
    }

    @Test
    fun externalLyrics_coldStartRestoredQueueWithPendingPlay_appliesLyricInfoToInitialTrack() = runTest {
        val restored = snapshot(serverA.id, listOf("s1", "s2"), currentIndex = 0, positionMs = 45_000L)
        val track1 = LyricsTrack(
            songId = "s1",
            serverId = serverA.id,
            source = LyricsSource.LOCAL_CACHE,
            lines = persistentListOf(LyricLine(startTimeMs = 30_000L, text = "She was more like a beauty queen")),
            isSynced = true,
        )
        val observedSongs = mutableListOf<String>()
        val source = object : ExternalLyricsSource {
            override fun observeLyrics(song: Song, allowOnline: Boolean): Flow<ExternalLyricsSnapshot> {
                observedSongs += song.id
                return MutableStateFlow(
                    ExternalLyricsSnapshot(track = if (song.id == "s1") track1 else null),
                )
            }
        }
        val appliedLyrics = mutableListOf<Pair<String, String?>>()
        val harness = createHarness(
            scheduler = testScheduler,
            initialServer = serverA,
            initialSettings = PlaybackSettings(statusBarLyricsEnabled = true),
            onLoad = { _, serverId -> if (serverId == serverA.id) restored else null },
            externalLyricsSource = source,
            songMetadataBuilder = { song, _, _, lyricInfoJson, revision, _ ->
                appliedLyrics += song.id to lyricInfoJson
                MediaMetadata.Builder()
                    .setTitle(song.title)
                    .apply { revision?.let { setTotalDiscCount(it) } }
                    .build()
            },
        )
        try {
            // Cold start: queue restores into PlaybackEngine BEFORE PlaybackService attaches ExoPlayer.
            testScheduler.advanceUntilIdle()
            assertEquals("s1", harness.engine.uiState.value.currentSong?.id)
            assertTrue("No metadata writes before player attaches", appliedLyrics.isEmpty())

            // User taps Play while player == null -> queued in pendingServiceActions, then service attaches player.
            harness.engine.togglePlayPause()
            harness.attachPlayer()
            testScheduler.advanceUntilIdle()

            assertTrue("Initial restored track must be observed on cold-start Play", observedSongs.contains("s1"))
            assertEquals(1, appliedLyrics.size)
            assertEquals("s1", appliedLyrics.single().first)
            assertTrue(appliedLyrics.single().second!!.contains("[00:30.000]She was more like a beauty queen\\n"))
            assertTrue((harness.player.mediaItems[0].mediaMetadata.totalDiscCount ?: 0) > 10_000)
        } finally {
            harness.close()
        }
    }

    @Test
    fun lockscreenLyrics_fiveConditionGateAdvancesOnBoundaryPreservesArtworkAndLyricInfoAndRestoresInstantly() = runTest {
        val lyricFlows = ConcurrentHashMap<String, MutableStateFlow<ExternalLyricsSnapshot>>()
        val activeSubscriptions = AtomicInteger(0)
        val source = object : ExternalLyricsSource {
            override fun observeLyrics(song: Song, allowOnline: Boolean): Flow<ExternalLyricsSnapshot> {
                val flow = lyricFlows.computeIfAbsent(song.id) { MutableStateFlow(ExternalLyricsSnapshot()) }
                return flow
                    .onStart { activeSubscriptions.incrementAndGet() }
                    .onCompletion { activeSubscriptions.decrementAndGet() }
            }
        }
        val artworkGate = CompletableDeferred<Pair<ByteArray?, String?>>()
        data class OverlayRecord(
            val songId: String,
            val artworkBytes: ByteArray?,
            val lyricInfoJson: String?,
            val artistOverride: String?,
        )
        val overlays = mutableListOf<OverlayRecord>()
        val coverBytes = byteArrayOf(0x0A, 0x0B)
        val track1 = LyricsTrack(
            songId = "s1",
            serverId = serverA.id,
            source = LyricsSource.LRCLIB,
            lines = persistentListOf(
                LyricLine(startTimeMs = 1_000L, endTimeMs = 4_000L, text = "Line One"),
                LyricLine(startTimeMs = 4_000L, endTimeMs = 8_000L, text = "Line Two"),
            ),
            isSynced = true,
        )

        val harness = createHarness(
            scheduler = testScheduler,
            initialServer = serverA,
            emitPlaybackEvents = true,
            initialSettings = PlaybackSettings(
                statusBarLyricsEnabled = true,
                lockscreenLyricsEnabled = true,
            ),
            externalLyricsSource = source,
            artworkFetcher = { artworkGate.await() },
            songMetadataBuilder = { song, artworkBytes, _, lyricInfoJson, revision, artistOverride ->
                overlays += OverlayRecord(song.id, artworkBytes, lyricInfoJson, artistOverride)
                MediaMetadata.Builder()
                    .setTitle(song.title)
                    .setArtist(artistOverride ?: song.displayArtist)
                    .apply { revision?.let { setTotalDiscCount(it) } }
                    .build()
            },
        )
        try {
            harness.attachPlayer(isScreenInteractive = { true })
            testScheduler.runCurrent()

            // Start playing while UNLOCKED -> lyricInfo & artwork apply, but artistOverride MUST stay null!
            harness.engine.playSongs(listOf(song(serverA.id, "s1"), song(serverA.id, "s2")))
            testScheduler.runCurrent()
            harness.player.setPosition(1_500L)
            lyricFlows["s1"]!!.value = ExternalLyricsSnapshot(track = track1)
            artworkGate.complete(coverBytes to null)
            testScheduler.runCurrent()

            assertEquals(1, activeSubscriptions.get())
            assertTrue(overlays.isNotEmpty())
            assertNull("Unlocked device must keep real artist", overlays.last().artistOverride)
            assertTrue(overlays.last().artworkBytes.contentEquals(coverBytes))
            assertTrue(overlays.last().lyricInfoJson!!.contains("\"artist\":\"Artist\""))
            assertTrue(overlays.last().lyricInfoJson!!.contains("Line One"))

            // Lock screen while awake & playing -> immediately shows "Line One" with fresh songId#rev!
            val unlockedJson = overlays.last().lyricInfoJson!!
            harness.engine.setDeviceLockScreenState(isInteractive = true, isKeyguardLocked = true)
            testScheduler.runCurrent()

            val locked1Json = overlays.last().lyricInfoJson!!
            assertEquals("Line One", overlays.last().artistOverride)
            assertTrue(overlays.last().artworkBytes.contentEquals(coverBytes))
            assertTrue(locked1Json.contains("\"artist\":\"Line One\""))
            assertTrue(locked1Json.contains("\"songId\":\"srv-a:s1#"))
            assertFalse("Lockscreen override must bump songId revision", locked1Json == unlockedJson)

            // Advance 2_500ms to 4_000ms boundary -> scheduler wakes & switches to "Line Two" with fresh songId#rev!
            harness.player.setPosition(4_000L)
            testScheduler.advanceTimeBy(2_500L)
            testScheduler.runCurrent()
            val locked2Json = overlays.last().lyricInfoJson!!
            assertEquals("Line Two", overlays.last().artistOverride)
            assertTrue(locked2Json.contains("\"artist\":\"Line Two\""))
            assertFalse("Next lyric line must bump songId revision", locked2Json == locked1Json)

            // Screen OFF -> immediately cancels timer & restores real artist in BOTH artistOverride and lyricInfo.artist.
            harness.engine.setDeviceLockScreenState(isInteractive = false, isKeyguardLocked = true)
            testScheduler.runCurrent()
            assertNull("Screen-off must immediately restore real artist", overlays.last().artistOverride)
            assertTrue(overlays.last().lyricInfoJson!!.contains("\"artist\":\"Artist\""))

            // Screen ON while still locked & playing -> resumes showing "Line Two".
            harness.engine.setDeviceLockScreenState(isInteractive = true, isKeyguardLocked = true)
            testScheduler.runCurrent()
            assertEquals("Line Two", overlays.last().artistOverride)
            assertTrue(overlays.last().lyricInfoJson!!.contains("\"artist\":\"Line Two\""))

            // Pause while locked -> immediately restores real artist.
            harness.engine.pause()
            testScheduler.runCurrent()
            assertNull("Pause must immediately restore real artist", overlays.last().artistOverride)
            assertTrue(overlays.last().lyricInfoJson!!.contains("\"artist\":\"Artist\""))

            // Resume while locked -> restores "Line Two".
            harness.engine.play()
            testScheduler.runCurrent()
            assertEquals("Line Two", overlays.last().artistOverride)
            assertTrue(overlays.last().lyricInfoJson!!.contains("\"artist\":\"Line Two\""))

            // Unlock (ACTION_USER_PRESENT) -> immediately restores real artist.
            harness.engine.setDeviceLockScreenState(isInteractive = true, isKeyguardLocked = false)
            testScheduler.runCurrent()
            assertNull("Unlock must immediately restore real artist", overlays.last().artistOverride)
            assertTrue(overlays.last().lyricInfoJson!!.contains("\"artist\":\"Artist\""))

            // Re-lock, then toggle lockscreenLyricsEnabled OFF -> immediately restores real artist while keeping lyricInfo.
            harness.engine.setDeviceLockScreenState(isInteractive = true, isKeyguardLocked = true)
            testScheduler.runCurrent()
            assertEquals("Line Two", overlays.last().artistOverride)

            harness.engine.setLockscreenLyricsEnabled(false)
            testScheduler.runCurrent()
            assertNull("Toggle-OFF must immediately restore real artist", overlays.last().artistOverride)
            assertTrue("statusBarLyricsEnabled=true must keep lyricInfo active with real artist", overlays.last().lyricInfoJson!!.contains("\"artist\":\"Artist\""))
            assertTrue(overlays.last().lyricInfoJson!!.contains("Line Two"))

            // Turn statusBarLyricsEnabled OFF too -> both OFF -> cancels ExternalLyricsSource subscription (0 subs).
            harness.engine.setStatusBarLyricsEnabled(false)
            testScheduler.runCurrent()
            assertEquals(0, activeSubscriptions.get())
        } finally {
            harness.close()
        }
    }

    @Test
    fun lockscreenLyricsOnly_doesNotTriggerOneSecondBackgroundPolling() = runTest {
        val harness = createHarness(
            scheduler = testScheduler,
            initialServer = serverA,
            emitPlaybackEvents = true,
            initialSettings = PlaybackSettings(
                statusBarLyricsEnabled = false,
                lockscreenLyricsEnabled = true,
            ),
            isOplusNativeLyricsPlatform = false,
        )
        try {
            harness.attachPlayer(isScreenInteractive = { false })
            harness.engine.playSongs(listOf(song(serverA.id, "s1")))
            testScheduler.runCurrent()

            val readsBefore = harness.player.positionReads
            testScheduler.advanceTimeBy(4_000L)
            testScheduler.runCurrent()
            assertEquals(
                "lockscreenLyricsEnabled must NEVER enable 1s background progress polling",
                0,
                harness.player.positionReads - readsBefore,
            )
        } finally {
            harness.close()
        }
    }

    @Test
    fun backgroundProgressTicker_oplusNativeLyricsPlatform_skipsOneSecondPolling() = runTest {
        val nativeHarness = createHarness(
            scheduler = testScheduler,
            initialServer = serverA,
            emitPlaybackEvents = true,
            initialSettings = PlaybackSettings(statusBarLyricsEnabled = true),
            isOplusNativeLyricsPlatform = true,
        )
        val legacyHarness = createHarness(
            scheduler = testScheduler,
            initialServer = serverA,
            emitPlaybackEvents = true,
            initialSettings = PlaybackSettings(statusBarLyricsEnabled = true),
            isOplusNativeLyricsPlatform = false,
        )
        try {
            nativeHarness.attachPlayer(isScreenInteractive = { false })
            legacyHarness.attachPlayer(isScreenInteractive = { false })
            nativeHarness.engine.playSongs(listOf(song(serverA.id, "s1")))
            legacyHarness.engine.playSongs(listOf(song(serverA.id, "s1")))
            testScheduler.runCurrent()

            val nativeReadsBefore = nativeHarness.player.positionReads
            val legacyReadsBefore = legacyHarness.player.positionReads

            // Advance 4 seconds while screen-off: native ColorOS waits for the 5s persistence interval (0 1s ticks),
            // whereas legacy line-by-line sinks poll every 1 second.
            testScheduler.advanceTimeBy(4_000L)
            testScheduler.runCurrent()

            val nativeDelta = nativeHarness.player.positionReads - nativeReadsBefore
            val legacyDelta = legacyHarness.player.positionReads - legacyReadsBefore
            assertEquals("OPlus native lyrics platform must perform 0 1-second background ticks", 0, nativeDelta)
            assertTrue("Legacy status bar lyrics should still poll at 1s interval (got $legacyDelta)", legacyDelta >= 3)
        } finally {
            nativeHarness.close()
            legacyHarness.close()
        }
    }

    @Test
    fun seekTo_whilePausedInStateIdle_updatesUiInterpolatorPlayerAndPersistsWithoutPrepare() = runTest {
        val snapshotA = snapshot(serverA.id, listOf("a1", "a2"), currentIndex = 0, positionMs = 12_000L)
        val harness = createHarness(
            scheduler = testScheduler,
            initialServer = serverA,
            emitPlaybackEvents = true,
            onLoad = { _, serverId -> if (serverId == serverA.id) snapshotA else null },
        )
        try {
            harness.attachPlayer()
            testScheduler.advanceUntilIdle()

            assertEquals(Player.STATE_IDLE, harness.player.playbackState)
            assertEquals(0, harness.player.prepareCalls)
            assertFalse(harness.player.proxy.isCurrentMediaItemSeekable)
            assertEquals(12_000L, harness.engine.uiState.value.positionMs)

            // Drag scrubber while paused in STATE_IDLE -> must update UI, clock, ExoPlayer, and persistence without prepare().
            harness.engine.seekTo(95_000L)
            testScheduler.advanceUntilIdle()

            assertEquals(95_000L, harness.engine.uiState.value.positionMs)
            assertEquals(95_000L, harness.engine.currentInterpolatedPositionMs())
            assertEquals(listOf(95_000L), harness.player.seekHistory)
            assertEquals(95_000L, harness.player.lastStartPositionMs)
            assertEquals(0, harness.player.prepareCalls)
            assertEquals(Player.STATE_IDLE, harness.player.playbackState)
            assertEquals(95_000L, harness.persistence.positions.last())

            // Out-of-bounds target clamps cleanly against song duration (180_000ms), then seek to 72_000ms.
            harness.engine.seekTo(999_999L)
            testScheduler.advanceUntilIdle()
            assertEquals(180_000L, harness.engine.uiState.value.positionMs)

            harness.engine.seekTo(72_000L)
            testScheduler.advanceUntilIdle()
            assertEquals(72_000L, harness.engine.uiState.value.positionMs)
            assertEquals(72_000L, harness.player.lastStartPositionMs)
            assertEquals(0, harness.player.prepareCalls)

            // Subsequent play() prepares and starts from the sought position (never resets to 0).
            harness.engine.play()
            testScheduler.runCurrent()

            assertEquals(1, harness.player.prepareCalls)
            assertTrue(harness.player.playWhenReady)
            assertTrue(harness.engine.uiState.value.isPlaying)
            assertEquals(72_000L, harness.player.lastStartPositionMs)
            assertEquals(72_000L, harness.engine.uiState.value.positionMs)
        } finally {
            harness.close()
        }
    }

    @Test
    fun seekTo_whilePlayerDetached_updatesUiAndPersistsForLaterAttachAndPlay() = runTest {
        val snapshotA = snapshot(serverA.id, listOf("a1"), currentIndex = 0, positionMs = 10_000L)
        val harness = createHarness(
            scheduler = testScheduler,
            initialServer = serverA,
            emitPlaybackEvents = true,
            onLoad = { _, serverId -> if (serverId == serverA.id) snapshotA else null },
        )
        try {
            // Restore queue while player is still null (service not yet bound).
            testScheduler.advanceUntilIdle()
            assertEquals(10_000L, harness.engine.uiState.value.positionMs)

            harness.engine.seekTo(64_000L)
            testScheduler.advanceUntilIdle()

            assertEquals(64_000L, harness.engine.uiState.value.positionMs)
            assertEquals(64_000L, harness.engine.currentInterpolatedPositionMs())
            assertEquals(64_000L, harness.persistence.positions.last())

            // Attaching player later loads the sought position directly without preparing.
            harness.attachPlayer()
            testScheduler.advanceUntilIdle()

            assertEquals(64_000L, harness.player.lastStartPositionMs)
            assertEquals(0, harness.player.prepareCalls)
            assertEquals(64_000L, harness.engine.uiState.value.positionMs)

            // Detach player, seek again while detached, then press play() before re-attaching.
            harness.engine.detachServicePlayer()
            testScheduler.advanceUntilIdle()

            harness.engine.seekTo(123_000L)
            testScheduler.advanceUntilIdle()
            assertEquals(123_000L, harness.engine.uiState.value.positionMs)
            assertEquals(123_000L, harness.persistence.positions.last())

            harness.engine.play()
            testScheduler.runCurrent()

            // Fresh service player starts with 0 media items -> playInternal loads snapshot at 123_000ms.
            harness.player.proxy.clearMediaItems()
            harness.player.proxy.stop()
            harness.attachPlayer()
            testScheduler.runCurrent()

            assertTrue(harness.player.playWhenReady)
            assertTrue(harness.engine.uiState.value.isPlaying)
            assertEquals(123_000L, harness.player.lastStartPositionMs)
            assertEquals(123_000L, harness.engine.uiState.value.positionMs)
        } finally {
            harness.close()
        }
    }

    @Test
    fun seekTo_whilePausedInStateReady_updatesUiInterpolatorAndGuardsUnseekableStream() = runTest {
        val harness = createHarness(
            scheduler = testScheduler,
            initialServer = serverA,
            emitPlaybackEvents = true,
        )
        try {
            harness.attachPlayer()
            harness.engine.playSongs(listOf(song(serverA.id, "s1")))
            testScheduler.runCurrent()
            assertTrue(harness.engine.uiState.value.isPlaying)
            assertEquals(Player.STATE_READY, harness.player.playbackState)

            harness.engine.pause()
            testScheduler.runCurrent()
            assertFalse(harness.engine.uiState.value.isPlaying)
            assertTrue(harness.player.proxy.isCurrentMediaItemSeekable)

            harness.engine.seekTo(84_000L)
            testScheduler.advanceUntilIdle()

            assertEquals(84_000L, harness.engine.uiState.value.positionMs)
            assertEquals(84_000L, harness.engine.currentInterpolatedPositionMs())
            assertEquals(84_000L, harness.player.lastStartPositionMs)
            assertEquals(84_000L, harness.player.seekHistory.last())
            assertEquals(84_000L, harness.persistence.positions.last())
            assertFalse(harness.engine.uiState.value.isPlaying)

            // Genuinely unseekable STATE_READY stream must still honor isCurrentMediaItemSeekable guard.
            harness.player.isSeekableWhenReady = false
            val seeksBefore = harness.player.seekHistory.size
            harness.engine.seekTo(120_000L)
            testScheduler.advanceUntilIdle()

            assertEquals(seeksBefore, harness.player.seekHistory.size)
            assertEquals(84_000L, harness.engine.uiState.value.positionMs)
        } finally {
            harness.close()
        }
    }

    @Test
    fun seekBy_clampsAndWorksWhenPlayingOrPaused() = runTest {
        val harness = createHarness(
            scheduler = testScheduler,
            initialServer = serverA,
            emitPlaybackEvents = true,
        )
        try {
            harness.attachPlayer()
            harness.engine.playSongs(listOf(song(serverA.id, "s1")))
            testScheduler.runCurrent()

            // Playing: seek forward by 30s from 20s -> 50s
            harness.player.setPosition(20_000L)
            harness.engine.seekBy(30_000L)
            testScheduler.runCurrent()
            assertEquals(50_000L, harness.engine.uiState.value.positionMs)
            assertTrue(harness.engine.uiState.value.isPlaying)

            // Paused: seek backward by 15s -> 35s, then past 0 -> clamped to 0
            harness.engine.pause()
            testScheduler.runCurrent()
            assertFalse(harness.engine.uiState.value.isPlaying)

            harness.engine.seekBy(-15_000L)
            testScheduler.runCurrent()
            assertEquals(35_000L, harness.engine.uiState.value.positionMs)
            assertFalse(harness.engine.uiState.value.isPlaying)

            harness.engine.seekBy(-90_000L)
            testScheduler.runCurrent()
            assertEquals(0L, harness.engine.uiState.value.positionMs)

            // Seeking beyond duration (180_000ms) clamps cleanly to durationMs
            harness.engine.seekBy(500_000L)
            testScheduler.runCurrent()
            assertEquals(180_000L, harness.engine.uiState.value.positionMs)
        } finally {
            harness.close()
        }
    }

    @Test
    fun playPodcastEpisodes_resumesAtInitialPositionWithPodcastSourceContext() = runTest {
        val harness = createHarness(
            scheduler = testScheduler,
            initialServer = serverA,
            emitPlaybackEvents = true,
        )
        try {
            harness.attachPlayer()
            val podcast = Podcast(id = "pod_9", title = "Science Daily")
            val episodes = listOf(song(serverA.id, "ep_1"), song(serverA.id, "ep_2"))

            harness.engine.playPodcastEpisodes(
                podcast = podcast,
                episodes = episodes,
                startIndex = 1,
                initialPositionMs = 64_000L,
            )
            testScheduler.runCurrent()

            val state = harness.engine.uiState.value
            assertEquals("ep_2", state.currentSong?.id)
            assertEquals(64_000L, state.positionMs)
            assertEquals(64_000L, harness.player.lastStartPositionMs)
            assertEquals(QueueSourceType.PODCAST, state.queueSnapshot.sourceContext?.type)
            assertEquals("pod_9", state.queueSnapshot.sourceContext?.sourceId)
            assertFalse(state.isShuffleEnabled)
        } finally {
            harness.close()
        }
    }

    @Test
    fun onAudioOutputStallFallback_rewindsLostBufferedAudioAndGuardsPausedOrStaleEvents() = runTest {
        val harness = createHarness(
            scheduler = testScheduler,
            initialServer = serverA,
            emitPlaybackEvents = true,
        )
        try {
            harness.attachPlayer()
            harness.engine.playSongs(listOf(song(serverA.id, "s1")))
            testScheduler.runCurrent()
            assertTrue(harness.engine.uiState.value.isPlaying)

            // Simulate DefaultAudioSink flushing 1,500 ms of unplayed PCM and jumping to 1,500 ms.
            harness.player.setPosition(1_500L)
            harness.engine.onAudioOutputStallFallback(lostBufferedMs = 1_500L, resumePositionMs = 0L)
            testScheduler.runCurrent()

            assertEquals(listOf(0L), harness.player.seekHistory)
            assertEquals(0L, harness.player.lastStartPositionMs)
            assertEquals(0L, harness.engine.uiState.value.positionMs)

            // Immediate duplicate within cooldown window is ignored.
            harness.player.setPosition(1_500L)
            harness.engine.onAudioOutputStallFallback(lostBufferedMs = 1_500L, resumePositionMs = 0L)
            testScheduler.runCurrent()
            assertEquals(1, harness.player.seekHistory.size)

            // Paused player ignores stall fallback callbacks.
            harness.engine.pause()
            testScheduler.runCurrent()
            harness.player.setPosition(1_500L)
            harness.engine.onAudioOutputStallFallback(lostBufferedMs = 1_500L, resumePositionMs = 0L)
            testScheduler.runCurrent()
            assertEquals(1, harness.player.seekHistory.size)
        } finally {
            harness.close()
        }
    }

    @Test
    fun streamingQualityCeiling_unblocksHiResAndRepreparesPluginTrackPreservingPosition() = runTest {
        val pluginServerId = ServerId.forPlugin("demo-source")
        val pluginServer = ServerConfig(
            id = pluginServerId,
            name = "Demo Plugin",
            kind = ServerKind.PLUGIN,
            primaryUrl = "https://plugin.local/demo-source",
            username = "plugin",
            authMode = AuthMode.OPEN_SUBSONIC_API_KEY,
        )
        val builtMediaItems = mutableListOf<Pair<String, AudioQualityTier?>>()
        val invalidations = mutableListOf<Pair<ServerId?, String?>>()
        val harness = createHarness(
            scheduler = testScheduler,
            initialServer = pluginServer,
            emitPlaybackEvents = true,
            initialSettings = PlaybackSettings(
                wifiProfile = TranscodeProfile.DataSaver,
                streamingQualityCeiling = AudioQualityTier.HI_RES,
            ),
            onPluginQualityCeilingChanged = { sid, songId -> invalidations += sid to songId },
            qualityAwareMediaItemFactory = { item, _, _, qualityTier ->
                builtMediaItems += item.song.id to qualityTier
                MediaItem.Builder().setMediaId(item.queueItemId).build()
            },
        )
        try {
            harness.attachPlayer()
            testScheduler.runCurrent()

            val song1 = song(pluginServerId, "p1")
            val song2 = song(pluginServerId, "p2")
            harness.engine.playSongs(listOf(song1, song2))
            testScheduler.runCurrent()

            assertEquals(
                listOf("p1" to AudioQualityTier.HI_RES, "p2" to AudioQualityTier.HI_RES),
                builtMediaItems,
            )
            assertEquals(AudioQualityTier.HI_RES, harness.engine.uiState.value.streamingQualityCeiling)
            val prepareCallsBeforeSwitch = harness.player.prepareCalls

            // Advance playback position before switching ceiling from Signal Path / Settings.
            harness.player.setPosition(42_500L)
            builtMediaItems.clear()
            invalidations.clear()

            harness.engine.setStreamingQualityCeiling(AudioQualityTier.STANDARD)
            testScheduler.runCurrent()

            assertEquals(listOf(pluginServerId to "p1"), invalidations)
            assertEquals(
                listOf("p1" to AudioQualityTier.STANDARD, "p2" to AudioQualityTier.STANDARD),
                builtMediaItems,
            )
            assertEquals(prepareCallsBeforeSwitch + 1, harness.player.prepareCalls)
            assertEquals(42_500L, harness.player.lastStartPositionMs)
            assertTrue(harness.player.playWhenReady)
            assertEquals(AudioQualityTier.STANDARD, harness.engine.uiState.value.streamingQualityCeiling)

            // Subsonic wifiProfile update must NOT reload active plugin playback.
            val prepareCallsAfterPluginSwitch = harness.player.prepareCalls
            harness.settingsRepo.updateWifiProfile(TranscodeProfile(AudioFormat.FLAC, 0))
            testScheduler.runCurrent()
            assertEquals(prepareCallsAfterPluginSwitch, harness.player.prepareCalls)
        } finally {
            harness.close()
        }
    }

    @Test
    fun subsonicActiveProfileChange_repreparesSubsonicTrackButPluginCeilingChangeDoesNot() = runTest {
        val builtProfiles = mutableListOf<TranscodeProfile>()
        val harness = createHarness(
            scheduler = testScheduler,
            initialServer = serverA,
            emitPlaybackEvents = true,
            initialSettings = PlaybackSettings(
                wifiProfile = TranscodeProfile.WiFiDefault,
                cellularProfile = TranscodeProfile.DataSaver,
                streamingQualityCeiling = AudioQualityTier.HI_RES,
            ),
            qualityAwareMediaItemFactory = { item, profile, _, qualityTier ->
                assertNull(qualityTier)
                builtProfiles += profile
                MediaItem.Builder().setMediaId(item.queueItemId).build()
            },
        )
        try {
            harness.attachPlayer()
            testScheduler.runCurrent()

            harness.engine.playSongs(listOf(song(serverA.id, "s1")))
            testScheduler.runCurrent()
            harness.player.setPosition(30_000L)
            val initialPrepares = harness.player.prepareCalls

            // Changing plugin streamingQualityCeiling must not disturb Subsonic playback.
            harness.engine.setStreamingQualityCeiling(AudioQualityTier.LOW)
            testScheduler.runCurrent()
            assertEquals(initialPrepares, harness.player.prepareCalls)
            assertEquals(AudioQualityTier.LOW, harness.engine.uiState.value.streamingQualityCeiling)

            // Changing inactive cellularProfile while unmetered must not disturb Wi-Fi playback.
            harness.settingsRepo.updateCellularProfile(TranscodeProfile(AudioFormat.MP3, 192))
            testScheduler.runCurrent()
            assertEquals(initialPrepares, harness.player.prepareCalls)

            // Changing active wifiProfile seamlessly reprepares Subsonic track preserving position.
            builtProfiles.clear()
            val newWifiProfile = TranscodeProfile(AudioFormat.OPUS, 160)
            harness.settingsRepo.updateWifiProfile(newWifiProfile)
            testScheduler.runCurrent()

            assertEquals(initialPrepares + 1, harness.player.prepareCalls)
            assertEquals(30_000L, harness.player.lastStartPositionMs)
            assertEquals(listOf(newWifiProfile), builtProfiles)
        } finally {
            harness.close()
        }
    }

    @Test
    fun drm6002RetryRebuildsCurrentItemOnlyPreservesPlayIntentAndIsolatesTrackSwitchAndNetworkSwitch() = runTest {
        val pluginServerId = ServerId.forPlugin("drm_test_plugin")
        val retriedSongs = mutableListOf<Pair<ServerId, String>>()
        val networkSwitchCount = mutableListOf<Unit>()
        val harness = createHarness(
            scheduler = testScheduler,
            initialServer = null,
            emitPlaybackEvents = true,
            onPluginRetryCurrentTrack = { sid, songId -> retriedSongs += sid to songId },
            onNetworkSwitched = { networkSwitchCount += Unit },
        )
        try {
            harness.attachPlayer()
            testScheduler.runCurrent()

            val song1 = song(pluginServerId, "s1")
            val song2 = song(pluginServerId, "s2")
            harness.engine.playSongs(listOf(song1, song2), startIndex = 0)
            testScheduler.runCurrent()
            val item1Id = harness.engine.uiState.value.queueSnapshot.items[0].queueItemId
            val item2Id = harness.engine.uiState.value.queueSnapshot.items[1].queueItemId

            // 1. Report 6002 timeout on current track -> leaves buffering, shows 6002 message, keeps queue intact
            val drm6002 = rendererPlaybackError(
                periodUid = 0,
                cause = DrmCallbackStageException(
                    phase = DrmRequestPhase.PROVISIONING,
                    networkStage = DrmNetworkStage.TLS,
                    attempt = 2,
                    elapsedMs = 8_500L,
                    rootCauseName = "SocketTimeoutException",
                    cause = java.net.SocketTimeoutException("Read timed out"),
                ),
                errorCode = PlaybackException.ERROR_CODE_DRM_PROVISIONING_FAILED,
                type = ExoPlaybackException.TYPE_SOURCE,
            )
            harness.player.reportError(drm6002)
            testScheduler.runCurrent()

            val errState = harness.engine.uiState.value
            assertFalse("6002 must leave buffering state", errState.isBuffering)
            assertFalse("6002 must stop playing state", errState.isPlaying)
            assertTrue("Expected 6002 error message", errState.errorMessage.orEmpty().contains("6002"))

            // 2. Explicit Retry rebuilds ONLY current index 0, preserves play intent, clears error, calls forceRefresh hook
            val preparesBeforeRetry = harness.player.prepareCalls
            val setMediaItemsBeforeRetry = harness.player.setMediaItemsCalls
            harness.engine.retryCurrentPlayback()
            testScheduler.runCurrent()

            assertNull("Retry must clear error banner", harness.engine.uiState.value.errorMessage)
            assertTrue("Retry must preserve play intent", harness.player.playWhenReady)
            assertEquals(preparesBeforeRetry + 1, harness.player.prepareCalls)
            assertEquals("Retry should replace only current item, not whole queue", setMediaItemsBeforeRetry, harness.player.setMediaItemsCalls)
            assertEquals(listOf(0), harness.player.replaceMediaItemHistory.map { it.first })
            assertEquals(listOf(item1Id, item2Id), harness.player.currentMediaIds)
            assertEquals(listOf(pluginServerId to "s1"), retriedSongs)

            // 3. Stale 6002 from outgoing track after switching to track 2 must NOT pollute track 2
            harness.engine.skipToNext()
            testScheduler.runCurrent()
            assertEquals(item2Id, harness.engine.uiState.value.queueSnapshot.currentItem?.queueItemId)
            val staleErrorFromPeriod0 = rendererPlaybackError(
                periodUid = 0,
                cause = java.io.IOException("stale 6002"),
                errorCode = PlaybackException.ERROR_CODE_DRM_PROVISIONING_FAILED,
                type = ExoPlaybackException.TYPE_SOURCE,
            )
            harness.player.reportError(staleErrorFromPeriod0)
            testScheduler.runCurrent()
            assertNull("Stale 6002 from previous track must not overwrite current track error", harness.engine.uiState.value.errorMessage)

            // 4. Close (detach) & reopen (attach) followed by play() cleanly recovers
            val drm6002Track2 = rendererPlaybackError(
                periodUid = 1,
                cause = DrmCallbackStageException(
                    phase = DrmRequestPhase.PROVISIONING,
                    networkStage = DrmNetworkStage.TLS,
                    attempt = 2,
                    elapsedMs = 8_500L,
                    rootCauseName = "SocketTimeoutException",
                    cause = java.net.SocketTimeoutException("Read timed out"),
                ),
                errorCode = PlaybackException.ERROR_CODE_DRM_PROVISIONING_FAILED,
                type = ExoPlaybackException.TYPE_SOURCE,
            )
            harness.player.reportError(drm6002Track2)
            testScheduler.runCurrent()
            assertNotNull(harness.engine.uiState.value.errorMessage)
            harness.engine.detachServicePlayer()
            testScheduler.runCurrent()
            harness.attachPlayer()
            testScheduler.runCurrent()
            harness.engine.play()
            testScheduler.runCurrent()
            assertNull("Play after reopen must clear stale error", harness.engine.uiState.value.errorMessage)
            assertTrue(harness.player.playWhenReady)

            // 5. Network switch triggers connection pool eviction callback
            harness.networkPolicy.triggerNetworkSwitch()
            testScheduler.runCurrent()
            assertEquals(1, networkSwitchCount.size)
        } finally {
            harness.close()
        }
    }

    @Test
    fun adaptiveUrl403PerformsSingleCurrentItemRebuildWhileDrmLicense403NeverTriggersUrlRebuild() = runTest {
        val pluginServerId = ServerId.forPlugin("hls_test_plugin")
        val retriedSongs = mutableListOf<Pair<ServerId, String>>()
        val harness = createHarness(
            scheduler = testScheduler,
            initialServer = null,
            emitPlaybackEvents = true,
            onPluginRetryCurrentTrack = { sid, songId -> retriedSongs += sid to songId },
        )
        try {
            harness.attachPlayer()
            testScheduler.runCurrent()
            harness.engine.playSongs(listOf(song(pluginServerId, "hls-1")), startIndex = 0)
            testScheduler.runCurrent()
            harness.player.setPosition(42_000L)

            val hls403 = rendererPlaybackError(
                periodUid = 0,
                cause = AdaptiveMediaUrlExpiredException(
                    streamFormat = com.amplayer.navidrome.core.source.StreamMediaFormat.HLS,
                    responseCode = 403,
                    cause = androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException(
                        403,
                        "Forbidden",
                        java.io.IOException("expired"),
                        emptyMap(),
                        androidx.media3.datasource.DataSpec(android.net.TestStringUri("https://cdn.example.com/seg1.m4s")),
                        ByteArray(0),
                    ),
                ),
                errorCode = PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
                type = ExoPlaybackException.TYPE_SOURCE,
            )

            // First 403 triggers single rebuild preserving position and play intent
            harness.player.reportError(hls403)
            testScheduler.runCurrent()
            assertEquals(1, retriedSongs.size)
            assertEquals(1, harness.player.replaceMediaItemHistory.size)
            assertEquals(42_000L, harness.player.lastStartPositionMs)
            assertNull(harness.engine.uiState.value.errorMessage)

            // Second consecutive 403 on same item must NOT loop — surfaces error cleanly
            harness.player.reportError(hls403)
            testScheduler.runCurrent()
            assertEquals(1, retriedSongs.size)
            assertNotNull(harness.engine.uiState.value.errorMessage)

            // DRM license 403 on fresh track must NEVER trigger adaptive URL rebuild
            harness.engine.playSongs(listOf(song(pluginServerId, "hls-drm-2")), startIndex = 0)
            testScheduler.runCurrent()
            retriedSongs.clear()
            val drm403 = rendererPlaybackError(
                periodUid = 0,
                cause = DrmCallbackStageException(
                    phase = DrmRequestPhase.LICENSE,
                    networkStage = DrmNetworkStage.HTTP,
                    attempt = 1,
                    elapsedMs = 100L,
                    httpStatusCode = 403,
                    rootCauseName = "HttpStatusException",
                ),
                errorCode = PlaybackException.ERROR_CODE_DRM_LICENSE_ACQUISITION_FAILED,
                type = ExoPlaybackException.TYPE_SOURCE,
            )
            harness.player.reportError(drm403)
            testScheduler.runCurrent()
            assertEquals("DRM license 403 must never trigger HLS URL refresh", 0, retriedSongs.size)
            assertTrue(harness.engine.uiState.value.errorMessage.orEmpty().contains("6004"))
        } finally {
            harness.close()
        }
    }

    @Test
    fun compatibleAudioFallback_zeroSelectedAudioTracksRunsTwoStepsThenStopsCleanlyWithLocalizedError() = runTest {
        data class FallbackCall(
            val serverId: ServerId,
            val songId: String,
            val excludeCodecs: List<String>,
            val qualityOverride: AudioQualityTier?,
        )
        val pluginServerId = ServerId.forPlugin("compat_fallback_plugin")
        val fallbackCalls = mutableListOf<FallbackCall>()
        val builtQualities = mutableListOf<Pair<String, AudioQualityTier?>>()
        val localizedUnsupportedCodecError = "Localized unsupported encrypted codec message"
        val harness = createHarness(
            scheduler = testScheduler,
            initialServer = null,
            emitPlaybackEvents = true,
            initialSettings = PlaybackSettings(streamingQualityCeiling = AudioQualityTier.LOSSLESS),
            qualityAwareMediaItemFactory = { item, _, _, quality ->
                builtQualities += item.song.id to quality
                MediaItem.Builder().setMediaId(item.queueItemId).build()
            },
            resolveString = { resId, _ ->
                if (resId == R.string.playback_error_audio_codec_unsupported) {
                    localizedUnsupportedCodecError
                } else {
                    ""
                }
            },
            onPluginCompatibleFallback = { sid, songId, excludeCodecs, qualityOverride ->
                fallbackCalls += FallbackCall(sid, songId, excludeCodecs, qualityOverride)
            },
        )
        try {
            harness.attachPlayer()
            testScheduler.runCurrent()

            val song1 = song(pluginServerId, "s1")
            val song2 = song(pluginServerId, "s2")
            harness.engine.playSongs(listOf(song1, song2), startIndex = 0)
            testScheduler.runCurrent()
            harness.player.setPosition(28_000L)
            val setMediaItemsBefore = harness.player.setMediaItemsCalls
            val preparesBefore = harness.player.prepareCalls

            val dolbyUnselectedTracks = Tracks(
                listOf(
                    Tracks.Group(
                        TrackGroup(Format.Builder().setSampleMimeType("audio/eac3-joc").build()),
                        false,
                        intArrayOf(C.FORMAT_UNSUPPORTED_SUBTYPE),
                        booleanArrayOf(false),
                    ),
                ),
            )

            // Step 1: 0 selected audio tracks triggers codec exclusion at same quality tier.
            // Duplicate callback before rebuild coroutine runs must be ignored rather than jumping to Step 2.
            harness.player.reportTracks(dolbyUnselectedTracks)
            harness.player.reportTracks(dolbyUnselectedTracks)
            testScheduler.runCurrent()

            assertEquals(1, fallbackCalls.size)
            assertEquals(
                FallbackCall(
                    serverId = pluginServerId,
                    songId = "s1",
                    excludeCodecs = listOf("audio/eac3-joc", "audio/eac3", "audio/ac3"),
                    qualityOverride = null,
                ),
                fallbackCalls[0],
            )
            assertEquals("Must replace only current item, not whole queue", setMediaItemsBefore, harness.player.setMediaItemsCalls)
            assertEquals(listOf(0), harness.player.replaceMediaItemHistory.map { it.first })
            assertEquals(preparesBefore + 1, harness.player.prepareCalls)
            assertEquals(28_000L, harness.player.lastStartPositionMs)
            assertTrue(harness.player.playWhenReady)
            assertNull(harness.engine.uiState.value.errorMessage)

            // Step 2: plugin still returned an unselected audio track on LOSSLESS -> retry with HIGH override.
            val alacUnselectedTracks = Tracks(
                listOf(
                    Tracks.Group(
                        TrackGroup(Format.Builder().setSampleMimeType("audio/alac").build()),
                        false,
                        intArrayOf(C.FORMAT_UNSUPPORTED_SUBTYPE),
                        booleanArrayOf(false),
                    ),
                ),
            )
            harness.player.reportTracks(alacUnselectedTracks)
            testScheduler.runCurrent()

            assertEquals(2, fallbackCalls.size)
            assertEquals(
                FallbackCall(
                    serverId = pluginServerId,
                    songId = "s1",
                    excludeCodecs = listOf("audio/eac3-joc", "audio/eac3", "audio/ac3", "audio/alac"),
                    qualityOverride = AudioQualityTier.HIGH,
                ),
                fallbackCalls[1],
            )
            assertEquals("s1" to AudioQualityTier.HIGH, builtQualities.last())
            assertEquals(2, harness.player.replaceMediaItemHistory.size)
            assertEquals(28_000L, harness.player.lastStartPositionMs)
            assertTrue(harness.player.playWhenReady)
            assertNull(harness.engine.uiState.value.errorMessage)

            // Exhausted: still 0 selected audio tracks -> MUST stop cleanly (no silent scrubber) and show localized error.
            val stopsBeforeExhausted = harness.player.stopCalls
            harness.player.reportTracks(alacUnselectedTracks)
            testScheduler.runCurrent()

            assertEquals("Bounded fallback must stop after Step 2", 2, fallbackCalls.size)
            assertEquals(stopsBeforeExhausted + 1, harness.player.stopCalls)
            assertEquals(Player.STATE_IDLE, harness.player.playbackState)
            assertFalse(harness.player.playWhenReady)
            assertFalse(harness.engine.uiState.value.isPlaying)
            assertFalse(harness.engine.uiState.value.isBuffering)
            assertEquals(localizedUnsupportedCodecError, harness.engine.uiState.value.errorMessage)

            // Manual retryCurrentPlayback() resets fallback state cleanly so a subsequent failure gets Step 1 again.
            harness.engine.retryCurrentPlayback()
            testScheduler.runCurrent()
            assertNull(harness.engine.uiState.value.errorMessage)
            harness.player.reportTracks(dolbyUnselectedTracks)
            testScheduler.runCurrent()
            assertEquals(3, fallbackCalls.size)
            assertNull(fallbackCalls[2].qualityOverride)
            assertEquals(listOf("audio/eac3-joc", "audio/eac3", "audio/ac3"), fallbackCalls[2].excludeCodecs)

            // Switching tracks resets fallback state cleanly for the new track.
            harness.engine.skipToNext()
            testScheduler.runCurrent()
            harness.player.reportTracks(dolbyUnselectedTracks)
            testScheduler.runCurrent()
            assertEquals(4, fallbackCalls.size)
            assertEquals("s2", fallbackCalls[3].songId)
            assertNull(fallbackCalls[3].qualityOverride)
        } finally {
            harness.close()
        }
    }

    @Test
    fun compatibleAudioFallback_skipsQualityDowngradeStepWhenCeilingIsAlreadyHighOrLower() = runTest {
        val pluginServerId = ServerId.forPlugin("compat_high_ceiling_plugin")
        val qualityOverrides = mutableListOf<AudioQualityTier?>()
        val harness = createHarness(
            scheduler = testScheduler,
            initialServer = null,
            emitPlaybackEvents = true,
            initialSettings = PlaybackSettings(streamingQualityCeiling = AudioQualityTier.HIGH),
            onPluginCompatibleFallback = { _, _, _, qualityOverride ->
                qualityOverrides += qualityOverride
            },
        )
        try {
            harness.attachPlayer()
            testScheduler.runCurrent()

            harness.engine.playSongs(listOf(song(pluginServerId, "s1")), startIndex = 0)
            testScheduler.runCurrent()

            val unselectedAudio = Tracks(
                listOf(
                    Tracks.Group(
                        TrackGroup(Format.Builder().setSampleMimeType("audio/eac3-joc").build()),
                        false,
                        intArrayOf(C.FORMAT_UNSUPPORTED_SUBTYPE),
                        booleanArrayOf(false),
                    ),
                ),
            )

            // Step 1 executes at current tier.
            harness.player.reportTracks(unselectedAudio)
            testScheduler.runCurrent()
            assertEquals(listOf<AudioQualityTier?>(null), qualityOverrides)
            assertNull(harness.engine.uiState.value.errorMessage)

            // Second 0-audio-track event at HIGH ceiling skips Step 2 and stops cleanly with error.
            val stopsBefore = harness.player.stopCalls
            harness.player.reportTracks(unselectedAudio)
            testScheduler.runCurrent()
            assertEquals(1, qualityOverrides.size)
            assertEquals(stopsBefore + 1, harness.player.stopCalls)
            assertEquals(Player.STATE_IDLE, harness.player.playbackState)
            assertEquals(
                AudioOutputFallbackCoordinator.FALLBACK_AUDIO_CODEC_UNSUPPORTED_MESSAGE,
                harness.engine.uiState.value.errorMessage,
            )
        } finally {
            harness.close()
        }
    }

    @Test
    fun compatibleAudioFallback_encryptedDecoderErrorTriggersFallbackWhileDrm6002And6005NeverDo() = runTest {
        val pluginServerId = ServerId.forPlugin("compat_decoder_plugin")
        val fallbackCalls = mutableListOf<Triple<String, List<String>, AudioQualityTier?>>()
        val harness = createHarness(
            scheduler = testScheduler,
            initialServer = null,
            emitPlaybackEvents = true,
            initialSettings = PlaybackSettings(streamingQualityCeiling = AudioQualityTier.LOSSLESS),
            onPluginCompatibleFallback = { _, songId, excludeCodecs, qualityOverride ->
                fallbackCalls += Triple(songId, excludeCodecs, qualityOverride)
            },
        )
        try {
            harness.attachPlayer()
            testScheduler.runCurrent()

            harness.engine.playSongs(listOf(song(pluginServerId, "enc-1")), startIndex = 0)
            testScheduler.runCurrent()
            harness.player.setPosition(15_000L)

            val encryptedAlacFormat = Format.Builder()
                .setSampleMimeType("audio/alac")
                .setCryptoType(C.CRYPTO_TYPE_FRAMEWORK)
                .build()
            val encryptedDecodeError = rendererPlaybackError(
                periodUid = 0,
                cause = IllegalStateException("secure decoder failed"),
                errorCode = PlaybackException.ERROR_CODE_DECODING_FAILED,
                type = ExoPlaybackException.TYPE_RENDERER,
                rendererName = MEDIA_CODEC_AUDIO_RENDERER,
                format = encryptedAlacFormat,
            )
            harness.player.reportError(encryptedDecodeError)
            testScheduler.runCurrent()

            assertEquals(1, fallbackCalls.size)
            assertEquals(Triple("enc-1", listOf("audio/alac"), null), fallbackCalls[0])
            assertEquals(15_000L, harness.player.lastStartPositionMs)
            assertNull(harness.engine.uiState.value.errorMessage)

            // DRM 6002 provisioning failure must NEVER trigger compatible fallback.
            harness.engine.playSongs(listOf(song(pluginServerId, "drm-6002")), startIndex = 0)
            testScheduler.runCurrent()
            fallbackCalls.clear()
            val drm6002 = rendererPlaybackError(
                periodUid = 0,
                cause = DrmCallbackStageException(
                    phase = DrmRequestPhase.PROVISIONING,
                    networkStage = DrmNetworkStage.HTTP,
                    attempt = 1,
                    elapsedMs = 300L,
                    rootCauseName = "IOException",
                ),
                errorCode = PlaybackException.ERROR_CODE_DRM_PROVISIONING_FAILED,
                type = ExoPlaybackException.TYPE_SOURCE,
            )
            harness.player.reportError(drm6002)
            testScheduler.runCurrent()
            assertTrue("6002 must never trigger compatible fallback", fallbackCalls.isEmpty())
            assertTrue(harness.engine.uiState.value.errorMessage.orEmpty().contains("6002"))

            // DRM 6005 disallowed operation must NEVER trigger compatible fallback.
            harness.engine.playSongs(listOf(song(pluginServerId, "drm-6005")), startIndex = 0)
            testScheduler.runCurrent()
            fallbackCalls.clear()
            val drm6005 = rendererPlaybackError(
                periodUid = 0,
                cause = java.io.IOException("disallowed"),
                errorCode = PlaybackException.ERROR_CODE_DRM_DISALLOWED_OPERATION,
                type = ExoPlaybackException.TYPE_SOURCE,
            )
            harness.player.reportError(drm6005)
            testScheduler.runCurrent()
            assertTrue("6005 must never trigger compatible fallback", fallbackCalls.isEmpty())
            assertTrue(harness.engine.uiState.value.errorMessage.orEmpty().contains("6005"))
        } finally {
            harness.close()
        }
    }

    @Test
    fun compatibleAudioFallback_ignoresNonPluginTracksSelectedAudioEmptyTracksAndDisabledAudio() = runTest {
        val pluginServerId = ServerId.forPlugin("compat_guard_plugin")
        val fallbackCalls = mutableListOf<String>()
        val harness = createHarness(
            scheduler = testScheduler,
            initialServer = serverA,
            emitPlaybackEvents = true,
            onPluginCompatibleFallback = { _, songId, _, _ -> fallbackCalls += songId },
        )
        try {
            harness.attachPlayer()
            testScheduler.runCurrent()

            val unselectedDolby = Tracks(
                listOf(
                    Tracks.Group(
                        TrackGroup(Format.Builder().setSampleMimeType("audio/eac3-joc").build()),
                        false,
                        intArrayOf(C.FORMAT_UNSUPPORTED_SUBTYPE),
                        booleanArrayOf(false),
                    ),
                ),
            )

            // 1. Non-plugin Subsonic track must never trigger plugin compatible fallback.
            harness.engine.playSongs(listOf(song(serverA.id, "sub-1")), startIndex = 0)
            testScheduler.runCurrent()
            harness.player.reportTracks(unselectedDolby)
            testScheduler.runCurrent()
            assertTrue(fallbackCalls.isEmpty())
            assertNull(harness.engine.uiState.value.errorMessage)

            // 2. Plugin track with a selected audio track plays normally with zero fallback.
            harness.engine.playSongs(listOf(song(pluginServerId, "plug-1")), startIndex = 0)
            testScheduler.runCurrent()
            val selectedAac = Tracks(
                listOf(
                    Tracks.Group(
                        TrackGroup(Format.Builder().setSampleMimeType("audio/mp4a-latm").build()),
                        false,
                        intArrayOf(C.FORMAT_HANDLED),
                        booleanArrayOf(true),
                    ),
                ),
            )
            harness.player.reportTracks(selectedAac)
            harness.player.reportTracks(Tracks.EMPTY)
            testScheduler.runCurrent()
            assertTrue(fallbackCalls.isEmpty())
            assertNull(harness.engine.uiState.value.errorMessage)

            // 3. Explicitly disabled audio track type does NOT trigger compatible fallback.
            harness.player.trackSelectionParameters = TrackSelectionParameters.Builder()
                .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
                .build()
            harness.player.reportTracks(unselectedDolby)
            testScheduler.runCurrent()
            assertTrue(fallbackCalls.isEmpty())
            assertNull(harness.engine.uiState.value.errorMessage)
        } finally {
            harness.close()
        }
    }

    @Test
    fun compatibleAudioFallback_ignoresTransientBufferingAndSupportedUnselectedAudioThenCatchesUnsupportedOnReady() = runTest {
        val pluginServerId = ServerId.forPlugin("compat_transient_guard_plugin")
        val fallbackCalls = mutableListOf<Pair<String, List<String>>>()
        val harness = createHarness(
            scheduler = testScheduler,
            initialServer = null,
            emitPlaybackEvents = true,
            initialSettings = PlaybackSettings(streamingQualityCeiling = AudioQualityTier.LOSSLESS),
            onPluginCompatibleFallback = { _, songId, excludeCodecs, _ ->
                fallbackCalls += songId to excludeCodecs
            },
        )
        try {
            harness.attachPlayer()
            testScheduler.runCurrent()

            harness.engine.playSongs(listOf(song(pluginServerId, "s-transient")), startIndex = 0)
            testScheduler.runCurrent()

            // 1. Transient unselected AAC whose renderer reports FORMAT_HANDLED (isTrackSupported == true)
            //    must NEVER trigger compatible fallback or exclude audio/mp4a-latm even in STATE_READY.
            val transientSupportedAac = Tracks(
                listOf(
                    Tracks.Group(
                        TrackGroup(Format.Builder().setSampleMimeType("audio/mp4a-latm").build()),
                        false,
                        intArrayOf(C.FORMAT_HANDLED),
                        booleanArrayOf(false),
                    ),
                ),
            )
            harness.player.reportTracks(transientSupportedAac)
            testScheduler.runCurrent()
            assertTrue("Supported unselected AAC must never trigger fallback", fallbackCalls.isEmpty())
            assertNull(harness.engine.uiState.value.errorMessage)

            // 2. Unsupported audio reported during STATE_BUFFERING must NOT fire prematurely
            //    while HLS/DRM prepare is still settling.
            val unsupportedDolby = Tracks(
                listOf(
                    Tracks.Group(
                        TrackGroup(Format.Builder().setSampleMimeType("audio/eac3-joc").build()),
                        false,
                        intArrayOf(C.FORMAT_UNSUPPORTED_SUBTYPE),
                        booleanArrayOf(false),
                    ),
                ),
            )
            harness.player.setPlaybackStateForTest(Player.STATE_BUFFERING)
            harness.player.reportTracks(unsupportedDolby)
            testScheduler.runCurrent()
            assertTrue("Must not trigger fallback during STATE_BUFFERING", fallbackCalls.isEmpty())

            // 3. The instant STATE_READY arrives with all audio tracks unsupported, fallback fires!
            harness.player.setPlaybackStateForTest(Player.STATE_READY)
            testScheduler.runCurrent()
            assertEquals(1, fallbackCalls.size)
            assertEquals(
                "s-transient" to listOf("audio/eac3-joc", "audio/eac3", "audio/ac3"),
                fallbackCalls[0],
            )
        } finally {
            harness.close()
        }
    }

    @Test
    fun perPodcastSpeed_toggleFirstAndAdjustFirstBedtimeFlowsAndTrackTransitions() = runTest {
        val pluginServer = serverConfig("plugin:bedtime_fm")
        val epA1 = podcastSong(pluginServer.id, episodeId = "a1", podcastId = "pod_a", podcastTitle = "Sleep Cast")
        val epA2 = podcastSong(pluginServer.id, episodeId = "a2", podcastId = "pod_a", podcastTitle = "Sleep Cast")
        val epB1 = podcastSong(pluginServer.id, episodeId = "b1", podcastId = "pod_b", podcastTitle = "Tech Daily")
        val regularSong = song(pluginServer.id, "music_1")

        val harness = createHarness(
            scheduler = testScheduler,
            initialServer = pluginServer,
            initialSettings = PlaybackSettings(playbackSpeed = 1.0f),
        )
        var routingInvalidations = 0
        harness.engine.onOutputBackendConfigChanged = { routingInvalidations++ }
        try {
            harness.attachPlayer()
            testScheduler.advanceUntilIdle()

            // 1. Toggle-first bedtime flow on Podcast A: toggle ON while at 1.0x -> switch stays ON -> drag to 0.85x
            harness.engine.playSongs(listOf(epA1, regularSong, epB1, epA2), startIndex = 0)
            testScheduler.advanceUntilIdle()
            assertEquals(1.0f, harness.engine.uiState.value.playbackSpeed, 1e-4f)
            assertFalse(harness.engine.uiState.value.isPodcastOnlySpeedEnabled)

            harness.engine.setPodcastOnlyPlaybackSpeedEnabled(true)
            testScheduler.advanceUntilIdle()
            assertTrue(harness.engine.uiState.value.isPodcastOnlySpeedEnabled)
            assertEquals(1.0f, harness.engine.uiState.value.playbackSpeed, 1e-4f)

            harness.engine.setPlaybackSpeed(0.85f)
            testScheduler.advanceUntilIdle()
            assertEquals(0.85f, harness.engine.uiState.value.playbackSpeed, 1e-4f)
            assertEquals(0.85f, harness.player.playbackParameters.speed, 1e-4f)
            assertEquals(0.85f, harness.engine.currentEffectivePlaybackSpeed, 1e-4f)
            assertEquals(1.0f, harness.settingsRepo.current.playbackSpeed, 1e-4f)
            assertEquals(0.85f, harness.settingsRepo.current.perPodcastPlaybackSpeeds[resolvePodcastSpeedKey(epA1)!!]!!, 1e-4f)

            // 2. Track transitions: Podcast A (0.85x) -> Song (1.0x, routing invalidated) -> Podcast A (0.85x) -> Podcast B (1.0x) -> Podcast A ep2 (0.85x)
            val invalidationsBeforeSong = routingInvalidations
            harness.engine.skipToQueueIndex(1) // regularSong
            testScheduler.advanceUntilIdle()
            assertEquals(1.0f, harness.engine.uiState.value.playbackSpeed, 1e-4f)
            assertFalse(harness.engine.uiState.value.isPodcastOnlySpeedEnabled)
            assertEquals(1.0f, harness.player.playbackParameters.speed, 1e-4f)
            assertEquals(1.0f, harness.engine.currentEffectivePlaybackSpeed, 1e-4f)
            assertTrue("Switching from 0.85x podcast to 1.0x song must invalidate routing", routingInvalidations > invalidationsBeforeSong)

            val invalidationsBeforePodA = routingInvalidations
            harness.engine.skipToQueueIndex(0) // epA1
            testScheduler.advanceUntilIdle()
            assertEquals(0.85f, harness.engine.uiState.value.playbackSpeed, 1e-4f)
            assertTrue(harness.engine.uiState.value.isPodcastOnlySpeedEnabled)
            assertEquals(0.85f, harness.player.playbackParameters.speed, 1e-4f)
            assertTrue("Switching from 1.0x song to 0.85x podcast must invalidate routing", routingInvalidations > invalidationsBeforePodA)

            // Podcast B has no override -> reverts to global 1.0x
            harness.engine.skipToQueueIndex(2) // epB1
            testScheduler.advanceUntilIdle()
            assertEquals(1.0f, harness.engine.uiState.value.playbackSpeed, 1e-4f)
            assertFalse(harness.engine.uiState.value.isPodcastOnlySpeedEnabled)
            assertEquals(1.0f, harness.player.playbackParameters.speed, 1e-4f)

            // 3. Adjust-first-then-toggle-ON bedtime flow on Podcast B: adjust 1.25 -> 1.5 -> toggle ON -> restores global 1.0x!
            harness.engine.setPlaybackSpeed(1.25f)
            harness.engine.setPlaybackSpeed(1.5f)
            harness.engine.setPodcastOnlyPlaybackSpeedEnabled(true)
            testScheduler.advanceUntilIdle()
            assertTrue(harness.engine.uiState.value.isPodcastOnlySpeedEnabled)
            assertEquals(1.5f, harness.engine.uiState.value.playbackSpeed, 1e-4f)
            assertEquals(1.5f, harness.player.playbackParameters.speed, 1e-4f)
            assertEquals(1.0f, harness.settingsRepo.current.playbackSpeed, 1e-4f)
            assertEquals(1.5f, harness.settingsRepo.current.perPodcastPlaybackSpeeds[resolvePodcastSpeedKey(epB1)!!]!!, 1e-4f)

            // 4. Next episode of Podcast A keeps Podcast A's 0.85x override (and does NOT change routing since both != 1.0x)
            val invalidationsBeforeEpA2 = routingInvalidations
            harness.engine.skipToQueueIndex(3) // epA2
            testScheduler.advanceUntilIdle()
            assertEquals(0.85f, harness.engine.uiState.value.playbackSpeed, 1e-4f)
            assertTrue(harness.engine.uiState.value.isPodcastOnlySpeedEnabled)
            assertEquals(0.85f, harness.player.playbackParameters.speed, 1e-4f)
            assertEquals(invalidationsBeforeEpA2, routingInvalidations)

            // 5. Toggle OFF on Podcast A reverts to global 1.0x and clears override
            harness.engine.setPodcastOnlyPlaybackSpeedEnabled(false)
            testScheduler.advanceUntilIdle()
            assertFalse(harness.engine.uiState.value.isPodcastOnlySpeedEnabled)
            assertEquals(1.0f, harness.engine.uiState.value.playbackSpeed, 1e-4f)
            assertEquals(1.0f, harness.player.playbackParameters.speed, 1e-4f)
            assertFalse(resolvePodcastSpeedKey(epA1)!! in harness.settingsRepo.current.perPodcastPlaybackSpeeds)
            // Podcast B override remains untouched
            assertEquals(1.5f, harness.settingsRepo.current.perPodcastPlaybackSpeeds[resolvePodcastSpeedKey(epB1)!!]!!, 1e-4f)
        } finally {
            harness.close()
        }
    }

    @Test
    fun perPodcastSpeed_adjustThenSwitchToSongAndReturn_doesNotRevertGlobalOnToggleOn() = runTest {
        val pluginServer = serverConfig("plugin:bedtime_fm")
        val epA = podcastSong(pluginServer.id, episodeId = "a1", podcastId = "pod_a", podcastTitle = "Sleep Cast")
        val regularSong = song(pluginServer.id, "music_1")
        val harness = createHarness(
            scheduler = testScheduler,
            initialServer = pluginServer,
            initialSettings = PlaybackSettings(playbackSpeed = 1.0f),
        )
        try {
            harness.attachPlayer()
            testScheduler.advanceUntilIdle()

            harness.engine.playSongs(listOf(epA, regularSong), startIndex = 0)
            testScheduler.advanceUntilIdle()

            // Adjust speed while toggle is OFF, then leave to play a regular song at 1.25x
            harness.engine.setPlaybackSpeed(1.25f)
            testScheduler.advanceUntilIdle()
            harness.engine.skipToQueueIndex(1)
            testScheduler.advanceUntilIdle()
            assertEquals(1.25f, harness.player.playbackParameters.speed, 1e-4f)

            // Return to podcast A and turn toggle ON -> global stays 1.25x (was already used on regular song)
            harness.engine.skipToQueueIndex(0)
            testScheduler.advanceUntilIdle()
            harness.engine.setPodcastOnlyPlaybackSpeedEnabled(true)
            testScheduler.advanceUntilIdle()

            assertTrue(harness.engine.uiState.value.isPodcastOnlySpeedEnabled)
            assertEquals(1.25f, harness.settingsRepo.current.playbackSpeed, 1e-4f)
            assertEquals(1.25f, harness.settingsRepo.current.perPodcastPlaybackSpeeds[resolvePodcastSpeedKey(epA)!!]!!, 1e-4f)
        } finally {
            harness.close()
        }
    }

    @Test
    fun perPodcastSpeed_coldStartQueueRestore_appliesPodcastOverrideToPlayerAndUiState() = runTest {
        val pluginServer = serverConfig("plugin:bedtime_fm")
        val epA = podcastSong(pluginServer.id, episodeId = "a1", podcastId = "pod_a", podcastTitle = "Sleep Cast")
        val keyA = resolvePodcastSpeedKey(epA)!!
        val persisted = PlaybackQueueSnapshot(
            items = persistentListOf(
                PlaybackQueueItem("q0", epA, QueueSection.CURRENT, 0, 1_700_000_000_000L),
            ),
            currentIndex = 0,
            positionMs = 42_000L,
            sourceContext = QueueSourceContext(title = "Sleep Cast", type = QueueSourceType.PODCAST, sourceId = "pod_a"),
        )
        val harness = createHarness(
            scheduler = testScheduler,
            initialServer = pluginServer,
            initialSettings = PlaybackSettings(
                playbackSpeed = 1.0f,
                perPodcastPlaybackSpeeds = mapOf(keyA to 0.75f),
            ),
            onLoad = { _, sid -> if (sid == pluginServer.id) persisted else null },
        )
        try {
            harness.attachPlayer()
            testScheduler.advanceUntilIdle()

            assertEquals(epA.id, harness.engine.uiState.value.currentSong?.id)
            assertEquals(0.75f, harness.engine.uiState.value.playbackSpeed, 1e-4f)
            assertTrue(harness.engine.uiState.value.isPodcastOnlySpeedEnabled)
            assertEquals(0.75f, harness.player.playbackParameters.speed, 1e-4f)
            assertEquals(0.75f, harness.engine.currentEffectivePlaybackSpeed, 1e-4f)
        } finally {
            harness.close()
        }
    }

    @Test
    fun perPodcastSpeed_rapidDragWithSuspendedWrite_neverSnapsBack() = runTest {
        val pluginServer = serverConfig("plugin:bedtime_fm")
        val epA = podcastSong(pluginServer.id, episodeId = "a1", podcastId = "pod_a", podcastTitle = "Sleep Cast")
        val gate = CompletableDeferred<Unit>()
        val firstWriteEntered = CompletableDeferred<Unit>()
        var writes = 0
        val observedUiSpeeds = mutableListOf<Float>()

        val harness = createHarness(
            scheduler = testScheduler,
            initialServer = pluginServer,
            initialSettings = PlaybackSettings(playbackSpeed = 1.0f),
            onUpdatePlaybackSpeed = { _ ->
                if (++writes == 1) {
                    firstWriteEntered.complete(Unit)
                    gate.await()
                }
            },
        )
        try {
            harness.attachPlayer()
            testScheduler.advanceUntilIdle()
            harness.engine.playSongs(listOf(epA), startIndex = 0)
            testScheduler.advanceUntilIdle()

            // First drag write suspends inside repository
            harness.engine.setPlaybackSpeed(1.1f)
            testScheduler.runCurrent()
            assertTrue(firstWriteEntered.isCompleted)
            observedUiSpeeds += harness.engine.uiState.value.playbackSpeed

            // User continues dragging & immediately enables podcast-only toggle while first write is still in flight
            harness.engine.setPlaybackSpeed(1.25f)
            testScheduler.runCurrent()
            observedUiSpeeds += harness.engine.uiState.value.playbackSpeed

            harness.engine.setPlaybackSpeed(1.5f)
            testScheduler.runCurrent()
            observedUiSpeeds += harness.engine.uiState.value.playbackSpeed

            harness.engine.setPodcastOnlyPlaybackSpeedEnabled(true)
            testScheduler.runCurrent()
            assertEquals(1.5f, harness.engine.uiState.value.playbackSpeed, 1e-4f)
            assertTrue(harness.engine.uiState.value.isPodcastOnlySpeedEnabled)

            // Release the suspended first write (which emits stale 1.1f before queued writes complete)
            gate.complete(Unit)
            testScheduler.advanceUntilIdle()

            assertEquals(listOf(1.1f, 1.25f, 1.5f), observedUiSpeeds)
            assertEquals(1.5f, harness.engine.uiState.value.playbackSpeed, 1e-4f)
            assertTrue(harness.engine.uiState.value.isPodcastOnlySpeedEnabled)
            assertEquals(1.0f, harness.settingsRepo.current.playbackSpeed, 1e-4f)
            assertEquals(1.5f, harness.settingsRepo.current.perPodcastPlaybackSpeeds[resolvePodcastSpeedKey(epA)!!]!!, 1e-4f)
        } finally {
            harness.close()
        }
    }

    @Test
    fun pluginTrackDefersExternalLyricsUntilStateReadyAndClearsPreviousTrackImmediately() = runTest {
        val pluginServerId = ServerId.forPlugin("lyrics_defer_plugin")
        val subsonicServerId = ServerId("srv-sub")
        val observedSongs = mutableListOf<String>()
        val cancelledSongs = mutableListOf<String>()
        val source = object : ExternalLyricsSource {
            override fun observeLyrics(song: Song, allowOnline: Boolean): Flow<ExternalLyricsSnapshot> =
                kotlinx.coroutines.flow.flow {
                    observedSongs += song.id
                    emit(ExternalLyricsSnapshot(track = null, showTranslation = true))
                    try {
                        kotlinx.coroutines.awaitCancellation()
                    } finally {
                        cancelledSongs += song.id
                    }
                }
        }
        val harness = createHarness(
            scheduler = testScheduler,
            initialServer = null,
            emitPlaybackEvents = true,
            initialSettings = PlaybackSettings(statusBarLyricsEnabled = true),
            externalLyricsSource = source,
        )
        try {
            harness.attachPlayer()
            testScheduler.runCurrent()

            // Start on Subsonic song -> starts external lyrics immediately.
            val subSong = song(subsonicServerId, "sub-1")
            harness.engine.playSongs(listOf(subSong))
            testScheduler.runCurrent()
            assertEquals(listOf("sub-1"), observedSongs)

            // Switch to plugin song while player is buffering (not STATE_READY):
            // previous track's observation must cancel immediately, and plugin track must NOT start yet!
            harness.player.setPlaybackStateForTest(Player.STATE_BUFFERING)
            val pluginSong = song(pluginServerId, "plg-1")
            // Simulate player staying in STATE_BUFFERING when new plugin item is loaded.
            harness.engine.playSongs(listOf(pluginSong))
            testScheduler.runCurrent()
            // Note: RecordingExoPlayer.prepare() jumps to STATE_READY when emitPlaybackEvents=true,
            // so explicitly verify deferral on track transition while STATE_BUFFERING as well:
            harness.player.setPlaybackStateForTest(Player.STATE_BUFFERING)
            val pluginSong2 = song(pluginServerId, "plg-2")
            harness.engine.playNext(listOf(pluginSong2))
            testScheduler.runCurrent()
            harness.player.transitionTo(1)
            testScheduler.runCurrent()

            assertTrue("Previous song lyrics observation must be cancelled", "sub-1" in cancelledSongs)
            assertFalse("Buffering plugin track must defer external lyrics until STATE_READY", "plg-2" in observedSongs)

            // Entering STATE_READY starts external lyrics for plg-2 immediately.
            harness.player.setPlaybackStateForTest(Player.STATE_READY)
            testScheduler.runCurrent()
            assertTrue("STATE_READY must start deferred plugin external lyrics", "plg-2" in observedSongs)
        } finally {
            harness.close()
        }
    }

    @Test
    fun playbackEngineDrivesPluginSandboxKeepAliveAcrossPlayPauseSwitchAndStop() = runTest {
        val pluginServerId = ServerId.forPlugin("keepalive_plugin")
        val subsonicServerId = ServerId("srv-sub")
        val keepAliveEvents = mutableListOf<Boolean>()
        val harness = createHarness(
            scheduler = testScheduler,
            initialServer = null,
            emitPlaybackEvents = true,
            pluginSandboxKeepAlive = com.amplayer.navidrome.core.source.PluginSandboxKeepAlive { active ->
                keepAliveEvents += active
            },
        )
        try {
            harness.attachPlayer()
            testScheduler.runCurrent()

            // Playing a plugin song activates sandbox keep-alive.
            harness.engine.playSongs(listOf(song(pluginServerId, "p1")))
            testScheduler.runCurrent()
            assertEquals(listOf(true), keepAliveEvents)

            // Pausing disables sandbox keep-alive (fast 45s reclaim).
            harness.engine.pause()
            testScheduler.runCurrent()
            assertEquals(listOf(true, false), keepAliveEvents)

            // Resuming re-enables sandbox keep-alive.
            harness.engine.play()
            testScheduler.runCurrent()
            assertEquals(listOf(true, false, true), keepAliveEvents)

            // Switching to a Subsonic song disables sandbox keep-alive even while playing.
            harness.engine.playSongs(listOf(song(subsonicServerId, "s1")))
            testScheduler.runCurrent()
            assertEquals(listOf(true, false, true, false), keepAliveEvents)

            // Playing plugin song again then stopping/clearing disables keep-alive.
            harness.engine.playSongs(listOf(song(pluginServerId, "p2")))
            testScheduler.runCurrent()
            assertEquals(listOf(true, false, true, false, true), keepAliveEvents)

            harness.engine.stopAndClearQueue()
            testScheduler.runCurrent()
            assertEquals(listOf(true, false, true, false, true, false), keepAliveEvents)
        } finally {
            harness.close()
        }
    }

    @Test
    fun `updateSongRating optimistically syncs currentSong and matching queue items while isolating servers`() = runTest {
        val serverA = ServerId("srv-rating-a")
        val serverB = ServerId("srv-rating-b")
        val harness = createHarness(
            scheduler = testScheduler,
            initialServer = ServerConfig(
                id = serverA,
                name = "Rating Server",
                primaryUrl = "https://music.example.com",
                username = "user",
                authMode = AuthMode.SUBSONIC_TOKEN_SALT,
            ),
        )
        try {
            harness.attachPlayer()
            testScheduler.runCurrent()

            val track1 = song(serverA, "s1")
            val track2 = song(serverA, "s2")
            val otherServerTrack1 = song(serverB, "s1")
            harness.engine.playSongs(listOf(track1, track2, otherServerTrack1), startIndex = 0)
            testScheduler.runCurrent()

            assertNull(harness.engine.uiState.value.currentSong?.userRating)

            harness.engine.updateSongRating(serverA, "s1", 4)
            assertEquals(4, harness.engine.uiState.value.currentSong?.userRating)
            assertEquals(
                listOf(4, null, null),
                harness.engine.uiState.value.queueSnapshot.items.map { it.song.userRating },
            )

            // Updating a different server's identical song ID leaves serverA untouched
            harness.engine.updateSongRating(serverB, "s1", 2)
            assertEquals(4, harness.engine.uiState.value.currentSong?.userRating)
            assertEquals(
                listOf(4, null, 2),
                harness.engine.uiState.value.queueSnapshot.items.map { it.song.userRating },
            )

            // Clearing via 0 or null resets currentSong.userRating to null
            harness.engine.updateSongRating(serverA, "s1", 0)
            assertNull(harness.engine.uiState.value.currentSong?.userRating)
            assertEquals(
                listOf(null, null, 2),
                harness.engine.uiState.value.queueSnapshot.items.map { it.song.userRating },
            )
        } finally {
            harness.close()
        }
    }

    @Test
    fun backgroundEarlyPrimaryAutoTransitionMidCrossfadePromotesLiveSecondaryWithout2sIntroReplay() = runTest {
        val store = FakeRecommendationStore { "token-a" }
        val h = createHarness(
            testScheduler,
            serverA,
            emitPlaybackEvents = true,
            initialSettings = PlaybackSettings(crossfadeDurationSec = 4),
            recommendationStore = store,
        )
        val secondaries = mutableListOf<RecordingExoPlayer>()
        val promotions = mutableListOf<Pair<ExoPlayer, ExoPlayer>>()
        try {
            // 20s track (>= MIN_TRACK_DURATION_FOR_STANDBY_PREWARM_MS):
            // - Standby prewarm at 20_000 - 4_000 - 2_500 = 13_500ms
            // - Exact 4s crossfade window at 16_000ms
            // - Recommendation COMPLETED threshold (85%) = 17_000ms (crossed at 18_100ms early EOF)
            h.player.periodDurationMs = 20_000L
            h.attachPlayer(
                isScreenInteractive = { false },
                createSecondary = {
                    RecordingExoPlayer(emitPlaybackEvents = true).apply {
                        periodDurationMs = 20_000L
                    }.also(secondaries::add)
                },
                onPrimaryPlayerPromoted = { oldPrimary, newPrimary ->
                    promotions += oldPrimary.player to newPrimary.player
                    oldPrimary.player.release()
                },
            )
            h.engine.onUiConnectedChanged(false)
            testScheduler.runCurrent()

            val t1 = song(serverA.id, "bg-1").copy(durationMs = 20_000L)
            val t2 = song(serverA.id, "bg-2").copy(durationMs = 20_000L)
            val t3 = song(serverA.id, "bg-3").copy(durationMs = 20_000L)
            h.engine.playSongs(listOf(t1, t2, t3))
            testScheduler.runCurrent()

            // Advance in background (5s coalesced persist ticks) to 10s
            h.player.setPosition(5_000L)
            testScheduler.advanceTimeBy(5_000L)
            testScheduler.runCurrent()
            h.player.setPosition(10_000L)
            testScheduler.advanceTimeBy(5_000L)
            testScheduler.runCurrent()
            assertTrue("Standby must not spawn before 13.5s", secondaries.isEmpty())

            // At 10s, nextcrossfade prewarm wakeup is 3.5s later (13.5s): spawns silent standby
            h.player.setPosition(13_500L)
            testScheduler.advanceTimeBy(3_500L)
            testScheduler.runCurrent()
            assertEquals(1, secondaries.size)
            val sec1 = secondaries.single()
            assertEquals(1, sec1.prepareCalls)
            assertFalse("Standby secondary must remain paused until fade window", sec1.playWhenReady)
            assertEquals(0f, sec1.volume, 0f)

            // 15.0s persist wakeup keeps standby paused; 16.0s fade-window wakeup starts crossfade reusing standby
            h.player.setPosition(15_000L)
            testScheduler.advanceTimeBy(1_500L)
            testScheduler.runCurrent()
            assertFalse(sec1.playWhenReady)

            h.player.setPosition(16_000L)
            testScheduler.advanceTimeBy(1_000L)
            testScheduler.runCurrent()
            assertEquals(1, secondaries.size)
            assertEquals("Standby must not be prepared twice", 1, sec1.prepareCalls)
            assertTrue(sec1.playWhenReady)

            // Secondary plays first 2.0s of bg-2's intro (fadeDurationMs = 3_780ms, so still mid-ramp)
            h.player.setPosition(18_000L)
            sec1.setPosition(2_000L)
            testScheduler.advanceTimeBy(2_000L)
            testScheduler.runCurrent()
            assertEquals(0, promotions.size)
            assertFalse(
                "COMPLETED (17s) has not been sampled yet before early EOF",
                store.writes.any { it.second.songId == "bg-1" && it.second.outcome == RecommendationListenResult.OUTCOME_COMPLETED },
            )

            // Primary player auto-transitions early to bg-2 at 0:00 in background at 18_100ms
            h.player.autoTransitionToNextItem(fromPositionMs = 18_100L)
            testScheduler.runCurrent()

            assertEquals("Secondary must be promoted in-place instead of cancelled", 1, promotions.size)
            assertEquals(0f, h.player.volume, 0f)
            assertEquals(1, h.player.releaseCount)
            assertEquals(0, sec1.releaseCount)
            assertEquals(1, sec1.prepareCalls)
            assertTrue("Promoted secondary must NEVER seek back to 0ms", sec1.seekHistory.isEmpty())
            assertEquals(2_000L, sec1.proxy.currentPosition)
            assertEquals(1f, sec1.volume, 0f)
            assertEquals("bg-2", h.engine.uiState.value.currentSong?.id)
            assertEquals(2_000L, h.engine.uiState.value.positionMs)
            assertEquals(3, sec1.currentMediaIds.size)
            assertEquals(1, sec1.lastStartIndex)

            // Outgoing bg-1 must credit oldPosition.positionMs (18_100ms >= 17_000ms) -> COMPLETED
            val completedResults = store.writes.map { it.second }.filter { it.songId == "bg-1" }
            assertTrue(completedResults.any { it.outcome == RecommendationListenResult.OUTCOME_COMPLETED })

            // Pausing in background must hold 0 wakeups and 0 retained secondary instances
            h.engine.pause()
            testScheduler.runCurrent()
            val pausedReads = sec1.positionReads
            testScheduler.advanceTimeBy(30_000L)
            testScheduler.runCurrent()
            assertEquals(pausedReads, sec1.positionReads)
            assertEquals(1, secondaries.size)
        } finally {
            h.close()
        }
    }

    @Test
    fun skipToNextAndExternalMediaSessionNextMidCrossfadePromoteLiveSecondaryAndPreserveEarlySkipAccounting() = runTest {
        val store = FakeRecommendationStore { "token-a" }
        val h = createHarness(
            testScheduler,
            serverA,
            emitPlaybackEvents = true,
            initialSettings = PlaybackSettings(crossfadeDurationSec = 4),
            recommendationStore = store,
        )
        val secondaries = mutableListOf<RecordingExoPlayer>()
        val promotions = mutableListOf<Pair<ExoPlayer, ExoPlayer>>()
        try {
            h.player.periodDurationMs = 100_000L
            h.attachPlayer(
                createSecondary = {
                    RecordingExoPlayer(emitPlaybackEvents = true).apply {
                        periodDurationMs = 100_000L
                    }.also(secondaries::add)
                },
                onPrimaryPlayerPromoted = { oldPrimary, newPrimary ->
                    promotions += oldPrimary.player to newPrimary.player
                    oldPrimary.player.release()
                },
            )
            testScheduler.runCurrent()

            val t1 = song(serverA.id, "skip-1").copy(durationMs = 100_000L)
            val t2 = song(serverA.id, "skip-2").copy(durationMs = 100_000L)
            val t3 = song(serverA.id, "skip-3").copy(durationMs = 100_000L)
            h.engine.playSongs(listOf(t1, t2, t3))
            testScheduler.runCurrent()

            // Listen 2s on skip-1, scrub to 97s (inside 4s crossfade window), play 1.5s of crossfade (heardMs = 3.5s)
            h.player.setPosition(2_000L)
            testScheduler.advanceTimeBy(2_000L)
            testScheduler.runCurrent()
            h.engine.seekTo(97_000L)
            testScheduler.runCurrent()
            assertEquals(1, secondaries.size)
            val sec1 = secondaries[0]

            h.player.setPosition(98_500L)
            sec1.setPosition(1_500L)
            testScheduler.advanceTimeBy(1_500L)
            testScheduler.runCurrent()

            // Case 1: In-app skipToNext() promotes sec1 at 1_500ms without replaying intro and records EARLY_SKIP
            h.engine.skipToNext()
            testScheduler.runCurrent()
            assertEquals(1, promotions.size)
            assertEquals("skip-2", h.engine.uiState.value.currentSong?.id)
            assertTrue(sec1.seekHistory.isEmpty())
            assertEquals(1_500L, sec1.proxy.currentPosition)
            assertEquals(0, sec1.releaseCount)
            val skip1Result = store.writes.map { it.second }.single { it.songId == "skip-1" }
            assertEquals(RecommendationListenResult.OUTCOME_EARLY_SKIP, skip1Result.outcome)
            assertEquals(3_500L, skip1Result.heardMs)
            assertTrue(skip1Result.earlySkip)

            // Case 2: External Bluetooth / MediaSession seekToNext() on promoted sec1 during crossfade to skip-3
            sec1.setPosition(3_000L)
            testScheduler.advanceTimeBy(1_500L)
            testScheduler.runCurrent()
            sec1.setPosition(3_500L)
            testScheduler.advanceTimeBy(500L)
            testScheduler.runCurrent()
            h.engine.seekTo(97_000L)
            testScheduler.runCurrent()
            assertEquals(2, secondaries.size)
            val sec2 = secondaries[1]

            sec1.setPosition(98_500L)
            sec2.setPosition(1_800L)
            testScheduler.advanceTimeBy(1_500L)
            testScheduler.runCurrent()

            sec1.externalSeekToItem(targetIndex = 2, fromPositionMs = 98_500L)
            testScheduler.runCurrent()

            assertEquals(2, promotions.size)
            assertEquals("skip-3", h.engine.uiState.value.currentSong?.id)
            assertTrue(sec2.seekHistory.isEmpty())
            assertEquals(1_800L, sec2.proxy.currentPosition)
            assertEquals(0, sec2.releaseCount)
            val skip2Result = store.writes.map { it.second }.single { it.songId == "skip-2" }
            assertEquals(RecommendationListenResult.OUTCOME_EARLY_SKIP, skip2Result.outcome)
            assertEquals(3_500L, skip2Result.heardMs)
            assertTrue(skip2Result.earlySkip)
        } finally {
            h.close()
        }
    }

    @Test
    fun repeatAllWrapAroundAndWindowOnlyDurationCrossfadePromoteCleanly() = runTest {
        val h = createHarness(
            testScheduler,
            serverA,
            emitPlaybackEvents = true,
            initialSettings = PlaybackSettings(crossfadeDurationSec = 4),
        )
        val secondaries = mutableListOf<RecordingExoPlayer>()
        val promotions = mutableListOf<Pair<ExoPlayer, ExoPlayer>>()
        try {
            // Use windowDurationMs with periodDurationMs == C.TIME_UNSET (DurationInjectingMediaSource shape)
            h.player.periodDurationMs = C.TIME_UNSET
            h.player.windowDurationMs = 10_000L
            h.attachPlayer(
                createSecondary = {
                    RecordingExoPlayer(emitPlaybackEvents = true).apply {
                        periodDurationMs = C.TIME_UNSET
                        windowDurationMs = 10_000L
                    }.also(secondaries::add)
                },
                onPrimaryPlayerPromoted = { oldPrimary, newPrimary ->
                    promotions += oldPrimary.player to newPrimary.player
                    oldPrimary.player.release()
                },
            )
            testScheduler.runCurrent()

            val t1 = song(serverA.id, "wrap-1").copy(durationMs = 10_000L)
            val t2 = song(serverA.id, "wrap-2").copy(durationMs = 10_000L)
            h.engine.onUiConnectedChanged(true)
            h.engine.playSongs(listOf(t1, t2))
            testScheduler.runCurrent()

            // Enable RepeatMode.ALL and jump to lastIndex (wrap-2, index 1)
            h.engine.cycleRepeatMode()
            testScheduler.runCurrent()
            assertEquals(RepeatMode.ALL, h.engine.uiState.value.repeatMode)
            h.engine.skipToNext()
            testScheduler.runCurrent()
            assertEquals("wrap-2", h.engine.uiState.value.currentSong?.id)
            assertEquals(1, h.engine.uiState.value.queueSnapshot.currentIndex)

            // Enter 4s crossfade window at 6_000ms (resolved via windowDurationMs fallback!)
            h.player.setPosition(6_000L)
            testScheduler.advanceTimeBy(250L)
            testScheduler.runCurrent()
            assertEquals(1, secondaries.size)
            val secWrap = secondaries.single()

            // Complete wrap-around crossfade (index 1 -> index 0)
            secWrap.setPosition(3_800L)
            h.player.setPosition(9_900L)
            testScheduler.advanceTimeBy(40L)
            testScheduler.runCurrent()

            assertEquals(1, promotions.size)
            assertEquals("wrap-1", h.engine.uiState.value.currentSong?.id)
            assertEquals(0, h.engine.uiState.value.queueSnapshot.currentIndex)
            assertEquals(0, secWrap.lastStartIndex)
            assertEquals(Player.REPEAT_MODE_ALL, secWrap.repeatMode)
            assertEquals(
                h.engine.uiState.value.queueSnapshot.items.map { it.queueItemId },
                secWrap.currentMediaIds,
            )
            assertTrue(secWrap.seekHistory.isEmpty())
            assertEquals(3_800L, secWrap.proxy.currentPosition)
        } finally {
            h.close()
        }
    }

    private fun podcastSong(
        serverId: ServerId,
        episodeId: String,
        podcastId: String,
        podcastTitle: String,
    ): Song = Song(
        id = "ep_$episodeId",
        serverId = serverId,
        title = "Episode $episodeId",
        albumId = podcastId,
        albumTitle = podcastTitle,
        displayArtist = "Host",
        durationMs = 1_800_000L,
        sourcePayloadJson = """
            {
              "__weiloxMediaType": "${com.amplayer.navidrome.core.model.PODCAST_EPISODE_MEDIA_TYPE}",
              "mediaType": "${com.amplayer.navidrome.core.model.PODCAST_EPISODE_MEDIA_TYPE}",
              "podcastId": "$podcastId",
              "podcastTitle": "$podcastTitle",
              "episodeId": "$episodeId"
            }
        """.trimIndent(),
    )

    private fun song(serverId: ServerId, id: String): Song = Song(
        id = id,
        serverId = serverId,
        title = "Song $id",
        albumId = "alb-$id",
        albumTitle = "Album",
        displayArtist = "Artist",
        durationMs = 180_000L,
    )

    private fun snapshot(
        serverId: ServerId,
        songIds: List<String>,
        currentIndex: Int,
        positionMs: Long,
    ): PlaybackQueueSnapshot {
        val items = songIds.mapIndexed { idx, id ->
            val section = when {
                idx < currentIndex -> QueueSection.HISTORY
                idx == currentIndex -> QueueSection.CURRENT
                else -> QueueSection.CONTINUATION
            }
            PlaybackQueueItem(
                queueItemId = "${serverId.value}-$id-$idx",
                song = song(serverId, id),
                section = section,
                originalIndex = idx,
                addedAtEpochMs = 1_700_000_000_000L + idx,
            )
        }.toImmutableList()

        return PlaybackQueueSnapshot(
            items = items,
            currentIndex = currentIndex,
            positionMs = positionMs,
            repeatMode = RepeatMode.OFF,
            sourceContext = QueueSourceContext(title = "Queue", type = QueueSourceType.ALBUM, sourceId = "src"),
        )
    }
}
