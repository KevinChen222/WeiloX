package com.amplayer.navidrome.ui.player

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.hygiene.KotlinHygieneScanner
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NowPlayingControlsModelsTest {

    @Test
    fun `NowPlayingConsoleAppearance defaults and copy semantics stay consistent`() {
        val defaultAppearance = NowPlayingConsoleAppearance()
        assertEquals(Color(0xFF1D1E22), defaultAppearance.ambientColor)
        assertEquals(Color(0xFF1D1E22).luminance(), defaultAppearance.backdropShadowLuminance, 1e-6f)
        assertEquals(NowPlayingConsoleMetrics.Standard, defaultAppearance.metrics)
        assertEquals("now_playing", defaultAppearance.testTagPrefix)

        val customColor = Color(0xFF336699)
        val customAppearance = NowPlayingConsoleAppearance(ambientColor = customColor)
        assertEquals(customColor.luminance(), customAppearance.backdropShadowLuminance, 1e-6f)
        assertEquals(customAppearance, customAppearance.copy())
        assertEquals(customAppearance.hashCode(), customAppearance.copy().hashCode())
        assertNotEquals(customAppearance, customAppearance.copy(testTagPrefix = "mini"))
    }

    @Test
    fun `NowPlayingControlsConfig resolves Wide vs Standard metrics by compactSpacing and preserves defaults`() {
        val shadow = Color(0xFF121820)
        val wideConfig = NowPlayingControlsConfig(
            shadowColor = shadow,
            compactSpacing = true,
        )
        assertEquals(shadow, wideConfig.ambientColor)
        assertEquals(NowPlayingConsoleMetrics.Wide, wideConfig.consoleMetrics)
        assertTrue(wideConfig.showEmbeddedPlaybackConsole)
        assertEquals("now_playing_more_portrait", wideConfig.moreMenuAnchorId)
        assertEquals(NOW_PLAYING_CONTROLS_GOTO_ANCHOR_ID, wideConfig.goToMenuAnchorId)
        assertTrue(wideConfig.marqueeEnabled)
        assertEquals(0.dp, wideConfig.artworkHorizontalPadding)
        assertEquals(0.dp, wideConfig.controlsHorizontalPadding)
        assertTrue(wideConfig.loadOriginalArtwork)

        val standardConfig = NowPlayingControlsConfig(
            shadowColor = shadow,
            compactSpacing = false,
        )
        assertEquals(NowPlayingConsoleMetrics.Standard, standardConfig.consoleMetrics)
        assertEquals(standardConfig, standardConfig.copy())
        assertEquals(standardConfig.hashCode(), standardConfig.copy().hashCode())
        assertNotEquals(standardConfig, wideConfig)
    }

    @Test
    fun `NowPlayingConsoleActions and NowPlayingControlsChromeActions preserve equality and defaults`() {
        val noopLong: (Long) -> Unit = {}
        val noopFloat: (Float) -> Unit = {}
        val noopUnit: () -> Unit = {}
        val noopRect: (Rect) -> Unit = {}
        val noopMore: (Rect, String) -> Unit = { _, _ -> }

        val consoleActions1 = NowPlayingConsoleActions(
            onSeekTo = noopLong,
            onScrubInteraction = noopUnit,
            onVolumeChange = noopFloat,
            onQualityBadgeClick = noopUnit,
            onTogglePlayPause = noopUnit,
            onSkipPrevious = noopUnit,
            onSkipNext = noopUnit,
            onSeekBy = noopLong,
        )
        assertNull(consoleActions1.onQualityBadgeBoundsChanged)
        assertEquals(consoleActions1, consoleActions1.copy())
        assertEquals(consoleActions1.hashCode(), consoleActions1.copy().hashCode())
        assertNotEquals(consoleActions1, consoleActions1.copy(onQualityBadgeBoundsChanged = noopRect))

        val chromeActions1 = NowPlayingControlsChromeActions(
            onToggleFavoriteCurrent = noopUnit,
            onOpenMoreMenu = noopMore,
            onArtistClick = noopUnit,
        )
        assertNull(chromeActions1.onLongPressFavorite)
        assertNull(chromeActions1.onOpenGoToMenu)
        assertNull(chromeActions1.onHeroArtworkBoundsChanged)
        assertNull(chromeActions1.onGoToAnchorBoundsChanged)
        assertNull(chromeActions1.onArtworkClick)
        assertEquals(chromeActions1, chromeActions1.copy())
        assertEquals(chromeActions1.hashCode(), chromeActions1.copy().hashCode())
        assertNotEquals(chromeActions1, chromeActions1.copy(onArtworkClick = noopUnit))
    }

    @Test
    fun `NowPlayingControlsView and NowPlayingPlaybackConsole stay within 15 params with deferred providers top-level`() {
        val repoRoot = KotlinHygieneScanner.resolveRepoRoot()
        val controlsFile = File(
            repoRoot,
            "app/src/main/kotlin/com/amplayer/navidrome/ui/player/NowPlayingControlsView.kt",
        )
        val modelsFile = File(
            repoRoot,
            "app/src/main/kotlin/com/amplayer/navidrome/ui/player/NowPlayingControlsModels.kt",
        )
        val strippedControls = KotlinHygieneScanner.stripCommentsAndStrings(controlsFile.readText())
        val composables = KotlinHygieneScanner.parseComposableFunctions(
            relativePath = "app/src/main/kotlin/com/amplayer/navidrome/ui/player/NowPlayingControlsView.kt",
            stripped = strippedControls,
        )

        val controlsViewInfo = composables.single { it.functionName == "NowPlayingControlsView" }
        assertTrue(
            "NowPlayingControlsView must have <= 15 source parameters, found ${controlsViewInfo.paramCount}",
            controlsViewInfo.paramCount <= 15,
        )
        assertEquals(14, controlsViewInfo.paramCount)

        val consoleInfo = composables.single { it.functionName == "NowPlayingPlaybackConsole" }
        assertTrue(
            "NowPlayingPlaybackConsole must have <= 15 source parameters, found ${consoleInfo.paramCount}",
            consoleInfo.paramCount <= 15,
        )
        assertEquals(8, consoleInfo.paramCount)

        fun extractSignatureBlock(functionName: String): String {
            val start = strippedControls.indexOf("fun $functionName(")
            val end = strippedControls.indexOf(") {", startIndex = start)
            assertTrue("Expected signature for $functionName", start >= 0 && end > start)
            return strippedControls.substring(start, end)
        }

        val controlsSig = extractSignatureBlock("NowPlayingControlsView")
        val requiredControlsProviders = listOf(
            "expandProgress",
            "positionSource",
            "rootCoordinatesProvider",
            "hideArtworkForSubViewMorphProvider",
            "artworkShadowStrengthProvider",
        )
        for (param in requiredControlsProviders) {
            assertTrue(
                "Deferred provider `$param` must remain an explicit top-level parameter on NowPlayingControlsView",
                Regex("\\b$param\\s*:").containsMatchIn(controlsSig),
            )
        }

        val consoleSig = extractSignatureBlock("NowPlayingPlaybackConsole")
        assertTrue(
            "`positionSource` must remain an explicit top-level parameter on NowPlayingPlaybackConsole",
            Regex("\\bpositionSource\\s*:").containsMatchIn(consoleSig),
        )

        val holderFields = listOf(
            NowPlayingConsoleAppearance::class.java,
            NowPlayingConsoleActions::class.java,
            NowPlayingControlsConfig::class.java,
            NowPlayingControlsChromeActions::class.java,
        ).flatMap { clazz -> clazz.declaredFields.map { it.name } }.toSet()

        for (param in requiredControlsProviders) {
            assertFalse(
                "Deferred provider `$param` must NOT be bundled into any controls/console holder class",
                param in holderFields,
            )
        }

        val modelsSource = modelsFile.readText()
        assertTrue(
            Regex("@Immutable\\s+internal\\s+data\\s+class\\s+NowPlayingConsoleAppearance\\b").containsMatchIn(modelsSource),
        )
        assertTrue(
            Regex("@Stable\\s+internal\\s+data\\s+class\\s+NowPlayingConsoleActions\\b").containsMatchIn(modelsSource),
        )
        assertTrue(
            Regex("@Immutable\\s+internal\\s+data\\s+class\\s+NowPlayingControlsConfig\\b").containsMatchIn(modelsSource),
        )
        assertTrue(
            Regex("@Stable\\s+internal\\s+data\\s+class\\s+NowPlayingControlsChromeActions\\b").containsMatchIn(modelsSource),
        )
    }
}
