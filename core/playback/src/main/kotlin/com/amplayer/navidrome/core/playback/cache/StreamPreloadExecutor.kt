package com.amplayer.navidrome.core.playback.cache

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheKeyFactory
import androidx.media3.datasource.cache.CacheWriter
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.source.AudioQualityTier
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible

/**
 * Snapshot of playback state relevant to deciding whether and what to preload next into
 * the stream-while-listening `SimpleCache` or memory-only adaptive/DRM pre-warmer.
 */
internal data class NextTrackPreloadContext(
    val isReadyAndPlaying: Boolean,
    val currentQueueItemId: String?,
    val currentSong: Song?,
    val nextQueueItemId: String?,
    val nextSong: Song?,
    val transcodeProfile: TranscodeProfile,
    val estimateContentLength: Boolean = transcodeProfile.estimateContentLength,
    val isOfflineMode: Boolean = false,
    val hasNetwork: Boolean = true,
    val isStreamCacheEnabled: Boolean = true,
    val qualityTier: AudioQualityTier? = null,
    val crossfadeDurationSec: Int = 0,
    val approachingTransition: Boolean = false,
    val currentTrackRemainingMs: Long? = null,
)

internal object NextTrackPreloadBudget {
    private const val MAX_BITRATE_KBPS_FOR_MATH: Long = 100_000L
    private const val MAX_CROSSFADE_DURATION_FOR_PRELOAD_SECONDS: Int = 30

    fun resolveEffectivePreloadDurationSeconds(
        basePreloadDurationSeconds: Int,
        crossfadeDurationSec: Int,
    ): Int {
        val safeBase = basePreloadDurationSeconds.coerceAtLeast(1)
        val safeCrossfade = crossfadeDurationSec.coerceIn(0, MAX_CROSSFADE_DURATION_FOR_PRELOAD_SECONDS)
        return if (safeCrossfade <= 0) safeBase else maxOf(safeBase, safeCrossfade + NextTrackStreamPreloader.CROSSFADE_PRELOAD_MARGIN_SECONDS)
    }

    fun estimatePreloadBytesForDuration(
        song: Song,
        durationSeconds: Int,
        transcodeProfile: TranscodeProfile,
    ): Long {
        val safeDurationSec = durationSeconds.coerceAtLeast(1)
        if (!transcodeProfile.isOriginalStream) {
            val targetKbps = transcodeProfile.maxBitRateKbps
            return if (targetKbps > 0) computeBitrateEstimateBytes(targetKbps, safeDurationSec)
            else computeFormatFallbackBytes(transcodeProfile.format.isLossless, safeDurationSec)
        }
        val knownBitRateKbps = song.bitRateKbps?.takeIf { it > 0 }
        val estimate = if (knownBitRateKbps != null) computeBitrateEstimateBytes(knownBitRateKbps, safeDurationSec)
        else computeFormatFallbackBytes(song.isLosslessAudio, safeDurationSec)
        return if (song.sizeBytes > 0L) minOf(estimate, song.sizeBytes) else estimate
    }

    private fun computeBitrateEstimateBytes(bitRateKbps: Int, durationSeconds: Int): Long {
        val safeKbps = bitRateKbps.toLong().coerceAtMost(MAX_BITRATE_KBPS_FOR_MATH)
        val payloadBytes = (safeKbps * 1_000L / 8L) * durationSeconds.toLong()
        return (payloadBytes + NextTrackStreamPreloader.HEADER_MARGIN_BYTES)
            .coerceIn(NextTrackStreamPreloader.MIN_PRELOAD_BYTES, NextTrackStreamPreloader.MAX_PRELOAD_BYTES)
    }

    private fun computeFormatFallbackBytes(isLossless: Boolean, durationSeconds: Int): Long {
        val base15s = if (isLossless) NextTrackStreamPreloader.UNKNOWN_BITRATE_LOSSLESS_15S_BYTES
        else NextTrackStreamPreloader.UNKNOWN_BITRATE_COMPRESSED_15S_BYTES
        if (durationSeconds == NextTrackStreamPreloader.DEFAULT_PRELOAD_DURATION_SECONDS) return base15s
        val scaled = (base15s * durationSeconds.toLong()) / NextTrackStreamPreloader.DEFAULT_PRELOAD_DURATION_SECONDS.toLong()
        return scaled.coerceIn(NextTrackStreamPreloader.MIN_PRELOAD_BYTES, NextTrackStreamPreloader.MAX_PRELOAD_BYTES)
    }
}

@UnstableApi
internal fun interface StreamPreloadExecutor {
    suspend fun preload(
        request: PlaybackStreamRequest,
        targetBytes: Long,
        onCancelHandle: (cancelAction: () -> Unit) -> Unit,
    )
}

@UnstableApi
internal class Media3CacheWriterExecutor(
    private val cache: Cache,
    private val backgroundUpstreamFactory: DataSource.Factory,
    private val cacheKeyFactory: CacheKeyFactory,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : StreamPreloadExecutor {

    override suspend fun preload(
        request: PlaybackStreamRequest,
        targetBytes: Long,
        onCancelHandle: (cancelAction: () -> Unit) -> Unit,
    ) {
        val streamUri = PlaybackStreamUri.encode(request)
        val dataSpec = DataSpec.Builder()
            .setUri(Uri.parse(streamUri))
            .setKey(request.cacheKey)
            .setPosition(0L)
            .setLength(targetBytes)
            .build()
        val cacheDataSource = CacheDataSource.Factory()
            .setCache(cache)
            .setUpstreamDataSourceFactory(backgroundUpstreamFactory)
            .setCacheKeyFactory(cacheKeyFactory)
            .createDataSource()
        val writer = CacheWriter(
            cacheDataSource,
            dataSpec,
            ByteArray(PRELOAD_BUFFER_BYTES),
            null,
        )
        onCancelHandle { writer.cancel() }
        runInterruptible(ioDispatcher) {
            writer.cache()
        }
    }

    private companion object {
        private const val PRELOAD_BUFFER_BYTES: Int = 32 * 1024
    }
}
