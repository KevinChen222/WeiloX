package com.amplayer.navidrome.core.playback.media

import android.content.Context
import android.net.Uri
import com.amplayer.navidrome.core.database.DownloadStatus
import com.amplayer.navidrome.core.database.OfflineDownloadStore
import com.amplayer.navidrome.core.database.OtherCacheRepository
import com.amplayer.navidrome.core.database.dao.RemoteTrackProbeDao
import com.amplayer.navidrome.core.model.AudioFormat
import com.amplayer.navidrome.core.model.LocalCuePlaybackPath
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.media.probe.AudioTrackInfo
import com.amplayer.navidrome.core.playback.media.probe.AudioTrackProbe
import com.amplayer.navidrome.core.subsonic.CoverArtUrlProvider
import com.amplayer.navidrome.core.subsonic.SharedOkHttpClient
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Response

/** Best-effort metadata for the original source rather than the active playback rendition. */
@Singleton
class SourceAudioTrackProbe @Inject internal constructor(
    @param:ApplicationContext private val context: Context,
    private val downloadStore: OfflineDownloadStore,
    private val urlProvider: CoverArtUrlProvider,
    @SharedOkHttpClient sharedClient: OkHttpClient,
    remoteTrackProbeDao: RemoteTrackProbeDao,
    otherCacheRepository: OtherCacheRepository,
) {

    private class ProbeTransportTracker {
        @Volatile
        var lastHttpCode: Int = 0

        @Volatile
        var sawTransportError: Boolean = false
    }

    private val activeTrackers = ConcurrentHashMap<String, ProbeTransportTracker>()

    private val observedClient: OkHttpClient = sharedClient.newBuilder()
        .eventListener(
            object : EventListener() {
                override fun responseHeadersEnd(call: Call, response: Response) {
                    activeTrackers[call.request().url.toString()]?.lastHttpCode = response.code
                }

                override fun callFailed(call: Call, ioe: IOException) {
                    val tracker = activeTrackers[call.request().url.toString()] ?: return
                    // HttpIsoAudioTrackProbe cancels and throws its own sentinel IOException when rejecting non-206.
                    val isRangeRejection = ioe.message == "Unusable ISO BMFF metadata range"
                    if (!call.isCanceled() && !isRangeRejection) {
                        tracker.sawTransportError = true
                    }
                }
            },
        )
        .build()

    private val remoteProbe = HttpIsoAudioTrackProbe(observedClient)
    private val remoteTracks = RemoteTrackProbeCache(
        probeDao = remoteTrackProbeDao,
        otherCacheRepository = otherCacheRepository,
    )

    suspend fun tracks(song: Song, offlineMode: Boolean): List<AudioTrackInfo> = withContext(Dispatchers.IO) {
        try {
            if (song.serverId.isLocalFolderId) {
                val uri = LocalCuePlaybackPath.sourceUri(song.path)?.let { path ->
                    if (path.startsWith('/')) Uri.fromFile(File(path)) else Uri.parse(path).normalizeScheme()
                }
                return@withContext if (uri != null && (uri.scheme == "file" || uri.scheme == "content")) {
                    probeLocal(uri)
                } else {
                    emptyList()
                }
            }
            completedOriginalFile(song)?.let { file ->
                val tracks = probeLocal(Uri.fromFile(file))
                if (tracks.isNotEmpty()) return@withContext tracks
            }
            if (!song.serverId.isSubsonicServerId || offlineMode || !song.isMp4Source()) return@withContext emptyList()
            ensureActive()
            remoteTracks.getOutcome(ProbeSourceVersion(song)) {
                val url = urlProvider.buildDownloadUrl(song.serverId, song.id)?.toHttpUrlOrNull()
                    ?: return@getOutcome RemoteProbeOutcome.TransientFailure
                val urlKey = url.toString()
                val tracker = ProbeTransportTracker()
                activeTrackers[urlKey] = tracker
                val tracks = try {
                    remoteProbe.tracks(url)
                } finally {
                    activeTrackers.remove(urlKey, tracker)
                }
                when {
                    tracks.isNotEmpty() -> RemoteProbeOutcome.Supported(tracks)
                    classifyAsConfirmedUnsupported(tracker) -> RemoteProbeOutcome.Unsupported
                    else -> RemoteProbeOutcome.TransientFailure
                }
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            ensureActive()
            emptyList()
        }
    }

    private fun classifyAsConfirmedUnsupported(tracker: ProbeTransportTracker): Boolean {
        if (tracker.sawTransportError) return false
        val code = tracker.lastHttpCode
        if (code == 0) return false
        return code == 206 || code in DEFINITIVE_UNSUPPORTED_HTTP_CODES
    }

    private suspend fun probeLocal(uri: Uri): List<AudioTrackInfo> = runInterruptible(Dispatchers.IO) {
        AudioTrackProbe.probe(context, uri)
    }

    private suspend fun completedOriginalFile(song: Song): File? {
        val record = downloadStore.getDownload(song.serverId, song.id) ?: return null
        if (record.status != DownloadStatus.COMPLETED || record.maxBitRateKbps != 0 ||
            !record.format.equals(AudioFormat.RAW.apiFormatParam, ignoreCase = true) || record.localFilePath.isBlank()
        ) return null
        val file = File(record.localFilePath)
        if (file.name.endsWith(".part", ignoreCase = true) || !file.isFile) return null
        val length = file.length()
        return file.takeIf { length > 0 && (record.totalBytes <= 0 || record.totalBytes == length) }
    }

    private fun Song.isMp4Source(): Boolean {
        val extension = suffix?.trim()?.removePrefix(".")
        if (extension.equals("mp4", ignoreCase = true) || extension.equals("m4a", ignoreCase = true)) return true
        return when (contentType?.substringBefore(';')?.trim()?.lowercase()) {
            "audio/mp4", "video/mp4", "application/mp4", "audio/m4a", "audio/x-m4a" -> true
            else -> false
        }
    }

    private companion object {
        val DEFINITIVE_UNSUPPORTED_HTTP_CODES = setOf(200, 400, 404, 405, 415, 416, 501)
    }
}
