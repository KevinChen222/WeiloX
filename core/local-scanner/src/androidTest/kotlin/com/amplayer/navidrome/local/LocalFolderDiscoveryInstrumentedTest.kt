package com.amplayer.navidrome.local

import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LocalFolderDiscoveryInstrumentedTest {
    @Test
    fun partialSafRootIsRejectedAndACompleteEmptyRootIsPublishable() = runBlocking {
        val root = LocalFolderEntry("content://test.documents/tree/root", "Music")
        var mode = "complete"
        val discovery = LocalFolderDiscovery { uri, projection ->
            val cursor = MatrixCursor(projection)
            when (uri.pathSegments.takeLast(2)) {
                listOf("document", "root") -> cursor.addRow(arrayOf(DocumentsContract.Document.MIME_TYPE_DIR))
                listOf("root", "children") -> if (mode != "empty") {
                    cursor.addRow(arrayOf<Any>("song", "first.flac", "audio/flac", 100, 1))
                    cursor.addRow(arrayOf<Any>("nested", "Nested", DocumentsContract.Document.MIME_TYPE_DIR, 0, 1))
                }
                listOf("nested", "children") -> when (mode) {
                    "null" -> return@LocalFolderDiscovery null
                    "denied" -> throw SecurityException("revoked")
                    "loading", "error" -> cursor.extras = Bundle().apply {
                        if (mode == "loading") putBoolean(DocumentsContract.EXTRA_LOADING, true)
                        else putString(DocumentsContract.EXTRA_ERROR, "volume disconnected")
                    }
                    else -> cursor.addRow(arrayOf<Any>("second", "second.flac", "audio/flac", 100, 1))
                }
            }
            cursor
        }
        assertEquals(2, discovery.enumerate(root, true)?.audioFiles?.size)
        for (failure in listOf("null", "denied", "loading", "error")) {
            mode = failure
            assertNull(failure, discovery.enumerate(root, true))
        }
        mode = "empty"
        assertEquals(emptyList<DiscoveredAudioFile>(), discovery.enumerate(root, true)?.audioFiles)
    }

    @Test
    fun aDisappearedChildCannotPublishAFileRootPartially() = runBlocking {
        val cacheDir = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val dir = Files.createTempDirectory(cacheDir.toPath(), "local-root").toFile()
        try {
            File(dir, "one.flac").writeText("fixture")
            val folder = LocalFolderEntry(Uri.fromFile(dir).toString(), "Music")
            val discovery = LocalFolderDiscovery { _, _ -> error("Unexpected SAF call") }
            assertEquals(1, discovery.enumerate(folder, true)?.audioFiles?.size)
            val link = File(dir, "missing-child")
            Files.createSymbolicLink(link.toPath(), File(dir, "disconnected").toPath())
            assertNull(discovery.enumerate(folder, true))
            link.delete()
            assertEquals(1, discovery.enumerate(folder, true)?.audioFiles?.size)
        } finally {
            dir.deleteRecursively()
        }
        Unit
    }
}
