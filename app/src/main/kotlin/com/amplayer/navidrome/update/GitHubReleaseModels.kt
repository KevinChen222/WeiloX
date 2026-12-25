package com.amplayer.navidrome.update

import java.io.File
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class GitHubReleaseDto(
    @SerialName("tag_name")
    val tagName: String = "",
    @SerialName("name")
    val name: String? = null,
    @SerialName("body")
    val body: String? = null,
    @SerialName("draft")
    val draft: Boolean = false,
    @SerialName("prerelease")
    val prerelease: Boolean = false,
    @SerialName("html_url")
    val htmlUrl: String = "",
    @SerialName("published_at")
    val publishedAt: String? = null,
    @SerialName("assets")
    val assets: List<GitHubReleaseAssetDto> = emptyList(),
)

@Serializable
data class GitHubReleaseAssetDto(
    @SerialName("name")
    val name: String = "",
    @SerialName("browser_download_url")
    val browserDownloadUrl: String = "",
    @SerialName("size")
    val size: Long = 0L,
    @SerialName("content_type")
    val contentType: String? = null,
    @SerialName("state")
    val state: String? = null,
)

data class AppUpdateAsset(
    val name: String,
    val downloadUrl: String,
    val sizeBytes: Long,
    val matchedAbi: String?,
    val isUniversalFallback: Boolean,
)

data class AppUpdateRelease(
    val tagName: String,
    val version: SemanticVersion,
    val displayName: String,
    val releaseNotes: String,
    val htmlUrl: String,
    val publishedAt: String?,
    val isPrerelease: Boolean,
    val apkAsset: AppUpdateAsset,
    val checksumAssetUrl: String? = null,
)

data class ApkDownloadProgress(
    val downloadedBytes: Long,
    val totalBytes: Long,
) {
    val fraction: Float?
        get() = if (totalBytes > 0L) {
            (downloadedBytes.toDouble() / totalBytes.toDouble()).toFloat().coerceIn(0f, 1f)
        } else {
            null
        }

    val percent: Int?
        get() = fraction?.let { (it * 100f).toInt().coerceIn(0, 100) }
}

enum class UpdateErrorKind {
    NETWORK,
    TIMEOUT,
    RATE_LIMITED,
    HTTP_ERROR,
    PARSE_ERROR,
    NO_COMPATIBLE_APK,
    CHECKSUM_MISMATCH,
    STORAGE_ERROR,
    INSTALL_UNAVAILABLE,
    UNKNOWN,
}

data class UpdateError(
    val kind: UpdateErrorKind,
    val httpCode: Int? = null,
    val detail: String? = null,
)

data class CurrentReleaseSummary(
    val tagName: String,
    val versionName: String,
    val isPrerelease: Boolean,
    val releaseNotes: String,
    val channelIsPrerelease: Boolean,
)

sealed interface ReleaseSelectionResult {
    data class UpdateAvailable(val release: AppUpdateRelease) : ReleaseSelectionResult
    data class UpToDate(val currentRelease: CurrentReleaseSummary? = null) : ReleaseSelectionResult
    data class NoCompatibleApk(val latestTagName: String) : ReleaseSelectionResult
}

sealed interface UpdateCheckResult {
    data class UpdateAvailable(val release: AppUpdateRelease) : UpdateCheckResult
    data class UpToDate(
        val currentVersion: String,
        val currentRelease: CurrentReleaseSummary? = null,
    ) : UpdateCheckResult
    data class Failed(val error: UpdateError) : UpdateCheckResult
}

sealed interface ApkDownloadResult {
    data class Success(
        val apkFile: File,
        val sha256Hex: String,
        val checksumVerified: Boolean,
    ) : ApkDownloadResult

    data class Failed(val error: UpdateError) : ApkDownloadResult
}
