package com.amplayer.navidrome.ui.downloads

import android.content.Intent
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.amplayer.navidrome.core.database.DatabaseOtherCacheBytes
import com.amplayer.navidrome.core.database.OfflineDownloadRecord
import com.amplayer.navidrome.core.database.OtherCacheRepository
import com.amplayer.navidrome.core.database.dao.SongDao
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.CacheCompleteness
import com.amplayer.navidrome.core.model.CacheRefreshPreset
import com.amplayer.navidrome.core.model.CacheResourceKind
import com.amplayer.navidrome.core.model.CacheRuntimePolicy
import com.amplayer.navidrome.core.model.OtherCacheQuotaAllocation
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.QueueSourceContext
import com.amplayer.navidrome.core.model.ReplayGainMode
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.playback.OfflineDownloadQuality
import com.amplayer.navidrome.core.playback.PlaybackController
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.playback.PlaybackSettingsRepository
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.amplayer.navidrome.core.playback.dsp.EqPreset
import com.amplayer.navidrome.core.playback.dsp.EqualizerState
import com.amplayer.navidrome.core.playback.timer.SleepTimerState
import com.amplayer.navidrome.core.network.ServerDraft
import com.amplayer.navidrome.core.network.ServerRepository
import com.amplayer.navidrome.data.AppUiPreferencesRepository
import java.io.File
import java.lang.reflect.Proxy
import java.util.concurrent.atomic.AtomicLong
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DownloadsViewModelStorageTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Before
    fun resetRuntimePolicy() {
        CacheRuntimePolicy.refreshPreset = CacheRefreshPreset.STANDARD
        CacheRuntimePolicy.otherCacheLimitMb = OtherCacheQuotaAllocation.DEFAULT_LIMIT_MB
    }

    @After
    fun restoreRuntimePolicy() {
        CacheRuntimePolicy.refreshPreset = CacheRefreshPreset.STANDARD
        CacheRuntimePolicy.otherCacheLimitMb = OtherCacheQuotaAllocation.DEFAULT_LIMIT_MB
    }

    @Test
    fun `clearOtherCache and clearStreamCache publish exact freed deltas and preserve offline downloads and local previews`() = runBlocking {
        val vmScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val prefsFile = File(folder.root, "downloads_vm_storage.preferences_pb")
            val dataStore = PreferenceDataStoreFactory.create(scope = vmScope) { prefsFile }
            val uiPrefs = AppUiPreferencesRepository(dataStore = dataStore, context = null)
            val playback = FakeStoragePlaybackController(
                streamBytes = 25_000_000L,
                offlineBytes = 120_000_000L,
            )
            val remoteArtworkBytes = AtomicLong(12_000_000L)
            val localPreviewBytes = AtomicLong(4_000_000L)
            val otherCache = FakeOtherCacheRepository(
                metadataBytes = 3_000_000L,
                lyricsBytes = 1_500_000L,
                probeBytes = 500_000L,
            )

            val vm = DownloadsViewModel(
                serverRepository = EmptyServerRepository(),
                playbackController = playback,
                playbackSettingsRepository = InMemoryPlaybackSettingsRepository(),
                uiPreferencesRepository = uiPrefs,
                otherCacheRepository = otherCache,
                songDao = unusedProxy(),
                remoteCoverCacheBytesProvider = remoteArtworkBytes::get,
                localPreviewCacheBytesProvider = localPreviewBytes::get,
                clearRemoteCoverCacheAction = { remoteArtworkBytes.set(0L) },
                scopeOverride = vmScope,
                ioDispatcher = Dispatchers.Default,
                streamClearSettleDelaysMs = listOf(1L),
            )

            val initial = withTimeout(3_000L) {
                vm.storageStats.first { it.statsGeneration > 0L }
            }
            assertEquals(25_000_000L, initial.streamCacheBytes)
            assertEquals(120_000_000L, initial.offlineDownloadsBytes)
            assertEquals(17_000_000L, initial.otherCacheBytes)
            assertEquals(17_000_000L, initial.imageCacheBytes)
            assertEquals(4_000_000L, initial.otherCacheBreakdown.localPreviewBytes)

            // Clear Other Cache: frees artwork + metadata + lyrics + probe, preserves offline & local previews
            vm.clearOtherCache()
            val afterOtherClear = withTimeout(3_000L) {
                vm.storageStats.first { !it.isClearingOtherCache && it.lastOtherCacheFreedBytes != null }
            }
            assertEquals(0L, afterOtherClear.otherCacheBytes)
            assertEquals(17_000_000L, afterOtherClear.lastOtherCacheFreedBytes)
            assertEquals(120_000_000L, afterOtherClear.offlineDownloadsBytes)
            assertEquals(4_000_000L, afterOtherClear.otherCacheBreakdown.localPreviewBytes)
            assertEquals(1L, otherCache.currentGeneration())

            // Clear Stream Cache: frees stream bytes accurately without touching offline downloads
            vm.clearStreamCache()
            val afterStreamClear = withTimeout(3_000L) {
                vm.storageStats.first { !it.isClearingStreamCache && it.lastStreamCacheFreedBytes != null }
            }
            assertEquals(0L, afterStreamClear.streamCacheBytes)
            assertEquals(25_000_000L, afterStreamClear.lastStreamCacheFreedBytes)
            assertEquals(120_000_000L, afterStreamClear.offlineDownloadsBytes)

            // Update Other Cache quota persists preference, triggers DB eviction with exact allocation, and resets feedback
            vm.updateOtherCacheQuotaMb(128)
            val afterQuota = withTimeout(3_000L) {
                vm.storageStats.first { it.statsGeneration > afterStreamClear.statsGeneration }
            }
            assertFalse(afterQuota.isClearingOtherCache)
            assertNull(afterQuota.lastOtherCacheFreedBytes)
            assertEquals(128, uiPrefs.preferences.first().otherCacheLimitMb)
            assertEquals(OtherCacheQuotaAllocation.forLimitMb(128), otherCache.lastEvictAllocation)
        } finally {
            vmScope.cancel()
        }
    }

    @Test
    fun `setLockscreenLyricsEnabled delegates solely to PlaybackController without redundant repository writes`() = runBlocking {
        val vmScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val prefsFile = File(folder.root, "downloads_vm_lockscreen.preferences_pb")
            val dataStore = PreferenceDataStoreFactory.create(scope = vmScope) { prefsFile }
            val uiPrefs = AppUiPreferencesRepository(dataStore = dataStore, context = null)
            val playback = FakeStoragePlaybackController(streamBytes = 0L, offlineBytes = 0L)
            val playbackSettingsRepo = InMemoryPlaybackSettingsRepository()
            val otherCache = FakeOtherCacheRepository(
                metadataBytes = 0L,
                lyricsBytes = 0L,
                probeBytes = 0L,
            )
            val vm = DownloadsViewModel(
                serverRepository = EmptyServerRepository(),
                playbackController = playback,
                playbackSettingsRepository = playbackSettingsRepo,
                uiPreferencesRepository = uiPrefs,
                otherCacheRepository = otherCache,
                songDao = unusedProxy(),
                remoteCoverCacheBytesProvider = { 0L },
                localPreviewCacheBytesProvider = { 0L },
                clearRemoteCoverCacheAction = {},
                scopeOverride = vmScope,
                ioDispatcher = Dispatchers.Default,
                streamClearSettleDelaysMs = listOf(1L),
            )

            vm.setLockscreenLyricsEnabled(true)
            vm.setLockscreenLyricsEnabled(false)

            assertEquals(listOf(true, false), playback.lockscreenLyricsCalls)
            assertEquals(0, playbackSettingsRepo.lockscreenWriteCount)
        } finally {
            vmScope.cancel()
        }
    }

    @Test
    fun `setPlaybackSpeed and setPodcastOnlyPlaybackSpeedEnabled delegate solely to PlaybackController without overwriting global settings`() = runBlocking {
        val vmScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val prefsFile = File(folder.root, "downloads_vm_speed.preferences_pb")
            val dataStore = PreferenceDataStoreFactory.create(scope = vmScope) { prefsFile }
            val uiPrefs = AppUiPreferencesRepository(dataStore = dataStore, context = null)
            val playback = FakeStoragePlaybackController(streamBytes = 0L, offlineBytes = 0L)
            val playbackSettingsRepo = InMemoryPlaybackSettingsRepository()
            val otherCache = FakeOtherCacheRepository(
                metadataBytes = 0L,
                lyricsBytes = 0L,
                probeBytes = 0L,
            )
            val vm = DownloadsViewModel(
                serverRepository = EmptyServerRepository(),
                playbackController = playback,
                playbackSettingsRepository = playbackSettingsRepo,
                uiPreferencesRepository = uiPrefs,
                otherCacheRepository = otherCache,
                songDao = unusedProxy(),
                remoteCoverCacheBytesProvider = { 0L },
                localPreviewCacheBytesProvider = { 0L },
                clearRemoteCoverCacheAction = {},
                scopeOverride = vmScope,
                ioDispatcher = Dispatchers.Default,
                streamClearSettleDelaysMs = listOf(1L),
            )

            vm.setPodcastOnlyPlaybackSpeedEnabled(true)
            vm.setPlaybackSpeed(0.85f)
            vm.setPodcastOnlyPlaybackSpeedEnabled(false)
            vm.setPlaybackSpeed(1.25f)

            assertEquals(listOf(true, false), playback.podcastOnlySpeedCalls)
            assertEquals(listOf(0.85f, 1.25f), playback.playbackSpeedCalls)
            assertEquals(0, playbackSettingsRepo.playbackSpeedWriteCount)
        } finally {
            vmScope.cancel()
        }
    }

    @Test
    fun `clearEncryptedSegmentCache and updateEncryptedSegmentCacheQuotaMb isolate encrypted cache from stream and offline storage`() = runBlocking {
        val vmScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val prefsFile = File(folder.root, "downloads_vm_enc_storage.preferences_pb")
            val dataStore = PreferenceDataStoreFactory.create(scope = vmScope) { prefsFile }
            val uiPrefs = AppUiPreferencesRepository(dataStore = dataStore, context = null)
            val playback = FakeStoragePlaybackController(
                streamBytes = 30_000_000L,
                offlineBytes = 150_000_000L,
                encryptedSegmentBytes = 18_500_000L,
            )
            val vm = DownloadsViewModel(
                serverRepository = EmptyServerRepository(),
                playbackController = playback,
                playbackSettingsRepository = InMemoryPlaybackSettingsRepository(),
                uiPreferencesRepository = uiPrefs,
                otherCacheRepository = FakeOtherCacheRepository(metadataBytes = 0L, lyricsBytes = 0L, probeBytes = 0L),
                songDao = unusedProxy(),
                remoteCoverCacheBytesProvider = { 0L },
                localPreviewCacheBytesProvider = { 0L },
                clearRemoteCoverCacheAction = {},
                scopeOverride = vmScope,
                ioDispatcher = Dispatchers.Default,
                streamClearSettleDelaysMs = listOf(1L),
            )

            val initial = withTimeout(5_000L) { vm.storageStats.first { it.statsGeneration > 0L } }
            assertEquals(18_500_000L, initial.encryptedSegmentCacheBytes)

            vm.clearEncryptedSegmentCache()
            val afterClear = withTimeout(5_000L) {
                vm.storageStats.first { !it.isClearingEncryptedSegmentCache && it.lastEncryptedSegmentCacheFreedBytes != null }
            }
            assertEquals(0L, afterClear.encryptedSegmentCacheBytes)
            assertEquals(18_500_000L, afterClear.lastEncryptedSegmentCacheFreedBytes)
            assertEquals("Clearing encrypted cache must preserve audio stream cache", 30_000_000L, afterClear.streamCacheBytes)
            assertEquals("Clearing encrypted cache must preserve permanent offline downloads", 150_000_000L, afterClear.offlineDownloadsBytes)

            vm.updateEncryptedSegmentCacheQuotaMb(1024)
            withTimeout(5_000L) { vm.storageStats.first { it.statsGeneration > afterClear.statsGeneration } }
            assertEquals(listOf(1024), playback.encryptedQuotaCalls)
        } finally {
            vmScope.cancel()
        }
    }

    private class FakeOtherCacheRepository(
        @Volatile var metadataBytes: Long,
        @Volatile var lyricsBytes: Long,
        @Volatile var probeBytes: Long,
    ) : OtherCacheRepository {
        private val _clearGeneration = MutableStateFlow(0L)
        override val clearGeneration: StateFlow<Long> = _clearGeneration.asStateFlow()
        @Volatile var lastEvictAllocation: OtherCacheQuotaAllocation? = null

        override fun currentGeneration(): Long = _clearGeneration.value
        override suspend fun isFresh(serverId: ServerId, kind: CacheResourceKind, resourceId: String, folderScope: String, variant: String) = false
        override suspend fun markValidated(serverId: ServerId, kind: CacheResourceKind, resourceId: String, folderScope: String, variant: String, completeness: CacheCompleteness, etag: String?, approxBytes: Long, expectedGeneration: Long?) = Unit
        override suspend fun markAttemptFailed(serverId: ServerId, kind: CacheResourceKind, resourceId: String, folderScope: String, variant: String, retryAfterMs: Long) = Unit
        override suspend fun touchAccessed(serverId: ServerId, kind: CacheResourceKind, resourceId: String, folderScope: String, variant: String) = Unit
        override suspend fun invalidate(serverId: ServerId, kind: CacheResourceKind?, resourceId: String?) = Unit
        override suspend fun estimateDatabaseOtherCacheBytes(serverId: ServerId?) = DatabaseOtherCacheBytes(
            metadataBytes = metadataBytes,
            lyricsBytes = lyricsBytes,
            probeBytes = probeBytes,
        )
        override suspend fun clearRemoteOtherCache(serverId: ServerId?): Long {
            val total = metadataBytes + lyricsBytes + probeBytes
            _clearGeneration.value += 1L
            metadataBytes = 0L
            lyricsBytes = 0L
            probeBytes = 0L
            return total
        }
        override suspend fun evictToQuota(allocation: OtherCacheQuotaAllocation): Long {
            lastEvictAllocation = allocation
            return 0L
        }
    }

    private class FakeStoragePlaybackController(
        streamBytes: Long,
        private val offlineBytes: Long,
        encryptedSegmentBytes: Long = 0L,
    ) : PlaybackController {
        private val streamUsed = AtomicLong(streamBytes)
        private val encryptedUsed = AtomicLong(encryptedSegmentBytes)
        val encryptedQuotaCalls = mutableListOf<Int>()
        override val playbackState: StateFlow<PlaybackUiState> = MutableStateFlow(PlaybackUiState())
        override val sleepTimerState: StateFlow<SleepTimerState> = MutableStateFlow(SleepTimerState())
        override val eqState: StateFlow<EqualizerState> = MutableStateFlow(EqualizerState())
        override fun getStreamCacheUsedBytes(): Long = streamUsed.get()
        override fun getOfflineDownloadsUsedBytes(): Long = offlineBytes
        override fun clearStreamCache() {
            streamUsed.set(0L)
        }
        override fun updateStreamCacheQuotaMb(limitMb: Int) = Unit
        override fun getEncryptedSegmentCacheUsedBytes(): Long = encryptedUsed.get()
        override fun clearEncryptedSegmentCache() {
            encryptedUsed.set(0L)
        }
        override fun updateEncryptedSegmentCacheQuotaMb(limitMb: Int) {
            encryptedQuotaCalls += limitMb
            if (limitMb <= 0) encryptedUsed.set(0L)
        }
        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun playSongs(songs: List<Song>, startIndex: Int, sourceContext: QueueSourceContext?, shuffle: Boolean) = Unit
        override fun playAlbum(album: Album, songs: List<Song>, startIndex: Int, shuffle: Boolean) = Unit
        override fun playNext(song: Song) = Unit
        override fun playNext(songs: List<Song>) = Unit
        override fun playLater(song: Song) = Unit
        override fun playLater(songs: List<Song>) = Unit
        override fun removeQueueItem(queueItemId: String) = Unit
        override fun moveQueueItem(fromIndex: Int, toIndex: Int) = Unit
        override fun skipToQueueIndex(index: Int) = Unit
        override fun togglePlayPause() = Unit
        override fun play() = Unit
        override fun pause() = Unit
        override fun stopAndClearQueue() = Unit
        override fun seekTo(positionMs: Long) = Unit
        override fun skipToNext() = Unit
        override fun skipToPrevious() = Unit
        override fun toggleShuffle() = Unit
        override fun cycleRepeatMode() = Unit
        override fun toggleAutoplay() = Unit
        override fun toggleFavoriteCurrent() = Unit
        override fun toggleFavorite(song: Song) = Unit
        override fun toggleFavoriteAlbum(album: Album) = Unit
        override fun toggleFavoriteArtist(artist: Artist) = Unit
        override fun clearError() = Unit
        override fun startSleepTimer(minutes: Int) = Unit
        override fun startSleepTimerEndOfTrack() = Unit
        override fun cancelSleepTimer() = Unit
        val playbackSpeedCalls = mutableListOf<Float>()
        val podcastOnlySpeedCalls = mutableListOf<Boolean>()
        override fun setPlaybackSpeed(speed: Float) {
            playbackSpeedCalls += speed
        }
        override fun setPodcastOnlyPlaybackSpeedEnabled(enabled: Boolean) {
            podcastOnlySpeedCalls += enabled
        }
        override fun setLockPitch(lockPitch: Boolean) = Unit
        override fun setEqEnabled(enabled: Boolean) = Unit
        override fun selectEqPreset(preset: EqPreset) = Unit
        override fun setEqBandLevel(bandIndex: Int, levelMb: Int) = Unit
        override fun createSystemEqualizerIntent(): Intent = Intent()
        override fun setOfflineMode(enabled: Boolean) = Unit
        override fun observeDownloads(serverId: ServerId): Flow<ImmutableList<OfflineDownloadRecord>> = flowOf(persistentListOf())
        override fun observeDownloadedSongIds(serverId: ServerId): Flow<Set<String>> = flowOf(emptySet())
        override fun downloadSong(song: Song, quality: OfflineDownloadQuality?) = Unit
        override fun downloadAlbum(album: Album, songs: List<Song>, quality: OfflineDownloadQuality?) = Unit
        override fun downloadPlaylist(playlist: Playlist, songs: List<Song>, quality: OfflineDownloadQuality?) = Unit
        override fun pauseDownload(serverId: ServerId, songId: String) = Unit
        override fun resumeDownload(serverId: ServerId, songId: String) = Unit
        override fun retryDownload(serverId: ServerId, songId: String) = Unit
        override fun deleteDownload(serverId: ServerId, songId: String) = Unit
        override fun deleteAllDownloads(serverId: ServerId) = Unit
        override fun triggerOfflineSync() = Unit
        val lockscreenLyricsCalls = mutableListOf<Boolean>()
        override fun setStatusBarLyricsEnabled(enabled: Boolean) = Unit
        override fun setLockscreenLyricsEnabled(enabled: Boolean) {
            lockscreenLyricsCalls += enabled
        }
        override fun updateLiveLyricLine(text: String?) = Unit
    }

    private class EmptyServerRepository : ServerRepository {
        override val servers: Flow<ImmutableList<ServerConfig>> = flowOf(persistentListOf())
        override val activeServer: Flow<ServerConfig?> = flowOf(null)
        override suspend fun testAndSaveServer(draft: ServerDraft): Result<ServerConfig> = Result.failure(UnsupportedOperationException())
        override suspend fun saveLocalFolderServer(name: String, folderUri: String, existingId: ServerId?): Result<ServerConfig> = Result.failure(UnsupportedOperationException())
        override suspend fun setActiveServer(serverId: ServerId) = Unit
        override suspend fun deleteServer(serverId: ServerId) = Unit
        override suspend fun updateMusicFolder(serverId: ServerId, folderId: String?) = Unit
        override suspend fun getDecryptedSecret(serverId: ServerId): String? = null
    }

    private class InMemoryPlaybackSettingsRepository : PlaybackSettingsRepository {
        private val state = MutableStateFlow(PlaybackSettings())
        override val settings: Flow<PlaybackSettings> = state
        override suspend fun updateWifiProfile(profile: TranscodeProfile) = state.update { it.copy(wifiProfile = profile) }
        override suspend fun updateCellularProfile(profile: TranscodeProfile) = state.update { it.copy(cellularProfile = profile) }
        override suspend fun updateReplayGainMode(mode: ReplayGainMode) = state.update { it.copy(replayGainMode = mode) }
        override suspend fun updateReplayGainPreAmpDb(preAmpDb: Double) = state.update { it.copy(replayGainPreAmpDb = preAmpDb) }
        override suspend fun updateCrossfadeDurationSec(seconds: Int) = state.update { it.copy(crossfadeDurationSec = seconds) }
        override suspend fun updateCacheSizeLimitMb(limitMb: Int) = state.update { it.copy(cacheSizeLimitMb = limitMb) }
        override suspend fun updateOfflineMode(enabled: Boolean) = state.update { it.copy(offlineMode = enabled) }
        override suspend fun updateWifiOnlyDownloads(wifiOnly: Boolean) = state.update { it.copy(wifiOnlyDownloads = wifiOnly) }
        override suspend fun updateOfflineDownloadQuality(quality: OfflineDownloadQuality) = state.update { it.copy(offlineDownloadQuality = quality) }
        var playbackSpeedWriteCount = 0
        override suspend fun updatePlaybackSpeed(speed: Float) {
            playbackSpeedWriteCount += 1
            state.update { it.copy(playbackSpeed = speed) }
        }
        override suspend fun updateLockPitch(lockPitch: Boolean) = state.update { it.copy(lockPitch = lockPitch) }
        var lockscreenWriteCount = 0
        override suspend fun updateStatusBarLyricsEnabled(enabled: Boolean) = state.update { it.copy(statusBarLyricsEnabled = enabled) }
        override suspend fun setLockscreenLyricsEnabled(enabled: Boolean) {
            lockscreenWriteCount += 1
            state.update { it.copy(lockscreenLyricsEnabled = enabled) }
        }
        override suspend fun updateSettings(transform: (PlaybackSettings) -> PlaybackSettings) = state.update(transform)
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
