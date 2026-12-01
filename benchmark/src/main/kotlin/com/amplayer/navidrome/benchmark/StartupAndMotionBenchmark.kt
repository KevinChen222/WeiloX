package com.amplayer.navidrome.benchmark

import androidx.benchmark.macro.BaselineProfileMode
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.amplayer.navidrome.benchmark.BenchmarkJourneys.TARGET_PACKAGE
import com.amplayer.navidrome.benchmark.BenchmarkJourneys.exerciseHomeAndLibraryScroll
import com.amplayer.navidrome.benchmark.BenchmarkJourneys.exerciseMiniPlayerExpandAndLyricsToggle
import com.amplayer.navidrome.benchmark.BenchmarkJourneys.waitForInitialContent
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * M7.1 Macrobenchmark suite validating:
 * 1. Cold & Warm startup latency (`timeToInitialDisplayMs`) with and without the Baseline Profile.
 * 2. 120Hz frame timing (`frameDurationCpuMs` / `frameOverrunMs`) across Listen Now & Library
 *    scrolling, floating Liquid Glass / Haze chrome, MiniPlayer shared-artwork expansion, and
 *    live lyrics switching.
 *
 * Run on a physical Android 10+ (API 29+) device or release-like emulator:
 * ```bash
 * ./gradlew :benchmark:connectedNonMinifiedReleaseAndroidTest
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
            exerciseMiniPlayerExpandAndLyricsToggle()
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
