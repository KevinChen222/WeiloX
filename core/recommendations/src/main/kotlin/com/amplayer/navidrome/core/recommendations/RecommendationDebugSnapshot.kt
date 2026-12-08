package com.amplayer.navidrome.core.recommendations

import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.LocalCuePlaybackPath
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.BufferedWriter
import java.io.InputStream
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.zip.Deflater
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlinx.collections.immutable.toImmutableList
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream

/**
 * Credential-free, URL-free diagnostic snapshot of an active server's local recommendation corpus
 * and signals, serialized as UTF-8 JSON inside a `.json.gz` archive for offline JVM evaluation.
 */
@Serializable
data class RecommendationDebugSnapshot(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val serverName: String,
    val serverKind: String,
    val folderKey: String,
    val exportedAtEpochMs: Long,
    val zoneId: String,
    val samplingCursor: String? = null,
    val songs: List<SnapshotSong> = emptyList(),
    val albums: List<SnapshotAlbum> = emptyList(),
    val starredArtistIds: List<String> = emptyList(),
    val userPlaylistSongIds: List<String> = emptyList(),
    val listenEvents: List<SnapshotListenEvent> = emptyList(),
    val legacyHistory: Map<String, Long> = emptyMap(),
    val recentExposureDaysAgo: Map<String, Int> = emptyMap(),
) {
    companion object {
        const val CURRENT_SCHEMA_VERSION = 1
    }
}

@Serializable
data class SnapshotArtistRef(
    val id: String,
    val name: String,
)

@Serializable
data class SnapshotSong(
    val id: String,
    val title: String,
    val albumId: String? = null,
    val albumTitle: String? = null,
    val displayArtist: String,
    val artistId: String? = null,
    val artists: List<SnapshotArtistRef> = emptyList(),
    val genres: List<String> = emptyList(),
    val composers: List<String> = emptyList(),
    val trackNumber: Int? = null,
    val discNumber: Int = 1,
    val year: Int? = null,
    val durationMs: Long = 0L,
    val playCount: Long = 0L,
    val playedAtEpochMs: Long? = null,
    val isStarred: Boolean = false,
    val starredAtEpochMs: Long? = null,
    val userRating: Int? = null,
    val createdAtEpochMs: Long? = null,
    val bpm: Int? = null,
    val recordLabel: String? = null,
    val releaseVersion: String? = null,
    val originalReleaseDate: String? = null,
    val musicFolderId: String? = null,
    val cuePath: String? = null,
    val cueFrameRate75Start: Long? = null,
    val cueFrameRate75End: Long? = null,
    val cuePregapFrames75: Long? = null,
) {
    fun toDomain(serverId: ServerId): Song = Song(
        id = id,
        serverId = serverId,
        title = title.ifBlank { id },
        albumId = albumId?.takeIf(String::isNotBlank),
        albumTitle = albumTitle?.takeIf(String::isNotBlank),
        displayArtist = displayArtist,
        artistId = artistId?.takeIf(String::isNotBlank),
        artists = artists.mapNotNull { ref ->
            val cleanId = ref.id.trim()
            val cleanName = ref.name.trim()
            if (cleanId.isNotEmpty() && cleanName.isNotEmpty()) ArtistRef(cleanId, cleanName) else null
        }.toImmutableList(),
        genres = genres.filter(String::isNotBlank).toImmutableList(),
        composers = composers.filter(String::isNotBlank).toImmutableList(),
        trackNumber = trackNumber,
        discNumber = discNumber.coerceAtLeast(1),
        year = year,
        durationMs = durationMs.coerceAtLeast(0L),
        playCount = playCount.coerceAtLeast(0L),
        isStarred = isStarred,
        starredAtEpochMs = starredAtEpochMs,
        userRating = userRating?.takeIf { it in 1..5 },
        path = cuePath?.takeIf { LocalCuePlaybackPath.decode(it) != null },
        musicFolderId = musicFolderId?.takeIf(String::isNotBlank),
        createdAtEpochMs = createdAtEpochMs,
        recordLabel = recordLabel?.takeIf(String::isNotBlank),
        releaseVersion = releaseVersion?.takeIf(String::isNotBlank),
        originalReleaseDate = originalReleaseDate?.takeIf(String::isNotBlank),
        cueFrameRate75Start = cueFrameRate75Start,
        cueFrameRate75End = cueFrameRate75End,
        cuePregapFrames75 = cuePregapFrames75,
        bpm = bpm?.takeIf { it > 0 },
        playedAtEpochMs = playedAtEpochMs,
    )
}

@Serializable
data class SnapshotAlbum(
    val id: String,
    val title: String,
    val isStarred: Boolean = false,
    val playCount: Long = 0L,
    val year: Int? = null,
)

@Serializable
data class SnapshotListenEvent(
    val eventId: String,
    val songId: String,
    val occurredAtMs: Long,
    val heardMs: Long = 0L,
    val outcome: String,
)

fun Song.toSnapshotSong(): SnapshotSong = SnapshotSong(
    id = id,
    title = title,
    albumId = albumId,
    albumTitle = albumTitle,
    displayArtist = displayArtist,
    artistId = artistId,
    artists = artists.map { SnapshotArtistRef(id = it.id, name = it.name) },
    genres = genres.toList(),
    composers = composers.toList(),
    trackNumber = trackNumber,
    discNumber = discNumber,
    year = year,
    durationMs = durationMs,
    playCount = playCount,
    playedAtEpochMs = playedAtEpochMs,
    isStarred = isStarred,
    starredAtEpochMs = starredAtEpochMs,
    userRating = userRating,
    createdAtEpochMs = createdAtEpochMs,
    bpm = bpm,
    recordLabel = recordLabel,
    releaseVersion = releaseVersion,
    originalReleaseDate = originalReleaseDate,
    musicFolderId = musicFolderId,
    cuePath = sanitizeCuePathForSnapshot(path),
    cueFrameRate75Start = cueFrameRate75Start,
    cueFrameRate75End = cueFrameRate75End,
    cuePregapFrames75 = cuePregapFrames75,
)

private const val OPAQUE_CUE_SOURCE_PREFIX = "opaque:"

internal fun sanitizeCuePathForSnapshot(rawPath: String?): String? {
    val decoded = LocalCuePlaybackPath.decode(rawPath) ?: return null
    val opaqueSource = if (decoded.sourceUri.startsWith(OPAQUE_CUE_SOURCE_PREFIX)) {
        decoded.sourceUri
    } else {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(decoded.sourceUri.toByteArray(StandardCharsets.UTF_8))
        val hex = digest.joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
        "$OPAQUE_CUE_SOURCE_PREFIX$hex"
    }
    return LocalCuePlaybackPath(
        sourceUri = opaqueSource,
        startMs = decoded.startMs,
        endMs = decoded.endMs,
    ).encode()
}

/** Pure-JVM codec for reading and streaming `.json.gz` recommendation debug snapshots. */
object RecommendationDebugSnapshotCodec {
    @OptIn(ExperimentalSerializationApi::class)
    internal val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
        explicitNulls = false
    }

    private val stringListSerializer = ListSerializer(String.serializer())
    private val eventListSerializer = ListSerializer(SnapshotListenEvent.serializer())
    private val longMapSerializer = MapSerializer(String.serializer(), Long.serializer())
    private val intMapSerializer = MapSerializer(String.serializer(), Int.serializer())
    private const val STREAM_BUFFER_BYTES = 128 * 1024
    private const val DEFLATE_BUFFER_BYTES = 64 * 1024
    private const val WRITER_BUFFER_CHARS = 64 * 1024

    /**
     * Streams a complete `.json.gz` snapshot to [outputStream] while keeping memory bounded to
     * one batch at a time. Callers invoke [writeSongs] and [writeAlbums] with chunks read from
     * storage; neither list is buffered in memory.
     */
    suspend fun writeStreamingGzip(
        outputStream: OutputStream,
        serverName: String,
        serverKind: String,
        folderKey: String,
        exportedAtEpochMs: Long,
        zoneId: String,
        samplingCursor: String?,
        starredArtistIds: List<String>,
        userPlaylistSongIds: List<String>,
        listenEvents: List<SnapshotListenEvent>,
        legacyHistory: Map<String, Long>,
        recentExposureDaysAgo: Map<String, Int>,
        writeSongs: suspend ((SnapshotSong) -> Unit) -> Unit,
        writeAlbums: suspend ((SnapshotAlbum) -> Unit) -> Unit,
    ) {
        // Diagnostic exports favour throughput over compression ratio.
        object : GZIPOutputStream(BufferedOutputStream(outputStream, STREAM_BUFFER_BYTES), DEFLATE_BUFFER_BYTES) {
            init {
                def.setLevel(Deflater.BEST_SPEED)
            }
        }.use { gzip ->
            BufferedWriter(OutputStreamWriter(gzip, StandardCharsets.UTF_8), WRITER_BUFFER_CHARS).use { writer ->
                writer.write("{\"schemaVersion\":")
                writer.write(RecommendationDebugSnapshot.CURRENT_SCHEMA_VERSION.toString())
                writer.write(",\"serverName\":")
                writer.write(json.encodeToString(String.serializer(), serverName))
                writer.write(",\"serverKind\":")
                writer.write(json.encodeToString(String.serializer(), serverKind))
                writer.write(",\"folderKey\":")
                writer.write(json.encodeToString(String.serializer(), folderKey))
                writer.write(",\"exportedAtEpochMs\":")
                writer.write(exportedAtEpochMs.toString())
                writer.write(",\"zoneId\":")
                writer.write(json.encodeToString(String.serializer(), zoneId))
                if (samplingCursor != null) {
                    writer.write(",\"samplingCursor\":")
                    writer.write(json.encodeToString(String.serializer(), samplingCursor))
                }

                writer.write(",\"songs\":[")
                var firstSong = true
                writeSongs { song ->
                    if (!firstSong) writer.write(",")
                    firstSong = false
                    writer.write(json.encodeToString(SnapshotSong.serializer(), song))
                }
                writer.write("]")

                writer.write(",\"albums\":[")
                var firstAlbum = true
                writeAlbums { album ->
                    if (!firstAlbum) writer.write(",")
                    firstAlbum = false
                    writer.write(json.encodeToString(SnapshotAlbum.serializer(), album))
                }
                writer.write("]")

                writer.write(",\"starredArtistIds\":")
                writer.write(json.encodeToString(stringListSerializer, starredArtistIds))
                writer.write(",\"userPlaylistSongIds\":")
                writer.write(json.encodeToString(stringListSerializer, userPlaylistSongIds))
                writer.write(",\"listenEvents\":")
                writer.write(json.encodeToString(eventListSerializer, listenEvents))
                writer.write(",\"legacyHistory\":")
                writer.write(json.encodeToString(longMapSerializer, legacyHistory))
                writer.write(",\"recentExposureDaysAgo\":")
                writer.write(json.encodeToString(intMapSerializer, recentExposureDaysAgo))
                writer.write("}")
                writer.flush()
            }
        }
    }

    /** Convenience synchronous writer for tests and small in-memory snapshots. */
    fun writeGzip(outputStream: OutputStream, snapshot: RecommendationDebugSnapshot) {
        GZIPOutputStream(outputStream, 16 * 1024).use { gzip ->
            BufferedWriter(OutputStreamWriter(gzip, StandardCharsets.UTF_8), 32 * 1024).use { writer ->
                writer.write(json.encodeToString(RecommendationDebugSnapshot.serializer(), snapshot))
                writer.flush()
            }
        }
    }

    @OptIn(ExperimentalSerializationApi::class)
    fun readGzip(inputStream: InputStream): RecommendationDebugSnapshot {
        return GZIPInputStream(BufferedInputStream(inputStream, 32 * 1024), 32 * 1024).use { gzip ->
            json.decodeFromStream(RecommendationDebugSnapshot.serializer(), gzip)
        }
    }

    fun readGzip(path: Path): RecommendationDebugSnapshot =
        Files.newInputStream(path).use(::readGzip)
}
