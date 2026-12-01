package com.amplayer.navidrome.core.playback.download

import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheSpan
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.cache.DefaultContentMetadata
import com.amplayer.navidrome.core.database.DownloadStatus
import com.amplayer.navidrome.core.database.OfflineDownloadRecord
import com.amplayer.navidrome.core.database.OfflineDownloadStore
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.AudioFormat
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.playback.OfflineDownloadQuality
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.playback.PlaybackSettingsRepository
import com.amplayer.navidrome.core.playback.network.NetworkStreamPolicy
import com.amplayer.navidrome.core.subsonic.CoverArtUrlProvider
import com.amplayer.navidrome.core.subsonic.tls.SharedOkHttpClientFactory
import com.amplayer.navidrome.core.subsonic.tls.TofuCertificateRegistry
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.NavigableSet
import java.util.TreeSet
import java.util.concurrent.TimeUnit

@UnstableApi
class OfflineDownloadManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var mockWebServer: MockWebServer

    @Before
    fun setUp() {
        mockWebServer = MockWebServer()
        mockWebServer.start()
    }

    @After
    fun tearDown() {
        mockWebServer.shutdown()
    }

    @Test
    fun rangeResumableDownload_appendsToPartFileAndAtomicallyRenames() = runBlocking {
        val serverId = ServerId("srv-nas")
        val storageDirs = OfflineStorageDirs(
            offlineDownloadsDir = tempFolder.newFolder("offline_downloads"),
            streamCacheDir = tempFolder.newFolder("audio_stream_cache"),
        )
        val store = InMemoryOfflineDownloadStore()
        val targetFile = storageDirs.targetFileFor(serverId, "song-resume", "flac")
        val partFile = storageDirs.tempPartFileFor(targetFile)

        // Pre-seed first 5 bytes in .part file to simulate resumed download
        val prefix = "HELLO".toByteArray()
        val suffix = "_WORLD_FLAC".toByteArray()
        partFile.writeBytes(prefix)

        mockWebServer.enqueue(
            MockResponse()
                .setResponseCode(206)
                .setHeader("Content-Length", suffix.size.toString())
                .setBody(Buffer().write(suffix)),
        )

        val settingsRepo = InMemoryPlaybackSettingsRepo(PlaybackSettings(wifiOnlyDownloads = false))
        val networkPolicy = MutableNetworkPolicy(isMetered = false)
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
                override suspend fun buildDownloadUrl(serverId: ServerId, songId: String): String =
                    mockWebServer.url("/rest/download?id=$songId").toString()
            },
            streamingOkHttpClient = SharedOkHttpClientFactory.createStreamingClient(sharedClient),
            streamCacheController = StreamCacheController(EmptyCache(), DynamicLruCacheEvictor(1024 * 1024), storageDirs),
            storageDirs = storageDirs,
            settingsRepository = settingsRepo,
            networkStreamPolicy = networkPolicy,
        )

        val song = Song(
            id = "song-resume",
            serverId = serverId,
            title = "Resume Track",
            displayArtist = "Artist",
            suffix = "flac",
            sizeBytes = (prefix.size + suffix.size).toLong(),
        )
        manager.enqueueSong(song, quality = OfflineDownloadQuality.ORIGINAL_LOSSLESS)

        // Wait up to 3s for background IO download completion
        repeat(60) {
            if (store.getDownload(serverId, "song-resume")?.status == DownloadStatus.COMPLETED) return@repeat
            delay(50L)
        }

        val request = requireNotNull(mockWebServer.takeRequest(2, TimeUnit.SECONDS))
        assertEquals("GET", request.method)
        assertEquals("WeiloX/2.7.13-test (Android)", request.getHeader("User-Agent"))
        assertEquals("WeiloX", request.getHeader("X-Client"))
        assertEquals("bytes=5-", request.getHeader("Range"))

        val record = store.getDownload(serverId, "song-resume")
        assertNotNull(record)
        assertEquals(DownloadStatus.COMPLETED, record!!.status)
        assertTrue(targetFile.exists())
        assertTrue(!partFile.exists())
        assertArrayEquals(prefix + suffix, targetFile.readBytes())
        assertEquals(targetFile.absolutePath, manager.resolveCompletedOfflineFile(serverId, "song-resume")?.absolutePath)
    }

    @Test
    fun wifiOnlyGuard_pausesOnMeteredNetworkAndAutoResumesOnWifi() = runBlocking {
        val serverId = ServerId("srv-nas")
        val storageDirs = OfflineStorageDirs(
            offlineDownloadsDir = tempFolder.newFolder("offline_downloads_wifi"),
            streamCacheDir = tempFolder.newFolder("audio_stream_cache_wifi"),
        )
        val store = InMemoryOfflineDownloadStore()
        val payload = "OPUS_DATA".toByteArray()
        mockWebServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Length", payload.size.toString())
                .setBody(Buffer().write(payload)),
        )

        val settingsRepo = InMemoryPlaybackSettingsRepo(PlaybackSettings(wifiOnlyDownloads = true))
        val networkPolicy = MutableNetworkPolicy(isMetered = true)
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
                ): String = mockWebServer.url("/rest/stream?id=$songId&format=opus").toString()
                override suspend fun buildDownloadUrl(serverId: ServerId, songId: String): String? = null
            },
            streamingOkHttpClient = OkHttpClient(),
            streamCacheController = StreamCacheController(EmptyCache(), DynamicLruCacheEvictor(1024 * 1024), storageDirs),
            storageDirs = storageDirs,
            settingsRepository = settingsRepo,
            networkStreamPolicy = networkPolicy,
        )

        val song = Song(id = "song-wifi", serverId = serverId, title = "WiFi Guard", displayArtist = "A")
        manager.enqueueSong(song, quality = OfflineDownloadQuality.OPUS_SPACE_SAVER)

        repeat(40) {
            if (store.getDownload(serverId, "song-wifi")?.status == DownloadStatus.PAUSED) return@repeat
            delay(50L)
        }
        assertEquals(DownloadStatus.PAUSED, store.getDownload(serverId, "song-wifi")?.status)
        assertEquals(0, mockWebServer.requestCount)

        // Switch to unmetered Wi-Fi -> auto-resumes and completes
        networkPolicy.setMetered(false)
        repeat(60) {
            if (store.getDownload(serverId, "song-wifi")?.status == DownloadStatus.COMPLETED) return@repeat
            delay(50L)
        }
        assertEquals(DownloadStatus.COMPLETED, store.getDownload(serverId, "song-wifi")?.status)
        assertEquals(1, mockWebServer.requestCount)
    }

    @Test
    fun localFolderSongsAndAlbums_areNeverEnqueuedAsSubsonicDownloads() = runBlocking {
        val localServerId = ServerId("local:device-music")
        val storageDirs = OfflineStorageDirs(
            offlineDownloadsDir = tempFolder.newFolder("offline_downloads_local"),
            streamCacheDir = tempFolder.newFolder("audio_stream_cache_local"),
        )
        val store = InMemoryOfflineDownloadStore()
        val settingsRepo = InMemoryPlaybackSettingsRepo(PlaybackSettings(wifiOnlyDownloads = false))
        val networkPolicy = MutableNetworkPolicy(isMetered = false)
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
                override suspend fun buildDownloadUrl(serverId: ServerId, songId: String): String =
                    mockWebServer.url("/rest/download?id=$songId").toString()
            },
            streamingOkHttpClient = SharedOkHttpClientFactory.createStreamingClient(sharedClient),
            streamCacheController = StreamCacheController(EmptyCache(), DynamicLruCacheEvictor(1024 * 1024), storageDirs),
            storageDirs = storageDirs,
            settingsRepository = settingsRepo,
            networkStreamPolicy = networkPolicy,
        )

        val localAlbum = Album(
            id = "alb-local-1",
            serverId = localServerId,
            title = "Local Album",
            displayArtist = "Local Artist",
        )
        val localSong = Song(
            id = "song-local-1",
            serverId = localServerId,
            title = "Local Track",
            displayArtist = "Local Artist",
            albumId = localAlbum.id,
            suffix = "flac",
        )

        manager.enqueueSong(localSong)
        manager.enqueueAlbum(localAlbum, listOf(localSong))
        delay(80L)

        assertEquals(null, store.getDownload(localServerId, localSong.id))
        assertEquals(0, mockWebServer.requestCount)
    }

    private class MutableNetworkPolicy(isMetered: Boolean) : NetworkStreamPolicy {
        private val flow = MutableStateFlow(isMetered)
        override val isMetered: StateFlow<Boolean> = flow
        fun setMetered(metered: Boolean) {
            flow.value = metered
        }
    }

    private class InMemoryPlaybackSettingsRepo(initial: PlaybackSettings) : PlaybackSettingsRepository {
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
        override suspend fun updateSettings(transform: (PlaybackSettings) -> PlaybackSettings) { flow.value = transform(flow.value) }
    }

    private class InMemoryOfflineDownloadStore : OfflineDownloadStore {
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
            state.value = state.value + ((record.serverId to record.songId) to record)
        }

        override suspend fun updateProgress(
            serverId: ServerId,
            songId: String,
            bytesDownloaded: Long,
            totalBytes: Long,
            status: DownloadStatus,
        ) {
            val cur = state.value[serverId to songId] ?: return
            upsert(cur.copy(bytesDownloaded = bytesDownloaded, totalBytes = totalBytes, status = status))
        }

        override suspend fun markCompleted(
            serverId: ServerId,
            songId: String,
            localFilePath: String,
            totalBytes: Long,
            completedAtEpochMs: Long,
        ) {
            val cur = state.value[serverId to songId] ?: return
            upsert(
                cur.copy(
                    localFilePath = localFilePath,
                    bytesDownloaded = totalBytes,
                    totalBytes = totalBytes,
                    status = DownloadStatus.COMPLETED,
                    completedAtEpochMs = completedAtEpochMs,
                    errorMessage = null,
                ),
            )
        }

        override suspend fun markStatus(
            serverId: ServerId,
            songId: String,
            status: DownloadStatus,
            errorMessage: String?,
        ) {
            val cur = state.value[serverId to songId] ?: return
            upsert(cur.copy(status = status, errorMessage = errorMessage))
        }

        override suspend fun delete(serverId: ServerId, songId: String) {
            state.value = state.value - (serverId to songId)
        }

        override suspend fun deleteAll(serverId: ServerId) {
            state.value = state.value.filterKeys { it.first != serverId }
        }
    }

    private class EmptyCache : Cache {
        override fun getUid(): Long = 1L
        override fun release() = Unit
        override fun addListener(key: String, listener: Cache.Listener): NavigableSet<CacheSpan> = TreeSet()
        override fun removeListener(key: String, listener: Cache.Listener) = Unit
        override fun getCachedSpans(key: String): NavigableSet<CacheSpan> = TreeSet()
        override fun getKeys(): MutableSet<String> = mutableSetOf()
        override fun getCacheSpace(): Long = 0L
        override fun startReadWrite(key: String, position: Long, length: Long): CacheSpan =
            throw UnsupportedOperationException()
        override fun startReadWriteNonBlocking(key: String, position: Long, length: Long): CacheSpan? = null
        override fun startFile(key: String, position: Long, length: Long): File =
            throw UnsupportedOperationException()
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
