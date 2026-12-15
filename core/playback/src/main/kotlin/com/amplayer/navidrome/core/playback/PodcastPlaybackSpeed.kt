package com.amplayer.navidrome.core.playback

import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.isPodcastEpisode
import com.amplayer.navidrome.core.model.podcastEpisodeMeta
import com.amplayer.navidrome.core.playback.dsp.PlaybackSpeedConfig

internal const val MAX_PER_PODCAST_SPEED_ENTRIES: Int = 128

/**
 * Resolves a stable, server-scoped show key identifying "this podcast" for per-podcast playback
 * speed overrides.
 *
 * Returns `null` for regular music tracks or `null` songs so per-podcast overrides never apply to
 * non-podcast items.
 */
internal fun resolvePodcastSpeedKey(song: Song?): String? {
    if (song == null || !song.isPodcastEpisode) return null
    val meta = song.podcastEpisodeMeta ?: return null
    val serverScope = song.serverId.value
    val showId = meta.podcastId.trim().takeIf { it.isNotEmpty() }
        ?: song.albumId?.trim()?.takeIf { it.isNotEmpty() }
    if (showId != null) {
        return "$serverScope|show:$showId"
    }
    val showTitle = meta.podcastTitle.trim().takeIf { it.isNotEmpty() }
        ?: song.albumTitle?.trim()?.takeIf { it.isNotEmpty() }
    if (showTitle != null) {
        return "$serverScope|title:$showTitle"
    }
    val episodeFallback = meta.episodeId.trim().takeIf { it.isNotEmpty() } ?: song.id.trim()
    return "$serverScope|ep:$episodeFallback"
}

/**
 * Inserts or updates [podcastKey] at the tail of an insertion-ordered map (most recently used)
 * and trims the oldest entries if the map exceeds [maxEntries].
 */
internal fun upsertPerPodcastPlaybackSpeed(
    existing: Map<String, Float>,
    podcastKey: String,
    speed: Float,
    maxEntries: Int = MAX_PER_PODCAST_SPEED_ENTRIES,
): Map<String, Float> {
    val cleanKey = podcastKey.trim()
    if (cleanKey.isEmpty() || maxEntries <= 0) return existing
    val sanitizedSpeed = PlaybackSpeedConfig.sanitizeSpeed(speed)
    val ordered = LinkedHashMap<String, Float>(existing.size + 1)
    for ((key, value) in existing) {
        if (key != cleanKey && key.isNotBlank()) {
            ordered[key] = PlaybackSpeedConfig.sanitizeSpeed(value)
        }
    }
    ordered[cleanKey] = sanitizedSpeed
    while (ordered.size > maxEntries) {
        val oldestKey = ordered.keys.firstOrNull() ?: break
        ordered.remove(oldestKey)
    }
    return ordered
}

/**
 * Pure-Kotlin, dependency-free codec for persisting `perPodcastPlaybackSpeeds` in Preferences
 * DataStore with lossless key escaping and LRU size bounding.
 */
internal object PerPodcastPlaybackSpeedCodec {

    fun encode(
        entries: Map<String, Float>,
        maxEntries: Int = MAX_PER_PODCAST_SPEED_ENTRIES,
    ): String {
        if (entries.isEmpty() || maxEntries <= 0) return ""
        val sanitized = LinkedHashMap<String, Float>()
        for ((key, speed) in entries) {
            val cleanKey = key.trim()
            if (cleanKey.isEmpty() || !speed.isFinite()) continue
            sanitized.remove(cleanKey)
            sanitized[cleanKey] = PlaybackSpeedConfig.sanitizeSpeed(speed)
        }
        while (sanitized.size > maxEntries) {
            val oldestKey = sanitized.keys.firstOrNull() ?: break
            sanitized.remove(oldestKey)
        }
        return sanitized.entries.joinToString("\n") { (key, speed) ->
            "${escapeKey(key)}=$speed"
        }
    }

    fun decode(
        raw: String?,
        maxEntries: Int = MAX_PER_PODCAST_SPEED_ENTRIES,
    ): Map<String, Float> {
        if (raw.isNullOrBlank() || maxEntries <= 0) return emptyMap()
        val result = LinkedHashMap<String, Float>()
        raw.lineSequence().forEach { line ->
            if (line.isBlank()) return@forEach
            val sepIndex = line.indexOf('=')
            if (sepIndex <= 0 || sepIndex >= line.lastIndex) return@forEach
            val rawKey = line.substring(0, sepIndex)
            val rawSpeed = line.substring(sepIndex + 1).trim()
            val decodedKey = unescapeKey(rawKey)?.trim()?.takeIf { it.isNotEmpty() } ?: return@forEach
            val parsedSpeed = rawSpeed.toFloatOrNull()?.takeIf { it.isFinite() } ?: return@forEach
            result.remove(decodedKey)
            result[decodedKey] = PlaybackSpeedConfig.sanitizeSpeed(parsedSpeed)
        }
        while (result.size > maxEntries) {
            val oldestKey = result.keys.firstOrNull() ?: break
            result.remove(oldestKey)
        }
        return result
    }

    private fun escapeKey(key: String): String {
        val sb = StringBuilder(key.length)
        for (ch in key) {
            when (ch) {
                '%' -> sb.append("%25")
                '=' -> sb.append("%3D")
                '\n' -> sb.append("%0A")
                '\r' -> sb.append("%0D")
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun unescapeKey(raw: String): String? {
        val sb = StringBuilder(raw.length)
        var i = 0
        while (i < raw.length) {
            val ch = raw[i]
            if (ch == '%') {
                if (i + 2 >= raw.length) return null
                val code = raw.substring(i + 1, i + 3).toIntOrNull(16) ?: return null
                sb.append(code.toChar())
                i += 3
            } else {
                sb.append(ch)
                i += 1
            }
        }
        return sb.toString()
    }
}
