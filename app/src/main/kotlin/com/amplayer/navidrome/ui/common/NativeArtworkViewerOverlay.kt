package com.amplayer.navidrome.ui.common

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import ui.feice.mochi.basic.Text
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiActivityIndicator
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIconButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiToastHost
import com.amplayer.navidrome.core.designsystem.mochi.rememberWeiloToastController
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil3.SingletonImageLoader
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.RegisterAutomationOverlay
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.RemoteOriginalArtworkLoader
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverFetcher
import com.amplayer.navidrome.core.designsystem.cover.extractLocalAudioEmbeddedArtwork
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.cover.toCoilImageRequest
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.network.CoverArtUrlProvider
import com.kyant.capsule.ContinuousCapsule
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.net.URI
import kotlin.math.max
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Immutable
data class NativeArtworkViewerTarget(
    val serverId: ServerId,
    val coverArtId: String,
    val title: String? = null,
    val subtitle: String? = null,
)

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface NativeArtworkEntryPoint {
    fun coverArtUrlProvider(): CoverArtUrlProvider

    fun remoteOriginalArtworkLoader(): RemoteOriginalArtworkLoader
}

private const val MAX_NATIVE_ARTWORK_BYTES = 40 * 1024 * 1024
private const val MAX_GPU_TEXTURE_DIM_PX = 4096

internal data class DecodedNativeArtwork(
    val bitmap: Bitmap,
    val originalWidth: Int,
    val originalHeight: Int,
    val originalBytes: ByteArray? = null,
)

/**
 * Full-screen on-demand native cover artwork viewer.
 *
 * Decodes full-resolution local embedded/directory artwork or remote original artwork asynchronously
 * outside Coil's thumbnail memory cache, supports pinch-to-zoom and double-tap reset, and releases
 * the temporary bitmap immediately on dismiss.
 */
@Composable
fun NativeArtworkViewerOverlay(
    target: NativeArtworkViewerTarget?,
    onDismiss: () -> Unit,
) {
    if (target == null) return
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()

    var isLoading by remember(target) { mutableStateOf(true) }
    var decoded by remember(target) { mutableStateOf<DecodedNativeArtwork?>(null) }
    var isSaving by remember(target) { mutableStateOf(false) }
    val saveGuard = remember(target) { ArtworkSaveGuard() }
    val latestDecoded by rememberUpdatedState(decoded)
    val latestOnDismiss by rememberUpdatedState(onDismiss)
    val savedMessage = stringResource(R.string.artwork_viewer_saved)
    val saveFailedMessage = stringResource(R.string.artwork_viewer_save_failed)
    val latestSavedMessage by rememberUpdatedState(savedMessage)
    val latestSaveFailedMessage by rememberUpdatedState(saveFailedMessage)

    DisposableEffect(decoded) {
        val current = decoded
        onDispose {
            current?.bitmap?.let { bmp ->
                if (!bmp.isRecycled) bmp.recycle()
            }
        }
    }

    LaunchedEffect(target) {
        isLoading = true
        decoded = decodeNativeArtwork(context, target)
        isLoading = false
    }

    RegisterAutomationOverlay("overlay.artwork_viewer", "*", onDismiss, listOf("overlay.artwork_viewer."))
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        BackHandler(onBack = onDismiss)

        val scaleAnim = remember(target) { Animatable(1f) }
        var offsetX by remember(target) { mutableFloatStateOf(0f) }
        var offsetY by remember(target) { mutableFloatStateOf(0f) }
        var viewportSize by remember { mutableStateOf(IntSize.Zero) }
        val closeLabel = stringResource(R.string.artwork_viewer_close)
        val viewerToastController = rememberWeiloToastController()

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.95f))
                .automationTarget("overlay.artwork_viewer", AutomationTargetType.DIALOG, label = target.title, interactive = false)
                .testTag("native_artwork_viewer_overlay")
                .onSizeChanged { viewportSize = it }
                .pointerInput(target) {
                    detectTapGestures(
                        onTap = {
                            if (scaleAnim.value <= 1.02f) {
                                latestOnDismiss()
                            }
                        },
                        onDoubleTap = {
                            scope.launch {
                                if (scaleAnim.value > 1.05f) {
                                    offsetX = 0f
                                    offsetY = 0f
                                    scaleAnim.animateTo(1f, spring(dampingRatio = 0.85f, stiffness = 360f))
                                } else {
                                    scaleAnim.animateTo(2.5f, spring(dampingRatio = 0.85f, stiffness = 360f))
                                }
                            }
                        },
                        onLongPress = {
                            val active = latestDecoded ?: return@detectTapGestures
                            if (active.bitmap.isRecycled && active.originalBytes == null) return@detectTapGestures
                            if (!saveGuard.tryBegin()) return@detectTapGestures
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            isSaving = true
                            scope.launch {
                                val saved = try {
                                    saveArtworkToGallery(
                                        context = context,
                                        originalBytes = active.originalBytes,
                                        fallbackBitmap = active.bitmap,
                                        title = target.title ?: target.subtitle,
                                    )
                                } finally {
                                    isSaving = false
                                    saveGuard.finish()
                                }
                                if (saved) {
                                    viewerToastController.showSuccess(latestSavedMessage)
                                } else {
                                    viewerToastController.showError(latestSaveFailedMessage)
                                }
                            }
                        },
                    )
                }
                .pointerInput(target, viewportSize) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        val nextScale = (scaleAnim.value * zoom).coerceIn(1f, 5f)
                        scope.launch { scaleAnim.snapTo(nextScale) }
                        if (nextScale <= 1.01f) {
                            offsetX = 0f
                            offsetY = 0f
                        } else {
                            val maxX = ((viewportSize.width * (nextScale - 1f)) / 2f).coerceAtLeast(0f)
                            val maxY = ((viewportSize.height * (nextScale - 1f)) / 2f).coerceAtLeast(0f)
                            offsetX = (offsetX + pan.x).coerceIn(-maxX, maxX)
                            offsetY = (offsetY + pan.y).coerceIn(-maxY, maxY)
                        }
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            val activeBitmap = decoded?.bitmap
            when {
                isLoading -> {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        WeiloMochiActivityIndicator(size = 24.dp, color = Color.White)
                        Text(
                            text = stringResource(R.string.artwork_viewer_loading),
                            style = AmTheme.typography.caption1,
                            color = Color.White.copy(alpha = 0.78f),
                        )
                    }
                }

                activeBitmap != null && !activeBitmap.isRecycled -> {
                    Image(
                        bitmap = activeBitmap.asImageBitmap(),
                        contentDescription = target.title,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(16.dp)
                            .graphicsLayer {
                                val s = scaleAnim.value
                                scaleX = s
                                scaleY = s
                                translationX = offsetX
                                translationY = offsetY
                            }
                            .testTag("native_artwork_viewer_image"),
                    )
                }

                else -> {
                    Text(
                        text = stringResource(R.string.artwork_viewer_failed),
                        style = AmTheme.typography.subhead,
                        color = Color.White.copy(alpha = 0.75f),
                    )
                }
            }

            // Top close pill
            Row(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .statusBarsPadding()
                    .padding(top = 12.dp, end = 16.dp),
            ) {
                WeiloMochiIconButton(
                    onClick = onDismiss, contentDescription = closeLabel, size = 44.dp, onDarkGlass = true, yieldToScroll = false,
                    modifier = Modifier
                        .automationTarget("overlay.artwork_viewer.close", AutomationTargetType.BUTTON, label = closeLabel, onClick = onDismiss)
                        .testTag("native_artwork_viewer_close"),
                ) {
                    Image(
                        painter = rememberVectorPainter(AmIcons.Close),
                        contentDescription = null,
                        colorFilter = ColorFilter.tint(Color.White),
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            // Bottom metadata & resolution info bar
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                target.title?.takeIf { it.isNotBlank() }?.let { title ->
                    Text(
                        text = title,
                        style = AmTheme.typography.headline.copy(fontWeight = FontWeight.SemiBold),
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                val infoText = if (isSaving) {
                    stringResource(R.string.artwork_viewer_saving)
                } else {
                    buildString {
                        decoded?.let { append("${it.originalWidth} × ${it.originalHeight}") }
                        val hint = stringResource(R.string.artwork_viewer_hint)
                        if (isNotEmpty()) append(" · ")
                        append(hint)
                    }
                }
                Text(
                    text = infoText,
                    style = AmTheme.typography.caption1.tabularNumbers,
                    color = Color.White.copy(alpha = 0.78f),
                    modifier = Modifier
                        .clip(ContinuousCapsule)
                        .background(Color.White.copy(alpha = 0.12f), ContinuousCapsule)
                        .padding(horizontal = 12.dp, vertical = 5.dp),
                )
            }

            // Dedicated in-Dialog Dynamic Island notice host so gallery-save feedback renders
            // above this full-screen Dialog window rather than behind it in the Activity window.
            WeiloMochiToastHost(controller = viewerToastController)
        }
    }
}

private suspend fun decodeNativeArtwork(
    context: Context,
    target: NativeArtworkViewerTarget,
): DecodedNativeArtwork? = withContext(Dispatchers.IO) {
    val coverId = target.coverArtId
    if (coverId.isBlank()) return@withContext null

    val rawBytes: ByteArray? = when {
        coverId.startsWith(SubsonicCoverFetcher.LOCAL_IMAGE_ART_PREFIX) -> {
            val uriStr = coverId.removePrefix(SubsonicCoverFetcher.LOCAL_IMAGE_ART_PREFIX).trim()
            readLocalUriBytes(context, uriStr)
        }

        coverId.startsWith(SubsonicCoverFetcher.LOCAL_AUDIO_ART_PREFIX) -> {
            val uriStr = coverId.removePrefix(SubsonicCoverFetcher.LOCAL_AUDIO_ART_PREFIX).trim()
            extractAudioEmbeddedBytes(context, uriStr)
        }

        else -> null
    }

    if (rawBytes != null) {
        decodeUncompressedBitmap(rawBytes)?.let { return@withContext it }
    }

    if (!target.serverId.isLocalFolderId && !coverId.startsWith(SubsonicCoverFetcher.LOCAL_ART_PREFIX)) {
        decodeRemoteOriginalBitmap(context, target.serverId, coverId)?.let { return@withContext it }
    }

    // Fallback to Coil DETAIL_640 without polluting memory cache (handles WAV id3 / offline cache)
    runSuspendCatching {
        val request = SubsonicCoverRequest(
            serverId = target.serverId,
            coverArtId = coverId,
            tier = CoverArtTier.DETAIL_640,
        ).toCoilImageRequest(context = context, crossfadeMillis = 0)
            .newBuilder()
            .memoryCachePolicy(CachePolicy.DISABLED)
            .allowHardware(false)
            .build()
        val result = SingletonImageLoader.get(context).execute(request) as? SuccessResult ?: return@runSuspendCatching null
        val bmp = result.image.toBitmap()
        DecodedNativeArtwork(bitmap = bmp, originalWidth = bmp.width, originalHeight = bmp.height)
    }.getOrNull()
}

private fun decodeUncompressedBitmap(rawBytes: ByteArray): DecodedNativeArtwork? = runCatching {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, bounds)
    val origW = bounds.outWidth
    val origH = bounds.outHeight
    if (origW <= 0 || origH <= 0) return@runCatching null

    var sampleSize = 1
    while (max(origW / sampleSize, origH / sampleSize) > MAX_GPU_TEXTURE_DIM_PX) {
        sampleSize *= 2
    }
    val opts = BitmapFactory.Options().apply {
        inSampleSize = sampleSize
        inPreferredConfig = Bitmap.Config.ARGB_8888
        inScaled = false
    }
    val bmp = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, opts) ?: return@runCatching null
    DecodedNativeArtwork(
        bitmap = bmp,
        originalWidth = origW,
        originalHeight = origH,
        originalBytes = rawBytes,
    )
}.getOrNull()

private fun readLocalUriBytes(context: Context, uriStr: String): ByteArray? = runCatching {
    when {
        uriStr.isBlank() -> null
        uriStr.startsWith("file:", ignoreCase = true) -> {
            val file = runCatching { File(URI(uriStr)) }.getOrNull()
                ?: File(uriStr.removePrefix("file://").removePrefix("file:"))
            readBoundedFile(file)
        }
        uriStr.startsWith("/") -> readBoundedFile(File(uriStr))
        else -> context.contentResolver.openInputStream(Uri.parse(uriStr))?.use(::readBoundedStream)
    }
}.getOrNull()

private fun extractAudioEmbeddedBytes(context: Context, uriStr: String): ByteArray? {
    if (uriStr.isBlank()) return null
    val retrieverArt = runCatching {
        val retriever = MediaMetadataRetriever()
        try {
            if (uriStr.startsWith("file:", ignoreCase = true)) {
                val filePath = runCatching { File(URI(uriStr)).absolutePath }.getOrNull()
                    ?: uriStr.removePrefix("file://").removePrefix("file:")
                retriever.setDataSource(filePath)
            } else {
                retriever.setDataSource(context, Uri.parse(uriStr))
            }
            retriever.embeddedPicture?.takeIf { it.size in 1..MAX_NATIVE_ARTWORK_BYTES }
        } finally {
            runCatching { retriever.release() }
        }
    }.getOrNull()
    return retrieverArt ?: extractLocalAudioEmbeddedArtwork(context, uriStr)
        ?.takeIf { it.size in 1..MAX_NATIVE_ARTWORK_BYTES }
}

private suspend fun decodeRemoteOriginalBitmap(
    context: Context,
    serverId: ServerId,
    coverArtId: String,
): DecodedNativeArtwork? {
    val entryPoint = runSuspendCatching {
        EntryPointAccessors.fromApplication(context.applicationContext, NativeArtworkEntryPoint::class.java)
    }.getOrNull() ?: return null

    // Reuse cached original bytes from CoverArtworkCache (CoverArtTier.ORIGINAL) when available,
    // preserving exact source JPEG/PNG/WebP bytes for lossless gallery saving.
    val cachedOriginalBytes = try {
        entryPoint.remoteOriginalArtworkLoader().loadOriginalBytes(context, serverId, coverArtId)
            ?.takeIf { it.size in 1..MAX_NATIVE_ARTWORK_BYTES }
    } catch (ce: CancellationException) {
        throw ce
    } catch (_: Throwable) {
        null
    }
    if (cachedOriginalBytes != null) {
        decodeUncompressedBitmap(cachedOriginalBytes)?.let { return it }
    }

    val candidates = try {
        entryPoint.coverArtUrlProvider().buildCoverArtCandidates(serverId, coverArtId, sizePx = null)
    } catch (ce: CancellationException) {
        throw ce
    } catch (_: Throwable) {
        emptyList()
    }
    val imageLoader = SingletonImageLoader.get(context)
    for (candidate in candidates) {
        val decoded = try {
            val request = ImageRequest.Builder(context)
                .data(candidate.url)
                .size(MAX_GPU_TEXTURE_DIM_PX, MAX_GPU_TEXTURE_DIM_PX)
                .memoryCachePolicy(CachePolicy.DISABLED)
                .diskCachePolicy(CachePolicy.DISABLED)
                .allowHardware(false)
                .build()
            val result = imageLoader.execute(request) as? SuccessResult
            result?.image?.toBitmap()?.let { bmp ->
                DecodedNativeArtwork(bitmap = bmp, originalWidth = bmp.width, originalHeight = bmp.height)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        }
        if (decoded != null) return decoded
    }
    return null
}

private fun readBoundedFile(file: File): ByteArray? {
    if (!file.exists() || !file.isFile) return null
    val length = file.length()
    if (length <= 0L || length > MAX_NATIVE_ARTWORK_BYTES.toLong()) return null
    return FileInputStream(file).use(::readBoundedStream)
}

private fun readBoundedStream(input: InputStream): ByteArray? {
    val buf = ByteArray(8_192)
    val out = ByteArrayOutputStream(16_384)
    var total = 0
    while (true) {
        val read = input.read(buf)
        if (read < 0) break
        total += read
        if (total > MAX_NATIVE_ARTWORK_BYTES) return null
        out.write(buf, 0, read)
    }
    return out.toByteArray().takeIf { it.isNotEmpty() }
}
