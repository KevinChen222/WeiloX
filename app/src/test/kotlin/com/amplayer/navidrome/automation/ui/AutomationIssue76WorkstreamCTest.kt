package com.amplayer.navidrome.automation.ui

import androidx.compose.ui.geometry.Rect
import com.amplayer.navidrome.core.automation.navigation.UiNavActions
import com.amplayer.navidrome.core.automation.registry.TargetRegistry
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.playback.PlaybackController
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.amplayer.navidrome.ui.library.LibraryAutomationContributor
import com.amplayer.navidrome.ui.library.TARGET_LIBRARY_ALBUMS_ITEM
import com.amplayer.navidrome.ui.library.buildLibraryAlbumAutomationEntryId
import com.amplayer.navidrome.ui.navigation.AppShellModalOverlay
import com.amplayer.navidrome.ui.player.NowPlayingSubView
import java.lang.reflect.Proxy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutomationIssue76WorkstreamCTest {

    private fun fakePlaybackController(): PlaybackController {
        val state = MutableStateFlow(PlaybackUiState())
        return Proxy.newProxyInstance(
            PlaybackController::class.java.classLoader,
            arrayOf(PlaybackController::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "getPlaybackState" -> state
                "getPodcastResumeCheckpoints" -> emptyFlow<Any>()
                else -> null
            }
        } as PlaybackController
    }

    private fun target(
        token: Long,
        id: String,
        label: String? = null,
        dataId: String? = null,
        entryId: String? = null,
        occurrence: Int? = 1,
        enabled: Boolean = true,
        onClick: (() -> Unit)? = {},
        onLongClick: (() -> Unit)? = null,
    ): RegisteredUiTarget = RegisteredUiTarget(
        token = token,
        targetId = id,
        role = "album_card",
        label = label,
        dataId = dataId,
        entryId = entryId,
        occurrence = occurrence,
        enabled = enabled,
        checked = null,
        selected = null,
        interactive = true,
        onClick = onClick,
        onLongClick = onLongClick,
        onSetSlider = null,
        onInputText = null,
        initialBoundsPx = Rect(12f, 120f, 220f, 340f),
    )

    @Test
    fun `library albums item registers in contributor and supports click long_click and library album detail redirect`() = runTest {
        val contributor = LibraryAutomationContributor()
        val descriptor = contributor.targets().firstOrNull { it.id == TARGET_LIBRARY_ALBUMS_ITEM }
        assertNotNull(descriptor)
        assertEquals("album_card", descriptor!!.type)
        assertEquals(listOf("library.albums"), descriptor.supportedVia)
        assertTrue(listOf(UiNavActions.CLICK, UiNavActions.LONG_CLICK, "read", "locate").all { it in descriptor.supportedActions })

        val album = Album(
            id = "alb-42",
            serverId = ServerId("plugin:navidrome@home"),
            title = "Midnight Echoes",
            displayArtist = "Luna",
        )
        assertEquals("plugin:navidrome@home:alb-42", buildLibraryAlbumAutomationEntryId(album))

        val registry = UiAutomationRegistry()
        val playback = fakePlaybackController()
        val targetRegistry = TargetRegistry.createForTesting(setOf(contributor))
        val stepExecutor = AppUiAutomationStepExecutor(registry, playback, uiDispatcher = Dispatchers.Unconfined)
        val scrollExecutor = AppUiAutomationScrollExecutor(registry, playback)
        val executor = AppUiAutomationActionExecutor(registry, targetRegistry, playback, stepExecutor, scrollExecutor, Dispatchers.Unconfined)

        var clickedCount = 0
        var longClickedCount = 0
        registry.registerTarget(
            target(
                token = 101L,
                id = TARGET_LIBRARY_ALBUMS_ITEM,
                label = album.title,
                dataId = album.id,
                entryId = buildLibraryAlbumAutomationEntryId(album),
                onClick = { clickedCount += 1 },
                onLongClick = { longClickedCount += 1 },
            ),
        )

        val redirectedClick = executor.executeAction(
            targetId = "library.album.detail",
            action = UiNavActions.CLICK,
            params = mapOf("title" to "Midnight Echoes"),
        )
        assertTrue(redirectedClick.ok)
        assertEquals(1, clickedCount)

        val longClick = executor.executeAction(
            targetId = TARGET_LIBRARY_ALBUMS_ITEM,
            action = UiNavActions.LONG_CLICK,
            params = mapOf("albumId" to "alb-42"),
        )
        assertTrue(longClick.ok)
        assertEquals(1, longClickedCount)
    }

    @Test
    fun `occlusion accurately flags targets under album or podcast zoom overlay`() {
        val registry = UiAutomationRegistry()

        for (allowed in listOf(
            "library.album.detail",
            "library.album.detail.play",
            "library.album.detail.track",
            "album.detail",
            "tab.home",
            "tab.library",
            "mini_player.root",
            "mini_player.play_pause",
            "navigation.back",
        )) {
            assertFalse(
                "Expected '$allowed' unoccluded above library.album.detail zoom overlay",
                isTargetOccludedByShellState(
                    targetId = allowed,
                    modalOverlay = AppShellModalOverlay.NONE,
                    playerExpanded = false,
                    activeMenuVisible = false,
                    registry = registry,
                    activeAlbumZoomPage = "library.album.detail",
                ),
            )
        }

        for (occluded in listOf(
            "home.hero.card",
            "home.section.item",
            "search.input",
            "library.albums.item",
            "library.row.albums",
            "plugin.library.section.item",
        )) {
            assertTrue(
                "Expected '$occluded' occluded under library.album.detail zoom overlay",
                isTargetOccludedByShellState(
                    targetId = occluded,
                    modalOverlay = AppShellModalOverlay.NONE,
                    playerExpanded = false,
                    activeMenuVisible = false,
                    registry = registry,
                    activeAlbumZoomPage = "library.album.detail",
                ),
            )
        }

        assertFalse(
            isTargetOccludedByShellState(
                targetId = "library.podcast.detail.play",
                modalOverlay = AppShellModalOverlay.NONE,
                playerExpanded = false,
                activeMenuVisible = false,
                registry = registry,
                activeAlbumZoomPage = "library.podcast.detail",
            ),
        )
        assertTrue(
            isTargetOccludedByShellState(
                targetId = "home.hero.card",
                modalOverlay = AppShellModalOverlay.NONE,
                playerExpanded = false,
                activeMenuVisible = false,
                registry = registry,
                activeAlbumZoomPage = "library.podcast.detail",
            ),
        )
    }

    @Test
    fun `portrait player occlusion follows Decision 1 physical truth for subviews and lyrics focus mode`() {
        val registry = UiAutomationRegistry()

        // Portrait Queue: player.controls & player.more are occluded, while persistent bottom playback console stays interactive
        assertTrue(
            isTargetOccludedByShellState(
                targetId = "player.controls",
                modalOverlay = AppShellModalOverlay.NONE,
                playerExpanded = true,
                activeMenuVisible = false,
                registry = registry,
                nowPlayingSubView = NowPlayingSubView.QUEUE,
                isWideLayout = false,
                lyricsControlsShown = true,
            ),
        )
        assertTrue(
            isTargetOccludedByShellState(
                targetId = "player.more",
                modalOverlay = AppShellModalOverlay.NONE,
                playerExpanded = true,
                activeMenuVisible = false,
                registry = registry,
                nowPlayingSubView = NowPlayingSubView.QUEUE,
                isWideLayout = false,
                lyricsControlsShown = true,
            ),
        )
        for (visibleInQueue in listOf("player.seek_bar", "player.play_pause", "player.previous", "player.next", "player.lyrics_button", "player.queue_button", "player.toolbox", "player.subview.header.current", "player.subview.header.more")) {
            assertFalse(
                "Expected '$visibleInQueue' unoccluded in portrait Queue",
                isTargetOccludedByShellState(
                    targetId = visibleInQueue,
                    modalOverlay = AppShellModalOverlay.NONE,
                    playerExpanded = true,
                    activeMenuVisible = false,
                    registry = registry,
                    nowPlayingSubView = NowPlayingSubView.QUEUE,
                    isWideLayout = false,
                    lyricsControlsShown = true,
                ),
            )
        }

        // Portrait Lyrics focus mode (!lyricsControlsShown): bottom console & dock targets become occluded
        for (autoHiding in PLAYER_AUTO_HIDING_CONTROLS) {
            assertTrue(
                "Expected '$autoHiding' occluded in portrait lyrics focus mode",
                isTargetOccludedByShellState(
                    targetId = autoHiding,
                    modalOverlay = AppShellModalOverlay.NONE,
                    playerExpanded = true,
                    activeMenuVisible = false,
                    registry = registry,
                    nowPlayingSubView = NowPlayingSubView.LYRICS,
                    isWideLayout = false,
                    lyricsControlsShown = false,
                ),
            )
            assertFalse(
                "Expected '$autoHiding' unoccluded in portrait non-immersive lyrics",
                isTargetOccludedByShellState(
                    targetId = autoHiding,
                    modalOverlay = AppShellModalOverlay.NONE,
                    playerExpanded = true,
                    activeMenuVisible = false,
                    registry = registry,
                    nowPlayingSubView = NowPlayingSubView.LYRICS,
                    isWideLayout = false,
                    lyricsControlsShown = true,
                ),
            )
        }
        assertFalse(
            isTargetOccludedByShellState(
                targetId = "player.lyrics.canvas",
                modalOverlay = AppShellModalOverlay.NONE,
                playerExpanded = true,
                activeMenuVisible = false,
                registry = registry,
                nowPlayingSubView = NowPlayingSubView.LYRICS,
                isWideLayout = false,
                lyricsControlsShown = false,
            ),
        )

        // Wide layout keeps player.controls unoccluded alongside right panel
        assertFalse(
            isTargetOccludedByShellState(
                targetId = "player.controls",
                modalOverlay = AppShellModalOverlay.NONE,
                playerExpanded = true,
                activeMenuVisible = false,
                registry = registry,
                nowPlayingSubView = NowPlayingSubView.LYRICS,
                isWideLayout = true,
                lyricsControlsShown = false,
            ),
        )
    }

    @Test
    fun `action executor resolves legacy compact header aliases to canonical player subview header targets`() = runTest {
        val registry = UiAutomationRegistry()
        val playback = fakePlaybackController()
        val targetRegistry = TargetRegistry.Empty
        val stepExecutor = AppUiAutomationStepExecutor(registry, playback, uiDispatcher = Dispatchers.Unconfined)
        val scrollExecutor = AppUiAutomationScrollExecutor(registry, playback)
        val executor = AppUiAutomationActionExecutor(registry, targetRegistry, playback, stepExecutor, scrollExecutor, Dispatchers.Unconfined)

        var headerCurrentClicked = false
        var headerMoreClicked = false
        registry.registerTarget(
            target(token = 1L, id = "player.subview.header.current", label = "Track 1", onClick = { headerCurrentClicked = true }),
        )
        registry.registerTarget(
            target(token = 2L, id = "player.subview.header.more", label = "More", onClick = { headerMoreClicked = true }),
        )

        assertTrue(executor.executeAction("player.queue.current", UiNavActions.CLICK, emptyMap()).ok)
        assertTrue(headerCurrentClicked)

        assertTrue(executor.executeAction("player.lyrics.more", UiNavActions.CLICK, emptyMap()).ok)
        assertTrue(headerMoreClicked)
    }

    @Test
    fun `registry effectiveReduceMotion slot resets cleanly on clearForTesting`() {
        val registry = UiAutomationRegistry()
        assertNull(registry.effectiveReduceMotion)
        registry.effectiveReduceMotion = true
        assertEquals(true, registry.effectiveReduceMotion)
        registry.clearForTesting()
        assertNull(registry.effectiveReduceMotion)
    }

    @Test
    fun `buildAlbumChildItems exposes read-only hasCachedAnimatedArtwork hint via AnimatedArtworkWarmCache without disk cache side effects`() {
        val tempDir = java.nio.file.Files.createTempDirectory("issue76-warm-hint").toFile()
        try {
            var diskCacheProbes = 0
            val warmCache = com.amplayer.navidrome.ui.artwork.AnimatedArtworkWarmCache(
                cacheRootDir = tempDir,
                isVideoDiskCached = {
                    diskCacheProbes += 1
                    true
                },
                persistAsync = false,
            )
            val prefs = com.amplayer.navidrome.data.AnimatedArtworkPrefsSnapshot(enabled = true)
            val cachedAlbum = Album(
                id = "alb-cached",
                serverId = ServerId("plugin:navidrome@home"),
                title = "Cached Motion",
                displayArtist = "Artist A",
            )
            val staticAlbum = Album(
                id = "alb-static",
                serverId = ServerId("plugin:navidrome@home"),
                title = "Static Cover",
                displayArtist = "Artist B",
            )
            warmCache.recordWarmArtwork(
                album = cachedAlbum,
                songs = emptyList(),
                prefs = prefs,
                spec = com.amplayer.navidrome.core.source.PluginAnimatedArtworkSpec(
                    tallVideoUrl = "https://cdn.example.com/motion.mp4",
                ),
                capturedBitmap = null,
            )

            val children = AppUiAutomationChildrenProvider.buildAlbumChildItems(
                albums = listOf(cachedAlbum, staticAlbum),
                animatedArtworkCacheHintProvider = { album -> warmCache.peekHasCachedReadOnly(album, prefs) },
            )

            assertEquals(2, children.size)
            assertEquals("true", children[0].params["hasCachedAnimatedArtwork"])
            assertEquals("false", children[1].params["hasCachedAnimatedArtwork"])
            assertEquals("Read-only hint must never touch SimpleCache", 0, diskCacheProbes)
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
