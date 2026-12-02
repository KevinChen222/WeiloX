package com.amplayer.navidrome.benchmark

import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.amplayer.navidrome.benchmark.BenchmarkJourneys.TARGET_PACKAGE
import com.amplayer.navidrome.benchmark.BenchmarkJourneys.exerciseHomeAndLibraryScroll
import com.amplayer.navidrome.benchmark.BenchmarkJourneys.exerciseMiniPlayerExpandAndLyricsToggle
import com.amplayer.navidrome.benchmark.BenchmarkJourneys.waitForInitialContent
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * M7.1 Baseline Profile & Startup Profile generator (stabilized `BaselineProfileRule` API in
 * AndroidX Benchmark 1.5.0).
 *
 * Covers the four critical hot paths for ART AOT compilation:
 * 1. Cold startup (`MainActivity` + Hilt DI + `AppleMusicAppShell` initial composition)
 * 2. Listen Now (`主页`) and Library (`资料库`) high-velocity scrolling + floating glass dock
 * 3. MiniPlayer -> Full-screen Now Playing shared-artwork sheet expansion & fluid shader
 * 4. Live lyrics (`实时歌词`) toggle, smooth lyrics scroll, queue subview toggle, and sheet collapse
 *
 * Generate on a rooted emulator / userdebug device or Gradle Managed Device:
 * ```bash
 * ./gradlew :app:generateBaselineProfile
 * ```
 */
@RunWith(AndroidJUnit4::class)
class BaselineProfileGenerator {

    @get:Rule
    val baselineProfileRule = BaselineProfileRule()

    @Test
    fun generateBaselineProfile() {
        baselineProfileRule.collect(
            packageName = TARGET_PACKAGE,
            includeInStartupProfile = true,
        ) {
            // 1. Cold startup hot path
            pressHome()
            startActivityAndWait()
            waitForInitialContent()

            // 2. Listen Now & Library scrolling + tab switching + Liquid Glass / Haze chrome
            exerciseHomeAndLibraryScroll()

            // 3 & 4. MiniPlayer expansion, live lyrics toggle/scroll, queue toggle, and collapse
            exerciseMiniPlayerExpandAndLyricsToggle(strict = false)
        }
    }
}
