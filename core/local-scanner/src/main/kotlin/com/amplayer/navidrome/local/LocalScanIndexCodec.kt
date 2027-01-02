package com.amplayer.navidrome.local

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Compact, version-tolerant JSON codec for persisting raw [LocalAudioFileMetadata] and
 * [ParsedLibrarySidecar] entries inside Room's `local_scan_audio_cache` / `local_scan_sidecar_cache`.
 */
internal object LocalScanIndexCodec {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
        explicitNulls = false
    }

    fun encodeAudioMetadata(meta: LocalAudioFileMetadata): String =
        json.encodeToString(meta.toDto())

    fun decodeAudioMetadata(raw: String): LocalAudioFileMetadata? =
        runCatching { json.decodeFromString<AudioMetaDto>(raw).toModel() }.getOrNull()

    fun encodeSidecarPayload(
        legacyEncoding: String?,
        parsed: ParsedLibrarySidecar,
    ): String {
        val dto = when (parsed) {
            is ParsedLibrarySidecar.Cue -> SidecarPayloadDto(
                type = TYPE_CUE,
                legacyEncoding = legacyEncoding,
                cue = parsed.sheet.toDto(),
            )
            is ParsedLibrarySidecar.Playlist -> SidecarPayloadDto(
                type = TYPE_PLAYLIST,
                legacyEncoding = legacyEncoding,
                playlist = parsed.entries.map { M3uEntryDto(it.reference, it.title, it.durationSeconds) },
            )
            is ParsedLibrarySidecar.SacdIso -> SidecarPayloadDto(
                type = TYPE_SACD_ISO,
                legacyEncoding = legacyEncoding,
                sacdIso = parsed.disc.toSacdDto(),
            )
            is ParsedLibrarySidecar.EncryptedSacdIso -> SidecarPayloadDto(
                type = TYPE_ENCRYPTED_SACD_ISO,
                legacyEncoding = legacyEncoding,
                encryptedReason = parsed.reason,
            )
            ParsedLibrarySidecar.NonSacdIso -> SidecarPayloadDto(
                type = TYPE_NON_SACD_ISO,
                legacyEncoding = legacyEncoding,
            )
            ParsedLibrarySidecar.TooLarge -> SidecarPayloadDto(
                type = TYPE_TOO_LARGE,
                legacyEncoding = legacyEncoding,
            )
        }
        return json.encodeToString(dto)
    }

    fun decodeSidecarPayload(raw: String): Pair<String?, ParsedLibrarySidecar>? = runCatching {
        val dto = json.decodeFromString<SidecarPayloadDto>(raw)
        val parsed = when (dto.type) {
            TYPE_CUE -> dto.cue?.toModel()?.let(ParsedLibrarySidecar::Cue)
            TYPE_PLAYLIST -> dto.playlist?.map { LocalM3uEntry(it.r, it.t, it.d) }?.let(ParsedLibrarySidecar::Playlist)
            TYPE_SACD_ISO -> dto.sacdIso?.toModel()?.let(ParsedLibrarySidecar::SacdIso)
            TYPE_ENCRYPTED_SACD_ISO -> ParsedLibrarySidecar.EncryptedSacdIso(dto.encryptedReason)
            TYPE_NON_SACD_ISO -> ParsedLibrarySidecar.NonSacdIso
            TYPE_TOO_LARGE -> ParsedLibrarySidecar.TooLarge
            else -> null
        } ?: return null
        dto.legacyEncoding to parsed
    }.getOrNull()

    private const val TYPE_CUE = "cue"
    private const val TYPE_PLAYLIST = "playlist"
    private const val TYPE_SACD_ISO = "sacd_iso"
    private const val TYPE_ENCRYPTED_SACD_ISO = "encrypted_sacd_iso"
    private const val TYPE_NON_SACD_ISO = "non_sacd_iso"
    private const val TYPE_TOO_LARGE = "too_large"

    @Serializable
    private data class AudioMetaDto(
        val uri: String,
        val relKey: String,
        val name: String,
        val parent: String? = null,
        val size: Long = 0L,
        val mod: Long = 0L,
        val title: String? = null,
        val artist: String? = null,
        val album: String? = null,
        val albumArtist: String? = null,
        val genre: String? = null,
        val year: Int? = null,
        val track: Int? = null,
        val disc: Int? = null,
        val dur: Long = 0L,
        val br: Int? = null,
        val sr: Int? = null,
        val mime: String? = null,
        val art: Boolean = false,
        val folderCover: String? = null,
        val relDir: String = "",
        val sidecarCover: String? = null,
        val srcFolder: String? = null,
        val composer: String? = null,
        val virtualAlbum: String? = null,
        val bitDepth: Int? = null,
        val ch: Int? = null,
        val lyrics: String? = null,
        val copyright: String? = null,
        val dirPath: String = "",
        val rgTg: Double? = null,
        val rgTp: Double? = null,
        val rgAg: Double? = null,
        val rgAp: Double? = null,
        val label: String? = null,
        val catNo: String? = null,
        val relVer: String? = null,
        val origDate: String? = null,
        val trackMbid: String? = null,
        val albumMbid: String? = null,
        val dr: Int? = null,
        val drSrc: String? = null,
        val cue: CueSheetDto? = null,
        val cueStart75: Long? = null,
        val cueEnd75: Long? = null,
        val cuePregap75: Long? = null,
        val bpm: Int? = null,
    ) {
        fun toModel() = LocalAudioFileMetadata(
            uriString = uri, relativeKey = relKey, displayName = name, parentFolderName = parent,
            sizeBytes = size, lastModifiedMs = mod, title = title, artist = artist, album = album,
            albumArtist = albumArtist, genre = genre, year = year, trackNumber = track, discNumber = disc,
            durationMs = dur, bitRateKbps = br, samplingRateHz = sr, mimeType = mime,
            hasEmbeddedArtwork = art, folderCoverUri = folderCover, relativeDir = relDir,
            sidecarCoverUri = sidecarCover, sourceFolderUri = srcFolder, composer = composer,
            virtualAlbumKey = virtualAlbum, bitDepth = bitDepth, channelCount = ch,
            embeddedLyrics = lyrics, copyright = copyright, directoryPath = dirPath,
            replayGainTrackGainDb = rgTg, replayGainTrackPeak = rgTp,
            replayGainAlbumGainDb = rgAg, replayGainAlbumPeak = rgAp,
            recordLabel = label, catalogNumber = catNo, releaseVersion = relVer,
            originalReleaseDate = origDate, trackMusicBrainzId = trackMbid,
            albumMusicBrainzId = albumMbid, dynamicRangeDr = dr, dynamicRangeSource = drSrc,
            embeddedCueSheet = cue?.toModel(), cueFrameRate75Start = cueStart75,
            cueFrameRate75End = cueEnd75, cuePregapFrames75 = cuePregap75, bpm = bpm,
        )
    }

    private fun LocalAudioFileMetadata.toDto() = AudioMetaDto(
        uri = uriString, relKey = relativeKey, name = displayName, parent = parentFolderName,
        size = sizeBytes, mod = lastModifiedMs, title = title, artist = artist, album = album,
        albumArtist = albumArtist, genre = genre, year = year, track = trackNumber, disc = discNumber,
        dur = durationMs, br = bitRateKbps, sr = samplingRateHz, mime = mimeType,
        art = hasEmbeddedArtwork, folderCover = folderCoverUri, relDir = relativeDir,
        sidecarCover = sidecarCoverUri, srcFolder = sourceFolderUri, composer = composer,
        virtualAlbum = virtualAlbumKey, bitDepth = bitDepth, ch = channelCount,
        lyrics = embeddedLyrics, copyright = copyright, dirPath = directoryPath,
        rgTg = replayGainTrackGainDb, rgTp = replayGainTrackPeak,
        rgAg = replayGainAlbumGainDb, rgAp = replayGainAlbumPeak,
        label = recordLabel, catNo = catalogNumber, relVer = releaseVersion,
        origDate = originalReleaseDate, trackMbid = trackMusicBrainzId,
        albumMbid = albumMusicBrainzId, dr = dynamicRangeDr, drSrc = dynamicRangeSource,
        cue = embeddedCueSheet?.toDto(), cueStart75 = cueFrameRate75Start,
        cueEnd75 = cueFrameRate75End, cuePregap75 = cuePregapFrames75, bpm = bpm,
    )

    @Serializable
    private data class CueSheetDto(
        val title: String? = null,
        val performer: String? = null,
        val genre: String? = null,
        val year: Int? = null,
        val files: List<CueFileDto> = emptyList(),
        val copyright: String? = null,
        val discId: String? = null,
        val comment: String? = null,
        val recordLabel: String? = null,
        val catalogNumber: String? = null,
        val originalReleaseDate: String? = null,
    ) {
        fun toModel() = LocalCueSheet(
            title = title, performer = performer, genre = genre, year = year,
            files = files.map { it.toModel() }, copyright = copyright, discId = discId,
            comment = comment, recordLabel = recordLabel, catalogNumber = catalogNumber,
            originalReleaseDate = originalReleaseDate,
        )
    }

    @Serializable
    private data class CueFileDto(
        val ref: String,
        val tracks: List<CueTrackDto> = emptyList(),
    ) {
        fun toModel() = LocalCueFile(ref, tracks.map { it.toModel() })
    }

    @Serializable
    private data class CueTrackDto(
        val num: Int,
        val audio: Boolean = true,
        val title: String? = null,
        val performer: String? = null,
        val idx01Ms: Long? = null,
        val idx00F75: Long? = null,
        val idx01F75: Long? = null,
        val pregap75: Long? = null,
        val postgap75: Long? = null,
        val writer: String? = null,
        val isrc: String? = null,
    ) {
        fun toModel() = LocalCueTrack(
            number = num, isAudio = audio, title = title, performer = performer,
            index01Ms = idx01Ms, index00Frames75 = idx00F75, index01Frames75 = idx01F75,
            pregapFrames75 = pregap75, postgapFrames75 = postgap75,
            songWriter = writer, isrc = isrc,
        )
    }

    private fun LocalCueSheet.toDto() = CueSheetDto(
        title = title, performer = performer, genre = genre, year = year,
        files = files.map { f ->
            CueFileDto(
                ref = f.reference,
                tracks = f.tracks.map { t ->
                    CueTrackDto(
                        num = t.number, audio = t.isAudio, title = t.title, performer = t.performer,
                        idx01Ms = t.index01Ms, idx00F75 = t.index00Frames75, idx01F75 = t.index01Frames75,
                        pregap75 = t.pregapFrames75, postgap75 = t.postgapFrames75,
                        writer = t.songWriter, isrc = t.isrc,
                    )
                },
            )
        },
        copyright = copyright, discId = discId, comment = comment,
        recordLabel = recordLabel, catalogNumber = catalogNumber,
        originalReleaseDate = originalReleaseDate,
    )

    @Serializable
    private data class M3uEntryDto(val r: String, val t: String? = null, val d: Long? = null)

    @Serializable
    private data class SidecarPayloadDto(
        val type: String,
        val legacyEncoding: String? = null,
        val cue: CueSheetDto? = null,
        val playlist: List<M3uEntryDto>? = null,
        val sacdIso: SacdDiscDto? = null,
        val encryptedReason: String? = null,
    )
}
