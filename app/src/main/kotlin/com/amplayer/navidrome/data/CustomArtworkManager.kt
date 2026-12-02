package com.amplayer.navidrome.data

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.Rect
import android.net.Uri
import androidx.compose.runtime.Immutable
import com.amplayer.navidrome.core.model.ServerId
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toImmutableMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

enum class CustomArtworkKind(
    val directoryName: String,
    val filePrefix: String,
    val maxTargetSidePx: Int,
    val maxLongEdgePx: Int,
) {
    PLAYLIST_COVER(
        directoryName = "custom_playlist_covers",
        filePrefix = "playlist_cover_",
        maxTargetSidePx = 1024,
        maxLongEdgePx = 4096,
    ),
    ARTIST_IMAGE(
        directoryName = "custom_artist_images",
        filePrefix = "artist_image_",
        maxTargetSidePx = 1024,
        maxLongEdgePx = 4096,
    ),
}

enum class InvalidCustomArtworkReason {
    UNSUPPORTED_URI,
    UNREADABLE,
    EMPTY,
    TOO_LARGE,
    INVALID_DIMENSIONS,
    DECODE_FAILED,
}

internal class InvalidCustomArtwork(
    val reason: InvalidCustomArtworkReason,
    message: String = reason.name,
) : IOException(message)

/**
 * Injection-free, length-prefixed storage key isolating custom artwork strictly by
 * `(serverId, entityId)`, even when either ID contains `:` (e.g. `local:...`, `device-playlist:...`).
 */
object CustomArtworkKey {
    fun encode(serverId: ServerId, entityId: String): String {
        val server = serverId.value
        require(server.isNotBlank()) { "serverId must not be blank" }
        require(entityId.isNotBlank()) { "entityId must not be blank" }
        return "${server.length}:$server:$entityId"
    }

    fun matchesServer(encodedKey: String, serverId: ServerId): Boolean {
        val prefix = "${serverId.value.length}:${serverId.value}:"
        return encodedKey.startsWith(prefix)
    }

    fun decode(encodedKey: String): Pair<ServerId, String>? {
        val firstColon = encodedKey.indexOf(':')
        if (firstColon <= 0) return null
        val serverLen = encodedKey.substring(0, firstColon).toIntOrNull() ?: return null
        if (serverLen <= 0) return null
        val serverStart = firstColon + 1
        val serverEnd = serverStart + serverLen
        if (serverEnd >= encodedKey.length || encodedKey[serverEnd] != ':') return null
        val serverValue = encodedKey.substring(serverStart, serverEnd)
        val entityId = encodedKey.substring(serverEnd + 1)
        if (serverValue.isBlank() || entityId.isBlank()) return null
        return ServerId(serverValue) to entityId
    }
}

internal object CustomArtworkMapCodec {
    private val json = Json { ignoreUnknownKeys = true }

    fun decode(raw: String?): ImmutableMap<String, String> {
        if (raw.isNullOrBlank()) return persistentMapOf()
        return runCatching {
            val parsed = json.decodeFromString<Map<String, String>>(raw)
            parsed.entries
                .filter { (key, value) ->
                    key.isNotBlank() && value.isNotBlank() && CustomArtworkKey.decode(key) != null
                }
                .associate { (key, value) -> key to value }
                .toImmutableMap()
        }.getOrElse { persistentMapOf() }
    }

    fun encode(map: Map<String, String>): String? {
        val clean = map.entries
            .filter { (key, value) ->
                key.isNotBlank() && value.isNotBlank() && CustomArtworkKey.decode(key) != null
            }
            .associate { (key, value) -> key to value }
        return if (clean.isEmpty()) null else json.encodeToString(clean)
    }
}

@Immutable
data class CustomArtworkState(
    val playlistCovers: ImmutableMap<String, String> = persistentMapOf(),
    val artistImages: ImmutableMap<String, String> = persistentMapOf(),
) {
    fun playlistCoverPath(serverId: ServerId, playlistId: String): String? {
        if (playlistId.isBlank()) return null
        return playlistCovers[CustomArtworkKey.encode(serverId, playlistId)]
            ?.takeIf { it.isNotBlank() }
    }

    fun hasPlaylistCover(serverId: ServerId, playlistId: String): Boolean =
        playlistCoverPath(serverId, playlistId) != null

    fun artistImagePath(serverId: ServerId, artistId: String): String? {
        if (artistId.isBlank()) return null
        return artistImages[CustomArtworkKey.encode(serverId, artistId)]
            ?.takeIf { it.isNotBlank() }
    }

    fun hasArtistImage(serverId: ServerId, artistId: String): Boolean =
        artistImagePath(serverId, artistId) != null
}

internal object CustomArtworkValidation {
    const val MAX_INPUT_BYTES = 32L * 1024 * 1024
    private const val MAX_SOURCE_PIXELS = 100_000_000L
    private const val MAX_SOURCE_DIMENSION = 32_768

    data class Target(val width: Int, val height: Int) {
        val side = minOf(width, height)
        val left = (width - side) / 2
        val top = (height - side) / 2
    }

    fun requireContentScheme(scheme: String?) {
        if (scheme != ContentResolver.SCHEME_CONTENT) {
            throw InvalidCustomArtwork(InvalidCustomArtworkReason.UNSUPPORTED_URI)
        }
    }

    fun target(
        width: Int,
        height: Int,
        maxTargetSidePx: Int = 1024,
        maxLongEdgePx: Int = 4096,
    ): Target {
        if (width <= 0 || height <= 0 ||
            width.toLong() * height > MAX_SOURCE_PIXELS ||
            maxOf(width, height) > MAX_SOURCE_DIMENSION
        ) {
            throw InvalidCustomArtwork(InvalidCustomArtworkReason.INVALID_DIMENSIONS)
        }

        // Bound the entire decoder target, including pixels outside a panoramic image's center crop.
        val scale = minOf(
            1.0,
            maxTargetSidePx.toDouble() / minOf(width, height),
            maxLongEdgePx.toDouble() / maxOf(width, height),
        )
        return Target(
            width = (width * scale).roundToInt().coerceAtLeast(1),
            height = (height * scale).roundToInt().coerceAtLeast(1),
        )
    }

    suspend fun copyImage(input: InputStream, output: OutputStream) {
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var total = 0L
        val context = currentCoroutineContext()
        while (true) {
            context.ensureActive()
            val count = input.read(buffer)
            if (count < 0) break
            total += count
            if (total > MAX_INPUT_BYTES) {
                throw InvalidCustomArtwork(InvalidCustomArtworkReason.TOO_LARGE)
            }
            output.write(buffer, 0, count)
        }
        if (total == 0L) {
            throw InvalidCustomArtwork(InvalidCustomArtworkReason.EMPTY)
        }
    }
}

internal fun interface CustomArtworkImageEncoder {
    /** Decodes, center-crops, encodes, and fsyncs [source] into [output], returning the file extension (`png` or `jpg`). */
    fun encode(source: File, output: File, kind: CustomArtworkKind): String
}

private object AndroidImageDecoderArtworkEncoder : CustomArtworkImageEncoder {
    override fun encode(source: File, output: File, kind: CustomArtworkKind): String {
        val bitmap = try {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(source)) { decoder, info, _ ->
                val target = CustomArtworkValidation.target(
                    width = info.size.width,
                    height = info.size.height,
                    maxTargetSidePx = kind.maxTargetSidePx,
                    maxLongEdgePx = kind.maxLongEdgePx,
                )
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setTargetSize(target.width, target.height)
                decoder.crop = Rect(
                    target.left,
                    target.top,
                    target.left + target.side,
                    target.top + target.side,
                )
            }
        } catch (_: ImageDecoder.DecodeException) {
            throw InvalidCustomArtwork(InvalidCustomArtworkReason.DECODE_FAILED)
        }
        try {
            val usePng = bitmap.hasAlpha()
            val format = if (usePng) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
            val quality = if (usePng) 100 else 92
            output.outputStream().use { stream ->
                if (!bitmap.compress(format, quality, stream)) {
                    throw IOException("Failed to encode custom artwork")
                }
                stream.fd.sync()
            }
            return if (usePng) "png" else "jpg"
        } finally {
            bitmap.recycle()
        }
    }
}

@Singleton
class CustomArtworkManager internal constructor(
    private val baseFilesDir: File,
    private val preferences: AppUiPreferencesRepository,
    private val openContentStream: (Uri) -> InputStream?,
    private val encoder: CustomArtworkImageEncoder,
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        preferences: AppUiPreferencesRepository,
    ) : this(
        baseFilesDir = context.filesDir,
        preferences = preferences,
        openContentStream = { uri -> context.contentResolver.openInputStream(uri) },
        encoder = AndroidImageDecoderArtworkEncoder,
    )

    private val lock = Mutex()

    private fun directoryFor(kind: CustomArtworkKind): File =
        File(baseFilesDir, kind.directoryName)

    suspend fun importPlaylistCover(serverId: ServerId, playlistId: String, uri: Uri): File =
        importUri(CustomArtworkKind.PLAYLIST_COVER, serverId, playlistId, uri)

    suspend fun clearPlaylistCover(serverId: ServerId, playlistId: String) =
        clearArtwork(CustomArtworkKind.PLAYLIST_COVER, serverId, playlistId)

    suspend fun importArtistImage(serverId: ServerId, artistId: String, uri: Uri): File =
        importUri(CustomArtworkKind.ARTIST_IMAGE, serverId, artistId, uri)

    suspend fun clearArtistImage(serverId: ServerId, artistId: String) =
        clearArtwork(CustomArtworkKind.ARTIST_IMAGE, serverId, artistId)

    suspend fun clearServerArtwork(serverId: ServerId) = lock.withLock {
        currentCoroutineContext().ensureActive()
        withContext(Dispatchers.IO + NonCancellable) {
            val (remainingPlaylists, remainingArtists) =
                preferences.clearCustomArtworkForServer(serverId)
            cleanup(
                dir = directoryFor(CustomArtworkKind.PLAYLIST_COVER),
                activePaths = remainingPlaylists.values,
                prefix = CustomArtworkKind.PLAYLIST_COVER.filePrefix,
            )
            cleanup(
                dir = directoryFor(CustomArtworkKind.ARTIST_IMAGE),
                activePaths = remainingArtists.values,
                prefix = CustomArtworkKind.ARTIST_IMAGE.filePrefix,
            )
        }
    }

    private suspend fun importUri(
        kind: CustomArtworkKind,
        serverId: ServerId,
        entityId: String,
        uri: Uri,
    ): File {
        CustomArtworkValidation.requireContentScheme(uri.scheme)
        return importFromStream(kind, serverId, entityId) { openContentStream(uri) }
    }

    internal suspend fun importFromStream(
        kind: CustomArtworkKind,
        serverId: ServerId,
        entityId: String,
        openStream: () -> InputStream?,
    ): File = lock.withLock {
        withContext(Dispatchers.IO) {
            require(entityId.isNotBlank()) { "entityId must not be blank" }
            val dir = directoryFor(kind)
            if (!dir.isDirectory && !dir.mkdirs()) {
                throw IOException("Unable to create artwork directory: ${dir.name}")
            }
            val id = UUID.randomUUID()
            val source = File(dir, "source_$id.tmp")
            val encoded = File(dir, "${kind.filePrefix}$id.tmp")
            var destination: File? = null
            var committed = false
            try {
                val input = openStream()
                    ?: throw InvalidCustomArtwork(InvalidCustomArtworkReason.UNREADABLE)
                input.use { stream ->
                    source.outputStream().use { out ->
                        CustomArtworkValidation.copyImage(stream, out)
                    }
                }
                val rawExt = encoder.encode(source, encoded, kind).lowercase()
                val safeExt = if (rawExt == "jpg") "jpg" else "png"
                val finalFile = File(dir, "${kind.filePrefix}$id.$safeExt")
                destination = finalFile
                currentCoroutineContext().ensureActive()
                withContext(NonCancellable) {
                    moveAtomically(encoded, finalFile)
                    val activeMap = preferences.setCustomArtworkPath(
                        kind = kind,
                        serverId = serverId,
                        entityId = entityId,
                        path = finalFile.absolutePath,
                    )
                    committed = true
                    cleanup(dir, activePaths = activeMap.values, prefix = kind.filePrefix)
                }
                finalFile
            } finally {
                source.delete()
                encoded.delete()
                if (!committed) {
                    destination?.delete()
                }
            }
        }
    }

    internal suspend fun clearArtwork(
        kind: CustomArtworkKind,
        serverId: ServerId,
        entityId: String,
    ) = lock.withLock {
        currentCoroutineContext().ensureActive()
        withContext(Dispatchers.IO + NonCancellable) {
            if (entityId.isBlank()) return@withContext
            val activeMap = preferences.setCustomArtworkPath(
                kind = kind,
                serverId = serverId,
                entityId = entityId,
                path = null,
            )
            cleanup(
                dir = directoryFor(kind),
                activePaths = activeMap.values,
                prefix = kind.filePrefix,
            )
        }
    }

    private fun moveAtomically(source: File, destination: File) {
        try {
            Files.move(source.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(source.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun cleanup(dir: File, activePaths: Collection<String>, prefix: String) {
        if (!dir.isDirectory) return
        val keepCanonical = activePaths.mapNotNull { path ->
            runCatching { File(path).canonicalPath }.getOrNull()
        }.toSet()
        dir.listFiles()?.forEach { file ->
            if (!file.isFile) return@forEach
            val isManaged = file.name.startsWith(prefix) || file.name.startsWith("source_")
            if (!isManaged) return@forEach
            val canonical = runCatching { file.canonicalPath }.getOrNull() ?: file.absolutePath
            if (canonical !in keepCanonical) {
                file.delete()
            }
        }
    }
}
