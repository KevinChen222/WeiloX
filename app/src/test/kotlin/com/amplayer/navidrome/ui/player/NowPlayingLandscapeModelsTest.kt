package com.amplayer.navidrome.ui.player

import androidx.compose.ui.geometry.Rect
import com.amplayer.navidrome.hygiene.KotlinHygieneScanner
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NowPlayingLandscapeModelsTest {

    @Test
    fun `NowPlayingLandscapeChromeState and NowPlayingLandscapeActions preserve defaults and copy equality`() {
        val chrome1 = NowPlayingLandscapeChromeState(
            isExpanded = true,
            isMorphSettled = true,
            isMenuBackdropActive = false,
            volumeLevel = 0.75f,
            wideRightPanel = NowPlayingSubView.QUEUE,
            wideTargetPanel = NowPlayingDetailSwitchMath.Panel.QUEUE,
        )
        assertEquals(120f, chrome1.preferredHighRefreshRateHz, 1e-6f)
        assertEquals(chrome1, chrome1.copy())
        assertEquals(chrome1.hashCode(), chrome1.copy().hashCode())
        assertNotEquals(chrome1, chrome1.copy(wideRightPanel = NowPlayingSubView.LYRICS))

        val noopSubView: (NowPlayingSubView) -> Unit = {}
        val noopFloat: (Float) -> Unit = {}
        val noopUnit: () -> Unit = {}
        val noopRect: (Rect) -> Unit = {}
        val noopMore: (Rect, String) -> Unit = { _, _ -> }
        val noopGoToMenu: (Rect?, Boolean, String) -> Unit = { _, _, _ -> }
        val noopBool: (Boolean) -> Unit = {}
        val noopNullableInt: (Int?) -> Unit = {}

        val actions1 = NowPlayingLandscapeActions(
            onSelectWideRightPanel = noopSubView,
            onVolumeChange = noopFloat,
            onQualityBadgeClick = noopUnit,
            onQualityBadgeBoundsChanged = noopRect,
            onOpenMoreMenu = noopMore,
            onOpenGoToMenu = noopGoToMenu,
            onOpenGoToSheet = noopBool,
            onHeroArtworkBoundsChanged = null,
            onGoToAnchorBoundsChanged = noopRect,
            onArtworkClick = noopUnit,
            onOpenShareSheet = noopNullableInt,
        )
        assertNull(actions1.onLongPressFavorite)
        assertNull(actions1.onLyricsHighRefreshMotionChanged)
        assertEquals(actions1, actions1.copy())
        assertEquals(actions1.hashCode(), actions1.copy().hashCode())
        assertNotEquals(actions1, actions1.copy(onHeroArtworkBoundsChanged = noopRect))
    }

    @Test
    fun `NowPlayingLandscapeLayout stays within 15 parameters and keeps all high-frequency providers top-level`() {
        val repoRoot = KotlinHygieneScanner.resolveRepoRoot()
        val layoutFile = File(
            repoRoot,
            "app/src/main/kotlin/com/amplayer/navidrome/ui/player/NowPlayingLandscapeLayout.kt",
        )
        val modelsFile = File(
            repoRoot,
            "app/src/main/kotlin/com/amplayer/navidrome/ui/player/NowPlayingLandscapeModels.kt",
        )
        val strippedLayout = KotlinHygieneScanner.stripCommentsAndStrings(layoutFile.readText())
        val composables = KotlinHygieneScanner.parseComposableFunctions(
            relativePath = "app/src/main/kotlin/com/amplayer/navidrome/ui/player/NowPlayingLandscapeLayout.kt",
            stripped = strippedLayout,
        )
        val layoutInfo = composables.single { it.functionName == "NowPlayingLandscapeLayout" }
        assertTrue(
            "NowPlayingLandscapeLayout must have <= 15 source parameters, found ${layoutInfo.paramCount}",
            layoutInfo.paramCount <= 15,
        )
        assertEquals(12, layoutInfo.paramCount)

        val signatureStart = strippedLayout.indexOf("fun NowPlayingLandscapeLayout(")
        val signatureEnd = strippedLayout.indexOf(") {", startIndex = signatureStart)
        assertTrue("Expected NowPlayingLandscapeLayout signature", signatureStart >= 0 && signatureEnd > signatureStart)
        val signatureBlock = strippedLayout.substring(signatureStart, signatureEnd)

        val requiredTopLevelProviders = listOf(
            "positionProvider",
            "positionSource",
            "expandProgress",
            "widePanelProgressProvider",
            "rootCoordinatesProvider",
        )
        for (param in requiredTopLevelProviders) {
            assertTrue(
                "High-frequency/deferred provider `$param` must remain an explicit top-level parameter",
                Regex("\\b$param\\s*:").containsMatchIn(signatureBlock),
            )
        }

        val holderFields = listOf(
            NowPlayingStageMediaState::class.java,
            NowPlayingLandscapeChromeState::class.java,
            NowPlayingLandscapeActions::class.java,
        ).flatMap { clazz -> clazz.declaredFields.map { it.name } }.toSet()

        for (param in requiredTopLevelProviders) {
            assertFalse(
                "High-frequency/deferred provider `$param` must NOT be bundled into any landscape holder class",
                param in holderFields,
            )
        }

        val modelsSource = modelsFile.readText()
        assertTrue(
            Regex("@Immutable\\s+internal\\s+data\\s+class\\s+NowPlayingLandscapeChromeState\\b").containsMatchIn(modelsSource),
        )
        assertTrue(
            Regex("@Stable\\s+internal\\s+data\\s+class\\s+NowPlayingLandscapeActions\\b").containsMatchIn(modelsSource),
        )
    }
}
