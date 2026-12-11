package com.amplayer.navidrome.core.source

/**
 * Parsed semantic version representation supporting 1+ numeric segments (e.g. `2.0.32`, `2.1`,
 * `v2.0.32-beta.1+97`) with SemVer 2.0.0 prerelease ordering.
 */
data class PluginSemVer(
    val segments: List<Int>,
    val preRelease: List<String> = emptyList(),
) : Comparable<PluginSemVer> {

    val major: Int get() = segments.getOrElse(0) { 0 }
    val minor: Int get() = segments.getOrElse(1) { 0 }
    val patch: Int get() = segments.getOrElse(2) { 0 }

    override fun compareTo(other: PluginSemVer): Int {
        val maxLen = maxOf(segments.size, other.segments.size)
        for (i in 0 until maxLen) {
            val a = segments.getOrElse(i) { 0 }
            val b = other.segments.getOrElse(i) { 0 }
            if (a != b) return a.compareTo(b)
        }
        val aHasPre = preRelease.isNotEmpty()
        val bHasPre = other.preRelease.isNotEmpty()
        if (!aHasPre && !bHasPre) return 0
        if (!aHasPre) return 1
        if (!bHasPre) return -1

        val minPre = minOf(preRelease.size, other.preRelease.size)
        for (i in 0 until minPre) {
            val aId = preRelease[i]
            val bId = other.preRelease[i]
            if (aId == bId) continue
            val aNum = aId.toLongOrNull()
            val bNum = bId.toLongOrNull()
            return when {
                aNum != null && bNum != null -> aNum.compareTo(bNum)
                aNum != null -> -1
                bNum != null -> 1
                else -> aId.compareTo(bId)
            }
        }
        return preRelease.size.compareTo(other.preRelease.size)
    }
}

/**
 * Pure-JVM semantic version comparator used for plugin `minHostVersion` compatibility gating
 * and remote plugin update availability checks.
 */
object PluginHostVersionComparator {

    /**
     * Parses a semantic version string (optional leading `v`/`V`, ignored `+build` metadata,
     * optional `-prerelease`). Returns `null` if blank or malformed.
     */
    fun parse(raw: String?): PluginSemVer? {
        val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val withoutPrefix = if (trimmed.startsWith('v', ignoreCase = true)) {
            trimmed.substring(1).trim()
        } else {
            trimmed
        }
        if (withoutPrefix.isEmpty()) return null

        val withoutBuild = withoutPrefix.substringBefore('+')
        if (withoutBuild.isEmpty()) return null

        val hyphenIdx = withoutBuild.indexOf('-')
        val corePart = if (hyphenIdx >= 0) withoutBuild.substring(0, hyphenIdx) else withoutBuild
        val prePart = if (hyphenIdx >= 0) withoutBuild.substring(hyphenIdx + 1) else null

        if (corePart.isEmpty()) return null
        val rawSegments = corePart.split('.')
        val segments = ArrayList<Int>(rawSegments.size)
        for (seg in rawSegments) {
            if (seg.isEmpty() || !seg.all { it.isDigit() }) return null
            val parsed = seg.toIntOrNull() ?: return null
            if (parsed < 0) return null
            segments.add(parsed)
        }
        if (segments.isEmpty()) return null

        val preRelease = if (prePart != null) {
            if (prePart.isEmpty()) return null
            val ids = prePart.split('.')
            if (ids.any { it.isEmpty() }) return null
            ids
        } else {
            emptyList()
        }

        return PluginSemVer(segments = segments, preRelease = preRelease)
    }

    /**
     * Compares two version strings semantically. Returns `< 0` if `a < b`, `0` if equal, `> 0` if
     * `a > b`, or `null` if either string cannot be parsed.
     */
    fun compare(a: String?, b: String?): Int? {
        val parsedA = parse(a) ?: return null
        val parsedB = parse(b) ?: return null
        return parsedA.compareTo(parsedB)
    }

    /**
     * Returns `true` when [currentHostVersion] satisfies a plugin's declared [minHostVersion].
     *
     * - Blank/null [minHostVersion] is always compatible.
     * - Unparseable [minHostVersion] fails open (`true`) so malformed metadata does not brick
     *   legacy scripts, whereas an unparseable [currentHostVersion] fails closed (`false`).
     */
    fun isHostCompatible(minHostVersion: String?, currentHostVersion: String): Boolean {
        if (minHostVersion.isNullOrBlank()) return true
        val required = parse(minHostVersion) ?: return true
        val current = parse(currentHostVersion) ?: return false
        return current >= required
    }

    /**
     * Returns `true` when [candidateVersion] represents a newer release than [currentVersion].
     */
    fun isNewerVersion(candidateVersion: String?, currentVersion: String?): Boolean {
        val candidate = candidateVersion?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        val current = currentVersion?.trim()?.takeIf { it.isNotEmpty() } ?: return true
        val cmp = compare(candidate, current)
        return if (cmp != null) cmp > 0 else candidate != current
    }
}
