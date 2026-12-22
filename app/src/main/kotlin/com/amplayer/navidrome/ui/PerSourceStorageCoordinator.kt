package com.amplayer.navidrome.ui

import android.content.Context
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.ui.server.displayName
import com.amplayer.navidrome.ui.settings.PerSourceStorageUiState
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal interface PerSourceStorageDataSource {
    suspend fun listServers(): List<ServerConfig>
    suspend fun activeServer(): ServerConfig?
    fun installedPlugins(): List<InstalledPlugin>
    fun getTotalStreamCacheBytes(): Long
    fun getStreamCacheUsageByServer(): Map<ServerId, Long>
    suspend fun clearStreamCacheForServer(serverId: ServerId): Long
    fun getCoverCacheUsageByServer(): Map<ServerId, Long>
    fun clearCoverCacheForServer(serverId: ServerId): Long
    suspend fun getDatabaseOtherCacheUsageByServer(): Map<String, Long>
    suspend fun clearDatabaseOtherCache(serverId: ServerId?): Long
    suspend fun getSnapshotCacheUsageByServer(): Map<ServerId, Long>
    suspend fun clearSnapshotCache(serverId: ServerId?): Long
    fun clearImageMemoryCache() = Unit
}

internal class PerSourceStorageCoordinator(
    private val scope: CoroutineScope,
    private val storageDataSource: PerSourceStorageDataSource?,
    private val ioDispatcher: CoroutineDispatcher,
    private val appContext: Context?,
) {
    private val scopedStreamClearInFlight = AtomicBoolean(false)
    private val scopedOtherClearInFlight = AtomicBoolean(false)
    private val snapshotClearInFlight = AtomicBoolean(false)
    private val feedbackEpoch = AtomicLong(0L)
    private val _stats = MutableStateFlow(PerSourceStorageUiState())
    val stats: StateFlow<PerSourceStorageUiState> = _stats.asStateFlow()

    @Volatile
    private var activeRefreshJob: Job? = null

    fun clearScopedStorageFeedback() {
        feedbackEpoch.incrementAndGet()
        _stats.update { current ->
            current.copy(
                lastScopedStreamFreedBytes = null,
                lastScopedStreamSourceName = null,
                lastScopedOtherFreedBytes = null,
                lastScopedOtherSourceName = null,
            )
        }
    }

    fun refreshPerSourceStorageStats() {
        val dataSource = storageDataSource ?: return
        activeRefreshJob?.cancel()
        activeRefreshJob = scope.launch(ioDispatcher) {
            val measured = measurePerSourceStorage(dataSource).state
            _stats.update { current ->
                current.copy(
                    streamUsageBySource = measured.streamUsageBySource,
                    otherUsageBySource = measured.otherUsageBySource,
                    totalStreamCacheBytes = measured.totalStreamCacheBytes,
                    totalPluginSnapshotBytes = measured.totalPluginSnapshotBytes,
                    activeSourceId = measured.activeSourceId,
                    activeSourceName = measured.activeSourceName,
                    totalConfiguredSourceCount = measured.totalConfiguredSourceCount,
                    generation = current.generation + 1L,
                )
            }
        }
    }

    fun clearStreamCacheForServer(
        serverId: ServerId,
        displayName: String? = null,
        onCompleted: () -> Unit = {},
    ) {
        val dataSource = storageDataSource ?: return
        if (!scopedStreamClearInFlight.compareAndSet(false, true)) return
        val lockedServerId = serverId
        val lockedDisplayName = displayName?.takeIf { it.isNotBlank() }
        val requestEpoch = feedbackEpoch.get()
        scope.launch(ioDispatcher) {
            _stats.update {
                it.copy(
                    isClearingStreamForSource = true,
                    lastScopedStreamFreedBytes = null,
                    lastScopedStreamSourceName = null,
                )
            }
            try {
                val beforeForServer = runSuspendCatching {
                    dataSource.getStreamCacheUsageByServer()[lockedServerId] ?: 0L
                }.getOrDefault(0L)
                val clearResult = runSuspendCatching {
                    dataSource.clearStreamCacheForServer(lockedServerId)
                }
                val afterMeasurement = measurePerSourceStorage(dataSource)
                val after = afterMeasurement.state
                val canPublishFeedback = clearResult.isSuccess &&
                    feedbackEpoch.get() == requestEpoch &&
                    (after.activeSourceId == null || after.activeSourceId == lockedServerId)
                val freed = if (canPublishFeedback) {
                    val reportedFreed = clearResult.getOrThrow().coerceAtLeast(0L)
                    val afterForServer = after.streamUsageBySource
                        .firstOrNull { it.serverId == lockedServerId }
                        ?.bytes
                        ?: 0L
                    val measuredDelta = if (afterMeasurement.streamMeasured) {
                        (beforeForServer - afterForServer).coerceAtLeast(0L)
                    } else {
                        0L
                    }
                    maxOf(reportedFreed, measuredDelta)
                } else {
                    null
                }
                val resolvedLabel = if (canPublishFeedback) {
                    lockedDisplayName
                        ?: after.streamUsageBySource
                            .firstOrNull { it.serverId == lockedServerId }
                            ?.displayName
                        ?: after.activeSourceName?.takeIf { after.activeSourceId == lockedServerId }
                        ?: lockedServerId.value
                } else {
                    null
                }
                _stats.update { current ->
                    current.copy(
                        streamUsageBySource = after.streamUsageBySource,
                        otherUsageBySource = after.otherUsageBySource,
                        totalStreamCacheBytes = after.totalStreamCacheBytes,
                        totalPluginSnapshotBytes = after.totalPluginSnapshotBytes,
                        activeSourceId = after.activeSourceId,
                        activeSourceName = after.activeSourceName,
                        totalConfiguredSourceCount = after.totalConfiguredSourceCount,
                        isClearingStreamForSource = false,
                        lastScopedStreamFreedBytes = freed,
                        lastScopedStreamSourceName = resolvedLabel,
                        generation = current.generation + 1L,
                    )
                }
                onCompleted()
            } finally {
                scopedStreamClearInFlight.set(false)
                _stats.update { current ->
                    if (current.isClearingStreamForSource) {
                        current.copy(isClearingStreamForSource = false)
                    } else {
                        current
                    }
                }
            }
        }
    }

    fun clearOtherCacheForServer(
        serverId: ServerId,
        displayName: String? = null,
        onCompleted: () -> Unit = {},
    ) {
        val dataSource = storageDataSource ?: return
        if (!scopedOtherClearInFlight.compareAndSet(false, true)) return
        val lockedServerId = serverId
        val lockedDisplayName = displayName?.takeIf { it.isNotBlank() }
        val requestEpoch = feedbackEpoch.get()
        scope.launch(ioDispatcher) {
            _stats.update {
                it.copy(
                    isClearingOtherForSource = true,
                    lastScopedOtherFreedBytes = null,
                    lastScopedOtherSourceName = null,
                )
            }
            try {
                val beforeSnapshot = measurePerSourceStorage(dataSource).state
                val beforeForServer = beforeSnapshot.otherUsageBySource
                    .firstOrNull { it.serverId == lockedServerId }
                    ?.bytes
                    ?: 0L
                val coverResult = runSuspendCatching {
                    dataSource.clearCoverCacheForServer(lockedServerId)
                }
                runSuspendCatching { dataSource.clearImageMemoryCache() }
                val dbResult = runSuspendCatching {
                    dataSource.clearDatabaseOtherCache(lockedServerId)
                }
                val snapshotResult = runSuspendCatching {
                    dataSource.clearSnapshotCache(lockedServerId)
                }
                val allSucceeded = coverResult.isSuccess && dbResult.isSuccess && snapshotResult.isSuccess

                val afterMeasurement = measurePerSourceStorage(dataSource)
                val after = afterMeasurement.state
                val canPublishFeedback = allSucceeded &&
                    feedbackEpoch.get() == requestEpoch &&
                    (after.activeSourceId == null || after.activeSourceId == lockedServerId)
                val freed = if (canPublishFeedback) {
                    val reportedTotal = coverResult.getOrThrow().coerceAtLeast(0L) +
                        dbResult.getOrThrow().coerceAtLeast(0L) +
                        snapshotResult.getOrThrow().coerceAtLeast(0L)
                    val afterForServer = after.otherUsageBySource
                        .firstOrNull { it.serverId == lockedServerId }
                        ?.bytes
                        ?: 0L
                    val measuredDelta = if (afterMeasurement.otherMeasured) {
                        (beforeForServer - afterForServer).coerceAtLeast(0L)
                    } else {
                        0L
                    }
                    maxOf(measuredDelta, reportedTotal)
                } else {
                    null
                }
                val resolvedLabel = if (canPublishFeedback) {
                    lockedDisplayName
                        ?: after.otherUsageBySource
                            .firstOrNull { it.serverId == lockedServerId }
                            ?.displayName
                        ?: after.activeSourceName?.takeIf { after.activeSourceId == lockedServerId }
                        ?: lockedServerId.value
                } else {
                    null
                }
                _stats.update { current ->
                    current.copy(
                        streamUsageBySource = after.streamUsageBySource,
                        otherUsageBySource = after.otherUsageBySource,
                        totalStreamCacheBytes = after.totalStreamCacheBytes,
                        totalPluginSnapshotBytes = after.totalPluginSnapshotBytes,
                        activeSourceId = after.activeSourceId,
                        activeSourceName = after.activeSourceName,
                        totalConfiguredSourceCount = after.totalConfiguredSourceCount,
                        isClearingOtherForSource = false,
                        lastScopedOtherFreedBytes = freed,
                        lastScopedOtherSourceName = resolvedLabel,
                        generation = current.generation + 1L,
                    )
                }
                onCompleted()
            } finally {
                scopedOtherClearInFlight.set(false)
                _stats.update { current ->
                    if (current.isClearingOtherForSource) {
                        current.copy(isClearingOtherForSource = false)
                    } else {
                        current
                    }
                }
            }
        }
    }

    fun clearAllPluginSnapshotCache(onCompleted: () -> Unit = {}) {
        val dataSource = storageDataSource ?: return
        if (!snapshotClearInFlight.compareAndSet(false, true)) return
        scope.launch(ioDispatcher) {
            try {
                runSuspendCatching { dataSource.clearSnapshotCache(serverId = null) }
                val after = measurePerSourceStorage(dataSource).state
                _stats.update { current ->
                    current.copy(
                        streamUsageBySource = after.streamUsageBySource,
                        otherUsageBySource = after.otherUsageBySource,
                        totalStreamCacheBytes = after.totalStreamCacheBytes,
                        totalPluginSnapshotBytes = after.totalPluginSnapshotBytes,
                        activeSourceId = after.activeSourceId,
                        activeSourceName = after.activeSourceName,
                        totalConfiguredSourceCount = after.totalConfiguredSourceCount,
                        generation = current.generation + 1L,
                    )
                }
                onCompleted()
            } finally {
                snapshotClearInFlight.set(false)
            }
        }
    }

    private data class StorageMeasurement(
        val state: PerSourceStorageUiState,
        val streamMeasured: Boolean,
        val otherMeasured: Boolean,
    )

    private suspend fun measurePerSourceStorage(dataSource: PerSourceStorageDataSource): StorageMeasurement {
        val servers = runSuspendCatching { dataSource.listServers() }.getOrDefault(emptyList())
        val activeServer = runSuspendCatching { dataSource.activeServer() }.getOrNull()
        val plugins = runSuspendCatching { dataSource.installedPlugins() }.getOrDefault(emptyList())
        val streamByServerResult = runSuspendCatching { dataSource.getStreamCacheUsageByServer() }
        val streamByServer = streamByServerResult.getOrDefault(emptyMap())
        val totalStreamBytes = runSuspendCatching { dataSource.getTotalStreamCacheBytes() }
            .getOrElse { streamByServer.values.sum() }
            .coerceAtLeast(0L)
        val coverByServerResult = runSuspendCatching { dataSource.getCoverCacheUsageByServer() }
        val coverByServer = coverByServerResult.getOrDefault(emptyMap())
        val dbOtherByServerResult = runSuspendCatching { dataSource.getDatabaseOtherCacheUsageByServer() }
        val dbOtherByServer = dbOtherByServerResult.getOrDefault(emptyMap())
        val snapshotByServerResult = runSuspendCatching { dataSource.getSnapshotCacheUsageByServer() }
        val snapshotByServer = snapshotByServerResult.getOrDefault(emptyMap())

        val mergedOtherByServer = mergeOtherCacheUsageByServer(
            coverByServer = coverByServer,
            dbOtherByServerKey = dbOtherByServer,
            snapshotByServer = snapshotByServer,
        )
        val activeId = activeServer?.id
        val unknownPluginLabel: (String) -> String = { id ->
            appContext?.getString(R.string.settings_storage_unknown_plugin, id) ?: "Plugin Source ($id)"
        }
        val localFallbackLabel = appContext?.getString(R.string.settings_storage_local_library)
            ?: "Local Music Library"
        val serverLabel: (ServerConfig) -> String = { server ->
            appContext?.resources?.let { server.displayName(it) } ?: server.name
        }
        val state = PerSourceStorageUiState(
            streamUsageBySource = buildSourceCacheUsageItems(
                bytesByServer = streamByServer,
                servers = servers,
                plugins = plugins,
                activeServerId = activeId,
                unknownPluginName = unknownPluginLabel,
                localFallbackName = localFallbackLabel,
                serverName = serverLabel,
            ),
            otherUsageBySource = buildSourceCacheUsageItems(
                bytesByServer = mergedOtherByServer,
                servers = servers,
                plugins = plugins,
                activeServerId = activeId,
                unknownPluginName = unknownPluginLabel,
                localFallbackName = localFallbackLabel,
                serverName = serverLabel,
            ),
            totalStreamCacheBytes = maxOf(totalStreamBytes, streamByServer.values.sum().coerceAtLeast(0L)),
            totalPluginSnapshotBytes = snapshotByServer.values.sum().coerceAtLeast(0L),
            activeSourceId = activeId,
            activeSourceName = activeServer?.let(serverLabel),
            totalConfiguredSourceCount = servers.size,
        )
        return StorageMeasurement(
            state = state,
            streamMeasured = streamByServerResult.isSuccess,
            otherMeasured = coverByServerResult.isSuccess &&
                dbOtherByServerResult.isSuccess &&
                snapshotByServerResult.isSuccess,
        )
    }
}
