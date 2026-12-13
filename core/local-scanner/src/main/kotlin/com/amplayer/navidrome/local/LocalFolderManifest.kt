package com.amplayer.navidrome.local

import java.net.URLDecoder
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Persisted configuration for a single local music folder inside a local library.
 */
@Serializable
data class LocalFolderEntry(
    val uri: String,
    val displayName: String,
    val enabled: Boolean = true,
    val addedAtEpochMs: Long = 0L,
    val rootId: String = LocalAudioTagParser.stableId("dir", uri.trim()),
)

/**
 * Runtime scan status of an individual configured local folder.
 */
enum class LocalFolderScanStatus {
    IDLE,
    SCANNING,
    READY,
    DISABLED,
    PENDING_RECONNECT,
}

/**
 * UI-ready snapshot combining persisted [LocalFolderEntry] config with latest scan statistics.
 */
data class LocalFolderStats(
    val uri: String,
    val displayName: String,
    val subtitlePath: String,
    val enabled: Boolean,
    val songCount: Int = 0,
    val status: LocalFolderScanStatus = if (enabled) LocalFolderScanStatus.IDLE else LocalFolderScanStatus.DISABLED,
    val lastScannedAtEpochMs: Long? = null,
    val rootId: String = LocalAudioTagParser.stableId("dir", uri.trim()),
)

/**
 * Pure-Kotlin codec & manipulator for multi-folder local library manifests stored inside
 * `ServerConfig.primaryUrl`.
 *
 * Backward compatibility:
 * - Legacy single-folder persisted values (plain `content://...`, `file://...`, or `/path/...`)
 *   decode transparently as a single enabled [LocalFolderEntry].
 * - Multi-folder manifests use the [MANIFEST_PREFIX] JSON envelope so any number of folders,
 *   enable/disable toggles, display names, and even an empty folder list round-trip losslessly.
 */
object LocalFolderManifestCodec {

    const val MANIFEST_PREFIX: String = "local-folders-v1:"
    const val DEFAULT_LOCAL_LIBRARY_NAME: String = "本地音乐"

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        encodeDefaults = true
    }

    fun isManifest(rawPrimaryUrl: String?): Boolean =
        rawPrimaryUrl?.trim()?.startsWith(MANIFEST_PREFIX) == true

    /**
     * Decodes either a multi-folder manifest or a legacy single folder URI into normalized entries.
     */
    fun decode(rawPrimaryUrl: String?): List<LocalFolderEntry> {
        val trimmed = rawPrimaryUrl?.trim().orEmpty()
        if (trimmed.isEmpty()) return emptyList()

        if (trimmed.startsWith(MANIFEST_PREFIX)) {
            val payload = trimmed.removePrefix(MANIFEST_PREFIX).trim()
            if (payload.isEmpty()) return emptyList()
            val parsed = runCatching {
                json.decodeFromString<List<LocalFolderEntry>>(payload)
            }.getOrNull() ?: return emptyList()
            return normalizeEntries(parsed)
        }

        return listOf(
            LocalFolderEntry(
                uri = trimmed,
                displayName = extractFriendlySingleFolderName(trimmed),
                enabled = true,
                addedAtEpochMs = 0L,
            ),
        )
    }

    /** A broken manifest must never be interpreted as an explicit removal of every root. */
    internal fun decodeForScan(raw: String): List<LocalFolderEntry> {
        val trimmed = raw.trim()
        if (!isManifest(trimmed)) return decode(trimmed).also { require(it.isNotEmpty()) }
        val entries = json.decodeFromString<List<LocalFolderEntry>>(trimmed.removePrefix(MANIFEST_PREFIX))
        val ids = normalizeEntries(entries)
        require(ids.size == entries.size && ids.map { it.rootId }.distinct().size == ids.size)
        require(ids.all { it.rootId.isNotBlank() && '/' !in it.rootId })
        return ids
    }

    /**
     * Encodes [entries] into a deterministic manifest string suitable for `ServerConfig.primaryUrl`.
     */
    fun encode(entries: List<LocalFolderEntry>): String {
        val normalized = normalizeEntries(entries)
        return "$MANIFEST_PREFIX${json.encodeToString(normalized)}"
    }

    /**
     * Returns only currently enabled folders in display order.
     */
    fun enabledFolders(rawPrimaryUrl: String?): List<LocalFolderEntry> =
        decode(rawPrimaryUrl).filter { it.enabled }

    /**
     * Returns all configured folder URIs (enabled or disabled).
     */
    fun allUris(rawPrimaryUrl: String?): List<String> =
        decode(rawPrimaryUrl).map { it.uri }

    /**
     * Appends [folderUri] without wiping existing folders. If [folderUri] is already configured,
     * ensures it is enabled and optionally updates its display name.
     */
    fun addFolder(
        rawPrimaryUrl: String?,
        folderUri: String,
        displayName: String? = null,
        nowMs: Long = System.currentTimeMillis(),
    ): String {
        val trimmedUri = folderUri.trim()
        val existing = decode(rawPrimaryUrl)
        if (trimmedUri.isEmpty()) return encode(existing)

        val customName = displayName?.trim()?.takeIf { it.isNotEmpty() }
        val resolvedName = customName ?: extractFriendlySingleFolderName(trimmedUri)
        val existingIdx = existing.indexOfFirst { it.uri == trimmedUri }
        val updated = if (existingIdx >= 0) {
            existing.mapIndexed { idx, entry ->
                if (idx == existingIdx) {
                    entry.copy(
                        displayName = customName ?: entry.displayName,
                        enabled = true,
                    )
                } else {
                    entry
                }
            }
        } else {
            existing + LocalFolderEntry(
                uri = trimmedUri,
                displayName = resolvedName,
                enabled = true,
                addedAtEpochMs = nowMs.coerceAtLeast(0L),
            )
        }
        return encode(updated)
    }

    /**
     * Removes a single folder URI while keeping all other configured folders intact.
     */
    fun removeFolder(rawPrimaryUrl: String?, folderUri: String): String {
        val trimmedUri = folderUri.trim()
        val remaining = decode(rawPrimaryUrl).filterNot { it.uri == trimmedUri }
        return encode(remaining)
    }

    /**
     * Enables or disables a single folder without removing its configuration or permissions.
     */
    fun setFolderEnabled(
        rawPrimaryUrl: String?,
        folderUri: String,
        enabled: Boolean,
    ): String {
        val trimmedUri = folderUri.trim()
        val updated = decode(rawPrimaryUrl).map { entry ->
            if (entry.uri == trimmedUri) entry.copy(enabled = enabled) else entry
        }
        return encode(updated)
    }

    /**
     * Replaces [oldUri] with [newUri] in-place while preserving other folders.
     */
    fun replaceFolder(
        rawPrimaryUrl: String?,
        oldUri: String,
        newUri: String,
        displayName: String? = null,
        nowMs: Long = System.currentTimeMillis(),
    ): String {
        val trimmedOld = oldUri.trim()
        val trimmedNew = newUri.trim()
        val existing = decode(rawPrimaryUrl)
        if (trimmedNew.isEmpty()) return encode(existing)

        val resolvedName = displayName?.trim()?.takeIf { it.isNotEmpty() }
            ?: extractFriendlySingleFolderName(trimmedNew)
        val replaced = existing.map { entry ->
            if (entry.uri == trimmedOld) {
                entry.copy(
                    uri = trimmedNew,
                    displayName = resolvedName,
                    enabled = true,
                    addedAtEpochMs = nowMs.coerceAtLeast(0L),
                )
            } else {
                entry
            }
        }
        return encode(replaced)
    }

    /**
     * Merges persisted manifest entries with latest runtime scan stats in deterministic order.
     */
    fun mergeWithStats(
        rawPrimaryUrl: String?,
        scannedStats: List<LocalFolderStats>,
    ): List<LocalFolderStats> {
        val entries = decode(rawPrimaryUrl)
        val statsByUri = scannedStats.associateBy { it.uri }
        return entries.map { entry ->
            val existing = statsByUri[entry.uri]
            if (existing != null) {
                existing.copy(
                    displayName = entry.displayName,
                    subtitlePath = formatSingleFolderPath(entry.uri),
                    enabled = entry.enabled,
                    status = if (!entry.enabled) LocalFolderScanStatus.DISABLED else existing.status,
                    songCount = if (!entry.enabled) 0 else existing.songCount,
                    rootId = entry.rootId,
                )
            } else {
                LocalFolderStats(
                    uri = entry.uri,
                    displayName = entry.displayName,
                    subtitlePath = formatSingleFolderPath(entry.uri),
                    enabled = entry.enabled,
                    songCount = 0,
                    status = if (entry.enabled) LocalFolderScanStatus.IDLE else LocalFolderScanStatus.DISABLED,
                    rootId = entry.rootId,
                )
            }
        }
    }

    /**
     * Derives a concise human-readable folder name from either a single folder URI or a manifest.
     */
    fun extractFriendlyFolderName(rawOrUri: String): String {
        val trimmed = rawOrUri.trim()
        if (trimmed.startsWith(MANIFEST_PREFIX)) {
            val entries = decode(trimmed)
            return when {
                entries.isEmpty() -> DEFAULT_LOCAL_LIBRARY_NAME
                entries.size == 1 -> entries.first().displayName
                else -> "${entries.first().displayName} +${entries.size - 1}"
            }
        }
        return extractFriendlySingleFolderName(trimmed)
    }

    /**
     * Formats a single SAF tree URI or file path into a language-neutral display path. Folders on the
     * primary shared storage volume are shown relative to its root (`Music/FLAC`); other volumes keep
     * their SAF document id (`1234-5678:Music`).
     */
    fun formatSingleFolderPath(folderUri: String): String {
        val decoded = runCatching { URLDecoder.decode(folderUri, "UTF-8") }.getOrDefault(folderUri)
        if (decoded.startsWith("content://")) {
            val treePart = decoded.substringAfter("/tree/", missingDelimiterValue = decoded)
            return if (treePart.startsWith("primary:")) {
                treePart.removePrefix("primary:").ifEmpty { "/" }
            } else {
                treePart
            }
        }
        return decoded.removePrefix("file://")
    }

    /**
     * Derives the auto-generated name persisted for a local folder library. The value is stored with
     * the server entry and recognized by [isAutoDerivedServerName], so the UI can render it in the
     * current app language; changing its format would make existing libraries display their raw
     * stored name.
     */
    fun deriveServerName(rawPrimaryUrl: String): String {
        val entries = decode(rawPrimaryUrl)
        return when {
            entries.isEmpty() -> DEFAULT_LOCAL_LIBRARY_NAME
            entries.size == 1 -> "本地 · ${entries.first().displayName}"
            else -> "本地音乐（${entries.size} 个目录）"
        }
    }

    /** Whether [name] is the auto-generated name of the library described by [rawPrimaryUrl]. */
    fun isAutoDerivedServerName(name: String, rawPrimaryUrl: String): Boolean =
        name.trim() == deriveServerName(rawPrimaryUrl)

    private fun extractFriendlySingleFolderName(folderUri: String): String {
        val decoded = runCatching { URLDecoder.decode(folderUri, "UTF-8") }.getOrDefault(folderUri)
        val cleaned = decoded
            .substringAfterLast(':')
            .trimEnd('/')
        val leaf = cleaned.substringAfterLast('/').trim()
        return leaf.ifEmpty { DEFAULT_LOCAL_LIBRARY_NAME }
    }

    private fun normalizeEntries(entries: List<LocalFolderEntry>): List<LocalFolderEntry> {
        val seen = LinkedHashSet<String>()
        val result = ArrayList<LocalFolderEntry>(entries.size)
        for (entry in entries) {
            val uri = entry.uri.trim()
            if (uri.isEmpty() || !seen.add(uri)) continue
            val name = entry.displayName.trim().ifEmpty { extractFriendlySingleFolderName(uri) }
            result += entry.copy(uri = uri, displayName = name)
        }
        return result
    }
}
