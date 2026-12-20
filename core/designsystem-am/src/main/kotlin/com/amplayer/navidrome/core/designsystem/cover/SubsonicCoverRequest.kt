package com.amplayer.navidrome.core.designsystem.cover

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.runtime.Immutable
import coil3.Image
import coil3.SingletonImageLoader
import coil3.key.Keyer
import coil3.memory.MemoryCache
import coil3.request.ImageRequest
import coil3.request.Options
import coil3.request.allowHardware
import coil3.request.bitmapConfig
import coil3.request.crossfade
import coil3.request.maxBitmapSize
import coil3.size.Scale
import coil3.size.Size
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.subsonic.CoverArtworkAlbum
import com.amplayer.navidrome.core.subsonic.CoverArtworkCache
import com.amplayer.navidrome.core.subsonic.CoverArtworkKey

/**
 * Decode bounds and bitmap policy for each cover surface.
 */
enum class CoverArtTier(
    val sizePx: Int,
    val allowHardware: Boolean,
    val preferRgb565: Boolean,
) {
    /** List rows, queue items, MiniPlayer thumbnail: RGB_565 + hardware bitmap. */
    THUMBNAIL_240(
        sizePx = 240,
        allowHardware = true,
        preferRgb565 = true,
    ),

    /** Album / playlist grid cards: hardware bitmap in GPU memory. */
    GRID_400(
        sizePx = 400,
        allowHardware = true,
        preferRgb565 = false,
    ),

    /** Bounded detail previews, shared transitions and prewarming. */
    DETAIL_640(
        sizePx = CoverArtworkCache.DETAIL_SIZE_PX,
        allowHardware = true,
        preferRgb565 = false,
    ),

    /** Full-resolution hero with a 36 MiB ARGB_8888 decode ceiling. */
    ORIGINAL(sizePx = 3072, allowHardware = true, preferRgb565 = false),

    /** Tiny 64x64 software bitmap for HCT dynamic palette extraction & AGSL fluid background. */
    AMBIENT_64(
        sizePx = 64,
        allowHardware = false,
        preferRgb565 = false,
    );

    internal val decodeSize: Size
        get() = if (this == ORIGINAL) Size.ORIGINAL else Size(sizePx, sizePx)

    fun toAndroidBitmapConfig(): Bitmap.Config = when {
        !allowHardware -> Bitmap.Config.ARGB_8888
        preferRgb565 -> Bitmap.Config.RGB_565
        else -> Bitmap.Config.HARDWARE
    }
}

/**
 * Stable, authentication-free request descriptor for Navidrome / OpenSubsonic `getCoverArt`.
 *
 * Dynamic `salt` / `token` / `apiKey` query parameters are injected exclusively inside the
 * fetcher and never participate in Coil memory or disk cache keys.
 */
@Immutable
data class SubsonicCoverRequest(
    val serverId: ServerId,
    val coverArtId: String,
    val tier: CoverArtTier,
    val album: CoverArtworkAlbum? = null,
) {
    internal val artworkKey: CoverArtworkKey
        get() = if (tier == CoverArtTier.ORIGINAL) {
            CoverArtworkKey.original(serverId, coverArtId)
        } else {
            CoverArtworkKey(serverId, coverArtId, tier.sizePx)
        }

    val stableCacheKey: String get() = artworkKey.stableCacheKey

    companion object {
        fun from(song: Song, tier: CoverArtTier): SubsonicCoverRequest? =
            song.coverArtId?.takeUnless(String::isBlank)?.let {
                SubsonicCoverRequest(song.serverId, it, tier, CoverArtworkAlbum.from(song))
            }

        fun from(album: Album, tier: CoverArtTier): SubsonicCoverRequest? =
            album.coverArtId?.takeUnless(String::isBlank)?.let {
                SubsonicCoverRequest(album.serverId, it, tier, CoverArtworkAlbum.from(album))
            }

        fun from(
            playlist: Playlist,
            tier: CoverArtTier = CoverArtTier.GRID_400,
        ): SubsonicCoverRequest? =
            playlist.coverArtId?.takeUnless(String::isBlank)?.let {
                SubsonicCoverRequest(playlist.serverId, it, tier)
            }
    }
}

/**
 * Deterministic Coil 3 [Keyer] producing `cover:<serverId>:<coverArtId>:<sizePx>`, completely
 * stripping per-request random Subsonic auth salts to maintain 100% cache hit rates.
 */
class SubsonicCoverKeyer : Keyer<SubsonicCoverRequest> {

    override fun key(data: SubsonicCoverRequest, options: Options): String = cacheKey(data)

    companion object {
        fun cacheKey(data: SubsonicCoverRequest): String = data.stableCacheKey
    }
}

/** Ordered candidate memory-cache keys probed synchronously for [cachedHeroPreview]. */
internal fun SubsonicCoverRequest.candidateHeroPreviewCacheKeys(): List<String> {
    val result = ArrayList<String>(4)
    fun addTier(candidateTier: CoverArtTier) {
        val key = if (candidateTier == tier) stableCacheKey else copy(tier = candidateTier).stableCacheKey
        if (!result.contains(key)) {
            result.add(key)
        }
    }
    addTier(tier)
    addTier(CoverArtTier.DETAIL_640)
    addTier(CoverArtTier.GRID_400)
    addTier(CoverArtTier.THUMBNAIL_240)
    return result
}

/** Synchronous first-frame artwork, also usable when a higher-resolution load fails. */
fun SubsonicCoverRequest.cachedHeroPreview(memoryCache: MemoryCache?): Image? {
    val cache = memoryCache ?: return null
    for (key in candidateHeroPreviewCacheKeys()) {
        cache[MemoryCache.Key(key)]?.image?.let { return it }
    }
    return null
}

/** Synchronous first-frame artwork, also usable when a higher-resolution load fails. */
fun SubsonicCoverRequest.cachedHeroPreview(context: Context): Image? =
    cachedHeroPreview(SingletonImageLoader.get(context).memoryCache)

/**
 * Returns the first cached lower-tier memory-cache key for a `DETAIL_640` / `ORIGINAL` request
 * so Coil can display the already-decoded grid/thumbnail bitmap synchronously on Frame 0 while
 * decoding the higher resolution tier.
 */
fun SubsonicCoverRequest.cachedFallbackMemoryCacheKey(memoryCache: MemoryCache?): String? {
    val cache = memoryCache ?: return null
    val candidates = when (tier) {
        CoverArtTier.DETAIL_640 -> listOf(CoverArtTier.GRID_400, CoverArtTier.THUMBNAIL_240)
        CoverArtTier.ORIGINAL -> listOf(CoverArtTier.DETAIL_640, CoverArtTier.GRID_400, CoverArtTier.THUMBNAIL_240)
        else -> return null
    }
    for (candidateTier in candidates) {
        val candidateKey = copy(tier = candidateTier).stableCacheKey
        if (cache[MemoryCache.Key(candidateKey)] != null) {
            return candidateKey
        }
    }
    return null
}

fun SubsonicCoverRequest.cachedFallbackMemoryCacheKey(context: Context): String? =
    cachedFallbackMemoryCacheKey(SingletonImageLoader.get(context).memoryCache)

/**
 * Applies the tier-specific decode configuration, target size, and stable memory/disk cache keys.
 */
fun SubsonicCoverRequest.toCoilImageRequest(
    context: Context,
    crossfadeMillis: Int = 180,
    placeholderMemoryCacheKey: String? = null,
): ImageRequest {
    val key = stableCacheKey
    return ImageRequest.Builder(context)
        .data(this)
        .size(tier.decodeSize)
        .apply {
            if (tier == CoverArtTier.ORIGINAL) {
                scale(Scale.FIT)
                maxBitmapSize(Size(tier.sizePx, tier.sizePx))
            }
            if (!placeholderMemoryCacheKey.isNullOrBlank() && placeholderMemoryCacheKey != key) {
                placeholderMemoryCacheKey(placeholderMemoryCacheKey)
            }
        }
        .memoryCacheKey(key)
        .diskCacheKey(key)
        .bitmapConfig(tier.toAndroidBitmapConfig())
        .allowHardware(tier.allowHardware)
        .crossfade(crossfadeMillis)
        .build()
}
