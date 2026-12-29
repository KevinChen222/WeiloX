package com.amplayer.navidrome.ui

import com.amplayer.navidrome.core.model.AuthMode
import com.amplayer.navidrome.core.model.EndpointRouteMode
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.ui.server.ServerEndpointDraft
import com.amplayer.navidrome.ui.server.ServerEndpointDraftLogic
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.designsystem.theme.AlbumBackdropPalette
import com.amplayer.navidrome.core.liquidglass.physics.resolveDualContrastGlassContourParams
import com.amplayer.navidrome.ui.album.ALBUM_HERO_METADATA_MIN_HEIGHT
import com.amplayer.navidrome.ui.album.ALBUM_HERO_METADATA_TOP_SPACING
import com.amplayer.navidrome.ui.album.ALBUM_TRACK_DIVIDER_START_INDENT
import com.amplayer.navidrome.ui.album.ALBUM_TRACK_NUMBER_SLOT_WIDTH
import com.amplayer.navidrome.ui.album.resolveAlbumTrackDividerStartIndent
import com.amplayer.navidrome.ui.album.resolveAlbumTrackNumberSlotWidth
import com.amplayer.navidrome.ui.album.shouldReserveAlbumHeroMetadataSlot
import com.amplayer.navidrome.ui.artwork.AlbumDetailCumulativeScrollTracker
import com.amplayer.navidrome.ui.artwork.AlbumDetailObservedItemMetric
import com.amplayer.navidrome.ui.artwork.computeAlbumDetailStageAccentVisibility
import com.amplayer.navidrome.ui.artwork.computeAlbumDetailStageScrollTranslationPx
import com.amplayer.navidrome.ui.artwork.computeFrozenFrameCaptureSize
import com.amplayer.navidrome.ui.artwork.isAlbumDetailStageClearedOffScreen
import com.amplayer.navidrome.ui.artwork.resolveAlbumDetailCornerGlassSpec
import com.amplayer.navidrome.ui.artwork.resolveAlbumDetailInkPaletteForBlend
import com.amplayer.navidrome.ui.artwork.resolveAlbumDetailTopBarTitleHorizontalClearance
import com.amplayer.navidrome.ui.artwork.resolvePublishedDynamicArtworkBlend
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AlbumDetailTrackListStateTest {

    @Test
    fun emptyAndLoadingResolvesToLoadingState() {
        assertEquals(
            AlbumDetailTrackListState.LOADING,
            resolveAlbumDetailTrackListState(
                hasSongs = false,
                isLoading = true,
                errorMessage = null,
                offlineMode = false,
            ),
        )
        assertEquals(
            AlbumDetailTrackListState.LOADING,
            resolveAlbumDetailTrackListState(
                hasSongs = false,
                isLoading = true,
                errorMessage = "stale error",
                offlineMode = true,
            ),
        )
    }

    @Test
    fun emptyWithNonBlankErrorResolvesToEmptyErrorState() {
        assertEquals(
            AlbumDetailTrackListState.EMPTY_ERROR,
            resolveAlbumDetailTrackListState(
                hasSongs = false,
                isLoading = false,
                errorMessage = "服务器请求过于频繁",
                offlineMode = false,
            ),
        )
        assertEquals(
            AlbumDetailTrackListState.EMPTY_ERROR,
            resolveAlbumDetailTrackListState(
                hasSongs = false,
                isLoading = false,
                errorMessage = "连接超时",
                offlineMode = true,
            ),
        )
    }

    @Test
    fun emptyWithoutErrorRespectsOfflineModeAndTreatsBlankErrorAsAbsent() {
        assertEquals(
            AlbumDetailTrackListState.EMPTY_OFFLINE,
            resolveAlbumDetailTrackListState(
                hasSongs = false,
                isLoading = false,
                errorMessage = null,
                offlineMode = true,
            ),
        )
        assertEquals(
            AlbumDetailTrackListState.EMPTY_OFFLINE,
            resolveAlbumDetailTrackListState(
                hasSongs = false,
                isLoading = false,
                errorMessage = "   ",
                offlineMode = true,
            ),
        )
        assertEquals(
            AlbumDetailTrackListState.EMPTY_NO_TRACKS,
            resolveAlbumDetailTrackListState(
                hasSongs = false,
                isLoading = false,
                errorMessage = null,
                offlineMode = false,
            ),
        )
        assertEquals(
            AlbumDetailTrackListState.EMPTY_NO_TRACKS,
            resolveAlbumDetailTrackListState(
                hasSongs = false,
                isLoading = false,
                errorMessage = "",
                offlineMode = false,
            ),
        )
    }

    @Test
    fun cachedSongsAlwaysResolveToContentEvenWhenLoadingOrRefreshFailed() {
        assertEquals(
            AlbumDetailTrackListState.CONTENT,
            resolveAlbumDetailTrackListState(
                hasSongs = true,
                isLoading = false,
                errorMessage = null,
                offlineMode = false,
            ),
        )
        assertEquals(
            AlbumDetailTrackListState.CONTENT,
            resolveAlbumDetailTrackListState(
                hasSongs = true,
                isLoading = true,
                errorMessage = null,
                offlineMode = false,
            ),
        )
        assertEquals(
            AlbumDetailTrackListState.CONTENT,
            resolveAlbumDetailTrackListState(
                hasSongs = true,
                isLoading = false,
                errorMessage = "刷新失败：503",
                offlineMode = false,
            ),
        )
    }

    @Test
    fun buildServerDraftPropagatesBackgroundCatalogSyncPreference() {
        val endpoint = listOf(ServerEndpointDraft(id = "ep-1", url = "https://music.example.com"))

        val defaultNew = ServerEndpointDraftLogic.buildServerDraft(
            existingServer = null,
            name = "Home",
            endpoints = endpoint,
            routeMode = EndpointRouteMode.AUTO,
            preferredEndpointId = null,
            username = "alice",
            secret = "secret",
            authMode = AuthMode.SUBSONIC_TOKEN_SALT,
        )
        assertTrue(defaultNew.backgroundCatalogSyncEnabled)

        val disabledNew = ServerEndpointDraftLogic.buildServerDraft(
            existingServer = null,
            name = "Shared",
            endpoints = endpoint,
            routeMode = EndpointRouteMode.AUTO,
            preferredEndpointId = null,
            username = "alice",
            secret = "secret",
            authMode = AuthMode.SUBSONIC_TOKEN_SALT,
            backgroundCatalogSyncEnabled = false,
        )
        assertFalse(disabledNew.backgroundCatalogSyncEnabled)

        val existingDisabled = ServerConfig(
            id = ServerId("srv-1"),
            name = "Shared",
            primaryUrl = "https://music.example.com",
            username = "alice",
            authMode = AuthMode.SUBSONIC_TOKEN_SALT,
            backgroundCatalogSyncEnabled = false,
        )
        val preservedFromExisting = ServerEndpointDraftLogic.buildServerDraft(
            existingServer = existingDisabled,
            name = "Shared",
            endpoints = endpoint,
            routeMode = EndpointRouteMode.AUTO,
            preferredEndpointId = null,
            username = "alice",
            secret = "",
            authMode = AuthMode.SUBSONIC_TOKEN_SALT,
        )
        assertFalse(preservedFromExisting.backgroundCatalogSyncEnabled)
    }

    @Test
    fun albumTopScrimAlphaStaysZeroAtRestAndRampsSmoothlyOnScroll() {
        assertEquals(0f, computeAlbumTopScrimAlpha(0, 0, rampPx = 54f), 1e-5f)
        assertEquals(0f, computeAlbumTopScrimAlpha(0, -10, rampPx = 54f), 1e-5f)
        assertEquals(0.5f, computeAlbumTopScrimAlpha(0, 27, rampPx = 54f), 1e-5f)
        assertEquals(1f, computeAlbumTopScrimAlpha(0, 54, rampPx = 54f), 1e-5f)
        assertEquals(1f, computeAlbumTopScrimAlpha(0, 120, rampPx = 54f), 1e-5f)
        assertEquals(1f, computeAlbumTopScrimAlpha(1, 0, rampPx = 54f), 1e-5f)
    }

    @Test
    fun albumTopScrimAlphaDelaysActivationUntilStartOffsetThreshold() {
        assertEquals(0f, computeAlbumTopScrimAlpha(0, 0, rampPx = 192f, startOffsetPx = 216f), 1e-5f)
        assertEquals(0f, computeAlbumTopScrimAlpha(0, 54, rampPx = 192f, startOffsetPx = 216f), 1e-5f)
        assertEquals(0f, computeAlbumTopScrimAlpha(0, 216, rampPx = 192f, startOffsetPx = 216f), 1e-5f)
        assertEquals(0.5f, computeAlbumTopScrimAlpha(0, 312, rampPx = 192f, startOffsetPx = 216f), 1e-5f)
        assertEquals(1f, computeAlbumTopScrimAlpha(0, 408, rampPx = 192f, startOffsetPx = 216f), 1e-5f)
        assertEquals(1f, computeAlbumTopScrimAlpha(1, 0, rampPx = 192f, startOffsetPx = 216f), 1e-5f)
    }

    @Test
    fun albumDetailInkPaletteInterpolatesContinuouslyWithoutThresholdInvertFlash() {
        val lightStaticBackdrop = AlbumBackdropPalette(
            coverArtId = "cov-light",
            backgroundColor = Color(0xFFF5F5F7),
            isLightBackdrop = true,
            isAchromatic = true,
            tone = 96f,
        )
        val atZero = resolveAlbumDetailInkPaletteForBlend(lightStaticBackdrop, meltIsLightBackdrop = false, blend = 0f)
        val at44 = resolveAlbumDetailInkPaletteForBlend(lightStaticBackdrop, meltIsLightBackdrop = false, blend = 0.44f)
        val at45 = resolveAlbumDetailInkPaletteForBlend(lightStaticBackdrop, meltIsLightBackdrop = false, blend = 0.45f)
        val atOne = resolveAlbumDetailInkPaletteForBlend(lightStaticBackdrop, meltIsLightBackdrop = false, blend = 1f)

        assertEquals(Color(0xFF0A0A0C), atZero.primaryInk)
        assertEquals(Color.White, atOne.primaryInk)
        // Must vary by ~1% between 0.44 and 0.45 instead of snapping from black to white!
        val deltaRed = kotlin.math.abs(at45.primaryInk.red - at44.primaryInk.red)
        assertTrue("Primary ink jumped abruptly at 0.44->0.45 (deltaRed=$deltaRed)", deltaRed < 0.02f)
        assertTrue("Mid-blend primary ink should be genuinely interpolated", at45.primaryInk.red in 0.40f..0.52f)

        // Play pill, hero border, shadow alpha, and action highlight also interpolate continuously across 0.49->0.51
        val meltBg = Color(0xFF1A2538)
        val at49 = resolveAlbumDetailInkPaletteForBlend(lightStaticBackdrop, meltIsLightBackdrop = false, blend = 0.49f, meltBackdropColor = meltBg)
        val at51 = resolveAlbumDetailInkPaletteForBlend(lightStaticBackdrop, meltIsLightBackdrop = false, blend = 0.51f, meltBackdropColor = meltBg)
        val fullAnim = resolveAlbumDetailInkPaletteForBlend(lightStaticBackdrop, meltIsLightBackdrop = false, blend = 1f, meltBackdropColor = meltBg)

        assertEquals(Color.Black.copy(alpha = 0.10f), atZero.playContainer)
        assertEquals(Color.White, fullAnim.playContainer)
        assertEquals(meltBg, fullAnim.playContent)
        assertEquals(0.34f, atZero.heroShadowBaseAlpha, 1e-4f)
        assertEquals(0.42f, fullAnim.heroShadowBaseAlpha, 1e-4f)
        assertTrue("Play container snapped at 0.50", kotlin.math.abs(at51.playContainer.alpha - at49.playContainer.alpha) < 0.03f)
        assertTrue("Play content snapped at 0.50", kotlin.math.abs(at51.playContent.blue - at49.playContent.blue) < 0.03f)
        assertTrue("Hero border snapped at 0.50", kotlin.math.abs(at51.heroBorderColor.red - at49.heroBorderColor.red) < 0.03f)
        assertTrue("Action highlight snapped at 0.50", kotlin.math.abs(at51.actionHighlightColor.red - at49.actionHighlightColor.red) < 0.03f)
        assertTrue("Hero shadow alpha snapped at 0.50", kotlin.math.abs(at51.heroShadowBaseAlpha - at49.heroShadowBaseAlpha) < 0.01f)
    }

    @Test
    fun albumDetailCumulativeScrollTrackerIsStrictlyC0ContinuousAcrossIndexTransitions() {
        val tracker = AlbumDetailCumulativeScrollTracker()
        val itemHeights = listOf(1485, 1, 156, 156, 156) // hero + 1px top divider + track rows
        val totalScrollable = itemHeights.sum()
        var previousOffset = -1f

        // Simulate 1px-by-1px scroll down across item 0 -> 1 -> 2 -> 3 -> 4
        for (px in 0 until totalScrollable) {
            var remaining = px
            var firstIdx = 0
            while (firstIdx < itemHeights.lastIndex && remaining >= itemHeights[firstIdx]) {
                remaining -= itemHeights[firstIdx]
                firstIdx++
            }
            val visible = (firstIdx..minOf(firstIdx + 3, itemHeights.lastIndex)).map { idx ->
                AlbumDetailObservedItemMetric(index = idx, sizePx = itemHeights[idx])
            }
            val computed = tracker.computeCumulativeScrollOffsetPx(
                firstVisibleItemIndex = firstIdx,
                firstVisibleItemScrollOffsetPx = remaining,
                visibleItems = visible,
                fallbackFirstItemHeightPx = 2400f,
            )
            assertEquals("Exact cumulative pixel offset failed at px=$px (idx=$firstIdx)", px.toFloat(), computed, 1e-4f)
            if (previousOffset >= 0f) {
                assertEquals("Discontinuous step jump at px=$px", 1f, computed - previousOffset, 1e-4f)
            }
            previousOffset = computed
        }

        // Scroll back UP across 2 -> 1 -> 0 boundary with zero jump
        val atIdx1Zero = tracker.computeCumulativeScrollOffsetPx(1, 0, listOf(AlbumDetailObservedItemMetric(1, 1)))
        val atIdx0Last = tracker.computeCumulativeScrollOffsetPx(0, 1484, listOf(AlbumDetailObservedItemMetric(0, 1485)))
        assertEquals(1485f, atIdx1Zero, 1e-4f)
        assertEquals(1484f, atIdx0Last, 1e-4f)
        assertEquals(1f, atIdx1Zero - atIdx0Last, 1e-4f)

        // Growable primitive array handles large track lists (> 32 items) and resets cleanly
        tracker.observeItemHeight(80, 150)
        val deepOffset = tracker.computeCumulativeScrollOffsetPx(
            firstVisibleItemIndex = 81,
            firstVisibleItemScrollOffsetPx = 25,
            visibleItems = listOf(AlbumDetailObservedItemMetric(81, 150)),
        )
        assertTrue("Expected cumulative offset across 81 items to stay positive and continuous", deepOffset > 12_000f)
        tracker.reset()
        assertEquals(
            2400f,
            tracker.computeCumulativeScrollOffsetPx(1, 0, emptyList(), fallbackFirstItemHeightPx = 2400f),
            1e-4f,
        )
    }

    @Test
    fun albumDetailArtworkStageScrolls1To1ClearsOffScreenAndFadesAccentsCleanly() {
        val stageHeight = 1440f
        assertEquals(0f, computeAlbumDetailStageScrollTranslationPx(0f, stageHeight), 1e-4f)
        assertEquals(720f, computeAlbumDetailStageScrollTranslationPx(720f, stageHeight), 1e-4f)
        assertEquals(1440f, computeAlbumDetailStageScrollTranslationPx(1440f, stageHeight), 1e-4f)
        assertEquals(1440f, computeAlbumDetailStageScrollTranslationPx(2400f, stageHeight), 1e-4f)

        assertFalse(isAlbumDetailStageClearedOffScreen(1439f, stageHeight))
        assertTrue(isAlbumDetailStageClearedOffScreen(1440f, stageHeight))
        assertTrue(isAlbumDetailStageClearedOffScreen(2400f, stageHeight))

        assertEquals(1f, computeAlbumDetailStageAccentVisibility(0f, stageHeight), 1e-4f)
        assertEquals(1f, computeAlbumDetailStageAccentVisibility(stageHeight * 0.55f, stageHeight), 1e-4f)
        val midFade = computeAlbumDetailStageAccentVisibility(stageHeight * 0.75f, stageHeight)
        assertTrue("Accent visibility should smoothly decay mid-exit ($midFade)", midFade in 0.40f..0.60f)
        assertEquals(0f, computeAlbumDetailStageAccentVisibility(stageHeight * 0.95f, stageHeight), 1e-4f)
        assertEquals(0f, computeAlbumDetailStageAccentVisibility(stageHeight * 1.50f, stageHeight), 1e-4f)
    }

    @Test
    fun albumDetailCornerGlassAndTopBarTitleClearanceAvoidHardCutsAndOverlap() {
        val lightSpec = resolveDetailCornerGlassSpec(isLightSurface = true)
        val darkSpec = resolveDetailCornerGlassSpec(isLightSurface = false)
        val spec49 = resolveAlbumDetailCornerGlassSpec(lightSpec, darkSpec, inkPolarityBlend = 0.49f)
        val spec51 = resolveAlbumDetailCornerGlassSpec(lightSpec, darkSpec, inkPolarityBlend = 0.51f)

        assertTrue(kotlin.math.abs(spec51.lightSurfaceWeight - spec49.lightSurfaceWeight) < 0.03f)
        assertTrue(kotlin.math.abs(spec51.primaryFill.alpha - spec49.primaryFill.alpha) < 0.02f)
        assertTrue(kotlin.math.abs(spec51.secondaryScrim.alpha - spec49.secondaryScrim.alpha) < 0.02f)
        assertTrue(kotlin.math.abs(spec51.iconTint.red - spec49.iconTint.red) < 0.03f)

        // Contour params with backdropDarkness = 0f stay strictly continuous across 0.49 -> 0.51
        val contour49 = resolveDualContrastGlassContourParams(spec49.lightSurfaceWeight, edgeBoost = 0f, backdropDarkness = 0f)
        val contour51 = resolveDualContrastGlassContourParams(spec51.lightSurfaceWeight, edgeBoost = 0f, backdropDarkness = 0f)
        assertTrue(kotlin.math.abs(contour51.topWhiteAlpha - contour49.topWhiteAlpha) < 0.01f)
        assertTrue(kotlin.math.abs(contour51.darkStrokeAlpha - contour49.darkStrokeAlpha) < 0.01f)

        // Pinned top bar title clearance keeps >= 8dp gap from 104dp [Share | ...] capsule on 360dp phones
        val twoSlotClearance = resolveAlbumDetailTopBarTitleHorizontalClearance(hasTwoSlotRightCapsule = true)
        val oneSlotClearance = resolveAlbumDetailTopBarTitleHorizontalClearance(hasTwoSlotRightCapsule = false)
        assertTrue("2-slot clearance ($twoSlotClearance) must exceed 104dp capsule by >= 8dp", twoSlotClearance >= 112.dp)
        assertTrue("1-slot clearance ($oneSlotClearance) must exceed 44dp button by >= 12dp", oneSlotClearance >= 56.dp)
        val narrowPhoneInnerWidth = 360.dp - DetailCornerChromeMetrics.HorizontalPadding * 2
        assertTrue("Centered title must keep positive width on 360dp phone", narrowPhoneInnerWidth - twoSlotClearance * 2 >= 90.dp)

        // Frozen frame capture caps at <= 540px and preserves video aspect ratio without distortion
        val (sqW, sqH) = computeFrozenFrameCaptureSize(1080, 1440, videoAspectRatio = 1.0f)
        assertEquals(540, sqW)
        assertEquals(540, sqH)
        val (tallW, tallH) = computeFrozenFrameCaptureSize(1080, 1440, videoAspectRatio = 0.75f)
        assertEquals(405, tallW)
        assertEquals(540, tallH)
    }

    @Test
    fun stickyExitOffscreenStageForcesPublishedDynamicBlendToZero() {
        // Once the hero stage clears off-screen, publishedBlend must be gated to 0f even for cached hits.
        assertEquals(
            0f,
            resolvePublishedDynamicArtworkBlend(
                stageClearedOffScreen = true,
                isCachedHit = true,
                hasRenderableDynamicFrame = true,
                isOpening = false,
                backgroundBlendProgress = 1f,
            ),
            1e-5f,
        )
        assertEquals(
            0f,
            resolvePublishedDynamicArtworkBlend(
                stageClearedOffScreen = true,
                isCachedHit = false,
                hasRenderableDynamicFrame = true,
                isOpening = false,
                backgroundBlendProgress = 0.85f,
            ),
            1e-5f,
        )
        // While on-screen, normal cached / cold blend publishing is preserved.
        assertEquals(
            1f,
            resolvePublishedDynamicArtworkBlend(
                stageClearedOffScreen = false,
                isCachedHit = true,
                hasRenderableDynamicFrame = true,
                isOpening = false,
                backgroundBlendProgress = 0.4f,
            ),
            1e-5f,
        )
        assertEquals(
            0f,
            resolvePublishedDynamicArtworkBlend(
                stageClearedOffScreen = false,
                isCachedHit = false,
                hasRenderableDynamicFrame = false,
                isOpening = true,
                backgroundBlendProgress = 0.5f,
            ),
            1e-5f,
        )
        assertEquals(
            0.65f,
            resolvePublishedDynamicArtworkBlend(
                stageClearedOffScreen = false,
                isCachedHit = false,
                hasRenderableDynamicFrame = true,
                isOpening = false,
                backgroundBlendProgress = 0.65f,
            ),
            1e-5f,
        )
    }

    @Test
    fun albumHeroMetadataSlotReservesFixedHeightOnColdEntryAndTrackNumberSlotFitsTwoDigits() {
        assertEquals(5.dp, ALBUM_HERO_METADATA_TOP_SPACING)
        assertEquals(14.dp, ALBUM_HERO_METADATA_MIN_HEIGHT)
        // Cold entry (songs empty) always reserves the metadata slot even before genre/year/quality arrive.
        assertTrue(shouldReserveAlbumHeroMetadataSlot(hasSongs = false, hasGenre = false, hasYear = false, hasQualityBadges = false))
        // Once songs arrive with metadata, slot stays reserved with 0dp vertical shift.
        assertTrue(shouldReserveAlbumHeroMetadataSlot(hasSongs = true, hasGenre = false, hasYear = false, hasQualityBadges = true))
        // Once songs arrive with genuinely no metadata, slot collapses cleanly.
        assertFalse(shouldReserveAlbumHeroMetadataSlot(hasSongs = true, hasGenre = false, hasYear = false, hasQualityBadges = false))

        // 2-digit track numbers (20-99) have 26dp slot width and auto-aligned 56dp divider indent.
        assertEquals(26.dp, ALBUM_TRACK_NUMBER_SLOT_WIDTH)
        assertEquals(26.dp, resolveAlbumTrackNumberSlotWidth(2))
        assertEquals(56.dp, ALBUM_TRACK_DIVIDER_START_INDENT)
        assertEquals(56.dp, resolveAlbumTrackDividerStartIndent(resolveAlbumTrackNumberSlotWidth(2)))
        assertEquals(64.dp, resolveAlbumTrackDividerStartIndent(resolveAlbumTrackNumberSlotWidth(3)))
    }
}
