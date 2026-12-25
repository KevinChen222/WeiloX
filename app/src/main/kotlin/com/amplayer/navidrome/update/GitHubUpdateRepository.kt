package com.amplayer.navidrome.update

import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.network.SharedOkHttpClient
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import com.amplayer.navidrome.update.Sha256SumsParser.toHexLower

interface AppUpdateRepository {
    val currentVersionName: String
    suspend fun checkForUpdate(includePrereleases: Boolean): UpdateCheckResult
    suspend fun downloadApk(
        release: AppUpdateRelease,
        onProgress: (ApkDownloadProgress) -> Unit,
    ): ApkDownloadResult
}

/**
 * GitHub Releases update checker and streaming APK downloader backed by the app's
 * `@SharedOkHttpClient` connection pool.
 */
class GitHubUpdateRepository(
    @param:SharedOkHttpClient private val okHttpClient: OkHttpClient,
    private val cacheRootDir: File,
    override val currentVersionName: String,
    private val supportedAbisProvider: () -> List<String>,
    private val releasesApiUrl: String = DEFAULT_RELEASES_API_URL,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val nowElapsedMs: () -> Long = System::currentTimeMillis,
) : AppUpdateRepository {

    private val downloadClient: OkHttpClient by lazy {
        okHttpClient.newBuilder()
            .connectTimeout(DOWNLOAD_CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(DOWNLOAD_READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .callTimeout(0L, TimeUnit.MILLISECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    override suspend fun checkForUpdate(includePrereleases: Boolean): UpdateCheckResult =
        withContext(ioDispatcher) {
            val request = Request.Builder()
                .url(releasesApiUrl)
                .header("Accept", GITHUB_ACCEPT_HEADER)
                .header("X-GitHub-Api-Version", GITHUB_API_VERSION)
                .header("User-Agent", buildUserAgent(currentVersionName))
                .get()
                .build()

            try {
                val response = okHttpClient.newCall(request).awaitCancellable()
                response.use { res ->
                    if (!res.isSuccessful) {
                        val errorBody = runSuspendCatching { res.body.string() }.getOrNull().orEmpty()
                        return@withContext UpdateCheckResult.Failed(
                            mapHttpError(
                                code = res.code,
                                rateLimitRemaining = res.header("X-RateLimit-Remaining"),
                                errorBody = errorBody,
                            ),
                        )
                    }
                    val rawBody = res.body.string()
                    val dtos = GitHubReleaseSelector.parseReleasesJson(rawBody)
                    when (
                        val selection = GitHubReleaseSelector.selectBestUpdate(
                            releases = dtos,
                            currentVersionName = currentVersionName,
                            includePrereleases = includePrereleases,
                            supportedAbis = supportedAbisProvider(),
                        )
                    ) {
                        is ReleaseSelectionResult.UpdateAvailable ->
                            UpdateCheckResult.UpdateAvailable(selection.release)
                        is ReleaseSelectionResult.UpToDate ->
                            UpdateCheckResult.UpToDate(
                                currentVersion = currentVersionName,
                                currentRelease = selection.currentRelease,
                            )
                        is ReleaseSelectionResult.NoCompatibleApk ->
                            UpdateCheckResult.Failed(
                                UpdateError(
                                    kind = UpdateErrorKind.NO_COMPATIBLE_APK,
                                    detail = selection.latestTagName,
                                ),
                            )
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: SocketTimeoutException) {
                UpdateCheckResult.Failed(UpdateError(UpdateErrorKind.TIMEOUT, detail = e.message))
            } catch (e: SerializationException) {
                UpdateCheckResult.Failed(UpdateError(UpdateErrorKind.PARSE_ERROR, detail = e.message))
            } catch (e: IllegalArgumentException) {
                UpdateCheckResult.Failed(UpdateError(UpdateErrorKind.PARSE_ERROR, detail = e.message))
            } catch (e: IOException) {
                UpdateCheckResult.Failed(UpdateError(UpdateErrorKind.NETWORK, detail = e.message))
            } catch (e: Exception) {
                UpdateCheckResult.Failed(UpdateError(UpdateErrorKind.UNKNOWN, detail = e.message))
            }
        }

    override suspend fun downloadApk(
        release: AppUpdateRelease,
        onProgress: (ApkDownloadProgress) -> Unit,
    ): ApkDownloadResult = withContext(ioDispatcher) {
        val updatesDir = File(cacheRootDir, UPDATES_CACHE_DIR_NAME)
        if (!updatesDir.exists() && !updatesDir.mkdirs()) {
            return@withContext ApkDownloadResult.Failed(
                UpdateError(UpdateErrorKind.STORAGE_ERROR, detail = "Failed to create updates cache directory"),
            )
        }

        val sanitizedFileName = sanitizeApkFileName(release.apkAsset.name, release.tagName)
        val targetFile = File(updatesDir, sanitizedFileName)
        val partFile = File(updatesDir, "$sanitizedFileName.part")

        cleanStaleFiles(updatesDir, keepFileName = sanitizedFileName)

        // Fetch optional SHA256SUMS.txt if present in the release assets.
        val expectedSha256 = if (!release.checksumAssetUrl.isNullOrBlank()) {
            when (val checksumResult = fetchExpectedSha256(release.checksumAssetUrl, release.apkAsset.name)) {
                is ChecksumFetchResult.Resolved -> checksumResult.expectedHex
                is ChecksumFetchResult.Failed -> return@withContext ApkDownloadResult.Failed(checksumResult.error)
            }
        } else {
            null
        }

        // Reuse an already-downloaded file in cache ONLY when its SHA-256 matches the published checksum.
        if (expectedSha256 != null && targetFile.isFile && Sha256SumsParser.verifyFile(targetFile, expectedSha256)) {
            val size = targetFile.length()
            onProgress(ApkDownloadProgress(downloadedBytes = size, totalBytes = size))
            return@withContext ApkDownloadResult.Success(
                apkFile = targetFile,
                sha256Hex = expectedSha256,
                checksumVerified = true,
            )
        }

        val request = Request.Builder()
            .url(release.apkAsset.downloadUrl)
            .header("User-Agent", buildUserAgent(currentVersionName))
            .get()
            .build()

        var call: Call? = null
        try {
            if (partFile.exists()) {
                partFile.delete()
            }
            call = downloadClient.newCall(request)
            val response = call.awaitCancellable()
            response.use { res ->
                if (!res.isSuccessful) {
                    return@withContext ApkDownloadResult.Failed(
                        mapHttpError(
                            code = res.code,
                            rateLimitRemaining = res.header("X-RateLimit-Remaining"),
                            errorBody = null,
                        ),
                    )
                }
                val body = res.body
                val headerLength = body.contentLength()
                val totalBytes = when {
                    headerLength > 0L -> headerLength
                    release.apkAsset.sizeBytes > 0L -> release.apkAsset.sizeBytes
                    else -> -1L
                }
                val digest = MessageDigest.getInstance("SHA-256")
                val buffer = ByteArray(DOWNLOAD_BUFFER_BYTES)
                var downloaded = 0L
                var lastReportMs = 0L
                var lastReportedBytes = -1L

                onProgress(ApkDownloadProgress(downloadedBytes = 0L, totalBytes = totalBytes))

                body.byteStream().use { input ->
                    FileOutputStream(partFile).use { output ->
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val read = input.read(buffer)
                            if (read == -1) break
                            if (read == 0) continue
                            output.write(buffer, 0, read)
                            digest.update(buffer, 0, read)
                            downloaded += read

                            val now = nowElapsedMs()
                            val bytesDelta = downloaded - lastReportedBytes
                            if (now - lastReportMs >= PROGRESS_EMIT_INTERVAL_MS || bytesDelta >= PROGRESS_EMIT_MIN_BYTES) {
                                lastReportMs = now
                                lastReportedBytes = downloaded
                                onProgress(
                                    ApkDownloadProgress(
                                        downloadedBytes = downloaded,
                                        totalBytes = totalBytes,
                                    ),
                                )
                            }
                        }
                        output.fd.sync()
                    }
                }

                val actualSha256 = digest.digest().toHexLower()
                if (expectedSha256 != null && actualSha256 != expectedSha256) {
                    partFile.delete()
                    return@withContext ApkDownloadResult.Failed(
                        UpdateError(
                            kind = UpdateErrorKind.CHECKSUM_MISMATCH,
                            detail = "Expected $expectedSha256 but got $actualSha256",
                        ),
                    )
                }

                if (targetFile.exists() && !targetFile.delete()) {
                    partFile.delete()
                    return@withContext ApkDownloadResult.Failed(
                        UpdateError(UpdateErrorKind.STORAGE_ERROR, detail = "Unable to replace cached APK"),
                    )
                }
                if (!partFile.renameTo(targetFile)) {
                    // Fallback copy if rename across mount points ever fails.
                    partFile.copyTo(targetFile, overwrite = true)
                    partFile.delete()
                }

                val finalTotal = if (totalBytes > 0L) maxOf(totalBytes, downloaded) else downloaded
                onProgress(ApkDownloadProgress(downloadedBytes = downloaded, totalBytes = finalTotal))

                ApkDownloadResult.Success(
                    apkFile = targetFile,
                    sha256Hex = actualSha256,
                    checksumVerified = expectedSha256 != null,
                )
            }
        } catch (ce: CancellationException) {
            call?.cancel()
            partFile.delete()
            throw ce
        } catch (e: SocketTimeoutException) {
            partFile.delete()
            ApkDownloadResult.Failed(UpdateError(UpdateErrorKind.TIMEOUT, detail = e.message))
        } catch (e: IOException) {
            partFile.delete()
            val kind = if (isStorageIoError(e)) UpdateErrorKind.STORAGE_ERROR else UpdateErrorKind.NETWORK
            ApkDownloadResult.Failed(UpdateError(kind, detail = e.message))
        } catch (e: Exception) {
            partFile.delete()
            ApkDownloadResult.Failed(UpdateError(UpdateErrorKind.UNKNOWN, detail = e.message))
        }
    }

    private sealed interface ChecksumFetchResult {
        data class Resolved(val expectedHex: String?) : ChecksumFetchResult
        data class Failed(val error: UpdateError) : ChecksumFetchResult
    }

    private suspend fun fetchExpectedSha256(
        checksumUrl: String,
        apkFileName: String,
    ): ChecksumFetchResult {
        val request = Request.Builder()
            .url(checksumUrl)
            .header("User-Agent", buildUserAgent(currentVersionName))
            .get()
            .build()
        return try {
            val response = okHttpClient.newCall(request).awaitCancellable()
            response.use { res ->
                if (!res.isSuccessful) {
                    return ChecksumFetchResult.Failed(
                        mapHttpError(
                            code = res.code,
                            rateLimitRemaining = res.header("X-RateLimit-Remaining"),
                            errorBody = null,
                        ),
                    )
                }
                val content = res.body.string()
                ChecksumFetchResult.Resolved(Sha256SumsParser.findExpectedHash(content, apkFileName))
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: SocketTimeoutException) {
            ChecksumFetchResult.Failed(UpdateError(UpdateErrorKind.TIMEOUT, detail = e.message))
        } catch (e: IOException) {
            ChecksumFetchResult.Failed(UpdateError(UpdateErrorKind.NETWORK, detail = e.message))
        } catch (e: Exception) {
            ChecksumFetchResult.Failed(UpdateError(UpdateErrorKind.UNKNOWN, detail = e.message))
        }
    }

    internal fun cleanStaleFiles(updatesDir: File, keepFileName: String?) {
        val children = updatesDir.listFiles() ?: return
        for (child in children) {
            if (!child.isFile) continue
            if (keepFileName != null && child.name == keepFileName) continue
            runCatching { child.delete() }
        }
    }

    private fun isStorageIoError(e: IOException): Boolean {
        val msg = e.message?.lowercase().orEmpty()
        return "enospc" in msg ||
            "no space left" in msg ||
            "disk full" in msg ||
            "read-only file system" in msg ||
            "permission denied" in msg
    }

    private fun mapHttpError(
        code: Int,
        rateLimitRemaining: String?,
        errorBody: String?,
    ): UpdateError {
        val isRateLimit = code == 429 ||
            (code == 403 && (rateLimitRemaining == "0" || errorBody?.contains("rate limit", ignoreCase = true) == true))
        return if (isRateLimit) {
            UpdateError(kind = UpdateErrorKind.RATE_LIMITED, httpCode = code)
        } else {
            UpdateError(kind = UpdateErrorKind.HTTP_ERROR, httpCode = code)
        }
    }

    companion object {
        const val DEFAULT_RELEASES_API_URL: String =
            "https://api.github.com/repos/KevinChen222/WeiloX/releases?per_page=20"
        const val GITHUB_ACCEPT_HEADER: String = "application/vnd.github+json"
        const val GITHUB_API_VERSION: String = "2022-11-28"
        const val UPDATES_CACHE_DIR_NAME: String = "app_updates"
        private const val DOWNLOAD_CONNECT_TIMEOUT_SECONDS: Long = 15L
        private const val DOWNLOAD_READ_TIMEOUT_SECONDS: Long = 60L
        private const val DOWNLOAD_BUFFER_BYTES: Int = 32 * 1024
        private const val PROGRESS_EMIT_INTERVAL_MS: Long = 80L
        private const val PROGRESS_EMIT_MIN_BYTES: Long = 128 * 1024L

        fun buildUserAgent(versionName: String): String =
            "WeiloX/${versionName.trim().ifEmpty { "0.0.0" }} (Android)"

        internal fun sanitizeApkFileName(rawName: String, fallbackTag: String): String {
            val base = rawName.trim()
                .substringAfterLast('/')
                .substringAfterLast('\\')
                .replace(Regex("[^A-Za-z0-9._-]"), "_")
                .trim('.')
            val valid = if (base.endsWith(".apk", ignoreCase = true) && base.length > 4) {
                base
            } else {
                val safeTag = fallbackTag.trim().replace(Regex("[^A-Za-z0-9._-]"), "_").ifEmpty { "update" }
                "WeiloX-$safeTag.apk"
            }
            return valid
        }
    }
}

private suspend fun Call.awaitCancellable(): Response = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation {
        runSuspendCatching { cancel() }
    }
    enqueue(
        object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) {
                    cont.resumeWithException(e)
                }
            }

            override fun onResponse(call: Call, response: Response) {
                if (cont.isActive) {
                    cont.resume(response)
                } else {
                    response.close()
                }
            }
        },
    )
}
