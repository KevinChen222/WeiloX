package com.amplayer.navidrome.ui.local

import androidx.compose.runtime.Immutable
import com.amplayer.navidrome.core.model.LibraryTechFilter
import com.amplayer.navidrome.core.model.LocalDirectorySortOrder
import com.amplayer.navidrome.core.model.Song
import java.util.Locale
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList

@Immutable
data class LocalFolderNavLocation(
    val rootId: String? = null,
    val relativePath: String = "",
)

@Immutable
internal data class LocalBreadcrumbSegment(
    val label: String,
    val rootId: String?,
    val relativePath: String,
)

internal object LocalFolderBrowserLogic {

    fun buildBreadcrumbs(
        rootLabel: String,
        rootDisplayName: String?,
        location: LocalFolderNavLocation,
    ): List<LocalBreadcrumbSegment> = buildList {
        add(LocalBreadcrumbSegment(label = rootLabel, rootId = null, relativePath = ""))
        val activeRootId = location.rootId?.takeIf { it.isNotBlank() } ?: return@buildList
        val rootTitle = rootDisplayName?.takeIf { it.isNotBlank() } ?: activeRootId
        add(LocalBreadcrumbSegment(label = rootTitle, rootId = activeRootId, relativePath = ""))

        val parts = location.relativePath
            .split('/')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        var accumulated = ""
        for (part in parts) {
            accumulated = if (accumulated.isEmpty()) part else "$accumulated/$part"
            add(
                LocalBreadcrumbSegment(
                    label = part,
                    rootId = activeRootId,
                    relativePath = accumulated,
                ),
            )
        }
    }

    fun navigateUp(location: LocalFolderNavLocation): LocalFolderNavLocation? {
        val rootId = location.rootId?.takeIf { it.isNotBlank() } ?: return null
        val normalized = location.relativePath.trim('/')
        if (normalized.isEmpty()) {
            return LocalFolderNavLocation(rootId = null, relativePath = "")
        }
        val parentPath = normalized.substringBeforeLast('/', missingDelimiterValue = "")
        return LocalFolderNavLocation(rootId = rootId, relativePath = parentPath)
    }

    fun sortSongs(
        songs: List<Song>,
        mode: LocalDirectorySortOrder,
    ): ImmutableList<Song> = when (mode) {
        LocalDirectorySortOrder.FILE_NAME -> songs.sortedWith(
            compareBy<Song>(
                { effectiveFileName(it).lowercase(Locale.ROOT) },
                { it.discNumber },
                { it.trackNumber ?: Int.MAX_VALUE },
                { it.title.lowercase(Locale.ROOT) },
            ),
        )
        LocalDirectorySortOrder.TRACK_NUMBER -> songs.sortedWith(
            compareBy<Song>(
                { it.discNumber },
                { it.trackNumber ?: Int.MAX_VALUE },
                { effectiveFileName(it).lowercase(Locale.ROOT) },
                { it.title.lowercase(Locale.ROOT) },
            ),
        )
        LocalDirectorySortOrder.TITLE -> songs.sortedWith(
            compareBy<Song>(
                { it.title.lowercase(Locale.ROOT) },
                { it.discNumber },
                { it.trackNumber ?: Int.MAX_VALUE },
                { effectiveFileName(it).lowercase(Locale.ROOT) },
            ),
        )
    }.toImmutableList()

    fun effectiveFileName(song: Song): String {
        val fromField = song.fileName.trim()
        if (fromField.isNotEmpty()) return fromField
        val fromPath = song.path?.substringAfterLast('/')?.trim().orEmpty()
        return fromPath.ifEmpty { song.title }
    }

    fun formatTechSpecSummary(song: Song): String? {
        val codec = song.suffix?.trim()?.uppercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }
        val rate = song.samplingRateHz?.takeIf { it > 0 }?.let { hz ->
            if (hz >= 1_000_000) {
                String.format(Locale.US, "%.1fMHz", hz / 1_000_000.0)
            } else if (hz % 1_000 == 0) {
                "${hz / 1_000}kHz"
            } else {
                String.format(Locale.US, "%.1fkHz", hz / 1_000.0)
            }
        }
        val depth = song.bitDepth?.takeIf { it > 0 }?.let { "${it}-bit" }
        val dr = song.dynamicRangeDr?.takeIf { it > 0 }?.let { "DR$it" }
        return listOfNotNull(codec, rate, depth, dr)
            .takeIf { it.isNotEmpty() }
            ?.joinToString(" · ")
    }

    fun isFilterActive(filter: LibraryTechFilter): Boolean =
        filter.losslessOnly ||
            filter.hiResOnly ||
            !filter.codec.isNullOrBlank() ||
            filter.minSampleRateHz != null ||
            filter.minBitDepth != null ||
            filter.channels != null
}
