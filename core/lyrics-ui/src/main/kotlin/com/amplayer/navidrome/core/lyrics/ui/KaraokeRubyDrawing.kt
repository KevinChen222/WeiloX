package com.amplayer.navidrome.core.lyrics.ui

import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.text.drawText
import com.amplayer.navidrome.core.lyrics.physics.LyricsPhysicsMath
import com.amplayer.navidrome.core.lyrics.physics.MutableKaraokeOpticalBloom

internal const val RUBY_SUNG_ALPHA_SCALE: Float = 0.90f
internal const val RUBY_UNSUNG_ALPHA_SCALE: Float = 0.92f

/**
 * Provides the active pronunciation toggle (`lyrics_toggle_romanization`) down to [KaraokeWordText]
 * without expanding composable parameter counts.
 */
internal val LocalLyricsShowRomanization = compositionLocalOf { false }

internal fun rubyTintColor(
    baseColor: Color,
    alphaScale: Float = RUBY_SUNG_ALPHA_SCALE,
): Color = baseColor.copy(alpha = (baseColor.alpha * alphaScale).coerceIn(0f, 1f))

internal const val RUBY_SWEEP_FEATHER_SCALE: Float = 0.45f

internal fun rubySweepFeatherPx(sweepFeatherPx: Float): Float =
    (sweepFeatherPx * RUBY_SWEEP_FEATHER_SCALE).coerceAtLeast(1f)

/**
 * Pure sweep-center mapping for a single ruby span `[0, rubyWidth]` matching the exact
 * [rubyFeatherPx] compiled into the ruby sweep shader so highlighting is C0-continuous from
 * 0% at `word.sweepStartMs` to 100% at `word.sweepEndMs`.
 */
internal fun computeRubySweepCenterX(
    rubyWidth: Float,
    rubyFeatherPx: Float,
    wordProgress01: Float,
    isRtl: Boolean,
): Float {
    val safeWidth = rubyWidth.coerceAtLeast(0f)
    val feather = rubyFeatherPx.coerceAtLeast(1f)
    val halfFeather = feather * 0.5f
    val p = wordProgress01.coerceIn(0f, 1f)
    return if (isRtl) {
        (safeWidth + halfFeather) - (safeWidth + feather) * p
    } else {
        -halfFeather + (safeWidth + feather) * p
    }
}

internal fun DrawScope.drawPreparedLineSolid(
    prepared: PreparedKaraokeLine,
    baseColor: Color,
    rubyColor: Color = rubyTintColor(baseColor, RUBY_SUNG_ALPHA_SCALE),
    liftOffsetY: Float = 0f,
) {
    val rows = prepared.rows
    for (r in rows.indices) {
        val words = rows[r].words
        for (w in words.indices) {
            val word = words[w]
            drawText(
                textLayoutResult = word.layout,
                color = baseColor,
                topLeft = Offset(word.x, word.y + liftOffsetY),
                shadow = Shadow.None,
            )
            val ruby = word.ruby ?: continue
            drawText(
                textLayoutResult = ruby.layout,
                color = rubyColor,
                topLeft = Offset(ruby.x, ruby.y + liftOffsetY),
                shadow = Shadow.None,
            )
        }
    }
}

internal fun DrawScope.drawPreparedLineExiting(
    prepared: PreparedKaraokeLine,
    baseInactive: Color,
    exitingSungColor: Color,
    settledLiftPx: Float,
    exitFade: Float,
    posMs: Long,
) {
    val rubyInactive = rubyTintColor(baseInactive, RUBY_UNSUNG_ALPHA_SCALE)
    val rubyExiting = rubyTintColor(exitingSungColor, RUBY_SUNG_ALPHA_SCALE)
    val rows = prepared.rows
    for (r in rows.indices) {
        val words = rows[r].words
        for (w in words.indices) {
            val word = words[w]
            val wasReached = posMs >= word.sweepStartMs
            val dy = if (wasReached) settledLiftPx * exitFade else 0f
            drawText(
                textLayoutResult = word.layout,
                color = if (wasReached) exitingSungColor else baseInactive,
                topLeft = Offset(word.x, word.y + dy),
                shadow = Shadow.None,
            )
            val ruby = word.ruby ?: continue
            drawText(
                textLayoutResult = ruby.layout,
                color = if (wasReached) rubyExiting else rubyInactive,
                topLeft = Offset(ruby.x, ruby.y + dy),
                shadow = Shadow.None,
            )
        }
    }
}

internal fun DrawScope.drawKaraokeWordRuby(
    word: PreparedKaraokeWord,
    positionMs: Long,
    liftDeltaY: Float,
    rubySungColor: Color,
    rubyUnsungColor: Color,
    rubyFeatherPx: Float,
    isRtl: Boolean,
    rubySweepShaderPool: KaraokeSweepShaderPool?,
) {
    val ruby = word.ruby ?: return
    val topLeft = Offset(ruby.x, ruby.y + liftDeltaY)
    when {
        positionMs <= word.sweepStartMs -> {
            drawText(
                textLayoutResult = ruby.layout,
                color = rubyUnsungColor,
                topLeft = topLeft,
                shadow = Shadow.None,
            )
        }
        positionMs >= word.sweepEndMs || rubySweepShaderPool == null -> {
            drawText(
                textLayoutResult = ruby.layout,
                color = rubySungColor,
                topLeft = topLeft,
                shadow = Shadow.None,
            )
        }
        else -> {
            val progress = LyricsPhysicsMath.wordSweepProgress(
                positionMs = positionMs,
                startTimeMs = word.sweepStartMs,
                endTimeMs = word.sweepEndMs,
            )
            val localCenterX = computeRubySweepCenterX(ruby.width, rubyFeatherPx, progress, isRtl)
            val brush = rubySweepShaderPool.acquireBrush(localCenterX)
            drawText(
                textLayoutResult = ruby.layout,
                brush = brush,
                topLeft = topLeft,
                alpha = 1f,
                shadow = Shadow.None,
            )
        }
    }
}

internal fun DrawScope.drawKaraokeOpticalBloom(
    bloom: MutableKaraokeOpticalBloom,
    unitBloomBrush: Brush,
) {
    withTransform({
        translate(left = bloom.centerX, top = bloom.centerY)
        scale(scaleX = bloom.radiusX, scaleY = bloom.radiusY, pivot = Offset.Zero)
    }) {
        drawCircle(
            brush = unitBloomBrush,
            radius = 1f,
            center = Offset.Zero,
            alpha = bloom.alpha,
        )
    }
}
