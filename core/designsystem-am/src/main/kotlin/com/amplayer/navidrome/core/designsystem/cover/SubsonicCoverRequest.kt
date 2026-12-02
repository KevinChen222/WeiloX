package com.amplayer.navidrome.core.designsystem.cover

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.runtime.Immutable
import coil3.key.Keyer
import coil3.request.ImageRequest
import coil3.request.Options
import coil3.request.allowHardware
import coil3.request.bitmapConfig
import coil3.request.crossfade
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.subsonic.CoverArtworkAlbum
import com.amplayer.navidrome.core.subsonic.CoverArtworkCache
import com.amplayer.navidrome.core.subsonic.CoverArtworkKey

/**
 * Three-tier cover art sizing & bitmap decode strategy aligned with M1.8 memory guardrails.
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

    /** Album / artist detail hero & full-screen Now Playing artwork: hardware bitmap. */
    DETAIL_640(
        sizePx = CoverArtworkCache.DETAIL_SIZE_PX,
        allowHardware = true,
        preferRgb565 = false,
    ),

    /** Tiny 64x64 software bitmap for HCT dynamic palette extraction & AGSL fluid background. */
    AMBIENT_64(
        sizePx = 64,
        allowHardware = false,
        preferRgb565 = false,
    );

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
    val stableCacheKey: String
        get() = SubsonicCoverKeyer.cacheKey(this)

    companion object {
        fun from(song: Song, tier: CoverArtTier): SubsonicCoverRequest? =
            song.coverArtId?.takeUnless(String::isBlank)?.let {
                SubsonicCoverRequest(song.serverId, it, tier, CoverArtworkAlbum.from(song))
            }

        fun from(album: Album, tier: CoverArtTier): SubsonicCoverRequest? =
            album.coverArtId?.takeUnless(String::isBlank)?.let {
                SubsonicCoverRequest(album.serverId, it, tier, CoverArtworkAlbum.from(album))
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
        fun cacheKey(data: SubsonicCoverRequest): String =
            CoverArtworkKey(data.serverId, data.coverArtId, data.tier.sizePx).stableCacheKey
    }
}

/**
 * Applies the tier-specific decode configuration, target size, and stable memory/disk cache keys.
 */
fun SubsonicCoverRequest.toCoilImageRequest(
    context: Context,
    crossfadeMillis: Int = 180,
): ImageRequest {
    val key = stableCacheKey
    return ImageRequest.Builder(context)
        .data(this)
        .size(tier.sizePx)
        .memoryCacheKey(key)
        .diskCacheKey(key)
        .bitmapConfig(tier.toAndroidBitmapConfig())
        .allowHardware(tier.allowHardware)
        .crossfade(crossfadeMillis)
        .build()
}
