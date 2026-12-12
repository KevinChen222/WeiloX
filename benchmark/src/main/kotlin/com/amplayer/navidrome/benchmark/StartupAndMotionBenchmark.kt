package com.amplayer.navidrome.benchmark

import androidx.benchmark.macro.BaselineProfileMode
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import com.amplayer.navidrome.benchmark.BenchmarkJourneys.TARGET_PACKAGE
import com.amplayer.navidrome.benchmark.BenchmarkJourneys.clearTargetAppData
import com.amplayer.navidrome.benchmark.BenchmarkJourneys.exerciseHomeAndLibraryScroll
import com.amplayer.navidrome.benchmark.BenchmarkJourneys.exerciseNowPlayingMotionStrict
import com.amplayer.navidrome.benchmark.BenchmarkJourneys.preparePlayableNowPlayingFixture
import com.amplayer.navidrome.benchmark.BenchmarkJourneys.waitForInitialContent
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * M7.1 Macrobenchmark suite validating:
 * 1. Cold & Warm startup latency (`timeToInitialDisplayMs`) with and without the Baseline Profile.
 * 2. 120Hz frame timing (`frameDurationCpuMs` / `frameOverrunMs`) across Listen Now & Library
 *    scrolling, floating Liquid Glass / Haze chrome, MiniPlayer shared-artwork expansion, live
 *    lyrics scrolling, queue subview switching, and sheet collapse.
 *
 * Run on a physical Android 14+ (API 34+) device or headless emulator (`emulator-5554`):
 * ```bash
 * ./gradlew :benchmark:connectedBenchmarkReleaseAndroidTest \
 *   -Pandroid.testInstrumentationRunnerArguments.class=com.amplayer.navidrome.benchmark.StartupAndMotionBenchmark,com.amplayer.navidrome.benchmark.BenchmarkJourneyContractTest
 * ```
 */
@RunWith(AndroidJUnit4::class)
class StartupAndMotionBenchmark {

    @get:Rule
    val benchmarkRule = MacrobenchmarkRule()

    @Test
    fun startupColdNoCompilation() = measureColdStartup(CompilationMode.None())

    @Test
    fun startupColdBaselineProfile() = measureColdStartup(
        CompilationMode.Partial(baselineProfileMode = BaselineProfileMode.Require),
    )

    @Test
    fun startupWarmBaselineProfile() {
        benchmarkRule.measureRepeated(
            packageName = TARGET_PACKAGE,
            metrics = listOf(StartupTimingMetric()),
            compilationMode = CompilationMode.Partial(),
            iterations = 5,
            startupMode = StartupMode.WARM,
            setupBlock = {
                pressHome()
            },
        ) {
            startActivityAndWait()
            waitForInitialContent()
        }
    }

    @Test
    fun homeAndLibraryScroll120Hz() {
        benchmarkRule.measureRepeated(
            packageName = TARGET_PACKAGE,
            metrics = listOf(FrameTimingMetric()),
            compilationMode = CompilationMode.Partial(),
            iterations = 5,
            startupMode = StartupMode.WARM,
            setupBlock = {
                pressHome()
                startActivityAndWait()
                waitForInitialContent()
            },
        ) {
            exerciseHomeAndLibraryScroll()
        }
    }

    @Test
    fun playerSheetExpandAndLyrics120Hz() {
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        clearTargetAppData(device, TARGET_PACKAGE)

        BenchmarkMockSubsonicServer().start().use { server ->
            benchmarkRule.measureRepeated(
                packageName = TARGET_PACKAGE,
                metrics = listOf(FrameTimingMetric()),
                compilationMode = CompilationMode.Partial(),
                iterations = 5,
                startupMode = StartupMode.WARM,
                setupBlock = {
                    pressHome()
                    startActivityAndWait()
                    preparePlayableNowPlayingFixture(server.baseUrl)
                },
            ) {
                exerciseNowPlayingMotionStrict()
            }
        }
    }

    private fun measureColdStartup(compilationMode: CompilationMode) {
        benchmarkRule.measureRepeated(
            packageName = TARGET_PACKAGE,
            metrics = listOf(StartupTimingMetric()),
            compilationMode = compilationMode,
            iterations = 5,
            startupMode = StartupMode.COLD,
            setupBlock = {
                pressHome()
            },
        ) {
            startActivityAndWait()
            waitForInitialContent()
        }
    }
}
