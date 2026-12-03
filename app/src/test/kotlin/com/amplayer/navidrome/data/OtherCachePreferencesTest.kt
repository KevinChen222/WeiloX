package com.amplayer.navidrome.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.amplayer.navidrome.core.model.CacheRefreshPreset
import com.amplayer.navidrome.core.model.CacheRuntimePolicy
import com.amplayer.navidrome.core.model.OtherCacheQuotaAllocation
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OtherCachePreferencesTest {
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
    fun `legacy image_cache_limit_mb migrates idempotently to otherCacheLimitMb and keeps alias aligned`() = runBlocking {
        val file = File(folder.root, "migrate_legacy_image_limit.preferences_pb")
        val legacyKey = intPreferencesKey("image_cache_limit_mb")
        val newKey = intPreferencesKey("other_cache_limit_mb")

        withDataStore(file) { store ->
            store.edit { prefs ->
                prefs[legacyKey] = 512
            }
        }

        // Repeated reads without writing stay idempotent and sync CacheRuntimePolicy
        withDataStore(file) { store ->
            val repo = AppUiPreferencesRepository(dataStore = store, context = null)
            val firstRead = repo.preferences.first()
            val secondRead = repo.preferences.first()
            assertEquals(512, firstRead.otherCacheLimitMb)
            assertEquals(512, firstRead.imageCacheLimitMb)
            assertEquals(CacheRefreshPreset.STANDARD, firstRead.cacheRefreshPreset)
            assertEquals(firstRead, secondRead)
            assertEquals(512, CacheRuntimePolicy.otherCacheLimitMb)
            assertEquals(CacheRefreshPreset.STANDARD, CacheRuntimePolicy.refreshPreset)

            // Updating via setOtherCacheLimitMb writes new key and clamps bounds
            repo.setOtherCacheLimitMb(1024)
            val updated = repo.preferences.first()
            assertEquals(1024, updated.otherCacheLimitMb)
            assertEquals(1024, updated.imageCacheLimitMb)
            assertEquals(1024, CacheRuntimePolicy.otherCacheLimitMb)
            assertEquals(1024, store.data.first()[newKey])
        }

        // New key takes priority over legacy key when both exist with different values
        withDataStore(file) { store ->
            store.edit { prefs ->
                prefs[legacyKey] = 128
                prefs[newKey] = 2048
            }
            val repo = AppUiPreferencesRepository(dataStore = store, context = null)
            val snapshot = repo.preferences.first()
            assertEquals(2048, snapshot.otherCacheLimitMb)
            assertEquals(2048, snapshot.imageCacheLimitMb)
            assertEquals(2048, CacheRuntimePolicy.otherCacheLimitMb)
        }
    }

    @Test
    fun `cacheRefreshPreset persists across sessions, syncs CacheRuntimePolicy, and falls back to STANDARD`() = runBlocking {
        val file = File(folder.root, "refresh_preset.preferences_pb")
        val presetKey = stringPreferencesKey("cache_refresh_preset")

        withDataStore(file) { store ->
            val repo = AppUiPreferencesRepository(dataStore = store, context = null)
            assertEquals(CacheRefreshPreset.STANDARD, repo.preferences.first().cacheRefreshPreset)

            repo.setCacheRefreshPreset(CacheRefreshPreset.DATA_SAVER)
            assertEquals(CacheRefreshPreset.DATA_SAVER, CacheRuntimePolicy.refreshPreset)
            assertEquals(CacheRefreshPreset.DATA_SAVER, repo.preferences.first().cacheRefreshPreset)
        }

        // Reopen DataStore to verify persistence
        CacheRuntimePolicy.refreshPreset = CacheRefreshPreset.STANDARD
        withDataStore(file) { store ->
            val repo = AppUiPreferencesRepository(dataStore = store, context = null)
            val snapshot = repo.preferences.first()
            assertEquals(CacheRefreshPreset.DATA_SAVER, snapshot.cacheRefreshPreset)
            assertEquals(CacheRefreshPreset.DATA_SAVER, CacheRuntimePolicy.refreshPreset)

            repo.setCacheRefreshPreset(CacheRefreshPreset.FAST)
            assertEquals(CacheRefreshPreset.FAST, repo.preferences.first().cacheRefreshPreset)
            assertEquals(CacheRefreshPreset.FAST, CacheRuntimePolicy.refreshPreset)
        }

        // Unknown raw preset string gracefully falls back to STANDARD
        withDataStore(file) { store ->
            store.edit { prefs ->
                prefs[presetKey] = "UNKNOWN_FUTURE_TIER"
            }
            val repo = AppUiPreferencesRepository(dataStore = store, context = null)
            assertEquals(CacheRefreshPreset.STANDARD, repo.preferences.first().cacheRefreshPreset)
            assertEquals(CacheRefreshPreset.STANDARD, CacheRuntimePolicy.refreshPreset)
        }
    }

    @Test
    fun `setImageCacheLimitMb delegates to setOtherCacheLimitMb with clamping`() = runBlocking {
        val file = File(folder.root, "legacy_setter_delegate.preferences_pb")
        withDataStore(file) { store ->
            val repo = AppUiPreferencesRepository(dataStore = store, context = null)
            repo.setImageCacheLimitMb(16)
            assertEquals(OtherCacheQuotaAllocation.MIN_LIMIT_MB, repo.preferences.first().otherCacheLimitMb)
            assertEquals(OtherCacheQuotaAllocation.MIN_LIMIT_MB, CacheRuntimePolicy.otherCacheLimitMb)

            repo.setOtherCacheLimitMb(9999)
            assertEquals(OtherCacheQuotaAllocation.MAX_LIMIT_MB, repo.preferences.first().otherCacheLimitMb)
            assertEquals(OtherCacheQuotaAllocation.MAX_LIMIT_MB, CacheRuntimePolicy.otherCacheLimitMb)
        }
    }

    private suspend fun withDataStore(file: File, block: suspend (DataStore<Preferences>) -> Unit) {
        val job = Job()
        try {
            val store = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + job)) { file }
            block(store)
        } finally {
            job.cancelAndJoin()
        }
    }
}
