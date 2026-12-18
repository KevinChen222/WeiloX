package com.amplayer.navidrome.core.playback.stream.sabr

import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.DeviceAudioCapabilities
import com.amplayer.navidrome.core.source.PluginSabrAudioFormat
import com.amplayer.navidrome.core.source.SabrResolutionHints
import java.util.Locale

internal data class SabrSelectedAudioTrack(
    val format: PluginSabrAudioFormat,
    val container: SabrAudioContainer,
    val formatId: SabrFormatId,
    val sampleMimeType: String,
    val effectiveBitrateBps: Int,
) {
    fun buildMediaCapabilities(): SabrMediaCapabilities? {
        val codecId = SabrAudioFormatCapability.audioCodecIdForMimeAndCodecs(
            codecs = format.codecs,
            mimeType = sampleMimeType,
        ) ?: return null
        val isSurround = (format.channels ?: 2) > 2 ||
            sampleMimeType == MimeTypes.AUDIO_E_AC3 ||
            sampleMimeType == MimeTypes.AUDIO_E_AC3_JOC ||
            sampleMimeType == MimeTypes.AUDIO_AC3
        return SabrMediaCapabilities(
            audioFormatCapabilities = listOf(
                SabrAudioFormatCapability(
                    audioCodec = codecId,
                    numChannels = format.channels?.takeIf { it > 0 },
                    maxBitrateBps = effectiveBitrateBps.takeIf { it > 0 },
                    spatialCapabilityBitmask = if (isSurround) 1 else 0,
                ),
            ),
        )
    }

    @UnstableApi
    fun buildManifestFormat(): Format {
        val builder = Format.Builder()
            .setId(format.itag.toString())
            .setContainerMimeType(container.canonicalMime)
            .setSampleMimeType(sampleMimeType)
            .setCodecs(format.codecs.trim().takeIf { it.isNotEmpty() })
            .setAverageBitrate(effectiveBitrateBps.takeIf { it > 0 } ?: Format.NO_VALUE)
            .setPeakBitrate(format.bitrateBps.takeIf { it > 0 } ?: Format.NO_VALUE)
            .setLanguage(format.language?.trim()?.takeIf { it.isNotEmpty() })
        format.sampleRateHz?.takeIf { it > 0 }?.let { builder.setSampleRate(it) }
        format.channels?.takeIf { it > 0 }?.let { builder.setChannelCount(it) }
        return builder.build()
    }
}

/**
 * Pure-JVM selector choosing a single fixed VoD audio track per SABR session from
 * [PluginSabrAudioFormat] candidates, honoring supported containers (`audio/mp4`, `audio/webm`),
 * quality ceiling, `excludeCodecs`, `preferCompatibleAudio`, and device decoder capabilities.
 */
internal object SabrTrackSelector {

    private val SUPPORTED_CONTAINERS: Set<String> = setOf(
        SabrResolutionHints.CONTAINER_AUDIO_MP4,
        SabrResolutionHints.CONTAINER_AUDIO_WEBM,
    )

    private const val LOW_QUALITY_MAX_BPS: Int = 96_000
    private const val STANDARD_QUALITY_MAX_BPS: Int = 160_000

    fun selectTrack(
        candidates: List<PluginSabrAudioFormat>,
        qualityTier: AudioQualityTier = AudioQualityTier.HIGH,
        excludeCodecs: Collection<String> = emptyList(),
        preferCompatibleAudio: Boolean = false,
        supportedContainers: Collection<String> = SabrResolutionHints.DEFAULT_AUDIO_CONTAINERS,
        deviceCapabilities: DeviceAudioCapabilities? = null,
    ): SabrSelectedAudioTrack? {
        if (candidates.isEmpty()) return null

        val allowedContainers = supportedContainers
            .asSequence()
            .mapNotNull(SabrResolutionHints::normalizeContainerMime)
            .filter { it in SUPPORTED_CONTAINERS }
            .toSet()
            .ifEmpty { SUPPORTED_CONTAINERS }

        val excludedNormalized = excludeCodecs
            .asSequence()
            .map { it.trim().lowercase(Locale.ROOT) }
            .filter { it.isNotEmpty() }
            .toSet()

        val eligible = candidates.mapNotNull { candidate ->
            evaluateCandidate(
                candidate = candidate,
                allowedContainers = allowedContainers,
                excludedNormalized = excludedNormalized,
                deviceCapabilities = deviceCapabilities,
            )
        }
        if (eligible.isEmpty()) return null

        val bitrateCeilingBps = when (qualityTier) {
            AudioQualityTier.LOW -> LOW_QUALITY_MAX_BPS
            AudioQualityTier.STANDARD -> STANDARD_QUALITY_MAX_BPS
            AudioQualityTier.HIGH,
            AudioQualityTier.LOSSLESS,
            AudioQualityTier.HI_RES,
            -> null
        }

        // Prefer non-DRC, non-VB, original/default stereo-compatible tracks first, then pick best
        // bitrate under the configured ceiling (or closest above ceiling if all exceed it).
        val pool = selectPreferredPool(eligible, preferCompatibleAudio)

        return if (bitrateCeilingBps != null) {
            val withinCap = pool.filter { it.effectiveBitrateBps <= bitrateCeilingBps }
            if (withinCap.isNotEmpty()) {
                withinCap.maxWithOrNull(trackRankComparator(preferCompatibleAudio))
            } else {
                // Every track exceeds ceiling: pick the lowest bitrate available to respect data cap.
                pool.minWithOrNull(
                    compareBy<SabrSelectedAudioTrack> { it.effectiveBitrateBps }
                        .thenByDescending { compatibilityRank(it, preferCompatibleAudio) }
                        .thenBy { it.format.itag },
                )
            }
        } else {
            pool.maxWithOrNull(trackRankComparator(preferCompatibleAudio))
        }
    }

    internal fun resolveSampleMimeType(container: SabrAudioContainer, codecs: String): String? {
        val cleaned = codecs.trim().lowercase(Locale.ROOT)
        if (cleaned.isEmpty()) return null
        return when {
            cleaned.startsWith("mp4a") || cleaned == "aac" -> MimeTypes.AUDIO_AAC
            cleaned == "opus" || cleaned.startsWith("opus") -> MimeTypes.AUDIO_OPUS
            cleaned == "vorbis" || cleaned.startsWith("vorbis") -> MimeTypes.AUDIO_VORBIS
            cleaned == "flac" || cleaned == "fLaC".lowercase(Locale.ROOT) -> MimeTypes.AUDIO_FLAC
            cleaned == "alac" -> MimeTypes.AUDIO_ALAC
            cleaned.startsWith("ec-3") || cleaned == "eac3" -> MimeTypes.AUDIO_E_AC3
            cleaned.startsWith("ac-3") || cleaned == "ac3" -> MimeTypes.AUDIO_AC3
            container == SabrAudioContainer.MP4 && "mp4a" in cleaned -> MimeTypes.AUDIO_AAC
            container == SabrAudioContainer.WEBM && "opus" in cleaned -> MimeTypes.AUDIO_OPUS
            else -> null
        }
    }

    internal fun isCodecExcluded(
        sampleMimeType: String,
        codecs: String,
        containerMime: String,
        excludedNormalized: Set<String>,
    ): Boolean {
        if (excludedNormalized.isEmpty()) return false
        val lowerSample = sampleMimeType.lowercase(Locale.ROOT)
        val lowerCodecs = codecs.trim().lowercase(Locale.ROOT)
        val lowerContainer = containerMime.lowercase(Locale.ROOT)
        if (lowerSample in excludedNormalized || lowerContainer in excludedNormalized || lowerCodecs in excludedNormalized) {
            return true
        }
        return excludedNormalized.any { ex ->
            when (ex) {
                "audio/mp4a-latm", "aac", "mp4a" -> lowerSample == MimeTypes.AUDIO_AAC || lowerCodecs.startsWith("mp4a")
                "audio/opus", "opus" -> lowerSample == MimeTypes.AUDIO_OPUS || "opus" in lowerCodecs
                "audio/vorbis", "vorbis" -> lowerSample == MimeTypes.AUDIO_VORBIS || "vorbis" in lowerCodecs
                "audio/eac3", "audio/ec-3", "audio/eac3-joc", "ec-3", "eac3" ->
                    lowerSample == MimeTypes.AUDIO_E_AC3 || lowerSample == MimeTypes.AUDIO_E_AC3_JOC
                "audio/ac3", "audio/ac-3", "ac-3", "ac3" -> lowerSample == MimeTypes.AUDIO_AC3
                "audio/flac", "flac" -> lowerSample == MimeTypes.AUDIO_FLAC
                "audio/alac", "alac" -> lowerSample == MimeTypes.AUDIO_ALAC
                else -> false
            }
        }
    }

    private fun evaluateCandidate(
        candidate: PluginSabrAudioFormat,
        allowedContainers: Set<String>,
        excludedNormalized: Set<String>,
        deviceCapabilities: DeviceAudioCapabilities?,
    ): SabrSelectedAudioTrack? {
        val normalizedContainer = SabrResolutionHints.normalizeContainerMime(candidate.mimeType) ?: return null
        if (normalizedContainer !in allowedContainers) return null
        val container = SabrAudioContainer.fromMimeOrCodec(normalizedContainer, candidate.codecs) ?: return null
        val sampleMime = resolveSampleMimeType(container, candidate.codecs) ?: return null

        // Enforce container-codec compatibility.
        if (container == SabrAudioContainer.WEBM &&
            sampleMime != MimeTypes.AUDIO_OPUS &&
            sampleMime != MimeTypes.AUDIO_VORBIS
        ) {
            return null
        }

        if (isCodecExcluded(sampleMime, candidate.codecs, normalizedContainer, excludedNormalized)) {
            return null
        }

        if (deviceCapabilities != null && !isSupportedByDevice(sampleMime, deviceCapabilities)) {
            return null
        }

        val effectiveBitrate = candidate.averageBitrateBps?.takeIf { it > 0 } ?: candidate.bitrateBps
        return SabrSelectedAudioTrack(
            format = candidate,
            container = container,
            formatId = SabrFormatId(
                itag = candidate.itag,
                lastModified = candidate.lastModifiedUint64OrNull(),
                xtags = candidate.xtags,
            ),
            sampleMimeType = sampleMime,
            effectiveBitrateBps = effectiveBitrate,
        )
    }

    private fun isSupportedByDevice(
        sampleMime: String,
        caps: DeviceAudioCapabilities,
    ): Boolean = when (sampleMime) {
        // AAC, Opus, Vorbis, FLAC are universally supported by MediaCodec and/or bundled FFmpeg.
        MimeTypes.AUDIO_AAC,
        MimeTypes.AUDIO_OPUS,
        MimeTypes.AUDIO_VORBIS,
        MimeTypes.AUDIO_FLAC,
        -> true
        MimeTypes.AUDIO_ALAC -> caps.supportsAlac || MimeTypes.AUDIO_ALAC in caps.supportedMimeTypes
        MimeTypes.AUDIO_AC3 -> caps.supportsAc3 || MimeTypes.AUDIO_AC3 in caps.supportedMimeTypes
        MimeTypes.AUDIO_E_AC3 -> caps.supportsEac3 || MimeTypes.AUDIO_E_AC3 in caps.supportedMimeTypes
        MimeTypes.AUDIO_E_AC3_JOC -> caps.supportsDolbyAtmos || MimeTypes.AUDIO_E_AC3_JOC in caps.supportedMimeTypes
        else -> caps.supportedMimeTypes.isEmpty() || sampleMime in caps.supportedMimeTypes
    }

    private fun selectPreferredPool(
        eligible: List<SabrSelectedAudioTrack>,
        preferCompatibleAudio: Boolean,
    ): List<SabrSelectedAudioTrack> {
        var pool = eligible
        // Prefer original or default audio tracks over dubbed/descriptive variants when flagged.
        val originalOrDefault = pool.filter { it.format.isOriginal == true || it.format.isDefault == true }
        if (originalOrDefault.isNotEmpty()) {
            pool = originalOrDefault
        }
        // Prefer standard dynamic range (non-DRC, non-VoiceBoost) tracks unless only DRC/VB exist.
        val nonProcessed = pool.filter { !it.format.isDrc && !it.format.isVb }
        if (nonProcessed.isNotEmpty()) {
            pool = nonProcessed
        }
        if (preferCompatibleAudio) {
            val stereoCompat = pool.filter {
                (it.format.channels ?: 2) <= 2 &&
                    (it.sampleMimeType == MimeTypes.AUDIO_AAC || it.sampleMimeType == MimeTypes.AUDIO_OPUS)
            }
            if (stereoCompat.isNotEmpty()) {
                pool = stereoCompat
            }
        }
        return pool
    }

    private fun trackRankComparator(preferCompatibleAudio: Boolean): Comparator<SabrSelectedAudioTrack> =
        compareBy<SabrSelectedAudioTrack> { compatibilityRank(it, preferCompatibleAudio) }
            .thenBy { perceptualQualityScore(it) }
            .thenBy { it.effectiveBitrateBps }
            .thenBy { it.format.sampleRateHz ?: 0 }
            .thenByDescending { it.format.itag }

    private fun compatibilityRank(track: SabrSelectedAudioTrack, preferCompatibleAudio: Boolean): Int {
        if (!preferCompatibleAudio) return 0
        return when (track.sampleMimeType) {
            MimeTypes.AUDIO_AAC -> 3
            MimeTypes.AUDIO_OPUS -> 2
            else -> 1
        }
    }

    /**
     * Slightly weights Opus efficiency (~1.15x bitrate-equivalent vs AAC-LC) when comparing stereo
     * streams so 160 kbps Opus beats 128 kbps AAC, while 256 kbps AAC still beats 160 kbps Opus.
     */
    private fun perceptualQualityScore(track: SabrSelectedAudioTrack): Long {
        val bps = track.effectiveBitrateBps.toLong()
        return when (track.sampleMimeType) {
            MimeTypes.AUDIO_FLAC, MimeTypes.AUDIO_ALAC -> bps * 2L
            MimeTypes.AUDIO_OPUS -> (bps * 115L) / 100L
            else -> bps
        }
    }
}
