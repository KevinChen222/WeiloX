package com.amplayer.navidrome.ui.navigation

import androidx.activity.BackEventCompat
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.AlignmentLine
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.unit.IntSize
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.ui.LibrarySubPage
import com.amplayer.navidrome.ui.LibrarySubPageScrollStates
import com.amplayer.navidrome.ui.shouldResetDownloadsScrollOnModalOpen
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import ui.feice.mochi.navigation.MochiScreenCorners

class MochiCardExpandTransitionTest {

    private class FakeLayoutCoordinates(
        var rectInRoot: Rect,
        override var isAttached: Boolean = true,
        private val localOrigin: Offset = Offset.Zero,
    ) : LayoutCoordinates {
        override val size: IntSize
            get() = IntSize(
                width = rectInRoot.width.roundToInt().coerceAtLeast(0),
                height = rectInRoot.height.roundToInt().coerceAtLeast(0),
            )
        override val providedAlignmentLines: Set<AlignmentLine> = emptySet()
        override val parentLayoutCoordinates: LayoutCoordinates? = null
        override val parentCoordinates: LayoutCoordinates? = null

        override fun windowToLocal(relativeToWindow: Offset): Offset =
            Offset(relativeToWindow.x - rectInRoot.left, relativeToWindow.y - rectInRoot.top)

        override fun localToWindow(relativeToLocal: Offset): Offset =
            Offset(rectInRoot.left + relativeToLocal.x, rectInRoot.top + relativeToLocal.y)

        override fun localToRoot(relativeToLocal: Offset): Offset =
            Offset(rectInRoot.left + relativeToLocal.x, rectInRoot.top + relativeToLocal.y)

        override fun localPositionOf(
            sourceCoordinates: LayoutCoordinates,
            relativeToSource: Offset,
        ): Offset = Offset.Zero

        override fun localBoundingBoxOf(
            sourceCoordinates: LayoutCoordinates,
            clipBounds: Boolean,
        ): Rect {
            val child = sourceCoordinates as? FakeLayoutCoordinates
                ?: return Rect(Offset.Zero, Size(size.width.toFloat(), size.height.toFloat()))
            return Rect(
                left = child.rectInRoot.left - localOrigin.x,
                top = child.rectInRoot.top - localOrigin.y,
                right = child.rectInRoot.right - localOrigin.x,
                bottom = child.rectInRoot.bottom - localOrigin.y,
            )
        }

        override fun get(alignmentLine: AlignmentLine): Int = AlignmentLine.Unspecified
    }

    private val hostSize = Size(1080f, 2400f)
    private val wideRowRect = Rect(60f, 520f, 1020f, 656f)
    private val fullWidthRowRect = Rect(0f, 520f, 1080f, 680f)
    private val screenCorners = MochiScreenCorners(96f, 96f, 96f, 96f)

    // -------------------------------------------------------------------------
    // 1. Route-to-key & multi-level parent scoping
    // -------------------------------------------------------------------------

    @Test
    fun routeKeyMappingCoversCategoriesGenresFoldersPlaylistsAndArtistsOnly() {
        val categoryPages = listOf(
            LibrarySubPage.ALL_SONGS,
            LibrarySubPage.ALL_ALBUMS,
            LibrarySubPage.ALL_ARTISTS,
            LibrarySubPage.ALL_PLAYLISTS,
            LibrarySubPage.ALL_GENRES,
            LibrarySubPage.STARRED,
            LibrarySubPage.MUSIC_FOLDERS,
            LibrarySubPage.ALL_PODCASTS,
            LibrarySubPage.CUSTOM_SECTION("plugin_mix"),
        )
        for (page in categoryPages) {
            assertEquals(
                MochiCardExpandKey.LibraryCategory(page),
                mochiCardExpandKeyForBrowseRoute(BrowseRoute.LibrarySub(page)),
            )
        }

        assertEquals(
            MochiCardExpandKey.Genre("Jazz"),
            mochiCardExpandKeyForBrowseRoute(BrowseRoute.LibrarySub(LibrarySubPage.GENRE_DETAIL("Jazz"))),
        )
        assertEquals(
            MochiCardExpandKey.LocalFolder("root_a", "Hi-Res/Jazz"),
            mochiCardExpandKeyForBrowseRoute(
                BrowseRoute.LibrarySub(LibrarySubPage.LOCAL_FOLDER("root_a", "Hi-Res/Jazz", "Jazz")),
            ),
        )
        assertEquals(
            MochiCardExpandKey.PlaylistRow(ServerId("s1"), "pl_1"),
            mochiCardExpandKeyForBrowseRoute(BrowseRoute.PlaylistDetail(ServerId("s1"), "pl_1")),
        )
        assertEquals(
            MochiCardExpandKey.ArtistRow(ServerId("s1"), "ar_1"),
            mochiCardExpandKeyForBrowseRoute(BrowseRoute.ArtistDetail(ServerId("s1"), "ar_1", "Artist")),
        )

        // Kept transitions MUST return null (Albums, Podcasts, DailyRecommendations, TabRoot)
        assertNull(mochiCardExpandKeyForBrowseRoute(BrowseRoute.AlbumDetail(ServerId("s1"), "al_1")))
        assertNull(mochiCardExpandKeyForBrowseRoute(BrowseRoute.PodcastDetail(ServerId("s1"), "pc_1")))
        assertNull(mochiCardExpandKeyForBrowseRoute(BrowseRoute.DailyRecommendations(ServerId("s1"), "folder")))
        assertNull(mochiCardExpandKeyForBrowseRoute(BrowseRoute.TabRoot))
        assertNull(mochiCardExpandKeyForBrowseRoute(BrowseRoute.LibrarySub(LibrarySubPage.GENRE_ALBUMS)))
    }

    @Test
    fun parentRouteMatchingMatchesLocalFolderIdentityIgnoringDisplayTitle() {
        val parentA = BrowseRoute.LibrarySub(LibrarySubPage.LOCAL_FOLDER("r1", "Music/Rock", "Rock"))
        val parentB = BrowseRoute.LibrarySub(LibrarySubPage.LOCAL_FOLDER("r1", "Music/Rock", "ROCK"))
        val parentDifferentPath = BrowseRoute.LibrarySub(LibrarySubPage.LOCAL_FOLDER("r1", "Music/Pop", "Pop"))

        assertTrue(mochiCardExpandParentMatches(parentA, parentB))
        assertFalse(mochiCardExpandParentMatches(parentA, parentDifferentPath))
        assertFalse(mochiCardExpandParentMatches(parentA, BrowseRoute.LibrarySub(LibrarySubPage.MUSIC_FOLDERS)))
        assertFalse(mochiCardExpandParentMatches(BrowseRoute.TabRoot, BrowseRoute.LibrarySub(LibrarySubPage.ALL_GENRES)))
    }

    // -------------------------------------------------------------------------
    // 2. Mochi wide-card geometry, cover/card fades, full-width corner blend & predictive back
    // -------------------------------------------------------------------------

    @Test
    fun wideCardFrameMatchesExactSourceAtZeroAndFullViewportAtOne() {
        val start = MochiCardExpandMath.computeFrame(
            progress = 0f,
            move = 0f,
            fadeClock = 1f,
            fadeClosing = false,
            fadeFromCover = 0f,
            fadeFromCard = 0f,
            fadeFromOccluder = 0f,
            back = 0f,
            backEdge = 0,
            backDy = 0f,
            dissolveAlpha = 1f,
            hostSize = hostSize,
            sourceRect = wideRowRect,
            sourceCornerPx = 42f,
            sourceColor = Color.White,
            destinationBgColor = Color.LightGray,
            screenCorners = screenCorners,
            predictiveFallbackCornerPx = 84f,
            isDarkTheme = false,
        )
        assertEquals(wideRowRect.left, start.rect.left, 0.5f)
        assertEquals(wideRowRect.top, start.rect.top, 0.5f)
        assertEquals(wideRowRect.right, start.rect.right, 0.5f)
        assertEquals(wideRowRect.bottom, start.rect.bottom, 0.5f)
        assertEquals(1f, start.coverAlpha, 1e-4f)
        assertEquals(1f, start.wideCardAlpha, 1e-4f)
        assertEquals(0f, start.underScrimAlpha, 1e-4f)
        assertEquals(42f, start.outline.tl, 0.5f)

        val end = MochiCardExpandMath.computeFrame(
            progress = 1f,
            move = 1f,
            fadeClock = 1f,
            fadeClosing = false,
            fadeFromCover = 0f,
            fadeFromCard = 0f,
            fadeFromOccluder = 0f,
            back = 0f,
            backEdge = 0,
            backDy = 0f,
            dissolveAlpha = 1f,
            hostSize = hostSize,
            sourceRect = wideRowRect,
            sourceCornerPx = 42f,
            sourceColor = Color.White,
            destinationBgColor = Color.LightGray,
            screenCorners = screenCorners,
            predictiveFallbackCornerPx = 84f,
            isDarkTheme = false,
        )
        assertEquals(0f, end.rect.left, 0.5f)
        assertEquals(0f, end.rect.top, 0.5f)
        assertEquals(hostSize.width, end.rect.right, 0.5f)
        assertEquals(hostSize.height, end.rect.bottom, 0.5f)
        assertEquals(0f, end.coverAlpha, 1e-4f)
        assertEquals(0f, end.wideCardAlpha, 1e-4f)
        assertEquals(MochiCardExpandMath.SOURCE_SCRIM_LIGHT_ALPHA, end.underScrimAlpha, 1e-4f)
        assertEquals(96f, end.outline.tl, 0.5f)
    }

    @Test
    fun edgeToEdgeFullWidthRowsSmoothlyBlendCornersViaHeightSpan() {
        val midRect = Rect(0f, 300f, 1080f, 1600f)
        val w0 = MochiCardExpandMath.cornerBlendWeight(fullWidthRowRect, fullWidthRowRect, hostSize)
        val wMid = MochiCardExpandMath.cornerBlendWeight(fullWidthRowRect, midRect, hostSize)
        val wFull = MochiCardExpandMath.cornerBlendWeight(fullWidthRowRect, Rect(Offset.Zero, hostSize), hostSize)
        assertEquals(0f, w0, 1e-4f)
        assertTrue("Full-width row should blend smoothly mid-flight", wMid in 0.5f..1f)
        assertEquals(1f, wFull, 1e-4f)
    }

    @Test
    fun darkThemeUsesDarkerStationaryScrimAndPredictiveBackBrightensUnderlayWithC0Continuity() {
        val settledDark = MochiCardExpandMath.computeFrame(
            progress = 1f, move = 1f, fadeClock = 1f, fadeClosing = false,
            fadeFromCover = 0f, fadeFromCard = 0f, fadeFromOccluder = 0f,
            back = 0f, backEdge = 0, backDy = 0f, dissolveAlpha = 1f,
            hostSize = hostSize, sourceRect = wideRowRect, sourceCornerPx = 42f,
            sourceColor = Color.Black, destinationBgColor = Color.DarkGray,
            screenCorners = screenCorners, predictiveFallbackCornerPx = 84f,
            isDarkTheme = true,
        )
        assertEquals(MochiCardExpandMath.SOURCE_SCRIM_DARK_ALPHA, settledDark.underScrimAlpha, 1e-4f)

        val previewFrame = computeMochiPredictiveCardFrame(
            backProgress = 0.6f,
            swipeEdge = BackEventCompat.EDGE_LEFT,
            dragOffsetYPx = 120f,
            hostSize = hostSize,
            screenCorners = MochiScreenCorners.None,
            predictiveFallbackCornerPx = 84f,
            isDarkTheme = true,
            spec = ui.feice.mochi.navigation.MochiNavSpec(
                open = MochiCardExpandMath.sizeSpringSpec(),
                close = MochiCardExpandMath.sizeSpringSpec(),
                cancel = MochiCardExpandMath.sizeSpringSpec(),
                sourceScrim = Color.Black.copy(alpha = MochiCardExpandMath.SOURCE_SCRIM_DARK_ALPHA),
            ),
        )
        // Predictive commit frame at t=0 (progress=1, move=1, fadeClock=0, back=0.6) matches C0!
        val commitT0 = MochiCardExpandMath.computeFrame(
            progress = 1f, move = 1f, fadeClock = 0f, fadeClosing = true,
            fadeFromCover = 0f, fadeFromCard = 0f, fadeFromOccluder = 0f,
            back = 0.6f, backEdge = BackEventCompat.EDGE_LEFT, backDy = 120f, dissolveAlpha = 1f,
            hostSize = hostSize, sourceRect = wideRowRect, sourceCornerPx = 42f,
            sourceColor = Color.Black, destinationBgColor = Color.DarkGray,
            screenCorners = MochiScreenCorners.None, predictiveFallbackCornerPx = 84f,
            isDarkTheme = true,
        )
        assertEquals(previewFrame.rect.left, commitT0.rect.left, 0.5f)
        assertEquals(previewFrame.rect.top, commitT0.rect.top, 0.5f)
        assertEquals(previewFrame.rect.right, commitT0.rect.right, 0.5f)
        assertEquals(previewFrame.rect.bottom, commitT0.rect.bottom, 0.5f)
        assertEquals(previewFrame.pageScale, commitT0.pageScale, 1e-4f)
        assertEquals(previewFrame.underScrimAlpha, commitT0.underScrimAlpha, 1e-4f)
        assertTrue(previewFrame.underScrimAlpha < settledDark.underScrimAlpha)
        assertTrue("Square-corner device falls back to rounded preview corners", previewFrame.outline.tl > 10f)
    }

    @Test
    fun closeCoverAlphaFadesInOverFirstHalfAndNanInputsStayFinite() {
        assertEquals(0f, MochiCardExpandMath.closeCoverAlpha(0f), 1e-4f)
        assertTrue(MochiCardExpandMath.closeCoverAlpha(0.25f) in 0.4f..0.6f)
        assertEquals(1f, MochiCardExpandMath.closeCoverAlpha(0.5f), 1e-4f)

        val safeFrame = MochiCardExpandMath.computeFrame(
            progress = Float.NaN, move = Float.NaN, fadeClock = Float.NaN, fadeClosing = false,
            fadeFromCover = Float.NaN, fadeFromCard = Float.NaN, fadeFromOccluder = Float.NaN,
            back = Float.NaN, backEdge = 0, backDy = Float.NaN, dissolveAlpha = Float.NaN,
            hostSize = hostSize, sourceRect = wideRowRect, sourceCornerPx = Float.NaN,
            sourceColor = Color.White, destinationBgColor = Color.White,
            screenCorners = screenCorners, predictiveFallbackCornerPx = 84f,
            isDarkTheme = false,
        )
        assertTrue(safeFrame.rect.left.isFinite() && safeFrame.rect.width >= 1f)
        assertTrue(safeFrame.pageScale.isFinite() && safeFrame.containerAlpha.isFinite())
    }

    // -------------------------------------------------------------------------
    // 3. Registry: suppressNextExpand, Downloads tap gating, scrolled-state title & cover, dissolve
    // -------------------------------------------------------------------------

    @Test
    fun suppressNextExpandForcesSingleFallbackToHorizontalPushForSeeAll() {
        val registry = MochiCardExpandRegistry()
        val key = MochiCardExpandKey.LibraryCategory(LibrarySubPage.ALL_ALBUMS)
        val root = MochiCardExpandCoordinateRootRef().apply {
            coordinates = FakeLayoutCoordinates(Rect(0f, 0f, 1080f, 2400f))
        }
        registry.registerOrUpdateSource(
            key = key,
            sourceId = "library_cat_ALBUMS",
            parentRoute = BrowseRoute.TabRoot,
            cornerRadiusDp = 16f,
            containerColor = Color.White,
            topChromeKey = null,
            coordinates = FakeLayoutCoordinates(wideRowRect),
            coordinateRoot = root,
        )

        registry.suppressNextExpand()
        assertNull(
            registry.resolveSourceInHost(
                key = key,
                expectedParentRoute = BrowseRoute.TabRoot,
                hostOriginInRoot = Offset.Zero,
                hostWidthPx = 1080f,
                hostHeightPx = 2400f,
            ),
        )
        // Subsequent normal row click resolves again cleanly
        assertNotNull(
            registry.resolveSourceInHost(
                key = key,
                expectedParentRoute = BrowseRoute.TabRoot,
                hostOriginInRoot = Offset.Zero,
                hostWidthPx = 1080f,
                hostHeightPx = 2400f,
            ),
        )
    }

    @Test
    fun downloadsRequiresPendingTapFromLibraryHomeAndResetsScrollOnFreshOpen() {
        val registry = MochiCardExpandRegistry()
        val key = MochiCardExpandKey.Downloads
        val root = MochiCardExpandCoordinateRootRef().apply {
            coordinates = FakeLayoutCoordinates(Rect(0f, 0f, 1080f, 2400f))
        }
        registry.registerOrUpdateSource(
            key = key,
            sourceId = "library_cat_DOWNLOADS",
            parentRoute = BrowseRoute.TabRoot,
            cornerRadiusDp = 26f,
            containerColor = Color.White,
            topChromeKey = null,
            coordinates = FakeLayoutCoordinates(Rect(60f, 360f, 1020f, 490f)),
            coordinateRoot = root,
        )

        assertNull(
            registry.resolveSourceInHost(
                key = key,
                expectedParentRoute = BrowseRoute.TabRoot,
                hostOriginInRoot = Offset.Zero,
                hostWidthPx = 1080f,
                hostHeightPx = 2400f,
                requirePendingTap = true,
            ),
        )
        registry.selectSourceForNextTransition(key, BrowseRoute.TabRoot, "library_cat_DOWNLOADS")
        assertNotNull(
            registry.resolveSourceInHost(
                key = key,
                expectedParentRoute = BrowseRoute.TabRoot,
                hostOriginInRoot = Offset.Zero,
                hostWidthPx = 1080f,
                hostHeightPx = 2400f,
                requirePendingTap = true,
            ),
        )
        assertTrue(
            shouldResetDownloadsScrollOnModalOpen(
                wasClosed = true,
                targetModal = AppShellModalOverlay.DOWNLOADS,
                downloadsReturnTarget = AppShellModalOverlay.NONE,
            ),
        )
        assertFalse(
            shouldResetDownloadsScrollOnModalOpen(
                wasClosed = true,
                targetModal = AppShellModalOverlay.DOWNLOADS,
                downloadsReturnTarget = AppShellModalOverlay.SETTINGS,
            ),
        )
    }

    @Test
    fun scrolledStateTitlePicksInlineTargetAndScrolledOffHeroCoverSkipsCoverFlight() {
        val registry = MochiCardExpandRegistry().apply {
            hostOriginInRoot = Offset.Zero
            hostViewportSize = hostSize
        }
        val root = MochiCardExpandCoordinateRootRef().apply {
            coordinates = FakeLayoutCoordinates(Rect(0f, 0f, 1080f, 2400f))
        }
        // 1) Category title: large alpha = 0 (scrolled down) -> switches to inline target on close
        val songsKey = MochiCardExpandKey.LibraryCategory(LibrarySubPage.ALL_SONGS)
        val songsSource = MochiCardExpandSourceHostGeometry(
            key = songsKey, parentRoute = BrowseRoute.TabRoot, sourceId = "cat_songs",
            rowRectInHost = wideRowRect, cornerRadiusDp = 16f, containerColor = Color.White,
        )
        registry.sharedStore.registerSource(
            songsKey, "cat_songs", MochiCardExpandSharedSlot.TITLE, 0f, ContentScale.Fit,
            FakeLayoutCoordinates(Rect(160f, 540f, 360f, 600f)), root,
        )
        registry.sharedStore.registerTarget(
            songsKey, MochiCardExpandSharedSlot.TITLE, isInlineTopBarTitle = false, 0f, ContentScale.Fit,
            FakeLayoutCoordinates(Rect(60f, -120f, 400f, -20f)), root, alphaProvider = { 0f },
        )
        registry.sharedStore.registerTarget(
            songsKey, MochiCardExpandSharedSlot.TITLE, isInlineTopBarTitle = true, 0f, ContentScale.Fit,
            FakeLayoutCoordinates(Rect(420f, 120f, 660f, 180f)), root, alphaProvider = null,
        )
        registry.beginFlight(songsSource, isClosing = true, readExpandFraction = { 1f }, statusBarTopPx = 96f)
        assertTrue(registry.isTargetTitleInline)
        assertTrue(registry.isSharedFlightActiveForTarget(songsKey, MochiCardExpandSharedSlot.TITLE, isInlineTopBarTitle = true))
        assertFalse(registry.isSharedFlightActiveForTarget(songsKey, MochiCardExpandSharedSlot.TITLE, isInlineTopBarTitle = false))

        // 2) Playlist hero cover scrolled above status bar -> skips cover flight on close
        val plKey = MochiCardExpandKey.PlaylistRow(ServerId("s1"), "pl_1")
        val plSource = MochiCardExpandSourceHostGeometry(
            key = plKey, parentRoute = BrowseRoute.LibrarySub(LibrarySubPage.ALL_PLAYLISTS), sourceId = "pl_row_1",
            rowRectInHost = wideRowRect, cornerRadiusDp = 14f, containerColor = Color.White,
        )
        registry.sharedStore.registerSource(
            plKey, "pl_row_1", MochiCardExpandSharedSlot.COVER, 8f, ContentScale.Crop,
            FakeLayoutCoordinates(Rect(60f, 540f, 204f, 684f)), root,
        )
        registry.sharedStore.registerTarget(
            plKey, MochiCardExpandSharedSlot.COVER, isInlineTopBarTitle = false, 16f, ContentScale.Crop,
            FakeLayoutCoordinates(Rect(210f, -200f, 870f, 460f)), root, alphaProvider = null,
        )
        registry.beginFlight(plSource, isClosing = true, readExpandFraction = { 1f }, statusBarTopPx = 96f)
        assertFalse(registry.isSharedFlightActiveForSource(plKey, "pl_row_1", MochiCardExpandSharedSlot.COVER))
        assertNull(registry.activeSharedPair(plKey, "pl_row_1", MochiCardExpandSharedSlot.COVER, statusBarTopPx = 96f))

        // When hero cover is visible on screen, cover flight activates cleanly
        registry.sharedStore.registerTarget(
            plKey, MochiCardExpandSharedSlot.COVER, isInlineTopBarTitle = false, 16f, ContentScale.Crop,
            FakeLayoutCoordinates(Rect(210f, 220f, 870f, 880f)), root, alphaProvider = null,
        )
        assertTrue(registry.isSharedFlightActiveForSource(plKey, "pl_row_1", MochiCardExpandSharedSlot.COVER))
        assertNotNull(registry.activeSharedPair(plKey, "pl_row_1", MochiCardExpandSharedSlot.COVER, statusBarTopPx = 96f))
    }

    @Test
    fun offscreenDissolveIsMonotonicAndReentryFinishesImmediately() {
        val registry = MochiCardExpandRegistry().apply {
            hostOriginInRoot = Offset.Zero
            hostViewportSize = hostSize
        }
        val key = MochiCardExpandKey.LibraryCategory(LibrarySubPage.ALL_ALBUMS)
        val sourceId = "library_cat_ALBUMS"
        val source = MochiCardExpandSourceHostGeometry(
            key = key, parentRoute = BrowseRoute.TabRoot, sourceId = sourceId,
            rowRectInHost = wideRowRect, cornerRadiusDp = 16f, containerColor = Color.White,
        )
        val root = MochiCardExpandCoordinateRootRef().apply {
            coordinates = FakeLayoutCoordinates(Rect(0f, 0f, 1080f, 2400f))
        }

        registry.beginFlight(source, isClosing = true, readExpandFraction = { 0.7f })
        registry.registerOrUpdateSource(
            key, sourceId, BrowseRoute.TabRoot, 16f, Color.White, null,
            FakeLayoutCoordinates(wideRowRect), root,
        )
        assertTrue(registry.isActiveSourceAttached)
        assertFalse(registry.isLiveTargetOffscreen(source))

        registry.unregisterSource(key, sourceId)
        assertFalse(registry.isActiveSourceAttached)
        assertTrue(registry.isLiveTargetOffscreen(source))
        registry.triggerOffscreenDissolveIfNeeded()
        assertTrue(registry.isOffscreenDissolving)
        assertFalse(registry.shouldFinishCollapseImmediately)

        registry.registerOrUpdateSource(
            key, sourceId, BrowseRoute.TabRoot, 16f, Color.White, null,
            FakeLayoutCoordinates(wideRowRect), root,
        )
        assertTrue(registry.shouldFinishCollapseImmediately)
    }

    @Test
    fun entryScopedLibrarySubScrollStatesAndBackStackUnwindRemainIntact() {
        val scrollStates = LibrarySubPageScrollStates(
            albumsGridState = LazyGridState(),
            genreAlbumsGridState = LazyGridState(),
            songsListState = LazyListState(),
            artistsListState = LazyListState(),
            playlistsListState = LazyListState(),
            genresListState = LazyListState(),
            starredListState = LazyListState(),
            starredGridState = LazyGridState(),
            foldersListState = LazyListState(),
            podcastsGridState = LazyGridState(),
        )
        val playlistsFirstOpen = scrollStates.listStateForEntry(2L)
        scrollStates.retainEntries(activeEntryIds = setOf(1L, 2L, 3L), protectedEntryId = 2L)
        assertSame(playlistsFirstOpen, scrollStates.listStateForEntry(2L))
        scrollStates.retainEntries(activeEntryIds = setOf(1L, 4L), protectedEntryId = 1L)
        assertNotSame(playlistsFirstOpen, scrollStates.listStateForEntry(4L))

        val backStack = mutableListOf(
            NavStackEntry(1L, BrowseRoute.TabRoot),
            NavStackEntry(2L, BrowseRoute.LibrarySub(LibrarySubPage.MUSIC_FOLDERS)),
        )
        val p1 = BrowseBackStackLogic.push(
            backStack, BrowseRoute.LibrarySub(LibrarySubPage.LOCAL_FOLDER("r1", "", "Hi-Res")), 3L,
        )
        val p2 = BrowseBackStackLogic.push(
            backStack, BrowseRoute.LibrarySub(LibrarySubPage.LOCAL_FOLDER("r1", "Jazz", "Jazz")), p1.nextEntryId,
        )
        assertTrue(p1.changed && p2.changed && backStack.size == 4)
        val unwind = BrowseBackStackLogic.push(
            backStack, BrowseRoute.LibrarySub(LibrarySubPage.LOCAL_FOLDER("r1", "", "Hi-Res Folder")), p2.nextEntryId,
        )
        assertTrue(unwind.changed && !unwind.isForward && backStack.size == 3)
    }

    // -------------------------------------------------------------------------
    // 4. Late-target revision invalidation, flight-version clear guard & driver reversal
    // -------------------------------------------------------------------------

    @Test
    fun lateTargetMountBumpsActiveTargetRevisionOnlyForMatchingActiveFlight() {
        val registry = MochiCardExpandRegistry().apply {
            hostOriginInRoot = Offset.Zero
            hostViewportSize = hostSize
        }
        val root = MochiCardExpandCoordinateRootRef().apply {
            coordinates = FakeLayoutCoordinates(Rect(0f, 0f, 1080f, 2400f))
        }
        val dlKey = MochiCardExpandKey.Downloads
        val songsKey = MochiCardExpandKey.LibraryCategory(LibrarySubPage.ALL_SONGS)

        // Idle target mount must NOT bump activeTargetRevision (zero idle invalidation)
        val revBeforeIdle = registry.activeTargetRevision
        registry.sharedStore.registerTarget(
            songsKey, MochiCardExpandSharedSlot.TITLE, isInlineTopBarTitle = false, 0f, ContentScale.Fit,
            FakeLayoutCoordinates(Rect(60f, 240f, 400f, 340f)), root, alphaProvider = { 1f },
        )
        assertEquals(revBeforeIdle, registry.activeTargetRevision)

        // Start Downloads flight BEFORE Downloads target has mounted
        val dlSource = MochiCardExpandSourceHostGeometry(
            key = dlKey, parentRoute = BrowseRoute.TabRoot, sourceId = "cat_dl",
            rowRectInHost = wideRowRect, cornerRadiusDp = 26f, containerColor = Color.White,
        )
        registry.beginFlight(dlSource, isClosing = false, readExpandFraction = { 0f }, statusBarTopPx = 96f)
        assertFalse(registry.isSharedFlightActiveForSource(dlKey, "cat_dl", MochiCardExpandSharedSlot.TITLE))
        val revBeforeLateMount = registry.activeTargetRevision

        // Unrelated target mount does not bump Downloads revision
        registry.sharedStore.registerTarget(
            songsKey, MochiCardExpandSharedSlot.TITLE, isInlineTopBarTitle = true, 0f, ContentScale.Fit,
            FakeLayoutCoordinates(Rect(420f, 120f, 660f, 180f)), root, alphaProvider = null,
        )
        assertEquals(revBeforeLateMount, registry.activeTargetRevision)

        // Matching Downloads target attaches on Frame 1 -> bumps activeTargetRevision ONCE
        val targetCoords = FakeLayoutCoordinates(Rect(60f, 240f, 420f, 340f))
        registry.sharedStore.registerTarget(
            dlKey, MochiCardExpandSharedSlot.TITLE, isInlineTopBarTitle = false, 0f, ContentScale.Fit,
            targetCoords, root, alphaProvider = { 1f },
        )
        assertEquals(revBeforeLateMount + 1, registry.activeTargetRevision)
        assertTrue(registry.isSharedFlightActiveForSource(dlKey, "cat_dl", MochiCardExpandSharedSlot.TITLE))

        // Re-layout while already attached must NOT spuriously bump revision
        registry.sharedStore.registerTarget(
            dlKey, MochiCardExpandSharedSlot.TITLE, isInlineTopBarTitle = false, 0f, ContentScale.Fit,
            targetCoords, root, alphaProvider = { 1f },
        )
        assertEquals(revBeforeLateMount + 1, registry.activeTargetRevision)
    }

    @Test
    fun clearFlightWithStaleExpectedVersionNeverKillsNewerDownloadsFlight() {
        val registry = MochiCardExpandRegistry()
        val songsSource = MochiCardExpandSourceHostGeometry(
            key = MochiCardExpandKey.LibraryCategory(LibrarySubPage.ALL_SONGS),
            parentRoute = BrowseRoute.TabRoot,
            sourceId = "cat_songs",
            rowRectInHost = wideRowRect,
            cornerRadiusDp = 16f,
            containerColor = Color.White,
        )
        val downloadsSource = MochiCardExpandSourceHostGeometry(
            key = MochiCardExpandKey.Downloads,
            parentRoute = BrowseRoute.TabRoot,
            sourceId = "cat_dl",
            rowRectInHost = wideRowRect,
            cornerRadiusDp = 26f,
            containerColor = Color.White,
        )

        registry.beginFlight(songsSource, isClosing = true, readExpandFraction = { 0.4f })
        val browseFlightVersion = registry.activeFlightVersion

        // Browse dissolves offscreen and clears; user immediately opens Layer-1.5 Downloads
        registry.clearFlight(expectedFlightVersion = browseFlightVersion)
        registry.beginFlight(downloadsSource, isClosing = false, readExpandFraction = { 0.1f })
        val downloadsFlightVersion = registry.activeFlightVersion
        assertTrue(downloadsFlightVersion > browseFlightVersion)
        assertEquals(MochiCardExpandKey.Downloads, registry.activeFlightKey)

        // Orphaned browse coroutine finishing later MUST NOT clear the live Downloads flight
        registry.clearFlight(expectedFlightVersion = browseFlightVersion)
        assertTrue(registry.isFlightActive)
        assertEquals(MochiCardExpandKey.Downloads, registry.activeFlightKey)

        // Matching version clears cleanly
        registry.clearFlight(expectedFlightVersion = downloadsFlightVersion)
        assertFalse(registry.isFlightActive)
        assertNull(registry.activeFlightKey)
    }

    @Test
    fun driverMidFlightReversalPreservesLivePositionAndLatchedFadeInsteadOfJumpingToFullScreen() {
        val memory = MochiCardExpandFlightMemory()
        val driver = MochiCardExpandDriverState(memory)
        val midOpenFrame = MochiCardExpandMath.computeFrame(
            progress = 0.42f, move = 0.48f, fadeClock = 1f, fadeClosing = false,
            fadeFromCover = 0f, fadeFromCard = 0f, fadeFromOccluder = 0f,
            back = 0f, backEdge = 0, backDy = 0f, dissolveAlpha = 1f,
            hostSize = hostSize, sourceRect = wideRowRect, sourceCornerPx = 42f,
            sourceColor = Color.White, destinationBgColor = Color.LightGray,
            screenCorners = screenCorners, predictiveFallbackCornerPx = 84f,
            isDarkTheme = false,
        )
        memory.turnProgressVelocity = 2.4f
        memory.turnMoveVelocity = 2.9f

        driver.prepareStart(
            isClosing = true,
            isReversal = true,
            curP = 0.42f,
            curM = 0.48f,
            curF = 1f,
            curB = 0f,
            reversalSampleFrame = midOpenFrame,
            sourceKey = MochiCardExpandKey.Downloads,
        )
        assertEquals(0.42f, driver.pendingStartProgress, 1e-4f)
        assertEquals(0.48f, driver.pendingStartMove, 1e-4f)
        assertEquals(0f, driver.pendingStartFade, 1e-4f)
        assertTrue(memory.fadeClosing)
        assertEquals(midOpenFrame.coverAlpha, memory.fadeFromCover, 1e-4f)
        assertEquals(2.4f, memory.turnProgressVelocity, 1e-4f)
        assertEquals(2.9f, memory.turnMoveVelocity, 1e-4f)

        // Predictive back commit seed consumed cleanly on fresh close
        memory.latchCommitSeed(
            MochiCardExpandFlightMemory.PredictiveCommitSeed(
                key = MochiCardExpandKey.Downloads,
                back = 0.55f,
                backEdge = BackEventCompat.EDGE_LEFT,
                backDy = 80f,
            ),
        )
        driver.prepareStart(
            isClosing = true,
            isReversal = false,
            curP = 1f,
            curM = 1f,
            curF = 1f,
            curB = 0f,
            reversalSampleFrame = null,
            sourceKey = MochiCardExpandKey.Downloads,
        )
        assertEquals(0.55f, driver.pendingStartBack, 1e-4f)
        assertEquals(BackEventCompat.EDGE_LEFT, driver.activeBackEdge)
        assertEquals(80f, driver.activeBackDy, 1e-4f)
        assertNull(memory.pendingCommitSeed)
    }

    // -------------------------------------------------------------------------
    // 5. Deferred wide-card close cover when no shared element is flying
    // -------------------------------------------------------------------------

    @Test
    fun closeCoverWithoutSharedFlightDefersFillUntilVisibleCollapseWhileKeepingSharedCurveCrisp() {
        // Pure curve checkpoints
        assertEquals(0f, MochiCardExpandMath.closeCoverAlphaWithoutShared(1f), 1e-4f)
        assertEquals(0f, MochiCardExpandMath.closeCoverAlphaWithoutShared(0.85f), 1e-4f)
        assertEquals(0f, MochiCardExpandMath.closeCoverAlphaWithoutShared(0.60f), 1e-4f)
        assertTrue(MochiCardExpandMath.closeCoverAlphaWithoutShared(0.35f) in 0.45f..0.70f)
        assertEquals(1f, MochiCardExpandMath.closeCoverAlphaWithoutShared(0.14f), 1e-4f)
        assertEquals(1f, MochiCardExpandMath.closeCoverAlphaWithoutShared(0f), 1e-4f)

        // Early close frame (p = 0.85, fadeClock = 0.75):
        // - WITH shared element (Songs/Genres/Playlists): crisp 1.0 cover so flying title/cover pops
        // - WITHOUT shared element (ArtistDetail/Downloads): 0.0 cover (zero white-out flash!)
        val earlyWithShared = MochiCardExpandMath.computeFrame(
            progress = 0.85f, move = 0.85f, fadeClock = 0.75f, fadeClosing = true,
            fadeFromCover = 0f, fadeFromCard = 0f, fadeFromOccluder = 0f,
            back = 0f, backEdge = 0, backDy = 0f, dissolveAlpha = 1f,
            hostSize = hostSize, sourceRect = wideRowRect, sourceCornerPx = 42f,
            sourceColor = Color.White, destinationBgColor = Color.White,
            screenCorners = screenCorners, predictiveFallbackCornerPx = 84f,
            isDarkTheme = false, hasActiveSharedFlight = true,
        )
        val earlyWithoutShared = MochiCardExpandMath.computeFrame(
            progress = 0.85f, move = 0.85f, fadeClock = 0.75f, fadeClosing = true,
            fadeFromCover = 0f, fadeFromCard = 0f, fadeFromOccluder = 0f,
            back = 0f, backEdge = 0, backDy = 0f, dissolveAlpha = 1f,
            hostSize = hostSize, sourceRect = wideRowRect, sourceCornerPx = 42f,
            sourceColor = Color.White, destinationBgColor = Color.White,
            screenCorners = screenCorners, predictiveFallbackCornerPx = 84f,
            isDarkTheme = false, hasActiveSharedFlight = false,
        )
        assertEquals(1f, earlyWithShared.coverAlpha, 1e-4f)
        assertEquals(0f, earlyWithoutShared.coverAlpha, 1e-4f)

        // Mid collapse (p = 0.35) dissolves softly, and settles to 1.0 right as wideCardAlpha enters at p = 0.14
        val midWithoutShared = MochiCardExpandMath.computeFrame(
            progress = 0.35f, move = 0.35f, fadeClock = 1f, fadeClosing = true,
            fadeFromCover = 0f, fadeFromCard = 0f, fadeFromOccluder = 0f,
            back = 0f, backEdge = 0, backDy = 0f, dissolveAlpha = 1f,
            hostSize = hostSize, sourceRect = wideRowRect, sourceCornerPx = 42f,
            sourceColor = Color.White, destinationBgColor = Color.White,
            screenCorners = screenCorners, predictiveFallbackCornerPx = 84f,
            isDarkTheme = false, hasActiveSharedFlight = false,
        )
        val tailWithoutShared = MochiCardExpandMath.computeFrame(
            progress = 0.14f, move = 0.14f, fadeClock = 1f, fadeClosing = true,
            fadeFromCover = 0f, fadeFromCard = 0f, fadeFromOccluder = 0f,
            back = 0f, backEdge = 0, backDy = 0f, dissolveAlpha = 1f,
            hostSize = hostSize, sourceRect = wideRowRect, sourceCornerPx = 42f,
            sourceColor = Color.White, destinationBgColor = Color.White,
            screenCorners = screenCorners, predictiveFallbackCornerPx = 84f,
            isDarkTheme = false, hasActiveSharedFlight = false,
        )
        assertTrue(midWithoutShared.coverAlpha in 0.45f..0.70f)
        assertEquals(1f, tailWithoutShared.coverAlpha, 1e-4f)

        // Mid-flight open -> close reversal preserves C0 continuity at fadeClock = 0f
        val reversalT0 = MochiCardExpandMath.computeFrame(
            progress = 0.40f, move = 0.40f, fadeClock = 0f, fadeClosing = true,
            fadeFromCover = 0.42f, fadeFromCard = 0f, fadeFromOccluder = 0f,
            back = 0f, backEdge = 0, backDy = 0f, dissolveAlpha = 1f,
            hostSize = hostSize, sourceRect = wideRowRect, sourceCornerPx = 42f,
            sourceColor = Color.White, destinationBgColor = Color.White,
            screenCorners = screenCorners, predictiveFallbackCornerPx = 84f,
            isDarkTheme = false, hasActiveSharedFlight = false,
        )
        assertEquals(0.42f, reversalT0.coverAlpha, 1e-4f)
    }

    @Test
    fun registryLatchesHasActiveSharedFlightForSharedTargetsAndClearsForArtistDownloadsOrScrolledOffCover() {
        val registry = MochiCardExpandRegistry().apply {
            hostOriginInRoot = Offset.Zero
            hostViewportSize = hostSize
        }
        val root = MochiCardExpandCoordinateRootRef().apply {
            coordinates = FakeLayoutCoordinates(Rect(0f, 0f, 1080f, 2400f))
        }

        // 1) ArtistRow / Downloads (no shared targets) -> hasActiveSharedFlight = false
        val artistKey = MochiCardExpandKey.ArtistRow(ServerId("s1"), "ar_1")
        val artistSource = MochiCardExpandSourceHostGeometry(
            key = artistKey, parentRoute = BrowseRoute.LibrarySub(LibrarySubPage.ALL_ARTISTS), sourceId = "artist_ar_1",
            rowRectInHost = wideRowRect, cornerRadiusDp = 14f, containerColor = Color.White,
        )
        registry.beginFlight(artistSource, isClosing = true, readExpandFraction = { 1f }, statusBarTopPx = 96f)
        assertFalse(registry.hasActiveSharedFlight)

        val dlSource = MochiCardExpandSourceHostGeometry(
            key = MochiCardExpandKey.Downloads, parentRoute = BrowseRoute.TabRoot, sourceId = "library_cat_DOWNLOADS",
            rowRectInHost = wideRowRect, cornerRadiusDp = 26f, containerColor = Color.White,
        )
        registry.beginFlight(dlSource, isClosing = true, readExpandFraction = { 1f }, statusBarTopPx = 96f)
        assertFalse(registry.hasActiveSharedFlight)

        // 2) Songs (TITLE target attached) -> hasActiveSharedFlight = true
        val songsKey = MochiCardExpandKey.LibraryCategory(LibrarySubPage.ALL_SONGS)
        val songsSource = MochiCardExpandSourceHostGeometry(
            key = songsKey, parentRoute = BrowseRoute.TabRoot, sourceId = "library_cat_SONGS",
            rowRectInHost = wideRowRect, cornerRadiusDp = 16f, containerColor = Color.White,
        )
        registry.sharedStore.registerTarget(
            songsKey, MochiCardExpandSharedSlot.TITLE, isInlineTopBarTitle = false, 0f, ContentScale.Fit,
            FakeLayoutCoordinates(Rect(60f, 240f, 360f, 340f)), root, alphaProvider = { 1f },
        )
        registry.beginFlight(songsSource, isClosing = true, readExpandFraction = { 1f }, statusBarTopPx = 96f)
        assertTrue(registry.hasActiveSharedFlight)

        // 3) PlaylistRow: visible hero cover -> true; scrolled off above status bar -> false
        val plKey = MochiCardExpandKey.PlaylistRow(ServerId("s1"), "pl_1")
        val plSource = MochiCardExpandSourceHostGeometry(
            key = plKey, parentRoute = BrowseRoute.LibrarySub(LibrarySubPage.ALL_PLAYLISTS), sourceId = "pl_1",
            rowRectInHost = wideRowRect, cornerRadiusDp = 14f, containerColor = Color.White,
        )
        registry.sharedStore.registerTarget(
            plKey, MochiCardExpandSharedSlot.COVER, isInlineTopBarTitle = false, 16f, ContentScale.Crop,
            FakeLayoutCoordinates(Rect(210f, 220f, 870f, 880f)), root, alphaProvider = null,
        )
        registry.beginFlight(plSource, isClosing = true, readExpandFraction = { 1f }, statusBarTopPx = 96f)
        assertTrue(registry.hasActiveSharedFlight)

        registry.sharedStore.registerTarget(
            plKey, MochiCardExpandSharedSlot.COVER, isInlineTopBarTitle = false, 16f, ContentScale.Crop,
            FakeLayoutCoordinates(Rect(210f, -200f, 870f, 460f)), root, alphaProvider = null,
        )
        registry.beginFlight(plSource, isClosing = true, readExpandFraction = { 1f }, statusBarTopPx = 96f)
        assertFalse(registry.hasActiveSharedFlight)

        registry.clearFlight()
        assertFalse(registry.hasActiveSharedFlight)
    }

    @Test
    fun computeMochiSharedLayerMixPreventsOpenFrameZeroEarlySnapWhilePreservingCloseFrameZero() {
        // Opening Frame 0 when only target layer is ready must keep sharedCrossfadeMix (0f at t = 0)
        // instead of snapping mix = 1f over the source row.
        assertEquals(0f, computeMochiSharedLayerMix(canDrawFrom = false, canDrawTo = true, sharedCrossfadeMix = 0f, isClosing = false), 1e-4f)
        assertEquals(0.45f, computeMochiSharedLayerMix(canDrawFrom = false, canDrawTo = true, sharedCrossfadeMix = 0.45f, isClosing = false), 1e-4f)
        // Closing Frame 0 when only target layer is ready keeps mix = 1f so the outgoing title never blanks.
        assertEquals(1f, computeMochiSharedLayerMix(canDrawFrom = false, canDrawTo = true, sharedCrossfadeMix = 1f, isClosing = true), 1e-4f)
        // Both layers ready or source-only follow the exact crossfade curve / source fallback.
        assertEquals(0.38f, computeMochiSharedLayerMix(canDrawFrom = true, canDrawTo = true, sharedCrossfadeMix = 0.38f, isClosing = false), 1e-4f)
        assertEquals(0f, computeMochiSharedLayerMix(canDrawFrom = true, canDrawTo = false, sharedCrossfadeMix = 0.8f, isClosing = true), 1e-4f)
        assertEquals(0f, computeMochiSharedLayerMix(canDrawFrom = false, canDrawTo = false, sharedCrossfadeMix = 0.5f, isClosing = false), 1e-4f)
    }

    @Test
    fun downloadsSharedTitleFlightActivatesWithMatchingSourceAndDisablesInOfflineMode() {
        val registry = MochiCardExpandRegistry().apply {
            hostOriginInRoot = Offset.Zero
            hostViewportSize = hostSize
        }
        val root = MochiCardExpandCoordinateRootRef().apply {
            coordinates = FakeLayoutCoordinates(Rect(0f, 0f, 1080f, 2400f))
        }
        val dlKey = MochiCardExpandKey.Downloads
        val dlSource = MochiCardExpandSourceHostGeometry(
            key = dlKey, parentRoute = BrowseRoute.TabRoot, sourceId = "library_cat_DOWNLOADS",
            rowRectInHost = wideRowRect, cornerRadiusDp = 26f, containerColor = Color.White,
        )
        registry.sharedStore.registerTarget(
            dlKey, MochiCardExpandSharedSlot.TITLE, isInlineTopBarTitle = false, 0f, ContentScale.Fit,
            FakeLayoutCoordinates(Rect(60f, 240f, 440f, 340f)), root, alphaProvider = { 1f },
        )

        // Offline mode: source row omitted shared title registration -> target stays live & no-shared curve applies
        registry.beginFlight(dlSource, isClosing = true, readExpandFraction = { 1f }, statusBarTopPx = 96f)
        assertFalse(registry.hasActiveSharedFlightFor(dlKey, "library_cat_DOWNLOADS"))
        assertFalse(registry.isSharedFlightActiveForTarget(dlKey, MochiCardExpandSharedSlot.TITLE, isInlineTopBarTitle = false))

        // Normal mode: source row registered verbatim shared title -> shared flight activates for close
        registry.sharedStore.registerSource(
            dlKey, "library_cat_DOWNLOADS", MochiCardExpandSharedSlot.TITLE, 0f, ContentScale.Fit,
            FakeLayoutCoordinates(Rect(160f, 880f, 460f, 940f)), root,
        )
        registry.beginFlight(dlSource, isClosing = true, readExpandFraction = { 1f }, statusBarTopPx = 96f)
        assertTrue(registry.hasActiveSharedFlightFor(dlKey, "library_cat_DOWNLOADS"))
        assertTrue(registry.isSharedFlightActiveForTarget(dlKey, MochiCardExpandSharedSlot.TITLE, isInlineTopBarTitle = false))
    }

    @Test
    fun browseBackdropFreezesBeforeSourceCaptureAndDuringDownloadsClose() {
        val registry = MochiCardExpandRegistry().apply {
            hostOriginInRoot = Offset.Zero
            hostViewportSize = hostSize
        }
        // Idle registry never freezes Layer 0 backdrop and ignores notifyLayerCaptured()
        val revIdle = registry.capturedLayerRevision
        registry.notifyLayerCaptured()
        assertEquals(revIdle, registry.capturedLayerRevision)
        assertFalse(shouldFreezeBrowseBackdropForMochiCardExpand(registry, dockExclusionHeightPx = 528f))

        // Active flight before sourceLayer capture freezes Layer 0 backdrop to prevent nested GraphicsLayer.record collision
        val dlSource = MochiCardExpandSourceHostGeometry(
            key = MochiCardExpandKey.Downloads, parentRoute = BrowseRoute.TabRoot, sourceId = "library_cat_DOWNLOADS",
            rowRectInHost = wideRowRect, cornerRadiusDp = 26f, containerColor = Color.White,
        )
        registry.beginFlight(dlSource, isClosing = true, readExpandFraction = { 0.95f }, statusBarTopPx = 96f)
        assertTrue(shouldFreezeBrowseBackdropForMochiCardExpand(registry, dockExclusionHeightPx = 528f))
        registry.notifyLayerCaptured()
        assertEquals(revIdle + 1, registry.capturedLayerRevision)

        // Closing Downloads keeps backdrop frozen while stationary, then clears cleanly on clearFlight()
        registry.clearFlight()
        assertFalse(shouldFreezeBrowseBackdropForMochiCardExpand(registry, dockExclusionHeightPx = 528f))
    }
}
