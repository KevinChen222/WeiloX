package com.amplayer.navidrome.core.database.entity

import androidx.room.ColumnInfo
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Fts4
import androidx.room.FtsOptions
import androidx.room.Index
import androidx.room.Relation

/**
 * Embedded ReplayGain columns inside [SongEntity]. When all columns are null, Room
 * materializes [SongEntity.replayGain] as `null`.
 */
data class ReplayGainEmbedded(
    val trackGainDb: Double? = null,
    val albumGainDb: Double? = null,
    val trackPeak: Double? = null,
    val albumPeak: Double? = null,
    val baseGainDb: Double? = null,
    val fallbackGainDb: Double? = null,
)

/**
 * Offline-first SSOT table for Songs / Tracks, strictly isolated by `(serverId, id)`.
 * Large structured lyrics payloads are stored separately in [SongLyricsCacheEntity].
 */
@Entity(
    tableName = "songs",
    primaryKeys = ["serverId", "id"],
    indices = [
        Index(value = ["serverId"]),
        Index(value = ["serverId", "albumId", "discNumber", "trackNumber"]),
        Index(value = ["serverId", "artistId"]),
        Index(value = ["serverId", "isStarred"]),
        Index(value = ["serverId", "createdAtEpochMs"]),
        Index(value = ["serverId", "playCount"]),
        Index(value = ["serverId", "musicFolderId"]),
        Index(value = ["serverId", "relativeDirectoryPath"]),
        Index(value = ["serverId", "isHiRes"]),
        Index(value = ["serverId", "suffix"]),
        Index(value = ["serverId", "samplingRateHz"]),
        Index(value = ["serverId", "bitDepth"]),
    ],
)
data class SongEntity(
    val serverId: String,
    val id: String,
    val title: String,
    val albumId: String? = null,
    val albumTitle: String? = null,
    val displayArtist: String,
    val artistId: String? = null,
    val displayAlbumArtist: String? = null,
    val coverArtId: String? = null,
    val trackNumber: Int? = null,
    val discNumber: Int = 1,
    val year: Int? = null,
    val durationMs: Long = 0L,
    val sizeBytes: Long = 0L,
    val suffix: String? = null,
    val contentType: String? = null,
    val bitRateKbps: Int? = null,
    val bitDepth: Int? = null,
    val samplingRateHz: Int? = null,
    val channelCount: Int? = null,
    @Embedded(prefix = "rg_")
    val replayGain: ReplayGainEmbedded? = null,
    val playCount: Long = 0L,
    val isStarred: Boolean = false,
    val starredAtEpochMs: Long? = null,
    val userRating: Int? = null,
    val path: String? = null,
    val musicFolderId: String? = null,
    val isExplicit: Boolean = false,
    val createdAtEpochMs: Long? = null,
    @ColumnInfo(defaultValue = "'[]'")
    val composers: List<String> = emptyList(),
    @ColumnInfo(defaultValue = "''")
    val relativeDirectoryPath: String = "",
    @ColumnInfo(defaultValue = "''")
    val fileName: String = "",
    @ColumnInfo(defaultValue = "0")
    val isHiRes: Boolean = false,
    val recordLabel: String? = null,
    val catalogNumber: String? = null,
    val releaseVersion: String? = null,
    val originalReleaseDate: String? = null,
    val musicBrainzId: String? = null,
    val dynamicRangeDr: Int? = null,
    val dynamicRangeSource: String? = null,
    val cueFrameRate75Start: Long? = null,
    val cueFrameRate75End: Long? = null,
    val cuePregapFrames75: Long? = null,
    val bpm: Int? = null,
    val playedAtEpochMs: Long? = null,
    val sourcePayloadJson: String? = null,
)

/**
 * Content-backed FTS4 virtual table kept automatically in sync with [SongEntity].
 */
@Fts4(
    contentEntity = SongEntity::class,
    tokenizer = FtsOptions.TOKENIZER_UNICODE61,
)
@Entity(tableName = "songs_fts")
data class SongFtsEntity(
    val title: String,
    val albumTitle: String?,
    val displayArtist: String,
    val displayAlbumArtist: String?,
)

/**
 * Many-to-many join table storing OpenSubsonic multi-value `artists[]` and `albumArtists[]`
 * for each song, enabling multi-artist navigation on collaborations.
 */
@Entity(
    tableName = "song_artist_cross_ref",
    primaryKeys = ["serverId", "songId", "artistId", "role"],
    foreignKeys = [
        ForeignKey(
            entity = SongEntity::class,
            parentColumns = ["serverId", "id"],
            childColumns = ["serverId", "songId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["serverId", "artistId"]),
        Index(value = ["serverId", "songId", "role", "position"]),
        Index(value = ["songId"]),
    ],
)
data class SongArtistCrossRef(
    val serverId: String,
    val songId: String,
    val artistId: String,
    val artistName: String,
    val role: String = ROLE_ARTIST,
    val position: Int = 0,
) {
    companion object {
        const val ROLE_ARTIST = "ARTIST"
        const val ROLE_ALBUM_ARTIST = "ALBUM_ARTIST"
    }
}

/**
 * Many-to-many join table storing OpenSubsonic multi-value `genres[]` per song.
 */
@Entity(
    tableName = "song_genre_cross_ref",
    primaryKeys = ["serverId", "songId", "genreName"],
    foreignKeys = [
        ForeignKey(
            entity = SongEntity::class,
            parentColumns = ["serverId", "id"],
            childColumns = ["serverId", "songId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["serverId", "genreName"]),
        Index(value = ["serverId", "songId", "position"]),
        Index(value = ["songId"]),
    ],
)
data class SongGenreCrossRef(
    val serverId: String,
    val songId: String,
    val genreName: String,
    val position: Int = 0,
)

/**
 * Room projection combining a [SongEntity] with its multi-value artist and genre cross-refs.
 * Callers must filter child lists by `serverId == song.serverId` because Room `@Relation`
 * joins on a single column.
 */
data class SongWithRelations(
    @Embedded
    val song: SongEntity,
    @Relation(
        parentColumn = "id",
        entityColumn = "songId",
    )
    val artistRefs: List<SongArtistCrossRef>,
    @Relation(
        parentColumn = "id",
        entityColumn = "songId",
    )
    val genreRefs: List<SongGenreCrossRef>,
)
