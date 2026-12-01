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
        runCatching {
            val safeName = displayName.replace(Regex("[^a-zA-Z0-9_\\-\\u4e00-\\u9fa5]"), "_").take(48)
            val fileName = "${AppBrand.NAME}_${safeName}_${System.currentTimeMillis()}.png"
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/${AppBrand.NAME}")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: error("Failed to create MediaStore entry")
            resolver.openOutputStream(uri)?.use { out ->
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) { "PNG compression failed" }
            } ?: error("Failed to open MediaStore output stream")
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            uri
        }
    }

    /**
     * Writes [bitmap] into `cacheDir/lyrics_share` and builds a `FileProvider`-backed `ACTION_SEND` chooser.
     */
    suspend fun createShareIntent(
        context: Context,
        bitmap: Bitmap,
        fileProviderAuthority: String = "${context.packageName}.fileprovider",
        chooserTitle: String = "分享歌词卡片",
    ): Result<Intent> = withContext(Dispatchers.IO) {
        runCatching {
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
            Intent.createChooser(sendIntent, chooserTitle)
        }
    }
}
