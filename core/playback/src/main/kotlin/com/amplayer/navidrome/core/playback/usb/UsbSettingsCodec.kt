package com.amplayer.navidrome.core.playback.usb

import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.amplayer.navidrome.core.model.DsdOutputMode
import com.amplayer.navidrome.core.model.UsbDacDevicePreference
import com.amplayer.navidrome.core.playback.PlaybackSettings

/**
 * Privacy-safe DataStore codec for USB DAC exclusive output settings and per-device preferences.
 * Device keys are sanitized to VID:PID/class tokens and never store USB serial numbers.
 */
internal object UsbSettingsCodec {
    val KEY_USB_EXCLUSIVE_ENABLED = booleanPreferencesKey("usb_exclusive_enabled")
    val KEY_PAUSE_ON_DIRECT_OUTPUT_FAILURE = booleanPreferencesKey("pause_on_direct_output_failure")
    val KEY_SELECTED_USB_DEVICE_KEY = stringPreferencesKey("selected_usb_device_key")
    val KEY_USB_DEVICE_PREFERENCES = stringPreferencesKey("usb_device_preferences_v1")

    private const val MAX_REMEMBERED_DEVICES = 32
    private val SAFE_KEY_REGEX = Regex("[^A-Za-z0-9:_-]")

    fun sanitizeDeviceKey(raw: String?): String? {
        val cleaned = raw?.trim()?.replace(SAFE_KEY_REGEX, "_")?.take(64)
        return cleaned?.takeIf { it.isNotEmpty() }
    }

    fun sanitizeDisplayName(raw: String?): String {
        val cleaned = raw
            ?.replace('|', ' ')
            ?.replace('\n', ' ')
            ?.replace('\r', ' ')
            ?.trim()
            ?.take(80)
        return cleaned?.takeIf { it.isNotEmpty() } ?: "USB Audio DAC"
    }

    fun readExclusiveEnabled(prefs: Preferences): Boolean =
        prefs[KEY_USB_EXCLUSIVE_ENABLED] ?: false

    fun readPauseOnDirectFailure(prefs: Preferences): Boolean =
        prefs[KEY_PAUSE_ON_DIRECT_OUTPUT_FAILURE] ?: false

    fun readSelectedDeviceKey(prefs: Preferences): String? =
        sanitizeDeviceKey(prefs[KEY_SELECTED_USB_DEVICE_KEY])

    fun readDevicePreferences(prefs: Preferences): Map<String, UsbDacDevicePreference> =
        decodeDevicePreferences(prefs[KEY_USB_DEVICE_PREFERENCES])

    fun writeAll(prefs: MutablePreferences, settings: PlaybackSettings) {
        prefs[KEY_USB_EXCLUSIVE_ENABLED] = settings.usbExclusiveEnabled
        prefs[KEY_PAUSE_ON_DIRECT_OUTPUT_FAILURE] = settings.pauseOnDirectOutputFailure
        val selectedKey = sanitizeDeviceKey(settings.selectedUsbDeviceKey)
        if (selectedKey != null) {
            prefs[KEY_SELECTED_USB_DEVICE_KEY] = selectedKey
        } else {
            prefs.remove(KEY_SELECTED_USB_DEVICE_KEY)
        }
        prefs[KEY_USB_DEVICE_PREFERENCES] = encodeDevicePreferences(settings.usbDevicePreferences)
    }

    fun upsertDevicePreference(prefs: MutablePreferences, preference: UsbDacDevicePreference) {
        val cleanKey = sanitizeDeviceKey(preference.deviceKey) ?: return
        val sanitized = preference.copy(
            deviceKey = cleanKey,
            displayName = sanitizeDisplayName(preference.displayName),
        )
        val current = decodeDevicePreferences(prefs[KEY_USB_DEVICE_PREFERENCES])
        prefs[KEY_USB_DEVICE_PREFERENCES] = encodeDevicePreferences(current + (cleanKey to sanitized))
    }

    fun encodeDevicePreferences(preferences: Map<String, UsbDacDevicePreference>): String =
        preferences.values
            .take(MAX_REMEMBERED_DEVICES)
            .mapNotNull { entry ->
                val cleanKey = sanitizeDeviceKey(entry.deviceKey) ?: return@mapNotNull null
                val cleanName = sanitizeDisplayName(entry.displayName)
                listOf(
                    cleanKey,
                    cleanName,
                    entry.exclusiveEnabled.toString(),
                    entry.preferredDsdMode.wireKey,
                ).joinToString("|")
            }
            .joinToString("\n")

    fun decodeDevicePreferences(raw: String?): Map<String, UsbDacDevicePreference> {
        if (raw.isNullOrBlank()) return emptyMap()
        val result = LinkedHashMap<String, UsbDacDevicePreference>()
        raw.lineSequence().forEach { line ->
            if (line.isBlank() || result.size >= MAX_REMEMBERED_DEVICES) return@forEach
            val parts = line.split('|', limit = 4)
            if (parts.size < 4) return@forEach
            val key = sanitizeDeviceKey(parts[0]) ?: return@forEach
            val name = sanitizeDisplayName(parts[1])
            val enabled = parts[2].toBooleanStrictOrNull() ?: false
            val mode = DsdOutputMode.fromWireOrLegacy(parts[3]) ?: DsdOutputMode.AUTO
            result[key] = UsbDacDevicePreference(
                deviceKey = key,
                displayName = name,
                exclusiveEnabled = enabled,
                preferredDsdMode = mode,
            )
        }
        return result
    }
}
