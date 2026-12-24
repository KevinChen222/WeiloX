package com.amplayer.navidrome.core.pluginruntime.adapter

import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.ArtistBiographySanitizer
import com.amplayer.navidrome.core.model.ReleaseDateUtils
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.pluginruntime.pkg.PluginCodeBundle
import com.amplayer.navidrome.core.source.PluginArtistActionCapabilities
import com.amplayer.navidrome.core.source.PluginArtistFollowCapability
import com.amplayer.navidrome.core.source.PluginArtistHeroImage
import com.amplayer.navidrome.core.source.PluginArtistInfo
import com.amplayer.navidrome.core.source.PluginArtistPaginationMode
import com.amplayer.navidrome.core.source.PluginArtistSectionKind
import com.amplayer.navidrome.core.source.PluginArtistSectionPage
import com.amplayer.navidrome.core.source.PluginArtistSectionSpec
import com.amplayer.navidrome.core.source.PluginArtistSectionsResult
import com.amplayer.navidrome.core.source.PluginItemType
import com.amplayer.navidrome.core.source.PluginNormalizedPoint
import com.amplayer.navidrome.core.source.PluginNormalizedRect
import com.amplayer.navidrome.core.source.PluginShelfItem
import java.util.Locale
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.contentOrNull

/**
 * Executes and parses extended artist profile (`getArtistInfo`) and declarative artist-page
 * section hooks (`getArtistSections`, `getArtistSectionItems`), skipping unknown item types and
 * malformed optional fields safely without throwing.
 */
internal class PluginArtistExtensionDelegate(
    private val invoker: PluginMethodInvoker,
    private val mapper: PluginEntityMapper,
    private val payloadCodec: PluginPayloadCodec,
) {
    suspend fun getArtistInfo(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        artist: Artist,
        codeBundle: PluginCodeBundle? = null,
    ): PluginArtistInfo? {
        val raw = invoker.callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = PluginHookRegistry.GET_ARTIST_INFO,
            args = buildJsonArray { add(payloadCodec.restoreArtistPayload(artist)) },
            codeBundle = codeBundle,
        )
        val obj = raw as? JsonObject ?: return null
        val nestedArtistObj = (obj["artistItem"] as? JsonObject) ?: (obj["artist"] as? JsonObject)
        val avatarUrl = PluginPayloadCodec.normalizeHttpUrl(obj.str("avatar"))
            ?: PluginPayloadCodec.normalizeHttpUrl(obj.str("portraitUrl"))
            ?: PluginPayloadCodec.normalizeHttpUrl(obj.str("artwork"))
            ?: PluginPayloadCodec.normalizeHttpUrl(obj.str("picUrl"))
            ?: nestedArtistObj?.let(mapper::extractArtistArtwork)
        val rawBirthDate = obj.str("birthDate")?.trim()?.takeIf { it.isNotEmpty() }
        val info = PluginArtistInfo(
            biography = (obj.str("biography") ?: obj.str("bio"))?.let(ArtistBiographySanitizer::sanitize),
            similarArtists = (obj["similarArtists"] as? JsonArray)
                ?.mapNotNull { (it as? JsonObject)?.let { item -> mapper.mapArtist(serverId, item) } }
                ?.distinctBy { it.id }
                .orEmpty()
                .toImmutableList(),
            musicBrainzId = obj.str("musicBrainzId")?.trim()?.takeIf { it.isNotEmpty() },
            externalUrl = PluginShareUrlExtractor.normalizeValidHttpShareUrl(obj.str("externalUrl") ?: obj.str("lastFmUrl")),
            avatarUrl = avatarUrl,
            heroImages = parseHeroImages(obj),
            aliases = parseStringList(obj["aliases"] ?: obj["aliasNames"]),
            region = obj.str("region")?.trim()?.takeIf { it.isNotEmpty() },
            genres = parseStringList(obj["genres"] ?: obj["genre"]),
            origin = obj.str("origin")?.trim()?.takeIf { it.isNotEmpty() },
            birthDate = rawBirthDate?.let { ReleaseDateUtils.normalize(it) ?: it },
            latestRelease = (obj["latestRelease"] as? JsonObject)?.let { mapper.mapAlbum(serverId, it) },
            featuredRelease = (obj["featuredRelease"] as? JsonObject)?.let { mapper.mapAlbum(serverId, it) },
            topSongs = (obj["topSongs"] as? JsonArray)
                ?.mapNotNull { (it as? JsonObject)?.let { songObj -> mapper.mapSong(serverId, songObj) } }
                ?.distinctBy { it.id }
                .orEmpty()
                .toImmutableList(),
            actions = parseActionCapabilities(obj["actions"] as? JsonObject),
        )
        return info.takeUnless { it.isEmpty }
    }

    suspend fun getArtistSections(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        artist: Artist,
        codeBundle: PluginCodeBundle? = null,
    ): PluginArtistSectionsResult? {
        val raw = invoker.callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = PluginHookRegistry.GET_ARTIST_SECTIONS,
            args = buildJsonArray { add(payloadCodec.restoreArtistPayload(artist)) },
            codeBundle = codeBundle,
        )
        val obj = raw as? JsonObject
        val rawSections = when (raw) {
            is JsonArray -> raw
            is JsonObject -> (raw["sections"] as? JsonArray) ?: (raw["data"] as? JsonArray)
            else -> return null
        }
        return PluginArtistSectionsResult(
            sections = parseSectionSpecs(serverId, rawSections),
            latestRelease = (obj?.get("latestRelease") as? JsonObject)?.let { mapper.mapAlbum(serverId, it) },
            featuredRelease = (obj?.get("featuredRelease") as? JsonObject)?.let { mapper.mapAlbum(serverId, it) },
            heroImages = obj?.let(::parseHeroImages) ?: persistentListOf(),
        )
    }

    suspend fun getArtistSectionItems(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        artist: Artist,
        sectionId: String,
        itemType: PluginItemType = PluginItemType.SONG,
        page: Int = 1,
        cursor: String? = null,
        codeBundle: PluginCodeBundle? = null,
    ): PluginArtistSectionPage {
        val cleanCursor = cursor?.trim()?.takeIf { it.isNotEmpty() }
        val safePage = page.coerceAtLeast(1)
        val raw = invoker.callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = PluginHookRegistry.GET_ARTIST_SECTION_ITEMS,
            args = buildJsonArray {
                add(payloadCodec.restoreArtistPayload(artist))
                add(JsonPrimitive(sectionId))
                add(if (cleanCursor != null) JsonPrimitive(cleanCursor) else JsonPrimitive(safePage))
            },
            codeBundle = codeBundle,
        )
        val obj = raw as? JsonObject
        val rawDeclaredItemType = obj?.str("itemType") ?: obj?.str("type")
        val resolvedItemType = if (rawDeclaredItemType != null) {
            PluginItemType.fromWireValue(rawDeclaredItemType)
                ?: return PluginArtistSectionPage(
                    sectionId = sectionId,
                    itemType = itemType,
                    page = if (cleanCursor == null) safePage else null,
                    isEnd = true,
                )
        } else {
            itemType
        }
        val itemsArr = when (raw) {
            is JsonArray -> raw
            is JsonObject -> (raw["items"] as? JsonArray) ?: (raw["data"] as? JsonArray) ?: (raw["musicList"] as? JsonArray)
            else -> null
        }
        val mappedItems = mapShelfItems(serverId, itemsArr, resolvedItemType)
        val nextCursor = obj?.str("nextCursor")?.trim()?.takeIf { it.isNotEmpty() }
        val declaredNextPage = obj?.int("nextPage")?.takeIf { it >= 1 }
        val declaredIsEnd = obj?.bool("isEnd")
        val declaredHasMore = obj?.bool("hasMore")
        val baseIsEnd = declaredIsEnd ?: declaredHasMore?.let { !it } ?: (nextCursor == null && declaredNextPage == null)
        val effectiveIsEnd = baseIsEnd || mappedItems.isEmpty()
        val effectiveNextCursor = if (effectiveIsEnd) null else nextCursor
        val effectiveNextPage = if (effectiveIsEnd || cleanCursor != null || effectiveNextCursor != null) {
            null
        } else {
            declaredNextPage ?: (safePage + 1)
        }
        return PluginArtistSectionPage(
            sectionId = sectionId,
            itemType = resolvedItemType,
            items = mappedItems,
            page = if (cleanCursor == null) safePage else null,
            nextPage = effectiveNextPage,
            nextCursor = effectiveNextCursor,
            isEnd = effectiveIsEnd,
        )
    }

    private fun parseSectionSpecs(serverId: ServerId, rawSections: JsonArray?): ImmutableList<PluginArtistSectionSpec> {
        if (rawSections == null || rawSections.isEmpty()) return persistentListOf()
        val seenIds = HashSet<String>(rawSections.size)
        val out = ArrayList<PluginArtistSectionSpec>(rawSections.size)
        for (elem in rawSections) {
            val secObj = elem as? JsonObject ?: continue
            val id = secObj.str("id")?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            if (!seenIds.add(id)) continue
            val title = secObj.str("title")?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            val itemType = PluginItemType.fromWireValue(secObj.str("itemType") ?: secObj.str("type")) ?: continue
            val items = mapShelfItems(serverId, (secObj["items"] as? JsonArray) ?: (secObj["data"] as? JsonArray), itemType)
            val nextCursor = secObj.str("nextCursor")?.trim()?.takeIf { it.isNotEmpty() }
            val declaredNextPage = secObj.int("nextPage")?.takeIf { it >= 1 }
            val declaredMode = secObj.str("paginationMode")?.trim()?.lowercase(Locale.ROOT)
            val paginationMode = when {
                declaredMode == "cursor" -> PluginArtistPaginationMode.CURSOR
                declaredMode == "page" -> PluginArtistPaginationMode.PAGE
                nextCursor != null -> PluginArtistPaginationMode.CURSOR
                else -> PluginArtistPaginationMode.PAGE
            }
            val declaredIsEnd = secObj.bool("isEnd")
            val declaredHasMore = secObj.bool("hasMore")
            val hasMore = declaredHasMore ?: declaredIsEnd?.let { !it } ?: (nextCursor != null || declaredNextPage != null)
            val isEnd = declaredIsEnd ?: declaredHasMore?.let { !it } ?: !hasMore
            if (items.isEmpty() && isEnd) continue
            out.add(
                PluginArtistSectionSpec(
                    id = id,
                    kind = PluginArtistSectionKind.fromWireValue(secObj.str("kind")),
                    title = title,
                    subtitle = secObj.str("subtitle")?.trim()?.takeIf { it.isNotEmpty() },
                    itemType = itemType,
                    items = items,
                    isEnd = isEnd,
                    hasMore = hasMore && !isEnd,
                    paginationMode = paginationMode,
                    nextPage = if (isEnd || paginationMode == PluginArtistPaginationMode.CURSOR) null else (declaredNextPage ?: 2),
                    nextCursor = if (isEnd) null else nextCursor,
                ),
            )
            if (out.size >= MAX_ARTIST_SECTIONS) break
        }
        return out.toImmutableList()
    }

    private fun mapShelfItems(serverId: ServerId, itemsArr: JsonArray?, defaultType: PluginItemType): ImmutableList<PluginShelfItem> {
        if (itemsArr == null || itemsArr.isEmpty()) return persistentListOf()
        val seenKeys = HashSet<String>(itemsArr.size)
        val out = ArrayList<PluginShelfItem>(itemsArr.size)
        for (elem in itemsArr) {
            val itemObj = elem as? JsonObject ?: continue
            val explicitTypeRaw = itemObj.str("itemType") ?: itemObj.str("type")
            val resolvedType = if (explicitTypeRaw != null) PluginItemType.fromWireValue(explicitTypeRaw) ?: continue else defaultType
            val mapped = mapSingleShelfItem(serverId, itemObj, resolvedType) ?: continue
            if (seenKeys.add(shelfItemStableKey(mapped))) out.add(mapped)
        }
        return out.toImmutableList()
    }

    private fun mapSingleShelfItem(serverId: ServerId, itemObj: JsonObject, itemType: PluginItemType): PluginShelfItem? {
        val eyebrow = itemObj.str("eyebrow")?.trim()?.takeIf { it.isNotEmpty() }
        val subtitleOverride = itemObj.str("subtitleOverride")?.trim()?.takeIf { it.isNotEmpty() }
        return when (itemType) {
            PluginItemType.SONG -> mapper.mapSong(serverId, itemObj)?.let { s ->
                PluginShelfItem.SongItem(s, eyebrow, subtitleOverride ?: s.displayArtist.takeIf { it.isNotBlank() })
            }
            PluginItemType.ALBUM -> mapper.mapAlbum(serverId, itemObj)?.let { a -> PluginShelfItem.AlbumItem(a, eyebrow) }
            PluginItemType.ARTIST -> mapper.mapArtist(serverId, itemObj)?.let { ar -> PluginShelfItem.ArtistItem(ar, eyebrow, subtitleOverride) }
            PluginItemType.PLAYLIST -> mapper.mapPlaylist(serverId, itemObj)?.let { p ->
                PluginShelfItem.PlaylistItem(p, eyebrow, subtitleOverride ?: p.comment?.takeIf { it.isNotBlank() } ?: p.owner?.takeIf { it.isNotBlank() })
            }
            PluginItemType.PODCAST -> mapper.mapPodcast(serverId, itemObj)?.let { pod ->
                PluginShelfItem.PodcastItem(pod, eyebrow, subtitleOverride ?: pod.host.takeIf { it.isNotBlank() } ?: pod.category.takeIf { it.isNotBlank() })
            }
            PluginItemType.PODCAST_EPISODE -> mapper.mapPodcastEpisode(serverId, itemObj)?.let { ep ->
                PluginShelfItem.SongItem(ep, eyebrow, subtitleOverride ?: ep.albumTitle?.takeIf { it.isNotBlank() } ?: ep.displayArtist.takeIf { it.isNotBlank() })
            }
        }
    }

    private fun parseHeroImages(obj: JsonObject): ImmutableList<PluginArtistHeroImage> {
        val out = ArrayList<PluginArtistHeroImage>()
        val seenUrls = HashSet<String>()
        fun add(elem: JsonElement?) {
            val parsed = parseHeroImageElement(elem) ?: return
            if (seenUrls.add(parsed.url)) out.add(parsed)
        }
        (obj["heroImages"] as? JsonArray)?.forEach(::add)
        obj["heroImage"]?.let(::add)
        return out.toImmutableList()
    }

    private fun parseHeroImageElement(elem: JsonElement?): PluginArtistHeroImage? = when (elem) {
        is JsonPrimitive -> if (elem.isString) {
            PluginPayloadCodec.normalizeHttpUrl(elem.contentOrNull)?.let { PluginArtistHeroImage(url = it) }
        } else {
            null
        }
        is JsonObject -> {
            val url = PluginPayloadCodec.normalizeHttpUrl(
                elem.str("url") ?: elem.str("imageUrl") ?: elem.str("artwork") ?: elem.str("src"),
            ) ?: return null
            PluginArtistHeroImage(
                url = url,
                width = elem.int("width")?.takeIf { it > 0 },
                height = elem.int("height")?.takeIf { it > 0 },
                aspectRatio = elem.double("aspectRatio")?.toFloat()?.takeIf { it.isFinite() && it > 0f },
                focalPoint = parseNormalizedPoint(elem["focalPoint"] as? JsonObject),
                safeBox = parseNormalizedRect(elem["safeBox"] as? JsonObject),
            )
        }
        else -> null
    }

    private fun parseNormalizedPoint(obj: JsonObject?): PluginNormalizedPoint? {
        val x = obj?.double("x")?.toFloat() ?: return null
        val y = obj.double("y")?.toFloat() ?: return null
        return if (x.isFinite() && y.isFinite() && x in 0f..1f && y in 0f..1f) PluginNormalizedPoint(x, y) else null
    }

    private fun parseNormalizedRect(obj: JsonObject?): PluginNormalizedRect? {
        if (obj == null) return null
        val left = (obj.double("left") ?: obj.double("x"))?.toFloat() ?: return null
        val top = (obj.double("top") ?: obj.double("y"))?.toFloat() ?: return null
        val right = (obj.double("right") ?: obj.double("width")?.let { left + it })?.toFloat() ?: return null
        val bottom = (obj.double("bottom") ?: obj.double("height")?.let { top + it })?.toFloat() ?: return null
        val valid = left.isFinite() && top.isFinite() && right.isFinite() && bottom.isFinite() &&
            left in 0f..1f && top in 0f..1f && right in 0f..1f && bottom in 0f..1f && left < right && top < bottom
        return if (valid) PluginNormalizedRect(left, top, right, bottom) else null
    }

    private fun parseActionCapabilities(obj: JsonObject?): PluginArtistActionCapabilities? {
        if (obj == null) return null
        val canPlay = obj.bool("canPlay")
        val canShare = obj.bool("canShare")
        val followCapability = PluginArtistFollowCapability.fromWireValue(obj.str("followCapability") ?: obj.str("followMode"))
            ?: when (obj.bool("canFollow")) {
                true -> PluginArtistFollowCapability.READ_WRITE
                false -> PluginArtistFollowCapability.NONE
                null -> PluginArtistFollowCapability.UNSPECIFIED
            }
        val isFollowed = obj.bool("isFollowed") ?: obj.bool("followed")
        val requiresAuthToFollow = obj.bool("requiresAuthToFollow") ?: false
        val empty = canPlay == null && canShare == null &&
            followCapability == PluginArtistFollowCapability.UNSPECIFIED && isFollowed == null && !requiresAuthToFollow
        return if (empty) null else PluginArtistActionCapabilities(canPlay, canShare, followCapability, isFollowed, requiresAuthToFollow)
    }

    private fun parseStringList(element: JsonElement?): ImmutableList<String> {
        val raw = when (element) {
            is JsonArray -> element.mapNotNull { (it as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.contentOrNull }
            is JsonPrimitive -> if (element.isString) listOfNotNull(element.contentOrNull) else emptyList()
            else -> emptyList()
        }
        return raw.mapNotNull { it.trim().takeIf(String::isNotEmpty) }.distinct().toImmutableList()
    }

    private fun shelfItemStableKey(item: PluginShelfItem): String = when (item) {
        is PluginShelfItem.SongItem -> "song:${item.song.id}"
        is PluginShelfItem.AlbumItem -> "album:${item.album.id}"
        is PluginShelfItem.ArtistItem -> "artist:${item.artist.id}"
        is PluginShelfItem.PlaylistItem -> "playlist:${item.playlist.id}"
        is PluginShelfItem.PodcastItem -> "podcast:${item.podcast.id}"
    }

    private companion object {
        const val MAX_ARTIST_SECTIONS: Int = 24
    }
}
