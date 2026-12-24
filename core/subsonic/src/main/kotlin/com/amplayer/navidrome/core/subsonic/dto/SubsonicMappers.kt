package com.amplayer.navidrome.core.subsonic.dto

import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.DolbyAtmosCodecMatcher
import com.amplayer.navidrome.core.model.DolbyAtmosCodecProfile
import com.amplayer.navidrome.core.model.Genre
import com.amplayer.navidrome.core.model.MusicFolder
import com.amplayer.navidrome.core.model.OpenSubsonicCapabilities
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ReplayGainInfo
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.subsonic.model.AlbumWithSongs
import com.amplayer.navidrome.core.subsonic.model.ArtistWithAlbums
import com.amplayer.navidrome.core.subsonic.model.IndexesResult
import com.amplayer.navidrome.core.subsonic.model.MusicDirectoryIndex
import com.amplayer.navidrome.core.subsonic.model.PingResult
import com.amplayer.navidrome.core.subsonic.model.PlaylistWithSongs
import com.amplayer.navidrome.core.subsonic.model.SearchResults
import com.amplayer.navidrome.core.subsonic.model.StarredItems
import com.amplayer.navidrome.core.subsonic.model.SubsonicArtistInfo2
import com.amplayer.navidrome.core.subsonic.model.SubsonicPlayQueue
import com.amplayer.navidrome.core.subsonic.model.SubsonicShare
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toImmutableMap
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.Locale

internal object SubsonicMappers {

    fun toCapabilities(response: SubsonicResponseDto): OpenSubsonicCapabilities {
        val extMap = LinkedHashMap<String, ImmutableList<Int>>()
        response.openSubsonicExtensions
            .filter { it.name.isNotBlank() }
            .forEach { ext ->
                extMap[ext.name] = ext.versions.sorted().toImmutableList()
            }
        return OpenSubsonicCapabilities(
            isOpenSubsonic = response.openSubsonic || extMap.isNotEmpty(),
            serverType = response.type?.takeIf { it.isNotBlank() },
            serverVersion = response.serverVersion?.takeIf { it.isNotBlank() },
            apiVersion = response.version.ifBlank { OpenSubsonicCapabilities.DEFAULT_SUBSONIC_API_VERSION },
            formPostVersion = extMap[OpenSubsonicCapabilities.EXT_FORM_POST]?.maxOrNull(),
            transcodeOffsetVersion = extMap[OpenSubsonicCapabilities.EXT_TRANSCODE_OFFSET]?.maxOrNull(),
            songLyricsVersion = extMap[OpenSubsonicCapabilities.EXT_SONG_LYRICS]?.maxOrNull(),
            apiKeyAuthenticationVersion = extMap[OpenSubsonicCapabilities.EXT_API_KEY_AUTH]?.maxOrNull(),
            supportedExtensions = extMap.toImmutableMap(),
        )
    }

    fun mergeCapabilitiesWithPing(
        probed: OpenSubsonicCapabilities,
        ping: PingResult,
    ): OpenSubsonicCapabilities = probed.copy(
        isOpenSubsonic = probed.isOpenSubsonic || ping.isOpenSubsonic,
        serverType = ping.type ?: probed.serverType,
        serverVersion = ping.serverVersion ?: probed.serverVersion,
        apiVersion = ping.apiVersion.ifBlank { probed.apiVersion },
    )

    fun toPingResult(response: SubsonicResponseDto): PingResult = PingResult(
        isOpenSubsonic = response.openSubsonic,
        type = response.type?.takeIf { it.isNotBlank() },
        serverVersion = response.serverVersion?.takeIf { it.isNotBlank() },
        apiVersion = response.version.ifBlank { OpenSubsonicCapabilities.DEFAULT_SUBSONIC_API_VERSION },
    )

    fun toArtist(dto: ArtistId3Dto, serverId: ServerId): Artist? {
        val id = dto.id.stringOrNull() ?: return null
        val name = dto.name?.takeIf { it.isNotBlank() } ?: "Unknown Artist"
        return Artist(
            id = id,
            serverId = serverId,
            name = name,
            sortName = dto.sortName?.takeIf { it.isNotBlank() },
            albumCount = (dto.albumCount ?: 0).coerceAtLeast(0),
            coverArtId = dto.coverArt.stringOrNull(),
            artistImageUrl = dto.artistImageUrl?.takeIf { it.isNotBlank() },
            isStarred = !dto.starred.isNullOrBlank(),
            starredAtEpochMs = parseIsoTimestampMs(dto.starred),
            roles = if (dto.roles.isEmpty()) {
                persistentListOf()
            } else {
                dto.roles.mapNotNull { it.trim().takeIf(String::isNotEmpty) }.toImmutableList()
            },
        )
    }

    fun toArtistWithAlbums(dto: ArtistId3Dto, serverId: ServerId): ArtistWithAlbums {
        val artist = toArtist(dto, serverId)
            ?: throw IllegalStateException("Artist response missing required id")
        val albums = dto.album.mapNotNull { toAlbum(it, serverId) }.toImmutableList()
        return ArtistWithAlbums(artist = artist, albums = albums)
    }

    fun toAlbum(dto: AlbumId3Dto, serverId: ServerId): Album? {
        val id = dto.id.stringOrNull() ?: return null
        val title = dto.name?.takeIf { it.isNotBlank() }
            ?: dto.title?.takeIf { it.isNotBlank() }
            ?: "Unknown Album"
        val artists = mapArtistRefs(dto.artists)
        val albumArtists = mapArtistRefs(dto.albumArtists)
        val displayArtist = dto.displayArtist?.takeIf { it.isNotBlank() }
            ?: dto.artist?.takeIf { it.isNotBlank() }
            ?: albumArtists.joinToString(", ") { it.name }.takeIf { it.isNotBlank() }
            ?: artists.joinToString(", ") { it.name }.takeIf { it.isNotBlank() }
            ?: "Unknown Artist"

        val genres = resolveGenres(dto.genres, dto.genre)
        val discTitles = if (dto.discTitles.isEmpty()) {
            persistentMapOf()
        } else {
            dto.discTitles
                .mapNotNull { entry ->
                    val disc = entry.disc?.takeIf { it >= 1 } ?: return@mapNotNull null
                    val discTitle = entry.title?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    disc to discTitle
                }
                .toMap()
                .toImmutableMap()
        }
        val explicitAlbumCopyright = cleanCopyrightText(dto.copyright)

        val resolvedDate = resolveSubsonicReleaseDate(dto.releaseDate, dto.originalReleaseDate)
        return Album(
            id = id,
            serverId = serverId,
            title = title,
            sortName = dto.sortName?.takeIf { it.isNotBlank() },
            displayArtist = displayArtist,
            artistId = dto.artistId.stringOrNull() ?: albumArtists.firstOrNull()?.id ?: artists.firstOrNull()?.id,
            artists = artists,
            albumArtists = albumArtists,
            coverArtId = dto.coverArt.stringOrNull(),
            year = dto.year?.takeIf { it > 0 } ?: resolvedDate?.year,
            genres = genres,
            songCount = (dto.songCount ?: dto.song.size).coerceAtLeast(0),
            durationSec = (dto.duration ?: 0).coerceAtLeast(0),
            playCount = (dto.playCount ?: 0L).coerceAtLeast(0L),
            isStarred = !dto.starred.isNullOrBlank(),
            starredAtEpochMs = parseIsoTimestampMs(dto.starred),
            createdAtEpochMs = parseIsoTimestampMs(dto.created),
            isCompilation = dto.isCompilation == true,
            discTitles = discTitles,
            musicFolderId = dto.musicFolderId.stringOrNull(),
            copyright = explicitAlbumCopyright ?: resolveAlbumCopyright(
                albumCopyright = null,
                songCopyrights = if (dto.song.isEmpty()) emptyList() else dto.song.map { it.copyright },
                recordLabels = dto.recordLabels,
            ),
            originalReleaseDate = resolvedDate?.toIsoString(),
            releaseTypes = resolveReleaseTypes(dto.releaseTypes),
        )
    }

    fun toAlbumWithSongs(dto: AlbumId3Dto, serverId: ServerId, requestedAlbumId: String? = null): AlbumWithSongs {
        val rawAlbum = toAlbum(dto, serverId) ?: throw IllegalStateException("Album response missing required id")
        val targetAlbumId = requestedAlbumId?.takeIf { it.isNotBlank() } ?: rawAlbum.id
        val normalizedSongs = dto.song.mapNotNull { toSong(it, serverId) }
            .map { song ->
                val resolvedAlbumTitle = song.albumTitle ?: rawAlbum.title
                if (song.albumId == targetAlbumId && song.albumTitle == resolvedAlbumTitle) song
                else song.copy(albumId = targetAlbumId, albumTitle = resolvedAlbumTitle)
            }
            .toImmutableList()
        val resolvedAlbum = rawAlbum.copy(id = targetAlbumId, songCount = maxOf(rawAlbum.songCount, normalizedSongs.size))
        return AlbumWithSongs(album = resolvedAlbum, songs = normalizedSongs)
    }

    fun toAlbumWithSongsFromDirectory(
        dto: MusicDirectoryDto,
        serverId: ServerId,
        requestedAlbumId: String,
        fallbackAlbum: Album? = null,
    ): AlbumWithSongs? {
        val tracks = dto.child.filter { it.isDir != true }.mapNotNull { toSong(it, serverId) }
        if (tracks.isEmpty()) return null
        val firstTrack = tracks.first()
        val albumTitle = fallbackAlbum?.title?.takeIf { it.isNotBlank() && it != "Unknown Album" }
            ?: dto.name?.takeIf { it.isNotBlank() }
            ?: firstTrack.albumTitle?.takeIf { it.isNotBlank() }
            ?: "Unknown Album"
        val normalizedSongs = tracks.map { song ->
            val resolvedAlbumTitle = song.albumTitle ?: albumTitle
            if (song.albumId == requestedAlbumId && song.albumTitle == resolvedAlbumTitle) song
            else song.copy(albumId = requestedAlbumId, albumTitle = resolvedAlbumTitle)
        }.toImmutableList()
        val album = if (fallbackAlbum != null) {
            fallbackAlbum.copy(
                id = requestedAlbumId,
                title = albumTitle,
                songCount = maxOf(fallbackAlbum.songCount, normalizedSongs.size),
                durationSec = fallbackAlbum.durationSec.takeIf { it > 0 }
                    ?: (normalizedSongs.sumOf { it.durationMs } / 1_000L).toInt(),
                originalReleaseDate = fallbackAlbum.originalReleaseDate ?: firstTrack.originalReleaseDate,
            )
        } else {
            Album(
                id = requestedAlbumId,
                serverId = serverId,
                title = albumTitle,
                displayArtist = firstTrack.displayAlbumArtist?.takeIf { it.isNotBlank() }
                    ?: firstTrack.displayArtist,
                artistId = firstTrack.artistId,
                artists = firstTrack.artists,
                albumArtists = firstTrack.albumArtists,
                coverArtId = firstTrack.coverArtId,
                year = firstTrack.year,
                genres = firstTrack.genres,
                songCount = normalizedSongs.size,
                durationSec = (normalizedSongs.sumOf { it.durationMs } / 1_000L).toInt(),
                musicFolderId = firstTrack.musicFolderId,
                originalReleaseDate = firstTrack.originalReleaseDate,
                releaseTypes = resolveReleaseTypes(
                    dto.child.firstOrNull { it.isDir != true }?.releaseTypes.orEmpty(),
                ),
            )
        }
        return AlbumWithSongs(album = album, songs = normalizedSongs)
    }

    fun toSong(dto: ChildDto, serverId: ServerId): Song? {
        val id = dto.id.stringOrNull() ?: return null
        val title = dto.title?.takeIf { it.isNotBlank() } ?: "Untitled"
        val artists = mapArtistRefs(dto.artists)
        val albumArtists = mapArtistRefs(dto.albumArtists)
        val displayArtist = dto.displayArtist?.takeIf { it.isNotBlank() }
            ?: dto.artist?.takeIf { it.isNotBlank() }
            ?: artists.joinToString(", ") { it.name }.takeIf { it.isNotBlank() }
            ?: albumArtists.joinToString(", ") { it.name }.takeIf { it.isNotBlank() }
            ?: "Unknown Artist"
        val resolvedDate = resolveSubsonicReleaseDate(dto.releaseDate, dto.originalReleaseDate)

        return Song(
            id = id,
            serverId = serverId,
            title = title,
            albumId = dto.albumId.stringOrNull(),
            albumTitle = dto.album?.takeIf { it.isNotBlank() },
            displayArtist = displayArtist,
            artistId = dto.artistId.stringOrNull() ?: artists.firstOrNull()?.id ?: albumArtists.firstOrNull()?.id,
            artists = artists,
            albumArtists = albumArtists,
            displayAlbumArtist = dto.displayAlbumArtist?.takeIf { it.isNotBlank() },
            genres = resolveGenres(dto.genres, dto.genre),
            coverArtId = dto.coverArt.stringOrNull(),
            trackNumber = dto.track?.takeIf { it > 0 },
            discNumber = (dto.discNumber ?: 1).coerceAtLeast(1),
            year = dto.year?.takeIf { it > 0 } ?: resolvedDate?.year,
            durationMs = (dto.duration ?: 0L).coerceAtLeast(0L) * 1_000L,
            sizeBytes = (dto.size ?: 0L).coerceAtLeast(0L),
            suffix = dto.suffix?.takeIf { it.isNotBlank() },
            contentType = resolveContentType(
                rawContentType = dto.contentType,
                codecHint = dto.audioCodec?.takeIf { it.isNotBlank() } ?: dto.codec,
            ),
            bitRateKbps = dto.bitRate?.takeIf { it > 0 },
            bitDepth = dto.bitDepth?.takeIf { it > 0 },
            samplingRateHz = dto.samplingRate?.takeIf { it > 0 },
            channelCount = dto.channelCount?.takeIf { it > 0 },
            replayGain = dto.replayGain?.let(::toReplayGain),
            playCount = (dto.playCount ?: 0L).coerceAtLeast(0L),
            isStarred = !dto.starred.isNullOrBlank(),
            starredAtEpochMs = parseIsoTimestampMs(dto.starred),
            userRating = dto.userRating?.takeIf { it in 1..5 },
            path = dto.path?.takeIf { it.isNotBlank() },
            // Only strings or numeric IDs are membership evidence. A coerced boolean is not an ID.
            musicFolderId = dto.musicFolderId?.takeIf { it.isString || it.content.toLongOrNull() != null }.stringOrNull(),
            isExplicit = dto.explicitStatus.equals("explicit", ignoreCase = true),
            originalReleaseDate = resolvedDate?.toIsoString(),
            bpm = dto.bpm?.takeIf { it in 20..300 },
            playedAtEpochMs = parseIsoTimestampMs(dto.played),
        )
    }

    fun toPlaylist(dto: PlaylistDto, serverId: ServerId): Playlist? {
        val id = dto.id.stringOrNull() ?: return null
        val name = dto.name?.takeIf { it.isNotBlank() } ?: "Untitled Playlist"
        return Playlist(
            id = id,
            serverId = serverId,
            name = name,
            comment = dto.comment?.takeIf { it.isNotBlank() },
            owner = dto.owner?.takeIf { it.isNotBlank() },
            isPublic = dto.public == true,
            songCount = (dto.songCount ?: dto.entry.size).coerceAtLeast(0),
            durationSec = (dto.duration ?: 0).coerceAtLeast(0),
            coverArtId = dto.coverArt.stringOrNull(),
            createdAtEpochMs = parseIsoTimestampMs(dto.created),
            changedAtEpochMs = parseIsoTimestampMs(dto.changed),
            isSmart = dto.isSmart == true,
            isReadOnly = dto.isReadOnly == true,
        )
    }

    fun toPlaylistWithSongs(dto: PlaylistDto, serverId: ServerId): PlaylistWithSongs {
        val playlist = toPlaylist(dto, serverId)
            ?: throw IllegalStateException("Playlist response missing required id")
        val songs = dto.entry.mapNotNull { toSong(it, serverId) }.toImmutableList()
        return PlaylistWithSongs(playlist = playlist, songs = songs)
    }

    fun toGenre(dto: GenreDto, serverId: ServerId): Genre? {
        val name = dto.value?.trim()?.takeIf { it.isNotEmpty() }
            ?: dto.name?.trim()?.takeIf { it.isNotEmpty() }
            ?: return null
        return Genre(
            name = name,
            serverId = serverId,
            songCount = (dto.songCount ?: 0).coerceAtLeast(0),
            albumCount = (dto.albumCount ?: 0).coerceAtLeast(0),
        )
    }

    fun toMusicFolder(dto: MusicFolderDto, serverId: ServerId): MusicFolder? {
        val id = dto.id.stringOrNull() ?: return null
        val name = dto.name?.takeIf { it.isNotBlank() } ?: "Folder $id"
        return MusicFolder(id = id, serverId = serverId, name = name)
    }

    fun toStarredItems(dto: Starred2Dto?, serverId: ServerId): StarredItems = StarredItems(
        artists = dto?.artist.orEmpty().mapNotNull { toArtist(it, serverId) }.toImmutableList(),
        albums = dto?.album.orEmpty().mapNotNull { toAlbum(it, serverId) }.toImmutableList(),
        songs = dto?.song.orEmpty().mapNotNull { toSong(it, serverId) }.toImmutableList(),
    )

    fun toSearchResults(dto: SearchResult3Dto?, serverId: ServerId): SearchResults = SearchResults(
        artists = dto?.artist.orEmpty().mapNotNull { toArtist(it, serverId) }.toImmutableList(),
        albums = dto?.album.orEmpty().mapNotNull { toAlbum(it, serverId) }.toImmutableList(),
        songs = dto?.song.orEmpty().mapNotNull { toSong(it, serverId) }.toImmutableList(),
    )

    fun toIndexesResult(dto: IndexesDto?, serverId: ServerId): IndexesResult {
        if (dto == null) return IndexesResult()
        return IndexesResult(
            lastModifiedEpochMs = dto.lastModified,
            ignoredArticles = dto.ignoredArticles?.takeIf { it.isNotBlank() },
            shortcuts = dto.shortcut.mapNotNull { toArtist(it, serverId) }.toImmutableList(),
            indexes = dto.index.map { section ->
                MusicDirectoryIndex(
                    name = section.name,
                    artists = section.artist.mapNotNull { toArtist(it, serverId) }.toImmutableList(),
                )
            }.toImmutableList(),
            children = dto.child.mapNotNull { toSong(it, serverId) }.toImmutableList(),
        )
    }

    fun toArtistInfo2(dto: ArtistInfo2Dto?, serverId: ServerId): SubsonicArtistInfo2 {
        if (dto == null) return SubsonicArtistInfo2()
        return SubsonicArtistInfo2(
            biography = dto.biography?.trim()?.takeIf { it.isNotEmpty() },
            musicBrainzId = dto.musicBrainzId?.trim()?.takeIf { it.isNotEmpty() },
            lastFmUrl = dto.lastFmUrl?.trim()?.takeIf { it.isNotEmpty() },
            smallImageUrl = dto.smallImageUrl?.trim()?.takeIf { it.isNotEmpty() },
            mediumImageUrl = dto.mediumImageUrl?.trim()?.takeIf { it.isNotEmpty() },
            largeImageUrl = dto.largeImageUrl?.trim()?.takeIf { it.isNotEmpty() },
            similarArtists = dto.similarArtist.mapNotNull { toArtist(it, serverId) }.toImmutableList(),
        )
    }

    fun toShare(dto: ShareDto, serverId: ServerId): SubsonicShare? {
        val id = dto.id.stringOrNull()?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val url = dto.url?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val createdRaw = dto.created.stringOrNull()?.trim()?.takeIf { it.isNotEmpty() }
        val expiresRaw = dto.expires.stringOrNull()?.trim()?.takeIf { it.isNotEmpty() }
        val lastVisitedRaw = dto.lastVisited.stringOrNull()?.trim()?.takeIf { it.isNotEmpty() }
        return SubsonicShare(
            id = id,
            url = url,
            description = dto.description?.trim()?.takeIf { it.isNotEmpty() },
            username = dto.username?.trim()?.takeIf { it.isNotEmpty() },
            created = createdRaw,
            expires = expiresRaw,
            lastVisited = lastVisitedRaw,
            createdAtEpochMs = parseTimestampMs(dto.created),
            expiresAtEpochMs = parseTimestampMs(dto.expires),
            lastVisitedAtEpochMs = parseTimestampMs(dto.lastVisited),
            visitCount = (dto.visitCount ?: 0).coerceAtLeast(0),
            entries = dto.entry.mapNotNull { toSong(it, serverId) }.toImmutableList(),
        )
    }

    fun toShares(dto: SharesDto?, serverId: ServerId): ImmutableList<SubsonicShare> {
        if (dto == null || dto.share.isEmpty()) return persistentListOf()
        return dto.share.mapNotNull { toShare(it, serverId) }.toImmutableList()
    }

    fun toPlayQueue(dto: PlayQueueDto?, serverId: ServerId): SubsonicPlayQueue? {
        if (dto == null) return null
        val entries = dto.entry.mapNotNull { toSong(it, serverId) }.toImmutableList()
        val currentSongId = dto.current.stringOrNull()?.trim()?.takeIf { it.isNotEmpty() }
        val currentIndex = currentSongId?.let { targetId ->
            entries.indexOfFirst { it.id == targetId }.takeIf { it >= 0 }
        }
        val changedIso = dto.changed?.trim()?.takeIf { it.isNotEmpty() }
        return SubsonicPlayQueue(
            entries = entries,
            currentSongId = currentSongId,
            currentIndex = currentIndex,
            positionMs = (dto.position ?: 0L).coerceAtLeast(0L),
            username = dto.username?.trim()?.takeIf { it.isNotEmpty() },
            changedIso = changedIso,
            changedEpochMs = parseIsoTimestampMs(changedIso),
            changedBy = dto.changedBy?.trim()?.takeIf { it.isNotEmpty() },
        )
    }

    fun toPlayQueueByIndex(dto: PlayQueueByIndexDto?, serverId: ServerId): SubsonicPlayQueue? {
        if (dto == null) return null
        val entries = dto.entry.mapNotNull { toSong(it, serverId) }.toImmutableList()
        val currentIndex = dto.currentIndex?.takeIf { it in entries.indices }
        val currentSongId = currentIndex?.let { entries[it].id }
        val changedIso = dto.changed?.trim()?.takeIf { it.isNotEmpty() }
        return SubsonicPlayQueue(
            entries = entries,
            currentSongId = currentSongId,
            currentIndex = currentIndex,
            positionMs = (dto.position ?: 0L).coerceAtLeast(0L),
            username = dto.username?.trim()?.takeIf { it.isNotEmpty() },
            changedIso = changedIso,
            changedEpochMs = parseIsoTimestampMs(changedIso),
            changedBy = dto.changedBy?.trim()?.takeIf { it.isNotEmpty() },
        )
    }

    private fun parseTimestampMs(raw: JsonPrimitive?): Long? {
        if (raw == null) return null
        if (!raw.isString) {
            return raw.longOrNull?.takeIf { it > 0L }
        }
        val text = raw.stringOrNull() ?: return null
        return parseIsoTimestampMs(text) ?: text.toLongOrNull()?.takeIf { it > 0L }
    }

    private fun mapArtistRefs(raw: List<ArtistRefDto>): ImmutableList<ArtistRef> =
        if (raw.isEmpty()) persistentListOf() else raw.mapNotNull(::toArtistRef).toImmutableList()

    private fun toArtistRef(dto: ArtistRefDto): ArtistRef? {
        val id = dto.id.stringOrNull() ?: return null
        val name = dto.name?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return ArtistRef(id = id, name = name)
    }

    private fun resolveGenres(
        multiGenres: List<ItemGenreDto>,
        legacyGenre: String?,
    ): ImmutableList<String> {
        if (multiGenres.isEmpty()) {
            val single = legacyGenre?.trim()?.takeIf { it.isNotEmpty() }
            return if (single == null) persistentListOf() else persistentListOf(single)
        }
        val result = LinkedHashSet<String>(multiGenres.size)
        multiGenres.forEach { item ->
            item.name?.trim()?.takeIf { it.isNotEmpty() }?.let(result::add)
        }
        if (result.isEmpty()) {
            legacyGenre?.trim()?.takeIf { it.isNotEmpty() }?.let(result::add)
        }
        return if (result.isEmpty()) persistentListOf() else result.toImmutableList()
    }

    internal fun resolveReleaseTypes(raw: List<String>): ImmutableList<String> {
        if (raw.isEmpty()) return persistentListOf()
        val seen = LinkedHashSet<String>(raw.size)
        for (entry in raw) {
            val normalized = entry.trim().lowercase(Locale.ROOT)
            if (normalized.isNotEmpty()) {
                seen.add(normalized)
            }
        }
        return seen.toImmutableList()
    }

    /**
     * Resolves an album's copyright notice from explicit OpenSubsonic `copyright` fields (album-level
     * first, then track-level majority from `song[]`). Falls back to `recordLabels` ONLY when a
     * label entry explicitly carries genuine copyright/phonographic markings (`©`, `℗`, `(c)`, `(p)`,
     * `copyright`, `版权`), never fabricating copyright text from bare record label names.
     */
    internal fun resolveAlbumCopyright(
        albumCopyright: String?,
        songCopyrights: List<String?>,
        recordLabels: List<RecordLabelDto>,
    ): String? {
        cleanCopyrightText(albumCopyright)?.let { return it }

        val counts = LinkedHashMap<String, Pair<String, Int>>()
        for (raw in songCopyrights) {
            val cleaned = cleanCopyrightText(raw) ?: continue
            val key = cleaned.lowercase()
            val prev = counts[key]
            counts[key] = if (prev == null) cleaned to 1 else prev.first to (prev.second + 1)
        }
        counts.values.maxByOrNull { it.second }?.first?.let { return it }

        val explicitLabelNotices = LinkedHashMap<String, String>()
        for (label in recordLabels) {
            val cleaned = cleanCopyrightText(label.name) ?: continue
            if (hasExplicitCopyrightNotice(cleaned)) {
                explicitLabelNotices.putIfAbsent(cleaned.lowercase(), cleaned)
            }
        }
        return explicitLabelNotices.values.takeIf { it.isNotEmpty() }?.joinToString(" · ")
    }

    private fun cleanCopyrightText(raw: String?): String? {
        if (raw.isNullOrEmpty()) return null
        val cleaned = raw
            .replace("\u0000", "")
            .replace("\uFEFF", "")
            .trim()
        return cleaned.takeIf { it.isNotEmpty() }
    }

    private fun hasExplicitCopyrightNotice(text: String): Boolean =
        EXPLICIT_COPYRIGHT_REGEX.containsMatchIn(text)

    private val EXPLICIT_COPYRIGHT_REGEX = Regex(
        """(?:[©℗]|\([cp]\)|\bcopyright\b|版权|all rights reserved)""",
        RegexOption.IGNORE_CASE,
    )

    private fun toReplayGain(dto: ReplayGainDto): ReplayGainInfo? {
        val info = ReplayGainInfo(
            trackGainDb = dto.trackGain?.takeIf(Double::isFinite),
            albumGainDb = dto.albumGain?.takeIf(Double::isFinite),
            trackPeak = dto.trackPeak?.takeIf(Double::isFinite),
            albumPeak = dto.albumPeak?.takeIf(Double::isFinite),
            baseGainDb = dto.baseGain?.takeIf(Double::isFinite),
            fallbackGainDb = dto.fallbackGain?.takeIf(Double::isFinite),
        )
        return info.takeIf {
            it.hasData || it.trackPeak != null || it.albumPeak != null || it.baseGainDb != null
        }
    }

    internal fun resolveContentType(rawContentType: String?, codecHint: String?): String? {
        val cleanedMime = rawContentType?.trim()?.takeIf { it.isNotEmpty() }
        val hint = codecHint?.trim()?.takeIf { it.isNotEmpty() } ?: return cleanedMime
        val baseMime = cleanedMime?.substringBefore(';')?.trim()?.lowercase()
        val isGenericContainer = baseMime == null || baseMime in GENERIC_CONTAINER_MIMES
        if (!isGenericContainer) return cleanedMime

        when (DolbyAtmosCodecMatcher.detectFromCodecTokens(hint)) {
            DolbyAtmosCodecProfile.EAC3_JOC -> return "audio/eac3-joc"
            DolbyAtmosCodecProfile.AC4_IMS -> return "audio/ac4; codecs=ac-4.02.02"
            DolbyAtmosCodecProfile.AC4_A_JOC -> return "audio/ac4; codecs=ac-4.02.01"
            null -> Unit
        }
        val normalized = hint.lowercase().removePrefix("audio/")
        return when {
            normalized == "alac" -> "audio/alac"
            normalized == "aac" || normalized.startsWith("mp4a.40") -> "audio/mp4a-latm"
            normalized == "flac" -> "audio/flac"
            normalized == "opus" -> "audio/opus"
            normalized == "vorbis" -> "audio/vorbis"
            normalized == "mp3" -> "audio/mpeg"
            normalized == "eac3" || normalized == "ec-3" || normalized == "e-ac3" -> "audio/eac3"
            normalized == "ac3" || normalized == "ac-3" -> "audio/ac3"
            normalized == "ac4" || normalized == "ac-4" -> "audio/ac4"
            else -> cleanedMime
        }
    }

    private val GENERIC_CONTAINER_MIMES = setOf(
        "audio/mp4",
        "video/mp4",
        "application/mp4",
        "audio/m4a",
        "audio/x-m4a",
        "application/octet-stream",
    )

    internal fun parseIsoTimestampMs(raw: String?): Long? {
        val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val lastChar = trimmed[trimmed.length - 1]
        if (lastChar == 'Z' || lastChar == 'z') {
            try {
                return Instant.parse(trimmed).toEpochMilli()
            } catch (_: RuntimeException) {
                return parseIsoTimestampFallbackMs(trimmed)
            }
        }
        val timeSeparatorIndex = indexOfTimeSeparator(trimmed)
        if (timeSeparatorIndex >= 0) {
            return if (hasZoneOffsetAfter(trimmed, timeSeparatorIndex)) {
                try {
                    OffsetDateTime.parse(trimmed).toInstant().toEpochMilli()
                } catch (_: RuntimeException) {
                    parseIsoTimestampFallbackMs(trimmed)
                }
            } else {
                try {
                    LocalDateTime.parse(trimmed).toInstant(ZoneOffset.UTC).toEpochMilli()
                } catch (_: RuntimeException) {
                    parseIsoTimestampFallbackMs(trimmed)
                }
            }
        }
        return parseIsoTimestampFallbackMs(trimmed)
    }

    private fun indexOfTimeSeparator(text: String): Int {
        for (i in 0 until text.length) {
            val ch = text[i]
            if (ch == 'T' || ch == 't') return i
        }
        return -1
    }

    private fun hasZoneOffsetAfter(text: String, timeSeparatorIndex: Int): Boolean {
        for (i in (timeSeparatorIndex + 1) until text.length) {
            val ch = text[i]
            if (ch == '+' || ch == '-') return true
        }
        return false
    }

    private fun parseIsoTimestampFallbackMs(trimmed: String): Long? =
        runCatching { Instant.parse(trimmed).toEpochMilli() }
            .recoverCatching { OffsetDateTime.parse(trimmed).toInstant().toEpochMilli() }
            .recoverCatching { LocalDateTime.parse(trimmed).toInstant(ZoneOffset.UTC).toEpochMilli() }
            .getOrNull()
}
