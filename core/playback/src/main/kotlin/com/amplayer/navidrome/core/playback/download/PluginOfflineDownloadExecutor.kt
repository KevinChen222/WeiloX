package com.amplayer.navidrome.core.playback.download

import androidx.media3.common.util.UnstableApi
import com.amplayer.navidrome.core.database.DownloadStatus
import com.amplayer.navidrome.core.database.OfflineDownloadRecord
import com.amplayer.navidrome.core.database.OfflineDownloadStore
import com.amplayer.navidrome.core.model.AudioFormat
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.network.CoverArtUrlProvider
import com.amplayer.navidrome.core.network.budget.SourceTrafficPriority
import com.amplayer.navidrome.core.playback.R
import com.amplayer.navidrome.core.playback.cache.AudioCacheKeyFactory
import com.amplayer.navidrome.core.playback.cache.allCandidates
import com.amplayer.navidrome.core.playback.cache.toStreamTranscodeHint
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.PluginOutboundUrlGuard
import com.amplayer.navidrome.core.source.ResolvedStreamMedia
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.core.source.StreamMediaFormat
import com.amplayer.navidrome.core.source.StreamPurpose
import com.amplayer.navidrome.core.source.StreamResolutionHints
import com.amplayer.navidrome.core.source.StreamUrlResolver
import java.net.ProtocolException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import okhttp3.OkHttpClient
import java.io.File
import kotlin.coroutines.coroutineContext

internal fun parseDownloadHttpStatusCode(error: Throwable): Int? {
    val message = error.message ?: return null
    if (!message.startsWith("HTTP ")) return null
    return message.removePrefix("HTTP ").substringBefore(':').trim().toIntOrNull()
}

/**
 * Executes plugin-backed offline downloads: capability gating, zero-copy `SimpleCache` promotion,
 * stream resolution, preview/DRM/HLS/policy rejection, and single HTTP 403/410 re-resolution.
 */
@UnstableApi
internal class PluginOfflineDownloadExecutor(
    private val downloadStore: OfflineDownloadStore,
    private val rangeDownloader: OfflineRangeDownloader,
    private val streamCacheController: StreamCacheController,
    private val storageDirs: OfflineStorageDirs,
    private val streamUrlResolver: StreamUrlResolver?,
    private val sourceCapabilitiesLookup: (ServerId) -> SourceCapabilities?,
    private val pluginOkHttpClient: OkHttpClient?,
    private val coverArtUrlProvider: CoverArtUrlProvider? = null,
    private val localizedMessage: (Int, String) -> String,
    private val streamingQualityCeilingProvider: () -> AudioQualityTier,
    private val lookupPendingSong: (OfflineDownloadKey) -> Song?,
    private val consumePendingSong: (OfflineDownloadKey) -> Unit,
    private val pauseForWifiIfDisallowed: suspend (OfflineDownloadKey, OfflineDownloadRecord) -> Boolean,
    private val completeDownload: suspend (OfflineDownloadRecord, File, File, Long) -> Unit,
) {
    fun supportsPluginDownload(serverId: ServerId): Boolean {
        val capabilities = sourceCapabilitiesLookup(serverId)
        return capabilities != null && capabilities.supportsDownload && !capabilities.isDelegatedDrm
    }

    fun resolveQualityTier(record: OfflineDownloadRecord): AudioQualityTier =
        if (record.format.equals(AudioFormat.RAW.apiFormatParam, ignoreCase = true) && record.maxBitRateKbps == 0) {
            when (val ceiling = streamingQualityCeilingProvider()) {
                AudioQualityTier.HI_RES, AudioQualityTier.LOSSLESS -> ceiling
                else -> AudioQualityTier.HI_RES
            }
        } else if (record.maxBitRateKbps >= 256) {
            AudioQualityTier.HIGH
        } else if (record.maxBitRateKbps >= 128) {
            AudioQualityTier.STANDARD
        } else {
            AudioQualityTier.LOW
        }

    suspend fun execute(
        record: OfflineDownloadRecord,
        profile: TranscodeProfile,
        targetFile: File,
        cacheStage: File,
    ) {
        val key = OfflineDownloadKey(record.serverId, record.songId)
        if (!supportsPluginDownload(record.serverId)) {
            downloadStore.markStatus(
                record.serverId,
                record.songId,
                DownloadStatus.FAILED,
                localizedMessage(
                    R.string.playback_download_unsupported,
                    OfflineDownloadManager.DOWNLOAD_UNSUPPORTED_MESSAGE,
                ),
            )
            return
        }
        val qualityTier = resolveQualityTier(record)
        val capabilities = sourceCapabilitiesLookup(record.serverId)
        if (capabilities?.supportsStreamCache == true) {
            val cacheKey = AudioCacheKeyFactory.createKey(record.serverId, record.songId, profile, qualityTier)
            val copied = streamCacheController.copyCompleteCachedTrackToFile(cacheKey, cacheStage)
            if (copied != null && copied > 0L) {
                completeDownload(record, cacheStage, targetFile, copied)
                consumePendingSong(key)
                return
            }
        }

        if (pauseForWifiIfDisallowed(key, record)) {
            return
        }

        val resolver = streamUrlResolver?.takeIf { it.supports(record.serverId) }
        if (resolver == null) {
            downloadStore.markStatus(
                record.serverId,
                record.songId,
                DownloadStatus.FAILED,
                localizedMessage(
                    R.string.playback_download_url_failed,
                    OfflineDownloadManager.URL_GENERATION_FAILED_MESSAGE,
                ),
            )
            return
        }
        val song = lookupPendingSong(key)
            ?: downloadStore.getSong(record.serverId, record.songId)
            ?: Song(id = record.songId, serverId = record.serverId, title = record.songId, displayArtist = "")

        val hints = StreamResolutionHints(
            forceRefresh = false,
            purpose = StreamPurpose.DOWNLOAD,
            transcodeProfile = profile.toStreamTranscodeHint(),
            estimateContentLength = !profile.isOriginalStream,
        )
        val initial = resolver.resolveStream(song = song, qualityTier = qualityTier, hints = hints)
        if (initial == null) {
            downloadStore.markStatus(
                record.serverId,
                record.songId,
                DownloadStatus.FAILED,
                localizedMessage(
                    R.string.playback_download_url_failed,
                    OfflineDownloadManager.URL_GENERATION_FAILED_MESSAGE,
                ),
            )
            return
        }
        rejectUnsupportedPluginDownload(initial)?.let { rejectionMessage ->
            downloadStore.markStatus(record.serverId, record.songId, DownloadStatus.FAILED, rejectionMessage)
            consumePendingSong(key)
            return
        }

        val total = try {
            downloadResolvedStream(record, initial, targetFile)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Exception) {
            coroutineContext.ensureActive()
            val statusCode = parseDownloadHttpStatusCode(error)
            if (statusCode != 403 && statusCode != 410) {
                throw error
            }
            resolver.invalidateCachedStream(record.serverId, record.songId)
            val refreshed = resolver.resolveStream(
                song = song,
                qualityTier = qualityTier,
                hints = hints.copy(forceRefresh = true),
            ) ?: throw error
            rejectUnsupportedPluginDownload(refreshed)?.let { rejectionMessage ->
                downloadStore.markStatus(record.serverId, record.songId, DownloadStatus.FAILED, rejectionMessage)
                consumePendingSong(key)
                return
            }
            downloadResolvedStream(record, refreshed, targetFile)
        }

        completeDownload(record, storageDirs.tempPartFileFor(targetFile), targetFile, total)
        consumePendingSong(key)
    }

    private suspend fun downloadResolvedStream(
        record: OfflineDownloadRecord,
        resolved: ResolvedStreamMedia,
        targetFile: File,
    ): Long {
        val candidates = resolved.allCandidates()
        var lastError: Exception? = null
        for ((index, candidate) in candidates.withIndex()) {
            val headers = candidate.headers.ifEmpty { resolved.headers }
            val startNs = System.nanoTime()
            try {
                val total = rangeDownloader.downloadToPart(
                    url = candidate.uri,
                    targetFile = targetFile,
                    expectedTotalBytes = record.totalBytes,
                    headers = PluginOutboundUrlGuard.attachInternalServerIdHeader(headers, record.serverId),
                    clientOverride = pluginOkHttpClient,
                    trafficPriority = SourceTrafficPriority.DOWNLOAD,
                    serverId = record.serverId,
                ) { done, size ->
                    downloadStore.updateProgress(record.serverId, record.songId, done, size, DownloadStatus.DOWNLOADING)
                }
                candidate.endpointId?.takeIf { it.isNotBlank() }?.let { endpointId ->
                    val latencyMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(0L)
                    coverArtUrlProvider?.reportEndpointSuccess(record.serverId, endpointId, latencyMs)
                }
                return total
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                coroutineContext.ensureActive()
                lastError = error
                candidate.endpointId?.takeIf { it.isNotBlank() }?.let { endpointId ->
                    coverArtUrlProvider?.reportEndpointFailure(record.serverId, endpointId, error)
                }
                if (index >= candidates.lastIndex || !canFailoverDownload(error)) throw error
            }
        }
        throw lastError ?: java.io.IOException("All download candidates failed for song=${record.songId}")
    }

    private fun canFailoverDownload(error: Throwable): Boolean {
        if (error is ProtocolException) return false
        val httpCode = parseDownloadHttpStatusCode(error)
        if (httpCode != null) return httpCode in 502..504
        return coverArtUrlProvider?.isFailoverEligible(error) ?: (error is java.io.IOException)
    }

    private fun rejectUnsupportedPluginDownload(resolved: ResolvedStreamMedia): String? = when {
        resolved.isPreview -> localizedMessage(
            R.string.playback_download_preview_rejected,
            OfflineDownloadManager.PREVIEW_STREAM_REJECTED_MESSAGE,
        )
        resolved.drm != null -> localizedMessage(
            R.string.playback_download_drm_unsupported,
            OfflineDownloadManager.DRM_STREAM_DOWNLOAD_UNSUPPORTED_MESSAGE,
        )
        resolved.effectiveStreamFormat != StreamMediaFormat.PROGRESSIVE -> localizedMessage(
            R.string.playback_download_adaptive_unsupported,
            OfflineDownloadManager.ADAPTIVE_STREAM_DOWNLOAD_UNSUPPORTED_MESSAGE,
        )
        !resolved.allowDownload -> localizedMessage(
            R.string.playback_download_unsupported,
            OfflineDownloadManager.DOWNLOAD_UNSUPPORTED_MESSAGE,
        )
        else -> null
    }
}
