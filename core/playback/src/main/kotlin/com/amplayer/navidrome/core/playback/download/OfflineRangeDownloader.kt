package com.amplayer.navidrome.core.playback.download

import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * Performs HTTP `Range`-resumable downloads to `.part` temporary files with atomic rename
 * on completion (M6.1).
 */
internal class OfflineRangeDownloader(
    private val streamingOkHttpClient: OkHttpClient,
    private val storageDirs: OfflineStorageDirs,
) {
    /**
     * Downloads [url] into [targetFile] using `.part` staging + `Range` resume when partial bytes
     * already exist.
     *
     * @return final downloaded byte size.
     */
    fun downloadResumable(
        url: String,
        targetFile: File,
        expectedTotalBytes: Long,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit,
    ): Long {
        targetFile.parentFile?.mkdirs()
        val partFile = storageDirs.tempPartFileFor(targetFile)
        val existingBytes = if (partFile.exists()) partFile.length() else 0L

        onProgress(existingBytes, expectedTotalBytes)

        val requestBuilder = Request.Builder().url(url).get()
        if (existingBytes > 0L) {
            requestBuilder.header("Range", "bytes=$existingBytes-")
        }

        streamingOkHttpClient.newCall(requestBuilder.build()).execute().use { response ->
            if (!response.isSuccessful && response.code != HTTP_PARTIAL_CONTENT) {
                throw IOException("HTTP ${response.code}: ${response.message}")
            }
            val body = response.body
            val isResumed = response.code == HTTP_PARTIAL_CONTENT && existingBytes > 0L
            val startOffset = if (isResumed) existingBytes else 0L
            val contentLength = body.contentLength()
            val totalBytes = if (contentLength > 0L) startOffset + contentLength else expectedTotalBytes

            var downloaded = startOffset
            var lastReported = startOffset
            FileOutputStream(partFile, isResumed).use { out ->
                body.byteStream().use { input ->
                    val buffer = ByteArray(IO_BUFFER_BYTES)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        out.write(buffer, 0, read)
                        downloaded += read
                        if (downloaded - lastReported >= PROGRESS_NOTIFY_STEP_BYTES) {
                            lastReported = downloaded
                            onProgress(downloaded, totalBytes.coerceAtLeast(downloaded))
                        }
                    }
                }
                out.fd.sync()
            }

            if (targetFile.exists()) targetFile.delete()
            if (!partFile.renameTo(targetFile)) {
                throw IOException("Failed to rename ${partFile.name} -> ${targetFile.name}")
            }
            return downloaded
        }
    }

    companion object {
        private const val HTTP_PARTIAL_CONTENT: Int = 206
        private const val IO_BUFFER_BYTES: Int = 64 * 1024
        private const val PROGRESS_NOTIFY_STEP_BYTES: Long = 128 * 1024L
    }
}
