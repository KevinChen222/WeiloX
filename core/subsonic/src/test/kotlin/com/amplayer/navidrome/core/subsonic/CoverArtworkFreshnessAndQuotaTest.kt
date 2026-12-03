package com.amplayer.navidrome.core.subsonic

import android.content.SharedPreferences
import com.amplayer.navidrome.core.model.CacheRefreshPreset
import com.amplayer.navidrome.core.model.CacheResourceKind
import com.amplayer.navidrome.core.model.CacheRuntimePolicy
import com.amplayer.navidrome.core.model.OtherCacheQuotaAllocation
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.TranscodeProfile
import java.nio.file.Files
import java.nio.file.attribute.FileTime
import java.util.Base64
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CoverArtworkFreshnessAndQuotaTest {
    @get:Rule val folder = TemporaryFolder()

    private val detail = CoverArtworkKey(ServerId("server-a"), "album-art", CoverArtworkCache.DETAIL_SIZE_PX)
    private val album = CoverArtworkAlbum(albumId = "album-a", albumTitle = "Record", albumArtist = "Artist")
    private val pngV1 = Base64.getDecoder().decode(
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+X2RgAAAAASUVORK5CYII=",
    )
    private val pngV2 = pngV1 + byteArrayOf(0x42, 0x43, 0x44, 0x45)

    @Test
    fun `frequent LRU reads advance file mtime without extending validatedAtEpochMs`() {
        val directory = folder.newFolder()
        val disk = CoverArtworkDiskStore(directory) { 1_000_000L }
        val initialValidatedAt = 10_000_000L
        disk.write(
            key = detail,
            bytes = pngV1,
            validatedAtEpochMs = initialValidatedAt,
            etag = "\"v1\"",
            lastModified = "Wed, 21 Oct 2015 07:28:00 GMT",
        )
        val artworkFile = directory.listFiles()!!.single { it.extension.isEmpty() }
        Files.setLastModifiedTime(artworkFile.toPath(), FileTime.fromMillis(5_000L))

        repeat(5) {
            val entry = requireNotNull(disk.readEntry(detail))
            assertArrayEquals(pngV1, entry.bytes)
            assertEquals(initialValidatedAt, entry.validatedAtEpochMs)
            assertEquals("\"v1\"", entry.etag)
            assertEquals("Wed, 21 Oct 2015 07:28:00 GMT", entry.lastModified)
        }
        assertTrue(artworkFile.lastModified() > 5_000L)

        // Legacy artwork file without .meta falls back to pre-touch mtime and preserves it across reads.
        val legacyKey = detail.copy(coverArtId = "legacy-art")
        val legacyDir = folder.newFolder()
        val legacyDisk = CoverArtworkDiskStore(legacyDir) { 1_000_000L }
        val legacyFile = legacyDir.resolve(legacyDisk.fileNameFor(legacyKey))
        legacyFile.writeBytes(pngV1)
        val legacyTimestamp = 20_000_000L
        Files.setLastModifiedTime(legacyFile.toPath(), FileTime.fromMillis(legacyTimestamp))

        val firstLegacy = requireNotNull(legacyDisk.readEntry(legacyKey))
        assertEquals(legacyTimestamp, firstLegacy.validatedAtEpochMs)
        assertTrue(legacyFile.lastModified() > legacyTimestamp)
        val secondLegacy = requireNotNull(legacyDisk.readEntry(legacyKey))
        assertEquals(legacyTimestamp, secondLegacy.validatedAtEpochMs)
    }

    @Test
    fun `fresh cache hit within TTL triggers zero network requests across refresh presets`() = runBlocking {
        val originalPreset = CacheRuntimePolicy.refreshPreset
        try {
            MockWebServer().use { server ->
                server.start()
                server.enqueue(imageResponse(pngV1, etag = "\"v1\""))
                val urls = TestUrls(server)
                val client = OkHttpClient()
                val dir = folder.newFolder()
                var wallNow = 1_700_000_000_000L
                val cache = CoverArtworkCache(
                    disk = CoverArtworkDiskStore(dir) { 1_000_000L },
                    nowMs = { 0L },
                    jitterMs = { 0L },
                    wallClockMs = { wallNow },
                )

                assertArrayEquals(pngV1, cache.load(detail, client, urls, album = album)?.bytes)
                assertEquals(1, server.requestCount)

                wallNow += 13 * DAY_MS
                for (preset in CacheRefreshPreset.entries) {
                    CacheRuntimePolicy.refreshPreset = preset
                    assertArrayEquals(pngV1, cache.load(detail, client, urls, album = album)?.bytes)
                }
                cache.awaitIdleRevalidations()
                assertEquals(1, server.requestCount)

                wallNow += 2 * DAY_MS // 15 days total: fresh for STANDARD (30d) and DATA_SAVER (60d)
                CacheRuntimePolicy.refreshPreset = CacheRefreshPreset.STANDARD
                val restarted = CoverArtworkCache(
                    disk = CoverArtworkDiskStore(dir) { 1_000_000L },
                    nowMs = { 0L },
                    jitterMs = { 0L },
                    wallClockMs = { wallNow },
                )
                assertArrayEquals(pngV1, restarted.load(detail, client, urls, album = album)?.bytes)
                restarted.awaitIdleRevalidations()
                assertEquals(1, server.requestCount)
            }
        } finally {
            CacheRuntimePolicy.refreshPreset = originalPreset
        }
    }

    @Test
    fun `stale hit returns cached artwork immediately and renews validatedAt on 304 with If-None-Match`() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val lastMod = "Mon, 01 Jan 2024 00:00:00 GMT"
            server.enqueue(imageResponse(pngV1, etag = "\"etag-1\"", lastModified = lastMod))
            server.enqueue(
                MockResponse()
                    .setResponseCode(304)
                    .setHeadersDelay(150, TimeUnit.MILLISECONDS),
            )
            val urls = TestUrls(server)
            val client = OkHttpClient()
            val dir = folder.newFolder()
            val store = CoverArtworkDiskStore(dir) { 1_000_000L }
            var wallNow = 1_700_000_000_000L
            val ttlMs = 30 * DAY_MS
            val cache = CoverArtworkCache(
                disk = store,
                nowMs = { 0L },
                jitterMs = { 0L },
                wallClockMs = { wallNow },
                ttlMsProvider = { ttlMs },
            )

            assertArrayEquals(pngV1, cache.load(detail, client, urls, album = album)?.bytes)
            assertNotNull(withContext(Dispatchers.IO) { server.takeRequest(5, TimeUnit.SECONDS) })

            wallNow += 31 * DAY_MS
            val firstStale = cache.load(detail, client, urls, album = album)
            val secondStale = cache.load(detail, client, urls, album = album)
            assertArrayEquals(pngV1, firstStale?.bytes)
            assertArrayEquals(pngV1, secondStale?.bytes)

            val conditionalReq = withContext(Dispatchers.IO) { server.takeRequest(5, TimeUnit.SECONDS) }
            assertEquals("\"etag-1\"", conditionalReq?.getHeader("If-None-Match"))
            assertEquals(lastMod, conditionalReq?.getHeader("If-Modified-Since"))

            cache.awaitIdleRevalidations()
            assertEquals(2, server.requestCount)

            val refreshedDisk = requireNotNull(store.readEntry(detail))
            assertArrayEquals(pngV1, refreshedDisk.bytes)
            assertEquals(wallNow, refreshedDisk.validatedAtEpochMs)
            assertEquals("\"etag-1\"", refreshedDisk.etag)
            assertEquals(lastMod, refreshedDisk.lastModified)

            // Subsequent reads within renewed TTL perform zero network requests.
            wallNow += 1 * DAY_MS
            assertArrayEquals(pngV1, cache.load(detail, client, urls, album = album)?.bytes)
            cache.awaitIdleRevalidations()
            val restarted = CoverArtworkCache(
                disk = store,
                nowMs = { 0L },
                jitterMs = { 0L },
                wallClockMs = { wallNow },
                ttlMsProvider = { ttlMs },
            )
            assertArrayEquals(pngV1, restarted.load(detail, client, urls, album = album)?.bytes)
            restarted.awaitIdleRevalidations()
            assertEquals(2, server.requestCount)
        }
    }

    @Test
    fun `stale hit receiving 200 OK replaces disk and memory bytes atomically and updates meta`() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(imageResponse(pngV1, etag = "\"etag-v1\""))
            server.enqueue(
                imageResponse(
                    bytes = pngV2,
                    etag = "\"etag-v2\"",
                    lastModified = "Tue, 02 Jan 2024 00:00:00 GMT",
                ),
            )
            val urls = TestUrls(server)
            val client = OkHttpClient()
            val dir = folder.newFolder()
            val store = CoverArtworkDiskStore(dir) { 1_000_000L }
            var wallNow = 1_700_000_000_000L
            val ttlMs = 14 * DAY_MS
            val cache = CoverArtworkCache(
                disk = store,
                nowMs = { 0L },
                jitterMs = { 0L },
                wallClockMs = { wallNow },
                ttlMsProvider = { ttlMs },
            )

            assertArrayEquals(pngV1, cache.load(detail, client, urls, album = album)?.bytes)
            assertNotNull(withContext(Dispatchers.IO) { server.takeRequest(5, TimeUnit.SECONDS) })

            wallNow += 15 * DAY_MS
            val callbackHits = AtomicInteger()
            val immediate = cache.load(
                key = detail,
                client = client,
                urlProvider = urls,
                album = album,
                onRevalidatedUpdated = { callbackHits.incrementAndGet() },
            )
            assertArrayEquals(pngV1, immediate?.bytes)

            val conditionalReq = withContext(Dispatchers.IO) { server.takeRequest(5, TimeUnit.SECONDS) }
            assertEquals("\"etag-v1\"", conditionalReq?.getHeader("If-None-Match"))

            cache.awaitIdleRevalidations()
            assertEquals(1, callbackHits.get())
            assertEquals(2, server.requestCount)

            // Memory now serves the replacement bytes.
            val hot = cache.load(detail, client, urls, album = album, allowNetwork = false)
            assertArrayEquals(pngV2, hot?.bytes)
            assertTrue(hot?.fromMemory == true)

            // Disk and album index now serve the replacement bytes and refreshed metadata.
            val diskEntry = requireNotNull(store.readEntry(detail))
            assertArrayEquals(pngV2, diskEntry.bytes)
            assertEquals(wallNow, diskEntry.validatedAtEpochMs)
            assertEquals("\"etag-v2\"", diskEntry.etag)
            assertEquals("Tue, 02 Jan 2024 00:00:00 GMT", diskEntry.lastModified)

            val restarted = CoverArtworkCache(
                disk = store,
                nowMs = { 0L },
                jitterMs = { 0L },
                wallClockMs = { wallNow },
                ttlMsProvider = { ttlMs },
            )
            val albumReuse = restarted.load(
                key = detail.copy(coverArtId = "track-art", sizePx = 400),
                client = client,
                urlProvider = urls,
                album = album,
                allowNetwork = false,
            )
            assertArrayEquals(pngV2, albumReuse?.bytes)
            assertEquals(2, server.requestCount)
        }
    }

    @Test
    fun `stale hit preserves existing artwork when offline, failing, or receiving invalid payload`() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(imageResponse(pngV1, etag = "\"etag-1\""))
            server.enqueue(MockResponse().setResponseCode(503))
            server.enqueue(MockResponse().setBody("{\"subsonic-response\":{\"status\":\"failed\"}}"))
            val urls = TestUrls(server)
            val client = OkHttpClient()
            val store = CoverArtworkDiskStore(folder.newFolder()) { 1_000_000L }
            var monoNow = 0L
            var wallNow = 1_700_000_000_000L
            val cache = CoverArtworkCache(
                disk = store,
                nowMs = { monoNow },
                jitterMs = { 0L },
                wallClockMs = { wallNow },
                ttlMsProvider = { 30 * DAY_MS },
            )

            assertArrayEquals(pngV1, cache.load(detail, client, urls)?.bytes)
            wallNow += 31 * DAY_MS

            // Offline mode skips revalidation and serves existing bytes.
            assertArrayEquals(pngV1, cache.load(detail, client, urls, allowNetwork = false)?.bytes)
            cache.awaitIdleRevalidations()
            assertEquals(1, server.requestCount)

            // Server 503 keeps old bytes intact.
            assertArrayEquals(pngV1, cache.load(detail, client, urls)?.bytes)
            cache.awaitIdleRevalidations()
            assertEquals(2, server.requestCount)
            assertArrayEquals(pngV1, store.readEntry(detail)?.bytes)

            // Advance past transient cooldown; invalid JSON 200 payload keeps old bytes intact.
            monoNow += 60_000L
            assertArrayEquals(pngV1, cache.load(detail, client, urls)?.bytes)
            cache.awaitIdleRevalidations()
            assertEquals(3, server.requestCount)
            assertArrayEquals(pngV1, store.readEntry(detail)?.bytes)
            assertArrayEquals(pngV1, cache.load(detail, client, urls, allowNetwork = false)?.bytes)
        }
    }

    @Test
    fun `clearDisk prevents in-flight conditional revalidation from writing dirty data`() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(imageResponse(pngV1, etag = "\"etag-1\""))
            server.enqueue(imageResponse(pngV2, etag = "\"etag-2\"").setBodyDelay(250, TimeUnit.MILLISECONDS))
            val urls = TestUrls(server)
            val client = OkHttpClient()
            val store = CoverArtworkDiskStore(folder.newFolder()) { 1_000_000L }
            var wallNow = 1_700_000_000_000L
            val cache = CoverArtworkCache(
                disk = store,
                nowMs = { 0L },
                jitterMs = { 0L },
                wallClockMs = { wallNow },
                ttlMsProvider = { 30 * DAY_MS },
            )

            assertArrayEquals(pngV1, cache.load(detail, client, urls, album = album)?.bytes)
            assertNotNull(withContext(Dispatchers.IO) { server.takeRequest(5, TimeUnit.SECONDS) })

            wallNow += 31 * DAY_MS
            assertArrayEquals(pngV1, cache.load(detail, client, urls, album = album)?.bytes)
            val revalReq = withContext(Dispatchers.IO) { server.takeRequest(5, TimeUnit.SECONDS) }
            assertEquals("\"etag-1\"", revalReq?.getHeader("If-None-Match"))

            cache.clearDisk()
            cache.awaitIdleRevalidations()

            assertNull(cache.load(detail, client, urls, album = album, allowNetwork = false))
            assertNull(store.readEntry(detail))
            assertEquals(0L, store.usedBytes())
        }
    }

    @Test
    fun `lowering disk quota trims oldest entries immediately along with companion meta files`() {
        val dir = folder.newFolder()
        var quotaBytes = 10_000L
        val store = CoverArtworkDiskStore(dir) { quotaBytes }
        val payload = ByteArray(500) { (it and 0xFF).toByte() }
        val art1 = detail.copy(coverArtId = "art-1")
        val art2 = detail.copy(coverArtId = "art-2")
        val art3 = detail.copy(coverArtId = "art-3")

        store.write(art1, payload, validatedAtEpochMs = 1_000L)
        store.write(art2, payload, validatedAtEpochMs = 2_000L)
        store.write(art3, payload, validatedAtEpochMs = 3_000L)

        Files.setLastModifiedTime(dir.resolve(store.fileNameFor(art1)).toPath(), FileTime.fromMillis(1_000L))
        Files.setLastModifiedTime(dir.resolve(store.fileNameFor(art2)).toPath(), FileTime.fromMillis(2_000L))
        Files.setLastModifiedTime(dir.resolve(store.fileNameFor(art3)).toPath(), FileTime.fromMillis(3_000L))
        assertEquals(3, dir.listFiles()!!.count { it.extension == "meta" })

        quotaBytes = 600L
        store.trim(quotaBytes)

        assertTrue(store.usedBytes() <= quotaBytes)
        assertNull(store.readEntry(art1))
        assertNull(store.readEntry(art2))
        assertNotNull(store.readEntry(art3))
        assertEquals(1, dir.listFiles()!!.count { it.extension == "meta" })

        // Subsequent write dynamically respects the lowered quota lambda.
        Files.setLastModifiedTime(dir.resolve(store.fileNameFor(art3)).toPath(), FileTime.fromMillis(3_000L))
        val art4 = detail.copy(coverArtId = "art-4")
        store.write(art4, payload, validatedAtEpochMs = 4_000L)
        assertTrue(store.usedBytes() <= quotaBytes)
        assertNull(store.readEntry(art3))
        assertNotNull(store.readEntry(art4))
        assertEquals(1, dir.listFiles()!!.count { it.extension == "meta" })
    }

    @Test
    fun `CoverArtworkStorage migrates legacy quota key, dual-writes, syncs runtime policy, and aligns allocations`() {
        val originalLimit = CacheRuntimePolicy.otherCacheLimitMb
        try {
            val prefs = InMemorySharedPreferences()
            assertEquals(256, CoverArtworkStorage.readQuotaMb(prefs))

            prefs.edit().putInt(CoverArtworkStorage.QUOTA_KEY, 512).apply()
            assertEquals(512, CoverArtworkStorage.readQuotaMb(prefs))

            prefs.edit().putInt(CoverArtworkStorage.OTHER_CACHE_QUOTA_KEY, 1024).apply()
            assertEquals(1024, CoverArtworkStorage.readQuotaMb(prefs))

            val persisted = CoverArtworkStorage.persistQuotaMb(prefs, 128)
            assertEquals(128, persisted)
            assertEquals(128, prefs.getInt(CoverArtworkStorage.OTHER_CACHE_QUOTA_KEY, -1))
            assertEquals(128, prefs.getInt(CoverArtworkStorage.QUOTA_KEY, -1))
            assertEquals(128, CacheRuntimePolicy.otherCacheLimitMb)

            val clamped = CoverArtworkStorage.persistQuotaMb(prefs, 9999)
            assertEquals(2048, clamped)
            assertEquals(2048, CacheRuntimePolicy.otherCacheLimitMb)

            for (mb in listOf(64, 128, 256, 512, 1024, 2048)) {
                val expected = OtherCacheQuotaAllocation.forLimitMb(mb)
                assertEquals(expected.remoteArtworkBytes, CoverArtworkStorage.remoteQuotaBytes(mb))
                assertEquals(expected.localPreviewBytes, CoverArtworkStorage.coilQuotaBytes(mb))
            }
            assertEquals(
                CacheResourceKind.REMOTE_ARTWORK.standardTtlMs,
                30 * DAY_MS,
            )
        } finally {
            CacheRuntimePolicy.otherCacheLimitMb = originalLimit
        }
    }

    private fun imageResponse(
        bytes: ByteArray,
        etag: String? = null,
        lastModified: String? = null,
    ): MockResponse = MockResponse()
        .setHeader("Content-Type", "image/png")
        .apply {
            if (etag != null) setHeader("ETag", etag)
            if (lastModified != null) setHeader("Last-Modified", lastModified)
        }
        .setBody(Buffer().write(bytes))

    private class TestUrls(private val server: MockWebServer) : CoverArtUrlProvider {
        val resolutions = AtomicInteger()

        override suspend fun buildCoverArtUrl(serverId: ServerId, coverArtId: String, sizePx: Int?): String =
            server.url("/rest/getCoverArt").newBuilder()
                .addQueryParameter("id", coverArtId)
                .addQueryParameter("size", sizePx.toString())
                .addQueryParameter("s", resolutions.incrementAndGet().toString())
                .build().toString()

        override suspend fun buildStreamUrl(
            serverId: ServerId,
            songId: String,
            transcodeProfile: TranscodeProfile,
            timeOffsetSec: Int?,
            estimateContentLength: Boolean,
        ): String? = null
    }

    private class InMemorySharedPreferences : SharedPreferences {
        private val data = linkedMapOf<String, Any?>()

        override fun getAll(): MutableMap<String, *> = LinkedHashMap(data)

        override fun getString(key: String?, defValue: String?): String? =
            (data[key] as? String) ?: defValue

        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            (data[key] as? Set<String>)?.toMutableSet() ?: defValues

        override fun getInt(key: String?, defValue: Int): Int =
            (data[key] as? Int) ?: defValue

        override fun getLong(key: String?, defValue: Long): Long =
            (data[key] as? Long) ?: defValue

        override fun getFloat(key: String?, defValue: Float): Float =
            (data[key] as? Float) ?: defValue

        override fun getBoolean(key: String?, defValue: Boolean): Boolean =
            (data[key] as? Boolean) ?: defValue

        override fun contains(key: String?): Boolean = key != null && data.containsKey(key)

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val staged = linkedMapOf<String, Any?>()
            private val removed = linkedSetOf<String>()
            private var clearAll = false

            override fun putString(key: String?, value: String?): SharedPreferences.Editor = apply {
                if (key != null) staged[key] = value
            }

            override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor = apply {
                if (key != null) staged[key] = values?.toSet()
            }

            override fun putInt(key: String?, value: Int): SharedPreferences.Editor = apply {
                if (key != null) staged[key] = value
            }

            override fun putLong(key: String?, value: Long): SharedPreferences.Editor = apply {
                if (key != null) staged[key] = value
            }

            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = apply {
                if (key != null) staged[key] = value
            }

            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = apply {
                if (key != null) staged[key] = value
            }

            override fun remove(key: String?): SharedPreferences.Editor = apply {
                if (key != null) removed.add(key)
            }

            override fun clear(): SharedPreferences.Editor = apply {
                clearAll = true
            }

            override fun commit(): Boolean {
                apply()
                return true
            }

            override fun apply() {
                if (clearAll) data.clear()
                removed.forEach { data.remove(it) }
                data.putAll(staged)
            }
        }

        override fun registerOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) = Unit

        override fun unregisterOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) = Unit
    }

    companion object {
        private const val DAY_MS = 24L * 60L * 60L * 1_000L
    }
}
