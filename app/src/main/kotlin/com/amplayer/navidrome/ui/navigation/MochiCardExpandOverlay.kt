package com.amplayer.navidrome.ui.navigation

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex

/** Allocation-free per-frame path/paint scratch reused by the Mochi card-expand draw layers. */
internal class MochiCardExpandDrawScratch {
    val containerClipPath = Path()
    val sharedClipPath = Path()
    val layerPaint = Paint().apply { blendMode = BlendMode.SrcOver }
}

/**
 * Draws the cover color fill + recorded source-row snapshot inside the scaled page coordinate space
 * (matching Mochi `NavGeometry.drawOver`), using a tight bounded `saveLayer` only while translucent.
 */
internal fun DrawScope.drawMochiCardExpandOver(
    frame: MochiCardExpandFrame,
    source: MochiCardExpandSourceHostGeometry,
    registry: MochiCardExpandRegistry?,
    scratch: MochiCardExpandDrawScratch,
) {
    if (frame.coverAlpha > 0.001f) {
        drawRect(frame.coverColor.copy(alpha = frame.coverColor.alpha * frame.coverAlpha))
    }
    val cardAlpha = frame.wideCardAlpha
    if (cardAlpha <= 0.001f) return
    val captured = registry?.activeSourceLayer(source.key, source.sourceId) ?: return
    val (sourceLayer, recordedSize) = captured
    if (recordedSize.width <= 0.5f || size.width <= 0.5f) return

    if (MochiCardExpandMath.isWideSource(source.rowRectInHost.width, size.width)) {
        drawRect(frame.coverColor.copy(alpha = frame.coverColor.alpha * cardAlpha))
    }

    val k = size.width / recordedSize.width
    if (cardAlpha >= 0.996f) {
        scale(k, pivot = Offset.Zero) { drawLayer(sourceLayer) }
    } else {
        val bounds = Rect(0f, 0f, size.width, (recordedSize.height * k).coerceAtMost(size.height))
        drawIntoCanvas { canvas ->
            scratch.layerPaint.alpha = cardAlpha
            canvas.saveLayer(bounds, scratch.layerPaint)
            try {
                scale(k, pivot = Offset.Zero) { drawLayer(sourceLayer) }
            } finally {
                canvas.restore()
            }
        }
    }
}

/**
 * Visual-only (`zIndex = 1f`, zero `pointerInput`) collapsing overlay for Mochi card-expand routes.
 * Replays the parked outgoing page's single-record [closingLayer] inside the morphing hardware
 * `RoundRect` container so Layer 0 is immediately scrollable at `t = 0ms`.
 */
@Composable
internal fun MochiCardExpandClosingOverlay(
    registry: MochiCardExpandRegistry?,
    closingLayer: GraphicsLayer,
    hasRecordedClosingLayer: () -> Boolean,
    readFrame: (Size) -> MochiCardExpandFrame,
    liveSourceProvider: () -> MochiCardExpandSourceHostGeometry,
    modifier: Modifier = Modifier,
) {
    val scratch = remember { MochiCardExpandDrawScratch() }
    Box(
        modifier = modifier
            .fillMaxSize()
            .zIndex(1f)
            .graphicsLayer {
                val frame = readFrame(size)
                shape = MochiCardExpandOutlineShape(frame.outline)
                clip = true
                alpha = frame.containerAlpha
            },
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val frame = readFrame(size)
                    transformOrigin = TransformOrigin(0f, 0f)
                    scaleX = frame.pageScale
                    scaleY = frame.pageScale
                    translationX = frame.rect.left
                    translationY = frame.rect.top
                }
                .drawBehind {
                    val frame = readFrame(size)
                    if (hasRecordedClosingLayer() && frame.coverAlpha < 0.996f) {
                        drawLayer(closingLayer)
                    }
                    drawMochiCardExpandOver(
                        frame = frame,
                        source = liveSourceProvider(),
                        registry = registry,
                        scratch = scratch,
                    )
                },
        )
    }
}

/**
 * Visual-only (`zIndex = 1.5f`, zero `pointerInput`) container-clipped shared-element flight layer.
 * Uses hardware `Path.addRoundRect` (`SkPath::isRRect`) instead of software G2 cubic masks so
 * 48dp -> 220dp playlist covers and row -> large/inline titles run lockstep at 120Hz.
 */
@Composable
internal fun MochiCardExpandSharedFlightOverlay(
    registry: MochiCardExpandRegistry?,
    statusBarTopPx: Float,
    readFrame: (Size) -> MochiCardExpandFrame,
    liveSourceProvider: () -> MochiCardExpandSourceHostGeometry,
    modifier: Modifier = Modifier,
) {
    val scratch = remember { MochiCardExpandDrawScratch() }
    Spacer(
        modifier = modifier
            .fillMaxSize()
            .zIndex(1.5f)
            .drawBehind {
                if (registry == null || size.width <= 1f || size.height <= 1f) return@drawBehind
                val currentSource = liveSourceProvider()
                val frame = readFrame(size)
                if (frame.containerAlpha <= 0.004f) return@drawBehind
                drawSharedSlotIfActive(
                    slot = MochiCardExpandSharedSlot.COVER,
                    source = currentSource,
                    frame = frame,
                    registry = registry,
                    statusBarTopPx = statusBarTopPx,
                    scratch = scratch,
                )
                drawSharedSlotIfActive(
                    slot = MochiCardExpandSharedSlot.TITLE,
                    source = currentSource,
                    frame = frame,
                    registry = registry,
                    statusBarTopPx = statusBarTopPx,
                    scratch = scratch,
                )
            },
    )
}

private fun DrawScope.drawSharedSlotIfActive(
    slot: MochiCardExpandSharedSlot,
    source: MochiCardExpandSourceHostGeometry,
    frame: MochiCardExpandFrame,
    registry: MochiCardExpandRegistry,
    statusBarTopPx: Float,
    scratch: MochiCardExpandDrawScratch,
) {
    val pair = registry.activeSharedPair(source.key, source.sourceId, slot, statusBarTopPx) ?: return
    val (fromSlot, toSlot) = pair
    val fromLayer = fromSlot.layer
    val toLayer = toSlot.layer
    if (fromLayer == null && toLayer == null) return
    val fromSize = fromSlot.recordedSize
    val toSize = toSlot.recordedSize
    val canDrawFrom = fromLayer != null && fromSize.width > 0.5f && fromSize.height > 0.5f
    val canDrawTo = toLayer != null && toSize.width > 0.5f && toSize.height > 0.5f
    if (!canDrawFrom && !canDrawTo) return
    val fromRect = registry.resolveSharedSourceRectInHost(fromSlot) ?: return
    val toLocalRect = registry.resolveSharedTargetRectInHost(toSlot) ?: return

    val s = frame.pageScale
    val t = frame.sharedFlightT
    val mix = when {
        canDrawFrom && canDrawTo -> frame.sharedCrossfadeMix
        canDrawFrom -> 0f
        else -> 1f
    }
    val srcRow = source.rowRectInHost

    val relLeft = MochiCardExpandMath.lerp(fromRect.left - srcRow.left, toLocalRect.left * s, t)
    val relTop = MochiCardExpandMath.lerp(fromRect.top - srcRow.top, toLocalRect.top * s, t)
    val w = MochiCardExpandMath.lerp(fromRect.width, toLocalRect.width * s, t)
    val h = MochiCardExpandMath.lerp(fromRect.height, toLocalRect.height * s, t)
    if (w <= 0.5f || h <= 0.5f) return

    val flightRect = Rect(
        frame.rect.left + relLeft,
        frame.rect.top + relTop,
        frame.rect.left + relLeft + w,
        frame.rect.top + relTop + h,
    )
    val fromCornerPx = fromSlot.cornerRadiusDp.dp.toPx()
    val toCornerPx = toSlot.cornerRadiusDp.dp.toPx() * s
    val cornerPx = MochiCardExpandMath.lerp(fromCornerPx, toCornerPx, t).coerceIn(0f, minOf(w, h) * 0.5f)

    val containerOutline = frame.outline
    scratch.containerClipPath.rewind()
    if (containerOutline.isRectangular) {
        scratch.containerClipPath.addRect(containerOutline.rect)
    } else {
        scratch.containerClipPath.addRoundRect(
            RoundRect(
                rect = containerOutline.rect,
                topLeft = CornerRadius(containerOutline.tl, containerOutline.tl),
                topRight = CornerRadius(containerOutline.tr, containerOutline.tr),
                bottomRight = CornerRadius(containerOutline.br, containerOutline.br),
                bottomLeft = CornerRadius(containerOutline.bl, containerOutline.bl),
            ),
        )
    }

    val alignStart = slot == MochiCardExpandSharedSlot.TITLE && !toSlot.isInlineTopBarTitle
    clipPath(scratch.containerClipPath) {
        translate(flightRect.left, flightRect.top) {
            if (cornerPx <= 0.5f) {
                clipRect(0f, 0f, w, h) {
                    if (canDrawFrom) {
                        drawScaledSharedLayer(fromLayer, fromSize, Size(w, h), fromSlot.contentScale, (1f - mix) * frame.containerAlpha, alignStart, scratch)
                    }
                    if (canDrawTo) {
                        drawScaledSharedLayer(toLayer, toSize, Size(w, h), toSlot.contentScale, mix * frame.containerAlpha, alignStart, scratch)
                    }
                }
            } else {
                scratch.sharedClipPath.rewind()
                scratch.sharedClipPath.addRoundRect(
                    RoundRect(Rect(Offset.Zero, Size(w, h)), CornerRadius(cornerPx, cornerPx)),
                )
                clipPath(scratch.sharedClipPath) {
                    if (canDrawFrom) {
                        drawScaledSharedLayer(fromLayer, fromSize, Size(w, h), fromSlot.contentScale, (1f - mix) * frame.containerAlpha, alignStart, scratch)
                    }
                    if (canDrawTo) {
                        drawScaledSharedLayer(toLayer, toSize, Size(w, h), toSlot.contentScale, mix * frame.containerAlpha, alignStart, scratch)
                    }
                }
            }
        }
    }
}

private fun DrawScope.drawScaledSharedLayer(
    layer: GraphicsLayer,
    contentSize: Size,
    boxSize: Size,
    contentScale: ContentScale,
    alpha: Float,
    alignStart: Boolean,
    scratch: MochiCardExpandDrawScratch,
) {
    if (alpha <= 0.004f || contentSize.width <= 0.5f || contentSize.height <= 0.5f) return
    val factor = contentScale.computeScaleFactor(contentSize, boxSize)
    val dx = if (alignStart) 0f else (boxSize.width - contentSize.width * factor.scaleX) * 0.5f
    val dy = (boxSize.height - contentSize.height * factor.scaleY) * 0.5f
    if (alpha >= 0.996f) {
        translate(dx, dy) { scale(factor.scaleX, factor.scaleY, pivot = Offset.Zero) { drawLayer(layer) } }
    } else {
        drawIntoCanvas { canvas ->
            scratch.layerPaint.alpha = alpha
            canvas.saveLayer(Rect(Offset.Zero, boxSize), scratch.layerPaint)
            try {
                translate(dx, dy) { scale(factor.scaleX, factor.scaleY, pivot = Offset.Zero) { drawLayer(layer) } }
            } finally {
                canvas.restore()
            }
        }
    }
}
