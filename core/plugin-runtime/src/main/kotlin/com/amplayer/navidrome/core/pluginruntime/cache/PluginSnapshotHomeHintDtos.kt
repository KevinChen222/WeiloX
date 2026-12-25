package com.amplayer.navidrome.core.pluginruntime.cache

import com.amplayer.navidrome.core.source.PluginHomeSectionDisplayStyle
import com.amplayer.navidrome.core.source.PluginItemType
import com.amplayer.navidrome.core.source.PluginSectionAttribution
import kotlinx.serialization.Serializable

@Serializable
internal data class SnapshotSectionAttributionDto(
    val label: String,
    val title: String,
    val coverArtId: String? = null,
    val targetType: String? = null,
    val targetId: String? = null,
) {
    fun toDomain(): PluginSectionAttribution? {
        val cleanLabel = label.trim().takeIf { it.isNotEmpty() } ?: return null
        val cleanTitle = title.trim().takeIf { it.isNotEmpty() } ?: return null
        val parsedType = PluginItemType.fromWireValue(targetType)
        val cleanTargetId = targetId?.trim()?.takeIf { it.isNotEmpty() }
        return PluginSectionAttribution(
            label = cleanLabel,
            title = cleanTitle,
            coverArtId = coverArtId?.trim()?.takeIf { it.isNotEmpty() },
            targetType = if (cleanTargetId != null) parsedType else null,
            targetId = if (parsedType != null) cleanTargetId else null,
        )
    }
}

internal fun PluginSectionAttribution.toDto(): SnapshotSectionAttributionDto = SnapshotSectionAttributionDto(
    label = label,
    title = title,
    coverArtId = coverArtId,
    targetType = targetType?.wireValue,
    targetId = targetId,
)

internal fun parseSnapshotDisplayStyle(raw: String?): PluginHomeSectionDisplayStyle =
    PluginHomeSectionDisplayStyle.fromWireValue(raw)
