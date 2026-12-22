package com.amplayer.navidrome.ui.player

import androidx.compose.ui.geometry.Rect
import com.amplayer.navidrome.core.playback.dsp.EqualizerState
import com.amplayer.navidrome.core.playback.timer.SleepTimerState
import com.amplayer.navidrome.hygiene.KotlinHygieneScanner
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NowPlayingExtrasOverlayLifecycleTest {

    @Test
    fun `resolveNowPlayingSheetVisible requires both expanded stage and sheet visibility`() {
        assertFalse(resolveNowPlayingSheetVisible(isExpanded = false, showSheet = false))
        assertFalse(resolveNowPlayingSheetVisible(isExpanded = false, showSheet = true))
        assertFalse(resolveNowPlayingSheetVisible(isExpanded = true, showSheet = false))
        assertTrue(resolveNowPlayingSheetVisible(isExpanded = true, showSheet = true))
    }

    @Test
    fun `Extras and HiFi DSP coexist non-exclusively and retain backdrop until both show and mounted settle false`() {
        val bothOpen = NowPlayingExtrasOverlayState(
            showExtrasSheet = true,
            showHifiDspSheet = true,
            anchorRect = Rect(400f, 1800f, 520f, 1880f),
            sleepTimerState = SleepTimerState(),
            eqState = EqualizerState(),
        )
        assertTrue(resolveNowPlayingSheetVisible(isExpanded = true, showSheet = bothOpen.showExtrasSheet))
        assertTrue(resolveNowPlayingSheetVisible(isExpanded = true, showSheet = bothOpen.showHifiDspSheet))

        // Closing HiFi DSP while its exit spring is still mounted keeps backdrop active,
        // and closing Extras while its exit spring is still mounted also keeps backdrop active.
        assertTrue(
            NowPlayingGlassOverlayMath.shouldKeepMenuBackdropActive(
                isContextMenuActive = false,
                showGoToSheet = false,
                showQualityDialog = false,
                isQualityOverlayMounted = false,
                showExtrasSheet = false,
                isExtrasOverlayMounted = false,
                showHifiDspSheet = false,
                isHifiDspOverlayMounted = true,
            ),
        )
        assertTrue(
            NowPlayingGlassOverlayMath.shouldKeepMenuBackdropActive(
                isContextMenuActive = false,
                showGoToSheet = false,
                showQualityDialog = false,
                isQualityOverlayMounted = false,
                showExtrasSheet = false,
                isExtrasOverlayMounted = true,
                showHifiDspSheet = false,
                isHifiDspOverlayMounted = false,
            ),
        )

        // Backdrop releases only after both show flags and both mounted states settle false.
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
            ),
        )
    }

    @Test
    fun `NowPlayingExtrasOverlayState and NowPlayingExtrasOverlayActions preserve copy equality`() {
        val state1 = NowPlayingExtrasOverlayState(
            showExtrasSheet = true,
            showHifiDspSheet = false,
            anchorRect = Rect(100f, 900f, 200f, 960f),
            sleepTimerState = SleepTimerState(),
            eqState = EqualizerState(isEnabled = true),
        )
        assertEquals(state1, state1.copy())
        assertEquals(state1.hashCode(), state1.copy().hashCode())
        assertNotEquals(state1, state1.copy(showHifiDspSheet = true))

        val noopUnit: () -> Unit = {}
        val noopBool: (Boolean) -> Unit = {}
        val actions1 = NowPlayingExtrasOverlayActions(
            onOpenHifiDsp = noopUnit,
            onDismissExtrasSheet = noopUnit,
            onExtrasOverlayMountedChanged = noopBool,
            onDismissHifiDspSheet = noopUnit,
            onHifiDspOverlayMountedChanged = noopBool,
        )
        assertEquals(actions1, actions1.copy())
        assertEquals(actions1.hashCode(), actions1.copy().hashCode())
        assertNotEquals(actions1, actions1.copy(onOpenHifiDsp = {}))
    }

    @Test
    fun `NowPlayingModalOverlays has 29 params with explicit sleepTimerSource and LIFO Extras-before-HifiDsp order`() {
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
            "NowPlayingModalOverlays must stay <= 29 params after Extras convergence, found ${modalOverlaysInfo.paramCount}",
            modalOverlaysInfo.paramCount <= 29,
        )

        val sigStart = strippedOverlays.indexOf("fun NowPlayingModalOverlays(")
        val sigEnd = strippedOverlays.indexOf(") {", startIndex = sigStart)
        assertTrue("Expected NowPlayingModalOverlays signature", sigStart >= 0 && sigEnd > sigStart)
        val sigBlock = strippedOverlays.substring(sigStart, sigEnd)
        assertTrue(
            "`sleepTimerSource` must stay an explicit top-level parameter on NowPlayingModalOverlays",
            Regex("\\bsleepTimerSource\\s*:").containsMatchIn(sigBlock),
        )

        val extrasHolderFields = listOf(
            NowPlayingExtrasOverlayState::class.java,
            NowPlayingExtrasOverlayActions::class.java,
        ).flatMap { clazz -> clazz.declaredFields.map { it.name } }.toSet()
        assertFalse("`sleepTimerSource` must NOT be bundled into extras overlay holders", "sleepTimerSource" in extrasHolderFields)

        // Verify LIFO BackHandler composition order: PlayerExtrasSheet is composed before HifiDspSheet.
        val extrasCallIdx = strippedOverlays.indexOf("PlayerExtrasSheet(", startIndex = sigEnd)
        val hifiCallIdx = strippedOverlays.indexOf("HifiDspSheet(", startIndex = sigEnd)
        assertTrue(
            "PlayerExtrasSheet must be composed before HifiDspSheet to preserve LIFO BackHandler stacking",
            extrasCallIdx > sigEnd && hifiCallIdx > extrasCallIdx,
        )

        val modelsSource = modelsFile.readText()
        assertTrue(
            Regex("@Immutable\\s+internal\\s+data\\s+class\\s+NowPlayingExtrasOverlayState\\b")
                .containsMatchIn(modelsSource),
        )
        assertTrue(
            Regex("@Stable\\s+internal\\s+data\\s+class\\s+NowPlayingExtrasOverlayActions\\b")
                .containsMatchIn(modelsSource),
        )
    }
}
