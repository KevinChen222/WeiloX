package com.amplayer.navidrome.ui.player

import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.hygiene.KotlinHygieneScanner
import com.amplayer.navidrome.ui.common.NativeArtworkViewerTarget
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NowPlayingArtworkViewerOverlayLifecycleTest {

    private fun testSong(coverArtId: String?): Song = Song(
        id = "song-1",
        serverId = ServerId("srv-1"),
        title = "Track One",
        displayArtist = "Artist Name",
        albumTitle = "Album",
        albumId = "alb-1",
        coverArtId = coverArtId,
        durationMs = 215_000L,
    )

    @Test
    fun `resolveNowPlayingArtworkViewerTarget enforces expanded, visible, song, and non-blank coverArtId`() {
        val validSong = testSong(coverArtId = "cov-123")
        val nullCoverSong = testSong(coverArtId = null)
        val blankCoverSong = testSong(coverArtId = "   ")

        assertNull(
            resolveNowPlayingArtworkViewerTarget(
                isExpanded = false,
                showViewer = true,
                currentSong = validSong,
            ),
        )
        assertNull(
            resolveNowPlayingArtworkViewerTarget(
                isExpanded = true,
                showViewer = false,
                currentSong = validSong,
            ),
        )
        assertNull(
            resolveNowPlayingArtworkViewerTarget(
                isExpanded = true,
                showViewer = true,
                currentSong = null,
            ),
        )
        assertNull(
            resolveNowPlayingArtworkViewerTarget(
                isExpanded = true,
                showViewer = true,
                currentSong = nullCoverSong,
            ),
        )
        assertNull(
            resolveNowPlayingArtworkViewerTarget(
                isExpanded = true,
                showViewer = true,
                currentSong = blankCoverSong,
            ),
        )

        val resolved = resolveNowPlayingArtworkViewerTarget(
            isExpanded = true,
            showViewer = true,
            currentSong = validSong,
        )
        assertEquals(
            NativeArtworkViewerTarget(
                serverId = ServerId("srv-1"),
                coverArtId = "cov-123",
                title = "Track One",
                subtitle = "Artist Name",
            ),
            resolved,
        )
    }

    @Test
    fun `NowPlayingArtworkViewerOverlay preserves equality and NowPlayingModalOverlays has exact 25 params`() {
        val noopDismiss: () -> Unit = {}
        val overlay1 = NowPlayingArtworkViewerOverlay(
            showViewer = true,
            onDismiss = noopDismiss,
        )
        assertEquals(overlay1, overlay1.copy())
        assertEquals(overlay1.hashCode(), overlay1.copy().hashCode())
        assertNotEquals(overlay1, overlay1.copy(showViewer = false))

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
            "NowPlayingModalOverlays must stay <= 25 params after ArtworkViewer convergence, found ${modalOverlaysInfo.paramCount}",
            modalOverlaysInfo.paramCount <= 25,
        )

        val modelsSource = modelsFile.readText()
        assertTrue(
            Regex("@Stable\\s+internal\\s+data\\s+class\\s+NowPlayingArtworkViewerOverlay\\b")
                .containsMatchIn(modelsSource),
        )
    }
}
