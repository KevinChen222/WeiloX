package com.amplayer.navidrome.migration

import com.amplayer.navidrome.core.model.ServerId
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest

internal data class OfflineRelocationResult(
    val relocatedFileCount: Int,
    val usedAtomicRename: Boolean,
)

/**
 * Atomically relocates permanent offline download directories across `ServerId` boundaries while
 * preserving the exact `.by-id/<sha256(utf16(serverId))>/` layout enforced by `OfflineStorageDirs`.
 */
internal object LegacyOfflineDirectoryRelocator {
    private const val BY_ID_DIR_NAME = ".by-id"
    private const val TEMP_COPY_SUFFIX = ".migtmp"
    private const val COPY_BUFFER_BYTES = 64 * 1024
    private const val HEX_CHARS = "0123456789abcdef"

    /**
     * Computes the physical server directory matching `OfflineStorageDirs.serverDir(serverId)`
     * without creating the directory on disk.
     */
    fun serverDir(offlineDownloadsDir: File, serverId: ServerId): File =
        File(File(offlineDownloadsDir, BY_ID_DIR_NAME), utf16Sha256Hex(serverId.value))

    /**
     * Returns the trailing-separator directory prefix used to rewrite
     * `offline_downloads.localFilePath` rows in Room.
     */
    fun canonicalDirPrefix(offlineDownloadsDir: File, serverId: ServerId): String =
        serverDir(offlineDownloadsDir, serverId).absolutePath.trimEnd(File.separatorChar) + File.separator

    fun relocateServerDirectory(
        offlineDownloadsDir: File,
        oldServerId: ServerId,
        newServerId: ServerId,
    ): Result<OfflineRelocationResult> = runCatching {
        val oldDir = serverDir(offlineDownloadsDir, oldServerId)
        val newDir = serverDir(offlineDownloadsDir, newServerId)
        if (oldDir.canonicalPath == newDir.canonicalPath || !oldDir.exists()) {
            return@runCatching OfflineRelocationResult(
                relocatedFileCount = 0,
                usedAtomicRename = false,
            )
        }

        val parent = newDir.parentFile
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw IOException("Failed to create offline storage parent directory")
        }

        if (!newDir.exists() && oldDir.renameTo(newDir)) {
            return@runCatching OfflineRelocationResult(
                relocatedFileCount = countRegularFiles(newDir),
                usedAtomicRename = true,
            )
        }

        if (!newDir.exists() && !newDir.mkdirs()) {
            throw IOException("Failed to create target offline server directory")
        }

        val relocatedCount = mergeDirectoryContents(oldDir, newDir)
        deleteEmptyDirectories(oldDir)
        OfflineRelocationResult(
            relocatedFileCount = relocatedCount,
            usedAtomicRename = false,
        )
    }

    private fun mergeDirectoryContents(sourceDir: File, targetDir: File): Int {
        val children = sourceDir.listFiles() ?: return 0
        var relocated = 0
        for (child in children) {
            if (child.name.endsWith(TEMP_COPY_SUFFIX)) {
                child.delete()
                continue
            }
            val dest = File(targetDir, child.name)
            if (child.isDirectory) {
                if (!dest.exists() && !dest.mkdirs()) {
                    throw IOException("Failed to create subdirectory during offline relocation")
                }
                relocated += mergeDirectoryContents(child, dest)
                if (child.listFiles().isNullOrEmpty()) {
                    child.delete()
                }
            } else if (child.isFile) {
                relocateSingleFile(child, dest)
                relocated++
            }
        }
        return relocated
    }

    private fun relocateSingleFile(source: File, target: File) {
        val expectedLength = source.length()
        if (target.exists() && target.isFile && target.length() == expectedLength) {
            // Target already verified from an earlier interrupted attempt; delete source safely.
            if (!source.delete() && source.exists()) {
                throw IOException("Failed to clean up already-relocated offline file")
            }
            return
        }

        if (!target.exists() && source.renameTo(target)) {
            return
        }

        val tempTarget = File(target.parentFile, "${target.name}$TEMP_COPY_SUFFIX")
        try {
            copyWithFsync(source, tempTarget)
            if (tempTarget.length() != expectedLength) {
                throw IOException("Relocated offline file size verification failed")
            }
            if (target.exists() && !target.delete()) {
                throw IOException("Failed to replace incomplete target offline file")
            }
            if (!tempTarget.renameTo(target)) {
                throw IOException("Failed to promote relocated offline file")
            }
            if (!target.exists() || target.length() != expectedLength) {
                throw IOException("Post-promotion offline file verification failed")
            }
        } finally {
            if (tempTarget.exists()) {
                tempTarget.delete()
            }
        }

        // Source file is deleted only after target exists and matches exact byte size.
        if (!source.delete() && source.exists()) {
            throw IOException("Failed to remove original offline file after verified copy")
        }
    }

    private fun copyWithFsync(source: File, destination: File) {
        val buffer = ByteArray(COPY_BUFFER_BYTES)
        FileInputStream(source).use { input ->
            FileOutputStream(destination).use { output ->
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    output.write(buffer, 0, read)
                }
                output.flush()
                output.fd.sync()
            }
        }
    }

    private fun countRegularFiles(root: File): Int {
        if (!root.exists()) return 0
        var count = 0
        val stack = ArrayDeque<File>()
        stack.addLast(root)
        while (stack.isNotEmpty()) {
            val current = stack.removeLast()
            val children = current.listFiles() ?: continue
            for (child in children) {
                if (child.isDirectory) {
                    stack.addLast(child)
                } else if (child.isFile) {
                    count++
                }
            }
        }
        return count
    }

    private fun deleteEmptyDirectories(root: File) {
        if (!root.exists() || !root.isDirectory) return
        root.listFiles()?.forEach { child ->
            if (child.isDirectory) deleteEmptyDirectories(child)
        }
        if (root.listFiles().isNullOrEmpty()) {
            root.delete()
        }
    }

    /**
     * Matches `OfflineStorageDirs.idDigest` byte-for-byte (SHA-256 over big-endian UTF-16 code
     * units, lowercase hex) so relocated paths remain valid under `OfflineCompletedFileIndex`.
     */
    internal fun utf16Sha256Hex(raw: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        for (ch in raw) {
            digest.update((ch.code ushr 8).toByte())
            digest.update(ch.code.toByte())
        }
        val bytes = digest.digest()
        val chars = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            chars[i * 2] = HEX_CHARS[v ushr 4]
            chars[i * 2 + 1] = HEX_CHARS[v and 0x0F]
        }
        return String(chars)
    }
}
