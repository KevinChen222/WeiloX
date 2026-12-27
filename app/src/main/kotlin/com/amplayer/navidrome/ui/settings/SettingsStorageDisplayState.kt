package com.amplayer.navidrome.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.amplayer.navidrome.core.model.CacheRefreshPreset
import com.amplayer.navidrome.core.model.OtherCacheUsageBreakdown
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.ui.downloads.StorageStatsSnapshot
import com.amplayer.navidrome.ui.server.displayName
import kotlinx.collections.immutable.ImmutableList

internal enum class SettingsStorageClearScope {
    NONE,
    GLOBAL,
    SCOPED,
}

@Immutable
internal data class SettingsStorageClearFeedbackSnapshot(
    val streamClearScope: SettingsStorageClearScope = SettingsStorageClearScope.GLOBAL,
    val scopedStreamSourceId: ServerId? = null,
    val otherClearScope: SettingsStorageClearScope = SettingsStorageClearScope.GLOBAL,
    val scopedOtherSourceId: ServerId? = null,
    val lastGlobalOtherSnapshotFreedBytes: Long = 0L,
)

internal class SettingsStorageClearFeedbackState {
    var streamClearScope by mutableStateOf(SettingsStorageClearScope.GLOBAL)
        private set
    var scopedStreamSourceId by mutableStateOf<ServerId?>(null)
        private set
    var otherClearScope by mutableStateOf(SettingsStorageClearScope.GLOBAL)
        private set
    var scopedOtherSourceId by mutableStateOf<ServerId?>(null)
        private set
    var lastGlobalOtherSnapshotFreedBytes by mutableLongStateOf(0L)
        private set

    private var lastObservedSourceId: ServerId? = null
    private var hasObservedSource: Boolean = false

    val lastStreamClearWasScoped: Boolean
        get() = streamClearScope == SettingsStorageClearScope.SCOPED

    val lastOtherClearWasScoped: Boolean
        get() = otherClearScope == SettingsStorageClearScope.SCOPED

    fun recordScopedStreamClear(sourceId: ServerId) {
        streamClearScope = SettingsStorageClearScope.SCOPED
        scopedStreamSourceId = sourceId
    }

    fun recordGlobalStreamClear() {
        streamClearScope = SettingsStorageClearScope.GLOBAL
        scopedStreamSourceId = null
    }

    fun recordScopedOtherClear(sourceId: ServerId) {
        otherClearScope = SettingsStorageClearScope.SCOPED
        scopedOtherSourceId = sourceId
    }

    fun recordGlobalOtherClear(pluginSnapshotBytes: Long) {
        otherClearScope = SettingsStorageClearScope.GLOBAL
        scopedOtherSourceId = null
        lastGlobalOtherSnapshotFreedBytes = pluginSnapshotBytes
    }

    fun onActiveSourceChanged(nextSourceId: ServerId?): Boolean {
        val previousSourceId = lastObservedSourceId
        val hadPrevious = hasObservedSource
        lastObservedSourceId = nextSourceId
        hasObservedSource = true
        if (!hadPrevious || previousSourceId == nextSourceId) return false

        if (streamClearScope == SettingsStorageClearScope.SCOPED && scopedStreamSourceId != nextSourceId) {
            streamClearScope = SettingsStorageClearScope.NONE
            scopedStreamSourceId = null
        }
        if (otherClearScope == SettingsStorageClearScope.SCOPED && scopedOtherSourceId != nextSourceId) {
            otherClearScope = SettingsStorageClearScope.NONE
            scopedOtherSourceId = null
        }
        return true
    }

    fun snapshot(): SettingsStorageClearFeedbackSnapshot = SettingsStorageClearFeedbackSnapshot(
        streamClearScope = streamClearScope,
        scopedStreamSourceId = scopedStreamSourceId,
        otherClearScope = otherClearScope,
        scopedOtherSourceId = scopedOtherSourceId,
        lastGlobalOtherSnapshotFreedBytes = lastGlobalOtherSnapshotFreedBytes,
    )
}

@Immutable
internal data class SettingsStorageDisplayState(
    val activeSourceId: ServerId?,
    val activeSourceName: String?,
    val isActiveSourcePlugin: Boolean,
    val isActiveSourceSubsonic: Boolean,
    val supportsCatalogIndexRebuild: Boolean = isActiveSourceSubsonic,
    val effectiveSourceCount: Int,
    val offlineMode: Boolean,
    val streamCacheQuotaMb: Int,
    val encryptedSegmentCacheQuotaMb: Int = PlaybackSettings.DEFAULT_ENCRYPTED_SEGMENT_CACHE_QUOTA_MB,
    val otherCacheLimitMb: Int,
    val cacheRefreshPreset: CacheRefreshPreset,
    val displayStreamBytes: Long,
    val displayEncryptedSegmentBytes: Long = 0L,
    val displayOtherBytes: Long,
    val activeStreamBytes: Long,
    val activeOtherBytes: Long,
    val streamSourcesWithCacheCount: Int,
    val otherSourcesWithCacheCount: Int,
    val streamUsageBySource: ImmutableList<SourceCacheUsageItem>,
    val otherUsageBySource: ImmutableList<SourceCacheUsageItem>,
    val otherCacheBreakdown: OtherCacheUsageBreakdown,
    val offlineDownloadsBytes: Long,
    val pluginSnapshotBytes: Long,
    val isClearingStreamCache: Boolean,
    val isClearingEncryptedSegmentCache: Boolean = false,
    val isClearingOtherCache: Boolean,
    val lastStreamFreedBytes: Long?,
    val lastStreamFreedScopeLabel: String?,
    val lastEncryptedSegmentFreedBytes: Long? = null,
    val lastOtherFreedBytes: Long?,
    val lastOtherFreedScopeLabel: String?,
)

@Immutable
internal data class SettingsStorageRefreshKey(
    val storageStatsGeneration: Long,
    val activeServerId: ServerId?,
)

internal class SettingsStorageRefreshTracker {
    private var lastRequestedKey: SettingsStorageRefreshKey? = null

    fun shouldRefresh(key: SettingsStorageRefreshKey): Boolean {
        if (lastRequestedKey == key) return false
        lastRequestedKey = key
        return true
    }

    fun reset() {
        lastRequestedKey = null
    }
}

internal fun resolveSettingsStorageDisplayState(
    activeServer: ServerConfig?,
    activeServerDisplayName: String?,
    serverCount: Int,
    playbackSettings: PlaybackSettings,
    storageStats: StorageStatsSnapshot,
    perSourceStats: PerSourceStorageUiState,
    clearFeedback: SettingsStorageClearFeedbackSnapshot,
    otherCacheLimitMb: Int,
    cacheRefreshPreset: CacheRefreshPreset,
    activeServerSupportsFullCatalogSync: Boolean = activeServer != null && activeServer.isSubsonic,
): SettingsStorageDisplayState {
    val effectiveSourceCount = maxOf(serverCount, perSourceStats.totalConfiguredSourceCount)
    val activeSourceId = activeServer?.id ?: perSourceStats.activeSourceId
    val activeSourceName = resolveActiveSourceDisplayName(
        activeServer = activeServer,
        activeServerDisplayName = activeServerDisplayName,
        perSourceStats = perSourceStats,
    )
    val displayStreamBytes = if (perSourceStats.generation > 0L) {
        perSourceStats.totalStreamCacheBytes
    } else {
        storageStats.streamCacheBytes
    }
    val displayOtherBytes = storageStats.otherCacheBytes + perSourceStats.totalPluginSnapshotBytes
    val activeStreamBytes = if (activeSourceId != null) {
        perSourceStats.streamUsageBySource.firstOrNull { it.serverId == activeSourceId }?.bytes ?: 0L
    } else {
        0L
    }
    val activeOtherBytes = if (activeSourceId != null) {
        perSourceStats.otherUsageBySource.firstOrNull { it.serverId == activeSourceId }?.bytes ?: 0L
    } else {
        0L
    }

    val streamScopedMatchesActive = clearFeedback.scopedStreamSourceId == null ||
        clearFeedback.scopedStreamSourceId == activeSourceId
    val lastStreamFreedBytes = when (clearFeedback.streamClearScope) {
        SettingsStorageClearScope.SCOPED ->
            if (streamScopedMatchesActive) perSourceStats.lastScopedStreamFreedBytes else null
        SettingsStorageClearScope.GLOBAL ->
            storageStats.lastStreamCacheFreedBytes
        SettingsStorageClearScope.NONE -> null
    }
    val lastStreamFreedScopeLabel = if (
        clearFeedback.streamClearScope == SettingsStorageClearScope.SCOPED && streamScopedMatchesActive
    ) {
        perSourceStats.lastScopedStreamSourceName
    } else {
        null
    }

    val otherScopedMatchesActive = clearFeedback.scopedOtherSourceId == null ||
        clearFeedback.scopedOtherSourceId == activeSourceId
    val lastOtherFreedBytes = when (clearFeedback.otherClearScope) {
        SettingsStorageClearScope.SCOPED ->
            if (otherScopedMatchesActive) perSourceStats.lastScopedOtherFreedBytes else null
        SettingsStorageClearScope.GLOBAL ->
            storageStats.lastOtherCacheFreedBytes?.let {
                it + clearFeedback.lastGlobalOtherSnapshotFreedBytes
            }
        SettingsStorageClearScope.NONE -> null
    }
    val lastOtherFreedScopeLabel = if (
        clearFeedback.otherClearScope == SettingsStorageClearScope.SCOPED && otherScopedMatchesActive
    ) {
        perSourceStats.lastScopedOtherSourceName
    } else {
        null
    }

    return SettingsStorageDisplayState(
        activeSourceId = activeSourceId,
        activeSourceName = activeSourceName,
        isActiveSourcePlugin = activeServer?.isPlugin == true,
        isActiveSourceSubsonic = activeServer != null && activeServer.isSubsonic,
        supportsCatalogIndexRebuild = activeServer != null && !activeServer.isLocalFolder &&
            (activeServer.isSubsonic || activeServerSupportsFullCatalogSync),
        effectiveSourceCount = effectiveSourceCount,
        offlineMode = playbackSettings.offlineMode,
        streamCacheQuotaMb = playbackSettings.cacheSizeLimitMb,
        encryptedSegmentCacheQuotaMb = playbackSettings.encryptedSegmentCacheQuotaMb,
        otherCacheLimitMb = otherCacheLimitMb,
        cacheRefreshPreset = cacheRefreshPreset,
        displayStreamBytes = displayStreamBytes,
        displayEncryptedSegmentBytes = storageStats.encryptedSegmentCacheBytes,
        displayOtherBytes = displayOtherBytes,
        activeStreamBytes = activeStreamBytes,
        activeOtherBytes = activeOtherBytes,
        streamSourcesWithCacheCount = perSourceStats.streamUsageBySource.size,
        otherSourcesWithCacheCount = perSourceStats.otherUsageBySource.size,
        streamUsageBySource = perSourceStats.streamUsageBySource,
        otherUsageBySource = perSourceStats.otherUsageBySource,
        otherCacheBreakdown = storageStats.otherCacheBreakdown,
        offlineDownloadsBytes = storageStats.offlineDownloadsBytes,
        pluginSnapshotBytes = perSourceStats.totalPluginSnapshotBytes,
        isClearingStreamCache = storageStats.isClearingStreamCache || perSourceStats.isClearingStreamForSource,
        isClearingEncryptedSegmentCache = storageStats.isClearingEncryptedSegmentCache,
        isClearingOtherCache = storageStats.isClearingOtherCache || perSourceStats.isClearingOtherForSource,
        lastStreamFreedBytes = lastStreamFreedBytes,
        lastStreamFreedScopeLabel = lastStreamFreedScopeLabel,
        lastEncryptedSegmentFreedBytes = storageStats.lastEncryptedSegmentCacheFreedBytes,
        lastOtherFreedBytes = lastOtherFreedBytes,
        lastOtherFreedScopeLabel = lastOtherFreedScopeLabel,
    )
}

private fun resolveActiveSourceDisplayName(
    activeServer: ServerConfig?,
    activeServerDisplayName: String?,
    perSourceStats: PerSourceStorageUiState,
): String? {
    activeServerDisplayName?.takeIf { it.isNotBlank() }?.let { return it }
    if (activeServer == null) {
        return perSourceStats.activeSourceName?.takeIf { it.isNotBlank() }
    }
    if (perSourceStats.activeSourceId == activeServer.id) {
        perSourceStats.activeSourceName?.takeIf { it.isNotBlank() }?.let { return it }
    }
    return perSourceStats.streamUsageBySource
        .firstOrNull { it.serverId == activeServer.id }
        ?.displayName
        ?.takeIf { it.isNotBlank() }
        ?: perSourceStats.otherUsageBySource
            .firstOrNull { it.serverId == activeServer.id }
            ?.displayName
            ?.takeIf { it.isNotBlank() }
}

@Composable
internal fun rememberSettingsStorageClearFeedbackState(
    activeServerId: ServerId?,
    onSourceSwitched: () -> Unit = {},
): SettingsStorageClearFeedbackState {
    val state = remember { SettingsStorageClearFeedbackState() }
    LaunchedEffect(activeServerId) {
        if (state.onActiveSourceChanged(activeServerId)) {
            onSourceSwitched()
        }
    }
    return state
}

@Composable
internal fun rememberSettingsStorageDisplayState(
    activeServer: ServerConfig?,
    serverCount: Int,
    playbackSettings: PlaybackSettings,
    storageStats: StorageStatsSnapshot,
    perSourceStats: PerSourceStorageUiState,
    clearFeedbackState: SettingsStorageClearFeedbackState,
    otherCacheLimitMb: Int,
    cacheRefreshPreset: CacheRefreshPreset,
    activeServerSupportsFullCatalogSync: Boolean = activeServer != null && activeServer.isSubsonic,
): SettingsStorageDisplayState = resolveSettingsStorageDisplayState(
    activeServer = activeServer,
    activeServerDisplayName = activeServer?.displayName(),
    serverCount = serverCount,
    playbackSettings = playbackSettings,
    storageStats = storageStats,
    perSourceStats = perSourceStats,
    clearFeedback = clearFeedbackState.snapshot(),
    otherCacheLimitMb = otherCacheLimitMb,
    cacheRefreshPreset = cacheRefreshPreset,
    activeServerSupportsFullCatalogSync = activeServerSupportsFullCatalogSync,
)

@Composable
internal fun SettingsStorageRefreshEffect(
    ownerKey: Any?,
    storageStatsGeneration: Long,
    activeServerId: ServerId?,
    onRefresh: () -> Unit,
) {
    val tracker = remember(ownerKey) { SettingsStorageRefreshTracker() }
    val refreshKey = SettingsStorageRefreshKey(
        storageStatsGeneration = storageStatsGeneration,
        activeServerId = activeServerId,
    )
    LaunchedEffect(ownerKey, refreshKey) {
        if (ownerKey != null && tracker.shouldRefresh(refreshKey)) {
            onRefresh()
        }
    }
}
