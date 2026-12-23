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
class WeiloDebugContentProviderSecurityTest {

    private val capabilitiesUri: Uri = Uri.parse("content://com.amplayer.navidrome.debug/v1/capabilities")

    @Test
    fun openFileFromAppUidThrowsSecurityException() {
        val resolver = ApplicationProvider.getApplicationContext<Context>().contentResolver
        assertThrows(SecurityException::class.java) {
            resolver.openFileDescriptor(capabilitiesUri, "r")?.close()
        }
    }

    @Test
    fun callFromAppUidThrowsSecurityException() {
        val resolver = ApplicationProvider.getApplicationContext<Context>().contentResolver
        assertThrows(SecurityException::class.java) {
            resolver.call(capabilitiesUri, "act", "settings.adb_test_session", Bundle())
        }
    }

    @Test
    fun queryInsertUpdateDeleteFromAppUidAreRejected() {
        val resolver = ApplicationProvider.getApplicationContext<Context>().contentResolver
        assertThrows(SecurityException::class.java) {
            resolver.query(capabilitiesUri, null, null, null, null)?.close()
        }
        assertThrows(SecurityException::class.java) {
            resolver.insert(capabilitiesUri, ContentValues())
        }
        assertThrows(SecurityException::class.java) {
            resolver.update(capabilitiesUri, ContentValues(), null, null)
        }
        assertThrows(SecurityException::class.java) {
            resolver.delete(capabilitiesUri, null, null)
        }
    }
}
