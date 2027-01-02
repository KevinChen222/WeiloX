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
 * Offline-first SSOT table for Albums, strictly isolated by `(serverId, id)`.
 */
@Entity(
    tableName = "albums",
    primaryKeys = ["serverId", "id"],
    indices = [
        Index(value = ["serverId"]),
        Index(value = ["serverId", "artistId"]),
        Index(value = ["serverId", "isStarred"]),
        Index(value = ["serverId", "createdAtEpochMs"]),
        Index(value = ["serverId", "playCount"]),
        Index(value = ["serverId", "musicFolderId"]),
        Index(value = ["serverId", "title"]),
    ],
)
data class AlbumEntity(
    val serverId: String,
    val id: String,
    val title: String,
    val sortName: String? = null,
    val displayArtist: String,
    val artistId: String? = null,
    val coverArtId: String? = null,
    val year: Int? = null,
    val genres: List<String> = emptyList(),
    val songCount: Int = 0,
    val durationSec: Int = 0,
    val playCount: Long = 0L,
    val isStarred: Boolean = false,
    val starredAtEpochMs: Long? = null,
    val createdAtEpochMs: Long? = null,
    val isCompilation: Boolean = false,
    val discTitles: Map<Int, String> = emptyMap(),
    val musicFolderId: String? = null,
    val copyright: String? = null,
    val recordLabel: String? = null,
    val catalogNumber: String? = null,
    val releaseVersion: String? = null,
    val originalReleaseDate: String? = null,
    val musicBrainzId: String? = null,
    val sourcePayloadJson: String? = null,
    @ColumnInfo(defaultValue = "'[]'")
    val releaseTypes: List<String> = emptyList(),
    val description: String? = null,
    val isExplicit: Boolean? = null,
)

/**
 * Content-backed FTS4 virtual table kept automatically in sync with [AlbumEntity].
 */
@Fts4(
    contentEntity = AlbumEntity::class,
    tokenizer = FtsOptions.TOKENIZER_UNICODE61,
)
@Entity(tableName = "albums_fts")
data class AlbumFtsEntity(
    val title: String,
    val sortName: String?,
    val displayArtist: String,
)

/**
 * Many-to-many join table storing OpenSubsonic multi-value `albumArtists[]` and `artists[]`
 * for an album, preserving original ordering and display names without requiring the artist
 * directory to be synced first.
 */
@Entity(
    tableName = "album_artist_cross_ref",
    primaryKeys = ["serverId", "albumId", "artistId", "role"],
    foreignKeys = [
        ForeignKey(
            entity = AlbumEntity::class,
            parentColumns = ["serverId", "id"],
            childColumns = ["serverId", "albumId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["serverId", "artistId"]),
        Index(value = ["serverId", "albumId", "role", "position"]),
        Index(value = ["albumId"]),
    ],
)
data class AlbumArtistCrossRef(
    val serverId: String,
    val albumId: String,
    val artistId: String,
    val artistName: String,
    val role: String = ROLE_ALBUM_ARTIST,
    val position: Int = 0,
) {
    companion object {
        const val ROLE_ARTIST = "ARTIST"
        const val ROLE_ALBUM_ARTIST = "ALBUM_ARTIST"
    }
}

/**
 * Ordered list membership table backing Paging 3 `AlbumRemoteMediator` for each
 * `(serverId, listType, filterKey)` combination so server-defined ordering (`newest`, `recent`,
 * `frequent`, `byGenre`, `random`, etc.) is faithfully preserved in Room.
 */
@Entity(
    tableName = "album_list_entries",
    primaryKeys = ["serverId", "listType", "filterKey", "albumId"],
    foreignKeys = [
        ForeignKey(
            entity = AlbumEntity::class,
            parentColumns = ["serverId", "id"],
            childColumns = ["serverId", "albumId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["serverId", "listType", "filterKey", "sortOrder"]),
        Index(value = ["serverId", "albumId"]),
    ],
)
data class AlbumListEntryEntity(
    val serverId: String,
    val listType: String,
    val filterKey: String,
    val albumId: String,
    val sortOrder: Int,
)

/**
 * Room projection combining an [AlbumEntity] with its multi-value [AlbumArtistCrossRef] rows.
 * Callers must filter [artistRefs] by `serverId == album.serverId` because Room `@Relation`
 * joins on a single column.
 */
data class AlbumWithRelations(
    @Embedded
    val album: AlbumEntity,
    @Relation(
        parentColumn = "id",
        entityColumn = "albumId",
    )
    val artistRefs: List<AlbumArtistCrossRef>,
)
