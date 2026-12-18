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

    internal const val DOLBY_ATMOS_VIEWPORT_WIDTH: Float = 488f
    internal const val DOLBY_ATMOS_VIEWPORT_HEIGHT: Float = 67.3871f
    internal const val DOLBY_ATMOS_ASPECT_RATIO: Float =
        DOLBY_ATMOS_VIEWPORT_WIDTH / DOLBY_ATMOS_VIEWPORT_HEIGHT
    internal const val DOLBY_ATMOS_CAP_HEIGHT_FRACTION: Float =
        50.779f / DOLBY_ATMOS_VIEWPORT_HEIGHT
    internal const val DOLBY_ATMOS_OPTICAL_CENTER_OFFSET_FRACTION: Float =
        (1f - DOLBY_ATMOS_CAP_HEIGHT_FRACTION) * 0.5f

    internal data class DolbyAtmosWordmarkMetrics(
        val widthDp: Float,
        val heightDp: Float,
        val verticalOffsetDp: Float,
    )

    /**
     * Computes aspect-locked dimensions and downward optical-center offset for
     * [DolbyAtmosWordmark] relative to sibling text at [referenceFontSizeSp] under [fontScale].
     * Scaling with clamped [fontScale] keeps `DD Dolby Atmos` proportional to sibling timestamps,
     * album metadata years, and status chips across system font sizes while shifting down to
     * compensate for the `'y'` descender so `DD` and capitals share the text centerline.
     */
    internal fun computeDolbyAtmosWordmarkMetrics(
        referenceFontSizeSp: Float,
        fontScale: Float,
        heightToFontRatio: Float,
        extraBaselineBiasFraction: Float = 0f,
        maxFontScale: Float = 1.4f,
    ): DolbyAtmosWordmarkMetrics {
        val clampedScale = fontScale.coerceIn(0.85f, maxFontScale)
        val heightDp = referenceFontSizeSp * clampedScale * heightToFontRatio
        val widthDp = heightDp * DOLBY_ATMOS_ASPECT_RATIO
        val verticalOffsetDp =
            heightDp * (DOLBY_ATMOS_OPTICAL_CENTER_OFFSET_FRACTION + extraBaselineBiasFraction)
        return DolbyAtmosWordmarkMetrics(
            widthDp = widthDp,
            heightDp = heightDp,
            verticalOffsetDp = verticalOffsetDp,
        )
    }

    /**
     * Full horizontal Dolby Atmos vector wordmark (`DD Dolby Atmos`, `488 × 67.3871` viewport,
     * aspect `7.2417`, cap-height `0..50.779` = `75.35%` of total height with `'y'` descender
     * extending to `67.39`).
     */
    val DolbyAtmosWordmark: ImageVector by lazy {
        iconBuilder(
            name = "NpDolbyAtmosWordmark",
            viewportW = DOLBY_ATMOS_VIEWPORT_WIDTH,
            viewportH = DOLBY_ATMOS_VIEWPORT_HEIGHT,
        ).apply {
            path(
                fill = SolidColor(Color.Black),
                pathFillType = PathFillType.NonZero,
            ) {
                moveTo(438.366f, 14.7226f)
                curveTo(448.924f, 14.7226f, 456.468f, 22.2823f, 456.468f, 32.743f)
                curveTo(456.468f, 43.1708f, 448.889f, 50.8303f, 438.366f, 50.8303f)
                curveTo(427.899f, 50.8303f, 420.332f, 43.1596f, 420.332f, 32.743f)
                curveTo(420.332f, 22.2934f, 427.865f, 14.7226f, 438.366f, 14.7226f)
                close()
                moveTo(475.3f, 14.7564f)
                curveTo(480.474f, 14.7564f, 484.908f, 16.9514f, 487.186f, 20.8212f)
                lineTo(487.879f, 21.9974f)
                lineTo(482.607f, 25.7608f)
                lineTo(481.779f, 24.3587f)
                curveTo(480.453f, 22.1118f, 478.062f, 20.7747f, 475.165f, 20.7747f)
                curveTo(471.891f, 20.7747f, 469.568f, 22.274f, 469.568f, 24.7478f)
                curveTo(469.568f, 26.9486f, 470.815f, 27.9637f, 475.049f, 29.0062f)
                lineTo(475.783f, 29.1804f)
                lineTo(476.606f, 29.3659f)
                curveTo(484.242f, 31.1196f, 488f, 34.1908f, 488f, 39.7931f)
                curveTo(488f, 46.7862f, 482.451f, 50.7965f, 475.098f, 50.7965f)
                curveTo(469.644f, 50.7965f, 464.786f, 48.5086f, 461.911f, 44.2724f)
                lineTo(461.097f, 43.0733f)
                lineTo(466.453f, 39.2145f)
                lineTo(467.305f, 40.5375f)
                curveTo(468.932f, 43.067f, 471.899f, 44.7099f, 475.098f, 44.7099f)
                curveTo(478.918f, 44.7099f, 481.369f, 43.0438f, 481.369f, 40.0629f)
                curveTo(481.369f, 37.8773f, 479.955f, 36.9297f, 475.236f, 35.6504f)
                lineTo(473.453f, 35.1781f)
                lineTo(472.681f, 34.967f)
                lineTo(472.049f, 34.7856f)
                curveTo(469.59f, 34.0624f, 467.962f, 33.3574f, 466.527f, 32.2796f)
                curveTo(464.274f, 30.5882f, 463.072f, 28.2053f, 463.072f, 25.0182f)
                curveTo(463.072f, 18.5338f, 468.342f, 14.7564f, 475.3f, 14.7564f)
                close()
                moveTo(362.094f, 14.7226f)
                lineTo(368.63f, 14.7226f)
                lineTo(368.764f, 16.4931f)
                curveTo(368.783f, 16.7726f, 368.802f, 17.0841f, 368.82f, 17.4172f)
                lineTo(368.886f, 18.7699f)
                lineTo(369.119f, 18.5349f)
                curveTo(371.473f, 16.2074f, 374.665f, 14.7931f, 378.001f, 14.7252f)
                lineTo(378.253f, 14.7226f)
                curveTo(382.78f, 14.7226f, 386.261f, 16.5873f, 388.424f, 20.3016f)
                lineTo(388.516f, 20.4619f)
                lineTo(388.612f, 20.322f)
                curveTo(391.079f, 16.7947f, 394.881f, 14.8017f, 399.449f, 14.7249f)
                lineTo(399.724f, 14.7226f)
                curveTo(408.211f, 14.7226f, 412.898f, 20.4827f, 412.898f, 29.3015f)
                lineTo(412.897f, 50.7819f)
                lineTo(406.266f, 50.7819f)
                lineTo(406.266f, 30.6507f)
                curveTo(406.266f, 24.2818f, 403.961f, 20.7402f, 399.184f, 20.7402f)
                curveTo(394.024f, 20.7402f, 390.886f, 25.2398f, 390.886f, 32.067f)
                lineTo(390.886f, 50.7819f)
                lineTo(384.188f, 50.7819f)
                lineTo(384.188f, 29.9761f)
                curveTo(384.188f, 23.6973f, 382.377f, 20.7402f, 377.645f, 20.7402f)
                curveTo(372.943f, 20.7402f, 369.213f, 25.1796f, 369.213f, 32.4726f)
                lineTo(369.213f, 50.7819f)
                lineTo(362.514f, 50.7819f)
                lineTo(362.513f, 23.7323f)
                lineTo(362.507f, 23.0687f)
                curveTo(362.501f, 22.4952f, 362.491f, 21.8769f, 362.477f, 21.259f)
                lineTo(362.456f, 20.3989f)
                lineTo(362.437f, 19.7476f)
                curveTo(362.39f, 18.3216f, 362.328f, 17.1453f, 362.252f, 16.3567f)
                lineTo(362.094f, 14.7226f)
                close()
                moveTo(344.588f, 0f)
                lineTo(344.588f, 14.7219f)
                lineTo(353.568f, 14.7226f)
                lineTo(353.568f, 20.8085f)
                lineTo(344.588f, 20.8078f)
                lineTo(344.588f, 40.3174f)
                curveTo(344.588f, 43.5699f, 345.532f, 44.5872f, 347.942f, 44.6266f)
                lineTo(348.092f, 44.6278f)
                curveTo(349.129f, 44.6278f, 350.331f, 44.3508f, 351.304f, 43.893f)
                lineTo(353.29f, 42.959f)
                lineTo(353.703f, 49.432f)
                lineTo(352.653f, 49.8138f)
                curveTo(350.897f, 50.4525f, 349.106f, 50.7812f, 347.146f, 50.7812f)
                curveTo(341.715f, 50.7812f, 337.957f, 47.5087f, 337.957f, 41.1941f)
                lineTo(337.957f, 20.8078f)
                lineTo(331.34f, 20.8085f)
                lineTo(331.34f, 14.7226f)
                lineTo(337.889f, 14.7219f)
                lineTo(337.889f, 0f)
                lineTo(344.588f, 0f)
                close()
                moveTo(310.021f, 0.0337994f)
                lineTo(331.613f, 50.7812f)
                lineTo(324.11f, 50.7812f)
                lineTo(318.708f, 37.8944f)
                lineTo(295.105f, 37.8944f)
                lineTo(289.704f, 50.7812f)
                lineTo(282.183f, 50.7812f)
                lineTo(304.205f, 0.0337994f)
                lineTo(310.021f, 0.0337994f)
                close()
                moveTo(438.366f, 20.8761f)
                curveTo(431.623f, 20.8761f, 427.098f, 25.795f, 427.098f, 32.743f)
                curveTo(427.098f, 39.6735f, 431.608f, 44.5423f, 438.366f, 44.5423f)
                curveTo(445.182f, 44.5423f, 449.702f, 39.6823f, 449.702f, 32.743f)
                curveTo(449.702f, 25.7861f, 445.167f, 20.8761f, 438.366f, 20.8761f)
                close()
                moveTo(306.995f, 9.45455f)
                lineTo(297.774f, 31.4043f)
                lineTo(316.052f, 31.4043f)
                lineTo(306.995f, 9.45455f)
                close()
                moveTo(243.197f, 15.5677f)
                lineTo(253.043f, 37.6871f)
                lineTo(262.889f, 15.5677f)
                lineTo(271.625f, 15.5677f)
                lineTo(251.714f, 60.0269f)
                curveTo(249.451f, 65.0942f, 243.484f, 67.3871f, 238.426f, 65.1324f)
                lineTo(235.605f, 63.8748f)
                lineTo(238.834f, 56.6344f)
                lineTo(240.09f, 57.1942f)
                curveTo(241.999f, 58.045f, 244.252f, 57.2257f, 245.175f, 55.3582f)
                lineTo(245.351f, 54.97f)
                lineTo(248.676f, 47.4901f)
                lineTo(234.463f, 15.5677f)
                lineTo(243.197f, 15.5677f)
                close()
                moveTo(188.408f, 0.043567f)
                lineTo(188.408f, 50.8392f)
                lineTo(180.412f, 50.8392f)
                lineTo(180.412f, 0.043567f)
                lineTo(188.408f, 0.043567f)
                close()
                moveTo(205.308f, 0.043567f)
                lineTo(205.308f, 18.5486f)
                lineTo(205.33f, 18.5344f)
                curveTo(208.11f, 16.6726f, 211.359f, 15.6312f, 214.76f, 15.5616f)
                lineTo(215.125f, 15.5579f)
                curveTo(224.859f, 15.5579f, 232.775f, 23.4678f, 232.775f, 33.1937f)
                curveTo(232.775f, 42.919f, 224.859f, 50.8294f, 215.125f, 50.8294f)
                curveTo(211.713f, 50.8294f, 208.443f, 49.8521f, 205.629f, 48.0486f)
                lineTo(205.309f, 47.838f)
                lineTo(205.309f, 50.8392f)
                lineTo(197.298f, 50.8392f)
                lineTo(197.298f, 0.043567f)
                lineTo(205.308f, 0.043567f)
                close()
                moveTo(155.619f, 15.5558f)
                curveTo(165.352f, 15.5558f, 173.268f, 23.4658f, 173.268f, 33.1916f)
                curveTo(173.268f, 42.9173f, 165.352f, 50.8273f, 155.619f, 50.8273f)
                curveTo(145.885f, 50.8273f, 137.968f, 42.9175f, 137.968f, 33.1916f)
                curveTo(137.968f, 23.4656f, 145.885f, 15.5558f, 155.619f, 15.5558f)
                close()
                moveTo(107.076f, 0.0344681f)
                curveTo(121.077f, 0.0344681f, 132.469f, 11.4164f, 132.469f, 25.4064f)
                curveTo(132.469f, 39.397f, 121.078f, 50.779f, 107.076f, 50.779f)
                lineTo(88.686f, 50.779f)
                lineTo(88.686f, 0.0344681f)
                lineTo(107.076f, 0.0344681f)
                close()
                moveTo(72.0894f, 0.035168f)
                lineTo(72.0894f, 50.779f)
                lineTo(64.4745f, 50.779f)
                curveTo(50.4853f, 50.779f, 39.0823f, 39.3852f, 39.0823f, 25.4071f)
                curveTo(39.0823f, 11.429f, 50.4853f, 0.035168f, 64.4745f, 0.035168f)
                lineTo(72.0894f, 0.035168f)
                close()
                moveTo(7.61556f, 0.035168f)
                curveTo(21.6048f, 0.035168f, 33.0078f, 11.429f, 33.0078f, 25.4071f)
                curveTo(33.0078f, 39.3852f, 21.6048f, 50.779f, 7.61556f, 50.779f)
                lineTo(0f, 50.779f)
                lineTo(0f, 0.035168f)
                lineTo(7.61556f, 0.035168f)
                close()
                moveTo(215.125f, 22.7768f)
                curveTo(210.645f, 22.7768f, 206.698f, 25.6649f, 205.3f, 29.8614f)
                curveTo(204.947f, 30.9196f, 204.764f, 32.0157f, 204.764f, 33.1293f)
                curveTo(204.764f, 34.2369f, 204.947f, 35.3315f, 205.3f, 36.3902f)
                curveTo(206.698f, 40.588f, 210.627f, 43.4824f, 215.125f, 43.4824f)
                curveTo(220.833f, 43.4824f, 225.486f, 38.8524f, 225.486f, 33.1293f)
                curveTo(225.486f, 27.4488f, 220.81f, 22.7768f, 215.125f, 22.7768f)
                close()
                moveTo(155.619f, 22.774f)
                curveTo(149.911f, 22.774f, 145.257f, 27.4044f, 145.257f, 33.1272f)
                curveTo(145.257f, 38.8308f, 149.891f, 43.4803f, 155.619f, 43.4803f)
                curveTo(161.326f, 43.4803f, 165.98f, 38.85f, 165.98f, 33.1272f)
                curveTo(165.98f, 27.4464f, 161.303f, 22.774f, 155.619f, 22.774f)
                close()
                moveTo(107.076f, 8.0247f)
                lineTo(96.6826f, 8.024f)
                lineTo(96.6826f, 42.7881f)
                lineTo(107.076f, 42.7888f)
                curveTo(116.66f, 42.7888f, 124.472f, 34.9825f, 124.472f, 25.4064f)
                curveTo(124.472f, 15.8309f, 116.659f, 8.0247f, 107.076f, 8.0247f)
                close()
            }
        }.build()
    }

    /**
     * Unified Apple Music Lossless triple-wave emblem (`150×79` tight-cropped aspect),
     * delegating directly to [AmIcons.LosslessBadge] as the single source of truth.
     */
    val Lossless: ImageVector
        get() = AmIcons.LosslessBadge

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

    /**
     * Circular counter-clockwise arrow arc (`gobackward`) for podcast `-15s` rewind control.
     * Sized to frame centered tabular `15` numerals cleanly inside the `68.dp` transport button.
     */
    val SkipBackCircularArrow: ImageVector by lazy {
        iconBuilder("NpSkipBackCircularArrow").apply {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2.05f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                // Start near 11:30, sweep clockwise ~305° to ~9:30 (leaving top-left arrowhead gap)
                moveTo(10.8f, 4.15f)
                arcTo(
                    horizontalEllipseRadius = 8.15f,
                    verticalEllipseRadius = 8.15f,
                    theta = 0f,
                    isMoreThanHalf = true,
                    isPositiveArc = true,
                    x1 = 4.25f,
                    y1 = 9.55f,
                )
                // Arrowhead pointing counter-clockwise at top
                moveTo(10.8f, 4.15f)
                lineTo(13.85f, 1.85f)
                moveTo(10.8f, 4.15f)
                lineTo(13.45f, 7.05f)
            }
        }.build()
    }

    /**
     * Circular clockwise arrow arc (`goforward`) for podcast `+30s` fast-forward control.
     * Sized to frame centered tabular `30` numerals cleanly inside the `68.dp` transport button.
     */
    val SkipForwardCircularArrow: ImageVector by lazy {
        iconBuilder("NpSkipForwardCircularArrow").apply {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2.05f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                // Start near 12:30, sweep counter-clockwise ~305° to ~2:30 (leaving top-right arrowhead gap)
                moveTo(13.2f, 4.15f)
                arcTo(
                    horizontalEllipseRadius = 8.15f,
                    verticalEllipseRadius = 8.15f,
                    theta = 0f,
                    isMoreThanHalf = true,
                    isPositiveArc = false,
                    x1 = 19.75f,
                    y1 = 9.55f,
                )
                // Arrowhead pointing clockwise at top
                moveTo(13.2f, 4.15f)
                lineTo(10.15f, 1.85f)
                moveTo(13.2f, 4.15f)
                lineTo(10.55f, 7.05f)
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
