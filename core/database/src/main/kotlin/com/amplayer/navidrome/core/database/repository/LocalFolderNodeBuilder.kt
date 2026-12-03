package com.amplayer.navidrome.core.database.repository

import com.amplayer.navidrome.core.database.dao.LocalFolderNodeWithCoverRow
import com.amplayer.navidrome.core.database.dao.SongTechFacetRow
import com.amplayer.navidrome.core.database.entity.LocalFolderNodeEntity
import com.amplayer.navidrome.core.model.AudioFormat
import com.amplayer.navidrome.core.model.AudioQualityBadge
import com.amplayer.navidrome.core.model.LocalFolderNodeSummary
import com.amplayer.navidrome.core.model.LocalTechFacets
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.isDsdAudioSource
import com.amplayer.navidrome.core.model.resolveCanonicalCodecLabel
import java.net.URLDecoder
import kotlinx.collections.immutable.toImmutableList

internal object LocalFolderNodeBuilder {

    fun normalizeDirectoryPath(raw: String): String =
        raw.trim()
            .replace('\\', '/')
            .split('/')
            .filter { it.isNotEmpty() && it != "." && it != ".." }
            .joinToString("/")

    fun prefixLikePattern(normalizedPath: String): String {
        if (normalizedPath.isEmpty()) return "%"
        val escaped = buildString(normalizedPath.length + 8) {
            for (ch in normalizedPath) {
                when (ch) {
                    '\\', '%', '_' -> {
                        append('\\')
                        append(ch)
                    }
                    else -> append(ch)
                }
            }
        }
        return "$escaped/%"
    }

    fun buildNodes(
        serverId: String,
        rootId: String,
        rootDisplayName: String,
        rootUri: String,
        songs: List<Song>,
        updatedAtEpochMs: Long,
    ): List<LocalFolderNodeEntity> {
        val rootName = rootDisplayName.trim().ifEmpty { extractRootFallbackName(rootUri) }
        val allDirs = LinkedHashSet<String>().apply { add("") }
        val directChildPaths = HashMap<String, LinkedHashSet<String>>()
        val recursiveSongCounts = HashMap<String, Int>()
        val directCoverSongIds = HashMap<String, String>()
        val recursiveCoverSongIds = HashMap<String, String>()
        val directFallbackSongIds = HashMap<String, String>()
        val recursiveFallbackSongIds = HashMap<String, String>()

        val orderedSongs = songs.sortedWith(
            compareBy<Song>(
                { normalizeDirectoryPath(it.relativeDirectoryPath).lowercase() },
                { it.discNumber },
                { it.trackNumber ?: Int.MAX_VALUE },
                { it.fileName.lowercase() },
                { it.title.lowercase() },
                { it.id },
            ),
        )

        for (song in orderedSongs) {
            val dir = normalizeDirectoryPath(song.relativeDirectoryPath)
            allDirs += dir

            var cursor = dir
            while (cursor.isNotEmpty()) {
                val parent = cursor.substringBeforeLast('/', missingDelimiterValue = "")
                allDirs += parent
                directChildPaths.getOrPut(parent) { LinkedHashSet() }.add(cursor)
                cursor = parent
            }

            val hasCover = !song.coverArtId.isNullOrBlank()
            if (hasCover) {
                directCoverSongIds.putIfAbsent(dir, song.id)
            }
            directFallbackSongIds.putIfAbsent(dir, song.id)

            var ancestor = dir
            while (true) {
                recursiveSongCounts[ancestor] = (recursiveSongCounts[ancestor] ?: 0) + 1
                if (hasCover) {
                    recursiveCoverSongIds.putIfAbsent(ancestor, song.id)
                }
                recursiveFallbackSongIds.putIfAbsent(ancestor, song.id)
                if (ancestor.isEmpty()) break
                ancestor = ancestor.substringBeforeLast('/', missingDelimiterValue = "")
            }
        }

        return allDirs.map { dir ->
            val parentPath = if (dir.isEmpty()) {
                LocalFolderNodeEntity.ROOT_PARENT_PATH
            } else {
                dir.substringBeforeLast('/', missingDelimiterValue = "")
            }
            val name = if (dir.isEmpty()) {
                rootName
            } else {
                dir.substringAfterLast('/')
            }
            val coverSongId = directCoverSongIds[dir]
                ?: recursiveCoverSongIds[dir]
                ?: directFallbackSongIds[dir]
                ?: recursiveFallbackSongIds[dir]
            LocalFolderNodeEntity(
                serverId = serverId,
                rootId = rootId,
                relativePath = dir,
                parentPath = parentPath,
                name = name,
                songCount = recursiveSongCounts[dir] ?: 0,
                subfolderCount = directChildPaths[dir]?.size ?: 0,
                coverSongId = coverSongId,
                updatedAtEpochMs = updatedAtEpochMs,
            )
        }
    }

    fun buildTechFacets(rows: List<SongTechFacetRow>): LocalTechFacets {
        if (rows.isEmpty()) return LocalTechFacets()
        val codecs = LinkedHashSet<String>()
        val sampleRates = sortedSetOf<Int>()
        val bitDepths = sortedSetOf<Int>()
        val channels = sortedSetOf<Int>()
        var hasLossless = false
        var hasHiRes = false

        for (row in rows) {
            val format = AudioFormat.fromSuffixOrMime(row.suffix, row.contentType)
            val lossless = format.isLossless || AudioFormat.isAdditionalLossless(row.suffix, row.contentType)
            if (lossless) hasLossless = true
            val isDsd = isDsdAudioSource(row.suffix, row.contentType)
            val hiRes = row.isHiRes ||
                (isDsd && (row.samplingRateHz ?: 0) > 0) ||
                (lossless &&
                    (row.samplingRateHz ?: 0) >= AudioQualityBadge.HI_RES_MIN_SAMPLING_RATE_HZ &&
                    (row.bitDepth == null || row.bitDepth >= AudioQualityBadge.HI_RES_MIN_BIT_DEPTH))
            if (hiRes) hasHiRes = true

            resolveCanonicalCodecLabel(row.suffix, row.contentType, format)?.let(codecs::add)
            row.samplingRateHz?.takeIf { it > 0 }?.let(sampleRates::add)
            row.bitDepth?.takeIf { it > 0 }?.let(bitDepths::add)
            row.channelCount?.takeIf { it > 0 }?.let(channels::add)
        }

        val sortedCodecs = codecs.sortedWith(
            compareBy<String>(
                { CODEC_PRIORITY.indexOf(it).let { idx -> if (idx >= 0) idx else Int.MAX_VALUE } },
                { it },
            ),
        )
        return LocalTechFacets(
            codecs = sortedCodecs.toImmutableList(),
            sampleRatesHz = sampleRates.toImmutableList(),
            bitDepths = bitDepths.toImmutableList(),
            channelCounts = channels.toImmutableList(),
            hasLossless = hasLossless,
            hasHiRes = hasHiRes,
        )
    }

    private fun extractRootFallbackName(folderUri: String): String {
        val decoded = runCatching { URLDecoder.decode(folderUri, "UTF-8") }.getOrDefault(folderUri)
        val leaf = decoded
            .substringAfterLast(':')
            .trimEnd('/')
            .substringAfterLast('/')
            .trim()
        return leaf.ifEmpty { "本地目录" }
    }

    private val CODEC_PRIORITY = listOf(
        "FLAC",
        "ALAC",
        "WAV",
        "AIFF",
        "DSD",
        "APE",
        "WV",
        "AAC",
        "OPUS",
        "OGG",
        "MP3",
    )
}

internal fun LocalFolderNodeWithCoverRow.toSummary(): LocalFolderNodeSummary = LocalFolderNodeSummary(
    rootId = rootId,
    relativePath = relativePath,
    parentPath = parentPath,
    name = name,
    songCount = songCount,
    subfolderCount = subfolderCount,
    coverSongId = coverSongId,
    coverArtId = coverArtId,
    updatedAtEpochMs = updatedAtEpochMs,
)
