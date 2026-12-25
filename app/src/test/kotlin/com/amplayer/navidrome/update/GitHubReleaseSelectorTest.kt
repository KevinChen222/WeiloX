package com.amplayer.navidrome.update

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GitHubReleaseSelectorTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `pure numeric tags separated only by GitHub prerelease flag behave correctly`() {
        val releases = listOf(
            releaseDto(
                tag = "v2.0.64",
                prerelease = true,
                assets = listOf(apkAsset("WeiloX-v2.0.64-arm64-v8a-release.apk")),
            ),
            releaseDto(
                tag = "v2.0.62",
                prerelease = false,
                assets = listOf(apkAsset("WeiloX-v2.0.62-arm64-v8a-release.apk")),
            ),
        )

        // Installed 2.0.62, beta switch OFF -> prerelease v2.0.64 hidden -> UpToDate
        val offResult = GitHubReleaseSelector.selectBestUpdate(
            releases = releases,
            currentVersionName = "2.0.62",
            includePrereleases = false,
            supportedAbis = listOf("arm64-v8a"),
        )
        assertTrue(offResult is ReleaseSelectionResult.UpToDate)
        val offSummary = (offResult as ReleaseSelectionResult.UpToDate).currentRelease
        assertNotNull(offSummary)
        assertEquals("v2.0.62", offSummary!!.tagName)
        assertFalse(offSummary.isPrerelease)

        // Installed 2.0.62, beta switch ON -> offers v2.0.64 as Pre-release
        val onResult = GitHubReleaseSelector.selectBestUpdate(
            releases = releases,
            currentVersionName = "2.0.62",
            includePrereleases = true,
            supportedAbis = listOf("arm64-v8a"),
        )
        assertTrue(onResult is ReleaseSelectionResult.UpdateAvailable)
        val release = (onResult as ReleaseSelectionResult.UpdateAvailable).release
        assertEquals("v2.0.64", release.tagName)
        assertTrue(release.isPrerelease)

        // Installed 2.0.64 (on test build), beta switch OFF -> sees stable v2.0.62 < 2.0.64 -> NEVER downgrades
        val noDowngrade = GitHubReleaseSelector.selectBestUpdate(
            releases = releases,
            currentVersionName = "2.0.64",
            includePrereleases = false,
            supportedAbis = listOf("arm64-v8a"),
        )
        assertTrue(noDowngrade is ReleaseSelectionResult.UpToDate)
        val noDowngradeSummary = (noDowngrade as ReleaseSelectionResult.UpToDate).currentRelease
        assertNotNull(noDowngradeSummary)
        assertEquals("v2.0.64", noDowngradeSummary!!.tagName)
        assertTrue(noDowngradeSummary.isPrerelease)

        // Installed 2.0.64, v2.0.64 promoted to stable -> equal -> UpToDate
        val promotedReleases = listOf(
            releaseDto(
                tag = "v2.0.64",
                prerelease = false,
                assets = listOf(apkAsset("WeiloX-v2.0.64-arm64-v8a-release.apk")),
            ),
        )
        val promotedResult = GitHubReleaseSelector.selectBestUpdate(
            releases = promotedReleases,
            currentVersionName = "2.0.64",
            includePrereleases = false,
            supportedAbis = listOf("arm64-v8a"),
        )
        assertTrue(promotedResult is ReleaseSelectionResult.UpToDate)
        val promotedSummary = (promotedResult as ReleaseSelectionResult.UpToDate).currentRelease
        assertNotNull(promotedSummary)
        assertEquals("v2.0.64", promotedSummary!!.tagName)
        assertFalse(promotedSummary.isPrerelease)
    }

    @Test
    fun `skips drafts, picks highest version across stable and semver prereleases, never downgrades`() {
        val releases = listOf(
            releaseDto(
                tag = "v2.0.66",
                draft = true,
                assets = listOf(apkAsset("WeiloX-v2.0.66-arm64-v8a-release.apk")),
            ),
            releaseDto(
                tag = "v2.0.65-rc.1",
                prerelease = true,
                assets = listOf(apkAsset("WeiloX-v2.0.65-rc.1-arm64-v8a-release.apk")),
            ),
            releaseDto(
                tag = "v2.0.65-beta.2",
                prerelease = true,
                assets = listOf(apkAsset("WeiloX-v2.0.65-beta.2-arm64-v8a-release.apk")),
            ),
            releaseDto(
                tag = "v2.0.64",
                prerelease = false,
                assets = listOf(apkAsset("WeiloX-v2.0.64-arm64-v8a-release.apk")),
            ),
            releaseDto(
                tag = "v2.0.62",
                prerelease = false,
                assets = listOf(apkAsset("WeiloX-v2.0.62-arm64-v8a-release.apk")),
            ),
        )

        // Beta OFF: skips draft v2.0.66 and prereleases, selects v2.0.64
        val stableOnly = GitHubReleaseSelector.selectBestUpdate(
            releases = releases,
            currentVersionName = "2.0.63",
            includePrereleases = false,
            supportedAbis = listOf("arm64-v8a"),
        ) as ReleaseSelectionResult.UpdateAvailable
        assertEquals("v2.0.64", stableOnly.release.tagName)
        assertFalse(stableOnly.release.isPrerelease)

        // Beta ON: skips draft v2.0.66, picks highest v2.0.65-rc.1 > v2.0.65-beta.2 > v2.0.64
        val withBeta = GitHubReleaseSelector.selectBestUpdate(
            releases = releases,
            currentVersionName = "2.0.63",
            includePrereleases = true,
            supportedAbis = listOf("arm64-v8a"),
        ) as ReleaseSelectionResult.UpdateAvailable
        assertEquals("v2.0.65-rc.1", withBeta.release.tagName)
        assertTrue(withBeta.release.isPrerelease)

        // Already on 2.0.65 stable -> newer than 2.0.65-rc.1 -> UpToDate even with beta ON
        val alreadyOnStable = GitHubReleaseSelector.selectBestUpdate(
            releases = releases,
            currentVersionName = "2.0.65",
            includePrereleases = true,
            supportedAbis = listOf("arm64-v8a"),
        )
        assertTrue(alreadyOnStable is ReleaseSelectionResult.UpToDate)
        val alreadyOnStableSummary = (alreadyOnStable as ReleaseSelectionResult.UpToDate).currentRelease
        assertNotNull(alreadyOnStableSummary)
        assertEquals("2.0.65", alreadyOnStableSummary!!.versionName)
        assertFalse(alreadyOnStableSummary.isPrerelease)
    }

    @Test
    fun `ABI asset selector matches priority order, excludes debug APKs, and falls back to universal`() {
        val assets = listOf(
            apkAsset("WeiloX-v2.0.64-arm64-v8a-debug.apk"),
            apkAsset("WeiloX-v2.0.64-x86_64-release.apk"),
            apkAsset("WeiloX-v2.0.64-arm64-v8a-release.apk"),
            apkAsset("WeiloX-v2.0.64-universal-release.apk"),
        )

        val arm64 = GitHubReleaseSelector.selectApkAsset(assets, listOf("arm64-v8a", "armeabi-v7a"))
        assertNotNull(arm64)
        assertEquals("WeiloX-v2.0.64-arm64-v8a-release.apk", arm64!!.name)
        assertEquals("arm64-v8a", arm64.matchedAbi)
        assertFalse(arm64.isUniversalFallback)

        val x8664 = GitHubReleaseSelector.selectApkAsset(assets, listOf("x86_64", "x86"))
        assertNotNull(x8664)
        assertEquals("WeiloX-v2.0.64-x86_64-release.apk", x8664!!.name)
        assertEquals("x86_64", x8664.matchedAbi)

        // Unmatched device ABI falls back to universal APK
        val fallback = GitHubReleaseSelector.selectApkAsset(assets, listOf("armeabi-v7a"))
        assertNotNull(fallback)
        assertEquals("WeiloX-v2.0.64-universal-release.apk", fallback!!.name)
        assertTrue(fallback.isUniversalFallback)

        // Debug-only release returns null
        val debugOnly = GitHubReleaseSelector.selectApkAsset(
            listOf(apkAsset("WeiloX-v2.0.64-arm64-v8a-debug.apk")),
            listOf("arm64-v8a"),
        )
        assertNull(debugOnly)

        // Non-ABI release APK acts as universal fallback
        val plainApk = GitHubReleaseSelector.selectApkAsset(
            listOf(apkAsset("WeiloX-v2.0.64-release.apk")),
            listOf("arm64-v8a"),
        )
        assertNotNull(plainApk)
        assertEquals("WeiloX-v2.0.64-release.apk", plainApk!!.name)
        assertTrue(plainApk.isUniversalFallback)
    }

    @Test
    fun `missing compatible ABI returns NoCompatibleApk when no fallback release exists`() {
        val x86OnlyRelease = listOf(
            releaseDto(
                tag = "v2.0.64",
                assets = listOf(apkAsset("WeiloX-v2.0.64-x86_64-release.apk")),
            ),
        )
        val result = GitHubReleaseSelector.selectBestUpdate(
            releases = x86OnlyRelease,
            currentVersionName = "2.0.63",
            includePrereleases = false,
            supportedAbis = listOf("arm64-v8a"),
        )
        assertEquals(ReleaseSelectionResult.NoCompatibleApk("v2.0.64"), result)
    }

    @Test
    fun `parses SHA256SUMS txt formats and verifies file digest accurately`() {
        val sampleFile = File(tempFolder.root, "WeiloX-v2.0.64-arm64-v8a-release.apk")
        sampleFile.writeBytes("fake-apk-payload-bytes".toByteArray())
        val realHash = Sha256SumsParser.computeSha256Hex(sampleFile)
        val wrongHash = "0".repeat(64)

        val sumsContent = """
            # Checksums for v2.0.64
            ${realHash.uppercase()}  WeiloX-v2.0.64-arm64-v8a-release.apk
            $wrongHash *./dist/WeiloX-v2.0.64-x86_64-release.apk
            malformed-line-ignored
        """.trimIndent()

        val parsed = Sha256SumsParser.parse(sumsContent)
        assertEquals(2, parsed.size)
        assertEquals(realHash, Sha256SumsParser.findExpectedHash(sumsContent, "WeiloX-v2.0.64-arm64-v8a-release.apk"))
        assertEquals(wrongHash, Sha256SumsParser.findExpectedHash(sumsContent, "WeiloX-v2.0.64-x86_64-release.apk"))

        assertTrue(Sha256SumsParser.verifyFile(sampleFile, realHash))
        assertFalse(Sha256SumsParser.verifyFile(sampleFile, wrongHash))
    }

    private fun releaseDto(
        tag: String,
        prerelease: Boolean = false,
        draft: Boolean = false,
        assets: List<GitHubReleaseAssetDto> = emptyList(),
    ) = GitHubReleaseDto(
        tagName = tag,
        name = "WeiloX $tag",
        body = "- Improved playback",
        draft = draft,
        prerelease = prerelease,
        htmlUrl = "https://github.com/KevinChen222/WeiloX/releases/tag/$tag",
        assets = assets,
    )

    private fun apkAsset(name: String) = GitHubReleaseAssetDto(
        name = name,
        browserDownloadUrl = "https://github.com/KevinChen222/WeiloX/releases/download/v2.0.64/$name",
        size = 24_000_000L,
        state = "uploaded",
    )
}
