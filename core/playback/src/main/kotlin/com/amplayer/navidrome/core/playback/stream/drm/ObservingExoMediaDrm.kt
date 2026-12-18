package com.amplayer.navidrome.core.playback.stream.drm

import android.media.DeniedByServerException
import android.media.MediaDrm
import android.media.NotProvisionedException
import android.media.ResourceBusyException
import androidx.media3.common.DrmInitData
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.CryptoConfig
import androidx.media3.exoplayer.drm.DrmUtil
import androidx.media3.exoplayer.drm.ExoMediaDrm
import androidx.media3.exoplayer.drm.FrameworkMediaDrm
import com.amplayer.navidrome.core.playback.stream.DrmKeySessionMetadata
import com.amplayer.navidrome.core.playback.stream.DrmKeySessionMetadataStore
import com.amplayer.navidrome.core.source.PluginLogLevel
import java.lang.reflect.Field
import java.util.Base64

/**
 * Lifecycle-observing [ExoMediaDrm] decorator capturing explicit native DRM stages, actual
 * opened-session security level (`MediaDrm.getSecurityLevel(sessionId)`), PSSH/KID metadata,
 * double-close / double-release protection, and safe Media3 `getProvisionRequest()` failure
 * handoff.
 *
 * Key Media3 `1.11.1` invariant addressed:
 * `DefaultDrmSession.provision()` calls [ExoMediaDrm.getProvisionRequest] without a `try/catch`,
 * so an unchecked `MediaDrmStateException` escapes `DefaultDrmSession.acquire()` before
 * `DefaultDrmSessionManager` tracks the session — leaking `HandlerThread("ExoPlayer:DrmRequestHandler")`,
 * wedging `ProvisioningManagerImpl`, and surfacing as generic `PlaybackException(1004)`.
 * Intercepting `getProvisionRequest()` failures here and returning
 * [DrmSessionDiagnosticTracker.LOCAL_PROVISION_FAILURE_SENTINEL] routes the error cleanly
 * through `PluginMediaDrmCallback.executeProvisionRequest()` with zero HTTP requests, zero retries,
 * and full thread/session cleanup.
 */
@UnstableApi
internal class ObservingExoMediaDrm(
    private val delegate: ExoMediaDrm,
    private val metadataStore: DrmKeySessionMetadataStore? = null,
    private val tracker: DrmSessionDiagnosticTracker? = null,
    private val sessionSecurityLevelReader: (ByteArray) -> DrmSessionSecurityLevel =
        FrameworkMediaDrmSecurityLevelReader.forDelegate(delegate),
) : ExoMediaDrm by delegate {

    private class ByteArrayKey(private val bytes: ByteArray) {
        private val hash: Int = bytes.contentHashCode()
        override fun hashCode(): Int = hash
        override fun equals(other: Any?): Boolean =
            other is ByteArrayKey && bytes.contentEquals(other.bytes)
    }

    private val lifecycleLock = Any()
    private val openSessions = LinkedHashMap<ByteArrayKey, ByteArray>()
    private var refCount: Int = 1

    override fun openSession(): ByteArray {
        return try {
            val sessionId = delegate.openSession()
            val copy = sessionId.copyOf()
            synchronized(lifecycleLock) {
                openSessions[ByteArrayKey(copy)] = copy
            }
            val level = readActualSessionSecurityLevel(sessionId)
            tracker?.recordSessionSecurityLevel(level)
            tracker?.recordStageEvent(
                stage = DrmOperationStage.OPEN_SESSION,
                outcome = "ok",
                level = PluginLogLevel.INFO,
            )
            sessionId
        } catch (notProvisioned: NotProvisionedException) {
            tracker?.recordStageEvent(
                stage = DrmOperationStage.OPEN_SESSION,
                outcome = "NotProvisionedException",
                level = PluginLogLevel.WARN,
            )
            throw notProvisioned
        } catch (busy: ResourceBusyException) {
            tracker?.recordStageEvent(
                stage = DrmOperationStage.OPEN_SESSION,
                outcome = "ResourceBusyException",
                level = PluginLogLevel.WARN,
            )
            throw busy
        } catch (error: NoSuchMethodError) {
            // Android 14 MediaDrm native constructor quirk handled directly by Media3 DrmUtil.
            when {
                DrmUtil.isFailureToConstructNotProvisionedException(error) -> {
                    tracker?.recordStageEvent(
                        stage = DrmOperationStage.OPEN_SESSION,
                        outcome = "NotProvisionedException",
                        level = PluginLogLevel.WARN,
                    )
                    throw error
                }
                DrmUtil.isFailureToConstructResourceBusyException(error) -> {
                    tracker?.recordStageEvent(
                        stage = DrmOperationStage.OPEN_SESSION,
                        outcome = "ResourceBusyException",
                        level = PluginLogLevel.WARN,
                    )
                    throw error
                }
                else -> throw error
            }
        } catch (error: Exception) {
            val wrapped = tracker?.buildAndRecordStageFailure(DrmOperationStage.OPEN_SESSION, error)
            throw wrapped ?: error
        }
    }

    override fun getProvisionRequest(): ExoMediaDrm.ProvisionRequest {
        return try {
            val request = delegate.getProvisionRequest()
            tracker?.recordStageEvent(
                stage = DrmOperationStage.GET_PROVISION_REQUEST,
                outcome = "ok",
                level = PluginLogLevel.INFO,
            )
            request
        } catch (error: Exception) {
            val activeTracker = tracker ?: throw error
            val failure = activeTracker.buildAndRecordStageFailure(
                stage = DrmOperationStage.GET_PROVISION_REQUEST,
                cause = error,
            )
            activeTracker.recordPendingProvisionFailure(failure)
            ExoMediaDrm.ProvisionRequest(
                ByteArray(0),
                DrmSessionDiagnosticTracker.LOCAL_PROVISION_FAILURE_SENTINEL,
            )
        }
    }

    override fun provideProvisionResponse(response: ByteArray) {
        try {
            delegate.provideProvisionResponse(response)
            tracker?.recordStageEvent(
                stage = DrmOperationStage.PROVIDE_PROVISION_RESPONSE,
                outcome = "ok",
                level = PluginLogLevel.INFO,
            )
        } catch (error: Exception) {
            val wrapped = tracker?.buildAndRecordStageFailure(DrmOperationStage.PROVIDE_PROVISION_RESPONSE, error)
            throw wrapped ?: error
        }
    }

    override fun getKeyRequest(
        scope: ByteArray,
        schemeDatas: List<DrmInitData.SchemeData>?,
        keyType: Int,
        optionalParameters: HashMap<String, String>?,
    ): ExoMediaDrm.KeyRequest {
        val keyRequest = try {
            delegate.getKeyRequest(scope, schemeDatas, keyType, optionalParameters)
        } catch (notProvisioned: NotProvisionedException) {
            tracker?.recordStageEvent(
                stage = DrmOperationStage.GET_KEY_REQUEST,
                outcome = "NotProvisionedException",
                level = PluginLogLevel.WARN,
            )
            throw notProvisioned
        } catch (error: NoSuchMethodError) {
            if (DrmUtil.isFailureToConstructNotProvisionedException(error)) {
                tracker?.recordStageEvent(
                    stage = DrmOperationStage.GET_KEY_REQUEST,
                    outcome = "NotProvisionedException",
                    level = PluginLogLevel.WARN,
                )
            }
            throw error
        } catch (error: Exception) {
            val wrapped = tracker?.buildAndRecordStageFailure(DrmOperationStage.GET_KEY_REQUEST, error)
            throw wrapped ?: error
        }
        tracker?.recordStageEvent(
            stage = DrmOperationStage.GET_KEY_REQUEST,
            outcome = "ok",
            level = PluginLogLevel.DEBUG,
        )
        captureKeySessionMetadata(schemeDatas, keyRequest)
        return keyRequest
    }

    override fun provideKeyResponse(scope: ByteArray, response: ByteArray): ByteArray? {
        return try {
            val keySetId = delegate.provideKeyResponse(scope, response)
            tracker?.recordStageEvent(
                stage = DrmOperationStage.PROVIDE_KEY_RESPONSE,
                outcome = "ok",
                level = PluginLogLevel.INFO,
            )
            keySetId
        } catch (notProvisioned: NotProvisionedException) {
            tracker?.recordStageEvent(
                stage = DrmOperationStage.PROVIDE_KEY_RESPONSE,
                outcome = "NotProvisionedException",
                level = PluginLogLevel.WARN,
            )
            throw notProvisioned
        } catch (denied: DeniedByServerException) {
            tracker?.buildAndRecordStageFailure(DrmOperationStage.PROVIDE_KEY_RESPONSE, denied)
            throw denied
        } catch (error: NoSuchMethodError) {
            if (DrmUtil.isFailureToConstructNotProvisionedException(error)) {
                tracker?.recordStageEvent(
                    stage = DrmOperationStage.PROVIDE_KEY_RESPONSE,
                    outcome = "NotProvisionedException",
                    level = PluginLogLevel.WARN,
                )
            }
            throw error
        } catch (error: Exception) {
            val wrapped = tracker?.buildAndRecordStageFailure(DrmOperationStage.PROVIDE_KEY_RESPONSE, error)
            throw wrapped ?: error
        }
    }

    override fun createCryptoConfig(sessionId: ByteArray): CryptoConfig {
        return try {
            val config = delegate.createCryptoConfig(sessionId)
            tracker?.recordStageEvent(
                stage = DrmOperationStage.CREATE_CRYPTO_CONFIG,
                outcome = "ok",
                level = PluginLogLevel.DEBUG,
            )
            config
        } catch (error: Exception) {
            val wrapped = tracker?.buildAndRecordStageFailure(DrmOperationStage.CREATE_CRYPTO_CONFIG, error)
            throw wrapped ?: error
        }
    }

    override fun closeSession(sessionId: ByteArray) {
        val key = ByteArrayKey(sessionId.copyOf())
        val shouldClose = synchronized(lifecycleLock) { openSessions.remove(key) != null }
        if (!shouldClose) {
            tracker?.recordStageEvent(
                stage = DrmOperationStage.CLOSE_SESSION,
                outcome = "skipped_already_closed",
                level = PluginLogLevel.DEBUG,
            )
            return
        }
        try {
            delegate.closeSession(sessionId)
            tracker?.recordStageEvent(
                stage = DrmOperationStage.CLOSE_SESSION,
                outcome = "ok",
                level = PluginLogLevel.DEBUG,
            )
        } catch (error: Exception) {
            tracker?.recordStageEvent(
                stage = DrmOperationStage.CLOSE_SESSION,
                outcome = "error:${error.javaClass.simpleName}",
                level = PluginLogLevel.WARN,
            )
        }
    }

    override fun acquire() {
        synchronized(lifecycleLock) {
            if (refCount <= 0) return
            refCount++
        }
        delegate.acquire()
    }

    override fun release() {
        val shouldDelegateRelease: Boolean
        val danglingSessions: List<ByteArray>
        synchronized(lifecycleLock) {
            if (refCount <= 0) {
                tracker?.recordStageEvent(
                    stage = DrmOperationStage.RELEASE,
                    outcome = "skipped_already_released",
                    level = PluginLogLevel.DEBUG,
                )
                return
            }
            refCount--
            shouldDelegateRelease = true
            danglingSessions = if (refCount == 0 && openSessions.isNotEmpty()) {
                val remaining = openSessions.values.toList()
                openSessions.clear()
                remaining
            } else {
                emptyList()
            }
        }
        if (shouldDelegateRelease) {
            for (dangling in danglingSessions) {
                try {
                    delegate.closeSession(dangling)
                } catch (error: Exception) {
                    tracker?.recordStageEvent(
                        stage = DrmOperationStage.CLOSE_SESSION,
                        outcome = "release_cleanup_error:${error.javaClass.simpleName}",
                        level = PluginLogLevel.WARN,
                    )
                }
            }
            try {
                delegate.release()
                tracker?.recordStageEvent(
                    stage = DrmOperationStage.RELEASE,
                    outcome = if (danglingSessions.isNotEmpty()) "ok_closedDangling=${danglingSessions.size}" else "ok",
                    level = PluginLogLevel.DEBUG,
                )
            } catch (error: Exception) {
                tracker?.recordStageEvent(
                    stage = DrmOperationStage.RELEASE,
                    outcome = "error:${error.javaClass.simpleName}",
                    level = PluginLogLevel.WARN,
                )
            }
        }
    }

    private fun readActualSessionSecurityLevel(sessionId: ByteArray): DrmSessionSecurityLevel =
        try {
            sessionSecurityLevelReader(sessionId)
        } catch (_: Exception) {
            DrmSessionSecurityLevel.ReadFailed
        }

    private fun captureKeySessionMetadata(
        schemeDatas: List<DrmInitData.SchemeData>?,
        keyRequest: ExoMediaDrm.KeyRequest,
    ) {
        val store = metadataStore ?: return
        val firstWithInitData = schemeDatas?.firstOrNull { it.data != null && it.data!!.isNotEmpty() }
        val initData = firstWithInitData?.data
        val initDataBase64 = initData?.let { Base64.getEncoder().encodeToString(it) }
        val keyIds = initData?.let(DrmKeySessionMetadataStore::extractKeyIdsFromPssh).orEmpty()
        val keyServerUrl = keyRequest.licenseServerUrl.trim().takeIf { it.isNotEmpty() }
            ?: firstWithInitData?.licenseServerUrl?.trim()?.takeIf { it.isNotEmpty() }
        if (initDataBase64 != null || keyIds.isNotEmpty() || keyServerUrl != null) {
            store.record(
                challenge = keyRequest.data,
                metadata = DrmKeySessionMetadata(
                    initDataBase64 = initDataBase64,
                    keyIds = keyIds,
                    keyServerUrl = keyServerUrl,
                ),
            )
        }
    }
}

/**
 * Reads actual per-session security level from a [FrameworkMediaDrm]'s underlying
 * [MediaDrm.getSecurityLevel] (Android API 28+, always present on `minSdk = 34`).
 * Never falls back to device-level capabilities or `getPropertyString("securityLevel")`.
 */
@UnstableApi
internal object FrameworkMediaDrmSecurityLevelReader {
    private val mediaDrmField: Field? by lazy {
        runCatching {
            FrameworkMediaDrm::class.java.getDeclaredField("mediaDrm").apply {
                isAccessible = true
            }
        }.getOrNull()
    }

    fun forDelegate(delegate: ExoMediaDrm): (ByteArray) -> DrmSessionSecurityLevel {
        val frameworkDrm = delegate as? FrameworkMediaDrm
            ?: return { DrmSessionSecurityLevel.ReadFailed }
        return { sessionId ->
            val rawDrm = runCatching { mediaDrmField?.get(frameworkDrm) as? MediaDrm }.getOrNull()
            if (rawDrm == null) {
                DrmSessionSecurityLevel.ReadFailed
            } else {
                try {
                    DrmSessionSecurityLevel.fromMediaDrmConstant(rawDrm.getSecurityLevel(sessionId))
                } catch (_: Exception) {
                    DrmSessionSecurityLevel.ReadFailed
                }
            }
        }
    }
}
