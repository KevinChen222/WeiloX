package com.amplayer.navidrome.ui.album

import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.UiAutomationRegistry
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.theme.AmHardwareShapes
import com.amplayer.navidrome.core.designsystem.theme.AmMotion
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ReleaseDatePrecision
import com.amplayer.navidrome.core.model.ReleaseDateUtils
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.ui.AlbumMetadataFormatter
import com.amplayer.navidrome.ui.artwork.AlbumDetailInkPalette
import com.kyant.capsule.ContinuousRoundedRectangle
import ui.feice.mochi.anim.mochiReduceMotion
import ui.feice.mochi.basic.Text
import ui.feice.mochi.basic.Text as MochiText

private val ExplicitBadgeShape = ContinuousRoundedRectangle(3.dp)

internal object AlbumDetailMetadataHelper {
    private val SCRIPT_OR_STYLE_REGEX = Regex("""<(script|style)\b[^>]*>[\s\S]*?</\1>""", RegexOption.IGNORE_CASE)
    private val HTML_COMMENT_REGEX = Regex("""<!--[\s\S]*?-->""")
    private val BR_TAG_REGEX = Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE)
    private val PARAGRAPH_BOUNDARY_REGEX = Regex("""</p\s*>\s*<p(?:\s+[^<>]*)?>""", RegexOption.IGNORE_CASE)
    private val PARAGRAPH_TAG_REGEX = Regex("""</?p(?:\s+[^<>]*)?>""", RegexOption.IGNORE_CASE)
    private val BLOCK_BREAK_TAG_REGEX = Regex("""</?(?:div|section|article|blockquote|li|ul|ol|h[1-6])(?:\s+[^<>]*)?>""", RegexOption.IGNORE_CASE)
    private val HTML_TAG_REGEX = Regex("""</?[a-zA-Z][a-zA-Z0-9:-]*(?:\s+[^<>]*)?/?>""")
    private val HTML_ENTITY_REGEX = Regex("""&(?:#[xX]([0-9a-fA-F]{1,6})|#([0-9]{1,7})|([a-zA-Z][a-zA-Z0-9]{1,15}));""")
    private val HORIZONTAL_WS_REGEX = Regex("""[ \t\u00A0]+""")
    private val MULTIPLE_NEWLINES_REGEX = Regex("""\n{3,}""")
    private val WHITESPACE_REGEX = Regex("""\s+""")
    private val NAMED_HTML_ENTITIES = mapOf(
        "amp" to "&", "quot" to "\"", "apos" to "'", "lt" to "<", "gt" to ">", "nbsp" to " ",
        "mdash" to "\u2014", "ndash" to "\u2013", "hellip" to "\u2026", "lsquo" to "\u2018",
        "rsquo" to "\u2019", "ldquo" to "\u201C", "rdquo" to "\u201D", "copy" to "\u00A9",
        "reg" to "\u00AE", "trade" to "\u2122",
    )

    fun normalizeAlbumDescriptionHtml(rawDescription: String?): String? {
        if (rawDescription.isNullOrBlank()) return null
        val stripped = rawDescription
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .replace(SCRIPT_OR_STYLE_REGEX, "")
            .replace(HTML_COMMENT_REGEX, "")
            .replace(BR_TAG_REGEX, "\n")
            .replace(PARAGRAPH_BOUNDARY_REGEX, "\n\n")
            .replace(PARAGRAPH_TAG_REGEX, "\n\n")
            .replace(BLOCK_BREAK_TAG_REGEX, "\n")
            .replace(HTML_TAG_REGEX, "")
        val decoded = decodeHtmlEntities(stripped)
        val normalized = decoded.lineSequence()
            .map { line -> line.replace(HORIZONTAL_WS_REGEX, " ").trim() }
            .joinToString("\n")
            .trim()
            .replace(MULTIPLE_NEWLINES_REGEX, "\n\n")
        return normalized.takeIf { it.isNotBlank() }
    }

    private fun decodeHtmlEntities(input: String): String {
        if ('&' !in input) return input
        return HTML_ENTITY_REGEX.replace(input) { m ->
            val hex = m.groupValues[1]
            val dec = m.groupValues[2]
            val named = m.groupValues[3]
            when {
                hex.isNotEmpty() -> decodeNumericEntity(hex.toIntOrNull(16)) ?: m.value
                dec.isNotEmpty() -> decodeNumericEntity(dec.toIntOrNull(10)) ?: m.value
                named.isNotEmpty() -> NAMED_HTML_ENTITIES[named.lowercase()] ?: m.value
                else -> m.value
            }
        }
    }

    private fun decodeNumericEntity(codePoint: Int?): String? {
        if (codePoint == null || !Character.isValidCodePoint(codePoint)) return null
        if (codePoint == 0xA0) return " "
        if (codePoint == 0x09 || codePoint == 0x0A) return codePoint.toChar().toString()
        if (codePoint < 0x20 || codePoint in 0x7F..0x9F) return null
        return String(Character.toChars(codePoint))
    }

    /** Tri-state album Explicit rule: `true` -> show, `false` -> respect clean, `null` -> infer from tracks. */
    fun resolveAlbumExplicit(albumExplicit: Boolean?, songs: List<Song>): Boolean = when (albumExplicit) {
        true -> true
        false -> false
        null -> songs.any { it.isExplicit }
    }

    fun deduplicateRecordLabelAgainstCopyright(recordLabel: String?, copyright: String?): String? {
        val cleanedLabel = recordLabel?.trim()?.replace(WHITESPACE_REGEX, " ")?.takeIf { it.isNotEmpty() } ?: return null
        val cleanedCopyright = AlbumMetadataFormatter.normalizeAlbumCopyright(copyright)
            ?.replace(WHITESPACE_REGEX, " ") ?: return cleanedLabel
        val isContained = if (cleanedLabel.length >= 2) {
            cleanedCopyright.contains(cleanedLabel, ignoreCase = true)
        } else {
            cleanedCopyright.equals(cleanedLabel, ignoreCase = true)
        }
        return if (isContained) null else cleanedLabel
    }

    fun formatPrecisionReleaseDate(album: Album, context: Context? = null): String? {
        val date = ReleaseDateUtils.resolveAlbumDate(album) ?: return null
        return when (date.precision) {
            ReleaseDatePrecision.YEAR_MONTH_DAY -> context?.getString(
                R.string.album_release_date_full, date.year, date.month!!, date.day!!,
            ) ?: date.toIsoString()
            ReleaseDatePrecision.YEAR_MONTH -> context?.getString(
                R.string.album_release_date_year_month, date.year, date.month!!,
            ) ?: date.toIsoString()
            ReleaseDatePrecision.YEAR -> context?.getString(R.string.bm_year_label, date.year) ?: date.toIsoString()
        }
    }

    fun formatPagedAlbumFooterSummary(
        loadedSongCount: Int, albumTotalSongCount: Int, hasMoreSongs: Boolean,
        totalDurationMs: Long, context: Context? = null,
    ): String {
        if (loadedSongCount <= 0) return ""
        if (hasMoreSongs) {
            return if (albumTotalSongCount > loadedSongCount) {
                context?.getString(R.string.album_footer_loaded_of_total, loadedSongCount, albumTotalSongCount)
                    ?: "Loaded $loadedSongCount / $albumTotalSongCount tracks"
            } else {
                context?.getString(R.string.album_footer_loaded_more, loadedSongCount)
                    ?: "Loaded $loadedSongCount+ tracks"
            }
        }
        return AlbumMetadataFormatter.formatAlbumFooterSummary(loadedSongCount, totalDurationMs, context)
    }

    data class AlbumReleaseDetails(
        val recordLabel: String? = null, val catalogNumber: String? = null, val releaseVersion: String? = null,
        val originalReleaseDate: String? = null, val musicBrainzId: String? = null,
        val dynamicRangeDr: Int? = null, val dynamicRangeSource: String? = null,
        val genres: List<String> = emptyList(), val releaseTypes: List<String> = emptyList(),
        val isCompilation: Boolean = false,
    ) {
        val hasAny: Boolean
            get() = recordLabel != null || catalogNumber != null || releaseVersion != null ||
                originalReleaseDate != null || musicBrainzId != null || dynamicRangeDr != null ||
                genres.size > 1 || releaseTypes.isNotEmpty() || isCompilation
    }

    fun resolveAlbumReleaseDetails(
        album: Album, songs: List<Song>,
        normalizedCopyright: String? = AlbumMetadataFormatter.normalizeAlbumCopyright(album.copyright),
    ): AlbumReleaseDetails {
        val audiophile = AlbumMetadataFormatter.resolveAudiophileMetadata(album, songs)
        val dedupedLabel = deduplicateRecordLabelAgainstCopyright(audiophile.recordLabel, normalizedCopyright)
        val formattedOriginalDate = audiophile.originalReleaseDate?.let { ReleaseDateUtils.formatDisplayLabel(it) ?: it }
        val allGenres = AlbumMetadataFormatter.resolveDisplayGenres(album.genres, songs.flatMap { it.genres }, maxGenres = 12)
        val releaseTypes = album.releaseTypes.mapNotNull { it.trim().takeIf(String::isNotEmpty) }.distinctBy { it.lowercase() }
        return AlbumReleaseDetails(
            recordLabel = dedupedLabel, catalogNumber = audiophile.catalogNumber, releaseVersion = audiophile.releaseVersion,
            originalReleaseDate = formattedOriginalDate, musicBrainzId = audiophile.musicBrainzId,
            dynamicRangeDr = audiophile.dynamicRangeDr, dynamicRangeSource = audiophile.dynamicRangeSource,
            genres = allGenres, releaseTypes = releaseTypes, isCompilation = album.isCompilation,
        )
    }

    fun buildAlbumDetailInspectionMetadataProperties(
        album: Album?,
        songs: List<Song>,
        hasMoreSongs: Boolean,
        isLoadingMoreSongs: Boolean,
        registry: UiAutomationRegistry?,
    ): Map<String, String> {
        val descTarget = registry?.findTargetsById("library.album.detail.description")?.firstOrNull()
        val metaTarget = registry?.findTargetsById("library.album.detail.metadata")?.firstOrNull()
        val copyrightTarget = registry?.findTargetsById("library.album.detail.copyright")?.firstOrNull()
        val releaseInfoTarget = registry?.findTargetsById("library.album.detail.release_info")?.firstOrNull()
        if (album == null && songs.isEmpty() && descTarget == null && metaTarget == null && copyrightTarget == null && releaseInfoTarget == null) {
            return emptyMap()
        }
        val normalizedDesc = AlbumMetadataFormatter.normalizeAlbumDescription(album?.description)
        val normalizedCopyright = AlbumMetadataFormatter.normalizeAlbumCopyright(album?.copyright)
        val releaseDetails = album?.let { resolveAlbumReleaseDetails(it, songs, normalizedCopyright) }
        val qualityLabels = AlbumMetadataFormatter.resolveAlbumQualityBadges(songs, album = album)
            .mapNotNull { AlbumMetadataFormatter.resolveQualityLabel(it) }
        val genreLabel = AlbumMetadataFormatter.formatDisplayGenres(
            album?.genres.orEmpty(), songs.flatMap { it.genres }, AlbumMetadataFormatter.resolveAlbumHeaderMaxGenres(qualityLabels.size),
        )
        val releaseDateIso = album?.let { ReleaseDateUtils.resolveAlbumDate(it)?.toIsoString() }.orEmpty()
        val resolvedYear = (album?.year?.takeIf { it > 0 } ?: album?.let { ReleaseDateUtils.extractYear(it.originalReleaseDate) })?.toString().orEmpty()
        val totalKnown = album?.songCount?.takeIf { it > 0 }
        val explicitTrackCount = songs.count { it.isExplicit }
        return linkedMapOf(
            "hasDescription" to (normalizedDesc != null || descTarget != null).toString(),
            "descriptionExpanded" to (descTarget?.selected == true).toString(),
            "albumExplicitRaw" to (album?.isExplicit?.toString() ?: "null"),
            "albumExplicitEffective" to resolveAlbumExplicit(album?.isExplicit, songs).toString(),
            "explicitTrackCount" to explicitTrackCount.toString(),
            "hasExplicitTracks" to (explicitTrackCount > 0).toString(),
            "metadataGenre" to genreLabel.orEmpty(),
            "metadataYear" to resolvedYear,
            "metadataReleaseDate" to releaseDateIso,
            "metadataQualityBadges" to qualityLabels.joinToString(","),
            "metadataText" to (metaTarget?.label ?: listOfNotNull(genreLabel, resolvedYear.takeIf { it.isNotEmpty() }, qualityLabels.takeIf { it.isNotEmpty() }?.joinToString(" · ")).joinToString(" · ")),
            "hasCopyright" to (normalizedCopyright != null || copyrightTarget != null).toString(),
            "copyrightExpanded" to (copyrightTarget?.selected == true).toString(),
            "hasRecordLabel" to (releaseDetails?.recordLabel != null).toString(),
            "recordLabel" to releaseDetails?.recordLabel.orEmpty(),
            "hasReleaseDetails" to ((releaseDetails?.hasAny == true) || releaseInfoTarget != null).toString(),
            "releaseDetailsExpanded" to (releaseInfoTarget?.selected == true).toString(),
            "loadedTrackCount" to songs.size.toString(),
            "totalTrackCount" to (totalKnown?.toString() ?: if (hasMoreSongs) "unknown" else songs.size.toString()),
            "hasKnownTotalTrackCount" to (totalKnown != null || !hasMoreSongs).toString(),
            "hasMoreSongs" to hasMoreSongs.toString(),
            "isLoadingMoreSongs" to isLoadingMoreSongs.toString(),
        )
    }
}

@Immutable
internal data class AlbumExplicitBadgeColors(val containerColor: Color, val contentColor: Color) {
    companion object {
        fun fromInkPalette(inkPalette: AlbumDetailInkPalette): AlbumExplicitBadgeColors =
            fromPrimaryInk(inkPalette.primaryInk)

        fun fromPrimaryInk(primaryInk: Color): AlbumExplicitBadgeColors = AlbumExplicitBadgeColors(
            containerColor = primaryInk.copy(alpha = 0.18f),
            contentColor = primaryInk.copy(alpha = 0.90f),
        )
    }
}

@Composable
internal fun AlbumExplicitBadge(
    colors: AlbumExplicitBadgeColors, contentDescription: String, size: Dp,
    fontSize: TextUnit, testTag: String, modifier: Modifier = Modifier,
) {
    val label = stringResource(R.string.home_explicit_badge_label)
    val badgeStyle = remember(colors.contentColor, fontSize) {
        TextStyle(fontSize = fontSize, lineHeight = fontSize, fontWeight = FontWeight.Bold, color = colors.contentColor)
    }
    Box(
        modifier = modifier.size(size).clip(ExplicitBadgeShape).background(colors.containerColor, ExplicitBadgeShape)
            .testTag(testTag).semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center,
    ) {
        BasicText(text = label, style = badgeStyle, maxLines = 1)
    }
}

@Composable
internal fun AlbumTitleWithExplicitBadge(
    title: String, isExplicit: Boolean, inkPalette: AlbumDetailInkPalette, modifier: Modifier = Modifier,
) {
    val titleStyle = AmTheme.typography.title2.copy(
        fontSize = 23.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold,
        letterSpacing = (-0.3).sp, textAlign = TextAlign.Center,
    )
    if (!isExplicit) {
        MochiText(
            text = title, style = titleStyle, color = inkPalette.primaryInk,
            maxLines = 2, overflow = TextOverflow.Ellipsis, minFontScale = 0.85f, modifier = modifier,
        )
        return
    }
    val badgeColors = remember(inkPalette.primaryInk) { AlbumExplicitBadgeColors.fromInkPalette(inkPalette) }
    Row(modifier = modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        MochiText(
            text = title, style = titleStyle, color = inkPalette.primaryInk,
            maxLines = 2, overflow = TextOverflow.Ellipsis, minFontScale = 0.85f,
            modifier = Modifier.weight(1f, fill = false),
        )
        Spacer(modifier = Modifier.width(6.dp))
        AlbumExplicitBadge(
            colors = badgeColors, contentDescription = stringResource(R.string.album_explicit_badge_a11y),
            size = 16.dp, fontSize = 9.5.sp, testTag = "album_detail_explicit_badge",
        )
    }
}

@Composable
internal fun AlbumTrackTitleWithExplicitBadge(
    title: String, songId: String, isExplicit: Boolean, isCurrent: Boolean,
    primaryColor: Color, modifier: Modifier = Modifier,
) {
    val titleStyle = AmTheme.typography.body.copy(
        fontSize = 16.sp,
        fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
    )
    if (!isExplicit) {
        Text(text = title, style = titleStyle, color = primaryColor, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = modifier)
        return
    }
    val badgeColors = remember(primaryColor) { AlbumExplicitBadgeColors.fromPrimaryInk(primaryColor) }
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = title, style = titleStyle, color = primaryColor, maxLines = 1,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false),
        )
        Spacer(modifier = Modifier.width(5.dp))
        AlbumExplicitBadge(
            colors = badgeColors, contentDescription = stringResource(R.string.track_explicit_badge_a11y),
            size = 14.dp, fontSize = 8.5.sp, testTag = "track_row_explicit_$songId",
        )
    }
}

@Composable
internal fun AlbumCopyrightBlock(
    copyright: String,
    textColor: Color,
    actionColor: Color,
    modifier: Modifier = Modifier,
) {
    var expanded by remember(copyright) { mutableStateOf(false) }
    var hasOverflow by remember(copyright) { mutableStateOf(false) }
    val canToggle = hasOverflow || expanded
    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("album_detail_copyright")
            .automationTarget(
                id = "library.album.detail.copyright", type = AutomationTargetType.SECTION,
                label = copyright.take(120), selected = expanded,
                value = if (expanded) "expanded" else "collapsed",
                interactive = canToggle, onClick = if (canToggle) { { expanded = !expanded } } else null,
            )
            .clickable(enabled = canToggle, interactionSource = remember { MutableInteractionSource() }, indication = null) {
                expanded = !expanded
            },
    ) {
        BasicText(
            text = copyright,
            style = AmTheme.typography.caption1.copy(fontSize = 12.sp, lineHeight = 16.5.sp, color = textColor),
            maxLines = if (expanded) Int.MAX_VALUE else 4,
            overflow = TextOverflow.Ellipsis,
            onTextLayout = { if (!expanded) hasOverflow = it.hasVisualOverflow },
            modifier = Modifier.fillMaxWidth(),
        )
        if (canToggle) {
            Text(
                text = stringResource(if (expanded) R.string.bm_collapse else R.string.bm_more),
                style = AmTheme.typography.caption1.copy(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.SemiBold),
                color = actionColor,
                modifier = Modifier.padding(top = 2.dp).testTag("album_detail_copyright_toggle"),
            )
        }
    }
}

@Composable
internal fun AlbumReleaseDetailsBlock(
    details: AlbumDetailMetadataHelper.AlbumReleaseDetails,
    badgeFill: Color,
    primaryInk: Color,
    secondaryInk: Color,
    modifier: Modifier = Modifier,
) {
    if (!details.hasAny) return
    var expanded by remember(details) { mutableStateOf(false) }
    val reduceMotion = mochiReduceMotion()
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = if (reduceMotion) snap() else AmMotion.Settle,
        label = "album_release_details_chevron",
    )
    val title = stringResource(R.string.album_meta_release_details_title)
    val toggleA11y = stringResource(
        if (expanded) R.string.album_meta_release_details_collapse_a11y else R.string.album_meta_release_details_expand_a11y,
    )
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 36.dp)
                .testTag("album_detail_release_info")
                .automationTarget(
                    id = "library.album.detail.release_info", type = AutomationTargetType.BUTTON,
                    label = title, selected = expanded, value = if (expanded) "expanded" else "collapsed",
                    onClick = { expanded = !expanded },
                )
                .semantics { contentDescription = toggleA11y }
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, role = Role.Button) {
                    expanded = !expanded
                },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = title,
                style = AmTheme.typography.caption1.copy(fontSize = 12.5.sp, lineHeight = 16.sp, fontWeight = FontWeight.SemiBold),
                color = secondaryInk,
            )
            Image(
                painter = rememberVectorPainter(WeiloMochiIcons.chevronDown()),
                contentDescription = null,
                colorFilter = ColorFilter.tint(secondaryInk),
                modifier = Modifier.size(13.dp).graphicsLayer { rotationZ = chevronRotation },
            )
        }
        AnimatedVisibility(
            visible = expanded,
            enter = if (reduceMotion) EnterTransition.None else fadeIn(AmMotion.Fade) + expandVertically(expandFrom = Alignment.Top),
            exit = if (reduceMotion) ExitTransition.None else fadeOut(AmMotion.FadeOut) + shrinkVertically(shrinkTowards = Alignment.Top),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp).testTag("album_detail_audiophile_meta"),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                details.dynamicRangeDr?.let { dr ->
                    Text(
                        text = stringResource(R.string.album_meta_dr_badge, dr),
                        style = AmTheme.typography.badgeMicro.tabularNumbers.copy(fontWeight = FontWeight.SemiBold),
                        color = primaryInk,
                        modifier = Modifier
                            .padding(bottom = 3.dp)
                            .clip(AmHardwareShapes.Capsule)
                            .background(badgeFill, AmHardwareShapes.Capsule)
                            .padding(horizontal = 8.dp, vertical = 3.dp)
                            .testTag("album_detail_dr_badge"),
                    )
                }
                val entries = buildList {
                    details.recordLabel?.let { add(stringResource(R.string.album_meta_label) to it) }
                    details.releaseVersion?.let { add(stringResource(R.string.album_meta_edition) to it) }
                    details.catalogNumber?.let { add(stringResource(R.string.album_meta_catalog) to it) }
                    details.originalReleaseDate?.let { add(stringResource(R.string.album_meta_original_date) to it) }
                    if (details.genres.size > 1) {
                        add(stringResource(R.string.album_meta_genres) to details.genres.joinToString(AlbumMetadataFormatter.GENRE_JOIN_SEPARATOR))
                    }
                    val typeValues = buildList {
                        addAll(details.releaseTypes)
                        if (details.isCompilation && details.releaseTypes.none { it.equals("compilation", ignoreCase = true) }) {
                            add(stringResource(R.string.album_meta_compilation))
                        }
                    }
                    if (typeValues.isNotEmpty()) {
                        add(stringResource(R.string.album_meta_release_type) to typeValues.joinToString(AlbumMetadataFormatter.METADATA_DOT_SEPARATOR))
                    }
                    details.musicBrainzId?.let { add(stringResource(R.string.album_meta_mbid) to it) }
                }
                entries.forEach { (label, value) ->
                    Text(
                        text = "$label · $value",
                        style = AmTheme.typography.caption1.tabularNumbers.copy(fontSize = 12.sp, lineHeight = 16.sp),
                        color = secondaryInk,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(modifier = Modifier.height(2.dp))
            }
        }
    }
}
