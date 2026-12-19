package com.amplayer.navidrome.ui

import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import com.amplayer.navidrome.core.jelly.JellyZoomPhase
import com.amplayer.navidrome.core.jelly.JellyZoomTransitionMath
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.subsonic.model.StarredItems
import com.amplayer.navidrome.shortcuts.PublishedShortcutsKey
import com.amplayer.navidrome.shortcuts.shouldSkipDynamicShortcutsPublish
import com.amplayer.navidrome.ui.browse.mapBrowseState
import com.amplayer.navidrome.ui.navigation.AlbumZoomAnchor
import com.amplayer.navidrome.ui.navigation.AlbumZoomController
import com.amplayer.navidrome.ui.navigation.AnalyticViewportClipShapePingPong
import com.amplayer.navidrome.ui.navigation.AnalyticZoomCardShapePingPong
import com.amplayer.navidrome.ui.navigation.AnchorCardKey
import com.amplayer.navidrome.ui.navigation.AnchorPredictiveBackState
import kotlin.coroutines.resume
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class AppShellLosslessPerformanceOptimizationsTest {

    private class ManualFrameClock : MonotonicFrameClock {
        private var frameTimeNanos: Long = 1_000_000_000L
        private val waiters = ArrayDeque<Pair<CancellableContinuation<Any?>, (Long) -> Any?>>()

        override suspend fun <R> withFrameNanos(onFrame: (frameTimeNanos: Long) -> R): R =
            suspendCancellableCoroutine { cont ->
                @Suppress("UNCHECKED_CAST")
                val entry = (cont as CancellableContinuation<Any?>) to (onFrame as (Long) -> Any?)
                waiters.addLast(entry)
                cont.invokeOnCancellation { waiters.remove(entry) }
            }

        fun advanceFrames(count: Int, deltaMs: Long = 8L) {
            repeat(count) {
                frameTimeNanos += deltaMs * 1_000_000L
                val batch = ArrayList<Pair<CancellableContinuation<Any?>, (Long) -> Any?>>(waiters.size)
                while (waiters.isNotEmpty()) {
                    batch.add(waiters.removeFirst())
                }
                for ((cont, cb) in batch) {
                    if (cont.isActive) {
                        cont.resume(cb(frameTimeNanos))
                    }
                }
            }
        }
    }

    @Test
    fun `AnchorPredictiveBackState reuses single Animatable and avoids frame-0 zero flash on cancel`() {
        val clock = ManualFrameClock()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined + clock)
        try {
            val state = AnchorPredictiveBackState<String>()
            val initialAnim = state.progressAnim

            val epoch1 = state.beginGesture("home", AnchorCardKey.DailyRecommendations)
            assertSame("Must reuse single Animatable across gestures", initialAnim, state.progressAnim)
            assertTrue(state.isActive)
            assertTrue(state.isDragging)
            assertEquals(0f, state.currentProgress, 1e-5f)

            state.updateGesture(progress = 0.42f, swipeEdge = 1, dragOffsetYPx = -38f)
            assertEquals(0.42f, state.currentProgress, 1e-5f)
            assertEquals(1, state.swipeEdge)
            assertEquals(-38f, state.dragOffsetYPx, 1e-5f)

            // Cancel gesture: Frame 0 BEFORE any clock tick must stay at 0.42f (never flash to 0f!)
            state.scheduleCancelWithSpring(scope = scope, epoch = epoch1, slowMotionFactor = 1f)
            assertFalse("isDragging must transition to false only after snapTo", state.isDragging)
            assertEquals(
                "Frame-0 cancel handoff must preserve exact live progress without 0f flash",
                0.42f,
                state.currentProgress,
                1e-5f,
            )

            clock.advanceFrames(120)
            assertFalse(state.isActive)
            assertEquals(0f, state.currentProgress, 1e-3f)

            // Second gesture after settled cancel still reuses the exact same Animatable instance
            val epoch2 = state.beginGesture("library", AnchorCardKey.LibraryCategory(LibrarySubPage.ALL_ALBUMS))
            assertSame(initialAnim, state.progressAnim)
            state.updateGesture(progress = 0.65f, swipeEdge = 0, dragOffsetYPx = 12f)
            assertEquals(0.65f, state.currentProgress, 1e-5f)
            state.finishCommit(epoch2)
            assertFalse(state.isActive)
            assertFalse(state.isDragging)
            assertEquals(0f, state.currentProgress, 1e-5f)
            assertEquals(0f, state.progressAnim.value, 1e-5f)

            // Interrupting a mid-flight cancel spring via clearImmediately() synchronously resets both
            // progressAnim.value and currentProgress to 0f.
            val epoch3 = state.beginGesture("home", AnchorCardKey.DailyRecommendations)
            state.updateGesture(progress = 0.55f, swipeEdge = 0, dragOffsetYPx = 0f)
            state.scheduleCancelWithSpring(scope = scope, epoch = epoch3, slowMotionFactor = 1f)
            clock.advanceFrames(2)
            assertTrue(state.currentProgress > 0.05f)
            state.clearImmediately()
            assertFalse(state.isActive)
            assertFalse(state.isDragging)
            assertEquals(0f, state.progressAnim.value, 1e-5f)
            assertEquals(0f, state.currentProgress, 1e-5f)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `AlbumZoomController synchronous cover drag matches interactive drag math and hands off without jump`() {
        val clock = ManualFrameClock()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined + clock)
        val zoom = AlbumZoomController(
            scope = scope,
            timeScale = 1f,
            awaitNextFrame = { clock.withFrameNanos { } },
        ).apply {
            hostViewportSize = Size(1080f, 2400f)
            hostOriginInRoot = Offset.Zero
            screenCornerRadiusPx = 108f
            heroVisibleTopBoundaryPx = 267f
        }
        try {
            val srv = ServerId("srv-1")
            val album = Album(id = "a1", serverId = srv, title = "Album", displayArtist = "Artist")
            val anchor = AlbumZoomAnchor(
                sourceKey = "home_a1",
                boundsInRoot = Rect(60f, 800f, 480f, 1220f),
                cornerRadiusDp = 12f,
            )
            zoom.open(album, anchor)
            clock.advanceFrames(120)
            assertEquals(JellyZoomPhase.SETTLED, zoom.phase)

            assertTrue(zoom.beginCoverDrag())
            assertEquals(JellyZoomPhase.DRAGGING, zoom.phase)

            // Short drag + cancel return: zero frame jump on release
            val shortDelta = Offset(18f, 36f)
            zoom.updateCoverDrag(shortDelta, 1080f, 2400f)
            val expectedShort = JellyZoomTransitionMath.computeInteractiveDrag(shortDelta, 1080f, 2400f)
            assertEquals(expectedShort.progress, zoom.progress, 1e-5f)
            assertEquals(expectedShort.offsetPx.x, zoom.offsetPx.x, 1e-5f)
            assertEquals(expectedShort.offsetPx.y, zoom.offsetPx.y, 1e-5f)

            zoom.endCoverDrag(totalDragDeltaPx = shortDelta, velocityPxPerSec = Offset.Zero, densityPxPerDp = 3f)
            assertEquals(JellyZoomPhase.CANCELING, zoom.phase)
            assertEquals(expectedShort.progress, zoom.progress, 1e-5f)
            assertEquals(expectedShort.offsetPx.x, zoom.offsetPx.x, 1e-5f)
            assertEquals(expectedShort.offsetPx.y, zoom.offsetPx.y, 1e-5f)

            clock.advanceFrames(120)
            assertEquals(JellyZoomPhase.SETTLED, zoom.phase)
            assertEquals(1f, zoom.progress, 1e-4f)

            // Long dismiss drag + commit close
            assertTrue(zoom.beginCoverDrag())
            val dismissDelta = Offset(-90f, 420f)
            zoom.updateCoverDrag(dismissDelta, 1080f, 2400f)
            val expectedDismiss = JellyZoomTransitionMath.computeInteractiveDrag(dismissDelta, 1080f, 2400f)
            assertEquals(expectedDismiss.progress, zoom.progress, 1e-5f)

            zoom.endCoverDrag(
                totalDragDeltaPx = dismissDelta,
                velocityPxPerSec = Offset(0f, 1800f),
                densityPxPerDp = 3f,
            )
            assertEquals(JellyZoomPhase.CLOSING, zoom.phase)
            clock.advanceFrames(140)
            assertFalse(zoom.isActive)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `mapBrowseState wakes WhileSubscribed upstream and deduplicates unchanged field projections`() = runBlocking {
        withTimeout(5_000L) {
            val vmScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            try {
                data class PairSnapshot(val a: Int, val b: String)

                val backing = MutableStateFlow(PairSnapshot(1, "init"))
                var upstreamActive = false
                val upstream = backing
                    .onSubscription { upstreamActive = true }
                    .onCompletion { upstreamActive = false }
                    .stateIn(
                        scope = vmScope,
                        started = SharingStarted.WhileSubscribed(stopTimeoutMillis = 0L),
                        initialValue = PairSnapshot(1, "init"),
                    )

                val sliceA = upstream.mapBrowseState { it.a }
                assertFalse("WhileSubscribed upstream must stay cold before slice subscription", upstreamActive)
                assertEquals(1, sliceA.value)

                val emissions = Channel<Int>(Channel.UNLIMITED)
                val job = launch(Dispatchers.Unconfined) {
                    sliceA.collect { emissions.trySend(it) }
                }

                assertTrue("Collecting derived slice must subscribe to WhileSubscribed upstream", upstreamActive)
                assertEquals(1, emissions.receive())

                // Mutating unrelated field `b` must NOT emit on `sliceA`
                backing.value = PairSnapshot(1, "changed-b")
                assertTrue(emissions.tryReceive().isFailure)

                // Mutating `a` emits immediately and updates `.value`
                backing.value = PairSnapshot(2, "changed-b")
                assertEquals(2, emissions.receive())
                assertEquals(2, sliceA.value)

                job.cancelAndJoin()
                assertFalse("Cancelling slice collector must release WhileSubscribed upstream", upstreamActive)
            } finally {
                vmScope.cancel()
            }
        }
    }

    @Test
    fun `shouldSkipDynamicShortcutsPublish skips only identical default-context resumes`() {
        val keyEn = PublishedShortcutsKey(localeTags = "en-US", normalizedTrackTitle = "Nights")
        val keyEnNext = PublishedShortcutsKey(localeTags = "en-US", normalizedTrackTitle = " Ivy".trim())
        val keyZh = PublishedShortcutsKey(localeTags = "zh-CN", normalizedTrackTitle = "Nights")

        // Cold start (previousKey == null) never skips
        assertFalse(
            shouldSkipDynamicShortcutsPublish(
                previousKey = null,
                candidateKey = keyEn,
                hasExplicitStringContext = false,
            ),
        )
        // Identical locale + track title on normal onStart() resume skips redundant Binder IPC
        assertTrue(
            shouldSkipDynamicShortcutsPublish(
                previousKey = keyEn,
                candidateKey = keyEn.copy(),
                hasExplicitStringContext = false,
            ),
        )
        // Track title change publishes immediately
        assertFalse(
            shouldSkipDynamicShortcutsPublish(
                previousKey = keyEn,
                candidateKey = keyEnNext,
                hasExplicitStringContext = false,
            ),
        )
        // Locale tag change publishes immediately
        assertFalse(
            shouldSkipDynamicShortcutsPublish(
                previousKey = keyEn,
                candidateKey = keyZh,
                hasExplicitStringContext = false,
            ),
        )
        // Explicit localized stringContext (UiSettingsViewModel.setAppLanguage) never skips
        assertFalse(
            shouldSkipDynamicShortcutsPublish(
                previousKey = keyEn,
                candidateKey = keyEn,
                hasExplicitStringContext = true,
            ),
        )
    }

    @Test
    fun `buildLibraryArtistsState matches buildLibraryOverviewState sorting and letter map`() {
        assertEquals(LibraryArtistsState(), buildLibraryArtistsState(persistentListOf()))

        val srv = ServerId("srv-1")
        val raw = persistentListOf(
            Artist(serverId = srv, id = "1", name = "Zedd", albumCount = 3),
            Artist(serverId = srv, id = "2", name = "周杰伦", albumCount = 10),
            Artist(serverId = srv, id = "3", name = "adele", albumCount = 4),
            Artist(serverId = srv, id = "4", name = "100 gecs", albumCount = 2),
        )
        val artistsState = buildLibraryArtistsState(raw)
        val overviewState = buildLibraryOverviewState(
            artists = raw,
            playlists = persistentListOf(),
            genres = persistentListOf(),
            starred = StarredItems(),
            musicFolders = persistentListOf(),
        )
        assertEquals(overviewState.sortedArtists, artistsState.sortedArtists)
        assertEquals(overviewState.artistLetterIndexMap, artistsState.artistLetterIndexMap)
    }

    @Test
    fun `AnalyticZoomCardShapePingPong and AnalyticViewportClipShapePingPong alternate slots on geometry changes and reuse slot at rest`() {
        val density = Density(3f)
        val size = Size(1080f, 2400f)

        val cardPingPong = AnalyticZoomCardShapePingPong()
        val cardFrame0 = cardPingPong.obtain(Rect(60f, 800f, 480f, 1220f), cornerRadiusPx = 36f)
        // Stationary frame returns exact same instance
        assertSame(cardFrame0, cardPingPong.obtain(Rect(60f, 800f, 480f, 1220f), cornerRadiusPx = 36f))
        assertEquals(
            Outline.Rounded(RoundRect(60f, 800f, 480f, 1220f, CornerRadius(36f, 36f))),
            cardFrame0.createOutline(size, LayoutDirection.Ltr, density),
        )

        // Moving frame flips to the second ping-pong instance so OutlineResolver sees oldShape != newShape
        val cardFrame1 = cardPingPong.obtain(Rect(30f, 400f, 780f, 1800f), cornerRadiusPx = 72f)
        assertNotSame(cardFrame0, cardFrame1)
        assertNotEquals(cardFrame0, cardFrame1)
        assertEquals(
            Outline.Rounded(RoundRect(30f, 400f, 780f, 1800f, CornerRadius(72f, 72f))),
            cardFrame1.createOutline(size, LayoutDirection.Ltr, density),
        )

        // Next moving frame flips back to slot 0 with zero new allocation
        val cardFrame2 = cardPingPong.obtain(Rect(0f, 0f, 1080f, 2400f), cornerRadiusPx = 0f)
        assertSame(cardFrame0, cardFrame2)
        assertNotSame(cardFrame1, cardFrame2)
        assertEquals(
            Outline.Rectangle(Rect(0f, 0f, 1080f, 2400f)),
            cardFrame2.createOutline(size, LayoutDirection.Ltr, density),
        )

        val viewportPingPong = AnalyticViewportClipShapePingPong()
        val vpFrame0 = viewportPingPong.obtain(Rect(0f, 260f, 1080f, 2400f))
        assertSame(vpFrame0, viewportPingPong.obtain(Rect(0f, 260f, 1080f, 2400f)))
        assertEquals(
            Outline.Rectangle(Rect(0f, 260f, 1080f, 2400f)),
            vpFrame0.createOutline(size, LayoutDirection.Ltr, density),
        )

        val vpFrame1 = viewportPingPong.obtain(Rect(0f, 180f, 1080f, 2400f))
        assertNotSame(vpFrame0, vpFrame1)
        assertNotEquals(vpFrame0, vpFrame1)
        assertEquals(
            Outline.Rectangle(Rect(0f, 180f, 1080f, 2400f)),
            vpFrame1.createOutline(size, LayoutDirection.Ltr, density),
        )
    }
}
