package com.amplayer.navidrome.core.designsystem.cover

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.compose.asPainter
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsGate
import com.amplayer.navidrome.core.designsystem.diagnostics.ArtworkDiagnosticsBridge
import com.amplayer.navidrome.core.designsystem.theme.AmArtworkRadii
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.cachedMochiRoundedRectangle
import com.amplayer.navidrome.core.designsystem.theme.toHardwareClipShape
import com.amplayer.navidrome.core.subsonic.diagnostics.CoverCacheDiagnosticsHook

@Stable
private class CoverRetentionHolder {
    var artworkIdentity: String? = null
    var painter: Painter? = null
    var lastReportedPainter: Painter? = null
    var hasReportedOnce: Boolean = false

    fun record(identity: String?, resolvedPainter: Painter?) {
        if (identity != null && resolvedPainter != null) {
            artworkIdentity = identity
            painter = resolvedPainter
        }
    }

    fun clear() {
        artworkIdentity = null
        painter = null
    }
}

/**
 * Pure policy deciding whether the previously rendered cover [Painter] should remain visible
 * while a new [SubsonicCoverRequest] loads:
 * - Always retains across tier upgrades for the same canonical artwork identity (e.g. thumbnail ->
 *   grid -> detail -> original).
 * - When [retainAcrossDifferentArtwork] is `true` (e.g. detail hero surfaces whose summary cover
 *   may be refined by a detail payload), retains across cover ID changes as well so no placeholder
 *   frame flashes during the swap.
 */
internal fun shouldRetainPreviousCoverPainter(
    previousArtworkIdentity: String?,
    currentArtworkIdentity: String?,
    retainAcrossDifferentArtwork: Boolean,
): Boolean {
    if (previousArtworkIdentity.isNullOrBlank() || currentArtworkIdentity.isNullOrBlank()) {
        return false
    }
    return retainAcrossDifferentArtwork || previousArtworkIdentity == currentArtworkIdentity
}

/**
 * Pure policy gating whether [AmCoverArtwork] should mount an asynchronous Coil [AsyncImage]:
 * - Exact memory-cache hits draw synchronously on Frame 0 and never need [AsyncImage].
 * - Once loading has started for a cache key, [alreadyInitiatedLoad] latches `true` so outgoing
 *   transitions (`deferColdLoad: false -> true`) never unmount an active image on Close Frame 0.
 * - While [deferColdLoad] is `true`, cold disk/network decodes wait until the transition settles,
 *   while any synchronous fallback/initial painter stays visibly painted underneath.
 */
internal fun shouldStartCoverAsyncLoad(
    hasRequest: Boolean,
    hasExactMemoryCacheHit: Boolean,
    deferColdLoad: Boolean,
    alreadyInitiatedLoad: Boolean,
): Boolean {
    if (!hasRequest || hasExactMemoryCacheHit) return false
    if (alreadyInitiatedLoad) return true
    return !deferColdLoad
}

/**
 * Apple Music style square album/artist/podcast artwork container using Kyant0/Capsule G2
 * continuous corners and a crisp hairline border drawn on top of the decoded image
 * (Light `Black 8%` / Dark `White 12%`) so pure white covers never blend into white surfaces
 * and pure black covers never melt into OLED black backgrounds.
 *
 * Anti-flicker contract:
 * - Resolves exact or fallback-tier memory-cache hits synchronously during composition so Frame 0
 *   never flashes a placeholder box/icon on scroll-back, tab switches, or detail entry.
 * - Keeps the existing thumbnail/fallback/initial painter visible continuously underneath
 *   [AsyncImage] until the higher-resolution request succeeds, then swaps with zero crossfade dip
 *   (and keeps the fallback visible if the upgrade fails).
 * - Keys load state on [SubsonicCoverRequest.stableCacheKey] so metadata-only updates never
 *   restart Coil requests.
 * - When [deferColdLoad] is `true`, memory-cached or [initialPainter]-backed covers still render
 *   synchronously on Frame 0 while cold disk/network decodes defer until the transition settles.
 */
@Composable
fun AmCoverArtwork(
    request: SubsonicCoverRequest?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    cornerRadius: Dp = AmArtworkRadii.GridCardDp.dp,
    shape: Shape = cachedMochiRoundedRectangle(cornerRadius),
    placeholderColor: Color = AmTheme.colors.artworkPlaceholder,
    borderColor: Color = AmTheme.colors.artworkBorder,
    enforceSquare: Boolean = true,
    deferColdLoad: Boolean = false,
    retainPreviousOnRequestChange: Boolean = false,
    initialPainter: Painter? = null,
    onPainterLoaded: ((Painter?) -> Unit)? = null,
    placeholderContent: (@Composable () -> Unit)? = null,
) {
    val context = LocalContext.current
    val stableKey = request?.stableCacheKey
    val artworkIdentity = request?.artworkIdentityKey
    val retention = remember { CoverRetentionHolder() }

    val initialCacheHit = remember(context, stableKey) {
        request?.let { req ->
            runCatching { req.resolveMemoryCacheHit(context) }.getOrNull()
        }
    }
    val syncCachedPainter = remember(context, initialCacheHit) {
        initialCacheHit?.image?.let { img ->
            runCatching { img.asPainter(context) }.getOrNull()
        }
    }
    val isExactMemoryHit = initialCacheHit?.isExactTier == true && syncCachedPainter != null
    if (request == null) {
        retention.clear()
    } else if (syncCachedPainter != null) {
        retention.record(artworkIdentity, syncCachedPainter)
    }

    val retainedPainter = if (
        shouldRetainPreviousCoverPainter(
            previousArtworkIdentity = retention.artworkIdentity,
            currentArtworkIdentity = artworkIdentity,
            retainAcrossDifferentArtwork = retainPreviousOnRequestChange,
        )
    ) {
        retention.painter
    } else {
        null
    }
    val backingPainter = when {
        isExactMemoryHit -> syncCachedPainter
        syncCachedPainter != null -> syncCachedPainter
        initialPainter != null -> initialPainter
        else -> retainedPainter
    }

    var loadedPainterForKey by remember(context, stableKey) { mutableStateOf<Painter?>(null) }

    // Latch once loading has been permitted for this cache key so a subsequent outgoing transition
    // (`deferColdLoad: false -> true`) never unmounts an already-loaded AsyncImage on Close Frame 0.
    var hasInitiatedLoad by remember(context, stableKey) {
        mutableStateOf(
            shouldStartCoverAsyncLoad(
                hasRequest = request != null,
                hasExactMemoryCacheHit = isExactMemoryHit,
                deferColdLoad = deferColdLoad,
                alreadyInitiatedLoad = false,
            ),
        )
    }
    if (
        !hasInitiatedLoad &&
        shouldStartCoverAsyncLoad(
            hasRequest = request != null,
            hasExactMemoryCacheHit = isExactMemoryHit,
            deferColdLoad = deferColdLoad,
            alreadyInitiatedLoad = false,
        )
    ) {
        hasInitiatedLoad = true
    }
    val shouldMountAsync = shouldStartCoverAsyncLoad(
        hasRequest = request != null,
        hasExactMemoryCacheHit = isExactMemoryHit,
        deferColdLoad = deferColdLoad,
        alreadyInitiatedLoad = hasInitiatedLoad,
    )
    if (DiagnosticsGate.isEnabled(DiagnosticsGate.BIT_ARTWORK_COVER)) {
        ArtworkDiagnosticsBridge.recordCoverLoadState(
            deferColdLoad = deferColdLoad,
            coverKey = stableKey,
            tier = request?.tier?.name?.lowercase() ?: ArtworkDiagnosticsBridge.TIER_UNKNOWN,
        )
    }
    val hasBackingVisual = backingPainter != null
    val fallbackPlaceholderKey = initialCacheHit
        ?.takeUnless { it.isExactTier }
        ?.key
        ?.key
    val imageRequest = remember(context, stableKey, shouldMountAsync, hasBackingVisual, fallbackPlaceholderKey) {
        if (!shouldMountAsync || request == null) {
            null
        } else {
            request.toCoilImageRequest(
                context = context,
                crossfadeMillis = if (hasBackingVisual) {
                    0
                } else {
                    NetworkOnlyCrossfadeTransitionFactory.DEFAULT_NETWORK_CROSSFADE_MILLIS
                },
                placeholderMemoryCacheKey = if (hasBackingVisual) null else fallbackPlaceholderKey,
            )
        }
    }

    val currentVisiblePainter = loadedPainterForKey ?: backingPainter
    if (onPainterLoaded != null) {
        SideEffect {
            if (!retention.hasReportedOnce || retention.lastReportedPainter !== currentVisiblePainter) {
                retention.hasReportedOnce = true
                retention.lastReportedPainter = currentVisiblePainter
                onPainterLoaded(currentVisiblePainter)
            }
        }
    }

    val clipShape = remember(shape) {
        resolveHardwareArtworkShape(shape)
    }

    Box(
        modifier = (if (enforceSquare) modifier.aspectRatio(1f) else modifier)
            .clip(clipShape)
            .background(placeholderColor)
            .drawWithCache {
                val stroke = Stroke(width = 1.dp.toPx())
                val outline = clipShape.createOutline(size, layoutDirection, this)
                onDrawWithContent {
                    drawContent()
                    drawOutline(
                        outline = outline,
                        color = borderColor,
                        style = stroke,
                    )
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        val showPlaceholder = !isExactMemoryHit && backingPainter == null && loadedPainterForKey == null
        if (showPlaceholder && placeholderContent != null) {
            placeholderContent()
        }
        if (isExactMemoryHit) {
            val exactPainter = checkNotNull(syncCachedPainter)
            Image(
                painter = exactPainter,
                contentDescription = contentDescription,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            if (backingPainter != null && loadedPainterForKey == null) {
                Image(
                    painter = backingPainter,
                    contentDescription = if (imageRequest == null) contentDescription else null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            if (imageRequest != null) {
                AsyncImage(
                    model = imageRequest,
                    contentDescription = contentDescription,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                    onSuccess = { state ->
                        loadedPainterForKey = state.painter
                        retention.record(artworkIdentity, state.painter)
                        if (DiagnosticsGate.isEnabled(DiagnosticsGate.BIT_ARTWORK_COVER)) {
                            CoverCacheDiagnosticsHook.recordFirstPainted(
                                firstPaintedMs = 0L,
                                tier = request?.tier?.name?.lowercase(),
                                coverKey = stableKey,
                            )
                        }
                        if (onPainterLoaded != null && retention.lastReportedPainter !== state.painter) {
                            retention.hasReportedOnce = true
                            retention.lastReportedPainter = state.painter
                            onPainterLoaded(state.painter)
                        }
                    },
                    onError = {
                        if (backingPainter == null && onPainterLoaded != null && retention.lastReportedPainter != null) {
                            retention.hasReportedOnce = true
                            retention.lastReportedPainter = null
                            onPainterLoaded(null)
                        }
                    },
                )
            }
        }
    }
}

/**
 * Normalizes artwork clip shapes to G2 continuous shapes backed by `MochiContinuity` via
 * [toHardwareClipShape] for GPU-convex clipping and cached outlines.
 */
internal fun resolveHardwareArtworkShape(shape: Shape): Shape = shape.toHardwareClipShape()
