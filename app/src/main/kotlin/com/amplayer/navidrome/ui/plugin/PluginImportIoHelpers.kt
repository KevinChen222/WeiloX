package com.amplayer.navidrome.ui.plugin

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import coil3.SingletonImageLoader
import java.io.ByteArrayOutputStream

internal object PluginImportIoHelpers {

    fun clearCoilMemoryCache(context: Context) {
        runCatching { SingletonImageLoader.get(context).memoryCache?.clear() }
    }

    fun readPluginBytesSafely(
        context: Context,
        uri: Uri,
        maxBytes: Int = PluginSourceViewModel.MAX_PLUGIN_IMPORT_BYTES,
    ): Result<ByteArray> = runCatching {
        val stream = context.contentResolver.openInputStream(uri)
            ?: throw IllegalStateException("Unable to open selected document")
        stream.use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val read = input.read(buf)
                if (read == -1) break
                if (out.size() + read > maxBytes) {
                    throw PluginSourceViewModel.PluginImportTooLargeException()
                }
                out.write(buf, 0, read)
            }
            out.toByteArray()
        }
    }

    fun resolveDocumentDisplayName(context: Context, uri: Uri): String? {
        val queried = runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) cursor.getString(idx)?.trim()?.takeIf { it.isNotEmpty() } else null
                } else {
                    null
                }
            }
        }.getOrNull()
        return queried ?: uri.lastPathSegment
            ?.substringAfterLast('/')
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
    }
}
