package com.amplayer.navidrome.automation.ui

import androidx.compose.ui.geometry.Rect
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ServerId
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUiAutomationAlbumZoomOpenerTest {

    @After
    fun tearDown() {
        AppUiAutomationAlbumZoomOpener.clearForTesting()
    }

    private fun album(id: String, title: String = "Album $id"): Album = Album(
        id = id,
        serverId = ServerId("local:device"),
        title = title,
        displayArtist = "Artist",
    )

    private fun albumTarget(
        token: Long,
        targetId: String,
        albumId: String,
        title: String,
        top: Float = 120f,
        height: Float = 220f,
        onClick: (() -> Unit)? = {},
    ): RegisteredUiTarget = RegisteredUiTarget(
        token = token,
        targetId = targetId,
        role = "album_card",
        label = title,
        dataId = albumId,
        entryId = "local:device:$albumId",
        occurrence = 1,
        enabled = true,
        checked = null,
        selected = null,
        interactive = true,
        onClick = onClick,
        onLongClick = null,
        onSetSlider = null,
        onInputText = null,
        initialBoundsPx = Rect(16f, top, 240f, top + height),
    )

    @Test
    fun `clicks visible library album card without scrolling`() = runTest {
        val registry = UiAutomationRegistry()
        var zoomClicks = 0
        var scrollCalls = 0
        registry.registerTarget(
            albumTarget(
                token = 1L,
                targetId = "library.albums.item",
                albumId = "alb-42",
                title = "Midnight Echoes",
                onClick = { zoomClicks += 1 },
            ),
        )

        val opened = AppUiAutomationAlbumZoomOpener.tryOpenAlbumViaZoomCard(
            registry = registry,
            currentPage = "library.albums",
            viewportHeightPx = 1080f,
            params = mapOf("title" to "Midnight Echoes"),
            resolvedAlbumId = "alb-42",
            scrollToLibraryAlbumItem = { scrollCalls += 1 },
        )

        assertTrue(opened)
        assertEquals(1, zoomClicks)
        assertEquals(0, scrollCalls)
    }

    @Test
    fun `scrolls and re-queries when library album card is initially unmounted`() = runTest {
        val registry = UiAutomationRegistry()
        var zoomClicks = 0
        var scrollCalls = 0

        val opened = AppUiAutomationAlbumZoomOpener.tryOpenAlbumViaZoomCard(
            registry = registry,
            currentPage = "library.albums",
            viewportHeightPx = 1080f,
            params = mapOf("index" to "12"),
            resolvedAlbumId = "alb-99",
            scrollToLibraryAlbumItem = { lookupParams ->
                scrollCalls += 1
                assertEquals("alb-99", lookupParams["albumId"])
                registry.registerTarget(
                    albumTarget(
                        token = 2L,
                        targetId = "library.albums.item",
                        albumId = "alb-99",
                        title = "Deep Cuts",
                        onClick = { zoomClicks += 1 },
                    ),
                )
            },
        )

        assertTrue(opened)
        assertEquals(1, scrollCalls)
        assertEquals(1, zoomClicks)
    }

    @Test
    fun `clicks matching home section item or hero card when on home`() = runTest {
        val registry = UiAutomationRegistry()
        var heroClicks = 0
        registry.registerTarget(
            albumTarget(
                token = 3L,
                targetId = "home.hero.card",
                albumId = "alb-hero",
                title = "Hero Pick",
                onClick = { heroClicks += 1 },
            ),
        )

        val heroOpened = AppUiAutomationAlbumZoomOpener.tryOpenAlbumViaZoomCard(
            registry = registry,
            currentPage = "home",
            viewportHeightPx = 1080f,
            params = mapOf("index" to "4"),
            resolvedAlbumId = "alb-hero",
        )
        assertTrue(heroOpened)
        assertEquals(1, heroClicks)

        var shelfClicks = 0
        registry.registerTarget(
            albumTarget(
                token = 4L,
                targetId = "home.section.item",
                albumId = "alb-shelf",
                title = "Shelf Album",
                onClick = { shelfClicks += 1 },
            ),
        )
        val shelfOpened = AppUiAutomationAlbumZoomOpener.tryOpenAlbumViaZoomCard(
            registry = registry,
            currentPage = "home",
            viewportHeightPx = 1080f,
            params = emptyMap(),
            resolvedAlbumId = "alb-shelf",
        )
        assertTrue(shelfOpened)
        assertEquals(1, shelfClicks)
    }

    @Test
    fun `returns false for fallback when noZoom is true or card is missing`() = runTest {
        val registry = UiAutomationRegistry()
        var clicks = 0
        registry.registerTarget(
            albumTarget(
                token = 5L,
                targetId = "library.albums.item",
                albumId = "alb-1",
                title = "Visible Album",
                onClick = { clicks += 1 },
            ),
        )

        val skippedByNoZoom = AppUiAutomationAlbumZoomOpener.tryOpenAlbumViaZoomCard(
            registry = registry,
            currentPage = "library.albums",
            viewportHeightPx = 1080f,
            params = mapOf("noZoom" to "true"),
            resolvedAlbumId = "alb-1",
        )
        assertFalse(skippedByNoZoom)
        assertEquals(0, clicks)

        val missingCard = AppUiAutomationAlbumZoomOpener.tryOpenAlbumViaZoomCard(
            registry = registry,
            currentPage = "library.albums",
            viewportHeightPx = 1080f,
            params = emptyMap(),
            resolvedAlbumId = "alb-missing",
        )
        assertFalse(missingCard)
        assertEquals(0, clicks)

        val unrelatedPage = AppUiAutomationAlbumZoomOpener.tryOpenAlbumViaZoomCard(
            registry = registry,
            currentPage = "search",
            viewportHeightPx = 1080f,
            params = emptyMap(),
            resolvedAlbumId = "alb-1",
        )
        assertFalse(unrelatedPage)
        assertEquals(0, clicks)
    }

    @Test
    fun `resolves ordered grid index for Room Paging3 with placeholders and Plugin savedAlbums accounting for header slots`() {
        val pagedSnapshot: List<Album?> = listOf(null, album("a-1"), null, album("a-3"))
        // Non-local Room/Subsonic: 1 header slot (subpage_large_title) -> a-3 at 1 + 3 = 4.
        assertEquals(
            4,
            AppUiAutomationAlbumZoomOpener.resolveLibraryAlbumGridItemIndex(
                albumId = "a-3",
                usePluginSavedAlbums = false,
                pluginSavedAlbums = emptyList(),
                pagedAlbumSnapshot = pagedSnapshot,
                isLocalServer = false,
                isLocalTechFilterActive = false,
            ),
        )
        // Local folder server: 2 header slots (subpage_large_title + local_tech_filter_bar) -> a-3 at 2 + 3 = 5.
        assertEquals(
            5,
            AppUiAutomationAlbumZoomOpener.resolveLibraryAlbumGridItemIndex(
                albumId = "a-3",
                usePluginSavedAlbums = false,
                pluginSavedAlbums = emptyList(),
                pagedAlbumSnapshot = pagedSnapshot,
                isLocalServer = true,
                isLocalTechFilterActive = false,
            ),
        )
        // Local tech filter switches grid to song rows -> album index must be null.
        assertNull(
            AppUiAutomationAlbumZoomOpener.resolveLibraryAlbumGridItemIndex(
                albumId = "a-3",
                usePluginSavedAlbums = false,
                pluginSavedAlbums = emptyList(),
                pagedAlbumSnapshot = pagedSnapshot,
                isLocalServer = true,
                isLocalTechFilterActive = true,
            ),
        )
        // Plugin savedAlbums: 1 header slot -> second saved album at 1 + 1 = 2.
        assertEquals(
            2,
            AppUiAutomationAlbumZoomOpener.resolveLibraryAlbumGridItemIndex(
                albumId = "p-2",
                usePluginSavedAlbums = true,
                pluginSavedAlbums = listOf(album("p-1"), album("p-2")),
                pagedAlbumSnapshot = null,
                isLocalServer = false,
                isLocalTechFilterActive = false,
            ),
        )
    }

    @Test
    fun `off-viewport album uses direct grid index scrollToItem and awaits frames until mounted inside safe viewport`() = runTest {
        val registry = UiAutomationRegistry()
        var directScrollIndex: Int? = null
        var directScrollOffset: Int? = null
        var progressiveScanCalls = 0
        var waitedFrames = 0
        var zoomClicks = 0

        val opened = AppUiAutomationAlbumZoomOpener.tryOpenAlbumViaZoomCard(
            registry = registry,
            currentPage = "library.albums",
            viewportHeightPx = 2400f,
            topInsetPx = 180f,
            bottomInsetPx = 260f,
            params = mapOf("title" to "Imaginal Disk"),
            resolvedAlbumId = "alb-offscreen",
            resolveGridIndex = { id -> if (id == "alb-offscreen") 27 else null },
            scrollToGridIndex = { idx, offset ->
                directScrollIndex = idx
                directScrollOffset = offset
                true
            },
            scrollToLibraryAlbumItem = { progressiveScanCalls += 1 },
            awaitFrame = {
                waitedFrames += 1
                // Mount the card inside safe viewport [180, 2140] on the 4th frame.
                if (waitedFrames == 4) {
                    registry.registerTarget(
                        albumTarget(
                            token = 10L,
                            targetId = "library.albums.item",
                            albumId = "alb-offscreen",
                            title = "Imaginal Disk",
                            top = 600f,
                            height = 420f,
                            onClick = { zoomClicks += 1 },
                        ),
                    )
                }
            },
        )

        assertTrue(opened)
        assertEquals(27, directScrollIndex)
        assertTrue((directScrollOffset ?: 0) < 0)
        assertEquals(0, progressiveScanCalls)
        assertEquals(4, waitedFrames)
        assertEquals(1, zoomClicks)
    }

    @Test
    fun `falls back to paging-aware scan when index is initially unloaded then resolves after Paging3 append`() = runTest {
        val registry = UiAutomationRegistry()
        var pagingLoading = true
        var resolvedAfterLoad: Int? = null
        var frameTicks = 0
        var jumpedIndex: Int? = null
        var zoomClicks = 0

        val opened = AppUiAutomationAlbumZoomOpener.tryOpenAlbumViaZoomCard(
            registry = registry,
            currentPage = "library.albums",
            viewportHeightPx = 2200f,
            topInsetPx = 120f,
            bottomInsetPx = 200f,
            params = emptyMap(),
            resolvedAlbumId = "alb-page2",
            resolveGridIndex = { id -> if (id == "alb-page2") resolvedAfterLoad else null },
            isPagingLoadingMore = { pagingLoading },
            scrollToGridIndex = { idx, _ ->
                jumpedIndex = idx
                registry.registerTarget(
                    albumTarget(
                        token = 11L,
                        targetId = "library.albums.item",
                        albumId = "alb-page2",
                        title = "Page 2 Album",
                        top = 500f,
                        height = 360f,
                        onClick = { zoomClicks += 1 },
                    ),
                )
                true
            },
            awaitFrame = {
                frameTicks += 1
                if (frameTicks >= AppUiAutomationAlbumZoomOpener.MAX_MOUNT_WAIT_FRAMES + 2) {
                    resolvedAfterLoad = 48
                    pagingLoading = false
                }
            },
        )

        assertTrue(opened)
        assertEquals(48, jumpedIndex)
        assertEquals(1, zoomClicks)
    }

    @Test
    fun `nudges partially inset-clipped card into safe viewport before clicking and records albumZoomUsed`() = runTest {
        val registry = UiAutomationRegistry()
        var nudgeCalls = 0
        var zoomClicks = 0
        val token = 12L
        registry.registerTarget(
            albumTarget(
                token = token,
                targetId = "library.albums.item",
                albumId = "alb-clipped",
                title = "Clipped Under Dock",
                top = 1850f,
                height = 300f, // bottom = 2150 > safeBottom = 1900
                onClick = { zoomClicks += 1 },
            ),
        )

        val opened = AppUiAutomationAlbumZoomOpener.tryOpenAlbumViaZoomCard(
            registry = registry,
            currentPage = "library.albums",
            viewportHeightPx = 2100f,
            topInsetPx = 150f,
            bottomInsetPx = 200f,
            params = emptyMap(),
            resolvedAlbumId = "alb-clipped",
            resolveGridIndex = { 14 },
            scrollToGridIndex = { _, _ -> true },
            nudgeScrollByPx = { delta ->
                nudgeCalls += 1
                assertTrue(delta > 0f)
                registry.registerTarget(
                    albumTarget(
                        token = token,
                        targetId = "library.albums.item",
                        albumId = "alb-clipped",
                        title = "Clipped Under Dock",
                        top = 850f,
                        height = 300f,
                        onClick = { zoomClicks += 1 },
                    ),
                )
                true
            },
        )

        assertTrue(opened)
        assertEquals(1, nudgeCalls)
        assertEquals(1, zoomClicks)

        AppUiAutomationAlbumZoomOpener.recordLastAlbumZoomUsed("alb-clipped", true)
        assertEquals(true, AppUiAutomationAlbumZoomOpener.lastAlbumZoomUsedFor("alb-clipped"))
        assertNull(AppUiAutomationAlbumZoomOpener.lastAlbumZoomUsedFor("other-album"))
    }
}
