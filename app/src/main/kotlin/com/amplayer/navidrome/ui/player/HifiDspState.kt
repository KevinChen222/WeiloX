package com.amplayer.navidrome.ui.player

import androidx.compose.runtime.Immutable
import com.amplayer.navidrome.core.model.AudioDeviceCategory
import com.amplayer.navidrome.core.model.AutoEqImportResult
import com.amplayer.navidrome.core.model.AutoEqParser
import com.amplayer.navidrome.core.model.DspSettings
import com.amplayer.navidrome.core.model.ParametricEqSettings
import com.amplayer.navidrome.core.model.PerDeviceAudioProfile
import com.amplayer.navidrome.core.model.PeqBand
import com.amplayer.navidrome.core.model.PeqFilterType
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

@Immutable
internal data class AutoEqPreviewUiState(
    val rawText: String = "",
    val parsedBandCount: Int = 0,
    val recommendedPreampDb: Double = 0.0,
    val ignoredLines: Int = 0,
    val result: AutoEqImportResult? = null,
) {
    val canApply: Boolean
        get() = parsedBandCount > 0 && result != null
}

internal object HifiDspUiReducer {
    fun previewAutoEq(rawText: String): AutoEqPreviewUiState {
        if (rawText.isBlank()) {
            return AutoEqPreviewUiState(rawText = rawText)
        }
        val parsed = AutoEqParser.parse(rawText)
        return AutoEqPreviewUiState(
            rawText = rawText,
            parsedBandCount = parsed.settings.bands.size,
            recommendedPreampDb = parsed.recommendedPreampDb,
            ignoredLines = parsed.ignoredLines,
            result = parsed,
        )
    }

    fun applyAutoEq(current: DspSettings, preview: AutoEqPreviewUiState): DspSettings {
        val imported = preview.result ?: return current
        if (imported.settings.bands.isEmpty()) return current
        return current.copy(
            parametricEq = imported.settings.copy(
                enabled = true,
                preampDb = imported.recommendedPreampDb.coerceIn(-24.0, 24.0),
            ),
        )
    }

    fun addDefaultPeqBand(current: ParametricEqSettings): ParametricEqSettings {
        if (current.bands.size >= ParametricEqSettings.MAX_BANDS) return current
        val nextFreq = when (current.bands.size) {
            0 -> 60.0
            1 -> 250.0
            2 -> 1_000.0
            3 -> 4_000.0
            4 -> 10_000.0
            else -> (1_000.0 * (1 + (current.bands.size % 8))).coerceIn(20.0, 20_000.0)
        }
        return current.copy(
            enabled = true,
            bands = current.bands + PeqBand(
                type = PeqFilterType.PEAK,
                frequencyHz = nextFreq,
                q = 1.0,
                gainDb = 0.0,
            ),
        )
    }

    fun updatePeqBand(
        current: ParametricEqSettings,
        index: Int,
        transform: (PeqBand) -> PeqBand,
    ): ParametricEqSettings {
        if (index !in current.bands.indices) return current
        val updated = current.bands.toMutableList()
        val candidate = transform(updated[index])
        updated[index] = candidate.copy(
            frequencyHz = candidate.frequencyHz.coerceIn(20.0, 20_000.0),
            q = candidate.q.coerceIn(0.1, 16.0),
            gainDb = candidate.gainDb.coerceIn(-24.0, 24.0),
        )
        return current.copy(bands = updated)
    }

    fun removePeqBand(current: ParametricEqSettings, index: Int): ParametricEqSettings {
        if (index !in current.bands.indices) return current
        val updated = current.bands.toMutableList().apply { removeAt(index) }
        return current.copy(bands = updated)
    }

    fun resolveProfile(
        profiles: Map<AudioDeviceCategory, PerDeviceAudioProfile>,
        category: AudioDeviceCategory,
    ): PerDeviceAudioProfile = profiles[category] ?: PerDeviceAudioProfile(category = category)

    fun formatBalance(balance: Float): String {
        val pct = (balance * 100f).roundToInt()
        return when {
            abs(pct) <= 1 -> "居中"
            pct < 0 -> "L ${-pct}%"
            else -> "R $pct%"
        }
    }

    fun formatFrequency(hz: Double): String = if (hz >= 1_000.0) {
        String.format(Locale.US, "%.2fkHz", hz / 1_000.0)
    } else {
        "${hz.roundToInt()}Hz"
    }
}
