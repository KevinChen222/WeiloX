package com.amplayer.navidrome.local

/** A path and, for extended M3U, the optional #EXTINF display hints. */
data class LocalM3uEntry(val reference: String, val title: String? = null, val durationSeconds: Long? = null)

object LocalM3uParser {
    fun parse(text: String): List<LocalM3uEntry> = buildList {
        var title: String? = null
        var durationSeconds: Long? = null
        for (line in text.removePrefix("\uFEFF").lineSequence()) {
            val value = line.trim()
            when {
                value.isEmpty() -> Unit
                value.startsWith("#EXTINF:", ignoreCase = true) -> {
                    val data = value.substringAfter(':')
                    durationSeconds = data.substringBefore(',').trim().toLongOrNull()?.takeIf { it >= 0 }
                    title = data.substringAfter(',', "").trim().ifEmpty { null }
                }
                value.startsWith('#') -> Unit
                else -> {
                    val reference = value.removeSurrounding("\"")
                    if (reference.isNotBlank()) add(LocalM3uEntry(reference, title, durationSeconds))
                    title = null
                    durationSeconds = null
                }
            }
        }
    }

    fun match(
        entries: List<LocalM3uEntry>,
        playlistRelativeDir: String,
        sourceFolderUri: String?,
        audioIndex: LocalAudioPathIndex,
    ): List<LocalAudioFileMetadata> = entries.mapNotNull { entry ->
        audioIndex.match(entry.reference, playlistRelativeDir, sourceFolderUri)
    }
}
