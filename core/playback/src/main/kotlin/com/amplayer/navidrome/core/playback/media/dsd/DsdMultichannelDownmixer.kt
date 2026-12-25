package com.amplayer.navidrome.core.playback.media.dsd

import kotlin.math.abs
import kotlin.math.max

/**
 * Deterministic, zero-allocation multi-channel (`> 2ch`) DSD-to-stereo PCM Float downmixer.
 *
 * Uses normalized ITU-R BS.775 / SACD speaker weights so every source channel (Front, Center,
 * Surround/Back, and LFE) is folded cleanly into stereo without silent channel dropping or
 * full-scale clipping.
 */
internal class DsdMultichannelDownmixer private constructor(
    val sourceChannels: Int,
    private val leftWeights: FloatArray,
    private val rightWeights: FloatArray,
    val layoutLabel: String,
) {
    fun downmixToStereo(channelSamples: FloatArray, outStereo: FloatArray) {
        var left = 0f
        var right = 0f
        for (ch in 0 until sourceChannels) {
            val sample = channelSamples[ch]
            left += sample * leftWeights[ch]
            right += sample * rightWeights[ch]
        }
        outStereo[0] = left.coerceIn(-1f, 1f)
        outStereo[1] = right.coerceIn(-1f, 1f)
    }

    companion object {
        private const val INV_SQRT_2: Float = 0.70710677f
        private const val LFE_WEIGHT: Float = 0.35355338f // -9 dB per side so LFE is preserved without bass overload
        private const val BACK_CENTER_WEIGHT: Float = 0.5f

        private enum class SpeakerRole {
            FL, FR, FC, LFE, BL, BR, BC, UNKNOWN
        }

        fun create(
            sourceChannels: Int,
            dsfChannelType: Int? = null,
            dffSpeakerIds: List<String>? = null,
        ): DsdMultichannelDownmixer {
            require(sourceChannels > 2) { "Downmixer requires >2 channels, got $sourceChannels" }
            val roles = resolveSpeakerRoles(sourceChannels, dsfChannelType, dffSpeakerIds)
            val rawLeft = FloatArray(sourceChannels)
            val rawRight = FloatArray(sourceChannels)

            for (i in 0 until sourceChannels) {
                when (roles[i]) {
                    SpeakerRole.FL -> rawLeft[i] = 1.0f
                    SpeakerRole.FR -> rawRight[i] = 1.0f
                    SpeakerRole.FC -> {
                        rawLeft[i] = INV_SQRT_2
                        rawRight[i] = INV_SQRT_2
                    }
                    SpeakerRole.LFE -> {
                        rawLeft[i] = LFE_WEIGHT
                        rawRight[i] = LFE_WEIGHT
                    }
                    SpeakerRole.BL -> rawLeft[i] = INV_SQRT_2
                    SpeakerRole.BR -> rawRight[i] = INV_SQRT_2
                    SpeakerRole.BC -> {
                        rawLeft[i] = BACK_CENTER_WEIGHT
                        rawRight[i] = BACK_CENTER_WEIGHT
                    }
                    SpeakerRole.UNKNOWN -> {
                        if (i % 2 == 0) {
                            rawLeft[i] = INV_SQRT_2
                        } else {
                            rawRight[i] = INV_SQRT_2
                        }
                    }
                }
            }

            var leftSum = 0f
            var rightSum = 0f
            for (i in 0 until sourceChannels) {
                leftSum += abs(rawLeft[i])
                rightSum += abs(rawRight[i])
            }
            val norm = max(1f, max(leftSum, rightSum))
            for (i in 0 until sourceChannels) {
                rawLeft[i] /= norm
                rawRight[i] /= norm
            }

            val label = resolveLayoutLabel(sourceChannels, dsfChannelType, roles)
            return DsdMultichannelDownmixer(
                sourceChannels = sourceChannels,
                leftWeights = rawLeft,
                rightWeights = rawRight,
                layoutLabel = label,
            )
        }

        private fun resolveSpeakerRoles(
            channels: Int,
            dsfChannelType: Int?,
            dffSpeakerIds: List<String>?,
        ): List<SpeakerRole> {
            if (!dffSpeakerIds.isNullOrEmpty() && dffSpeakerIds.size == channels) {
                val mapped = dffSpeakerIds.map(::mapDffSpeaker)
                if (mapped.any { it != SpeakerRole.UNKNOWN }) {
                    return mapped
                }
            }
            val dsfMapped = when (dsfChannelType) {
                3 -> listOf(SpeakerRole.FL, SpeakerRole.FR, SpeakerRole.FC)
                4 -> listOf(SpeakerRole.FL, SpeakerRole.FR, SpeakerRole.BL, SpeakerRole.BR)
                5 -> listOf(SpeakerRole.FL, SpeakerRole.FR, SpeakerRole.FC, SpeakerRole.BC)
                6 -> listOf(SpeakerRole.FL, SpeakerRole.FR, SpeakerRole.FC, SpeakerRole.BL, SpeakerRole.BR)
                7 -> listOf(
                    SpeakerRole.FL,
                    SpeakerRole.FR,
                    SpeakerRole.FC,
                    SpeakerRole.LFE,
                    SpeakerRole.BL,
                    SpeakerRole.BR,
                )
                else -> null
            }
            if (dsfMapped != null && dsfMapped.size == channels) return dsfMapped

            return when (channels) {
                3 -> listOf(SpeakerRole.FL, SpeakerRole.FR, SpeakerRole.FC)
                4 -> listOf(SpeakerRole.FL, SpeakerRole.FR, SpeakerRole.BL, SpeakerRole.BR)
                5 -> listOf(SpeakerRole.FL, SpeakerRole.FR, SpeakerRole.FC, SpeakerRole.BL, SpeakerRole.BR)
                6 -> listOf(
                    SpeakerRole.FL,
                    SpeakerRole.FR,
                    SpeakerRole.FC,
                    SpeakerRole.LFE,
                    SpeakerRole.BL,
                    SpeakerRole.BR,
                )
                else -> List(channels) { idx ->
                    when (idx) {
                        0 -> SpeakerRole.FL
                        1 -> SpeakerRole.FR
                        2 -> SpeakerRole.FC
                        3 -> SpeakerRole.LFE
                        4 -> SpeakerRole.BL
                        5 -> SpeakerRole.BR
                        else -> SpeakerRole.UNKNOWN
                    }
                }
            }
        }

        private fun mapDffSpeaker(rawId: String): SpeakerRole = when (rawId.uppercase()) {
            "SLFT", "MLFT" -> SpeakerRole.FL
            "SRGT", "MRGT" -> SpeakerRole.FR
            "C   " -> SpeakerRole.FC
            "LFE " -> SpeakerRole.LFE
            "LS  " -> SpeakerRole.BL
            "RS  " -> SpeakerRole.BR
            else -> SpeakerRole.UNKNOWN
        }

        private fun resolveLayoutLabel(
            channels: Int,
            dsfChannelType: Int?,
            roles: List<SpeakerRole>,
        ): String = when {
            channels == 6 && SpeakerRole.LFE in roles -> "5.1"
            channels == 5 && SpeakerRole.FC in roles -> "5.0"
            channels == 4 && dsfChannelType == 4 -> "4.0"
            channels == 4 && SpeakerRole.FC in roles -> "3.0+BC"
            channels == 3 -> "3.0"
            else -> "${channels}ch"
        }
    }
}
