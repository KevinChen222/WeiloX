package com.amplayer.navidrome.core.pluginruntime.adapter

import java.util.Locale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/**
 * Defensive parser for album and track editorial/commercial metadata from plugin JSON payloads.
 *
 * Enforces:
 * - Tri-state Explicit parsing (`true` / `false` / `null`) across boolean, numeric, and string fields.
 * - Multi-alias description / editorialNotes extraction preserving natural paragraphs without
 *   ever surfacing raw JSON object/array dumps or sentinel `"null"`/`"undefined"` literals.
 * - Verbatim multiline copyright extraction (including `pLine` + `cLine`) without inventing years,
 *   `℗`/`©` symbols, or owner names.
 * - Deduplicated record label extraction that excludes entries identical to copyright lines.
 */
internal object PluginAlbumMetadataParser {

    private val WHITESPACE_RUN_REGEX = Regex("\\s+")
    private val JSON_DUMP_CHECKER = Json { isLenient = false }

    /**
     * Parses tri-state explicit content rating:
     * - `isExplicit` / `explicit`: boolean, numeric `1`/`0`, or string `"true"`/`"false"`/`"1"`/`"0"`
     * - `explicitStatus`: `"explicit"` -> `true`; `"clean"` / `"notExplicit"` / `"none"` -> `false`
     * - `contentRating`: `"explicit"` -> `true`; `"clean"` -> `false`
     * Returns `null` when absent or unrecognized.
     */
    fun parseExplicitTriState(raw: JsonObject): Boolean? {
        parseFlexibleBoolean(raw["isExplicit"])?.let { return it }
        parseFlexibleBoolean(raw["explicit"])?.let { return it }
        parseExplicitStatus(raw["explicitStatus"])?.let { return it }
        parseContentRating(raw["contentRating"])?.let { return it }
        return null
    }

    /**
     * Extracts album description/editorial notes preserving natural paragraph breaks.
     * Priority: `description` -> `editorialNotes` (string or `{ standard, short }`) ->
     * `notes` -> `comment` -> `summary` -> `intro` -> `desc`.
     */
    fun parseDescription(raw: JsonObject): String? {
        extractSafeMultilineText(raw["description"])?.let { return it }
        extractEditorialNotes(raw["editorialNotes"])?.let { return it }
        extractSafeMultilineText(raw["notes"])?.let { return it }
        extractSafeMultilineText(raw["comment"])?.let { return it }
        extractSafeMultilineText(raw["summary"])?.let { return it }
        extractSafeMultilineText(raw["intro"])?.let { return it }
        extractSafeMultilineText(raw["desc"])?.let { return it }
        return null
    }

    /**
     * Extracts verbatim copyright text without synthesizing years, symbols, or owners.
     * Priority: `copyright` -> `copyrightText` -> `pLine` + `cLine` (joined by newline if both present).
     */
    fun parseCopyright(raw: JsonObject): String? {
        extractSafeMultilineText(raw["copyright"])?.let { return it }
        extractSafeMultilineText(raw["copyrightText"])?.let { return it }
        val pLine = extractSafeMultilineText(raw["pLine"])
        val cLine = extractSafeMultilineText(raw["cLine"])
        return when {
            pLine != null && cLine != null -> {
                if (normalizeForComparison(pLine) == normalizeForComparison(cLine)) pLine else "$pLine\n$cLine"
            }
            pLine != null -> pLine
            else -> cLine
        }
    }

    /**
     * Extracts record label(s) from `recordLabel` -> `label` -> `recordLabels` -> `company` -> `publisher`.
     * Deduplicates entries case-insensitively and excludes entries identical to [resolvedCopyright]
     * or any of its lines.
     */
    fun parseRecordLabel(raw: JsonObject, resolvedCopyright: String? = null): String? {
        val copyrightDupKeys = buildCopyrightComparisonKeys(resolvedCopyright)
        for (key in RECORD_LABEL_KEYS) {
            val entries = extractLabelEntries(raw[key])
            if (entries.isEmpty()) continue
            val seen = LinkedHashSet<String>(entries.size)
            val filtered = ArrayList<String>(entries.size)
            for (entry in entries) {
                val cmp = normalizeForComparison(entry)
                if (cmp.isEmpty() || cmp in copyrightDupKeys) continue
                if (seen.add(cmp)) {
                    filtered.add(entry)
                }
            }
            if (filtered.isNotEmpty()) {
                return filtered.joinToString(", ")
            }
        }
        return null
    }

    /**
     * Extracts release edition / version from `releaseVersion` -> `edition` -> `version`.
     */
    fun parseReleaseVersion(raw: JsonObject): String? {
        extractSafeSingleLineText(raw["releaseVersion"])?.let { return it }
        extractSafeSingleLineText(raw["edition"])?.let { return it }
        extractSafeSingleLineText(raw["version"])?.let { return it }
        return null
    }

    private fun parseFlexibleBoolean(element: JsonElement?): Boolean? {
        if (element == null || element is JsonNull) return null
        val prim = element as? JsonPrimitive ?: return null
        if (!prim.isString) {
            prim.booleanOrNull?.let { return it }
            prim.intOrNull?.let { num ->
                return when (num) {
                    1 -> true
                    0 -> false
                    else -> null
                }
            }
            prim.longOrNull?.let { num ->
                return when (num) {
                    1L -> true
                    0L -> false
                    else -> null
                }
            }
            prim.doubleOrNull?.let { num ->
                return when (num) {
                    1.0 -> true
                    0.0 -> false
                    else -> null
                }
            }
            return null
        }
        return when (prim.contentOrNull?.trim()?.lowercase(Locale.ROOT)) {
            "true", "1" -> true
            "false", "0" -> false
            else -> null
        }
    }

    private fun parseExplicitStatus(element: JsonElement?): Boolean? {
        val prim = element as? JsonPrimitive ?: return null
        if (!prim.isString) return null
        return when (prim.contentOrNull?.trim()?.lowercase(Locale.ROOT)) {
            "explicit" -> true
            "clean", "notexplicit", "not_explicit", "not-explicit", "none" -> false
            else -> null
        }
    }

    private fun parseContentRating(element: JsonElement?): Boolean? {
        val prim = element as? JsonPrimitive ?: return null
        if (!prim.isString) return null
        return when (prim.contentOrNull?.trim()?.lowercase(Locale.ROOT)) {
            "explicit" -> true
            "clean" -> false
            else -> null
        }
    }

    private fun extractEditorialNotes(element: JsonElement?): String? = when (element) {
        is JsonPrimitive -> extractSafeMultilineText(element)
        is JsonObject -> extractSafeMultilineText(element["standard"])
            ?: extractSafeMultilineText(element["short"])
        else -> null
    }

    private fun extractLabelEntries(element: JsonElement?): List<String> {
        if (element == null || element is JsonNull) return emptyList()
        return when (element) {
            is JsonPrimitive -> listOfNotNull(extractSafeSingleLineText(element))
            is JsonObject -> listOfNotNull(extractLabelFromObject(element))
            is JsonArray -> buildList(element.size) {
                for (item in element) {
                    when (item) {
                        is JsonPrimitive -> extractSafeSingleLineText(item)?.let(::add)
                        is JsonObject -> extractLabelFromObject(item)?.let(::add)
                        else -> Unit
                    }
                }
            }
        }
    }

    private fun extractLabelFromObject(obj: JsonObject): String? =
        extractSafeSingleLineText(obj["name"])
            ?: extractSafeSingleLineText(obj["title"])
            ?: extractSafeSingleLineText(obj["label"])
            ?: extractSafeSingleLineText(obj["value"])

    private fun extractSafeMultilineText(element: JsonElement?): String? {
        val prim = element as? JsonPrimitive ?: return null
        if (!prim.isString) return null
        val normalized = prim.contentOrNull
            ?.replace("\r\n", "\n")
            ?.replace('\r', '\n')
            ?.trim()
            ?: return null
        if (normalized.isEmpty()) return null
        val lower = normalized.lowercase(Locale.ROOT)
        if (lower == "null" || lower == "undefined") return null
        if (isRawJsonContainerDump(normalized)) return null
        return normalized
    }

    private fun extractSafeSingleLineText(element: JsonElement?): String? =
        extractSafeMultilineText(element)
            ?.replace(WHITESPACE_RUN_REGEX, " ")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }

    private fun isRawJsonContainerDump(text: String): Boolean {
        val isObjectLike = text.startsWith('{') && text.endsWith('}')
        val isArrayLike = text.startsWith('[') && text.endsWith(']')
        if (!isObjectLike && !isArrayLike) return false
        val parsed = runCatching { JSON_DUMP_CHECKER.parseToJsonElement(text) }.getOrNull() ?: return false
        return parsed is JsonObject || parsed is JsonArray
    }

    private fun buildCopyrightComparisonKeys(copyright: String?): Set<String> {
        if (copyright.isNullOrBlank()) return emptySet()
        val keys = HashSet<String>(4)
        val full = normalizeForComparison(copyright)
        if (full.isNotEmpty()) keys.add(full)
        for (line in copyright.lineSequence()) {
            val normalizedLine = normalizeForComparison(line)
            if (normalizedLine.isNotEmpty()) keys.add(normalizedLine)
        }
        return keys
    }

    private fun normalizeForComparison(raw: String): String =
        raw.trim().replace(WHITESPACE_RUN_REGEX, " ").lowercase(Locale.ROOT)

    private val RECORD_LABEL_KEYS = arrayOf("recordLabel", "label", "recordLabels", "company", "publisher")
}
