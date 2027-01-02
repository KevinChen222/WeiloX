package com.amplayer.navidrome.local

import com.amplayer.navidrome.core.mediacontainer.SacdAreaInfo
import com.amplayer.navidrome.core.mediacontainer.SacdAreaType
import com.amplayer.navidrome.core.mediacontainer.SacdFrameFormat
import com.amplayer.navidrome.core.mediacontainer.SacdIsoDiscInfo
import com.amplayer.navidrome.core.mediacontainer.SacdTrackInfo
import kotlinx.serialization.Serializable

/**
 * Serializable DTO projection for [SacdIsoDiscInfo] stored in `local_scan_sidecar_cache`.
 */
@Serializable
internal data class SacdDiscDto(
    val sectorSize: Int,
    val dataOffset: Int = 0,
    val hybrid: Boolean = false,
    val encrypted: Boolean = false,
    val encReason: String? = null,
    val albumTitle: String? = null,
    val albumArtist: String? = null,
    val albumPub: String? = null,
    val albumCopy: String? = null,
    val discTitle: String? = null,
    val discArtist: String? = null,
    val discPub: String? = null,
    val discCopy: String? = null,
    val albumCat: String? = null,
    val discCat: String? = null,
    val discSeq: Int = 1,
    val setSize: Int = 1,
    val year: Int? = null,
    val month: Int? = null,
    val day: Int? = null,
    val genre: String? = null,
    val areas: List<SacdAreaDto> = emptyList(),
) {
    fun toModel() = SacdIsoDiscInfo(
        sectorSize = sectorSize,
        sectorDataOffset = dataOffset,
        isHybrid = hybrid,
        isEncrypted = encrypted,
        encryptionReason = encReason,
        albumTitle = albumTitle,
        albumArtist = albumArtist,
        albumPublisher = albumPub,
        albumCopyright = albumCopy,
        discTitle = discTitle,
        discArtist = discArtist,
        discPublisher = discPub,
        discCopyright = discCopy,
        albumCatalogNumber = albumCat,
        discCatalogNumber = discCat,
        discSequenceNumber = discSeq,
        albumSetSize = setSize,
        releaseYear = year,
        releaseMonth = month,
        releaseDay = day,
        genre = genre,
        areas = areas.mapNotNull { it.toModel() },
    )
}

@Serializable
internal data class SacdAreaDto(
    val type: String,
    val ch: Int,
    val speaker: Int = 0,
    val sr: Int,
    val fmt: Int,
    val maxRate: Long = 0L,
    val totalMs: Long = 0L,
    val startLsn: Long = 0L,
    val endLsn: Long = 0L,
    val tracks: List<SacdTrackDto> = emptyList(),
) {
    fun toModel(): SacdAreaInfo? {
        val areaType = SacdAreaType.fromCode(type) ?: return null
        val frameFormat = SacdFrameFormat.fromCode(fmt) ?: return null
        return SacdAreaInfo(
            areaType = areaType,
            channelCount = ch,
            loudspeakerConfig = speaker,
            sampleRateHz = sr,
            frameFormat = frameFormat,
            maxByteRate = maxRate,
            totalPlaytimeMs = totalMs,
            trackStartLsn = startLsn,
            trackEndLsn = endLsn,
            tracks = tracks.mapNotNull { it.toModel() },
        )
    }
}

@Serializable
internal data class SacdTrackDto(
    val num: Int,
    val type: String,
    val startLsn: Long,
    val lenLsn: Long,
    val startF75: Long,
    val durMs: Long,
    val title: String? = null,
    val performer: String? = null,
    val songwriter: String? = null,
    val composer: String? = null,
    val arranger: String? = null,
    val msg: String? = null,
    val extraMsg: String? = null,
    val isrc: String? = null,
    val ch: Int,
    val sr: Int,
    val fmt: Int,
) {
    fun toModel(): SacdTrackInfo? {
        val areaType = SacdAreaType.fromCode(type) ?: return null
        val frameFormat = SacdFrameFormat.fromCode(fmt) ?: return null
        return SacdTrackInfo(
            trackNumber = num,
            areaType = areaType,
            startLsn = startLsn,
            lengthLsn = lenLsn,
            startTimeFrames75 = startF75,
            durationMs = durMs,
            title = title,
            performer = performer,
            songwriter = songwriter,
            composer = composer,
            arranger = arranger,
            message = msg,
            extraMessage = extraMsg,
            isrc = isrc,
            channelCount = ch,
            sampleRateHz = sr,
            frameFormat = frameFormat,
        )
    }
}

internal fun SacdIsoDiscInfo.toSacdDto() = SacdDiscDto(
    sectorSize = sectorSize,
    dataOffset = sectorDataOffset,
    hybrid = isHybrid,
    encrypted = isEncrypted,
    encReason = encryptionReason,
    albumTitle = albumTitle,
    albumArtist = albumArtist,
    albumPub = albumPublisher,
    albumCopy = albumCopyright,
    discTitle = discTitle,
    discArtist = discArtist,
    discPub = discPublisher,
    discCopy = discCopyright,
    albumCat = albumCatalogNumber,
    discCat = discCatalogNumber,
    discSeq = discSequenceNumber,
    setSize = albumSetSize,
    year = releaseYear,
    month = releaseMonth,
    day = releaseDay,
    genre = genre,
    areas = areas.map { a ->
        SacdAreaDto(
            type = a.areaType.code,
            ch = a.channelCount,
            speaker = a.loudspeakerConfig,
            sr = a.sampleRateHz,
            fmt = a.frameFormat.code,
            maxRate = a.maxByteRate,
            totalMs = a.totalPlaytimeMs,
            startLsn = a.trackStartLsn,
            endLsn = a.trackEndLsn,
            tracks = a.tracks.map { t ->
                SacdTrackDto(
                    num = t.trackNumber,
                    type = t.areaType.code,
                    startLsn = t.startLsn,
                    lenLsn = t.lengthLsn,
                    startF75 = t.startTimeFrames75,
                    durMs = t.durationMs,
                    title = t.title,
                    performer = t.performer,
                    songwriter = t.songwriter,
                    composer = t.composer,
                    arranger = t.arranger,
                    msg = t.message,
                    extraMsg = t.extraMessage,
                    isrc = t.isrc,
                    ch = t.channelCount,
                    sr = t.sampleRateHz,
                    fmt = t.frameFormat.code,
                )
            },
        )
    },
)
