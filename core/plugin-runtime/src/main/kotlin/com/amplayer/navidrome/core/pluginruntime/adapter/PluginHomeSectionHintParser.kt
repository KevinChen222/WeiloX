package com.amplayer.navidrome.core.pluginruntime.adapter

import com.amplayer.navidrome.core.source.PluginHomeSectionDisplayStyle
import com.amplayer.navidrome.core.source.PluginItemType
import com.amplayer.navidrome.core.source.PluginSectionAttribution
import kotlinx.serialization.json.JsonObject

/**
 * Defensive parser for optional Home shelf presentation hints returned by plugin `getHomeSections()`.
 *
 * Unknown or malformed hint fields degrade silently so existing plugins require zero updates.
 */
internal object PluginHomeSectionHintParser {

    fun parseDisplayStyle(sectionObj: JsonObject): PluginHomeSectionDisplayStyle {
        val raw = sectionObj.str("displayStyle")
            ?: sectionObj.str("cardStyle")
            ?: sectionObj.str("layout")
        return PluginHomeSectionDisplayStyle.fromWireValue(raw)
    }

    fun parseAttribution(
        sectionObj: JsonObject,
        allowOpaqueCoverArtId: Boolean,
    ): PluginSectionAttribution? {
        val attrObj = sectionObj["attribution"] as? JsonObject ?: return null
        val label = (attrObj.str("label") ?: attrObj.str("eyebrow"))
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: return null
        val title = (attrObj.str("title") ?: attrObj.str("name"))
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: return null
        val coverArtId = PluginEntityRichMetadataMapper.resolveMediaCoverArtId(
            raw = attrObj,
            allowOpaqueCoverArtId = allowOpaqueCoverArtId,
        )
        val rawTargetType = attrObj.str("targetType") ?: attrObj.str("itemType") ?: attrObj.str("type")
        val targetType = PluginItemType.fromWireValue(rawTargetType)
        val targetId = (attrObj.str("targetId") ?: attrObj.str("id"))
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
        return PluginSectionAttribution(
            label = label,
            title = title,
            coverArtId = coverArtId,
            targetType = if (targetId != null) targetType else null,
            targetId = if (targetType != null) targetId else null,
        )
    }

    fun parseSeeAllTargetId(sectionObj: JsonObject): String? =
        (sectionObj.str("seeAllTargetId") ?: sectionObj.str("librarySectionId"))
            ?.trim()
            ?.takeIf { it.isNotEmpty() }

    fun parseHasMore(sectionObj: JsonObject, seeAllTargetId: String?): Boolean =
        sectionObj.bool("hasMore") ?: (seeAllTargetId != null)

    fun parseItemExplicit(itemObj: JsonObject, fallback: Boolean = false): Boolean =
        PluginAlbumMetadataParser.parseExplicitTriState(itemObj) ?: fallback
}
