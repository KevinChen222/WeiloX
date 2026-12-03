package com.amplayer.navidrome.core.database.dao

import com.amplayer.navidrome.core.database.DEVICE_PLAYLIST_PREFIX
import com.amplayer.navidrome.core.model.LOCAL_SERVER_ID_PREFIX

/**
 * Shared SQL predicates and statements for "Other Cache" estimation, clearing, and quota eviction.
 *
 * Strictly protects:
 * 1. All `local:%` local folder libraries and locally scanned lyrics.
 * 2. `offline_downloads` and referenced songs / albums / artists.
 * 3. `device-playlist:` device playlists, their ordered entries, and referenced songs / albums / artists.
 * 4. `playback_queue_state`, `playback_queue_items`, and referenced songs / albums / artists.
 * 5. `listening_history`, `pending_scrobbles`, `pending_star_mutations`, and `song_lyrics_user_offsets`.
 */
internal object OtherCacheSql {

    private const val REMOTE_SERVER_FILTER = "serverId NOT GLOB '$LOCAL_SERVER_ID_PREFIX*'"
    private const val OPTIONAL_SERVER_FILTER = "(:serverId IS NULL OR serverId = :serverId)"

    private const val PROTECTED_SONG_FOR_SONGS_TABLE = """
        (
            EXISTS (
                SELECT 1 FROM offline_downloads AS d
                WHERE d.serverId = songs.serverId AND d.songId = songs.id
            )
            OR EXISTS (
                SELECT 1 FROM playlist_song_cross_ref AS p
                WHERE p.serverId = songs.serverId
                  AND p.songId = songs.id
                  AND p.playlistId GLOB '$DEVICE_PLAYLIST_PREFIX*'
            )
            OR EXISTS (
                SELECT 1 FROM playback_queue_items AS q
                WHERE q.serverId = songs.serverId AND q.songId = songs.id
            )
            OR EXISTS (
                SELECT 1 FROM listening_history AS h
                WHERE h.serverId = songs.serverId AND h.songId = songs.id
            )
            OR EXISTS (
                SELECT 1 FROM pending_scrobbles AS ps
                WHERE ps.serverId = songs.serverId AND ps.songId = songs.id
            )
            OR EXISTS (
                SELECT 1 FROM pending_star_mutations AS pm
                WHERE pm.serverId = songs.serverId
                  AND pm.targetType = 'SONG'
                  AND pm.targetId = songs.id
            )
        )
    """

    private const val PROTECTED_SONG_FOR_ALIAS_S = """
        (
            EXISTS (
                SELECT 1 FROM offline_downloads AS d
                WHERE d.serverId = s.serverId AND d.songId = s.id
            )
            OR EXISTS (
                SELECT 1 FROM playlist_song_cross_ref AS p
                WHERE p.serverId = s.serverId
                  AND p.songId = s.id
                  AND p.playlistId GLOB '$DEVICE_PLAYLIST_PREFIX*'
            )
            OR EXISTS (
                SELECT 1 FROM playback_queue_items AS q
                WHERE q.serverId = s.serverId AND q.songId = s.id
            )
            OR EXISTS (
                SELECT 1 FROM listening_history AS h
                WHERE h.serverId = s.serverId AND h.songId = s.id
            )
            OR EXISTS (
                SELECT 1 FROM pending_scrobbles AS ps
                WHERE ps.serverId = s.serverId AND ps.songId = s.id
            )
            OR EXISTS (
                SELECT 1 FROM pending_star_mutations AS pm
                WHERE pm.serverId = s.serverId
                  AND pm.targetType = 'SONG'
                  AND pm.targetId = s.id
            )
        )
    """

    private const val PROTECTED_ALBUM_FOR_ALBUMS_TABLE = """
        (
            EXISTS (
                SELECT 1 FROM offline_downloads AS d
                WHERE d.serverId = albums.serverId AND d.albumId = albums.id
            )
            OR EXISTS (
                SELECT 1 FROM songs AS s
                WHERE s.serverId = albums.serverId
                  AND s.albumId = albums.id
                  AND $PROTECTED_SONG_FOR_ALIAS_S
            )
            OR EXISTS (
                SELECT 1 FROM playback_queue_state AS qs
                WHERE qs.serverId = albums.serverId AND qs.sourceId = albums.id
            )
            OR EXISTS (
                SELECT 1 FROM pending_star_mutations AS pm
                WHERE pm.serverId = albums.serverId
                  AND pm.targetType = 'ALBUM'
                  AND pm.targetId = albums.id
            )
        )
    """

    private const val PROTECTED_ALBUM_FOR_ALIAS_A = """
        (
            EXISTS (
                SELECT 1 FROM offline_downloads AS d
                WHERE d.serverId = a.serverId AND d.albumId = a.id
            )
            OR EXISTS (
                SELECT 1 FROM songs AS s
                WHERE s.serverId = a.serverId
                  AND s.albumId = a.id
                  AND $PROTECTED_SONG_FOR_ALIAS_S
            )
            OR EXISTS (
                SELECT 1 FROM playback_queue_state AS qs
                WHERE qs.serverId = a.serverId AND qs.sourceId = a.id
            )
            OR EXISTS (
                SELECT 1 FROM pending_star_mutations AS pm
                WHERE pm.serverId = a.serverId
                  AND pm.targetType = 'ALBUM'
                  AND pm.targetId = a.id
            )
        )
    """

    private const val PROTECTED_ARTIST_FOR_ARTISTS_TABLE = """
        (
            EXISTS (
                SELECT 1 FROM songs AS s
                WHERE s.serverId = artists.serverId
                  AND s.artistId = artists.id
                  AND $PROTECTED_SONG_FOR_ALIAS_S
            )
            OR EXISTS (
                SELECT 1 FROM song_artist_cross_ref AS sar
                INNER JOIN songs AS s
                    ON s.serverId = sar.serverId AND s.id = sar.songId
                WHERE sar.serverId = artists.serverId
                  AND sar.artistId = artists.id
                  AND $PROTECTED_SONG_FOR_ALIAS_S
            )
            OR EXISTS (
                SELECT 1 FROM albums AS a
                WHERE a.serverId = artists.serverId
                  AND a.artistId = artists.id
                  AND $PROTECTED_ALBUM_FOR_ALIAS_A
            )
            OR EXISTS (
                SELECT 1 FROM album_artist_cross_ref AS aar
                INNER JOIN albums AS a
                    ON a.serverId = aar.serverId AND a.id = aar.albumId
                WHERE aar.serverId = artists.serverId
                  AND aar.artistId = artists.id
                  AND $PROTECTED_ALBUM_FOR_ALIAS_A
            )
            OR EXISTS (
                SELECT 1 FROM playback_queue_state AS qs
                WHERE qs.serverId = artists.serverId AND qs.sourceId = artists.id
            )
            OR EXISTS (
                SELECT 1 FROM pending_star_mutations AS pm
                WHERE pm.serverId = artists.serverId
                  AND pm.targetType = 'ARTIST'
                  AND pm.targetId = artists.id
            )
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

    const val DELETE_UNPROTECTED_REMOTE_SONGS_SQL = """
        DELETE FROM songs
        WHERE $REMOTE_SERVER_FILTER
          AND $OPTIONAL_SERVER_FILTER
          AND NOT $PROTECTED_SONG_FOR_SONGS_TABLE
    """

    const val DELETE_UNPROTECTED_REMOTE_ALBUMS_SQL = """
        DELETE FROM albums
        WHERE $REMOTE_SERVER_FILTER
          AND $OPTIONAL_SERVER_FILTER
          AND NOT $PROTECTED_ALBUM_FOR_ALBUMS_TABLE
    """

    const val DELETE_UNPROTECTED_REMOTE_ARTISTS_SQL = """
        DELETE FROM artists
        WHERE $REMOTE_SERVER_FILTER
          AND $OPTIONAL_SERVER_FILTER
          AND NOT $PROTECTED_ARTIST_FOR_ARTISTS_TABLE
    """

    const val DELETE_UNPROTECTED_SONGS_BY_IDS_SQL = """
        DELETE FROM songs
        WHERE serverId = :serverId
          AND $REMOTE_SERVER_FILTER
          AND id IN (:songIds)
          AND NOT $PROTECTED_SONG_FOR_SONGS_TABLE
    """

    const val DELETE_UNPROTECTED_SONGS_FOR_ALBUM_SQL = """
        DELETE FROM songs
        WHERE serverId = :serverId
          AND $REMOTE_SERVER_FILTER
          AND albumId = :albumId
          AND NOT $PROTECTED_SONG_FOR_SONGS_TABLE
    """

    const val DELETE_UNPROTECTED_ALBUM_BY_ID_SQL = """
        DELETE FROM albums
        WHERE serverId = :serverId
          AND $REMOTE_SERVER_FILTER
          AND id = :albumId
          AND NOT $PROTECTED_ALBUM_FOR_ALBUMS_TABLE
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

    const val ESTIMATE_CLEARABLE_SONGS_BYTES_SQL = """
        SELECT COALESCE(
            SUM(
                LENGTH(CAST(title AS BLOB)) +
                LENGTH(CAST(displayArtist AS BLOB)) +
                COALESCE(LENGTH(CAST(albumTitle AS BLOB)), 0) +
                LENGTH(CAST(composers AS BLOB)) +
                280
            ),
            0
        )
        FROM songs
        WHERE $REMOTE_SERVER_FILTER
          AND $OPTIONAL_SERVER_FILTER
          AND NOT $PROTECTED_SONG_FOR_SONGS_TABLE
    """

    const val ESTIMATE_CLEARABLE_ALBUMS_BYTES_SQL = """
        SELECT COALESCE(
            SUM(
                LENGTH(CAST(title AS BLOB)) +
                LENGTH(CAST(displayArtist AS BLOB)) +
                LENGTH(CAST(genres AS BLOB)) +
                LENGTH(CAST(discTitles AS BLOB)) +
                COALESCE(LENGTH(CAST(copyright AS BLOB)), 0) +
                256
            ),
            0
        )
        FROM albums
        WHERE $REMOTE_SERVER_FILTER
          AND $OPTIONAL_SERVER_FILTER
          AND NOT $PROTECTED_ALBUM_FOR_ALBUMS_TABLE
    """

    const val ESTIMATE_CLEARABLE_ARTISTS_BYTES_SQL = """
        SELECT COALESCE(
            SUM(
                LENGTH(CAST(name AS BLOB)) +
                LENGTH(CAST(roles AS BLOB)) +
                COALESCE(LENGTH(CAST(artistImageUrl AS BLOB)), 0) +
                180
            ),
            0
        )
        FROM artists
        WHERE $REMOTE_SERVER_FILTER
          AND $OPTIONAL_SERVER_FILTER
          AND NOT $PROTECTED_ARTIST_FOR_ARTISTS_TABLE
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
        SELECT serverId, id
        FROM songs
        WHERE $REMOTE_SERVER_FILTER
          AND NOT $PROTECTED_SONG_FOR_SONGS_TABLE
        ORDER BY COALESCE(createdAtEpochMs, 0) ASC, id ASC
        LIMIT :limit
    """

    const val SELECT_OLDEST_UNPROTECTED_REMOTE_ALBUMS_SQL = """
        SELECT serverId, id
        FROM albums
        WHERE $REMOTE_SERVER_FILTER
          AND NOT $PROTECTED_ALBUM_FOR_ALBUMS_TABLE
        ORDER BY COALESCE(createdAtEpochMs, 0) ASC, id ASC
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
