package com.amplayer.navidrome.ui

import android.graphics.Bitmap
import android.net.ConnectivityManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import coil3.SingletonImageLoader
import coil3.memory.MemoryCache
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.cover.toCoilImageRequest
import com.amplayer.navidrome.core.designsystem.fluid.AmStableBitmap
import com.amplayer.navidrome.core.designsystem.fluid.FluidArtworkProcessor
import com.amplayer.navidrome.core.designsystem.theme.AlbumBackdropPalette
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.ArtistBackdropPalette
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPalette
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPaletteExtractor
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Immutable
data class AmbientArtworkState(
    val palette: ArtworkPalette,
    val bitmap: AmStableBitmap? = null,
)

/**
 * Pure-Kotlin thread-safe access-order LRU cache for `64x64` software ambient bitmaps.
 * Keeps up to [maxSize] tiny bitmaps (~16 KB each, ~512 KB total) in memory so track switches
 * resolve synchronously on frame 0 with zero background flash.
 */
internal class AmbientBitmapLruCache<V : Any>(
    val maxSize: Int = 32,
) {
    private val map = object : LinkedHashMap<String, V>(maxSize, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, V>?): Boolean =
            size > maxSize
    }

    @Synchronized
    fun get(key: String): V? = map[key]

    @Synchronized
    fun put(key: String, value: V) {
        map[key] = value
    }

    @Synchronized
    fun remove(key: String) {
        map.remove(key)
    }

    @Synchronized
    fun size(): Int = map.size

    @Synchronized
    fun clear() {
        map.clear()
    }
}

private val SharedPaletteExtractor = ArtworkPaletteExtractor(maxCacheEntries = 128)
private val SharedAmbientBitmapCache = AmbientBitmapLruCache<Bitmap>(maxSize = 32)

internal fun peekCachedArtworkPalette(
    serverId: ServerId,
    coverArtId: String,
    isOledMode: Boolean,
    isDarkTheme: Boolean,
): ArtworkPalette? {
    if (coverArtId.isBlank()) return null
    return SharedPaletteExtractor.getCached(
        coverArtId = "${serverId.value}:$coverArtId",
        isOledMode = isOledMode,
        isDarkTheme = isDarkTheme || isOledMode,
    )
}

/**
 * Selects unique nearby queue songs around [currentIndex] within `±radius` in priority order
 * (`+1, -1, +2, -2, ...`), excluding blank covers and covers identical to the current track.
 */
internal fun selectPrewarmNeighbors(
    songs: List<Song>,
    currentIndex: Int,
    radius: Int = 2,
    forwardOnly: Boolean = false,
): List<Song> {
    if (songs.isEmpty() || currentIndex !in songs.indices || radius <= 0) return emptyList()
    val current = songs[currentIndex]
    val seenKeys = HashSet<String>(radius * 2 + 1)
    current.coverArtId?.takeIf { it.isNotBlank() }?.let {
        seenKeys.add("${current.serverId.value}:$it")
    }
    val ordered = ArrayList<Song>(radius * 2)
    for (step in 1..radius) {
        for (idx in if (forwardOnly) intArrayOf(currentIndex + step) else intArrayOf(currentIndex + step, currentIndex - step)) {
            if (idx !in songs.indices) continue
            val candidate = songs[idx]
            val artId = candidate.coverArtId?.takeIf { it.isNotBlank() } ?: continue
            val key = "${candidate.serverId.value}:$artId"
            if (seenKeys.add(key)) {
                ordered.add(candidate)
            }
        }
    }
    return ordered
}

/**
 * Resolves the immediate frame-0 [AmbientArtworkState] when the requested track changes:
 * - If [cachedBitmap] and [cachedPalette] are already warm in memory, returns them immediately.
 * - If [cacheId] is null (track has no cover), returns [fallbackPalette] cleanly.
 * - Otherwise (cold cache miss), retains [previousState] so the fluid background NEVER flashes
 *   to null or fallback while the incoming 64x64 bitmap decodes asynchronously.
 */
internal fun resolveFrameZeroAmbientState(
    cacheId: String?,
    cachedPalette: ArtworkPalette?,
    cachedBitmap: AmStableBitmap?,
    previousState: AmbientArtworkState?,
    fallbackPalette: ArtworkPalette,
): AmbientArtworkState = when {
    cacheId == null -> AmbientArtworkState(palette = fallbackPalette, bitmap = null)
    cachedPalette != null && cachedBitmap != null -> AmbientArtworkState(
        palette = cachedPalette,
        bitmap = cachedBitmap,
    )
    previousState != null -> previousState
    else -> AmbientArtworkState(palette = cachedPalette ?: fallbackPalette, bitmap = null)
}

internal fun resolveAlbumBackdropFallback(
    palette: ArtworkPalette,
    isDarkTheme: Boolean,
    lightFallbackColor: Color,
): AlbumBackdropPalette {
    val extracted = palette.albumBackdrop?.takeIf { it != AlbumBackdropPalette.Default }
    if (extracted != null) return extracted
    return AlbumBackdropPalette.fromFallbackColor(
        coverArtId = palette.coverArtId,
        color = if (!isDarkTheme) {
            lightFallbackColor
        } else {
            palette.fluidAnchors.firstOrNull() ?: AlbumBackdropPalette.Default.backgroundColor
        },
        accentColorLight = palette.detailAccentColorLight,
        accentColorDark = palette.detailAccentColorDark,
    )
}

// Palette and fluid rendering only need reduced artwork, including on a cache-only hit.
private val AmbientSourceTiers = listOf(
    CoverArtTier.THUMBNAIL_240,
    CoverArtTier.GRID_400,
    CoverArtTier.DETAIL_640,
    CoverArtTier.AMBIENT_64,
)

private fun extractSyncAmbientFromCoilMemoryCache(
    context: android.content.Context,
    serverId: ServerId,
    coverArtId: String,
    cacheId: String,
    isOledMode: Boolean,
    isDarkTheme: Boolean,
): AmbientArtworkState? = runCatching {
    val memoryCache = SingletonImageLoader.get(context).memoryCache ?: return null
    for (tier in AmbientSourceTiers) {
        val key = SubsonicCoverRequest(serverId, coverArtId, tier).stableCacheKey
        val cachedImage = memoryCache[MemoryCache.Key(key)]?.image ?: continue
        val bmp64 = cachedImage.toBitmap().toAmbientBitmap64() ?: continue
        SharedAmbientBitmapCache.put(cacheId, bmp64)
        val palette = SharedPaletteExtractor.extractFromBitmap(
            coverArtId = cacheId,
            bitmap = bmp64,
            isOledMode = isOledMode,
            isDarkTheme = isDarkTheme,
        )
        return AmbientArtworkState(palette = palette, bitmap = AmStableBitmap(bmp64))
    }
    null
}.getOrNull()

/**
 * Loads the tiny `64x64` software cover thumbnail via Coil 3 (`CoverArtTier.AMBIENT_64`) on
 * background dispatchers and computes a Light/Dark/OLED-aware [ArtworkPalette] + [AmStableBitmap]
 * for [com.amplayer.navidrome.core.designsystem.components.AmImmersiveColorBackdrop] and
 * [com.amplayer.navidrome.core.designsystem.fluid.FluidArtworkBackground].
 *
 * Guarantees zero background flash on track or theme switches:
 * - Warm cache hits (`SharedAmbientBitmapCache` + `SharedPaletteExtractor`, or synchronous 64x64
 *   extraction from an already-rendered Coil memory-cache cover) resolve on frame 0.
 * - Cold misses retain the previous track's [AmbientArtworkState] until the new track's bitmap
 *   and palette finish decoding, then transition directly from old -> new in a single crossfade.
 */
@Composable
fun rememberAmbientArtwork(
    serverId: ServerId?,
    coverArtId: String?,
    isOledMode: Boolean = AmTheme.colors.isOled,
    isDarkTheme: Boolean = AmTheme.colors.isDark,
    prewarmFluidTexture: Boolean = true,
): AmbientArtworkState {
    val context = LocalContext.current
    val effectiveDark = isDarkTheme || isOledMode
    val fallbackPalette = ArtworkPalette.defaultFor(isDarkTheme = effectiveDark, isOledMode = isOledMode)
    val cacheId = if (serverId != null && !coverArtId.isNullOrBlank()) {
        "${serverId.value}:$coverArtId"
    } else {
        null
    }

    val warmHit = remember(cacheId, effectiveDark, isOledMode) {
        if (cacheId == null || serverId == null || coverArtId.isNullOrBlank()) {
            null
        } else {
            val bmp = SharedAmbientBitmapCache.get(cacheId)?.takeIf { !it.isRecycled }
            val pal = SharedPaletteExtractor.getCached(
                coverArtId = cacheId,
                isOledMode = isOledMode,
                isDarkTheme = effectiveDark,
            )
            if (bmp != null && pal != null) {
                AmbientArtworkState(palette = pal, bitmap = AmStableBitmap(bmp))
            } else {
                extractSyncAmbientFromCoilMemoryCache(
                    context = context,
                    serverId = serverId,
                    coverArtId = coverArtId,
                    cacheId = cacheId,
                    isOledMode = isOledMode,
                    isDarkTheme = effectiveDark,
                )
            }
        }
    }

    var retainedState by remember {
        mutableStateOf(
            resolveFrameZeroAmbientState(
                cacheId = cacheId,
                cachedPalette = warmHit?.palette ?: cacheId?.let {
                    SharedPaletteExtractor.getCached(
                        coverArtId = it,
                        isOledMode = isOledMode,
                        isDarkTheme = effectiveDark,
                    )
                },
                cachedBitmap = warmHit?.bitmap,
                previousState = null,
                fallbackPalette = fallbackPalette,
            ),
        )
    }

    LaunchedEffect(cacheId, effectiveDark, isOledMode) {
        if (warmHit != null) {
            retainedState = warmHit
            return@LaunchedEffect
        }
        if (serverId == null || coverArtId.isNullOrBlank() || cacheId == null) {
            retainedState = AmbientArtworkState(palette = fallbackPalette, bitmap = null)
            return@LaunchedEffect
        }

        val cachedBmp = SharedAmbientBitmapCache.get(cacheId)?.takeIf { !it.isRecycled }
        val loaded = cachedBmp ?: withContext(Dispatchers.IO) {
            loadAmbientBitmap64(context = context, serverId = serverId, coverArtId = coverArtId)
        }?.also { bmp ->
            SharedAmbientBitmapCache.put(cacheId, bmp)
        }

        if (loaded != null && !loaded.isRecycled) {
            val palette = withContext(Dispatchers.Default) {
                val extracted = SharedPaletteExtractor.extractFromBitmap(
                    coverArtId = cacheId,
                    bitmap = loaded,
                    isOledMode = isOledMode,
                    isDarkTheme = effectiveDark,
                )
                if (prewarmFluidTexture) {
                    val textureKey = FluidArtworkProcessor.buildTextureCacheKey(
                        palette = extracted,
                        isDarkTheme = effectiveDark,
                        isOledMode = isOledMode,
                        hasArtworkBitmap = true,
                        bitmapIdentity = FluidArtworkProcessor.bitmapIdentity(loaded),
                    )
                    FluidArtworkProcessor.prewarmTexture(
                        cacheKey = textureKey,
                        palette = extracted,
                        artworkBitmap = loaded,
                    )
                }
                extracted
            }
            retainedState = AmbientArtworkState(
                palette = palette,
                bitmap = AmStableBitmap(loaded),
            )
        }
    }

    val resolvedState = warmHit ?: retainedState

    // Pre-warm the 48x48 proportional fluid texture on Dispatchers.Default as soon as the ambient
    // bitmap/palette resolves or Light/Dark/OLED theme changes (BEFORE the user expands MiniPlayer).
    if (prewarmFluidTexture) {
        LaunchedEffect(resolvedState, effectiveDark, isOledMode) {
            val bmp = resolvedState.bitmap?.bitmap?.takeIf { !it.isRecycled }
            val textureKey = FluidArtworkProcessor.buildTextureCacheKey(
                palette = resolvedState.palette,
                isDarkTheme = effectiveDark,
                isOledMode = isOledMode,
                hasArtworkBitmap = bmp != null,
                bitmapIdentity = FluidArtworkProcessor.bitmapIdentity(bmp),
            )
            if (FluidArtworkProcessor.getCachedTexture(textureKey) == null) {
                withContext(Dispatchers.Default) {
                    FluidArtworkProcessor.prewarmTexture(
                        cacheKey = textureKey,
                        palette = resolvedState.palette,
                        artworkBitmap = bmp,
                    )
                }
            }
        }
    }

    return resolvedState
}

/**
 * Pre-warms one thumbnail for the next different cover within two upcoming queue entries.
 * On metered or disconnected networks only already-cached artwork can be warmed.
 */
@Composable
fun PrewarmQueueArtwork(
    songs: List<Song>,
    currentIndex: Int,
    isOledMode: Boolean = AmTheme.colors.isOled,
    isDarkTheme: Boolean = AmTheme.colors.isDark,
    enabled: Boolean = true,
) {
    val context = LocalContext.current
    val next = remember(songs, currentIndex) {
        selectPrewarmNeighbors(songs, currentIndex, forwardOnly = true).firstOrNull()
    }
    val request = next?.let { SubsonicCoverRequest.from(it, CoverArtTier.THUMBNAIL_240) }

    LaunchedEffect(enabled, currentIndex, request) {
        if (!enabled || request == null) return@LaunchedEffect
        delay(150L)
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        val unmetered = connectivity?.activeNetwork != null && !connectivity.isActiveNetworkMetered
        val imageRequest = request.toCoilImageRequest(context, crossfadeMillis = 0)
        SingletonImageLoader.get(context).execute(
            if (unmetered || request.serverId.isLocalFolderId) imageRequest else {
                imageRequest.newBuilder().networkCachePolicy(CachePolicy.DISABLED).build()
            },
        )
    }
}

/**
 * Background pre-warm helper for destination screens (e.g. Now Playing Go-To Album/Artist or
 * Album Zoom) so the incoming detail screen hits warm memory cache on Frame 0 with zero main-thread
 * bitmap/palette stall.
 */
suspend fun prewarmAmbientArtwork(
    context: android.content.Context,
    serverId: ServerId?,
    coverArtId: String?,
    isOledMode: Boolean,
    isDarkTheme: Boolean = true,
) {
    if (serverId == null || coverArtId.isNullOrBlank()) return
    val detailReq = SubsonicCoverRequest(serverId, coverArtId, CoverArtTier.DETAIL_640)
    val imageLoader = SingletonImageLoader.get(context)
    if (imageLoader.memoryCache?.get(MemoryCache.Key(detailReq.stableCacheKey)) == null) {
        imageLoader.execute(detailReq.toCoilImageRequest(context, crossfadeMillis = 0))
    }
    val effectiveDark = isDarkTheme || isOledMode
    val cacheId = "${serverId.value}:$coverArtId"
    val existingBmp = SharedAmbientBitmapCache.get(cacheId)?.takeIf { !it.isRecycled }
    val bmp = existingBmp ?: withContext(Dispatchers.IO) {
        loadAmbientBitmap64(context = context, serverId = serverId, coverArtId = coverArtId)
    }?.also { SharedAmbientBitmapCache.put(cacheId, it) }
    if (bmp != null && !bmp.isRecycled && SharedPaletteExtractor.getCached(
            coverArtId = cacheId,
            isOledMode = isOledMode,
            isDarkTheme = effectiveDark,
        ) == null
    ) {
        withContext(Dispatchers.Default) {
            SharedPaletteExtractor.extractFromBitmap(
                coverArtId = cacheId,
                bitmap = bmp,
                isOledMode = isOledMode,
                isDarkTheme = effectiveDark,
            )
        }
    }
}

private suspend fun loadAmbientBitmap64(
    context: android.content.Context,
    serverId: ServerId,
    coverArtId: String,
): Bitmap? {
    return try {
        val imageLoader = SingletonImageLoader.get(context)
        val memoryCache = imageLoader.memoryCache
        for (tier in AmbientSourceTiers) {
            val key = SubsonicCoverRequest(serverId, coverArtId, tier).stableCacheKey
            val cachedImage = memoryCache?.get(MemoryCache.Key(key))?.image ?: continue
            cachedImage.toBitmap().toAmbientBitmap64()?.let { return it }
        }

        val request = SubsonicCoverRequest(serverId, coverArtId, CoverArtTier.AMBIENT_64)
            .toCoilImageRequest(context = context, crossfadeMillis = 0)
        val result = imageLoader.execute(request) as? SuccessResult ?: return null
        result.image.toBitmap(width = 64, height = 64).toAmbientBitmap64()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
}

private fun Bitmap.toAmbientBitmap64(): Bitmap? {
    if (isRecycled) return null
    val scaled = if (width == 64 && height == 64) this else Bitmap.createScaledBitmap(this, 64, 64, true)
    if (scaled.config != Bitmap.Config.HARDWARE) return scaled
    return try {
        scaled.copy(Bitmap.Config.ARGB_8888, false)
    } finally {
        if (scaled !== this) scaled.recycle()
    }
}

@Immutable
internal data class ArtistBackdropLoadState(
    val palette: ArtistBackdropPalette,
    val isExtracted: Boolean,
)

private fun extractSyncArtistBackdropFromMemory(
    context: android.content.Context,
    artworkKey: String,
    customImagePath: String?,
    serverId: ServerId?,
    coverArtId: String?,
): ArtistBackdropPalette? = runCatching {
    SharedPaletteExtractor.getCachedArtistBackdrop(artworkKey)?.let { return it }

    if (!customImagePath.isNullOrBlank()) {
        val memoryCache = SingletonImageLoader.get(context).memoryCache ?: return null
        val customKeys = arrayOf(
            "custom_artwork:HERO:$customImagePath",
            "custom_artwork:${CoverArtTier.THUMBNAIL_240.name}:$customImagePath",
            "custom_artwork:${CoverArtTier.GRID_400.name}:$customImagePath",
        )
        for (key in customKeys) {
            val cachedImage = memoryCache[MemoryCache.Key(key)]?.image ?: continue
            val bmp64 = cachedImage.toBitmap().toAmbientBitmap64() ?: continue
            return SharedPaletteExtractor.extractArtistBackdropFromBitmap(
                artworkKey = artworkKey,
                bitmap = bmp64,
            )
        }
        return null
    }

    if (serverId == null || coverArtId.isNullOrBlank()) return null
    val subsonicCacheId = "${serverId.value}:$coverArtId"
    val cachedAmbientBmp = SharedAmbientBitmapCache.get(subsonicCacheId)?.takeIf { !it.isRecycled }
    if (cachedAmbientBmp != null) {
        return SharedPaletteExtractor.extractArtistBackdropFromBitmap(
            artworkKey = artworkKey,
            bitmap = cachedAmbientBmp,
        )
    }

    val memoryCache = SingletonImageLoader.get(context).memoryCache ?: return null
    for (tier in AmbientSourceTiers) {
        val key = SubsonicCoverRequest(serverId, coverArtId, tier).stableCacheKey
        val cachedImage = memoryCache[MemoryCache.Key(key)]?.image ?: continue
        val bmp64 = cachedImage.toBitmap().toAmbientBitmap64() ?: continue
        SharedAmbientBitmapCache.put(subsonicCacheId, bmp64)
        return SharedPaletteExtractor.extractArtistBackdropFromBitmap(
            artworkKey = artworkKey,
            bitmap = bmp64,
        )
    }
    null
}.getOrNull()

private suspend fun loadCustomImageBitmap64(
    context: android.content.Context,
    filePath: String,
): Bitmap? {
    return try {
        val imageLoader = SingletonImageLoader.get(context)
        val request = ImageRequest.Builder(context)
            .data(File(filePath))
            .size(64, 64)
            .memoryCachePolicy(CachePolicy.DISABLED)
            .diskCachePolicy(CachePolicy.DISABLED)
            .allowHardware(false)
            .build()
        val result = imageLoader.execute(request) as? SuccessResult ?: return null
        result.image.toBitmap(width = 64, height = 64).toAmbientBitmap64()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
}

/**
 * Loads and caches a theme-invariant [ArtistBackdropPalette] from the artist's custom local photo
 * or Subsonic/fallback artwork with zero Frame-0 flash:
 * - Warm hits (`artistBackdropCache`, `SharedAmbientBitmapCache`, or Coil memory cache) resolve
 *   synchronously during initial composition.
 * - Cold misses decode a 64×64 software bitmap on `Dispatchers.IO`, extract on `Dispatchers.Default`,
 *   and crossfade smoothly from [ArtistBackdropPalette.Default] (neutral dark slate).
 * - Artists genuinely without artwork settle deterministically onto
 *   [ArtistBackdropPalette.deterministicFallback] regardless of Light / Dark / OLED theme mode.
 */
@Composable
internal fun rememberArtistBackdrop(
    artistKey: String?,
    customImagePath: String?,
    serverId: ServerId?,
    coverArtId: String?,
    isLoadingArtist: Boolean,
): ArtistBackdropLoadState {
    val context = LocalContext.current
    val cleanCustomPath = customImagePath?.takeUnless(String::isBlank)
    val cleanCoverId = coverArtId?.takeUnless(String::isBlank)
    val artworkKey = when {
        cleanCustomPath != null -> "custom:$cleanCustomPath"
        serverId != null && cleanCoverId != null -> "${serverId.value}:$cleanCoverId"
        else -> null
    }
    val deterministicFallback = remember(artistKey) {
        ArtistBackdropPalette.deterministicFallback(artistKey)
    }

    val warmHit = remember(artworkKey, cleanCustomPath, serverId, cleanCoverId) {
        if (artworkKey == null) {
            null
        } else {
            extractSyncArtistBackdropFromMemory(
                context = context,
                artworkKey = artworkKey,
                customImagePath = cleanCustomPath,
                serverId = serverId,
                coverArtId = cleanCoverId,
            )
        }
    }

    var retainedState by remember(artistKey) {
        mutableStateOf(
            when {
                warmHit != null -> ArtistBackdropLoadState(palette = warmHit, isExtracted = true)
                artworkKey == null && !isLoadingArtist -> ArtistBackdropLoadState(
                    palette = deterministicFallback,
                    isExtracted = true,
                )
                else -> ArtistBackdropLoadState(
                    palette = ArtistBackdropPalette.Default,
                    isExtracted = false,
                )
            },
        )
    }

    LaunchedEffect(artworkKey, cleanCustomPath, serverId, cleanCoverId, isLoadingArtist, deterministicFallback) {
        if (warmHit != null) {
            retainedState = ArtistBackdropLoadState(palette = warmHit, isExtracted = true)
            return@LaunchedEffect
        }
        if (artworkKey == null) {
            if (!isLoadingArtist) {
                retainedState = ArtistBackdropLoadState(
                    palette = deterministicFallback,
                    isExtracted = true,
                )
            }
            return@LaunchedEffect
        }

        val bitmap64 = withContext(Dispatchers.IO) {
            when {
                cleanCustomPath != null -> loadCustomImageBitmap64(context = context, filePath = cleanCustomPath)
                serverId != null && cleanCoverId != null -> {
                    val subsonicCacheId = "${serverId.value}:$cleanCoverId"
                    val cached = SharedAmbientBitmapCache.get(subsonicCacheId)?.takeIf { !it.isRecycled }
                    cached ?: loadAmbientBitmap64(
                        context = context,
                        serverId = serverId,
                        coverArtId = cleanCoverId,
                    )?.also { SharedAmbientBitmapCache.put(subsonicCacheId, it) }
                }
                else -> null
            }
        }

        if (bitmap64 != null && !bitmap64.isRecycled) {
            val extracted = withContext(Dispatchers.Default) {
                SharedPaletteExtractor.extractArtistBackdropFromBitmap(
                    artworkKey = artworkKey,
                    bitmap = bitmap64,
                )
            }
            retainedState = ArtistBackdropLoadState(palette = extracted, isExtracted = true)
        } else if (!isLoadingArtist) {
            retainedState = ArtistBackdropLoadState(
                palette = deterministicFallback,
                isExtracted = true,
            )
        }
    }

    return if (warmHit != null) {
        ArtistBackdropLoadState(palette = warmHit, isExtracted = true)
    } else {
        retainedState
    }
}
