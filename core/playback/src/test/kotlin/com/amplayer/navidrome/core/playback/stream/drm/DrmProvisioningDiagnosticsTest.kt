package com.amplayer.navidrome.core.playback.stream.drm

import android.media.DeniedByServerException
import android.media.MediaDrm
import android.media.NotProvisionedException
import android.net.TestStringUri
import android.os.PersistableBundle
import androidx.media3.common.C
import androidx.media3.common.DrmInitData
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.CryptoConfig
import androidx.media3.exoplayer.drm.ExoMediaDrm
import androidx.media3.exoplayer.drm.MediaDrmCallbackException
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.playback.AudioOutputFallbackCoordinator
import com.amplayer.navidrome.core.playback.R
import com.amplayer.navidrome.core.playback.network.NasResilientLoadErrorPolicy
import com.amplayer.navidrome.core.playback.stream.DrmCallbackStageException
import com.amplayer.navidrome.core.playback.stream.DrmNetworkStage
import com.amplayer.navidrome.core.playback.stream.DrmRequestPhase
import com.amplayer.navidrome.core.playback.stream.PlaybackFailureKind
import com.amplayer.navidrome.core.playback.stream.PlaybackFailurePhase
import com.amplayer.navidrome.core.playback.stream.PlaybackStringResolver
import com.amplayer.navidrome.core.playback.stream.PluginDrmLoadErrorHandlingPolicy
import com.amplayer.navidrome.core.playback.stream.PluginMediaDrmCallback
import com.amplayer.navidrome.core.playback.stream.buildPlaybackFailureDiagnosticSummary
import com.amplayer.navidrome.core.playback.stream.classifyPlaybackFailure
import com.amplayer.navidrome.core.playback.stream.classifyPlaybackPhase
import com.amplayer.navidrome.core.playback.stream.playbackFailureDetails
import com.amplayer.navidrome.core.playback.stream.safePlaybackMessage
import com.amplayer.navidrome.core.source.PluginDiagnosticFailureSummary
import com.amplayer.navidrome.core.source.PluginDiagnosticLogEntry
import com.amplayer.navidrome.core.source.PluginDiagnosticLogger
import com.amplayer.navidrome.core.source.PluginDrmConfig
import com.amplayer.navidrome.core.source.PluginDrmScheme
import com.amplayer.navidrome.core.source.PluginLogCategory
import com.amplayer.navidrome.core.source.PluginLogLevel
import com.amplayer.navidrome.core.subsonic.PluginOkHttpClientFactory
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

@UnstableApi
class DrmProvisioningDiagnosticsTest {

    private val pluginServerId = ServerId("plugin:drm-test")

    @Test
    fun getProvisionRequestFailureRoutesCleanlyWithoutHttpOrRetriesAndClassifiesUnder6002And1004() {
        val server = MockWebServer()
        server.start()
        try {
            val logger = CapturingDiagnosticLogger()
            val tracker = DrmSessionDiagnosticTracker(
                serverId = pluginServerId,
                scheme = PluginDrmScheme.WIDEVINE,
                diagnosticLogger = logger,
                nowEpochMsProvider = { 1_700_000_000_000L },
            )
            val simulatedPlatformError = SimulatedMediaDrmStateException(
                diagnosticInfo = "android.media.MediaDrm:ERROR_DRM_GENERIC_PLUGIN",
                errorCode = 0,
                vendorError = null, // absent must stay null (distinct from 0)
                oemError = 0,
                errorContext = 0,
                isTransient = false,
            )
            val fakeDelegate = FakeExoMediaDrm(
                onOpenSession = { throw NotProvisionedException("not provisioned") },
                onGetProvisionRequest = { throw simulatedPlatformError },
            )
            val observingDrm = ObservingExoMediaDrm(
                delegate = fakeDelegate,
                tracker = tracker,
                sessionSecurityLevelReader = {
                    fail("Security level must never be queried when openSession fails")
                    DrmSessionSecurityLevel.ReadFailed
                },
            )

            // 1. openSession throws NotProvisionedException -> recorded & rethrown cleanly
            try {
                observingDrm.openSession()
                fail("Expected NotProvisionedException")
            } catch (_: NotProvisionedException) {
                // Expected
            }
            assertEquals(DrmSessionSecurityLevel.SessionNotOpened, tracker.currentSecurityLevel())

            // 2. getProvisionRequest fails -> captured & converted to sentinel (never throws uncaught!)
            val sentinelRequest = observingDrm.getProvisionRequest()
            assertEquals(DrmSessionDiagnosticTracker.LOCAL_PROVISION_FAILURE_SENTINEL, sentinelRequest.defaultUrl)
            assertEquals(0, sentinelRequest.data.size)

            // 3. PluginMediaDrmCallback intercepts sentinel with ZERO HTTP traffic
            val callback = PluginMediaDrmCallback(
                serverId = pluginServerId,
                drmConfig = PluginDrmConfig(
                    scheme = PluginDrmScheme.WIDEVINE,
                    licenseUrl = server.url("/license").toString(),
                ),
                pluginOkHttpClient = PluginOkHttpClientFactory.create("2.0.51"),
                uriParser = ::TestStringUri,
                diagnosticLogger = logger,
                diagnosticTracker = tracker,
            )
            val callbackEx = try {
                callback.executeProvisionRequest(C.WIDEVINE_UUID, sentinelRequest)
                fail("Expected MediaDrmCallbackException wrapping DrmNativeStageException")
                error("unreachable")
            } catch (ex: MediaDrmCallbackException) {
                ex
            }
            assertEquals("Local getProvisionRequest failure must not issue HTTP calls", 0, server.requestCount)

            val nativeStageEx = callbackEx.cause as? DrmNativeStageException
            assertNotNull("Expected DrmNativeStageException cause", nativeStageEx)
            assertEquals(DrmOperationStage.GET_PROVISION_REQUEST, nativeStageEx!!.stage)
            assertEquals(DrmSessionSecurityLevel.SessionNotOpened, nativeStageEx.sessionSecurityLevel)
            assertEquals(
                listOf(
                    "openSession(NotProvisionedException)",
                    "getProvisionRequest(FAILED:SimulatedMediaDrmStateException)",
                ),
                nativeStageEx.stageSequence,
            )
            assertEquals("android.media.MediaDrm:ERROR_DRM_GENERIC_PLUGIN", nativeStageEx.mediaDrmState?.diagnosticInfo)
            assertEquals(0, nativeStageEx.mediaDrmState?.errorCode)
            assertNull("Absent vendorError must remain null (not 0)", nativeStageEx.mediaDrmState?.vendorError)
            assertEquals(0, nativeStageEx.mediaDrmState?.oemError)
            assertEquals(0, nativeStageEx.mediaDrmState?.errorContext)
            assertEquals(false, nativeStageEx.mediaDrmState?.isTransient)
            assertTrue(nativeStageEx.mediaDrmState!!.redactedStackFrames.isNotEmpty())

            // 4. Zero retry loops across DRM policy, stream policy, and fallback coordinator
            assertEquals(
                C.TIME_UNSET,
                PluginDrmLoadErrorHandlingPolicy.computeRetryDelayMs(callbackEx, errorCount = 1),
            )
            assertFalse(NasResilientLoadErrorPolicy.isRetryableException(callbackEx))

            // 5. Classified identically as DRM_PROVISION_REQUEST_FAILED under BOTH 6002 and outer 1004
            val resolver: PlaybackStringResolver = { resId, _ -> "res:$resId" }
            val as6002 = playbackError(PlaybackException.ERROR_CODE_DRM_PROVISIONING_FAILED, callbackEx)
            val as1004 = playbackError(PlaybackException.ERROR_CODE_FAILED_RUNTIME_CHECK, nativeStageEx)
            for (err in listOf(as6002, as1004)) {
                assertEquals(PlaybackFailurePhase.PROVISIONING, classifyPlaybackPhase(err))
                assertEquals(PlaybackFailureKind.DRM_PROVISION_REQUEST_FAILED, classifyPlaybackFailure(err))
                assertEquals(
                    "res:${R.string.playback_error_drm_provision_request_failed}",
                    err.safePlaybackMessage(resolveString = resolver),
                )
                assertFalse(AudioOutputFallbackCoordinator.isCompatibleAudioDecoderFailureEligible(err))
                assertFalse(AudioOutputFallbackCoordinator.isAdaptiveUrlExpiryEligible(err))
                val details = playbackFailureDetails("playback", err)
                assertTrue(details.contains("drmStage=getProvisionRequest"))
                assertTrue(details.contains("secLevel=session_not_opened"))
                assertTrue(details.contains("cdmErr=0 vendorErr=absent oemErr=0 ctx=0"))
            }

            // 6. Independent failure summary stored with active pluginId and redacted fields
            val storedSummary = logger.latestFailureSummary("drm-test")
            assertNotNull(storedSummary)
            assertEquals("drm-test", storedSummary!!.pluginId)
            assertEquals(tracker.correlationId, storedSummary.correlationId)
            assertEquals("getProvisionRequest", storedSummary.failureStage)
            assertEquals(PluginDiagnosticFailureSummary.SECURITY_LEVEL_SESSION_NOT_OPENED, storedSummary.sessionSecurityLevel)
            assertEquals(0, storedSummary.mediaDrmErrorCode)
            assertNull(storedSummary.mediaDrmVendorError)
            assertEquals(0, storedSummary.mediaDrmOemError)
            assertEquals(0, storedSummary.mediaDrmErrorContext)
            assertEquals(2, storedSummary.stageSequence.size)

            // 7. Enrichment summary from outer PlaybackException(6002) retains full context
            val enriched = buildPlaybackFailureDiagnosticSummary(
                error = as6002,
                pluginId = "drm-test",
                summaryMessage = playbackFailureDetails("playback", as6002),
                timestampEpochMs = 1_700_000_001_000L,
                recentSummary = storedSummary,
            )
            assertEquals(PlaybackException.ERROR_CODE_DRM_PROVISIONING_FAILED, enriched.media3ErrorCode)
            assertEquals("DRM_PROVISION_REQUEST_FAILED", enriched.failureKind)
            assertEquals("getProvisionRequest", enriched.failureStage)
            assertEquals("session_not_opened", enriched.sessionSecurityLevel)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun neverInfersProvisionRequestStageFromBare1004OrExceptionTypeAndSeparatesDistinctStages() {
        val resolver: PlaybackStringResolver = { resId, _ -> "res:$resId" }

        // 1. Bare 1004 without explicit stage -> OTHER (never misclassified as provision request!)
        val generic1004 = playbackError(
            PlaybackException.ERROR_CODE_FAILED_RUNTIME_CHECK,
            IllegalStateException("generic runtime check"),
        )
        assertEquals(PlaybackFailureKind.OTHER, classifyPlaybackFailure(generic1004))

        // 2. Bare 1004 + MediaDrmStateFieldsProvider WITHOUT explicit DrmNativeStageException -> OTHER!
        val bareState1004 = playbackError(
            PlaybackException.ERROR_CODE_FAILED_RUNTIME_CHECK,
            SimulatedMediaDrmStateException("ERROR_DRM_GENERIC_PLUGIN", 0, null, 0, 0, false),
        )
        assertEquals(
            "Must never guess getProvisionRequest from bare 1004 + exception type alone",
            PlaybackFailureKind.OTHER,
            classifyPlaybackFailure(bareState1004),
        )

        // 3. Explicit provideProvisionResponse stage -> DRM_PROVISION_RESPONSE_FAILED
        val provRespErr = playbackError(
            PlaybackException.ERROR_CODE_DRM_SYSTEM_ERROR,
            DrmNativeStageException(
                correlationId = "drm-aaaa1111",
                stage = DrmOperationStage.PROVIDE_PROVISION_RESPONSE,
                scheme = PluginDrmScheme.WIDEVINE,
                sessionSecurityLevel = DrmSessionSecurityLevel.SessionNotOpened,
                stageSequence = listOf("provideProvisionResponse(FAILED:MediaDrmStateException)"),
                rootCauseName = "MediaDrmStateException",
            ),
        )
        assertEquals(PlaybackFailurePhase.PROVISIONING, classifyPlaybackPhase(provRespErr))
        assertEquals(PlaybackFailureKind.DRM_PROVISION_RESPONSE_FAILED, classifyPlaybackFailure(provRespErr))
        assertEquals(
            "res:${R.string.playback_error_drm_provision_response_failed}",
            provRespErr.safePlaybackMessage(resolveString = resolver),
        )

        // 4. Explicit openSession / getKeyRequest stage -> DRM_SESSION_FAILED
        val keyReqErr = playbackError(
            PlaybackException.ERROR_CODE_DRM_SYSTEM_ERROR,
            DrmNativeStageException(
                correlationId = "drm-bbbb2222",
                stage = DrmOperationStage.GET_KEY_REQUEST,
                scheme = PluginDrmScheme.WIDEVINE,
                sessionSecurityLevel = DrmSessionSecurityLevel.Actual("HW_SECURE_ALL(L1)", MediaDrm.SECURITY_LEVEL_HW_SECURE_ALL),
                stageSequence = listOf("openSession(ok)", "getKeyRequest(FAILED:MediaDrmStateException)"),
                rootCauseName = "MediaDrmStateException",
            ),
        )
        assertEquals(PlaybackFailurePhase.LICENSE, classifyPlaybackPhase(keyReqErr))
        assertEquals(PlaybackFailureKind.DRM_SESSION_FAILED, classifyPlaybackFailure(keyReqErr))
        assertEquals(
            "res:${R.string.playback_error_drm_session_failed}",
            keyReqErr.safePlaybackMessage(resolveString = resolver),
        )

        // 5. Provision HTTP timeout -> DRM_PROVISIONING_TIMEOUT (distinct from local getProvisionRequest)
        val provHttpTimeout = playbackError(
            PlaybackException.ERROR_CODE_DRM_PROVISIONING_FAILED,
            DrmCallbackStageException(
                phase = DrmRequestPhase.PROVISIONING,
                networkStage = DrmNetworkStage.TLS,
                attempt = 2,
                elapsedMs = 8_000L,
                rootCauseName = "SocketTimeoutException",
                cause = SocketTimeoutException("Read timed out"),
            ),
        )
        assertEquals(PlaybackFailureKind.DRM_PROVISIONING_TIMEOUT, classifyPlaybackFailure(provHttpTimeout))

        // 6. License rejection -> DRM_LICENSE_DENIED
        val licenseDenied = playbackError(
            PlaybackException.ERROR_CODE_DRM_DISALLOWED_OPERATION,
            DeniedByServerException("denied"),
        )
        assertEquals(PlaybackFailureKind.DRM_LICENSE_DENIED, classifyPlaybackFailure(licenseDenied))
    }

    @Test
    fun observingExoMediaDrmReadsActualOpenedSessionLevelPreventsDoubleReleaseAndIsolatesManualRetry() {
        val logger = CapturingDiagnosticLogger()
        val rawSessionId = "RAW_SECRET_DRM_SESSION_ID_98765".toByteArray()

        // 1. Opened session reads actual level (never logs raw session ID)
        val tracker1 = DrmSessionDiagnosticTracker(pluginServerId, PluginDrmScheme.WIDEVINE, logger)
        val delegate1 = FakeExoMediaDrm(onOpenSession = { rawSessionId.copyOf() })
        val drm1 = ObservingExoMediaDrm(
            delegate = delegate1,
            tracker = tracker1,
            sessionSecurityLevelReader = {
                DrmSessionSecurityLevel.fromMediaDrmConstant(MediaDrm.SECURITY_LEVEL_HW_SECURE_ALL)
            },
        )
        val sid = drm1.openSession()
        assertEquals(
            DrmSessionSecurityLevel.Actual("HW_SECURE_ALL(L1)", MediaDrm.SECURITY_LEVEL_HW_SECURE_ALL),
            tracker1.currentSecurityLevel(),
        )

        // Double closeSession only closes delegate once
        drm1.closeSession(sid)
        drm1.closeSession(sid)
        assertEquals(1, delegate1.closeSessionCalls.get())

        // Double release only releases delegate once
        drm1.release()
        drm1.release()
        assertEquals(1, delegate1.releaseCalls.get())

        // Verify raw session ID NEVER appears in any log entry
        for (entry in logger.entries) {
            val combined = "${entry.message} ${entry.detail.orEmpty()}"
            assertFalse("Raw session ID leaked in DRM logs: $combined", "RAW_SECRET_DRM_SESSION_ID" in combined)
        }

        // 2. Security level read failure records explicit ReadFailed (never device capability)
        val tracker2 = DrmSessionDiagnosticTracker(pluginServerId, PluginDrmScheme.WIDEVINE, logger)
        val delegate2 = FakeExoMediaDrm(onOpenSession = { byteArrayOf(1, 2, 3) })
        val drm2 = ObservingExoMediaDrm(
            delegate = delegate2,
            tracker = tracker2,
            sessionSecurityLevelReader = { throw IOException("hal error") },
        )
        drm2.openSession()
        assertEquals(DrmSessionSecurityLevel.ReadFailed, tracker2.currentSecurityLevel())
        // Releasing without explicit closeSession cleans up dangling session cleanly before release
        drm2.release()
        assertEquals(1, delegate2.closeSessionCalls.get())
        assertEquals(1, delegate2.releaseCalls.get())

        // 3. Manual retry creates isolated tracker with fresh correlation ID and clean initial state
        val trackerRetry = DrmSessionDiagnosticTracker(pluginServerId, PluginDrmScheme.WIDEVINE, logger)
        assertNotEquals(tracker1.correlationId, trackerRetry.correlationId)
        assertEquals(DrmSessionSecurityLevel.SessionNotOpened, trackerRetry.currentSecurityLevel())
        assertTrue(trackerRetry.stageSequenceSnapshot().isEmpty())
    }

    private fun playbackError(code: Int, cause: Throwable): PlaybackException =
        object : PlaybackException("redacted", cause, code, android.os.Bundle.EMPTY, 0L) {}

    private class SimulatedMediaDrmStateException(
        private val diagnosticInfo: String?,
        private val errorCode: Int?,
        private val vendorError: Int?,
        private val oemError: Int?,
        private val errorContext: Int?,
        private val isTransient: Boolean?,
    ) : IllegalStateException("Failed to get provision request"), MediaDrmStateFieldsProvider {
        override fun toMediaDrmStateDiagnostic(): MediaDrmStateDiagnostic = MediaDrmStateDiagnostic(
            diagnosticInfo = diagnosticInfo,
            errorCode = errorCode,
            vendorError = vendorError,
            oemError = oemError,
            errorContext = errorContext,
            isTransient = isTransient,
        )
    }

    private class FakeExoMediaDrm(
        private val onOpenSession: () -> ByteArray = { byteArrayOf(0x01) },
        private val onGetProvisionRequest: () -> ExoMediaDrm.ProvisionRequest = {
            ExoMediaDrm.ProvisionRequest(byteArrayOf(0x02), "https://provision.example.test")
        },
    ) : ExoMediaDrm {
        val closeSessionCalls = AtomicInteger(0)
        val releaseCalls = AtomicInteger(0)

        override fun setOnEventListener(listener: ExoMediaDrm.OnEventListener?) = Unit
        override fun setOnKeyStatusChangeListener(listener: ExoMediaDrm.OnKeyStatusChangeListener?) = Unit
        override fun setOnExpirationUpdateListener(listener: ExoMediaDrm.OnExpirationUpdateListener?) = Unit
        override fun openSession(): ByteArray = onOpenSession()
        override fun closeSession(sessionId: ByteArray) {
            closeSessionCalls.incrementAndGet()
        }

        override fun getKeyRequest(
            scope: ByteArray,
            schemeDatas: List<DrmInitData.SchemeData>?,
            keyType: Int,
            optionalParameters: HashMap<String, String>?,
        ): ExoMediaDrm.KeyRequest = ExoMediaDrm.KeyRequest(byteArrayOf(0x03), "")

        override fun provideKeyResponse(scope: ByteArray, response: ByteArray): ByteArray? = null
        override fun getProvisionRequest(): ExoMediaDrm.ProvisionRequest = onGetProvisionRequest()
        override fun provideProvisionResponse(response: ByteArray) = Unit
        override fun queryKeyStatus(sessionId: ByteArray): Map<String, String> = emptyMap()
        override fun requiresSecureDecoder(sessionId: ByteArray, mimeType: String): Boolean = false
        override fun acquire() = Unit
        override fun release() {
            releaseCalls.incrementAndGet()
        }

        override fun restoreKeys(sessionId: ByteArray, keySetId: ByteArray) = Unit
        override fun getMetrics(): PersistableBundle? = null
        override fun getPropertyString(propertyName: String): String = ""
        override fun getPropertyByteArray(propertyName: String): ByteArray = ByteArray(0)
        override fun setPropertyString(propertyName: String, value: String) = Unit
        override fun setPropertyByteArray(propertyName: String, value: ByteArray) = Unit
        override fun createCryptoConfig(sessionId: ByteArray): CryptoConfig = object : CryptoConfig {}
        override fun getCryptoType(): Int = C.CRYPTO_TYPE_FRAMEWORK
    }

    private class CapturingDiagnosticLogger : PluginDiagnosticLogger {
        val entries = CopyOnWriteArrayList<PluginDiagnosticLogEntry>()
        private val latest = AtomicReference<PluginDiagnosticFailureSummary?>()

        override fun log(
            level: PluginLogLevel,
            category: PluginLogCategory,
            pluginId: String?,
            event: String,
            message: String,
            detail: String?,
        ) {
            entries.add(PluginDiagnosticLogEntry(0L, level, category, pluginId, event, message, detail))
        }

        override fun recordFailureSummary(summary: PluginDiagnosticFailureSummary) {
            latest.set(summary.sanitized())
        }

        override fun latestFailureSummary(pluginId: String?): PluginDiagnosticFailureSummary? {
            val current = latest.get() ?: return null
            return if (pluginId == null || current.pluginId == pluginId) current else null
        }

        override fun snapshot(pluginId: String?, limit: Int): List<PluginDiagnosticLogEntry> = entries.toList()
        override fun entryCount(pluginId: String?): Int = entries.size
        override fun clear(pluginId: String?) {
            entries.clear()
            latest.set(null)
        }
    }
}
