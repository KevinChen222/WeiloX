package com.amplayer.navidrome.ui.artwork

import android.content.Context
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.network.SharedOkHttpClient
import com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkTestFaultPolicy
import com.amplayer.navidrome.core.source.AnimatedArtworkSourceKind
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.PluginAnimatedArtworkSpec
import com.amplayer.navidrome.core.source.PluginManager
import com.amplayer.navidrome.core.source.SourceRegistry
import com.amplayer.navidrome.data.AnimatedArtworkPrefsSnapshot
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.net.URLEncoder
import java.util.Optional
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Resolves optional animated album artwork specs across all three WeiloX source modes:
 * 1. Local album-directory sidecars (`animated_cover.mp4`, `cover_animated.mp4`, `motion.mp4`,
 *    `cover.mp4`, `cover.mov`) — 100% offline with zero network traffic.
 * 2. Plugin `AnimatedArtworkFacet` (`getAnimatedArtwork`, e.g. Navidrome native / third-party plugins).
 * 3. Opt-in user-configured external metadata endpoint (STRICT DEFAULT OFF; zero hardcoded domains).
 */
@Singleton
class AnimatedArtworkResolver internal constructor(
    private val sourceRegistryProvider: () -> SourceRegistry?,
    private val externalHttpFetcher: suspend (String) -> String?,
    private val localSidecarResolver: (Album, List<Song>) -> PluginAnimatedArtworkSpec? = { album, songs ->
        LocalAnimatedArtworkSidecarResolver.resolveDirectFileOnly(album, songs)
    },
    private val pluginManagerProvider: () -> PluginManager? = { null },
    private val warmCache: AnimatedArtworkWarmCache? = null,
) {
    @Inject
    constructor(
        @ApplicationContext appContext: Context,
        optionalSourceRegistry: Optional<SourceRegistry>,
        optionalPluginManager: Optional<PluginManager>,
        @SharedOkHttpClient okHttpClient: OkHttpClient,
        warmCache: AnimatedArtworkWarmCache,
    ) : this(
        sourceRegistryProvider = { optionalSourceRegistry.orElse(null) },
        externalHttpFetcher = { requestUrl ->
            fetchExternalJson(okHttpClient, requestUrl)
        },
        localSidecarResolver = { album, songs ->
            LocalAnimatedArtworkSidecarResolver.resolve(appContext, album, songs)
        },
        pluginManagerProvider = { optionalPluginManager.orElse(null) },
        warmCache = warmCache,
    )

    private val cacheLock = Any()
    private val resolvedCache = object : LinkedHashMap<String, CacheEntry>(MAX_CACHE_ENTRIES, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CacheEntry>?): Boolean =
            size > MAX_CACHE_ENTRIES
    }
    private val observedPluginRevisions = HashMap<ServerId, PluginCacheRevision>()
    private var lastReconciledPluginsRef: List<InstalledPlugin>? = null

    private data class CacheEntry(val spec: PluginAnimatedArtworkSpec?)

    private data class PluginCacheRevision(
        val packageId: String,
        val version: String?,
        val contentSha256: String?,
        val updatedAtEpochMs: Long,
        val enabled: Boolean,
        val supportsAnimatedArtwork: Boolean,
    )

    fun clearCache() {
        synchronized(cacheLock) {
            resolvedCache.clear()
            lastReconciledPluginsRef = null
        }
        warmCache?.clearCache()
    }

    /** Synchronous Frame-0 peek against the persistent warm cache after reconciling plugin revisions. */
    fun peekCachedSync(
        album: Album,
        songs: List<Song>,
        prefs: AnimatedArtworkPrefsSnapshot,
        includePoster: Boolean = true,
    ): WarmCachedArtwork? {
        if (!prefs.enabled) return null
        if (!album.serverId.isLocalFolderId) {
            pluginManagerProvider()?.installedPlugins?.value?.let(::reconcileInstalledPlugins)
        }
        return warmCache?.lookupCachedSync(album, songs, prefs, includePoster = includePoster)
    }

    /** Returns the latest plugin revision fingerprint for [serverId], if installed. */
    fun currentPluginRevisionKey(serverId: ServerId): String? {
        val plugin = pluginManagerProvider()?.installedPlugins?.value
            ?.firstOrNull { it.serverId == serverId } ?: return null
        return AnimatedArtworkWarmCache.formatPluginRevisionKey(plugin)
    }

    /**
     * Evicts all cached animated artwork resolutions scoped to [serverId].
     */
    fun invalidateForServer(serverId: ServerId): Int {
        val prefix = "${serverId.value}|"
        val memRemoved = synchronized(cacheLock) {
            removeMatchingKeysLocked { key -> key.startsWith(prefix) }
        }
        val warmRemoved = warmCache?.invalidateForServer(serverId) ?: 0
        return maxOf(memRemoved, warmRemoved)
    }

    /**
     * Evicts all cached animated artwork resolutions belonging to any instance of [pluginPackageId]
     * (`plugin:<packageId>` and `plugin:<packageId>@<instanceId>`).
     */
    fun invalidateForPluginPackage(pluginPackageId: String): Int {
        val normalizedPackageId = pluginPackageId
            .trim()
            .removePrefix(ServerId.PLUGIN_PREFIX)
            .substringBefore(ServerId.INSTANCE_SEPARATOR)
            .trim()
        if (normalizedPackageId.isEmpty()) return 0
        val exactServerPrefix = "${ServerId.PLUGIN_PREFIX}$normalizedPackageId|"
        val instancePrefix = "${ServerId.PLUGIN_PREFIX}$normalizedPackageId${ServerId.INSTANCE_SEPARATOR}"
        val memRemoved = synchronized(cacheLock) {
            removeMatchingKeysLocked { key ->
                key.startsWith(exactServerPrefix) || key.startsWith(instancePrefix)
            }
        }
        val warmRemoved = warmCache?.invalidateForPluginPackage(normalizedPackageId) ?: 0
        return maxOf(memRemoved, warmRemoved)
    }

    /**
     * Reconciles the latest [InstalledPlugin] snapshot against previously observed plugin
     * revisions, automatically evicting cached entries for any plugin that was hot-updated,
     * reloaded, toggled, added over a stale negative cache, or uninstalled.
     */
    fun reconcileInstalledPlugins(plugins: List<InstalledPlugin>): Int {
        val memRemoved = synchronized(cacheLock) {
            if (lastReconciledPluginsRef === plugins) return 0
            val nextRevisions = HashMap<ServerId, PluginCacheRevision>(plugins.size)
            for (plugin in plugins) {
                nextRevisions[plugin.serverId] = PluginCacheRevision(
                    packageId = plugin.packageId,
                    version = plugin.version,
                    contentSha256 = plugin.contentSha256,
                    updatedAtEpochMs = plugin.updatedAtEpochMs,
                    enabled = plugin.enabled,
                    supportsAnimatedArtwork = plugin.capabilities.supportsAnimatedArtwork,
                )
            }
            val invalidatedServers = HashSet<ServerId>()
            for ((serverId, previous) in observedPluginRevisions) {
                val next = nextRevisions[serverId]
                if (next == null || next != previous) {
                    invalidatedServers += serverId
                }
            }
            if (resolvedCache.isNotEmpty()) {
                for (serverId in nextRevisions.keys) {
                    if (serverId !in observedPluginRevisions) {
                        invalidatedServers += serverId
                    }
                }
            }
            observedPluginRevisions.clear()
            observedPluginRevisions.putAll(nextRevisions)
            lastReconciledPluginsRef = plugins
            if (invalidatedServers.isEmpty()) 0
            else removeMatchingKeysLocked { key -> ServerId(key.substringBefore('|')) in invalidatedServers }
        }
        val warmRemoved = warmCache?.reconcileInstalledPlugins(plugins) ?: 0
        return maxOf(memRemoved, warmRemoved)
    }

    private fun removeMatchingKeysLocked(predicate: (String) -> Boolean): Int {
        var removed = 0
        val iterator = resolvedCache.entries.iterator()
        while (iterator.hasNext()) {
            if (predicate(iterator.next().key)) {
                iterator.remove()
                removed++
            }
        }
        return removed
    }

    /**
     * Resolves an animated artwork spec for [album] + optional [songs] under [prefs].
     * Always returns `null` cleanly when disabled, unsupported, offline-blocked, or absent.
     */
    suspend fun resolve(
        album: Album,
        songs: List<Song>,
        prefs: AnimatedArtworkPrefsSnapshot,
        isWifiConnected: Boolean,
    ): PluginAnimatedArtworkSpec? {
        if (!prefs.enabled) return null

        if (!album.serverId.isLocalFolderId) {
            pluginManagerProvider()?.installedPlugins?.value?.let(::reconcileInstalledPlugins)
        }

        val endpoint = if (prefs.externalSourceEnabled) prefs.sanitizedExternalEndpointUrl else null
        val cacheKey = AnimatedArtworkWarmCache.buildCacheKey(album, songs, prefs)
        synchronized(cacheLock) {
            resolvedCache[cacheKey]?.let { return it.spec }
        }
        warmCache?.lookupCachedSync(album, songs, prefs, includePoster = false)?.spec?.let { warmSpec ->
            synchronized(cacheLock) { resolvedCache[cacheKey] = CacheEntry(warmSpec) }
            return warmSpec
        }

        val resolved = resolveUncached(
            album = album,
            songs = songs,
            prefs = prefs,
            endpoint = endpoint,
            isWifiConnected = isWifiConnected,
        )

        val shouldSkipNegativeCache = resolved == null &&
            album.serverId.isLocalFolderId &&
            songs.isEmpty() &&
            album.coverArtId.isNullOrBlank()
        if (!shouldSkipNegativeCache) {
            synchronized(cacheLock) {
                resolvedCache[cacheKey] = CacheEntry(resolved)
            }
        }
        return resolved
    }

    private suspend fun resolveUncached(
        album: Album,
        songs: List<Song>,
        prefs: AnimatedArtworkPrefsSnapshot,
        endpoint: String?,
        isWifiConnected: Boolean,
    ): PluginAnimatedArtworkSpec? {
        // Production fast path: single volatile null read returns 0L with zero allocation.
        val faultDelayMs = AnimatedArtworkTestFaultPolicy.currentMetadataDelayMs()
        if (faultDelayMs > 0L) {
            delay(faultDelayMs)
        }

        // 1. Local album-directory sidecar (SAF content:// or direct file:// — 100% offline).
        val localSpec = withContext(Dispatchers.IO) {
            localSidecarResolver(album, songs)
        }
        if (localSpec != null) return localSpec

        // 2. Plugin AnimatedArtworkFacet (scoped by album.serverId).
        if (!album.serverId.isLocalFolderId) {
            val source = sourceRegistryProvider()?.getSource(album.serverId)
            if (source != null && source.capabilities.supportsAnimatedArtwork) {
                val pluginSpec = runSuspendCatching {
                    source.getAnimatedArtwork(album).getOrNull()
                }.getOrNull()
                if (pluginSpec?.hasPlayableVideo == true) {
                    return pluginSpec
                }
            }
        }

        // 3. Opt-in external metadata endpoint (strict default OFF, respects Wi-Fi-only policy).
        if (prefs.externalSourceEnabled && endpoint != null) {
            if (!prefs.wifiOnly || isWifiConnected) {
                val queryUrl = buildExternalQueryUrl(endpoint, album)
                val body = runSuspendCatching { externalHttpFetcher(queryUrl) }.getOrNull()
                val externalSpec = parseExternalMetadataResponse(body)
                if (externalSpec?.hasPlayableVideo == true) {
                    return externalSpec
                }
            }
        }

        return null
    }

    companion object {
        private const val MAX_CACHE_ENTRIES: Int = 64
        private const val EXTERNAL_TIMEOUT_SECONDS: Long = 4L
        private const val MAX_EXTERNAL_BODY_BYTES: Int = 128 * 1024
        private val JSON = Json { ignoreUnknownKeys = true; isLenient = true }

        /**
         * Scans the local album directory derived from [songs] for canonical animated cover sidecar
         * filenames in priority order (`animated_cover.mp4`, `cover_animated.mp4`, `motion.mp4`,
         * `cover.mp4`, `cover.mov`). Supports both SAF `content://` (when [context] is supplied)
         * and direct filesystem paths.
         */
        fun detectLocalSidecar(
            album: Album,
            songs: List<Song>,
            context: Context? = null,
        ): PluginAnimatedArtworkSpec? = LocalAnimatedArtworkSidecarResolver.resolve(context, album, songs)

        internal fun extractLocalParentDir(rawPath: String?): File? =
            LocalAnimatedArtworkSidecarResolver.extractLocalParentDir(rawPath)

        internal fun buildExternalQueryUrl(endpoint: String, album: Album): String {
            val sep = if ('?' in endpoint) '&' else '?'
            val titleEnc = URLEncoder.encode(album.title, Charsets.UTF_8.name())
            val artistEnc = URLEncoder.encode(album.displayArtist, Charsets.UTF_8.name())
            val yearSuffix = album.year?.takeIf { it > 0 }?.let { "&year=$it" }.orEmpty()
            return "$endpoint${sep}album=$titleEnc&artist=$artistEnc$yearSuffix"
        }

        internal fun parseExternalMetadataResponse(rawBody: String?): PluginAnimatedArtworkSpec? {
            val text = rawBody?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val obj = try {
                JSON.parseToJsonElement(text) as? JsonObject
            } catch (_: Exception) {
                null
            } ?: return null

            fun httpStr(key: String): String? {
                val raw = (obj[key] as? JsonPrimitive)?.contentOrNull?.trim() ?: return null
                return raw.takeIf { it.startsWith("https://", true) || it.startsWith("http://", true) }
            }

            val square = httpStr("squareVideoUrl") ?: httpStr("squareUrl") ?: httpStr("url")
            val tall = httpStr("tallVideoUrl") ?: httpStr("tallUrl") ?: httpStr("portraitVideoUrl")
            if (square == null && tall == null) return null

            val primary = tall ?: square
            val preview = httpStr("previewFrameUrl") ?: httpStr("previewUrl")
            val mimeType = (obj["mimeType"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
                ?: PluginAnimatedArtworkSpec.inferMimeTypeFromUrl(primary)
            val aspectRatio = (obj["aspectRatio"] as? JsonPrimitive)?.doubleOrNull?.toFloat()?.takeIf {
                it.isFinite() &&
                    it in PluginAnimatedArtworkSpec.MIN_ASPECT_RATIO..PluginAnimatedArtworkSpec.MAX_ASPECT_RATIO
            }
            val cacheControl = (obj["cacheControl"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

            return PluginAnimatedArtworkSpec(
                squareVideoUrl = square,
                tallVideoUrl = tall,
                aspectRatio = aspectRatio,
                mimeType = mimeType,
                previewFrameUrl = preview,
                cacheControl = cacheControl,
                sourceKind = AnimatedArtworkSourceKind.PLUGIN_EXTERNAL,
            )
        }

        private suspend fun fetchExternalJson(okHttpClient: OkHttpClient, url: String): String? =
            withContext(Dispatchers.IO) {
                val client = okHttpClient.newBuilder()
                    .connectTimeout(EXTERNAL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                    .readTimeout(EXTERNAL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                    .callTimeout(EXTERNAL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                    .build()
                val req = Request.Builder()
                    .url(url)
                    .header("Accept", "application/json")
                    .get()
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@withContext null
                    val body = resp.body ?: return@withContext null
                    val bytes = body.source().use { source ->
                        source.request(MAX_EXTERNAL_BODY_BYTES.toLong())
                        val buffer = source.buffer
                        val count = buffer.size.coerceAtMost(MAX_EXTERNAL_BODY_BYTES.toLong())
                        buffer.readByteArray(count)
                    }
                    bytes.toString(Charsets.UTF_8)
                }
            }
    }
}
