package com.amplayer.navidrome.core.playback.cache

import android.net.TestStringUri
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheSpan
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.cache.DefaultContentMetadata
import com.amplayer.navidrome.core.database.DownloadStatus
import com.amplayer.navidrome.core.database.OfflineDownloadRecord
import com.amplayer.navidrome.core.database.OfflineDownloadStore
import com.amplayer.navidrome.core.model.AudioFormat
import com.amplayer.navidrome.core.model.AuthMode
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.playback.OfflineDownloadQuality
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.playback.PlaybackSettingsRepository
import com.amplayer.navidrome.core.playback.download.AudioRouteTarget
import com.amplayer.navidrome.core.playback.download.DynamicLruCacheEvictor
import com.amplayer.navidrome.core.playback.download.OfflineDownloadManager
import com.amplayer.navidrome.core.playback.download.OfflineStorageDirs
import com.amplayer.navidrome.core.playback.download.StreamCacheController
import com.amplayer.navidrome.core.playback.download.UnifiedAudioDataSourceFactory
import com.amplayer.navidrome.core.playback.network.NetworkStreamPolicy
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.PlaybackBackendMode
import com.amplayer.navidrome.core.source.ResolvedStreamMedia
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.core.source.StreamCachePolicy
import com.amplayer.navidrome.core.source.StreamUrlResolver
import com.amplayer.navidrome.core.subsonic.CoverArtUrlProvider
import com.amplayer.navidrome.core.subsonic.PluginOkHttpClientFactory
import com.amplayer.navidrome.core.subsonic.ServerRepository
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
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
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.NavigableSet
import java.util.TreeSet
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@UnstableApi
class StreamResolvingAndPluginPlaybackTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val pluginServerId = ServerId.forPlugin("generic-test-plugin")

    // --- qualityTier URI & SimpleCache key isolation ---

    @Test
    fun qualityTier_roundTripsInPlaybackStreamUriAndIsolatesCacheKeysWithoutBreakingSubsonic() {
        val subsonicReq = PlaybackStreamRequest(
            serverId = ServerId("srv-nas"),
            songId = "trk-1",
            transcodeProfile = TranscodeProfile.WiFiDefault,
        )
        val encodedSubsonic = PlaybackStreamUri.encode(subsonicReq)
        assertFalse(encodedSubsonic.contains("qualityTier"))
        assertEquals(subsonicReq, PlaybackStreamUri.decode(encodedSubsonic))
        assertEquals("audio:srv-nas:trk-1:raw:0", AudioCacheKeyFactory.buildCacheKeyFromUri(encodedSubsonic))

        val standardReq = PlaybackStreamRequest(
            serverId = pluginServerId,
            songId = "trk-99",
            transcodeProfile = TranscodeProfile.WiFiDefault,
            qualityTier = AudioQualityTier.STANDARD,
        )
        val losslessReq = standardReq.copy(qualityTier = AudioQualityTier.LOSSLESS)
        val hiResReq = standardReq.copy(qualityTier = AudioQualityTier.HI_RES)

        val encodedStandard = PlaybackStreamUri.encode(standardReq)
        val encodedLossless = PlaybackStreamUri.encode(losslessReq)
        val encodedHiRes = PlaybackStreamUri.encode(hiResReq)

        assertEquals(standardReq, PlaybackStreamUri.decode(encodedStandard))
        assertEquals(losslessReq, PlaybackStreamUri.decode(encodedLossless))
        assertEquals(hiResReq, PlaybackStreamUri.decode(encodedHiRes))

        val keyStandard = AudioCacheKeyFactory.buildCacheKeyFromUri(encodedStandard)
        val keyLossless = AudioCacheKeyFactory.buildCacheKeyFromUri(encodedLossless)
        val keyHiRes = AudioCacheKeyFactory.buildCacheKeyFromUri(encodedHiRes)

        assertEquals("audio:plugin:generic-test-plugin:trk-99:raw:0:standard", keyStandard)
        assertEquals("audio:plugin:generic-test-plugin:trk-99:raw:0:lossless", keyLossless)
        assertEquals("audio:plugin:generic-test-plugin:trk-99:raw:0:hires", keyHiRes)
        assertNotEquals(keyStandard, keyLossless)
        assertNotEquals(keyLossless, keyHiRes)
    }

    // --- Composite resolution: TTL cache, 403/410 re-resolve, custom headers, Subsonic 0-regression ---

    @Test
    fun pluginStream_reusesShortTtlCacheAndPreservesSourcePayloadAndHeaders() = runTest {
        var now = 1_000_000L
        val resolveCalls = AtomicInteger(0)
        var capturedPayload: String? = null
        var capturedTier: AudioQualityTier? = null

        val resolver = object : StreamUrlResolver {
            override suspend fun resolveStream(
                song: Song,
                qualityTier: AudioQualityTier,
                forceRefresh: Boolean,
            ): ResolvedStreamMedia {
                val n = resolveCalls.incrementAndGet()
                capturedPayload = song.sourcePayloadJson
                capturedTier = qualityTier
                return ResolvedStreamMedia(
                    uri = "https://cdn.example.test/stream-$n.flac",
                    headers = mapOf("Referer" to "https://cdn.example.test/", "X-Token" to "t-$n"),
                    expiresAtMs = now + 60_000L,
                    actualQuality = qualityTier,
                    cachePolicy = StreamCachePolicy.ALLOW,
                )
            }
        }

        val factory = newCompositeFactory(
            resolver = resolver,
            capabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(supportsStreamCache = true),
            nowMs = { now },
        )

        val song = Song(
            id = "s-42",
            serverId = pluginServerId,
            title = "Lossless Track",
            displayArtist = "Artist",
            sourcePayloadJson = """{"opaqueKey":"abc-123","disc":1}""",
        )
        factory.registerSong(song)

        val request = PlaybackStreamRequest(
            serverId = pluginServerId,
            songId = "s-42",
            qualityTier = AudioQualityTier.LOSSLESS,
        )

        val first = factory.resolvePluginStream(request)
        assertNotNull(first)
        assertEquals("https://cdn.example.test/stream-1.flac", first!!.uri)
        assertEquals("""{"opaqueKey":"abc-123","disc":1}""", capturedPayload)
        assertEquals(AudioQualityTier.LOSSLESS, capturedTier)
        assertEquals(1, resolveCalls.get())

        // Within TTL (before safety window): hits short-TTL cache without re-invoking resolver.
        now += 30_000L
        val second = factory.resolvePluginStream(request)
        assertEquals(first.uri, second?.uri)
        assertEquals(1, resolveCalls.get())

        // Past expiry: triggers fresh resolution.
        now += 40_000L
        val third = factory.resolvePluginStream(request)
        assertEquals("https://cdn.example.test/stream-2.flac", third?.uri)
        assertEquals(2, resolveCalls.get())

        factory.close()
    }

    @Test
    fun pluginStream_autoReResolvesOnceOnHttp403And410AndAppliesMergedHeaders() {
        for (expiredCode in listOf(403, 410)) {
            val resolveCalls = AtomicInteger(0)
            val invalidateCalls = AtomicInteger(0)
            val forceRefreshFlags = mutableListOf<Boolean>()

            val resolver = object : StreamUrlResolver {
                override suspend fun resolveStream(
                    song: Song,
                    qualityTier: AudioQualityTier,
                    forceRefresh: Boolean,
                ): ResolvedStreamMedia {
                    val call = resolveCalls.incrementAndGet()
                    forceRefreshFlags += forceRefresh
                    return ResolvedStreamMedia(
                        uri = "https://cdn.example.test/audio-v$call.mp3",
                        headers = mapOf(
                            "Referer" to "https://cdn.example.test/v$call",
                            "Cookie" to "sid=v$call",
                        ),
                        actualQuality = qualityTier,
                        cachePolicy = StreamCachePolicy.NO_STORE,
                    )
                }

                override fun invalidateCachedStream(serverId: ServerId, songId: String) {
                    invalidateCalls.incrementAndGet()
                }
            }

            val factory = newCompositeFactory(
                resolver = resolver,
                capabilities = SourceCapabilities.PLUGIN_DEFAULT,
            )

            val request = PlaybackStreamRequest(
                serverId = pluginServerId,
                songId = "trk-expired-$expiredCode",
                qualityTier = AudioQualityTier.HIGH,
            )
            val openedUris = mutableListOf<String>()
            val openedHeaders = mutableListOf<Map<String, String>>()

            val openedLength = factory.executePluginOpenWithReResolve(
                request = request,
                existingHeaders = mapOf("X-Existing" to "keep"),
            ) { resolved, mergedHeaders ->
                openedUris += resolved.uri
                openedHeaders += mergedHeaders
                if (openedUris.size == 1) {
                    throw httpStatusException(expiredCode)
                }
                4096L
            }

            assertEquals(4096L, openedLength)
            assertEquals(listOf(false, true), forceRefreshFlags)
            assertEquals(1, invalidateCalls.get())
            assertEquals(
                listOf("https://cdn.example.test/audio-v1.mp3", "https://cdn.example.test/audio-v2.mp3"),
                openedUris,
            )
            assertEquals("keep", openedHeaders.last()["X-Existing"])
            assertEquals("https://cdn.example.test/v2", openedHeaders.last()["Referer"])
            assertEquals("sid=v2", openedHeaders.last()["Cookie"])
            factory.close()
        }
    }

    @Test
    fun pluginStream_doesNotLoopOnPermanent403OrReResolveOn404() {
        val permanent403Calls = AtomicInteger(0)
        val factory403 = newCompositeFactory(
            resolver = object : StreamUrlResolver {
                override suspend fun resolveStream(
                    song: Song,
                    qualityTier: AudioQualityTier,
                    forceRefresh: Boolean,
                ): ResolvedStreamMedia {
                    val n = permanent403Calls.incrementAndGet()
                    return ResolvedStreamMedia(uri = "https://cdn.example.test/403-$n.mp3")
                }
            },
            capabilities = SourceCapabilities.PLUGIN_DEFAULT,
        )
        val req = PlaybackStreamRequest(pluginServerId, "trk-perm", qualityTier = AudioQualityTier.STANDARD)
        val err403 = runCatching {
            factory403.executePluginOpenWithReResolve(req) { _, _ -> throw httpStatusException(403) }
        }.exceptionOrNull()
        assertTrue(err403 is HttpDataSource.InvalidResponseCodeException)
        assertEquals("Must re-resolve at most once on permanent 403", 2, permanent403Calls.get())
        factory403.close()

        val calls404 = AtomicInteger(0)
        val factory404 = newCompositeFactory(
            resolver = object : StreamUrlResolver {
                override suspend fun resolveStream(
                    song: Song,
                    qualityTier: AudioQualityTier,
                    forceRefresh: Boolean,
                ): ResolvedStreamMedia {
                    calls404.incrementAndGet()
                    return ResolvedStreamMedia(uri = "https://cdn.example.test/404.mp3")
                }
            },
            capabilities = SourceCapabilities.PLUGIN_DEFAULT,
        )
        val err404 = runCatching {
            factory404.executePluginOpenWithReResolve(req) { _, _ -> throw httpStatusException(404) }
        }.exceptionOrNull()
        assertTrue(err404 is HttpDataSource.InvalidResponseCodeException)
        assertEquals("HTTP 404 must not trigger 403/410 re-resolve", 1, calls404.get())
        factory404.close()
    }

    @Test
    fun subsonicZeroRegression_subsonicServerBypassesPluginResolverAndUsesNonBlockingSubsonicPath() {
        val subsonicServerId = ServerId("srv-home")
        val pluginResolveCalls = AtomicInteger(0)
        val dispatcher = StandardTestDispatcher()
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val repo = FakeServerRepository(mapOf(subsonicServerId to "api-key-xyz"))
        val subsonicFactory = SubsonicResolvingDataSourceFactory(
            upstreamFactory = DataSource.Factory { NoOpDataSource() },
            coverArtUrlProvider = NoOpCoverArtUrlProvider,
            serverRepository = repo,
            scope = scope,
        )
        val composite = StreamResolvingDataSourceFactory(
            subsonicFactory = subsonicFactory,
            pluginUpstreamFactory = DataSource.Factory { NoOpDataSource() },
            streamUrlResolver = object : StreamUrlResolver {
                override suspend fun resolveStream(
                    song: Song,
                    qualityTier: AudioQualityTier,
                    forceRefresh: Boolean,
                ): ResolvedStreamMedia? {
                    pluginResolveCalls.incrementAndGet()
                    return null
                }
            },
        )
        try {
            repo.setServers(
                listOf(
                    ServerConfig(
                        id = subsonicServerId,
                        name = "Home NAS",
                        primaryUrl = "https://nas.example.com",
                        username = "alice",
                        authMode = AuthMode.OPEN_SUBSONIC_API_KEY,
                    ),
                ),
            )
            dispatcher.scheduler.runCurrent()

            val subsonicReq = PlaybackStreamRequest(subsonicServerId, "s-1", TranscodeProfile.WiFiDefault)
            assertFalse(composite.shouldBypassStreamCache(subsonicReq))
            assertTrue(composite.resolveAllowsDiskCacheBlocking(subsonicReq))
            assertEquals(0, pluginResolveCalls.get())
            assertEquals(1, subsonicFactory.resolveCandidatesNonBlocking(subsonicReq).size)
        } finally {
            composite.close()
            scope.cancel()
        }
    }

    // --- NO_STORE / preview / capability SimpleCache bypass ---

    @Test
    fun unifiedRouting_bypassesSimpleCacheForNoStorePreviewAndDisabledCapabilityButCachesAllowedStreams() {
        val resolveCalls = AtomicInteger(0)
        var currentMedia = ResolvedStreamMedia(
            uri = "https://cdn.example.test/a.mp3",
            cachePolicy = StreamCachePolicy.NO_STORE,
            isPreview = false,
        )
        var capabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(supportsStreamCache = false)
        val cache = FakePrefixCache()

        val composite = newCompositeFactory(
            resolver = object : StreamUrlResolver {
                override suspend fun resolveStream(
                    song: Song,
                    qualityTier: AudioQualityTier,
                    forceRefresh: Boolean,
                ): ResolvedStreamMedia {
                    resolveCalls.incrementAndGet()
                    return currentMedia
                }
            },
            capabilitiesProvider = { capabilities },
        )

        val unified = UnifiedAudioDataSourceFactory(
            simpleCache = cache,
            remoteUpstreamFactory = composite,
            offlineFileLookup = { _, _ -> null },
            isOfflineMode = { false },
            isStreamCacheEnabled = { true },
            shouldBypassStreamCache = composite::shouldBypassStreamCache,
            pluginStreamCacheCheck = composite::resolveAllowsDiskCacheBlocking,
        )

        // 1. Source advertises supportsStreamCache = false -> DIRECT_NETWORK without even invoking resolver!
        val reqNoCap = PlaybackStreamRequest(pluginServerId, "t-nocap", qualityTier = AudioQualityTier.HIGH)
        assertEquals(AudioRouteTarget.DIRECT_NETWORK, unified.resolvePlan(PlaybackStreamUri.encode(reqNoCap)).target)
        assertEquals(0, resolveCalls.get())

        // 1b. Source is DELEGATED_DRM -> DIRECT_NETWORK without invoking resolver!
        capabilities = SourceCapabilities.DELEGATED_DRM_DEFAULT
        assertEquals(AudioRouteTarget.DIRECT_NETWORK, unified.resolvePlan(PlaybackStreamUri.encode(reqNoCap)).target)
        assertEquals(0, resolveCalls.get())

        // 2. Source allows stream cache, ephemeral URL cachePolicy is NO_STORE, audioByteCachePolicy is ALLOW ->
        //    decoupled! Non-preview track caches cleanly in SimpleCache!
        capabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(supportsStreamCache = true)
        val reqEphemeralUrlAllowBytes = PlaybackStreamRequest(pluginServerId, "t-ephemeral-url", qualityTier = AudioQualityTier.HIGH)
        currentMedia = ResolvedStreamMedia(
            uri = "https://cdn.example.test/ephemeral.mp3",
            cachePolicy = StreamCachePolicy.NO_STORE,
            audioByteCachePolicy = StreamCachePolicy.ALLOW,
            isPreview = false,
        )
        assertEquals(
            AudioRouteTarget.STREAM_CACHE_WITH_NETWORK,
            unified.resolveEffectivePlan(PlaybackStreamUri.encode(reqEphemeralUrlAllowBytes)).target,
        )
        assertEquals(1, resolveCalls.get())

        // 3. Explicit audioByteCachePolicy = NO_STORE (even with cachePolicy = ALLOW) -> bypasses SimpleCache!
        val reqNoByteStore = PlaybackStreamRequest(pluginServerId, "t-nostore", qualityTier = AudioQualityTier.HIGH)
        currentMedia = ResolvedStreamMedia(
            uri = "https://cdn.example.test/nostore.mp3",
            cachePolicy = StreamCachePolicy.ALLOW,
            audioByteCachePolicy = StreamCachePolicy.NO_STORE,
            isPreview = false,
        )
        assertEquals(
            AudioRouteTarget.DIRECT_NETWORK,
            unified.resolveEffectivePlan(PlaybackStreamUri.encode(reqNoByteStore)).target,
        )
        assertEquals(2, resolveCalls.get())

        // 4. Resolved stream isPreview = true (even with audioByteCachePolicy = ALLOW) -> bypasses SimpleCache!
        val reqPreview = PlaybackStreamRequest(pluginServerId, "t-preview", qualityTier = AudioQualityTier.HIGH)
        currentMedia = ResolvedStreamMedia(
            uri = "https://cdn.example.test/preview.mp3",
            cachePolicy = StreamCachePolicy.ALLOW,
            audioByteCachePolicy = StreamCachePolicy.ALLOW,
            isPreview = true,
        )
        assertEquals(
            AudioRouteTarget.DIRECT_NETWORK,
            unified.resolveEffectivePlan(PlaybackStreamUri.encode(reqPreview)).target,
        )
        assertEquals(3, resolveCalls.get())

        // 5. Already cached in SimpleCache -> skips StreamUrlResolver completely!
        cache.cachedPrefixes[reqEphemeralUrlAllowBytes.cacheKey] = 65_536L
        assertEquals(
            AudioRouteTarget.STREAM_CACHE_WITH_NETWORK,
            unified.resolveEffectivePlan(PlaybackStreamUri.encode(reqEphemeralUrlAllowBytes)).target,
        )
        assertEquals(3, resolveCalls.get())
        composite.close()
    }

    @Test
    fun crossSourceSwitch_pluginToSubsonicAndBack_hitsSimpleCacheWithZeroResolverAndZeroNetworkCalls() {
        var now = 10_000_000L
        val pluginResolveCalls = AtomicInteger(0)
        val pluginUpstreamOpens = AtomicInteger(0)
        val subsonicUpstreamOpens = AtomicInteger(0)
        val offlineMode = AtomicBoolean(false)

        val pluginA = ServerId.forPlugin("source-a")
        val subsonicX = ServerId("srv-subsonic-x")
        val fullTrackPayload = ByteArray(16_384) { idx -> ((idx * 31) and 0xFF).toByte() }
        val previewPayload = ByteArray(4_096) { idx -> ((idx * 7) and 0xFF).toByte() }
        val noStorePayload = ByteArray(4_096) { idx -> ((idx * 13) and 0xFF).toByte() }
        val subsonicPayload = ByteArray(8_192) { idx -> ((idx * 17) and 0xFF).toByte() }

        val resolver = object : StreamUrlResolver {
            override suspend fun resolveStream(
                song: Song,
                qualityTier: AudioQualityTier,
                forceRefresh: Boolean,
            ): ResolvedStreamMedia {
                pluginResolveCalls.incrementAndGet()
                return when (song.id) {
                    "song-full", "song-ephemeral-expiry" -> ResolvedStreamMedia(
                        uri = "https://cdn.example.invalid/full.flac",
                        expiresAtMs = now + 120_000L,
                        actualQuality = qualityTier,
                        isPreview = false,
                        // Ephemeral URL says no-store, audio bytes say allow!
                        cachePolicy = StreamCachePolicy.NO_STORE,
                        audioByteCachePolicy = StreamCachePolicy.ALLOW,
                    )
                    "song-preview" -> ResolvedStreamMedia(
                        uri = "https://cdn.example.invalid/preview.mp3",
                        expiresAtMs = now + 120_000L,
                        actualQuality = qualityTier,
                        isPreview = true,
                        cachePolicy = StreamCachePolicy.ALLOW,
                        audioByteCachePolicy = StreamCachePolicy.ALLOW,
                    )
                    else -> ResolvedStreamMedia(
                        uri = "https://cdn.example.invalid/nostore.flac",
                        expiresAtMs = now + 120_000L,
                        actualQuality = qualityTier,
                        isPreview = false,
                        cachePolicy = StreamCachePolicy.ALLOW,
                        audioByteCachePolicy = StreamCachePolicy.NO_STORE,
                    )
                }
            }
        }

        val pluginUpstream = DataSource.Factory {
            object : BaseDataSource(true) {
                private var data: ByteArray = ByteArray(0)
                private var offset = 0
                private var uri: Uri? = null

                override fun open(dataSpec: DataSpec): Long {
                    pluginUpstreamOpens.incrementAndGet()
                    uri = dataSpec.uri
                    val url = dataSpec.uri.toString()
                    data = when {
                        url.contains("preview") -> previewPayload
                        url.contains("nostore") -> noStorePayload
                        else -> fullTrackPayload
                    }
                    offset = dataSpec.position.toInt().coerceIn(0, data.size)
                    return (data.size - offset).toLong()
                }

                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    if (this.offset >= data.size) return C.RESULT_END_OF_INPUT
                    val count = minOf(length, data.size - this.offset)
                    System.arraycopy(data, this.offset, buffer, offset, count)
                    this.offset += count
                    return count
                }

                override fun getUri(): Uri? = uri
                override fun close() = Unit
            }
        }

        val subsonicUpstream = DataSource.Factory {
            object : BaseDataSource(true) {
                private var offset = 0
                private var uri: Uri? = null

                override fun open(dataSpec: DataSpec): Long {
                    subsonicUpstreamOpens.incrementAndGet()
                    uri = dataSpec.uri
                    offset = dataSpec.position.toInt().coerceIn(0, subsonicPayload.size)
                    return (subsonicPayload.size - offset).toLong()
                }

                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    if (this.offset >= subsonicPayload.size) return C.RESULT_END_OF_INPUT
                    val count = minOf(length, subsonicPayload.size - this.offset)
                    System.arraycopy(subsonicPayload, this.offset, buffer, offset, count)
                    this.offset += count
                    return count
                }

                override fun getUri(): Uri? = uri
                override fun close() = Unit
            }
        }

        val subsonicDispatcher = StandardTestDispatcher()
        val subsonicScope = CoroutineScope(SupervisorJob() + subsonicDispatcher)
        val subsonicRepo = FakeServerRepository(mapOf(subsonicX to "api-key-sub"))
        val subsonicFactory = SubsonicResolvingDataSourceFactory(
            upstreamFactory = subsonicUpstream,
            coverArtUrlProvider = NoOpCoverArtUrlProvider,
            serverRepository = subsonicRepo,
            scope = subsonicScope,
            uriParser = ::TestStringUri,
        )
        subsonicRepo.setServers(
            listOf(
                ServerConfig(
                    id = subsonicX,
                    name = "Subsonic X",
                    primaryUrl = "https://subsonic.example.invalid",
                    username = "tester",
                    authMode = AuthMode.OPEN_SUBSONIC_API_KEY,
                ),
            ),
        )
        subsonicDispatcher.scheduler.runCurrent()
        val composite = StreamResolvingDataSourceFactory(
            subsonicFactory = subsonicFactory,
            pluginUpstreamFactory = pluginUpstream,
            streamUrlResolver = resolver,
            sourceCapabilitiesLookup = { sid ->
                if (sid == pluginA) SourceCapabilities.PLUGIN_DEFAULT.copy(supportsStreamCache = true) else null
            },
            nowMs = { now },
            uriParser = ::TestStringUri,
        )

        val sharedCache = InMemorySimpleCache(tempFolder.newFolder("cross_source_simple_cache"))
        val unified = UnifiedAudioDataSourceFactory(
            simpleCache = sharedCache,
            remoteUpstreamFactory = composite,
            offlineFileLookup = { _, _ -> null },
            isOfflineMode = { offlineMode.get() },
            isStreamCacheEnabled = { true },
            shouldBypassStreamCache = composite::shouldBypassStreamCache,
            pluginStreamCacheCheck = composite::resolveAllowsDiskCacheBlocking,
            onlineCacheFactoryOverride = sharedCache.createCachingDataSourceFactory(upstream = composite),
            offlineOnlyCacheFactoryOverride = sharedCache.createCachingDataSourceFactory(upstream = null),
        )

        fun readAll(request: PlaybackStreamRequest): ByteArray {
            val encoded = PlaybackStreamUri.encode(request)
            val spec = DataSpec.Builder()
                .setUri(TestStringUri(encoded))
                .setKey(request.cacheKey)
                .build()
            val ds = unified.createDataSource()
            return try {
                ds.open(spec)
                val out = ByteArrayOutputStream()
                val buf = ByteArray(2048)
                while (true) {
                    val read = ds.read(buf, 0, buf.size)
                    if (read == C.RESULT_END_OF_INPUT || read < 0) break
                    if (read > 0) out.write(buf, 0, read)
                }
                out.toByteArray()
            } finally {
                ds.close()
            }
        }

        try {
            val pluginFullReq = PlaybackStreamRequest(pluginA, "song-full", TranscodeProfile.WiFiDefault, qualityTier = AudioQualityTier.HI_RES)
            val subsonicReq = PlaybackStreamRequest(subsonicX, "sub-1", TranscodeProfile.WiFiDefault)

            // 1. First play on plugin:a -> resolves URL ONCE (handoff avoids duplicate call) and writes full track to SimpleCache.
            val firstPlay = readAll(pluginFullReq)
            assertArrayEquals(fullTrackPayload, firstPlay)
            assertEquals("First cold play must invoke StreamUrlResolver exactly once", 1, pluginResolveCalls.get())
            assertEquals("First cold play must open plugin upstream once", 1, pluginUpstreamOpens.get())
            assertTrue("Complete plugin track must be cached in SimpleCache", sharedCache.keys.contains(pluginFullReq.cacheKey))
            assertEquals(fullTrackPayload.size.toLong(), sharedCache.getCachedBytes(pluginFullReq.cacheKey, 0L, Long.MAX_VALUE))

            // 2. Switch to subsonic:x (invalidating plugin:a's ephemeral URL cache + advancing clock 1 hour past URL expiry).
            composite.invalidateCachedStreams(pluginA)
            now += 3_600_000L
            val subsonicPlay = readAll(subsonicReq)
            assertArrayEquals(subsonicPayload, subsonicPlay)
            assertEquals(1, subsonicUpstreamOpens.get())
            assertTrue(sharedCache.keys.contains(subsonicReq.cacheKey))

            // 3. Switch BACK to plugin:a and replay the SAME song + quality ceiling -> 0 StreamUrlResolver calls, 0 network!
            val returnPlay = readAll(pluginFullReq)
            assertArrayEquals(fullTrackPayload, returnPlay)
            assertEquals(
                "Cross-source return hit MUST invoke StreamUrlResolver 0 additional times",
                1,
                pluginResolveCalls.get(),
            )
            assertEquals(
                "Cross-source return hit MUST open plugin upstream 0 additional times",
                1,
                pluginUpstreamOpens.get(),
            )

            // 4. Offline mode also plays the cached plugin track with 0 resolver / 0 network calls!
            offlineMode.set(true)
            val offlinePlay = readAll(pluginFullReq)
            assertArrayEquals(fullTrackPayload, offlinePlay)
            assertEquals(1, pluginResolveCalls.get())
            assertEquals(1, pluginUpstreamOpens.get())
            offlineMode.set(false)

            // 5. Preview (isPreview = true) & audioByteCachePolicy = NO_STORE strictly bypass SimpleCache (0 bytes written!).
            val previewReq = PlaybackStreamRequest(pluginA, "song-preview", TranscodeProfile.WiFiDefault, qualityTier = AudioQualityTier.STANDARD)
            assertArrayEquals(previewPayload, readAll(previewReq))
            assertFalse("Preview track must NEVER write into SimpleCache", sharedCache.keys.contains(previewReq.cacheKey))

            val noStoreReq = PlaybackStreamRequest(pluginA, "song-nostore", TranscodeProfile.WiFiDefault, qualityTier = AudioQualityTier.LOSSLESS)
            assertArrayEquals(noStorePayload, readAll(noStoreReq))
            assertFalse("audioByteCachePolicy=NO_STORE must NEVER write into SimpleCache", sharedCache.keys.contains(noStoreReq.cacheKey))

            // 6. Ephemeral URL with cachePolicy=NO_STORE expires quickly past handoff TTL (30s) when uncached.
            val callsBeforeExpiry = pluginResolveCalls.get()
            now += StreamResolvingDataSourceFactory.DEFAULT_NO_STORE_URL_HANDOFF_TTL_MS + 1_000L
            val freshReq = PlaybackStreamRequest(pluginA, "song-ephemeral-expiry", TranscodeProfile.WiFiDefault, qualityTier = AudioQualityTier.HIGH)
            runBlocking {
                composite.resolvePluginStream(freshReq)
                assertEquals(callsBeforeExpiry + 1, pluginResolveCalls.get())
                // Within 30s handoff window: reuses resolved URL cleanly (no double JS call during open)
                now += 5_000L
                composite.resolvePluginStream(freshReq)
                assertEquals(callsBeforeExpiry + 1, pluginResolveCalls.get())
                // Past 30s handoff window: re-resolves fresh ephemeral URL
                now += StreamResolvingDataSourceFactory.DEFAULT_NO_STORE_URL_HANDOFF_TTL_MS
                composite.resolvePluginStream(freshReq)
                assertEquals(callsBeforeExpiry + 2, pluginResolveCalls.get())
            }
        } finally {
            composite.close()
            subsonicScope.cancel()
        }
    }

    // --- OfflineDownloadManager: capability gating, stub persistence, headers, 403 re-resolve ---

    @Test
    fun offlineDownloadManager_checksSupportsDownloadPersistsSongStubAppliesHeadersAndReResolves403() = runBlocking {
        MockWebServer().use { cdnServer ->
            cdnServer.start()
            val payload = "PLUGIN_OFFLINE_AUDIO_BYTES_12345".toByteArray()
            cdnServer.enqueue(MockResponse().setResponseCode(403))
            cdnServer.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Length", payload.size.toString())
                    .setBody(Buffer().write(payload)),
            )

            val storageDirs = OfflineStorageDirs(
                offlineDownloadsDir = tempFolder.newFolder("plugin_offline"),
                streamCacheDir = tempFolder.newFolder("plugin_cache"),
            )
            val store = RecordingOfflineDownloadStore()
            var capabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(supportsDownload = false)
            val subsonicClientCalls = AtomicInteger(0)
            val subsonicClient = OkHttpClient.Builder()
                .addInterceptor {
                    subsonicClientCalls.incrementAndGet()
                    error("Plugin download must not use Subsonic client")
                }
                .build()
            val pluginClient = PluginOkHttpClientFactory.create("2.0.29")

            val resolveCount = AtomicInteger(0)
            val seenPayloads = mutableListOf<String?>()
            val resolver = object : StreamUrlResolver {
                override suspend fun resolveStream(
                    song: Song,
                    qualityTier: AudioQualityTier,
                    forceRefresh: Boolean,
                ): ResolvedStreamMedia {
                    val attempt = resolveCount.incrementAndGet()
                    seenPayloads += song.sourcePayloadJson
                    return ResolvedStreamMedia(
                        uri = cdnServer.url("/track-$attempt.flac").toString(),
                        headers = mapOf(
                            "Referer" to "https://plugin-cdn.example.test/",
                            "User-Agent" to "PluginDownloader/3.0",
                            "Cookie" to "auth=v$attempt",
                        ),
                        actualQuality = qualityTier,
                        cachePolicy = StreamCachePolicy.NO_STORE,
                    )
                }
            }

            val manager = OfflineDownloadManager(
                downloadStore = store,
                coverArtUrlProvider = NoOpCoverArtUrlProvider,
                streamingOkHttpClient = subsonicClient,
                streamCacheController = StreamCacheController(FakePrefixCache(), DynamicLruCacheEvictor(1024 * 1024), storageDirs),
                storageDirs = storageDirs,
                settingsRepository = InMemoryPlaybackSettingsRepo(PlaybackSettings(wifiOnlyDownloads = false)),
                networkStreamPolicy = MutableNetworkPolicy(isMetered = false),
                streamUrlResolver = resolver,
                sourceCapabilitiesLookup = { capabilities },
                pluginOkHttpClient = pluginClient,
            )

            val song = Song(
                id = "pl-song-1",
                serverId = pluginServerId,
                title = "Cloud Track",
                displayArtist = "Plugin Artist",
                suffix = "flac",
                sizeBytes = payload.size.toLong(),
                sourcePayloadJson = """{"trackHash":"h999"}""",
            )

            // 1. When supportsDownload == false, enqueue is cleanly ignored (0 records, 0 stubs, 0 HTTP).
            manager.enqueueSong(song, quality = OfflineDownloadQuality.ORIGINAL_LOSSLESS)
            delay(150L)
            assertNull(store.getDownload(pluginServerId, song.id))
            assertTrue(store.persistedStubs.isEmpty())
            assertEquals(0, cdnServer.requestCount)

            // 2. Enable supportsDownload -> persists stub, sends custom headers, re-resolves 403, completes!
            capabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(supportsDownload = true)
            manager.bindCompletedIndex(pluginServerId)
            manager.enqueueSong(song, quality = OfflineDownloadQuality.ORIGINAL_LOSSLESS)

            repeat(60) {
                if (store.getDownload(pluginServerId, song.id)?.status == DownloadStatus.COMPLETED) return@repeat
                delay(50L)
            }

            val record = store.getDownload(pluginServerId, song.id)
            assertNotNull(record)
            assertEquals(DownloadStatus.COMPLETED, record!!.status)
            assertEquals(1, store.persistedStubs.size)
            assertEquals("""{"trackHash":"h999"}""", store.persistedStubs.single().sourcePayloadJson)
            assertEquals(0, subsonicClientCalls.get())
            assertEquals(2, resolveCount.get())
            assertEquals(listOf("""{"trackHash":"h999"}""", """{"trackHash":"h999"}"""), seenPayloads)

            val req1 = requireNotNull(cdnServer.takeRequest(2, TimeUnit.SECONDS))
            val req2 = requireNotNull(cdnServer.takeRequest(2, TimeUnit.SECONDS))
            assertEquals("https://plugin-cdn.example.test/", req1.getHeader("Referer"))
            assertEquals("PluginDownloader/3.0", req1.getHeader("User-Agent"))
            assertEquals("auth=v1", req1.getHeader("Cookie"))
            assertEquals("auth=v2", req2.getHeader("Cookie"))

            val completedFile = manager.resolveCompletedOfflineFile(pluginServerId, song.id)
            assertNotNull(completedFile)
            assertArrayEquals(payload, completedFile!!.readBytes())
        }
    }

    // --- NextTrackStreamPreloader: supportsPreload, NO_STORE policy, qualityTier, no raw URL leak ---

    @Test
    fun nextTrackPreloader_respectsPluginSupportsPreloadAndNoStoreWithoutLeakingRawUrls() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val cache = FakePrefixCache()
        val executedRequests = mutableListOf<PlaybackStreamRequest>()
        val preparedSongs = mutableListOf<Song>()
        var capabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(
            supportsPreload = false,
            supportsStreamCache = true,
        )
        var allowPolicy = true

        val preloader = NextTrackStreamPreloader(
            cache = cache,
            executor = { req, _, _ -> executedRequests += req },
            offlineFileLookup = { _, _ -> null },
            isStreamCacheEnabled = { true },
            ioDispatcher = dispatcher,
            scope = scope,
            settleDelayMs = 1_500L,
            sourceCapabilitiesLookup = { capabilities },
            onPluginSongPrepared = { preparedSongs += it },
            pluginPreloadPolicyChecker = { allowPolicy },
        )

        val current = Song(id = "cur-1", serverId = pluginServerId, title = "Current", displayArtist = "A")
        val next = Song(
            id = "next-1",
            serverId = pluginServerId,
            title = "Next",
            displayArtist = "A",
            bitRateKbps = 320,
            suffix = "mp3",
            sourcePayloadJson = """{"id":"next-1"}""",
        )

        try {
            // 1. supportsPreload = false -> skipped
            preloader.updatePlaybackContext(
                NextTrackPreloadContext(
                    isReadyAndPlaying = true,
                    currentQueueItemId = "q0",
                    currentSong = current,
                    nextQueueItemId = "q1",
                    nextSong = next,
                    transcodeProfile = TranscodeProfile.WiFiDefault,
                    qualityTier = AudioQualityTier.HIGH,
                ),
            )
            advanceTimeBy(2_000L)
            runCurrent()
            assertTrue(executedRequests.isEmpty())

            // 2. supportsPreload = true, supportsStreamCache = false -> skipped
            capabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(
                supportsPreload = true,
                supportsStreamCache = false,
            )
            preloader.updatePlaybackContext(
                NextTrackPreloadContext(
                    isReadyAndPlaying = true,
                    currentQueueItemId = "q0",
                    currentSong = current,
                    nextQueueItemId = "q1",
                    nextSong = next,
                    transcodeProfile = TranscodeProfile.WiFiDefault,
                    qualityTier = AudioQualityTier.HIGH,
                ),
            )
            advanceTimeBy(2_000L)
            runCurrent()
            assertTrue(executedRequests.isEmpty())

            // 3. supportsPreload & supportsStreamCache = true, but per-stream policy is NO_STORE -> skipped
            capabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(
                supportsPreload = true,
                supportsStreamCache = true,
            )
            allowPolicy = false
            preloader.updatePlaybackContext(
                NextTrackPreloadContext(
                    isReadyAndPlaying = true,
                    currentQueueItemId = "q0",
                    currentSong = current,
                    nextQueueItemId = "q1",
                    nextSong = next,
                    transcodeProfile = TranscodeProfile.WiFiDefault,
                    qualityTier = AudioQualityTier.HIGH,
                ),
            )
            advanceTimeBy(2_000L)
            runCurrent()
            assertTrue(executedRequests.isEmpty())

            // 4. Policy allows disk cache -> executes with logical amplayer://stream + qualityTier!
            allowPolicy = true
            preloader.updatePlaybackContext(
                NextTrackPreloadContext(
                    isReadyAndPlaying = true,
                    currentQueueItemId = "q0",
                    currentSong = current,
                    nextQueueItemId = "q2",
                    nextSong = next,
                    transcodeProfile = TranscodeProfile.WiFiDefault,
                    qualityTier = AudioQualityTier.LOSSLESS,
                ),
            )
            advanceTimeBy(1_500L)
            runCurrent()
            assertEquals(1, executedRequests.size)
            val preloaded = executedRequests.single()
            assertEquals(AudioQualityTier.LOSSLESS, preloaded.qualityTier)
            assertEquals("audio:plugin:generic-test-plugin:next-1:raw:0:lossless", preloaded.cacheKey)
            assertTrue(PlaybackStreamUri.encode(preloaded).startsWith("amplayer://stream?"))
            assertEquals(next.sourcePayloadJson, preparedSongs.last().sourcePayloadJson)
        } finally {
            preloader.close()
            scope.cancel()
        }
    }

    @Test
    fun streamResolving_capturesTelemetryPerQualityTierAndForwardsCacheInvalidationToResolver() = runBlocking {
        val invalidated = mutableListOf<Pair<ServerId, String>>()
        val composite = newCompositeFactory(
            resolver = object : StreamUrlResolver {
                override suspend fun resolveStream(
                    song: Song,
                    qualityTier: AudioQualityTier,
                    forceRefresh: Boolean,
                ): ResolvedStreamMedia = when (qualityTier) {
                    AudioQualityTier.HI_RES -> ResolvedStreamMedia(
                        uri = "https://cdn.example.test/hires.flac",
                        actualQuality = AudioQualityTier.HI_RES,
                        mimeType = "audio/flac",
                        bitrateBps = 2_822_400,
                        sampleRateHz = 96_000,
                        bitDepth = 24,
                    )
                    else -> ResolvedStreamMedia(
                        uri = "https://cdn.example.test/std.mp3",
                        actualQuality = AudioQualityTier.STANDARD,
                        mimeType = "audio/mpeg",
                        bitrateBps = 128_000,
                        sampleRateHz = 44_100,
                        bitDepth = null,
                    )
                }

                override fun invalidateCachedStream(serverId: ServerId, songId: String) {
                    invalidated += serverId to songId
                }
            },
        )

        val hiResReq = PlaybackStreamRequest(pluginServerId, "trk-tel", qualityTier = AudioQualityTier.HI_RES)
        val stdReq = PlaybackStreamRequest(pluginServerId, "trk-tel", qualityTier = AudioQualityTier.STANDARD)

        composite.resolvePluginStream(hiResReq)
        composite.resolvePluginStream(stdReq)

        val hiResTelemetry = composite.peekResolvedStreamTelemetry(hiResReq)
        assertEquals(AudioQualityTier.HI_RES, hiResTelemetry?.actualQuality)
        assertEquals("audio/flac", hiResTelemetry?.mimeType)
        assertEquals(2_822_400, hiResTelemetry?.bitrateBps)
        assertEquals(96_000, hiResTelemetry?.sampleRateHz)
        assertEquals(24, hiResTelemetry?.bitDepth)

        val stdTelemetry = composite.peekResolvedStreamTelemetry(stdReq)
        assertEquals(AudioQualityTier.STANDARD, stdTelemetry?.actualQuality)
        assertEquals("audio/mpeg", stdTelemetry?.mimeType)
        assertEquals(128_000, stdTelemetry?.bitrateBps)
        assertNull(stdTelemetry?.bitDepth)

        // Bulk invalidation clears telemetry and forwards to StreamUrlResolver.
        composite.invalidateCachedStreams(pluginServerId)
        assertNull(composite.peekResolvedStreamTelemetry(hiResReq))
        assertNull(composite.peekResolvedStreamTelemetry(stdReq))
        assertTrue((pluginServerId to "trk-tel") in invalidated)

        // Unified routing marks plugin streams as direct source (not Subsonic-transcoded) even on DataSaver profile.
        val unified = UnifiedAudioDataSourceFactory(
            simpleCache = FakePrefixCache(),
            remoteUpstreamFactory = composite,
            offlineFileLookup = { _, _ -> null },
            isOfflineMode = { false },
            isStreamCacheEnabled = { false },
        )
        val pluginOnDataSaver = PlaybackStreamRequest(
            serverId = pluginServerId,
            songId = "trk-tel",
            transcodeProfile = TranscodeProfile.DataSaver,
            qualityTier = AudioQualityTier.HI_RES,
        )
        assertEquals(
            true,
            unified.resolvePlan(PlaybackStreamUri.encode(pluginOnDataSaver)).isSourceOriginal,
        )
        composite.close()
    }

    // --- Helpers ---

    private fun newCompositeFactory(
        resolver: StreamUrlResolver,
        capabilities: SourceCapabilities = SourceCapabilities.PLUGIN_DEFAULT,
        capabilitiesProvider: () -> SourceCapabilities = { capabilities },
        nowMs: () -> Long = { System.currentTimeMillis() },
    ): StreamResolvingDataSourceFactory {
        val subsonicFactory = SubsonicResolvingDataSourceFactory(
            upstreamFactory = DataSource.Factory { NoOpDataSource() },
            coverArtUrlProvider = NoOpCoverArtUrlProvider,
            serverRepository = null,
        )
        return StreamResolvingDataSourceFactory(
            subsonicFactory = subsonicFactory,
            pluginUpstreamFactory = DataSource.Factory { NoOpDataSource() },
            streamUrlResolver = resolver,
            sourceCapabilitiesLookup = { capabilitiesProvider() },
            nowMs = nowMs,
        )
    }

    private fun httpStatusException(code: Int): HttpDataSource.InvalidResponseCodeException {
        val ctor = HttpDataSource.InvalidResponseCodeException::class.java.getConstructor(
            Int::class.javaPrimitiveType,
            String::class.java,
            IOException::class.java,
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

    private class NoOpDataSource : BaseDataSource(true) {
        override fun open(dataSpec: DataSpec): Long = 0L
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int = C.RESULT_END_OF_INPUT
        override fun getUri(): Uri? = null
        override fun close() = Unit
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
    }

    private class FakeServerRepository(
        private val secrets: Map<ServerId, String>,
    ) : ServerRepository {
        private val _servers = MutableStateFlow<ImmutableList<ServerConfig>>(persistentListOf())
        override val servers: Flow<ImmutableList<ServerConfig>> = _servers
        override val activeServer: Flow<ServerConfig?> = _servers.map { it.firstOrNull { s -> s.isActive } ?: it.firstOrNull() }
        fun setServers(list: List<ServerConfig>) {
            _servers.value = list.toImmutableList()
        }
        override suspend fun saveLocalFolderServer(name: String, folderUri: String, existingId: ServerId?) =
            Result.failure<ServerConfig>(UnsupportedOperationException())
        override suspend fun setActiveServer(serverId: ServerId) = Unit
        override suspend fun deleteServer(serverId: ServerId) = Unit
        override suspend fun updateMusicFolder(serverId: ServerId, folderId: String?) = Unit
        override suspend fun getDecryptedSecret(serverId: ServerId): String? = secrets[serverId]
    }

    private class RecordingOfflineDownloadStore : OfflineDownloadStore {
        private val records = MutableStateFlow<Map<Pair<ServerId, String>, OfflineDownloadRecord>>(emptyMap())
        private val songsByKey = ConcurrentHashMap<Pair<ServerId, String>, Song>()
        val persistedStubs = mutableListOf<Song>()

        override fun observeAll(serverId: ServerId): Flow<ImmutableList<OfflineDownloadRecord>> =
            records.map { map -> map.values.filter { it.serverId == serverId }.toImmutableList() }

        override fun observeCompletedSongIds(serverId: ServerId): Flow<Set<String>> =
            records.map { map ->
                map.values.filter { it.serverId == serverId && it.status == DownloadStatus.COMPLETED }
                    .map { it.songId }
                    .toSet()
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
            records.update { map ->
                val cur = map[serverId to songId] ?: return@update map
                map + ((serverId to songId) to cur.copy(
                    status = DownloadStatus.COMPLETED,
                    localFilePath = localFilePath,
                    bytesDownloaded = totalBytes,
                    totalBytes = totalBytes,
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
            persistedStubs += song
            songsByKey.putIfAbsent(song.serverId to song.id, song)
        }

        override suspend fun getSong(serverId: ServerId, songId: String): Song? =
            songsByKey[serverId to songId]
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
        override suspend fun updateOfflineMode(enabled: Boolean) = Unit
        override suspend fun updateWifiOnlyDownloads(wifiOnly: Boolean) = Unit
        override suspend fun updateOfflineDownloadQuality(quality: OfflineDownloadQuality) = Unit
        override suspend fun updatePlaybackSpeed(speed: Float) = Unit
        override suspend fun updateLockPitch(lockPitch: Boolean) = Unit
        override suspend fun updateStatusBarLyricsEnabled(enabled: Boolean) = Unit
        override suspend fun updateSettings(transform: (PlaybackSettings) -> PlaybackSettings) {
            flow.update(transform)
        }
    }

    private class MutableNetworkPolicy(isMetered: Boolean) : NetworkStreamPolicy {
        private val meteredFlow = MutableStateFlow(isMetered)
        private val networkFlow = MutableStateFlow(true)
        override val isMetered: StateFlow<Boolean> = meteredFlow
        override val hasNetwork: StateFlow<Boolean> = networkFlow
        override fun currentProfile(settings: PlaybackSettings): TranscodeProfile =
            if (meteredFlow.value) settings.cellularProfile else settings.wifiProfile
    }

    private class FakePrefixCache : Cache {
        val cachedPrefixes = mutableMapOf<String, Long>()
        override fun getUid(): Long = 1L
        override fun release() = Unit
        override fun addListener(key: String, listener: Cache.Listener): NavigableSet<CacheSpan> = TreeSet()
        override fun removeListener(key: String, listener: Cache.Listener) = Unit
        override fun getCachedSpans(key: String): NavigableSet<CacheSpan> = TreeSet()
        override fun getKeys(): MutableSet<String> = cachedPrefixes.keys.toMutableSet()
        override fun getCacheSpace(): Long = cachedPrefixes.values.sum()
        override fun startReadWrite(key: String, position: Long, length: Long): CacheSpan =
            throw UnsupportedOperationException()
        override fun startReadWriteNonBlocking(key: String, position: Long, length: Long): CacheSpan? = null
        override fun startFile(key: String, position: Long, length: Long): File =
            throw UnsupportedOperationException()
        override fun commitFile(file: File, length: Long) = Unit
        override fun releaseHoleSpan(holeSpan: CacheSpan) = Unit
        override fun removeResource(key: String) {
            cachedPrefixes.remove(key)
        }
        override fun removeSpan(span: CacheSpan) = Unit
        override fun isCached(key: String, position: Long, length: Long): Boolean =
            position == 0L && (cachedPrefixes[key] ?: 0L) >= length
        override fun getCachedLength(key: String, position: Long, length: Long): Long {
            val prefix = cachedPrefixes[key] ?: 0L
            return if (position == 0L && prefix > 0L) minOf(prefix, length) else -length
        }
        override fun getCachedBytes(key: String, position: Long, length: Long): Long {
            val prefix = cachedPrefixes[key] ?: 0L
            return if (position == 0L) minOf(prefix, length) else 0L
        }
        override fun applyContentMetadataMutations(key: String, mutations: ContentMetadataMutations) = Unit
        override fun getContentMetadata(key: String): ContentMetadata = DefaultContentMetadata.EMPTY
    }

    /** File-backed in-memory Media3 Cache implementation for pure-JVM cross-source cache tests. */
    private class InMemorySimpleCache(
        private val rootDir: File,
    ) : Cache {
        private val payloadByKey = LinkedHashMap<String, ByteArray>()
        private val fileByKey = LinkedHashMap<String, File>()
        private val keyByFile = LinkedHashMap<File, String>()
        private val contentLengthByKey = LinkedHashMap<String, Long>()

        /**
         * Cache-first [DataSource.Factory] mirroring Media3 `CacheDataSource`:
         * - Complete cache hit -> reads straight from [payloadByKey] with ZERO upstream `open()`!
         * - Cache miss with non-null [upstream] -> opens upstream, streams bytes, and commits full
         *   payload into this [InMemorySimpleCache] under `dataSpec.key`.
         * - Cache miss with null [upstream] -> throws [IOException] (offline-only cache miss).
         */
        fun createCachingDataSourceFactory(upstream: DataSource.Factory?): DataSource.Factory = DataSource.Factory {
            object : BaseDataSource(upstream != null) {
                private var cachedData: ByteArray? = null
                private var cachedOffset = 0
                private var activeUpstream: DataSource? = null
                private var writeKey: String? = null
                private val writeBuffer = ByteArrayOutputStream()
                private var activeUri: Uri? = null

                override fun open(dataSpec: DataSpec): Long {
                    activeUri = dataSpec.uri
                    val key = dataSpec.key?.takeIf { it.isNotBlank() }
                        ?: AudioCacheKeyFactory.buildCacheKeyFromUri(dataSpec.uri.toString())
                    val existing = synchronized(this@InMemorySimpleCache) { payloadByKey[key] }
                    if (existing != null && dataSpec.position < existing.size) {
                        cachedData = existing
                        cachedOffset = dataSpec.position.toInt().coerceAtLeast(0)
                        return (existing.size - cachedOffset).toLong()
                    }
                    val upstreamFactory = upstream
                        ?: throw IOException("Offline cache miss for $key")
                    val delegate = upstreamFactory.createDataSource()
                    val length = delegate.open(dataSpec)
                    activeUpstream = delegate
                    writeKey = if (dataSpec.position == 0L) key else null
                    writeBuffer.reset()
                    return length
                }

                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    val hit = cachedData
                    if (hit != null) {
                        if (cachedOffset >= hit.size) return C.RESULT_END_OF_INPUT
                        val count = minOf(length, hit.size - cachedOffset)
                        System.arraycopy(hit, cachedOffset, buffer, offset, count)
                        cachedOffset += count
                        return count
                    }
                    val delegate = activeUpstream ?: return C.RESULT_END_OF_INPUT
                    val read = delegate.read(buffer, offset, length)
                    if (read > 0 && writeKey != null) {
                        writeBuffer.write(buffer, offset, read)
                    }
                    return read
                }

                override fun getUri(): Uri? = activeUpstream?.uri ?: activeUri

                override fun close() {
                    cachedData = null
                    val delegate = activeUpstream
                    activeUpstream = null
                    val keyToCommit = writeKey
                    writeKey = null
                    try {
                        delegate?.close()
                    } finally {
                        if (keyToCommit != null && writeBuffer.size() > 0) {
                            val bytes = writeBuffer.toByteArray()
                            val file = File(rootDir, "${keyToCommit.hashCode()}.cache").apply { writeBytes(bytes) }
                            synchronized(this@InMemorySimpleCache) {
                                payloadByKey[keyToCommit] = bytes
                                fileByKey[keyToCommit] = file
                                keyByFile[file] = keyToCommit
                                contentLengthByKey[keyToCommit] = bytes.size.toLong()
                            }
                        }
                    }
                }
            }
        }

        override fun getUid(): Long = 1L
        override fun release() = Unit
        override fun addListener(key: String, listener: Cache.Listener): NavigableSet<CacheSpan> = TreeSet()
        override fun removeListener(key: String, listener: Cache.Listener) = Unit

        @Synchronized
        override fun getCachedSpans(key: String): NavigableSet<CacheSpan> {
            val bytes = payloadByKey[key] ?: return TreeSet()
            val file = fileByKey[key] ?: return TreeSet()
            return TreeSet<CacheSpan>().apply {
                add(CacheSpan(key, 0L, bytes.size.toLong(), 1L, file))
            }
        }

        @Synchronized
        override fun getKeys(): MutableSet<String> = payloadByKey.keys.toMutableSet()

        @Synchronized
        override fun getCacheSpace(): Long = payloadByKey.values.sumOf { it.size.toLong() }

        @Synchronized
        override fun startReadWrite(key: String, position: Long, length: Long): CacheSpan {
            val bytes = payloadByKey[key]
            val file = fileByKey[key]
            return if (bytes != null && file != null && position < bytes.size) {
                CacheSpan(key, position, bytes.size - position, 1L, file)
            } else {
                CacheSpan(key, position, C.LENGTH_UNSET.toLong(), C.TIME_UNSET, null)
            }
        }

        override fun startReadWriteNonBlocking(key: String, position: Long, length: Long): CacheSpan? =
            startReadWrite(key, position, length)

        @Synchronized
        override fun startFile(key: String, position: Long, length: Long): File =
            File(rootDir, "${key.hashCode()}_$position.tmp").also { keyByFile[it] = key }

        @Synchronized
        override fun commitFile(file: File, length: Long) {
            val key = keyByFile[file] ?: return
            payloadByKey[key] = file.readBytes()
            fileByKey[key] = file
            contentLengthByKey[key] = length
        }

        override fun releaseHoleSpan(holeSpan: CacheSpan) = Unit

        @Synchronized
        override fun removeResource(key: String) {
            payloadByKey.remove(key)
            contentLengthByKey.remove(key)
            fileByKey.remove(key)?.let { f ->
                keyByFile.remove(f)
                f.delete()
            }
        }

        override fun removeSpan(span: CacheSpan) = Unit

        @Synchronized
        override fun isCached(key: String, position: Long, length: Long): Boolean {
            val size = payloadByKey[key]?.size?.toLong() ?: return false
            return position >= 0L && position + length <= size
        }

        @Synchronized
        override fun getCachedLength(key: String, position: Long, length: Long): Long {
            val size = payloadByKey[key]?.size?.toLong() ?: return -length
            if (position >= size) return -length
            return minOf(length, size - position)
        }

        @Synchronized
        override fun getCachedBytes(key: String, position: Long, length: Long): Long {
            val size = payloadByKey[key]?.size?.toLong() ?: return 0L
            if (position >= size) return 0L
            return minOf(length, size - position)
        }

        @Synchronized
        override fun applyContentMetadataMutations(key: String, mutations: ContentMetadataMutations) {
            val len = ContentMetadata.getContentLength(DefaultContentMetadata.EMPTY.copyWithMutationsApplied(mutations))
            if (len > 0L && len != C.LENGTH_UNSET.toLong()) {
                contentLengthByKey[key] = len
            }
        }

        @Synchronized
        override fun getContentMetadata(key: String): ContentMetadata {
            val len = contentLengthByKey[key] ?: return DefaultContentMetadata.EMPTY
            return DefaultContentMetadata.EMPTY.copyWithMutationsApplied(
                ContentMetadataMutations.setContentLength(ContentMetadataMutations(), len),
            )
        }
    }
}
