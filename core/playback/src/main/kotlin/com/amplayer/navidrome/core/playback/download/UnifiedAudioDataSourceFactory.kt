package com.amplayer.navidrome.core.playback.download

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.FileDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheKeyFactory
import androidx.media3.datasource.cache.ContentMetadata
import com.amplayer.navidrome.core.mediacontainer.SacdIsoPlaybackPath
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.playback.cache.AudioCacheKeyFactory
import com.amplayer.navidrome.core.playback.cache.PlaybackStreamRequest
import com.amplayer.navidrome.core.playback.cache.PlaybackStreamUri
import com.amplayer.navidrome.core.playback.cache.ResolvedPluginStreamTelemetry
import com.amplayer.navidrome.core.playback.media.dsd.SacdIsoDataSource
import java.io.File
import java.io.IOException
import java.net.URI

/**
 * Thrown immediately (with zero network probing) when `PlaybackSettings.offlineMode == true`
 * and the requested track is neither permanently downloaded nor present in `SimpleCache`.
 */
class OfflineModeUnavailableException(
    val songId: String? = null,
    message: String = DEFAULT_MESSAGE,
) : IOException(message) {
    companion object {
        const val DEFAULT_MESSAGE: String = "Offline mode is active and this track is not downloaded or cached"
    }
}

/**
 * Deterministic routing tier resolved by [UnifiedAudioDataSourceFactory].
 */
enum class AudioRouteTarget {
    LOCAL_CONTENT_URI,
    LOCAL_OFFLINE_FILE,
    STREAM_CACHE_ONLY_OFFLINE,
    STREAM_CACHE_WITH_NETWORK,
    OFFLINE_OFFSET_UNAVAILABLE,
    DIRECT_NETWORK,
}

/**
 * Resolved route plan for a logical stream URI (pure-Kotlin, JVM unit-testable).
 */
data class AudioRoutePlan(
    val target: AudioRouteTarget,
    val localFile: File? = null,
    val songId: String? = null,
    val localUri: String? = null,
    val isSourceOriginal: Boolean? = null,
    val pluginStreamTelemetry: ResolvedPluginStreamTelemetry? = null,
)

/**
 * Strict 3-tier audio routing [DataSource.Factory]:
 *
 * 1. **Local content URI (`ContentDataSource`) / local permanent offline file (`FileDataSource`)** —
 *    instant local playback (`< 100ms`), checked first regardless of online/offline mode.
 * 2. **Stream-while-listening `SimpleCache` (`CacheDataSource`)** — when `offlineMode == true`,
 *    reads strictly from cache with zero network probes (throws [OfflineModeUnavailableException]
 *    immediately on cache miss so UI never hangs spinning).
 * 3. **Remote network (`@StreamingOkHttpClient`)** — used only when `offlineMode == false` on
 *    cache miss (or directly when `timeOffset > 0` / stream cache quota == 0 MB).
 */
@UnstableApi
class UnifiedAudioDataSourceFactory internal constructor(
    private val simpleCache: Cache,
    private val remoteUpstreamFactory: DataSource.Factory,
    private val cacheKeyFactory: CacheKeyFactory = AudioCacheKeyFactory(),
    private val offlineFileLookup: (ServerId, String) -> File?,
    private val isOfflineMode: () -> Boolean,
    private val isStreamCacheEnabled: () -> Boolean = { true },
    private val contentDataSourceFactory: DataSource.Factory? = null,
    private val offlineFileIsOriginal: (ServerId, String, File) -> Boolean? = { _, _, _ -> null },
    private val shouldBypassStreamCache: (PlaybackStreamRequest) -> Boolean = { false },
    private val pluginStreamCacheCheck: ((PlaybackStreamRequest) -> Boolean)? = null,
    private val pluginStreamTelemetryLookup: ((PlaybackStreamRequest) -> ResolvedPluginStreamTelemetry?)? = null,
    private val offlineUnavailableMessageProvider: () -> String = { OfflineModeUnavailableException.DEFAULT_MESSAGE },
    onlineCacheFactoryOverride: DataSource.Factory? = null,
    offlineOnlyCacheFactoryOverride: DataSource.Factory? = null,
) : DataSource.Factory {

    constructor(
        simpleCache: Cache,
        remoteUpstreamFactory: DataSource.Factory,
        cacheKeyFactory: CacheKeyFactory = AudioCacheKeyFactory(),
        offlineFileLookup: (ServerId, String) -> File?,
        isOfflineMode: () -> Boolean,
        isStreamCacheEnabled: () -> Boolean = { true },
        contentDataSourceFactory: DataSource.Factory? = null,
        offlineFileIsOriginal: (ServerId, String, File) -> Boolean? = { _, _, _ -> null },
        shouldBypassStreamCache: (PlaybackStreamRequest) -> Boolean = { false },
        pluginStreamCacheCheck: ((PlaybackStreamRequest) -> Boolean)? = null,
        pluginStreamTelemetryLookup: ((PlaybackStreamRequest) -> ResolvedPluginStreamTelemetry?)? = null,
        offlineUnavailableMessageProvider: () -> String = { OfflineModeUnavailableException.DEFAULT_MESSAGE },
    ) : this(
        simpleCache = simpleCache,
        remoteUpstreamFactory = remoteUpstreamFactory,
        cacheKeyFactory = cacheKeyFactory,
        offlineFileLookup = offlineFileLookup,
        isOfflineMode = isOfflineMode,
        isStreamCacheEnabled = isStreamCacheEnabled,
        contentDataSourceFactory = contentDataSourceFactory,
        offlineFileIsOriginal = offlineFileIsOriginal,
        shouldBypassStreamCache = shouldBypassStreamCache,
        pluginStreamCacheCheck = pluginStreamCacheCheck,
        pluginStreamTelemetryLookup = pluginStreamTelemetryLookup,
        offlineUnavailableMessageProvider = offlineUnavailableMessageProvider,
        onlineCacheFactoryOverride = null,
        offlineOnlyCacheFactoryOverride = null,
    )

    private val offlineBlockedFactory = DataSource.Factory {
        OfflineBlockedDataSource(offlineUnavailableMessageProvider)
    }

    private val onlineCacheDataSourceFactory: DataSource.Factory = onlineCacheFactoryOverride
        ?: CacheDataSource.Factory()
            .setCache(simpleCache)
            .setUpstreamDataSourceFactory(remoteUpstreamFactory)
            .setCacheKeyFactory(cacheKeyFactory)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)

    private val offlineOnlyCacheDataSourceFactory: DataSource.Factory = offlineOnlyCacheFactoryOverride
        ?: CacheDataSource.Factory()
            .setCache(simpleCache)
            .setUpstreamDataSourceFactory(offlineBlockedFactory)
            .setCacheWriteDataSinkFactory(null)
            .setCacheKeyFactory(cacheKeyFactory)

    override fun createDataSource(): DataSource = createDataSource(onOpened = null)

    internal fun createDataSource(onOpened: ((AudioRoutePlan) -> Unit)?): DataSource = UnifiedRoutingDataSource(
        contentDataSourceFactory = contentDataSourceFactory,
        fileDataSourceFactory = FileDataSource.Factory(),
        onlineCacheFactory = onlineCacheDataSourceFactory,
        offlineOnlyCacheFactory = offlineOnlyCacheDataSourceFactory,
        directNetworkFactory = remoteUpstreamFactory,
        planResolver = { rawUri, position, explicitKey ->
            resolveEffectivePlan(rawUri = rawUri, position = position, explicitKey = explicitKey)
        },
        pluginStreamTelemetryLookup = pluginStreamTelemetryLookup,
        offlineUnavailableMessageProvider = offlineUnavailableMessageProvider,
        onOpened = onOpened,
    )

    /**
     * Resolves the exact routing plan for [rawUri] without performing any network I/O.
     */
    fun resolvePlan(rawUri: String): AudioRoutePlan {
        SacdIsoPlaybackPath.decode(rawUri)?.let { sacd ->
            val target = if (sacd.sourceUri.startsWith("content://", ignoreCase = true)) {
                AudioRouteTarget.LOCAL_CONTENT_URI
            } else {
                AudioRouteTarget.LOCAL_OFFLINE_FILE
            }
            val file = if (target == AudioRouteTarget.LOCAL_OFFLINE_FILE) {
                runCatching { File(URI(sacd.sourceUri)) }.getOrNull()
                    ?: File(sacd.sourceUri.removePrefix("file://").removePrefix("file:"))
            } else {
                null
            }
            return AudioRoutePlan(
                target = target,
                localFile = file,
                localUri = rawUri,
                isSourceOriginal = true,
            )
        }
        if (rawUri.startsWith("content://", ignoreCase = true)) {
            return AudioRoutePlan(
                target = AudioRouteTarget.LOCAL_CONTENT_URI,
                localUri = rawUri,
                isSourceOriginal = true,
            )
        }
        if (rawUri.startsWith("file:", ignoreCase = true)) {
            val file = runCatching { File(URI(rawUri)) }.getOrNull()
                ?: File(rawUri.removePrefix("file://").removePrefix("file:"))
            return AudioRoutePlan(
                target = AudioRouteTarget.LOCAL_OFFLINE_FILE,
                localFile = file,
                localUri = rawUri,
                isSourceOriginal = true,
            )
        }
        val request = PlaybackStreamUri.decode(rawUri)
        val localFile = request?.takeUnless { it.isOffsetStream }
            ?.let { offlineFileLookup(it.serverId, it.songId) }
            ?.takeIf { it.exists() && it.isFile && it.length() > 0L }
        val streamCacheAllowed = isStreamCacheEnabled() && (request == null || !shouldBypassStreamCache(request))
        val target = resolveRouteTarget(
            hasLocalOfflineFile = localFile != null,
            isOfflineMode = isOfflineMode(),
            isOffsetStream = request?.isOffsetStream == true,
            isStreamCacheEnabled = streamCacheAllowed,
        )
        return AudioRoutePlan(
            target = target,
            localFile = localFile,
            songId = request?.songId,
            isSourceOriginal = request?.let {
                when {
                    localFile != null -> offlineFileIsOriginal(it.serverId, it.songId, localFile)
                    it.serverId.isPluginId -> true
                    else -> it.transcodeProfile.isOriginalStream
                }
            },
        )
    }

    /**
     * Loader-thread route resolution: for plugin streams whose source allows caching, checks
     * `SimpleCache` first and on cache miss consults [pluginStreamCacheCheck] so `NO_STORE` or
     * preview streams bypass `SimpleCache` completely without writing a single byte.
     */
    internal fun resolveEffectivePlan(
        rawUri: String,
        position: Long = 0L,
        explicitKey: String? = null,
    ): AudioRoutePlan {
        val initialPlan = resolvePlan(rawUri)
        if (initialPlan.target != AudioRouteTarget.STREAM_CACHE_WITH_NETWORK) {
            return initialPlan
        }
        val checker = pluginStreamCacheCheck ?: return initialPlan
        val request = PlaybackStreamUri.decode(rawUri) ?: return initialPlan
        if (!request.serverId.isPluginId) return initialPlan

        val cacheKey = explicitKey?.takeIf { it.isNotBlank() }
            ?: AudioCacheKeyFactory.buildCacheKeyFromUri(rawUri)
        val alreadyCached = runCatching {
            simpleCache.getCachedLength(cacheKey, position.coerceAtLeast(0L), 1L) > 0L
        }.getOrDefault(false)
        if (alreadyCached) return initialPlan

        return if (checker(request)) {
            initialPlan
        } else {
            initialPlan.copy(target = AudioRouteTarget.DIRECT_NETWORK)
        }
    }

    /**
     * Returns `true` strictly when [simpleCache] contains the entire byte span `[0, contentLength)`
     * with a positive known `ContentMetadata` length. Partial preloads (e.g., 15-second prefixes
     * written by `NextTrackStreamPreloader`) or entries with unknown length return `false`.
     */
    internal fun isCompletelyCached(
        rawUri: String,
        explicitKey: String? = null,
    ): Boolean {
        val cacheKey = explicitKey?.takeIf { it.isNotBlank() }
            ?: AudioCacheKeyFactory.buildCacheKeyFromUri(rawUri)
        return isCompletelyCachedByKey(simpleCache, cacheKey)
    }

    companion object {
        /**
         * Pure check verifying that [cache] holds all `contentLength` bytes of [cacheKey] starting
         * from offset 0. Never returns `true` for partial prefixes or unknown content lengths.
         */
        internal fun isCompletelyCachedByKey(cache: Cache, cacheKey: String): Boolean = runCatching {
            val contentLength = ContentMetadata.getContentLength(cache.getContentMetadata(cacheKey))
            if (contentLength <= 0L || contentLength == C.LENGTH_UNSET.toLong()) {
                return@runCatching false
            }
            cache.getCachedLength(cacheKey, 0L, contentLength) >= contentLength
        }.getOrDefault(false)

        /**
         * Pure-Kotlin routing decision helper for deterministic unit tests and diagnostics.
         */
        fun resolveRouteTarget(
            hasLocalOfflineFile: Boolean,
            isOfflineMode: Boolean,
            isOffsetStream: Boolean,
            isStreamCacheEnabled: Boolean,
        ): AudioRouteTarget = when {
            // Offset streams have a different byte and time origin from complete files.
            isOffsetStream -> if (isOfflineMode) AudioRouteTarget.OFFLINE_OFFSET_UNAVAILABLE else AudioRouteTarget.DIRECT_NETWORK
            hasLocalOfflineFile -> AudioRouteTarget.LOCAL_OFFLINE_FILE
            isOfflineMode -> AudioRouteTarget.STREAM_CACHE_ONLY_OFFLINE
            !isStreamCacheEnabled -> AudioRouteTarget.DIRECT_NETWORK
            else -> AudioRouteTarget.STREAM_CACHE_WITH_NETWORK
        }
    }
}

@UnstableApi
private class UnifiedRoutingDataSource(
    private val contentDataSourceFactory: DataSource.Factory?,
    private val fileDataSourceFactory: DataSource.Factory,
    private val onlineCacheFactory: DataSource.Factory,
    private val offlineOnlyCacheFactory: DataSource.Factory,
    private val directNetworkFactory: DataSource.Factory,
    private val planResolver: (rawUri: String, position: Long, explicitKey: String?) -> AudioRoutePlan,
    private val pluginStreamTelemetryLookup: ((PlaybackStreamRequest) -> ResolvedPluginStreamTelemetry?)?,
    private val offlineUnavailableMessageProvider: () -> String,
    private val onOpened: ((AudioRoutePlan) -> Unit)?,
) : DataSource {

    private val transferListeners = mutableListOf<TransferListener>()
    private var activeDelegate: DataSource? = null

    override fun addTransferListener(transferListener: TransferListener) {
        transferListeners.add(transferListener)
        activeDelegate?.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val rawUri = dataSpec.uri.toString()
        val plan = planResolver(rawUri, dataSpec.position, dataSpec.key)

        val (delegate, effectiveSpec) = if (SacdIsoPlaybackPath.isSacdUri(rawUri)) {
            val sacdSpec = dataSpec.buildUpon()
                .setKey(null)
                .build()
            SacdIsoDataSource(
                fileDataSourceFactory = fileDataSourceFactory,
                contentDataSourceFactory = contentDataSourceFactory,
            ) to sacdSpec
        } else when (plan.target) {
            AudioRouteTarget.LOCAL_CONTENT_URI -> {
                val factory = contentDataSourceFactory
                    ?: throw IOException("ContentDataSource factory is not configured")
                val contentSpec = dataSpec.buildUpon()
                    .setKey(null)
                    .build()
                factory.createDataSource() to contentSpec
            }

            AudioRouteTarget.LOCAL_OFFLINE_FILE -> {
                val fileUri = Uri.fromFile(requireNotNull(plan.localFile))
                val fileSpec = dataSpec.buildUpon()
                    .setUri(fileUri)
                    .setKey(null)
                    .build()
                fileDataSourceFactory.createDataSource() to fileSpec
            }

            AudioRouteTarget.STREAM_CACHE_ONLY_OFFLINE -> {
                offlineOnlyCacheFactory.createDataSource() to dataSpec
            }

            AudioRouteTarget.STREAM_CACHE_WITH_NETWORK -> {
                onlineCacheFactory.createDataSource() to dataSpec
            }

            AudioRouteTarget.OFFLINE_OFFSET_UNAVAILABLE -> throw OfflineModeUnavailableException(
                songId = plan.songId,
                message = offlineUnavailableMessageProvider(),
            )

            AudioRouteTarget.DIRECT_NETWORK -> {
                directNetworkFactory.createDataSource() to dataSpec
            }
        }

        transferListeners.forEach { delegate.addTransferListener(it) }
        activeDelegate = delegate
        return delegate.open(effectiveSpec).also {
            val resolvedPlan = if (pluginStreamTelemetryLookup != null && plan.target != AudioRouteTarget.LOCAL_OFFLINE_FILE) {
                val request = PlaybackStreamUri.decode(dataSpec.uri.toString())
                val telemetry = request?.takeIf { it.serverId.isPluginId }?.let(pluginStreamTelemetryLookup)
                if (telemetry != null) plan.copy(pluginStreamTelemetry = telemetry) else plan
            } else {
                plan
            }
            onOpened?.invoke(resolvedPlan)
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        activeDelegate?.read(buffer, offset, length) ?: C.RESULT_END_OF_INPUT

    override fun getUri(): Uri? = activeDelegate?.uri

    override fun getResponseHeaders(): Map<String, List<String>> =
        activeDelegate?.responseHeaders ?: emptyMap()

    override fun close() {
        try {
            activeDelegate?.close()
        } finally {
            activeDelegate = null
        }
    }
}

@UnstableApi
private class OfflineBlockedDataSource(
    private val offlineUnavailableMessageProvider: () -> String,
) : BaseDataSource(/* isNetwork = */ false) {
    override fun open(dataSpec: DataSpec): Long {
        val songId = PlaybackStreamUri.decode(dataSpec.uri.toString())?.songId
        throw OfflineModeUnavailableException(
            songId = songId,
            message = offlineUnavailableMessageProvider(),
        )
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int = C.RESULT_END_OF_INPUT

    override fun getUri(): Uri? = null

    override fun close() = Unit
}
