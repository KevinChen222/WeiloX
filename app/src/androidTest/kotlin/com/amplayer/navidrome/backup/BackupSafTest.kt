package com.amplayer.navidrome.backup

import android.content.Context
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BackupSafTest {
    @Test
    fun writingAShorterBackupTruncatesTheExistingDocument() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val document = File.createTempFile("backup-truncate-", ".json", context.cacheDir)
        try {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", document)
            val payload = AmPlayerBackupPayload(exportedAtEpochMs = 123L)
            val encoded = BackupManager.encode(payload)
            document.writeText(encoded + "stale trailing data".repeat(100))

            BackupManager.writeToUri(context, uri, payload).getOrThrow()

            assertEquals(encoded, document.readText())
            assertEquals(payload, BackupManager.readFromUri(context, uri).getOrThrow())
        } finally {
            document.delete()
        }
    }
}
