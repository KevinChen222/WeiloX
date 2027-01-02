package com.amplayer.navidrome.core.pluginruntime.cache

import java.io.File

internal object PluginSnapshotDiskSupport {

    // Preserves a single non-edge '@' so multi-instance snapshot directories ("pkg@home")
    // round-trip bijectively via ServerId.forPlugin(dir.name) without colliding with "pkg_home".
    private val UNSAFE_SEGMENT_CHAR_REGEX = Regex("[^A-Za-z0-9._@-]")

    fun sanitizeSegment(raw: String): String {
        val cleaned = raw.trim().replace(UNSAFE_SEGMENT_CHAR_REGEX, "_")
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
            "Invalid snapshot cache segment"
        }
        return cleaned
    }

    fun sanitizeSegmentOrNull(raw: String): String? =
        runCatching { sanitizeSegment(raw) }.getOrNull()

    fun isPersistentRootChild(file: File, persistentRootDir: File): Boolean =
        file.absoluteFile == persistentRootDir.absoluteFile

    fun atomicWriteText(target: File, fallbackParent: File, content: String) {
        val parent = target.parentFile ?: fallbackParent
        if (!parent.exists()) parent.mkdirs()
        val temp = File(parent, "${target.name}.tmp.${System.nanoTime()}")
        try {
            temp.writeText(content, Charsets.UTF_8)
            if (!temp.renameTo(target)) {
                target.writeText(content, Charsets.UTF_8)
                temp.delete()
            }
        } catch (t: Throwable) {
            temp.delete()
            throw t
        }
    }

    fun directoryBytes(
        dir: File,
        persistentRootDir: File,
        excludePersistentFiles: Boolean,
    ): Long {
        if (!dir.exists()) return 0L
        var total = 0L
        val stack = ArrayDeque<File>()
        stack.add(dir)
        while (stack.isNotEmpty()) {
            val current = stack.removeLast()
            val children = current.listFiles() ?: continue
            for (child in children) {
                if (child.isDirectory) {
                    if (!excludePersistentFiles || !isPersistentRootChild(child, persistentRootDir)) {
                        stack.add(child)
                    }
                } else if (child.isFile && !child.name.contains(".tmp.")) {
                    if (!excludePersistentFiles || child.name !in SnapshotSlot.PERSISTENT_FILE_NAMES) {
                        total += child.length().coerceAtLeast(0L)
                    }
                }
            }
        }
        return total
    }

    fun collectDiskEntries(pluginDir: File, keys: MutableSet<String>) {
        if (!pluginDir.isDirectory) return
        pluginDir.listFiles().orEmpty().filter { it.isDirectory }.forEach { scopeDir ->
            scopeDir.listFiles().orEmpty().forEach { file ->
                if (file.isFile && file.name.endsWith(".json") && !file.name.contains(".tmp.")) {
                    keys.add("${scopeDir.name}/${file.name}")
                }
            }
        }
    }

    fun latestModifiedMs(dir: File): Long {
        var latest = dir.lastModified()
        dir.listFiles()?.forEach { child ->
            val mod = child.lastModified()
            if (mod > latest) latest = mod
        }
        return latest
    }

    fun rescueAllLegacyPersistent(cacheRootDir: File, persistentRootDir: File) {
        if (cacheRootDir.absoluteFile == persistentRootDir.absoluteFile) return
        if (!cacheRootDir.isDirectory) return
        cacheRootDir.listFiles().orEmpty().forEach { pluginDir ->
            if (!pluginDir.isDirectory || isPersistentRootChild(pluginDir, persistentRootDir)) return@forEach
            val safePluginId = sanitizeSegmentOrNull(pluginDir.name) ?: return@forEach
            rescueLegacyPersistentPlugin(cacheRootDir, persistentRootDir, safePluginId)
        }
    }

    fun rescueLegacyPersistentPlugin(
        cacheRootDir: File,
        persistentRootDir: File,
        safePluginId: String,
    ) {
        if (cacheRootDir.absoluteFile == persistentRootDir.absoluteFile) return
        val legacyPluginDir = File(cacheRootDir, safePluginId)
        if (!legacyPluginDir.isDirectory) return
        legacyPluginDir.listFiles().orEmpty().forEach { scopeDir ->
            if (!scopeDir.isDirectory) return@forEach
            val safeScope = sanitizeSegmentOrNull(scopeDir.name) ?: return@forEach
            rescueLegacyPersistentScope(cacheRootDir, persistentRootDir, safePluginId, safeScope)
        }
    }

    fun rescueLegacyPersistentScope(
        cacheRootDir: File,
        persistentRootDir: File,
        safePluginId: String,
        safeScope: String,
    ) {
        if (cacheRootDir.absoluteFile == persistentRootDir.absoluteFile) return
        for (slot in SnapshotSlot.PERSISTENT_SLOTS) {
            rescueLegacyPersistentFile(cacheRootDir, persistentRootDir, safePluginId, safeScope, slot)
        }
    }

    fun rescueLegacyPersistentFile(
        cacheRootDir: File,
        persistentRootDir: File,
        safePluginId: String,
        safeScope: String,
        slot: SnapshotSlot,
    ) {
        if (cacheRootDir.absoluteFile == persistentRootDir.absoluteFile) return
        val legacy = File(File(File(cacheRootDir, safePluginId), safeScope), slot.fileName)
        if (!legacy.isFile) return
        val target = File(File(File(persistentRootDir, safePluginId), safeScope), slot.fileName)
        if (target.isFile) {
            legacy.delete()
            return
        }
        runCatching {
            val raw = legacy.readText(Charsets.UTF_8)
            if (raw.isNotBlank()) {
                atomicWriteText(target, persistentRootDir, raw)
            }
            legacy.delete()
        }
    }
}
