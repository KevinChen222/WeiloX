package com.amplayer.navidrome.update

import java.io.ByteArrayInputStream
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GitHubUpdateRepositoryTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var server: MockWebServer
    private lateinit var client: OkHttpClient

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        client = OkHttpClient.Builder().build()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `checkForUpdate sends required GitHub headers and selects matching release`() = runBlocking {
        val apkUrl = server.url("/downloads/WeiloX-v2.0.64-arm64-v8a-release.apk").toString()
        val sumsUrl = server.url("/downloads/SHA256SUMS.txt").toString()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    [
                      {
                        "tag_name": "v2.0.64",
                        "name": "WeiloX v2.0.64",
                        "body": "## Changes\n- Better updates",
                        "draft": false,
                        "prerelease": false,
                        "html_url": "https://github.com/KevinChen222/WeiloX/releases/tag/v2.0.64",
                        "assets": [
                          {
                            "name": "WeiloX-v2.0.64-arm64-v8a-release.apk",
                            "browser_download_url": "$apkUrl",
                            "size": 1024,
                            "state": "uploaded"
                          },
                          {
                            "name": "SHA256SUMS.txt",
                            "browser_download_url": "$sumsUrl",
                            "size": 128,
                            "state": "uploaded"
                          }
                        ]
                      }
                    ]
                    """.trimIndent(),
                ),
        )

        val repo = GitHubUpdateRepository(
            okHttpClient = client,
            cacheRootDir = tempFolder.root,
            currentVersionName = "2.0.63",
            supportedAbisProvider = { listOf("arm64-v8a") },
            releasesApiUrl = server.url("/repos/KevinChen222/WeiloX/releases?per_page=20").toString(),
            ioDispatcher = Dispatchers.IO,
        )

        val result = repo.checkForUpdate(includePrereleases = false)
        assertTrue(result is UpdateCheckResult.UpdateAvailable)
        val release = (result as UpdateCheckResult.UpdateAvailable).release
        assertEquals("v2.0.64", release.tagName)
        assertEquals(sumsUrl, release.checksumAssetUrl)

        val recorded = server.takeRequest()
        assertEquals(GitHubUpdateRepository.GITHUB_ACCEPT_HEADER, recorded.getHeader("Accept"))
        assertEquals("WeiloX/2.0.63 (Android)", recorded.getHeader("User-Agent"))
    }

    @Test
    fun `maps HTTP 403 rate limit and 429 to RATE_LIMITED error`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(403)
                .addHeader("X-RateLimit-Remaining", "0")
                .setBody("""{"message":"API rate limit exceeded"}"""),
        )
        server.enqueue(MockResponse().setResponseCode(429))

        val repo = GitHubUpdateRepository(
            okHttpClient = client,
            cacheRootDir = tempFolder.root,
            currentVersionName = "2.0.63",
            supportedAbisProvider = { listOf("arm64-v8a") },
            releasesApiUrl = server.url("/releases").toString(),
        )

        val r403 = repo.checkForUpdate(false) as UpdateCheckResult.Failed
        assertEquals(UpdateErrorKind.RATE_LIMITED, r403.error.kind)
        assertEquals(403, r403.error.httpCode)

        val r429 = repo.checkForUpdate(false) as UpdateCheckResult.Failed
        assertEquals(UpdateErrorKind.RATE_LIMITED, r429.error.kind)
        assertEquals(429, r429.error.httpCode)
    }

    @Test
    fun `downloadApk verifies SHA256SUMS, cleans stale files, and emits progress`() = runBlocking {
        val apkBytes = ByteArray(256 * 1024) { (it % 251).toByte() }
        val expectedSha = Sha256SumsParser.computeSha256Hex(ByteArrayInputStream(apkBytes))

        val updatesDir = File(tempFolder.root, GitHubUpdateRepository.UPDATES_CACHE_DIR_NAME).apply { mkdirs() }
        val staleFile = File(updatesDir, "WeiloX-v2.0.60-arm64-v8a-release.apk").apply { writeText("old") }
        assertTrue(staleFile.isFile)

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("$expectedSha  WeiloX-v2.0.64-arm64-v8a-release.apk\n"),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(Buffer().write(apkBytes)),
        )

        val repo = GitHubUpdateRepository(
            okHttpClient = client,
            cacheRootDir = tempFolder.root,
            currentVersionName = "2.0.63",
            supportedAbisProvider = { listOf("arm64-v8a") },
            releasesApiUrl = server.url("/releases").toString(),
        )

        val release = AppUpdateRelease(
            tagName = "v2.0.64",
            version = SemanticVersion.parse("2.0.64")!!,
            displayName = "WeiloX v2.0.64",
            releaseNotes = "",
            htmlUrl = "",
            publishedAt = null,
            isPrerelease = false,
            apkAsset = AppUpdateAsset(
                name = "WeiloX-v2.0.64-arm64-v8a-release.apk",
                downloadUrl = server.url("/apk").toString(),
                sizeBytes = apkBytes.size.toLong(),
                matchedAbi = "arm64-v8a",
                isUniversalFallback = false,
            ),
            checksumAssetUrl = server.url("/sums").toString(),
        )

        val reported = mutableListOf<ApkDownloadProgress>()
        val result = repo.downloadApk(release) { reported += it }
        assertTrue(result is ApkDownloadResult.Success)
        val success = result as ApkDownloadResult.Success
        assertTrue(success.checksumVerified)
        assertEquals(expectedSha, success.sha256Hex)
        assertTrue(success.apkFile.isFile)
        assertEquals(apkBytes.size.toLong(), success.apkFile.length())
        assertFalse("Stale APK should be removed", staleFile.exists())
        assertTrue(reported.isNotEmpty())
        assertEquals(apkBytes.size.toLong(), reported.last().downloadedBytes)
        assertEquals(100, reported.last().percent)
    }

    @Test
    fun `downloadApk discards file and returns CHECKSUM_MISMATCH when SHA256 does not match`() = runBlocking {
        val apkBytes = "corrupted-apk-bytes".toByteArray()
        val wrongHash = "f".repeat(64)

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("$wrongHash  WeiloX-v2.0.64-arm64-v8a-release.apk\n"),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(Buffer().write(apkBytes)),
        )

        val repo = GitHubUpdateRepository(
            okHttpClient = client,
            cacheRootDir = tempFolder.root,
            currentVersionName = "2.0.63",
            supportedAbisProvider = { listOf("arm64-v8a") },
            releasesApiUrl = server.url("/releases").toString(),
        )

        val release = AppUpdateRelease(
            tagName = "v2.0.64",
            version = SemanticVersion.parse("2.0.64")!!,
            displayName = "WeiloX v2.0.64",
            releaseNotes = "",
            htmlUrl = "",
            publishedAt = null,
            isPrerelease = false,
            apkAsset = AppUpdateAsset(
                name = "WeiloX-v2.0.64-arm64-v8a-release.apk",
                downloadUrl = server.url("/apk").toString(),
                sizeBytes = apkBytes.size.toLong(),
                matchedAbi = "arm64-v8a",
                isUniversalFallback = false,
            ),
            checksumAssetUrl = server.url("/sums").toString(),
        )

        val result = repo.downloadApk(release) {}
        assertTrue(result is ApkDownloadResult.Failed)
        assertEquals(UpdateErrorKind.CHECKSUM_MISMATCH, (result as ApkDownloadResult.Failed).error.kind)

        val updatesDir = File(tempFolder.root, GitHubUpdateRepository.UPDATES_CACHE_DIR_NAME)
        assertTrue(updatesDir.listFiles().orEmpty().isEmpty())
    }
}
