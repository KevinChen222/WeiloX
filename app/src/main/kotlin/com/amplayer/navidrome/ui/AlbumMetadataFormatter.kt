package com.amplayer.navidrome.ui

import android.content.Context
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.AudioFormat
import com.amplayer.navidrome.core.model.AudioQualityBadge
import com.amplayer.navidrome.core.model.DolbyAtmosCodecMatcher
import com.amplayer.navidrome.core.model.DolbyAtmosCodecProfile
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.media.probe.AudioCodec
import com.amplayer.navidrome.core.playback.media.probe.AudioTrackInfo
import com.amplayer.navidrome.core.playback.media.probe.AudioTrackProfile
import com.amplayer.navidrome.ui.album.AlbumDetailMetadataHelper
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
    private val GENRE_DELIMITER_REGEX = Regex("""[/\uFF0F,\uFF0C;\uFF1B\u3001\u00B7\u2022|\u0000]+""")
    private val MULTIPLE_SPACES_REGEX = Regex("""\s+""")

    /** Caps header genres to 1 under dual quality badges so metadata fits without truncation. */
    fun resolveAlbumHeaderMaxGenres(qualityBadgeCount: Int): Int =
        if (qualityBadgeCount >= 2) 1 else MAX_DISPLAY_GENRES

    /**
     * Resolves at most [maxGenres] clean, deduplicated genre labels from [albumGenres] (falling
     * back to [fallbackSongGenres] when the album carries no genres). Multi-genre entries joined
     * by common delimiters are split, trimmed, and deduplicated case-insensitively while
     * preserving original casing and first-seen order.
     */
    fun resolveDisplayGenres(
        albumGenres: List<String>, fallbackSongGenres: List<String> = emptyList(),
        maxGenres: Int = MAX_DISPLAY_GENRES,
    ): List<String> {
        val cap = maxGenres.coerceAtLeast(0)
        if (cap == 0) return emptyList()

        val fromAlbum = extractUniqueGenres(albumGenres, cap)
        if (fromAlbum.isNotEmpty()) return fromAlbum
        return extractUniqueGenres(fallbackSongGenres, cap)
    }

    /**
     * Formats up to [maxGenres] genres joined with [separator], or
     * returns `null` when no valid genre exists.
     */
    fun formatDisplayGenres(
        albumGenres: List<String>,
        fallbackSongGenres: List<String> = emptyList(),
        maxGenres: Int = MAX_DISPLAY_GENRES,
        separator: String = GENRE_JOIN_SEPARATOR,
    ): String? = resolveDisplayGenres(albumGenres, fallbackSongGenres, maxGenres)
        .takeIf { it.isNotEmpty() }?.joinToString(separator)

    /**
     * Builds the text prefix preceding the audio quality badge in the album header metadata row,
     * omitting missing parts cleanly without dangling separators.
     */
    fun formatMetadataPrefix(
        albumGenres: List<String>,
        year: Int?,
        fallbackSongGenres: List<String> = emptyList(),
        maxGenres: Int = MAX_DISPLAY_GENRES,
        context: Context? = null,
    ): String = buildList {
        formatDisplayGenres(albumGenres, fallbackSongGenres, maxGenres)?.let(::add)
        year?.takeIf { it > 0 }?.let { validYear ->
            add(context?.getString(R.string.bm_year_label, validYear) ?: validYear.toString())
        }
    }.joinToString(METADATA_DOT_SEPARATOR)

    private val ISO_PROBE_SUFFIXES = setOf("m4a", "mp4", "m4b")
    private val ISO_PROBE_MIMES = setOf("audio/mp4", "video/mp4", "application/mp4", "audio/m4a", "audio/x-m4a")
    private val GENERIC_CONTAINER_LABELS = setOf("M4A", "MP4")

    /**
     * Returns true when [song] is an ISO BMFF container (`.m4a`/`.mp4`/`.m4b`) whose internal
     * elementary-stream codec (ALAC / AAC / Dolby Atmos) is not yet known from metadata alone.
     */
    fun isOpaqueIsoContainer(song: Song): Boolean {
        if (song.sourceQualityBadge is AudioQualityBadge.DolbyAtmos || song.sourceQualityBadge.isLossless) {
            return false
        }
        if (AudioFormat.extractCodecsParam(song.contentType) != null) return false
        val ext = song.suffix?.trim()?.lowercase(Locale.ROOT)?.removePrefix(".")
            ?: AudioFormat.extractExtensionFromPath(song.path)
        val baseMime = song.contentType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)
        return (ext != null && ext in ISO_PROBE_SUFFIXES) || (baseMime != null && baseMime in ISO_PROBE_MIMES)
    }

    /**
     * Picks at most one representative track from [songs] that benefits from audio-track probing
     * (ISO BMFF `.m4a`/`.mp4` containers whose internal codec/audio bitrate cannot be distinguished
     * from `audio/mp4`, prioritizing the highest known sample rate, or local lossy files whose
     * cached bitrate may need track-level confirmation).
     * Returns `null` when album quality is already conclusively all-Dolby Atmos or Hi-Res Lossless.
     */
    fun selectSongForQualityProbe(songs: List<Song>): Song? {
        if (songs.isEmpty()) return null
        if (songs.all { it.sourceQualityBadge is AudioQualityBadge.DolbyAtmos } ||
            songs.any { it.sourceQualityBadge is AudioQualityBadge.HiResLossless }
        ) {
            return null
        }
        val isoCandidates = songs.filter(::isOpaqueIsoContainer)
        if (isoCandidates.isNotEmpty()) {
            return isoCandidates.maxByOrNull { it.samplingRateHz ?: -1 }
        }

        return songs
            .filter { song -> song.serverId.isLocalFolderId && !song.sourceQualityBadge.isLossless }
            .maxByOrNull { it.samplingRateHz ?: -1 }
    }

    fun selectPrimaryProbedTrack(tracks: List<AudioTrackInfo>): AudioTrackInfo? =
        tracks.firstOrNull { it.dolbyAtmos == true || it.profile in ATMOS_TRACK_PROFILES }
            ?: tracks.firstOrNull { it.codec != AudioCodec.UNKNOWN }
            ?: tracks.firstOrNull()

    /**
     * Resolves a single song's [AudioQualityBadge], preferring probed audio-track codec,
     * sample rate, Atmos signaling, and audio-only bitrate over library container/file estimates.
     */
    fun resolveSongQualityBadge(
        song: Song,
        probedTrack: AudioTrackInfo? = null,
        allowDolbyAtmos: Boolean = true,
    ): AudioQualityBadge {
        val effectiveSuffix = song.suffix?.takeIf { it.isNotBlank() }
            ?: AudioFormat.extractExtensionFromPath(song.path)
        if (probedTrack == null) {
            val base = song.sourceQualityBadge
            if (allowDolbyAtmos || base !is AudioQualityBadge.DolbyAtmos) {
                return base
            }
            val detectedAtmos = DolbyAtmosCodecMatcher.detect(
                suffix = effectiveSuffix,
                contentType = song.contentType,
            )
            val fallbackLabel = when (detectedAtmos) {
                DolbyAtmosCodecProfile.EAC3_JOC -> "EAC-3"
                DolbyAtmosCodecProfile.AC4_IMS, DolbyAtmosCodecProfile.AC4_A_JOC -> "AC-4"
                null -> AudioFormat.resolveKnownCodecLabel(effectiveSuffix, song.contentType)
            }
            return AudioQualityBadge.Lossy(
                format = song.audioFormat,
                bitRateKbps = song.bitRateKbps,
                codecLabel = fallbackLabel,
            )
        }

        val isAtmos = probedTrack.dolbyAtmos == true ||
            probedTrack.profile in ATMOS_TRACK_PROFILES ||
            DolbyAtmosCodecMatcher.isDolbyAtmos(
                suffix = effectiveSuffix,
                contentType = probedTrack.sampleMimeType ?: song.contentType,
            )
        if (allowDolbyAtmos && isAtmos) return AudioQualityBadge.DolbyAtmos

        val audioBitRateKbps = AudioFormat.bpsToRoundedKbps(probedTrack.averageBitrateBps)
            ?: song.bitRateKbps?.takeIf { it > 0 }
        val bitDepth = probedTrack.bitDepth?.takeIf { it > 0 } ?: song.bitDepth
        val sampleRateHz = probedTrack.sampleRateHz?.takeIf { it > 0 } ?: song.samplingRateHz

        val isDsdSource = probedTrack.codec == AudioCodec.DSD ||
            probedTrack.codec == AudioCodec.DST ||
            song.isDsdAudio
        val (sourceFormat, isLosslessSource, codecLabel) = when (probedTrack.codec) {
            AudioCodec.FLAC -> Triple(AudioFormat.FLAC, true, null)
            AudioCodec.ALAC -> Triple(AudioFormat.ALAC, true, null)
            AudioCodec.PCM -> Triple(AudioFormat.WAV, true, null)
            AudioCodec.DSD, AudioCodec.DST -> Triple(AudioFormat.UNKNOWN, true, "DSD")
            AudioCodec.APE -> Triple(AudioFormat.UNKNOWN, true, "APE")
            AudioCodec.TRUEHD -> Triple(AudioFormat.UNKNOWN, true, "TrueHD")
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
                val base = resolveSongQualityBadge(
                    song = song,
                    probedTrack = null,
                    allowDolbyAtmos = allowDolbyAtmos,
                )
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
            isDsdSource = isDsdSource,
        )
    }

    private data class ResolvedAlbumTrack(
        val song: Song,
        val probedTrack: AudioTrackInfo?,
        val badge: AudioQualityBadge,
        val effectiveSampleRateHz: Int,
        val effectiveBitRateKbps: Int,
    )

    private fun isUnknownPlaceholder(badge: AudioQualityBadge): Boolean =
        badge is AudioQualityBadge.Lossy && badge.format == AudioFormat.UNKNOWN && badge.codecLabel.isNullOrBlank()

    private fun isGenericContainer(badge: AudioQualityBadge): Boolean =
        badge is AudioQualityBadge.Lossy && badge.format == AudioFormat.UNKNOWN && badge.codecLabel in GENERIC_CONTAINER_LABELS

    /**
     * Resolves the representative audio quality badge for an album's tracks:
     * - Dolby Atmos is shown **only** when every track in the album is Dolby Atmos.
     * - Otherwise determined by the highest-sample-rate track (bit-depth independent):
     *   qualifying lossless tracks (`>= 88.2 kHz` or DSD -> Hi-Res Lossless; `>= 44.1 kHz` or
     *   unknown-rate lossless -> Lossless) take precedence over lossy tracks, and among lossy
     *   tracks the highest-sample-rate concrete codec wins (ignoring unknown `"Audio"` placeholders).
     */
    fun resolveAlbumQualityBadge(
        songs: List<Song>,
        probedTracksBySongId: Map<String, AudioTrackInfo> = emptyMap(),
    ): AudioQualityBadge? {
        if (songs.isEmpty()) return null
        val resolved = songs.map { song ->
            val probed = probedTracksBySongId[song.id]
            val badge = resolveSongQualityBadge(song, probed)
            val sampleRateHz = probed?.sampleRateHz?.takeIf { it > 0 }
                ?: song.samplingRateHz?.takeIf { it > 0 }
                ?: 0
            val bitRateKbps = AudioFormat.bpsToRoundedKbps(probed?.averageBitrateBps)
                ?: song.bitRateKbps?.takeIf { it > 0 }
                ?: 0
            ResolvedAlbumTrack(
                song = song,
                probedTrack = probed,
                badge = badge,
                effectiveSampleRateHz = sampleRateHz,
                effectiveBitRateKbps = bitRateKbps,
            )
        }

        if (resolved.all { it.badge is AudioQualityBadge.DolbyAtmos }) {
            return AudioQualityBadge.DolbyAtmos
        }

        val nonDolby = resolved.filter { it.badge !is AudioQualityBadge.DolbyAtmos }

        val losslessCandidates = nonDolby.filter { it.badge.isLossless }
        if (losslessCandidates.isNotEmpty()) {
            var best = losslessCandidates.first()
            for (i in 1 until losslessCandidates.size) {
                val cand = losslessCandidates[i]
                val candIsHiRes = cand.badge is AudioQualityBadge.HiResLossless
                val bestIsHiRes = best.badge is AudioQualityBadge.HiResLossless
                if ((candIsHiRes && !bestIsHiRes) ||
                    (candIsHiRes == bestIsHiRes && cand.effectiveSampleRateHz > best.effectiveSampleRateHz)
                ) {
                    best = cand
                }
            }
            return best.badge
        }

        fun pickBestLossy(candidates: List<ResolvedAlbumTrack>): AudioQualityBadge? {
            var best: ResolvedAlbumTrack? = null
            for (cand in candidates) {
                if (isUnknownPlaceholder(cand.badge)) continue
                val current = best
                if (current == null) {
                    best = cand
                    continue
                }
                val better = when {
                    cand.effectiveSampleRateHz != current.effectiveSampleRateHz ->
                        cand.effectiveSampleRateHz > current.effectiveSampleRateHz
                    isGenericContainer(cand.badge) != isGenericContainer(current.badge) ->
                        !isGenericContainer(cand.badge)
                    cand.effectiveBitRateKbps != current.effectiveBitRateKbps ->
                        cand.effectiveBitRateKbps > current.effectiveBitRateKbps
                    else -> false
                }
                if (better) best = cand
            }
            return best?.badge
        }

        pickBestLossy(nonDolby)?.let { return it }

        // If every non-Dolby track lacked codec metadata, fall back to the Dolby tracks' underlying
        // lossy codec + bitrate so a partial-Dolby album never displays Dolby Atmos.
        val dolbyAsNonAtmos = resolved
            .filter { it.badge is AudioQualityBadge.DolbyAtmos }
            .map { track ->
                track.copy(
                    badge = resolveSongQualityBadge(
                        song = track.song,
                        probedTrack = track.probedTrack,
                        allowDolbyAtmos = false,
                    ),
                )
            }
        return pickBestLossy(dolbyAsNonAtmos)
    }

    /**
     * Resolves single or dual album quality badges (spatial Dolby Atmos paired with Lossless or
     * Hi-Res Lossless when both apply; single badge otherwise).
     */
    fun resolveAlbumQualityBadges(
        songs: List<Song>, probedTracksBySongId: Map<String, AudioTrackInfo> = emptyMap(), album: Album? = null,
    ): List<AudioQualityBadge> = AlbumQualityBadgeResolver.resolve(
        songs = songs, primaryResolvedBadge = resolveAlbumQualityBadge(songs, probedTracksBySongId),
        probedTracksBySongId = probedTracksBySongId, album = album,
    )

    fun resolveAlbumQualityBadges(
        songs: List<Song>, primaryResolvedBadge: AudioQualityBadge?, album: Album? = null,
    ): List<AudioQualityBadge> = AlbumQualityBadgeResolver.resolve(
        songs = songs, primaryResolvedBadge = primaryResolvedBadge, album = album,
    )

    /** Maps an [AudioQualityBadge] to its localized compact album metadata label. */
    fun resolveQualityLabel(
        badge: AudioQualityBadge?,
        hiResLosslessLabel: String = "Hi-Res Lossless",
        losslessLabel: String = "Lossless",
    ): String? = when (badge) {
        is AudioQualityBadge.DolbyAtmos -> "Dolby Atmos"
        is AudioQualityBadge.HiResLossless -> hiResLosslessLabel
        is AudioQualityBadge.Lossless -> losslessLabel
        null -> null
        else -> badge.label
    }

    fun resolveQualityLabel(context: Context, badge: AudioQualityBadge?): String? = resolveQualityLabel(
        badge = badge,
        hiResLosslessLabel = context.getString(R.string.player_badge_hi_res_lossless),
        losslessLabel = context.getString(R.string.player_badge_lossless),
    )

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
     * Formats the bottom album summary line, omitting duration when track durations are unavailable.
     */
    fun formatAlbumFooterSummary(
        songCount: Int,
        totalDurationMs: Long,
        context: Context? = null,
    ): String {
        if (songCount <= 0) return ""
        val safeDurationMs = totalDurationMs.coerceAtLeast(0L)
        if (safeDurationMs == 0L) {
            return context?.resources?.getQuantityString(R.plurals.bm_songs_count_plural, songCount, songCount)
                ?: if (songCount == 1) "1 Song" else "$songCount Songs"
        }
        val totalMinutes = (safeDurationMs / 60_000L).coerceAtLeast(1L)
        return context?.resources?.getQuantityString(
            R.plurals.bm_songs_count_with_minutes_plural,
            songCount,
            songCount,
            totalMinutes,
        ) ?: if (songCount == 1) "1 Song · About $totalMinutes min" else "$songCount Songs · About $totalMinutes min"
    }

    fun formatPagedAlbumFooterSummary(
        loadedSongCount: Int, albumTotalSongCount: Int, hasMoreSongs: Boolean,
        totalDurationMs: Long, context: Context? = null,
    ): String = AlbumDetailMetadataHelper.formatPagedAlbumFooterSummary(
        loadedSongCount, albumTotalSongCount, hasMoreSongs, totalDurationMs, context,
    )

    fun resolveAlbumExplicit(album: Album, songs: List<Song>): Boolean =
        AlbumDetailMetadataHelper.resolveAlbumExplicit(album.isExplicit, songs)

    fun deduplicateRecordLabelAgainstCopyright(recordLabel: String?, copyright: String?): String? =
        AlbumDetailMetadataHelper.deduplicateRecordLabelAgainstCopyright(recordLabel, copyright)

    /** Normalizes optional album description (safe HTML entity/tag cleanup); null when blank. */
    fun normalizeAlbumDescription(rawDescription: String?): String? =
        AlbumDetailMetadataHelper.normalizeAlbumDescriptionHtml(rawDescription)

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
        val rawLabel = clean(album.recordLabel) ?: songs.firstNotNullOfOrNull { clean(it.recordLabel) }
        val label = deduplicateRecordLabelAgainstCopyright(rawLabel, album.copyright)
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
