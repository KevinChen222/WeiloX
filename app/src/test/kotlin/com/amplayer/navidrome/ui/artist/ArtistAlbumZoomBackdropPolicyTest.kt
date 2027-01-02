package com.amplayer.navidrome.ui.artist

import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import com.amplayer.navidrome.core.jelly.JellyZoomPhase
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.ui.artist.ios27.IOS27_HERO_OPAQUE_VEIL_THRESHOLD
import com.amplayer.navidrome.ui.artist.ios27.computeIos27HeroBlurProgress
import com.amplayer.navidrome.ui.artist.ios27.computeIos27HeroScrimProgress
import com.amplayer.navidrome.ui.artist.ios27.computeIos27HeroVeilAlpha
import com.amplayer.navidrome.ui.artist.ios27.shouldCacheHalfScrolledIos27HeroDuringAlbumZoom
import com.amplayer.navidrome.ui.artist.ios27.shouldSkipIos27HeroBlur
import com.amplayer.navidrome.ui.navigation.AlbumZoomAnchor
import com.amplayer.navidrome.ui.navigation.AlbumZoomController
import com.amplayer.navidrome.ui.navigation.AlbumZoomTopChromeKey
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.suspendCancellableCoroutine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.coroutines.resume

class ArtistAlbumZoomBackdropPolicyTest {

    private class ManualFrameClock : MonotonicFrameClock {
        private var currentNanos = 0L
        private val pending = ArrayDeque<Pair<CancellableContinuation<Any?>, (Long) -> Any?>>()

        override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R =
            suspendCancellableCoroutine { cont ->
                @Suppress("UNCHECKED_CAST")
                val entry = (cont as CancellableContinuation<Any?>) to (onFrame as (Long) -> Any?)
                pending.addLast(entry)
                cont.invokeOnCancellation { pending.remove(entry) }
            }

        fun advanceFrames(count: Int, stepNanos: Long = 8_333_333L) {
            repeat(count) {
                currentNanos += stepNanos
                val batch = ArrayList<Pair<CancellableContinuation<Any?>, (Long) -> Any?>>(pending.size)
                while (pending.isNotEmpty()) batch.add(pending.removeFirst())
                for ((cont, callback) in batch) {
                    if (cont.isActive) cont.resume(callback(currentNanos))
                }
            }
        }
    }

    @Test
    fun `shouldSuppressArtistTopChromeBackdropForAlbumZoom suppresses strictly SETTLED and keeps CLOSING glass active`() {
        // Inactive zoom never suppresses
        for (phase in JellyZoomPhase.entries) {
            assertFalse(
                shouldSuppressArtistTopChromeBackdropForAlbumZoom(
                    isActive = false,
                    phase = phase,
                ),
            )
        }
        // Active non-SETTLED phases (including OPENING and CLOSING) never suppress so frozen glass stays visible
        for (phase in JellyZoomPhase.entries.filter { it != JellyZoomPhase.SETTLED }) {
            assertFalse(
                "Phase $phase must not suppress top-chrome backdrop",
                shouldSuppressArtistTopChromeBackdropForAlbumZoom(
                    isActive = true,
                    phase = phase,
                ),
            )
        }
        // Active SETTLED suppresses while artist screen is fully occluded
        assertTrue(
            shouldSuppressArtistTopChromeBackdropForAlbumZoom(
                isActive = true,
                phase = JellyZoomPhase.SETTLED,
            ),
        )
        // Null controller helper returns false
        assertFalse(shouldSuppressArtistTopChromeBackdropForAlbumZoom(controller = null))
    }

    @Test
    fun `artist top-chrome stays enabled and frozen during CLOSING regardless of scroll state`() {
        val clock = ManualFrameClock()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined + clock)
        try {
            val controller = AlbumZoomController(scope = scope) { clock.withFrameNanos { } }.apply {
                hostViewportSize = Size(1080f, 2400f)
                hostOriginInRoot = Offset.Zero
                screenCornerRadiusPx = 108f
                heroVisibleTopBoundaryPx = 220f
                bottomChromeExclusionPx = 280f
                densityPxPerDp = 3f
                isHostComposed = true
            }
            val artistKey = AlbumZoomTopChromeKey(stableId = "artist_detail")
            val anchor = AlbumZoomAnchor(
                sourceKey = "artist_album_1",
                boundsInRoot = Rect(60f, 1100f, 480f, 1520f),
                cornerRadiusDp = 12f,
                topChromeKey = artistKey,
            )
            val album = Album(
                id = "artist-album-1",
                serverId = ServerId("srv-artist"),
                title = "Artist Album",
                displayArtist = "Artist",
                coverArtId = "cov-1",
            )

            // OPENING: glass stays enabled + sampling enabled + frozen
            controller.open(album, anchor)
            val openingSuppressed = shouldSuppressArtistTopChromeBackdropForAlbumZoom(controller)
            val openingEnabled = shouldEnableArtistTopChromeBackdrop(openingSuppressed, browseBackdropAllowed = true)
            assertFalse(openingSuppressed)
            assertTrue(openingEnabled)
            assertTrue(shouldSampleArtistTopChromeGlass(openingEnabled, hasBlockingOverlay = false))
            assertTrue(shouldFreezeArtistTopChromeBackdrop(false, false, controller.shouldFreezeSourceTopChromeBackdrop(artistKey)))

            // SETTLED: suppressed while fully occluded
            clock.advanceFrames(120)
            assertEquals(JellyZoomPhase.SETTLED, controller.phase)
            val settledSuppressed = shouldSuppressArtistTopChromeBackdropForAlbumZoom(controller)
            val settledEnabled = shouldEnableArtistTopChromeBackdrop(settledSuppressed, browseBackdropAllowed = true)
            assertTrue(settledSuppressed)
            assertFalse(settledEnabled)
            assertFalse(shouldSampleArtistTopChromeGlass(settledEnabled, hasBlockingOverlay = false))
            assertTrue(shouldFreezeArtistTopChromeBackdrop(false, false, controller.shouldFreezeSourceTopChromeBackdrop(artistKey)))

            // Un-scrolled CLOSING: NOT suppressed (keeps topBarBackdropEnabled=true & canSample=true), still frozen!
            controller.dismissWithSpring()
            assertEquals(JellyZoomPhase.CLOSING, controller.phase)
            assertFalse(controller.hasActiveSourceScrolled())
            val closingSuppressed = shouldSuppressArtistTopChromeBackdropForAlbumZoom(controller)
            val closingEnabled = shouldEnableArtistTopChromeBackdrop(closingSuppressed, browseBackdropAllowed = true)
            assertFalse(closingSuppressed)
            assertTrue(closingEnabled)
            assertTrue(shouldSampleArtistTopChromeGlass(closingEnabled, hasBlockingOverlay = false))
            assertTrue(shouldFreezeArtistTopChromeBackdrop(false, false, controller.shouldFreezeSourceTopChromeBackdrop(artistKey)))

            // Scrolled CLOSING: still NOT suppressed, and freeze lifts immediately for live scroll glass
            controller.updateLiveSourceBounds(anchor.sourceKey, Rect(60f, 1180f, 480f, 1600f))
            assertTrue(controller.hasActiveSourceScrolled())
            val scrolledClosingSuppressed = shouldSuppressArtistTopChromeBackdropForAlbumZoom(controller)
            val scrolledClosingEnabled = shouldEnableArtistTopChromeBackdrop(scrolledClosingSuppressed, browseBackdropAllowed = true)
            assertFalse(scrolledClosingSuppressed)
            assertTrue(scrolledClosingEnabled)
            assertTrue(shouldSampleArtistTopChromeGlass(scrolledClosingEnabled, hasBlockingOverlay = false))
            assertFalse(shouldFreezeArtistTopChromeBackdrop(false, false, controller.shouldFreezeSourceTopChromeBackdrop(artistKey)))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `shouldEnableArtistTopChromeBackdrop combines occlusion and browseBackdropAllowed`() {
        assertTrue(shouldEnableArtistTopChromeBackdrop(isOccludedByAlbumZoom = false, browseBackdropAllowed = true))
        assertFalse(shouldEnableArtistTopChromeBackdrop(isOccludedByAlbumZoom = true, browseBackdropAllowed = true))
        assertFalse(shouldEnableArtistTopChromeBackdrop(isOccludedByAlbumZoom = false, browseBackdropAllowed = false))
        assertFalse(shouldEnableArtistTopChromeBackdrop(isOccludedByAlbumZoom = true, browseBackdropAllowed = false))
    }

    @Test
    fun `shouldFreezeArtistTopChromeBackdrop freezes during nav, section, and AlbumZoom without inverted regression`() {
        // Idle resting/scrolling stays unfrozen for live 120Hz glass
        assertFalse(
            shouldFreezeArtistTopChromeBackdrop(
                isNavTransitioning = false,
                isSectionTransitioning = false,
                shouldFreezeSourceTopChrome = false,
            ),
        )
        // Regression test: AlbumZoom alone MUST freeze (previously inverted by `&& !albumZoomActive`)
        assertTrue(
            shouldFreezeArtistTopChromeBackdrop(
                isNavTransitioning = false,
                isSectionTransitioning = false,
                shouldFreezeSourceTopChrome = true,
            ),
        )
        // Nav slide + AlbumZoom active MUST stay frozen (previously inverted by `&& !albumZoomActive`)
        assertTrue(
            shouldFreezeArtistTopChromeBackdrop(
                isNavTransitioning = true,
                isSectionTransitioning = false,
                shouldFreezeSourceTopChrome = true,
            ),
        )
        assertTrue(
            shouldFreezeArtistTopChromeBackdrop(
                isNavTransitioning = true,
                isSectionTransitioning = false,
                shouldFreezeSourceTopChrome = false,
            ),
        )
        assertTrue(
            shouldFreezeArtistTopChromeBackdrop(
                isNavTransitioning = false,
                isSectionTransitioning = true,
                shouldFreezeSourceTopChrome = false,
            ),
        )
        assertTrue(
            shouldFreezeArtistTopChromeBackdrop(
                isNavTransitioning = false,
                isSectionTransitioning = true,
                shouldFreezeSourceTopChrome = true,
            ),
        )
    }

    @Test
    fun `shouldSampleArtistTopChromeGlass honors topBarBackdropEnabled, overlay, and transition pause`() {
        // Normal live or frozen OPENING/CLOSING state allows sampling (frozen consumers blit cached layer)
        assertTrue(
            shouldSampleArtistTopChromeGlass(
                topBarBackdropEnabled = true,
                hasBlockingOverlay = false,
                isTransitionPaused = false,
            ),
        )
        // Suppressed during SETTLED / browseBackdropAllowed=false
        assertFalse(
            shouldSampleArtistTopChromeGlass(
                topBarBackdropEnabled = false,
                hasBlockingOverlay = false,
                isTransitionPaused = false,
            ),
        )
        // Suppressed while biography dialog covers the artist screen
        assertFalse(
            shouldSampleArtistTopChromeGlass(
                topBarBackdropEnabled = true,
                hasBlockingOverlay = true,
                isTransitionPaused = false,
            ),
        )
        // Scrim pauses during nav/section slides while pinned buttons can stay enabled
        assertFalse(
            shouldSampleArtistTopChromeGlass(
                topBarBackdropEnabled = true,
                hasBlockingOverlay = false,
                isTransitionPaused = true,
            ),
        )
    }

    @Test
    fun `ios27 veilAlpha preserves early curve and converges smoothly and monotonically to 1_0`() {
        // Boundary and key points on API 31+ (supportsHardwareBlur = true)
        assertEquals(0f, computeIos27HeroVeilAlpha(0.0f), 1e-5f)
        assertEquals(0.46f, computeIos27HeroVeilAlpha(0.5f), 1e-5f)
        assertEquals(0.782f, computeIos27HeroVeilAlpha(0.85f), 1e-5f)
        val at095 = computeIos27HeroVeilAlpha(0.95f)
        assertTrue("Expected smooth tail convergence at 0.95 (got $at095)", at095 in 0.92f..0.95f)
        assertEquals(1.0f, computeIos27HeroVeilAlpha(1.0f), 1e-5f)

        // Clamping & non-finite safety (pull-to-zoom negative inputs, NaN, Infinity)
        assertEquals(0f, computeIos27HeroVeilAlpha(-0.25f), 1e-5f)
        assertEquals(0f, computeIos27HeroVeilAlpha(Float.NaN), 1e-5f)
        assertEquals(0f, computeIos27HeroVeilAlpha(Float.POSITIVE_INFINITY), 1e-5f)
        assertEquals(1f, computeIos27HeroVeilAlpha(1.5f), 1e-5f)

        // Dense monotonic & C1 continuity check across [0, 1] (zero jumps or cliffs)
        val samples = (0..100).map { step -> computeIos27HeroVeilAlpha(step / 100f) }
        assertEquals(0f, samples.first(), 1e-5f)
        assertEquals(1f, samples.last(), 1e-5f)
        for (i in 0 until samples.lastIndex) {
            val delta = samples[i + 1] - samples[i]
            assertTrue("Expected strictly increasing veilAlpha at step $i (delta=$delta)", delta > 0f)
            assertTrue("Unexpected veilAlpha jump $delta at step $i", delta < 0.025f)
        }

        // Pull-to-zoom negative scroll through scroll->scrim->veil pipeline stays 0f
        val widthPx = 1080f
        val negativeScrollScrim = computeIos27HeroScrimProgress(-120f, widthPx)
        val negativeScrollBlur = computeIos27HeroBlurProgress(-120f, widthPx)
        assertEquals(0f, computeIos27HeroVeilAlpha(negativeScrollScrim, negativeScrollBlur, supportsHardwareBlur = true), 1e-5f)
        assertEquals(0f, computeIos27HeroVeilAlpha(negativeScrollScrim, negativeScrollBlur, supportsHardwareBlur = false), 1e-5f)

        // API < 31 retains fallback blur scrim boost and clamps cleanly to 1.0f
        val legacyMid = computeIos27HeroVeilAlpha(scrimProgress = 0.2f, blurProgress = 1.0f, supportsHardwareBlur = false)
        assertEquals(0.2f * 0.92f + 0.45f, legacyMid, 1e-4f)
        assertEquals(1.0f, computeIos27HeroVeilAlpha(scrimProgress = 0.9f, blurProgress = 1.0f, supportsHardwareBlur = false), 1e-5f)
    }

    @Test
    fun `shouldSkipIos27HeroBlur unloads hardware blur strictly once veil is opaque`() {
        assertFalse(shouldSkipIos27HeroBlur(0f))
        assertFalse(shouldSkipIos27HeroBlur(0.5f))
        assertFalse(shouldSkipIos27HeroBlur(0.92f))
        assertFalse(shouldSkipIos27HeroBlur(0.998f))
        assertFalse(shouldSkipIos27HeroBlur(Float.NaN))
        assertFalse(shouldSkipIos27HeroBlur(-1f))
        assertTrue(shouldSkipIos27HeroBlur(IOS27_HERO_OPAQUE_VEIL_THRESHOLD))
        assertTrue(shouldSkipIos27HeroBlur(0.9995f))
        assertTrue(shouldSkipIos27HeroBlur(1.0f))

        // Scroll pipeline check: top/mid scroll keeps hero active; discography (>= 0.85W) skips blur
        val widthPx = 1080f
        val topVeil = computeIos27HeroVeilAlpha(computeIos27HeroScrimProgress(0f, widthPx))
        val midVeil = computeIos27HeroVeilAlpha(computeIos27HeroScrimProgress(widthPx * 0.65f, widthPx))
        val albumsVeil = computeIos27HeroVeilAlpha(computeIos27HeroScrimProgress(widthPx * 0.85f, widthPx))
        val deepAlbumsVeil = computeIos27HeroVeilAlpha(computeIos27HeroScrimProgress(widthPx * 2.0f, widthPx))
        assertFalse(shouldSkipIos27HeroBlur(topVeil))
        assertFalse(shouldSkipIos27HeroBlur(midVeil))
        assertTrue(shouldSkipIos27HeroBlur(albumsVeil))
        assertTrue(shouldSkipIos27HeroBlur(deepAlbumsVeil))
    }

    @Test
    fun `shouldCacheHalfScrolledIos27HeroDuringAlbumZoom activates only for visible blurred hero during static zoom flight`() {
        // Half-scrolled, active blur, non-opaque veil, transitioning, un-scrolled, no overscroll -> true
        assertTrue(
            shouldCacheHalfScrolledIos27HeroDuringAlbumZoom(
                supportsHardwareBlur = true,
                blurProgress = 0.6f,
                veilAlpha = 0.46f,
                isAlbumZoomTransitioning = true,
                hasAlbumZoomSourceScrolled = false,
                overscrollShiftPx = 0f,
            ),
        )
        // Idle (no AlbumZoom) -> false (0 idle VRAM)
        assertFalse(
            shouldCacheHalfScrolledIos27HeroDuringAlbumZoom(
                supportsHardwareBlur = true,
                blurProgress = 0.6f,
                veilAlpha = 0.46f,
                isAlbumZoomTransitioning = false,
                hasAlbumZoomSourceScrolled = false,
                overscrollShiftPx = 0f,
            ),
        )
        // Top of page (blur inactive) -> false (0 VRAM)
        assertFalse(
            shouldCacheHalfScrolledIos27HeroDuringAlbumZoom(
                supportsHardwareBlur = true,
                blurProgress = 0f,
                veilAlpha = 0f,
                isAlbumZoomTransitioning = true,
                hasAlbumZoomSourceScrolled = false,
                overscrollShiftPx = 0f,
            ),
        )
        // Scrolled into albums (veil opaque, hero blur skipped) -> false (0 VRAM)
        assertFalse(
            shouldCacheHalfScrolledIos27HeroDuringAlbumZoom(
                supportsHardwareBlur = true,
                blurProgress = 1f,
                veilAlpha = 1f,
                isAlbumZoomTransitioning = true,
                hasAlbumZoomSourceScrolled = false,
                overscrollShiftPx = 0f,
            ),
        )
        // User scrolled Layer 0 during zoom -> false (resume live scroll blur)
        assertFalse(
            shouldCacheHalfScrolledIos27HeroDuringAlbumZoom(
                supportsHardwareBlur = true,
                blurProgress = 0.8f,
                veilAlpha = 0.5f,
                isAlbumZoomTransitioning = true,
                hasAlbumZoomSourceScrolled = true,
                overscrollShiftPx = 0f,
            ),
        )
        // Active overscroll pull -> false
        assertFalse(
            shouldCacheHalfScrolledIos27HeroDuringAlbumZoom(
                supportsHardwareBlur = true,
                blurProgress = 0.5f,
                veilAlpha = 0.2f,
                isAlbumZoomTransitioning = true,
                hasAlbumZoomSourceScrolled = false,
                overscrollShiftPx = 12f,
            ),
        )
        // API < 31 without hardware blur -> false
        assertFalse(
            shouldCacheHalfScrolledIos27HeroDuringAlbumZoom(
                supportsHardwareBlur = false,
                blurProgress = 0.8f,
                veilAlpha = 0.5f,
                isAlbumZoomTransitioning = true,
                hasAlbumZoomSourceScrolled = false,
                overscrollShiftPx = 0f,
            ),
        )
    }

    @Test
    fun `createArtistTopChromeOverlayPatch returns null without controller and stable non-null callback with controller`() {
        val key = AlbumZoomTopChromeKey()
        assertNull(createArtistTopChromeOverlayPatch(albumZoomController = null, topChromeKey = key))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val controller = AlbumZoomController(scope = scope)
            assertNotNull(createArtistTopChromeOverlayPatch(albumZoomController = controller, topChromeKey = key))
            assertFalse(shouldSuppressArtistTopChromeBackdropForAlbumZoom(controller))
        } finally {
            scope.cancel()
        }
    }
}
