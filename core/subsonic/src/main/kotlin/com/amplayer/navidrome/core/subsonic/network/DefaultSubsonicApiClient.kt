package com.amplayer.navidrome.core.subsonic.network

import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.AuthMode
import com.amplayer.navidrome.core.model.Genre
import com.amplayer.navidrome.core.model.MusicFolder
import com.amplayer.navidrome.core.model.OpenSubsonicCapabilities
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.subsonic.PlaylistAppendSnapshot
import com.amplayer.navidrome.core.subsonic.PlaylistPrivacyException
import com.amplayer.navidrome.core.subsonic.PrivatePlaylistCreationUnsupportedException
import com.amplayer.navidrome.core.subsonic.ServerRepository
import com.amplayer.navidrome.core.subsonic.SubsonicApiClient
import com.amplayer.navidrome.core.subsonic.SubsonicApiException
import com.amplayer.navidrome.core.subsonic.SubsonicRouteResult
import com.amplayer.navidrome.core.subsonic.missingWritablePlaylistSongs
import com.amplayer.navidrome.core.subsonic.supportsPrivatePlaylistCreation
import com.amplayer.navidrome.core.subsonic.writeRestriction
import com.amplayer.navidrome.core.subsonic.dto.ChildDto
import com.amplayer.navidrome.core.subsonic.dto.SubsonicLyricsMapper
import com.amplayer.navidrome.core.subsonic.dto.SubsonicMappers
import com.amplayer.navidrome.core.subsonic.dto.SubsonicResponseDto
import com.amplayer.navidrome.core.subsonic.model.AlbumListType
import com.amplayer.navidrome.core.subsonic.model.AlbumWithSongs
import com.amplayer.navidrome.core.subsonic.model.ArtistWithAlbums
import com.amplayer.navidrome.core.subsonic.model.IndexesResult
import com.amplayer.navidrome.core.subsonic.model.PingResult
import com.amplayer.navidrome.core.subsonic.model.PlaylistWithSongs
import com.amplayer.navidrome.core.subsonic.model.SearchResults
import com.amplayer.navidrome.core.subsonic.model.StarredItems
import com.amplayer.navidrome.core.subsonic.model.SubsonicArtistInfo2
import com.amplayer.navidrome.core.subsonic.model.SubsonicLegacyLyrics
import com.amplayer.navidrome.core.subsonic.model.SubsonicPlayQueue
import com.amplayer.navidrome.core.subsonic.model.SubsonicShare
import com.amplayer.navidrome.core.subsonic.model.SubsonicStructuredLyrics
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.contentOrNull
import java.util.concurrent.ConcurrentHashMap

internal class DefaultSubsonicApiClient(
    private val serverRepository: ServerRepository,
    private val httpExecutor: SubsonicHttpExecutor,
) : SubsonicApiClient {

    private val capabilitiesRefreshedServerIds = ConcurrentHashMap.newKeySet<ServerId>()

    override suspend fun getOpenSubsonicExtensions(
        baseUrl: String,
        fallbackUrl: String?,
        allowInsecureHttp: Boolean,
        pinnedCertSha256: String?,
    ): OpenSubsonicCapabilities = httpExecutor.probeOpenSubsonicExtensions(
        baseUrl = baseUrl,
        fallbackUrls = listOfNotNull(fallbackUrl?.takeIf { it.isNotBlank() }),
        allowInsecureHttp = allowInsecureHttp,
        pinnedCertSha256 = pinnedCertSha256,
        serverId = null,
        gracefulOnLegacyServer = false,
    )

    override suspend fun ping(server: ServerConfig, secret: String): PingResult =
        httpExecutor.ping(server = server, secret = secret, useTemporaryPin = true)

    override suspend fun ping(serverId: ServerId): PingResult {
        val (server, secret) = requireServerAndSecret(serverId)
        return httpExecutor.ping(server = server, secret = secret, useTemporaryPin = false)
    }

    override suspend fun getAlbumList2(
        serverId: ServerId,
        type: AlbumListType,
        size: Int,
        offset: Int,
        genre: String?,
        musicFolderId: String?,
        fromYear: Int?,
        toYear: Int?,
    ): ImmutableList<Album> = getAlbumList2Internal(
        serverId = serverId,
        type = type,
        size = size,
        offset = offset,
        genre = genre,
        musicFolderId = musicFolderId,
        fromYear = fromYear,
        toYear = toYear,
        traffic = SubsonicTraffic.INTERACTIVE,
    )

    override suspend fun getAlbumList2Background(
        serverId: ServerId,
        type: AlbumListType,
        size: Int,
        offset: Int,
        genre: String?,
        musicFolderId: String?,
        fromYear: Int?,
        toYear: Int?,
    ): ImmutableList<Album> = getAlbumList2Internal(
        serverId = serverId,
        type = type,
        size = size,
        offset = offset,
        genre = genre,
        musicFolderId = musicFolderId,
        fromYear = fromYear,
        toYear = toYear,
        traffic = SubsonicTraffic.BACKGROUND,
    )

    private suspend fun getAlbumList2Internal(
        serverId: ServerId,
        type: AlbumListType,
        size: Int,
        offset: Int,
        genre: String?,
        musicFolderId: String?,
        fromYear: Int?,
        toYear: Int?,
        traffic: SubsonicTraffic,
    ): ImmutableList<Album> {
        val (server, secret) = requireServerAndSecret(serverId)
        val params = buildList {
            add("type" to type.apiValue)
            add("size" to size.coerceAtLeast(1).toString())
            add("offset" to offset.coerceAtLeast(0).toString())
            genre?.takeIf { it.isNotBlank() }?.let { add("genre" to it) }
            (musicFolderId ?: server.musicFolderId)?.takeIf { it.isNotBlank() }
                ?.let { add("musicFolderId" to it) }
            fromYear?.let { add("fromYear" to it.toString()) }
            toYear?.let { add("toYear" to it.toString()) }
        }
        val response = httpExecutor.executeAuthenticated(
            server = server,
            secret = secret,
            endpoint = "getAlbumList2",
            endpointParams = params,
            traffic = traffic,
        )
        return response.albumList2?.album.orEmpty()
            .mapNotNull { SubsonicMappers.toAlbum(it, serverId) }
            .toImmutableList()
    }

    override suspend fun getAlbum(
        serverId: ServerId,
        albumId: String,
    ): AlbumWithSongs {
        val (server, secret) = requireServerAndSecret(serverId)
        val primaryDetail = try {
            val response = httpExecutor.executeAuthenticated(
                server = server,
                secret = secret,
                endpoint = "getAlbum",
                endpointParams = listOf("id" to albumId),
            )
            val albumDto = response.album
                ?: throw IllegalStateException("Subsonic getAlbum response missing 'album' payload")
            SubsonicMappers.toAlbumWithSongs(
                dto = albumDto,
                serverId = serverId,
                requestedAlbumId = albumId,
            )
        } catch (error: SubsonicApiException) {
            if (error.code == SubsonicApiException.ERROR_NOT_FOUND) {
                val directoryFallback = tryGetAlbumFromMusicDirectory(
                    server = server,
                    secret = secret,
                    albumId = albumId,
                    fallbackAlbum = null,
                )
                if (directoryFallback != null) return directoryFallback
            }
            throw error
        }

        if (primaryDetail.songs.isEmpty()) {
            val directoryFallback = tryGetAlbumFromMusicDirectory(
                server = server,
                secret = secret,
                albumId = albumId,
                fallbackAlbum = primaryDetail.album,
            )
            if (directoryFallback != null) return directoryFallback
        }
        return primaryDetail
    }

    private suspend fun tryGetAlbumFromMusicDirectory(
        server: ServerConfig,
        secret: String,
        albumId: String,
        fallbackAlbum: Album?,
    ): AlbumWithSongs? = try {
        val rootResponse = httpExecutor.executeAuthenticated(
            server = server,
            secret = secret,
            endpoint = "getMusicDirectory",
            endpointParams = listOf("id" to albumId),
        )
        val rootDirectory = rootResponse.directory ?: return null
        val visitedDirs = HashSet<String>().apply { add(albumId) }
        val collectedTracks = ArrayList<com.amplayer.navidrome.core.subsonic.dto.ChildDto>()
        val subDirs = ArrayList<String>()
        rootDirectory.child.forEach { child ->
            if (child.isDir == true) {
                val childId = child.id?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
                if (childId != null && visitedDirs.add(childId)) {
                    subDirs.add(childId)
                }
            } else {
                collectedTracks.add(child)
            }
        }
        // Recurse 1 level into disc subdirectories (bounded total requests <= MAX_DIRECTORY_FALLBACK_REQUESTS)
        // so multi-disc folder albums (e.g. Disc 1 / Disc 2) still yield tracks.
        if (subDirs.isNotEmpty()) {
            var remainingBudget = MAX_DIRECTORY_FALLBACK_REQUESTS - 1
            for (subDirId in subDirs) {
                if (remainingBudget <= 0) break
                remainingBudget--
                val subResponse = try {
                    httpExecutor.executeAuthenticated(
                        server = server,
                        secret = secret,
                        endpoint = "getMusicDirectory",
                        endpointParams = listOf("id" to subDirId),
                    )
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Throwable) {
                    continue
                }
                subResponse.directory?.child.orEmpty()
                    .filter { it.isDir != true }
                    .forEach { collectedTracks.add(it) }
            }
        }
        val combinedDirectory = rootDirectory.copy(child = collectedTracks)
        SubsonicMappers.toAlbumWithSongsFromDirectory(
            dto = combinedDirectory,
            serverId = server.id,
            requestedAlbumId = albumId,
            fallbackAlbum = fallbackAlbum,
        )
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Throwable) {
        null
    }

    override suspend fun getArtists(
        serverId: ServerId,
        musicFolderId: String?,
    ): ImmutableList<Artist> {
        val (server, secret) = requireServerAndSecret(serverId)
        val params = buildList {
            (musicFolderId ?: server.musicFolderId)?.takeIf { it.isNotBlank() }
                ?.let { add("musicFolderId" to it) }
        }
        val response = httpExecutor.executeAuthenticated(
            server = server,
            secret = secret,
            endpoint = "getArtists",
            endpointParams = params,
        )
        return response.artists?.index.orEmpty()
            .flatMap { it.artist }
            .mapNotNull { SubsonicMappers.toArtist(it, serverId) }
            .toImmutableList()
    }

    override suspend fun getArtist(
        serverId: ServerId,
        artistId: String,
    ): ArtistWithAlbums {
        val (server, secret) = requireServerAndSecret(serverId)
        val response = httpExecutor.executeAuthenticated(
            server = server,
            secret = secret,
            endpoint = "getArtist",
            endpointParams = listOf("id" to artistId),
        )
        val artistDto = response.artist
            ?: throw IllegalStateException("Subsonic getArtist response missing 'artist' payload")
        return SubsonicMappers.toArtistWithAlbums(artistDto, serverId)
    }

    override suspend fun getPlaylists(
        serverId: ServerId,
        username: String?,
    ): ImmutableList<Playlist> {
        val (server, secret) = requireServerAndSecret(serverId)
        val params = buildList {
            username?.takeIf { it.isNotBlank() }?.let { add("username" to it) }
        }
        val response = httpExecutor.executeAuthenticated(
            server = server,
            secret = secret,
            endpoint = "getPlaylists",
            endpointParams = params,
        )
        return response.playlists?.playlist.orEmpty()
            .mapNotNull { SubsonicMappers.toPlaylist(it, serverId) }
            .toImmutableList()
    }

    override suspend fun getPlaylist(
        serverId: ServerId,
        playlistId: String,
    ): PlaylistWithSongs {
        val (server, secret) = requireServerAndSecret(serverId)
        val response = httpExecutor.executeAuthenticated(
            server = server,
            secret = secret,
            endpoint = "getPlaylist",
            endpointParams = listOf("id" to playlistId),
        )
        val playlistDto = response.playlist
            ?: throw IllegalStateException("Subsonic getPlaylist response missing 'playlist' payload")
        return SubsonicMappers.toPlaylistWithSongs(playlistDto, serverId)
    }

    override suspend fun getPlaylistUsername(serverId: ServerId): String? {
        val server = findServer(serverId) ?: return null
        if (!server.isSubsonic || !serverId.isSubsonicServerId) return null
        return resolvePlaylistUsername(server)
    }

    override suspend fun createPlaylist(
        serverId: ServerId,
        name: String,
        songIds: List<String>,
        playlistId: String?,
    ): PlaylistWithSongs {
        require(playlistId == null || playlistId.isNotBlank()) { "playlistId must not be blank" }
        require(playlistId != null || name.isNotBlank()) { "name must not be blank" }
        require(songIds.all { it.isNotBlank() }) { "songIds must not contain blank IDs" }
        val server = requireServer(serverId)
        if (playlistId == null && !server.supportsPrivatePlaylistCreation) {
            throw PrivatePlaylistCreationUnsupportedException()
        }

        val secret = requireSecret(serverId)
        val pinnedEndpoint = httpExecutor.preferredEndpoint(server)
        if (playlistId != null) {
            val existing = httpExecutor.executeAuthenticated(
                server = server,
                secret = secret,
                endpoint = "getPlaylist",
                endpointParams = listOf("id" to playlistId),
                singleAttemptEndpoint = pinnedEndpoint,
            ).playlist ?: throw IllegalStateException("Subsonic getPlaylist response missing 'playlist' payload")
            if (existing.public == true) {
                throw PlaylistPrivacyException(
                    playlistId = existing.id?.contentOrNull?.takeIf { it.isNotBlank() } ?: playlistId,
                    message = "Refusing to overwrite a public playlist.",
                )
            }
        }

        val response = httpExecutor.executeAuthenticated(
            server = server,
            secret = secret,
            endpoint = "createPlaylist",
            endpointParams = buildList {
                if (playlistId != null) {
                    add("playlistId" to playlistId)
                    name.takeIf { it.isNotBlank() }?.let { add("name" to it) }
                } else {
                    add("name" to name)
                }
                add("public" to "false")
                songIds.forEach { add("songId" to it) }
            },
            singleAttemptEndpoint = pinnedEndpoint,
        )
        val dto = response.playlist
        if (playlistId != null) {
            val resultDto = dto ?: httpExecutor.executeAuthenticated(
                server = server,
                secret = secret,
                endpoint = "getPlaylist",
                endpointParams = listOf("id" to playlistId),
                singleAttemptEndpoint = pinnedEndpoint,
            ).playlist ?: throw IllegalStateException("Subsonic getPlaylist response missing 'playlist' payload")
            val resolvedId = resultDto.id?.contentOrNull?.takeIf { it.isNotBlank() } ?: playlistId
            if (resultDto.public == true) {
                val relock = withContext(NonCancellable) {
                    runSuspendCatching {
                        httpExecutor.executeAuthenticated(
                            server = server,
                            secret = secret,
                            endpoint = "updatePlaylist",
                            endpointParams = listOf("playlistId" to resolvedId, "public" to "false"),
                            singleAttemptEndpoint = pinnedEndpoint,
                        )
                    }
                }
                throw PlaylistPrivacyException(
                    playlistId = resolvedId,
                    message = if (relock.isSuccess) {
                        "Overwritten playlist became public. Privacy was forced back to private."
                    } else {
                        "Overwritten playlist became public and could not be forced back to private."
                    },
                    cause = relock.exceptionOrNull(),
                )
            }
            return SubsonicMappers.toPlaylistWithSongs(resultDto, serverId)
        }

        val createdId = dto?.id?.contentOrNull?.takeIf { it.isNotBlank() }
        if (dto == null || createdId == null) {
            throw PlaylistPrivacyException(null, "Create response did not identify the remote playlist")
        }

        // Navidrome versions with `public,omitempty` omit false from JSON.
        val expectedServer = response.type == null || response.type.equals("navidrome", ignoreCase = true)
        if (dto.public == true || (dto.public == null && !expectedServer)) {
            val cleanup = withContext(NonCancellable) {
                runSuspendCatching {
                    httpExecutor.executeAuthenticated(
                        server = server,
                        secret = secret,
                        endpoint = "deletePlaylist",
                        endpointParams = listOf("id" to createdId),
                        singleAttemptEndpoint = pinnedEndpoint,
                    )
                }
            }
            throw PlaylistPrivacyException(
                playlistId = createdId,
                message = if (cleanup.isSuccess) "Playlist privacy could not be confirmed. The remote playlist was deleted."
                else "Playlist privacy could not be confirmed. The remote playlist could not be deleted.",
                cause = cleanup.exceptionOrNull(),
            )
        }
        return SubsonicMappers.toPlaylistWithSongs(dto, serverId)
    }

    override suspend fun updatePlaylist(
        serverId: ServerId,
        playlistId: String,
        name: String?,
        comment: String?,
        isPublic: Boolean?,
        songIdsToAdd: List<String>,
        songIndexesToRemove: List<Int>,
    ) {
        require(playlistId.isNotBlank()) { "playlistId must not be blank" }
        require(name == null || name.isNotBlank()) { "name must not be blank" }
        require(songIdsToAdd.all { it.isNotBlank() }) { "songIdsToAdd must not contain blank IDs" }
        require(songIndexesToRemove.all { it >= 0 }) { "song indexes must be nonnegative" }
        val changes = buildList {
            name?.let { add("name" to it) }
            comment?.let { add("comment" to it) }
            isPublic?.let { add("public" to it.toString()) }
            songIdsToAdd.forEach { add("songIdToAdd" to it) }
            songIndexesToRemove.forEach { add("songIndexToRemove" to it.toString()) }
        }
        if (changes.isEmpty()) return

        val (server, secret) = requireServerAndSecret(serverId)
        val pinnedEndpoint = httpExecutor.preferredEndpoint(server)
        val username = resolvePlaylistUsername(server, secret = secret, endpoint = pinnedEndpoint)
            ?: throw SubsonicApiException(
                SubsonicApiException.ERROR_NOT_AUTHORIZED,
                "Could not verify the playlist account",
            )
        val metadata = httpExecutor.executeAuthenticated(
            server = server,
            secret = secret,
            endpoint = "getPlaylist",
            endpointParams = listOf("id" to playlistId),
            singleAttemptEndpoint = pinnedEndpoint,
        ).playlist?.let { SubsonicMappers.toPlaylist(it, serverId) }
        check(metadata != null && metadata.id == playlistId) { "Subsonic getPlaylist did not return the requested playlist" }
        val restriction = metadata.writeRestriction(username)
        if (restriction != null) {
            throw SubsonicApiException(SubsonicApiException.ERROR_NOT_AUTHORIZED, "Playlist is not writable: $restriction")
        }
        httpExecutor.executeAuthenticated(
            server = server,
            secret = secret,
            endpoint = "updatePlaylist",
            endpointParams = listOf("playlistId" to playlistId) + changes,
            singleAttemptEndpoint = pinnedEndpoint,
        )
    }

    override suspend fun appendMissingPlaylistSongs(
        serverId: ServerId,
        playlistId: String,
        songIds: List<String>,
    ): PlaylistAppendSnapshot {
        require(playlistId.isNotBlank() && songIds.all { it.isNotBlank() })
        val (server, secret) = requireServerAndSecret(serverId)
        val pinnedEndpoint = httpExecutor.preferredEndpoint(server)
        val username = resolvePlaylistUsername(server, secret, pinnedEndpoint)
            ?: throw SubsonicApiException(SubsonicApiException.ERROR_NOT_AUTHORIZED, "Could not verify the playlist account")
        val dto = httpExecutor.executeAuthenticated(
            server = server,
            secret = secret,
            endpoint = "getPlaylist",
            endpointParams = listOf("id" to playlistId),
            singleAttemptEndpoint = pinnedEndpoint,
        ).playlist ?: error("Subsonic getPlaylist response missing 'playlist' payload")
        val current = SubsonicMappers.toPlaylistWithSongs(dto, serverId)
        val missing = current.missingWritablePlaylistSongs(serverId, playlistId, username, songIds)
        if (missing.isNotEmpty()) {
            check(requireServer(serverId) == server && requireSecret(serverId) == secret) {
                "Playlist credentials changed during the update"
            }
            httpExecutor.executeAuthenticated(
                server = server,
                secret = secret,
                endpoint = "updatePlaylist",
                endpointParams = listOf("playlistId" to playlistId) + missing.map { "songIdToAdd" to it },
                singleAttemptEndpoint = pinnedEndpoint,
            )
        }
        return PlaylistAppendSnapshot(current, missing)
    }

    override suspend fun getGenres(serverId: ServerId): ImmutableList<Genre> {
        val (server, secret) = requireServerAndSecret(serverId)
        val response = httpExecutor.executeAuthenticated(
            server = server,
            secret = secret,
            endpoint = "getGenres",
            endpointParams = emptyList(),
        )
        return response.genres?.genre.orEmpty()
            .mapNotNull { SubsonicMappers.toGenre(it, serverId) }
            .toImmutableList()
    }

    override suspend fun getStarred2(
        serverId: ServerId,
        musicFolderId: String?,
    ): StarredItems {
        val (server, secret) = requireServerAndSecret(serverId)
        val params = buildList {
            (musicFolderId ?: server.musicFolderId)?.takeIf { it.isNotBlank() }
                ?.let { add("musicFolderId" to it) }
        }
        val response = httpExecutor.executeAuthenticated(
            server = server,
            secret = secret,
            endpoint = "getStarred2",
            endpointParams = params,
        )
        return SubsonicMappers.toStarredItems(response.starred2, serverId)
    }

    override suspend fun getMusicFolders(serverId: ServerId): ImmutableList<MusicFolder> {
        val (server, secret) = requireServerAndSecret(serverId)
        val response = httpExecutor.executeAuthenticated(
            server = server,
            secret = secret,
            endpoint = "getMusicFolders",
            endpointParams = emptyList(),
        )
        return response.musicFolders?.musicFolder.orEmpty()
            .mapNotNull { SubsonicMappers.toMusicFolder(it, serverId) }
            .toImmutableList()
    }

    override suspend fun getIndexes(
        serverId: ServerId,
        musicFolderId: String?,
        ifModifiedSince: Long?,
    ): IndexesResult {
        val (server, secret) = requireServerAndSecret(serverId)
        val params = buildList {
            (musicFolderId ?: server.musicFolderId)?.takeIf { it.isNotBlank() }
                ?.let { add("musicFolderId" to it) }
            ifModifiedSince?.let { add("ifModifiedSince" to it.toString()) }
        }
        val response = httpExecutor.executeAuthenticated(
            server = server,
            secret = secret,
            endpoint = "getIndexes",
            endpointParams = params,
        )
        return SubsonicMappers.toIndexesResult(response.indexes, serverId)
    }

    override suspend fun search3(
        serverId: ServerId,
        query: String,
        artistCount: Int,
        artistOffset: Int,
        albumCount: Int,
        albumOffset: Int,
        songCount: Int,
        songOffset: Int,
        musicFolderId: String?,
    ): SearchResults = search3Internal(
        serverId = serverId,
        query = query,
        artistCount = artistCount,
        artistOffset = artistOffset,
        albumCount = albumCount,
        albumOffset = albumOffset,
        songCount = songCount,
        songOffset = songOffset,
        musicFolderId = musicFolderId,
        traffic = SubsonicTraffic.INTERACTIVE,
    ).value

    override suspend fun search3Background(
        serverId: ServerId,
        query: String,
        artistCount: Int,
        artistOffset: Int,
        albumCount: Int,
        albumOffset: Int,
        songCount: Int,
        songOffset: Int,
        musicFolderId: String?,
    ): SearchResults = search3Internal(
        serverId = serverId,
        query = query,
        artistCount = artistCount,
        artistOffset = artistOffset,
        albumCount = albumCount,
        albumOffset = albumOffset,
        songCount = songCount,
        songOffset = songOffset,
        musicFolderId = musicFolderId,
        traffic = SubsonicTraffic.BACKGROUND,
    ).value

    override suspend fun searchSongsBackgroundWithRoute(
        serverId: ServerId,
        query: String,
        songCount: Int,
        musicFolderId: String?,
    ): SubsonicRouteResult<ImmutableList<Song>> = search3Internal(
        serverId = serverId,
        query = query,
        artistCount = 0,
        artistOffset = 0,
        albumCount = 0,
        albumOffset = 0,
        songCount = songCount,
        songOffset = 0,
        musicFolderId = musicFolderId,
        traffic = SubsonicTraffic.BACKGROUND,
        withRoute = true,
    ).map { it.songs }

    private suspend fun search3Internal(
        serverId: ServerId,
        query: String,
        artistCount: Int,
        artistOffset: Int,
        albumCount: Int,
        albumOffset: Int,
        songCount: Int,
        songOffset: Int,
        musicFolderId: String?,
        traffic: SubsonicTraffic,
        withRoute: Boolean = false,
    ): SubsonicRouteResult<SearchResults> {
        val (server, secret) = requireServerAndSecret(serverId)
        val params = buildList {
            add("query" to query)
            add("artistCount" to artistCount.coerceAtLeast(0).toString())
            add("artistOffset" to artistOffset.coerceAtLeast(0).toString())
            add("albumCount" to albumCount.coerceAtLeast(0).toString())
            add("albumOffset" to albumOffset.coerceAtLeast(0).toString())
            add("songCount" to songCount.coerceAtLeast(0).toString())
            add("songOffset" to songOffset.coerceAtLeast(0).toString())
            (musicFolderId ?: server.musicFolderId)?.takeIf { it.isNotBlank() }
                ?.let { add("musicFolderId" to it) }
        }
        return executeCatalogRead(server, secret, "search3", params, traffic, withRoute).map { response ->
            if (withRoute) {
                SearchResults(songs = mapRecommendationSongs(response.searchResult3?.song.orEmpty(), serverId))
            } else {
                SubsonicMappers.toSearchResults(response.searchResult3, serverId)
            }
        }
    }

    override suspend fun getSimilarSongs2(
        serverId: ServerId,
        songId: String,
        count: Int,
    ): ImmutableList<Song> = getSimilarSongs2Internal(
        serverId = serverId,
        songId = songId,
        count = count,
        traffic = SubsonicTraffic.INTERACTIVE,
    ).value

    override suspend fun getSimilarSongs2Background(
        serverId: ServerId,
        songId: String,
        count: Int,
    ): ImmutableList<Song> = getSimilarSongs2BackgroundWithRoute(serverId, songId, count).value

    override suspend fun getSimilarSongs2BackgroundWithRoute(
        serverId: ServerId,
        songId: String,
        count: Int,
    ): SubsonicRouteResult<ImmutableList<Song>> = getSimilarSongs2Internal(
        serverId = serverId,
        songId = songId,
        count = count,
        traffic = SubsonicTraffic.BACKGROUND,
        withRoute = true,
    )

    private suspend fun getSimilarSongs2Internal(
        serverId: ServerId,
        songId: String,
        count: Int,
        traffic: SubsonicTraffic,
        withRoute: Boolean = false,
    ): SubsonicRouteResult<ImmutableList<Song>> {
        require(songId.isNotBlank()) { "songId must not be blank" }
        val (server, secret) = requireServerAndSecret(serverId)
        return executeCatalogRead(
            server = server,
            secret = secret,
            endpoint = "getSimilarSongs2",
            endpointParams = listOf(
                "id" to songId,
                "count" to count.coerceAtLeast(1).toString(),
            ),
            traffic = traffic,
            withRoute = withRoute,
        ).map { response ->
            val songs = response.similarSongs2?.song.orEmpty()
            if (withRoute) mapRecommendationSongs(songs, serverId)
            else songs.mapNotNull { SubsonicMappers.toSong(it, serverId) }.toImmutableList()
        }
    }

    override suspend fun getRandomSongs(
        serverId: ServerId,
        size: Int,
        genre: String?,
        musicFolderId: String?,
    ): ImmutableList<Song> = getRandomSongsInternal(
        serverId = serverId,
        size = size,
        genre = genre,
        musicFolderId = musicFolderId,
        traffic = SubsonicTraffic.INTERACTIVE,
    ).value

    override suspend fun getRandomSongsBackground(
        serverId: ServerId,
        size: Int,
        genre: String?,
        musicFolderId: String?,
    ): ImmutableList<Song> = getRandomSongsBackgroundWithRoute(serverId, size, genre, musicFolderId).value

    override suspend fun getRandomSongsBackgroundWithRoute(
        serverId: ServerId,
        size: Int,
        genre: String?,
        musicFolderId: String?,
    ): SubsonicRouteResult<ImmutableList<Song>> = getRandomSongsInternal(
        serverId = serverId,
        size = size,
        genre = genre,
        musicFolderId = musicFolderId,
        traffic = SubsonicTraffic.BACKGROUND,
        withRoute = true,
    )

    private suspend fun getRandomSongsInternal(
        serverId: ServerId,
        size: Int,
        genre: String?,
        musicFolderId: String?,
        traffic: SubsonicTraffic,
        withRoute: Boolean = false,
    ): SubsonicRouteResult<ImmutableList<Song>> {
        val (server, secret) = requireServerAndSecret(serverId)
        val params = buildList {
            add("size" to size.coerceAtLeast(1).toString())
            genre?.takeIf { it.isNotBlank() }?.let { add("genre" to it) }
            (musicFolderId ?: server.musicFolderId)?.takeIf { it.isNotBlank() }
                ?.let { add("musicFolderId" to it) }
        }
        return executeCatalogRead(server, secret, "getRandomSongs", params, traffic, withRoute).map { response ->
            val songs = response.randomSongs?.song.orEmpty()
            if (withRoute) mapRecommendationSongs(songs, serverId)
            else songs.mapNotNull { SubsonicMappers.toSong(it, serverId) }.toImmutableList()
        }
    }

    private fun mapRecommendationSongs(songs: List<ChildDto>, serverId: ServerId): ImmutableList<Song> =
        songs.asSequence()
            .filterNot { it.isDir == true || it.contentType?.trim()?.startsWith("video/", ignoreCase = true) == true }
            .mapNotNull { SubsonicMappers.toSong(it, serverId) }
            .toList()
            .toImmutableList()

    private suspend fun executeCatalogRead(
        server: ServerConfig,
        secret: String,
        endpoint: String,
        endpointParams: List<Pair<String, String>>,
        traffic: SubsonicTraffic,
        withRoute: Boolean,
    ): SubsonicRouteResult<SubsonicResponseDto> = if (withRoute) {
        httpExecutor.executeRecommendation(server, secret, endpoint, endpointParams)
    } else {
        SubsonicRouteResult(httpExecutor.executeAuthenticated(server, secret, endpoint, endpointParams, traffic = traffic), null)
    }

    override suspend fun star(
        serverId: ServerId,
        songId: String?,
        albumId: String?,
        artistId: String?,
    ) {
        val params = buildStarParams(songId = songId, albumId = albumId, artistId = artistId)
        val (server, secret) = requireServerAndSecret(serverId)
        httpExecutor.executeAuthenticated(
            server = server,
            secret = secret,
            endpoint = "star",
            endpointParams = params,
        )
    }

    override suspend fun unstar(
        serverId: ServerId,
        songId: String?,
        albumId: String?,
        artistId: String?,
    ) {
        val params = buildStarParams(songId = songId, albumId = albumId, artistId = artistId)
        val (server, secret) = requireServerAndSecret(serverId)
        httpExecutor.executeAuthenticated(
            server = server,
            secret = secret,
            endpoint = "unstar",
            endpointParams = params,
        )
    }

    override suspend fun setRating(
        serverId: ServerId,
        id: String,
        rating: Int,
    ) {
        require(id.isNotBlank()) { "id must not be blank" }
        require(rating in 0..5) { "rating must be in 0..5, got $rating" }
        val (server, secret) = requireServerAndSecret(serverId)
        httpExecutor.executeAuthenticated(
            server = server,
            secret = secret,
            endpoint = "setRating",
            endpointParams = listOf(
                "id" to id,
                "rating" to rating.toString(),
            ),
        )
    }

    override suspend fun getTopSongs(
        serverId: ServerId,
        artistName: String,
        count: Int,
    ): ImmutableList<Song> {
        require(artistName.isNotBlank()) { "artistName must not be blank" }
        val (server, secret) = requireServerAndSecret(serverId)
        val response = httpExecutor.executeAuthenticated(
            server = server,
            secret = secret,
            endpoint = "getTopSongs",
            endpointParams = listOf(
                "artist" to artistName,
                "count" to count.coerceAtLeast(1).toString(),
            ),
        )
        return response.topSongs?.song.orEmpty()
            .mapNotNull { SubsonicMappers.toSong(it, serverId) }
            .toImmutableList()
    }

    override suspend fun getArtistInfo2(
        serverId: ServerId,
        artistId: String,
        count: Int,
    ): SubsonicArtistInfo2 {
        require(artistId.isNotBlank()) { "artistId must not be blank" }
        val (server, secret) = requireServerAndSecret(serverId)
        val response = httpExecutor.executeAuthenticated(
            server = server,
            secret = secret,
            endpoint = "getArtistInfo2",
            endpointParams = listOf(
                "id" to artistId,
                "count" to count.coerceAtLeast(1).toString(),
            ),
        )
        return SubsonicMappers.toArtistInfo2(response.artistInfo2, serverId)
    }

    override suspend fun scrobble(
        serverId: ServerId,
        songIds: List<String>,
        timesEpochMs: List<Long>,
        submission: Boolean,
    ) {
        if (!serverId.isSubsonicServerId) return
        require(songIds.isNotEmpty()) { "songIds must not be empty" }
        require(songIds.all { it.isNotBlank() }) { "songIds must not contain blank ids" }
        require(timesEpochMs.isEmpty() || timesEpochMs.size == songIds.size) {
            "timesEpochMs must be empty or match songIds size (${songIds.size}), got ${timesEpochMs.size}"
        }
        val (server, secret) = requireServerAndSecret(serverId)
        val params = buildList {
            songIds.forEach { songId -> add("id" to songId) }
            timesEpochMs.forEach { epochMs -> add("time" to epochMs.toString()) }
            add("submission" to submission.toString())
        }
        httpExecutor.executeScrobble(server, secret, params)
    }

    override suspend fun getLyricsBySongId(
        serverId: ServerId,
        songId: String,
    ): ImmutableList<SubsonicStructuredLyrics> {
        require(songId.isNotBlank()) { "songId must not be blank" }
        val (initialServer, secret) = requireServerAndSecret(serverId)
        val server = refreshCapabilitiesIfStaleForLyrics(initialServer)
        val requestEnhanced = server.capabilities.supportsEnhancedSongLyrics
        val params = buildList {
            add("id" to songId)
            if (requestEnhanced) {
                add("enhanced" to "true")
            }
        }
        val response = try {
            httpExecutor.executeAuthenticated(
                server = server,
                secret = secret,
                endpoint = "getLyricsBySongId",
                endpointParams = params,
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Throwable) {
            if (!requestEnhanced || !isEnhancedLyricsParamUnsupported(err)) throw err
            // Some servers advertise songLyrics v2 loosely or reject the optional `enhanced` param;
            // retry once as standard v1 only on parameter/protocol incompatibility, never on 5xx/network failures.
            httpExecutor.executeAuthenticated(
                server = server,
                secret = secret,
                endpoint = "getLyricsBySongId",
                endpointParams = listOf("id" to songId),
            )
        }
        return SubsonicLyricsMapper.toStructuredLyricsList(response.lyricsList)
    }

    private fun isEnhancedLyricsParamUnsupported(error: Throwable): Boolean = when (error) {
        is SubsonicHttpStatusException -> error.retryAfterMs == null &&
            (error.statusCode == 400 || error.statusCode == 422 || error.statusCode == 501)
        is SubsonicApiException -> error.retryAfterMs == null &&
            !error.isAuthenticationError &&
            !error.isAuthorizationError &&
            (error.httpStatusCode == null ||
                error.httpStatusCode == 400 ||
                error.httpStatusCode == 422 ||
                error.httpStatusCode == 501) &&
            (error.code == SubsonicApiException.ERROR_GENERIC ||
                error.code == SubsonicApiException.ERROR_MISSING_PARAMETER ||
                error.code == SubsonicApiException.ERROR_INCOMPATIBLE_CLIENT_PROTOCOL ||
                error.code == SubsonicApiException.ERROR_INCOMPATIBLE_SERVER_PROTOCOL)
        else -> false
    }

    private suspend fun refreshCapabilitiesIfStaleForLyrics(server: ServerConfig): ServerConfig {
        if (server.capabilities.supportsEnhancedSongLyrics) return server
        if (serverRepository.hasProbedCapabilitiesInSession(server.id)) return server
        if (!capabilitiesRefreshedServerIds.add(server.id)) return server

        val probed = try {
            httpExecutor.probeOpenSubsonicExtensions(
                server = server,
                gracefulOnLegacyServer = true,
            )
        } catch (e: CancellationException) {
            capabilitiesRefreshedServerIds.remove(server.id)
            throw e
        } catch (_: Throwable) {
            return server
        }

        if (!probed.isOpenSubsonic && probed.supportedExtensions.isEmpty()) return server

        val existing = server.capabilities
        val merged = probed.copy(
            isOpenSubsonic = probed.isOpenSubsonic || existing.isOpenSubsonic,
            serverType = probed.serverType ?: existing.serverType,
            serverVersion = probed.serverVersion ?: existing.serverVersion,
            apiVersion = probed.apiVersion.ifBlank { existing.apiVersion },
        )
        if (merged != existing) runSuspendCatching { serverRepository.updateCapabilities(server.id, merged) }
        return server.copy(capabilities = merged)
    }

    override suspend fun getLyrics(
        serverId: ServerId,
        artist: String?,
        title: String?,
    ): SubsonicLegacyLyrics? {
        val (server, secret) = requireServerAndSecret(serverId)
        val params = buildList {
            artist?.takeIf { it.isNotBlank() }?.let { add("artist" to it) }
            title?.takeIf { it.isNotBlank() }?.let { add("title" to it) }
        }
        val response = httpExecutor.executeAuthenticated(
            server = server,
            secret = secret,
            endpoint = "getLyrics",
            endpointParams = params,
        )
        return SubsonicLyricsMapper.toLegacyLyrics(response.lyrics)
    }

    override suspend fun createShare(
        serverId: ServerId,
        ids: List<String>,
        description: String?,
        expiresEpochMs: Long?,
    ): SubsonicShare {
        require(ids.isNotEmpty()) { "ids must not be empty" }
        require(ids.all { it.isNotBlank() }) { "ids must not contain blank values" }
        require(expiresEpochMs == null || expiresEpochMs > 0L) { "expiresEpochMs must be > 0" }
        val (server, secret) = requireServerAndSecret(serverId)
        val params = buildList {
            ids.forEach { add("id" to it) }
            description?.trim()?.takeIf { it.isNotEmpty() }?.let { add("description" to it) }
            expiresEpochMs?.let { add("expires" to it.toString()) }
        }
        val response = httpExecutor.executeAuthenticated(
            server = server,
            secret = secret,
            endpoint = "createShare",
            endpointParams = params,
        )
        return SubsonicMappers.toShares(response.shares, serverId).firstOrNull()
            ?: throw IllegalStateException("Subsonic createShare response missing 'shares.share' payload")
    }

    override suspend fun getShares(serverId: ServerId): ImmutableList<SubsonicShare> {
        val (server, secret) = requireServerAndSecret(serverId)
        val response = httpExecutor.executeAuthenticated(
            server = server,
            secret = secret,
            endpoint = "getShares",
            endpointParams = emptyList(),
        )
        return SubsonicMappers.toShares(response.shares, serverId)
    }

    override suspend fun deleteShare(
        serverId: ServerId,
        shareId: String,
    ) {
        require(shareId.isNotBlank()) { "shareId must not be blank" }
        val (server, secret) = requireServerAndSecret(serverId)
        httpExecutor.executeAuthenticated(
            server = server,
            secret = secret,
            endpoint = "deleteShare",
            endpointParams = listOf("id" to shareId),
        )
    }

    override suspend fun getPlayQueue(serverId: ServerId): SubsonicPlayQueue? {
        val (server, secret) = requireServerAndSecret(serverId)
        val response = httpExecutor.executeAuthenticated(
            server = server,
            secret = secret,
            endpoint = "getPlayQueue",
            endpointParams = emptyList(),
        )
        return SubsonicMappers.toPlayQueue(response.playQueue, serverId)
    }

    override suspend fun savePlayQueue(
        serverId: ServerId,
        songIds: List<String>,
        currentSongId: String?,
        positionMs: Long?,
    ) {
        require(songIds.all { it.isNotBlank() }) { "songIds must not contain blank values" }
        require(positionMs == null || positionMs >= 0L) { "positionMs must be >= 0" }
        val (server, secret) = requireServerAndSecret(serverId)
        val params = buildList {
            songIds.forEach { add("id" to it) }
            currentSongId?.trim()?.takeIf { it.isNotEmpty() }?.let { add("current" to it) }
            positionMs?.let { add("position" to it.toString()) }
        }
        httpExecutor.executeAuthenticated(
            server = server,
            secret = secret,
            endpoint = "savePlayQueue",
            endpointParams = params,
        )
    }

    override suspend fun getPlayQueueByIndex(serverId: ServerId): SubsonicPlayQueue? {
        val (server, secret) = requireServerAndSecret(serverId)
        val response = httpExecutor.executeAuthenticated(
            server = server,
            secret = secret,
            endpoint = "getPlayQueueByIndex",
            endpointParams = emptyList(),
        )
        return SubsonicMappers.toPlayQueueByIndex(response.playQueueByIndex, serverId)
    }

    override suspend fun savePlayQueueByIndex(
        serverId: ServerId,
        songIds: List<String>,
        currentIndex: Int?,
        positionMs: Long?,
    ) {
        require(songIds.all { it.isNotBlank() }) { "songIds must not contain blank values" }
        require(currentIndex == null || currentIndex >= 0) { "currentIndex must be >= 0" }
        require(positionMs == null || positionMs >= 0L) { "positionMs must be >= 0" }
        val (server, secret) = requireServerAndSecret(serverId)
        val params = buildList {
            songIds.forEach { add("id" to it) }
            currentIndex?.let { add("currentIndex" to it.toString()) }
            positionMs?.let { add("position" to it.toString()) }
        }
        httpExecutor.executeAuthenticated(
            server = server,
            secret = secret,
            endpoint = "savePlayQueueByIndex",
            endpointParams = params,
        )
    }

    private fun buildStarParams(
        songId: String?,
        albumId: String?,
        artistId: String?,
    ): List<Pair<String, String>> {
        val params = buildList {
            songId?.takeIf { it.isNotBlank() }?.let { add("id" to it) }
            albumId?.takeIf { it.isNotBlank() }?.let { add("albumId" to it) }
            artistId?.takeIf { it.isNotBlank() }?.let { add("artistId" to it) }
        }
        require(params.isNotEmpty()) {
            "At least one of songId, albumId, or artistId must be provided"
        }
        return params
    }

    private suspend fun requireServerAndSecret(serverId: ServerId): Pair<ServerConfig, String> =
        requireServer(serverId) to requireSecret(serverId)

    private suspend fun resolvePlaylistUsername(
        server: ServerConfig,
        secret: String? = null,
        endpoint: ResolvedServerEndpoint? = null,
    ): String? {
        if (server.authMode == AuthMode.SUBSONIC_TOKEN_SALT) return server.username

        return try {
            val apiKey = (secret ?: serverRepository.getDecryptedSecret(server.id))
                ?.takeIf { it.isNotBlank() } ?: return null
            httpExecutor.executeAuthenticated(
                server = server,
                secret = apiKey,
                endpoint = "tokenInfo",
                singleAttemptEndpoint = endpoint ?: httpExecutor.preferredEndpoint(server),
            ).tokenInfo?.username?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun requireServer(serverId: ServerId): ServerConfig =
        findServer(serverId) ?: throw IllegalStateException("Server not found: ${serverId.value}")

    private suspend fun findServer(serverId: ServerId): ServerConfig? =
        serverRepository.servers.first().firstOrNull { it.id == serverId }

    private suspend fun requireSecret(serverId: ServerId): String =
        serverRepository.getDecryptedSecret(serverId)
            ?: throw IllegalStateException("Missing credentials for server: ${serverId.value}")

    private companion object {
        const val MAX_DIRECTORY_FALLBACK_REQUESTS = 8
    }
}
