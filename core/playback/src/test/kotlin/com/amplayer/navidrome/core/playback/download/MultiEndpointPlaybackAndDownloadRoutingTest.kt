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
import com.amplayer.navidrome.core.model.AudioFormat
import com.amplayer.navidrome.core.model.ServerEndpoint
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.network.CoverArtUrlProvider
import com.amplayer.navidrome.core.network.NetworkRouteInfo
import com.amplayer.navidrome.core.network.ServerEndpointResolver
import com.amplayer.navidrome.core.network.budget.SourceTrafficPriority
import com.amplayer.navidrome.core.network.tls.SharedOkHttpClientFactory
import com.amplayer.navidrome.core.network.tls.TofuCertificateRegistry
import com.amplayer.navidrome.core.playback.OfflineDownloadQuality
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.playback.PlaybackSettingsRepository
import com.amplayer.navidrome.core.playback.cache.PlaybackStreamRequest
import com.amplayer.navidrome.core.playback.cache.StreamResolvingDataSourceFactory
import com.amplayer.navidrome.core.playback.network.NetworkStreamPolicy
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.PluginEndpointListConfig
import com.amplayer.navidrome.core.source.ResolvedStreamCandidate
import com.amplayer.navidrome.core.source.ResolvedStreamMedia
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.core.source.StreamNetworkType
import com.amplayer.navidrome.core.source.StreamPurpose
import com.amplayer.navidrome.core.source.StreamResolutionHints
import com.amplayer.navidrome.core.source.StreamUrlResolver
import java.io.File
import java.io.IOException
import java.net.ConnectException
import java.util.NavigableSet
import java.util.TreeSet
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLHandshakeException
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@UnstableApi
class MultiEndpointPlaybackAndDownloadRoutingTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun streamResolver_populatesHintsRecordsEndpointAndFailsOverExceptOnSsl() {
        val serverId = ServerId.forPlugin("weilox.navidrome@stream")
        val endpointResolver = ServerEndpointResolver()
        endpointResolver.registerEndpoints(
            serverId,
            PluginEndpointListConfig(
                endpoints = listOf(
                    ServerEndpoint(id = "ep-lan", url = "https://lan.local"),
                    ServerEndpoint(id = "ep-wan", url = "https://wan.example.com"),
                ),
            ),
        )
        endpointResolver.onNetworkChanged(
            networkTypeLabel = "Wi-Fi",
            routeInfo = NetworkRouteInfo(type = NetworkRouteInfo.TYPE_WIFI, isMetered = false, label = "Wi-Fi"),
        )

        val observedHints = CopyOnWriteArrayList<StreamResolutionHints>()
        val resolver = object : StreamUrlResolver {
            override suspend fun resolveStream(
                song: Song,
                qualityTier: AudioQualityTier,
                forceRefresh: Boolean,
            ): ResolvedStreamMedia? = null

            override suspend fun resolveStream(
                song: Song,
                qualityTier: AudioQualityTier,
                hints: StreamResolutionHints,
            ): ResolvedStreamMedia {
                observedHints.add(hints)
                return ResolvedStreamMedia(
                    uri = "https://lan.local/rest/stream?id=${song.id}",
                    endpointId = "ep-lan",
                    supportsTranscodeOffsetSeek = true,
                    fallbackCandidates = listOf(
                        ResolvedStreamCandidate(
                            uri = "https://wan.example.com/rest/stream?id=${song.id}",
                            endpointId = "ep-wan",
                        ),
                    ),
                )
            }
        }

        val factory = StreamResolvingDataSourceFactory(
            pluginUpstreamFactory = DataSource.Factory { error("unused") },
            streamUrlResolver = resolver,
            endpointResolver = endpointResolver,
        )

        val request = PlaybackStreamRequest(
            serverId = serverId,
            songId = "song-1",
            transcodeProfile = TranscodeProfile(format = AudioFormat.OPUS, maxBitRateKbps = 128),
            timeOffsetSec = 45,
            estimateContentLength = false,
        )

        // 1. Reachability failure on ep-lan fails over to ep-wan and records playbackEndpointId = ep-wan
        val attemptedAuto = mutableListOf<String>()
        val openedLength = factory.executePluginOpenWithReResolve(request) { candidate, _ ->
            attemptedAuto.add(candidate.endpointId ?: candidate.uri)
            if (candidate.endpointId == "ep-lan") throw ConnectException("LAN unreachable")
            1024L
        }
        assertEquals(1024L, openedLength)
        assertEquals(listOf("ep-lan", "ep-wan"), attemptedAuto)
        assertEquals("ep-wan", endpointResolver.routeRuntimeStates.value[serverId]?.playbackEndpointId)
        assertEquals(true, factory.peekResolvedStreamTelemetry(request)?.supportsTranscodeOffsetSeek)

        val hint = observedHints.single()
        assertEquals(StreamPurpose.PLAY, hint.purpose)
        assertEquals(StreamNetworkType.WIFI, hint.networkType)
        assertEquals("opus", hint.transcodeProfile?.format)
        assertEquals(128, hint.transcodeProfile?.maxBitRateKbps)
        assertEquals(45, hint.timeOffsetSec)

        // 2. SSLException MUST stop failover immediately without trying ep-wan
        val attemptedSsl = mutableListOf<String>()
        val sslErr = runCatching {
            factory.executePluginOpenWithReResolve(request) { candidate, _ ->
                attemptedSsl.add(candidate.endpointId ?: candidate.uri)
                throw IOException("Wrapped TLS error", SSLHandshakeException("untrusted"))
            }
        }.exceptionOrNull()
        assertTrue(sslErr is IOException)
        assertEquals(listOf("ep-lan"), attemptedSsl)
    }

    @Test
    fun offlineDownload_crossEndpointResumePassesDownloadHintsAndTrafficPriorityTag() = runBlocking {
        MockWebServer().use { ep1 ->
            MockWebServer().use { ep2 ->
                ep1.start()
                ep2.start()

                val serverId = ServerId.forPlugin("weilox.navidrome@dl-multi")
                val storageDirs = OfflineStorageDirs(
                    offlineDownloadsDir = tempFolder.newFolder("offline_multi"),
                    streamCacheDir = tempFolder.newFolder("cache_multi"),
                )
                val store = InMemoryStore()
                val succeededEndpoints = CopyOnWriteArrayList<String>()
                val failedEndpoints = CopyOnWriteArrayList<String>()
                val observedHints = CopyOnWriteArrayList<StreamResolutionHints>()
                val observedPriority = AtomicReference<SourceTrafficPriority?>(null)
                val observedServerTag = AtomicReference<ServerId?>(null)

                val fullPayloadText = "0123456789_CROSS_ENDPOINT_FLAC_PAYLOAD"
                val fullPayload = fullPayloadText.toByteArray()
                val suffix = fullPayload.copyOfRange(10, fullPayload.size)
                val etag = "\"flac-v1-strong\""
                val targetFile = storageDirs.targetFileFor(serverId, "song-cross-resume", "flac")

                ep1.seedInterruptedDownload(storageDirs, targetFile, fullPayloadText, prefixBytes = 10L, etag = etag)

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
                val taggedPluginClient: OkHttpClient = sharedClient.newBuilder()
                    .addInterceptor { chain ->
                        observedPriority.set(chain.request().tag(SourceTrafficPriority::class.java))
                        observedServerTag.set(chain.request().tag(ServerId::class.java))
                        chain.proceed(chain.request())
                    }
                    .build()

                val streamResolver = object : StreamUrlResolver {
                    override suspend fun resolveStream(
                        song: Song,
                        qualityTier: AudioQualityTier,
                        forceRefresh: Boolean,
                    ): ResolvedStreamMedia? = null

                    override suspend fun resolveStream(
                        song: Song,
                        qualityTier: AudioQualityTier,
                        hints: StreamResolutionHints,
                    ): ResolvedStreamMedia {
                        observedHints.add(hints)
                        return ResolvedStreamMedia(
                            uri = ep1.url("/rest/download?id=${song.id}").toString(),
                            endpointId = "ep-1",
                            allowDownload = true,
                            fallbackCandidates = listOf(
                                ResolvedStreamCandidate(
                                    uri = ep2.url("/rest/download?id=${song.id}").toString(),
                                    endpointId = "ep-2",
                                ),
                            ),
                        )
                    }
                }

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
                        override fun reportEndpointSuccess(serverId: ServerId, endpointId: String, latencyMs: Long?) {
                            succeededEndpoints.add(endpointId)
                        }
                        override fun reportEndpointFailure(serverId: ServerId, endpointId: String, throwable: Throwable) {
                            failedEndpoints.add(endpointId)
                        }
                    },
                    streamingOkHttpClient = sharedClient,
                    streamCacheController = StreamCacheController(EmptyCache(), DynamicLruCacheEvictor(1024 * 1024), storageDirs),
                    storageDirs = storageDirs,
                    settingsRepository = StaticSettingsRepo(PlaybackSettings(wifiOnlyDownloads = false)),
                    networkStreamPolicy = StaticNetworkPolicy(isMetered = false),
                    streamUrlResolver = streamResolver,
                    sourceCapabilitiesLookup = { SourceCapabilities.PLUGIN_DEFAULT.copy(supportsDownload = true) },
                    pluginOkHttpClient = taggedPluginClient,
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
                assertEquals(SourceTrafficPriority.DOWNLOAD, observedPriority.get())
                assertEquals(serverId, observedServerTag.get())
                assertEquals(StreamPurpose.DOWNLOAD, observedHints.single().purpose)
                assertEquals(true, observedHints.single().transcodeProfile?.isOriginalStream)
                assertEquals(false, observedHints.single().estimateContentLength)

                val req2 = requireNotNull(ep2.takeRequest(2, TimeUnit.SECONDS))
                assertEquals("bytes=10-", req2.getHeader("Range"))
                assertEquals(etag, req2.getHeader("If-Range"))

                // Verify OPUS_SPACE_SAVER sends transcode profile + estimateContentLength = true
                ep1.enqueue(MockResponse().setBody("OPUS_BYTES"))
                val song2 = song1.copy(id = "song-opus-dl")
                manager.enqueueSong(song2, quality = OfflineDownloadQuality.OPUS_SPACE_SAVER)
                repeat(80) {
                    if (store.getDownload(serverId, "song-opus-dl")?.status == DownloadStatus.COMPLETED) return@repeat
                    delay(50L)
                }
                assertEquals(DownloadStatus.COMPLETED, store.getDownload(serverId, "song-opus-dl")?.status)
                val opusHint = observedHints.last()
                assertEquals(StreamPurpose.DOWNLOAD, opusHint.purpose)
                assertEquals("opus", opusHint.transcodeProfile?.format)
                assertEquals(128, opusHint.transcodeProfile?.maxBitRateKbps)
                assertEquals(true, opusHint.estimateContentLength)

                // Verify completed local files remain playable/readable even when originating plugin is absent
                val absentPluginManager = OfflineDownloadManager(
                    downloadStore = store,
                    coverArtUrlProvider = object : CoverArtUrlProvider {
                        override suspend fun buildCoverArtUrl(serverId: ServerId, coverArtId: String, sizePx: Int?): String? = null
                        override suspend fun buildStreamUrl(serverId: ServerId, songId: String, transcodeProfile: TranscodeProfile, timeOffsetSec: Int?, estimateContentLength: Boolean): String? = null
                    },
                    streamingOkHttpClient = sharedClient,
                    streamCacheController = StreamCacheController(EmptyCache(), DynamicLruCacheEvictor(1024 * 1024), storageDirs),
                    storageDirs = storageDirs,
                    settingsRepository = StaticSettingsRepo(PlaybackSettings(offlineMode = true)),
                    networkStreamPolicy = StaticNetworkPolicy(isMetered = true),
                    streamUrlResolver = null,
                    sourceCapabilitiesLookup = { null },
                )
                absentPluginManager.bindCompletedIndex(serverId)
                repeat(40) {
                    if (absentPluginManager.resolveCompletedOfflineFile(serverId, "song-cross-resume") != null) return@repeat
                    delay(25L)
                }
                assertNotNull(absentPluginManager.resolveCompletedOfflineFile(serverId, "song-cross-resume"))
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
