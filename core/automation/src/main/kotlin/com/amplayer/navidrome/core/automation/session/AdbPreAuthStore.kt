package com.amplayer.navidrome.core.automation.session

import com.amplayer.navidrome.core.automation.protocol.AutomationJson
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString

/**
 * Atomic file-backed store for [AdbPreAuthConfig] located in `context.noBackupFilesDir`.
 *
 * Pre-authorization is intentionally isolated from Android Auto Backup, WeiloX Backup v5,
 * DataStore, and SharedPreferences so authorization grants never migrate across devices or
 * backups. Zero session secrets or tokens are ever stored here.
 */
class AdbPreAuthStore(
    private val storageFile: File,
    private val wallClockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val lock = Any()
    private val _configState = MutableStateFlow(loadInitialConfig())
    val configState: StateFlow<AdbPreAuthConfig> = _configState.asStateFlow()

    fun currentConfig(): AdbPreAuthConfig = _configState.value

    fun isEffective(nowEpochMs: Long = wallClockMs()): Boolean =
        _configState.value.isEffective(nowEpochMs)

    fun updateConfig(transform: (AdbPreAuthConfig) -> AdbPreAuthConfig): AdbPreAuthConfig =
        synchronized(lock) {
            val current = _configState.value
            val transformed = transform(current).sanitized()
            val normalized = if (
                transformed.enabled &&
                transformed.expiryPreset != PreAuthExpiryPreset.PERMANENT &&
                transformed.expiresAtEpochMs == null
            ) {
                transformed.copy(
                    expiresAtEpochMs = transformed.expiryPreset.computeExpiresAtEpochMs(wallClockMs()),
                )
            } else {
                transformed
            }
            persistAtomicallyLocked(normalized)
            _configState.value = normalized
            normalized
        }

    fun setEnabled(enabled: Boolean): AdbPreAuthConfig = updateConfig { current ->
        val nextExpiry = if (enabled) {
            current.expiryPreset.computeExpiresAtEpochMs(wallClockMs())
        } else {
            null
        }
        current.copy(
            enabled = enabled,
            expiresAtEpochMs = nextExpiry,
        )
    }

    fun setSessionDurationMinutes(minutes: Int): AdbPreAuthConfig = updateConfig { current ->
        current.copy(sessionDurationMinutes = PreAuthDurationPreset.clampMinutes(minutes))
    }

    fun setExpiryPreset(preset: PreAuthExpiryPreset): AdbPreAuthConfig = updateConfig { current ->
        val nextExpiry = if (current.enabled) {
            preset.computeExpiresAtEpochMs(wallClockMs())
        } else {
            null
        }
        current.copy(
            expiryPreset = preset,
            expiresAtEpochMs = nextExpiry,
        )
    }

    fun setAllowAutoRenew(allow: Boolean): AdbPreAuthConfig = updateConfig { current ->
        current.copy(allowAutoRenew = allow)
    }

    fun setAllowedScopes(scopes: Set<AdbAutomationScope>): AdbPreAuthConfig = updateConfig { current ->
        current.copy(allowedScopes = scopes.map { it.wireName }.toSet())
    }

    fun setAllowedScopeNames(scopeNames: Set<String>): AdbPreAuthConfig = updateConfig { current ->
        current.copy(allowedScopes = scopeNames)
    }

    fun addAllowedPluginId(pluginId: String): AdbPreAuthConfig {
        val normalizedId = pluginId.trim()
        require(normalizedId.isNotEmpty()) { "pluginId must not be blank" }
        return updateConfig { current ->
            current.copy(allowedPluginIds = current.allowedPluginIds + normalizedId)
        }
    }

    fun removeAllowedPluginId(pluginId: String): AdbPreAuthConfig {
        val normalizedId = pluginId.trim()
        if (normalizedId.isEmpty()) return currentConfig()
        return updateConfig { current ->
            current.copy(allowedPluginIds = current.allowedPluginIds - normalizedId)
        }
    }

    fun addAllowedPluginTestId(pluginId: String): AdbPreAuthConfig {
        val normalizedId = pluginId.trim()
        require(normalizedId.isNotEmpty()) { "pluginId must not be blank" }
        return updateConfig { current ->
            current.copy(allowedPluginTestIds = current.allowedPluginTestIds + normalizedId)
        }
    }

    fun removeAllowedPluginTestId(pluginId: String): AdbPreAuthConfig {
        val normalizedId = pluginId.trim()
        if (normalizedId.isEmpty()) return currentConfig()
        return updateConfig { current ->
            current.copy(allowedPluginTestIds = current.allowedPluginTestIds - normalizedId)
        }
    }

    fun setAllowedPluginTestIds(pluginIds: Set<String>): AdbPreAuthConfig = updateConfig { current ->
        current.copy(allowedPluginTestIds = pluginIds)
    }

    fun setAllowedPlaylistReadAccounts(accounts: Set<String>): AdbPreAuthConfig = updateConfig { current ->
        current.copy(allowedPlaylistReadAccounts = accounts)
    }

    fun revokeAll(): AdbPreAuthConfig = updateConfig { current ->
        current.copy(
            enabled = false,
            expiresAtEpochMs = null,
            allowedPluginIds = emptySet(),
            allowedPluginTestIds = emptySet(),
            allowedPlaylistReadAccounts = emptySet(),
        )
    }

    private fun loadInitialConfig(): AdbPreAuthConfig {
        if (!storageFile.isFile) return AdbPreAuthConfig().sanitized()
        return try {
            val raw = storageFile.readText(Charsets.UTF_8)
            if (raw.isBlank()) {
                AdbPreAuthConfig().sanitized()
            } else {
                AutomationJson.decodeFromString<AdbPreAuthConfig>(raw).sanitized()
            }
        } catch (_: IOException) {
            // Corrupt or unreadable pre-auth file must fail closed to disabled defaults.
            AdbPreAuthConfig().sanitized()
        } catch (_: SerializationException) {
            AdbPreAuthConfig().sanitized()
        } catch (_: IllegalArgumentException) {
            AdbPreAuthConfig().sanitized()
        }
    }

    private fun persistAtomicallyLocked(config: AdbPreAuthConfig) {
        val parentDir = storageFile.parentFile
        if (parentDir != null && !parentDir.exists()) {
            parentDir.mkdirs()
        }
        val tempFile = File(parentDir, "${storageFile.name}.tmp")
        val payload = AutomationJson.encodeToString(config).toByteArray(Charsets.UTF_8)
        FileOutputStream(tempFile).use { output ->
            output.write(payload)
            output.flush()
            output.fd.sync()
        }
        try {
            Files.move(
                tempFile.toPath(),
                storageFile.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(
                tempFile.toPath(),
                storageFile.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
            )
        }
    }

    companion object {
        const val FILE_NAME: String = "adb_automation_preauth.json"
    }
}
