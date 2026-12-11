package com.amplayer.navidrome.core.designsystem.cover

import android.content.Context
import android.net.Uri
import com.amplayer.navidrome.core.mediacontainer.WavEmbeddedArtworkReader
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.subsonic.CoverArtUrlProvider
import com.amplayer.navidrome.core.subsonic.CoverArtworkCache
import com.amplayer.navidrome.core.subsonic.CoverArtworkKey
import com.amplayer.navidrome.core.subsonic.PluginOkHttpClient
import com.amplayer.navidrome.core.subsonic.SharedOkHttpClient
import java.io.FileInputStream
import java.nio.channels.SeekableByteChannel
import javax.inject.Inject
import javax.inject.Singleton
import okhttp3.OkHttpClient

/**
 * Android URI adapter over [WavEmbeddedArtworkReader] used as a fallback when
 * `MediaMetadataRetriever` cannot decode embedded ID3v2 artwork (WAV / RF64, Sony DSF, Philips DFF).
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

    fun extractFromBytes(bytes: ByteArray): ByteArray? = WavEmbeddedArtworkReader.extract(bytes)

    fun extractFromChannel(channel: SeekableByteChannel): ByteArray? =
        WavEmbeddedArtworkReader.extract(channel)
}

/**
 * Extracts embedded cover art bytes from local WAV / DSF / DFF audio files via O(1) seek when
 * Android's `MediaMetadataRetriever` cannot parse the container.
 */
fun extractLocalAudioEmbeddedArtwork(context: Context?, uriStr: String): ByteArray? =
    WavEmbeddedArtworkExtractor.extract(context, uriStr)

/**
 * Loads cached or remote original-resolution encoded cover bytes via [CoverArtworkCache] without
 * exposing OkHttp to `:app` UI layers.
 */
@Singleton
class RemoteOriginalArtworkLoader @Inject constructor(
    @param:SharedOkHttpClient private val okHttpClient: OkHttpClient,
    @param:PluginOkHttpClient private val pluginOkHttpClient: OkHttpClient,
    private val coverArtUrlProvider: CoverArtUrlProvider,
    private val coverArtworkCache: CoverArtworkCache,
) {
    suspend fun loadOriginalBytes(
        context: Context,
        serverId: ServerId,
        coverArtId: String,
    ): ByteArray? = coverArtworkCache.load(
        key = CoverArtworkKey.original(serverId, coverArtId),
        client = okHttpClient,
        urlProvider = coverArtUrlProvider,
        pluginClient = pluginOkHttpClient,
    )?.bytes
}
