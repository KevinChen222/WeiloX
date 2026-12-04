package com.amplayer.navidrome.ui.player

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
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Pixel-calibrated Now Playing vector icons faithful to the Apple Music Now Playing reference
 * geometry, stroke weights, corner fillets, and optical proportions.
 */
@Immutable
internal object NowPlayingIcons {
    private const val VIEWPORT = 24f

    /**
     * Single skip triangle dimensions inside the 24×24 viewport.
     * Two triangles spaced by [SKIP_TRIANGLE_SPACING] yield a combined width of `22.25f` and
     * height of `13.25f` (`W:H = 1.679`), matching the reference double-triangle proportions.
     */
    internal const val SKIP_TRIANGLE_WIDTH: Float = 11.30f
    internal const val SKIP_TRIANGLE_HEIGHT: Float = 13.25f
    internal const val SKIP_TRIANGLE_CORNER_RADIUS: Float = 1.25f
    internal const val SKIP_TRIANGLE_SPACING: Float = 10.95f
    internal const val SKIP_RIBBON_SPACING_FRACTION: Float = SKIP_TRIANGLE_SPACING / VIEWPORT

    /** Centered single skip triangle consumed by `AmSkipRibbonIcon` for 3-triangle ribbon motion. */
    val SkipTriangle: ImageVector by lazy {
        iconBuilder("NpSkipTriangle").apply {
            path(fill = SolidColor(Color.Black)) {
                addSkipTriangle(offsetX = 0f, mirrored = false)
            }
        }.build()
    }

    val SkipNext: ImageVector by lazy {
        iconBuilder("NpSkipNext").apply {
            path(fill = SolidColor(Color.Black)) {
                addSkipTriangle(offsetX = -SKIP_TRIANGLE_SPACING / 2f, mirrored = false)
                addSkipTriangle(offsetX = SKIP_TRIANGLE_SPACING / 2f, mirrored = false)
            }
        }.build()
    }

    val SkipPrevious: ImageVector by lazy {
        iconBuilder("NpSkipPrevious").apply {
            path(fill = SolidColor(Color.Black)) {
                addSkipTriangle(offsetX = -SKIP_TRIANGLE_SPACING / 2f, mirrored = true)
                addSkipTriangle(offsetX = SKIP_TRIANGLE_SPACING / 2f, mirrored = true)
            }
        }.build()
    }

    /**
     * Compact, thick Pause glyph (`W:H ≈ 0.84`, `y = 3.6..20.4`, bar width `5.55`, gap `3.00`).
     * Rendered at `48.dp` as the primary focal point between the flanking `42.dp` skip buttons.
     */
    internal const val PAUSE_BAR_TOP: Float = 3.6f
    internal const val PAUSE_BAR_BOTTOM: Float = 20.4f
    internal const val PAUSE_BAR_WIDTH: Float = 5.55f
    internal const val PAUSE_BAR_GAP: Float = 3.00f
    internal const val PAUSE_TOTAL_WIDTH: Float = PAUSE_BAR_WIDTH * 2f + PAUSE_BAR_GAP
    internal const val PAUSE_CORNER_RADIUS: Float = 1.50f

    val Pause: ImageVector by lazy {
        val leftBarLeft = (VIEWPORT - PAUSE_TOTAL_WIDTH) / 2f
        val leftBarRight = leftBarLeft + PAUSE_BAR_WIDTH
        val rightBarLeft = leftBarRight + PAUSE_BAR_GAP
        val rightBarRight = rightBarLeft + PAUSE_BAR_WIDTH
        iconBuilder("NpPause").apply {
            path(fill = SolidColor(Color.Black)) {
                addRoundedRect(
                    left = leftBarLeft,
                    top = PAUSE_BAR_TOP,
                    right = leftBarRight,
                    bottom = PAUSE_BAR_BOTTOM,
                    radius = PAUSE_CORNER_RADIUS,
                )
                addRoundedRect(
                    left = rightBarLeft,
                    top = PAUSE_BAR_TOP,
                    right = rightBarRight,
                    bottom = PAUSE_BAR_BOTTOM,
                    radius = PAUSE_CORNER_RADIUS,
                )
            }
        }.build()
    }

    /**
     * Compact rounded Play triangle optically matched to [Pause]'s height and aspect ratio.
     */
    val Play: ImageVector by lazy {
        iconBuilder("NpPlay").apply {
            path(fill = SolidColor(Color.Black)) {
                addPlayTriangle(
                    baseX = 5.75f,
                    tipX = 19.85f,
                    halfH = 8.60f,
                    cornerRadius = 1.65f,
                )
            }
        }.build()
    }

    /** Crisp SF `star` outline (`2.15f` rounded stroke) for the translucent circular favorite pill. */
    val StarOutline: ImageVector by lazy {
        iconBuilder("NpStarOutline").apply {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2.15f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                addFivePointStar(cx = 12.0f, cy = 12.45f, outerR = 9.05f, innerR = 4.25f)
            }
        }.build()
    }

    /** Filled 5-point star matching [StarOutline]'s exact outer silhouette for seamless toggling. */
    val StarFilled: ImageVector by lazy {
        iconBuilder("NpStarFilled").apply {
            path(fill = SolidColor(Color.Black)) {
                addRoundedFivePointStar(
                    cx = 12.0f,
                    cy = 12.45f,
                    outerR = 10.05f,
                    innerR = 4.75f,
                    outerFillet = 0.92f,
                    innerFillet = 0.68f,
                )
            }
        }.build()
    }

    /** Shared three horizontal dots delegating directly to [AmIcons.MoreHorizontal]. */
    val MoreHorizontal: ImageVector
        get() = AmIcons.MoreHorizontal

    /** Facing filled D shapes, traced to the reference's 97 × 69 silhouette. */
    val DolbyDoubleD: ImageVector by lazy {
        iconBuilder("NpDolbyDoubleD", viewportW = 97f, viewportH = 69f).apply {
            path(fill = SolidColor(Color.Black)) {
                moveTo(0f, 0f)
                lineTo(10f, 0f)
                curveTo(29f, 0f, 44f, 15.5f, 44f, 34.5f)
                curveTo(44f, 53.5f, 29f, 69f, 10f, 69f)
                lineTo(0f, 69f)
                close()

                moveTo(97f, 0f)
                lineTo(87f, 0f)
                curveTo(68f, 0f, 53f, 15.5f, 53f, 34.5f)
                curveTo(53f, 53.5f, 68f, 69f, 87f, 69f)
                lineTo(97f, 69f)
                close()
            }
        }.build()
    }

    /**
     * Authentic Apple Music Lossless staggered triple-sine waveform emblem (`24×14` aspect).
     */
    val Lossless: ImageVector by lazy {
        iconBuilder("NpLossless", viewportW = 24f, viewportH = 14f).apply {
            // Back wave (subtle depth)
            path(
                stroke = SolidColor(Color.Black),
                strokeAlpha = 0.56f,
                strokeLineWidth = 1.55f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                addLosslessWave(startX = 1.4f)
            }
            // Middle primary wave
            path(
                stroke = SolidColor(Color.Black),
                strokeAlpha = 1.0f,
                strokeLineWidth = 1.65f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                addLosslessWave(startX = 4.6f)
            }
            // Front trailing wave
            path(
                stroke = SolidColor(Color.Black),
                strokeAlpha = 0.78f,
                strokeLineWidth = 1.55f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                addLosslessWave(startX = 7.8f)
            }
        }.build()
    }

    /**
     * Compact filled speaker cone (`speaker.fill`, `14×18` viewport) flush-left aligned in the
     * volume row.
     */
    val VolumeLow: ImageVector by lazy {
        iconBuilder("NpVolumeLow", viewportW = 14f, viewportH = 18f).apply {
            path(fill = SolidColor(Color.Black)) {
                addCompactSpeakerBody(originX = 1.0f, centerY = 9.0f)
            }
        }.build()
    }

    /**
     * Filled speaker cone + 3 concentric sound-wave arcs (`speaker.wave.3.fill`, `26×18` viewport)
     * matching the reference volume high glyph.
     */
    val VolumeHigh: ImageVector by lazy {
        iconBuilder("NpVolumeHigh", viewportW = 26f, viewportH = 18f).apply {
            path(fill = SolidColor(Color.Black)) {
                addCompactSpeakerBody(originX = 0.8f, centerY = 9.0f)
            }
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.75f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                // Inner wave arc
                moveTo(14.3f, 6.2f)
                curveTo(15.65f, 7.65f, 15.65f, 10.35f, 14.3f, 11.8f)
                // Middle wave arc
                moveTo(17.7f, 4.1f)
                curveTo(19.95f, 6.65f, 19.95f, 11.35f, 17.7f, 13.9f)
                // Outer wave arc
                moveTo(21.1f, 2.0f)
                curveTo(24.25f, 5.75f, 24.25f, 12.25f, 21.1f, 16.0f)
            }
        }.build()
    }

    /**
     * Rendered sizes for the bottom-dock Lyrics icon so the speech bubble and twin quotation marks
     * keep identical physical dimensions across inactive (`24.dp` unbacked outline) and active
     * (`37.dp` translucent circular disc with inverted bubble cutout).
     */
    internal const val LYRICS_INACTIVE_ICON_SIZE_DP: Float = 24f
    internal const val LYRICS_ACTIVE_ICON_SIZE_DP: Float = 37f
    private const val LYRICS_ACTIVE_INNER_SCALE: Float = LYRICS_INACTIVE_ICON_SIZE_DP / LYRICS_ACTIVE_ICON_SIZE_DP

    /**
     * Bottom Dock 1 (inactive): thick rounded speech-bubble outline without circular backing and
     * centered solid closing double quotes (`”`).
     */
    val LyricsBubble: ImageVector by lazy {
        iconBuilder("NpLyricsBubble").apply {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2.70f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                addLyricsBubbleOutline(
                    left = 2.35f,
                    top = 2.75f,
                    right = 21.65f,
                    bottom = 17.35f,
                    cornerR = 3.25f,
                    tailTipX = 7.65f,
                    tailTipY = 21.15f,
                    tailJoinRightX = 11.45f,
                    tailJoinLeftX = 7.65f,
                    tipScale = 1.0f,
                )
            }
            path(fill = SolidColor(Color.Black)) {
                addTwinQuoteMarks(cxLeft = 9.25f, cxRight = 14.75f, cy = 8.90f, scale = 1.12f)
            }
        }.build()
    }

    /**
     * Bottom Dock 1 (active): single EvenOdd path forming a translucent circular backing disc
     * (`36.4dp` rendered at `37.dp`) with an inverted speech-bubble cutout matching [LyricsBubble]'s
     * exact physical outer silhouette and solid twin quotation marks inside.
     */
    val LyricsBubbleFilled: ImageVector by lazy {
        val s = LYRICS_ACTIVE_INNER_SCALE
        fun mapX(v: Float): Float = 12.0f + (v - 12.0f) * s
        fun mapY(v: Float): Float = 12.0f + (v - 12.0f) * s
        iconBuilder("NpLyricsBubbleFilled").apply {
            path(
                fill = SolidColor(Color.Black),
                pathFillType = PathFillType.EvenOdd,
            ) {
                addCircle(cx = 12.0f, cy = 12.0f, radius = 11.8f)
                addLyricsBubbleOutline(
                    left = mapX(1.00f),
                    top = mapY(1.40f),
                    right = mapX(23.00f),
                    bottom = mapY(18.70f),
                    cornerR = 4.60f * s,
                    tailTipX = mapX(7.35f),
                    tailTipY = mapY(22.50f),
                    tailJoinRightX = mapX(12.25f),
                    tailJoinLeftX = mapX(6.85f),
                    tipScale = s,
                )
                addTwinQuoteMarks(
                    cxLeft = mapX(9.25f),
                    cxRight = mapX(14.75f),
                    cy = mapY(8.90f),
                    scale = 1.12f * s,
                )
            }
        }.build()
    }

    /**
     * Bottom Dock 2: Apple AirPlay Audio (`airplayaudio`) — 3 concentric open-bottom circular
     * arcs centered above a solid rounded upward-pointing triangle.
     */
    val AirPlayOutput: ImageVector by lazy {
        iconBuilder("NpAirPlayOutput").apply {
            val cx = 12.0f
            val cy = 12.1f
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.85f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                addOpenBottomArc(cx = cx, cy = cy, radius = 9.0f, halfBottomGapDeg = 46f)
                addOpenBottomArc(cx = cx, cy = cy, radius = 5.95f, halfBottomGapDeg = 52f)
                addOpenBottomArc(cx = cx, cy = cy, radius = 3.0f, halfBottomGapDeg = 60f)
            }
            path(fill = SolidColor(Color.Black)) {
                // Solid rounded bottom triangle tucking cleanly into the arc opening
                moveTo(11.30f, 13.75f)
                arcTo(0.85f, 0.85f, 0f, false, true, 12.70f, 13.75f)
                lineTo(16.95f, 19.45f)
                arcTo(0.95f, 0.95f, 0f, false, true, 16.20f, 20.95f)
                horizontalLineTo(7.80f)
                arcTo(0.95f, 0.95f, 0f, false, true, 7.05f, 19.45f)
                close()
            }
        }.build()
    }

    /**
     * Bottom Dock 3: Apple Music Playing Next (`list.bullet`) — 3 crisp round bullets beside 3
     * bold horizontal pill bars (`W:H = 1.33`).
     */
    val QueueList: ImageVector by lazy {
        iconBuilder("NpQueueList").apply {
            path(fill = SolidColor(Color.Black)) {
                addCircle(cx = 4.2f, cy = 6.2f, radius = 1.50f)
                addCircle(cx = 4.2f, cy = 12.0f, radius = 1.50f)
                addCircle(cx = 4.2f, cy = 17.8f, radius = 1.50f)
            }
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2.55f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(9.0f, 6.2f)
                horizontalLineTo(20.6f)
                moveTo(9.0f, 12.0f)
                horizontalLineTo(20.6f)
                moveTo(9.0f, 17.8f)
                horizontalLineTo(20.6f)
            }
        }.build()
    }

    private fun iconBuilder(
        name: String,
        viewportW: Float = VIEWPORT,
        viewportH: Float = VIEWPORT,
    ): ImageVector.Builder = ImageVector.Builder(
        name = name,
        defaultWidth = viewportW.dp,
        defaultHeight = viewportH.dp,
        viewportWidth = viewportW,
        viewportHeight = viewportH,
    )

    private fun PathBuilder.addCircle(cx: Float, cy: Float, radius: Float) {
        moveTo(cx - radius, cy)
        arcTo(radius, radius, 0f, true, true, cx + radius, cy)
        arcTo(radius, radius, 0f, true, true, cx - radius, cy)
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

    private fun PathBuilder.addSkipTriangle(offsetX: Float, mirrored: Boolean) {
        val halfW = SKIP_TRIANGLE_WIDTH / 2f
        val halfH = SKIP_TRIANGLE_HEIGHT / 2f
        val r = SKIP_TRIANGLE_CORNER_RADIUS
        val dir = if (mirrored) -1f else 1f
        val cx = VIEWPORT / 2f + offsetX
        val cy = VIEWPORT / 2f
        val baseX = cx - dir * halfW
        val tipX = cx + dir * halfW
        val topY = cy - halfH
        val bottomY = cy + halfH

        // Rounded corner offsets derived from exact triangle side slope
        val dx = tipX - baseX
        val dy = halfH
        val hypot = kotlin.math.hypot(dx.toDouble(), dy.toDouble()).toFloat()
        val ux = dx / hypot
        val uy = dy / hypot

        // Distance along edges from vertex to tangent point for exact C1 circular fillet radius r
        val baseHalfAngle = kotlin.math.atan2(dx * dir, dy) * 0.5f
        val baseTrim = (r / kotlin.math.tan(baseHalfAngle)).coerceAtMost(halfH * 0.40f)
        val tipHalfAngle = kotlin.math.atan2(dy, dx * dir)
        val tipTrim = (r / kotlin.math.tan(tipHalfAngle)).coerceAtMost(hypot * 0.30f)

        val topBaseY = topY + baseTrim
        val topSlopeX = baseX + ux * baseTrim
        val topSlopeY = topY + uy * baseTrim

        val tipUpperX = tipX - ux * tipTrim
        val tipUpperY = cy - uy * tipTrim
        val tipLowerX = tipX - ux * tipTrim
        val tipLowerY = cy + uy * tipTrim

        val botSlopeX = baseX + ux * baseTrim
        val botSlopeY = bottomY - uy * baseTrim
        val botBaseY = bottomY - baseTrim

        val sweep = !mirrored
        moveTo(baseX, topBaseY)
        arcTo(r, r, 0f, false, sweep, topSlopeX, topSlopeY)
        lineTo(tipUpperX, tipUpperY)
        arcTo(r, r, 0f, false, sweep, tipLowerX, tipLowerY)
        lineTo(botSlopeX, botSlopeY)
        arcTo(r, r, 0f, false, sweep, baseX, botBaseY)
        close()
    }

    private fun PathBuilder.addPlayTriangle(
        baseX: Float,
        tipX: Float,
        halfH: Float,
        cornerRadius: Float,
    ) {
        val cy = VIEWPORT / 2f
        val topY = cy - halfH
        val bottomY = cy + halfH
        val dx = tipX - baseX
        val dy = halfH
        val hypot = kotlin.math.hypot(dx.toDouble(), dy.toDouble()).toFloat()
        val ux = dx / hypot
        val uy = dy / hypot

        val baseHalfAngle = kotlin.math.atan2(dx, dy) * 0.5f
        val baseTrim = (cornerRadius / kotlin.math.tan(baseHalfAngle)).coerceAtMost(halfH * 0.40f)
        val tipHalfAngle = kotlin.math.atan2(dy, dx)
        val tipTrim = (cornerRadius / kotlin.math.tan(tipHalfAngle)).coerceAtMost(hypot * 0.30f)

        moveTo(baseX, topY + baseTrim)
        arcTo(cornerRadius, cornerRadius, 0f, false, true, baseX + ux * baseTrim, topY + uy * baseTrim)
        lineTo(tipX - ux * tipTrim, cy - uy * tipTrim)
        arcTo(cornerRadius, cornerRadius, 0f, false, true, tipX - ux * tipTrim, cy + uy * tipTrim)
        lineTo(baseX + ux * baseTrim, bottomY - uy * baseTrim)
        arcTo(cornerRadius, cornerRadius, 0f, false, true, baseX, bottomY - baseTrim)
        close()
    }

    private fun PathBuilder.addFivePointStar(cx: Float, cy: Float, outerR: Float, innerR: Float) {
        for (i in 0 until 10) {
            val angle = (-90.0 + i * 36.0) * PI / 180.0
            val r = if (i % 2 == 0) outerR else innerR
            val x = cx + (r * cos(angle)).toFloat()
            val y = cy + (r * sin(angle)).toFloat()
            if (i == 0) moveTo(x, y) else lineTo(x, y)
        }
        close()
    }

    private fun PathBuilder.addRoundedFivePointStar(
        cx: Float,
        cy: Float,
        outerR: Float,
        innerR: Float,
        outerFillet: Float,
        innerFillet: Float,
    ) {
        val pts = Array(10) { i ->
            val angle = (-90.0 + i * 36.0) * PI / 180.0
            val r = if (i % 2 == 0) outerR else innerR
            Pair(cx + (r * cos(angle)).toFloat(), cy + (r * sin(angle)).toFloat())
        }
        for (i in 0 until 10) {
            val prev = pts[(i + 9) % 10]
            val curr = pts[i]
            val next = pts[(i + 1) % 10]
            val fillet = if (i % 2 == 0) outerFillet else innerFillet
            val v1x = prev.first - curr.first
            val v1y = prev.second - curr.second
            val d1 = kotlin.math.hypot(v1x.toDouble(), v1y.toDouble()).toFloat().coerceAtLeast(1e-4f)
            val v2x = next.first - curr.first
            val v2y = next.second - curr.second
            val d2 = kotlin.math.hypot(v2x.toDouble(), v2y.toDouble()).toFloat().coerceAtLeast(1e-4f)

            val p1x = curr.first + v1x / d1 * fillet
            val p1y = curr.second + v1y / d1 * fillet
            val p2x = curr.first + v2x / d2 * fillet
            val p2y = curr.second + v2y / d2 * fillet

            if (i == 0) moveTo(p1x, p1y) else lineTo(p1x, p1y)
            quadTo(curr.first, curr.second, p2x, p2y)
        }
        close()
    }

    private fun PathBuilder.addLosslessWave(startX: Float) {
        // Authentic Apple Music ALAC single-cycle wave (left-up crest -> diagonal descent -> right-down trough)
        moveTo(startX, 8.2f)
        curveTo(startX + 1.1f, 3.0f, startX + 2.4f, 1.5f, startX + 4.2f, 1.5f)
        curveTo(startX + 6.7f, 1.5f, startX + 7.9f, 12.5f, startX + 10.4f, 12.5f)
        curveTo(startX + 12.2f, 12.5f, startX + 13.5f, 11.0f, startX + 14.6f, 5.8f)
    }

    private fun PathBuilder.addCompactSpeakerBody(originX: Float, centerY: Float) {
        val left = originX
        val bodyRight = originX + 3.6f
        val coneRight = originX + 10.6f
        val bodyHalfH = 2.65f
        val coneHalfH = 6.35f
        moveTo(left + 1.1f, centerY - bodyHalfH)
        horizontalLineTo(bodyRight)
        lineTo(coneRight - 1.35f, centerY - coneHalfH)
        curveTo(coneRight - 0.55f, centerY - coneHalfH - 0.45f, coneRight, centerY - coneHalfH + 0.15f, coneRight, centerY - coneHalfH + 1.05f)
        verticalLineTo(centerY + coneHalfH - 1.05f)
        curveTo(coneRight, centerY + coneHalfH - 0.15f, coneRight - 0.55f, centerY + coneHalfH + 0.45f, coneRight - 1.35f, centerY + coneHalfH)
        lineTo(bodyRight, centerY + bodyHalfH)
        horizontalLineTo(left + 1.1f)
        arcTo(1.1f, 1.1f, 0f, false, true, left, centerY + bodyHalfH - 1.1f)
        verticalLineTo(centerY - bodyHalfH + 1.1f)
        arcTo(1.1f, 1.1f, 0f, false, true, left + 1.1f, centerY - bodyHalfH)
        close()
    }

    private fun PathBuilder.addLyricsBubbleOutline(
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        cornerR: Float,
        tailTipX: Float,
        tailTipY: Float,
        tailJoinRightX: Float,
        tailJoinLeftX: Float,
        tipScale: Float = 1.0f,
    ) {
        moveTo(left + cornerR, top)
        horizontalLineTo(right - cornerR)
        arcTo(cornerR, cornerR, 0f, false, true, right, top + cornerR)
        verticalLineTo(bottom - cornerR)
        arcTo(cornerR, cornerR, 0f, false, true, right - cornerR, bottom)
        horizontalLineTo(tailJoinRightX)
        // Smooth speech-bubble tail descending to rounded tip on lower-left
        lineTo(tailTipX + 0.55f * tipScale, tailTipY - 0.25f * tipScale)
        quadTo(
            tailTipX - 0.35f * tipScale,
            tailTipY + 0.40f * tipScale,
            tailTipX - 0.20f * tipScale,
            tailTipY - 0.65f * tipScale,
        )
        lineTo(tailJoinLeftX, bottom)
        horizontalLineTo(left + cornerR)
        arcTo(cornerR, cornerR, 0f, false, true, left, bottom - cornerR)
        verticalLineTo(top + cornerR)
        arcTo(cornerR, cornerR, 0f, false, true, left + cornerR, top)
        close()
    }

    private fun PathBuilder.addTwinQuoteMarks(
        cxLeft: Float,
        cxRight: Float,
        cy: Float,
        scale: Float,
    ) {
        addSingleQuoteMark(cx = cxLeft, cy = cy, s = scale)
        addSingleQuoteMark(cx = cxRight, cy = cy, s = scale)
    }

    private fun PathBuilder.addSingleQuoteMark(cx: Float, cy: Float, s: Float) {
        // Bold teardrop/comma '9' quotation glyph matching SF `quote.bubble`
        val r = 1.68f * s
        moveTo(cx, cy - r)
        curveTo(cx + r * 1.05f, cy - r, cx + r * 1.10f, cy - r * 0.1f, cx + r * 1.05f, cy + r * 0.55f)
        curveTo(cx + r * 0.92f, cy + r * 1.85f, cx - r * 0.05f, cy + r * 2.45f, cx - r * 0.85f, cy + r * 2.65f)
        curveTo(cx - r * 1.15f, cy + r * 2.72f, cx - r * 1.35f, cy + r * 2.38f, cx - r * 1.05f, cy + r * 2.08f)
        curveTo(cx - r * 0.45f, cy + r * 1.55f, cx - r * 0.15f, cy + r * 1.12f, cx - r * 0.12f, cy + r * 0.72f)
        curveTo(cx - r * 0.95f, cy + r * 0.68f, cx - r * 1.05f, cy - r * 0.10f, cx - r * 1.05f, cy - r * 0.10f)
        curveTo(cx - r * 1.05f, cy - r * 0.65f, cx - r * 0.62f, cy - r, cx, cy - r)
        close()
    }

    private fun PathBuilder.addOpenBottomArc(
        cx: Float,
        cy: Float,
        radius: Float,
        halfBottomGapDeg: Float,
    ) {
        // Screen angles: 0 deg = right, 90 deg = bottom, 180 deg = left, 270 deg = top
        // Start at bottom-left (90 + gap), sweep clockwise over the top to bottom-right (90 - gap)
        val startRad = (90.0 + halfBottomGapDeg) * PI / 180.0
        val endRad = (90.0 - halfBottomGapDeg) * PI / 180.0
        val sx = cx + (radius * cos(startRad)).toFloat()
        val sy = cy + (radius * sin(startRad)).toFloat()
        val ex = cx + (radius * cos(endRad)).toFloat()
        val ey = cy + (radius * sin(endRad)).toFloat()
        moveTo(sx, sy)
        arcTo(
            horizontalEllipseRadius = radius,
            verticalEllipseRadius = radius,
            theta = 0f,
            isMoreThanHalf = true,
            isPositiveArc = true,
            x1 = ex,
            y1 = ey,
        )
    }
}
