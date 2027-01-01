package com.amplayer.navidrome.automation

import com.amplayer.navidrome.automation.diagnostics.AnimatedArtworkDiagnosticsSource
import com.amplayer.navidrome.automation.diagnostics.ArtworkCoverDiagnosticSource
import com.amplayer.navidrome.automation.diagnostics.ArtworkFluidDiagnosticSource
import com.amplayer.navidrome.automation.diagnostics.DrmCacheDiagnosticsSource
import com.amplayer.navidrome.automation.diagnostics.GestureNavDiagnosticSource
import com.amplayer.navidrome.automation.diagnostics.LiquidGlassDiagnosticSource
import com.amplayer.navidrome.automation.diagnostics.PlaybackCoreDiagnosticSource
import com.amplayer.navidrome.automation.diagnostics.PluginHttpCacheDiagnosticsSource
import com.amplayer.navidrome.automation.diagnostics.PluginRuntimeDiagnosticSource
import com.amplayer.navidrome.automation.diagnostics.RuntimePerfDiagnosticSource
import com.amplayer.navidrome.automation.diagnostics.ScrobbleDiagnosticsSource
import com.amplayer.navidrome.automation.diagnostics.UsbAudioDiagnosticsSource
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsFrameSourceSampler
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsSource
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet

@Module
@InstallIn(SingletonComponent::class)
abstract class AppDiagnosticsSourcesModule {

    @Binds
    @IntoSet
    abstract fun bindArtworkCoverDiagnosticSource(impl: ArtworkCoverDiagnosticSource): DiagnosticsSource

    @Binds
    @IntoSet
    abstract fun bindArtworkCoverFrameSampler(impl: ArtworkCoverDiagnosticSource): DiagnosticsFrameSourceSampler

    @Binds
    @IntoSet
    abstract fun bindArtworkFluidDiagnosticSource(impl: ArtworkFluidDiagnosticSource): DiagnosticsSource

    @Binds
    @IntoSet
    abstract fun bindArtworkFluidFrameSampler(impl: ArtworkFluidDiagnosticSource): DiagnosticsFrameSourceSampler

    @Binds
    @IntoSet
    abstract fun bindLiquidGlassDiagnosticSource(impl: LiquidGlassDiagnosticSource): DiagnosticsSource

    @Binds
    @IntoSet
    abstract fun bindLiquidGlassFrameSampler(impl: LiquidGlassDiagnosticSource): DiagnosticsFrameSourceSampler

    @Binds
    @IntoSet
    abstract fun bindGestureNavDiagnosticSource(impl: GestureNavDiagnosticSource): DiagnosticsSource

    @Binds
    @IntoSet
    abstract fun bindGestureNavFrameSampler(impl: GestureNavDiagnosticSource): DiagnosticsFrameSourceSampler

    @Binds
    @IntoSet
    abstract fun bindPlaybackCoreDiagnosticSource(impl: PlaybackCoreDiagnosticSource): DiagnosticsSource

    @Binds
    @IntoSet
    abstract fun bindPlaybackCoreFrameSampler(impl: PlaybackCoreDiagnosticSource): DiagnosticsFrameSourceSampler

    @Binds
    @IntoSet
    abstract fun bindPluginRuntimeDiagnosticSource(impl: PluginRuntimeDiagnosticSource): DiagnosticsSource

    @Binds
    @IntoSet
    abstract fun bindPluginRuntimeFrameSampler(impl: PluginRuntimeDiagnosticSource): DiagnosticsFrameSourceSampler

    @Binds
    @IntoSet
    abstract fun bindRuntimePerfDiagnosticSource(impl: RuntimePerfDiagnosticSource): DiagnosticsSource

    @Binds
    @IntoSet
    abstract fun bindRuntimePerfFrameSampler(impl: RuntimePerfDiagnosticSource): DiagnosticsFrameSourceSampler

    @Binds
    @IntoSet
    abstract fun bindUsbAudioDiagnosticsSource(impl: UsbAudioDiagnosticsSource): DiagnosticsSource

    @Binds
    @IntoSet
    abstract fun bindAnimatedArtworkDiagnosticsSource(impl: AnimatedArtworkDiagnosticsSource): DiagnosticsSource

    @Binds
    @IntoSet
    abstract fun bindScrobbleDiagnosticsSource(impl: ScrobbleDiagnosticsSource): DiagnosticsSource

    @Binds
    @IntoSet
    abstract fun bindDrmCacheDiagnosticsSource(impl: DrmCacheDiagnosticsSource): DiagnosticsSource

    @Binds
    @IntoSet
    abstract fun bindPluginHttpCacheDiagnosticsSource(impl: PluginHttpCacheDiagnosticsSource): DiagnosticsSource

    @Binds
    @javax.inject.Singleton
    abstract fun bindSyncMarkerAlignmentVerifier(
        impl: com.amplayer.navidrome.automation.diagnostics.AndroidSyncMarkerAlignmentVerifier,
    ): com.amplayer.navidrome.core.automation.capture.SyncMarkerAlignmentVerifier
}
