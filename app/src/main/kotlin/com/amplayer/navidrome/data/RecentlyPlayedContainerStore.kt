package com.amplayer.navidrome.data

import android.content.Context
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.PluginPayloadSanitizer
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.ui.HomeShelfItem
import com.amplayer.navidrome.ui.ListenNowLoader
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

interface RecentlyPlayedContainerStorage {
    suspend fun load(serverId: ServerId): ImmutableList<HomeShelfItem>
    suspend fun save(serverId: ServerId, items: List<HomeShelfItem>)
    suspend fun clear(serverId: ServerId)
}

/**
 * Per-[ServerId] JSON file persistence under `filesDir/recently_played_containers/` for
 * Home "Recently Played" parent containers (albums, playlists, podcasts).
 */
@Singleton
class RecentlyPlayedContainerStore(
    private val rootDir: File,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : RecentlyPlayedContainerStorage {

    @Inject
    constructor(@ApplicationContext context: Context) : this(
        rootDir = File(context.filesDir, STORAGE_DIR_NAME),
        ioDispatcher = Dispatchers.IO,
    )

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
    }

    private val fileLocks = ConcurrentHashMap<String, Any>()

    override suspend fun load(serverId: ServerId): ImmutableList<HomeShelfItem> =
        runSuspendCatching {
            withContext(ioDispatcher) {
                val fileName = fileNameFor(serverId)
                synchronized(fileLocks.computeIfAbsent(fileName) { Any() }) {
                    val file = File(rootDir, fileName)
                    if (!file.isFile) return@synchronized persistentListOf()
                    val raw = file.readText(Charsets.UTF_8).takeIf { it.isNotBlank() }
                        ?: return@synchronized persistentListOf()
                    val envelope = json.decodeFromString(RecentlyPlayedEnvelopeDto.serializer(), raw)
                    if (envelope.serverId != serverId.value) return@synchronized persistentListOf()
                    val seen = HashSet<String>(envelope.items.size)
                    envelope.items
                        .asSequence()
                        .mapNotNull { it.toDomainOrNull(serverId) }
                        .filter { seen.add(it.stableKey) }
                        .take(MAX_PERSISTED_ITEMS)
                        .toImmutableList()
                }
            }
        }.getOrDefault(persistentListOf())

    override suspend fun save(serverId: ServerId, items: List<HomeShelfItem>) {
        runSuspendCatching {
            withContext(ioDispatcher) {
                val seen = HashSet<String>(minOf(items.size, MAX_PERSISTED_ITEMS))
                val dtos = items
                    .asSequence()
                    .mapNotNull { item ->
                        if (!seen.add(item.stableKey)) return@mapNotNull null
                        item.toDtoOrNull()
                    }
                    .take(MAX_PERSISTED_ITEMS)
                    .toList()
                val fileName = fileNameFor(serverId)
                synchronized(fileLocks.computeIfAbsent(fileName) { Any() }) {
                    val target = File(rootDir, fileName)
                    if (dtos.isEmpty()) {
                        if (target.exists()) target.delete()
                        return@synchronized
                    }
                    val encoded = json.encodeToString(
                        RecentlyPlayedEnvelopeDto.serializer(),
                        RecentlyPlayedEnvelopeDto(
                            version = SCHEMA_VERSION,
                            serverId = serverId.value,
                            items = dtos,
                        ),
                    )
                    rootDir.mkdirs()
                    val temp = File(rootDir, "$fileName.tmp")
                    temp.writeText(encoded, Charsets.UTF_8)
                    if (!temp.renameTo(target)) {
                        target.writeText(encoded, Charsets.UTF_8)
                        temp.delete()
                    }
                }
            }
        }
    }

    override suspend fun clear(serverId: ServerId) {
        runSuspendCatching {
            withContext(ioDispatcher) {
                val fileName = fileNameFor(serverId)
                synchronized(fileLocks.computeIfAbsent(fileName) { Any() }) {
                    val target = File(rootDir, fileName)
                    if (target.exists()) target.delete()
                    val temp = File(rootDir, "$fileName.tmp")
                    if (temp.exists()) temp.delete()
                }
            }
        }
    }

    private fun fileNameFor(serverId: ServerId): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(serverId.value.toByteArray(Charsets.UTF_8))
        val hex = digest.take(16).joinToString("") { "%02x".format(it) }
        return "rp_$hex.json"
    }

    companion object {
        const val STORAGE_DIR_NAME: String = "recently_played_containers"
        private const val SCHEMA_VERSION: Int = 1
        private const val MAX_PERSISTED_ITEMS: Int = ListenNowLoader.HOME_SECTION_PAGE_SIZE
        private const val MAX_PAYLOAD_CHARS: Int = 16_384
        private const val MAX_PAYLOAD_ARRAY_ELEMENTS: Int = 16
    }

    @Serializable
    private data class RecentlyPlayedEnvelopeDto(
        val version: Int = SCHEMA_VERSION,
        val serverId: String,
        val items: List<RecentlyPlayedEntryDto> = emptyList(),
    )

    @Serializable
    private data class ArtistRefDto(
        val id: String,
        val name: String,
    )

    @Serializable
    private data class RecentlyPlayedEntryDto(
        val kind: String,
        val id: String,
        val title: String,
        val displayArtist: String = "",
        val artistId: String? = null,
        val artists: List<ArtistRefDto> = emptyList(),
        val coverArtId: String? = null,
        val year: Int? = null,
        val genres: List<String> = emptyList(),
        val songCount: Int = 0,
        val durationSec: Int = 0,
        val playCount: Long = 0L,
        val isStarred: Boolean = false,
        val createdAtEpochMs: Long? = null,
        val comment: String? = null,
        val owner: String? = null,
        val isPublic: Boolean = false,
        val isSmart: Boolean = false,
        val isReadOnly: Boolean = false,
        val host: String = "",
        val hostId: String? = null,
        val description: String = "",
        val category: String = "",
        val episodeCount: Int = 0,
        val subscribed: Boolean = false,
        val subtitleOverride: String? = null,
        val sourcePayloadJson: String? = null,
    ) {
        fun toDomainOrNull(serverId: ServerId): HomeShelfItem? {
            val cleanId = id.trim()
            val cleanTitle = title.trim()
            if (cleanId.isEmpty() || cleanTitle.isEmpty()) return null
            return when (kind) {
                KIND_ALBUM -> HomeShelfItem.Album(
                    album = Album(
                        id = cleanId,
                        serverId = serverId,
                        title = cleanTitle,
                        displayArtist = displayArtist,
                        artistId = artistId?.takeIf { it.isNotBlank() },
                        artists = artists
                            .mapNotNull { ref ->
                                val rid = ref.id.trim()
                                val rname = ref.name.trim()
                                if (rid.isEmpty() || rname.isEmpty()) null else ArtistRef(rid, rname)
                            }
                            .toImmutableList(),
                        coverArtId = coverArtId?.takeIf { it.isNotBlank() },
                        year = year,
                        genres = genres.filter { it.isNotBlank() }.toImmutableList(),
                        songCount = songCount.coerceAtLeast(0),
                        durationSec = durationSec.coerceAtLeast(0),
                        playCount = playCount.coerceAtLeast(0L),
                        isStarred = isStarred,
                        createdAtEpochMs = createdAtEpochMs,
                        sourcePayloadJson = sourcePayloadJson,
                    ),
                )
                KIND_PLAYLIST -> HomeShelfItem.Playlist(
                    playlist = Playlist(
                        id = cleanId,
                        serverId = serverId,
                        name = cleanTitle,
                        comment = comment,
                        owner = owner,
                        isPublic = isPublic,
                        songCount = songCount.coerceAtLeast(0),
                        durationSec = durationSec.coerceAtLeast(0),
                        coverArtId = coverArtId?.takeIf { it.isNotBlank() },
                        isSmart = isSmart,
                        isReadOnly = isReadOnly,
                        sourcePayloadJson = sourcePayloadJson,
                    ),
                    eyebrow = "",
                    subtitleOverride = subtitleOverride,
                )
                KIND_PODCAST -> HomeShelfItem.Podcast(
                    podcast = Podcast(
                        id = cleanId,
                        title = cleanTitle,
                        host = host,
                        hostId = hostId?.takeIf { it.isNotBlank() },
                        description = description,
                        category = category,
                        coverArt = coverArtId?.takeIf { it.isNotBlank() },
                        episodeCount = episodeCount.coerceAtLeast(0),
                        subscribed = subscribed,
                        sourcePayloadJson = sourcePayloadJson,
                        serverId = serverId,
                    ),
                    serverId = serverId,
                    eyebrow = "",
                    subtitleOverride = subtitleOverride,
                )
                else -> null
            }
        }
    }

    private fun HomeShelfItem.toDtoOrNull(): RecentlyPlayedEntryDto? = when (this) {
        is HomeShelfItem.Album -> RecentlyPlayedEntryDto(
            kind = KIND_ALBUM,
            id = album.id,
            title = album.title,
            displayArtist = album.displayArtist,
            artistId = album.artistId,
            artists = album.artists.map { ArtistRefDto(id = it.id, name = it.name) },
            coverArtId = album.coverArtId,
            year = album.year,
            genres = album.genres,
            songCount = album.songCount,
            durationSec = album.durationSec,
            playCount = album.playCount,
            isStarred = album.isStarred,
            createdAtEpochMs = album.createdAtEpochMs,
            sourcePayloadJson = sanitizePayload(album.sourcePayloadJson),
        )
        is HomeShelfItem.Playlist -> RecentlyPlayedEntryDto(
            kind = KIND_PLAYLIST,
            id = playlist.id,
            title = playlist.name,
            comment = playlist.comment,
            owner = playlist.owner,
            isPublic = playlist.isPublic,
            songCount = playlist.songCount,
            durationSec = playlist.durationSec,
            coverArtId = playlist.coverArtId,
            isSmart = playlist.isSmart,
            isReadOnly = playlist.isReadOnly,
            subtitleOverride = subtitleOverride,
            sourcePayloadJson = sanitizePayload(playlist.sourcePayloadJson),
        )
        is HomeShelfItem.Podcast -> RecentlyPlayedEntryDto(
            kind = KIND_PODCAST,
            id = podcast.id,
            title = podcast.title,
            host = podcast.host,
            hostId = podcast.hostId,
            description = podcast.description,
            category = podcast.category,
            coverArtId = podcast.coverArt,
            episodeCount = podcast.episodeCount,
            subscribed = podcast.subscribed,
            subtitleOverride = subtitleOverride,
            sourcePayloadJson = sanitizePayload(podcast.sourcePayloadJson),
        )
        is HomeShelfItem.SongItem,
        is HomeShelfItem.ArtistItem,
        is HomeShelfItem.GenreItem,
        is HomeShelfItem.ArtistRadioItem,
        -> null
    }

    private fun sanitizePayload(raw: String?): String? = PluginPayloadSanitizer.sanitize(
        raw = raw,
        maxChars = MAX_PAYLOAD_CHARS,
        maxArrayElements = MAX_PAYLOAD_ARRAY_ELEMENTS,
    )
}

private const val KIND_ALBUM = "album"
private const val KIND_PLAYLIST = "playlist"
private const val KIND_PODCAST = "podcast"
