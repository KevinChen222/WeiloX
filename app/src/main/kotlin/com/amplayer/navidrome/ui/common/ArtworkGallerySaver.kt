package com.amplayer.navidrome.ui.common

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.os.Environment
import android.provider.MediaStore
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class DetectedImageFormat(
    val mimeType: String,
    val extension: String,
)

/**
 * Inspects leading magic bytes of encoded image data so original cover bytes can be persisted
 * directly to MediaStore with their true MIME type and file extension (zero lossy re-compression).
 */
internal fun detectImageFormat(bytes: ByteArray): DetectedImageFormat? {
    if (bytes.size >= 3 &&
        bytes[0] == 0xFF.toByte() &&
        bytes[1] == 0xD8.toByte() &&
        bytes[2] == 0xFF.toByte()
    ) {
        return DetectedImageFormat(mimeType = "image/jpeg", extension = "jpg")
    }
    if (bytes.size >= 8 &&
        bytes[0] == 0x89.toByte() &&
        bytes[1] == 0x50.toByte() &&
        bytes[2] == 0x4E.toByte() &&
        bytes[3] == 0x47.toByte() &&
        bytes[4] == 0x0D.toByte() &&
        bytes[5] == 0x0A.toByte() &&
        bytes[6] == 0x1A.toByte() &&
        bytes[7] == 0x0A.toByte()
    ) {
        return DetectedImageFormat(mimeType = "image/png", extension = "png")
    }
    if (bytes.size >= 12 &&
        bytes[0] == 'R'.code.toByte() &&
        bytes[1] == 'I'.code.toByte() &&
        bytes[2] == 'F'.code.toByte() &&
        bytes[3] == 'F'.code.toByte() &&
        bytes[8] == 'W'.code.toByte() &&
        bytes[9] == 'E'.code.toByte() &&
        bytes[10] == 'B'.code.toByte() &&
        bytes[11] == 'P'.code.toByte()
    ) {
        return DetectedImageFormat(mimeType = "image/webp", extension = "webp")
    }
    if (bytes.size >= 6 &&
        bytes[0] == 'G'.code.toByte() &&
        bytes[1] == 'I'.code.toByte() &&
        bytes[2] == 'F'.code.toByte() &&
        bytes[3] == '8'.code.toByte() &&
        (bytes[4] == '7'.code.toByte() || bytes[4] == '9'.code.toByte()) &&
        bytes[5] == 'a'.code.toByte()
    ) {
        return DetectedImageFormat(mimeType = "image/gif", extension = "gif")
    }
    if (bytes.size >= 2 &&
        bytes[0] == 'B'.code.toByte() &&
        bytes[1] == 'M'.code.toByte()
    ) {
        return DetectedImageFormat(mimeType = "image/bmp", extension = "bmp")
    }
    return null
}

private val ILLEGAL_FILENAME_CHARS_REGEX = Regex("""[\\/:*?"<>|\u0000-\u001F\u007F]+""")
private val COLLAPSE_SEPARATORS_REGEX = Regex("""[\s_]+""")

internal fun sanitizeArtworkFileBaseName(
    rawTitle: String?,
    fallback: String = "Cover",
    maxLength: Int = 64,
): String {
    val cleaned = rawTitle
        ?.let { ILLEGAL_FILENAME_CHARS_REGEX.replace(it, "_") }
        ?.let { COLLAPSE_SEPARATORS_REGEX.replace(it, "_") }
        ?.trim('_', '.', ' ')
        ?.take(maxLength)
        ?.trim('_', '.', ' ')
    return cleaned?.takeIf { it.isNotEmpty() } ?: fallback
}

internal fun buildArtworkSaveFileName(
    rawTitle: String?,
    extension: String,
    timestampMillis: Long = System.currentTimeMillis(),
): String {
    val base = sanitizeArtworkFileBaseName(rawTitle)
    val safeExt = extension.trim().lowercase(Locale.ROOT).removePrefix(".").ifEmpty { "png" }
    val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(timestampMillis))
    return "WeiloX_${base}_${stamp}.$safeExt"
}

/**
 * Concurrency guard preventing duplicate overlapping gallery writes on rapid long-press triggers.
 */
internal class ArtworkSaveGuard {
    private val inFlight = AtomicBoolean(false)

    val isSaving: Boolean
        get() = inFlight.get()

    fun tryBegin(): Boolean = inFlight.compareAndSet(false, true)

    fun finish() {
        inFlight.set(false)
    }
}

/**
 * Persists cover artwork into `Pictures/WeiloX` via Android 10+ Scoped Storage (`MediaStore`),
 * requiring zero storage permissions. Preserves bit-for-bit [originalBytes] when magic bytes
 * match a standard image format, falling back to lossless PNG compression of [fallbackBitmap].
 */
internal suspend fun saveArtworkToGallery(
    context: Context,
    originalBytes: ByteArray?,
    fallbackBitmap: Bitmap?,
    title: String?,
    timestampMillis: Long = System.currentTimeMillis(),
): Boolean = withContext(Dispatchers.IO) {
    val (payloadBytes, format) = resolveEncodedPayload(originalBytes, fallbackBitmap)
        ?: return@withContext false

    val displayName = buildArtworkSaveFileName(
        rawTitle = title,
        extension = format.extension,
        timestampMillis = timestampMillis,
    )
    val resolver = context.contentResolver
    val values = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
        put(MediaStore.Images.Media.MIME_TYPE, format.mimeType)
        put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/WeiloX")
        put(MediaStore.Images.Media.IS_PENDING, 1)
    }
    val insertedUri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
        ?: return@withContext false

    try {
        resolver.openOutputStream(insertedUri)?.use { out ->
            out.write(payloadBytes)
            out.flush()
        } ?: throw IllegalStateException("Unable to open MediaStore output stream")

        val publishValues = ContentValues().apply {
            put(MediaStore.Images.Media.IS_PENDING, 0)
        }
        resolver.update(insertedUri, publishValues, null, null)
        true
    } catch (ce: CancellationException) {
        runSuspendCatching { resolver.delete(insertedUri, null, null) }
        throw ce
    } catch (_: Throwable) {
        runSuspendCatching { resolver.delete(insertedUri, null, null) }
        false
    }
}

private fun resolveEncodedPayload(
    originalBytes: ByteArray?,
    fallbackBitmap: Bitmap?,
): Pair<ByteArray, DetectedImageFormat>? {
    if (originalBytes != null && originalBytes.isNotEmpty()) {
        detectImageFormat(originalBytes)?.let { fmt ->
            return originalBytes to fmt
        }
    }
    val bmp = fallbackBitmap?.takeUnless { it.isRecycled } ?: return null
    val pngBytes = runCatching {
        ByteArrayOutputStream().use { out ->
            if (!bmp.compress(Bitmap.CompressFormat.PNG, 100, out)) return@use null
            out.toByteArray().takeIf { it.isNotEmpty() }
        }
    }.getOrNull() ?: return null
    return pngBytes to DetectedImageFormat(mimeType = "image/png", extension = "png")
}
