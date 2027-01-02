package com.amplayer.navidrome.core.database.mapper

import com.amplayer.navidrome.core.database.entity.AlbumArtistCrossRef
import com.amplayer.navidrome.core.database.entity.AlbumEntity
import com.amplayer.navidrome.core.database.entity.AlbumWithRelations
import com.amplayer.navidrome.core.database.entity.ArtistEntity
import com.amplayer.navidrome.core.database.entity.GenreEntity
import com.amplayer.navidrome.core.database.entity.MusicFolderEntity
import com.amplayer.navidrome.core.database.entity.PlaylistEntity
import com.amplayer.navidrome.core.database.entity.ReplayGainEmbedded
import com.amplayer.navidrome.core.database.entity.SongArtistCrossRef
import com.amplayer.navidrome.core.database.entity.SongEntity
import com.amplayer.navidrome.core.database.entity.SongGenreCrossRef
import com.amplayer.navidrome.core.database.entity.SongWithRelations
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.Genre
import com.amplayer.navidrome.core.model.MusicFolder
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.PluginPayloadSanitizer
import com.amplayer.navidrome.core.model.ReplayGainInfo
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toImmutableMap

fun Album.toEntity(): AlbumEntity = AlbumEntity(
    serverId = serverId.value,
    id = id,
    title = title,
    sortName = sortName,
    displayArtist = displayArtist,
    artistId = artistId,
    coverArtId = coverArtId,
    year = year,
    genres = genres.toList(),
    songCount = songCount,
    durationSec = durationSec,
    playCount = playCount,
    isStarred = isStarred,
    starredAtEpochMs = starredAtEpochMs,
    createdAtEpochMs = createdAtEpochMs,
    isCompilation = isCompilation,
    discTitles = discTitles.toMap(),
    musicFolderId = musicFolderId,
    copyright = copyright,
    recordLabel = recordLabel,
    catalogNumber = catalogNumber,
    releaseVersion = releaseVersion,
    originalReleaseDate = originalReleaseDate,
    musicBrainzId = musicBrainzId,
    sourcePayloadJson = if (serverId.isPluginId) PluginPayloadSanitizer.sanitize(sourcePayloadJson) else sourcePayloadJson,
    releaseTypes = releaseTypes.toList(),
    description = description,
    isExplicit = isExplicit,
)

fun Album.toArtistCrossRefs(): List<AlbumArtistCrossRef> {
    val result = ArrayList<AlbumArtistCrossRef>(artists.size + albumArtists.size)
    val seenKeys = HashSet<Pair<String, String>>()

    artists.forEachIndexed { index, ref ->
        val key = ref.id to AlbumArtistCrossRef.ROLE_ARTIST
        if (seenKeys.add(key)) {
            result.add(
                AlbumArtistCrossRef(
                    serverId = serverId.value,
                    albumId = id,
                    artistId = ref.id,
                    artistName = ref.name,
                    role = AlbumArtistCrossRef.ROLE_ARTIST,
                    position = index,
                ),
            )
        }
    }
    albumArtists.forEachIndexed { index, ref ->
        val key = ref.id to AlbumArtistCrossRef.ROLE_ALBUM_ARTIST
        if (seenKeys.add(key)) {
            result.add(
                AlbumArtistCrossRef(
                    serverId = serverId.value,
                    albumId = id,
                    artistId = ref.id,
                    artistName = ref.name,
                    role = AlbumArtistCrossRef.ROLE_ALBUM_ARTIST,
                    position = index,
                ),
            )
        }
    }
    return result
}

fun AlbumWithRelations.toDomain(): Album {
    val (artists, albumArtists) = partitionAlbumArtistRefs(
        artistRefs = artistRefs,
        serverId = album.serverId,
    )

    return Album(
        id = album.id,
        serverId = ServerId(album.serverId),
        title = album.title,
        sortName = album.sortName,
        displayArtist = album.displayArtist,
        artistId = album.artistId,
        artists = artists,
        albumArtists = albumArtists,
        coverArtId = album.coverArtId,
        year = album.year,
        genres = if (album.genres.isEmpty()) persistentListOf() else album.genres.toImmutableList(),
        songCount = album.songCount,
        durationSec = album.durationSec,
        playCount = album.playCount,
        isStarred = album.isStarred,
        starredAtEpochMs = album.starredAtEpochMs,
        createdAtEpochMs = album.createdAtEpochMs,
        isCompilation = album.isCompilation,
        discTitles = if (album.discTitles.isEmpty()) persistentMapOf() else album.discTitles.toImmutableMap(),
        musicFolderId = album.musicFolderId,
        copyright = album.copyright,
        recordLabel = album.recordLabel,
        catalogNumber = album.catalogNumber,
        releaseVersion = album.releaseVersion,
        originalReleaseDate = album.originalReleaseDate,
        musicBrainzId = album.musicBrainzId,
        sourcePayloadJson = album.sourcePayloadJson,
        releaseTypes = if (album.releaseTypes.isEmpty()) persistentListOf() else album.releaseTypes.toImmutableList(),
        description = album.description,
        isExplicit = album.isExplicit,
    )
}

private fun partitionAlbumArtistRefs(
    artistRefs: List<AlbumArtistCrossRef>,
    serverId: String,
): Pair<ImmutableList<ArtistRef>, ImmutableList<ArtistRef>> {
    if (artistRefs.isEmpty()) return persistentListOf<ArtistRef>() to persistentListOf()
    var artistList: ArrayList<ArtistRef>? = null
    var albumArtistList: ArrayList<ArtistRef>? = null
    var lastArtistPos = Int.MIN_VALUE
    var lastAlbumArtistPos = Int.MIN_VALUE
    var artistsOutOfOrder = false
    var albumArtistsOutOfOrder = false

    for (i in artistRefs.indices) {
        val ref = artistRefs[i]
        if (ref.serverId != serverId) continue
        when (ref.role) {
            AlbumArtistCrossRef.ROLE_ARTIST -> {
                if (!artistsOutOfOrder) {
                    if (ref.position < lastArtistPos) {
                        artistsOutOfOrder = true
                    } else {
                        lastArtistPos = ref.position
                        val list = artistList ?: ArrayList<ArtistRef>(artistRefs.size).also { artistList = it }
                        list.add(ArtistRef(id = ref.artistId, name = ref.artistName))
                    }
                }
            }
            AlbumArtistCrossRef.ROLE_ALBUM_ARTIST -> {
                if (!albumArtistsOutOfOrder) {
                    if (ref.position < lastAlbumArtistPos) {
                        albumArtistsOutOfOrder = true
                    } else {
                        lastAlbumArtistPos = ref.position
                        val list = albumArtistList ?: ArrayList<ArtistRef>(artistRefs.size).also { albumArtistList = it }
                        list.add(ArtistRef(id = ref.artistId, name = ref.artistName))
                    }
                }
            }
        }
    }

    val artists = when {
        artistsOutOfOrder -> artistRefs
            .filter { it.serverId == serverId && it.role == AlbumArtistCrossRef.ROLE_ARTIST }
            .sortedBy { it.position }
            .map { ArtistRef(id = it.artistId, name = it.artistName) }
            .toImmutableList()
        artistList == null -> persistentListOf()
        else -> artistList.toImmutableList()
    }
    val albumArtists = when {
        albumArtistsOutOfOrder -> artistRefs
            .filter { it.serverId == serverId && it.role == AlbumArtistCrossRef.ROLE_ALBUM_ARTIST }
            .sortedBy { it.position }
            .map { ArtistRef(id = it.artistId, name = it.artistName) }
            .toImmutableList()
        albumArtistList == null -> persistentListOf()
        else -> albumArtistList.toImmutableList()
    }
    return artists to albumArtists
}

fun ReplayGainInfo.toEmbedded(): ReplayGainEmbedded? {
    val hasAnyValue = trackGainDb != null ||
        albumGainDb != null ||
        trackPeak != null ||
        albumPeak != null ||
        baseGainDb != null ||
        fallbackGainDb != null
    if (!hasAnyValue) return null
    return ReplayGainEmbedded(
        trackGainDb = trackGainDb,
        albumGainDb = albumGainDb,
        trackPeak = trackPeak,
        albumPeak = albumPeak,
        baseGainDb = baseGainDb,
        fallbackGainDb = fallbackGainDb,
    )
}

fun ReplayGainEmbedded.toDomain(): ReplayGainInfo = ReplayGainInfo(
    trackGainDb = trackGainDb,
    albumGainDb = albumGainDb,
    trackPeak = trackPeak,
    albumPeak = albumPeak,
    baseGainDb = baseGainDb,
    fallbackGainDb = fallbackGainDb,
)

fun Song.toEntity(
    createdAtEpochMs: Long? = this.createdAtEpochMs,
    payloadAlreadySanitized: Boolean = false,
): SongEntity = SongEntity(
    serverId = serverId.value,
    id = id,
    title = title,
    albumId = albumId,
    albumTitle = albumTitle,
    displayArtist = displayArtist,
    artistId = artistId,
    displayAlbumArtist = displayAlbumArtist,
    coverArtId = coverArtId,
    trackNumber = trackNumber,
    discNumber = discNumber,
    year = year,
    durationMs = durationMs,
    sizeBytes = sizeBytes,
    suffix = suffix,
    contentType = contentType,
    bitRateKbps = bitRateKbps,
    bitDepth = bitDepth,
    samplingRateHz = samplingRateHz,
    channelCount = channelCount,
    replayGain = replayGain?.toEmbedded(),
    playCount = playCount,
    isStarred = isStarred,
    starredAtEpochMs = starredAtEpochMs,
    userRating = userRating,
    path = path,
    musicFolderId = musicFolderId,
    isExplicit = isExplicit,
    createdAtEpochMs = createdAtEpochMs,
    composers = composers.toList(),
    relativeDirectoryPath = relativeDirectoryPath,
    fileName = fileName,
    isHiRes = isHiRes,
    recordLabel = recordLabel,
    catalogNumber = catalogNumber,
    releaseVersion = releaseVersion,
    originalReleaseDate = originalReleaseDate,
    musicBrainzId = musicBrainzId,
    dynamicRangeDr = dynamicRangeDr,
    dynamicRangeSource = dynamicRangeSource,
    cueFrameRate75Start = cueFrameRate75Start,
    cueFrameRate75End = cueFrameRate75End,
    cuePregapFrames75 = cuePregapFrames75,
    bpm = bpm,
    playedAtEpochMs = playedAtEpochMs,
    sourcePayloadJson = if (serverId.isPluginId && !payloadAlreadySanitized) {
        PluginPayloadSanitizer.sanitize(sourcePayloadJson)
    } else {
        sourcePayloadJson
    },
)

fun Song.toArtistCrossRefs(): List<SongArtistCrossRef> {
    val result = ArrayList<SongArtistCrossRef>(artists.size + albumArtists.size)
    val seenKeys = HashSet<Pair<String, String>>()

    artists.forEachIndexed { index, ref ->
        val key = ref.id to SongArtistCrossRef.ROLE_ARTIST
        if (seenKeys.add(key)) {
            result.add(
                SongArtistCrossRef(
                    serverId = serverId.value,
                    songId = id,
                    artistId = ref.id,
                    artistName = ref.name,
                    role = SongArtistCrossRef.ROLE_ARTIST,
                    position = index,
                ),
            )
        }
    }
    albumArtists.forEachIndexed { index, ref ->
        val key = ref.id to SongArtistCrossRef.ROLE_ALBUM_ARTIST
        if (seenKeys.add(key)) {
            result.add(
                SongArtistCrossRef(
                    serverId = serverId.value,
                    songId = id,
                    artistId = ref.id,
                    artistName = ref.name,
                    role = SongArtistCrossRef.ROLE_ALBUM_ARTIST,
                    position = index,
                ),
            )
        }
    }
    return result
}

fun Song.toGenreCrossRefs(): List<SongGenreCrossRef> {
    val seen = HashSet<String>(genres.size)
    val result = ArrayList<SongGenreCrossRef>(genres.size)
    genres.forEachIndexed { index, genreName ->
        val trimmed = genreName.trim()
        if (trimmed.isNotEmpty() && seen.add(trimmed)) {
            result.add(
                SongGenreCrossRef(
                    serverId = serverId.value,
                    songId = id,
                    genreName = trimmed,
                    position = index,
                ),
            )
        }
    }
    return result
}

fun SongWithRelations.toDomain(): Song {
    val (artists, albumArtists) = partitionSongArtistRefs(
        artistRefs = artistRefs,
        serverId = song.serverId,
    )
    val genres = mapScopedSongGenres(
        genreRefs = genreRefs,
        serverId = song.serverId,
    )

    return Song(
        id = song.id,
        serverId = ServerId(song.serverId),
        title = song.title,
        albumId = song.albumId,
        albumTitle = song.albumTitle,
        displayArtist = song.displayArtist,
        artistId = song.artistId,
        artists = artists,
        albumArtists = albumArtists,
        displayAlbumArtist = song.displayAlbumArtist,
        genres = genres,
        coverArtId = song.coverArtId,
        trackNumber = song.trackNumber,
        discNumber = song.discNumber,
        year = song.year,
        durationMs = song.durationMs,
        sizeBytes = song.sizeBytes,
        suffix = song.suffix,
        contentType = song.contentType,
        bitRateKbps = song.bitRateKbps,
        bitDepth = song.bitDepth,
        samplingRateHz = song.samplingRateHz,
        channelCount = song.channelCount,
        replayGain = song.replayGain?.toDomain(),
        playCount = song.playCount,
        isStarred = song.isStarred,
        starredAtEpochMs = song.starredAtEpochMs,
        userRating = song.userRating,
        path = song.path,
        musicFolderId = song.musicFolderId,
        isExplicit = song.isExplicit,
        composers = if (song.composers.isEmpty()) persistentListOf() else song.composers.toImmutableList(),
        createdAtEpochMs = song.createdAtEpochMs,
        relativeDirectoryPath = song.relativeDirectoryPath,
        fileName = song.fileName,
        isHiRes = song.isHiRes,
        recordLabel = song.recordLabel,
        catalogNumber = song.catalogNumber,
        releaseVersion = song.releaseVersion,
        originalReleaseDate = song.originalReleaseDate,
        musicBrainzId = song.musicBrainzId,
        dynamicRangeDr = song.dynamicRangeDr,
        dynamicRangeSource = song.dynamicRangeSource,
        cueFrameRate75Start = song.cueFrameRate75Start,
        cueFrameRate75End = song.cueFrameRate75End,
        cuePregapFrames75 = song.cuePregapFrames75,
        bpm = song.bpm,
        playedAtEpochMs = song.playedAtEpochMs,
        sourcePayloadJson = song.sourcePayloadJson,
    )
}

private fun partitionSongArtistRefs(
    artistRefs: List<SongArtistCrossRef>,
    serverId: String,
): Pair<ImmutableList<ArtistRef>, ImmutableList<ArtistRef>> {
    if (artistRefs.isEmpty()) return persistentListOf<ArtistRef>() to persistentListOf()
    var artistList: ArrayList<ArtistRef>? = null
    var albumArtistList: ArrayList<ArtistRef>? = null
    var lastArtistPos = Int.MIN_VALUE
    var lastAlbumArtistPos = Int.MIN_VALUE
    var artistsOutOfOrder = false
    var albumArtistsOutOfOrder = false

    for (i in artistRefs.indices) {
        val ref = artistRefs[i]
        if (ref.serverId != serverId) continue
        when (ref.role) {
            SongArtistCrossRef.ROLE_ARTIST -> {
                if (!artistsOutOfOrder) {
                    if (ref.position < lastArtistPos) {
                        artistsOutOfOrder = true
                    } else {
                        lastArtistPos = ref.position
                        val list = artistList ?: ArrayList<ArtistRef>(artistRefs.size).also { artistList = it }
                        list.add(ArtistRef(id = ref.artistId, name = ref.artistName))
                    }
                }
            }
            SongArtistCrossRef.ROLE_ALBUM_ARTIST -> {
                if (!albumArtistsOutOfOrder) {
                    if (ref.position < lastAlbumArtistPos) {
                        albumArtistsOutOfOrder = true
                    } else {
                        lastAlbumArtistPos = ref.position
                        val list = albumArtistList ?: ArrayList<ArtistRef>(artistRefs.size).also { albumArtistList = it }
                        list.add(ArtistRef(id = ref.artistId, name = ref.artistName))
                    }
                }
            }
        }
    }

    val artists = when {
        artistsOutOfOrder -> artistRefs
            .filter { it.serverId == serverId && it.role == SongArtistCrossRef.ROLE_ARTIST }
            .sortedBy { it.position }
            .map { ArtistRef(id = it.artistId, name = it.artistName) }
            .toImmutableList()
        artistList == null -> persistentListOf()
        else -> artistList.toImmutableList()
    }
    val albumArtists = when {
        albumArtistsOutOfOrder -> artistRefs
            .filter { it.serverId == serverId && it.role == SongArtistCrossRef.ROLE_ALBUM_ARTIST }
            .sortedBy { it.position }
            .map { ArtistRef(id = it.artistId, name = it.artistName) }
            .toImmutableList()
        albumArtistList == null -> persistentListOf()
        else -> albumArtistList.toImmutableList()
    }
    return artists to albumArtists
}

private fun mapScopedSongGenres(
    genreRefs: List<SongGenreCrossRef>,
    serverId: String,
): ImmutableList<String> {
    if (genreRefs.isEmpty()) return persistentListOf()
    var genreList: ArrayList<String>? = null
    var lastPos = Int.MIN_VALUE
    var outOfOrder = false
    for (i in genreRefs.indices) {
        val ref = genreRefs[i]
        if (ref.serverId != serverId) continue
        if (ref.position < lastPos) {
            outOfOrder = true
            break
        }
        lastPos = ref.position
        val list = genreList ?: ArrayList<String>(genreRefs.size).also { genreList = it }
        list.add(ref.genreName)
    }
    return when {
        outOfOrder -> genreRefs
            .filter { it.serverId == serverId }
            .sortedBy { it.position }
            .map { it.genreName }
            .toImmutableList()
        genreList == null -> persistentListOf()
        else -> genreList.toImmutableList()
    }
}

fun Artist.toEntity(): ArtistEntity = ArtistEntity(
    serverId = serverId.value,
    id = id,
    name = name,
    sortName = sortName,
    albumCount = albumCount,
    coverArtId = coverArtId,
    artistImageUrl = artistImageUrl,
    isStarred = isStarred,
    starredAtEpochMs = starredAtEpochMs,
    roles = roles.toList(),
    sourcePayloadJson = if (serverId.isPluginId) PluginPayloadSanitizer.sanitize(sourcePayloadJson) else sourcePayloadJson,
)

fun ArtistEntity.toDomain(): Artist = Artist(
    id = id,
    serverId = ServerId(serverId),
    name = name,
    sortName = sortName,
    albumCount = albumCount,
    coverArtId = coverArtId,
    artistImageUrl = artistImageUrl,
    isStarred = isStarred,
    starredAtEpochMs = starredAtEpochMs,
    roles = roles.toImmutableList(),
    sourcePayloadJson = sourcePayloadJson,
)

fun Playlist.toEntity(): PlaylistEntity = PlaylistEntity(
    serverId = serverId.value,
    id = id,
    name = name,
    comment = comment,
    owner = owner,
    isPublic = isPublic,
    songCount = songCount,
    durationSec = durationSec,
    coverArtId = coverArtId,
    createdAtEpochMs = createdAtEpochMs,
    changedAtEpochMs = changedAtEpochMs,
    isSmart = isSmart,
    isReadOnly = isReadOnly,
    sourcePayloadJson = if (serverId.isPluginId) PluginPayloadSanitizer.sanitize(sourcePayloadJson) else sourcePayloadJson,
)

fun PlaylistEntity.toDomain(): Playlist = Playlist(
    id = id,
    serverId = ServerId(serverId),
    name = name,
    comment = comment,
    owner = owner,
    isPublic = isPublic,
    songCount = songCount,
    durationSec = durationSec,
    coverArtId = coverArtId,
    createdAtEpochMs = createdAtEpochMs,
    changedAtEpochMs = changedAtEpochMs,
    isSmart = isSmart,
    isReadOnly = isReadOnly,
    sourcePayloadJson = sourcePayloadJson,
)

fun Genre.toEntity(): GenreEntity = GenreEntity(serverId = serverId.value, name = name, songCount = songCount, albumCount = albumCount)
fun GenreEntity.toDomain(): Genre = Genre(name = name, serverId = ServerId(serverId), songCount = songCount, albumCount = albumCount)
fun MusicFolder.toEntity(): MusicFolderEntity = MusicFolderEntity(serverId = serverId.value, id = id, name = name)
fun MusicFolderEntity.toDomain(): MusicFolder = MusicFolder(id = id, serverId = ServerId(serverId), name = name)
