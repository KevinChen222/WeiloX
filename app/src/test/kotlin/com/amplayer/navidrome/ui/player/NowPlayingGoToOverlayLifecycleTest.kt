package com.amplayer.navidrome.ui.player

import androidx.compose.ui.geometry.Rect
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPalette
import com.amplayer.navidrome.core.lyrics.ui.LyricsUiState
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.hygiene.KotlinHygieneScanner
import com.amplayer.navidrome.ui.AmbientArtworkState
import java.io.File
import kotlinx.collections.immutable.persistentSetOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NowPlayingGoToOverlayLifecycleTest {

    @Test
    fun `resolveNowPlayingGoToAnchorRect honors explicit non-empty bounds and header fallback chain`() {
        val controlsRect = Rect(left = 20f, top = 600f, right = 300f, bottom = 660f)
        val compactRect = Rect(left = 20f, top = 80f, right = 260f, bottom = 140f)
        val explicitRect = Rect(left = 40f, top = 120f, right = 240f, bottom = 180f)

        val compactState = NowPlayingGoToOverlayState(
            showGoToSheet = true,
            openedFromCompactHeader = true,
            controlsAnchorRect = controlsRect,
            compactAnchorRect = compactRect,
        )
        // Explicit non-empty gesture bounds win over stored anchor rects.
        assertEquals(
            explicitRect,
            resolveNowPlayingGoToAnchorRect(state = compactState, explicitBounds = explicitRect),
        )
        // Explicit empty Rect.Zero falls back to compact header anchor.
        assertEquals(
            compactRect,
            resolveNowPlayingGoToAnchorRect(state = compactState, explicitBounds = Rect.Zero),
        )
        // Without explicit bounds, compact header uses compactAnchorRect when available.
        assertEquals(compactRect, resolveNowPlayingGoToAnchorRect(state = compactState))
        // Compact header falls back to controlsAnchorRect when compactAnchorRect is null.
        assertEquals(
            controlsRect,
            resolveNowPlayingGoToAnchorRect(state = compactState.copy(compactAnchorRect = null)),
        )
        // Controls trigger always uses controlsAnchorRect (never compactAnchorRect).
        val controlsState = compactState.copy(openedFromCompactHeader = false)
        assertEquals(controlsRect, resolveNowPlayingGoToAnchorRect(state = controlsState))
        assertNull(
            resolveNowPlayingGoToAnchorRect(
                state = controlsState.copy(controlsAnchorRect = null),
                explicitBounds = Rect.Zero,
            ),
        )
    }

    @Test
    fun `resolveNowPlayingGoToAnchorId returns canonical anchor id for compact and controls triggers`() {
        assertEquals(
            NOW_PLAYING_COMPACT_GOTO_ANCHOR_ID,
            resolveNowPlayingGoToAnchorId(openedFromCompactHeader = true),
        )
        assertEquals(
            NOW_PLAYING_CONTROLS_GOTO_ANCHOR_ID,
            resolveNowPlayingGoToAnchorId(openedFromCompactHeader = false),
        )
    }

    @Test
    fun `GoTo and menu state and callback holders preserve defaults and copy equality`() {
        val song = Song(
            id = "song-1",
            serverId = ServerId("srv-1"),
            title = "Track One",
            displayArtist = "Artist",
            albumTitle = "Album",
            albumId = "alb-1",
            durationMs = 210_000L,
        )
        val goTo1 = NowPlayingGoToOverlayState(
            showGoToSheet = false,
            openedFromCompactHeader = false,
            controlsAnchorRect = Rect(10f, 20f, 110f, 60f),
            compactAnchorRect = null,
        )
        assertEquals(goTo1, goTo1.copy())
        assertEquals(goTo1.hashCode(), goTo1.copy().hashCode())
        assertNotEquals(goTo1, goTo1.copy(showGoToSheet = true))

        val context1 = NowPlayingMenuContextState(
            currentSong = song,
            lyricsState = LyricsUiState(song = song),
            ambient = AmbientArtworkState(palette = ArtworkPalette.DefaultStandard),
            downloadedSongIds = persistentSetOf("song-1"),
            isLyricsMode = true,
            activeLyricsLineIndex = 3,
        )
        assertEquals(context1, context1.copy())
        assertEquals(context1.hashCode(), context1.copy().hashCode())
        assertNotEquals(context1, context1.copy(activeLyricsLineIndex = 4))

        val noopUnit: () -> Unit = {}
        val noopBool: (Boolean) -> Unit = {}
        val noopNullableInt: (Int?) -> Unit = {}
        val noopFallback: (Rect?, Boolean) -> Unit = { _, _ -> }
        val noopCanRate: (Song) -> Boolean = { false }
        val callbacksDefault = NowPlayingMenuCallbacks(
            onCollapse = noopUnit,
            onNavigatingGoToCollapseChanged = noopBool,
            onLyricsControlsInteraction = noopUnit,
            onOpenLyricsControlsSheet = noopUnit,
            onOpenShareSheet = noopNullableInt,
            onDismissGoToSheet = noopUnit,
            onShowGoToSheetFallback = noopFallback,
        )
        assertFalse(callbacksDefault.canRateSong(song))
        assertNull(callbacksDefault.onOpenRatingPopover)

        val callbacksExplicit = callbacksDefault.copy(canRateSong = noopCanRate)
        assertEquals(callbacksExplicit, callbacksExplicit.copy())
        assertEquals(callbacksExplicit.hashCode(), callbacksExplicit.copy().hashCode())
        assertNotEquals(callbacksExplicit, callbacksExplicit.copy(onOpenRatingPopover = {}))
    }

    @Test
    fun `rememberNowPlayingMenuHandlers has 7 params with explicit expandProgress and NowPlayingModalOverlays has 40`() {
        val repoRoot = KotlinHygieneScanner.resolveRepoRoot()
        val overlaysFile = File(
            repoRoot,
            "app/src/main/kotlin/com/amplayer/navidrome/ui/player/NowPlayingOverlaysAndMenus.kt",
        )
        val modelsFile = File(
            repoRoot,
            "app/src/main/kotlin/com/amplayer/navidrome/ui/player/NowPlayingOverlayModels.kt",
        )
        val strippedOverlays = KotlinHygieneScanner.stripCommentsAndStrings(overlaysFile.readText())
        val composables = KotlinHygieneScanner.parseComposableFunctions(
            relativePath = "app/src/main/kotlin/com/amplayer/navidrome/ui/player/NowPlayingOverlaysAndMenus.kt",
            stripped = strippedOverlays,
        )

        val menuHandlersInfo = composables.single { it.functionName == "rememberNowPlayingMenuHandlers" }
        assertTrue(
            "rememberNowPlayingMenuHandlers must have <= 15 params, found ${menuHandlersInfo.paramCount}",
            menuHandlersInfo.paramCount <= 15,
        )
        assertEquals(7, menuHandlersInfo.paramCount)

        val modalOverlaysInfo = composables.single { it.functionName == "NowPlayingModalOverlays" }
        assertTrue(
            "NowPlayingModalOverlays must stay <= 40 params after GoTo convergence, found ${modalOverlaysInfo.paramCount}",
            modalOverlaysInfo.paramCount <= 40,
        )

        val sigStart = strippedOverlays.indexOf("fun rememberNowPlayingMenuHandlers(")
        val sigEnd = strippedOverlays.indexOf("): NowPlayingMenuHandlers", startIndex = sigStart)
        assertTrue("Expected rememberNowPlayingMenuHandlers signature", sigStart >= 0 && sigEnd > sigStart)
        val menuSig = strippedOverlays.substring(sigStart, sigEnd)
        assertTrue(
            "`expandProgress` must remain an explicit top-level parameter on rememberNowPlayingMenuHandlers",
            Regex("\\bexpandProgress\\s*:").containsMatchIn(menuSig),
        )

        val holderFields = listOf(
            NowPlayingGoToOverlayState::class.java,
            NowPlayingGoToOverlayActions::class.java,
            NowPlayingMenuContextState::class.java,
            NowPlayingMenuCallbacks::class.java,
        ).flatMap { clazz -> clazz.declaredFields.map { it.name } }.toSet()
        assertFalse("`expandProgress` must NOT be bundled into overlay/menu holder classes", "expandProgress" in holderFields)

        val modelsSource = modelsFile.readText()
        assertTrue(
            Regex("@Immutable\\s+internal\\s+data\\s+class\\s+NowPlayingGoToOverlayState\\b").containsMatchIn(modelsSource),
        )
        assertTrue(
            Regex("@Stable\\s+internal\\s+data\\s+class\\s+NowPlayingGoToOverlayActions\\b").containsMatchIn(modelsSource),
        )
        assertTrue(
            Regex("@Immutable\\s+internal\\s+data\\s+class\\s+NowPlayingMenuContextState\\b").containsMatchIn(modelsSource),
        )
        assertTrue(
            Regex("@Stable\\s+internal\\s+data\\s+class\\s+NowPlayingMenuCallbacks\\b").containsMatchIn(modelsSource),
        )
    }
}
