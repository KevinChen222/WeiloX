package com.amplayer.navidrome.ui.navigation

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.AlignmentLine
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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

class LibraryTitleZoomTransitionTest {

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

    private val dummyIcon: ImageVector = ImageVector.Builder(
        name = "test_icon",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).build()

    private val sourceStyle = TextStyle(fontSize = 19.sp, fontWeight = FontWeight.Normal)
    private val targetLargeStyle = TextStyle(fontSize = 34.sp, fontWeight = FontWeight.Bold)
    private val targetInlineStyle = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.SemiBold)

    private fun testIconVisual(containerColor: Color? = null): LibraryTitleZoomIconVisual =
        LibraryTitleZoomIconVisual(
            icon = dummyIcon,
            tint = Color.Red,
            containerColor = containerColor,
            containerCornerDp = if (containerColor != null) 6f else 0f,
            slotSizeDp = if (containerColor != null) 40f else 28f,
            iconSizeDp = if (containerColor != null) 20f else 22f,
        )

    private fun sampleSource(
        key: LibraryTitleZoomKey = LibraryTitleZoomKey.Category(LibrarySubPage.ALL_SONGS),
        parentRoute: BrowseRoute = BrowseRoute.TabRoot,
        sourceId: String = "library_cat_SONGS",
        label: String = "歌曲",
        titleRect: Rect = Rect(168f, 520f, 640f, 588f),
        iconRect: Rect? = Rect(72f, 514f, 156f, 598f),
    ): LibraryTitleZoomSourceHostGeometry = LibraryTitleZoomSourceHostGeometry(
        payload = LibraryTitleZoomSourcePayload(
            key = key,
            parentRoute = parentRoute,
            sourceId = sourceId,
            label = label,
            textStyle = sourceStyle,
            textColor = Color.Black,
            iconVisual = iconRect?.let { testIconVisual() },
        ),
        titleRectInHost = titleRect,
        iconRectInHost = iconRect,
        rowRectInHost = Rect(60f, 488f, 1020f, 624f),
    )

    private fun sampleTarget(
        key: LibraryTitleZoomKey = LibraryTitleZoomKey.Category(LibrarySubPage.ALL_SONGS),
        label: String = "歌曲",
        rect: Rect = Rect(60f, 240f, 420f, 360f),
        isInline: Boolean = false,
    ): LibraryTitleZoomTargetHostGeometry = LibraryTitleZoomTargetHostGeometry(
        key = key,
        label = label,
        titleRectInHost = rect,
        textStyle = if (isInline) targetInlineStyle else targetLargeStyle,
        textColor = Color.Black,
        isInlineTopBarTitle = isInline,
    )

    // -------------------------------------------------------------------------
    // 1. Route-to-key & multi-level parent matching
    // -------------------------------------------------------------------------

    @Test
    fun routeKeyMappingCoversAllLibraryCategoriesAndNestedRoutes() {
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
                LibraryTitleZoomKey.Category(page),
                libraryTitleZoomKeyForBrowseRoute(BrowseRoute.LibrarySub(page)),
            )
        }

        assertEquals(
            LibraryTitleZoomKey.Genre("Jazz"),
            libraryTitleZoomKeyForBrowseRoute(
                BrowseRoute.LibrarySub(LibrarySubPage.GENRE_DETAIL("Jazz")),
            ),
        )
        assertEquals(
            LibraryTitleZoomKey.LocalFolder("root_a", "Hi-Res/Jazz"),
            libraryTitleZoomKeyForBrowseRoute(
                BrowseRoute.LibrarySub(
                    LibrarySubPage.LOCAL_FOLDER("root_a", "Hi-Res/Jazz", "Jazz"),
                ),
            ),
        )
        assertNull(libraryTitleZoomKeyForBrowseRoute(BrowseRoute.LibrarySub(LibrarySubPage.GENRE_ALBUMS)))
        assertNull(libraryTitleZoomKeyForBrowseRoute(BrowseRoute.TabRoot))
        assertNull(libraryTitleZoomKeyForBrowseRoute(BrowseRoute.AlbumDetail(ServerId("s1"), "a1")))
    }

    @Test
    fun parentRouteMatchingMatchesLocalFolderIdentityIgnoringDisplayTitle() {
        val parentA = BrowseRoute.LibrarySub(LibrarySubPage.LOCAL_FOLDER("r1", "Music/Rock", "Rock"))
        val parentB = BrowseRoute.LibrarySub(LibrarySubPage.LOCAL_FOLDER("r1", "Music/Rock", "ROCK"))
        val parentDifferentPath = BrowseRoute.LibrarySub(LibrarySubPage.LOCAL_FOLDER("r1", "Music/Pop", "Pop"))

        assertTrue(libraryTitleZoomParentMatches(parentA, parentB))
        assertFalse(libraryTitleZoomParentMatches(parentA, parentDifferentPath))
        assertFalse(libraryTitleZoomParentMatches(parentA, BrowseRoute.LibrarySub(LibrarySubPage.MUSIC_FOLDERS)))
        assertFalse(libraryTitleZoomParentMatches(BrowseRoute.TabRoot, BrowseRoute.LibrarySub(LibrarySubPage.ALL_GENRES)))
    }

    // -------------------------------------------------------------------------
    // 2. Geometry math, boundary continuity, icon motion, dividers & reduced motion
    // -------------------------------------------------------------------------

    @Test
    fun computeFrameMaintainsExactStartAndEndContinuityWithZeroPopOrJump() {
        val srcRect = Rect(168f, 520f, 640f, 588f)
        val iconRect = Rect(72f, 514f, 156f, 598f)
        val dstRect = Rect(60f, 240f, 420f, 360f)

        val startOpen = LibraryTitleZoomMath.computeFrame(
            expandFraction = 0f,
            isClosing = false,
            sourceTitleRect = srcRect,
            sourceIconRect = iconRect,
            targetTitleRect = dstRect,
            sourceFontSizeSp = 19f,
            targetFontSizeSp = 34f,
            hostHeightPx = 2400f,
            isSameLabel = true,
        )
        assertEquals(srcRect.left, startOpen.titleAnchorX, 1e-3f)
        assertEquals(srcRect.center.y, startOpen.titleAnchorY, 1e-3f)
        assertEquals(1f, startOpen.sourceTextScale, 1e-4f)
        assertEquals(1f, startOpen.sourceTextAlpha, 1e-4f)
        assertEquals(0f, startOpen.targetTextAlpha, 1e-4f)
        assertTrue(startOpen.hasIcon)
        assertEquals(iconRect.center.x, startOpen.iconCenterX, 1e-3f)
        assertEquals(iconRect.center.y, startOpen.iconCenterY, 1e-3f)
        assertEquals(1f, startOpen.iconScale, 1e-4f)
        assertEquals(1f, startOpen.iconAlpha, 1e-4f)
        assertEquals(1f, startOpen.sourceRowAccessoryAlpha, 1e-4f)
        // Parent list & hairline dividers must be 100% untouched at Frame 0
        assertEquals(1f, startOpen.parentUnderlayScale, 1e-4f)
        assertEquals(0f, startOpen.parentUnderlayBlurDp, 1e-4f)
        assertEquals(0f, startOpen.parentUnderlayScrimAlpha, 1e-4f)
        assertEquals(0f, startOpen.destinationCanvasAlpha, 1e-4f)
        assertEquals(0f, startOpen.destinationContentAlpha, 1e-4f)
        assertEquals(LibraryTitleZoomMath.DESTINATION_MAX_CORNER_DP, startOpen.destinationCornerDp, 1e-4f)

        val endOpen = LibraryTitleZoomMath.computeFrame(
            expandFraction = 1f,
            isClosing = false,
            sourceTitleRect = srcRect,
            sourceIconRect = iconRect,
            targetTitleRect = dstRect,
            sourceFontSizeSp = 19f,
            targetFontSizeSp = 34f,
            hostHeightPx = 2400f,
            isSameLabel = true,
        )
        assertEquals(dstRect.left, endOpen.titleAnchorX, 1e-3f)
        assertEquals(dstRect.center.y, endOpen.titleAnchorY, 1e-3f)
        assertEquals(1f, endOpen.targetTextScale, 1e-4f)
        assertEquals(1f, endOpen.targetTextAlpha, 1e-4f)
        assertEquals(0f, endOpen.sourceTextAlpha, 1e-4f)
        assertEquals(0f, endOpen.iconAlpha, 1e-4f)
        assertEquals(0f, endOpen.sourceRowAccessoryAlpha, 1e-4f)
        assertEquals(LibraryTitleZoomMath.PARENT_UNDERLAY_MIN_SCALE, endOpen.parentUnderlayScale, 1e-4f)
        assertEquals(LibraryTitleZoomMath.PARENT_UNDERLAY_MAX_BLUR_DP, endOpen.parentUnderlayBlurDp, 1e-4f)
        assertEquals(LibraryTitleZoomMath.PARENT_UNDERLAY_MAX_SCRIM_ALPHA_LIGHT, endOpen.parentUnderlayScrimAlpha, 1e-4f)
        assertEquals(1f, endOpen.destinationCanvasAlpha, 1e-4f)
        assertEquals(1f, endOpen.destinationContentAlpha, 1e-4f)
        assertEquals(1f, endOpen.destinationContentScale, 1e-4f)
        assertEquals(0f, endOpen.destinationContentTranslationY, 1e-4f)
        assertEquals(0f, endOpen.destinationCornerDp, 1e-4f)
    }

    @Test
    fun iconTracksBesideTextAndFadesSmoothlyWithoutSuddenPopOnOpenAndClose() {
        val srcRect = Rect(168f, 600f, 600f, 668f)
        val iconRect = Rect(72f, 594f, 156f, 678f)
        val dstRect = Rect(60f, 240f, 420f, 360f)

        var previousIconAlpha = 1f
        var previousIconY = iconRect.center.y
        for (step in 0..20) {
            val f = step / 20f
            val frame = LibraryTitleZoomMath.computeFrame(
                expandFraction = f,
                isClosing = false,
                sourceTitleRect = srcRect,
                sourceIconRect = iconRect,
                targetTitleRect = dstRect,
                sourceFontSizeSp = 19f,
                targetFontSizeSp = 34f,
                hostHeightPx = 2400f,
            )
            // Monotonically fades out on open (therefore monotonically restores on close)
            assertTrue("iconAlpha should decrease monotonically at f=$f", frame.iconAlpha <= previousIconAlpha + 1e-5f)
            // Icon stays on the leading side of the title anchor throughout motion
            assertTrue("icon must remain to the left of title anchor at f=$f", frame.iconCenterX < frame.titleAnchorX)
            // Icon glides smoothly upward with the title
            assertTrue("icon should travel upward smoothly at f=$f", frame.iconCenterY <= previousIconY + 1e-3f)
            // Hairline-preserving parent underlay scales and blurs monotonically
            assertTrue(frame.parentUnderlayScale in LibraryTitleZoomMath.PARENT_UNDERLAY_MIN_SCALE..1f)
            assertTrue(frame.parentUnderlayBlurDp in 0f..LibraryTitleZoomMath.PARENT_UNDERLAY_MAX_BLUR_DP)
            previousIconAlpha = frame.iconAlpha
            previousIconY = frame.iconCenterY
        }

        // At f = 0.20 (mid-early flight), icon is still smoothly visible and moving with text
        val earlyMid = LibraryTitleZoomMath.computeFrame(
            expandFraction = 0.20f,
            isClosing = true,
            sourceTitleRect = srcRect,
            sourceIconRect = iconRect,
            targetTitleRect = dstRect,
            sourceFontSizeSp = 19f,
            targetFontSizeSp = 34f,
            hostHeightPx = 2400f,
        )
        assertTrue(earlyMid.iconAlpha in 0.4f..0.95f)
        assertTrue(earlyMid.iconScale > 1f)
    }

    @Test
    fun differentLabelCrossfadeTopClipReducedMotionAndTimeScaleBehaveCleanly() {
        val srcRect = Rect(168f, 110f, 600f, 178f)
        val dstRect = Rect(60f, 240f, 520f, 360f)

        // Different labels (e.g. "已下载与缓存" -> "离线下载与缓存") crossfade cleanly
        val midDiff = LibraryTitleZoomMath.computeFrame(
            expandFraction = 0.30f,
            isClosing = false,
            sourceTitleRect = srcRect,
            sourceIconRect = null,
            targetTitleRect = dstRect,
            sourceFontSizeSp = 19f,
            targetFontSizeSp = 34f,
            hostHeightPx = 2400f,
            topChromeBottomInHostPx = 180f,
            isSameLabel = false,
        )
        assertTrue(midDiff.sourceTextAlpha in 0.05f..0.95f)
        assertTrue(midDiff.targetTextAlpha in 0.05f..0.95f)
        assertEquals(0f, midDiff.flyingTopClipPx, 1e-4f) // unclipped past TOP_CLIP_UNCLIP_END (0.25f)

        // Partially occluded source row at f = 0f clips to topChromeBottomInHostPx
        val occludedStart = LibraryTitleZoomMath.computeFrame(
            expandFraction = 0f,
            isClosing = false,
            sourceTitleRect = srcRect,
            sourceIconRect = null,
            targetTitleRect = dstRect,
            sourceFontSizeSp = 19f,
            targetFontSizeSp = 34f,
            hostHeightPx = 2400f,
            topChromeBottomInHostPx = 180f,
            isSameLabel = false,
        )
        assertEquals(180f, occludedStart.flyingTopClipPx, 1e-3f)

        // Reduced motion disables flying text/icon & blur/scale and uses pure crossfade
        val reduced = LibraryTitleZoomMath.computeFrame(
            expandFraction = 0.45f,
            isClosing = false,
            dissolveAlpha = 0.8f,
            reduceMotion = true,
            sourceTitleRect = srcRect,
            sourceIconRect = Rect(72f, 104f, 156f, 188f),
            targetTitleRect = dstRect,
            sourceFontSizeSp = 19f,
            targetFontSizeSp = 34f,
            hostHeightPx = 2400f,
        )
        assertFalse(reduced.hasIcon)
        assertEquals(0f, reduced.sourceTextAlpha, 1e-4f)
        assertEquals(0f, reduced.targetTextAlpha, 1e-4f)
        assertEquals(1f, reduced.parentUnderlayScale, 1e-4f)
        assertEquals(0f, reduced.parentUnderlayBlurDp, 1e-4f)
        assertEquals(0f, reduced.parentUnderlayScrimAlpha, 1e-4f)
        assertEquals(0f, reduced.destinationCornerDp, 1e-4f)
        assertEquals(0.45f * 0.8f, reduced.destinationCanvasAlpha, 1e-4f)
        assertEquals(0.45f * 0.8f, reduced.destinationContentAlpha, 1e-4f)

        // LocalJellyTimeScale scales spring stiffness quadratically (0.5x -> 0.25x stiffness)
        val normalOpen = LibraryTitleZoomMath.openSpringSpec(1f)
        val slowOpen = LibraryTitleZoomMath.openSpringSpec(0.5f)
        assertEquals(normalOpen.stiffness * 0.25f, slowOpen.stiffness, 1e-2f)
        assertTrue(LibraryTitleZoomMath.offscreenDissolveDurationMs(0.5f) > LibraryTitleZoomMath.offscreenDissolveDurationMs(1f))

        // NaN / Infinity inputs never leak NaN
        val nanGuard = LibraryTitleZoomMath.computeFrame(
            expandFraction = Float.NaN,
            isClosing = false,
            dissolveAlpha = Float.NaN,
            sourceTitleRect = Rect(Float.NaN, Float.POSITIVE_INFINITY, 100f, 100f),
            sourceIconRect = Rect(0f, 0f, Float.NaN, 10f),
            targetTitleRect = dstRect,
            sourceFontSizeSp = Float.NaN,
            targetFontSizeSp = 0f,
            hostHeightPx = 0f,
            topChromeBottomInHostPx = Float.NaN,
        )
        assertTrue(nanGuard.titleAnchorX.isFinite())
        assertTrue(nanGuard.titleAnchorY.isFinite())
        assertTrue(nanGuard.sourceTextScale.isFinite())
        assertTrue(nanGuard.targetTextScale.isFinite())
        assertTrue(nanGuard.destinationCanvasAlpha.isFinite())
        assertFalse(nanGuard.hasIcon)
    }

    // -------------------------------------------------------------------------
    // 3. Multi-level registry stack (Home -> Sub-list -> Nested -> Sub-list -> Home)
    // -------------------------------------------------------------------------

    @Test
    fun multiLevelGenreNavigationRetainsAndResolvesEveryLevelIndependently() {
        val registry = LibraryTitleZoomRegistry()
        val hostOrigin = Offset.Zero
        val hostW = 1080f
        val hostH = 2400f

        val genresKey = LibraryTitleZoomKey.Category(LibrarySubPage.ALL_GENRES)
        val rockKey = LibraryTitleZoomKey.Genre("Rock")
        val allGenresRoute = BrowseRoute.LibrarySub(LibrarySubPage.ALL_GENRES)
        val rockRoute = BrowseRoute.LibrarySub(LibrarySubPage.GENRE_DETAIL("Rock"))

        // Level 0 (Library Home): register "流派" row
        val homeCoordRoot = LibraryTitleZoomCoordinateRootRef().apply {
            coordinates = FakeLayoutCoordinates(Rect(0f, 0f, hostW, hostH))
        }
        registry.registerOrUpdateRow(
            payload = LibraryTitleZoomSourcePayload(
                key = genresKey,
                parentRoute = BrowseRoute.TabRoot,
                sourceId = "library_cat_GENRES",
                label = "流派",
                textStyle = sourceStyle,
                textColor = Color.Black,
                iconVisual = testIconVisual(),
            ),
            rowCoordinates = FakeLayoutCoordinates(Rect(60f, 800f, 1020f, 930f)),
            coordinateRoot = homeCoordRoot,
        )
        registry.updateLabelCoordinates(genresKey, "library_cat_GENRES", FakeLayoutCoordinates(Rect(168f, 830f, 640f, 898f)), homeCoordRoot)
        registry.updateIconCoordinates(genresKey, "library_cat_GENRES", FakeLayoutCoordinates(Rect(72f, 824f, 156f, 908f)), homeCoordRoot)

        // Open Level 1: Library Home -> Genres
        val level1Src = registry.resolveSourceInHost(genresKey, BrowseRoute.TabRoot, hostOrigin, hostW, hostH)
        assertNotNull(level1Src)
        assertEquals("流派", level1Src!!.payload.label)
        assertNotNull(level1Src.iconRectInHost)
        registry.beginFlight(source = level1Src, target = null, isClosing = false, readExpandFraction = { 0.5f })
        registry.clearFlight() // Open settles; Home row detaches as Home unmounts
        registry.unregisterRow(genresKey, "library_cat_GENRES")

        // Level 1 (Genres list): register "Rock" row
        val genresCoordRoot = LibraryTitleZoomCoordinateRootRef().apply {
            coordinates = FakeLayoutCoordinates(Rect(0f, 0f, hostW, hostH))
        }
        registry.registerOrUpdateRow(
            payload = LibraryTitleZoomSourcePayload(
                key = rockKey,
                parentRoute = allGenresRoute,
                sourceId = "library_genre_Rock",
                label = "Rock",
                textStyle = TextStyle(fontSize = 17.sp),
                textColor = Color.Black,
                iconVisual = null,
            ),
            rowCoordinates = FakeLayoutCoordinates(Rect(60f, 440f, 1020f, 590f)),
            coordinateRoot = genresCoordRoot,
        )
        registry.updateLabelCoordinates(rockKey, "library_genre_Rock", FakeLayoutCoordinates(Rect(60f, 480f, 400f, 548f)), genresCoordRoot)

        // Open Level 2: Genres -> Rock
        val level2Src = registry.resolveSourceInHost(rockKey, allGenresRoute, hostOrigin, hostW, hostH)
        assertNotNull(level2Src)
        assertEquals("Rock", level2Src!!.payload.label)
        registry.beginFlight(source = level2Src, target = null, isClosing = false, readExpandFraction = { 0.5f })
        registry.clearFlight()
        registry.unregisterRow(rockKey, "library_genre_Rock")

        // Opening Rock from TabRoot (wrong parent) must NOT resolve Genres' retained anchor
        assertNull(registry.resolveSourceInHost(rockKey, BrowseRoute.TabRoot, hostOrigin, hostW, hostH))

        // Close Level 2: Rock -> Genres resolves retained Rock row on ALL_GENRES
        val backLevel2 = registry.resolveSourceInHost(rockKey, allGenresRoute, hostOrigin, hostW, hostH)
        assertNotNull(backLevel2)
        assertEquals(480f, backLevel2!!.titleRectInHost.top, 1e-3f)
        registry.beginFlight(source = backLevel2, target = sampleTarget(rockKey, "Rock"), isClosing = true, readExpandFraction = { 0.5f })
        registry.clearFlight()

        // Pruning outside [TabRoot, ALL_GENRES] keeps TabRoot's Genres anchor intact
        registry.pruneRetainedOutsideRoutes(setOf(BrowseRoute.TabRoot, allGenresRoute))

        // Close Level 1: Genres -> Library Home STILL resolves retained "流派" row on TabRoot!
        val backLevel1 = registry.resolveSourceInHost(genresKey, BrowseRoute.TabRoot, hostOrigin, hostW, hostH)
        assertNotNull(backLevel1)
        assertEquals("流派", backLevel1!!.payload.label)
        assertEquals(830f, backLevel1.titleRectInHost.top, 1e-3f)
        assertNotNull(backLevel1.iconRectInHost)
    }

    @Test
    fun multiLevelLocalFolderNavigationRetainsNestedFoldersAndRejectsSkippedLevels() {
        val registry = LibraryTitleZoomRegistry()
        val hostOrigin = Offset.Zero
        val hostW = 1080f
        val hostH = 2400f

        val musicFoldersRoute = BrowseRoute.LibrarySub(LibrarySubPage.MUSIC_FOLDERS)
        val hiResRoute = BrowseRoute.LibrarySub(LibrarySubPage.LOCAL_FOLDER("r1", "", "Hi-Res"))
        val jazzRoute = BrowseRoute.LibrarySub(LibrarySubPage.LOCAL_FOLDER("r1", "Jazz", "Jazz"))

        val musicFoldersKey = LibraryTitleZoomKey.Category(LibrarySubPage.MUSIC_FOLDERS)
        val hiResKey = LibraryTitleZoomKey.LocalFolder("r1", "")
        val jazzKey = LibraryTitleZoomKey.LocalFolder("r1", "Jazz")

        val coordRoot = LibraryTitleZoomCoordinateRootRef().apply {
            coordinates = FakeLayoutCoordinates(Rect(0f, 0f, hostW, hostH))
        }

        // Level 0 -> Level 1 (Home -> Music Folders)
        registry.registerOrUpdateRow(
            payload = LibraryTitleZoomSourcePayload(
                key = musicFoldersKey,
                parentRoute = BrowseRoute.TabRoot,
                sourceId = "library_cat_MUSIC_FOLDERS",
                label = "音乐文件夹",
                textStyle = sourceStyle,
                textColor = Color.Black,
                iconVisual = testIconVisual(),
            ),
            rowCoordinates = FakeLayoutCoordinates(Rect(60f, 900f, 1020f, 1030f)),
            coordinateRoot = coordRoot,
        )
        registry.updateLabelCoordinates(musicFoldersKey, "library_cat_MUSIC_FOLDERS", FakeLayoutCoordinates(Rect(168f, 930f, 500f, 998f)), coordRoot)
        val s0 = registry.resolveSourceInHost(musicFoldersKey, BrowseRoute.TabRoot, hostOrigin, hostW, hostH)!!
        registry.beginFlight(s0, null, isClosing = false) { 1f }
        registry.clearFlight()
        registry.unregisterRow(musicFoldersKey, "library_cat_MUSIC_FOLDERS")

        // Level 1 -> Level 2 (Music Folders -> Hi-Res) — test child placed BEFORE parent row!
        registry.updateLabelCoordinates(hiResKey, "local_folder_r1_", FakeLayoutCoordinates(Rect(190f, 420f, 560f, 480f)), coordRoot)
        registry.updateIconCoordinates(hiResKey, "local_folder_r1_", FakeLayoutCoordinates(Rect(60f, 400f, 180f, 520f)), coordRoot)
        registry.registerOrUpdateRow(
            payload = LibraryTitleZoomSourcePayload(
                key = hiResKey,
                parentRoute = musicFoldersRoute,
                sourceId = "local_folder_r1_",
                label = "Hi-Res",
                textStyle = sourceStyle,
                textColor = Color.Black,
                iconVisual = testIconVisual(containerColor = Color.LightGray),
            ),
            rowCoordinates = FakeLayoutCoordinates(Rect(60f, 390f, 1020f, 540f)),
            coordinateRoot = coordRoot,
        )
        val s1 = registry.resolveSourceInHost(hiResKey, musicFoldersRoute, hostOrigin, hostW, hostH)!!
        assertEquals(190f, s1.titleRectInHost.left, 1e-3f)
        assertNotNull(s1.iconRectInHost)
        assertEquals(Color.LightGray, s1.payload.iconVisual?.containerColor)
        registry.beginFlight(s1, null, isClosing = false) { 1f }
        registry.clearFlight()
        registry.unregisterRow(hiResKey, "local_folder_r1_")

        // Level 2 -> Level 3 (Hi-Res -> Jazz)
        registry.registerOrUpdateRow(
            payload = LibraryTitleZoomSourcePayload(
                key = jazzKey,
                parentRoute = hiResRoute,
                sourceId = "local_folder_r1_Jazz",
                label = "Jazz",
                textStyle = sourceStyle,
                textColor = Color.Black,
                iconVisual = testIconVisual(containerColor = Color.LightGray),
            ),
            rowCoordinates = FakeLayoutCoordinates(Rect(60f, 520f, 1020f, 670f)),
            coordinateRoot = coordRoot,
        )
        registry.updateLabelCoordinates(jazzKey, "local_folder_r1_Jazz", FakeLayoutCoordinates(Rect(190f, 550f, 460f, 610f)), coordRoot)
        val s2 = registry.resolveSourceInHost(jazzKey, hiResRoute, hostOrigin, hostW, hostH)!!
        registry.beginFlight(s2, null, isClosing = false) { 1f }
        registry.clearFlight()
        registry.unregisterRow(jazzKey, "local_folder_r1_Jazz")

        // Breadcrumb multi-level jump (Jazz -> Music Folders skipping Hi-Res) must NOT zoom!
        assertNull(registry.resolveSourceInHost(jazzKey, musicFoldersRoute, hostOrigin, hostW, hostH))

        // Normal step-by-step back: Jazz -> Hi-Res -> Music Folders -> Home all resolve cleanly
        assertNotNull(registry.resolveSourceInHost(jazzKey, hiResRoute, hostOrigin, hostW, hostH))
        assertNotNull(registry.resolveSourceInHost(hiResKey, musicFoldersRoute, hostOrigin, hostW, hostH))
        assertNotNull(registry.resolveSourceInHost(musicFoldersKey, BrowseRoute.TabRoot, hostOrigin, hostW, hostH))
    }

    @Test
    fun scrolledDestinationTargetResolvesCollapsedInlineTopBarTitleAndHidesBothTitlesDuringFlight() {
        val registry = LibraryTitleZoomRegistry()
        val key = LibraryTitleZoomKey.Category(LibrarySubPage.ALL_SONGS)
        val coordRoot = LibraryTitleZoomCoordinateRootRef().apply {
            coordinates = FakeLayoutCoordinates(Rect(0f, 0f, 1080f, 2400f))
        }

        var largeTitleAlpha = 0f // Destination page has scrolled down
        registry.registerOrUpdateTargetTitle(
            key = key,
            isInline = false,
            label = "歌曲",
            textStyle = targetLargeStyle,
            textColor = Color.Black,
            coordinates = FakeLayoutCoordinates(Rect(60f, -120f, 300f, 0f)),
            alphaProvider = { largeTitleAlpha },
            coordinateRoot = coordRoot,
        )
        registry.registerOrUpdateTargetTitle(
            key = key,
            isInline = true,
            label = "歌曲",
            textStyle = targetInlineStyle,
            textColor = Color.Black,
            coordinates = FakeLayoutCoordinates(Rect(480f, 140f, 600f, 200f)),
            alphaProvider = null,
            coordinateRoot = coordRoot,
        )

        val resolvedScrolled = registry.resolveTargetInHost(
            key = key,
            hostOriginInRoot = Offset.Zero,
            hostWidthPx = 1080f,
            hostHeightPx = 2400f,
            preferVisibleForClose = true,
            statusBarTopPx = 100f,
        )
        assertNotNull(resolvedScrolled)
        assertTrue(resolvedScrolled!!.isInlineTopBarTitle)
        assertEquals(480f, resolvedScrolled.titleRectInHost.left, 1e-3f)

        // During any active flight (open or close, top or scrolled/partial), BOTH large & inline
        // destination titles stay hidden so the flying overlay is always the sole title focus.
        registry.beginFlight(sampleSource(key = key), resolvedScrolled, isClosing = true) { 0.8f }
        assertTrue(registry.shouldHideTargetTitle(key, isInline = true))
        assertTrue(registry.shouldHideTargetTitle(key, isInline = false))
        registry.clearFlight()
        assertFalse(registry.shouldHideTargetTitle(key, isInline = true))
        assertFalse(registry.shouldHideTargetTitle(key, isInline = false))

        // Open flight also hides both titles (preventing any duplicate inline title leak)
        registry.beginFlight(sampleSource(key = key), target = null, isClosing = false) { 0.4f }
        assertTrue(registry.shouldHideTargetTitle(key, isInline = true))
        assertTrue(registry.shouldHideTargetTitle(key, isInline = false))
        registry.clearFlight()

        // When scrolled back to top (largeTitleAlpha = 1f), resolves large title instead
        largeTitleAlpha = 1f
        registry.registerOrUpdateTargetTitle(
            key = key,
            isInline = false,
            label = "歌曲",
            textStyle = targetLargeStyle,
            textColor = Color.Black,
            coordinates = FakeLayoutCoordinates(Rect(60f, 240f, 300f, 360f)),
            alphaProvider = { largeTitleAlpha },
            coordinateRoot = coordRoot,
        )
        val resolvedTop = registry.resolveTargetInHost(
            key = key,
            hostOriginInRoot = Offset.Zero,
            hostWidthPx = 1080f,
            hostHeightPx = 2400f,
            preferVisibleForClose = true,
            statusBarTopPx = 100f,
        )
        assertNotNull(resolvedTop)
        assertFalse(resolvedTop!!.isInlineTopBarTitle)
        assertEquals(240f, resolvedTop.titleRectInHost.top, 1e-3f)
    }

    @Test
    fun albumZoomStyleDepthBlurAndScaleNeverFlashBlankCanvasAndReverseContinuously() {
        // Long vertical travel (bottom row -> top large title / inline title) and short travel
        val scenarios = listOf(
            Triple(Rect(201f, 1304f, 906f, 1362f), Rect(95f, 1298f, 179f, 1368f), Rect(53f, 294f, 607f, 399f)),
            Triple(Rect(201f, 1304f, 906f, 1362f), Rect(95f, 1298f, 179f, 1368f), Rect(450f, 184f, 630f, 236f)),
            Triple(Rect(168f, 320f, 640f, 388f), Rect(72f, 314f, 156f, 398f), Rect(53f, 294f, 607f, 399f)),
        )

        // Underlay scale & blur match AlbumZoom constants (0.955f, 7.0dp)
        assertEquals(ALBUM_ZOOM_UNDERLAY_MIN_SCALE, LibraryTitleZoomMath.PARENT_UNDERLAY_MIN_SCALE, 1e-4f)
        assertEquals(ALBUM_ZOOM_UNDERLAY_MAX_BLUR_DP, LibraryTitleZoomMath.PARENT_UNDERLAY_MAX_BLUR_DP, 1e-4f)

        for ((srcRect, iconRect, dstRect) in scenarios) {
            var prevContentAlpha = -1f
            var prevCanvasAlpha = -1f
            var prevBlur = -1f
            var prevScrim = -1f
            var prevScale = 2f
            for (step in 0..40) {
                val f = step / 40f
                val openFrame = LibraryTitleZoomMath.computeFrame(
                    expandFraction = f,
                    isClosing = false,
                    sourceTitleRect = srcRect,
                    sourceIconRect = iconRect,
                    targetTitleRect = dstRect,
                    sourceFontSizeSp = 19f,
                    targetFontSizeSp = 34f,
                    hostHeightPx = 2400f,
                )
                val closeFrame = LibraryTitleZoomMath.computeFrame(
                    expandFraction = f,
                    isClosing = true,
                    sourceTitleRect = srcRect,
                    sourceIconRect = iconRect,
                    targetTitleRect = dstRect,
                    sourceFontSizeSp = 19f,
                    targetFontSizeSp = 34f,
                    hostHeightPx = 2400f,
                )

                // Zero blank-canvas white flash invariant: settle backing NEVER leads destination content.
                assertTrue(
                    "destinationCanvasAlpha (${openFrame.destinationCanvasAlpha}) must never exceed destinationContentAlpha (${openFrame.destinationContentAlpha}) at f=$f",
                    openFrame.destinationCanvasAlpha <= openFrame.destinationContentAlpha + 1e-5f,
                )
                // Symmetric open/close math guarantees 0.000 jump on mid-flight reversals.
                assertEquals(openFrame, closeFrame)

                // Monotonic progression of parent depth blur, scale, scrim, and destination reveal.
                assertTrue(openFrame.destinationContentAlpha >= prevContentAlpha - 1e-5f)
                assertTrue(openFrame.destinationCanvasAlpha >= prevCanvasAlpha - 1e-5f)
                assertTrue(openFrame.parentUnderlayBlurDp >= prevBlur - 1e-5f)
                assertTrue(openFrame.parentUnderlayScrimAlpha >= prevScrim - 1e-5f)
                assertTrue(openFrame.parentUnderlayScale <= prevScale + 1e-5f)

                prevContentAlpha = openFrame.destinationContentAlpha
                prevCanvasAlpha = openFrame.destinationCanvasAlpha
                prevBlur = openFrame.parentUnderlayBlurDp
                prevScrim = openFrame.parentUnderlayScrimAlpha
                prevScale = openFrame.parentUnderlayScale
            }
        }

        // Mid-flight (f = 0.50): parent has rack-focused deep into AlbumZoom-style blur/scale,
        // destination content is gently blooming in with zero separate white canvas slab, and
        // Light vs Dark scrims stay theme-calibrated.
        val midFlightLight = LibraryTitleZoomMath.computeFrame(
            expandFraction = 0.50f,
            isClosing = false,
            sourceTitleRect = Rect(201f, 1304f, 906f, 1362f),
            sourceIconRect = Rect(95f, 1298f, 179f, 1368f),
            targetTitleRect = Rect(53f, 294f, 607f, 399f),
            sourceFontSizeSp = 19f,
            targetFontSizeSp = 34f,
            hostHeightPx = 2400f,
            isDarkTheme = false,
        )
        val midFlightDark = LibraryTitleZoomMath.computeFrame(
            expandFraction = 0.50f,
            isClosing = false,
            sourceTitleRect = Rect(201f, 1304f, 906f, 1362f),
            sourceIconRect = Rect(95f, 1298f, 179f, 1368f),
            targetTitleRect = Rect(53f, 294f, 607f, 399f),
            sourceFontSizeSp = 19f,
            targetFontSizeSp = 34f,
            hostHeightPx = 2400f,
            isDarkTheme = true,
        )
        assertEquals(0f, midFlightLight.destinationCanvasAlpha, 1e-4f)
        assertTrue(midFlightLight.destinationContentAlpha in 0.15f..0.35f)
        assertTrue(midFlightLight.parentUnderlayBlurDp in 5.0f..5.6f)
        assertTrue(midFlightLight.parentUnderlayScale in 0.960f..0.970f)
        assertTrue(midFlightLight.parentUnderlayScrimAlpha in 0.03f..0.05f)
        assertTrue(midFlightDark.parentUnderlayScrimAlpha in 0.08f..0.10f)
        assertTrue(midFlightDark.parentUnderlayScrimAlpha > midFlightLight.parentUnderlayScrimAlpha)

        // Optical rack-focus invariant: before destination content enters (f = 0.36), parent is
        // already genuinely out-of-focus (>4dp blur) and zero blank canvas slab is painted.
        val revealOnset = LibraryTitleZoomMath.computeFrame(
            expandFraction = LibraryTitleZoomMath.CONTENT_FADE_START,
            isClosing = false,
            sourceTitleRect = Rect(201f, 1304f, 906f, 1362f),
            sourceIconRect = Rect(95f, 1298f, 179f, 1368f),
            targetTitleRect = Rect(53f, 294f, 607f, 399f),
            sourceFontSizeSp = 19f,
            targetFontSizeSp = 34f,
            hostHeightPx = 2400f,
        )
        assertEquals(0f, revealOnset.destinationContentAlpha, 1e-4f)
        assertEquals(0f, revealOnset.destinationCanvasAlpha, 1e-4f)
        assertTrue(revealOnset.parentUnderlayBlurDp >= 4.0f)

        // Long-travel clearance invariant: by the time destination reaches 100% opacity (f = 0.84),
        // the flying title has led past Row 0 (>90% of travel) and rounded corners are nearly flush.
        val fullReveal = LibraryTitleZoomMath.computeFrame(
            expandFraction = LibraryTitleZoomMath.CONTENT_FADE_END,
            isClosing = false,
            sourceTitleRect = Rect(201f, 1350f, 906f, 1410f),
            sourceIconRect = Rect(95f, 1344f, 179f, 1414f),
            targetTitleRect = Rect(53f, 294f, 607f, 399f),
            sourceFontSizeSp = 19f,
            targetFontSizeSp = 34f,
            hostHeightPx = 2400f,
        )
        assertEquals(1f, fullReveal.destinationContentAlpha, 1e-4f)
        assertEquals(0f, fullReveal.destinationCanvasAlpha, 1e-4f)
        assertTrue("Long-travel title should clear Row 0 by full reveal (y=${fullReveal.titleAnchorY})", fullReveal.titleAnchorY < 450f)
        assertTrue("Rounded corners should be nearly flush at full reveal (${fullReveal.destinationCornerDp}dp)", fullReveal.destinationCornerDp <= 2.5f)

        // Fresh Library -> Downloads modal entry resets scroll to top on Frame 0, while mid-flight
        // cancel-reversals and Settings -> Downloads entries preserve state appropriately.
        assertTrue(
            shouldResetDownloadsScrollOnModalOpen(
                wasClosed = true,
                targetModal = AppShellModalOverlay.DOWNLOADS,
                downloadsReturnTarget = AppShellModalOverlay.NONE,
            ),
        )
        assertFalse(
            shouldResetDownloadsScrollOnModalOpen(
                wasClosed = false,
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
        assertFalse(
            shouldResetDownloadsScrollOnModalOpen(
                wasClosed = true,
                targetModal = AppShellModalOverlay.SETTINGS,
                downloadsReturnTarget = AppShellModalOverlay.NONE,
            ),
        )

        // Offscreen dissolve smoothly clears blur, scrim, content, and scale back to rest.
        val dissolved = LibraryTitleZoomMath.computeFrame(
            expandFraction = 0.50f,
            isClosing = true,
            dissolveAlpha = 0f,
            sourceTitleRect = Rect(201f, 1304f, 906f, 1362f),
            sourceIconRect = Rect(95f, 1298f, 179f, 1368f),
            targetTitleRect = Rect(53f, 294f, 607f, 399f),
            sourceFontSizeSp = 19f,
            targetFontSizeSp = 34f,
            hostHeightPx = 2400f,
        )
        assertEquals(1f, dissolved.parentUnderlayScale, 1e-4f)
        assertEquals(0f, dissolved.parentUnderlayBlurDp, 1e-4f)
        assertEquals(0f, dissolved.parentUnderlayScrimAlpha, 1e-4f)
        assertEquals(0f, dissolved.destinationContentAlpha, 1e-4f)
        assertEquals(0f, dissolved.destinationCanvasAlpha, 1e-4f)
    }

    @Test
    fun entryScopedLibrarySubScrollStatesStartFreshOnReentryAndPreserveParentOnChildBack() {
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

        // Open Playlists (entry 2), then push PlaylistDetail (entry 3): entry 2 stays alive
        val playlistsFirstOpen = scrollStates.listStateForEntry(2L)
        assertEquals(0, playlistsFirstOpen.firstVisibleItemIndex)
        assertEquals(0, playlistsFirstOpen.firstVisibleItemScrollOffset)
        scrollStates.retainEntries(activeEntryIds = setOf(1L, 2L, 3L), protectedEntryId = 2L)
        assertSame(playlistsFirstOpen, scrollStates.listStateForEntry(2L))

        // Pop Playlists back to Library Home (entry 1): entry 2 stays protected during close flight
        scrollStates.retainEntries(activeEntryIds = setOf(1L), protectedEntryId = 2L)
        assertSame(playlistsFirstOpen, scrollStates.listStateForEntry(2L))

        // Re-open Playlists from Library Home (fresh entry 4): brand new state at (0, 0), old entry 2 pruned
        scrollStates.retainEntries(activeEntryIds = setOf(1L, 4L), protectedEntryId = 1L)
        val playlistsReopen = scrollStates.listStateForEntry(4L)
        assertNotSame(playlistsFirstOpen, playlistsReopen)
        assertEquals(0, playlistsReopen.firstVisibleItemIndex)
        assertEquals(0, playlistsReopen.firstVisibleItemScrollOffset)
        assertEquals(1, scrollStates.trackedEntryListStateCount)

        // Same guarantee for Level-2 GenreDetail grids (entry 5 popped -> re-entered as entry 6)
        val genreFirstOpen = scrollStates.gridStateForEntry(5L)
        val genreFirstAnchor = scrollStates.scrollAnchorForEntry(5L)
        scrollStates.retainEntries(activeEntryIds = setOf(1L, 4L, 6L), protectedEntryId = 4L)
        val genreReopen = scrollStates.gridStateForEntry(6L)
        val genreReopenAnchor = scrollStates.scrollAnchorForEntry(6L)
        assertNotSame(genreFirstOpen, genreReopen)
        assertNotSame(genreFirstAnchor, genreReopenAnchor)
        assertEquals(0, genreReopen.firstVisibleItemIndex)
        assertEquals(1, scrollStates.trackedEntryGridStateCount)
    }

    @Test
    fun offscreenDissolveIsMonotonicAndReentryFinishesImmediately() {
        val registry = LibraryTitleZoomRegistry().apply {
            hostOriginInRoot = Offset.Zero
            hostViewportSize = Size(1080f, 2400f)
        }
        val key = LibraryTitleZoomKey.Category(LibrarySubPage.ALL_ALBUMS)
        val sourceId = "library_cat_ALBUMS"
        val source = sampleSource(key = key, sourceId = sourceId, label = "专辑")
        val coordRoot = LibraryTitleZoomCoordinateRootRef().apply {
            coordinates = FakeLayoutCoordinates(Rect(0f, 0f, 1080f, 2400f))
        }

        registry.beginFlight(source, sampleTarget(key, "专辑"), isClosing = true) { 0.7f }
        registry.registerOrUpdateRow(
            payload = source.payload,
            rowCoordinates = FakeLayoutCoordinates(Rect(60f, 500f, 1020f, 620f)),
            coordinateRoot = coordRoot,
        )
        registry.updateLabelCoordinates(key, sourceId, FakeLayoutCoordinates(Rect(168f, 520f, 640f, 588f)), coordRoot)
        assertTrue(registry.isActiveSourceAttached)
        assertFalse(registry.isLiveTargetOffscreen(source))

        // User scrolls source row offscreen during closing flight
        registry.unregisterRow(key, sourceId)
        assertFalse(registry.isActiveSourceAttached)
        assertTrue(registry.isLiveTargetOffscreen(source))
        registry.triggerOffscreenDissolveIfNeeded()
        assertTrue(registry.isOffscreenDissolving)
        assertFalse(registry.shouldFinishCollapseImmediately)

        // User scrolls row back onto screen while dissolving: must NOT snap back into flight;
        // requests immediate finish instead.
        registry.registerOrUpdateRow(
            payload = source.payload,
            rowCoordinates = FakeLayoutCoordinates(Rect(60f, 500f, 1020f, 620f)),
            coordinateRoot = coordRoot,
        )
        assertTrue(registry.shouldFinishCollapseImmediately)
    }

    @Test
    fun downloadsRequiresPendingTapFromLibraryHome() {
        val registry = LibraryTitleZoomRegistry()
        val key = LibraryTitleZoomKey.Downloads
        val coordRoot = LibraryTitleZoomCoordinateRootRef().apply {
            coordinates = FakeLayoutCoordinates(Rect(0f, 0f, 1080f, 2400f))
        }
        registry.registerOrUpdateRow(
            payload = LibraryTitleZoomSourcePayload(
                key = key,
                parentRoute = BrowseRoute.TabRoot,
                sourceId = "library_cat_DOWNLOADS",
                label = "已下载与缓存",
                textStyle = sourceStyle,
                textColor = Color.Black,
                iconVisual = testIconVisual(),
            ),
            rowCoordinates = FakeLayoutCoordinates(Rect(60f, 360f, 1020f, 490f)),
            coordinateRoot = coordRoot,
        )
        registry.updateLabelCoordinates(key, "library_cat_DOWNLOADS", FakeLayoutCoordinates(Rect(168f, 390f, 640f, 458f)), coordRoot)

        // Without tap selection (e.g. opened from Settings or ListenNow banner), requirePendingTap returns null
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

        // After tapping the Library Home Downloads row, resolves cleanly
        registry.selectSourceForNextTransition(key, BrowseRoute.TabRoot, "library_cat_DOWNLOADS")
        val resolved = registry.resolveSourceInHost(
            key = key,
            expectedParentRoute = BrowseRoute.TabRoot,
            hostOriginInRoot = Offset.Zero,
            hostWidthPx = 1080f,
            hostHeightPx = 2400f,
            requirePendingTap = true,
        )
        assertNotNull(resolved)
        assertEquals("已下载与缓存", resolved!!.payload.label)
    }

    // -------------------------------------------------------------------------
    // 4. IosNavTransitionState & BrowseBackStackLogic integration
    // -------------------------------------------------------------------------

    @Test
    fun iosNavStateSupportsTitleZoomExpandCollapseReversalAndRapidSwitching() {
        val state = IosNavTransitionState(initialState = "tab_library", initialKey = "tab_library")
        val songsSource = sampleSource(
            key = LibraryTitleZoomKey.Category(LibrarySubPage.ALL_SONGS),
            sourceId = "library_cat_SONGS",
            label = "歌曲",
        )
        val songsTarget = sampleTarget(
            key = LibraryTitleZoomKey.Category(LibrarySubPage.ALL_SONGS),
            label = "歌曲",
        )

        // Open Songs with title zoom
        assertTrue(
            state.onTargetChanged(
                nextState = "entry_1_songs",
                nextKey = "entry_1_songs",
                isRootSwitch = false,
                isForward = true,
                currentProgress = 1f,
                titleZoomSource = songsSource,
            ),
        )
        assertEquals(NavTransitionMode.LIBRARY_TITLE_EXPAND, state.mode)
        assertTrue(state.activeLayerZIndex() > state.outgoingLayerZIndex())
        assertTrue(shouldDeferFirstFrameForPush(state.mode, state.pendingStartProgress))
        assertEquals(songsSource, state.activeTitleZoomSource)

        val expandVersion = state.transitionVersion

        // Mid-flight back at progress = 0.35f -> exact reversal preserving source geometry!
        assertTrue(
            state.onTargetChanged(
                nextState = "tab_library",
                nextKey = "tab_library",
                isRootSwitch = false,
                isForward = false,
                currentProgress = 0.35f,
                titleZoomSource = null, // even if fresh resolve returned null mid-flight
                titleZoomTarget = songsTarget,
            ),
        )
        assertEquals(NavTransitionMode.LIBRARY_TITLE_COLLAPSE, state.mode)
        assertEquals(0.65f, state.pendingStartProgress, 1e-4f)
        assertFalse(shouldDeferFirstFrameForPush(state.mode, state.pendingStartProgress))
        assertTrue(state.outgoingLayerZIndex() > state.activeLayerZIndex())
        assertEquals(songsSource, state.activeTitleZoomSource)
        assertEquals(songsTarget, state.activeTitleZoomTarget)

        // Stale completion from cancelled expand MUST NOT clear active collapse
        state.onTransitionFinished(expandVersion)
        assertTrue(state.isTransitioning)

        // Rapidly open a DIFFERENT entry (Albums) before Songs finishes collapsing!
        val albumsSource = sampleSource(
            key = LibraryTitleZoomKey.Category(LibrarySubPage.ALL_ALBUMS),
            sourceId = "library_cat_ALBUMS",
            label = "专辑",
        )
        assertTrue(
            state.onTargetChanged(
                nextState = "entry_2_albums",
                nextKey = "entry_2_albums",
                isRootSwitch = false,
                isForward = true,
                currentProgress = 0.7f,
                titleZoomSource = albumsSource,
            ),
        )
        assertEquals(NavTransitionMode.LIBRARY_TITLE_EXPAND, state.mode)
        assertEquals(0f, state.pendingStartProgress, 1e-4f)
        assertEquals(albumsSource, state.activeTitleZoomSource)
        assertNull(state.activeTitleZoomTarget)

        state.onTransitionFinished(state.transitionVersion)
        assertFalse(state.isTransitioning)
        assertNull(state.activeTitleZoomSource)
        assertNull(state.activeTitleZoomTarget)

        // Offscreen / missing source falls back cleanly to standard POP
        assertTrue(
            state.onTargetChanged(
                nextState = "tab_library",
                nextKey = "tab_library",
                isRootSwitch = false,
                isForward = false,
                currentProgress = 1f,
                titleZoomSource = null,
            ),
        )
        assertEquals(NavTransitionMode.POP, state.mode)
    }

    @Test
    fun browseBackStackUnwindsLocalFoldersByRootAndPathIgnoringDisplayTitle() {
        val backStack = mutableListOf(
            NavStackEntry(1L, BrowseRoute.TabRoot),
            NavStackEntry(2L, BrowseRoute.LibrarySub(LibrarySubPage.MUSIC_FOLDERS)),
        )
        val p1 = BrowseBackStackLogic.push(
            backStack,
            BrowseRoute.LibrarySub(LibrarySubPage.LOCAL_FOLDER("r1", "", "Hi-Res")),
            nextEntryId = 3L,
        )
        assertTrue(p1.changed && p1.isForward)
        val p2 = BrowseBackStackLogic.push(
            backStack,
            BrowseRoute.LibrarySub(LibrarySubPage.LOCAL_FOLDER("r1", "Jazz", "Jazz")),
            nextEntryId = p1.nextEntryId,
        )
        assertTrue(p2.changed && p2.isForward)
        assertEquals(4, backStack.size)

        // Tapping Hi-Res breadcrumb with slightly different displayTitle unwinds cleanly
        val unwind = BrowseBackStackLogic.push(
            backStack,
            BrowseRoute.LibrarySub(LibrarySubPage.LOCAL_FOLDER("r1", "", "Hi-Res Folder")),
            nextEntryId = p2.nextEntryId,
        )
        assertTrue(unwind.changed)
        assertFalse(unwind.isForward)
        assertEquals(3, backStack.size)
        assertEquals(
            BrowseRoute.LibrarySub(LibrarySubPage.LOCAL_FOLDER("r1", "", "Hi-Res")),
            backStack.last().route,
        )
    }
}
