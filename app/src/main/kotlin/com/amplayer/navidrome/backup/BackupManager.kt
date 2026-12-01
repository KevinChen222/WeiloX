package com.amplayer.navidrome.backup

import android.content.Context
import android.net.Uri
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Versioned, credential-free JSON backup schema (`M6.13`) exported/imported via Android SAF
 * (`CreateDocument` / `OpenDocument`) with zero storage permission required.
 *
 * Security guardrail: passwords, tokens, and API keys are NEVER serialized into backup files;
 * only non-sensitive server endpoints, usernames, audio engine settings, appearance tiers, and
 * lyrics preferences are exported.
 */
@Serializable
data class AmPlayerBackupPayload(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val exportedAtEpochMs: Long = 0L,
    val themeModeName: String = "SYSTEM",
    val glassTierName: String = "BALANCED_HAZE",
    val wifiProfileKey: String = "raw:0",
    val cellularProfileKey: String = "opus:160",
    val replayGainModeName: String = "AUTO",
    val replayGainPreAmpDb: Double = 0.0,
    val crossfadeDurationSec: Int = 0,
    val lyricsShowTranslation: Boolean = true,
    val lyricsShowRomanization: Boolean = false,
    val lyricsEnableLrcLib: Boolean = false,
    val lyricsEnableAmllTtmlDb: Boolean = false,
    val servers: List<BackupServerProfile> = emptyList(),
) {
    companion object {
        const val CURRENT_SCHEMA_VERSION = 1
    }
}

@Serializable
data class BackupServerProfile(
    val name: String,
    val primaryUrl: String,
    val fallbackUrl: String? = null,
    val username: String,
    val authModeName: String,
    val allowInsecureHttp: Boolean = false,
)

object BackupManager {
    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun encode(payload: AmPlayerBackupPayload): String = json.encodeToString(payload)

    fun decode(rawJson: String): Result<AmPlayerBackupPayload> = runCatching {
        val parsed = json.decodeFromString<AmPlayerBackupPayload>(rawJson)
        require(parsed.schemaVersion in 1..AmPlayerBackupPayload.CURRENT_SCHEMA_VERSION) {
            "Unsupported backup schemaVersion: ${parsed.schemaVersion}"
        }
        parsed
    }

    fun writeToUri(context: Context, uri: Uri, payload: AmPlayerBackupPayload): Result<Unit> =
        runCatching {
            val encoded = encode(payload)
            context.contentResolver.openOutputStream(uri)?.bufferedWriter()?.use { writer ->
                writer.write(encoded)
            } ?: error("Unable to open output stream for $uri")
        }

    fun readFromUri(context: Context, uri: Uri): Result<AmPlayerBackupPayload> =
        runCatching {
            val content = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use {
                it.readText()
            } ?: error("Unable to open input stream for $uri")
            decode(content).getOrThrow()
        }
}
