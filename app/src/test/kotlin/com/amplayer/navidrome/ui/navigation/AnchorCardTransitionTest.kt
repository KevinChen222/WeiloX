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
}
