package com.amplayer.navidrome.core.playback.cache

import android.net.TestStringUri
import android.net.Uri
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheSpan
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.cache.DefaultContentMetadata
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.drm.DrmSessionManager
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.network.PluginOkHttpClientFactory
import com.amplayer.navidrome.core.playback.DataStorePlaybackSettingsRepository
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.playback.download.DynamicLruCacheEvictor
import com.amplayer.navidrome.core.playback.stream.DrmKeySessionMetadataStore
import com.amplayer.navidrome.core.playback.stream.PluginAdaptiveMediaSource
import com.amplayer.navidrome.core.playback.stream.PluginDirectSegmentDataSource
import com.amplayer.navidrome.core.playback.stream.PluginMediaDrmCallback
import com.amplayer.navidrome.core.playback.stream.drm.DrmSessionDiagnosticTracker
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.PluginAccountInfo
import com.amplayer.navidrome.core.source.PluginAuthState
import com.amplayer.navidrome.core.source.PluginDrmConfig
import com.amplayer.navidrome.core.source.PluginDrmScheme
import com.amplayer.navidrome.core.source.PluginNetworkPolicy
import com.amplayer.navidrome.core.source.PluginOutboundUrlGuard
import com.amplayer.navidrome.core.source.ResolvedStreamMedia
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.core.source.StreamCachePolicy
import com.amplayer.navidrome.core.source.StreamMediaFormat
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Base64
import java.util.Collections
import java.util.NavigableSet
import java.util.TreeSet
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
@UnstableApi
class EncryptedHlsSegmentCacheAndDrmPrewarmTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val appleServerId = ServerId.forPlugin("applemusic@main")
    private val otherServerId = ServerId.forPlugin("otherdrm@main")

    @Test
    fun encryptedSegmentCache_preservesCiphertextByteForByteNeverCachesManifestsAndHitsAcrossRotatedTokens() = runBlocking {
        val encryptedInitBytes = ByteArray(1024) { ((it * 37 + 13) and 0xFF).toByte() }
        val encryptedSeg1Bytes = ByteArray(4096) { ((it * 73 + 5) and 0xFF).toByte() }
        val playlistBody = """
            #EXTM3U
            #EXT-X-VERSION:7
            #EXT-X-TARGETDURATION:6
            #EXT-X-MAP:URI="init.mp4?sig=token_v1"
            #EXTINF:6.0,
            seg_1.m4s?sig=token_v1
        """.trimIndent()

        val requestedPaths = Collections.synchronizedList(mutableListOf<String>())
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                requestedPaths += path
                return when {
                    path.startsWith("/hls/media.m3u8") ->
                        MockResponse().setResponseCode(200)
                            .setHeader("Content-Type", "application/vnd.apple.mpegurl")
                            .setBody(playlistBody)
                    path.startsWith("/hls/extensionless_manifest") ->
                        MockResponse().setResponseCode(200)
                            .setHeader("Content-Type", "application/vnd.apple.mpegurl")
                            .setBody(playlistBody)
                    path.startsWith("/hls/sniffed_manifest") ->
                        MockResponse().setResponseCode(200)
                            .setHeader("Content-Type", "application/octet-stream")
                            .setBody(playlistBody)
                    path.startsWith("/hls/init.mp4") ->
                        MockResponse().setResponseCode(200)
                            .setHeader("Content-Type", "audio/mp4")
                            .setBody(Buffer().write(encryptedInitBytes))
                    path.startsWith("/hls/seg_1.m4s") ->
                        MockResponse().setResponseCode(200)
                            .setHeader("Content-Type", "audio/mp4")
                            .setBody(Buffer().write(encryptedSeg1Bytes))
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()

        try {
            val cacheDir = tempFolder.newFolder("encrypted_segment_cache")
            val offlineDir = tempFolder.newFolder("offline_downloads")
            val audioStreamDir = tempFolder.newFolder("audio_stream_cache")
            val diskCache = DiskBackedTestCache(cacheDir)
            val evictor = DynamicLruCacheEvictor(512L * 1024L * 1024L)
            val scopeA = EncryptedHlsSegmentCacheKeyFactory.computeAccountScopeHash(true, "acct-alpha")
            val controller = EncryptedSegmentCacheController(
                cache = diskCache,
                evictor = evictor,
                cacheDir = cacheDir,
                accountScopeProvider = { scopeA },
                forbiddenDirs = listOf(offlineDir, audioStreamDir),
            )
            val client = createGuardedClient()
            val keyFactory = EncryptedHlsSegmentCacheKeyFactory(
                serverId = appleServerId,
                accountScopeHash = scopeA,
                songId = "song-9001",
                qualityTier = AudioQualityTier.LOSSLESS,
            )

            fun newDataSource(): DataSource {
                val okHttpDs = OkHttpDataSource.Factory(Call.Factory { client.newCall(it) }).createDataSource()
                val jvmSafeUpstream = JvmSafeUriDataSource(okHttpDs)
                val direct = PluginDirectSegmentDataSource(
                    delegate = jvmSafeUpstream,
                    serverId = appleServerId,
                    manifestOrigin = "http://127.0.0.1:${server.port}",
                    resolvedHeaders = emptyMap(),
                    streamFormat = StreamMediaFormat.HLS,
                    songId = "song-9001",
                    qualityTier = AudioQualityTier.LOSSLESS,
                )
                return EncryptedSegmentCacheDataSource(
                    controller = controller,
                    keyFactory = keyFactory,
                    directDataSource = direct,
                    isDirectMemoryHit = { direct.isServingMemoryHit },
                    cacheOnlyDataSourceFactory = DataSource.Factory { DiskBackedCacheReadDataSource(diskCache) },
                )
            }

            // 1. Fetch .m3u8, extensionless playlist (Content-Type), and binary-typed #EXTM3U playlist -> ZERO disk writes!
            val m3u8Url = "http://127.0.0.1:${server.port}/hls/media.m3u8?accessKey=secret_1"
            assertEquals(playlistBody, String(readAll(newDataSource(), DataSpec(TestStringUri(m3u8Url))), Charsets.UTF_8))
            val extlessUrl = "http://127.0.0.1:${server.port}/hls/extensionless_manifest?tok=1"
            assertEquals(playlistBody, String(readAll(newDataSource(), DataSpec(TestStringUri(extlessUrl))), Charsets.UTF_8))
            val sniffedUrl = "http://127.0.0.1:${server.port}/hls/sniffed_manifest?tok=1"
            assertEquals(playlistBody, String(readAll(newDataSource(), DataSpec(TestStringUri(sniffedUrl))), Charsets.UTF_8))
            assertTrue("Manifest playlists must NEVER be stored in encrypted segment cache", diskCache.keys.isEmpty())
            assertEquals("No playlist files may exist on disk", 0, cacheDir.listFiles().orEmpty().size)

            // 2. Fetch encrypted init + seg1 with expiring token v1 -> persisted verbatim as raw ciphertext on disk!
            val initV1 = "http://127.0.0.1:${server.port}/hls/init.mp4?accessKey=expiring_v1&sig=aaa"
            val seg1V1 = "http://127.0.0.1:${server.port}/hls/seg_1.m4s?accessKey=expiring_v1&sig=bbb"
            assertArrayEquals(encryptedInitBytes, readAll(newDataSource(), DataSpec(TestStringUri(initV1))))
            assertArrayEquals(encryptedSeg1Bytes, readAll(newDataSource(), DataSpec(TestStringUri(seg1V1))))
            assertEquals(2, diskCache.keys.size)

            val initKey = keyFactory.buildSegmentCacheKeyOrNull(DataSpec(TestStringUri(initV1)))!!
            val seg1Key = keyFactory.buildSegmentCacheKeyOrNull(DataSpec(TestStringUri(seg1V1)))!!
            assertArrayEquals(
                "Cached init file on disk must be byte-for-byte identical to CDN ciphertext",
                encryptedInitBytes,
                diskCache.readDiskFileBytes(initKey),
            )
            assertArrayEquals(
                "Cached segment file on disk must be byte-for-byte identical to CDN ciphertext",
                encryptedSeg1Bytes,
                diskCache.readDiskFileBytes(seg1Key),
            )
            assertEquals(0, offlineDir.listFiles().orEmpty().size)
            assertEquals(0, audioStreamDir.listFiles().orEmpty().size)

            // 3. Replay with COMPLETELY DIFFERENT CDN query tokens -> .m3u8 MUST re-fetch, segments MUST hit disk with 0 HTTP!
            val requestsBeforeReplay = requestedPaths.size
            val m3u8V2 = "http://127.0.0.1:${server.port}/hls/media.m3u8?accessKey=secret_2"
            val initV2 = "http://127.0.0.1:${server.port}/hls/init.mp4?accessKey=expiring_v2&sig=zzz"
            val seg1V2 = "http://127.0.0.1:${server.port}/hls/seg_1.m4s?accessKey=expiring_v2&sig=yyy"
            assertEquals(playlistBody, String(readAll(newDataSource(), DataSpec(TestStringUri(m3u8V2))), Charsets.UTF_8))
            assertArrayEquals(encryptedInitBytes, readAll(newDataSource(), DataSpec(TestStringUri(initV2))))
            assertArrayEquals(encryptedSeg1Bytes, readAll(newDataSource(), DataSpec(TestStringUri(seg1V2))))

            val replayRequests = requestedPaths.drop(requestsBeforeReplay)
            assertEquals("Only fresh .m3u8 manifest should hit network on replay", 1, replayRequests.size)
            assertTrue(replayRequests.single().startsWith("/hls/media.m3u8"))

            val stats = controller.stats()
            assertEquals(2L, stats.hitCount)
            assertEquals(2L, stats.missCount)
            assertTrue(stats.bypassCount >= 4L)
            assertEquals((encryptedInitBytes.size + encryptedSeg1Bytes.size).toLong(), stats.bytesUsed)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun encryptedSegmentCache_cachesAndServesDistinctByteRangeSlicesFromSameUrlAcrossTokenRotation() = runBlocking {
        val fullCiphertext = ByteArray(4096) { ((it * 19 + 7) and 0xFF).toByte() }
        val httpHits = AtomicInteger(0)
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                httpHits.incrementAndGet()
                val rangeHeader = request.getHeader("Range") ?: return MockResponse().setResponseCode(200)
                    .setBody(Buffer().write(fullCiphertext))
                val match = Regex("bytes=(\\d+)-(\\d+)").matchEntire(rangeHeader)
                    ?: return MockResponse().setResponseCode(416)
                val start = match.groupValues[1].toInt()
                val endInclusive = match.groupValues[2].toInt()
                val slice = fullCiphertext.copyOfRange(start, endInclusive + 1)
                return MockResponse()
                    .setResponseCode(206)
                    .setHeader("Content-Type", "audio/mp4")
                    .setHeader("Content-Range", "bytes $start-$endInclusive/${fullCiphertext.size}")
                    .setBody(Buffer().write(slice))
            }
        }
        server.start()
        try {
            val cacheDir = tempFolder.newFolder("byterange_enc_cache")
            val diskCache = DiskBackedTestCache(cacheDir)
            val scopeHash = EncryptedHlsSegmentCacheKeyFactory.computeAccountScopeHash(true, "acct-br")
            val controller = EncryptedSegmentCacheController(
                cache = diskCache,
                evictor = DynamicLruCacheEvictor(64L * 1024L * 1024L),
                cacheDir = cacheDir,
                accountScopeProvider = { scopeHash },
            )
            val client = createGuardedClient()
            val keyFactory = EncryptedHlsSegmentCacheKeyFactory(
                serverId = appleServerId,
                accountScopeHash = scopeHash,
                songId = "br-song",
                qualityTier = AudioQualityTier.LOSSLESS,
            )
            fun newDs(): DataSource {
                val direct = PluginDirectSegmentDataSource(
                    delegate = JvmSafeUriDataSource(OkHttpDataSource.Factory(Call.Factory { client.newCall(it) }).createDataSource()),
                    serverId = appleServerId,
                    manifestOrigin = "http://127.0.0.1:${server.port}",
                    resolvedHeaders = emptyMap(),
                    streamFormat = StreamMediaFormat.HLS,
                    songId = "br-song",
                    qualityTier = AudioQualityTier.LOSSLESS,
                )
                return EncryptedSegmentCacheDataSource(
                    controller = controller,
                    keyFactory = keyFactory,
                    directDataSource = direct,
                    isDirectMemoryHit = { direct.isServingMemoryHit },
                    cacheOnlyDataSourceFactory = DataSource.Factory { DiskBackedCacheReadDataSource(diskCache) },
                )
            }

            val urlV1 = "http://127.0.0.1:${server.port}/hls/track.m4s?sig=old"
            val urlV2 = "http://127.0.0.1:${server.port}/hls/track.m4s?sig=new"
            val initSpecV1 = DataSpec.Builder().setUri(TestStringUri(urlV1)).setPosition(0L).setLength(512L).build()
            val seg1SpecV1 = DataSpec.Builder().setUri(TestStringUri(urlV1)).setPosition(512L).setLength(1024L).build()
            val seg2SpecV1 = DataSpec.Builder().setUri(TestStringUri(urlV1)).setPosition(1536L).setLength(1024L).build()

            assertArrayEquals(fullCiphertext.copyOfRange(0, 512), readAll(newDs(), initSpecV1))
            assertArrayEquals(fullCiphertext.copyOfRange(512, 1536), readAll(newDs(), seg1SpecV1))
            assertArrayEquals(fullCiphertext.copyOfRange(1536, 2560), readAll(newDs(), seg2SpecV1))
            assertEquals(3, httpHits.get())
            assertEquals(3, diskCache.keys.size)

            // Re-read all 3 slices with rotated CDN token -> 0 extra HTTP requests and exact bytes!
            val initSpecV2 = DataSpec.Builder().setUri(TestStringUri(urlV2)).setPosition(0L).setLength(512L).build()
            val seg1SpecV2 = DataSpec.Builder().setUri(TestStringUri(urlV2)).setPosition(512L).setLength(1024L).build()
            val seg2SpecV2 = DataSpec.Builder().setUri(TestStringUri(urlV2)).setPosition(1536L).setLength(1024L).build()
            assertArrayEquals(fullCiphertext.copyOfRange(0, 512), readAll(newDs(), initSpecV2))
            assertArrayEquals(fullCiphertext.copyOfRange(512, 1536), readAll(newDs(), seg1SpecV2))
            assertArrayEquals(fullCiphertext.copyOfRange(1536, 2560), readAll(newDs(), seg2SpecV2))
            assertEquals("All 3 byte-range slices must hit disk cache across token rotation", 3, httpHits.get())
            assertEquals(3L, controller.stats().hitCount)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun keyFactoryAndLifecycle_handlesByteRangesIdentityKeyAccountIsolationLogoutAndQuotaZero() = runBlocking {
        val scopeA = EncryptedHlsSegmentCacheKeyFactory.computeAccountScopeHash(true, "user-a")
        val scopeB = EncryptedHlsSegmentCacheKeyFactory.computeAccountScopeHash(true, "user-b")
        assertNotEquals(scopeA, scopeB)

        // Strict manifest / key / license / non-GET bypasses
        val factoryA = EncryptedHlsSegmentCacheKeyFactory(
            serverId = appleServerId,
            accountScopeHash = scopeA,
            songId = "s-1",
            qualityTier = AudioQualityTier.HI_RES,
        )
        assertNull(factoryA.buildSegmentCacheKeyOrNull(DataSpec(TestStringUri("https://cdn.example/a/master.m3u8?tok=1"))))
        assertNull(factoryA.buildSegmentCacheKeyOrNull(DataSpec(TestStringUri("https://cdn.example/a/index.m3u"))))
        assertNull(factoryA.buildSegmentCacheKeyOrNull(DataSpec(TestStringUri("https://cdn.example/a/stream.mpd"))))
        assertNull(factoryA.buildSegmentCacheKeyOrNull(DataSpec(TestStringUri("https://cdn.example/drm/widevine/license"))))
        assertNull(factoryA.buildSegmentCacheKeyOrNull(DataSpec(TestStringUri("https://cdn.example/a/enc.key"))))
        assertNull(factoryA.buildSegmentCacheKeyOrNull(DataSpec(TestStringUri("file:///sdcard/track.m4s"))))
        assertNull(
            factoryA.buildSegmentCacheKeyOrNull(
                DataSpec.Builder()
                    .setUri(TestStringUri("https://cdn.example/a/seg.m4s"))
                    .setHttpMethod(DataSpec.HTTP_METHOD_POST)
                    .build(),
            ),
        )

        // Query stripping + #EXT-X-BYTERANGE distinction
        val r0Tok1 = factoryA.buildSegmentCacheKeyOrNull(
            DataSpec.Builder().setUri(TestStringUri("https://aod.cdn.test/v4/track.m4s?sig=111&exp=1")).setPosition(0).setLength(512).build(),
        )!!
        val r0Tok2 = factoryA.buildSegmentCacheKeyOrNull(
            DataSpec.Builder().setUri(TestStringUri("https://aod.cdn.test/v4/track.m4s?sig=222&exp=2")).setPosition(0).setLength(512).build(),
        )!!
        val r1Tok1 = factoryA.buildSegmentCacheKeyOrNull(
            DataSpec.Builder().setUri(TestStringUri("https://aod.cdn.test/v4/track.m4s?sig=111")).setPosition(512).setLength(1024).build(),
        )!!
        assertEquals("Different query tokens must produce identical key", r0Tok1, r0Tok2)
        assertTrue(r0Tok1.endsWith(":0-511"))
        assertTrue(r1Tok1.endsWith(":512-1535"))
        assertNotEquals("Distinct byte ranges must produce distinct keys", r0Tok1, r1Tok1)
        assertEquals(appleServerId, EncryptedHlsSegmentCacheKeyFactory.extractServerId(r0Tok1))

        // cacheIdentityKey support
        val withIdentity = EncryptedHlsSegmentCacheKeyFactory(
            serverId = appleServerId,
            accountScopeHash = scopeA,
            songId = "s-1",
            qualityTier = AudioQualityTier.HI_RES,
            cacheIdentityKey = "alac_24_96_v2",
        ).buildSegmentCacheKeyOrNull(DataSpec(TestStringUri("https://aod.cdn.test/v4/seg1.m4s?sig=1")))!!
        assertTrue(withIdentity.contains(":alac_24_96_v2:"))
        assertFalse(withIdentity.contains(":s-1:"))

        // Lifecycle observer: cold-start hydration preserves signed-in bucket; account switch wipes old scope; logout & uninstall wipe server
        val cacheDir = tempFolder.newFolder("lifecycle_enc_cache")
        val diskCache = DiskBackedTestCache(cacheDir)
        val evictor = DynamicLruCacheEvictor(64L * 1024L * 1024L)
        val controller = EncryptedSegmentCacheController(diskCache, evictor, cacheDir)

        val keyA = EncryptedHlsSegmentCacheKeyFactory.buildSegmentCacheKeyOrNull(
            appleServerId, scopeA, "s-1", AudioQualityTier.LOSSLESS, null, "https://cdn.test/segA.m4s",
        )!!
        val keyB = EncryptedHlsSegmentCacheKeyFactory.buildSegmentCacheKeyOrNull(
            appleServerId, scopeB, "s-1", AudioQualityTier.LOSSLESS, null, "https://cdn.test/segB.m4s",
        )!!
        val keyOther = EncryptedHlsSegmentCacheKeyFactory.buildSegmentCacheKeyOrNull(
            otherServerId, scopeA, "s-2", AudioQualityTier.LOSSLESS, null, "https://cdn.test/segO.m4s",
        )!!
        diskCache.seed(keyA, ByteArray(256) { 1 })
        diskCache.seed(keyB, ByteArray(512) { 2 })
        diskCache.seed(keyOther, ByteArray(128) { 3 })

        val guestPlugin = InstalledPlugin(
            pluginId = "applemusic@main",
            name = "Apple",
            authState = PluginAuthState(loggedIn = false),
        )
        val acctAPlugin = guestPlugin.copy(
            authState = PluginAuthState(loggedIn = true, account = PluginAccountInfo(id = "user-a")),
        )
        val acctBPlugin = guestPlugin.copy(
            authState = PluginAuthState(loggedIn = true, account = PluginAccountInfo(id = "user-b")),
        )
        val otherPlugin = InstalledPlugin(
            pluginId = "otherdrm@main",
            name = "Other",
            authState = PluginAuthState(loggedIn = true, account = PluginAccountInfo(id = "user-a")),
        )

        val pluginsFlow = MutableStateFlow(listOf(guestPlugin, otherPlugin))
        val observer = EncryptedSegmentCacheLifecycleObserver(controller = controller, installedPluginsFlow = null)
        // Seed initial state as guest -> hydrate to account A must KEEP account A's persisted segments!
        observer.reconcileInstalledPlugins(listOf(guestPlugin, otherPlugin))
        observer.reconcileInstalledPlugins(listOf(acctAPlugin, otherPlugin))
        assertTrue("Cold-start hydration to acct A must keep acct A cache", diskCache.keys.contains(keyA))

        // Account switch A -> B clears ONLY A's scope, preserving B and otherServerId!
        observer.reconcileInstalledPlugins(listOf(acctBPlugin, otherPlugin))
        assertFalse("Account switch must purge old account scope A", diskCache.keys.contains(keyA))
        assertTrue("Account B cache must stay intact", diskCache.keys.contains(keyB))
        assertTrue("Unrelated plugin must stay intact", diskCache.keys.contains(keyOther))

        // Logout clears entire server bucket with 0 disk residue!
        observer.reconcileInstalledPlugins(listOf(guestPlugin, otherPlugin))
        assertFalse("Logout must wipe server's encrypted cache", diskCache.keys.contains(keyB))
        assertTrue(diskCache.keys.contains(keyOther))

        // Setting quota to 0 clears everything & disables caching
        controller.updateQuotaMb(0)
        assertFalse(controller.isCacheEnabled)
        assertTrue(diskCache.keys.isEmpty())
        assertEquals(0, cacheDir.listFiles().orEmpty().size)
        observer.close()
        pluginsFlow.value = emptyList()
    }

    @Test
    fun physicalIsolationGuard_rejectsOverlapWithOfflineDownloadsOrAudioStreamCache() {
        val sharedDir = tempFolder.newFolder("shared_forbidden")
        val diskCache = DiskBackedTestCache(sharedDir)
        val evictor = DynamicLruCacheEvictor(1024L * 1024L)
        var threw = false
        try {
            EncryptedSegmentCacheController(
                cache = diskCache,
                evictor = evictor,
                cacheDir = sharedDir,
                forbiddenDirs = listOf(sharedDir),
            )
        } catch (_: IllegalArgumentException) {
            threw = true
        }
        assertTrue("EncryptedSegmentCacheController must reject overlapping forbidden directory", threw)
    }

    @Test
    fun adaptivePrewarmer_skipsNetworkSegmentFetchWhenAlreadyInEncryptedDiskCache() = runBlocking {
        val initBytes = ByteArray(512) { 0x11 }
        val seg1Bytes = ByteArray(1024) { 0x22 }
        val seg2Bytes = ByteArray(1024) { 0x33 }
        val widevinePsshB64 = Base64.getEncoder().encodeToString("fake-widevine-pssh".toByteArray())
        val mediaPlaylist = """
            #EXTM3U
            #EXT-X-VERSION:7
            #EXT-X-TARGETDURATION:6
            #EXT-X-KEY:METHOD=SAMPLE-AES,URI="data:text/plain;base64,$widevinePsshB64",KEYFORMAT="urn:uuid:edef8ba9-79d6-4ace-a3c8-27dcd51d21ed"
            #EXT-X-MAP:URI="init.mp4?sig=fresh_prewarm_tok"
            #EXTINF:6.0,
            seg_1.m4s?sig=fresh_prewarm_tok
            #EXTINF:6.0,
            seg_2.m4s?sig=fresh_prewarm_tok
        """.trimIndent()

        val pathsHit = Collections.synchronizedList(mutableListOf<String>())
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val p = request.path.orEmpty()
                pathsHit += p
                return when {
                    p.startsWith("/drm/media.m3u8") -> MockResponse().setResponseCode(200).setBody(mediaPlaylist)
                    p.startsWith("/drm/init.mp4") -> MockResponse().setResponseCode(200).setBody(Buffer().write(initBytes))
                    p.startsWith("/drm/seg_1.m4s") -> MockResponse().setResponseCode(200).setBody(Buffer().write(seg1Bytes))
                    p.startsWith("/drm/seg_2.m4s") -> MockResponse().setResponseCode(200).setBody(Buffer().write(seg2Bytes))
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()

        try {
            val cacheDir = tempFolder.newFolder("prewarm_dedup_cache")
            val diskCache = DiskBackedTestCache(cacheDir)
            val scopeHash = EncryptedHlsSegmentCacheKeyFactory.computeAccountScopeHash(true, "user-dedup")
            val controller = EncryptedSegmentCacheController(
                cache = diskCache,
                evictor = DynamicLruCacheEvictor(64L * 1024L * 1024L),
                cacheDir = cacheDir,
                accountScopeProvider = { scopeHash },
            )
            // Pre-seed init.mp4 and seg_1.m4s on disk (under old token URL -> stripped key!)
            val initKey = EncryptedHlsSegmentCacheKeyFactory.buildSegmentCacheKeyOrNull(
                appleServerId, scopeHash, "dedup-song", AudioQualityTier.LOSSLESS, null,
                "http://127.0.0.1:${server.port}/drm/init.mp4?sig=old_tok",
            )!!
            val seg1Key = EncryptedHlsSegmentCacheKeyFactory.buildSegmentCacheKeyOrNull(
                appleServerId, scopeHash, "dedup-song", AudioQualityTier.LOSSLESS, null,
                "http://127.0.0.1:${server.port}/drm/seg_1.m4s?sig=old_tok",
            )!!
            diskCache.seed(initKey, initBytes)
            diskCache.seed(seg1Key, seg1Bytes)

            val ramCache = InMemoryAdaptivePrefetchCache()
            val prewarmer = AdaptiveNextTrackPrewarmer(
                pluginOkHttpClient = createGuardedClient(),
                prefetchCache = ramCache,
                ioDispatcher = Dispatchers.IO,
                encryptedSegmentCacheController = controller,
            )
            val req = PlaybackStreamRequest(appleServerId, "dedup-song", qualityTier = AudioQualityTier.LOSSLESS)
            val resolved = ResolvedStreamMedia(
                uri = "http://127.0.0.1:${server.port}/drm/media.m3u8?sig=fresh_prewarm_tok",
                streamFormat = StreamMediaFormat.HLS,
                cachePolicy = StreamCachePolicy.NO_STORE,
                audioByteCachePolicy = StreamCachePolicy.ALLOW,
                drm = PluginDrmConfig(scheme = PluginDrmScheme.WIDEVINE, licenseUrl = "http://127.0.0.1:${server.port}/lic"),
            )
            assertTrue(resolved.allowEncryptedSegmentCache)
            assertFalse("DRM stream must permanently forbid offline download", resolved.effectiveAllowDownload)
            assertFalse("DRM stream must never allow plaintext audio byte cache", resolved.allowAudioByteCache)
            assertTrue(PluginAdaptiveMediaSource.selectChildMode(resolved).useEncryptedSegmentCache)

            val result = prewarmer.prewarm(req, resolved)
            assertEquals("init + seg_1 should be skipped due to disk cache hit", 2, result.skippedDiskCachedCount)
            assertEquals("Only media.m3u8 + uncached seg_2 fetched into RAM", 2, result.cachedItemCount)
            assertArrayEquals("fake-widevine-pssh".toByteArray(), result.widevinePsshBytes)
            assertFalse("Cached init.mp4 must NOT be re-fetched over network", pathsHit.any { it.contains("init.mp4") })
            assertFalse("Cached seg_1.m4s must NOT be re-fetched over network", pathsHit.any { it.contains("seg_1.m4s") })
            assertTrue("Uncached seg_2.m4s must be fetched into RAM", pathsHit.any { it.contains("seg_2.m4s") })
            assertEquals(2L, controller.stats().prewarmDiskSkipCount)
            assertEquals(1L, controller.stats().prewarmAttemptCount)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun nextTrackDrmPrewarmer_enforcesWindowSingleSlotImmediateReleaseAndClaim() = runTest {
        val now = AtomicLong(100_000L)
        val acquireCount = AtomicInteger(0)
        val liveSlotCount = AtomicInteger(0)
        val maxConcurrentSlots = AtomicInteger(0)
        val releasedCount = AtomicInteger(0)

        val driver = NextTrackDrmPrewarmer.DrmPrewarmSessionDriver { _, _, _ ->
            acquireCount.incrementAndGet()
            val live = liveSlotCount.incrementAndGet()
            maxConcurrentSlots.updateAndGet { prev -> maxOf(prev, live) }
            val released = AtomicBoolean(false)
            object : NextTrackDrmPrewarmer.PrewarmedDrmHandle {
                override val drmSessionManager: DrmSessionManager? = null
                override val drmCallback: PluginMediaDrmCallback? = null
                override val metadataStore: DrmKeySessionMetadataStore? = null
                override val diagnosticTracker: DrmSessionDiagnosticTracker? = null
                override fun onAdoptedByPlayback(): () -> Unit = {}
                override fun release() {
                    if (released.compareAndSet(false, true)) {
                        liveSlotCount.decrementAndGet()
                        releasedCount.incrementAndGet()
                    }
                }
            }
        }

        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val drmPrewarmer = NextTrackDrmPrewarmer(
            driver = driver,
            nowMs = now::get,
            handoffWindowMs = 15_000L,
            defaultTtlMs = 20_000L,
            scope = scope,
        )

        val drmConfig = PluginDrmConfig(scheme = PluginDrmScheme.WIDEVINE, licenseUrl = "https://lic.test/wv")
        val resolvedAllowed = ResolvedStreamMedia(
            uri = "https://cdn.test/a/master.m3u8",
            streamFormat = StreamMediaFormat.HLS,
            drm = drmConfig,
        )
        val resolvedOptOut = resolvedAllowed.copy(allowPreload = false)
        val reqA = PlaybackStreamRequest(appleServerId, "song-A", qualityTier = AudioQualityTier.LOSSLESS)
        val reqB = PlaybackStreamRequest(appleServerId, "song-B", qualityTier = AudioQualityTier.LOSSLESS)

        try {
            // 1. Outside handoff window (30s > 15s) -> rejected!
            assertFalse(drmPrewarmer.prewarmIfEligible(reqA, resolvedAllowed, remainingMs = 30_000L))
            assertEquals(0, acquireCount.get())

            // 2. Explicit allowPreload = false -> rejected even inside window!
            assertFalse(drmPrewarmer.prewarmIfEligible(reqA, resolvedOptOut, remainingMs = 10_000L))
            assertEquals(0, acquireCount.get())

            // 3. Inside window -> acquires 1 slot; repeated calls for same target are idempotent!
            assertTrue(drmPrewarmer.prewarmIfEligible(reqA, resolvedAllowed, remainingMs = 12_000L))
            assertTrue(drmPrewarmer.prewarmIfEligible(reqA, resolvedAllowed, remainingMs = 8_000L))
            assertEquals(1, acquireCount.get())
            assertEquals(1, liveSlotCount.get())

            // 4. Queue change to song-B -> immediately releases song-A FIRST so maxConcurrentSlots stays 1!
            assertTrue(drmPrewarmer.prewarmIfEligible(reqB, resolvedAllowed, remainingMs = 10_000L))
            assertEquals(2, acquireCount.get())
            assertEquals(1, liveSlotCount.get())
            assertEquals("Strictly at most 1 prewarmed DRM session slot may be active", 1, maxConcurrentSlots.get())
            assertEquals("song-B", drmPrewarmer.activeSlotKey()?.songId)

            // 5. Pause / cancel immediately releases active slot
            drmPrewarmer.release("paused")
            assertEquals(0, liveSlotCount.get())
            assertNull(drmPrewarmer.activeSlotKey())

            // 6. TTL expiry auto-releases slot
            assertTrue(drmPrewarmer.prewarmIfEligible(reqA, resolvedAllowed, remainingMs = 5_000L))
            assertEquals(1, liveSlotCount.get())
            now.addAndGet(20_000L)
            advanceTimeBy(20_000L)
            runCurrent()
            assertEquals("Expired DRM prewarm slot must be auto-released", 0, liveSlotCount.get())

            // 7. Claim for playback transfers slot cleanly
            assertTrue(drmPrewarmer.prewarmIfEligible(reqB, resolvedAllowed, remainingMs = 3_000L))
            val claimed = drmPrewarmer.claimForPlayback(reqB, drmConfig)
            assertNotNull(claimed)
            assertNull(drmPrewarmer.activeSlotKey())
            claimed!!.release()
            assertEquals(0, liveSlotCount.get())
        } finally {
            drmPrewarmer.close()
            scope.cancel()
        }
    }

    @Test
    fun playbackSettingsRepository_persistsAndClampsEncryptedSegmentCacheQuotaMb() = runBlocking {
        val dsFile = File(tempFolder.newFolder("ds_prefs"), "playback_settings.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(produceFile = { dsFile })
        val repo = DataStorePlaybackSettingsRepository(dataStore)

        assertEquals(512, repo.settings.first().encryptedSegmentCacheQuotaMb)
        repo.updateEncryptedSegmentCacheQuotaMb(0)
        assertEquals(0, repo.settings.first().encryptedSegmentCacheQuotaMb)
        repo.updateEncryptedSegmentCacheQuotaMb(2048)
        assertEquals(2048, repo.settings.first().encryptedSegmentCacheQuotaMb)
        repo.updateEncryptedSegmentCacheQuotaMb(99_999)
        assertEquals(PlaybackSettings.MAX_ENCRYPTED_SEGMENT_CACHE_QUOTA_MB, repo.settings.first().encryptedSegmentCacheQuotaMb)
    }

    @Test
    fun directSegmentDataSource_recordsPrewarmHitWhenDiskCacheBypassed() {
        val cacheDir = tempFolder.newFolder("direct_prewarm_hit")
        val controller = EncryptedSegmentCacheController(
            cache = DiskBackedTestCache(cacheDir),
            evictor = DynamicLruCacheEvictor(16L * 1024L * 1024L),
            cacheDir = cacheDir,
        )
        val ramCache = InMemoryAdaptivePrefetchCache()
        val segUrl = "https://cdn.example/hls/seg_01.m4s?sig=abc"
        val payload = ByteArray(1024) { (it % 127).toByte() }
        ramCache.put(
            trackKey = InMemoryAdaptivePrefetchCache.TrackKey(
                serverId = appleServerId,
                songId = "song-p1",
                qualityTier = AudioQualityTier.LOSSLESS,
            ),
            url = segUrl,
            entry = InMemoryAdaptivePrefetchCache.CachedSegmentEntry(
                bytes = payload,
                expiresAtMs = System.currentTimeMillis() + 60_000L,
            ),
        )
        val unusedDelegate = object : DataSource {
            override fun addTransferListener(transferListener: TransferListener) = Unit
            override fun open(dataSpec: DataSpec): Long = error("Network delegate must not be called on RAM prefetch hit")
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int = C.RESULT_END_OF_INPUT
            override fun getUri(): Uri? = null
            override fun close() = Unit
        }
        val direct = PluginDirectSegmentDataSource(
            delegate = unusedDelegate,
            serverId = appleServerId,
            manifestOrigin = "https://cdn.example",
            resolvedHeaders = emptyMap(),
            streamFormat = StreamMediaFormat.HLS,
            songId = "song-p1",
            qualityTier = AudioQualityTier.LOSSLESS,
            prefetchCache = ramCache,
            onPrefetchHit = { controller.recordPrewarmHit() },
        )

        val actual = readAll(direct, DataSpec(TestStringUri(segUrl)))
        assertArrayEquals(payload, actual)
        assertEquals(1L, controller.stats().prewarmHitCount)
    }

    // --- Helpers ---

    private fun createGuardedClient(): OkHttpClient {
        val guard = object : PluginOutboundUrlGuard {
            override fun networkPolicyFor(serverId: ServerId?): PluginNetworkPolicy =
                PluginNetworkPolicy(allowedHosts = listOf("127.0.0.1"), allowPrivateNetwork = true)
        }
        return PluginOkHttpClientFactory.create(appVersionName = "2.1.0", outboundUrlGuard = guard)
    }

    private fun readAll(dataSource: DataSource, spec: DataSpec): ByteArray {
        dataSource.open(spec)
        return try {
            val out = ByteArrayOutputStream()
            val buf = ByteArray(1024)
            while (true) {
                val n = dataSource.read(buf, 0, buf.size)
                if (n == C.RESULT_END_OF_INPUT) break
                if (n > 0) out.write(buf, 0, n)
            }
            out.toByteArray()
        } finally {
            dataSource.close()
        }
    }

    /**
     * Wraps [OkHttpDataSource] for pure-JVM unit tests so `getUri()` returns the opened
     * [TestStringUri] without calling unmocked `android.net.Uri.parse(...)`.
     */
    private class JvmSafeUriDataSource(private val delegate: DataSource) : DataSource {
        private var openedUri: android.net.Uri? = null
        override fun addTransferListener(transferListener: androidx.media3.datasource.TransferListener) =
            delegate.addTransferListener(transferListener)
        override fun open(dataSpec: DataSpec): Long {
            openedUri = dataSpec.uri
            return delegate.open(dataSpec)
        }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int = delegate.read(buffer, offset, length)
        override fun getUri(): android.net.Uri? = openedUri
        override fun getResponseHeaders(): Map<String, List<String>> = delegate.responseHeaders
        override fun close() {
            openedUri = null
            delegate.close()
        }
    }

    /**
     * Reads committed disk files from [DiskBackedTestCache] without calling unmocked
     * `android.net.Uri.fromFile(...)` on JVM unit tests.
     */
    private class DiskBackedCacheReadDataSource(private val cache: DiskBackedTestCache) : DataSource {
        private var bytes: ByteArray? = null
        private var offset: Int = 0
        private var remaining: Int = 0
        private var openedUri: android.net.Uri? = null
        override fun addTransferListener(transferListener: androidx.media3.datasource.TransferListener) = Unit
        override fun open(dataSpec: DataSpec): Long {
            val key = dataSpec.key ?: throw java.io.IOException("Missing cache key")
            val span = cache.getCachedSpans(key).firstOrNull { s ->
                s.isCached && dataSpec.position >= s.position && dataSpec.position < s.position + s.length
            } ?: throw java.io.IOException("Cache miss for $key")
            val fileBytes = span.file?.readBytes() ?: throw java.io.IOException("Missing disk file")
            val startInSpan = (dataSpec.position - span.position).toInt()
            val avail = (fileBytes.size - startInSpan).coerceAtLeast(0)
            val len = if (dataSpec.length == C.LENGTH_UNSET.toLong()) avail else minOf(avail, dataSpec.length.toInt())
            bytes = fileBytes
            offset = startInSpan
            remaining = len
            openedUri = dataSpec.uri
            return len.toLong()
        }
        override fun read(buffer: ByteArray, dstOffset: Int, length: Int): Int {
            val src = bytes ?: return C.RESULT_END_OF_INPUT
            if (remaining <= 0) return C.RESULT_END_OF_INPUT
            val n = minOf(length, remaining)
            System.arraycopy(src, offset, buffer, dstOffset, n)
            offset += n
            remaining -= n
            return n
        }
        override fun getUri(): android.net.Uri? = openedUri
        override fun getResponseHeaders(): Map<String, List<String>> = emptyMap()
        override fun close() {
            bytes = null
            offset = 0
            remaining = 0
            openedUri = null
        }
    }

    /**
     * Pure-JVM disk-backed Media3 [Cache] storing committed spans as real files inside [rootDir]
     * so tests verify actual on-disk ciphertext bytes and zero-residue cleanup.
     */
    private class DiskBackedTestCache(private val rootDir: File) : Cache {
        private val lock = Any()
        private val spansByKey = LinkedHashMap<String, TreeSet<CacheSpan>>()
        private val metadataByKey = LinkedHashMap<String, DefaultContentMetadata>()
        private val pendingFiles = LinkedHashMap<File, Pair<String, Long>>()
        private val fileSeq = AtomicInteger(0)

        fun seed(key: String, bytes: ByteArray, position: Long = 0L) {
            val f = startFile(key, position, bytes.size.toLong())
            f.writeBytes(bytes)
            commitFile(f, bytes.size.toLong())
            val mutations = ContentMetadataMutations()
            ContentMetadataMutations.setContentLength(mutations, position + bytes.size.toLong())
            applyContentMetadataMutations(key, mutations)
        }

        fun readDiskFileBytes(key: String): ByteArray = synchronized(lock) {
            val span = spansByKey[key]?.firstOrNull() ?: error("No span for key=$key")
            span.file?.readBytes() ?: error("Span has no file for key=$key")
        }

        override fun getUid(): Long = 42L
        override fun release() = Unit
        override fun addListener(key: String, listener: Cache.Listener): NavigableSet<CacheSpan> = getCachedSpans(key)
        override fun removeListener(key: String, listener: Cache.Listener) = Unit

        override fun getCachedSpans(key: String): NavigableSet<CacheSpan> = synchronized(lock) {
            TreeSet(spansByKey[key].orEmpty())
        }

        override fun getKeys(): MutableSet<String> = synchronized(lock) {
            spansByKey.keys.toMutableSet()
        }

        override fun getCacheSpace(): Long = synchronized(lock) {
            spansByKey.values.flatten().sumOf { if (it.isCached && it.length > 0L) it.length else 0L }
        }

        override fun startReadWrite(key: String, position: Long, length: Long): CacheSpan =
            startReadWriteNonBlocking(key, position, length)!!

        override fun startReadWriteNonBlocking(key: String, position: Long, length: Long): CacheSpan? = synchronized(lock) {
            val existing = spansByKey[key]?.firstOrNull { span ->
                span.isCached && position >= span.position && position < span.position + span.length
            }
            existing ?: CacheSpan(key, position, C.LENGTH_UNSET.toLong(), C.TIME_UNSET, null)
        }

        override fun startFile(key: String, position: Long, length: Long): File = synchronized(lock) {
            if (!rootDir.exists()) rootDir.mkdirs()
            val f = File(rootDir, "seg_${fileSeq.incrementAndGet()}.exo")
            pendingFiles[f] = key to position
            f
        }

        override fun commitFile(file: File, length: Long): Unit = synchronized(lock) {
            val (key, pos) = pendingFiles.remove(file) ?: return
            if (length <= 0L || !file.exists()) {
                file.delete()
                return
            }
            val span = CacheSpan(key, pos, length, System.currentTimeMillis(), file)
            spansByKey.getOrPut(key) { TreeSet() }.add(span)
            Unit
        }

        override fun releaseHoleSpan(holeSpan: CacheSpan) = Unit

        override fun removeResource(key: String) = synchronized(lock) {
            spansByKey.remove(key)?.forEach { it.file?.delete() }
            metadataByKey.remove(key)
            Unit
        }

        override fun removeSpan(span: CacheSpan) = synchronized(lock) {
            spansByKey[span.key]?.remove(span)
            span.file?.delete()
            if (spansByKey[span.key]?.isEmpty() == true) {
                spansByKey.remove(span.key)
            }
            Unit
        }

        override fun isCached(key: String, position: Long, length: Long): Boolean =
            getCachedBytes(key, position, length) >= length

        override fun getCachedLength(key: String, position: Long, length: Long): Long = synchronized(lock) {
            val span = spansByKey[key]?.firstOrNull {
                it.isCached && position >= it.position && position < it.position + it.length
            } ?: return -length
            val available = (span.position + span.length) - position
            if (length == C.LENGTH_UNSET.toLong()) available else minOf(available, length)
        }

        override fun getCachedBytes(key: String, position: Long, length: Long): Long = synchronized(lock) {
            val spans = spansByKey[key] ?: return 0L
            val targetEnd = if (length == C.LENGTH_UNSET.toLong() || position > Long.MAX_VALUE - length) {
                Long.MAX_VALUE
            } else {
                position + length
            }
            var total = 0L
            for (s in spans) {
                if (!s.isCached || s.length <= 0L) continue
                val start = maxOf(position, s.position)
                val end = minOf(targetEnd, s.position + s.length)
                if (end > start) total += (end - start)
            }
            total
        }

        override fun applyContentMetadataMutations(key: String, mutations: ContentMetadataMutations) = synchronized(lock) {
            val current = metadataByKey[key] ?: DefaultContentMetadata.EMPTY
            metadataByKey[key] = current.copyWithMutationsApplied(mutations)
        }

        override fun getContentMetadata(key: String): ContentMetadata = synchronized(lock) {
            metadataByKey[key] ?: DefaultContentMetadata.EMPTY
        }
    }
}
