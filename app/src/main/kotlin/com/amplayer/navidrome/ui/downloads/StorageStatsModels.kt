package com.amplayer.navidrome.ui.downloads

import androidx.compose.runtime.Immutable
import com.amplayer.navidrome.core.database.OfflineDownloadRecord
import com.amplayer.navidrome.core.database.OtherCacheRepository
import com.amplayer.navidrome.core.model.OtherCacheUsageBreakdown
import com.amplayer.navidrome.core.playback.PlaybackController
import kotlinx.coroutines.delay

@Immutable
data class StorageStatsSnapshot(
    val streamCacheBytes: Long = 0L,
    val encryptedSegmentCacheBytes: Long = 0L,
    val offlineDownloadsBytes: Long = 0L,
    val otherCacheBreakdown: OtherCacheUsageBreakdown = OtherCacheUsageBreakdown(),
    val isClearingStreamCache: Boolean = false,
    val isClearingEncryptedSegmentCache: Boolean = false,
    val isClearingOtherCache: Boolean = false,
    val lastStreamCacheFreedBytes: Long? = null,
    val lastEncryptedSegmentCacheFreedBytes: Long? = null,
    val lastOtherCacheFreedBytes: Long? = null,
    val statsGeneration: Long = 0L,
) {
    val otherCacheBytes: Long
        get() = otherCacheBreakdown.totalOtherCacheBytes

    val imageCacheBytes: Long
        get() = otherCacheBytes
}

@Immutable
data class DownloadItemUi(
    val record: OfflineDownloadRecord,
    val title: String,
    val artistName: String? = null,
    val albumTitle: String? = null,
)

internal data class MeasuredStorageStats(
    val streamCacheBytes: Long,
    val encryptedSegmentCacheBytes: Long,
    val offlineDownloadsBytes: Long,
    val otherCacheBreakdown: OtherCacheUsageBreakdown,
) {
    fun applyTo(
        current: StorageStatsSnapshot,
        isClearingStreamCache: Boolean = current.isClearingStreamCache,
        isClearingEncryptedSegmentCache: Boolean = current.isClearingEncryptedSegmentCache,
        isClearingOtherCache: Boolean = current.isClearingOtherCache,
        lastStreamCacheFreedBytes: Long? = current.lastStreamCacheFreedBytes,
        lastEncryptedSegmentCacheFreedBytes: Long? = current.lastEncryptedSegmentCacheFreedBytes,
        lastOtherCacheFreedBytes: Long? = current.lastOtherCacheFreedBytes,
    ): StorageStatsSnapshot = current.copy(
        streamCacheBytes = streamCacheBytes,
        encryptedSegmentCacheBytes = encryptedSegmentCacheBytes,
        offlineDownloadsBytes = offlineDownloadsBytes,
        otherCacheBreakdown = otherCacheBreakdown,
        isClearingStreamCache = isClearingStreamCache,
        isClearingEncryptedSegmentCache = isClearingEncryptedSegmentCache,
        isClearingOtherCache = isClearingOtherCache,
        lastStreamCacheFreedBytes = lastStreamCacheFreedBytes,
        lastEncryptedSegmentCacheFreedBytes = lastEncryptedSegmentCacheFreedBytes,
        lastOtherCacheFreedBytes = lastOtherCacheFreedBytes,
        statsGeneration = current.statsGeneration + 1L,
    )
}

internal suspend fun measureAllStorageStats(
    playbackController: PlaybackController,
    otherCacheRepository: OtherCacheRepository,
    remoteCoverCacheBytesProvider: () -> Long,
    localPreviewCacheBytesProvider: () -> Long,
): MeasuredStorageStats = MeasuredStorageStats(
    streamCacheBytes = playbackController.getStreamCacheUsedBytes().coerceAtLeast(0L),
    encryptedSegmentCacheBytes = playbackController.getEncryptedSegmentCacheUsedBytes().coerceAtLeast(0L),
    offlineDownloadsBytes = playbackController.getOfflineDownloadsUsedBytes().coerceAtLeast(0L),
    otherCacheBreakdown = measureOtherCacheBreakdownSnapshot(
        otherCacheRepository = otherCacheRepository,
        remoteCoverCacheBytesProvider = remoteCoverCacheBytesProvider,
        localPreviewCacheBytesProvider = localPreviewCacheBytesProvider,
    ),
)

internal suspend fun measureOtherCacheBreakdownSnapshot(
    otherCacheRepository: OtherCacheRepository,
    remoteCoverCacheBytesProvider: () -> Long,
    localPreviewCacheBytesProvider: () -> Long,
): OtherCacheUsageBreakdown {
    val remoteArtwork = remoteCoverCacheBytesProvider().coerceAtLeast(0L)
    val localPreview = localPreviewCacheBytesProvider().coerceAtLeast(0L)
    val dbBytes = otherCacheRepository.estimateDatabaseOtherCacheBytes(serverId = null)
    return OtherCacheUsageBreakdown(
        remoteArtworkBytes = remoteArtwork,
        metadataBytes = dbBytes.metadataBytes.coerceAtLeast(0L),
        lyricsBytes = dbBytes.lyricsBytes.coerceAtLeast(0L),
        probeBytes = dbBytes.probeBytes.coerceAtLeast(0L),
        localPreviewBytes = localPreview,
    )
}

internal suspend fun awaitPlaybackCacheEviction(
    beforeBytes: Long,
    settleDelaysMs: List<Long>,
    readUsedBytes: () -> Long,
) {
    if (beforeBytes <= 0L) return
    var lastSeen = readUsedBytes().coerceAtLeast(0L)
    if (lastSeen == 0L) return
    var decreased = lastSeen < beforeBytes
    for (delayMs in settleDelaysMs) {
        delay(delayMs)
        val current = readUsedBytes().coerceAtLeast(0L)
        if (current == 0L) return
        if (decreased && current >= lastSeen) return
        if (current < lastSeen) decreased = true
        lastSeen = current
    }
}
