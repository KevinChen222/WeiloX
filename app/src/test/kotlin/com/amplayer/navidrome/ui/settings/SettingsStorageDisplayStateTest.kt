package com.amplayer.navidrome.ui.settings

import com.amplayer.navidrome.core.model.CacheRefreshPreset
import com.amplayer.navidrome.core.model.OtherCacheUsageBreakdown
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerKind
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.ui.downloads.StorageStatsSnapshot
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsStorageDisplayStateTest {

    private val nasId = ServerId("srv-nas")
    private val pluginId = ServerId.forPlugin("sample_cloud")
    private val thirdId = ServerId("srv-third")

    private val nasServer = ServerConfig(
        id = nasId,
        name = "Home NAS",
        primaryUrl = "https://nas.example.com",
        username = "alice",
        kind = ServerKind.SUBSONIC,
    )

    private val pluginServer = ServerConfig(
        id = pluginId,
        name = "Sample Cloud",
        primaryUrl = "",
        username = "",
        kind = ServerKind.PLUGIN,
    )

    @Test
    fun preInitGenerationZeroFallsBackToGlobalStreamBytesAndPostInitUsesPerSourceTotal() {
        val storageStats = StorageStatsSnapshot(
            streamCacheBytes = 42_000_000L,
            offlineDownloadsBytes = 120_000_000L,
            otherCacheBreakdown = OtherCacheUsageBreakdown(
                remoteArtworkBytes = 6_000_000L,
                metadataBytes = 2_000_000L,
            ),
            statsGeneration = 1L,
        )
        val preInitPerSource = PerSourceStorageUiState(
            totalStreamCacheBytes = 0L,
            totalPluginSnapshotBytes = 0L,
            generation = 0L,
        )

        val preInitDisplay = resolveSettingsStorageDisplayState(
            activeServer = nasServer,
            activeServerDisplayName = nasServer.name,
            serverCount = 1,
            playbackSettings = PlaybackSettings(cacheSizeLimitMb = 1024),
            storageStats = storageStats,
            perSourceStats = preInitPerSource,
            clearFeedback = SettingsStorageClearFeedbackSnapshot(),
            otherCacheLimitMb = 512,
            cacheRefreshPreset = CacheRefreshPreset.STANDARD,
        )

        assertEquals(42_000_000L, preInitDisplay.displayStreamBytes)
        assertEquals(8_000_000L, preInitDisplay.displayOtherBytes)
        assertEquals(1, preInitDisplay.effectiveSourceCount)

        val postInitPerSource = PerSourceStorageUiState(
            streamUsageBySource = persistentListOf(
                SourceCacheUsageItem(nasId, "Home NAS", isActive = true, isPlugin = false, bytes = 35_000_000L),
            ),
            totalStreamCacheBytes = 35_000_000L,
            totalPluginSnapshotBytes = 3_500_000L,
            activeSourceId = nasId,
            activeSourceName = "Home NAS",
            totalConfiguredSourceCount = 1,
            generation = 1L,
        )

        val postInitDisplay = resolveSettingsStorageDisplayState(
            activeServer = nasServer,
            activeServerDisplayName = nasServer.name,
            serverCount = 1,
            playbackSettings = PlaybackSettings(cacheSizeLimitMb = 1024),
            storageStats = storageStats,
            perSourceStats = postInitPerSource,
            clearFeedback = SettingsStorageClearFeedbackSnapshot(),
            otherCacheLimitMb = 512,
            cacheRefreshPreset = CacheRefreshPreset.STANDARD,
        )

        assertEquals(35_000_000L, postInitDisplay.displayStreamBytes)
        assertEquals(11_500_000L, postInitDisplay.displayOtherBytes)
        assertEquals(35_000_000L, postInitDisplay.activeStreamBytes)
    }

    @Test
    fun singleAndMultiSourceSwitchingResolvesActiveSourceAndNeverLeaksStaleSourceName() {
        val perSourceStats = PerSourceStorageUiState(
            streamUsageBySource = persistentListOf(
                SourceCacheUsageItem(nasId, "Home NAS", isActive = true, isPlugin = false, bytes = 25_000_000L),
                SourceCacheUsageItem(pluginId, "Sample Cloud", isActive = false, isPlugin = true, bytes = 15_000_000L),
            ),
            otherUsageBySource = persistentListOf(
                SourceCacheUsageItem(nasId, "Home NAS", isActive = true, isPlugin = false, bytes = 9_000_000L),
                SourceCacheUsageItem(pluginId, "Sample Cloud", isActive = false, isPlugin = true, bytes = 4_000_000L),
            ),
            totalStreamCacheBytes = 40_000_000L,
            totalPluginSnapshotBytes = 1_500_000L,
            activeSourceId = nasId,
            activeSourceName = "Home NAS",
            totalConfiguredSourceCount = 3,
            generation = 2L,
        )

        val sourceADisplay = resolveSettingsStorageDisplayState(
            activeServer = nasServer,
            activeServerDisplayName = "Home NAS",
            serverCount = 2,
            playbackSettings = PlaybackSettings(),
            storageStats = StorageStatsSnapshot(),
            perSourceStats = perSourceStats,
            clearFeedback = SettingsStorageClearFeedbackSnapshot(),
            otherCacheLimitMb = 512,
            cacheRefreshPreset = CacheRefreshPreset.STANDARD,
        )
        assertEquals(nasId, sourceADisplay.activeSourceId)
        assertEquals("Home NAS", sourceADisplay.activeSourceName)
        assertEquals(3, sourceADisplay.effectiveSourceCount)
        assertEquals(25_000_000L, sourceADisplay.activeStreamBytes)
        assertEquals(9_000_000L, sourceADisplay.activeOtherBytes)
        assertFalse(sourceADisplay.isActiveSourcePlugin)
        assertTrue(sourceADisplay.isActiveSourceSubsonic)

        val sourceBDisplay = resolveSettingsStorageDisplayState(
            activeServer = pluginServer,
            activeServerDisplayName = "Sample Cloud",
            serverCount = 2,
            playbackSettings = PlaybackSettings(),
            storageStats = StorageStatsSnapshot(),
            perSourceStats = perSourceStats,
            clearFeedback = SettingsStorageClearFeedbackSnapshot(),
            otherCacheLimitMb = 512,
            cacheRefreshPreset = CacheRefreshPreset.STANDARD,
        )
        assertEquals(pluginId, sourceBDisplay.activeSourceId)
        assertEquals("Sample Cloud", sourceBDisplay.activeSourceName)
        assertEquals(15_000_000L, sourceBDisplay.activeStreamBytes)
        assertEquals(4_000_000L, sourceBDisplay.activeOtherBytes)
        assertTrue(sourceBDisplay.isActiveSourcePlugin)
        assertFalse(sourceBDisplay.isActiveSourceSubsonic)

        // Blank server displayName falls back to matching usage item when perSourceStats.activeSourceId is stale.
        val blankNameFromUsage = resolveSettingsStorageDisplayState(
            activeServer = pluginServer,
            activeServerDisplayName = "  ",
            serverCount = 2,
            playbackSettings = PlaybackSettings(),
            storageStats = StorageStatsSnapshot(),
            perSourceStats = perSourceStats,
            clearFeedback = SettingsStorageClearFeedbackSnapshot(),
            otherCacheLimitMb = 512,
            cacheRefreshPreset = CacheRefreshPreset.STANDARD,
        )
        assertEquals(pluginId, blankNameFromUsage.activeSourceId)
        assertEquals("Sample Cloud", blankNameFromUsage.activeSourceName)

        // Missing server in stats map with blank displayName never leaks stale Source A name and reports 0 B.
        val missingServerDisplay = resolveSettingsStorageDisplayState(
            activeServer = ServerConfig(
                id = thirdId,
                name = "Third Server",
                primaryUrl = "https://third.example.com",
                username = "bob",
            ),
            activeServerDisplayName = "",
            serverCount = 3,
            playbackSettings = PlaybackSettings(),
            storageStats = StorageStatsSnapshot(),
            perSourceStats = perSourceStats,
            clearFeedback = SettingsStorageClearFeedbackSnapshot(),
            otherCacheLimitMb = 512,
            cacheRefreshPreset = CacheRefreshPreset.STANDARD,
        )
        assertEquals(thirdId, missingServerDisplay.activeSourceId)
        assertNull(missingServerDisplay.activeSourceName)
        assertEquals(0L, missingServerDisplay.activeStreamBytes)
        assertEquals(0L, missingServerDisplay.activeOtherBytes)

        // Null activeServer falls back cleanly to perSourceStats active source metadata.
        val nullActiveDisplay = resolveSettingsStorageDisplayState(
            activeServer = null,
            activeServerDisplayName = null,
            serverCount = 0,
            playbackSettings = PlaybackSettings(),
            storageStats = StorageStatsSnapshot(),
            perSourceStats = perSourceStats,
            clearFeedback = SettingsStorageClearFeedbackSnapshot(),
            otherCacheLimitMb = 512,
            cacheRefreshPreset = CacheRefreshPreset.STANDARD,
        )
        assertEquals(nasId, nullActiveDisplay.activeSourceId)
        assertEquals("Home NAS", nullActiveDisplay.activeSourceName)
        assertEquals(25_000_000L, nullActiveDisplay.activeStreamBytes)
    }

    @Test
    fun streamOtherAndPluginSnapshotBytesAggregateAccurately() {
        val breakdown = OtherCacheUsageBreakdown(
            remoteArtworkBytes = 10_000_000L,
            localPreviewBytes = 2_000_000L,
            metadataBytes = 3_000_000L,
            lyricsBytes = 1_000_000L,
            probeBytes = 500_000L,
        )
        val storageStats = StorageStatsSnapshot(
            streamCacheBytes = 18_000_000L,
            offlineDownloadsBytes = 90_000_000L,
            otherCacheBreakdown = breakdown,
            statsGeneration = 3L,
        )
        val perSourceStats = PerSourceStorageUiState(
            streamUsageBySource = persistentListOf(
                SourceCacheUsageItem(nasId, "Home NAS", isActive = false, isPlugin = false, bytes = 12_000_000L),
                SourceCacheUsageItem(pluginId, "Sample Cloud", isActive = true, isPlugin = true, bytes = 9_000_000L),
            ),
            otherUsageBySource = persistentListOf(
                SourceCacheUsageItem(pluginId, "Sample Cloud", isActive = true, isPlugin = true, bytes = 7_500_000L),
            ),
            totalStreamCacheBytes = 21_000_000L,
            totalPluginSnapshotBytes = 2_500_000L,
            activeSourceId = pluginId,
            activeSourceName = "Sample Cloud",
            totalConfiguredSourceCount = 2,
            generation = 4L,
        )

        val display = resolveSettingsStorageDisplayState(
            activeServer = pluginServer,
            activeServerDisplayName = "Sample Cloud",
            serverCount = 2,
            playbackSettings = PlaybackSettings(offlineMode = true, cacheSizeLimitMb = 2048),
            storageStats = storageStats,
            perSourceStats = perSourceStats,
            clearFeedback = SettingsStorageClearFeedbackSnapshot(),
            otherCacheLimitMb = 1024,
            cacheRefreshPreset = CacheRefreshPreset.FAST,
        )

        assertEquals(21_000_000L, display.displayStreamBytes)
        // OtherCacheUsageBreakdown.totalOtherCacheBytes excludes preserved local previews (10 + 3 + 1 + 0.5 MB) + 2.5 MB snapshots = 17.0 MB.
        assertEquals(17_000_000L, display.displayOtherBytes)
        assertEquals(2_500_000L, display.pluginSnapshotBytes)
        assertEquals(90_000_000L, display.offlineDownloadsBytes)
        assertEquals(breakdown, display.otherCacheBreakdown)
        assertEquals(2, display.streamSourcesWithCacheCount)
        assertEquals(1, display.otherSourcesWithCacheCount)
        assertTrue(display.offlineMode)
        assertEquals(2048, display.streamCacheQuotaMb)
        assertEquals(1024, display.otherCacheLimitMb)
        assertEquals(CacheRefreshPreset.FAST, display.cacheRefreshPreset)
    }

    @Test
    fun clearFeedbackPreservesLocalFeedbackAndIsolatesStaleFeedbackOnSourceSwitch() {
        val feedback = SettingsStorageClearFeedbackState()
        feedback.onActiveSourceChanged(nasId)

        val storageStats = StorageStatsSnapshot(
            lastStreamCacheFreedBytes = 5_000_000L,
            lastOtherCacheFreedBytes = 4_000_000L,
        )
        val perSourceStats = PerSourceStorageUiState(
            lastScopedStreamFreedBytes = 12_000_000L,
            lastScopedStreamSourceName = "Home NAS",
            lastScopedOtherFreedBytes = 6_000_000L,
            lastScopedOtherSourceName = "Home NAS",
            totalPluginSnapshotBytes = 1_500_000L,
            generation = 2L,
        )

        // Global clear feedback includes plugin snapshot bytes for other cache.
        feedback.recordGlobalStreamClear()
        feedback.recordGlobalOtherClear(pluginSnapshotBytes = 1_500_000L)
        val globalDisplay = resolveSettingsStorageDisplayState(
            activeServer = nasServer,
            activeServerDisplayName = "Home NAS",
            serverCount = 2,
            playbackSettings = PlaybackSettings(),
            storageStats = storageStats,
            perSourceStats = perSourceStats,
            clearFeedback = feedback.snapshot(),
            otherCacheLimitMb = 512,
            cacheRefreshPreset = CacheRefreshPreset.STANDARD,
        )
        assertEquals(5_000_000L, globalDisplay.lastStreamFreedBytes)
        assertNull(globalDisplay.lastStreamFreedScopeLabel)
        assertEquals(5_500_000L, globalDisplay.lastOtherFreedBytes)
        assertNull(globalDisplay.lastOtherFreedScopeLabel)

        // Scoped clear on Source A shows Source A feedback on Source A.
        feedback.recordScopedStreamClear(nasId)
        feedback.recordScopedOtherClear(nasId)
        feedback.onActiveSourceChanged(nasId)
        assertTrue(feedback.lastStreamClearWasScoped)
        assertTrue(feedback.lastOtherClearWasScoped)

        val scopedOnADisplay = resolveSettingsStorageDisplayState(
            activeServer = nasServer,
            activeServerDisplayName = "Home NAS",
            serverCount = 2,
            playbackSettings = PlaybackSettings(),
            storageStats = storageStats,
            perSourceStats = perSourceStats,
            clearFeedback = feedback.snapshot(),
            otherCacheLimitMb = 512,
            cacheRefreshPreset = CacheRefreshPreset.STANDARD,
        )
        assertEquals(12_000_000L, scopedOnADisplay.lastStreamFreedBytes)
        assertEquals("Home NAS", scopedOnADisplay.lastStreamFreedScopeLabel)
        assertEquals(6_000_000L, scopedOnADisplay.lastOtherFreedBytes)
        assertEquals("Home NAS", scopedOnADisplay.lastOtherFreedScopeLabel)

        // Frame-0 switch A -> B suppresses Source A scoped feedback immediately even before effect fires.
        val frameZeroSwitchToB = resolveSettingsStorageDisplayState(
            activeServer = pluginServer,
            activeServerDisplayName = "Sample Cloud",
            serverCount = 2,
            playbackSettings = PlaybackSettings(),
            storageStats = storageStats,
            perSourceStats = perSourceStats,
            clearFeedback = feedback.snapshot(),
            otherCacheLimitMb = 512,
            cacheRefreshPreset = CacheRefreshPreset.STANDARD,
        )
        assertNull(frameZeroSwitchToB.lastStreamFreedBytes)
        assertNull(frameZeroSwitchToB.lastStreamFreedScopeLabel)
        assertNull(frameZeroSwitchToB.lastOtherFreedBytes)
        assertNull(frameZeroSwitchToB.lastOtherFreedScopeLabel)

        // After onActiveSourceChanged(B), switching back B -> A does not resurrect stale Source A feedback.
        feedback.onActiveSourceChanged(pluginId)
        assertFalse(feedback.lastStreamClearWasScoped)
        assertFalse(feedback.lastOtherClearWasScoped)

        feedback.onActiveSourceChanged(nasId)
        val returnToADisplay = resolveSettingsStorageDisplayState(
            activeServer = nasServer,
            activeServerDisplayName = "Home NAS",
            serverCount = 2,
            playbackSettings = PlaybackSettings(),
            storageStats = storageStats,
            perSourceStats = perSourceStats,
            clearFeedback = feedback.snapshot(),
            otherCacheLimitMb = 512,
            cacheRefreshPreset = CacheRefreshPreset.STANDARD,
        )
        assertNull(returnToADisplay.lastStreamFreedBytes)
        assertNull(returnToADisplay.lastStreamFreedScopeLabel)
        assertNull(returnToADisplay.lastOtherFreedBytes)
        assertNull(returnToADisplay.lastOtherFreedScopeLabel)
    }

    @Test
    fun refreshTrackerDeduplicatesRecompositionAndTriggersOnSourceOrGenerationChange() {
        val tracker = SettingsStorageRefreshTracker()

        val initialKey = SettingsStorageRefreshKey(storageStatsGeneration = 1L, activeServerId = nasId)
        assertTrue(tracker.shouldRefresh(initialKey))
        // Repeated recompositions with unchanged key never fire duplicate refresh requests.
        assertFalse(tracker.shouldRefresh(initialKey))
        assertFalse(tracker.shouldRefresh(SettingsStorageRefreshKey(storageStatsGeneration = 1L, activeServerId = nasId)))

        // Source switch A -> B fires exactly once.
        val switchToBKey = SettingsStorageRefreshKey(storageStatsGeneration = 1L, activeServerId = pluginId)
        assertTrue(tracker.shouldRefresh(switchToBKey))
        assertFalse(tracker.shouldRefresh(switchToBKey))

        // Returning from Downloads increments storageStatsGeneration -> fires exactly once.
        val afterDownloadsReturnKey = SettingsStorageRefreshKey(storageStatsGeneration = 2L, activeServerId = pluginId)
        assertTrue(tracker.shouldRefresh(afterDownloadsReturnKey))
        assertFalse(tracker.shouldRefresh(afterDownloadsReturnKey))

        // Re-entering Settings resets tracker -> refreshes cleanly even for same key.
        tracker.reset()
        assertTrue(tracker.shouldRefresh(afterDownloadsReturnKey))
        assertFalse(tracker.shouldRefresh(afterDownloadsReturnKey))
    }
}
