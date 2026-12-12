package com.amplayer.navidrome.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIconSpec
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.rememberWeiloMochiIcon
import com.amplayer.navidrome.core.source.PluginLibrarySectionSpec

/**
 * Complete mapping from all 17 curated [PluginLibrarySectionSpec.ALLOWED_ICON_TOKENS] to verified
 * `mochi-icons` (Ionicons 8.1.0) descriptors, plus podcast and skip-back / skip-forward icons for
 * Library and Now Playing surfaces.
 */
internal object PluginAndPodcastIcons {
    val Cloud: WeiloMochiIconSpec = WeiloMochiIconSpec("cloud")
    val Radio: WeiloMochiIconSpec = WeiloMochiIconSpec("radio")
    val Podcast: WeiloMochiIconSpec = Radio
    val Mic: WeiloMochiIconSpec = WeiloMochiIconSpec("mic")
    val Headset: WeiloMochiIconSpec = WeiloMochiIconSpec("headset")
    val Disc: WeiloMochiIconSpec = WeiloMochiIconSpec("disc")
    val Clock: WeiloMochiIconSpec = WeiloMochiIconSpec("time")
    val Bookmark: WeiloMochiIconSpec = WeiloMochiIconSpec("bookmark")
    val Flame: WeiloMochiIconSpec = WeiloMochiIconSpec("flame")
    val Layers: WeiloMochiIconSpec = WeiloMochiIconSpec("layers")
    val SkipBack: WeiloMochiIconSpec = WeiloMochiIconSpec("play-back")
    val SkipForward: WeiloMochiIconSpec = WeiloMochiIconSpec("play-forward")

    /**
     * Crisp 24dp Apple Podcasts-style broadcast wave glyph used in Liquid Glass context menus and
     * fallback surfaces where a pure [ImageVector] is required synchronously.
     */
    val PodcastRadioVector: ImageVector by lazy {
        ImageVector.Builder(
            name = "WeiloPodcastRadio",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            // Center broadcast dot
            path(fill = SolidColor(Color.Black)) {
                moveTo(12f, 9.6f)
                arcTo(1.9f, 1.9f, 0f, true, true, 10.1f, 11.5f)
                arcTo(1.9f, 1.9f, 0f, false, true, 12f, 9.6f)
                close()
            }
            // Lower mic stem
            path(
                fill = SolidColor(Color.Black),
            ) {
                moveTo(10.6f, 14.5f)
                horizontalLineTo(13.4f)
                lineTo(12.9f, 20.4f)
                arcTo(0.9f, 0.9f, 0f, false, true, 11.1f, 20.4f)
                close()
            }
            // Inner broadcast arc
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.75f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(8.5f, 14.9f)
                arcTo(5.0f, 5.0f, 0f, true, true, 15.5f, 14.9f)
            }
            // Outer broadcast arc
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.75f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(5.8f, 17.3f)
                arcTo(8.5f, 8.5f, 0f, true, true, 18.2f, 17.3f)
            }
        }.build()
    }

    val SectionTokenSpecs: Map<String, WeiloMochiIconSpec> = linkedMapOf(
        "cloud" to Cloud,
        "radio" to Radio,
        "mic" to Mic,
        "headset" to Headset,
        "disc" to Disc,
        "music" to WeiloMochiIcons.MusicalNotes,
        "folder" to WeiloMochiIcons.Folder,
        "sparkles" to WeiloMochiIcons.Sparkles,
        "clock" to Clock,
        "heart" to WeiloMochiIcons.Heart,
        "list" to WeiloMochiIcons.ListView,
        "star" to WeiloMochiIcons.Star,
        "bookmark" to Bookmark,
        "flame" to Flame,
        "globe" to WeiloMochiIcons.Globe,
        "layers" to Layers,
        "download" to WeiloMochiIcons.Download,
    )

    fun specForSectionToken(token: String?): WeiloMochiIconSpec {
        val normalized = PluginLibrarySectionSpec.normalizeIconToken(token)
        return SectionTokenSpecs[normalized] ?: WeiloMochiIcons.Folder
    }
}

internal fun WeiloMochiIcons.specForPluginSectionToken(token: String?): WeiloMochiIconSpec =
    PluginAndPodcastIcons.specForSectionToken(token)

@Composable
internal fun WeiloMochiIcons.podcast(selected: Boolean = false): ImageVector =
    rememberWeiloMochiIcon(spec = PluginAndPodcastIcons.Podcast, selected = selected)
        ?: PluginAndPodcastIcons.PodcastRadioVector

@Composable
internal fun WeiloMochiIcons.pluginSectionIcon(
    token: String?,
    selected: Boolean = false,
): ImageVector {
    val spec = PluginAndPodcastIcons.specForSectionToken(token)
    val fallback = when (PluginLibrarySectionSpec.normalizeIconToken(token)) {
        "radio", "mic", "headset" -> AmIcons.ArtistMic
        "music", "disc" -> AmIcons.MusicNote
        "list" -> AmIcons.QueueList
        "star", "heart" -> if (selected) AmIcons.StarFilled else AmIcons.StarOutline
        else -> AmIcons.Library
    }
    return rememberWeiloMochiIcon(spec = spec, selected = selected) ?: fallback
}
