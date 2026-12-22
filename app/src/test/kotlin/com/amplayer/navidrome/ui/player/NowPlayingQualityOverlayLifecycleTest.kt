package com.amplayer.navidrome.ui.player

import androidx.compose.ui.geometry.Rect
import com.amplayer.navidrome.data.NowPlayingBadgeMode
import com.amplayer.navidrome.hygiene.KotlinHygieneScanner
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NowPlayingQualityOverlayLifecycleTest {

    @Test
    fun `resolveNowPlayingQualityDialogVisible requires expanded stage, showDialog, and active song`() {
        for (isExpanded in listOf(false, true)) {
            for (showDialog in listOf(false, true)) {
                for (hasCurrentSong in listOf(false, true)) {
                    val expected = isExpanded && showDialog && hasCurrentSong
                    assertEquals(
                        "isExpanded=$isExpanded showDialog=$showDialog hasCurrentSong=$hasCurrentSong",
                        expected,
                        resolveNowPlayingQualityDialogVisible(
                            isExpanded = isExpanded,
                            showDialog = showDialog,
                            hasCurrentSong = hasCurrentSong,
                        ),
                    )
                }
            }
        }
    }

    @Test
    fun `quality overlay keeps backdrop and signal-path details mounted across closing spring until epsilon`() {
        val midCloseProgress = 0.25f
        assertTrue(
            NowPlayingGlassOverlayMath.shouldStayMounted(
                visible = false,
                progress = midCloseProgress,
            ),
        )
        assertTrue(
            NowPlayingGlassOverlayMath.shouldKeepMenuBackdropActive(
                isContextMenuActive = false,
                showGoToSheet = false,
                showQualityDialog = false,
                isQualityOverlayMounted = true,
                showExtrasSheet = false,
                isExtrasOverlayMounted = false,
                showHifiDspSheet = false,
                isHifiDspOverlayMounted = false,
                showRatingPopover = false,
                isRatingOverlayMounted = false,
            ),
        )
        assertTrue(
            NowPlayingGlassOverlayMath.shouldIncludeSignalPathDetails(
                isExpanded = true,
                showQualityDialog = false,
                isQualityOverlayMounted = true,
                isHostStarted = true,
            ),
        )

        // Rapid reopen mid-close stays mounted and skips cold Frame-0 opening deferral.
        assertTrue(
            NowPlayingGlassOverlayMath.shouldStayMounted(
                visible = true,
                progress = midCloseProgress,
            ),
        )
        assertFalse(
            NowPlayingGlassOverlayMath.shouldDeferOpeningFrame(
                visible = true,
                currentProgress = midCloseProgress,
            ),
        )

        // Once closing spring settles at or below OVERLAY_UNMOUNT_EPSILON, overlay and backdrop release.
        assertFalse(
            NowPlayingGlassOverlayMath.shouldStayMounted(
                visible = false,
                progress = NowPlayingGlassOverlayMath.OVERLAY_UNMOUNT_EPSILON,
            ),
        )
        assertFalse(
            NowPlayingGlassOverlayMath.shouldStayMounted(
                visible = false,
                progress = 0f,
            ),
        )
        assertFalse(
            NowPlayingGlassOverlayMath.shouldKeepMenuBackdropActive(
                isContextMenuActive = false,
                showGoToSheet = false,
                showQualityDialog = false,
                isQualityOverlayMounted = false,
                showExtrasSheet = false,
                isExtrasOverlayMounted = false,
                showHifiDspSheet = false,
                isHifiDspOverlayMounted = false,
                showRatingPopover = false,
                isRatingOverlayMounted = false,
            ),
        )
        assertFalse(
            NowPlayingGlassOverlayMath.shouldIncludeSignalPathDetails(
                isExpanded = true,
                showQualityDialog = false,
                isQualityOverlayMounted = false,
                isHostStarted = true,
            ),
        )
    }

    @Test
    fun `NowPlayingQualityOverlayState and NowPlayingQualityOverlayActions preserve copy equality`() {
        val state1 = NowPlayingQualityOverlayState(
            showDialog = true,
            anchorRect = Rect(120f, 900f, 260f, 940f),
            badgeMode = NowPlayingBadgeMode.Default,
        )
        assertEquals(state1, state1.copy())
        assertEquals(state1.hashCode(), state1.copy().hashCode())
        assertNotEquals(state1, state1.copy(showDialog = false))

        val noopDismiss: () -> Unit = {}
        val noopMounted: (Boolean) -> Unit = {}
        val actions1 = NowPlayingQualityOverlayActions(
            onDismiss = noopDismiss,
            onMountedChanged = noopMounted,
        )
        assertEquals(actions1, actions1.copy())
        assertEquals(actions1.hashCode(), actions1.copy().hashCode())
        assertNotEquals(actions1, actions1.copy(onDismiss = {}))
    }

    @Test
    fun `NowPlayingModalOverlays converges to 37 params and quality holders carry stability annotations`() {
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
            "NowPlayingModalOverlays must stay <= 37 params after Quality convergence, found ${modalOverlaysInfo.paramCount}",
            modalOverlaysInfo.paramCount <= 37,
        )

        val modelsSource = modelsFile.readText()
        assertTrue(
            Regex("@Immutable\\s+internal\\s+data\\s+class\\s+NowPlayingQualityOverlayState\\b")
                .containsMatchIn(modelsSource),
        )
        assertTrue(
            Regex("@Stable\\s+internal\\s+data\\s+class\\s+NowPlayingQualityOverlayActions\\b")
                .containsMatchIn(modelsSource),
        )
    }
}
