package com.amplayer.navidrome.automation

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Bundle
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WeiloPluginDevContentProviderSecurityTest {

    private val installResultUri: Uri =
        Uri.parse("content://com.amplayer.navidrome.plugins/v1/install/sec-1/result")
    private val installUploadUri: Uri =
        Uri.parse("content://com.amplayer.navidrome.plugins/v1/install/sec-1")
    private val previewResultUri: Uri =
        Uri.parse("content://com.amplayer.navidrome.plugins/v1/preview/sec-1/result")

    @Test
    fun openFileResultFromAppUidThrowsSecurityException() {
        val resolver = ApplicationProvider.getApplicationContext<Context>().contentResolver
        assertThrows(SecurityException::class.java) {
            resolver.openFileDescriptor(installResultUri, "r")?.close()
        }
        assertThrows(SecurityException::class.java) {
            resolver.openFileDescriptor(previewResultUri, "r")?.close()
        }
    }

    @Test
    fun openFileUploadFromAppUidThrowsSecurityException() {
        val resolver = ApplicationProvider.getApplicationContext<Context>().contentResolver
        assertThrows(SecurityException::class.java) {
            resolver.openFileDescriptor(installUploadUri, "w")?.close()
        }
    }

    @Test
    fun queryInsertUpdateDeleteAndCallFromAppUidAreRejected() {
        val resolver = ApplicationProvider.getApplicationContext<Context>().contentResolver
        assertThrows(SecurityException::class.java) {
            resolver.query(installResultUri, null, null, null, null)?.close()
        }
        assertThrows(SecurityException::class.java) {
            resolver.insert(installResultUri, ContentValues())
        }
        assertThrows(SecurityException::class.java) {
            resolver.update(installResultUri, ContentValues(), null, null)
        }
        assertThrows(SecurityException::class.java) {
            resolver.delete(installResultUri, null, null)
        }
        assertThrows(SecurityException::class.java) {
            resolver.call(installResultUri, "install", "sec-1", Bundle())
        }
    }
}
