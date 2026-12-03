package com.amplayer.navidrome.core.playback.media

import android.content.Context
import android.net.Uri
import com.amplayer.navidrome.core.mediacontainer.WavEmbeddedArtworkReader
import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile
import java.net.URI
import java.nio.channels.SeekableByteChannel

/**
 * Zero-Compose Android URI adapter over [WavEmbeddedArtworkReader] for MediaSession lockscreen /
 * notification artwork fallback when `MediaMetadataRetriever` cannot read WAV ID3v2 picture frames.
 */
internal object WavEmbeddedArtworkExtractor {

    fun extract(context: Context?, uriStr: String): ByteArray? = runCatching {
        when {
            uriStr.startsWith("file:", ignoreCase = true) -> {
                val file = runCatching { File(URI(uriStr)) }.getOrNull()
                    ?: File(uriStr.removePrefix("file://").removePrefix("file:"))
                if (!file.exists() || !file.isFile) return@runCatching null
                RandomAccessFile(file, "r").use { raf -> WavEmbeddedArtworkReader.extract(raf.channel) }
            }

            uriStr.startsWith("/") -> {
                val file = File(uriStr)
                if (!file.exists() || !file.isFile) return@runCatching null
                RandomAccessFile(file, "r").use { raf -> WavEmbeddedArtworkReader.extract(raf.channel) }
            }

            uriStr.startsWith("content:", ignoreCase = true) -> {
                val ctx = context ?: return@runCatching null
                ctx.contentResolver.openFileDescriptor(Uri.parse(uriStr), "r")?.use { pfd ->
                    FileInputStream(pfd.fileDescriptor).use { fis ->
                        val channel = fis.channel
                        if (channel.size() > 12L) WavEmbeddedArtworkReader.extract(channel) else null
                    }
                }
            }

            else -> null
        }
    }.getOrNull()

    fun extractFromChannel(channel: SeekableByteChannel): ByteArray? =
        WavEmbeddedArtworkReader.extract(channel)
}
