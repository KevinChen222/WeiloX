package com.amplayer.navidrome.local

import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.AudioFormat
import com.amplayer.navidrome.core.model.AudioQualityBadge
import com.amplayer.navidrome.core.model.Genre
import com.amplayer.navidrome.core.model.ReplayGainInfo
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.isDsdAudioSource
import java.security.MessageDigest
import java.util.Locale
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList

/**
 * Raw metadata extracted from a single local audio file inside a watched folder.
 */
data class LocalAudioFileMetadata(
    val uriString: String,
    val relativeKey: String,
    val displayName: String,
    val parentFolderName: String?,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
    val title: String?,
    val artist: String?,
    val album: String?,
    val albumArtist: String?,
    val genre: String?,
    val year: Int?,
    val trackNumber: Int?,
    val discNumber: Int?,
    val durationMs: Long,
    val bitRateKbps: Int?,
    val samplingRateHz: Int?,
    val mimeType: String?,
    val hasEmbeddedArtwork: Boolean,
    val folderCoverUri: String? = null,
    val relativeDir: String = relativeKey.substringBeforeLast('/', missingDelimiterValue = ""),
    val sidecarCoverUri: String? = null,
    val sourceFolderUri: String? = null,
    val composer: String? = null,
    val virtualAlbumKey: String? = null,
    val bitDepth: Int? = null,
    val channelCount: Int? = null,
    val embeddedLyrics: String? = null,
    val copyright: String? = null,
    val directoryPath: String = relativeDir,
    val replayGainTrackGainDb: Double? = null,
    val replayGainTrackPeak: Double? = null,
    val replayGainAlbumGainDb: Double? = null,
    val replayGainAlbumPeak: Double? = null,
    val recordLabel: String? = null,
    val catalogNumber: String? = null,
    val releaseVersion: String? = null,
    val originalReleaseDate: String? = null,
    val trackMusicBrainzId: String? = null,
    val albumMusicBrainzId: String? = null,
    val dynamicRangeDr: Int? = null,
    val dynamicRangeSource: String? = null,
    val embeddedCueSheet: LocalCueSheet? = null,
    val cueFrameRate75Start: Long? = null,
    val cueFrameRate75End: Long? = null,
    val cuePregapFrames75: Long? = null,
    val bpm: Int? = null,
)

/**
 * Complete normalized library graph derived from scanning local music folders.
 */
data class LocalLibraryBuildResult(
    val songs: ImmutableList<Song>,
    val albums: ImmutableList<Album>,
    val artists: ImmutableList<Artist>,
    val genres: ImmutableList<Genre>,
    val embeddedLyricsBySongId: Map<String, String> = emptyMap(),
)

/**
 * Pure-Kotlin metadata normalizer & album/artist/genre aggregator for Local Music Folder mode.
 *
 * Deterministic IDs are derived from `(relativeKey)` / `(normalized album + albumArtist)` so
 * incremental rescans preserve starred flags, play history, and Room foreign-key stability.
 *
 * Loose tracks without a real album tag sitting directly under a watched root, generic download/music
 * directory, artist folder, or mixed folder are grouped as standalone singles with individual artwork
 * instead of being dumped into a single coverless bucket.
 */
object LocalAudioTagParser {

    const val LOCAL_AUDIO_ART_PREFIX: String = "local-art:audio:"
    const val LOCAL_IMAGE_ART_PREFIX: String = "local-art:img:"

    val SUPPORTED_AUDIO_EXTENSIONS: Set<String> = setOf(
        "flac",
        "mp3",
        "m4a",
        "aac",
        "ogg",
        "opus",
        "wav",
        "aif",
        "aiff",
        "alac",
        "wma",
        "mka",
        "wv",
        "ape",
        "dsf",
        "dff",
    )

    val SUPPORTED_IMAGE_EXTENSIONS: Set<String> = setOf(
        "jpg",
        "jpeg",
        "png",
        "webp",
        "bmp",
        "gif",
    )

    val COVER_IMAGE_FILENAMES: Set<String> = setOf(
        "cover.jpg",
        "cover.jpeg",
        "cover.png",
        "cover.webp",
        "folder.jpg",
        "folder.jpeg",
        "folder.png",
        "folder.webp",
        "front.jpg",
        "front.jpeg",
        "front.png",
        "front.webp",
        "album.jpg",
        "album.jpeg",
        "album.png",
        "album.webp",
        "artwork.jpg",
        "artwork.jpeg",
        "artwork.png",
        "artwork.webp",
    )

    private val PLACEHOLDER_ALBUM_NAMES: Set<String> = setOf(
        "unknown",
        "unknown album",
        "<unknown>",
        "未知专辑",
        "未知",
        "none",
        "null",
        "n/a",
        "默认专辑",
    )

    private val GENERIC_CONTAINER_FOLDER_NAMES: Set<String> = setOf(
        "music",
        "audio",
        "songs",
        "tracks",
        "download",
        "downloads",
        "downloaded",
        "cloudmusic",
        "qqmusic",
        "kgmusic",
        "kuwomusic",
        "netease",
        "neteasemusic",
        "spotify",
        "apple music",
        "singles",
        "single",
        "misc",
        "other",
        "temp",
        "media",
        "storage",
        "emulated",
        "0",
        "primary",
        "本地音乐",
        "音乐",
        "下载",
        "单曲",
        "歌曲",
        "未分类",
        "散曲",
        "其他",
    )

    fun isSupportedAudioFile(displayName: String, mimeType: String? = null): Boolean {
        val ext = displayName.substringAfterLast('.', missingDelimiterValue = "").lowercase()
        if (ext in SUPPORTED_AUDIO_EXTENSIONS) return true
        val mime = mimeType?.lowercase().orEmpty()
        return mime.startsWith("audio/") && ext != "m3u" && ext != "m3u8" && ext != "pls" && ext != "cue"
    }

    fun isSupportedImageFile(displayName: String): Boolean {
        val ext = displayName.substringAfterLast('.', missingDelimiterValue = "").lowercase()
        return ext in SUPPORTED_IMAGE_EXTENSIONS
    }

    fun isCoverImageFile(displayName: String): Boolean =
        displayName.lowercase() in COVER_IMAGE_FILENAMES

    /**
     * Ranks standard folder artwork filenames so `cover.*` wins over `folder.*`, `front.*`, etc.
     * Returns [Int.MAX_VALUE] for non-standard image filenames.
     */
    fun coverImagePriority(displayName: String): Int {
        val lower = displayName.lowercase()
        if (lower !in COVER_IMAGE_FILENAMES) return Int.MAX_VALUE
        val base = stripAudioExtension(lower)
        return when (base) {
            "cover" -> 0
            "folder" -> 1
            "front" -> 2
            "album" -> 3
            "artwork" -> 4
            else -> 5
        }
    }

    fun sanitizeTagText(raw: String?): String? {
        if (raw.isNullOrEmpty()) return null
        val cleaned = raw
            .replace("\u0000", "")
            .replace("\uFEFF", "")
            .trim()
        return cleaned.takeIf { it.isNotEmpty() }
    }

    /**
     * Returns a real album title or `null` when the tag is blank or a known placeholder
     * (such as `"Unknown Album"`, `"<unknown>"`, or `"未知专辑"`).
     */
    fun sanitizeAlbumTag(raw: String?): String? {
        val cleaned = sanitizeTagText(raw) ?: return null
        return cleaned.takeIf { it.lowercase() !in PLACEHOLDER_ALBUM_NAMES }
    }

    /**
     * Returns `true` when [folderName] is blank or represents a generic media/download container
     * rather than a dedicated album directory.
     */
    fun isGenericContainerFolder(folderName: String?): Boolean {
        val cleaned = sanitizeTagText(folderName) ?: return true
        return cleaned.lowercase() in GENERIC_CONTAINER_FOLDER_NAMES
    }

    fun parseIndexNumber(raw: String?): Int? {
        val cleaned = sanitizeTagText(raw).orEmpty()
        if (cleaned.isEmpty()) return null
        val head = cleaned.substringBefore('/').trim()
        return head.toIntOrNull()?.takeIf { it > 0 }
    }

    fun parseYear(raw: String?): Int? {
        val cleaned = sanitizeTagText(raw).orEmpty()
        if (cleaned.length < 4) return null
        return cleaned.take(4).toIntOrNull()?.takeIf { it in 1900..2100 }
    }

    fun stripAudioExtension(displayName: String): String {
        val dot = displayName.lastIndexOf('.')
        return if (dot > 0) displayName.substring(0, dot).trim() else displayName.trim()
    }

    /**
     * Merges [wavTags] parsed directly from a RIFF/RF64 WAV file into [base] metadata extracted by
     * `MediaMetadataRetriever`.
     *
     * RIFF `id3 ` / `LIST/INFO` tags take precedence over `MediaMetadataRetriever` text tags for
     * WAV files because stock Android's Stagefright `WAVExtractor` omits WAV tags (returning null)
     * while FFmpeg-backed OEM extractors allow trailing non-UTF-8 `LIST/INFO` chunks to overwrite
     * UTF-16 `id3 ` frames with mojibake. Audio stream properties (`durationMs`, `bitRateKbps`,
     * `samplingRateHz`) keep valid retriever values and fall back to WAV `fmt `/`data` header math.
     */
    fun applyWavTagFallback(
        base: LocalAudioFileMetadata,
        wavTags: WavTagMetadata?,
    ): LocalAudioFileMetadata {
        if (wavTags == null) return base
        return base.copy(
            title = sanitizeTagText(wavTags.title) ?: sanitizeTagText(base.title),
            artist = sanitizeTagText(wavTags.artist) ?: sanitizeTagText(base.artist),
            album = sanitizeTagText(wavTags.album) ?: sanitizeTagText(base.album),
            albumArtist = sanitizeTagText(wavTags.albumArtist) ?: sanitizeTagText(base.albumArtist),
            composer = sanitizeTagText(wavTags.composer) ?: sanitizeTagText(base.composer),
            genre = sanitizeTagText(wavTags.genre) ?: sanitizeTagText(base.genre),
            year = wavTags.year ?: base.year,
            trackNumber = wavTags.trackNumber ?: base.trackNumber,
            discNumber = wavTags.discNumber ?: base.discNumber,
            durationMs = base.durationMs.takeIf { it > 0L } ?: wavTags.durationMs ?: 0L,
            // Prefer WAV `fmt ` chunk byteRate (pure PCM audio stream rate) over MediaMetadataRetriever
            // which may reflect total file size including embedded ID3 artwork.
            bitRateKbps = wavTags.bitRateKbps?.takeIf { it > 0 } ?: base.bitRateKbps?.takeIf { it > 0 },
            samplingRateHz = base.samplingRateHz?.takeIf { it > 0 } ?: wavTags.samplingRateHz,
            bitDepth = base.bitDepth?.takeIf { it > 0 } ?: wavTags.bitDepth,
            channelCount = base.channelCount?.takeIf { it > 0 } ?: wavTags.channelCount,
            hasEmbeddedArtwork = base.hasEmbeddedArtwork || wavTags.hasEmbeddedArtwork,
            embeddedLyrics = base.embeddedLyrics ?: wavTags.embeddedLyrics,
            copyright = sanitizeTagText(wavTags.copyright) ?: sanitizeTagText(base.copyright),
            replayGainTrackGainDb = wavTags.replayGainTrackGainDb ?: base.replayGainTrackGainDb,
            replayGainTrackPeak = wavTags.replayGainTrackPeak ?: base.replayGainTrackPeak,
            replayGainAlbumGainDb = wavTags.replayGainAlbumGainDb ?: base.replayGainAlbumGainDb,
            replayGainAlbumPeak = wavTags.replayGainAlbumPeak ?: base.replayGainAlbumPeak,
            recordLabel = sanitizeTagText(wavTags.recordLabel) ?: sanitizeTagText(base.recordLabel),
            catalogNumber = sanitizeTagText(wavTags.catalogNumber) ?: sanitizeTagText(base.catalogNumber),
            releaseVersion = sanitizeTagText(wavTags.releaseVersion) ?: sanitizeTagText(base.releaseVersion),
            originalReleaseDate = sanitizeTagText(wavTags.originalReleaseDate) ?: sanitizeTagText(base.originalReleaseDate),
            trackMusicBrainzId = sanitizeTagText(wavTags.trackMusicBrainzId) ?: sanitizeTagText(base.trackMusicBrainzId),
            albumMusicBrainzId = sanitizeTagText(wavTags.albumMusicBrainzId) ?: sanitizeTagText(base.albumMusicBrainzId),
            dynamicRangeDr = wavTags.dynamicRangeDr ?: base.dynamicRangeDr,
            dynamicRangeSource = wavTags.dynamicRangeSource ?: base.dynamicRangeSource,
            bpm = wavTags.bpm ?: base.bpm,
        )
    }

    fun parseReplayGainDb(raw: String?): Double? {
        val cleaned = sanitizeTagText(raw) ?: return null
        val numberPart = firstNonWhitespaceToken(cleaned).replace(',', '.')
        return numberPart.toDoubleOrNull()?.takeIf { it.isFinite() && it in -60.0..60.0 }
    }

    fun parseReplayGainPeak(raw: String?): Double? {
        val cleaned = sanitizeTagText(raw) ?: return null
        val numberPart = firstNonWhitespaceToken(cleaned).replace(',', '.')
        return numberPart.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 && it <= 10.0 }
    }

    fun parseDynamicRangeDr(raw: String?): Int? {
        val cleaned = sanitizeTagText(raw)?.uppercase(Locale.ROOT) ?: return null
        val digits = cleaned.removePrefix("DR").trim()
        return digits.toIntOrNull()?.takeIf { it in 1..40 }
    }

    fun parseBpm(raw: String?): Int? {
        val cleaned = sanitizeTagText(raw) ?: return null
        val token = firstNonWhitespaceToken(cleaned).replace(',', '.')
        val numeric = token.toDoubleOrNull()?.takeIf(Double::isFinite) ?: return null
        val rounded = Math.round(numeric).toInt()
        return rounded.takeIf { it in 20..300 }
    }

    private fun firstNonWhitespaceToken(cleaned: String): String {
        var end = 0
        val length = cleaned.length
        while (end < length && !cleaned[end].isWhitespace()) {
            end += 1
        }
        return if (end == length) cleaned else cleaned.substring(0, end)
    }

    fun normalizeDirectoryPath(raw: String?): String {
        if (raw.isNullOrEmpty()) return ""
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        if (isCleanNormalizedDirectoryPath(trimmed)) return trimmed
        return trimmed
            .replace('\\', '/')
            .split('/')
            .filter { it.isNotEmpty() && it != "." && it != ".." }
            .joinToString("/")
    }

    private fun isCleanNormalizedDirectoryPath(trimmed: String): Boolean {
        if (trimmed[0] == '/' || trimmed[trimmed.length - 1] == '/') return false
        var segmentStart = 0
        val length = trimmed.length
        for (i in 0..length) {
            val atEnd = i == length
            val ch = if (atEnd) '/' else trimmed[i]
            if (ch == '\\') return false
            if (ch == '/') {
                val segLen = i - segmentStart
                if (segLen == 0) return false
                if (segLen == 1 && trimmed[segmentStart] == '.') return false
                if (segLen == 2 && trimmed[segmentStart] == '.' && trimmed[segmentStart + 1] == '.') return false
                segmentStart = i + 1
            }
        }
        return true
    }

    fun buildLibrary(
        serverId: ServerId,
        files: List<LocalAudioFileMetadata>,
        config: LocalScannerConfig = LocalScannerConfig(),
    ): LocalLibraryBuildResult {
        if (files.isEmpty()) {
            return LocalLibraryBuildResult(
                songs = persistentListOf(),
                albums = persistentListOf(),
                artists = persistentListOf(),
                genres = persistentListOf(),
            )
        }

        // Pass 1: Analyze each directory to distinguish dedicated album folders from mixed/loose containers
        val directoryContexts = HashMap<DirectoryKey, DirectoryContext>()
        for (file in files) {
            val dirKey = DirectoryKey(
                sourceFolderUri = file.sourceFolderUri.orEmpty(),
                relativeDirLower = file.relativeDir.trim().lowercase(),
            )
            val ctx = directoryContexts.getOrPut(dirKey) { DirectoryContext() }
            val realAlbum = sanitizeAlbumTag(file.album)
            if (realAlbum != null) {
                ctx.realAlbumTags += realAlbum.lowercase()
            } else {
                val effectiveArtist = sanitizeTagText(file.albumArtist) ?: sanitizeTagText(file.artist)
                if (effectiveArtist != null) {
                    ctx.untaggedArtists += effectiveArtist.lowercase()
                }
                if (file.trackNumber != null && file.trackNumber > 0) {
                    ctx.hasUntaggedTrackNumber = true
                }
                if (!file.folderCoverUri.isNullOrBlank()) {
                    ctx.hasFolderCover = true
                }
            }
        }

        val sortableFiles = Array(files.size) { index ->
            val file = files[index]
            SortableFileMetadata(
                file = file,
                albumKey = sanitizeAlbumTag(file.album)?.lowercase().orEmpty(),
                discNumber = file.discNumber ?: 1,
                trackNumber = file.trackNumber ?: Int.MAX_VALUE,
                displayNameLower = file.displayName.lowercase(),
            )
        }
        sortableFiles.sort()
        val sortedFiles = List(sortableFiles.size) { index -> sortableFiles[index].file }

        val artistSplitter = TagSplitter(config.artistSeparators, config.unsplitArtists)
        val composerSplitter = TagSplitter(config.composerSeparators, config.unsplitArtists)
        val genreSplitter = TagSplitter(config.genreSeparators)

        // Album and track credits often repeat across hundreds of files in one scan.
        val artistCredits = HashMap<String, ImmutableList<ArtistRef>>()
        fun credits(raw: String) = artistCredits.getOrPut(raw) { artistSplitter.artistRefs(raw) }

        val rawSongs = ArrayList<Song>(sortedFiles.size)
        val embeddedLyricsBySongId = LinkedHashMap<String, String>()
        val albumSongMap = LinkedHashMap<String, MutableList<Song>>()
        val albumMetaMap = LinkedHashMap<String, AlbumAccumulator>()
        val artistAlbumIds = LinkedHashMap<String, MutableSet<String>>()
        val artistNames = LinkedHashMap<String, String>()
        val artistCoverMap = LinkedHashMap<String, String>()
        val genreNames = LinkedHashMap<String, String>()
        val genreSongCounts = LinkedHashMap<String, Int>()
        val genreAlbumIds = LinkedHashMap<String, MutableSet<String>>()

        fun registerArtist(ref: ArtistRef, albumId: String, coverArtId: String?) {
            artistNames.putIfAbsent(ref.id, ref.name)
            artistAlbumIds.getOrPut(ref.id) { LinkedHashSet() }.add(albumId)
            if (coverArtId != null) artistCoverMap.putIfAbsent(ref.id, coverArtId)
        }

        // Pass 2: Resolve song metadata, grouping (real album vs dedicated album dir vs loose single), and covers
        for (file in sortedFiles) {
            val title = sanitizeTagText(file.title)
                ?: stripAudioExtension(file.displayName).ifEmpty { file.displayName }
            val rawArtist = sanitizeTagText(file.artist)
            val rawAlbumArtist = sanitizeTagText(file.albumArtist)
            val displayArtist = rawArtist ?: rawAlbumArtist ?: defaultArtistName()
            val realAlbumTag = sanitizeAlbumTag(file.album)
            val parentFolder = sanitizeTagText(file.parentFolderName)
            val dirKey = DirectoryKey(
                sourceFolderUri = file.sourceFolderUri.orEmpty(),
                relativeDirLower = file.relativeDir.trim().lowercase(),
            )
            val dirCtx = directoryContexts[dirKey] ?: DirectoryContext()

            val isLooseSingle = if (realAlbumTag != null) {
                false
            } else {
                val isDirectlyUnderRoot = file.relativeDir.isBlank()
                val isGenericDir = isGenericContainerFolder(parentFolder)
                val isMixedAlbumDir = dirCtx.realAlbumTags.size >= 2
                val isArtistDir = parentFolder != null && (
                    parentFolder.equals(displayArtist, ignoreCase = true) ||
                        (rawAlbumArtist != null && parentFolder.equals(rawAlbumArtist, ignoreCase = true))
                    )
                val isMixedUntaggedDumpDir = dirCtx.untaggedArtists.size >= 3 &&
                    !dirCtx.hasFolderCover &&
                    !dirCtx.hasUntaggedTrackNumber
                isDirectlyUnderRoot || isGenericDir || isMixedAlbumDir || isArtistDir || isMixedUntaggedDumpDir
            }

            val displayAlbumArtist = when {
                realAlbumTag != null -> rawAlbumArtist ?: displayArtist
                isLooseSingle -> rawAlbumArtist ?: displayArtist
                rawAlbumArtist != null -> rawAlbumArtist
                dirCtx.untaggedArtists.size >= 2 -> COMPILATION_ARTIST_NAME
                else -> displayArtist
            }

            val albumTitle = when {
                realAlbumTag != null -> realAlbumTag
                isLooseSingle -> title
                else -> parentFolder ?: title
            }

            val genres = genreSplitter.split(file.genre).map { name ->
                genreNames.getOrPut(name.lowercase()) { name }
            }.toImmutableList()
            val ext = file.displayName.substringAfterLast('.', missingDelimiterValue = "")
                .lowercase()
                .takeIf { it.isNotEmpty() }

            val songArtists = credits(displayArtist)
            val albumArtists = credits(displayAlbumArtist)
            // Keep the existing grouping key so changing separators does not churn album IDs.
            val albumId = when {
                file.virtualAlbumKey != null -> stableId("al-cue", file.virtualAlbumKey)
                isLooseSingle -> stableId("al-single", file.relativeKey)
                else -> stableId("al", "${albumTitle.lowercase()}|${displayAlbumArtist.lowercase()}")
            }
            val songId = stableId("sg", file.relativeKey)

            val coverArtId = when {
                file.hasEmbeddedArtwork -> "$LOCAL_AUDIO_ART_PREFIX${file.uriString}"
                !file.sidecarCoverUri.isNullOrBlank() -> "$LOCAL_IMAGE_ART_PREFIX${file.sidecarCoverUri}"
                !file.folderCoverUri.isNullOrBlank() -> "$LOCAL_IMAGE_ART_PREFIX${file.folderCoverUri}"
                else -> null
            }

            val replayGain = ReplayGainInfo(
                trackGainDb = file.replayGainTrackGainDb,
                albumGainDb = file.replayGainAlbumGainDb,
                trackPeak = file.replayGainTrackPeak,
                albumPeak = file.replayGainAlbumPeak,
            ).takeIf {
                it.trackGainDb != null || it.albumGainDb != null || it.trackPeak != null || it.albumPeak != null
            }
            val format = AudioFormat.fromSuffixOrMime(suffix = ext, contentType = file.mimeType)
            val isLossless = format.isLossless || AudioFormat.isAdditionalLossless(suffix = ext, contentType = file.mimeType)
            val isDsd = isDsdAudioSource(suffix = ext, contentType = file.mimeType)
            val isHiRes = (isDsd && (file.samplingRateHz ?: 0) > 0) ||
                AudioQualityBadge.resolve(
                    sourceFormat = format,
                    bitRateKbps = file.bitRateKbps,
                    bitDepth = file.bitDepth,
                    samplingRateHz = file.samplingRateHz,
                    isLosslessSource = isLossless,
                ) == AudioQualityBadge.HiResLossless
            val songRecordLabel = sanitizeTagText(file.recordLabel)
            val songCatalogNumber = sanitizeTagText(file.catalogNumber)
            val songReleaseVersion = sanitizeTagText(file.releaseVersion)
            val songOriginalDate = sanitizeTagText(file.originalReleaseDate)
            val songTrackMbid = sanitizeTagText(file.trackMusicBrainzId)
            val songAlbumMbid = sanitizeTagText(file.albumMusicBrainzId)
            val songDr = file.dynamicRangeDr?.takeIf { it in 1..40 }
            val songDrSource = if (songDr != null) (sanitizeTagText(file.dynamicRangeSource) ?: "TAG") else null

            val song = Song(
                id = songId,
                serverId = serverId,
                title = title,
                albumId = albumId,
                albumTitle = albumTitle,
                displayArtist = displayArtist,
                artistId = songArtists.first().id,
                artists = songArtists,
                albumArtists = albumArtists,
                displayAlbumArtist = displayAlbumArtist,
                coverArtId = coverArtId,
                trackNumber = file.trackNumber,
                discNumber = file.discNumber ?: 1,
                year = file.year,
                genres = genres,
                composers = composerSplitter.split(file.composer).toImmutableList(),
                durationMs = file.durationMs.coerceAtLeast(0L),
                sizeBytes = file.sizeBytes.coerceAtLeast(0L),
                suffix = ext,
                contentType = file.mimeType,
                bitRateKbps = file.bitRateKbps,
                bitDepth = file.bitDepth,
                samplingRateHz = file.samplingRateHz,
                channelCount = file.channelCount,
                replayGain = replayGain,
                path = file.uriString,
                createdAtEpochMs = file.lastModifiedMs.takeIf { it > 0L },
                relativeDirectoryPath = normalizeDirectoryPath(file.directoryPath),
                fileName = file.displayName,
                isHiRes = isHiRes,
                recordLabel = songRecordLabel,
                catalogNumber = songCatalogNumber,
                releaseVersion = songReleaseVersion,
                originalReleaseDate = songOriginalDate,
                musicBrainzId = songTrackMbid ?: songAlbumMbid,
                dynamicRangeDr = songDr,
                dynamicRangeSource = songDrSource,
                cueFrameRate75Start = file.cueFrameRate75Start,
                cueFrameRate75End = file.cueFrameRate75End,
                cuePregapFrames75 = file.cuePregapFrames75,
                bpm = file.bpm?.takeIf { it in 20..300 },
            )
            rawSongs += song
            if (file.virtualAlbumKey == null && !file.embeddedLyrics.isNullOrBlank()) {
                embeddedLyricsBySongId[songId] = file.embeddedLyrics
            }

            albumSongMap.getOrPut(albumId) { mutableListOf() }.add(song)
            val acc = albumMetaMap.getOrPut(albumId) {
                AlbumAccumulator(
                    id = albumId,
                    title = albumTitle,
                    displayArtist = displayAlbumArtist,
                    albumArtists = albumArtists,
                )
            }
            if (acc.coverArtId == null && coverArtId != null) {
                acc.coverArtId = coverArtId
            }
            if (acc.year == null && file.year != null) {
                acc.year = file.year
            }
            if (file.lastModifiedMs > acc.latestModifiedMs) {
                acc.latestModifiedMs = file.lastModifiedMs
            }
            sanitizeTagText(file.copyright)?.let(acc::recordCopyright)
            songRecordLabel?.let(acc::recordLabel)
            songCatalogNumber?.let(acc::recordCatalogNumber)
            songReleaseVersion?.let(acc::recordReleaseVersion)
            songOriginalDate?.let(acc::recordOriginalReleaseDate)
            songAlbumMbid?.let(acc::recordMusicBrainzId)
            for (genreName in genres) {
                acc.genres += genreName
                genreSongCounts[genreName] = (genreSongCounts[genreName] ?: 0) + 1
                genreAlbumIds.getOrPut(genreName) { LinkedHashSet() }.add(albumId)
            }

            for (ref in albumArtists) registerArtist(ref, albumId, coverArtId)
            for (ref in songArtists) {
                acc.trackArtists.putIfAbsent(ref.id, ref)
                registerArtist(ref, albumId, coverArtId)
            }
        }

        // Pass 3: Propagate resolved album cover art back to coverless sibling tracks and artists
        val songs = rawSongs.map { song ->
            val albumCover = song.albumId?.let { albumMetaMap[it]?.coverArtId }
            if (song.coverArtId == null && albumCover != null) {
                for (ref in song.artists) artistCoverMap.putIfAbsent(ref.id, albumCover)
                for (ref in song.albumArtists) artistCoverMap.putIfAbsent(ref.id, albumCover)
                song.copy(coverArtId = albumCover)
            } else {
                song
            }
        }

        val albums = albumMetaMap.values.map { acc ->
            val albumSongs = albumSongMap[acc.id].orEmpty()
            val totalDurationSec = (albumSongs.sumOf { it.durationMs } / 1_000L).toInt()
            val albumCover = acc.coverArtId
            if (albumCover != null) {
                for (ref in acc.albumArtists) artistCoverMap.putIfAbsent(ref.id, albumCover)
            }
            Album(
                id = acc.id,
                serverId = serverId,
                title = acc.title,
                sortName = acc.title.lowercase(),
                displayArtist = acc.displayArtist,
                artistId = acc.albumArtists.first().id,
                artists = (acc.albumArtists + acc.trackArtists.values).distinctBy { it.id }.toImmutableList(),
                albumArtists = acc.albumArtists,
                coverArtId = acc.coverArtId,
                year = acc.year,
                genres = acc.genres.toImmutableList(),
                songCount = albumSongs.size,
                durationSec = totalDurationSec,
                createdAtEpochMs = acc.latestModifiedMs.takeIf { it > 0L },
                copyright = acc.resolveCopyright(),
                recordLabel = acc.resolveRecordLabel(),
                catalogNumber = acc.resolveCatalogNumber(),
                releaseVersion = acc.resolveReleaseVersion(),
                originalReleaseDate = acc.resolveOriginalReleaseDate(),
                musicBrainzId = acc.resolveMusicBrainzId(),
            )
        }.sortedByDescending { it.createdAtEpochMs ?: 0L }

        val artists = artistNames.entries.map { (id, name) ->
            Artist(
                id = id,
                serverId = serverId,
                name = name,
                sortName = name.lowercase(),
                coverArtId = artistCoverMap[id],
                albumCount = artistAlbumIds[id]?.size ?: 0,
            )
        }.sortedBy { it.name.lowercase() }

        val genres = genreSongCounts.entries.map { (name, songCount) ->
            Genre(
                serverId = serverId,
                name = name,
                songCount = songCount,
                albumCount = genreAlbumIds[name]?.size ?: 0,
            )
        }.sortedByDescending { it.songCount }

        return LocalLibraryBuildResult(
            songs = songs.toImmutableList(),
            albums = albums.toImmutableList(),
            artists = artists.toImmutableList(),
            genres = genres.toImmutableList(),
            embeddedLyricsBySongId = embeddedLyricsBySongId,
        )
    }

    internal fun stableId(prefix: String, rawKey: String): String {
        val md = SHA256_THREAD_LOCAL.get()
        md.reset()
        val digest = md.digest(rawKey.toByteArray(Charsets.UTF_8))
        val prefixLength = prefix.length
        val chars = CharArray(prefixLength + 1 + 16)
        prefix.toCharArray(chars, 0, 0, prefixLength)
        chars[prefixLength] = '-'
        var outIdx = prefixLength + 1
        for (i in 0 until 8) {
            val value = digest[i].toInt() and 0xFF
            chars[outIdx++] = HEX_CHARS[value ushr 4]
            chars[outIdx++] = HEX_CHARS[value and 0x0F]
        }
        return String(chars)
    }

    private class SortableFileMetadata(
        val file: LocalAudioFileMetadata,
        val albumKey: String,
        val discNumber: Int,
        val trackNumber: Int,
        val displayNameLower: String,
    ) : Comparable<SortableFileMetadata> {
        override fun compareTo(other: SortableFileMetadata): Int {
            val byAlbum = albumKey.compareTo(other.albumKey)
            if (byAlbum != 0) return byAlbum
            val byDisc = discNumber.compareTo(other.discNumber)
            if (byDisc != 0) return byDisc
            val byTrack = trackNumber.compareTo(other.trackNumber)
            if (byTrack != 0) return byTrack
            return displayNameLower.compareTo(other.displayNameLower)
        }
    }

    private class TagSplitter(separators: List<String>, protectedNames: List<String> = emptyList()) {
        private val delimiters = separators.map { it.trim() }.filter { it.isNotEmpty() }
            .distinctBy { it.lowercase() }.sortedByDescending { it.length }
        private val delimitersPattern = delimiters.joinToString("|") { separator ->
            if (separator.any { it.isLetterOrDigit() }) wholeWord(separator) else Regex.escape(separator)
        }
        private val protectedPattern = protectedNames.map { it.trim() }.filter { it.isNotEmpty() }
            .distinctBy { it.lowercase() }.sortedByDescending { it.length }.joinToString("|") { wholeWord(it) }
        private val pattern = if (delimitersPattern.isEmpty()) {
            null
        } else {
            val protected = if (protectedPattern.isEmpty()) "" else "(?:$protectedPattern)|"
            Regex("$protected($delimitersPattern)", RegexOption.IGNORE_CASE)
        }

        fun split(raw: String?): List<String> {
            val text = sanitizeTagText(raw) ?: return emptyList()
            val matches = pattern?.findAll(text) ?: return listOf(text)
            val names = LinkedHashMap<String, String>()
            fun add(value: String) {
                val name = value.trim()
                if (name.isNotEmpty()) names.putIfAbsent(name.lowercase(), name)
            }
            var start = 0
            for (match in matches) {
                if (match.groups[1] == null) continue // A protected name consumes its internal separators.
                add(text.substring(start, match.range.first))
                start = match.range.last + 1
            }
            add(text.substring(start))
            return names.values.toList()
        }

        fun artistRefs(text: String): ImmutableList<ArtistRef> =
            split(text).ifEmpty { listOf(defaultArtistName()) }.map { name ->
                ArtistRef(id = stableId("ar", name.lowercase()), name = name)
            }.toImmutableList()

        private fun wholeWord(value: String): String =
            "(?<![\\p{L}\\p{M}\\p{N}_])${Regex.escape(value)}(?![\\p{L}\\p{M}\\p{N}_])"
    }

    private data class DirectoryKey(
        val sourceFolderUri: String,
        val relativeDirLower: String,
    )

    private class DirectoryContext(
        val realAlbumTags: LinkedHashSet<String> = LinkedHashSet(),
        val untaggedArtists: LinkedHashSet<String> = LinkedHashSet(),
        var hasUntaggedTrackNumber: Boolean = false,
        var hasFolderCover: Boolean = false,
    )

    private class AlbumAccumulator(
        val id: String,
        val title: String,
        val displayArtist: String,
        val albumArtists: ImmutableList<ArtistRef>,
        val trackArtists: LinkedHashMap<String, ArtistRef> = LinkedHashMap(),
        var coverArtId: String? = null,
        var year: Int? = null,
        var latestModifiedMs: Long = 0L,
        val genres: LinkedHashSet<String> = LinkedHashSet(),
        private val copyrightCounts: LinkedHashMap<String, Pair<String, Int>> = LinkedHashMap(),
        private val labelCounts: LinkedHashMap<String, Pair<String, Int>> = LinkedHashMap(),
        private val catalogCounts: LinkedHashMap<String, Pair<String, Int>> = LinkedHashMap(),
        private val versionCounts: LinkedHashMap<String, Pair<String, Int>> = LinkedHashMap(),
        private val originalDateCounts: LinkedHashMap<String, Pair<String, Int>> = LinkedHashMap(),
        private val mbidCounts: LinkedHashMap<String, Pair<String, Int>> = LinkedHashMap(),
    ) {
        fun recordCopyright(cleaned: String) = record(copyrightCounts, cleaned)
        fun recordLabel(cleaned: String) = record(labelCounts, cleaned)
        fun recordCatalogNumber(cleaned: String) = record(catalogCounts, cleaned)
        fun recordReleaseVersion(cleaned: String) = record(versionCounts, cleaned)
        fun recordOriginalReleaseDate(cleaned: String) = record(originalDateCounts, cleaned)
        fun recordMusicBrainzId(cleaned: String) = record(mbidCounts, cleaned)

        fun resolveCopyright(): String? = resolve(copyrightCounts)
        fun resolveRecordLabel(): String? = resolve(labelCounts)
        fun resolveCatalogNumber(): String? = resolve(catalogCounts)
        fun resolveReleaseVersion(): String? = resolve(versionCounts)
        fun resolveOriginalReleaseDate(): String? = resolve(originalDateCounts)
        fun resolveMusicBrainzId(): String? = resolve(mbidCounts)

        private fun record(map: LinkedHashMap<String, Pair<String, Int>>, cleaned: String) {
            val key = cleaned.lowercase()
            val prev = map[key]
            map[key] = if (prev == null) cleaned to 1 else prev.first to (prev.second + 1)
        }

        private fun resolve(map: LinkedHashMap<String, Pair<String, Int>>): String? =
            map.values.maxByOrNull { it.second }?.first
    }

    internal fun defaultArtistName(locale: Locale = Locale.getDefault()): String = if (locale.language.equals("zh", ignoreCase = true)) "未知艺人" else "Unknown Artist"
    private const val COMPILATION_ARTIST_NAME = "群星"
    private const val HEX_CHARS = "0123456789abcdef"
    private val SHA256_THREAD_LOCAL: ThreadLocal<MessageDigest> =
        ThreadLocal.withInitial { MessageDigest.getInstance("SHA-256") }
}
