package com.amplayer.navidrome.core.playback.download

import java.io.File

/**
 * Minimal file-operation seam enabling deterministic JVM tests for delete/rename failure windows
 * and crash-recovery reconciliation without platform-specific filesystem permissions hacks.
 */
internal interface OfflineFileSystem {
    fun exists(file: File): Boolean = file.exists()
    fun isNonEmptyFile(file: File): Boolean = file.isFile && file.length() > 0L
    fun length(file: File): Long = file.length()
    fun delete(file: File): Boolean = file.delete()
    fun rename(source: File, target: File): Boolean = source.renameTo(target)
    fun listFiles(dir: File): List<File> = dir.listFiles()?.toList().orEmpty()
}

internal object DefaultOfflineFileSystem : OfflineFileSystem
