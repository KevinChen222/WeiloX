package com.amplayer.navidrome.update

import java.util.Locale

/**
 * Pure JVM Semantic Version parser and comparator supporting optional `v`/`V` prefixes,
 * standard core version parts (`major.minor.patch[.extra...]`), pre-release suffixes
 * (`alpha`, `beta`, `rc`, numeric & hyphen/dot-separated identifiers), and ignored `+build`
 * metadata.
 *
 * Precedence guarantees:
 * `2.0.64 > 2.0.64-rc.1 > 2.0.64-beta.2 > 2.0.64-beta.1 > 2.0.64-alpha.1 > 2.0.63`
 */
data class SemanticVersion(
    val major: Int,
    val minor: Int,
    val patch: Int,
    val extraCoreParts: List<Int> = emptyList(),
    val prerelease: List<PrereleaseIdentifier> = emptyList(),
    val buildMetadata: String? = null,
    val rawNormalized: String = formatNormalized(major, minor, patch, extraCoreParts, prerelease),
) : Comparable<SemanticVersion> {

    val isPrerelease: Boolean
        get() = prerelease.isNotEmpty()

    fun isNewerThan(other: SemanticVersion): Boolean = this > other

    override fun compareTo(other: SemanticVersion): Int {
        val coreComparison = compareCore(other)
        if (coreComparison != 0) return coreComparison

        val thisPre = this.prerelease
        val otherPre = other.prerelease
        if (thisPre.isEmpty() && otherPre.isEmpty()) return 0
        if (thisPre.isEmpty()) return 1 // Stable release > pre-release with same core
        if (otherPre.isEmpty()) return -1

        val commonLength = minOf(thisPre.size, otherPre.size)
        for (i in 0 until commonLength) {
            val cmp = thisPre[i].compareTo(otherPre[i])
            if (cmp != 0) return cmp
        }
        return thisPre.size.compareTo(otherPre.size)
    }

    private fun compareCore(other: SemanticVersion): Int {
        major.compareTo(other.major).let { if (it != 0) return it }
        minor.compareTo(other.minor).let { if (it != 0) return it }
        patch.compareTo(other.patch).let { if (it != 0) return it }
        val maxExtra = maxOf(extraCoreParts.size, other.extraCoreParts.size)
        for (i in 0 until maxExtra) {
            val a = extraCoreParts.getOrElse(i) { 0 }
            val b = other.extraCoreParts.getOrElse(i) { 0 }
            a.compareTo(b).let { if (it != 0) return it }
        }
        return 0
    }

    override fun toString(): String = rawNormalized

    sealed interface PrereleaseIdentifier : Comparable<PrereleaseIdentifier> {
        data class Numeric(val value: Long) : PrereleaseIdentifier {
            override fun compareTo(other: PrereleaseIdentifier): Int = when (other) {
                is Numeric -> value.compareTo(other.value)
                is Alphanumeric -> -1 // SemVer 2.0.0: numeric < alphanumeric
            }

            override fun toString(): String = value.toString()
        }

        data class Alphanumeric(val value: String) : PrereleaseIdentifier {
            override fun compareTo(other: PrereleaseIdentifier): Int = when (other) {
                is Numeric -> 1
                is Alphanumeric -> value.compareTo(other.value)
            }

            override fun toString(): String = value
        }
    }

    companion object {
        private val TOKEN_SPLIT_REGEX = Regex("[._-]+")
        private val ALPHA_NUM_CHUNK_REGEX = Regex("[a-z]+|[0-9]+")

        fun parse(raw: String?): SemanticVersion? {
            val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val withoutPrefix = when {
                trimmed.startsWith("v", ignoreCase = true) &&
                    trimmed.length > 1 &&
                    trimmed[1].isDigit() -> trimmed.substring(1)
                else -> trimmed
            }

            val plusIndex = withoutPrefix.indexOf('+')
            val buildMetadata = if (plusIndex >= 0) {
                withoutPrefix.substring(plusIndex + 1).trim().takeIf { it.isNotEmpty() }
            } else {
                null
            }
            val beforeBuild = if (plusIndex >= 0) withoutPrefix.substring(0, plusIndex) else withoutPrefix
            if (beforeBuild.isEmpty()) return null

            val hyphenIndex = beforeBuild.indexOf('-')
            val corePart = if (hyphenIndex >= 0) beforeBuild.substring(0, hyphenIndex) else beforeBuild
            val prereleasePart = if (hyphenIndex >= 0) beforeBuild.substring(hyphenIndex + 1) else null

            val coreSegments = corePart.split('.')
            if (coreSegments.size < 2) return null
            val coreNumbers = ArrayList<Int>(coreSegments.size)
            for (segment in coreSegments) {
                if (segment.isEmpty() || !segment.all(Char::isDigit)) return null
                val parsed = segment.toIntOrNull() ?: return null
                if (parsed < 0) return null
                coreNumbers += parsed
            }

            val prereleaseIds = if (prereleasePart != null) {
                if (prereleasePart.isBlank()) return null
                parsePrereleaseIdentifiers(prereleasePart) ?: return null
            } else {
                emptyList()
            }

            val major = coreNumbers[0]
            val minor = coreNumbers[1]
            val patch = coreNumbers.getOrElse(2) { 0 }
            val extra = if (coreNumbers.size > 3) coreNumbers.subList(3, coreNumbers.size).toList() else emptyList()

            return SemanticVersion(
                major = major,
                minor = minor,
                patch = patch,
                extraCoreParts = extra,
                prerelease = prereleaseIds,
                buildMetadata = buildMetadata,
                rawNormalized = beforeBuild,
            )
        }

        private fun parsePrereleaseIdentifiers(rawPrerelease: String): List<PrereleaseIdentifier>? {
            val segments = rawPrerelease.split(TOKEN_SPLIT_REGEX).filter { it.isNotEmpty() }
            if (segments.isEmpty()) return null
            val result = ArrayList<PrereleaseIdentifier>(segments.size)
            for (segment in segments) {
                val lowered = segment.lowercase(Locale.ROOT)
                if (!lowered.all { it.isLetterOrDigit() }) return null
                val numeric = lowered.toLongOrNull()
                if (numeric != null && numeric >= 0L) {
                    result += PrereleaseIdentifier.Numeric(numeric)
                    continue
                }
                // Split adjacent letter/digit transitions (e.g. "beta2" -> ["beta", 2]) so
                // "beta10" > "beta2" and "rc1" aligns with "rc.1".
                val chunks = ALPHA_NUM_CHUNK_REGEX.findAll(lowered).map { it.value }.toList()
                if (chunks.isEmpty()) return null
                for (chunk in chunks) {
                    val chunkNum = chunk.toLongOrNull()
                    if (chunkNum != null && chunkNum >= 0L) {
                        result += PrereleaseIdentifier.Numeric(chunkNum)
                    } else {
                        result += PrereleaseIdentifier.Alphanumeric(chunk)
                    }
                }
            }
            return result
        }

        private fun formatNormalized(
            major: Int,
            minor: Int,
            patch: Int,
            extraCoreParts: List<Int>,
            prerelease: List<PrereleaseIdentifier>,
        ): String {
            val core = buildString {
                append(major).append('.').append(minor).append('.').append(patch)
                for (part in extraCoreParts) {
                    append('.').append(part)
                }
            }
            return if (prerelease.isEmpty()) {
                core
            } else {
                "$core-${prerelease.joinToString(".")}"
            }
        }
    }
}
