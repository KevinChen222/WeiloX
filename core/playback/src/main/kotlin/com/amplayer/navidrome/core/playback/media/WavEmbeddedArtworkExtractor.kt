package com.amplayer.navidrome.core.playback.media

import android.content.Context
import android.net.Uri
import com.amplayer.navidrome.core.mediacontainer.WavEmbeddedArtworkReader
import java.io.FileInputStream
import java.nio.channels.SeekableByteChannel

/**
 * Zero-Compose Android URI adapter over [WavEmbeddedArtworkReader] for MediaSession lockscreen /
 * notification artwork fallback when `MediaMetadataRetriever` cannot read WAV ID3v2 picture frames.
 */
internal object WavEmbeddedArtworkExtractor {

    fun extract(context: Context?, uriStr: String): ByteArray? = runCatching {
        if (uriStr.startsWith("content:", ignoreCase = true)) {
            val ctx = context ?: return@runCatching null
            ctx.contentResolver.openFileDescriptor(Uri.parse(uriStr), "r")?.use { pfd ->
                FileInputStream(pfd.fileDescriptor).use { fis ->
                    val channel = fis.channel
                    if (channel.size() > 12L) WavEmbeddedArtworkReader.extract(channel) else null
                }
            }
        } else {
            WavEmbeddedArtworkReader.extractFromFileUriOrPath(uriStr)
        }
    }.getOrNull()

    fun extractFromChannel(channel: SeekableByteChannel): ByteArray? =
        WavEmbeddedArtworkReader.extract(channel)
}
