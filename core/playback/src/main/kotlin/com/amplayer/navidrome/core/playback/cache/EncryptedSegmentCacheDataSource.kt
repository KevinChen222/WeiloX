package com.amplayer.navidrome.core.playback.cache

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSink
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.CacheDataSink
import androidx.media3.datasource.cache.CacheDataSource
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Three-tier Media3 [DataSource] for DRM HLS streams sitting strictly BEFORE Media3's demuxer and
 * `MediaDrm` decryption:
 *
 * 1. Manifest/playlist, key/license/cert, non-GET, or disabled-quota requests bypass disk caching
 *    completely and go directly to [directDataSource] (`InMemoryAdaptivePrefetchCache` -> OkHttp
 *    with `PluginOutboundUrlGuard` & HTTP 403/410 re-resolution).
 * 2. Encrypted `#EXT-X-MAP` and media segments route through the isolated
 *    [EncryptedSegmentCacheController] `SimpleCache` using [EncryptedHlsSegmentCacheKeyFactory]:
 *    - Already cached on disk -> served directly from `encrypted_segment_cache` (0 network).
 *    - Not on disk, hit in P1 RAM `InMemoryAdaptivePrefetchCache` -> served from RAM (0 network)
 *      and teed verbatim as raw ciphertext to `encrypted_segment_cache`.
 *    - Neither -> fetched via [directDataSource], verified not to be a manifest `Content-Type` or
 *      `#EXTM3U` payload, and written verbatim as raw CDN ciphertext to `encrypted_segment_cache`.
 */
@UnstableApi
internal class EncryptedSegmentCacheDataSource(
    private val controller: EncryptedSegmentCacheController,
    private val keyFactory: EncryptedHlsSegmentCacheKeyFactory,
    private val directDataSource: DataSource,
    private val isDirectMemoryHit: () -> Boolean = { false },
    private val cacheOnlyDataSourceFactory: DataSource.Factory? = null,
) : DataSource {

    private val transferListeners = ArrayList<TransferListener>(2)
    private val suppressWriteForCurrentOpen = AtomicBoolean(false)
    private val currentOpenCalledUpstream = AtomicBoolean(false)
    private val currentOpenBypassedContentType = AtomicBoolean(false)
    private val pendingMissRecord = AtomicBoolean(false)
    private var currentCacheKey: String? = null
    private var activeSource: DataSource? = null

    private val guardedUpstream = object : DataSource {
        override fun addTransferListener(transferListener: TransferListener) {
            directDataSource.addTransferListener(transferListener)
        }

        override fun open(dataSpec: DataSpec): Long {
            currentOpenCalledUpstream.set(true)
            suppressWriteForCurrentOpen.set(false)
            currentOpenBypassedContentType.set(false)
            pendingMissRecord.set(false)
            val length = directDataSource.open(dataSpec)
            val wasRamHit = isDirectMemoryHit()
            val contentType = extractHeaderIgnoreCase(directDataSource.responseHeaders, "Content-Type")
            if (EncryptedHlsSegmentCacheKeyFactory.isManifestContentType(contentType)) {
                suppressWriteForCurrentOpen.set(true)
                currentOpenBypassedContentType.set(true)
                controller.recordBypass()
            } else if (wasRamHit) {
                controller.recordPrewarmHit()
            } else {
                pendingMissRecord.set(true)
            }
            return length
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
            directDataSource.read(buffer, offset, length)

        override fun getUri(): Uri? = directDataSource.uri

        override fun getResponseHeaders(): Map<String, List<String>> = directDataSource.responseHeaders

        override fun close() = directDataSource.close()
    }

    private val guardedSinkFactory = DataSink.Factory {
        ManifestGuardedCacheDataSink(
            delegate = CacheDataSink(controller.cache, CacheDataSink.DEFAULT_FRAGMENT_SIZE),
            suppressWrite = suppressWriteForCurrentOpen,
            onCiphertextConfirmed = {
                if (pendingMissRecord.compareAndSet(true, false)) {
                    controller.recordMiss()
                }
            },
            onManifestSniffed = { key ->
                pendingMissRecord.set(false)
                if (!currentOpenBypassedContentType.getAndSet(true)) {
                    controller.recordBypass()
                }
                if (!key.isNullOrBlank()) {
                    controller.removeKeyBestEffort(key)
                }
            },
        )
    }

    private val readWriteCacheDataSource: DataSource by lazy {
        CacheDataSource.Factory()
            .setCache(controller.cache)
            .setCacheKeyFactory(keyFactory)
            .setUpstreamDataSourceFactory { guardedUpstream }
            .setCacheWriteDataSinkFactory(guardedSinkFactory)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
            .createDataSource()
            .also { ds -> transferListeners.forEach(ds::addTransferListener) }
    }

    override fun addTransferListener(transferListener: TransferListener) {
        transferListeners.add(transferListener)
        directDataSource.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        close()
        val cacheKey = if (controller.isCacheEnabled) {
            keyFactory.buildSegmentCacheKeyOrNull(dataSpec)
        } else {
            null
        }
        if (cacheKey == null) {
            controller.recordBypass()
            activeSource = directDataSource
            return try {
                val len = directDataSource.open(dataSpec)
                if (isDirectMemoryHit()) {
                    controller.recordPrewarmHit()
                }
                len
            } catch (error: Throwable) {
                activeSource = null
                throw error
            }
        }

        currentCacheKey = cacheKey
        val specWithKey = dataSpec.buildUpon().setKey(cacheKey).build()
        val alreadyCachedOnDisk = controller.isSegmentCached(
            cacheKey = cacheKey,
            position = dataSpec.position,
            length = dataSpec.length,
        )
        if (alreadyCachedOnDisk && cacheOnlyDataSourceFactory != null) {
            val cacheOnly = cacheOnlyDataSourceFactory.createDataSource()
            transferListeners.forEach(cacheOnly::addTransferListener)
            val opened = runCatching { cacheOnly.open(specWithKey) }
            if (opened.isSuccess) {
                controller.recordHit()
                activeSource = cacheOnly
                return opened.getOrThrow()
            }
            runCatching { cacheOnly.close() }
        }

        val source = readWriteCacheDataSource
        currentOpenCalledUpstream.set(false)
        suppressWriteForCurrentOpen.set(false)
        currentOpenBypassedContentType.set(false)
        activeSource = source
        return try {
            val len = source.open(specWithKey)
            if (!currentOpenCalledUpstream.get()) {
                controller.recordHit()
            }
            len
        } catch (error: Throwable) {
            activeSource = null
            currentCacheKey = null
            throw error
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        activeSource?.read(buffer, offset, length) ?: C.RESULT_END_OF_INPUT

    override fun getUri(): Uri? = activeSource?.uri

    override fun getResponseHeaders(): Map<String, List<String>> =
        activeSource?.responseHeaders.orEmpty()

    override fun close() {
        val current = activeSource ?: return
        activeSource = null
        val key = currentCacheKey
        currentCacheKey = null
        try {
            current.close()
        } finally {
            val wasBypassed = currentOpenBypassedContentType.getAndSet(false)
            if (wasBypassed && !key.isNullOrBlank()) {
                controller.removeKeyBestEffort(key)
            } else if (!wasBypassed && pendingMissRecord.compareAndSet(true, false)) {
                controller.recordMiss()
            }
            suppressWriteForCurrentOpen.set(false)
            currentOpenCalledUpstream.set(false)
            pendingMissRecord.set(false)
        }
    }

    /**
     * Defense-in-depth [DataSink] wrapper that refuses to persist any payload whose HTTP
     * `Content-Type` was a manifest or whose opening bytes sniff as `#EXTM3U` / XML MPD, and
     * otherwise forwards raw CDN ciphertext bytes untouched to Media3's [CacheDataSink].
     */
    private class ManifestGuardedCacheDataSink(
        private val delegate: DataSink,
        private val suppressWrite: AtomicBoolean,
        private val onCiphertextConfirmed: () -> Unit,
        private val onManifestSniffed: (String?) -> Unit,
    ) : DataSink {
        private var opened: Boolean = false
        private var aborted: Boolean = false
        private var checkedOpeningBytes: Boolean = false
        private var activeKey: String? = null

        override fun open(dataSpec: DataSpec) {
            opened = false
            aborted = false
            checkedOpeningBytes = false
            activeKey = dataSpec.key
            if (suppressWrite.get()) {
                aborted = true
                return
            }
            delegate.open(dataSpec)
            opened = true
        }

        override fun write(buffer: ByteArray, offset: Int, length: Int) {
            if (aborted || length <= 0) return
            if (suppressWrite.get()) {
                abortAndClean()
                return
            }
            if (!checkedOpeningBytes) {
                checkedOpeningBytes = true
                if (EncryptedHlsSegmentCacheKeyFactory.looksLikeHlsPlaylistContent(buffer, offset, length)) {
                    abortAndClean()
                    onManifestSniffed(activeKey)
                    return
                }
                onCiphertextConfirmed()
            }
            if (opened) {
                delegate.write(buffer, offset, length)
            }
        }

        override fun close() {
            val wasOpened = opened
            opened = false
            val wasAborted = aborted
            aborted = false
            val key = activeKey
            activeKey = null
            if (wasOpened) {
                runCatching { delegate.close() }
            }
            if (wasAborted && !key.isNullOrBlank()) {
                onManifestSniffed(key)
            }
        }

        private fun abortAndClean() {
            aborted = true
            if (opened) {
                opened = false
                runCatching { delegate.close() }
            }
        }
    }

    private companion object {
        fun extractHeaderIgnoreCase(headers: Map<String, List<String>>, name: String): String? {
            for ((k, values) in headers) {
                if (k.equals(name, ignoreCase = true)) {
                    return values.firstOrNull { it.isNotBlank() }
                }
            }
            return null
        }
    }
}
