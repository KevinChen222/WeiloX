package com.amplayer.navidrome.core.playback.download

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
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.playback.cache.AudioCacheKeyFactory
import com.amplayer.navidrome.core.playback.cache.PlaybackStreamRequest
import com.amplayer.navidrome.core.playback.cache.PlaybackStreamUri
import com.amplayer.navidrome.core.source.AudioQualityTier
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.NavigableSet
import java.util.TreeSet

@UnstableApi
class OfflineRoutingTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun routingPriority_prefersLocalOfflineFileOverCacheAndNetwork() {
        assertEquals(
            AudioRouteTarget.LOCAL_OFFLINE_FILE,
            UnifiedAudioDataSourceFactory.resolveRouteTarget(
                hasLocalOfflineFile = true,
                isOfflineMode = false,
                isOffsetStream = false,
                isStreamCacheEnabled = true,
            ),
        )
        assertEquals(
            AudioRouteTarget.LOCAL_OFFLINE_FILE,
            UnifiedAudioDataSourceFactory.resolveRouteTarget(
                hasLocalOfflineFile = true,
                isOfflineMode = true,
                isOffsetStream = false,
                isStreamCacheEnabled = false,
            ),
        )
        assertEquals(
            AudioRouteTarget.STREAM_CACHE_ONLY_OFFLINE,
            UnifiedAudioDataSourceFactory.resolveRouteTarget(
                hasLocalOfflineFile = false,
                isOfflineMode = true,
                isOffsetStream = false,
                isStreamCacheEnabled = true,
            ),
        )
        assertEquals(
            AudioRouteTarget.STREAM_CACHE_WITH_NETWORK,
            UnifiedAudioDataSourceFactory.resolveRouteTarget(
                hasLocalOfflineFile = false,
                isOfflineMode = false,
                isOffsetStream = false,
                isStreamCacheEnabled = true,
            ),
        )
        assertEquals(
            AudioRouteTarget.DIRECT_NETWORK,
            UnifiedAudioDataSourceFactory.resolveRouteTarget(
                hasLocalOfflineFile = false,
                isOfflineMode = false,
                isOffsetStream = false,
                isStreamCacheEnabled = false,
            ),
        )
    }

    @Test
    fun offsetNeverUsesFullTrackFileOrCache() {
        val file = tempFolder.newFile("download.flac").apply { writeText("full track") }
        var offline = false
        val factory = UnifiedAudioDataSourceFactory(
            simpleCache = EmptyInMemoryCache(),
            remoteUpstreamFactory = DataSource.Factory { error("Route planning must not open upstream") },
            offlineFileLookup = { _, _ -> file },
            isOfflineMode = { offline },
        )
        val full = PlaybackStreamRequest(ServerId("srv-1"), "track", TranscodeProfile.CellularDefault)
        val offset = PlaybackStreamUri.encode(full.copy(timeOffsetSec = 40))
        assertEquals(AudioRouteTarget.DIRECT_NETWORK, factory.resolvePlan(offset).target)
        offline = true
        assertEquals(AudioRouteTarget.OFFLINE_OFFSET_UNAVAILABLE, factory.resolvePlan(offset).target)
        assertNull(factory.resolvePlan(offset).localFile)
        assertEquals(AudioRouteTarget.LOCAL_OFFLINE_FILE, factory.resolvePlan(PlaybackStreamUri.encode(full)).target)
    }

    @Test
    fun offlineModeRoutesUncachedTrackToCacheOnlyWithZeroNetworkProbes() {
        var upstreamOpenCount = 0
        val countingUpstream = DataSource.Factory {
            object : BaseDataSource(true) {
                override fun open(dataSpec: DataSpec): Long {
                    upstreamOpenCount++
                    return 0L
                }
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int = C.RESULT_END_OF_INPUT
                override fun getUri(): Uri? = null
                override fun close() = Unit
            }
        }

        val factory = UnifiedAudioDataSourceFactory(
            simpleCache = EmptyInMemoryCache(),
            remoteUpstreamFactory = countingUpstream,
            offlineFileLookup = { _, _ -> null },
            isOfflineMode = { true },
            isStreamCacheEnabled = { true },
        )

        val request = PlaybackStreamRequest(
            serverId = ServerId("srv-1"),
            songId = "song-uncached",
            transcodeProfile = TranscodeProfile.WiFiDefault,
        )
        val plan = factory.resolvePlan(PlaybackStreamUri.encode(request))

        assertEquals(AudioRouteTarget.STREAM_CACHE_ONLY_OFFLINE, plan.target)
        assertNull(plan.localFile)
        assertEquals("song-uncached", plan.songId)
        assertEquals("Offline mode must perform 0 network probes", 0, upstreamOpenCount)
    }

    @Test
    fun localOfflineFile_resolvesDirectLocalFileWithZeroNetworkCalls() {
        val offlineDir = tempFolder.newFolder("offline_downloads")
        val streamDir = tempFolder.newFolder("audio_stream_cache")
        val dirs = OfflineStorageDirs(offlineDir, streamDir)
        val songFile = dirs.targetFileFor(ServerId("srv-1"), "song-42", "flac")
        val payload = "FLAC_LOCAL_OFFLINE_AUDIO_BYTES".toByteArray()
        songFile.writeBytes(payload)

        var upstreamOpenCount = 0
        val countingUpstream = DataSource.Factory {
            object : BaseDataSource(true) {
                override fun open(dataSpec: DataSpec): Long {
                    upstreamOpenCount++
                    return 0L
                }
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int = C.RESULT_END_OF_INPUT
                override fun getUri(): Uri? = null
                override fun close() = Unit
            }
        }

        val factory = UnifiedAudioDataSourceFactory(
            simpleCache = EmptyInMemoryCache(),
            remoteUpstreamFactory = countingUpstream,
            offlineFileLookup = { serverId, songId ->
                if (serverId.value == "srv-1" && songId == "song-42") songFile else null
            },
            isOfflineMode = { true },
        )

        val request = PlaybackStreamRequest(
            serverId = ServerId("srv-1"),
            songId = "song-42",
        )
        val plan = factory.resolvePlan(PlaybackStreamUri.encode(request))

        assertEquals(AudioRouteTarget.LOCAL_OFFLINE_FILE, plan.target)
        assertEquals(songFile.absolutePath, plan.localFile?.absolutePath)
        assertArrayEquals(payload, plan.localFile!!.readBytes())
        assertEquals("Local offline playback must never hit network", 0, upstreamOpenCount)
    }

    @Test
    fun originalQualityUsesTheSelectedOfflineFileOrTheActualRequest() {
        val serverId = ServerId("srv-1")
        val file = tempFolder.newFile("song.opus").apply { writeBytes(byteArrayOf(1)) }
        val upstream = DataSource.Factory { error("Resolving the route performs no network I/O") }
        val factory = UnifiedAudioDataSourceFactory(
            simpleCache = EmptyInMemoryCache(),
            remoteUpstreamFactory = upstream,
            offlineFileLookup = { _, songId -> file.takeIf { songId != "remote-only" } },
            isOfflineMode = { false },
            offlineFileIsOriginal = { _, songId, routedFile ->
                assertEquals(file, routedFile)
                when (songId) {
                    "download-original" -> true
                    "download-transcoded" -> false
                    else -> null
                }
            },
        )
        fun plan(songId: String, profile: TranscodeProfile) = factory.resolvePlan(
            PlaybackStreamUri.encode(PlaybackStreamRequest(serverId, songId, profile)),
        )

        assertEquals(true, plan("download-original", TranscodeProfile.DataSaver).isSourceOriginal)
        assertEquals(false, plan("download-transcoded", TranscodeProfile.WiFiDefault).isSourceOriginal)
        assertNull(plan("download-unknown", TranscodeProfile.WiFiDefault).isSourceOriginal)
        assertEquals(true, plan("remote-only", TranscodeProfile.WiFiDefault).isSourceOriginal)
        assertEquals(false, plan("remote-only", TranscodeProfile.DataSaver).isSourceOriginal)
    }

    @Test
    fun localContentAndFileUris_routeDirectlyWithoutNetwork() {
        val localFile = tempFolder.newFile("track.flac").apply {
            writeBytes("LOCAL_FLAC".toByteArray())
        }
        val factory = UnifiedAudioDataSourceFactory(
            simpleCache = EmptyInMemoryCache(),
            remoteUpstreamFactory = DataSource.Factory {
                throw AssertionError("Network upstream must not be invoked for local URIs")
            },
            offlineFileLookup = { _, _ -> null },
            isOfflineMode = { false },
        )

        val contentUri = "content://com.android.externalstorage.documents/document/primary%3AMusic%2Ftrack.flac"
        val contentPlan = factory.resolvePlan(contentUri)
        assertEquals(AudioRouteTarget.LOCAL_CONTENT_URI, contentPlan.target)
        assertEquals(contentUri, contentPlan.localUri)

        val fileUri = localFile.toURI().toString()
        val filePlan = factory.resolvePlan(fileUri)
        assertEquals(AudioRouteTarget.LOCAL_OFFLINE_FILE, filePlan.target)
        assertEquals(localFile.absolutePath, filePlan.localFile?.absolutePath)
        assertEquals(fileUri, filePlan.localUri)
    }

    @Test
    fun streamCacheClear_neverDeletesPermanentOfflineDownloads() = runTest {
        val offlineDir = tempFolder.newFolder("offline_downloads")
        val streamDir = tempFolder.newFolder("audio_stream_cache")
        val dirs = OfflineStorageDirs(offlineDir, streamDir)

        val offlineTrack = dirs.targetFileFor(ServerId("srv-1"), "song-perm", "flac")
        offlineTrack.writeBytes(ByteArray(4096) { 7 })

        val cache = EmptyInMemoryCache(initialKeys = mutableSetOf("audio:srv-1:temp:raw"))
        val evictor = DynamicLruCacheEvictor(512L * 1024L * 1024L)
        val controller = StreamCacheController(cache, evictor, dirs)

        assertEquals(4096L, controller.getOfflineDownloadsUsedBytes())
        controller.clearStreamCache()

        assertTrue("Stream cache keys must be cleared", cache.keys.isEmpty())
        assertTrue("Permanent offline download file must remain intact", offlineTrack.exists())
        assertEquals(4096L, offlineTrack.length())

        controller.updateQuotaMb(0)
        assertFalse(controller.isStreamCacheEnabled)
        assertTrue("Quota=0 must never affect permanent offline downloads", offlineTrack.exists())
    }

    @Test
    fun streamCacheController_reportsPerSourceUsageAndClearsSingleServerWithoutTouchingOthersOrDownloads() = runTest {
        val offlineDir = tempFolder.newFolder("offline_downloads_ps")
        val streamDir = tempFolder.newFolder("audio_stream_cache_ps")
        val dirs = OfflineStorageDirs(offlineDir, streamDir)

        val srvNas = ServerId("srv-nas")
        val srvNas2 = ServerId("srv-nas-2")
        val pluginAlpha = ServerId.forPlugin("alpha")
        val pluginAlphaExtra = ServerId.forPlugin("alpha-extra")
        val pluginBeta = ServerId.forPlugin("beta")

        // Verify ServerId extraction handles Subsonic, plugin:<id>, colon-containing songIds, and local:<id>.
        val keyNas1 = AudioCacheKeyFactory.createKey(srvNas, "s1", TranscodeProfile.WiFiDefault)
        val keyNas2 = AudioCacheKeyFactory.createKey(srvNas2, "s2", TranscodeProfile.WiFiDefault)
        val keyAlpha1 = AudioCacheKeyFactory.createKey(pluginAlpha, "trk-1", TranscodeProfile.WiFiDefault, AudioQualityTier.HI_RES)
        val keyAlpha2 = AudioCacheKeyFactory.createKey(pluginAlpha, "ns:colon:trk-2", TranscodeProfile.WiFiDefault, AudioQualityTier.LOSSLESS)
        val keyAlphaExtra = AudioCacheKeyFactory.createKey(pluginAlphaExtra, "trk-3", TranscodeProfile.WiFiDefault, AudioQualityTier.HIGH)
        val keyBeta = AudioCacheKeyFactory.createKey(pluginBeta, "trk-4", TranscodeProfile.WiFiDefault, AudioQualityTier.STANDARD)

        assertEquals(srvNas, AudioCacheKeyFactory.extractServerId(keyNas1))
        assertEquals(srvNas2, AudioCacheKeyFactory.extractServerId(keyNas2))
        assertEquals(pluginAlpha, AudioCacheKeyFactory.extractServerId(keyAlpha1))
        assertEquals(pluginAlpha, AudioCacheKeyFactory.extractServerId(keyAlpha2))
        assertEquals(pluginAlphaExtra, AudioCacheKeyFactory.extractServerId(keyAlphaExtra))
        assertEquals(pluginBeta, AudioCacheKeyFactory.extractServerId(keyBeta))
        assertEquals(ServerId("local:root1"), AudioCacheKeyFactory.extractServerId("audio:local:root1:song-9:raw:0"))
        assertNull(AudioCacheKeyFactory.extractServerId("audio:plugin:"))
        assertNull(AudioCacheKeyFactory.extractServerId("other:srv-nas:s1"))

        val offlinePluginAlphaTrack = dirs.targetFileFor(pluginAlpha, "trk-1", "flac")
        offlinePluginAlphaTrack.writeBytes(ByteArray(8192) { 3 })

        val cache = SpanBackedMemoryCache(
            tempFolder.newFolder("span_cache_files"),
            initialEntries = linkedMapOf(
                keyNas1 to 10_000L,
                keyNas2 to 5_000L,
                keyAlpha1 to 20_000L,
                keyAlpha2 to 12_000L,
                keyAlphaExtra to 7_000L,
                keyBeta to 9_000L,
            ),
        )
        val controller = StreamCacheController(cache, DynamicLruCacheEvictor(512L * 1024L * 1024L), dirs)

        val usageBefore = controller.getStreamCacheUsageByServer()
        assertEquals(10_000L, usageBefore[srvNas])
        assertEquals(5_000L, usageBefore[srvNas2])
        assertEquals(32_000L, usageBefore[pluginAlpha])
        assertEquals(7_000L, usageBefore[pluginAlphaExtra])
        assertEquals(9_000L, usageBefore[pluginBeta])
        assertEquals(63_000L, usageBefore.values.sum())

        // Clear ONLY plugin:alpha -> must NOT touch plugin:alpha-extra, plugin:beta, Subsonic, or offline downloads!
        val freed = controller.clearStreamCacheForServer(pluginAlpha)
        assertEquals(32_000L, freed)

        val usageAfter = controller.getStreamCacheUsageByServer()
        assertFalse(usageAfter.containsKey(pluginAlpha))
        assertEquals(10_000L, usageAfter[srvNas])
        assertEquals(5_000L, usageAfter[srvNas2])
        assertEquals(7_000L, usageAfter[pluginAlphaExtra])
        assertEquals(9_000L, usageAfter[pluginBeta])
        assertTrue("Permanent offline download for plugin:alpha must remain intact", offlinePluginAlphaTrack.exists())
        assertEquals(8192L, offlinePluginAlphaTrack.length())
    }

    private class SpanBackedMemoryCache(
        private val dir: File,
        initialEntries: Map<String, Long>,
    ) : Cache {
        private val lengths = LinkedHashMap(initialEntries)
        private val backingFile = File(dir, "span.bin").apply { writeBytes(ByteArray(1)) }

        override fun getUid(): Long = 1L
        override fun release() = Unit
        override fun addListener(key: String, listener: Cache.Listener): NavigableSet<CacheSpan> = TreeSet()
        override fun removeListener(key: String, listener: Cache.Listener) = Unit
        override fun getCachedSpans(key: String): NavigableSet<CacheSpan> {
            val len = lengths[key] ?: return TreeSet()
            return TreeSet<CacheSpan>().apply {
                add(CacheSpan(key, 0L, len, 1L, backingFile))
            }
        }
        override fun getKeys(): MutableSet<String> = lengths.keys.toMutableSet()
        override fun getCacheSpace(): Long = lengths.values.sum()
        override fun startReadWrite(key: String, position: Long, length: Long): CacheSpan =
            throw UnsupportedOperationException()
        override fun startReadWriteNonBlocking(key: String, position: Long, length: Long): CacheSpan? = null
        override fun startFile(key: String, position: Long, length: Long): File =
            throw UnsupportedOperationException()
        override fun commitFile(file: File, length: Long) = Unit
        override fun releaseHoleSpan(holeSpan: CacheSpan) = Unit
        override fun removeResource(key: String) {
            lengths.remove(key)
        }
        override fun removeSpan(span: CacheSpan) = Unit
        override fun isCached(key: String, position: Long, length: Long): Boolean =
            (lengths[key] ?: 0L) >= position + length
        override fun getCachedLength(key: String, position: Long, length: Long): Long {
            val len = lengths[key] ?: return -length
            return if (position < len) minOf(length, len - position) else -length
        }
        override fun getCachedBytes(key: String, position: Long, length: Long): Long {
            val len = lengths[key] ?: return 0L
            return if (position < len) minOf(length, len - position) else 0L
        }
        override fun applyContentMetadataMutations(key: String, mutations: ContentMetadataMutations) = Unit
        override fun getContentMetadata(key: String): ContentMetadata = DefaultContentMetadata.EMPTY
    }

    private class EmptyInMemoryCache(
        private val initialKeys: MutableSet<String> = mutableSetOf(),
    ) : Cache {
        override fun getUid(): Long = 1L
        override fun release() = Unit
        override fun addListener(key: String, listener: Cache.Listener): NavigableSet<CacheSpan> = TreeSet()
        override fun removeListener(key: String, listener: Cache.Listener) = Unit
        override fun getCachedSpans(key: String): NavigableSet<CacheSpan> = TreeSet()
        override fun getKeys(): MutableSet<String> = initialKeys
        override fun getCacheSpace(): Long = 0L
        override fun startReadWrite(key: String, position: Long, length: Long): CacheSpan =
            throw UnsupportedOperationException()
        override fun startReadWriteNonBlocking(key: String, position: Long, length: Long): CacheSpan? = null
        override fun startFile(key: String, position: Long, length: Long): File =
            throw UnsupportedOperationException()
        override fun commitFile(file: File, length: Long) = Unit
        override fun releaseHoleSpan(holeSpan: CacheSpan) = Unit
        override fun removeResource(key: String) {
            initialKeys.remove(key)
        }
        override fun removeSpan(span: CacheSpan) = Unit
        override fun isCached(key: String, position: Long, length: Long): Boolean = false
        override fun getCachedLength(key: String, position: Long, length: Long): Long = -length
        override fun getCachedBytes(key: String, position: Long, length: Long): Long = 0L
        override fun applyContentMetadataMutations(key: String, mutations: ContentMetadataMutations) = Unit
        override fun getContentMetadata(key: String): ContentMetadata = DefaultContentMetadata.EMPTY
    }
}
