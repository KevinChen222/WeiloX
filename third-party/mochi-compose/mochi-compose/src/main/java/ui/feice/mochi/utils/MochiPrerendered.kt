// Copyright 2026, mochi-compose contributors
// SPDX-License-Identifier: Apache-2.0

package ui.feice.mochi.utils

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.ContentScale
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private val PrerenderCaptureMutex = Mutex()

/**
 * 预渲染：[content] 先正常画几帧，然后整块截成一张位图，之后只画这张图、不再组合和绘制 [content]。
 * 列表里放一张很贵的静态预览（带玻璃、模糊的缩小界面）时用：滚动时只是贴图，不会每帧重算玻璃。
 * [key] 变了（比如换了样式、深浅色）就重新画一次再截。
 *
 * 截图之前会等 [settleMillis]：玻璃、模糊要等背景录好、动画走完才画得对。
 * 多个预渲染卡片同时到期时由内部互斥锁按帧串行截图，避免同一 120Hz 帧内并发多次 GPU 回读卡顿。
 * 截下来的是静态图，里面的控件不能点，也不会再动；内容要跟着状态变的地方别用。
 */
@Composable
public fun MochiPrerendered(
    key: Any,
    modifier: Modifier = Modifier,
    settleMillis: Long = 250L,
    bitmapCache: MutableMap<Any, ImageBitmap>? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    val cachedShot = bitmapCache?.get(key)
    var image by remember(key) { mutableStateOf(cachedShot) }
    var hasDrawn by remember(key) { mutableStateOf(false) }
    val shot = image ?: cachedShot
    if (shot != null) {
        Image(shot, contentDescription = null, modifier = modifier, contentScale = ContentScale.FillBounds)
        return
    }
    val layer = rememberGraphicsLayer()
    Box(
        modifier.drawWithContent {
            if (size.width >= 1f && size.height >= 1f) {
                layer.record { this@drawWithContent.drawContent() }
                drawLayer(layer)
                if (!hasDrawn) {
                    hasDrawn = true
                }
            } else {
                drawContent()
            }
        },
        content = content,
    )
    LaunchedEffect(key, bitmapCache) {
        // 在列表里被预取但还没画过（滚在屏幕外时只组合不绘制）时先挂起，不以 120Hz 空转轮询
        snapshotFlow { hasDrawn }.first { it }
        repeat(4) { withFrameNanos { } }
        if (settleMillis > 0L) {
            delay(settleMillis)
        }
        while (layer.size.width <= 0 || layer.size.height <= 0) {
            hasDrawn = false
            snapshotFlow { hasDrawn }.first { it }
        }
        val captured = PrerenderCaptureMutex.withLock {
            withFrameNanos { }
            runCatching { layer.toImageBitmap() }.getOrNull()
        }
        if (captured != null) {
            bitmapCache?.put(key, captured)
            image = captured
        }
    }
}
