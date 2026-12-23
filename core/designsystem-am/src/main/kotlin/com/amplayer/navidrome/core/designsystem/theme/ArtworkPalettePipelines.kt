package com.amplayer.navidrome.core.designsystem.theme

import androidx.compose.ui.graphics.toArgb
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsGate
import com.amplayer.navidrome.core.designsystem.diagnostics.ArtworkDiagnosticsBridge
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPaletteExtractor.Companion.ACHROMATIC_CHROMA_THRESHOLD
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPaletteExtractor.Companion.ALBUM_ACHROMATIC_CHROMA_THRESHOLD
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPaletteExtractor.Companion.ALBUM_CENTER_SUBJECT_WEIGHT
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPaletteExtractor.Companion.ALBUM_CHROMA_KNEE
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPaletteExtractor.Companion.ALBUM_CHROMA_MAX
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPaletteExtractor.Companion.ALBUM_LAB_MERGE_DELTA_E
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPaletteExtractor.Companion.ALBUM_MAX_QUANTIZED_BINS
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPaletteExtractor.Companion.ALBUM_MID_RING_WEIGHT
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPaletteExtractor.Companion.ALBUM_OUTERMOST_RIM_WEIGHT
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPaletteExtractor.Companion.ALBUM_SURROUND_RING_WEIGHT
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPaletteExtractor.Companion.ARTIST_ACHROMATIC_CHROMA_THRESHOLD
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPaletteExtractor.Companion.ARTIST_BOTTOM_SEAM_WEIGHT
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPaletteExtractor.Companion.ARTIST_CENTER_PORTRAIT_WEIGHT
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPaletteExtractor.Companion.ARTIST_CHROMA_KNEE
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPaletteExtractor.Companion.ARTIST_CHROMA_MAX
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPaletteExtractor.Companion.ARTIST_LAB_MERGE_DELTA_E
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPaletteExtractor.Companion.ARTIST_LOWER_BAND_WEIGHT
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPaletteExtractor.Companion.ARTIST_MAX_QUANTIZED_BINS
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPaletteExtractor.Companion.ARTIST_SIDE_SURROUND_WEIGHT
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPaletteExtractor.Companion.ARTIST_TONE_MAX
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPaletteExtractor.Companion.ARTIST_TONE_MIN
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPaletteExtractor.Companion.ARTIST_TOP_STRIP_WEIGHT
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPaletteExtractor.Companion.DARK_FLUID_CHROMA_MAX
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPaletteExtractor.Companion.DARK_FLUID_TONE_MAX
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPaletteExtractor.Companion.DARK_FLUID_TONE_MIN
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPaletteExtractor.Companion.DETAIL_DARK_TONE_MAX
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPaletteExtractor.Companion.DETAIL_DARK_TONE_MIN
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPaletteExtractor.Companion.DETAIL_LIGHT_TONE_MAX
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPaletteExtractor.Companion.DETAIL_LIGHT_TONE_MIN
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPaletteExtractor.Companion.FLUID_CHROMA_MIN
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPaletteExtractor.Companion.LIGHT_FLUID_CHROMA_MAX
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPaletteExtractor.Companion.LIGHT_FLUID_TONE_MAX
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPaletteExtractor.Companion.LIGHT_FLUID_TONE_MIN
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPaletteExtractor.Companion.MAX_QUANTIZED_COLORS
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPaletteExtractor.Companion.MIN_FLUID_WEIGHT
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPaletteExtractor.Companion.NEUTRAL_SHADOW_CHROMA
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPaletteExtractor.Companion.NEUTRAL_SHADOW_HUE
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPaletteExtractor.Companion.NEUTRAL_SHADOW_TONE
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPaletteExtractor.Companion.OLED_FLUID_CHROMA_MAX
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPaletteExtractor.Companion.OLED_FLUID_TONE_MAX
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPaletteExtractor.Companion.OLED_FLUID_TONE_MIN
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPaletteExtractor.Companion.PLAYER_SEED_CHROMA_MIN
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPaletteExtractor.Companion.SHADOW_CHROMA_MIN
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPaletteExtractor.Companion.SHADOW_TONE
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPaletteExtractor.Companion.inferHeight
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPaletteExtractor.Companion.inferSquareDimension
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPaletteExtractor.Companion.isLightAlbumBackdrop

internal object ArtworkPalettePipelines {

    private class Rgb555HistogramScratch {
        val slotByBin = IntArray(32_768) { -1 }
        var bins = IntArray(512)
        var weights = DoubleArray(512)
        var sumR = DoubleArray(512)
        var sumG = DoubleArray(512)
        var sumB = DoubleArray(512)
        var counts = IntArray(512)
        var sumRL = LongArray(512)
        var sumGL = LongArray(512)
        var sumBL = LongArray(512)
        var topSlots = IntArray(32)
        var size = 0
        var inUse = false

        fun release() {
            for (i in 0 until size) {
                slotByBin[bins[i]] = -1
            }
            size = 0
            inUse = false
        }

        private fun grow() {
            val newCap = bins.size * 2
            bins = bins.copyOf(newCap)
            weights = weights.copyOf(newCap)
            sumR = sumR.copyOf(newCap)
            sumG = sumG.copyOf(newCap)
            sumB = sumB.copyOf(newCap)
            counts = counts.copyOf(newCap)
            sumRL = sumRL.copyOf(newCap)
            sumGL = sumGL.copyOf(newCap)
            sumBL = sumBL.copyOf(newCap)
        }

        fun addWeighted(bin: Int, w: Double, r: Int, g: Int, b: Int) {
            var slot = slotByBin[bin]
            if (slot < 0) {
                if (size == bins.size) grow()
                slot = size++
                slotByBin[bin] = slot
                bins[slot] = bin
                weights[slot] = w
                sumR[slot] = r * w
                sumG[slot] = g * w
                sumB[slot] = b * w
            } else {
                weights[slot] += w
                sumR[slot] += r * w
                sumG[slot] += g * w
                sumB[slot] += b * w
            }
        }

        fun addCount(bin: Int, r: Int, g: Int, b: Int) {
            var slot = slotByBin[bin]
            if (slot < 0) {
                if (size == bins.size) grow()
                slot = size++
                slotByBin[bin] = slot
                bins[slot] = bin
                counts[slot] = 1
                sumRL[slot] = r.toLong()
                sumGL[slot] = g.toLong()
                sumBL[slot] = b.toLong()
            } else {
                counts[slot] += 1
                sumRL[slot] += r.toLong()
                sumGL[slot] += g.toLong()
                sumBL[slot] += b.toLong()
            }
        }

        private fun hashMapTableMask(): Int {
            var cap = 256
            while (size > (cap * 3) ushr 2) {
                cap = cap shl 1
            }
            return cap - 1
        }

        /**
         * Selects top-[maxCount] slots sorted descending by [weights], breaking exact ties by
         * `HashMap(256)` 15-bit key bucket order (`bin & tableMask`, then insertion slot) so
         * synthetic equal-area test covers remain 100% deterministic and identical.
         */
        fun selectTopWeightedSlots(maxCount: Int): Int {
            val k = min(size, maxCount)
            if (k <= 0) return 0
            if (topSlots.size < k) topSlots = IntArray(k)
            val mask = hashMapTableMask()
            var filled = 0
            for (slot in 0 until size) {
                val w = weights[slot]
                val bucket = bins[slot] and mask
                var pos = filled
                while (pos > 0) {
                    val prev = topSlots[pos - 1]
                    val prevW = weights[prev]
                    val beatsPrev = if (w != prevW) {
                        w > prevW
                    } else {
                        val prevBucket = bins[prev] and mask
                        if (bucket != prevBucket) bucket < prevBucket else slot < prev
                    }
                    if (!beatsPrev) break
                    if (pos < k) {
                        topSlots[pos] = prev
                    }
                    pos--
                }
                if (pos < k) {
                    topSlots[pos] = slot
                    if (filled < k) filled++
                }
            }
            return filled
        }

        /**
         * Selects top-[maxCount] slots sorted descending by [counts], breaking exact ties by
         * `HashMap(256)` 15-bit key bucket order (`bin & tableMask`, then insertion slot).
         */
        fun selectTopCountSlots(maxCount: Int): Int {
            val k = min(size, maxCount)
            if (k <= 0) return 0
            if (topSlots.size < k) topSlots = IntArray(k)
            val mask = hashMapTableMask()
            var filled = 0
            for (slot in 0 until size) {
                val c = counts[slot]
                val bucket = bins[slot] and mask
                var pos = filled
                while (pos > 0) {
                    val prev = topSlots[pos - 1]
                    val prevC = counts[prev]
                    val beatsPrev = if (c != prevC) {
                        c > prevC
                    } else {
                        val prevBucket = bins[prev] and mask
                        if (bucket != prevBucket) bucket < prevBucket else slot < prev
                    }
                    if (!beatsPrev) break
                    if (pos < k) {
                        topSlots[pos] = prev
                    }
                    pos--
                }
                if (pos < k) {
                    topSlots[pos] = slot
                    if (filled < k) filled++
                }
            }
            return filled
        }
    }

    private val histogramScratchLocal = ThreadLocal.withInitial { Rgb555HistogramScratch() }

    private fun acquireHistogramScratch(): Rgb555HistogramScratch {
        val local = histogramScratchLocal.get()
        return if (local != null && !local.inUse) {
            local.inUse = true
            local
        } else {
            Rgb555HistogramScratch().apply { inUse = true }
        }
    }
    /**
     * Theme-invariant Album Detail surround-weighted solid color extractor.
     */
    internal fun computeAlbumBackdropPalette(
        coverArtId: String,
        pixels: IntArray,
        width: Int,
        height: Int,
    ): AlbumBackdropPalette {
        if (pixels.isEmpty()) {
            return AlbumBackdropPalette.Default.copy(coverArtId = coverArtId)
        }

        val effectiveW = if (width > 0 && height > 0 && width * height == pixels.size) {
            width
        } else {
            inferSquareDimension(pixels.size)
        }
        val effectiveH = if (width > 0 && height > 0 && width * height == pixels.size) {
            height
        } else {
            inferHeight(pixels.size, effectiveW)
        }
        val halfW = (effectiveW - 1).coerceAtLeast(1) * 0.5
        val halfH = (effectiveH - 1).coerceAtLeast(1) * 0.5

        val scratch = acquireHistogramScratch()
        val topBins: List<MutableLabCluster>
        try {
            var totalWeight = 0.0
            for (idx in pixels.indices) {
                val argb = pixels[idx]
                val alpha = (argb ushr 24) and 0xFF
                if (alpha < 128) continue

                val x = idx % effectiveW
                val y = (idx / effectiveW).coerceAtMost(effectiveH - 1)
                val dx = min(x, effectiveW - 1 - x) / halfW
                val dy = min(y, effectiveH - 1 - y) / halfH
                val edgeDist = min(dx, dy).coerceIn(0.0, 1.0)
                val spatialWeight = when {
                    edgeDist <= 0.04 -> ALBUM_OUTERMOST_RIM_WEIGHT
                    edgeDist <= 0.24 -> ALBUM_SURROUND_RING_WEIGHT
                    edgeDist <= 0.44 -> ALBUM_MID_RING_WEIGHT
                    else -> ALBUM_CENTER_SUBJECT_WEIGHT
                }

                val r = (argb ushr 16) and 0xFF
                val g = (argb ushr 8) and 0xFF
                val b = argb and 0xFF
                val bin = ((r ushr 3) shl 10) or ((g ushr 3) shl 5) or (b ushr 3)
                scratch.addWeighted(bin, spatialWeight, r, g, b)
                totalWeight += spatialWeight
            }

            if (totalWeight <= 1e-6) {
                return AlbumBackdropPalette.Default.copy(coverArtId = coverArtId)
            }

            val topCount = scratch.selectTopWeightedSlots(ALBUM_MAX_QUANTIZED_BINS)
            topBins = ArrayList(topCount)
            for (i in 0 until topCount) {
                val slot = scratch.topSlots[i]
                val w = scratch.weights[slot]
                val avgR = (scratch.sumR[slot] / w).coerceIn(0.0, 255.0)
                val avgG = (scratch.sumG[slot] / w).coerceIn(0.0, 255.0)
                val avgB = (scratch.sumB[slot] / w).coerceIn(0.0, 255.0)
                val lab = HctColorMath.rgbToLab(avgR, avgG, avgB)
                topBins.add(
                    MutableLabCluster(
                        weight = w,
                        lStar = lab.lStar,
                        aStar = lab.aStar,
                        bStar = lab.bStar,
                    ),
                )
            }
        } finally {
            scratch.release()
        }

        // Merge perceptually close bins in CIE L*a*b* (deltaE <= 14) so textured/painterly
        // surround borders coalesce into a single unified ground color instead of fragmenting.
        val merged = ArrayList<MutableLabCluster>(topBins.size)
        for (item in topBins) {
            var absorbed = false
            for (existing in merged) {
                val dL = item.lStar - existing.lStar
                val dA = item.aStar - existing.aStar
                val dB = item.bStar - existing.bStar
                val deltaE = sqrt(dL * dL + dA * dA + dB * dB)
                if (deltaE <= ALBUM_LAB_MERGE_DELTA_E) {
                    val newWeight = existing.weight + item.weight
                    existing.lStar = (existing.lStar * existing.weight + item.lStar * item.weight) / newWeight
                    existing.aStar = (existing.aStar * existing.weight + item.aStar * item.weight) / newWeight
                    existing.bStar = (existing.bStar * existing.weight + item.bStar * item.weight) / newWeight
                    existing.weight = newWeight
                    absorbed = true
                    break
                }
            }
            if (!absorbed) {
                merged.add(item)
            }
        }

        val winner = merged.maxByOrNull { it.weight }
            ?: return AlbumBackdropPalette.Default.copy(coverArtId = coverArtId)

        val rawChroma = sqrt(winner.aStar * winner.aStar + winner.bStar * winner.bStar)
        val rawHue = HctColorMath.normalizeHue(Math.toDegrees(atan2(winner.bStar, winner.aStar)))
        val rawTone = winner.lStar.coerceIn(0.0, 100.0)
        val isAchromatic = rawChroma < ALBUM_ACHROMATIC_CHROMA_THRESHOLD

        val refinedChroma = when {
            isAchromatic && rawTone >= 94.0 -> 0.0
            isAchromatic && rawTone <= 10.0 -> 0.0
            isAchromatic -> rawChroma.coerceAtMost(2.5)
            rawChroma <= ALBUM_CHROMA_KNEE -> rawChroma
            else -> (ALBUM_CHROMA_KNEE + (rawChroma - ALBUM_CHROMA_KNEE) * 0.25)
                .coerceAtMost(ALBUM_CHROMA_MAX)
        }

        // Preserve pure white / pastel / mid-tone chromatic / deep dark grounds faithfully.
        val refinedTone = when {
            isAchromatic && rawTone >= 94.0 -> (rawTone + 1.5).coerceAtMost(100.0)
            isAchromatic && rawTone <= 10.0 -> rawTone.coerceIn(3.5, 10.0)
            else -> rawTone
        }

        val backgroundColor = HctColorMath.hctToColor(hue = rawHue, chroma = refinedChroma, tone = refinedTone)
        val finalHct = HctColorMath.argbToHct(backgroundColor.toArgb())
        val isLightBackdrop = isLightAlbumBackdrop(
            backgroundColor = backgroundColor,
            tone = finalHct.tone,
        )

        val accentLight = if (isAchromatic) {
            AmLightColors.brandPrimary
        } else {
            HctColorMath.hctToColor(
                hue = rawHue,
                chroma = rawChroma.coerceIn(36.0, 68.0),
                tone = rawTone.coerceIn(DETAIL_LIGHT_TONE_MIN, DETAIL_LIGHT_TONE_MAX),
            )
        }
        val accentDark = if (isAchromatic) {
            AmDarkColors.brandPrimary
        } else {
            HctColorMath.hctToColor(
                hue = rawHue,
                chroma = rawChroma.coerceIn(36.0, 68.0),
                tone = rawTone.coerceIn(DETAIL_DARK_TONE_MIN, DETAIL_DARK_TONE_MAX),
            )
        }

        return AlbumBackdropPalette(
            coverArtId = coverArtId,
            backgroundColor = backgroundColor,
            isLightBackdrop = isLightBackdrop,
            isAchromatic = isAchromatic,
            tone = finalHct.tone.toFloat(),
            accentColorLight = accentLight,
            accentColorDark = accentDark,
        )
    }

    /**
     * Theme-invariant Artist Detail lower-portrait & surround-weighted solid color extractor.
     */
    internal fun computeArtistBackdropPalette(
        artworkKey: String,
        pixels: IntArray,
        width: Int,
        height: Int,
    ): ArtistBackdropPalette {
        if (pixels.isEmpty()) {
            return ArtistBackdropPalette.Default.copy(artworkKey = artworkKey)
        }

        val effectiveW = if (width > 0 && height > 0 && width * height == pixels.size) {
            width
        } else {
            inferSquareDimension(pixels.size)
        }
        val effectiveH = if (width > 0 && height > 0 && width * height == pixels.size) {
            height
        } else {
            inferHeight(pixels.size, effectiveW)
        }
        val denomW = (effectiveW - 1).coerceAtLeast(1).toDouble()
        val denomH = (effectiveH - 1).coerceAtLeast(1).toDouble()

        val scratch = acquireHistogramScratch()
        val topBins: List<MutableLabCluster>
        try {
            var totalWeight = 0.0
            for (idx in pixels.indices) {
                val argb = pixels[idx]
                val alpha = (argb ushr 24) and 0xFF
                if (alpha < 128) continue

                val x = idx % effectiveW
                val y = (idx / effectiveW).coerceAtMost(effectiveH - 1)
                val nx = x / denomW
                val ny = y / denomH
                val isSideSurround = nx <= 0.22 || nx >= 0.78
                val spatialWeight = when {
                    ny >= 0.72 -> ARTIST_BOTTOM_SEAM_WEIGHT
                    ny >= 0.55 -> ARTIST_LOWER_BAND_WEIGHT
                    ny >= 0.15 && isSideSurround -> ARTIST_SIDE_SURROUND_WEIGHT
                    ny < 0.15 -> ARTIST_TOP_STRIP_WEIGHT
                    else -> ARTIST_CENTER_PORTRAIT_WEIGHT
                }

                val r = (argb ushr 16) and 0xFF
                val g = (argb ushr 8) and 0xFF
                val b = argb and 0xFF
                val bin = ((r ushr 3) shl 10) or ((g ushr 3) shl 5) or (b ushr 3)
                scratch.addWeighted(bin, spatialWeight, r, g, b)
                totalWeight += spatialWeight
            }

            if (totalWeight <= 1e-6) {
                return ArtistBackdropPalette.Default.copy(artworkKey = artworkKey)
            }

            val topCount = scratch.selectTopWeightedSlots(ARTIST_MAX_QUANTIZED_BINS)
            topBins = ArrayList(topCount)
            for (i in 0 until topCount) {
                val slot = scratch.topSlots[i]
                val w = scratch.weights[slot]
                val avgR = (scratch.sumR[slot] / w).coerceIn(0.0, 255.0)
                val avgG = (scratch.sumG[slot] / w).coerceIn(0.0, 255.0)
                val avgB = (scratch.sumB[slot] / w).coerceIn(0.0, 255.0)
                val lab = HctColorMath.rgbToLab(avgR, avgG, avgB)
                topBins.add(
                    MutableLabCluster(
                        weight = w,
                        lStar = lab.lStar,
                        aStar = lab.aStar,
                        bStar = lab.bStar,
                    ),
                )
            }
        } finally {
            scratch.release()
        }

        val merged = ArrayList<MutableLabCluster>(topBins.size)
        for (item in topBins) {
            var absorbed = false
            for (existing in merged) {
                val dL = item.lStar - existing.lStar
                val dA = item.aStar - existing.aStar
                val dB = item.bStar - existing.bStar
                val deltaE = sqrt(dL * dL + dA * dA + dB * dB)
                if (deltaE <= ARTIST_LAB_MERGE_DELTA_E) {
                    val newWeight = existing.weight + item.weight
                    existing.lStar = (existing.lStar * existing.weight + item.lStar * item.weight) / newWeight
                    existing.aStar = (existing.aStar * existing.weight + item.aStar * item.weight) / newWeight
                    existing.bStar = (existing.bStar * existing.weight + item.bStar * item.weight) / newWeight
                    existing.weight = newWeight
                    absorbed = true
                    break
                }
            }
            if (!absorbed) {
                merged.add(item)
            }
        }

        val totalMergedWeight = merged.sumOf { it.weight }.coerceAtLeast(1e-6)
        val winner = merged.maxByOrNull { cluster ->
            val share = cluster.weight / totalMergedWeight
            val chroma = sqrt(cluster.aStar * cluster.aStar + cluster.bStar * cluster.bStar)
            val tone = cluster.lStar.coerceIn(0.0, 100.0)
            val chromaBoost = 1.0 + 0.35 * (chroma / 24.0).coerceIn(0.0, 1.0)
            val extremePenalty = if (
                chroma < ARTIST_ACHROMATIC_CHROMA_THRESHOLD &&
                (tone < 7.0 || tone > 95.0)
            ) {
                0.65
            } else {
                1.0
            }
            share * chromaBoost * extremePenalty
        } ?: return ArtistBackdropPalette.Default.copy(artworkKey = artworkKey)

        val rawChroma = sqrt(winner.aStar * winner.aStar + winner.bStar * winner.bStar)
        val rawHue = HctColorMath.normalizeHue(Math.toDegrees(atan2(winner.bStar, winner.aStar)))
        val rawTone = winner.lStar.coerceIn(0.0, 100.0)
        val isAchromatic = rawChroma < ARTIST_ACHROMATIC_CHROMA_THRESHOLD

        val refinedChroma = when {
            isAchromatic -> rawChroma.coerceAtMost(2.5)
            rawChroma <= ARTIST_CHROMA_KNEE -> rawChroma
            else -> (ARTIST_CHROMA_KNEE + (rawChroma - ARTIST_CHROMA_KNEE) * 0.25)
                .coerceAtMost(ARTIST_CHROMA_MAX)
        }

        // Map portrait lightness smoothly into a muted low-mid editorial band [18.0, 39.8] so dark
        // portraits stay moody, sage/olive studio portraits land near L* 32..39, and bright/white
        // portraits stay rich while guaranteeing WCAG >= 6.3:1 vs #FFFFFF (and >= 4.6:1 inside
        // +12% translucent cards).
        val refinedTone = when {
            rawTone <= 18.0 -> ARTIST_TONE_MIN + (rawTone / 18.0) * 6.0
            rawTone <= 42.0 -> 24.0 + ((rawTone - 18.0) / 24.0) * 14.5
            else -> 38.5 + ((rawTone - 42.0) / 58.0) * (ARTIST_TONE_MAX - 38.5)
        }.coerceIn(ARTIST_TONE_MIN, ARTIST_TONE_MAX)

        val backgroundColor = HctColorMath.hctToColor(hue = rawHue, chroma = refinedChroma, tone = refinedTone)
        val finalHct = HctColorMath.argbToHct(backgroundColor.toArgb())

        return ArtistBackdropPalette(
            artworkKey = artworkKey,
            backgroundColor = backgroundColor,
            isAchromatic = isAchromatic,
            tone = finalHct.tone.toFloat(),
            accentColorDark = AmDarkColors.brandPrimary,
        )
    }

    /**
     * Theme-aware Now Playing multi-color fluid gradient extractor.
     */
    internal fun computeNowPlayingPalette(
        coverArtId: String,
        pixels: IntArray,
        width: Int,
        height: Int,
        isDarkTheme: Boolean,
        isOledMode: Boolean,
    ): ArtworkPalette {
        val effectiveDark = isDarkTheme || isOledMode
        if (pixels.isEmpty()) {
            return defaultPalette(isDarkTheme = effectiveDark, isOledMode = isOledMode)
                .copy(
                    coverArtId = coverArtId,
                    albumBackdrop = AlbumBackdropPalette.Default.copy(coverArtId = coverArtId),
                )
        }

        // Compute the theme-invariant album solid backdrop snapshot alongside the Now Playing
        // palette (without touching albumBackdropCache so the two LRU caches stay strictly isolated).
        val albumBackdrop = computeAlbumBackdropPalette(
            coverArtId = coverArtId,
            pixels = pixels,
            width = width,
            height = height,
        )

        // 1. 5-bit/channel quantized histogram (max 32768 bins), filtering near-transparent pixels
        val scratch = acquireHistogramScratch()
        val clusters: List<QuantizedCluster>
        try {
            var validPixels = 0
            for (argb in pixels) {
                val alpha = (argb ushr 24) and 0xFF
                if (alpha < 128) continue
                val r = (argb ushr 16) and 0xFF
                val g = (argb ushr 8) and 0xFF
                val b = argb and 0xFF
                val bin = ((r ushr 3) shl 10) or ((g ushr 3) shl 5) or (b ushr 3)
                scratch.addCount(bin, r, g, b)
                validPixels++
            }

            if (validPixels == 0) {
                return defaultPalette(isDarkTheme = effectiveDark, isOledMode = isOledMode)
                    .copy(
                        coverArtId = coverArtId,
                        albumBackdrop = albumBackdrop,
                    )
            }

            // 2. Keep top 32 representative clusters
            val topCount = scratch.selectTopCountSlots(MAX_QUANTIZED_COLORS)
            val validPixelsDouble = validPixels.toDouble()
            clusters = ArrayList(topCount)
            for (i in 0 until topCount) {
                val slot = scratch.topSlots[i]
                val count = scratch.counts[slot]
                val avgR = (scratch.sumRL[slot] / count).toInt().coerceIn(0, 255)
                val avgG = (scratch.sumGL[slot] / count).toInt().coerceIn(0, 255)
                val avgB = (scratch.sumBL[slot] / count).toInt().coerceIn(0, 255)
                val argb = (0xFF shl 24) or (avgR shl 16) or (avgG shl 8) or avgB
                val hct = HctColorMath.argbToHct(argb)
                clusters.add(
                    QuantizedCluster(
                        hct = hct,
                        weight = count.toDouble() / validPixelsDouble,
                    ),
                )
            }
        } finally {
            scratch.release()
        }

        val maxChroma = clusters.maxOfOrNull { it.hct.chroma } ?: 0.0
        val isAchromatic = maxChroma < ACHROMATIC_CHROMA_THRESHOLD

        val toneMin = when {
            isOledMode -> OLED_FLUID_TONE_MIN
            effectiveDark -> DARK_FLUID_TONE_MIN
            else -> LIGHT_FLUID_TONE_MIN
        }
        val toneMax = when {
            isOledMode -> OLED_FLUID_TONE_MAX
            effectiveDark -> DARK_FLUID_TONE_MAX
            else -> LIGHT_FLUID_TONE_MAX
        }
        val chromaMax = when {
            isOledMode -> OLED_FLUID_CHROMA_MAX
            effectiveDark -> DARK_FLUID_CHROMA_MAX
            else -> LIGHT_FLUID_CHROMA_MAX
        }

        if (isAchromatic) {
            val meanTone = clusters.sumOf { it.hct.tone * it.weight }.coerceIn(0.0, 100.0)
            val baseTone = (toneMin + (meanTone / 100.0) * (toneMax - toneMin))
                .coerceIn(toneMin, toneMax)
            val offsets = when {
                isOledMode -> doubleArrayOf(2.0, -1.0, -3.5, -5.0)
                effectiveDark -> doubleArrayOf(2.5, -1.5, -4.5, -6.5)
                else -> doubleArrayOf(2.0, -0.5, -3.5, -6.0)
            }
            val chromas = doubleArrayOf(4.5, 6.0, 3.5, 5.0)
            val anchorTones = DoubleArray(4) { idx ->
                (baseTone + offsets[idx]).coerceIn(toneMin, toneMax)
            }
            val rawToneWeights = DoubleArray(4)
            for (cluster in clusters) {
                val mappedClusterTone = (toneMin + (cluster.hct.tone / 100.0) * (toneMax - toneMin))
                    .coerceIn(toneMin, toneMax)
                var bestIdx = 0
                var bestDist = Double.MAX_VALUE
                for (idx in 0 until 4) {
                    val dist = abs(mappedClusterTone - anchorTones[idx])
                    if (dist < bestDist) {
                        bestDist = dist
                        bestIdx = idx
                    }
                }
                rawToneWeights[bestIdx] += cluster.weight
            }

            val orderedIndices = (0 until 4).sortedByDescending { rawToneWeights[it] }
            val anchors = orderedIndices.map { idx ->
                HctColorMath.hctToColor(
                    hue = NEUTRAL_SHADOW_HUE,
                    chroma = chromas[idx],
                    tone = anchorTones[idx],
                )
            }.toImmutableList()
            val fluidWeights = normalizeFluidWeights(
                DoubleArray(4) { pos -> rawToneWeights[orderedIndices[pos]] },
            )

            return ArtworkPalette(
                coverArtId = coverArtId,
                fluidAnchors = anchors,
                artworkShadowColor = HctColorMath.hctToColor(
                    hue = NEUTRAL_SHADOW_HUE,
                    chroma = NEUTRAL_SHADOW_CHROMA,
                    tone = NEUTRAL_SHADOW_TONE,
                ),
                detailAccentColorLight = AmLightColors.brandPrimary,
                detailAccentColorDark = AmDarkColors.brandPrimary,
                isAchromatic = true,
                isOledMode = isOledMode,
                fluidWeights = fluidWeights,
                isDarkTheme = effectiveDark,
                albumBackdrop = albumBackdrop,
            ).also { if (DiagnosticsGate.isEnabled(DiagnosticsGate.BIT_ARTWORK_FLUID)) ArtworkDiagnosticsBridge.recordPaletteComputed(coverArtId, it.fluidAnchors.firstOrNull()?.toArgb() ?: 0, it.isAchromatic) }
        }

        // 3. Score chromatic clusters by hue-neighborhood area + chroma vitality so both dominant
        // ground hues and key secondary atmosphere hues (e.g., Dreamer green + warm rose, Jay warm
        // umber-taupe + deep cool slate) are reliably captured.
        val hueHistogram = DoubleArray(360)
        for (c in clusters) {
            val hIdx = c.hct.hue.roundToInt().mod(360)
            hueHistogram[hIdx] += c.weight
        }

        val chromaticCandidates = clusters.filter { it.hct.chroma >= PLAYER_SEED_CHROMA_MIN }
            .ifEmpty { clusters.filter { it.hct.chroma >= ACHROMATIC_CHROMA_THRESHOLD } }

        val scored = chromaticCandidates.sortedByDescending { c ->
            val hCenter = c.hct.hue.roundToInt().mod(360)
            var excitedProportion = 0.0
            for (delta in -15..15) {
                excitedProportion += hueHistogram[(hCenter + delta).mod(360)]
            }
            val chromaFactor = (c.hct.chroma / 44.0).coerceIn(0.30, 1.80)
            excitedProportion * 0.72 + chromaFactor * 0.28
        }

        val vividPrimary = clusters.maxByOrNull { it.weight * it.hct.chroma } ?: scored.first()

        // Pick up to 4 hue-diverse seeds (>= 18 deg separation)
        val selectedSeeds = ArrayList<QuantizedCluster>(4)
        for (candidate in scored) {
            if (selectedSeeds.size >= 4) break
            val isDiverse = selectedSeeds.all { existing ->
                HctColorMath.hueDistance(existing.hct.hue, candidate.hct.hue) >= 18.0
            }
            if (isDiverse) {
                selectedSeeds.add(candidate)
            }
        }
        val realSeedCount = selectedSeeds.size.coerceAtLeast(1)
        val anchorSeed = selectedSeeds.firstOrNull() ?: vividPrimary
        if (selectedSeeds.isEmpty()) {
            selectedSeeds.add(anchorSeed)
        }

        // Synthesize harmonious bridge/companion slots when < 4 distinct cover hues exist, avoiding
        // dead-gray sRGB cancellation between contrasting dual-color pairs (e.g. pink + green).
        if (selectedSeeds.size == 2) {
            val s0 = selectedSeeds[0]
            val s1 = selectedSeeds[1]
            val dist = HctColorMath.hueDistance(s0.hct.hue, s1.hct.hue)
            if (dist <= 135.0) {
                val bridgeHue = HctColorMath.lerpHue(s0.hct.hue, s1.hct.hue, 0.50)
                val bridgeChroma = ((s0.hct.chroma + s1.hct.chroma) * 0.50 * 0.90)
                val bridgeTone = ((s0.hct.tone + s1.hct.tone) * 0.50 * 0.92)
                selectedSeeds.add(
                    QuantizedCluster(
                        hct = HctColor(hue = bridgeHue, chroma = bridgeChroma, tone = bridgeTone),
                        weight = 0.0,
                    ),
                )
                val deepCompanionHue = HctColorMath.lerpHue(s0.hct.hue, s1.hct.hue, 0.22)
                selectedSeeds.add(
                    QuantizedCluster(
                        hct = HctColor(
                            hue = deepCompanionHue,
                            chroma = s0.hct.chroma * 0.88,
                            tone = s0.hct.tone * 0.78,
                        ),
                        weight = 0.0,
                    ),
                )
            } else {
                val warmShift0 = HctColorMath.lerpHue(s0.hct.hue, s1.hct.hue, 0.14)
                val warmShift1 = HctColorMath.lerpHue(s1.hct.hue, s0.hct.hue, 0.14)
                selectedSeeds.add(
                    QuantizedCluster(
                        hct = HctColor(hue = warmShift0, chroma = s0.hct.chroma * 0.90, tone = s0.hct.tone * 0.85),
                        weight = 0.0,
                    ),
                )
                selectedSeeds.add(
                    QuantizedCluster(
                        hct = HctColor(hue = warmShift1, chroma = s1.hct.chroma * 0.90, tone = s1.hct.tone * 0.82),
                        weight = 0.0,
                    ),
                )
            }
        } else {
            val harmoniousHueOffsets = doubleArrayOf(0.0, 15.0, -15.0, 26.0)
            while (selectedSeeds.size < 4) {
                val idx = selectedSeeds.size
                selectedSeeds.add(
                    QuantizedCluster(
                        hct = HctColor(
                            hue = HctColorMath.normalizeHue(anchorSeed.hct.hue + harmoniousHueOffsets[idx]),
                            chroma = anchorSeed.hct.chroma * 0.90,
                            tone = anchorSeed.hct.tone * (1.0 - idx * 0.06),
                        ),
                        weight = 0.0,
                    ),
                )
            }
        }

        // Accumulate real pixel-area weight per genuine seed so fluidAnchors[0] is the dominant hue
        val seedAreaWeights = DoubleArray(4)
        for (cluster in clusters) {
            if (cluster.hct.chroma < PLAYER_SEED_CHROMA_MIN) continue
            var bestIdx = 0
            var bestHueDist = Double.MAX_VALUE
            var bestToneDist = Double.MAX_VALUE
            for (idx in 0 until realSeedCount) {
                val hueDist = HctColorMath.hueDistance(cluster.hct.hue, selectedSeeds[idx].hct.hue)
                val toneDist = abs(cluster.hct.tone - selectedSeeds[idx].hct.tone)
                if (hueDist < bestHueDist - 1e-6 || (abs(hueDist - bestHueDist) <= 1e-6 && toneDist < bestToneDist)) {
                    bestHueDist = hueDist
                    bestToneDist = toneDist
                    bestIdx = idx
                }
            }
            seedAreaWeights[bestIdx] += cluster.weight
        }

        val orderedSeedIndices = (0 until 4).sortedByDescending { seedAreaWeights[it] }
        val orderedSeeds = orderedSeedIndices.map { selectedSeeds[it] }
        val fluidWeights = normalizeFluidWeights(
            DoubleArray(4) { pos -> seedAreaWeights[orderedSeedIndices[pos]] },
        )

        // Global cover chromatic mood factor: low-saturation editorial covers (e.g., Jay) stay
        // understated and refined instead of artificially boosted, while colorful covers keep lush
        // yet controlled atmospheric depth.
        val weightedAvgChroma = clusters.sumOf { it.hct.chroma * it.weight }
        val coverChromaMood = ((weightedAvgChroma - 4.0) / 16.0).coerceIn(0.55, 1.0)

        val anchorToneOffsets = when {
            isOledMode -> doubleArrayOf(1.5, -0.5, -2.5, -4.0)
            effectiveDark -> doubleArrayOf(2.0, -0.5, -3.0, -5.0)
            else -> doubleArrayOf(2.5, 1.0, -3.0, -5.0)
        }

        // 4. Construct 4 atmospheric fluid anchors calibrated per Light / Dark / OLED tier
        val fluidAnchors = orderedSeeds.mapIndexed { pos, seed ->
            val clampedChroma = tameNowPlayingChroma(
                rawChroma = seed.hct.chroma,
                coverChromaMood = coverChromaMood,
                maxChroma = chromaMax,
            )
            val proportionalTone = toneMin + (seed.hct.tone / 100.0).coerceIn(0.0, 1.0) * (toneMax - toneMin)
            val variedTone = (proportionalTone + anchorToneOffsets[pos]).coerceIn(toneMin, toneMax)
            HctColorMath.hctToColor(
                hue = seed.hct.hue,
                chroma = clampedChroma,
                tone = variedTone,
            )
        }.toImmutableList()

        // 5. Ambient shadow color: Hct(H_vivid, max(C, 54.0), 34.0)
        val shadowColor = HctColorMath.hctToColor(
            hue = vividPrimary.hct.hue,
            chroma = max(vividPrimary.hct.chroma, SHADOW_CHROMA_MIN),
            tone = SHADOW_TONE,
        )

        // 6. Detail accent colors (Light T in [32, 46], Dark T in [68, 82])
        val accentChroma = vividPrimary.hct.chroma.coerceIn(42.0, 74.0)
        val detailAccentLight = HctColorMath.hctToColor(
            hue = vividPrimary.hct.hue,
            chroma = accentChroma,
            tone = vividPrimary.hct.tone.coerceIn(DETAIL_LIGHT_TONE_MIN, DETAIL_LIGHT_TONE_MAX),
        )
        val detailAccentDark = HctColorMath.hctToColor(
            hue = vividPrimary.hct.hue,
            chroma = accentChroma,
            tone = vividPrimary.hct.tone.coerceIn(DETAIL_DARK_TONE_MIN, DETAIL_DARK_TONE_MAX),
        )

        return ArtworkPalette(
            coverArtId = coverArtId,
            fluidAnchors = fluidAnchors,
            artworkShadowColor = shadowColor,
            detailAccentColorLight = detailAccentLight,
            detailAccentColorDark = detailAccentDark,
            isAchromatic = false,
            isOledMode = isOledMode,
            fluidWeights = fluidWeights,
            isDarkTheme = effectiveDark,
            albumBackdrop = albumBackdrop,
        ).also { if (DiagnosticsGate.isEnabled(DiagnosticsGate.BIT_ARTWORK_FLUID)) ArtworkDiagnosticsBridge.recordPaletteComputed(coverArtId, it.fluidAnchors.firstOrNull()?.toArgb() ?: 0, it.isAchromatic) }
    }

    /**
     * Soft-knee chroma compression for Now Playing gradients:
     * preserves understated low-chroma covers (e.g., muted beige/navy) naturally while retaining
     * lush chromatic vitality for colorful covers so orbital fluid pools stay vibrant under lyrics
     * without fluorescent glare.
     */
    private fun tameNowPlayingChroma(
        rawChroma: Double,
        coverChromaMood: Double,
        maxChroma: Double,
    ): Double {
        val scaled = rawChroma * coverChromaMood
        val knee = 26.0
        val compressed = if (scaled <= knee) {
            scaled * 0.94
        } else {
            knee * 0.94 + (scaled - knee) * 0.42
        }
        return compressed.coerceIn(FLUID_CHROMA_MIN, maxChroma)
    }

    /**
     * Normalizes 4 raw pixel-area weights into a sum-to-1.0 distribution with a gentle per-anchor
     * floor ([MIN_FLUID_WEIGHT]) so every fluid color contributes cleanly while faithfully
     * preserving dominant-vs-accent area proportions.
     */
    private fun normalizeFluidWeights(rawWeights: DoubleArray): ImmutableList<Float> {
        val total = rawWeights.sumOf { it.coerceAtLeast(0.0) }
        if (total <= 1e-9) return ArtworkPalette.DEFAULT_FLUID_WEIGHTS
        val floor = MIN_FLUID_WEIGHT.toDouble()
        val budget = (1.0 - floor * 4.0).coerceAtLeast(0.0)
        val normalized = FloatArray(4) { idx ->
            (floor + budget * (rawWeights[idx].coerceAtLeast(0.0) / total)).toFloat()
        }
        val sum = normalized.sum()
        normalized[0] = (normalized[0] + (1f - sum)).coerceAtLeast(MIN_FLUID_WEIGHT)
        return normalized.toList().toImmutableList()
    }

    private fun defaultPalette(isDarkTheme: Boolean, isOledMode: Boolean): ArtworkPalette =
        ArtworkPalette.defaultFor(isDarkTheme = isDarkTheme, isOledMode = isOledMode)

    private data class QuantizedCluster(
        val hct: HctColor,
        val weight: Double,
    )

    private class MutableLabCluster(
        var weight: Double,
        var lStar: Double,
        var aStar: Double,
        var bStar: Double,
    )
}
