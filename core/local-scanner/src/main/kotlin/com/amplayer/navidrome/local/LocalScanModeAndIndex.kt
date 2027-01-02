package com.amplayer.navidrome.local

import com.amplayer.navidrome.core.database.LocalRootScanIndexSnapshot
import com.amplayer.navidrome.core.database.LocalScanIndexDelta
import com.amplayer.navidrome.core.database.LocalScanIndexStore
import com.amplayer.navidrome.core.database.LocalScanLyricsCacheRecord
import com.amplayer.navidrome.core.database.LocalScanSidecarCacheRecord
import com.amplayer.navidrome.core.model.ServerId
import java.security.MessageDigest

/**
 * Controls how [LocalFolderLibraryManager] scans watched local music folders.
 */
enum class LocalScanMode(val wireName: String) {
    /** Reuses persisted file stamps and raw metadata, parsing only new/changed/zero-stamp files. */
    INCREMENTAL("incremental"),

    /** Ignores cached audio/sidecar/lyrics entries and re-parses every file while keeping stable IDs. */
    FULL("full"),
}

/**
 * Structured telemetry for the latest completed local folder scan, exposed to Automation `/v1/state`.
 */
data class LocalScanTelemetry(
    val mode: LocalScanMode = LocalScanMode.INCREMENTAL,
    val durationMs: Long = 0L,
    val parsedFiles: Int = 0,
    val skippedFiles: Int = 0,
    val removedFiles: Int = 0,
)

/** Bumped whenever persisted audio/sidecar JSON layout or parser semantics change incompatibly. */
internal const val LOCAL_SCAN_PARSER_VERSION: Int = 1

/**
 * Fallback [LocalScanIndexStore] for legacy unit tests that do not supply a Room-backed store.
 */
internal object NoOpLocalScanIndexStore : LocalScanIndexStore {
    override suspend fun loadRootIndex(
        serverId: ServerId,
        rootId: String,
    ): LocalRootScanIndexSnapshot = LocalRootScanIndexSnapshot(rootSnapshot = null)

    override suspend fun applyRootIndexDelta(
        serverId: ServerId,
        rootId: String,
        delta: LocalScanIndexDelta,
    ) = Unit

    override suspend fun updateRootSnapshotHashes(
        serverId: ServerId,
        rootId: String,
        uri: String,
        configHash: String,
        revisionHash: String,
        pendingReconnect: Boolean,
        lastScannedAtEpochMs: Long?,
    ) = Unit

    override suspend fun pruneCachedLyrics(
        serverId: ServerId,
        songIds: List<String>,
    ) = Unit

    override suspend fun clearRootIndex(serverId: ServerId, rootId: String) = Unit

    override suspend fun clearServerIndex(serverId: ServerId) = Unit
}

/**
 * Deterministic fingerprint and stamp calculators for incremental local library scanning.
 */
internal object LocalScanFingerprints {

    fun configHash(
        config: LocalScannerConfig,
        parserVersion: Int = LOCAL_SCAN_PARSER_VERSION,
    ): String {
        val sb = StringBuilder(256)
        sb.append("pv=").append(parserVersion).append('\n')
        sb.append("enc=").append(config.tagEncoding).append('\n')
        sb.append("m3uUtf8=").append(config.m3uAlwaysUtf8).append('\n')
        sb.append("parseCue=").append(config.parseCue).append('\n')
        sb.append("artists=").append(config.artistSeparators.joinToString("\u001F")).append('\n')
        sb.append("composers=").append(config.composerSeparators.joinToString("\u001F")).append('\n')
        sb.append("genres=").append(config.genreSeparators.joinToString("\u001F")).append('\n')
        sb.append("unsplit=").append(config.unsplitArtists.joinToString("\u001F"))
        return sha256Hex(sb.toString())
    }

    fun revisionHash(
        folder: LocalFolderEntry,
        discovered: LocalFolderDiscovery.DiscoveredFolder,
    ): String {
        val sb = StringBuilder(512)
        sb.append("root=").append(folder.rootId).append('|').append(folder.uri).append('\n')
        for (audio in discovered.audioFiles) {
            sb.append("A|")
                .append(audio.uriString).append('|')
                .append(audio.relativeKey).append('|')
                .append(audio.relativeDir).append('|')
                .append(audio.displayName).append('|')
                .append(audio.parentFolderName).append('|')
                .append(audio.mimeType.orEmpty()).append('|')
                .append(audio.sizeBytes).append('|')
                .append(audio.lastModifiedMs).append('|')
                .append(audio.folderCoverUri.orEmpty()).append('|')
                .append(audio.sidecarCoverUri.orEmpty()).append('\n')
        }
        for (sidecar in discovered.librarySidecars) {
            sb.append("S|")
                .append(sidecar.uri).append('|')
                .append(sidecar.relativeKey).append('|')
                .append(sidecar.kind.name).append('|')
                .append(sidecar.fileStamp.sizeBytes).append('|')
                .append(sidecar.fileStamp.lastModifiedMs).append('|')
                .append(sidecar.folderCoverUri.orEmpty()).append('|')
                .append(sidecar.sidecarCoverUri.orEmpty()).append('|')
                .append(sidecar.parentFolderName.orEmpty()).append('\n')
        }
        val sortedLyrics = discovered.sidecarLyricsByAudioUri.entries.sortedBy { it.key }
        for ((audioUri, lyric) in sortedLyrics) {
            sb.append("L|")
                .append(audioUri).append('|')
                .append(lyric.uriString).append('|')
                .append(lyric.sizeBytes).append('|')
                .append(lyric.lastModifiedMs).append('\n')
        }
        return sha256Hex(sb.toString())
    }

    fun hasUnknownStamps(discovered: LocalFolderDiscovery.DiscoveredFolder): Boolean =
        discovered.audioFiles.any { LocalFileStamp(it.sizeBytes, it.lastModifiedMs).takeIfKnown() == null } ||
            discovered.librarySidecars.any { it.fileStamp.takeIfKnown() == null } ||
            discovered.sidecarLyricsByAudioUri.values.any {
                LocalFileStamp(it.sizeBytes, it.lastModifiedMs).takeIfKnown() == null
            }

    fun audioEncodingMarker(stamp: AudioReadStamp): String =
        "ext=${stamp.extension}|mime=${stamp.mimeType.orEmpty()}|enc=${stamp.tagEncoding.orEmpty()}"

    fun parseAudioEncodingMarker(marker: String): Triple<String, String?, String?>? {
        var ext: String? = null
        var mime: String? = null
        var enc: String? = null
        for (part in marker.split('|')) {
            when {
                part.startsWith("ext=") -> ext = part.removePrefix("ext=")
                part.startsWith("mime=") -> mime = part.removePrefix("mime=").ifEmpty { null }
                part.startsWith("enc=") -> enc = part.removePrefix("enc=").ifEmpty { null }
            }
        }
        return ext?.let { Triple(it, mime, enc) }
    }

    fun sidecarKindWire(kind: LocalLibrarySidecarKind): String = when (kind) {
        LocalLibrarySidecarKind.CUE -> LocalScanSidecarCacheRecord.KIND_CUE
        LocalLibrarySidecarKind.M3U -> LocalScanSidecarCacheRecord.KIND_M3U
        LocalLibrarySidecarKind.M3U8 -> LocalScanSidecarCacheRecord.KIND_M3U8
        LocalLibrarySidecarKind.SACD_ISO -> LocalScanSidecarCacheRecord.KIND_ISO
    }

    fun sidecarKindFromWire(wire: String): LocalLibrarySidecarKind? = when (wire) {
        LocalScanSidecarCacheRecord.KIND_CUE -> LocalLibrarySidecarKind.CUE
        LocalScanSidecarCacheRecord.KIND_M3U -> LocalLibrarySidecarKind.M3U
        LocalScanSidecarCacheRecord.KIND_M3U8 -> LocalLibrarySidecarKind.M3U8
        LocalScanSidecarCacheRecord.KIND_ISO -> LocalLibrarySidecarKind.SACD_ISO
        else -> null
    }

    fun sidecarLyricsStampKey(entry: SidecarLyricsEntry): String? {
        val known = LocalFileStamp(entry.sizeBytes, entry.lastModifiedMs).takeIfKnown() ?: return null
        return "sidecar:${entry.uriString}:${known.sizeBytes}:${known.lastModifiedMs}"
    }

    fun embeddedLyricsStampKey(rawText: String): String =
        "embedded:${sha256Hex(rawText)}"

    fun isPersistedLyricsSourceActive(record: LocalScanLyricsCacheRecord?): Boolean =
        record != null && (
            record.sourceKind == LocalScanLyricsCacheRecord.SOURCE_SIDECAR ||
                record.sourceKind == LocalScanLyricsCacheRecord.SOURCE_EMBEDDED
            )

    fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        val hex = CharArray(digest.size * 2)
        val alphabet = "0123456789abcdef"
        for (i in digest.indices) {
            val v = digest[i].toInt() and 0xFF
            hex[i * 2] = alphabet[v ushr 4]
            hex[i * 2 + 1] = alphabet[v and 0x0F]
        }
        return String(hex)
    }
}
