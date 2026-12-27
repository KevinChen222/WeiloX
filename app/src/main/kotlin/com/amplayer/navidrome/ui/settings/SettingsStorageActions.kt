package com.amplayer.navidrome.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import com.amplayer.navidrome.core.model.CacheRefreshPreset
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.ui.UiSettingsViewModel
import com.amplayer.navidrome.ui.downloads.DownloadsViewModel

@Immutable
data class SettingsStorageActions(
    val setOfflineMode: (Boolean) -> Unit = {},
    val setCacheSizeLimitMb: (Int) -> Unit = {},
    val setEncryptedSegmentCacheQuotaMb: (Int) -> Unit = {},
    val setOtherCacheLimitMb: (Int) -> Unit = {},
    val setCacheRefreshPreset: (CacheRefreshPreset) -> Unit = {},
    val clearGlobalStreamCache: () -> Unit = {},
    val clearEncryptedSegmentCache: () -> Unit = {},
    val clearGlobalOtherCache: () -> Unit = {},
    val clearAllPluginSnapshotCache: () -> Unit = {},
    val openDownloads: () -> Unit = {},
    val requestRebuildIndex: () -> Unit = {},
    val clearStreamCacheForServer: (ServerId, String?) -> Unit = { _, _ -> },
    val clearOtherCacheForServer: (ServerId, String?) -> Unit = { _, _ -> },
    val refreshPerSourceStorageStats: () -> Unit = {},
    val clearScopedStorageFeedback: () -> Unit = {},
    val hasPerSourceStorageOwner: Boolean = false,
    val canClearScopedStreamCache: Boolean = false,
    val canClearScopedOtherCache: Boolean = false,
)

internal fun bindSettingsStorageActions(
    perSourceStorageViewModel: UiSettingsViewModel?,
    onSetOfflineMode: (Boolean) -> Unit,
    onSetCacheSizeLimitMb: (Int) -> Unit,
    onSetOtherCacheLimitMb: (Int) -> Unit,
    onSetCacheRefreshPreset: (CacheRefreshPreset) -> Unit,
    onClearGlobalStreamCache: () -> Unit,
    onClearGlobalOtherCache: () -> Unit,
    onRefreshStorageStats: () -> Unit,
    onOpenDownloads: () -> Unit,
    onRequestRebuildIndex: () -> Unit,
    onSetEncryptedSegmentCacheQuotaMb: (Int) -> Unit = {},
    onClearEncryptedSegmentCache: () -> Unit = {},
): SettingsStorageActions {
    val hasOwner = perSourceStorageViewModel != null
    return SettingsStorageActions(
        setOfflineMode = onSetOfflineMode,
        setCacheSizeLimitMb = onSetCacheSizeLimitMb,
        setEncryptedSegmentCacheQuotaMb = onSetEncryptedSegmentCacheQuotaMb,
        setOtherCacheLimitMb = onSetOtherCacheLimitMb,
        setCacheRefreshPreset = onSetCacheRefreshPreset,
        clearGlobalStreamCache = onClearGlobalStreamCache,
        clearEncryptedSegmentCache = onClearEncryptedSegmentCache,
        clearGlobalOtherCache = onClearGlobalOtherCache,
        clearAllPluginSnapshotCache = {
            perSourceStorageViewModel?.clearAllPluginSnapshotCache()
        },
        openDownloads = onOpenDownloads,
        requestRebuildIndex = onRequestRebuildIndex,
        clearStreamCacheForServer = { serverId, displayName ->
            perSourceStorageViewModel?.clearStreamCacheForServer(
                serverId = serverId,
                displayName = displayName,
                onCompleted = onRefreshStorageStats,
            )
        },
        clearOtherCacheForServer = { serverId, displayName ->
            perSourceStorageViewModel?.clearOtherCacheForServer(
                serverId = serverId,
                displayName = displayName,
                onCompleted = onRefreshStorageStats,
            )
        },
        refreshPerSourceStorageStats = if (perSourceStorageViewModel != null) {
            perSourceStorageViewModel::refreshPerSourceStorageStats
        } else {
            {}
        },
        clearScopedStorageFeedback = if (perSourceStorageViewModel != null) {
            perSourceStorageViewModel::clearScopedStorageFeedback
        } else {
            {}
        },
        hasPerSourceStorageOwner = hasOwner,
        canClearScopedStreamCache = hasOwner,
        canClearScopedOtherCache = hasOwner,
    )
}

internal fun bindSettingsStorageActions(
    uiSettingsViewModel: UiSettingsViewModel,
    downloadsViewModel: DownloadsViewModel,
    onOpenDownloads: () -> Unit,
    onRequestRebuildIndex: () -> Unit = {},
): SettingsStorageActions = bindSettingsStorageActions(
    perSourceStorageViewModel = uiSettingsViewModel,
    onSetOfflineMode = downloadsViewModel::setOfflineMode,
    onSetCacheSizeLimitMb = downloadsViewModel::updateStreamCacheQuotaMb,
    onSetOtherCacheLimitMb = downloadsViewModel::updateOtherCacheQuotaMb,
    onSetCacheRefreshPreset = uiSettingsViewModel::setCacheRefreshPreset,
    onClearGlobalStreamCache = downloadsViewModel::clearStreamCache,
    onClearGlobalOtherCache = downloadsViewModel::clearOtherCache,
    onRefreshStorageStats = downloadsViewModel::refreshStorageStats,
    onOpenDownloads = onOpenDownloads,
    onRequestRebuildIndex = onRequestRebuildIndex,
    onSetEncryptedSegmentCacheQuotaMb = downloadsViewModel::updateEncryptedSegmentCacheQuotaMb,
    onClearEncryptedSegmentCache = downloadsViewModel::clearEncryptedSegmentCache,
)

@Composable
internal fun rememberSettingsStorageActions(
    perSourceStorageViewModel: UiSettingsViewModel?,
    onSetOfflineMode: (Boolean) -> Unit,
    onSetCacheSizeLimitMb: (Int) -> Unit,
    onSetOtherCacheLimitMb: (Int) -> Unit,
    onSetCacheRefreshPreset: (CacheRefreshPreset) -> Unit,
    onClearGlobalStreamCache: () -> Unit,
    onClearGlobalOtherCache: () -> Unit,
    onRefreshStorageStats: () -> Unit,
    onOpenDownloads: () -> Unit,
    onRequestRebuildIndex: () -> Unit,
): SettingsStorageActions = remember(
    perSourceStorageViewModel,
    onSetOfflineMode,
    onSetCacheSizeLimitMb,
    onSetOtherCacheLimitMb,
    onSetCacheRefreshPreset,
    onClearGlobalStreamCache,
    onClearGlobalOtherCache,
    onRefreshStorageStats,
    onOpenDownloads,
    onRequestRebuildIndex,
) {
    bindSettingsStorageActions(
        perSourceStorageViewModel = perSourceStorageViewModel,
        onSetOfflineMode = onSetOfflineMode,
        onSetCacheSizeLimitMb = onSetCacheSizeLimitMb,
        onSetOtherCacheLimitMb = onSetOtherCacheLimitMb,
        onSetCacheRefreshPreset = onSetCacheRefreshPreset,
        onClearGlobalStreamCache = onClearGlobalStreamCache,
        onClearGlobalOtherCache = onClearGlobalOtherCache,
        onRefreshStorageStats = onRefreshStorageStats,
        onOpenDownloads = onOpenDownloads,
        onRequestRebuildIndex = onRequestRebuildIndex,
    )
}
