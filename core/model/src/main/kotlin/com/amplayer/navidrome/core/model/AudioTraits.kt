package com.amplayer.navidrome.core.model

import java.util.Locale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/**
 * Pure-JVM normalized audio quality trait summary derived from plugin `qualities`, `qualitys`,
 * `audioTraits`, or explicit trait flags preserved in `sourcePayloadJson`.
 */
data class AudioTraitSummary(
    val hasHiRes: Boolean = false,
    val hasLossless: Boolean = false,
    val hasDolbyAtmos: Boolean = false,
) {
    val hasAny: Boolean
        get() = hasHiRes || hasLossless || hasDolbyAtmos

    companion object {
        val EMPTY = AudioTraitSummary()

        private val PAYLOAD_JSON = Json {
            ignoreUnknownKeys = true
            isLenient = true
        }

        private val TOKEN_SPLIT_REGEX = Regex("""[,;/|]+""")

        private val HI_RES_TOKENS = setOf(
            "hires",
            "hireslossless",
            "highres",
            "highreslossless",
            "highresolution",
            "flac24bit",
            "flac24",
            "alac24bit",
            "alac24",
            "master",
            "dsd",
            "dsf",
            "dff",
        )

        private val LOSSLESS_TOKENS = setOf(
            "lossless",
            "super",
            "flac",
            "alac",
            "wav",
            "wave",
            "aiff",
            "aif",
            "ape",
            "wavpack",
            "wv",
            "sq",
            "cdlossless",
        )

        private val ATMOS_TOKENS = setOf(
            "atmos",
            "dolbyatmos",
            "dolby",
            "spatial",
            "spatialaudio",
            "eac3joc",
            "ec3joc",
            "ac4ims",
            "ac4ajoc",
        )

        private val FAST_PATH_KEYWORDS = arrayOf(
            "audioTraits",
            "qualities",
            "qualitys",
            "dolbyAtmos",
            "isDolbyAtmos",
            "spatialAudio",
            "isSpatialAudio",
            "isLossless",
            "lossless",
            "atmos",
            "\\u",
        )

        fun fromTokens(tokens: Iterable<String>): AudioTraitSummary {
            var hiRes = false
            var lossless = false
            var atmos = false
            for (raw in tokens) {
                val trimmed = raw.trim()
                if (trimmed.isEmpty()) continue
                if (DolbyAtmosCodecMatcher.isDolbyAtmos(codecs = trimmed)) {
                    atmos = true
                    continue
                }
                val compact = compactAlphanumeric(trimmed)
                when {
                    compact in HI_RES_TOKENS -> {
                        hiRes = true
                        lossless = true
                    }
                    compact in LOSSLESS_TOKENS -> {
                        lossless = true
                    }
                    compact in ATMOS_TOKENS -> {
                        atmos = true
                    }
                }
            }
            return if (!hiRes && !lossless && !atmos) {
                EMPTY
            } else {
                AudioTraitSummary(
                    hasHiRes = hiRes,
                    hasLossless = lossless,
                    hasDolbyAtmos = atmos,
                )
            }
        }

        fun fromJsonObject(obj: JsonObject): AudioTraitSummary {
            val tokens = ArrayList<String>(8)
            collectTokens(obj["audioTraits"], tokens)
            collectTokens(obj["qualities"], tokens)
            collectTokens(obj["qualitys"], tokens)

            val parsed = if (tokens.isEmpty()) EMPTY else fromTokens(tokens)
            val flagHiRes = obj.boolFlag("isHiRes") || obj.boolFlag("hiRes")
            val flagLossless = flagHiRes || obj.boolFlag("isLossless") || obj.boolFlag("lossless")
            val flagAtmos = obj.boolFlag("dolbyAtmos") ||
                obj.boolFlag("isDolbyAtmos") ||
                obj.boolFlag("atmos") ||
                obj.boolFlag("spatialAudio") ||
                obj.boolFlag("isSpatialAudio")

            val hiRes = parsed.hasHiRes || flagHiRes
            val lossless = parsed.hasLossless || hiRes || flagLossless
            val atmos = parsed.hasDolbyAtmos || flagAtmos
            return if (!hiRes && !lossless && !atmos) {
                EMPTY
            } else {
                AudioTraitSummary(
                    hasHiRes = hiRes,
                    hasLossless = lossless,
                    hasDolbyAtmos = atmos,
                )
            }
        }

        fun parseFromPayloadJson(sourcePayloadJson: String?): AudioTraitSummary {
            val raw = sourcePayloadJson?.takeIf { it.isNotBlank() } ?: return EMPTY
            if (FAST_PATH_KEYWORDS.none { raw.contains(it, ignoreCase = true) }) {
                return EMPTY
            }
            val obj = try {
                PAYLOAD_JSON.parseToJsonElement(raw) as? JsonObject
            } catch (_: Exception) {
                null
            } ?: return EMPTY
            return fromJsonObject(obj)
        }

        private fun collectTokens(element: JsonElement?, out: MutableList<String>) {
            if (element == null || element is JsonNull) return
            when (element) {
                is JsonPrimitive -> {
                    val content = element.contentOrNull?.trim()?.takeIf { it.isNotEmpty() && it != "null" } ?: return
                    for (part in TOKEN_SPLIT_REGEX.split(content)) {
                        val cleaned = part.trim()
                        if (cleaned.isNotEmpty()) out.add(cleaned)
                    }
                }
                is JsonArray -> {
                    for (item in element) {
                        when (item) {
                            is JsonPrimitive -> collectTokens(item, out)
                            is JsonObject -> {
                                val token = item.strField("quality")
                                    ?: item.strField("type")
                                    ?: item.strField("format")
                                    ?: item.strField("name")
                                    ?: item.strField("id")
                                    ?: item.strField("value")
                                if (token != null) out.add(token)
                            }
                            else -> Unit
                        }
                    }
                }
                is JsonObject -> {
                    val nested = (element["qualities"] as? JsonArray)
                        ?: (element["audioTraits"] as? JsonArray)
                        ?: (element["data"] as? JsonArray)
                    if (nested != null) {
                        collectTokens(nested, out)
                        return
                    }
                    for ((key, value) in element) {
                        if (value is JsonNull) continue
                        if (value is JsonPrimitive && value.booleanOrNull == false) continue
                        val trimmedKey = key.trim()
                        if (trimmedKey.isNotEmpty()) out.add(trimmedKey)
                    }
                }
            }
        }

        private fun JsonObject.strField(key: String): String? =
            (this[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() && it != "null" }

        private fun JsonObject.boolFlag(key: String): Boolean =
            (this[key] as? JsonPrimitive)?.booleanOrNull == true

        private fun compactAlphanumeric(raw: String): String = buildString(raw.length) {
            for (ch in raw) {
                if (ch.isLetterOrDigit()) append(ch.lowercaseChar())
            }
        }
    }
}
