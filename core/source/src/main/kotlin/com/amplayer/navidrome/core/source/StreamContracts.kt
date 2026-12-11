package com.amplayer.navidrome.core.source

import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import java.util.Locale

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
        displayName = "流畅",
        displaySubtitle = "流畅 · 省流",
    ),
    STANDARD(
        wireKey = "standard",
        musicFreeKey = "standard",
        lxMusicKey = "128k",
        displayName = "标准",
        displaySubtitle = "标准 · 128k",
    ),
    HIGH(
        wireKey = "high",
        musicFreeKey = "high",
        lxMusicKey = "320k",
        displayName = "极高",
        displaySubtitle = "极高 · 320k",
    ),
    LOSSLESS(
        wireKey = "lossless",
        musicFreeKey = "super",
        lxMusicKey = "flac",
        displayName = "无损",
        displaySubtitle = "无损 · FLAC",
    ),
    HI_RES(
        wireKey = "hires",
        musicFreeKey = "super",
        lxMusicKey = "flac24bit",
        displayName = "Hi-Res",
        displaySubtitle = "高解析度无损 · Hi-Res",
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
) {
    init {
        require(uri.isNotBlank()) { "ResolvedStreamMedia uri must not be blank" }
    }

    /** Whether the ephemeral stream URL itself may be reused beyond immediate open. */
    val allowUrlCache: Boolean
        get() = cachePolicy == StreamCachePolicy.ALLOW && !isPreview

    /**
     * Whether audio bytes may be persisted in Media3 `SimpleCache`. Preview clips are always
     * excluded regardless of [audioByteCachePolicy].
     */
    val allowAudioByteCache: Boolean
        get() = audioByteCachePolicy == StreamCachePolicy.ALLOW && !isPreview

    /** Alias for [allowAudioByteCache] used by `SimpleCache` routing and preload checks. */
    val allowDiskCache: Boolean
        get() = allowAudioByteCache

    fun isExpiredAt(
        nowEpochMs: Long,
        safetyWindowMs: Long = DEFAULT_EXPIRY_SAFETY_WINDOW_MS,
    ): Boolean {
        val expiry = expiresAtMs ?: return false
        return nowEpochMs + safetyWindowMs.coerceAtLeast(0L) >= expiry
    }

    companion object {
        const val DEFAULT_EXPIRY_SAFETY_WINDOW_MS: Long = 10_000L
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
