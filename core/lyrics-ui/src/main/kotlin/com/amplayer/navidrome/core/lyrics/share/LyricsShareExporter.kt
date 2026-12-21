package com.amplayer.navidrome.core.lyrics.share

import com.amplayer.navidrome.core.model.AppBrand

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Handles persisting rendered lyric poster cards to MediaStore gallery and sharing via FileProvider.
 */
object LyricsShareExporter {

    /**
     * Saves [bitmap] into the user's Pictures gallery (`Pictures/AMPlayer`) via [MediaStore].
     */
    suspend fun saveBitmapToGallery(
        context: Context,
        bitmap: Bitmap,
        displayName: String,
    ): Result<Uri> = withContext(Dispatchers.IO) {
        val safeName = displayName.replace(Regex("[^a-zA-Z0-9_\\-\\u4e00-\\u9fa5]"), "_").take(48)
        val fileName = "${AppBrand.NAME}_${safeName}_${System.currentTimeMillis()}.png"
        val resolver = context.contentResolver
        savePendingMediaStoreEntry(
            insertPending = {
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                    put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/${AppBrand.NAME}")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            },
            openOutputStream = { uri -> resolver.openOutputStream(uri) },
            writeContent = { out -> bitmap.compress(Bitmap.CompressFormat.PNG, 100, out) },
            publishEntry = { uri ->
                val publishValues = ContentValues().apply {
                    put(MediaStore.Images.Media.IS_PENDING, 0)
                }
                resolver.update(uri, publishValues, null, null)
            },
            deleteEntry = { uri -> resolver.delete(uri, null, null) },
        )
    }

    /**
     * Writes [bitmap] into `cacheDir/lyrics_share` and builds a `FileProvider`-backed `ACTION_SEND` chooser.
     */
    suspend fun createShareIntent(
        context: Context,
        bitmap: Bitmap,
        fileProviderAuthority: String = "${context.packageName}.fileprovider",
        chooserTitle: String = context.getString(com.amplayer.navidrome.core.lyrics.ui.R.string.lyrics_action_share_card),
    ): Result<Intent> = withContext(Dispatchers.IO) {
        try {
            val dir = File(context.cacheDir, "lyrics_share").apply { mkdirs() }
            val pngFile = File(dir, "lyrics_card_${System.currentTimeMillis()}.png")
            FileOutputStream(pngFile).use { out ->
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) { "PNG compression failed" }
            }
            val uri = FileProvider.getUriForFile(context, fileProviderAuthority, pngFile)
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = "image/png"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            Result.success(Intent.createChooser(sendIntent, chooserTitle))
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }
}

/**
 * Executes a pending MediaStore insert -> stream write -> publish (`IS_PENDING = 0`) sequence,
 * rolling back via [deleteEntry] if opening the stream, writing, or publishing fails.
 * Secondary cleanup failures are attached via [Throwable.addSuppressed] so the root error is preserved.
 */
internal fun <U> savePendingMediaStoreEntry(
    insertPending: () -> U?,
    openOutputStream: (U) -> OutputStream?,
    writeContent: (OutputStream) -> Boolean,
    publishEntry: (U) -> Int,
    deleteEntry: (U) -> Unit,
): Result<U> {
    return try {
        val uri = insertPending() ?: error("Failed to create MediaStore entry")
        try {
            val stream = openOutputStream(uri)
                ?: error("Failed to open MediaStore output stream")
            stream.use { out ->
                check(writeContent(out)) { "PNG compression failed" }
            }
            val updatedRows = publishEntry(uri)
            check(updatedRows > 0) { "Failed to publish MediaStore entry (updatedRows=$updatedRows)" }
            Result.success(uri)
        } catch (t: Throwable) {
            try {
                deleteEntry(uri)
            } catch (cleanupError: Throwable) {
                t.addSuppressed(cleanupError)
            }
            if (t is CancellationException) throw t
            Result.failure(t)
        }
    } catch (ce: CancellationException) {
        throw ce
    } catch (t: Throwable) {
        Result.failure(t)
    }
}
