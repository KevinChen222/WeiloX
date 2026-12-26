package com.amplayer.navidrome.local

import android.content.Context
import android.net.Uri
import com.amplayer.navidrome.core.mediacontainer.SacdIsoDiscInfo
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.URI
import kotlinx.coroutines.CancellationException

internal enum class LocalLibrarySidecarKind {
    CUE, M3U, M3U8, SACD_ISO;

    companion object {
        fun fromExtension(extension: String): LocalLibrarySidecarKind? = when (extension) {
            "cue" -> CUE
            "m3u" -> M3U
            "m3u8" -> M3U8
            "iso" -> SACD_ISO
            else -> null
        }
    }
}

internal data class LocalLibrarySidecar(
    val uri: String,
    val displayName: String,
    val relativeDir: String,
    val sourceFolderUri: String,
    val kind: LocalLibrarySidecarKind,
    val fileStamp: LocalFileStamp,
    val rootId: String = LocalAudioTagParser.stableId("dir", sourceFolderUri),
    val folderCoverUri: String? = null,
    val sidecarCoverUri: String? = null,
    val parentFolderName: String? = null,
) {
    val relativeKey: String
        get() = listOf(rootId, relativeDir, displayName)
            .filter { it.isNotEmpty() }.joinToString("/")

    fun cacheInput(config: LocalScannerConfig) = LocalScanCache.Input(uri, fileStamp.takeIfKnown()?.let {
        val encoding = when (kind) {
            LocalLibrarySidecarKind.CUE -> config.tagEncoding
            LocalLibrarySidecarKind.M3U -> config.tagEncoding.takeUnless { config.m3uAlwaysUtf8 }
            LocalLibrarySidecarKind.M3U8, LocalLibrarySidecarKind.SACD_ISO -> null
        }
        DecodeStamp(it, kind, encoding)
    })

    data class DecodeStamp(val file: LocalFileStamp, val kind: LocalLibrarySidecarKind, val legacyEncoding: String?)
}

internal sealed interface ParsedLibrarySidecar {
    data class Cue(val sheet: LocalCueSheet) : ParsedLibrarySidecar
    data class Playlist(val entries: List<LocalM3uEntry>) : ParsedLibrarySidecar
    data class SacdIso(val disc: SacdIsoDiscInfo) : ParsedLibrarySidecar
    data class EncryptedSacdIso(val reason: String?) : ParsedLibrarySidecar
    data object NonSacdIso : ParsedLibrarySidecar
    data object TooLarge : ParsedLibrarySidecar
}

internal class LocalSidecarReader(
    private val openContentStream: (String) -> InputStream?,
    private val readSacdIso: (String) -> ParsedLibrarySidecar?,
) {
    constructor(openContentStream: (String) -> InputStream?) : this(
        openContentStream = openContentStream,
        readSacdIso = LocalSacdIsoExpander::readDirectFileSidecar,
    )

    constructor(context: Context) : this(
        openContentStream = { uri -> context.contentResolver.openInputStream(Uri.parse(uri)) },
        readSacdIso = { uri -> LocalSacdIsoExpander.readSidecar(context, uri) },
    )

    fun readLibrarySidecar(file: LocalLibrarySidecar, config: LocalScannerConfig): ParsedLibrarySidecar? {
        if (file.kind == LocalLibrarySidecarKind.SACD_ISO) {
            return readSacdIso(file.uri)
        }
        if (file.fileStamp.sizeBytes > MAX_LIBRARY_SIDECAR_BYTES) return ParsedLibrarySidecar.TooLarge
        val bytes = readBytes(file.uri, MAX_LIBRARY_SIDECAR_BYTES + 1) ?: return null
        if (bytes.size > MAX_LIBRARY_SIDECAR_BYTES) return ParsedLibrarySidecar.TooLarge
        return when (file.kind) {
            LocalLibrarySidecarKind.CUE -> ParsedLibrarySidecar.Cue(
                LocalCueParser.parse(LocalTextDecoder.decodeCue(bytes, config.tagEncoding)),
            )
            LocalLibrarySidecarKind.M3U, LocalLibrarySidecarKind.M3U8 -> ParsedLibrarySidecar.Playlist(
                LocalM3uParser.parse(
                    LocalTextDecoder.decodePlaylist(bytes, file.displayName, config.tagEncoding, config.m3uAlwaysUtf8),
                ),
            )
            LocalLibrarySidecarKind.SACD_ISO -> readSacdIso(file.uri)
        }
    }

    fun readLyrics(uri: String): String? = readBytes(uri, MAX_LYRICS_FILE_BYTES)
        ?.takeIf { it.isNotEmpty() }?.toString(Charsets.UTF_8)?.removePrefix("\uFEFF")

    private fun readBytes(uri: String, limit: Int): ByteArray? = try {
        val stream = if (uri.startsWith("content://")) {
            openContentStream(uri)
        } else {
            resolveDirectFile(uri)?.inputStream()
        }
        stream?.use { it.readBoundedBytes(limit) }
    } catch (ce: CancellationException) {
        throw ce
    } catch (_: Exception) {
        null
    }

    private fun InputStream.readBoundedBytes(limit: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(4096)
        while (out.size() < limit) {
            val read = read(buffer, 0, minOf(buffer.size, limit - out.size()))
            if (read <= 0) break
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    private companion object {
        const val MAX_LYRICS_FILE_BYTES = 512 * 1024
        const val MAX_LIBRARY_SIDECAR_BYTES = 1024 * 1024
    }
}

internal fun resolveDirectFile(rawUri: String): File? = runCatching {
    when {
        rawUri.startsWith("file:") -> File(URI(rawUri))
        rawUri.startsWith("/") -> File(rawUri)
        else -> null
    }
}.getOrNull()
