package com.amplayer.navidrome.core.model

import java.util.EnumMap
import java.util.Locale
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList

/**
 * Discography release category derived from OpenSubsonic / MusicBrainz `releaseTypes` tags and
 * guest track appearances (`APPEARS_ON`). Declaration order defines the canonical UI display order.
 */
enum class ArtistReleaseCategory {
    ALBUM,
    EP,
    SINGLE,
    LIVE,
    COMPILATION,
    REMIX,
    MIXTAPE,
    APPEARS_ON,
    OTHER,
}

/**
 * Single non-empty grouped section of an artist's discography.
 */
data class ArtistDiscographySection(
    val category: ArtistReleaseCategory,
    val albums: ImmutableList<Album>,
)

/**
 * Pure JVM grouper that buckets an artist's primary albums and "Appears On" albums into
 * non-overlapping, canonically ordered [ArtistDiscographySection]s.
 */
object ArtistDiscographyGrouper {

    /**
     * Groups [primaryAlbums] by OpenSubsonic / MusicBrainz `releaseTypes` priority and appends
     * deduplicated [appearsOnAlbums] under [ArtistReleaseCategory.APPEARS_ON].
     *
     * When every album in [primaryAlbums] has empty `releaseTypes` (older Subsonic servers or
     * untagged libraries), all primary albums remain grouped under [ArtistReleaseCategory.ALBUM]
     * to avoid degraded categorization, while still appending [ArtistReleaseCategory.APPEARS_ON]
     * if [appearsOnAlbums] is non-empty.
     */
    fun group(
        primaryAlbums: List<Album>,
        appearsOnAlbums: List<Album> = emptyList(),
    ): ImmutableList<ArtistDiscographySection> {
        val dedupedPrimary = primaryAlbums.distinctBy { it.id }
        val primaryIds = dedupedPrimary.mapTo(HashSet(dedupedPrimary.size)) { it.id }
        val dedupedAppearsOn = appearsOnAlbums
            .asSequence()
            .filter { it.id !in primaryIds }
            .distinctBy { it.id }
            .toList()

        if (dedupedPrimary.isEmpty() && dedupedAppearsOn.isEmpty()) {
            return persistentListOf()
        }

        val allPrimaryUntagged = dedupedPrimary.all { album ->
            album.releaseTypes.none { it.isNotBlank() }
        }
        if (allPrimaryUntagged) {
            return buildList {
                if (dedupedPrimary.isNotEmpty()) {
                    add(
                        ArtistDiscographySection(
                            category = ArtistReleaseCategory.ALBUM,
                            albums = dedupedPrimary.toImmutableList(),
                        ),
                    )
                }
                if (dedupedAppearsOn.isNotEmpty()) {
                    add(
                        ArtistDiscographySection(
                            category = ArtistReleaseCategory.APPEARS_ON,
                            albums = dedupedAppearsOn.toImmutableList(),
                        ),
                    )
                }
            }.toImmutableList()
        }

        val buckets = EnumMap<ArtistReleaseCategory, MutableList<Album>>(ArtistReleaseCategory::class.java)
        for (album in dedupedPrimary) {
            val category = classifyReleaseTypes(album.releaseTypes)
            buckets.getOrPut(category, ::ArrayList).add(album)
        }
        if (dedupedAppearsOn.isNotEmpty()) {
            buckets[ArtistReleaseCategory.APPEARS_ON] = dedupedAppearsOn.toMutableList()
        }

        return buildList {
            for (category in ArtistReleaseCategory.entries) {
                val items = buckets[category]
                if (!items.isNullOrEmpty()) {
                    add(
                        ArtistDiscographySection(
                            category = category,
                            albums = items.toImmutableList(),
                        ),
                    )
                }
            }
        }.toImmutableList()
    }

    /**
     * Classifies a single primary album's `releaseTypes` by descending specificity so secondary
     * types (e.g. `["album", "live"]` -> [ArtistReleaseCategory.LIVE]) win without duplicating the
     * album across multiple sections. Empty/blank lists default to [ArtistReleaseCategory.ALBUM],
     * whereas non-empty unrecognized values map to [ArtistReleaseCategory.OTHER].
     */
    fun classifyReleaseTypes(releaseTypes: List<String>): ArtistReleaseCategory {
        val normalizedTokens = releaseTypes
            .asSequence()
            .map { it.trim().lowercase(Locale.ROOT) }
            .filter { it.isNotEmpty() }
            .toSet()

        if (normalizedTokens.isEmpty()) {
            return ArtistReleaseCategory.ALBUM
        }

        return when {
            normalizedTokens.any { it == "live" || it == "live album" } -> ArtistReleaseCategory.LIVE
            normalizedTokens.any { it == "compilation" } -> ArtistReleaseCategory.COMPILATION
            normalizedTokens.any { it == "remix" || it == "remixes" } -> ArtistReleaseCategory.REMIX
            normalizedTokens.any {
                it == "mixtape" || it == "mixtape/street" || it == "mixtape / street"
            } -> ArtistReleaseCategory.MIXTAPE
            normalizedTokens.any { it == "ep" || it == "e.p." } -> ArtistReleaseCategory.EP
            normalizedTokens.any { it == "single" || it == "singles" } -> ArtistReleaseCategory.SINGLE
            normalizedTokens.any {
                it == "album" || it == "studio" || it == "studio album" || it == "lp"
            } -> ArtistReleaseCategory.ALBUM
            else -> ArtistReleaseCategory.OTHER
        }
    }
}

/**
 * Pure JVM sanitizer for HTML-bearing artist biographies from OpenSubsonic (`getArtistInfo2` /
 * Last.fm) and community plugins.
 */
object ArtistBiographySanitizer {

    private val SCRIPT_OR_STYLE_REGEX = Regex(
        """(?is)<(script|style)\b[^>]*>.*?</\1>""",
    )
    private val HTML_COMMENT_REGEX = Regex(
        """(?s)<!--.*?-->""",
    )
    private val LAST_FM_READ_MORE_ANCHOR_REGEX = Regex(
        """(?is)<a\b[^>]*>\s*read\s+more\s+on\s+last\.fm\.?\s*</a>(?:\s*\.)?""",
    )
    private val PARAGRAPH_BREAK_REGEX = Regex(
        """(?is)</p>\s*<p\b[^>]*>""",
    )
    private val LINE_BREAK_TAG_REGEX = Regex(
        """(?is)<(?:br\s*/?|/?p\b[^>]*|/?div\b[^>]*|/li\b[^>]*|/?h[1-6]\b[^>]*)>""",
    )
    private val HTML_TAG_REGEX = Regex(
        """(?s)</?[a-zA-Z][^>]*>""",
    )
    private val HTML_ENTITY_REGEX = Regex(
        """&(#x[0-9a-fA-F]+|#[0-9]+|[a-zA-Z]+);""",
    )
    private val HORIZONTAL_WHITESPACE_REGEX = Regex("""[ \t\u00A0]+""")
    private val EXCESS_NEWLINES_REGEX = Regex("""\n{3,}""")

    /**
     * Removes HTML markup (including Last.fm's trailing `"Read more on Last.fm"` anchor),
     * decodes HTML entities in a single pass, normalizes whitespace and paragraph breaks, and
     * returns `null` if the resulting biography is blank.
     */
    fun sanitize(raw: String?): String? {
        if (raw.isNullOrBlank()) return null

        var text = raw
            .replace("\r\n", "\n")
            .replace("\r", "\n")
        text = SCRIPT_OR_STYLE_REGEX.replace(text, " ")
        text = HTML_COMMENT_REGEX.replace(text, "")
        text = LAST_FM_READ_MORE_ANCHOR_REGEX.replace(text, "")
        text = PARAGRAPH_BREAK_REGEX.replace(text, "\n\n")
        text = LINE_BREAK_TAG_REGEX.replace(text, "\n")
        text = HTML_TAG_REGEX.replace(text, "")
        text = decodeHtmlEntities(text)

        val normalizedLines = text
            .split('\n')
            .map { line ->
                HORIZONTAL_WHITESPACE_REGEX.replace(line, " ").trim()
            }
            .joinToString("\n")
        val collapsed = EXCESS_NEWLINES_REGEX.replace(normalizedLines, "\n\n").trim()
        return collapsed.takeIf { it.isNotEmpty() }
    }

    private fun decodeHtmlEntities(input: String): String {
        if ('&' !in input) return input
        return HTML_ENTITY_REGEX.replace(input) { match ->
            val token = match.groupValues[1]
            when {
                token.startsWith("#x", ignoreCase = true) -> {
                    val codePoint = token.substring(2).toIntOrNull(16)
                    codePointToString(codePoint) ?: match.value
                }
                token.startsWith("#") -> {
                    val codePoint = token.substring(1).toIntOrNull(10)
                    codePointToString(codePoint) ?: match.value
                }
                else -> NAMED_ENTITIES[token.lowercase(Locale.ROOT)] ?: match.value
            }
        }
    }

    private fun codePointToString(codePoint: Int?): String? {
        if (codePoint == null || codePoint <= 0 || !Character.isValidCodePoint(codePoint)) return null
        if (codePoint in 0xD800..0xDFFF) return null
        return String(Character.toChars(codePoint))
    }

    private val NAMED_ENTITIES: Map<String, String> = mapOf(
        "amp" to "&",
        "quot" to "\"",
        "apos" to "'",
        "lt" to "<",
        "gt" to ">",
        "nbsp" to " ",
        "ndash" to "\u2013",
        "mdash" to "\u2014",
        "lsquo" to "\u2018",
        "rsquo" to "\u2019",
        "ldquo" to "\u201C",
        "rdquo" to "\u201D",
        "hellip" to "\u2026",
    )
}
