package com.amplayer.navidrome.core.playback

import android.net.TestStringUri
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheSpan
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.cache.DefaultContentMetadata
import com.amplayer.navidrome.core.database.DownloadStatus
import com.amplayer.navidrome.core.database.OfflineDownloadRecord
import com.amplayer.navidrome.core.database.OfflineDownloadStore
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.playback.cache.AudioCacheKeyFactory
import com.amplayer.navidrome.core.playback.download.DynamicLruCacheEvictor
import com.amplayer.navidrome.core.playback.download.OfflineDownloadManager
import com.amplayer.navidrome.core.playback.download.OfflineStorageDirs
import com.amplayer.navidrome.core.playback.download.StreamCacheController
import com.amplayer.navidrome.core.playback.network.NetworkStreamPolicy
import com.amplayer.navidrome.core.playback.sync.PodcastResumeTracker
import com.amplayer.navidrome.core.playback.sync.PodcastResumeUpdate
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.EpisodeResumeProgress
import com.amplayer.navidrome.core.source.PluginSnapshotStorageController
import com.amplayer.navidrome.core.source.ResolvedStreamMedia
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.core.source.StreamCachePolicy
import com.amplayer.navidrome.core.source.StreamUrlResolver
import com.amplayer.navidrome.core.subsonic.CoverArtUrlProvider
import com.amplayer.navidrome.core.subsonic.PluginOkHttpClientFactory
import java.io.File
import java.util.NavigableSet
import java.util.TreeSet
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
@UnstableApi
class Stage1PlaybackPluginFixesTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val pluginA = ServerId.forPlugin("plugin_alpha")
    private val pluginB = ServerId.forPlugin("plugin_beta")

    @Test
    fun `OfflineDownloadManager rejects preview streams, hits HI_RES SimpleCache zero-copy, and deletes disk files on plugin uninstall`() = runBlocking {
        MockWebServer().use { cdnServer ->
            cdnServer.start()
            val storageDirs = OfflineStorageDirs(
                offlineDownloadsDir = tempFolder.newFolder("offline_dl"),
                streamCacheDir = tempFolder.newFolder("stream_cache"),
            )
            val simpleCache = SingleFileSimpleCache(tempFolder.newFolder("cache_backing"))
            val cacheController = StreamCacheController(
                cache = simpleCache,
                evictor = DynamicLruCacheEvictor(8L * 1024L * 1024L),
                storageDirs = storageDirs,
                uriParser = ::TestStringUri,
                cacheOnlyDataSourceFactory = simpleCache.createCacheOnlyDataSourceFactory(),
            )
            val store = InMemoryDownloadStore()
            val pluginClient = PluginOkHttpClientFactory.create("2.0.35")
            val resolveCalls = AtomicInteger(0)

            val resolver = object : StreamUrlResolver {
                override suspend fun resolveStream(
                    song: Song,
                    qualityTier: AudioQualityTier,
                    forceRefresh: Boolean,
                ): ResolvedStreamMedia {
                    resolveCalls.incrementAndGet()
                    return if (song.id == "preview_track") {
                        ResolvedStreamMedia(
                            uri = cdnServer.url("/preview.mp3").toString(),
                            actualQuality = qualityTier,
                            isPreview = true,
                        )
                    } else {
                        ResolvedStreamMedia(
                            uri = cdnServer.url("/${song.id}.flac").toString(),
                            actualQuality = qualityTier,
                            isPreview = false,
                            cachePolicy = StreamCachePolicy.NO_STORE,
                        )
                    }
                }
            }

            val manager = OfflineDownloadManager(
                downloadStore = store,
                coverArtUrlProvider = StubCoverArtUrlProvider,
                streamingOkHttpClient = OkHttpClient(),
                streamCacheController = cacheController,
                storageDirs = storageDirs,
                settingsRepository = FixedSettingsRepo(PlaybackSettings(wifiOnlyDownloads = false)),
                networkStreamPolicy = AlwaysOnlineUnmeteredPolicy,
                streamUrlResolver = resolver,
                sourceCapabilitiesLookup = {
                    SourceCapabilities.PLUGIN_DEFAULT.copy(
                        supportsDownload = true,
                        supportsStreamCache = true,
                    )
                },
                pluginOkHttpClient = pluginClient,
            )
            manager.bindCompletedIndex(pluginA)

            // 1. Preview / trial stream (`isPreview == true`) is rejected with 0 HTTP traffic and 0 disk files!
            val previewSong = Song(
                id = "preview_track",
                serverId = pluginA,
                title = "VIP Trial Snippet",
                displayArtist = "Artist",
                suffix = "mp3",
            )
            manager.enqueueSong(previewSong, OfflineDownloadQuality.ORIGINAL_LOSSLESS)
            awaitStatus(store, pluginA, previewSong.id, DownloadStatus.FAILED)
            val failedPreview = requireNotNull(store.getDownload(pluginA, previewSong.id))
            assertEquals(OfflineDownloadManager.PREVIEW_STREAM_REJECTED_MESSAGE, failedPreview.errorMessage)
            assertEquals("Preview stream must not trigger HTTP download", 0, cdnServer.requestCount)
            assertNull(manager.resolveCompletedOfflineFile(pluginA, previewSong.id))

            // 2. Zero-copy SimpleCache hit under default `streamingQualityCeiling == HI_RES`:
            //    Seed `audio:plugin:plugin_alpha:cached_hires_song:raw:0:hires` in SimpleCache!
            val cachedBytes = "ZERO_COPY_HIRES_FLAC_PAYLOAD_999".toByteArray()
            val cachedSong = Song(
                id = "cached_hires_song",
                serverId = pluginA,
                title = "Hi-Res Cached Track",
                displayArtist = "Artist",
                suffix = "flac",
            )
            val hiResCacheKey = AudioCacheKeyFactory.createKey(
                serverId = pluginA,
                songId = cachedSong.id,
                profile = TranscodeProfile.WiFiDefault,
                qualityTier = AudioQualityTier.HI_RES,
            )
            simpleCache.putCompleteEntry(hiResCacheKey, cachedBytes)
            resolveCalls.set(0)

            manager.enqueueSong(cachedSong, OfflineDownloadQuality.ORIGINAL_LOSSLESS)
            awaitStatus(store, pluginA, cachedSong.id, DownloadStatus.COMPLETED)
            assertEquals("Complete HI_RES SimpleCache hit must skip resolveStream", 0, resolveCalls.get())
            assertEquals("Complete HI_RES SimpleCache hit must perform 0 HTTP downloads", 0, cdnServer.requestCount)
            val copiedOfflineFile = requireNotNull(manager.resolveCompletedOfflineFile(pluginA, cachedSong.id))
            assertArrayEquals(cachedBytes, copiedOfflineFile.readBytes())

            // 3. Also download a track on pluginB, then uninstall pluginA via PluginUninstallCleanupListener:
            //    pluginA's Room records AND `offline_downloads/<pluginA>/` directory must be deleted while pluginB survives!
            val betaBytes = "PLUGIN_BETA_AUDIO_PAYLOAD".toByteArray()
            cdnServer.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Length", betaBytes.size.toString())
                    .setBody(Buffer().write(betaBytes)),
            )
            val betaSong = Song(
                id = "beta_song_1",
                serverId = pluginB,
                title = "Beta Track",
                displayArtist = "Artist",
                suffix = "flac",
                sizeBytes = betaBytes.size.toLong(),
            )
            manager.enqueueSong(betaSong, OfflineDownloadQuality.ORIGINAL_LOSSLESS)
            awaitStatus(store, pluginB, betaSong.id, DownloadStatus.COMPLETED)
            val betaServerDir = storageDirs.serverDirFor(pluginB)
            val alphaServerDir = storageDirs.serverDirFor(pluginA)
            assertTrue(alphaServerDir.exists() && copiedOfflineFile.exists())
            assertTrue(betaServerDir.exists())

            manager.onPluginUninstalled("plugin_alpha", pluginA)

            assertFalse("Uninstalled plugin offline_downloads directory must be deleted", alphaServerDir.exists())
            assertFalse("Uninstalled plugin offline audio file must be deleted", copiedOfflineFile.exists())
            assertNull(store.getDownload(pluginA, cachedSong.id))
            assertNull(manager.resolveCompletedOfflineFile(pluginA, cachedSong.id))
            assertTrue("Other plugin's offline_downloads directory must remain intact", betaServerDir.exists())
            assertNotNull(store.getDownload(pluginB, betaSong.id))
        }
    }

    @Test
    fun `PodcastResumeTracker saves 30s checkpoints, pause, seek, transition, and completion with 0 music wakeups`() = runTest {
        val testDispatcher = UnconfinedTestDispatcher(testScheduler)
        val saved = CopyOnWriteArrayList<Pair<ServerId, EpisodeResumeProgress>>()
        val emitted = CopyOnWriteArrayList<PodcastResumeUpdate>()
        var wallNow = 1_780_000_000_000L

        val controller = object : PluginSnapshotStorageController {
            override suspend fun saveEpisodeResumeProgress(serverId: ServerId, progress: EpisodeResumeProgress) {
                saved += serverId to progress
            }
        }
        val tracker = PodcastResumeTracker(
            snapshotStorageController = controller,
            ioDispatcher = testDispatcher,
            checkpointIntervalMs = 30_000L,
            wallClockMs = { wallNow },
        )
        val collectorJob = backgroundScope.launch(testDispatcher) {
            tracker.updates.collect { emitted += it }
        }

        // 1. Regular Subsonic & Plugin music tracks trigger ZERO saves and ZERO update emissions.
        val subsonicMusic = Song(
            id = "sub_trk",
            serverId = ServerId("navidrome"),
            title = "Music",
            displayArtist = "Artist",
            durationMs = 200_000L,
        )
        val pluginMusic = Song(
            id = "plg_trk",
            serverId = pluginA,
            title = "Plugin Music",
            displayArtist = "Artist",
            durationMs = 200_000L,
            sourcePayloadJson = """{"id":"plg_trk"}""",
        )
        for (tick in 0..10) {
            tracker.onActivePlaybackTick("q_sub", subsonicMusic, tick * 15_000L, 200_000L, tick * 15_000L)
            tracker.onActivePlaybackTick("q_plg", pluginMusic, tick * 15_000L, 200_000L, tick * 15_000L)
        }
        tracker.onPauseOrStop("q_plg", pluginMusic, 90_000L, 200_000L, 160_000L)
        assertTrue("Music playback must produce 0 podcast resume writes", saved.isEmpty())
        assertTrue(emitted.isEmpty())

        // 2. Active podcast episode: ignores <= 5s intro, saves initial >5s checkpoint, then throttles strictly to 30s!
        val ep1 = Song(
            id = "ep_101",
            serverId = pluginA,
            title = "Episode 101",
            displayArtist = "Host",
            durationMs = 600_000L,
            sourcePayloadJson = """{"__weiloxMediaType":"podcast_episode","podcastId":"pod_7","episodeId":"101"}""",
        )
        val ep2 = ep1.copy(
            id = "ep_102",
            title = "Episode 102",
            sourcePayloadJson = """{"__weiloxMediaType":"podcast_episode","podcastId":"pod_7","episodeId":"102"}""",
        )

        tracker.onTrackTransition("q_ep1", ep1)
        // t = 3s (<= 5s min threshold): not saved yet
        tracker.onActivePlaybackTick("q_ep1", ep1, positionMs = 3_000L, durationMs = 600_000L, elapsedMs = 3_000L)
        assertEquals(0, saved.size)

        // t = 10s (> 5s): first active checkpoint saved
        wallNow += 10_000L
        tracker.onActivePlaybackTick("q_ep1", ep1, positionMs = 10_000L, durationMs = 600_000L, elapsedMs = 10_000L)
        assertEquals(1, saved.size)
        assertEquals(10_000L, saved.last().second.positionMs)
        assertFalse(saved.last().second.completed)

        // t = 20s and t = 35s (< 30s since last save at elapsed=10_000L): throttled!
        tracker.onActivePlaybackTick("q_ep1", ep1, positionMs = 20_000L, durationMs = 600_000L, elapsedMs = 20_000L)
        tracker.onActivePlaybackTick("q_ep1", ep1, positionMs = 35_000L, durationMs = 600_000L, elapsedMs = 35_000L)
        assertEquals(1, saved.size)

        // t = 40s (>= 30s since elapsed=10_000L): coarse 30s checkpoint saved!
        wallNow += 30_000L
        tracker.onActivePlaybackTick("q_ep1", ep1, positionMs = 40_000L, durationMs = 600_000L, elapsedMs = 40_000L)
        assertEquals(2, saved.size)
        assertEquals(40_000L, saved.last().second.positionMs)

        // User seeks to 120s -> persisted immediately
        wallNow += 2_000L
        tracker.onSeek("q_ep1", ep1, targetPositionMs = 120_000L, durationMs = 600_000L, elapsedMs = 42_000L)
        assertEquals(3, saved.size)
        assertEquals(120_000L, saved.last().second.positionMs)

        // Plays to 135s (< 30s since seek, so not yet checkpointed), then transitions to ep2 -> flushes ep1's 135s!
        tracker.onActivePlaybackTick("q_ep1", ep1, positionMs = 135_000L, durationMs = 600_000L, elapsedMs = 57_000L)
        assertEquals(3, saved.size)
        wallNow += 15_000L
        tracker.onTrackTransition("q_ep2", ep2)
        assertEquals(4, saved.size)
        assertEquals("ep_101", saved.last().second.episodeId)
        assertEquals(135_000L, saved.last().second.positionMs)

        // ep2 pauses at 45s -> saved immediately; crossing >= 95% (580s / 600s) marks completed = true!
        wallNow += 45_000L
        tracker.onPauseOrStop("q_ep2", ep2, positionMs = 45_000L, durationMs = 600_000L, elapsedMs = 102_000L)
        assertEquals(5, saved.size)
        assertEquals("ep_102", saved.last().second.episodeId)
        assertEquals(45_000L, saved.last().second.positionMs)
        assertFalse(saved.last().second.completed)

        wallNow += 5_000L
        tracker.onActivePlaybackTick("q_ep2", ep2, positionMs = 580_000L, durationMs = 600_000L, elapsedMs = 107_000L)
        assertEquals(6, saved.size)
        assertTrue(saved.last().second.completed)
        assertEquals(600_000L, saved.last().second.positionMs)
        assertEquals(6, emitted.size)

        collectorJob.cancel()
    }

    private suspend fun awaitStatus(
        store: InMemoryDownloadStore,
        serverId: ServerId,
        songId: String,
        expected: DownloadStatus,
    ) {
        repeat(80) {
            if (store.getDownload(serverId, songId)?.status == expected) return
            delay(25L)
        }
        assertEquals(expected, store.getDownload(serverId, songId)?.status)
    }

    private class InMemoryDownloadStore : OfflineDownloadStore {
        private val records = MutableStateFlow<Map<Pair<ServerId, String>, OfflineDownloadRecord>>(emptyMap())
        private val songs = ConcurrentHashMap<Pair<ServerId, String>, Song>()

        override fun observeAll(serverId: ServerId): Flow<ImmutableList<OfflineDownloadRecord>> =
            records.map { map -> map.values.filter { it.serverId == serverId }.toImmutableList() }

        override fun observeCompletedSongIds(serverId: ServerId): Flow<Set<String>> =
            records.map { map ->
                map.values
                    .filter { it.serverId == serverId && it.status == DownloadStatus.COMPLETED }
                    .mapTo(LinkedHashSet()) { it.songId }
            }

        override suspend fun getDownload(serverId: ServerId, songId: String): OfflineDownloadRecord? =
            records.value[serverId to songId]

        override suspend fun upsert(record: OfflineDownloadRecord) {
            records.update { it + ((record.serverId to record.songId) to record) }
        }

        override suspend fun updateProgress(
            serverId: ServerId,
            songId: String,
            bytesDownloaded: Long,
            totalBytes: Long,
            status: DownloadStatus,
        ) {
            records.update { map ->
                val cur = map[serverId to songId] ?: return@update map
                map + ((serverId to songId) to cur.copy(
                    bytesDownloaded = bytesDownloaded,
                    totalBytes = totalBytes,
                    status = status,
                ))
            }
        }

        override suspend fun markCompleted(
            serverId: ServerId,
            songId: String,
            localFilePath: String,
            totalBytes: Long,
            completedAtEpochMs: Long,
        ) {
            records.update { map ->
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

        override suspend fun markStatus(
            serverId: ServerId,
            songId: String,
            status: DownloadStatus,
            errorMessage: String?,
        ) {
            records.update { map ->
                val cur = map[serverId to songId] ?: return@update map
                map + ((serverId to songId) to cur.copy(status = status, errorMessage = errorMessage))
            }
        }

        override suspend fun delete(serverId: ServerId, songId: String) {
            records.update { it - (serverId to songId) }
        }

        override suspend fun deleteAll(serverId: ServerId) {
            records.update { map -> map.filterKeys { it.first != serverId } }
        }

        override suspend fun ensureSongStub(song: Song) {
            songs.putIfAbsent(song.serverId to song.id, song)
        }

        override suspend fun getSong(serverId: ServerId, songId: String): Song? = songs[serverId to songId]
    }

    private class FixedSettingsRepo(initial: PlaybackSettings) : PlaybackSettingsRepository {
        private val state = MutableStateFlow(initial)
        override val settings: Flow<PlaybackSettings> = state
        override suspend fun updateWifiProfile(profile: TranscodeProfile) = Unit
        override suspend fun updateCellularProfile(profile: TranscodeProfile) = Unit
        override suspend fun updateReplayGainMode(mode: com.amplayer.navidrome.core.model.ReplayGainMode) = Unit
        override suspend fun updateReplayGainPreAmpDb(preAmpDb: Double) = Unit
        override suspend fun updateCrossfadeDurationSec(seconds: Int) = Unit
        override suspend fun updateCacheSizeLimitMb(limitMb: Int) = Unit
        override suspend fun updateOfflineMode(enabled: Boolean) = Unit
        override suspend fun updateWifiOnlyDownloads(wifiOnly: Boolean) = Unit
        override suspend fun updateOfflineDownloadQuality(quality: OfflineDownloadQuality) = Unit
        override suspend fun updatePlaybackSpeed(speed: Float) = Unit
        override suspend fun updateLockPitch(lockPitch: Boolean) = Unit
        override suspend fun updateStatusBarLyricsEnabled(enabled: Boolean) = Unit
        override suspend fun updateSettings(transform: (PlaybackSettings) -> PlaybackSettings) {
            state.update(transform)
        }
    }

    private object AlwaysOnlineUnmeteredPolicy : NetworkStreamPolicy {
        override val isMetered: StateFlow<Boolean> = MutableStateFlow(false)
        override val hasNetwork: StateFlow<Boolean> = MutableStateFlow(true)
        override fun currentProfile(settings: PlaybackSettings): TranscodeProfile = settings.wifiProfile
    }

    private object StubCoverArtUrlProvider : CoverArtUrlProvider {
        override suspend fun buildCoverArtUrl(serverId: ServerId, coverArtId: String, sizePx: Int?): String? = null
        override suspend fun buildStreamUrl(
            serverId: ServerId,
            songId: String,
            transcodeProfile: TranscodeProfile,
            timeOffsetSec: Int?,
            estimateContentLength: Boolean,
        ): String? = null
    }

    private class SingleFileSimpleCache(private val dir: File) : Cache {
        private val files = ConcurrentHashMap<String, File>()
        private val lengths = ConcurrentHashMap<String, Long>()

        fun putCompleteEntry(key: String, bytes: ByteArray) {
            val file = File(dir, "${key.hashCode()}.span").apply { writeBytes(bytes) }
            files[key] = file
            lengths[key] = bytes.size.toLong()
        }

        fun createCacheOnlyDataSourceFactory(): DataSource.Factory = DataSource.Factory {
            object : BaseDataSource(false) {
                private var data: ByteArray? = null
                private var offset = 0
                private var currentUri: Uri? = null

                override fun open(dataSpec: DataSpec): Long {
                    currentUri = dataSpec.uri
                    val key = requireNotNull(dataSpec.key) { "Missing cache key" }
                    val file = files[key] ?: throw java.io.IOException("Cache miss for $key")
                    val bytes = file.readBytes()
                    data = bytes
                    offset = dataSpec.position.toInt().coerceAtLeast(0)
                    return (bytes.size - offset).toLong()
                }

                override fun read(buffer: ByteArray, readOffset: Int, length: Int): Int {
                    val bytes = data ?: return C.RESULT_END_OF_INPUT
                    if (offset >= bytes.size) return C.RESULT_END_OF_INPUT
                    val toCopy = minOf(length, bytes.size - offset)
                    System.arraycopy(bytes, offset, buffer, readOffset, toCopy)
                    offset += toCopy
                    return toCopy
                }

                override fun getUri(): Uri? = currentUri

                override fun close() {
                    data = null
                    currentUri = null
                }
            }
        }

        override fun getUid(): Long = 1L
        override fun release() = Unit
        override fun addListener(key: String, listener: Cache.Listener): NavigableSet<CacheSpan> = TreeSet()
        override fun removeListener(key: String, listener: Cache.Listener) = Unit
        override fun getCachedSpans(key: String): NavigableSet<CacheSpan> {
            val f = files[key] ?: return TreeSet()
            return TreeSet<CacheSpan>().apply { add(CacheSpan(key, 0L, f.length(), 1L, f)) }
        }
        override fun getKeys(): MutableSet<String> = files.keys.toMutableSet()
        override fun getCacheSpace(): Long = lengths.values.sum()
        override fun startReadWrite(key: String, position: Long, length: Long): CacheSpan {
            val f = files[key]
            return if (f != null && position < f.length()) {
                CacheSpan(key, position, f.length() - position, 1L, f)
            } else {
                CacheSpan(key, position, C.LENGTH_UNSET.toLong(), C.TIME_UNSET, null)
            }
        }
        override fun startReadWriteNonBlocking(key: String, position: Long, length: Long): CacheSpan? =
            startReadWrite(key, position, length)
        override fun startFile(key: String, position: Long, length: Long): File = File(dir, "tmp")
        override fun commitFile(file: File, length: Long) = Unit
        override fun releaseHoleSpan(holeSpan: CacheSpan) = Unit
        override fun removeResource(key: String) {
            lengths.remove(key)
            files.remove(key)?.delete()
        }
        override fun removeSpan(span: CacheSpan) = Unit
        override fun isCached(key: String, position: Long, length: Long): Boolean {
            val total = lengths[key] ?: return false
            return position >= 0L && position + length <= total
        }
        override fun getCachedLength(key: String, position: Long, length: Long): Long {
            val total = lengths[key] ?: return -length
            return if (position < total) minOf(length, total - position) else -length
        }
        override fun getCachedBytes(key: String, position: Long, length: Long): Long {
            val total = lengths[key] ?: return 0L
            return if (position < total) minOf(length, total - position) else 0L
        }
        override fun applyContentMetadataMutations(key: String, mutations: ContentMetadataMutations) = Unit
        override fun getContentMetadata(key: String): ContentMetadata {
            val len = lengths[key] ?: return DefaultContentMetadata.EMPTY
            return DefaultContentMetadata.EMPTY.copyWithMutationsApplied(
                ContentMetadataMutations.setContentLength(ContentMetadataMutations(), len),
            )
        }
    }
}
