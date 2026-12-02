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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.ResponseBody
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.NavigableSet
import java.util.TreeSet
import java.util.concurrent.CountDownLatch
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

        val prefix = "HELLO".toByteArray()
        val suffix = "_WORLD_FLAC".toByteArray()
        val etag = "\"original-flac\""
        mockWebServer.seedInterruptedDownload(storageDirs, targetFile, "HELLO_WORLD_FLAC", prefix.size.toLong(), etag = etag)

        mockWebServer.enqueue(
            MockResponse()
                .setResponseCode(206)
                .setHeader("Content-Range", "bytes ${prefix.size}-${prefix.size + suffix.size - 1}/${prefix.size + suffix.size}")
                .setHeader("ETag", etag)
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
        assertEquals(etag, request.getHeader("If-Range"))

        val record = store.getDownload(serverId, "song-resume")
        assertNotNull(record)
        assertEquals(DownloadStatus.COMPLETED, record!!.status)
        assertTrue(targetFile.exists())
        assertTrue(!partFile.exists())
        assertArrayEquals(prefix + suffix, targetFile.readBytes())
        assertEquals(targetFile.absolutePath, manager.resolveCompletedOfflineFile(serverId, "song-resume")?.absolutePath)
    }

    @Test
    fun pauseThenImmediateResume_waitsForOldBodyCloseAndReusesPrefix() = runBlocking {
        val serverId = ServerId("srv-pause")
        val song = Song(id = "song-pause", serverId = serverId, title = "Pause", displayArtist = "A", suffix = "flac")
        val storageDirs = OfflineStorageDirs(tempFolder.newFolder("offline_pause"), tempFolder.newFolder("cache_pause"))
        val store = InMemoryOfflineDownloadStore()
        val target = storageDirs.targetFileFor(serverId, song.id, song.audioFormat.name.lowercase())
        val part = storageDirs.tempPartFileFor(target)
        val data = ByteArray(512 * 1024) { (it % 251).toByte() }
        val closeEntered = CountDownLatch(1)
        val releaseClose = CountDownLatch(1)
        var canceled: okhttp3.Call? = null
        mockWebServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val range = request.getHeader("Range")
                if (range == null) return MockResponse()
                    .setHeader("ETag", "\"asset-v1\"")
                    .setBody(Buffer().write(data))
                    .throttleBody(32 * 1024L, 300, TimeUnit.MILLISECONDS)
                val start = range.removePrefix("bytes=").removeSuffix("-").toInt()
                return MockResponse().setResponseCode(206)
                    .setHeader("Content-Range", "bytes $start-${data.lastIndex}/${data.size}")
                    .setHeader("ETag", "\"asset-v1\"")
                    .setBody(Buffer().write(data, start, data.size - start))
            }
        }
        val shared = SharedOkHttpClientFactory.create(TofuCertificateRegistry(), "2.7.13-test")
        val client = SharedOkHttpClientFactory.createStreamingClient(shared).newBuilder().addInterceptor { chain ->
            val response = chain.proceed(chain.request())
            if (chain.request().header("Range") != null) return@addInterceptor response
            val body = response.body
            val wrapped = object : ResponseBody() {
                private val source = object : ForwardingSource(body.source()) {
                    override fun close() {
                        canceled = chain.call()
                        closeEntered.countDown()
                        check(releaseClose.await(5, TimeUnit.SECONDS))
                        super.close()
                    }
                }.buffer()
                override fun contentLength() = body.contentLength()
                override fun contentType() = body.contentType()
                override fun source() = source
            }
            response.newBuilder().body(wrapped).build()
        }.build()
        val manager = OfflineDownloadManager(
            downloadStore = store,
            coverArtUrlProvider = object : CoverArtUrlProvider {
                override suspend fun buildCoverArtUrl(serverId: ServerId, coverArtId: String, sizePx: Int?): String? = null
                override suspend fun buildStreamUrl(
                    serverId: ServerId, songId: String, transcodeProfile: TranscodeProfile,
                    timeOffsetSec: Int?, estimateContentLength: Boolean,
                ): String? = null
                override suspend fun buildDownloadUrl(serverId: ServerId, songId: String): String =
                    mockWebServer.url("/rest/download").toString()
            },
            streamingOkHttpClient = client,
            streamCacheController = StreamCacheController(EmptyCache(), DynamicLruCacheEvictor(1024 * 1024), storageDirs),
            storageDirs = storageDirs,
            settingsRepository = InMemoryPlaybackSettingsRepo(PlaybackSettings(wifiOnlyDownloads = false)),
            networkStreamPolicy = MutableNetworkPolicy(isMetered = false),
        )
        try {
            manager.enqueueSong(song, OfflineDownloadQuality.ORIGINAL_LOSSLESS)
            assertNotNull(mockWebServer.takeRequest(3, TimeUnit.SECONDS))
            withTimeout(4_000) { while (part.length() < 32 * 1024) delay(10) }
            manager.pause(serverId, song.id)
            manager.resume(serverId, song.id)
            assertTrue(closeEntered.await(3, TimeUnit.SECONDS))
            assertTrue(canceled?.isCanceled() == true)
            assertNull(mockWebServer.takeRequest(150, TimeUnit.MILLISECONDS))
            val savedBytes = part.length()
            assertTrue(savedBytes in 1L until data.size.toLong())
            releaseClose.countDown()

            val resumed = requireNotNull(mockWebServer.takeRequest(3, TimeUnit.SECONDS))
            assertEquals("bytes=$savedBytes-", resumed.getHeader("Range"))
            assertEquals("\"asset-v1\"", resumed.getHeader("If-Range"))
            withTimeout(4_000) {
                while (store.getDownload(serverId, song.id)?.status != DownloadStatus.COMPLETED) delay(10)
            }
            assertArrayEquals(data, target.readBytes())
            assertEquals(2, mockWebServer.requestCount)
        } finally {
            releaseClose.countDown()
        }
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

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun wifiAutoResumeDoesNotBlockDeleteBehindAManuallyResumedDownload() = runBlocking {
        val serverId = ServerId("wifi-server")
        val song = Song(id = "song", serverId = serverId, title = "Song", displayArtist = "A", suffix = "flac")
        val dirs = OfflineStorageDirs(tempFolder.newFolder("wifi_race"), tempFolder.newFolder("wifi_race_cache"))
        val store = InMemoryOfflineDownloadStore()
        val network = MutableNetworkPolicy(isMetered = true)
        val dispatcher = StandardTestDispatcher()
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val manager = newManager(dirs, store, network, wifiOnly = true, scope = scope)
        mockWebServer.enqueue(MockResponse().setBody(Buffer().write(ByteArray(512 * 1024)))
            .throttleBody(1024L, 50, TimeUnit.MILLISECONDS))
        try {
            manager.enqueueSong(song)
            withTimeout(4_000) {
                while (store.getDownload(serverId, song.id)?.status != DownloadStatus.PAUSED) {
                    dispatcher.scheduler.runCurrent()
                    delay(10)
                }
            }
            assertEquals(0, mockWebServer.requestCount)
            // The network collector queues an automatic resume after the already-enqueued manual one.
            network.setMetered(false)
            manager.resume(serverId, song.id)
            dispatcher.scheduler.runCurrent()
            assertNotNull(mockWebServer.takeRequest(3, TimeUnit.SECONDS))
            manager.delete(serverId, song.id)
            withTimeout(4_000) {
                while (store.getDownload(serverId, song.id) != null) {
                    dispatcher.scheduler.runCurrent()
                    delay(10)
                }
            }
            assertEquals(1, mockWebServer.requestCount)
            assertNull(manager.resolveCompletedOfflineFile(serverId, song.id))
        } finally {
            scope.cancel()
            dispatcher.scheduler.runCurrent()
        }
    }

    @Test
    fun collidingIdsWriteSeparateFilesAndLegacyLookupUsesPersistedPath() = runBlocking {
        val server = ServerId("server/name")
        val collidingServer = ServerId("server:name")
        val ids = listOf(server to "song/a", server to "song:a", collidingServer to "song/a")
        val dirs = OfflineStorageDirs(tempFolder.newFolder("offline_ids"), tempFolder.newFolder("offline_ids_cache"))
        val store = InMemoryOfflineDownloadStore()
        val manager = newManager(dirs, store, MutableNetworkPolicy(false))
        val legacyPath = File(dirs.offlineDownloadsDir, "server_name/legacy_data.flac").apply {
            parentFile?.mkdirs()
            writeText("legacy audio")
        }
        val legacyPendingId = "legacy:data"
        store.upsert(OfflineDownloadRecord(server, "legacy/data", legacyPath.absolutePath, status = DownloadStatus.COMPLETED))
        store.upsert(OfflineDownloadRecord(collidingServer, legacyPendingId, legacyPath.absolutePath, status = DownloadStatus.PAUSED))
        manager.bindCompletedIndex(server)
        withTimeout(4_000) {
            while (manager.resolveCompletedOfflineFile(server, "legacy/data") != legacyPath) delay(10)
        }
        assertNull(manager.resolveCompletedOfflineFile(server, "legacy:data"))
        assertNull(manager.resolveCompletedOfflineFile(collidingServer, "legacy/data"))

        mockWebServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = requireNotNull(request.requestUrl)
                return MockResponse().setBody("${url.queryParameter("server")}|${url.queryParameter("id")}")
            }
        }
        ids.forEach { (serverId, songId) ->
            manager.enqueueSong(Song(id = songId, serverId = serverId, title = songId, displayArtist = "A", suffix = "flac"))
        }
        manager.resume(collidingServer, legacyPendingId)
        withTimeout(4_000) {
            while (ids.any { (serverId, songId) -> store.getDownload(serverId, songId)?.status != DownloadStatus.COMPLETED } ||
                store.getDownload(collidingServer, legacyPendingId)?.status != DownloadStatus.COMPLETED
            ) delay(10)
        }
        val migrated = requireNotNull(manager.resolveCompletedOfflineFile(collidingServer, legacyPendingId))
        assertTrue(migrated != legacyPath)
        assertEquals("${collidingServer.value}|$legacyPendingId", migrated.readText())
        val files = ids.map { (serverId, songId) ->
            requireNotNull(manager.resolveCompletedOfflineFile(serverId, songId)).also {
                assertEquals("${serverId.value}|$songId", it.readText())
            }
        }
        assertEquals(3, files.toSet().size)
        manager.delete(server, ids[0].second)
        withTimeout(4_000) {
            while (store.getDownload(server, ids[0].second) != null) delay(10)
        }
        assertTrue(!files[0].exists())
        assertTrue(files.drop(1).all(File::isFile))
        assertEquals("legacy audio", legacyPath.readText())

        manager.delete(server, "legacy/data")
        withTimeout(4_000) {
            while (store.getDownload(server, "legacy/data") != null) delay(10)
        }
        assertTrue(!legacyPath.exists())
        assertNull(manager.resolveCompletedOfflineFile(server, "legacy/data"))
        assertTrue(migrated.isFile)
        assertTrue(files.drop(1).all(File::isFile))
    }

    private fun newManager(
        dirs: OfflineStorageDirs,
        store: OfflineDownloadStore,
        network: NetworkStreamPolicy,
        wifiOnly: Boolean = false,
        scope: CoroutineScope? = null,
    ): OfflineDownloadManager {
        val urls = object : CoverArtUrlProvider {
            override suspend fun buildCoverArtUrl(serverId: ServerId, coverArtId: String, sizePx: Int?): String? = null
            override suspend fun buildStreamUrl(
                serverId: ServerId, songId: String, transcodeProfile: TranscodeProfile,
                timeOffsetSec: Int?, estimateContentLength: Boolean,
            ) = buildDownloadUrl(serverId, songId)
            override suspend fun buildDownloadUrl(serverId: ServerId, songId: String): String =
                mockWebServer.url("/rest/download").newBuilder()
                    .addQueryParameter("server", serverId.value)
                    .addQueryParameter("id", songId)
                    .build().toString()
        }
        return OfflineDownloadManager(
            store, urls, OkHttpClient(), StreamCacheController(EmptyCache(), DynamicLruCacheEvictor(1024), dirs), dirs,
            InMemoryPlaybackSettingsRepo(PlaybackSettings(wifiOnlyDownloads = wifiOnly)), network,
            scope = scope ?: CoroutineScope(SupervisorJob() + kotlinx.coroutines.Dispatchers.IO),
        )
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
            state.update { it + ((record.serverId to record.songId) to record) }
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
            state.update { it - (serverId to songId) }
        }

        override suspend fun deleteAll(serverId: ServerId) {
            state.update { records -> records.filterKeys { it.first != serverId } }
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
