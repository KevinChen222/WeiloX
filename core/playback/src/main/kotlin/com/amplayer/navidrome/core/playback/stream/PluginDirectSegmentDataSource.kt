package com.amplayer.navidrome.core.playback.stream

import android.net.Uri
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.playback.cache.InMemoryAdaptivePrefetchCache
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.NoOpPluginDiagnosticLogger
import com.amplayer.navidrome.core.source.PluginDiagnosticLogger
import com.amplayer.navidrome.core.source.PluginLogCategory
import com.amplayer.navidrome.core.source.PluginLogLevel
import com.amplayer.navidrome.core.source.PluginOutboundUrlGuard
import com.amplayer.navidrome.core.source.StreamMediaFormat
import java.io.IOException

/**
 * Thrown strictly by [PluginDirectSegmentDataSource] when an adaptive manifest or segment URL
 * expires with HTTP 403/410, signaling the playback coordinator to perform at most one forced
 * stream re-resolution and MediaSource rebuild for the current item without substituting a
 * master playlist into an individual segment request or conflating DRM license denials.
 */
@UnstableApi
internal class AdaptiveMediaUrlExpiredException(
    val streamFormat: StreamMediaFormat,
    val responseCode: Int,
    cause: HttpDataSource.InvalidResponseCodeException,
) : IOException("Adaptive ${streamFormat.wireKey} URL expired with HTTP $responseCode", cause)

/**
 * Wraps an `OkHttpDataSource` for HLS/DASH manifest + segment fetches so every request carries the
 * internal plugin [ServerId] header (enforcing [PluginOutboundUrlGuard] on every segment hop) and
 * forwards non-sensitive resolved headers while scoping sensitive credential headers to the
 * manifest's origin.
 */
@UnstableApi
internal class PluginDirectSegmentDataSource(
    private val delegate: DataSource,
    private val serverId: ServerId,
    private val manifestOrigin: String?,
    private val resolvedHeaders: Map<String, String>,
    private val streamFormat: StreamMediaFormat = StreamMediaFormat.HLS,
    private val songId: String? = null,
    private val qualityTier: AudioQualityTier? = null,
    private val prefetchCache: InMemoryAdaptivePrefetchCache? = null,
    private val diagnosticsLogger: (String) -> Unit = { message ->
        runCatching { Log.i(TAG, message) }
    },
    private val pluginDiagnosticLogger: PluginDiagnosticLogger = NoOpPluginDiagnosticLogger,
    private val onPrefetchHit: () -> Unit = {},
) : DataSource {

    private val transferListeners = ArrayList<TransferListener>(2)
    private var memoryHit: InMemoryAdaptivePrefetchCache.PrefetchReadResult? = null
    private var memoryReadOffset: Int = 0
    private var memoryBytesRemaining: Int = 0
    private var memoryUri: Uri? = null
    private var memoryOpenedSpec: DataSpec? = null

    /** True while the currently open request is being served directly from [prefetchCache]. */
    internal val isServingMemoryHit: Boolean
        get() = memoryHit != null

    override fun addTransferListener(transferListener: TransferListener) {
        transferListeners.add(transferListener)
        delegate.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        clearMemoryState()
        val cache = prefetchCache
        val activeSongId = songId
        if (cache != null && !activeSongId.isNullOrBlank()) {
            val hit = cache.read(
                serverId = serverId,
                songId = activeSongId,
                uri = dataSpec.uri.toString(),
                position = dataSpec.position,
                length = dataSpec.length,
                qualityTier = qualityTier,
            )
            if (hit != null) {
                memoryHit = hit
                memoryReadOffset = hit.offset
                memoryBytesRemaining = hit.length
                memoryUri = dataSpec.uri
                memoryOpenedSpec = dataSpec
                transferListeners.forEach { listener ->
                    listener.onTransferInitializing(this, dataSpec, /* isNetwork = */ false)
                    listener.onTransferStart(this, dataSpec, /* isNetwork = */ false)
                }
                diagnosticsLogger("prefetch_hit bytes=${hit.length}")
                onPrefetchHit()
                return hit.length.toLong()
            }
        }

        val targetOrigin = parseUriOrigin(dataSpec.uri)
        val sameOrigin = manifestOrigin == null || targetOrigin == manifestOrigin
        val merged = LinkedHashMap<String, String>(dataSpec.httpRequestHeaders.size + resolvedHeaders.size + 1)
        dataSpec.httpRequestHeaders.forEach { (k, v) ->
            if (k.isNotBlank()) merged[k] = v
        }
        resolvedHeaders.forEach { (k, v) ->
            if (k.isBlank()) return@forEach
            val isSensitive = k.equals("Cookie", ignoreCase = true) ||
                k.equals("Authorization", ignoreCase = true) ||
                k.equals("Proxy-Authorization", ignoreCase = true)
            if (!isSensitive || sameOrigin) {
                merged[k] = v
            }
        }
        val guardedHeaders = PluginOutboundUrlGuard.attachInternalServerIdHeader(merged, serverId)
        val guardedSpec = dataSpec.buildUpon()
            .setHttpRequestHeaders(guardedHeaders)
            .setKey(null)
            .build()
        return try {
            delegate.open(guardedSpec)
        } catch (e: HttpDataSource.InvalidResponseCodeException) {
            if (e.responseCode == 403 || e.responseCode == 410) {
                pluginDiagnosticLogger.log(
                    level = PluginLogLevel.WARN,
                    category = PluginLogCategory.PLAYBACK,
                    pluginId = serverId.pluginIdOrNull,
                    event = "adaptive_url_expired",
                    message = "Adaptive ${streamFormat.wireKey} fetch returned HTTP ${e.responseCode} for song=${songId.orEmpty()}",
                )
                throw AdaptiveMediaUrlExpiredException(
                    streamFormat = streamFormat,
                    responseCode = e.responseCode,
                    cause = e,
                )
            }
            throw e
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val activeHit = memoryHit
        if (activeHit != null) {
            if (length == 0) return 0
            if (memoryBytesRemaining <= 0) return C.RESULT_END_OF_INPUT
            val bytesToCopy = minOf(length, memoryBytesRemaining)
            System.arraycopy(activeHit.bytes, memoryReadOffset, buffer, offset, bytesToCopy)
            memoryReadOffset += bytesToCopy
            memoryBytesRemaining -= bytesToCopy
            val spec = memoryOpenedSpec
            if (spec != null && bytesToCopy > 0) {
                transferListeners.forEach { listener ->
                    listener.onBytesTransferred(this, spec, /* isNetwork = */ false, bytesToCopy)
                }
            }
            return bytesToCopy
        }
        return delegate.read(buffer, offset, length)
    }

    override fun getUri(): Uri? = memoryUri ?: delegate.uri

    override fun getResponseHeaders(): Map<String, List<String>> =
        if (memoryHit != null) emptyMap() else delegate.responseHeaders

    override fun close() {
        if (memoryHit != null) {
            val spec = memoryOpenedSpec
            clearMemoryState()
            if (spec != null) {
                transferListeners.forEach { listener ->
                    listener.onTransferEnd(this, spec, /* isNetwork = */ false)
                }
            }
            return
        }
        delegate.close()
    }

    private fun clearMemoryState() {
        memoryHit = null
        memoryReadOffset = 0
        memoryBytesRemaining = 0
        memoryUri = null
        memoryOpenedSpec = null
    }

    private fun parseUriOrigin(uri: Uri): String? {
        val scheme = uri.scheme?.lowercase() ?: return null
        val host = uri.host?.lowercase() ?: return null
        val port = if (uri.port > 0) uri.port else if (scheme == "https") 443 else 80
        return "$scheme://$host:$port"
    }

    private companion object {
        private const val TAG: String = "PluginAdaptiveSource"
    }
}
