package com.amplayer.navidrome.ui.artwork

import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.network.SharedOkHttpClient
import com.amplayer.navidrome.core.source.AnimatedArtworkSourceKind
import com.amplayer.navidrome.core.source.PluginAnimatedArtworkSpec
import com.amplayer.navidrome.core.source.SourceRegistry
import com.amplayer.navidrome.data.AnimatedArtworkPrefsSnapshot
import java.io.File
import java.net.URI
import java.net.URLEncoder
import java.util.Locale
import java.util.Optional
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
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
) {
    @Inject
    constructor(
        optionalSourceRegistry: Optional<SourceRegistry>,
        @SharedOkHttpClient okHttpClient: OkHttpClient,
    ) : this(
        sourceRegistryProvider = { optionalSourceRegistry.orElse(null) },
        externalHttpFetcher = { requestUrl ->
            fetchExternalJson(okHttpClient, requestUrl)
        },
    )

    private val cacheLock = Any()
    private val resolvedCache = object : LinkedHashMap<String, CacheEntry>(MAX_CACHE_ENTRIES, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CacheEntry>?): Boolean =
            size > MAX_CACHE_ENTRIES
    }

    private data class CacheEntry(val spec: PluginAnimatedArtworkSpec?)

    fun clearCache() {
        synchronized(cacheLock) {
            resolvedCache.clear()
        }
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

        val endpoint = if (prefs.externalSourceEnabled) prefs.sanitizedExternalEndpointUrl else null
        val cacheKey = buildCacheKey(album, endpoint)
        synchronized(cacheLock) {
            resolvedCache[cacheKey]?.let { return it.spec }
        }

        val resolved = resolveUncached(
            album = album,
            songs = songs,
            prefs = prefs,
            endpoint = endpoint,
            isWifiConnected = isWifiConnected,
        )

        synchronized(cacheLock) {
            resolvedCache[cacheKey] = CacheEntry(resolved)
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
        // 1. Local album-directory sidecar (zero network, works 100% offline).
        val localSpec = withContext(Dispatchers.IO) {
            detectLocalSidecar(album = album, songs = songs)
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
         * `cover.mp4`, `cover.mov`).
         */
        fun detectLocalSidecar(
            album: Album,
            songs: List<Song>,
        ): PluginAnimatedArtworkSpec? {
            val candidateDirs = linkedSetOf<File>()
            for (song in songs) {
                extractLocalParentDir(song.path)?.let { candidateDirs.add(it) }
                if (candidateDirs.size >= 4) break
            }
            if (candidateDirs.isEmpty() && album.serverId.isLocalFolderId) {
                extractLocalParentDir(album.coverArtId)?.let { candidateDirs.add(it) }
            }
            for (dir in candidateDirs) {
                if (!dir.isDirectory || !dir.canRead()) continue
                val children = dir.listFiles() ?: continue
                val byLowerName = children
                    .asSequence()
                    .filter { it.isFile && it.length() > 0L }
                    .associateBy { it.name.lowercase(Locale.ROOT) }
                for (name in PluginAnimatedArtworkSpec.LOCAL_SIDECAR_FILENAMES) {
                    val match = byLowerName[name] ?: continue
                    val fileUri = match.toURI().toString()
                    return PluginAnimatedArtworkSpec(
                        squareVideoUrl = fileUri,
                        mimeType = PluginAnimatedArtworkSpec.inferMimeTypeFromUrl(match.name),
                        cacheControl = "no-store",
                        sourceKind = AnimatedArtworkSourceKind.LOCAL_SIDECAR,
                    )
                }
            }
            return null
        }

        internal fun extractLocalParentDir(rawPath: String?): File? {
            val trimmed = rawPath?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            if (trimmed.startsWith("http://", true) || trimmed.startsWith("https://", true)) return null
            if (trimmed.startsWith("content://", true)) return null
            val file = if (trimmed.startsWith("file://", true)) {
                try {
                    File(URI(trimmed))
                } catch (_: Exception) {
                    return null
                }
            } else if (trimmed.startsWith("/")) {
                File(trimmed)
            } else {
                return null
            }
            return if (file.isDirectory) file else file.parentFile
        }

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

        private fun buildCacheKey(album: Album, endpoint: String?): String =
            "${album.serverId.value}|${album.id}|${endpoint.orEmpty()}"
    }
}
