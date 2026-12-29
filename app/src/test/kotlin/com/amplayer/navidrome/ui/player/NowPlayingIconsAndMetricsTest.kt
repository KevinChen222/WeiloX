package com.amplayer.navidrome.ui.player

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.vector.VectorGroup
import androidx.compose.ui.graphics.vector.VectorPath
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.theme.AmDarkColors
import com.amplayer.navidrome.core.designsystem.theme.AmOledBlackColors
import com.amplayer.navidrome.core.jelly.JellyOverlayTransitionContext
import com.amplayer.navidrome.core.jelly.JellyTransitionPhase
import com.amplayer.navidrome.core.liquidglass.tokens.LiquidGlassEnvironment
import com.amplayer.navidrome.core.liquidglass.tuning.LiquidGlassFaceRecipe
import com.amplayer.navidrome.core.model.AudioFormat
import com.amplayer.navidrome.core.model.CrossfadeMode
import com.amplayer.navidrome.core.model.LocalCuePlaybackPath
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.playback.PlaybackAudioDecoderMode
import com.amplayer.navidrome.core.playback.PlaybackAudioInput
import com.amplayer.navidrome.core.playback.PlaybackAudioOutput
import com.amplayer.navidrome.core.playback.PlaybackAudioTelemetry
import com.amplayer.navidrome.core.playback.PlaybackPcmEncoding
import com.amplayer.navidrome.core.playback.media.probe.AudioCodec
import com.amplayer.navidrome.core.playback.media.probe.AudioTrackInfo
import com.amplayer.navidrome.core.playback.media.probe.AudioTrackProfile
import com.amplayer.navidrome.core.playback.timer.SleepTimerMode
import com.amplayer.navidrome.core.playback.timer.SleepTimerState
import com.amplayer.navidrome.data.NowPlayingBadgeMode
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class NowPlayingIconsAndMetricsTest {

    @Test
    fun `NowPlayingIcons build cleanly and match calibrated reference proportions`() {
        val squareIcons = listOf(
            NowPlayingIcons.SkipTriangle,
            NowPlayingIcons.SkipNext,
            NowPlayingIcons.SkipPrevious,
            NowPlayingIcons.Pause,
            NowPlayingIcons.Play,
            NowPlayingIcons.StarOutline,
            NowPlayingIcons.StarFilled,
            NowPlayingIcons.MoreHorizontal,
            NowPlayingIcons.LyricsBubble,
            NowPlayingIcons.LyricsBubbleFilled,
            NowPlayingIcons.AirPlayOutput,
            NowPlayingIcons.QueueList,
        )
        squareIcons.forEach { icon ->
            assertEquals(24f, icon.viewportWidth, 1e-4f)
            assertEquals(24f, icon.viewportHeight, 1e-4f)
            assertTrue(collectPaths(icon.root).isNotEmpty())
        }

        // Double-triangle skip ratio W:H = (11.30 + 10.95) / 13.25 = 1.679 matching screenshot (47/28)
        val combinedSkipWidth = NowPlayingIcons.SKIP_TRIANGLE_WIDTH + NowPlayingIcons.SKIP_TRIANGLE_SPACING
        val skipAspect = combinedSkipWidth / NowPlayingIcons.SKIP_TRIANGLE_HEIGHT
        assertEquals(47f / 28f, skipAspect, 0.01f)
        assertEquals(
            NowPlayingIcons.SKIP_TRIANGLE_SPACING / 24f,
            NowPlayingIcons.SKIP_RIBBON_SPACING_FRACTION,
            1e-6f,
        )

        // Compact Pause bar proportions: y = 3.6..20.4 (H = 16.8), W:H ≈ 0.84
        val pauseHeight = NowPlayingIcons.PAUSE_BAR_BOTTOM - NowPlayingIcons.PAUSE_BAR_TOP
        val pauseAspect = NowPlayingIcons.PAUSE_TOTAL_WIDTH / pauseHeight
        assertEquals(3.6f, NowPlayingIcons.PAUSE_BAR_TOP, 1e-4f)
        assertEquals(20.4f, NowPlayingIcons.PAUSE_BAR_BOTTOM, 1e-4f)
        assertEquals(0.84f, pauseAspect, 0.01f)

        // Transport play/pause focal hierarchy: 48dp center icon vs 42dp flanking skip icons,
        // inscribed strictly inside the 68dp circular press container (48 * sqrt(2) <= 68).
        assertEquals(68.dp, NOW_PLAYING_TRANSPORT_BUTTON_SIZE)
        assertEquals(42.dp, NOW_PLAYING_TRANSPORT_SKIP_ICON_SIZE)
        assertEquals(48.dp, NOW_PLAYING_TRANSPORT_PLAY_PAUSE_ICON_SIZE)
        assertTrue(NOW_PLAYING_TRANSPORT_PLAY_PAUSE_ICON_SIZE > NOW_PLAYING_TRANSPORT_SKIP_ICON_SIZE)
        val renderedPauseHeightDp = NOW_PLAYING_TRANSPORT_PLAY_PAUSE_ICON_SIZE.value * (pauseHeight / 24f)
        val renderedSkipHeightDp = NOW_PLAYING_TRANSPORT_SKIP_ICON_SIZE.value * (NowPlayingIcons.SKIP_TRIANGLE_HEIGHT / 24f)
        assertTrue(
            "Center play/pause glyph should be clearly taller than flanking skip glyphs",
            renderedPauseHeightDp / renderedSkipHeightDp >= 1.40f,
        )
        assertTrue(
            "Play/pause icon viewport must stay inscribed inside circular press container",
            NOW_PLAYING_TRANSPORT_PLAY_PAUSE_ICON_SIZE.value * 1.4142136f <= NOW_PLAYING_TRANSPORT_BUTTON_SIZE.value,
        )

        // Unified Lossless triple-wave emblem (delegated single source of truth from AmIcons)
        assertSame(AmIcons.LosslessBadge, NowPlayingIcons.Lossless)
        assertEquals(150f, NowPlayingIcons.Lossless.viewportWidth, 1e-4f)
        assertEquals(79f, NowPlayingIcons.Lossless.viewportHeight, 1e-4f)
        val losslessPath = collectPaths(NowPlayingIcons.Lossless.root).single()
        assertEquals(PathFillType.EvenOdd, losslessPath.pathFillType)
        assertNotNull(losslessPath.fill)
        assertNull(losslessPath.stroke)
        assertEquals(3, losslessPath.pathData.count { it is androidx.compose.ui.graphics.vector.PathNode.Close })
        assertTrue(losslessPath.pathData.size >= 70)

        // Full horizontal Dolby Atmos wordmark SVG (`DD Dolby Atmos`, 488 × 67.3871 aspect from am-re/icons)
        assertEquals(NowPlayingIcons.DOLBY_ATMOS_VIEWPORT_WIDTH, NowPlayingIcons.DolbyAtmosWordmark.viewportWidth, 1e-3f)
        assertEquals(NowPlayingIcons.DOLBY_ATMOS_VIEWPORT_HEIGHT, NowPlayingIcons.DolbyAtmosWordmark.viewportHeight, 1e-3f)
        val dolbyWordmarkPath = collectPaths(NowPlayingIcons.DolbyAtmosWordmark.root).single()
        assertEquals(PathFillType.NonZero, dolbyWordmarkPath.pathFillType)
        assertNotNull(dolbyWordmarkPath.fill)
        assertNull(dolbyWordmarkPath.stroke)
        assertTrue(dolbyWordmarkPath.pathData.size >= 150)

        // Volume low (speaker body) & high (speaker body + 3 waves)
        assertEquals(14f, NowPlayingIcons.VolumeLow.viewportWidth, 1e-4f)
        assertEquals(18f, NowPlayingIcons.VolumeLow.viewportHeight, 1e-4f)
        assertEquals(26f, NowPlayingIcons.VolumeHigh.viewportWidth, 1e-4f)
        assertEquals(18f, NowPlayingIcons.VolumeHigh.viewportHeight, 1e-4f)
        assertEquals(2, collectPaths(NowPlayingIcons.VolumeHigh.root).size)

        // Bottom dock icons
        val lyricsFilled = collectPaths(NowPlayingIcons.LyricsBubbleFilled.root).single()
        assertEquals(PathFillType.EvenOdd, lyricsFilled.pathFillType)
        assertEquals(2, collectPaths(NowPlayingIcons.LyricsBubble.root).size)
        assertEquals(24f, NowPlayingIcons.LYRICS_INACTIVE_ICON_SIZE_DP, 1e-4f)
        assertEquals(37f, NowPlayingIcons.LYRICS_ACTIVE_ICON_SIZE_DP, 1e-4f)
        assertEquals(2, collectPaths(NowPlayingIcons.AirPlayOutput.root).size)
        assertEquals(2, collectPaths(NowPlayingIcons.QueueList.root).size)
    }

    @Test
    fun `NowPlayingConsoleMetrics keeps fixed bottom dock above 560dp, compresses small windows smoothly, and sums exactly to reservedHeight`() {
        val allHeights = listOf(320.dp, 360.dp, 460.dp, 520.dp, 560.dp, 580.dp, 620.dp, 635.dp, 690.dp, 760.dp, 850.dp)
        var prevReserved = 0f
        var prevDockBottom = 0f
        var prevMinArtwork = 0f
        allHeights.forEach { h ->
            val m = NowPlayingConsoleMetrics.forPortraitStageHeight(h)
            if (h >= 560.dp) {
                assertEquals(
                    "Portrait dock bottom padding must stay fixed at 44dp for stageHeight >= 560dp ($h)",
                    NowPlayingConsoleMetrics.FIXED_DOCK_BOTTOM_PADDING,
                    m.dockBottomPadding,
                )
                assertEquals(
                    "Artwork min side must stay 120dp for stageHeight >= 560dp ($h)",
                    NowPlayingConsoleMetrics.DEFAULT_MIN_ARTWORK_SIDE,
                    m.minArtworkSide,
                )
            } else {
                assertTrue(
                    "Small-window dock bottom padding must compress below 44dp at $h",
                    m.dockBottomPadding < NowPlayingConsoleMetrics.FIXED_DOCK_BOTTOM_PADDING,
                )
                assertTrue(
                    "Small-window dock bottom padding must stay >= 10dp at $h",
                    m.dockBottomPadding >= 10.dp,
                )
                assertTrue(
                    "Small-window minArtworkSide must compress into [64dp, 120dp) at $h",
                    m.minArtworkSide >= 64.dp && m.minArtworkSide < 120.dp,
                )
            }
            val expectedSum = 46f +
                m.progressToTransportGap.value +
                68f +
                m.transportToVolumeGap.value +
                28f +
                m.volumeToDockGap.value +
                44f +
                m.dockBottomPadding.value
            assertEquals("reservedHeight must equal exact mounted console sum at $h", expectedSum, m.reservedHeight.value, 1e-3f)
            assertTrue("reservedHeight must be monotonic", m.reservedHeight.value >= prevReserved - 1e-3f)
            assertTrue("dockBottomPadding must be monotonic", m.dockBottomPadding.value >= prevDockBottom - 1e-3f)
            assertTrue("minArtworkSide must be monotonic", m.minArtworkSide.value >= prevMinArtwork - 1e-3f)
            prevReserved = m.reservedHeight.value
            prevDockBottom = m.dockBottomPadding.value
            prevMinArtwork = m.minArtworkSide.value
        }

        // >= 620dp fullscreen band stays pixel-identical to reference Standard/Compact interpolation
        val standard = NowPlayingConsoleMetrics.forPortraitStageHeight(760.dp)
        assertEquals(26.dp, standard.progressToTransportGap)
        assertEquals(30.dp, standard.transportToVolumeGap)
        assertEquals(10.dp, standard.volumeToDockGap)
        assertEquals(30.dp, standard.trackInfoBottomGap)
        assertEquals(296.dp.value, standard.reservedHeight.value, 1e-3f)
        assertEquals(44.dp, standard.dockBottomPadding)
        assertEquals(120.dp, standard.minArtworkSide)

        val midFullscreen = NowPlayingConsoleMetrics.forPortraitStageHeight(690.dp)
        assertEquals(20.dp.value, midFullscreen.progressToTransportGap.value, 1e-3f)
        assertEquals(25.dp.value, midFullscreen.transportToVolumeGap.value, 1e-3f)
        assertEquals(8.dp.value, midFullscreen.volumeToDockGap.value, 1e-3f)
        assertEquals(22.dp.value, midFullscreen.trackInfoBottomGap.value, 1e-3f)
        assertEquals(44.dp, midFullscreen.dockBottomPadding)
        assertEquals(120.dp, midFullscreen.minArtworkSide)

        // Transition band 560..620dp holds Compact continuously
        for (h in listOf(560.dp, 580.dp, 620.dp)) {
            val compact = NowPlayingConsoleMetrics.forPortraitStageHeight(h)
            assertEquals(NowPlayingConsoleMetrics.Compact.reservedHeight.value, compact.reservedHeight.value, 1e-3f)
            assertEquals(44.dp, compact.dockBottomPadding)
            assertEquals(120.dp, compact.minArtworkSide)
        }

        // Small-window floor at 360dp reaches 10dp dock bottom and 64dp artwork lower bound
        val smallFloor = NowPlayingConsoleMetrics.forPortraitStageHeight(360.dp)
        assertEquals(10.dp.value, smallFloor.dockBottomPadding.value, 1e-3f)
        assertEquals(64.dp.value, smallFloor.minArtworkSide.value, 1e-3f)
        assertEquals(6.dp.value, smallFloor.progressToTransportGap.value, 1e-3f)
        assertEquals(8.dp.value, smallFloor.transportToVolumeGap.value, 1e-3f)
        assertEquals(2.dp.value, smallFloor.volumeToDockGap.value, 1e-3f)
        assertEquals(6.dp.value, smallFloor.trackInfoBottomGap.value, 1e-3f)
    }

    @Test
    fun `default quality-label mode resolves lossless hi-res dolby lossy transcode and live telemetry fallback`() {
        val srv = ServerId("srv")
        val flacCd = Song(
            id = "flac-cd",
            serverId = srv,
            title = "反方向的钟",
            displayArtist = "周杰伦",
            suffix = "flac",
            contentType = "audio/flac",
            bitDepth = 16,
            samplingRateHz = 44_100,
            bitRateKbps = 920,
        )
        val flacCdInfo = playerMediaInfo(flacCd, track = null, sourceInput = null, telemetry = null)
        assertEquals("Lossless", flacCdInfo.badgeLabel)
        assertTrue(flacCdInfo.isLosslessBadge)
        assertTrue(flacCdInfo.isSourceLossless)
        assertFalse(flacCdInfo.isAtmos)

        // 24/48 stays Lossless (sample rate < 88.2 kHz, bit-depth independent)
        val flac24_48 = playerMediaInfo(flacCd.copy(bitDepth = 24, samplingRateHz = 48_000), null, null, null)
        assertEquals("Lossless", flac24_48.badgeLabel)
        assertTrue(flac24_48.isLosslessBadge)

        // 16/88.2 and 16/96 resolve Hi-Res Lossless (bit-depth independent)
        val flac16_88 = playerMediaInfo(flacCd.copy(bitDepth = 16, samplingRateHz = 88_200), null, null, null)
        assertEquals("Hi-Res Lossless", flac16_88.badgeLabel)
        assertTrue(flac16_88.isLosslessBadge)

        // Missing sampleRate on FLAC falls back to Lossless, and upgrades to Hi-Res via live decodedPcm telemetry
        val flacNoRate = flacCd.copy(samplingRateHz = null, bitDepth = null)
        assertEquals("Lossless", playerMediaInfo(flacNoRate, null, null, null).badgeLabel)
        val liveHiResTelemetry = PlaybackAudioTelemetry(
            queueItemId = "q-live",
            input = PlaybackAudioInput(mimeType = "audio/flac"),
            decodedPcm = PlaybackAudioOutput(sampleRateHz = 96_000, channelCount = 2, pcmEncoding = PlaybackPcmEncoding.PCM_24_BIT),
            decoderMode = PlaybackAudioDecoderMode.FFMPEG,
            isSourceOriginal = true,
        )
        val liveUpgraded = playerMediaInfo(flacNoRate, null, liveHiResTelemetry.input, liveHiResTelemetry)
        assertEquals("Hi-Res Lossless", liveUpgraded.badgeLabel)
        assertTrue(liveUpgraded.isLosslessBadge)

        // Sub-44.1 kHz lossless does not claim Lossless; displays Codec + Bitrate
        val wav32 = Song(id = "wav-32", serverId = srv, title = "Low", displayArtist = "A", suffix = "wav", samplingRateHz = 32_000, bitRateKbps = 512)
        val wav32Info = playerMediaInfo(wav32, null, null, null)
        assertEquals("WAV 512kbps", wav32Info.badgeLabel)
        assertFalse(wav32Info.isLosslessBadge)

        // DSD resolves Hi-Res Lossless even without explicit sampleRate
        val dsd = Song(id = "dsd", serverId = srv, title = "DSD", displayArtist = "A", suffix = "dsf")
        val dsdInfo = playerMediaInfo(dsd, null, null, null)
        assertEquals("Hi-Res Lossless", dsdInfo.badgeLabel)
        assertTrue(dsdInfo.isLosslessBadge)

        // Probed ALAC inside .m4a resolves Lossless / Hi-Res Lossless; probed AAC overrides inflated file bitrate 258 -> 256
        val m4a = Song(id = "m4a", serverId = srv, title = "M4A", displayArtist = "A", suffix = "m4a", contentType = "audio/mp4", bitRateKbps = 258)
        assertEquals("M4A 258kbps", playerMediaInfo(m4a, null, null, null).badgeLabel)
        val probedAlac = playerMediaInfo(m4a, AudioTrackInfo(codec = AudioCodec.ALAC, bitDepth = 16, sampleRateHz = 96_000), null, null)
        assertEquals("Hi-Res Lossless", probedAlac.badgeLabel)
        assertTrue(probedAlac.isLosslessBadge)
        val probedAac = playerMediaInfo(m4a, AudioTrackInfo(codec = AudioCodec.AAC, averageBitrateBps = 256_000L, sampleRateHz = 44_100), null, null)
        assertEquals("AAC 256kbps", probedAac.badgeLabel)
        assertFalse(probedAac.isLosslessBadge)

        // Lossy without bitrate shows codec name cleanly; empty metadata falls back to Audio
        val aacNoBitrate = Song(id = "aac-nr", serverId = srv, title = "T", displayArtist = "A", suffix = "aac")
        assertEquals("AAC", playerMediaInfo(aacNoBitrate, null, null, null).badgeLabel)
        val emptyMeta = Song(id = "empty", serverId = srv, title = "T", displayArtist = "A")
        assertEquals(DEFAULT_QUALITY_BADGE_LABEL, playerMediaInfo(emptyMeta, null, null, null).badgeLabel)

        // Dolby Atmos uses borderless wordmark mode (isAtmos = true, isLosslessBadge = false)
        val atmos = m4a.copy(id = "atmos", suffix = "eac3joc", contentType = "audio/eac3-joc")
        val atmosInfo = playerMediaInfo(atmos, null, null, null)
        assertTrue(atmosInfo.isAtmos)
        assertFalse(atmosInfo.isLosslessBadge)
        assertEquals(DOLBY_ATMOS_BADGE_LABEL, atmosInfo.badgeLabel)

        // Active transcoding (cold-start DataSaver & live Opus 160kbps) renders Codec + Bitrate and clears Lossless
        val txPaused = playerMediaInfo(flacCd, null, null, null, activeTranscodeProfile = TranscodeProfile.DataSaver)
        assertEquals("Opus 96kbps", txPaused.badgeLabel)
        assertFalse(txPaused.isLosslessBadge)
        val txLive = playerMediaInfo(
            song = flacCd,
            track = null,
            sourceInput = null,
            telemetry = PlaybackAudioTelemetry(
                queueItemId = "q-tx",
                input = PlaybackAudioInput(mimeType = "audio/opus", bitrateBps = 160_000),
                decoderMode = PlaybackAudioDecoderMode.MEDIA_CODEC_SOFTWARE,
                isSourceOriginal = false,
            ),
            activeTranscodeProfile = TranscodeProfile(AudioFormat.OPUS, 160),
        )
        assertEquals("Opus 160kbps", txLive.badgeLabel)
        assertFalse(txLive.isLosslessBadge)
    }

    @Test
    fun `codec-format mode resolves lossless and hi-res lossless tracks to English codec names without telemetry`() {
        val srv = ServerId("srv")
        val flacCd = Song(
            id = "flac-cd",
            serverId = srv,
            title = "反方向的钟",
            displayArtist = "周杰伦",
            suffix = "flac",
            contentType = "audio/flac",
            bitDepth = 16,
            samplingRateHz = 44_100,
            bitRateKbps = 920,
        )
        val flacCdInfo = playerMediaInfo(flacCd, track = null, sourceInput = null, telemetry = null, badgeMode = NowPlayingBadgeMode.CODEC_FORMAT)
        assertEquals("FLAC", flacCdInfo.badgeLabel)
        assertFalse(flacCdInfo.isAtmos)
        assertFalse(flacCdInfo.isLosslessBadge)
        assertTrue(flacCdInfo.isSourceLossless)
        assertNotEquals("技术详情", flacCdInfo.badgeLabel)
        assertEquals(R.string.signal_waiting, flacCdInfo.decoderRows.toMap()[R.string.signal_decoder_state]?.resource)
        assertEquals(R.string.signal_original, flacCdInfo.decoderRows.toMap()[R.string.signal_planned_input]?.resource)
        assertEquals("920 kb/s", flacCdInfo.sourceRows.toMap()[R.string.signal_reference_rate]?.literal)

        val flacHiRes = flacCd.copy(id = "flac-hires", bitDepth = 24, samplingRateHz = 96_000)
        val flacHiResInfo = playerMediaInfo(flacHiRes, track = null, sourceInput = null, telemetry = null, badgeMode = NowPlayingBadgeMode.CODEC_FORMAT)
        assertEquals("FLAC", flacHiResInfo.badgeLabel)
        assertFalse(flacHiResInfo.isAtmos)

        val alacExplicit = Song(
            id = "alac-cd",
            serverId = srv,
            title = "Automatic",
            displayArtist = "宇多田ヒカル",
            suffix = "alac",
            contentType = "audio/alac",
            bitDepth = 16,
            samplingRateHz = 44_100,
        )
        val alacInfo = playerMediaInfo(alacExplicit, track = null, sourceInput = null, telemetry = null, badgeMode = NowPlayingBadgeMode.CODEC_FORMAT)
        assertEquals("ALAC", alacInfo.badgeLabel)
        assertFalse(alacInfo.isAtmos)

        // Unprobed .m4a container stays honestly "M4A" even if server reports bitDepth >= 16
        // (avoids falsely claiming ALAC on Dolby Atmos or AAC .m4a files before probing).
        val unprobedM4aWithDepth = Song(
            id = "alac-m4a",
            serverId = srv,
            title = "Automatic",
            displayArtist = "宇多田ヒカル",
            suffix = "m4a",
            contentType = "audio/mp4",
            bitDepth = 24,
            samplingRateHz = 96_000,
            bitRateKbps = 2400,
        )
        val unprobedM4aInfo = playerMediaInfo(unprobedM4aWithDepth, track = null, sourceInput = null, telemetry = null, badgeMode = NowPlayingBadgeMode.CODEC_FORMAT)
        assertEquals("M4A", unprobedM4aInfo.badgeLabel)
        assertEquals(R.string.signal_waiting, unprobedM4aInfo.sourceRows.toMap()[R.string.signal_codec]?.resource)

        val probedAlacM4aInfo = playerMediaInfo(
            unprobedM4aWithDepth,
            track = AudioTrackInfo(codec = AudioCodec.ALAC, bitDepth = 24, sampleRateHz = 96_000),
            sourceInput = null,
            telemetry = null,
            badgeMode = NowPlayingBadgeMode.CODEC_FORMAT,
        )
        assertEquals("ALAC", probedAlacM4aInfo.badgeLabel)
        assertEquals("ALAC", probedAlacM4aInfo.sourceRows.toMap()[R.string.signal_codec]?.literal)

        val wavCd = Song(
            id = "wav-cd",
            serverId = srv,
            title = "Wave Track",
            displayArtist = "Artist",
            suffix = "wav",
            contentType = "audio/wav",
            bitDepth = 16,
            samplingRateHz = 44_100,
        )
        val wavCdInfo = playerMediaInfo(wavCd, track = null, sourceInput = null, telemetry = null, badgeMode = NowPlayingBadgeMode.CODEC_FORMAT)
        assertEquals("WAV", wavCdInfo.badgeLabel)
        assertEquals("PCM (WAV)", wavCdInfo.sourceRows.toMap()[R.string.signal_codec]?.literal)

        val wavHiRes = wavCd.copy(id = "wav-hires", bitDepth = 24, samplingRateHz = 192_000)
        val wavHiResInfo = playerMediaInfo(wavHiRes, track = null, sourceInput = null, telemetry = null, badgeMode = NowPlayingBadgeMode.CODEC_FORMAT)
        assertEquals("WAV", wavHiResInfo.badgeLabel)

        val dsd = Song(
            id = "dsd",
            serverId = srv,
            title = "DSD Track",
            displayArtist = "Artist",
            suffix = "dsf",
            samplingRateHz = 2_822_400,
        )
        val dsdInfo = playerMediaInfo(dsd, track = null, sourceInput = null, telemetry = null, badgeMode = NowPlayingBadgeMode.CODEC_FORMAT)
        assertEquals("DSD", dsdInfo.badgeLabel)
    }

    @Test
    fun `codec-format mode m4a atmos lossy transcode and missing metadata show english codec names or dolby atmos`() {
        val srv = ServerId("srv")
        val m4aNoDepth = Song(
            id = "1",
            serverId = srv,
            title = "Automatic",
            displayArtist = "宇多田ヒカル",
            suffix = "m4a",
            contentType = "audio/mp4",
            bitRateKbps = 890,
        )
        val noInput = playerMediaInfo(m4aNoDepth, track = null, sourceInput = null, telemetry = null, badgeMode = NowPlayingBadgeMode.CODEC_FORMAT)
        assertEquals("M4A", noInput.badgeLabel)
        assertFalse(noInput.isAtmos)
        assertNotEquals("技术详情", noInput.badgeLabel)
        assertEquals(R.string.signal_waiting, noInput.sourceRows.toMap()[R.string.signal_codec]?.resource)
        assertEquals("890 kb/s", noInput.sourceRows.toMap()[R.string.signal_reference_rate]?.literal)
        assertEquals(R.string.signal_waiting, noInput.decoderRows.toMap()[R.string.signal_decoder_state]?.resource)

        // Once live ALAC input arrives, updates cleanly to concrete English codec name ALAC
        val alacCd = playerMediaInfo(
            m4aNoDepth,
            track = null,
            sourceInput = PlaybackAudioInput(mimeType = "audio/alac", sampleRateHz = 44_100, bitDepth = 16),
            telemetry = PlaybackAudioTelemetry(
                queueItemId = "q1",
                input = PlaybackAudioInput(mimeType = "audio/alac", sampleRateHz = 44_100, bitDepth = 16),
                decoderMode = PlaybackAudioDecoderMode.MEDIA_CODEC_SOFTWARE,
                isSourceOriginal = true,
            ),
            badgeMode = NowPlayingBadgeMode.CODEC_FORMAT,
        )
        assertEquals("ALAC", alacCd.badgeLabel)
        assertFalse(alacCd.isAtmos)

        val aacProbed = playerMediaInfo(
            m4aNoDepth,
            track = AudioTrackInfo(codec = AudioCodec.AAC, profile = AudioTrackProfile.AAC_LC),
            sourceInput = null,
            telemetry = null,
            badgeMode = NowPlayingBadgeMode.CODEC_FORMAT,
        )
        assertEquals("AAC", aacProbed.badgeLabel)
        assertFalse(aacProbed.isAtmos)

        // Dolby Atmos from MIME even without telemetry/probe, plus all 3 probed profiles (bold Dolby + light Atmos)
        val atmosByMime = m4aNoDepth.copy(id = "atmos-mime", contentType = "audio/eac3-joc")
        val atmosMimeInfo = playerMediaInfo(atmosByMime, track = null, sourceInput = null, telemetry = null, badgeMode = NowPlayingBadgeMode.CODEC_FORMAT)
        assertTrue(atmosMimeInfo.isAtmos)
        assertEquals(DOLBY_ATMOS_BADGE_LABEL, atmosMimeInfo.badgeLabel)
        val atmosAnnotated = buildQualityBadgeLabel(atmosMimeInfo)
        assertEquals("Dolby Atmos", atmosAnnotated.text)
        assertEquals(2, atmosAnnotated.spanStyles.size)
        assertEquals(androidx.compose.ui.text.font.FontWeight.Bold, atmosAnnotated.spanStyles[0].item.fontWeight)
        assertEquals(androidx.compose.ui.text.font.FontWeight.Light, atmosAnnotated.spanStyles[1].item.fontWeight)

        for (profile in listOf(AudioTrackProfile.EAC3_JOC, AudioTrackProfile.AC4_IMS, AudioTrackProfile.AC4_A_JOC)) {
            val track = AudioTrackInfo(
                codec = if (profile == AudioTrackProfile.EAC3_JOC) AudioCodec.EAC3 else AudioCodec.AC4,
                profile = profile,
                averageBitrateBps = 640_000,
            )
            val info = playerMediaInfo(m4aNoDepth, track = track, sourceInput = null, telemetry = null, badgeMode = NowPlayingBadgeMode.CODEC_FORMAT)
            assertTrue(info.isAtmos)
            assertEquals(DOLBY_ATMOS_BADGE_LABEL, info.badgeLabel)
            assertEquals("640 kb/s", info.sourceRows.toMap()[R.string.signal_bitrate]?.literal)
        }

        // Live ExoPlayer codec-string Atmos signaling (AC-4 IMS / AC-4 A-JOC / E-AC-3 JOC) before track probe
        for ((codecMime, codecId) in listOf(
            "audio/eac3" to "ec+3",
            "audio/ac4" to "ac-4.02.02.00",
            "audio/ac4" to "ac-4.02.01.00",
            "audio/mp4" to "eac3joc",
            "audio/mp4" to "ac4ims",
            "audio/mp4" to "ac4ajoc",
            "audio/mp4" to "ec-3 joc",
            "audio/mp4" to "ac-4 ims",
            "audio/mp4" to "ac-4 ajoc",
        )) {
            val signaledInput = PlaybackAudioInput(mimeType = codecMime, codecs = codecId)
            val info = playerMediaInfo(
                m4aNoDepth,
                track = null,
                sourceInput = signaledInput,
                telemetry = PlaybackAudioTelemetry(
                    queueItemId = "q-atmos",
                    input = signaledInput,
                    decoderMode = PlaybackAudioDecoderMode.MEDIA_CODEC_HARDWARE,
                    isSourceOriginal = true,
                ),
                badgeMode = NowPlayingBadgeMode.CODEC_FORMAT,
            )
            assertTrue("Expected Dolby Atmos for $codecMime / $codecId", info.isAtmos)
            assertEquals(DOLBY_ATMOS_BADGE_LABEL, info.badgeLabel)
        }

        // Suffix/contentType variants for eac3joc / ac4ims / ac4ajoc without probe or telemetry
        for (variant in listOf("eac3joc", "ac4ims", "ac4ajoc", "eac3-joc", "ec-3 joc", "ac-4 ims", "ac-4 ajoc", "eac3_joc")) {
            val atmosBySuffix = m4aNoDepth.copy(id = "atmos-$variant", suffix = variant, contentType = null)
            val info = playerMediaInfo(atmosBySuffix, track = null, sourceInput = null, telemetry = null, badgeMode = NowPlayingBadgeMode.CODEC_FORMAT)
            assertTrue("Expected Dolby Atmos for suffix '$variant'", info.isAtmos)
            assertEquals(DOLBY_ATMOS_BADGE_LABEL, info.badgeLabel)
        }

        // Probed audio-track bitrate (256 kb/s) overrides inflated whole-file Song.bitRateKbps (258)
        val aacWithFileBitrate258 = Song(
            id = "aac-258-file",
            serverId = srv,
            title = "AAC 256",
            displayArtist = "Artist",
            suffix = "m4a",
            contentType = "audio/mp4",
            bitRateKbps = 258,
        )
        val probedAac256 = playerMediaInfo(
            aacWithFileBitrate258,
            track = AudioTrackInfo(
                codec = AudioCodec.AAC,
                profile = AudioTrackProfile.AAC_LC,
                averageBitrateBps = 256_000L,
                sampleRateHz = 44_100,
                channelCount = 2,
            ),
            sourceInput = null,
            telemetry = null,
            badgeMode = NowPlayingBadgeMode.CODEC_FORMAT,
        )
        assertEquals("AAC", probedAac256.badgeLabel)
        assertEquals("256 kb/s", probedAac256.sourceRows.toMap()[R.string.signal_bitrate]?.literal)
        assertEquals(null, probedAac256.sourceRows.toMap()[R.string.signal_reference_rate])

        // Lossy formats in cold-start paused state show clean English codec names
        val mp3Info = playerMediaInfo(
            Song(id = "mp3", serverId = srv, title = "Track", displayArtist = "Artist", suffix = "mp3", bitRateKbps = 320),
            track = null,
            sourceInput = null,
            telemetry = null,
            badgeMode = NowPlayingBadgeMode.CODEC_FORMAT,
        )
        assertEquals("MP3", mp3Info.badgeLabel)

        val aacInfo = playerMediaInfo(
            Song(id = "aac", serverId = srv, title = "Track", displayArtist = "Artist", suffix = "aac", bitRateKbps = 256),
            track = null,
            sourceInput = null,
            telemetry = null,
            badgeMode = NowPlayingBadgeMode.CODEC_FORMAT,
        )
        assertEquals("AAC", aacInfo.badgeLabel)

        val oggInfo = playerMediaInfo(
            Song(id = "ogg", serverId = srv, title = "Track", displayArtist = "Artist", suffix = "ogg", bitRateKbps = 192),
            track = null,
            sourceInput = null,
            telemetry = null,
            badgeMode = NowPlayingBadgeMode.CODEC_FORMAT,
        )
        assertEquals("Vorbis", oggInfo.badgeLabel)

        // Active transcode on cold-start paused state vs local folder / downloaded original override
        val hiResFlac = Song(
            id = "flac-tx",
            serverId = srv,
            title = "Track",
            displayArtist = "Artist",
            suffix = "flac",
            bitDepth = 24,
            samplingRateHz = 96_000,
        )
        val transcodedPaused = playerMediaInfo(
            song = hiResFlac,
            track = null,
            sourceInput = null,
            telemetry = null,
            activeTranscodeProfile = TranscodeProfile.DataSaver,
            badgeMode = NowPlayingBadgeMode.CODEC_FORMAT,
        )
        assertEquals("Opus", transcodedPaused.badgeLabel)
        val target = transcodedPaused.decoderRows.toMap()[R.string.signal_planned_input]
        assertEquals(R.string.signal_transcoded_target, target?.resource)
        assertEquals(listOf("Opus · 96 kb/s"), target?.args)

        val localHiRes = hiResFlac.copy(serverId = ServerId("${ServerId.LOCAL_PREFIX}music"))
        val localPaused = playerMediaInfo(
            song = localHiRes,
            track = null,
            sourceInput = null,
            telemetry = null,
            activeTranscodeProfile = TranscodeProfile.DataSaver,
            badgeMode = NowPlayingBadgeMode.CODEC_FORMAT,
        )
        assertEquals("FLAC", localPaused.badgeLabel)
        assertEquals(R.string.signal_local, localPaused.decoderRows.toMap()[R.string.signal_planned_input]?.resource)

        val downloadedOriginalPlaying = playerMediaInfo(
            song = hiResFlac,
            track = null,
            sourceInput = PlaybackAudioInput(mimeType = "audio/flac", sampleRateHz = 96_000, bitDepth = 24),
            telemetry = PlaybackAudioTelemetry(
                queueItemId = "q-dl",
                input = PlaybackAudioInput(mimeType = "audio/flac", sampleRateHz = 96_000, bitDepth = 24),
                decoderMode = PlaybackAudioDecoderMode.MEDIA_CODEC_SOFTWARE,
                isSourceOriginal = true,
            ),
            activeTranscodeProfile = TranscodeProfile.DataSaver,
            badgeMode = NowPlayingBadgeMode.CODEC_FORMAT,
        )
        assertEquals("FLAC", downloadedOriginalPlaying.badgeLabel)

        val liveTranscodedPlaying = playerMediaInfo(
            song = hiResFlac,
            track = null,
            sourceInput = null,
            telemetry = PlaybackAudioTelemetry(
                queueItemId = "q-tx",
                input = PlaybackAudioInput(mimeType = "audio/opus", bitrateBps = 160_000),
                decoderMode = PlaybackAudioDecoderMode.MEDIA_CODEC_SOFTWARE,
                isSourceOriginal = false,
            ),
            activeTranscodeProfile = TranscodeProfile(AudioFormat.OPUS, 160),
            badgeMode = NowPlayingBadgeMode.CODEC_FORMAT,
        )
        assertEquals("Opus", liveTranscodedPlaying.badgeLabel)

        // Path extension recovery when suffix & contentType are missing (including CUE path)
        val cueFlac = Song(
            id = "cue-1",
            serverId = ServerId("${ServerId.LOCAL_PREFIX}music"),
            title = "Cue Track",
            displayArtist = "Artist",
            path = LocalCuePlaybackPath("file:///music/disc.flac", 0L, 180_000L).encode(),
        )
        val cueInfo = playerMediaInfo(cueFlac, track = null, sourceInput = null, telemetry = null, badgeMode = NowPlayingBadgeMode.CODEC_FORMAT)
        assertEquals("FLAC", cueInfo.badgeLabel)

        // Extreme missing metadata fallbacks: English "Audio", never blank and never "技术详情"
        val emptyMeta = Song(id = "empty", serverId = srv, title = "Track", displayArtist = "Artist")
        val emptyMetaInfo = playerMediaInfo(emptyMeta, track = null, sourceInput = null, telemetry = null, badgeMode = NowPlayingBadgeMode.CODEC_FORMAT)
        assertEquals(DEFAULT_QUALITY_BADGE_LABEL, emptyMetaInfo.badgeLabel)
        assertNotEquals("技术详情", emptyMetaInfo.badgeLabel)
        assertEquals(DEFAULT_QUALITY_BADGE_LABEL, buildQualityBadgeLabel(emptyMetaInfo).text)
        assertTrue((emptyMetaInfo.sourceRows + emptyMetaInfo.decoderRows).all { (label, value) ->
            label != 0 && (value.resource != 0 || value.literal.isNotBlank())
        })
    }

    @Test
    fun `computeScrubberFraction and computeDisplayedTimeSeconds isolate sub-second ticks and guard boundaries`() {
        // Zero duration and negative positions clamp safely
        assertEquals(0f, computeScrubberFraction(0L, 1_000L, isScrubbing = false, scrubFraction = 0.5f), 1e-6f)
        assertEquals(0f, computeScrubberFraction(180_000L, -500L, isScrubbing = false, scrubFraction = 0f), 1e-6f)
        assertEquals(1f, computeScrubberFraction(180_000L, 250_000L, isScrubbing = false, scrubFraction = 0f), 1e-6f)
        assertEquals(0f, computeScrubberFraction(180_000L, 10_000L, isScrubbing = true, scrubFraction = Float.NaN), 1e-6f)
        assertEquals(0.45f, computeScrubberFraction(180_000L, 10_000L, isScrubbing = true, scrubFraction = 0.45f), 1e-6f)

        // Sub-second ticks within the same second yield identical DisplayedTimeSeconds (prevents 4Hz text recomposition)
        val t1 = computeDisplayedTimeSeconds(durationMs = 200_000L, positionMs = 12_100L, isScrubbing = false, scrubFraction = 0f)
        val t2 = computeDisplayedTimeSeconds(durationMs = 200_000L, positionMs = 12_350L, isScrubbing = false, scrubFraction = 0f)
        val t3 = computeDisplayedTimeSeconds(durationMs = 200_000L, positionMs = 12_900L, isScrubbing = false, scrubFraction = 0f)
        assertEquals(DisplayedTimeSeconds(elapsedSeconds = 12L, remainingSeconds = 187L), t1)
        assertEquals(t1, t2)
        assertEquals(t1, t3)

        // Crossing a whole-second boundary updates both elapsed and remaining cleanly
        val tNext = computeDisplayedTimeSeconds(durationMs = 200_000L, positionMs = 13_050L, isScrubbing = false, scrubFraction = 0f)
        assertEquals(DisplayedTimeSeconds(elapsedSeconds = 13L, remainingSeconds = 186L), tNext)

        // Scrubbing overrides positionMs immediately and clamps NaN / out-of-range
        val scrubbed = computeDisplayedTimeSeconds(durationMs = 200_000L, positionMs = 13_050L, isScrubbing = true, scrubFraction = 0.5f)
        assertEquals(DisplayedTimeSeconds(elapsedSeconds = 100L, remainingSeconds = 100L), scrubbed)
        val scrubbedNan = computeDisplayedTimeSeconds(durationMs = 200_000L, positionMs = 13_050L, isScrubbing = true, scrubFraction = Float.NaN)
        assertEquals(DisplayedTimeSeconds(elapsedSeconds = 0L, remainingSeconds = 200L), scrubbedNan)

        // Rolling digit counter runs exclusively while actively scrubbing; regular 1 Hz playback uses plain Text
        assertFalse(shouldUseRollingTimestampCounter(isScrubbing = false))
        assertTrue(shouldUseRollingTimestampCounter(isScrubbing = true))
    }

    @Test
    fun `PendingScrubberSeek holds committed fraction across async seek and clears on arrival, song reset, or timeout`() {
        val durationMs = 200_000L
        val pending = PendingScrubberSeek(
            fraction = 0.6f,
            baselinePositionMs = 10_000L,
            targetPositionMs = 120_000L,
            epoch = 1,
        )

        // Active drag always takes precedence over any pending hold
        assertEquals(
            0.35f,
            computeScrubberFraction(
                durationMs = durationMs,
                positionMs = 10_000L,
                isScrubbing = true,
                scrubFraction = 0.35f,
                pendingSeek = pending,
            ),
            1e-6f,
        )

        // Immediately after release while paused (position still at baseline): holds 0.6f with zero snap-back
        assertTrue(shouldKeepPendingScrubberSeek(pending, positionMs = 10_000L))
        assertEquals(
            0.6f,
            computeScrubberFraction(
                durationMs = durationMs,
                positionMs = 10_000L,
                isScrubbing = false,
                scrubFraction = 0.6f,
                pendingSeek = pending,
            ),
            1e-6f,
        )
        assertEquals(
            DisplayedTimeSeconds(elapsedSeconds = 120L, remainingSeconds = 80L),
            computeDisplayedTimeSeconds(
                durationMs = durationMs,
                positionMs = 10_000L,
                isScrubbing = false,
                scrubFraction = 0.6f,
                pendingSeek = pending,
            ),
        )

        // While playing during 150ms remote transcode coalesce, a small pre-seek ticker tick stays held
        assertTrue(shouldKeepPendingScrubberSeek(pending, positionMs = 10_250L))
        assertEquals(
            0.6f,
            computeScrubberFraction(
                durationMs = durationMs,
                positionMs = 10_250L,
                isScrubbing = false,
                scrubFraction = 0f,
                pendingSeek = pending,
            ),
            1e-6f,
        )

        // Once authoritative position updates to the sought target (even for small paused seeks), clears immediately
        assertFalse(shouldKeepPendingScrubberSeek(pending, positionMs = 120_000L))
        assertEquals(
            0.6f,
            computeScrubberFraction(
                durationMs = durationMs,
                positionMs = 120_000L,
                isScrubbing = false,
                scrubFraction = 0f,
                pendingSeek = pending,
            ),
            1e-6f,
        )
        val smallPausedPending = PendingScrubberSeek(
            fraction = 10_500f / durationMs,
            baselinePositionMs = 10_000L,
            targetPositionMs = 10_500L,
            epoch = 2,
        )
        assertFalse(shouldKeepPendingScrubberSeek(smallPausedPending, positionMs = 10_500L))

        // Clearing pendingSeek (song change or timeout expiry) reverts cleanly to authoritative positionMs
        assertFalse(shouldKeepPendingScrubberSeek(null, positionMs = 10_000L))
        assertEquals(
            0.05f,
            computeScrubberFraction(
                durationMs = durationMs,
                positionMs = 10_000L,
                isScrubbing = false,
                scrubFraction = 0.6f,
                pendingSeek = null,
            ),
            1e-6f,
        )
    }

    @Test
    fun `sleep timer active slice emits only on on-off transitions despite 200ms countdown ticks`() = runBlocking {
        val rawFlow = MutableStateFlow(SleepTimerState())
        val source = SleepTimerSource(rawFlow)
        val activeEmissions = mutableListOf<Boolean>()

        val collectJob = launch(start = CoroutineStart.UNDISPATCHED) {
            source.sleepTimerFlow
                .map { it.isActive }
                .distinctUntilChanged()
                .collect { activeEmissions += it }
        }

        // Start 15m timer and emit multiple 200ms countdown ticks
        rawFlow.value = SleepTimerState(mode = SleepTimerMode.FIXED_DURATION, remainingMs = 900_000L, totalDurationMs = 900_000L)
        yield()
        rawFlow.value = SleepTimerState(mode = SleepTimerMode.FIXED_DURATION, remainingMs = 899_800L, totalDurationMs = 900_000L)
        yield()
        rawFlow.value = SleepTimerState(mode = SleepTimerMode.FIXED_DURATION, remainingMs = 899_600L, totalDurationMs = 900_000L)
        yield()
        rawFlow.value = SleepTimerState(mode = SleepTimerMode.FIXED_DURATION, remainingMs = 9_800L, totalDurationMs = 900_000L, isFadingOut = true)
        yield()
        // Cancel timer
        rawFlow.value = SleepTimerState()
        yield()

        collectJob.cancel()
        assertEquals(listOf(false, true, false), activeEmissions)
    }

    @Test
    fun `resolveToggledCrossfadeDurationSec turns off cleanly and restores bounded seconds`() {
        assertEquals(0, resolveToggledCrossfadeDurationSec(enabled = false, lastEnabledDurationSec = 5))
        assertEquals(5, resolveToggledCrossfadeDurationSec(enabled = true, lastEnabledDurationSec = 5))
        assertEquals(1, resolveToggledCrossfadeDurationSec(enabled = true, lastEnabledDurationSec = 0))
        assertEquals(12, resolveToggledCrossfadeDurationSec(enabled = true, lastEnabledDurationSec = 25))
    }

    @Test
    fun `resolveSelectedCrossfadeTransition handles off fixed and automix cleanly`() {
        assertEquals(
            CrossfadeMode.OFF to 0,
            resolveSelectedCrossfadeTransition(CrossfadeMode.OFF, lastEnabledDurationSec = 6),
        )
        assertEquals(
            CrossfadeMode.FIXED to 6,
            resolveSelectedCrossfadeTransition(CrossfadeMode.FIXED, lastEnabledDurationSec = 6),
        )
        assertEquals(
            CrossfadeMode.FIXED to 1,
            resolveSelectedCrossfadeTransition(CrossfadeMode.FIXED, lastEnabledDurationSec = 0),
        )
        assertEquals(
            CrossfadeMode.FIXED to 12,
            resolveSelectedCrossfadeTransition(CrossfadeMode.FIXED, lastEnabledDurationSec = 20),
        )
        assertEquals(
            CrossfadeMode.AUTOMIX to null,
            resolveSelectedCrossfadeTransition(CrossfadeMode.AUTOMIX, lastEnabledDurationSec = 6),
        )
    }

    @Test
    fun `resolveOnDemandProbedTracks skips cold remote probe until quality dialog opens and caches per song`() = runBlocking {
        val cache = SourceProbeResultCache(maxEntries = 2)
        val srv = ServerId("srv-probe")
        val songA = Song(
            id = "m4a-a",
            serverId = srv,
            title = "Track A",
            displayArtist = "Artist",
            suffix = "m4a",
            contentType = "audio/mp4",
            path = "/music/a.m4a",
            sizeBytes = 12_345_678L,
        )
        val songB = songA.copy(id = "m4a-b", title = "Track B", path = "/music/b.m4a")
        val songC = songA.copy(id = "m4a-c", title = "Track C", path = "/music/c.m4a")
        val alacTrack = listOf(AudioTrackInfo(codec = AudioCodec.ALAC, bitDepth = 24, sampleRateHz = 96_000))
        var fetchCount = 0

        // Regular Now Playing open (shouldProbe = false): zero probe requests
        val cold = resolveOnDemandProbedTracks(
            song = songA,
            offlineMode = false,
            shouldProbe = false,
            cache = cache,
        ) { _, _ ->
            fetchCount += 1
            alacTrack
        }
        assertTrue(cold.isEmpty())
        assertEquals(0, fetchCount)

        // Opening audio quality dialog (shouldProbe = true): probes once and caches
        val onDemand = resolveOnDemandProbedTracks(
            song = songA,
            offlineMode = false,
            shouldProbe = true,
            cache = cache,
        ) { _, _ ->
            fetchCount += 1
            alacTrack
        }
        assertEquals(alacTrack, onDemand)
        assertEquals(1, fetchCount)

        // Reopening dialog or closing dialog reuses cached result with zero additional probes
        val afterClose = resolveOnDemandProbedTracks(
            song = songA,
            offlineMode = false,
            shouldProbe = false,
            cache = cache,
        ) { _, _ ->
            fetchCount += 1
            alacTrack
        }
        val reopen = resolveOnDemandProbedTracks(
            song = songA,
            offlineMode = false,
            shouldProbe = true,
            cache = cache,
        ) { _, _ ->
            fetchCount += 1
            alacTrack
        }
        assertEquals(alacTrack, afterClose)
        assertEquals(alacTrack, reopen)
        assertEquals(1, fetchCount)

        // Empty results (e.g. transient network error) are never cached so future retries succeed
        val emptySong = songA.copy(id = "m4a-empty", title = "Track Empty", path = "/music/empty.m4a")
        assertTrue(
            resolveOnDemandProbedTracks(emptySong, false, true, cache) { _, _ ->
                fetchCount += 1
                emptyList()
            }.isEmpty(),
        )
        assertEquals(2, fetchCount)
        val retried = resolveOnDemandProbedTracks(emptySong, false, true, cache) { _, _ ->
            fetchCount += 1
            alacTrack
        }
        assertEquals(alacTrack, retried)
        assertEquals(3, fetchCount)

        // LRU eviction honors maxEntries for valid non-empty results
        resolveOnDemandProbedTracks(songB, false, true, cache) { _, _ -> fetchCount += 1; alacTrack }
        resolveOnDemandProbedTracks(songC, false, true, cache) { _, _ -> fetchCount += 1; alacTrack }
        assertEquals(2, cache.size())
        assertEquals(5, fetchCount)
    }

    @Test
    fun `resolveLyricsPanelVisible requires expanded sheet, lyrics mode, and foreground host`() {
        assertTrue(resolveLyricsPanelVisible(isExpanded = true, isLyricsMode = true, isHostStarted = true))
        assertFalse(resolveLyricsPanelVisible(isExpanded = false, isLyricsMode = true, isHostStarted = true))
        assertFalse(resolveLyricsPanelVisible(isExpanded = true, isLyricsMode = false, isHostStarted = true))
        assertFalse(resolveLyricsPanelVisible(isExpanded = true, isLyricsMode = true, isHostStarted = false))
    }

    @Test
    fun `resolveNowPlayingArtistAlpha uses 0_66 base contrast with Medium weight and lifts on bright backdrops`() {
        assertEquals(androidx.compose.ui.text.font.FontWeight.Medium, NOW_PLAYING_ARTIST_FONT_WEIGHT)
        assertEquals(0.66f, resolveNowPlayingArtistAlpha(0.05f), 1e-4f)
        assertEquals(0.66f, resolveNowPlayingArtistAlpha(0.35f), 1e-4f)
        assertEquals(0.66f, resolveNowPlayingArtistAlpha(Float.NaN), 1e-4f)
        assertTrue(resolveNowPlayingArtistAlpha(0.50f) in 0.68f..0.72f)
        assertEquals(0.74f, resolveNowPlayingArtistAlpha(0.80f), 1e-4f)
    }

    @Test
    fun `resolveNowPlayingVibrantColors preserves neutral white and tints saturated covers with high contrast`() {
        val neutral = resolveNowPlayingVibrantColors(androidx.compose.ui.graphics.Color(0xFF1D1E22))
        assertEquals(1f, neutral.timestampBase.red, 1e-4f)
        assertEquals(1f, neutral.timestampBase.green, 1e-4f)
        assertEquals(1f, neutral.timestampBase.blue, 1e-4f)
        assertEquals(NOW_PLAYING_ARTIST_BASE_ALPHA, neutral.artist.alpha, 0.005f)

        val crimson = resolveNowPlayingVibrantColors(
            ambientColor = androidx.compose.ui.graphics.Color(0xFF6B1A26),
            backdropShadowLuminance = 0.08f,
        )
        assertTrue(crimson.timestampBase.red > crimson.timestampBase.green)
        assertTrue(crimson.timestampBase.red > crimson.timestampBase.blue)
        assertTrue(crimson.artist.red > 0.90f)

        val brightWarm = resolveNowPlayingVibrantColors(
            ambientColor = androidx.compose.ui.graphics.Color(0xFFD8B86A),
            backdropShadowLuminance = 0.75f,
        )
        assertEquals(NOW_PLAYING_ARTIST_BRIGHT_MAX_ALPHA, brightWarm.artist.alpha, 0.005f)
        assertTrue(brightWarm.timestampRestAlpha > neutral.timestampRestAlpha)
        assertEquals(0.72f, neutral.qualityBadgeAlpha, 1e-4f)
        assertEquals(0.78f, brightWarm.qualityBadgeAlpha, 1e-4f)
        assertEquals(18f, QUALITY_BADGE_PILL_HEIGHT_DP, 1e-4f)
        assertEquals(3.5f, QUALITY_BADGE_CORNER_RADIUS_DP, 1e-4f)
        assertEquals(0.12f, QUALITY_BADGE_BG_ALPHA, 1e-4f)
        assertEquals(
            AmIcons.LosslessBadge.viewportWidth / AmIcons.LosslessBadge.viewportHeight,
            QUALITY_BADGE_WAVE_WIDTH_DP / QUALITY_BADGE_WAVE_HEIGHT_DP,
            0.01f,
        )
        assertTrue(brightWarm.volumeLow.alpha > neutral.volumeLow.alpha)
        assertTrue(brightWarm.volumeHigh.alpha > neutral.volumeHigh.alpha)
    }

    @Test
    fun `NowPlayingGlassOverlayMath computes anchored pivots, mount thresholds, and smooth transitions`() {
        val cardBounds = Rect(left = 48f, top = 700f, right = 1032f, bottom = 2100f)

        // Bottom-center toolbox button anchors at horizontal center & bottom edge, blooming upward
        val toolboxAnchor = Rect(left = 480f, top = 2180f, right = 600f, bottom = 2300f)
        val toolboxPivot = NowPlayingGlassOverlayMath.computeAnchorPivot(
            anchorBoundsInRoot = toolboxAnchor,
            cardBoundsInRoot = cardBounds,
        )
        assertEquals(0.5f, toolboxPivot.pivotX, 0.02f)
        assertEquals(1.0f, toolboxPivot.pivotY, 1e-4f)
        assertTrue(toolboxPivot.flipUpward)

        // Wide-left quality badge shifts pivot horizontally toward the left anchor within [0.12, 0.88]
        val leftBadgeAnchor = Rect(left = 100f, top = 1200f, right = 220f, bottom = 1260f)
        val leftPivot = NowPlayingGlassOverlayMath.computeAnchorPivot(
            anchorBoundsInRoot = leftBadgeAnchor,
            cardBoundsInRoot = cardBounds,
        )
        assertTrue("Expected left-biased pivotX, got ${leftPivot.pivotX}", leftPivot.pivotX < 0.25f)
        assertTrue(leftPivot.pivotX >= 0.12f)
        assertTrue(leftPivot.pivotY in 0.08f..1.0f)

        // Missing anchor falls back cleanly to bottom-center
        val fallbackPivot = NowPlayingGlassOverlayMath.computeAnchorPivot(null, cardBounds)
        assertEquals(0.5f, fallbackPivot.pivotX, 1e-4f)
        assertEquals(1.0f, fallbackPivot.pivotY, 1e-4f)
        assertTrue(fallbackPivot.flipUpward)

        // Mount lifecycle & scrim bounds
        assertTrue(NowPlayingGlassOverlayMath.shouldStayMounted(visible = true, progress = 0f))
        assertTrue(NowPlayingGlassOverlayMath.shouldStayMounted(visible = false, progress = 0.05f))
        assertFalse(NowPlayingGlassOverlayMath.shouldStayMounted(visible = false, progress = 0.001f))
        assertFalse(NowPlayingGlassOverlayMath.shouldStayMounted(visible = false, progress = Float.NaN))
        assertEquals(0f, NowPlayingGlassOverlayMath.computeScrimAlpha(0f), 1e-5f)
        assertEquals(NowPlayingGlassOverlayMath.MAX_SCRIM_ALPHA, NowPlayingGlassOverlayMath.computeScrimAlpha(1f), 1e-5f)

        // JellyOverlayTransition C0 continuity & clean open/close endpoints
        for (transition in listOf(
            NowPlayingGlassOverlayMath.DefaultCardTransition,
            NowPlayingGlassOverlayMath.FullScreenShareTransition,
        )) {
            val openMid = transition.computeFrame(
                JellyOverlayTransitionContext(
                    rawProgress = 0.5f,
                    phase = JellyTransitionPhase.OPENING,
                    isAnchored = true,
                    flipUpward = true,
                    defaultPivotX = 0.5f,
                    defaultPivotY = 1.0f,
                    densityPxPerDp = 3f,
                    reducedMotion = false,
                ),
            )
            val closeMid = transition.computeFrame(
                JellyOverlayTransitionContext(
                    rawProgress = 0.5f,
                    phase = JellyTransitionPhase.CLOSING,
                    isAnchored = true,
                    flipUpward = true,
                    defaultPivotX = 0.5f,
                    defaultPivotY = 1.0f,
                    densityPxPerDp = 3f,
                    reducedMotion = false,
                ),
            )
            assertEquals(openMid.scaleX, closeMid.scaleX, 1e-5f)
            assertEquals(openMid.scaleY, closeMid.scaleY, 1e-5f)
            assertEquals(openMid.alpha, closeMid.alpha, 1e-5f)

            val settled = transition.computeFrame(
                JellyOverlayTransitionContext(
                    rawProgress = 1f,
                    phase = JellyTransitionPhase.OPENING,
                    isAnchored = true,
                    flipUpward = true,
                    defaultPivotX = 0.5f,
                    defaultPivotY = 1.0f,
                    densityPxPerDp = 3f,
                    reducedMotion = false,
                ),
            )
            assertEquals(1f, settled.scaleX, 1e-4f)
            assertEquals(1f, settled.scaleY, 1e-4f)
            assertEquals(1f, settled.alpha, 1e-4f)
            assertEquals(1f, settled.contentAlpha, 1e-4f)
        }
    }

    @Test
    fun `NowPlayingGlassOverlayMath retains signal path details during close and gates 120Hz glass optics`() {
        // Signal path details remain populated across the entire closing animation while mounted
        assertTrue(
            NowPlayingGlassOverlayMath.shouldIncludeSignalPathDetails(
                isExpanded = true,
                showQualityDialog = true,
                isQualityOverlayMounted = false,
                isHostStarted = true,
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
        assertFalse(
            NowPlayingGlassOverlayMath.shouldIncludeSignalPathDetails(
                isExpanded = true,
                showQualityDialog = false,
                isQualityOverlayMounted = false,
                isHostStarted = true,
            ),
        )
        assertFalse(
            NowPlayingGlassOverlayMath.shouldIncludeSignalPathDetails(
                isExpanded = false,
                showQualityDialog = true,
                isQualityOverlayMounted = true,
                isHostStarted = true,
            ),
        )

        // Menu backdrop activates synchronously on Frame 0 (showQualityDialog = true) before mount
        // completes, and freezes only once mounted so every open records a fresh backdrop first.
        assertTrue(
            NowPlayingGlassOverlayMath.shouldKeepMenuBackdropActive(
                isContextMenuActive = false,
                showGoToSheet = false,
                showQualityDialog = true,
                isQualityOverlayMounted = false,
                showExtrasSheet = false,
                isExtrasOverlayMounted = false,
                showHifiDspSheet = false,
                isHifiDspOverlayMounted = false,
            ),
        )
        assertFalse(
            NowPlayingGlassOverlayMath.shouldFreezeAnchoredOverlayBackdrop(
                isContextMenuActive = false,
                showGoToSheet = false,
                isAnchoredOverlayMounted = false,
            ),
        )
        assertTrue(
            NowPlayingGlassOverlayMath.shouldFreezeAnchoredOverlayBackdrop(
                isContextMenuActive = false,
                showGoToSheet = false,
                isAnchoredOverlayMounted = true,
            ),
        )
        assertFalse(
            NowPlayingGlassOverlayMath.shouldFreezeAnchoredOverlayBackdrop(
                isContextMenuActive = true,
                showGoToSheet = false,
                isAnchoredOverlayMounted = true,
            ),
        )

        // Opening frame deferral & optical highlight / backdrop sampling gates
        assertTrue(NowPlayingGlassOverlayMath.shouldDeferOpeningFrame(visible = true, currentProgress = 0f))
        assertFalse(NowPlayingGlassOverlayMath.shouldDeferOpeningFrame(visible = true, currentProgress = 0.25f))
        assertFalse(NowPlayingGlassOverlayMath.shouldDeferOpeningFrame(visible = false, currentProgress = 0f))
        assertFalse(NowPlayingGlassOverlayMath.shouldSampleGlassBackdrop(0f))
        assertFalse(NowPlayingGlassOverlayMath.shouldSampleGlassBackdrop(0.005f))
        assertTrue(NowPlayingGlassOverlayMath.shouldSampleGlassBackdrop(0.05f))
        assertFalse(NowPlayingGlassOverlayMath.shouldDrawGlassRim(0f))
        assertFalse(NowPlayingGlassOverlayMath.shouldDrawGlassRim(0.005f))
        assertTrue(NowPlayingGlassOverlayMath.shouldDrawGlassRim(0.05f))
        assertTrue(NowPlayingGlassOverlayMath.shouldDrawGlassRim(1f))
    }

    @Test
    fun `resolveNowPlayingLiquidGlassEnvironment forces dark glass polarity in Light theme and preserves Dark or OLED`() {
        val hapticCallback = {}
        val lightEnv = LiquidGlassEnvironment(
            isDark = false,
            isOled = false,
            motionTimeScale = 0.5f,
            onConfirmHaptic = hapticCallback,
        )

        val resolvedFromLight = resolveNowPlayingLiquidGlassEnvironment(lightEnv)
        assertTrue(resolvedFromLight.isDark)
        assertFalse(resolvedFromLight.isOled)
        assertEquals(AmDarkColors.glassTintBar, resolvedFromLight.defaultSurfaceTint)
        assertEquals(AmDarkColors.glassBorderHighlight, resolvedFromLight.defaultBorderHighlight)
        assertEquals(lightEnv.defaultBrandAccent, resolvedFromLight.defaultBrandAccent)
        assertEquals(lightEnv.defaultOnArtworkPillTint, resolvedFromLight.defaultOnArtworkPillTint)
        assertEquals(0.5f, resolvedFromLight.motionTimeScale, 1e-6f)
        assertSame(hapticCallback, resolvedFromLight.onConfirmHaptic)

        // Overlay sheets & small glass surfaces inside Now Playing must never resolve LightRegular
        assertEquals(
            LiquidGlassFaceRecipe.DarkLarge,
            LiquidGlassFaceRecipe.resolve(
                isDark = resolvedFromLight.isDark,
                isOled = resolvedFromLight.isOled,
                isLarge = true,
            ),
        )
        assertEquals(
            LiquidGlassFaceRecipe.DarkSmall,
            LiquidGlassFaceRecipe.resolve(
                isDark = resolvedFromLight.isDark,
                isOled = resolvedFromLight.isOled,
                isLarge = false,
            ),
        )

        val darkEnv = LiquidGlassEnvironment(
            isDark = true,
            isOled = false,
            defaultSurfaceTint = AmDarkColors.glassTintBar,
            defaultBorderHighlight = AmDarkColors.glassBorderHighlight,
        )
        assertSame(darkEnv, resolveNowPlayingLiquidGlassEnvironment(darkEnv))

        val oledEnv = LiquidGlassEnvironment(
            isDark = true,
            isOled = true,
            defaultSurfaceTint = AmOledBlackColors.glassTintBar,
            defaultBorderHighlight = AmOledBlackColors.glassBorderHighlight,
        )
        assertSame(oledEnv, resolveNowPlayingLiquidGlassEnvironment(oledEnv))
    }

    @Test
    fun `circular Now Playing header pills disable face brightening for Cover-Lyrics-Queue parity`() {
        assertEquals(LiquidGlassFaceRecipe.Disabled, NOW_PLAYING_CIRCULAR_PILL_FACE_RECIPE)
        assertFalse(NOW_PLAYING_CIRCULAR_PILL_FACE_RECIPE.enabled)
        assertEquals(0f, NOW_PLAYING_CIRCULAR_PILL_FACE_RECIPE.black, 1e-6f)
        assertEquals(0f, NOW_PLAYING_CIRCULAR_PILL_FACE_RECIPE.faceFillAlpha, 1e-6f)
        assertEquals(0, NOW_PLAYING_CIRCULAR_PILL_FACE_RECIPE.quantizedHashKey())
    }

    private fun collectPaths(group: VectorGroup): List<VectorPath> {
        val result = mutableListOf<VectorPath>()
        for (i in 0 until group.size) {
            when (val node = group[i]) {
                is VectorPath -> result += node
                is VectorGroup -> result += collectPaths(node)
            }
        }
        return result
    }
}
