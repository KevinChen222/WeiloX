package com.amplayer.navidrome.local

import com.amplayer.navidrome.core.model.LocalCuePlaybackPath
import kotlinx.collections.immutable.toImmutableList

data class LocalCueInput(
    /** Stable, unique across watched roots, as for physical audio relative keys. */
    val relativeKey: String,
    val relativeDir: String,
    val sourceFolderUri: String?,
    val sheet: LocalCueSheet,
    val isEmbedded: Boolean = false,
)

class LocalCueExpansion internal constructor(
    val files: List<LocalAudioFileMetadata>,
    private val playbackPathsBySongId: Map<String, String>,
    private val cueSongIdsBySourceKey: Map<String, List<String>>,
) {
    /** The normalizer needs the physical URI for artwork. Attach the clip only after it runs. */
    fun applyPlaybackPaths(built: LocalLibraryBuildResult): LocalLibraryBuildResult {
        if (playbackPathsBySongId.isEmpty()) return built
        return built.copy(songs = built.songs.map { song ->
            playbackPathsBySongId[song.id]?.let { song.copy(path = it) } ?: song
        }.toImmutableList())
    }

    /** IDs for an M3U match against the physical audio index, in source playback order. */
    fun songIdsFor(source: LocalAudioFileMetadata): List<String> =
        cueSongIdsBySourceKey[source.relativeKey] ?: listOf(songId(source.relativeKey))
}

object LocalCueExpander {
    /**
     * Replaces a physical source only after the entire multi-track sheet has resolved and validated.
     * External `.cue` sheets always take priority over embedded FLAC `CUESHEET` blocks.
     */
    fun expand(files: List<LocalAudioFileMetadata>, cueSheets: List<LocalCueInput>): LocalCueExpansion {
        if (cueSheets.isEmpty()) return LocalCueExpansion(files, emptyMap(), emptyMap())
        val index = LocalAudioPathIndex(files)
        val virtual = mutableListOf<LocalAudioFileMetadata>()
        val claimedFiles = mutableSetOf<String>()
        val claimedSheets = mutableSetOf<String>()
        val playbackPaths = mutableMapOf<String, String>()
        val idsBySourceKey = mutableMapOf<String, MutableList<String>>()

        for (cue in cueSheets.sortedWith(compareBy<LocalCueInput>({ it.isEmbedded }, { it.relativeKey }))) {
            if (cue.relativeKey in claimedSheets) continue
            val sources = resolveSources(cue, index) ?: continue
            if (sources.any { it.audio.uriString in claimedFiles }) continue
            val first = sources.first().audio
            val cueName = cue.relativeKey.substringAfterLast('/').substringBeforeLast('.')
            val album = LocalAudioTagParser.sanitizeAlbumTag(cue.sheet.title)
                ?: LocalAudioTagParser.sanitizeAlbumTag(first.album)
                ?: LocalAudioTagParser.sanitizeAlbumTag(cueName)
                ?: "CUE · ${first.displayName.substringBeforeLast('.')}"
            val performer = LocalAudioTagParser.sanitizeTagText(cue.sheet.performer)
            val albumArtist = performer ?: LocalAudioTagParser.sanitizeTagText(first.albumArtist)
                ?: LocalAudioTagParser.sanitizeTagText(first.artist) ?: LocalAudioTagParser.defaultArtistName()
            val virtualDir = "\u0000cue/${cue.relativeKey}"

            for ((source, tracks) in sources) {
                for ((indexInFile, track) in tracks.withIndex()) {
                    if (!track.isAudio) continue
                    val start = checkNotNull(track.index01Ms)
                    val nextTrack = tracks.getOrNull(indexInFile + 1)
                    val end = nextTrack?.index01Ms
                        ?: source.durationMs.takeIf { it > 0 }
                    val startFrames75 = track.index01Frames75
                    val endFrames75 = nextTrack?.index01Frames75
                        ?: source.durationMs.takeIf { it > 0 && (source.samplingRateHz == null || source.samplingRateHz == 44_100) }
                            ?.let { (it * LocalCueParser.FRAMES_PER_SECOND) / 1_000L }
                    val pregapFrames75 = track.pregapFrames75
                        ?: track.index00Frames75?.let { idx00 ->
                            startFrames75?.minus(idx00)?.takeIf { it > 0L }
                        }
                    val key = "$virtualDir/${track.number}"
                    val id = songId(key)
                    virtual += source.copy(
                        relativeKey = key,
                        relativeDir = virtualDir,
                        directoryPath = cue.relativeDir,
                        virtualAlbumKey = cue.relativeKey,
                        parentFolderName = album,
                        title = LocalAudioTagParser.sanitizeTagText(track.title) ?: "Track ${track.number}",
                        artist = LocalAudioTagParser.sanitizeTagText(track.performer) ?: performer ?: source.artist,
                        album = album,
                        albumArtist = albumArtist,
                        genre = cue.sheet.genre ?: source.genre,
                        year = cue.sheet.year ?: source.year,
                        copyright = cue.sheet.copyright ?: source.copyright,
                        recordLabel = cue.sheet.recordLabel ?: source.recordLabel,
                        catalogNumber = cue.sheet.catalogNumber ?: source.catalogNumber,
                        originalReleaseDate = cue.sheet.originalReleaseDate ?: source.originalReleaseDate,
                        trackNumber = track.number,
                        discNumber = first.discNumber,
                        durationMs = end?.minus(start) ?: 0L,
                        cueFrameRate75Start = startFrames75,
                        cueFrameRate75End = endFrames75,
                        cuePregapFrames75 = pregapFrames75,
                    )
                    playbackPaths[id] = LocalCuePlaybackPath(source.uriString, start, end).encode()
                    idsBySourceKey.getOrPut(source.relativeKey) { mutableListOf() }.add(id)
                }
                claimedFiles += source.uriString
            }
            claimedSheets += cue.relativeKey
        }

        if (virtual.isEmpty()) return LocalCueExpansion(files, emptyMap(), emptyMap())
        val expanded = files.filterNot { it.uriString in claimedFiles } + virtual
        return LocalCueExpansion(expanded, playbackPaths, idsBySourceKey)
    }

    private fun resolveSources(cue: LocalCueInput, index: LocalAudioPathIndex): List<Source>? {
        val numbers = mutableSetOf<Int>()
        val uris = mutableSetOf<String>()
        var audioTrackCount = 0
        val sources = cue.sheet.files.map { file ->
            val source = index.match(file.reference, cue.relativeDir, cue.sourceFolderUri) ?: return null
            if (!uris.add(source.uriString) || file.tracks.none { it.isAudio }) return null
            var previous = -1L
            for (track in file.tracks) {
                if (track.number !in 1..99 || !numbers.add(track.number)) return null
                val start = track.index01Ms ?: return null
                if (start <= previous || start >= MAX_POSITION_MS) return null
                if (source.durationMs > 0 && start >= source.durationMs) return null
                previous = start
                if (track.isAudio) audioTrackCount++
            }
            if (source.durationMs > MAX_POSITION_MS) return null
            Source(source, file.tracks)
        }
        return sources.takeIf { audioTrackCount >= 2 }
    }

    private data class Source(val audio: LocalAudioFileMetadata, val tracks: List<LocalCueTrack>)

    private const val MAX_POSITION_MS = Long.MAX_VALUE / 1_000
}

private fun songId(relativeKey: String): String = LocalAudioTagParser.stableId("sg", relativeKey)
