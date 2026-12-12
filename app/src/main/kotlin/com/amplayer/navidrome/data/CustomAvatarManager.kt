package com.amplayer.navidrome.data

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.Rect
import android.net.Uri
import com.amplayer.navidrome.R
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal enum class InvalidAvatarReason {
    INVALID_DIMENSIONS,
    TOO_LARGE,
    EMPTY,
    UNSUPPORTED_URI,
    UNREADABLE,
    CORRUPT,
    CUSTOM,
}

internal class InvalidAvatar(
    message: String,
    val reason: InvalidAvatarReason = InvalidAvatarReason.CUSTOM,
) : IOException(message)

internal object CustomAvatarValidation {
    const val MAX_INPUT_BYTES = 32L * 1024 * 1024
    private const val MAX_SOURCE_PIXELS = 100_000_000L

    data class Target(val width: Int, val height: Int) {
        val side = minOf(width, height)
        val left = (width - side) / 2
        val top = (height - side) / 2
    }

    fun target(width: Int, height: Int): Target {
        if (width <= 0 || height <= 0 || width.toLong() * height > MAX_SOURCE_PIXELS ||
            maxOf(width, height) > 32_768
        ) throw InvalidAvatar(
            message = "Image dimensions are invalid or too large",
            reason = InvalidAvatarReason.INVALID_DIMENSIONS,
        )

        // Bound the entire decoder target, including pixels outside a panoramic image's crop.
        val scale = minOf(1.0, 512.0 / minOf(width, height), 2048.0 / maxOf(width, height))
        return Target((width * scale).roundToInt().coerceAtLeast(1), (height * scale).roundToInt().coerceAtLeast(1))
    }

    suspend fun copyImage(input: InputStream, output: OutputStream) {
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var total = 0L
        val context = currentCoroutineContext()
        while (true) {
            context.ensureActive()
            val count = input.read(buffer)
            if (count < 0) break
            total += count
            if (total > MAX_INPUT_BYTES) {
                throw InvalidAvatar(
                    message = "Image is too large. Choose an image under 32 MB.",
                    reason = InvalidAvatarReason.TOO_LARGE,
                )
            }
            output.write(buffer, 0, count)
        }
        if (total == 0L) {
            throw InvalidAvatar(
                message = "Selected image is empty",
                reason = InvalidAvatarReason.EMPTY,
            )
        }
    }
}

@Singleton
class CustomAvatarManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val preferences: AppUiPreferencesRepository,
) {
    private val lock = Mutex()
    private val directory get() = File(context.filesDir, "custom_avatars")

    suspend fun importAvatar(uri: Uri) = lock.withLock {
        withContext(Dispatchers.IO) {
            if (uri.scheme != ContentResolver.SCHEME_CONTENT) {
                throw InvalidAvatar(
                    message = context.getString(R.string.settings_avatar_error_unsupported_uri),
                    reason = InvalidAvatarReason.UNSUPPORTED_URI,
                )
            }
            val dir = directory
            if (!dir.isDirectory && !dir.mkdirs()) {
                throw IOException(context.getString(R.string.settings_avatar_error_dir_failed))
            }
            val id = UUID.randomUUID()
            val source = File(dir, "source_$id.tmp")
            val encoded = File(dir, "avatar_$id.tmp")
            val avatar = File(dir, "avatar_$id.png")
            var committed = false
            try {
                val input = context.contentResolver.openInputStream(uri)
                    ?: throw InvalidAvatar(
                        message = context.getString(R.string.settings_avatar_error_unreadable),
                        reason = InvalidAvatarReason.UNREADABLE,
                    )
                input.use { stream -> source.outputStream().use { CustomAvatarValidation.copyImage(stream, it) } }
                encodeAvatar(source, encoded)
                currentCoroutineContext().ensureActive()
                withContext(NonCancellable) {
                    Files.move(encoded.toPath(), avatar.toPath(), StandardCopyOption.ATOMIC_MOVE)
                    preferences.setCustomAvatarPath(avatar.absolutePath)
                    committed = true
                    cleanup(dir, keep = avatar)
                }
            } finally {
                source.delete()
                encoded.delete()
                if (!committed) avatar.delete()
            }
        }
    }

    suspend fun clearAvatar() = lock.withLock {
        currentCoroutineContext().ensureActive()
        withContext(Dispatchers.IO + NonCancellable) {
            preferences.setCustomAvatarPath(null)
            cleanup(directory, keep = null)
        }
    }

    private fun encodeAvatar(source: File, output: File) {
        val bitmap = try {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(source)) { decoder, info, _ ->
                val target = CustomAvatarValidation.target(info.size.width, info.size.height)
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setTargetSize(target.width, target.height)
                decoder.crop = Rect(target.left, target.top, target.left + target.side, target.top + target.side)
            }
        } catch (_: ImageDecoder.DecodeException) {
            throw InvalidAvatar(
                message = context.getString(R.string.settings_avatar_error_corrupt),
                reason = InvalidAvatarReason.CORRUPT,
            )
        }
        try {
            output.outputStream().use { stream ->
                if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)) {
                    throw IOException(context.getString(R.string.settings_avatar_error_save_failed))
                }
                stream.fd.sync()
            }
        } finally {
            bitmap.recycle()
        }
    }

    private fun cleanup(dir: File, keep: File?) {
        dir.listFiles()?.forEach { file ->
            if (file != keep && (file.name.startsWith("avatar_") || file.name.startsWith("source_"))) {
                file.delete()
            }
        }
    }
}
