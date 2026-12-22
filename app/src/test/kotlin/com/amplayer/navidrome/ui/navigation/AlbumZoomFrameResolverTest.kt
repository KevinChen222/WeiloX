package com.amplayer.navidrome.ui.navigation

import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import com.amplayer.navidrome.core.jelly.JellyZoomFrame
import com.amplayer.navidrome.core.jelly.JellyZoomPhase
import com.amplayer.navidrome.core.jelly.JellyZoomTransitionMath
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
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class AlbumZoomFrameResolverTest {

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
    fun resolveAlbumZoomHostFrameGeometryValidatesViewportAppliesFallbacksAndClampsHero() {
        for (invalid in listOf(
            Size(0f, 2400f),
            Size(1080f, 0f),
            Size(-10f, 2400f),
            Size(1080f, -1f),
            Size(Float.NaN, 2400f),
            Size(1080f, Float.POSITIVE_INFINITY),
            Size(Float.NEGATIVE_INFINITY, 2400f),
        )) {
            assertNull(
                "Invalid viewport $invalid must resolve to null",
                resolveAlbumZoomHostFrameGeometry(
                    hostViewportSize = invalid,
                    densityPxPerDp = 3f,
                    screenCornerRadiusPx = 108f,
                    defaultHeroBoundsInHost = Rect.Zero,
                    heroVisibleTopBoundaryPx = 267f,
                ),
            )
        }

        // Non-finite / non-positive density falls back to 1f and screen corner falls back to 36f * dp.
        val fallbackDefaults = resolveAlbumZoomHostFrameGeometry(
            hostViewportSize = Size(400f, 900f),
            densityPxPerDp = Float.NaN,
            screenCornerRadiusPx = 0f,
            defaultHeroBoundsInHost = Rect.Zero,
            heroVisibleTopBoundaryPx = 90f,
        )
        assertNotNull(fallbackDefaults)
        assertEquals(Rect(0f, 0f, 400f, 900f), fallbackDefaults!!.fullRect)
        assertEquals(1f, fallbackDefaults.densityPxPerDp, 1e-4f)
        assertEquals(36f, fallbackDefaults.screenCornerPx, 1e-4f)
        val expectedMidSize = 400f * 0.677f
        val expectedMidTop = (90f - 50f) + 74f
        assertEquals(
            Rect(
                left = (400f - expectedMidSize) * 0.5f,
                top = expectedMidTop,
                right = (400f + expectedMidSize) * 0.5f,
                bottom = expectedMidTop + expectedMidSize,
            ),
            fallbackDefaults.fallbackHeroRect,
        )

        // Narrow viewport clamps fallback hero size up to 240dp; wide viewport clamps down to 304dp.
        val narrow = resolveAlbumZoomHostFrameGeometry(
            hostViewportSize = Size(300f, 800f),
            densityPxPerDp = 1f,
            screenCornerRadiusPx = Float.POSITIVE_INFINITY,
            defaultHeroBoundsInHost = Rect.Zero,
            heroVisibleTopBoundaryPx = 20f,
        )!!
        assertEquals(36f, narrow.screenCornerPx, 1e-4f)
        assertEquals(240f, narrow.fallbackHeroRect.width, 1e-4f)
        assertEquals(240f, narrow.fallbackHeroRect.height, 1e-4f)
        assertEquals(74f, narrow.fallbackHeroRect.top, 1e-4f)

        val wide = resolveAlbumZoomHostFrameGeometry(
            hostViewportSize = Size(1600f, 2400f),
            densityPxPerDp = 3f,
            screenCornerRadiusPx = 96f,
            defaultHeroBoundsInHost = Rect.Zero,
            heroVisibleTopBoundaryPx = 267f,
        )!!
        assertEquals(96f, wide.screenCornerPx, 1e-4f)
        assertEquals(304f * 3f, wide.fallbackHeroRect.width, 1e-4f)
        assertEquals(304f * 3f, wide.fallbackHeroRect.height, 1e-4f)

        // Explicit non-empty defaultHeroBoundsInHost bypasses estimation.
        val explicitHero = Rect(180f, 300f, 900f, 1020f)
        val explicit = resolveAlbumZoomHostFrameGeometry(
            hostViewportSize = Size(1080f, 2400f),
            densityPxPerDp = 3f,
            screenCornerRadiusPx = 108f,
            defaultHeroBoundsInHost = explicitHero,
            heroVisibleTopBoundaryPx = 267f,
        )!!
        assertEquals(explicitHero, explicit.fallbackHeroRect)
    }

    @Test
    fun resolveAlbumZoomFrameForTranslatesRootOriginAndSuppressesVisibleClipOnOpeningOrigin() {
        val geometry = resolveAlbumZoomHostFrameGeometry(
            hostViewportSize = Size(1080f, 2400f),
            densityPxPerDp = 3f,
            screenCornerRadiusPx = 108f,
            defaultHeroBoundsInHost = Rect.Zero,
            heroVisibleTopBoundaryPx = 267f,
        )!!
        val hostOrigin = Offset(40f, 120f)
        val sourceInRoot = Rect(100f, 920f, 520f, 1340f)
        val visibleSliceInRoot = Rect(100f, 1040f, 520f, 1340f)
        val memo = AlbumZoomFrameMemo()

        val clippedFrame = resolveAlbumZoomFrameFor(
            geometry = geometry,
            hostOriginInRoot = hostOrigin,
            p = 0f,
            offset = Offset.Zero,
            phase = JellyZoomPhase.OPENING,
            latched = false,
            handoff = false,
            useOpeningOrigin = false,
            openingScrimAlpha = 0f,
            heroRect = geometry.fallbackHeroRect,
            sourceBoundsInRoot = sourceInRoot,
            sourceVisibleBoundsInRoot = visibleSliceInRoot,
            sourceCornerDp = 12f,
            closingOriginRect = null,
            closingOriginCornerPx = null,
            closingFromScrolledHero = false,
            closingFromMidOpen = false,
            reversingFromTightClose = false,
            memo = memo,
        )!!
        val expectedHostSource = Rect(60f, 800f, 480f, 1220f)
        assertEquals(expectedHostSource.left, clippedFrame.artworkRect.left, 1e-3f)
        assertEquals(expectedHostSource.top, clippedFrame.artworkRect.top, 1e-3f)
        assertEquals(expectedHostSource.right, clippedFrame.artworkRect.right, 1e-3f)
        assertEquals(expectedHostSource.bottom, clippedFrame.artworkRect.bottom, 1e-3f)
        assertNotNull(
            "useOpeningOrigin=false must preserve shifted sourceVisibleBoundsInRoot clip",
            clippedFrame.viewportClipRect,
        )
        assertEquals(
            visibleSliceInRoot.top - hostOrigin.y,
            clippedFrame.viewportClipRect!!.top,
            1e-3f,
        )

        val openingOriginFrame = resolveAlbumZoomFrameFor(
            geometry = geometry,
            hostOriginInRoot = hostOrigin,
            p = 0f,
            offset = Offset.Zero,
            phase = JellyZoomPhase.OPENING,
            latched = false,
            handoff = false,
            useOpeningOrigin = true,
            openingScrimAlpha = 0.55f,
            heroRect = geometry.fallbackHeroRect,
            sourceBoundsInRoot = sourceInRoot,
            sourceVisibleBoundsInRoot = visibleSliceInRoot,
            sourceCornerDp = 12f,
            closingOriginRect = null,
            closingOriginCornerPx = null,
            closingFromScrolledHero = false,
            closingFromMidOpen = false,
            reversingFromTightClose = false,
            memo = memo,
        )!!
        assertEquals(expectedHostSource.left, openingOriginFrame.artworkRect.left, 1e-3f)
        assertEquals(expectedHostSource.top, openingOriginFrame.artworkRect.top, 1e-3f)
        assertNull(
            "useOpeningOrigin=true must suppress sourceVisibleBoundsInRoot clip",
            openingOriginFrame.viewportClipRect,
        )
    }

    @Test
    fun albumZoomFrameMemoHitsCacheForIdenticalKeysAndRecomputesOnAnyKeyChangeOrClear() {
        val memo = AlbumZoomFrameMemo()
        val baseFull = Rect(0f, 0f, 1080f, 2400f)
        val baseSource = Rect(60f, 800f, 480f, 1220f)
        val baseHero = Rect(174f, 300f, 906f, 1032f)
        var computeCalls = 0

        fun query(
            p: Float = 0.4f,
            offset: Offset = Offset.Zero,
            phase: JellyZoomPhase = JellyZoomPhase.OPENING,
            latched: Boolean = false,
            source: Rect = baseSource,
            sourceVisible: Rect? = null,
            hero: Rect = baseHero,
            full: Rect = baseFull,
            closingOrigin: Rect? = null,
            closingCorner: Float? = null,
            closingFromScrolledHero: Boolean = false,
            closingFromMidOpen: Boolean = false,
            reversingFromTightClose: Boolean = false,
            sourceCornerDp: Float = 12f,
            screenCornerPx: Float = 108f,
            densityPxPerDp: Float = 3f,
            handoff: Boolean = false,
            openingFromFloatingPreview: Boolean = false,
            openingScrimAlpha: Float = 0f,
        ): JellyZoomFrame = memo.getOrCompute(
            p = p,
            offset = offset,
            phase = phase,
            latched = latched,
            source = source,
            sourceVisible = sourceVisible,
            hero = hero,
            full = full,
            closingOrigin = closingOrigin,
            closingCorner = closingCorner,
            closingFromScrolledHero = closingFromScrolledHero,
            closingFromMidOpen = closingFromMidOpen,
            reversingFromTightClose = reversingFromTightClose,
            sourceCornerDp = sourceCornerDp,
            screenCornerPx = screenCornerPx,
            densityPxPerDp = densityPxPerDp,
            isHandingOffToNavPush = handoff,
            isOpeningFromFloatingPreview = openingFromFloatingPreview,
            openingScrimAlpha = openingScrimAlpha,
        ) {
            computeCalls += 1
            JellyZoomTransitionMath.computeFrame(
                rawProgress = p,
                offsetPx = offset,
                phase = phase,
                sourceArtworkRect = source,
                fullViewportRect = full,
                targetHeroArtworkRect = hero,
                sourceCornerDp = sourceCornerDp,
                screenCornerRadiusPx = screenCornerPx,
                densityPxPerDp = densityPxPerDp,
                settledHandoffLatched = latched,
                closingOriginRect = closingOrigin,
                closingOriginCornerPx = closingCorner,
                sourceVisibleRect = sourceVisible,
                closingFromScrolledHero = closingFromScrolledHero,
                closingFromMidOpen = closingFromMidOpen,
                reversingFromTightClose = reversingFromTightClose,
            )
        }

        val initial = query()
        assertEquals(1, computeCalls)
        assertSame(initial, query())
        assertEquals(1, computeCalls)

        // Changing any of the 19 keys must recompute; calling again with the same args hits cache.
        val mutations: List<() -> JellyZoomFrame> = listOf(
            { query(p = 0.5f) },
            { query(offset = Offset(10f, 20f)) },
            { query(phase = JellyZoomPhase.CLOSING) },
            { query(latched = true) },
            { query(source = Rect(80f, 800f, 500f, 1220f)) },
            { query(sourceVisible = Rect(60f, 850f, 480f, 1220f)) },
            { query(hero = Rect(180f, 320f, 900f, 1040f)) },
            { query(full = Rect(0f, 0f, 1280f, 2800f)) },
            { query(closingOrigin = Rect(100f, 400f, 800f, 1100f)) },
            { query(closingCorner = 24f) },
            { query(closingFromScrolledHero = true) },
            { query(closingFromMidOpen = true) },
            { query(reversingFromTightClose = true) },
            { query(sourceCornerDp = 18f) },
            { query(screenCornerPx = 96f) },
            { query(densityPxPerDp = 2.5f) },
            { query(handoff = true) },
            { query(openingFromFloatingPreview = true) },
            { query(openingScrimAlpha = 0.35f) },
        )

        var expectedCalls = 1
        for (mutate in mutations) {
            val mutated = mutate()
            expectedCalls += 1
            assertEquals(expectedCalls, computeCalls)
            assertSame(mutated, mutate())
            assertEquals(expectedCalls, computeCalls)
        }

        val beforeClear = query()
        expectedCalls += 1
        assertEquals(expectedCalls, computeCalls)
        memo.clear()
        val afterClear = query()
        expectedCalls += 1
        assertEquals(expectedCalls, computeCalls)
        assertNotSame(beforeClear, afterClear)
    }

    @Test
    fun retiringFlightCompletionNeverClearsNewActiveSessionOrHiddenSourceKey() {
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
            val sourceA = "home_alb_A"
            val sourceB = "home_alb_B"
            val anchorA = testAnchor(sourceA, left = 60f)
            val anchorB = testAnchor(sourceB, left = 540f)

            controller.open(testAlbum("A"), anchorA)
            val sessionA = controller.openSessionId
            clock.advanceFrames(120)
            assertEquals(JellyZoomPhase.SETTLED, controller.phase)
            assertTrue(controller.isSessionActive(sessionA))
            assertTrue(controller.isSourceHidden(sourceA))

            controller.dismissWithSpring()
            clock.advanceFrames(4)
            assertEquals(JellyZoomPhase.CLOSING, controller.phase)

            // Open B mid-close: A moves to retiringFlights while B gets a fresh session id.
            controller.open(testAlbum("B"), anchorB)
            val sessionB = controller.openSessionId
            assertNotEquals(sessionA, sessionB)
            assertFalse(controller.isSessionActive(sessionA))
            assertTrue(controller.isSessionActive(sessionB))
            assertEquals(1, controller.retiringFlights.size)
            val retiringA = controller.retiringFlights.single()
            assertEquals(sourceA, retiringA.anchor.sourceKey)

            assertTrue(controller.isSourceHidden(sourceA))
            assertTrue(controller.isSourceHidden(sourceB))
            assertNotNull(controller.resolveCurrentFrame())
            assertNotNull(controller.resolveRetiringFrame(retiringA))

            // Let retiring A finish completely while B settles; A's cleanup must never touch B.
            clock.advanceFrames(150)
            assertTrue(controller.retiringFlights.isEmpty())
            assertFalse(controller.isSourceHidden(sourceA))

            assertTrue(controller.isActive)
            assertTrue(controller.isSessionActive(sessionB))
            assertFalse(controller.isSessionActive(sessionA))
            assertEquals(anchorB, controller.activeAnchor)
            assertTrue(controller.isSourceHidden(sourceB))
            assertNotNull(controller.resolveCurrentFrame())
        } finally {
            scope.cancel()
        }
    }
}
