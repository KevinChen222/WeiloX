package com.amplayer.navidrome.ui.navigation

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.layout.AlignmentLine
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.unit.IntSize
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.ui.LibrarySubPage
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class AnchorCardTransitionTest {

    private class FakeLayoutCoordinates(
        var rectInRoot: Rect,
        override var isAttached: Boolean = true,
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
        ): Rect = rectInRoot

        override fun get(alignmentLine: AlignmentLine): Int = AlignmentLine.Unspecified
    }

    private fun playlistKey(id: String = "yt_pl_1"): AnchorCardKey.Playlist =
        AnchorCardKey.Playlist(ServerId("plugin:youtube"), id)

    @Test
    fun duplicatePlaylistCardsResolveExactSelectedSourceInsteadOfLastMounted() {
        val registry = AnchorCardRegistry()
        val key = playlistKey()
        val heroId = "listen_now_hero_playlist_yt_pl_1"
        val shelfId = "plugin_recommend_sheets_playlist_yt_pl_1"

        val heroRect = Rect(60f, 340f, 808f, 1220f)
        val shelfRect = Rect(620f, 1680f, 1040f, 2100f)

        val heroSource = AnchorCardRegistry.LiveAnchorSource(
            coordinates = FakeLayoutCoordinates(heroRect),
            cornerRadiusDp = 24f,
            isHeroCard = true,
            hasEditorialBridge = true,
            sourceId = heroId,
        )
        val shelfSource = AnchorCardRegistry.LiveAnchorSource(
            coordinates = FakeLayoutCoordinates(shelfRect),
            cornerRadiusDp = 14f,
            isHeroCard = true,
            hasEditorialBridge = false,
            sourceId = shelfId,
        )

        // Hero mounts first, lower-right shelf mounts second (mirrors ListenNow LazyColumn order).
        registry.registerLiveSource(key, heroSource)
        registry.registerLiveSource(key, shelfSource)

        // Tapping the top Hero card must resolve Hero bounds and editorial bridge, never the lower-right shelf.
        registry.selectSourceForNextTransition(key, heroId)
        val resolvedHero = registry.resolveInHost(key, Offset.Zero, 1080f, 2400f)
        assertNotNull(resolvedHero)
        assertEquals(heroId, resolvedHero!!.sourceId)
        assertEquals(heroRect.left, resolvedHero.left, 1e-3f)
        assertEquals(heroRect.top, resolvedHero.top, 1e-3f)
        assertEquals(heroRect.right, resolvedHero.right, 1e-3f)
        assertEquals(heroRect.bottom, resolvedHero.bottom, 1e-3f)
        assertTrue(resolvedHero.hasEditorialBridge)
        assertEquals(24f, resolvedHero.cornerRadiusDp, 1e-3f)

        // Tapping the lower-right shelf card must resolve Shelf bounds without editorial bridge.
        registry.selectSourceForNextTransition(key, shelfId)
        val resolvedShelf = registry.resolveInHost(key, Offset.Zero, 1080f, 2400f)
        assertNotNull(resolvedShelf)
        assertEquals(shelfId, resolvedShelf!!.sourceId)
        assertEquals(shelfRect.left, resolvedShelf.left, 1e-3f)
        assertEquals(shelfRect.top, resolvedShelf.top, 1e-3f)
        assertEquals(shelfRect.right, resolvedShelf.right, 1e-3f)
        assertEquals(shelfRect.bottom, resolvedShelf.bottom, 1e-3f)
        assertFalse(resolvedShelf.hasEditorialBridge)
        assertEquals(14f, resolvedShelf.cornerRadiusDp, 1e-3f)
    }

    @Test
    fun offscreenDuplicateNeverForcesFallbackToNullWhenVisibleCopyExists() {
        val registry = AnchorCardRegistry()
        val key = playlistKey("yt_pl_offscreen")
        val heroId = "listen_now_hero_playlist_yt_pl_offscreen"
        val offscreenShelfId = "plugin_shelf_playlist_yt_pl_offscreen"

        val heroRect = Rect(60f, 340f, 808f, 1220f)
        val offscreenRect = Rect(1280f, 1680f, 1700f, 2100f) // Off right edge of 1080px screen

        val heroSource = AnchorCardRegistry.LiveAnchorSource(
            coordinates = FakeLayoutCoordinates(heroRect),
            cornerRadiusDp = 24f,
            isHeroCard = true,
            hasEditorialBridge = true,
            sourceId = heroId,
        )
        val offscreenShelfSource = AnchorCardRegistry.LiveAnchorSource(
            coordinates = FakeLayoutCoordinates(offscreenRect),
            cornerRadiusDp = 14f,
            isHeroCard = true,
            hasEditorialBridge = false,
            sourceId = offscreenShelfId,
        )

        registry.registerLiveSource(key, heroSource)
        registry.registerLiveSource(key, offscreenShelfSource)

        // Even with no explicit tap selection, resolveInHost must skip the off-screen duplicate
        // and resolve the visible Hero card rather than returning null and falling back to Push.
        val resolved = registry.resolveInHost(key, Offset.Zero, 1080f, 2400f)
        assertNotNull(resolved)
        assertEquals(heroId, resolved!!.sourceId)
        assertEquals(heroRect.left, resolved.left, 1e-3f)

        // Even if a stale tap pointed at the off-screen card, fallback must pick the visible copy.
        registry.selectSourceForNextTransition(key, offscreenShelfId)
        val fallbackResolved = registry.resolveInHost(key, Offset.Zero, 1080f, 2400f)
        assertNotNull(fallbackResolved)
        assertEquals(heroId, fallbackResolved!!.sourceId)

        // If ALL attached copies scroll completely off-screen, resolveInHost must return null
        // instead of leaking stale historical bounds.
        (heroSource.coordinates as FakeLayoutCoordinates).rectInRoot = Rect(60f, -1200f, 808f, -320f)
        assertNull(registry.resolveInHost(key, Offset.Zero, 1080f, 2400f))
    }

    @Test
    fun detachingDuplicateShelfCardNeverWipesMountedHeroSourceOrBounds() {
        val registry = AnchorCardRegistry()
        val key = playlistKey("yt_pl_recycle")
        val heroId = "listen_now_hero_playlist_yt_pl_recycle"
        val shelfId = "plugin_shelf_playlist_yt_pl_recycle"

        val heroRect = Rect(60f, 340f, 808f, 1220f)
        val shelfRect = Rect(620f, 1680f, 1040f, 2100f)

        val heroSource = AnchorCardRegistry.LiveAnchorSource(
            coordinates = FakeLayoutCoordinates(heroRect),
            cornerRadiusDp = 24f,
            isHeroCard = true,
            hasEditorialBridge = true,
            sourceId = heroId,
        )
        val shelfSource = AnchorCardRegistry.LiveAnchorSource(
            coordinates = FakeLayoutCoordinates(shelfRect),
            cornerRadiusDp = 14f,
            isHeroCard = true,
            hasEditorialBridge = false,
            sourceId = shelfId,
        )

        registry.registerLiveSource(key, heroSource)
        registry.registerLiveSource(key, shelfSource)

        // Lower shelf recycles on scroll; Hero card is still mounted and visible.
        registry.unregisterLiveSource(key, shelfSource)

        assertTrue(registry.hasAnchor(key))
        val resolved = registry.resolveInHost(key, Offset.Zero, 1080f, 2400f)
        assertNotNull(resolved)
        assertEquals(heroId, resolved!!.sourceId)
        assertEquals(heroRect.left, resolved.left, 1e-3f)

        // Once the last remaining source detaches at rest, key-level bounds are cleaned up.
        registry.unregisterLiveSource(key, heroSource)
        assertFalse(registry.hasAnchor(key))
        assertNull(registry.resolveInHost(key, Offset.Zero, 1080f, 2400f))
    }

    @Test
    fun painterAndHeroBridgeAreIsolatedPerSourceId() {
        val registry = AnchorCardRegistry()
        val key = playlistKey("yt_pl_bridge")
        val heroId = "listen_now_hero_playlist_yt_pl_bridge"
        val shelfId = "plugin_shelf_playlist_yt_pl_bridge"

        val heroPainter = ColorPainter(Color.Red)
        val shelfPainter = ColorPainter(Color.Blue)
        val heroBridge = AnchorHeroBridgeVisual(
            painter = heroPainter,
            editorialOverlay = AlbumZoomEditorialOverlay("FEATURED", "Mix 1", "YouTube Music"),
            bottomBlurEffect = null,
            showPlayButton = true,
        )

        registry.updatePainter(key, heroPainter, sourceId = heroId)
        registry.updateHeroBridge(key, heroBridge, sourceId = heroId)
        registry.updatePainter(key, shelfPainter, sourceId = shelfId)

        // Selecting Hero resolves Hero's painter & editorial bridge.
        registry.selectSourceForNextTransition(key, heroId)
        assertSame(heroPainter, registry.resolvePainter(key))
        assertSame(heroBridge, registry.resolveHeroBridge(key))

        // Selecting Shelf resolves Shelf's painter and MUST NOT leak Hero's editorial bridge.
        registry.selectSourceForNextTransition(key, shelfId)
        assertSame(shelfPainter, registry.resolvePainter(key))
        assertNull(registry.resolveHeroBridge(key))

        // Clearing Shelf's painter must not wipe Hero's painter.
        registry.updatePainter(key, null, sourceId = shelfId)
        assertNull(registry.resolvePainter(key, sourceId = shelfId))
        assertSame(heroPainter, registry.resolvePainter(key, sourceId = heroId))
    }

    @Test
    fun activeFlightHidesAndTracksOnlyThePinnedDuplicateSource() {
        val registry = AnchorCardRegistry()
        registry.hostOriginInRoot = Offset.Zero
        registry.hostViewportSize = Size(1080f, 2400f)
        val key = playlistKey("yt_pl_flight")
        val heroId = "listen_now_hero_playlist_yt_pl_flight"
        val shelfId = "plugin_shelf_playlist_yt_pl_flight"

        val heroRect = Rect(60f, 340f, 808f, 1220f)
        val shelfRect = Rect(620f, 1680f, 1040f, 2100f)

        val heroSource = AnchorCardRegistry.LiveAnchorSource(
            coordinates = FakeLayoutCoordinates(heroRect),
            cornerRadiusDp = 24f,
            isHeroCard = true,
            hasEditorialBridge = true,
            sourceId = heroId,
        )
        val shelfSource = AnchorCardRegistry.LiveAnchorSource(
            coordinates = FakeLayoutCoordinates(shelfRect),
            cornerRadiusDp = 14f,
            isHeroCard = true,
            hasEditorialBridge = false,
            sourceId = shelfId,
        )

        registry.registerLiveSource(key, heroSource)
        registry.registerLiveSource(key, shelfSource)
        registry.selectSourceForNextTransition(key, heroId)
        val resolvedHero = registry.resolveInHost(key, Offset.Zero, 1080f, 2400f)!!

        registry.beginFlight(
            key = key,
            hasSourceBridge = true,
            isClosing = true,
            readExpandFraction = { 0.5f },
            anchorRect = resolvedHero,
        )

        // Only the tapped Hero source hides; the duplicate Shelf card stays visible.
        assertEquals(0f, registry.readSourceAlpha(key, heroId), 1e-4f)
        assertEquals(1f, registry.readSourceAlpha(key, shelfId), 1e-4f)
        assertTrue(registry.isActiveFlightSource(key, heroId))
        assertFalse(registry.isActiveFlightSource(key, shelfId))

        // Live bounds reported by the duplicate Shelf card MUST be ignored (no mid-flight teleport).
        registry.updateLiveFlightBounds(
            key = key,
            rawUnclippedInRoot = shelfRect,
            cornerRadiusDp = 14f,
            isHeroCard = true,
            hasEditorialBridge = false,
            sourceId = shelfId,
        )
        val afterShelfAttempt = registry.resolveLiveHostRect(resolvedHero)
        assertEquals(heroRect.left, afterShelfAttempt.left, 1e-3f)
        assertEquals(heroRect.top, afterShelfAttempt.top, 1e-3f)

        // Live bounds reported by the pinned Hero source DO track scrolling cleanly.
        val scrolledHeroRect = Rect(60f, 540f, 808f, 1420f)
        registry.updateLiveFlightBounds(
            key = key,
            rawUnclippedInRoot = scrolledHeroRect,
            cornerRadiusDp = 24f,
            isHeroCard = true,
            hasEditorialBridge = true,
            sourceId = heroId,
        )
        val afterHeroScroll = registry.resolveLiveHostRect(resolvedHero)
        assertEquals(scrolledHeroRect.top, afterHeroScroll.top, 1e-3f)

        // Detaching the duplicate Shelf card during Hero's flight must NOT mark Hero off-screen.
        registry.unregisterLiveSource(key, shelfSource)
        assertTrue(registry.isActiveSourceAttached)
        assertFalse(registry.isLiveTargetOffscreen(resolvedHero))

        // Detaching the pinned Hero card itself DOES trigger off-screen dissolve.
        registry.unregisterLiveSource(key, heroSource)
        assertFalse(registry.isActiveSourceAttached)
        assertTrue(registry.isLiveTargetOffscreen(resolvedHero))
    }

    @Test
    fun openUnmountPredictiveBackCancelAndCollapseStayPinnedToOriginalHeroCard() {
        val registry = AnchorCardRegistry()
        val key = playlistKey("yt_pl_roundtrip")
        val heroId = "listen_now_hero_playlist_yt_pl_roundtrip"
        val shelfId = "plugin_shelf_playlist_yt_pl_roundtrip"

        val heroRect = Rect(60f, 340f, 808f, 1220f)
        val shelfRect = Rect(620f, 1680f, 1040f, 2100f)
        val heroPainter = ColorPainter(Color.Magenta)
        val shelfPainter = ColorPainter(Color.Cyan)

        val heroSource1 = AnchorCardRegistry.LiveAnchorSource(
            coordinates = FakeLayoutCoordinates(heroRect),
            cornerRadiusDp = 24f,
            isHeroCard = true,
            hasEditorialBridge = true,
            sourceId = heroId,
        )
        val shelfSource1 = AnchorCardRegistry.LiveAnchorSource(
            coordinates = FakeLayoutCoordinates(shelfRect),
            cornerRadiusDp = 14f,
            isHeroCard = true,
            hasEditorialBridge = false,
            sourceId = shelfId,
        )

        registry.registerLiveSource(key, heroSource1)
        registry.registerLiveSource(key, shelfSource1)
        registry.updatePainter(key, heroPainter, sourceId = heroId)
        registry.updatePainter(key, shelfPainter, sourceId = shelfId)

        // 1. Open from Hero card.
        registry.selectSourceForNextTransition(key, heroId)
        val openAnchor = registry.resolveInHost(key, Offset.Zero, 1080f, 2400f)!!
        assertEquals(heroId, openAnchor.sourceId)
        registry.beginFlight(
            key = key,
            hasSourceBridge = true,
            isClosing = false,
            readExpandFraction = { 1f },
            anchorRect = openAnchor,
        )
        registry.clearFlight()

        // 2. Home unmounts after expand settles; both live sources detach.
        registry.unregisterLiveSource(key, heroSource1)
        registry.unregisterLiveSource(key, shelfSource1)
        assertTrue(registry.hasAnchor(key))

        // 3. Predictive back preview remounts Home (both cards attach) then user CANCELS gesture.
        val previewHero = AnchorCardRegistry.LiveAnchorSource(
            coordinates = FakeLayoutCoordinates(heroRect),
            cornerRadiusDp = 24f,
            isHeroCard = true,
            hasEditorialBridge = true,
            sourceId = heroId,
        )
        val previewShelf = AnchorCardRegistry.LiveAnchorSource(
            coordinates = FakeLayoutCoordinates(shelfRect),
            cornerRadiusDp = 14f,
            isHeroCard = true,
            hasEditorialBridge = false,
            sourceId = shelfId,
        )
        registry.registerLiveSource(key, previewHero)
        registry.registerLiveSource(key, previewShelf)
        registry.unregisterLiveSource(key, previewHero)
        registry.unregisterLiveSource(key, previewShelf)
        assertTrue(
            "Cancelling predictive back must not wipe retained Hero anchor bounds",
            registry.hasAnchor(key),
        )

        // 4. User presses Back while Home is still unmounted -> must resolve retained Hero rect & painter.
        val preRemountCloseAnchor = registry.resolveInHost(key, Offset.Zero, 1080f, 2400f)
        assertNotNull(preRemountCloseAnchor)
        assertEquals(heroId, preRemountCloseAnchor!!.sourceId)
        assertEquals(heroRect.left, preRemountCloseAnchor.left, 1e-3f)
        assertEquals(heroRect.top, preRemountCloseAnchor.top, 1e-3f)
        assertSame(heroPainter, registry.resolvePainter(key))

        // 5. Or if Predictive Back commits while BOTH Hero and Shelf are mounted -> still picks Hero!
        val collapseHero = AnchorCardRegistry.LiveAnchorSource(
            coordinates = FakeLayoutCoordinates(heroRect),
            cornerRadiusDp = 24f,
            isHeroCard = true,
            hasEditorialBridge = true,
            sourceId = heroId,
        )
        val collapseShelf = AnchorCardRegistry.LiveAnchorSource(
            coordinates = FakeLayoutCoordinates(shelfRect),
            cornerRadiusDp = 14f,
            isHeroCard = true,
            hasEditorialBridge = false,
            sourceId = shelfId,
        )
        registry.registerLiveSource(key, collapseHero)
        registry.registerLiveSource(key, collapseShelf)
        val mountedCloseAnchor = registry.resolveInHost(key, Offset.Zero, 1080f, 2400f)
        assertNotNull(mountedCloseAnchor)
        assertEquals(heroId, mountedCloseAnchor!!.sourceId)
        assertEquals(heroRect.left, mountedCloseAnchor.left, 1e-3f)

        // 6. Collapse completes -> retention clears; tapping Shelf next opens from Shelf cleanly.
        registry.beginFlight(
            key = key,
            hasSourceBridge = true,
            isClosing = true,
            readExpandFraction = { 0f },
            anchorRect = mountedCloseAnchor,
        )
        registry.clearFlight()

        registry.selectSourceForNextTransition(key, shelfId)
        val nextOpenFromShelf = registry.resolveInHost(key, Offset.Zero, 1080f, 2400f)
        assertNotNull(nextOpenFromShelf)
        assertEquals(shelfId, nextOpenFromShelf!!.sourceId)
        assertEquals(shelfRect.left, nextOpenFromShelf.left, 1e-3f)
        assertEquals(shelfRect.top, nextOpenFromShelf.top, 1e-3f)
    }

    @Test
    fun coverSignatureMatchingDistinguishesSameCoverDifferentCoverAndDailyRecs() {
        val registry = AnchorCardRegistry()
        val sameKey = playlistKey("pl_same")
        val diffKey = playlistKey("pl_diff")
        val sameSource = "shelf_playlist_pl_same"
        val diffSource = "shelf_playlist_pl_diff"

        // Daily Recommendations has no detail cover and must always use mismatched curves.
        assertFalse(
            registry.isCoverMatchedBridge(
                AnchorCardKey.DailyRecommendations,
                "home_daily_recommendations",
            ),
        )

        // Same-cover playlist stays on matched cover-bridge curves.
        registry.updateSourceCoverSignature(sameKey, "art:srv:cover_a", sourceId = sameSource)
        assertTrue(registry.isCoverMatchedBridge(sameKey, sameSource))
        registry.updateDestinationCoverSignature(sameKey, "art:srv:cover_a")
        assertTrue(registry.isCoverMatchedBridge(sameKey, sameSource))

        // Different-cover playlist switches to mismatched curves once detail cover diverges.
        registry.updateSourceCoverSignature(diffKey, "art:srv:cover_home", sourceId = diffSource)
        registry.updateDestinationCoverSignature(diffKey, "art:srv:cover_detail")
        assertFalse(registry.isCoverMatchedBridge(diffKey, diffSource))

        // Coverless detail playlist also uses mismatched curves.
        registry.updateDestinationCoverSignature(sameKey, "")
        assertFalse(registry.isCoverMatchedBridge(sameKey, sameSource))
    }

    @Test
    fun activeFlightPainterIsProtectedFromNullOverwriteAndPendingTapDoesNotLeak() {
        val registry = AnchorCardRegistry()
        val keyA = playlistKey("pl_a")
        val keyB = playlistKey("pl_b")
        val sourceA = "shelf_playlist_pl_a"
        val sourceB = "shelf_playlist_pl_b"
        val painterA = ColorPainter(Color.Green)
        val painterB = ColorPainter(Color.Blue)

        val liveA = AnchorCardRegistry.LiveAnchorSource(
            coordinates = FakeLayoutCoordinates(Rect(40f, 1200f, 440f, 1600f)),
            cornerRadiusDp = 12f,
            isHeroCard = true,
            hasEditorialBridge = false,
            sourceId = sourceA,
        )
        val liveB = AnchorCardRegistry.LiveAnchorSource(
            coordinates = FakeLayoutCoordinates(Rect(480f, 1200f, 880f, 1600f)),
            cornerRadiusDp = 12f,
            isHeroCard = true,
            hasEditorialBridge = false,
            sourceId = sourceB,
        )
        registry.registerLiveSource(keyA, liveA)
        registry.registerLiveSource(keyB, liveB)
        registry.updatePainter(keyA, painterA, sourceId = sourceA)
        registry.updatePainter(keyB, painterB, sourceId = sourceB)

        // Stale pending tap on A must be cleared when B actually begins flight.
        registry.selectSourceForNextTransition(keyA, sourceA)
        val resolvedB = registry.resolveInHost(keyB, Offset.Zero, 1080f, 2400f)!!
        registry.beginFlight(
            key = keyB,
            hasSourceBridge = true,
            isClosing = false,
            readExpandFraction = { 0.5f },
            anchorRect = resolvedB,
        )

        // Null overwrite during active flight must NOT erase B's bridge painter.
        registry.updatePainter(keyB, null, sourceId = sourceB)
        assertSame(painterB, registry.resolvePainter(keyB, sourceB))

        // Home unmounts -> A detaches; when Home remounts during B's collapse, A re-registers its
        // painter even while transitioning and subsequent open of A still has its bridge painter.
        registry.clearFlight()
        registry.unregisterLiveSource(keyA, liveA)
        registry.unregisterLiveSource(keyB, liveB)

        val closeAnchorB = registry.resolveInHost(keyB, Offset.Zero, 1080f, 2400f)!!
        registry.beginFlight(
            key = keyB,
            hasSourceBridge = true,
            isClosing = true,
            readExpandFraction = { 0.8f },
            anchorRect = closeAnchorB,
        )
        val remountedA = AnchorCardRegistry.LiveAnchorSource(
            coordinates = FakeLayoutCoordinates(Rect(40f, 1200f, 440f, 1600f)),
            cornerRadiusDp = 12f,
            isHeroCard = true,
            hasEditorialBridge = false,
            sourceId = sourceA,
        )
        registry.registerLiveSource(keyA, remountedA)
        registry.updatePainter(keyA, painterA, sourceId = sourceA)
        registry.clearFlight()

        assertSame(painterA, registry.resolvePainter(keyA, sourceA))
    }

    @Test
    fun libraryRowTracksLiveScrollAcrossRemountAndUsesMonotonicOffscreenDissolve() {
        val registry = AnchorCardRegistry()
        val key = AnchorCardKey.LibraryCategory(LibrarySubPage.ALL_ALBUMS)
        val sourceId = "library_cat_ALBUMS"
        val topChromeKey = AlbumZoomTopChromeKey("library_root")
        registry.hostOriginInRoot = Offset.Zero
        registry.hostViewportSize = Size(1080f, 2400f)
        registry.underlayPivotInRoot = Offset(540f, 1200f)
        registry.updateTopChromeBottom(topChromeKey, 300f)

        val initialRect = Rect(56f, 726f, 1024f, 872f)
        val openSource = AnchorCardRegistry.LiveAnchorSource(
            coordinates = FakeLayoutCoordinates(initialRect),
            cornerRadiusDp = 12f,
            isHeroCard = false,
            topChromeKey = topChromeKey,
            hasEditorialBridge = false,
            sourceId = sourceId,
        )
        registry.registerLiveSource(key, openSource)
        val openAnchor = registry.resolveInHost(key, Offset.Zero, 1080f, 2400f)!!
        assertEquals(sourceId, openAnchor.sourceId)

        // Open settles and Library unmounts.
        registry.beginFlight(
            key = key,
            hasSourceBridge = true,
            isClosing = false,
            readExpandFraction = { 1f },
            topChromeKey = topChromeKey,
            anchorRect = openAnchor,
        )
        registry.clearFlight()
        registry.unregisterLiveSource(key, openSource)

        // Begin collapse before Library remounts, then remount with the same stable sourceId.
        val closeAnchor = registry.resolveInHost(key, Offset.Zero, 1080f, 2400f)!!
        registry.beginFlight(
            key = key,
            hasSourceBridge = true,
            isClosing = true,
            readExpandFraction = { 0.6f },
            topChromeKey = topChromeKey,
            anchorRect = closeAnchor,
        )
        val remountedSource = AnchorCardRegistry.LiveAnchorSource(
            coordinates = FakeLayoutCoordinates(initialRect),
            cornerRadiusDp = 12f,
            isHeroCard = false,
            topChromeKey = topChromeKey,
            hasEditorialBridge = false,
            sourceId = sourceId,
        )
        registry.registerLiveSource(key, remountedSource)
        assertTrue(registry.isActiveSourceAttached)
        assertEquals(0f, registry.readSourceAlpha(key, sourceId), 1e-4f)

        // Scroll Library upward mid-collapse while underlay is depth-scaled (0.955f).
        registry.currentUnderlayScale = 0.955f
        val restingScrolledRect = Rect(56f, 220f, 1024f, 366f)
        val scaledScrolledRect = Rect(
            left = 540f + (restingScrolledRect.left - 540f) * 0.955f,
            top = 1200f + (restingScrolledRect.top - 1200f) * 0.955f,
            right = 540f + (restingScrolledRect.right - 540f) * 0.955f,
            bottom = 1200f + (restingScrolledRect.bottom - 1200f) * 0.955f,
        )
        registry.updateLiveFlightBounds(
            key = key,
            rawUnclippedInRoot = scaledScrolledRect,
            cornerRadiusDp = 12f,
            isHeroCard = false,
            topChromeKey = topChromeKey,
            hasEditorialBridge = false,
            sourceId = sourceId,
            rawVisibleInRoot = scaledScrolledRect,
        )
        val tracked = registry.resolveLiveHostRect(closeAnchor)
        assertEquals(restingScrolledRect.top, tracked.top, 1f)
        assertTrue(registry.hasActiveSourceScrolled())
        assertFalse(registry.isOffscreenDissolving)
        assertTrue(registry.shouldProxyTopChrome(topChromeKey))

        // Scroll target row completely above the viewport -> monotonic offscreen dissolve freezes
        // last valid target rect, releases source alpha, and disables top-chrome proxy.
        registry.currentUnderlayScale = 1f
        val offscreenRect = Rect(56f, -200f, 1024f, -54f)
        registry.updateLiveFlightBounds(
            key = key,
            rawUnclippedInRoot = offscreenRect,
            cornerRadiusDp = 12f,
            isHeroCard = false,
            topChromeKey = topChromeKey,
            hasEditorialBridge = false,
            sourceId = sourceId,
        )
        assertTrue(registry.isOffscreenDissolving)
        assertFalse(registry.shouldFinishCollapseImmediately)
        assertEquals(
            "Last valid target rect must stay frozen while dissolving offscreen",
            restingScrolledRect.top,
            registry.resolveLiveHostRect(closeAnchor).top,
            1f,
        )
        assertEquals(1f, registry.readSourceAlpha(key, sourceId), 1e-4f)
        assertFalse(registry.shouldProxyTopChrome(topChromeKey))

        // Scroll target row back into view while dissolving -> immediate clean handoff (no ghost).
        registry.updateLiveFlightBounds(
            key = key,
            rawUnclippedInRoot = restingScrolledRect,
            cornerRadiusDp = 12f,
            isHeroCard = false,
            topChromeKey = topChromeKey,
            hasEditorialBridge = false,
            sourceId = sourceId,
        )
        assertTrue(registry.shouldFinishCollapseImmediately)

        // Root-switch clearFlight(clearRetained = true) prunes retained keys cleanly.
        registry.clearFlight(clearRetained = true)
        assertFalse(registry.isOffscreenDissolving)
        assertFalse(registry.shouldFinishCollapseImmediately)
    }
}
