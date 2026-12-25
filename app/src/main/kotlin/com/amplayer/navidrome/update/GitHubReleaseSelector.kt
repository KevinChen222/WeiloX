package com.amplayer.navidrome.update

import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.Locale
import kotlinx.serialization.json.Json

/**
 * Pure JVM parser, release candidate selector, ABI asset matcher, and `SHA256SUMS.txt` verifier
 * for WeiloX GitHub Releases.
 */
object GitHubReleaseSelector {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    // Ordered longest-first so "arm64-v8a" / "x86_64" never falsely match shorter prefixes.
    private val KNOWN_ABIS: List<String> = listOf(
        "arm64-v8a",
        "armeabi-v7a",
        "x86_64",
        "riscv64",
        "armeabi",
        "mips64",
        "mips",
        "x86",
    )

    private val ABI_ALIASES: List<Pair<Regex, String>> = listOf(
        Regex("(^|[^a-z0-9])arm64-v8a([^a-z0-9]|$)") to "arm64-v8a",
        Regex("(^|[^a-z0-9])armeabi-v7a([^a-z0-9]|$)") to "armeabi-v7a",
        Regex("(^|[^a-z0-9])x86_64([^a-z0-9]|$)") to "x86_64",
        Regex("(^|[^a-z0-9])riscv64([^a-z0-9]|$)") to "riscv64",
        Regex("(^|[^a-z0-9])armeabi([^a-z0-9]|$)") to "armeabi",
        Regex("(^|[^a-z0-9])mips64([^a-z0-9]|$)") to "mips64",
        Regex("(^|[^a-z0-9])mips([^a-z0-9]|$)") to "mips",
        Regex("(^|[^a-z0-9])x86([^a-z0-9]|$)") to "x86",
        Regex("(^|[^a-z0-9])(arm64|aarch64)([^a-z0-9]|$)") to "arm64-v8a",
        Regex("(^|[^a-z0-9])armv7([^a-z0-9]|$)") to "armeabi-v7a",
        Regex("(^|[^a-z0-9])amd64([^a-z0-9]|$)") to "x86_64",
    )

    private val DEBUG_TOKEN_REGEX = Regex("(^|[^a-z0-9])debug([^a-z0-9]|$)")
    private val RELEASE_TOKEN_REGEX = Regex("(^|[^a-z0-9])release([^a-z0-9]|$)")
    private val UNIVERSAL_TOKEN_REGEX = Regex("(^|[^a-z0-9])universal([^a-z0-9]|$)")

    fun parseReleasesJson(rawJson: String): List<GitHubReleaseDto> =
        json.decodeFromString(rawJson)

    /**
     * Selects the highest valid release strictly newer than [currentVersionName] matching the
     * user's prerelease preference and device [supportedAbis].
     *
     * Never returns a release equal to or older than [currentVersionName] (zero downgrade risk).
     */
    fun selectBestUpdate(
        releases: List<GitHubReleaseDto>,
        currentVersionName: String,
        includePrereleases: Boolean,
        supportedAbis: List<String>,
    ): ReleaseSelectionResult {
        val currentVersion = SemanticVersion.parse(currentVersionName)
            ?: return ReleaseSelectionResult.UpToDate()

        data class ParsedRelease(
            val dto: GitHubReleaseDto,
            val version: SemanticVersion,
            val isPrerelease: Boolean,
        )

        val allParsed = releases.asSequence()
            .filter { !it.draft }
            .mapNotNull { dto ->
                val version = SemanticVersion.parse(dto.tagName)
                    ?: SemanticVersion.parse(dto.name)
                    ?: return@mapNotNull null
                val isPrerelease = dto.prerelease || version.isPrerelease
                ParsedRelease(dto = dto, version = version, isPrerelease = isPrerelease)
            }
            .sortedWith(
                compareByDescending<ParsedRelease> { it.version }
                    .thenBy { it.isPrerelease },
            )
            .toList()

        val channelEligible = allParsed.filter { includePrereleases || !it.isPrerelease }
        val eligibleNewer = channelEligible.filter { it.version.isNewerThan(currentVersion) }

        if (eligibleNewer.isEmpty()) {
            val exactInChannel = channelEligible.firstOrNull { it.version == currentVersion }
            val exactInAll = exactInChannel ?: allParsed.firstOrNull { it.version == currentVersion }
            val highestInChannel = channelEligible.firstOrNull()
            val highestIsSameCoreSemverPrerelease = highestInChannel != null &&
                !currentVersion.isPrerelease &&
                highestInChannel.version.isPrerelease &&
                highestInChannel.version.major == currentVersion.major &&
                highestInChannel.version.minor == currentVersion.minor &&
                highestInChannel.version.patch == currentVersion.patch &&
                highestInChannel.version.extraCoreParts == currentVersion.extraCoreParts
            val resolvedIsPrerelease = when {
                exactInChannel != null -> exactInChannel.isPrerelease
                exactInAll != null -> exactInAll.isPrerelease
                highestIsSameCoreSemverPrerelease -> false
                currentVersion.isPrerelease -> true
                // Unreleased or pruned build ahead of published releases follows the checked beta/stable channel.
                else -> includePrereleases
            }
            val resolvedChannelIsPrerelease = when {
                exactInChannel != null -> exactInChannel.isPrerelease
                else -> includePrereleases && resolvedIsPrerelease
            }
            val matchedRelease = exactInChannel ?: exactInAll
            val resolvedTag = matchedRelease?.dto?.tagName?.trim()?.takeIf { it.isNotEmpty() }
                ?: "v${currentVersion.rawNormalized}"
            val resolvedNotes = matchedRelease?.dto?.body?.trim().orEmpty()
            return ReleaseSelectionResult.UpToDate(
                currentRelease = CurrentReleaseSummary(
                    tagName = resolvedTag,
                    versionName = currentVersion.rawNormalized,
                    isPrerelease = resolvedIsPrerelease,
                    releaseNotes = resolvedNotes,
                    channelIsPrerelease = resolvedChannelIsPrerelease,
                ),
            )
        }

        for (candidate in eligibleNewer) {
            val apkAsset = selectApkAsset(candidate.dto.assets, supportedAbis) ?: continue
            val checksumAsset = selectChecksumAsset(candidate.dto.assets)
            val displayName = candidate.dto.name?.trim()?.takeIf { it.isNotEmpty() }
                ?: candidate.dto.tagName.trim().ifEmpty { "v${candidate.version.rawNormalized}" }
            return ReleaseSelectionResult.UpdateAvailable(
                AppUpdateRelease(
                    tagName = candidate.dto.tagName.trim().ifEmpty { "v${candidate.version.rawNormalized}" },
                    version = candidate.version,
                    displayName = displayName,
                    releaseNotes = candidate.dto.body?.trim().orEmpty(),
                    htmlUrl = candidate.dto.htmlUrl.trim(),
                    publishedAt = candidate.dto.publishedAt?.trim()?.takeIf { it.isNotEmpty() },
                    isPrerelease = candidate.isPrerelease,
                    apkAsset = apkAsset,
                    checksumAssetUrl = checksumAsset?.browserDownloadUrl?.trim()?.takeIf { it.isNotEmpty() },
                ),
            )
        }

        return ReleaseSelectionResult.NoCompatibleApk(
            latestTagName = eligibleNewer.first().dto.tagName.trim()
                .ifEmpty { "v${eligibleNewer.first().version.rawNormalized}" },
        )
    }

    /**
     * Picks the highest-priority compatible release APK for [supportedAbis], excluding any debug
     * APKs and falling back to a universal / ABI-agnostic APK only when no device ABI matches.
     */
    fun selectApkAsset(
        assets: List<GitHubReleaseAssetDto>,
        supportedAbis: List<String>,
    ): AppUpdateAsset? {
        val candidates = assets.filter { asset ->
            val name = asset.name.trim()
            val url = asset.browserDownloadUrl.trim()
            val stateOk = asset.state.isNullOrBlank() || asset.state.equals("uploaded", ignoreCase = true)
            name.endsWith(".apk", ignoreCase = true) &&
                url.isNotEmpty() &&
                stateOk &&
                !isDebugApkName(name)
        }
        if (candidates.isEmpty()) return null

        val normalizedAbis = supportedAbis
            .mapNotNull { raw -> normalizeAbiToken(raw) }
            .distinct()

        for (abi in normalizedAbis) {
            val matched = candidates.filter { detectAssetAbi(it.name) == abi }
            if (matched.isNotEmpty()) {
                val best = matched.firstOrNull { isReleaseApkName(it.name) } ?: matched.first()
                return AppUpdateAsset(
                    name = best.name.trim(),
                    downloadUrl = best.browserDownloadUrl.trim(),
                    sizeBytes = best.size.coerceAtLeast(0L),
                    matchedAbi = abi,
                    isUniversalFallback = false,
                )
            }
        }

        // Fallback to explicitly universal or ABI-agnostic APK (never pick an incompatible ABI APK).
        val universalCandidates = candidates.filter { asset ->
            isUniversalApkName(asset.name) || detectAssetAbi(asset.name) == null
        }
        if (universalCandidates.isEmpty()) return null
        val fallback = universalCandidates.firstOrNull { isUniversalApkName(it.name) && isReleaseApkName(it.name) }
            ?: universalCandidates.firstOrNull { isUniversalApkName(it.name) }
            ?: universalCandidates.firstOrNull { isReleaseApkName(it.name) }
            ?: universalCandidates.first()

        return AppUpdateAsset(
            name = fallback.name.trim(),
            downloadUrl = fallback.browserDownloadUrl.trim(),
            sizeBytes = fallback.size.coerceAtLeast(0L),
            matchedAbi = null,
            isUniversalFallback = true,
        )
    }

    fun selectChecksumAsset(assets: List<GitHubReleaseAssetDto>): GitHubReleaseAssetDto? {
        val valid = assets.filter { asset ->
            val stateOk = asset.state.isNullOrBlank() || asset.state.equals("uploaded", ignoreCase = true)
            asset.browserDownloadUrl.isNotBlank() && stateOk
        }
        return valid.firstOrNull { it.name.trim().equals("SHA256SUMS.txt", ignoreCase = true) }
            ?: valid.firstOrNull {
                val lower = it.name.trim().lowercase(Locale.ROOT)
                lower == "sha256sums" || lower == "checksums.txt" || lower.endsWith("sha256sums.txt")
            }
    }

    internal fun detectAssetAbi(fileName: String): String? {
        val stem = fileName.trim().lowercase(Locale.ROOT).removeSuffix(".apk")
        for ((regex, abi) in ABI_ALIASES) {
            if (regex.containsMatchIn(stem)) return abi
        }
        return null
    }

    internal fun isDebugApkName(fileName: String): Boolean {
        val stem = fileName.trim().lowercase(Locale.ROOT).removeSuffix(".apk")
        return DEBUG_TOKEN_REGEX.containsMatchIn(stem)
    }

    private fun isReleaseApkName(fileName: String): Boolean {
        val stem = fileName.trim().lowercase(Locale.ROOT).removeSuffix(".apk")
        return RELEASE_TOKEN_REGEX.containsMatchIn(stem)
    }

    private fun isUniversalApkName(fileName: String): Boolean {
        val stem = fileName.trim().lowercase(Locale.ROOT).removeSuffix(".apk")
        return UNIVERSAL_TOKEN_REGEX.containsMatchIn(stem)
    }

    private fun normalizeAbiToken(raw: String): String? {
        val lowered = raw.trim().lowercase(Locale.ROOT)
        if (lowered.isEmpty()) return null
        return KNOWN_ABIS.firstOrNull { it == lowered }
            ?: detectAssetAbi("$lowered.apk")
    }
}

/**
 * Pure JVM parser and verifier for `SHA256SUMS.txt` checksum manifests.
 */
object Sha256SumsParser {
    private val LINE_REGEX = Regex("^([0-9a-fA-F]{64})\\s+\\*?(.+)$")

    /**
     * Parses lines of `<64-hex>  <filename>` or `<64-hex> *<filename>` into a map of
     * normalized basename -> lowercase 64-char SHA-256 hex digest.
     */
    fun parse(content: String): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        content.lineSequence().forEach { rawLine ->
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) return@forEach
            val match = LINE_REGEX.matchEntire(trimmed) ?: return@forEach
            val digest = match.groupValues[1].lowercase(Locale.ROOT)
            val rawPath = match.groupValues[2].trim().removePrefix("./")
            val fileName = rawPath.substringAfterLast('/').substringAfterLast('\\').trim()
            if (fileName.isNotEmpty()) {
                result[fileName] = digest
            }
        }
        return result
    }

    fun findExpectedHash(content: String, assetFileName: String): String? {
        val parsed = parse(content)
        val trimmed = assetFileName.trim()
        return parsed[trimmed]
            ?: parsed.entries.firstOrNull { it.key.equals(trimmed, ignoreCase = true) }?.value
    }

    fun computeSha256Hex(file: File): String =
        file.inputStream().buffered().use(::computeSha256Hex)

    fun computeSha256Hex(input: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            digest.update(buffer, 0, read)
        }
        return digest.digest().toHexLower()
    }

    fun verifyFile(file: File, expectedSha256Hex: String): Boolean {
        if (!file.isFile) return false
        val normalizedExpected = expectedSha256Hex.trim().lowercase(Locale.ROOT)
        if (normalizedExpected.length != 64) return false
        return computeSha256Hex(file) == normalizedExpected
    }

    internal fun ByteArray.toHexLower(): String {
        val chars = CharArray(size * 2)
        val digits = "0123456789abcdef"
        for (i in indices) {
            val v = this[i].toInt() and 0xFF
            chars[i * 2] = digits[v ushr 4]
            chars[i * 2 + 1] = digits[v and 0x0F]
        }
        return String(chars)
    }
}
