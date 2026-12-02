package com.amplayer.navidrome.ui

import androidx.compose.ui.geometry.Rect
import com.amplayer.navidrome.core.contextmenu.AmContextMenuMotionMath
import com.amplayer.navidrome.core.designsystem.fluid.FluidArtworkProcessor
import com.amplayer.navidrome.core.designsystem.theme.AmMotion
import com.amplayer.navidrome.core.designsystem.theme.AmMotionConfig
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPalette
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.ui.player.GoToPopoverMath
import com.amplayer.navidrome.ui.player.resolveGoToTargets
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerExperienceLogicTest {

    private val srv = ServerId("srv-1")

    private fun song(
        id: String,
        coverArtId: String? = "cov-$id",
        albumId: String? = "al-$id",
        albumTitle: String? = "Album $id",
        artists: List<ArtistRef> = listOf(ArtistRef("ar-$id", "Artist $id")),
    ): Song = Song(
        id = id,
        serverId = srv,
        title = "Song $id",
        albumId = albumId,
        albumTitle = albumTitle,
        displayArtist = artists.joinToString(", ") { it.name }.ifBlank { "Unknown" },
        artistId = artists.firstOrNull()?.id,
        artists = persistentListOf(*artists.toTypedArray()),
        coverArtId = coverArtId,
    )

    // -------------------------------------------------------------------------
    // 1. AmbientBitmapLruCache & Zero-Flash Ambient State Resolution
    // -------------------------------------------------------------------------

    @Test
    fun `AmbientBitmapLruCache enforces maxSize and access-order LRU eviction`() {
        val cache = AmbientBitmapLruCache<String>(maxSize = 3)
        cache.put("a", "A")
        cache.put("b", "B")
        cache.put("c", "C")
        // Touch "a" so "b" becomes the least recently used entry
        assertEquals("A", cache.get("a"))
        cache.put("d", "D")

        assertEquals(3, cache.size())
        assertNull("Oldest unused key 'b' should be evicted", cache.get("b"))
        assertEquals("A", cache.get("a"))
        assertEquals("C", cache.get("c"))
        assertEquals("D", cache.get("d"))
    }

    @Test
    fun `resolveFrameZeroAmbientState retains previous state on cold miss and resets only on null cover`() {
        val prevPalette = ArtworkPalette.DefaultStandard.copy(coverArtId = "cov-prev")
        val prevState = AmbientArtworkState(palette = prevPalette, bitmap = null)
        val cachedNewPalette = ArtworkPalette.DefaultStandard.copy(coverArtId = "cov-next")

        // Cold miss (cachedBitmap == null) MUST retain previous state so fluid background never flashes
        val coldMiss = resolveFrameZeroAmbientState(
            cacheId = "srv-1:cov-next",
            cachedPalette = cachedNewPalette,
            cachedBitmap = null,
            previousState = prevState,
            fallbackPalette = ArtworkPalette.DefaultStandard,
        )
        assertSame("Cold cache miss must retain previous AmbientArtworkState", prevState, coldMiss)

        // Null coverArtId (track genuinely has no cover) falls back cleanly
        val noCover = resolveFrameZeroAmbientState(
            cacheId = null,
            cachedPalette = null,
            cachedBitmap = null,
            previousState = prevState,
            fallbackPalette = ArtworkPalette.DefaultOled,
        )
        assertEquals(ArtworkPalette.DefaultOled, noCover.palette)
        assertNull(noCover.bitmap)

        // Initial cold launch with no previous state uses cached palette or fallback
        val firstMount = resolveFrameZeroAmbientState(
            cacheId = "srv-1:cov-next",
            cachedPalette = cachedNewPalette,
            cachedBitmap = null,
            previousState = null,
            fallbackPalette = ArtworkPalette.DefaultStandard,
        )
        assertEquals(cachedNewPalette, firstMount.palette)
    }

    // -------------------------------------------------------------------------
    // 2. Queue Artwork Pre-Warming Neighbor Selection
    // -------------------------------------------------------------------------

    @Test
    fun `selectPrewarmNeighbors prioritizes +1, -1, +2, -2 and deduplicates covers`() {
        val queue = listOf(
            song("0", coverArtId = "cov-0"),
            song("1", coverArtId = "cov-1"),
            song("2", coverArtId = "cov-curr"),
            song("3", coverArtId = "cov-next1"),
            song("4", coverArtId = "cov-next2"),
            song("5", coverArtId = "cov-far"),
        )

        val neighbors = selectPrewarmNeighbors(queue, currentIndex = 2, radius = 2)
        assertEquals(listOf("3", "1", "4", "0"), neighbors.map { it.id })
    }

    @Test
    fun `selectPrewarmNeighbors skips current cover duplicates, blank covers, and out-of-bounds`() {
        val queue = listOf(
            song("0", coverArtId = "shared-album"),
            song("1", coverArtId = "shared-album"), // same cover as current -> skipped
            song("2", coverArtId = null),           // blank -> skipped
            song("3", coverArtId = "cov-b"),
            song("4", coverArtId = "cov-b"),        // duplicate of song 3 -> skipped
        )

        val atStart = selectPrewarmNeighbors(queue, currentIndex = 0, radius = 2)
        assertTrue(atStart.isEmpty())

        val atMiddle = selectPrewarmNeighbors(queue, currentIndex = 1, radius = 2)
        assertEquals(listOf("3"), atMiddle.map { it.id })

        // Out-of-bounds currentIndex safely returns empty
        assertTrue(selectPrewarmNeighbors(queue, currentIndex = -1, radius = 2).isEmpty())
        assertTrue(selectPrewarmNeighbors(queue, currentIndex = 99, radius = 2).isEmpty())
    }

    @Test
    fun `queue prewarm picks one distinct upcoming cover and never selects previous songs`() {
        val queue = listOf(
            song("previous", coverArtId = "cov-previous"),
            song("current", coverArtId = "shared"),
            song("same-album", coverArtId = "shared"),
            song("next-album", coverArtId = "cov-next"),
            song("outside-window", coverArtId = "cov-far"),
        )
        assertEquals("next-album", selectPrewarmNeighbors(queue, 1, forwardOnly = true).firstOrNull()?.id)
        assertTrue(selectPrewarmNeighbors(queue, queue.lastIndex, forwardOnly = true).isEmpty())
    }

    // -------------------------------------------------------------------------
    // 3. Fluid Background Crossfade Blend & Modal Clock Gating
    // -------------------------------------------------------------------------

    @Test
    fun `FluidArtworkProcessor blends pixels smoothly across mid-transition skips and pauses behind modals`() {
        assertEquals(900, FluidArtworkProcessor.CROSSFADE_DURATION_MS)

        val black = IntArray(4) { 0xFF000000.toInt() }
        val white = IntArray(4) { 0xFFFFFFFF.toInt() }

        val atZero = FluidArtworkProcessor.blendPixelsArgb(black, white, 0f)
        val atHalf = FluidArtworkProcessor.blendPixelsArgb(black, white, 0.5f)
        val atOne = FluidArtworkProcessor.blendPixelsArgb(black, white, 1f)

        assertEquals(0xFF000000.toInt(), atZero[0])
        assertEquals(0xFFFFFFFF.toInt(), atOne[0])
        val midR = (atHalf[0] ushr 16) and 0xFF
        val midG = (atHalf[0] ushr 8) and 0xFF
        val midB = atHalf[0] and 0xFF
        assertTrue("Midpoint RGB should be ~128, got ($midR,$midG,$midB)", midR in 127..128 && midG in 127..128 && midB in 127..128)

        assertTrue(
            FluidArtworkProcessor.shouldRunFluidClock(
                isExpanded = true,
                isPlaying = true,
                isLifecycleStarted = true,
                motionDurationScale = 1f,
                systemAnimatorScale = 1f,
                isPowerSaveMode = false,
                isPausedByModal = false,
            ),
        )
        assertFalse(
            "Fluid clock must pause when modal/sheet/menu is open",
            FluidArtworkProcessor.shouldRunFluidClock(
                isExpanded = true,
                isPlaying = true,
                isLifecycleStarted = true,
                motionDurationScale = 1f,
                systemAnimatorScale = 1f,
                isPowerSaveMode = false,
                isPausedByModal = true,
            ),
        )
    }

    // -------------------------------------------------------------------------
    // 4. MeiloX Sheet Springs & Corner Radius Interpolation
    // -------------------------------------------------------------------------

    @Test
    fun `MeiloX sheet springs use graceful high-fps physics and scale with slowMotionFactor`() {
        assertEquals(0.96f, AmMotion.MeiloXSheetExpandSpring.dampingRatio, 1e-4f)
        assertEquals(105f, AmMotion.MeiloXSheetExpandSpring.stiffness, 1e-4f)
        assertEquals(0.0005f, AmMotion.MeiloXSheetExpandSpring.visibilityThreshold ?: -1f, 1e-6f)

        assertEquals(0.94f, AmMotion.MeiloXSheetCollapseSpring.dampingRatio, 1e-4f)
        assertEquals(105f, AmMotion.MeiloXSheetCollapseSpring.stiffness, 1e-4f)
        assertEquals(0.0005f, AmMotion.MeiloXSheetCollapseSpring.visibilityThreshold ?: -1f, 1e-6f)

        val defaultCfg = AmMotionConfig.Default
        assertEquals(105f, defaultCfg.meiloXSheetExpandSpring().stiffness, 1e-3f)
        assertEquals(0.96f, defaultCfg.meiloXSheetExpandSpring().dampingRatio, 1e-4f)
        assertEquals(105f, defaultCfg.meiloXSheetCollapseSpring().stiffness, 1e-3f)
        assertEquals(0.94f, defaultCfg.meiloXSheetCollapseSpring().dampingRatio, 1e-4f)

        // 0.5x slow-mo scales stiffness by 0.25 while preserving damping
        val halfSpeed = defaultCfg.copy(slowMotionFactor = 0.5f)
        assertEquals(26.25f, halfSpeed.meiloXSheetExpandSpring().stiffness, 1e-3f)
        assertEquals(0.96f, halfSpeed.meiloXSheetExpandSpring().dampingRatio, 1e-4f)

        // Custom Motion Lab overrides are honored
        val customLab = defaultCfg.copy(sheetExpandStiffness = 180f, sheetExpandDamping = 0.75f)
        assertEquals(180f, customLab.meiloXSheetExpandSpring().stiffness, 1e-3f)
        assertEquals(0.75f, customLab.meiloXSheetExpandSpring().dampingRatio, 1e-4f)
    }

    @Test
    fun `AmContextMenuMotionMath quantizes GPU blur cleanly and stages entrance progression`() {
        // Clears immediately when progress <= 0.005f
        assertEquals(0f, AmContextMenuMotionMath.quantizeBlurPx(0f, maxBlurPx = 42f), 1e-5f)
        assertEquals(0f, AmContextMenuMotionMath.quantizeBlurPx(0.005f, maxBlurPx = 42f), 1e-5f)
        assertEquals(0f, AmContextMenuMotionMath.quantizeBlurPx(Float.NaN, maxBlurPx = 42f), 1e-5f)

        // Quantizes to 2px discrete steps up to maxBlurPx
        val midBlur = AmContextMenuMotionMath.quantizeBlurPx(0.5f, maxBlurPx = 42f, stepPx = 2f)
        assertEquals(22f, midBlur, 1e-4f) // 21 / 2 = 10.5 -> roundToInt = 11 -> 22f
        val maxBlur = AmContextMenuMotionMath.quantizeBlurPx(1.0f, maxBlurPx = 42f, stepPx = 2f)
        assertEquals(42f, maxBlur, 1e-4f)

        // Staged entrance order: preview leads quick row which leads action list
        val p = 0.50f
        val preview = AmContextMenuMotionMath.stageProgress(
            p,
            AmContextMenuMotionMath.PREVIEW_STAGE_START,
            AmContextMenuMotionMath.PREVIEW_STAGE_END,
        )
        val quickRow = AmContextMenuMotionMath.stageProgress(
            p,
            AmContextMenuMotionMath.QUICK_ROW_STAGE_START,
            AmContextMenuMotionMath.QUICK_ROW_STAGE_END,
        )
        val actionList = AmContextMenuMotionMath.stageProgress(
            p,
            AmContextMenuMotionMath.ACTION_LIST_STAGE_START,
            AmContextMenuMotionMath.ACTION_LIST_STAGE_END,
        )
        assertTrue("Preview ($preview) should lead quickRow ($quickRow)", preview > quickRow)
        assertTrue("QuickRow ($quickRow) should lead actionList ($actionList)", quickRow > actionList)
        assertEquals(1f, AmContextMenuMotionMath.stageProgress(1f, 0.14f, 1.0f), 1e-5f)

        // Open/close durations honor slowMotionFactor
        assertEquals(400, AmContextMenuMotionMath.openDurationMs(1.0f))
        assertEquals(250, AmContextMenuMotionMath.closeDurationMs(1.0f))
        assertEquals(800, AmContextMenuMotionMath.openDurationMs(0.5f))
        assertEquals(500, AmContextMenuMotionMath.closeDurationMs(0.5f))

        // Open curve emerges swiftly and cushions gently into 1f
        val earlyOpen = AmContextMenuMotionMath.OpenEasing.transform(0.25f)
        assertTrue("Open curve should emerge swiftly (got $earlyOpen)", earlyOpen > 0.60f)
        assertEquals(1f, AmContextMenuMotionMath.OpenEasing.transform(1f), 1e-4f)
    }

    @Test
    fun `containerCornerRadiusPx morphs smoothly from capsule to display bezel and settles to 0f`() {
        assertEquals(52f, PlayerSheetMotionMath.containerCornerRadiusPx(52f, 84f, 0f), 1e-4f)
        assertEquals(68f, PlayerSheetMotionMath.containerCornerRadiusPx(52f, 84f, 0.5f), 1e-4f)
        assertTrue(PlayerSheetMotionMath.containerCornerRadiusPx(52f, 84f, 0.99f) > 80f)
        assertEquals(0f, PlayerSheetMotionMath.containerCornerRadiusPx(52f, 84f, 0.996f), 1e-4f)
        assertEquals(0f, PlayerSheetMotionMath.containerCornerRadiusPx(52f, 84f, 1f), 1e-4f)
    }

    // -------------------------------------------------------------------------
    // 5. Go-To Sheet Target Resolution
    // -------------------------------------------------------------------------

    @Test
    fun `resolveGoToTargets resolves album and deduplicated multi-artist entries cleanly`() {
        val multi = song(
            id = "m1",
            albumId = "al-99",
            albumTitle = "Velvet Horizons",
            artists = listOf(
                ArtistRef("ar-1", "Aurora"),
                ArtistRef("ar-2", "Noctis"),
                ArtistRef("ar-1", "Aurora"), // duplicate id should be collapsed
            ),
        )
        val targets = resolveGoToTargets(multi)
        assertTrue(targets.hasAnyTarget)
        assertTrue(targets.hasAlbum)
        assertTrue(targets.hasArtists)
        assertEquals("al-99", targets.albumId)
        assertEquals("Velvet Horizons", targets.albumTitle)
        assertEquals(listOf("ar-1", "ar-2"), targets.artists.map { it.id })

        val albumOnly = song(id = "a1", albumId = "al-1", albumTitle = "Solo Album", artists = emptyList())
        val albumOnlyTargets = resolveGoToTargets(albumOnly)
        assertTrue(albumOnlyTargets.hasAlbum)
        assertFalse(albumOnlyTargets.hasArtists)
        assertTrue(albumOnlyTargets.hasAnyTarget)

        val emptySong = song(id = "e1", albumId = "  ", albumTitle = "", artists = emptyList())
        val emptyTargets = resolveGoToTargets(emptySong)
        assertFalse(emptyTargets.hasAlbum)
        assertFalse(emptyTargets.hasArtists)
        assertFalse(emptyTargets.hasAnyTarget)
        assertFalse(resolveGoToTargets(null).hasAnyTarget)
    }

    @Test
    fun `GoToPopoverMath anchors above controls title, flips below compact header, and clamps margins`() {
        // Standard Controls view: title/artist row sits near y=1320 -> popover anchors cleanly ABOVE
        val controlsPlacement = GoToPopoverMath.computePlacement(
            anchorBoundsInContainer = Rect(left = 78f, top = 1320f, right = 740f, bottom = 1440f),
            popoverWidthPx = 650f,
            popoverHeightPx = 310f,
            containerWidthPx = 1080f,
            containerHeightPx = 2400f,
            edgeMarginPx = 48f,
            gapPx = 24f,
            topSafeInsetPx = 132f,
            bottomSafeInsetPx = 144f,
        )
        assertTrue(controlsPlacement.placedAbove)
        assertEquals(78f, controlsPlacement.offsetX, 1e-4f)
        assertEquals(1320f - 24f - 310f, controlsPlacement.offsetY, 1e-4f)

        // Compact header in Lyrics/Queue: title/artist sits near top (y=160) -> flips smoothly BELOW
        val compactPlacement = GoToPopoverMath.computePlacement(
            anchorBoundsInContainer = Rect(left = 240f, top = 160f, right = 800f, bottom = 280f),
            popoverWidthPx = 650f,
            popoverHeightPx = 310f,
            containerWidthPx = 1080f,
            containerHeightPx = 2400f,
            edgeMarginPx = 48f,
            gapPx = 24f,
            topSafeInsetPx = 132f,
            bottomSafeInsetPx = 144f,
        )
        assertFalse(compactPlacement.placedAbove)
        assertEquals(240f, compactPlacement.offsetX, 1e-4f)
        assertEquals(280f + 24f, compactPlacement.offsetY, 1e-4f)

        // Near right edge: clamps horizontally inside edgeMarginPx
        val clampedPlacement = GoToPopoverMath.computePlacement(
            anchorBoundsInContainer = Rect(left = 860f, top = 1320f, right = 1040f, bottom = 1440f),
            popoverWidthPx = 650f,
            popoverHeightPx = 310f,
            containerWidthPx = 1080f,
            containerHeightPx = 2400f,
            edgeMarginPx = 48f,
            gapPx = 24f,
            topSafeInsetPx = 132f,
            bottomSafeInsetPx = 144f,
        )
        assertEquals(1080f - 650f - 48f, clampedPlacement.offsetX, 1e-4f)

        // Simultaneous transition timing constants
        assertEquals(240, GoToPopoverMath.OPEN_DURATION_MS)
        assertEquals(115, GoToPopoverMath.NAV_QUICK_FADE_DURATION_MS)
        assertEquals(250L, GoToPopoverMath.ROUTE_PUSH_OVERLAP_DELAY_MS)
    }
}
