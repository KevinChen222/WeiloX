package com.amplayer.navidrome.benchmark

import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until

/**
 * Shared target package, reproducible fixture seeding, and UIAutomator critical user journeys
 * for both [BaselineProfileGenerator] and [StartupAndMotionBenchmark].
 *
 * Compose `Modifier.testTag(...)` values are exposed as UiAutomator resource IDs via
 * `testTagsAsResourceId = true` at the app root in `MainActivity`.
 */
internal object BenchmarkJourneys {
    const val TARGET_PACKAGE = "com.amplayer.navidrome"

    const val STEP_EXPAND_PLAYER = "EXPAND_PLAYER"
    const val STEP_OPEN_LYRICS = "OPEN_LYRICS"
    const val STEP_OPEN_QUEUE = "OPEN_QUEUE"
    const val STEP_COLLAPSE_PLAYER = "COLLAPSE_PLAYER"

    private const val UI_TIMEOUT_MS = 5_000L
    private const val FIXTURE_TIMEOUT_MS = 15_000L
    private const val IDLE_TIMEOUT_MS = 1_500L
    private const val GESTURE_STEPS_SMOOTH = 24
    private const val GESTURE_STEPS_FLING = 10

    /**
     * Clears persisted app data so a benchmark or negative contract test starts from a clean state.
     */
    fun clearTargetAppData(device: UiDevice, packageName: String = TARGET_PACKAGE) {
        device.executeShellCommand("pm clear $packageName")
    }

    /**
     * Waits until the app window and initial interactive content (either the Apple Music tab bar
     * or the onboarding server setup screen) are rendered.
     */
    fun MacrobenchmarkScope.waitForInitialContent() {
        waitForInitialContent(device, packageName)
    }

    fun waitForInitialContent(device: UiDevice, packageName: String = TARGET_PACKAGE) {
        device.wait(Until.hasObject(By.pkg(packageName).depth(0)), UI_TIMEOUT_MS)
        waitUntil(timeoutMs = UI_TIMEOUT_MS) {
            device.hasTag(packageName, "mini_player_bar") ||
                device.hasTag(packageName, "now_playing_console") ||
                device.hasTag(packageName, "onboarding_server_screen") ||
                device.hasTag(packageName, "tab_listen_now") ||
                device.hasObject(By.text("主页"))
        }
        device.waitForIdle(IDLE_TIMEOUT_MS)
    }

    /**
     * Seeds a reproducible playable track, synced lyrics, and 3-track Up Next queue from a local
     * [BenchmarkMockSubsonicServer] so `mini_player_bar` is actively visible before measurement.
     *
     * Must ONLY be called inside `setupBlock` (outside `measureBlock`).
     */
    fun MacrobenchmarkScope.preparePlayableNowPlayingFixture(serverUrl: String) {
        preparePlayableNowPlayingFixture(device, packageName, serverUrl)
    }

    fun preparePlayableNowPlayingFixture(
        device: UiDevice,
        packageName: String,
        serverUrl: String,
    ) {
        waitForInitialContent(device, packageName)

        // Defensive recovery if a prior iteration somehow left the full-screen player open.
        if (device.hasTag(packageName, "now_playing_console")) {
            device.findByTag(packageName, "now_playing_back")?.click()
                ?: device.swipeVertical(startRatioY = 0.22f, endRatioY = 0.84f, steps = GESTURE_STEPS_SMOOTH)
            waitUntil(timeoutMs = UI_TIMEOUT_MS) {
                !device.hasTag(packageName, "now_playing_console")
            }
            device.waitForIdle(IDLE_TIMEOUT_MS)
        }

        // Fast path on warm iterations: playback is already active and MiniPlayer is visible.
        if (waitUntil(timeoutMs = 2_500L) { device.hasTag(packageName, "mini_player_bar") }) {
            return
        }

        // 1. Connect to the local mock Subsonic backend if on first-launch onboarding.
        if (device.hasTag(packageName, "onboarding_server_screen")) {
            completeOnboardingLogin(device, packageName, serverUrl)
        }

        // 2. If already on AlbumDetail, start playback directly; otherwise open fixture album from Listen Now.
        if (!device.hasTag(packageName, "album_play_button")) {
            device.findByTagOrLabel(packageName, testTag = "tab_listen_now", desc = "主页", text = "主页")
                ?.let { tab ->
                    if (!device.hasTag(packageName, "m0_home_list")) {
                        tab.click()
                        device.waitForIdle(IDLE_TIMEOUT_MS)
                    }
                }

            val albumLoaded = waitUntil(timeoutMs = FIXTURE_TIMEOUT_MS) {
                device.hasTag(packageName, "album_card_${BenchmarkMockSubsonicServer.ALBUM_ID}") ||
                    device.hasObject(By.text(BenchmarkMockSubsonicServer.ALBUM_NAME))
            }
            if (!albumLoaded) {
                throw AssertionError(
                    "Fixture setup failed: album '${BenchmarkMockSubsonicServer.ALBUM_NAME}' did not load. " +
                        "Visible UI: ${device.describeVisibleUiState(packageName)}",
                )
            }

            val albumTarget = findOrScrollDown(
                device = device,
                packageName = packageName,
                testTag = "album_card_${BenchmarkMockSubsonicServer.ALBUM_ID}",
                containerTag = "m0_home_list",
                maxSwipes = 4,
            ) ?: device.findObject(By.text(BenchmarkMockSubsonicServer.ALBUM_NAME))
                ?: throw AssertionError(
                    "Fixture setup failed: unable to locate album card 'album_card_${BenchmarkMockSubsonicServer.ALBUM_ID}'. " +
                        "Visible UI: ${device.describeVisibleUiState(packageName)}",
                )

            albumTarget.click()
            device.waitForIdle(IDLE_TIMEOUT_MS)
        }

        // 3. Wait for the album tracks to populate (`playEnabled == true`) and start playback.
        val albumTracksLoaded = waitUntil(timeoutMs = FIXTURE_TIMEOUT_MS) {
            device.hasObject(By.text(BenchmarkMockSubsonicServer.FIRST_TRACK_TITLE)) &&
                device.hasTag(packageName, "album_play_button")
        }
        if (!albumTracksLoaded) {
            throw AssertionError(
                "Fixture setup failed: album detail tracks ('${BenchmarkMockSubsonicServer.FIRST_TRACK_TITLE}') " +
                    "or 'album_play_button' did not appear. Visible UI: ${device.describeVisibleUiState(packageName)}",
            )
        }

        val playButton = device.findByTag(packageName, "album_play_button")
            ?: throw AssertionError(
                "Fixture setup failed: 'album_play_button' disappeared before click. " +
                    "Visible UI: ${device.describeVisibleUiState(packageName)}",
            )
        playButton.click()

        val miniPlayerVisible = waitUntil(timeoutMs = FIXTURE_TIMEOUT_MS) {
            device.hasTag(packageName, "mini_player_bar")
        }
        device.waitForIdle(IDLE_TIMEOUT_MS)
        if (!miniPlayerVisible) {
            throw AssertionError(
                "Fixture setup failed: 'mini_player_bar' did not appear after starting playback. " +
                    "Visible UI: ${device.describeVisibleUiState(packageName)}",
            )
        }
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
     * Strict 4-step Now Playing motion journey for [StartupAndMotionBenchmark]:
     * 1. `EXPAND_PLAYER`: tap `mini_player_bar` -> assert full-screen player controls are visible.
     * 2. `OPEN_LYRICS`: tap `now_playing_lyrics_btn` -> assert `apple_music_lyrics_view` is visible & scroll.
     * 3. `OPEN_QUEUE`: tap `now_playing_queue_btn` -> assert `now_playing_queue_mode_bar` is visible & scroll.
     * 4. `COLLAPSE_PLAYER`: tap `now_playing_back` -> assert `mini_player_bar` is visible and player controls are gone.
     *
     * Throws a diagnostic [AssertionError] naming the failed step if any step does not reach its terminal state.
     */
    fun MacrobenchmarkScope.exerciseNowPlayingMotionStrict() {
        exerciseNowPlayingMotionStrict(device, packageName)
    }

    fun exerciseNowPlayingMotionStrict(device: UiDevice, packageName: String = TARGET_PACKAGE) {
        exerciseNowPlayingMotion(device = device, packageName = packageName, strict = true)
    }

    /**
     * Hot paths 3 & 4: Expands the floating MiniPlayer into the full-screen Now Playing sheet
     * (shared-artwork morphing + fluid shader background), toggles Live Lyrics (`实时歌词` / `歌词`),
     * scrolls lyrics, inspects the Queue (`待播清单`), and collapses the sheet back to MiniPlayer.
     *
     * Pass `strict = false` only for best-effort Baseline Profile collection without a fixture server.
     */
    fun MacrobenchmarkScope.exerciseMiniPlayerExpandAndLyricsToggle(strict: Boolean = true) {
        exerciseNowPlayingMotion(device = device, packageName = packageName, strict = strict)
    }

    private fun exerciseNowPlayingMotion(
        device: UiDevice,
        packageName: String,
        strict: Boolean,
    ) {
        // Step 1: EXPAND_PLAYER
        val miniPlayer = device.findByTag(packageName, "mini_player_bar")
        if (miniPlayer != null) {
            miniPlayer.click()
            device.waitForIdle(IDLE_TIMEOUT_MS)
        } else if (strict) {
            failStep(
                device = device,
                packageName = packageName,
                step = STEP_EXPAND_PLAYER,
                expected = "mini_player_bar",
                detail = "expected mini player bar to be visible before expanding full-screen Now Playing",
            )
        } else {
            // Best-effort profile collection fallback when no fixture playback is active.
            device.swipeVertical(startRatioY = 0.84f, endRatioY = 0.22f, steps = GESTURE_STEPS_SMOOTH)
            device.waitForIdle(IDLE_TIMEOUT_MS)
        }

        val playerExpanded = waitUntil(timeoutMs = UI_TIMEOUT_MS) {
            device.hasAllFullScreenPlayerControls(packageName)
        }
        if (!playerExpanded) {
            if (strict) {
                failStep(
                    device = device,
                    packageName = packageName,
                    step = STEP_EXPAND_PLAYER,
                    expected = "now_playing_lyrics_btn / now_playing_queue_btn / now_playing_back",
                    detail = "full-screen Now Playing controls did not become visible after tapping mini_player_bar",
                )
            }
            return
        }

        // Step 2: OPEN_LYRICS
        val lyricsToggle = waitForTagOrLabel(
            device = device,
            packageName = packageName,
            testTag = "now_playing_lyrics_btn",
            desc = "歌词",
            text = "实时歌词",
            timeoutMs = UI_TIMEOUT_MS,
        )
        if (lyricsToggle == null) {
            if (strict) {
                failStep(
                    device = device,
                    packageName = packageName,
                    step = STEP_OPEN_LYRICS,
                    expected = "now_playing_lyrics_btn",
                    detail = "lyrics toggle button not found in full-screen Now Playing",
                )
            }
        } else {
            lyricsToggle.click()
            device.waitForIdle(IDLE_TIMEOUT_MS)

            val lyricsVisible = waitUntil(timeoutMs = UI_TIMEOUT_MS) {
                device.hasTag(packageName, "apple_music_lyrics_view")
            }
            if (!lyricsVisible && strict) {
                failStep(
                    device = device,
                    packageName = packageName,
                    step = STEP_OPEN_LYRICS,
                    expected = "apple_music_lyrics_view",
                    detail = "live lyrics view did not appear after tapping now_playing_lyrics_btn",
                )
            }

            if (lyricsVisible) {
                device.swipeVertical(startRatioY = 0.68f, endRatioY = 0.34f, steps = GESTURE_STEPS_SMOOTH)
                device.waitForIdle(IDLE_TIMEOUT_MS)
                device.swipeVertical(startRatioY = 0.36f, endRatioY = 0.66f, steps = GESTURE_STEPS_SMOOTH)
                device.waitForIdle(IDLE_TIMEOUT_MS)
            }
        }

        // Step 3: OPEN_QUEUE
        // Wake the lyrics bottom dock if auto-hide collapsed it while scrolling lyrics.
        var queueToggle = waitForTagOrLabel(
            device = device,
            packageName = packageName,
            testTag = "now_playing_queue_btn",
            desc = "待播清单",
            text = "待播清单",
            timeoutMs = 1_500L,
        )
        if (queueToggle == null && device.hasTag(packageName, "apple_music_lyrics_view")) {
            device.click(device.displayWidth / 2, (device.displayHeight * 0.45f).toInt())
            device.waitForIdle(IDLE_TIMEOUT_MS)
            queueToggle = waitForTagOrLabel(
                device = device,
                packageName = packageName,
                testTag = "now_playing_queue_btn",
                desc = "待播清单",
                text = "待播清单",
                timeoutMs = UI_TIMEOUT_MS,
            )
        }

        if (queueToggle == null) {
            if (strict) {
                failStep(
                    device = device,
                    packageName = packageName,
                    step = STEP_OPEN_QUEUE,
                    expected = "now_playing_queue_btn",
                    detail = "queue toggle button not found in full-screen Now Playing",
                )
            }
        } else {
            queueToggle.click()
            device.waitForIdle(IDLE_TIMEOUT_MS)

            val queueVisible = waitUntil(timeoutMs = UI_TIMEOUT_MS) {
                device.hasTag(packageName, "now_playing_queue_mode_bar")
            }
            if (!queueVisible && strict) {
                failStep(
                    device = device,
                    packageName = packageName,
                    step = STEP_OPEN_QUEUE,
                    expected = "now_playing_queue_mode_bar",
                    detail = "queue mode bar did not appear after tapping now_playing_queue_btn",
                )
            }

            if (queueVisible) {
                device.swipeVertical(startRatioY = 0.72f, endRatioY = 0.36f, steps = GESTURE_STEPS_FLING)
                device.waitForIdle(IDLE_TIMEOUT_MS)
            }
        }

        // Step 4: COLLAPSE_PLAYER
        val collapseTarget = device.findByTag(packageName, "now_playing_back")
        if (collapseTarget != null) {
            collapseTarget.click()
        } else {
            device.swipeVertical(startRatioY = 0.22f, endRatioY = 0.84f, steps = GESTURE_STEPS_SMOOTH)
        }
        device.waitForIdle(IDLE_TIMEOUT_MS)

        val collapsed = waitUntil(timeoutMs = UI_TIMEOUT_MS) {
            device.hasTag(packageName, "mini_player_bar") &&
                !device.hasAnyFullScreenPlayerControls(packageName) &&
                !device.hasTag(packageName, "now_playing_console")
        }
        if (!collapsed) {
            if (strict) {
                failStep(
                    device = device,
                    packageName = packageName,
                    step = STEP_COLLAPSE_PLAYER,
                    expected = "mini_player_bar visible & full-screen player controls gone",
                    detail = "Now Playing sheet did not collapse cleanly back to mini_player_bar",
                )
            } else if (device.hasAnyFullScreenPlayerControls(packageName)) {
                device.pressBack()
                device.waitForIdle(IDLE_TIMEOUT_MS)
            }
        }
    }

    private fun completeOnboardingLogin(
        device: UiDevice,
        packageName: String,
        serverUrl: String,
    ) {
        val urlInput = findOrScrollDown(
            device = device,
            packageName = packageName,
            testTag = "server_url_input",
            containerTag = "onboarding_server_screen",
        ) ?: throw AssertionError(
            "Fixture setup failed: 'server_url_input' not found on onboarding screen. " +
                "Visible UI: ${device.describeVisibleUiState(packageName)}",
        )
        urlInput.text = serverUrl

        val usernameInput = findOrScrollDown(
            device = device,
            packageName = packageName,
            testTag = "server_username_input",
            containerTag = "onboarding_server_screen",
        ) ?: throw AssertionError(
            "Fixture setup failed: 'server_username_input' not found on onboarding screen. " +
                "Visible UI: ${device.describeVisibleUiState(packageName)}",
        )
        usernameInput.text = BenchmarkMockSubsonicServer.USERNAME

        val secretInput = findOrScrollDown(
            device = device,
            packageName = packageName,
            testTag = "server_secret_input",
            containerTag = "onboarding_server_screen",
        ) ?: throw AssertionError(
            "Fixture setup failed: 'server_secret_input' not found on onboarding screen. " +
                "Visible UI: ${device.describeVisibleUiState(packageName)}",
        )
        secretInput.text = BenchmarkMockSubsonicServer.SECRET

        val allowHttpToggle = findOrScrollDown(
            device = device,
            packageName = packageName,
            testTag = "server_allow_http_toggle",
            containerTag = "onboarding_server_screen",
        ) ?: throw AssertionError(
            "Fixture setup failed: 'server_allow_http_toggle' not found on onboarding screen. " +
                "Visible UI: ${device.describeVisibleUiState(packageName)}",
        )
        if (!allowHttpToggle.isChecked) {
            allowHttpToggle.click()
            device.waitForIdle(IDLE_TIMEOUT_MS)
        }

        val saveButton = findOrScrollDown(
            device = device,
            packageName = packageName,
            testTag = "server_save_button",
            containerTag = "onboarding_server_screen",
        ) ?: throw AssertionError(
            "Fixture setup failed: 'server_save_button' not found on onboarding screen. " +
                "Visible UI: ${device.describeVisibleUiState(packageName)}",
        )
        saveButton.click()

        val signedIn = waitUntil(timeoutMs = FIXTURE_TIMEOUT_MS) {
            !device.hasTag(packageName, "onboarding_server_screen") &&
                (
                    device.hasTag(packageName, "tab_listen_now") ||
                        device.hasTag(packageName, "m0_home_list") ||
                        device.hasObject(By.text("主页"))
                    )
        }
        device.waitForIdle(IDLE_TIMEOUT_MS)
        if (!signedIn) {
            throw AssertionError(
                "Fixture setup failed: onboarding did not transition to Listen Now after submitting '$serverUrl'. " +
                    "Visible UI: ${device.describeVisibleUiState(packageName)}",
            )
        }
    }

    private fun MacrobenchmarkScope.selectTab(testTag: String, label: String) {
        val tab = device.findByTagOrLabel(packageName, testTag = testTag, desc = label, text = label)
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
                device.swipeVertical(startRatioY = 0.74f, endRatioY = 0.24f, steps = GESTURE_STEPS_FLING)
                device.waitForIdle(IDLE_TIMEOUT_MS)
            }
            repeat(cycles) {
                device.swipeVertical(startRatioY = 0.26f, endRatioY = 0.74f, steps = GESTURE_STEPS_FLING)
                device.waitForIdle(IDLE_TIMEOUT_MS)
            }
        }
    }

    private fun findOrScrollDown(
        device: UiDevice,
        packageName: String,
        testTag: String,
        containerTag: String,
        maxSwipes: Int = 5,
    ): UiObject2? {
        device.findByTag(packageName, testTag)?.let { return it }
        repeat(maxSwipes) {
            val container = device.findByTag(packageName, containerTag)
            if (container != null && container.isScrollable) {
                val margin = (container.visibleBounds.height() * 0.12f).toInt().coerceAtLeast(24)
                container.setGestureMargin(margin)
                container.scroll(Direction.DOWN, 0.8f)
            } else {
                device.swipeVertical(startRatioY = 0.70f, endRatioY = 0.28f, steps = 16)
            }
            device.waitForIdle(IDLE_TIMEOUT_MS)
            device.findByTag(packageName, testTag)?.let { return it }
        }
        return null
    }

    private fun waitForTagOrLabel(
        device: UiDevice,
        packageName: String,
        testTag: String,
        desc: String?,
        text: String?,
        timeoutMs: Long,
    ): UiObject2? {
        var found: UiObject2? = null
        waitUntil(timeoutMs = timeoutMs) {
            found = device.findByTagOrLabel(packageName, testTag = testTag, desc = desc, text = text)
            found != null
        }
        return found
    }

    private fun failStep(
        device: UiDevice,
        packageName: String,
        step: String,
        expected: String,
        detail: String,
    ): Nothing {
        throw AssertionError(
            "Now Playing benchmark step [$step] failed: $detail (expected '$expected'). " +
                "Visible UI: ${device.describeVisibleUiState(packageName)}",
        )
    }

    private fun UiDevice.hasAllFullScreenPlayerControls(packageName: String): Boolean =
        hasTag(packageName, "now_playing_lyrics_btn") &&
            hasTag(packageName, "now_playing_queue_btn") &&
            hasTag(packageName, "now_playing_back")

    private fun UiDevice.hasAnyFullScreenPlayerControls(packageName: String): Boolean =
        hasTag(packageName, "now_playing_lyrics_btn") ||
            hasTag(packageName, "now_playing_queue_btn") ||
            hasTag(packageName, "now_playing_back")

    private fun UiDevice.hasTag(packageName: String, testTag: String): Boolean =
        findByTag(packageName, testTag) != null

    private fun UiDevice.findByTag(packageName: String, testTag: String): UiObject2? =
        findObject(By.res(testTag))
            ?: findObject(By.res(packageName, testTag))

    private fun UiDevice.findByTagOrLabel(
        packageName: String,
        testTag: String,
        desc: String?,
        text: String?,
    ): UiObject2? =
        findByTag(packageName, testTag)
            ?: desc?.let { findObject(By.desc(it)) }
            ?: text?.let { findObject(By.text(it)) }

    private fun UiDevice.swipeVertical(
        startRatioY: Float,
        endRatioY: Float,
        steps: Int,
    ) {
        val x = displayWidth / 2
        val startY = (displayHeight * startRatioY).toInt()
        val endY = (displayHeight * endRatioY).toInt()
        swipe(x, startY, x, endY, steps)
    }

    private fun UiDevice.hasObject(selector: BySelector): Boolean =
        findObject(selector) != null

    private fun UiDevice.describeVisibleUiState(packageName: String): String {
        val landmarks = listOf(
            "onboarding_server_screen",
            "server_error_message",
            "tab_listen_now",
            "m0_home_list",
            "album_play_button",
            "mini_player_bar",
            "now_playing_console",
            "now_playing_back",
            "now_playing_lyrics_btn",
            "apple_music_lyrics_view",
            "now_playing_queue_btn",
            "now_playing_queue_mode_bar",
        ).filter { hasTag(packageName, it) }

        val topResIds = findObjects(By.pkg(packageName))
            .asSequence()
            .mapNotNull { obj -> runCatching { obj.resourceName }.getOrNull() }
            .filter { it.isNotBlank() }
            .distinct()
            .take(12)
            .toList()

        val topTexts = findObjects(By.pkg(packageName))
            .asSequence()
            .mapNotNull { obj -> runCatching { obj.text }.getOrNull()?.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(8)
            .toList()

        val errorText = findByTag(packageName, "server_error_message")
            ?.let { runCatching { it.text }.getOrNull() }

        return buildString {
            append("landmarks=").append(landmarks.ifEmpty { listOf("none") })
            if (!errorText.isNullOrBlank()) {
                append(", serverError=").append(errorText)
            }
            append(", resIds=").append(topResIds.ifEmpty { listOf("none") })
            append(", texts=").append(topTexts.ifEmpty { listOf("none") })
        }
    }

    private inline fun waitUntil(
        timeoutMs: Long,
        pollIntervalMs: Long = 100L,
        condition: () -> Boolean,
    ): Boolean {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        while (true) {
            if (condition()) return true
            if (System.nanoTime() >= deadline) return false
            Thread.sleep(pollIntervalMs)
        }
    }
}
