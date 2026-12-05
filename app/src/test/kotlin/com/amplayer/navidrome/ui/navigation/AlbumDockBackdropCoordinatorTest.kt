package com.amplayer.navidrome.ui.navigation

import androidx.compose.ui.graphics.Color
import com.amplayer.navidrome.core.designsystem.components.AmTabDestination
import com.amplayer.navidrome.core.jelly.JellyZoomPhase
import com.amplayer.navidrome.ui.AlbumBackdropPolarityRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AlbumDockBackdropCoordinatorTest {

    private sealed interface Event {
        data object SnapshotParent : Event
        data class PreviewSolidColor(val color: Color) : Event
        data object RestoreParent : Event
        data object ClearParentSnapshot : Event
        data object RequestSettledSample : Event
    }

    private class RecordingSink : DockBackdropTransitionSink {
        val events = mutableListOf<Event>()

        override fun snapshotParentBackdrop() {
            events += Event.SnapshotParent
        }

        override fun previewSolidBackdropColor(color: Color) {
            events += Event.PreviewSolidColor(color)
        }

        override fun restoreParentBackdropPreview() {
            events += Event.RestoreParent
        }

        override fun clearParentBackdropSnapshot() {
            events += Event.ClearParentSnapshot
        }

        override fun requestSettledSample() {
            events += Event.RequestSettledSample
        }

        fun drain(): List<Event> = events.toList().also { events.clear() }
    }

    private fun homeSnapshot(
        isSignedIn: Boolean = true,
        isModalOpen: Boolean = false,
        selectedTab: AmTabDestination = AmTabDestination.LISTEN_NOW,
        currentEntryId: Long = 0L,
        isNavAlbumRoute: Boolean = false,
        isForwardNav: Boolean = true,
        isZoomActive: Boolean = false,
        zoomSessionId: Long = 0L,
        zoomPhase: JellyZoomPhase = JellyZoomPhase.SETTLED,
        isZoomHandingOffToNavPush: Boolean = false,
        extractedAlbumColor: Color? = null,
    ) = AlbumDockBackdropSnapshot(
        isSignedIn = isSignedIn,
        isModalOpen = isModalOpen,
        selectedTab = selectedTab,
        currentEntryId = currentEntryId,
        isNavAlbumRoute = isNavAlbumRoute,
        isForwardNav = isForwardNav,
        isZoomActive = isZoomActive,
        zoomSessionId = zoomSessionId,
        zoomPhase = zoomPhase,
        isZoomHandingOffToNavPush = isZoomHandingOffToNavPush,
        extractedAlbumColor = extractedAlbumColor,
    )

    @Test
    fun `zoom enter with warm palette snapshots parent, previews color immediately, and exit restores on CLOSING`() {
        val coordinator = AlbumDockBackdropCoordinator()
        val sink = RecordingSink()
        val darkRed = Color(0xFFB4473B)

        // Initial composition emits nothing
        coordinator.onStateChanged(homeSnapshot(), sink)
        assertTrue(sink.drain().isEmpty())

        // Zoom open (warm palette ready on Frame 0)
        coordinator.onStateChanged(
            homeSnapshot(
                isZoomActive = true,
                zoomSessionId = 1L,
                zoomPhase = JellyZoomPhase.OPENING,
                extractedAlbumColor = darkRed,
            ),
            sink,
        )
        assertEquals(
            listOf(
                Event.SnapshotParent,
                Event.PreviewSolidColor(darkRed),
                Event.RequestSettledSample,
            ),
            sink.drain(),
        )

        // Zoom settles: no duplicate preview or snapshot
        coordinator.onStateChanged(
            homeSnapshot(
                isZoomActive = true,
                zoomSessionId = 1L,
                zoomPhase = JellyZoomPhase.SETTLED,
                extractedAlbumColor = darkRed,
            ),
            sink,
        )
        assertTrue(sink.drain().isEmpty())

        // Back / < pressed: phase enters CLOSING -> immediate restore preview
        coordinator.onStateChanged(
            homeSnapshot(
                isZoomActive = true,
                zoomSessionId = 1L,
                zoomPhase = JellyZoomPhase.CLOSING,
                extractedAlbumColor = darkRed,
            ),
            sink,
        )
        assertEquals(listOf(Event.RestoreParent), sink.drain())

        // Detail unmounts mid-close (extractedAlbumColor -> null): no duplicate restore
        coordinator.onStateChanged(
            homeSnapshot(
                isZoomActive = true,
                zoomSessionId = 1L,
                zoomPhase = JellyZoomPhase.CLOSING,
                extractedAlbumColor = null,
            ),
            sink,
        )
        assertTrue(sink.drain().isEmpty())

        // Zoom close settles (isZoomActive -> false): clears snapshot and requests confirming sample
        coordinator.onStateChanged(
            homeSnapshot(
                isZoomActive = false,
                zoomSessionId = 1L,
                zoomPhase = JellyZoomPhase.SETTLED,
                extractedAlbumColor = null,
            ),
            sink,
        )
        assertEquals(
            listOf(
                Event.ClearParentSnapshot,
                Event.RequestSettledSample,
            ),
            sink.drain(),
        )
    }

    @Test
    fun `zoom enter with cold palette waits for extracted color without previewing fallback`() {
        val coordinator = AlbumDockBackdropCoordinator()
        val sink = RecordingSink()
        val deepNavy = Color(0xFF141E30)

        coordinator.onStateChanged(homeSnapshot(), sink)
        sink.drain()

        // Frame 0 cold miss: extractedAlbumColor is null
        coordinator.onStateChanged(
            homeSnapshot(
                isZoomActive = true,
                zoomSessionId = 1L,
                zoomPhase = JellyZoomPhase.OPENING,
                extractedAlbumColor = null,
            ),
            sink,
        )
        assertEquals(
            listOf(
                Event.SnapshotParent,
                Event.RequestSettledSample,
            ),
            sink.drain(),
        )

        // Async palette arrives -> previews extracted color immediately
        coordinator.onStateChanged(
            homeSnapshot(
                isZoomActive = true,
                zoomSessionId = 1L,
                zoomPhase = JellyZoomPhase.OPENING,
                extractedAlbumColor = deepNavy,
            ),
            sink,
        )
        assertEquals(listOf(Event.PreviewSolidColor(deepNavy)), sink.drain())
    }

    @Test
    fun `cover drag cancel never restores parent and committed cover fling restores on CLOSING`() {
        val coordinator = AlbumDockBackdropCoordinator()
        val sink = RecordingSink()
        val albumColor = Color(0xFF20242C)

        coordinator.onStateChanged(homeSnapshot(), sink)
        coordinator.onStateChanged(
            homeSnapshot(
                isZoomActive = true,
                zoomSessionId = 1L,
                zoomPhase = JellyZoomPhase.SETTLED,
                extractedAlbumColor = albumColor,
            ),
            sink,
        )
        sink.drain()

        // Interactive DRAGGING -> CANCELING -> SETTLED must not restore parent or flicker
        coordinator.onStateChanged(
            homeSnapshot(
                isZoomActive = true,
                zoomSessionId = 1L,
                zoomPhase = JellyZoomPhase.DRAGGING,
                extractedAlbumColor = albumColor,
            ),
            sink,
        )
        assertTrue(sink.drain().isEmpty())

        coordinator.onStateChanged(
            homeSnapshot(
                isZoomActive = true,
                zoomSessionId = 1L,
                zoomPhase = JellyZoomPhase.CANCELING,
                extractedAlbumColor = albumColor,
            ),
            sink,
        )
        assertTrue(sink.drain().isEmpty())

        coordinator.onStateChanged(
            homeSnapshot(
                isZoomActive = true,
                zoomSessionId = 1L,
                zoomPhase = JellyZoomPhase.SETTLED,
                extractedAlbumColor = albumColor,
            ),
            sink,
        )
        assertTrue(sink.drain().isEmpty())

        // Drag again and commit dismiss -> CLOSING triggers immediate restore
        coordinator.onStateChanged(
            homeSnapshot(
                isZoomActive = true,
                zoomSessionId = 1L,
                zoomPhase = JellyZoomPhase.DRAGGING,
                extractedAlbumColor = albumColor,
            ),
            sink,
        )
        assertTrue(sink.drain().isEmpty())

        coordinator.onStateChanged(
            homeSnapshot(
                isZoomActive = true,
                zoomSessionId = 1L,
                zoomPhase = JellyZoomPhase.CLOSING,
                extractedAlbumColor = albumColor,
            ),
            sink,
        )
        assertEquals(listOf(Event.RestoreParent), sink.drain())
    }

    @Test
    fun `mid-close rapid reversal preserves saved parent snapshot for same or different album`() {
        val coordinator = AlbumDockBackdropCoordinator()
        val sink = RecordingSink()
        val albumA = Color(0xFF1A2233)
        val albumB = Color(0xFFF2ECE4)

        coordinator.onStateChanged(homeSnapshot(), sink)
        coordinator.onStateChanged(
            homeSnapshot(
                isZoomActive = true,
                zoomSessionId = 1L,
                zoomPhase = JellyZoomPhase.OPENING,
                extractedAlbumColor = albumA,
            ),
            sink,
        )
        sink.drain()

        // Start closing album A
        coordinator.onStateChanged(
            homeSnapshot(
                isZoomActive = true,
                zoomSessionId = 1L,
                zoomPhase = JellyZoomPhase.CLOSING,
                extractedAlbumColor = albumA,
            ),
            sink,
        )
        assertEquals(listOf(Event.RestoreParent), sink.drain())

        // Tap same album A mid-close (CLOSING -> OPENING): must NOT re-snapshot parent!
        coordinator.onStateChanged(
            homeSnapshot(
                isZoomActive = true,
                zoomSessionId = 1L,
                zoomPhase = JellyZoomPhase.OPENING,
                extractedAlbumColor = albumA,
            ),
            sink,
        )
        assertEquals(
            listOf(
                Event.PreviewSolidColor(albumA),
                Event.RequestSettledSample,
            ),
            sink.drain(),
        )

        // Close again and tap DIFFERENT album B mid-close (session 1 -> 2): still keeps Home snapshot!
        coordinator.onStateChanged(
            homeSnapshot(
                isZoomActive = true,
                zoomSessionId = 1L,
                zoomPhase = JellyZoomPhase.CLOSING,
                extractedAlbumColor = albumA,
            ),
            sink,
        )
        assertEquals(listOf(Event.RestoreParent), sink.drain())

        coordinator.onStateChanged(
            homeSnapshot(
                isZoomActive = true,
                zoomSessionId = 2L,
                zoomPhase = JellyZoomPhase.OPENING,
                extractedAlbumColor = albumB,
            ),
            sink,
        )
        assertEquals(
            listOf(
                Event.PreviewSolidColor(albumB),
                Event.RequestSettledSample,
            ),
            sink.drain(),
        )

        // Finally exit album B -> still restores original Home parent snapshot!
        coordinator.onStateChanged(
            homeSnapshot(
                isZoomActive = true,
                zoomSessionId = 2L,
                zoomPhase = JellyZoomPhase.CLOSING,
                extractedAlbumColor = albumB,
            ),
            sink,
        )
        assertEquals(listOf(Event.RestoreParent), sink.drain())
    }

    @Test
    fun `zoomed album to artist parallax handoff clears parent snapshot without restoring Home`() {
        val coordinator = AlbumDockBackdropCoordinator()
        val sink = RecordingSink()
        val albumColor = Color(0xFF18181C)

        coordinator.onStateChanged(homeSnapshot(), sink)
        coordinator.onStateChanged(
            homeSnapshot(
                isZoomActive = true,
                zoomSessionId = 1L,
                zoomPhase = JellyZoomPhase.SETTLED,
                extractedAlbumColor = albumColor,
            ),
            sink,
        )
        sink.drain()

        // Tap Artist inside zoomed album: promotes Album, pushes Artist, starts handoff
        coordinator.onStateChanged(
            homeSnapshot(
                currentEntryId = 2L,
                isNavAlbumRoute = false,
                isForwardNav = true,
                isZoomActive = true,
                zoomSessionId = 1L,
                zoomPhase = JellyZoomPhase.SETTLED,
                isZoomHandingOffToNavPush = true,
                extractedAlbumColor = albumColor,
            ),
            sink,
        )
        assertEquals(
            listOf(
                Event.ClearParentSnapshot,
                Event.RequestSettledSample,
            ),
            sink.drain(),
        )

        // Handoff completes -> zoom dismissed immediately on ArtistDetail (never restores Home)
        coordinator.onStateChanged(
            homeSnapshot(
                currentEntryId = 2L,
                isNavAlbumRoute = false,
                isForwardNav = true,
                isZoomActive = false,
                zoomSessionId = 1L,
                zoomPhase = JellyZoomPhase.SETTLED,
                isZoomHandingOffToNavPush = false,
                extractedAlbumColor = null,
            ),
            sink,
        )
        assertEquals(listOf(Event.RequestSettledSample), sink.drain())
    }

    @Test
    fun `tab switch from zoomed album clears parent snapshot without restoring previous tab`() {
        val coordinator = AlbumDockBackdropCoordinator()
        val sink = RecordingSink()
        val albumColor = Color(0xFF282028)

        coordinator.onStateChanged(homeSnapshot(), sink)
        coordinator.onStateChanged(
            homeSnapshot(
                isZoomActive = true,
                zoomSessionId = 1L,
                zoomPhase = JellyZoomPhase.SETTLED,
                extractedAlbumColor = albumColor,
            ),
            sink,
        )
        sink.drain()

        // User taps Library tab while zoomed in on Home
        coordinator.onStateChanged(
            homeSnapshot(
                selectedTab = AmTabDestination.LIBRARY,
                isZoomActive = false,
                zoomSessionId = 1L,
                zoomPhase = JellyZoomPhase.SETTLED,
                extractedAlbumColor = null,
            ),
            sink,
        )
        assertEquals(
            listOf(
                Event.ClearParentSnapshot,
                Event.RequestSettledSample,
            ),
            sink.drain(),
        )
    }

    @Test
    fun `non-zoom nav push and pop on AlbumDetail snapshots on forward push and restores on pop`() {
        val coordinator = AlbumDockBackdropCoordinator()
        val sink = RecordingSink()
        val darkBlue = Color(0xFF102040)

        coordinator.onStateChanged(
            homeSnapshot(selectedTab = AmTabDestination.SEARCH, currentEntryId = 0L),
            sink,
        )
        sink.drain()

        // Forward push to AlbumDetail from Search
        coordinator.onStateChanged(
            homeSnapshot(
                selectedTab = AmTabDestination.SEARCH,
                currentEntryId = 1L,
                isNavAlbumRoute = true,
                isForwardNav = true,
                extractedAlbumColor = darkBlue,
            ),
            sink,
        )
        assertEquals(
            listOf(
                Event.SnapshotParent,
                Event.PreviewSolidColor(darkBlue),
                Event.RequestSettledSample,
            ),
            sink.drain(),
        )

        // Back/Pop out of AlbumDetail to Search
        coordinator.onStateChanged(
            homeSnapshot(
                selectedTab = AmTabDestination.SEARCH,
                currentEntryId = 0L,
                isNavAlbumRoute = false,
                isForwardNav = false,
                extractedAlbumColor = null,
            ),
            sink,
        )
        assertEquals(
            listOf(
                Event.RestoreParent,
                Event.ClearParentSnapshot,
                Event.RequestSettledSample,
            ),
            sink.drain(),
        )
    }

    @Test
    fun `popping back from ArtistDetail into promoted AlbumDetail does not snapshot ArtistDetail as parent`() {
        val coordinator = AlbumDockBackdropCoordinator()
        val sink = RecordingSink()
        val albumColor = Color(0xFF221A1A)

        // Currently on ArtistDetail (entry 2)
        coordinator.onStateChanged(
            homeSnapshot(currentEntryId = 2L, isNavAlbumRoute = false, isForwardNav = true),
            sink,
        )
        sink.drain()

        // Pop back into promoted AlbumDetail (entry 1, isForwardNav = false)
        coordinator.onStateChanged(
            homeSnapshot(
                currentEntryId = 1L,
                isNavAlbumRoute = true,
                isForwardNav = false,
                extractedAlbumColor = albumColor,
            ),
            sink,
        )
        assertEquals(
            listOf(
                Event.PreviewSolidColor(albumColor),
                Event.RequestSettledSample,
            ),
            sink.drain(),
        )

        // Later pop out to Home (entry 0): must NOT restore stale ArtistDetail
        coordinator.onStateChanged(
            homeSnapshot(
                currentEntryId = 0L,
                isNavAlbumRoute = false,
                isForwardNav = false,
                extractedAlbumColor = null,
            ),
            sink,
        )
        assertEquals(listOf(Event.RequestSettledSample), sink.drain())
    }

    @Test
    fun `AlbumBackdropPolarityRegistry exposes extracted color only when real palette is ready`() {
        val registry = AlbumBackdropPolarityRegistry()
        val tokenA = Any()
        val tokenB = Any()

        assertNull(registry.currentIsLight)
        assertNull(registry.currentExtractedBackgroundColor)

        // Fallback registration exposes status-bar polarity but NOT extracted dock preview color
        registry.update(tokenA, isLight = true, backgroundColor = null, hasExtractedBackdrop = false)
        assertEquals(true, registry.currentIsLight)
        assertNull(registry.currentExtractedBackgroundColor)

        // Extracted palette arrives
        val red = Color(0xFFB4473B)
        registry.update(tokenA, isLight = false, backgroundColor = red, hasExtractedBackdrop = true)
        assertEquals(false, registry.currentIsLight)
        assertEquals(red, registry.currentExtractedBackgroundColor)

        // Overlapping screen pushes on top without clobbering tokenA
        val cream = Color(0xFFF4F1EA)
        registry.update(tokenB, isLight = true, backgroundColor = cream, hasExtractedBackdrop = true)
        assertEquals(true, registry.currentIsLight)
        assertEquals(cream, registry.currentExtractedBackgroundColor)

        // Clearing tokenA leaves tokenB intact; clearing tokenB empties registry
        registry.clear(tokenA)
        assertEquals(cream, registry.currentExtractedBackgroundColor)
        registry.clear(tokenB)
        assertNull(registry.currentIsLight)
        assertNull(registry.currentExtractedBackgroundColor)
    }

    @Test
    fun `shouldHoldColdAlbumBackdropGate blocks fallback reads and always releases on ready, timeout, or close`() {
        // Warm cache hit: no gate
        assertFalse(
            shouldHoldColdAlbumBackdropGate(
                isZoomClosing = false,
                hasAlbum = true,
                isLoadingAlbum = false,
                hasCoverArt = true,
                hasExtractedBackdrop = true,
                isBackdropCrossfading = false,
                paletteGateTimedOut = false,
            ),
        )
        // Cold cover extraction in-flight: hold gate
        assertTrue(
            shouldHoldColdAlbumBackdropGate(
                isZoomClosing = false,
                hasAlbum = true,
                isLoadingAlbum = false,
                hasCoverArt = true,
                hasExtractedBackdrop = false,
                isBackdropCrossfading = false,
                paletteGateTimedOut = false,
            ),
        )
        // Safety timeout reached (e.g. offline cover failure): release gate
        assertFalse(
            shouldHoldColdAlbumBackdropGate(
                isZoomClosing = false,
                hasAlbum = true,
                isLoadingAlbum = false,
                hasCoverArt = true,
                hasExtractedBackdrop = false,
                isBackdropCrossfading = false,
                paletteGateTimedOut = true,
            ),
        )
        // 340ms solid-backdrop crossfade active: hold gate
        assertTrue(
            shouldHoldColdAlbumBackdropGate(
                isZoomClosing = false,
                hasAlbum = true,
                isLoadingAlbum = false,
                hasCoverArt = true,
                hasExtractedBackdrop = true,
                isBackdropCrossfading = true,
                paletteGateTimedOut = false,
            ),
        )
        // Album genuinely has no cover art: no gate
        assertFalse(
            shouldHoldColdAlbumBackdropGate(
                isZoomClosing = false,
                hasAlbum = true,
                isLoadingAlbum = false,
                hasCoverArt = false,
                hasExtractedBackdrop = true,
                isBackdropCrossfading = false,
                paletteGateTimedOut = false,
            ),
        )
        // Zoom closing: always release gate immediately
        assertFalse(
            shouldHoldColdAlbumBackdropGate(
                isZoomClosing = true,
                hasAlbum = true,
                isLoadingAlbum = true,
                hasCoverArt = true,
                hasExtractedBackdrop = false,
                isBackdropCrossfading = true,
                paletteGateTimedOut = false,
            ),
        )
    }

    @Test
    fun `resolveEffectiveDarkNavigationBar aligns bottom gesture pill with dock darkness midpoint`() {
        // Player expanded -> always dark (light gesture pill on dark fluid player)
        assertTrue(
            resolveEffectiveDarkNavigationBar(
                isDarkTheme = false,
                isSignedIn = true,
                isModalOpen = false,
                isPlayerExpanded = true,
                isDockBackdropDark = false,
            ),
        )
        // Modal open -> follows app theme
        assertFalse(
            resolveEffectiveDarkNavigationBar(
                isDarkTheme = false,
                isSignedIn = true,
                isModalOpen = true,
                isPlayerExpanded = false,
                isDockBackdropDark = true,
            ),
        )
        // Active browse/AlbumDetail -> follows dock adaptive darkness midpoint
        assertTrue(
            resolveEffectiveDarkNavigationBar(
                isDarkTheme = false,
                isSignedIn = true,
                isModalOpen = false,
                isPlayerExpanded = false,
                isDockBackdropDark = true,
            ),
        )
        assertFalse(
            resolveEffectiveDarkNavigationBar(
                isDarkTheme = true,
                isSignedIn = true,
                isModalOpen = false,
                isPlayerExpanded = false,
                isDockBackdropDark = false,
            ),
        )
    }
}
