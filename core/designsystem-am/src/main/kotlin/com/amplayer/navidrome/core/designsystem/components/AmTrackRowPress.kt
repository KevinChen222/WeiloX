package com.amplayer.navidrome.core.designsystem.components

import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * iOS / MeiloX-style row press indication: instant full-bounds `12%` highlight on touch-down
 * followed by a crisp `120ms LinearOutSlowInEasing` release fade, eliminating Material circular ripples.
 */
@Composable
fun amTrackRowPressIndication(
    tint: Color = AmTheme.colors.labelPrimary,
    alpha: Float = 0.11f,
): IndicationNodeFactory {
    val fill = tint.copy(alpha = alpha.coerceIn(0f, 1f))
    return remember(fill) { AmTrackRowPressIndication(fill) }
}

private data class AmTrackRowPressIndication(
    val color: Color,
) : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode =
        AmTrackRowPressNode(interactionSource, color)
}

private class AmTrackRowPressNode(
    private val interactionSource: InteractionSource,
    private val color: Color,
) : Modifier.Node(), DrawModifierNode {
    private val activePresses = mutableSetOf<PressInteraction.Press>()
    private var highlightOpacity by mutableFloatStateOf(0f)
    private var releaseJob: Job? = null

    override fun onAttach() {
        coroutineScope.launch {
            interactionSource.interactions.collect { interaction ->
                when (interaction) {
                    is PressInteraction.Press -> {
                        activePresses += interaction
                        releaseJob?.cancel()
                        highlightOpacity = 1f
                    }
                    is PressInteraction.Release -> fadeOut(interaction.press)
                    is PressInteraction.Cancel -> fadeOut(interaction.press)
                }
            }
        }
    }

    override fun onReset() = clear()
    override fun onDetach() = clear()

    private fun fadeOut(press: PressInteraction.Press) {
        if (!activePresses.remove(press) || activePresses.isNotEmpty()) return
        releaseJob = coroutineScope.launch {
            animate(
                initialValue = highlightOpacity,
                targetValue = 0f,
                animationSpec = tween(durationMillis = 120, easing = LinearOutSlowInEasing),
            ) { value, _ ->
                highlightOpacity = value
            }
        }
    }

    private fun clear() {
        activePresses.clear()
        releaseJob?.cancel()
        releaseJob = null
        highlightOpacity = 0f
    }

    override fun ContentDrawScope.draw() {
        if (highlightOpacity > 0.001f) {
            drawRect(color = color, alpha = highlightOpacity)
        }
        drawContent()
    }
}
