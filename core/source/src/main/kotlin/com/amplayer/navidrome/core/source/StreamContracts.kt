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
 * Disk caching directive returned alongside a resolved stream URI.
 */
enum class StreamCachePolicy {
    /** Stream bytes may be stored in Media3's bounded `SimpleCache`. */
    ALLOW,

    /** Stream bytes must bypass `SimpleCache` (e.g., short-lived tokens, previews, or source policy). */
    NO_STORE,
}

/**
 * Ephemeral resolved media stream descriptor returned by [StreamUrlResolver].
 * Raw stream URIs must never be persisted to Room or playback queue snapshots.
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
) {
    init {
        require(uri.isNotBlank()) { "ResolvedStreamMedia uri must not be blank" }
    }

    val allowDiskCache: Boolean
        get() = cachePolicy == StreamCachePolicy.ALLOW && !isPreview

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
