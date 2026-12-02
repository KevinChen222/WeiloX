package com.amplayer.navidrome.core.lyrics.share

import java.io.ByteArrayOutputStream
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsShareExporterTest {

    @Test
    fun `happy path writes stream publishes entry and never deletes uri`() {
        val deleted = mutableListOf<String>()
        val written = ByteArrayOutputStream()
        var publishedUri: String? = null

        val result = savePendingMediaStoreEntry(
            insertPending = { "content://media/external/images/media/42" },
            openOutputStream = { written },
            writeContent = { out ->
                out.write(byteArrayOf(1, 2, 3))
                true
            },
            publishEntry = { uri ->
                publishedUri = uri
                1
            },
            deleteEntry = { deleted += it },
        )

        assertTrue(result.isSuccess)
        assertEquals("content://media/external/images/media/42", result.getOrNull())
        assertEquals("content://media/external/images/media/42", publishedUri)
        assertEquals(3, written.size())
        assertTrue("Successful save must not delete the published URI", deleted.isEmpty())
    }

    @Test
    fun `null output stream deletes pending uri and reports original error`() {
        val deleted = mutableListOf<String>()
        var publishCalled = false

        val result = savePendingMediaStoreEntry(
            insertPending = { "content://media/external/images/media/101" },
            openOutputStream = { null },
            writeContent = { true },
            publishEntry = {
                publishCalled = true
                1
            },
            deleteEntry = { deleted += it },
        )

        assertTrue(result.isFailure)
        assertEquals(listOf("content://media/external/images/media/101"), deleted)
        assertTrue(!publishCalled)
        assertTrue(result.exceptionOrNull()?.message?.contains("output stream") == true)
    }

    @Test
    fun `compress returning false deletes pending uri and reports compression failure`() {
        val deleted = mutableListOf<String>()
        var publishCalled = false

        val result = savePendingMediaStoreEntry(
            insertPending = { "content://media/external/images/media/102" },
            openOutputStream = { ByteArrayOutputStream() },
            writeContent = { false },
            publishEntry = {
                publishCalled = true
                1
            },
            deleteEntry = { deleted += it },
        )

        assertTrue(result.isFailure)
        assertEquals(listOf("content://media/external/images/media/102"), deleted)
        assertTrue(!publishCalled)
        assertTrue(result.exceptionOrNull()?.message?.contains("PNG compression failed") == true)
    }

    @Test
    fun `write IOException deletes pending uri and preserves original exception even if cleanup throws`() {
        val deleted = mutableListOf<String>()
        val rootCause = IOException("disk full")
        val cleanupCause = SecurityException("provider busy")

        val result = savePendingMediaStoreEntry(
            insertPending = { "content://media/external/images/media/103" },
            openOutputStream = { ByteArrayOutputStream() },
            writeContent = { throw rootCause },
            publishEntry = { 1 },
            deleteEntry = { uri ->
                deleted += uri
                throw cleanupCause
            },
        )

        assertTrue(result.isFailure)
        assertEquals(listOf("content://media/external/images/media/103"), deleted)
        assertSame(rootCause, result.exceptionOrNull())
        assertEquals(listOf(cleanupCause), result.exceptionOrNull()?.suppressed?.toList())
    }

    @Test
    fun `publish returning zero rows deletes pending uri and fails`() {
        val deleted = mutableListOf<String>()

        val result = savePendingMediaStoreEntry(
            insertPending = { "content://media/external/images/media/104" },
            openOutputStream = { ByteArrayOutputStream() },
            writeContent = { true },
            publishEntry = { 0 },
            deleteEntry = { deleted += it },
        )

        assertTrue(result.isFailure)
        assertEquals(listOf("content://media/external/images/media/104"), deleted)
        assertTrue(result.exceptionOrNull()?.message?.contains("updatedRows=0") == true)
    }
}
