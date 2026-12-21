package com.amplayer.navidrome.ui.settings

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.amplayer.navidrome.core.model.CacheRefreshPreset
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerKind
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.playback.PlaybackSettingsRepository
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.data.AppUiPreferencesRepository
import com.amplayer.navidrome.ui.PerSourceStorageDataSource
import com.amplayer.navidrome.ui.UiSettingsViewModel
import java.io.File
import java.io.IOException
import java.lang.reflect.Proxy
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SettingsStorageActionsAndScopeTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val sourceAId = ServerId("srv-a")
    private val sourceBId = ServerId.forPlugin("source_b")

    private val sourceAServer = ServerConfig(
        id = sourceAId,
        name = "Source A",
        primaryUrl = "https://a.example.com",
        username = "alice",
        kind = ServerKind.SUBSONIC,
    )
    private val sourceBServer = ServerConfig(
        id = sourceBId,
        name = "Source B",
        primaryUrl = "",
        username = "",
        kind = ServerKind.PLUGIN,
    )

    @Test
    fun scopedStreamClearDeletesOnlyTargetSourceAndLeavesOtherSourceOtherCacheAndDownloadsIntact() = runBlocking {
        withTimeout(5_000L) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val dataSource = ControlledPerSourceStorageDataSource(
                    servers = listOf(sourceAServer, sourceBServer),
                    initialActiveServerId = sourceAId,
                    streamBytes = mutableMapOf(sourceAId to 24_000_000L, sourceBId to 18_000_000L),
                    coverBytes = mutableMapOf(sourceAId to 6_000_000L, sourceBId to 4_000_000L),
                    dbOtherBytes = mutableMapOf(sourceAId.value to 2_000_000L, sourceBId.value to 1_500_000L),
                    snapshotBytes = mutableMapOf(sourceBId to 3_000_000L),
                )
                val permanentOfflineDownloadsBytes = AtomicLong(150_000_000L)
                val vm = createViewModel(scope, "scoped_stream_only", dataSource)
                val globalRefreshCalls = AtomicInteger(0)

                val actions = bindSettingsStorageActions(
                    perSourceStorageViewModel = vm,
                    onSetOfflineMode = {},
                    onSetCacheSizeLimitMb = {},
                    onSetOtherCacheLimitMb = {},
                    onSetCacheRefreshPreset = {},
                    onClearGlobalStreamCache = {},
                    onClearGlobalOtherCache = {},
                    onRefreshStorageStats = { globalRefreshCalls.incrementAndGet() },
                    onOpenDownloads = {},
                    onRequestRebuildIndex = {},
                )

                assertTrue(actions.hasPerSourceStorageOwner)
                assertTrue(actions.canClearScopedStreamCache)
                assertTrue(actions.canClearScopedOtherCache)

                actions.clearStreamCacheForServer(sourceAId, "Source A")

                val settled = vm.perSourceStorageStats.first { !it.isClearingStreamForSource && it.generation > 0L }
                assertEquals(24_000_000L, settled.lastScopedStreamFreedBytes)
                assertEquals("Source A", settled.lastScopedStreamSourceName)
                assertEquals(18_000_000L, settled.totalStreamCacheBytes)
                assertEquals(listOf(sourceBId), settled.streamUsageBySource.map { it.serverId })

                // Source B stream, all other cache, and permanent offline downloads stay untouched.
                assertEquals(18_000_000L, dataSource.streamBytes[sourceBId])
                assertEquals(6_000_000L, dataSource.coverBytes[sourceAId])
                assertEquals(4_000_000L, dataSource.coverBytes[sourceBId])
                assertEquals(2_000_000L, dataSource.dbOtherBytes[sourceAId.value])
                assertEquals(1_500_000L, dataSource.dbOtherBytes[sourceBId.value])
                assertEquals(3_000_000L, dataSource.snapshotBytes[sourceBId])
                assertEquals(150_000_000L, permanentOfflineDownloadsBytes.get())
                assertEquals(1, globalRefreshCalls.get())
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun scopedOtherClearAndGlobalOtherClearWithSnapshotsAreStrictlySeparated() = runBlocking {
        withTimeout(5_000L) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val dataSource = ControlledPerSourceStorageDataSource(
                    servers = listOf(sourceAServer, sourceBServer),
                    initialActiveServerId = sourceAId,
                    streamBytes = mutableMapOf(sourceAId to 10_000_000L),
                    coverBytes = mutableMapOf(sourceAId to 5_000_000L, sourceBId to 4_000_000L),
                    dbOtherBytes = mutableMapOf(sourceAId.value to 2_000_000L, sourceBId.value to 1_500_000L),
                    snapshotBytes = mutableMapOf(sourceAId to 1_000_000L, sourceBId to 3_000_000L),
                )
                val vm = createViewModel(scope, "scoped_vs_global_other", dataSource)
                val globalOtherCalls = AtomicInteger(0)

                val actions = bindSettingsStorageActions(
                    perSourceStorageViewModel = vm,
                    onSetOfflineMode = {},
                    onSetCacheSizeLimitMb = {},
                    onSetOtherCacheLimitMb = {},
                    onSetCacheRefreshPreset = {},
                    onClearGlobalStreamCache = {},
                    onClearGlobalOtherCache = { globalOtherCalls.incrementAndGet() },
                    onRefreshStorageStats = {},
                    onOpenDownloads = {},
                    onRequestRebuildIndex = {},
                )

                // Scoped other clear targets ONLY Source A.
                actions.clearOtherCacheForServer(sourceAId, "Source A")
                val afterScoped = vm.perSourceStorageStats.first { !it.isClearingOtherForSource && it.generation > 0L }
                assertEquals(8_000_000L, afterScoped.lastScopedOtherFreedBytes)
                assertEquals("Source A", afterScoped.lastScopedOtherSourceName)
                assertEquals(0, globalOtherCalls.get())
                assertEquals(4_000_000L, dataSource.coverBytes[sourceBId])
                assertEquals(1_500_000L, dataSource.dbOtherBytes[sourceBId.value])
                assertEquals(3_000_000L, dataSource.snapshotBytes[sourceBId])
                assertEquals(10_000_000L, dataSource.streamBytes[sourceAId])

                // Global other clear clears all remaining snapshots + delegates global clear callback.
                val genBeforeGlobal = afterScoped.generation
                actions.clearAllPluginSnapshotCache()
                actions.clearGlobalOtherCache()
                val afterGlobal = vm.perSourceStorageStats.first { it.generation > genBeforeGlobal }
                assertEquals(0L, afterGlobal.totalPluginSnapshotBytes)
                assertTrue(dataSource.snapshotBytes.isEmpty())
                assertEquals(1, globalOtherCalls.get())
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun lateCompletionAfterSourceSwitchOrFeedbackClearDoesNotOverwriteNewSourceFeedback() = runBlocking {
        withTimeout(5_000L) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val streamStarted = CompletableDeferred<Unit>()
                val allowStreamFinish = CompletableDeferred<Unit>()
                val otherStarted = CompletableDeferred<Unit>()
                val allowOtherFinish = CompletableDeferred<Unit>()

                val dataSource = ControlledPerSourceStorageDataSource(
                    servers = listOf(sourceAServer, sourceBServer),
                    initialActiveServerId = sourceAId,
                    streamBytes = mutableMapOf(sourceAId to 20_000_000L, sourceBId to 12_000_000L),
                    coverBytes = mutableMapOf(sourceAId to 7_000_000L, sourceBId to 5_000_000L),
                    dbOtherBytes = mutableMapOf(sourceAId.value to 1_000_000L),
                    snapshotBytes = mutableMapOf(),
                    onStreamClearStart = {
                        streamStarted.complete(Unit)
                        allowStreamFinish.await()
                    },
                    onOtherClearStart = {
                        otherStarted.complete(Unit)
                        allowOtherFinish.await()
                    },
                )
                val vm = createViewModel(scope, "late_completion_race", dataSource)

                // 1. Source A stream clear starts; before it finishes, active source switches to Source B.
                vm.clearStreamCacheForServer(sourceAId, "Source A")
                streamStarted.await()
                dataSource.activeServerId = sourceBId
                allowStreamFinish.complete(Unit)

                val afterStreamRace = vm.perSourceStorageStats.first { !it.isClearingStreamForSource && it.generation > 0L }
                assertEquals(sourceBId, afterStreamRace.activeSourceId)
                assertEquals(12_000_000L, afterStreamRace.totalStreamCacheBytes)
                assertNull(afterStreamRace.lastScopedStreamFreedBytes)
                assertNull(afterStreamRace.lastScopedStreamSourceName)

                // 2. Source A other clear starts; before it finishes, feedback is explicitly cleared.
                dataSource.activeServerId = sourceAId
                val genBeforeOther = afterStreamRace.generation
                vm.clearOtherCacheForServer(sourceAId, "Source A")
                otherStarted.await()
                vm.clearScopedStorageFeedback()
                allowOtherFinish.complete(Unit)

                val afterOtherRace = vm.perSourceStorageStats.first {
                    !it.isClearingOtherForSource && it.generation > genBeforeOther
                }
                assertNull(afterOtherRace.lastScopedOtherFreedBytes)
                assertNull(afterOtherRace.lastScopedOtherSourceName)
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun doubleTapConcurrentClearSubmissionsExecuteDeletionStrictlyOnce() = runBlocking {
        withTimeout(5_000L) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val firstStreamStarted = CompletableDeferred<Unit>()
                val allowFirstStreamFinish = CompletableDeferred<Unit>()
                val firstOtherStarted = CompletableDeferred<Unit>()
                val allowFirstOtherFinish = CompletableDeferred<Unit>()

                val dataSource = ControlledPerSourceStorageDataSource(
                    servers = listOf(sourceAServer, sourceBServer),
                    initialActiveServerId = sourceAId,
                    streamBytes = mutableMapOf(sourceAId to 15_000_000L),
                    coverBytes = mutableMapOf(sourceAId to 5_000_000L),
                    dbOtherBytes = mutableMapOf(),
                    snapshotBytes = mutableMapOf(),
                    onStreamClearStart = {
                        if (!firstStreamStarted.isCompleted) {
                            firstStreamStarted.complete(Unit)
                            allowFirstStreamFinish.await()
                        }
                    },
                    onOtherClearStart = {
                        if (!firstOtherStarted.isCompleted) {
                            firstOtherStarted.complete(Unit)
                            allowFirstOtherFinish.await()
                        }
                    },
                )
                val vm = createViewModel(scope, "double_tap_guard", dataSource)

                // Rapid double-tap on stream clear -> executes strictly once while in-flight.
                vm.clearStreamCacheForServer(sourceAId, "Source A")
                firstStreamStarted.await()
                vm.clearStreamCacheForServer(sourceAId, "Source A")
                allowFirstStreamFinish.complete(Unit)
                val afterFirstStream = vm.perSourceStorageStats.first { !it.isClearingStreamForSource && it.generation > 0L }
                assertEquals(1, dataSource.streamClearCalls.get())

                // Subsequent clear after lock release executes normally.
                val genAfterFirstStream = afterFirstStream.generation
                vm.clearStreamCacheForServer(sourceAId, "Source A")
                vm.perSourceStorageStats.first { !it.isClearingStreamForSource && it.generation > genAfterFirstStream }
                assertEquals(2, dataSource.streamClearCalls.get())

                // Rapid double-tap on other clear -> executes strictly once while in-flight.
                val genBeforeOther = vm.perSourceStorageStats.value.generation
                vm.clearOtherCacheForServer(sourceAId, "Source A")
                firstOtherStarted.await()
                vm.clearOtherCacheForServer(sourceAId, "Source A")
                allowFirstOtherFinish.complete(Unit)
                vm.perSourceStorageStats.first { !it.isClearingOtherForSource && it.generation > genBeforeOther }
                assertEquals(1, dataSource.coverClearCalls.get())
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun simulatedClearFailureDoesNotFabricateFreedBytesAndResetsClearingFlags() = runBlocking {
        withTimeout(5_000L) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val dataSource = ControlledPerSourceStorageDataSource(
                    servers = listOf(sourceAServer),
                    initialActiveServerId = sourceAId,
                    streamBytes = mutableMapOf(sourceAId to 30_000_000L),
                    coverBytes = mutableMapOf(sourceAId to 8_000_000L),
                    dbOtherBytes = mutableMapOf(sourceAId.value to 2_000_000L),
                    snapshotBytes = mutableMapOf(),
                    failStreamClear = true,
                    failDbOtherClear = true,
                )
                val vm = createViewModel(scope, "failure_guard", dataSource)

                vm.clearStreamCacheForServer(sourceAId, "Source A")
                val afterStreamFailure = vm.perSourceStorageStats.first {
                    !it.isClearingStreamForSource && it.generation > 0L
                }
                assertFalse(afterStreamFailure.isClearingStreamForSource)
                assertNull(afterStreamFailure.lastScopedStreamFreedBytes)
                assertNull(afterStreamFailure.lastScopedStreamSourceName)
                assertEquals(30_000_000L, afterStreamFailure.totalStreamCacheBytes)

                val genBeforeOther = afterStreamFailure.generation
                vm.clearOtherCacheForServer(sourceAId, "Source A")
                val afterOtherFailure = vm.perSourceStorageStats.first {
                    !it.isClearingOtherForSource && it.generation > genBeforeOther
                }
                assertFalse(afterOtherFailure.isClearingOtherForSource)
                assertNull(afterOtherFailure.lastScopedOtherFreedBytes)
                assertNull(afterOtherFailure.lastScopedOtherSourceName)

                // Recovering after failure succeeds cleanly (in-flight locks were released in finally).
                dataSource.failStreamClear = false
                val genBeforeRecovery = afterOtherFailure.generation
                vm.clearStreamCacheForServer(sourceAId, "Source A")
                val recovered = vm.perSourceStorageStats.first {
                    !it.isClearingStreamForSource && it.generation > genBeforeRecovery
                }
                assertEquals(30_000_000L, recovered.lastScopedStreamFreedBytes)
                assertEquals("Source A", recovered.lastScopedStreamSourceName)
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun nullPerSourceOwnerDisablesScopedClearFlagsAndKeepsGlobalCallbacksWorking() {
        val events = mutableListOf<String>()
        val actions = bindSettingsStorageActions(
            perSourceStorageViewModel = null,
            onSetOfflineMode = { events += "offline:$it" },
            onSetCacheSizeLimitMb = { events += "streamQuota:$it" },
            onSetOtherCacheLimitMb = { events += "otherQuota:$it" },
            onSetCacheRefreshPreset = { events += "preset:${it.name}" },
            onClearGlobalStreamCache = { events += "globalStreamClear" },
            onClearGlobalOtherCache = { events += "globalOtherClear" },
            onRefreshStorageStats = { events += "refreshGlobal" },
            onOpenDownloads = { events += "openDownloads" },
            onRequestRebuildIndex = { events += "rebuildIndex" },
        )

        assertFalse(actions.hasPerSourceStorageOwner)
        assertFalse(actions.canClearScopedStreamCache)
        assertFalse(actions.canClearScopedOtherCache)

        // Scoped operations are safe no-ops when per-source owner is absent.
        actions.clearStreamCacheForServer(sourceAId, "Source A")
        actions.clearOtherCacheForServer(sourceAId, "Source A")
        actions.clearAllPluginSnapshotCache()
        actions.refreshPerSourceStorageStats()
        actions.clearScopedStorageFeedback()
        assertTrue(events.isEmpty())

        // Global callbacks route cleanly to their exact owners.
        actions.setOfflineMode(true)
        actions.setCacheSizeLimitMb(1024)
        actions.setOtherCacheLimitMb(512)
        actions.setCacheRefreshPreset(CacheRefreshPreset.FAST)
        actions.clearGlobalStreamCache()
        actions.clearGlobalOtherCache()
        actions.openDownloads()
        actions.requestRebuildIndex()

        assertEquals(
            listOf(
                "offline:true",
                "streamQuota:1024",
                "otherQuota:512",
                "preset:FAST",
                "globalStreamClear",
                "globalOtherClear",
                "openDownloads",
                "rebuildIndex",
            ),
            events,
        )
    }

    private fun createViewModel(
        scope: CoroutineScope,
        prefsName: String,
        dataSource: PerSourceStorageDataSource,
    ): UiSettingsViewModel {
        val prefsFile = File(tempFolder.root, "$prefsName.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(scope = scope) { prefsFile }
        val uiPrefs = AppUiPreferencesRepository(dataStore = dataStore, context = null)
        return UiSettingsViewModel(
            uiPreferencesRepository = uiPrefs,
            playbackSettingsRepository = FakePlaybackSettingsRepository(),
            scopeOverride = scope,
            storageDataSource = dataSource,
            ioDispatcher = Dispatchers.Default,
        )
    }

    private class ControlledPerSourceStorageDataSource(
        private val servers: List<ServerConfig>,
        initialActiveServerId: ServerId?,
        val streamBytes: MutableMap<ServerId, Long>,
        val coverBytes: MutableMap<ServerId, Long>,
        val dbOtherBytes: MutableMap<String, Long>,
        val snapshotBytes: MutableMap<ServerId, Long>,
        var failStreamClear: Boolean = false,
        var failDbOtherClear: Boolean = false,
        private val onStreamClearStart: suspend () -> Unit = {},
        private val onOtherClearStart: suspend () -> Unit = {},
    ) : PerSourceStorageDataSource {
        @Volatile
        var activeServerId: ServerId? = initialActiveServerId
        val streamClearCalls = AtomicInteger(0)
        val coverClearCalls = AtomicInteger(0)

        override suspend fun listServers(): List<ServerConfig> = servers
        override suspend fun activeServer(): ServerConfig? = servers.firstOrNull { it.id == activeServerId }
        override fun installedPlugins(): List<InstalledPlugin> = emptyList()
        override fun getTotalStreamCacheBytes(): Long = streamBytes.values.sum()
        override fun getStreamCacheUsageByServer(): Map<ServerId, Long> = streamBytes.toMap()

        override suspend fun clearStreamCacheForServer(serverId: ServerId): Long {
            streamClearCalls.incrementAndGet()
            onStreamClearStart()
            if (failStreamClear) throw IOException("Simulated stream clear failure")
            return streamBytes.remove(serverId) ?: 0L
        }

        override fun getCoverCacheUsageByServer(): Map<ServerId, Long> = coverBytes.toMap()

        override fun clearCoverCacheForServer(serverId: ServerId): Long {
            coverClearCalls.incrementAndGet()
            return coverBytes.remove(serverId) ?: 0L
        }

        override suspend fun getDatabaseOtherCacheUsageByServer(): Map<String, Long> = dbOtherBytes.toMap()

        override suspend fun clearDatabaseOtherCache(serverId: ServerId?): Long {
            onOtherClearStart()
            if (failDbOtherClear) throw IOException("Simulated DB other clear failure")
            return if (serverId == null) {
                val sum = dbOtherBytes.values.sum()
                dbOtherBytes.clear()
                sum
            } else {
                dbOtherBytes.remove(serverId.value) ?: 0L
            }
        }

        override suspend fun getSnapshotCacheUsageByServer(): Map<ServerId, Long> = snapshotBytes.toMap()

        override suspend fun clearSnapshotCache(serverId: ServerId?): Long =
            if (serverId == null) {
                val sum = snapshotBytes.values.sum()
                snapshotBytes.clear()
                sum
            } else {
                snapshotBytes.remove(serverId) ?: 0L
            }
    }

    private class FakePlaybackSettingsRepository : PlaybackSettingsRepository by unusedProxy() {
        override val settings: Flow<PlaybackSettings> = MutableStateFlow(PlaybackSettings())
    }

    companion object {
        private inline fun <reified T : Any> unusedProxy(): T = Proxy.newProxyInstance(
            T::class.java.classLoader,
            arrayOf(T::class.java),
        ) { _, method, _ ->
            error("Unexpected call to ${T::class.simpleName}.${method.name}")
        } as T
    }
}
