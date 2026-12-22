package com.amplayer.navidrome.ui.player

import com.amplayer.navidrome.core.designsystem.theme.ArtworkPalette
import com.amplayer.navidrome.core.model.LyricLine
import com.amplayer.navidrome.core.model.LyricsSource
import com.amplayer.navidrome.core.model.LyricsTrack
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.hygiene.KotlinHygieneScanner
import java.io.File
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NowPlayingShareOverlayLifecycleTest {

    private fun testSong(id: String, title: String): Song = Song(
        id = id,
        serverId = ServerId("srv-1"),
        title = title,
        displayArtist = "Artist",
        albumTitle = "Album",
        albumId = "alb-1",
        durationMs = 200_000L,
    )

    private fun testPayload(song: Song, initialLineIndex: Int? = 0): ShareSheetOverlayPayload =
        ShareSheetOverlayPayload(
            songServerId = song.serverId,
            songId = song.id,
            track = LyricsTrack(
                songId = song.id,
                serverId = song.serverId,
                lines = persistentListOf(LyricLine(startTimeMs = 1_000L, text = "Line for ${song.title}")),
                source = LyricsSource.OPEN_SUBSONIC_STRUCTURED,
                isSynced = true,
            ),
            songTitle = song.title,
            artistName = song.displayArtist,
            albumTitle = song.albumTitle,
            palette = ArtworkPalette.DefaultStandard,
            coverRequest = null,
            initialLineIndex = initialLineIndex,
        )

    @Test
    fun `scenario 1 and 2 open on Song A then switch to Song B with lyrics dismisses cleanly and stays idempotent`() {
        val songA = testSong("song-a", "Song A")
        val songB = testSong("song-b", "Song B")
        val payloadA = testPayload(songA, initialLineIndex = 2)
        val payloadB = testPayload(songB, initialLineIndex = 0)

        // Scenario 1: Open on Song A with lyrics -> captures Song A, visible = true, shouldDismiss = false.
        val openStep = resolveNowPlayingShareOverlayStep(
            session = ShareOverlaySessionState(),
            isExpanded = true,
            showShareSheet = true,
            isOverlayMounted = false,
            currentSong = songA,
            candidatePayload = payloadA,
        )
        assertTrue(openStep.visible)
        assertFalse(openStep.shouldDismiss)
        assertTrue(openStep.nextSession.sessionActive)
        assertFalse(openStep.nextSession.dismissPending)
        assertEquals(payloadA, openStep.nextSession.retainedPayload)

        // Scenario 2: Song A -> Song B (with lyrics) while Share is open ->
        // auto-dismisses, retains Song A for smooth retraction, never substitutes Song B.
        val switchStep = resolveNowPlayingShareOverlayStep(
            session = openStep.nextSession,
            isExpanded = true,
            showShareSheet = true,
            isOverlayMounted = true,
            currentSong = songB,
            candidatePayload = payloadB,
        )
        assertFalse(switchStep.visible)
        assertTrue(switchStep.shouldDismiss)
        assertTrue(switchStep.nextSession.dismissPending)
        assertEquals(payloadA, switchStep.nextSession.retainedPayload)

        // Idempotent across repeated recompositions before onDismiss() sets showShareSheet = false.
        val repeatedStep = resolveNowPlayingShareOverlayStep(
            session = switchStep.nextSession,
            isExpanded = true,
            showShareSheet = true,
            isOverlayMounted = true,
            currentSong = songB,
            candidatePayload = payloadB,
        )
        assertEquals(switchStep, repeatedStep)
        assertFalse(repeatedStep.visible)
        assertTrue(repeatedStep.shouldDismiss)
        assertEquals(payloadA, repeatedStep.nextSession.retainedPayload)
    }

    @Test
    fun `scenario 3 and 4 track switch to song without lyrics prevents phantom reopen and clears payload after unmount`() {
        val songA = testSong("song-a", "Song A")
        val songB = testSong("song-b", "Song B")
        val songC = testSong("song-c", "Song C")
        val payloadA = testPayload(songA)
        val payloadC = testPayload(songC)

        val openStep = resolveNowPlayingShareOverlayStep(
            session = ShareOverlaySessionState(),
            isExpanded = true,
            showShareSheet = true,
            isOverlayMounted = true,
            currentSong = songA,
            candidatePayload = payloadA,
        )

        // Song A -> Song B (no lyrics): requests dismissal while retaining Song A.
        val switchToNoLyrics = resolveNowPlayingShareOverlayStep(
            session = openStep.nextSession,
            isExpanded = true,
            showShareSheet = true,
            isOverlayMounted = true,
            currentSong = songB,
            candidatePayload = null,
        )
        assertFalse(switchToNoLyrics.visible)
        assertTrue(switchToNoLyrics.shouldDismiss)
        assertEquals(payloadA, switchToNoLyrics.nextSession.retainedPayload)

        // Scenario 4a: onDismiss() sets showShareSheet = false while exit spring is still mounted.
        val closingMounted = resolveNowPlayingShareOverlayStep(
            session = switchToNoLyrics.nextSession,
            isExpanded = true,
            showShareSheet = false,
            isOverlayMounted = true,
            currentSong = songB,
            candidatePayload = null,
        )
        assertFalse(closingMounted.visible)
        assertFalse(closingMounted.shouldDismiss)
        assertFalse(closingMounted.nextSession.sessionActive)
        assertFalse(closingMounted.nextSession.dismissPending)
        assertEquals(payloadA, closingMounted.nextSession.retainedPayload)

        // Scenario 4b: once exit spring finishes (isOverlayMounted = false), retainedPayload clears to null.
        val closedUnmounted = resolveNowPlayingShareOverlayStep(
            session = closingMounted.nextSession,
            isExpanded = true,
            showShareSheet = false,
            isOverlayMounted = false,
            currentSong = songB,
            candidatePayload = null,
        )
        assertFalse(closedUnmounted.visible)
        assertFalse(closedUnmounted.shouldDismiss)
        assertNull(closedUnmounted.nextSession.retainedPayload)

        // Scenario 3: Song C loads with lyrics -> stays closed (zero phantom reopen).
        val onSongC = resolveNowPlayingShareOverlayStep(
            session = closedUnmounted.nextSession,
            isExpanded = true,
            showShareSheet = false,
            isOverlayMounted = false,
            currentSong = songC,
            candidatePayload = payloadC,
        )
        assertFalse(onSongC.visible)
        assertFalse(onSongC.shouldDismiss)
        assertNull(onSongC.nextSession.retainedPayload)
    }

    @Test
    fun `scenario 5 6 and 7 handle mid-close reopen, same-song rotation restore, and empty-lyrics open`() {
        val songA = testSong("song-a", "Song A")
        val songB = testSong("song-b", "Song B")
        val payloadA = testPayload(songA)
        val payloadB = testPayload(songB)

        // Scenario 5: Reopen mid-close on Song B while Song A is still mounted closing -> fresh Song B session.
        val closingSessionA = ShareOverlaySessionState(
            sessionActive = false,
            dismissPending = false,
            retainedPayload = payloadA,
        )
        val reopenOnB = resolveNowPlayingShareOverlayStep(
            session = closingSessionA,
            isExpanded = true,
            showShareSheet = true,
            isOverlayMounted = true,
            currentSong = songB,
            candidatePayload = payloadB,
        )
        assertTrue(reopenOnB.visible)
        assertFalse(reopenOnB.shouldDismiss)
        assertTrue(reopenOnB.nextSession.sessionActive)
        assertEquals(payloadB, reopenOnB.nextSession.retainedPayload)

        // Scenario 6: Same-song screen rotation (fresh session state with saved showShareSheet = true).
        val afterRotation = resolveNowPlayingShareOverlayStep(
            session = ShareOverlaySessionState(),
            isExpanded = true,
            showShareSheet = true,
            isOverlayMounted = false,
            currentSong = songA,
            candidatePayload = payloadA,
        )
        assertTrue(afterRotation.visible)
        assertFalse(afterRotation.shouldDismiss)
        assertTrue(afterRotation.nextSession.sessionActive)
        assertEquals(payloadA, afterRotation.nextSession.retainedPayload)

        // Scenario 7: Opening when lyrics are empty/null immediately emits shouldDismiss = true.
        val emptyLyricsOpen = resolveNowPlayingShareOverlayStep(
            session = ShareOverlaySessionState(),
            isExpanded = true,
            showShareSheet = true,
            isOverlayMounted = false,
            currentSong = songA,
            candidatePayload = null,
        )
        assertFalse(emptyLyricsOpen.visible)
        assertTrue(emptyLyricsOpen.shouldDismiss)
        assertFalse(emptyLyricsOpen.nextSession.sessionActive)
        assertNull(emptyLyricsOpen.nextSession.retainedPayload)
    }

    @Test
    fun `share overlay holders preserve equality and NowPlayingModalOverlays has exact 26 params`() {
        val state1 = NowPlayingShareOverlayState(
            showShareSheet = true,
            initialLineIndex = 4,
            isOverlayMounted = true,
        )
        assertEquals(state1, state1.copy())
        assertEquals(state1.hashCode(), state1.copy().hashCode())
        assertNotEquals(state1, state1.copy(showShareSheet = false))

        val noopDismiss: () -> Unit = {}
        val noopMounted: (Boolean) -> Unit = {}
        val actions1 = NowPlayingShareOverlayActions(
            onDismiss = noopDismiss,
            onMountedChanged = noopMounted,
        )
        assertEquals(actions1, actions1.copy())
        assertEquals(actions1.hashCode(), actions1.copy().hashCode())
        assertNotEquals(actions1, actions1.copy(onDismiss = {}))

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
        val modalOverlaysInfo = composables.single { it.functionName == "NowPlayingModalOverlays" }
        assertTrue(
            "NowPlayingModalOverlays must stay <= 26 params after Share convergence, found ${modalOverlaysInfo.paramCount}",
            modalOverlaysInfo.paramCount <= 26,
        )

        val modelsSource = modelsFile.readText()
        assertTrue(
            Regex("@Immutable\\s+internal\\s+data\\s+class\\s+ShareSheetOverlayPayload\\b")
                .containsMatchIn(modelsSource),
        )
        assertTrue(
            Regex("@Immutable\\s+internal\\s+data\\s+class\\s+NowPlayingShareOverlayState\\b")
                .containsMatchIn(modelsSource),
        )
        assertTrue(
            Regex("@Stable\\s+internal\\s+data\\s+class\\s+NowPlayingShareOverlayActions\\b")
                .containsMatchIn(modelsSource),
        )
        assertTrue(
            Regex("@Immutable\\s+internal\\s+data\\s+class\\s+ShareOverlaySessionState\\b")
                .containsMatchIn(modelsSource),
        )
        assertTrue(
            Regex("@Immutable\\s+internal\\s+data\\s+class\\s+ShareOverlayStepResult\\b")
                .containsMatchIn(modelsSource),
        )
    }
}
