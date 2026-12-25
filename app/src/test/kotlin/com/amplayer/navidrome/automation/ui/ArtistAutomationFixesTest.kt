package com.amplayer.navidrome.automation.ui

import androidx.compose.ui.geometry.Rect
import com.amplayer.navidrome.automation.AppAutomationStateProvider
import com.amplayer.navidrome.core.automation.navigation.UiAlignMode
import com.amplayer.navidrome.core.automation.navigation.UiNavErrorCodes
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.automation.registry.TargetRegistry
import com.amplayer.navidrome.core.automation.spi.UiHostSnapshot
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.playback.PlaybackController
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.amplayer.navidrome.data.ArtistPageStyle
import com.amplayer.navidrome.ui.artist.shouldEnableArtistSectionSystemBack
import com.amplayer.navidrome.ui.library.LibraryAutomationContributor
import com.amplayer.navidrome.ui.settings.SettingsAutomationContributor
import java.lang.reflect.Proxy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ArtistAutomationFixesTest {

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

    @Test
    fun `resolveOwningScrollContainer resolves exact prefix ancestor and active page fallback`() {
        val personalization = RegisteredScrollContainer("settings.personalization")
        val artistDetail = RegisteredScrollContainer("library.artist.detail")
        val sectionAll = RegisteredScrollContainer("library.artist.detail.section_all")
        val containers = mapOf(
            personalization.containerId to personalization,
            artistDetail.containerId to artistDetail,
            sectionAll.containerId to sectionAll,
        )

        assertEquals(
            personalization,
            resolveOwningScrollContainer("settings.personalization.artist_page_style", "settings.personalization", containers),
        )
        assertEquals(
            personalization,
            resolveOwningScrollContainer("settings.gestures.predictive_back", "settings.personalization", containers),
        )
        assertEquals(
            artistDetail,
            resolveOwningScrollContainer("library.artist.detail.bio", "library.artist.detail", containers),
        )
        assertEquals(
            sectionAll,
            resolveOwningScrollContainer("library.artist.detail.section_all.back", "library.artist.detail", containers),
        )
        assertNull(resolveOwningScrollContainer("unknown.target", "unknown.page", containers))
    }

    @Test
    fun `progressiveScrollScanForTarget skips scroll when already visible and scrolls forward to off-screen targets`() = runTest {
        val viewport = 1000f
        val maxScroll = 3000f
        var scrollY = 0f
        val targetDocTop = 2100f
        val targetHeight = 200f

        fun visibleTargetBounds(): Rect? {
            val top = targetDocTop - scrollY
            val bottom = top + targetHeight
            return if (bottom > 0f && top < viewport) Rect(0f, top, 400f, bottom) else null
        }

        // Already visible fast path
        scrollY = 2000f
        val fastPath = progressiveScrollScanForTarget(
            findTargetBoundsPx = ::visibleTargetBounds,
            viewportHeightPx = viewport,
            topInsetPx = 0f,
            bottomInsetPx = 0f,
            imeInsetPx = 0f,
            density = 2f,
            align = null,
            offsetPx = 0f,
            canScrollForward = { scrollY < maxScroll },
            isAtTop = { scrollY <= 0f },
            scrollByPx = { delta ->
                val next = (scrollY + delta).coerceIn(0f, maxScroll)
                val consumed = next - scrollY
                scrollY = next
                consumed
            },
            scrollToTop = { scrollY = 0f },
            awaitFrame = {},
        )
        assertTrue(fastPath.found)
        assertFalse(fastPath.aligned)
        assertEquals(0, fastPath.stepsTaken)

        // Start from top -> scan forward until target appears, then align to center (desiredTop = 400f)
        scrollY = 0f
        val forwardScan = progressiveScrollScanForTarget(
            findTargetBoundsPx = ::visibleTargetBounds,
            viewportHeightPx = viewport,
            topInsetPx = 0f,
            bottomInsetPx = 0f,
            imeInsetPx = 0f,
            density = 2f,
            align = UiAlignMode.CENTER,
            offsetPx = 0f,
            canScrollForward = { scrollY < maxScroll },
            isAtTop = { scrollY <= 0f },
            scrollByPx = { delta ->
                val next = (scrollY + delta).coerceIn(0f, maxScroll)
                val consumed = next - scrollY
                scrollY = next
                consumed
            },
            scrollToTop = { scrollY = 0f },
            awaitFrame = {},
        )
        assertTrue(forwardScan.found)
        assertTrue(forwardScan.aligned)
        assertFalse(forwardScan.wrappedToTop)
        assertTrue(forwardScan.stepsTaken in 2..4)
        assertEquals(0f, forwardScan.actualAlignErrorDp ?: -1f, 0.01f)
        assertEquals(400f, visibleTargetBounds()?.top ?: -1f, 0.1f)
    }

    @Test
    fun `progressiveScrollScanForTarget wraps to top when started mid-list and caps missing targets`() = runTest {
        val viewport = 1000f
        val maxScroll = 3000f
        var scrollY = 2400f
        val topTargetDocTop = 100f
        val topTargetHeight = 200f

        fun topTargetBounds(): Rect? {
            val top = topTargetDocTop - scrollY
            val bottom = top + topTargetHeight
            return if (bottom > 0f && top < viewport) Rect(0f, top, 400f, bottom) else null
        }

        val wrapped = progressiveScrollScanForTarget(
            findTargetBoundsPx = ::topTargetBounds,
            viewportHeightPx = viewport,
            topInsetPx = 0f,
            bottomInsetPx = 0f,
            imeInsetPx = 0f,
            density = 2f,
            align = UiAlignMode.START,
            offsetPx = 0f,
            canScrollForward = { scrollY < maxScroll },
            isAtTop = { scrollY <= 0f },
            scrollByPx = { delta ->
                val next = (scrollY + delta).coerceIn(0f, maxScroll)
                val consumed = next - scrollY
                scrollY = next
                consumed
            },
            scrollToTop = { scrollY = 0f },
            awaitFrame = {},
        )
        assertTrue(wrapped.found)
        assertTrue(wrapped.wrappedToTop)
        assertEquals(0f, topTargetBounds()?.top ?: -1f, 0.1f)

        // Missing target respects maxSteps cap cleanly
        scrollY = 0f
        val missing = progressiveScrollScanForTarget(
            findTargetBoundsPx = { null },
            viewportHeightPx = viewport,
            topInsetPx = 0f,
            bottomInsetPx = 0f,
            imeInsetPx = 0f,
            density = 2f,
            align = null,
            offsetPx = 0f,
            canScrollForward = { true },
            isAtTop = { scrollY <= 0f },
            scrollByPx = { delta ->
                scrollY += delta
                delta
            },
            scrollToTop = { scrollY = 0f },
            awaitFrame = {},
            maxSteps = 5,
        )
        assertFalse(missing.found)
        assertEquals(5, missing.stepsTaken)
    }

    @Test
    fun `progressiveScrollScanForTarget propagates coroutine cancellation cleanly`() = runTest {
        var cancelled = false
        val job = launch {
            try {
                progressiveScrollScanForTarget(
                    findTargetBoundsPx = { null },
                    viewportHeightPx = 1000f,
                    topInsetPx = 0f,
                    bottomInsetPx = 0f,
                    imeInsetPx = 0f,
                    density = 1f,
                    align = null,
                    offsetPx = 0f,
                    canScrollForward = { true },
                    isAtTop = { true },
                    scrollByPx = { delta ->
                        cancel("user_touch_interrupt")
                        delta
                    },
                    scrollToTop = {},
                    awaitFrame = {},
                )
            } catch (_: CancellationException) {
                cancelled = true
            }
        }
        job.join()
        assertTrue(cancelled)
    }

    @Test
    fun `progressiveScrollScanForTarget awaits final layout settle before concluding target_not_found on cold entry`() = runTest {
        var scrollY = 0f
        val maxScroll = 750f
        var framesAfterBottom = 0
        var layoutCommitted = false

        val coldBottom = progressiveScrollScanForTarget(
            findTargetBoundsPx = {
                if (layoutCommitted) Rect(0f, 400f, 400f, 520f) else null
            },
            viewportHeightPx = 1000f,
            topInsetPx = 0f,
            bottomInsetPx = 0f,
            imeInsetPx = 0f,
            density = 2f,
            align = UiAlignMode.CENTER,
            offsetPx = 0f,
            canScrollForward = { scrollY < maxScroll },
            isAtTop = { scrollY <= 0f },
            scrollByPx = { delta ->
                val next = (scrollY + delta).coerceIn(0f, maxScroll)
                val consumed = next - scrollY
                scrollY = next
                consumed
            },
            scrollToTop = { scrollY = 0f },
            awaitFrame = {
                if (scrollY >= maxScroll) {
                    framesAfterBottom += 1
                    if (framesAfterBottom >= 2) layoutCommitted = true
                }
            },
        )
        assertTrue(coldBottom.found)
        assertEquals(1, coldBottom.stepsTaken)

        var coldNoScrollFrames = 0
        val coldNonScrolling = progressiveScrollScanForTarget(
            findTargetBoundsPx = { if (coldNoScrollFrames >= 1) Rect(0f, 200f, 400f, 300f) else null },
            viewportHeightPx = 1000f,
            topInsetPx = 0f,
            bottomInsetPx = 0f,
            imeInsetPx = 0f,
            density = 2f,
            align = null,
            offsetPx = 0f,
            canScrollForward = { false },
            isAtTop = { true },
            scrollByPx = { 0f },
            scrollToTop = {},
            awaitFrame = { coldNoScrollFrames += 1 },
        )
        assertTrue(coldNonScrolling.found)
        assertEquals(0, coldNonScrolling.stepsTaken)
    }

    @Test
    fun `local overlay occludes underlying artist targets blocks click-through and intercepts navigation back`() = runTest {
        val registry = UiAutomationRegistry()
        val playback = fakePlaybackController()
        val bridge = AppUiAutomationHostBridge(
            registry = registry,
            playbackController = playback,
            targetRegistry = TargetRegistry.createForTesting(setOf(LibraryAutomationContributor())),
            stepHandlers = emptySet(),
            uiDispatcher = Dispatchers.Unconfined,
        )

        var underlyingPlayClicks = 0
        var overlayBackClicks = 0
        var overlayDismissedCount = 0

        registry.registerTarget(
            RegisteredUiTarget(
                token = registry.nextToken(),
                targetId = "library.artist.detail.play",
                role = AutomationTargetType.BUTTON.wireName,
                label = "Play",
                dataId = null,
                entryId = null,
                occurrence = null,
                enabled = true,
                checked = null,
                selected = null,
                interactive = true,
                onClick = { underlyingPlayClicks += 1 },
                onLongClick = null,
                onSetSlider = null,
                onInputText = null,
                initialBoundsPx = Rect(10f, 10f, 100f, 60f),
            ),
        )
        registry.registerTarget(
            RegisteredUiTarget(
                token = registry.nextToken(),
                targetId = "library.artist.detail.section_all.back",
                role = AutomationTargetType.BUTTON.wireName,
                label = "Back",
                dataId = null,
                entryId = null,
                occurrence = null,
                enabled = true,
                checked = null,
                selected = null,
                interactive = true,
                onClick = { overlayBackClicks += 1 },
                onLongClick = null,
                onSetSlider = null,
                onInputText = null,
                initialBoundsPx = Rect(10f, 10f, 60f, 60f),
            ),
        )

        val overlay = RegisteredLocalOverlay(
            token = registry.nextToken(),
            overlayId = "library.artist.detail.section_all",
            occludedTargetPrefix = "library.artist.detail",
            onBack = { overlayDismissedCount += 1 },
        )
        val revBefore = registry.currentRevision
        registry.registerLocalOverlay(overlay)
        assertTrue(registry.currentRevision > revBefore)

        assertNotNull(registry.occludingOverlayFor("library.artist.detail.play"))
        assertNotNull(registry.occludingOverlayFor("library.artist.detail.back"))
        assertNull(registry.occludingOverlayFor("library.artist.detail.section_all"))
        assertNull(registry.occludingOverlayFor("library.artist.detail.section_all.back"))

        val occludedClick = bridge.executeAction("library.artist.detail.play", "click")
        assertFalse(occludedClick.ok)
        assertEquals(UiNavErrorCodes.STEP_FAILED, occludedClick.errorCode)
        assertEquals(0, underlyingPlayClicks)

        val overlayBackClick = bridge.executeAction("library.artist.detail.section_all.back", "click")
        assertTrue(overlayBackClick.ok)
        assertEquals(1, overlayBackClicks)

        val navBack = bridge.executeAction("navigation.back", "back")
        assertTrue(navBack.ok)
        assertEquals(1, overlayDismissedCount)

        registry.unregisterLocalOverlay(overlay)
        assertNull(registry.occludingOverlayFor("library.artist.detail.play"))
        val unoccludedClick = bridge.executeAction("library.artist.detail.play", "click")
        assertTrue(unoccludedClick.ok)
        assertEquals(1, underlyingPlayClicks)
    }

    @Test
    fun `style-variant targets are reachable only in IOS_27 and state provider exposes artistPageStyle`() {
        val targetRegistry = TargetRegistry.createForTesting(
            setOf(LibraryAutomationContributor(), SettingsAutomationContributor()),
        )
        assertTrue(targetRegistry.isKnownTarget("library.artist.detail.section_all.back"))
        val styleDescriptor = requireNotNull(targetRegistry.findTarget("settings.personalization.artist_page_style"))
        assertTrue("read" in styleDescriptor.supportedActions)
        assertTrue("click" in styleDescriptor.supportedActions)
        assertTrue("scroll" in styleDescriptor.supportedActions)

        assertEquals(ArtistPageStyle.IOS_27, ArtistPageStyle.Default)
        val defaultUnavailable = AppUiAutomationHostBridge.resolveUnavailableArtistStyleTargets(ArtistPageStyle.Default)
        assertTrue(defaultUnavailable.isEmpty())

        val ios26Unavailable = AppUiAutomationHostBridge.resolveUnavailableArtistStyleTargets(ArtistPageStyle.IOS_26)
        assertEquals(
            setOf("library.artist.detail.share", "library.artist.detail.info", "library.artist.detail.latest_release"),
            ios26Unavailable,
        )
        val ios27Unavailable = AppUiAutomationHostBridge.resolveUnavailableArtistStyleTargets(ArtistPageStyle.IOS_27)
        assertTrue(ios27Unavailable.isEmpty())

        val ios26Snap = UiHostSnapshot(unavailableTargets = ios26Unavailable)
        val ios27Snap = UiHostSnapshot(unavailableTargets = ios27Unavailable)
        for (id in ios26Unavailable) {
            assertFalse(requireNotNull(targetRegistry.findTarget(id, ios26Snap)).reachable)
            assertTrue(requireNotNull(targetRegistry.findTarget(id, ios27Snap)).reachable)
        }
        assertTrue(requireNotNull(targetRegistry.findTarget("library.artist.detail.play", ios26Snap)).reachable)

        val stateProvider = AppAutomationStateProvider(
            activeServerIdProvider = { ServerId("plugin:demo") },
            sessionEpochProvider = { 3L },
            playbackStateProvider = { PlaybackUiState() },
            currentRouteProvider = { "library.artist.detail" },
            uiRevisionProvider = { "r12" },
            artistPageStyleProvider = { ArtistPageStyle.IOS_27.wireKey },
        )
        val state = stateProvider.currentHostState()
        assertEquals("ios27", state.extras[AppAutomationStateProvider.EXTRA_ARTIST_PAGE_STYLE])
    }

    @Test
    fun `artist section system back stays enabled independent of root handleSystemBack and yields to higher overlays`() {
        // Active SectionAll intercepts system back (even inside signed-in shell where ArtistDetailScreen receives handleSystemBack = false)
        assertTrue(shouldEnableArtistSectionSystemBack(isSectionAllOpen = true))

        // Settled Artist root yields to SignedInBrowseBackHandler / root BackHandler
        assertFalse(shouldEnableArtistSectionSystemBack(isSectionAllOpen = false))

        // Higher-priority overlays and non-top browse routes always win over SectionAll back
        assertFalse(shouldEnableArtistSectionSystemBack(isSectionAllOpen = true, isTopRoute = false))
        assertFalse(shouldEnableArtistSectionSystemBack(isSectionAllOpen = true, showFullBiographyDialog = true))
        assertFalse(shouldEnableArtistSectionSystemBack(isSectionAllOpen = true, isContextMenuVisible = true))
        assertFalse(shouldEnableArtistSectionSystemBack(isSectionAllOpen = true, isAlbumZoomBlockingBack = true))
        assertFalse(shouldEnableArtistSectionSystemBack(isSectionAllOpen = true, isPlayerExpanded = true))
        assertFalse(shouldEnableArtistSectionSystemBack(isSectionAllOpen = true, isModalOpen = true))
    }
}
