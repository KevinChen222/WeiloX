package com.amplayer.navidrome.ui.player

import androidx.compose.ui.geometry.Rect
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.hygiene.KotlinHygieneScanner
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NowPlayingRatingOverlayLifecycleTest {

    private fun testSong(id: String, title: String, rating: Int? = null): Song = Song(
        id = id,
        serverId = ServerId("srv-1"),
        title = title,
        displayArtist = "Artist",
        albumTitle = "Album",
        albumId = "alb-1",
        userRating = rating,
        durationMs = 200_000L,
    )

    @Test
    fun `resolveNowPlayingRatingOverlayStep retains outgoing song on track switch and blocks stale submission`() {
        val songA = testSong("song-a", "Song A", rating = 4)
        val songB = testSong("song-b", "Song B", rating = 2)

        // Scenario 1: Open on Song A -> displays Song A, visible = true, canSubmitRating = true.
        val openStep = resolveNowPlayingRatingOverlayStep(
            session = RatingOverlaySessionState(),
            isExpanded = true,
            showPopover = true,
            isOverlayMounted = false,
            currentSong = songA,
        )
        assertEquals(songA, openStep.displaySong)
        assertEquals(songA, openStep.nextSession.retainedSong)
        assertTrue(openStep.visible)
        assertTrue(openStep.canSubmitRating)

        // Scenario 2: Song A -> Song B resets showPopover = false while closing spring stays mounted ->
        // retains Song A (never flashes Song B) and sets canSubmitRating = false (blocks wrong-song rating).
        val closingAfterSwitch = resolveNowPlayingRatingOverlayStep(
            session = openStep.nextSession,
            isExpanded = true,
            showPopover = false,
            isOverlayMounted = true,
            currentSong = songB,
        )
        assertEquals(songA, closingAfterSwitch.displaySong)
        assertEquals(songA, closingAfterSwitch.nextSession.retainedSong)
        assertFalse(closingAfterSwitch.visible)
        assertFalse(closingAfterSwitch.canSubmitRating)

        // Scenario 3: Closing spring completes (isOverlayMounted = false) -> clears retained song.
        val unmountedStep = resolveNowPlayingRatingOverlayStep(
            session = closingAfterSwitch.nextSession,
            isExpanded = true,
            showPopover = false,
            isOverlayMounted = false,
            currentSong = songB,
        )
        assertNull(unmountedStep.displaySong)
        assertNull(unmountedStep.nextSession.retainedSong)
        assertFalse(unmountedStep.visible)
        assertFalse(unmountedStep.canSubmitRating)

        // Scenario 4: Mid-close reopen on Song B while Song A is still mounted closing -> switches cleanly to Song B.
        val reopenOnB = resolveNowPlayingRatingOverlayStep(
            session = closingAfterSwitch.nextSession,
            isExpanded = true,
            showPopover = true,
            isOverlayMounted = true,
            currentSong = songB,
        )
        assertEquals(songB, reopenOnB.displaySong)
        assertEquals(songB, reopenOnB.nextSession.retainedSong)
        assertTrue(reopenOnB.visible)
        assertTrue(reopenOnB.canSubmitRating)

        // Scenario 5: Collapsed stage (isExpanded = false) -> hidden, submission blocked, retains during unmount.
        val collapsedClosing = resolveNowPlayingRatingOverlayStep(
            session = reopenOnB.nextSession,
            isExpanded = false,
            showPopover = true,
            isOverlayMounted = true,
            currentSong = songB,
        )
        assertEquals(songB, collapsedClosing.displaySong)
        assertFalse(collapsedClosing.visible)
        assertFalse(collapsedClosing.canSubmitRating)
    }

    @Test
    fun `NowPlayingModalOverlays converges to 12 params with explicit sleepTimerSource and models stay under 500 lines`() {
        val state1 = NowPlayingRatingOverlayState(
            showPopover = true,
            isOverlayMounted = true,
            anchorRect = Rect(10f, 20f, 80f, 90f),
        )
        assertEquals(state1, state1.copy())
        assertEquals(state1.hashCode(), state1.copy().hashCode())
        assertNotEquals(state1, state1.copy(showPopover = false))

        val overlay1 = NowPlayingRatingOverlay(state = state1)
        assertEquals(overlay1, overlay1.copy())
        assertEquals(overlay1.hashCode(), overlay1.copy().hashCode())

        val repoRoot = KotlinHygieneScanner.resolveRepoRoot()
        val overlaysFile = File(
            repoRoot,
            "app/src/main/kotlin/com/amplayer/navidrome/ui/player/NowPlayingOverlaysAndMenus.kt",
        )
        val modelsFile = File(
            repoRoot,
            "app/src/main/kotlin/com/amplayer/navidrome/ui/player/NowPlayingOverlayModels.kt",
        )
        val modelsLineCount = modelsFile.readText().reader().readLines().size
        assertTrue(
            "NowPlayingOverlayModels.kt must stay under 500 lines, found $modelsLineCount",
            modelsLineCount < 500,
        )

        val strippedOverlays = KotlinHygieneScanner.stripCommentsAndStrings(overlaysFile.readText())
        val composables = KotlinHygieneScanner.parseComposableFunctions(
            relativePath = "app/src/main/kotlin/com/amplayer/navidrome/ui/player/NowPlayingOverlaysAndMenus.kt",
            stripped = strippedOverlays,
        )
        val modalOverlaysInfo = composables.single { it.functionName == "NowPlayingModalOverlays" }
        assertTrue(
            "NowPlayingModalOverlays must have <= 15 params, found ${modalOverlaysInfo.paramCount}",
            modalOverlaysInfo.paramCount <= 15,
        )
        assertEquals(12, modalOverlaysInfo.paramCount)

        val sigStart = strippedOverlays.indexOf("fun NowPlayingModalOverlays(")
        val sigEnd = strippedOverlays.indexOf(") {", startIndex = sigStart)
        assertTrue("Expected NowPlayingModalOverlays signature", sigStart >= 0 && sigEnd > sigStart)
        val sigBlock = strippedOverlays.substring(sigStart, sigEnd)
        assertTrue(
            "`sleepTimerSource` must stay an explicit top-level parameter on NowPlayingModalOverlays",
            Regex("\\bsleepTimerSource\\s*:").containsMatchIn(sigBlock),
        )

        val modelsSource = modelsFile.readText()
        assertTrue(
            Regex("@Immutable\\s+internal\\s+data\\s+class\\s+NowPlayingRatingOverlayState\\b")
                .containsMatchIn(modelsSource),
        )
        assertTrue(
            Regex("@Stable\\s+internal\\s+data\\s+class\\s+NowPlayingRatingOverlayActions\\b")
                .containsMatchIn(modelsSource),
        )
        assertTrue(
            Regex("@Immutable\\s+internal\\s+data\\s+class\\s+RatingOverlaySessionState\\b")
                .containsMatchIn(modelsSource),
        )
        assertTrue(
            Regex("@Immutable\\s+internal\\s+data\\s+class\\s+RatingOverlayStepResult\\b")
                .containsMatchIn(modelsSource),
        )
        assertTrue(
            Regex("@Stable\\s+internal\\s+data\\s+class\\s+NowPlayingRatingOverlay\\b")
                .containsMatchIn(modelsSource),
        )
    }
}
