package com.amplayer.navidrome.core.designsystem.cover

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.runtime.Immutable
import coil3.BitmapImage
import coil3.Image
import coil3.SingletonImageLoader
import coil3.decode.DataSource
import coil3.key.Keyer
import coil3.memory.MemoryCache
import coil3.request.ImageRequest
import coil3.request.ImageResult
import coil3.request.Options
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.request.bitmapConfig
import coil3.request.crossfade
import coil3.request.maxBitmapSize
import coil3.request.transitionFactory
import coil3.size.Scale
import coil3.size.Size
import coil3.transition.CrossfadeTransition
import coil3.transition.Transition
import coil3.transition.TransitionTarget
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.network.CoverArtworkAlbum
import com.amplayer.navidrome.core.network.CoverArtworkCache
import com.amplayer.navidrome.core.network.CoverArtworkKey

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
    val localRevisionMs: Long? = null,
) {
    internal val artworkKey: CoverArtworkKey
        get() = if (tier == CoverArtTier.ORIGINAL) {
            CoverArtworkKey.original(serverId, coverArtId)
        } else {
            CoverArtworkKey(serverId, coverArtId, tier.sizePx)
        }

    val stableCacheKey: String
        get() {
            val base = artworkKey.stableCacheKey
            val rev = localRevisionMs?.takeIf { it > 0L && serverId.isLocalFolderId } ?: return base
            val lastColon = base.lastIndexOf(':')
            return if (lastColon > 0) {
                "${base.substring(0, lastColon)}@m$rev${base.substring(lastColon)}"
            } else {
                "$base@m$rev"
            }
        }

    /**
     * Tier-independent canonical artwork identity (`cover:<serverId>:<canonicalCoverArtId>`),
     * shared across `THUMBNAIL_240`, `GRID_400`, `DETAIL_640`, and `ORIGINAL` requests for the
     * same cover so surfaces can hand off painters seamlessly across resolution upgrades.
     */
    val artworkIdentityKey: String get() = stableCacheKey.substringBeforeLast(':')

    companion object {
        fun from(song: Song, tier: CoverArtTier): SubsonicCoverRequest? =
            song.coverArtId?.takeUnless(String::isBlank)?.let {
                SubsonicCoverRequest(
                    serverId = song.serverId,
                    coverArtId = it,
                    tier = tier,
                    album = CoverArtworkAlbum.from(song),
                    localRevisionMs = song.createdAtEpochMs?.takeIf { ts -> ts > 0L && song.serverId.isLocalFolderId },
                )
            }

        fun from(album: Album, tier: CoverArtTier): SubsonicCoverRequest? =
            album.coverArtId?.takeUnless(String::isBlank)?.let {
                SubsonicCoverRequest(
                    serverId = album.serverId,
                    coverArtId = it,
                    tier = tier,
                    album = CoverArtworkAlbum.from(album),
                    localRevisionMs = album.createdAtEpochMs?.takeIf { ts -> ts > 0L && album.serverId.isLocalFolderId },
                )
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

/**
 * Ordered fallback tiers probed when the requested tier is absent from Coil's memory cache.
 * Covers every display tier so list -> detail, detail -> grid, grid -> list, and MiniPlayer
 * handoffs always reuse an already-decoded bitmap synchronously on Frame 0 instead of flashing
 * a placeholder.
 */
internal fun CoverArtTier.fallbackCacheTiers(): List<CoverArtTier> = when (this) {
    CoverArtTier.ORIGINAL -> listOf(CoverArtTier.DETAIL_640, CoverArtTier.GRID_400, CoverArtTier.THUMBNAIL_240)
    CoverArtTier.DETAIL_640 -> listOf(CoverArtTier.ORIGINAL, CoverArtTier.GRID_400, CoverArtTier.THUMBNAIL_240)
    CoverArtTier.GRID_400 -> listOf(CoverArtTier.DETAIL_640, CoverArtTier.ORIGINAL, CoverArtTier.THUMBNAIL_240)
    CoverArtTier.THUMBNAIL_240 -> listOf(CoverArtTier.GRID_400, CoverArtTier.DETAIL_640, CoverArtTier.ORIGINAL)
    CoverArtTier.AMBIENT_64 -> emptyList()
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

/** Ordered fallback memory-cache keys (excluding [stableCacheKey]) for [tier]. */
internal fun SubsonicCoverRequest.candidateFallbackCacheKeys(): List<String> {
    val exact = stableCacheKey
    val fallbacks = tier.fallbackCacheTiers()
    if (fallbacks.isEmpty()) return emptyList()
    val result = ArrayList<String>(fallbacks.size)
    for (candidateTier in fallbacks) {
        val key = copy(tier = candidateTier).stableCacheKey
        if (key != exact && !result.contains(key)) {
            result.add(key)
        }
    }
    return result
}

/**
 * Pure key-priority matcher supporting Coil `MemoryCache.Key` entries with non-empty extras.
 * Picks the first candidate key present in [availableKeys], preferring the largest non-recycled
 * pixel area and breaking ties toward empty-extras exact keys.
 */
fun <K> resolvePreferredCoverMemoryCacheKey(
    candidateKeys: List<String>,
    availableKeys: Collection<K>,
    keyNameOf: (K) -> String,
    isExactEmptyExtras: (K) -> Boolean,
    pixelAreaOf: (K) -> Long,
): K? {
    for (candidate in candidateKeys) {
        if (candidate.isBlank()) continue
        var bestKey: K? = null
        var bestArea = -1L
        var bestIsExact = false
        for (entry in availableKeys) {
            if (keyNameOf(entry) != candidate) continue
            val area = pixelAreaOf(entry)
            if (area < 0L) continue
            val exact = isExactEmptyExtras(entry)
            if (bestKey == null || area > bestArea || (area == bestArea && exact && !bestIsExact)) {
                bestKey = entry
                bestArea = area
                bestIsExact = exact
            }
        }
        if (bestKey != null) return bestKey
    }
    return null
}

data class ResolvedCoverMemoryCacheHit(
    val key: MemoryCache.Key,
    val image: Image,
    val isExactTier: Boolean,
)

private fun Image.isUsableCoverImage(): Boolean =
    (this as? BitmapImage)?.bitmap?.isRecycled != true

/**
 * Resolves the highest-priority usable cached [Image] across [candidateKeys], using an O(1)
 * exact empty-extras fast path first and falling back to extras-tolerant key scanning when Coil
 * stored the bitmap with size/transform extras.
 */
fun resolveMemoryCacheHitForCandidates(
    memoryCache: MemoryCache?,
    candidateKeys: List<String>,
    exactKey: String? = candidateKeys.firstOrNull(),
): ResolvedCoverMemoryCacheHit? {
    val cache = memoryCache ?: return null
    if (candidateKeys.isEmpty()) return null

    for (candidate in candidateKeys) {
        if (candidate.isBlank()) continue
        val key = MemoryCache.Key(candidate)
        val image = cache[key]?.image ?: continue
        if (image.isUsableCoverImage()) {
            return ResolvedCoverMemoryCacheHit(
                key = key,
                image = image,
                isExactTier = exactKey != null && candidate == exactKey,
            )
        }
    }

    val availableKeys = cache.keys
    if (availableKeys.isEmpty()) return null
    val matchedKey = resolvePreferredCoverMemoryCacheKey(
        candidateKeys = candidateKeys,
        availableKeys = availableKeys,
        keyNameOf = { it.key },
        isExactEmptyExtras = { it.extras.isEmpty() },
        pixelAreaOf = { key ->
            val img = cache[key]?.image
            if (img != null && img.isUsableCoverImage()) {
                img.width.toLong() * img.height.toLong()
            } else {
                -1L
            }
        },
    ) ?: return null
    val image = cache[matchedKey]?.image?.takeIf { it.isUsableCoverImage() } ?: return null
    return ResolvedCoverMemoryCacheHit(
        key = matchedKey,
        image = image,
        isExactTier = exactKey != null && matchedKey.key == exactKey,
    )
}

fun SubsonicCoverRequest.resolveMemoryCacheHit(memoryCache: MemoryCache?): ResolvedCoverMemoryCacheHit? {
    val fallbacks = candidateFallbackCacheKeys()
    val candidates = ArrayList<String>(1 + fallbacks.size).apply {
        add(stableCacheKey)
        addAll(fallbacks)
    }
    return resolveMemoryCacheHitForCandidates(
        memoryCache = memoryCache,
        candidateKeys = candidates,
        exactKey = stableCacheKey,
    )
}

fun SubsonicCoverRequest.resolveMemoryCacheHit(context: Context): ResolvedCoverMemoryCacheHit? =
    resolveMemoryCacheHit(SingletonImageLoader.get(context).memoryCache)

/** Synchronous first-frame artwork, also usable when a higher-resolution load fails. */
fun SubsonicCoverRequest.cachedHeroPreview(memoryCache: MemoryCache?): Image? {
    val candidates = candidateHeroPreviewCacheKeys()
    val extended = if (tier != CoverArtTier.ORIGINAL && tier != CoverArtTier.AMBIENT_64) {
        val originalKey = copy(tier = CoverArtTier.ORIGINAL).stableCacheKey
        if (candidates.contains(originalKey)) candidates else candidates + originalKey
    } else {
        candidates
    }
    return resolveMemoryCacheHitForCandidates(
        memoryCache = memoryCache,
        candidateKeys = extended,
        exactKey = stableCacheKey,
    )?.image
}

/** Synchronous first-frame artwork, also usable when a higher-resolution load fails. */
fun SubsonicCoverRequest.cachedHeroPreview(context: Context): Image? =
    cachedHeroPreview(SingletonImageLoader.get(context).memoryCache)

/**
 * Returns the first cached fallback-tier memory-cache key for any display tier so Coil can
 * display an already-decoded bitmap synchronously on Frame 0 while decoding the target tier.
 */
fun SubsonicCoverRequest.cachedFallbackMemoryCacheKey(memoryCache: MemoryCache?): String? =
    resolveMemoryCacheHitForCandidates(
        memoryCache = memoryCache,
        candidateKeys = candidateFallbackCacheKeys(),
        exactKey = null,
    )?.key?.key

fun SubsonicCoverRequest.cachedFallbackMemoryCacheKey(context: Context): String? =
    cachedFallbackMemoryCacheKey(SingletonImageLoader.get(context).memoryCache)

/**
 * Pure policy controlling cover crossfades: skips fade-in for all local/cached sources
 * (`MEMORY_CACHE`, `MEMORY`, `DISK`) so scrolling off-screen & back or switching pages never
 * flashes a semi-transparent placeholder, fading only on genuine first-time network fetches.
 */
internal fun shouldUseCoverCrossfade(
    isSuccess: Boolean,
    dataSource: DataSource?,
    durationMillis: Int,
): Boolean = isSuccess && durationMillis > 0 && dataSource == DataSource.NETWORK

/**
 * Coil 3 [Transition.Factory] that crossfades strictly for `DataSource.NETWORK` responses while
 * snapping `MEMORY_CACHE`, `MEMORY` (in-RAM encoded `CoverArtworkCache` hits), and `DISK` hits
 * immediately with zero placeholder ghosting.
 */
class NetworkOnlyCrossfadeTransitionFactory(
    val durationMillis: Int = DEFAULT_NETWORK_CROSSFADE_MILLIS,
) : Transition.Factory {
    override fun create(target: TransitionTarget, result: ImageResult): Transition {
        val success = result as? SuccessResult
        return if (shouldUseCoverCrossfade(success != null, success?.dataSource, durationMillis)) {
            CrossfadeTransition.Factory(durationMillis = durationMillis).create(target, result)
        } else {
            Transition.Factory.NONE.create(target, result)
        }
    }

    override fun equals(other: Any?): Boolean =
        this === other || (other is NetworkOnlyCrossfadeTransitionFactory && durationMillis == other.durationMillis)

    override fun hashCode(): Int = durationMillis

    companion object {
        const val DEFAULT_NETWORK_CROSSFADE_MILLIS: Int = 140
    }
}

/**
 * Applies the tier-specific decode configuration, target size, and stable memory/disk cache keys.
 */
fun SubsonicCoverRequest.toCoilImageRequest(
    context: Context,
    crossfadeMillis: Int = NetworkOnlyCrossfadeTransitionFactory.DEFAULT_NETWORK_CROSSFADE_MILLIS,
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
            if (crossfadeMillis > 0) {
                transitionFactory(NetworkOnlyCrossfadeTransitionFactory(crossfadeMillis))
            } else {
                crossfade(false)
            }
        }
        .memoryCacheKey(key)
        .diskCacheKey(key)
        .bitmapConfig(tier.toAndroidBitmapConfig())
        .allowHardware(tier.allowHardware)
        .build()
}
