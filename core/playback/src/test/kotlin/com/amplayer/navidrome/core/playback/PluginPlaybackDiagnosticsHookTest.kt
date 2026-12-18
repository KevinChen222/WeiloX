package com.amplayer.navidrome.core.playback

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.drm.ExoMediaDrm
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.cache.PlaybackStreamRequest
import com.amplayer.navidrome.core.playback.cache.StreamResolvingDataSourceFactory
import com.amplayer.navidrome.core.playback.cache.SubsonicResolvingDataSourceFactory
import com.amplayer.navidrome.core.playback.stream.PluginMediaDrmCallback
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.PluginDiagnosticLogEntry
import com.amplayer.navidrome.core.source.PluginDiagnosticLogger
import com.amplayer.navidrome.core.source.PluginDrmConfig
import com.amplayer.navidrome.core.source.PluginDrmLicenseRequest
import com.amplayer.navidrome.core.source.PluginDrmLicenseResolver
import com.amplayer.navidrome.core.source.PluginDrmScheme
import com.amplayer.navidrome.core.source.PluginLogCategory
import com.amplayer.navidrome.core.source.PluginLogLevel
import com.amplayer.navidrome.core.source.ResolvedStreamMedia
import com.amplayer.navidrome.core.source.StreamUrlResolver
import java.util.concurrent.CopyOnWriteArrayList
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@UnstableApi
class PluginPlaybackDiagnosticsHookTest {

    private class RecordingDiagnosticLogger : PluginDiagnosticLogger {
        val entries = CopyOnWriteArrayList<PluginDiagnosticLogEntry>()

        override fun log(
            level: PluginLogLevel,
            category: PluginLogCategory,
            pluginId: String?,
            event: String,
            message: String,
            detail: String?,
        ) {
            entries.add(
                PluginDiagnosticLogEntry(
                    timestampEpochMs = 0L,
                    level = level,
                    category = category,
                    pluginId = pluginId,
                    event = event,
                    message = message,
                    detail = detail,
                ),
            )
        }

        override fun snapshot(pluginId: String?, limit: Int): List<PluginDiagnosticLogEntry> =
            if (pluginId == null) entries.toList() else entries.filter { it.pluginId == pluginId }

        override fun entryCount(pluginId: String?): Int = snapshot(pluginId).size

        override fun clear(pluginId: String?) {
            if (pluginId == null) entries.clear() else entries.removeIf { it.pluginId == pluginId }
        }
    }

    @Test
    fun `stream resolving factory logs 403 re-resolve retry to diagnostic logger without leaking secrets`() {
        val logger = RecordingDiagnosticLogger()
        val serverId = ServerId.forPlugin("mf_apple")
        var resolveCount = 0
        val resolver = object : StreamUrlResolver {
            override suspend fun resolveStream(
                song: Song,
                qualityTier: AudioQualityTier,
                forceRefresh: Boolean,
            ): ResolvedStreamMedia {
                resolveCount++
                return ResolvedStreamMedia(
                    uri = "https://audio.example.com/track.m4a?token=secretToken$resolveCount",
                    headers = mapOf("Authorization" to "Bearer superSecretStreamToken"),
                    actualQuality = qualityTier,
                )
            }
        }
        val factory = StreamResolvingDataSourceFactory(
            subsonicFactory = SubsonicResolvingDataSourceFactory(
                okHttpClient = OkHttpClient(),
                coverArtUrlProvider = object : com.amplayer.navidrome.core.subsonic.CoverArtUrlProvider {
                    override suspend fun buildCoverArtUrl(serverId: ServerId, coverArtId: String, sizePx: Int?): String? = null
                    override suspend fun buildStreamUrl(
                        serverId: ServerId,
                        songId: String,
                        transcodeProfile: com.amplayer.navidrome.core.model.TranscodeProfile,
                        timeOffsetSec: Int?,
                        estimateContentLength: Boolean,
                    ): String? = null
                    override suspend fun buildDownloadUrl(serverId: ServerId, songId: String): String? = null
                },
                serverRepository = null,
            ),
            pluginOkHttpClient = OkHttpClient(),
            streamUrlResolver = resolver,
            diagnosticLogger = logger,
        )

        var openAttempt = 0
        val outcome = factory.executePluginOpenWithReResolve(
            request = PlaybackStreamRequest(
                serverId = serverId,
                songId = "song-99",
                qualityTier = AudioQualityTier.LOSSLESS,
            ),
        ) { resolved, _ ->
            openAttempt++
            if (openAttempt == 1) {
                throw httpStatusException(403)
            }
            resolved.uri
        }

        assertEquals(2, openAttempt)
        assertTrue(outcome.contains("secretToken2"))
        val retryEntry = logger.entries.firstOrNull { it.event == "stream_reresolve_retry" }
        assertTrue("Expected stream_reresolve_retry entry", retryEntry != null)
        assertEquals("mf_apple", retryEntry!!.pluginId)
        assertEquals(PluginLogCategory.PLAYBACK, retryEntry.category)
        assertFalse(retryEntry.message.contains("secretToken"))
        assertFalse(retryEntry.message.contains("superSecretStreamToken"))
    }

    @Test
    fun `media drm callback forwards redacted drm diagnostics to plugin diagnostic logger`() {
        val logger = RecordingDiagnosticLogger()
        val serverId = ServerId.forPlugin("mf_apple")
        val callback = PluginMediaDrmCallback(
            serverId = serverId,
            drmConfig = PluginDrmConfig(
                scheme = PluginDrmScheme.WIDEVINE,
                licenseUrl = "https://license.example.com/widevine?token=topSecretDrmToken",
                licenseHeaders = mapOf("Media-User-Token" to "secretDrmMut"),
                usePluginLicenseHook = true,
            ),
            pluginOkHttpClient = OkHttpClient(),
            drmLicenseResolver = object : PluginDrmLicenseResolver {
                override suspend fun acquireDrmLicense(
                    serverId: ServerId,
                    request: PluginDrmLicenseRequest,
                ): Result<ByteArray> = Result.success(byteArrayOf(1, 2, 3, 4))
            },
            uriParser = { Uri.EMPTY },
            diagnosticsLogger = {},
            diagnosticLogger = logger,
        )

        val response = callback.executeKeyRequest(
            C.WIDEVINE_UUID,
            ExoMediaDrm.KeyRequest(
                byteArrayOf(9, 8, 7),
                "https://license.example.com/widevine?token=topSecretDrmToken",
            ),
        )

        assertEquals(4, response.data.size)
        val drmEntries = logger.entries.filter { it.category == PluginLogCategory.DRM }
        assertEquals(1, drmEntries.size)
        val entry = drmEntries.single()
        assertEquals("mf_apple", entry.pluginId)
        assertEquals(PluginLogLevel.INFO, entry.level)
        assertEquals("drm_license", entry.event)
        assertTrue(entry.message.contains("result=ok"))
        assertFalse(entry.message.contains("topSecretDrmToken"))
        assertFalse(entry.message.contains("secretDrmMut"))
    }

    private fun httpStatusException(code: Int): HttpDataSource.InvalidResponseCodeException {
        val ctor = HttpDataSource.InvalidResponseCodeException::class.java.getConstructor(
            Int::class.javaPrimitiveType,
            String::class.java,
            java.io.IOException::class.java,
            Map::class.java,
            DataSpec::class.java,
            ByteArray::class.java,
        )
        return ctor.newInstance(
            code,
            "HTTP $code",
            null,
            emptyMap<String, List<String>>(),
            null,
            ByteArray(0),
        )
    }
}
