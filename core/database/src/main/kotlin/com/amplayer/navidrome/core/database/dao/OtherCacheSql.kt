package com.amplayer.navidrome.core.database.dao

import com.amplayer.navidrome.core.database.DEVICE_PLAYLIST_PREFIX
import com.amplayer.navidrome.core.model.LOCAL_SERVER_ID_PREFIX

/**
 * Shared SQL predicates and statements for "Other Cache" estimation, clearing, and quota eviction.
 *
 * Uses bottom-up `WITH` CTEs (`protected_songs`, `protected_albums`, `protected_artists`) so every
 * query executes in linear time with primary-key lookups instead of correlated nested loops across
 * `artists × albums × songs × 6` tables.
 *
 * Strictly protects:
 * 1. All `local:%` local folder libraries and locally scanned lyrics.
 * 2. `offline_downloads` and referenced songs / albums / artists.
 * 3. `device-playlist:` device playlists, their ordered entries, and referenced songs / albums / artists.
 * 4. `playback_queue_state`, `playback_queue_items`, and referenced songs / albums / artists.
 * 5. `listening_history`, `pending_scrobbles`, `pending_star_mutations`, and `song_lyrics_user_offsets`.
 * 6. Locally starred rows (`songs.isStarred = 1`, `albums.isStarred = 1`, `artists.isStarred = 1`)
 *    and `daily_reco_items` songs, together with their referenced albums / artists.
 */
internal object OtherCacheSql {

    private const val REMOTE_SERVER_FILTER = "serverId NOT GLOB '$LOCAL_SERVER_ID_PREFIX*'"
    private const val OPTIONAL_SERVER_FILTER = "(:serverId IS NULL OR serverId = :serverId)"

    private const val PROTECTED_SONGS_CTE = """
        protected_songs(serverId, songId) AS (
            SELECT serverId, songId FROM offline_downloads
            WHERE serverId NOT GLOB '$LOCAL_SERVER_ID_PREFIX*'
            UNION
            SELECT serverId, songId FROM playlist_song_cross_ref
            WHERE serverId NOT GLOB '$LOCAL_SERVER_ID_PREFIX*'
              AND playlistId GLOB '$DEVICE_PLAYLIST_PREFIX*'
            UNION
            SELECT serverId, songId FROM playback_queue_items
            WHERE serverId NOT GLOB '$LOCAL_SERVER_ID_PREFIX*'
            UNION
            SELECT serverId, songId FROM listening_history
            WHERE serverId NOT GLOB '$LOCAL_SERVER_ID_PREFIX*'
            UNION
            SELECT serverId, songId FROM pending_scrobbles
            WHERE serverId NOT GLOB '$LOCAL_SERVER_ID_PREFIX*'
            UNION
            SELECT serverId, targetId FROM pending_star_mutations
            WHERE serverId NOT GLOB '$LOCAL_SERVER_ID_PREFIX*'
              AND targetType = 'SONG'
            UNION
            SELECT serverId, id FROM songs
            WHERE serverId NOT GLOB '$LOCAL_SERVER_ID_PREFIX*'
              AND isStarred = 1
            UNION
            SELECT serverId, songId FROM daily_reco_items
            WHERE serverId NOT GLOB '$LOCAL_SERVER_ID_PREFIX*'
        )
    """

    private const val PROTECTED_ALBUMS_CTE = """
        protected_albums(serverId, albumId) AS (
            SELECT serverId, albumId FROM offline_downloads
            WHERE serverId NOT GLOB '$LOCAL_SERVER_ID_PREFIX*'
              AND albumId IS NOT NULL
            UNION
            SELECT s.serverId, s.albumId
            FROM protected_songs AS ps
            INNER JOIN songs AS s
                ON s.serverId = ps.serverId AND s.id = ps.songId
            WHERE s.albumId IS NOT NULL
            UNION
            SELECT serverId, sourceId FROM playback_queue_state
            WHERE serverId NOT GLOB '$LOCAL_SERVER_ID_PREFIX*'
              AND sourceId IS NOT NULL
            UNION
            SELECT serverId, targetId FROM pending_star_mutations
            WHERE serverId NOT GLOB '$LOCAL_SERVER_ID_PREFIX*'
              AND targetType = 'ALBUM'
            UNION
            SELECT serverId, id FROM albums
            WHERE serverId NOT GLOB '$LOCAL_SERVER_ID_PREFIX*'
              AND isStarred = 1
        )
    """

    private const val PROTECTED_ARTISTS_CTE = """
        protected_artists(serverId, artistId) AS (
            SELECT s.serverId, s.artistId
            FROM protected_songs AS ps
            INNER JOIN songs AS s
                ON s.serverId = ps.serverId AND s.id = ps.songId
            WHERE s.artistId IS NOT NULL
            UNION
            SELECT sar.serverId, sar.artistId
            FROM protected_songs AS ps
            INNER JOIN songs AS s
                ON s.serverId = ps.serverId AND s.id = ps.songId
            INNER JOIN song_artist_cross_ref AS sar
                ON sar.serverId = s.serverId AND sar.songId = s.id
            UNION
            SELECT a.serverId, a.artistId
            FROM protected_albums AS pa
            INNER JOIN albums AS a
                ON a.serverId = pa.serverId AND a.id = pa.albumId
            WHERE a.artistId IS NOT NULL
            UNION
            SELECT aar.serverId, aar.artistId
            FROM protected_albums AS pa
            INNER JOIN albums AS a
                ON a.serverId = pa.serverId AND a.id = pa.albumId
            INNER JOIN album_artist_cross_ref AS aar
                ON aar.serverId = a.serverId AND aar.albumId = a.id
            UNION
            SELECT serverId, sourceId FROM playback_queue_state
            WHERE serverId NOT GLOB '$LOCAL_SERVER_ID_PREFIX*'
              AND sourceId IS NOT NULL
            UNION
            SELECT serverId, targetId FROM pending_star_mutations
            WHERE serverId NOT GLOB '$LOCAL_SERVER_ID_PREFIX*'
              AND targetType = 'ARTIST'
            UNION
            SELECT serverId, id FROM artists
            WHERE serverId NOT GLOB '$LOCAL_SERVER_ID_PREFIX*'
              AND isStarred = 1
        )
    """

    private const val PROTECTED_SONGS_BY_SERVER_CTE = """
        protected_songs(serverId, songId) AS (
            SELECT serverId, songId FROM offline_downloads
            WHERE serverId = :serverId
            UNION
            SELECT serverId, songId FROM playlist_song_cross_ref
            WHERE serverId = :serverId
              AND playlistId GLOB '$DEVICE_PLAYLIST_PREFIX*'
            UNION
            SELECT serverId, songId FROM playback_queue_items
            WHERE serverId = :serverId
            UNION
            SELECT serverId, songId FROM listening_history
            WHERE serverId = :serverId
            UNION
            SELECT serverId, songId FROM pending_scrobbles
            WHERE serverId = :serverId
            UNION
            SELECT serverId, targetId FROM pending_star_mutations
            WHERE serverId = :serverId
              AND targetType = 'SONG'
            UNION
            SELECT serverId, id FROM songs
            WHERE serverId = :serverId
              AND isStarred = 1
            UNION
            SELECT serverId, songId FROM daily_reco_items
            WHERE serverId = :serverId
        )
    """

    private const val PROTECTED_ALBUMS_BY_SERVER_CTE = """
        protected_albums(serverId, albumId) AS (
            SELECT serverId, albumId FROM offline_downloads
            WHERE serverId = :serverId
              AND albumId IS NOT NULL
            UNION
            SELECT s.serverId, s.albumId
            FROM protected_songs AS ps
            INNER JOIN songs AS s
                ON s.serverId = ps.serverId AND s.id = ps.songId
            WHERE s.albumId IS NOT NULL
            UNION
            SELECT serverId, sourceId FROM playback_queue_state
            WHERE serverId = :serverId
              AND sourceId IS NOT NULL
            UNION
            SELECT serverId, targetId FROM pending_star_mutations
            WHERE serverId = :serverId
              AND targetType = 'ALBUM'
            UNION
            SELECT serverId, id FROM albums
            WHERE serverId = :serverId
              AND isStarred = 1
        )
    """

    const val DELETE_REMOTE_LYRICS_CACHE_SQL = """
        DELETE FROM song_lyrics_cache
        WHERE $REMOTE_SERVER_FILTER AND $OPTIONAL_SERVER_FILTER
    """

    const val DELETE_REMOTE_KEYS_SQL = """
        DELETE FROM remote_keys
        WHERE $REMOTE_SERVER_FILTER AND $OPTIONAL_SERVER_FILTER
    """

    const val DELETE_REMOTE_ALBUM_LIST_ENTRIES_SQL = """
        DELETE FROM album_list_entries
        WHERE $REMOTE_SERVER_FILTER AND $OPTIONAL_SERVER_FILTER
    """

    const val DELETE_REMOTE_GENRES_SQL = """
        DELETE FROM genres
        WHERE $REMOTE_SERVER_FILTER AND $OPTIONAL_SERVER_FILTER
    """

    const val DELETE_REMOTE_MUSIC_FOLDERS_SQL = """
        DELETE FROM music_folders
        WHERE $REMOTE_SERVER_FILTER AND $OPTIONAL_SERVER_FILTER
    """

    const val DELETE_REMOTE_NON_DEVICE_PLAYLISTS_SQL = """
        DELETE FROM playlists
        WHERE $REMOTE_SERVER_FILTER
          AND $OPTIONAL_SERVER_FILTER
          AND id NOT GLOB '$DEVICE_PLAYLIST_PREFIX*'
    """

    // Use `rowid IN (SELECT ... LEFT JOIN ... IS NULL)` instead of row-value `(serverId, id) NOT IN (...)`:
    // SQLite lacks NOT NULL guarantees on CTE columns, so multi-column row-value NOT IN falls back to a
    // full linear scan of the ephemeral protected table on every unprotected row (O(N * M)), whereas the
    // LEFT JOIN anti-join probes an automatic covering index in O(log M) and deletes via direct rowid seek.
    const val DELETE_UNPROTECTED_REMOTE_SONGS_SQL = """
        WITH
        $PROTECTED_SONGS_CTE
        DELETE FROM songs
        WHERE rowid IN (
            SELECT s.rowid
            FROM songs AS s
            LEFT JOIN protected_songs AS ps
                ON ps.serverId = s.serverId AND ps.songId = s.id
            WHERE s.serverId NOT GLOB '$LOCAL_SERVER_ID_PREFIX*'
              AND (:serverId IS NULL OR s.serverId = :serverId)
              AND ps.songId IS NULL
        )
    """

    const val DELETE_UNPROTECTED_REMOTE_ALBUMS_SQL = """
        WITH
        $PROTECTED_SONGS_CTE,
        $PROTECTED_ALBUMS_CTE
        DELETE FROM albums
        WHERE rowid IN (
            SELECT a.rowid
            FROM albums AS a
            LEFT JOIN protected_albums AS pa
                ON pa.serverId = a.serverId AND pa.albumId = a.id
            WHERE a.serverId NOT GLOB '$LOCAL_SERVER_ID_PREFIX*'
              AND (:serverId IS NULL OR a.serverId = :serverId)
              AND pa.albumId IS NULL
        )
    """

    const val DELETE_UNPROTECTED_REMOTE_ARTISTS_SQL = """
        WITH
        $PROTECTED_SONGS_CTE,
        $PROTECTED_ALBUMS_CTE,
        $PROTECTED_ARTISTS_CTE
        DELETE FROM artists
        WHERE rowid IN (
            SELECT a.rowid
            FROM artists AS a
            LEFT JOIN protected_artists AS pa
                ON pa.serverId = a.serverId AND pa.artistId = a.id
            WHERE a.serverId NOT GLOB '$LOCAL_SERVER_ID_PREFIX*'
              AND (:serverId IS NULL OR a.serverId = :serverId)
              AND pa.artistId IS NULL
        )
    """

    const val DELETE_UNPROTECTED_SONGS_BY_IDS_SQL = """
        WITH
        $PROTECTED_SONGS_BY_SERVER_CTE
        DELETE FROM songs
        WHERE serverId = :serverId
          AND $REMOTE_SERVER_FILTER
          AND id IN (:songIds)
          AND id NOT IN (SELECT songId FROM protected_songs)
    """

    const val DELETE_UNPROTECTED_SONGS_FOR_ALBUM_SQL = """
        WITH
        $PROTECTED_SONGS_BY_SERVER_CTE
        DELETE FROM songs
        WHERE serverId = :serverId
          AND $REMOTE_SERVER_FILTER
          AND albumId = :albumId
          AND id NOT IN (SELECT songId FROM protected_songs)
    """

    const val DELETE_UNPROTECTED_ALBUM_BY_ID_SQL = """
        WITH
        $PROTECTED_SONGS_BY_SERVER_CTE,
        $PROTECTED_ALBUMS_BY_SERVER_CTE
        DELETE FROM albums
        WHERE serverId = :serverId
          AND $REMOTE_SERVER_FILTER
          AND id = :albumId
          AND id NOT IN (SELECT albumId FROM protected_albums)
    """

    const val DELETE_REMOTE_NON_DEVICE_PLAYLIST_BY_ID_SQL = """
        DELETE FROM playlists
        WHERE serverId = :serverId
          AND $REMOTE_SERVER_FILTER
          AND id = :playlistId
          AND id NOT GLOB '$DEVICE_PLAYLIST_PREFIX*'
    """

    const val ESTIMATE_REMOTE_LYRICS_BYTES_SQL = """
        SELECT COALESCE(SUM(LENGTH(CAST(rawPayload AS BLOB)) + 160), 0)
        FROM song_lyrics_cache
        WHERE $REMOTE_SERVER_FILTER AND $OPTIONAL_SERVER_FILTER
    """

    const val ESTIMATE_REMOTE_LYRICS_BYTES_BY_SERVER_SQL = """
        SELECT serverId, COALESCE(SUM(LENGTH(CAST(rawPayload AS BLOB)) + 160), 0) AS totalBytes
        FROM song_lyrics_cache
        WHERE $REMOTE_SERVER_FILTER
        GROUP BY serverId
    """

    const val ESTIMATE_CLEARABLE_SONGS_BYTES_SQL = """
        WITH
        $PROTECTED_SONGS_CTE
        SELECT COALESCE(
            SUM(
                LENGTH(CAST(songs.title AS BLOB)) +
                LENGTH(CAST(songs.displayArtist AS BLOB)) +
                COALESCE(LENGTH(CAST(songs.albumTitle AS BLOB)), 0) +
                LENGTH(CAST(songs.composers AS BLOB)) +
                280
            ),
            0
        )
        FROM songs
        LEFT JOIN protected_songs AS ps
            ON ps.serverId = songs.serverId AND ps.songId = songs.id
        WHERE songs.serverId NOT GLOB '$LOCAL_SERVER_ID_PREFIX*'
          AND (:serverId IS NULL OR songs.serverId = :serverId)
          AND ps.songId IS NULL
    """

    const val ESTIMATE_CLEARABLE_ALBUMS_BYTES_SQL = """
        WITH
        $PROTECTED_SONGS_CTE,
        $PROTECTED_ALBUMS_CTE
        SELECT COALESCE(
            SUM(
                LENGTH(CAST(albums.title AS BLOB)) +
                LENGTH(CAST(albums.displayArtist AS BLOB)) +
                LENGTH(CAST(albums.genres AS BLOB)) +
                LENGTH(CAST(albums.discTitles AS BLOB)) +
                COALESCE(LENGTH(CAST(albums.copyright AS BLOB)), 0) +
                256
            ),
            0
        )
        FROM albums
        LEFT JOIN protected_albums AS pa
            ON pa.serverId = albums.serverId AND pa.albumId = albums.id
        WHERE albums.serverId NOT GLOB '$LOCAL_SERVER_ID_PREFIX*'
          AND (:serverId IS NULL OR albums.serverId = :serverId)
          AND pa.albumId IS NULL
    """

    const val ESTIMATE_CLEARABLE_ARTISTS_BYTES_SQL = """
        WITH
        $PROTECTED_SONGS_CTE,
        $PROTECTED_ALBUMS_CTE,
        $PROTECTED_ARTISTS_CTE
        SELECT COALESCE(
            SUM(
                LENGTH(CAST(artists.name AS BLOB)) +
                LENGTH(CAST(artists.roles AS BLOB)) +
                COALESCE(LENGTH(CAST(artists.artistImageUrl AS BLOB)), 0) +
                180
            ),
            0
        )
        FROM artists
        LEFT JOIN protected_artists AS pa
            ON pa.serverId = artists.serverId AND pa.artistId = artists.id
        WHERE artists.serverId NOT GLOB '$LOCAL_SERVER_ID_PREFIX*'
          AND (:serverId IS NULL OR artists.serverId = :serverId)
          AND pa.artistId IS NULL
    """

    const val ESTIMATE_CLEARABLE_PLAYLISTS_BYTES_SQL = """
        SELECT COALESCE(
            SUM(
                LENGTH(CAST(name AS BLOB)) +
                COALESCE(LENGTH(CAST(comment AS BLOB)), 0) +
                180
            ),
            0
        )
        FROM playlists
        WHERE $REMOTE_SERVER_FILTER
          AND $OPTIONAL_SERVER_FILTER
          AND id NOT GLOB '$DEVICE_PLAYLIST_PREFIX*'
    """

    const val ESTIMATE_CLEARABLE_PLAYLIST_REFS_BYTES_SQL = """
        SELECT COUNT(*) * 72
        FROM playlist_song_cross_ref
        WHERE $REMOTE_SERVER_FILTER
          AND $OPTIONAL_SERVER_FILTER
          AND playlistId NOT GLOB '$DEVICE_PLAYLIST_PREFIX*'
    """

    const val ESTIMATE_REMOTE_LIST_ENTRIES_BYTES_SQL = """
        SELECT COUNT(*) * 88
        FROM album_list_entries
        WHERE $REMOTE_SERVER_FILTER AND $OPTIONAL_SERVER_FILTER
    """

    const val ESTIMATE_REMOTE_KEYS_BYTES_SQL = """
        SELECT COUNT(*) * 120
        FROM remote_keys
        WHERE $REMOTE_SERVER_FILTER AND $OPTIONAL_SERVER_FILTER
    """

    const val ESTIMATE_REMOTE_GENRES_BYTES_SQL = """
        SELECT COUNT(*) * 96
        FROM genres
        WHERE $REMOTE_SERVER_FILTER AND $OPTIONAL_SERVER_FILTER
    """

    const val ESTIMATE_REMOTE_MUSIC_FOLDERS_BYTES_SQL = """
        SELECT COUNT(*) * 96
        FROM music_folders
        WHERE $REMOTE_SERVER_FILTER AND $OPTIONAL_SERVER_FILTER
    """

    const val ESTIMATE_REMOTE_METADATA_LEDGER_BYTES_SQL = """
        SELECT COUNT(*) * 160
        FROM cache_freshness_ledger
        WHERE $REMOTE_SERVER_FILTER
          AND $OPTIONAL_SERVER_FILTER
          AND resourceKind NOT IN (
              'REMOTE_LYRICS',
              'REMOTE_LYRICS_MISSING',
              'REMOTE_TRACK_PROBE',
              'REMOTE_TRACK_PROBE_UNSUPPORTED'
          )
    """

    const val ESTIMATE_REMOTE_METADATA_LEDGER_BYTES_BY_SERVER_SQL = """
        SELECT serverId, COUNT(*) * 160 AS totalBytes
        FROM cache_freshness_ledger
        WHERE $REMOTE_SERVER_FILTER
          AND resourceKind NOT IN (
              'REMOTE_LYRICS',
              'REMOTE_LYRICS_MISSING',
              'REMOTE_TRACK_PROBE',
              'REMOTE_TRACK_PROBE_UNSUPPORTED'
          )
        GROUP BY serverId
    """

    const val ESTIMATE_REMOTE_LIBRARY_INDEX_BYTES_SQL = """
        SELECT
            (SELECT COUNT(*) FROM songs WHERE $REMOTE_SERVER_FILTER AND $OPTIONAL_SERVER_FILTER) * 320 +
            (SELECT COUNT(*) FROM albums WHERE $REMOTE_SERVER_FILTER AND $OPTIONAL_SERVER_FILTER) * 280 +
            (SELECT COUNT(*) FROM artists WHERE $REMOTE_SERVER_FILTER AND $OPTIONAL_SERVER_FILTER) * 192 +
            (SELECT COUNT(*) FROM genres WHERE $REMOTE_SERVER_FILTER AND $OPTIONAL_SERVER_FILTER) * 96 +
            (SELECT COUNT(*) FROM remote_keys WHERE $REMOTE_SERVER_FILTER AND $OPTIONAL_SERVER_FILTER) * 120
    """

    const val SELECT_OLDEST_REMOTE_LYRICS_FOR_EVICTION_SQL = """
        SELECT
            c.serverId AS serverId,
            c.songId AS songId,
            LENGTH(CAST(c.rawPayload AS BLOB)) + 160 AS approxBytes
        FROM song_lyrics_cache AS c
        LEFT JOIN (
            SELECT serverId, resourceId, MAX(lastAccessedAtEpochMs) AS lastAccessedAtEpochMs
            FROM cache_freshness_ledger
            WHERE resourceKind = 'REMOTE_LYRICS'
            GROUP BY serverId, resourceId
        ) AS l
            ON l.serverId = c.serverId AND l.resourceId = c.songId
        WHERE c.serverId NOT GLOB '$LOCAL_SERVER_ID_PREFIX*'
        ORDER BY COALESCE(l.lastAccessedAtEpochMs, c.cachedAtEpochMs) ASC, c.cachedAtEpochMs ASC
        LIMIT :limit
    """

    const val SELECT_OLDEST_UNPROTECTED_REMOTE_SONGS_SQL = """
        WITH
        $PROTECTED_SONGS_CTE
        SELECT songs.serverId, songs.id
        FROM songs
        LEFT JOIN protected_songs AS ps
            ON ps.serverId = songs.serverId AND ps.songId = songs.id
        WHERE songs.serverId NOT GLOB '$LOCAL_SERVER_ID_PREFIX*'
          AND ps.songId IS NULL
        ORDER BY COALESCE(songs.createdAtEpochMs, 0) ASC, songs.id ASC
        LIMIT :limit
    """

    const val SELECT_OLDEST_UNPROTECTED_REMOTE_ALBUMS_SQL = """
        WITH
        $PROTECTED_SONGS_CTE,
        $PROTECTED_ALBUMS_CTE
        SELECT albums.serverId, albums.id
        FROM albums
        LEFT JOIN protected_albums AS pa
            ON pa.serverId = albums.serverId AND pa.albumId = albums.id
        WHERE albums.serverId NOT GLOB '$LOCAL_SERVER_ID_PREFIX*'
          AND pa.albumId IS NULL
        ORDER BY COALESCE(albums.createdAtEpochMs, 0) ASC, albums.id ASC
        LIMIT :limit
    """

    const val SELECT_OLDEST_REMOTE_NON_DEVICE_PLAYLISTS_SQL = """
        SELECT serverId, id
        FROM playlists
        WHERE $REMOTE_SERVER_FILTER
          AND id NOT GLOB '$DEVICE_PLAYLIST_PREFIX*'
        ORDER BY COALESCE(changedAtEpochMs, createdAtEpochMs, 0) ASC, id ASC
        LIMIT :limit
    """
}
