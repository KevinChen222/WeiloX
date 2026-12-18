package com.amplayer.navidrome.core.source

import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import java.util.Locale
import kotlinx.serialization.Serializable

/**
 * Logical audio quality tiers used across plugin stream resolution, `amplayer://stream` URIs,
 * and `SimpleCache` key partitioning so switching quality never collides with cached bytes.
 */
enum class AudioQualityTier(
    val wireKey: String,
    val musicFreeKey: String,
    val lxMusicKey: String,
    val displayName: String,
    val displaySubtitle: String,
) {
    LOW(
        wireKey = "low",
        musicFreeKey = "low",
        lxMusicKey = "128k",
        displayName = "Low",
        displaySubtitle = "Low · Data Saver",
    ),
    STANDARD(
        wireKey = "standard",
        musicFreeKey = "standard",
        lxMusicKey = "128k",
        displayName = "Standard",
        displaySubtitle = "Standard · 128k",
    ),
    HIGH(
        wireKey = "high",
        musicFreeKey = "high",
        lxMusicKey = "320k",
        displayName = "Very High",
        displaySubtitle = "Very High · 320k",
    ),
    LOSSLESS(
        wireKey = "lossless",
        musicFreeKey = "super",
        lxMusicKey = "flac",
        displayName = "Lossless",
        displaySubtitle = "Lossless · FLAC",
    ),
    HI_RES(
        wireKey = "hires",
        musicFreeKey = "super",
        lxMusicKey = "flac24bit",
        displayName = "Hi-Res",
        displaySubtitle = "Hi-Res Lossless · Hi-Res",
    ),
    ;

    companion object {
        /** Ceiling selector display order from highest quality down to lowest. */
        val CEILING_ORDER: List<AudioQualityTier> = listOf(
            HI_RES,
            LOSSLESS,
            HIGH,
            STANDARD,
            LOW,
        )

        fun fromWireKey(raw: String?): AudioQualityTier? {
            val cleaned = raw?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: return null
            return when (cleaned) {
                "low" -> LOW
                "standard", "128k" -> STANDARD
                "high", "320k" -> HIGH
                "lossless", "super", "flac" -> LOSSLESS
                "hires", "hi_res", "hi-res", "flac24bit" -> HI_RES
                else -> entries.firstOrNull { it.name.equals(cleaned, ignoreCase = true) }
            }
        }

        fun fromMusicFreeKey(raw: String?): AudioQualityTier =
            fromWireKey(raw) ?: STANDARD
    }
}

/**
 * Caching directive used for both ephemeral stream URL reuse (`cachePolicy` / plugin `cacheControl`)
 * and local audio byte caching in Media3's bounded `SimpleCache` (`audioByteCachePolicy`).
 */
enum class StreamCachePolicy {
    /** Caching is permitted within host-enforced bounds. */
    ALLOW,

    /** Must not be stored or reused beyond immediate consumption. */
    NO_STORE,
    ;

    companion object {
        fun fromWireKey(raw: String?): StreamCachePolicy? {
            val cleaned = raw?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: return null
            return when (cleaned) {
                "allow", "cache", "store", "default", "true" -> ALLOW
                "no-store", "no_store", "nostore", "no-cache", "no_cache", "none", "false" -> NO_STORE
                else -> entries.firstOrNull { it.name.equals(cleaned, ignoreCase = true) }
            }
        }
    }
}

/**
 * Transport / container packaging format of a resolved audio stream.
 */
enum class StreamMediaFormat(val wireKey: String) {
    PROGRESSIVE("progressive"),
    HLS("hls"),
    DASH("dash"),
    ;

    companion object {
        private val HLS_MIMES = setOf(
            "application/x-mpegurl",
            "application/vnd.apple.mpegurl",
            "audio/mpegurl",
            "audio/x-mpegurl",
        )
        private const val DASH_MIME = "application/dash+xml"

        fun fromWireKey(raw: String?): StreamMediaFormat? {
            val cleaned = raw?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: return null
            return when (cleaned) {
                "progressive", "direct", "http" -> PROGRESSIVE
                "hls", "m3u8" -> HLS
                "dash", "mpd" -> DASH
                else -> entries.firstOrNull { it.name.equals(cleaned, ignoreCase = true) }
            }
        }

        /**
         * Resolves the effective [StreamMediaFormat]: explicit [HLS] or [DASH] declarations win;
         * otherwise infers HLS from `.m3u8` / `application/x-mpegURL` / `application/vnd.apple.mpegurl`
         * and DASH from `.mpd` / `application/dash+xml`, defaulting to [PROGRESSIVE].
         */
        fun infer(
            explicit: StreamMediaFormat?,
            mimeType: String?,
            uri: String?,
        ): StreamMediaFormat {
            if (explicit == HLS || explicit == DASH) return explicit
            val normalizedMime = mimeType
                ?.substringBefore(';')
                ?.trim()
                ?.lowercase(Locale.ROOT)
                ?.takeIf { it.isNotEmpty() }
            if (normalizedMime != null) {
                if (normalizedMime in HLS_MIMES) return HLS
                if (normalizedMime == DASH_MIME) return DASH
            }
            val pathPart = uri
                ?.trim()
                ?.substringBefore('#')
                ?.substringBefore('?')
                ?.lowercase(Locale.ROOT)
                .orEmpty()
            if (pathPart.endsWith(".m3u8")) return HLS
            if (pathPart.endsWith(".mpd")) return DASH
            return explicit ?: PROGRESSIVE
        }
    }
}

/**
 * Standard Android MediaDrm schemes supported by the clean-room Media3 host pipeline.
 */
enum class PluginDrmScheme(val wireKey: String) {
    WIDEVINE("widevine"),
    CLEARKEY("clearkey"),
    ;

    companion object {
        fun fromWireKey(raw: String?): PluginDrmScheme? {
            val cleaned = raw?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: return null
            return when (cleaned) {
                "widevine", "edef8ba9-79d6-4ace-a3c8-27dcd51d21ed" -> WIDEVINE
                "clearkey", "clear_key", "clear-key", "e2719d58-a985-b3c9-781a-b030af78d30e" -> CLEARKEY
                else -> entries.firstOrNull { it.name.equals(cleaned, ignoreCase = true) }
            }
        }
    }
}

/**
 * Declarative per-stream MediaDrm configuration returned by a plugin's `getMediaSource`.
 * Sensitive license headers, server certificates, and context payloads must never be logged.
 */
data class PluginDrmConfig(
    val scheme: PluginDrmScheme,
    val licenseUrl: String? = null,
    val licenseHeaders: Map<String, String> = emptyMap(),
    val serverCertificateBase64: String? = null,
    val multiSession: Boolean = false,
    val usePluginLicenseHook: Boolean = false,
    val keyRequestContextJson: String? = null,
)

/**
 * Pure-JVM DRM license challenge passed from Media3's `MediaDrmCallback.executeKeyRequest` into
 * a plugin's optional `acquireDrmLicense(request)` sandbox hook.
 */
data class PluginDrmLicenseRequest(
    val scheme: PluginDrmScheme,
    val keyRequestBase64: String,
    val defaultUrl: String? = null,
    val requestType: String = "initial",
    val contextJson: String? = null,
    val licenseUrl: String? = null,
    val keyServerUrl: String? = null,
    val initDataBase64: String? = null,
    val keyIds: List<String> = emptyList(),
)

/**
 * Resolves MediaDrm license responses through an installed plugin's sandboxed `acquireDrmLicense`
 * hook when [PluginDrmConfig.usePluginLicenseHook] is enabled.
 */
interface PluginDrmLicenseResolver {
    fun supports(serverId: ServerId): Boolean = serverId.isPluginId

    suspend fun acquireDrmLicense(
        serverId: ServerId,
        request: PluginDrmLicenseRequest,
    ): Result<ByteArray>
}

/**
 * Ephemeral resolved media stream descriptor returned by [StreamUrlResolver].
 * Raw stream URIs must never be persisted to Room or playback queue snapshots.
 *
 * Caching is split into two independent axes:
 * - [cachePolicy]: governs ephemeral stream URL reuse (mapped from plugin `cacheControl`).
 * - [audioByteCachePolicy]: governs whether downloaded audio bytes may be stored in Media3's
 *   bounded `SimpleCache` keyed by `audio:<serverId>:<songId>:<profile>:<qualityTier>`. Defaults
 *   to [StreamCachePolicy.ALLOW] so non-preview tracks cache cleanly across source switches even
 *   when ephemeral stream URLs are `NO_STORE`.
 */
data class ResolvedStreamMedia(
    val uri: String,
    val headers: Map<String, String> = emptyMap(),
    val expiresAtMs: Long? = null,
    val actualQuality: AudioQualityTier = AudioQualityTier.STANDARD,
    val isPreview: Boolean = false,
    val cachePolicy: StreamCachePolicy = StreamCachePolicy.NO_STORE,
    val mimeType: String? = null,
    val bitrateBps: Int? = null,
    val sampleRateHz: Int? = null,
    val bitDepth: Int? = null,
    val audioByteCachePolicy: StreamCachePolicy = StreamCachePolicy.ALLOW,
    val streamFormat: StreamMediaFormat = StreamMediaFormat.PROGRESSIVE,
    val drm: PluginDrmConfig? = null,
    val allowDownload: Boolean = drm == null,
    val allowPreload: Boolean = drm == null,
    val preferChunkedRange: Boolean? = null,
    val chunkSizeBytes: Long? = null,
) {
    init {
        require(uri.isNotBlank()) { "ResolvedStreamMedia uri must not be blank" }
    }

    /** Effective stream container/manifest format after MIME and URI extension inference. */
    val effectiveStreamFormat: StreamMediaFormat
        get() = StreamMediaFormat.infer(streamFormat, mimeType, uri)

    /** Whether the ephemeral stream URL itself may be reused beyond immediate open. */
    val allowUrlCache: Boolean
        get() = cachePolicy == StreamCachePolicy.ALLOW && !isPreview

    /**
     * Whether audio bytes may be persisted in Media3 `SimpleCache`. Preview clips and DRM-protected
     * streams are always excluded regardless of [audioByteCachePolicy].
     */
    val allowAudioByteCache: Boolean
        get() = audioByteCachePolicy == StreamCachePolicy.ALLOW && !isPreview && drm == null

    /** Alias for [allowAudioByteCache] used by `SimpleCache` routing and preload checks. */
    val allowDiskCache: Boolean
        get() = allowAudioByteCache

    /** Whether progressive offline downloads are permitted for this resolved stream. */
    val effectiveAllowDownload: Boolean
        get() = allowDownload && !isPreview && drm == null && effectiveStreamFormat == StreamMediaFormat.PROGRESSIVE

    /** Whether progressive `CacheWriter` next-track preloading is permitted for this stream. */
    val effectiveAllowPreload: Boolean
        get() = allowPreload && allowAudioByteCache && effectiveStreamFormat == StreamMediaFormat.PROGRESSIVE

    /** Effective bounded Range chunk size (clamped to `[256 KiB, 4 MiB]`, default `1 MiB`). */
    val effectiveChunkSizeBytes: Long
        get() = (chunkSizeBytes ?: DEFAULT_CHUNKED_RANGE_BYTES)
            .coerceIn(MIN_CHUNKED_RANGE_BYTES, MAX_CHUNKED_RANGE_BYTES)

    fun isExpiredAt(
        nowEpochMs: Long,
        safetyWindowMs: Long = DEFAULT_EXPIRY_SAFETY_WINDOW_MS,
    ): Boolean {
        val expiry = expiresAtMs ?: return false
        return nowEpochMs + safetyWindowMs.coerceAtLeast(0L) >= expiry
    }

    companion object {
        const val DEFAULT_EXPIRY_SAFETY_WINDOW_MS: Long = 10_000L
        const val DEFAULT_CHUNKED_RANGE_BYTES: Long = 1_048_576L // 1 MiB
        const val MIN_CHUNKED_RANGE_BYTES: Long = 262_144L // 256 KiB
        const val MAX_CHUNKED_RANGE_BYTES: Long = 4L * 1_048_576L // 4 MiB
    }
}

/**
 * Resolved artwork URL paired with any required HTTP request headers (e.g., `Referer`, `User-Agent`).
 */
data class ResolvedArtworkMedia(
    val url: String,
    val headers: Map<String, String> = emptyMap(),
) {
    init {
        require(url.isNotBlank()) { "ResolvedArtworkMedia url must not be blank" }
    }
}

/**
 * Probed local device audio decoder and MediaDrm scheme capabilities forwarded to plugin
 * stream resolution hooks so plugins can select playable codecs up front.
 */
@Serializable
data class DeviceAudioCapabilities(
    val supportedMimeTypes: List<String> = emptyList(),
    val supportsDolbyAtmos: Boolean = false,
    val supportsAc3: Boolean = false,
    val supportsEac3: Boolean = false,
    val supportsAlac: Boolean = false,
    val drmSchemes: List<String> = emptyList(),
)

/**
 * Per-request stream resolution hints passed into [StreamUrlResolver] and [MusicMediaResolveSource].
 */
data class StreamResolutionHints(
    val forceRefresh: Boolean = false,
    val deviceAudioCapabilities: DeviceAudioCapabilities? = null,
    val excludeCodecs: List<String> = emptyList(),
    val preferCompatibleAudio: Boolean = false,
) {
    /** Canonicalized lowercase MIME list used for deduplication keys and plugin wire payloads. */
    fun normalizedExcludeCodecs(): List<String> = excludeCodecs
        .asSequence()
        .map { it.trim().lowercase(Locale.ROOT) }
        .filter { it.isNotEmpty() }
        .distinct()
        .sorted()
        .toList()
}

/**
 * Lazily resolves playable stream URLs and headers for non-Subsonic (plugin) audio sources.
 */
interface StreamUrlResolver {
    fun supports(serverId: ServerId): Boolean = serverId.isPluginId

    /**
     * Resolves a playable stream for [song] at [qualityTier].
     * Implementations read [Song.sourcePayloadJson] directly so the runtime never depends on Room.
     * Pass [forceRefresh] = `true` to bypass short-TTL stream URL caches (e.g. after HTTP 403/410).
     */
    suspend fun resolveStream(
        song: Song,
        qualityTier: AudioQualityTier = AudioQualityTier.HIGH,
        forceRefresh: Boolean = false,
    ): ResolvedStreamMedia?

    /**
     * Resolves a playable stream for [song] at [qualityTier] with optional device capability and
     * codec-fallback [hints]. Delegates to [resolveStream] with [StreamResolutionHints.forceRefresh]
     * by default so existing implementations remain source- and binary-compatible.
     */
    suspend fun resolveStream(
        song: Song,
        qualityTier: AudioQualityTier = AudioQualityTier.HIGH,
        hints: StreamResolutionHints,
    ): ResolvedStreamMedia? = resolveStream(
        song = song,
        qualityTier = qualityTier,
        forceRefresh = hints.forceRefresh,
    )

    fun invalidateCachedStream(serverId: ServerId, songId: String) {}
}

/**
 * Resolves cover/artist artwork URLs and custom HTTP headers for non-Subsonic (plugin) sources.
 */
interface ArtworkUrlResolver {
    fun supports(serverId: ServerId): Boolean = serverId.isPluginId

    suspend fun resolveArtwork(
        serverId: ServerId,
        coverArtId: String,
        sizePx: Int? = null,
    ): ResolvedArtworkMedia?
}

/**
 * Signals whether a plugin source track is actively playing so the isolated JS sandbox process
 * can retain an extended idle keep-alive window during playback and drop back to fast memory
 * reclamation once playback pauses, stops, or switches to a non-plugin source.
 */
fun interface PluginSandboxKeepAlive {
    fun setPluginPlaybackActive(active: Boolean)
}
