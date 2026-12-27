package com.amplayer.navidrome.core.automation.spi

import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsSource
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Typed live playback, overlay, and lyrics telemetry surfaced directly in `/v1/state`.
 */
data class AutomationPlaybackStateDetails(
    val positionMs: Long? = null,
    val durationMs: Long? = null,
    val bufferedPositionMs: Long? = null,
    val playbackSpeed: Float? = null,
    val currentTrackTitle: String? = null,
    val currentTrackArtist: String? = null,
    val currentAlbumTitle: String? = null,
    val shuffleEnabled: Boolean? = null,
    val repeatMode: String? = null,
    val autoplayEnabled: Boolean? = null,
    val isFavorite: Boolean? = null,
    val activeOverlay: String? = null,
    val lyricsOffsetMs: Long? = null,
    val lyricsBlurEnabled: Boolean? = null,
    val lyricsImmersive: Boolean? = null,
    val lyricsShowTranslation: Boolean? = null,
    val lyricsShowRomanization: Boolean? = null,
    val lyricsHasTranslation: Boolean? = null,
    val lyricsHasRomanization: Boolean? = null,
    val lyricsHasFurigana: Boolean? = null,
    val activeAudioFocus: Boolean? = null,
)

/**
 * Redacted host state snapshot supplied by the application shell without exposing concrete
 * UI, ViewModel, or navigation implementation types to `:core:automation`.
 */
data class AutomationHostStateSnapshot(
    val currentRoute: String? = null,
    val activeServerId: String? = null,
    val activeAccountRef: String? = null,
    val playbackState: String? = null,
    val extras: Map<String, String> = emptyMap(),
    val details: AutomationPlaybackStateDetails? = null,
)

/**
 * SPI implemented by the host application to supply current route, active server/account
 * identifiers, playback summary, and safe diagnostic extras.
 */
interface AutomationHostStateProvider {
    fun currentHostState(): AutomationHostStateSnapshot
}

/**
 * Fallback [AutomationHostStateProvider] used when no host binding is installed.
 */
object EmptyAutomationHostStateProvider : AutomationHostStateProvider {
    override fun currentHostState(): AutomationHostStateSnapshot = AutomationHostStateSnapshot()
}

/**
 * Catalog of [DiagnosticsSource] registrations discoverable over automation diagnostics endpoints.
 */
interface AutomationDiagnosticsCatalog {
    fun listSources(): List<DiagnosticsSource>
    fun findSource(id: String): DiagnosticsSource? = listSources().firstOrNull { it.descriptor.id == id }
}

/**
 * Default Hilt-backed [AutomationDiagnosticsCatalog] aggregating multibound [DiagnosticsSource]s.
 */
@Singleton
class DefaultAutomationDiagnosticsCatalog @Inject constructor(
    private val sources: Set<@JvmSuppressWildcards DiagnosticsSource>,
) : AutomationDiagnosticsCatalog {

    override fun listSources(): List<DiagnosticsSource> =
        sources.sortedBy { it.descriptor.id }
}

/**
 * Normalized command payload routed to an [AutomationCommandExtension].
 */
data class AutomationCommandRequest(
    val requestId: String,
    val method: String,
    val action: String,
    val target: String? = null,
    val arguments: Map<String, String> = emptyMap(),
)

/**
 * Structured outcome returned by an [AutomationCommandExtension].
 */
data class AutomationCommandResult(
    val ok: Boolean,
    val payloadJson: String,
    val errorCode: String? = null,
    val message: String? = null,
    val mutationCommitted: Boolean = false,
    val committedTargetKind: String? = null,
    val committedSanitizedSummary: String? = null,
    val awaitingUserConfirmation: Boolean = false,
)

/**
 * SPI for host-registered automation actions executed after session, self-elevation,
 * and scope checks pass.
 */
interface AutomationCommandExtension {
    val extensionId: String
    val supportedActions: Set<String>
    val requiredScopes: Set<AdbAutomationScope>

    suspend fun execute(request: AutomationCommandRequest): AutomationCommandResult
}
