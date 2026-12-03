package com.amplayer.navidrome.ui

import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.AudioFormat
import com.amplayer.navidrome.core.model.AudioQualityBadge
import com.amplayer.navidrome.core.model.DolbyAtmosCodecMatcher
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.media.probe.AudioCodec
import com.amplayer.navidrome.core.playback.media.probe.AudioTrackInfo
import com.amplayer.navidrome.core.playback.media.probe.AudioTrackProfile
import java.util.Locale

/**
 * Pure Kotlin formatting helpers for the Album Detail header metadata row, optional album
 * description, track index labels, and footer summary.
 */
internal object AlbumMetadataFormatter {
    const val MAX_DISPLAY_GENRES: Int = 2
    const val GENRE_JOIN_SEPARATOR: String = " / "
    const val METADATA_DOT_SEPARATOR: String = " · "

    // Common multi-genre delimiters: ASCII/full-width slash, comma, semicolon, ideographic comma,
    // middle dot / bullet, vertical bar, and ID3v2.4 NUL separator. Deliberately excludes `&` and
    // `-` so genres like "R&B", "Rock & Roll", "Hip-Hop", and "K-Pop" remain intact.
    private val GENRE_DELIMITER_REGEX = Regex("""[/／,，;；、·•|\u0000]+""")
    private val MULTIPLE_SPACES_REGEX = Regex("""\s+""")
    private val MULTIPLE_NEWLINES_REGEX = Regex("""\n{3,}""")

    /**
     * Resolves at most [maxGenres] clean, deduplicated genre labels from [albumGenres] (falling
     * back to [fallbackSongGenres] when the album carries no genres). Multi-genre entries joined
     * by common delimiters are split, trimmed, and deduplicated case-insensitively while
     * preserving original casing and first-seen order.
     */
    fun resolveDisplayGenres(
        albumGenres: List<String>,
        fallbackSongGenres: List<String> = emptyList(),
        maxGenres: Int = MAX_DISPLAY_GENRES,
    ): List<String> {
        val cap = maxGenres.coerceAtLeast(0)
        if (cap == 0) return emptyList()

        val fromAlbum = extractUniqueGenres(albumGenres, cap)
        if (fromAlbum.isNotEmpty()) return fromAlbum
        return extractUniqueGenres(fallbackSongGenres, cap)
    }

    /**
     * Formats up to [maxGenres] genres joined with [separator] (e.g. `"国语流行 / 电子"`), or
     * returns `null` when no valid genre exists.
     */
    fun formatDisplayGenres(
        albumGenres: List<String>,
        fallbackSongGenres: List<String> = emptyList(),
        maxGenres: Int = MAX_DISPLAY_GENRES,
        separator: String = GENRE_JOIN_SEPARATOR,
    ): String? {
        val resolved = resolveDisplayGenres(
            albumGenres = albumGenres,
            fallbackSongGenres = fallbackSongGenres,
            maxGenres = maxGenres,
        )
        return resolved.takeIf { it.isNotEmpty() }?.joinToString(separator)
    }

    /**
     * Builds the text prefix preceding the audio quality badge in the album header metadata row:
     * `"曲风1 / 曲风2 · 2015年"`, omitting missing parts cleanly without dangling separators.
     */
    fun formatMetadataPrefix(
        albumGenres: List<String>,
        year: Int?,
        fallbackSongGenres: List<String> = emptyList(),
        maxGenres: Int = MAX_DISPLAY_GENRES,
    ): String = buildList {
        formatDisplayGenres(
            albumGenres = albumGenres,
            fallbackSongGenres = fallbackSongGenres,
            maxGenres = maxGenres,
        )?.let(::add)
        year?.takeIf { it > 0 }?.let { add("${it}年") }
    }.joinToString(METADATA_DOT_SEPARATOR)

    private val ISO_PROBE_SUFFIXES = setOf("m4a", "mp4", "m4b")
    private val ISO_PROBE_MIMES = setOf("audio/mp4", "video/mp4", "application/mp4", "audio/m4a", "audio/x-m4a")
    private val GENERIC_CONTAINER_LABELS = setOf("M4A", "MP4")

    /**
     * Picks at most one representative track from [songs] that benefits from audio-track probing
     * (ISO BMFF `.m4a`/`.mp4` containers whose internal codec/audio bitrate cannot be distinguished
     * from `audio/mp4`, or local lossy files whose cached bitrate may need track-level confirmation).
     * Returns `null` when album quality is already conclusively Dolby Atmos or Hi-Res Lossless.
     */
    fun selectSongForQualityProbe(songs: List<Song>): Song? {
        if (songs.isEmpty()) return null
        if (songs.any { it.sourceQualityBadge is AudioQualityBadge.DolbyAtmos || it.sourceQualityBadge is AudioQualityBadge.HiResLossless }) {
            return null
        }
        val isoCandidate = songs.firstOrNull { song ->
            val ext = song.suffix?.trim()?.lowercase(Locale.ROOT)?.removePrefix(".")
                ?: AudioFormat.extractExtensionFromPath(song.path)
            val baseMime = song.contentType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)
            (ext != null && ext in ISO_PROBE_SUFFIXES) || (baseMime != null && baseMime in ISO_PROBE_MIMES)
        }
        if (isoCandidate != null) return isoCandidate

        return songs.firstOrNull { song ->
            song.serverId.isLocalFolderId && !song.sourceQualityBadge.isLossless
        }
    }

    fun selectPrimaryProbedTrack(tracks: List<AudioTrackInfo>): AudioTrackInfo? =
        tracks.firstOrNull { it.dolbyAtmos == true || it.profile in ATMOS_TRACK_PROFILES }
            ?: tracks.firstOrNull { it.codec != AudioCodec.UNKNOWN }
            ?: tracks.firstOrNull()

    /**
     * Resolves a single song's [AudioQualityBadge], preferring probed audio-track codec, bit depth,
     * sample rate, Atmos signaling, and audio-only bitrate over library container/file estimates.
     */
    fun resolveSongQualityBadge(
        song: Song,
        probedTrack: AudioTrackInfo? = null,
    ): AudioQualityBadge {
        if (probedTrack == null) return song.sourceQualityBadge

        val effectiveSuffix = song.suffix?.takeIf { it.isNotBlank() }
            ?: AudioFormat.extractExtensionFromPath(song.path)
        val isAtmos = probedTrack.dolbyAtmos == true ||
            probedTrack.profile in ATMOS_TRACK_PROFILES ||
            DolbyAtmosCodecMatcher.isDolbyAtmos(
                suffix = effectiveSuffix,
                contentType = probedTrack.sampleMimeType ?: song.contentType,
            )
        if (isAtmos) return AudioQualityBadge.DolbyAtmos

        val audioBitRateKbps = AudioFormat.bpsToRoundedKbps(probedTrack.averageBitrateBps)
            ?: song.bitRateKbps?.takeIf { it > 0 }
        val bitDepth = probedTrack.bitDepth?.takeIf { it > 0 } ?: song.bitDepth
        val sampleRateHz = probedTrack.sampleRateHz?.takeIf { it > 0 } ?: song.samplingRateHz

        val (sourceFormat, isLosslessSource, codecLabel) = when (probedTrack.codec) {
            AudioCodec.FLAC -> Triple(AudioFormat.FLAC, true, null)
            AudioCodec.ALAC -> Triple(AudioFormat.ALAC, true, null)
            AudioCodec.PCM -> Triple(AudioFormat.WAV, true, null)
            AudioCodec.DSD, AudioCodec.DST, AudioCodec.APE, AudioCodec.TRUEHD ->
                Triple(AudioFormat.UNKNOWN, true, null)
            AudioCodec.AAC -> Triple(AudioFormat.AAC, false, null)
            AudioCodec.MP3 -> Triple(AudioFormat.MP3, false, null)
            AudioCodec.OPUS -> Triple(AudioFormat.OPUS, false, null)
            AudioCodec.VORBIS -> Triple(AudioFormat.OGG, false, null)
            AudioCodec.AC3 -> Triple(AudioFormat.UNKNOWN, false, "AC-3")
            AudioCodec.EAC3 -> Triple(AudioFormat.UNKNOWN, false, "EAC-3")
            AudioCodec.AC4 -> Triple(AudioFormat.UNKNOWN, false, "AC-4")
            AudioCodec.DTS -> Triple(AudioFormat.UNKNOWN, false, "DTS")
            AudioCodec.WMA -> Triple(AudioFormat.UNKNOWN, false, "WMA")
            AudioCodec.MP2 -> Triple(AudioFormat.UNKNOWN, false, "MP2")
            AudioCodec.AMR_NB, AudioCodec.AMR_WB -> Triple(AudioFormat.UNKNOWN, false, "AMR")
            AudioCodec.UNKNOWN -> {
                val base = song.sourceQualityBadge
                return if (base is AudioQualityBadge.Lossy && audioBitRateKbps != null) {
                    base.copy(bitRateKbps = audioBitRateKbps)
                } else {
                    base
                }
            }
        }
        return AudioQualityBadge.resolve(
            sourceFormat = sourceFormat,
            bitRateKbps = audioBitRateKbps,
            bitDepth = bitDepth,
            samplingRateHz = sampleRateHz,
            isDolbyAtmos = false,
            codecLabel = codecLabel,
            isLosslessSource = isLosslessSource,
        )
    }

    /**
     * Resolves the representative audio quality badge for an album's tracks, preferring
     * Dolby Atmos > Hi-Res Lossless > Lossless > first concrete lossy codec > generic container,
     * and ignoring unknown placeholders so generic `"Audio"` is never shown when codec is absent.
     */
    fun resolveAlbumQualityBadge(
        songs: List<Song>,
        probedTracksBySongId: Map<String, AudioTrackInfo> = emptyMap(),
    ): AudioQualityBadge? {
        if (songs.isEmpty()) return null
        var bestHiRes: AudioQualityBadge? = null
        var bestLossless: AudioQualityBadge? = null
        var firstConcreteLossy: AudioQualityBadge? = null
        var firstContainerLossy: AudioQualityBadge? = null
        for (song in songs) {
            when (val badge = resolveSongQualityBadge(song, probedTracksBySongId[song.id])) {
                is AudioQualityBadge.DolbyAtmos -> return badge
                is AudioQualityBadge.HiResLossless -> if (bestHiRes == null) bestHiRes = badge
                is AudioQualityBadge.Lossless -> if (bestLossless == null) bestLossless = badge
                is AudioQualityBadge.Lossy -> {
                    val isUnknownPlaceholder =
                        badge.format == AudioFormat.UNKNOWN && badge.codecLabel.isNullOrBlank()
                    if (!isUnknownPlaceholder) {
                        val isGenericContainer =
                            badge.format == AudioFormat.UNKNOWN && badge.codecLabel in GENERIC_CONTAINER_LABELS
                        if (isGenericContainer) {
                            if (firstContainerLossy == null) firstContainerLossy = badge
                        } else if (firstConcreteLossy == null) {
                            firstConcreteLossy = badge
                        }
                    }
                }
                is AudioQualityBadge.Transcoded -> {
                    if (firstConcreteLossy == null) firstConcreteLossy = badge
                }
            }
        }
        return bestHiRes ?: bestLossless ?: firstConcreteLossy ?: firstContainerLossy
    }

    /**
     * Maps an [AudioQualityBadge] to its localized compact album metadata label.
     */
    fun resolveQualityLabel(badge: AudioQualityBadge?): String? = when (badge) {
        is AudioQualityBadge.DolbyAtmos -> "Dolby Atmos"
        is AudioQualityBadge.HiResLossless -> "高解析度无损"
        is AudioQualityBadge.Lossless -> "无损"
        null -> null
        else -> badge.label
    }

    private val ATMOS_TRACK_PROFILES = setOf(
        AudioTrackProfile.EAC3_JOC,
        AudioTrackProfile.AC4_IMS,
        AudioTrackProfile.AC4_A_JOC,
    )

    /**
     * Formats the displayed track number on an album row using positive metadata [trackNumber],
     * falling back to 1-based [fallbackZeroBasedIndex].
     */
    fun formatTrackNumber(trackNumber: Int?, fallbackZeroBasedIndex: Int): String {
        val number = trackNumber?.takeIf { it > 0 } ?: (fallbackZeroBasedIndex.coerceAtLeast(0) + 1)
        return number.toString()
    }

    /**
     * Formats the bottom album summary line (`"10 首歌曲 · 约 42 分钟"`), omitting duration when
     * track durations are unavailable.
     */
    fun formatAlbumFooterSummary(songCount: Int, totalDurationMs: Long): String {
        if (songCount <= 0) return ""
        val safeDurationMs = totalDurationMs.coerceAtLeast(0L)
        if (safeDurationMs == 0L) {
            return "$songCount 首歌曲"
        }
        val totalMinutes = (safeDurationMs / 60_000L).coerceAtLeast(1L)
        return "$songCount 首歌曲 · 约 $totalMinutes 分钟"
    }

    /**
     * Normalizes optional album editorial description text for the collapsible 2-line preview,
     * returning `null` when empty or whitespace-only.
     */
    fun normalizeAlbumDescription(rawDescription: String?): String? {
        if (rawDescription.isNullOrBlank()) return null
        val normalized = rawDescription
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .trim()
            .replace(MULTIPLE_NEWLINES_REGEX, "\n\n")
        return normalized.takeIf { it.isNotBlank() }
    }

    /**
     * Normalizes optional album copyright tag text for the bottom footer below the track count &
     * duration line, returning `null` when absent or whitespace-only so nothing is rendered.
     */
    fun normalizeAlbumCopyright(rawCopyright: String?): String? {
        if (rawCopyright.isNullOrBlank()) return null
        val normalized = rawCopyright
            .replace("\u0000", "")
            .replace("\uFEFF", "")
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .lineSequence()
            .map { it.trim().replace(MULTIPLE_SPACES_REGEX, " ") }
            .filter { it.isNotEmpty() }
            .joinToString("\n")
        return normalized.takeIf { it.isNotEmpty() }
    }

    data class AudiophileMetadata(
        val recordLabel: String? = null,
        val catalogNumber: String? = null,
        val releaseVersion: String? = null,
        val originalReleaseDate: String? = null,
        val musicBrainzId: String? = null,
        val dynamicRangeDr: Int? = null,
        val dynamicRangeSource: String? = null,
    ) {
        val hasAny: Boolean
            get() = recordLabel != null ||
                catalogNumber != null ||
                releaseVersion != null ||
                originalReleaseDate != null ||
                musicBrainzId != null ||
                dynamicRangeDr != null
    }

    fun resolveAudiophileMetadata(album: Album, songs: List<Song>): AudiophileMetadata {
        fun clean(raw: String?): String? = raw?.trim()?.takeIf { it.isNotEmpty() }
        val label = clean(album.recordLabel) ?: songs.firstNotNullOfOrNull { clean(it.recordLabel) }
        val catalog = clean(album.catalogNumber) ?: songs.firstNotNullOfOrNull { clean(it.catalogNumber) }
        val version = clean(album.releaseVersion) ?: songs.firstNotNullOfOrNull { clean(it.releaseVersion) }
        val origDate = clean(album.originalReleaseDate) ?: songs.firstNotNullOfOrNull { clean(it.originalReleaseDate) }
        val mbid = clean(album.musicBrainzId) ?: songs.firstNotNullOfOrNull { clean(it.musicBrainzId) }
        val drSong = songs.firstOrNull { (it.dynamicRangeDr ?: 0) > 0 }
        return AudiophileMetadata(
            recordLabel = label,
            catalogNumber = catalog,
            releaseVersion = version,
            originalReleaseDate = origDate,
            musicBrainzId = mbid,
            dynamicRangeDr = drSong?.dynamicRangeDr,
            dynamicRangeSource = clean(drSong?.dynamicRangeSource),
        )
    }

    private fun extractUniqueGenres(rawEntries: List<String>, cap: Int): List<String> {
        if (rawEntries.isEmpty() || cap <= 0) return emptyList()
        val seenKeys = HashSet<String>(cap * 2)
        val result = ArrayList<String>(cap)
        for (raw in rawEntries) {
            if (raw.isBlank()) continue
            val parts = GENRE_DELIMITER_REGEX.split(raw)
            for (part in parts) {
                val cleaned = part.trim().replace(MULTIPLE_SPACES_REGEX, " ")
                if (cleaned.isEmpty()) continue
                val key = cleaned.lowercase(Locale.ROOT)
                if (seenKeys.add(key)) {
                    result.add(cleaned)
                    if (result.size >= cap) return result
                }
            }
        }
        return result
    }
}
