package com.amplayer.navidrome.core.pluginruntime.security

import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Atomic file-based encrypted storage rooted in `context.noBackupFilesDir` so plugin cookies,
 * `userVariables`, and auth profiles are never included in Android Auto Backup or cloud backups.
 */
class PluginEncryptedFileStore(
    private val rootDir: File,
    private val cipher: PluginSecretCipher,
) {
    private val locks = ConcurrentHashMap<String, Any>()

    fun readDecryptedText(pluginId: String, fileName: String): String? {
        val lock = lockFor(pluginId)
        synchronized(lock) {
            val file = pluginFile(pluginId, fileName)
            if (!file.isFile) return null
            val raw = runCatching { file.readText(Charsets.UTF_8) }.getOrNull()?.trim()
            if (raw.isNullOrEmpty()) return null
            return runCatching { cipher.decrypt(raw) }.getOrNull()
        }
    }

    fun writeEncryptedText(pluginId: String, fileName: String, plaintext: String) {
        val lock = lockFor(pluginId)
        synchronized(lock) {
            val dir = pluginDir(pluginId)
            if (!dir.exists()) dir.mkdirs()
            val target = File(dir, sanitizeFileName(fileName))
            val encrypted = cipher.encrypt(plaintext)
            atomicWriteText(target, encrypted)
        }
    }

    fun deleteFile(pluginId: String, fileName: String) {
        val lock = lockFor(pluginId)
        synchronized(lock) {
            pluginFile(pluginId, fileName).delete()
        }
    }

    fun deletePluginDirectory(pluginId: String) {
        val lock = lockFor(pluginId)
        synchronized(lock) {
            pluginDir(pluginId).deleteRecursively()
        }
    }

    fun readPlainText(relativePath: String): String? {
        val file = resolveSafeRelative(relativePath)
        if (!file.isFile) return null
        return runCatching { file.readText(Charsets.UTF_8) }.getOrNull()
    }

    fun writePlainText(relativePath: String, content: String) {
        val file = resolveSafeRelative(relativePath)
        file.parentFile?.let { if (!it.exists()) it.mkdirs() }
        atomicWriteText(file, content)
    }

    fun readPlainBytes(relativePath: String): ByteArray? {
        val file = resolveSafeRelative(relativePath)
        if (!file.isFile) return null
        return runCatching { file.readBytes() }.getOrNull()
    }

    fun writePlainBytes(relativePath: String, bytes: ByteArray) {
        val file = resolveSafeRelative(relativePath)
        file.parentFile?.let { if (!it.exists()) it.mkdirs() }
        atomicWriteBytes(file, bytes)
    }

    fun deletePlainFile(relativePath: String) {
        resolveSafeRelative(relativePath).delete()
    }

    fun deletePlainDirectory(relativePath: String) {
        val cleaned = relativePath.trim().trimStart('/').trimEnd('/').replace('\\', '/')
        require(cleaned.isNotEmpty() && !cleaned.contains("..")) {
            "Relative directory path must be a non-empty child path"
        }
        val target = resolveSafeRelative(cleaned)
        if (target.canonicalFile == rootDir.canonicalFile) {
            throw IllegalArgumentException("Refusing to delete plugin storage root directory")
        }
        if (target.exists()) {
            target.deleteRecursively()
        }
    }

    fun resolvePlainFile(relativePath: String): File = resolveSafeRelative(relativePath)

    private fun lockFor(pluginId: String): Any =
        locks.computeIfAbsent(sanitizeSegment(pluginId)) { Any() }

    private fun pluginDir(pluginId: String): File =
        File(File(rootDir, "secrets"), sanitizeSegment(pluginId))

    private fun pluginFile(pluginId: String, fileName: String): File =
        File(pluginDir(pluginId), sanitizeFileName(fileName))

    private fun resolveSafeRelative(relativePath: String): File {
        val cleaned = relativePath.trimStart('/').replace('\\', '/')
        require(!cleaned.contains("..")) { "Relative path must not traverse parent directories" }
        return File(rootDir, cleaned)
    }

    private fun atomicWriteText(target: File, content: String) {
        atomicWriteBytes(target, content.toByteArray(Charsets.UTF_8))
    }

    private fun atomicWriteBytes(target: File, bytes: ByteArray) {
        val parent = target.parentFile ?: rootDir
        if (!parent.exists()) parent.mkdirs()
        val temp = File(parent, "${target.name}.tmp.${System.nanoTime()}")
        try {
            temp.writeBytes(bytes)
            if (!temp.renameTo(target)) {
                target.writeBytes(bytes)
                temp.delete()
            }
        } catch (t: Throwable) {
            temp.delete()
            throw t
        }
    }

    internal companion object {
        // Preserves a single non-edge '@' so multi-instance scope keys (e.g. "pkg@home") never
        // collide with underscore-separated package IDs ("pkg_home") on disk.
        private val UNSAFE_STORAGE_CHAR_REGEX = Regex("[^A-Za-z0-9._@-]")
        private val UNSAFE_FILENAME_CHAR_REGEX = Regex("[^A-Za-z0-9._-]")

        fun sanitizeSegment(raw: String): String {
            val cleaned = raw.trim().replace(UNSAFE_STORAGE_CHAR_REGEX, "_")
            val firstAt = cleaned.indexOf('@')
            val validAt = firstAt < 0 || (
                firstAt > 0 &&
                    firstAt < cleaned.lastIndex &&
                    cleaned.indexOf('@', firstAt + 1) < 0
                )
            require(
                cleaned.isNotEmpty() &&
                    cleaned != "." &&
                    cleaned != ".." &&
                    !cleaned.contains("..") &&
                    validAt,
            ) {
                "Invalid plugin storage identifier"
            }
            return cleaned
        }

        fun sanitizeFileName(raw: String): String {
            val cleaned = raw.trim().replace(UNSAFE_FILENAME_CHAR_REGEX, "_")
            require(cleaned.isNotEmpty() && cleaned != "." && cleaned != ".." && !cleaned.contains("..")) {
                "Invalid file name"
            }
            return cleaned
        }
    }
}
