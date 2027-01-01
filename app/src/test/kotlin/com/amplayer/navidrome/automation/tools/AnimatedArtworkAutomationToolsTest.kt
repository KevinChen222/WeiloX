package com.amplayer.navidrome.automation.tools

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageBitmapConfig
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import com.amplayer.navidrome.core.automation.protocol.AutomationErrorCodes
import com.amplayer.navidrome.core.automation.protocol.AutomationJson
import com.amplayer.navidrome.core.automation.registry.AutomationToolRequest
import com.amplayer.navidrome.core.automation.registry.ToolRegistry
import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.automation.session.AdbAutomationSessionManager
import com.amplayer.navidrome.core.automation.session.MonotonicClock
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkTestFaultPolicy
import com.amplayer.navidrome.core.source.AnimatedArtworkSourceKind
import com.amplayer.navidrome.core.source.PluginAnimatedArtworkSpec
import com.amplayer.navidrome.data.AnimatedArtworkPrefsSnapshot
import com.amplayer.navidrome.ui.artwork.AnimatedArtworkLiveHandoffSlot
import com.amplayer.navidrome.ui.artwork.AnimatedArtworkResolver
import com.amplayer.navidrome.ui.artwork.AnimatedArtworkWarmCache
import com.amplayer.navidrome.ui.artwork.NowPlayingAnimatedArtworkHandoffSlot
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class AnimatedArtworkAutomationToolsTest {

    @get:Rule
    val tempFolder: TemporaryFolder = TemporaryFolder()

    private class FakeSessionClock(var nowMs: Long = 10_000L) : MonotonicClock {
        override fun elapsedRealtimeMillis(): Long = nowMs
    }

    private val policyClockMs = AtomicLong(1_000L)

    @Before
    fun setUp() {
        AnimatedArtworkTestFaultPolicy.clear()
        policyClockMs.set(1_000L)
        AnimatedArtworkTestFaultPolicy.setClockForTesting { policyClockMs.get() }
    }

    @After
    fun tearDown() {
        AnimatedArtworkTestFaultPolicy.clear()
        AnimatedArtworkTestFaultPolicy.resetClockForTesting()
    }

    private fun fakeImageBitmap(): ImageBitmap = object : ImageBitmap {
        override val width: Int = 8
        override val height: Int = 8
        override val config = ImageBitmapConfig.Argb8888
        override val colorSpace = ColorSpaces.Srgb
        override val hasAlpha: Boolean = true
        override fun readPixels(
            buffer: IntArray, startX: Int, startY: Int, width: Int, height: Int, bufferOffset: Int, stride: Int,
        ) = Unit
        override fun prepareToDraw() = Unit
    }

    @Test
    fun `both tools strictly require UI_ACT and DIAGNOSTICS scopes in ToolRegistry`() = runTest {
        val clock = FakeSessionClock()
        val sessionManager = AdbAutomationSessionManager(clock).apply {
            startSession(setOf(AdbAutomationScope.UI_ACT, AdbAutomationScope.DIAGNOSTICS))
        }
        val noOpBackend = object : AnimatedArtworkClearCacheBackend {
            override suspend fun clearAllLayers() = AnimatedArtworkClearLayerResult(
                bytesBefore = 1024L,
                bytesAfter = 0L,
                decoderReleased = true,
                liveHandoffCleared = true,
                playerHandoffCleared = true,
                resolverCacheCleared = true,
                warmCacheCleared = true,
                diskCacheCleared = true,
            )
        }
        val clearTool = AnimatedArtworkClearCacheTool(noOpBackend)
        val faultTool = AnimatedArtworkFaultInjectTool(sessionManager)
        val registry = ToolRegistry.createForTesting(setOf(clearTool, faultTool))

        val required = setOf(AdbAutomationScope.UI_ACT.wireName, AdbAutomationScope.DIAGNOSTICS.wireName)
        assertEquals(required, clearTool.descriptor.requiredScopes.toSet())
        assertEquals(required, faultTool.descriptor.requiredScopes.toSet())

        // Missing DIAGNOSTICS -> SCOPE_DENIED
        val clearNoDiag = registry.invokeTool(
            AutomationToolRequest("req-1", AnimatedArtworkToolNames.CLEAR_CACHE),
            grantedScopes = setOf(AdbAutomationScope.UI_ACT),
        )
        assertFalse(clearNoDiag.ok)
        assertEquals(AutomationErrorCodes.SCOPE_DENIED, clearNoDiag.errorCode)

        // Missing UI_ACT -> SCOPE_DENIED
        val faultNoAct = registry.invokeTool(
            AutomationToolRequest("req-2", AnimatedArtworkToolNames.FAULT_INJECT, mapOf("metadataDelayMs" to "200")),
            grantedScopes = setOf(AdbAutomationScope.DIAGNOSTICS),
        )
        assertFalse(faultNoAct.ok)
        assertEquals(AutomationErrorCodes.SCOPE_DENIED, faultNoAct.errorCode)
        assertNull("Denied fault_inject must not mutate policy", AnimatedArtworkTestFaultPolicy.currentConfigOrNull())

        // Both UI_ACT + DIAGNOSTICS -> succeeds
        val clearOk = registry.invokeTool(
            AutomationToolRequest("req-3", AnimatedArtworkToolNames.CLEAR_CACHE),
            grantedScopes = setOf(AdbAutomationScope.UI_ACT, AdbAutomationScope.DIAGNOSTICS),
        )
        assertTrue(clearOk.ok)

        val faultOk = registry.invokeTool(
            AutomationToolRequest("req-4", AnimatedArtworkToolNames.FAULT_INJECT, mapOf("metadataDelayMs" to "250")),
            grantedScopes = setOf(AdbAutomationScope.UI_ACT, AdbAutomationScope.DIAGNOSTICS),
        )
        assertTrue(faultOk.ok)
        assertEquals(250L, AnimatedArtworkTestFaultPolicy.currentMetadataDelayMs())
    }

    @Test
    fun `clear_cache atomically releases decoder first and wipes liveHandoff playerHandoff resolver warmCache and diskCache`() = runTest {
        val cacheDir = tempFolder.newFolder("animated_artwork_cache")
        val mediaFile = File(File(cacheDir, "media").apply { mkdirs() }, "seg0.exo").apply { writeBytes(ByteArray(2048)) }
        val albumDir = tempFolder.newFolder("AlbumDir")
        val sidecar = File(albumDir, "animated_cover.mp4").apply { writeBytes(ByteArray(64)) }
        val songFile = File(albumDir, "01.flac").apply { writeBytes(ByteArray(16)) }

        val serverId = ServerId("${ServerId.LOCAL_PREFIX}1")
        val album = Album(id = "alb-clear-1", serverId = serverId, title = "Lover", displayArtist = "Artist")
        val songs = listOf(Song(id = "s-1", serverId = serverId, albumId = album.id, title = "Track 1", displayArtist = "Artist", path = songFile.absolutePath))
        val prefs = AnimatedArtworkPrefsSnapshot(enabled = true)
        val spec = PluginAnimatedArtworkSpec(
            squareVideoUrl = sidecar.toURI().toString(),
            mimeType = "video/mp4",
            sourceKind = AnimatedArtworkSourceKind.LOCAL_SIDECAR,
        )

        val warmCache = AnimatedArtworkWarmCache(cacheRootDir = cacheDir, isVideoDiskCached = { true }, persistAsync = false)
        var resolverFetches = 0
        val resolver = AnimatedArtworkResolver(
            sourceRegistryProvider = { null },
            externalHttpFetcher = { null },
            localSidecarResolver = { _, _ -> resolverFetches++; spec },
            warmCache = warmCache,
        )
        val liveHandoff = AnimatedArtworkLiveHandoffSlot()
        val playerHandoff = NowPlayingAnimatedArtworkHandoffSlot()

        // Populate every layer.
        val token = Any()
        liveHandoff.register(token, "local_folder:1:alb-clear-1", spec.squareVideoUrl, { fakeImageBitmap() }, null)
        playerHandoff.register(token, "local_folder:1:alb-clear-1", fakeImageBitmap())
        assertNotNull(resolver.resolve(album, songs, prefs, isWifiConnected = true))
        assertEquals(1, resolverFetches)
        warmCache.recordWarmPosterForTest(album, songs, prefs, spec, fakeImageBitmap(), diskPosterBytes = ByteArray(512), isTrueFirstFrame = true)
        assertNotNull(resolver.peekCachedSync(album, songs, prefs, includePoster = true))
        assertTrue(mediaFile.exists())

        val order = mutableListOf<String>()
        val backend = object : AnimatedArtworkClearCacheBackend {
            override suspend fun clearAllLayers(): AnimatedArtworkClearLayerResult {
                val bytesBefore = cacheDir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
                order += "release_decoder"
                liveHandoff.clear()
                order += "clear_live_handoff"
                playerHandoff.clear()
                order += "clear_player_handoff"
                resolver.clearCache()
                order += "clear_resolver_and_warm"
                cacheDir.deleteRecursively()
                order += "clear_disk_cache"
                val bytesAfter = if (cacheDir.exists()) cacheDir.walkTopDown().filter { it.isFile }.sumOf { it.length() } else 0L
                return AnimatedArtworkClearLayerResult(
                    bytesBefore = bytesBefore,
                    bytesAfter = bytesAfter,
                    decoderReleased = true,
                    liveHandoffCleared = true,
                    playerHandoffCleared = true,
                    resolverCacheCleared = true,
                    warmCacheCleared = true,
                    diskCacheCleared = true,
                )
            }
        }

        // Active fault policy should remain intact unless resetFaultPolicy=true.
        AnimatedArtworkTestFaultPolicy.configure(metadataDelayMs = 400L)
        val clearTool = AnimatedArtworkClearCacheTool(backend)
        val res = clearTool.invoke(AutomationToolRequest("req-clear-1", AnimatedArtworkToolNames.CLEAR_CACHE))
        assertTrue(res.ok)
        assertTrue(res.mutationCommitted)

        val parsed = AutomationJson.decodeFromString<AnimatedArtworkClearCacheResponse>(res.payloadJson)
        assertTrue(parsed.ok)
        assertTrue("Expected freedBytes >= 2560, was ${parsed.freedBytes}", parsed.freedBytes >= 2560L)
        assertEquals(0L, parsed.bytesAfter)
        assertTrue(parsed.decoderReleased)
        assertTrue(parsed.liveHandoffCleared)
        assertTrue(parsed.playerHandoffCleared)
        assertTrue(parsed.resolverCacheCleared)
        assertTrue(parsed.warmCacheCleared)
        assertTrue(parsed.diskCacheCleared)
        assertFalse(parsed.faultPolicyReset)
        assertEquals(
            listOf("release_decoder", "clear_live_handoff", "clear_player_handoff", "clear_resolver_and_warm", "clear_disk_cache"),
            order,
        )
        assertNull(liveHandoff.peekFor("local_folder:1:alb-clear-1"))
        assertNull(playerHandoff.peekFor("local_folder:1:alb-clear-1"))
        assertNull(resolver.peekCachedSync(album, songs, prefs, includePoster = true))
        assertFalse(cacheDir.exists())
        assertEquals(400L, AnimatedArtworkTestFaultPolicy.currentMetadataDelayMs())

        // Re-resolving must miss cache and invoke underlying fetcher again.
        assertNotNull(resolver.resolve(album, songs, prefs, isWifiConnected = true))
        assertEquals(2, resolverFetches)

        // With resetFaultPolicy=true, policy is also cleared.
        val resWithReset = clearTool.invoke(
            AutomationToolRequest("req-clear-2", AnimatedArtworkToolNames.CLEAR_CACHE, mapOf("resetFaultPolicy" to "true")),
        )
        assertTrue(resWithReset.ok)
        assertNull(AnimatedArtworkTestFaultPolicy.currentConfigOrNull())
    }

    @Test
    fun `fault_inject enforces 60s TTL cap auto-expires auto-clears on session revocation and resets cleanly`() = runTest {
        val clock = FakeSessionClock()
        val sessionManager = AdbAutomationSessionManager(clock).apply {
            startSession(setOf(AdbAutomationScope.UI_ACT, AdbAutomationScope.DIAGNOSTICS))
        }
        val faultTool = AnimatedArtworkFaultInjectTool(sessionManager)

        // Production default: null / zero-overhead.
        assertNull(AnimatedArtworkTestFaultPolicy.currentConfigOrNull())
        assertEquals(0L, AnimatedArtworkTestFaultPolicy.currentMetadataDelayMs())
        assertFalse(AnimatedArtworkTestFaultPolicy.hasActiveVideoFault())
        assertNull(AnimatedArtworkTestFaultPolicy.consumeVideoOpenDecision())

        // Requesting TTL > 60_000ms must clamp strictly to 60_000ms.
        val configureRes = faultTool.invoke(
            AutomationToolRequest(
                requestId = "req-fault-1",
                toolId = AnimatedArtworkToolNames.FAULT_INJECT,
                arguments = mapOf(
                    "metadataDelayMs" to "1200",
                    "videoOpenDelayMs" to "800",
                    "failNextVideoLoads" to "2",
                    "ttlMs" to "999999",
                ),
            ),
        )
        assertTrue(configureRes.ok)
        val cfgDto = AutomationJson.decodeFromString<AnimatedArtworkFaultInjectResponse>(configureRes.payloadJson)
        assertTrue(cfgDto.active)
        assertEquals(1200L, cfgDto.metadataDelayMs)
        assertEquals(800L, cfgDto.videoOpenDelayMs)
        assertEquals(2, cfgDto.failNextVideoLoads)
        assertEquals(2, cfgDto.remainingVideoLoadFailures)
        assertEquals(AnimatedArtworkTestFaultPolicy.MAX_TTL_MS, cfgDto.ttlMs)
        assertTrue(AnimatedArtworkTestFaultPolicy.hasActiveVideoFault())

        // Consume 2 forced video failures, then 3rd open succeeds with delay only.
        val first = AnimatedArtworkTestFaultPolicy.consumeVideoOpenDecision()
        assertNotNull(first)
        assertTrue(first!!.failOpen)
        assertEquals(800L, first.delayMs)

        val second = AnimatedArtworkTestFaultPolicy.consumeVideoOpenDecision()
        assertNotNull(second)
        assertTrue(second!!.failOpen)

        val third = AnimatedArtworkTestFaultPolicy.consumeVideoOpenDecision()
        assertNotNull(third)
        assertFalse(third!!.failOpen)
        assertEquals(800L, third.delayMs)

        // Advance clock past 60_000ms TTL -> policy auto-expires and clears.
        policyClockMs.addAndGet(AnimatedArtworkTestFaultPolicy.MAX_TTL_MS)
        assertNull(AnimatedArtworkTestFaultPolicy.currentConfigOrNull())
        assertEquals(0L, AnimatedArtworkTestFaultPolicy.currentMetadataDelayMs())
        assertFalse(AnimatedArtworkTestFaultPolicy.hasActiveVideoFault())
        assertNull(AnimatedArtworkTestFaultPolicy.consumeVideoOpenDecision())

        // Re-enable fault injection, then revoke session -> revocation listener immediately clears policy.
        val reEnable = faultTool.invoke(
            AutomationToolRequest(
                requestId = "req-fault-2",
                toolId = AnimatedArtworkToolNames.FAULT_INJECT,
                arguments = mapOf("metadataDelayMs" to "500", "failNextVideoLoads" to "1", "ttlMs" to "30000"),
            ),
        )
        assertTrue(reEnable.ok)
        assertNotNull(AnimatedArtworkTestFaultPolicy.currentConfigOrNull())

        sessionManager.revokeSession("test_ended")
        assertNull("Session revocation must immediately clear fault policy", AnimatedArtworkTestFaultPolicy.currentConfigOrNull())
        assertFalse(AnimatedArtworkTestFaultPolicy.hasActiveVideoFault())

        // Invoking fault_inject while session is inactive must fail with SESSION_INACTIVE.
        val inactiveRes = faultTool.invoke(
            AutomationToolRequest("req-fault-3", AnimatedArtworkToolNames.FAULT_INJECT, mapOf("metadataDelayMs" to "500")),
        )
        assertFalse(inactiveRes.ok)
        assertEquals(AutomationErrorCodes.SESSION_INACTIVE, inactiveRes.errorCode)
        assertNull(AnimatedArtworkTestFaultPolicy.currentConfigOrNull())

        // Restart session, enable fault, then explicit reset=true clears immediately.
        sessionManager.startSession(setOf(AdbAutomationScope.UI_ACT, AdbAutomationScope.DIAGNOSTICS))
        assertTrue(
            faultTool.invoke(
                AutomationToolRequest("req-fault-4", AnimatedArtworkToolNames.FAULT_INJECT, mapOf("videoOpenDelayMs" to "600")),
            ).ok,
        )
        assertTrue(AnimatedArtworkTestFaultPolicy.hasActiveVideoFault())

        val resetRes = faultTool.invoke(
            AutomationToolRequest("req-fault-5", AnimatedArtworkToolNames.FAULT_INJECT, mapOf("reset" to "true")),
        )
        assertTrue(resetRes.ok)
        val resetDto = AutomationJson.decodeFromString<AnimatedArtworkFaultInjectResponse>(resetRes.payloadJson)
        assertFalse(resetDto.active)
        assertTrue(resetDto.reset)
        assertNull(AnimatedArtworkTestFaultPolicy.currentConfigOrNull())

        // Invalid negative delay rejected with BAD_REQUEST.
        val badArg = faultTool.invoke(
            AutomationToolRequest("req-fault-6", AnimatedArtworkToolNames.FAULT_INJECT, mapOf("metadataDelayMs" to "-5")),
        )
        assertFalse(badArg.ok)
        assertEquals(AutomationErrorCodes.BAD_REQUEST, badArg.errorCode)
    }

    @Test
    fun `AnimatedArtworkResolver applies metadataDelayMs on cold resolve and zero delay when policy is null`() = runTest {
        val serverId = ServerId("${ServerId.LOCAL_PREFIX}1")
        val album = Album(id = "alb-delay-1", serverId = serverId, title = "Delay Test", displayArtist = "Artist")
        val prefs = AnimatedArtworkPrefsSnapshot(enabled = true)
        val spec = PluginAnimatedArtworkSpec(
            squareVideoUrl = "file:///tmp/fake_animated.mp4",
            mimeType = "video/mp4",
            sourceKind = AnimatedArtworkSourceKind.LOCAL_SIDECAR,
        )
        val resolver = AnimatedArtworkResolver(
            sourceRegistryProvider = { null },
            externalHttpFetcher = { null },
            localSidecarResolver = { _, _ -> spec },
            warmCache = null,
        )

        // Default null policy -> 0ms virtual delay.
        val t0 = currentTime
        assertNotNull(resolver.resolve(album, emptyList(), prefs, isWifiConnected = true))
        assertEquals(0L, currentTime - t0)

        // Clear cache + configure metadataDelayMs = 750ms -> cold resolve delays by 750ms.
        resolver.clearCache()
        AnimatedArtworkTestFaultPolicy.configure(metadataDelayMs = 750L, ttlMs = 10_000L)
        val t1 = currentTime
        assertNotNull(resolver.resolve(album, emptyList(), prefs, isWifiConnected = true))
        assertEquals(750L, currentTime - t1)

        // Cached hit skips resolveUncached -> 0ms delay even while fault policy is still active.
        val t2 = currentTime
        assertNotNull(resolver.resolve(album, emptyList(), prefs, isWifiConnected = true))
        assertEquals(0L, currentTime - t2)
    }
}
