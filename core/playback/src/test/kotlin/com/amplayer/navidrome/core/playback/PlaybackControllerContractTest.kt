package com.amplayer.navidrome.core.playback

import androidx.media3.common.util.UnstableApi
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Method
import java.lang.reflect.Modifier

@UnstableApi
class PlaybackControllerContractTest {

    @Test
    fun `PlaybackController composes all five narrow domain interfaces`() {
        val superInterfaces = PlaybackController::class.java.interfaces.toSet()
        assertTrue(PlaybackTransportController::class.java in superInterfaces)
        assertTrue(PlaybackDownloadController::class.java in superInterfaces)
        assertTrue(PlaybackCacheController::class.java in superInterfaces)
        assertTrue(PlaybackAudioOutputController::class.java in superInterfaces)
        assertTrue(PlaybackLyricsBridgeController::class.java in superInterfaces)
    }

    @Test
    fun `DefaultPlaybackController explicitly implements every PlaybackController method without relying on default no-ops`() {
        val declaredSignatures = DefaultPlaybackController::class.java.declaredMethods
            .filterNot { it.isSynthetic || it.isBridge || Modifier.isStatic(it.modifiers) }
            .map { it.signatureKey() }
            .toSet()

        val interfaceMethods = PlaybackController::class.java.methods
            .filterNot {
                it.isSynthetic || it.isBridge || Modifier.isStatic(it.modifiers) || it.declaringClass == Any::class.java
            }

        val missing = interfaceMethods
            .map { it.signatureKey() }
            .distinct()
            .filterNot { it in declaredSignatures }

        assertTrue(
            "DefaultPlaybackController must explicitly override all controller methods, missing: $missing",
            missing.isEmpty(),
        )
    }

    private fun Method.signatureKey(): String =
        "$name(${parameterTypes.joinToString(",") { it.name }})"
}
