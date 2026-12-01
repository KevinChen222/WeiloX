package com.amplayer.navidrome.ui

import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import coil3.SingletonImageLoader
import coil3.memory.MemoryCache
import coil3.request.SuccessResult
import coil3.toBitmap
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.cover.toCoilImageRequest
import com.amplayer.navidrome.core.designsystem.fluid.AmStableBitmap
import com.amplayer.navidrome.core.designsystem.fluid.FluidArtworkProcessor
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPalette
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPaletteExtractor
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import kotlinx.coroutines.Dispatchers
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

/**
 * Selects unique nearby queue songs around [currentIndex] within `±radius` in priority order
 * (`+1, -1, +2, -2, ...`), excluding blank covers and covers identical to the current track.
 */
internal fun selectPrewarmNeighbors(
    songs: List<Song>,
    currentIndex: Int,
    radius: Int = 2,
): List<Song> {
    if (songs.isEmpty() || currentIndex !in songs.indices || radius <= 0) return emptyList()
    val current = songs[currentIndex]
    val seenKeys = HashSet<String>(radius * 2 + 1)
    current.coverArtId?.takeIf { it.isNotBlank() }?.let {
        seenKeys.add("${current.serverId.value}:$it")
    }
    val ordered = ArrayList<Song>(radius * 2)
    for (step in 1..radius) {
        for (idx in intArrayOf(currentIndex + step, currentIndex - step)) {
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

/**
 * Loads the tiny `64x64` software cover thumbnail via Coil 3 (`CoverArtTier.AMBIENT_64`) on
 * background dispatchers and computes a Light/Dark/OLED-aware [ArtworkPalette] + [AmStableBitmap]
 * for [com.amplayer.navidrome.core.designsystem.components.AmImmersiveColorBackdrop] and
 * [com.amplayer.navidrome.core.designsystem.fluid.FluidArtworkBackground].
 *
 * Guarantees zero background flash on track or theme switches:
 * - Warm cache hits (`SharedAmbientBitmapCache` + `SharedPaletteExtractor`) switch synchronously
 *   on frame 0.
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
        if (cacheId == null) {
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
                null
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

        // Proactively pre-warm DETAIL_640 for the current Now Playing track so expanding MiniPlayer
        // always hits warm memory cache with zero concurrent fetch race or blank cover flash.
        LaunchedEffect(cacheId) {
            if (serverId == null || coverArtId.isNullOrBlank()) return@LaunchedEffect
            val detailReq = SubsonicCoverRequest(
                serverId = serverId,
                coverArtId = coverArtId,
                tier = CoverArtTier.DETAIL_640,
            )
            val imageLoader = SingletonImageLoader.get(context)
            if (imageLoader.memoryCache?.get(MemoryCache.Key(detailReq.stableCacheKey)) == null) {
                withContext(Dispatchers.IO) {
                    runCatching {
                        imageLoader.execute(
                            detailReq.toCoilImageRequest(context = context, crossfadeMillis = 0),
                        )
                    }
                }
            }
        }
    }

    return resolvedState
}

/**
 * Proactively pre-warms `AMBIENT_64` (software bitmap + Light/Dark/OLED HCT palette), the 48x48
 * proportional fluid texture, AND Coil `DETAIL_640` + `THUMBNAIL_240` for nearby queue tracks
 * (`currentIndex ± 1, ± 2`) in bounded sequential order (`+1, -1, +2, -2`).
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
    val effectiveDark = isDarkTheme || isOledMode
    val neighbors = remember(songs, currentIndex) {
        selectPrewarmNeighbors(songs = songs, currentIndex = currentIndex, radius = 2)
    }
    val neighborSignature = remember(neighbors) {
        neighbors.joinToString(separator = "|") { "${it.serverId.value}:${it.coverArtId}" }
    }

    LaunchedEffect(enabled, neighborSignature, effectiveDark, isOledMode) {
        if (!enabled || neighbors.isEmpty()) return@LaunchedEffect
        val imageLoader = SingletonImageLoader.get(context)
        for (song in neighbors) {
            val coverArtId = song.coverArtId?.takeIf { it.isNotBlank() } ?: continue
            val cacheId = "${song.serverId.value}:$coverArtId"

            // 1. Pre-warm 64x64 ambient bitmap + HCT palette + 48x48 proportional fluid texture
            val existingBmp = SharedAmbientBitmapCache.get(cacheId)?.takeIf { !it.isRecycled }
            val ambientBmp = existingBmp ?: withContext(Dispatchers.IO) {
                loadAmbientBitmap64(context = context, serverId = song.serverId, coverArtId = coverArtId)
            }?.also { bmp ->
                SharedAmbientBitmapCache.put(cacheId, bmp)
            }
            if (ambientBmp != null && !ambientBmp.isRecycled) {
                val cachedPalette = SharedPaletteExtractor.getCached(
                    coverArtId = cacheId,
                    isOledMode = isOledMode,
                    isDarkTheme = effectiveDark,
                )
                val palette = cachedPalette ?: withContext(Dispatchers.Default) {
                    SharedPaletteExtractor.extractFromBitmap(
                        coverArtId = cacheId,
                        bitmap = ambientBmp,
                        isOledMode = isOledMode,
                        isDarkTheme = effectiveDark,
                    )
                }
                val textureKey = FluidArtworkProcessor.buildTextureCacheKey(
                    palette = palette,
                    isDarkTheme = effectiveDark,
                    isOledMode = isOledMode,
                    hasArtworkBitmap = true,
                )
                if (FluidArtworkProcessor.getCachedTexture(textureKey) == null) {
                    withContext(Dispatchers.Default) {
                        FluidArtworkProcessor.prewarmTexture(
                            cacheKey = textureKey,
                            palette = palette,
                            artworkBitmap = ambientBmp,
                        )
                    }
                }
            }

            // 2. Pre-warm Coil THUMBNAIL_240 + DETAIL_640 so hero artwork & MiniPlayer render with zero flash
            withContext(Dispatchers.IO) {
                runCatching {
                    imageLoader.execute(
                        SubsonicCoverRequest(
                            serverId = song.serverId,
                            coverArtId = coverArtId,
                            tier = CoverArtTier.THUMBNAIL_240,
                        ).toCoilImageRequest(context = context, crossfadeMillis = 0),
                    )
                }
                runCatching {
                    imageLoader.execute(
                        SubsonicCoverRequest(
                            serverId = song.serverId,
                            coverArtId = coverArtId,
                            tier = CoverArtTier.DETAIL_640,
                        ).toCoilImageRequest(context = context, crossfadeMillis = 0),
                    )
                }
            }
        }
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
    val detailReq = SubsonicCoverRequest(
        serverId = serverId,
        coverArtId = coverArtId,
        tier = CoverArtTier.DETAIL_640,
    )
    val imageLoader = SingletonImageLoader.get(context)
    if (imageLoader.memoryCache?.get(MemoryCache.Key(detailReq.stableCacheKey)) == null) {
        withContext(Dispatchers.IO) {
            runCatching {
                imageLoader.execute(
                    detailReq.toCoilImageRequest(context = context, crossfadeMillis = 0),
                )
            }
        }
    }
}

private suspend fun loadAmbientBitmap64(
    context: android.content.Context,
    serverId: ServerId,
    coverArtId: String,
): Bitmap? = runCatching {
    val imageLoader = SingletonImageLoader.get(context)
    // Fast path: reuse an already-warm memory-cached cover (e.g. GRID_400 from the tapped album
    // card or THUMBNAIL_240 from a row) instead of issuing an extra AMBIENT_64 network/disk fetch.
    val memCache = imageLoader.memoryCache
    if (memCache != null) {
        val candidateTiers = arrayOf(
            CoverArtTier.AMBIENT_64,
            CoverArtTier.THUMBNAIL_240,
            CoverArtTier.GRID_400,
        )
        for (tier in candidateTiers) {
            val key = SubsonicCoverRequest(
                serverId = serverId,
                coverArtId = coverArtId,
                tier = tier,
            ).stableCacheKey
            val cachedImage = memCache[MemoryCache.Key(key)]?.image ?: continue
            val soft64 = runCatching {
                val rawBmp = cachedImage.toBitmap()
                val soft = if (rawBmp.config == Bitmap.Config.HARDWARE) {
                    rawBmp.copy(Bitmap.Config.ARGB_8888, false)
                } else {
                    rawBmp
                }
                if (soft != null && !soft.isRecycled) {
                    if (soft.width == 64 && soft.height == 64) {
                        soft
                    } else {
                        Bitmap.createScaledBitmap(soft, 64, 64, true).also {
                            if (soft !== rawBmp && it !== soft) soft.recycle()
                        }
                    }
                } else {
                    null
                }
            }.getOrNull()
            if (soft64 != null && !soft64.isRecycled) {
                return@runCatching soft64
            }
        }
    }

    val request = SubsonicCoverRequest(
        serverId = serverId,
        coverArtId = coverArtId,
        tier = CoverArtTier.AMBIENT_64,
    ).toCoilImageRequest(context = context, crossfadeMillis = 0)
    val result = imageLoader.execute(request)
    if (result is SuccessResult) {
        val bmp = result.image.toBitmap(width = 64, height = 64)
        if (bmp.config == Bitmap.Config.HARDWARE) {
            bmp.copy(Bitmap.Config.ARGB_8888, false)
        } else {
            bmp
        }
    } else {
        null
    }
}.getOrNull()
