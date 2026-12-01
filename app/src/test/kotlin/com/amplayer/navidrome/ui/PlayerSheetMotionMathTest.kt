package com.amplayer.navidrome.ui

import androidx.compose.ui.geometry.Rect
import com.amplayer.navidrome.core.designsystem.motion.AmJellyPhysics
import com.amplayer.navidrome.core.miniplayer.MiniPlayerMorphDirection
import com.amplayer.navidrome.core.miniplayer.MiniPlayerMorphEngine
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.ui.player.SUBVIEW_TRANSITION_DAMPING
import com.amplayer.navidrome.ui.player.SUBVIEW_TRANSITION_STIFFNESS
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerSheetMotionMathTest {

    @Test
    fun `easeInCubic satisfies boundary, clamping, convexity, and monotonicity`() {
        assertEquals(0f, PlayerSheetMotionMath.easeInCubic(-0.5f), 1e-5f)
        assertEquals(0f, PlayerSheetMotionMath.easeInCubic(0f), 1e-5f)
        assertEquals(0.125f, PlayerSheetMotionMath.easeInCubic(0.5f), 1e-5f)
        assertEquals(1f, PlayerSheetMotionMath.easeInCubic(1f), 1e-5f)
        assertEquals(1f, PlayerSheetMotionMath.easeInCubic(1.5f), 1e-5f)

        var prev = -1f
        for (i in 0..100) {
            val t = i / 100f
            val y = PlayerSheetMotionMath.easeInCubic(t)
            assertTrue("easeInCubic($t) must be in [0, 1]", y in 0f..1f)
            assertTrue("easeInCubic must be strictly increasing at $t", y > prev)
            assertTrue("easeInCubic($t) must stay <= t", y <= t + 1e-5f)
            prev = y
        }
    }

    @Test
    fun `easeOutCubic satisfies boundary, clamping, concavity, symmetry, and monotonicity`() {
        assertEquals(0f, PlayerSheetMotionMath.easeOutCubic(-0.5f), 1e-5f)
        assertEquals(0f, PlayerSheetMotionMath.easeOutCubic(0f), 1e-5f)
        assertEquals(0.875f, PlayerSheetMotionMath.easeOutCubic(0.5f), 1e-5f)
        assertEquals(1f, PlayerSheetMotionMath.easeOutCubic(1f), 1e-5f)
        assertEquals(1f, PlayerSheetMotionMath.easeOutCubic(1.5f), 1e-5f)

        var prev = -1f
        for (i in 0..100) {
            val t = i / 100f
            val y = PlayerSheetMotionMath.easeOutCubic(t)
            assertTrue("easeOutCubic($t) must be in [0, 1]", y in 0f..1f)
            assertTrue("easeOutCubic must be strictly increasing at $t", y > prev)
            assertTrue("easeOutCubic($t) must stay >= t", y >= t - 1e-5f)
            assertEquals(1f - PlayerSheetMotionMath.easeInCubic(1f - t), y, 1e-5f)
            prev = y
        }
    }

    @Test
    fun `miniChromeAlpha fades monotonically from 1f at 0f to 0f by 0_28f`() {
        assertEquals(1f, PlayerSheetMotionMath.miniChromeAlpha(-0.2f), 1e-5f)
        assertEquals(1f, PlayerSheetMotionMath.miniChromeAlpha(0f), 1e-5f)
        assertEquals(0.5f, PlayerSheetMotionMath.miniChromeAlpha(0.14f), 1e-4f)
        assertEquals(0f, PlayerSheetMotionMath.miniChromeAlpha(0.28f), 1e-5f)
        assertEquals(0f, PlayerSheetMotionMath.miniChromeAlpha(0.80f), 1e-5f)
        assertEquals(0f, PlayerSheetMotionMath.miniChromeAlpha(1f), 1e-5f)
        assertEquals(0f, PlayerSheetMotionMath.miniChromeAlpha(1.2f), 1e-5f)

        var prev = 2f
        for (i in 0..100) {
            val p = i / 100f
            val alpha = PlayerSheetMotionMath.miniChromeAlpha(p)
            assertTrue("miniChromeAlpha($p) in [0, 1]", alpha in 0f..1f)
            assertTrue("miniChromeAlpha must be monotonically non-increasing at $p", alpha <= prev + 1e-6f)
            if (p in 0.01f..0.28f) {
                assertTrue("miniChromeAlpha must strictly decrease on (0, 0.28] at $p", alpha < prev)
            }
            prev = alpha
        }
    }

    @Test
    fun `backgroundAlpha rises monotonically from 0f at 0f to 1f by 0_99f`() {
        assertEquals(0f, PlayerSheetMotionMath.backgroundAlpha(-0.2f), 1e-5f)
        assertEquals(0f, PlayerSheetMotionMath.backgroundAlpha(0f), 1e-5f)
        assertEquals(0.125f, PlayerSheetMotionMath.backgroundAlpha(0.495f), 1e-4f)
        assertEquals(1f, PlayerSheetMotionMath.backgroundAlpha(0.99f), 1e-5f)
        assertEquals(1f, PlayerSheetMotionMath.backgroundAlpha(1f), 1e-5f)
        assertEquals(1f, PlayerSheetMotionMath.backgroundAlpha(1.2f), 1e-5f)

        var prev = -1f
        for (i in 0..100) {
            val p = i / 100f
            val alpha = PlayerSheetMotionMath.backgroundAlpha(p)
            assertTrue("backgroundAlpha($p) in [0, 1]", alpha in 0f..1f)
            assertTrue("backgroundAlpha must be monotonically non-decreasing at $p", alpha >= prev - 1e-6f)
            if (p in 0.01f..0.99f) {
                assertTrue("backgroundAlpha must strictly increase on (0, 0.99] at $p", alpha > prev)
            }
            prev = alpha
        }
    }

    @Test
    fun `contentAlpha stays 0f until 0_30f and rises monotonically to 1f by 0_90f`() {
        assertEquals(0f, PlayerSheetMotionMath.contentAlpha(-0.1f), 1e-5f)
        assertEquals(0f, PlayerSheetMotionMath.contentAlpha(0f), 1e-5f)
        assertEquals(0f, PlayerSheetMotionMath.contentAlpha(0.30f), 1e-5f)
        assertEquals(0.125f, PlayerSheetMotionMath.contentAlpha(0.60f), 1e-5f)
        assertEquals(1f, PlayerSheetMotionMath.contentAlpha(0.90f), 1e-5f)
        assertEquals(1f, PlayerSheetMotionMath.contentAlpha(1f), 1e-5f)
        assertEquals(1f, PlayerSheetMotionMath.contentAlpha(1.3f), 1e-5f)

        var prev = -1f
        for (i in 0..100) {
            val p = i / 100f
            val alpha = PlayerSheetMotionMath.contentAlpha(p)
            assertTrue("contentAlpha($p) in [0, 1]", alpha in 0f..1f)
            assertTrue("contentAlpha must be monotonically non-decreasing at $p", alpha >= prev - 1e-6f)
            if (p in 0.31f..0.90f) {
                assertTrue("contentAlpha must strictly increase on (0.30, 0.90] at $p", alpha > prev)
            }
            prev = alpha
        }
    }

    @Test
    fun `artworkCenterProgress traces a distinctly nonlinear monotonic curved arc from (0,0) to (1,1)`() {
        val (xStart, yStart) = PlayerSheetMotionMath.artworkCenterProgress(0f)
        assertEquals(0f, xStart, 1e-5f)
        assertEquals(0f, yStart, 1e-5f)

        val (xEnd, yEnd) = PlayerSheetMotionMath.artworkCenterProgress(1f)
        assertEquals(1f, xEnd, 1e-5f)
        assertEquals(1f, yEnd, 1e-5f)

        // Clamping out-of-range progress
        assertEquals(0f to 0f, PlayerSheetMotionMath.artworkCenterProgress(-0.5f))
        assertEquals(1f to 1f, PlayerSheetMotionMath.artworkCenterProgress(1.5f))

        // Distinct nonlinear arc: X eases out gracefully early while Y accelerates into an S-curve
        val (xQuarter, yQuarter) = PlayerSheetMotionMath.artworkCenterProgress(0.25f)
        assertTrue("Quarter X ($xQuarter) eases out ahead of Y ($yQuarter)", xQuarter - yQuarter > 0.15f)

        val (xMid, yMid) = PlayerSheetMotionMath.artworkCenterProgress(0.5f)
        assertTrue("Midpoint X ($xMid) leads linear 0.5 for organic horizontal sweep", xMid > 0.60f)
        assertTrue("Midpoint Y ($yMid) lags slightly behind 0.5 for S-curve lift", yMid < 0.46f)
        assertTrue("Midpoint arc separation ($xMid vs $yMid) must be clearly curved", xMid - yMid > 0.20f)

        var prevX = -1f
        var prevY = -1f
        for (i in 0..100) {
            val p = i / 100f
            val (x, y) = PlayerSheetMotionMath.artworkCenterProgress(p)
            assertTrue("x($p) in [0, 1]", x in 0f..1f)
            assertTrue("y($p) in [0, 1]", y in 0f..1f)
            assertTrue("x must strictly increase at $p", x > prevX)
            assertTrue("y must strictly increase at $p", y > prevY)
            prevX = x
            prevY = y
        }
    }

    @Test
    fun `artworkScaleProgress blooms organically with non-uniform easing from 0f to 1f`() {
        assertEquals(0f, PlayerSheetMotionMath.artworkScaleProgress(-0.2f), 1e-5f)
        assertEquals(0f, PlayerSheetMotionMath.artworkScaleProgress(0f), 1e-5f)
        assertEquals(1f, PlayerSheetMotionMath.artworkScaleProgress(1f), 1e-5f)
        assertEquals(1f, PlayerSheetMotionMath.artworkScaleProgress(1.4f), 1e-5f)

        // Soft initial lift prevents cover size pop right at drag start
        val earlyScale = PlayerSheetMotionMath.artworkScaleProgress(0.05f)
        assertTrue("Early scale ($earlyScale) starts below linear 0.05", earlyScale in 0.02f..0.049f)

        // Non-uniform buoyant mid-flight bloom ahead of linear 0.5
        val midScale = PlayerSheetMotionMath.artworkScaleProgress(0.5f)
        assertTrue("Mid scale ($midScale) blooms organically above 0.55", midScale in 0.55f..0.65f)

        var prev = -1f
        for (i in 0..100) {
            val p = i / 100f
            val s = PlayerSheetMotionMath.artworkScaleProgress(p)
            assertTrue("scale($p) in [0, 1]", s in 0f..1f)
            assertTrue("scale must strictly increase at $p", s > prev)
            prev = s
        }
    }

    @Test
    fun `artwork handoff bands overlap cleanly at both expand-completion and collapse-completion`() {
        assertEquals(0.990f, PlayerSheetMotionMath.HERO_ARTWORK_REVEAL_PROGRESS, 1e-5f)
        assertEquals(0.996f, PlayerSheetMotionMath.SHARED_ARTWORK_HANDOFF_PROGRESS, 1e-5f)
        assertEquals(0.001f, PlayerSheetMotionMath.SHARED_ARTWORK_HIDE_LOW_PROGRESS, 1e-5f)
        assertEquals(0.003f, PlayerSheetMotionMath.MINI_ARTWORK_REVEAL_PROGRESS, 1e-5f)

        // At rest collapsed (p = 0f, not dragging): shared cover hidden, hero hidden
        assertFalse(PlayerSheetMotionMath.isSharedArtworkVisible(0f, isDragging = false))
        assertFalse(PlayerSheetMotionMath.isHeroArtworkVisible(0f, hideForSubViewMorph = false))

        // Drag start at p = 0f: shared cover immediately appears on top of MiniPlayer cover
        assertTrue(PlayerSheetMotionMath.isSharedArtworkVisible(0f, isDragging = true))

        // Collapse-completion overlap band (0.001f < p <= 0.003f): MiniPlayer cover is visible
        // underneath (p <= 0.003f) while shared cover is still visible on top -> zero blank frame
        assertTrue(PlayerSheetMotionMath.isSharedArtworkVisible(0.002f, isDragging = false))
        assertTrue(PlayerSheetMotionMath.isSharedArtworkVisible(0.003f, isDragging = false))
        assertFalse(PlayerSheetMotionMath.isSharedArtworkVisible(0.001f, isDragging = false))

        // Mid-flight: strictly shared cover only
        assertTrue(PlayerSheetMotionMath.isSharedArtworkVisible(0.5f, isDragging = false))
        assertFalse(PlayerSheetMotionMath.isHeroArtworkVisible(0.5f, hideForSubViewMorph = false))
        assertFalse(PlayerSheetMotionMath.isHeroArtworkVisible(0.989f, hideForSubViewMorph = false))

        // Expand-completion overlap band (0.990f <= p < 0.996f): Hero cover is already visible
        // underneath before shared cover hides -> zero blank frame
        for (p in listOf(0.990f, 0.993f, 0.995f)) {
            assertTrue("Hero must be painted underneath at p=$p", PlayerSheetMotionMath.isHeroArtworkVisible(p, hideForSubViewMorph = false))
            assertTrue("Shared cover must stay painted on top at p=$p", PlayerSheetMotionMath.isSharedArtworkVisible(p, isDragging = false))
        }

        // Settled expanded (p >= 0.996f): strictly Hero cover only
        assertFalse(PlayerSheetMotionMath.isSharedArtworkVisible(0.996f, isDragging = false))
        assertTrue(PlayerSheetMotionMath.isHeroArtworkVisible(0.996f, hideForSubViewMorph = false))
        assertTrue(PlayerSheetMotionMath.isHeroArtworkVisible(1f, hideForSubViewMorph = false))
        assertFalse(PlayerSheetMotionMath.isHeroArtworkVisible(1f, hideForSubViewMorph = true))
    }

    @Test
    fun `shouldExpandAfterDrag makes downward collapse effortless and keeps upward expand responsive`() {
        assertEquals(0.88f, PlayerSheetMotionMath.EXPANDED_KEEP_THRESHOLD, 1e-5f)
        assertEquals(0.14f, PlayerSheetMotionMath.COLLAPSED_EXPAND_THRESHOLD, 1e-5f)
        assertEquals(260f, PlayerSheetMotionMath.SETTLE_VELOCITY_THRESHOLD_DP, 1e-5f)

        val velocityThreshold = 780f // e.g., 260dp at 3x density

        // Dragging down from expanded: ~13% downward drag (p = 0.87) collapses effortlessly
        assertFalse(
            PlayerSheetMotionMath.shouldExpandAfterDrag(
                progress = 0.87f,
                dragStartedExpanded = true,
                velocityYPxPerSec = 0f,
                velocityThresholdPxPerSec = velocityThreshold,
            ),
        )
        assertFalse(
            PlayerSheetMotionMath.shouldExpandAfterDrag(
                progress = 0.88f,
                dragStartedExpanded = true,
                velocityYPxPerSec = 0f,
                velocityThresholdPxPerSec = velocityThreshold,
            ),
        )
        // Tiny accidental 6% tug (p = 0.94, no flick) stays expanded
        assertTrue(
            PlayerSheetMotionMath.shouldExpandAfterDrag(
                progress = 0.94f,
                dragStartedExpanded = true,
                velocityYPxPerSec = 0f,
                velocityThresholdPxPerSec = velocityThreshold,
            ),
        )
        // Smooth downward flick collapses even at high progress (p = 0.96)
        assertFalse(
            PlayerSheetMotionMath.shouldExpandAfterDrag(
                progress = 0.96f,
                dragStartedExpanded = true,
                velocityYPxPerSec = velocityThreshold,
                velocityThresholdPxPerSec = velocityThreshold,
            ),
        )

        // Dragging up from MiniPlayer: >14% upward drag expands responsively
        assertTrue(
            PlayerSheetMotionMath.shouldExpandAfterDrag(
                progress = 0.15f,
                dragStartedExpanded = false,
                velocityYPxPerSec = 0f,
                velocityThresholdPxPerSec = velocityThreshold,
            ),
        )
        // Small 10% nudge from MiniPlayer settles back collapsed
        assertFalse(
            PlayerSheetMotionMath.shouldExpandAfterDrag(
                progress = 0.10f,
                dragStartedExpanded = false,
                velocityYPxPerSec = 0f,
                velocityThresholdPxPerSec = velocityThreshold,
            ),
        )
        // Crisp upward flick from MiniPlayer expands even at low progress
        assertTrue(
            PlayerSheetMotionMath.shouldExpandAfterDrag(
                progress = 0.04f,
                dragStartedExpanded = false,
                velocityYPxPerSec = -velocityThreshold,
                velocityThresholdPxPerSec = velocityThreshold,
            ),
        )
    }

    @Test
    fun `resolveSharedArtworkTarget anchors to compact header in Lyrics or Queue and never falls back to giant hero`() {
        val heroRect = Rect(left = 80f, top = 280f, right = 1000f, bottom = 1200f)
        val compactRect = Rect(left = 60f, top = 140f, right = 234f, bottom = 314f)

        // Portrait Lyrics/Queue with measured compact bounds -> morphs strictly to 58dp compact header
        val compactPlaying = PlayerSheetMotionMath.resolveSharedArtworkTarget(
            useCompactArtworkAnchor = true,
            compactArtworkBounds = compactRect,
            resolvedHeroRect = heroRect,
            isPlaying = true,
        )
        assertNotNull(compactPlaying)
        assertEquals(compactRect, compactPlaying!!.rect)
        assertEquals(1.0f, compactPlaying.settledScale, 1e-5f)
        assertEquals(8f, compactPlaying.settledVisualCornerDp, 1e-5f)

        // Even when paused in Lyrics/Queue, compact header thumbnail stays unscaled (1.0f, 8dp corners)
        val compactPaused = PlayerSheetMotionMath.resolveSharedArtworkTarget(
            useCompactArtworkAnchor = true,
            compactArtworkBounds = compactRect,
            resolvedHeroRect = heroRect,
            isPlaying = false,
        )
        assertNotNull(compactPaused)
        assertEquals(compactRect, compactPaused!!.rect)
        assertEquals(1.0f, compactPaused.settledScale, 1e-5f)
        assertEquals(8f, compactPaused.settledVisualCornerDp, 1e-5f)

        // Portrait Lyrics/Queue BEFORE compact bounds arrive -> MUST return null (hide shared cover),
        // NEVER fall back to giant center hero cover on top of lyrics!
        val compactMissing = PlayerSheetMotionMath.resolveSharedArtworkTarget(
            useCompactArtworkAnchor = true,
            compactArtworkBounds = null,
            resolvedHeroRect = heroRect,
            isPlaying = true,
        )
        assertNull("Missing compact bounds must hide shared artwork instead of using giant hero rect", compactMissing)

        // Standard Controls view -> anchors to hero rect with play/pause breath scale & corners
        val heroPlaying = PlayerSheetMotionMath.resolveSharedArtworkTarget(
            useCompactArtworkAnchor = false,
            compactArtworkBounds = compactRect,
            resolvedHeroRect = heroRect,
            isPlaying = true,
        )
        assertNotNull(heroPlaying)
        assertEquals(heroRect, heroPlaying!!.rect)
        assertEquals(1.0f, heroPlaying.settledScale, 1e-5f)
        assertEquals(12f, heroPlaying.settledVisualCornerDp, 1e-5f)

        val heroPaused = PlayerSheetMotionMath.resolveSharedArtworkTarget(
            useCompactArtworkAnchor = false,
            compactArtworkBounds = compactRect,
            resolvedHeroRect = heroRect,
            isPlaying = false,
        )
        assertNotNull(heroPaused)
        assertEquals(heroRect, heroPaused!!.rect)
        assertEquals(0.78f, heroPaused.settledScale, 1e-5f)
        assertEquals(12f * 0.78f, heroPaused.settledVisualCornerDp, 1e-5f)
    }

    @Test
    fun `NowPlaying subview transition spring uses calm Apple Music cadence`() {
        assertEquals(0.94f, SUBVIEW_TRANSITION_DAMPING, 1e-5f)
        assertEquals(210f, SUBVIEW_TRANSITION_STIFFNESS, 1e-5f)
    }

    @Test
    fun `pull-to-refresh preserves existing Home hero albums across Stage 1 and unchanged Stage 2`() {
        val server = ServerId("srv-refresh")
        fun album(id: String) = Album(
            id = id,
            serverId = server,
            title = "Album $id",
            displayArtist = "Artist $id",
            coverArtId = "cov-$id",
        )

        val newest = persistentListOf(album("n1"), album("n2"))
        val recent = persistentListOf(album("r1"))
        val frequent = persistentListOf(album("f1"), album("f2"))
        val starred = persistentListOf(album("s1"))
        val random = persistentListOf(album("x1"))

        val initial = M1LibraryViewModel.mergeStage2ListenNow(
            current = M1LibraryViewModel.mergeStage1ListenNow(
                current = ListenNowSectionsState(),
                newest = newest,
                recent = recent,
            ),
            newest = newest,
            recent = recent,
            frequent = frequent,
            starred = starred,
            random = random,
        )
        assertEquals(listOf("f1", "f2", "n1", "n2", "r1"), initial.heroAlbums.map { it.id })

        // Pull-to-refresh Stage 1 MUST NOT overwrite heroAlbums with newest + recent
        val refreshStage1 = M1LibraryViewModel.mergeStage1ListenNow(
            current = initial,
            newest = newest,
            recent = recent,
        )
        assertSame(initial, refreshStage1)
        assertEquals(listOf("f1", "f2", "n1", "n2", "r1"), refreshStage1.heroAlbums.map { it.id })

        // Pull-to-refresh Stage 2 with identical hero IDs keeps the exact heroAlbums instance
        val refreshStage2 = M1LibraryViewModel.mergeStage2ListenNow(
            current = refreshStage1,
            newest = newest,
            recent = recent,
            frequent = frequent,
            starred = starred,
            random = random,
        )
        assertSame(initial, refreshStage2)

        // Transient empty network response in Stage 2 preserves existing heroAlbums
        val emptyStage2 = M1LibraryViewModel.mergeStage2ListenNow(
            current = refreshStage1,
            newest = persistentListOf(),
            recent = persistentListOf(),
            frequent = persistentListOf(),
            starred = persistentListOf(),
            random = persistentListOf(),
        )
        assertSame(initial.heroAlbums, emptyStage2.heroAlbums)
    }

    @Test
    fun `MiniPlayerMorphEngine collapse from compact lyrics anchor stays strictly inside shrinking container`() {
        val dp = 3f
        val fullRect = Rect(0f, 0f, 1080f, 2400f)
        val miniContainerRect = Rect(16f * dp, 2400f - 118f * dp, 1080f - 16f * dp, 2400f - 70f * dp)
        val miniArtworkRect = Rect(
            left = miniContainerRect.left + 8f * dp,
            top = miniContainerRect.top + 6f * dp,
            right = miniContainerRect.left + 44f * dp,
            bottom = miniContainerRect.top + 42f * dp,
        )
        val compactLyricsRect = Rect(
            left = 20f * dp,
            top = 56f * dp,
            right = 78f * dp,
            bottom = 114f * dp,
        )

        val profiles = MiniPlayerMorphEngine.selectCollapseProfiles(
            startProgress = 1f,
            initialVerticalVelocity = 0f,
        )
        val rawSeries = AmJellyPhysics.simulateSpringTrajectory(
            start = 1f,
            target = 0f,
            profile = profiles.vertical,
            durationSeconds = 0.8f,
            fps = 120,
        )

        for (i in rawSeries.indices) {
            val frame = MiniPlayerMorphEngine.computeFrame(
                rawProgress = rawSeries[i],
                direction = MiniPlayerMorphDirection.COLLAPSING,
                miniContainerRect = miniContainerRect,
                miniArtworkRect = miniArtworkRect,
                fullContainerRect = fullRect,
                targetArtworkRect = compactLyricsRect,
                miniCornerRadiusPx = miniContainerRect.height * 0.5f,
                screenCornerRadiusPx = 38f * dp,
                targetArtworkScale = 1f,
                targetArtworkCornerDp = 8f,
                densityPxPerDp = dp,
                isDragging = false,
                useCompactArtworkAnchor = true,
            )
            assertTrue(
                "Lyrics compact pull-down frame $i exceeded container top!",
                frame.artworkRect.top >= frame.containerRect.top - 0.5f,
            )
            assertTrue(
                "Lyrics compact pull-down frame $i exceeded container bottom!",
                frame.artworkRect.bottom <= frame.containerRect.bottom + 0.5f,
            )
            assertTrue(
                "Lyrics compact pull-down must never blow up to giant Hero width!",
                frame.artworkRect.width <= compactLyricsRect.width + 1f,
            )
        }
    }
}
