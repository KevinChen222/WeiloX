package com.amplayer.navidrome.benchmark

import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until

/**
 * Shared target package and resilient UIAutomator critical user journeys for both
 * [BaselineProfileGenerator] and [StartupAndMotionBenchmark].
 *
 * Selectors intentionally check Compose `testTag` resource IDs first and gracefully fall back to
 * accessibility `contentDescription` / visible text labels and safe display-ratio gestures so
 * benchmarks remain stable across seeded libraries and fresh onboarding installs.
 */
internal object BenchmarkJourneys {
    const val TARGET_PACKAGE = "com.amplayer.navidrome"

    private const val UI_TIMEOUT_MS = 5_000L
    private const val IDLE_TIMEOUT_MS = 1_500L
    private const val GESTURE_STEPS_SMOOTH = 24
    private const val GESTURE_STEPS_FLING = 10

    /**
     * Waits until the app window and initial interactive content (either the Apple Music tab bar
     * or the onboarding server setup screen) are rendered.
     */
    fun MacrobenchmarkScope.waitForInitialContent() {
        device.wait(Until.hasObject(By.pkg(packageName).depth(0)), UI_TIMEOUT_MS)
        device.wait(
            Until.hasObject(
                By.text("主页"),
            ),
            2_500L,
        )
        device.waitForIdle(IDLE_TIMEOUT_MS)
    }

    /**
     * Hot path 2: Scrolls the Listen Now (`主页`) feed and switches to Library (`资料库`) to
     * exercise LazyColumn/LazyVerticalGrid, Coil 3 cover decoding, Paging 3, and the floating
     * Liquid Glass / Haze bottom chrome.
     */
    fun MacrobenchmarkScope.exerciseHomeAndLibraryScroll() {
        selectTab(testTag = "tab_listen_now", label = "主页")
        scrollPrimaryFeed(cycles = 2)

        selectTab(testTag = "tab_library", label = "资料库")
        scrollPrimaryFeed(cycles = 2)

        selectTab(testTag = "tab_search", label = "搜索")
        device.waitForIdle(IDLE_TIMEOUT_MS)

        selectTab(testTag = "tab_listen_now", label = "主页")
    }

    /**
     * Hot paths 3 & 4: Expands the floating MiniPlayer into the full-screen Now Playing sheet
     * (shared-artwork morphing + fluid shader background), toggles Live Lyrics (`实时歌词` / `歌词`),
     * scrolls lyrics, inspects the Queue (`待播清单`), and collapses the sheet back to MiniPlayer.
     */
    fun MacrobenchmarkScope.exerciseMiniPlayerExpandAndLyricsToggle() {
        val opened = openNowPlayingSheet()
        if (!opened) {
            return
        }

        // Toggle into live lyrics view and exercise smooth scrolling / shader frames.
        val lyricsToggle = findByTagOrLabel(
            testTag = "now_playing_lyrics_btn",
            desc = "歌词",
            text = "实时歌词",
        )
        if (lyricsToggle != null) {
            lyricsToggle.click()
            device.waitForIdle(IDLE_TIMEOUT_MS)
            swipeVertical(startRatioY = 0.68f, endRatioY = 0.34f, steps = GESTURE_STEPS_SMOOTH)
            device.waitForIdle(IDLE_TIMEOUT_MS)
            swipeVertical(startRatioY = 0.36f, endRatioY = 0.66f, steps = GESTURE_STEPS_SMOOTH)
            device.waitForIdle(IDLE_TIMEOUT_MS)
        }

        // Switch to Up Next Queue to cover queue list & spring subview crossfade.
        val queueToggle = findByTagOrLabel(
            testTag = "now_playing_queue_btn",
            desc = "待播清单",
            text = "待播清单",
        )
        if (queueToggle != null) {
            queueToggle.click()
            device.waitForIdle(IDLE_TIMEOUT_MS)
            swipeVertical(startRatioY = 0.72f, endRatioY = 0.36f, steps = GESTURE_STEPS_FLING)
            device.waitForIdle(IDLE_TIMEOUT_MS)
        }

        // Toggle back to controls view before collapsing.
        findByTagOrLabel(
            testTag = "now_playing_lyrics_btn",
            desc = "歌词",
            text = "实时歌词",
        )?.let {
            it.click()
            device.waitForIdle(IDLE_TIMEOUT_MS)
            it.click()
            device.waitForIdle(IDLE_TIMEOUT_MS)
        }

        collapseNowPlayingSheet()
    }

    private fun MacrobenchmarkScope.selectTab(testTag: String, label: String) {
        val tab = findByTagOrLabel(testTag = testTag, desc = label, text = label)
        if (tab != null) {
            tab.click()
            device.waitForIdle(IDLE_TIMEOUT_MS)
        }
    }

    private fun MacrobenchmarkScope.scrollPrimaryFeed(cycles: Int) {
        val scrollable = device.findObject(By.scrollable(true))
        if (scrollable != null) {
            val margin = (device.displayHeight * 0.14f).toInt().coerceAtLeast(64)
            scrollable.setGestureMargin(margin)
            repeat(cycles) {
                scrollable.fling(Direction.DOWN)
                device.waitForIdle(IDLE_TIMEOUT_MS)
            }
            repeat(cycles) {
                scrollable.fling(Direction.UP)
                device.waitForIdle(IDLE_TIMEOUT_MS)
            }
        } else {
            repeat(cycles) {
                swipeVertical(startRatioY = 0.74f, endRatioY = 0.24f, steps = GESTURE_STEPS_FLING)
                device.waitForIdle(IDLE_TIMEOUT_MS)
            }
            repeat(cycles) {
                swipeVertical(startRatioY = 0.26f, endRatioY = 0.74f, steps = GESTURE_STEPS_FLING)
                device.waitForIdle(IDLE_TIMEOUT_MS)
            }
        }
    }

    private fun MacrobenchmarkScope.openNowPlayingSheet(): Boolean {
        val miniPlayer = findByTagOrLabel(
            testTag = "mini_player_bar",
            desc = null,
            text = null,
        )
        if (miniPlayer != null) {
            miniPlayer.click()
            device.waitForIdle(IDLE_TIMEOUT_MS)
        } else {
            // Attempt an upward pull gesture from the floating MiniPlayer dock zone above the tab bar.
            swipeVertical(startRatioY = 0.84f, endRatioY = 0.22f, steps = GESTURE_STEPS_SMOOTH)
            device.waitForIdle(IDLE_TIMEOUT_MS)
        }

        return device.wait(
            Until.hasObject(By.desc("歌词")),
            2_000L,
        ) || device.hasObject(By.res(packageName, "now_playing_console")) ||
            device.hasObject(By.res("now_playing_console")) ||
            device.hasObject(By.desc("待播清单"))
    }

    private fun MacrobenchmarkScope.collapseNowPlayingSheet() {
        // Pull down smoothly from the upper-center drag region (avoiding the top system status bar).
        swipeVertical(startRatioY = 0.22f, endRatioY = 0.84f, steps = GESTURE_STEPS_SMOOTH)
        device.waitForIdle(IDLE_TIMEOUT_MS)

        if (device.hasObject(By.desc("歌词")) && !device.hasObject(By.text("主页"))) {
            device.pressBack()
            device.waitForIdle(IDLE_TIMEOUT_MS)
        }
    }

    private fun MacrobenchmarkScope.findByTagOrLabel(
        testTag: String,
        desc: String?,
        text: String?,
    ): UiObject2? {
        return device.findObject(By.res(packageName, testTag))
            ?: device.findObject(By.res(testTag))
            ?: desc?.let { device.findObject(By.desc(it)) }
            ?: text?.let { device.findObject(By.text(it)) }
    }

    private fun MacrobenchmarkScope.swipeVertical(
        startRatioY: Float,
        endRatioY: Float,
        steps: Int,
    ) {
        val x = device.displayWidth / 2
        val startY = (device.displayHeight * startRatioY).toInt()
        val endY = (device.displayHeight * endRatioY).toInt()
        device.swipe(x, startY, x, endY, steps)
    }

    private fun UiDevice.hasObject(selector: androidx.test.uiautomator.BySelector): Boolean =
        findObject(selector) != null
}
