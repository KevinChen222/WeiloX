package com.amplayer.navidrome.ui.player

import androidx.compose.ui.geometry.Rect
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPalette
import com.amplayer.navidrome.core.lyrics.ui.LyricsUiState
import com.amplayer.navidrome.core.model.CrossfadeMode
import com.amplayer.navidrome.core.model.DitherMode
import com.amplayer.navidrome.core.model.DspSettings
import com.amplayer.navidrome.core.model.LimiterSettings
import com.amplayer.navidrome.core.model.ParametricEqSettings
import com.amplayer.navidrome.core.model.PeqBand
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.amplayer.navidrome.core.playback.dsp.EqualizerState
import com.amplayer.navidrome.hygiene.KotlinHygieneScanner
import com.amplayer.navidrome.ui.AmbientArtworkState
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NowPlayingPortraitStageModelsTest {

    @Test
    fun `resolveNowPlayingHasActiveExtras returns false for idle defaults and respects directBypass`() {
        val defaultSettings = PlaybackSettings()
        val defaultEq = EqualizerState()

        assertFalse(
            resolveNowPlayingHasActiveExtras(
                hasActiveSleepTimer = false,
                playbackSettings = defaultSettings,
                eqState = defaultEq,
                playbackSpeed = 1.0f,
            ),
        )

        // Direct bypass suppresses every DSP, EQ, speed, and crossfade indicator.
        val allEffectsBypassed = defaultSettings.copy(
            directBypass = true,
            crossfadeMode = CrossfadeMode.AUTOMIX,
            dspSettings = DspSettings(
                parametricEq = ParametricEqSettings(enabled = true, bands = listOf(PeqBand(gainDb = 3.0))),
                limiter = LimiterSettings(enabled = true),
                balance = 0.5f,
                mono = true,
                crossfeed = 0.5f,
                dither = DitherMode.TPDF,
            ),
        )
        assertFalse(
            resolveNowPlayingHasActiveExtras(
                hasActiveSleepTimer = false,
                playbackSettings = allEffectsBypassed,
                eqState = EqualizerState(isEnabled = true),
                playbackSpeed = 1.5f,
            ),
        )

        // Sleep timer remains active even when direct bypass is enabled.
        assertTrue(
            resolveNowPlayingHasActiveExtras(
                hasActiveSleepTimer = true,
                playbackSettings = allEffectsBypassed,
                eqState = defaultEq,
                playbackSpeed = 1.0f,
            ),
        )
    }

    @Test
    fun `resolveNowPlayingHasActiveExtras activates for each non-bypassed audio effect and honors thresholds`() {
        val baseSettings = PlaybackSettings()
        val baseEq = EqualizerState()

        // Graphic equalizer enabled
        assertTrue(
            resolveNowPlayingHasActiveExtras(
                hasActiveSleepTimer = false,
                playbackSettings = baseSettings,
                eqState = EqualizerState(isEnabled = true),
                playbackSpeed = 1.0f,
            ),
        )

        // Parametric EQ requires both enabled = true and non-empty bands
        assertFalse(
            resolveNowPlayingHasActiveExtras(
                hasActiveSleepTimer = false,
                playbackSettings = baseSettings.copy(
                    dspSettings = DspSettings(parametricEq = ParametricEqSettings(enabled = true, bands = emptyList())),
                ),
                eqState = baseEq,
                playbackSpeed = 1.0f,
            ),
        )
        assertFalse(
            resolveNowPlayingHasActiveExtras(
                hasActiveSleepTimer = false,
                playbackSettings = baseSettings.copy(
                    dspSettings = DspSettings(
                        parametricEq = ParametricEqSettings(enabled = false, bands = listOf(PeqBand(gainDb = 2.0))),
                    ),
                ),
                eqState = baseEq,
                playbackSpeed = 1.0f,
            ),
        )
        assertTrue(
            resolveNowPlayingHasActiveExtras(
                hasActiveSleepTimer = false,
                playbackSettings = baseSettings.copy(
                    dspSettings = DspSettings(
                        parametricEq = ParametricEqSettings(enabled = true, bands = listOf(PeqBand(gainDb = 2.0))),
                    ),
                ),
                eqState = baseEq,
                playbackSpeed = 1.0f,
            ),
        )

        // Crossfeed threshold (> 0.001f)
        assertFalse(
            resolveNowPlayingHasActiveExtras(
                hasActiveSleepTimer = false,
                playbackSettings = baseSettings.copy(dspSettings = DspSettings(crossfeed = 0.001f)),
                eqState = baseEq,
                playbackSpeed = 1.0f,
            ),
        )
        assertTrue(
            resolveNowPlayingHasActiveExtras(
                hasActiveSleepTimer = false,
                playbackSettings = baseSettings.copy(dspSettings = DspSettings(crossfeed = 0.002f)),
                eqState = baseEq,
                playbackSpeed = 1.0f,
            ),
        )

        // Balance threshold (abs > 0.001f) for both left and right channels
        assertFalse(
            resolveNowPlayingHasActiveExtras(
                hasActiveSleepTimer = false,
                playbackSettings = baseSettings.copy(dspSettings = DspSettings(balance = 0.001f)),
                eqState = baseEq,
                playbackSpeed = 1.0f,
            ),
        )
        assertFalse(
            resolveNowPlayingHasActiveExtras(
                hasActiveSleepTimer = false,
                playbackSettings = baseSettings.copy(dspSettings = DspSettings(balance = -0.001f)),
                eqState = baseEq,
                playbackSpeed = 1.0f,
            ),
        )
        assertTrue(
            resolveNowPlayingHasActiveExtras(
                hasActiveSleepTimer = false,
                playbackSettings = baseSettings.copy(dspSettings = DspSettings(balance = 0.002f)),
                eqState = baseEq,
                playbackSpeed = 1.0f,
            ),
        )
        assertTrue(
            resolveNowPlayingHasActiveExtras(
                hasActiveSleepTimer = false,
                playbackSettings = baseSettings.copy(dspSettings = DspSettings(balance = -0.002f)),
                eqState = baseEq,
                playbackSpeed = 1.0f,
            ),
        )

        // Mono downmix, limiter, and TPDF dither
        assertTrue(
            resolveNowPlayingHasActiveExtras(
                hasActiveSleepTimer = false,
                playbackSettings = baseSettings.copy(dspSettings = DspSettings(mono = true)),
                eqState = baseEq,
                playbackSpeed = 1.0f,
            ),
        )
        assertTrue(
            resolveNowPlayingHasActiveExtras(
                hasActiveSleepTimer = false,
                playbackSettings = baseSettings.copy(dspSettings = DspSettings(limiter = LimiterSettings(enabled = true))),
                eqState = baseEq,
                playbackSpeed = 1.0f,
            ),
        )
        assertTrue(
            resolveNowPlayingHasActiveExtras(
                hasActiveSleepTimer = false,
                playbackSettings = baseSettings.copy(dspSettings = DspSettings(dither = DitherMode.TPDF)),
                eqState = baseEq,
                playbackSpeed = 1.0f,
            ),
        )

        // Playback speed tolerance (abs(speed - 1.0f) > 0.02f)
        assertFalse(
            resolveNowPlayingHasActiveExtras(
                hasActiveSleepTimer = false,
                playbackSettings = baseSettings,
                eqState = baseEq,
                playbackSpeed = 1.015f,
            ),
        )
        assertFalse(
            resolveNowPlayingHasActiveExtras(
                hasActiveSleepTimer = false,
                playbackSettings = baseSettings,
                eqState = baseEq,
                playbackSpeed = 0.985f,
            ),
        )
        assertTrue(
            resolveNowPlayingHasActiveExtras(
                hasActiveSleepTimer = false,
                playbackSettings = baseSettings,
                eqState = baseEq,
                playbackSpeed = 1.05f,
            ),
        )
        assertTrue(
            resolveNowPlayingHasActiveExtras(
                hasActiveSleepTimer = false,
                playbackSettings = baseSettings,
                eqState = baseEq,
                playbackSpeed = 0.95f,
            ),
        )

        // Crossfade fixed and Automix modes
        assertTrue(
            resolveNowPlayingHasActiveExtras(
                hasActiveSleepTimer = false,
                playbackSettings = baseSettings.withCrossfadeMode(CrossfadeMode.FIXED, fixedDurationSec = 4),
                eqState = baseEq,
                playbackSpeed = 1.0f,
            ),
        )
        assertTrue(
            resolveNowPlayingHasActiveExtras(
                hasActiveSleepTimer = false,
                playbackSettings = baseSettings.withCrossfadeMode(CrossfadeMode.AUTOMIX),
                eqState = baseEq,
                playbackSpeed = 1.0f,
            ),
        )
    }

    @Test
    fun `portrait stage state and action holders preserve structural equality and copy semantics`() {
        val song = Song(
            id = "song-1",
            serverId = ServerId("srv-1"),
            title = "Track One",
            displayArtist = "Artist",
            albumTitle = "Album",
            albumId = "alb-1",
            durationMs = 240_000L,
        )
        val media1 = NowPlayingStageMediaState(
            currentSong = song,
            playbackState = PlaybackUiState(currentSong = song, isPlaying = true),
            playbackSettings = PlaybackSettings(),
            lyricsState = LyricsUiState(song = song),
            mediaInfo = PlayerMediaInfo(badgeLabel = "Lossless", isAtmos = false),
            ambient = AmbientArtworkState(palette = ArtworkPalette.DefaultStandard),
        )
        val media2 = media1.copy()
        assertEquals(media1, media2)
        assertEquals(media1.hashCode(), media2.hashCode())
        assertNotEquals(media1, media1.copy(currentSong = null))

        val chrome1 = NowPlayingPortraitChromeState(
            isExpanded = true,
            isMorphSettled = true,
            isMenuBackdropActive = false,
            volumeLevel = 0.65f,
            eqState = EqualizerState(),
            hasActiveSleepTimer = false,
            showExtrasSheet = false,
            showHifiDspSheet = false,
            subView = NowPlayingSubView.CONTROLS,
            activeDetailTargetPanel = NowPlayingDetailSwitchMath.Panel.QUEUE,
            lyricsControlsShown = true,
            compactHeaderArtRect = Rect(12f, 24f, 80f, 92f),
        )
        assertEquals(120f, chrome1.preferredHighRefreshRateHz, 1e-6f)
        assertEquals(chrome1, chrome1.copy())
        assertNotEquals(chrome1, chrome1.copy(subView = NowPlayingSubView.LYRICS))

        val noopSubView: (NowPlayingSubView) -> Unit = {}
        val noopRect: (Rect) -> Unit = {}
        val noopFloat: (Float) -> Unit = {}
        val noopUnit: () -> Unit = {}
        val noopMore: (Rect, String) -> Unit = { _, _ -> }
        val noopGoToMenu: (Rect?, Boolean, String) -> Unit = { _, _, _ -> }
        val noopBool: (Boolean) -> Unit = {}
        val noopInt: (Int) -> Unit = {}
        val noopNullableInt: (Int?) -> Unit = {}

        val actions1 = NowPlayingPortraitStageActions(
            onSubViewChange = noopSubView,
            onCompactHeaderArtRectChanged = noopRect,
            onControlsGoToAnchorRectChanged = noopRect,
            onCompactGoToAnchorRectChanged = noopRect,
            onQualityBadgeAnchorRectChanged = noopRect,
            onExtrasAnchorRectChanged = noopRect,
            onVolumeChange = noopFloat,
            onOpenQualityDialog = noopUnit,
            onOpenExtrasSheet = noopUnit,
            onOpenArtworkViewer = noopUnit,
            onOpenMoreMenu = noopMore,
            onOpenGoToMenu = noopGoToMenu,
            onOpenGoToSheet = noopBool,
            onLyricsControlsInteraction = noopUnit,
            onActiveLyricsLineIndexChanged = noopInt,
            onOpenShareSheet = noopNullableInt,
        )
        val actions2 = actions1.copy()
        assertEquals(actions1, actions2)
        assertEquals(actions1.hashCode(), actions2.hashCode())
        assertNotEquals(actions1, actions1.copy(onHeroArtworkBoundsChanged = noopRect))
    }

    @Test
    fun `NowPlayingPortraitStage stays within 15 parameters and keeps all high-frequency providers top-level`() {
        val repoRoot = KotlinHygieneScanner.resolveRepoRoot()
        val stageFile = File(
            repoRoot,
            "app/src/main/kotlin/com/amplayer/navidrome/ui/player/NowPlayingPortraitStage.kt",
        )
        val modelsFile = File(
            repoRoot,
            "app/src/main/kotlin/com/amplayer/navidrome/ui/player/NowPlayingPortraitStageModels.kt",
        )
        val stageSource = stageFile.readText()
        val strippedStage = KotlinHygieneScanner.stripCommentsAndStrings(stageSource)
        val composables = KotlinHygieneScanner.parseComposableFunctions(
            relativePath = "app/src/main/kotlin/com/amplayer/navidrome/ui/player/NowPlayingPortraitStage.kt",
            stripped = strippedStage,
        )
        val stageInfo = composables.single { it.functionName == "NowPlayingPortraitStage" }
        assertTrue(
            "NowPlayingPortraitStage must have <= 15 source parameters, found ${stageInfo.paramCount}",
            stageInfo.paramCount <= 15,
        )
        assertEquals(15, stageInfo.paramCount)

        // Verify all 8 high-frequency / provider / state-machine parameters stay explicit top-level params.
        val signatureStart = strippedStage.indexOf("fun NowPlayingPortraitStage(")
        val signatureEnd = strippedStage.indexOf(") {", startIndex = signatureStart)
        assertTrue("Expected NowPlayingPortraitStage parameter list", signatureStart >= 0 && signatureEnd > signatureStart)
        val signatureBlock = strippedStage.substring(signatureStart, signatureEnd)

        val requiredTopLevelParams = listOf(
            "positionProvider",
            "positionSource",
            "expandProgress",
            "detailProgress",
            "detailPanelProgressProvider",
            "controlsFadeShiftProvider",
            "lyricsControlsState",
            "rootCoordinatesProvider",
        )
        for (param in requiredTopLevelParams) {
            assertTrue(
                "High-frequency parameter `$param` must stay an explicit top-level parameter of NowPlayingPortraitStage",
                Regex("\\b$param\\s*:").containsMatchIn(signatureBlock),
            )
        }

        // Verify none of the 8 high-frequency providers are bundled inside any of the 3 holder classes.
        val holderFields = listOf(
            NowPlayingStageMediaState::class.java,
            NowPlayingPortraitChromeState::class.java,
            NowPlayingPortraitStageActions::class.java,
        ).flatMap { clazz -> clazz.declaredFields.map { it.name } }.toSet()

        for (param in requiredTopLevelParams) {
            assertFalse(
                "High-frequency parameter `$param` must NOT be bundled into any portrait stage holder class",
                param in holderFields,
            )
        }

        // Verify Compose stability annotations on all 3 holders in source.
        val modelsSource = modelsFile.readText()
        assertTrue(
            "NowPlayingStageMediaState must be annotated @Immutable",
            Regex("@Immutable\\s+internal\\s+data\\s+class\\s+NowPlayingStageMediaState\\b").containsMatchIn(modelsSource),
        )
        assertTrue(
            "NowPlayingPortraitChromeState must be annotated @Immutable",
            Regex("@Immutable\\s+internal\\s+data\\s+class\\s+NowPlayingPortraitChromeState\\b").containsMatchIn(modelsSource),
        )
        assertTrue(
            "NowPlayingPortraitStageActions must be annotated @Stable",
            Regex("@Stable\\s+internal\\s+data\\s+class\\s+NowPlayingPortraitStageActions\\b").containsMatchIn(modelsSource),
        )
    }

    @Test
    fun `computeDetailPanelContentAlpha delays dynamic open fade-in and fades out early on close while preserving static ramp`() {
        // Static artwork (dynamicBlend = 0f) keeps legacy [0.08, 0.90] linear ramp in both directions.
        for (closing in listOf(false, true)) {
            assertEquals(0f, computeDetailPanelContentAlpha(0f, 0f, closing), 1e-5f)
            assertEquals(0f, computeDetailPanelContentAlpha(0.08f, 0f, closing), 1e-5f)
            assertEquals(0.5f, computeDetailPanelContentAlpha(0.49f, 0f, closing), 1e-4f)
            assertEquals(1f, computeDetailPanelContentAlpha(0.90f, 0f, closing), 1e-5f)
            assertEquals(1f, computeDetailPanelContentAlpha(1f, 0f, closing), 1e-5f)
        }

        // Dynamic artwork OPEN (0 -> 1): delayed fade-in across [0.62, 0.94] (strictly 0f for p <= 0.62).
        assertEquals(0f, computeDetailPanelContentAlpha(0f, 1f, isClosingToControls = false), 1e-5f)
        assertEquals(0f, computeDetailPanelContentAlpha(0.34f, 1f, isClosingToControls = false), 1e-5f)
        assertEquals(0f, computeDetailPanelContentAlpha(0.62f, 1f, isClosingToControls = false), 1e-5f)
        assertEquals(0.5f, computeDetailPanelContentAlpha(0.78f, 1f, isClosingToControls = false), 1e-3f)
        assertEquals(1f, computeDetailPanelContentAlpha(0.94f, 1f, isClosingToControls = false), 1e-5f)
        assertEquals(1f, computeDetailPanelContentAlpha(1f, 1f, isClosingToControls = false), 1e-5f)

        // Dynamic artwork CLOSE (1 -> 0): early fade-out across [0.96, 0.70].
        assertEquals(1f, computeDetailPanelContentAlpha(1f, 1f, isClosingToControls = true), 1e-5f)
        assertEquals(1f, computeDetailPanelContentAlpha(0.96f, 1f, isClosingToControls = true), 1e-5f)
        assertEquals(0.5f, computeDetailPanelContentAlpha(0.83f, 1f, isClosingToControls = true), 1e-3f)
        assertEquals(0f, computeDetailPanelContentAlpha(0.70f, 1f, isClosingToControls = true), 1e-5f)
        assertEquals(0f, computeDetailPanelContentAlpha(0f, 1f, isClosingToControls = true), 1e-5f)

        // Intermediate blend smoothly interpolates between static and dynamic curves.
        val staticAt70 = computeDetailPanelContentAlpha(0.70f, 0f, isClosingToControls = true)
        val midBlendAt70 = computeDetailPanelContentAlpha(0.70f, 0.5f, isClosingToControls = true)
        assertTrue(midBlendAt70 > 0f && midBlendAt70 < staticAt70)

        // Non-finite inputs are safely clamped to [0, 1].
        assertEquals(0f, computeDetailPanelContentAlpha(Float.NaN, 1f, isClosingToControls = false), 1e-5f)
        assertEquals((0.20f - 0.08f) / 0.82f, computeDetailPanelContentAlpha(0.20f, Float.NaN, isClosingToControls = false), 1e-4f)
    }

    @Test
    fun `D4_6 portrait morph helpers defer background prewarm until threshold while preserving depth-of-field blur from Frame 0`() {
        val blurredLyrics = LyricsUiState(inactiveLineBlurEnabled = true)
        val unblurredLyrics = LyricsUiState(inactiveLineBlurEnabled = false)

        // Background TextMeasurer prewarm deferral threshold (0.88f): deferred while !isMorphSettled,
        // below 0.88f, or non-finite; cleared once settled and detailProgress >= 0.88f.
        assertEquals(0.88f, LYRICS_SUBVIEW_PREWARM_DEFER_THRESHOLD, 1e-6f)
        assertTrue(isPortraitLyricsBackgroundPrewarmDeferred(isMorphSettled = false, detailProgress = 0f))
        assertTrue(isPortraitLyricsBackgroundPrewarmDeferred(isMorphSettled = false, detailProgress = 0.88f))
        assertTrue(isPortraitLyricsBackgroundPrewarmDeferred(isMorphSettled = false, detailProgress = 1f))
        assertTrue(isPortraitLyricsBackgroundPrewarmDeferred(isMorphSettled = false, detailProgress = Float.NaN))

        assertTrue(isPortraitLyricsBackgroundPrewarmDeferred(isMorphSettled = true, detailProgress = 0f))
        assertTrue(isPortraitLyricsBackgroundPrewarmDeferred(isMorphSettled = true, detailProgress = 0.50f))
        assertTrue(isPortraitLyricsBackgroundPrewarmDeferred(isMorphSettled = true, detailProgress = 0.879f))
        assertTrue(isPortraitLyricsBackgroundPrewarmDeferred(isMorphSettled = true, detailProgress = Float.NaN))
        assertTrue(isPortraitLyricsBackgroundPrewarmDeferred(isMorphSettled = true, detailProgress = Float.NEGATIVE_INFINITY))
        assertTrue(isPortraitLyricsBackgroundPrewarmDeferred(isMorphSettled = true, detailProgress = Float.POSITIVE_INFINITY))
        assertFalse(isPortraitLyricsBackgroundPrewarmDeferred(isMorphSettled = true, detailProgress = 0.88f))
        assertFalse(isPortraitLyricsBackgroundPrewarmDeferred(isMorphSettled = true, detailProgress = 0.95f))
        assertFalse(isPortraitLyricsBackgroundPrewarmDeferred(isMorphSettled = true, detailProgress = 1f))

        // Mounted lyrics rows must preserve user's inactiveLineBlurEnabled from Frame 0 across
        // unsettled expand morphs and sub-view opening springs (detailProgress < 0.88f).
        assertEquals(blurredLyrics, resolvePortraitMorphLyricsState(blurredLyrics, isMorphSettled = false))
        assertTrue(resolvePortraitMorphLyricsState(blurredLyrics, isMorphSettled = false, isSubViewMorphing = true).inactiveLineBlurEnabled)
        assertTrue(resolvePortraitMorphLyricsState(blurredLyrics, isMorphSettled = true).inactiveLineBlurEnabled)
        assertTrue(
            resolvePortraitMorphLyricsState(
                blurredLyrics,
                isMorphSettled = true,
                isSubViewMorphing = isPortraitLyricsBackgroundPrewarmDeferred(isMorphSettled = true, detailProgress = 0.75f),
            ).inactiveLineBlurEnabled,
        )
        assertTrue(
            resolvePortraitMorphLyricsState(
                blurredLyrics,
                isMorphSettled = true,
                isSubViewMorphing = isPortraitLyricsBackgroundPrewarmDeferred(isMorphSettled = true, detailProgress = 0.88f),
            ).inactiveLineBlurEnabled,
        )
        assertEquals(unblurredLyrics, resolvePortraitMorphLyricsState(unblurredLyrics, isMorphSettled = false))
        assertFalse(
            resolvePortraitMorphLyricsState(
                unblurredLyrics,
                isMorphSettled = false,
                isSubViewMorphing = isPortraitLyricsBackgroundPrewarmDeferred(isMorphSettled = false, detailProgress = 0.50f),
            ).inactiveLineBlurEnabled,
        )
        assertEquals(
            unblurredLyrics,
            resolvePortraitMorphLyricsState(
                unblurredLyrics,
                isMorphSettled = true,
                isSubViewMorphing = isPortraitLyricsBackgroundPrewarmDeferred(isMorphSettled = true, detailProgress = 0.75f),
            ),
        )
        assertFalse(
            resolvePortraitMorphLyricsState(
                unblurredLyrics,
                isMorphSettled = true,
                isSubViewMorphing = isPortraitLyricsBackgroundPrewarmDeferred(isMorphSettled = true, detailProgress = 0.88f),
            ).inactiveLineBlurEnabled,
        )

        // BUG-06: Lyrics slot stays active even while sub-view morphing is in progress once expanded + morph settled on LYRICS.
        assertFalse(resolvePortraitLyricsSlotActive(isExpanded = true, isMorphSettled = false, subView = NowPlayingSubView.LYRICS))
        assertFalse(resolvePortraitLyricsSlotActive(isExpanded = false, isMorphSettled = true, subView = NowPlayingSubView.LYRICS))
        assertFalse(resolvePortraitLyricsSlotActive(isExpanded = true, isMorphSettled = true, subView = NowPlayingSubView.QUEUE))
        assertFalse(resolvePortraitLyricsSlotActive(isExpanded = true, isMorphSettled = true, subView = NowPlayingSubView.CONTROLS))
        assertTrue(
            resolvePortraitLyricsSlotActive(
                isExpanded = true,
                isMorphSettled = true,
                subView = NowPlayingSubView.LYRICS,
                isSubViewMorphing = true,
            ),
        )
        assertTrue(
            resolvePortraitLyricsSlotActive(
                isExpanded = true,
                isMorphSettled = true,
                subView = NowPlayingSubView.LYRICS,
                isSubViewMorphing = false,
            ),
        )
    }
}
