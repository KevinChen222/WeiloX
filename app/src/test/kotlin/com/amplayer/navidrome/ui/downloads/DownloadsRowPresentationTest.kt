package com.amplayer.navidrome.ui.downloads

import com.amplayer.navidrome.core.database.DownloadStatus
import com.amplayer.navidrome.core.database.OfflineDownloadRecord
import com.amplayer.navidrome.core.model.ServerId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadsRowPresentationTest {

    private fun record(
        status: DownloadStatus,
        bytesDownloaded: Long = 1024L,
        totalBytes: Long = 2048L,
        errorMessage: String? = null,
    ) = OfflineDownloadRecord(
        serverId = ServerId("srv-1"),
        songId = "song-1",
        status = status,
        bytesDownloaded = bytesDownloaded,
        totalBytes = totalBytes,
        localFilePath = "/tmp/song-1.flac",
        format = "flac",
        maxBitRateKbps = 0,
        errorMessage = errorMessage,
    )

    @Test
    fun `resolves every DownloadStatus including PUBLISHING and DELETING failure retry`() {
        val publishing = resolveDownloadRowPresentation(record(DownloadStatus.PUBLISHING))
        assertEquals("Saving", publishing.statusText)
        assertEquals(DownloadStatusTone.NEUTRAL, publishing.statusTone)
        assertEquals(DownloadPrimaryAction.NONE, publishing.primaryAction)
        assertEquals("Delete", publishing.deleteLabel)
        assertFalse(publishing.showProgressBar)

        val deletingInFlight = resolveDownloadRowPresentation(record(DownloadStatus.DELETING))
        assertEquals("Deleting", deletingInFlight.statusText)
        assertEquals(DownloadStatusTone.NEUTRAL, deletingInFlight.statusTone)
        assertEquals(DownloadPrimaryAction.NONE, deletingInFlight.primaryAction)
        assertEquals("Delete", deletingInFlight.deleteLabel)

        val deletingFailed = resolveDownloadRowPresentation(
            record(DownloadStatus.DELETING, errorMessage = "Unable to delete offline file"),
        )
        assertEquals("Unable to delete offline file", deletingFailed.statusText)
        assertEquals(DownloadStatusTone.DESTRUCTIVE, deletingFailed.statusTone)
        assertEquals(DownloadPrimaryAction.NONE, deletingFailed.primaryAction)
        assertEquals("Retry Delete", deletingFailed.deleteLabel)

        val downloading = resolveDownloadRowPresentation(record(DownloadStatus.DOWNLOADING, totalBytes = 4096L))
        assertEquals("Downloading", downloading.statusText)
        assertEquals(DownloadPrimaryAction.PAUSE, downloading.primaryAction)
        assertTrue(downloading.showProgressBar)

        val completed = resolveDownloadRowPresentation(record(DownloadStatus.COMPLETED))
        assertEquals("Offline", completed.statusText)
        assertEquals(DownloadStatusTone.COMPLETED, completed.statusTone)
        assertEquals(DownloadPrimaryAction.NONE, completed.primaryAction)

        val failedDefault = resolveDownloadRowPresentation(record(DownloadStatus.FAILED, errorMessage = "   "))
        assertEquals("Download failed", failedDefault.statusText)
        assertEquals(DownloadPrimaryAction.RETRY_DOWNLOAD, failedDefault.primaryAction)
    }
}
