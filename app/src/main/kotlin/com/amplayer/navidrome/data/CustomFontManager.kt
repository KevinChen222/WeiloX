package com.amplayer.navidrome.data

import android.content.Context
import android.graphics.Typeface
import android.graphics.fonts.Font as AndroidGraphicsFont
import android.graphics.fonts.FontFamily as AndroidGraphicsFontFamily
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.AndroidFont
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontLoadingStrategy
import androidx.compose.ui.text.font.FontStyle as ComposeFontStyle
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.Locale
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Result of importing a user-selected `.ttf` or `.otf` font file into app-internal storage.
 */
sealed interface CustomFontImportResult {
    data class Success(
        val filePath: String,
        val displayName: String,
    ) : CustomFontImportResult

    data class Failure(
        val message: String,
    ) : CustomFontImportResult
}

/**
 * Pure-JVM validation and filename formatting helpers for custom `.ttf` / `.otf` font imports.
 */
object CustomFontValidation {
    const val DEFAULT_DISPLAY_NAME: String = "Custom Font"
    const val MIN_FONT_FILE_BYTES: Long = 12L
    const val MAX_FONT_FILE_BYTES: Long = 64L * 1024L * 1024L

    val SUPPORTED_EXTENSIONS: Set<String> = setOf("ttf", "otf")

    /**
     * MIME filter list for SAF `OpenDocument`: includes standard `.ttf` / `.otf` font MIME types
     * plus a wildcard MIME fallback so OEM file pickers that classify `.ttf` / `.otf` as
     * `application/octet-stream` never gray out valid font files.
     */
    val PICKER_MIME_TYPES: Array<String> = arrayOf(
        "font/ttf",
        "font/otf",
        "application/x-font-ttf",
        "application/x-font-otf",
        "application/vnd.ms-opentype",
        "application/octet-stream",
        "*/*",
    )

    // SFNT / OpenType / TrueType 4-byte magic signatures:
    // - 00 01 00 00 : TrueType (.ttf) / OpenType with TrueType outlines
    // - "OTTO"      : OpenType CFF (.otf)
    // - "true"      : Apple TrueType (.ttf)
    // - "ttcf"      : TrueType Collection
    private val MAGIC_TTF_SCALER = byteArrayOf(0x00, 0x01, 0x00, 0x00)
    private val MAGIC_OTF_CFF = byteArrayOf(0x4F, 0x54, 0x54, 0x4F) // OTTO
    private val MAGIC_APPLE_TRUE = byteArrayOf(0x74, 0x72, 0x75, 0x65) // true
    private val MAGIC_TTC_COLLECTION = byteArrayOf(0x74, 0x74, 0x63, 0x66) // ttcf

    fun extractExtension(fileName: String?): String? {
        if (fileName.isNullOrBlank()) return null
        val baseName = fileName
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .substringAfterLast(':')
            .trim()
        val dotIndex = baseName.lastIndexOf('.')
        if (dotIndex <= 0 || dotIndex >= baseName.lastIndex) return null
        return baseName.substring(dotIndex + 1).lowercase(Locale.ROOT)
    }

    fun isSupportedFontExtension(fileName: String?): Boolean {
        val ext = extractExtension(fileName) ?: return false
        return ext in SUPPORTED_EXTENSIONS
    }

    /**
     * Returns true when [fileName] carries an explicit file extension that is NOT `.ttf` or `.otf`.
     * Extensionless document names (occasionally returned by SAF providers) return false so they
     * can still be validated by SFNT magic bytes and Android's native font parser.
     */
    fun hasUnsupportedExplicitExtension(fileName: String?): Boolean {
        val ext = extractExtension(fileName) ?: return false
        return ext !in SUPPORTED_EXTENSIONS
    }

    fun isValidFontHeader(headerBytes: ByteArray): Boolean {
        if (headerBytes.size < 4) return false
        return matchesPrefix(headerBytes, MAGIC_TTF_SCALER) ||
            matchesPrefix(headerBytes, MAGIC_OTF_CFF) ||
            matchesPrefix(headerBytes, MAGIC_APPLE_TRUE) ||
            matchesPrefix(headerBytes, MAGIC_TTC_COLLECTION)
    }

    fun isValidFontSize(byteCount: Long): Boolean =
        byteCount in MIN_FONT_FILE_BYTES..MAX_FONT_FILE_BYTES

    fun inferStorageExtension(rawFileName: String?, headerBytes: ByteArray): String {
        val explicit = extractExtension(rawFileName)
        if (explicit in SUPPORTED_EXTENSIONS) return explicit!!
        return if (headerBytes.size >= 4 && matchesPrefix(headerBytes, MAGIC_OTF_CFF)) {
            "otf"
        } else {
            "ttf"
        }
    }

    fun extractDisplayName(
        rawFileName: String?,
        fallback: String = DEFAULT_DISPLAY_NAME,
    ): String {
        if (rawFileName.isNullOrBlank()) return fallback
        val baseName = rawFileName
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .substringAfterLast(':')
            .trim()
        if (baseName.isEmpty()) return fallback
        if (baseName.startsWith(".") &&
            baseName.drop(1).lowercase(Locale.ROOT) in SUPPORTED_EXTENSIONS
        ) {
            return fallback
        }

        val withoutKnownExt = when (extractExtension(baseName)) {
            in SUPPORTED_EXTENSIONS -> baseName.substringBeforeLast('.')
            else -> baseName
        }

        val cleaned = withoutKnownExt
            .replace('_', ' ')
            .replace(Regex("\\s+"), " ")
            .trim(' ', '.')

        return cleaned.ifEmpty { fallback }
    }

    private fun matchesPrefix(bytes: ByteArray, expected: ByteArray): Boolean {
        if (bytes.size < expected.size) return false
        for (i in expected.indices) {
            if (bytes[i] != expected[i]) return false
        }
        return true
    }
}

/**
 * Manages user-imported `.ttf` / `.otf` fonts in app-internal storage (`filesDir/custom_fonts/`)
 * and constructs Compose [FontFamily] instances backed by Android API 29+
 * [Typeface.CustomFallbackBuilder] with automatic `"sans-serif"` glyph-level system fallback.
 *
 * Missing glyphs in an imported font (e.g. CJK characters when using a Latin-only font, or Latin /
 * emoji glyphs when using a CJK-only font) fall back per-glyph to Android's system font chain while
 * preserving weight and italic hierarchy across Compose typography styles.
 */
@Singleton
class CustomFontManager @Inject constructor(@ApplicationContext context: Context) {
    private val appContext: Context = context.applicationContext
    private val directory = File(appContext.filesDir, CUSTOM_FONTS_DIR_NAME)

    /** Imports and replaces the previous managed font. */
    suspend fun importFont(uri: Uri): CustomFontImportResult = importFont(uri) { }

    /** Keeps the old font on disk until [commit] has persisted the new path. */
    internal suspend fun importFont(
        uri: Uri,
        commit: suspend (CustomFontImportResult.Success) -> Unit,
    ): CustomFontImportResult = fontMutationLock.withLock {
        withContext(Dispatchers.IO) {
            val result = prepareFont(uri)
            if (result is CustomFontImportResult.Success) {
                val file = File(result.filePath)
                var committed = false
                try {
                    currentCoroutineContext().ensureActive()
                    withContext(NonCancellable) {
                        commit(result)
                        committed = true
                        cleanupOtherFontFiles(keepFile = file)
                    }
                } finally {
                    if (!committed) runSuspendCatching { file.delete() }
                }
            }
            result
        }
    }

    private suspend fun prepareFont(uri: Uri): CustomFontImportResult {
        val metadata = queryUriMetadata(uri)
        val rawDisplayName = metadata.displayName ?: uri.lastPathSegment

        if (CustomFontValidation.hasUnsupportedExplicitExtension(rawDisplayName)) {
            return CustomFontImportResult.Failure(appContext.getString(R.string.settings_font_error_unsupported_ext))
        }
        if (metadata.sizeBytes != null && metadata.sizeBytes > CustomFontValidation.MAX_FONT_FILE_BYTES) {
            return CustomFontImportResult.Failure(
                appContext.getString(R.string.settings_font_error_too_large),
            )
        }

        if (!directory.isDirectory && !directory.mkdirs()) {
            return CustomFontImportResult.Failure(
                appContext.getString(R.string.settings_font_error_dir_failed),
            )
        }

        val importId = UUID.randomUUID()
        val tempFile = File(directory, "tmp_$importId.font")
        var finalFile: File? = null
        var prepared = false
        return try {
            val copiedBytes = copyUriToFileWithLimit(uri, tempFile)
            if (copiedBytes < CustomFontValidation.MIN_FONT_FILE_BYTES) {
                return CustomFontImportResult.Failure(
                    appContext.getString(R.string.settings_font_error_empty),
                )
            }

            val header = readHeaderBytes(tempFile)
            if (!CustomFontValidation.isValidFontHeader(header)) {
                return CustomFontImportResult.Failure(
                    appContext.getString(R.string.settings_font_error_invalid_header),
                )
            }

            val ext = CustomFontValidation.inferStorageExtension(rawDisplayName, header)
            val importedFile = File(directory, "custom_font_$importId.$ext")
            finalFile = importedFile
            if (!tempFile.renameTo(importedFile)) {
                tempFile.copyTo(importedFile)
            }

            val typeface = runSuspendCatching { buildCustomFallbackTypeface(importedFile) }.getOrElse {
                return CustomFontImportResult.Failure(
                    appContext.getString(R.string.settings_font_error_parse_failed),
                )
            }
            val cacheKey = buildCacheKey(importedFile)
            putCachedFontFamily(cacheKey, buildMultiWeightComposeFontFamily(cacheKey, typeface))

            val result = CustomFontImportResult.Success(
                filePath = importedFile.absolutePath,
                displayName = CustomFontValidation.extractDisplayName(rawDisplayName),
            )
            prepared = true
            result
        } catch (e: FontTooLargeException) {
            CustomFontImportResult.Failure(appContext.getString(R.string.settings_font_error_too_large))
        } catch (e: SecurityException) {
            CustomFontImportResult.Failure(appContext.getString(R.string.settings_font_error_no_permission))
        } catch (e: IOException) {
            val ioFallback = appContext.getString(R.string.settings_font_error_io)
            CustomFontImportResult.Failure(
                appContext.getString(R.string.settings_font_error_read_failed, e.localizedMessage ?: ioFallback),
            )
        } finally {
            runSuspendCatching { tempFile.delete() }
            if (!prepared) runSuspendCatching { finalFile?.delete() }
        }
    }

    /**
     * Returns an already-cached [FontFamily] for [filePath] without touching disk beyond file stat,
     * or `null` if not cached yet.
     */
    fun getCachedFontFamily(filePath: String?): FontFamily? {
        if (filePath.isNullOrBlank()) return null
        val file = File(filePath)
        if (!file.exists() || !file.isFile) return null
        return getCachedByKey(buildCacheKey(file))
    }

    /**
     * Loads (or returns from memory cache) a Compose [FontFamily] for the persisted custom font at
     * [filePath]. Returns `null` when unset, missing, unreadable, or corrupt so callers safely fall
     * back to the system default font.
     */
    fun loadComposeFontFamily(filePath: String?): FontFamily? {
        if (filePath.isNullOrBlank()) return null
        val file = File(filePath)
        if (!file.exists() || !file.isFile || !file.canRead()) return null
        val size = file.length()
        if (!CustomFontValidation.isValidFontSize(size)) return null

        val cacheKey = buildCacheKey(file)
        getCachedByKey(cacheKey)?.let { return it }

        return runCatching {
            val header = readHeaderBytes(file)
            if (!CustomFontValidation.isValidFontHeader(header)) return null
            val baseTypeface = buildCustomFallbackTypeface(file)
            val composeFamily = buildMultiWeightComposeFontFamily(cacheKey, baseTypeface)
            putCachedFontFamily(cacheKey, composeFamily)
            composeFamily
        }.getOrNull()
    }

    /**
     * Removes all persisted custom font files and clears the in-memory font cache to restore
     * system default typography.
     */
    suspend fun clearCustomFont() = clearCustomFont { }

    /** Clears the persisted preference before deleting any files. */
    internal suspend fun clearCustomFont(commit: suspend () -> Unit) = fontMutationLock.withLock {
        currentCoroutineContext().ensureActive()
        withContext(Dispatchers.IO + NonCancellable) {
            commit()
            clearCache()
            cleanupOtherFontFiles(keepFile = null)
        }
    }

    private fun queryUriMetadata(uri: Uri): UriMetadata {
        var displayName: String? = null
        var sizeBytes: Long? = null
        runCatching {
            appContext.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (nameIdx >= 0 && !cursor.isNull(nameIdx)) {
                        displayName = cursor.getString(nameIdx)
                    }
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                        sizeBytes = cursor.getLong(sizeIdx).takeIf { it >= 0L }
                    }
                }
            }
        }
        return UriMetadata(displayName = displayName, sizeBytes = sizeBytes)
    }

    private suspend fun copyUriToFileWithLimit(uri: Uri, target: File): Long {
        val coroutineContext = currentCoroutineContext()
        val input = appContext.contentResolver.openInputStream(uri)
            ?: throw IOException(appContext.getString(R.string.settings_font_error_open_stream))
        var totalBytes = 0L
        input.use { stream ->
            FileOutputStream(target).use { out ->
                val buffer = ByteArray(DEFAULT_COPY_BUFFER_BYTES)
                while (true) {
                    coroutineContext.ensureActive()
                    val read = stream.read(buffer)
                    if (read < 0) break
                    totalBytes += read
                    if (totalBytes > CustomFontValidation.MAX_FONT_FILE_BYTES) {
                        throw FontTooLargeException()
                    }
                    out.write(buffer, 0, read)
                }
                out.flush()
            }
        }
        return totalBytes
    }

    private fun readHeaderBytes(file: File): ByteArray {
        val buffer = ByteArray(12)
        val bytesRead = FileInputStream(file).use { stream ->
            var offset = 0
            while (offset < buffer.size) {
                val n = stream.read(buffer, offset, buffer.size - offset)
                if (n < 0) break
                offset += n
            }
            offset
        }
        return if (bytesRead == buffer.size) buffer else buffer.copyOf(bytesRead)
    }

    private fun cleanupOtherFontFiles(keepFile: File?) {
        val files = runCatching { directory.listFiles() }.getOrNull().orEmpty()
        for (file in files) {
            val managed = file.name.startsWith("custom_font_") ||
                (file.name.startsWith("tmp_") && file.extension == "font")
            if (managed && file.name != keepFile?.name) runCatching { file.delete() }
        }
    }

    private data class UriMetadata(
        val displayName: String?,
        val sizeBytes: Long?,
    )

    private class FontTooLargeException : IOException()

    companion object {
        private const val CUSTOM_FONTS_DIR_NAME = "custom_fonts"
        private const val SYSTEM_FALLBACK_FAMILY = "sans-serif"
        private const val DEFAULT_COPY_BUFFER_BYTES = 16 * 1024
        private const val MAX_CACHE_ENTRIES = 4

        private val SUPPORTED_WEIGHTS: List<FontWeight> = listOf(
            FontWeight.Light,
            FontWeight.Normal,
            FontWeight.Medium,
            FontWeight.SemiBold,
            FontWeight.Bold,
            FontWeight.ExtraBold,
        )

        private val fontMutationLock = Mutex()
        private val cacheLock = Any()
        private val fontFamilyCache = object : LinkedHashMap<String, FontFamily>(MAX_CACHE_ENTRIES, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, FontFamily>?): Boolean {
                return size > MAX_CACHE_ENTRIES
            }
        }

        private fun buildCacheKey(file: File): String =
            "${file.absolutePath}|${file.lastModified()}|${file.length()}"

        private fun getCachedByKey(key: String): FontFamily? = synchronized(cacheLock) {
            fontFamilyCache[key]
        }

        private fun putCachedFontFamily(key: String, fontFamily: FontFamily) = synchronized(cacheLock) {
            fontFamilyCache[key] = fontFamily
        }

        internal fun clearCache() = synchronized(cacheLock) {
            fontFamilyCache.clear()
        }

        /**
         * Builds an Android API 29+ [Typeface] whose primary font family is [file] and whose
         * glyph-level fallback chain is Android's full `"sans-serif"` system font collection
         * (including CJK, Latin, numerals, symbols, and emoji).
         */
        internal fun buildCustomFallbackTypeface(file: File): Typeface {
            val primaryFont = AndroidGraphicsFont.Builder(file).build()
            val primaryFamily = AndroidGraphicsFontFamily.Builder(primaryFont).build()
            return Typeface.CustomFallbackBuilder(primaryFamily)
                .setSystemFallback(SYSTEM_FALLBACK_FAMILY)
                .build()
        }

        /**
         * Wraps [baseTypeface] as a multi-weight Compose [FontFamily] using [AndroidFont] entries.
         *
         * Why not `FontFamily(baseTypeface)` directly? Compose's `AndroidTypefaceWrapper` ignores
         * requested [FontWeight] and [ComposeFontStyle] and returns the single base typeface for all
         * text styles, flattening Bold/SemiBold/Medium hierarchy. Deriving lightweight weight/slant
         * handles via `Typeface.create(baseTypeface, weight, isItalic)` shares the exact same native
         * Minikin `FontCollection` (keeping custom glyphs + `"sans-serif"` fallback) while enabling
         * synthetic bold/italic on single-weight imported fonts AND native weights on system fallback
         * glyphs.
         */
        internal fun buildMultiWeightComposeFontFamily(
            cacheKey: String,
            baseTypeface: Typeface,
        ): FontFamily {
            val fonts = ArrayList<AndroidFont>(SUPPORTED_WEIGHTS.size * 2)
            for (weight in SUPPORTED_WEIGHTS) {
                fonts.add(
                    CustomFallbackAndroidFont(
                        cacheKey = cacheKey,
                        weight = weight,
                        style = ComposeFontStyle.Normal,
                        resolvedTypeface = Typeface.create(baseTypeface, weight.weight, false),
                    ),
                )
                fonts.add(
                    CustomFallbackAndroidFont(
                        cacheKey = cacheKey,
                        weight = weight,
                        style = ComposeFontStyle.Italic,
                        resolvedTypeface = Typeface.create(baseTypeface, weight.weight, true),
                    ),
                )
            }
            return FontFamily(fonts)
        }
    }
}

private class CustomFallbackAndroidFont(
    private val cacheKey: String,
    override val weight: FontWeight,
    override val style: ComposeFontStyle,
    private val resolvedTypeface: Typeface,
) : AndroidFont(
    loadingStrategy = FontLoadingStrategy.Blocking,
    typefaceLoader = CustomFallbackTypefaceLoader,
    variationSettings = FontVariation.Settings(),
) {
    fun getTypeface(): Typeface = resolvedTypeface

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is CustomFallbackAndroidFont) return false
        return cacheKey == other.cacheKey &&
            weight == other.weight &&
            style == other.style
    }

    override fun hashCode(): Int {
        var result = cacheKey.hashCode()
        result = 31 * result + weight.hashCode()
        result = 31 * result + style.hashCode()
        return result
    }
}

private object CustomFallbackTypefaceLoader : AndroidFont.TypefaceLoader {
    override fun loadBlocking(context: Context, font: AndroidFont): Typeface? {
        return (font as? CustomFallbackAndroidFont)?.getTypeface()
    }

    override suspend fun awaitLoad(context: Context, font: AndroidFont): Typeface? {
        return (font as? CustomFallbackAndroidFont)?.getTypeface()
    }
}

/**
 * Remembers and resolves the active custom Compose [FontFamily] for [filePath].
 * Returns cached results and resets to `null` on the exact same frame with zero main-thread I/O;
 * on cold start, loads on [Dispatchers.IO] and falls back cleanly to `null` (system default) if
 * unset, missing, or corrupt.
 */
@Composable
fun rememberCustomFontFamily(
    filePath: String?,
    fontManager: CustomFontManager? = null,
): FontFamily? {
    val context = LocalContext.current.applicationContext
    val manager = remember(context, fontManager) {
        fontManager ?: CustomFontManager(context)
    }
    val cached = remember(filePath, manager) {
        manager.getCachedFontFamily(filePath)
    }
    var loaded by remember(filePath, manager) {
        mutableStateOf(cached)
    }
    LaunchedEffect(filePath, manager, cached) {
        loaded = when {
            filePath.isNullOrBlank() -> null
            cached != null -> cached
            else -> withContext(Dispatchers.IO) {
                manager.loadComposeFontFamily(filePath)
            }
        }
    }
    return if (filePath.isNullOrBlank()) null else (cached ?: loaded)
}
