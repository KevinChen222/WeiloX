package com.amplayer.navidrome.ui.navigation

import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.ColorPainter
import com.amplayer.navidrome.core.jelly.JellyZoomPhase
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ServerId
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.suspendCancellableCoroutine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class AlbumZoomSourceRegistryTest {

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

        fun advanceFrame(deltaMs: Long = 8L) {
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

        fun advanceFrames(count: Int, deltaMs: Long = 8L) {
            repeat(count) { advanceFrame(deltaMs) }
        }
    }

    private fun testTopChromeState(): AlbumZoomSourceTopChromeState {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val unsafe = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        val allocateInstance = unsafeClass.getMethod("allocateInstance", Class::class.java)
        return allocateInstance.invoke(
            unsafe,
            AlbumZoomSourceTopChromeState::class.java,
        ) as AlbumZoomSourceTopChromeState
    }

    private fun testAlbum(id: String): Album = Album(
        id = id,
        serverId = ServerId("srv-1"),
        title = "Album $id",
        displayArtist = "Artist $id",
        coverArtId = "cov-$id",
    )

    private fun testAnchor(
        key: String,
        left: Float = 60f,
        top: Float = 800f,
    ): AlbumZoomAnchor = AlbumZoomAnchor(
        sourceKey = key,
        boundsInRoot = Rect(left, top, left + 420f, top + 420f),
        cornerRadiusDp = 12f,
    )

    @Test
    fun sourceCoverPainterSupportsPairedRegisterResolveUpdateAndRemoval() {
        val registry = AlbumZoomSourceRegistry()
        val painterA = ColorPainter(Color.Red)
        val painterB = ColorPainter(Color.Blue)

        assertNull(registry.resolveSourceCoverPainter("home_recent_alb_1"))

        registry.registerSourceCoverPainter("home_recent_alb_1", painterA)
        assertSame(painterA, registry.resolveSourceCoverPainter("home_recent_alb_1"))

        registry.registerSourceCoverPainter("home_recent_alb_1", painterB)
        assertSame(painterB, registry.resolveSourceCoverPainter("home_recent_alb_1"))

        // Passing null removes the entry.
        registry.registerSourceCoverPainter("home_recent_alb_1", null)
        assertNull(registry.resolveSourceCoverPainter("home_recent_alb_1"))

        // Explicit removal clears an existing entry and ignores absent keys.
        registry.registerSourceCoverPainter("home_recent_alb_1", painterA)
        registry.removeSourceCoverPainter("home_recent_alb_1")
        assertNull(registry.resolveSourceCoverPainter("home_recent_alb_1"))
        registry.removeSourceCoverPainter("missing_key")
        assertNull(registry.resolveSourceCoverPainter("missing_key"))
    }

    @Test
    fun distinctSourceKeysForSameAlbumRemainIsolatedWhenOneEntryLeavesViewport() {
        val registry = AlbumZoomSourceRegistry()
        val homePainter = ColorPainter(Color.Red)
        val libraryGridPainter = ColorPainter(Color.Green)

        registry.registerSourceCoverPainter("home_recent_alb_1", homePainter)
        registry.registerSourceCoverPainter("library_grid_alb_1", libraryGridPainter)

        assertSame(homePainter, registry.resolveSourceCoverPainter("home_recent_alb_1"))
        assertSame(libraryGridPainter, registry.resolveSourceCoverPainter("library_grid_alb_1"))

        registry.removeSourceCoverPainter("home_recent_alb_1")
        assertNull(registry.resolveSourceCoverPainter("home_recent_alb_1"))
        assertSame(libraryGridPainter, registry.resolveSourceCoverPainter("library_grid_alb_1"))

        registry.registerSourceCoverPainter("home_recent_alb_1", null)
        assertSame(libraryGridPainter, registry.resolveSourceCoverPainter("library_grid_alb_1"))
    }

    @Test
    fun identityGuardedUnregisterSourceTopChromeProtectsNewerRegistrationAndVersion() {
        val registry = AlbumZoomSourceRegistry()
        val key = AlbumZoomTopChromeKey("library_albums")
        val oldState = testTopChromeState()
        val newState = testTopChromeState()

        registry.registerSourceTopChrome(key, oldState)
        assertSame(oldState, registry.resolveSourceTopChrome(key))

        // Replacement registers newer instance before old DisposableEffect.onDispose runs.
        registry.registerSourceTopChrome(key, newState)
        Snapshot.sendApplyNotifications()
        assertSame(newState, registry.resolveSourceTopChrome(key))

        var applyCount = 0
        val handle = Snapshot.registerApplyObserver { _, _ -> applyCount += 1 }
        try {
            // Stale unregister for oldState must NOT remove newState or bump version.
            registry.unregisterSourceTopChrome(key, oldState)
            Snapshot.sendApplyNotifications()
            assertSame(newState, registry.peekSourceTopChrome(key))
            assertSame(newState, registry.resolveSourceTopChrome(key))
            assertEquals(0, applyCount)

            // Matching unregister for newState removes entry and bumps version.
            registry.unregisterSourceTopChrome(key, newState)
            Snapshot.sendApplyNotifications()
            assertNull(registry.peekSourceTopChrome(key))
            assertNull(registry.resolveSourceTopChrome(key))
            assertEquals(1, applyCount)
        } finally {
            handle.dispose()
        }
    }

    @Test
    fun resolveSourceTopChromeObservesSnapshotInvalidationWhilePeekDoesNot() {
        val registry = AlbumZoomSourceRegistry()
        val key = AlbumZoomTopChromeKey("home_root")
        val state = testTopChromeState()

        val peekReads = mutableSetOf<Any>()
        Snapshot.observe(readObserver = { peekReads.add(it) }) {
            assertNull(registry.peekSourceTopChrome(key))
        }
        assertTrue("peekSourceTopChrome must not observe snapshot version", peekReads.isEmpty())

        val resolveReads = mutableSetOf<Any>()
        Snapshot.observe(readObserver = { resolveReads.add(it) }) {
            assertNull(registry.resolveSourceTopChrome(key))
        }
        assertFalse("resolveSourceTopChrome must observe snapshot version", resolveReads.isEmpty())

        val appliedChanges = mutableListOf<Set<Any>>()
        val handle = Snapshot.registerApplyObserver { changed, _ ->
            appliedChanges.add(changed)
        }
        try {
            registry.registerSourceTopChrome(key, state)
            Snapshot.sendApplyNotifications()
            assertTrue(
                "registerSourceTopChrome must invalidate snapshot state observed by resolveSourceTopChrome",
                appliedChanges.any { changed -> changed.any { it in resolveReads } },
            )
            assertSame(state, registry.resolveSourceTopChrome(key))

            appliedChanges.clear()
            registry.unregisterSourceTopChrome(key, state)
            Snapshot.sendApplyNotifications()
            assertTrue(
                "unregisterSourceTopChrome must invalidate snapshot state observed by resolveSourceTopChrome",
                appliedChanges.any { changed -> changed.any { it in resolveReads } },
            )
            assertNull(registry.resolveSourceTopChrome(key))
        } finally {
            handle.dispose()
        }
    }

    @Test
    fun disposingSourceAWhileRetiringFlightHoldsCapturedPainterPreservesActiveSessionB() {
        val clock = ManualFrameClock()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined + clock)
        val controller = AlbumZoomController(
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
            val painterA = ColorPainter(Color.Red)
            val painterB = ColorPainter(Color.Cyan)
            val sourceKeyA = "home_alb_A"
            val sourceKeyB = "home_alb_B"

            controller.registerSourceCoverPainter(sourceKeyA, painterA)
            controller.registerSourceCoverPainter(sourceKeyB, painterB)

            controller.open(testAlbum("A"), testAnchor(sourceKeyA, left = 60f))
            clock.advanceFrames(120)
            assertEquals(JellyZoomPhase.SETTLED, controller.phase)

            controller.dismissWithSpring()
            clock.advanceFrames(4)
            assertEquals(JellyZoomPhase.CLOSING, controller.phase)

            // Open B mid-close so A is demoted into retiringFlights with its captured coverPainter.
            controller.open(testAlbum("B"), testAnchor(sourceKeyB, left = 540f))
            assertEquals(1, controller.retiringFlights.size)
            val retiringA = controller.retiringFlights.single()
            assertEquals(sourceKeyA, retiringA.anchor.sourceKey)
            assertSame(painterA, retiringA.coverPainter)

            // Disposing source A removes A from the registry without affecting retiring A's
            // captured painter or active session B's painter and visibility state.
            controller.onSourceArtworkDisposed(sourceKeyA)
            assertNull(controller.resolveSourceCoverPainter(sourceKeyA))
            assertSame(painterA, retiringA.coverPainter)
            assertTrue(retiringA.isOffscreenDissolving)

            assertSame(painterB, controller.resolveSourceCoverPainter(sourceKeyB))
            assertTrue(controller.isActive)
            assertEquals(sourceKeyB, controller.activeAnchor?.sourceKey)
            assertFalse(controller.isOffscreenDissolving)
            assertTrue(controller.isSourceHidden(sourceKeyB))
        } finally {
            scope.cancel()
        }
    }
}
