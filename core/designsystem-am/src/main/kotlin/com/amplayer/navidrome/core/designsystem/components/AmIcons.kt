package com.amplayer.navidrome.core.designsystem.components

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Apple Music / SF Symbols Semibold-Bold inspired vector icons built directly with [ImageVector]
 * so `:core:designsystem-am` carries zero Material Icons Extended APK overhead.
 *
 * Stroke icons consistently use bold `2.55f..2.75f` weights with [StrokeCap.Round] and
 * [StrokeJoin.Round] for plump, tactile Apple silhouettes; filled emblems such as [Lossless]
 * use calligraphic closed contours.
 */
@Immutable
object AmIcons {
    private const val VIEWPORT = 24f

    /** Single skip triangle width & height inside the 24x24 viewport, shared with [AmSkipRibbonIcon]. */
    internal const val SKIP_TRIANGLE_WIDTH: Float = 9.75f
    internal const val SKIP_TRIANGLE_HEIGHT: Float = 13.20f
    internal const val SKIP_TRIANGLE_CORNER_RADIUS: Float = 1.30f
    internal const val SKIP_RIBBON_SPACING_FRACTION: Float = SKIP_TRIANGLE_WIDTH / VIEWPORT
    private const val SKIP_TRIANGLE_HALF_SPACING: Float = SKIP_TRIANGLE_WIDTH / 2f

    /** Centered single skip triangle shared by [AmSkipRibbonIcon], [SkipNext], and [SkipPrevious]. */
    internal val SkipTriangle: ImageVector by lazy {
        iconBuilder("AmSkipTriangle").apply {
            path(fill = SolidColor(Color.Black)) {
                addSkipTriangle(offsetX = 0f, mirrored = false)
            }
        }.build()
    }

    val Play: ImageVector by lazy {
        iconBuilder("AmPlay").apply {
            // Plump rounded triangle (r = 1.48, visual span x = 6.82..19.88, y = 4.17..19.83)
            path(fill = SolidColor(Color.Black)) {
                moveTo(6.82f, 5.65f)
                arcTo(1.48f, 1.48f, 0f, false, true, 9.09f, 4.40f)
                lineTo(19.19f, 10.75f)
                arcTo(1.48f, 1.48f, 0f, false, true, 19.19f, 13.25f)
                lineTo(9.09f, 19.60f)
                arcTo(1.48f, 1.48f, 0f, false, true, 6.82f, 18.35f)
                close()
            }
        }.build()
    }

    val Pause: ImageVector by lazy {
        iconBuilder("AmPause").apply {
            // Plump Apple capsule bars (width = 4.6, r = 1.45, y = 4.0..20.0)
            path(fill = SolidColor(Color.Black)) {
                addRoundedRect(left = 5.8f, top = 4.0f, right = 10.4f, bottom = 20.0f, radius = 1.45f)
                addRoundedRect(left = 13.6f, top = 4.0f, right = 18.2f, bottom = 20.0f, radius = 1.45f)
            }
        }.build()
    }

    val SkipNext: ImageVector by lazy {
        iconBuilder("AmSkipNext").apply {
            path(fill = SolidColor(Color.Black)) {
                addSkipTriangle(offsetX = -SKIP_TRIANGLE_HALF_SPACING, mirrored = false)
                addSkipTriangle(offsetX = SKIP_TRIANGLE_HALF_SPACING, mirrored = false)
            }
        }.build()
    }

    /** Generic back chevron retained for non-Composable callers; prefer `WeiloMochiIcons.chevronBack()` in Compose UI. */
    val ChevronLeft: ImageVector by lazy {
        iconBuilder("AmChevronLeft").apply {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2.75f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(15.0f, 5.75f)
                lineTo(8.75f, 12.0f)
                lineTo(15.0f, 18.25f)
            }
        }.build()
    }

    /** Generic forward chevron retained for non-Composable callers; prefer `WeiloMochiIcons.chevronForward()` in Compose UI. */
    val ChevronRight: ImageVector by lazy {
        iconBuilder("AmChevronRight").apply {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2.75f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(9.0f, 5.75f)
                lineTo(15.25f, 12.0f)
                lineTo(9.0f, 18.25f)
            }
        }.build()
    }

    /** Apple Music Home ("主页") tab icon (`house.fill`): solid rounded house silhouette with doorway cutout. */
    val ListenNow: ImageVector by lazy {
        iconBuilder("AmListenNow").apply {
            path(fill = SolidColor(Color.Black)) {
                // Symmetrical rounded house matching iOS 26 Apple Music Home glyph (x = 3.2..20.8, y = 3.3..20.8)
                moveTo(10.69f, 3.85f)
                quadTo(12.00f, 2.75f, 13.31f, 3.85f)
                lineTo(20.06f, 9.48f)
                quadTo(20.80f, 10.10f, 20.80f, 11.06f)
                verticalLineTo(18.65f)
                quadTo(20.80f, 20.80f, 18.65f, 20.80f)
                horizontalLineTo(15.30f)
                quadTo(14.55f, 20.80f, 14.55f, 20.05f)
                verticalLineTo(15.15f)
                quadTo(14.55f, 14.45f, 13.85f, 14.45f)
                horizontalLineTo(10.15f)
                quadTo(9.45f, 14.45f, 9.45f, 15.15f)
                verticalLineTo(20.05f)
                quadTo(9.45f, 20.80f, 8.70f, 20.80f)
                horizontalLineTo(5.35f)
                quadTo(3.20f, 20.80f, 3.20f, 18.65f)
                verticalLineTo(11.06f)
                quadTo(3.20f, 10.10f, 3.94f, 9.48f)
                close()
            }
        }.build()
    }

    val Library: ImageVector by lazy {
        iconBuilder("AmLibrary").apply {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2.55f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(7.4f, 3.0f)
                horizontalLineTo(16.6f)
                moveTo(5.4f, 6.2f)
                horizontalLineTo(18.6f)
            }
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2.55f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                addRoundedRect(left = 3.6f, top = 9.5f, right = 20.4f, bottom = 20.8f, radius = 2.4f)
            }
            path(fill = SolidColor(Color.Black)) {
                // Plump music note centered comfortably inside the rounded album card
                moveTo(11.35f, 12.85f)
                curveTo(11.35f, 12.42f, 11.65f, 12.06f, 12.07f, 11.97f)
                lineTo(14.85f, 11.42f)
                curveTo(15.36f, 11.31f, 15.82f, 11.70f, 15.82f, 12.22f)
                verticalLineTo(13.18f)
                curveTo(15.82f, 13.56f, 15.55f, 13.88f, 15.18f, 13.96f)
                lineTo(13.10f, 14.38f)
                verticalLineTo(17.30f)
                horizontalLineTo(11.35f)
                close()
                // Oval note head seamlessly joined to stem
                moveTo(11.15f, 15.80f)
                arcToRelative(1.95f, 1.50f, 0f, true, false, 0f, 3.00f)
                arcToRelative(1.95f, 1.50f, 0f, true, false, 0f, -3.00f)
                close()
            }
        }.build()
    }

    /** Generic search glyph retained for non-Composable callers; prefer `WeiloMochiIcons.search()` in Compose UI. */
    val Search: ImageVector by lazy {
        iconBuilder("AmSearch").apply {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2.7f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                addCircle(cx = 10.6f, cy = 10.6f, radius = 6.8f)
                moveTo(15.55f, 15.55f)
                lineTo(20.1f, 20.1f)
            }
        }.build()
    }

    val MusicNote: ImageVector by lazy {
        iconBuilder("AmMusicNote").apply {
            path(fill = SolidColor(Color.Black)) {
                // Bold stems (width = 2.3) + thick rounded top beam
                moveTo(8.35f, 6.20f)
                curveTo(8.35f, 5.55f, 8.80f, 4.99f, 9.44f, 4.86f)
                lineTo(17.78f, 3.16f)
                curveTo(18.55f, 3.00f, 19.25f, 3.59f, 19.25f, 4.38f)
                verticalLineTo(16.00f)
                horizontalLineTo(16.95f)
                verticalLineTo(6.95f)
                lineTo(10.65f, 8.23f)
                verticalLineTo(17.80f)
                horizontalLineTo(8.35f)
                close()
                // Plump left note head (right edge aligns with stem at x = 10.65)
                moveTo(7.80f, 15.35f)
                arcToRelative(2.85f, 2.45f, 0f, true, false, 0f, 4.90f)
                arcToRelative(2.85f, 2.45f, 0f, true, false, 0f, -4.90f)
                close()
                // Plump right note head (right edge aligns with stem at x = 19.25)
                moveTo(16.40f, 13.55f)
                arcToRelative(2.85f, 2.45f, 0f, true, false, 0f, 4.90f)
                arcToRelative(2.85f, 2.45f, 0f, true, false, 0f, -4.90f)
                close()
            }
        }.build()
    }

    val SkipPrevious: ImageVector by lazy {
        iconBuilder("AmSkipPrevious").apply {
            path(fill = SolidColor(Color.Black)) {
                addSkipTriangle(offsetX = -SKIP_TRIANGLE_HALF_SPACING, mirrored = true)
                addSkipTriangle(offsetX = SKIP_TRIANGLE_HALF_SPACING, mirrored = true)
            }
        }.build()
    }

    val Shuffle: ImageVector by lazy {
        iconBuilder("AmShuffle").apply {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2.55f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                // Continuous smooth S-curve (bottom-left -> top-right)
                moveTo(3.4f, 16.8f)
                horizontalLineTo(5.6f)
                curveTo(10.3f, 16.8f, 11.5f, 7.2f, 16.2f, 7.2f)
                horizontalLineTo(20.0f)
                // Crossing S-curve (top-left -> bottom-right) split cleanly around midpoint
                moveTo(3.4f, 7.2f)
                horizontalLineTo(5.6f)
                curveTo(6.92f, 7.2f, 7.96f, 7.95f, 8.88f, 9.04f)
                moveTo(12.92f, 14.96f)
                curveTo(13.84f, 16.05f, 14.88f, 16.8f, 16.2f, 16.8f)
                horizontalLineTo(20.0f)
                // Compact rounded arrowheads
                moveTo(17.7f, 4.7f)
                lineTo(20.4f, 7.2f)
                lineTo(17.7f, 9.7f)
                moveTo(17.7f, 14.3f)
                lineTo(20.4f, 16.8f)
                lineTo(17.7f, 19.3f)
            }
        }.build()
    }

    val Repeat: ImageVector by lazy {
        iconBuilder("AmRepeat").apply {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2.55f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                addRepeatArrows()
            }
        }.build()
    }

    /** Single-track repeat icon sharing [Repeat]'s exact loop geometry with a bold rounded "1". */
    val RepeatOne: ImageVector by lazy {
        iconBuilder("AmRepeatOne").apply {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2.55f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                addRepeatArrows()
            }
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2.2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(10.55f, 10.65f)
                lineTo(12.35f, 9.40f)
                verticalLineTo(14.60f)
            }
        }.build()
    }

    val Infinity: ImageVector by lazy {
        iconBuilder("AmInfinity").apply {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2.6f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(7.6f, 8.0f)
                curveTo(5.2f, 8.0f, 3.5f, 9.75f, 3.5f, 12.0f)
                curveTo(3.5f, 14.25f, 5.2f, 16.0f, 7.6f, 16.0f)
                curveTo(10.8f, 16.0f, 13.2f, 8.0f, 16.4f, 8.0f)
                curveTo(18.8f, 8.0f, 20.5f, 9.75f, 20.5f, 12.0f)
                curveTo(20.5f, 14.25f, 18.8f, 16.0f, 16.4f, 16.0f)
                curveTo(13.2f, 16.0f, 10.8f, 8.0f, 7.6f, 8.0f)
                close()
            }
        }.build()
    }

    /** Generic plus glyph retained for non-Composable callers; prefer `WeiloMochiIcons.add()` in Compose UI. */
    val Plus: ImageVector by lazy {
        iconBuilder("AmPlus").apply {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2.75f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(12.0f, 5.0f)
                verticalLineTo(19.0f)
                moveTo(5.0f, 12.0f)
                horizontalLineTo(19.0f)
            }
        }.build()
    }

    /** Bold rounded horizontal minus icon (`2.75f`), paired with [Plus]. Prefer `WeiloMochiIcons.remove()` in Compose UI. */
    val Minus: ImageVector by lazy {
        iconBuilder("AmMinus").apply {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2.75f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(5.0f, 12.0f)
                horizontalLineTo(19.0f)
            }
        }.build()
    }

    /** Bold rounded close/dismiss cross (`2.7f`, SF `xmark`). Prefer `WeiloMochiIcons.close()` in Compose UI. */
    val Close: ImageVector by lazy {
        iconBuilder("AmClose").apply {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2.7f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(6.2f, 6.2f)
                lineTo(17.8f, 17.8f)
                moveTo(17.8f, 6.2f)
                lineTo(6.2f, 17.8f)
            }
        }.build()
    }

    /** Generic filled star retained for non-Composable callers; prefer `WeiloMochiIcons.star(selected = true)` in Compose UI. */
    val StarFilled: ImageVector by lazy {
        iconBuilder("AmStarFilled").apply {
            // Softened 5-point star with circular outer (r = 0.90) and inner (r = 0.75) fillets
            path(fill = SolidColor(Color.Black)) {
                moveTo(11.17f, 4.40f)
                arcTo(0.90f, 0.90f, 0f, false, true, 12.83f, 4.40f)
                lineTo(14.50f, 8.49f)
                arcTo(0.75f, 0.75f, 0f, false, false, 15.14f, 8.95f)
                lineTo(19.54f, 9.27f)
                arcTo(0.90f, 0.90f, 0f, false, true, 20.06f, 10.86f)
                lineTo(16.68f, 13.71f)
                arcTo(0.75f, 0.75f, 0f, false, false, 16.44f, 14.46f)
                lineTo(17.50f, 18.75f)
                arcTo(0.90f, 0.90f, 0f, false, true, 16.15f, 19.73f)
                lineTo(12.40f, 17.40f)
                arcTo(0.75f, 0.75f, 0f, false, false, 11.60f, 17.40f)
                lineTo(7.85f, 19.73f)
                arcTo(0.90f, 0.90f, 0f, false, true, 6.50f, 18.75f)
                lineTo(7.56f, 14.46f)
                arcTo(0.75f, 0.75f, 0f, false, false, 7.32f, 13.71f)
                lineTo(3.94f, 10.86f)
                arcTo(0.90f, 0.90f, 0f, false, true, 4.46f, 9.27f)
                lineTo(8.86f, 8.95f)
                arcTo(0.75f, 0.75f, 0f, false, false, 9.50f, 8.49f)
                close()
            }
        }.build()
    }

    /** Generic outline star retained for non-Composable callers; prefer `WeiloMochiIcons.star(selected = false)` in Compose UI. */
    val StarOutline: ImageVector by lazy {
        iconBuilder("AmStarOutline").apply {
            // Rounded centerline matching StarFilled's outer visual footprint at 2.55f stroke
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2.55f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(11.50f, 4.96f)
                arcTo(0.55f, 0.55f, 0f, false, true, 12.50f, 4.96f)
                lineTo(14.26f, 8.85f)
                arcTo(0.65f, 0.65f, 0f, false, false, 14.78f, 9.22f)
                lineTo(19.02f, 9.69f)
                arcTo(0.55f, 0.55f, 0f, false, true, 19.33f, 10.65f)
                lineTo(16.17f, 13.52f)
                arcTo(0.65f, 0.65f, 0f, false, false, 15.97f, 14.13f)
                lineTo(16.84f, 18.31f)
                arcTo(0.55f, 0.55f, 0f, false, true, 16.03f, 18.90f)
                lineTo(12.32f, 16.78f)
                arcTo(0.65f, 0.65f, 0f, false, false, 11.68f, 16.78f)
                lineTo(7.97f, 18.90f)
                arcTo(0.55f, 0.55f, 0f, false, true, 7.16f, 18.31f)
                lineTo(8.03f, 14.13f)
                arcTo(0.65f, 0.65f, 0f, false, false, 7.83f, 13.52f)
                lineTo(4.67f, 10.65f)
                arcTo(0.55f, 0.55f, 0f, false, true, 4.98f, 9.69f)
                lineTo(9.22f, 9.22f)
                arcTo(0.65f, 0.65f, 0f, false, false, 9.74f, 8.85f)
                close()
            }
        }.build()
    }

    /** Generic horizontal ellipsis retained for non-Composable callers; prefer `WeiloMochiIcons.ellipsisHorizontal()` in Compose UI. */
    val MoreHorizontal: ImageVector by lazy {
        iconBuilder("AmMoreHorizontal").apply {
            path(fill = SolidColor(Color.Black)) {
                addCircle(cx = 5.5f, cy = 12.0f, radius = 2.05f)
                addCircle(cx = 12.0f, cy = 12.0f, radius = 2.05f)
                addCircle(cx = 18.5f, cy = 12.0f, radius = 2.05f)
            }
        }.build()
    }

    /** Apple Music Playing Next icon (`list.bullet`): 3 bold round bullets + 3 `2.65f` bars. */
    val QueueList: ImageVector by lazy {
        iconBuilder("AmQueueList").apply {
            path(fill = SolidColor(Color.Black)) {
                addCircle(cx = 4.35f, cy = 6.2f, radius = 1.45f)
                addCircle(cx = 4.35f, cy = 12.0f, radius = 1.45f)
                addCircle(cx = 4.35f, cy = 17.8f, radius = 1.45f)
            }
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2.65f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(9.1f, 6.2f)
                horizontalLineTo(19.8f)
                moveTo(9.1f, 12.0f)
                horizontalLineTo(19.8f)
                moveTo(9.1f, 17.8f)
                horizontalLineTo(19.8f)
            }
        }.build()
    }

    /** Apple Music / SF Symbols `quote.bubble` lyrics icon: bold rounded bubble + twin quotes. */
    val LyricsBubble: ImageVector by lazy {
        iconBuilder("AmLyricsBubble").apply {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2.55f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(7.4f, 3.6f)
                horizontalLineTo(16.6f)
                arcTo(4.2f, 4.2f, 0f, false, true, 20.8f, 7.8f)
                verticalLineTo(13.0f)
                arcTo(4.2f, 4.2f, 0f, false, true, 16.6f, 17.2f)
                horizontalLineTo(10.6f)
                curveTo(9.45f, 18.65f, 7.95f, 19.75f, 6.40f, 20.32f)
                curveTo(6.02f, 20.45f, 5.72f, 20.12f, 5.88f, 19.76f)
                curveTo(6.35f, 18.85f, 6.60f, 17.98f, 6.68f, 17.16f)
                curveTo(4.68f, 16.86f, 3.20f, 15.10f, 3.20f, 13.00f)
                verticalLineTo(7.8f)
                arcTo(4.2f, 4.2f, 0f, false, true, 7.4f, 3.6f)
                close()
            }
            path(fill = SolidColor(Color.Black)) {
                addLyricsQuoteMarks(scale = 1.0f)
            }
        }.build()
    }

    /** Active lyrics state (`quote.bubble.fill`): solid plump bubble with cutout twin quotes. */
    val LyricsBubbleFilled: ImageVector by lazy {
        iconBuilder("AmLyricsBubbleFilled").apply {
            path(
                fill = SolidColor(Color.Black),
                pathFillType = PathFillType.EvenOdd,
            ) {
                // Outer bubble expanded to match LyricsBubble's outer stroke footprint
                moveTo(7.35f, 2.45f)
                horizontalLineTo(16.65f)
                arcTo(5.2f, 5.2f, 0f, false, true, 21.85f, 7.65f)
                verticalLineTo(13.15f)
                arcTo(5.2f, 5.2f, 0f, false, true, 16.65f, 18.35f)
                horizontalLineTo(11.10f)
                curveTo(9.75f, 19.85f, 8.05f, 20.95f, 6.20f, 21.52f)
                curveTo(5.68f, 21.68f, 5.25f, 21.20f, 5.48f, 20.70f)
                curveTo(5.96f, 19.72f, 6.22f, 18.90f, 6.28f, 18.22f)
                curveTo(3.92f, 17.85f, 2.15f, 15.72f, 2.15f, 13.15f)
                verticalLineTo(7.65f)
                arcTo(5.2f, 5.2f, 0f, false, true, 7.35f, 2.45f)
                close()
                // Cutout twin quote marks (EvenOdd punches transparent holes through the bubble)
                addLyricsQuoteMarks(scale = 1.05f)
            }
        }.build()
    }

    /** Generic info circle retained for non-Composable callers; prefer `WeiloMochiIcons.infoCircle()` in Compose UI. */
    val InfoCircle: ImageVector by lazy {
        iconBuilder("AmInfoCircle").apply {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2.55f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                addCircle(cx = 12.0f, cy = 12.0f, radius = 8.9f)
            }
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2.6f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(12.0f, 11.3f)
                verticalLineTo(16.1f)
            }
            path(fill = SolidColor(Color.Black)) {
                addCircle(cx = 12.0f, cy = 7.75f, radius = 1.45f)
            }
        }.build()
    }

    val VolumeLow: ImageVector by lazy {
        iconBuilder("AmVolumeLow").apply {
            path(fill = SolidColor(Color.Black)) {
                addSpeakerBody(originX = 5.6f)
            }
        }.build()
    }

    val VolumeHigh: ImageVector by lazy {
        iconBuilder("AmVolumeHigh").apply {
            path(fill = SolidColor(Color.Black)) {
                addSpeakerBody(originX = 2.0f)
            }
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2.6f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(15.8f, 9.0f)
                curveTo(17.25f, 10.65f, 17.25f, 13.35f, 15.8f, 15.0f)
                moveTo(18.8f, 6.3f)
                curveTo(21.45f, 9.4f, 21.45f, 14.6f, 18.8f, 17.7f)
            }
        }.build()
    }

    /** Generic reorder handle retained for non-Composable callers; prefer `WeiloMochiIcons.reorderThree()` in Compose UI. */
    val DragHandle: ImageVector by lazy {
        iconBuilder("AmDragHandle").apply {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2.55f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(5.5f, 7.6f)
                horizontalLineTo(18.5f)
                moveTo(5.5f, 12.0f)
                horizontalLineTo(18.5f)
                moveTo(5.5f, 16.4f)
                horizontalLineTo(18.5f)
            }
        }.build()
    }

    /** Crisp SF `slider.horizontal.3` audio controls icon: `2.55f` rails + 3 solid circular knobs. */
    val AudioTune: ImageVector by lazy {
        iconBuilder("AmAudioTune").apply {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2.55f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(3.8f, 6.3f)
                horizontalLineTo(20.2f)
                moveTo(3.8f, 12.0f)
                horizontalLineTo(20.2f)
                moveTo(3.8f, 17.7f)
                horizontalLineTo(20.2f)
            }
            path(fill = SolidColor(Color.Black)) {
                addCircle(cx = 15.2f, cy = 6.3f, radius = 2.45f)
                addCircle(cx = 8.8f, cy = 12.0f, radius = 2.45f)
                addCircle(cx = 15.2f, cy = 17.7f, radius = 2.45f)
            }
        }.build()
    }

    /**
     * Apple Music Lossless calligraphic triple-wave emblem centered inside a `24×24` square
     * viewport (preserving the authentic `14:9` proportion with `1.0` horizontal margin).
     */
    val Lossless: ImageVector by lazy {
        val scale = 22f / LOSSLESS_VIEWPORT_W
        val offsetX = 1f
        val offsetY = (VIEWPORT - LOSSLESS_VIEWPORT_H * scale) * 0.5f
        iconBuilder("AmLossless").apply {
            path(
                fill = SolidColor(Color.Black),
                pathFillType = PathFillType.EvenOdd,
            ) {
                addAppleLosslessGlyph(scale = scale, offsetX = offsetX, offsetY = offsetY)
            }
        }.build()
    }

    /**
     * Tight-cropped (`14×9`) Apple Music Lossless emblem for inline metadata and badge rows.
     */
    val LosslessBadge: ImageVector by lazy {
        ImageVector.Builder(
            name = "AmLosslessBadge",
            defaultWidth = LOSSLESS_VIEWPORT_W.dp,
            defaultHeight = LOSSLESS_VIEWPORT_H.dp,
            viewportWidth = LOSSLESS_VIEWPORT_W,
            viewportHeight = LOSSLESS_VIEWPORT_H,
        ).apply {
            path(
                fill = SolidColor(Color.Black),
                pathFillType = PathFillType.EvenOdd,
            ) {
                addAppleLosslessGlyph(scale = 1f, offsetX = 0f, offsetY = 0f)
            }
        }.build()
    }

    /** Apple SF Symbols `square.and.arrow.up` share icon (`2.6f` stroke, `2.8` tray radius). Prefer `WeiloMochiIcons.share(selected = false)` in Compose UI. */
    val Share: ImageVector by lazy {
        iconBuilder("AmShare").apply {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2.6f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                // Upward arrow shaft and chevron
                moveTo(12.0f, 14.3f)
                verticalLineTo(3.6f)
                moveTo(8.35f, 7.1f)
                lineTo(12.0f, 3.45f)
                lineTo(15.65f, 7.1f)
                // Open-top rounded share tray (r = 2.8)
                moveTo(8.5f, 9.8f)
                horizontalLineTo(7.4f)
                arcTo(2.8f, 2.8f, 0f, false, false, 4.6f, 12.6f)
                verticalLineTo(17.6f)
                arcTo(2.8f, 2.8f, 0f, false, false, 7.4f, 20.4f)
                horizontalLineTo(16.6f)
                arcTo(2.8f, 2.8f, 0f, false, false, 19.4f, 17.6f)
                verticalLineTo(12.6f)
                arcTo(2.8f, 2.8f, 0f, false, false, 16.6f, 9.8f)
                horizontalLineTo(15.5f)
            }
        }.build()
    }

    /** Filled SF `plus.circle.fill` quick-action icon. Prefer `WeiloMochiIcons.addCircle(selected = true)` in Compose UI. */
    val AddCircleFilled: ImageVector by lazy {
        iconBuilder("AmAddCircleFilled").apply {
            path(
                fill = SolidColor(Color.Black),
                pathFillType = PathFillType.EvenOdd,
            ) {
                addCircle(cx = 12.0f, cy = 12.0f, radius = 9.4f)
                addPlusCutout(cx = 12.0f, cy = 12.0f, armRadius = 4.6f, halfThickness = 1.15f)
            }
        }.build()
    }

    /** Filled SF `square.and.arrow.up.fill` quick-action icon. Prefer `WeiloMochiIcons.share(selected = true)` in Compose UI. */
    val ShareSquareFilled: ImageVector by lazy {
        iconBuilder("AmShareSquareFilled").apply {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2.3f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(12.0f, 7.8f)
                verticalLineTo(3.4f)
                moveTo(8.6f, 6.6f)
                lineTo(12.0f, 3.2f)
                lineTo(15.4f, 6.6f)
            }
            path(fill = SolidColor(Color.Black)) {
                val left = 4.6f
                val top = 8.9f
                val right = 19.4f
                val bottom = 20.6f
                val cornerR = 2.8f
                val slotHalfW = 1.15f
                val slotBottomCenterY = 13.8f
                moveTo(left + cornerR, top)
                horizontalLineTo(12.0f - slotHalfW)
                verticalLineTo(slotBottomCenterY)
                arcTo(slotHalfW, slotHalfW, 0f, false, false, 12.0f + slotHalfW, slotBottomCenterY)
                verticalLineTo(top)
                horizontalLineTo(right - cornerR)
                arcTo(cornerR, cornerR, 0f, false, true, right, top + cornerR)
                verticalLineTo(bottom - cornerR)
                arcTo(cornerR, cornerR, 0f, false, true, right - cornerR, bottom)
                horizontalLineTo(left + cornerR)
                arcTo(cornerR, cornerR, 0f, false, true, left, bottom - cornerR)
                verticalLineTo(top + cornerR)
                arcTo(cornerR, cornerR, 0f, false, true, left + cornerR, top)
                close()
            }
        }.build()
    }

    /** Apple Music `添加到播放列表` (`text.badge.plus`): circled `+` badge beside 3 horizontal playlist bars. */
    val PlaylistAdd: ImageVector by lazy {
        iconBuilder("AmPlaylistAdd").apply {
            path(
                fill = SolidColor(Color.Black),
                pathFillType = PathFillType.EvenOdd,
            ) {
                addCircle(cx = 7.3f, cy = 9.6f, radius = 4.1f)
                addPlusCutout(cx = 7.3f, cy = 9.6f, armRadius = 2.35f, halfThickness = 0.65f)
            }
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2.2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(13.6f, 7.6f)
                horizontalLineTo(20.4f)
                moveTo(13.6f, 12.0f)
                horizontalLineTo(20.4f)
                moveTo(3.8f, 16.8f)
                horizontalLineTo(20.4f)
            }
        }.build()
    }

    /** Apple Music `前往专辑` (`music.note.square`): rounded album frame containing a beamed double note. */
    val AlbumNote: ImageVector by lazy {
        iconBuilder("AmAlbumNote").apply {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2.15f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                addRoundedRect(left = 3.8f, top = 3.8f, right = 20.2f, bottom = 20.2f, radius = 3.4f)
            }
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.85f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(10.7f, 15.2f)
                verticalLineTo(9.3f)
                lineTo(15.7f, 8.3f)
                verticalLineTo(14.1f)
            }
            path(fill = SolidColor(Color.Black)) {
                addCircle(cx = 9.35f, cy = 15.35f, radius = 1.6f)
                addCircle(cx = 14.35f, cy = 14.25f, radius = 1.6f)
            }
        }.build()
    }

    /** Apple Music `前往艺人` (`music.mic`): angled handheld stage microphone with stand stem. */
    val ArtistMic: ImageVector by lazy {
        iconBuilder("AmArtistMic").apply {
            path(fill = SolidColor(Color.Black)) {
                // Rounded mic grille head at upper-right
                addCircle(cx = 16.5f, cy = 7.4f, radius = 3.1f)
                // Tapered angled mic body separated cleanly from grille head
                moveTo(12.55f, 9.15f)
                lineTo(14.85f, 11.45f)
                lineTo(7.75f, 17.85f)
                arcTo(1.25f, 1.25f, 0f, false, true, 6.0f, 16.10f)
                close()
            }
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                // Subtle vertical microphone stand stem
                moveTo(11.8f, 14.4f)
                verticalLineTo(19.6f)
            }
        }.build()
    }

    /** Apple Music `分享歌词` (`quote.bubble` + upward share arrow): open-top lyrics bubble with twin quotes. */
    val ShareLyrics: ImageVector by lazy {
        iconBuilder("AmShareLyrics").apply {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2.15f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                // Upward share arrow emerging from top center
                moveTo(12.0f, 9.5f)
                verticalLineTo(3.2f)
                moveTo(9.2f, 5.9f)
                lineTo(12.0f, 3.1f)
                lineTo(14.8f, 5.9f)
                // Open-top rounded speech bubble with bottom-left tail
                moveTo(8.2f, 6.8f)
                horizontalLineTo(7.0f)
                arcTo(3.4f, 3.4f, 0f, false, false, 3.6f, 10.2f)
                verticalLineTo(14.0f)
                arcTo(3.4f, 3.4f, 0f, false, false, 6.8f, 17.35f)
                curveTo(6.72f, 18.08f, 6.50f, 18.88f, 6.05f, 19.72f)
                curveTo(5.90f, 20.02f, 6.18f, 20.32f, 6.50f, 20.20f)
                curveTo(7.95f, 19.68f, 9.35f, 18.70f, 10.45f, 17.4f)
                horizontalLineTo(17.0f)
                arcTo(3.4f, 3.4f, 0f, false, false, 20.4f, 14.0f)
                verticalLineTo(10.2f)
                arcTo(3.4f, 3.4f, 0f, false, false, 17.0f, 6.8f)
                horizontalLineTo(15.8f)
            }
            path(fill = SolidColor(Color.Black)) {
                addLyricsQuoteMarks(scale = 0.80f, offsetY = 2.35f)
            }
        }.build()
    }

    /** Apple Music `插播` (`text.line.first.and.arrowtriangle.forward`): 4 queue bars with top-left play triangle. */
    val PlayNextQueue: ImageVector by lazy {
        iconBuilder("AmPlayNextQueue").apply {
            path(fill = SolidColor(Color.Black)) {
                addQueuePlayTriangle(centerY = 6.3f)
            }
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2.05f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                addQueuePlayBars()
            }
        }.build()
    }

    /** Apple Music `随后播放` (`text.line.last.and.arrowtriangle.forward`): 4 queue bars with bottom-left play triangle. */
    val PlayLaterQueue: ImageVector by lazy {
        iconBuilder("AmPlayLaterQueue").apply {
            path(fill = SolidColor(Color.Black)) {
                addQueuePlayTriangle(centerY = 17.7f)
            }
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2.05f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                addQueuePlayBars()
            }
        }.build()
    }

    private fun iconBuilder(name: String): ImageVector.Builder = ImageVector.Builder(
        name = name,
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = VIEWPORT,
        viewportHeight = VIEWPORT,
    )

    private fun PathBuilder.addCircle(cx: Float, cy: Float, radius: Float) {
        moveTo(cx, cy - radius)
        arcToRelative(radius, radius, 0f, true, false, 0f, radius * 2f)
        arcToRelative(radius, radius, 0f, true, false, 0f, -radius * 2f)
        close()
    }

    /**
     * Single non-self-intersecting closed rounded-cap `+` contour safe for [PathFillType.EvenOdd]
     * cutouts inside filled circles.
     */
    private fun PathBuilder.addPlusCutout(
        cx: Float,
        cy: Float,
        armRadius: Float,
        halfThickness: Float,
    ) {
        val r = halfThickness
        val tipCenter = armRadius - r
        moveTo(cx - r, cy - tipCenter)
        arcTo(r, r, 0f, false, true, cx + r, cy - tipCenter)
        verticalLineTo(cy - r)
        horizontalLineTo(cx + tipCenter)
        arcTo(r, r, 0f, false, true, cx + tipCenter, cy + r)
        horizontalLineTo(cx + r)
        verticalLineTo(cy + tipCenter)
        arcTo(r, r, 0f, false, true, cx - r, cy + tipCenter)
        verticalLineTo(cy + r)
        horizontalLineTo(cx - tipCenter)
        arcTo(r, r, 0f, false, true, cx - tipCenter, cy - r)
        horizontalLineTo(cx - r)
        close()
    }

    private fun PathBuilder.addQueuePlayBars() {
        moveTo(9.4f, 6.3f)
        horizontalLineTo(20.4f)
        moveTo(9.4f, 10.1f)
        horizontalLineTo(20.4f)
        moveTo(9.4f, 13.9f)
        horizontalLineTo(20.4f)
        moveTo(9.4f, 17.7f)
        horizontalLineTo(20.4f)
    }

    private fun PathBuilder.addQueuePlayTriangle(centerY: Float) {
        moveTo(3.6f, centerY - 1.75f)
        arcTo(0.55f, 0.55f, 0f, false, true, 4.45f, centerY - 2.20f)
        lineTo(6.95f, centerY - 0.45f)
        arcTo(0.55f, 0.55f, 0f, false, true, 6.95f, centerY + 0.45f)
        lineTo(4.45f, centerY + 2.20f)
        arcTo(0.55f, 0.55f, 0f, false, true, 3.6f, centerY + 1.75f)
        close()
    }

    private fun PathBuilder.addRoundedRect(
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        radius: Float,
    ) {
        moveTo(left + radius, top)
        horizontalLineTo(right - radius)
        arcTo(radius, radius, 0f, false, true, right, top + radius)
        verticalLineTo(bottom - radius)
        arcTo(radius, radius, 0f, false, true, right - radius, bottom)
        horizontalLineTo(left + radius)
        arcTo(radius, radius, 0f, false, true, left, bottom - radius)
        verticalLineTo(top + radius)
        arcTo(radius, radius, 0f, false, true, left + radius, top)
        close()
    }

    /**
     * Exact rounded skip triangle (`width = 9.75`, `height = 13.20`, `r = 1.30`) centered at
     * `(12 + offsetX, 12)` so [AmSkipRibbonIcon], [SkipNext], and [SkipPrevious] align sub-pixel.
     */
    private fun PathBuilder.addSkipTriangle(offsetX: Float, mirrored: Boolean) {
        val r = SKIP_TRIANGLE_CORNER_RADIUS
        fun mapX(x: Float): Float = if (mirrored) VIEWPORT - (x + offsetX) else x + offsetX
        val positiveArc = !mirrored
        moveTo(mapX(7.125f), 6.700f)
        arcTo(r, r, 0f, false, positiveArc, mapX(9.199f), 5.656f)
        lineTo(mapX(16.349f), 10.956f)
        arcTo(r, r, 0f, false, positiveArc, mapX(16.349f), 13.044f)
        lineTo(mapX(9.199f), 18.344f)
        arcTo(r, r, 0f, false, positiveArc, mapX(7.125f), 17.300f)
        close()
    }

    private fun PathBuilder.addRepeatArrows() {
        // Top loop (r = 3.2) + right arrowhead
        moveTo(17.1f, 3.8f)
        lineTo(19.7f, 6.2f)
        lineTo(17.1f, 8.6f)
        moveTo(4.2f, 11.2f)
        verticalLineTo(9.4f)
        arcTo(3.2f, 3.2f, 0f, false, true, 7.4f, 6.2f)
        horizontalLineTo(19.5f)
        // Bottom loop (r = 3.2) + left arrowhead (180-degree symmetric)
        moveTo(6.9f, 20.2f)
        lineTo(4.3f, 17.8f)
        lineTo(6.9f, 15.4f)
        moveTo(19.8f, 12.8f)
        verticalLineTo(14.6f)
        arcTo(3.2f, 3.2f, 0f, false, true, 16.6f, 17.8f)
        horizontalLineTo(4.5f)
    }

    private fun PathBuilder.addSpeakerBody(originX: Float) {
        moveTo(originX + 1.7f, 8.9f)
        horizontalLineTo(originX + 4.35f)
        lineTo(originX + 8.95f, 5.25f)
        curveTo(originX + 9.75f, 4.62f, originX + 10.8f, 5.18f, originX + 10.8f, 6.20f)
        verticalLineTo(17.80f)
        curveTo(originX + 10.8f, 18.82f, originX + 9.75f, 19.38f, originX + 8.95f, 18.75f)
        lineTo(originX + 4.35f, 15.1f)
        horizontalLineTo(originX + 1.7f)
        arcTo(1.7f, 1.7f, 0f, false, true, originX, 13.4f)
        verticalLineTo(10.6f)
        arcTo(1.7f, 1.7f, 0f, false, true, originX + 1.7f, 8.9f)
        close()
    }

    private const val LOSSLESS_VIEWPORT_W = 14f
    private const val LOSSLESS_VIEWPORT_H = 9f

    private fun PathBuilder.addAppleLosslessGlyph(
        scale: Float,
        offsetX: Float,
        offsetY: Float,
    ) {
        fun tx(x: Float): Float = offsetX + x * scale
        fun ty(y: Float): Float = offsetY + y * scale

        // Center calligraphic wave ribbon
        moveTo(tx(4.5522f), ty(0.0000f))
        curveTo(tx(4.8969f), ty(0.0000f), tx(5.2050f), ty(0.1229f), tx(5.4844f), ty(0.3361f))
        curveTo(tx(5.5808f), ty(0.4095f), tx(5.6939f), ty(0.5149f), tx(5.7751f), ty(0.6012f))
        curveTo(tx(7.2178f), ty(2.1360f), tx(7.8307f), ty(6.1801f), tx(8.8040f), ty(7.8187f))
        curveTo(tx(8.8851f), ty(7.9552f), tx(8.9397f), ty(8.0258f), tx(8.9618f), ty(8.0559f))
        curveTo(tx(9.1839f), ty(8.3565f), tx(9.4261f), ty(8.5350f), tx(9.7017f), ty(8.5350f))
        curveTo(tx(9.7951f), ty(8.5350f), tx(9.8926f), ty(8.5130f), tx(9.9941f), ty(8.4706f))
        curveTo(tx(10.0910f), ty(8.5776f), tx(10.1918f), ty(8.6744f), tx(10.2966f), ty(8.7588f))
        curveTo(tx(10.0427f), ty(8.9239f), tx(9.7355f), ty(9.0000f), tx(9.4478f), ty(9.0000f))
        curveTo(tx(9.1031f), ty(9.0000f), tx(8.7950f), ty(8.8771f), tx(8.5156f), ty(8.6640f))
        curveTo(tx(8.4374f), ty(8.6043f), tx(8.3179f), ty(8.4978f), tx(8.2249f), ty(8.3989f))
        curveTo(tx(6.7822f), ty(6.8640f), tx(6.1693f), ty(2.8199f), tx(5.1959f), ty(1.1813f))
        curveTo(tx(4.9026f), ty(0.6879f), tx(4.5245f), ty(0.3133f), tx(4.0059f), ty(0.5294f))
        curveTo(tx(3.9089f), ty(0.4222f), tx(3.8082f), ty(0.3258f), tx(3.7033f), ty(0.2411f))
        curveTo(tx(3.9572f), ty(0.0761f), tx(4.2643f), ty(0.0000f), tx(4.5522f), ty(0.0000f))
        close()

        // Left wave ribbon with outer ascending tail
        moveTo(tx(2.3869f), ty(0.0214f))
        curveTo(tx(5.5605f), ty(-0.4229f), tx(5.8126f), ty(8.5350f), tx(7.7911f), ty(8.5350f))
        curveTo(tx(7.8840f), ty(8.5350f), tx(7.9810f), ty(8.5132f), tx(8.0818f), ty(8.4714f))
        curveTo(tx(8.1792f), ty(8.5788f), tx(8.2807f), ty(8.6743f), tx(8.3860f), ty(8.7589f))
        curveTo(tx(8.1320f), ty(8.9238f), tx(7.8249f), ty(9.0000f), tx(7.5370f), ty(9.0000f))
        curveTo(tx(5.8045f), ty(9.0000f), tx(4.9435f), ty(5.8448f), tx(4.2734f), ty(3.7240f))
        curveTo(tx(4.2290f), ty(3.5835f), tx(4.1847f), ty(3.4448f), tx(4.1405f), ty(3.3079f))
        curveTo(tx(3.8674f), ty(2.4631f), tx(3.5948f), ty(1.7027f), tx(3.2851f), ty(1.1814f))
        curveTo(tx(3.2223f), ty(1.0754f), tx(3.1578f), ty(0.9796f), tx(3.0916f), ty(0.8947f))
        curveTo(tx(2.7131f), ty(0.4102f), tx(2.3050f), ty(0.3290f), tx(1.8286f), ty(0.6833f))
        curveTo(tx(0.8287f), ty(1.4214f), tx(0.3651f), ty(3.8953f), tx(0.2183f), ty(5.1524f))
        curveTo(tx(0.2107f), ty(5.2178f), tx(0.1637f), ty(5.2595f), tx(0.1092f), ty(5.2595f))
        curveTo(tx(0.1048f), ty(5.2595f), tx(0.1005f), ty(5.2593f), tx(0.0961f), ty(5.2587f))
        curveTo(tx(0.0362f), ty(5.2514f), tx(-0.0064f), ty(5.1959f), tx(0.0008f), ty(5.1346f))
        curveTo(tx(0.2175f), ty(3.7154f), tx(0.5767f), ty(1.2827f), tx(1.6123f), ty(0.3783f))
        curveTo(tx(1.8147f), ty(0.1972f), tx(2.0896f), ty(0.0629f), tx(2.3869f), ty(0.0214f))
        close()

        // Right wave ribbon with outer ascending tail (180-degree symmetric to left wave)
        moveTo(tx(6.4629f), ty(0.0000f))
        curveTo(tx(8.1955f), ty(0.0000f), tx(9.0565f), ty(3.1564f), tx(9.7265f), ty(5.2760f))
        curveTo(tx(9.7710f), ty(5.4165f), tx(9.8153f), ty(5.5553f), tx(9.8595f), ty(5.6920f))
        curveTo(tx(10.1326f), ty(6.5370f), tx(10.4052f), ty(7.2972f), tx(10.7148f), ty(7.8186f))
        curveTo(tx(10.7777f), ty(7.9245f), tx(10.8422f), ty(8.0205f), tx(10.9085f), ty(8.1053f))
        curveTo(tx(11.1207f), ty(8.3769f), tx(11.3516f), ty(8.5350f), tx(11.6124f), ty(8.5350f))
        curveTo(tx(11.7848f), ty(8.5350f), tx(11.9702f), ty(8.4663f), tx(12.1713f), ty(8.3167f))
        curveTo(tx(13.1712f), ty(7.5786f), tx(13.6348f), ty(5.1048f), tx(13.7816f), ty(3.8477f))
        curveTo(tx(13.7893f), ty(3.7822f), tx(13.8364f), ty(3.7406f), tx(13.8908f), ty(3.7406f))
        curveTo(tx(13.8952f), ty(3.7406f), tx(13.8996f), ty(3.7408f), tx(13.9039f), ty(3.7414f))
        curveTo(tx(13.9637f), ty(3.7486f), tx(14.0063f), ty(3.8042f), tx(13.9992f), ty(3.8653f))
        curveTo(tx(13.7825f), ty(5.2845f), tx(13.4234f), ty(7.7172f), tx(12.3876f), ty(8.6217f))
        curveTo(tx(12.1016f), ty(8.8779f), tx(11.7247f), ty(9.0000f), tx(11.3584f), ty(9.0000f))
        curveTo(tx(8.4607f), ty(9.0000f), tx(8.1211f), ty(0.4650f), tx(6.2089f), ty(0.4650f))
        curveTo(tx(6.1160f), ty(0.4650f), tx(6.0191f), ty(0.4868f), tx(5.9182f), ty(0.5286f))
        curveTo(tx(5.8209f), ty(0.4213f), tx(5.7194f), ty(0.3257f), tx(5.6140f), ty(0.2412f))
        curveTo(tx(5.8680f), ty(0.0761f), tx(6.1751f), ty(0.0000f), tx(6.4629f), ty(0.0000f))
        close()

        // Inner ascending right tails
        moveTo(tx(11.9867f), ty(3.7407f))
        curveTo(tx(12.0531f), ty(3.7487f), tx(12.0957f), ty(3.8041f), tx(12.0885f), ty(3.8654f))
        curveTo(tx(11.9128f), ty(5.0167f), tx(11.6434f), ty(6.8324f), tx(10.9962f), ty(7.9608f))
        curveTo(tx(10.9326f), ty(7.8744f), tx(10.8704f), ty(7.7766f), tx(10.8094f), ty(7.6686f))
        curveTo(tx(11.4370f), ty(6.6147f), tx(11.7543f), ty(4.8471f), tx(11.8711f), ty(3.8477f))
        curveTo(tx(11.8787f), ty(3.7822f), tx(11.9257f), ty(3.7405f), tx(11.9801f), ty(3.7405f))
        curveTo(tx(11.9845f), ty(3.7405f), tx(11.9889f), ty(3.7408f), tx(11.9932f), ty(3.7413f))
        close()

        moveTo(tx(9.1606f), ty(7.1514f))
        curveTo(tx(9.2138f), ty(7.2632f), tx(9.2681f), ty(7.3719f), tx(9.3239f), ty(7.4773f))
        curveTo(tx(9.2504f), ty(7.6486f), tx(9.1707f), ty(7.8106f), tx(9.0847f), ty(7.9608f))
        curveTo(tx(9.0215f), ty(7.8746f), tx(8.9594f), ty(7.7769f), tx(8.8985f), ty(7.6691f))
        curveTo(tx(8.9927f), ty(7.5108f), tx(9.0801f), ty(7.3368f), tx(9.1606f), ty(7.1514f))
        close()

        moveTo(tx(10.0760f), ty(3.7407f))
        curveTo(tx(10.1424f), ty(3.7487f), tx(10.1851f), ty(3.8041f), tx(10.1779f), ty(3.8654f))
        curveTo(tx(10.1111f), ty(4.3030f), tx(10.0313f), ty(4.8324f), tx(9.9229f), ty(5.3838f))
        curveTo(tx(9.8782f), ty(5.2436f), tx(9.8336f), ty(5.1029f), tx(9.7893f), ty(4.9621f))
        curveTo(tx(9.8681f), ty(4.5458f), tx(9.9239f), ty(4.1593f), tx(9.9604f), ty(3.8477f))
        curveTo(tx(9.9680f), ty(3.7822f), tx(10.0150f), ty(3.7405f), tx(10.0695f), ty(3.7405f))
        curveTo(tx(10.0739f), ty(3.7405f), tx(10.0782f), ty(3.7408f), tx(10.0826f), ty(3.7413f))
        close()

        // Inner ascending left tails (180-degree symmetric to inner right tails)
        moveTo(tx(3.0038f), ty(1.0393f))
        curveTo(tx(3.0674f), ty(1.1256f), tx(3.1296f), ty(1.2234f), tx(3.1906f), ty(1.3314f))
        curveTo(tx(2.5630f), ty(2.3853f), tx(2.2457f), ty(4.1530f), tx(2.1289f), ty(5.1523f))
        curveTo(tx(2.1213f), ty(5.2178f), tx(2.0743f), ty(5.2595f), tx(2.0199f), ty(5.2595f))
        curveTo(tx(2.0155f), ty(5.2595f), tx(2.0111f), ty(5.2592f), tx(2.0068f), ty(5.2587f))
        curveTo(tx(1.9469f), ty(5.2513f), tx(1.9042f), ty(5.1958f), tx(1.9114f), ty(5.1346f))
        curveTo(tx(2.0872f), ty(3.9834f), tx(2.3565f), ty(2.1676f), tx(3.0038f), ty(1.0393f))
        close()

        moveTo(tx(4.0771f), ty(3.6161f))
        curveTo(tx(4.1218f), ty(3.7564f), tx(4.1663f), ty(3.8971f), tx(4.2107f), ty(4.0380f))
        curveTo(tx(4.1319f), ty(4.4542f), tx(4.0760f), ty(4.8406f), tx(4.0396f), ty(5.1523f))
        curveTo(tx(4.0320f), ty(5.2178f), tx(3.9850f), ty(5.2595f), tx(3.9305f), ty(5.2595f))
        curveTo(tx(3.9261f), ty(5.2595f), tx(3.9218f), ty(5.2592f), tx(3.9174f), ty(5.2587f))
        curveTo(tx(3.8575f), ty(5.2513f), tx(3.8149f), ty(5.1958f), tx(3.8221f), ty(5.1346f))
        curveTo(tx(3.8889f), ty(4.6970f), tx(3.9687f), ty(4.1676f), tx(4.0771f), ty(3.6161f))
        close()

        moveTo(tx(4.9153f), ty(1.0392f))
        curveTo(tx(4.9787f), ty(1.1253f), tx(5.0406f), ty(1.2231f), tx(5.1014f), ty(1.3309f))
        curveTo(tx(5.0072f), ty(1.4890f), tx(4.9200f), ty(1.6632f), tx(4.8394f), ty(1.8486f))
        curveTo(tx(4.7862f), ty(1.7368f), tx(4.7319f), ty(1.6281f), tx(4.6762f), ty(1.5227f))
        curveTo(tx(4.7495f), ty(1.3514f), tx(4.8293f), ty(1.1895f), tx(4.9153f), ty(1.0392f))
        close()
    }

    private fun PathBuilder.addLyricsQuoteMarks(scale: Float, offsetY: Float = 0f) {
        val centerX = 12.0f
        val centerY = 10.45f
        fun sx(x: Float): Float = centerX + (x - centerX) * scale
        fun sy(y: Float): Float = centerY + (y - centerY) * scale + offsetY
        for (dx in floatArrayOf(0f, 4.88f)) {
            moveTo(sx(9.54f + dx), sy(7.35f))
            curveTo(sx(10.55f + dx), sy(7.35f), sx(11.28f + dx), sy(8.10f), sx(11.28f + dx), sy(9.20f))
            curveTo(sx(11.28f + dx), sy(11.30f), sx(10.22f + dx), sy(12.92f), sx(8.56f + dx), sy(13.55f))
            curveTo(sx(8.15f + dx), sy(13.70f), sx(7.80f + dx), sy(13.35f), sx(7.98f + dx), sy(12.96f))
            curveTo(sx(8.44f + dx), sy(12.18f), sx(8.92f + dx), sy(11.55f), sx(9.15f + dx), sy(10.82f))
            curveTo(sx(8.36f + dx), sy(10.65f), sx(7.84f + dx), sy(9.98f), sx(7.84f + dx), sy(9.08f))
            curveTo(sx(7.84f + dx), sy(8.08f), sx(8.58f + dx), sy(7.35f), sx(9.54f + dx), sy(7.35f))
            close()
        }
    }
}
