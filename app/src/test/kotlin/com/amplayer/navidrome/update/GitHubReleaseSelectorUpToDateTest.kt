package com.amplayer.navidrome.update

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GitHubReleaseSelectorUpToDateTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `stable user with beta OFF gets stable CurrentReleaseSummary and matching release notes`() {
        val releases = listOf(
            releaseDto(
                tag = "v2.0.81",
                prerelease = true,
                body = "- 测试版改动",
            ),
            releaseDto(
                tag = "v2.0.80",
                prerelease = false,
                body = "## WeiloX v2.0.80\n\n### 更新内容\n\n- 正式版修复播放问题",
            ),
        )

        val result = GitHubReleaseSelector.selectBestUpdate(
            releases = releases,
            currentVersionName = "2.0.80",
            includePrereleases = false,
            supportedAbis = listOf("arm64-v8a"),
        ) as ReleaseSelectionResult.UpToDate

        val summary = requireNotNull(result.currentRelease)
        assertEquals("v2.0.80", summary.tagName)
        assertEquals("2.0.80", summary.versionName)
        assertFalse(summary.isPrerelease)
        assertFalse(summary.channelIsPrerelease)
        assertTrue(summary.releaseNotes.contains("正式版修复播放问题"))
    }

    @Test
    fun `prerelease user with beta ON gets prerelease CurrentReleaseSummary and beta notes`() {
        val releases = listOf(
            releaseDto(
                tag = "v2.0.81",
                prerelease = true,
                body = "## WeiloX v2.0.81 (Test)\n\n### 更新内容\n\n- 测试版新增功能",
            ),
            releaseDto(
                tag = "v2.0.80",
                prerelease = false,
                body = "- 正式版说明",
            ),
        )

        val result = GitHubReleaseSelector.selectBestUpdate(
            releases = releases,
            currentVersionName = "2.0.81",
            includePrereleases = true,
            supportedAbis = listOf("arm64-v8a"),
        ) as ReleaseSelectionResult.UpToDate

        val summary = requireNotNull(result.currentRelease)
        assertEquals("v2.0.81", summary.tagName)
        assertEquals("2.0.81", summary.versionName)
        assertTrue(summary.isPrerelease)
        assertTrue(summary.channelIsPrerelease)
        assertTrue(summary.releaseNotes.contains("测试版新增功能"))
    }

    @Test
    fun `stable user with beta ON when latest release is stable resolves as stable`() {
        val releases = listOf(
            releaseDto(
                tag = "v2.0.80",
                prerelease = false,
                body = "- 正式版发布说明",
            ),
        )

        val result = GitHubReleaseSelector.selectBestUpdate(
            releases = releases,
            currentVersionName = "2.0.80",
            includePrereleases = true,
            supportedAbis = listOf("arm64-v8a"),
        ) as ReleaseSelectionResult.UpToDate

        val summary = requireNotNull(result.currentRelease)
        assertFalse(summary.isPrerelease)
        assertFalse(summary.channelIsPrerelease)
        assertEquals("- 正式版发布说明", summary.releaseNotes)
    }

    @Test
    fun `prerelease build with beta OFF never downgrades and preserves installed prerelease notes`() {
        val releases = listOf(
            releaseDto(
                tag = "v2.0.81",
                prerelease = true,
                body = "- 测试版专有更新",
            ),
            releaseDto(
                tag = "v2.0.80",
                prerelease = false,
                body = "- 旧正式版说明",
            ),
        )

        val result = GitHubReleaseSelector.selectBestUpdate(
            releases = releases,
            currentVersionName = "2.0.81",
            includePrereleases = false,
            supportedAbis = listOf("arm64-v8a"),
        ) as ReleaseSelectionResult.UpToDate

        val summary = requireNotNull(result.currentRelease)
        assertEquals("v2.0.81", summary.tagName)
        assertTrue(summary.isPrerelease)
        assertFalse(summary.channelIsPrerelease)
        assertEquals("- 测试版专有更新", summary.releaseNotes)
    }

    @Test
    fun `pruned or unreleased current build leaves remote notes empty for bundled fallback`() {
        val releases = listOf(
            releaseDto(
                tag = "v2.0.79",
                prerelease = true,
                body = "- 较旧测试版说明",
            ),
            releaseDto(
                tag = "v2.0.78",
                prerelease = false,
                body = "- 较旧正式版说明",
            ),
        )

        val stableCheck = GitHubReleaseSelector.selectBestUpdate(
            releases = releases,
            currentVersionName = "2.0.80",
            includePrereleases = false,
            supportedAbis = listOf("arm64-v8a"),
        ) as ReleaseSelectionResult.UpToDate
        val stableSummary = requireNotNull(stableCheck.currentRelease)
        assertEquals("v2.0.80", stableSummary.tagName)
        assertFalse(stableSummary.isPrerelease)
        assertEquals("", stableSummary.releaseNotes)

        val betaCheck = GitHubReleaseSelector.selectBestUpdate(
            releases = releases,
            currentVersionName = "2.0.80",
            includePrereleases = true,
            supportedAbis = listOf("arm64-v8a"),
        ) as ReleaseSelectionResult.UpToDate
        val betaSummary = requireNotNull(betaCheck.currentRelease)
        assertEquals("v2.0.80", betaSummary.tagName)
        assertTrue(betaSummary.isPrerelease)
        assertTrue(betaSummary.channelIsPrerelease)
        assertEquals("", betaSummary.releaseNotes)
    }

    @Test
    fun `unreleased build ahead of stable-only GitHub release reflects stable vs beta channel toggle`() {
        val stableOnlyReleases = listOf(
            releaseDto(
                tag = "v2.0.79",
                prerelease = false,
                body = "- 2.0.79 正式版说明",
            ),
        )

        val stableChannel = GitHubReleaseSelector.selectBestUpdate(
            releases = stableOnlyReleases,
            currentVersionName = "2.0.80",
            includePrereleases = false,
            supportedAbis = listOf("arm64-v8a"),
        ) as ReleaseSelectionResult.UpToDate
        val stableSummary = requireNotNull(stableChannel.currentRelease)
        assertFalse(stableSummary.isPrerelease)
        assertFalse(stableSummary.channelIsPrerelease)
        assertEquals("", stableSummary.releaseNotes)

        val betaChannel = GitHubReleaseSelector.selectBestUpdate(
            releases = stableOnlyReleases,
            currentVersionName = "2.0.80",
            includePrereleases = true,
            supportedAbis = listOf("arm64-v8a"),
        ) as ReleaseSelectionResult.UpToDate
        val betaSummary = requireNotNull(betaChannel.currentRelease)
        assertTrue(betaSummary.isPrerelease)
        assertTrue(betaSummary.channelIsPrerelease)
        assertEquals("", betaSummary.releaseNotes)
    }

    @Test
    fun `stable graduation above same-core semver prerelease stays stable even with beta ON`() {
        val releases = listOf(
            releaseDto(
                tag = "v2.0.65-rc.1",
                prerelease = true,
                body = "- RC 说明",
            ),
        )

        val result = GitHubReleaseSelector.selectBestUpdate(
            releases = releases,
            currentVersionName = "2.0.65",
            includePrereleases = true,
            supportedAbis = listOf("arm64-v8a"),
        ) as ReleaseSelectionResult.UpToDate
        val summary = requireNotNull(result.currentRelease)
        assertFalse(summary.isPrerelease)
        assertFalse(summary.channelIsPrerelease)
    }

    @Test
    fun `unparseable current version returns UpToDate with null summary`() {
        val result = GitHubReleaseSelector.selectBestUpdate(
            releases = emptyList(),
            currentVersionName = "dev-local",
            includePrereleases = false,
            supportedAbis = listOf("arm64-v8a"),
        ) as ReleaseSelectionResult.UpToDate
        assertNull(result.currentRelease)
    }

    @Test
    fun `GitHubUpdateRepository propagates CurrentReleaseSummary on UpToDate response`() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody(
                        """
                        [
                          {
                            "tag_name": "v2.0.80",
                            "name": "WeiloX v2.0.80 (Test)",
                            "body": "## WeiloX v2.0.80 (Test)\n\n### 更新内容\n\n- 中文日志测试",
                            "draft": false,
                            "prerelease": true,
                            "html_url": "https://github.com/KevinChen222/WeiloX/releases/tag/v2.0.80",
                            "assets": []
                          }
                        ]
                        """.trimIndent(),
                    ),
            )
            val repo = GitHubUpdateRepository(
                okHttpClient = OkHttpClient.Builder().build(),
                cacheRootDir = tempFolder.root,
                currentVersionName = "2.0.80",
                supportedAbisProvider = { listOf("arm64-v8a") },
                releasesApiUrl = server.url("/releases").toString(),
                ioDispatcher = Dispatchers.IO,
            )

            val result = repo.checkForUpdate(includePrereleases = true) as UpdateCheckResult.UpToDate
            assertEquals("2.0.80", result.currentVersion)
            val summary = requireNotNull(result.currentRelease)
            assertTrue(summary.isPrerelease)
            assertTrue(summary.releaseNotes.contains("中文日志测试"))
        } finally {
            server.shutdown()
        }
    }

    private fun releaseDto(
        tag: String,
        prerelease: Boolean,
        body: String,
    ) = GitHubReleaseDto(
        tagName = tag,
        name = "WeiloX $tag",
        body = body,
        draft = false,
        prerelease = prerelease,
        htmlUrl = "https://github.com/KevinChen222/WeiloX/releases/tag/$tag",
        assets = emptyList(),
    )
}
