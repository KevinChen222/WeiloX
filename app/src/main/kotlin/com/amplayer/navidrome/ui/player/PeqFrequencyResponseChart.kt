package com.amplayer.navidrome.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.designsystem.theme.AmDarkColors
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.core.model.ParametricEqSettings
import kotlin.math.hypot
import ui.feice.mochi.basic.Text
import ui.feice.mochi.shape.MochiRoundedRectangle
import ui.feice.mochi.theme.MochiTheme

private val EqChartGridFreqsHz = listOf(60.0, 250.0, 1_000.0, 4_000.0, 16_000.0)
private val EqChartGridLabels = listOf("60", "250", "1k", "4k", "16k")
private val EqChartShape: Shape by lazy(LazyThreadSafetyMode.PUBLICATION) {
    MochiRoundedRectangle(16.dp)
}

@Composable
internal fun PeqFrequencyResponseChart(
    peq: ParametricEqSettings,
    active: Boolean,
    selectedBandIndex: Int?,
    onDarkGlass: Boolean,
    onSelectBand: (Int) -> Unit,
) {
    val amColors = AmTheme.colors
    val curveDb = remember(peq.bands, peq.preampDb) {
        HifiDspUiReducer.computePeqResponseCurveDb(peq, sampleCount = 88)
    }
    val chartBg = when {
        onDarkGlass -> Color.Black.copy(alpha = 0.28f)
        amColors.isOled -> Color(0xFF141418)
        amColors.isDark -> Color(0xFF1C1C20)
        else -> amColors.bgGroupedPrimary
    }
    val chartBorder = when {
        onDarkGlass -> Color.White.copy(alpha = 0.14f)
        amColors.isDark -> Color.White.copy(alpha = 0.10f)
        else -> amColors.separatorHairline.copy(alpha = 0.45f)
    }
    val gridColor = when {
        onDarkGlass -> Color.White.copy(alpha = 0.12f)
        amColors.isDark -> Color.White.copy(alpha = 0.10f)
        else -> Color.Black.copy(alpha = 0.08f)
    }
    val zeroLineColor = when {
        onDarkGlass -> Color.White.copy(alpha = 0.28f)
        amColors.isDark -> Color.White.copy(alpha = 0.22f)
        else -> Color.Black.copy(alpha = 0.18f)
    }
    val curveColor = when {
        !active -> if (onDarkGlass || amColors.isDark) Color.White.copy(alpha = 0.36f) else Color.Black.copy(alpha = 0.28f)
        onDarkGlass -> AmDarkColors.brandPrimary
        else -> amColors.brandPrimary
    }
    val labelColor = if (onDarkGlass) Color.White.copy(alpha = 0.56f) else amColors.labelTertiary
    val gridFractions = remember { EqChartGridFreqsHz.map(HifiDspUiReducer::normalizedLogFrequency) }
    val dashedEffect = remember { PathEffect.dashPathEffect(floatArrayOf(6f, 6f), 0f) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(EqChartShape)
            .background(chartBg, EqChartShape)
            .border(0.75.dp, chartBorder, EqChartShape)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.hifi_dsp_peq_curve_title),
                style = MochiTheme.textStyles.labelSmall.copy(fontWeight = FontWeight.Medium),
                color = labelColor,
            )
            Text(
                text = if (active) {
                    if (peq.bands.isEmpty()) {
                        stringResource(R.string.hifi_dsp_peq_curve_flat)
                    } else {
                        stringResource(R.string.hifi_dsp_peq_curve_active_bands, peq.bands.size)
                    }
                } else {
                    stringResource(R.string.hifi_dsp_peq_curve_off)
                },
                style = MochiTheme.textStyles.labelSmall.tabularNumbers.copy(fontWeight = FontWeight.SemiBold),
                color = if (active && peq.bands.isNotEmpty()) curveColor else labelColor,
            )
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(112.dp)
                .pointerInput(peq.bands, active) {
                    if (!active || peq.bands.isEmpty()) return@pointerInput
                    detectTapGestures { tapOffset ->
                        val w = size.width.toFloat().coerceAtLeast(1f)
                        val h = size.height.toFloat().coerceAtLeast(1f)
                        val padY = 8.dp.toPx()
                        val usableH = (h - padY * 2f).coerceAtLeast(1f)
                        var bestIdx = -1
                        var bestDist = 28.dp.toPx()
                        peq.bands.forEachIndexed { idx, band ->
                            val bx = HifiDspUiReducer.normalizedLogFrequency(band.frequencyHz) * w
                            val by = padY + (0.5f - (band.gainDb.toFloat() / 48f)) * usableH
                            val dist = hypot(tapOffset.x - bx, tapOffset.y - by)
                            if (dist < bestDist) {
                                bestDist = dist
                                bestIdx = idx
                            }
                        }
                        if (bestIdx >= 0) {
                            onSelectBand(bestIdx)
                        }
                    }
                }
                .drawWithCache {
                    val w = size.width.coerceAtLeast(1f)
                    val h = size.height.coerceAtLeast(1f)
                    val padY = 8.dp.toPx()
                    val usableH = (h - padY * 2f).coerceAtLeast(1f)
                    val zeroY = padY + usableH * 0.5f
                    val plus12Y = padY + usableH * 0.25f
                    val minus12Y = padY + usableH * 0.75f

                    val linePath = Path()
                    val fillPath = Path()
                    val n = curveDb.size
                    for (i in 0 until n) {
                        val x = (i.toFloat() / (n - 1).coerceAtLeast(1).toFloat()) * w
                        val y = padY + (0.5f - (curveDb[i] / 48f)) * usableH
                        if (i == 0) {
                            linePath.moveTo(x, y)
                            fillPath.moveTo(x, zeroY)
                            fillPath.lineTo(x, y)
                        } else {
                            linePath.lineTo(x, y)
                            fillPath.lineTo(x, y)
                        }
                    }
                    fillPath.lineTo(w, zeroY)
                    fillPath.close()

                    val fillBrush = Brush.verticalGradient(
                        colors = listOf(
                            curveColor.copy(alpha = 0.24f),
                            curveColor.copy(alpha = 0.03f),
                            curveColor.copy(alpha = 0.20f),
                        ),
                        startY = padY,
                        endY = h - padY,
                    )
                    val curveStroke = Stroke(
                        width = 2.2.dp.toPx(),
                        cap = StrokeCap.Round,
                        join = StrokeJoin.Round,
                    )
                    val gridStrokePx = 0.8.dp.toPx()
                    val dotRadiusPx = 4.dp.toPx()
                    val selectedDotRadiusPx = 6.dp.toPx()
                    val haloRadiusPx = 10.dp.toPx()

                    onDrawBehind {
                        // Horizontal dB guide lines (+12, 0, -12 dB)
                        drawLine(
                            color = gridColor,
                            start = Offset(0f, plus12Y),
                            end = Offset(w, plus12Y),
                            strokeWidth = gridStrokePx,
                            pathEffect = dashedEffect,
                        )
                        drawLine(
                            color = gridColor,
                            start = Offset(0f, minus12Y),
                            end = Offset(w, minus12Y),
                            strokeWidth = gridStrokePx,
                            pathEffect = dashedEffect,
                        )
                        drawLine(
                            color = zeroLineColor,
                            start = Offset(0f, zeroY),
                            end = Offset(w, zeroY),
                            strokeWidth = 1.dp.toPx(),
                        )

                        // Vertical log-frequency grid lines
                        gridFractions.forEach { frac ->
                            val gx = frac * w
                            drawLine(
                                color = gridColor,
                                start = Offset(gx, padY),
                                end = Offset(gx, h - padY),
                                strokeWidth = gridStrokePx,
                            )
                        }

                        // Filled response area + smooth stroke
                        drawPath(path = fillPath, brush = fillBrush)
                        drawPath(path = linePath, color = curveColor, style = curveStroke)

                        // Interactive band nodes
                        peq.bands.forEachIndexed { idx, band ->
                            val bx = HifiDspUiReducer.normalizedLogFrequency(band.frequencyHz) * w
                            val by = padY + (0.5f - (band.gainDb.toFloat() / 48f)) * usableH
                            val isSelected = selectedBandIndex == idx
                            if (isSelected) {
                                drawCircle(
                                    color = curveColor.copy(alpha = 0.24f),
                                    radius = haloRadiusPx,
                                    center = Offset(bx, by),
                                )
                            }
                            drawCircle(
                                color = curveColor,
                                radius = if (isSelected) selectedDotRadiusPx else dotRadiusPx,
                                center = Offset(bx, by),
                            )
                            drawCircle(
                                color = Color.White,
                                radius = if (isSelected) 2.6.dp.toPx() else 1.8.dp.toPx(),
                                center = Offset(bx, by),
                            )
                        }
                    }
                },
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            EqChartGridLabels.forEach { label ->
                Text(
                    text = label,
                    style = MochiTheme.textStyles.labelSmall.tabularNumbers,
                    color = labelColor,
                )
            }
        }
    }
}
