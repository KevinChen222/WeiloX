package com.amplayer.navidrome.ui.player

import androidx.compose.ui.text.AnnotatedString
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.PlaybackAudioInput
import com.amplayer.navidrome.core.playback.PlaybackAudioTelemetry
import com.amplayer.navidrome.core.playback.PlaybackPcmChanges
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.amplayer.navidrome.core.source.PluginErrorCode
import com.amplayer.navidrome.core.source.PluginLocalHelperUnavailableException
import com.amplayer.navidrome.core.source.PluginSourceException
import com.amplayer.navidrome.data.NowPlayingBadgeMode
import com.amplayer.navidrome.ui.common.ErrorMessages
import com.amplayer.navidrome.ui.plugin.PluginAuthTab
import com.amplayer.navidrome.ui.plugin.PluginErrorRemediation
import com.amplayer.navidrome.ui.plugin.resolvePluginErrorRemediation
import com.amplayer.navidrome.ui.plugin.toPreferredAuthTab
import com.amplayer.navidrome.ui.plugin.toRemediationActionLabelRes
import java.net.ConnectException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Stage4PlayerAndErrorMappingTest {

    @Test
    fun scrubberDisabledWhenCurrentMediaItemIsNotSeekable() {
        assertFalse(isProgressScrubEnabled(durationMs = 12_000L, isCurrentItemSeekable = false))
        assertFalse(isProgressScrubEnabled(durationMs = 0L, isCurrentItemSeekable = true))
        assertTrue(isProgressScrubEnabled(durationMs = 12_000L, isCurrentItemSeekable = true))
    }

    @Test
    fun alacDisplaysAsAlacNeverFlacAndAacNeverHardcodes320kbps() {
        val song = Song(
            id = "123",
            serverId = ServerId.forPlugin("generic_helper"),
            title = "Test 440 Hz",
            displayArtist = "Generated",
            suffix = "m4a",
            contentType = "audio/mp4",
        )
        val alacInput = PlaybackAudioInput(
            mimeType = "audio/alac",
            containerMimeType = "audio/mp4",
            sampleRateHz = 48_000,
            bitDepth = 16,
            channelCount = 2,
        )
        val alacTelemetry = PlaybackAudioTelemetry(
            queueItemId = "q-1",
            input = alacInput,
            isSourceOriginal = true,
            isPreview = false,
        )
        val alacCodecBadge = playerMediaInfo(
            song = song,
            track = null,
            sourceInput = alacInput,
            telemetry = alacTelemetry,
            badgeMode = NowPlayingBadgeMode.CODEC_FORMAT,
        )
        assertEquals("ALAC", alacCodecBadge.badgeLabel)
        assertFalse("ALAC must never be labeled FLAC", alacCodecBadge.badgeLabel.contains("FLAC", ignoreCase = true))
        assertTrue(alacCodecBadge.isSourceLossless)

        val aacInput = PlaybackAudioInput(
            mimeType = "audio/mp4a-latm",
            containerMimeType = "audio/mp4",
            bitrateBps = null,
            sampleRateHz = 44_100,
            channelCount = 2,
        )
        val aacTelemetry = PlaybackAudioTelemetry(
            queueItemId = "q-2",
            input = aacInput,
            isSourceOriginal = true,
            isPreview = false,
        )
        val aacQualityInfo = playerMediaInfo(
            song = song,
            track = null,
            sourceInput = aacInput,
            telemetry = aacTelemetry,
            badgeMode = NowPlayingBadgeMode.QUALITY_LABEL,
        )
        assertEquals("AAC", aacQualityInfo.badgeLabel)
        assertFalse("AAC without decoded bitrate must never show 320kbps", aacQualityInfo.badgeLabel.contains("320"))
    }

    @Test
    fun previewStreamsExplicitlyIndicatePreviewInBadgeAndSignalPath() {
        val zhBadge = formatPreviewQualityBadgeLabel(AnnotatedString("AAC"), isPreview = true, previewLabel = "试听")
        val enBadge = formatPreviewQualityBadgeLabel(AnnotatedString("AAC"), isPreview = true)
        assertEquals("试听 · AAC", zhBadge.text)
        assertEquals("Preview · AAC", enBadge.text)

        val mediaInfo = PlayerMediaInfo(
            badgeLabel = "AAC",
            isAtmos = false,
            isLosslessBadge = false,
            isSourceLossless = false,
        )
        val zhStatus = resolveSignalPathSourceStatus(mediaInfo, isPreview = true, previewLabel = "试听")
        val enStatus = resolveSignalPathSourceStatus(mediaInfo, isPreview = true)
        assertEquals("试听 · AAC", zhStatus?.literal)
        assertEquals("Preview · AAC", enStatus?.literal)

        val previewOverall = resolveSignalPathOverallStatus(
            mediaInfo = mediaInfo,
            playbackState = PlaybackUiState(),
            appliedGainDb = null,
            output = null,
            changes = PlaybackPcmChanges(sampleRateChanged = false, precisionReduced = false, channelsReduced = false),
            device = null,
            telemetry = PlaybackAudioTelemetry(queueItemId = "q-preview", isPreview = true),
        )
        assertEquals(SignalPathTone.WARNING, previewOverall.stageTones.first())
    }

    @Test
    fun errorMessagesMapsLocalHelperEconnrefusedToBilingualGuidanceNeverAuthExpired() {
        val fallbackResolver: (Int, Array<out Any>) -> String = { resId, _ -> "res:$resId" }

        val helperEx = PluginLocalHelperUnavailableException("127.0.0.1", 17861)
        assertEquals(
            PluginLocalHelperUnavailableException.MESSAGE_ZH,
            ErrorMessages.formatDetailLoadError(helperEx, fallbackResolver, languageTag = "zh-CN"),
        )
        assertEquals(
            PluginLocalHelperUnavailableException.MESSAGE_EN,
            ErrorMessages.formatDetailLoadError(helperEx, fallbackResolver, languageTag = "en-US"),
        )

        val rawLoopbackConnect = ConnectException("Failed to connect to /127.0.0.1:17861")
        assertTrue(ErrorMessages.isLocalHelperConnectionRefused(rawLoopbackConnect))
        assertEquals(
            PluginLocalHelperUnavailableException.MESSAGE_ZH,
            ErrorMessages.formatDetailLoadError(rawLoopbackConnect, fallbackResolver, languageTag = "zh-CN"),
        )
        assertEquals(
            PluginLocalHelperUnavailableException.MESSAGE_EN,
            ErrorMessages.formatDetailLoadError(rawLoopbackConnect, fallbackResolver, languageTag = "en-US"),
        )

        val remoteConnect = ConnectException("Failed to connect to api.example.com/93.184.216.34:443")
        assertFalse(ErrorMessages.isLocalHelperConnectionRefused(remoteConnect))
    }

    @Test
    fun nowPlayingTransportActionsWiresRetryPlaybackIndependentlyFromDismissError() {
        var retried = 0
        var dismissed = 0
        val actions = NowPlayingTransportActions(
            onTogglePlayPause = {},
            onSkipPrevious = {},
            onSkipNext = {},
            onSeekTo = {},
            onToggleShuffle = {},
            onCycleRepeatMode = {},
            onToggleAutoplay = {},
            onToggleFavoriteCurrent = {},
            onDismissError = { dismissed++ },
            onRetryPlayback = { retried++ },
        )
        actions.onRetryPlayback()
        assertEquals(1, retried)
        assertEquals(0, dismissed)

        actions.onDismissError()
        assertEquals(1, retried)
        assertEquals(1, dismissed)
    }

    @Test
    fun expandedPluginErrorTaxonomyMapsToDistinctMessagesAndRemediation() {
        val resolver: (Int, Array<out Any>) -> String = { resId, _ -> "res:$resId" }

        assertEquals(
            "res:${R.string.plugin_error_verification_required}",
            ErrorMessages.formatDetailLoadError(PluginSourceException(PluginErrorCode.VERIFICATION_REQUIRED), resolver),
        )
        assertEquals(
            "res:${R.string.plugin_error_subscription_required}",
            ErrorMessages.formatDetailLoadError(PluginSourceException(PluginErrorCode.SUBSCRIPTION_REQUIRED), resolver),
        )
        assertEquals(
            "res:${R.string.plugin_error_geo_restricted}",
            ErrorMessages.formatDetailLoadError(PluginSourceException(PluginErrorCode.GEO_RESTRICTED), resolver),
        )
        assertEquals(
            "res:${R.string.plugin_error_stream_protection_required}",
            ErrorMessages.formatDetailLoadError(
                PluginSourceException(PluginErrorCode.STREAM_PROTECTION_REQUIRED),
                resolver,
            ),
        )

        assertEquals(PluginErrorRemediation.SIGN_IN, resolvePluginErrorRemediation(PluginErrorCode.VERIFICATION_REQUIRED))
        assertEquals(PluginErrorRemediation.SIGN_IN, resolvePluginErrorRemediation(PluginErrorCode.STREAM_PROTECTION_REQUIRED))
        assertEquals(PluginAuthTab.WEB, PluginErrorCode.VERIFICATION_REQUIRED.toPreferredAuthTab())
        assertEquals(PluginAuthTab.WEB, PluginErrorCode.STREAM_PROTECTION_REQUIRED.toPreferredAuthTab())
        assertEquals(PluginAuthTab.VARIABLES, PluginErrorCode.SETUP_REQUIRED.toPreferredAuthTab())
        assertEquals(R.string.plugin_error_action_verify, PluginErrorCode.VERIFICATION_REQUIRED.toRemediationActionLabelRes())
        assertEquals(R.string.plugin_error_action_sign_in, PluginErrorCode.AUTH_EXPIRED.toRemediationActionLabelRes())
        assertEquals(R.string.plugin_error_action_configure, PluginErrorCode.SETUP_REQUIRED.toRemediationActionLabelRes())
        assertEquals(null, PluginErrorCode.GEO_RESTRICTED.toRemediationActionLabelRes())

        // Bare media-CDN errors (e.g. SABR HTTP 403 -> errorPluginCode = null) must never surface login remediation.
        val sabr403State = PlaybackUiState(
            errorMessage = "The media server rejected this playback request. Please try again later.",
            errorPluginCode = null,
        )
        assertEquals(null, resolvePluginErrorRemediation(sabr403State.errorPluginCode))
        assertEquals(null, sabr403State.errorPluginCode.toRemediationActionLabelRes())
    }
}
