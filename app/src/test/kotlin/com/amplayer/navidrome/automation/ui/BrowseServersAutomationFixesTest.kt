package com.amplayer.navidrome.automation.ui

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.ui.geometry.Rect
import com.amplayer.navidrome.core.automation.navigation.UiNavActions
import com.amplayer.navidrome.core.automation.registry.TargetRegistry
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerKind
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.PlaybackController
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.amplayer.navidrome.ui.navigation.AlbumZoomAnchor
import com.amplayer.navidrome.ui.navigation.AlbumZoomController
import com.amplayer.navidrome.ui.server.ServersAndOnboardingAutomationContributor
import java.lang.reflect.Proxy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowseServersAutomationFixesTest {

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

    private fun testSong(id: String, title: String, discNumber: Int = 1): Song = Song(
        id = id,
        serverId = ServerId("local:device"),
        title = title,
        albumId = "alb-1",
        albumTitle = "Album",
        displayArtist = "Artist",
        discNumber = discNumber,
    )

    private fun target(
        token: Long,
        id: String,
        label: String? = null,
        dataId: String? = null,
        entryId: String? = null,
        occurrence: Int? = null,
        top: Float = 100f,
        onClick: (() -> Unit)? = {},
    ): RegisteredUiTarget = RegisteredUiTarget(
        token = token,
        targetId = id,
        role = "button",
        label = label,
        dataId = dataId,
        entryId = entryId,
        occurrence = occurrence,
        enabled = true,
        checked = null,
        selected = null,
        interactive = true,
        onClick = onClick,
        onLongClick = null,
        onSetSlider = null,
        onInputText = null,
        initialBoundsPx = Rect(10f, top, 300f, top + 60f),
    )

    @Test
    fun `album detail inspection reports sticky metrics and scroll telemetry properties`() {
        val unpinnedListState = LazyListState(firstVisibleItemIndex = 0, firstVisibleItemScrollOffset = 40)
        val unpinnedContainer = RegisteredScrollContainer(
            containerId = "library.album.detail",
            listState = unpinnedListState,
            collapseStartDp = 240f,
            pinThresholdDp = 285f,
            collapseEndDp = 315f,
        )
        val unpinned = AppUiAutomationDetailAndServerSupport.buildAlbumDetailInspection(
            container = unpinnedContainer,
            density = 2f,
            settled = true,
            entityId = "alb-1",
        )
        assertTrue(unpinned.found)
        assertEquals("0", unpinned.properties["albumDetailFirstVisibleIndex"])
        assertEquals("false", unpinned.properties["albumDetailTopBarPinned"])
        assertEquals("false", unpinned.properties["stickyPinned"])
        assertEquals(false, unpinned.stickyMetrics?.isPinned)

        val pinnedListState = LazyListState(firstVisibleItemIndex = 2, firstVisibleItemScrollOffset = 0)
        val pinnedContainer = unpinnedContainer.copy(listState = pinnedListState)
        val pinned = AppUiAutomationDetailAndServerSupport.buildAlbumDetailInspection(
            container = pinnedContainer,
            density = 2f,
            settled = true,
            entityId = "alb-1",
        )
        assertEquals("2", pinned.properties["albumDetailFirstVisibleIndex"])
        assertEquals("true", pinned.properties["albumDetailTopBarPinned"])
        assertEquals("true", pinned.properties["stickyPinned"])
        assertEquals(true, pinned.stickyMetrics?.isPinned)
    }

    @Test
    fun `filterTargetsWithParams resolves album tracks by songId title index and serverId`() {
        val tracks = listOf(
            target(1L, "library.album.detail.track", label = "Intro", dataId = "s1", entryId = "0_s1", occurrence = 1, top = 100f),
            target(2L, "library.album.detail.track", label = "Midnight Rain", dataId = "s2", entryId = "1_s2", occurrence = 1, top = 170f),
            target(3L, "library.album.detail.track", label = "Outro", dataId = "s3", entryId = "2_s3", occurrence = 1, top = 240f),
        )

        assertEquals("1_s2", AppUiAutomationDetailAndServerSupport.filterTargetsWithParams(tracks, mapOf("songId" to "s2")).single().entryId)
        assertEquals("1_s2", AppUiAutomationDetailAndServerSupport.filterTargetsWithParams(tracks, mapOf("title" to "midnight")).single().entryId)
        assertEquals("2_s3", AppUiAutomationDetailAndServerSupport.filterTargetsWithParams(tracks, mapOf("index" to "2")).single().entryId)

        val switchButtons = listOf(
            target(10L, "servers.manage.switch_source", entryId = "local:device", dataId = "local:device", top = 100f),
            target(11L, "servers.manage.switch_source", entryId = "plugin:navidrome@home", dataId = "plugin:navidrome@home", top = 220f),
        )
        assertEquals(
            "plugin:navidrome@home",
            AppUiAutomationDetailAndServerSupport.filterTargetsWithParams(switchButtons, mapOf("serverId" to "plugin:navidrome@home")).single().entryId,
        )
    }

    @Test
    fun `computeAlbumTrackLazyItemIndex accounts for hero divider and multi-disc headers`() {
        val singleDisc = listOf(
            testSong("s1", "One", discNumber = 1),
            testSong("s2", "Two", discNumber = 1),
        )
        assertEquals(2, AppUiAutomationDetailAndServerSupport.computeAlbumTrackLazyItemIndex(true, singleDisc, 0))
        assertEquals(3, AppUiAutomationDetailAndServerSupport.computeAlbumTrackLazyItemIndex(true, singleDisc, 1))

        val multiDisc = listOf(
            testSong("s1", "D1T1", discNumber = 1),
            testSong("s2", "D1T2", discNumber = 1),
            testSong("s3", "D2T1", discNumber = 2),
        )
        assertEquals(2, AppUiAutomationDetailAndServerSupport.computeAlbumTrackLazyItemIndex(true, multiDisc, 0))
        assertEquals(3, AppUiAutomationDetailAndServerSupport.computeAlbumTrackLazyItemIndex(true, multiDisc, 1))
        assertEquals(5, AppUiAutomationDetailAndServerSupport.computeAlbumTrackLazyItemIndex(true, multiDisc, 2))
    }

    @Test
    fun `quick switcher items and album or playlist detail controls execute click via action executor`() = runTest {
        val registry = UiAutomationRegistry()
        val playback = fakePlaybackController()
        val targetRegistry = TargetRegistry(setOf(ServersAndOnboardingAutomationContributor()))
        val stepExecutor = AppUiAutomationStepExecutor(registry, playback, uiDispatcher = Dispatchers.Unconfined)
        val scrollExecutor = AppUiAutomationScrollExecutor(registry, playback)
        val executor = AppUiAutomationActionExecutor(registry, targetRegistry, playback, stepExecutor, scrollExecutor, Dispatchers.Unconfined)

        assertNotNull(targetRegistry.findTarget("servers.quick_switcher.item"))
        val switchDescriptor = targetRegistry.findTarget("servers.manage.switch_source")
        assertNotNull(switchDescriptor)
        assertTrue(switchDescriptor!!.params.any { it.name == "serverId" })

        var switchedTo: String? = null
        var albumPlayed = false
        var playlistShuffled = false
        registry.registerTarget(
            target(
                token = 1L,
                id = "servers.quick_switcher.item",
                label = "Home Navidrome",
                dataId = "plugin:navidrome@home",
                entryId = "plugin:navidrome@home",
                onClick = { switchedTo = "plugin:navidrome@home" },
            ),
        )
        registry.registerTarget(
            target(token = 2L, id = "library.album.detail.play", label = "Play", onClick = { albumPlayed = true }),
        )
        registry.registerTarget(
            target(token = 3L, id = "library.playlist.detail.shuffle", label = "Shuffle", onClick = { playlistShuffled = true }),
        )

        val switchOutcome = executor.executeAction("servers.quick_switcher.item", UiNavActions.CLICK, mapOf("serverId" to "plugin:navidrome@home"))
        assertTrue(switchOutcome.ok)
        assertTrue(switchOutcome.actionExecuted)
        assertEquals("plugin:navidrome@home", switchedTo)

        val playOutcome = executor.executeAction("library.album.detail.play", UiNavActions.CLICK, emptyMap())
        assertTrue(playOutcome.ok)
        assertTrue(albumPlayed)

        val shuffleOutcome = executor.executeAction("library.playlist.detail.shuffle", UiNavActions.CLICK, emptyMap())
        assertTrue(shuffleOutcome.ok)
        assertTrue(playlistShuffled)
    }

    @Test
    fun `album zoom controller open transitions mark zoomed album as active navigation target`() = runTest {
        val controller = AlbumZoomController(scope = backgroundScope, awaitNextFrame = {})
        val album = Album(
            id = "alb-zoom-1",
            serverId = ServerId("local:device"),
            title = "Zoomed Album",
            displayArtist = "Artist",
            songCount = 8,
        )
        assertFalse(controller.isBlockingBackNavigation)

        controller.open(
            album = album,
            anchor = AlbumZoomAnchor(
                sourceKey = "listen_now_hero_alb-zoom-1",
                boundsInRoot = Rect(16f, 120f, 316f, 520f),
                cornerRadiusDp = 16f,
            ),
        )
        assertTrue(controller.isActive)
        assertTrue(controller.isBlockingBackNavigation)
        assertEquals("alb-zoom-1", controller.activeAlbum?.id)
    }

    @Test
    fun `resolveOwningScrollContainer resolves dot-list and dot-scroll containers for child targets`() {
        val listContainer = RegisteredScrollContainer(
            containerId = "servers.manage.list",
            listState = LazyListState(),
        )
        val resolved = resolveOwningScrollContainer(
            targetId = "servers.manage.switch_source",
            currentPage = "servers",
            containers = mapOf("servers.manage.list" to listContainer),
        )
        assertEquals(listContainer, resolved)
    }

    @Test
    fun `switch_source auto-scrolls recycled off-screen source via scrollToItem for serverId entryId title and index`() = runTest {
        val activePlugin = ServerConfig(
            id = ServerId("plugin:navidrome@home"),
            name = "Home Navidrome",
            primaryUrl = "plugin://navidrome@home",
            username = "user",
            kind = ServerKind.PLUGIN,
        )
        val localSource = ServerConfig(
            id = ServerId("local:device"),
            name = "Local Music",
            primaryUrl = "local://device",
            username = "local",
            kind = ServerKind.LOCAL_FOLDER,
        )
        val secondPlugin = ServerConfig(
            id = ServerId("plugin:jellyfin@studio"),
            name = "Studio Jellyfin",
            primaryUrl = "plugin://jellyfin@studio",
            username = "user",
            kind = ServerKind.PLUGIN,
        )
        val backing = ServerSwitchBackingState(
            servers = listOf(activePlugin, localSource, secondPlugin),
            activeServer = activePlugin,
        )

        val cases = listOf(
            Triple(mapOf("serverId" to "local:device"), "local:device", 1),
            Triple(mapOf("entryId" to "local:device"), "local:device", 1),
            Triple(mapOf("title" to "Local Music"), "local:device", 1),
            Triple(mapOf("index" to "1"), "plugin:jellyfin@studio", 2),
        )

        for ((params, expectedServerId, expectedItemIndex) in cases) {
            val registry = UiAutomationRegistry()
            val playback = fakePlaybackController()
            val targetRegistry = TargetRegistry(setOf(ServersAndOnboardingAutomationContributor()))
            // Simulate LazyColumn scrolled down to the bottom plugin section so zero switch_source nodes are composed.
            val listState = LazyListState(firstVisibleItemIndex = 5, firstVisibleItemScrollOffset = 0)
            registry.registerScrollContainer(
                RegisteredScrollContainer(containerId = "servers.manage.list", listState = listState),
            )
            var switchedTo: String? = null
            var scrolledToIndex: Int? = null
            var nextToken = 100L
            val frameClock = object : MonotonicFrameClock {
                override suspend fun <R> withFrameNanos(onFrame: (frameTimeNanos: Long) -> R): R {
                    // Simulate LazyColumn recomposing visible inactive rows after scrollToItem brings them on screen.
                    if (scrolledToIndex != null &&
                        scrolledToIndex!! <= expectedItemIndex &&
                        registry.findTargetsById("servers.manage.switch_source").none { it.entryId == expectedServerId }
                    ) {
                        val server = backing.servers.first { it.id.value == expectedServerId }
                        registry.registerTarget(
                            target(
                                token = ++nextToken,
                                id = "servers.manage.switch_source",
                                label = server.name,
                                dataId = server.id.value,
                                entryId = server.id.value,
                                top = 160f,
                                onClick = { switchedTo = server.id.value },
                            ),
                        )
                    }
                    return onFrame(0L)
                }
            }
            val dispatcher = Dispatchers.Unconfined + frameClock
            val stepExecutor = AppUiAutomationStepExecutor(registry, playback, uiDispatcher = dispatcher)
            val scrollExecutor = AppUiAutomationScrollExecutor(registry, playback)
            val executor = AppUiAutomationActionExecutor(
                registry = registry,
                targetRegistry = targetRegistry,
                playbackController = playback,
                stepExecutor = stepExecutor,
                scrollExecutor = scrollExecutor,
                uiDispatcher = dispatcher,
                serverSwitchBackingProvider = { backing },
                serverSwitchScrollToItem = { _, idx -> scrolledToIndex = idx },
            )

            assertTrue("Expected zero visible switch_source targets before auto-scroll", registry.findTargetsById("servers.manage.switch_source").isEmpty())

            val outcome = executor.executeAction("servers.manage.switch_source", UiNavActions.CLICK, params)
            assertTrue("Expected switch_source to succeed for params=$params, got error=${outcome.errorCode}: ${outcome.message}", outcome.ok)
            assertTrue(outcome.actionExecuted)
            assertTrue(outcome.mutationCommitted)
            assertEquals(expectedServerId, outcome.entryId)
            assertEquals(expectedServerId, switchedTo)
            assertEquals(expectedItemIndex, scrolledToIndex)
        }
    }

    @Test
    fun `switch_source returns idempotent success when requested serverId is already active`() = runTest {
        val activePlugin = ServerConfig(
            id = ServerId("plugin:navidrome@home"),
            name = "Home Navidrome",
            primaryUrl = "plugin://navidrome@home",
            username = "user",
            kind = ServerKind.PLUGIN,
        )
        val localSource = ServerConfig(
            id = ServerId("local:device"),
            name = "Local Music",
            primaryUrl = "local://device",
            username = "local",
            kind = ServerKind.LOCAL_FOLDER,
        )
        val registry = UiAutomationRegistry()
        val playback = fakePlaybackController()
        val targetRegistry = TargetRegistry(setOf(ServersAndOnboardingAutomationContributor()))
        val stepExecutor = AppUiAutomationStepExecutor(registry, playback, uiDispatcher = Dispatchers.Unconfined)
        val scrollExecutor = AppUiAutomationScrollExecutor(registry, playback)
        val executor = AppUiAutomationActionExecutor(
            registry = registry,
            targetRegistry = targetRegistry,
            playbackController = playback,
            stepExecutor = stepExecutor,
            scrollExecutor = scrollExecutor,
            uiDispatcher = Dispatchers.Unconfined,
            serverSwitchBackingProvider = {
                ServerSwitchBackingState(servers = listOf(activePlugin, localSource), activeServer = activePlugin)
            },
        )

        val outcome = executor.executeAction(
            "servers.manage.switch_source",
            UiNavActions.CLICK,
            mapOf("serverId" to "plugin:navidrome@home"),
        )
        assertTrue(outcome.ok)
        assertFalse(outcome.actionExecuted)
        assertEquals(true, outcome.selected)
        assertEquals("plugin:navidrome@home", outcome.entryId)
    }
}
