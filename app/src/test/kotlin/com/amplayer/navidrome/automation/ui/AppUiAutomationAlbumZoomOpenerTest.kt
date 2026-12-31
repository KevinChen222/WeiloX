package com.amplayer.navidrome.automation.ui

import androidx.compose.ui.geometry.Rect
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUiAutomationAlbumZoomOpenerTest {

    private fun albumTarget(
        token: Long,
        targetId: String,
        albumId: String,
        title: String,
        top: Float = 120f,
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
        initialBoundsPx = Rect(16f, top, 240f, top + 220f),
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
}
