package com.amplayer.navidrome.core.designsystem.cover

import com.amplayer.navidrome.core.model.OtherCacheQuotaAllocation
import com.amplayer.navidrome.core.subsonic.CoverArtworkStorage
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AmImageLoaderFactoryTest {

    @Test
    fun `clampQuotaMb bounds values to 64 through 2048 MB with 256 MB default`() {
        assertEquals(256, AmImageLoaderFactory.DEFAULT_DISK_CACHE_QUOTA_MB)
        assertEquals(64, AmImageLoaderFactory.clampQuotaMb(0))
        assertEquals(64, AmImageLoaderFactory.clampQuotaMb(-50))
        assertEquals(64, AmImageLoaderFactory.clampQuotaMb(63))
        assertEquals(64, AmImageLoaderFactory.clampQuotaMb(64))
        assertEquals(128, AmImageLoaderFactory.clampQuotaMb(128))
        assertEquals(256, AmImageLoaderFactory.clampQuotaMb(256))
        assertEquals(512, AmImageLoaderFactory.clampQuotaMb(512))
        assertEquals(1024, AmImageLoaderFactory.clampQuotaMb(1024))
        assertEquals(2048, AmImageLoaderFactory.clampQuotaMb(2048))
        assertEquals(2048, AmImageLoaderFactory.clampQuotaMb(4096))
    }

    @Test
    fun `computeDirectoryBytes sums entry files, ignores journal metadata, and handles missing dir`() {
        val tempRoot = Files.createTempDirectory("am_img_cache_test").toFile()
        try {
            val missing = File(tempRoot, "does_not_exist")
            assertEquals(0L, AmImageLoaderFactory.computeDirectoryBytes(missing))

            val cacheDir = File(tempRoot, AmImageLoaderFactory.DISK_CACHE_DIR_NAME).apply { mkdirs() }
            File(cacheDir, "journal").writeBytes(ByteArray(128))
            File(cacheDir, "journal.tmp").writeBytes(ByteArray(64))
            File(cacheDir, "entry_a.0").writeBytes(ByteArray(1024))
            File(cacheDir, "entry_b.0").writeBytes(ByteArray(2048))

            assertEquals(3072L, AmImageLoaderFactory.computeDirectoryBytes(cacheDir))
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun `trimDirectoryToMaxBytes evicts oldest entries first while preserving journal and newest files`() {
        val tempRoot = Files.createTempDirectory("am_img_trim_test").toFile()
        try {
            val cacheDir = File(tempRoot, AmImageLoaderFactory.DISK_CACHE_DIR_NAME).apply { mkdirs() }
            val journal = File(cacheDir, "journal").apply { writeBytes(ByteArray(96)) }
            val oldest = File(cacheDir, "old.0").apply {
                writeBytes(ByteArray(1000))
                setLastModified(1_000L)
            }
            val middle = File(cacheDir, "mid.0").apply {
                writeBytes(ByteArray(1000))
                setLastModified(2_000L)
            }
            val newest = File(cacheDir, "new.0").apply {
                writeBytes(ByteArray(1000))
                setLastModified(3_000L)
            }

            AmImageLoaderFactory.trimDirectoryToMaxBytes(cacheDir, maxBytes = 1500L)

            assertTrue(journal.exists())
            assertFalse(oldest.exists())
            assertFalse(middle.exists())
            assertTrue(newest.exists())
            assertEquals(1000L, AmImageLoaderFactory.computeDirectoryBytes(cacheDir))
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun `other cache quota key and local preview dynamic trim respect active allocation`() {
        assertEquals("other_cache_quota_mb", AmImageLoaderFactory.KEY_OTHER_CACHE_QUOTA_MB)
        assertEquals(
            OtherCacheQuotaAllocation.forLimitMb(256).localPreviewBytes,
            CoverArtworkStorage.coilQuotaBytes(256),
        )
        assertEquals(
            OtherCacheQuotaAllocation.forLimitMb(256).remoteArtworkBytes,
            CoverArtworkStorage.remoteQuotaBytes(256),
        )

        val tempRoot = Files.createTempDirectory("am_img_dynamic_trim_test").toFile()
        try {
            val cacheDir = File(tempRoot, AmImageLoaderFactory.DISK_CACHE_DIR_NAME).apply { mkdirs() }
            val journal = File(cacheDir, "journal").apply { writeBytes(ByteArray(64)) }
            val oldest = File(cacheDir, "a.0").apply {
                writeBytes(ByteArray(1000))
                setLastModified(1_000L)
            }
            val newest = File(cacheDir, "b.0").apply {
                writeBytes(ByteArray(1000))
                setLastModified(2_000L)
            }

            // Reserve headroom for an incoming 600-byte preview inside a 1800-byte dynamic cap.
            AmImageLoaderFactory.trimLocalPreviewCacheToQuota(
                cacheDir = cacheDir,
                maxBytes = 1800L,
                diskCache = null,
                incomingBytes = 600L,
            )

            assertTrue(journal.exists())
            assertFalse(oldest.exists())
            assertTrue(newest.exists())
            assertEquals(1000L, AmImageLoaderFactory.computeDirectoryBytes(cacheDir))
        } finally {
            tempRoot.deleteRecursively()
        }
    }
}
