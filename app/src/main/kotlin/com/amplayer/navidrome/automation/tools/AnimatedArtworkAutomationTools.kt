package com.amplayer.navidrome.automation.tools

import android.os.Handler
import android.os.Looper
import com.amplayer.navidrome.core.automation.navigation.UiTargetParamSpec
import com.amplayer.navidrome.core.automation.protocol.AutomationErrorCodes
import com.amplayer.navidrome.core.automation.protocol.AutomationJson
import com.amplayer.navidrome.core.automation.registry.AutomationToolContributor
import com.amplayer.navidrome.core.automation.registry.AutomationToolDescriptor
import com.amplayer.navidrome.core.automation.registry.AutomationToolRequest
import com.amplayer.navidrome.core.automation.registry.AutomationToolResult
import com.amplayer.navidrome.core.automation.registry.ToolSideEffectLevel
import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.automation.session.AdbAutomationSessionManager
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkFaultConfig
import com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkTestFaultPolicy
import com.amplayer.navidrome.ui.artwork.AnimatedArtworkRuntime
import com.amplayer.navidrome.ui.artwork.playerHandoff
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import java.io.File
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

object AnimatedArtworkToolNames {
    const val CLEAR_CACHE: String = "artwork.animated.clear_cache"
    const val FAULT_INJECT: String = "artwork.animated.fault_inject"

    const val ARG_RESET: String = "reset"
    const val ARG_METADATA_DELAY_MS: String = "metadataDelayMs"
    const val ARG_VIDEO_OPEN_DELAY_MS: String = "videoOpenDelayMs"
    const val ARG_FAIL_NEXT_VIDEO_LOADS: String = "failNextVideoLoads"
    const val ARG_TTL_MS: String = "ttlMs"
    const val ARG_RESET_FAULT_POLICY: String = "resetFaultPolicy"

    const val REASON_CLEAR_CACHE: String = "automation_clear_cache"
}

@Serializable
data class AnimatedArtworkClearCacheResponse(
    val ok: Boolean = true,
    val requestId: String,
    val freedBytes: Long = 0L,
    val bytesBefore: Long = 0L,
    val bytesAfter: Long = 0L,
    val decoderReleased: Boolean = false,
    val liveHandoffCleared: Boolean = false,
    val playerHandoffCleared: Boolean = false,
    val resolverCacheCleared: Boolean = false,
    val warmCacheCleared: Boolean = false,
    val diskCacheCleared: Boolean = false,
    val faultPolicyReset: Boolean = false,
    val errorCode: String? = null,
    val message: String? = null,
)

@Serializable
data class AnimatedArtworkFaultInjectResponse(
    val ok: Boolean = true,
    val requestId: String,
    val active: Boolean = false,
    val reset: Boolean = false,
    val metadataDelayMs: Long = 0L,
    val videoOpenDelayMs: Long = 0L,
    val failNextVideoLoads: Int = 0,
    val remainingVideoLoadFailures: Int = 0,
    val ttlMs: Long = 0L,
    val maxTtlMs: Long = AnimatedArtworkTestFaultPolicy.MAX_TTL_MS,
    val errorCode: String? = null,
    val message: String? = null,
)

internal data class AnimatedArtworkClearLayerResult(
    val bytesBefore: Long,
    val bytesAfter: Long,
    val decoderReleased: Boolean,
    val liveHandoffCleared: Boolean,
    val playerHandoffCleared: Boolean,
    val resolverCacheCleared: Boolean,
    val warmCacheCleared: Boolean,
    val diskCacheCleared: Boolean,
)

internal interface AnimatedArtworkClearCacheBackend {
    suspend fun clearAllLayers(): AnimatedArtworkClearLayerResult
}

internal class RuntimeAnimatedArtworkClearCacheBackend(
    private val runtime: AnimatedArtworkRuntime,
) : AnimatedArtworkClearCacheBackend {
    override suspend fun clearAllLayers(): AnimatedArtworkClearLayerResult {
        val diskCache = runtime.videoPool.diskCache
        val cacheDir = diskCache.cacheDirectory()
        val bytesBefore = withContext(Dispatchers.IO) {
            maxOf(diskCache.currentSizeBytes(), directorySizeBytes(cacheDir))
        }

        // Release the single Media3 ExoPlayer decoder synchronously on main before tearing down
        // SimpleCache files on disk so zero decoders or cache handles leak (guard C7).
        releaseDecoderSynchronouslyOnMain()
        runtime.liveHandoff.clear()
        runtime.playerHandoff.clear()
        runtime.resolver.clearCache()
        withContext(Dispatchers.IO) {
            diskCache.clear()
        }

        val bytesAfter = withContext(Dispatchers.IO) {
            maxOf(diskCache.currentSizeBytes(), directorySizeBytes(cacheDir))
        }
        return AnimatedArtworkClearLayerResult(
            bytesBefore = bytesBefore,
            bytesAfter = bytesAfter,
            decoderReleased = true,
            liveHandoffCleared = true,
            playerHandoffCleared = true,
            resolverCacheCleared = true,
            warmCacheCleared = true,
            diskCacheCleared = true,
        )
    }

    private fun releaseDecoderSynchronouslyOnMain() {
        val mainLooper = Looper.getMainLooper()
        if (mainLooper == null || Looper.myLooper() === mainLooper) {
            runtime.videoPool.releaseDecoder(AnimatedArtworkToolNames.REASON_CLEAR_CACHE)
            return
        }
        val latch = CountDownLatch(1)
        val posted = Handler(mainLooper).post {
            try {
                runtime.videoPool.releaseDecoder(AnimatedArtworkToolNames.REASON_CLEAR_CACHE)
            } finally {
                latch.countDown()
            }
        }
        if (posted) {
            try {
                latch.await(MAIN_RELEASE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        } else {
            runtime.videoPool.releaseDecoder(AnimatedArtworkToolNames.REASON_CLEAR_CACHE)
        }
    }

    private fun directorySizeBytes(dir: File): Long {
        if (!dir.exists()) return 0L
        if (dir.isFile) return dir.length()
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    private companion object {
        const val MAIN_RELEASE_TIMEOUT_MS: Long = 500L
    }
}

/**
 * Automation tool (`artwork.animated.clear_cache`) atomically clearing all animated artwork layers
 * (single Media3 decoder, Album/Player live handoff slots, resolver + warm cache, and Media3 disk
 * cache) so M3 cold-cache verification starts from a clean slate without adding any Settings UI.
 */
@Singleton
class AnimatedArtworkClearCacheTool internal constructor(
    private val backend: AnimatedArtworkClearCacheBackend,
) : AutomationToolContributor {

    @Inject
    constructor(
        runtime: AnimatedArtworkRuntime,
    ) : this(RuntimeAnimatedArtworkClearCacheBackend(runtime))

    override val descriptor: AutomationToolDescriptor = AutomationToolDescriptor(
        id = AnimatedArtworkToolNames.CLEAR_CACHE,
        description = "Atomically release the animated artwork decoder and clear live handoff, resolver, warm, and disk caches",
        parametersSchema = listOf(
            UiTargetParamSpec(
                name = AnimatedArtworkToolNames.ARG_RESET_FAULT_POLICY,
                type = "bool",
                required = false,
                description = "Also reset any active animated artwork fault injection policy (default false)",
            ),
        ),
        returnSchema = "AnimatedArtworkClearCacheResponse",
        requiredScopes = REQUIRED_SCOPES,
        sideEffectLevel = ToolSideEffectLevel.LOCAL_STATE.wireName,
    )

    override suspend fun invoke(request: AutomationToolRequest): AutomationToolResult {
        val resetFaultPolicy = parseOptionalBoolean(request.arguments[AnimatedArtworkToolNames.ARG_RESET_FAULT_POLICY])
            ?: return errorResult(
                requestId = request.requestId,
                errorCode = AutomationErrorCodes.BAD_REQUEST,
                message = "Invalid boolean argument '${AnimatedArtworkToolNames.ARG_RESET_FAULT_POLICY}'; expected true or false",
            )

        val cleared = runSuspendCatching { backend.clearAllLayers() }.getOrElse { err ->
            return errorResult(
                requestId = request.requestId,
                errorCode = AutomationErrorCodes.EXECUTION_FAILED,
                message = err.message ?: err.javaClass.simpleName,
            )
        }
        if (resetFaultPolicy) {
            AnimatedArtworkTestFaultPolicy.clear()
        }
        val freedBytes = (cleared.bytesBefore - cleared.bytesAfter).coerceAtLeast(0L)
        val response = AnimatedArtworkClearCacheResponse(
            ok = true,
            requestId = request.requestId,
            freedBytes = freedBytes,
            bytesBefore = cleared.bytesBefore,
            bytesAfter = cleared.bytesAfter,
            decoderReleased = cleared.decoderReleased,
            liveHandoffCleared = cleared.liveHandoffCleared,
            playerHandoffCleared = cleared.playerHandoffCleared,
            resolverCacheCleared = cleared.resolverCacheCleared,
            warmCacheCleared = cleared.warmCacheCleared,
            diskCacheCleared = cleared.diskCacheCleared,
            faultPolicyReset = resetFaultPolicy,
        )
        return AutomationToolResult(
            ok = true,
            payloadJson = AutomationJson.encodeToString(response),
            mutationCommitted = true,
        )
    }

    private fun errorResult(requestId: String, errorCode: String, message: String): AutomationToolResult {
        val response = AnimatedArtworkClearCacheResponse(
            ok = false,
            requestId = requestId,
            errorCode = errorCode,
            message = message,
        )
        return AutomationToolResult(
            ok = false,
            payloadJson = AutomationJson.encodeToString(response),
            errorCode = errorCode,
            message = message,
            mutationCommitted = false,
        )
    }

    companion object {
        val REQUIRED_SCOPES: List<String> = listOf(
            AdbAutomationScope.UI_ACT.wireName,
            AdbAutomationScope.DIAGNOSTICS.wireName,
        )
    }
}

/**
 * Automation tool (`artwork.animated.fault_inject`) configuring or resetting bounded weak-network
 * delays and initial video-open failures on [AnimatedArtworkTestFaultPolicy]. Automatically clears
 * on TTL expiry (`<= 60_000ms`) and on ADB session revocation/expiry.
 */
@Singleton
class AnimatedArtworkFaultInjectTool @Inject constructor(
    private val sessionManager: AdbAutomationSessionManager,
) : AutomationToolContributor {

    init {
        sessionManager.addRevocationListener {
            AnimatedArtworkTestFaultPolicy.clear()
        }
    }

    override val descriptor: AutomationToolDescriptor = AutomationToolDescriptor(
        id = AnimatedArtworkToolNames.FAULT_INJECT,
        description = "Configure or reset bounded weak-network delay and video load failure injection for animated artwork (auto-clears on TTL or session revocation)",
        parametersSchema = listOf(
            UiTargetParamSpec(
                name = AnimatedArtworkToolNames.ARG_RESET,
                type = "bool",
                required = false,
                description = "When true, immediately clears any active fault injection policy (default false)",
            ),
            UiTargetParamSpec(
                name = AnimatedArtworkToolNames.ARG_METADATA_DELAY_MS,
                type = "int",
                required = false,
                description = "Artificial cold-resolution delay in milliseconds (0..${AnimatedArtworkTestFaultPolicy.MAX_METADATA_DELAY_MS})",
            ),
            UiTargetParamSpec(
                name = AnimatedArtworkToolNames.ARG_VIDEO_OPEN_DELAY_MS,
                type = "int",
                required = false,
                description = "Artificial Media3 video DataSource.open delay in milliseconds (0..${AnimatedArtworkTestFaultPolicy.MAX_VIDEO_OPEN_DELAY_MS})",
            ),
            UiTargetParamSpec(
                name = AnimatedArtworkToolNames.ARG_FAIL_NEXT_VIDEO_LOADS,
                type = "int",
                required = false,
                description = "Force the next N animated artwork video opens to fail with IOException (0..${AnimatedArtworkTestFaultPolicy.MAX_FAIL_NEXT_VIDEO_LOADS})",
            ),
            UiTargetParamSpec(
                name = AnimatedArtworkToolNames.ARG_TTL_MS,
                type = "int",
                required = false,
                description = "Auto-expiry TTL in milliseconds (1..${AnimatedArtworkTestFaultPolicy.MAX_TTL_MS}, default ${AnimatedArtworkTestFaultPolicy.DEFAULT_TTL_MS})",
            ),
        ),
        returnSchema = "AnimatedArtworkFaultInjectResponse",
        requiredScopes = AnimatedArtworkClearCacheTool.REQUIRED_SCOPES,
        sideEffectLevel = ToolSideEffectLevel.LOCAL_STATE.wireName,
    )

    override suspend fun invoke(request: AutomationToolRequest): AutomationToolResult {
        val reset = parseOptionalBoolean(request.arguments[AnimatedArtworkToolNames.ARG_RESET])
            ?: return errorResult(
                requestId = request.requestId,
                errorCode = AutomationErrorCodes.BAD_REQUEST,
                message = "Invalid boolean argument '${AnimatedArtworkToolNames.ARG_RESET}'; expected true or false",
            )
        if (reset) {
            AnimatedArtworkTestFaultPolicy.clear()
            return okResult(request.requestId, config = null, reset = true)
        }

        val hasAnyMutationArg = AnimatedArtworkToolNames.ARG_METADATA_DELAY_MS in request.arguments ||
            AnimatedArtworkToolNames.ARG_VIDEO_OPEN_DELAY_MS in request.arguments ||
            AnimatedArtworkToolNames.ARG_FAIL_NEXT_VIDEO_LOADS in request.arguments ||
            AnimatedArtworkToolNames.ARG_TTL_MS in request.arguments
        if (!hasAnyMutationArg) {
            return okResult(request.requestId, config = AnimatedArtworkTestFaultPolicy.currentConfigOrNull(), reset = false, committed = false)
        }

        val sessionSnapshot = sessionManager.currentSnapshot()
        if (!sessionSnapshot.isActive) {
            AnimatedArtworkTestFaultPolicy.clear()
            return errorResult(
                requestId = request.requestId,
                errorCode = AutomationErrorCodes.SESSION_INACTIVE,
                message = "Active ADB automation session is required to enable animated artwork fault injection",
            )
        }

        val metadataDelayMs = parseOptionalNonNegativeLong(
            request.arguments[AnimatedArtworkToolNames.ARG_METADATA_DELAY_MS],
            defaultValue = 0L,
        ) ?: return errorResult(
            requestId = request.requestId,
            errorCode = AutomationErrorCodes.BAD_REQUEST,
            message = "Invalid non-negative integer '${AnimatedArtworkToolNames.ARG_METADATA_DELAY_MS}'",
        )
        val videoOpenDelayMs = parseOptionalNonNegativeLong(
            request.arguments[AnimatedArtworkToolNames.ARG_VIDEO_OPEN_DELAY_MS],
            defaultValue = 0L,
        ) ?: return errorResult(
            requestId = request.requestId,
            errorCode = AutomationErrorCodes.BAD_REQUEST,
            message = "Invalid non-negative integer '${AnimatedArtworkToolNames.ARG_VIDEO_OPEN_DELAY_MS}'",
        )
        val failNextVideoLoads = parseOptionalNonNegativeInt(
            request.arguments[AnimatedArtworkToolNames.ARG_FAIL_NEXT_VIDEO_LOADS],
            defaultValue = 0,
        ) ?: return errorResult(
            requestId = request.requestId,
            errorCode = AutomationErrorCodes.BAD_REQUEST,
            message = "Invalid non-negative integer '${AnimatedArtworkToolNames.ARG_FAIL_NEXT_VIDEO_LOADS}'",
        )
        val ttlMs = parseOptionalPositiveLong(
            request.arguments[AnimatedArtworkToolNames.ARG_TTL_MS],
            defaultValue = AnimatedArtworkTestFaultPolicy.DEFAULT_TTL_MS,
        ) ?: return errorResult(
            requestId = request.requestId,
            errorCode = AutomationErrorCodes.BAD_REQUEST,
            message = "Invalid positive integer '${AnimatedArtworkToolNames.ARG_TTL_MS}'",
        )

        val configured = AnimatedArtworkTestFaultPolicy.configure(
            metadataDelayMs = metadataDelayMs,
            videoOpenDelayMs = videoOpenDelayMs,
            failNextVideoLoads = failNextVideoLoads,
            ttlMs = ttlMs,
        )
        return okResult(request.requestId, config = configured, reset = false, committed = true)
    }

    private fun okResult(
        requestId: String,
        config: AnimatedArtworkFaultConfig?,
        reset: Boolean,
        committed: Boolean = true,
    ): AutomationToolResult {
        val response = AnimatedArtworkFaultInjectResponse(
            ok = true,
            requestId = requestId,
            active = config != null,
            reset = reset,
            metadataDelayMs = config?.metadataDelayMs ?: 0L,
            videoOpenDelayMs = config?.videoOpenDelayMs ?: 0L,
            failNextVideoLoads = config?.failNextVideoLoads ?: 0,
            remainingVideoLoadFailures = config?.remainingVideoLoadFailures ?: 0,
            ttlMs = config?.ttlMs ?: 0L,
        )
        return AutomationToolResult(
            ok = true,
            payloadJson = AutomationJson.encodeToString(response),
            mutationCommitted = committed,
        )
    }

    private fun errorResult(requestId: String, errorCode: String, message: String): AutomationToolResult {
        val response = AnimatedArtworkFaultInjectResponse(
            ok = false,
            requestId = requestId,
            active = AnimatedArtworkTestFaultPolicy.currentConfigOrNull() != null,
            errorCode = errorCode,
            message = message,
        )
        return AutomationToolResult(
            ok = false,
            payloadJson = AutomationJson.encodeToString(response),
            errorCode = errorCode,
            message = message,
            mutationCommitted = false,
        )
    }
}

private fun parseOptionalBoolean(raw: String?): Boolean? {
    val cleaned = raw?.trim()?.lowercase(Locale.ROOT) ?: return false
    if (cleaned.isEmpty()) return false
    return when (cleaned) {
        "true", "1", "yes" -> true
        "false", "0", "no" -> false
        else -> null
    }
}

private fun parseOptionalNonNegativeLong(raw: String?, defaultValue: Long): Long? {
    val cleaned = raw?.trim() ?: return defaultValue
    if (cleaned.isEmpty()) return defaultValue
    val parsed = cleaned.toLongOrNull() ?: return null
    return parsed.takeIf { it >= 0L }
}

private fun parseOptionalPositiveLong(raw: String?, defaultValue: Long): Long? {
    val cleaned = raw?.trim() ?: return defaultValue
    if (cleaned.isEmpty()) return defaultValue
    val parsed = cleaned.toLongOrNull() ?: return null
    return parsed.takeIf { it > 0L }
}

private fun parseOptionalNonNegativeInt(raw: String?, defaultValue: Int): Int? {
    val cleaned = raw?.trim() ?: return defaultValue
    if (cleaned.isEmpty()) return defaultValue
    val parsed = cleaned.toIntOrNull() ?: return null
    return parsed.takeIf { it >= 0 }
}

/**
 * Self-contained Hilt multibinding module registering `artwork.animated.clear_cache` and
 * `artwork.animated.fault_inject` into [com.amplayer.navidrome.core.automation.registry.ToolRegistry]
 * without modifying shared DI modules or exposing any user-facing Settings controls.
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class AnimatedArtworkAutomationToolsModule {

    @Binds
    @IntoSet
    abstract fun bindAnimatedArtworkClearCacheTool(
        impl: AnimatedArtworkClearCacheTool,
    ): AutomationToolContributor

    @Binds
    @IntoSet
    abstract fun bindAnimatedArtworkFaultInjectTool(
        impl: AnimatedArtworkFaultInjectTool,
    ): AutomationToolContributor
}
