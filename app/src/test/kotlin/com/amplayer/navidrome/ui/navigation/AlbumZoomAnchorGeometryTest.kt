package com.amplayer.navidrome.ui.navigation

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import com.amplayer.navidrome.core.jelly.JellyZoomPhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AlbumZoomAnchorGeometryTest {

    @Test
    fun `computeUnclippedBoundsInRoot preserves full offscreen square geometry without parent clipping`() {
        val unclipped = computeUnclippedBoundsInRoot(
            topLeft = Offset(-210f, 700f),
            bottomRight = Offset(258f, 1168f),
        )
        assertEquals(-210f, unclipped.left, 0.01f)
        assertEquals(700f, unclipped.top, 0.01f)
        assertEquals(258f, unclipped.right, 0.01f)
        assertEquals(1168f, unclipped.bottom, 0.01f)
        assertEquals(468f, unclipped.width, 0.01f)
        assertEquals(468f, unclipped.height, 0.01f)
    }

    @Test
    fun `computeUnclippedBoundsInRoot rejects degenerate or non-finite coordinates`() {
        assertEquals(
            Rect.Zero,
            computeUnclippedBoundsInRoot(Offset(Float.NaN, 10f), Offset(200f, 200f)),
        )
        assertEquals(
            Rect.Zero,
            computeUnclippedBoundsInRoot(Offset(100f, 100f), Offset(100f, 200f)),
        )
    }

    @Test
    fun `AlbumTileBoundsRef toAnchor carries both unclipped full bounds and clipped visible slice`() {
        val ref = AlbumTileBoundsRef()
        assertNull(ref.toAnchor(sourceKey = "library_all_albums_RECENTLY_ADDED_a1", cornerRadiusDp = 10f))

        val fullSquare = Rect(60f, 110f, 480f, 530f)
        val visibleSlice = Rect(60f, 260f, 480f, 530f)
        ref.boundsInRoot = fullSquare
        ref.visibleBoundsInRoot = visibleSlice

        val anchor = ref.toAnchor(
            sourceKey = "library_all_albums_RECENTLY_ADDED_a1",
            cornerRadiusDp = 10f,
        )
        assertNotNull(anchor)
        assertEquals("library_all_albums_RECENTLY_ADDED_a1", anchor!!.sourceKey)
        assertEquals(fullSquare, anchor.boundsInRoot)
        assertEquals(visibleSlice, anchor.visibleBoundsInRoot)
        assertEquals(10f, anchor.cornerRadiusDp, 0.001f)
    }

    @Test
    fun `applyTopOcclusionToVisibleRect clamps cards tucked behind pinned top bar without altering unclipped square`() {
        val fullSquare = Rect(580f, 84f, 1048f, 552f)
        val unclippedVisible = Rect(580f, 84f, 1048f, 552f)

        // When AmPinnedGlassTopBar ends at y=252px, top of visible slice must clamp to 252px
        val clamped = applyTopOcclusionToVisibleRect(
            unclippedBoundsInRoot = fullSquare,
            visibleBoundsInRoot = unclippedVisible,
            topOcclusionBottomPx = 252f,
        )
        assertNotNull(clamped)
        assertEquals(580f, clamped!!.left, 0.01f)
        assertEquals(252f, clamped.top, 0.01f)
        assertEquals(1048f, clamped.right, 0.01f)
        assertEquals(552f, clamped.bottom, 0.01f)

        // When top bar is not pinned (occlusion = 0f), visible rect stays unchanged
        val untouched = applyTopOcclusionToVisibleRect(
            unclippedBoundsInRoot = fullSquare,
            visibleBoundsInRoot = unclippedVisible,
            topOcclusionBottomPx = 0f,
        )
        assertEquals(unclippedVisible, untouched)

        // AlbumTileBoundsRef applies live topOcclusionPxProvider at tap time and clears cleanly when unpinned
        var currentOcclusion = 252f
        val ref = AlbumTileBoundsRef().apply {
            boundsInRoot = fullSquare
            rawVisibleBoundsInRoot = unclippedVisible
            visibleBoundsInRoot = clamped
            topOcclusionPxProvider = { currentOcclusion }
        }
        val anchor = ref.toAnchor("album_card_first_love", cornerRadiusDp = 10f)
        assertNotNull(anchor)
        assertEquals(fullSquare, anchor!!.boundsInRoot)
        assertEquals(252f, anchor.visibleBoundsInRoot!!.top, 0.01f)

        currentOcclusion = 0f
        val unpinnedAnchor = ref.toAnchor("album_card_first_love", cornerRadiusDp = 10f)
        assertNotNull(unpinnedAnchor)
        assertEquals(84f, unpinnedAnchor!!.visibleBoundsInRoot!!.top, 0.01f)
    }

    @Test
    fun `toAnchor preserves optional editorial overlay metadata for HeroAlbumCard`() {
        val ref = AlbumTileBoundsRef().apply {
            boundsInRoot = Rect(53f, 600f, 767f, 1440f)
        }
        val overlay = AlbumZoomEditorialOverlay(
            genreLabel = "MANDOPOP",
            title = "橙月",
            subtitle = "方大同 · 2008",
        )
        val anchor = ref.toAnchor(
            sourceKey = "listen_now_hero_1",
            cornerRadiusDp = 16f,
            editorialOverlay = overlay,
        )
        assertNotNull(anchor)
        assertEquals(overlay, anchor!!.editorialOverlay)
    }

    @Test
    fun `shouldUseScrolledHeroClose detects recycled top-bar-occluded and off-screen heroes while preserving unscrolled and mid-open reversal`() {
        val viewportHeight = 2400f
        // On 420dpi (2.625 px/dp): statusBar (~136px) + 50dp top bar (131px) = 267px;
        // resting hero sits at statusBar + 74dp = 330px.
        val topBarBoundary = 267f
        val restingHero = Rect(175f, 330f, 906f, 1061f)

        // 1. Mid-flight OPENING reversal must never switch to scrolled-hero close
        assertFalse(
            shouldUseScrolledHeroClose(
                phase = JellyZoomPhase.OPENING,
                isHeroArtworkComposed = false,
                heroArtworkBounds = null,
                viewportHeightPx = viewportHeight,
                visibleTopBoundaryPx = topBarBoundary,
            ),
        )

        // 2. Settled unscrolled hero at normal resting position keeps normal shared-element close
        assertFalse(
            shouldUseScrolledHeroClose(
                phase = JellyZoomPhase.SETTLED,
                isHeroArtworkComposed = true,
                heroArtworkBounds = restingHero,
                viewportHeightPx = viewportHeight,
                visibleTopBoundaryPx = topBarBoundary,
            ),
        )

        // 3. Hero scrolled halfway behind the floating top bar triggers scrolled-hero cross-fade
        assertTrue(
            shouldUseScrolledHeroClose(
                phase = JellyZoomPhase.SETTLED,
                isHeroArtworkComposed = true,
                heroArtworkBounds = Rect(175f, 220f, 906f, 951f),
                viewportHeightPx = viewportHeight,
                visibleTopBoundaryPx = topBarBoundary,
            ),
        )

        // 4. Hero scrolled half off top of screen triggers scrolled-hero cross-fade
        assertTrue(
            shouldUseScrolledHeroClose(
                phase = JellyZoomPhase.SETTLED,
                isHeroArtworkComposed = true,
                heroArtworkBounds = Rect(175f, -358f, 906f, 373f),
                viewportHeightPx = viewportHeight,
                visibleTopBoundaryPx = topBarBoundary,
            ),
        )

        // 5. Hero recycled/disposed by LazyColumn triggers scrolled-hero cross-fade even with stale bounds
        assertTrue(
            shouldUseScrolledHeroClose(
                phase = JellyZoomPhase.SETTLED,
                isHeroArtworkComposed = false,
                heroArtworkBounds = restingHero,
                viewportHeightPx = viewportHeight,
                visibleTopBoundaryPx = topBarBoundary,
            ),
        )
    }
}
