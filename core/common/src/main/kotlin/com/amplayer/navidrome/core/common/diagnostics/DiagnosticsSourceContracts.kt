package com.amplayer.navidrome.core.common.diagnostics

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * Static metadata describing a registered [DiagnosticsSource] and its gating bit.
 */
data class DiagnosticsSourceDescriptor(
    val id: String,
    val domain: String,
    val gateBit: Long,
    val summary: String,
    val redactionPolicy: String = "redacted_by_default",
    val schemaVersion: Int = 1,
) {
    init {
        require(id.isNotBlank()) { "DiagnosticsSourceDescriptor.id must not be blank" }
        require(domain.isNotBlank()) { "DiagnosticsSourceDescriptor.domain must not be blank" }
        require(gateBit != DiagnosticsGate.BIT_NONE) { "DiagnosticsSourceDescriptor.gateBit must be non-zero" }
        require(schemaVersion > 0) { "DiagnosticsSourceDescriptor.schemaVersion must be positive" }
    }
}

/**
 * Cross-module SPI implemented by subsystems that expose redacted JSON diagnostic snapshots
 * when their [DiagnosticsSourceDescriptor.gateBit] is enabled in [DiagnosticsGate].
 */
interface DiagnosticsSource {

    val descriptor: DiagnosticsSourceDescriptor

    fun isActive(): Boolean = DiagnosticsGate.isEnabled(descriptor.gateBit)

    suspend fun collectSnapshotJson(
        correlationId: String? = null,
        maxBytes: Int = DEFAULT_MAX_SNAPSHOT_BYTES,
    ): String

    companion object {
        const val DEFAULT_MAX_SNAPSHOT_BYTES: Int = 64 * 1024
    }
}

/**
 * Coroutine context element propagating automation request correlation metadata across
 * suspend calls without coupling downstream modules to automation transport types.
 */
data class DiagnosticsCorrelationContext(
    val requestId: String,
    val correlationId: String = requestId,
    val origin: String = "automation",
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<DiagnosticsCorrelationContext>
}

/**
 * Returns the active [DiagnosticsCorrelationContext] in this coroutine context, or null.
 */
fun CoroutineContext.diagnosticsCorrelation(): DiagnosticsCorrelationContext? =
    this[DiagnosticsCorrelationContext]
