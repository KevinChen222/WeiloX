package com.amplayer.navidrome.ui.navigation

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import com.amplayer.navidrome.data.LibraryCategoryKey
import com.amplayer.navidrome.ui.LibrarySubPage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AnchorCardTransitionMathTest {

    private val source = AnchorCardHostRect(
        left = 100f,
        top = 200f,
        right = 300f,
        bottom = 400f,
        cornerRadiusDp = 16f,
    )

    @Test
    fun anchorRevealRectInterpolatesFromSourceCardToFullViewport() {
        val start = AnchorCardTransitionSpec.anchorRevealRect(
            source = source,
            fullWidth = 1080f,
            fullHeight = 2400f,
            expandFraction = 0f,
        )
        assertEquals(Rect(100f, 200f, 300f, 400f), start)

        val midpoint = AnchorCardTransitionSpec.anchorRevealRect(
            source = source,
            fullWidth = 1080f,
            fullHeight = 2400f,
            expandFraction = 0.5f,
        )
        assertEquals(50f, midpoint.left, 1e-4f)
        assertEquals(100f, midpoint.top, 1e-4f)
        assertEquals(690f, midpoint.right, 1e-4f)
        assertEquals(1400f, midpoint.bottom, 1e-4f)

        val end = AnchorCardTransitionSpec.anchorRevealRect(
            source = source,
            fullWidth = 1080f,
            fullHeight = 2400f,
            expandFraction = 1f,
        )
        assertEquals(Rect(0f, 0f, 1080f, 2400f), end)

        val nan = AnchorCardTransitionSpec.anchorRevealRect(
            source = source,
            fullWidth = 1080f,
            fullHeight = 2400f,
            expandFraction = Float.NaN,
        )
        assertEquals("NaN must collapse to the source card rect", start, nan)
    }

    @Test
    fun anchorRevealCornerDpRisesPeeksHoldsThenRelaxesToSquare() {
        assertEquals(16f, AnchorCardTransitionSpec.anchorRevealCornerDp(16f, 0f), 1e-4f)
        val early = AnchorCardTransitionSpec.anchorRevealCornerDp(16f, 0.175f)
        assertTrue(early > 16f && early < AnchorCardTransitionSpec.PEAK_CORNER_DP)
        assertEquals(
            AnchorCardTransitionSpec.PEAK_CORNER_DP,
            AnchorCardTransitionSpec.anchorRevealCornerDp(16f, 0.35f),
            1e-4f,
        )
        assertEquals(
            AnchorCardTransitionSpec.PEAK_CORNER_DP,
            AnchorCardTransitionSpec.anchorRevealCornerDp(16f, AnchorCardTransitionSpec.CORNER_RELAX_START),
            1e-4f,
        )
        val relaxing = AnchorCardTransitionSpec.anchorRevealCornerDp(16f, 0.9f)
        assertTrue(relaxing > 0f && relaxing < AnchorCardTransitionSpec.PEAK_CORNER_DP)
        assertEquals(0f, AnchorCardTransitionSpec.anchorRevealCornerDp(16f, 1f), 1e-4f)
        assertEquals(
            "NaN must read as a fully collapsed card",
            16f,
            AnchorCardTransitionSpec.anchorRevealCornerDp(16f, Float.NaN),
            1e-4f,
        )
    }

    @Test
    fun anchorCardContentAlphaAndShellAlphaFadeOverTheirWindows() {
        assertEquals(0f, AnchorCardTransitionSpec.anchorCardContentAlpha(0f), 1e-4f)
        assertEquals(
            0.5f,
            AnchorCardTransitionSpec.anchorCardContentAlpha(AnchorCardTransitionSpec.CONTENT_FADE_END * 0.5f),
            1e-4f,
        )
        assertEquals(
            1f,
            AnchorCardTransitionSpec.anchorCardContentAlpha(AnchorCardTransitionSpec.CONTENT_FADE_END),
            1e-4f,
        )
        assertEquals(1f, AnchorCardTransitionSpec.anchorCardContentAlpha(0.8f), 1e-4f)
        assertEquals(0f, AnchorCardTransitionSpec.anchorCardContentAlpha(Float.NaN), 1e-4f)

        assertEquals(0f, AnchorCardTransitionSpec.anchorCardShellAlpha(0f), 1e-4f)
        assertEquals(
            1f,
            AnchorCardTransitionSpec.anchorCardShellAlpha(AnchorCardTransitionSpec.SHELL_FADE_END),
            1e-4f,
        )
        assertEquals(1f, AnchorCardTransitionSpec.anchorCardShellAlpha(1f), 1e-4f)

        assertEquals(0f, AnchorCardTransitionSpec.anchorCardBorderAlpha(0f), 1e-4f)
        assertEquals(0f, AnchorCardTransitionSpec.anchorCardBorderAlpha(1f), 1e-4f)
        assertTrue(AnchorCardTransitionSpec.anchorCardBorderAlpha(0.5f) > 0f)
    }

    @Test
    fun anchorContentFollowOffsetDriftsFromSourceCenterAndSettlesAtRest() {
        // Source card center at y=1000 against a 2400px viewport center (1200): -200 * 0.12 = -24.
        val nearCenter = AnchorCardHostRect(0f, 900f, 100f, 1100f, 8f)
        val offsetAtStart = AnchorCardTransitionSpec.anchorContentFollowOffsetY(
            source = nearCenter,
            fullHeight = 2400f,
            expandFraction = 0f,
        )
        assertEquals(-24f, offsetAtStart, 1e-4f)
        assertEquals(
            0f,
            AnchorCardTransitionSpec.anchorContentFollowOffsetY(nearCenter, 2400f, 1f),
            1e-4f,
        )
        // Extreme source centers are clamped to the documented ±36px drift ceiling.
        val extreme = AnchorCardHostRect(0f, 0f, 100f, 100f, 8f)
        assertEquals(
            -AnchorCardTransitionSpec.CONTENT_FOLLOW_MAX_PX,
            AnchorCardTransitionSpec.anchorContentFollowOffsetY(extreme, 2400f, 0f),
            1e-4f,
        )
    }

    @Test
    fun anchorUnderlayBlurAndScaleHonorReduceMotion() {
        assertEquals(0f, AnchorCardTransitionSpec.anchorUnderlayBlurDp(0f, reduceMotion = false), 1e-4f)
        assertEquals(
            AnchorCardTransitionSpec.UNDERLAY_MAX_BLUR_DP,
            AnchorCardTransitionSpec.anchorUnderlayBlurDp(1f, reduceMotion = false),
            1e-4f,
        )
        assertEquals(
            AnchorCardTransitionSpec.UNDERLAY_MAX_BLUR_DP * 0.5f,
            AnchorCardTransitionSpec.anchorUnderlayBlurDp(0.5f, reduceMotion = false),
            1e-4f,
        )
        assertEquals(0f, AnchorCardTransitionSpec.anchorUnderlayBlurDp(1f, reduceMotion = true), 1e-4f)

        assertEquals(1f, AnchorCardTransitionSpec.anchorUnderlayScale(0f, reduceMotion = false), 1e-4f)
        assertEquals(
            AnchorCardTransitionSpec.UNDERLAY_MIN_SCALE,
            AnchorCardTransitionSpec.anchorUnderlayScale(1f, reduceMotion = false),
            1e-4f,
        )
        assertEquals(1f, AnchorCardTransitionSpec.anchorUnderlayScale(1f, reduceMotion = true), 1e-4f)

        assertEquals(0f, AnchorCardTransitionSpec.anchorUnderlayScrimAlpha(0f), 1e-4f)
        assertEquals(
            AnchorCardTransitionSpec.UNDERLAY_MAX_SCRIM_ALPHA,
            AnchorCardTransitionSpec.anchorUnderlayScrimAlpha(1f),
            1e-4f,
        )
    }

    @Test
    fun anchorRegistryTranslatesBoundsIntoHostCoordinates() {
        val registry = AnchorCardRegistry()
        val key = AnchorCardKey.LibraryCategory(LibrarySubPage.ALL_ALBUMS)
        registry.update(key, Rect(100f, 200f, 300f, 400f), cornerRadiusDp = 18f)

        val resolved = registry.resolveInHost(
            key = key,
            hostOriginInRoot = Offset(40f, 120f),
            hostWidthPx = 1080f,
            hostHeightPx = 2400f,
        )
        assertNotNull(resolved)
        val host = resolved!!
        assertEquals(60f, host.left, 1e-4f)
        assertEquals(80f, host.top, 1e-4f)
        assertEquals(260f, host.right, 1e-4f)
        assertEquals(280f, host.bottom, 1e-4f)
        assertEquals(18f, host.cornerRadiusDp, 1e-4f)
    }

    @Test
    fun anchorRegistryRejectsTinyOffscreenAndUnknownCards() {
        val registry = AnchorCardRegistry()
        val key = AnchorCardKey.DailyRecommendations

        registry.update(key, Rect(0f, 0f, 20f, 20f), 12f)
        assertNull(registry.resolveInHost(key, Offset.Zero, 1080f, 2400f))

        registry.update(key, Rect(100f, 200f, 300f, 400f), 12f)
        // Card fully left of the host viewport.
        assertNull(registry.resolveInHost(key, Offset(400f, 0f), 1080f, 2400f))
        // Card fully above the host viewport.
        assertNull(registry.resolveInHost(key, Offset(0f, 600f), 1080f, 2400f))
        // Partially visible card is still a valid anchor.
        assertNotNull(registry.resolveInHost(key, Offset(250f, 0f), 1080f, 2400f))

        assertNull(
            registry.resolveInHost(
                key = AnchorCardKey.LibraryCategory(LibrarySubPage.ALL_SONGS),
                hostOriginInRoot = Offset.Zero,
                hostWidthPx = 1080f,
                hostHeightPx = 2400f,
            ),
        )
    }

    @Test
    fun anchorRegistryIgnoresSubPixelJitterAndNonFiniteRects() {
        val registry = AnchorCardRegistry()
        val key = AnchorCardKey.LibraryCategory(LibrarySubPage.ALL_PLAYLISTS)
        registry.update(key, Rect(100f, 200f, 300f, 400f), 12f)
        registry.update(key, Rect(100.2f, 199.8f, 300.3f, 400.2f), 12f)

        val resolved = registry.resolveInHost(key, Offset.Zero, 1080f, 2400f)
        assertNotNull(resolved)
        assertEquals("Sub-pixel jitter must not overwrite the stored rect", 100f, resolved!!.left, 1e-4f)

        registry.update(key, Rect(Float.NaN, 0f, 300f, 400f), 12f)
        assertEquals(100f, registry.resolveInHost(key, Offset.Zero, 1080f, 2400f)!!.left, 1e-4f)
    }

    @Test
    fun browseRouteAndCategoryMappingsMatchTheirCards() {
        assertEquals(
            AnchorCardKey.LibraryCategory(LibrarySubPage.ALL_ALBUMS),
            anchorCardKeyForBrowseRoute(BrowseRoute.LibrarySub(LibrarySubPage.ALL_ALBUMS)),
        )
        assertEquals(
            AnchorCardKey.LibraryCategory(LibrarySubPage.CUSTOM_SECTION("recent")),
            anchorCardKeyForBrowseRoute(BrowseRoute.LibrarySub(LibrarySubPage.CUSTOM_SECTION("recent"))),
        )
        assertNull(anchorCardKeyForBrowseRoute(BrowseRoute.LibrarySub(LibrarySubPage.GENRE_ALBUMS)))
        assertNull(anchorCardKeyForBrowseRoute(BrowseRoute.TabRoot))

        assertEquals(LibrarySubPage.ALL_PODCASTS, libraryCategoryKeyToSubPage(LibraryCategoryKey.PODCASTS))
        assertEquals(LibrarySubPage.MUSIC_FOLDERS, libraryCategoryKeyToSubPage(LibraryCategoryKey.MUSIC_FOLDERS))
        assertNull(libraryCategoryKeyToSubPage(LibraryCategoryKey.DOWNLOADS))
    }
}
