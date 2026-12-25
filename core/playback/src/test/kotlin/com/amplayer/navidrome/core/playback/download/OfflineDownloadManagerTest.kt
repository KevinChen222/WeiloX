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
import com.amplayer.navidrome.core.network.CoverArtUrlProvider
import com.amplayer.navidrome.core.network.tls.SharedOkHttpClientFactory
import com.amplayer.navidrome.core.network.tls.TofuCertificateRegistry
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.ResolvedStreamMedia
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.core.source.StreamResolutionHints
import com.amplayer.navidrome.core.source.StreamUrlResolver
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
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
        val serverId = ServerId.forPlugin("weilox.navidrome@nas")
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
        val streamingClient = SharedOkHttpClientFactory.createStreamingClient(sharedClient)
        val manager = OfflineDownloadManager(
            downloadStore = store,
            coverArtUrlProvider = NoOpCoverArtUrlProvider,
            streamingOkHttpClient = streamingClient,
            streamCacheController = StreamCacheController(EmptyCache(), DynamicLruCacheEvictor(1024 * 1024), storageDirs),
            storageDirs = storageDirs,
            settingsRepository = settingsRepo,
            networkStreamPolicy = networkPolicy,
            streamUrlResolver = testStreamResolver { _, songId, _ ->
                mockWebServer.url("/rest/download?id=$songId").toString()
            },
            sourceCapabilitiesLookup = ::defaultTestCapabilities,
            pluginOkHttpClient = streamingClient,
        )

        val song = Song(
            id = "song-resume",
            serverId = serverId,
            title = "Resume Track",
            displayArtist = "Artist",
            suffix = "flac",
            sizeBytes = (prefix.size + suffix.size).toLong(),
        )
        manager.bindCompletedIndex(serverId)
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
        val serverId = ServerId.forPlugin("weilox.navidrome@pause")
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
            coverArtUrlProvider = NoOpCoverArtUrlProvider,
            streamingOkHttpClient = client,
            streamCacheController = StreamCacheController(EmptyCache(), DynamicLruCacheEvictor(1024 * 1024), storageDirs),
            storageDirs = storageDirs,
            settingsRepository = InMemoryPlaybackSettingsRepo(PlaybackSettings(wifiOnlyDownloads = false)),
            networkStreamPolicy = MutableNetworkPolicy(isMetered = false),
            streamUrlResolver = testStreamResolver { _, _, _ ->
                mockWebServer.url("/rest/download").toString()
            },
            sourceCapabilitiesLookup = ::defaultTestCapabilities,
            pluginOkHttpClient = client,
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
        val serverId = ServerId.forPlugin("weilox.navidrome@wifi")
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
        val httpClient = OkHttpClient()
        val manager = OfflineDownloadManager(
            downloadStore = store,
            coverArtUrlProvider = NoOpCoverArtUrlProvider,
            streamingOkHttpClient = httpClient,
            streamCacheController = StreamCacheController(EmptyCache(), DynamicLruCacheEvictor(1024 * 1024), storageDirs),
            storageDirs = storageDirs,
            settingsRepository = settingsRepo,
            networkStreamPolicy = networkPolicy,
            streamUrlResolver = testStreamResolver { _, songId, hints ->
                val fmt = hints.transcodeProfile?.format ?: "raw"
                mockWebServer.url("/rest/stream?id=$songId&format=$fmt").toString()
            },
            sourceCapabilitiesLookup = ::defaultTestCapabilities,
            pluginOkHttpClient = httpClient,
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
        manager.bindCompletedIndex(collidingServer)
        withTimeout(4_000) {
            while (manager.resolveCompletedOfflineFile(collidingServer, legacyPendingId) == null ||
                manager.resolveCompletedOfflineFile(collidingServer, "song/a") == null
            ) delay(10)
        }
        val migrated = requireNotNull(manager.resolveCompletedOfflineFile(collidingServer, legacyPendingId))
        assertTrue(migrated != legacyPath)
        assertEquals("${collidingServer.value}|$legacyPendingId", migrated.readText())
        val collidingFile = requireNotNull(manager.resolveCompletedOfflineFile(collidingServer, "song/a")).also {
            assertEquals("${collidingServer.value}|song/a", it.readText())
        }
        manager.bindCompletedIndex(server)
        withTimeout(4_000) {
            while (manager.resolveCompletedOfflineFile(server, "song/a") == null ||
                manager.resolveCompletedOfflineFile(server, "song:a") == null
            ) delay(10)
        }
        val files = listOf(
            requireNotNull(manager.resolveCompletedOfflineFile(server, "song/a")).also {
                assertEquals("${server.value}|song/a", it.readText())
            },
            requireNotNull(manager.resolveCompletedOfflineFile(server, "song:a")).also {
                assertEquals("${server.value}|song:a", it.readText())
            },
            collidingFile,
        )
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

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun bindCompletedIndex_switchAtoBtoARepeatAAndNull_keepsSingleSubscriptionAndRoutesOffline() = runBlocking {
        val serverA = ServerId("srv-a")
        val serverB = ServerId("srv-b")
        val dirs = OfflineStorageDirs(tempFolder.newFolder("bind_sub_dl"), tempFolder.newFolder("bind_sub_cache"))
        val store = InMemoryOfflineDownloadStore()
        val dispatcher = StandardTestDispatcher()
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val manager = newManager(dirs, store, MutableNetworkPolicy(false), scope = scope)

        val fileA = File(dirs.offlineDownloadsDir, "legacy-a/track-a.flac").apply {
            parentFile?.mkdirs()
            writeBytes("FLAC_A".toByteArray())
        }
        val fileB = File(dirs.offlineDownloadsDir, "legacy-b/track-b.opus").apply {
            parentFile?.mkdirs()
            writeBytes("OPUS_B".toByteArray())
        }
        store.upsert(
            OfflineDownloadRecord(
                serverId = serverA,
                songId = "song-a",
                localFilePath = fileA.absolutePath,
                format = AudioFormat.RAW.apiFormatParam,
                maxBitRateKbps = 0,
                status = DownloadStatus.COMPLETED,
            ),
        )
        store.upsert(
            OfflineDownloadRecord(
                serverId = serverB,
                songId = "song-b",
                localFilePath = fileB.absolutePath,
                format = AudioFormat.OPUS.apiFormatParam,
                maxBitRateKbps = OfflineDownloadManager.OPUS_OFFLINE_BITRATE_KBPS,
                status = DownloadStatus.COMPLETED,
            ),
        )

        try {
            manager.bindCompletedIndex(serverA)
            dispatcher.scheduler.runCurrent()

            assertEquals(1, store.activeSubscriptions(serverA))
            assertEquals(1, store.totalSubscriptions(serverA))
            assertEquals(0, store.activeSubscriptions(serverB))
            assertEquals(fileA, manager.resolveCompletedOfflineFile(serverA, "song-a"))
            assertEquals(true, manager.completedFileIsSourceOriginal(serverA, "song-a", fileA))

            // Repeated bind on the same server must be a no-op (no duplicate subscription or churn).
            repeat(3) { manager.bindCompletedIndex(serverA) }
            dispatcher.scheduler.runCurrent()

            assertEquals(1, store.activeSubscriptions(serverA))
            assertEquals(1, store.totalSubscriptions(serverA))
            assertEquals(0, store.totalCancellations(serverA))

            // Switch A -> B: A's Flow is cancelled & cached entries pruned; B has 1 active Flow.
            manager.bindCompletedIndex(serverB)
            dispatcher.scheduler.runCurrent()

            assertEquals(0, store.activeSubscriptions(serverA))
            assertEquals(1, store.totalCancellations(serverA))
            assertEquals(1, store.activeSubscriptions(serverB))
            assertEquals(1, store.totalSubscriptions(serverB))
            assertNull("Server A's cached index entry must be pruned on switch to B", manager.completedFileIsSourceOriginal(serverA, "song-a", fileA))
            assertEquals(fileB, manager.resolveCompletedOfflineFile(serverB, "song-b"))
            assertEquals(false, manager.completedFileIsSourceOriginal(serverB, "song-b", fileB))
            // Lookup for unbound server A must return null without blocking on Room or polluting B's hot cache.
            assertNull(manager.resolveCompletedOfflineFile(serverA, "song-a"))
            assertNull(manager.completedFileIsSourceOriginal(serverA, "song-a", fileA))

            // Switch B -> A: B's Flow is cancelled & pruned; A re-subscribes with exactly 1 active Flow.
            manager.bindCompletedIndex(serverA)
            dispatcher.scheduler.runCurrent()

            assertEquals(0, store.activeSubscriptions(serverB))
            assertEquals(1, store.totalCancellations(serverB))
            assertEquals(1, store.activeSubscriptions(serverA))
            assertEquals(2, store.totalSubscriptions(serverA))
            assertNull("Server B's cached index entry must be pruned on switch to A", manager.completedFileIsSourceOriginal(serverB, "song-b", fileB))
            assertEquals(fileA, manager.resolveCompletedOfflineFile(serverA, "song-a"))
            assertEquals(true, manager.completedFileIsSourceOriginal(serverA, "song-a", fileA))

            // Switch A -> null: all subscriptions cancelled and cache cleared.
            manager.bindCompletedIndex(null)
            dispatcher.scheduler.runCurrent()

            assertEquals(0, store.activeSubscriptions(serverA))
            assertEquals(0, store.activeSubscriptions(serverB))
            assertEquals(2, store.totalCancellations(serverA))
            assertNull("Server A's cached index entry must be pruned on unbind", manager.completedFileIsSourceOriginal(serverA, "song-a", fileA))
            // While unbound, playback lookup stays purely in-memory and returns null without touching Room.
            assertNull(manager.resolveCompletedOfflineFile(serverA, "song-a"))
            assertNull("Unbound lookup must not populate completedFilesCache", manager.completedFileIsSourceOriginal(serverA, "song-a", fileA))
        } finally {
            scope.cancel()
            dispatcher.scheduler.runCurrent()
        }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun bindCompletedIndex_prunesDeletedRecordFromCompletedCacheOnEmission() = runBlocking {
        val server = ServerId("srv-prune")
        val dirs = OfflineStorageDirs(tempFolder.newFolder("bind_prune_dl"), tempFolder.newFolder("bind_prune_cache"))
        val store = InMemoryOfflineDownloadStore()
        val dispatcher = StandardTestDispatcher()
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val manager = newManager(dirs, store, MutableNetworkPolicy(false), scope = scope)

        val legacyFile = File(dirs.offlineDownloadsDir, "legacy-prune/song-1.flac").apply {
            parentFile?.mkdirs()
            writeBytes("FLAC_BYTES".toByteArray())
        }
        store.upsert(
            OfflineDownloadRecord(
                serverId = server,
                songId = "song-1",
                localFilePath = legacyFile.absolutePath,
                status = DownloadStatus.COMPLETED,
            ),
        )

        try {
            manager.bindCompletedIndex(server)
            dispatcher.scheduler.runCurrent()
            assertEquals(legacyFile, manager.resolveCompletedOfflineFile(server, "song-1"))
            assertEquals(true, manager.completedFileIsSourceOriginal(server, "song-1", legacyFile))

            store.delete(server, "song-1")
            dispatcher.scheduler.runCurrent()
            assertNull(manager.resolveCompletedOfflineFile(server, "song-1"))
            assertNull(manager.completedFileIsSourceOriginal(server, "song-1", legacyFile))
        } finally {
            scope.cancel()
            dispatcher.scheduler.runCurrent()
        }
    }

    @Test
    fun delete_whenFileDeleteFails_keepsDeletingStatusBlocksPlaybackAndRetriesDeletionNotDownload() = runBlocking {
        val server = ServerId("srv-del-fail")
        val dirs = OfflineStorageDirs(tempFolder.newFolder("del_fail_dl"), tempFolder.newFolder("del_fail_cache"))
        val store = InMemoryOfflineDownloadStore()
        val fs = ControllableOfflineFileSystem()
        val scope = CoroutineScope(SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
        val manager = newManager(dirs, store, MutableNetworkPolicy(false), scope = scope, fileSystem = fs)
        val payload = "LOSSLESS_AUDIO_PAYLOAD".toByteArray()
        mockWebServer.enqueue(MockResponse().setBody(Buffer().write(payload)))

        try {
            manager.bindCompletedIndex(server)
            val song = Song(id = "song-del", serverId = server, title = "Del", displayArtist = "A", suffix = "flac")
            manager.enqueueSong(song, OfflineDownloadQuality.ORIGINAL_LOSSLESS)
            withTimeout(4_000) {
                while (store.getDownload(server, song.id)?.status != DownloadStatus.COMPLETED) delay(10)
            }
            val target = requireNotNull(manager.resolveCompletedOfflineFile(server, song.id))
            assertEquals(1, mockWebServer.requestCount)
            assertTrue(store.observeCompletedSongIds(server).first().contains(song.id))

            // Simulate filesystem refusing to delete target file.
            fs.blockedDeletePaths.add(target.absolutePath)
            manager.delete(server, song.id)
            withTimeout(4_000) {
                while (store.getDownload(server, song.id)?.errorMessage != OfflineDownloadManager.DELETE_FAILED_MESSAGE) {
                    delay(10)
                }
            }
            val failedDelete = requireNotNull(store.getDownload(server, song.id))
            assertEquals(DownloadStatus.DELETING, failedDelete.status)
            assertTrue("Target file still exists on disk", target.exists())
            assertTrue("Completed IDs must exclude DELETING", !store.observeCompletedSongIds(server).first().contains(song.id))
            assertNull("Playback lookup must not resurrect failed-delete file via disk scan", manager.resolveCompletedOfflineFile(server, song.id))

            // Retry while delete is still blocked must retry deletion, NOT re-download from network.
            manager.retry(server, song.id)
            delay(80L)
            assertEquals(1, mockWebServer.requestCount)
            assertEquals(DownloadStatus.DELETING, store.getDownload(server, song.id)?.status)
            assertNull(manager.resolveCompletedOfflineFile(server, song.id))

            // Unblock delete -> retry cleanly removes both disk file and Room row.
            fs.blockedDeletePaths.remove(target.absolutePath)
            manager.retry(server, song.id)
            withTimeout(4_000) {
                while (store.getDownload(server, song.id) != null) delay(10)
            }
            assertTrue(!target.exists())
            assertNull(manager.resolveCompletedOfflineFile(server, song.id))
            assertEquals(1, mockWebServer.requestCount)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun crashAfterFileRenameBeforeRoomCommit_staysUncommittedUntilRestartReconcilesCompleted() = runBlocking {
        val server = ServerId("srv-pub-crash")
        val dirs = OfflineStorageDirs(tempFolder.newFolder("pub_crash_dl"), tempFolder.newFolder("pub_crash_cache"))
        val store = InMemoryOfflineDownloadStore()
        val fs = ControllableOfflineFileSystem()
        val firstScope = CoroutineScope(SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
        val firstManager = newManager(dirs, store, MutableNetworkPolicy(false), scope = firstScope, fileSystem = fs)
        val payload = "PUBLISHED_FLAC_DATA".toByteArray()
        mockWebServer.enqueue(MockResponse().setBody(Buffer().write(payload)))

        val song = Song(id = "song-pub", serverId = server, title = "Pub", displayArtist = "A", suffix = "flac")
        val target = dirs.targetFileFor(server, song.id, "flac")
        val part = dirs.tempPartFileFor(target)

        // Inject DB failure right on markCompleted (after file rename succeeds).
        store.onMarkCompleted = { _, _ -> throw IOException("Simulated Room commit crash") }
        try {
            firstManager.bindCompletedIndex(server)
            firstManager.enqueueSong(song, OfflineDownloadQuality.ORIGINAL_LOSSLESS)
            withTimeout(4_000) {
                while (!target.exists() || store.getDownload(server, song.id)?.status != DownloadStatus.PUBLISHING) {
                    delay(10)
                }
            }
            delay(80L)

            // File is renamed on disk, Room still PUBLISHING, UI & playback agree it is NOT completed.
            assertTrue(target.isFile)
            assertArrayEquals(payload, target.readBytes())
            assertTrue(!part.exists())
            assertEquals(DownloadStatus.PUBLISHING, store.getDownload(server, song.id)?.status)
            assertTrue(store.observeCompletedSongIds(server).first().isEmpty())
            assertNull(firstManager.resolveCompletedOfflineFile(server, song.id))
        } finally {
            firstScope.cancel()
        }

        // Simulate process restart with healthy Room DB -> bindCompletedIndex reconciles PUBLISHING -> COMPLETED.
        store.onMarkCompleted = { _, _ -> }
        val restartScope = CoroutineScope(SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
        val restartedManager = newManager(dirs, store, MutableNetworkPolicy(false), scope = restartScope, fileSystem = fs)
        try {
            restartedManager.bindCompletedIndex(server)
            withTimeout(4_000) {
                while (store.getDownload(server, song.id)?.status != DownloadStatus.COMPLETED) delay(10)
            }
            assertEquals(setOf(song.id), store.observeCompletedSongIds(server).first())
            assertTrue(target.isFile)
            assertArrayEquals(payload, target.readBytes())
            assertEquals(target, restartedManager.resolveCompletedOfflineFile(server, song.id))
            assertEquals(true, restartedManager.completedFileIsSourceOriginal(server, song.id, target))
        } finally {
            restartScope.cancel()
        }
    }

    @Test
    fun deleteFailedAndCacheEvicted_restartReconcilesDeletionAndAlignsDbDiskAndPlayback() = runBlocking {
        val server = ServerId("srv-del-restart")
        val dirs = OfflineStorageDirs(tempFolder.newFolder("del_restart_dl"), tempFolder.newFolder("del_restart_cache"))
        val store = InMemoryOfflineDownloadStore()
        val fs = ControllableOfflineFileSystem()
        val firstScope = CoroutineScope(SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
        val firstManager = newManager(dirs, store, MutableNetworkPolicy(false), scope = firstScope, fileSystem = fs)
        val payload = "TRACK_TO_DELETE".toByteArray()
        mockWebServer.enqueue(MockResponse().setBody(Buffer().write(payload)))

        val song = Song(id = "song-del-restart", serverId = server, title = "DelRestart", displayArtist = "A", suffix = "flac")
        val target: File
        try {
            firstManager.bindCompletedIndex(server)
            firstManager.enqueueSong(song, OfflineDownloadQuality.ORIGINAL_LOSSLESS)
            withTimeout(4_000) {
                while (store.getDownload(server, song.id)?.status != DownloadStatus.COMPLETED) delay(10)
            }
            target = requireNotNull(firstManager.resolveCompletedOfflineFile(server, song.id))
            fs.blockedDeletePaths.add(target.absolutePath)
            firstManager.delete(server, song.id)
            withTimeout(4_000) {
                while (store.getDownload(server, song.id)?.errorMessage != OfflineDownloadManager.DELETE_FAILED_MESSAGE) {
                    delay(10)
                }
            }
            assertEquals(DownloadStatus.DELETING, store.getDownload(server, song.id)?.status)
            assertTrue(target.exists())
            assertNull(firstManager.resolveCompletedOfflineFile(server, song.id))
        } finally {
            firstScope.cancel()
        }

        // Restart once filesystem allows deletion -> reconciliation finishes deleting file and DB row.
        fs.blockedDeletePaths.remove(target.absolutePath)
        val restartScope = CoroutineScope(SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
        val restartedManager = newManager(dirs, store, MutableNetworkPolicy(false), scope = restartScope, fileSystem = fs)
        try {
            restartedManager.bindCompletedIndex(server)
            withTimeout(4_000) {
                while (store.getDownload(server, song.id) != null) delay(10)
            }
            assertTrue(!target.exists())
            assertTrue(store.observeAll(server).first().isEmpty())
            assertNull(restartedManager.resolveCompletedOfflineFile(server, song.id))
        } finally {
            restartScope.cancel()
        }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun startupReconciliation_handlesIncompletePublishingMissingCompletedAndOrphanFiles() = runBlocking {
        val server = ServerId("srv-reconcile")
        val dirs = OfflineStorageDirs(tempFolder.newFolder("rec_dl"), tempFolder.newFolder("rec_cache"))
        val store = InMemoryOfflineDownloadStore()
        val dispatcher = StandardTestDispatcher()
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val manager = newManager(dirs, store, MutableNetworkPolicy(false), scope = scope)

        // (a) PUBLISHING with missing target file -> FAILED
        val missingPubTarget = dirs.targetFileFor(server, "song-missing-pub", "flac")
        store.upsert(
            OfflineDownloadRecord(
                serverId = server,
                songId = "song-missing-pub",
                localFilePath = missingPubTarget.absolutePath,
                status = DownloadStatus.PUBLISHING,
                totalBytes = 100L,
            ),
        )

        // (b) PUBLISHING with size-mismatched target file -> deletes corrupt file & marks FAILED
        val wrongSizeTarget = dirs.targetFileFor(server, "song-wrong-size", "flac").apply {
            writeBytes("SHORT".toByteArray())
        }
        store.upsert(
            OfflineDownloadRecord(
                serverId = server,
                songId = "song-wrong-size",
                localFilePath = wrongSizeTarget.absolutePath,
                status = DownloadStatus.PUBLISHING,
                totalBytes = 999L,
            ),
        )

        // (c) COMPLETED whose disk file disappeared externally -> marks FAILED & cache empty
        val goneCompletedTarget = dirs.targetFileFor(server, "song-gone", "flac")
        store.upsert(
            OfflineDownloadRecord(
                serverId = server,
                songId = "song-gone",
                localFilePath = goneCompletedTarget.absolutePath,
                status = DownloadStatus.COMPLETED,
                totalBytes = 42L,
            ),
        )

        // (d) Orphan permanent file with no DB row -> cleaned up & never served; .part preserved
        val orphanTarget = dirs.targetFileFor(server, "song-orphan", "flac").apply {
            writeBytes("ORPHAN_BYTES".toByteArray())
        }
        val resumablePart = dirs.tempPartFileFor(dirs.targetFileFor(server, "song-part", "flac")).apply {
            writeBytes("PARTIAL".toByteArray())
        }

        try {
            assertNull(manager.resolveCompletedOfflineFile(server, "song-orphan"))
            manager.bindCompletedIndex(server)
            dispatcher.scheduler.runCurrent()

            assertEquals(DownloadStatus.FAILED, store.getDownload(server, "song-missing-pub")?.status)
            assertEquals(OfflineDownloadManager.PUBLISH_INCOMPLETE_MESSAGE, store.getDownload(server, "song-missing-pub")?.errorMessage)

            assertEquals(DownloadStatus.FAILED, store.getDownload(server, "song-wrong-size")?.status)
            assertTrue(!wrongSizeTarget.exists())

            assertEquals(DownloadStatus.FAILED, store.getDownload(server, "song-gone")?.status)
            assertEquals(OfflineDownloadManager.MISSING_LOCAL_FILE_MESSAGE, store.getDownload(server, "song-gone")?.errorMessage)
            assertNull(manager.resolveCompletedOfflineFile(server, "song-gone"))

            assertTrue("Orphan permanent file must be removed on reconciliation", !orphanTarget.exists())
            assertTrue("Resumable .part file must be preserved", resumablePart.exists())
        } finally {
            scope.cancel()
            dispatcher.scheduler.runCurrent()
        }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun resolveCompletedOfflineFile_neverCallsRoomGetDownloadOnMissOrHit() = runBlocking {
        val server = ServerId("srv-no-block")
        val dirs = OfflineStorageDirs(tempFolder.newFolder("noblock_dl"), tempFolder.newFolder("noblock_cache"))
        val store = InMemoryOfflineDownloadStore()
        val dispatcher = StandardTestDispatcher()
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val manager = newManager(dirs, store, MutableNetworkPolicy(false), scope = scope)

        val completedFile = File(dirs.offlineDownloadsDir, "noblock/song-ok.flac").apply {
            parentFile?.mkdirs()
            writeBytes("FLAC_OK".toByteArray())
        }
        store.upsert(
            OfflineDownloadRecord(
                serverId = server,
                songId = "song-ok",
                localFilePath = completedFile.absolutePath,
                status = DownloadStatus.COMPLETED,
            ),
        )

        try {
            // Unbound lookup returns null without ever calling store.getDownload().
            assertNull(manager.resolveCompletedOfflineFile(server, "song-ok"))
            assertEquals(0, store.getDownloadCallCount())

            // Bind server index -> Flow populates in-memory cache; both hit and miss do 0 getDownload() calls.
            manager.bindCompletedIndex(server)
            dispatcher.scheduler.runCurrent()

            assertEquals(completedFile, manager.resolveCompletedOfflineFile(server, "song-ok"))
            assertNull(manager.resolveCompletedOfflineFile(server, "song-missing"))
            assertEquals(0, store.getDownloadCallCount())

            // Deleting the file on disk evicts the stale cache entry without touching Room.
            assertTrue(completedFile.delete())
            assertNull(manager.resolveCompletedOfflineFile(server, "song-ok"))
            assertEquals(0, store.getDownloadCallCount())
        } finally {
            scope.cancel()
            dispatcher.scheduler.runCurrent()
        }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun completedLocalFileRemainsPlayableAndDeletableWhenOriginatingPluginAbsent() = runBlocking {
        val absentPluginId = ServerId.forPlugin("removed.plugin@home")
        val dirs = OfflineStorageDirs(tempFolder.newFolder("absent_dl"), tempFolder.newFolder("absent_cache"))
        val store = InMemoryOfflineDownloadStore()
        val dispatcher = StandardTestDispatcher()
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val manager = OfflineDownloadManager(
            downloadStore = store,
            coverArtUrlProvider = NoOpCoverArtUrlProvider,
            streamingOkHttpClient = OkHttpClient(),
            streamCacheController = StreamCacheController(EmptyCache(), DynamicLruCacheEvictor(1024), dirs),
            storageDirs = dirs,
            settingsRepository = InMemoryPlaybackSettingsRepo(PlaybackSettings()),
            networkStreamPolicy = MutableNetworkPolicy(false),
            scope = scope,
            streamUrlResolver = null,
            sourceCapabilitiesLookup = { null },
            pluginOkHttpClient = null,
        )

        val completedFile = dirs.targetFileFor(absentPluginId, "song-kept", "flac").apply {
            writeBytes("LOCAL_OFFLINE_FLAC".toByteArray())
        }
        store.upsert(
            OfflineDownloadRecord(
                serverId = absentPluginId,
                songId = "song-kept",
                localFilePath = completedFile.absolutePath,
                format = AudioFormat.RAW.apiFormatParam,
                maxBitRateKbps = 0,
                status = DownloadStatus.COMPLETED,
                totalBytes = completedFile.length(),
            ),
        )

        try {
            manager.bindCompletedIndex(absentPluginId)
            dispatcher.scheduler.runCurrent()

            assertEquals(completedFile, manager.resolveCompletedOfflineFile(absentPluginId, "song-kept"))
            assertEquals(true, manager.completedFileIsSourceOriginal(absentPluginId, "song-kept", completedFile))

            // Enqueueing a brand-new download while plugin is absent is rejected cleanly.
            manager.enqueueSong(Song(id = "song-new", serverId = absentPluginId, title = "New", displayArtist = "A"))
            dispatcher.scheduler.runCurrent()
            assertNull(store.getDownload(absentPluginId, "song-new"))

            // Deleting the already-downloaded file still works cleanly without the plugin.
            manager.delete(absentPluginId, "song-kept")
            dispatcher.scheduler.runCurrent()
            assertTrue(!completedFile.exists())
            assertNull(store.getDownload(absentPluginId, "song-kept"))
            assertNull(manager.resolveCompletedOfflineFile(absentPluginId, "song-kept"))
        } finally {
            scope.cancel()
            dispatcher.scheduler.runCurrent()
        }
    }

    private fun newManager(
        dirs: OfflineStorageDirs,
        store: OfflineDownloadStore,
        network: NetworkStreamPolicy,
        wifiOnly: Boolean = false,
        scope: CoroutineScope? = null,
        fileSystem: OfflineFileSystem = DefaultOfflineFileSystem,
    ): OfflineDownloadManager {
        val httpClient = OkHttpClient()
        return OfflineDownloadManager(
            downloadStore = store,
            coverArtUrlProvider = NoOpCoverArtUrlProvider,
            streamingOkHttpClient = httpClient,
            streamCacheController = StreamCacheController(EmptyCache(), DynamicLruCacheEvictor(1024), dirs),
            storageDirs = dirs,
            settingsRepository = InMemoryPlaybackSettingsRepo(PlaybackSettings(wifiOnlyDownloads = wifiOnly)),
            networkStreamPolicy = network,
            scope = scope ?: CoroutineScope(SupervisorJob() + kotlinx.coroutines.Dispatchers.IO),
            fileSystem = fileSystem,
            streamUrlResolver = testStreamResolver { serverId, songId, _ ->
                mockWebServer.url("/rest/download").newBuilder()
                    .addQueryParameter("server", serverId.value)
                    .addQueryParameter("id", songId)
                    .build().toString()
            },
            sourceCapabilitiesLookup = ::defaultTestCapabilities,
            pluginOkHttpClient = httpClient,
        )
    }

    private fun defaultTestCapabilities(serverId: ServerId): SourceCapabilities =
        if (serverId.isLocalFolderId) {
            SourceCapabilities.LOCAL_FOLDER_DEFAULT
        } else {
            SourceCapabilities.PLUGIN_DEFAULT.copy(supportsDownload = true)
        }

    private fun testStreamResolver(
        urlBuilder: (ServerId, String, StreamResolutionHints) -> String,
    ): StreamUrlResolver = object : StreamUrlResolver {
        override fun supports(serverId: ServerId): Boolean = !serverId.isLocalFolderId

        override suspend fun resolveStream(
            song: Song,
            qualityTier: AudioQualityTier,
            forceRefresh: Boolean,
        ): ResolvedStreamMedia = ResolvedStreamMedia(
            uri = urlBuilder(song.serverId, song.id, StreamResolutionHints(forceRefresh = forceRefresh)),
            allowDownload = true,
        )

        override suspend fun resolveStream(
            song: Song,
            qualityTier: AudioQualityTier,
            hints: StreamResolutionHints,
        ): ResolvedStreamMedia = ResolvedStreamMedia(
            uri = urlBuilder(song.serverId, song.id, hints),
            allowDownload = true,
        )
    }

    private object NoOpCoverArtUrlProvider : CoverArtUrlProvider {
        override suspend fun buildCoverArtUrl(serverId: ServerId, coverArtId: String, sizePx: Int?): String? = null
        override suspend fun buildStreamUrl(
            serverId: ServerId,
            songId: String,
            transcodeProfile: TranscodeProfile,
            timeOffsetSec: Int?,
            estimateContentLength: Boolean,
        ): String? = null
        override suspend fun buildDownloadUrl(serverId: ServerId, songId: String): String? = null
    }

    private class ControllableOfflineFileSystem : OfflineFileSystem {
        val blockedDeletePaths = ConcurrentHashMap.newKeySet<String>()

        override fun delete(file: File): Boolean {
            if (file.absolutePath in blockedDeletePaths) return false
            return file.delete()
        }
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
        private val activeSubs = ConcurrentHashMap<ServerId, AtomicInteger>()
        private val totalSubs = ConcurrentHashMap<ServerId, AtomicInteger>()
        private val totalCancels = ConcurrentHashMap<ServerId, AtomicInteger>()
        private val getDownloadCalls = AtomicInteger(0)
        var onMarkCompleted: (ServerId, String) -> Unit = { _, _ -> }

        fun activeSubscriptions(serverId: ServerId): Int = activeSubs[serverId]?.get() ?: 0
        fun totalSubscriptions(serverId: ServerId): Int = totalSubs[serverId]?.get() ?: 0
        fun totalCancellations(serverId: ServerId): Int = totalCancels[serverId]?.get() ?: 0
        fun getDownloadCallCount(): Int = getDownloadCalls.get()

        override fun observeAll(serverId: ServerId): Flow<ImmutableList<OfflineDownloadRecord>> =
            state.map { map -> map.values.filter { it.serverId == serverId }.toImmutableList() }
                .onStart {
                    activeSubs.computeIfAbsent(serverId) { AtomicInteger(0) }.incrementAndGet()
                    totalSubs.computeIfAbsent(serverId) { AtomicInteger(0) }.incrementAndGet()
                }
                .onCompletion {
                    activeSubs.computeIfAbsent(serverId) { AtomicInteger(0) }.decrementAndGet()
                    totalCancels.computeIfAbsent(serverId) { AtomicInteger(0) }.incrementAndGet()
                }

        override fun observeCompletedSongIds(serverId: ServerId): Flow<Set<String>> =
            state.map { map ->
                map.values.filter { it.serverId == serverId && it.status == DownloadStatus.COMPLETED }
                    .map { it.songId }.toSet()
            }

        override suspend fun getDownload(serverId: ServerId, songId: String): OfflineDownloadRecord? {
            getDownloadCalls.incrementAndGet()
            return state.value[serverId to songId]
        }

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
            onMarkCompleted(serverId, songId)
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
