package com.amplayer.navidrome.core.playback.download

import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheSpan
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.cache.DefaultContentMetadata
import com.amplayer.navidrome.core.database.DownloadStatus
import com.amplayer.navidrome.core.database.OfflineDownloadRecord
import com.amplayer.navidrome.core.database.OfflineDownloadStore
import com.amplayer.navidrome.core.model.EndpointRouteMode
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.playback.OfflineDownloadQuality
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.playback.PlaybackSettingsRepository
import com.amplayer.navidrome.core.playback.cache.PlaybackStreamRequest
import com.amplayer.navidrome.core.playback.cache.SubsonicResolvingDataSourceFactory
import com.amplayer.navidrome.core.playback.network.NetworkStreamPolicy
import com.amplayer.navidrome.core.subsonic.CoverArtUrlProvider
import com.amplayer.navidrome.core.subsonic.ResolvedMediaUrl
import com.amplayer.navidrome.core.subsonic.tls.SharedOkHttpClientFactory
import com.amplayer.navidrome.core.subsonic.tls.TofuCertificateRegistry
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.net.ConnectException
import java.util.NavigableSet
import java.util.TreeSet
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLHandshakeException

@UnstableApi
class MultiEndpointPlaybackAndDownloadRoutingTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun streamResolver_recordsPlaybackEndpointAndFailsOverExceptOnLockOrSsl() {
        val serverId = ServerId("srv-stream")
        val request = PlaybackStreamRequest(serverId, "song-1", TranscodeProfile.WiFiDefault)
        val recordedPlaybackEndpoints = CopyOnWriteArrayList<String>()
        val recordedSuccessEndpoints = CopyOnWriteArrayList<String>()
        val recordedFailureEndpoints = CopyOnWriteArrayList<String>()

        val urlProvider = object : CoverArtUrlProvider {
            override suspend fun buildCoverArtUrl(serverId: ServerId, coverArtId: String, sizePx: Int?): String? = null
            override suspend fun buildStreamUrl(
                serverId: ServerId,
                songId: String,
                transcodeProfile: TranscodeProfile,
                timeOffsetSec: Int?,
                estimateContentLength: Boolean,
            ): String? = null
            override fun reportPlaybackEndpoint(serverId: ServerId, endpointId: String) {
                recordedPlaybackEndpoints.add(endpointId)
            }
            override fun reportEndpointSuccess(serverId: ServerId, endpointId: String, latencyMs: Long?) {
                recordedSuccessEndpoints.add(endpointId)
            }
            override fun reportEndpointFailure(serverId: ServerId, endpointId: String, throwable: Throwable) {
                recordedFailureEndpoints.add(endpointId)
            }
        }
        val factory = SubsonicResolvingDataSourceFactory(
            upstreamFactory = DataSource.Factory { error("unused") },
            coverArtUrlProvider = urlProvider,
        )

        // 1. AUTO mode: reachability failure on ep-lan fails over to ep-wan and records playbackEndpointId = ep-wan
        val autoCandidates = listOf(
            ResolvedMediaUrl("ep-lan", "https://lan.local", "https://lan.local/rest/stream?id=song-1", EndpointRouteMode.AUTO),
            ResolvedMediaUrl("ep-wan", "https://wan.example.com", "https://wan.example.com/rest/stream?id=song-1", EndpointRouteMode.AUTO),
        )
        val attemptedAuto = mutableListOf<String>()
        val openedLength = factory.executeOpenWithFailover(request, autoCandidates) { candidate ->
            attemptedAuto.add(candidate.endpointId)
            if (candidate.endpointId == "ep-lan") throw ConnectException("LAN unreachable")
            1024L
        }
        assertEquals(1024L, openedLength)
        assertEquals(listOf("ep-lan", "ep-wan"), attemptedAuto)
        assertEquals(listOf("ep-wan"), recordedPlaybackEndpoints)
        assertEquals(listOf("ep-wan"), recordedSuccessEndpoints)
        assertEquals(listOf("ep-lan"), recordedFailureEndpoints)

        // 2. LOCK_PINNED: MUST NOT switch to ep-wan even if passed multiple entries
        val lockedCandidates = listOf(
            ResolvedMediaUrl("ep-lan", "https://lan.local", "https://lan.local/rest/stream?id=song-1", EndpointRouteMode.LOCK_PINNED),
            ResolvedMediaUrl("ep-wan", "https://wan.example.com", "https://wan.example.com/rest/stream?id=song-1", EndpointRouteMode.LOCK_PINNED),
        )
        val attemptedLocked = mutableListOf<String>()
        val lockErr = runCatching {
            factory.executeOpenWithFailover(request, lockedCandidates) { candidate ->
                attemptedLocked.add(candidate.endpointId)
                throw ConnectException("Locked route unreachable")
            }
        }.exceptionOrNull()
        assertTrue(lockErr is ConnectException)
        assertEquals(listOf("ep-lan"), attemptedLocked)

        // 3. SSLException MUST stop failover immediately even in AUTO mode
        val attemptedSsl = mutableListOf<String>()
        val sslErr = runCatching {
            factory.executeOpenWithFailover(request, autoCandidates) { candidate ->
                attemptedSsl.add(candidate.endpointId)
                throw IOException("Wrapped TLS error", SSLHandshakeException("untrusted"))
            }
        }.exceptionOrNull()
        assertTrue(sslErr is IOException)
        assertEquals(listOf("ep-lan"), attemptedSsl)

        // 4. HTTP 401/403/429/503+Retry-After MUST NOT failover; 502/503/504 without Retry-After may failover
        assertFalse(SubsonicResolvingDataSourceFactory.isRetryableHttpStatus(401))
        assertFalse(SubsonicResolvingDataSourceFactory.isRetryableHttpStatus(403))
        assertFalse(SubsonicResolvingDataSourceFactory.isRetryableHttpStatus(429))
        assertFalse(
            SubsonicResolvingDataSourceFactory.isRetryableHttpStatus(
                503,
                mapOf("Retry-After" to listOf("10")),
            ),
        )
        assertTrue(SubsonicResolvingDataSourceFactory.isRetryableHttpStatus(502))
        assertTrue(SubsonicResolvingDataSourceFactory.isRetryableHttpStatus(503))
        assertTrue(SubsonicResolvingDataSourceFactory.isRetryableHttpStatus(504))
    }

    @Test
    fun offlineDownload_crossEndpointResumeValidatesContentRangeAndRespectsLockMode() = runBlocking {
        MockWebServer().use { ep1 ->
            MockWebServer().use { ep2 ->
                ep1.start()
                ep2.start()

                val serverId = ServerId("srv-dl-multi")
                val storageDirs = OfflineStorageDirs(
                    offlineDownloadsDir = tempFolder.newFolder("offline_multi"),
                    streamCacheDir = tempFolder.newFolder("cache_multi"),
                )
                val store = InMemoryStore()
                val succeededEndpoints = CopyOnWriteArrayList<String>()
                val failedEndpoints = CopyOnWriteArrayList<String>()
                var currentRouteMode = EndpointRouteMode.AUTO

                val fullPayloadText = "0123456789_CROSS_ENDPOINT_FLAC_PAYLOAD"
                val fullPayload = fullPayloadText.toByteArray()
                val suffix = fullPayload.copyOfRange(10, fullPayload.size)
                val etag = "\"flac-v1-strong\""
                val targetFile = storageDirs.targetFileFor(serverId, "song-cross-resume", "flac")

                // Seed interrupted 10-byte prefix from ep-1 with a strong ETag validator
                ep1.seedInterruptedDownload(storageDirs, targetFile, fullPayloadText, prefixBytes = 10L, etag = etag)

                // On resume: ep-1 returns 502 -> fails over to ep-2, which receives Range + If-Range and returns valid 206
                ep1.enqueue(MockResponse().setResponseCode(502))
                ep2.enqueue(
                    MockResponse()
                        .setResponseCode(206)
                        .setHeader("ETag", etag)
                        .setHeader("Content-Range", "bytes 10-${fullPayload.size - 1}/${fullPayload.size}")
                        .setHeader("Content-Length", suffix.size.toString())
                        .setBody(Buffer().write(suffix)),
                )

                val sharedClient = SharedOkHttpClientFactory.create(TofuCertificateRegistry(), "2.7.13-test")
                val manager = OfflineDownloadManager(
                    downloadStore = store,
                    coverArtUrlProvider = object : CoverArtUrlProvider {
                        override suspend fun buildCoverArtUrl(serverId: ServerId, coverArtId: String, sizePx: Int?): String? = null
                        override suspend fun buildStreamUrl(
                            serverId: ServerId,
                            songId: String,
                            transcodeProfile: TranscodeProfile,
                            timeOffsetSec: Int?,
                            estimateContentLength: Boolean,
                        ): String? = null
                        override suspend fun buildDownloadCandidates(
                            serverId: ServerId,
                            songId: String,
                        ): List<ResolvedMediaUrl> = listOf(
                            ResolvedMediaUrl("ep-1", ep1.url("/").toString(), ep1.url("/rest/download?id=$songId").toString(), currentRouteMode),
                            ResolvedMediaUrl("ep-2", ep2.url("/").toString(), ep2.url("/rest/download?id=$songId").toString(), currentRouteMode),
                        )
                        override fun reportEndpointSuccess(serverId: ServerId, endpointId: String, latencyMs: Long?) {
                            succeededEndpoints.add(endpointId)
                        }
                        override fun reportEndpointFailure(serverId: ServerId, endpointId: String, throwable: Throwable) {
                            failedEndpoints.add(endpointId)
                        }
                    },
                    streamingOkHttpClient = SharedOkHttpClientFactory.createStreamingClient(sharedClient),
                    streamCacheController = StreamCacheController(EmptyCache(), DynamicLruCacheEvictor(1024 * 1024), storageDirs),
                    storageDirs = storageDirs,
                    settingsRepository = StaticSettingsRepo(PlaybackSettings(wifiOnlyDownloads = false)),
                    networkStreamPolicy = StaticNetworkPolicy(isMetered = false),
                )

                val song1 = Song(
                    id = "song-cross-resume",
                    serverId = serverId,
                    title = "Cross Resume",
                    displayArtist = "Artist",
                    suffix = "flac",
                    sizeBytes = fullPayload.size.toLong(),
                )
                manager.enqueueSong(song1, quality = OfflineDownloadQuality.ORIGINAL_LOSSLESS)

                repeat(80) {
                    if (store.getDownload(serverId, "song-cross-resume")?.status == DownloadStatus.COMPLETED) return@repeat
                    delay(50L)
                }

                val completed = store.getDownload(serverId, "song-cross-resume")
                assertEquals(DownloadStatus.COMPLETED, completed?.status)
                assertArrayEquals(fullPayload, File(completed!!.localFilePath).readBytes())
                assertEquals(listOf("ep-1"), failedEndpoints)
                assertEquals(listOf("ep-2"), succeededEndpoints)

                // Verify ep-2 received proper Range + If-Range headers
                val req2 = requireNotNull(ep2.takeRequest(2, TimeUnit.SECONDS))
                assertEquals("bytes=10-", req2.getHeader("Range"))
                assertEquals(etag, req2.getHeader("If-Range"))

                // Now switch to LOCK_PINNED: ep-1 502 MUST fail without ever hitting ep-2
                currentRouteMode = EndpointRouteMode.LOCK_PINNED
                ep1.enqueue(MockResponse().setResponseCode(502))
                ep2.enqueue(MockResponse().setBody("should-not-download"))

                val song2 = Song(
                    id = "song-locked-fail",
                    serverId = serverId,
                    title = "Locked Fail",
                    displayArtist = "Artist",
                    suffix = "flac",
                    sizeBytes = 64L,
                )
                manager.enqueueSong(song2, quality = OfflineDownloadQuality.ORIGINAL_LOSSLESS)

                repeat(80) {
                    if (store.getDownload(serverId, "song-locked-fail")?.status == DownloadStatus.FAILED) return@repeat
                    delay(50L)
                }

                assertEquals(DownloadStatus.FAILED, store.getDownload(serverId, "song-locked-fail")?.status)
                assertEquals("LOCK_PINNED download must never switch to ep-2", 1, ep2.requestCount)
            }
        }
    }

    private class InMemoryStore : OfflineDownloadStore {
        private val state = MutableStateFlow<Map<Pair<ServerId, String>, OfflineDownloadRecord>>(emptyMap())

        override fun observeAll(serverId: ServerId): Flow<ImmutableList<OfflineDownloadRecord>> =
            state.map { map -> map.values.filter { it.serverId == serverId }.toImmutableList() }

        override fun observeCompletedSongIds(serverId: ServerId): Flow<Set<String>> =
            state.map { map ->
                map.values.filter { it.serverId == serverId && it.status == DownloadStatus.COMPLETED }
                    .map { it.songId }.toSet()
            }

        override suspend fun getDownload(serverId: ServerId, songId: String): OfflineDownloadRecord? =
            state.value[serverId to songId]

        override suspend fun upsert(record: OfflineDownloadRecord) {
            state.update { it + ((record.serverId to record.songId) to record) }
        }

        override suspend fun updateProgress(
            serverId: ServerId,
            songId: String,
            bytesDownloaded: Long,
            totalBytes: Long,
            status: DownloadStatus,
        ) {
            state.update { map ->
                val cur = map[serverId to songId] ?: return@update map
                map + ((serverId to songId) to cur.copy(bytesDownloaded = bytesDownloaded, totalBytes = totalBytes, status = status))
            }
        }

        override suspend fun markCompleted(
            serverId: ServerId,
            songId: String,
            localFilePath: String,
            totalBytes: Long,
            completedAtEpochMs: Long,
        ) {
            state.update { map ->
                val cur = map[serverId to songId] ?: return@update map
                map + ((serverId to songId) to cur.copy(
                    localFilePath = localFilePath,
                    bytesDownloaded = totalBytes,
                    totalBytes = totalBytes,
                    status = DownloadStatus.COMPLETED,
                    completedAtEpochMs = completedAtEpochMs,
                    errorMessage = null,
                ))
            }
        }

        override suspend fun markStatus(serverId: ServerId, songId: String, status: DownloadStatus, errorMessage: String?) {
            state.update { map ->
                val cur = map[serverId to songId] ?: return@update map
                map + ((serverId to songId) to cur.copy(status = status, errorMessage = errorMessage))
            }
        }

        override suspend fun delete(serverId: ServerId, songId: String) {
            state.update { it - (serverId to songId) }
        }

        override suspend fun deleteAll(serverId: ServerId) {
            state.update { map -> map.filterKeys { it.first != serverId } }
        }
    }

    private class StaticSettingsRepo(initial: PlaybackSettings) : PlaybackSettingsRepository {
        private val flow = MutableStateFlow(initial)
        override val settings: Flow<PlaybackSettings> = flow
        override suspend fun updateWifiProfile(profile: TranscodeProfile) = Unit
        override suspend fun updateCellularProfile(profile: TranscodeProfile) = Unit
        override suspend fun updateReplayGainMode(mode: com.amplayer.navidrome.core.model.ReplayGainMode) = Unit
        override suspend fun updateReplayGainPreAmpDb(preAmpDb: Double) = Unit
        override suspend fun updateCrossfadeDurationSec(seconds: Int) = Unit
        override suspend fun updateCacheSizeLimitMb(limitMb: Int) = Unit
        override suspend fun updateOfflineMode(enabled: Boolean) { flow.value = flow.value.copy(offlineMode = enabled) }
        override suspend fun updateWifiOnlyDownloads(wifiOnly: Boolean) { flow.value = flow.value.copy(wifiOnlyDownloads = wifiOnly) }
        override suspend fun updateOfflineDownloadQuality(quality: OfflineDownloadQuality) = Unit
        override suspend fun updatePlaybackSpeed(speed: Float) = Unit
        override suspend fun updateLockPitch(lockPitch: Boolean) = Unit
        override suspend fun updateStatusBarLyricsEnabled(enabled: Boolean) = Unit
        override suspend fun updateSettings(transform: (PlaybackSettings) -> PlaybackSettings) {
            flow.update(transform)
        }
    }

    private class StaticNetworkPolicy(isMetered: Boolean) : NetworkStreamPolicy {
        override val isMetered: StateFlow<Boolean> = MutableStateFlow(isMetered)
    }

    private class EmptyCache : Cache {
        override fun getUid(): Long = 1L
        override fun release() = Unit
        override fun addListener(key: String, listener: Cache.Listener): NavigableSet<CacheSpan> = TreeSet()
        override fun removeListener(key: String, listener: Cache.Listener) = Unit
        override fun getCachedSpans(key: String): NavigableSet<CacheSpan> = TreeSet()
        override fun getKeys(): MutableSet<String> = mutableSetOf()
        override fun getCacheSpace(): Long = 0L
        override fun startReadWrite(key: String, position: Long, length: Long): CacheSpan = throw UnsupportedOperationException()
        override fun startReadWriteNonBlocking(key: String, position: Long, length: Long): CacheSpan? = null
        override fun startFile(key: String, position: Long, length: Long): File = throw UnsupportedOperationException()
        override fun commitFile(file: File, length: Long) = Unit
        override fun releaseHoleSpan(holeSpan: CacheSpan) = Unit
        override fun removeResource(key: String) = Unit
        override fun removeSpan(span: CacheSpan) = Unit
        override fun isCached(key: String, position: Long, length: Long): Boolean = false
        override fun getCachedLength(key: String, position: Long, length: Long): Long = -length
        override fun getCachedBytes(key: String, position: Long, length: Long): Long = 0L
        override fun applyContentMetadataMutations(key: String, mutations: ContentMetadataMutations) = Unit
        override fun getContentMetadata(key: String): ContentMetadata = DefaultContentMetadata.EMPTY
    }
}
