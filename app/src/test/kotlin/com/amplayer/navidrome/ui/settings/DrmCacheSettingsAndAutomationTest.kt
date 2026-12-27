package com.amplayer.navidrome.ui.settings

import com.amplayer.navidrome.automation.AppAutomationStateProvider
import com.amplayer.navidrome.automation.diagnostics.DrmCacheDiagnosticsSource
import com.amplayer.navidrome.automation.ui.StorageAutomationActionHandlers
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsGate
import com.amplayer.navidrome.core.model.CacheRefreshPreset
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerKind
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.amplayer.navidrome.core.playback.cache.EncryptedSegmentCacheStats
import com.amplayer.navidrome.ui.downloads.StorageStatsSnapshot
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class DrmCacheSettingsAndAutomationTest {

    @Before
    fun setUp() {
        DiagnosticsGate.reset()
    }

    @After
    fun tearDown() {
        DiagnosticsGate.reset()
    }

    @Test
    fun `SettingsAutomationContributor registers L1 targets and navigation edges for encrypted segment cache`() {
        val contributor = SettingsAutomationContributor()
        val targetsById = contributor.targets().associateBy { it.id }

        val quotaTarget = targetsById[SettingsAutomationContributor.TARGET_ENCRYPTED_SEGMENT_CACHE_QUOTA]
        assertNotNull(quotaTarget)
        assertEquals("button", quotaTarget!!.type)
        assertTrue("set_option" in quotaTarget.supportedActions)
        assertTrue("settings.storage" in quotaTarget.supportedVia)
        assertEquals(listOf("0", "256", "512", "1024", "2048"), quotaTarget.params.single().allowedValues)

        val clearTarget = targetsById[SettingsAutomationContributor.TARGET_ENCRYPTED_SEGMENT_CACHE_CLEAR]
        assertNotNull(clearTarget)
        assertEquals("button", clearTarget!!.type)
        assertTrue("click" in clearTarget.supportedActions)
        assertTrue("settings.storage" in clearTarget.supportedVia)

        val usageTarget = targetsById[SettingsAutomationContributor.TARGET_ENCRYPTED_SEGMENT_CACHE_USAGE]
        assertNotNull(usageTarget)
        assertEquals("custom", usageTarget!!.type)
        assertEquals(listOf("read", "scroll"), usageTarget.supportedActions)

        val edges = contributor.edges()
        assertTrue(edges.any { it.nodeId == SettingsAutomationContributor.TARGET_ENCRYPTED_SEGMENT_CACHE_QUOTA && it.parentId == "settings.storage" })
        assertTrue(edges.any { it.nodeId == SettingsAutomationContributor.TARGET_ENCRYPTED_SEGMENT_CACHE_CLEAR && it.parentId == "settings.storage" })
        assertTrue(edges.any { it.nodeId == SettingsAutomationContributor.TARGET_ENCRYPTED_SEGMENT_CACHE_USAGE && it.parentId == "settings.storage" })
    }

    @Test
    fun `StorageAutomationActionHandlers parses valid encrypted segment cache quota options and rejects invalid input`() {
        assertEquals(0, StorageAutomationActionHandlers.parseQuotaOptionMb("0"))
        assertEquals(0, StorageAutomationActionHandlers.parseQuotaOptionMb("Off"))
        assertEquals(256, StorageAutomationActionHandlers.parseQuotaOptionMb("256"))
        assertEquals(512, StorageAutomationActionHandlers.parseQuotaOptionMb("512 MB"))
        assertEquals(1024, StorageAutomationActionHandlers.parseQuotaOptionMb("1GB"))
        assertEquals(2048, StorageAutomationActionHandlers.parseQuotaOptionMb("2gb"))
        assertNull(StorageAutomationActionHandlers.parseQuotaOptionMb("-1"))
        assertNull(StorageAutomationActionHandlers.parseQuotaOptionMb("999"))
        assertNull(StorageAutomationActionHandlers.parseQuotaOptionMb("invalid"))
    }

    @Test
    fun `resolveSettingsStorageDisplayState maps encrypted segment cache quota, usage, clearing, and freed feedback`() {
        val display = resolveSettingsStorageDisplayState(
            activeServer = ServerConfig(
                id = ServerId.forPlugin("applemusic@main"),
                name = "Apple",
                primaryUrl = "",
                username = "",
                kind = ServerKind.PLUGIN,
            ),
            activeServerDisplayName = "Apple",
            serverCount = 1,
            playbackSettings = PlaybackSettings(encryptedSegmentCacheQuotaMb = 1024),
            storageStats = StorageStatsSnapshot(
                encryptedSegmentCacheBytes = 42_000_000L,
                isClearingEncryptedSegmentCache = false,
                lastEncryptedSegmentCacheFreedBytes = 12_000_000L,
            ),
            perSourceStats = PerSourceStorageUiState(),
            clearFeedback = SettingsStorageClearFeedbackSnapshot(),
            otherCacheLimitMb = 512,
            cacheRefreshPreset = CacheRefreshPreset.STANDARD,
        )
        assertEquals(1024, display.encryptedSegmentCacheQuotaMb)
        assertEquals(42_000_000L, display.displayEncryptedSegmentBytes)
        assertFalse(display.isClearingEncryptedSegmentCache)
        assertEquals(12_000_000L, display.lastEncryptedSegmentFreedBytes)
    }

    @Test
    fun `DrmCacheDiagnosticsSource enforces DiagnosticsGate idle zero-cost and strictly redacted snapshot`() = runTest {
        val providerCalls = AtomicInteger(0)
        val source = DrmCacheDiagnosticsSource(
            statsProvider = {
                providerCalls.incrementAndGet()
                EncryptedSegmentCacheStats(
                    hitCount = 18L,
                    missCount = 6L,
                    bypassCount = 9L,
                    prewarmHitCount = 5L,
                    prewarmDiskSkipCount = 4L,
                    prewarmAttemptCount = 7L,
                    drmPrewarmSuccessCount = 3L,
                    drmPrewarmReleaseCount = 2L,
                    bytesUsed = 128L * 1024L * 1024L,
                    quotaBytes = 512L * 1024L * 1024L,
                    entryCount = 24,
                )
            },
        )
        assertEquals(DrmCacheDiagnosticsSource.SOURCE_ID, source.descriptor.id)
        assertEquals(DiagnosticsGate.BIT_PLAYBACK, source.descriptor.gateBit)

        // Gate OFF -> active=false, zero statsProvider invocations (zero idle overhead)
        val offRaw = source.collectSnapshotJson("corr-off", 4096)
        assertEquals("Stats provider must not be invoked when DiagnosticsGate is disabled", 0, providerCalls.get())
        val offJson = Json.parseToJsonElement(offRaw).jsonObject
        assertFalse(offJson["active"]!!.jsonPrimitive.boolean)
        assertFalse(offJson["cacheEnabled"]!!.jsonPrimitive.boolean)
        assertEquals(0L, offJson["segmentHitCount"]!!.jsonPrimitive.long)
        assertEquals(0L, offJson["bytesUsed"]!!.jsonPrimitive.long)

        // Gate ON -> reports redacted counters and byte sizes only
        DiagnosticsGate.enable(DiagnosticsGate.BIT_PLAYBACK)
        val onRaw = source.collectSnapshotJson("corr-on", 4096)
        assertEquals(1, providerCalls.get())
        val onJson = Json.parseToJsonElement(onRaw).jsonObject
        assertTrue(onJson["active"]!!.jsonPrimitive.boolean)
        assertTrue(onJson["cacheEnabled"]!!.jsonPrimitive.boolean)
        assertEquals("corr-on", onJson["correlationId"]!!.jsonPrimitive.content)
        assertEquals(18L, onJson["segmentHitCount"]!!.jsonPrimitive.long)
        assertEquals(6L, onJson["segmentMissCount"]!!.jsonPrimitive.long)
        assertEquals(9L, onJson["segmentBypassCount"]!!.jsonPrimitive.long)
        assertEquals(5L, onJson["prewarmHitCount"]!!.jsonPrimitive.long)
        assertEquals(4L, onJson["prewarmDiskSkipCount"]!!.jsonPrimitive.long)
        assertEquals(7L, onJson["prewarmAttemptCount"]!!.jsonPrimitive.long)
        assertEquals(3L, onJson["drmPrewarmSuccessCount"]!!.jsonPrimitive.long)
        assertEquals(2L, onJson["drmPrewarmReleaseCount"]!!.jsonPrimitive.long)
        assertEquals(0.75, onJson["hitRatio"]!!.jsonPrimitive.double, 0.0001)
        assertEquals(128L * 1024L * 1024L, onJson["bytesUsed"]!!.jsonPrimitive.long)
        assertEquals(512L * 1024L * 1024L, onJson["quotaBytes"]!!.jsonPrimitive.long)
        assertEquals(24, onJson["entryCount"]!!.jsonPrimitive.int)

        // Strict redaction check: zero sensitive keys/content
        val lower = onRaw.lowercase()
        for (forbidden in listOf("http://", "https://", "songid", "songtitle", "cookie", "authorization", "token", "serverid", "account")) {
            assertFalse("Diagnostics JSON must never include '$forbidden': $onRaw", lower.contains(forbidden))
        }
    }

    @Test
    fun `AppAutomationStateProvider exposes encrypted segment cache quota and used bytes extras`() {
        val stateProvider = AppAutomationStateProvider(
            activeServerIdProvider = { ServerId.forPlugin("applemusic@main") },
            sessionEpochProvider = { 2L },
            playbackStateProvider = { PlaybackUiState() },
            currentRouteProvider = { "settings.storage" },
            encryptedSegmentCacheQuotaBytesProvider = { 512L * 1024L * 1024L },
            encryptedSegmentCacheUsedBytesProvider = { 16L * 1024L * 1024L },
        )
        val snapshot = stateProvider.currentHostState()
        assertEquals(
            (512L * 1024L * 1024L).toString(),
            snapshot.extras[AppAutomationStateProvider.EXTRA_ENCRYPTED_SEGMENT_CACHE_QUOTA_BYTES],
        )
        assertEquals(
            (16L * 1024L * 1024L).toString(),
            snapshot.extras[AppAutomationStateProvider.EXTRA_ENCRYPTED_SEGMENT_CACHE_USED_BYTES],
        )
    }
}
