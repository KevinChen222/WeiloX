package com.amplayer.navidrome.core.playback.stream.sabr

import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.source.BaseMediaSource
import androidx.media3.exoplayer.source.MediaPeriod
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SinglePeriodTimeline
import androidx.media3.exoplayer.upstream.Allocator
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.source.NoOpPluginDiagnosticLogger
import com.amplayer.navidrome.core.source.PluginDiagnosticLogger
import com.amplayer.navidrome.core.source.PluginOutboundUrlGuard
import com.amplayer.navidrome.core.source.ResolvedStreamMedia
import java.io.IOException
import okhttp3.OkHttpClient

/**
 * Clean-room Media3 [BaseMediaSource] for non-live, non-DRM SABR v1 VoD audio playback.
 *
 * Allocates a fresh, strictly per-period [SabrSessionController] on every [createPeriod] call so
 * no mutable session state (buffered ranges, cookies, contexts, redirects, or request sequence)
 * ever leaks across tracks, loops, retries, or account switches. Never touches `SimpleCache`,
 * offline download files, or `ChunkedRangeDataSource`.
 */
@UnstableApi
internal class SabrMediaSource(
    private val mediaItem: MediaItem,
    private val serverId: ServerId,
    private val songId: String,
    private val initialResolved: ResolvedStreamMedia,
    private val selectedTrack: SabrSelectedAudioTrack,
    private val pluginOkHttpClient: OkHttpClient,
    private val outboundUrlGuard: PluginOutboundUrlGuard = PluginOutboundUrlGuard.DEFAULT,
    private val reloader: SabrSessionReloader? = null,
    private val diagnosticLogger: PluginDiagnosticLogger = NoOpPluginDiagnosticLogger,
    private val injectedDurationMs: Long = 0L,
    private val initialCorrelationId: String = SabrSessionController.newCorrelationId(),
    private val allowLoopbackHttpForTests: Boolean = false,
) : BaseMediaSource() {

    private var timelineDurationUs: Long = computeInitialDurationUs()
    private var createdFirstPeriod: Boolean = false
    private var sourcePreparationError: IOException? = null

    override fun getMediaItem(): MediaItem = mediaItem

    override fun prepareSourceInternal(mediaTransferListener: TransferListener?) {
        sourcePreparationError = null
        try {
            SabrOutboundSecurity(
                serverId = serverId,
                correlationId = initialCorrelationId,
                outboundUrlGuard = outboundUrlGuard,
                allowLoopbackHttpForTests = allowLoopbackHttpForTests,
            ).validateLaunchConfig(initialResolved, stagePrefix = "init")
        } catch (error: IOException) {
            sourcePreparationError = error
            return
        }
        publishTimeline()
    }

    internal fun prepareSourceInternalForTest() {
        prepareSourceInternal(mediaTransferListener = null)
    }

    @Throws(IOException::class)
    override fun maybeThrowSourceInfoRefreshError() {
        sourcePreparationError?.let { throw it }
    }

    override fun createPeriod(
        id: MediaSource.MediaPeriodId,
        allocator: Allocator,
        startPositionUs: Long,
    ): MediaPeriod {
        val periodCorrelationId = if (!createdFirstPeriod) {
            createdFirstPeriod = true
            initialCorrelationId
        } else {
            SabrSessionController.newCorrelationId()
        }
        val session = SabrSessionController(
            serverId = serverId,
            songId = songId,
            initialResolved = initialResolved,
            selectedTrack = selectedTrack,
            basePluginOkHttpClient = pluginOkHttpClient,
            outboundUrlGuard = outboundUrlGuard,
            reloader = reloader,
            diagnosticLogger = diagnosticLogger,
            correlationId = periodCorrelationId,
            allowLoopbackHttpForTests = allowLoopbackHttpForTests,
        )
        return SabrMediaPeriod(
            allocator = allocator,
            session = session,
            onDurationDiscoveredUs = ::updateTimelineDurationUs,
        )
    }

    override fun releasePeriod(mediaPeriod: MediaPeriod) {
        (mediaPeriod as? SabrMediaPeriod)?.release()
    }

    override fun releaseSourceInternal() = Unit

    private fun updateTimelineDurationUs(discoveredDurationUs: Long) {
        if (discoveredDurationUs <= 0L || discoveredDurationUs == timelineDurationUs) return
        timelineDurationUs = discoveredDurationUs
        publishTimeline()
    }

    private fun publishTimeline() {
        refreshSourceInfo(
            SinglePeriodTimeline(
                /* durationUs = */ timelineDurationUs,
                /* isSeekable = */ true,
                /* isDynamic = */ false,
                /* useLiveConfiguration = */ false,
                /* manifest = */ null,
                /* mediaItem = */ mediaItem,
            ),
        )
    }

    private fun computeInitialDurationUs(): Long {
        val ms = initialResolved.sabr?.durationMs?.takeIf { it > 0L }
            ?: selectedTrack.format.approxDurationMs?.takeIf { it > 0L }
            ?: injectedDurationMs.takeIf { it > 0L }
            ?: return C.TIME_UNSET
        return ms * 1_000L
    }
}
